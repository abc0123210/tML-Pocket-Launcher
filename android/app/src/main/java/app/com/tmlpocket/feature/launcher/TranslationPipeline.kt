package app.com.tmlpocket.feature.launcher

import app.com.tmlpocket.feature.installation.domain.TranslationPack
import app.com.tmlpocket.feature.mods.LocalBatchEngine
import app.com.tmlpocket.feature.mods.ModTextTranslation
import app.com.tmlpocket.feature.mods.TranslationMemory
import app.com.tmlpocket.feature.mods.TranslationScope

/** Keep immutable policy data for one worker generation, never a request's memory or callbacks. */
internal class TranslationPipeline(pack: TranslationPack, worker: LocalBatchEngine) {
    private val language = pack.language
    private val scripted = pack.policy == "pinned-js"
    private val adapter = when (pack.policy) {
        "standard" -> if (pack.standardTerms.isEmpty()) worker else StandardTranslationEngine(pack.standardTerms, worker)
        "pinned-js" -> worker
        else -> throw TranslationFailure("Unsupported translation policy")
    }

    fun request(memory: TranslationMemory? = null) = ModTextTranslation(memory, adapter, language)

    fun titleScope(scope: TranslationScope): TranslationScope = when {
        scripted -> scope
        adapter is StandardTranslationEngine -> adapter.ruleScope(scope)
        else -> scope.copy(modId = "", workshopId = "")
    }

    suspend fun probe(infer: suspend (String, TranslationScope) -> String) {
        val scope = TranslationScope("overview", topic = "crafting:prose")
        val translated = request().translate(listOf("Crafting station"), scope).single()
        check(translated.isNotBlank())
        // Dictionary hits and approved scripts may legitimately skip inference.
        val sample = "This mod adds new tools for building houses."
        val result = infer(sample, scope)
        check(result != sample && ModTextTranslation.safe(sample, result))
    }
}
