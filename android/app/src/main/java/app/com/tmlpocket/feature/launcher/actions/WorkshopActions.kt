package app.com.tmlpocket.feature.launcher.actions

import app.com.tmlpocket.feature.launcher.ui.LauncherUi
import app.com.tmlpocket.feature.launcher.ui.ModDetailTarget
import app.com.tmlpocket.feature.launcher.ui.RustLibraryState
import app.com.tmlpocket.feature.launcher.ui.RustStoreState
import app.com.tmlpocket.feature.launcher.ui.libraryString
import app.com.tmlpocket.feature.launcher.ui.objects
import app.com.tmlpocket.feature.launcher.ui.params
import app.com.tmlpocket.feature.launcher.ui.workshopModId
import app.com.tmlpocket.feature.launcher.ui.stripTerrariaAndBbCode

internal fun handleWorkshopAction(
    action: String,
    ui: LauncherUi,
    rustLib: RustLibraryState,
    rustStore: RustStoreState,
    showNativeSingleChoice: (String, List<String>, Int, (Int) -> Unit) -> Unit,
): Boolean {
    when {
        action == "workshop.toggleFilters" -> rustStore.wsFiltersOpen = !rustStore.wsFiltersOpen
        action == "workshop.resetFilters" -> rustStore.resetWorkshopFilters(ui)
        action.startsWith("workshop.pick:") -> when (action.removePrefix("workshop.pick:")) {
            "sort" -> {
                val opts = RustStoreState.workshopSorts
                val cur = opts.indexOfFirst { it.first == rustStore.wsSort }.coerceAtLeast(0)
                showNativeSingleChoice(ui.t("Sort"), opts.map { ui.t(it.second) }, cur) { idx ->
                    val next = opts[idx].first
                    if (next != rustStore.wsSort) {
                        rustStore.wsSort = next
                        rustStore.loadWorkshop(ui, reset = true)
                    }
                }
            }
            "days" -> {
                val opts = RustStoreState.workshopDays
                val cur = opts.indexOfFirst { it.first == rustStore.wsDays }.coerceAtLeast(0)
                showNativeSingleChoice(ui.t("Time Range"), opts.map { ui.t(it.second) }, cur) { idx ->
                    val next = opts[idx].first
                    if (next != rustStore.wsDays) {
                        rustStore.wsDays = next
                        rustStore.loadWorkshop(ui, reset = true)
                    }
                }
            }
            "resourceType" -> {
                val opts = listOf("packs" to "Resource packs", "worlds" to "Worlds")
                val cur = opts.indexOfFirst { it.first == rustStore.wsResourceType }.coerceAtLeast(0)
                showNativeSingleChoice(ui.t("Resource Type"), opts.map { ui.t(it.second) }, cur) { idx ->
                    val next = opts[idx].first
                    if (next != rustStore.wsResourceType) {
                        rustStore.wsResourceType = next
                        rustStore.wsCategory = ""
                        rustStore.refreshInstalledResourceIds(ui)
                        rustStore.loadWorkshop(ui, reset = true)
                    }
                }
            }
            "category" -> {
                val raw = when {
                    rustStore.wsAppId == RustStoreState.MODS_APP_ID -> RustStoreState.modCategories
                    rustStore.wsResourceType == "worlds" -> RustStoreState.worldCategories
                    else -> RustStoreState.packCategories
                }
                val opts = listOf("" to ui.t("All content")) + raw.map { it to it }
                val cur = opts.indexOfFirst { it.first == rustStore.wsCategory }.coerceAtLeast(0)
                showNativeSingleChoice(ui.t("Category"), opts.map { it.second }, cur) { idx ->
                    val next = opts[idx].first
                    if (next != rustStore.wsCategory) {
                        rustStore.wsCategory = next
                        rustStore.loadWorkshop(ui, reset = true)
                    }
                }
            }
            "version" -> {
                val opts = listOf("" to ui.t("All versions")) + RustStoreState.modVersions.map { it to it }
                val cur = opts.indexOfFirst { it.first == rustStore.wsVersion }.coerceAtLeast(0)
                showNativeSingleChoice(ui.t("Version"), opts.map { it.second }, cur) { idx ->
                    val next = opts[idx].first
                    if (next != rustStore.wsVersion) {
                        rustStore.wsVersion = next
                        rustStore.loadWorkshop(ui, reset = true)
                    }
                }
            }
            "language" -> {
                val opts = listOf("" to ui.t("All languages")) + RustStoreState.modLanguages.map { it to it }
                val cur = opts.indexOfFirst { it.first == rustStore.wsLanguage }.coerceAtLeast(0)
                showNativeSingleChoice(ui.t("Languages"), opts.map { it.second }, cur) { idx ->
                    val next = opts[idx].first
                    if (next != rustStore.wsLanguage) {
                        rustStore.wsLanguage = next
                        rustStore.loadWorkshop(ui, reset = true)
                    }
                }
            }
        }
        action == "workshop.retry" -> rustStore.loadWorkshop(ui, reset = false, forceRefresh = true)
        action == "workshop.more" -> {
            rustStore.wsPage++
            rustStore.loadWorkshop(ui, reset = false)
        }
        action.startsWith("workshop.detail:") -> {
            val id = action.removePrefix("workshop.detail:")
            val item = rustStore.wsResults.firstOrNull { it.optString("id") == id }
            val localMod = if (rustStore.wsAppId == RustStoreState.MODS_APP_ID) {
                val modName = item?.workshopModId().orEmpty()
                ui.state.optJSONArray("mods").objects().firstOrNull {
                    it.libraryString("workshopId") == id || (modName.isNotBlank() && it.optString("id").equals(modName, true))
                }
            } else null
            rustLib.overlayModDetail = ModDetailTarget(
                appId = rustStore.wsAppId,
                workshopId = id,
                localMod = localMod,
                localIconData = localMod?.optString("id")?.let { rustLib.modsIconData[it] }.orEmpty(),
                initialWorkshopItem = item,
                initialTab = "overview",
            )
        }
        action.startsWith("workshop.download:") -> {
            val id = action.removePrefix("workshop.download:")
            val item = rustStore.wsResults.firstOrNull { it.optString("id") == id }
            val title = stripTerrariaAndBbCode(item?.optString("title").orEmpty()).ifBlank { id }
            val target = params("appId" to rustStore.wsAppId, "id" to id)
            val queue = ui.storeDownloads
            if (queue != null) {
                val existing = queue.matching("workshop.download", target)
                if (existing != null && existing.status == "paused") {
                    queue.retry(existing)
                } else {
                    val src = if (rustStore.wsAppId == RustStoreState.MODS_APP_ID) "tModLoader Workshop" else "Terraria Workshop"
                    val modId = if (rustStore.wsAppId == RustStoreState.MODS_APP_ID) item?.workshopModId().orEmpty() else ""
                    queue.enqueue("workshop.download", target, title, src, modId)
                }
                ui.notify("${ui.t("Added to the download queue")}：$title")
            }
        }
        else -> return false
    }
    return true
}
