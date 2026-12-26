package app.com.tmlpocket.feature.installation.domain

import java.io.File
import org.json.JSONObject

internal enum class StandardTermScope { GLOBAL, MOD, WORKSHOP }

internal enum class StandardTermKind { EXACT, PROTECT, TEMPLATE, REPLACE }

internal data class StandardTerm(
    val scope: StandardTermScope,
    val owner: String,
    val priority: Int,
    val source: String,
    val target: String,
    val kind: StandardTermKind,
)

internal data class TranslationPack(
    val directory: File,
    val language: String,
    val fingerprint: String,
    val policy: String,
    val manifest: JSONObject,
    val readable: Set<String>,
    val standardTerms: List<StandardTerm> = emptyList(),
) {
    /** Only the entry approved by the package validator may be loaded by the page. */
    fun workerConfig(): JSONObject = JSONObject()
        .put("language", language)
        .put("model", manifest.getJSONObject("model"))
        .put("policy", policy)
        .apply {
            if (policy == "pinned-js") {
                val entry = manifest.getJSONObject("policy").getString("entry")
                require(entry == TranslationExtensionStore.POLICY && entry in readable)
                put("policyEntry", entry)
            }
        }
}

internal data class TranslationModelSpec(
    val language: String,
    val version: String,
    val root: String,
    val weights: String,
    val shortlist: String,
    val vocabs: List<String>,
    val records: String,
) {
    val payload: Set<String> get() = setOf(weights, shortlist, records) + vocabs
}

internal object TranslationTrust {
    const val CHINESE_POLICY_SHA256 = "5ab6d506c9dff1107d4a2d42d27b5ef3b9803cc91f815757a2b859f4ae5b7a4a"

    /** APK-provided engine identity. It is deliberately independent from package contents. */
    const val ENGINE_FINGERPRINT = "bergamot-v1:launcher-engine-1"

    val chineseDictionaries = setOf(
        "dictionaries/terms.tsv", "dictionaries/mod-translation-zh.tsv", "dictionaries/workshop-translation-zh.tsv",
    )

    val models = listOf(
        TranslationModelSpec(
            language = "zh-Hans",
            version = "2.2",
            root = "models/Mozilla-v2.2/",
            weights = "models/Mozilla-v2.2/model.enzh.intgemm.alphas.bin",
            shortlist = "models/Mozilla-v2.2/lex.50.50.enzh.s2t.bin",
            vocabs = listOf(
                "models/Mozilla-v2.2/srcvocab.enzh.spm",
                "models/Mozilla-v2.2/trgvocab.enzh.spm",
            ),
            records = "models/Mozilla-v2.2/records.json",
        ),
        TranslationModelSpec(
            language = "ru",
            version = "2.1",
            root = "models/Mozilla-v2.1/",
            weights = "models/Mozilla-v2.1/model.enru.intgemm.alphas.bin",
            shortlist = "models/Mozilla-v2.1/lex.50.50.enru.s2t.bin",
            vocabs = listOf("models/Mozilla-v2.1/vocab.enru.spm"),
            records = "models/Mozilla-v2.1/records.json",
        ),
        TranslationModelSpec(
            language = "es",
            version = "2.1",
            root = "models/Mozilla-v2.1/",
            weights = "models/Mozilla-v2.1/model.enes.intgemm.alphas.bin",
            shortlist = "models/Mozilla-v2.1/lex.50.50.enes.s2t.bin",
            vocabs = listOf("models/Mozilla-v2.1/vocab.enes.spm"),
            records = "models/Mozilla-v2.1/records.json",
        ),
        TranslationModelSpec(
            language = "pt",
            version = "2.1",
            root = "models/Mozilla-v2.1/",
            weights = "models/Mozilla-v2.1/model.enpt.intgemm.alphas.bin",
            shortlist = "models/Mozilla-v2.1/lex.50.50.enpt.s2t.bin",
            vocabs = listOf("models/Mozilla-v2.1/vocab.enpt.spm"),
            records = "models/Mozilla-v2.1/records.json",
        ),
    ).associateBy { it.language }

    val modelPins = mapOf(
        "zh-Hans" to mapOf(
            "models/Mozilla-v2.2/model.enzh.intgemm.alphas.bin" to "4e5accc141373565ddc8fa1565bceaa8d0c3482a82cab8131c719ebcc6c2157c",
            "models/Mozilla-v2.2/lex.50.50.enzh.s2t.bin" to "4a5e5827788060f1d718a8132b69440929387514a045796e9b77f935db68c055",
            "models/Mozilla-v2.2/srcvocab.enzh.spm" to "bd9b65504acc6d9726dd281f7defc2adb7c2c22d0688fe2f84697de25197c8c5",
            "models/Mozilla-v2.2/trgvocab.enzh.spm" to "aded6993c36e440284d11cec3f6b8aef9c0e43188a772d80be342a713adf223d",
        ),
        "ru" to mapOf(
            "models/Mozilla-v2.1/model.enru.intgemm.alphas.bin" to "184cb5cda528eeefc0f75f5d0035d787b71d74af135e3c5608d01ae02ecfb920",
            "models/Mozilla-v2.1/lex.50.50.enru.s2t.bin" to "4d91839726b960e70b6d05c53d0cffd16262832b1c0e1ea99d66f412dcc6a239",
            "models/Mozilla-v2.1/vocab.enru.spm" to "56ee63e14e8cb926c394242adc3ed7cc602644c3d33058cff2ce2959d52a6258",
        ),
        "es" to mapOf(
            "models/Mozilla-v2.1/model.enes.intgemm.alphas.bin" to "3b1c399511c01c84c36fae5c0524df44096288efdc8236e182b5c97d7ad2244c",
            "models/Mozilla-v2.1/lex.50.50.enes.s2t.bin" to "7d51237c0a07027dcd61643cfbbb0f8c48597d19907ef53d2cae9d6bec2cf25c",
            "models/Mozilla-v2.1/vocab.enes.spm" to "5ae254fa9b15aa182e70fd2a6186b1333c63a29a48043a9224c6aa4fcac058ad",
        ),
        "pt" to mapOf(
            "models/Mozilla-v2.1/model.enpt.intgemm.alphas.bin" to "07892fd2544ee79dcb643615d8f2debb9793fae16842e87c328e27a3dd26a770",
            "models/Mozilla-v2.1/lex.50.50.enpt.s2t.bin" to "ccb4c31c9e1899d77a200e71a86958e6ef6c8649627d0bbf3f873b57d9f236bd",
            "models/Mozilla-v2.1/vocab.enpt.spm" to "d9f46182823d5bbc84201252b2dfcac28f63e561f0ec827ed858f241864c9def",
        ),
    )
}
