package app.com.tmlpocket.core.platform

import android.app.Activity
import android.app.GameManager
import android.app.GameState
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.os.PerformanceHintManager
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import app.com.tmlpocket.feature.game.DiscordPresence
import app.com.tmlpocket.feature.game.GameActivity
import java.lang.ref.WeakReference
import java.util.concurrent.Executors

/** Android implementation used by the CoreCLR-side JniAndroidBridge. */
object AndroidBridge {
    private const val STATUS_TAG = "tMLPocketStatus"
    private const val ADPF_TAG = "tMLPocketAdpf"
    private const val THERMAL_POLL_INTERVAL_MS = 5000L
    private const val THERMAL_FORECAST_SECONDS = 10
    const val GAME_STATE_NONE = 0
    const val GAME_STATE_GAMEPLAY_INTERRUPTIBLE = 1
    const val GAME_STATE_GAMEPLAY_UNINTERRUPTIBLE = 2
    const val GAME_STATE_CONTENT = 3
    const val THERMAL_PRESSURE_NORMAL = 0
    const val THERMAL_PRESSURE_WARM = 1
    const val THERMAL_PRESSURE_THROTTLING = 2
    private const val MEMORY_SAMPLE_INTERVAL_MS = 3_000L
    private const val EVENT_LIFECYCLE = 0
    private const val EVENT_TEXT = 1
    private const val EVENT_KEY = 2
    private const val EVENT_FOCUS = 4
    private const val EVENT_BACK = 5
    private const val EVENT_PERMISSION = 6
    private const val EVENT_LAUNCHER_ACTION = 7
    private const val EVENT_IME_COMMIT = 8
    private const val EVENT_IME_COMPOSITION = 9
    private const val EVENT_IME_VISIBILITY = 10
    private const val EVENT_KEYBOARD_REQUEST = 11

    @Volatile private var frameRate = 0
    @Volatile private var sampledAt = 0L
    @Volatile private var processPssKiB = 0
    @Volatile private var memorySamplePending = false
    private var nextMemorySampleAt = 0L
    private val memoryWorker = Executors.newSingleThreadExecutor()

    @JvmStatic fun reportFrameRate(fps: Int): Int {
        frameRate = fps
        sampledAt = SystemClock.elapsedRealtime()
        return 0
    }

    internal fun recentFrameRate(): Int =
        if (SystemClock.elapsedRealtime() - sampledAt <= 2500) frameRate else 0

    @JvmStatic
    @Synchronized
    fun recentProcessPssKiB(): Int {
        val now = SystemClock.elapsedRealtime()
        if (now >= nextMemorySampleAt && !memorySamplePending) {
            nextMemorySampleAt = now + MEMORY_SAMPLE_INTERVAL_MS
            memorySamplePending = true
            memoryWorker.execute {
                try {
                    val memory = Debug.MemoryInfo()
                    Debug.getMemoryInfo(memory)
                    processPssKiB = memory.totalPss
                } catch (error: RuntimeException) {
                    processPssKiB = 0
                    android.util.Log.w(STATUS_TAG, "Could not sample game process PSS", error)
                } finally {
                    memorySamplePending = false
                }
            }
        }
        return processPssKiB
    }

    @Volatile private var activityReference: WeakReference<Activity>? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val gameStateLock = Any()
    private var startupLoading = false
    private var managedLoading = false
    private var currentGameMode = GAME_STATE_GAMEPLAY_INTERRUPTIBLE
    private var lastAppliedLoading: Boolean? = null
    private var lastAppliedMode: Int? = null

    @Volatile private var performanceProfile = "balanced"

    fun setPerformanceProfile(profile: String) {
        performanceProfile = profile.ifBlank { "balanced" }
    }

    private val thermalLock = Any()
    private var thermalPollingActive = false
    private var lastThermalPollElapsedMs = 0L
    private var lastThermalPressure = THERMAL_PRESSURE_NORMAL
    private val thermalPollRunnable = object : Runnable {
        override fun run() {
            val active = synchronized(thermalLock) { thermalPollingActive }
            if (!active) return
            val activity = currentActivity() ?: return
            pollThermalState(activity)
            val stillActive = synchronized(thermalLock) { thermalPollingActive }
            if (stillActive) {
                mainHandler.postDelayed(this, THERMAL_POLL_INTERVAL_MS)
            }
        }
    }

    private val javaHintLock = Any()
    private var javaHintSession: Any? = null
    private var javaHintTid = 0
    private var javaHintTargetNanos = 0L
    private var javaHintUnavailable = false

    @JvmStatic
    fun attach(activity: Activity) {
        activityReference = WeakReference(activity)
        synchronized(gameStateLock) {
            startupLoading = false
            managedLoading = false
            currentGameMode = GAME_STATE_GAMEPLAY_INTERRUPTIBLE
            lastAppliedLoading = null
            lastAppliedMode = null
        }
        synchronized(thermalLock) {
            thermalPollingActive = false
            lastThermalPollElapsedMs = 0L
            lastThermalPressure = THERMAL_PRESSURE_NORMAL
        }
        synchronized(javaHintLock) {
            javaHintUnavailable = false
        }
        NativeCoreClr.nativeRegisterBridgeActivity(activity)
    }

    @JvmStatic
    fun detach(activity: Activity) {
        if (activityReference?.get() === activity) {
            stopThermalPolling()
            closeJavaHintSession()
            synchronized(gameStateLock) {
                startupLoading = false
                managedLoading = false
                lastAppliedLoading = null
                lastAppliedMode = null
            }
            activityReference = null
            NativeCoreClr.nativeClearBridgeActivity()
        }
    }

    fun onActivityResumed(activity: Activity) {
        if (activityReference?.get() !== activity) return
        NativeCoreClr.nativeSetAdpfPaused(false)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val delayMs = synchronized(thermalLock) {
            thermalPollingActive = true
            val now = SystemClock.elapsedRealtime()
            val elapsed = if (lastThermalPollElapsedMs == 0L) THERMAL_POLL_INTERVAL_MS else now - lastThermalPollElapsedMs
            (THERMAL_POLL_INTERVAL_MS - elapsed).coerceAtLeast(0L)
        }
        mainHandler.removeCallbacks(thermalPollRunnable)
        mainHandler.postDelayed(thermalPollRunnable, delayMs)
    }

    fun onActivityPaused(activity: Activity) {
        if (activityReference?.get() !== activity) return
        NativeCoreClr.nativeSetAdpfPaused(true)
        stopThermalPolling()
    }

    fun setStartupLoading(loading: Boolean) {
        val activity = currentActivity()
        synchronized(gameStateLock) {
            startupLoading = loading
            if (activity != null) applyGameStateLocked(activity)
        }
    }

    @JvmStatic
    fun setGameState(isLoading: Int, mode: Int): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return 0
        val activity = currentActivity() ?: return -1
        synchronized(gameStateLock) {
            managedLoading = isLoading != 0
            currentGameMode = mode
            applyGameStateLocked(activity)
        }
        return 0
    }

    @JvmStatic
    fun reportJavaHintWorkDuration(tid: Int, targetDurationNanos: Long, actualDurationNanos: Long): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return -1
        if (tid <= 0 || targetDurationNanos <= 0L || actualDurationNanos <= 0L) return 0
        synchronized(javaHintLock) {
            if (javaHintUnavailable) return -1
            val activity = currentActivity() ?: return -1
            return runCatching {
                var session = javaHintSession as? PerformanceHintManager.Session
                if (session == null || javaHintTid != tid) {
                    session?.close()
                    javaHintSession = null
                    val manager = activity.getSystemService(PerformanceHintManager::class.java)
                    session = manager?.createHintSession(intArrayOf(tid), targetDurationNanos)
                    if (session == null) {
                        javaHintUnavailable = true
                        return@runCatching -1
                    }
                    javaHintSession = session
                    javaHintTid = tid
                    javaHintTargetNanos = targetDurationNanos
                    Log.i(ADPF_TAG, "Java PerformanceHintManager session created (tid=$tid, targetNs=$targetDurationNanos)")
                } else if (javaHintTargetNanos != targetDurationNanos) {
                    session.updateTargetWorkDuration(targetDurationNanos)
                    Log.i(ADPF_TAG, "Java PerformanceHintManager target updated ($javaHintTargetNanos -> $targetDurationNanos ns)")
                    javaHintTargetNanos = targetDurationNanos
                }
                session.reportActualWorkDuration(actualDurationNanos)
                0
            }.getOrElse { failure ->
                Log.w(ADPF_TAG, "Java PerformanceHintManager failed; disabling fallback", failure)
                closeJavaHintSessionLocked()
                javaHintUnavailable = true
                -1
            }
        }
    }

    internal fun classifyThermalPressure(
        headroom: Float,
        thermalStatus: Int,
        profile: String = performanceProfile,
    ): Int {
        if (profile == "max") {
            return if (thermalStatus >= PowerManager.THERMAL_STATUS_EMERGENCY) {
                THERMAL_PRESSURE_THROTTLING
            } else {
                THERMAL_PRESSURE_NORMAL
            }
        }
        val warmHeadroom = when (profile) {
            "power-saving" -> 0.60f
            "high" -> 0.85f
            else -> 0.75f
        }
        val throttleHeadroom = when (profile) {
            "power-saving" -> 0.78f
            "high" -> 0.95f
            else -> 0.90f
        }
        val headroomLevel =
            if (headroom.isFinite() && headroom >= 0f) {
                when {
                    headroom >= throttleHeadroom -> THERMAL_PRESSURE_THROTTLING
                    headroom >= warmHeadroom -> THERMAL_PRESSURE_WARM
                    else -> THERMAL_PRESSURE_NORMAL
                }
            } else {
                THERMAL_PRESSURE_NORMAL
            }
        val warmStatus = when (profile) {
            "power-saving" -> PowerManager.THERMAL_STATUS_LIGHT
            "high" -> PowerManager.THERMAL_STATUS_SEVERE
            else -> PowerManager.THERMAL_STATUS_MODERATE
        }
        val throttleStatus = when (profile) {
            "power-saving" -> PowerManager.THERMAL_STATUS_MODERATE
            "high" -> PowerManager.THERMAL_STATUS_CRITICAL
            else -> PowerManager.THERMAL_STATUS_SEVERE
        }
        val statusLevel =
            when {
                thermalStatus >= throttleStatus -> THERMAL_PRESSURE_THROTTLING
                thermalStatus >= warmStatus -> THERMAL_PRESSURE_WARM
                else -> THERMAL_PRESSURE_NORMAL
            }
        return maxOf(headroomLevel, statusLevel)
    }

    private fun applyGameStateLocked(activity: Activity) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val loading = startupLoading || managedLoading
        val platformMode =
            when (currentGameMode) {
                GAME_STATE_NONE -> GameState.MODE_NONE
                GAME_STATE_GAMEPLAY_UNINTERRUPTIBLE -> GameState.MODE_GAMEPLAY_UNINTERRUPTIBLE
                GAME_STATE_CONTENT -> GameState.MODE_CONTENT
                else -> GameState.MODE_GAMEPLAY_INTERRUPTIBLE
            }
        if (lastAppliedLoading == loading && lastAppliedMode == platformMode) return
        val gameManager = activity.getSystemService(GameManager::class.java) ?: return
        runCatching {
            gameManager.setGameState(GameState(loading, platformMode))
            lastAppliedLoading = loading
            lastAppliedMode = platformMode
            Log.i(ADPF_TAG, "GameManager.setGameState(isLoading=$loading, mode=$platformMode)")
        }.onFailure { failure ->
            Log.w(ADPF_TAG, "GameManager.setGameState failed", failure)
        }
    }

    private fun pollThermalState(activity: Activity) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val now = SystemClock.elapsedRealtime()
        synchronized(thermalLock) {
            if (lastThermalPollElapsedMs != 0L && now - lastThermalPollElapsedMs < THERMAL_POLL_INTERVAL_MS) {
                return
            }
            lastThermalPollElapsedMs = now
        }
        val powerManager = activity.getSystemService(PowerManager::class.java) ?: return
        val status = runCatching { powerManager.currentThermalStatus }.getOrDefault(PowerManager.THERMAL_STATUS_NONE)
        val headroom =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                runCatching { powerManager.getThermalHeadroom(THERMAL_FORECAST_SECONDS) }.getOrDefault(Float.NaN)
            } else {
                Float.NaN
            }
        val pressure = classifyThermalPressure(headroom, status)
        NativeCoreClr.nativeUpdateThermalState(pressure, headroom)
        val previous = synchronized(thermalLock) {
            val prev = lastThermalPressure
            lastThermalPressure = pressure
            prev
        }
        if (previous != pressure) {
            val formattedHeadroom = if (headroom.isFinite()) "%.2f".format(headroom) else "NaN"
            Log.i(ADPF_TAG, "Thermal pressure changed: $previous -> $pressure (headroom=$formattedHeadroom, status=$status)")
        }
    }

    private fun stopThermalPolling() {
        synchronized(thermalLock) {
            thermalPollingActive = false
        }
        mainHandler.removeCallbacks(thermalPollRunnable)
    }

    private fun closeJavaHintSession() {
        synchronized(javaHintLock) {
            closeJavaHintSessionLocked()
        }
    }

    private fun closeJavaHintSessionLocked() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { (javaHintSession as? PerformanceHintManager.Session)?.close() }
        }
        javaHintSession = null
        javaHintTid = 0
        javaHintTargetNanos = 0L
    }

    @JvmStatic
    fun showToast(message: String, longDuration: Int): Int {
        val activity = currentActivity() as? GameActivity ?: return -1
        activity.runOnUiThread { activity.showNotice(message, longDuration != 0) }
        return 0
    }

    @JvmStatic
    fun setDiscordPresence(details: String, state: String, resetTimestamp: Int): Int {
        DiscordPresence.updateLive(details, state, resetTimestamp != 0)
        return 0
    }

    @JvmStatic
    fun setStartupStatus(title: String, detail: String, progressPercent: Int): Int {
        val activity = currentActivity()
        if (activity == null) {
            android.util.Log.e(STATUS_TAG, "setStartupStatus ignored: no activity")
            return -1
        }
        android.util.Log.i(STATUS_TAG, "setStartupStatus title=$title progress=$progressPercent")
        (activity as? GameActivity)?.recordStartupStatus(detail)
        activity.runOnUiThread {
            if (
                activity.isFinishing ||
                    (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1 &&
                        activity.isDestroyed)
            ) {
                return@runOnUiThread
            }
            val gameActivity = activity as? GameActivity
            if (gameActivity == null) {
                android.util.Log.e(
                    STATUS_TAG,
                    "setStartupStatus ignored: activity is ${activity.javaClass.name}",
                )
            } else {
                gameActivity.updateStartupStatus(detail, progressPercent)
            }
        }
        return 0
    }

    @JvmStatic
    fun hideStartupStatus(): Int {
        val activity = currentActivity()
        if (activity == null) {
            android.util.Log.e(STATUS_TAG, "hideStartupStatus ignored: no activity")
            return -1
        }
        android.util.Log.i(STATUS_TAG, "hideStartupStatus")
        activity.runOnUiThread {
            if (
                activity.isFinishing ||
                    (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1 &&
                        activity.isDestroyed)
            ) {
                return@runOnUiThread
            }
            (activity as? GameActivity)?.hideStartupStatus()
        }
        return 0
    }

    @JvmStatic
    fun getClipboardText(): String? {
        val activity = currentActivity() ?: return null
        val manager =
            activity.getSystemService(Context.CLIPBOARD_SERVICE)
                as? android.content.ClipboardManager ?: return null
        val clip = manager.primaryClip ?: return null
        return clip.getItemAt(0)?.coerceToText(activity)?.toString()
    }

    @JvmStatic
    fun setClipboardText(text: String): Int {
        val activity = currentActivity() ?: return -1
        val manager =
            activity.getSystemService(Context.CLIPBOARD_SERVICE)
                as? android.content.ClipboardManager ?: return -1
        activity.runOnUiThread { manager.setPrimaryClip(ClipData.newPlainText(null, text)) }
        return 0
    }

    @JvmStatic
    fun openUrl(url: String): Int {
        val activity = currentActivity() ?: return -1
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return -1
        val uri = try {
            Uri.parse(trimmed)
        } catch (_: Exception) {
            return -1
        }
        if (uri.scheme?.lowercase() !in setOf("http", "https") || uri.host.isNullOrBlank()) {
            return -1
        }
        val intent = Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE)
        activity.runOnUiThread {
            if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
            try {
                activity.startActivity(intent)
            } catch (failure: Exception) {
                Log.w("tMLPocketBridge", "Failed to open URL", failure)
            }
        }
        return 0
    }

    @JvmStatic
    fun setOrientation(landscape: Int): Int {
        val activity = currentActivity() ?: return -1
        activity.runOnUiThread {
            activity.requestedOrientation =
                if (landscape != 0) {
                    ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                } else {
                    ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                }
        }
        return 0
    }

    @JvmStatic
    fun getDisplaySize(): Long {
        val activity = currentActivity() ?: return 0L
        val (width, height) =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val bounds = activity.windowManager.currentWindowMetrics.bounds
                bounds.width() to bounds.height()
            } else {
                val metrics = android.util.DisplayMetrics()
                @Suppress("DEPRECATION")
                activity.windowManager.defaultDisplay.getRealMetrics(metrics)
                metrics.widthPixels to metrics.heightPixels
            }
        return (width.toLong() shl 32) or (height.toLong() and 0xffffffffL)
    }

    @JvmStatic
    fun setFullscreen(fullscreen: Int): Int {
        val activity = currentActivity() ?: return -1
        activity.runOnUiThread {
            val gameActivity = activity as? GameActivity ?: return@runOnUiThread
            // Desktop windowed preferences must not expose Android system bars over the game.
            gameActivity.enterImmersiveMode()
        }
        return 0
    }

    @JvmStatic fun openControlName(options: String, id: Int): Int {
        val game = currentActivity() as? GameActivity ?: return -1
        val data = org.json.JSONObject(options)
        game.runOnUiThread { game.openControlName(id, data) }
        return 0
    }

    @JvmStatic fun closeControlName(id: Int): Int {
        val game = currentActivity() as? GameActivity ?: return -1
        game.runOnUiThread { game.inlineName.close(id) }
        return 0
    }

    @JvmStatic
    fun setImeVisible(visible: Int): Int {
        val game = currentActivity() as? GameActivity ?: return -1
        // Process game requests, surface taps and system IME visibility on the same thread.
        val queued = mainHandler.post {
            if (currentActivity() === game && !game.isFinishing && !game.isDestroyed) {
                game.requestGameIme(visible)
            }
        }
        return if (queued) 0 else -1
    }

    @JvmStatic fun postImeCommit(text: String) = post(kind = EVENT_IME_COMMIT, text = text)

    @JvmStatic
    fun postImeComposition(text: String) = post(kind = EVENT_IME_COMPOSITION, text = text)

    @JvmStatic
    fun postImeVisibility(visible: Boolean, userDismissal: Boolean) =
        post(kind = EVENT_IME_VISIBILITY, action = if (userDismissal) 1 else 0, focused = visible)

    @JvmStatic
    fun hasPermission(permission: String): Boolean {
        val activity = currentActivity() ?: return false
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.M ||
            activity.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    }

    @JvmStatic
    fun requestPermission(permission: String, requestCode: Int): Int {
        val activity = currentActivity() ?: return -1
        activity.runOnUiThread {
            if (
                Build.VERSION.SDK_INT < Build.VERSION_CODES.M ||
                    activity.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
            ) {
                postPermission(requestCode, true)
            } else {
                activity.requestPermissions(arrayOf(permission), requestCode)
            }
        }
        return 0
    }

    @JvmStatic
    fun openControlProperties(token: String): Int {
        val activity = currentActivity() as? GameActivity ?: return 0
        if (activity.isFinishing || activity.isDestroyed) return 0
        activity.runOnUiThread { activity.openControlProperties(token) }
        return 1
    }

    @JvmStatic
    fun showTextPrompt(title: String, password: Int, requestCode: Int): Int {
        val activity = currentActivity() as? GameActivity ?: return -1
        activity.runOnUiThread {
            activity.showTextPrompt(title, password != 0) { text -> postTextResult(requestCode, text) }
        }
        return 0
    }

    @JvmStatic fun postLifecycle(paused: Boolean) = post(kind = EVENT_LIFECYCLE, paused = paused)

    @JvmStatic fun postFocus(focused: Boolean) = post(kind = EVENT_FOCUS, focused = focused)

    @JvmStatic fun postBack() = post(EVENT_BACK)

    fun postKeyboardRequest() = post(EVENT_KEYBOARD_REQUEST)

    @JvmStatic
    fun postText(text: String) {
        if (text.isNotEmpty()) post(EVENT_TEXT, text = text)
    }

    @JvmStatic
    fun postKey(event: KeyEvent) =
        post(
            kind = EVENT_KEY,
            keyCode = event.keyCode,
            pressed = event.action == KeyEvent.ACTION_DOWN,
            action = event.action,
        )

    @JvmStatic
    fun postPermission(requestCode: Int, granted: Boolean) =
        post(kind = EVENT_PERMISSION, requestCode = requestCode, granted = granted)

    @JvmStatic
    fun postLauncherAction(action: Int) = post(kind = EVENT_LAUNCHER_ACTION, action = action)

    private fun postTextResult(requestCode: Int, text: String?) =
        post(kind = EVENT_TEXT, text = text, requestCode = requestCode)

    private fun post(
        kind: Int,
        text: String? = null,
        keyCode: Int = 0,
        pressed: Boolean = false,
        pointerId: Int = 0,
        x: Float = 0f,
        y: Float = 0f,
        action: Int = 0,
        focused: Boolean = false,
        paused: Boolean = false,
        requestCode: Int = 0,
        granted: Boolean = false,
    ) {
        NativeCoreClr.nativePostAndroidEvent(
            kind,
            SystemClock.elapsedRealtimeNanos(),
            text,
            keyCode,
            pressed,
            pointerId,
            x,
            y,
            action,
            focused,
            paused,
            requestCode,
            granted,
        )
    }

    private fun currentActivity(): Activity? = activityReference?.get()
}
