package app.com.tmlpocket.feature.installation.domain

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONObject

/** Single pending review. The database, not a journal phase, decides whether a commit happened. */
internal class TranslationImportJournal(private val root: File, private val sync: (File) -> Unit) {
    private val journal = File(root, "pending-import.json")
    private val staging = File(root, "pending-import.tmp")
    private val candidates = File(root, "candidates")
    val generations = File(root, "generations")
    val corrections = File(root, "pending-corrections.jsonl")

    data class Record(val id: String, val language: String, val candidate: String?, val generation: String? = null) {
        init {
            require(UUID.fromString(id).toString() == id)
            require(language in TranslationTrust.models)
            require(candidate == null || candidate.matches(Regex("[0-9a-f]{64}")))
            require(generation == null || (candidate != null && UUID.fromString(generation).toString() == generation))
        }
    }

    data class Recovery(val review: Record?, val interrupted: Boolean)

    fun prepare(record: Record) {
        require(record.generation == null)
        val input = record.candidate?.let { File(candidates, it) } ?: corrections
        if (record.candidate == null) {
            require(Files.isRegularFile(input.toPath(), NOFOLLOW_LINKS))
            sync(input)
        } else {
            require(Files.isDirectory(input.toPath(), NOFOLLOW_LINKS))
            input.walkBottomUp().forEach(sync)
            sync(candidates)
        }
        write(record)
    }

    private fun correctionDigest(): String {
        require(Files.isRegularFile(corrections.toPath(), NOFOLLOW_LINKS) && corrections.length() <= 16L * 1024 * 1024)
        val digest = MessageDigest.getInstance("SHA-256")
        corrections.inputStream().use { input ->
            val buffer = ByteArray(65536)
            while (true) {
                val size = input.read(buffer)
                if (size < 0) break
                digest.update(buffer, 0, size)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** Persist the destination before rename, so a crash on either side has a recoverable input. */
    fun publish(record: Record): File {
        val source = File(candidates, requireNotNull(record.candidate))
        val destination = File(generations, requireNotNull(record.generation))
        check(!destination.exists() && Files.isDirectory(source.toPath(), NOFOLLOW_LINKS))
        write(record)
        move(source, destination)
        return destination
    }

    private fun move(source: File, destination: File) {
        check(!destination.exists() && source.renameTo(destination))
        sync(destination.parentFile!!)
        sync(source.parentFile!!)
    }

    private fun write(record: Record) {
        val json = JSONObject().put("id", record.id).put("language", record.language)
            .put("candidate", record.candidate.orEmpty()).put("generation", record.generation.orEmpty())
        if (record.candidate == null) json.put("digest", correctionDigest())
        staging.writeText(json.toString())
        sync(staging)
        check(staging.renameTo(journal))
        sync(root)
    }

    private fun read(): Record {
        require(Files.isRegularFile(journal.toPath(), NOFOLLOW_LINKS) && journal.length() in 1..4096)
        val data = JSONObject(journal.readText())
        val record = Record(data.getString("id"), data.getString("language"),
            data.getString("candidate").ifEmpty { null }, data.getString("generation").ifEmpty { null })
        if (record.candidate == null) require(data.getString("digest") == correctionDigest())
        return record
    }

    /** Startup only. Never resolve a path from an old journal or delete a database-owned directory. */
    fun recover(live: Set<String>, lastCommit: (String) -> String?): Recovery {
        staging.delete()
        val present = journal.exists()
        val record = try {
            if (present) read() else null
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: org.json.JSONException) {
            null
        }
        val committed = record != null && (record.generation in live || lastCommit(record.language) == record.id)
        val retry = record?.takeUnless { committed }?.let { restore(it, live) }
        if (retry == null && present) clear()
        if (retry == null || retry.candidate != null) corrections.delete()
        clean(candidates, setOfNotNull(retry?.candidate))
        clean(generations, live)
        return Recovery(retry, present && !committed && retry == null)
    }

    private fun restore(record: Record, live: Set<String>): Record? {
        val name = record.candidate ?: return record.takeIf { Files.isRegularFile(corrections.toPath(), NOFOLLOW_LINKS) }
        val input = File(candidates, name)
        val published = record.generation?.takeUnless(live::contains)?.let { File(generations, it) }
        if (!input.exists() && published != null && Files.isDirectory(published.toPath(), NOFOLLOW_LINKS)) {
            move(published, input)
        }
        if (!Files.isDirectory(input.toPath(), NOFOLLOW_LINKS)) return null
        return record.copy(generation = null).also { if (record.generation != null) write(it) }
    }

    private fun clean(directory: File, keep: Set<String>) {
        require(Files.isDirectory(directory.toPath(), NOFOLLOW_LINKS))
        directory.listFiles()?.filterNot { it.name in keep }?.forEach { orphan ->
            // Files.walk does not follow symbolic links, including links nested inside a candidate.
            Files.walk(orphan.toPath()).use { paths ->
                paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
            }
        }
    }

    fun clear() {
        check(!journal.exists() || journal.delete())
        sync(root)
        corrections.delete()
    }
}
