package app.com.tmlpocket.feature.installation.domain

import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TranslationExtensionStoreTest {
    @get:Rule val temp = TemporaryFolder()

    private val root by lazy { temp.newFolder() }
    private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it) }
    private fun digest(value: String) = digest(value.toByteArray())

    private data class Fixture(
        val payload: Map<String, ByteArray>,
        val modelPins: Map<String, Map<String, String>>,
    )

    private fun modelFixture(language: String): Fixture {
        val spec = TranslationTrust.models.getValue(language)
        val payload = linkedMapOf<String, ByteArray>()
        payload[spec.weights] = "weights-$language".toByteArray()
        payload[spec.shortlist] = "shortlist-$language".toByteArray()
        spec.vocabs.forEachIndexed { index, path -> payload[path] = "vocab-$language-$index".toByteArray() }
        payload[spec.records] = records(
            language = language,
            version = spec.version,
            root = spec.root,
            files = buildList {
                add(spec.weights.removePrefix(spec.root) to "model")
                add(spec.shortlist.removePrefix(spec.root) to "lex")
                spec.vocabs.forEachIndexed { index, path ->
                    val kind = if (spec.vocabs.size == 1) "vocab" else if (index == 0) "srcvocab" else "trgvocab"
                    add(path.removePrefix(spec.root) to kind)
                }
            },
            payload = payload,
        )
        val pins = mapOf(language to payload.filterKeys { it in spec.payload && it != spec.records }.mapValues { digest(it.value) })
        return Fixture(payload, pins)
    }

    private fun records(
        language: String,
        version: String,
        root: String,
        files: List<Pair<String, String>>,
        payload: Map<String, ByteArray>,
    ): ByteArray = JSONArray(files.map { (name, type) ->
        val bytes = payload.getValue(root + name)
        val hash = digest(bytes)
        JSONObject()
            .put("hash", hash)
            .put("name", name)
            .put("version", version)
            .put("fileType", type)
            .put("fromLang", "en")
            .put("toLang", language)
            .put("attachment", JSONObject()
                .put("hash", hash)
                .put("size", bytes.size)
                .put("filename", name))
    }).toString().toByteArray()

    private fun packageZip(
        fixture: Fixture,
        language: String,
        extra: Map<String, ByteArray> = emptyMap(),
        configure: (JSONObject) -> Unit = {},
    ): ByteArray {
        val spec = TranslationTrust.models.getValue(language)
        val payload = fixture.payload + mapOf(
            "corrections/translations.jsonl" to byteArrayOf(),
            "licenses/MPL-2.0" to "MPL license fixture".toByteArray(),
        ) + extra
        val dictionaries = extra.keys.filter { it.startsWith("dictionaries/") }
        val termCount = extra["dictionaries/terms.tsv"]?.decodeToString()?.lineSequence()?.count { it.isNotEmpty() } ?: 0
        val manifest = JSONObject()
            .put("type", "tml-offline-translation")
            .put("formatVersion", 3)
            .put("name", "Test $language")
            .put("sourceLanguage", "en")
            .put("targetLanguage", language)
            .put("runtime", "bergamot-v1")
            .put("model", JSONObject()
                .put("weights", spec.weights)
                .put("shortlist", spec.shortlist)
                .put("vocabs", JSONArray(spec.vocabs))
                .put("records", spec.records))
            .put("policy", JSONObject().put("kind", "standard"))
            .put("dictionaries", JSONArray(dictionaries))
            .put("corrections", "corrections/translations.jsonl")
            .put("termCount", termCount)
            .put("sha256", JSONObject(payload.mapValues { digest(it.value) }))
        configure(manifest)
        return zip(payload + ("manifest.json" to manifest.toString().toByteArray()))
    }

    private fun chineseStore(fixture: Fixture) = TranslationExtensionStore(root, fixture.modelPins, digest("policy-code"))

    private fun chineseZip(
        fixture: Fixture, expanded: Boolean = false, workshopId: String = "123",
        overrides: Map<String, ByteArray> = emptyMap(), configure: (JSONObject) -> Unit = {},
    ): ByteArray {
        val profiles = "bucket:alpha\t00\nid:$workshopId\talpha\nmod:testmod\talpha\n" +
            if (expanded) "bucket:beta\tff\nid:456\tbeta\n" else ""
        val tables = mutableMapOf(
            TranslationExtensionStore.POLICY to "policy-code",
            "dictionaries/terms.tsv" to if (expanded) "source\ttarget\nnew\tNew\n" else "source\ttarget\n",
            "dictionaries/mod-translation-zh.tsv" to "item\tItem\n",
            "dictionaries/workshop-translation-zh.tsv" to "boss\tBoss\n",
            "dictionaries/profiles.tsv" to profiles,
            "dictionaries/scope-00.tsv" to "alpha:boss\tBoss\n",
        )
        if (expanded) tables["dictionaries/scope-ff.tsv"] = "beta:armor\tArmor\n"
        val shards = tables.keys.filter { it.startsWith("dictionaries/scope-") }
        return packageZip(fixture, "zh-Hans", tables.mapValues { it.value.toByteArray() } + overrides) { manifest ->
            manifest.put("policy", JSONObject().put("kind", "pinned-js").put("api", 1).put("entry", TranslationExtensionStore.POLICY))
                .put("dictionaries", JSONArray(TranslationTrust.chineseDictionaries))
                .put("profiles", "dictionaries/profiles.tsv")
                .put("shards", JSONArray(shards))
                .put("scopeCount", shards.size)
                .put("scopeTerms", shards.size)
            configure(manifest)
        }
    }

    private fun zip(content: Map<String, ByteArray>): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { out ->
            content.forEach { (path, value) ->
                out.putNextEntry(ZipEntry(path))
                out.write(value)
                out.closeEntry()
            }
        }
        return bytes.toByteArray()
    }

    @Test fun unsupportedFormatsAndPoliciesCannotPublishCandidates() {
        val fixture = modelFixture("es")
        val store = TranslationExtensionStore(root, fixture.modelPins)
        for (version in listOf(1, 2, 3.5, "3", 4)) {
            val input = packageZip(fixture, "es") { it.put("formatVersion", version) }
            assertThrows(IllegalArgumentException::class.java) { store.prepare(input.inputStream()) }
        }
        val other = packageZip(fixture, "es") { it.getJSONObject("policy").put("kind", "legacy-terms") }
        assertThrows(IllegalArgumentException::class.java) { store.prepare(other.inputStream()) }
        assertTrue(File(root, "candidates").listFiles()!!.isEmpty())
    }

    @Test fun recoveryDoesNotReadOrMoveRetiredResourceDirectories() {
        val previous = File(root, "previous").apply { mkdir() }
        val marker = File(previous, "marker").apply { writeText("keep") }
        TranslationExtensionStore(root).recover()
        assertFalse(File(root, "current").exists())
        assertEquals("keep", marker.readText())
    }

    @Test fun approvedChineseScriptAndExpandedBucketsSurviveRoundTrip() {
        val fixture = modelFixture("zh-Hans")
        val store = chineseStore(fixture)
        val original = store.prepare(chineseZip(fixture).inputStream())
        val pack = store.prepare(chineseZip(fixture, expanded = true).inputStream())
        assertNotEquals(original.fingerprint, pack.fingerprint)
        assertEquals(original.fingerprint, store.open(original.directory).fingerprint)
        assertEquals(TranslationExtensionStore.POLICY, pack.workerConfig().getString("policyEntry"))
        assertThrows(IllegalArgumentException::class.java) { pack.copy(readable = emptySet()).workerConfig() }
        assertTrue("dictionaries/scope-ff.tsv" in pack.readable)
        assertFalse("dictionaries/scope-01.tsv" in pack.readable)
        assertTrue(pack.readable.containsAll(TranslationTrust.chineseDictionaries))
        val output = temp.newFile()
        store.export(pack, temp.newFile(), output)
        val restored = TranslationExtensionStore(temp.newFolder(), fixture.modelPins, digest("policy-code"))
            .prepare(output.inputStream())
        assertEquals(pack.fingerprint, restored.fingerprint)
        assertEquals(pack.readable, restored.readable)
        assertEquals("policy-code", File(restored.directory, TranslationExtensionStore.POLICY).readText())
        assertEquals(2, restored.manifest.getInt("termCount"))
    }

    @Test fun chineseIndexMustMatchExactlyTheDeclaredAndPresentShards() {
        val fixture = modelFixture("zh-Hans")
        val store = chineseStore(fixture)
        for (bad in listOf("dictionaries/scope-00.tsv", "dictionaries/scope-ff.tsv", "dictionaries/scope-xyz.tsv")) {
            val input = chineseZip(fixture) { it.getJSONArray("shards").put(bad) }
            assertThrows(IllegalArgumentException::class.java) { store.prepare(input.inputStream()) }
        }
        val missing = chineseZip(fixture) { it.put("shards", JSONArray()) }
        assertThrows(IllegalArgumentException::class.java) { store.prepare(missing.inputStream()) }
        val mismatch = chineseZip(fixture) { it.put("scopeCount", 2) }
        assertThrows(IllegalArgumentException::class.java) { store.prepare(mismatch.inputStream()) }
    }

    @Test fun standardUsesPinnedModelAndRejectsExecutablePayload() {
        val fixture = modelFixture("ru")
        val store = TranslationExtensionStore(root, trustedModels = fixture.modelPins)
        val pack = store.prepare(packageZip(fixture, "ru").inputStream())
        assertEquals("ru", pack.language)
        assertEquals("standard", pack.policy)
        assertEquals(TranslationTrust.models.getValue("ru").payload, pack.readable)

        val executable = packageZip(fixture, "ru", mapOf("engine/offline.js" to "code".toByteArray()))
        assertTrue(runCatching { store.prepare(executable.inputStream()) }.isFailure)
    }

    @Test fun candidateReviewDetectsSnapshotChangesEvenIfTheResourceFingerprintIsUnchanged() {
        val fixture = modelFixture("es")
        val store = TranslationExtensionStore(root, trustedModels = fixture.modelPins)
        val pack = store.prepare(packageZip(fixture, "es").inputStream())
        val identity = pack.directory.name
        val path = pack.manifest.getString("corrections")
        val replacement = """{"language":"es","scene":"global","mode":"segment","source":"Tools","target":"Items"}"""
        File(pack.directory, path).writeText(replacement)
        pack.manifest.getJSONObject("sha256").put(path, digest(replacement))
        File(pack.directory, "manifest.json").writeText(pack.manifest.toString())
        assertEquals(pack.fingerprint, store.open(pack.directory).fingerprint)
        assertThrows(IllegalArgumentException::class.java) { store.reopenCandidate(identity) }
    }

    @Test fun approvedPolicyCannotReadAnExtraDictionaryDeclaredByThePackage() {
        val fixture = modelFixture("zh-Hans")
        val store = chineseStore(fixture)
        val pack = store.prepare(chineseZip(fixture).inputStream())
        val extra = "dictionaries/extra.tsv"
        val text = "Key\tValue\n"
        File(pack.directory, extra).writeText(text)
        pack.manifest.getJSONArray("dictionaries").put(extra)
        pack.manifest.getJSONObject("sha256").put(extra, digest(text))
        File(pack.directory, "manifest.json").writeText(pack.manifest.toString())
        assertThrows(IllegalArgumentException::class.java) { store.open(pack.directory) }
    }

    @Test fun standardPackageWithoutGroupingFieldsRemainsReadable() {
        val fixture = modelFixture("ru")
        val store = TranslationExtensionStore(root, trustedModels = fixture.modelPins)
        val pack = store.prepare(packageZip(fixture, "ru").inputStream())

        assertFalse(pack.manifest.has("profiles"))
        assertFalse(pack.manifest.has("shards"))
        assertFalse(pack.manifest.has("scopeCount"))
        assertFalse(pack.manifest.has("scopeTerms"))
        assertEquals(emptyList<StandardTerm>(), pack.standardTerms)
        assertEquals(pack.fingerprint, store.open(pack.directory).fingerprint)
    }

    @Test fun standardDictionaryParsesScopedRulesAndTwoColumnExactTerms() {
        val fixture = modelFixture("ru")
        val dictionaries = mapOf(
            "dictionaries/terms.tsv" to "Potion\tPotion RU\n".toByteArray(),
            "dictionaries/rules.tsv" to (
                "global\t-\t10\texact\tBoss\tBoss RU\n" +
                    "mod\tExample.Mod\t20\tprotect\tMoon Lord\tMoon Lord\n" +
                    "workshop\t1234567890\t30\ttemplate\tRequires {0} now\tNeeds {0} now\n" +
                    "global\t-\t5\treplace\tDamage\tPower\n"
                ).toByteArray(),
        )
        val bytes = packageZip(fixture, "ru", dictionaries)
        val store = TranslationExtensionStore(root, trustedModels = fixture.modelPins)
        val pack = store.prepare(bytes.inputStream())

        assertEquals(5, pack.standardTerms.size)
        assertEquals(StandardTermScope.WORKSHOP, pack.standardTerms[0].scope)
        assertEquals("1234567890", pack.standardTerms[0].owner)
        assertEquals(30, pack.standardTerms[0].priority)
        assertEquals(StandardTermKind.TEMPLATE, pack.standardTerms[0].kind)
        assertEquals("Requires {0} now", pack.standardTerms[0].source)
        val exactTerm = pack.standardTerms.single { it.source == "Potion" }
        assertEquals(StandardTermScope.GLOBAL, exactTerm.scope)
        assertEquals(StandardTermKind.EXACT, exactTerm.kind)
        assertEquals(0, exactTerm.priority)
    }

    @Test fun workshopRulesAndChineseProfilesRequireCanonicalUnsignedIds() {
        val standard = modelFixture("es")
        val store = TranslationExtensionStore(root, standard.modelPins)
        val chinese = modelFixture("zh-Hans")
        val grouped = chineseStore(chinese)
        fun rule(id: String) = packageZip(standard, "es", mapOf(
            "dictionaries/rules.tsv" to "workshop\t$id\t1\texact\tTools\tItems\n".toByteArray(),
        ))
        val max = ULong.MAX_VALUE.toString()
        assertEquals(max, store.prepare(rule(max).inputStream()).standardTerms.single().owner)
        assertEquals("zh-Hans", grouped.prepare(chineseZip(chinese, workshopId = max).inputStream()).language)
        for (id in listOf("0", "01", "+1", "1٢", "18446744073709551616", "1".repeat(21))) {
            assertThrows(IllegalArgumentException::class.java) { store.prepare(rule(id).inputStream()) }
            assertThrows(IllegalArgumentException::class.java) {
                grouped.prepare(chineseZip(chinese, workshopId = id).inputStream())
            }
        }
    }

    @Test fun standardDictionaryRejectsBadScopeOwnerTemplateAndDuplicates() {
        val fixture = modelFixture("es")
        val store = TranslationExtensionStore(root, trustedModels = fixture.modelPins)
        val bad = listOf(
            "mod\tExample\t1\texact\tA\tB\nmod\texample\t1\texact\tA\tC\n",
            "global\towner\t1\texact\tA\tB\n",
            "workshop\tnot-an-id\t1\texact\tA\tB\n",
            "global\t-\t1\ttemplate\tA {0}\tB\n",
            "global\t-\t1\ttemplate\t{0}\t{0}\n",
            "global\t-\t1\tprotect\tA\tB\n",
            "global\t-\t1\texact\tA\tB\nglobal\t-\t1\texact\tA\tC\n",
        )
        for (rules in bad) {
            val bytes = packageZip(
                fixture,
                "es",
                mapOf("dictionaries/rules.tsv" to rules.toByteArray()),
            )
            assertTrue(runCatching { store.prepare(bytes.inputStream()) }.isFailure)
        }
    }

    @Test fun candidateDirectoryIsContentAddressedAndTamperingFailsOpen() {
        val fixture = modelFixture("es")
        val store = TranslationExtensionStore(root, trustedModels = fixture.modelPins)
        val first = store.prepare(packageZip(fixture, "es").inputStream())
        val second = store.prepare(packageZip(fixture, "es").inputStream())
        assertEquals(first.directory.canonicalFile, second.directory.canonicalFile)
        assertEquals(first.fingerprint, second.fingerprint)

        File(first.directory, TranslationTrust.models.getValue("es").weights).appendText("tamper")
        assertTrue(runCatching { store.open(first.directory) }.isFailure)
    }

    @Test fun incompleteCandidateCannotPreventTheActivePackFromOpening() {
        val fixture = modelFixture("es")
        val store = TranslationExtensionStore(root, trustedModels = fixture.modelPins)
        val pack = store.prepare(packageZip(fixture, "es").inputStream())
        val missing = "0".repeat(64)
        val incomplete = File(root, "candidates/$missing")
        assertTrue(incomplete.mkdir())
        File(incomplete, "partial").writeText("interrupted")
        assertThrows(IllegalArgumentException::class.java) { store.reopenCandidate(missing) }
        assertEquals(pack.fingerprint, store.open(pack.directory).fingerprint)
    }

    @Test fun interruptedPublicationReopensTheOriginalPackageAndRejectsChangedManifest() {
        val fixture = modelFixture("es")
        val store = TranslationExtensionStore(root, trustedModels = fixture.modelPins)
        val input = store.prepare(packageZip(fixture, "es").inputStream())
        val identity = input.directory.name
        val journal = TranslationImportJournal(root) {}
        assertTrue(journal.generations.mkdir())
        val record = TranslationImportJournal.Record(java.util.UUID.randomUUID().toString(), "es", identity)
        journal.prepare(record)
        journal.publish(record.copy(generation = java.util.UUID.randomUUID().toString()))
        val recovered = TranslationImportJournal(root) {}.recover(emptySet()) { null }
        assertEquals(record, recovered.review)
        val reopened = store.reopenCandidate(identity)
        assertEquals(input.fingerprint, reopened.fingerprint)
        val manifest = File(reopened.directory, "manifest.json")
        manifest.writeText(JSONObject(manifest.readText()).put("name", "Different package").toString())
        assertEquals(reopened.fingerprint, store.open(reopened.directory).fingerprint)
        assertThrows(IllegalArgumentException::class.java) { store.reopenCandidate(identity) }
    }

    @Test fun exportReplacesCorrectionSnapshotAndRechecksGeneratedArchive() {
        val fixture = modelFixture("pt")
        val store = TranslationExtensionStore(root, trustedModels = fixture.modelPins)
        val pack = store.prepare(packageZip(fixture, "pt").inputStream())
        val corrections = temp.newFile("corrections.jsonl").apply {
            writeText("{\"language\":\"pt\",\"source\":\"A\",\"target\":\"B\"}\n")
        }
        val output = temp.newFile("export.zip")

        store.export(pack, corrections, output)
        val imported = store.prepare(output.inputStream())

        assertEquals(pack.language, imported.language)
        assertEquals(pack.policy, imported.policy)
        assertEquals(pack.fingerprint, imported.fingerprint)
        assertEquals(corrections.readText(), File(imported.directory, "corrections/translations.jsonl").readText())
    }

    @Test fun unknownScriptAndIncorrectPayloadDigestAreRejected() {
        val chinese = modelFixture("zh-Hans")
        val store = TranslationExtensionStore(root, chinese.modelPins)
        assertThrows(IllegalArgumentException::class.java) { store.prepare(chineseZip(chinese).inputStream()) }
        assertThrows(IllegalArgumentException::class.java) { store.prepare(packageZip(chinese, "zh-Hans").inputStream()) }
        val standard = modelFixture("ru")
        val altered = packageZip(standard, "ru") { it.getJSONObject("sha256").put("licenses/MPL-2.0", digest("other")) }
        assertThrows(IllegalArgumentException::class.java) {
            TranslationExtensionStore(root, standard.modelPins).prepare(altered.inputStream())
        }
    }

    @Test fun ruleTableRejectsDuplicateKeysMalformedRowsAndBlankLines() {
        val fixture = modelFixture("zh-Hans")
        val store = chineseStore(fixture)
        fun prepare(rows: String) = store.prepare(chineseZip(fixture, overrides = mapOf(
            "dictionaries/mod-translation-zh.tsv" to rows.toByteArray(),
        )).inputStream())
        for (bad in listOf("boss\tBoss\nboss\tOther\n", "boss\tBoss\textra\n", "boss\tBoss\n\n")) {
            assertThrows(IllegalArgumentException::class.java) { prepare(bad) }
        }
        prepare("boss\tBoss\nghost bar\tGhost Bar\n")
    }

    @Test fun matchingDigestsDoNotAllowMalformedUtf8InRulesOrMetadata() {
        val spanish = modelFixture("es")
        val standard = TranslationExtensionStore(root, spanish.modelPins)
        val chinese = modelFixture("zh-Hans")
        val grouped = chineseStore(chinese)
        val bad = "alpha:boss\tHerram".toByteArray() + 0xff.toByte() + "entas\n".toByteArray()
        fun rejected(store: TranslationExtensionStore, input: ByteArray) {
            val error = assertThrows(IllegalArgumentException::class.java) { store.prepare(input.inputStream()) }
            assertTrue(error.cause is java.nio.charset.CharacterCodingException)
        }
        for (path in listOf("dictionaries/terms.tsv", "dictionaries/custom.tsv", TranslationTrust.models.getValue("es").records)) {
            rejected(standard, packageZip(spanish, "es", mapOf(path to bad)))
        }
        for (path in TranslationTrust.chineseDictionaries + listOf("dictionaries/scope-00.tsv", "dictionaries/profiles.tsv")) {
            rejected(grouped, chineseZip(chinese, overrides = mapOf(path to bad)))
        }
        rejected(standard, zip(mapOf("manifest.json" to bad)))
        assertTrue(File(root, "candidates").listFiles()!!.isEmpty())
        val valid = "Tools\tÚtiles\r\n".toByteArray()
        val pack = standard.prepare(packageZip(spanish, "es", mapOf("dictionaries/terms.tsv" to valid)).inputStream())
        assertEquals("Útiles", pack.standardTerms.single().target)
    }
}
