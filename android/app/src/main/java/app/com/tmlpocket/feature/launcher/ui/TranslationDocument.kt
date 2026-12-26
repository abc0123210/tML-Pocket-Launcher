package app.com.tmlpocket.feature.launcher.ui

import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.saveable.Saver
import app.com.tmlpocket.feature.installation.domain.TranslationExportStore.Kind
import java.util.UUID

/** Only a new document can receive a private export. Imports use the library browser. */
internal enum class TranslationDocument(val kind: Kind, mime: String, private val prefix: String, private val extension: String) {
    PACK(Kind.PACK, "application/zip", "translation", "zip"),
    CORRECTIONS(Kind.CORRECTIONS, "application/jsonl", "translations", "jsonl"),
    BACKUP(Kind.BACKUP, "application/zip", "translation-parts", "zip");

    val contract = ActivityResultContracts.CreateDocument(mime)
    fun nameFor(language: String) = "$prefix-$language.$extension"
    fun matches(snapshotToken: String) = snapshotToken.endsWith(".${kind.suffix}")

    companion object {
        private val process = UUID.randomUUID().toString()
        val pickerState = Saver<String?, String>(
            save = { token -> token?.let { "$process:$it" } },
            restore = { saved -> saved.substringAfter(':').takeIf { saved.substringBefore(':') == process } },
        )
    }
}
