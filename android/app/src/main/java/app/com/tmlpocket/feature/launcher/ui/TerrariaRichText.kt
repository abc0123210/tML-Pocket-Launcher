package app.com.tmlpocket.feature.launcher.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.em

private val terrariaItemOrGlyphTag = Regex("""\[(?:i|g)(?:/[^\]]+)?:[^\]]+\]""", RegexOption.IGNORE_CASE)
private val terrariaUnwrapTag = Regex("""\[(?:n|a):([^\]]*)\]""", RegexOption.IGNORE_CASE)
private val bbImgBlock = Regex("""\[img\][\s\S]*?\[/img\]""", RegexOption.IGNORE_CASE)
private val githubVersionSummary = Regex(
    """\[quote=GithubActions\(Don't Modify\)\]Version Summary:[\s\S]*?\[/quote\]""",
    RegexOption.IGNORE_CASE,
)
private val terrariaColorOpen = Regex("""\[c/([0-9a-fA-F]{6}|[0-9a-fA-F]{8}):""", RegexOption.IGNORE_CASE)
private val bbTagRegex = Regex("""\[(/?)(b|i|u|strike|h1|h2|h3|url|list|olist|\*|quote|code|spoiler|noparse|table|tr|th|td|hr)(?:=([^\]]*))?\]""", RegexOption.IGNORE_CASE)

internal fun Color.isDarkSurface(): Boolean =
    (0.299f * red + 0.587f * green + 0.114f * blue) < 0.5f

private fun parseTerrariaHexColor(hex: String, darkSurface: Boolean): Color {
    val rgbHex = if (hex.length == 8) hex.substring(2) else hex
    val rgb = rgbHex.toIntOrNull(16) ?: return if (darkSurface) Color(0xFFE2E8F0) else Color(0xFF1E293B)
    var r = ((rgb shr 16) and 0xFF) / 255f
    var g = ((rgb shr 8) and 0xFF) / 255f
    var b = (rgb and 0xFF) / 255f
    val lum = 0.299f * r + 0.587f * g + 0.114f * b
    if (darkSurface && lum < 0.34f) {
        val lift = ((0.38f - lum) / (1f - lum).coerceAtLeast(0.1f)).coerceIn(0f, 0.7f)
        r += (1f - r) * lift
        g += (1f - g) * lift
        b += (1f - b) * lift
    } else if (!darkSurface && lum > 0.68f) {
        val factor = (0.58f / lum).coerceIn(0.45f, 1f)
        r *= factor
        g *= factor
        b *= factor
    }
    return Color(r.coerceIn(0f, 1f), g.coerceIn(0f, 1f), b.coerceIn(0f, 1f), 1f)
}

/**
 * Parses Terraria chat formatting tags (`[c/RRGGBB:text]`, `[i:123]`, `[n:...]`, `[a:...]`)
 * and Steam Workshop BBCode (`[b]`, `[i]`, `[u]`, `[strike]`, `[h1]`–`[h3]`, `[url=...]`,
 * `[*]`, `[hr]`, `[code]`, `[img]`, etc.) into a clean Compose [AnnotatedString].
 */
internal fun formatTerrariaRichText(
    raw: String,
    darkSurface: Boolean = true,
    accentColor: Color = Color(0xFF60A5FA),
): AnnotatedString {
    if (raw.isEmpty()) return AnnotatedString("")
    val normalized = raw
        .replace("\r\n", "\n")
        .replace('\r', '\n')
        .let { githubVersionSummary.replace(it, "") }
        .let { bbImgBlock.replace(it, "") }
        .let { terrariaItemOrGlyphTag.replace(it, "") }
        .let { terrariaUnwrapTag.replace(it, "$1") }

    val builder = AnnotatedString.Builder()
    // Unified stack for both Terraria [c/...] ("#c") and Steam BBCode tags so interleaved tags never desync.
    val styleStack = ArrayDeque<Triple<String, Int, SpanStyle>>()
    var i = 0
    val len = normalized.length
    var consecutiveNewlines = 0

    fun popMatching(tagName: String) {
        val matchIdx = styleStack.indexOfLast { it.first == tagName }
        if (matchIdx < 0) return
        val reopen = mutableListOf<Pair<String, SpanStyle>>()
        while (styleStack.size > matchIdx + 1) {
            val (innerTag, innerIdx, innerStyle) = styleStack.removeLast()
            builder.pop(innerIdx)
            reopen.add(innerTag to innerStyle)
        }
        val (_, targetIdx, _) = styleStack.removeLast()
        builder.pop(targetIdx)
        for ((innerTag, innerStyle) in reopen.asReversed()) {
            val newIdx = builder.pushStyle(innerStyle)
            styleStack.addLast(Triple(innerTag, newIdx, innerStyle))
        }
    }

    fun appendChar(ch: Char) {
        if (ch == '\n') {
            if (builder.length == 0) return
            if (consecutiveNewlines >= 2) return
            consecutiveNewlines++
            builder.append('\n')
        } else {
            consecutiveNewlines = 0
            builder.append(ch)
        }
    }

    fun appendText(text: String) {
        for (c in text) appendChar(c)
    }

    while (i < len) {
        val ch = normalized[i]
        if (ch == '\\' && i + 1 < len && (normalized[i + 1] == ']' || normalized[i + 1] == '[')) {
            appendChar(normalized[i + 1])
            i += 2
            continue
        }
        if (ch == '[') {
            val colorMatch = terrariaColorOpen.matchAt(normalized, i)
            if (colorMatch != null) {
                val color = parseTerrariaHexColor(colorMatch.groupValues[1], darkSurface)
                val style = SpanStyle(color = color)
                val idx = builder.pushStyle(style)
                styleStack.addLast(Triple("#c", idx, style))
                i += colorMatch.value.length
                continue
            }
            val bbMatch = bbTagRegex.matchAt(normalized, i)
            if (bbMatch != null) {
                val closing = bbMatch.groupValues[1] == "/"
                val tag = bbMatch.groupValues[2].lowercase()
                i += bbMatch.value.length
                when (tag) {
                    "*" -> {
                        if (builder.length > 0 && consecutiveNewlines == 0) appendChar('\n')
                        appendText("• ")
                    }
                    "hr" -> {
                        if (!closing) {
                            if (builder.length > 0 && consecutiveNewlines == 0) appendChar('\n')
                            appendText("────────")
                            appendChar('\n')
                        }
                    }
                    "b", "i", "u", "strike", "h1", "h2", "h3", "url", "code" -> {
                        if (!closing) {
                            if (tag.startsWith("h") && builder.length > 0 && consecutiveNewlines == 0) appendChar('\n')
                            val style = when (tag) {
                                "b" -> SpanStyle(fontWeight = FontWeight.Bold)
                                "i" -> SpanStyle(fontStyle = FontStyle.Italic)
                                "u" -> SpanStyle(textDecoration = TextDecoration.Underline)
                                "strike" -> SpanStyle(textDecoration = TextDecoration.LineThrough)
                                "h1" -> SpanStyle(fontWeight = FontWeight.Bold, fontSize = 1.16.em)
                                "h2" -> SpanStyle(fontWeight = FontWeight.Bold, fontSize = 1.10.em)
                                "h3" -> SpanStyle(fontWeight = FontWeight.SemiBold, fontSize = 1.04.em)
                                "url" -> SpanStyle(color = accentColor, textDecoration = TextDecoration.Underline)
                                "code" -> SpanStyle(fontFamily = FontFamily.Monospace)
                                else -> SpanStyle()
                            }
                            val idx = builder.pushStyle(style)
                            styleStack.addLast(Triple(tag, idx, style))
                        } else {
                            popMatching(tag)
                            if (tag.startsWith("h") && builder.length > 0 && consecutiveNewlines == 0) appendChar('\n')
                        }
                    }
                    "tr" -> if (closing && builder.length > 0 && consecutiveNewlines == 0) appendChar('\n')
                    "td", "th" -> if (closing) appendText("  ")
                    // Structural wrappers ([list], [olist], [quote], [spoiler], [noparse], [table]): unwrap cleanly.
                    else -> Unit
                }
                continue
            }
        }
        if (ch == ']' && styleStack.any { it.first == "#c" }) {
            popMatching("#c")
            i++
            continue
        }
        appendChar(ch)
        i++
    }

    while (styleStack.isNotEmpty()) {
        val (_, spanIdx, _) = styleStack.removeLast()
        builder.pop(spanIdx)
    }

    val built = builder.toAnnotatedString()
    val trimmed = built.text.trimEnd()
    return if (trimmed.length == built.length) built else built.subSequence(0, trimmed.length)
}

internal fun stripTerrariaAndBbCode(raw: String): String =
    formatTerrariaRichText(raw).text
