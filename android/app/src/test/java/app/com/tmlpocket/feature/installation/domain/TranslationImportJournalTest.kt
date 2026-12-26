package app.com.tmlpocket.feature.installation.domain

import app.com.tmlpocket.feature.installation.domain.TranslationImportJournal.Record
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TranslationImportJournalTest {
    @get:Rule val temp = TemporaryFolder()
    private val root by lazy { temp.newFolder() }
    private val candidates by lazy { File(root, "candidates").apply { mkdir() } }
    private val identity = "a".repeat(64)
    private val id = UUID.randomUUID().toString()
    private val old = UUID.randomUUID().toString()
    private val next = UUID.randomUUID().toString()
    private val record = Record(id, "es", identity)
    private fun journal(sync: (File) -> Unit = {}) = TranslationImportJournal(root, sync).also {
        it.generations.mkdirs()
        candidates.mkdirs()
    }

    private fun prepare(journal: TranslationImportJournal) {
        File(journal.generations, old).mkdir()
        val input = File(candidates, identity).apply { mkdir() }
        File(input, "marker").writeText("candidate")
        journal.prepare(record)
    }

    @Test fun preparedAndPublishedCrashesReturnToReviewAndRetryOnlyOnce() {
        prepare(journal())
        assertEquals(record, journal().recover(setOf(old)) { null }.review)
        journal().publish(record.copy(generation = next))
        repeat(2) {
            assertEquals(record, journal().recover(setOf(old)) { null }.review)
            assertTrue(File(journal().generations, old).isDirectory)
            assertEquals("candidate", File(candidates, "$identity/marker").readText())
            assertFalse(File(journal().generations, next).exists())
        }
        journal().publish(record.copy(generation = next))
        repeat(2) {
            val result = journal().recover(setOf(next)) { id }
            assertNull(result.review)
            assertFalse(result.interrupted)
            assertTrue(File(journal().generations, "$next/marker").isFile)
            assertFalse(File(journal().generations, old).exists())
        }
    }

    @Test fun interruptionOnEitherSideOfRenameKeepsTheOnlyInput() {
        prepare(journal())
        for (point in listOf(root, journal().generations, candidates)) {
            val failing = journal { if (it == point) throw IOException("Simulated sync failure") }
            assertThrows(IOException::class.java) { failing.publish(record.copy(generation = next)) }
            assertEquals(record, journal().recover(setOf(old)) { null }.review)
            assertTrue(File(candidates, "$identity/marker").isFile)
            assertTrue(File(journal().generations, old).isDirectory)
        }
    }

    @Test fun diskFullWhenPersistingPublicationKeepsActiveGenerationAndRestoresReview() {
        prepare(journal())
        val live = File(journal().generations, "$old/active").apply { writeText("unchanged") }
        val full = journal { file ->
            if (file.name == "pending-import.tmp") throw IOException("ENOSPC: No space left on device")
        }
        val publication = record.copy(generation = next)
        val failure = assertThrows(IOException::class.java) { full.publish(publication) }
        assertTrue(failure.message.orEmpty().contains("ENOSPC"))
        assertFalse(File(full.generations, next).exists())
        assertEquals("unchanged", live.readText())
        val restarted = journal()
        assertEquals(record, restarted.recover(setOf(old)) { null }.review)
        val published = restarted.publish(publication)
        assertEquals("candidate", File(published, "marker").readText())
        assertEquals("unchanged", live.readText())
    }

    @Test fun livePointerAlonePreventsReplayAfterJournalCleanupWasInterrupted() {
        prepare(journal())
        journal().publish(record.copy(generation = next))
        val result = journal().recover(setOf(next)) { null }
        assertNull(result.review)
        assertFalse(result.interrupted)
        assertEquals("candidate", File(journal().generations, "$next/marker").readText())
    }

    @Test fun correctionsSurviveRestartButNeverReplayAfterDatabaseCommit() {
        val corrections = record.copy(candidate = null)
        val journal = journal()
        journal.corrections.writeText("snapshot")
        journal.prepare(corrections)
        assertEquals(corrections, journal().recover(emptySet()) { null }.review)
        assertEquals("snapshot", journal.corrections.readText())
        assertNull(journal().recover(emptySet()) { language -> assertEquals("es", language); id }.review)
        assertFalse(journal.corrections.exists())
        assertNull(journal().recover(emptySet()) { null }.review)
    }

    @Test fun damagedCorrectionSnapshotAndExplicitCancellationCannotReappear() {
        val journal = journal()
        journal.corrections.writeText("input")
        journal.prepare(record.copy(candidate = null))
        journal.corrections.appendText("changed")
        assertTrue(journal().recover(emptySet()) { null }.interrupted)
        prepare(journal)
        journal.clear()
        assertNull(journal().recover(setOf(old)) { null }.review)
        assertTrue(candidates.listFiles()!!.isEmpty())
    }

    @Test fun corruptedJournalAndOrphanLinksCannotRemoveLiveOrUnrelatedFiles() {
        prepare(journal())
        val outside = temp.newFile().apply { writeText("keep") }
        Files.createSymbolicLink(File(candidates, "$identity/link").toPath(), outside.toPath().parent)
        File(root, "pending-import.json").writeText("{broken")
        assertTrue(journal().recover(setOf(old)) { null }.interrupted)
        assertEquals("keep", outside.readText())
        assertTrue(File(journal().generations, old).isDirectory)
        assertThrows(IllegalArgumentException::class.java) { record.copy(candidate = "../outside") }
        assertThrows(IllegalArgumentException::class.java) { record.copy(generation = "../outside") }
    }
}
