package app.com.tmlpocket.feature.launcher.actions

import app.com.tmlpocket.feature.launcher.ui.LauncherUi
import app.com.tmlpocket.feature.launcher.ui.RustSettingsState
import app.com.tmlpocket.feature.launcher.ui.TranslationWindow
import app.com.tmlpocket.feature.launcher.ui.evaluatePerfFixesConflict
import org.json.JSONObject

internal fun handleHomeAction(action: String, ui: LauncherUi, rustCfg: RustSettingsState): Boolean {
    when {
        // Home & Runtime
        action == "home.customize" -> ui.rustOverlayCustomize = true
        action == "home.news" -> ui.navigate("news")
        action == "home.help" -> ui.rustLocalModal = "help"
        action == "home.back" -> ui.rustLocalModal = "exit"
        action == "home.runtimeCheck" -> ui.run {
            try {
                ui.applySnapshot(ui.request("refresh") as JSONObject)
                ui.rustLocalModal = "runtimeCheck"
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                ui.rustLocalModal = "runtimeCheckError:${failure.localizedMessage.orEmpty()}"
            }
        }
        action == "files.permission" -> ui.action("files.permission")
        action == "launch" -> ui.action("launch")
        action == "guidedSetup" -> ui.startGuidedSetup()
        action == "perfFixes.disableBanner" -> {
            evaluatePerfFixesConflict(ui.state)?.let { conflict ->
                ui.disablePerfFixesMod(conflict.modIds, conflict.modNames)
            }
        }
        action == "runtime.openSetup" -> ui.openRuntimeSetup()
        action == "runtime.dismissSetup" -> ui.dismissRuntimeSetup()
        action == "runtime.component:10" || action == "runtime.component:11" ->
            ui.startDotnetRuntimeDownload(action.substringAfter(':'), selectForGame = false)
        action.startsWith("translation.visible:") -> rustCfg.translationWindow = TranslationWindow.parse(action)
        action == "translation.view" -> {
            if (rustCfg.translationPage == ui.page && rustCfg.translationLabel in setOf("Show original", "Show translation")) {
                rustCfg.translationOriginal = !rustCfg.translationOriginal
            }
        }
        action in setOf("translation.import", "translation.delete", "translation.on", "translation.off",
            "translation.edit", "translation.clear", "translation.export", "translation.exportPack",
            "translation.importCorrections", "translation.target", "translation.manage") -> {
            if (!rustCfg.translationBusy && rustCfg.translationAction.isEmpty()) rustCfg.translationAction = action
        }
        action in setOf("settings.font", "settings.icon", "settings.loading") ->
            rustCfg.appearanceSheet = action.substringAfter('.')
        action == "runtime.download:10" -> ui.startDotnetRuntimeDownload("10")
        action == "runtime.download:11" -> ui.startDotnetRuntimeDownload("11")
        action == "cancel" -> {
            if (rustCfg.updateDownloadActive) rustCfg.cancelLauncherUpdateDownload()
            else ui.action("cancel")
        }
        else -> return false
    }
    return true
}
