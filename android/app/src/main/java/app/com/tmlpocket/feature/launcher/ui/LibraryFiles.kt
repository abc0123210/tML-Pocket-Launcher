package app.com.tmlpocket.feature.launcher.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import app.com.tmlpocket.R
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

private val importKinds = listOf(
    "terraria-steam" to "Steam ZIP", "terraria-gog" to "GOG Linux .sh", "tml" to "tModLoader ZIP",
    "mod" to "Game mods", "texture" to "Resource pack · ZIP", "pack" to "Mod pack · JSON", "patch" to "Patch · JSON / CS / TMLPATCH",
    "backup-import" to "Import backup",
)

private fun isTerrariaImport(kind: String) = kind == "terraria" || kind == "terraria-steam" || kind == "terraria-gog"

private fun LauncherUi.fileOperationReady(kind: String) =
    if (isTerrariaImport(kind)) terrariaResourceReady else !state.optBoolean("busy")

@Composable
internal fun LibraryImports(ui: LauncherUi) {
    LibraryList {
        items(importKinds, key = { it.first }) { (kind, label) ->
            LibraryImportButton(ui, kind, label)
        }
    }
}

@Composable
internal fun LibraryImportMenu(ui: LauncherUi) {
    val t = ui::t
    var choosing by rememberSaveable { mutableStateOf(false) }
    var kind by rememberSaveable { mutableStateOf<String?>(null) }
    val liquid = LocalLauncherSkin.current == "liquid"
    val enabled = !ui.state.optBoolean("busy")
    if (liquid) {
        val colors = MaterialTheme.colorScheme
        val dark = colors.background.luminance() < .45f
        val input = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
        val shape = androidx.compose.foundation.shape.CircleShape
        Box(
            Modifier
                .height(40.dp)
                .graphicsLayer { alpha = if (enabled) 1f else .5f }
                .launcherGlass(GlassRole.TopBar, 28.dp, capsule = true)
                .background(colors.primary.copy(alpha = if (dark) .24f else .14f), shape)
                .then(if (enabled) Modifier.launcherGlassPress(28.dp, capsule = true) else Modifier)
                .clickable(input, null, enabled, role = Role.Button) { choosing = true }
                .padding(horizontal = 15.dp),
            contentAlignment = Alignment.Center,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                Icon(painterResource(R.drawable.launcher_download), null, Modifier.size(15.dp), tint = colors.primary)
                Text(t("Import"), fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = colors.primary)
            }
        }
    } else {
        FilledTonalButton(onClick = { choosing = true }, enabled = enabled,
            contentPadding = PaddingValues(horizontal = 16.dp)) {
            Icon(painterResource(R.drawable.launcher_download), null, Modifier.size(15.dp))
            Spacer(Modifier.width(7.dp))
            Text(t("Import"), fontSize = 12.sp)
        }
    }
    if (choosing) LauncherImportScreen({ choosing = false }) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val padding = when {
                maxWidth < 346.dp -> 12.dp
                maxWidth < 500.dp -> 24.dp
                else -> 29.dp
            }
            val columns = 2
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(padding)) {
                Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(t("Import"), Modifier.weight(1f), fontSize = 21.sp,fontWeight = FontWeight.Bold)
                    IconButton(onClick = { choosing = false }, modifier = Modifier.size(40.dp)) {
                        Icon(painterResource(R.drawable.launcher_close), t("Close"), Modifier.size(16.dp))
                    }
                }
                Text(t("Choose the type of file to import."), Modifier.padding(top = 15.dp,bottom = 3.dp),
                    fontSize = 12.sp,lineHeight = 20.sp,color = MaterialTheme.colorScheme.onSurfaceVariant)
                val options = listOf(
                    Triple("mod", "Import mods", "Select one or more local .tmod files"),
                    Triple("texture", "Import a resource pack", "Terraria resource pack ZIP"),
                    Triple("pack", "Import a mod pack", "Launcher mod pack manifest (JSON)"),
                )
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    options.chunked(columns).forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            row.forEach { (id,title,detail) ->
                                LauncherButton(onClick = { choosing = false; kind = id }, modifier = Modifier.weight(1f),
                                    cornerRadius = 20.dp,
                                    contentPadding = PaddingValues(horizontal = 14.dp,vertical = 10.dp)) {
                                    Icon(painterResource(R.drawable.launcher_folder), null, Modifier.size(20.dp))
                                    Column(Modifier.weight(1f).heightIn(min = 56.dp).padding(start = 5.dp),verticalArrangement = Arrangement.Center) {
                                        Text(t(title),fontSize = 13.sp,lineHeight = 20.sp,fontWeight = FontWeight.SemiBold)
                                        Text(t(detail),fontSize = 11.sp,lineHeight = 17.sp,color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                            repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
            }
        }
    }
    kind?.let { selected -> LibraryImportPicker(ui,selected,{ kind = null }) {} }
}

@Composable
internal fun LibraryImportButton(ui: LauncherUi, kind: String, label: String = "Import", onComplete: () -> Unit = {}) {
    val t = ui::t
    var show by rememberSaveable { mutableStateOf(false) }
    LibraryButton(t(label), ui.fileOperationReady(kind)) { show = true }
    var showSteam by rememberSaveable { mutableStateOf(false) }
    if (show) LibraryImportPicker(ui,kind,{ show = false }) {
        if (kind == "terraria-steam") showSteam = true
        onComplete()
    }
    if (showSteam) LauncherAlertDialog(onDismissRequest = { showSteam = false }, title = { Text(t("Steam assets imported")) },
        text = { Text(t("Sign in to a Steam account that owns Terraria before launching. The launcher checks ownership online each time you start the game.")) },
        confirmButton = { Button(onClick = { showSteam = false; ui.navigate("steam") }) { Text(t("Open Steam")) } },
        dismissButton = { TextButton(onClick = { showSteam = false }) { Text(t("Close")) } })
}

@Composable
internal fun LibraryImportPicker(ui: LauncherUi, kind: String, dismiss: () -> Unit, onComplete: () -> Unit) {
    val t = ui::t
    val queue = LocalStoreDownloads.current
    LibraryFilePicker(ui, kind, dismiss) { files, _ ->
        if (kind == "backup-import") ui.request("backups.import", params("files" to files))
        else {
            val result = ui.request("import", params("kind" to kind, "files" to files))
            if (kind == "pack") {
                val installed = ui.state.optJSONArray("mods").objects()
                    .filter { it.isNull("error") || it.optString("error").isBlank() }
                    .map { it.getString("id").lowercase() }.toSet()
                for (id in (result as JSONArray).storeStrings().distinctBy { it.lowercase() }) {
                    if (id.lowercase() !in installed)
                        queue.enqueue("workshop.download", params("appId" to 1281930, "expectedMod" to id, "title" to id), id, t("tModLoader Workshop"))
                }
            }
        }
        if (kind != "terraria-steam") ui.notify(t(when (kind) {
            "backup-import" -> "Backup imported."
            "terraria-gog" -> "GOG assets were imported and verified. You can launch the game without signing in."
            "vulkan-driver" -> "Vulkan driver imported and selected."
            else -> "Files imported and verified."
        }))
        onComplete()
    }
}

@Composable
internal fun LibraryFilePicker(
    ui: LauncherUi,
    kind: String,
    onDismiss: () -> Unit,
    suggestedName: String = "",
    chooseDirectory: Boolean = false,
    onChoose: suspend (files: JSONArray, destination: JSONObject) -> Unit,
) {
    SharedFilePicker(kind, onDismiss, suggestedName, chooseDirectory,
        language = ui.language, t = ui::t, granted = ui.state.optBoolean("storageGranted"),
        rootsRequest = { ui.request("files.roots") as JSONObject },
        listRequest = { request ->
            ui.request("files.list", request) as JSONObject
        },
        requestPermission = { ui.action("files.permission") }, ready = ui.fileOperationReady(kind),
        operationMessage = if (kind == "translation") "" else ui.state.libraryString("message"),
        importRunning = ui.operationRunning("import"),
        // Translation installation runs in the picker scope, not the controller's task queue.
        cancelTask = if (kind == "translation") null else {
            { if (isTerrariaImport(kind)) ui.action("cancel", params("operation" to "import")) else ui.action("cancel") }
        },
        onChoose = onChoose)
}

@Composable
internal fun SharedFilePicker(
    kind: String, onDismiss: () -> Unit, suggestedName: String = "", chooseDirectory: Boolean = false,
    language: String, t: (String) -> String, granted: Boolean,
    rootsRequest: suspend () -> JSONObject, listRequest: suspend (JSONObject) -> JSONObject,
    requestPermission: () -> Unit, ready: Boolean = true, operationMessage: String = "",
    importRunning: Boolean = false, cancelTask: (() -> Unit)? = null,
    onChoose: suspend (files: JSONArray, destination: JSONObject) -> Unit,
) {
    var root by rememberSaveable(kind) { mutableStateOf("") }
    var path by rememberSaveable(kind) { mutableStateOf("") }
    var query by rememberSaveable(kind) { mutableStateOf("") }
    var sort by rememberSaveable { mutableStateOf("name") }
    var name by rememberSaveable(kind) { mutableStateOf(suggestedName) }
    var offset by remember { mutableIntStateOf(0) }
    var revision by remember { mutableIntStateOf(0) }
    var access by remember { mutableStateOf<JSONObject?>(null) }
    var listing by remember { mutableStateOf<JSONObject?>(null) }
    var error by remember { mutableStateOf("") }
    var pending by remember { mutableStateOf(false) }
    // Preserve tap order when multiple archives contain the same save.
    var selected by remember(kind) { mutableStateOf<Map<Pair<String, String>, Boolean>>(emptyMap()) }
    val mixed = kind == "backup-import"
    fun toggle(file: Pair<String, String>, directory: Boolean) {
        when {
            file in selected -> selected = selected - file
            !mixed && kind != "mod" -> selected = mapOf(file to directory)
            selected.size < 100 -> selected = selected + (file to directory)
            else -> error = t("Select up to 100 items")
        }
    }
    val scope = rememberCoroutineScope()
    val destinationMode = chooseDirectory || kind in listOf("export", "backup-export", "control-layout-folder")
    val needsName = suggestedName.isNotEmpty() || kind == "export"
    fun go(newRoot: String, newPath: String) {
        root = newRoot
        path = newPath
        offset = 0
        query = ""
    }
    LaunchedEffect(granted, revision) {
        try {
            val result = rootsRequest()
            access = result
            val roots = result.optJSONArray("roots").objects()
            val accessible = roots.map { it.optString("id") }.toSet()
            selected = selected.filterKeys { it.first in accessible }
            if (roots.none { it.optString("id") == root }) {
                val preferred = roots.firstOrNull { it.optString("id") == "storage" } ?: roots.firstOrNull()
                go(preferred?.optString("id").orEmpty(), "")
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.localizedMessage.orEmpty() }
    }
    LaunchedEffect(root, path, kind, query, sort, offset, revision) {
        listing = null
        if (root.isEmpty()) return@LaunchedEffect
        error = ""
        if (query.isNotEmpty()) delay(200)
        try {
            listing = listRequest(params("root" to root, "path" to path, "kind" to kind,
                "query" to query.trim(), "sort" to sort, "offset" to offset))
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.localizedMessage.orEmpty() }
    }
    val roots = access?.optJSONArray("roots").objects().map {
        val label = it.optString("label")
        it.optString("id") to if (label.startsWith("External storage ")) t("External storage {number}").replace("{number}", label.substringAfterLast(' ')) else t(label)
    }
    val locations = if (roots.any { it.first == "storage" }) roots + listOf("@Download" to t("Downloads folder"), "@Documents" to t("Documents folder")) else roots
    val location = if (root == "storage" && path in listOf("Download", "Documents")) "@" + path else root
    var info by rememberSaveable { mutableStateOf(false) }
    val dismissPicker = { if (!pending) onDismiss() }
    val picker: @Composable () -> Unit = {
        val label = t(when (kind) {
            "terraria-steam" -> "Steam files · ZIP"
            "terraria-gog" -> "GOG installer · .sh"
            "translation" -> "Translation package · ZIP"
            "translation-corrections" -> "Correction file · JSONL"
            "image" -> "Background · PNG / JPG / WebP"
            "vulkan-driver" -> "Vulkan driver · ZIP"
            "backup-import" -> "Import saves · ZIP or folder"
            "backup-export" -> "Export save backup · ZIP"
            "export" -> "Export mod pack · JSON"
            else -> importKinds.find { it.first == kind }?.second.orEmpty()
        })
        val colors = MaterialTheme.colorScheme
        val rootPath = access?.optJSONArray("roots").objects().find { it.optString("id") == root }?.optString("path").orEmpty()
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth().height(44.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(t(if (destinationMode) "Save file" else "Choose files"), fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Text(label, Modifier.weight(1f), color = colors.onSurfaceVariant, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                FileIcon(R.drawable.launcher_close, t("Close"), !pending, onClick = onDismiss)
            }
            val pathBar: @Composable () -> Unit = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    FileChoice(t("Storage location"), location, locations, !pending) {
                        if (it.startsWith('@')) go("storage", it.drop(1)) else go(it, "")
                    }
                    FileIcon(R.drawable.launcher_arrow, t("Parent folder"), path.isNotEmpty() && !pending, reverse = true) {
                        go(root, path.substringBeforeLast('/', ""))
                    }
                    Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                        if (path.isEmpty()) Text(t("Root folder"), color = colors.onSurfaceVariant, fontSize = 11.sp)
                        val segments = path.split('/').filter { it.isNotEmpty() }
                        segments.forEachIndexed { i, part ->
                            Text("/", color = colors.onSurfaceVariant)
                            Text(part, Modifier.clickable(enabled = !pending) { go(root, segments.take(i+1).joinToString("/")) }
                                .padding(6.dp), fontSize = 12.sp, maxLines = 1)
                        }
                    }
                    FileIcon(R.drawable.launcher_info, t("Storage information")) { info = !info }
                    FileIcon(R.drawable.launcher_reset, t("Refresh files"), !pending && listing != null) { revision++ }
                }
            }
            val tools: @Composable () -> Unit = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    CompactInputField(t("Search current folder"), query, !pending, Modifier.weight(1f)) { query = it; offset = 0 }
                    FileChoice(t("Sort files"), sort,
                        listOf("name" to t("Name"), "modified" to t("Last modified"), "size" to t("File size")), !pending) {
                        sort = it; offset = 0
                    }
                }
            }
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val viewportWidth = maxWidth + 32.dp
                if (viewportWidth <= 600.dp) Column(verticalArrangement = Arrangement.spacedBy(6.dp)) { pathBar(); tools() }
                else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.weight(1f)) { pathBar() }
                    Box(Modifier.width(if (viewportWidth <= 800.dp) 220.dp else 320.dp)) { tools() }
                }
            }
            if (access?.optBoolean("granted") == false) {
                Row(Modifier.fillMaxWidth().background(colors.secondaryContainer.copy(alpha = .45f), RoundedCornerShape(9.dp)).padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(t("Grant access to browse shared files on this device"), Modifier.weight(1f), fontSize = 11.sp)
                    LibraryButton(t("Grant file access"), !pending, onClick = requestPermission)
                }
            }
            if (mixed) Text(t("Only saves in Players and Worlds will be imported. Files with matching names will be overwritten."),
                color = colors.onSurfaceVariant, fontSize = 11.sp)
            if (info) Text(listOf(t(access?.libraryString("restricted").orEmpty()),
                if (root == "launcher") t("Current folder: {path}").replace("{path}", rootPath) else "").filter { it.isNotBlank() }.joinToString("\n"),
                color = colors.onSurfaceVariant, fontSize = 11.sp)
            if (error.isNotBlank()) Row(verticalAlignment = Alignment.CenterVertically) {
                Text(t(error), Modifier.weight(1f), color = colors.error, fontSize = 12.sp)
                LibraryButton(t("Reload data"), !pending) { revision++ }
            }
            val entries = listing?.optJSONArray("entries").objects()
            val date = remember(language) { DateFormat.getDateInstance(DateFormat.SHORT, Locale.forLanguageTag(language)) }
            val listShape = RoundedCornerShape(12.dp)
            key(root, path, query, sort, offset) {
                LazyColumn(Modifier.weight(1f).fillMaxWidth().clip(listShape).border(1.dp, colors.outlineVariant, listShape)) {
                    if (entries.isEmpty()) item {
                        Column(Modifier.fillMaxWidth().padding(vertical = 28.dp, horizontal = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(t(when {
                                error.isNotEmpty() -> "Files are currently unavailable"
                                listing == null -> "Loading folder…"
                                query.isNotEmpty() -> "No matches in this folder"
                                else -> "No supported files in this folder"
                            }), fontSize = 13.sp)
                            Text(label + if (kind == "mod") t(" · Select up to 100 files") else "", fontSize = 11.sp)
                        }
                    }
                    items(entries, key = { it.optString("path") }) { entry ->
                        val folder = entry.optBoolean("directory")
                        val entryPath = entry.getString("path")
                        val file = root to entryPath
                        val checked = file in selected
                        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).background(if (checked) colors.secondaryContainer else Color.Transparent)
                            .clickable(enabled = !pending && (folder || !destinationMode) &&
                                (folder || entry.optBoolean("selectable", true))) {
                                if (folder) go(root, entryPath) else toggle(file, false)
                            }.padding(horizontal = 12.dp, vertical = 7.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(30.dp,34.dp).background(if (folder) colors.tertiaryContainer else colors.secondaryContainer, RoundedCornerShape(8.dp)),
                                contentAlignment = Alignment.Center) {
                                Icon(painterResource(if (folder) R.drawable.launcher_folder else R.drawable.launcher_file), null, Modifier.size(18.dp))
                            }
                            Column(Modifier.weight(1f)) {
                                Text(entry.optString("name"), fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                val modified = entry.optLong("modified")
                                Text((if (folder) t("Folder") else librarySize(entry.optLong("size"))) +
                                    if (modified > 0) " · " + date.format(Date(modified)) else "", color = colors.onSurfaceVariant, fontSize = 11.sp)
                            }
                            if (mixed) {
                                Checkbox(checked = checked, onCheckedChange = { toggle(file, folder) },
                                    enabled = !pending && entry.optBoolean("selectable", true),
                                    modifier = Modifier.semantics { contentDescription = entry.optString("name") })
                            }
                            if (folder || (!mixed && checked)) Icon(painterResource(if (folder) R.drawable.launcher_chevron else R.drawable.launcher_check),
                                null, Modifier.size(16.dp), tint = colors.onSurfaceVariant)
                            else if (!mixed) Text("+", color = colors.onSurfaceVariant)
                        }
                        HorizontalDivider(color = colors.outlineVariant)
                    }
                }
            }
            if (needsName) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(t("File name"), fontSize = 12.sp)
                CompactInputField(t("Export file name"), name, !pending, Modifier.weight(1f)) { name = it.take(128) }
            }
            val terrariaImport = isTerrariaImport(kind)
            val handlingSelection = pending && (!terrariaImport || importRunning)
            if (handlingSelection && operationMessage.isNotBlank()) Text(t(operationMessage), fontSize = 12.sp)
            Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                val summary = when {
                    selected.isNotEmpty() -> t("{count} selected").replace("{count}", selected.size.toString())
                    listing != null -> t("Items: {count}").replace("{count}", listing?.optInt("total").toString())
                    else -> t("Reading")
                }
                Text(summary, Modifier.weight(1f), color = colors.onSurfaceVariant, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (selected.isNotEmpty()) FileIcon(R.drawable.launcher_close, t("Clear selection"), !pending) { selected = emptyMap() }
                if ((listing?.optInt("total") ?: 0) > 100) {
                    FileIcon(R.drawable.launcher_arrow, t("Previous page of files"), !pending && offset > 0, reverse = true) { offset = (offset - 100).coerceAtLeast(0) }
                    FileIcon(R.drawable.launcher_arrow, t("Next page of files"), !pending && listing?.optBoolean("hasMore") == true) { offset += 100 }
                }
                LibrarySurfaceButton(t(if (pending && cancelTask != null) "Cancel task" else "Cancel"), enabled = !pending || (handlingSelection && cancelTask != null), onClick = {
                    if (!pending) onDismiss() else cancelTask?.invoke()
                }, modifier = Modifier.height(38.dp), compact = true)
                Button(enabled = !pending && ready && listing != null &&
                    (if (destinationMode) !needsName || name.isNotBlank() else selected.isNotEmpty()), onClick = {
                        if (pending || !ready) return@Button
                        pending = true
                        scope.launch {
                            try {
                                val files = JSONArray(selected.map { (file, folder) ->
                                    params("root" to file.first, "path" to file.second).apply { if (mixed) put("directory", folder) }
                                })
                                val destination = params("root" to root, "path" to path).apply { if (needsName) put("name", name) }
                                onChoose(files, destination)
                                onDismiss()
                            } catch (e: CancellationException) { throw e }
                            catch (e: Exception) { error = e.localizedMessage.orEmpty() }
                            finally { pending = false }
                        }
                    }) {
                    val confirm = when {
                        pending -> t("Processing…")
                        destinationMode -> t("Save to this folder")
                        mixed || kind == "translation" -> t("Import")
                        kind == "image" -> t("Use this image")
                        selected.isNotEmpty() -> t("Import files ({count})").replace("{count}", selected.size.toString())
                        else -> t("Import")
                    }
                    Text(confirm, fontSize = 12.sp, maxLines = 1)
                }
            }
        }
    }
    if (destinationMode && kind != "backup-export") LauncherPopup(dismissPicker, LauncherPopupKind.Files, picker)
    else LauncherImportScreen(dismissPicker, picker)
}

@Composable
private fun FileIcon(icon: Int, label: String, enabled: Boolean = true, reverse: Boolean = false, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(36.dp)) {
        Icon(painterResource(icon), label, Modifier.size(17.dp).rotate(if (reverse) 180f else 0f))
    }
}

@Composable
private fun FileChoice(label: String, value: String, choices: List<Pair<String,String>>, enabled: Boolean, change: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box(Modifier.widthIn(min = 100.dp, max = 150.dp)) {
        LibrarySurfaceButton(choices.find { it.first == value }?.second ?: label, enabled = enabled,
            onClick = { open = true }, modifier = Modifier.height(36.dp).semantics { contentDescription = label }, compact = true)
        LauncherSelectMenu(open, { open = false }) {
            choices.forEach { (id, name) -> DropdownMenuItem(text = { Text(name) }, onClick = { open = false; change(id) }) }
        }
    }
}

@Composable
internal fun CompactInputField(label: String, value: String, enabled: Boolean, modifier: Modifier, change: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    BasicTextField(value, change, modifier.height(38.dp).border(1.dp, colors.outlineVariant, RoundedCornerShape(10.dp))
        .semantics { contentDescription = label }.padding(horizontal = 10.dp), enabled = enabled, singleLine = true,
        textStyle = MaterialTheme.typography.bodySmall.copy(color = colors.onSurface),
        decorationBox = { inner -> Box(contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) Text(label, color = colors.onSurfaceVariant, fontSize = 12.sp, maxLines = 1)
            inner()
        } })
}
