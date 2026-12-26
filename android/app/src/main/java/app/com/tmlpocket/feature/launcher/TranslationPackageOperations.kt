package app.com.tmlpocket.feature.launcher

import android.content.Context
import android.net.Uri
import app.com.tmlpocket.feature.files.FileBrowserAccess
import app.com.tmlpocket.feature.installation.domain.TranslationExportStore
import app.com.tmlpocket.feature.installation.domain.TranslationExportStore.Kind
import app.com.tmlpocket.feature.installation.domain.TranslationExtensionStore
import app.com.tmlpocket.feature.installation.domain.TranslationPack
import app.com.tmlpocket.feature.installation.domain.TranslationImportJournal.Record
import app.com.tmlpocket.feature.installation.platform.TranslationFiles
import app.com.tmlpocket.feature.mods.CorrectionExchange
import app.com.tmlpocket.feature.mods.TranslationTarget
import java.io.File
import java.io.InputStreamReader
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray

/** Inputs are frozen once. The SQLite pointer, never the presence of a directory, selects a generation. */
internal class TranslationPackageOperations(
    private val context: Context,
    private val db: TranslationDatabase,
    private val files: TranslationFiles,
    private val probe: suspend (TranslationPack) -> Unit,
) {
    private val store = TranslationExtensionStore(files.root)
    private val active = ConcurrentHashMap<String, TranslationPack>()
    private val imports = files.imports
    private val importLock = Mutex()
    private var pending: Candidate? = null
    private val review = MutableStateFlow<ImportPreview?>(null)
    val pendingReview = review.asStateFlow()
    private val export = MutableStateFlow<TranslationExportStore.Snapshot?>(null)
    val pendingExport = export.asStateFlow()
    private val leases = mutableMapOf<File, Int>()
    private val retired = mutableSetOf<File>()
    private data class Candidate(
        val operationId: String,
        val baseline: TranslationDatabase.LanguageMetadata,
        val pack: TranslationPack?,
        val decoded: CorrectionExchange.DecodeResult,
    ) {
        fun record(generation: String? = null) = Record(operationId, baseline.language, pack?.directory?.name, generation)
    }
    val installed get() = active.keys.toSet()
    fun current(language: String) = active[language]

    fun recover(): String {
        files.initialize()
        store.recover()
        val pointers = TranslationTarget.supported.mapNotNull(db::activePack)
        val recovery = imports.recover(pointers.map { it.generation }.toSet(), db::lastCommit)
        val obsolete = File(files.root, "operation-journal")
        val oldLogs = obsolete.listFiles().orEmpty().filter { it.extension == "json" || it.extension == "tmp" }
        oldLogs.forEach { it.delete() }
        var warning = if (recovery.interrupted || oldLogs.isNotEmpty()) INTERRUPTED else ""
        try {
            export.value = files.exports.recover { warning = "A damaged export was isolated. You can export again." }
        } catch (_: Exception) {
            warning = "The saved export is unavailable."
        }
        for (pointer in pointers) {
            try {
                require(UUID.fromString(pointer.generation).toString() == pointer.generation)
                val pack = store.open(File(files.generations, pointer.generation))
                require(pack.language == pointer.language && pack.fingerprint == pointer.fingerprint && pack.policy == pointer.policy)
                active[pack.language] = pack
            } catch (_: Exception) { warning = "Reinstall the missing translation package" }
        }
        recovery.review?.let { record ->
            try {
                resumeReview(record)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: TranslationFailure) {
                imports.clear()
                warning = failure.key
            } catch (_: java.nio.charset.CharacterCodingException) {
                imports.clear()
                warning = INTERRUPTED
            } catch (_: IllegalArgumentException) {
                imports.clear()
                warning = INTERRUPTED
            } catch (_: org.json.JSONException) {
                imports.clear()
                warning = INTERRUPTED
            }
        }
        return warning
    }

    private fun resumeReview(record: Record) {
        val pack = record.candidate?.let { store.reopenCandidate(it) }
        require(if (pack == null) record.language in installed else pack.language == record.language)
        val input = pack?.let { File(it.directory, it.manifest.getString("corrections")) } ?: imports.corrections
        val decoded = decode(input, record.language, pack != null)
        val item = Candidate(record.id, db.metadata(record.language), pack, decoded)
        stage(item, persist = false)
    }

    private fun decode(file: File, language: String, complete: Boolean): CorrectionExchange.DecodeResult {
        require(file.length() <= CorrectionExchange.MAX_FILE_BYTES)
        return InputStreamReader(file.inputStream(), Charsets.UTF_8.newDecoder()).use {
            if (complete) CorrectionExchange.decodeCompletePackage(it, language)
            else CorrectionExchange.decode(it, language, allowInvalidRows = true)
        }
    }

    suspend fun prepare(selection: JSONArray, managed: String?): ImportPreview = importLock.withLock {
        check(pending == null) { "Another import is pending review" }
        val complete = managed == null
        val job = currentCoroutineContext()
        val kind = if (complete) "translation" else "translation-corrections"
        val token = UUID.randomUUID().toString()
        val local = imports.corrections
        var pack: TranslationPack? = null
        try {
            val selected = FileBrowserAccess(context).repository().selection(kind, selection).single()
            selected.inputStream().use { input ->
                if (complete) pack = store.prepare(input) { job.ensureActive() }
                else local.outputStream().use { out -> files.copy(input, out, CorrectionExchange.MAX_FILE_BYTES.toLong()) { job.ensureActive() } }
            }
            val packageLanguage = pack?.language
            val language = managed ?: checkNotNull(packageLanguage)
            if (!complete && language !in installed) throw TranslationFailure("Wrong language")
            val baseline = db.metadata(language)
            val snapshot = pack?.let { File(it.directory, it.manifest.getString("corrections")) } ?: local
            val decoded = decode(snapshot, language, complete)
            if (complete && decoded.language != language) throw TranslationFailure("Wrong language")
            job.ensureActive()
            stage(Candidate(token, baseline, pack, decoded))
        } catch (failure: Exception) {
            pack?.directory?.deleteRecursively()
            runCatching { imports.clear() }
            throw mapped(failure, if (complete) "Invalid translation package" else "Invalid corrections file")
        }
    }

    private fun stage(item: Candidate, persist: Boolean = true): ImportPreview {
        val language = item.baseline.language
        val local = if (item.decoded.records.isEmpty()) emptyList() else db.corrections(language)
        val preview = importPreview(item.operationId, item.baseline.generation, item.pack != null,
            local, item.decoded, db.correctionSize(language))
        if (persist) imports.prepare(item.record())
        pending = item
        review.value = preview
        return preview
    }

    private fun mapped(error: Exception, fallback: String): TranslationFailure {
        if (error is CancellationException) throw error
        if (error is TranslationFailure) return error
        val text = error.message.orEmpty()
        return TranslationFailure(when {
            error is TranslationDatabase.StaleRevisionException -> STALE
            generateSequence<Throwable>(error) { it.cause }.take(8).any { cause ->
                cause is android.database.sqlite.SQLiteFullException ||
                    (cause is android.system.ErrnoException && cause.errno == android.system.OsConstants.ENOSPC) ||
                    (cause is java.io.IOException && cause.message.orEmpty().let { "ENOSPC" in it || "No space left" in it })
            } -> "Not enough storage"
            "language" in text.lowercase() -> "Wrong language"
            "policy" in text.lowercase() -> "Unsupported translation policy"
            else -> fallback
        }, error)
    }

    private fun finish(item: Candidate) {
        pending = null
        review.value = null
        // A committed generation has already moved out of the candidate directory.
        item.pack?.directory?.deleteRecursively()
        runCatching { imports.clear() }
    }

    suspend fun cancel(id: String) = importLock.withLock {
        pending?.takeIf { it.operationId == id }?.let { finish(it) }
        Unit
    }

    /** A conflicting edit consumes the old confirmation, not the frozen input. */
    suspend fun commit(id: String): ImportPreview? = importLock.withLock {
        val item = pending?.takeIf { it.operationId == id } ?: throw TranslationFailure(STALE)
        val language = item.baseline.language
        try {
            checkBaseline(item)
            currentCoroutineContext().ensureActive()
            if (item.pack == null) {
                if (language !in installed) throw TranslationFailure("Wrong language")
                db.commitImport(language, item.baseline.revision, item.decoded.records, id)
            } else activate(item)
            null
        } catch (failure: Exception) {
            val reason = mapped(failure, "Translation package unavailable")
            if (reason.key != STALE || (item.pack == null && language !in installed)) throw reason
            currentCoroutineContext().ensureActive()
            stage(item.copy(operationId = UUID.randomUUID().toString(), baseline = db.metadata(language)))
        } finally {
            if (pending === item) finish(item)
        }
    }

    private fun checkBaseline(candidate: Candidate) {
        val expected = candidate.baseline
        val now = db.metadata(expected.language)
        if (now.generation != expected.generation || now.revision != expected.revision) throw TranslationFailure(STALE)
    }

    private suspend fun activate(item: Candidate) {
        // The review may have been open for a long time. Recheck the exact frozen input
        // before running its policy, not just a resource fingerprint that excludes corrections.
        val job = currentCoroutineContext()
        val pack = store.reopenCandidate(checkNotNull(item.pack).directory.name) { job.ensureActive() }
        val language = pack.language
        check(language == item.baseline.language)
        probe(pack)
        checkBaseline(item)
        currentCoroutineContext().ensureActive()
        val generation = UUID.randomUUID().toString()
        val destination = imports.publish(item.record(generation))
        try {
            // activatePack checks the expected revision inside its write transaction.
            currentCoroutineContext().ensureActive()
            db.activatePack(language, generation, pack.fingerprint, pack.policy, item.baseline.revision,
                item.decoded.records, item.operationId)
        } catch (failure: Exception) {
            if (db.activePack(language)?.generation != generation) {
                if (failure is TranslationDatabase.StaleRevisionException) {
                    check(destination.renameTo(pack.directory)) { "Could not restore the import candidate" }
                } else destination.deleteRecursively()
                throw failure
            }
        }
        // After the SQLite commit, journal cleanup must not make the operation appear to fail.
        active.put(language, pack.copy(directory = destination))?.let { retire(it.directory) }
    }

    fun remove(language: String) {
        db.removePack(language)
        active.remove(language)?.let { retire(it.directory) }
    }

    @Synchronized fun acquire(language: String): TranslationPack? = active[language]?.also {
        leases[it.directory] = (leases[it.directory] ?: 0) + 1
    }
    @Synchronized fun release(pack: TranslationPack) {
        val directory = pack.directory
        val remaining = leases.getValue(directory) - 1
        if (remaining > 0) leases[directory] = remaining
        else {
            leases.remove(directory)
            if (retired.remove(directory)) directory.deleteRecursively()
        }
    }
    @Synchronized private fun retire(directory: File) {
        if (directory in leases) retired.add(directory) else directory.deleteRecursively()
    }

    suspend fun prepareExport(language: String, complete: Boolean): TranslationExportStore.Snapshot {
        check(export.value == null) { "Another export is pending" }
        val job = currentCoroutineContext()
        val token = UUID.randomUUID().toString()
        val snapshot = File(files.temporary, "$token.jsonl")
        val archive = File(files.temporary, "$token.zip")
        val pack = if (complete) checkNotNull(acquire(language)) else null
        try {
            val before = db.metadata(language)
            if (complete) check(before.generation == pack?.directory?.name)
            else if (before.correctionCount == 0) throw TranslationFailure("No saved corrections")
            val size = db.correctionSize(language)
            val kind = when {
                pack != null -> Kind.PACK
                size.fits -> Kind.CORRECTIONS
                else -> Kind.BACKUP
            }
            if (kind == Kind.BACKUP) {
                db.withCorrections(language) { records ->
                    CorrectionBackup.write(archive, language, size, records) { job.ensureActive() }
                }
            } else {
                size.requireWritable()
                snapshot.bufferedWriter().use { writer ->
                    db.withCorrections(language) { records ->
                        CorrectionExchange.encodeSorted(writer, records.onEach { job.ensureActive() })
                    }
                }
                check(snapshot.length() == size.bytes && decode(snapshot, language, true).records.size == before.correctionCount)
                if (pack != null) store.export(pack, snapshot, archive) { job.ensureActive() }
            }
            if (db.metadata(language).revision != before.revision) throw TranslationFailure(STALE)
            job.ensureActive()
            val source = if (kind == Kind.CORRECTIONS) snapshot else archive
            return files.exports.stage(source, language, kind) { job.ensureActive() }.also { export.value = it }
        } catch (failure: Exception) {
            export.value = runCatching { files.exports.recover() }.getOrNull()
            throw mapped(failure, "The saved export is unavailable.")
        } finally {
            if (pack != null) release(pack)
            snapshot.delete()
            archive.delete()
        }
    }

    suspend fun deliverExport(expected: String, uri: Uri?) {
        val snapshot = export.value?.takeIf { it.filename == expected } ?: throw TranslationFailure(STALE)
        val job = currentCoroutineContext()
        try {
            if (uri == null) {
                files.exports.discard(snapshot)
                export.value = null
            } else if (files.exports.deliver(snapshot, files.newDocument(uri)) { job.ensureActive() }) {
                export.value = null
            } else {
                throw TranslationFailure("Export verified. The private copy could not be removed.")
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (failure: Exception) {
            if (failure is TranslationFailure) throw failure
            val key = when {
                uri == null -> "The saved export is unavailable."
                failure is TranslationExportStore.DeliveryFailure && failure.removed ->
                    "Export failed. The incomplete file was removed."
                else -> "Export failed. The destination may contain an incomplete file."
            }
            throw TranslationFailure(key, failure)
        }
    }

    private companion object {
        const val STALE = "Preview expired. Review the changes again."
        const val INTERRUPTED = "A translation operation was interrupted; uncommitted data was discarded."
    }
}
