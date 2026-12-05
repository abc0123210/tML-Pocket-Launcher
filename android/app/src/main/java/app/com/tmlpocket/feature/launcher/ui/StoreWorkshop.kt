package app.com.tmlpocket.feature.launcher.ui

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.Normalizer
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

private const val MODS = 1281930
private const val TERRARIA = 105600
private const val PAGE_SIZE = 24
private val workshopId = Regex("[0-9]{1,20}")
private val sorts =
    listOf(
        "popular" to "最热门",
        "highestRated" to "最受好评（发布至今）",
        "newest" to "最近发行",
        "updated" to "最新更新",
        "subscriptions" to "不重复订阅者总计",
        "playtimeTrend" to "近期游戏时间",
        "averagePlaytimeTrend" to "近期平均游戏时间",
        "totalPlaytime" to "总计游戏时间",
        "averagePlaytime" to "总计平均游戏时间",
        "sessionsTrend" to "游戏会话数",
        "totalSessions" to "总计游戏会话数",
    )
private val days =
    listOf(
        "1" to "今天",
        "7" to "1 周",
        "30" to "30 天",
        "90" to "3 个月",
        "180" to "6 个月",
        "365" to "1 年",
        "0" to "发布至今",
    )
private val modCategories =
    listOf(
        "New Content",
        "Utilities",
        "Library",
        "Translation",
        "Quality of Life",
        "Gameplay Tweaks",
        "Audio Tweaks",
        "Visual Tweaks",
        "Custom World Gen",
    )
private val worldCategories =
    listOf(
            "Adventure",
            "Golf",
            "All Items",
            "Starter",
            "Journey",
            "Classic",
            "Expert",
            "Master",
            "Challenge",
            "Corruption",
            "Crimson",
            "Small",
            "Medium",
            "Large",
            "Other",
        )
        .map { "$it Worlds" }
private val packCategories =
    listOf(
        "From Terraria Mods",
        "Popular Culture",
        "Fun/Silly",
        "High Resolution",
        "Music",
        "Language/Translations",
        "Overhaul",
        "Tweaks",
        "Other Packs",
    )
private val versions = listOf("1.3", "1.4.3", "1.4.4", "1.4.4-Transitive")
private val languages =
    listOf(
        "English",
        "German",
        "Italian",
        "French",
        "Spanish",
        "Russian",
        "Chinese",
        "Portuguese",
        "Polish",
    )

private data class CatalogQuery(
    val app: Int,
    val search: String = "",
    val sort: String = "popular",
    val days: String = "90",
    val resourceType: String = "packs",
    val category: String = "",
    val version: String = "",
    val language: String = "",
) {
    fun args(page: Int) =
        params(
                "appId" to app,
                "search" to search,
                "sort" to sort,
                "days" to days.toInt(),
                "page" to page,
                "pageSize" to PAGE_SIZE,
            )
            .apply {
                if (category.isNotBlank()) put("category", category)
                else if (app == TERRARIA) put("category", "@terraria-$resourceType")
                if (version.isNotBlank()) put("version", version)
                if (language.isNotBlank()) put("language", language)
            }
}

private data class CachedCatalog(val account: String, val expires: Long, val result: JSONObject)

private var frontPage: CachedCatalog? = null

private fun normalize(text: String) =
    Normalizer.normalize(text, Normalizer.Form.NFKC)
        .lowercase(Locale.ROOT)
        .trim()
        .replace(Regex("\\s+"), " ")

private fun compact(text: String) = text.replace(Regex("[\\p{P}\\p{Z}\\s]+"), "")

private fun rankWorkshop(items: List<JSONObject>, query: String): List<JSONObject> {
    val term = normalize(query)
    if (term.isEmpty()) return items
    val key = compact(term)
    val terms = term.split(' ')
    val pairs = key.windowed(2).toSet()
    return items
        .map { item ->
            val title = normalize(item.optString("title"))
            val name = compact(title)
            var score = key.length.toDouble() / maxOf(name.length, 1)
            val group =
                when {
                    title == term -> 0
                    key.isNotEmpty() && name == key -> 1
                    key.isNotEmpty() && name.startsWith(key) -> 2
                    key.isNotEmpty() && name.contains(key) -> 3
                    terms.size > 1 && terms.all { title.contains(it) } -> 4
                    key.length >= 3 -> {
                        val candidatePairs = name.windowed(2).toSet()
                        score =
                            2.0 * pairs.count { it in candidatePairs } /
                                maxOf(pairs.size + candidatePairs.size, 1)
                        if (score >= 0.4) 5 else 6
                    }
                    else -> 6
                }
            Triple(item, group, if (group in 2..5) score else 0.0)
        }
        .sortedWith(
            compareBy<Triple<JSONObject, Int, Double>> { it.second }.thenByDescending { it.third }
        )
        .map { it.first }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StoreWorkshop(ui: LauncherUi, initialApp: Int, accountKey: String = "") {
    val app = initialApp
    var query by remember(app) { mutableStateOf(CatalogQuery(app)) }
    var input by rememberSaveable(app) { mutableStateOf("") }
    var filters by rememberSaveable { mutableStateOf(true) }
    var page by remember(query) { mutableIntStateOf(1) }
    var revision by remember(query) { mutableIntStateOf(0) }
    var results by remember(query) { mutableStateOf(emptyList<JSONObject>()) }
    var total by remember(query) { mutableIntStateOf(0) }
    var more by remember(query) { mutableStateOf(false) }
    var busy by remember(query) { mutableStateOf(true) }
    var failure by remember(query) { mutableStateOf("") }
    var detailId by rememberSaveable(app) { mutableStateOf("") }
    val grid = rememberLazyGridState()
    val isMod = app == MODS

    LaunchedEffect(query, page, revision) {
        busy = true
        failure = ""
        if (page == 1) {
            grid.scrollToItem(0)
            results = emptyList()
            more = false
        }
        try {
            val isFront = query == CatalogQuery(MODS) && page == 1
            val cached =
                if (isFront && revision == 0)
                    frontPage
                        ?.takeIf {
                            it.account == accountKey && it.expires > SystemClock.elapsedRealtime()
                        }
                        ?.result
                else null
            val result = cached ?: ui.request("workshop.query", query.args(page)) as JSONObject
            if (isFront && cached == null)
                frontPage =
                    CachedCatalog(accountKey, SystemClock.elapsedRealtime() + 300_000, result)
            val items = result.optJSONArray("items").objects()
            val seen = results.mapTo(mutableSetOf()) { it.optString("id") }
            val newItems = items.filter { seen.add(it.optString("id")) }
            results = results + rankWorkshop(newItems, query.search)
            total = result.optInt("total")
            more = items.isNotEmpty() && page * PAGE_SIZE < total
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failure = e.message ?: "工坊目录读取失败，请重试。"
        } finally {
            busy = false
        }
    }
    val search: () -> Unit = {
        val term = input.trim()
        if (workshopId.matches(term)) detailId = term
        else {
            detailId = ""
            if (query.search != term) query = query.copy(search = term)
            else if (page != 1) page = 1 else revision++
        }
    }
    val header: @Composable () -> Unit = {
        val liquid = LocalLauncherSkin.current == "liquid"
        BoxWithConstraints(
            Modifier.fillMaxWidth()
                .then(if (liquid) Modifier.launcherGlass(GlassRole.Panel, 24.dp) else Modifier.background(MaterialTheme.colorScheme.surface))
                .padding(horizontal = if (liquid) 12.dp else 8.dp, vertical = if (liquid) 10.dp else 7.dp)
        ) {
            val wide = maxWidth > 672.dp
            val searchWidth = (maxWidth * .43f).coerceAtMost(340.dp)
            val field: @Composable () -> Unit = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    val searchFieldMod =
                        if (liquid) Modifier.launcherGlass(GlassRole.Control, 20.dp, capsule = true)
                        else Modifier.border(
                            1.dp,
                            MaterialTheme.colorScheme.outlineVariant,
                            RoundedCornerShape(10.dp),
                        )
                    Row(
                        Modifier.weight(1f)
                            .height(38.dp)
                            .then(searchFieldMod)
                            .padding(start = if (liquid) 14.dp else 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val hint = ui.t("搜索名称或项目编号")
                        BasicTextField(
                            input,
                            { input = it },
                            Modifier.weight(1f).semantics { contentDescription = hint },
                            textStyle =
                                MaterialTheme.typography.bodyMedium.copy(
                                    color = MaterialTheme.colorScheme.onSurface
                                ),
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = { search() }),
                            decorationBox = { inner ->
                                Box {
                                    if (input.isEmpty())
                                        Text(
                                            hint,
                                            fontSize = 13.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    inner()
                                }
                            },
                        )
                        IconButton(onClick = search, modifier = Modifier.size(38.dp)) {
                            StoreIcon("search", label = ui.t("搜索工坊"))
                        }
                    }
                    IconButton(onClick = { filters = !filters }, modifier = Modifier.size(38.dp)) {
                        StoreIcon("sliders", label = ui.t(if (filters) "收起筛选" else "展开筛选"))
                    }
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text(
                            ui.t(if (isMod) "tModLoader 模组" else "Terraria 资源"),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            if (detailId.isNotBlank()) ui.t("找到 {count} 个项目").replace("{count}", "1")
                            else if (busy) ui.t("正在读取…")
                            else if (failure.isBlank()) ui.t("找到 {count} 个项目").replace("{count}", total.toString()) else "",
                            fontSize = 11.sp,
                        )
                    }
                    Text(
                        ui.t("工坊编号") + " " + app,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (wide) Box(Modifier.width(searchWidth)) { field() }
                }
                if (!wide) field()
                CatalogFold(filters) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        StoreSelect(
                            ui.t("排序顺序"),
                            query.sort,
                            sorts.map { it.first to ui.t(it.second) },
                            Modifier.weight(1f), browser = true,
                        ) {
                            detailId = ""; query = query.copy(sort = it)
                        }
                        StoreSelect(
                            ui.t("时间范围"),
                            query.days,
                            days.map { it.first to ui.t(it.second) },
                            Modifier.weight(1f), browser = true,
                        ) {
                            detailId = ""; query = query.copy(days = it)
                        }
                        if (!isMod)
                            StoreSelect(
                                ui.t("资源类型"),
                                query.resourceType,
                                listOf("packs" to ui.t("资源包"), "worlds" to ui.t("世界")),
                                Modifier.weight(1f), browser = true,
                            ) {
                                detailId = ""; query = query.copy(resourceType = it, category = "")
                            }
                        val categories =
                            when {
                                isMod -> modCategories
                                query.resourceType == "worlds" -> worldCategories
                                else -> packCategories
                            }
                        StoreSelect(
                            ui.t(
                                if (isMod) "模组分类"
                                else if (query.resourceType == "worlds") "世界分类" else "资源包分类"
                            ),
                            query.category,
                            listOf("" to ui.t("全部内容")) + categories.map { it to it },
                            Modifier.weight(1f), browser = true,
                        ) {
                            detailId = ""; query = query.copy(category = it)
                        }
                        if (isMod) {
                            StoreSelect(
                                ui.t("tModLoader 版本"),
                                query.version,
                                listOf("" to ui.t("全部版本")) + versions.map { it to it },
                                Modifier.weight(1f), browser = true,
                            ) {
                                detailId = ""; query = query.copy(version = it)
                            }
                            StoreSelect(
                                ui.t("模组语言"),
                                query.language,
                                listOf("" to ui.t("全部语言")) + languages.map { it to it },
                                Modifier.weight(1f), browser = true,
                            ) {
                                detailId = ""; query = query.copy(language = it)
                            }
                        }
                    }
                }
            }
        }
    }
    val topInset = LocalLiquidTopInset.current
    val liquidWorkshop = LocalLauncherSkin.current == "liquid"
    Column(Modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val pinned = (!liquidWorkshop || topInset == 0.dp) && (maxWidth > 672.dp || maxHeight > 416.dp)
            val cardHeight = with(androidx.compose.ui.platform.LocalDensity.current) {
                maxOf(60.dp, 18.sp.toDp() * 2 + 14.sp.toDp() * 2 + 4.dp) + if (liquidWorkshop) 18.dp else 14.dp
            }
            Column {
                if (pinned || detailId.isNotBlank()) {
                    if (detailId.isNotBlank() && topInset > 0.dp) Spacer(Modifier.height(topInset))
                    header()
                }
                if (detailId.isNotBlank()) {
                    BackHandler { detailId = "" }
                    WorkshopDetail(ui, app, detailId, results.find { it.optString("id") == detailId }) { detailId = "" }
                } else
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(278.dp),
                    state = grid,
                    contentPadding = PaddingValues(start = 6.dp, end = 6.dp, top = if (!pinned) topInset + 4.dp else 6.dp, bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(if (liquidWorkshop) 6.dp else 2.dp),
                    verticalArrangement = Arrangement.spacedBy(if (liquidWorkshop) 6.dp else 2.dp),
                ) {
                    if (!pinned) item(span = { GridItemSpan(maxLineSpan) }) { header() }
                    items(results, key = { it.optString("id") }) { item ->
                        val id = item.optString("id")
                        val name = item.optString("title").ifBlank { id }
                        val liquid = LocalLauncherSkin.current == "liquid"
                        Row(
                            Modifier.fillMaxWidth().height(cardHeight)
                                .then(if (liquid) Modifier.launcherGlass(GlassRole.Panel, 22.dp) else Modifier)
                                .padding(if (liquid) 6.dp else 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                Modifier.weight(1f).clickable { detailId = id }.padding(3.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                val thumbMod =
                                    if (liquid) Modifier.size(60.dp).clip(GlassSquircleShape(14.dp))
                                        .background(MaterialTheme.colorScheme.surface.copy(alpha = .45f))
                                    else Modifier.size(60.dp).background(MaterialTheme.colorScheme.surface)
                                Box(
                                    thumbMod,
                                    contentAlignment = Alignment.Center,
                                ) {
                                    StoreIcon(
                                        if (isMod) "mod" else "wallpaper",
                                        Modifier.size(28.dp),
                                    )
                                    StoreImage(
                                        item.optString("previewUrl"),
                                        null,
                                        Modifier.fillMaxSize(),
                                    )
                                }
                                Column(
                                    Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        name,
                                        fontSize = 14.sp,
                                        lineHeight = 18.sp,
                                        minLines = 2,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val tags = item.optJSONArray("tags").storeStrings()
                                    Text(
                                        tags.take(3).joinToString(" · "),
                                        fontSize = 10.sp,
                                        lineHeight = 14.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        workshopStats(ui, item),
                                        fontSize = 10.sp,
                                        lineHeight = 14.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            if (isMod)
                                StoreWorkshopDownload(
                                    ui,
                                    params("appId" to MODS, "id" to id),
                                    name,
                                    compact = true,
                                )
                        }
                    }
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            when {
                                busy -> CatalogLoading(ui.t("正在读取 Steam 创意工坊…"))
                                failure.isNotBlank() -> {
                                    Text(ui.t(failure), color = MaterialTheme.colorScheme.error)
                                    StoreAction(onClick = { revision++ }) { Text(ui.t("重试")) }
                                }
                                results.isEmpty() -> BrowserEmptyState(ui, "search", "没有找到项目", "试试其他关键词或分类。")
                                more -> StoreAction(onClick = { page++ }) { Text(ui.t("加载更多")) }
                            }
                            Text(
                                ui.t("模组、世界与资源包会先下载到暂存区，再按工坊内容类型校验并安装。匿名访问受 Steam 项目权限限制。"),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun workshopStats(ui: LauncherUi, item: JSONObject) =
    "★ ${item.optLong("votesUp")} · " +
        ui.t("{count} 人订阅").replace("{count}", item.optLong("subscriptions").toString())

private fun JSONObject.tag(tag: String): String {
    val values = optJSONObject("keyValues") ?: return ""
    val name =
        values.keys().asSequence().firstOrNull { it.equals(tag, ignoreCase = true) } ?: return ""
    return values.optString(name)
}

private suspend fun readWorkshopItem(ui: LauncherUi, app: Int, id: String): JSONObject {
    require(workshopId.matches(id)) { ui.t("请输入 Steam 创意工坊项目编号") }
    val item = ui.request("workshop.details", params("appId" to app, "id" to id)) as JSONObject
    check(item.optInt("appId") == app && item.optString("id") == id) { ui.t("Steam 返回的项目与所选工坊不匹配") }
    return item
}

@Composable
private fun WorkshopDetail(
    ui: LauncherUi,
    app: Int,
    id: String,
    initial: JSONObject?,
    back: () -> Unit,
) {
    var item by remember(id) { mutableStateOf(initial) }
    var error by remember(id) { mutableStateOf("") }
    var loading by remember(id) { mutableStateOf(true) }
    var revision by remember(id) { mutableIntStateOf(0) }
    var depsOpen by remember(id) { mutableStateOf(false) }
    LaunchedEffect(id, revision) {
        loading = true
        error = ""
        try {
            item = readWorkshopItem(ui, app, id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message.orEmpty()
        } finally {
            loading = false
        }
    }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (item == null) StoreAction(onClick = back) { Text(ui.t("返回列表")) }
        if (loading) CatalogLoading(ui.t("正在读取 Steam 创意工坊…"))
        if (error.isNotBlank()) {
            Text(ui.t(error), color = MaterialTheme.colorScheme.error)
            StoreAction(onClick = { revision++ }) { Text(ui.t("重试")) }
        }
        val info = item ?: return@Column
        val title = info.optString("title").ifBlank { id }
        StoreCard {
            Column(
                Modifier.fillMaxWidth().padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(
                        Modifier.size(62.dp, 68.dp).background(MaterialTheme.colorScheme.surface),
                        contentAlignment = Alignment.Center,
                    ) {
                        StoreIcon(if (app == MODS) "mod" else "wallpaper", Modifier.size(30.dp))
                        StoreImage(info.optString("previewUrl"), title, Modifier.size(46.dp))
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            (if (app == MODS) "tModLoader" else "Terraria") + " Workshop",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(title, style = MaterialTheme.typography.titleLarge)
                        Text(
                            ui.t("创作者：{creator} · 项目编号 {id}")
                                .replace(
                                    "{creator}",
                                    info.optString("creator").ifBlank { ui.t("未知") },
                                )
                                .replace("{id}", id),
                            fontSize = 12.sp,
                        )
                        Text(
                            info.optString("description").take(2400).ifBlank { ui.t("此项目未提供简介。") },
                            fontSize = 13.sp,
                            lineHeight = 19.sp,
                        )
                        Text(workshopStats(ui, info), fontSize = 12.sp)
                        val tags = info.optJSONArray("tags").storeStrings()
                        if (tags.isNotEmpty())
                            Text(
                                tags.joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall,
                            )
                    }
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StoreAction(onClick = back) { Text(ui.t("返回列表")) }
                    StoreAction(
                        onClick = {
                            ui.action(
                                "openExternal",
                                params(
                                    "url" to
                                        "https://steamcommunity.com/sharedfiles/filedetails/?id=$id"
                                ),
                            )
                        }
                    ) {
                        Text(ui.t("查看 Steam 页面"))
                    }
                    StoreWorkshopDownload(ui, params("id" to id, "appId" to app), title)
                }
            }
        }
        if (app == MODS) {
            StoreAction(onClick = { depsOpen = !depsOpen }) { Text(ui.t("查看工坊依赖")) }
            if (depsOpen) {
                val names =
                    info
                        .tag("modreferences")
                        .split(',')
                        .map(String::trim)
                        .filter(String::isNotBlank)
                        .distinct()
                val ids =
                    info.optJSONArray("dependencyIds").storeStrings().filter(workshopId::matches)
                if (names.isEmpty() && ids.isEmpty()) Text(ui.t("工坊未列出依赖。"))
                names.forEach { name ->
                    val installed = installedMod(ui, name)
                    Text(
                        (installed?.optString("title") ?: name) +
                            " · " +
                            ui.t(if (installed == null) "未安装" else "已安装")
                    )
                }
                ids.forEach { child ->
                    StoreAction(
                        onClick = {
                            ui.action(
                                "openExternal",
                                params(
                                    "url" to
                                        "https://steamcommunity.com/sharedfiles/filedetails/?id=$child"
                                ),
                            )
                        }
                    ) {
                        Text(ui.t("工坊项目 {id}").replace("{id}", child))
                    }
                }
            }
        }
    }
}

private fun installedMod(ui: LauncherUi, name: String) =
    ui.state.optJSONArray("mods").objects().find {
        it.optString("id").equals(name, ignoreCase = true) &&
            (it.isNull("error") || it.optString("error").isEmpty())
    }

private data class WorkshopDependency(val title: String, val args: JSONObject)

private suspend fun missingWorkshopDeps(ui: LauncherUi, id: String): List<WorkshopDependency> {
    val info = readWorkshopItem(ui, MODS, id)
    val missing = linkedMapOf<String, WorkshopDependency>()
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
        if (internal.isNotEmpty() && installedMod(ui, internal) != null) continue
        val args = params("appId" to MODS, "id" to childId)
        if (internal.isNotEmpty()) args.put("expectedMod", internal)
        missing[internal.ifEmpty { childId }.lowercase(Locale.ROOT)] =
            WorkshopDependency(child?.optString("title") ?: childId, args)
    }
    info.tag("modreferences").split(',').map(String::trim).filter(String::isNotBlank).forEach { name
        ->
        if (installedMod(ui, name) == null)
            missing.putIfAbsent(
                name.lowercase(Locale.ROOT),
                WorkshopDependency(name, params("appId" to MODS, "expectedMod" to name)),
            )
    }
    return missing.values.toList()
}

@Composable
internal fun StoreWorkshopDownload(
    ui: LauncherUi,
    target: JSONObject,
    title: String,
    compact: Boolean = false,
) {
    val queue = LocalStoreDownloads.current
    val scope = rememberCoroutineScope()
    val app = target.optInt("appId")
    val id = target.optString("id")
    val source = if (app == MODS) "tModLoader 创意工坊" else "Terraria 创意工坊"
    val task = queue.matching("workshop.download", target)
    val instance = ui.state.optString("activeInstance")
    var failed by remember(instance, title) { mutableStateOf("") }
    var dependencies by
        remember(instance, title) { mutableStateOf(emptyList<WorkshopDependency>()) }
    var checking by remember(instance, title) { mutableStateOf(false) }
    fun enqueue() {
        if (ui.state.optString("activeInstance") == instance)
            queue.enqueue(
                "workshop.download",
                JSONObject(target.toString()).put("title", title),
                title,
                source,
            )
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
                val missing = missingWorkshopDeps(ui, id)
                if (ui.state.optString("activeInstance") == instance) {
                    if (missing.isEmpty()) enqueue() else dependencies = missing
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed = e.message ?: "读取工坊详情失败"
            } finally {
                checking = false
            }
        }
    }
    val label =
        when {
            task?.status == "queued" -> ui.t("排队中")
            task?.status == "running" -> {
                val progress = ui.state.optInt("progress", -1)
                if (progress >= 0) "$progress%" else ui.t("下载中")
            }
            checking -> ui.t("正在读取…")
            target.optString("expectedVersion").isNotBlank() ->
                ui.t("更新至 {version}").replace("{version}", target.optString("expectedVersion"))
            else -> ui.t("下载并安装")
        }
    val click: () -> Unit = { if (task != null) queue.focused = task.id else check() }
    if (compact && task == null)
        IconButton(onClick = click, enabled = !checking, modifier = Modifier.size(44.dp)) {
            StoreIcon(
                "download",
                label = label + " · " + title,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    else
        StoreAction(onClick = click, enabled = !checking) {
            StoreIcon("download")
            Spacer(Modifier.width(5.dp))
            Text(label)
        }
    if (failed.isNotBlank() || dependencies.isNotEmpty()) {
        val close = {
            failed = ""
            dependencies = emptyList<WorkshopDependency>()
        }
        LauncherAlertDialog(
            onDismissRequest = close,
            title = { Text(ui.t(if (failed.isNotBlank()) "前置模组检查失败" else "下载必需前置模组")) },
            text = {
                Column {
                    if (failed.isNotBlank()) Text(ui.t(failed))
                    else {
                        Text(ui.t("{name} 声明了以下工坊前置。").replace("{name}", title))
                        dependencies.forEach { Text(it.title) }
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
                            if (ui.state.optString("activeInstance") == instance)
                                dependencies.forEach {
                                    queue.enqueue(
                                        "workshop.download",
                                        it.args.put("title", it.title),
                                        it.title,
                                        source,
                                    )
                                }
                            close()
                            enqueue()
                        }
                    }
                ) {
                    Text(ui.t(if (failed.isNotBlank()) "重试" else "一键下载"))
                }
            },
            dismissButton = {
                StoreAction(
                    onClick = {
                        close()
                        enqueue()
                    }
                ) {
                    Text(ui.t("仅下载当前模组"))
                }
            },
        )
    }
}
