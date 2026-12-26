package app.com.tmlpocket.feature.launcher

import app.com.tmlpocket.feature.mods.CorrectionExchange
import app.com.tmlpocket.feature.mods.WorkshopCorrection
import java.io.StringWriter
import java.util.zip.ZipFile
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CorrectionSnapshotTest {
    @get:Rule val temp = TemporaryFolder()

    private fun size(rows: List<WorkshopCorrection>) = rows.fold(CorrectionSize()) { total, row ->
        total.adding(CorrectionExchange.encodedBytes(row))
    }

    @Test fun escapedUtf8AndLineTerminatorsMatchTheActualExport() {
        val record = WorkshopCorrection.overviewFull("es", "42", "A \"tool\"\r\nB", "Útil \"A\"\nB")
        val output = StringWriter().also { CorrectionExchange.encodeSorted(it, sequenceOf(record)) }.toString()
        assertTrue(output.endsWith("\n"))
        assertEquals(output.toByteArray().size, CorrectionExchange.encodedBytes(record))
        assertEquals(record, CorrectionExchange.decodeCompletePackage(output.reader(), "es").records.single())
    }

    @Test fun bothLimitsAreInclusiveAndIndependent() {
        val limit = CorrectionSize(CorrectionExchange.MAX_ROWS.toLong(), CorrectionExchange.MAX_FILE_BYTES.toLong())
        limit.requireWritable()
        for (excess in listOf(limit.copy(rows = limit.rows + 1), limit.copy(bytes = limit.bytes + 1))) {
            assertEquals(CorrectionSize.LIMIT_MESSAGE, assertThrows(TranslationFailure::class.java) {
                excess.requireWritable()
            }.key)
        }
    }

    @Test fun previewUsesFinalSizeAfterAllReplacementsAndRejectsOverflowBeforeProbing() {
        val old = WorkshopCorrection.overviewFull("es", "42", "Original", "a".repeat(400))
        val smaller = old.copy(target = "Item")
        val added = WorkshopCorrection.title("es", "1", "A", "Name")
        val maximum = CorrectionSize(99_999, CorrectionExchange.MAX_FILE_BYTES.toLong())
        val input = CorrectionExchange.DecodeResult("es", listOf(added), emptyList(), 0, false)
        for (complete in listOf(false, true)) {
            assertThrows(TranslationFailure::class.java) {
                importPreview("op", "pack", complete, listOf(old), input, maximum)
            }
            val fits = input.copy(records = listOf(added, smaller))
            val preview = importPreview("op", "pack", complete, listOf(old), fits, maximum)
            assertEquals(1, preview.added)
            assertEquals(1, preview.overwritten)
            assertThrows(TranslationFailure::class.java) {
                importPreview("op", "pack", complete, listOf(old), fits, maximum.copy(rows = 100_000))
            }
        }
    }

    @Test fun twoLegalBatchesCannotOverflowASingleSnapshotAndOldDataCanBeSavedInParts() {
        val source = "a".repeat(220_000)
        val target = "b".repeat(220_000)
        val records = (1..40).map { WorkshopCorrection.overviewFull("es", it.toString(), source, target) }
        records.chunked(20).forEach { size(it).requireWritable() }
        val combined = size(records)
        assertThrows(TranslationFailure::class.java) { combined.requireWritable() }
        val backup = temp.newFile()
        CorrectionBackup.write(backup, "es", combined, records.asSequence()) {}
        ZipFile(backup).use { zip ->
            assertEquals(2, zip.size())
            val ids = zip.entries().asSequence().flatMap { entry ->
                assertTrue(entry.name.endsWith(".jsonl"))
                assertTrue(entry.size <= CorrectionExchange.MAX_FILE_BYTES)
                zip.getInputStream(entry).reader().use {
                    CorrectionExchange.decodeCompletePackage(it, "es").records.map { row -> row.workshopId }
                }
            }.toList()
            assertEquals(records.map { it.workshopId }, ids)
        }
    }
}
