package app.com.tmlpocket.feature.launcher

import android.content.Context
import android.net.Uri
import app.com.tmlpocket.feature.installation.platform.TranslationFiles
import app.com.tmlpocket.feature.mods.TranslationTitle
import app.com.tmlpocket.feature.mods.TranslationScope
import app.com.tmlpocket.feature.mods.TranslationTarget
import java.io.File
import java.lang.ref.WeakReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray

internal class InstalledModTranslator private constructor(private val context: Context) {
    val state = MutableStateFlow(TranslationState())
    private val runtime = TranslationRuntime(context, state, { database }, { packages })
    val foreground get() = runtime.foreground
    private val initialization = Mutex()
    private val publication = Mutex()
    private val files = TranslationFiles(context)
    private val database by lazy { TranslationDatabase(context) }
    private val packages: TranslationPackageOperations by lazy { TranslationPackageOperations(context, database, files, runtime::testPack) }
    private val preferences by lazy { context.getSharedPreferences("offline-translation", Context.MODE_PRIVATE) }
    @Volatile private var controller = WeakReference<LauncherController>(null)
    @Volatile private var launcherLanguage = "en"
    @Volatile private var warning = ""

    fun bind(value: LauncherController) { controller = WeakReference(value) }
    fun setForeground(value: Boolean) = runtime.setForeground(value)
    fun setPlaying(value: Boolean) = runtime.setPlaying(value)

    suspend fun initialize() = withContext(Dispatchers.IO) {
        initialization.withLock {
            if (state.value.revision != 0L) return@withLock
            if (!preferences.contains("enabled")) {
                check(preferences.edit().putBoolean("enabled", File(files.root, "enabled").isFile).commit())
            }
            warning = packages.recover()
            publish()
        }
    }

    private suspend fun publish(invalidate: Boolean = false) = publication.withLock {
        val old = state.value
        val target = preferences.getString("target", "").orEmpty()
        val language = TranslationTarget.effective(target, launcherLanguage)
        val managed = preferences.getString("managed", "zh-Hans") ?: "zh-Hans"
        val enabled = preferences.getBoolean("enabled", false)
        val installed = packages.installed
        val meta = database.metadata(managed)
        val effective = if (managed == language) meta else database.metadata(language)
        val generation = packages.current(language)?.directory?.name
        val changed = old.effectiveTargetLanguage != language || old.generation != generation || enabled != old.enabled
        val revision = if (changed || old.revision == 0L || effective.revision != old.contentRevision || invalidate) old.revision + 1 else old.revision
        val manageable = installed + database.languagesWithCorrections() + managed
        val next = TranslationState(enabled, revision, managed, language, target, installed, manageable,
            mapOf("title" to meta.titleCount, "full" to meta.fullOverviewCount, "segment" to meta.segmentCount,
                "global" to meta.globalCount), warning, generation, effective.revision)
        withContext(Dispatchers.Main.immediate) {
            if (changed || invalidate) runtime.invalidate()
            state.value = next
        }
    }

    private suspend fun change(invalidate: Boolean = false, operation: () -> Unit) = withContext(Dispatchers.IO) {
        initialize()
        operation()
        withContext(NonCancellable) { publish(invalidate) }
    }
    suspend fun setLauncherLanguage(language: String) {
        launcherLanguage = language
        change { }
    }
    suspend fun enable(value: Boolean) = change { check(preferences.edit().putBoolean("enabled", value).commit()) }
    suspend fun setTargetChoice(code: String) = change {
        require(code.isEmpty() || code in packages.installed)
        check(preferences.edit().putString("target", code).commit())
    }
    suspend fun setManagedLanguage(code: String) = change {
        require(code in TranslationTarget.supported)
        check(preferences.edit().putString("managed", code).commit())
    }

    private suspend fun <T> schedule(name: String, action: suspend () -> T): T {
        initialize()
        val host = controller.get() ?: throw TranslationFailure("Translation package unavailable")
        return host.translationOperation("translation.$name", action)
    }
    val pendingReview get() = packages.pendingReview
    suspend fun preparePackageImport(files: JSONArray) = schedule("prepare") { packages.prepare(files, null) }
    suspend fun prepareCorrectionsImport(files: JSONArray, language: String) = schedule("prepare") { packages.prepare(files, language) }
    suspend fun commit(preview: ImportPreview, manageImportedLanguage: Boolean = true): ImportPreview? = schedule("commit") {
        val refreshed = packages.commit(preview.operationId)
        if (refreshed == null) withContext(NonCancellable + Dispatchers.IO) {
            if (preview.fullPack && manageImportedLanguage) preferences.edit().putString("managed", preview.language).apply()
            if (packages.installed.contains(preview.language)) warning = ""
            publish()
        }
        refreshed
    }
    suspend fun cancel(operationId: String) = withContext(NonCancellable + Dispatchers.IO) { packages.cancel(operationId) }
    val pendingExport get() = packages.pendingExport
    suspend fun prepareExport(language: String, complete: Boolean) = schedule("export") {
        packages.prepareExport(language, complete)
    }
    suspend fun deliverExport(snapshot: String, destination: Uri) = schedule("export") {
        packages.deliverExport(snapshot, destination)
    }
    suspend fun discardExport(snapshot: String) = schedule("export") { packages.deliverExport(snapshot, null) }
    suspend fun removePack(language: String) = schedule("remove") { change { packages.remove(language) } }
    suspend fun clearAutomaticCache(language: String) = change(language == state.value.effectiveTargetLanguage) { database.clearAutomatic(language) }
    suspend fun corrections(language: String) = withContext(Dispatchers.IO) { database.corrections(language).map { it.row() } }
    suspend fun workshopCorrections(language: String, workshopId: String, sources: List<String>) = withContext(Dispatchers.IO) {
        buildList {
            database.workshopTitle(language, workshopId)?.let { add(it.row()) }
            database.workshopOverview(language, workshopId)?.let { add(it.row()) }
            database.workshopSegments(language, workshopId, sources).values.forEach { add(it.row()) }
            database.globalSegments(language, sources).values.forEach { add(it.row()) }
        }
    }
    suspend fun saveCorrection(row: CorrectionRow) = change {
        require(row.language in TranslationTarget.supported)
        database.saveCorrection(row.validated())
    }
    suspend fun resetCorrection(row: CorrectionRow) = change { database.deleteCorrection(row.validated().key) }

    suspend fun translateTitles(revision: Long, titles: Collection<TranslationTitle>) =
        runtime.translateTitles(revision, titles)

    suspend fun translate(
        revision: Long, texts: List<String>, scope: TranslationScope, preview: (Map<String, String>) -> Unit,
    ) = runtime.translate(revision, texts, scope, preview)

    companion object {
        @Volatile private var instance: InstalledModTranslator? = null
        fun get(context: Context): InstalledModTranslator = instance ?: synchronized(this) {
            instance ?: InstalledModTranslator(context.applicationContext).also { instance = it }
        }
    }
}
