package app.com.tmlpocket.feature.installation.platform

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.system.Os
import android.system.OsConstants
import app.com.tmlpocket.feature.installation.domain.TranslationExportStore
import app.com.tmlpocket.feature.installation.domain.TranslationImportJournal
import java.io.File
import java.io.InputStream
import java.io.OutputStream

internal class TranslationFiles(private val context: Context) {
    val root = File(context.filesDir, "mod-translation")
    val imports = TranslationImportJournal(root, ::sync)
    val exports = TranslationExportStore(root, ::sync)
    val generations = imports.generations
    val temporary = File(root, "operations")

    fun initialize() {
        check(generations.mkdirs() || generations.isDirectory)
        if (temporary.exists()) check(temporary.deleteRecursively())
        check(temporary.mkdir())
        val database = context.getDatabasePath("translation-memory.db")
        val backup = File(root, "before-upgrade")
        if (database.isFile && !backup.exists()) {
            val staging = File(temporary, "backup")
            check(staging.mkdir())
            for (suffix in listOf("", "-wal", "-journal")) {
                val file = File(database.path + suffix)
                if (file.isFile) file.copyTo(File(staging, file.name))
            }
            publish(staging, backup)
        }
    }

    private fun publish(source: File, destination: File) {
        check(!destination.exists() && source.isDirectory)
        source.walkBottomUp().forEach(::sync)
        check(source.renameTo(destination))
        sync(destination.parentFile!!)
    }

    private fun sync(file: File) {
        val fd = Os.open(file.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW, 0)
        try { Os.fsync(fd) } finally { Os.close(fd) }
    }

    /** Only used with a URI returned by ACTION_CREATE_DOCUMENT, never an arbitrary existing file. */
    fun newDocument(uri: Uri): TranslationExportStore.NewDocument {
        require(uri.scheme == "content" && DocumentsContract.isDocumentUri(context, uri))
        val resolver = context.contentResolver
        return object : TranslationExportStore.NewDocument {
            override fun read() = checkNotNull(resolver.openInputStream(uri))
            override fun write() = checkNotNull(resolver.openOutputStream(uri, "wt"))
            override fun delete() = DocumentsContract.deleteDocument(resolver, uri)
        }
    }

    fun copy(input: InputStream, output: OutputStream, limit: Long, cancelled: () -> Unit): Long {
        var size = 0L
        val buffer = ByteArray(65536)
        while (true) {
            cancelled()
            val n = input.read(buffer)
            if (n < 0) return size
            size += n
            require(size <= limit)
            output.write(buffer, 0, n)
        }
    }
}
