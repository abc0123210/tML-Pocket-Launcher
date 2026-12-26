package app.com.tmlpocket.feature.launcher.ui

import app.com.tmlpocket.feature.mods.TranslationScope
import app.com.tmlpocket.feature.mods.TranslationTitle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslationResultTest {
    @Test fun scrollingKeepsCompletedRowsAndRequestsOnlyNewIdentities() {
        val first = TranslationTitle("Tools", "1", "A")
        val second = first.copy(workshopId = "2")
        val scope = first.pageScope("mods")
        val initial = TranslationResult().withCompletedTitles(mapOf(first to "First"))
            .withCompletedTexts(scope, mapOf("Both" to "Shared"))
        val next = PageTranslationInputs(setOf(first, second), mapOf(scope to listOf("Both", "Other")))
        assertEquals(PageTranslationInputs(setOf(second), mapOf(scope to listOf("Other"))), initial.missing(next))
        val ready = initial.withCompletedTitles(mapOf(second to "Second"))
            .withCompletedTexts(scope, mapOf("Other" to "New"))
        assertEquals("First", ready.title(first))
        assertEquals("Shared", ready.text(scope, "Both"))
        assertEquals("Tools", initial.title(second))
        assertTrue(!ready.missing(next).isNotEmpty())
        assertEquals(next, TranslationResult().missing(next))
        assertEquals("Renamed", ready.title(first.copy(source = "Renamed")))
    }

    @Test fun cancelledWindowKeepsOnlyFinalResultsForNextWindow() = runBlocking {
        val first = TranslationScope("textures", workshopId = "1")
        val next = first.copy(workshopId = "2")
        var saved = TranslationResult()
        try {
            translatePageTexts(mapOf(first to listOf("Tools"), next to listOf("Tools")), { _, scope, preview ->
                if (scope == first) mapOf("Tools" to "First") else {
                    preview(mapOf("Tools" to "Preview"))
                    throw CancellationException("Scrolled")
                }
            }, onCompleted = { saved = it }) {}
            error("Cancellation was lost")
        } catch (_: CancellationException) {
            assertEquals("First", saved.text(first, "Tools"))
            assertEquals("Tools", saved.text(next, "Tools"))
        }
    }

    @Test fun windowUsesOnlyRenderedIndicesFromTheSameList() {
        val window = TranslationWindow.parse("translation.visible:workshop:2,4,4,-1,8")
        assertEquals(listOf(2, 4), window.visible("workshop-resources", (0..6).toList()))
        assertTrue(window.visible("downloads", (0..6).toList()).isEmpty())
        assertTrue(TranslationWindow.parse("translation.visible:manage:").rows.isEmpty())
    }

    @Test fun visibleWorkshopMetadataBatchesOnlyWithinAnItemAndRendersByScope() = runBlocking {
        fun row(id: String, mod: String) = JSONObject().put("id", id).put("title", "Tools")
            .put("keyValues", JSONObject().put("name", mod)).put("modSide", "Both")
            .put("tags", JSONArray().put("Tools").put("Both").put("Tools").put("Hidden"))
        val catalog = listOf(row("1", "Alpha"), row("2", "Beta"), row("3", "Offscreen"))
        val visible = TranslationWindow("workshop", listOf(0, 1)).visible("mods", catalog)
        val inputs = pageTranslationInputs("mods", visible, isMod = true)
        val first = TranslationScope("mods", "Alpha", "1", complete = false)
        val second = TranslationScope("mods", "Beta", "2", complete = false)
        assertEquals(setOf("1", "2"), inputs.titles.map { it.workshopId }.toSet())
        val calls = mutableListOf<Pair<TranslationScope, List<String>>>()
        var result = TranslationResult()
        translatePageTexts(inputs.texts, { texts, scope, _ ->
            calls += scope to texts
            texts.associateWith { "${scope.modId} $it" }
        }) { result = it }
        val expected = listOf("Both", "Tools")
        assertEquals(listOf(first to expected, second to expected), calls)
        assertEquals("Alpha Both", result.text(catalog[0].workshopTitle(true).pageScope("mods"), "Both"))
        assertEquals("Beta Tools", result.text(catalog[1].workshopTitle(true).pageScope("mods"), "Tools"))
        assertEquals("Tools", result.text(first.copy(workshopId = "2"), "Tools"))
        assertEquals("Tools", result.title(catalog[0].workshopTitle(true)))
        assertEquals("Show original", result.label(false))
    }

    @Test fun detailTagsAndSideUseListScopeEvenWhenTheDescriptionHasTheSameText() {
        val item = JSONObject().put("id", "42").put("title", "Tools").put("modSide", "Both")
            .put("keyValues", JSONObject().put("name", "ToolsMod")).put("tags", JSONArray().put("Tools"))
            .put("description", "Summary").put("fullDescription", "Tools").put("hasFullDescription", true)
        for (page in listOf("mods", "workshop", "workshop-resources")) {
            val listing = pageTranslationInputs(page, listOf(item), isMod = page != "workshop-resources")
            val title = listing.titles.single()
            val inputs = detailTranslationInputs(title, page, "overview", item, null, emptyList(), emptyList())
            assertEquals(listing.texts.keys.single(), inputs.bodyScope)
            assertEquals(listOf("Tools", "Both"), inputs.bodyTexts)
            assertEquals(TranslationScope("overview", title.modId, "42"), inputs.descriptionScope)
            assertEquals("Tools", inputs.description)
        }
        item.put("hasFullDescription", false).put("features", JSONArray().put("Tools feature"))
        val summary = detailTranslationInputs(item.workshopTitle(true), "manage", "overview", item, null, emptyList(), emptyList())
        assertEquals(TranslationScope("workshop", "ToolsMod", "42", complete = false), summary.bodyScope)
        assertEquals(listOf("Tools feature", "Both"), summary.bodyTexts)
        assertEquals(TranslationScope("overview", "ToolsMod", "42", complete = false), summary.descriptionScope)
        assertEquals("Summary", summary.description)
    }

    @Test fun detailCommunityTabsKeepTheirOwnScenesAndFields() {
        val title = TranslationTitle("Tools", "42", "ToolsMod")
        val item = JSONObject().put("modSide", "Both").put("description", "Summary")
        val comments = listOf(JSONObject().put("text", "Comment"))
        val changes = listOf(JSONObject().put("description", "Update"))
        for ((tab, text) in listOf("comments" to "Comment", "changes" to "Update")) {
            val inputs = detailTranslationInputs(title, "mods", tab, item, null, comments, changes)
            assertEquals(TranslationScope(tab, "ToolsMod", "42", complete = false), inputs.bodyScope)
            assertEquals(listOf(text), inputs.bodyTexts)
        }
    }

    @Test fun textureDescriptionsKeepIndependentPreviewsAndDiscardFailedResults() = runBlocking {
        val textures = listOf("41", "42").map { id ->
            JSONObject().put("title", "Tools").put("workshopId", id).put("description", "Tools")
        }
        val inputs = pageTranslationInputs("textures", textures, isMod = false)
        val first = textures.first().textureTitle().pageScope("textures")
        val second = textures.last().textureTitle().pageScope("textures")
        assertEquals(TranslationScope("textures", workshopId = "41", complete = false), first)
        val updates = mutableListOf<TranslationResult>()
        translatePageTexts(inputs.texts, { texts, scope, preview ->
            preview(mapOf(texts.single() to "Preview ${scope.workshopId}"))
            if (scope == second) error("No final translation")
            mapOf("Tools" to "First description")
        }) { updates += it }
        val partial = updates.last { it.pending }
        assertEquals("First description", partial.text(first, "Tools"))
        assertEquals("Preview 42", partial.text(second, "Tools"))
        assertEquals("Tools", updates.last().text(second, "Tools"))
        assertEquals("First description", updates.last().text(first, "Tools"))
        assertTrue(!updates.last().pending)
    }

    @Test fun cancellingTheWindowStopsLaterBatchesAndScopes() = runBlocking {
        val first = TranslationScope("mods", workshopId = "1")
        val groups = linkedMapOf(first to List(25) { "Tag $it" }, first.copy(workshopId = "2") to listOf("Tag"))
        val sizes = mutableListOf<Int>()
        try {
            translatePageTexts(groups, { batch, _, _ ->
                sizes += batch.size
                throw CancellationException("Window changed")
            }) { error("A cancelled window must not publish") }
            error("Cancellation was lost")
        } catch (_: CancellationException) {
            assertEquals(listOf(24), sizes)
        }
    }

    @Test fun dependencyNamesUseChildIdsRatherThanTitleOrParentScope() {
        val one = WorkshopDependency("First", "Tools", "41").translationTitle()
        val two = WorkshopDependency("Second", "Tools", "42").translationTitle()
        val result = TranslationResult(mapOf("Tools" to "Body"), titles = mapOf(one to "One", two to "Two"))
        val local = JSONObject().put("dependencies", JSONArray(listOf("First", "Second", "Third", "Other").map {
            JSONObject().put("name", it).put("title", "Tools").put("status", "enabled")
                .apply { if (it == "First") put("workshopId", "41") }
        }))
        val installed = JSONArray().put(JSONObject().put("id", "SECOND").put("workshopId", "42"))
            .put(JSONObject().put("id", "Third")).put(JSONObject().put("id", "Other").put("workshopId", "43"))
            .put(JSONObject().put("id", "Other").put("workshopId", "44"))
        val rows = detailDependencies(local, null, installed, mapOf("Third" to JSONObject().put("id", "45")))
        assertEquals(listOf("41", "42", "45", ""), rows.map { it.title.workshopId })
        assertEquals("One (enabled)", rows[0].label(result, false))
        assertEquals("Two (enabled)", rows[1].label(result, false))
        assertEquals("Tools (enabled)", rows[1].label(result, true))
        assertEquals("Tools (enabled)", rows[3].label(result, false))
    }

    @Test fun unpairedWorkshopIdsCanResolveNamesWithoutGuessingReferenceOrder() {
        val detail = JSONObject().put("keyValues", JSONObject().put("modreferences", "Tools@1.2"))
            .put("dependencyIds", JSONArray().put("42").put("43"))
        val rows = detailDependencies(null, detail, null, emptyMap())
        assertEquals(TranslationTitle("Tools", modId = "Tools"), rows.first().title)
        val result = TranslationResult(titles = mapOf(TranslationTitle("", "42") to "Corrected"))
        assertEquals("Tools@1.2", rows.first().label(result, false))
        assertEquals("Corrected · Workshop #42 ↗", rows[1].label(result, false))
        assertEquals("Workshop #42 ↗", rows[1].label(result, true))
        assertEquals("Workshop #43 ↗", rows[2].label(result, false))
    }

    @Test fun draftSessionKeepsItsOriginalIdentityAcrossSourceRefreshAndLanguageChanges() {
        val scope = TranslationScope("overview", workshopId = "42")
        val session = WorkshopReviewSession(scope, "es", "Tools", "", "Source", true)
        assertTrue(session.matches(scope.copy(topic = "new"), "es"))
        assertTrue(!session.matches(scope.copy(workshopId = "43"), "es"))
        assertTrue(!session.matches(scope, "pt"))
        assertEquals("42", session.scope.workshopId)
        assertEquals("es", session.language)
    }

    @Test fun viewToggleKeepsTheSourceAndReusesResults() {
        val translations = mapOf("Source" to "Target")
        val result = TranslationResult(translations)
        assertEquals("Show original", result.label(false))
        assertEquals("Target", result.display(false)["Source"])
        assertEquals("Show translation", result.label(true))
        assertTrue(result.display(true).isEmpty())
        assertEquals(translations, result.display(false))
    }

    @Test fun workshopAndDownloadCarryBothIdentifiersWithoutChangingDownloadArguments() {
        val row = JSONObject().put("id", "42").put("title", "Tools").put("tags", JSONArray().put("Name:ToolsMod"))
        val title = TranslationTitle("Tools", "42", "ToolsMod")
        assertEquals(title, row.workshopTitle(true))
        assertEquals("", row.workshopTitle(false).modId)
        row.put("keyValues", JSONObject().put("NAME", "Canonical"))
        assertEquals("Canonical", row.workshopModId())
        val args = JSONObject().put("id", "42")
        val task = StoreTask(1, "workshop.download", args, "Tools", "Workshop", "test", translationModId = "ToolsMod")
        assertEquals(title, task.downloadTitle())
        assertEquals("ToolsMod", task.save().getString("translationModId"))
        assertTrue(!args.has("expectedMod"))
        assertEquals("Installed", task.copy(modId = "Installed").downloadTitle().modId)
        assertEquals("", title.copy(workshopId = "0").scope.workshopId)
        assertEquals("ToolsMod", title.copy(workshopId = "").scope.modId)
    }

    @Test fun correctedNamesAreScopedAndDoNotReplaceDescriptionText() {
        val title = TranslationTitle("Slimes+", "42", "Slimes")
        val result = TranslationResult(mapOf("Slimes+" to "Description"), titles = mapOf(title to "My title"))
        assertEquals("My title", result.title(title))
        assertEquals("Description", result.display(false)["Slimes+"])
        assertEquals("Slimes+", result.title(title.copy(workshopId = "43")))
        assertEquals("Slimes+", result.title(title.copy(modId = "Other")))
        assertEquals("Slimes+", result.title(TranslationTitle("Slimes+")))
        assertEquals("Show original", result.copy(values = emptyMap()).label(false))
        assertEquals("Slimes+", TranslationResult().title(title))
    }

    @Test fun detailButtonsFollowTheSwitchAndKeepTheToggleSlotWhilePending() {
        val name = TranslationResult(titles = mapOf(TranslationTitle("Tools", "42") to "My title"))
        fun controls(enabled: Boolean, pending: Boolean, original: Boolean = false, overview: Boolean = true) =
            detailTranslationControls(enabled, true, overview, original, name, TranslationResult(pending = pending), TranslationResult())
        assertEquals(DetailTranslationControls(), controls(false, true))
        assertEquals(DetailTranslationControls(), controls(false, false))
        assertEquals(DetailTranslationControls(true, "Translating", false), controls(true, true))
        assertEquals(DetailTranslationControls(true, "Show original", true), controls(true, false))
        assertEquals(DetailTranslationControls(true, "Show translation", true), controls(true, false, original = true))
        assertEquals(DetailTranslationControls(false, "Show original", true), controls(true, false, overview = false))
    }

    @Test fun fullDescriptionAloneDrivesToggleAndNeverReplacesAnIdenticalTag() {
        val tag = TranslationResult()
        val document = TranslationResult(mapOf("Tools" to "My full description"))
        fun controls(result: TranslationResult) = detailTranslationControls(
            true, true, true, false, TranslationResult(), tag, TranslationResult(), result,
        )
        assertTrue(controls(document).canToggle)
        assertEquals("Translating", controls(document.copy(pending = true)).viewLabel)
        assertTrue(tag.display(false).isEmpty())
        assertTrue(document.display(true).isEmpty())
    }

    @Test fun pendingDoesNotReplaceBodyAndEmptyHasNoButton() {
        val pending = TranslationResult(pending = true)
        assertEquals("Translating", pending.label(false))
        assertTrue(pending.display(false).isEmpty())
        assertEquals("", TranslationResult().label(false))
        assertEquals("", TranslationResult().label(true))
    }
}
