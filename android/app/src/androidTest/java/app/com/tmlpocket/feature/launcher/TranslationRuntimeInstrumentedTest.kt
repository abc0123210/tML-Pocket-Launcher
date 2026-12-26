package app.com.tmlpocket.feature.launcher

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.com.tmlpocket.feature.installation.domain.TranslationExtensionStore
import app.com.tmlpocket.feature.installation.domain.TranslationPack
import java.io.File
import java.util.UUID
import kotlinx.coroutines.NonCancellable
import org.junit.Assume.assumeTrue
import app.com.tmlpocket.feature.mods.TranslationScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TranslationRuntimeInstrumentedTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun approvedChinesePackageRunsScopedPolicyAndRealInferenceInWebView() = runBlocking {
        // Only the test runner can opt in. The model and user dictionaries never enter either APK.
        assumeTrue(InstrumentationRegistry.getArguments().getString("chinesePackage") == "true")
        val input = File(context.filesDir, "translation-test/zh-Hans.zip")
        assertTrue("Missing private Chinese test package", input.isFile)
        val token = UUID.randomUUID().toString()
        val root = File(context.cacheDir, "translation-webview-$token")
        check(root.mkdir())
        try {
            val pack = withContext(Dispatchers.IO) {
                input.inputStream().use { TranslationExtensionStore(root).prepare(it) }
            }
            assertEquals("zh-Hans", pack.language)
            assertEquals("pinned-js", pack.policy)
            val worker = ModTranslationWorker(context, pack) { true }
            try {
                withTimeout(180_000) {
                    val workshop = TranslationScope("overview", workshopId = "2563851005")
                    val question = "Which Mod Is This From?"
                    val result = worker.process(listOf(question), workshop) {}.single()
                    assertEquals(scopedValue(pack, "id:2563851005", "=${question.lowercase()}"), result)
                    val crafting = TranslationScope("overview", modId = "CalamityMod", topic = "crafting:prose")
                    val terms = worker.process(listOf("Rogue", "Bar"), crafting) {}
                    assertEquals(scopedValue(pack, "mod:calamitymod", "rogue"), terms.first())
                    val bars = worker.process(listOf("Bar", "{0}"), TranslationScope("overview", topic = "bars:prose")) {}
                    assertNotEquals(terms.last(), bars.first())
                    assertEquals("{0}", bars.last())
                    // The forced model call cannot be satisfied by a rule, a correction or a cache hit.
                    worker.probe()
                }
            } finally {
                withContext(NonCancellable + Dispatchers.Main.immediate) { worker.close() }
            }
        } finally {
            check(root.canonicalFile.parentFile == context.cacheDir.canonicalFile && root.name == "translation-webview-$token")
            root.deleteRecursively()
        }
    }

    private fun scopedValue(pack: TranslationPack, ownerKey: String, term: String): String {
        fun lookup(path: String, key: String): String {
            check(path in pack.readable)
            return File(pack.directory, path).useLines { rows ->
                rows.single { it.substringBefore('\t') == key }.substringAfter('\t')
            }
        }
        val index = pack.manifest.getString("profiles")
        val owner = lookup(index, ownerKey)
        val bucket = lookup(index, "bucket:$owner")
        return lookup("dictionaries/scope-$bucket.tsv", "$owner:$term")
    }

    // Stop the actual WebView during page startup, before any model resource is requested.
    private fun fixture() = TranslationPack(
        context.cacheDir, "es", "test", "standard", JSONObject().put("model", JSONObject()), emptySet(),
    )

    @Test fun closeDuringStartupUnblocksTheCallAndAllowsANewRenderer() = runBlocking {
        val worker = ModTranslationWorker(context, fixture()) { true }
        withContext(Dispatchers.Main.immediate) {
            try {
                repeat(2) {
                    val pending = async(start = CoroutineStart.UNDISPATCHED) {
                        runCatching { worker.process(listOf("Tools"), TranslationScope("title")) {} }
                    }
                    assertTrue(worker.isOpen)
                    worker.close()
                    worker.close()
                    assertFalse(worker.isOpen)
                    assertTrue(withTimeout(3000) { pending.await() }.isFailure)
                }
            } finally {
                worker.close()
            }
        }
    }

    @Test fun backgroundAndGameEntryReleaseTheProbeEvenAcrossImmediateResume() = runBlocking {
        val runtime = TranslationRuntime(context, MutableStateFlow(TranslationState()),
            { error("Unexpected database access") }, { error("Unexpected package access") })
        withContext(Dispatchers.Main.immediate) {
            try {
                assertFalse(runtime.foreground.value)
                runtime.setForeground(true)
                for (playing in listOf(false, true)) {
                    val pending = async(start = CoroutineStart.UNDISPATCHED) { runCatching { runtime.testPack(fixture()) } }
                    assertTrue(runtime.rendererOpen)
                    if (playing) runtime.setPlaying(true) else runtime.setForeground(false)
                    assertFalse(runtime.foreground.value)
                    assertFalse(runtime.rendererOpen)
                    runtime.setForeground(true)
                    if (playing) assertFalse(runtime.foreground.value)
                    runtime.setPlaying(false)
                    assertTrue(runtime.foreground.value)
                    assertTrue(withTimeout(3000) { pending.await() }.exceptionOrNull() is TranslationFailure)
                    assertFalse(runtime.rendererOpen)
                }
            } finally {
                runtime.setForeground(false)
            }
        }
    }
}
