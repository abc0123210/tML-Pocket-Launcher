package app.com.tmlpocket.feature.launcher

import app.com.tmlpocket.feature.installation.domain.StandardTerm
import app.com.tmlpocket.feature.installation.domain.StandardTermKind
import app.com.tmlpocket.feature.installation.domain.StandardTermScope
import app.com.tmlpocket.feature.mods.LocalBatchEngine
import app.com.tmlpocket.feature.mods.ModTextTranslation
import app.com.tmlpocket.feature.mods.TranslationScope

/** Only standard packs reach this adapter. Translated literals never become input to another rule. */
internal class StandardTranslationEngine(
    terms: List<StandardTerm>, private val model: LocalBatchEngine,
) : LocalBatchEngine {
    private val rules = terms.sortedWith(rulePrecedence)

    private val workshopOwners = terms.filter { it.scope == StandardTermScope.WORKSHOP }.mapTo(hashSetOf()) { it.owner }
    private val modOwners = terms.filter { it.scope == StandardTermScope.MOD }.mapTo(hashSetOf()) { it.owner.lowercase() }

    // A standard rule can inspect only its declared owner. Never generalize an approved script this way.
    fun ruleScope(scope: TranslationScope) = scope.copy(
        workshopId = scope.workshopId.takeIf(workshopOwners::contains).orEmpty(),
        modId = scope.modId.lowercase().takeIf(modOwners::contains).orEmpty(),
    )

    // Reserve spans in precedence order, then render in source order. A losing match never
    // suppresses a non-overlapping part of a third rule, even for chained overlaps.
    private fun literalMatches(text: String, applicable: List<StandardTerm>): Map<Int, StandardTerm> {
        val selected = sortedMapOf<Int, StandardTerm>()
        val occupied = java.util.BitSet(text.length)
        for (term in applicable) {
            if (term.kind != StandardTermKind.PROTECT && term.kind != StandardTermKind.REPLACE) continue
            var start = text.indexOf(term.source)
            while (start >= 0) {
                val end = start + term.source.length
                val busy = occupied.nextSetBit(start)
                if (busy < 0 || busy >= end) {
                    selected[start] = term
                    occupied.set(start, end)
                    start = text.indexOf(term.source, end)
                } else {
                    start = text.indexOf(term.source, occupied.nextClearBit(busy))
                }
            }
        }
        return selected
    }

    override suspend fun process(texts: List<String>, scope: TranslationScope, preview: suspend (List<String>) -> Unit): List<String> {
        val applicable = rules.filter {
            when (it.scope) {
                StandardTermScope.GLOBAL -> true
                StandardTermScope.MOD -> it.owner.equals(scope.modId, true)
                StandardTermScope.WORKSHOP -> it.owner == scope.workshopId
            }
        }
        val pending = linkedMapOf<String, Int>()
        fun infer(text: String): (List<String>) -> String {
            if (text.none { it.isLetter() }) return { text }
            val core = text.trim()
            if (core.isEmpty()) return { text }
            val index = pending.getOrPut(core) { pending.size }
            return { values -> text.replaceFirst(core, values[index]) }
        }
        val render = texts.map { text ->
            val rule = applicable.firstOrNull { rule ->
                when (rule.kind) {
                    StandardTermKind.EXACT -> text == rule.source
                    StandardTermKind.TEMPLATE -> text.startsWith(rule.source.substringBefore("{0}")) &&
                        text.endsWith(rule.source.substringAfter("{0}")) && text.length > rule.source.length - 3
                    else -> rule.source in text
                }
            }
            when (rule?.kind) {
                null -> infer(text)
                StandardTermKind.EXACT -> { _: List<String> -> rule.target }
                StandardTermKind.TEMPLATE -> {
                    val slot = text.removePrefix(rule.source.substringBefore("{0}")).removeSuffix(rule.source.substringAfter("{0}"))
                    val value = infer(slot)
                    val renderSlot: (List<String>) -> String = { rule.target.replace("{0}", value(it)) }
                    renderSlot
                }
                else -> {
                    val chunks = mutableListOf<(List<String>) -> String>()
                    var offset = 0
                    for ((start, term) in literalMatches(text, applicable)) {
                        chunks += infer(text.substring(offset, start))
                        chunks.add { term.target }
                        offset = start + term.source.length
                    }
                    chunks += infer(text.substring(offset))
                    val renderLiterals: (List<String>) -> String = { values -> chunks.joinToString("") { it(values) } }
                    renderLiterals
                }
            }
        }
        val values = mutableListOf<String>()
        for (batch in ModTextTranslation.translationBatches(pending.keys)) {
            val translated = model.process(batch, scope) {}
            check(translated.size == batch.size)
            values.addAll(translated)
        }
        return render.map { it(values) }
    }

    private companion object {
        val rulePrecedence = compareByDescending<StandardTerm> { it.scope.ordinal }
            .thenByDescending { it.priority }.thenByDescending { it.source.length }
            .thenBy { it.source.lowercase() }.thenBy { it.source }.thenBy { it.kind.ordinal }
    }
}
