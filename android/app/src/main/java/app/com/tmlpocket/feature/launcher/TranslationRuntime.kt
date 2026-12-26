package app.com.tmlpocket.feature.launcher

import android.content.Context
import app.com.tmlpocket.feature.installation.domain.TranslationPack
import app.com.tmlpocket.feature.mods.ScopedTranslations
import app.com.tmlpocket.feature.mods.TranslationMemory
import app.com.tmlpocket.feature.mods.TranslationScope
import app.com.tmlpocket.feature.mods.TranslationTitle
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** One engine slot. Only the main thread changes the active worker or lifecycle. */
internal class TranslationRuntime(
    private val context: Context,
    private val state: MutableStateFlow<TranslationState>,
    private val database: () -> TranslationDatabase,
    private val packages: () -> TranslationPackageOperations,
) {
    val foreground = MutableStateFlow(false)
    private val inference = Mutex()
    private val lifecycle = AtomicLong()
    @Volatile private var worker: ModTranslationWorker? = null
    @Volatile private var testing: ModTranslationWorker? = null
    private var workerGeneration: String? = null
    private var resumed = false
    private var playing = false

    fun setForeground(value: Boolean) { resumed = value; updateActivity() }
    fun setPlaying(value: Boolean) { playing = value; updateActivity() }
    private fun updateActivity() {
        val active = resumed && !playing
        if (active == foreground.value) return
        lifecycle.incrementAndGet()
        foreground.value = active
        if (!active) {
            invalidate()
            testing?.close()
        }
    }

    internal val rendererOpen get() = worker?.isOpen == true || testing?.isOpen == true

    fun invalidate() {
        worker?.close()
        worker = null
        workerGeneration = null
    }

    suspend fun testPack(pack: TranslationPack) {
        val epoch = lifecycle.get()
        fun active() = foreground.value && epoch == lifecycle.get()
        val test = ModTranslationWorker(context, pack, ::active)
        try {
            withContext(Dispatchers.Main.immediate) {
                check(active())
                testing = test
                invalidate()
            }
            test.probe()
            check(active())
        } catch (failure: Exception) {
            if (failure is CancellationException && failure !is TimeoutCancellationException) throw failure
            if (failure is TranslationFailure) throw failure
            throw TranslationFailure("Translation test failed", failure)
        } finally {
            withContext(NonCancellable + Dispatchers.Main.immediate) { test.close(); testing = null }
        }
    }

    suspend fun translateTitles(revision: Long, titles: Collection<TranslationTitle>): Map<TranslationTitle, String> =
        request(revision) { session, pack, memory, current ->
            val ids = titles.mapNotNullTo(linkedSetOf()) { it.scope.workshopId.ifEmpty { null } }
            val manual = database().visibleTitles(session.effectiveTargetLanguage, session.contentRevision, pack.fingerprint, ids)
            val result = linkedMapOf<TranslationTitle, String>()
            val remaining = titles.filter { title ->
                val value = manual[title.workshopId]
                if (value != null && value != title.source) result[title] = value
                value == null && title.source.isNotBlank()
            }
            if (remaining.isNotEmpty()) {
                result += runPipeline(pack, memory, current) { pipeline, guarded ->
                    pipeline.request(guarded).translateTitles(remaining, pipeline::titleScope)
                }
            }
            result
        }

    suspend fun translate(
        revision: Long, texts: List<String>, scope: TranslationScope, preview: (Map<String, String>) -> Unit,
    ): Map<String, String> = request(revision) { _, pack, memory, current ->
        if (texts.size == 1 && scope.complete && (scope.scene == "title" || scope.scene == "overview")) {
            memory.full(scope)?.let { return@request mapOf(texts.single() to it) }
        }
        runPipeline(pack, memory, current) { pipeline, guarded ->
            val values = pipeline.request(guarded).translate(texts, scope.copy(complete = false)) { partial ->
                withContext(Dispatchers.Main.immediate) { if (current()) preview(partial) }
            }
            texts.zip(values).toMap()
        }
    }

    private suspend fun <K> request(
        revision: Long,
        action: suspend (TranslationState, TranslationPack, TranslationMemory, () -> Boolean) -> Map<K, String>,
    ): Map<K, String> = withContext(Dispatchers.IO) {
        val session = state.value
        val generation = session.generation ?: return@withContext emptyMap()
        val job = currentCoroutineContext()
        val epoch = lifecycle.get()
        fun current() = job.isActive && foreground.value && epoch == lifecycle.get() && session.enabled &&
            revision == session.revision && state.value.revision == revision && state.value.generation == generation
        if (!current()) return@withContext emptyMap()
        val store = packages()
        val pack = store.acquire(session.effectiveTargetLanguage) ?: return@withContext emptyMap()
        try {
            if (pack.directory.name != generation) return@withContext emptyMap()
            val memory = database().memory(session.effectiveTargetLanguage, session.contentRevision, pack.fingerprint)
            val values = action(session, pack, memory, ::current)
            if (current()) values else emptyMap()
        } catch (failure: Exception) {
            job.ensureActive()
            reportFailure(failure, ::current)
            emptyMap()
        } finally {
            store.release(pack)
        }
    }

    private suspend fun <K> runPipeline(
        pack: TranslationPack, memory: TranslationMemory, current: () -> Boolean,
        action: suspend (TranslationPipeline, TranslationMemory) -> Map<K, String>,
    ): Map<K, String> = inference.withLock {
        if (!current() || testing != null) return@withLock emptyMap()
        val guarded = object : TranslationMemory by memory {
            override fun saveTitles(values: ScopedTranslations) {
                if (current()) memory.saveTitles(values)
            }

            override fun save(scope: TranslationScope, values: Map<String, String>) {
                if (current()) memory.save(scope, values)
            }
        }
        try {
            val engine = withContext(Dispatchers.Main.immediate) {
                check(current() && testing == null)
                if (workerGeneration != pack.directory.name) invalidate()
                val epoch = lifecycle.get()
                worker ?: ModTranslationWorker(context, pack) {
                    foreground.value && testing == null && lifecycle.get() == epoch && workerGeneration == pack.directory.name
                }.also {
                    worker = it
                    workerGeneration = pack.directory.name
                }
            }
            action(engine.pipeline, guarded)
        } catch (failure: Exception) {
            currentCoroutineContext().ensureActive()
            reportFailure(failure, current)
            emptyMap()
        }
    }

    private fun reportFailure(failure: Exception, current: () -> Boolean) {
        state.update {
            if (current() && testing == null) it.copy(error = (failure as? TranslationFailure)?.key
                ?: "Translation failed. Showing original text.") else it
        }
    }
}
