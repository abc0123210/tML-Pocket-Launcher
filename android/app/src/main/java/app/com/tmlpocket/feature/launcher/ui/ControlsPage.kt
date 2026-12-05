package app.com.tmlpocket.feature.launcher.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.border
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.sp
import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import app.com.tmlpocket.R
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

@Composable
internal fun ControlsPage(ui: LauncherUi) =
    key(ui.state.optString("activeInstance")) { ControlPackLibrary(ui) }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ControlPackLibrary(ui: LauncherUi) {
    var revision by remember { mutableIntStateOf(0) }
    var listing by remember { mutableStateOf<JSONObject?>(null) }
    var selectedId by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var operation by rememberSaveable { mutableStateOf("") }
    var running by remember { mutableStateOf(false) }
    val busy = running || ui.state.optBoolean("busy")
    val packs = listing?.optJSONArray("packs").objects()
    val active = listing?.optString("activeId").orEmpty()
    val selected = packs.find { it.optString("id") == selectedId }
    val context = LocalContext.current
    val prefs =
        remember(context) { context.getSharedPreferences("controls-preview", Context.MODE_PRIVATE) }
    var background by remember { mutableStateOf(prefs.getBoolean("background", false)) }
    fun toggleBackground(value: Boolean) {
        background = value
        prefs.edit().putBoolean("background", value).apply()
    }
    fun receive(result: JSONObject) {
        val ids = result.optJSONArray("packs").objects().map { it.optString("id") }
        selectedId =
            listOf(result.optString("selectedId"), selectedId, result.optString("activeId"))
                .firstOrNull { it in ids } ?: ids.firstOrNull().orEmpty()
        listing = result
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) revision++
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(revision) {
        try {
            error = ""
            receive(ui.request("controls.packs.list") as JSONObject)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.localizedMessage.orEmpty()
        }
    }
    fun packAction(action: String, args: JSONObject) {
        if (busy) return
        running = true
        ui.run {
            try {
                val result = ui.request("controls.packs." + action, args) as JSONObject
                if (result.has("packs")) receive(result)
                when (action) {
                    "apply" -> ui.notify("布局已应用，下次启动游戏时生效。")
                    "export" -> ui.notify("布局包已导出")
                    "copy" -> ui.notify("布局包文件已复制")
                }
                operation = ""
                revision++
            } finally {
                running = false
            }
        }
    }
    fun name(pack: JSONObject) =
        if (pack.optBoolean("bundled")) ui.t(pack.optString("name")) else pack.optString("name")
    val textureSource = ui.preferences.optString("controlTextureSource", "drawn")
    val canPe =
        ui.state.optJSONArray("installedTerraria").objects().any { it.optBoolean("hasPeTextures") }
    val textures by
        produceState<JSONObject?>(null, textureSource, ui.state.optString("packageRevision")) {
            try {
                value = ui.request("controls.art") as JSONObject
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                value = JSONObject()
            }
        }
    var preview by remember { mutableStateOf<JSONObject?>(null) }
    LaunchedEffect(selectedId, revision) {
        preview = null
        if (selectedId.isNotBlank()) {
            try {
                preview =
                    ui.request("controls.packs.preview", params("id" to selectedId)) as JSONObject
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.localizedMessage.orEmpty()
            }
        }
    }
    val configuration = LocalConfiguration.current
    val wide = configuration.screenWidthDp > 820
    val split = configuration.screenWidthDp > 620
    val inset = (configuration.screenWidthDp * .014f).dp.coerceIn(7.dp, 16.dp)
    val gap = (configuration.screenWidthDp * .015f).dp.coerceIn(8.dp, 20.dp)
    val colors = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.small
    val panelStyle = Modifier.clip(shape).background(colors.surface).border(1.dp, colors.outline, shape).padding(1.dp)
    var confirm by rememberSaveable(selectedId) { mutableStateOf("") }
    fun select(id: String) {
        selectedId = id
        confirm = ""
        operation = ""
    }
    BackHandler(operation.isNotEmpty() || confirm.isNotEmpty()) {
        if (!running) { operation = ""; confirm = "" }
    }
    val index = packs.indexOfFirst { it.optString("id") == selectedId }.coerceAtLeast(0)
    val selector: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier.background(colors.surfaceVariant.copy(alpha = .50f)).padding(inset),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val tools = @Composable {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    PackButton(ui.t("新建"), R.drawable.launcher_plus, !busy) { confirm = ""; operation = "save" }
                    PackButton(ui.t("导入"), R.drawable.launcher_folder, !busy) { confirm = ""; operation = "import" }
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(R.drawable.launcher_layout), null, Modifier.size(19.dp))
                Spacer(Modifier.width(7.dp))
                PackHeading(ui.t("控制布局包"), Modifier.weight(1f))
                if (!wide) tools()
            }
            if (wide) {
                BoxWithConstraints(Modifier.weight(1f)) {
                    val rows = ((maxHeight.value + 4) / 42).toInt().coerceAtLeast(1)
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        packs.drop(index / rows * rows).take(rows).forEach { pack ->
                            val id = pack.getString("id")
                            Row(Modifier.fillMaxWidth().height(38.dp)
                                .background(if (id == selectedId) colors.primaryContainer else Color.Transparent, shape)
                                .clickable(enabled = !busy) { select(id) }.padding(horizontal = 8.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Text(name(pack), Modifier.weight(1f), fontSize = 13.sp, maxLines = 1)
                                if (id == active) Text("✓", color = colors.primary)
                            }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    PackButton("‹", enabled = !busy && index > 0, accessibility = ui.t("上一个布局包")) { select(packs[index-1].getString("id")) }
                    Text("${if (packs.isEmpty()) 0 else index+1}/${packs.size}", fontSize = 12.sp)
                    PackButton("›", enabled = !busy && index < packs.lastIndex, accessibility = ui.t("下一个布局包")) { select(packs[index+1].getString("id")) }
                }
                HorizontalDivider()
                tools()
            } else {
                PackSelect(ui.t("选择布局包"), selected?.let(::name).orEmpty(), !busy && packs.isNotEmpty(), Modifier.widthIn(max = 220.dp).fillMaxWidth()) { close ->
                    packs.forEach { pack -> DropdownMenuItem(text = { Text(name(pack)) }, onClick = { select(pack.getString("id")); close() }) }
                }
            }
        }
    }
    val detail: @Composable (Modifier) -> Unit = { modifier ->
        Box(modifier.padding(inset)) {
            when {
                operation == "save" -> NewControlPack(ui, !busy, { operation = "" }) { packAction("save", it) }
                operation == "import" -> LauncherImportScreen({ if (!busy) operation = "" }) {
                    PackFilePane(ui, false, "", busy, { operation = "" }) { packAction("import", it) }
                }
                operation == "export" -> PackFilePane(ui, true, selected?.optString("name").orEmpty(), busy,
                    { operation = "" }) { args ->
                    packAction("export", args.put("id", selectedId))
                }
                error.isNotBlank() -> Column { Text(ui.t(error)); PackButton(ui.t("刷新")) { revision++ } }
                selected == null -> Column {
                    Text(ui.t(if (listing == null) "正在读取布局包…" else "尚无布局包。保存当前布局，或导入他人分享的 ZIP。"))
                }
                else -> {
                    val title = name(selected)
                    val author = selected.optString("author").ifBlank { ui.t("未署名") }
                    val version = selected.optString("layoutVersion").ifBlank { ui.t("未注明") }
                    val description = selected.optString("description").let { if (it.isBlank()) ui.t("暂无布局说明。") else if (selected.optBoolean("bundled")) ui.t(it) else it }
                    if (operation == "info") {
                        Column {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                PackHeading(ui.t("布局说明"), Modifier.weight(1f)); PackButton(ui.t("返回"), primary = true) { operation = "" }
                            }
                            val notes = listOf(title, ui.t("作者") + " · " + author, ui.t("版本") + " · " + version, description,
                                ui.t("此布局包中有 {count} 个控件暂不支持，导入时已跳过。").replace("{count}", selected.optInt("skippedControls").toString()).takeIf { selected.optInt("skippedControls") > 0 },
                                DateFormat.getDateInstance().format(Date(selected.optLong("createdAt"))) + " · " + maxOf(1, (selected.optLong("sizeBytes") + 1023) / 1024) + " KiB")
                            Text(notes.filterNotNull().joinToString("\n\n"), if (wide) Modifier.verticalScroll(rememberScrollState()) else Modifier, fontSize = 15.sp, lineHeight = 25.sp)
                        }
                    } else {
                        val metadata = @Composable { inner: Modifier ->
                            Column(inner.padding(end = 4.dp, top = 2.dp, bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(if (split) 8.dp else 10.dp)) {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    PackHeading(title, Modifier.weight(1f))
                                    if (selectedId == active) Text(ui.t("已应用"), Modifier.background(colors.primaryContainer, shape).padding(horizontal=7.dp, vertical=3.dp), fontSize=12.sp)
                                }
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Text(ui.t("作者") + " · " + author, fontSize=12.sp, color=colors.onSurfaceVariant)
                                    Text(ui.t("版本") + " · " + version, fontSize=12.sp, color=colors.onSurfaceVariant)
                                }
                                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text(ui.t("控件纹理"), fontSize=12.sp)
                                    PackSelect(ui.t("控件纹理"), ui.t(if (canPe && textureSource == "pe") "PE 纹理" else "默认纹理"), !busy, Modifier.widthIn(max=198.dp).fillMaxWidth()) { close ->
                                        listOf("drawn" to "默认纹理", "pe" to if (canPe) "PE 纹理" else "PE 纹理（需先转换）").forEach { (id,label) ->
                                            DropdownMenuItem(text={ Text(ui.t(label)) },enabled=id=="drawn" || canPe, onClick={ ui.save("controlTextureSource",id); close() })
                                        }
                                    }
                                }
                                Row(Modifier.fillMaxWidth().heightIn(min=32.dp), verticalAlignment=Alignment.CenterVertically) {
                                    Text(ui.t("显示游戏背景"), Modifier.weight(1f), fontSize=12.sp)
                                    LauncherSwitch(background, ::toggleBackground)
                                }
                                Row(Modifier.fillMaxWidth().heightIn(min=34.dp).clickable { operation="info" }.semantics { contentDescription=ui.t("布局说明") },
                                    verticalAlignment=Alignment.CenterVertically) {
                                    Text(description, Modifier.weight(1f), fontSize=12.sp, lineHeight=17.sp)
                                    Icon(painterResource(R.drawable.launcher_chevron), null, Modifier.size(16.dp))
                                }
                                Text(ui.t("在游戏的自定义布局中选中控件，点「更多属性」即可调整。"), fontSize=12.sp, color=colors.onSurfaceVariant)
                                if (confirm.isEmpty()) {
                                    Column {
                                        HorizontalDivider()
                                        Row(Modifier.padding(top=4.dp), horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                                            PackButton(ui.t("应用"), enabled=!busy, primary=true) { confirm="apply" }
                                        }
                                    }
                                } else FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                                    Text(ui.t(if(confirm=="delete") "删除这个布局包？" else "用此包替换当前布局？"),fontSize=13.sp)
                                    PackButton(ui.t("确认"), enabled=!busy,primary=true) { packAction(confirm,params("id" to selectedId)); confirm="" }
                                    PackButton(ui.t("取消")) { confirm="" }
                                }
                            }
                        }
                        val artwork = @Composable { inner: Modifier ->
                            Column(inner, horizontalAlignment=Alignment.End, verticalArrangement=Arrangement.spacedBy(if(split) 4.dp else 10.dp)) {
                                Box(if(wide) Modifier.fillMaxWidth().weight(1f) else Modifier.fillMaxWidth().aspectRatio(16f/9), contentAlignment=Alignment.Center) {
                                    preview?.let { ControlCanvas(ui,it,textures,background,Modifier.fillMaxWidth().aspectRatio(16f/9).clip(shape).border(1.dp,colors.outline,shape), thumbnail=true) }
                                }
                                if(confirm.isEmpty()) Row(horizontalArrangement=Arrangement.spacedBy(if(split) 0.dp else 4.dp)) {
                                    listOf(Triple("导出", "export", R.drawable.launcher_export),Triple("复制文件","copy",R.drawable.launcher_copy),
                                        Triple("删除","delete",R.drawable.launcher_trash)).forEach { (label,action,icon) ->
                                        IconButton(enabled=!busy,onClick={ when(action) {
                                            "copy" -> packAction(action,params("id" to selectedId,"name" to selected.optString("name")))
                                            "delete" -> confirm=action
                                            else -> operation=action
                                        } },modifier=Modifier.size(44.dp)) { Icon(painterResource(icon),ui.t(label),Modifier.size(18.dp)) }
                                    }
                                }
                            }
                        }
                        if(split) BoxWithConstraints(Modifier.fillMaxWidth()) {
                            val metaWidth = maxOf(192.dp,maxWidth*.28f)
                            Row(horizontalArrangement=Arrangement.spacedBy(gap)) {
                                metadata(Modifier.width(metaWidth).then(if(wide) Modifier.verticalScroll(rememberScrollState()) else Modifier))
                                artwork(Modifier.weight(1f).then(if(wide) Modifier.fillMaxHeight() else Modifier))
                            }
                        } else Column(verticalArrangement=Arrangement.spacedBy(10.dp)) { metadata(Modifier.fillMaxWidth()); artwork(Modifier.fillMaxWidth()) }
                    }
                }
            }
        }
    }
    Box(Modifier.fillMaxSize(),contentAlignment=Alignment.TopCenter) {
        if(wide) BoxWithConstraints(Modifier.widthIn(max=960.dp).fillMaxSize().then(panelStyle)) {
            val railWidth=(maxWidth*.24f).coerceIn(116.dp,242.dp)
            Row { selector(Modifier.width(railWidth).fillMaxHeight()); VerticalDivider(); detail(Modifier.weight(1f).fillMaxHeight()) }
        } else Column(Modifier.widthIn(max=960.dp).fillMaxWidth().verticalScroll(rememberScrollState()).then(panelStyle)) {
            selector(Modifier.fillMaxWidth()); HorizontalDivider(); detail(Modifier.fillMaxWidth())
        }
    }
}

@Composable
internal fun ControlToggle(label: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        LauncherSwitch(checked, change)
    }
}
