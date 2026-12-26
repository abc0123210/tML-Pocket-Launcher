package app.com.tmlpocket.feature.launcher

import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.com.tmlpocket.feature.installation.domain.TranslationExportStore.Kind
import app.com.tmlpocket.feature.installation.domain.TranslationImportJournal.Record
import app.com.tmlpocket.feature.installation.platform.TranslationFiles
import app.com.tmlpocket.feature.mods.WorkshopCorrection
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TranslationRecoveryInstrumentedTest {
    private val target = InstrumentationRegistry.getInstrumentation().targetContext
    private val token = UUID.randomUUID().toString()
    private val name = "translation-recovery-$token.db"
    private val root = File(target.cacheDir, "translation-recovery-$token")
    private val isolated = object : ContextWrapper(target) {
        override fun getFilesDir() = root
        override fun getDatabasePath(name: String) = File(root, name)
    }

    @After fun cleanup() {
        target.deleteDatabase(name)
        check(root.canonicalFile.parentFile == target.cacheDir.canonicalFile && root.name == "translation-recovery-$token")
        root.deleteRecursively()
    }

    @Test fun reopeningDatabaseAndJournalNeverReplaysACommittedImportOverANewerEdit() {
        val files = TranslationFiles(isolated)
        files.initialize()
        check(File(files.root, "candidates").mkdirs())
        val record = Record(token, "es", null)
        val incoming = WorkshopCorrection.title("es", "42", "Tools", "Imported")
        files.imports.corrections.writeText("""{"language":"es","scene":"title","mode":"full","workshopId":"42","source":"Tools","target":"Imported"}""")
        files.imports.prepare(record)
        TranslationDatabase(target, name).use { db ->
            val recovered = TranslationFiles(isolated).imports.recover(emptySet(), db::lastCommit)
            assertEquals(record, recovered.review)
            assertFalse(recovered.interrupted)
            db.commitImport("es", 0L, listOf(incoming), record.id)
            db.saveCorrection(WorkshopCorrection.title("es", "42", "Tools", "Later"))
        }
        repeat(2) {
            TranslationDatabase(target, name).use { db ->
                val reopened = TranslationFiles(isolated)
                val recovery = reopened.imports.recover(emptySet(), db::lastCommit)
                assertNull(recovery.review)
                assertFalse(recovery.interrupted)
                assertFalse(reopened.imports.corrections.exists())
                assertEquals("Later", db.workshopTitle("es", "42")?.target)
            }
        }
    }

    @Test fun startupIsolatesDamagedExportAndAllowsAnotherExport() = runBlocking {
        val files = TranslationFiles(isolated)
        files.initialize()
        val pending = File(files.root, "pending-export").apply { mkdir() }
        File(pending, "damaged").writeText("incomplete")
        TranslationDatabase(target, name).use { db ->
            db.saveCorrection(WorkshopCorrection.title("es", "42", "Tools", "Items"))
            val service = TranslationPackageOperations(isolated, db, files) { error("Unexpected probe") }
            assertEquals("A damaged export was isolated. You can export again.", service.recover())
            assertNull(service.pendingExport.value)
            val fresh = service.prepareExport("es", complete = false)
            assertEquals(Kind.CORRECTIONS, fresh.kind)
            assertEquals(fresh, files.exports.recover())
            assertEquals("Items", db.workshopTitle("es", "42")?.target)
        }
    }

    @Test fun startupRestoresPrivateExportWithoutReopeningAnyExternalUri() = runBlocking {
        val files = TranslationFiles(isolated)
        files.initialize()
        val source = File(files.temporary, "snapshot.jsonl").apply { writeText("{}\n") }
        val snapshot = files.exports.stage(source, "pt", Kind.CORRECTIONS) {}
        repeat(2) {
            TranslationDatabase(target, name).use { db ->
                val restarted = TranslationPackageOperations(isolated, db, TranslationFiles(isolated)) {
                    error("Recovery must not start the model")
                }
                assertEquals("", restarted.recover())
                assertEquals(snapshot, restarted.pendingExport.value)
                assertNull(restarted.pendingReview.value)
            }
        }
    }
}
