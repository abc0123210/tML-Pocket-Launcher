package app.com.tmlpocket.feature.installation.domain

import app.com.tmlpocket.feature.installation.domain.TranslationExportStore.Kind
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TranslationExportStoreTest {
    @get:Rule val temp = TemporaryFolder()
    private val payload = ByteArray(145_031) { (it * 17).toByte() }
    private fun store() = TranslationExportStore(temp.root) {}
    private fun prepare(kind: Kind = Kind.PACK) = store().stage(
        temp.newFile().apply { writeBytes(payload) }, "zh-Hans", kind,
    ) {}

    private enum class Fault { NONE, WRITE, FLUSH, CLOSE, TRUNCATE, MUTATE, APPEND, READ }

    private class Provider(private val fault: Fault = Fault.NONE, private val allowDelete: Boolean = true) :
        TranslationExportStore.NewDocument {
        var content = byteArrayOf()
        var opened = false
        var deleted = false
        override fun read(): InputStream {
            if (opened && fault == Fault.READ) throw IOException("Cannot reopen")
            return content.inputStream()
        }
        override fun write(): OutputStream {
            opened = true
            return object : ByteArrayOutputStream() {
                override fun write(bytes: ByteArray, offset: Int, length: Int) {
                    if (fault == Fault.WRITE && size() > 0) throw IOException("Provider out of space")
                    super.write(bytes, offset, length)
                }
                override fun flush() {
                    if (fault == Fault.FLUSH) throw IOException("Flush failed")
                }
                override fun close() {
                    content = when (fault) {
                        Fault.TRUNCATE -> toByteArray().copyOf(size() - 1)
                        Fault.MUTATE -> toByteArray().apply { this[0] = 1 }
                        Fault.APPEND -> toByteArray() + 1.toByte()
                        else -> toByteArray()
                    }
                    if (fault == Fault.CLOSE) throw IOException("Close failed")
                }
            }
        }
        override fun delete(): Boolean {
            if (!allowDelete) throw IOException("Deletion unsupported")
            deleted = true
            content = byteArrayOf()
            return true
        }
    }

    @Test fun providerFailuresKeepTheSameSnapshotUntilVerifiedRetry() {
        for (fault in Fault.entries.filterNot { it == Fault.NONE }) {
            val snapshot = prepare()
            val failed = Provider(fault)
            val error = assertThrows(TranslationExportStore.DeliveryFailure::class.java) {
                store().deliver(snapshot, failed) {}
            }
            assertTrue("$fault", error.removed && failed.deleted)
            assertEquals(snapshot, store().recover())
            val retry = Provider()
            store().deliver(snapshot, retry) {}
            assertArrayEquals(payload, retry.content)
            assertFalse(retry.deleted)
            assertNull(store().recover())
        }
    }

    @Test fun failureToRemovePartialOutputIsReportedAndNeverDropsTheBackup() {
        val snapshot = prepare(Kind.CORRECTIONS)
        val target = Provider(Fault.WRITE, allowDelete = false)
        val error = assertThrows(TranslationExportStore.DeliveryFailure::class.java) {
            store().deliver(snapshot, target) {}
        }
        assertFalse(error.removed)
        assertTrue(target.content.size in 1 until payload.size)
        assertEquals(snapshot, store().recover())
        assertThrows(IllegalStateException::class.java) { prepare() }
        store().discard(snapshot)
        assertNull(store().recover())
    }

    @Test fun nonEmptyDocumentIsNeverTruncatedOrRemoved() {
        val snapshot = prepare()
        val target = Provider().apply { content = byteArrayOf(42) }
        assertThrows(IllegalStateException::class.java) { store().deliver(snapshot, target) {} }
        assertFalse(target.opened || target.deleted)
        assertArrayEquals(byteArrayOf(42), target.content)
        assertEquals(snapshot, store().recover())
    }

    @Test fun cancellationDuringWriteClosesOutputAndAllowsRestart() {
        val snapshot = prepare(Kind.CORRECTIONS)
        val target = Provider()
        var writes = 0
        assertThrows(CancellationException::class.java) {
            store().deliver(snapshot, target) {
                if (target.opened && ++writes == 2) throw CancellationException()
            }
        }
        assertTrue(target.deleted)
        assertEquals(snapshot, store().recover())
        val retry = Provider()
        store().deliver(snapshot, retry) {}
        assertArrayEquals(payload, retry.content)
    }

    @Test fun staleCallbackCannotDeliverANewerIdenticalSnapshot() {
        val expired = prepare()
        store().discard(expired)
        val next = prepare()
        assertEquals(expired.digest, next.digest)
        assertNotEquals(expired.filename, next.filename)
        val target = Provider()
        assertThrows(IllegalStateException::class.java) { store().deliver(expired, target) {} }
        assertFalse(target.opened || target.deleted)
        assertEquals(next, store().recover())
    }

    @Test fun verifiedOutputRemainsSuccessfulIfFinalDirectorySyncFails() {
        val snapshot = prepare(Kind.CORRECTIONS)
        val target = Provider()
        val brokenSync = TranslationExportStore(temp.root) { throw IOException("Sync unavailable") }
        assertTrue(brokenSync.deliver(snapshot, target) {})
        assertArrayEquals(payload, target.content)
        assertFalse(target.deleted)
        assertNull(store().recover())
    }

    @Test fun diskFullBeforeSnapshotPublicationNeverExposesAPartialExport() {
        val source = temp.newFile().apply { writeBytes(payload) }
        val full = TranslationExportStore(temp.root) { file ->
            if (file == source) throw IOException("ENOSPC: No space left on device")
        }
        assertThrows(IOException::class.java) { full.stage(source, "es", Kind.PACK) {} }
        assertNull(store().recover())
        assertArrayEquals(payload, source.readBytes())
        val retry = store().stage(source, "es", Kind.PACK) {}
        val target = Provider()
        assertTrue(store().deliver(retry, target) {})
        assertArrayEquals(payload, target.content)
    }

    @Test fun stageFailureAfterRenameRetainsARecoverableSnapshot() {
        val file = temp.newFile().apply { writeBytes(payload) }
        val brokenSync = TranslationExportStore(temp.root) {
            if (it.isDirectory) throw IOException("Directory sync failed")
        }
        assertThrows(IOException::class.java) { brokenSync.stage(file, "es", Kind.CORRECTIONS) {} }
        val saved = checkNotNull(store().recover())
        val target = Provider()
        assertTrue(store().deliver(saved, target) {})
        assertArrayEquals(payload, target.content)
    }

    @Test fun splitBackupSurvivesRestartWithoutBecomingAnInstallablePackage() {
        val snapshot = prepare(Kind.BACKUP)
        val recovered = checkNotNull(store().recover())
        assertEquals(snapshot, recovered)
        assertEquals(Kind.BACKUP, recovered.kind)
        assertNotEquals(snapshot.copy(kind = Kind.PACK).filename, recovered.filename)
        val target = Provider()
        assertTrue(store().deliver(recovered, target) {})
        assertArrayEquals(payload, target.content)
    }

    @Test fun recoveryPreservesTheOnlyValidSnapshotAlongsideDebris() {
        val saved = prepare()
        val pending = File(temp.root, "pending-export")
        File(pending, "invalid").writeText("preserve this")
        File(pending, "unexpected").mkdir()
        val outside = temp.newFile().apply { writeText("outside") }
        java.nio.file.Files.createSymbolicLink(File(pending, "link").toPath(), outside.toPath())
        var count = 0
        assertEquals(saved, store().recover { count++ })
        assertEquals(1, count)
        assertEquals("outside", outside.readText())
        assertEquals(listOf(saved.filename), pending.list()!!.toList())
        assertEquals(saved, store().recover { fail("Clean recovery must be idempotent") })
        assertTrue(store().deliver(saved, Provider()) {})
    }

    @Test fun malformedOrCorruptExportsNeverBlockFreshSnapshots() {
        val pending = File(temp.root, "pending-export")
        pending.writeText("not a directory")
        val saved = prepare()
        File(pending, saved.filename).writeText("damaged")
        var isolated = false
        assertNull(store().recover { isolated = true })
        assertTrue(isolated)
        File(pending, "bad.es.digest.jsonl").writeText("orphan")
        val fresh = prepare(Kind.CORRECTIONS)
        val archived = temp.root.listFiles()!!.filter { it.name.startsWith("isolated-export-") }
        assertEquals(setOf("not a directory", "damaged", "orphan"), archived.map { it.listFiles()!!.single().readText() }.toSet())
        assertTrue(store().deliver(fresh, Provider()) {})
    }

    @Test fun linkedPendingDirectoryCannotRedirectRecoveryOrDiscard() {
        val outside = temp.newFolder()
        val saved = TranslationExportStore.Snapshot("es", Kind.PACK, "0".repeat(64))
        val original = File(outside, saved.filename).apply { writeText("outside") }
        java.nio.file.Files.createSymbolicLink(File(temp.root, "pending-export").toPath(), outside.toPath())
        assertThrows(IllegalStateException::class.java) { store().discard(saved) }
        assertNull(store().recover())
        assertEquals("outside", original.readText())
        val fresh = prepare()
        assertEquals(fresh, store().recover())
        assertEquals(listOf(saved.filename), outside.list()!!.toList())
    }

    @Test fun conflictingSnapshotsArePreservedWithoutGuessingWhichToDeliver() {
        val saved = prepare()
        val other = saved.copy(id = java.util.UUID.randomUUID())
        File(temp.root, "pending-export/${other.filename}").writeBytes(payload)
        assertNull(store().recover())
        val archived = temp.root.listFiles()!!.single { it.name.startsWith("isolated-export-") }
        assertEquals(setOf(saved.filename, other.filename), File(archived, "pending-export").list()!!.toSet())
        assertEquals(Kind.PACK, prepare().kind)
    }

    @Test fun damagedPrivateCopyCannotReachTheProvider() {
        val snapshot = prepare()
        File(temp.root, "pending-export/${snapshot.filename}").appendText("changed")
        val target = Provider()
        assertThrows(IllegalStateException::class.java) { store().deliver(snapshot, target) {} }
        assertFalse(target.opened || target.deleted)
        store().discard(snapshot)
        assertNull(store().recover())
    }
}
