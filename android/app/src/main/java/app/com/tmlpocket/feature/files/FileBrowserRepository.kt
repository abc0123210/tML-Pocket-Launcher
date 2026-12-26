package app.com.tmlpocket.feature.files

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/** Browses only explicitly supplied public roots; never exposes launcher-internal storage. */
internal class FileBrowserRepository(private val roots: List<BrowserRoot>) {
    fun roots(): JSONArray =
        JSONArray(
            roots.map {
                JSONObject()
                    .put("id", it.id)
                    .put("label", it.label)
                    .put("path", it.directory.absolutePath)
            }
        )

    fun resolve(rootId: String, path: String, directory: Boolean = false): File {
        val root = roots.singleOrNull { it.id == rootId } ?: error("Storage location is unavailable. Check file access permissions.")
        require(
            path.length <= 4096 &&
                !path.startsWith('/') &&
                !path.contains('\\') &&
                !path.contains(':') &&
                !path.contains('\u0000')
        ) {
            "Invalid file path"
        }
        val parts = if (path.isEmpty()) emptyList() else path.split('/')
        require(parts.none { it.isEmpty() || it == "." || it == ".." }) { "File path must stay within the storage location" }
        if (root.shared && parts.firstOrNull().equals("Android", true)) {
            require(
                parts.size < 2 ||
                    parts[1].lowercase(Locale.ROOT) !in setOf("data", "obb", "sandbox")
            ) {
                "Android restricts access to this folder. Move the file to Download or Documents."
            }
        }
        val base = root.directory.canonicalFile
        var target = base
        for (part in parts) {
            target = File(target, part)
            require(!Files.isSymbolicLink(target.toPath())) { "Symbolic links are unsupported" }
        }
        require(target.canonicalFile.toPath().startsWith(base.toPath())) { "File path must stay within the storage location" }
        require(if (directory) target.isDirectory else target.isFile) { "File or folder is missing. Refresh and try again." }
        require(target.canRead()) { "Read access denied" }
        return target
    }

    fun exportDirectory(root: String, path: String): File = resolve(root, path, true).also {
        require(it.canWrite()) { "Write permission denied" }
    }

    fun list(params: JSONObject): JSONObject {
        val root = params.getString("root")
        val path = params.optString("path")
        val kind = params.getString("kind")
        extensions(kind)
        val query = params.optString("query").take(200).lowercase(Locale.ROOT)
        val directory = resolve(root, path, true)
        val candidates = directory.listFiles() ?: error("Could not read the folder. Check storage permissions.")
        val sort = params.optString("sort", "name")
        val comparator =
            when (sort) {
                "modified" -> compareByDescending<File> { it.lastModified() }
                "size" -> compareByDescending<File> { if (it.isFile) it.length() else 0 }
                else -> compareBy { it.name.lowercase(Locale.ROOT) }
            }
        val entries =
            candidates
                .asSequence()
                .filter {
                    !it.name.startsWith('.') &&
                        it.name.lowercase(Locale.ROOT).contains(query) &&
                        !Files.isSymbolicLink(it.toPath()) &&
                        (it.isDirectory || accepts(kind, it)) &&
                        runCatching {
                                resolve(
                                    root,
                                    listOf(path, it.name)
                                        .filter(String::isNotEmpty)
                                        .joinToString("/"),
                                    it.isDirectory,
                                )
                            }
                            .isSuccess
                }
                .sortedWith(
                    compareByDescending<File> { it.isDirectory }.then(comparator).thenBy { it.name }
                )
                .toList()
        val offset = params.optInt("offset").coerceAtLeast(0)
        return JSONObject()
            .put("root", root)
            .put("path", path)
            .put("total", entries.size)
            .put(
                "entries",
                JSONArray(
                    entries.drop(offset).take(100).map {
                        JSONObject()
                            .put("name", it.name)
                            .put(
                                "path",
                                listOf(path, it.name).filter(String::isNotEmpty).joinToString("/"),
                            )
                            .put("directory", it.isDirectory)
                            .put("selectable", kind != "backup-import" || !it.isDirectory ||
                                path.isNotEmpty() || !it.name.equals("Android", true) || roots.none { r -> r.id == root && r.shared })
                            .put("size", if (it.isFile) it.length() else 0)
                            .put("modified", it.lastModified())
                    }
                ),
            )
            .put("hasMore", offset.toLong() + 100 < entries.size)
    }

    fun selection(kind: String, selected: JSONArray): List<File> {
        val saveImport = kind == "backup-import"
        val limit = if (saveImport || kind == "mod") 100 else 1
        require(selected.length() in 1..limit) { "Select 1 to $limit items" }
        return (0 until selected.length())
            .map {
                val value = selected.getJSONObject(it)
                val root = value.getString("root")
                val path = value.getString("path")
                val directory = saveImport && value.optBoolean("directory", false)
                if (directory) {
                    require(path.isNotEmpty()) { "Select a save folder" }
                    require(!(roots.any { it.id == root && it.shared } && path.equals("Android", true))) {
                        "Android restricts access to this folder. Move the file to Download or Documents."
                    }
                }
                resolve(root, path, directory).also { file ->
                    require(directory || accepts(kind, file)) { "Unsupported file format: ${file.name}" }
                }
            }
            .also {
                require(it.map(File::getCanonicalPath).distinct().size == it.size) { "Select each file once" }
            }
    }

    fun export(root: String, path: String, name: String, text: String): JSONObject {
        require(text.toByteArray(Charsets.UTF_8).size <= 200_000) { "Export contents are too large" }
        require(
            name.length in 1..128 &&
                name.endsWith(".json", true) &&
                !name.startsWith('.') &&
                name.none { it.code < 32 || it in "\\/:*?\"<>|" } &&
                !name.endsWith(' ')
        ) {
            "Enter a valid JSON filename"
        }
        val directory = resolve(root, path, true)
        val destination = File(directory, name)
        require(!destination.exists()) { "A file with this name already exists. Choose a different name." }
        // CREATE_NEW prevents a race from overwriting an existing file or following a link.
        Files.newOutputStream(
                destination.toPath(),
                StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE,
            )
            .use {
                try {
                    it.write(text.toByteArray(Charsets.UTF_8))
                } catch (failure: Exception) {
                    destination.delete()
                    throw failure
                }
            }
        return JSONObject().put("name", name).put("path", destination.absolutePath)
    }

    companion object {
        fun extensions(kind: String): Set<String> =
            when (kind) {
                "terraria",
                "terraria-steam",
                "texture",
                "translation",
                "vulkan-driver",
                "backup-export",
                "tml" -> setOf("zip")
                "translation-corrections" -> setOf("jsonl", "json")
                "control-layout-folder" -> emptySet()
                "control-layout" -> setOf("zip", "ralpack", "json")
                "terraria-gog" -> setOf("sh")
                "backup-import" -> emptySet() // Archive contents determine validity, including renamed ZIPs.
                "mod" -> setOf("tmod")
                "patch" -> setOf("json", "cs", "tmlpatch")
                "pack",
                "export" -> setOf("json")
                "image" -> setOf("png", "jpg", "jpeg", "webp")
                else -> error("Unsupported file type")
            }

        private fun accepts(kind: String, file: File) =
            if (kind == "backup-import") file.isFile else file.extension.lowercase(Locale.ROOT) in extensions(kind)
    }
}

internal data class BrowserRoot(
    val id: String,
    val label: String,
    val directory: File,
    val shared: Boolean = false,
)
