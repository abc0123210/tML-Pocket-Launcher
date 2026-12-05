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
    "mod" to "游戏模组", "texture" to "材质包 · ZIP", "pack" to "模组包 · JSON", "patch" to "补丁 · JSON",
    "backup-import" to "导入备份",
)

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
                Text(ui.t("导入"), fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = colors.primary)
            }
        }
    } else {
        FilledTonalButton(onClick = { choosing = true }, enabled = enabled,
            contentPadding = PaddingValues(horizontal = 16.dp)) {
            Icon(painterResource(R.drawable.launcher_download), null, Modifier.size(15.dp))
            Spacer(Modifier.width(7.dp))
            Text(ui.t("导入"), fontSize = 12.sp)
        }
    }
    if (choosing) LauncherImportScreen({ choosing = false }) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val padding = if (maxWidth < 500.dp) 24.dp else 29.dp
            val columns = ((maxWidth - padding * 2 + 8.dp) / 153.dp).toInt().coerceIn(1,3)
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(padding)) {
                Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(ui.t("导入"), Modifier.weight(1f), fontSize = 21.sp,fontWeight = FontWeight.Bold)
                    IconButton(onClick = { choosing = false }, modifier = Modifier.size(40.dp)) {
                        Icon(painterResource(R.drawable.launcher_close), ui.t("关闭"), Modifier.size(16.dp))
                    }
                }
                Text(ui.t("选择要导入的文件类型。"), Modifier.padding(top = 15.dp,bottom = 3.dp),
                    fontSize = 12.sp,lineHeight = 20.sp,color = MaterialTheme.colorScheme.onSurfaceVariant)
                val options = listOf(Triple("mod","导入模组","本地 .tmod 文件，可多选"),
                    Triple("texture","导入材质","Terraria 材质包 ZIP"),Triple("pack","导入整合包","启动器模组包清单 JSON"))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    options.chunked(columns).forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            row.forEach { (id,title,detail) ->
                                LauncherButton(onClick = { choosing = false; kind = id }, modifier = Modifier.weight(1f),
                                    cornerRadius = 20.dp,
                                    contentPadding = PaddingValues(horizontal = 14.dp,vertical = 10.dp)) {
                                    Icon(painterResource(R.drawable.launcher_folder), null, Modifier.size(20.dp))
                                    Column(Modifier.weight(1f).heightIn(min = 56.dp).padding(start = 5.dp),verticalArrangement = Arrangement.Center) {
                                        Text(ui.t(title),fontSize = 13.sp,lineHeight = 20.sp,fontWeight = FontWeight.SemiBold)
                                        Text(ui.t(detail),fontSize = 11.sp,lineHeight = 17.sp,color = MaterialTheme.colorScheme.onSurfaceVariant)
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
internal fun LibraryImportButton(ui: LauncherUi, kind: String, label: String = "导入", onComplete: () -> Unit = {}) {
    var show by rememberSaveable { mutableStateOf(false) }
    LibraryButton(ui.t(label), !ui.state.optBoolean("busy")) { show = true }
    var showSteam by rememberSaveable { mutableStateOf(false) }
    if (show) LibraryImportPicker(ui,kind,{ show = false }) {
        if (kind == "terraria-steam") showSteam = true
        onComplete()
    }
    if (showSteam) LauncherAlertDialog(onDismissRequest = { showSteam = false }, title = { Text(ui.t("Steam 资源已导入")) },
        text = { Text(ui.t("启动前需要登录拥有 Terraria 的 Steam 账户。每次启动都会在线验证游戏所有权。")) },
        confirmButton = { Button(onClick = { showSteam = false; ui.navigate("steam") }) { Text(ui.t("前往 Steam")) } },
        dismissButton = { TextButton(onClick = { showSteam = false }) { Text(ui.t("关闭")) } })
}

@Composable
internal fun LibraryImportPicker(ui: LauncherUi, kind: String, dismiss: () -> Unit, onComplete: () -> Unit) {
    LibraryFilePicker(ui, kind, dismiss) { files, _ ->
        if (kind == "backup-import") ui.request("backups.import", files.getJSONObject(0))
        else ui.request("import", params("kind" to kind, "files" to files))
        if (kind != "terraria-steam") ui.notify(ui.t(when (kind) {
            "backup-import" -> "存档备份已导入。"
            "terraria-gog" -> "GOG 资源已导入并校验，无需登录即可启动。"
            else -> "文件已导入并校验。"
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
    val selected = remember(kind) { mutableStateListOf<Pair<String, String>>() }
    val scope = rememberCoroutineScope()
    val destinationMode = chooseDirectory || kind in listOf("export", "backup-export", "control-layout-folder")
    val needsName = suggestedName.isNotEmpty() || kind in listOf("export", "backup-export")
    fun go(newRoot: String, newPath: String) {
        root = newRoot
        path = newPath
        offset = 0
        query = ""
    }
    LaunchedEffect(ui.state.optBoolean("storageGranted"), revision) {
        try {
            val result = ui.request("files.roots") as JSONObject
            access = result
            val roots = result.optJSONArray("roots").objects()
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
            listing = ui.request("files.list", params("root" to root, "path" to path, "kind" to kind,
                "query" to query.trim(), "sort" to sort, "offset" to offset)) as JSONObject
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.localizedMessage.orEmpty() }
    }
    val roots = access?.optJSONArray("roots").objects().map {
        val label = it.optString("label")
        it.optString("id") to if (label.startsWith("外部存储 ")) ui.t("外部存储 {number}").replace("{number}", label.substringAfterLast(' ')) else ui.t(label)
    }
    val locations = if (roots.any { it.first == "storage" }) roots + listOf("@Download" to ui.t("下载目录"), "@Documents" to ui.t("文档目录")) else roots
    val location = if (root == "storage" && path in listOf("Download", "Documents")) "@" + path else root
    var info by rememberSaveable { mutableStateOf(false) }
    val dismissPicker = { if (!pending) onDismiss() }
    val picker: @Composable () -> Unit = {
        val label = ui.t(when (kind) {
            "terraria-steam" -> "Steam 资源 · ZIP"
            "terraria-gog" -> "GOG 安装包 · .sh"
            "image" -> "背景 · PNG / JPG / WebP"
            "backup-import" -> "导入存档备份 · ZIP"
            "backup-export" -> "导出存档备份 · ZIP"
            "export" -> "导出模组包 · JSON"
            else -> importKinds.find { it.first == kind }?.second.orEmpty()
        })
        val colors = MaterialTheme.colorScheme
        val rootPath = access?.optJSONArray("roots").objects().find { it.optString("id") == root }?.optString("path").orEmpty()
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth().height(44.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(ui.t(if (destinationMode) "保存文件" else "选择文件"), fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Text(label, Modifier.weight(1f), color = colors.onSurfaceVariant, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                FileIcon(R.drawable.launcher_close, ui.t("关闭"), !pending, onClick = onDismiss)
            }
            val pathBar: @Composable () -> Unit = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    FileChoice(ui.t("存储位置"), location, locations, !pending) {
                        if (it.startsWith('@')) go("storage", it.drop(1)) else go(it, "")
                    }
                    FileIcon(R.drawable.launcher_arrow, ui.t("上一级目录"), path.isNotEmpty() && !pending, reverse = true) {
                        go(root, path.substringBeforeLast('/', ""))
                    }
                    Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                        if (path.isEmpty()) Text(ui.t("根目录"), color = colors.onSurfaceVariant, fontSize = 11.sp)
                        val segments = path.split('/').filter { it.isNotEmpty() }
                        segments.forEachIndexed { i, part ->
                            Text("/", color = colors.onSurfaceVariant)
                            Text(part, Modifier.clickable(enabled = !pending) { go(root, segments.take(i+1).joinToString("/")) }
                                .padding(6.dp), fontSize = 12.sp, maxLines = 1)
                        }
                    }
                    FileIcon(R.drawable.launcher_info, ui.t("存储说明")) { info = !info }
                    FileIcon(R.drawable.launcher_reset, ui.t("刷新文件"), !pending && listing != null) { revision++ }
                }
            }
            val tools: @Composable () -> Unit = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    CompactInputField(ui.t("搜索当前目录"), query, !pending, Modifier.weight(1f)) { query = it; offset = 0 }
                    FileChoice(ui.t("文件排序"), sort,
                        listOf("name" to ui.t("名称"), "modified" to ui.t("最近修改"), "size" to ui.t("文件大小")), !pending) {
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
                    Text(ui.t("需要授权才能浏览手机共享文件"), Modifier.weight(1f), fontSize = 11.sp)
                    LibraryButton(ui.t("授予文件访问权限"), !pending) { ui.action("files.permission") }
                }
            }
            if (info) Text(listOf(ui.t(access?.libraryString("restricted").orEmpty()),
                if (root == "launcher") ui.t("当前目录：{path}").replace("{path}", rootPath) else "").filter { it.isNotBlank() }.joinToString("\n"),
                color = colors.onSurfaceVariant, fontSize = 11.sp)
            if (error.isNotBlank()) Row(verticalAlignment = Alignment.CenterVertically) {
                Text(ui.t(error), Modifier.weight(1f), color = colors.error, fontSize = 12.sp)
                LibraryButton(ui.t("重新读取"), !pending) { revision++ }
            }
            val entries = listing?.optJSONArray("entries").objects()
            val date = remember(ui.language) { DateFormat.getDateInstance(DateFormat.SHORT, Locale.forLanguageTag(ui.language)) }
            val listShape = RoundedCornerShape(12.dp)
            key(root, path, query, sort, offset) {
                LazyColumn(Modifier.weight(1f).fillMaxWidth().clip(listShape).border(1.dp, colors.outlineVariant, listShape)) {
                    if (entries.isEmpty()) item {
                        Column(Modifier.fillMaxWidth().padding(vertical = 28.dp, horizontal = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(ui.t(when {
                                error.isNotEmpty() -> "暂时无法显示文件"
                                listing == null -> "正在读取目录…"
                                query.isNotEmpty() -> "当前目录中没有匹配项"
                                else -> "当前目录没有支持的文件"
                            }), fontSize = 13.sp)
                            Text(label + if (kind == "mod") ui.t(" · 可多选，最多 100 个") else "", fontSize = 11.sp)
                        }
                    }
                    items(entries, key = { it.optString("path") }) { entry ->
                        val folder = entry.optBoolean("directory")
                        val entryPath = entry.getString("path")
                        val file = root to entryPath
                        val checked = file in selected
                        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).background(if (checked) colors.secondaryContainer else Color.Transparent)
                            .clickable(enabled = !pending && (folder || !destinationMode)) {
                                when {
                                    folder -> go(root, entryPath)
                                    checked -> selected.remove(file)
                                    else -> {
                                        if (kind != "mod") selected.clear()
                                        if (selected.size < 100) selected.add(file) else ui.notify(ui.t("请选择文件；模组最多可选择 100 个"))
                                    }
                                }
                            }.padding(horizontal = 12.dp, vertical = 7.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(30.dp,34.dp).background(if (folder) colors.tertiaryContainer else colors.secondaryContainer, RoundedCornerShape(8.dp)),
                                contentAlignment = Alignment.Center) {
                                Icon(painterResource(if (folder) R.drawable.launcher_folder else R.drawable.launcher_file), null, Modifier.size(18.dp))
                            }
                            Column(Modifier.weight(1f)) {
                                Text(entry.optString("name"), fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                val modified = entry.optLong("modified")
                                Text((if (folder) ui.t("文件夹") else librarySize(entry.optLong("size"))) +
                                    if (modified > 0) " · " + date.format(Date(modified)) else "", color = colors.onSurfaceVariant, fontSize = 11.sp)
                            }
                            if (folder || checked) Icon(painterResource(if (folder) R.drawable.launcher_chevron else R.drawable.launcher_check),
                                null, Modifier.size(16.dp), tint = colors.onSurfaceVariant)
                            else Text("+", color = colors.onSurfaceVariant)
                        }
                        HorizontalDivider(color = colors.outlineVariant)
                    }
                }
            }
            if (needsName) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(ui.t("文件名"), fontSize = 12.sp)
                CompactInputField(ui.t("导出文件名"), name, !pending, Modifier.weight(1f)) { name = it.take(128) }
            }
            if (pending) Text(ui.t(ui.state.libraryString("message")), fontSize = 12.sp)
            Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                val summary = when {
                    selected.isNotEmpty() -> ui.t("已选 {count} 个").replace("{count}", selected.size.toString())
                    listing != null -> ui.t("{count} 项").replace("{count}", listing?.optInt("total").toString())
                    else -> ui.t("读取中")
                }
                Text(summary, Modifier.weight(1f), color = colors.onSurfaceVariant, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (selected.isNotEmpty()) FileIcon(R.drawable.launcher_close, ui.t("清空选择"), !pending) { selected.clear() }
                if ((listing?.optInt("total") ?: 0) > 100) {
                    FileIcon(R.drawable.launcher_arrow, ui.t("上一页文件"), !pending && offset > 0, reverse = true) { offset = (offset - 100).coerceAtLeast(0) }
                    FileIcon(R.drawable.launcher_arrow, ui.t("下一页文件"), !pending && listing?.optBoolean("hasMore") == true) { offset += 100 }
                }
                LibrarySurfaceButton(ui.t(if (pending) "取消任务" else "取消"), onClick = { if (pending) ui.action("cancel") else onDismiss() },
                    modifier = Modifier.height(38.dp), compact = true)
                Button(enabled = !pending && listing != null && (if (destinationMode) !needsName || name.isNotBlank() else selected.isNotEmpty()), onClick = {
                        pending = true
                        scope.launch {
                            try {
                                val files = JSONArray(selected.map { (r, p) -> params("root" to r, "path" to p) })
                                onChoose(files, params("root" to root, "path" to path, "name" to name))
                                onDismiss()
                            } catch (e: CancellationException) { throw e }
                            catch (e: Exception) { error = e.localizedMessage.orEmpty() }
                            finally { pending = false }
                        }
                    }) {
                    val confirm = when {
                        pending -> ui.t("正在处理…")
                        destinationMode -> ui.t("保存到此目录")
                        kind == "image" -> ui.t("使用此图片")
                        selected.isNotEmpty() -> ui.t("导入 {count} 个文件").replace("{count}", selected.size.toString())
                        else -> ui.t("导入")
                    }
                    Text(confirm, fontSize = 12.sp, maxLines = 1)
                }
            }
        }
    }
    if (destinationMode) LauncherPopup(dismissPicker, LauncherPopupKind.Files, picker)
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
