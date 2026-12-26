package app.com.tmlpocket.feature.launcher.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import app.com.tmlpocket.feature.launcher.InstalledModTranslator
import app.com.tmlpocket.feature.mods.TranslationScope
import app.com.tmlpocket.feature.mods.TranslationTitle
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject

internal fun JSONObject.workshopModId(): String = tag("name").ifBlank {
    optJSONArray("tags").storeStrings().firstOrNull { it.startsWith("name:", true) }?.substringAfter(':').orEmpty()
}.trim()

internal fun JSONObject.workshopTitle(isMod: Boolean) = TranslationTitle(
    optString("title").ifBlank { optString("id") }, optString("id"), if (isMod) workshopModId() else "",
)

internal fun JSONObject.installedTitle(lib: RustLibraryState): TranslationTitle {
    val id = optString("id")
    val workshop = libraryString("workshopId").ifBlank { lib.modsMatches[id]?.optString("id").orEmpty() }
    return TranslationTitle(optString("title"), workshop, id)
}

internal fun JSONObject.textureTitle() = TranslationTitle(optString("title"), libraryString("workshopId"))

internal fun StoreTask.downloadTitle() = TranslationTitle(
    name, args.libraryString("id"), modId.ifBlank { args.libraryString("expectedMod") }.ifBlank { translationModId },
)

/** Page metadata is neither the title nor a complete Workshop overview. */
internal fun TranslationTitle.pageScope(page: String) = scope.copy(scene = page, complete = false)

internal data class PageTranslationInputs(
    val titles: Set<TranslationTitle>,
    val texts: Map<TranslationScope, List<String>> = emptyMap(),
)

internal fun pageTranslationInputs(page: String, visible: List<JSONObject>, isMod: Boolean): PageTranslationInputs {
    val titles = linkedSetOf<TranslationTitle>()
    val grouped = linkedMapOf<TranslationScope, MutableList<String>>()
    for (item in visible) {
        val texture = page == "textures"
        val title = if (texture) item.textureTitle() else item.workshopTitle(isMod)
        titles += title
        val texts = grouped.getOrPut(title.pageScope(page)) { mutableListOf() }
        if (texture) texts += item.libraryString("description") else texts += RustStorePacker.workshopTexts(item)
    }
    return PageTranslationInputs(titles, grouped.mapValues { (scope, texts) -> scope.translationSources(texts) }
        .filterValues { it.isNotEmpty() })
}

/** One producer for the window. Only combine inputs that share the entire policy and cache scope. */
internal suspend fun translatePageTexts(
    groups: Map<TranslationScope, List<String>>, translate: TranslateTextBatch,
    initial: TranslationResult = TranslationResult(),
    onCompleted: (TranslationResult) -> Unit = {},
    publish: (TranslationResult) -> Unit,
) {
    var ready = initial
    for ((scope, texts) in groups) {
        currentCoroutineContext().ensureActive()
        val result = translateTextBatches(texts, scope, translate) { partial ->
            publish(ready.withCompletedTexts(scope, partial).copy(pending = true))
        }
        currentCoroutineContext().ensureActive()
        if (result.isNotEmpty()) {
            ready = ready.withCompletedTexts(scope, result)
            onCompleted(ready)
        }
    }
    publish(ready)
}

/** Indices refer to the same ordered rows used by the Rust page packer. */
internal data class TranslationWindow(val page: String, val rows: List<Int>) {
    fun <T : Any> visible(current: String, items: List<T>): List<T> {
        val group = when (current) {
            "mods", "workshop-resources" -> "workshop"
            else -> current
        }
        return if (page == group) rows.mapNotNull(items::getOrNull) else emptyList()
    }

    companion object {
        fun parse(action: String): TranslationWindow {
            val payload = action.removePrefix("translation.visible:")
            val rows = payload.substringAfter(':', "").split(',').mapNotNull(String::toIntOrNull).distinct()
            return TranslationWindow(payload.substringBefore(':'), rows)
        }
    }
}

private val translationPages = setOf("mods", "workshop", "workshop-resources", "manage", "textures", "downloads")

@Composable
internal fun rememberRustPageTranslations(
    ui: LauncherUi,
    lib: RustLibraryState,
    store: RustStoreState,
    window: TranslationWindow,
): TranslationResult {
    val service = InstalledModTranslator.get(LocalContext.current)
    val state by service.state.collectAsState()
    val foreground by service.foreground.collectAsState()
    if (!foreground || !state.activeFor(ui.language) || ui.launching || ui.state.optBoolean("gameRunning")) {
        return TranslationResult()
    }
    // Sorting and filtering depend on the catalog, not the scroll position.
    val catalog by remember(ui, lib, store) {
        derivedStateOf {
            when (ui.page) {
                "mods", "workshop", "workshop-resources" -> RustStorePacker.visibleWorkshop(ui, store)
                "manage" -> RustUiBridge.visibleMods(ui, lib)
                "textures" -> RustUiBridge.visibleTextures(lib)
                else -> emptyList()
            }
        }
    }
    val inputs by remember(ui, lib, store, window) {
        derivedStateOf {
            val visible = window.visible(ui.page, catalog)
            when (ui.page) {
                "manage" -> PageTranslationInputs(visible.mapTo(linkedSetOf()) { it.installedTitle(lib) })
                "downloads" -> PageTranslationInputs(window.visible(ui.page, RustStorePacker.orderedDownloads(ui))
                    .filter { it.method == "workshop.download" }.mapTo(linkedSetOf()) { it.downloadTitle() })
                else -> pageTranslationInputs(ui.page, visible, store.wsAppId == RustStoreState.MODS_APP_ID)
            }
        }
    }
    val revision = state.revision
    val page = ui.page
    if (page !in translationPages) return TranslationResult()
    // Rust packs the entire catalog, then scrolls it independently of Compose. Keep completed
    // rows in that snapshot even when they leave the viewport, not just in the database.
    var ready by remember(service, revision) { mutableStateOf(TranslationResult()) }
    return key(service, revision, inputs) {
        val missing = remember { ready.missing(inputs) }
        val result by produceState(ready.copy(pending = missing.isNotEmpty())) {
            if (missing.titles.isNotEmpty()) {
                val names = service.translateTitles(revision, missing.titles)
                currentCoroutineContext().ensureActive()
                ready = ready.withCompletedTitles(names)
                value = ready.copy(pending = missing.texts.isNotEmpty())
            }
            translatePageTexts(
                missing.texts,
                translate = { batch, scope, preview -> service.translate(revision, batch, scope, preview) },
                initial = ready,
                onCompleted = { ready = it; value = it.copy(pending = true) },
            ) { value = it }
        }
        result
    }
}

internal fun PageTranslationInputs.isNotEmpty() = titles.isNotEmpty() || texts.isNotEmpty()

internal fun TranslationResult.missing(inputs: PageTranslationInputs) = PageTranslationInputs(
    inputs.titles.filterNotTo(linkedSetOf(), titles::containsKey),
    inputs.texts.mapValues { (scope, texts) -> texts.filterNot { scoped[scope]?.containsKey(it) == true } }
        .filterValues { it.isNotEmpty() },
)

internal fun TranslationResult.withCompletedTitles(names: Map<TranslationTitle, String>): TranslationResult {
    if (names.isEmpty()) return this
    val merged = LinkedHashMap(titles)
    merged.putAll(names)
    while (merged.size > 1024) merged.remove(merged.keys.first())
    return copy(titles = merged)
}

internal fun TranslationResult.withCompletedTexts(scope: TranslationScope, texts: Map<String, String>): TranslationResult {
    val merged = LinkedHashMap(scoped)
    merged[scope] = merged.remove(scope).orEmpty() + texts
    var chars = merged.values.sumOf { group -> group.entries.sumOf { it.key.length + it.value.length } }
    while (merged.size > 256 || (chars > 256_000 && merged.size > 1)) {
        val removed = merged.remove(merged.keys.first()).orEmpty()
        chars -= removed.entries.sumOf { it.key.length + it.value.length }
    }
    return copy(scoped = merged)
}

@Composable
internal fun rememberWorkshopTitles(ui: LauncherUi, titles: Collection<TranslationTitle>): TranslationResult {
    val service = InstalledModTranslator.get(LocalContext.current)
    val state by service.state.collectAsState()
    val foreground by service.foreground.collectAsState()
    if (!foreground || !state.activeFor(ui.language) || ui.launching || ui.state.optBoolean("gameRunning")) return TranslationResult()
    return rememberTitleBatch(service, state.revision, titles)
}

@Composable
private fun rememberTitleBatch(
    service: InstalledModTranslator, revision: Long, titles: Collection<TranslationTitle>,
): TranslationResult {
    if (titles.isEmpty()) return TranslationResult()
    return key(revision, titles) {
        val translated by produceState(TranslationResult(pending = true)) {
            value = TranslationResult(titles = service.translateTitles(revision, titles))
        }
        translated
    }
}
