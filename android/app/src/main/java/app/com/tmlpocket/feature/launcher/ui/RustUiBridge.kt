package app.com.tmlpocket.feature.launcher.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.util.Log
import android.view.Surface
import androidx.core.content.ContextCompat
import app.com.tmlpocket.R
import app.com.tmlpocket.core.platform.loadNativeLibrary
import app.com.tmlpocket.feature.game.GameCrashReports
import app.com.tmlpocket.feature.launcher.protocol.LauncherStateWriter
import app.com.tmlpocket.feature.patches.PatchRepository
import app.com.tmlpocket.feature.settings.LauncherAppIcon
import app.com.tmlpocket.feature.settings.launcherThemeMode
import app.com.tmlpocket.feature.settings.launcherThemeStyle
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.DateFormat
import java.util.Date
import kotlin.math.ceil
import org.json.JSONArray
import org.json.JSONObject

/**
 * Thin JNI bridge to `libtml_ui.so` (`tml-launcher-ui-rs` OpenGL ES 3.0 Liquid Glass UI engine).
 * Implements binary state protocol v8 covering 100% of Launcher screens (Home, Library, Settings,
 * Controls, Logs, Activity, News, Store, Workshop, Downloads, Mod Projects, First-Run Notice, Crash Report).
 */
internal object RustUiBridge {
    private const val TAG = "tMLRustUI"

    val isLoaded: Boolean = try {
        loadNativeLibrary("tml_ui")
        true
    } catch (error: UnsatisfiedLinkError) {
        Log.w(TAG, "libtml_ui.so unavailable; falling back to Compose UI", error)
        false
    }

    val supportedPages = setOf(
        "home",
        "games",
        "versions",
        "installed-versions",
        "instances",
        "manage",
        "packs",
        "players",
        "worlds",
        "textures",
        "backups",
        "files",
        "patches",
        "settings",
        "storage",
        "about",
        "controls",
        "logs",
        "activity",
        "news",
        "mods",
        "workshop",
        "workshop-resources",
        "steam",
        "gog",
        "downloads",
        "mod-projects",
    )

    @JvmStatic external fun nativeCreate(density: Float): Long
    @JvmStatic external fun nativeDestroy(handle: Long)
    @JvmStatic external fun nativeSetSurface(handle: Long, surface: Surface?): Boolean
    @JvmStatic external fun nativeSetWallpaper(handle: Long, texture: Int, aspect: Float, matrix: FloatArray?): Boolean
    @JvmStatic external fun nativeResize(handle: Long, width: Int, height: Int, density: Float)
    @JvmStatic external fun nativeUploadIcon(handle: Long, iconId: Int, width: Int, height: Int, rgba: ByteArray)
    @JvmStatic external fun nativeUploadThumb(handle: Long, thumbId: Long, width: Int, height: Int, rgba: ByteArray)
    @JvmStatic external fun nativeSetState(handle: Long, stateBytes: ByteArray): Boolean
    @JvmStatic external fun nativeTouch(handle: Long, action: Int, x: Float, y: Float)
    @JvmStatic external fun nativeBack(handle: Long): Boolean
    @JvmStatic external fun nativePrepareFrame(handle: Long, dtSecs: Float): Boolean
    @JvmStatic external fun nativeNeedsRedraw(handle: Long): Boolean
    @JvmStatic external fun nativeRenderFrame(handle: Long, rebuildLayout: Boolean)
    @JvmStatic external fun nativePollTextRequest(handle: Long): ByteArray?
    @JvmStatic external fun nativeUploadTextGlyph(
        handle: Long,
        hash: Long,
        fontPxQ: Int,
        bold: Boolean,
        maxWidthQ: Int,
        maxLines: Int,
        align: Int,
        width: Int,
        height: Int,
        alpha: ByteArray?,
    )
    @JvmStatic external fun nativePollAction(handle: Long): String?

    private data class IconResource(val id: Int, val resId: Int, val monochrome: Boolean, val sizePx: Int)

    private fun iconResources(density: Float): List<IconResource> {
        val ico = (32f * density).toInt().coerceIn(48, 96)
        val logo = (48f * density).toInt().coerceIn(64, 144)
        return listOf(
            IconResource(0, R.drawable.launcher_home, true, ico),
            IconResource(1, R.drawable.launcher_game, true, ico),
            IconResource(2, R.drawable.launcher_mod, true, ico),
            IconResource(3, R.drawable.launcher_wrench, true, ico),
            IconResource(4, R.drawable.launcher_sliders, true, ico),
            IconResource(5, R.drawable.launcher_settings, true, ico),
            IconResource(6, R.drawable.launcher_play, true, ico),
            IconResource(7, R.drawable.launcher_check, true, ico),
            IconResource(8, R.drawable.launcher_chevron, true, ico),
            IconResource(9, R.drawable.launcher_download, true, ico),
            IconResource(10, R.drawable.launcher_info, true, ico),
            IconResource(11, R.drawable.launcher_file, true, ico),
            IconResource(12, R.drawable.launcher_folder, true, ico),
            IconResource(13, R.drawable.launcher_patch, true, ico),
            IconResource(14, R.drawable.launcher_user, true, ico),
            IconResource(15, R.drawable.launcher_close, true, ico),
            IconResource(16, R.drawable.launcher_reset, true, ico),
            IconResource(17, R.drawable.launcher_wallpaper, true, ico),
            IconResource(19, R.drawable.launcher_terraria, false, logo),
            IconResource(20, R.drawable.launcher_tmodloader, false, logo),
            IconResource(21, R.drawable.library_steam_brand, true, logo),
            IconResource(22, R.drawable.library_gog_brand, true, logo),
            IconResource(23, R.drawable.library_terraria_mobile, false, logo),
            IconResource(24, R.drawable.launcher_plus, true, ico),
            IconResource(25, R.drawable.launcher_trash, true, ico),
            IconResource(26, R.drawable.launcher_search, true, ico),
            IconResource(27, R.drawable.library_lock, true, ico),
            IconResource(28, R.drawable.library_unlock, true, ico),
            IconResource(29, R.drawable.launcher_arrow, true, ico),
            IconResource(30, R.drawable.launcher_export, true, ico),
            IconResource(31, R.drawable.launcher_chart, true, ico),
            IconResource(32, R.drawable.launcher_joystick, true, ico),
            IconResource(33, R.drawable.launcher_layout, true, ico),
            IconResource(34, R.drawable.launcher_copy, true, ico),
            IconResource(35, R.drawable.launcher_pocket_launcher, false, logo),
            IconResource(36, R.drawable.steam_icon, true, logo),
            IconResource(37, R.drawable.steam_cloud_import, true, ico),
            IconResource(38, R.drawable.steam_lock, true, ico),
            IconResource(39, R.drawable.launcher_language, true, ico),
        )
    }

    fun uploadAllIcons(context: Context, handle: Long, density: Float, logoOnly: Boolean = false) {
        if (!isLoaded || handle == 0L) return
        for (item in iconResources(density)) {
            if (logoOnly && item.id != 35) continue
            runCatching {
                val bmp = if (item.monochrome) {
                    val d = ContextCompat.getDrawable(context, item.resId)?.mutate() ?: return@runCatching
                    val b = Bitmap.createBitmap(item.sizePx, item.sizePx, Bitmap.Config.ARGB_8888)
                    val c = Canvas(b)
                    d.setBounds(0, 0, item.sizePx, item.sizePx)
                    d.colorFilter = PorterDuffColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN)
                    d.draw(c)
                    b
                } else {
                    val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
                    val appIcon = item.id == 35
                    val drawable = if (appIcon) LauncherAppIcon.inAppDrawableRes(LauncherAppIcon.readSavedPreset(context)) else item.resId
                    val custom = if (appIcon) LauncherAppIcon.loadCustomBitmap(context) else null
                    // The launcher owns the cached bitmap. Only recycle our private copy.
                    val decoded = custom?.copy(Bitmap.Config.ARGB_8888, false)
                        ?: BitmapFactory.decodeResource(context.resources, drawable, opts) ?: return@runCatching
                    if (item.sizePx > 0 && (decoded.width > item.sizePx * 2 || decoded.height > item.sizePx * 2)) {
                        val scaled = Bitmap.createScaledBitmap(decoded, item.sizePx, item.sizePx, true)
                        if (scaled !== decoded) decoded.recycle()
                        scaled
                    } else {
                        decoded
                    }
                }
                try {
                    val rgba = bitmapToStraightRgba(bmp, item.monochrome)
                    nativeUploadIcon(handle, item.id, bmp.width, bmp.height, rgba)
                } finally {
                    bmp.recycle()
                }
            }.onFailure { Log.w(TAG, "Failed to upload icon ${item.id}", it) }
        }
    }

    internal fun bitmapToStraightRgba(bmp: Bitmap, pureWhiteAlpha: Boolean): ByteArray {
        val w = bmp.width
        val h = bmp.height
        val buf = ByteBuffer.allocate(w * h * 4)
        bmp.copyPixelsToBuffer(buf)
        val out = buf.array()
        var i = 0
        val n = out.size
        if (pureWhiteAlpha) {
            while (i + 3 < n) {
                val a = out[i + 3].toInt() and 0xFF
                if (a == 0) {
                    out[i] = 0
                    out[i + 1] = 0
                    out[i + 2] = 0
                } else {
                    out[i] = 0xFF.toByte()
                    out[i + 1] = 0xFF.toByte()
                    out[i + 2] = 0xFF.toByte()
                }
                i += 4
            }
        } else {
            while (i + 3 < n) {
                val a = out[i + 3].toInt() and 0xFF
                if (a in 1..254) {
                    out[i] = (((out[i].toInt() and 0xFF) * 255) / a).coerceAtMost(255).toByte()
                    out[i + 1] = (((out[i + 1].toInt() and 0xFF) * 255) / a).coerceAtMost(255).toByte()
                    out[i + 2] = (((out[i + 2].toInt() and 0xFF) * 255) / a).coerceAtMost(255).toByte()
                }
                i += 4
            }
        }
        return out
    }

    fun servicePendingTextRequests(handle: Long, paint: TextPaint, font: Typeface): Boolean {
        if (!isLoaded || handle == 0L) return false
        var uploadedAny = false
        while (true) {
            val req = nativePollTextRequest(handle) ?: break
            if (req.size < 23) break
            val bb = ByteBuffer.wrap(req).order(ByteOrder.LITTLE_ENDIAN)
            val hash = bb.long
            val fontPxQ = bb.short.toInt() and 0xFFFF
            val bold = bb.get().toInt() != 0
            val maxWidthQ = bb.short.toInt() and 0xFFFF
            val maxLines = bb.get().toInt() and 0xFF
            val align = bb.get().toInt() and 0xFF
            val fontPx = bb.float
            val textLen = bb.int
            if (textLen < 0 || 23 + textLen > req.size) continue
            val text = String(req, 23, textLen, Charsets.UTF_8)

            paint.reset()
            paint.flags = Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG
            paint.color = Color.WHITE
            paint.textSize = fontPx.coerceIn(8f, 220f)
            paint.typeface = if (bold) Typeface.create(font, Typeface.BOLD) else font

            val maxW = maxWidthQ.coerceIn(1, 4092)
            val layoutAlign = when (align) {
                1 -> Layout.Alignment.ALIGN_CENTER
                2 -> Layout.Alignment.ALIGN_OPPOSITE
                else -> Layout.Alignment.ALIGN_NORMAL
            }
            val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, maxW)
                .setAlignment(layoutAlign)
                .setMaxLines(maxLines.coerceIn(1, 32))
                .setEllipsize(TextUtils.TruncateAt.END)
                .setIncludePad(false)
                .build()

            var maxLineW = 0f
            for (line in 0 until layout.lineCount) {
                val lw = layout.getLineWidth(line)
                if (lw > maxLineW) maxLineW = lw
            }
            val bmpW = if (layout.lineCount <= 1 || (align == 0 && layout.getParagraphDirection(0) >= 0)) {
                ceil(maxLineW.toDouble()).toInt().coerceIn(1, maxW)
            } else {
                maxW.coerceAtLeast(1)
            }
            val bmpH = layout.height.coerceIn(1, 2048)

            val drawLayout = if (layout.lineCount <= 1 && align != 0 && bmpW < maxW) {
                StaticLayout.Builder.obtain(text, 0, text.length, paint, bmpW)
                    .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                    .setMaxLines(1)
                    .setEllipsize(TextUtils.TruncateAt.END)
                    .setIncludePad(false)
                    .build()
            } else {
                layout
            }

            val bmp = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
            try {
                val canvas = Canvas(bmp)
                drawLayout.draw(canvas)
                val pixels = IntArray(bmpW * bmpH)
                bmp.getPixels(pixels, 0, bmpW, 0, 0, bmpW, bmpH)
                val alpha = ByteArray(pixels.size)
                for (i in pixels.indices) {
                    alpha[i] = (pixels[i] ushr 24).toByte()
                }
                nativeUploadTextGlyph(handle, hash, fontPxQ, bold, maxWidthQ, maxLines, align, bmpW, bmpH, alpha)
                uploadedAny = true
            } finally {
                bmp.recycle()
            }
        }
        return uploadedAny
    }

    private fun routeIconId(route: String): Int = when (route) {
        "home" -> 0
        "games", "versions", "instances" -> 1
        "mods", "workshop" -> 2
        "manage" -> 3
        "controls" -> 4
        "settings", "about" -> 5
        "downloads", "tasks", "browse" -> 9
        "logs", "news" -> 11
        "patches" -> 13
        "accounts", "steam", "gog" -> 14
        "activity" -> 16
        "workshop-resources" -> 17
        else -> 12
    }

    private fun railIndexFor(page: String): Int = when (mainRailRoute(page)) {
        "home" -> 0
        "games" -> 1
        "mods" -> 2
        "manage" -> 3
        "controls" -> 4
        "settings" -> 5
        else -> 0
    }

    private fun releaseChannelLabel(ui: LauncherUi, index: JSONObject, version: String): String {
        val release = index.optJSONObject(version.trim().trimStart('v', 'V')) ?: return ui.t("Unknown release channel")
        val channel = ui.t(if (release.optBoolean("preview")) "Preview" else "Stable")
        return listOf(channel, release.optString("published")).filter(String::isNotEmpty).joinToString(" · ")
    }

    private fun modSideLabel(mod: JSONObject): String = when (mod.optInt("side", -1)) {
        0 -> "Both"
        1 -> "Client"
        2 -> "Server"
        3 -> "NoSync"
        else -> mod.optString("side").takeIf { it.isNotBlank() && it.toIntOrNull() == null } ?: "Both"
    }

    /**
     * Packs the complete launcher snapshot into binary protocol v8.
     */
    fun packState(
        context: Context,
        ui: LauncherUi,
        lib: RustLibraryState,
        cfg: RustSettingsState,
        store: RustStoreState,
        noticeAccepted: Boolean,
        pendingCrash: GameCrashReports.Report?,
        systemDark: Boolean,
        activeDownloadsCount: Int,
        localModal: String?,
        activeSearchKey: String = "",
        translations: TranslationResult = TranslationResult(),
    ): ByteArray {
        val state = ui.state
        val prefs = ui.preferences
        val page = ui.page
        val w = LauncherStateWriter()

        val skinCode = when (prefs.launcherThemeStyle) {
            "tml" -> 1
            "liquid" -> 0
            else -> 2
        }
        val dark = when (prefs.launcherThemeMode) {
            "dark", "tml" -> true
            "light" -> false
            else -> systemDark
        }
        val screenMode = when {
            !noticeAccepted -> 22
            ui.runtimeDownloadScreenVisible || cfg.updateDownloadActive -> 1
            else -> when (page) {
                "games" -> 2
                "versions" -> 3
                "installed-versions" -> 4
                "instances" -> 5
                "manage" -> 6
                "packs" -> 7
                "players" -> 8
                "worlds" -> 9
                "textures" -> 10
                "backups" -> 11
                "files" -> 12
                "patches" -> 13
                "settings", "storage", "about" -> 14
                "gog" -> 24
                "steam" -> 23
                "controls" -> 15
                "logs" -> 16
                "activity" -> 17
                "news" -> 18
                "mods", "workshop", "workshop-resources" -> 19
                "downloads" -> 20
                "mod-projects" -> 21
                else -> 0
            }
        }

        // Priority-ordered modals
        var modalKind = 0
        var modalTitle = ""
        var modalBody = ""
        var modalCancel = ""
        var modalSecondary = ""
        var modalPrimary = ""

        if (screenMode != 1 && screenMode != 22) {
            val missingDepPrompt = store.pendingMissingDepInstall(ui)
            when {
                pendingCrash != null -> {
                    modalKind = 8
                    modalTitle = ui.t("Game Crashed Last Time")
                    modalBody = pendingCrash.text.lines().take(28).joinToString("\n")
                    modalCancel = ui.t("Close")
                    modalSecondary = ui.t("Copy report")
                    modalPrimary = ui.t("Share diagnostic ZIP")
                }
                ui.launchError.isNotEmpty() -> {
                    modalKind = 4
                    modalTitle = ui.t("Unable to launch")
                    modalBody = ui.t(ui.launchError)
                    modalCancel = ui.t("Back to launcher")
                    modalSecondary = ui.t("View logs")
                    modalPrimary = ui.t(
                        when {
                            ui.missingPe -> "Open Google Play"
                            ui.launchError.contains("Steam") -> "Open Steam"
                            else -> "Try again"
                        },
                    )
                }
                ui.showRuntimeSetupDialog -> modalKind = 1
                ui.perfFixesConflict != null -> {
                    val c = ui.perfFixesConflict!!
                    val modsLabel = c.modNames.joinToString(ui.t(", "))
                    modalKind = 2
                    modalTitle = ui.t("PerformanceFixes Mod Conflict")
                    modalBody = ui.t("The \"{mods}\" mod is enabled and will conflict with the launcher's built-in local performance fixes.").replace("{mods}", modsLabel) +
                        "\n\n" +
                        ui.t("The launcher already includes the PerformanceFixes optimizations locally. Keeping the mod enabled may cause duplicate hooks, crashes, or lower FPS. It is recommended to disable the mod before launching, or you can continue anyway.")
                    modalCancel = ui.t("Cancel")
                    modalSecondary = ui.t("Continue Anyway")
                    modalPrimary = ui.t("Disable Mod & Launch")
                }
                ui.lowRamWarning != null -> {
                    val lw = ui.lowRamWarning!!
                    val msg = if (lw.names.isNotEmpty()) {
                        "This device has ~{ramGb} GB RAM with heavy mods ({mods}) enabled while ASTC texture compression is OFF. Android may close the game mid-load due to low memory."
                    } else {
                        "This device has ~{ramGb} GB RAM with {count} mods enabled while ASTC texture compression is OFF. Android may close the game mid-load due to low memory."
                    }
                    modalKind = 3
                    modalTitle = ui.t("Low-RAM Launch Warning")
                    modalBody = ui.t("Detected ~{ramGb} GB RAM with heavy mods enabled").replace("{ramGb}", lw.gb) +
                        "\n\n" +
                        ui.t(msg).replace("{ramGb}", lw.gb).replace("{count}", lw.count.toString())
                            .replace("{mods}", lw.names.joinToString(ui.t(", ")))
                    modalCancel = ui.t("Cancel")
                    modalSecondary = ui.t("Launch Anyway")
                    modalPrimary = ui.t("Optimize & Launch")
                }
                localModal == "runtimeCheck" -> {
                    val missing = ui.t("Missing or failed verification")
                    modalKind = 5
                    modalTitle = ui.t("Check runtime environment")
                    modalBody = ui.t("Checks the assets installed on this device.") + "\n\n" +
                        "Terraria: ${state.libraryString("terraria").ifBlank { missing }}\n" +
                        "tModLoader: ${state.libraryString("tml").ifBlank { missing }}\n" +
                        "${ui.t("Android runtime")}: ${ui.t(ui.runtimeStatus)}\n" +
                        "${ui.t("Launch")}: ${ui.t(if (state.optBoolean("ready")) "Assets are ready. Dependencies will be checked again at launch." else "Set up the required assets first")}"
                    modalPrimary = ui.t("Close")
                }
                localModal?.startsWith("runtimeCheckError:") == true -> {
                    modalKind = 5
                    modalTitle = ui.t("Check failed")
                    modalBody = ui.t(localModal.removePrefix("runtimeCheckError:"))
                    modalPrimary = ui.t("Close")
                }
                localModal == "exit" -> {
                    modalKind = 6
                    modalTitle = ui.t("Exit launcher")
                    modalBody = if (state.optBoolean("busy")) ui.t("Closing the launcher will cancel the current operation. Let it finish or cancel it in Downloads and tasks.") else ""
                    modalCancel = ui.t("Cancel")
                    modalPrimary = if (!state.optBoolean("busy")) ui.t("Exit") else ""
                }
                localModal == "help" -> {
                    modalKind = 7
                    modalTitle = ui.t("Instructions")
                    modalBody = ui.t(
                        when (page) {
                            "home", "games" -> "Add assets from Steam, GOG, or the Android edition"
                            "mods", "workshop" -> "Check that your Terraria, tModLoader, and mod versions are compatible before importing them."
                            else -> "Export backups outside the launcher folder before reinstalling or clearing app data. Shared storage keeps only characters, worlds and mod files."
                        },
                    )
                    modalPrimary = ui.t("Close")
                }
                localModal?.startsWith("updateAvail:") == true -> {
                    val rest = localModal.removePrefix("updateAvail:")
                    val sep = rest.indexOf('\u001f')
                    val tag = if (sep >= 0) rest.substring(0, sep) else rest
                    val body = if (sep >= 0) rest.substring(sep + 1) else ""
                    modalKind = 5
                    modalTitle = "${ui.t("Update Available")} · $tag"
                    modalBody = body
                    modalCancel = ui.t("Remind me later")
                    modalSecondary = "GitHub"
                    modalPrimary = ui.t("Update Now")
                }
                localModal?.startsWith("updateDownloadError:") == true -> {
                    modalKind = 5
                    modalTitle = ui.t("Update Download Failed")
                    modalBody = ui.t(localModal.removePrefix("updateDownloadError:"))
                    modalCancel = ui.t("Close")
                    modalSecondary = "GitHub"
                    modalPrimary = ui.t("Retry download")
                }
                localModal == "updatePermNeeded" -> {
                    modalKind = 5
                    modalTitle = ui.t("Update Ready to Install")
                    modalBody = ui.t("Please allow installing apps from this launcher; installation will continue automatically once granted.")
                    modalCancel = ui.t("Cancel")
                    modalPrimary = ui.t("Grant Install Permission")
                }
                localModal?.startsWith("updateLatest:") == true -> {
                    modalKind = 5
                    modalTitle = ui.t("Already up to date")
                    modalBody = localModal.removePrefix("updateLatest:")
                    modalPrimary = ui.t("Close")
                }
                localModal?.startsWith("updateError:") == true -> {
                    modalKind = 5
                    modalTitle = ui.t("Update check failed")
                    modalBody = ui.t(localModal.removePrefix("updateError:"))
                    modalPrimary = ui.t("Close")
                }
                missingDepPrompt != null -> {
                    val deps = missingDepPrompt.second
                    modalKind = 9
                    modalTitle = ui.t("Download required mods")
                    modalBody = deps.joinToString("\n") { dep ->
                        listOf(dep.optString("title", dep.optString("name")), dep.optString("requiredVersion"))
                            .filter(String::isNotBlank).joinToString(" · ")
                    }
                    modalCancel = ui.t("Not now")
                    modalPrimary = ui.t("Download all")
                }
            }
        }

        // Top Bar Chrome
        val section = mainRailRoute(page)
        val manageSection = section == "manage"
        val modsSection = section == "mods"
        val pageTitle = ui.t(if (manageSection || modsSection) destinations[section].orEmpty() else destinations[page].orEmpty())
        val canGoBack = page !in mainRail.map { it.first }
        val topTabs: List<Triple<String, String, Boolean>> = when {
            page == "games" -> listOf(
                Triple("games.tab:terraria", "Terraria", ui.gameTab != "tml"),
                Triple("games.tab:tml", "tModLoader", ui.gameTab == "tml"),
            )
            modsSection -> listOf(
                Triple("nav:mods", ui.t("Mods"), page == "mods" || page == "workshop"),
                Triple("nav:workshop-resources", ui.t("Resources"), page == "workshop-resources"),
                Triple("nav:mod-projects", ui.t("Develop mods"), page == "mod-projects"),
            )
            manageSection -> listOf(
                Triple("nav:manage", ui.t("Mod management"), page == "manage" || page == "textures"),
                Triple("nav:players", ui.t("Characters"), page == "players"),
                Triple("nav:worlds", ui.t("Manage maps"), page == "worlds"),
                Triple("nav:packs", ui.t("Mod packs"), page == "packs"),
            )
            else -> emptyList()
        }
        val label = cfg.translationLabel.takeIf { cfg.translationPage == page }.orEmpty()
        // Keep a non-interactive slot while the Workshop catalog or its translations load.
        val translationSlotScreen = screenMode in setOf(6, 19, 20)
        val translationTab = if (cfg.translationPackage.activeFor(ui.language) && (translationSlotScreen || label.isNotBlank())) {
            listOf(Triple("translation.view", if (label.isBlank()) "" else ui.t(label), false))
        } else emptyList()
        val topImportLabel = if (page in setOf("manage", "textures", "players", "worlds")) ui.t("Import") else ""
        val returnToGameLabel = if (ui.returnToGame != null) ui.t("Return to game") else ""

        val fontKey = RustLibraryState.thumbHash("font:${prefs.optString("launcherFont", "system")}:${ui.launcherFontVersion}")
        w.header(prefs, fontKey, skinCode, dark, screenMode, modalKind)

        // Shared App Chrome
        w.str(pageTitle)
        w.bool(canGoBack)
        w.u8(railIndexFor(page))
        w.u8(topTabs.size + translationTab.size)
        for ((act, lbl, sel) in topTabs + translationTab) {
            w.str(act)
            w.str(lbl)
            w.bool(sel)
        }
        w.str(topImportLabel)
        w.str(returnToGameLabel)
        w.str(ui.toast)
        w.str(ui.t("Cancel"))
        w.str(ui.t("Close"))
        w.str(activeSearchKey)

        // Shared modal & runtime header
        val dlMajor = ui.runtimeDownloadingMajor
            ?: if (state.optString("operation") == "runtime.download11") "11" else "10"
        val prefDotnet = prefs.optString("dotnetRuntime", "10").toIntOrNull() ?: 10
        w.bool(state.optBoolean("busy"))
        w.bool(state.optBoolean("net10DownloadSupported"))
        w.bool(state.optBoolean("net11DownloadSupported"))
        w.bool(state.optBoolean("net10Installed"))
        w.bool(state.optBoolean("net11Installed"))
        w.u8(prefDotnet)
        w.u8(if (dlMajor == "11") 11 else 10)
        w.i32(if (cfg.updateDownloadActive) cfg.updateDownloadProgress else state.optInt("progress", -1))

        if (modalKind == 1) {
            w.str(ui.t("Download .NET Runtime"))
            w.str(ui.t("A .NET runtime is required on first run to launch tModLoader, the game, and store features. Choose which version to download:"))
            w.str(ui.t("Smaller download with proven mod compatibility. Recommended for most devices."))
            w.str(ui.t("Official Android ARM64 next-generation CoreCLR runtime for trying the latest runtime improvements."))
            w.str(ui.t("Installed"))
            w.str(ui.t("Recommended"))
            w.str(ui.runtimeDownloadError?.let { ui.t(it) }.orEmpty())
            w.str(ui.t("Later"))
            w.str(if (ui.runtimeDownloadError != null) ui.t("Retry download") else ui.t("Download .NET {version}").replace("{version}", "10"))
            w.str(if (ui.runtimeDownloadError != null) ui.t("Retry download") else ui.t("Download .NET {version}").replace("{version}", "11"))
        } else if (modalKind != 0) {
            w.str(modalTitle)
            w.str(modalBody)
            w.str(modalCancel)
            w.str(modalSecondary)
            w.str(modalPrimary)
        }

        // Screen-specific payload
        when (screenMode) {
            1 -> if (cfg.updateDownloadActive) {
                w.str(cfg.updateDownloadStatus)
                w.str(cfg.updateDownloadDetail)
                w.str(ui.t("Cancel download"))
            } else {
                packDotnetDownload(w, ui, dlMajor)
            }
            0 -> packHome(w, ui, activeDownloadsCount)
            2 -> packGames(w, ui, lib)
            3 -> packCatalog(w, ui, lib, canCollapse = false)
            4 -> packInstalledVersions(w, ui, lib)
            5 -> packInstances(w, ui)
            6 -> packMods(w, ui, lib, translations)
            7 -> packPacks(w, ui, lib)
            8, 9 -> packSaves(w, ui, lib, context, isPlayer = screenMode == 8)
            10 -> packTextures(w, ui, lib, translations)
            11 -> packBackups(w, ui, lib)
            12 -> packFiles(w, ui)
            13 -> packPatches(w, ui, lib)
            14 -> RustSettingsPacker.packSettings(w, context, ui, lib, cfg)
            24 -> RustStorePacker.packGog(w, ui, store, context.resources.configuration.screenWidthDp)
            15 -> RustSettingsPacker.packControls(w, ui, cfg)
            16 -> RustSettingsPacker.packLogs(w, ui, cfg)
            17 -> RustSettingsPacker.packActivity(w, ui, cfg)
            18 -> RustSettingsPacker.packNews(w, ui, cfg)
            19 -> RustStorePacker.packWorkshop(w, ui, store, translations)
            20 -> RustStorePacker.packDownloads(w, ui, translations)
            21 -> RustStorePacker.packModProjects(w, context, ui, store)
            22 -> RustStorePacker.packNotice(w, ui, store)
            23 -> RustStorePacker.packSteam(w, ui, store, context.resources.configuration.screenWidthDp)
        }

        return w.toByteArray()
    }

    private fun packDotnetDownload(w: LauncherStateWriter, ui: LauncherUi, dlMajor: String) {
        val rawDlMsg = ui.state.optString("message")
        val defaultDlStatus = if (dlMajor == "11") "Downloading .NET 11 runtime" else "Downloading .NET 10 runtime"
        val dlStatus = ui.t(if (rawDlMsg.isBlank() || rawDlMsg == "Processing…") defaultDlStatus else rawDlMsg)
        val dlSub = if (dlMajor == "11") ".NET 11 (11.0.0) · ~38 MB" else ".NET 10 (10.0.4) · ~21 MB"
        w.download(dlStatus, dlSub, ui.t("Cancel download"))
    }

    private fun packHome(w: LauncherStateWriter, ui: LauncherUi, activeDownloadsCount: Int) {
        val state = ui.state
        val prefs = ui.preferences
        val tmlVersion = state.libraryString("tml")
        val terrariaVersion = state.libraryString("terraria")
        val peMismatch = state.optBoolean("peContentMismatch")
        val gameReady = state.optBoolean("ready")
        val terrariaReady = terrariaVersion.isNotBlank()
        val tmlReady = tmlVersion.isNotBlank() && !peMismatch
        val runtimeReady = state.optBoolean("runtime")
        val readyCount = (if (terrariaReady) 1 else 0) + (if (tmlReady) 1 else 0) + (if (runtimeReady) 1 else 0)
        val canPrepareAssets = !gameReady && tmlVersion.isNotEmpty() && !peMismatch &&
            terrariaVersion.isEmpty() && ui.terrariaResourceReady
        val missingRuntime = state.has("runtimeAvailability") && !ui.anyRuntimeInstalled && ui.canDownloadDotnetRuntime
        val perfConflict = evaluatePerfFixesConflict(state)
        val modsArr = state.optJSONArray("mods").objects()
        val source = state.libraryString("terrariaSource")
        val sourceName = when (source) {
            "android" -> ui.t("Android edition")
            "gog" -> "GOG"
            else -> "Steam"
        }
        val selectedInst = state.optJSONArray("instances").objects()
            .find { it.optString("id") == state.optString("activeInstance") }
        val rawInstName = selectedInst?.optString("name").orEmpty().ifBlank { "Game instances" }
        val instName = if (rawInstName == "Default instance" || rawInstName == "Game instances") ui.t(rawInstName) else rawInstName
        val playLabel = ui.t(
            when {
                gameReady -> "Launch game"
                ui.isDownloadingDotnetRuntime -> "Downloading"
                ui.needsRuntimeSetup -> "Runtime"
                else -> "Prepare game"
            },
        )
        val quickIds = prefs.optJSONArray("quickTools")?.libraryStrings() ?: listOf("mods", "browse", "controls", "storage")

        w.bool(state.optBoolean("storageGranted"))
        w.bool(gameReady)
        w.bool(state.optBoolean("launchBlocked", state.optBoolean("busy")))
        w.bool(terrariaReady)
        w.bool(tmlReady)
        w.bool(runtimeReady)
        w.bool(canPrepareAssets)
        w.bool(missingRuntime)
        w.bool(perfConflict != null)
        w.bool(ui.isDownloadingDotnetRuntime)
        w.bool(ui.needsRuntimeSetup)
        w.i32(modsArr.count { it.optBoolean("enabled") })
        w.i32(modsArr.size)
        w.i32(activeDownloadsCount)

        w.str(ui.t("Dashboard"))
        w.str(ui.t("Profile overview"))
        w.str(ui.t("Release announcements"))
        w.str(ui.t("Grant access to use shared storage. After a reinstall or clearing app data, only characters, worlds and mod files are kept. Settings and backups are deleted."))
        w.str(ui.t("Grant file access"))
        w.str(ui.t(if (ui.isDownloadingDotnetRuntime) ui.runtimeStatus else "No .NET runtime is installed yet. Download .NET 10 or .NET 11 to launch the game and store features."))
        w.str(ui.t(if (ui.isDownloadingDotnetRuntime) "View progress" else "Download runtime"))
        w.str(
            if (perfConflict != null) {
                ui.t("⚠ \"{mods}\" mod is enabled and conflicts with the launcher's local performance fixes.")
                    .replace("{mods}", perfConflict.modNames.joinToString(ui.t(", ")))
            } else "",
        )
        w.str(ui.t("Disable Mod"))
        w.str(ui.t("Game setup"))
        w.str(ui.t("{ready} / {total} ready").replace("{ready}", readyCount.toString()).replace("{total}", "3"))
        w.str(ui.t("Terraria"))
        w.str(terrariaVersion.takeIf { it.isNotBlank() }?.let { "$it · $sourceName" } ?: ui.t("Add assets from Steam, GOG, or the Android edition"))
        w.str(ui.t("tModLoader"))
        w.str(
            if (peMismatch) {
                ui.t("{version} cannot supply the files required by the converted PE assets. Select another tModLoader version.").replace("{version}", tmlVersion)
            } else {
                tmlVersion.ifBlank { ui.t("Download an official release or import a release ZIP") }
            },
        )
        w.str(ui.t("Runtime"))
        w.str(ui.t(ui.runtimeStatus))
        w.str(ui.t("Shortcuts"))
        w.str(ui.t("Custom"))

        val tools = quickIds.take(4)
        w.u8(tools.size)
        for (id in tools) {
            w.str(id)
            w.u8(routeIconId(id))
            w.str(ui.t(quickLabel(id)))
            w.str(ui.t(quickDetails[id].orEmpty()))
        }

        w.str(ui.t("Profile overview"))
        w.str(tmlVersion.ifBlank { ui.t("No game version installed") })
        w.str(ui.t("Manage"))
        w.str(ui.t("Enabled mods"))
        w.str(ui.t("Control layout packs"))
        w.str(ui.t("Download tasks"))
        w.str(ui.t("Terraria assets"))
        w.str(if (source.isBlank()) ui.t("Add game assets") else listOf(sourceName, terrariaVersion).filter { it.isNotBlank() }.joinToString(" · "))
        w.str(tmlVersion.ifBlank { ui.t("Not yet installed") })
        w.str(instName)
        w.str(playLabel)
        w.str(if (state.isNull("error")) "" else ui.t(state.optString("error")))
    }

    private fun packGames(w: LauncherStateWriter, ui: LauncherUi, lib: RustLibraryState) {
        val state = ui.state
        val ready = !state.optBoolean("busy")
        val resourceReady = ui.terrariaResourceReady
        val installed = state.optJSONArray("installedTerraria").objects()
        val activePackage = state.libraryString("androidPackage")
        val inspection = lib.peInspection
        val packages = inspection?.optJSONArray("packages").objects()
        val compatible = packages.filter { it.optString("status") == "unity" }
        val detected = compatible.firstOrNull { it.optString("packageName") == activePackage } ?: compatible.firstOrNull() ?: packages.firstOrNull()
        val available = compatible.isNotEmpty() && inspection?.libraryString("targetTml").orEmpty().isNotEmpty()

        w.u8(if (ui.gameTab == "tml") 1 else 0)
        w.bool(lib.gamesCatalogExpanded)

        // 3 Editions: Steam, GOG, Android
        w.u8(3)
        val specs = listOf(
            Triple("steam", "Steam", 0x265a89),
            Triple("gog", "GOG", 0x63427c),
            Triple("android", ui.t("Android edition"), 0x246855),
        )
        specs.forEachIndexed { idx, (id, label, accent) ->
            val local = installed.find { it.optString("source") == id }
            val isAndroid = id == "android"
            val version = if (isAndroid) detected?.libraryString("version") else local?.libraryString("version")
            val versionPill = version?.takeIf { it.isNotBlank() }
                ?: ui.t(if (isAndroid && inspection == null) "unknown version" else "Not installed")
            val manageLabel = ui.t(if (isAndroid || local != null) "Manage" else "Install game")
            val priLabel: String
            val priEnabled: Boolean
            val secLabel: String
            val secEnabled: Boolean
            if (!isAndroid) {
                priLabel = ui.t("Sign in to") + " " + label
                priEnabled = ready
                secLabel = ui.t("Local import")
                secEnabled = resourceReady
            } else {
                val active = activePackage.isNotEmpty() && detected?.optString("packageName") == activePackage
                val multiple = compatible.size > 1
                priLabel = ui.t(when {
                    multiple -> "Switch Terraria edition"
                    active -> "In use"
                    else -> "Use Android edition"
                })
                priEnabled = resourceReady && available && (multiple || !active)
                secLabel = ui.t(when {
                    lib.peInspectFailed -> "Could not check the installed package. Scan again."
                    inspection == null -> "Checking the installed app…"
                    available -> if (detected?.optBoolean("prepared") == true) "Android edition assets are ready" else "Assets are initialized when you first launch the game"
                    packages.isEmpty() -> "No supported Terraria mobile edition was found on this device."
                    else -> "This APK has no Terraria PE conversion profile."
                })
                secEnabled = true
            }
            w.str(id)
            w.str(label)
            w.str(versionPill)
            w.str(manageLabel)
            w.bool(ready || resourceReady)
            w.str(priLabel)
            w.bool(priEnabled)
            w.str(secLabel)
            w.bool(secEnabled)
            w.bool(isAndroid)
            w.bool(available)
            w.i32(accent)
            w.u8(21 + idx) // STEAM_BRAND=21, GOG_BRAND=22, TERRARIA_MOBILE=23
        }

        // tML Overview fields
        val tml = state.libraryString("tml")
        val availVers = state.optJSONArray("installedVersions").objects().filter { it.optBoolean("available") }
        w.str(ui.t("tModLoader versions"))
        w.str(if (tml.isEmpty()) ui.t("tModLoader is not installed") else "tModLoader $tml")
        w.str(if (tml.isNotEmpty()) releaseChannelLabel(ui, lib.releaseInfo, tml) else "")
        w.bool(tml.isNotEmpty())
        w.bool(availVers.size > 1)
        w.str(ui.t("Switch version"))
        w.str(ui.t(if (tml.isEmpty()) "Import" else "Manage versions"))
        w.str(ui.t("tModLoader releases"))
        w.str(ui.t("Show downloads"))

        if (lib.gamesCatalogExpanded) {
            packCatalog(w, ui, lib, canCollapse = true)
        }
    }

    private fun packCatalog(w: LauncherStateWriter, ui: LauncherUi, lib: RustLibraryState, canCollapse: Boolean) {
        val visible = lib.orderedCatalogReleases()
        val recommended = if (lib.catalogPinned) null else visible.firstOrNull { !it.first.optBoolean("preview") }?.first
        val activeTml = ui.state.libraryString("tml").trimStart('v', 'V')

        val summary = ui.t(
            if (lib.catalogHasMore) "{matches} matching · {loaded} loaded · More available"
            else "{matches} matching · {loaded} loaded",
        ).replace("{matches}", visible.size.toString()).replace("{loaded}", lib.catalogEntries.size.toString())

        val sortLabel = when (lib.catalogSort) {
            "oldest" -> ui.t("Oldest release first")
            "name" -> ui.t("Version number")
            else -> ui.t("Newest release first")
        }
        val sourceLabel = when (lib.catalogSource) {
            "gitee" -> "Gitee"
            "github" -> "GitHub"
            else -> ui.t("Automatic by region")
        }

        w.str(ui.t("tModLoader releases"))
        w.str(summary)
        w.str(lib.catalogQuery)
        w.u8(when (lib.catalogChannel) { "stable" -> 1; "preview" -> 2; else -> 0 })
        w.u8(when (lib.catalogSort) { "oldest" -> 1; "name" -> 2; else -> 0 })
        w.u8(when (lib.catalogSource) { "gitee" -> 1; "github" -> 2; else -> 0 })
        w.bool(lib.catalogLoading)
        w.bool(lib.catalogPinned)
        w.bool(lib.catalogHasMore)
        w.bool(ui.state.optBoolean("busy"))
        w.str(if (lib.catalogError.isNotEmpty()) ui.t(lib.catalogError) else "")
        w.str(ui.t("All"))
        w.str(ui.t("Stable"))
        w.str(ui.t("Preview"))
        w.str("${ui.t("Sort")}: $sortLabel")
        w.str("${ui.t("Source")}: $sourceLabel")
        w.str(ui.t("Manage versions"))
        w.str(ui.t("Import ZIP"))
        w.str(ui.t("Search game versions"))
        w.str(ui.t("Load more"))
        w.str(ui.t("Retry"))
        w.str(ui.t("Download and install"))
        w.str(ui.t("No matching versions"))
        w.str(ui.t("The release catalogs are unavailable. Download the compatible version below or import a ZIP."))
        w.str(ui.t("Loading official releases…"))
        w.str(ui.t("Hide downloads"))
        w.bool(canCollapse)

        val confirmMsg = ui.t("{size}Official release. Installs separately and becomes the current version. Reinstalling replaces only this version’s files. Your mods and saves are kept.").replace("{size}", "")
        w.i32(visible.size)
        for ((release, order) in visible) {
            val tag = release.optString("tag")
            val id = release.optString("id")
            val size = release.optLong("size")
            val provider = if (id.startsWith("gitee-")) "Gitee" else "GitHub"
            val preview = release.optBoolean("preview")
            val isCurrent = tag.trimStart('v', 'V') == activeTml && activeTml.isNotEmpty()
            val badge = ui.t(when {
                release === recommended -> "Recommended stable release"
                preview -> "Preview"
                else -> "Stable"
            })
            val parts = mutableListOf(tag)
            order.published?.let { parts.add(it.toString().substringBefore('T')) }
            parts.add(provider)
            if (size > 0) parts.add(librarySize(size))
            if (isCurrent) parts.add(ui.t("Current version"))

            w.str(id)
            w.str(tag)
            w.str(release.optString("name").ifBlank { "tModLoader $tag" })
            w.str(parts.joinToString(" · "))
            w.str(badge)
            w.bool(preview)
            w.bool(isCurrent)
            w.str(confirmMsg)
            val queue = ui.storeDownloads
            val task = queue?.matching("download", params("id" to id))
            val live = task?.let { queue.liveTask(it.id) }
            val percent = live?.optInt("progress", -1)?.takeIf { it >= 0 } ?: task?.savedProgress ?: -1
            w.str(when (task?.status) {
                "queued" -> ui.t("Queued")
                "paused" -> ui.t("Paused")
                "running" -> if (percent >= 0) "${percent.coerceAtMost(100)}%" else ui.t("Downloading")
                else -> ""
            })
            w.i32(percent.coerceIn(-1, 100))
        }
    }

    private fun packInstalledVersions(w: LauncherStateWriter, ui: LauncherUi, lib: RustLibraryState) {
        val versions = ui.state.optJSONArray("installedVersions").objects()
        val ready = !ui.state.optBoolean("busy")
        w.bool(ready)
        w.str(ui.t("tModLoader releases"))
        w.str(ui.t("Import ZIP"))
        w.str(ui.t("tModLoader is not installed"))
        w.str(ui.t("Set as launch version"))
        w.str(ui.t("Selected for launch"))
        w.str(ui.t("Uninstall"))
        w.i32(versions.size)
        for (v in versions) {
            val active = v.optBoolean("active")
            val avail = v.optBoolean("available")
            val title = v.optString("version")
            val sub = releaseChannelLabel(ui, lib.releaseInfo, title) + " · " +
                ui.t(if (avail) "Release files verified" else "Files are missing or failed verification. Reinstall this version.")
            val warn = ui.t(
                if (active) "Removes this version’s release files and keeps your saves, mods, and Terraria assets. Another available version will be selected automatically. If none are available, install a version to play again."
                else "Removes this version’s release files and keeps your saves, mods, and Terraria assets. The current launch version stays selected.",
            )
            w.str(v.optString("id"))
            w.str(title)
            w.str(sub)
            w.bool(active)
            w.bool(avail)
            w.str(ui.t("Uninstall {version}?").replace("{version}", title))
            w.str(warn)
        }
    }

    private fun packInstances(w: LauncherStateWriter, ui: LauncherUi) {
        val state = ui.state
        val versions = state.optJSONArray("installedVersions").objects().associate { it.optString("id") to it.optString("version") }
        val entries = state.optJSONArray("instances").objects()
        w.bool(!state.optBoolean("busy"))
        w.str(ui.t("Create instance"))
        w.str(ui.t("Save backups"))
        w.str(ui.t("Switch instance"))
        w.str(ui.t("Rename"))
        w.str(ui.t("Archive instance"))
        w.str(ui.t("Unarchive"))
        w.str(ui.t("Delete instance"))
        w.str(ui.t("Resume deletion"))
        w.str(ui.t("This permanently deletes the characters, worlds, mods, settings and local backups for this instance."))
        w.i32(entries.size)
        for (entry in entries) {
            val id = entry.optString("id")
            val title = entry.optString("name").let { if (id == "default") ui.t(it) else it }
            val active = entry.optBoolean("active")
            val archived = entry.optBoolean("archived")
            val detail = listOfNotNull(
                versions[entry.libraryString("versionId")] ?: state.libraryString("tml").takeIf { active && it.isNotEmpty() },
                ui.t("Active instance").takeIf { active },
                ui.t("Archived").takeIf { archived },
            ).joinToString(" · ")
            w.str(id)
            w.str(title)
            w.str(detail)
            w.bool(active)
            w.bool(archived)
            w.bool(entry.optBoolean("deleting"))
            w.bool(id == "default")
        }
    }

    internal fun visibleMods(ui: LauncherUi, lib: RustLibraryState): List<JSONObject> {
        val mods = ui.state.optJSONArray("mods").objects()
        val matches = lib.modsMatches
        val terms = lib.modsQuery.trim().lowercase().split(Regex("\\s+")).filter(String::isNotBlank)

        return mods.filter { mod ->
            val id = mod.optString("id")
            val fOk = when (lib.modsFilter) {
                "on" -> mod.optBoolean("enabled")
                "off" -> !mod.optBoolean("enabled")
                "updates" -> matches[id]?.optBoolean("update") == true
                else -> true
            }
            if (!fOk) return@filter false
            if (terms.isEmpty()) return@filter true
            val hay = listOf(stripTerrariaAndBbCode(mod.optString("title")), mod.optString("author"), id, modSideLabel(mod))
                .joinToString(" ").lowercase()
            terms.all { hay.contains(it) }
        }.sortedWith(
            compareByDescending<JSONObject> {
                when (lib.modsSort) {
                    "size" -> it.optLong("size")
                    "enabled" -> if (it.optBoolean("enabled")) 1L else 0L
                    "updates" -> if (matches[it.optString("id")]?.optBoolean("update") == true) 1L else 0L
                    "updated" -> it.optLong("changed")
                    else -> 0L
                }
            }.thenBy(String.CASE_INSENSITIVE_ORDER) {
                stripTerrariaAndBbCode(it.optString("title")).ifBlank { it.optString("id") }
            },
        )
    }

    private fun packMods(w: LauncherStateWriter, ui: LauncherUi, lib: RustLibraryState, translations: TranslationResult) {
        val mods = ui.state.optJSONArray("mods").objects()
        val ready = !ui.state.optBoolean("busy")
        val manageable = mods.filter { !it.optBoolean("builtin") && it.libraryString("error").isEmpty() }
        val matches = lib.modsMatches
        val updateCount = mods.count { matches[it.optString("id")]?.optBoolean("update") == true }
        val installCount = lib.pendingModUpdates(ui).size
        val sorted = visibleMods(ui, lib)

        val sortLabel = when (lib.modsSort) {
            "enabled" -> ui.t("Enabled first")
            "size" -> ui.t("Data size")
            "updated" -> ui.t("Recently Updated")
            "updates" -> ui.t("Updates first")
            else -> ui.t("Name")
        }
        val updLabel = when {
            lib.modsCheckingUpdates -> ui.t("Checking")
            installCount > 0 -> "${ui.t("Update all")} ($installCount)"
            else -> ui.t("Check Updates")
        }

        w.bool(ready)
        w.bool(lib.modsCheckingUpdates)
        w.bool(!lib.modsCheckingUpdates && manageable.isNotEmpty())
        w.bool(ready && manageable.isNotEmpty())
        w.bool(updateCount > 0)
        w.i32(updateCount)
        w.bool(lib.modsCompact)
        w.str(lib.modsQuery)
        w.u8(when (lib.modsFilter) { "on" -> 1; "off" -> 2; "updates" -> 3; else -> 0 })
        w.u8(when (lib.modsSort) { "enabled" -> 1; "size" -> 2; "updated" -> 3; "updates" -> 4; else -> 0 })
        w.str(ui.t("Mods"))
        w.str(ui.t("Resources"))
        w.str(ui.t("Search installed mods"))
        w.str(ui.t("All"))
        w.str(ui.t("Enabled"))
        w.str(ui.t("Inactive"))
        w.str(if (updateCount > 0) "${ui.t("Updates available")} ($updateCount)" else ui.t("Updates available"))
        w.str("${ui.t("Sort")}: $sortLabel")
        w.str(updLabel)
        w.str(ui.t("Enable all"))
        w.str(ui.t("Disable All"))
        w.str(ui.t(if (lib.modsCompact) "Card View" else "Compact View"))
        w.str(ui.t(if (mods.isEmpty()) "No local mods yet" else "No matching mods"))
        w.str(ui.t(if (mods.isEmpty()) "Download from the Mod Browser or tap Import in the top-right to add local .tmod files." else "Try different keywords or reset the filters."))
        w.str(ui.t("Reset filters"))
        w.str(ui.t("Setup"))
        w.str(ui.t("All local mods in the current instance will be enabled."))
        w.str(ui.t("All local mods in the current instance will be disabled."))
        w.i32(mods.size)

        w.i32(sorted.size)
        for (mod in sorted) {
            val id = mod.optString("id")
            val title = stripTerrariaAndBbCode(mod.optString("title")).ifBlank { id }
            val author = mod.libraryString("author").ifEmpty { id }
            val ver = mod.libraryString("version").let { if (it.isNotBlank() && !it.startsWith("v", true)) "v$it" else it }
            val builtin = mod.optBoolean("builtin")
            val side = if (builtin) ui.t("Built-in") else modSideLabel(mod)
            val status = when (matches[id]?.optString("status")) {
                "failed" -> ui.t("Workshop query failed")
                "unmatched" -> ui.t("No unique Workshop match")
                "incompatible" -> ui.t("No compatible version")
                else -> ""
            }
            val meta = listOf(status, author, ver, side).filter(String::isNotBlank).joinToString(" · ")
            val match = matches[id]
            val updBadge = if (match?.optBoolean("update") == true && modUpdateTarget(mod, match, title) != null) "↑ ${match.optString("version")}" else ""

            w.str(id)
            w.str(translations.titles[mod.installedTitle(lib)]?.let(::stripTerrariaAndBbCode) ?: title)
            w.str(meta)
            w.str(librarySize(mod.optLong("size")))
            w.str(updBadge)
            w.str(mod.libraryString("error"))
            w.bool(builtin)
            w.bool(mod.optBoolean("enabled"))
            w.u64(lib.modsThumbIds[id] ?: 0L)
        }
    }

    private fun packPacks(w: LauncherStateWriter, ui: LauncherUi, lib: RustLibraryState) {
        val state = ui.state
        val packs = state.optJSONArray("packs").objects()
        val modsOnDevice = state.optJSONArray("mods").objects().filter { it.isNull("error") || it.optString("error").isBlank() }
        val enabledMods = modsOnDevice.filter { it.optBoolean("enabled") && !it.optBoolean("builtin") }
        val ready = !state.optBoolean("busy")
        val q = lib.packsQuery.trim()
        val visible = packs.filter { q.isEmpty() || it.optString("name").contains(q, true) }
            .sortedWith(
                compareByDescending<JSONObject> { if (lib.packsSort == "size") it.optJSONArray("mods")?.length() ?: 0 else 0 }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.optString("name") },
            )

        w.bool(ready)
        w.bool(enabledMods.isNotEmpty())
        w.str(lib.packsQuery)
        w.u8(if (lib.packsSort == "size") 1 else 0)
        w.str(ui.t("Mod packs"))
        w.str(
            ui.t("Matches: {visible} · Local presets: {total}")
                .replace("{visible}", visible.size.toString())
                .replace("{total}", packs.size.toString()),
        )
        w.str(ui.t("Search mod packs"))
        w.str("${ui.t("Sort")}: ${ui.t(if (lib.packsSort == "size") "Mod count" else "Name")}")
        w.str(ui.t("Save mod pack"))
        w.str(ui.t("Share active mods"))
        w.str(ui.t("Import share code"))
        w.str(ui.t("Import JSON"))
        w.str(ui.t("Apply"))
        w.str(ui.t("Share code"))
        w.str(ui.t("Export"))
        w.str(ui.t("Details"))
        w.str(ui.t("Delete preset"))
        w.str(ui.t(if (packs.isEmpty()) "No mod packs yet" else "No matching mod packs"))
        w.str(ui.t(if (packs.isEmpty()) "Save your enabled mod list as a preset you can export and share." else "Try different keywords or reset the filters."))
        w.str(ui.t("Applying this preset checks dependencies before replacing the enabled list. If any mods are missing, the current list stays in place."))
        w.str(ui.t("Deleting this preset keeps your installed mods and saves."))

        w.i32(visible.size)
        for (pack in visible) {
            val name = pack.optString("name")
            val modIds = pack.optJSONArray("mods").libraryStrings()
            w.str(name)
            w.str(ui.t("Mods: {count} · Enabled list preset").replace("{count}", modIds.size.toString()))
            w.i32(modIds.size)
            w.str(modIds.joinToString("\n"))
        }
    }

    private fun packSaves(w: LauncherStateWriter, ui: LauncherUi, lib: RustLibraryState, context: Context, isPlayer: Boolean) {
        val state = ui.state
        val saves = lib.saves
        val ready = saves.target == (state.libraryString("activeInstance") to ui.page)
        val entries = saves.entries.takeIf { ready }.orEmpty()
        val detail = saves.detail.takeIf { ready }
        w.bool(isPlayer)
        w.bool(!saves.loading && !state.optBoolean("busy") && !state.optBoolean("gameRunning"))
        w.str(when {
            saves.error.isNotBlank() -> saves.error
            !ready -> ui.t("Couldn’t read the current instance.")
            saves.loading -> ui.t(if (!isPlayer && detail != null) "Reading map…" else "Reading saves…")
            entries.isEmpty() -> ui.t(if (isPlayer) "No characters in this instance." else "No worlds in this instance.")
            else -> ""
        })
        w.bool(saves.error.isNotEmpty() || !ready)
        w.bool(saves.loading)
        w.bool(ui.language == "zh" && context.resources.configuration.fontScale <= 1.2f)
        w.str(saves.draft)
        val labels = listOf("Inventory", "Piggy Bank", "Safe", "Void Bag", "Defender’s Forge", "Favorite", "Favorited", "Rename", "Delete",
            "View gear", "Difficulty", "Play time", "Created", "Seed", "Size", "Map", "Offline preview",
            "Play as this character, then save and exit to sync character data.", "Refresh", "Item details", "No item", "Coins", "Ammo",
            "Equipped gear", "Read-only", "Full map", "Spawn", "Drag to pan · Pinch to zoom · Double-tap to zoom in", "Confirm deletion",
            if (isPlayer) "Delete character?" else "Delete world?",
            if (isPlayer) "This character and all associated saves will be permanently deleted. This can’t be undone." else "This world and all associated saves will be permanently deleted. This can’t be undone.",
            "Incomplete mod data", "No equipped gear found", "Item description", "View map", "Try on wings", "Reset preview", "Preview only · Save unchanged",
            "Try-on preview", "Game snapshot", "Couldn’t preview wings", "Trying on · Save unchanged", "Wings visible", "Wings hidden", "Wings equipped but not visible",
            "No mod index yet", "No wings detected", "In-game map colors", "Estimated colors · Enter the world, save and exit to sync map colors.",
            "Couldn’t read the map. Check the save file.", "Cancel", "OK", if (isPlayer) "Character name" else "World name",
            "Set bonus", "Some effects haven’t synced yet. Enter a world as this character, then save and exit to update them.", "No additional description.",
            "Hotbar", "Slot", "Quantity", "Source", "Prefix", "Defense points", "Vanilla Terraria", "Wings", "Hidden",
            "Import", "Choose the type of file to import.", "Import mods", "Select one or more local .tmod files", "Import a resource pack", "Terraria resource pack ZIP",
            "Import a mod pack", "Launcher mod pack manifest (JSON)", "Import saves", "Characters, worlds, ZIP files or folders",
            "Choose files", if (isPlayer) ".plr · .tplr · ZIP" else ".wld · .twld · ZIP", "Choose a folder",
            if (isPlayer) "Characters" else "Manage maps")
        w.i32(labels.size)
        labels.forEachIndexed { i, text ->
            w.str(if (i in 1..4) saves.containerNames.getOrNull(i - 1).orEmpty().ifBlank { ui.t(text) } else ui.t(text))
        }
        saves.art.forEach(w::u64)
        w.str(detail?.optString("file").orEmpty())
        w.str(detail?.libraryString("mapPath").orEmpty())
        w.i32(detail?.optInt("width") ?: 0)
        w.i32(detail?.optInt("height") ?: 0)
        w.bool(detail?.optBoolean("cached") == true)
        w.bool(detail?.optBoolean("catalog") == true)
        w.f32(detail?.optDouble("spawnX", 0.5)?.toFloat() ?: 0.5f)
        w.f32(detail?.optDouble("spawnY", 0.5)?.toFloat() ?: 0.5f)
        w.i32(saves.group)
        w.bool(detail?.optBoolean("horizontal") == true)
        w.bool(detail?.optBoolean("partial") == true)
        val groups = detail?.optJSONArray("groups")
        val banks = if (saves.group == 1) listOf(1, 2, 3, 4, 9, 10, 11) else listOf(saves.group)
        val contents = banks.flatMap { bank ->
            groups?.optJSONArray(bank).objects().sortedBy { it.optInt("slot") }
        }
        w.i32(contents.size)
        for (item in contents) {
            w.i32(item.optInt("slot"))
            w.u64(item.optLong("sprite"))
            w.i32(item.optInt("stack"))
            w.bool(item.optBoolean("favorite"))
            w.str(item.optString("name"))
            w.str(ui.t(item.libraryString("section")))
            w.str(ui.t(item.libraryString("location")))
            w.str(item.libraryString("tip"))
            w.str(item.libraryString("mod").takeUnless { it == "Terraria" }.orEmpty())
            w.str(item.libraryString("prefixName").ifBlank { item.optInt("prefix").takeIf { it > 0 }?.let { "#$it" }.orEmpty() })
            w.str(item.libraryString("bonus"))
            w.i32(item.optInt("id"))
            w.i32(item.optInt("defense"))
            w.bool(item.optBoolean("wing"))
            w.bool(item.optBoolean("hidden"))
            w.bool(item.optBoolean("pending"))
            w.i32(item.optInt("frames", 1))
        }
        w.i32(entries.size)
        for (entry in entries) {
            val mode = entry.optInt("mode", -1)
            val seconds = entry.optLong("seconds")
            val modes = if (isPlayer) listOf("Classic", "Mediumcore", "Hardcore", "Journey") else listOf("Classic", "Expert", "Master", "Journey")
            w.str(entry.getString("file"))
            w.str(entry.optString("name"))
            w.bool(saves.selected == entry.optString("file"))
            w.bool(entry.optBoolean("favorite"))
            w.bool(!entry.optBoolean("unreadable"))
            for (key in listOf("canRename", "partial", "snapshot", "drawnWing", "female")) w.bool(entry.optBoolean(key))
            w.bool(entry.libraryString("difficulty") in setOf("Revengeance", "Death"))
            for (key in listOf("wings", "trialWings")) {
                w.i32(entry.optInt(key))
                w.u64(entry.optLong(key + "Sprite"))
            }
            w.str(ui.t(entry.libraryString("difficulty").ifBlank { modes.getOrNull(mode) ?: "—" }))
            w.str(if (entry.optBoolean("unreadable")) "—" else if (isPlayer) String.format(java.util.Locale.ROOT, "%02d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
                else ui.t(when (entry.optInt("width")) { 4200 -> "Small"; 6400 -> "Medium"; 8400 -> "Large"; else -> "Custom" }))
            w.str(entry.libraryString(if (isPlayer) "hp" else "created").ifBlank { "—" })
            w.str(if (isPlayer) entry.libraryString("mp").ifBlank { "—" } else entry.libraryString("seed"))
            w.str(if (entry.optBoolean("unreadable")) ui.t(if (isPlayer) "Couldn’t read character save" else "World save is damaged or unsupported.")
                else "${entry.optInt("width")} × ${entry.optInt("height")}")
            w.u64(entry.optLong("sprite"))
            for (layer in 0..25) w.u64(entry.optLong("layer$layer"))
            for (color in listOf("skinColor", "eyeColor", "hairColor", "shirt", "under", "pants", "shoes")) w.i32(entry.optInt(color))
        }
    }

    internal fun visibleTextures(lib: RustLibraryState): List<JSONObject> {
        val q = lib.texturesQuery.trim()
        return lib.texturesEntries.filter { entry ->
            q.isEmpty() || listOf("title", "author", "file").any { entry.optString(it).contains(q, true) }
        }
    }

    private fun packTextures(w: LauncherStateWriter, ui: LauncherUi, lib: RustLibraryState, translations: TranslationResult) {
        val ready = !lib.texturesLoading && !ui.state.optBoolean("busy")
        val visible = visibleTextures(lib)
        w.bool(ready)
        w.bool(lib.texturesLoading)
        w.str(lib.texturesQuery)
        w.str(if (lib.texturesError.isNotEmpty()) ui.t(lib.texturesError) else "")
        w.str(ui.t("Mods"))
        w.str(ui.t("Resources"))
        w.str(ui.t("Search local resources"))
        w.str(ui.t("Import a resource pack"))
        w.str(ui.t("Refresh"))
        w.str(ui.t(if (lib.texturesEntries.isEmpty()) "No local resources yet" else "No matching resources"))
        w.str(ui.t("In game directory"))
        w.str(ui.t("Details"))
        w.str(ui.t("Delete"))
        w.str(ui.t("This resource pack’s local files will be permanently deleted."))
        w.str(ui.t("Could not read the resource pack manifest"))

        w.i32(visible.size)
        for (entry in visible) {
            val file = entry.optString("file")
            val summary = listOf(entry.libraryString("author"), entry.libraryString("version"), librarySize(entry.optLong("size", -1)))
                .filter(String::isNotBlank).joinToString(" · ")
            val title = entry.textureTitle()
            val desc = translations.text(title.pageScope(ui.page), entry.libraryString("description"))
                .ifEmpty { ui.t("No description available") } + "\n\n$file"
            w.str(file)
            w.str(translations.title(title).ifBlank { file })
            w.str(summary)
            w.str(desc)
            w.bool(entry.optBoolean("archived"))
            w.bool(entry.optBoolean("valid"))
            w.u64(lib.texturesThumbIds[file] ?: 0L)
        }
    }

    private fun packBackups(w: LauncherStateWriter, ui: LauncherUi, lib: RustLibraryState) {
        val ready = !lib.backupsLoading && !ui.state.optBoolean("busy")
        val df = DateFormat.getDateTimeInstance()
        w.bool(ready)
        w.bool(lib.backupsLoading)
        w.str(if (lib.backupsError.isNotEmpty()) ui.t(lib.backupsError) else "")
        w.str(ui.t("Back up characters and worlds"))
        w.str(ui.t("Import backup"))
        w.str(ui.t("Refresh"))
        w.str(ui.t("No save backups yet"))
        w.str(ui.t("Restore saves"))
        w.str(ui.t("Export"))
        w.str(ui.t("Delete backup"))
        w.str(ui.t("Restoring replaces the current characters and worlds after backing them up."))
        w.str(ui.t("Delete this backup?"))

        w.i32(lib.backupsEntries.size)
        for (entry in lib.backupsEntries) {
            w.str(entry.optString("id"))
            w.str(df.format(Date(entry.optLong("created"))))
            w.str(librarySize(entry.optLong("size")))
        }
    }

    private fun packFiles(w: LauncherStateWriter, ui: LauncherUi) {
        val kinds = listOf(
            "terraria-steam" to "Steam ZIP",
            "terraria-gog" to "GOG Linux .sh",
            "tml" to "tModLoader ZIP",
            "mod" to "Game mods",
            "texture" to "Resource pack · ZIP",
            "pack" to "Mod pack · JSON",
            "patch" to "Patch · JSON / CS / TMLPATCH",
            "backup-import" to "Import backup",
        )
        val notBusy = !ui.state.optBoolean("busy")
        val resReady = ui.terrariaResourceReady
        w.i32(kinds.size)
        for ((k, lbl) in kinds) {
            w.str(k)
            w.str(ui.t(lbl))
            w.bool(if (k.startsWith("terraria-")) resReady else notBusy)
        }
    }

    internal fun packPatches(w: LauncherStateWriter, ui: LauncherUi, lib: RustLibraryState) {
        val patches = ui.state.optJSONArray("patches").objects()
        val mods = ui.state.optJSONArray("mods") ?: JSONArray()
        val modCount = patches.count { it.optString("scope") == "mod" }
        val visible = patches.filter { it.optString("scope", "game") == ui.patchScope }
            .sortedWith(compareBy({ it.optString("scope") == "mod" && !PatchRepository.matchesMod(it, mods) }, { it.optString("targetMod") }))

        w.u8(if (ui.patchScope == "mod") 1 else 0)
        w.str("${ui.t("Base game")}  ${patches.size - modCount}")
        w.str("${ui.t("Mod support")}  $modCount")
        w.str(ui.t("Import patch"))
        w.str(ui.t("Settings"))
        w.str(ui.t("Changes take effect on the next launch."))
        w.str(ui.t(if (patches.isEmpty()) "Loading patches" else "No patches in this category"))
        w.str(ui.t("Built-in patches are updated with the launcher."))

        w.i32(visible.size)
        for (p in visible) {
            val id = p.optString("id")
            val builtin = p.optBoolean("builtin")
            val name = p.optString("name").let { if (builtin) ui.t(it) else it }
            val ver = p.libraryString("version")
            val title = if (ver.isNotEmpty()) "$name  $ver" else name
            val desc = p.libraryString("description").let { if (builtin) ui.t(it) else it }
            val modId = p.optString("targetMod")
            val metaParts = mutableListOf<String>()
            if (p.optString("scope") == "mod") {
                val tm = listOf(modId, p.optString("targetModVersion")).filter(String::isNotEmpty).joinToString(" ")
                val matched = PatchRepository.matchesMod(p, mods)
                metaParts.add("$tm · ${ui.t(if (matched) "Enabled mod matches" else "Waiting for a compatible mod to be enabled")}")
            }
            val targetVer = p.libraryString("targetVersion")
            if (targetVer.isNotEmpty()) metaParts.add(ui.t("Compatible with tML {version}").replace("{version}", targetVer))
            val statusBadge = ui.t(
                if (p.optBoolean("required")) {
                    if (modId.isEmpty()) "Required" else "Fit automatically"
                } else if (p.optBoolean("enabled")) {
                    "Enabled"
                } else {
                    "Inactive"
                },
            )
            w.str(id)
            w.str(title)
            w.str(desc)
            w.str(metaParts.joinToString(" · "))
            w.str(statusBadge)
            w.bool(p.optBoolean("enabled"))
            w.bool(p.optBoolean("required"))
            w.u64(if (modId.isNotEmpty()) lib.patchesThumbIds[modId] ?: 0L else 0L)
        }
    }
}
