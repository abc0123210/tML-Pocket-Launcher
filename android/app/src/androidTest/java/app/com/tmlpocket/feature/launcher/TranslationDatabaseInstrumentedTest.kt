package app.com.tmlpocket.feature.launcher

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.com.tmlpocket.feature.launcher.ui.detailTranslationInputs
import app.com.tmlpocket.feature.launcher.ui.workshopTitle
import app.com.tmlpocket.feature.mods.CorrectionExchange
import app.com.tmlpocket.feature.mods.CorrectionKind
import app.com.tmlpocket.feature.mods.ModTextTranslation
import app.com.tmlpocket.feature.mods.TranslationScope
import app.com.tmlpocket.feature.mods.WorkshopCorrection
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TranslationDatabaseInstrumentedTest {
    private val databaseName = "translation-test-${java.util.UUID.randomUUID()}.db"
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Before fun setUp() {
        context.deleteDatabase(databaseName)
    }

    @After fun tearDown() {
        context.deleteDatabase(databaseName)
    }

    @Test fun testLanguageMetadataPackPointerAndManualQueries() {
        TranslationDatabase(context, databaseName).use { db ->
            assertEquals(0L, db.metadata("zh-Hans").revision)
            val revision = db.activatePack("zh-Hans", "gen-1", "fp-1", "standard", 0L)
            assertEquals(1L, revision)
            assertEquals("gen-1", db.activePack("zh-Hans")?.generation)

            db.saveCorrection(WorkshopCorrection.title("zh-Hans", "123", "Old name", "Name"))
            db.saveCorrection(WorkshopCorrection.overviewFull("zh-Hans", "123", "Full text 1", "Full text 1"))
            assertEquals("Name", db.workshopTitle("zh-Hans", "123")?.target)
            assertEquals("Full text 1", db.workshopOverview("zh-Hans", "123")?.target)
            assertEquals("Full text 1", db.full("zh-Hans", TranslationScope(scene = "overview", workshopId = "123")))
            assertNull(db.full("zh-Hans", TranslationScope(scene = "catalog", workshopId = "123")))

            val meta = db.metadata("zh-Hans")
            assertEquals(2, meta.correctionCount)
            assertEquals(1, meta.titleCount)
            assertEquals(1, meta.fullOverviewCount)
        }
    }

    @Test fun overviewPassagesNeverOverrideDetailMetadataOrCommunityText() = runBlocking {
        val item = JSONObject().put("id", "42").put("title", "Example")
            .put("tags", JSONArray().put("Tools")).put("modSide", "Both")
            .put("description", "Tools").put("fullDescription", "Tools").put("hasFullDescription", true)
        fun inputs(tab: String) = detailTranslationInputs(item.workshopTitle(true), "mods", tab, item, null,
            listOf(JSONObject().put("text", "Tools")), listOf(JSONObject().put("description", "Tools")))
        TranslationDatabase(context, databaseName).use { db ->
            val revision = db.activatePack("es", "one", "model", "standard", 0L, listOf(
                WorkshopCorrection.overviewFull("es", "42", "Tools", "Whole document"),
                WorkshopCorrection.overviewSegment("es", "42", "Tools", "Item passage"),
                WorkshopCorrection.overviewSegment("es", "42", "Both", "Item side passage"),
                WorkshopCorrection.globalSegment("es", "Tools", "Global label"),
            ))
            val translator = ModTextTranslation(memory = db.memory("es", revision, "model"), targetLanguage = "es") { batch ->
                batch.map { "Automatic $it" }
            }
            val full = inputs("overview")
            assertEquals(listOf("Global label", "Automatic Both"), translator.translate(full.bodyTexts, full.bodyScope))
            assertEquals(listOf("Whole document"), translator.translate(listOf(full.description), full.descriptionScope))
            item.put("hasFullDescription", false)
            val summary = inputs("overview")
            assertEquals(listOf("Item passage"), translator.translate(listOf(summary.description), summary.descriptionScope))
            for (tab in listOf("comments", "changes")) {
                val community = inputs(tab)
                assertEquals(listOf("Global label"), translator.translate(community.bodyTexts, community.bodyScope))
            }
        }
    }

    @Test fun batchedCachePreservesOwnerSourcePairsAndRejectsStaleWrites() {
        TranslationDatabase(context, databaseName).use { db ->
            val revision = db.activatePack("es", "one", "model", "standard", 0L)
            val memory = db.memory("es", revision, "model")
            val scopes = (1..105).map { TranslationScope("title", "Example", "$it") }
            val initial = scopes.associateWith { mapOf("Tools" to "Name ${it.workshopId}", "Other" to "Hidden") }
            memory.saveTitles(initial)
            val requested = scopes.associateWith { listOf("Tools", "Missing") }
            assertEquals(scopes.associateWith { mapOf("Tools" to "Name ${it.workshopId}") }, memory.readTitles(requested))
            val next = db.saveCorrection(WorkshopCorrection.globalSegment("es", "Tools", "Reviewed"))
            memory.saveTitles(scopes.associateWith { mapOf("Missing" to "Late") })
            assertTrue(memory.readTitles(requested).isEmpty())
            val fresh = db.memory("es", next, "model")
            assertEquals(scopes.associateWith { mapOf("Tools" to "Reviewed") }, fresh.readTitles(requested))
        }
    }

    @Test fun visibleTitlesAreBoundedByIdsLanguageRevisionAndResources() {
        TranslationDatabase(context, databaseName).use { db ->
            val names = (1..105).map { WorkshopCorrection.title("es", "$it", "Tools", "Edited") }
            val revision = db.activatePack("es", "one", "model", "standard", 0L, names)
            db.saveCorrection(WorkshopCorrection.title("pt", "1", "Tools", "Other"))
            val requested = (1..101).mapTo(linkedSetOf()) { "$it" }
            val titles = db.visibleTitles("es", revision, "model", requested + setOf("0", "", "999"))
            assertEquals(requested.associateWith { "Edited" }, titles)
            assertTrue(db.visibleTitles("es", revision, "wrong", requested).isEmpty())
            db.saveCorrection(WorkshopCorrection.title("es", "1", "Tools", "New"))
            assertTrue(db.visibleTitles("es", revision, "model", requested).isEmpty())
            assertEquals(mapOf("1" to "New"), db.visibleTitles("es", revision + 1, "model", setOf("1")))
        }
    }

    @Test fun testRemovePackPreservesCorrectionsAcrossReopen() {
        TranslationDatabase(context, databaseName).use { db ->
            db.activatePack("zh-Hans", "gen-1", "fp-1", "standard", 0L)
            db.saveCorrection(WorkshopCorrection.globalSegment("zh-Hans", "Required items", "Required items"))
            db.removePack("zh-Hans")
            assertNull(db.activePack("zh-Hans"))
            assertEquals("Required items", db.globalSegments("zh-Hans", listOf("Required items")).getValue("Required items").target)
        }
        TranslationDatabase(context, databaseName).use { db ->
            assertNull(db.activePack("zh-Hans"))
            assertEquals(1, db.metadata("zh-Hans").globalCount)
        }
    }

    @Test fun interruptedV1MigrationRollsBackAndRetriesWithoutDuplicatingRows() {
        context.openOrCreateDatabase(databaseName, 0, null).use { legacy ->
            legacy.execSQL("CREATE TABLE entries(owner TEXT, scene TEXT, source TEXT, target TEXT, kind INTEGER)")
            legacy.execSQL("CREATE TABLE refresh(stamp TEXT)")
            legacy.execSQL("INSERT INTO entries VALUES('workshop:42','title','First','Original',2)")
            legacy.execSQL("INSERT INTO entries VALUES('workshop:42','title','Second','Changed',2)")
            legacy.execSQL("INSERT INTO entries VALUES('','','Ignored','Automatic',0)")
            legacy.execSQL("CREATE TABLE translation_migration(marker TEXT PRIMARY KEY,value TEXT NOT NULL)")
            legacy.execSQL("CREATE TRIGGER interrupt BEFORE INSERT ON translation_migration BEGIN SELECT RAISE(ABORT,'stop'); END")
            legacy.version = 1
        }
        TranslationDatabase(context, databaseName).use { db ->
            assertThrows(android.database.sqlite.SQLiteException::class.java) { db.writableDatabase }
        }
        context.openOrCreateDatabase(databaseName, 0, null).use { legacy ->
            assertEquals(1, legacy.version)
            legacy.execSQL("DROP TRIGGER interrupt")
        }
        repeat(2) {
            TranslationDatabase(context, databaseName).use { db ->
                assertEquals(1, db.metadata("zh-Hans").correctionCount)
                val title = db.workshopTitle("zh-Hans", "42")!!
                val conflict = db.readableDatabase.rawQuery("SELECT source,target FROM legacy_unclassified", null).use {
                    assertEquals(1, it.count)
                    assertTrue(it.moveToFirst())
                    it.getString(0) to it.getString(1)
                }
                assertEquals(setOf("First" to "Original", "Second" to "Changed"), setOf(title.source to title.target, conflict))
            }
        }
    }

    @Test fun v5UpgradeMeasuresExistingRowsAndKeepsInvalidOwnersOutOfActiveCorrections() {
        context.openOrCreateDatabase(databaseName, 0, null).use { old ->
            old.execSQL("CREATE TABLE correction(language TEXT,kind TEXT,owner TEXT,match_source TEXT," +
                "source TEXT,target TEXT,row_revision INTEGER,PRIMARY KEY(language,kind,owner,match_source))")
            for (owner in listOf("workshop:42", "workshop:18446744073709551616")) {
                old.execSQL("INSERT INTO correction VALUES('es','TITLE',?,'','Tools','Edited',7)", arrayOf(owner))
            }
            old.version = 5
        }
        repeat(2) {
            TranslationDatabase(context, databaseName).use { db ->
                val saved = db.corrections("es").single()
                assertEquals("42", saved.workshopId)
                assertEquals(7L, saved.rowRevision)
                assertEquals(CorrectionSize(1, CorrectionExchange.encodedBytes(saved).toLong()), db.correctionSize("es"))
                db.readableDatabase.rawQuery("SELECT owner,target FROM correction_quarantine", null).use { cursor ->
                    assertEquals(1, cursor.count)
                    assertTrue(cursor.moveToFirst())
                    assertEquals("workshop:18446744073709551616", cursor.getString(0))
                    assertEquals("Edited", cursor.getString(1))
                }
            }
        }
    }

    @Test fun overflowRollsBackSaveMergeAndPackReplacementWithoutCountingReplacementsTwice() {
        val source = "a".repeat(262_144)
        val target = "b".repeat(262_144)
        fun row(id: Int) = WorkshopCorrection.overviewFull("es", id.toString(), source, target)
        TranslationDatabase(context, databaseName).use { db ->
            val revision = db.activatePack("es", "one", "old", "standard", 0, (1..31).map(::row), "first")
            val size = db.correctionSize("es")
            val next = row(32)
            val scope = TranslationScope("catalog")
            db.memory("es", revision, "old").save(scope, mapOf("Tools" to "Cached"))
            assertThrows(TranslationFailure::class.java) { db.saveCorrection(next) }
            assertThrows(TranslationFailure::class.java) { db.commitImport("es", revision, listOf(next), "second") }
            assertThrows(TranslationFailure::class.java) {
                db.activatePack("es", "two", "new", "standard", revision, listOf(next), "third")
            }
            assertEquals(size, db.correctionSize("es"))
            assertEquals("first", db.lastCommit("es"))
            assertEquals("one", db.activePack("es")?.generation)
            assertEquals("Cached", db.memory("es", revision, "old").read(scope, listOf("Tools"))["Tools"])
            assertNull(db.workshopOverview("es", "32"))
            val shorter = WorkshopCorrection.overviewFull("es", "1", "Source", "Text")
            db.commitImport("es", revision, listOf(shorter, next), "retry")
            assertEquals(32L, db.correctionSize("es").rows)
            assertEquals("Text", db.workshopOverview("es", "1")?.target)
            assertEquals("retry", db.lastCommit("es"))
        }
    }

    @Test fun sqliteFullDuringReplacementPreservesTheLastCommittedGenerationAndAllowsRetry() {
        val scope = TranslationScope("catalog")
        val incoming = WorkshopCorrection.overviewFull("es", "42", "A".repeat(180_000), "B".repeat(180_000))
        val saved = WorkshopCorrection.title("es", "42", "Tools", "Edited")
        TranslationDatabase(context, databaseName).use { db ->
            val revision = db.activatePack("es", "one", "old", "standard", 0, listOf(saved), "previous")
            db.memory("es", revision, "old").save(scope, mapOf("Tools" to "Cached"))
            // Restrict just this disposable database; never consume the device's free space.
            val sqlite = db.writableDatabase
            val pages = sqlite.compileStatement("PRAGMA page_count").use { it.simpleQueryForLong() }
            assertEquals(pages * sqlite.pageSize, sqlite.setMaximumSize(pages * sqlite.pageSize))
            assertThrows(android.database.sqlite.SQLiteFullException::class.java) {
                db.activatePack("es", "two", "new", "standard", revision, listOf(incoming), "failed")
            }
        }
        TranslationDatabase(context, databaseName).use { db ->
            assertEquals("one", db.activePack("es")?.generation)
            assertEquals("previous", db.lastCommit("es"))
            assertEquals(1L, db.metadata("es").revision)
            assertEquals(saved.target, db.workshopTitle("es", "42")?.target)
            assertNull(db.workshopOverview("es", "42"))
            assertEquals("Cached", db.memory("es", 1, "old").read(scope, listOf("Tools"))["Tools"])
            db.writableDatabase.setMaximumSize(8L * 1024 * 1024)
            db.activatePack("es", "two", "new", "standard", 1, listOf(incoming), "retry")
            assertEquals("two", db.activePack("es")?.generation)
            assertEquals(incoming.target, db.workshopOverview("es", "42")?.target)
        }
    }

    @Test fun failedActivationKeepsPointerCorrectionsAndCacheTogether() {
        val scope = TranslationScope("catalog")
        TranslationDatabase(context, databaseName).use { db ->
            val revision = db.activatePack("es", "one", "old", "standard", 0L, operationId = "previous")
            val memory = db.memory("es", revision, "old")
            memory.save(scope, mapOf("Tools" to "Cached"))
            db.writableDatabase.execSQL("CREATE TRIGGER interrupt BEFORE INSERT ON correction BEGIN SELECT RAISE(ABORT,'stop'); END")
            val incoming = WorkshopCorrection.globalSegment("es", "New", "Translated")
            assertThrows(android.database.sqlite.SQLiteException::class.java) {
                db.activatePack("es", "two", "new", "standard", revision, listOf(incoming), "failed")
            }
            assertEquals("one", db.activePack("es")?.generation)
            assertEquals("previous", db.lastCommit("es"))
            assertEquals(revision, db.metadata("es").revision)
            assertTrue(db.corrections("es").isEmpty())
            assertEquals("Cached", memory.read(scope, listOf("Tools"))["Tools"])
        }
    }

    @Test fun cacheIsEngineScopedAndRejectsStaleWritesAcrossEdits() {
        TranslationDatabase(context, databaseName).use { db ->
            val scope = TranslationScope("catalog")
            for (language in listOf("es", "pt")) {
                val revision = db.activatePack(language, language, "model", "standard", 0L)
                db.writableDatabase.execSQL("INSERT INTO automatic_cache VALUES(?, 'model', ?, 'catalog', 'Old', 'Obsolete')",
                    arrayOf(language, scope.namespace))
                val memory = db.memory(language, revision, "model")
                assertTrue(memory.read(scope, listOf("Old")).isEmpty())
                memory.save(scope, mapOf("Source" to language))
                db.saveCorrection(WorkshopCorrection.globalSegment(language, "Manual", "Edited"))
                memory.save(scope, mapOf("Source" to "Late"))
            }
            db.clearAutomatic("es")
            fun read(language: String) = db.memory(language, db.metadata(language).revision, "model")
                .read(scope, listOf("Source", "Manual"))
            assertEquals(mapOf("Manual" to "Edited"), read("es"))
            assertEquals(mapOf("Manual" to "Edited", "Source" to "pt"), read("pt"))
        }
    }

    @Test fun clearInvalidatesOutstandingWritesEvenWhenNoRowsWereCached() {
        TranslationDatabase(context, databaseName).use { db ->
            val revision = db.activatePack("es", "one", "model", "standard", 0L)
            val old = db.memory("es", revision, "model")
            val scope = TranslationScope("catalog")
            assertEquals(0, db.clearAutomatic("es"))
            old.save(scope, mapOf("Source" to "Late"))
            val fresh = db.memory("es", db.metadata("es").revision, "model")
            assertTrue(fresh.read(scope, listOf("Source")).isEmpty())
            fresh.save(scope, mapOf("Source" to "Current"))
            assertEquals("Current", fresh.read(scope, listOf("Source"))["Source"])
        }
    }

    @Test fun testMigratesLegacyReviewedRowsAndPreservesUnclassifiedRows() {
        context.openOrCreateDatabase(databaseName, 0, null).use { legacy ->
            legacy.execSQL("CREATE TABLE entries(owner TEXT, scene TEXT, source TEXT, target TEXT NOT NULL, kind INTEGER, PRIMARY KEY(owner,scene,source,kind))")
            legacy.execSQL("CREATE TABLE version(stamp TEXT PRIMARY KEY)")
            legacy.execSQL("INSERT INTO entries VALUES('workshop:123','title','Old name','Name',2)")
            legacy.execSQL("INSERT INTO entries VALUES('workshop:123','overview','Adds items.','Adds items.',2)")
            legacy.execSQL("INSERT INTO entries VALUES('','', 'Required items','Required items',2)")
            legacy.execSQL("INSERT INTO entries VALUES('odd-owner','odd-scene','Keep me','Keep me',2)")
            legacy.version = 2
        }

        TranslationDatabase(context, databaseName).use { db ->
            db.writableDatabase
            assertEquals("Name", db.workshopTitle("zh-Hans", "123")?.target)
            assertEquals(
                "Adds items.",
                db.workshopSegments("zh-Hans", "123", listOf("Adds items.")).getValue("Adds items.").target,
            )
            assertEquals(
                CorrectionKind.GLOBAL_SEGMENT,
                db.globalSegments("zh-Hans", listOf("Required items")).getValue("Required items").key.kind,
            )
            val pending = db.readableDatabase.rawQuery("SELECT count(*) FROM legacy_unclassified", null).use {
                it.moveToFirst()
                it.getInt(0)
            }
            assertEquals(1, pending)
            val marker = db.readableDatabase.rawQuery(
                "SELECT value FROM translation_migration WHERE marker='legacy-entries-v2'",
                null,
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                cursor.getString(0)
            }
            assertEquals("complete", marker)
        }
    }
}
