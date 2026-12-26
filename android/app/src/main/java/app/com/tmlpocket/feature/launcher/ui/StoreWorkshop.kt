package app.com.tmlpocket.feature.launcher.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.com.tmlpocket.feature.mods.TranslationTitle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.text.Normalizer
import java.util.Locale

private const val MODS = 1281930
private val workshopId = Regex("[0-9]{1,20}")
private val workshopWhitespace = Regex("\\s+")
private val workshopSeparators = Regex("[\\p{P}\\p{Z}\\s]+")

private fun normalize(text: String) =
    Normalizer.normalize(text, Normalizer.Form.NFKC)
        .lowercase(Locale.ROOT)
        .trim()
        .replace(workshopWhitespace, " ")

private fun compact(text: String) = text.replace(workshopSeparators, "")

internal fun JSONObject.tag(tag: String): String {
    val values = optJSONObject("keyValues") ?: return ""
    val name = values.keys().asSequence().firstOrNull { it.equals(tag, ignoreCase = true) } ?: return ""
    return values.optString(name)
}

internal fun scoreWorkshopMatch(
    rawTitle: String,
    rawInternalName: String,
    subs: Long,
    votes: Long,
    query: String,
): Double {
    val term = normalize(stripTerrariaAndBbCode(query))
    if (term.isEmpty()) return 0.0
    val key = compact(term)
    val terms = term.split(' ').filter(String::isNotBlank)
    val title = normalize(stripTerrariaAndBbCode(rawTitle))
    val name = compact(title)
    val internal = normalize(rawInternalName)
    val internalCompact = compact(internal)
    val safeSubs = subs.coerceAtLeast(0L)
    val safeVotes = votes.coerceAtLeast(0L)
    val titleScore =
        when {
            title == term || (key.isNotEmpty() && (name == key || internalCompact == key)) -> 50.0
            key.isNotEmpty() && (name.startsWith(key) || title.startsWith(term) || internalCompact.startsWith(key)) -> 40.0
            terms.isNotEmpty() && terms.all { title.contains(it) } -> 30.0
            key.isNotEmpty() && (name.contains(key) || internalCompact.contains(key)) -> 20.0
            else -> 0.0
        }
    return titleScore + kotlin.math.ln(1.0 + safeSubs) * 3.5 + kotlin.math.ln(1.0 + safeVotes) * 1.5
}

internal fun rankWorkshop(items: List<JSONObject>, query: String, keepServerSort: Boolean): List<JSONObject> {
    if (query.isBlank() || keepServerSort) return items
    return items
        .map { item ->
            val subs = item.optLong("subscriptions").coerceAtLeast(0L)
            val score = scoreWorkshopMatch(
                rawTitle = item.optString("title"),
                rawInternalName = item.tag("name"),
                subs = subs,
                votes = item.optLong("votesUp"),
                query = query,
            )
            Triple(item, score, subs)
        }
        .sortedWith(
            compareByDescending<Triple<JSONObject, Double, Long>> { it.second }.thenByDescending { it.third },
        )
        .map { it.first }
}

private suspend fun readWorkshopItem(ui: LauncherUi, app: Int, id: String): JSONObject {
    require(workshopId.matches(id)) { ui.t("Enter a Steam Workshop item ID.") }
    val item = ui.request("workshop.details", params("appId" to app, "id" to id)) as JSONObject
    check(item.optInt("appId") == app && item.optString("id") == id) { ui.t("Steam returned an item that does not match the selected Workshop.") }
    return item
}

private fun installedMod(ui: LauncherUi, name: String) =
    ui.state.optJSONArray("mods").objects().find {
        it.optString("id").equals(name, ignoreCase = true) &&
            (it.isNull("error") || it.optString("error").isEmpty())
    }

private suspend fun workshopDependencies(ui: LauncherUi, id: String): List<WorkshopDependency> {
    val info = readWorkshopItem(ui, MODS, id)
    val children = mutableListOf<WorkshopDependency>()
    for (childId in info.optJSONArray("dependencyIds").storeStrings().distinct()) {
        if (childId == id || !workshopId.matches(childId)) continue
        val child =
            try {
                readWorkshopItem(ui, MODS, childId)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        val internal = child?.tag("name").orEmpty()
        val title = child?.optString("title").orEmpty().ifBlank { internal.ifBlank { childId } }
        children.add(WorkshopDependency(internal, title, childId))
    }
    return mergeDependencies(children, info.tag("modreferences"), info.tag("name"))
}

internal fun WorkshopDependency.translationTitle() = TranslationTitle(title.ifBlank { name }, workshopId, name)

@Composable
internal fun StoreWorkshopDownload(
    ui: LauncherUi,
    target: JSONObject,
    title: String,
    compact: Boolean = false,
    translationModId: String = "",
) {
    val queue = LocalStoreDownloads.current
    val scope = rememberCoroutineScope()
    val app = target.optInt("appId")
    val id = target.optString("id")
    val source = if (app == MODS) "tModLoader Workshop" else "Terraria Workshop"
    val task = queue.matching("workshop.download", target)
    val instance = ui.state.optString("activeInstance")
    var failed by remember(instance, id, title) { mutableStateOf("") }
    var dependencies by remember(instance, id, title) { mutableStateOf(emptyList<WorkshopDependency>()) }
    var checking by remember(instance, id, title) { mutableStateOf(false) }
    fun enqueue() {
        if (ui.state.optString("activeInstance") == instance) {
            queue.enqueue(
                "workshop.download",
                JSONObject(target.toString()).put("title", title),
                title,
                source,
                translationModId,
            )
        }
    }
    fun check() {
        if (app != MODS || id.isBlank()) {
            enqueue()
            return
        }
        checking = true
        failed = ""
        scope.launch {
            try {
                val required = workshopDependencies(ui, id)
                if (ui.state.optString("activeInstance") == instance) {
                    if (required.isEmpty()) enqueue() else dependencies = required
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed = e.message ?: "Could not load workshop details"
            } finally {
                checking = false
            }
        }
    }
    val label =
        when {
            task?.status == "paused" -> ui.t("Paused")
            task?.status == "queued" -> ui.t("Queued")
            task?.status == "running" -> {
                val progress = queue.liveTask(task.id)?.optInt("progress", -1) ?: -1
                if (progress >= 0) "$progress%" else ui.t("Downloading")
            }
            checking -> ui.t("Reading…")
            target.optString("expectedVersion").isNotBlank() ->
                ui.t("Update to {version}").replace("{version}", target.optString("expectedVersion"))
            else -> ui.t("Download and install")
        }
    val click: () -> Unit = { if (task != null) queue.focused = task.id else check() }
    val compactPillShape = if (LocalLauncherSkin.current == "liquid") RoundedCornerShape(999.dp) else MaterialTheme.shapes.small
    if (compact) {
        val compactLabel = when {
            task?.status == "paused" -> ui.t("Paused")
            task?.status == "queued" -> ui.t("Queued")
            task?.status == "running" -> {
                val progress = queue.liveTask(task.id)?.optInt("progress", -1) ?: -1
                if (progress >= 0) "$progress%" else ui.t("Downloading")
            }
            checking -> "…"
            target.optString("expectedVersion").isNotBlank() -> "↑ ${target.optString("expectedVersion")}"
            else -> ui.t("Install")
        }
        val colors = MaterialTheme.colorScheme
        Text(
            compactLabel,
            Modifier
                .clip(compactPillShape)
                .background(if (task != null) colors.primaryContainer else colors.primary)
                .clickable(enabled = !checking, onClick = click)
                .padding(horizontal = 10.dp, vertical = 4.dp),
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (task != null) colors.primary else colors.onPrimary,
            maxLines = 1,
        )
    } else {
        StoreAction(onClick = click, enabled = !checking) {
            StoreIcon("download")
            Spacer(Modifier.width(5.dp))
            Text(label)
        }
    }
    if (failed.isNotBlank() || dependencies.isNotEmpty()) {
        val close = {
            failed = ""
            dependencies = emptyList<WorkshopDependency>()
        }
        LauncherAlertDialog(
            onDismissRequest = close,
            title = { Text(ui.t(if (failed.isNotBlank()) "Could not check dependencies" else "Download required mods")) },
            text = {
                Column {
                    if (failed.isNotBlank()) Text(ui.t(failed))
                    else {
                        val parent = TranslationTitle(title, id, translationModId.ifBlank { target.libraryString("expectedMod") })
                        val children = remember(dependencies) { dependencies.map { it.translationTitle() } }
                        val translations = rememberWorkshopTitles(ui, listOf(parent) + children)
                        Text(ui.t("{name} lists the following workshop dependencies.").replace("{name}", translations.title(parent)))
                        children.forEach { Text(translations.title(it)) }
                    }
                }
            },
            confirmButton = {
                StoreAction(
                    onClick = {
                        if (failed.isNotBlank()) {
                            close()
                            check()
                        } else {
                            if (ui.state.optString("activeInstance") == instance) {
                                dependencies.forEach {
                                    queue.enqueue(
                                        "workshop.download",
                                        it.args(),
                                        it.title,
                                        source,
                                    )
                                }
                            }
                            close()
                            enqueue()
                        }
                    },
                ) {
                    Text(ui.t(if (failed.isNotBlank()) "Retry" else "Download all"))
                }
            },
            dismissButton = {
                StoreAction(
                    onClick = {
                        close()
                        enqueue()
                    },
                ) {
                    Text(ui.t("Download this mod only"))
                }
            },
        )
    }
}
