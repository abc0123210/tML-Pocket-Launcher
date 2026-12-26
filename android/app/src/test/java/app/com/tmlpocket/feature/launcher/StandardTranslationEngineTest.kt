package app.com.tmlpocket.feature.launcher

import app.com.tmlpocket.feature.installation.domain.StandardTerm
import app.com.tmlpocket.feature.installation.domain.StandardTermKind
import app.com.tmlpocket.feature.installation.domain.StandardTermScope
import app.com.tmlpocket.feature.mods.LocalBatchEngine
import app.com.tmlpocket.feature.mods.TranslationScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StandardTranslationEngineTest {
    private class RecordingModel : LocalBatchEngine {
        val batches = mutableListOf<List<String>>()
        override suspend fun process(
            texts: List<String>, scope: TranslationScope, preview: suspend (List<String>) -> Unit,
        ): List<String> {
            batches += texts
            return texts.map { "<${scope.modId}:${scope.workshopId}:$it>" }
        }
    }

    @Test fun workshopRulesBeatModAndGlobalRulesBeforePriority() = runBlocking {
        val model = RecordingModel()
        val engine = StandardTranslationEngine(listOf(
            StandardTerm(StandardTermScope.GLOBAL, "", 1000, "Potion", "Global", StandardTermKind.EXACT),
            StandardTerm(StandardTermScope.MOD, "Example.Mod", -10, "Potion", "Mod", StandardTermKind.EXACT),
            StandardTerm(StandardTermScope.WORKSHOP, "1234567890", -100, "Potion", "Workshop", StandardTermKind.EXACT),
        ), model)
        assertEquals(listOf("Workshop"), engine.process(listOf("Potion"), TranslationScope("overview", "Example.Mod", "1234567890")) {})
        assertTrue(model.batches.isEmpty())
        assertEquals(listOf("Mod"), engine.process(listOf("Potion"), TranslationScope("overview", "Example.Mod", "999")) {})
        assertEquals(listOf("Global"), engine.process(listOf("Potion"), TranslationScope("overview", "Other.Mod", "999")) {})
    }

    @Test fun protectsExactTermAndTranslatesOnlyUnresolvedText() = runBlocking {
        val model = RecordingModel()
        val engine = StandardTranslationEngine(listOf(
            StandardTerm(StandardTermScope.GLOBAL, "", 1, "[i:42]", "[i:42]", StandardTermKind.PROTECT),
            StandardTerm(StandardTermScope.GLOBAL, "", 1, "Only mapped", "Mapped", StandardTermKind.EXACT),
        ), model)
        val result = engine.process(listOf("Only mapped", "A [i:42] sentence"), TranslationScope("overview")) {}
        assertEquals("Mapped", result[0])
        assertEquals("<::A> [i:42] <::sentence>", result[1])
        assertEquals(listOf(listOf("A", "sentence")), model.batches)
    }

    @Test fun overlappingLiteralRulesPreferScopeThenPriorityThenLongestMatch() = runBlocking {
        val model = RecordingModel()
        val engine = StandardTranslationEngine(listOf(
            StandardTerm(StandardTermScope.GLOBAL, "", 50, "red", "RED", StandardTermKind.REPLACE),
            StandardTerm(StandardTermScope.GLOBAL, "", 90, "red potion", "LOW", StandardTermKind.REPLACE),
            StandardTerm(StandardTermScope.WORKSHOP, "42", 1, "potion", "HIGH", StandardTermKind.REPLACE),
            StandardTerm(StandardTermScope.WORKSHOP, "42", 1, "pot", "SHORT", StandardTermKind.REPLACE),
        ), model)
        assertEquals(listOf("<:42:Drink a> RED HIGH <:42:safely>"), engine.process(
            listOf("Drink a red potion safely"), TranslationScope("overview", workshopId = "42"),
        ) {})
        assertEquals(listOf(listOf("Drink a", "safely")), model.batches)
    }

    @Test fun batchesUniqueUnresolvedTermsAndInterpolatesTemplate() = runBlocking {
        val model = RecordingModel()
        val engine = StandardTranslationEngine(listOf(
            StandardTerm(StandardTermScope.GLOBAL, "", 1, "Needs {0} now", "Requires {0} now", StandardTermKind.TEMPLATE),
        ), model)
        val result = engine.process(
            listOf("Needs wood now", "Needs stone now", "Needs wood now"), TranslationScope("overview", "M", ""),
        ) {}
        assertEquals(listOf("Requires <M::wood> now", "Requires <M::stone> now", "Requires <M::wood> now"), result)
        assertEquals(listOf(listOf("wood", "stone")), model.batches)
        val padded = engine.process(listOf("Needs   wood   now"), TranslationScope("overview")) {}
        assertEquals(listOf("Requires   <::wood>   now"), padded)
    }
}
