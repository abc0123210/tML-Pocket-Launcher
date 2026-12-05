package app.com.tmlpocket.feature.launcher.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

@Composable
internal fun LibraryLocalResourceTabs(ui: LauncherUi, textures: Boolean) {
    val bounds = remember { mutableStateMapOf<String, Rect>() }
    val compact = LocalConfiguration.current.screenWidthDp <= 480
    val liquid = LocalLauncherSkin.current == "liquid"
    val active = if (textures) "textures" else "mods"
    val density = LocalDensity.current
    val horizontalPad = if (compact) 9.dp else 12.dp
    val indicatorPadPx = with(density) { (if (compact) 6.dp else 10.dp).toPx() }
    val minIndicatorPx = with(density) { 20.dp.toPx() }
    val containerModifier =
        if (liquid) Modifier.launcherGlass(GlassRole.Control, 22.dp, capsule = true).padding(3.dp)
        else Modifier
    Box(containerModifier) {
        MovingHighlight(
            if (liquid) bounds[active]
            else bounds[active]?.let {
                val inset = indicatorPadPx.coerceAtMost(((it.width - minIndicatorPx) / 2f).coerceAtLeast(0f))
                Rect(it.left + inset, it.top, it.right - inset, it.bottom)
            },
            tab = true,
            segmented = liquid,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            listOf("mods" to "模组", "textures" to "资源").forEach { (id, label) ->
                val tabInput = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
                Box(
                    Modifier
                        .height(if (liquid) 36.dp else 38.dp)
                        .widthIn(min = if (compact) 48.dp else 56.dp)
                        .measureHighlight(id, bounds)
                        .clickable(interactionSource = tabInput, indication = null) { ui.navigate(id) }
                        .padding(horizontal = horizontalPad),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        ui.t(label),
                        fontSize = if (compact) 13.sp else 14.sp,
                        maxLines = 1,
                        softWrap = false,
                        color = if (active == id) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}

@Composable
internal fun BrowserEmptyState(ui: LauncherUi, icon: String, title: String, description: String) {
    val height = if (LocalConfiguration.current.screenHeightDp < 480) 184.dp else 220.dp
    Column(Modifier.fillMaxWidth().heightIn(min = height).padding(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Box(Modifier.size(60.dp), contentAlignment = Alignment.Center) { StoreIcon(icon, Modifier.size(26.dp)) }
        }
        Spacer(Modifier.height(16.dp))
        Text(ui.t(title), style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(6.dp))
        Text(ui.t(description), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
internal fun LibraryPacks(ui: LauncherUi) {
    val packs = ui.state.optJSONArray("packs").objects()
    var name by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    var sort by rememberSaveable { mutableStateOf("name") }
    var export by remember { mutableStateOf<JSONObject?>(null) }
    var share by remember { mutableStateOf<SharedPack?>(null) }
    var importCode by rememberSaveable { mutableStateOf(false) }
    val modsOnDevice = ui.state.optJSONArray("mods").objects().filter { it.optString("error").isNullOrBlank() || it.isNull("error") }
    val enabledMods = modsOnDevice.filter { it.optBoolean("enabled") && !it.optBoolean("builtin") }.map { it.getString("id") }
    val ready = !ui.state.optBoolean("busy")
    val visible = packs.filter { it.optString("name").contains(query.trim(), true) }
        .sortedWith(compareByDescending<JSONObject> { if (sort == "size") it.optJSONArray("mods")?.length() ?: 0 else 0 }
            .thenBy(String.CASE_INSENSITIVE_ORDER) { it.optString("name") })
    val reset = { query = ""; sort = "name" }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth > 659.dp
        val sidebarWidth = (maxWidth * .25f).coerceIn(200.dp, 296.dp)
        var filters by rememberSaveable(wide) { mutableStateOf(wide) }
        val filterBody: @Composable () -> Unit = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (!wide) LibrarySurfaceButton(ui.t("搜索与筛选"), onClick = { filters = !filters },
                    modifier = Modifier.fillMaxWidth().height(48.dp), dropdown = true)
                if (filters) {
                    LibraryField(ui.t("搜索模组包"), query) { query = it }
                    LauncherPanel(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(ui.t("模组包排序"), style = MaterialTheme.typography.bodySmall)
                            StoreSelect(ui.t("模组包排序"), sort, listOf("name" to ui.t("名称"), "size" to ui.t("模组数量")), Modifier.fillMaxWidth()) { sort = it }
                        }
                    }
                    LibraryField(ui.t("模组包名称"), name) { name = it }
                    LibrarySurfaceButton(ui.t("保存模组包"), enabled = ready && name.isNotBlank(),
                        onClick = { ui.action("packs.save", params("name" to name.trim())) }, modifier = Modifier.fillMaxWidth().height(40.dp))
                    LibrarySurfaceButton(ui.t("分享当前模组"), enabled = ready && enabledMods.isNotEmpty(),
                        onClick = { share = SharedPack(name.trim().ifEmpty { "Multiplayer Pack" }, enabledMods) }, modifier = Modifier.fillMaxWidth().height(40.dp))
                    LibrarySurfaceButton(ui.t("输入分享码"), enabled = ready, onClick = { importCode = true }, modifier = Modifier.fillMaxWidth().height(40.dp))
                    LibraryImportButton(ui, "pack", "导入 JSON")
                    Text(ui.t("模组包来源"), style = MaterialTheme.typography.titleSmall)
                    Text(ui.t("本地 JSON 清单"))
                    Text(ui.t("模组包保存模组名称与启用清单；应用前会检查已安装的模组和依赖。"), style = MaterialTheme.typography.bodySmall)
                    LibraryButton(ui.t("重置筛选"), onClick = reset)
                }
            }
        }
        val topInset = LocalLiquidTopInset.current
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            LazyVerticalGrid(
                GridCells.Fixed(1),
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(top = topInset + 4.dp, bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(if (wide) 8.dp else 14.dp),
            ) {
                item {
                    Column {
                        Text(ui.t("模组包"), style = MaterialTheme.typography.titleMedium)
                        Text(ui.t("{visible} 个匹配 · 共 {total} 个本地预设").replace("{visible}", visible.size.toString()).replace("{total}", packs.size.toString()), style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (!wide) item { filterBody() }
                if (visible.isEmpty()) item {
                    LauncherPanel(Modifier.fillMaxWidth()) {
                        BrowserEmptyState(ui, "folder", if (packs.isEmpty()) "还没有模组包" else "没有匹配的模组包",
                            if (packs.isEmpty()) "把当前启用的模组清单保存为预设，可导出分享。" else "试试其他关键词，或重置筛选。")
                        if (packs.isNotEmpty()) LibraryButton(ui.t("重置筛选"), onClick = reset)
                    }
                }
                items(visible, key = { it.getString("name") }) { pack ->
                    val title = pack.getString("name")
                    val mods = pack.optJSONArray("mods").libraryStrings()
                    LibraryCard(title, ui.t("{count} 个模组 · 启用清单预设").replace("{count}", mods.size.toString())) {
                        LibraryActions {
                            LibraryConfirm(ui, "应用", title, ui.t("将替换当前启用清单并检查依赖；缺失模组时保留原清单。"), ready) {
                                ui.action("packs.apply", params("name" to title))
                            }
                            LibraryButton(ui.t("分享码"), ready && mods.isNotEmpty()) { share = SharedPack(title, mods) }
                            LibraryButton(ui.t("导出"), ready) { export = pack }
                            LibraryConfirm(ui, "删除清单", title, ui.t("仅删除此预设清单，已安装模组和存档保留。"), ready) {
                                ui.action("packs.delete", params("name" to title))
                            }
                        }
                        if (mods.isNotEmpty()) LibraryDetails(ui, title) { Text(mods.joinToString("\n")) }
                    }
                }
            }
            if (wide) Column(Modifier.width(sidebarWidth).verticalScroll(rememberScrollState()).padding(start = 4.dp, end = 4.dp, top = topInset + 4.dp, bottom = 8.dp)) { filterBody() }
        }
    }
    share?.let { SharePackDialog(ui, it) { share = null } }
    if (importCode) ImportShareCodeDialog(ui, modsOnDevice.map { it.getString("id").lowercase() }.toSet()) { importCode = false }
    export?.let { pack ->
        val filename = pack.getString("name").map { if (it in "\\/:*?\"<>|") '_' else it }.joinToString("").take(80) + ".json"
        LibraryFilePicker(ui, "export", { export = null }, filename) { _, destination ->
            ui.request("files.export", destination.put("text", pack.getJSONArray("mods").toString(2)))
            ui.notify(ui.t("模组包已保存。"))
        }
    }
}

@Composable
internal fun LibraryPatches(ui: LauncherUi) {
    val patches = ui.state.optJSONArray("patches").objects()
    val ready = !ui.state.optBoolean("busy")
    val required = ui.requiredPatches
    val visible = patches.filter { it.optBoolean("required") == required }
    val requiredCount = patches.count { it.optBoolean("required") }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically) {
            LauncherTabs(listOf("required" to (ui.t("必要适配")+"  "+requiredCount),
                "optional" to (ui.t("可选补丁")+"  "+(patches.size-requiredCount))),
                if(required) "required" else "optional", { ui.requiredPatches=it=="required" })
            if(ui.page!="settings") LibraryImportButton(ui,"patch","导入补丁") { ui.requiredPatches=false }
        }
        LauncherPanel(Modifier.fillMaxWidth()) {
            if(visible.isEmpty()) Column(Modifier.padding(16.dp)) {
                Text(ui.t("正在读取补丁"),style=MaterialTheme.typography.titleMedium)
                Text(ui.t("内置适配随启动器更新。"),fontSize=12.sp)
            }
            visible.forEach { patch ->
                val id=patch.getString("id")
                val builtin=patch.optBoolean("builtin")
                val name=patch.getString("name").let { if(builtin) ui.t(it) else it }
                val target=patch.libraryString("targetVersion")
                Row(Modifier.fillMaxWidth().padding(14.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                    Icon(androidx.compose.ui.res.painterResource(app.com.tmlpocket.R.drawable.launcher_patch),null,Modifier.size(25.dp))
                    Column(Modifier.weight(1f)) {
                        Text(name+"  "+patch.libraryString("version"),fontSize=13.sp,fontWeight=androidx.compose.ui.text.font.FontWeight.Bold)
                        Text(patch.libraryString("description").let { if(builtin) ui.t(it) else it },fontSize=11.sp)
                        if(target.isNotEmpty()) Text(ui.t("适配 tML {version}").replace("{version}",target),fontSize=11.sp)
                    }
                    if(required) Text(ui.t("必需"),fontSize=11.sp) else LauncherSwitch(patch.optBoolean("enabled"),enabled=ready,onCheckedChange={
                        ui.action("patches.toggle",params("id" to id,"enabled" to it))
                    })
                    if(!builtin) LibraryConfirm(ui,"移除",name,ui.t("删除此补丁的启动参数清单；游戏文件与存档保留。"),ready) { ui.action("patches.delete",params("id" to id)) }
                }
            }
        }
        Text(ui.t(if(required) "触摸、显示与平台兼容 · 随启动器维护" else "更改在下次启动生效"),fontSize=11.sp)
    }
}

private val textureWorkshopId = Regex("""\[(\d{1,20})](?:\.zip)?$""", RegexOption.IGNORE_CASE)

@Composable
internal fun LibraryTextures(ui: LauncherUi) {
    val instance = ui.state.libraryString("activeInstance")
    var revision by remember { mutableIntStateOf(0) }
    var entries by remember { mutableStateOf(emptyList<JSONObject>()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    val details = remember { mutableStateMapOf<String, JSONObject>() }
    val scope = rememberCoroutineScope()
    val ready = !loading && !ui.state.optBoolean("busy")
    LaunchedEffect(instance, revision) {
        if (instance.isBlank()) return@LaunchedEffect
        error = ""
        loading = true
        try { entries = (ui.request("textures.list", params("instance" to instance)) as JSONArray).objects() }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.localizedMessage.orEmpty() }
        finally { loading = false }
    }
    val visible = entries.filter { entry ->
        listOf("title", "author", "file").any { entry.optString(it).contains(query.trim(), true) }
    }
    fun manage(item: JSONObject, action: String) {
        scope.launch { ui.libraryCall {
            ui.request("textures.manage", params("instance" to instance, "file" to item.getString("file"),
                "archived" to item.optBoolean("archived"), "action" to action))
            revision++
        } }
    }
    val topInset = LocalLiquidTopInset.current
    LazyVerticalGrid(GridCells.Adaptive(320.dp), modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = topInset + 4.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(7.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                LibraryManagementToolbar(ui, true, query, { query = it }, ui.t("搜索本地资源")) { _ ->
                    LibraryImportButton(ui, "texture", "导入材质") { revision++ }
                    LibrarySurfaceButton(ui.t("刷新"), enabled = !loading, onClick = { revision++ },
                        modifier = Modifier.height(44.dp))
                }
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (error.isNotEmpty()) Text(ui.t(error), color = MaterialTheme.colorScheme.error)
                if (!loading && error.isEmpty() && visible.isEmpty()) Text(ui.t(if (entries.isEmpty()) "还没有资源" else "没有匹配的资源"))
            }
        }
        items(visible, key = { it.optBoolean("archived").toString() + "/" + it.getString("file") }) { entry ->
            val title = entry.getString("title")
            val file = entry.getString("file")
            val workshopId = textureWorkshopId.find(file)?.groupValues?.get(1)
            LaunchedEffect(workshopId) {
                if (workshopId != null && workshopId !in details) {
                    try { details[workshopId] = ui.request("workshop.details", params("appId" to 105600, "id" to workshopId)) as JSONObject }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { /* Local metadata remains available offline. */ }
                }
            }
            val info = workshopId?.let { details[it] }
            val archived = entry.optBoolean("archived")
            val author = entry.libraryString("author").ifEmpty { info?.libraryString("creator").orEmpty() }
            val summary = listOf(author, entry.libraryString("version"), librarySize(entry.optLong("size", -1))).filter(String::isNotBlank).joinToString(" · ")
            LibraryCard(title, summary, icon = {
                val icon = entry.libraryString("icon")
                if (icon.isNotBlank()) LibraryThumbnail(icon)
                else info?.libraryString("previewUrl")?.takeIf(String::isNotBlank)?.let { StoreImage(it, null, Modifier.size(40.dp)) }
            }) {
                if (!entry.optBoolean("valid")) Text(ui.t("无法读取材质包清单"))
                LibraryActions {
                    LibraryDetails(ui, title) {
                        Text(entry.libraryString("description").ifEmpty { ui.t("暂无描述") })
                        Text(file)
                        info?.libraryString("creator")?.takeIf(String::isNotBlank)?.let { Text(ui.t("上传者") + " · " + it) }
                    }
                    LibraryToggle(ui.t("在游戏目录中"), !archived, ready) { inGame -> manage(entry, if (inGame) "restore" else "archive") }
                    LibraryConfirm(ui, "删除", title, ui.t("此材质包的本地文件将被永久删除。"), ready) { manage(entry, "delete") }
                }
            }
        }
    }
}
