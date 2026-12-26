package app.com.tmlpocket.feature.launcher

import app.com.tmlpocket.feature.mods.CorrectionExchange
import app.com.tmlpocket.feature.mods.WorkshopCorrection
import java.io.File
import java.io.InputStreamReader
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** Size of one language's canonical JSONL, including the LF after every row. */
internal data class CorrectionSize(val rows: Long = 0, val bytes: Long = 0) {
    val fits get() = rows <= CorrectionExchange.MAX_ROWS && bytes <= CorrectionExchange.MAX_FILE_BYTES

    fun adding(lineBytes: Int) = CorrectionSize(rows + 1, bytes + lineBytes)

    /** Preview only. SQLite rechecks the actual final rows before committing. */
    fun afterMerge(changes: List<CorrectionExchange.MergeEntry>): CorrectionSize {
        var count = rows
        var total = bytes
        for (change in changes) {
            val previous = change.before
            if (previous == null) count++ else total -= CorrectionExchange.encodedBytes(previous)
            total += CorrectionExchange.encodedBytes(change.after)
        }
        return CorrectionSize(count, total)
    }

    fun requireWritable() {
        if (!fits) throw TranslationFailure(LIMIT_MESSAGE)
    }

    companion object {
        const val LIMIT_MESSAGE = "Corrections exceed 16 MiB or 100,000 rows. Export corrections before reducing the total."
    }
}

/** Only pre-limit databases need this recovery format. Each entry is an ordinary importable JSONL. */
internal object CorrectionBackup {
    fun write(
        file: File, language: String, expected: CorrectionSize, records: Sequence<WorkshopCorrection>,
        checkCancelled: () -> Unit,
    ) {
        require(!expected.fits)
        var total = CorrectionSize()
        var part = CorrectionSize()
        var parts = 0
        ZipOutputStream(file.outputStream().buffered()).use { zip ->
            for (record in records) {
                checkCancelled()
                require(record.language == language)
                val line = CorrectionExchange.encodedLine(record).toByteArray(Charsets.UTF_8)
                require(line.size - 1 <= CorrectionExchange.MAX_LINE_BYTES)
                if (part.rows == 0L || !part.adding(line.size).fits) {
                    if (parts > 0) zip.closeEntry()
                    val number = (++parts).toString().padStart(4, '0')
                    zip.putNextEntry(ZipEntry("translations-$language-$number.jsonl").apply { time = 0L })
                    part = CorrectionSize()
                }
                zip.write(line)
                part = part.adding(line.size)
                total = total.adding(line.size)
            }
        }
        check(total == expected)
        ZipFile(file).use { zip ->
            check(zip.size() == parts)
            var rows = 0L
            for (entry in zip.entries()) {
                checkCancelled()
                require(entry.size in 1L..CorrectionExchange.MAX_FILE_BYTES.toLong())
                InputStreamReader(zip.getInputStream(entry), Charsets.UTF_8.newDecoder()).use { reader ->
                    rows += CorrectionExchange.decodeCompletePackage(reader, language).records.size
                }
            }
            check(rows == expected.rows)
        }
    }
}
