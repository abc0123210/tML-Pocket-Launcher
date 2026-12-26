package app.com.tmlpocket.feature.launcher.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.com.tmlpocket.BuildConfig
import app.com.tmlpocket.R
import app.com.tmlpocket.feature.game.GameCrashReports
import app.com.tmlpocket.feature.settings.LauncherSettings
import app.com.tmlpocket.feature.launcher.LoadingArtwork
import org.json.JSONArray
import org.json.JSONObject

internal val destinations = linkedMapOf(
    "home" to "Home", "games" to "Games", "instances" to "Game instances", "versions" to "tModLoader versions", "installed-versions" to "Manage versions",
    "mods" to "Mods", "manage" to "Manage", "players" to "Characters", "worlds" to "Manage maps", "packs" to "Mod packs", "mod-projects" to "Develop mods", "textures" to "Resource packs", "patches" to "Game patches",
    "steam" to "Steam", "gog" to "GOG", "workshop" to "Mod browser", "workshop-resources" to "Workshop resources",
    "downloads" to "Download tasks", "controls" to "Control layout packs", "files" to "File browser", "backups" to "Save backups",
    "settings" to "Settings", "storage" to "Game directory", "logs" to "Diagnostic logs", "activity" to "Activity",
    "news" to "News", "about" to "About",
)
internal val quickRoutes = mapOf("mods" to "manage", "browse" to "mods", "tasks" to "downloads", "accounts" to "steam")
internal fun quickLabel(id: String) = when (id) {
    "mods" -> "Mod management"
    "browse" -> "Get mods"
    "accounts" -> "Store accounts"
    else -> destinations[quickRoutes[id] ?: id].orEmpty()
}

@Composable
internal fun LauncherApp(
    ui: LauncherUi,
    accepted: Boolean,
    crash: GameCrashReports.Report?,
    rustOwnsScreen: Boolean = false,
    lib: RustLibraryState? = null,
    cfg: RustSettingsState? = null,
    store: RustStoreState? = null,
) {
    LauncherTheme(ui.preferences, ui.launcherFontVersion) {
        if (cfg != null) TranslationPackageHost(ui, cfg)
        val hasTransientOverlay = ui.rustOverlayCustomize ||
            lib?.hasComposeOverlay == true ||
            cfg?.hasComposeOverlay == true ||
            store?.hasComposeOverlay == true
        val launchingScreen = ui.launching && ui.launchError.isEmpty()
        Surface(
            Modifier.fillMaxSize(),
            color = if (rustOwnsScreen || (hasTransientOverlay && !launchingScreen)) Color.Transparent else MaterialTheme.colorScheme.background,
            contentColor = MaterialTheme.colorScheme.onBackground,
        ) {
            if (!accepted) {
                if (!rustOwnsScreen) NoticeScreen(ui, true)
            } else {
                LaunchedEffect(ui) { if (!ui.state.has("appVersion") && !ui.state.optBoolean("busy")) ui.action("state") }
                StoreDownloadHost(ui, suppressDialogs = true) {
                    val storeDownloads = LocalStoreDownloads.current
                    SideEffect { ui.storeDownloads = storeDownloads }
                    val activeStoreTasks = storeDownloads.tasks.count { it.active }
                    LaunchedEffect(activeStoreTasks) { ui.activeStoreDownloadCount = activeStoreTasks }
                    when {
                        rustOwnsScreen -> {
                            // 100% Native Rust OpenGL ES 3.0 engine owns the screen; keep Compose surface dormant.
                        }
                        launchingScreen -> {
                            GameLoadingScreen(ui)
                        }
                        hasTransientOverlay -> {
                            // Render transient dialogs/pickers/sheets over the paused Rust OpenGL backdrop.
                            RustTransientOverlays(ui, lib, cfg, store)
                        }
                        !RustUiBridge.isLoaded -> {
                            Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                                Text(ui.t("Launcher graphics engine (libtml_ui.so) failed to load."), style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RustTransientOverlays(
    ui: LauncherUi,
    lib: RustLibraryState?,
    cfg: RustSettingsState?,
    store: RustStoreState?,
) {
    if (ui.rustOverlayCustomize) {
        ShortcutPicker(ui) { ui.rustOverlayCustomize = false }
    }
    if (lib != null) {

    // 1. Top-bar Import chooser sheet (mod / texture / pack)
    if (lib.overlayImportMenu) {
        LauncherImportScreen({ lib.overlayImportMenu = false }) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val padding = if (maxWidth < 500.dp) 24.dp else 29.dp
                val columns = ((maxWidth - padding * 2 + 8.dp) / 153.dp).toInt().coerceIn(1, 3)
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(padding)) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(ui.t("Import"), Modifier.weight(1f), fontSize = 21.sp, fontWeight = FontWeight.Bold)
                        IconButton(onClick = { lib.overlayImportMenu = false }, modifier = Modifier.size(40.dp)) {
                            Icon(painterResource(R.drawable.launcher_close), ui.t("Close"), Modifier.size(16.dp))
                        }
                    }
                    Text(
                        ui.t("Choose the type of file to import."),
                        Modifier.padding(top = 15.dp, bottom = 3.dp),
                        fontSize = 12.sp,
                        lineHeight = 20.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val options = listOf(
                        Triple("mod", "Import mods", "Select one or more local .tmod files"),
                        Triple("texture", "Import a resource pack", "Terraria resource pack ZIP"),
                        Triple("pack", "Import a mod pack", "Launcher mod pack manifest (JSON)"),
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        options.chunked(columns).forEach { row ->
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                row.forEach { (id, title, detail) ->
                                    LauncherButton(
                                        onClick = {
                                            lib.overlayImportMenu = false
                                            lib.overlayImportKind = id
                                        },
                                        modifier = Modifier.weight(1f),
                                        cornerRadius = 20.dp,
                                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                                    ) {
                                        Icon(painterResource(R.drawable.launcher_folder), null, Modifier.size(20.dp))
                                        Column(
                                            Modifier.weight(1f).heightIn(min = 56.dp).padding(start = 5.dp),
                                            verticalArrangement = Arrangement.Center,
                                        ) {
                                            Text(ui.t(title), fontSize = 13.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold)
                                            Text(ui.t(detail), fontSize = 11.sp, lineHeight = 17.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    }
                                }
                                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                    }
                }
            }
        }
    }

    // 2. Full-screen File Import Picker
    lib.overlayImportKind?.let { kind ->
        LibraryImportPicker(ui, kind, { lib.overlayImportKind = null }) {
            when (kind) {
                "terraria-steam" -> lib.overlaySteamImported = true
                "tml" -> if (ui.guidedSetupStage == GuidedSetupStage.ChooseTml) ui.onGuidedTmlReady()
                "backup-import" -> lib.loadBackups(ui)
                "texture" -> lib.loadTextures(ui)
                "mod" -> lib.ensureModIcons(ui)
            }
        }
    }

    // 3. Steam resource imported follow-up dialog
    if (lib.overlaySteamImported) {
        LauncherAlertDialog(
            onDismissRequest = { lib.overlaySteamImported = false },
            title = { Text(ui.t("Steam assets imported")) },
            text = { Text(ui.t("Sign in to a Steam account that owns Terraria before launching. The launcher checks ownership online each time you start the game.")) },
            confirmButton = {
                Button(onClick = {
                    lib.overlaySteamImported = false
                    ui.navigate("steam")
                }) { Text(ui.t("Open Steam")) }
            },
            dismissButton = { TextButton(onClick = { lib.overlaySteamImported = false }) { Text(ui.t("Close")) } },
        )
    }

    // 4. Adaptive Mod Detail Sheet (Overview, Workshop Comments, Changelogs, Config Editor & 2-tap Delete)
    lib.overlayModDetail?.let { activeTarget ->
        val mods = ui.state.optJSONArray("mods").objects()
        val freshLocal = mods.find { it.optString("id") == activeTarget.localMod?.optString("id") } ?: activeTarget.localMod
        ModDetailSheet(
            ui = ui,
            target = activeTarget.copy(localMod = freshLocal, updateMatch = lib.modsMatches[freshLocal?.optString("id")]),
            dependencyMatches = lib.modsMatches,
            onToggleEnabled = { modId, next ->
                ui.run {
                    ui.libraryCall {
                        val res = ui.request("mods.enable", params("ids" to JSONArray(listOf(modId)), "enabled" to next))
                        lib.overlayMissingDeps = (res as? JSONObject)?.optJSONObject("missingDependencies")
                    }
                }
            },
            onDeleted = { lib.overlayModDetail = null },
            onClose = { lib.overlayModDetail = null },
        )
    }

    // 5. Missing Mod Dependencies dialog (with 1-click Workshop download)
    lib.overlayMissingDeps?.let { missing ->
        LauncherAlertDialog(
            onDismissRequest = { lib.overlayMissingDeps = null },
            title = { Text(ui.t("Required mods are missing")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(ui.t("Download these dependencies, then enable the mods again."))
                    missing.keys().forEach { name ->
                        LibraryDependency(
                            ui,
                            params("name" to name, "title" to name, "requiredVersion" to missing.optString(name), "status" to "missing"),
                        )
                    }
                }
            },
            confirmButton = { TextButton(onClick = { lib.overlayMissingDeps = null }) { Text(ui.t("Close")) } },
        )
    }

    // 6. Confirm bulk mod updates dialog
    if (lib.overlayConfirmModUpdates) {
        val pending = lib.pendingModUpdates(ui)
        val queue = LocalStoreDownloads.current
        val instance = ui.state.optString("activeInstance")
        if (pending.isEmpty()) {
            LaunchedEffect(Unit) { lib.overlayConfirmModUpdates = false }
        } else {
            LauncherAlertDialog(
                onDismissRequest = { lib.overlayConfirmModUpdates = false },
                title = { Text(ui.t("Update all mods?")) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(ui.t("Compatible updates will be downloaded and installed for the following {count} mods.").replace("{count}", pending.size.toString()))
                        pending.forEach { (title, target) -> Text("$title · ${target.optString("expectedVersion")}") }
                    }
                },
                confirmButton = {
                    Button(onClick = {
                        if (instance == ui.state.optString("activeInstance")) {
                            lib.overlayConfirmModUpdates = false
                            queue.enqueueModUpdates(pending)
                        }
                    }) { Text(ui.t("Confirm update")) }
                },
                dismissButton = { TextButton(onClick = { lib.overlayConfirmModUpdates = false }) { Text(ui.t("Cancel")) } },
            )
        }
    }

    // 7. Share Mod Pack QR / Code dialog & Import Share Code dialog
    lib.overlaySharePack?.let { pack ->
        SharePackDialog(ui, pack) { lib.overlaySharePack = null }
    }
    if (lib.overlayImportShareCode) {
        val installedIds = ui.state.optJSONArray("mods").objects()
            .filter { it.isNull("error") || it.optString("error").isBlank() }
            .map { it.optString("id").lowercase() }
            .toSet()
        ImportShareCodeDialog(ui, installedIds) { lib.overlayImportShareCode = false }
    }

    // 8. Export Mod Pack JSON & Export Backup ZIP via LibraryFilePicker
    lib.overlayExportPack?.let { pack ->
        val filename = pack.optString("name").map { if (it in "\\/:*?\"<>|") '_' else it }.joinToString("").take(80) + ".json"
        LibraryFilePicker(ui, "export", { lib.overlayExportPack = null }, filename) { _, destination ->
            ui.request("files.export", destination.put("text", pack.getJSONArray("mods").toString(2)))
            ui.notify(ui.t("Mod pack saved."))
        }
    }
    lib.overlayExportBackup?.let { backup ->
        LibraryFilePicker(ui, "backup-export", { lib.overlayExportBackup = null }, backup.optString("name") + ".zip") { _, destination ->
            ui.request("backups.export", destination.put("id", backup.getString("id")))
            ui.notify(ui.t("Backup exported."))
        }
    }

    // 9. Patch Settings Dialog (including Performance Fixes / Engine Effects / Touch settings)
    lib.overlayPatchId?.let { patchId ->
        val patch = ui.state.optJSONArray("patches").objects().firstOrNull { it.optString("id") == patchId }
        if (patch != null) {
            key(ui.state.optString("activeInstance"), patchId, patch.optString("revision")) {
                PatchSettingsDialog(ui, patch) { lib.overlayPatchId = null }
            }
        } else {
            LaunchedEffect(patchId) { lib.overlayPatchId = null }
        }
    }

    // 10. Terraria Edition Manage Dialog (Steam / GOG / Android PE)
    lib.overlayEditionManage?.let { source ->
        RustEditionManageDialog(ui, lib, source) { lib.overlayEditionManage = null }
    }
    } // end if (lib != null)

    // ---- Phase 3 Transient Overlays (Settings / Controls / About) ----
    if (cfg != null) {
        if (cfg.overlayRendererPlugins) {
            RendererPluginsSheet(ui, ui.state.optJSONArray("rendererPlugins").objects()) {
                cfg.overlayRendererPlugins = false
            }
        }
        if (cfg.overlayCustomResolution) {
            RustCustomResolutionDialog(ui) { cfg.overlayCustomResolution = false }
        }
        cfg.appearanceSheet?.let { sheet -> AppearanceSheet(ui, sheet) { cfg.appearanceSheet = null } }
        cfg.overlaySpritesheetBg?.let { isBg ->
            val ctx = LocalContext.current
            val ver = if (isBg) ui.loadingBackgroundVersion else ui.loadingArtworkVersion
            val info = remember(ver, isBg) { LoadingArtwork.inspect(ctx, isBg) }
            if (info.kind == LoadingArtwork.ArtworkKind.STATIC_OR_SPRITESHEET) {
                SpritesheetSettingsDialog(
                    ui = ui,
                    background = isBg,
                    info = info,
                    version = ver,
                    onDismiss = { cfg.overlaySpritesheetBg = null },
                    onSaved = {
                        if (isBg) ui.loadingBackgroundVersion++ else ui.loadingArtworkVersion++
                        cfg.overlaySpritesheetBg = null
                    },
                )
            } else {
                LaunchedEffect(Unit) { cfg.overlaySpritesheetBg = null }
            }
        }
        if (cfg.overlayTintDialog) {
            TintDialog(ui, glass = false) { cfg.overlayTintDialog = false }
        }
        if (cfg.overlayFlowSettings) {
            FlowSettingsDialog(ui) { cfg.overlayFlowSettings = false }
        }
        if (cfg.overlayControlNew) {
            LauncherPopup({ cfg.overlayControlNew = false }) {
                Box(Modifier.padding(20.dp)) {
                    NewControlPack(ui, !cfg.controlBusy && !ui.state.optBoolean("busy"), { cfg.overlayControlNew = false }) { args ->
                        cfg.overlayControlNew = false
                        cfg.runControlPackAction(ui, "save", args)
                    }
                }
            }
        }
        cfg.overlayControlFileMode?.let { mode ->
            val exporting = mode == "export"
            val packs = cfg.controlListing?.optJSONArray("packs").objects()
            val selName = packs.find { it.optString("id") == cfg.controlSelectedId }?.optString("name").orEmpty()
            LauncherImportScreen({ if (!cfg.controlBusy) cfg.overlayControlFileMode = null }) {
                Box(Modifier.padding(16.dp)) {
                    PackFilePane(ui, exporting, selName, cfg.controlBusy, { cfg.overlayControlFileMode = null }) { args ->
                        cfg.overlayControlFileMode = null
                        if (exporting) cfg.runControlPackAction(ui, "export", args.put("id", cfg.controlSelectedId))
                        else cfg.runControlPackAction(ui, "import", args)
                    }
                }
            }
        }
        if (cfg.overlayNotice) {
            LauncherAlertDialog(
                onDismissRequest = { cfg.overlayNotice = false },
                title = { Text(ui.t("Legal notice, usage notes and issue reporting")) },
                text = { NoticeScreen(ui, false) },
                confirmButton = { TextButton(onClick = { cfg.overlayNotice = false }) { Text(ui.t("Close")) } },
            )
        }
    }

    // ---- Phase 4 Transient Overlays (Steam Cloud Import) ----
    if (store != null) {
        if (store.overlaySteamCloudImport) {
            SteamCloudImportSheet(ui) { store.overlaySteamCloudImport = false }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RustCustomResolutionDialog(ui: LauncherUi, onDismiss: () -> Unit) {
    val p = ui.preferences
    val savedW = p.optInt("customResolutionWidth")
        .takeIf { it in LauncherSettings.MIN_CUSTOM_RESOLUTION_WIDTH..LauncherSettings.MAX_CUSTOM_RESOLUTION_WIDTH }
        ?: LauncherSettings.DEFAULT_CUSTOM_RESOLUTION_WIDTH
    val savedH = p.optInt("customResolutionHeight")
        .takeIf { it in LauncherSettings.MIN_CUSTOM_RESOLUTION_HEIGHT..LauncherSettings.MAX_CUSTOM_RESOLUTION_HEIGHT }
        ?: LauncherSettings.DEFAULT_CUSTOM_RESOLUTION_HEIGHT
    var draftW by rememberSaveable { mutableStateOf(savedW.toString()) }
    var draftH by rememberSaveable { mutableStateOf(savedH.toString()) }
    var saving by remember { mutableStateOf(false) }
    val pw = draftW.trim().toIntOrNull()
    val ph = draftH.trim().toIntOrNull()
    val valid = pw != null && ph != null &&
        pw in LauncherSettings.MIN_CUSTOM_RESOLUTION_WIDTH..LauncherSettings.MAX_CUSTOM_RESOLUTION_WIDTH &&
        ph in LauncherSettings.MIN_CUSTOM_RESOLUTION_HEIGHT..LauncherSettings.MAX_CUSTOM_RESOLUTION_HEIGHT &&
        pw >= ph
    val presets = listOf(640 to 480, 800 to 600, 854 to 480, 960 to 540, 1280 to 720, 1600 to 900, 1920 to 1080)
    LauncherAlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text(ui.t("Custom resolution")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(ui.t("Width 640–3840, height 480–2160 (landscape, width ≥ height). Applies on next launch."), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(draftW, { draftW = it.filter(Char::isDigit).take(4) }, Modifier.weight(1f), singleLine = true, label = { Text(ui.t("Width")) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    Text("×", fontSize = 16.sp)
                    OutlinedTextField(draftH, { draftH = it.filter(Char::isDigit).take(4) }, Modifier.weight(1f), singleLine = true, label = { Text(ui.t("Height")) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    for ((w0, h0) in presets) {
                        LauncherButton(onClick = { draftW = w0.toString(); draftH = h0.toString() }) { Text("${w0}×${h0}", fontSize = 11.sp) }
                    }
                }
                if (!valid) Text(ui.t("Enter a valid landscape resolution (640×480 to 3840×2160, width ≥ height)."), fontSize = 11.sp, color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClick = { if (!saving) onDismiss() }) { Text(ui.t("Cancel")) } },
        confirmButton = {
            LauncherButton(
                onClick = {
                    if (!valid) return@LauncherButton
                    saving = true
                    ui.run {
                        try {
                            ui.request(
                                "settings.save",
                                params(
                                    "preferences" to params(
                                        "customResolutionEnabled" to true,
                                        "customResolutionWidth" to pw,
                                        "customResolutionHeight" to ph,
                                        "fixed1080p" to false,
                                    ),
                                ),
                            )
                            onDismiss()
                        } finally {
                            saving = false
                        }
                    }
                },
                enabled = valid && !saving,
                highlighted = true,
            ) { Text(ui.t("Save")) }
        },
    )
}

@Composable
private fun RustEditionManageDialog(
    ui: LauncherUi,
    lib: RustLibraryState,
    source: String,
    onDismiss: () -> Unit,
) {
    val installed = ui.state.optJSONArray("installedTerraria").objects()
    val current = installed.find { it.optString("source") == source }
    val label = when (source) {
        "steam" -> "Steam"
        "gog" -> "GOG"
        else -> ui.t("Android edition")
    }
    val ready = !ui.state.optBoolean("busy")
    val resourceReady = ui.terrariaResourceReady
    val activePackage = ui.state.libraryString("androidPackage")
    val inspection = lib.peInspection
    val packages = inspection?.optJSONArray("packages").objects()
    val compatible = packages.filter { it.optString("status") == "unity" }
    val detected = compatible.firstOrNull { it.optString("packageName") == activePackage } ?: compatible.firstOrNull() ?: packages.firstOrNull()
    var packageName by rememberSaveable(source) { mutableStateOf("") }
    val selected = packages.find { it.optString("packageName") == packageName } ?: detected
    val available = compatible.isNotEmpty() && inspection?.libraryString("targetTml").orEmpty().isNotEmpty()

    LauncherAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(label) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (current != null) {
                    Text(current.optString("version"))
                    if (current.optBoolean("hasPeTextures")) Text(ui.t("Includes PE textures"))
                    if (current.optBoolean("active")) Text(ui.t("In use"))
                    else if (source != "android") {
                        LibraryButton(ui.t("Use this edition"), ready) {
                            ui.action("terraria.select", params("source" to source))
                            onDismiss()
                        }
                    }
                    LibraryConfirm(ui, "Uninstall", label, ui.t("Remove this edition’s game assets. Saves and mods are kept."), ready) {
                        ui.action("terraria.uninstall", params("source" to source))
                        onDismiss()
                    }
                }
                if (source != "android") {
                    LibraryButton(ui.t("Local import"), resourceReady) {
                        onDismiss()
                        lib.overlayImportKind = "terraria-$source"
                    }
                    LibraryButton(ui.t("Sign in and download"), ready) {
                        onDismiss()
                        ui.navigate(source)
                    }
                } else {
                    if (packages.size > 1) {
                        LibraryChoice(
                            ui.t("Switch Terraria edition"),
                            selected?.optString("packageName").orEmpty(),
                            packages.map {
                                it.getString("packageName") to (
                                    ui.t(if (it.optString("channel") == "google-play-jp") "Japanese edition" else "International edition") +
                                        " · " + it.getString("version")
                                    )
                            },
                        ) { packageName = it }
                    }
                    if (selected != null) {
                        Text(
                            ui.t("Detected Terraria {version} · APK count {count}.")
                                .replace("{version}", selected.optString("version"))
                                .replace("{count}", selected.optInt("apkCount").toString()),
                        )
                    } else {
                        Text(ui.t("No supported Terraria mobile edition was found on this device."))
                    }
                    LibraryButton(ui.t("Check again"), ready && !lib.peInspectLoading) { lib.refreshPeInspection(ui) }
                    if (packages.isEmpty()) {
                        LibraryButton(ui.t("Open Google Play")) { ui.action("terraria.mobile.openStore") }
                    } else if (selected != null) {
                        LibraryButton(
                            ui.t("Use Android edition"),
                            resourceReady && available && selected.optString("status") == "unity" && selected.optString("packageName") != activePackage,
                        ) {
                            onDismiss()
                            if (ui.guidedSetupActive) ui.startGuidedAndroidSetup(selected)
                            else ui.action("terraria.mobile.use", params("packageName" to selected.getString("packageName")))
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(ui.t("Close")) } },
    )
}
