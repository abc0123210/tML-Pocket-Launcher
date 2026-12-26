package app.com.tmlpocket.feature.mods

import app.com.tmlpocket.feature.mods.ModTextTranslation.Part

/** Keep list markers outside inference; paragraphs share a bounded vocabulary profile, never an instruction. */
internal object WorkshopReview {
    private val bullet = Regex("""^(?:[-*•–—]|\d+[.)])\s+""")
    private val boundary = Regex("""(?<=[.!?])\s+(?=[A-Z])""")
    private val bars = Regex("""(?i)\b(?:health ?bars?|boss ?bars?|damage trail|hp bars?|healthbar)\b""")
    private val crafting = Regex("""(?i)\b(?:ores?|smelt|furnace|anvil|ingots?|crafting station)\b""")
    private val skills = Regex("""(?i)\b(?:playable class|skill tree|leveling|classes|talents|rpg)\b""")
    private val heading = Regex("""(?i)^\[h[1-6]]|^[^.!?\n]{1,60}:$""")
    private val listItem = Regex("""(?i)^(?:\[\*]|[-*•–—]\s|\d+[.)]\s)""")
    private val markup = Regex("""(?is)\[code\].*?\[/code\]|\[[^\]\n]*\]|https?://\S+|`[^`\n]*`|\{[^{}\n]*\}""")
    private val listTokens = Regex("""(?im)\[/?(?:\*|list|olist|h[1-6])]|^[ \t]*(?:[-*•–—]|\d+[.)])(?=[ \t])""")
    private val repeated = Regex("""([\p{IsHan}]{2,10}|[Bb]oss\s*[\p{IsHan}]{1,6})\s*\1""")
    private val latin = Regex("""\b[A-Za-z]{3,}\b""")
    private val names = Regex("""(?i)\b(?:tmodloader|terraria|steam|discord|github|boss|npc[s]?|hud|rpg|fps|pvp|dps|api|wiki|mod|multiplayer\.net)\b""")
    private val han = Regex("""\p{IsHan}""")

    fun topic(source: String): String {
        val sample = source.take(16384)
        return when {
            bars.containsMatchIn(sample) && !crafting.containsMatchIn(sample) -> "bars"
            crafting.containsMatchIn(sample) && !bars.containsMatchIn(sample) -> "crafting"
            skills.containsMatchIn(sample) -> "skills"
            else -> ""
        }
    }

    fun segments(source: String): List<String> = ModTextTranslation.split(source, true).filter { it.translate }.map { it.text }

    /** Group adjacent prose, never headings, bullets or markup. A new heading establishes the section topic. */
    fun blocks(source: String): List<Pair<String, String>> {
        if (!source.contains('\n') || source.contains("[code]", true)) {
            return listOf(source to topic(source))
        }
        val document = topic(source)
        var section = document
        val blocks = mutableListOf<Pair<String, String>>()
        for (line in source.splitToSequence('\n')) {
            val plain = line.trim()
            val title = heading.containsMatchIn(plain)
            if (title) section = topic(plain).ifEmpty { document }
            val hint = topic(plain).ifEmpty { section }
            val kind = when {
                title -> "heading"
                listItem.containsMatchIn(plain) -> "list"
                else -> "prose"
            }
            blocks.add(line to "$hint:$kind")
        }
        return blocks
    }

    internal fun paragraphs(parts: List<Part>): List<Part> {
        val out = mutableListOf<Part>()
        var index = 0
        while (index < parts.size) {
            val first = parts[index++]
            if (!first.translate) {
                out.add(first)
                continue
            }
            var text = first.text
            while (index + 1 < parts.size && !parts[index].translate && parts[index].text.all { it == ' ' } &&
                parts[index + 1].translate && text.length + parts[index].text.length + parts[index + 1].text.length <= 768) {
                text += parts[index].text + parts[index + 1].text
                index += 2
            }
            out.add(Part(text, true))
        }
        return out
    }

    internal fun divide(value: String, parts: MutableList<Part>) {
        var start = 0
        bullet.find(value)?.let { parts.add(Part(it.value)); start = it.range.last + 1 }
        fun add(end: Int) {
            if (end > start) {
                val text = value.substring(start, end)
                parts.add(Part(text, text.any { it in 'A'..'Z' || it in 'a'..'z' }))
            }
        }
        for (match in boundary.findAll(value)) {
            if (match.range.first <= start || value.substring(start, match.range.first).endsWith("e.g.")) continue
            add(match.range.first)
            parts.add(Part(match.value))
            start = match.range.last + 1
        }
        add(value.length)
    }

    /** Only automatic prose is subject to this filter. Never discard a reviewed correction. */
    fun cacheable(scene: String, language: String, source: String, target: String): Boolean =
        when (scene) {
            "overview", "textures", "changes" -> !needsReview(source, target, language)
            else -> true
        }

    fun needsReview(source: String, target: String, language: String = "zh-Hans"): Boolean {
        if (language != "zh-Hans") return false
        if (source.length > 65536 || target.length > 131072 || target.isBlank()) return true
        fun tokens(text: String, pattern: Regex) = pattern.findAll(text).map { it.value.trim() }.toList()
        if (tokens(source, listTokens) != tokens(target, listTokens) ||
            tokens(source, markup) != tokens(target, markup) || source.count { it == '\n' } != target.count { it == '\n' }) return true
        val left = markup.replace(source, " ").lines()
        val right = markup.replace(target, " ").lines()
        if (left.size != right.size) return true
        for (i in left.indices) {
            if (tokens(left[i], ModTextTranslation.numbers) != tokens(right[i], ModTextTranslation.numbers)) return true
            val text = right[i]
            if (repeated.containsMatchIn(text)) return true
            val words = latin.findAll(names.replace(left[i], " ")).count()
            val remaining = latin.findAll(names.replace(text, " ")).count()
            if ((words >= 3 && !han.containsMatchIn(text) && remaining >= 3) ||
                (remaining >= 5 && remaining * 2 >= words)) return true
        }
        return false
    }
}
