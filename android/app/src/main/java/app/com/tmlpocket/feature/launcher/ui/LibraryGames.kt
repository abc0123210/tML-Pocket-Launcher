package app.com.tmlpocket.feature.launcher.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import android.content.Context
import app.com.tmlpocket.R
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

@Composable
private fun releaseIndex(): JSONObject {
    val context = LocalContext.current
    return remember(context) {
        context.resources.openRawResource(R.raw.tml_release_info).bufferedReader().use { JSONObject(it.readText()) }
    }
}

private fun releaseLabel(ui: LauncherUi, index: JSONObject, version: String): String {
    val release = index.optJSONObject(version.trim().trimStart('v', 'V')) ?: return ui.t("发行通道未知")
    val channel = ui.t(if (release.optBoolean("preview")) "预览版" else "稳定版")
    return listOf(channel, release.optString("published")).filter(String::isNotEmpty).joinToString(" · ")
}

@Composable
internal fun LibraryGames(ui: LauncherUi) {
    var downloads by rememberSaveable { mutableStateOf(false) }
    val tml = ui.state.libraryString("tml")
    val index = releaseIndex()
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (ui.gameTab == "terraria") LibraryEditions(ui)
        else if (downloads) {
            BackHandler { downloads = false }
            LibraryCatalog(ui, onClose = { downloads = false }) { ui.navigate("installed-versions") }
        }
        else LibraryList {
            item {
                LibraryCard(ui.t("tModLoader 版本")) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Image(painterResource(R.drawable.launcher_tmodloader), null, Modifier.size(64.dp))
                        Column(Modifier.weight(1f)) {
                            Text(if (tml.isEmpty()) ui.t("尚未安装 tModLoader") else "tModLoader $tml", style = MaterialTheme.typography.titleMedium)
                            if (tml.isNotEmpty()) Text(releaseLabel(ui, index, tml), style = MaterialTheme.typography.bodySmall)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            val versions = ui.state.optJSONArray("installedVersions").objects().filter { it.optBoolean("available") }
                            if (versions.isNotEmpty()) {
                                var expanded by remember { mutableStateOf(false) }
                                Box {
                                    LibraryButton(ui.t("切换版本")) { expanded = true }
                                    LauncherSelectMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                                        versions.forEach { version ->
                                            DropdownMenuItem(text = { Text(version.optString("version")) }, onClick = {
                                                expanded = false
                                                ui.action("versions.select", params("id" to version.getString("id")))
                                            })
                                        }
                                    }
                                }
                            }
                            if (tml.isEmpty()) LibraryImportButton(ui, "tml") else LibraryButton(ui.t("版本管理")) { ui.navigate("installed-versions") }
                        }
                    }
                }
            }
            item {
                LibraryCard(ui.t("tModLoader 发行版本"), headerAction = {
                    LibraryButton(ui.t("展开下载")) { downloads = true }
                })
            }
        }
    }
}

@Composable
private fun LibraryEditions(ui: LauncherUi) {
    var inspection by remember { mutableStateOf<JSONObject?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    var inspectFailed by remember { mutableStateOf(false) }
    var dialog by rememberSaveable { mutableStateOf("") }
    var importing by rememberSaveable { mutableStateOf("") }
    var packageName by rememberSaveable { mutableStateOf("") }
    val installed = ui.state.optJSONArray("installedTerraria").objects()
    val sources = listOf("steam" to "Steam", "gog" to "GOG", "android" to "Terraria PE")
    val ready = !ui.state.optBoolean("busy")
    var openingGog by remember { mutableStateOf(false) }
    fun openStore(source: String) {
        if (source != "gog") {
            ui.navigate(source)
            return
        }
        if (openingGog) return
        openingGog = true
        ui.run {
            try {
                val account = (ui.request("store.status") as JSONObject).getJSONObject("gog")
                if (account.optString("phase") == "ready" || ui.request("store.gog.authorize") != false) {
                    ui.navigate("gog")
                }
            } finally {
                openingGog = false
            }
        }
    }
    val converting = !ready && ui.state.optString("operation") == "terraria.mobile.convert"
    val conversionProgress = if (converting) ui.state.optInt("progress", -1) else null
    val packages = inspection?.optJSONArray("packages").objects()
    val detected = packages.firstOrNull { it.optString("status") == "unity" }
    val available = detected != null && inspection?.libraryString("targetTml").orEmpty().isNotEmpty()
    LaunchedEffect(revision, ui.state.optInt("packageRevision")) {
        try { inspection = ui.request("terraria.mobile.inspect") as JSONObject; inspectFailed = false }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { inspectFailed = true }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val screen = LocalConfiguration.current.screenWidthDp
        val compact = screen <= 480
        val unit = (screen * .00114f).coerceIn(.8f,1.8f)
        val columns = if (compact) 1 else (maxWidth / 208.dp).toInt().coerceIn(1,3)
        val dark = MaterialTheme.colorScheme.surface.luminance() < .4f
        val cardHeight = maxOf(234f, 267*unit).dp
        val rows = (sources.size + columns - 1) / columns
        val gridShape = MaterialTheme.shapes.small
        LazyVerticalGrid(GridCells.Fixed(columns), modifier = Modifier.heightIn(max = cardHeight * rows + 4.dp * rows)
            .border(2.dp, MaterialTheme.colorScheme.outline, gridShape),
            contentPadding = PaddingValues(2.dp), horizontalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 7.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            items(sources.size) { i ->
                val (id, label) = sources[i]
                val local = installed.find { it.optString("source") == id }
                val color = listOf(Color(0xff265a89), Color(0xff63427c), Color(0xff246855))[i]
                val header = listOf(Color(0xffe5f0f7), Color(0xffefe9f5), Color(0xffe7f1ed))[i]
                val ink = if (dark) Color.White else listOf(Color(0xff183a57), Color(0xff563679), Color(0xff315c50))[i]
                val paper = if (dark) MaterialTheme.colorScheme.surfaceContainerHigh else Color(0xffedf3f7)
                val shape = RoundedCornerShape((12*unit).dp)
                Column(Modifier.fillMaxWidth().height(cardHeight)
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape)
                    .background(MaterialTheme.colorScheme.surface, shape).padding((7*unit).dp),
                    verticalArrangement = Arrangement.spacedBy((7*unit).dp)) {
                    Column(Modifier.fillMaxWidth().weight(1f).background(if (dark) MaterialTheme.colorScheme.surfaceContainer else header,
                        RoundedCornerShape(7.dp)).padding(horizontal = 12.dp, vertical = 3.dp), verticalArrangement = Arrangement.SpaceEvenly) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            val logo = listOf(R.drawable.library_steam_brand, R.drawable.library_gog_brand, R.drawable.library_terraria_mobile)[i]
                            Image(painterResource(logo), null, Modifier.size(32.dp), colorFilter = if (dark && i < 2) ColorFilter.tint(Color.White) else null)
                            Text(label, color = ink, fontSize = (21*unit).sp, fontWeight = FontWeight.Bold, maxLines = 1)
                        }
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(local?.libraryString("version") ?: ui.t("未安装"),
                                Modifier.background(MaterialTheme.colorScheme.secondaryContainer, RoundedCornerShape(50)).padding(horizontal = 8.dp, vertical = 2.dp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = (13*unit).sp)
                            LibrarySurfaceButton(ui.t(if (local == null) "安装游戏" else "管理"), enabled = ready,
                                onClick = { dialog = id }, modifier = Modifier.widthIn(min = (70*unit).dp).height(if (compact) 26.dp else 30.dp), compact = true)
                        }
                    }
                    if (i < 2) {
                        EditionAction(ui.t("登录") + " " + label, R.drawable.library_login, color, Color.White, ready && (id != "gog" || !openingGog)) { openStore(id) }
                        EditionAction(ui.t("本地导入"), R.drawable.library_folder, paper, ink, ready) { importing = id }
                    } else {
                        EditionAction(ui.t("转换资源"), if (available) R.drawable.library_unlock else R.drawable.library_lock,
                            if (available) color else paper, if (available) Color.White else ink, ready && available, progress = conversionProgress) {
                            ui.action("terraria.mobile.convert", params("packageName" to detected?.getString("packageName")))
                        }
                        val hint = if (inspectFailed) "安装包检查失败，请重新检测" else if (inspection == null) "正在检查本机安装包…" else if (available) "已检测到可转换的安装包"
                            else if (packages.isEmpty()) "安装手机版后可转换资源" else "当前安装包或转换配置不受支持"
                        EditionAction(ui.t(hint), null, paper, ink, true) { dialog = id }
                    }
                }
            }
        }
    }
    if (dialog.isNotEmpty()) {
        val source = dialog
        val current = installed.find { it.optString("source") == source }
        val label = sources.first { it.first == source }.second
        LauncherAlertDialog(onDismissRequest = { dialog = "" }, title = { Text(label) },
            text = { Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (current != null) {
                    Text(current.optString("version"))
                    if (current.optBoolean("hasPeTextures")) Text(ui.t("带 PE 纹理"))
                    if (current.optBoolean("active")) Text(ui.t("当前使用"))
                    else LibraryButton(ui.t("使用此版本"), ready) { ui.action("terraria.select", params("source" to source)); dialog = "" }
                    LibraryConfirm(ui, "卸载", label, ui.t("删除此版本的游戏资源。存档和模组会保留。"), ready) {
                        ui.action("terraria.uninstall", params("source" to source)); dialog = ""
                    }
                }
                if (source != "android") {
                    LibraryButton(ui.t("本地导入"), ready) { dialog = ""; importing = source }
                    LibraryButton(ui.t("登录并下载"), ready && (source != "gog" || !openingGog)) { dialog = ""; openStore(source) }
                } else {
                    val selected = packages.find { it.optString("packageName") == packageName } ?: detected ?: packages.firstOrNull()
                    if (packages.size > 1) LibraryChoice(ui.t("切换 Terraria 版本"), selected?.optString("packageName").orEmpty(),
                        packages.map { it.optString("packageName") to it.optString("packageName") }) { packageName = it }
                    if (selected != null) Text(ui.t("已检测到 Terraria {version}，共 {count} 个 APK。")
                        .replace("{version}", selected.optString("version")).replace("{count}", selected.optInt("apkCount").toString()))
                    else Text(ui.t("本机未检测到 Google Play 版 Terraria PE。"))
                    LibraryButton(ui.t("重新检测"), ready) { revision++ }
                    if (conversionProgress != null) Surface(shape = RoundedCornerShape(7.dp), color = Color.Transparent) {
                        ConversionProgress(ui.t("转换资源"), conversionProgress, MaterialTheme.colorScheme.primary)
                    } else if (packages.isEmpty()) LibraryButton(ui.t("前往 Google Play")) { ui.action("terraria.mobile.openStore") }
                    else LibraryButton(ui.t("转换资源"), ready && available && selected?.optString("status") == "unity") {
                        ui.action("terraria.mobile.convert", params("packageName" to selected?.optString("packageName")))
                    }
                    if (converting) LibraryButton(ui.t("取消")) { ui.action("cancel") }
                }
            } }, confirmButton = { TextButton(onClick = { dialog = "" }) { Text(ui.t("关闭")) } })
    }
    if (importing.isNotEmpty()) {
        val source = importing
        LibraryFilePicker(ui, "terraria-" + source, { importing = "" }) { files, _ ->
            ui.request("import", params("kind" to "terraria-" + source, "files" to files))
            if (source == "steam") dialog = source else ui.notify(ui.t("GOG 资源已导入并校验，无需登录即可启动。"))
        }
    }
}

@Composable
private fun ConversionProgress(label: String, progress: Int, ink: Color) {
    val percent = progress.coerceIn(0, 100)
    val fraction by androidx.compose.animation.core.animateFloatAsState(percent / 100f, label = "conversion")
    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterVertically)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f), color = ink, style = MaterialTheme.typography.labelLarge)
            if (progress >= 0) Text("$percent%", color = ink,
                fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge)
        }
        val track = ink.copy(alpha = .14f)
        val bar = Modifier.fillMaxWidth().height(6.dp)
        if (progress < 0) LinearProgressIndicator(modifier = bar, color = ink, trackColor = track)
        else LinearProgressIndicator(progress = { fraction }, modifier = bar, color = ink,
            trackColor = track, gapSize = 0.dp, drawStopIndicator = {})
    }
}

@Composable
private fun ColumnScope.EditionAction(label: String, icon: Int?, background: Color, ink: Color, enabled: Boolean, progress: Int? = null, run: () -> Unit) {
    val unit = (LocalConfiguration.current.screenWidthDp * .00114f).coerceIn(.8f,1.8f)
    if (progress != null) {
        Surface(modifier = Modifier.fillMaxWidth().weight(1.05f), shape = RoundedCornerShape(7.dp),
            color = background) {
            ConversionProgress(label, progress, ink)
        }
        return
    }
    Surface(onClick = run, enabled = enabled, color = background, contentColor = ink, shape = RoundedCornerShape(7.dp),
        modifier = Modifier.fillMaxWidth().weight(1.05f).then(if (enabled) Modifier else Modifier.drawWithCache {
            val stroke = Stroke(1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 2.dp.toPx())))
            onDrawWithContent { drawContent(); drawRoundRect(ink, cornerRadius = CornerRadius(7.dp.toPx()), style = stroke) }
        })) {
        if (icon == null) Box(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 12.dp)
            .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(6.dp)), contentAlignment = Alignment.Center) {
            Text(label, color = ink, fontSize = (14*unit).sp)
        } else Row(Modifier.padding(horizontal = (21*unit).dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            if (icon != null) Icon(painterResource(icon), null, Modifier.size(21.dp), tint = ink)
            Text(label, color = ink, fontSize = (15*unit).sp)
        }
    }
}

@Composable
internal fun LibraryVersions(ui: LauncherUi) {
    val versions = ui.state.optJSONArray("installedVersions").objects()
    val releaseInfo = releaseIndex()
    val ready = !ui.state.optBoolean("busy")
    LibraryList {
        item { LibraryActions {
            LibraryButton(ui.t("tModLoader 发行版本")) { ui.navigate("versions") }
            LibraryImportButton(ui, "tml", "导入 ZIP")
        } }
        if (versions.isEmpty()) item { Text(ui.t("尚未安装 tModLoader")) }
        items(versions, key = { it.getString("id") }) { version ->
            val active = version.optBoolean("active")
            val available = version.optBoolean("available")
            val title = version.optString("version")
            val id = params("id" to version.getString("id"))
            LibraryCard(title, releaseLabel(ui, releaseInfo, title) + " · " + ui.t(if (available) "发行文件已校验" else "文件缺失或校验失败，请重新安装")) {
                LibraryActions {
                    LibraryButton(ui.t(if (active) "已选为启动版本" else "设为启动版本"), ready && available && !active) {
                        ui.action("versions.select", id)
                    }
                    val warning = if (active) "仅删除此版本的发行文件，保留存档、模组和 Terraria 资源。卸载后自动选择其他可用版本；没有可用版本时需重新安装。"
                        else "仅删除此版本的发行文件，保留存档、模组和 Terraria 资源。当前启动版本不受影响。"
                    LibraryConfirm(ui, "卸载", ui.t("卸载 {version}？").replace("{version}", title), ui.t(warning), ready) {
                        ui.action("versions.uninstall", id)
                    }
                }
            }
        }
    }
}

@Composable
internal fun LibraryCatalog(ui: LauncherUi, onClose: (() -> Unit)? = null, back: () -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(onClose != null) }
    var requested by rememberSaveable { mutableStateOf(onClose != null) }
    val prefs = LocalContext.current.getSharedPreferences("launcher-catalog", Context.MODE_PRIVATE)
    var source by rememberSaveable { mutableStateOf(prefs.getString("source", "auto") ?: "auto") }
    var resolved by remember(source) { mutableStateOf(source) }
    var channel by rememberSaveable { mutableStateOf("all") }
    var query by rememberSaveable { mutableStateOf("") }
    var sort by rememberSaveable { mutableStateOf("latest") }
    var page by remember(source) { mutableIntStateOf(1) }
    var revision by remember { mutableIntStateOf(0) }
    var entries by remember(source) { mutableStateOf(emptyList<JSONObject>()) }
    var hasMore by remember(source) { mutableStateOf(false) }
    var pinned by remember(source) { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf("") }
    val dark = MaterialTheme.colorScheme.surface.luminance() < .4f
    val stableInk = if (dark) Color(0xFF81C784) else Color(0xFF256B30)
    val previewInk = if (dark) Color(0xFFFFB74D) else Color(0xFF985500)
    val downloads = LocalStoreDownloads.current
    LaunchedEffect(requested, source, page, revision) {
        if (!requested) return@LaunchedEffect
        loading = true
        error = ""
        try {
            val result = ui.request("releases", params("source" to if (page == 1) source else resolved, "page" to page)) as JSONObject
            resolved = result.optString("source", source)
            pinned = result.optBoolean("pinnedOnly")
            val batch = result.optJSONArray("releases").objects()
            entries = (if (page == 1) batch else entries + batch).distinctBy { it.optString("id") }
            hasMore = result.optBoolean("hasMore")
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.localizedMessage.orEmpty() }
        finally { loading = false }
    }
    val filtered = entries.filter { entry ->
        val matches = channel == "all" || (channel == "preview") == entry.optBoolean("preview")
        matches && (entry.optString("tag") + " " + entry.optString("name")).contains(query.trim(), true)
    }
    val visible = when (sort) {
        "oldest" -> filtered.reversed()
        "name" -> filtered.sortedWith(compareByDescending<JSONObject> { it.optString("tag").trimStart('v').split('.').joinToString(".") { part -> part.padStart(8, '0') } })
        else -> filtered
    }
    Column(Modifier.fillMaxSize()) {
        LauncherPanel(Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(ui.t("tModLoader 发行版本"), style = MaterialTheme.typography.titleMedium)
                    if (requested) Text(ui.t(if (hasMore) "{matches} 个匹配 · 已加载 {loaded} 个版本，可继续加载" else "{matches} 个匹配 · 已加载 {loaded} 个版本")
                        .replace("{matches}", visible.size.toString()).replace("{loaded}", entries.size.toString()), style = MaterialTheme.typography.bodySmall)
                }
                if (expanded) {
                    Box(Modifier.weight(.55f), contentAlignment = Alignment.CenterEnd) {
                        CompactInputField(ui.t("搜索游戏版本"), query, true, Modifier.widthIn(max = 170.dp).fillMaxWidth()) { query = it }
                    }
                    IconButton(onClick = { page = 1; revision++ }, enabled = !loading, modifier = Modifier.size(36.dp)) {
                        StoreIcon("refresh", label = ui.t("刷新版本列表"))
                    }
                }
                LibraryButton(ui.t(if (expanded) "收起下载" else "展开下载")) {
                    if (expanded && onClose != null) onClose() else {
                        expanded = !expanded
                        requested = true
                    }
                }
            }
            if (expanded) BoxWithConstraints(Modifier.fillMaxWidth().padding(4.dp)) {
                // Preserve readable labels on phones; share spare width on larger screens.
                val minWidth = (630 * androidx.compose.ui.platform.LocalDensity.current.fontScale.coerceAtLeast(1f)).dp
                val toolbar = if (maxWidth < minWidth) Modifier.horizontalScroll(rememberScrollState()).width(minWidth) else Modifier.fillMaxWidth()
                Row(toolbar, horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
                listOf("all" to "全部", "stable" to "稳定版", "preview" to "预览版").forEach { (id, title) ->
                    LibrarySurfaceButton(ui.t(title), selected = channel == id, onClick = { channel = id },
                        modifier = Modifier.weight(.62f).height(34.dp), compact = true,
                        textColor = when (id) { "stable" -> stableInk; "preview" -> previewInk; else -> null })
                }
                StoreSelect(ui.t("排序方式"), sort, listOf("latest" to ui.t("发行较新优先"), "oldest" to ui.t("发行较早优先"), "name" to ui.t("版本号")), Modifier.weight(1.8f)) { sort = it }
                StoreSelect(ui.t("版本来源"), source, listOf("auto" to ui.t("按地区自动"), "gitee" to "Gitee", "github" to "GitHub"), Modifier.weight(1.8f)) {
                    source = it
                    prefs.edit().putString("source", it).apply()
                }
                LibrarySurfaceButton(ui.t("版本管理"), onClick = back, compact = true, modifier = Modifier.weight(1f).height(34.dp))
                var importing by rememberSaveable { mutableStateOf(false) }
                LibrarySurfaceButton(ui.t("导入 ZIP"), enabled = !ui.state.optBoolean("busy"), onClick = { importing = true }, compact = true,
                    modifier = Modifier.weight(1f).height(34.dp))
                if (importing) LibraryImportPicker(ui, "tml", { importing = false }) {}
                }
            }
        }
        CatalogFold(expanded) {
            LibraryList {
                item {
                    if (pinned) Text(ui.t("在线版本目录暂不可用，可下载以下兼容版本或导入 ZIP。"))
                    if (loading) CatalogLoading(ui.t("正在读取官方版本…"))
                    if (error.isNotBlank()) {
                        Text(ui.t(error), color = MaterialTheme.colorScheme.error)
                        LibraryButton(ui.t("重试"), !loading) { revision++ }
                    }
                }
                if (visible.isEmpty() && !loading && error.isBlank()) item { Text(ui.t("没有匹配的版本")) }
                items(visible, key = { it.getString("id") }) { release ->
                    val tag = release.optString("tag")
                    val id = release.getString("id")
                    val size = release.optLong("size")
                    val provider = if (id.startsWith("gitee-")) "Gitee" else "GitHub"
                    val preview = release.optBoolean("preview")
                    val subtitle = buildAnnotatedString {
                        append("$tag · ")
                        withStyle(SpanStyle(color = if (preview) previewInk else stableInk)) {
                            append(ui.t(if (preview) "预览版" else "稳定版"))
                        }
                        append(" · $provider")
                        if (size > 0) append(" · ${librarySize(size)}")
                        if (tag.trimStart('v') == ui.state.libraryString("tml").trimStart('v')) append(" · ${ui.t("当前版本")}")
                    }
                    LibraryCard(release.optString("name"), subtitle) {
                        LibraryConfirm(ui, "下载并安装", "tModLoader $tag", ui.t("{size}官方发行包。独立安装并设为当前版本；同版本重新安装只替换该版本文件。保留模组与存档。").replace("{size}", "")) {
                            downloads.enqueue("download", params("id" to id), "tModLoader $tag", provider)
                        }
                    }
                }
                if (hasMore && error.isEmpty()) item { LibraryButton(ui.t("加载更多"), !loading) { page++ } }
            }
        }
    }
}
