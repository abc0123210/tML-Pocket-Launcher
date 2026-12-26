package app.com.tmlpocket.feature.launcher

import app.com.tmlpocket.feature.mods.CorrectionExchange
import app.com.tmlpocket.feature.mods.WorkshopCorrection
import org.junit.Assert.*
import org.junit.Test

class TranslationStateTest {
    @Test fun followLauncherStopsShowingPreviousLanguageDuringSwitch() {
        val state = TranslationState(enabled = true, effectiveTargetLanguage = "zh-Hans",
            installedLanguages = setOf("zh-Hans", "es"), managedLanguage = "es")
        assertTrue(state.activeFor("zh-CN"))
        assertFalse(state.activeFor("es"))
        assertFalse(state.activeFor("en"))
        assertTrue(state.copy(targetChoice = "zh-Hans").activeFor("es"))
        assertFalse(state.copy(effectiveTargetLanguage = "pt").activeFor("pt"))
        assertFalse(state.copy(enabled = false).activeFor("zh"))
    }

    @Test fun refreshedPreviewKeepsAllFrozenRowsAndShowsTheLatestLocalEdits() {
        val rows = (1..50).map { WorkshopCorrection.title("es", "$it", "Tools", "Tools updated") }
        val input = CorrectionExchange.DecodeResult("es", rows, listOf(CorrectionExchange.InvalidRow(51, "Invalid")), 1, true)
        val original = importPreview("first", "pack", false, emptyList(), input)
        val local = rows.last().copy(source = "Former name", target = "My edit")
        val refreshed = importPreview("second", "pack", false, listOf(rows.first(), local), input)
        assertEquals(50, original.added)
        assertNotEquals(original.operationId, refreshed.operationId)
        assertFalse(refreshed.replacing)
        assertEquals(48, refreshed.added)
        assertEquals(1, refreshed.identical)
        assertEquals(1, refreshed.overwritten)
        assertEquals(1, refreshed.invalid)
        assertEquals(1, refreshed.duplicates)
        assertTrue(refreshed.legacyLanguage)
        assertEquals(local.row() to rows.last().row(), refreshed.differences.last())
        assertEquals(49, refreshed.differences.size)
    }

    @Test fun previewRejectsRecordsFromAnotherManagementLanguage() {
        val input = CorrectionExchange.decodeCompletePackage("".reader(), "es")
        val other = WorkshopCorrection.title("pt", "12", "Item", "Name")
        assertThrows(IllegalArgumentException::class.java) {
            importPreview("token", "active", true, listOf(other), input)
        }
        assertThrows(IllegalArgumentException::class.java) {
            importPreview("token", null, true, emptyList(), input.copy(records = listOf(other)))
        }
    }

    @Test fun fullCorrectionLimitUsesUtf8AndReportsTheExactError() {
        val text = "é".repeat(WorkshopCorrection.FULL_TEXT_BYTES / 2)
        val row = CorrectionRow("es", "full", "42", "Original", text)
        assertEquals(text, row.validated().target)
        val failure = assertThrows(TranslationFailure::class.java) { row.copy(target = text + "!").validated() }
        assertEquals("Correction text exceeds the 256 KiB limit.", failure.key)
    }

    @Test fun standaloneImportRequiresAtLeastOneValidRowBeforeReview() {
        for (text in listOf("", "\n", "not a row\n{}\n")) {
            val input = CorrectionExchange.decode(text.reader(), "es", allowInvalidRows = true)
            val failure = assertThrows(TranslationFailure::class.java) {
                importPreview("token", "active", false, emptyList(), input)
            }
            assertEquals("No valid corrections to import.", failure.key)
        }
    }

    @Test fun identicalValidRowsStillAllowAReviewAndExplicitSkippingOfBadRows() {
        val row = WorkshopCorrection.title("es", "42", "Tools", "Herramientas")
        val input = CorrectionExchange.decode(("{}\n" + CorrectionExchange.encodedLine(row)).reader(), "es", true)
        val preview = importPreview("token", "active", false, listOf(row), input)
        assertEquals(1, preview.identical)
        assertEquals(1, preview.invalid)
        assertTrue(preview.differences.isEmpty())
    }

    @Test fun emptyPackageIsNotAnInstructionToDeleteUserCorrections() {
        val input = CorrectionExchange.decodeCompletePackage("".reader(), "pt")
        val local = WorkshopCorrection.globalSegment("pt", "Tools", "Translated tools")
        val result = importPreview("token", "active", true, listOf(local), input)
        assertTrue(result.replacing)
        assertTrue(result.differences.isEmpty())
        assertEquals("pt", result.language)
    }
}
