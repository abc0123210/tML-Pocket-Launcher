package app.com.tmlpocket.feature.launcher.ui

import android.content.Context
import app.com.tmlpocket.feature.launcher.protocol.LauncherStateWriter
import java.io.File
import java.util.Locale
import org.json.JSONObject

/**
 * Binary packers for all Phase 4 screens:
 * Steam Workshop (`mods`/`workshop`/`workshop-resources`), Steam Account, GOG Account,
 * Downloads Manager, Mod Source Projects (`mod-projects`), and First-Run Notice.
 */
internal object RustStorePacker {

    private fun JSONObject.wsTag(prefix: String): String =
        optJSONArray("tags").storeStrings().firstOrNull { it.startsWith("$prefix:", true) }?.substringAfter(':').orEmpty()

    // -----------------------------------------------------------------------
    // 1. Steam Workshop Browser (Mods / Resource Packs / Worlds)
    // -----------------------------------------------------------------------

    internal fun workshopTexts(item: JSONObject): List<String> = buildList {
        val side = item.optString("modSide").ifBlank { item.wsTag("modside") }
        add(side)
        val tags = item.optJSONArray("tags").storeStrings()
        val tagCount = when {
            item.optString("author").ifBlank { item.wsTag("author") }.isBlank() -> 3
            side.isBlank() && item.optInt("previewCount") <= 1 -> 1
            else -> 0
        }
        addAll(tags.take(tagCount))
    }

    internal fun visibleWorkshop(ui: LauncherUi, store: RustStoreState): List<JSONObject> {
        val isMod = store.wsAppId == RustStoreState.MODS_APP_ID
        val instance = ui.state.optString("activeInstance")
        val queue = ui.storeDownloads
        val completed = queue?.tasks.orEmpty().filter {
            it.instance == instance && it.method == "workshop.download" &&
                it.args.optInt("appId") == store.wsAppId && it.status == "completed"
        }
        val installedNames = if (!isMod) emptySet() else ui.state.optJSONArray("mods").objects()
            .filter { it.isNull("error") || it.optString("error").isEmpty() }
            .map { it.optString("id").lowercase(Locale.ROOT) }
            .filter(String::isNotBlank).toSet()
        val installedIds = if (isMod) {
            completed.filter { it.modId.lowercase(Locale.ROOT) in installedNames }
                .map { it.args.optString("id") }.filter(String::isNotBlank).toSet()
        } else {
            store.wsInstalledResourceIds
        }

        return store.wsResults.filterNot {
            it.optString("id") in installedIds || (isMod && it.wsTag("name").lowercase(Locale.ROOT) in installedNames)
        }
    }

    fun packWorkshop(w: LauncherStateWriter, ui: LauncherUi, store: RustStoreState, translations: TranslationResult) {
        val isMod = store.wsAppId == RustStoreState.MODS_APP_ID
        val queue = ui.storeDownloads
        val visible = visibleWorkshop(ui, store)

        val activeFilters = (if (store.wsCategory.isNotBlank()) 1 else 0) +
            (if (store.wsVersion.isNotBlank()) 1 else 0) +
            (if (store.wsLanguage.isNotBlank()) 1 else 0)
        val filtersLabel = if (activeFilters > 0) "${ui.t("Filters")} · $activeFilters" else ui.t("Filters")
        val countText = when {
            store.wsLoading && visible.isEmpty() -> "…"
            store.wsError.isBlank() -> formatCompactCount(visible.size.toLong()) + if (store.wsHasMore) "+" else ""
            else -> ""
        }

        val sortLabel = ui.t(RustStoreState.workshopSorts.find { it.first == store.wsSort }?.second ?: "Most popular")
        val daysLabel = ui.t(RustStoreState.workshopDays.find { it.first == store.wsDays }?.second ?: "3 months")
        val filterChips = mutableListOf(
            Triple(sortLabel, "workshop.pick:sort", store.wsSort != "popular"),
            Triple(daysLabel, "workshop.pick:days", store.wsDays != "90"),
        )
        if (!isMod) {
            filterChips.add(Triple(ui.t(if (store.wsResourceType == "worlds") "Worlds" else "Resource packs"), "workshop.pick:resourceType", store.wsResourceType != "packs"))
        }
        filterChips.add(Triple(store.wsCategory.ifBlank { ui.t("All content") }, "workshop.pick:category", store.wsCategory.isNotBlank()))
        if (isMod) {
            filterChips.add(Triple(store.wsVersion.ifBlank { ui.t("All versions") }, "workshop.pick:version", store.wsVersion.isNotBlank()))
            filterChips.add(Triple(store.wsLanguage.ifBlank { ui.t("All languages") }, "workshop.pick:language", store.wsLanguage.isNotBlank()))
        }

        w.bool(isMod)
        w.bool(store.wsLoading)
        w.bool(store.wsHasMore)
        w.bool(store.wsFiltersOpen)
        w.str(store.wsSearch)
        w.str(countText)
        w.str(if (store.wsError.isNotEmpty()) ui.t(store.wsError) else "")
        w.str(ui.t("Search by name or item ID"))
        w.str(filtersLabel)
        w.str(if (activeFilters > 0) ui.t("Reset") else "")
        w.str(ui.t("Load more"))
        w.str(ui.t("Retry"))
        w.str(ui.t("Loading Steam Workshop…"))
        w.str(ui.t("No items found"))
        w.str(ui.t("Try another search or category."))
        w.str(ui.t("Mods, worlds, and resource packs are downloaded to a staging area, verified by content type, and installed. Steam item permissions limit anonymous access."))

        w.i32(filterChips.size)
        for ((lbl, act, sel) in filterChips) {
            w.str(lbl)
            w.str(act)
            w.bool(sel)
            w.bool(true)
            w.i32(-1)
        }

        w.i32(visible.size)
        for (item in visible) {
            val id = item.optString("id")
            val title = item.workshopTitle(isMod)
            val scope = title.pageScope(ui.page)
            val name = stripTerrariaAndBbCode(translations.title(title)).ifBlank { id }
            val tags = item.optJSONArray("tags").storeStrings().map { translations.text(scope, it) }
            val author = item.optString("author").ifBlank { item.wsTag("author") }
            val bannerUrl = item.optString("bannerUrl").ifBlank { item.optString("previewUrl") }
            val iconUrl = item.optString("previewUrl").ifBlank { bannerUrl }
            val comments = item.optLong("commentCount")
            val previews = item.optInt("previewCount")
            val side = item.optString("modSide").ifBlank { item.wsTag("modside") }
            val modSide = translations.text(scope, side)

            val votesBadge = "★ ${formatCompactCount(item.optLong("votesUp"))}"
            val commentsBadge = if (comments > 0L) "💬 ${formatCompactCount(comments)}" else ""
            val rightBadge = when {
                previews > 1 -> "$previews ${ui.t("pics")}"
                modSide.isNotBlank() -> modSide
                else -> tags.firstOrNull().orEmpty()
            }
            val subtitle = author.ifBlank { tags.take(3).joinToString(" · ").ifBlank { "ID $id" } }
            val footMeta = listOf("${formatCompactCount(item.optLong("subscriptions"))} ${ui.t("subs")}", modSide)
                .filter(String::isNotBlank).joinToString(" · ")

            // Determine install button state for mods (and also allow 1-tap download for resources!)
            val dlTarget = params("appId" to store.wsAppId, "id" to id)
            val activeTask = queue?.matching("workshop.download", dlTarget)
            val live = activeTask?.let { queue.liveTask(it.id) }
            val livePct = live?.optInt("progress", -1)?.takeIf { it >= 0 } ?: activeTask?.savedProgress ?: -1
            val (instLabel, instAct, instState, instEnabled) = when {
                activeTask != null && activeTask.status == "running" ->
                    Quad(if (livePct >= 0) "$livePct%" else ui.t("Downloading"), "nav:downloads", 1, true)
                activeTask != null && activeTask.status == "queued" ->
                    Quad(ui.t("Queued"), "nav:downloads", 1, true)
                activeTask != null && activeTask.status == "paused" ->
                    Quad(ui.t("Resume"), "workshop.download:$id", 0, true)
                else ->
                    Quad(ui.t("Downloads"), "workshop.download:$id", 0, true)
            }

            w.str(id)
            w.str(name)
            w.str(subtitle)
            w.str(votesBadge)
            w.str(commentsBadge)
            w.str(rightBadge)
            w.str(footMeta)
            w.str(instLabel)
            w.str(instAct)
            w.u8(instState)
            w.bool(instEnabled)
            w.u64(store.wsThumbIds[bannerUrl] ?: 0L)
            w.u64(store.wsThumbIds[iconUrl] ?: 0L)
        }
    }

    private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)

    // -----------------------------------------------------------------------
    // 2. Steam has its own Rust layout. Keep only display data and button state in this payload.
    // -----------------------------------------------------------------------

    fun packSteam(w: LauncherStateWriter, ui: LauncherUi, store: RustStoreState, widthDp: Int) {
        val account = store.storeStatus?.optJSONObject("steam")
        val phase = account?.optString("phase") ?: "loading"
        val error = store.steamFailure.ifEmpty { store.storeConnectionError }
        w.str(phase)
        w.i32(widthDp)
        w.i32(store.steamImeBottom)
        w.bool(store.steamPending)
        w.str(ui.t(error))
        w.str(account?.libraryString("account").orEmpty())
        if (phase == "ready") {
            val details = store.steamDetails
            val queued = ui.storeDownloads?.matching("store.steam.download", JSONObject()) != null
            val owned = account?.optBoolean("owned") == true
            w.bool(owned)
            w.bool(queued)
            w.bool(store.steamDetailsLoading)
            w.u64(store.steamHeaderThumbId)
            w.str(details?.libraryString("name").orEmpty().ifBlank { "Terraria" })
            w.str(details?.libraryString("description").orEmpty().ifBlank { ui.t("Download the assets for your purchased copy of Terraria from Steam.") })
            val facts = buildList {
                details?.optJSONArray("genres").storeStrings().takeIf { it.isNotEmpty() }?.let { add(it.joinToString(" · ")) }
                for ((key, label) in listOf("developers" to "Developers", "publishers" to "Publishers")) {
                    val names = details?.optJSONArray(key).storeStrings()
                    if (names.isNotEmpty()) add(ui.t(label) + " · " + names.joinToString(", "))
                }
                details?.libraryString("releaseDate")?.takeIf(String::isNotBlank)?.let { add(ui.t("Release date") + " · " + it) }
            }
            w.str(facts.joinToString("\n"))
            w.str(ui.t(store.steamDetailsError))
            w.str(if (details?.optBoolean("stale") == true) ui.t("Steam is temporarily unavailable. Showing cached details.") else "")
            listOf("Connected", "Sign out", "Your library", if (owned) "Owns Terraria" else "Game not owned", "Steam game assets",
                "Branch", "Content", "Install", "Game assets (Content)", "Automatically verified after download",
                if (queued) "View download progress" else "Download Terraria assets",
                if (!ui.state.isNull("terraria")) "Downloading again updates the installed assets and keeps your mods and saves."
                else "The launcher installs the assets automatically after download and keeps your mods and saves.", "Refresh details", "View downloads").forEach { w.str(ui.t(it)) }
            return
        }
        val message = account?.libraryString("message").orEmpty()
        w.str(if (phase in setOf("idle", "signedOut", "loading")) "" else ui.t(message))
        w.bool(account?.optBoolean("canReconnect") == true)
        w.str(store.steamUsername)
        w.i32(store.steamPassword.length)
        w.str(if (phase == "email" || phase == "device") store.steamCode else "")
        val probe = store.steamProbe
        val diagnostics = account?.libraryString("diagnostics").orEmpty()
        w.bool(probe != null || diagnostics.isNotBlank())
        w.str(when {
            !store.steamDiagOpen -> ""
            probe == null -> diagnostics
            else -> buildList {
                probe.libraryString("message").takeIf(String::isNotBlank)?.let { add(ui.t(it)) }
                probe.optJSONArray("attempts").objects().forEach { attempt ->
                    val result = if (attempt.optBoolean("ok")) "Connected" else attempt.optString("reason", "Network connection failed.")
                    add(ui.t(attempt.optString("route")) + " · " + ui.t(result))
                }
            }.joinToString("\n")
        })
        listOf("Your games, ready when you are", "Sign in to Steam", "Connect your library", "and bring Terraria here.", "Purchased game assets",
            "Account sign-in", "Secure connection", "Steam account name", "Steam password", "Your password is never saved. Your session token is encrypted on this device.",
            "Test Steam connection", "Cancel sign-in", "Use another account", "Reconnect to Steam", "Confirm in the Steam mobile app",
            if (phase == "email") "Check your email" else "Type your Steam Guard code", "Steam Guard code", "Submit code",
            "Steam connection diagnostics").forEach { w.str(ui.t(it)) }
    }

    // -----------------------------------------------------------------------
    // 3. GOG. Only layout and public display state cross into the renderer.
    fun packGog(w: LauncherStateWriter, ui: LauncherUi, store: RustStoreState, widthDp: Int) {
        val account = store.gogAccount
        val ready = account?.optString("phase") == "ready"
        w.i32(widthDp)
        w.bool(ready)
        w.bool(store.gogPending)
        w.bool(store.gogLoading || store.gogWebLoading)
        w.str(ui.t(store.gogError))
        if (!ready) {
            w.str(store.gogDomain)
            listOf("Your games, ready when you are", "Sign in to", "Connect your library", "and bring Terraria here.", "Purchased game assets", "Retry")
                .forEach { w.str(ui.t(it)) }
            return
        }
        w.str(account.libraryString("account").orEmpty().ifBlank { "GOG" })
        w.str(ui.t(account.libraryString("message").orEmpty()))
        val owned = account.optBoolean("owned")
        w.bool(owned)
        listOf(if (owned) "Owns Terraria" else "Game not owned", "Download Terraria assets", "Load available versions", "Sign out",
            "Authorize access on the official GOG page. The launcher extracts only game data from the installer. It does not save your password and uses Android Keystore to encrypt the sign-in token.")
            .forEach { w.str(ui.t(it)) }
        w.i32(store.gogInstallers.size)
        store.gogInstallers.forEach { ins ->
            val id = ins.optString("id")
            w.str(id)
            w.str(listOf(ins.optString("version").ifBlank { ins.optString("name") }, ins.optString("language", "en"),
                "${(ins.optLong("size") + 1048575L) / 1048576L} MB").joinToString(" · "))
            w.bool(id.isNotBlank() && id == store.gogSelectedInstallerId)
        }
    }

    // -----------------------------------------------------------------------
    // 4. Downloads Manager
    // -----------------------------------------------------------------------

    private val dlStatusLabels = mapOf(
        "queued" to "Awaiting download",
        "running" to "Download in progress",
        "paused" to "Paused",
        "completed" to "Installation complete",
        "failed" to "Download incomplete",
        "cancelled" to "Download cancelled",
    )

    internal fun orderedDownloads(ui: LauncherUi) = ui.storeDownloads?.tasks.orEmpty().let { all ->
        all.filter { it.status == "running" } + all.filter { it.status == "queued" } +
            all.asReversed().filter { !it.active }
    }

    fun packDownloads(w: LauncherStateWriter, ui: LauncherUi, translations: TranslationResult) {
        val queue = ui.storeDownloads
        val ordered = orderedDownloads(ui)

        w.u8(queue?.simultaneousDownloads ?: 3)
        w.bool(ordered.any { !it.active })
        w.str(ui.t("Download tasks"))
        w.str(ui.t("Simultaneous downloads"))
        w.str(ui.t("Delete all records"))
        w.str(ui.t("Clear completed, failed, cancelled and paused records? Installed files will be kept. Running and queued downloads will continue."))
        w.str(ui.t("No download tasks yet"))
        w.str("${ui.t("Browse available downloads")}  →")

        w.i32(ordered.size)
        for (task in ordered) {
            val running = task.status == "running"
            val current = if (running) queue?.liveTask(task.id) else null
            val pct = current?.optInt("progress", -1)?.takeIf { it >= 0 }
                ?: if (task.status in setOf("paused", "failed", "running", "queued")) task.savedProgress else -1
            val msg = current?.optString("message").takeIf { !it.isNullOrBlank() } ?: task.message
            val ico = when {
                task.method == "workshop.download" && task.args.optInt("appId") == 105600 -> 17
                task.method == "workshop.download" -> 2
                task.resumable -> 20
                else -> 19
            }
            val sizeStr = if (task.downloadedBytes > 0) String.format(Locale.US, "%.2f MB", task.downloadedBytes / 1_000_000.0) else ""
            val btns = mutableListOf<BtnSpec>()
            val canCancel = task.status == "queued" || current?.optBoolean("canCancel") == true
            if (canCancel) {
                btns.add(BtnSpec(ui.t(if (task.resumable) "Pause" else "Cancel task"), "downloads.cancel:${task.id}", style = 3, enabled = task.id !in (queue?.cancelling ?: emptyMap())))
            }
            if (!task.active) {
                if (task.status == "completed") {
                    val dest = when {
                        task.method == "download" -> "versions"
                        task.method != "workshop.download" -> "games"
                        task.args.optInt("appId") == 105600 -> "textures"
                        else -> "manage"
                    }
                    btns.add(BtnSpec(ui.t("View installed assets"), "nav:$dest", style = 1))
                } else {
                    btns.add(BtnSpec(ui.t(if (task.resumable) "Resume download" else "Download again"), "downloads.retry:${task.id}", style = 1))
                    if (task.method == "store.steam.download") {
                        btns.add(BtnSpec(ui.t("Manage Steam connection"), "nav:steam", style = 2))
                    }
                }
                btns.add(BtnSpec(ui.t("Delete record"), "downloads.remove:${task.id}"))
            }

            // Check if completed mod task has dependencies to inspect / download
            val mod = ui.state.optJSONArray("mods").objects().find {
                task.modId.isNotEmpty() && it.optString("id") == task.modId && task.instance == ui.state.optString("activeInstance")
            }
            if (mod != null) {
                val deps = mod.optJSONArray("dependencies").objects()
                val missingDeps = deps.filter { it.optString("status") in setOf("missing", "outdated") }
                if (missingDeps.isNotEmpty()) {
                    btns.add(BtnSpec("${ui.t("Download dependencies")} (${missingDeps.size})", "downloads.deps:${task.modId}", style = 2))
                }
            }

            w.u64(task.id)
            w.u8(ico)
            w.str(ui.t(task.source))
            w.str(if (task.method == "workshop.download") translations.title(task.downloadTitle()) else task.name)
            w.str(ui.t(dlStatusLabels[task.status] ?: task.status))
            w.str(sizeStr)
            w.str(if (msg.isNotBlank()) ui.t(msg) else "")
            w.i32(pct)
            w.bool(running)
            w.bool(task.status == "failed")
            w.bool(task.status == "completed")
            w.i32(btns.size)
            for (b in btns) {
                w.str(b.label); w.str(b.action); w.u8(b.style); w.bool(b.enabled)
            }
        }
    }

    // -----------------------------------------------------------------------
    // 5. Mod Source Projects (ModSources)
    // -----------------------------------------------------------------------

    fun packModProjects(w: LauncherStateWriter, context: Context, ui: LauncherUi, store: RustStoreState) {
        w.bool(store.modProjectsBusy)
        w.bool(File(context.filesDir, "editor-session.json").isFile)
        w.str(if (store.modProjectsError.isNotEmpty()) ui.t(store.modProjectsError) else "")
        w.str(ui.t("Source projects"))
        w.str(ui.t("Current instance · ModSources"))
        w.str(ui.t("New project"))
        w.str(ui.t("Import source folder"))
        w.str(ui.t("Refresh"))
        w.str(ui.t("Create a source project or import a folder containing build.txt to get started."))
        w.str(ui.t("Continue editing a legacy project"))
        w.str(ui.t("Reading projects…"))

        w.i32(store.modProjects.size)
        for (dir in store.modProjects) {
            w.str(dir.name)
            w.str("ModSources/${dir.name}")
            w.str(dir.absolutePath)
            w.u64(store.modProjectThumbIds[dir.absolutePath] ?: 0L)
        }
    }

    // -----------------------------------------------------------------------
    // 6. First-Run Legal Notice Screen
    // -----------------------------------------------------------------------

    fun packNotice(w: LauncherStateWriter, ui: LauncherUi, store: RustStoreState) {
        w.bool(store.noticeSaving)
        w.bool(store.noticeFailed)
        w.str(ui.t("Before you use the launcher"))
        w.str(ui.t("Could not save your choice. Try again."))
        w.str(ui.t("Exit launcher"))
        w.str(ui.t(if (store.noticeSaving) "Saving changes…" else "Agree and continue"))

        val sections = listOf(
            Triple(
                ui.t("Legal notice"),
                listOf(
                    ui.t("This project is a community tool with no official affiliation with Re-Logic, tModLoader, Valve, or GOG."),
                    ui.t("Terraria and third-party assets and trademarks belong to their respective owners. Obtain game assets through authorized channels and follow their terms of use."),
                    ui.t("The original launcher code is licensed under GPL-3.0-only. Third-party components follow their own license terms."),
                ).joinToString("\n\n"),
                listOf(
                    ui.t("Open-source license") to "$projectSite/blob/HEAD/LICENSE",
                    ui.t("Third-party notices") to "$projectSite/blob/HEAD/THIRD_PARTY_NOTICES.md",
                ),
            ),
            Triple(
                ui.t("Usage notes"),
                listOf(
                    "• ${ui.t("Check that your Terraria, tModLoader, and mod versions are compatible before importing them.")}",
                    "• ${ui.t("Export backups outside the launcher folder before reinstalling or clearing app data. Shared storage keeps only characters, worlds and mod files.")}",
                ).joinToString("\n"),
                emptyList(),
            ),
            Triple(
                ui.t("How to report an issue"),
                listOf(
                    "1. ${ui.t("Search the project’s GitHub Issues for an existing report. If you cannot find one, open a new issue.")}",
                    "2. ${ui.t("Include your phone model, Android version, launcher and tModLoader versions, steps to reproduce, and what you expected and observed. For mod-related issues, include the mod name and version.")}",
                    "3. ${ui.t("View and export logs under Settings → About → Diagnostic logs. Before sharing, remove account details, tokens and other personal information. Share logs without including game assets.")}",
                ).joinToString("\n"),
                listOf(ui.t("View GitHub Issues") to "$projectSite/issues"),
            ),
        )
        w.i32(sections.size)
        for ((heading, body, links) in sections) {
            w.str(heading)
            w.str(body)
            w.i32(links.size)
            for ((lbl, url) in links) {
                w.str(lbl)
                w.str(url)
            }
        }
    }

    // ---- Compact SettingPanel serializer helpers for Steam & GOG ----

    private data class BtnSpec(val label: String, val action: String, val style: Int = 0, val enabled: Boolean = true)

    private class PanelSpec(val title: String, val subtitle: String = "") {
        private val blocks = mutableListOf<(LauncherStateWriter) -> Unit>()

        fun addBanner(text: String, tone: Int = 0, btnLabel: String = "", btnAction: String = "") {
            blocks.add { w -> w.u8(0); w.str(text); w.u8(tone); w.str(btnLabel); w.str(btnAction) }
        }

        fun addAction(title: String, detail: String = "", icon: Int = 255, badge: String = "", buttons: List<BtnSpec> = emptyList()) {
            blocks.add { w ->
                w.u8(1); w.str(title); w.str(detail); w.u8(icon); w.str(badge)
                w.i32(buttons.size)
                for (b in buttons) { w.str(b.label); w.str(b.action); w.u8(b.style); w.bool(b.enabled) }
            }
        }

        fun addChips(title: String, chips: List<Triple<String, String, Boolean>>) {
            blocks.add { w ->
                w.u8(3); w.str(title); w.str(""); w.str("")
                w.i32(chips.size)
                for ((lbl, act, sel) in chips) { w.str(lbl); w.str(act); w.bool(sel); w.bool(true); w.i32(-1) }
            }
        }

        fun addKv(pairs: List<Pair<String, String>>) {
            blocks.add { w ->
                w.u8(6); w.i32(pairs.size)
                for ((k, v) in pairs) { w.str(k); w.str(v) }
            }
        }

        fun addHero(icon: Int, thumbId: Long, title: String, subtitle: String, badge: String) {
            blocks.add { w -> w.u8(9); w.u8(icon); w.u64(thumbId); w.str(title); w.str(subtitle); w.str(badge) }
        }

        fun writeTo(w: LauncherStateWriter) {
            w.str(title); w.str(subtitle)
            w.bool(false); w.bool(true); w.str("")
            w.bool(false); w.bool(false); w.str(""); w.str("")
            w.i32(blocks.size)
            for (b in blocks) b(w)
        }
    }
}
