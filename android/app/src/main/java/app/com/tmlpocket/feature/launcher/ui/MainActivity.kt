package app.com.tmlpocket.feature.launcher.ui

import android.Manifest
import android.app.Activity
import android.app.ActivityManager
import android.app.ActivityOptions
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.ResultReceiver
import android.provider.Settings
import android.provider.DocumentsContract
import android.util.Log
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import app.com.tmlpocket.BuildConfig
import app.com.tmlpocket.R
import app.com.tmlpocket.feature.game.GameActivity
import app.com.tmlpocket.feature.game.GameLayoutEditor
import app.com.tmlpocket.feature.game.GameCrashReports
import app.com.tmlpocket.feature.installation.GameStorage
import app.com.tmlpocket.feature.installation.MobileTerrariaChannel
import app.com.tmlpocket.feature.launcher.LauncherController
import app.com.tmlpocket.feature.launcher.LauncherDiagnostics
import app.com.tmlpocket.feature.mods.ModRepository.Companion.strings
import app.com.tmlpocket.feature.stores.GogLoginActivity
import app.com.tmlpocket.feature.releases.LauncherRelease
import org.json.JSONObject

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine

internal fun applyLauncherImmersiveMode(window: android.view.Window) {
    if (Build.VERSION.SDK_INT >= 28) {
        val attributes = window.attributes
        attributes.layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= 30)
            android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        else android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        window.attributes = attributes
    }
    if (Build.VERSION.SDK_INT >= 30) {
        window.setDecorFitsSystemWindows(false)
        window.insetsController?.apply {
            hide(WindowInsets.Type.systemBars())
            systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    } else {
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
    }
}

class MainActivity : ComponentActivity() {
    private lateinit var controller: LauncherController
    private lateinit var ui: LauncherUi
    private val requests = mutableMapOf<String, CancellableContinuation<Any>>()
    private var gogRequestId: String? = null
    private var wallpaperRequestId: String? = null
    private val wallpaper by lazy { WallpaperVideo(applicationContext) }
    private val wallpaperWorker = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val gameStorage by lazy { GameStorage(applicationContext) }
    private var hadFileAccess = false
    private var launchPending = false
    private var returningFromGame = false
    private val crashWorker = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val updateWorker = java.util.concurrent.Executors.newSingleThreadExecutor()
    private var crashCheckPending = false
    private var pendingCrash by mutableStateOf<GameCrashReports.Report?>(null)
    private var noticeAccepted by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // An icon launch can add another MainActivity above a game or its editor.
        if (!isTaskRoot && intent.action == Intent.ACTION_MAIN && intent.hasCategory(Intent.CATEGORY_LAUNCHER)) {
            finish()
            return
        }
        if (BuildConfig.DEBUG && packageName.endsWith(".firstframe")) {
            val previous = runCatching {
                val record = JSONObject(java.io.File(filesDir, "launcher-exception.json").readText())
                val time = record.getLong("time")
                val seen = getSharedPreferences("startup-diagnostics", MODE_PRIVATE)
                if (seen.getLong("seen", 0) == time) null else record.getString("stack").also {
                    seen.edit().putLong("seen", time).apply()
                }
            }.getOrNull()
            if (previous != null) android.app.AlertDialog.Builder(this)
                .setTitle("上次启动异常")
                .setMessage(previous.lineSequence().take(16).joinToString("\n"))
                .setPositiveButton(android.R.string.ok, null).show()
        }
        Log.i("tMLPocketLauncher", "Launcher created; version=${BuildConfig.VERSION_NAME}; pid=${android.os.Process.myPid()}")
        controller =
            (lastCustomNonConfigurationInstance as? LauncherController)
                ?: LauncherController(applicationContext)
        hadFileAccess = gameStorage.granted
        applyOrientation()
        noticeAccepted = controller.settings.hasAcceptedNotice()
        ui = LauncherUi(this, controller.snapshot(), ::request)
        savedInstanceState?.getStringArrayList("pages")?.filter { it in destinations }?.forEach(ui::navigate)
        setContent { LauncherApp(ui, noticeAccepted, pendingCrash) }
        enterImmersiveMode()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putStringArrayList("pages", ArrayList(ui.pages))
    }

    override fun onStart() {
        super.onStart()
        controller.observer = ui::applySnapshot
        ui.applySnapshot(controller.snapshot())
    }

    override fun onResume() {
        super.onResume()
        enterImmersiveMode()
        if (noticeAccepted) resumeLauncher()
    }

    private fun resumeLauncher() {
        controller.launcherResumed()
        controller.resumeStores()
        controller.refreshRendererCatalog()
        checkGameCrash()
        if (returningFromGame) ui.finishLaunch()
        returningFromGame = false
        refreshFileAccess()
        if (controller.settings.takeInitialFileAccessPrompt()) {
            try {
                requestFileAccess()
            } catch (error: ActivityNotFoundException) {
                Log.w("tMLPocketLauncher", "File access settings unavailable", error)
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            enterImmersiveMode()
            checkGameCrash()
        }
    }

    private fun checkGameCrash(retries: Int = 3) {
        if (isDestroyed || isFinishing || !noticeAccepted || !hasWindowFocus() ||
            crashCheckPending || pendingCrash != null) return
        crashCheckPending = true
        crashWorker.execute {
            val outcome = runCatching {
                if (!GameCrashReports.hasPendingSession(applicationContext)) {
                    GameCrashReports.CollectResult.NoPendingSession
                } else {
                    // ActivityManager publishes native exit details asynchronously.
                    Thread.sleep(1500)
                    GameCrashReports.collectResult(applicationContext)
                }
            }
                .onFailure { Log.e("tMLPocketLauncher", "Could not collect game crash report", it) }
                .getOrDefault(GameCrashReports.CollectResult.NoPendingSession)
            runOnUiThread {
                crashCheckPending = false
                if (isDestroyed || isFinishing || !hasWindowFocus()) return@runOnUiThread
                when (outcome) {
                    is GameCrashReports.CollectResult.Found -> pendingCrash = outcome.report
                    is GameCrashReports.CollectResult.PendingExitInfo -> {
                        if (retries > 0) window.decorView.postDelayed({ checkGameCrash(retries - 1) }, 1500)
                    }
                    GameCrashReports.CollectResult.NoPendingSession -> Unit
                }
            }
        }
    }

    private fun systemDark() =
        (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    private fun launchProgressReceiver() = object : ResultReceiver(Handler(Looper.getMainLooper())) {
        override fun onReceiveResult(resultCode: Int, resultData: Bundle?) {
            if (returningFromGame && resultCode == GameActivity.RESULT_FIRST_FRAME) ui.finishLaunch()
            if (returningFromGame) resultData?.getString("detail")?.let { ui.launchDetail = it }
        }
    }

    private fun enterImmersiveMode() = applyLauncherImmersiveMode(window)

    override fun onStop() {
        controller.observer = null
        super.onStop()
    }

    @Deprecated("Retains workers independently of Activity")
    override fun onRetainCustomNonConfigurationInstance(): Any = controller

    override fun onDestroy() {
        requests.values.toList().forEach { it.cancel() }
        requests.clear()
        wallpaperWorker.shutdown()
        crashWorker.shutdown()
        updateWorker.shutdownNow()
        if (::controller.isInitialized && !isChangingConfigurations) controller.close()
        super.onDestroy()
    }

    private suspend fun request(method: String, params: JSONObject): Any =
        suspendCancellableCoroutine { continuation ->
            val id = java.util.UUID.randomUUID().toString()
            requests[id] = continuation
            continuation.invokeOnCancellation { runOnUiThread { requests.remove(id) } }
            try {
                dispatch(id, method, params)
            } catch (failure: Exception) {
                respond(id, Result.failure(failure))
            }
        }

    private fun respond(id: String, result: Result<Any>) {
        requests.remove(id)?.resumeWith(result)
    }

    private fun dispatch(id: String, method: String, params: JSONObject) {
        if (method == "notice.accept") {
            val wasAccepted = controller.settings.hasAcceptedNotice()
            check(controller.settings.acceptNotice()) { "无法保存同意状态，请重试" }
            respond(id, Result.success(true))
            noticeAccepted = true
            if (!wasAccepted) resumeLauncher()
            return
        }
        if (!controller.settings.hasAcceptedNotice() && method != "finish") {
            error("请先阅读并同意启动器声明")
        }
        when (method) {
            "wallpaper.pickVideo" -> {
                check(wallpaperRequestId == null) { "视频选择器已经打开" }
                val gallery = Intent(Intent.ACTION_PICK).setDataAndType(
                    android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "video/*"
                ).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                val picker = if (Build.VERSION.SDK_INT >= 33) {
                    Intent(android.provider.MediaStore.ACTION_PICK_IMAGES).setType("video/*")
                } else gallery
                try {
                    startActivityForResult(picker, VIDEO_CHOOSER)
                } catch (unavailable: android.content.ActivityNotFoundException) {
                    if (picker === gallery) throw unavailable
                    startActivityForResult(gallery, VIDEO_CHOOSER)
                }
                wallpaperRequestId = id
            }
            "wallpaper.removeVideo" -> wallpaperWorker.execute {
                val result = runCatching { wallpaper.remove() }
                runOnUiThread { respond(id, result) }
            }
            "system.childProcessLimit" -> {
                val status = if (Build.VERSION.SDK_INT < 31) "unsupported" else {
                    when (runCatching { Settings.Global.getString(contentResolver, "settings_enable_monitor_phantom_procs") }.getOrNull()) {
                        "0", "false" -> "unrestricted"
                        "1", "true" -> "restricted"
                        else -> "unknown"
                    }
                }
                respond(id, Result.success(status))
            }
            "system.developerOptions" -> {
                val direct = try {
                    startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
                    true
                } catch (_: ActivityNotFoundException) { false }
                  catch (_: SecurityException) { false }
                if (!direct) startActivity(Intent(Settings.ACTION_SETTINGS))
                respond(id, Result.success(direct))
            }
            "gameDiagnostics.share", "crashReport.share", "crashReport.shareLatest", "crashReport.shareLauncher" -> {
                val session = if (method == "crashReport.share") requireNotNull(pendingCrash).session.also {
                    require(it == params.getString("session"))
                } else null
                crashWorker.execute {
                    val result = runCatching {
                        if (method == "gameDiagnostics.share") GameCrashReports.shareRun(applicationContext)
                        else if (method == "crashReport.shareLauncher") LauncherDiagnostics.archive(applicationContext)
                        else GameCrashReports.archive(applicationContext,
                            session ?: GameCrashReports.mostRecentReport(applicationContext))
                    }
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) respond(id, result.mapCatching { uri ->
                            startActivity(GameCrashReports.shareIntent(uri, controller.settings.localizedContext().getString(R.string.share)))
                            true
                        })
                    }
                }
            }
            "crashReport.copy", "crashReport.dismiss" -> {
                val report = pendingCrash
                if (report != null && report.session == params.getString("session")) {
                    if (method == "crashReport.copy") {
                        val label = controller.settings.localizedContext().getString(R.string.game_crash_report)
                        requireNotNull(getSystemService(ClipboardManager::class.java))
                            .setPrimaryClip(ClipData.newPlainText(label, report.text))
                    } else {
                        GameCrashReports.handled(applicationContext, report.session)
                        pendingCrash = null
                    }
                }
                respond(id, Result.success(true))
            }
            "store.gog.authorize" -> {
                require(gogRequestId == null) { "GOG 授权页面已经打开" }
                gogRequestId = id
                controller.request(
                    "store.gog.auth",
                    JSONObject().put("state", java.util.UUID.randomUUID().toString()),
                ) { result ->
                    if (isDestroyed || isFinishing) return@request
                    result.fold(
                        { value ->
                            runCatching {
                                    startActivityForResult(
                                        Intent(this, GogLoginActivity::class.java)
                                            .putExtra("url", (value as JSONObject).getString("url")),
                                        GOG_LOGIN,
                                    )
                                }
                                .onFailure {
                                    gogRequestId = null
                                    respond(id, Result.failure(it))
                                }
                        },
                        {
                            gogRequestId = null
                            respond(id, Result.failure(it))
                        },
                    )
                }
            }
            "appearance.system" ->
                respond(id, Result.success(JSONObject().put("dark", systemDark())))
            "storage.openFolder" -> {
                openStorageFolder(params.getString("folder"))
                respond(id, Result.success(true))
            }
            "files.permission" -> {
                requestFileAccess()
                respond(id, Result.success(true))
            }
            "launch" -> {
                Log.i("tMLPocketLauncher", "Game launch requested")
                if (launchPending || returningFromGame) {
                    respond(id, Result.failure(IllegalStateException("游戏启动正在进行")))
                    return
                }
                val editor = params.optString("editor").takeIf { it.isNotEmpty() }?.let {
                    GameLayoutEditor.valueOf(it.uppercase(java.util.Locale.ROOT))
                }
                launchPending = true
                fun launchChecked() {
                  controller.request("launch.check", params) { result ->
                    if (isDestroyed || isFinishing) return@request
                    val launched =
                        result.mapCatching {
                            val plan = it as JSONObject
                            if (plan.optBoolean("missingTerrariaPe")) return@mapCatching plan
                            val args =
                                plan.getJSONArray("arguments")
                                    .strings()
                                    .toTypedArray()
                            val crashSession = GameCrashReports.begin(
                                applicationContext,
                                it.optString("version"),
                                controller.settings.read().optString("rendererPlugin", "native"),
                            )
                            startActivity(
                                Intent(this, GameActivity::class.java)
                                    .putExtra("launcherArguments", args)
                                    .putExtra("launchProgress", launchProgressReceiver())
                                    .putExtra("crashSession", crashSession)
                                    .putExtra("layoutEditor", editor?.code ?: 0)
                                    .putExtra("instance", plan.getString("instance"))
                                    .putExtra("packId", plan.getString("packId"))
                                    .putExtra("tmlVersion", it.optString("version")),
                                ActivityOptions.makeCustomAnimation(this, 0, 0).toBundle(),
                            )
                            returningFromGame = true
                            controller.gameHandedOff()
                            Log.i("tMLPocketLauncher", "Game handed off to ${packageName}:game")
                            JSONObject().put("handedOff", true)
                        }
                    launchPending = false
                    respond(id, launched)
                  }
                }
                if (editor == null) launchChecked()
                else {
                    val request = Intent(GameActivity.EDITOR_REJOIN).setPackage(packageName)
                        .addFlags(Intent.FLAG_RECEIVER_FOREGROUND or Intent.FLAG_RECEIVER_REGISTERED_ONLY)
                        .putExtra("instance", params.getString("instance"))
                        .putExtra("layoutEditor", editor.code)
                    if (params.has("packId")) request.putExtra("packId", params.getString("packId"))
                    sendOrderedBroadcast(request, null, object : BroadcastReceiver() {
                        @Suppress("DEPRECATION")
                        override fun onReceive(context: Context, intent: Intent) {
                            if (isFinishing || isDestroyed) return
                            if (resultCode == Activity.RESULT_CANCELED) {
                                launchChecked()
                                return
                            }
                            launchPending = false
                            respond(id, runCatching {
                                check(resultCode == Activity.RESULT_OK) { resultData ?: "无法返回游戏" }
                                val rejoin = requireNotNull(getResultExtras(false))
                                val game = requireNotNull(rejoin.getParcelable<Intent>("game"))
                                val task = requireNotNull(getSystemService(ActivityManager::class.java)).appTasks
                                    .firstOrNull { it.taskInfo?.id == rejoin.getInt("task") }
                                checkNotNull(task) { "游戏已退出，请重试" }
                                task.startActivity(this@MainActivity, game, ActivityOptions.makeCustomAnimation(this@MainActivity, 0, 0).toBundle())
                                returningFromGame = true
                                controller.gameHandedOff()
                                JSONObject().put("handedOff", true)
                            })
                        }
                    }, null, Activity.RESULT_CANCELED, null, null)
                }
            }
            "terraria.mobile.openStore" -> {
                openTerrariaStore()
                respond(id, Result.success(true))
            }
            "launcher.update" -> updateWorker.execute {
                val result = runCatching { LauncherRelease.latest() }
                runOnUiThread { if (!isDestroyed && !isFinishing) respond(id, result) }
            }
            "openExternal" -> {
                openExternal(params.getString("url"))
                respond(id, Result.success(true))
            }
            "controls.packs.copy" -> controller.controlPackShare(params.getString("id")) { result ->
                if (!isDestroyed && !isFinishing) respond(id, result.mapCatching { uri ->
                    getSystemService(ClipboardManager::class.java)
                        .setPrimaryClip(ClipData.newUri(contentResolver, params.optString("name"), uri))
                    JSONObject().put("completed", true)
                })
            }
            "finish" -> {
                respond(id, Result.success(true))
                finish()
            }
            "share" -> {
                val text = params.getString("text")
                require(text.length <= 200_000) { "分享内容过长" }
                startActivity(
                    Intent.createChooser(
                        Intent(Intent.ACTION_SEND)
                            .setType("text/plain")
                            .putExtra(Intent.EXTRA_TEXT, text),
                        controller.settings.localizedContext().getString(R.string.share),
                    )
                )
                respond(id, Result.success(true))
            }
            else ->
                controller.request(method, params) { result ->
                    if (method == "settings.save" && result.isSuccess) applyOrientation()
                    if (method == "store.gog.logout" && result.isSuccess) {
                        android.webkit.CookieManager.getInstance().removeAllCookies(null)
                        android.webkit.CookieManager.getInstance().flush()
                    }
                    respond(id, result)
                }
        }
    }

    private fun applyOrientation() {
        requestedOrientation =
            if (controller.settings.read().optString("orientation", "landscape") == "portrait")
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    }


    private fun openStorageFolder(folder: String) {
        val target = when (folder) {
            "games" -> gameStorage.packageRoot.resolve("games")
            "sharedRoot" -> gameStorage.sharedRoot.takeIf { gameStorage.sharedExists }
            "userdata" -> gameStorage.userData()
            "mods" -> gameStorage.userData().resolve("Mods")
            else -> null
        }
        require(target != null && target.isDirectory) { "目录尚未创建或无法访问" }
        val shared = target.toPath().startsWith(gameStorage.sharedRoot.toPath())
        val authority = if (shared) "com.android.externalstorage.documents" else "$packageName.folders"
        val documentId = if (shared) {
            @Suppress("DEPRECATION")
            "primary:" + target.relativeTo(Environment.getExternalStorageDirectory()).invariantSeparatorsPath
        } else if (folder == "games") "games"
        else "user-" + gameStorage.instances().activeId() + if (folder == "mods") "/Mods" else ""
        val uri = DocumentsContract.buildDocumentUri(authority, documentId)
        val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, DocumentsContract.Document.MIME_TYPE_DIR)
        if (!shared) {
            val tree = DocumentsContract.buildTreeDocumentUri(authority, documentId)
            view.clipData = ClipData.newRawUri(null, tree).apply { addItem(ClipData.Item(uri)) }
            view.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
        }
        val folderView = Intent(view).setDataAndType(uri, "resource/folder")
        val alternatives = packageManager.queryIntentActivities(folderView,
            PackageManager.MATCH_DEFAULT_ONLY or PackageManager.GET_RESOLVED_FILTER)
            .filter { it.filter?.typesIterator()?.asSequence()?.contains("resource/folder") == true }
            .map { Intent(folderView).setComponent(ComponentName(it.activityInfo.packageName, it.activityInfo.name)) }
        if (view.resolveActivity(packageManager) != null || alternatives.isNotEmpty()) {
            val chooser = Intent.createChooser(view, null)
            if (alternatives.isNotEmpty()) {
                chooser.putExtra(Intent.EXTRA_INITIAL_INTENTS, alternatives.toTypedArray())
                val folderPackages = alternatives.map { it.component!!.packageName }
                val duplicates = packageManager.queryIntentActivities(view, PackageManager.MATCH_DEFAULT_ONLY)
                    .filter { it.activityInfo.packageName in folderPackages }
                    .map { ComponentName(it.activityInfo.packageName, it.activityInfo.name) }
                    .filter { component -> alternatives.none { it.component == component } }
                chooser.putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, duplicates.toTypedArray())
            }
            startActivity(chooser)
        } else {
            val browse = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).putExtra(DocumentsContract.EXTRA_INITIAL_URI, uri)
            try { startActivity(browse) }
            catch (_: ActivityNotFoundException) { error("未找到可打开目录的文件管理器") }
        }
    }

    private fun openTerrariaStore() {
        val listing = "details?id=${MobileTerrariaChannel.GOOGLE_PLAY.packageName}"
        val market = Intent(Intent.ACTION_VIEW, Uri.parse("market://$listing"))
            .setPackage("com.android.vending")
        try {
            startActivity(market)
        } catch (_: ActivityNotFoundException) {
            openExternal("https://play.google.com/store/apps/$listing")
        } catch (_: SecurityException) {
            openExternal("https://play.google.com/store/apps/$listing")
        }
    }

    private fun openExternal(address: String) {
        val uri = Uri.parse(address)
        require(uri.scheme == "https" && !uri.host.isNullOrBlank()) { "只能打开 HTTPS 网页" }
        startActivity(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE))
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == FILE_ACCESS) refreshFileAccess()
    }

    private fun requestFileAccess() {
        if (gameStorage.granted) return
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
            } catch (_: ActivityNotFoundException) {
                startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
        } else {
            requestPermissions(
                arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE),
                FILE_ACCESS,
            )
        }
    }

    private fun refreshFileAccess() {
        val granted = gameStorage.granted
        val changed = granted != hadFileAccess
        hadFileAccess = granted
        if (changed) controller.request("refresh", JSONObject()) {}
    }

    @Deprecated("GOG authorization Activity callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == VIDEO_CHOOSER) {
            val id = wallpaperRequestId ?: return
            val uri = data?.data ?: data?.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
            if (resultCode != RESULT_OK || uri == null) {
                wallpaperRequestId = null
                respond(id, Result.success(false))
            } else wallpaperWorker.execute {
                val result = runCatching { wallpaper.importDocument(uri); true }
                runOnUiThread { wallpaperRequestId = null; respond(id, result) }
            }
            return
        }
        if (requestCode == GOG_LOGIN) {
            val id = gogRequestId
            gogRequestId = null
            if (id != null) {
                val code = data?.getStringExtra("code")
                if (resultCode != RESULT_OK || code == null) respond(id, Result.success(false))
                else
                    controller.request("store.gog.login", JSONObject().put("code", code)) {
                        respond(id, it)
                    }
            }
            return
        }
    }

    companion object {
        private const val GOG_LOGIN = 103
        private const val FILE_ACCESS = 104
        private const val VIDEO_CHOOSER = 108
    }
}
