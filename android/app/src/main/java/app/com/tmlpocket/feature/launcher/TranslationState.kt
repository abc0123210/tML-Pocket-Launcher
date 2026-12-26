package app.com.tmlpocket.feature.launcher

import app.com.tmlpocket.feature.mods.CorrectionExchange
import app.com.tmlpocket.feature.mods.CorrectionKind
import app.com.tmlpocket.feature.mods.TranslationTarget
import app.com.tmlpocket.feature.mods.WorkshopCorrection

internal data class TranslationState(
    val enabled: Boolean = false,
    val revision: Long = 0,
    val managedLanguage: String = "zh-Hans",
    val effectiveTargetLanguage: String = "en",
    val targetChoice: String = "",
    val installedLanguages: Set<String> = emptySet(),
    val managedLanguages: Set<String> = emptySet(),
    val counts: Map<String, Int> = emptyMap(),
    val error: String = "",
    val generation: String? = null,
    val contentRevision: Long = 0,
) {
    val installed get() = managedLanguage in installedLanguages
    fun activeFor(language: String) = enabled && effectiveTargetLanguage in installedLanguages &&
        effectiveTargetLanguage == TranslationTarget.effective(targetChoice, language)
}

internal class TranslationFailure(val key: String, cause: Throwable? = null) : IllegalStateException(key, cause)

internal data class CorrectionRow(
    val language: String, val kind: String, val workshopId: String, val source: String, val target: String,
) {
    fun validated() = when (kind) {
        "title" -> WorkshopCorrection.title(language, workshopId, source, target)
        "full" -> {
            if (WorkshopCorrection.exceedsLimit(source) || WorkshopCorrection.exceedsLimit(target)) {
                throw TranslationFailure("Correction text exceeds the 256 KiB limit.")
            }
            WorkshopCorrection.overviewFull(language, workshopId, source, target)
        }
        "segment" -> WorkshopCorrection.overviewSegment(language, workshopId, source, target)
        "global" -> {
            require(workshopId.isEmpty())
            WorkshopCorrection.globalSegment(language, source, target)
        }
        else -> error("Invalid correction type")
    }
}

internal fun WorkshopCorrection.row() = CorrectionRow(language, when (key.kind) {
    CorrectionKind.TITLE -> "title"
    CorrectionKind.OVERVIEW_FULL -> "full"
    CorrectionKind.OVERVIEW_SEGMENT -> "segment"
    CorrectionKind.GLOBAL_SEGMENT -> "global"
}, workshopId.orEmpty(), source, target)

internal data class ImportPreview(
    val operationId: String, val language: String, val replacing: Boolean, val fullPack: Boolean,
    val added: Int, val overwritten: Int, val identical: Int, val invalid: Int, val duplicates: Int,
    val legacyLanguage: Boolean, val differences: List<Pair<CorrectionRow?, CorrectionRow>>,
)

internal fun importPreview(
    token: String, generation: String?, fullPack: Boolean,
    current: List<WorkshopCorrection>, input: CorrectionExchange.DecodeResult,
    currentSize: CorrectionSize = current.fold(CorrectionSize()) { size, row -> size.adding(CorrectionExchange.encodedBytes(row)) },
): ImportPreview {
    require(current.all { it.language == input.language } && input.records.all { it.language == input.language }) {
        "Preview contains another language"
    }
    // Also applies to a pending review restored after a process restart.
    if (!fullPack && input.records.isEmpty()) throw TranslationFailure("No valid corrections to import.")
    val plan = CorrectionExchange.mergePlan(current, input.records, input.invalid.size)
    currentSize.afterMerge(plan.changes).requireWritable()
    val changes = plan.changes.map { it.before?.row() to it.after.row() }
    return with(plan.counts) {
        ImportPreview(token, input.language, fullPack && generation != null, fullPack, added, overwritten, identical,
            invalid, input.duplicates, input.legacyLanguage, changes)
    }
}
