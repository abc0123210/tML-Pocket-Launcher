package app.com.tmlpocket.feature.launcher.ui

import android.graphics.BitmapFactory
import android.util.Base64
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.com.tmlpocket.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal fun JSONArray?.storeStrings(): List<String> =
    if (this == null) emptyList()
    else (0 until length()).mapNotNull { if (isNull(it)) null else optString(it) }

@Composable
internal fun StorePage(page: String, ui: LauncherUi) {
    if (page == "downloads") {
        StoreDownloadsPage(ui)
        return
    }
    if (page == "gog") {
        GogStorePage(ui)
        return
    }
    var status by remember { mutableStateOf<JSONObject?>(null) }
    var error by remember { mutableStateOf("") }
    var revision by remember { mutableIntStateOf(0) }
    LaunchedEffect(ui, revision) {
        while (true) {
            try {
                status = ui.request("store.status") as JSONObject
                error = ""
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message.orEmpty()
            }
            delay(1800)
        }
    }
    if (page.startsWith("workshop")) {
        val steam = status?.optJSONObject("steam")
        val accountKey =
            listOf(steam?.optString("phase"), steam?.optString("account")).joinToString("/")
        key(page, accountKey) {
            StoreWorkshop(ui, if (page == "workshop-resources") 105600 else 1281930, accountKey)
        }
        return
    }
    SteamSurface { SteamAccount(ui, status?.optJSONObject("steam"), error) { revision++ } }
}

@Composable
private fun GogStorePage(ui: LauncherUi) {
    var account by remember { mutableStateOf<JSONObject?>(null) }
    var error by remember { mutableStateOf("") }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(ui, attempt) {
        error = ""
        try {
            val current = (ui.request("store.status") as JSONObject).getJSONObject("gog")
            if (current.optString("phase") == "ready") {
                account = current
            } else {
                val result = ui.request("store.gog.authorize")
                if (result == false) ui.back() else account = result as JSONObject
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: "GOG 授权失败"
        }
    }
    Surface(
        modifier = Modifier.fillMaxSize().wrapContentSize(Alignment.Center).widthIn(max = 440.dp),
        shape = RoundedCornerShape(16.dp),
    ) {
        Column {
            Row(Modifier.fillMaxWidth().background(Color(0xff392647)).padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(R.drawable.library_gog_brand), null, Modifier.size(26.dp), tint = Color.White)
                Text(ui.t(if (account == null) "账户登录" else "已连接"), color = Color.White)
            }
            Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
                when {
                    error.isNotEmpty() -> {
                        Text(ui.t(error), color = MaterialTheme.colorScheme.error)
                        StoreAction(primary = true, onClick = { attempt++ }) { Text(ui.t("打开 GOG 官方登录")) }
                    }
                    account != null -> GogAccount(ui, account, ui::back)
                    else -> LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            }
        }
    }
}

@Composable
internal fun StoreSelect(
    label: String,
    selected: String,
    options: List<Pair<String, String>>,
    modifier: Modifier = Modifier,
    browser: Boolean = false,
    onSelect: (String) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val liquid = LocalLauncherSkin.current == "liquid"
    val radius = if (liquid) 20.dp else 7.dp
    Box(modifier) {
        if (browser) {
            LibrarySurfaceButton(options.find { it.first == selected }?.second ?: selected,
                enabled = options.isNotEmpty(), onClick = { open = true }, dropdown = true,
                modifier = Modifier.fillMaxWidth().height(40.dp).semantics { contentDescription = label })
        } else OutlinedButton(
            onClick = { open = true },
            enabled = options.isNotEmpty(),
            shape = if (liquid) androidx.compose.foundation.shape.CircleShape else RoundedCornerShape(radius),
            border =
                if (liquid) null
                else ButtonDefaults.outlinedButtonBorder(options.isNotEmpty()),
            modifier =
                Modifier.fillMaxWidth()
                    .widthIn(max = 230.dp)
                    .heightIn(min = 36.dp)
                    .then(
                        if (liquid)
                            Modifier.launcherGlass(GlassRole.Control, radius, capsule = true)
                                .then(if (options.isNotEmpty()) Modifier.launcherGlassPress(radius, capsule = true) else Modifier)
                        else Modifier
                    )
                    .semantics { contentDescription = label },
            contentPadding = PaddingValues(horizontal = if (liquid) 13.dp else 9.dp, vertical = 3.dp),
        ) {
            Text(
                (options.find { it.first == selected }?.second ?: selected) + "  ⌄",
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        LauncherSelectMenu(
            expanded = open,
            onDismissRequest = { open = false },
            modifier = Modifier.heightIn(max = 320.dp),
        ) {
            options.forEach { (id, text) ->
                DropdownMenuItem(
                    text = { Text(text) },
                    onClick = {
                        open = false
                        onSelect(id)
                    },
                )
            }
        }
    }
}

@Composable
private fun SteamAccount(
    ui: LauncherUi,
    account: JSONObject?,
    connectionError: String,
    refresh: () -> Unit,
) {
    val phase = account?.optString("phase") ?: "loading"
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf("") }
    var probe by remember { mutableStateOf<JSONObject?>(null) }
    var diagnostics by remember { mutableStateOf(false) }
    var username by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    val run: (String, JSONObject) -> Unit = { method, args ->
        if (!pending) {
            pending = true
            failure = ""
            scope.launch {
                try {
                    val result = ui.request(method, args)
                    if (method == "store.steam.probe") {
                        probe = result as? JSONObject
                        diagnostics = true
                    }
                    refresh()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failure = e.message.orEmpty()
                } finally {
                    pending = false
                }
            }
        }
    }
    val enabled = !pending && !ui.state.optBoolean("busy")
    if (phase == "ready" && account != null) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SteamBrand()
                Spacer(Modifier.weight(1f))
                StoreIcon("user")
                Column {
                    Text(account.optString("account"), fontSize = 12.sp)
                    Text(ui.t("已连接"), color = Color(0xff91b670), fontSize = 10.sp)
                }
                TextButton(
                    onClick = { run("store.steam.logout", JSONObject()) },
                    enabled = enabled,
                ) {
                    Text(ui.t("退出登录"), fontSize = 11.sp)
                }
            }
            HorizontalDivider(color = Color.White.copy(alpha = .09f))
            if (failure.isNotEmpty() || connectionError.isNotEmpty())
                Text(
                    ui.t(failure.ifEmpty { connectionError }),
                    color = MaterialTheme.colorScheme.error,
                )
            SteamLibrary(ui, account)
        }
        return
    }
    SteamLoginFrame(ui) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Text(
                if (phase in setOf("confirmation", "email", "device")) "STEAM GUARD"
                else ui.t("账户登录"),
                Modifier.weight(1f),
                color = steamBlue,
                fontSize = 10.sp,
                letterSpacing = 1.2.sp,
            )
            StoreIcon("lock", Modifier.size(12.dp))
            Text(ui.t("安全连接"), fontSize = 10.sp)
        }
        if (failure.isNotEmpty() || connectionError.isNotEmpty())
            Text(ui.t(failure.ifEmpty { connectionError }), color = MaterialTheme.colorScheme.error)
        val message = account?.optString("message").orEmpty()
        if (message.isNotBlank() && phase !in setOf("idle", "signedOut", "loading"))
            Text(
                ui.t(message),
                color =
                    if (phase == "error") MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        val authenticating =
            phase in
                setOf(
                    "connecting",
                    "reconnecting",
                    "authenticating",
                    "confirmation",
                    "email",
                    "device",
                )
        when {
            phase == "loading" -> LinearProgressIndicator(Modifier.fillMaxWidth())
            phase == "email" || phase == "device" -> {
                Text(ui.t(if (phase == "email") "查看你的电子邮箱" else "输入 Steam Guard 动态码"))
                SteamField(code, { code = it.take(10) }, ui.t("Steam Guard 验证码"))
                Button(
                    onClick = {
                        run("store.steam.guard", params("code" to code.trim()))
                        code = ""
                    },
                    enabled = !pending && code.isNotBlank(),
                ) {
                    Text(ui.t("提交验证码"))
                }
            }
            authenticating -> {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                if (phase == "confirmation") Text(ui.t("在 Steam 手机应用中确认"))
            }
            account?.optBoolean("canReconnect") == true -> {
                Text(account.optString("account"), style = MaterialTheme.typography.titleMedium)
                Button(
                    onClick = { run("store.steam.reconnect", JSONObject()) },
                    enabled = enabled,
                ) {
                    Text(ui.t("恢复 Steam 连接"))
                }
            }
            else -> {
                SteamField(username, { username = it.take(128) }, ui.t("Steam 账户名"))
                SteamField(password, { password = it.take(256) }, ui.t("Steam 密码"), password = true)
                SteamPrimary(
                    ui.t("登录 Steam"),
                    enabled && username.isNotBlank() && password.isNotEmpty(),
                ) {
                    run(
                        "store.steam.login",
                        params("username" to username.trim(), "password" to password),
                    )
                    password = ""
                }
            }
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StoreIcon("lock", Modifier.size(12.dp))
            Text(
                ui.t("密码不会保存，会话令牌在设备上加密保存。"),
                fontSize = 10.sp,
                lineHeight = 15.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (authenticating || account?.optBoolean("canReconnect") == true) {
            TextButton(onClick = { run("store.steam.logout", JSONObject()) }, enabled = enabled) {
                Text(ui.t(if (authenticating) "取消登录" else "使用其他账户"))
            }
        } else if (phase != "loading") {
            TextButton(onClick = { run("store.steam.probe", JSONObject()) }, enabled = enabled) {
                Text(ui.t("测试 Steam 连接"))
            }
        }
        val diagnosticText = account?.optString("diagnostics").orEmpty()
        if (probe != null || diagnosticText.isNotBlank()) {
            TextButton(onClick = { diagnostics = !diagnostics }) { Text(ui.t("Steam 连接诊断")) }
            if (diagnostics) {
                val report = probe
                if (report != null) {
                    Text(ui.t(report.optString("message")))
                    report.optJSONArray("attempts").objects().forEach { attempt ->
                        Text(
                            ui.t(attempt.optString("route")) +
                                " · " +
                                ui.t(
                                    if (attempt.optBoolean("ok")) "已连接"
                                    else attempt.optString("reason", "网络连接失败")
                                )
                        )
                    }
                } else Text(diagnosticText)
            }
        }
    }
}

@Composable
private fun SteamLibrary(ui: LauncherUi, account: JSONObject) {
    var details by remember { mutableStateOf<JSONObject?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf("") }
    val queue = LocalStoreDownloads.current
    LaunchedEffect(refresh) {
        loading = true
        error = ""
        try {
            details =
                ui.request("store.steam.details", params("refresh" to (refresh > 0))) as JSONObject
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message.orEmpty()
        } finally {
            loading = false
        }
    }
    val art: @Composable () -> Unit = {
        val address = details?.optString("headerImage").orEmpty()
        if (address.isNotEmpty())
            StoreImage(address, "Terraria", Modifier.fillMaxWidth().aspectRatio(460f / 215f))
        else
            Column(
                Modifier.fillMaxWidth()
                    .heightIn(min = 155.dp)
                    .background(Color(0xff253d36))
                    .padding(12.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Image(painterResource(R.drawable.launcher_terraria), null, Modifier.size(52.dp))
                Text("Terraria", fontSize = 20.sp, letterSpacing = 2.sp)
                Text(ui.t("Steam 游戏资源"), fontSize = 10.sp)
            }
    }
    val info: @Composable () -> Unit = {
        Column(
            Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(ui.t("你的游戏库"), color = steamBlue, fontSize = 10.sp, letterSpacing = 1.sp)
            Text(
                details?.optString("name") ?: "Terraria",
                style = MaterialTheme.typography.headlineSmall,
            )
            Text(ui.t(if (account.optBoolean("owned")) "拥有 Terraria" else "未拥有游戏"))
            Text(details?.optString("description") ?: ui.t("从 Steam 下载已购 Terraria 的游戏资源。"))
            val genres = details?.optJSONArray("genres").storeStrings()
            if (genres.isNotEmpty()) Text(genres.joinToString(" · "))
            listOf("developers" to "开发商", "publishers" to "发行商").forEach { (field, label) ->
                val names = details?.optJSONArray(field).storeStrings()
                if (names.isNotEmpty()) Text(ui.t(label) + " · " + names.joinToString(", "))
            }
            details?.optString("releaseDate")?.takeIf(String::isNotBlank)?.let {
                Text(ui.t("发行日期") + " · " + it)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                for ((label, value) in
                    listOf(
                        "分支" to "Linux · public",
                        "内容" to ui.t("游戏资源 Content"),
                        "安装" to ui.t("下载后自动校验"),
                    )) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            ui.t(label),
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(value, fontSize = 11.sp)
                    }
                }
            }
            val existing = queue.matching("store.steam.download", JSONObject())
            SteamPrimary(
                ui.t(if (existing != null) "查看下载进度" else "下载 Terraria 资源"),
                account.optBoolean("owned") || existing != null,
            ) {
                queue.enqueue(
                    "store.steam.download",
                    JSONObject(),
                    details?.optString("name") ?: "Terraria",
                    "Steam · Linux 游戏资源",
                )
            }
            Text(
                ui.t(
                    if (!ui.state.isNull("terraria")) "本机已有资源，重新下载将更新资源文件。模组与存档保留。"
                    else "下载完成后会自动安装到启动器。模组与存档保留。"
                ),
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Color(0xff121d28))) {
        if (LocalConfiguration.current.screenWidthDp > 560)
            Row {
                Box(Modifier.weight(.34f)) { art() }
                Box(Modifier.weight(.66f)) { info() }
            }
        else
            Column {
                art()
                info()
            }
    }
    if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (error.isNotBlank()) Text(ui.t(error), color = MaterialTheme.colorScheme.error)
    if (details?.optBoolean("stale") == true) Text(ui.t("Steam 暂时不可用，显示已缓存的详情。"))
    TextButton(onClick = { refresh++ }, enabled = !loading) { Text(ui.t("刷新详情")) }
    TextButton(onClick = { ui.navigate("downloads") }) { Text(ui.t("查看下载")) }
}

@Composable
private fun GogAccount(ui: LauncherUi, account: JSONObject?, refresh: () -> Unit) {
    val queue = LocalStoreDownloads.current
    val scope = rememberCoroutineScope()
    val ready = account?.optString("phase") == "ready"
    val owned = account?.optBoolean("owned") == true
    var error by remember { mutableStateOf("") }
    var pending by remember { mutableStateOf(false) }
    var installers by remember { mutableStateOf(emptyList<JSONObject>()) }
    var selection by remember { mutableStateOf("") }
    var revision by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(false) }
    LaunchedEffect(ready, owned, account?.optString("account"), revision) {
        installers = emptyList()
        selection = ""
        if (!ready || !owned) return@LaunchedEffect
        loading = true
        error = ""
        try {
            installers = (ui.request("store.gog.installers") as JSONArray).objects()
            selection = installers.firstOrNull()?.optString("id").orEmpty()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message.orEmpty()
        } finally {
            loading = false
        }
    }
    val logout: () -> Unit = {
        pending = true
        scope.launch {
            try {
                error = ""
                ui.request("store.gog.logout")
                refresh()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message.orEmpty()
            } finally {
                pending = false
            }
        }
    }
    Text(
        account?.optString("account")?.ifBlank { "GOG" } ?: "GOG",
        style = MaterialTheme.typography.titleMedium,
    )
    Text(ui.t(account?.optString("message") ?: "正在准备商店连接…"))
    if (error.isNotBlank()) Text(ui.t(error), color = MaterialTheme.colorScheme.error)
    if (ready) Text(ui.t(if (owned) "拥有 Terraria" else "未拥有游戏"))
    if (ready && owned) {
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (installers.isNotEmpty())
            StoreSelect(
                ui.t("Terraria Linux 资源版本"),
                selection,
                installers.map { installer ->
                    installer.optString("id") to
                        listOf(
                                installer.optString("version").ifBlank {
                                    installer.optString("name")
                                },
                                installer.optString("language"),
                                "${(installer.optLong("size") + 1048575L) / 1048576L} MB",
                            )
                            .joinToString(" · ")
                },
            ) {
                selection = it
            }
        StoreAction(
            primary = true,
            onClick = {
                queue.enqueue(
                    "store.gog.download",
                    params("id" to selection),
                    "Terraria",
                    "GOG · Linux 游戏资源",
                )
            },
            enabled = selection.isNotBlank() && !pending,
        ) {
            Text(ui.t("下载 Terraria 资源"))
        }
        StoreAction(onClick = { revision++ }, enabled = !loading && !pending) {
            Text(ui.t("读取可下载版本"))
        }
    }
    if (ready || account?.optString("phase") == "error") {
        StoreAction(
            onClick = logout,
            enabled = !pending && !ui.state.optBoolean("busy"),
        ) {
            Text(ui.t("退出登录"))
        }
    }
    Text(
        ui.t("在独立的 GOG 官方页面完成授权；仅提取安装包中的游戏数据。密码不会保存；登录令牌由 Android Keystore 加密保存。"),
        style = MaterialTheme.typography.bodySmall,
    )
}

private val workshopImages =
    object : LruCache<String, android.graphics.Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: android.graphics.Bitmap) = value.allocationByteCount
    }

@Composable
internal fun StoreImage(address: String, description: String?, modifier: Modifier) {
    key(address) {
        val bitmap by
            produceState<android.graphics.Bitmap?>(null, address) {
                if (address.isNotEmpty())
                    value =
                        withContext(Dispatchers.IO) {
                            workshopImages.get(address)
                                ?: runCatching {
                                        val bytes =
                                            if (
                                                address.startsWith("data:image/jpeg;base64,") &&
                                                    address.length <= 200_000
                                            )
                                                Base64.decode(
                                                    address.substringAfter(','),
                                                    Base64.DEFAULT,
                                                )
                                            else
                                                SteamWorkshopPreview.load(address)
                                                    ?: return@runCatching null
                                        val options =
                                            BitmapFactory.Options().apply {
                                                inJustDecodeBounds = true
                                            }
                                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                                        if (
                                            options.outWidth !in 1..16384 ||
                                                options.outHeight !in 1..16384
                                        )
                                            return@runCatching null
                                        options.inJustDecodeBounds = false
                                        options.inSampleSize = 1
                                        while (
                                            maxOf(options.outWidth, options.outHeight) /
                                                options.inSampleSize > 960
                                        ) options.inSampleSize *= 2
                                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                                            ?.also { workshopImages.put(address, it) }
                                    }
                                    .getOrNull()
                        }
            }
        bitmap?.let {
            Image(it.asImageBitmap(), description, modifier, contentScale = ContentScale.Crop)
        }
    }
}
