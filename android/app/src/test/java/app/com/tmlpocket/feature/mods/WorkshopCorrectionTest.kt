package app.com.tmlpocket.feature.mods

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class WorkshopCorrectionTest {
    @Test fun buildsTypedKeys() {
        val title = WorkshopCorrection.title("zh-Hans", "123", "Mod name", "Translated name")
        assertEquals(CorrectionKind.TITLE, title.key.kind)
        assertEquals("workshop:123", title.key.owner)
        assertEquals("", title.key.matchSource)

        val segment = WorkshopCorrection.overviewSegment("zh-Hans", "123", "Adds items.", "Adds translated items.")
        assertEquals("Adds items.", segment.key.matchSource)

        val global = WorkshopCorrection.globalSegment("zh-Hans", "Required items", "Needed items")
        assertEquals("", global.key.owner)
    }

    @Test fun normalizesNewlinesBeforeValidation() {
        val value = WorkshopCorrection.overviewFull("zh-Hans", "7", "Line 1\r\nLine 2", "First line 1\r\nSecond line 2")
        assertEquals("Line 1\nLine 2", value.source)
        assertEquals("First line 1\nSecond line 2", value.target)
    }

    @Test fun fullOverviewAllowsParagraphReflowButPreservesSecurityTokens() {
        val source = "Version 1.2\nSee https://example.org\nValue %1\$s"
        val target = "Value %1\$s for version 1.2\nSee https://example.org"
        WorkshopCorrection.overviewFull("zh-Hans", "9", source, target)
        assertThrows(IllegalArgumentException::class.java) {
            WorkshopCorrection.overviewFull("zh-Hans", "9", source, "Version 2.0\nhttps://evil.example")
        }
        assertThrows(IllegalArgumentException::class.java) {
            WorkshopCorrection.overviewFull("zh-Hans", "9", "Description", "<b>Injected HTML</b>")
        }
        assertThrows(IllegalArgumentException::class.java) {
            WorkshopCorrection.overviewFull("zh-Hans", "9", "Description", "[img]https://example.org/a.png[/img]")
        }
        assertThrows(IllegalArgumentException::class.java) {
            WorkshopCorrection.overviewFull("zh-Hans", "9", "[b]Description[/b]", "[b]Description")
        }
    }

    @Test fun fullTextAcceptsPercentagesButProtectsRealFormatTokens() {
        val source = "Adds 10% more damage. Move 50% faster. %1\$s: %02d {0}"
        val target = "Damage + 10%. Movement: 50%. %1\$s: %02d {0}"
        WorkshopCorrection.overviewFull("es", "7", source, target)
        for (bad in listOf(target.replace("10%", "10"), target.replace("50%", "51%"),
            target.replace("%1\$s", "%1\$d"), target.replace("%02d", "%02s"), target.replace("{0}", "0"))) {
            assertThrows(IllegalArgumentException::class.java) { WorkshopCorrection.overviewFull("es", "7", source, bad) }
        }
    }

    @Test fun workshopIdsAreCheckedInFactoriesAndWhenReadingPersistedRows() {
        val max = ULong.MAX_VALUE.toString()
        val valid = WorkshopCorrection.title("es", max, "Name", "Title")
        assertEquals(max, valid.workshopId)
        for (id in listOf("", "0", "01", "+1", "-1", " 1", "1 ", "1٢", "18446744073709551616", "1".repeat(21))) {
            assertThrows(IllegalArgumentException::class.java) { WorkshopCorrection.title("es", id, "Name", "Title") }
            assertThrows(IllegalArgumentException::class.java) { WorkshopCorrection.overviewFull("es", id, "Name", "Title") }
            assertThrows(IllegalArgumentException::class.java) { WorkshopCorrection.overviewSegment("es", id, "Name", "Title") }
            assertThrows(IllegalArgumentException::class.java) {
                WorkshopCorrection(valid.key.copy(owner = "workshop:$id"), valid.source, valid.target, 7L)
            }
        }
    }

    @Test fun workshopAttributesAndStandaloneTagsRoundTripWithoutChangingDestinations() {
        val source = "[quote=Author][url=https://example.org]Site[/url][/quote][hr][list][*][i]Tools[/i] [i:42][/list]"
        val target = source.replace("Tools", "Items").replace("Site", "Website")
        WorkshopCorrection.overviewFull("es", "8", source, target)
        for (bad in listOf(target.replace("Author", "Someone"), target.replace("[/i]", ""),
            target.replace("example.org", "other.org"), target.replace("[hr]", ""), target.replace("[/url][/quote]", "[/quote][/url]"))) {
            assertThrows(IllegalArgumentException::class.java) { WorkshopCorrection.overviewFull("es", "8", source, bad) }
        }
    }

    @Test fun rejectsInvalidWorkshopIdsAndBlankTargets() {
        assertThrows(IllegalArgumentException::class.java) {
            WorkshopCorrection.title("zh-Hans", "0", "Name", "Translated name")
        }
        assertThrows(IllegalArgumentException::class.java) { WorkshopCorrection.globalSegment("zh-Hans", "Required items", "") }
    }

    @Test fun rejectsOverSizedFullTextWithoutTruncating() {
        val tooLarge = "a".repeat(WorkshopCorrection.FULL_TEXT_BYTES + 1)
        assertThrows(IllegalArgumentException::class.java) {
            WorkshopCorrection.overviewFull("zh-Hans", "1", tooLarge, "translation")
        }
    }
}
