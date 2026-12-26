package app.com.tmlpocket.feature.launcher

import android.database.sqlite.SQLiteDatabase
import app.com.tmlpocket.feature.mods.CorrectionExchange
import app.com.tmlpocket.feature.mods.CorrectionKey
import app.com.tmlpocket.feature.mods.CorrectionKind
import app.com.tmlpocket.feature.mods.WorkshopCorrection

/** Runs inside SQLiteOpenHelper's upgrade transaction. Never trim an oversized existing language. */
internal fun upgradeCorrectionSizes(db: SQLiteDatabase) {
    val hasSizes = db.rawQuery("PRAGMA table_info(correction)", null).use { cursor ->
        val name = cursor.getColumnIndexOrThrow("name")
        while (cursor.moveToNext()) if (cursor.getString(name) == "encoded_bytes") return@use true
        false
    }
    if (hasSizes) return
    db.execSQL("ALTER TABLE correction ADD COLUMN encoded_bytes INTEGER NOT NULL DEFAULT 0")
    // Preserve the original language, kind, owner, source, target and revision of old invalid rows.
    db.execSQL("CREATE TABLE correction_quarantine AS SELECT * FROM correction WHERE 0")
    db.compileStatement("UPDATE correction SET encoded_bytes=? WHERE rowid=?").use { update ->
        db.rawQuery(
            "SELECT rowid,language,kind,owner,match_source,source,target FROM correction ORDER BY rowid", null,
        ).use { rows ->
            while (rows.moveToNext()) {
                val record = try {
                    val key = CorrectionKey(rows.getString(1), CorrectionKind.valueOf(rows.getString(2)),
                        rows.getString(3), rows.getString(4))
                    WorkshopCorrection(key, rows.getString(5), rows.getString(6))
                } catch (_: IllegalArgumentException) {
                    // Older versions accepted out-of-range IDs. Never reinterpret them as global.
                    continue
                }
                update.bindLong(1, CorrectionExchange.encodedBytes(record).toLong())
                update.bindLong(2, rows.getLong(0))
                check(update.executeUpdateDelete() == 1)
            }
        }
    }
    db.execSQL("INSERT INTO correction_quarantine SELECT * FROM correction WHERE encoded_bytes=0")
    db.execSQL("DELETE FROM correction WHERE encoded_bytes=0")
}

/** Query the final set in the same transaction as writes, so replacements never count twice. */
internal fun SQLiteDatabase.correctionSize(language: String): CorrectionSize = rawQuery(
    "SELECT count(*),coalesce(sum(encoded_bytes),0) FROM correction WHERE language=?", arrayOf(language),
).use { cursor ->
    check(cursor.moveToFirst())
    CorrectionSize(cursor.getLong(0), cursor.getLong(1))
}
