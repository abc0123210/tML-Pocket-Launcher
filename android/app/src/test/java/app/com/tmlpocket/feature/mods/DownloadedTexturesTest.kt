package app.com.tmlpocket.feature.mods

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DownloadedTexturesTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun workshopTitlesKeepDistinctIdsAcrossDirectoriesArchivesAndLooseFiles() {
        val root = temp.newFolder()
        val active = File(root, "ResourcePacks").apply { mkdir() }
        val inactive = File(root, "ResourcePacks.inactive").apply { mkdir() }
        val metadata = """{"Name":"Shared title"}"""
        for (name in listOf("Local", "One [42]")) {
            File(File(active, name).apply { mkdir() }, "pack.json").writeText(metadata)
        }
        ZipOutputStream(File(inactive, "Two [43].zip").outputStream()).use {
            it.putNextEntry(ZipEntry("pack.json"))
            it.write(metadata.toByteArray())
            it.closeEntry()
        }
        val rows = DownloadedTextures(root).list()
        assertEquals(listOf("", "42", "43"), (0 until rows.length()).map { rows.getJSONObject(it).getString("workshopId") })
        assertEquals(setOf("42", "43"), WorkshopContentInstaller.installedResourceIds(root, false))
    }
}
