package app.com.tmlpocket.feature.launcher.requests

/** Immediate reads and control requests bypass the serialized mutation queue. */
internal enum class RequestRoute {
    CATALOG, FILES, DETAILS, SESSION, SETTINGS, RENDERERS, DOWNLOAD, SERIALIZED,
}

internal fun requestRoute(name: String): RequestRoute = when (name) {
    "releases", "workshop.query", "workshop.details",
    "workshop.changeHistory", "workshop.comments.get", "workshop.comments.post",
    "workshop.vote", "steam.cloud.list", "mods.configs.schema",
    "store.gog.installers", "store.profiles" -> RequestRoute.CATALOG
    "files.roots", "files.list", "files.image",
    "files.export", "mods.icons", "mods.configs.list",
    "mods.configs.read", "textures.list", "import",
    "controls.read", "controls.packs.list", "controls.packs.preview" -> RequestRoute.FILES
    "workshop.checkMods", "logs", "storage",
    "terraria.mobile.inspect", "controls.art", "store.steam.details",
    "store.status" -> RequestRoute.DETAILS
    "cancel", "renderDiagnostics.arm", "retry" -> RequestRoute.SESSION
    "settings.save", "settings.importPreset", "settings.exportPreset",
    "engineEffects.save", "engineEffects.applyRecommended" -> RequestRoute.SETTINGS
    "turnip.delete", "renderers.catalog", "renderers.download",
    "renderers.delete" -> RequestRoute.RENDERERS
    "download", "store.steam.download", "store.gog.download",
    "workshop.download" -> RequestRoute.DOWNLOAD
    else -> RequestRoute.SERIALIZED
}

private val stoppedGameRequests = setOf(
    "versions.select", "versions.uninstall", "instances.create",
    "instances.select", "instances.rename", "instances.archive",
    "instances.delete", "saves.manage", "backups.create",
    "backups.list", "backups.restore", "backups.import",
    "backups.export", "backups.exportCurrent", "backups.delete",
    "mods.delete", "textures.manage", "patches.configure",
    "patches.toggle", "patches.delete", "runtime.download10",
    "runtime.download11", "controls.save", "controls.packs.save",
    "controls.packs.apply", "storage.enable", "launch.check",
    "terraria.mobile.use", "terraria.mobile.convert", "terraria.select",
    "terraria.uninstall", "translation.prepare", "translation.commit", "translation.export", "translation.remove",
)

internal fun requiresStoppedGame(name: String): Boolean = name in stoppedGameRequests
