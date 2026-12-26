package app.com.tmlpocket.feature.mods

import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.Reader
import java.io.Writer
import org.json.JSONObject

internal object CorrectionExchange {
    const val MAX_FILE_BYTES = 16 * 1024 * 1024
    const val MAX_LINE_BYTES = 4 * 1024 * 1024
    const val MAX_ROWS = 100_000

    data class InvalidRow(val line: Int, val reason: String)

    data class DecodeResult(
        val language: String,
        val records: List<WorkshopCorrection>,
        val invalid: List<InvalidRow>,
        val duplicates: Int,
        val legacyLanguage: Boolean,
    )

    data class MergeEntry(
        val key: CorrectionKey,
        val before: WorkshopCorrection?,
        val after: WorkshopCorrection,
    )

    data class MergeCounts(
        val added: Int,
        val overwritten: Int,
        val identical: Int,
        val invalid: Int = 0,
    )

    data class MergePlan(
        val counts: MergeCounts,
        val changes: List<MergeEntry>,
    )

    fun decode(
        reader: Reader,
        expectedLanguage: String? = null,
        allowInvalidRows: Boolean = false,
    ): DecodeResult = decodeRows(reader, expectedLanguage, allowInvalidRows, complete = false)

    fun decodeCompletePackage(reader: Reader, expectedLanguage: String): DecodeResult =
        decodeRows(reader, expectedLanguage, allowInvalidRows = false, complete = true)

    private fun decodeRows(
        reader: Reader, expectedLanguage: String?, allowInvalidRows: Boolean, complete: Boolean,
    ): DecodeResult {
        require(expectedLanguage == null || WorkshopCorrection.isLanguage(expectedLanguage)) { "Invalid expected language" }
        val buffered = if (reader is BufferedReader) reader else reader.buffered()
        val records = linkedMapOf<CorrectionKey, WorkshopCorrection>()
        val invalid = mutableListOf<InvalidRow>()
        var seenLanguage: String? = expectedLanguage
        var duplicates = 0
        var legacyLanguage = false
        var rows = 0
        var bytes = 0L
        buffered.forEachLine { rawLine ->
            rows++
            require(rows <= MAX_ROWS) { "Too many correction rows" }
            val lineBytes = rawLine.toByteArray(Charsets.UTF_8).size
            require(lineBytes <= MAX_LINE_BYTES) { "Correction row is too large" }
            bytes += lineBytes + 1L
            require(bytes <= MAX_FILE_BYTES) { "Correction file is too large" }
            if (rows == 1 && rawLine.startsWith('\uFEFF')) throw IllegalArgumentException("UTF-8 BOM is not allowed")
            val record = try {
                val fields = strictRow(rawLine) { language ->
                    if (seenLanguage != null && seenLanguage != language) throw MixedLanguages()
                    seenLanguage = language
                }
                val parsed = parseLine(fields, expectedLanguage, complete)
                if ("language" !in fields) legacyLanguage = true
                parsed
            } catch (mixed: MixedLanguages) {
                throw mixed
            } catch (error: Exception) {
                if (!allowInvalidRows) throw IllegalArgumentException("Invalid correction row $rows", error)
                invalid += InvalidRow(rows, "Invalid correction row")
                return@forEachLine
            }
            if (records.put(record.key, record) != null) duplicates++
        }
        return DecodeResult(
            seenLanguage ?: expectedLanguage.orEmpty(),
            records.values.toList(),
            invalid,
            duplicates,
            legacyLanguage,
        )
    }

    private class MixedLanguages : IllegalArgumentException("Mixed correction languages are not allowed")
    private val rowFields = setOf("language", "scene", "mode", "workshopId", "source", "target", "origin")

    // Check explicit languages even on rows that will be rejected for a bad field.
    // Android's JSONObject would accept trailing data and coerce non-string values.
    private fun strictRow(line: String, onLanguage: (String) -> Unit): Map<String, String> {
        require(!line.startsWith('\uFEFF'))
        val data = mutableMapOf<String, String>()
        var valid = true
        JsonReader(line.reader()).use { input ->
            input.strictness = Strictness.STRICT
            input.beginObject()
            while (input.hasNext()) {
                val key = input.nextName()
                if (input.peek() != JsonToken.STRING) {
                    valid = false
                    input.skipValue()
                    continue
                }
                val value = input.nextString()
                if (key == "language" && WorkshopCorrection.isLanguage(value)) onLanguage(value)
                if (key !in rowFields || data.put(key, value) != null) valid = false
            }
            input.endObject()
            require(input.peek() == JsonToken.END_DOCUMENT && valid)
        }
        return data
    }

    fun encode(writer: Writer, records: Sequence<WorkshopCorrection>) {
        encodeSorted(
            writer,
            records.sortedWith(compareBy<WorkshopCorrection>(
                { it.language },
                { it.key.kind.ordinal },
                { it.key.owner },
                { it.key.matchSource },
                { it.source },
            )),
        )
    }

    // Count the actual JSON escapes, UTF-8 bytes and mandatory LF, not UTF-16 code units.
    fun encodedLine(record: WorkshopCorrection): String = toJson(record).toString() + "\n"

    fun encodedBytes(record: WorkshopCorrection): Int = encodedLine(record).toByteArray(Charsets.UTF_8).size

    /** Writes an already-stably-sorted sequence without buffering the full correction set. */
    fun encodeSorted(writer: Writer, records: Sequence<WorkshopCorrection>) {
        val buffered = if (writer is BufferedWriter) writer else writer.buffered()
        records.forEach { buffered.write(encodedLine(it)) }
        buffered.flush()
    }

    fun mergePlan(
        current: Collection<WorkshopCorrection>,
        incoming: Collection<WorkshopCorrection>,
        invalidCount: Int = 0,
    ): MergePlan {
        val before = current.associateBy { it.key }
        var added = 0
        var overwritten = 0
        var identical = 0
        val changes = mutableListOf<MergeEntry>()
        for (record in incoming) {
            val old = before[record.key]
            when {
                old == null -> {
                    added++
                    changes += MergeEntry(record.key, null, record)
                }
                old.source == record.source && old.target == record.target -> identical++
                else -> {
                    overwritten++
                    changes += MergeEntry(record.key, old, record)
                }
            }
        }
        return MergePlan(MergeCounts(added, overwritten, identical, invalidCount), changes)
    }

    private fun parseLine(fields: Map<String, String>, expectedLanguage: String?, complete: Boolean): WorkshopCorrection {
        val source = requireNotNull(fields["source"])
        val target = requireNotNull(fields["target"])
        val workshopId = fields["workshopId"]
        val scene = fields["scene"]
        val mode = fields["mode"]
        if (complete) require("language" in fields && scene != null && mode != null)
        val language = fields["language"] ?: expectedLanguage
            ?: throw IllegalArgumentException("Legacy correction has no language")

        return when {
            scene == "title" -> {
                require(workshopId != null) { "Title correction requires workshopId" }
                require(mode == null || mode == "full") { "Invalid title correction mode" }
                WorkshopCorrection.title(language, workshopId, source, target)
            }
            scene == "overview" -> {
                require(workshopId != null) { "Overview correction requires workshopId" }
                when (mode ?: "segment") {
                    "full" -> WorkshopCorrection.overviewFull(language, workshopId, source, target)
                    "segment" -> WorkshopCorrection.overviewSegment(language, workshopId, source, target)
                    else -> throw IllegalArgumentException("Invalid overview correction mode")
                }
            }
            scene == "global" -> {
                require(workshopId == null) { "Global correction must not have workshopId" }
                require(mode == null || mode == "segment") { "Invalid global correction mode" }
                WorkshopCorrection.globalSegment(language, source, target)
            }
            scene == null && mode == null && workshopId == null -> WorkshopCorrection.globalSegment(language, source, target)
            else -> throw IllegalArgumentException("Unknown correction scene")
        }
    }

    private fun toJson(record: WorkshopCorrection): JSONObject = JSONObject()
        .put("language", record.language)
        .put("scene", when (record.key.kind) {
            CorrectionKind.TITLE -> "title"
            CorrectionKind.OVERVIEW_FULL, CorrectionKind.OVERVIEW_SEGMENT -> "overview"
            CorrectionKind.GLOBAL_SEGMENT -> "global"
        })
        .put("mode", if (record.key.kind == CorrectionKind.OVERVIEW_SEGMENT || record.key.kind == CorrectionKind.GLOBAL_SEGMENT) "segment" else "full")
        .apply { record.workshopId?.let { put("workshopId", it) } }
        .put("source", record.source)
        .put("target", record.target)
}
