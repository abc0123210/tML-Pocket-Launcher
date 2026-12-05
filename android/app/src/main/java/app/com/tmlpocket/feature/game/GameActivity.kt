package app.com.tmlpocket.feature.game

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ResultReceiver
import android.os.Process
import android.text.TextUtils
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.InputDevice
import android.content.res.Configuration
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import app.com.tmlpocket.R
import app.com.tmlpocket.core.platform.AndroidBridge
import app.com.tmlpocket.core.platform.NativeCoreClr
import app.com.tmlpocket.core.runtime.GameRuntime
import app.com.tmlpocket.feature.launcher.LauncherSettings
import java.util.concurrent.CountDownLatch
import kotlin.math.roundToInt
import org.libsdl.app.SDL
import org.libsdl.app.SDLActivity
import org.libsdl.app.SDLSurface

/** Owns the SDL process; installation and downloads stay in the launcher Activity. */
class GameActivity : SDLActivity() {
    // SDL is a platform Activity. Its error callback can create Compose content inside super.onCreate.
    private val viewOwners = object : SavedStateRegistryOwner {
        override val lifecycle = LifecycleRegistry(this)
        val controller = SavedStateRegistryController.create(this)
        override val savedStateRegistry get() = controller.savedStateRegistry
    }

    internal val inlineName = InlineControlName(this)
    internal fun openControlName(id: Int, options: org.json.JSONObject) {
        if (!isFinishing && !isDestroyed) inlineName.open(id, options, mSurface)
    }
    private var overlay: GameOverlay? = null
    private var toolsOverlay: GameToolsOverlay? = null
    private var startupView: View? = null
    private var startupStatusText: TextView? = null
    private var noticeBanner: GameNoticeView? = null
    private val hideNoticeBanner = Runnable { noticeBanner?.visibility = View.GONE }
    private val startupHistory = ArrayDeque<String>()
    private var failureDismissed: CountDownLatch? = null
    @Volatile private var latestDetail = ""
    @Volatile private var startupVisible = true
    private var crashSession: String? = null
    @Volatile private var failed = false
    private var bridgeAttached = false
    private var activityResumed = false
    // UI-thread state. A managed Disable can be an acknowledgement of a user dismissal.
    private enum class GameIme { IDLE, REQUESTED, DISMISSED }
    private var gameIme = GameIme.IDLE
    private var lastGameImeVisible: Boolean? = null
    private var highRefreshRateEnabled: Boolean? = null
    private val editorRejoin = object : BroadcastReceiver() {
        override fun onReceive(context: Context, request: Intent) {
            if (isFinishing || failed || !bridgeAttached) return
            val packId = request.getStringExtra("packId")
            if (request.getStringExtra("instance") != intent.getStringExtra("instance") ||
                (packId != null && packId != intent.getStringExtra("packId"))) {
                setResult(Activity.RESULT_FIRST_USER, LauncherSettings(context).localizedContext().getString(R.string.game_exit_to_switch_layout), null)
                return
            }
            // Give the foreground launcher the existing, validated game intent to reorder.
            val game = Intent(intent).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                .putExtra("layoutEditor", request.getIntExtra("layoutEditor", 0))
            setResult(Activity.RESULT_OK, null, Bundle().apply { putParcelable("game", game); putInt("task", taskId) })
        }
    }
    override fun getMainThreadStackSize(): Long = GameRuntime.THREAD_STACK_BYTES
    @Suppress("DEPRECATION")
    private val launchProgress by lazy { intent.getParcelableExtra<ResultReceiver>("launchProgress") }

    override fun getLibraries() =
        arrayOf("SDL3", "SDL2_compat", "FAudio_sdl3", "FNA3D_sdl3", "theorafile", "main")

    override fun onCreate(savedInstanceState: Bundle?) {
        crashSession = intent.getStringExtra("crashSession")
        crashSession?.let { session ->
            runCatching { GameCrashReports.started(this, session) }
                .onFailure { Log.e(TAG, "Could not initialize game crash journal", it) }
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, failure ->
                GameCrashReports.failed(this, session, failure)
                if (previous != null) previous.uncaughtException(thread, failure)
                else Process.killProcess(Process.myPid())
            }
        }
        viewOwners.controller.performAttach()
        viewOwners.controller.performRestore(savedInstanceState)
        window.decorView.setViewTreeLifecycleOwner(viewOwners)
        window.decorView.setViewTreeSavedStateRegistryOwner(viewOwners)
        super.onCreate(savedInstanceState)
        viewOwners.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                ::handleGameBack,
            )
        }
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        enterImmersiveMode()
        if (mBrokenLibraries) return
        // Present a focusable window before Android waits for the first SDL buffer.
        mSurface.visibility = View.INVISIBLE
        mSurface.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateGameWindowVisibility() }
        val launcherSettings = LauncherSettings(this)
        val preferences = launcherSettings.read()
        val wantHighRefresh = preferences.optBoolean("highRefreshRate", true).also {
            highRefreshRateEnabled = it
        }
        if (wantHighRefresh) {
            mSurface.holder.addCallback(object : android.view.SurfaceHolder.Callback {
                override fun surfaceCreated(holder: android.view.SurfaceHolder) = requestHighRefresh()
                override fun surfaceChanged(holder: android.view.SurfaceHolder, format: Int, width: Int, height: Int) = requestHighRefresh()
                override fun surfaceDestroyed(holder: android.view.SurfaceHolder) = Unit
            })
            requestHighRefresh()
        }
        toolsOverlay = GameToolsOverlay(this).also { addContentView(it, ViewGroup.LayoutParams(-1, -1)) }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            val density = resources.displayMetrics.density
            val padH = (24 * density).roundToInt()
            val padTop = (16 * density).roundToInt()
            val label = TextView(this).apply {
                setTextColor(0xFFE6ECDF.toInt())
                textSize = 14f
                gravity = Gravity.CENTER
                maxLines = 3
                ellipsize = TextUtils.TruncateAt.END
                setPadding(padH, padTop, padH, 0)
            }
            val container = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setBackgroundColor(0xFF0C1419.toInt())
                addView(
                    ProgressBar(this@GameActivity),
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                )
                addView(
                    label,
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                )
            }
            startupStatusText = label
            startupView = container
            addContentView(
                container,
                ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
            )
        }
        val strings = launcherSettings.localizedContext(preferences)
        updateStartupStatus(strings.getString(R.string.launch_prepare), -1)
        AndroidBridge.attach(this)
        bridgeAttached = true
        AndroidBridge.setStartupLoading(true)
        DiscordPresence.start(this, intent.getStringExtra("tmlVersion"))
        val filter = IntentFilter(EDITOR_REJOIN)
        if (Build.VERSION.SDK_INT >= 33)
            registerReceiver(editorRejoin, filter, Context.RECEIVER_NOT_EXPORTED)
        else
            registerReceiver(editorRejoin, filter, "$packageName.permission.GAME_SESSION", null)
        queueEditor(intent)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.decorView.setOnApplyWindowInsetsListener { view, insets ->
                if (canUseGameIme()) observeGameIme(insets.isVisible(WindowInsets.Type.ime()))
                overlay?.updateKeyboardInset(insets.getInsets(WindowInsets.Type.ime()).bottom)
                view.onApplyWindowInsets(insets)
            }
            window.decorView.requestApplyInsets()
        } else {
            val frame = Rect()
            window.decorView.viewTreeObserver.addOnGlobalLayoutListener {
                val current = overlay
                if (current != null && current.showingTextPrompt) {
                    current.getWindowVisibleDisplayFrame(frame)
                    current.updateKeyboardInset((current.rootView.height - frame.bottom).coerceAtLeast(0))
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (bridgeAttached) queueEditor(intent)
    }

    private fun queueEditor(source: Intent) {
        val editor = source.getIntExtra("layoutEditor", 0)
        if (editor != 0) NativeCoreClr.nativeRequestControlEditor(editor, true)
    }

    override fun loadLibraries() {
        for (library in getLibraries()) {
            crashSession?.let { GameCrashReports.stage(this, it, "加载原生组件: $library") }
            try {
                SDL.loadLibrary(library, this)
            } catch (failure: Throwable) {
                failed = true
                crashSession?.let { GameCrashReports.failed(this, it, failure) }
                throw failure
            }
        }
    }

    // Keep the game locked to landscape while allowing 180-degree landscape sensor flips.
    override fun setRequestedOrientation(requestedOrientation: Int) {
        super.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE)
    }

    override fun sendCommand(command: Int, data: Any?): Boolean =
        super.sendCommand(command, if (command == COMMAND_CHANGE_WINDOW_STYLE) 1 else data)

    // Suppress the on-screen soft IME when a physical hardware keyboard is active so keys/shortcuts stay on SDLSurface.
    private fun hasActiveHardwareKeyboard(): Boolean =
        resources.configuration.keyboard == Configuration.KEYBOARD_QWERTY &&
            resources.configuration.hardKeyboardHidden == Configuration.HARDKEYBOARDHIDDEN_NO

    private fun canUseGameIme(): Boolean =
        activityResumed && !startupVisible && !failed && overlay?.interactive != true &&
            !inlineName.active && !hasActiveHardwareKeyboard()

    // SDL enables text events during window creation, before a game text field is focused.
    override fun shouldShowTextInput(): Boolean = gameIme == GameIme.REQUESTED && canUseGameIme()

    override fun shouldHideTextInput(): Boolean =
        overlay?.interactive != true && !inlineName.active && mTextEdit?.isFocused == true &&
            gameIme != GameIme.REQUESTED

    override fun createSDLSurface(context: Context): SDLSurface = object : SDLSurface(context) {
        override fun onTouch(view: View, event: MotionEvent): Boolean {
            if (gameIme == GameIme.DISMISSED && event.actionMasked == MotionEvent.ACTION_DOWN &&
                (!event.isFromSource(InputDevice.SOURCE_MOUSE) || (event.buttonState and MotionEvent.BUTTON_PRIMARY) != 0)) {
                gameIme = GameIme.IDLE
            }
            return super.onTouch(view, event)
        }
    }

    // Floating keyboards and IME toolbars/popups can steal window focus while the activity stays resumed.
    override fun shouldKeepFocusForTextInput(): Boolean =
        activityResumed && !startupVisible && !failed && overlay?.interactive != true &&
            (inlineName.active || mScreenKeyboardShown || shouldShowTextInput())

    internal fun setTouchMouseEnabled(enabled: Boolean) {
        mSurface.setTouchMouseEnabled(enabled)
        NativeCoreClr.nativeSetTouchMouseEnabled(enabled)
    }

    internal fun requestGameIme(request: Int) {
        if (request == 0) {
            if (gameIme == GameIme.REQUESTED) {
                gameIme = GameIme.IDLE
                Log.i(IME_TAG, "Game IME close requested")
                sendCommand(COMMAND_TEXTEDIT_HIDE, null)
            }
            return
        }
        // 1 is PlatformIme.Enable; 2 starts a new gameplay session or explicitly reopens one.
        if (!canUseGameIme() || gameIme == GameIme.REQUESTED || (gameIme == GameIme.DISMISSED && request != 2)) return
        gameIme = GameIme.REQUESTED
        Log.i(IME_TAG, "Game IME show requested ($request)")
        if (!SDLActivity.showTextInput(android.text.InputType.TYPE_CLASS_TEXT, 0, 0, 1, 1)) gameIme = GameIme.IDLE
    }

    private fun observeGameIme(visible: Boolean, back: Boolean = false) {
        val dismissed = !visible && gameIme == GameIme.REQUESTED &&
            (back || (lastGameImeVisible == true && mTextEdit?.isFocused == true))
        if (visible == lastGameImeVisible && !dismissed) return
        lastGameImeVisible = visible
        if (dismissed) {
            gameIme = GameIme.DISMISSED
            Log.i(IME_TAG, "Game IME dismissed by user")
            mScreenKeyboardShown = false
            // Release SDL's dummy editor even if the managed code never sends Disable.
            sendCommand(COMMAND_TEXTEDIT_HIDE, null)
        }
        AndroidBridge.postImeVisibility(visible, dismissed)
    }

    override fun onSoftKeyboardBack() {
        // On Android 9 and 10 the fullscreen SDL window has no IME visibility insets.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R && shouldShowTextInput()) {
            observeGameIme(false, back = true)
        }
    }

    fun updateStartupStatus(detail: String, progressPercent: Int) {
        if (latestDetail != detail) {
            latestDetail = detail
            crashSession?.let { GameCrashReports.stage(this, it, detail) }
        }
        if (isFinishing || isDestroyed || !startupVisible) return
        recordStartupDetail(detail)
        overlay?.recordDetail(detail)
        val status = if (progressPercent in 0..99) "$detail ($progressPercent%)" else detail
        startupStatusText?.text = status
        launchProgress?.send(0, Bundle().apply { putString("detail", status) })
    }

    private fun recordStartupDetail(detail: String) {
        if (startupHistory.lastOrNull() != detail) {
            startupHistory.addLast(detail.take(8000))
            if (startupHistory.size > 30) startupHistory.removeFirst()
        }
    }

    fun recordStartupStatus(detail: String) {
        latestDetail = detail
        crashSession?.let { GameCrashReports.stage(this, it, detail) }
    }

    private fun removeStartupView() {
        (startupView?.parent as? ViewGroup)?.removeView(startupView)
        startupView = null
        startupStatusText = null
    }

    fun hideStartupStatus() {
        crashSession?.let { GameCrashReports.firstFrame(this, it) }
        startupVisible = false
        removeStartupView()
        if (bridgeAttached) AndroidBridge.setStartupLoading(false)
        updateGameWindowVisibility()
        launchProgress?.send(RESULT_FIRST_FRAME, null)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) setTranslucent(false)
    }

    // Move only the SDL surface offscreen while the translucent activity shows launcher progress.
    fun updateGameWindowVisibility() {
        val overlayInteractive = overlay?.interactive == true
        val visible = !startupVisible || failed || overlayInteractive
        toolsOverlay?.visibility = if (!startupVisible && !failed && !overlayInteractive) View.VISIBLE else View.GONE
        startupView?.visibility = if (startupVisible && !failed && !overlayInteractive) View.VISIBLE else View.GONE
        mSurface?.let { it.translationX = if (visible) 0f else it.width.toFloat() }
    }

    fun enterImmersiveMode() {
        window.clearFlags(WindowManager.LayoutParams.FLAG_FORCE_NOT_FULLSCREEN)
        window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                } else {
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
        }
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.apply {
                hide(WindowInsets.Type.systemBars())
                systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        viewOwners.controller.performSave(outState)
    }

    override fun onStart() {
        super.onStart()
        viewOwners.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_START)
    }

    override fun onStop() {
        viewOwners.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        super.onStop()
    }

    override fun onPause() {
        viewOwners.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        inlineName.close()
        activityResumed = false
        mSurface?.releaseTouchMouse()
        if (!mBrokenLibraries && mHasFocus && !hasWindowFocus()) {
            mHasFocus = false
            nativeFocusChanged(false)
            if (bridgeAttached) AndroidBridge.postFocus(false)
        }
        if (bridgeAttached) {
            AndroidBridge.onActivityPaused(this)
            AndroidBridge.postLifecycle(true)
        }
        DiscordPresence.hide()
        super.onPause()
    }

    override fun onResume() {
        activityResumed = true
        super.onResume()
        viewOwners.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        enterImmersiveMode()
        if (bridgeAttached) {
            AndroidBridge.onActivityResumed(this)
            AndroidBridge.postLifecycle(false)
        }
        DiscordPresence.show()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        val keepFocusForIme = !hasFocus && shouldKeepFocusForTextInput()
        if (!hasFocus && !keepFocusForIme) mSurface?.releaseTouchMouse()
        super.onWindowFocusChanged(hasFocus)
        if (startupVisible) Log.i(TAG, "Startup window focus=$hasFocus alpha=${window.attributes.alpha} flags=0x${window.attributes.flags.toString(16)}")
        if (hasFocus) {
            if (!mBrokenLibraries && mSurface != null) mSurface.visibility = View.VISIBLE
            enterImmersiveMode()
            val wantHighRefresh = highRefreshRateEnabled ?: LauncherSettings(this).read().optBoolean("highRefreshRate", true).also {
                highRefreshRateEnabled = it
            }
            if (mSurface != null && wantHighRefresh) requestHighRefresh()
            overlay?.takeIf { it.interactive }?.requestFocus()
        }
        if (bridgeAttached && !keepFocusForIme) AndroidBridge.postFocus(hasFocus)
    }

    @Suppress("DEPRECATION")
    private fun requestHighRefresh() {
        runCatching {
            val display = windowManager.defaultDisplay
            val current = display.mode
            val best = display.supportedModes.filter { it.physicalWidth == current.physicalWidth &&
                it.physicalHeight == current.physicalHeight }.maxByOrNull { it.refreshRate } ?: return
            val params = window.attributes
            if (params.preferredDisplayModeId != best.modeId || params.preferredRefreshRate != best.refreshRate) {
                params.preferredDisplayModeId = best.modeId
                params.preferredRefreshRate = best.refreshRate
                window.attributes = params
            }
            val surface = mSurface.holder.surface
            if (surface.isValid && Build.VERSION.SDK_INT >= 31)
                surface.setFrameRate(best.refreshRate, android.view.Surface.FRAME_RATE_COMPATIBILITY_DEFAULT, android.view.Surface.CHANGE_FRAME_RATE_ALWAYS)
            else if (surface.isValid && Build.VERSION.SDK_INT >= 30)
                surface.setFrameRate(best.refreshRate, android.view.Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)
            Log.i(TAG, "Game display requested=${best.refreshRate} Hz observed=${display.refreshRate} Hz")
        }.onFailure { Log.w(TAG, "Game refresh rate request failed", it) }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (startupVisible && !failed && overlay?.interactive != true) return true
        inlineName.outside(event)
        return super.dispatchTouchEvent(event)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // Android synthesizes KEYCODE_BACK/FORWARD for physical mouse right/side clicks; never treat those as Android Back.
        val isMouseSource = (event.source and InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE
        if (isMouseSource && (event.keyCode == KeyEvent.KEYCODE_BACK || event.keyCode == KeyEvent.KEYCODE_FORWARD)) {
            return true
        }
        if (event.keyCode == KeyEvent.KEYCODE_BACK &&
            !org.libsdl.app.SDLControllerManager.isDeviceSDLJoystick(event.deviceId)) {
            if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) handleGameBack()
            return true
        }
        overlay?.takeIf { it.interactive }?.let { return it.dispatchKeyEvent(event) }
        if (startupVisible && !failed) return true
        if (inlineName.active) return window.superDispatchKeyEvent(event)
        if (bridgeAttached) AndroidBridge.postKey(event)
        return super.dispatchKeyEvent(event)
    }

    @Deprecated("Android 13 and later use OnBackInvokedCallback")
    override fun onBackPressed() = handleGameBack()

    // SDL can ask Android to handle Back explicitly.
    override fun superOnBackPressed() = handleGameBack()

    private fun handleGameBack() {
        if (inlineName.active) { inlineName.close(); return }
        if (overlay?.handleBack() == true) return
        if (toolsOverlay?.closeMenu() == true) return
        if (bridgeAttached && !startupVisible) AndroidBridge.postBack()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        AndroidBridge.postPermission(
            requestCode,
            grantResults.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED,
        )
    }

    override fun main() {
        try {
            crashSession?.let { GameCrashReports.startGameLog(this, it) }
            GameRuntime.launch(
                this,
                getArguments() +
                    (intent.getStringArrayExtra("launcherArguments") ?: emptyArray()),
            )
            check(!startupVisible) { LauncherSettings(this).localizedContext().getString(R.string.game_exit_before_first_frame, latestDetail) }
            crashSession?.let { GameCrashReports.normalExit(this, it) }
        } catch (failure: Throwable) {
            failed = true
            crashSession?.let { GameCrashReports.failed(this, it, failure) }
            Log.e(TAG, "Game launch failed", failure)
            runCatching {
                val directory = java.io.File(filesDir, "userdata/Logs").apply { mkdirs() }
                java.io
                    .File(directory, "launcher-startup.log")
                    .appendText("${java.util.Date()}\n${failure.stackTraceToString()}\n")
            }
            val dismissed = CountDownLatch(1)
            val detail = failure.message ?: latestDetail
            Handler(Looper.getMainLooper()).post {
                if (isFinishing || isDestroyed) dismissed.countDown()
                else {
                    failureDismissed = dismissed
                    startupVisible = true
                    ensureOverlay().failed(detail) {
                        dismissed.countDown()
                        finish()
                    }
                }
            }
            try {
                dismissed.await()
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }

    override fun onDestroy() {
        if (!failed) crashSession?.let { GameCrashReports.normalExit(this, it) }
        removeStartupView()
        toolsOverlay?.closeMenu()
        failureDismissed?.countDown()
        noticeBanner?.removeCallbacks(hideNoticeBanner)
        noticeBanner = null
        overlay?.release()
        overlay = null
        if (bridgeAttached) {
            unregisterReceiver(editorRejoin)
            AndroidBridge.detach(this)
        }
        viewOwners.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        super.onDestroy()
        // CoreCLR and SDL cannot be initialized twice in this process.
        DiscordPresence.stop {
            Handler(Looper.getMainLooper()).postDelayed({ Process.killProcess(Process.myPid()) }, 100)
        }
    }

    private fun ensureOverlay(): GameOverlay =
        overlay ?: GameOverlay(
            this,
            intent.getStringExtra("tmlVersion").orEmpty(),
            startupHistory.toList(),
        ).also {
            overlay = it
            addContentView(it, ViewGroup.LayoutParams(-1, -1))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                window.decorView.requestApplyInsets()
            }
        }

    internal fun releaseOverlayIfIdle() {
        val current = overlay ?: return
        if (current.interactive || isFinishing || isDestroyed) return
        overlay = null
        current.release()
        updateGameWindowVisibility()
    }

    override fun showLibraryLoadError(detail: String?) {
        if (!failed) crashSession?.let { GameCrashReports.failed(this, it, IllegalStateException(detail)) }
        failed = true
        ensureOverlay().failed(detail.orEmpty()) { finish() }
    }

    private var propertySession: String? = null

    internal fun openControlProperties(token: String) {
        propertySession = token
        val editor = Intent(this, ControlPropertiesActivity::class.java).putExtra("session", token)
        try {
            startActivityForResult(editor, CONTROL_PROPERTIES)
        } catch (error: RuntimeException) {
            Log.w(TAG, "Could not open control properties", error)
            propertySession = null
            NativeCoreClr.nativeEditorCommand("-" + token)
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != CONTROL_PROPERTIES) return
        val token = propertySession ?: return
        propertySession = null
        val saved = resultCode == RESULT_OK && data?.getStringExtra("session") == token
        NativeCoreClr.nativeEditorCommand((if (saved) "+" else "-") + token)
    }

    fun restoreGameFocus() { mSurface?.requestFocus() }

    fun showTextPrompt(title: String, password: Boolean, result: (String?) -> Unit) {
        if (!isFinishing && !isDestroyed) ensureOverlay().askForText(title, password, result) else result(null)
    }

    fun showNotice(message: String, long: Boolean) = showGameNotice(message, if (long) 1 else 0, -1, 0, 0)

    override fun showGameNotice(message: String, duration: Int, gravity: Int, xOffset: Int, yOffset: Int) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            runOnUiThread { showGameNotice(message, duration, gravity, xOffset, yOffset) }
            return
        }
        if (isFinishing || isDestroyed) return
        val density = resources.displayMetrics.density
        val dp = { value: Int -> (value * density).roundToInt() }
        val banner = noticeBanner ?: GameNoticeView(this).apply {
            visibility = View.GONE
            noticeBanner = this
            addContentView(this, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val position = if (gravity < 0) Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL else Gravity.getAbsoluteGravity(gravity, banner.layoutDirection)
        val margin = dp(16)
        (banner.layoutParams as FrameLayout.LayoutParams).apply {
            this.gravity = position
            setMargins(margin, margin, margin, margin)
        }
        val horizontal = position and Gravity.HORIZONTAL_GRAVITY_MASK
        val vertical = position and Gravity.VERTICAL_GRAVITY_MASK
        banner.translationX = (if (horizontal == Gravity.RIGHT) -xOffset else xOffset).toFloat()
        banner.translationY = (if (vertical == Gravity.BOTTOM) -yOffset else yOffset).toFloat()
        banner.removeCallbacks(hideNoticeBanner)
        banner.message = message
        banner.visibility = View.VISIBLE
        banner.requestLayout()
        banner.postDelayed(hideNoticeBanner, if (duration != 0) 3500L else 2000L)
    }

    override fun messageboxShowMessageBox(
        flags: Int, title: String?, message: String?, buttonFlags: IntArray, buttonIds: IntArray,
        buttonTexts: Array<String>, colors: IntArray?,
    ): Int {
        if (buttonIds.isEmpty() || buttonIds.size != buttonFlags.size || buttonIds.size != buttonTexts.size ||
            Looper.myLooper() == Looper.getMainLooper()) return -1
        val chosen = CountDownLatch(1)
        var selection = -1
        runOnUiThread {
            if (isFinishing || isDestroyed) chosen.countDown()
            else ensureOverlay().choose(title.orEmpty(), message.orEmpty(), buttonTexts, buttonFlags, colors) { index ->
                selection = buttonIds.getOrElse(index) { -1 }
                chosen.countDown()
            }
        }
        return try {
            chosen.await()
            selection
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            -1
        }
    }

    companion object {
        private const val CONTROL_PROPERTIES = 16042
        internal const val EDITOR_REJOIN = "app.com.tmlpocket.REJOIN_LAYOUT_EDITOR"
        const val RESULT_FIRST_FRAME = 1
        private const val TAG = "tMLPocketCoreClr"
        private const val IME_TAG = "tMLPocketIme"
    }
}
