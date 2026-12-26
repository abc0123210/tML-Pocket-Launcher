package app.com.tmlpocket.feature.launcher.ui

import android.content.SharedPreferences
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

internal data class StoreTask(
    val id: Long,
    val method: String,
    val args: JSONObject,
    val name: String,
    val source: String,
    val instance: String,
    val status: String = "queued",
    val message: String = "",
    val modId: String = "",
    val downloadedBytes: Long = 0,
    val savedProgress: Int = -1,
    val translationModId: String = "",
) {
    val active
        get() = status == "running" || status == "queued"

    val resumable
        get() = method == "download" || method == "workshop.download"

    fun save() =
        params(
            "id" to id,
            "method" to method,
            "params" to args,
            "name" to name,
            "source" to source,
            "instance" to instance,
            "status" to status,
            "message" to message,
            "installedModId" to modId,
            "translationModId" to translationModId,
            "downloadedBytes" to downloadedBytes,
            "savedProgress" to savedProgress,
        )
}

private val methods =
    setOf("download", "store.steam.download", "store.gog.download", "workshop.download")
private val statuses = setOf("queued", "running", "paused", "cancelled", "failed", "completed")
private const val TASK_HISTORY_LIMIT = 200

internal class StoreDownloads(
    private val prefs: SharedPreferences,
    private val session: LauncherSession,
    private val discardWorkshop: (Long) -> Unit = {},
) {
    val tasks = mutableStateListOf<StoreTask>()
    val activeInstance: String get() = session.state.optString("activeInstance")
    var focused by mutableStateOf<Long?>(null)
    val cancelling = mutableStateMapOf<Long, Boolean>()
    var simultaneousDownloads by mutableIntStateOf(prefs.getInt("simultaneousDownloads", 3).coerceIn(1, 5))
        private set

    fun changeDownloadLimit(count: Int) {
        require(count in 1..5)
        simultaneousDownloads = count
        prefs.edit().putInt("simultaneousDownloads", count).apply()
    }

    fun liveTask(id: Long): JSONObject? =
        session.state.optJSONObject("activeDownloads")?.optJSONObject(id.toString())

    val installed = mutableStateListOf<Pair<String, String>>()
    private var sequence = 0L
    var guidedDownloadId: Long? = null

    init {
        val saved = runCatching { JSONArray(prefs.getString("tasks", "[]")) }.getOrNull()
        val restored = saved.objects().mapNotNull(::parseTask).distinctBy { it.id }
        sequence = restored.maxOfOrNull { it.id } ?: 0L
        tasks.addAll(restored)
        trimHistory()
    }

    private fun parseTask(entry: JSONObject): StoreTask? {
        val id = entry.optLong("id")
        val method = entry.optString("method")
        val args = entry.optJSONObject("params") ?: JSONObject()
        var status = entry.optString("status")
        if (
            method !in methods ||
                status !in statuses ||
                id !in 1L..9_007_199_254_740_991L ||
                entry.opt("name") !is String ||
                entry.opt("source") !is String
        )
            return null
        val validArgs =
            when (method) {
                "download" -> Regex("(?:gitee-)?[0-9]{1,19}").matches(args.optString("id"))
                "store.gog.download" -> args.optString("id").isNotEmpty()
                "workshop.download" ->
                    args.optInt("appId") in listOf(1281930, 105600) &&
                        (Regex("[0-9]{1,20}").matches(args.optString("id")) ||
                            args.optString("expectedMod").isNotBlank())
                else -> true
            }
        if (!validArgs) return null
        if (status == "running") status = if (method in setOf("download", "workshop.download")) "paused" else "cancelled"
        return StoreTask(
            id,
            method,
            args,
            entry.optString("name"),
            entry.optString("source"),
            entry.optString("instance"),
            status,
            entry.optString("message"),
            entry.optString("installedModId"),
            entry.optLong("downloadedBytes"),
            if (entry.has("savedProgress")) entry.optInt("savedProgress").coerceIn(-1, 100) else -1,
            entry.libraryString("translationModId"),
        )
    }

    fun importLegacy(records: List<JSONObject>) {
        val current = tasks.toList()
        val old = records.mapNotNull(::parseTask).distinctBy { it.id }
        val currentIds = current.mapTo(hashSetOf()) { it.id }
        sequence = maxOf(sequence, old.maxOfOrNull { it.id } ?: 0L)
        val merged =
            old.map {
                if (it.id in currentIds) it.copy(id = ++sequence) else it
            } + current
        tasks.clear()
        tasks.addAll(merged)
        save(importedLegacy = true)
    }

    private fun trimHistory() {
        if (tasks.size <= TASK_HISTORY_LIMIT) return
        val history = tasks.filter { !it.active && it.status != "paused" }
        if (history.size > TASK_HISTORY_LIMIT) {
            val expired = history.take(history.size - TASK_HISTORY_LIMIT).toHashSet()
            expired.filter { it.method == "workshop.download" }.forEach { discardWorkshop(it.id) }
            tasks.removeAll(expired)
            if (expired.any { it.id == focused }) focused = null
        }
    }

    private fun save(importedLegacy: Boolean = false) {
        trimHistory()
        val editor = prefs.edit().putString("tasks", JSONArray(tasks.map(StoreTask::save)).toString())
        if (importedLegacy) editor.putBoolean("legacyImported", true)
        editor.apply()
        session.updateTransfers()
    }

    private fun replace(task: StoreTask) {
        val index = tasks.indexOfFirst { it.id == task.id }
        if (index >= 0) {
            tasks[index] = task
            save()
        }
    }

    fun matching(method: String, args: JSONObject): StoreTask? =
        tasks.find { task ->
            task.method == method &&
                task.instance == session.state.optString("activeInstance") &&
                (task.active || task.resumable && task.status == "paused") &&
                when (method) {
                    "store.steam.download" -> true
                    "workshop.download" ->
                        task.args.optInt("appId") == args.optInt("appId") &&
                            if (task.args.has("id") && args.has("id"))
                                task.args.optString("id") == args.optString("id")
                            else
                                args.optString("expectedMod").isNotBlank() &&
                                    listOf("expectedMod", "minimumVersion", "expectedVersion").all {
                                        task.args.optString(it) == args.optString(it)
                                    }
                    else -> task.args.optString("id") == args.optString("id")
                }
        }

    fun enqueue(method: String, params: JSONObject, name: String, source: String, translationModId: String = ""): Long? {
        require(method in methods)
        val show = method != "workshop.download" || params.optInt("appId") != 1281930
        matching(method, params)?.let {
            if (show) focused = it.id
            return it.id
        }
        if (tasks.size >= TASK_HISTORY_LIMIT) {
            val oldest = tasks.indexOfFirst { !it.active && it.status != "paused" }
            if (oldest < 0) {
                session.ui?.notify("The download queue is full. Finish or cancel a task first.")
                return null
            }
            tasks.removeAt(oldest).takeIf { it.method == "workshop.download" }?.let { discardWorkshop(it.id) }
        }
        val task =
            StoreTask(
                ++sequence,
                method,
                JSONObject(params.toString()),
                name,
                source,
                session.state.optString("activeInstance"),
                translationModId = translationModId,
            )
        tasks.add(task)
        save()
        if (show) focused = task.id
        return task.id
    }

    fun enqueueModUpdates(updates: List<Pair<String, JSONObject>>) {
        val instance = session.state.optString("activeInstance")
        val batchIds = hashSetOf<Pair<Int, String>>()
        val pending = updates.mapNotNull { (title, args) ->
            val key = args.getInt("appId") to args.getString("id")
            if (matching("workshop.download", args) != null || !batchIds.add(key)) {
                return@mapNotNull null
            }
            StoreTask(
                ++sequence,
                "workshop.download",
                JSONObject(args.toString()),
                title,
                "tModLoader Workshop",
                instance,
            )
        }
        if (pending.isNotEmpty()) {
            tasks.addAll(pending)
            save()
        }
    }

    fun retry(task: StoreTask) {
        if (task.active) return
        val other = matching(task.method, task.args)
        if (other != null && other.id != task.id) {
            focused = other.id
            return
        }
        tasks.removeAll { it.id == task.id }
        tasks.add(task.copy(status = "queued", message = ""))
        save()
        focused = task.id
    }

    fun remove(task: StoreTask) {
        if (task.active) return
        if (focused == task.id) focused = null
        if (task.method == "workshop.download") discardWorkshop(task.id)
        tasks.removeAll { it.id == task.id }
        save()
    }

    fun clearRecords() {
        tasks.filter { !it.active && it.method == "workshop.download" }.forEach { discardWorkshop(it.id) }
        tasks.removeAll { !it.active }
        if (tasks.none { it.id == focused }) focused = null
        save()
    }

    suspend fun cancel(task: StoreTask) {
        val current = tasks.find { it.id == task.id } ?: return
        if (current.status == "queued") {
            replace(current.copy(status = if (current.resumable) "paused" else "cancelled"))
        } else if (current.status == "running" && liveTask(task.id)?.optBoolean("canCancel") == true && task.id !in cancelling) {
            cancelling[task.id] = true
            try {
                session.transfer("cancel", params("operation" to task.method, "taskId" to task.id))
            } catch (e: CancellationException) {
                cancelling.remove(task.id)
                throw e
            } catch (e: Exception) {
                cancelling.remove(task.id)
                session.ui?.notify(e.message.orEmpty())
            }
        }
    }

    private fun nextTask(): StoreTask? {
        if (!session.state.optBoolean("downloadAdmissionOpen") ||
            session.state.optString("activeInstance").isBlank() ||
            tasks.count { it.status == "running" } >= simultaneousDownloads
        ) return null
        return tasks.firstOrNull { it.status == "queued" }
    }

    suspend fun runQueue(): Unit = coroutineScope {
        while (true) {
            snapshotFlow { nextTask()?.id }.first { it != null }
            val task = nextTask() ?: continue
            if (
                task.instance.isNotEmpty() && session.state.optString("activeInstance") != task.instance
            ) {
                replace(task.copy(status = "failed", message = "Switch back to the original game instance and try again."))
                continue
            }
            replace(task.copy(status = "running"))
            launch(start = CoroutineStart.UNDISPATCHED) { runTask(task) }
        }
    }

    private suspend fun runTask(task: StoreTask) = coroutineScope {
        val monitor = if (task.method == "workshop.download") launch {
            snapshotFlow { liveTask(task.id) }.collect { live ->
                if (live != null && live.optString("message").startsWith("Downloading Workshop content · ")) {
                    val current = tasks.firstOrNull { it.id == task.id } ?: return@collect
                    val percent = live.optInt("progress")
                    if (current.status == "running" && current.savedProgress != percent)
                        replace(current.copy(savedProgress = percent))
                }
            }
        } else null
        try {
            val result = session.transfer(task.method, JSONObject(task.args.toString()).put("taskId", task.id)) as? JSONObject
            val ui = session.ui
            val modId = result?.takeUnless { it.isNull("modId") }?.optString("modId").orEmpty()
            replace(task.copy(status = "completed", modId = modId, downloadedBytes = result?.optLong("downloadedBytes") ?: 0))
            if (modId.isNotBlank()) installed.add(task.instance to modId)
            ui?.notify(ui.t("{name} was downloaded, verified, and installed.").replace("{name}", task.name), "Tasks")
            if (task.method == "download" && ui?.guidedSetupStage == GuidedSetupStage.DownloadingTml && guidedDownloadId == task.id) {
                if (focused == task.id) focused = null
                ui.onGuidedTmlReady()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val error = e.message ?: "The download did not finish. Try again."
            val cancelled = task.id in cancelling && ("Cancel" in error || error.contains("cancel", true))
            val status = when {
                !cancelled -> "failed"
                task.resumable -> "paused"
                else -> "cancelled"
            }
            val current = tasks.firstOrNull { it.id == task.id } ?: task
            replace(current.copy(status = status, message = if (status == "paused") "" else error))
            val ui = session.ui
            if (task.method == "download" && ui?.guidedSetupStage == GuidedSetupStage.DownloadingTml && guidedDownloadId == task.id) {
                ui.guidedSetupStage = GuidedSetupStage.ChooseTml
            }
            if (!cancelled) ui?.notify(ui.t(error))
        } finally {
            monitor?.cancel()
            cancelling.remove(task.id)
        }
    }
}

internal val LocalStoreDownloads =
    staticCompositionLocalOf<StoreDownloads> { error("StoreDownloadHost is required") }

@Composable
internal fun StoreDownloadHost(
    ui: LauncherUi,
    suppressDialogs: Boolean = false,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val queue = ui.session.queue
    LaunchedEffect(queue) {
        withFrameNanos {}
        StoreLegacyData.restore(context, ui, queue)
        ui.session.startQueue()
    }
    CompositionLocalProvider(LocalStoreDownloads provides queue) {
        content()
        val installed = queue.installed.firstOrNull()
        val dependencyMod =
            installed?.let { (instance, modId) ->
                if (queue.activeInstance == instance)
                    ui.state.optJSONArray("mods").objects().find { it.optString("id") == modId }
                else null
            }
        val missing =
            dependencyMod?.optJSONArray("dependencies").objects().filter {
                !it.optBoolean("optional") && it.optString("status") in setOf("missing", "outdated")
            }.map { it.asDependency() }.filterNot { queue.pendingDependency(it)?.active == true }
        if (installed != null && missing.isEmpty()) {
            LaunchedEffect(installed) { queue.installed.remove(installed) }
        }
        val focusedId = queue.focused
        if (focusedId != null && suppressDialogs) {
            LaunchedEffect(focusedId) { queue.focused = null }
        }
    }
}
