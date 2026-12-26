package app.com.tmlpocket.feature.mods

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class WorkshopReviewTest {
    private val zh = requireNotNull(javaClass.getResourceAsStream("/i18n/workshop-review-zh.tsv"))
        .bufferedReader().useLines { lines -> lines.associate { it.substringBefore('\t') to it.substringAfter('\t') } }
    private val first = TranslationScope("overview", "shared", "3806357873")
    private val second = first.copy(workshopId = "3270649420")

    @Test fun onlyTheCompleteDocumentUsesTheFullCorrectionWithoutInference() = runBlocking {
        var calls = 0
        var full: String? = "Reviewed overview"
        val memory = object : TranslationMemory {
            override fun full(scope: TranslationScope) = full
            override fun read(scope: TranslationScope, keys: List<String>) = emptyMap<String, String>()
            override fun reviewed(scope: TranslationScope, keys: List<String>) = mapOf("Tools" to "Reviewed passage")
            override fun save(scope: TranslationScope, values: Map<String, String>) = Unit
        }
        val translator = ModTextTranslation(memory = memory) { batch -> calls++; batch }
        val document = listOf("Tools")
        assertEquals("Reviewed overview", translator.translate(document, first).single())
        assertEquals("Reviewed overview", translator.translate(listOf("A".repeat(70000)), first).single())
        assertEquals("Reviewed passage", translator.translate(document, first.copy(complete = false)).single())
        assertEquals(0, calls)
        full = null
        assertEquals("Reviewed passage", translator.translate(document, first).single())
        assertEquals(0, calls)
    }

    @Test fun longDescriptionsStillMatchPassagesAndKeepTheTailAndFormatting() = runBlocking {
        val source = "[b]Tools[/b]\n" + "Another line.\n".repeat(5500) + "Last line."
        val memory = object : TranslationMemory {
            override fun read(scope: TranslationScope, keys: List<String>) = emptyMap<String, String>()
            override fun reviewed(scope: TranslationScope, keys: List<String>) = mapOf("Tools" to "Manual")
            override fun save(scope: TranslationScope, values: Map<String, String>) = Unit
        }
        val translator = ModTextTranslation(memory = memory) { batch ->
            assertTrue(batch.size <= 24 && batch.sumOf { it.length } <= 8192)
            batch.map { it.replace("line", "entry") }
        }
        assertTrue(source.length > 65536)
        assertEquals("Last line.", WorkshopReview.segments(source).last())
        assertEquals(source.replace("Tools", "Manual").replace("line", "entry"), translator.translate(listOf(source), first).single())
        val unbroken = "A".repeat(70000)
        assertEquals(unbroken.lowercase(), ModTextTranslation { it.map(String::lowercase) }.translate(listOf(unbroken), first).single())
    }

    @Test fun disambiguatesSectionsAndPreservesLists() = runBlocking {
        val calls = mutableListOf<Pair<String, List<String>>>()
        val translator = ModTextTranslation(engine = object : LocalBatchEngine {
            override suspend fun process(texts: List<String>, scope: TranslationScope, preview: suspend (List<String>) -> Unit): List<String> {
                calls.add(scope.topic to texts)
                return texts.map { if (it != "Bar") it else zh.getValue(if (scope.topic.startsWith("crafting")) "ingot" else "bar") }
            }
        })
        val original = "[h2]Health bars[/h2]\r\n- Bar\r\n[h2]Furnace[/h2]\n[*]Bar\nThe light turns on. It glows at night.\n"
        val result = translator.translate(listOf(original), first).single()
        assertEquals(original.replace("- Bar", "- ${zh["bar"]}").replace("[*]Bar", "[*]${zh["ingot"]}"), result)
        assertTrue(calls.any { it.first == "bars:list" })
        assertTrue(calls.any { it.first == "crafting:heading" })
        assertTrue(calls.any { "The light turns on. It glows at night." in it.second })
    }

    @Test fun manualOverridesBeatCachedParagraphAndStayWithinWorkshop() = runBlocking {
        val key = "Health bars fade."
        val original = "$key Another sentence."
        val memory = object : TranslationMemory {
            override fun read(scope: TranslationScope, keys: List<String>) = mapOf(original to zh.getValue("global"))
            override fun reviewed(scope: TranslationScope, keys: List<String>) = if (scope.owner == first.owner && key in keys)
                mapOf(key to zh.getValue("scoped")) else emptyMap()
            override fun save(scope: TranslationScope, values: Map<String, String>) = Unit
        }
        val translator = ModTextTranslation(memory = memory) { texts -> assertFalse(key in texts); texts }
        assertNotEquals(first.owner, second.owner)
        assertEquals("${zh["scoped"]} Another sentence.", translator.translate(listOf(original), first).single())
        assertEquals(zh["global"], translator.translate(listOf(original), second).single())
        assertEquals(listOf(key,"Another sentence."), WorkshopReview.segments("[b]$key[/b] Another sentence."))
    }

    @Test fun manualTitlesAllowLiteralNamesButRejectMarkupAndChangedNumbers() {
        assertTrue(ModTextTranslation.safeTitle("Slimes+", zh.getValue("bar") + "+"))
        assertTrue(ModTextTranslation.safeTitle("Mod_Name 2", "Other 2"))
        assertFalse(ModTextTranslation.safeTitle("Mod 2", "Other 3"))
        assertFalse(ModTextTranslation.safeTitle("Mod", "[b]Other[/b]"))
        assertFalse(ModTextTranslation.safeTitle("Mod", "Other\nTitle"))
        assertFalse(ModTextTranslation.safeTitle("Mod", "https://example.org"))
    }

    @Test fun detectsStructuralChangesAndExcessEnglish() {
        val original = "[*]Reduces health by 15%.\n- Features"
        val translated = "[*]${zh["valid"]}\n- ${zh["heading"]}"
        assertFalse(WorkshopReview.needsReview(original, translated))
        assertTrue(WorkshopReview.needsReview(original, translated.replace("15%", "51%")))
        assertTrue(WorkshopReview.needsReview(original, translated.replace("- ", "")))
        assertTrue(WorkshopReview.needsReview(original, translated.replace("[*]", "")))
        assertTrue(WorkshopReview.needsReview(original, translated.replace("\n", " ")))
        assertTrue(WorkshopReview.needsReview("Boss health bar", zh.getValue("repeat")))
        assertTrue(WorkshopReview.needsReview("The red bird flies away", "The red bird flies away"))
        assertFalse(WorkshopReview.needsReview("Discord: https://example.org", "Discord: https://example.org"))
    }

    @Test fun unfinishedProseIsNotReusedAsAutomaticChineseTranslation() {
        val source = "New tools. Both ultimates can hit bosses even while they are invulnerable or untargetable."
        val partial = source.replace("New tools.", zh.getValue("heading"))
        for (scene in listOf("overview", "textures", "changes")) {
            assertFalse(WorkshopReview.cacheable(scene, "zh-Hans", source, partial))
            assertTrue(WorkshopReview.cacheable(scene, "es", source, partial))
            assertTrue(WorkshopReview.cacheable(scene, "zh-Hans", source, zh.getValue("global")))
        }
        assertTrue(WorkshopReview.cacheable("title", "zh-Hans", source, source))
    }

    @Test fun suspiciousResultsNeverBecomeReusableMemory() = runBlocking {
        val saved = mutableMapOf<String, String>()
        val memory = object : TranslationMemory {
            override fun read(scope: TranslationScope, keys: List<String>) = emptyMap<String, String>()
            override fun save(scope: TranslationScope, values: Map<String, String>) { saved.putAll(values) }
        }
        var calls = 0
        val translator = ModTextTranslation(memory = memory) { batch ->
            calls += batch.size
            batch.map { zh.getValue(if (it.startsWith("Boss")) "repeat" else "invalid") }
        }
        val inputs = listOf("Boss health bar", "Reduces health by 15%.")
        repeat(2) { assertEquals(inputs.last(), translator.translate(inputs, first).last()) }
        assertTrue(saved.isEmpty())
        assertEquals(4, calls)
    }

    @Test fun overviewMatchesPolicyInputsAndPreservesFormatting() = runBlocking {
        val fixtures = System.getenv("TML_OVERVIEW_FIXTURES")
        val pairs = if (fixtures.isNullOrBlank()) {
            listOf(Triple(first, "[h2]Features[/h2]\n[*]Bar", mapOf("Features" to zh.getValue("heading"), "Bar" to zh.getValue("bar"))))
        } else listOf(first, second).map { scope ->
            val raw = java.io.File(fixtures, "${scope.workshopId}-raw.txt").readText()
            val phrases = java.io.File(fixtures, "${scope.workshopId}-phrases.tsv").readLines()
                .associate { it.substringBefore('\t') to it.substringAfter('\t') }
            Triple(scope, raw, phrases)
        }
        for ((scope, raw, phrases) in pairs) {
            val seen = mutableSetOf<String>()
            val translator = ModTextTranslation { batch ->
                seen.addAll(batch)
                batch.map { phrases.getValue(it) }
            }
            val result = translator.translate(listOf(raw), scope).single()
            assertEquals(phrases.keys, seen)
            assertTrue(phrases.values.all { result.contains(it) })
            assertFalse(WorkshopReview.needsReview(raw, result))
            assertEquals(raw.count { it == '\r' }, result.count { it == '\r' })
        }
    }

    @Test fun keepsProtectedContentOutOfEditorAndInference() = runBlocking {
        val original = "[code]First.\nSecond.[/code]\n[*]Boost {0} by 15%\nhttps://example.org\n"
        assertEquals(listOf("Boost", "by 15%"), WorkshopReview.segments(original))
        val result = ModTextTranslation { it }.translate(listOf(original), first)
        assertEquals(listOf(original), result)
    }
}
