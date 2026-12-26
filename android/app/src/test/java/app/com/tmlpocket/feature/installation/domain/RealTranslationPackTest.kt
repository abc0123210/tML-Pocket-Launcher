package app.com.tmlpocket.feature.installation.domain

import java.io.File
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Optional local gate. Never put the model files in the source tree. */
class RealTranslationPackTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun realPackagesRoundTripAcrossPrivateRoots() {
        val path = System.getenv("TML_TRANSLATION_FIXTURES")
        assumeTrue(!path.isNullOrBlank())
        val directory = File(requireNotNull(path))
        val store = TranslationExtensionStore(temp.newFolder())
        val entry = TranslationExtensionStore.POLICY
        for (code in listOf("zh-Hans", "es", "ru", "pt")) {
            val input = File(directory, "$code.zip")
            val pack = input.inputStream().use { store.prepare(it) }
            assertEquals(code, pack.language)
            assertEquals(code == "zh-Hans", entry in pack.readable)
            val config = pack.workerConfig()
            assertEquals(code, config.getString("language"))
            assertEquals(pack.policy, config.getString("policy"))
            assertEquals(if (code == "zh-Hans") entry else "", config.optString("policyEntry"))
            assertEquals(if (code == "zh-Hans") 2 else 1, config.getJSONObject("model").getJSONArray("vocabs").length())
            assertEquals(if (code == "zh-Hans") "pinned-js" else "standard", pack.policy)
            if (code == "zh-Hans") {
                val index = File(pack.directory, pack.manifest.getString("profiles"))
                val owners = index.useLines { rows -> rows.count { it.startsWith("bucket:") } }
                assertTrue(owners > 0)
                assertEquals(owners, pack.manifest.getInt("scopeCount"))
            }
            val outgoing = File(temp.newFolder(), "$code.zip")
            val snapshot = temp.newFile().apply {
                writeText("""{"language":"$code","mode":"segment","scene":"global","source":"A","target":"B"}""" + "\n")
            }
            store.export(pack, snapshot, outgoing)
            val recipient = TranslationExtensionStore(temp.newFolder())
            val restored = outgoing.inputStream().use { recipient.prepare(it) }
            assertEquals(pack.fingerprint, restored.fingerprint)
            assertEquals(snapshot.readText(), File(restored.directory, "corrections/translations.jsonl").readText())
            if (System.getenv("TML_TEST_INFERENCE") == "1") {
                val runner = File("../../scripts/checks/translation-runtime.cjs").canonicalFile
                val process = ProcessBuilder("node", runner.path, pack.directory.path, restored.directory.path)
                    .inheritIO().start()
                try {
                    assertTrue("$code timed out", process.waitFor(120, java.util.concurrent.TimeUnit.SECONDS))
                    assertEquals("$code runtime check", 0, process.exitValue())
                } finally {
                    if (process.isAlive) process.destroyForcibly()
                }
            }
            if (code == "zh-Hans") {
                assertArrayEquals(File(pack.directory, entry).readBytes(), File(restored.directory, entry).readBytes())
                System.getenv("TML_TEST_EXPORT")?.let { outgoing.copyTo(File(it), overwrite = true) }
            }
        }
    }
}
