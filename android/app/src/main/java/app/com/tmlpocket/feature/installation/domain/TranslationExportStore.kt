package app.com.tmlpocket.feature.installation.domain

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CancellationException

/** A single durable, verified export. Never persist a provider URI or replay a write at startup. */
internal class TranslationExportStore(root: File, private val sync: (File) -> Unit) {
    private val directory = File(root, "pending-export")

    enum class Kind(val suffix: String) { PACK("zip"), CORRECTIONS("jsonl"), BACKUP("parts-zip") }

    data class Snapshot(val language: String, val kind: Kind, val digest: String, val id: UUID = UUID.randomUUID()) {
        init {
            require(language in TranslationTrust.models && digest.matches(Regex("[0-9a-f]{64}")))
        }
        val filename get() = "$id.$language.$digest.${kind.suffix}"
    }

    /** Only a newly created, empty document is eligible for cleanup on failure. */
    interface NewDocument {
        fun read(): InputStream
        fun write(): OutputStream
        fun delete(): Boolean
    }

    class DeliveryFailure(val removed: Boolean, cause: Exception) : IOException("Export delivery failed", cause)

    private fun parse(file: File): Snapshot? {
        if (!Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS)) return null
        val fields = file.name.split('.')
        if (fields.size != 4) return null
        val kind = Kind.entries.singleOrNull { it.suffix == fields[3] } ?: return null
        return try {
            Snapshot(fields[1], kind, fields[2], UUID.fromString(fields[0])).takeIf { file.name == it.filename }
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun verified(file: File): Snapshot? {
        val snapshot = parse(file) ?: return null
        val size = file.length()
        if (size == 0L) return null
        return try {
            snapshot.takeIf { file.inputStream().use { input -> digest(input, size) {} } == it.digest }
        } catch (_: IOException) {
            // Preserve an unreadable entry in isolation rather than blocking unrelated exports.
            null
        }
    }

    // Rename the entry itself, never its link target. Retain names and bytes for manual recovery.
    private fun isolate(entries: List<File>) {
        val root = checkNotNull(directory.parentFile)
        val quarantine = File(root, "isolated-export-${UUID.randomUUID()}")
        check(quarantine.mkdir())
        sync(root)
        for (entry in entries) Files.move(entry.toPath(), File(quarantine, entry.name).toPath())
        sync(quarantine)
        sync(checkNotNull(entries.first().parentFile))
    }

    fun recover(onIsolated: () -> Unit = {}): Snapshot? {
        if (Files.notExists(directory.toPath(), NOFOLLOW_LINKS)) return null
        if (!Files.isDirectory(directory.toPath(), NOFOLLOW_LINKS)) {
            isolate(listOf(directory))
            onIsolated()
            return null
        }
        val files = checkNotNull(directory.listFiles())
        val valid = files.mapNotNull(::verified)
        // Move conflicting snapshots together so a crash cannot turn one into a valid retry.
        val saved = valid.singleOrNull()
        val debris = if (valid.size > 1) listOf(directory) else files.filterNot { it.name == saved?.filename }
        if (debris.isNotEmpty()) {
            isolate(debris)
            onIsolated()
        }
        return saved
    }

    fun stage(source: File, language: String, kind: Kind, checkCancelled: () -> Unit): Snapshot {
        check(recover() == null) { "An export is awaiting delivery" }
        check(directory.mkdir() || Files.isDirectory(directory.toPath(), NOFOLLOW_LINKS))
        require(Files.isRegularFile(source.toPath(), NOFOLLOW_LINKS) && source.length() > 0)
        val snapshot = Snapshot(language, kind, source.inputStream().use { digest(it, source.length(), checkCancelled) })
        sync(source)
        checkCancelled()
        check(source.renameTo(File(directory, snapshot.filename)))
        sync(directory)
        sync(directory.parentFile!!)
        return snapshot
    }

    fun discard(snapshot: Snapshot) {
        val file = File(directory, snapshot.filename)
        if (Files.notExists(directory.toPath(), NOFOLLOW_LINKS)) return
        check(Files.isDirectory(directory.toPath(), NOFOLLOW_LINKS))
        check(Files.notExists(file.toPath(), NOFOLLOW_LINKS) || (parse(file) == snapshot && file.delete()))
        // A failed directory sync must not turn verified external content into a failed delivery.
        // At worst a private copy reappears after a power loss, never an automatic write.
        runCatching { sync(directory) }
    }

    /** Returns false only if verified output exists but its private copy could not be removed. */
    fun deliver(snapshot: Snapshot, document: NewDocument, checkCancelled: () -> Unit): Boolean {
        val file = File(directory, snapshot.filename)
        check(Files.isDirectory(directory.toPath(), NOFOLLOW_LINKS) && parse(file) == snapshot) {
            "Export snapshot expired"
        }
        val size = file.length()
        check(file.inputStream().use { digest(it, size, checkCancelled) } == snapshot.digest)
        checkCancelled()
        // Refuse a non-empty destination even if a provider incorrectly returned it for CreateDocument.
        check(document.read().use { it.read() == -1 }) { "Export destination is not empty" }
        try {
            document.write().use { output ->
                file.inputStream().use { input ->
                    val buffer = ByteArray(65536)
                    while (true) {
                        checkCancelled()
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                    }
                }
                output.flush()
            }
            check(document.read().use { digest(it, size, checkCancelled) } == snapshot.digest)
        } catch (failure: Exception) {
            val removed = runCatching { document.delete() }.getOrDefault(false)
            if (failure is CancellationException) throw failure
            throw DeliveryFailure(removed, failure)
        }
        return try {
            discard(snapshot)
            true
        } catch (_: IllegalStateException) {
            false
        }
    }

    private fun digest(input: InputStream, expected: Long, checkCancelled: () -> Unit): String {
        val hash = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(65536)
        var bytes = 0L
        while (true) {
            checkCancelled()
            val count = input.read(buffer)
            if (count < 0) break
            bytes += count
            check(bytes <= expected) { "Unexpected trailing bytes" }
            hash.update(buffer, 0, count)
        }
        check(bytes == expected) { "Incomplete export" }
        return hash.digest().joinToString("") { "%02x".format(it) }
    }
}
