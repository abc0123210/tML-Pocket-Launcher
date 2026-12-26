package app.com.tmlpocket.feature.mods

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal fun isTranslationWorkshopId(value: String): Boolean =
    value.length in 1..20 && value.first() != '0' && value.all { it in '0'..'9' } && value.toULongOrNull() != null

internal data class TranslationScope(
    val scene: String = "catalog", val modId: String = "", val workshopId: String = "",
    val topic: String = "", val complete: Boolean = true,
) {
    val owner get() = if (isTranslationWorkshopId(workshopId)) "workshop:$workshopId" else modId.lowercase()
    val namespace get() = listOf(owner, modId.lowercase(), topic).joinToString("|")
}

internal interface LocalBatchEngine {
    suspend fun process(texts: List<String>, scope: TranslationScope, preview: suspend (List<String>) -> Unit): List<String>
}

internal typealias ScopedTranslations = Map<TranslationScope, Map<String, String>>

internal interface TranslationMemory {
    fun full(scope: TranslationScope): String? = null
    fun read(scope: TranslationScope, keys: List<String>): Map<String, String>
    fun reviewed(scope: TranslationScope, keys: List<String>): Map<String, String> = emptyMap()
    fun save(scope: TranslationScope, values: Map<String, String>)
    fun readTitles(keys: Map<TranslationScope, List<String>>): ScopedTranslations =
        keys.mapValues { (scope, texts) -> read(scope, texts) }
    fun saveTitles(values: ScopedTranslations) = values.forEach { (scope, texts) -> save(scope, texts) }
}

/** Markup stays outside inference. Numbers stay in the sentence and are checked in order. */
internal class ModTextTranslation(
    private val memory: TranslationMemory? = null,
    private val engine: LocalBatchEngine? = null,
    private val targetLanguage: String = "zh-Hans",
    private val translateBatch: (suspend (List<String>) -> List<String>)? = null,
) {
    private val lock = Mutex()
    private val cache = LinkedHashMap<Pair<TranslationScope, String>, String>(128, 0.75f, true)
    private var cachedChars = 0

    suspend fun translate(
        source: List<String>, scope: TranslationScope = TranslationScope(),
        preview: (suspend (Map<String, String>) -> Unit)? = null,
    ): List<String> = lock.withLock {
        if (scope.complete && source.size == 1 && scope.scene in setOf("overview", "title")) {
            memory?.full(scope)?.let { return@withLock listOf(it) }
        }
        if (scope.scene != "overview") return@withLock process(source, scope, preview)
        val documents = source.map(WorkshopReview::blocks)
        val values = mutableMapOf<Pair<String, String>, String>()
        val groups = documents.flatten().distinct().groupBy { it.second }
        for ((topic, blocks) in groups) {
            val inputs = blocks.map { it.first }
            val output = process(inputs, scope.copy(topic = topic), null)
            blocks.forEachIndexed { i, block -> values[block] = output[i] }
            if (preview != null) {
                val complete = buildMap {
                    documents.forEachIndexed { i, lines ->
                        if (lines.all(values::containsKey)) {
                            val text = lines.joinToString("\n") { values.getValue(it) }
                            if (text != source[i]) put(source[i], text)
                        }
                    }
                }
                if (complete.isNotEmpty()) preview(complete)
            }
        }
        documents.map { lines -> lines.joinToString("\n") { values.getValue(it) } }
    }

    /** Manual names have already been resolved by ID. Keep cache ownership even when the
     * selected policy can process the remaining text in a shared batch. */
    suspend fun translateTitles(
        titles: Collection<TranslationTitle>,
        policyScope: (TranslationScope) -> TranslationScope,
    ): Map<TranslationTitle, String> = lock.withLock {
        val rows = titles.associateWith { split(it.source, false) }
        val requested = rows.keys.groupBy { it.scope }.mapValues { (_, items) ->
            items.flatMap { rows.getValue(it) }.filter { it.translate }.map { it.text }.distinct()
        }
        val hits = memory?.readTitles(requested).orEmpty()
        val resolved = mutableMapOf<TranslationScope, MutableMap<String, String>>()
        val batches = linkedMapOf<TranslationScope, MutableMap<String, MutableSet<TranslationScope>>>()
        for ((scope, keys) in requested) {
            val values = mutableMapOf<String, String>()
            resolved[scope] = values
            val policy = policyScope(scope)
            for (key in keys) {
                val hit = hits[scope]?.get(key)?.takeIf { safe(key, it) }
                if (hit != null) values[key] = hit
                else batches.getOrPut(policy) { linkedMapOf() }.getOrPut(key) { linkedSetOf() }.add(scope)
            }
        }
        val fresh = mutableMapOf<TranslationScope, MutableMap<String, String>>()
        for ((scope, owners) in batches) {
            for (batch in translationBatches(owners.keys)) {
                val output = requireNotNull(engine).process(batch, scope) {}
                require(output.size == batch.size) { "Invalid translation response" }
                batch.forEachIndexed { i, key ->
                    val value = output[i].takeIf { safe(key, it) } ?: key
                    for (owner in owners.getValue(key)) {
                        resolved.getValue(owner)[key] = value
                        if (value != key) fresh.getOrPut(owner) { mutableMapOf() }[key] = value
                    }
                }
            }
        }
        if (fresh.isNotEmpty()) memory?.saveTitles(fresh)
        buildMap {
            for ((title, parts) in rows) {
                val values = resolved.getValue(title.scope)
                val text = parts.joinToString("") { if (it.translate) values.getValue(it.text) else it.text }
                if (text != title.source) put(title, text)
            }
        }
    }

    private suspend fun process(
        source: List<String>, scope: TranslationScope, preview: (suspend (Map<String, String>) -> Unit)?,
    ): List<String> {
        val translated = mutableMapOf<String, String>()
        val exact = memory?.read(scope, source.distinct()).orEmpty()
        val rows = if (scope.scene == "overview") {
            val splitRows = source.map { split(it, true) }
            val passages = splitRows.flatten().filter { it.translate }.map { it.text }.distinct()
            val reviewed = memory?.reviewed(scope, passages).orEmpty()
            splitRows.mapIndexed { i, row ->
                if (row.any { it.translate && it.text in reviewed }) {
                    row.map { part ->
                        val replacement = reviewed[part.text]
                        if (part.translate && replacement != null && safe(part.text, replacement)) Part(replacement) else part
                    }
                } else {
                    val line = source[i]
                    val value = exact[line]
                    if (value != null && safe(line, value)) listOf(Part(value)) else WorkshopReview.paragraphs(row)
                }
            }
        } else source.map { line ->
            val value = exact[line]
            if (value != null && safe(line, value)) listOf(Part(value)) else split(line, false)
        }
        val keys = rows.flatten().filter { it.translate }.map { it.text }.distinct()
        val originals = source.toHashSet()
        val stored = memory?.read(scope, keys.filterNot(originals::contains)).orEmpty()
        fun render(row: List<Part>) = row.joinToString("") { if (it.translate) translated.getValue(it.text) else it.text }
        suspend fun publish() {
            if (preview == null) return
            val immediate = buildMap {
                rows.forEachIndexed { i, row ->
                    if (row.all { !it.translate || it.text in translated }) {
                        val value = render(row)
                        if (value != source[i]) put(source[i], value)
                    }
                }
            }
            if (immediate.isNotEmpty()) preview(immediate)
        }
        suspend fun flush(input: List<String>) {
            val result = engine?.process(input, scope) { early ->
                if (early.size == input.size) {
                    for ((i, text) in input.withIndex()) {
                        if (early[i] != text && safe(text, early[i])) translated[text] = early[i]
                    }
                    publish()
                }
            } ?: requireNotNull(translateBatch)(input)
            require(result.size == input.size) { "Invalid translation response" }
            val fresh = mutableMapOf<String, String>()
            for ((i, key) in input.withIndex()) {
                val candidate = result[i]
                if (!safe(key, candidate)) {
                    translated[key] = key
                    continue
                }
                translated[key] = candidate
                if (candidate != key && WorkshopReview.cacheable(scope.scene, targetLanguage, key, candidate)) {
                    fresh[key] = candidate
                    cache[scope to key] = candidate
                    cachedChars += key.length + candidate.length
                }
            }
            if (fresh.isNotEmpty()) memory?.save(scope, fresh)
            val iterator = cache.iterator()
            while (cachedChars > 512_000 && iterator.hasNext()) {
                val entry = iterator.next()
                cachedChars -= entry.key.second.length + entry.value.length
                iterator.remove()
            }
        }
        val misses = keys.filter { key ->
            val hit = (stored[key] ?: exact[key])?.takeIf { safe(key, it) }
                ?: cache[scope to key]
            if (hit != null) translated[key] = hit
            hit == null
        }
        if (misses.isNotEmpty()) publish()
        for (batch in translationBatches(misses)) flush(batch)
        return rows.map(::render)
    }

    internal data class Part(val text: String, val translate: Boolean = false)

    companion object {
        fun translationBatches(keys: Collection<String>): Sequence<List<String>> = sequence {
            var batch = mutableListOf<String>()
            var chars = 0
            for (key in keys) {
                if (batch.isNotEmpty() && (batch.size >= 24 || chars + key.length > 8192)) {
                    yield(batch)
                    batch = mutableListOf()
                    chars = 0
                }
                batch.add(key)
                chars += key.length
            }
            if (batch.isNotEmpty()) yield(batch)
        }

        internal fun split(text: String, overview: Boolean): List<Part> {
            if (text.length > WorkshopCorrection.FULL_TEXT_BYTES) return listOf(Part(text))
            val parts = mutableListOf<Part>()
            fun plain(raw: String) {
                val value = raw.trim()
                if (value.none { it in 'A'..'Z' || it in 'a'..'z' }) {
                    parts.add(Part(raw))
                    return
                }
                val start = raw.indexOf(value)
                if (start > 0) parts.add(Part(raw.take(start)))
                var offset = 0
                while (value.length - offset > 1024) {
                    val limit = offset + 1024
                    var end = value.lastIndexOfAny(charArrayOf('.', '!', '?', ' '), limit - 1)
                    end = if (end >= offset + 256) end + 1 else limit
                    if (value[end - 1].isHighSurrogate()) end--
                    plain(value.substring(offset, end))
                    offset = end
                }
                if (offset > 0) plain(value.substring(offset))
                else if (overview) WorkshopReview.divide(value, parts)
                else parts.add(Part(value, true))
                if (start + value.length < raw.length) parts.add(Part(raw.drop(start + value.length)))
            }
            var offset = 0
            for (match in protectedTokens.findAll(text)) {
                plain(text.substring(offset, match.range.first))
                parts.add(Part(match.value))
                offset = match.range.last + 1
            }
            plain(text.substring(offset))
            return parts
        }

        internal val numbers = Regex("""[vV]?[-+×]?\d+(?:[.,/]\d+)*(?:%|[xX×]|\+(?!\d))?|[%×]""")
        private val protectedTokens = Regex(
            """(?is)\[code\].*?\[/code\]|`[^`\n]*`|https?://[^\s\[\]<>]+|\[c/[0-9a-f]{6}:|\[[^\]\n]*\]|\]|<[^<>\n]*>|\$?\{[^{}\n]*\}|(?<!\d)%(?:\d+\$)?[-#+ 0,(]*\d*(?:\.\d+)?[a-z%]|\b(?:[a-z_][\w-]*\.)+[a-z_][\w-]*|\b[a-z]\w*_\w+|\bv?\d+(?:\.\d+){2,}\b|\\[nrt]|[\r\n\t]|[\p{IsHan}，。；！？：]+"""
        )
        private val control = Regex("""(?i)(?<!\d)%(?:\d+\$)?[-#+ 0,(]*\d*(?:\.\d+)?[a-z%]|\\[nrt]""")
        // A manually entered display name is plain text, not an inference input or a mod identifier.
        fun safeTitle(source: String, target: String): Boolean =
            target.length <= 1024 && safePlainText(source, target)

        fun safe(source: String, target: String): Boolean {
            if ('\n' in source || '\n' in target) {
                val lines = source.split('\n')
                val translated = target.split('\n')
                return lines.size == translated.size && lines.indices.all { i ->
                    lines[i] == translated[i] || safe(lines[i], translated[i])
                }
            }
            return safePlainText(source, target) && !protectedTokens.containsMatchIn(source)
        }

        private fun safePlainText(source: String, target: String): Boolean =
            target.isNotBlank() && target.length <= 16384 &&
                target.none { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() || it in "[]{}<>`" } &&
                !target.contains("https://", true) && !target.contains("http://", true) &&
                numbers.findAll(source).map { it.value }.toList() == numbers.findAll(target).map { it.value }.toList() &&
                !control.containsMatchIn(target)
    }
}
