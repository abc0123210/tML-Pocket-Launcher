package app.com.tmlpocket.feature.mods

import java.io.StringReader
import java.io.StringWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CorrectionExchangeTest {
    @Test fun decodesLastValidDuplicateAndCountsInvalidRows() {
        val input = listOf(
            "{\"language\":\"zh-Hans\",\"scene\":\"global\",\"mode\":\"segment\",\"source\":\"Required items\",\"target\":\"Needed items\"}",
            "not json",
            "{\"language\":\"zh-Hans\",\"scene\":\"global\",\"mode\":\"segment\",\"source\":\"Required items\",\"target\":\"Required translated items\"}",
        ).joinToString("\n")
        val result = CorrectionExchange.decode(StringReader(input), allowInvalidRows = true)
        assertEquals(1, result.records.size)
        assertEquals("Required translated items", result.records.single().target)
        assertEquals(1, result.invalid.size)
        assertEquals(1, result.duplicates)
        assertEquals(false, result.legacyLanguage)
    }

    @Test fun rejectsMixedLanguagesAndBom() {
        val mixed = """{"language":"zh-Hans","source":"A","target":"Alpha"}
{"language":"ru","source":"B","target":"Beta"}"""
        assertThrows(IllegalArgumentException::class.java) { CorrectionExchange.decode(StringReader(mixed)) }
        assertThrows(IllegalArgumentException::class.java) {
            CorrectionExchange.decode(StringReader("\uFEFF{\"language\":\"zh-Hans\",\"source\":\"A\",\"target\":\"Alpha\"}"))
        }
    }

    @Test fun rejectsLanguageChangesAfterLegacyRowsAndInvalidSkippedRows() {
        val legacyThenRussian = """{"source":"A","target":"Alpha"}
{"language":"ru","source":"B","target":"Beta"}"""
        assertThrows(IllegalArgumentException::class.java) {
            CorrectionExchange.decode(StringReader(legacyThenRussian), expectedLanguage = "zh-Hans", allowInvalidRows = true)
        }
        val invalidThenRussian = """{"language":"zh-Hans","scene":"unknown","source":"A","target":"Alpha"}
{"language":"ru","source":"B","target":"Beta"}"""
        assertThrows(IllegalArgumentException::class.java) {
            CorrectionExchange.decode(StringReader(invalidThenRussian), allowInvalidRows = true)
        }
    }

    @Test fun mapsLegacyRowsOnlyWithExpectedLanguage() {
        val legacy = "{\"source\":\"Required items\",\"target\":\"Needed items\"}"
        assertThrows(IllegalArgumentException::class.java) { CorrectionExchange.decode(StringReader(legacy)) }
        val result = CorrectionExchange.decode(StringReader(legacy), expectedLanguage = "zh-Hans")
        assertEquals(CorrectionKind.GLOBAL_SEGMENT, result.records.single().key.kind)
        assertEquals(true, result.legacyLanguage)
    }

    @Test fun rejectsExplicitWrongLanguageEvenWhenSkippingInvalidRows() {
        val input = "{\"language\":\"ru\",\"source\":\"A\",\"target\":\"Alpha\"}"
        assertThrows(IllegalArgumentException::class.java) {
            CorrectionExchange.decode(StringReader(input), expectedLanguage = "zh-Hans", allowInvalidRows = true)
        }
    }

    @Test fun rejectsNumericWorkshopIdAndMissingSceneWithWorkshopId() {
        assertThrows(IllegalArgumentException::class.java) {
            CorrectionExchange.decode(StringReader("{\"language\":\"zh-Hans\",\"scene\":\"title\",\"workshopId\":123,\"source\":\"A\",\"target\":\"Alpha\"}"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            CorrectionExchange.decode(StringReader("{\"language\":\"zh-Hans\",\"workshopId\":\"123\",\"source\":\"A\",\"target\":\"Alpha\"}"))
        }
    }

    @Test fun standaloneLegacyDefaultsRequireAbsentFieldsAndPreserveScope() {
        val input = listOf(
            """{"source":"Tools","target":"Items","origin":"user"}""",
            """{"source":"Tools","target":"Kit","origin":"user","scene":"title","workshopId":"42"}""",
            """{"source":"Tools","target":"Gear","origin":"user","scene":"overview","workshopId":"42"}""",
        ).joinToString("\n")
        val result = CorrectionExchange.decode(input.reader(), "es")
        assertTrue(result.legacyLanguage)
        assertEquals(listOf(CorrectionKind.GLOBAL_SEGMENT, CorrectionKind.TITLE, CorrectionKind.OVERVIEW_SEGMENT),
            result.records.map { it.key.kind })
        assertEquals(listOf(null, "42", "42"), result.records.map { it.workshopId })
        assertThrows(IllegalArgumentException::class.java) { CorrectionExchange.decodeCompletePackage(input.reader(), "es") }
    }

    @Test fun malformedStandaloneRowsMustBeExplicitlySkippedAndNeverOverwriteGlobalText() {
        val good = """{"language":"es","scene":"global","mode":"segment","source":"Tools","target":"Items"}"""
        val base = "\"language\":\"es\",\"source\":\"Tools\",\"target\":\"Wrong\""
        val bad = listOf(
            "", "  ", "$good extra", "$good $good", "{$base,}", "{$base,\"mode\":\"full\"}",
            "{$base,\"mode\":\"segment\"}", "{$base,\"mode\":\"bad\"}", "{$base,\"scene\":\"\"}",
            "{$base,\"scene\":\"global\",\"workshopId\":\"\"}", "{$base,\"scene\":\"title\"}",
            "{$base,\"scene\":\"overview\",\"mode\":\"\",\"workshopId\":\"2\"}",
            "{$base,\"mode\":null}", "{$base,\"scene\":false}", "{$base,\"workshopId\":null}",
            "{$base,\"workshopID\":\"42\"}", "{$base,\"target\":\"Duplicate\"}",
            good.replace("\"Tools\"", "123"), good.replace("\"Items\"", "null"), good.replace("\"es\"", "null"),
            good.replace("\"es\"", "\"\""), good.replace("\"source\"", "source"), good.replace("\"Tools\"", "'Tools'"),
        )
        val input = (listOf(good) + bad).joinToString("\n")
        val result = CorrectionExchange.decode(input.reader(), "es", allowInvalidRows = true)
        assertEquals((2..(bad.size + 1)).toList(), result.invalid.map { it.line })
        assertEquals("Items", result.records.single().target)
        assertEquals(0, result.duplicates)
        assertEquals(false, result.legacyLanguage)
        assertThrows(IllegalArgumentException::class.java) { CorrectionExchange.decode(input.reader(), "es") }
    }

    @Test fun mixedLanguageCannotHideBehindAnInvalidField() {
        val input = """{"language":"es","source":"Tools","target":"Items"}
{"workshopId":123,"language":"ru","source":"Tools","target":"Other"}"""
        assertThrows(IllegalArgumentException::class.java) {
            CorrectionExchange.decode(input.reader(), "es", allowInvalidRows = true)
        }
    }

    @Test fun bothDecodersEnforceUnsignedWorkshopIdRange() {
        val valid = """{"language":"es","scene":"title","mode":"full","workshopId":"18446744073709551615","source":"Tools","target":"Items"}"""
        val id = ULong.MAX_VALUE.toString()
        assertEquals(id, CorrectionExchange.decodeCompletePackage(valid.reader(), "es").records.single().workshopId)
        assertEquals(id, CorrectionExchange.decode(valid.reader()).records.single().workshopId)
        for (bad in listOf("0", "01", "+1", "18446744073709551616")) {
            val row = valid.replace(id, bad)
            val result = CorrectionExchange.decode(row.reader(), "es", allowInvalidRows = true)
            assertEquals(1, result.invalid.size)
            assertTrue(result.records.isEmpty())
            assertThrows(IllegalArgumentException::class.java) { CorrectionExchange.decodeCompletePackage(row.reader(), "es") }
        }
    }

    @Test fun completePackageRejectsLegacyLanguageRows() {
        val legacy = "{\"source\":\"Required items\",\"target\":\"Needed items\"}"
        assertThrows(IllegalArgumentException::class.java) {
            CorrectionExchange.decodeCompletePackage(StringReader(legacy), "zh-Hans")
        }
    }

    @Test fun completePackageRequiresUnambiguousTypedRowsButAllowsAnEmptySnapshot() {
        val row = """{"language":"es","scene":"global","mode":"segment","source":"Tools","target":"Herramientas"}"""
        fun read(text: String) = CorrectionExchange.decodeCompletePackage(text.reader(), "es").records
        assertTrue(read("").isEmpty())
        assertEquals("Herramientas", read("$row\n").single().target)
        for (invalid in listOf("\n", "$row\n\n", "$row extra", row.replace("\"scene\":\"global\",", ""),
            row.replace("\"mode\":\"segment\",", ""), row.replace("\"Tools\"", "12"), row.replace("\"Tools\"", "'Tools'"),
            row.replace("{", "{\"language\":\"pt\","), row.replace("{", "{\"workshopId\":\"\","))) {
            assertThrows(IllegalArgumentException::class.java) { read(invalid) }
        }
        val full = WorkshopCorrection.overviewFull("es", "44", "A \"star\"\nB", "B\nA \"star\"")
        val text = StringWriter().also { CorrectionExchange.encodeSorted(it, sequenceOf(full)) }.toString()
        assertEquals(full, read(text).single())
        val legacy = """{"source":"Tools","target":"Herramientas"}"""
        assertTrue(CorrectionExchange.decode(legacy.reader(), "es").legacyLanguage)
    }

    @Test fun stableExportRoundTrips() {
        val rows = listOf(
            WorkshopCorrection.overviewSegment("zh-Hans", "22", "Adds items.", "Adds translated items."),
            WorkshopCorrection.title("zh-Hans", "22", "Items", "Translated items"),
        )
        val out = StringWriter()
        CorrectionExchange.encode(out, rows.asSequence())
        val decoded = CorrectionExchange.decode(StringReader(out.toString()))
        assertEquals(rows.map { it.key }.toSet(), decoded.records.map { it.key }.toSet())
        assertTrue(out.toString().endsWith("\n"))
    }

    @Test fun mergePlanSeparatesAddedOverwrittenAndIdentical() {
        val oldA = WorkshopCorrection.globalSegment("zh-Hans", "A", "Alpha")
        val oldB = WorkshopCorrection.globalSegment("zh-Hans", "B", "Beta")
        val newA = WorkshopCorrection.globalSegment("zh-Hans", "A", "Alpha")
        val newB = WorkshopCorrection.globalSegment("zh-Hans", "B", "New beta")
        val newC = WorkshopCorrection.globalSegment("zh-Hans", "C", "Gamma")
        val plan = CorrectionExchange.mergePlan(listOf(oldA, oldB), listOf(newA, newB, newC), invalidCount = 2)
        assertEquals(CorrectionExchange.MergeCounts(1, 1, 1, 2), plan.counts)
        assertEquals(setOf(newB.key, newC.key), plan.changes.map { it.key }.toSet())
    }
}
