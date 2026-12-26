package app.com.tmlpocket.feature.launcher

import app.com.tmlpocket.feature.installation.domain.StandardTerm
import app.com.tmlpocket.feature.installation.domain.StandardTermKind
import app.com.tmlpocket.feature.installation.domain.StandardTermScope
import app.com.tmlpocket.feature.installation.domain.TranslationPack
import app.com.tmlpocket.feature.mods.LocalBatchEngine
import app.com.tmlpocket.feature.mods.TranslationMemory
import app.com.tmlpocket.feature.mods.TranslationScope
import app.com.tmlpocket.feature.mods.TranslationTitle
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TranslationPipelineTest {
    @get:Rule val temp = TemporaryFolder()

    private val policyCalls = mutableListOf<String>()
    private val worker = object : LocalBatchEngine {
        override suspend fun process(texts: List<String>, scope: TranslationScope, preview: suspend (List<String>) -> Unit): List<String> {
            policyCalls += texts
            return texts.map { "Script result" }
        }
    }

    @Test fun probeUsesTheLiveAdapterEvenWhenNoModelIsNeededForThePolicySample() = runBlocking {
        val directory = temp.newFolder()
        val rule = StandardTerm(StandardTermScope.GLOBAL, "", 0, "Crafting station", "Mapped", StandardTermKind.EXACT)
        val pack = TranslationPack(directory, "zh-Hans", "fp", "standard", JSONObject(), emptySet(), listOf(rule))
        var direct = 0
        for ((kind, expected) in mapOf("standard" to "Mapped", "pinned-js" to "Script result")) {
            val pipeline = TranslationPipeline(pack.copy(policy = kind), worker)
            val scope = TranslationScope("overview")
            assertEquals(expected, pipeline.request().translate(listOf("Crafting station"), scope).single())
            policyCalls.clear()
            pipeline.probe { _, _ -> direct++; "Model result" }
            assertEquals(if (kind == "pinned-js") listOf("Crafting station") else emptyList<String>(), policyCalls)
        }
        assertThrows(TranslationFailure::class.java) { TranslationPipeline(pack.copy(policy = "unknown"), worker) }
        assertEquals(2, direct)
        assertTrue(runCatching { TranslationPipeline(pack, worker).probe { sample, _ -> sample } }.isFailure)
    }

    @Test fun listBatchesOnlyEquivalentPoliciesAndKeepsCacheKeysPerItem() = runBlocking {
        val calls = mutableListOf<Pair<TranslationScope, List<String>>>()
        val engine = object : LocalBatchEngine {
            override suspend fun process(texts: List<String>, scope: TranslationScope, preview: suspend (List<String>) -> Unit): List<String> {
                calls += scope to texts
                return texts.map { it.uppercase() }
            }
        }
        val saved = mutableMapOf<TranslationScope, Map<String, String>>()
        val memory = object : TranslationMemory {
            override fun read(scope: TranslationScope, keys: List<String>) =
                if (scope.workshopId == "7") mapOf("Tools" to "Cached") else saved[scope].orEmpty()
            override fun save(scope: TranslationScope, values: Map<String, String>) { saved[scope] = values }
        }
        val terms = listOf(
            StandardTerm(StandardTermScope.MOD, "Alpha", 1, "Tools", "Mod", StandardTermKind.EXACT),
            StandardTerm(StandardTermScope.WORKSHOP, "1", 1, "Tools", "Workshop", StandardTermKind.EXACT),
        )
        val pack = TranslationPack(temp.newFolder(), "es", "fp", "standard", JSONObject(), emptySet(), terms)
        val pipeline = TranslationPipeline(pack, engine)
        val titles = listOf(
            TranslationTitle("Tools", "1", "Alpha"), TranslationTitle("Tools", "2", "alpha"),
            TranslationTitle("Tools", "3", "Beta"), TranslationTitle("Tools", "4", "Gamma"),
            TranslationTitle("Blocks", "5"), TranslationTitle("Tools", "7"),
        )
        val results = pipeline.request(memory).translateTitles(titles, pipeline::titleScope)
        assertEquals(listOf("Workshop", "Mod", "TOOLS", "TOOLS", "BLOCKS", "Cached"), titles.map(results::get))
        assertEquals(listOf("Tools", "Blocks"), calls.single().second)
        assertEquals(titles.take(5).map { it.scope }.toSet(), saved.keys)
        assertEquals(results, pipeline.request(memory).translateTitles(titles, pipeline::titleScope))
        assertEquals(1, calls.size)
        calls.clear()
        val script = TranslationPipeline(pack.copy(policy = "pinned-js"), engine)
        val scoped = titles.take(2) + titles.first().copy(source = "Blocks")
        script.request().translateTitles(scoped, script::titleScope)
        assertEquals(listOf(titles[0].scope to listOf("Tools", "Blocks"), titles[1].scope to listOf("Tools")), calls)
    }

    @Test fun titleBatchesRespectBothLimitsAndNeverTranslateMarkup() = runBlocking {
        val sizes = mutableListOf<Int>()
        val engine = object : LocalBatchEngine {
            override suspend fun process(texts: List<String>, scope: TranslationScope, preview: suspend (List<String>) -> Unit): List<String> {
                assertTrue(texts.sumOf { it.length } <= 8192 && texts.none { '[' in it })
                sizes += texts.size
                return texts.map { it.uppercase() }
            }
        }
        val pack = TranslationPack(temp.newFolder(), "es", "fp", "standard", JSONObject(), emptySet())
        val pipeline = TranslationPipeline(pack, engine)
        for (length in listOf(1, 1024)) {
            val titles = ('a'..'z').map { TranslationTitle("[b]" + it.toString().repeat(length) + "[/b]") }
            val results = pipeline.request().translateTitles(titles, pipeline::titleScope)
            assertEquals(26, results.size)
            assertEquals("[b]" + "A".repeat(length) + "[/b]", results[titles.first()])
        }
        assertEquals(listOf(24, 2, 8, 8, 8, 2), sizes)
    }
}
