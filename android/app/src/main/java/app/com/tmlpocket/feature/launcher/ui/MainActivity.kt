package app.com.tmlpocket.feature.launcher.ui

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
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import app.com.tmlpocket.feature.settings.SettingsTransfer
import app.com.tmlpocket.feature.renderers.Fna3dVersion
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.ComposeView
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import app.com.tmlpocket.BuildConfig
import app.com.tmlpocket.R
import app.com.tmlpocket.feature.files.FileBrowserAccess
import app.com.tmlpocket.feature.game.GameActivity
import app.com.tmlpocket.feature.game.GameCrashReports
import app.com.tmlpocket.feature.game.GameHostActivity
import app.com.tmlpocket.feature.game.GameLayoutEditor
import app.com.tmlpocket.feature.installation.domain.MobileTerrariaChannel
import app.com.tmlpocket.feature.installation.platform.GameStorage
import app.com.tmlpocket.feature.launcher.InstalledModTranslator
import app.com.tmlpocket.feature.launcher.LauncherController
import app.com.tmlpocket.feature.launcher.LauncherDiagnostics
import app.com.tmlpocket.feature.launcher.LoadingArtwork
import app.com.tmlpocket.feature.launcher.LoadingAudio
import app.com.tmlpocket.feature.launcher.LoadingMusicPlayer
import app.com.tmlpocket.feature.launcher.actions.handleCatalogAction
import app.com.tmlpocket.feature.launcher.actions.handleDownloadAction
import app.com.tmlpocket.feature.launcher.actions.handleHomeAction
import app.com.tmlpocket.feature.launcher.actions.handleLibraryFileAction
import app.com.tmlpocket.feature.launcher.actions.handleModAction
import app.com.tmlpocket.feature.launcher.actions.handleNavigationAction
import app.com.tmlpocket.feature.launcher.actions.handlePreferenceAction
import app.com.tmlpocket.feature.launcher.actions.handleRenderingAction
import app.com.tmlpocket.feature.launcher.actions.handleStoreAction
import app.com.tmlpocket.feature.launcher.actions.handleUtilityAction
import app.com.tmlpocket.feature.launcher.actions.handleWorkshopAction
import app.com.tmlpocket.feature.mods.ModRepository.Companion.strings
import app.com.tmlpocket.feature.releases.LauncherRelease
import app.com.tmlpocket.feature.settings.LauncherSettings
import app.com.tmlpocket.feature.settings.hideSystemMousePointer
import app.com.tmlpocket.feature.stores.GogLoginActivity
import dev.tmod.studio.StudioActivity
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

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

private const val WORKSHOP_ACTION = "app.com.tmlpocket.WORKSHOP"

class MainActivity : ComponentActivity() {
    private lateinit var session: LauncherSession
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
    private var launchMusicPlayer: LoadingMusicPlayer? = null
    private val crashWorker = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val updateWorker = java.util.concurrent.Executors.newSingleThreadExecutor()
    private var crashCheckPending = false
    private var pendingCrash by mutableStateOf<GameCrashReports.Report?>(null)
    private var noticeAccepted by mutableStateOf(false)
    private var rustOwnsScreen by mutableStateOf(false)
    private var modTranslations by mutableStateOf(TranslationResult())
    private var rustView: RustLauncherView? = null
    private var composeView: ComposeView? = null
    private lateinit var rustLib: RustLibraryState
    private lateinit var rustCfg: RustSettingsState
    private lateinit var rustStore: RustStoreState
    private var gogBrowser: android.webkit.WebView? = null
    private var gogTimeout: kotlinx.coroutines.Job? = null
    private var gogKeyboardTop by androidx.compose.runtime.mutableIntStateOf(0)
    private var activeSearchKey by mutableStateOf("")
    private var inlineSearchEdit: EditText? = null
    private var inlineSearchSyncing = false
    private var inlineSearchOpenedAtMs = 0L
    private var inlineSearchOnChange: ((String) -> Unit)? = null
    private var inlineSearchOnSubmit: (() -> Unit)? = null
    private var workshopSearchDebounceJob: Job? = null
    private var saveImportTarget: Pair<String, String>? = null
    private val savePicker = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val target = saveImportTarget
        saveImportTarget = null
        if (target != null && uris.isNotEmpty() && ::rustLib.isInitialized && target == rustLib.saves.target) {
            rustLib.saves.run(ui, "import", uris = uris)
        }
    }
    private val saveTreePicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val target = saveImportTarget
        saveImportTarget = null
        if (target != null && uri != null && ::rustLib.isInitialized && target == rustLib.saves.target) {
            rustLib.saves.run(ui, "import", tree = uri)
        }
    }
    private val modProjectTreePicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null && ::rustStore.isInitialized) rustStore.importModProjectTree(ui, uri)
    }
    private val studioLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (::rustStore.isInitialized && ui.page == "mod-projects") rustStore.reloadModProjects(ui)
    }
    private val loadingAnimPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && ::rustCfg.isInitialized) importLoadingArtworkFromRust(uri, background = false)
    }
    private val loadingBgPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && ::rustCfg.isInitialized) importLoadingArtworkFromRust(uri, background = true)
    }
    private val wallpaperImagePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importWallpaperImageFromRust(uri)
    }
    private val pendingSettingsExport = SettingsTransfer.PendingExport()
    private var settingsTransferBusy = false
    private val settingsExportCreator = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri == null) pendingSettingsExport.json = null
        else writeSettingsExportFromRust(uri)
    }
    private val settingsImportPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importSettingsPresetFromRust(uri)
    }
    private val launcherIconPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            ui.run {
                try {
                    withContext(Dispatchers.IO) {
                        app.com.tmlpocket.feature.settings.LauncherAppIcon.importCustom(this@MainActivity, uri)
                    }
                    ui.launcherIconVersion++
                } catch (e: app.com.tmlpocket.feature.settings.LauncherAppIcon.InvalidFile) {
                    ui.notify(ui.t(e.messageKey))
                } catch (_: Exception) {
                    ui.notify(ui.t("Failed to import icon file"))
                }
            }
        }
    }
    private val launcherFontPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            ui.run {
                try {
                    withContext(Dispatchers.IO) {
                        app.com.tmlpocket.feature.launcher.LauncherFont.import(this@MainActivity, uri)
                    }
                    ui.launcherFontVersion++
                    ui.save("launcherFont", "custom")
                } catch (e: app.com.tmlpocket.feature.launcher.LauncherFont.InvalidFile) {
                    ui.notify(ui.t(e.messageKey))
                } catch (_: Exception) {
                    ui.notify(ui.t("Failed to import font file"))
                }
            }
        }
    }
    private val rustBackCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            if (activeSearchKey.isNotEmpty()) {
                closeInlineSearch()
                return
            }
            rustView?.dispatchBack()
        }
    }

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
                .setTitle("The last launch ended unexpectedly")
                .setMessage(previous.lineSequence().take(16).joinToString("\n"))
                .setPositiveButton(android.R.string.ok, null).show()
        }
        Log.i("tMLPocketLauncher", "Launcher created; version=${BuildConfig.VERSION_NAME}; pid=${android.os.Process.myPid()}")
        session = LauncherSession.acquire(applicationContext)
        controller = session.controller
        InstalledModTranslator.get(this).bind(controller)
        hadFileAccess = gameStorage.granted
        applyOrientation()
        noticeAccepted = controller.settings.hasAcceptedNotice()
        ui = LauncherUi(this, session, ::request)
        rustLib = RustLibraryState(this, lifecycleScope) { tid, w, h, rgba ->
            rustView?.uploadThumb(tid, w, h, rgba)
        }
        rustCfg = RustSettingsState(this, lifecycleScope) { tid, w, h, rgba ->
            rustView?.uploadThumb(tid, w, h, rgba)
        }
        rustStore = RustStoreState(this, lifecycleScope) { tid, w, h, rgba ->
            rustView?.uploadThumb(tid, w, h, rgba)
        }
        pendingSettingsExport.json = savedInstanceState?.getString(SETTINGS_EXPORT_JSON)
        savedInstanceState?.getStringArrayList("pages")?.filter { it in destinations }?.forEach(ui::navigate)
        if (intent.action == WORKSHOP_ACTION) enterWorkshop(intent, savedInstanceState == null)
        onBackPressedDispatcher.addCallback(this, rustBackCallback)
        val root = FrameLayout(this)
        val lp = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        if (RustUiBridge.isLoaded) {
            val rv = RustLauncherView(this, ::handleRustUiAction, ::onWallpaperFailure) {
                if (::rustLib.isInitialized) rustLib.resetThumbCache()
                if (::rustCfg.isInitialized) {
                    rustCfg.resetThumbCache()
                    if (ui.page == "controls") rustCfg.onPageVisible("controls", ui)
                }
                if (::rustStore.isInitialized) rustStore.resetThumbCache()
            }
            rustView = rv
            root.addView(rv, lp)
        }
        val cv = ComposeView(this).apply {
            setContent {
                val translations = if (rustOwnsScreen && noticeAccepted && !ui.runtimeDownloadScreenVisible &&
                    !rustCfg.updateDownloadActive && rustCfg.translationPackage.activeFor(ui.language)) {
                    rememberRustPageTranslations(ui, rustLib, rustStore, rustCfg.translationWindow)
                } else TranslationResult()
                val page = ui.page
                val original = rustCfg.translationPage == page && rustCfg.translationOriginal && rustCfg.translationPackage.activeFor(ui.language)
                androidx.compose.runtime.SideEffect {
                    if (rustCfg.translationPage != page || !rustCfg.translationPackage.enabled) rustCfg.translationOriginal = false
                    rustCfg.translationPage = page
                    rustCfg.translationLabel = translations.label(original)
                    modTranslations = if (original) TranslationResult() else translations
                }
                LauncherApp(ui, noticeAccepted, pendingCrash, rustOwnsScreen, rustLib, rustCfg, rustStore)
            }
        }
        composeView = cv
        root.addView(cv, lp)
        val playIntro = savedInstanceState == null && intent.action == Intent.ACTION_MAIN &&
            ui.preferences.optBoolean("launcherIntro", true)
        var startAngle by mutableStateOf(0f)
        if (Build.VERSION.SDK_INT >= 31) {
            splashScreen.setOnExitAnimationListener { splash ->
                if (!playIntro) {
                    splash.remove()
                    return@setOnExitAnimationListener
                }
                // Match the five linear turns in launch_intro_turn before removing the system layer.
                val start = splash.iconAnimationStart
                val duration = splash.iconAnimationDuration?.toMillis() ?: 0L
                if (start != null && duration > 0L) {
                    val elapsed = java.time.Duration.between(start, java.time.Instant.now()).toMillis()
                    startAngle = (elapsed.coerceIn(0L, duration) * 1800f / duration) % 360f
                }
                splash.remove()
            }
        }
        // Keep Rust rendering underneath the one-shot splash, including during its fade.
        if (playIntro) {
            val intro = ComposeView(this)
            intro.setContent {
                LauncherIntro(true, startAngle) { visible ->
                    if (!visible) androidx.compose.runtime.LaunchedEffect(Unit) {
                        intro.post { root.removeView(intro) }
                    }
                }
            }
            root.addView(intro, lp)
        }
        val searchEdit = EditText(this).apply {
            alpha = 0f
            isSaveEnabled = false
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            background = null
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_SEARCH or
                EditorInfo.IME_FLAG_NO_EXTRACT_UI or
                EditorInfo.IME_FLAG_NO_FULLSCREEN
            isFocusable = true
            isFocusableInTouchMode = true
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    if (inlineSearchSyncing || activeSearchKey.isEmpty()) return
                    inlineSearchOnChange?.invoke(s?.toString().orEmpty())
                }
            })
            setOnEditorActionListener { _, actionId, event ->
                val isEnter = event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
                if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE ||
                    actionId == EditorInfo.IME_ACTION_NEXT || isEnter) {
                    val key = activeSearchKey
                    inlineSearchOnSubmit?.invoke()
                    if (key == activeSearchKey) closeInlineSearch()
                    true
                } else {
                    false
                }
            }
        }
        inlineSearchEdit = searchEdit
        root.addView(searchEdit, FrameLayout.LayoutParams(1, 1))
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val imeVisible = insets.isVisible(WindowInsetsCompat.Type.ime())
            if (::rustStore.isInitialized) {
                gogKeyboardTop = if (imeVisible && ui.page == "gog")
                    (v.rootView.height - insets.getInsets(WindowInsetsCompat.Type.ime()).bottom).coerceAtLeast(0)
                else 0
                rustStore.steamImeBottom = if (imeVisible && activeSearchKey.startsWith("steam.")) {
                    (v.rootView.height - insets.getInsets(WindowInsetsCompat.Type.ime()).bottom).coerceAtLeast(0)
                } else 0
            }
            if (!imeVisible && activeSearchKey.isNotEmpty() &&
                SystemClock.uptimeMillis() - inlineSearchOpenedAtMs > 550L
            ) {
                closeInlineSearch(hideIme = false)
            }
            ViewCompat.onApplyWindowInsets(v, insets)
        }
        setContentView(root)
        startRustUiSync()
        bindGogBrowser(root)
        enterImmersiveMode()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == WORKSHOP_ACTION) enterWorkshop(intent, true)
    }

    private fun enterWorkshop(request: Intent, openMods: Boolean) {
        setIntent(request)
        if (openMods) ui.navigate("manage")
        var returnRequested = false
        ui.returnToGame = returnToGame@{
            // Both the toolbar and Android Back can arrive before the ordered broadcast replies.
            if (returnRequested) return@returnToGame
            returnRequested = true
            val rejoin = Intent(GameHostActivity.EDITOR_REJOIN).setPackage(packageName)
                .addFlags(Intent.FLAG_RECEIVER_REGISTERED_ONLY or Intent.FLAG_RECEIVER_FOREGROUND)
                .putExtra("instance", ui.state.optString("activeInstance"))
            sendOrderedBroadcast(rejoin, null, object : BroadcastReceiver() {
                @Suppress("DEPRECATION")
                override fun onReceive(context: Context, intent: Intent) {
                    if (isDestroyed || isFinishing) return
                    val game = getResultExtras(false)?.getParcelable<Intent>("game")
                    if (resultCode == RESULT_OK && game != null) startActivity(game)
                    else ui.notify("The game has exited. Try again.")
                    ui.returnToGame = null
                    setIntent(Intent(this@MainActivity, MainActivity::class.java))
                }
            }, null, RESULT_CANCELED, null, null)

        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putStringArrayList("pages", ArrayList(ui.pages))
        pendingSettingsExport.forSavedState()?.let { outState.putString(SETTINGS_EXPORT_JSON, it) }
    }

    private fun startLaunchMusicIfNeeded() {
        if (launchMusicPlayer != null) return
        val prefs = controller.settings.read()
        val bgVideoAudio = prefs.optBoolean("loadingBackgroundVideoAudio", false) &&
            LoadingArtwork.isCustomVideo(this, background = true)
        if (bgVideoAudio) return
        val vol = prefs.optInt("loadingMusicVolume", 75).coerceIn(0, 100) / 100f
        if (vol > 0.001f && LoadingAudio.custom(this).isFile) {
            launchMusicPlayer = LoadingMusicPlayer(this, vol)
        }
    }

    private fun fadeOutLaunchMusic(fast: Boolean) {
        val current = launchMusicPlayer ?: return
        launchMusicPlayer = null
        current.fadeOutAndRelease(if (fast) 140L else 360L)
    }

    private fun stopLaunchMusicNow() {
        launchMusicPlayer?.releaseNow()
        launchMusicPlayer = null
    }

    override fun onStart() {
        super.onStart()
        if (::ui.isInitialized) {
            session.attach(ui)
            if (ui.launching) launchMusicPlayer?.resume()
        }
    }

    override fun onResume() {
        InstalledModTranslator.get(this).setForeground(true)
        super.onResume()
        enterImmersiveMode()
        rustView?.renderState?.resumed = true
        if (noticeAccepted) {
            resumeLauncher()
            if (::rustCfg.isInitialized) {
                val pendingApk = rustCfg.pendingInstallApk
                if (pendingApk != null && pendingApk.isFile &&
                    (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || packageManager.canRequestPackageInstalls())
                ) {
                    installDownloadedLauncherApk(pendingApk)
                }
            }
            if (::rustLib.isInitialized && ui.page in RustUiBridge.supportedPages) {
                if (ui.page == "games") rustLib.refreshPeInspection(ui)
                rustLib.onPageVisible(ui.page, ui)
                if (::rustCfg.isInitialized) {
                    if (ui.page == "controls") rustCfg.loadControlPacks(ui)
                    rustCfg.onPageVisible(ui.page, ui)
                }
                if (::rustStore.isInitialized) {
                    rustStore.onPageVisible(ui.page, ui)
                }
            }
        }
    }

    override fun onPause() {
        InstalledModTranslator.get(this).setForeground(false)
        rustView?.renderState?.resumed = false
        if (::rustStore.isInitialized) {
            if (activeSearchKey.startsWith("steam.")) closeInlineSearch()
            rustStore.steamPassword = ""
            rustStore.steamCode = ""
            rustStore.stopStatusPolling()
        }
        super.onPause()
    }

    private fun startRustUiSync() {
        if (!RustUiBridge.isLoaded) return
        lifecycleScope.launch {
            // Replacing the file while already in video mode must also refresh the decoder.
            snapshotFlow {
                Triple(noticeAccepted && ui.preferences.optString("background") == "video",
                    ui.wallpaperVersion, ui.preferences.optBoolean("wallpaperVideoAudio", false))
            }.collectLatest { (enabled, _, audio) ->
                val file = if (enabled) withContext(Dispatchers.IO) { wallpaper.currentFile() } else null
                rustView?.setWallpaper(file, audio)
                if (enabled && file == null && !rustCfg.wallpaperVideoBusy)
                    ui.notify("Background video not found. Select it again.")
            }
        }
        lifecycleScope.launch {
            snapshotFlow { ui.page to rustStore.storeStatus?.optJSONObject("steam")?.optString("phase") }
                .distinctUntilChanged().collect { (page, phase) ->
                    if (activeSearchKey.startsWith("steam.")) closeInlineSearch()
                    if (page != "steam" || phase == "ready") rustStore.clearSteamInput()
                    else {
                        rustStore.steamCode = ""
                        if (phase in setOf("email", "device", "confirmation")) rustStore.steamPassword = ""
                    }
                }
        }
        lifecycleScope.launch {
            snapshotFlow {
                val st = ui.state
                listOf(
                    noticeAccepted,
                    ui.page,
                    ui.gameTab,
                    ui.settingSection,
                    st.optString("activeInstance"),
                    st.optLong("packageRevision"),
                    ui.language,
                    st.optBoolean("gameRunning"),
                    ui.preferences.optString("controlTextureSource", "drawn"),
                    st.optJSONArray("installedTerraria").objects().any { it.optBoolean("hasPeTextures") },
                    st.optBoolean("storageGranted"),
                    rustLib.gamesCatalogExpanded,
                    if (ui.page == "manage") modCheckKey(st) else st.optJSONArray("mods")?.length() ?: 0,
                    ui.guidedSetupStage,
                    st.optString("appVersion"),
                )
            }.distinctUntilChanged().collect {
                if (activeSearchKey.isNotEmpty()) closeInlineSearch()
                if (!noticeAccepted) return@collect
                if (ui.state.libraryString("appVersion").isNotEmpty()) {
                    rustCfg.checkLauncherUpdateOnStartup(ui)
                }
                if (ui.guidedSetupStage == GuidedSetupStage.ChooseTml && ui.page == "versions") {
                    rustLib.catalogChannel = "stable"
                    rustLib.catalogSort = "latest"
                    rustLib.catalogQuery = ""
                }
                if (ui.page == "games") rustLib.refreshPeInspection(ui)
                if (ui.page in RustUiBridge.supportedPages) {
                    rustLib.onPageVisible(ui.page, ui)
                    rustCfg.onPageVisible(ui.page, ui)
                    rustStore.onPageVisible(ui.page, ui)
                }
            }
        }
        lifecycleScope.launch {
            snapshotFlow {
                // Observe thumbnail uploads, download queue changes & loading artwork version bumps so Rust redraws immediately.
                rustLib.thumbRevision
                rustCfg.thumbRevision
                rustStore.thumbRevision
                ui.launcherIconVersion
                ui.launcherFontVersion
                ui.loadingArtworkVersion
                ui.loadingBackgroundVersion
                ui.wallpaperVersion
                ui.history.size
                ui.storeDownloads?.tasks?.toList()
                ui.storeDownloads?.simultaneousDownloads
                ui.storeDownloads?.installed?.toList()
                ui.returnToGame
                activeSearchKey
                rustCfg.updateDownloadActive
                rustCfg.updateDownloadProgress
                rustCfg.updateDownloadStatus
                rustCfg.updateDownloadDetail
                rustCfg.pendingInstallApk
                val owns = !(ui.launching && ui.launchError.isEmpty()) &&
                    !ui.rustOverlayCustomize &&
                    !rustLib.hasComposeOverlay &&
                    !rustCfg.hasComposeOverlay &&
                    !rustStore.hasComposeOverlay &&
                    (!noticeAccepted || ui.runtimeDownloadScreenVisible || rustCfg.updateDownloadActive || ui.page in RustUiBridge.supportedPages)
                val bytes = if (owns) {
                    RustUiBridge.packState(
                        context = this@MainActivity,
                        ui = ui,
                        lib = rustLib,
                        cfg = rustCfg,
                        store = rustStore,
                        noticeAccepted = noticeAccepted,
                        pendingCrash = pendingCrash,
                        systemDark = systemDark(),
                        activeDownloadsCount = ui.activeStoreDownloadCount,
                        localModal = ui.rustLocalModal,
                        activeSearchKey = activeSearchKey,
                        translations = if (rustCfg.translationPackage.activeFor(ui.language)) modTranslations else TranslationResult(),
                    )
                } else {
                    null
                }
                owns to bytes
            }.collect { (owns, bytes) ->
                rustOwnsScreen = owns
                rustBackCallback.isEnabled = owns
                composeView?.visibility = if (owns) View.GONE else View.VISIBLE
                if (owns && bytes != null) {
                    rustView?.updateState(bytes, ui.preferences.optString("launcherFont", "system"),
                        ui.launcherFontVersion, ui.launcherIconVersion)
                }
                rustView?.renderState?.ownsScreen = owns
            }
        }
    }

    private fun releaseGogBrowser() {
        gogTimeout?.cancel()
        gogBrowser?.let {
            gogBrowser = null
            (it.parent as? FrameLayout)?.removeView(it)
            it.webViewClient = android.webkit.WebViewClient()
            it.stopLoading()
            it.destroy()
        }
    }

    private fun bindGogBrowser(root: FrameLayout) {
        lifecycleScope.launch {
            var active: android.net.Uri? = null
            snapshotFlow {
                val address = rustStore.gogAddress.takeIf { ui.page == "gog" }
                val visible = rustOwnsScreen && ui.rustLocalModal.isNullOrEmpty()
                Triple(address, rustStore.gogPanel.takeIf { visible }, gogKeyboardTop)
            }.collect { (address, panel, keyboardTop) ->
                if (active != address) {
                    releaseGogBrowser()
                    active = address
                }
                if (address == null || panel == null) {
                    gogBrowser?.visibility = View.GONE
                    return@collect
                }
                val top = panel.top
                val bottom = if (keyboardTop > top) minOf(keyboardTop, panel.bottom) else panel.bottom
                val bounds = FrameLayout.LayoutParams(panel.width(), (bottom - top).coerceAtLeast(1)).apply {
                    leftMargin = panel.left
                    topMargin = top
                }
                if (gogBrowser == null) {
                    fun current() = ui.page == "gog" && rustStore.gogAddress == address && !isDestroyed
                    fun failed() { if (current()) rustStore.failGogLogin() }
                    fun started(host: String) {
                        if (!current()) return
                        rustStore.gogWebLoading = true
                        rustStore.gogDomain = host.takeUnless { it == "login.gog.com" || it == "auth.gog.com" }.orEmpty()
                        gogTimeout?.cancel()
                        gogTimeout = lifecycleScope.launch { kotlinx.coroutines.delay(60_000); failed() }
                    }
                    started("auth.gog.com")
                    val browser = try {
                        app.com.tmlpocket.feature.stores.createGogWebView(
                            this@MainActivity, address, gogColors, ui.language,
                            cancel = { if (current()) ui.back() }, fail = ::failed,
                            complete = { if (current()) rustStore.exchangeGogCode(ui, it) },
                            started = ::started,
                            loaded = {
                                if (current()) {
                                    gogTimeout?.cancel()
                                    rustStore.gogWebLoading = false
                                }
                            },
                        )
                    } catch (_: Exception) {
                        failed()
                        return@collect
                    }
                    // Match the Rust frame's 16 dp outer corners. Extend the outline
                    // across the shared edge so the seam against the artwork stays square.
                    browser.outlineProvider = object : android.view.ViewOutlineProvider() {
                        override fun getOutline(view: View, outline: android.graphics.Outline) {
                            val radius = 16f * view.resources.displayMetrics.density
                            val extend = kotlin.math.ceil(radius).toInt()
                            val stacked = view.resources.configuration.screenWidthDp <= 560
                            outline.setRoundRect(
                                if (stacked) 0 else -extend, if (stacked) -extend else 0,
                                view.width, view.height, radius,
                            )
                        }
                    }
                    browser.clipToOutline = true
                    gogBrowser = browser
                    root.addView(browser, root.indexOfChild(composeView), bounds)
                } else {
                    gogBrowser?.layoutParams = bounds
                    gogBrowser?.invalidateOutline()
                    gogBrowser?.visibility = View.VISIBLE
                }
            }
        }
    }

    private fun showNativeTextPrompt(
        title: String,
        initial: String,
        hint: String,
        allowClear: Boolean,
        multiline: Boolean = false,
        numeric: Boolean = false,
        onSubmit: (String) -> Unit,
    ) {
        val padH = (22 * resources.displayMetrics.density).toInt()
        val padV = (10 * resources.displayMetrics.density).toInt()
        val container = FrameLayout(this).apply { setPadding(padH, padV, padH, 0) }
        val input = EditText(this).apply {
            if (multiline) {
                isSingleLine = false
                minLines = 4
                maxLines = 8
            } else {
                setSingleLine(true)
            }
            if (numeric) inputType = InputType.TYPE_CLASS_NUMBER
            this.hint = hint
            setText(initial)
            setSelection(initial.length)
        }
        container.addView(input, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val builder = android.app.AlertDialog.Builder(this)
            .setTitle(title)
            .setView(container)
            .setPositiveButton(ui.t("OK")) { _, _ -> onSubmit(input.text?.toString().orEmpty()) }
            .setNegativeButton(ui.t("Cancel"), null)
        if (allowClear && initial.isNotEmpty()) {
            builder.setNeutralButton(ui.t("Empty")) { _, _ -> onSubmit("") }
        }
        builder.show()
    }

    private fun showNativeSingleChoice(
        title: String,
        labels: List<String>,
        selectedIndex: Int,
        onSelect: (Int) -> Unit,
    ) {
        android.app.AlertDialog.Builder(this)
            .setTitle(title)
            .setSingleChoiceItems(labels.toTypedArray(), selectedIndex) { dlg, which ->
                dlg.dismiss()
                onSelect(which)
            }
            .setNegativeButton(ui.t("Cancel"), null)
            .show()
    }

    private fun focusSteamField(field: String) {
        if (ui.page != "steam" || rustStore.steamPending) return
        when (field) {
            "steam.user" -> openInlineSearch(field, rustStore.steamUsername, { rustStore.steamUsername = it }) {
                focusSteamField("steam.password")
            }
            "steam.password" -> openInlineSearch(field, rustStore.steamPassword, { rustStore.steamPassword = it }) {
                rustStore.submitSteam(ui, guard = false)
            }
            "steam.guard" -> openInlineSearch(field, rustStore.steamCode, { rustStore.steamCode = it }) {
                rustStore.submitSteam(ui, guard = true)
            }
        }
    }

    private fun importLoadingArtworkFromRust(uri: Uri, background: Boolean) {
        rustCfg.loadingArtworkBusy = true
        ui.run {
            try {
                withContext(Dispatchers.IO) { LoadingArtwork.import(this@MainActivity, uri, background) }
                if (!background && !ui.preferences.optBoolean("loadingAnimationEnabled", true)) {
                    ui.request("settings.save", params("preferences" to params("loadingAnimationEnabled" to true)))
                }
                if (background) ui.loadingBackgroundVersion++ else ui.loadingArtworkVersion++
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: LoadingArtwork.InvalidFile) {
                ui.notify(ui.t(error.messageKey))
            } catch (_: Exception) {
                ui.notify(ui.t(if (background) "Could not save the loading background" else "Could not save the loading animation"))
            } finally {
                rustCfg.loadingArtworkBusy = false
            }
        }
    }

    private fun importWallpaperImageFromRust(uri: Uri) {
        val files = getSharedPreferences("launcher-wallpaper", Context.MODE_PRIVATE)
        ui.run {
            runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            val previous = files.getString("image", null)
            files.edit().putString("image", uri.toString()).apply()
            ui.wallpaperVersion++
            ui.save("background", "custom")
            if (previous != null && previous != uri.toString()) {
                runCatching { contentResolver.releasePersistableUriPermission(Uri.parse(previous), Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            }
        }
    }

    private fun onWallpaperFailure(file: File) {
        if (!isDestroyed && !isFinishing && ui.preferences.optString("background") == "video" &&
            wallpaper.currentFile() == file) {
            ui.notify("Cannot play the background video. Try another video or an H.264 MP4 file.")
        }
    }

    private fun changeWallpaperVideoFromRust(remove: Boolean) {
        if (rustCfg.wallpaperVideoBusy) return
        rustCfg.wallpaperVideoBusy = true
        ui.run {
            try {
                if (remove) {
                    ui.request("wallpaper.removeVideo")
                    // The mode change stops playback. Don't reload the just-deleted file.
                    ui.request("settings.save", params("preferences" to params("background" to "none")))
                } else if (ui.request("wallpaper.pickVideo") == true) {
                    ui.wallpaperVersion++
                    ui.request("settings.save", params("preferences" to params("background" to "video")))
                }
            } finally {
                rustCfg.wallpaperVideoBusy = false
            }
        }
    }

    private fun exportSettingsPresetFromRust() {
        if (settingsTransferBusy || pendingSettingsExport.json != null) return
        settingsTransferBusy = true
        ui.run {
            try {
                val res = ui.request("settings.exportPreset") as JSONObject
                pendingSettingsExport.json = res.getString("json")
                val fileName = res.optString("fileName").ifBlank { "tml-settings.json" }
                settingsExportCreator.launch(fileName)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                pendingSettingsExport.json = null
                ui.notify(error.localizedMessage ?: "Failed to export settings preset.")
            } finally {
                settingsTransferBusy = false
            }
        }
    }

    private fun launchSettingsImportPickerFromRust() {
        if (settingsTransferBusy || pendingSettingsExport.json != null || ui.state.optBoolean("busy")) return
        try {
            settingsImportPicker.launch(arrayOf("application/json", "text/plain", "*/*"))
        } catch (error: Exception) {
            ui.notify(error.localizedMessage ?: "Failed to import settings preset.")
        }
    }

    private fun writeSettingsExportFromRust(uri: Uri) {
        if (settingsTransferBusy) {
            pendingSettingsExport.json = null
            ui.notify("Failed to export settings preset.")
            return
        }
        settingsTransferBusy = true
        ui.run {
            try {
                val payload = pendingSettingsExport.consume {
                    (ui.request("settings.exportPreset") as JSONObject).getString("json")
                }
                withContext(Dispatchers.IO) {
                    contentResolver.openOutputStream(uri, "wt")?.use { out ->
                        out.write(payload.toByteArray(Charsets.UTF_8))
                        out.flush()
                    } ?: error("Could not write to the selected file.")
                }
                ui.notify("Settings preset exported.")
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                ui.notify(error.localizedMessage ?: "Failed to export settings preset.")
            } finally {
                settingsTransferBusy = false
            }
        }
    }

    private fun importSettingsPresetFromRust(uri: Uri) {
        if (settingsTransferBusy) return
        settingsTransferBusy = true
        ui.run {
            try {
                val text = withContext(Dispatchers.IO) {
                    contentResolver.openInputStream(uri)?.use { input ->
                        val buf = java.io.ByteArrayOutputStream()
                        val chunk = ByteArray(8192)
                        var total = 0
                        while (true) {
                            val n = input.read(chunk)
                            if (n <= 0) break
                            total += n
                            require(total <= SettingsTransfer.MAX_IMPORT_BYTES) { "Settings file is too large." }
                            buf.write(chunk, 0, n)
                        }
                        buf.toString("UTF-8")
                    } ?: error("Could not read the selected file.")
                }
                val res = ui.request("settings.importPreset", params("json" to text)) as JSONObject
                val tier = res.optString("tier", "custom")
                val tierLabel = when (tier) {
                    "low" -> ui.t("Low-End")
                    "mid" -> ui.t("Mid-End")
                    "high" -> ui.t("High-End")
                    "flagship" -> ui.t("Flagship")
                    "ultra" -> ui.t("Ultra")
                    else -> ui.t("Custom configuration")
                }
                val pendingRenderer = res.optString("pendingRendererPlugin").trim()
                val pendingRendererId = res.optString("pendingRendererId").trim()
                val pendingRendererPkg = res.optString("pendingRendererPackage").trim()
                val pendingDotnet = res.optString("pendingDotnetRuntime").trim()
                val pendingComponent = res.optString("pendingComponentRuntime").trim()
                val missingRuntimes = res.optJSONArray("missingDotnetRuntimes")?.libraryStrings().orEmpty()
                val noteCount = res.optJSONArray("notes")?.length() ?: 0
                val hasDownloads = pendingRenderer.isNotEmpty() || missingRuntimes.isNotEmpty()
                val msg = when {
                    hasDownloads -> ui.t("Imported {tier} preset. Downloading missing components…").replace("{tier}", tierLabel)
                    noteCount > 0 -> ui.t("Imported {tier} preset. Unsupported options were adapted for this device.").replace("{tier}", tierLabel)
                    else -> ui.t("Imported {tier} preset. Takes effect on next game launch.").replace("{tier}", tierLabel)
                }
                ui.notify(msg)
                if (pendingRenderer.isNotEmpty()) {
                    val label = pendingRendererId.ifBlank { pendingRenderer }
                    try {
                        val dlRes = ui.request(
                            "renderers.download",
                            params(
                                "id" to pendingRendererId,
                                "packageName" to pendingRendererPkg,
                                "selectIdentity" to pendingRenderer,
                            ),
                        ) as JSONObject
                        if (dlRes.optString("selectedIdentity").isNotEmpty()) {
                            ui.notify(ui.t("Downloaded and enabled renderer: {name}").replace("{name}", label))
                        } else {
                            ui.notify(ui.t("Failed to download renderer {name}: {detail}").replace("{name}", label).replace("{detail}", ui.t("Matching renderer plugin not found")))
                        }
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        val detail = ui.t(error.localizedMessage ?: "Download failed")
                        ui.notify(ui.t("Failed to download renderer {name}: {detail}").replace("{name}", label).replace("{detail}", detail))
                    }
                }
                for (major in missingRuntimes) {
                    val op = if (major == "11") "runtime.download11" else "runtime.download10"
                    try {
                        ui.notify(ui.t("Downloading .NET {version} runtime…").replace("{version}", major))
                        ui.request(op, params("selectAfterInstall" to false))
                        val rtPatch = JSONObject()
                        if (pendingDotnet == major) rtPatch.put("dotnetRuntime", major)
                        if (pendingComponent == major) rtPatch.put("componentRuntime", major)
                        if (rtPatch.length() > 0) {
                            ui.request("settings.save", params("preferences" to rtPatch))
                        }
                        ui.notify(ui.t(".NET {version} runtime installed").replace("{version}", major))
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        val detail = ui.t(error.localizedMessage ?: "Download failed")
                        ui.notify(ui.t("Failed to download .NET {version}: {detail}").replace("{version}", major).replace("{detail}", detail))
                    }
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                ui.notify(error.localizedMessage ?: "Failed to import settings preset.")
            } finally {
                settingsTransferBusy = false
            }
        }
    }

    private fun copyDeviceSpecsFromRust() {
        val p = ui.preferences
        val deviceInfo = ui.state.optJSONObject("deviceInfo")
        val model = deviceInfo?.optString("model").orEmpty().ifBlank { "${Build.MANUFACTURER} ${Build.MODEL}".trim() }
        val soc = deviceInfo?.optString("soc").orEmpty()
        val gpu = deviceInfo?.optString("gpu").orEmpty()
        val cpuCores = deviceInfo?.optInt("cpuCores", Runtime.getRuntime().availableProcessors()) ?: Runtime.getRuntime().availableProcessors()
        val androidVer = deviceInfo?.optString("androidVersion").orEmpty().ifBlank { Build.VERSION.RELEASE.orEmpty() }
        val is64 = deviceInfo?.optBoolean("is64Bit", android.os.Process.is64Bit()) ?: android.os.Process.is64Bit()
        val totalRam = deviceInfo?.optInt("totalRamMiB", ui.state.optInt("deviceTotalRamMiB", 0)) ?: 0
        val availRam = deviceInfo?.optInt("availableRamMiB", 0) ?: 0
        val autoHeap = deviceInfo?.optInt("autoHeapLimitMiB", 0) ?: 0
        val savedHeap = p.optInt("managedHeapLimitMiB", 0)
        val curGc = p.optString("managedMemoryMode", "default")
        val enabledMods = ui.state.optJSONArray("mods").objects().filter { it.optBoolean("enabled") && !it.optBoolean("builtin") }
        val heavyNames = enabledMods.filter { it.optString("id").lowercase(Locale.ROOT) in heavyMods }
            .take(3).map { it.optString("title").ifBlank { it.optString("id") } }
        val mobilePerfOn = ui.state.optJSONArray("patches").objects().any { it.optString("id") == "mobile-perf" && it.optBoolean("enabled") }
        val recTier = deviceInfo?.optString("recommendedEngineTier").orEmpty().ifBlank { "mid" }
        val effectsTier = ui.state.optJSONObject("engineEffects")?.optString("tier").orEmpty().ifBlank { recTier }
        val resText = when {
            p.optBoolean("customResolutionEnabled") -> "${p.optInt("customResolutionWidth")}x${p.optInt("customResolutionHeight")}"
            p.optBoolean("fixed1080p") -> "2400x1080"
            else -> "${p.optInt("renderResolutionPercent", 100)}%"
        }
        val fpsCap = p.optInt("gameFrameRateCap", 60)
        val fpsText = if (fpsCap == 0) "unlimited" else "$fpsCap FPS"
        val rName = p.optString("rendererPlugin", "native")
        val dId = p.optString("vulkanDriver", "system")
        val dName = ui.state.optJSONArray("customVulkanDrivers").objects().find { it.optString("id") == dId }?.optString("name") ?: dId
        val vkSuffix = if (rName == "vulkan") " ($dName)" else ""
        fun fmtM(m: Int) = if (m >= 1024) String.format(Locale.ROOT, "%.1f GB", m / 1024.0) else "$m MB"
        val deviceLine = buildString {
            append(model)
            val arch = if (is64) "64-bit" else "32-bit"
            if (androidVer.isNotEmpty()) append(" · Android $androidVer ($arch)") else append(" ($arch)")
            if (soc.isNotEmpty()) append(" · $soc (${cpuCores}C)") else append(" · ${cpuCores}C")
            if (gpu.isNotEmpty()) append(" · $gpu")
        }
        val engineVer = Fna3dVersion.find(p.optString("fna3dVersion")) ?: Fna3dVersion.CURRENT
        val rendererOpts = ui.state.optJSONArray("renderers").objects()
        val isAngle = rendererOpts.any { it.optString("identity") == rName && it.optString("backend") == "angle" }
        val supportsAstc = rName == "native" || isAngle || (rName == "vulkan" && engineVer.supportsVulkanAstc)
        val astcEnabled = supportsAstc && p.optBoolean("textureMemorySaving", false)
        val report = buildString {
            appendLine("Device: $deviceLine")
            if (totalRam > 0) appendLine("RAM: ${fmtM(totalRam)} total (${fmtM(availRam)} free)")
            appendLine("Profile: ${p.optString("performanceProfile", "balanced")} | FPS Cap: $fpsText | ADPF: ${if (p.optBoolean("adpfEnabled", true)) "on" else "off"} | Swappy: ${if (p.optBoolean("swappyEnabled", true)) "on" else "off"} | FastLoad: ${if (p.optBoolean("modLoadFastPath", true)) "on" else "off"}")
            appendLine("Renderer: $rName$vkSuffix [sdl3] | Res: $resText | ASTC: ${if (astcEnabled) "on" else "off"} | HighHz: ${if (p.optBoolean("highRefreshRate", true)) "on" else "off"}")
            appendLine("Game Effects: ${if (mobilePerfOn) "on ($effectsTier)" else "off"} (recommended: $recTier)")
            appendLine("GC mode: $curGc | Heap limit: ${if (savedHeap > 0) "$savedHeap MiB" else "auto ($autoHeap MiB)"}")
            appendLine("Mods: ${enabledMods.size} enabled" + if (heavyNames.isNotEmpty()) " (heavy: ${heavyNames.joinToString(", ")})" else "")
        }.trim()
        getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("device-specs", report))
        ui.notify("Device specs copied")
    }

    private fun openInlineSearch(
        key: String,
        initial: String,
        onChange: (String) -> Unit,
        onSubmit: () -> Unit = {},
    ) {
        val edit = inlineSearchEdit ?: return
        activeSearchKey = key
        inlineSearchOnChange = onChange
        inlineSearchOnSubmit = onSubmit
        inlineSearchOpenedAtMs = SystemClock.uptimeMillis()
        inlineSearchSyncing = true
        val steam = key.startsWith("steam.")
        val limit = when (key) {
            "steam.user" -> 128
            "steam.password" -> 256
            "steam.guard" -> 10
            "saveName" -> if (ui.page == "players") 20 else 40
            else -> null
        }
        edit.filters = if (limit != null) arrayOf(android.text.InputFilter.LengthFilter(limit)) else emptyArray()
        edit.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
            if (key == "steam.password") InputType.TYPE_TEXT_VARIATION_PASSWORD else 0
        edit.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN or when {
            key == "steam.user" -> EditorInfo.IME_ACTION_NEXT
            steam -> EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            else -> EditorInfo.IME_ACTION_SEARCH
        }
        edit.setText(initial)
        edit.setSelection(edit.text?.length ?: 0)
        inlineSearchSyncing = false
        edit.requestFocus()
        getSystemService(InputMethodManager::class.java)?.restartInput(edit)
        edit.post {
            val ctrl = WindowInsetsControllerCompat(window, edit)
            ctrl.show(WindowInsetsCompat.Type.ime())
            getSystemService(InputMethodManager::class.java)
                ?.showSoftInput(edit, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun closeInlineSearch(hideIme: Boolean = true) {
        if (activeSearchKey.isEmpty() && !hideIme) return
        val steam = activeSearchKey.startsWith("steam.")
        activeSearchKey = ""
        if (steam) {
            rustStore.steamImeBottom = 0
            inlineSearchEdit?.text?.clear()
        }
        inlineSearchOnChange = null
        inlineSearchOnSubmit = null
        val edit = inlineSearchEdit
        if (edit != null) {
            if (hideIme) {
                WindowInsetsControllerCompat(window, edit).hide(WindowInsetsCompat.Type.ime())
                getSystemService(InputMethodManager::class.java)
                    ?.hideSoftInputFromWindow(edit.windowToken, 0)
            }
            edit.clearFocus()
        }
        rustView?.requestFocus()
        enterImmersiveMode()
    }

    private fun syncInlineSearchTextIfActive(key: String, value: String) {
        if (activeSearchKey != key) return
        val edit = inlineSearchEdit ?: return
        inlineSearchSyncing = true
        edit.setText(value)
        edit.setSelection(edit.text?.length ?: 0)
        inlineSearchSyncing = false
    }

    private fun handleRustUiAction(action: String) {
        if (activeSearchKey.isNotEmpty() &&
            !action.startsWith("translation.visible:") &&
            !action.startsWith("prompt:") &&
            !action.startsWith("search.clear:") &&
            action != "search.blur"
        ) {
            closeInlineSearch()
        }
        when {
            handleSearchAction(action) -> Unit
            handleNavigationAction(action, ui, rustLib) -> Unit
            handleSaveAction(action) -> Unit
            action == "top.importMenu" && ui.page in setOf("players", "worlds") -> handleRustUiAction("saves.import")
            action == "top.importMenu" -> rustLib.overlayImportMenu = true
            handleHomeAction(action, ui, rustCfg) -> Unit
            handleModalAction(action) -> Unit
            handleCatalogAction(action, ui, rustLib) -> Unit
            handleModAction(action, ui, rustLib) -> Unit
            handleLibraryFileAction(action, ui, rustLib) -> Unit
            handlePromptAction(action) -> Unit
            handlePreferenceAction(action, ui, rustCfg) -> Unit
            action == "settings.copyDeviceSpecs" -> copyDeviceSpecsFromRust()
            handleRenderingAction(action, ui, rustCfg) -> Unit
            handleAppearanceAction(action) -> Unit
            handleUtilityAction(action, ui, rustCfg) -> Unit
            action == "logs.copy" -> {
                if (rustCfg.logsRawText.isNotEmpty()) {
                    getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("launcher-logs", rustCfg.logsRawText))
                    ui.notify("Logs copied")
                }
            }
            handleAccountAction(action) -> Unit
            handleWorkshopAction(action, ui, rustLib, rustStore, ::showNativeSingleChoice) -> Unit
            handleStoreAction(action, ui, rustStore) -> Unit
            handleDownloadAction(action, ui, rustLib, lifecycleScope) -> Unit
        }
    }

    private fun handleSearchAction(action: String): Boolean {
        when {
            action == "search.blur" -> closeInlineSearch()
            action.startsWith("search.clear:") -> {
                val key = action.removePrefix("search.clear:")
                when (key) {
                    "settings" -> rustCfg.settingsQuery = ""
                    "catalog" -> rustLib.catalogQuery = ""
                    "mods" -> rustLib.modsQuery = ""
                    "packs" -> rustLib.packsQuery = ""
                    "textures" -> rustLib.texturesQuery = ""
                    "workshop" -> {
                        workshopSearchDebounceJob?.cancel()
                        rustStore.applyWorkshopSearch(ui, "") {}
                    }
                }
                syncInlineSearchTextIfActive(key, "")
            }
            else -> return false
        }
        return true
    }

    private fun handleSaveAction(action: String): Boolean {
        when {
            action == "prompt:saveName" -> {
                val saves = rustLib.saves
                if (saves.group == -1 && saves.detail != null) openInlineSearch("saveName", saves.draft, { saves.draft = it })
            }
            action.startsWith("saves.") -> {
                val saves = rustLib.saves
                if (saves.target != (ui.state.optString("activeInstance") to ui.page)) return true
                val entry = saves.entries.firstOrNull { it.optString("file") == action.substringAfter(':', "") }
                when (action.substringBefore(':')) {
                    "saves.import" -> saves.importMenu()
                    "saves.source" -> saves.importMenu(chooseSource = true)
                    "saves.files", "saves.folder" -> {
                        saves.closeDetails()
                        saveImportTarget = saves.target
                        if (action == "saves.folder") saveTreePicker.launch(null) else savePicker.launch(arrayOf("*/*"))
                    }
                    "saves.otherImport" -> {
                        val kind = action.substringAfter(':')
                        if (kind in setOf("mod", "texture", "pack")) {
                            saves.closeDetails()
                            rustLib.overlayImportKind = kind
                        }
                    }
                    "saves.refresh" -> saves.run(ui, "list")
                    "saves.close" -> saves.closeDetails()
                    "saves.confirm" -> {
                        val row = saves.detail ?: return true
                        if (saves.group == -1) saves.run(ui, "rename", row, saves.draft.trim())
                        else if (saves.group == -2 && !row.optBoolean("favorite")) saves.run(ui, "delete", row)
                    }
                    "saves.select" -> if (entry != null) saves.selected = entry.getString("file")
                    "saves.delete" -> if (entry != null) {
                        if (entry.optBoolean("favorite")) ui.notify(ui.t("Remove the save from favorites before deleting it."))
                        else saves.show(ui, entry, -2)
                    }
                    "saves.favorite" -> if (entry != null) saves.run(ui, "favorite", entry)
                    "saves.open" -> {
                        val index = action.substringAfter(':').substringBefore(':').toIntOrNull() ?: return true
                        val file = action.substringAfter(':').substringAfter(':')
                        val row = saves.entries.firstOrNull { it.optString("file") == file } ?: return true
                        saves.show(ui, row, index)
                    }
                    "saves.copy" -> if (entry != null) {
                        getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(ui.t("Seed"), entry.optString("seed")))
                        ui.notify(ui.t("Seed copied"))
                    }
                    "saves.rename" -> if (entry != null) saves.show(ui, entry, -1)
                }
            }
            else -> return false
        }
        return true
    }

    private fun handleModalAction(action: String): Boolean {
        when {
            action == "modal.dismiss" -> when {
                pendingCrash != null -> {
                    val crash = pendingCrash!!
                    ui.action("crashReport.dismiss", params("session" to crash.session))
                }
                ui.launchError.isNotEmpty() -> ui.finishLaunch()
                ui.showRuntimeSetupDialog -> ui.dismissRuntimeSetup()
                ui.perfFixesConflict != null -> ui.perfFixesConflict = null
                ui.lowRamWarning != null -> ui.lowRamWarning = null
                ui.rustLocalModal == "updatePermNeeded" -> {
                    ui.rustLocalModal = null
                    rustCfg.pendingInstallApk = null
                }
                ui.rustLocalModal?.startsWith("updateAvail:") == true -> {
                    ui.rustLocalModal = null
                }
                ui.rustLocalModal?.startsWith("updateDownloadError:") == true -> {
                    ui.rustLocalModal = null
                }
                ui.rustLocalModal != null -> ui.rustLocalModal = null
                rustStore.pendingMissingDepInstall(ui) != null -> {
                    val first = rustStore.pendingMissingDepInstall(ui)!!.first
                    ui.storeDownloads?.installed?.remove(first)
                }
            }
            action == "modal.secondary" -> when {
                pendingCrash != null -> {
                    val crash = pendingCrash!!
                    ui.action("crashReport.copy", params("session" to crash.session))
                    ui.notify(ui.t("Diagnostic report copied"))
                }
                ui.launchError.isNotEmpty() -> {
                    ui.finishLaunch()
                    ui.navigate("logs")
                }
                ui.perfFixesConflict != null -> ui.proceedAfterPerfFixesConflict(disableMod = false)
                ui.lowRamWarning != null -> ui.proceedAfterWarning(false)
                ui.rustLocalModal?.startsWith("updateAvail:") == true ||
                    ui.rustLocalModal?.startsWith("updateDownloadError:") == true -> {
                    ui.rustLocalModal = null
                    ui.open(rustCfg.pendingUpdate?.htmlUrl?.ifBlank { LauncherRelease.RELEASES_PAGE } ?: LauncherRelease.RELEASES_PAGE)
                }
            }
            action == "modal.primary" -> when {
                pendingCrash != null -> {
                    val crash = pendingCrash!!
                    ui.action("crashReport.share", params("session" to crash.session))
                }
                ui.launchError.isNotEmpty() -> when {
                    ui.missingPe -> ui.action("terraria.mobile.openStore")
                    ui.launchError.contains("Steam") -> {
                        ui.finishLaunch()
                        ui.navigate("steam")
                    }
                    else -> {
                        ui.finishLaunch()
                        ui.action("launch", ui.lastLaunch)
                    }
                }
                ui.perfFixesConflict != null -> ui.proceedAfterPerfFixesConflict(disableMod = true)
                ui.lowRamWarning != null -> ui.proceedAfterWarning(true)
                ui.rustLocalModal == "exit" -> {
                    ui.rustLocalModal = null
                    if (!ui.state.optBoolean("busy")) ui.action("finish")
                }
                ui.rustLocalModal == "updatePermNeeded" -> {
                    ui.rustLocalModal = null
                    openInstallUnknownAppsSettings()
                }
                ui.rustLocalModal?.startsWith("updateAvail:") == true ||
                    ui.rustLocalModal?.startsWith("updateDownloadError:") == true -> {
                    ui.rustLocalModal = null
                    rustCfg.startLauncherUpdateDownload(ui) { apkFile ->
                        installDownloadedLauncherApk(apkFile)
                    }
                }
                ui.rustLocalModal != null -> ui.rustLocalModal = null
                rustStore.pendingMissingDepInstall(ui) != null -> {
                    val (first, deps) = rustStore.pendingMissingDepInstall(ui)!!
                    val queue = ui.storeDownloads
                    if (queue != null) {
                        deps.forEach { dep ->
                            val name = dep.optString("name")
                            val args = params("appId" to 1281930, "expectedMod" to name)
                            dep.optString("requiredVersion").takeIf(String::isNotBlank)?.let { args.put("minimumVersion", it) }
                            queue.enqueue("workshop.download", args, dep.optString("title", name), "tModLoader Workshop")
                        }
                        queue.installed.remove(first)
                    }
                }
            }
            else -> return false
        }
        return true
    }

    private fun handlePromptAction(action: String): Boolean {
        when {
            // Inline Keyboard Search & Native Text Prompts
            action == "prompt:catalog.search" -> openInlineSearch(
                key = "catalog",
                initial = rustLib.catalogQuery,
                onChange = { rustLib.catalogQuery = it },
            )
            action == "prompt:mods.search" -> openInlineSearch(
                key = "mods",
                initial = rustLib.modsQuery,
                onChange = { rustLib.modsQuery = it },
            )
            action == "prompt:packs.search" -> openInlineSearch(
                key = "packs",
                initial = rustLib.packsQuery,
                onChange = { rustLib.packsQuery = it },
            )
            action == "prompt:textures.search" -> openInlineSearch(
                key = "textures",
                initial = rustLib.texturesQuery,
                onChange = { rustLib.texturesQuery = it },
            )
            action == "prompt:instances.create" -> showNativeTextPrompt(
                title = ui.t("Create instance"),
                initial = "",
                hint = ui.t("Instance name"),
                allowClear = false,
            ) { name ->
                if (name.isNotBlank()) {
                    ui.run { ui.libraryCall { ui.request("instances.create", params("id" to "", "name" to name.trim())) } }
                }
            }
            action.startsWith("prompt:instances.rename:") -> {
                val rest = action.removePrefix("prompt:instances.rename:")
                val sep = rest.indexOf('|')
                if (sep > 0) {
                    val id = rest.substring(0, sep)
                    val oldName = rest.substring(sep + 1)
                    showNativeTextPrompt(
                        title = ui.t("Rename"),
                        initial = oldName,
                        hint = ui.t("Instance name"),
                        allowClear = false,
                    ) { name ->
                        if (name.isNotBlank()) {
                            ui.run { ui.libraryCall { ui.request("instances.rename", params("id" to id, "name" to name.trim())) } }
                        }
                    }
                }
            }
            action == "prompt:packs.save" -> showNativeTextPrompt(
                title = ui.t("Save mod pack"),
                initial = "",
                hint = ui.t("Mod pack name"),
                allowClear = false,
            ) { name ->
                if (name.isNotBlank()) ui.action("packs.save", params("name" to name.trim()))
            }

            // Settings Workspace & Preferences
            action == "prompt:settings.search" -> openInlineSearch(
                key = "settings",
                initial = rustCfg.settingsQuery,
                onChange = { rustCfg.settingsQuery = it },
            )
            action == "settings.clearSearch" -> {
                rustCfg.settingsQuery = ""
                syncInlineSearchTextIfActive("settings", "")
            }
            action.startsWith("settings.cat:") -> {
                rustCfg.settingsQuery = ""
                syncInlineSearchTextIfActive("settings", "")
                val raw = action.removePrefix("settings.cat:")
                val sep = raw.indexOf('|')
                if (sep > 0) {
                    ui.settingSection = raw.substring(0, sep)
                    val flag = raw.substring(sep + 1)
                    if (flag == "adv") rustCfg.advancedSettingsExpanded = true
                    if (flag == "patches") rustCfg.patchesExpanded = true
                    if (flag == "paths") rustCfg.storagePathsExpanded = true
                    if (flag == "effects") rustCfg.engineEffectsExpanded = true
                } else {
                    ui.settingSection = raw
                }
            }
            action.startsWith("prompt:settings.heap:") -> {
                val parts = action.removePrefix("prompt:settings.heap:").split('|')
                val cur = parts.getOrNull(0).orEmpty()
                val min = parts.getOrNull(1)?.toIntOrNull() ?: LauncherSettings.MIN_MANAGED_HEAP_LIMIT_MIB
                val max = parts.getOrNull(2)?.toIntOrNull() ?: LauncherSettings.MAX_MANAGED_HEAP_LIMIT_MIB
                showNativeTextPrompt(
                    title = ui.t(".NET Heap Limit"),
                    initial = cur,
                    hint = "${min}MB – ${max}MB",
                    allowClear = false,
                    numeric = true,
                ) { raw ->
                    raw.trim().toIntOrNull()?.takeIf { it > 0 }?.let {
                        ui.save("managedHeapLimitMiB", it.coerceIn(min, max))
                    }
                }
            }
            action == "settings.exportPreset" -> exportSettingsPresetFromRust()
            action == "settings.importPreset" -> launchSettingsImportPickerFromRust()
            action == "settings.downloadModDev" -> ui.action("modDevelopment.download")
            action == "settings.devOptions" -> ui.action("system.developerOptions")
            action == "prompt:settings.launchArgs" -> {
                val initial = ui.preferences.optJSONArray("launchArguments")?.libraryStrings()?.joinToString("\n").orEmpty()
                showNativeTextPrompt(
                    title = ui.t("Launch arguments"),
                    initial = initial,
                    hint = ui.t("Enter one argument per line. Applies on next launch."),
                    allowClear = true,
                    multiline = true,
                ) { text ->
                    ui.run {
                        val list = text.lines().map(String::trim).filter(String::isNotEmpty)
                        ui.request("settings.save", params("preferences" to params("launchArguments" to JSONArray(list))))
                        ui.notify("Launch arguments saved.")
                    }
                }
            }
            else -> return false
        }
        return true
    }

    private fun handleAppearanceAction(action: String): Boolean {
        when {
            // Input, Appearance, Liquid Glass, Artwork, Wallpaper
            action.startsWith("input.toggle:") -> {
                val rest = action.removePrefix("input.toggle:")
                val eq = rest.indexOf('=')
                if (eq > 0) rustCfg.toggleInputSetting(ui, rest.substring(0, eq), rest.substring(eq + 1) == "1")
            }
            action.startsWith("slider:liquidBlur:") -> {
                action.removePrefix("slider:liquidBlur:").toIntOrNull()?.let { ui.save("liquidBlur", it.coerceIn(0, 32)) }
            }
            action.startsWith("slider:liquidTransparency:") -> {
                action.removePrefix("slider:liquidTransparency:").toIntOrNull()?.let { ui.save("liquidTransparency", it.coerceIn(0, 100)) }
            }
            action.startsWith("slider:liquidHighlight:") -> {
                action.removePrefix("slider:liquidHighlight:").toIntOrNull()?.let { ui.save("liquidHighlight", it.coerceIn(0, 100)) }
            }
            action.startsWith("slider:loadMusicVol:") -> {
                action.removePrefix("slider:loadMusicVol:").toIntOrNull()?.let { ui.save("loadingMusicVolume", it.coerceIn(0, 100)) }
            }
            action.startsWith("slider:loadArtScale:") -> {
                action.removePrefix("slider:loadArtScale:").toIntOrNull()?.let { ui.save("loadingArtworkScale", it.coerceIn(50, 160)) }
            }
            action.startsWith("slider:loadOrbitScale:") -> {
                action.removePrefix("slider:loadOrbitScale:").toIntOrNull()?.let { ui.save("loadingOrbitScale", it.coerceIn(75, 135)) }
            }
            action.startsWith("loadbar.color:") -> {
                val parts = action.removePrefix("loadbar.color:").split('|', limit = 2)
                val sHex = parts.getOrNull(0).orEmpty()
                val eHex = parts.getOrNull(1).orEmpty()
                ui.action(
                    "settings.save",
                    params("preferences" to params("loadingBarColor" to sHex, "loadingBarColorEnd" to eHex)),
                )
            }
            action.startsWith("icon.preset:") -> {
                val chosen = action.removePrefix("icon.preset:")
                ui.save("launcherIcon", chosen)
                app.com.tmlpocket.feature.settings.LauncherAppIcon.applyLauncherAlias(this, chosen)
                ui.launcherIconVersion++
            }
            action == "icon.pick" -> launcherIconPicker.launch(arrayOf("image/png", "image/jpeg", "image/webp"))
            action == "icon.clear" -> {
                if (app.com.tmlpocket.feature.settings.LauncherAppIcon.clearCustom(this)) {
                    ui.launcherIconVersion++
                }
            }
            action == "font.pick" -> launcherFontPicker.launch(arrayOf("*/*"))
            action == "font.clear" -> {
                if (app.com.tmlpocket.feature.launcher.LauncherFont.clear(this)) {
                    ui.launcherFontVersion++
                    if (ui.preferences.optString("launcherFont") == "custom") ui.save("launcherFont", "system")
                }
            }
            action.startsWith("artwork.spritesheet:") -> {
                rustCfg.overlaySpritesheetBg = action.removePrefix("artwork.spritesheet:") == "1"
            }
            action == "artwork.pick:0" -> loadingAnimPicker.launch(arrayOf("image/gif", "image/webp", "image/png", "image/jpeg", "video/mp4"))
            action == "artwork.pick:1" -> loadingBgPicker.launch(arrayOf("image/gif", "image/webp", "image/png", "image/jpeg", "video/mp4"))
            action == "artwork.removeAnim" -> {
                rustCfg.loadingArtworkBusy = true
                ui.run {
                    try {
                        withContext(Dispatchers.IO) { LoadingArtwork.clear(this@MainActivity, false) }
                        ui.request("settings.save", params("preferences" to params("loadingAnimationEnabled" to false)))
                        ui.loadingArtworkVersion++
                        ui.notify("Game loading animation removed")
                    } finally {
                        rustCfg.loadingArtworkBusy = false
                    }
                }
            }
            action.startsWith("artwork.restore:") -> {
                val bg = action.removePrefix("artwork.restore:") == "1"
                rustCfg.loadingArtworkBusy = true
                ui.run {
                    try {
                        val cleared = withContext(Dispatchers.IO) { LoadingArtwork.clear(this@MainActivity, bg) }
                        if (!cleared) {
                            ui.notify(ui.t(if (bg) "Could not restore the theme background" else "Could not restore the default animation"))
                        } else {
                            if (!bg && !ui.preferences.optBoolean("loadingAnimationEnabled", true)) {
                                ui.request("settings.save", params("preferences" to params("loadingAnimationEnabled" to true)))
                            }
                            if (bg) ui.loadingBackgroundVersion++ else ui.loadingArtworkVersion++
                            if (!bg) ui.notify("Restored original loading animation")
                        }
                    } finally {
                        rustCfg.loadingArtworkBusy = false
                    }
                }
            }
            action.startsWith("wallpaper.mode:") -> when (val mode = action.removePrefix("wallpaper.mode:")) {
                "diy" -> rustCfg.overlayTintDialog = true
                "custom" -> wallpaperImagePicker.launch(arrayOf("image/*"))
                "video" -> changeWallpaperVideoFromRust(remove = false)
                else -> ui.save("background", mode)
            }
            action == "wallpaper.removeImage" -> {
                val files = getSharedPreferences("launcher-wallpaper", Context.MODE_PRIVATE)
                ui.run {
                    ui.request("settings.save", params("preferences" to params("background" to "none")))
                    val prev = files.getString("image", null)
                    files.edit().remove("image").apply()
                    if (prev != null) runCatching { contentResolver.releasePersistableUriPermission(Uri.parse(prev), Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                    File(noBackupFilesDir, "legacy-wallpaper-image").delete()
                    ui.wallpaperVersion++
                }
            }
            action == "wallpaper.removeVideo" -> changeWallpaperVideoFromRust(remove = true)
            action == "settings.flowDialog" -> rustCfg.overlayFlowSettings = true
            else -> return false
        }
        return true
    }

    private fun handleAccountAction(action: String): Boolean {
        when {
            // First-Run Legal Notice
            action == "notice.accept" -> if (!rustStore.noticeSaving) {
                rustStore.noticeSaving = true
                rustStore.noticeFailed = false
                ui.run {
                    try {
                        ui.request("notice.accept")
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        rustStore.noticeFailed = true
                    } finally {
                        rustStore.noticeSaving = false
                    }
                }
            }
            action == "notice.exit" -> ui.action("finish")

            // Steam Workshop Browser
            action == "prompt:workshop.search" -> openInlineSearch(
                key = "workshop",
                initial = rustStore.wsSearch,
                onChange = { term ->
                    rustStore.wsSearch = term
                    workshopSearchDebounceJob?.cancel()
                    workshopSearchDebounceJob = lifecycleScope.launch {
                        delay(500L)
                        rustStore.applyWorkshopSearch(ui, term) {}
                    }
                },
                onSubmit = {
                    workshopSearchDebounceJob?.cancel()
                    rustStore.applyWorkshopSearch(ui, rustStore.wsSearch) { directId ->
                        rustLib.overlayModDetail = ModDetailTarget(
                            appId = rustStore.wsAppId,
                            workshopId = directId,
                            initialTab = "overview",
                        )
                    }
                },
            )
            // Steam & GOG Store
            action in setOf("prompt:steam.user", "prompt:steam.password", "prompt:steam.guard") ->
                focusSteamField(action.removePrefix("prompt:"))
            // Mod Source Projects
            action == "prompt:modproj.new" -> showNativeTextPrompt(
                title = ui.t("Create source project"),
                initial = "",
                hint = ui.t("Internal mod name"),
                allowClear = false,
            ) { name -> rustStore.createModProject(ui, name) }
            action == "modproj.import" -> modProjectTreePicker.launch(null)
            action == "modproj.refresh" -> rustStore.reloadModProjects(ui)
            action.startsWith("modproj.open:") -> {
                val path = action.removePrefix("modproj.open:")
                studioLauncher.launch(Intent(this, StudioActivity::class.java).putExtra("sourceProject", path))
            }
            action == "modproj.openLegacy" -> {
                studioLauncher.launch(Intent(this, StudioActivity::class.java))
            }
            else -> return false
        }
        return true
    }

    private fun resumeLauncher() {
        InstalledModTranslator.get(this).setPlaying(false)
        if (!ui.state.has("appVersion") && !ui.state.optBoolean("busy")) ui.action("state")
        controller.launcherResumed()
        controller.resumeStores()
        controller.refreshRendererCatalog()
        checkGameCrash()
        if (returningFromGame) {
            stopLaunchMusicNow()
            ui.finishLaunch()
        } else if (!ui.launching) {
            stopLaunchMusicNow()
        }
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
            if (resultCode == GameHostActivity.RESULT_FADE_MUSIC) {
                fadeOutLaunchMusic(fast = resultData?.getBoolean("fast", false) == true)
                return
            }
            if (returningFromGame && resultCode == GameHostActivity.RESULT_FIRST_FRAME) {
                fadeOutLaunchMusic(fast = resultData?.getBoolean("fast", false) == true)
                ui.launchProgressPercent = 100
                ui.finishLaunch()
            }
            if (returningFromGame) {
                val modSnap = ModLoadSnapshot.fromBundle(resultData)
                if (modSnap != null) {
                    if (modSnap.active) {
                        ui.modLoad = modSnap
                    } else if (modSnap.error) {
                        ui.modLoad = null
                    }
                }
                if (modSnap == null || modSnap.active || modSnap.error) {
                    resultData?.getString("detail")?.let { ui.launchDetail = it }
                }
                val progress = resultData?.getInt("progress", -1) ?: -1
                if (progress in 0..100) {
                    ui.launchProgressPercent = maxOf(ui.launchProgressPercent, progress)
                }
            }
        }
    }

    private fun enterImmersiveMode() = applyLauncherImmersiveMode(window)

    override fun onStop() {
        if (launchMusicPlayer?.isFading != true) {
            launchMusicPlayer?.pause()
        }
        super.onStop()
    }
    override fun onDestroy() {
        if (::rustLib.isInitialized) rustLib.saves.closeDetails()
        if (::rustStore.isInitialized) {
            rustStore.clearSteamInput()
            rustStore.stopStatusPolling()
        }
        releaseGogBrowser()
        rustView?.release()
        rustView = null
        requests.values.toList().forEach { it.cancel() }
        requests.clear()
        wallpaperWorker.shutdown()
        crashWorker.shutdown()
        updateWorker.shutdownNow()
        if (::ui.isInitialized) session.detach(ui, isChangingConfigurations)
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
            check(controller.settings.acceptNotice()) { "Could not save your consent. Please try again." }
            respond(id, Result.success(true))
            noticeAccepted = true
            if (!wasAccepted) resumeLauncher()
            return
        }
        if (!controller.settings.hasAcceptedNotice() && method != "finish") {
            error("Read and accept the launcher notice first.")
        }
        when (method) {
            "wallpaper.pickVideo" -> pickWallpaperVideo(id)
            "wallpaper.removeVideo" -> wallpaperWorker.execute {
                val result = runCatching { wallpaper.remove() }
                runOnUiThread { respond(id, result) }
            }
            "system.memoryInfo" -> {
                respond(id, Result.success(controller.systemMemoryJson()))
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
            "renderDiagnostics.share", "gameDiagnostics.share", "crashReport.share", "crashReport.shareLatest", "crashReport.shareLauncher" -> shareDiagnostics(id, method, params)
            "crashReport.copy", "crashReport.dismiss" -> respondToCrashReport(id, method, params)
            "store.gog.authorize" -> authorizeGog(id)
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
            "launch" -> launchOrRejoinGame(id, params)
            "terraria.mobile.openStore" -> {
                openTerrariaStore()
                respond(id, Result.success(true))
            }
            "launcher.update" -> updateWorker.execute {
                val abis = runCatching { Build.SUPPORTED_ABIS?.toList().orEmpty() }.getOrDefault(emptyList())
                val result = runCatching { LauncherRelease.latest(packageName, abis) }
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
                require(text.length <= 200_000) { "The content is too long to share." }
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
            else -> forwardRequest(id, method, params)
        }
    }

    private fun pickWallpaperVideo(id: String) {
        check(wallpaperRequestId == null) { "The video picker is already open" }
        val gallery = Intent(Intent.ACTION_PICK).setDataAndType(
            android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "video/*"
        ).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val picker = if (Build.VERSION.SDK_INT >= 33) {
            Intent(android.provider.MediaStore.ACTION_PICK_IMAGES).setType("video/*")
        } else gallery
        try {
            startActivityForResult(picker, VIDEO_CHOOSER)
        } catch (unavailable: android.content.ActivityNotFoundException) {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                type = "video/*"
                addCategory(Intent.CATEGORY_OPENABLE)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }, VIDEO_CHOOSER)
        }
        wallpaperRequestId = id
    }

    private fun shareDiagnostics(id: String, method: String, params: JSONObject) {
        val session = if (method == "crashReport.share") requireNotNull(pendingCrash).session.also {
            require(it == params.getString("session"))
        } else null
        crashWorker.execute {
            val result = runCatching {
                if (method == "renderDiagnostics.share") GameCrashReports.shareRendering(controller.settings.localizedContext())
                else if (method == "gameDiagnostics.share") GameCrashReports.shareRun(applicationContext)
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

    private fun respondToCrashReport(id: String, method: String, params: JSONObject) {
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

    private fun authorizeGog(id: String) {
        require(gogRequestId == null) { "The GOG authorization page is already open." }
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

    private fun launchOrRejoinGame(id: String, params: JSONObject) {
        Log.i("tMLPocketLauncher", "Game launch requested")
        if (launchPending || returningFromGame) {
            respond(id, Result.failure(IllegalStateException("Game launch in progress.")))
            return
        }
        val editor = params.optString("editor").takeIf { it.isNotEmpty() }?.let {
            GameLayoutEditor.valueOf(it.uppercase(java.util.Locale.ROOT))
        }
        launchPending = true
        fun launchChecked() {
          startLaunchMusicIfNeeded()
          controller.request("launch.check", params) { result ->
            if (isDestroyed || isFinishing) {
                stopLaunchMusicNow()
                return@request
            }
            val launched =
                result.mapCatching {
                    val plan = it as JSONObject
                    if (plan.optBoolean("missingTerrariaPe")) {
                        stopLaunchMusicNow()
                        return@mapCatching plan
                    }
                    val args =
                        plan.getJSONArray("arguments")
                            .strings()
                            .toTypedArray()
                    val crashSession = GameCrashReports.begin(
                        applicationContext,
                        it.optString("version"),
                        plan.getString("rendererPlugin"),
                        plan.getString("fna3dVersion"),
                    )
                    val modsDir = plan.optString("modsDir")
                    ui.launchModsDir = modsDir
                    val musicStartMs = launchMusicPlayer?.currentPositionMs() ?: 0
                    stopLaunchMusicNow()
                    val translator = InstalledModTranslator.get(this)
                    translator.setPlaying(true)
                    try {
                        startActivity(
                            Intent(this, GameActivity::class.java)
                                .putExtra("launcherArguments", args)
                                .putExtra("rendererPlugin", plan.getString("rendererPlugin"))
                                .putExtra("fna3dVersion", plan.getString("fna3dVersion"))
                                .putExtra("backgroundModLoading", plan.optBoolean("backgroundModLoading"))
                                .putExtra("launchProgress", launchProgressReceiver())
                                .putExtra(GameHostActivity.EXTRA_HIDE_SYSTEM_MOUSE_POINTER, ui.preferences.hideSystemMousePointer)
                                .putExtra("crashSession", crashSession)
                                .putExtra("layoutEditor", editor?.code ?: 0)
                                .putExtra("instance", plan.getString("instance"))
                                .putExtra("packId", plan.getString("packId"))
                                .putExtra("modsDir", modsDir)
                                .putExtra("tmlVersion", it.optString("version"))
                                .putExtra("musicStartMs", musicStartMs),
                            ActivityOptions.makeCustomAnimation(this, 0, 0).toBundle(),
                        )
                    } catch (failure: RuntimeException) {
                        translator.setPlaying(false)
                        stopLaunchMusicNow()
                        GameCrashReports.failed(applicationContext, crashSession, failure)
                        throw failure
                    }
                    returningFromGame = true
                    controller.gameHandedOff()
                    Log.i("tMLPocketLauncher", "Game handed off to ${packageName}:game")
                    JSONObject().put("handedOff", true)
                }
            if (launched.isFailure) stopLaunchMusicNow()
            launchPending = false
            respond(id, launched)
          }
        }
        if (editor == null) launchChecked()
        else {
            val request = Intent(GameHostActivity.EDITOR_REJOIN).setPackage(packageName)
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
                        check(resultCode == Activity.RESULT_OK) { resultData ?: "Could not return to the game." }
                        val rejoin = requireNotNull(getResultExtras(false))
                        val game = requireNotNull(rejoin.getParcelable<Intent>("game"))
                        val task = requireNotNull(getSystemService(ActivityManager::class.java)).appTasks
                            .firstOrNull { it.taskInfo?.id == rejoin.getInt("task") }
                        checkNotNull(task) { "The game has exited. Try again." }
                        val translator = InstalledModTranslator.get(this@MainActivity)
                        translator.setPlaying(true)
                        try {
                            task.startActivity(this@MainActivity, game, ActivityOptions.makeCustomAnimation(this@MainActivity, 0, 0).toBundle())
                        } catch (failure: RuntimeException) {
                            translator.setPlaying(false)
                            throw failure
                        }
                        returningFromGame = true
                        controller.gameHandedOff()
                        JSONObject().put("handedOff", true)
                    })
                }
            }, null, Activity.RESULT_CANCELED, null, null)
        }
    }

    private fun forwardRequest(id: String, method: String, params: JSONObject) {
        if (method == "cancel" && params.optString("operation") == "launch.check") {
            stopLaunchMusicNow()
        }
        controller.request(method, params) { result ->
            if (method == "settings.save" && result.isSuccess) {
                val patch = params.optJSONObject("preferences")
                if (Build.VERSION.SDK_INT >= 31 && patch?.has("launcherIntro") == true) {
                    // Android draws the splash before MainActivity can read preferences.
                    val themeId = if (patch.getBoolean("launcherIntro")) R.style.Theme_MobileLauncher_Start
                        else R.style.Theme_MobileLauncher_StaticStart
                    runCatching { splashScreen.setSplashScreenTheme(themeId) }
                        .onFailure { Log.w("tMLPocketLauncher", "Unable to update the system splash theme", it) }
                }
                applyOrientation()
            }
            if (method == "store.gog.logout" && result.isSuccess) {
                android.webkit.CookieManager.getInstance().removeAllCookies(null)
                android.webkit.CookieManager.getInstance().flush()
            }
            respond(id, result)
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
        require(target != null && target.isDirectory) { "This folder does not exist yet or cannot be accessed." }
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
            catch (_: ActivityNotFoundException) { error("No file manager is available to open this folder.") }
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
        require(uri.scheme == "https" && !uri.host.isNullOrBlank()) { "Only HTTPS pages can be opened." }
        startActivity(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE))
    }

    private fun installDownloadedLauncherApk(apkFile: File) {
        if (!apkFile.isFile) {
            rustCfg.pendingInstallApk = null
            ui.notify("Downloaded APK failed verification. Please retry.")
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !packageManager.canRequestPackageInstalls()) {
            rustCfg.pendingInstallApk = apkFile
            ui.rustLocalModal = "updatePermNeeded"
            return
        }
        rustCfg.pendingInstallApk = null
        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.controlpacks", apkFile)
            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(installIntent)
        } catch (e: Exception) {
            ui.notify(e.localizedMessage ?: "Installation failed. Please retry.")
        }
    }

    private fun openInstallUnknownAppsSettings() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")),
                )
                return
            }
        } catch (_: Exception) {
        }
        runCatching {
            startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")),
            )
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == FILE_ACCESS) refreshFileAccess()
    }

    private fun requestFileAccess() = FileBrowserAccess(this).requestPermission(this, FILE_ACCESS)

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
        private const val SETTINGS_EXPORT_JSON = "pendingSettingsExportJson"
        private const val GOG_LOGIN = 103
        private const val FILE_ACCESS = 104
        private const val VIDEO_CHOOSER = 108
    }
}
