package app.com.tmlpocket.feature.launcher.ui

import android.content.Intent
import app.com.tmlpocket.feature.launcher.InstalledModTranslator
import app.com.tmlpocket.feature.mods.TranslationScope
import app.com.tmlpocket.feature.mods.TranslationTitle
import app.com.tmlpocket.feature.mods.isTranslationWorkshopId
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

internal fun formatCompactCount(n: Long): String = when {
    n >= 1_000_000L -> String.format(Locale.US, "%.1fM", n / 1_000_000.0)
    n >= 1_000L -> String.format(Locale.US, "%.1fk", n / 1_000.0).replace(".0k", "k")
    else -> n.toString()
}

private fun formatEpochDate(epochSec: Long): String {
    if (epochSec <= 0L) return "—"
    return SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(epochSec * 1000L))
}

internal data class ModDetailTarget(
    val appId: Int = 1281930,
    val workshopId: String = "",
    val localMod: JSONObject? = null,
    val localIconData: String = "",
    val initialWorkshopItem: JSONObject? = null,
    val updateMatch: JSONObject? = null,
    val dependency: WorkshopDependency? = null,
    val initialTab: String = "overview", // "overview" | "comments" | "changes" | "config"
)

internal data class DetailTranslationInputs(
    val bodyScope: TranslationScope, val bodyTexts: List<String>,
    val descriptionScope: TranslationScope, val description: String,
)

internal fun detailTranslationInputs(
    title: TranslationTitle, page: String, tab: String, detail: JSONObject?, localMod: JSONObject?,
    comments: List<JSONObject>, changes: List<JSONObject>,
): DetailTranslationInputs {
    // Even an incomplete overview can match item passages. Only descriptions belong to that scene.
    val bodyScene = when {
        tab != "overview" -> tab
        page == "mods" || page == "workshop-resources" -> page
        else -> "workshop"
    }
    val body = buildList {
        when (tab) {
            "overview" -> {
                val features = detail?.optJSONArray("features").storeStrings()
                addAll(features.ifEmpty { detail?.optJSONArray("tags").storeStrings().take(5) }.take(6))
                add(detail?.optString("modSide").orEmpty())
            }
            "changes" -> changes.forEach { add(it.optString("description")) }
            "comments" -> comments.forEach { add(it.optString("text")) }
            else -> Unit
        }
    }.filter(String::isNotBlank).distinct()
    val full = if (detail?.optBoolean("hasFullDescription", false) == true) {
        detail.optString("fullDescription").takeIf { it.isNotBlank() }
    } else null
    val description = full ?: detail?.optString("description")?.takeIf { it.isNotBlank() }
        ?: localMod?.optString("description").orEmpty()
    return DetailTranslationInputs(title.pageScope(bodyScene), body,
        title.scope.copy(scene = "overview", complete = full != null), description)
}

internal data class DetailDependency(
    val title: TranslationTitle, val suffix: String = "", val link: Boolean = false,
) {
    fun label(translations: TranslationResult, original: Boolean): String {
        val text = stripTerrariaAndBbCode(if (original) title.source else translations.title(title))
        if (link) return (if (text.isBlank()) "" else "$text · ") + "Workshop #${title.workshopId} ↗"
        return text.ifBlank { title.modId } + suffix
    }
}

internal fun detailDependencies(
    local: JSONObject?, detail: JSONObject?, installed: JSONArray?, matches: Map<String, JSONObject?>,
): List<DetailDependency> {
    val rows = local?.optJSONArray("dependencies").objects()
    val references = if (rows.isEmpty()) detail?.tag("modreferences").orEmpty().split(',')
        .map(String::trim).filter(String::isNotBlank) else emptyList()
    val byName = mutableMapOf<String, String>()
    if (rows.isNotEmpty() || references.isNotEmpty()) {
        for (mod in installed.objects()) {
            val name = mod.libraryString("id")
            if (name.isBlank() || mod.libraryString("error").isNotBlank()) continue
            val key = name.lowercase()
            // Multiple installed copies are not an unambiguous Workshop match.
            byName[key] = if (key in byName) "" else mod.libraryString("workshopId").takeIf(::isTranslationWorkshopId)
                ?: matches[name]?.libraryString("id")?.takeIf(::isTranslationWorkshopId).orEmpty()
        }
    }
    fun title(name: String, source: String, id: String = ""): TranslationTitle {
        val workshop = id.takeIf(::isTranslationWorkshopId) ?: byName[name.lowercase()].orEmpty()
        return TranslationTitle(source.ifBlank { name }, workshop, name)
    }
    if (rows.isNotEmpty()) return rows.map { dep ->
        val input = title(dep.libraryString("name"), dep.libraryString("title"), dep.libraryString("workshopId"))
        DetailDependency(input, " (${dep.optString("status")})")
    }
    return buildList {
        for (reference in references) {
            val name = reference.substringBefore('@')
            add(DetailDependency(title(name, name), reference.removePrefix(name)))
        }
        // Steam child IDs and mod references are independent lists, not parallel arrays.
        // An ID alone can resolve a manual name without asking the model to translate an ID.
        for (id in detail?.optJSONArray("dependencyIds").storeStrings()) {
            if (isTranslationWorkshopId(id)) add(DetailDependency(TranslationTitle("", id), link = true))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ModDetailSheet(
    ui: LauncherUi,
    target: ModDetailTarget,
    dependencyMatches: Map<String, JSONObject?> = emptyMap(),
    onToggleEnabled: ((String, Boolean) -> Unit)? = null,
    onDeleted: ((String) -> Unit)? = null,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.small
    val skin = LocalLauncherSkin.current
    val btnShape = if (skin == "liquid") RoundedCornerShape(999.dp) else shape

    val localMod = target.localMod
    val localId = localMod?.optString("id").orEmpty()
    val isInstalled = localMod != null
    val isBuiltin = localMod?.optBoolean("builtin") == true
    val workshopId = target.workshopId.ifBlank { target.initialWorkshopItem?.optString("id").orEmpty() }
    val hasWorkshop = workshopId.matches(Regex("[1-9][0-9]{0,19}"))

    var activeTab by rememberSaveable(workshopId, localId) {
        mutableStateOf(
            when {
                target.initialTab == "config" && isInstalled -> "config"
                target.initialTab in setOf("comments", "changes") && hasWorkshop -> target.initialTab
                else -> "overview"
            },
        )
    }

    // Workshop details state
    var detail by remember(workshopId) { mutableStateOf(target.initialWorkshopItem) }
    var detailLoading by remember(workshopId) { mutableStateOf(hasWorkshop) }
    var detailError by remember(workshopId) { mutableStateOf("") }

    // Steam session state (for voting & posting comments)
    var steamSignedIn by remember { mutableStateOf(false) }
    var steamAccount by remember { mutableStateOf("") }

    // Social state
    var myVote by remember(workshopId) { mutableStateOf<Boolean?>(null) }
    var voteBusy by remember(workshopId) { mutableStateOf(false) }
    var socialToast by remember(workshopId) { mutableStateOf("") }

    // Gallery index
    var shotIndex by remember(workshopId) { mutableIntStateOf(0) }

    // Change Notes state
    var changesLoading by remember(workshopId) { mutableStateOf(false) }
    var changesTotal by remember(workshopId) { mutableIntStateOf(0) }
    var changes by remember(workshopId) { mutableStateOf<List<JSONObject>>(emptyList()) }
    var changesLoaded by remember(workshopId) { mutableStateOf(false) }

    // Comments state
    var commentsLoading by remember(workshopId) { mutableStateOf(false) }
    var commentsTotal by remember(workshopId) { mutableIntStateOf(0) }
    var comments by remember(workshopId) { mutableStateOf<List<JSONObject>>(emptyList()) }
    var commentsLoaded by remember(workshopId) { mutableStateOf(false) }
    var commentsError by remember(workshopId) { mutableStateOf("") }
    var commentDraft by remember(workshopId) { mutableStateOf("") }
    var postingComment by remember(workshopId) { mutableStateOf(false) }

    // Safe 2-tap Delete state
    var deleteArmed by remember(localId) { mutableStateOf(false) }

    // Check which other enabled mods depend on this local mod
    val enabledDependents = remember(localId, ui.state) {
        if (localId.isBlank()) emptyList()
        else ui.state.optJSONArray("mods").objects().filter { other ->
            other.optBoolean("enabled") &&
                !other.optString("id").equals(localId, ignoreCase = true) &&
                (other.optJSONArray("deps").storeStrings().any { it.equals(localId, ignoreCase = true) } ||
                    other.optJSONArray("dependencies").objects().any {
                        !it.optBoolean("optional") && it.optString("name").equals(localId, ignoreCase = true)
                    })
        }.map { stripTerrariaAndBbCode(it.optString("title")).ifBlank { it.optString("id") } }
    }

    LaunchedEffect(workshopId) {
        runCatching {
            val status = ui.request("store.status") as? JSONObject
            val steam = status?.optJSONObject("steam")
            steamSignedIn = steam?.optString("phase") == "ready"
            steamAccount = steam?.optString("account").orEmpty()
        }
        if (hasWorkshop) {
            detailLoading = true
            detailError = ""
            try {
                detail = ui.request("workshop.details", params("appId" to target.appId, "id" to workshopId)) as JSONObject
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                detailError = e.message.orEmpty()
            } finally {
                detailLoading = false
            }
        }
    }

    LaunchedEffect(activeTab, workshopId) {
        if (activeTab == "changes" && hasWorkshop && !changesLoaded) {
            changesLoading = true
            try {
                val res = ui.request("workshop.changeHistory", params("id" to workshopId, "count" to 25)) as JSONObject
                changesTotal = res.optInt("total")
                changes = res.optJSONArray("changes").objects()
                changesLoaded = true
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            } finally {
                changesLoading = false
            }
        }
    }

    fun loadComments(start: Int, append: Boolean) {
        val creator = detail?.optString("creator").orEmpty()
        if (!hasWorkshop || creator.isBlank() || creator == "0") return
        scope.launch {
            commentsLoading = true
            commentsError = ""
            try {
                val res = ui.request(
                    "workshop.comments.get",
                    params("creator" to creator, "id" to workshopId, "start" to start, "count" to 15),
                ) as JSONObject
                commentsTotal = res.optInt("total")
                val batch = res.optJSONArray("comments").objects()
                comments = if (append) comments + batch else batch
                commentsLoaded = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                commentsError = e.message ?: ui.t("Failed to load comments")
            } finally {
                commentsLoading = false
            }
        }
    }

    LaunchedEffect(activeTab, detail?.optString("creator")) {
        if (activeTab == "comments" && hasWorkshop && !commentsLoaded && !detail?.optString("creator").isNullOrBlank()) {
            loadComments(0, append = false)
        }
    }

    val darkSurface = colors.surface.isDarkSurface()
    val rawTitle = detail?.optString("title")?.takeIf { it.isNotBlank() }
        ?: localMod?.optString("title")?.takeIf { it.isNotBlank() }
        ?: localId.ifBlank { workshopId }
    val translator = InstalledModTranslator.get(context)
    val translationState by translator.state.collectAsState()
    val translatingEnabled = translationState.activeFor(ui.language) && !ui.launching && !ui.state.optBoolean("gameRunning")
    var original by rememberSaveable(workshopId, localId, translatingEnabled) { mutableStateOf(false) }
    var configResult by remember(workshopId, localId, activeTab) { mutableStateOf(TranslationResult()) }
    val modId = localId.ifBlank {
        if (target.appId == RustStoreState.MODS_APP_ID) detail?.workshopModId().orEmpty().ifBlank {
            target.initialWorkshopItem?.workshopModId().orEmpty()
        } else ""
    }
    // Keep title corrections separate even when the description contains exactly the same text.
    val title = remember(rawTitle) { stripTerrariaAndBbCode(rawTitle) }.ifBlank { localId.ifBlank { workshopId } }
    val titleInput = TranslationTitle(rawTitle, workshopId, modId)
    val installedMods = ui.state.optJSONArray("mods")
    val dependencies = if (activeTab == "overview") remember(localMod, detail, installedMods, dependencyMatches) {
        detailDependencies(localMod, detail, installedMods, dependencyMatches)
    } else emptyList()
    val titleInputs = remember(titleInput, dependencies) {
        dependencies.mapTo(linkedSetOf(titleInput)) { it.title }
    }
    val titleResult = rememberWorkshopTitles(ui, titleInputs)
    val translatedTitle = titleResult.title(titleInput)
    val inputs = remember(titleInput, ui.page, activeTab, detail, localMod, comments, changes) {
        detailTranslationInputs(titleInput, ui.page, activeTab, detail, localMod, comments, changes)
    }
    val result = rememberTranslationResult(ui, inputs.bodyTexts, inputs.bodyScope)
    // The document must not share a result map with tags or a dependency of the same name.
    val description = inputs.description
    val descriptionResult = if (activeTab == "overview" && description.isNotBlank()) {
        rememberTranslationResult(ui, listOf(description), inputs.descriptionScope)
    } else TranslationResult()
    val translations = result.display(original)
    val displayTitle = if (original || !translatingEnabled) rawTitle else translatedTitle
    val header = detailTranslationControls(
        enabled = translatingEnabled, workshop = hasWorkshop, overview = activeTab == "overview",
        original = original, title = titleResult, body = result, config = configResult, description = descriptionResult,
    )
    var editing by remember { mutableStateOf<WorkshopReviewSession?>(null) }
    val richTitle = remember(displayTitle, darkSurface, colors.primary) {
        formatTerrariaRichText(displayTitle, darkSurface = darkSurface, accentColor = colors.primary)
    }
    val author = localMod?.optString("author")?.takeIf { it.isNotBlank() }
        ?: detail?.optString("author")?.takeIf { it.isNotBlank() }
        ?: detail?.optString("creator")?.takeIf { it.isNotBlank() && it != "0" }
        ?: ui.t("Unknown author")
    val versionStr = localMod?.optString("version")?.takeIf { it.isNotBlank() }?.let {
        if (!it.startsWith("v", ignoreCase = true)) "v$it" else it
    } ?: ""
    val sizeBytes = localMod?.optLong("size")?.takeIf { it > 0 } ?: detail?.optLong("fileSize") ?: 0L
    val updatedStr = detail?.optLong("timeUpdated")?.takeIf { it > 0L }?.let { "${ui.t("Updated")} ${formatEpochDate(it)}" } ?: ""
    val subtitle = listOf(author, versionStr, if (sizeBytes > 0) librarySize(sizeBytes) else "", updatedStr)
        .filter(String::isNotBlank)
        .joinToString(" · ")

    val previews = remember(detail, target.updateMatch) {
        val rawArr = detail?.optJSONArray("previews").objects()
        if (rawArr.isNotEmpty()) {
            val iconUrl = detail?.optString("previewUrl").orEmpty()
            // Put real wide gameplay screenshots first so the hero opens on gameplay art, not the square icon.
            if (rawArr.size > 1 && iconUrl.isNotBlank() && rawArr.first().optString("url").equals(iconUrl, ignoreCase = true)) {
                rawArr.drop(1) + rawArr.first()
            } else rawArr
        } else {
            val fallbackUrl = detail?.optString("bannerUrl")?.takeIf { it.isNotBlank() }
                ?: detail?.optString("previewUrl")?.takeIf { it.isNotBlank() }
                ?: target.updateMatch?.optString("bannerUrl")?.takeIf { it.isNotBlank() }
                ?: target.updateMatch?.optString("previewUrl").orEmpty()
            if (fallbackUrl.isNotBlank()) listOf(JSONObject().put("type", "image").put("url", fallbackUrl).put("filename", title))
            else emptyList()
        }
    }

    val tabs = remember(hasWorkshop, isInstalled, commentsTotal, changesTotal) {
        buildList {
            add("overview" to ui.t("Overview"))
            if (hasWorkshop) {
                val cmSuffix = if (commentsTotal > 0) " (${formatCompactCount(commentsTotal.toLong())})" else ""
                add("comments" to "${ui.t("Comments")}$cmSuffix")
                val chSuffix = if (changesTotal > 0) " ($changesTotal)" else ""
                add("changes" to "${ui.t("Change Notes")}$chSuffix")
            }
            if (isInstalled) add("config" to ui.t("Setup"))
        }
    }

    LauncherPopup(onClose, LauncherPopupKind.WideModal) {
        BoxWithConstraints(Modifier.fillMaxSize().imePadding()) {
            val portrait = maxWidth < 560.dp
            val showHeaderSteam = maxWidth >= 700.dp || header.showCorrection
            val separateActions = portrait || (header.showCorrection && maxWidth < 700.dp)
            val actions: @Composable () -> Unit = {
                tabs.forEach { (id, label) ->
                    DetailTabButton(label, activeTab == id, btnShape) { activeTab = id }
                }
                if (hasWorkshop && showHeaderSteam) {
                    DetailTabButton("Steam ↗", false, btnShape) {
                        ui.open("https://steamcommunity.com/sharedfiles/filedetails/?id=$workshopId")
                    }
                }
                if (header.showCorrection) {
                    DetailTabButton(ui.t("Correct a translation"), false, btnShape, enabled = !detailLoading) {
                        editing = WorkshopReviewSession(inputs.descriptionScope, translationState.effectiveTargetLanguage,
                            title, stripTerrariaAndBbCode(translatedTitle), description, inputs.descriptionScope.complete)
                    }
                }
                if (header.viewLabel.isNotEmpty()) {
                    DetailTabButton(ui.t(header.viewLabel), false, btnShape, enabled = header.canToggle) { original = !original }
                }
            }
            Column(Modifier.fillMaxSize()) {
                // Wide Split-Modal Header: Icon + Badge/Title/Subtitle on left, inline Tabs + Steam + Close on landscape
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            Modifier.weight(1f).padding(end = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Box(
                                Modifier
                                    .size(38.dp)
                                    .clip(shape)
                                    .background(colors.surfaceVariant)
                                    .border(1.dp, colors.outline, shape),
                                contentAlignment = Alignment.Center,
                            ) {
                                when {
                                    target.localIconData.startsWith("data:image/") -> LibraryThumbnail(target.localIconData)
                                    !detail?.optString("previewUrl").isNullOrBlank() ->
                                        StoreImage(detail!!.optString("previewUrl"), title, Modifier.fillMaxSize())
                                    else -> StoreIcon(if (target.appId == 1281930) "mod" else "wallpaper", Modifier.size(20.dp))
                                }
                            }
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    if (hasWorkshop) {
                                        Text(
                                            if (target.appId == 1281930) "tML Workshop" else "Workshop",
                                            Modifier
                                                .background(colors.primaryContainer, shape)
                                                .padding(horizontal = 6.dp, vertical = 1.dp),
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = colors.primary,
                                            maxLines = 1,
                                        )
                                    }
                                    Text(
                                        richTitle,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false),
                                    )
                                }
                                Text(subtitle, fontSize = 11.sp, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (!separateActions) actions()
                            PackButton("×", accessibility = ui.t("Close"), click = onClose)
                        }
                    }
                    if (separateActions) {
                        Row(
                            Modifier.align(Alignment.End).horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
                            verticalAlignment = Alignment.CenterVertically,
                        ) { actions() }
                    }
                    editing?.let { session ->
                        WorkshopTranslationEditor(
                            ui, session, !header.showCorrection || !session.matches(inputs.descriptionScope, translationState.effectiveTargetLanguage),
                            onClose = { editing = null },
                            onSaved = { editing = null; original = false },
                        )
                    }
                }

                HorizontalDivider(color = colors.outline)

                // Tab Content Body
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    when (activeTab) {
                        "config" -> {
                            if (isInstalled) ModConfigEditorTab(ui, localId, stripTerrariaAndBbCode(displayTitle), original) { configResult = it }
                        }
                        "changes" -> {
                            Column(
                                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Row(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        "${ui.t("Change Notes")} ($changesTotal)",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text("Steam Workshop", fontSize = 11.sp, color = colors.onSurfaceVariant)
                                }
                                HorizontalDivider(color = colors.outline)
                                when {
                                    changesLoading -> Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                                        CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.5.dp)
                                    }
                                    changes.isEmpty() -> Text(ui.t("No Workshop change notes available."), fontSize = 12.sp, color = colors.onSurfaceVariant)
                                    else -> changes.forEach { ch ->
                                        Column(
                                            Modifier
                                                .fillMaxWidth()
                                                .background(colors.surfaceVariant.copy(alpha = 0.35f), shape)
                                                .border(1.dp, colors.outline, shape)
                                                .padding(10.dp),
                                            verticalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            Text(
                                                formatEpochDate(ch.optLong("timestamp")),
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = colors.primary,
                                            )
                                            val formattedChange = remember(ch.optString("description"), translations, darkSurface, colors.primary) {
                                                formatTerrariaRichText(translations[ch.optString("description")] ?: ch.optString("description"), darkSurface = darkSurface, accentColor = colors.primary)
                                            }
                                            if (formattedChange.text.isNotBlank()) {
                                                Text(
                                                    formattedChange,
                                                    fontSize = 12.sp,
                                                    color = colors.onSurface,
                                                    lineHeight = 18.sp,
                                                )
                                            } else {
                                                Text(
                                                    ui.t("No description"),
                                                    fontSize = 12.sp,
                                                    color = colors.onSurfaceVariant,
                                                    lineHeight = 18.sp,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        "comments" -> {
                            Column(Modifier.fillMaxSize()) {
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 8.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        "${ui.t("Comments")} · $commentsTotal",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        ui.t(if (steamSignedIn) "Signed in: $steamAccount" else "Public read-only"),
                                        Modifier
                                            .background(colors.primaryContainer, shape)
                                            .padding(horizontal = 7.dp, vertical = 2.dp),
                                        fontSize = 10.sp,
                                        color = colors.primary,
                                    )
                                }
                                HorizontalDivider(color = colors.outline)
                                Column(
                                    Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    if (commentsError.isNotEmpty()) {
                                        Text(commentsError, fontSize = 12.sp, color = colors.error)
                                    }
                                    if (commentsLoading && comments.isEmpty()) {
                                        Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                                            CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.5.dp)
                                        }
                                    } else if (comments.isEmpty()) {
                                        Text(ui.t("No comments yet."), fontSize = 12.sp, color = colors.onSurfaceVariant)
                                    } else {
                                        comments.forEach { cm ->
                                            val isCreator = cm.optBoolean("isCreator")
                                            Row(
                                                Modifier
                                                    .fillMaxWidth()
                                                    .background(colors.surfaceVariant.copy(alpha = 0.35f), shape)
                                                    .border(1.dp, if (isCreator) colors.primary else colors.outline, shape)
                                                    .padding(10.dp),
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            ) {
                                                val avatar = cm.optString("avatar")
                                                Box(
                                                    Modifier
                                                        .size(30.dp)
                                                        .clip(CircleShape)
                                                        .background(colors.primaryContainer),
                                                    contentAlignment = Alignment.Center,
                                                ) {
                                                    if (avatar.isNotBlank()) StoreImage(avatar, null, Modifier.fillMaxSize())
                                                    else Text(cm.optString("author", "?").take(1).uppercase(), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                                }
                                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                                    Row(
                                                        Modifier.fillMaxWidth(),
                                                        horizontalArrangement = Arrangement.SpaceBetween,
                                                        verticalAlignment = Alignment.CenterVertically,
                                                    ) {
                                                        Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                                                            Text(cm.optString("author"), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                                            if (isCreator) SettingsBadge(ui.t("Creator"))
                                                        }
                                                        Text(cm.optString("timestamp"), fontSize = 10.sp, color = colors.onSurfaceVariant)
                                                    }
                                                    val formattedComment = remember(cm.optString("text"), translations, darkSurface, colors.primary) {
                                                        formatTerrariaRichText(translations[cm.optString("text")] ?: cm.optString("text"), darkSurface = darkSurface, accentColor = colors.primary)
                                                    }
                                                    Text(formattedComment, fontSize = 12.sp, lineHeight = 17.sp)
                                                }
                                            }
                                        }
                                        if (comments.size < commentsTotal) {
                                            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                                TextButton(
                                                    onClick = { loadComments(comments.size, append = true) },
                                                    enabled = !commentsLoading,
                                                ) {
                                                    Text(ui.t(if (commentsLoading) "Loading…" else "Load more comments"), fontSize = 12.sp)
                                                }
                                            }
                                        }
                                    }
                                }
                                HorizontalDivider(color = colors.outline)
                                // Comment composer bar (Steam-only post, anonymous read)
                                Box(Modifier.fillMaxWidth().padding(10.dp)) {
                                    if (!steamSignedIn) {
                                        Row(
                                            Modifier
                                                .fillMaxWidth()
                                                .background(colors.surfaceVariant.copy(alpha = 0.4f), shape)
                                                .border(1.dp, colors.outline, shape)
                                                .padding(horizontal = 12.dp, vertical = 8.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                                Icon(Icons.Rounded.Lock, null, Modifier.size(15.dp), tint = colors.onSurfaceVariant)
                                                Text(ui.t("Sign in with Steam to post a comment"), fontSize = 12.sp, color = colors.onSurfaceVariant)
                                            }
                                            LauncherButton(onClick = {
                                                onClose()
                                                ui.navigate("steam")
                                            }) { Text(ui.t("Sign in to Steam"), fontSize = 11.sp) }
                                        }
                                    } else {
                                        fun submitComment() {
                                            val text = commentDraft.trim()
                                            val creator = detail?.optString("creator").orEmpty()
                                            if (text.isEmpty() || creator.isBlank() || postingComment) return
                                            scope.launch {
                                                postingComment = true
                                                commentsError = ""
                                                try {
                                                    val res = ui.request(
                                                        "workshop.comments.post",
                                                        params("creator" to creator, "id" to workshopId, "comment" to text),
                                                    ) as JSONObject
                                                    commentDraft = ""
                                                    commentsTotal = res.optInt("total", commentsTotal + 1)
                                                    val refreshed = res.optJSONArray("comments").objects()
                                                    if (refreshed.isNotEmpty()) comments = refreshed
                                                    else loadComments(0, append = false)
                                                    ui.notify(ui.t("Comment posted"))
                                                } catch (e: CancellationException) {
                                                    throw e
                                                } catch (e: Exception) {
                                                    commentsError = e.message ?: ui.t("Failed to post comment")
                                                } finally {
                                                    postingComment = false
                                                }
                                            }
                                        }
                                        Row(
                                            Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            OutlinedTextField(
                                                value = commentDraft,
                                                onValueChange = { commentDraft = it.take(1000) },
                                                modifier = Modifier.weight(1f),
                                                singleLine = true,
                                                placeholder = { Text(ui.t("Add a Steam Workshop comment…"), fontSize = 12.sp) },
                                                textStyle = LocalTextStyle.current.copy(fontSize = 12.sp),
                                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                                                keyboardActions = KeyboardActions(onSend = { submitComment() }),
                                            )
                                            LauncherButton(
                                                onClick = ::submitComment,
                                                enabled = commentDraft.isNotBlank() && !postingComment,
                                            ) {
                                                Text(ui.t(if (postingComment) "Posting" else "Post"), fontSize = 12.sp)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        else -> {
                            // OVERVIEW TAB: Left = Visual Gallery Stage + Thumbs + Votes; Right = Description + #Tags + Metadata + Pinned Action Bar
                            val galleryBlock: @Composable (Modifier, Boolean) -> Unit = { mod, fillHero ->
                                Column(mod, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (previews.isNotEmpty()) {
                                        val safeShot = shotIndex.coerceIn(0, previews.lastIndex)
                                        val shot = previews[safeShot]
                                        val isYouTube = shot.optString("type") == "youtube"
                                        val ytId = shot.optString("youtubeId")
                                        val shotUrl = shot.optString("url")
                                        Box(
                                            Modifier
                                                .fillMaxWidth()
                                                .then(
                                                    if (fillHero) Modifier.weight(1f).heightIn(min = 165.dp)
                                                    else Modifier.height(195.dp),
                                                )
                                                .clip(shape)
                                                .background(Color(0xFF070B14))
                                                .border(1.dp, colors.outline, shape),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            // Subtle dimmed backdrop + uncropped Fit foreground so screenshot titles/art are never sliced off
                                            StoreImage(shotUrl, null, Modifier.fillMaxSize().alpha(0.22f), contentScale = ContentScale.Crop)
                                            StoreImage(shotUrl, title, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                                            Box(
                                                Modifier
                                                    .align(Alignment.BottomCenter)
                                                    .fillMaxWidth()
                                                    .background(
                                                        Brush.verticalGradient(listOf(Color.Transparent, Color(0xE0060A14))),
                                                    )
                                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                            ) {
                                                Row(
                                                    Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    Text(
                                                        shot.optString("filename").ifBlank { title },
                                                        fontSize = 11.sp,
                                                        fontWeight = FontWeight.Medium,
                                                        color = Color.White,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                        modifier = Modifier.weight(1f),
                                                    )
                                                    Text(
                                                        "${safeShot + 1} / ${previews.size}",
                                                        fontSize = 11.sp,
                                                        fontFamily = FontFamily.Monospace,
                                                        color = Color.White.copy(alpha = 0.88f),
                                                    )
                                                }
                                            }
                                            if (isYouTube && ytId.isNotBlank()) {
                                                LauncherButton(
                                                    onClick = { ui.open("https://www.youtube.com/watch?v=$ytId") },
                                                    modifier = Modifier.align(Alignment.Center),
                                                ) { Text("▶ YouTube", fontSize = 12.sp) }
                                            }
                                            if (previews.size > 1) {
                                                Text(
                                                    "‹",
                                                    Modifier
                                                        .align(Alignment.CenterStart)
                                                        .padding(start = 6.dp)
                                                        .size(28.dp)
                                                        .clip(CircleShape)
                                                        .background(Color(0xBF080C18))
                                                        .clickable { shotIndex = (safeShot - 1 + previews.size) % previews.size }
                                                        .wrapContentSize(Alignment.Center),
                                                    color = Color.White,
                                                    fontSize = 16.sp,
                                                    fontWeight = FontWeight.Bold,
                                                )
                                                Text(
                                                    "›",
                                                    Modifier
                                                        .align(Alignment.CenterEnd)
                                                        .padding(end = 6.dp)
                                                        .size(28.dp)
                                                        .clip(CircleShape)
                                                        .background(Color(0xBF080C18))
                                                        .clickable { shotIndex = (safeShot + 1) % previews.size }
                                                        .wrapContentSize(Alignment.Center),
                                                    color = Color.White,
                                                    fontSize = 16.sp,
                                                    fontWeight = FontWeight.Bold,
                                                )
                                            }
                                        }
                                        if (previews.size > 1) {
                                            Row(
                                                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            ) {
                                                previews.forEachIndexed { idx, p ->
                                                    val active = idx == safeShot
                                                    Box(
                                                        Modifier
                                                            .size(width = 82.dp, height = 46.dp)
                                                            .clip(shape)
                                                            .background(Color(0xFF0A0E1C))
                                                            .border(if (active) 2.dp else 1.dp, if (active) colors.primary else colors.outline, shape)
                                                            .clickable { shotIndex = idx },
                                                    ) {
                                                        StoreImage(p.optString("url"), null, Modifier.fillMaxSize())
                                                    }
                                                }
                                            }
                                        }
                                    }

                                    // Compact Social Bar (Upvote / Downvote / Share)
                                    if (hasWorkshop) {
                                        val votesUp = (detail?.optLong("votesUp") ?: 0L) + if (myVote == true) 1L else 0L
                                        val votesDown = (detail?.optLong("votesDown") ?: 0L) + if (myVote == false) 1L else 0L
                                        Row(
                                            Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            fun submitVote(up: Boolean) {
                                                if (!steamSignedIn) {
                                                    socialToast = ui.t("Sign in with Steam to vote")
                                                    return
                                                }
                                                if (voteBusy) return
                                                scope.launch {
                                                    voteBusy = true
                                                    socialToast = ""
                                                    try {
                                                        ui.request("workshop.vote", params("id" to workshopId, "voteUp" to up))
                                                        myVote = up
                                                        socialToast = ui.t(if (up) "Upvoted" else "Downvoted")
                                                    } catch (e: CancellationException) {
                                                        throw e
                                                    } catch (e: Exception) {
                                                        socialToast = e.message ?: ui.t("Vote failed")
                                                    } finally {
                                                        voteBusy = false
                                                    }
                                                }
                                            }
                                            DetailTabButton("👍 ${formatCompactCount(votesUp)}", myVote == true, btnShape) { submitVote(true) }
                                            DetailTabButton("👎 ${formatCompactCount(votesDown)}", myVote == false, btnShape) { submitVote(false) }
                                            DetailTabButton(ui.t("Share"), false, btnShape) {
                                                val shareUrl = "https://steamcommunity.com/sharedfiles/filedetails/?id=$workshopId"
                                                val share = Intent(Intent.ACTION_SEND)
                                                    .setType("text/plain")
                                                    .putExtra(Intent.EXTRA_SUBJECT, title)
                                                    .putExtra(Intent.EXTRA_TEXT, "$title\n$shareUrl")
                                                runCatching { context.startActivity(Intent.createChooser(share, ui.t("Share Workshop Link"))) }
                                            }
                                            if (socialToast.isNotEmpty()) {
                                                Text(socialToast, fontSize = 11.sp, color = colors.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            }
                                        }
                                    }
                                }
                            }

                            val infoScrollBlock: @Composable (Modifier) -> Unit = { mod ->
                                Column(mod, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    if (detailLoading && detail == null) {
                                        LinearProgressIndicator(Modifier.fillMaxWidth())
                                    }
                                    if (detailError.isNotEmpty()) {
                                        Text(detailError, fontSize = 12.sp, color = colors.error)
                                    }

                                    val rawDesc = descriptionResult.display(original)[description] ?: description
                                    val formattedDesc = remember(rawDesc, darkSurface, colors.primary) {
                                        formatTerrariaRichText(rawDesc, darkSurface = darkSurface, accentColor = colors.primary)
                                    }
                                    var expanded by remember(workshopId, description) { mutableStateOf(false) }
                                    val truncated = !expanded && formattedDesc.length > 4000
                                    Text(
                                        when {
                                            formattedDesc.text.isBlank() -> androidx.compose.ui.text.AnnotatedString(ui.t("No mod description available."))
                                            truncated -> formattedDesc.subSequence(0, if (formattedDesc[3999].isHighSurrogate()) 3999 else 4000)
                                            else -> formattedDesc
                                        },
                                        fontSize = 12.sp,
                                        color = colors.onSurface,
                                        lineHeight = 18.sp,
                                    )
                                    if (truncated) {
                                        TextButton(onClick = { expanded = true }) { Text(ui.t("Show full description")) }
                                    }

                                    // Feature #tag chips matching the approved design
                                    val tagChips = remember(detail, localMod) {
                                        buildList {
                                            detail?.optJSONArray("features")?.storeStrings()?.forEach { add("#$it") }
                                            if (isEmpty()) detail?.optJSONArray("tags")?.storeStrings()?.take(5)?.forEach { add("#$it") }
                                            val sideTag = detail?.optString("modSide")?.takeIf { it.isNotBlank() }
                                            if (sideTag != null) add(sideTag)
                                        }.distinct().take(6)
                                    }
                                    if (tagChips.isNotEmpty()) {
                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            tagChips.forEach { chip ->
                                                Text(
                                                    if (chip.startsWith("#")) "#" + (translations[chip.drop(1)] ?: chip.drop(1)) else translations[chip] ?: chip,
                                                    Modifier
                                                        .background(colors.primaryContainer.copy(alpha = 0.65f), shape)
                                                        .border(1.dp, colors.primary.copy(alpha = 0.35f), shape)
                                                        .padding(horizontal = 8.dp, vertical = 3.dp),
                                                    fontSize = 10.sp,
                                                    fontWeight = FontWeight.Medium,
                                                    color = colors.primary,
                                                )
                                            }
                                        }
                                    }

                                    // Compact Metadata Card
                                    Column(
                                        Modifier
                                            .fillMaxWidth()
                                            .background(colors.surfaceVariant.copy(alpha = 0.32f), shape)
                                            .border(1.dp, colors.outline, shape)
                                            .padding(10.dp),
                                        verticalArrangement = Arrangement.spacedBy(5.dp),
                                    ) {
                                        if (hasWorkshop && detail != null) {
                                            val info = detail!!
                                            MetaRow(ui.t("Subscribers"), formatCompactCount(info.optLong("subscriptions")))
                                            val modSide = info.optString("modSide").ifBlank { "—" }
                                            MetaRow(ui.t("Mod Side"), translations[modSide] ?: modSide)
                                            val tmlVers = info.optJSONArray("tmlVersions").storeStrings()
                                            if (tmlVers.isNotEmpty()) MetaRow("tModLoader", tmlVers.joinToString(", "))
                                            val langs = info.optJSONArray("languages").storeStrings()
                                            if (langs.isNotEmpty()) {
                                                val shown = langs.take(4).joinToString(", ") + if (langs.size > 4) " +${langs.size - 4}" else ""
                                                MetaRow(ui.t("Languages"), shown)
                                            }
                                            MetaRow(ui.t("Posted"), formatEpochDate(info.optLong("timeCreated")))
                                            MetaRow(ui.t("Updated"), formatEpochDate(info.optLong("timeUpdated")))
                                            HorizontalDivider(color = colors.outline)
                                            Row(
                                                Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                            ) {
                                                Text(
                                                    ui.t("Change Notes →"),
                                                    Modifier.clickable { activeTab = "changes" },
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = colors.primary,
                                                )
                                                Text(
                                                    "Steam ↗",
                                                    Modifier.clickable {
                                                        ui.open("https://steamcommunity.com/sharedfiles/filedetails/?id=$workshopId")
                                                    },
                                                    fontSize = 11.sp,
                                                    color = colors.primary,
                                                )
                                            }
                                        } else if (localMod != null) {
                                            MetaRow(ui.t("Mod ID"), localId)
                                            if (versionStr.isNotBlank()) MetaRow(ui.t("Version"), versionStr)
                                            if (sizeBytes > 0) MetaRow(ui.t("Size"), librarySize(sizeBytes))
                                            MetaRow(ui.t("Source"), ui.t(if (isBuiltin) "Built-in components" else "Local .tmod file"))
                                        }

                                        // Dependencies / Required Mods
                                        if (dependencies.isNotEmpty()) {
                                            HorizontalDivider(color = colors.outline)
                                            Text(ui.t("Required Mods"), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                            dependencies.forEach { dep ->
                                                Text(
                                                    "• ${dep.label(titleResult, original)}",
                                                    if (dep.link) Modifier.clickable {
                                                        ui.open("https://steamcommunity.com/sharedfiles/filedetails/?id=${dep.title.workshopId}")
                                                    } else Modifier,
                                                    fontSize = 11.sp,
                                                    color = if (dep.link) colors.primary else colors.onSurfaceVariant,
                                                )
                                            }
                                        }
                                    }

                                    if (deleteArmed && enabledDependents.isNotEmpty()) {
                                        Text(
                                            ui.t("Warning: enabled mod(s) depend on this mod and will be disabled: ") +
                                                enabledDependents.joinToString(ui.t(", ")),
                                            fontSize = 11.sp,
                                            color = colors.error,
                                        )
                                    }
                                }
                            }

                            // Pinned Footer Action Bar (Workshop ID on left + Primary CTA & safe 2-tap Delete on right)
                            val pinnedFooter: @Composable () -> Unit = {
                                Column {
                                    HorizontalDivider(color = colors.outline)
                                    Row(
                                        Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 14.dp, vertical = 8.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            when {
                                                hasWorkshop -> "Workshop ID $workshopId"
                                                localId.isNotBlank() -> localId
                                                else -> ""
                                            },
                                            fontSize = 11.sp,
                                            fontFamily = FontFamily.Monospace,
                                            color = colors.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f).padding(end = 8.dp),
                                        )
                                        Row(
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            if (isInstalled && !isBuiltin) {
                                                OutlinedButton(
                                                    onClick = {
                                                        if (!deleteArmed) {
                                                            deleteArmed = true
                                                        } else {
                                                            deleteArmed = false
                                                            ui.action("mods.delete", params("id" to localId))
                                                            onDeleted?.invoke(localId)
                                                            onClose()
                                                        }
                                                    },
                                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                                    colors = ButtonDefaults.outlinedButtonColors(
                                                        contentColor = colors.error,
                                                        containerColor = if (deleteArmed) colors.errorContainer else Color.Transparent,
                                                    ),
                                                ) {
                                                    Text(
                                                        ui.t(if (deleteArmed) "Tap again to delete" else "Delete"),
                                                        fontSize = 11.sp,
                                                        fontWeight = if (deleteArmed) FontWeight.Bold else FontWeight.Medium,
                                                    )
                                                }
                                            }
                                            val updTarget = modUpdateTarget(localMod, target.updateMatch, title)
                                            if (updTarget != null) {
                                                StoreWorkshopDownload(ui, updTarget, title)
                                            } else if (!isInstalled && hasWorkshop) {
                                                val dep = target.dependency
                                                val installed = dep?.let { required ->
                                                    ui.state.optJSONArray("mods").objects().firstOrNull {
                                                        it.optString("id").equals(required.name, true) && it.libraryString("error").isBlank()
                                                    }
                                                }
                                                if (dep != null && dep.satisfiedBy(installed?.optString("version"))) {
                                                    Text("✓ ${ui.t("Installed")}", color = colors.primary)
                                                } else {
                                                    StoreWorkshopDownload(ui, dep?.args() ?: params("appId" to target.appId, "id" to workshopId), title, translationModId = modId)
                                                }
                                            } else if (isInstalled && !isBuiltin && onToggleEnabled != null) {
                                                val enabledNow = localMod.optBoolean("enabled")
                                                LauncherButton(
                                                    onClick = { onToggleEnabled(localId, !enabledNow) },
                                                ) {
                                                    Text(ui.t(if (enabledNow) "Disable this mod" else "Enable Mod"), fontSize = 12.sp)
                                                }
                                            } else if (isInstalled) {
                                                Text(
                                                    "✓ ${ui.t("Installed")}",
                                                    Modifier
                                                        .clip(btnShape)
                                                        .background(colors.primaryContainer)
                                                        .border(1.dp, colors.primary.copy(alpha = 0.5f), btnShape)
                                                        .padding(horizontal = 12.dp, vertical = 6.dp),
                                                    fontSize = 12.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = colors.primary,
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            Column(Modifier.fillMaxSize()) {
                                if (portrait) {
                                    Column(
                                        Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(14.dp),
                                        verticalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        galleryBlock(Modifier.fillMaxWidth(), false)
                                        infoScrollBlock(Modifier.fillMaxWidth())
                                    }
                                } else {
                                    Row(
                                        Modifier.weight(1f).fillMaxWidth().padding(14.dp),
                                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                                    ) {
                                        galleryBlock(Modifier.weight(0.56f).fillMaxHeight(), true)
                                        infoScrollBlock(Modifier.weight(0.44f).fillMaxHeight().verticalScroll(rememberScrollState()))
                                    }
                                }
                                pinnedFooter()
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailTabButton(
    label: String,
    active: Boolean,
    shape: androidx.compose.ui.graphics.Shape,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Text(
        label,
        Modifier
            .clip(shape)
            .background(if (active) colors.primaryContainer else colors.surfaceVariant.copy(alpha = 0.4f))
            .border(1.dp, if (active) colors.primary else colors.outline, shape)
            .clickable(enabled = enabled, role = androidx.compose.ui.semantics.Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        fontSize = 11.sp,
        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
        color = if (active) colors.primary else colors.onSurface,
        maxLines = 1,
    )
}

@Composable
private fun MetaRow(label: String, value: String) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top,
    ) {
        Text(label, fontSize = 11.sp, color = colors.onSurfaceVariant, modifier = Modifier.padding(end = 8.dp))
        Text(value, fontSize = 11.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}
