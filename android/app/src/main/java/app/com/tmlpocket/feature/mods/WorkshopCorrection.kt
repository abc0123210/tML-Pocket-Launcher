package app.com.tmlpocket.feature.mods

internal enum class CorrectionKind {
    TITLE,
    OVERVIEW_FULL,
    OVERVIEW_SEGMENT,
    GLOBAL_SEGMENT,
}

internal data class CorrectionKey(
    val language: String,
    val kind: CorrectionKind,
    val owner: String,
    val matchSource: String,
)

internal data class WorkshopCorrection(
    val key: CorrectionKey,
    val source: String,
    val target: String,
    val rowRevision: Long = 0,
) {
    init {
        require(isLanguage(key.language)) { "Invalid correction language" }
        require(source == normalizeNewlines(source)) { "Correction source must use LF newlines" }
        require(target == normalizeNewlines(target)) { "Correction target must use LF newlines" }
        require(target.isNotBlank()) { "Empty translations are not deletions" }
        when (key.kind) {
            CorrectionKind.TITLE -> {
                requireWorkshopOwner(key.owner)
                require(key.matchSource.isEmpty()) { "Title matchSource must be empty" }
                require(source.isNotBlank()) { "Title source must not be blank" }
                require(utf8Size(source) <= SHORT_SOURCE_BYTES) { "Title source is too large" }
                require(ModTextTranslation.safeTitle(source, target)) { "Unsafe title correction" }
            }
            CorrectionKind.OVERVIEW_FULL -> {
                requireWorkshopOwner(key.owner)
                require(key.matchSource.isEmpty()) { "Full overview matchSource must be empty" }
                require(source.isNotBlank()) { "Overview source must not be blank" }
                require((utf8Size(source) <= FULL_TEXT_BYTES && utf8Size(target) <= FULL_TEXT_BYTES)) {
                    "Full overview exceeds 256 KiB"
                }
                require(safeLongText(source, target)) { "Unsafe full overview correction" }
            }
            CorrectionKind.OVERVIEW_SEGMENT -> {
                requireWorkshopOwner(key.owner)
                require(key.matchSource == source && source.isNotBlank()) { "Segment matchSource must equal source" }
                require((utf8Size(source) <= SHORT_SOURCE_BYTES && utf8Size(target) <= SHORT_TARGET_BYTES)) {
                    "Segment correction is too large"
                }
                require(ModTextTranslation.safe(source, target)) { "Unsafe overview segment correction" }
            }
            CorrectionKind.GLOBAL_SEGMENT -> {
                require(key.owner.isEmpty()) { "Global correction owner must be empty" }
                require(key.matchSource == source && source.isNotBlank()) { "Global matchSource must equal source" }
                require((utf8Size(source) <= SHORT_SOURCE_BYTES && utf8Size(target) <= SHORT_TARGET_BYTES)) {
                    "Global correction is too large"
                }
                require(ModTextTranslation.safe(source, target)) { "Unsafe global correction" }
            }
        }
    }

    val language get() = key.language
    val workshopId: String?
        get() = key.owner.removePrefix("workshop:").takeIf { key.owner.startsWith("workshop:") }

    companion object {
        const val FULL_TEXT_BYTES = 256 * 1024
        const val SHORT_SOURCE_BYTES = 4 * 1024
        const val SHORT_TARGET_BYTES = 16 * 1024

        private val language = Regex("""[A-Za-z]{2,8}(?:-[A-Za-z0-9]{1,8})*""")
        private val angleMarkup = Regex("""(?s)<[^<>\n]*>""")
        private val url = Regex("""(?i)https?://[^\s\[\]<>]+""")
        private val bbCodeTag = Regex(
            """(?i)\[(/?)(b|i|u|strike|h[1-3]|url|img|list|olist|\*|quote|code|spoiler|noparse|table|tr|th|td|hr)(?:=([^\]\n]*))?\]"""
        )
        private val placeholder = Regex(
            """(?i)\$?\{[^{}\n]+\}|(?<!\d)%(?:\d+\$)?[-#+ 0,(]*\d*(?:\.\d+)?[a-z%]|\\[nrt]|\[[a-z]+(?::[^\]]*)?\]"""
        )
        private val numbers = ModTextTranslation.numbers

        fun normalizeNewlines(value: String): String = value.replace("\r\n", "\n").replace('\r', '\n')

        fun title(language: String, workshopId: String, source: String, target: String) =
            WorkshopCorrection(
                CorrectionKey(language, CorrectionKind.TITLE, owner(workshopId), ""),
                normalizeNewlines(source),
                normalizeNewlines(target),
            )

        fun overviewFull(language: String, workshopId: String, source: String, target: String) =
            WorkshopCorrection(
                CorrectionKey(language, CorrectionKind.OVERVIEW_FULL, owner(workshopId), ""),
                normalizeNewlines(source),
                normalizeNewlines(target),
            )

        fun overviewSegment(language: String, workshopId: String, source: String, target: String) =
            normalizedSegment(language, CorrectionKind.OVERVIEW_SEGMENT, owner(workshopId), source, target)

        fun globalSegment(language: String, source: String, target: String) =
            normalizedSegment(language, CorrectionKind.GLOBAL_SEGMENT, "", source, target)

        fun key(language: String, kind: CorrectionKind, owner: String, source: String): CorrectionKey {
            if (kind == CorrectionKind.GLOBAL_SEGMENT) require(owner.isEmpty()) else requireWorkshopOwner(owner)
            return CorrectionKey(
                language = language,
                kind = kind,
                owner = owner,
                matchSource = if (kind == CorrectionKind.TITLE || kind == CorrectionKind.OVERVIEW_FULL) "" else normalizeNewlines(source),
            )
        }

        fun isLanguage(value: String) = language.matches(value)

        private fun normalizedSegment(
            language: String,
            kind: CorrectionKind,
            owner: String,
            source: String,
            target: String,
        ): WorkshopCorrection {
            val normalizedSource = normalizeNewlines(source)
            return WorkshopCorrection(
                CorrectionKey(language, kind, owner, normalizedSource),
                normalizedSource,
                normalizeNewlines(target),
            )
        }

        private fun owner(workshopId: String) = "workshop:$workshopId"

        private fun requireWorkshopOwner(value: String) {
            require(value.startsWith("workshop:") && isTranslationWorkshopId(value.removePrefix("workshop:"))) {
                "Invalid workshop owner"
            }
        }

        fun exceedsLimit(value: String) = utf8Size(normalizeNewlines(value)) > FULL_TEXT_BYTES

        private fun utf8Size(value: String) = value.toByteArray(Charsets.UTF_8).size

        private fun sameTokens(pattern: Regex, source: String, target: String): Boolean =
            pattern.findAll(source).map { it.value }.groupingBy { it }.eachCount() ==
                pattern.findAll(target).map { it.value }.groupingBy { it }.eachCount()

        private fun balancedBbCode(source: String, target: String): Boolean {
            // Preserve the exact attributes (including link destinations), but pair by tag name.
            if (!sameTokens(bbCodeTag, source, target)) return false
            val stack = ArrayDeque<String>()
            for (match in bbCodeTag.findAll(target)) {
                val tag = match.groupValues[2].lowercase()
                if (tag == "hr" || tag == "*") continue
                if (match.groupValues[1].isEmpty()) stack.addLast(tag)
                else if (stack.removeLastOrNull() != tag) return false
            }
            return stack.isEmpty()
        }

        private fun safeLongText(source: String, target: String): Boolean {
            if (target.isBlank()) return false
            if (target.any { it == '\u0000' || (it.isISOControl() && it !in "\n\t") }) return false
            if (angleMarkup.containsMatchIn(target)) return false
            if (!sameTokens(url, source, target)) return false
            if (!sameTokens(placeholder, source, target)) return false
            if (!sameTokens(numbers, source, target)) return false
            if (!balancedBbCode(source, target)) return false
            return true
        }
    }
}
