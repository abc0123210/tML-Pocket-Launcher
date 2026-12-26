package app.com.tmlpocket.feature.launcher.ui

import android.content.res.Resources
import androidx.annotation.StringRes
import app.com.tmlpocket.core.localization.LauncherStrings
import app.com.tmlpocket.feature.settings.LauncherSettings
import app.com.tmlpocket.feature.settings.resolvedLanguage
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

internal fun params(vararg pairs: Pair<String, Any?>) = JSONObject().apply {
    pairs.forEach { (key, value) -> put(key, value) }
}

internal fun JSONArray?.objects(): List<JSONObject> =
    if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

internal data class SessionEntry(val text: String, val kind: String, val time: Long)

internal enum class GuidedSetupStage {
    Idle,
    ChooseTml,
    DownloadingTml,
    CheckingPe,
    ManualAssets,
}

internal interface ControlUi {
    fun t(source: String): String
    fun run(block: suspend () -> Unit)
}

internal class LauncherUi(
    private val activity: ComponentActivity,
    val session: LauncherSession,
    private val dispatch: suspend (String, JSONObject) -> Any,
) : ControlUi {
    var state by mutableStateOf(session.state)
    val terrariaResourceReady get() = state.optBoolean("terrariaResourceReady")
    fun operationRunning(name: String) = state.optBoolean("operationBusy") && state.optString("operation") == name
    var loadingBackgroundVersion by mutableIntStateOf(0)
    var loadingArtworkVersion by mutableIntStateOf(0)
    var loadingAudioVersion by mutableIntStateOf(0)
    var wallpaperVersion by mutableIntStateOf(0)
    var launcherFontVersion by mutableIntStateOf(0)
    var launcherIconVersion by mutableIntStateOf(0)
    var updateCheck by mutableIntStateOf(0)
    val history = mutableStateListOf<SessionEntry>()
    private var previousMessage = ""
    fun record(text: String, kind: String) {
        if (text.isBlank() || text == history.lastOrNull()?.text) return
        if (history.size >= 50) history.removeAt(0)
        history.add(SessionEntry(text, kind, System.currentTimeMillis()))
    }
    fun applySnapshot(snapshot: JSONObject) {
        state = snapshot
        if (launching && !handoff && !snapshot.isNull("launchStage") && snapshot.optBoolean("busy")) {
            val stageName = snapshot.optString("launchStage")
            launchStage = if (stageName == "controls") 1 else if (stageName == "handoff") 2 else 0
            val stagePercent = when (stageName) {
                "resources" -> 10
                "ownership" -> 14
                "controls" -> 18
                "handoff" -> 22
                else -> 8
            }
            launchProgressPercent = maxOf(launchProgressPercent, stagePercent)
            launchDetail = snapshot.optString("launchMessage").ifBlank { snapshot.optString("message") }
        }
        val message = snapshot.optString("message")
        if (message != previousMessage && !snapshot.isNull("message")) {
            record(message, if (snapshot.optBoolean("busy")) "Tasks" else "Notices")
        }
        previousMessage = message
    }
    var gameTab by mutableStateOf("terraria")
    var guidedSetupStage by mutableStateOf(GuidedSetupStage.Idle)
    val guidedSetupActive get() = guidedSetupStage != GuidedSetupStage.Idle

    fun goHome() {
        while (pages.size > 1) pages.removeAt(pages.lastIndex)
    }

    val anyRuntimeInstalled get() = !state.has("runtimeAvailability") ||
        state.optBoolean("anyRuntimeInstalled", state.optBoolean("runtime"))
    val canDownloadDotnetRuntime get() = state.optBoolean("net10DownloadSupported") || state.optBoolean("net11DownloadSupported")
    val isDownloadingDotnetRuntime get() = state.optBoolean("busy") &&
        state.optString("operation") in setOf("runtime.download10", "runtime.download11")
    var runtimeDownloadingMajor by mutableStateOf<String?>(null)
    var runtimeDownloadError by mutableStateOf<String?>(null)
    val runtimeDownloadScreenVisible get() = runtimeDownloadingMajor != null || isDownloadingDotnetRuntime
    var runtimeSetupPromptDismissed by mutableStateOf(false)
    var runtimeSetupPromptForced by mutableStateOf(false)
    var rustOverlayCustomize by mutableStateOf(false)
    var rustLocalModal by mutableStateOf<String?>(null)
    var activeStoreDownloadCount by mutableIntStateOf(0)
    var storeDownloads: StoreDownloads? = null
    val showRuntimeSetupDialog get() = state.has("appVersion") && state.has("runtimeAvailability") &&
        canDownloadDotnetRuntime &&
        !runtimeDownloadScreenVisible &&
        ((!anyRuntimeInstalled && !runtimeSetupPromptDismissed) || runtimeSetupPromptForced)

    fun openRuntimeSetup() {
        runtimeSetupPromptDismissed = false
        runtimeSetupPromptForced = true
    }

    fun dismissRuntimeSetup() {
        runtimeSetupPromptDismissed = true
        runtimeSetupPromptForced = false
    }

    fun completeRuntimeSetup() {
        runtimeDownloadError = null
        runtimeSetupPromptDismissed = false
        runtimeSetupPromptForced = false
    }

    fun startDotnetRuntimeDownload(major: String, selectForGame: Boolean = true) {
        if (state.optBoolean("busy") || runtimeDownloadingMajor != null) return
        val firstRuntimeInstall = !anyRuntimeInstalled
        runtimeDownloadError = null
        runtimeDownloadingMajor = major
        val operation = if (major == "11") "runtime.download11" else "runtime.download10"
        run {
            try {
                request(operation, params("selectAfterInstall" to selectForGame))
                completeRuntimeSetup()
                notify(t(".NET {version} runtime installed").replace("{version}", major))
                if (selectForGame && firstRuntimeInstall && state.libraryString("tml").isEmpty()) {
                    chooseGuidedTml()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                val message = failure.localizedMessage ?: failure.javaClass.simpleName
                runtimeDownloadError = message
                if (!anyRuntimeInstalled) openRuntimeSetup()
                else notify(message)
            } finally {
                runtimeDownloadingMajor = null
            }
        }
    }

    val needsRuntimeSetup get() = state.has("runtimeAvailability") && !state.optBoolean("runtime") &&
        state.libraryString("tml").isNotEmpty() && state.libraryString("terraria").isNotEmpty() &&
        !state.optBoolean("peContentMismatch")
    val runtimeStatus get() = when {
        !state.has("runtimeAvailability") -> "Checking the runtime…"
        isDownloadingDotnetRuntime -> state.optString("message").ifBlank { "Downloading .NET runtime…" }
        state.optBoolean("runtime") -> ".NET " + state.optString("effectiveRuntime")
        canDownloadDotnetRuntime -> ".NET runtime not downloaded"
        else -> "Runtime assets missing"
    }

    fun startGuidedSetup() {
        val tml = state.libraryString("tml")
        val mismatch = state.optBoolean("peContentMismatch")
        when {
            needsRuntimeSetup && canDownloadDotnetRuntime -> {
                guidedSetupStage = GuidedSetupStage.Idle
                openRuntimeSetup()
            }
            tml.isEmpty() || mismatch -> chooseGuidedTml()
            state.libraryString("terraria").isEmpty() -> advanceGuidedSetupToAssets()
            needsRuntimeSetup -> {
                guidedSetupStage = GuidedSetupStage.Idle
                settingSection = "Performance and runtime"
                navigate("settings")
                notify(runtimeStatus)
            }
            else -> {
                guidedSetupStage = GuidedSetupStage.Idle
                goHome()
            }
        }
    }

    fun chooseGuidedTml() {
        guidedSetupStage = GuidedSetupStage.ChooseTml
        navigate("versions")
    }

    fun onGuidedTmlReady() {
        if (guidedSetupStage != GuidedSetupStage.ChooseTml && guidedSetupStage != GuidedSetupStage.DownloadingTml) return
        if (state.libraryString("terraria").isNotEmpty() && !state.optBoolean("peContentMismatch")) {
            guidedSetupStage = GuidedSetupStage.Idle
            goHome()
            notify(if (state.optBoolean("ready")) "Game setup complete — ready to play!" else runtimeStatus)
        } else {
            advanceGuidedSetupToAssets()
        }
    }

    fun advanceGuidedSetupToAssets() {
        guidedSetupStage = GuidedSetupStage.CheckingPe
        gameTab = "terraria"
        navigate("games")
        run {
            try {
                val inspection = request("terraria.mobile.inspect") as JSONObject
                if (guidedSetupStage != GuidedSetupStage.CheckingPe) return@run
                val packages = inspection.optJSONArray("packages").objects()
                val compatible = packages.filter { it.optString("status") == "unity" }
                val detected = compatible.singleOrNull()
                if (detected != null && inspection.libraryString("targetTml").isNotEmpty()) {
                    startGuidedAndroidSetup(detected)
                } else {
                    guidedSetupStage = GuidedSetupStage.ManualAssets
                    if (compatible.isEmpty()) notify("No compatible Terraria PE detected. Choose Steam, GOG, or local import to add game assets.")
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (guidedSetupStage == GuidedSetupStage.CheckingPe) {
                    guidedSetupStage = GuidedSetupStage.ManualAssets
                }
            }
        }
    }

    fun startGuidedAndroidSetup(pkg: JSONObject) {
        guidedSetupStage = GuidedSetupStage.ManualAssets
        run {
            request("terraria.mobile.use", params("packageName" to pkg.getString("packageName")))
            if (guidedSetupStage == GuidedSetupStage.ManualAssets) {
                guidedSetupStage = GuidedSetupStage.Idle
                goHome()
            }
        }
    }

    fun cancelGuidedSetup() {
        guidedSetupStage = GuidedSetupStage.Idle
    }
    var patchScope by mutableStateOf("game")
    var settingSection by mutableStateOf("Performance and runtime")
    val launchHistory = mutableStateListOf<String>()
    private var currentDetail by mutableStateOf("")
    var launchDetail: String
        get() = currentDetail
        set(value) {
            currentDetail = value
            if (value.isNotBlank() && launchHistory.lastOrNull() != value) {
                if (launchHistory.size >= 50) launchHistory.removeAt(0)
                launchHistory.add(value)
            }
            if (handoff && value.isNotBlank()) launchStage = 3
        }
    var launchStage by mutableIntStateOf(0)
    var launchProgressPercent by mutableIntStateOf(0)
    var modLoad by mutableStateOf<ModLoadSnapshot?>(null)
    var launchModsDir by mutableStateOf("")
    var handoff by mutableStateOf(false)
    var launchError by mutableStateOf("")
    var lastLaunch = JSONObject()
    fun finishLaunch() {
        launching = false
        launchProgressPercent = 0
        modLoad = null
        launchModsDir = ""
        missingPe = false
        handoff = false
        launchError = ""
    }

    var launching by mutableStateOf(false)
    var missingPe by mutableStateOf(false)
    var returnToGame by mutableStateOf<(() -> Unit)?>(null)
    val pages = mutableStateListOf("home")
    val page get() = pages.last()
    val preferences get() = state.optJSONObject("preferences") ?: JSONObject()
    val language get() = preferences.resolvedLanguage(activity.resources.configuration.locales[0].toLanguageTag())
    private val strings = LauncherStrings(activity.resources)
    override fun t(source: String): String = strings.translate(language, source)

    // Resolve XML strings against the launcher selection, not the device's default locale.
    private val resourcesByLanguage = mutableMapOf<String, Resources>()
    fun localizedString(@StringRes id: Int): String = resourcesByLanguage.getOrPut(language) {
        LauncherSettings(activity).localizedContext(preferences).resources
    }.getString(id)

    var toast by mutableStateOf("")
        private set
    private var toastTimer: Job? = null
    fun notify(message: String, kind: String = "Notices") {
        record(message, kind)
        toast = t(message)
        toastTimer?.cancel()
        toastTimer = activity.lifecycleScope.launch {
            delay(3000)
            toast = ""
        }
    }
    fun navigate(page: String) {
        if (guidedSetupStage == GuidedSetupStage.ChooseTml && page != "versions" && page != "installed-versions") {
            cancelGuidedSetup()
        } else if (guidedSetupStage == GuidedSetupStage.ManualAssets && page == "home") {
            cancelGuidedSetup()
        }
        if (page == this.page) return
        val group = mainRailRoute(page)
        if (group in setOf("mods", "manage") && mainRailRoute(this.page) == group) {
            pages[pages.lastIndex] = page
            return
        }
        val index = pages.indexOf(page)
        if (index >= 0) while (pages.lastIndex > index) pages.removeAt(pages.lastIndex)
        else pages.add(page)
    }
    fun back() {
        if (pages.size > 1) pages.removeAt(pages.lastIndex)
        if (guidedSetupStage == GuidedSetupStage.ChooseTml && page !in setOf("versions", "installed-versions")) cancelGuidedSetup()
    }
    suspend fun request(method: String, params: JSONObject = JSONObject()): Any = dispatch(method, params)
    var lowRamWarning by mutableStateOf<LowRamWarning?>(null)
    private var lowRamDismissed = false
    var perfFixesConflict by mutableStateOf<PerfFixesConflictWarning?>(null)
    private var perfFixesConflictDismissed = false
    fun proceedAfterPerfFixesConflict(disableMod: Boolean) {
        val warning = perfFixesConflict ?: return
        perfFixesConflict = null
        perfFixesConflictDismissed = true
        run {
            if (disableMod) {
                try {
                    request("mods.enable", params("ids" to JSONArray(warning.modIds), "enabled" to false))
                    notify(t("Disabled \"{mods}\" mod, launching…").replace("{mods}", warning.modNames.joinToString(t(", "))))
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { notify("Failed to disable mod; continuing launch") }
            }
            action("launch", warning.args)
        }
    }
    fun disablePerfFixesMod(modIds: List<String>, modNames: List<String>) {
        if (modIds.isEmpty()) return
        perfFixesConflict = null
        perfFixesConflictDismissed = false
        run {
            request("mods.enable", params("ids" to JSONArray(modIds), "enabled" to false))
            notify(t("Disabled \"{mods}\" mod").replace("{mods}", modNames.joinToString(t(", "))))
        }
    }
    fun proceedAfterWarning(optimize: Boolean) {
        val warning = lowRamWarning ?: return
        lowRamWarning = null
        lowRamDismissed = true
        run {
            if (optimize) {
                try {
                    enableLowMemory()
                    notify("Low-RAM optimization enabled, launching…")
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { notify("Could not save low-RAM settings; launching anyway") }
            }
            action("launch", warning.args)
        }
    }
    suspend fun enableLowMemory() {
        val patch = params("textureMemorySaving" to true, "managedMemoryMode" to "aggressive")
        val currentRenderer = preferences.optString("rendererPlugin", "native").ifBlank { "native" }
        if (currentRenderer !in setOf("native", "vulkan")) {
            patch.put("rendererPlugin", "native")
        }
        request("settings.save", params("preferences" to patch))
    }
    fun action(method: String, params: JSONObject = JSONObject()) = run {
        if (method == "mods.enable" || method == "patches.toggle") {
            perfFixesConflictDismissed = false
        }
        if (method == "launch") {
            if (launching || state.optBoolean("launchBlocked", state.optBoolean("busy"))) return@run
            if (state.has("runtimeAvailability") && !state.optBoolean("runtime") && canDownloadDotnetRuntime) {
                openRuntimeSetup()
                return@run
            }
            if (!perfFixesConflictDismissed && !params.has("editor")) {
                perfFixesConflict = evaluatePerfFixesConflict(state, params)
                if (perfFixesConflict != null) return@run
            }
            if (!lowRamDismissed && !params.has("editor")) {
                lowRamWarning = evaluateLowRam(activity, state, params)
                if (lowRamWarning != null) return@run
            }
            perfFixesConflictDismissed = false
            lastLaunch = JSONObject(params.toString())
            launchHistory.clear()
            launchError = ""
            launchStage = 0
            launchProgressPercent = 5
            handoff = false
            missingPe = false
            launchDetail = "Checking game assets…"
            launching = true
            try {
                val result = request(method, params) as? JSONObject
                if (!launching) return@run
                missingPe = result?.optBoolean("missingTerrariaPe") == true
                if (missingPe) {
                    launchError = "No supported Terraria mobile edition was found on this device."
                    launchDetail = launchError
                    launching = false
                } else {
                    launchStage = 2
                    launchProgressPercent = maxOf(launchProgressPercent, 22)
                    launchDetail = "Opening the game…"
                    handoff = true
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                launchError = failure.localizedMessage ?: failure.javaClass.simpleName
                launchDetail = launchError
                launching = false
            }
        } else request(method, params)
    }
    override fun run(block: suspend () -> Unit) {
        activity.lifecycleScope.launch {
            try { block() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { notify(failure.localizedMessage ?: failure.javaClass.simpleName) }
        }
    }
    fun save(key: String, value: Any) = action("settings.save", params("preferences" to params(key to value)))
    fun open(url: String) = action("openExternal", params("url" to url))
}
