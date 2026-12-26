package app.com.tmlpocket.feature.installation.domain

import java.io.BufferedReader
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.nio.charset.CharacterCodingException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject

/** Validates translation packages into immutable private candidates. */
internal class TranslationExtensionStore(
    private val root: File,
    private val trustedModels: Map<String, Map<String, String>> = TranslationTrust.modelPins,
    private val chinesePolicyDigest: String = TranslationTrust.CHINESE_POLICY_SHA256,
) {
    private val stage = File(root, "staging")
    private val archive = File(root, "input.zip")
    private val candidates = File(root, "candidates")

    @Synchronized fun recover() {
        ensureRoot()
        cleanupTransient()
    }

    private fun ensureRoot() {
        check(root.mkdirs() || root.isDirectory)
        check(candidates.mkdirs() || candidates.isDirectory)
    }

    private fun cleanupTransient() {
        listOf(stage, archive, File(root, "export-check"), File(root, "export.zip")).forEach {
            if (it.exists()) check(it.deleteRecursively())
        }
    }

    /** Copies and validates one package into an immutable private candidate. */
    @Synchronized fun prepare(input: InputStream, checkCancelled: () -> Unit = {}): TranslationPack {
        ensureRoot()
        cleanupTransient()
        try {
            archive.outputStream().use { copy(input, it, LIMIT, checkCancelled) }
            extract(archive, stage, checkCancelled)
            val payload = hashes(stage, checkCancelled)
            val verified = validatePackage(stage, payload)
            val identity = packageIdentity(payload)
            val target = File(candidates, identity)
            if (target.exists()) {
                val existing = reopenCandidate(identity, checkCancelled)
                require(existing.fingerprint == verified.fingerprint)
                check(stage.deleteRecursively())
                return existing
            }
            check(stage.renameTo(target))
            // The same private directory was just validated. Only the location changed.
            return verified.copy(directory = target)
        } finally {
            archive.delete()
            if (stage.exists()) stage.deleteRecursively()
        }
    }

    /** Revalidates an immutable candidate or imported directory without trusting prior state. */
    fun open(directory: File): TranslationPack = validatePackage(directory, hashes(directory) {})

    /** A pending review must still refer to exactly the originally validated payload. */
    fun reopenCandidate(identity: String, checkCancelled: () -> Unit = {}): TranslationPack {
        require(identity.matches(Regex("[0-9a-f]{64}")))
        val directory = File(candidates, identity)
        // Check the complete identity before interpreting any possibly damaged manifest or rules.
        val payload = hashes(directory, checkCancelled)
        require(packageIdentity(payload) == identity) { "Pending package changed" }
        return validatePackage(directory, payload)
    }

    /** Rebuilds a complete package with a correction snapshot, then revalidates the resulting archive. */
    @Synchronized fun export(
        pack: TranslationPack,
        corrections: File,
        output: File,
        checkCancelled: () -> Unit = {},
    ) {
        val current = open(pack.directory)
        require(current.fingerprint == pack.fingerprint && current.language == pack.language)
        require(Files.isRegularFile(corrections.toPath(), NOFOLLOW_LINKS))
        require(corrections.length() in 0..CORRECTIONS_LIMIT)
        ensureRoot()
        cleanupTransient()
        val temp = File(root, "export.zip")
        val check = File(root, "export-check")
        require(!output.canonicalFile.toPath().startsWith(pack.directory.canonicalFile.toPath())) {
            "Cannot export over an immutable translation candidate"
        }
        require(output.canonicalFile != temp.canonicalFile && output.canonicalFile != corrections.canonicalFile) {
            "Invalid translation export destination"
        }
        try {
            val correctionPath = current.manifest.getString("corrections")
            val payload = current.manifest.getJSONObject("sha256").keys().asSequence().toSet()
            val hashes = linkedMapOf<String, String>()
            for (path in payload.sorted()) {
                checkCancelled()
                hashes[path] = digest(if (path == correctionPath) corrections else File(current.directory, path), checkCancelled)
            }
            val manifest = JSONObject(current.manifest.toString()).put("sha256", JSONObject(hashes))
            ZipOutputStream(temp.outputStream().buffered()).use { zip ->
                for (path in hashes.keys.sorted()) {
                    checkCancelled()
                    val entry = ZipEntry(path).apply { time = 0L }
                    zip.putNextEntry(entry)
                    val source = if (path == correctionPath) corrections else File(current.directory, path)
                    source.inputStream().use { copy(it, zip, if (path == correctionPath) CORRECTIONS_LIMIT else LIMIT, checkCancelled) }
                    zip.closeEntry()
                }
                val entry = ZipEntry(MANIFEST).apply { time = 0L }
                zip.putNextEntry(entry)
                zip.write(manifest.toString().toByteArray())
                zip.closeEntry()
            }
            extract(temp, check, checkCancelled)
            validatePackage(check, hashes(check, checkCancelled))
            output.parentFile?.let { check(it.mkdirs() || it.isDirectory) }
            temp.inputStream().use { source -> output.outputStream().use { target -> copy(source, target, LIMIT, checkCancelled) } }
        } finally {
            temp.delete()
            check.deleteRecursively()
        }
    }

    private fun payloadLimit(path: String): Long = when {
        path == MANIFEST || path.endsWith("records.json") || path == POLICY -> METADATA_LIMIT
        path == CORRECTIONS -> CORRECTIONS_LIMIT
        path.endsWith(".tsv") || path.startsWith("licenses/") -> TABLE_LIMIT
        else -> LIMIT
    }

    private fun extract(file: File, destination: File, checkCancelled: () -> Unit) {
        if (destination.exists()) check(destination.deleteRecursively())
        check(destination.mkdir())
        val count = ZipDirectory.inspect(file, file.length(), LIMIT, MAX_ENTRIES, checkCancelled)
        ZipFile(file).use { zip ->
            require(count == zip.size())
            val seen = mutableSetOf<String>()
            var remaining = LIMIT
            for (entry in zip.entries()) {
                checkCancelled()
                val path = checkedPath(if (entry.isDirectory) entry.name.removeSuffix("/") else entry.name)
                require(seen.add(path.lowercase(Locale.ROOT))) { "Duplicate translation package path" }
                if (entry.isDirectory) continue
                val perFileLimit = payloadLimit(path)
                require(entry.size >= 0 && entry.size <= minOf(remaining, perFileLimit))
                if (entry.size == 0L) require(path == CORRECTIONS)
                val target = File(destination, path)
                check(target.parentFile!!.mkdirs() || target.parentFile!!.isDirectory)
                val size = zip.getInputStream(entry).use { input -> target.outputStream().use { copy(input, it, entry.size, checkCancelled) } }
                require(size == entry.size)
                remaining -= size
            }
        }
    }

    private fun validatePackage(directory: File, payload: Map<String, String>): TranslationPack {
        require(Files.isDirectory(directory.toPath(), NOFOLLOW_LINKS))
        require(MANIFEST in payload) { "Missing translation manifest" }
        val actual = payload - MANIFEST
        val manifest = JSONObject(File(directory, MANIFEST).useUtf8 { it.readText() })
        require(manifest.getString("type") == "tml-offline-translation")
        require(manifest.get("formatVersion") == 3) { "Unsupported translation package format" }
        require(manifest.getString("sourceLanguage") == "en")
        require(manifest.getString("runtime") == "bergamot-v1")
        require(manifest.getString("name").isNotBlank())
        val language = manifest.getString("targetLanguage")
        val spec = TranslationTrust.models[language] ?: error("Unsupported translation direction")
        val model = manifest.getJSONObject("model")
        require(model.getString("weights") == spec.weights)
        require(model.getString("shortlist") == spec.shortlist)
        require(model.getString("records") == spec.records)
        val vocabs = model.getJSONArray("vocabs").strings()
        require(vocabs == spec.vocabs)
        require(actual.keys.containsAll(spec.payload))
        val pins = trustedModels[language] ?: error("Unsupported translation model")
        require(pins.all { (path, hash) -> actual[path] == hash }) { "Unsupported translation model" }
        validateRecords(File(directory, spec.records), spec, actual)

        val declared = manifest.getJSONObject("sha256")
        require(declared.length() == actual.size)
        require(actual.all { (path, hash) -> declared.optString(path, "") == hash })
        val correctionPath = manifest.getString("corrections")
        require(correctionPath == CORRECTIONS && correctionPath in actual)

        val dictionaries = manifest.getJSONArray("dictionaries").strings()
        require(dictionaries.distinct().size == dictionaries.size)
        require(dictionaries.all { it.startsWith("dictionaries/") && it.endsWith(".tsv") && it in actual })
        val terms = "dictionaries/terms.tsv"
        val termCount = if (terms in dictionaries) File(directory, terms).readRuleTable(maxRows = 65_536) else 0
        require(manifest.getInt("termCount") == termCount)
        require(actual["licenses/MPL-2.0"]?.isNotEmpty() == true) { "The translation package is missing its model license" }

        val policyObject = manifest.getJSONObject("policy")
        val policy = policyObject.getString("kind")
        val readable = linkedSetOf<String>().apply {
            addAll(spec.payload)
            addAll(dictionaries)
        }
        val standardTerms = if (language == "zh-Hans") {
            require(policy == "pinned-js" && actual[POLICY] == chinesePolicyDigest) { "Unsupported translation policy" }
            require(policyObject.get("api") == 1 && policyObject.getString("entry") == POLICY)
            require(dictionaries.toSet() == TranslationTrust.chineseDictionaries) { "Unexpected policy dependencies" }
            dictionaries.filterNot { it == terms }.forEach { File(directory, it).readRuleTable() }
            readable.add(POLICY)
            validateGroups(manifest, actual, directory, readable)
            emptyList()
        } else {
            require(policy == "standard" && policyObject.length() == 1) { "Unsupported translation policy" }
            require(actual.keys.none { it.startsWith("engine/") || it.endsWith(".js") || it.endsWith(".wasm") })
            require(!manifest.has("profiles") && !manifest.has("shards") && !manifest.has("scopeCount") && !manifest.has("scopeTerms"))
            parseStandardTerms(directory, dictionaries)
        }

        val allowed = readable + correctionPath + actual.keys.filter { it.startsWith("licenses/") }
        require(actual.keys == allowed.toSet()) { "Translation package contains undeclared payload" }
        val fingerprint = fingerprint(language, policy, readable, actual)
        return TranslationPack(directory, language, fingerprint, policy, manifest, readable.toSet(), standardTerms)
    }

    private fun parseStandardTerms(directory: File, dictionaries: List<String>): List<StandardTerm> {
        val result = mutableListOf<StandardTerm>()
        val keys = mutableSetOf<String>()
        for (path in dictionaries) {
            val file = File(directory, path)
            file.useUtf8 { reader ->
                reader.lineSequence().forEachIndexed { index, raw ->
                    val line = raw.removeSuffix("\r")
                    require(line.isNotEmpty()) { "Blank standard dictionary row at $path:${index + 1}" }
                    val fields = line.split('\t')
                    val term = when (fields.size) {
                        2 -> {
                            require(fields.all { it.isNotBlank() && it.length <= 512 })
                            StandardTerm(StandardTermScope.GLOBAL, "", 0, fields[0], fields[1], StandardTermKind.EXACT)
                        }
                        6 -> parseStandardTerm(fields, path, index + 1)
                        else -> error("Invalid standard dictionary row at $path:${index + 1}")
                    }
                    val normalizedOwner = if (term.scope == StandardTermScope.MOD) term.owner.lowercase(Locale.ROOT) else term.owner
                    val key = listOf(term.scope.name, normalizedOwner, term.priority.toString(), term.source).joinToString("\u0000")
                    require(keys.add(key)) { "Duplicate standard dictionary rule at $path:${index + 1}" }
                    result += term
                    require(result.size <= 65_536) { "Too many standard dictionary rules" }
                }
            }
        }
        return result.sortedWith(compareByDescending<StandardTerm> { it.priority }
            .thenBy { it.scope.ordinal }.thenBy { it.owner }.thenBy { it.source }.thenBy { it.kind.ordinal })
    }

    private fun parseStandardTerm(fields: List<String>, path: String, line: Int): StandardTerm {
        require(fields.all { it.length <= 4096 }) { "Oversized standard dictionary field at $path:$line" }
        val scope = when (fields[0]) {
            "global" -> StandardTermScope.GLOBAL
            "mod" -> StandardTermScope.MOD
            "workshop" -> StandardTermScope.WORKSHOP
            else -> error("Invalid standard dictionary scope at $path:$line")
        }
        val owner = fields[1]
        when (scope) {
            StandardTermScope.GLOBAL -> require(owner == "-") { "Global standard dictionary owner must be '-' at $path:$line" }
            StandardTermScope.MOD -> require(modOwner.matches(owner)) { "Invalid mod owner at $path:$line" }
            StandardTermScope.WORKSHOP -> require(validWorkshopId(owner)) {
                "Invalid workshop owner at $path:$line"
            }
        }
        val priority = fields[2].toIntOrNull() ?: error("Invalid standard dictionary priority at $path:$line")
        val kind = when (fields[3]) {
            "exact" -> StandardTermKind.EXACT
            "protect" -> StandardTermKind.PROTECT
            "template" -> StandardTermKind.TEMPLATE
            "replace" -> StandardTermKind.REPLACE
            else -> error("Invalid standard dictionary kind at $path:$line")
        }
        val source = fields[4]
        val target = fields[5]
        require(source.isNotBlank() && target.isNotBlank()) { "Blank standard dictionary text at $path:$line" }
        require(source.length <= 2048 && target.length <= 4096) { "Oversized standard dictionary text at $path:$line" }
        if (kind == StandardTermKind.TEMPLATE) {
            require(source.countToken("{0}") == 1 && target.countToken("{0}") == 1) {
                "Template rules require exactly one {0} in source and target at $path:$line"
            }
            val sourcePrefix = source.substringBefore("{0}")
            val sourceSuffix = source.substringAfter("{0}")
            require(sourcePrefix.isNotEmpty() && sourceSuffix.isNotEmpty()) {
                "Template source requires fixed prefix and suffix at $path:$line"
            }
        } else {
            require("{0}" !in source && "{0}" !in target) { "Only template rules may contain {0} at $path:$line" }
        }
        if (kind == StandardTermKind.PROTECT) {
            require(source == target) { "Protect rules require identical source and target at $path:$line" }
        }
        return StandardTerm(scope, if (scope == StandardTermScope.GLOBAL) "" else owner, priority, source, target, kind)
    }

    private fun String.countToken(token: String): Int {
        var count = 0
        var start = 0
        while (true) {
            val index = indexOf(token, start)
            if (index < 0) return count
            count++
            start = index + token.length
        }
    }

    private fun validateGroups(
        manifest: JSONObject,
        hashes: Map<String, String>,
        directory: File,
        readable: MutableSet<String>,
    ) {
        val profilesPath = manifest.getString("profiles")
        require(profilesPath == PROFILES && profilesPath in hashes)
        val declared = manifest.getJSONArray("shards").strings()
        val shards = declared.toSet()
        // The approved script resolves a two-digit hexadecimal bucket via the profile index.
        require(shards.isNotEmpty() && shards.size == declared.size && shards.all(shardPath::matches))
        require(hashes.keys.filter(shardPath::matches).toSet() == shards)
        val profiles = mutableMapOf<String, String>()
        File(directory, profilesPath).readRuleTable { key, value -> profiles[key] = value }
        val owners = profiles.keys.filter { it.startsWith("bucket:") }.map { it.substringAfter(':') }.toSet()
        require(owners.isNotEmpty() && owners.size == manifest.getInt("scopeCount"))
        require(profiles.all { (key, value) ->
            val name = key.substringAfter(':')
            profileName.matches(name) && when (key.substringBefore(':')) {
                "bucket" -> "dictionaries/scope-$value.tsv" in shards
                "id" -> validWorkshopId(name) && value in owners
                "mod" -> value in owners
                else -> false
            }
        })
        val seen = mutableSetOf<String>()
        var count = 0
        for (path in shards) {
            File(directory, path).readRuleTable { key, _ ->
                val owner = key.substringBefore(':')
                require(':' in key && key.substringAfter(':').isNotBlank() && owner in owners)
                require(path == "dictionaries/scope-${profiles["bucket:$owner"]}.tsv")
                seen.add(owner)
                count++
            }
        }
        require(seen == owners && count == manifest.getInt("scopeTerms"))
        readable.add(profilesPath)
        readable.addAll(shards)
    }

    private fun validateRecords(file: File, spec: TranslationModelSpec, hashes: Map<String, String>) {
        require(file.length() in 1..METADATA_LIMIT)
        val records = JSONArray(file.useUtf8 { it.readText() })
        require(records.length() == 2 + spec.vocabs.size)
        val expected = buildMap {
            put(spec.weights, "model")
            put(spec.shortlist, "lex")
            spec.vocabs.forEach { put(it, if (spec.vocabs.size == 1) "vocab" else if (it.contains("srcvocab")) "srcvocab" else "trgvocab") }
        }
        val seen = mutableSetOf<String>()
        for (index in 0 until records.length()) {
            val row = records.getJSONObject(index)
            val name = row.getString("name")
            val path = spec.root + name
            require(path in expected && seen.add(path))
            require(row.getString("hash") == hashes.getValue(path))
            require(row.getString("version") == spec.version)
            require(row.getString("fromLang") == "en" && row.getString("toLang") == spec.language)
            val type = row.getString("fileType")
            val expectedType = expected.getValue(path)
            require(type == expectedType || expectedType == "vocab" && type in setOf("vocab", "srcvocab", "trgvocab"))
            val attachment = row.getJSONObject("attachment")
            require(attachment.getString("hash") == hashes.getValue(path))
            require(attachment.getString("filename") == name)
            require(attachment.getLong("size") == File(file.parentFile, name).length())
        }
        require(seen == expected.keys)
    }

    private fun hashes(directory: File, checkCancelled: () -> Unit): MutableMap<String, String> {
        val result = linkedMapOf<String, String>()
        val seen = mutableSetOf<String>()
        var count = 0
        var total = 0L
        fun visit(current: File, prefix: String) {
            checkCancelled()
            require(!Files.isSymbolicLink(current.toPath())) { "Translation package contains a symbolic link" }
            if (current.isDirectory) {
                require(Files.isDirectory(current.toPath(), NOFOLLOW_LINKS))
                current.listFiles()?.sortedBy { it.name }?.forEach { child ->
                    visit(child, if (prefix.isEmpty()) child.name else "$prefix/${child.name}")
                } ?: error("Cannot read translation package directory")
                return
            }
            require(Files.isRegularFile(current.toPath(), NOFOLLOW_LINKS))
            val path = checkedPath(prefix)
            require(seen.add(path.lowercase(Locale.ROOT))) { "Duplicate translation package path" }
            count++
            require(count <= MAX_ENTRIES)
            val size = current.length()
            val perFileLimit = payloadLimit(path)
            require(size in 0..perFileLimit)
            if (size == 0L) require(path == CORRECTIONS)
            total += size
            require(total <= LIMIT)
            result[path] = digest(current, checkCancelled)
        }
        visit(directory, "")
        return result
    }

    private fun fingerprint(
        language: String,
        policy: String,
        readable: Set<String>,
        hashes: Map<String, String>,
    ): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update("$language\n$policy\n".toByteArray())
        readable.sorted().forEach { path -> digest.update("$path\t${hashes.getValue(path)}\n".toByteArray()) }
        return digest.digest().hex()
    }

    private fun packageIdentity(payload: Map<String, String>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        payload.toSortedMap().forEach { (path, hash) ->
            digest.update("$path\t$hash\n".toByteArray())
        }
        return digest.digest().hex()
    }

    private fun digest(file: File, checkCancelled: () -> Unit): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                checkCancelled()
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().hex()
    }

    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

    private fun copy(input: InputStream, output: OutputStream, max: Long, checkCancelled: () -> Unit): Long {
        val buffer = ByteArray(64 * 1024)
        var size = 0L
        while (true) {
            checkCancelled()
            val read = input.read(buffer)
            if (read < 0) return size
            size += read
            require(size <= max) { "Translation package exceeds the size limit" }
            output.write(buffer, 0, read)
        }
    }

    private fun checkedPath(path: String): String {
        require(path.length in 1..256 && !path.startsWith('/') && !path.contains('\\') && !path.contains(':'))
        require(path.split('/').all { segment.matches(it) && it != "." && it != ".." })
        return path
    }

    private fun JSONArray.strings(): List<String> = List(length()) { getString(it) }

    companion object {
        private const val LIMIT = 192L * 1024 * 1024
        private const val TABLE_LIMIT = 4L * 1024 * 1024
        private const val METADATA_LIMIT = 256L * 1024
        private const val CORRECTIONS_LIMIT = 16L * 1024 * 1024
        // Allow every two-digit policy bucket plus the manifest, model, dictionaries and notices.
        private const val MAX_ENTRIES = 256 + 32
        private const val MANIFEST = "manifest.json"
        private const val CORRECTIONS = "corrections/translations.jsonl"
        private val segment = Regex("[A-Za-z0-9._-]+")
        const val POLICY = "engine/offline.js"
        private const val PROFILES = "dictionaries/profiles.tsv"
        private val profileName = Regex("[a-z0-9_]{1,64}")
        private val modOwner = Regex("[A-Za-z0-9_.-]{1,128}")
        private val shardPath = Regex("""dictionaries/scope-[0-9a-f]{2}\.tsv""")

        private fun validWorkshopId(value: String): Boolean =
            value.length in 1..20 && value.first() != '0' && value.all { it in '0'..'9' } && value.toULongOrNull() != null

        // A fresh decoder reports malformed input instead of silently replacing bytes in verified data.
        private fun <T> File.useUtf8(read: (BufferedReader) -> T): T = try {
            InputStreamReader(inputStream(), Charsets.UTF_8.newDecoder()).buffered().use(read)
        } catch (failure: CharacterCodingException) {
            throw IllegalArgumentException("Invalid UTF-8 in translation package", failure)
        }

        private fun File.readRuleTable(
            maxRows: Int = 8192,
            accept: (String, String) -> Unit = { _, _ -> },
        ): Int = useUtf8 { reader ->
            val keys = mutableSetOf<String>()
            for (row in reader.lineSequence()) {
                val fields = row.split('\t', limit = 3)
                require(fields.size == 2 && fields.all { it.isNotBlank() && it.length <= 512 })
                require(keys.size < maxRows && keys.add(fields[0]))
                accept(fields[0], fields[1])
            }
            require(keys.isNotEmpty())
            keys.size
        }

    }
}
