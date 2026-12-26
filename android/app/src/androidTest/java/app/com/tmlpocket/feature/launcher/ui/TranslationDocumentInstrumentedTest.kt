package app.com.tmlpocket.feature.launcher.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.com.tmlpocket.feature.installation.platform.TranslationFiles
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TranslationDocumentInstrumentedTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun createDocumentRoutesPackagesAndCorrectionsSeparatelyAndHonorsCancellation() {
        val uri = Uri.parse("content://example.documents/document/test")
        for (kind in TranslationDocument.entries) {
            val archive = kind != TranslationDocument.CORRECTIONS
            val name = when (kind) {
                TranslationDocument.PACK -> "translation-es.zip"
                TranslationDocument.CORRECTIONS -> "translations-es.jsonl"
                TranslationDocument.BACKUP -> "translation-parts-es.zip"
            }
            val intent = kind.contract.createIntent(context, kind.nameFor("es"))
            assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
            assertTrue(intent.hasCategory(Intent.CATEGORY_OPENABLE))
            assertEquals(if (archive) "application/zip" else "application/jsonl", intent.type)
            assertEquals(name, intent.getStringExtra(Intent.EXTRA_TITLE))
            val token = "pending.es.digest.${kind.kind.suffix}"
            assertEquals(listOf(kind), TranslationDocument.entries.filter { it.matches(token) })
            val result = Intent().setData(uri)
            assertNull(kind.contract.parseResult(Activity.RESULT_CANCELED, result))
            assertNull(kind.contract.parseResult(Activity.RESULT_OK, null))
            assertEquals(uri, kind.contract.parseResult(Activity.RESULT_OK, result))
        }
    }

    @Test fun rotationRetainsThePickerButAnOldProcessCannotReuseItsDestination() {
        val token = "pending.es.zip"
        val scope = androidx.compose.runtime.saveable.SaverScope { true }
        val saver = TranslationDocument.pickerState
        val saved = with(saver) { scope.save(token) }!!
        assertEquals(token, saver.restore(saved))
        assertNull(saver.restore("old-process:$token"))
    }

    @Test fun invalidDestinationsAreRejectedBeforeOpeningAStream() {
        val files = TranslationFiles(context)
        for (uri in listOf("file:///invalid", "content://example.invalid/not-a-document")) {
            assertThrows(IllegalArgumentException::class.java) { files.newDocument(Uri.parse(uri)) }
        }
    }
}
