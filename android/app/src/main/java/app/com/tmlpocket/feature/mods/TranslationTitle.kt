package app.com.tmlpocket.feature.mods

/** The source is part of display identity, but never part of a manual title correction key. */
internal data class TranslationTitle(val source: String, val workshopId: String = "", val modId: String = "") {
    val scope get() = TranslationScope("title", modId, workshopId.takeIf(::isTranslationWorkshopId).orEmpty())
}
