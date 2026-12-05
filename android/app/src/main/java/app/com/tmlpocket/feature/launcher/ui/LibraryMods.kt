package app.com.tmlpocket.feature.launcher.ui

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private val terrariaColor = Regex("""\[c/[0-9a-fA-F]{6}:([^\]]*)]""")
private fun JSONObject.modTitle() = terrariaColor.replace(optString("title")) { it.groupValues[1] }

@Composable
internal fun LibraryThumbnail(data: String) {
    if (!data.startsWith("data:image/")) return
    val image by produceState<ImageBitmap?>(null, data) {
        value = withContext(Dispatchers.Default) {
            runCatching {
                val bytes = Base64.decode(data.substringAfter(','), Base64.DEFAULT)
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
                var sample = 1
                while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 256) sample *= 2
                val options = BitmapFactory.Options().apply { inSampleSize = sample }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.asImageBitmap()
            }.getOrNull()
        }
    }
    val liquid = LocalLauncherSkin.current == "liquid"
    image?.let {
        Image(
            it,
            null,
            Modifier.size(52.dp).then(if (liquid) Modifier.clip(GlassSquircleShape(14.dp)) else Modifier),
        )
    }
}

@Composable
internal fun LibraryMods(ui: LauncherUi) {
    val entries = ui.state.optJSONArray("mods")
    val mods = remember(entries) { entries.objects() }
    val ready = !ui.state.optBoolean("busy")
    val manageable = remember(mods) { mods.filter { !it.optBoolean("builtin") && it.libraryString("error").isEmpty() } }
    val loader = ui.state.libraryString("tml")
    val candidates = remember(manageable, loader) {
        manageable.filter { it.libraryString("version").isNotBlank() }.map {
            params("id" to it.getString("id"), "version" to it.optString("version"),
                "loader" to loader.ifEmpty { it.libraryString("loaderVersion") }, "changed" to it.optLong("changed"), "size" to it.optLong("size"))
        }
    }
    val candidateKey = remember(candidates) { JSONArray(candidates).toString() }
    val matches = remember(candidateKey) { mutableStateMapOf<String, JSONObject?>() }
    val icons = remember(candidateKey) { mutableStateMapOf<String, String>() }
    var checking by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf("all") }
    var sort by rememberSaveable { mutableStateOf("name") }
    var required by remember { mutableStateOf<JSONObject?>(null) }
    var pendingBulkEnabled by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(candidateKey, refresh) {
        if (candidates.isEmpty()) return@LaunchedEffect
        checking = true
        try {
            candidates.chunked(8).forEach { batch ->
                val found = ui.request("workshop.checkMods", params("mods" to JSONArray(batch))) as JSONObject
                batch.forEach { val id = it.getString("id"); matches[id] = found.optJSONObject(id) }
            }
            val count = matches.values.count { it?.optBoolean("update") == true }
            if (refresh > 0 || count > 0) ui.notify(ui.t("检查完成：{updates} 个可更新，{unknown} 个无法确认。")
                .replace("{updates}", count.toString()).replace("{unknown}", matches.values.count { it == null }.toString()))
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { if (refresh > 0) ui.notify(ui.t(e.localizedMessage.orEmpty())) }
        finally { checking = false }
    }
    LaunchedEffect(candidateKey) {
        for (batch in mods.filter { it.libraryString("error").isEmpty() }.chunked(24)) {
            try {
                val found = ui.request("mods.icons", params("ids" to JSONArray(batch.map { it.getString("id") }))) as JSONObject
                found.keys().forEach { icons[it] = found.getString(it) }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { /* Icons are optional. */ }
        }
    }
    fun enable(ids: List<String>, enabled: Boolean) {
        scope.launch { ui.libraryCall {
            val result = ui.request("mods.enable", params("ids" to JSONArray(ids), "enabled" to enabled))
            required = (result as? JSONObject)?.optJSONObject("missingDependencies")
        } }
    }
    val sorted by produceState<List<JSONObject>>(emptyList(), mods, Triple(query, filter, sort)) {
        value = withContext(Dispatchers.Default) {
            mods.filter { mod ->
                val text = listOf(mod.modTitle(), mod.optString("author"), mod.optString("id")).joinToString(" ")
                (filter == "all" || mod.optBoolean("enabled") == (filter == "on")) && text.contains(query.trim(), true)
            }.sortedWith(compareByDescending<JSONObject> {
                when (sort) {
                    "size" -> it.optLong("size")
                    "enabled" -> if (it.optBoolean("enabled")) 1L else 0L
                    "updated" -> it.optLong("changed")
                    else -> 0L
                }
            }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.modTitle() })
        }
    }
    val topInset = LocalLiquidTopInset.current
    LazyVerticalGrid(GridCells.Adaptive(320.dp), modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = topInset + 4.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(7.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                LibraryModToolbar(ui, query, { query = it }, filter, { filter = it }, sort, { sort = it },
                    checking, candidates.isNotEmpty(), { refresh++ }, ready && manageable.isNotEmpty(), { pendingBulkEnabled = it })
                if (sorted.isEmpty() && (mods.isEmpty() || filter != "all" || query.isNotBlank())) LibraryEmptyMods(ui, mods.isNotEmpty()) { query = ""; filter = "all" }
            }
        }
        itemsIndexed(sorted, key = { index, mod -> mod.getString("id") + ":" + index }) { _, mod ->
            val id = mod.getString("id")
            val title = mod.modTitle()
            val error = mod.libraryString("error")
            val builtin = mod.optBoolean("builtin")
            val match = matches[id]
            val detail = listOf(mod.libraryString("version"), mod.libraryString("author").ifEmpty { id },
                librarySize(mod.optLong("size")), if (builtin) ui.t("内置触控") else "").filter(String::isNotBlank).joinToString(" · ")
            LibraryCard(title, detail, icon = {
                if (icons[id].isNullOrBlank()) Icon(androidx.compose.ui.res.painterResource(app.com.tmlpocket.R.drawable.launcher_mod),
                    null, Modifier.size(30.dp), tint = MaterialTheme.colorScheme.primary)
                else LibraryThumbnail(icons[id].orEmpty())
            }) {
                if (error.isNotBlank()) Text(ui.t(error), color = MaterialTheme.colorScheme.error)
                if (match?.optBoolean("update") == true) {
                    StoreWorkshopDownload(ui, params("id" to match.getString("id"), "expectedMod" to id,
                        "expectedVersion" to match.getString("version"), "appId" to 1281930), title)
                } else if (matches.containsKey(id)) Text(ui.t(if (match == null) "未找到可确认的工坊版本" else "已是最新兼容版本"))
                LibraryActions {
                    if (error.isEmpty()) LibraryDetails(ui, title) {
                        if (mod.libraryString("description").isNotBlank()) Text(mod.libraryString("description"))
                        Text(ui.t("模组依赖状态"), style = MaterialTheme.typography.titleSmall)
                        val deps = mod.optJSONArray("dependencies").objects()
                        if (deps.isEmpty()) Text(mod.optJSONArray("deps").libraryStrings().joinToString(", ").ifBlank { ui.t("没有声明依赖。") })
                        deps.forEach { LibraryDependency(ui, it) }
                    }
                    if (!builtin) {
                        val enabled = mod.optBoolean("enabled")
                        LibraryToggle(ui.t(if (enabled) "已启用" else "已停用"), enabled, ready && error.isEmpty()) { enable(listOf(id), it) }
                        LibraryConfirm(ui, "删除模组", title, ui.t("模组文件将从当前目录删除，依赖它的模组会一并停用；存档保留。"), ready) {
                            ui.action("mods.delete", params("id" to id))
                        }
                    }
                }
            }
        }
    }
    pendingBulkEnabled?.let { enabled ->
        LauncherAlertDialog(onDismissRequest = { pendingBulkEnabled = null },
            title = { Text(ui.t(if (enabled) "全部启用？" else "全部停用？")) },
            text = { Text(ui.t("作用于全部可管理模组。停用时会联动停用依赖项，下次启动生效。")) },
            confirmButton = {
                Button(enabled = ready && manageable.isNotEmpty(), onClick = {
                    pendingBulkEnabled = null
                    enable(manageable.map { it.getString("id") }, enabled)
                }) { Text(ui.t(if (enabled) "全部启用" else "全部停用")) }
            },
            dismissButton = { TextButton(onClick = { pendingBulkEnabled = null }) { Text(ui.t("取消")) } })
    }
    required?.let { missing ->
        LauncherAlertDialog(onDismissRequest = { required = null }, title = { Text(ui.t("缺少必需模组")) },
            text = { Column {
                Text(ui.t("下载以下依赖后，再次启用模组。"))
                missing.keys().forEach { name -> LibraryDependency(ui, params("name" to name, "title" to name,
                    "requiredVersion" to missing.optString(name), "status" to "missing")) }
            } }, confirmButton = { TextButton(onClick = { required = null }) { Text(ui.t("关闭")) } })
    }
}

@Composable
private fun LibraryDependency(ui: LauncherUi, dependency: JSONObject) {
    val name = dependency.getString("name")
    val title = dependency.optString("title", name)
    val required = dependency.libraryString("requiredVersion")
    val status = dependency.optString("status")
    val installed = dependency.libraryString("installedVersion")
    val statusLabel = when (status) {
        "missing" -> "缺失"
        "outdated" -> "版本不足"
        "enabled" -> "已启用"
        else -> "未启用"
    }
    Text(listOf(title, ui.t(if (dependency.optBoolean("optional")) "可选" else "必需"), ui.t(statusLabel),
        if (required.isEmpty()) "" else ui.t("至少 {version}").replace("{version}", required),
        if (installed.isEmpty()) "" else ui.t("已安装 {version}").replace("{version}", installed)).filter(String::isNotBlank).joinToString(" · "))
    if (status == "missing" || status == "outdated") {
        val target = params("appId" to 1281930, "expectedMod" to name)
        if (required.isNotEmpty()) target.put("minimumVersion", required)
        StoreWorkshopDownload(ui, target, title)
    }
}
