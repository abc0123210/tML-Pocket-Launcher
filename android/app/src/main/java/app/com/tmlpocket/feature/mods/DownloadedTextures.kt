package app.com.tmlpocket.feature.mods

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.zip.ZipFile
import org.json.JSONArray
import org.json.JSONObject

/** Manages Terraria resource pack files in one instance. The game controls pack selection and order. */
internal class DownloadedTextures(private val userData: File) {
    private fun directory(archived: Boolean): File {
        val dir = File(userData, if (archived) "ResourcePacks.inactive" else "ResourcePacks")
        require(!Files.isSymbolicLink(dir.toPath())) { "The resource pack folder is a symbolic link." }
        return dir
    }

    private fun candidate(file: File): Boolean = !file.name.startsWith('.') &&
        !Files.isSymbolicLink(file.toPath()) && if (file.isDirectory) {
            Files.isRegularFile(File(file, "pack.json").toPath(), NOFOLLOW_LINKS)
        } else file.isFile && file.extension.equals("zip", true)

    private fun metadata(file: File): JSONObject {
        val bytes = if (file.isDirectory) {
            val manifest = File(file, "pack.json")
            require(manifest.length() in 1..131072L)
            manifest.readBytes()
        } else ZipFile(file).use { zip ->
            val entry = requireNotNull(zip.getEntry("pack.json"))
            require(entry.size in 1..131072L)
            val out = ByteArray(entry.size.toInt())
            java.io.DataInputStream(zip.getInputStream(entry)).use { it.readFully(out) }
            out
        }
        return JSONObject(bytes.toString(Charsets.UTF_8).removePrefix("\uFEFF"))
    }

    private fun thumbnail(file: File): String? {
        val bytes = if (file.isDirectory) {
            val icon = File(file, "icon.png")
            if (!Files.isRegularFile(icon.toPath(), NOFOLLOW_LINKS) || icon.length() !in 1..2097152L) return null
            icon.readBytes()
        } else ZipFile(file).use { zip ->
            val icon = zip.getEntry("icon.png") ?: return null
            if (icon.size !in 1..2097152L) return null
            ByteArray(icon.size.toInt()).also { data -> java.io.DataInputStream(zip.getInputStream(icon)).use { it.readFully(data) } }
        }
        val options = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        if (options.outWidth <= 0 || options.outHeight <= 0) return null
        options.inJustDecodeBounds = false
        while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize.coerceAtLeast(1) > 96) {
            options.inSampleSize = options.inSampleSize.coerceAtLeast(1) * 2
        }
        val bitmap = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
        return try {
            val out = java.io.ByteArrayOutputStream()
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
            "data:image/png;base64," + android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP)
        } finally { bitmap.recycle() }
    }

    private fun diskSize(file: File): Long {
        if (!file.isDirectory) return file.length()
        return Files.walk(file.toPath()).use { paths ->
            paths.filter { Files.isRegularFile(it, NOFOLLOW_LINKS) }.mapToLong { Files.size(it) }.sum()
        }
    }

    fun list(): JSONArray {
        val result = JSONArray()
        for (archived in listOf(false, true)) {
            val directory = directory(archived)
            if (!directory.exists()) continue
            val entries = checkNotNull(directory.listFiles()) { "Could not read the resource pack folder." }
            for (file in entries.filter(::candidate).sortedBy { it.name.lowercase() }) {
                val info = runCatching { metadata(file) }.getOrNull()
                val version = info?.optJSONObject("Version")
                result.put(JSONObject().put("file", file.name).put("archived", archived)
                    .put("workshopId", WorkshopContentInstaller.installedResourceId(file).orEmpty())
                    .put("title", info?.optString("Name").orEmpty().ifBlank { file.name })
                    .put("author", info?.optString("Author").orEmpty())
                    .put("icon", runCatching { thumbnail(file) }.getOrNull().orEmpty())
                    .put("size", runCatching { diskSize(file) }.getOrNull() ?: JSONObject.NULL)
                    .put("description", info?.optString("Description").orEmpty())
                    .put("version", version?.let { "${it.optInt("major")}.${it.optInt("minor")}" }.orEmpty())
                    .put("valid", info != null))
            }
        }
        return result
    }

    fun importZip(input: File) {
        val info = ZipFile(input).use { zip ->
            require(zip.size() in 1..100000) { "Invalid number of entries in the resource pack." }
            var total = 0L
            for (entry in zip.entries()) {
                val path = entry.name.replace('\\', '/')
                require(!path.startsWith('/') && path.split('/').none { it == ".." || it.contains(':') }) { "Invalid path in the resource pack." }
                require(entry.size in 0..(1024L * 1024 * 1024 - total)) { "The resource pack exceeds the size limit." }
                total += entry.size
            }
            val entry = requireNotNull(zip.getEntry("pack.json")) { "The ZIP is missing pack.json at its root." }
            require(entry.size in 1..131072L) { "Invalid resource pack manifest size." }
            val data = ByteArray(entry.size.toInt())
            java.io.DataInputStream(zip.getInputStream(entry)).use { it.readFully(data) }
            JSONObject(data.toString(Charsets.UTF_8).removePrefix("\uFEFF"))
        }
        val title = info.optString("Name").trim().filter { it.isLetterOrDigit() || it in " -_" }.take(64).ifBlank { "Texture pack" }
        val dir = directory(false)
        Files.createDirectories(dir.toPath())
        val target = File(dir, "$title.zip")
        require(!target.exists()) { "A resource pack with this name already exists." }
        val temp = File.createTempFile(".import-", ".tmp", dir)
        try {
            input.copyTo(temp, overwrite = true)
            Files.move(temp.toPath(), target.toPath())
        } finally { temp.delete() }
    }

    fun manage(name: String, archived: Boolean, action: String): Boolean {
        require(name.isNotEmpty() && name.none { it == '/' || it == '\\' || it == '\u0000' } && !name.startsWith('.')) { "Invalid resource pack file name." }
        val root = directory(archived)
        val source = File(root, name)
        require(source.canonicalFile.parentFile == root.canonicalFile && candidate(source)) { "Resource pack not found. Refresh the list." }
        when (action) {
            "archive", "restore" -> {
                require((action == "restore") == archived) { "The resource pack status has changed." }
                val destination = directory(!archived)
                Files.createDirectories(destination.toPath())
                val target = File(destination, name)
                require(!Files.exists(target.toPath(), NOFOLLOW_LINKS)) { "The destination folder already contains a resource pack with this name." }
                Files.move(source.toPath(), target.toPath())
            }
            "delete" -> Files.walkFileTree(source.toPath(), object : java.nio.file.SimpleFileVisitor<java.nio.file.Path>() {
                override fun visitFile(file: java.nio.file.Path, attrs: java.nio.file.attribute.BasicFileAttributes): java.nio.file.FileVisitResult {
                    Files.delete(file)
                    return java.nio.file.FileVisitResult.CONTINUE
                }
                override fun postVisitDirectory(dir: java.nio.file.Path, exc: java.io.IOException?): java.nio.file.FileVisitResult {
                    if (exc != null) throw exc
                    Files.delete(dir)
                    return java.nio.file.FileVisitResult.CONTINUE
                }
            })
            else -> throw IllegalArgumentException("Unsupported resource pack action.")
        }
        return true
    }
}
