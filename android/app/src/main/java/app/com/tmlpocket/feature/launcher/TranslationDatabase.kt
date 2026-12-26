package app.com.tmlpocket.feature.launcher

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import app.com.tmlpocket.feature.installation.domain.TranslationTrust
import app.com.tmlpocket.feature.mods.CorrectionExchange
import app.com.tmlpocket.feature.mods.CorrectionKey
import app.com.tmlpocket.feature.mods.CorrectionKind
import app.com.tmlpocket.feature.mods.ScopedTranslations
import app.com.tmlpocket.feature.mods.TranslationMemory
import app.com.tmlpocket.feature.mods.TranslationScope
import app.com.tmlpocket.feature.mods.WorkshopCorrection
import app.com.tmlpocket.feature.mods.WorkshopReview
import app.com.tmlpocket.feature.mods.isTranslationWorkshopId

/** Language-scoped translation memory and correction store. All calls run on IO. */
internal class TranslationDatabase(context: Context, name: String = DATABASE_NAME) :
    SQLiteOpenHelper(context, name, null, DATABASE_VERSION) {
    data class ActivePack(
        val language: String,
        val generation: String,
        val fingerprint: String,
        val policy: String,
    )

    data class LanguageMetadata(
        val language: String,
        val revision: Long,
        val generation: String?,
        val fingerprint: String?,
        val policy: String?,
        val correctionCount: Int,
        val titleCount: Int,
        val fullOverviewCount: Int,
        val segmentCount: Int,
        val globalCount: Int,
    )

    data class ImportResult(
        val revision: Long,
        val changed: Boolean,
        val counts: CorrectionExchange.MergeCounts,
    )

    class StaleRevisionException(val expected: Long, val actual: Long) :
        IllegalStateException("Translation revision changed from $expected to $actual")

    override fun onCreate(db: SQLiteDatabase) {
        createSchema(db)
        indexCorrectionSizes(db)
    }

    private fun indexCorrectionSizes(db: SQLiteDatabase) {
        // The capacity check should only scan small index entries, not full overview text.
        db.execSQL("CREATE INDEX IF NOT EXISTS correction_size ON correction(language,encoded_bytes)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        require(oldVersion in 1 until DATABASE_VERSION && newVersion == DATABASE_VERSION)
        // SQLiteOpenHelper invokes onUpgrade inside its schema migration transaction.
        createSchema(db)
        upgradeCorrectionSizes(db)
        migrateLegacyCorrections(db)
        indexCorrectionSizes(db)
    }

    private fun createSchema(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS correction(" +
                "language TEXT NOT NULL,kind TEXT NOT NULL,owner TEXT NOT NULL,match_source TEXT NOT NULL," +
                "source TEXT NOT NULL,target TEXT NOT NULL,row_revision INTEGER NOT NULL,encoded_bytes INTEGER NOT NULL," +
                "PRIMARY KEY(language,kind,owner,match_source))"
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS correction_owner ON correction(language,owner,kind)")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS automatic_cache(" +
                "language TEXT NOT NULL,fingerprint TEXT NOT NULL,owner TEXT NOT NULL,scene TEXT NOT NULL," +
                "source TEXT NOT NULL,target TEXT NOT NULL," +
                "PRIMARY KEY(language,fingerprint,owner,scene,source))"
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS automatic_cache_language ON automatic_cache(language,fingerprint)")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS active_pack(" +
                "language TEXT PRIMARY KEY,generation TEXT NOT NULL,fingerprint TEXT NOT NULL,policy TEXT NOT NULL)"
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS translation_meta(" +
                "language TEXT PRIMARY KEY,revision INTEGER NOT NULL DEFAULT 0," +
                "last_commit_id TEXT)"
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS legacy_unclassified(" +
                "owner TEXT NOT NULL,scene TEXT NOT NULL,source TEXT NOT NULL,target TEXT NOT NULL,kind INTEGER NOT NULL)"
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS translation_migration(" +
                "marker TEXT PRIMARY KEY,value TEXT NOT NULL)"
        )
    }

    private fun migrateLegacyCorrections(db: SQLiteDatabase) {
        val hasEntries = db.rawQuery(
            "SELECT 1 FROM sqlite_master WHERE type='table' AND name='entries'",
            null,
        ).use { it.moveToFirst() }
        if (!hasEntries) return
        ensureMeta(db, DEFAULT_LANGUAGE)
        val complete = db.rawQuery(
            "SELECT 1 FROM translation_migration WHERE marker=?",
            arrayOf(LEGACY_MIGRATION_MARKER),
        ).use { it.moveToFirst() }
        if (complete) return

        var revision = currentRevision(db, DEFAULT_LANGUAGE)
        db.rawQuery("SELECT owner,scene,source,target,kind FROM entries WHERE kind=2", null).use { cursor ->
            while (cursor.moveToNext()) {
                val owner = cursor.getString(0).orEmpty()
                val scene = cursor.getString(1).orEmpty()
                val source = cursor.getString(2).orEmpty()
                val target = cursor.getString(3).orEmpty()
                val record = runCatching {
                    when {
                        owner.startsWith("workshop:") && scene == "title" -> WorkshopCorrection.title(
                            DEFAULT_LANGUAGE, owner.removePrefix("workshop:"), source, target,
                        )
                        owner.startsWith("workshop:") && scene == "overview" -> WorkshopCorrection.overviewSegment(
                            DEFAULT_LANGUAGE, owner.removePrefix("workshop:"), source, target,
                        )
                        owner.isEmpty() && scene.isEmpty() -> WorkshopCorrection.globalSegment(DEFAULT_LANGUAGE, source, target)
                        else -> null
                    }
                }.getOrNull()
                if (record == null) {
                    db.execSQL(
                        "INSERT INTO legacy_unclassified(owner,scene,source,target,kind) VALUES(?,?,?,?,2)",
                        arrayOf(owner, scene, source, target),
                    )
                } else {
                    val existing = correction(db, record.key)
                    if (existing != null && (existing.source != record.source || existing.target != record.target)) {
                        db.execSQL(
                            "INSERT INTO legacy_unclassified(owner,scene,source,target,kind) VALUES(?,?,?,?,2)",
                            arrayOf(owner, scene, source, target),
                        )
                    } else if (existing == null) {
                        revision++
                        putCorrection(db, record.copy(rowRevision = revision), revision)
                    }
                }
            }
        }
        db.delete("automatic_cache", "language=?", arrayOf(DEFAULT_LANGUAGE))
        db.execSQL(
            "UPDATE translation_meta SET revision=? WHERE language=?",
            arrayOf<Any>(revision, DEFAULT_LANGUAGE),
        )
        db.execSQL(
            "INSERT OR REPLACE INTO translation_migration(marker,value) VALUES(?,?)",
            arrayOf(LEGACY_MIGRATION_MARKER, "complete"),
        )
    }

    private inline fun <T> transaction(block: (SQLiteDatabase) -> T): T {
        val db = writableDatabase
        db.beginTransaction()
        var failure: Throwable? = null
        try {
            val result = block(db)
            db.setTransactionSuccessful()
            return result
        } catch (error: Throwable) {
            failure = error
            throw error
        } finally {
            // SQLITE_FULL can already have rolled the transaction back. Keep the original cause.
            try {
                db.endTransaction()
            } catch (cleanup: android.database.sqlite.SQLiteException) {
                if (failure == null) throw cleanup
                failure.addSuppressed(cleanup)
            }
        }
    }

    fun memory(language: String, revision: Long, fingerprint: String): TranslationMemory {
        require(WorkshopCorrection.isLanguage(language)) { "Invalid translation language" }
        return object : TranslationMemory {
            override fun full(scope: TranslationScope): String? =
                if (sessionValid(language, revision, fingerprint)) this@TranslationDatabase.full(language, scope) else null

            override fun read(scope: TranslationScope, keys: List<String>): Map<String, String> =
                if (sessionValid(language, revision, fingerprint)) lookup(language, fingerprint, scope, keys, automatic = true) else emptyMap()

            override fun reviewed(scope: TranslationScope, keys: List<String>): Map<String, String> =
                if (sessionValid(language, revision, fingerprint)) lookup(language, fingerprint, scope, keys, automatic = false) else emptyMap()

            override fun save(scope: TranslationScope, values: Map<String, String>) {
                if (scope.scene != "comments" && values.isNotEmpty()) {
                    saveAutomatic(language, revision, fingerprint, mapOf(scope to values))
                }
            }

            override fun readTitles(keys: Map<TranslationScope, List<String>>): ScopedTranslations {
                if (!sessionValid(language, revision, fingerprint)) return emptyMap()
                return lookupTitles(language, fingerprint, keys)
            }

            override fun saveTitles(values: ScopedTranslations) {
                require(values.keys.all { it.scene == "title" })
                saveAutomatic(language, revision, fingerprint, values)
            }
        }
    }

    /** Fetch only names in the rendered window; never materialize overview documents here. */
    fun visibleTitles(language: String, revision: Long, fingerprint: String, ids: Set<String>): Map<String, String> {
        if (ids.isEmpty() || !sessionValid(language, revision, fingerprint)) return emptyMap()
        return buildMap {
            for (chunk in ids.filter(::isTranslationWorkshopId).chunked(100)) {
                val placeholders = chunk.joinToString(",") { "?" }
                val args = listOf(language, CorrectionKind.TITLE.name) + chunk.map(::workshopOwner)
                readableDatabase.rawQuery(
                    "SELECT owner,target FROM correction WHERE language=? AND kind=? AND owner IN ($placeholders) AND match_source=''",
                    args.toTypedArray(),
                ).use { cursor ->
                    while (cursor.moveToNext()) put(cursor.getString(0).removePrefix("workshop:"), cursor.getString(1))
                }
            }
        }
    }

    /** Join exact (owner, source) pairs, not a cross product of all visible names and owners. */
    private fun lookupTitles(
        language: String, fingerprint: String, keys: Map<TranslationScope, List<String>>,
    ): ScopedTranslations {
        require(keys.keys.all { it.scene == "title" })
        val global = lookup(language, fingerprint, TranslationScope("title"), keys.values.flatten(), automatic = false)
        val result = keys.mapValues { (_, texts) ->
            val values = mutableMapOf<String, String>()
            for (text in texts) global[text]?.let { values[text] = it }
            values
        }
        val pending = keys.flatMap { (scope, texts) -> texts.filterNot(global::containsKey).map { scope to it } }
        for (chunk in pending.chunked(100)) {
            val slots = chunk.mapIndexed { index, _ -> "($index,?,?)" }.joinToString(",")
            val args = chunk.flatMap { (scope, source) -> listOf(scope.namespace, source) } +
                listOf(language, cacheFingerprint(fingerprint))
            readableDatabase.rawQuery(
                "WITH requested(idx,owner,source) AS (VALUES $slots) " +
                    "SELECT r.idx,c.target FROM requested r JOIN automatic_cache c ON c.owner=r.owner AND c.source=r.source " +
                    "WHERE c.language=? AND c.fingerprint=? AND c.scene='title'",
                args.toTypedArray(),
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    val (scope, source) = chunk[cursor.getInt(0)]
                    result.getValue(scope)[source] = cursor.getString(1)
                }
            }
        }
        return result
    }

    fun full(language: String, scope: TranslationScope): String? {
        val workshopId = scope.workshopId.takeIf(::isTranslationWorkshopId) ?: return null
        return when (scope.scene) {
            "title" -> workshopTitle(language, workshopId)?.target
            "overview" -> if (scope.complete) workshopOverview(language, workshopId)?.target else null
            else -> null
        }
    }

    private fun lookup(
        language: String,
        fingerprint: String,
        scope: TranslationScope,
        keys: List<String>,
        automatic: Boolean,
    ): Map<String, String> {
        if (keys.isEmpty()) return emptyMap()
        val filtered = keys.filter { it.isNotEmpty() && it.length <= 4096 }.distinct()
        if (filtered.isEmpty()) return emptyMap()
        val result = linkedMapOf<String, String>()
        for (chunk in filtered.chunked(100)) {
            val placeholders = chunk.joinToString(",") { "?" }
            val owner = scope.owner.takeIf { it.startsWith("workshop:") }.orEmpty()
            val segmentFilter = if (scope.scene == "overview")
                "AND ((kind=? AND owner='') OR (kind=? AND owner=?))"
            else "AND kind=? AND owner=''"
            val segmentArgs = if (scope.scene == "overview") {
                listOf(language, CorrectionKind.GLOBAL_SEGMENT.name, CorrectionKind.OVERVIEW_SEGMENT.name, owner) + chunk
            } else {
                listOf(language, CorrectionKind.GLOBAL_SEGMENT.name) + chunk
            }
            readableDatabase.rawQuery(
                "SELECT match_source,target,owner FROM correction WHERE language=? $segmentFilter AND match_source IN ($placeholders) " +
                    "ORDER BY length(owner)",
                segmentArgs.toTypedArray(),
            ).use { cursor -> while (cursor.moveToNext()) result[cursor.getString(0)] = cursor.getString(1) }
            if (!automatic || fingerprint.isEmpty()) continue
            val misses = chunk.filterNot(result::containsKey)
            if (misses.isEmpty()) continue
            val cacheSlots = misses.joinToString(",") { "?" }
            val args = listOf(language, cacheFingerprint(fingerprint), scope.namespace, scope.scene) + misses
            readableDatabase.rawQuery(
                "SELECT source,target FROM automatic_cache WHERE language=? AND fingerprint=? AND owner=? AND scene=? AND source IN ($cacheSlots)",
                args.toTypedArray(),
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    val source = cursor.getString(0)
                    val target = cursor.getString(1)
                    if (WorkshopReview.cacheable(scope.scene, language, source, target)) result[source] = target
                }
            }
        }
        return result
    }

    // This runs on each lookup. Do not compute settings-page statistics on the hot path.
    private fun sessionValid(language: String, revision: Long, fingerprint: String): Boolean =
        readableDatabase.rawQuery(
            "SELECT 1 FROM active_pack JOIN translation_meta USING(language) " +
                "WHERE language=? AND revision=? AND fingerprint=?",
            arrayOf(language, revision.toString(), fingerprint),
        ).use { it.moveToFirst() }

    private fun saveAutomatic(
        language: String,
        expectedRevision: Long,
        fingerprint: String,
        groups: ScopedTranslations,
    ) {
        if (fingerprint.isEmpty() || groups.isEmpty()) return
        transaction { db ->
            ensureMeta(db, language)
            if (currentRevision(db, language) != expectedRevision) return@transaction
            val active = activePack(db, language)
            if (active == null || active.fingerprint != fingerprint) return@transaction
            val cacheKey = cacheFingerprint(fingerprint)
            db.compileStatement(
                "INSERT OR REPLACE INTO automatic_cache(language,fingerprint,owner,scene,source,target) VALUES(?,?,?,?,?,?)"
            ).use { sql ->
                sql.bindString(1, language)
                sql.bindString(2, cacheKey)
                for ((scope, values) in groups) {
                    sql.bindString(3, scope.namespace)
                    sql.bindString(4, scope.scene)
                    for ((source, target) in values) {
                        if (source.isEmpty() || source.length > 4096 || target.isEmpty()) continue
                        sql.bindString(5, source)
                        sql.bindString(6, target)
                        sql.executeInsert()
                    }
                }
            }
            db.execSQL(
                "DELETE FROM automatic_cache WHERE rowid IN (" +
                    "SELECT rowid FROM automatic_cache WHERE language=? ORDER BY rowid DESC LIMIT -1 OFFSET 12000)",
                arrayOf(language),
            )
        }
    }

    fun saveCorrection(record: WorkshopCorrection, expectedRevision: Long? = null): Long = transaction { db ->
        ensureMeta(db, record.language)
        val current = currentRevision(db, record.language)
        if (expectedRevision != null && current != expectedRevision) throw StaleRevisionException(expectedRevision, current)
        val existing = correction(db, record.key)
        if (existing != null && existing.source == record.source && existing.target == record.target) return@transaction current
        val next = current + 1
        putCorrection(db, record, next)
        db.correctionSize(record.language).requireWritable()
        setRevision(db, record.language, next)
        next
    }

    fun deleteCorrection(key: CorrectionKey, expectedRevision: Long? = null): Long = transaction { db ->
        ensureMeta(db, key.language)
        val current = currentRevision(db, key.language)
        if (expectedRevision != null && current != expectedRevision) throw StaleRevisionException(expectedRevision, current)
        if (correction(db, key) == null) return@transaction current
        val next = current + 1
        deleteCorrection(db, key)
        setRevision(db, key.language, next)
        next
    }

    fun commitImport(
        language: String,
        expectedRevision: Long,
        records: Collection<WorkshopCorrection>,
        operationId: String,
    ): ImportResult = transaction { db ->
        require(records.all { it.language == language }) { "Import contains another language" }
        val incoming = records.associateBy { it.key }.values.toList()
        ensureMeta(db, language)
        val currentRevision = currentRevision(db, language)
        if (currentRevision != expectedRevision) throw StaleRevisionException(expectedRevision, currentRevision)
        val current = corrections(db, language)
        val plan = CorrectionExchange.mergePlan(current, incoming)
        if (plan.changes.isEmpty()) {
            setRevision(db, language, currentRevision, operationId)
            return@transaction ImportResult(currentRevision, false, plan.counts)
        }

        val next = currentRevision + 1
        for (change in plan.changes) {
            putCorrection(db, change.after, next)
        }
        db.correctionSize(language).requireWritable()
        setRevision(db, language, next, operationId)
        ImportResult(next, true, plan.counts)
    }

    fun activatePack(
        language: String,
        generation: String,
        fingerprint: String,
        policy: String,
        expectedRevision: Long,
        mergeCorrections: Collection<WorkshopCorrection> = emptyList(),
        operationId: String? = null,
    ): Long = transaction { db ->
        require(generation.isNotBlank() && fingerprint.isNotBlank() && policy.isNotBlank())
        require(mergeCorrections.all { it.language == language }) { "Pack corrections contain another language" }
        ensureMeta(db, language)
        val current = currentRevision(db, language)
        if (current != expectedRevision) throw StaleRevisionException(expectedRevision, current)
        val previous = activePack(db, language)
        val changedCorrections = if (mergeCorrections.isEmpty()) emptyList() else {
            val incoming = mergeCorrections.associateBy { it.key }.values
            CorrectionExchange.mergePlan(corrections(db, language), incoming).changes.map { it.after }
        }
        val pointerChanged = previous == null || previous.generation != generation ||
            previous.fingerprint != fingerprint || previous.policy != policy
        val fingerprintChanged = previous?.fingerprint != fingerprint
        if (!pointerChanged && changedCorrections.isEmpty()) return@transaction current
        val next = current + 1
        db.execSQL(
            "INSERT OR REPLACE INTO active_pack(language,generation,fingerprint,policy) VALUES(?,?,?,?)",
            arrayOf(language, generation, fingerprint, policy),
        )
        if (fingerprintChanged) db.delete("automatic_cache", "language=?", arrayOf(language))
        for (record in changedCorrections) putCorrection(db, record, next)
        db.correctionSize(language).requireWritable()
        setRevision(db, language, next, operationId)
        next
    }

    fun removePack(language: String): Long = transaction { db ->
        ensureMeta(db, language)
        val current = currentRevision(db, language)
        val hadPack = db.delete("active_pack", "language=?", arrayOf(language)) > 0
        val cacheRows = db.delete("automatic_cache", "language=?", arrayOf(language))
        if (!hadPack && cacheRows == 0) return@transaction current
        val next = current + 1
        setRevision(db, language, next)
        next
    }

    fun clearAutomatic(language: String): Int = transaction { db ->
        // Fence in-flight writes even if the cache happened to be empty at the time of the request.
        db.execSQL("UPDATE translation_meta SET revision=revision+1 WHERE language=?", arrayOf(language))
        db.delete("automatic_cache", "language=?", arrayOf(language))
    }

    fun activePack(language: String): ActivePack? = activePack(readableDatabase, language)

    fun metadata(language: String): LanguageMetadata = readMetadata(language)

    fun languagesWithCorrections(): Set<String> = readableDatabase.rawQuery(
        "SELECT DISTINCT language FROM correction ORDER BY language", null,
    ).use { cursor -> buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) } }

    fun workshopTitle(language: String, workshopId: String): WorkshopCorrection? =
        correction(CorrectionKey(language, CorrectionKind.TITLE, workshopOwner(workshopId), ""))

    fun workshopOverview(language: String, workshopId: String): WorkshopCorrection? =
        correction(CorrectionKey(language, CorrectionKind.OVERVIEW_FULL, workshopOwner(workshopId), ""))

    fun workshopSegments(language: String, workshopId: String, sources: List<String>): Map<String, WorkshopCorrection> =
        segmentCorrections(language, CorrectionKind.OVERVIEW_SEGMENT, workshopOwner(workshopId), sources)

    fun globalSegments(language: String, sources: List<String>): Map<String, WorkshopCorrection> =
        segmentCorrections(language, CorrectionKind.GLOBAL_SEGMENT, "", sources)

    fun correctionSize(language: String) = readableDatabase.correctionSize(language)

    fun corrections(language: String): List<WorkshopCorrection> = corrections(readableDatabase, language)

    /** Keep cursor ownership outside the sequence so a cancelled or failed writer always closes it. */
    fun withCorrections(language: String, consume: (Sequence<WorkshopCorrection>) -> Unit) {
        readCorrections(readableDatabase, language, consume)
    }

    private fun <T> readCorrections(db: SQLiteDatabase, language: String, consume: (Sequence<WorkshopCorrection>) -> T): T =
        db.rawQuery(
            "SELECT kind,owner,match_source,source,target,row_revision FROM correction WHERE language=? ORDER BY kind,owner,match_source",
            arrayOf(language),
        ).use { cursor ->
            consume(generateSequence {
                if (!cursor.moveToNext()) return@generateSequence null
                val key = CorrectionKey(language, CorrectionKind.valueOf(cursor.getString(0)), cursor.getString(1), cursor.getString(2))
                WorkshopCorrection(key, cursor.getString(3), cursor.getString(4), cursor.getLong(5))
            })
        }

    private fun correction(key: CorrectionKey): WorkshopCorrection? = correction(readableDatabase, key)

    private fun correction(db: SQLiteDatabase, key: CorrectionKey): WorkshopCorrection? = db.rawQuery(
        "SELECT source,target,row_revision FROM correction WHERE language=? AND kind=? AND owner=? AND match_source=?",
        arrayOf(key.language, key.kind.name, key.owner, key.matchSource),
    ).use { cursor ->
        if (!cursor.moveToFirst()) null else WorkshopCorrection(key, cursor.getString(0), cursor.getString(1), cursor.getLong(2))
    }

    private fun segmentCorrections(
        language: String,
        kind: CorrectionKind,
        owner: String,
        sources: List<String>,
    ): Map<String, WorkshopCorrection> {
        val result = linkedMapOf<String, WorkshopCorrection>()
        for (chunk in sources.distinct().chunked(100)) {
            if (chunk.isEmpty()) continue
            val placeholders = chunk.joinToString(",") { "?" }
            val args = listOf(language, kind.name, owner) + chunk
            readableDatabase.rawQuery(
                "SELECT match_source,source,target,row_revision FROM correction WHERE language=? AND kind=? AND owner=? AND match_source IN ($placeholders)",
                args.toTypedArray(),
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    val match = cursor.getString(0)
                    val key = CorrectionKey(language, kind, owner, match)
                    result[match] = WorkshopCorrection(key, cursor.getString(1), cursor.getString(2), cursor.getLong(3))
                }
            }
        }
        return result
    }

    private fun readMetadata(language: String): LanguageMetadata {
        val db = readableDatabase
        val revision = currentRevision(db, language)
        val pack = activePack(db, language)
        val counts = IntArray(5)
        db.rawQuery(
            "SELECT kind,count(*) FROM correction WHERE language=? GROUP BY kind",
            arrayOf(language),
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val count = cursor.getInt(1)
                when (CorrectionKind.valueOf(cursor.getString(0))) {
                    CorrectionKind.TITLE -> counts[0] = count
                    CorrectionKind.OVERVIEW_FULL -> counts[1] = count
                    CorrectionKind.OVERVIEW_SEGMENT -> counts[2] = count
                    CorrectionKind.GLOBAL_SEGMENT -> counts[3] = count
                }
                counts[4] += count
            }
        }
        return LanguageMetadata(
            language, revision, pack?.generation, pack?.fingerprint, pack?.policy,
            counts[4], counts[0], counts[1], counts[2], counts[3],
        )
    }

    private fun activePack(db: SQLiteDatabase, language: String): ActivePack? = db.rawQuery(
        "SELECT generation,fingerprint,policy FROM active_pack WHERE language=?",
        arrayOf(language),
    ).use { cursor ->
        if (!cursor.moveToFirst()) null else ActivePack(language, cursor.getString(0), cursor.getString(1), cursor.getString(2))
    }

    private fun corrections(db: SQLiteDatabase, language: String): List<WorkshopCorrection> =
        readCorrections(db, language) { it.toList() }

    private fun putCorrection(db: SQLiteDatabase, record: WorkshopCorrection, revision: Long) {
        db.execSQL(
            "INSERT OR REPLACE INTO correction(language,kind,owner,match_source,source,target,row_revision,encoded_bytes) " +
                "VALUES(?,?,?,?,?,?,?,?)",
            arrayOf<Any>(record.language, record.key.kind.name, record.key.owner, record.key.matchSource,
                record.source, record.target, revision, CorrectionExchange.encodedBytes(record)),
        )
    }

    private fun deleteCorrection(db: SQLiteDatabase, key: CorrectionKey) {
        db.delete(
            "correction",
            "language=? AND kind=? AND owner=? AND match_source=?",
            arrayOf(key.language, key.kind.name, key.owner, key.matchSource),
        )
    }

    private fun ensureMeta(db: SQLiteDatabase, language: String) {
        require(WorkshopCorrection.isLanguage(language)) { "Invalid translation language" }
        db.execSQL(
            "INSERT OR IGNORE INTO translation_meta(language,revision) VALUES(?,0)",
            arrayOf(language),
        )
    }

    private fun currentRevision(db: SQLiteDatabase, language: String): Long = db.rawQuery(
        "SELECT revision FROM translation_meta WHERE language=?",
        arrayOf(language),
    ).use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else 0L }

    fun lastCommit(language: String): String? = readableDatabase.rawQuery(
        "SELECT last_commit_id FROM translation_meta WHERE language=?", arrayOf(language),
    ).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }

    private fun setRevision(db: SQLiteDatabase, language: String, revision: Long, commitId: String? = null) {
        db.execSQL(
            "UPDATE translation_meta SET revision=?,last_commit_id=COALESCE(?,last_commit_id) WHERE language=?",
            arrayOf<Any?>(revision, commitId, language),
        )
    }

    private fun workshopOwner(workshopId: String): String {
        require(isTranslationWorkshopId(workshopId)) { "Invalid workshop id" }
        return "workshop:$workshopId"
    }

    companion object {
        // The active pointer must remain valid when only the APK engine changes.
        internal fun cacheFingerprint(resources: String) = "${TranslationTrust.ENGINE_FINGERPRINT}:$resources"

        private const val DATABASE_NAME = "translation-memory.db"
        private const val DATABASE_VERSION = 6
        const val DEFAULT_LANGUAGE = "zh-Hans"
        private const val LEGACY_MIGRATION_MARKER = "legacy-entries-v2"
    }
}
