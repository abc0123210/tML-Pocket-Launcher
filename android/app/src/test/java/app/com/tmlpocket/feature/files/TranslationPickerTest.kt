package app.com.tmlpocket.feature.files

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TranslationPickerTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun browsesFoldersAndSelectsOnlyOneAccessibleZip() {
        val folder = temp.newFolder("Download")
        val archive = temp.newFile("package.ZIP")
        temp.newFile("other.zip")
        temp.newFile("package.json")
        val picker = FileBrowserRepository(listOf(BrowserRoot("storage", "Internal", temp.root, true)))
        fun item(path: String) = JSONObject().put("root", "storage").put("path", path)
        fun select(vararg paths: String) = picker.selection("translation", JSONArray(paths.map(::item)))

        val request = item("").put("kind", "translation")
        val entries = picker.list(request).getJSONArray("entries")
        assertEquals(listOf(folder.name, "other.zip", archive.name),
            List(entries.length()) { entries.getJSONObject(it).getString("name") })
        assertEquals(1, picker.list(request.put("query", "PACKAGE")).getInt("total"))
        assertEquals(archive.canonicalFile, select(archive.name).single())
        assertThrows(IllegalArgumentException::class.java) { select(archive.name, "other.zip") }
        assertThrows(IllegalArgumentException::class.java) { select("package.json") }
        assertThrows(IllegalArgumentException::class.java) { select(folder.name) }
        assertThrows(IllegalArgumentException::class.java) { select("../package.zip") }
    }

    @Test
    fun correctionExchangePickerAcceptsJsonLinesOnly() {
        val jsonl = temp.newFile("corrections.JSONL")
        temp.newFile("corrections.csv")
        val picker = FileBrowserRepository(listOf(BrowserRoot("storage", "Internal", temp.root, true)))
        val request = JSONObject().put("root", "storage").put("path", "").put("kind", "translation-corrections")
        val entries = picker.list(request).getJSONArray("entries")
        assertEquals(listOf(jsonl.name), List(entries.length()) { entries.getJSONObject(it).getString("name") })
        assertEquals(jsonl.canonicalFile, picker.selection("translation-corrections", JSONArray().put(
            JSONObject().put("root", "storage").put("path", jsonl.name))).single())
        assertThrows(IllegalArgumentException::class.java) {
            picker.selection("translation-corrections", JSONArray().put(JSONObject().put("root", "storage").put("path", "corrections.csv")))
        }
    }
}
