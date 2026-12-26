package app.com.tmlpocket.feature.mods

import java.io.File
import java.nio.file.Files
import java.util.UUID
import java.util.zip.ZipFile
import org.json.JSONObject

internal class WorkshopContentInstaller(
    private val userData: File,
    private val mods: () -> ModRepository,
    private val importWorld: (title: String, id: String, world: File, sidecar: File?) -> Unit,
) {
    fun install(appId: Int, id: String, title: String, payload: File, loaderVersion: String? = null,
                expectedMod: String? = null, expectedVersion: String? = null, minimumVersion: String? = null,
                localRevision: JSONObject? = null): String? {
        require(id.matches(Regex("[0-9]{1,20}"))) { "Invalid Workshop item ID." }
        require(payload.isFile && payload.length() in 1..MAX_ARCHIVE_SIZE) { "The Workshop download is empty or too large." }
        require(localRevision == null || (appId == TML_APP_ID && !expectedMod.isNullOrBlank() &&
            !expectedVersion.isNullOrBlank() && minimumVersion == null)) { "Invalid local mod update request" }
        return when (appId) {
            TML_APP_ID -> installMod(id, payload, loaderVersion, expectedMod, expectedVersion, minimumVersion, localRevision)
            TERRARIA_APP_ID -> {
                installTerraria(id, title, payload)
                null
            }
            else -> throw IllegalArgumentException("This Steam Workshop app is unsupported.")
        }
    }

    private fun installMod(id: String, payload: File, loaderVersion: String?, expectedMod: String?, expectedVersion: String?, minimumVersion: String?, localRevision: JSONObject?): String {
        val packageStage = File(userData, ".workshop-mod-${UUID.randomUUID()}")
        try {
            val modFile = if (isZip(payload)) {
                extract(payload, packageStage)
                selectMod(packageStage, loaderVersion, expectedVersion, minimumVersion)
            } else payload
            val staged = File(userData, ".workshop-import-${UUID.randomUUID()}.tmp")
            try {
                Files.copy(modFile.toPath(), staged.toPath())
                return mods().installWorkshopFile(
                    staged,
                    id,
                    update = expectedVersion != null,
                    localRevision = localRevision,
                ) { metadata ->
                    if (expectedMod != null) {
                        require(metadata.name == expectedMod && (expectedVersion == null || metadata.version == expectedVersion)) { "The downloaded mod does not match the request." }
                        require(minimumVersion == null || ModRepository.versionAtLeast(metadata.version, minimumVersion)) { "The Workshop mod version is older than the required dependency." }
                    }
                    require(
                        if (expectedVersion != null) sameLoaderBranch(metadata.loaderVersion, loaderVersion)
                        else loaderVersion == null || versionKey(metadata.loaderVersion) <= versionKey(loaderVersion)
                    ) { "The mod is incompatible with the current tModLoader version." }
                }
            } finally {
                staged.delete()
            }
        } finally {
            packageStage.deleteRecursively()
        }
    }

    private fun selectMod(directory: File, loaderVersion: String?, expectedVersion: String?, minimumVersion: String?): File {
        val candidates = directory.walkTopDown()
            .filter { it.isFile && it.extension.equals("tmod", true) }
            .mapNotNull { file -> runCatching { TmodReader.read(file) to file }.getOrNull() }
            .toList()
        require(candidates.isNotEmpty()) { "The Workshop item contains no readable mods." }
        require(candidates.map { it.first.name }.distinct().size == 1) { "The Workshop item contains multiple different mods." }
        val ordered = candidates.sortedByDescending { versionKey(it.first.loaderVersion) }
        val active = loaderVersion?.let(::versionKey)
        if (minimumVersion != null) {
            return ordered.firstOrNull { ModRepository.versionAtLeast(it.first.version, minimumVersion) &&
                (active == null || versionKey(it.first.loaderVersion) <= active) }?.second
                ?: error("The Workshop package has no compatible version that meets the dependency requirements.")
        }
        if (expectedVersion != null) {
            return ordered.firstOrNull { it.first.version == expectedVersion &&
                sameLoaderBranch(it.first.loaderVersion, loaderVersion) }?.second
                ?: error("The Workshop package has no matching version. Check for updates again.")
        }
        if (active == null) return ordered.first().second
        return ordered.firstOrNull { versionKey(it.first.loaderVersion) <= active }?.second
            ?: error("No Workshop version matches this tModLoader release")
    }

    private fun sameLoaderBranch(candidate: String, active: String?): Boolean {
        fun parsed(value: String?): Long? {
            val numeric = value?.trim()?.removePrefix("tModLoader ")?.removePrefix("v") ?: return null
            if (!numeric.matches(Regex("[0-9]{1,4}(?:\\.[0-9]{1,4}){1,3}"))) return null
            return versionKey(numeric)
        }
        fun stream(v: Long) = when {
            v < versionKey("0.12") -> 1
            v < versionKey("2022.10") -> 2
            v < versionKey("2023.3.85") -> 0
            else -> 3
        }
        val built = parsed(candidate) ?: return false
        val target = parsed(active) ?: return false
        return stream(target) != 0 && stream(built) == stream(target) && built <= target
    }

    private fun versionKey(value: String): Long =
        value.removePrefix("v").split('.').let { parts ->
            (0..3).fold(0L) { version, index ->
                version * 10_000 + (parts.getOrNull(index)?.toIntOrNull()?.coerceIn(0, 9_999) ?: 0)
            }
        }

    private fun installTerraria(id: String, title: String, payload: File) {
        val staging = File(userData, ".workshop-stage-${UUID.randomUUID()}")
        try {
            if (isZip(payload)) {
                extract(payload, staging)
            } else {
                check(staging.mkdirs()) { "Could not create the Workshop staging directory." }
                val targetName = payload.name.takeIf { it.matches(Regex("[A-Za-z0-9 _.-]{1,180}\\.(wld|twld)", RegexOption.IGNORE_CASE)) }
                    ?: "world.wld"
                Files.copy(payload.toPath(), File(staging, targetName).toPath())
            }

            val manifest = File(staging, "workshop.json")
            require(manifest.isFile && manifest.length() <= 64 * 1024) { "The Workshop item is missing a valid workshop.json type manifest." }
            val contentType = JSONObject(manifest.readText(Charsets.UTF_8)).optString("ContentType")
            when (contentType) {
                "World" -> {
                    val entries = staging.listFiles().orEmpty()
                    val world = entries.singleOrNull { it.isFile && it.extension.equals("wld", true) }
                        ?: throw IllegalArgumentException("World items must contain exactly one .wld file.")
                    val companions = entries.filter { it.extension.equals("twld", true) }
                    val sidecar = companions.singleOrNull()
                    require(companions.isEmpty() || (sidecar != null && sidecar.isFile &&
                        sidecar.nameWithoutExtension.equals(world.nameWithoutExtension, true))) { "Mod data does not match the Workshop world." }
                    importWorld(safeName(title), id, world, sidecar)
                }
                "ResourcePack" -> {
                    require(File(staging, "pack.json").isFile) { "The resource pack is missing pack.json." }
                    val root = File(userData, "ResourcePacks")
                    ensureSafeDirectory(root)
                    commit(staging, File(root, "${safeName(title)} [$id]"))
                }
                else -> throw IllegalArgumentException("Unsupported Terraria Workshop content type: $contentType")
            }
        } finally {
            staging.deleteRecursively()
        }
    }

    private fun isZip(file: File): Boolean = file.inputStream().use { input ->
        input.read() == 0x50 && input.read() == 0x4b
    }

    private fun extract(archive: File, destination: File) {
        check(destination.mkdirs()) { "Could not create the Workshop staging directory." }
        val canonicalRoot = destination.canonicalFile
        var total = 0L
        val seen = mutableSetOf<String>()
        ZipFile(archive).use { zip ->
            require(zip.size() in 1..MAX_ENTRIES) { "Invalid number of entries in the Workshop archive." }
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                val normalized = entry.name.replace('\\', '/')
                require(!normalized.startsWith('/') && !Regex("^[A-Za-z]:").containsMatchIn(normalized)) { "The Workshop archive contains an absolute path." }
                val pieces = normalized.split('/').filter { it.isNotEmpty() }
                require(pieces.isNotEmpty() && pieces.none { it == "." || it == ".." || '\u0000' in it }) {
                    "The Workshop archive contains an unsafe path."
                }
                val relative = pieces.joinToString("/")
                require(seen.add(relative.lowercase())) { "The Workshop archive contains a duplicate path." }
                val target = File(destination, relative).canonicalFile
                require(target.toPath().startsWith(canonicalRoot.toPath())) { "A Workshop archive path is outside the destination folder." }
                if (entry.isDirectory) {
                    check(target.isDirectory || target.mkdirs()) { "Could not create the Workshop directory." }
                    continue
                }
                val size = entry.size
                require(size in 0..MAX_ARCHIVE_SIZE && total + size <= MAX_ARCHIVE_SIZE) { "The extracted Workshop archive exceeds the size limit." }
                check(target.parentFile?.isDirectory == true || target.parentFile?.mkdirs() == true) { "Could not create the Workshop directory." }
                var written = 0L
                zip.getInputStream(entry).use { input ->
                    target.outputStream().use { output ->
                        val buffer = ByteArray(32 * 1024)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            written += count
                            total += count
                            require(total <= MAX_ARCHIVE_SIZE && written <= MAX_ARCHIVE_SIZE) { "The extracted Workshop archive exceeds the size limit." }
                            output.write(buffer, 0, count)
                        }
                    }
                }
                require(size < 0 || written == size) { "Workshop archive file length mismatch." }
            }
        }
        val roots = destination.listFiles().orEmpty()
        if (roots.size == 1 && roots.single().isDirectory) {
            val nested = roots.single()
            nested.listFiles().orEmpty().forEach { child ->
                Files.move(child.toPath(), File(destination, child.name).toPath())
            }
            nested.delete()
        }
    }

    private fun ensureSafeDirectory(directory: File) {
        require(!Files.isSymbolicLink(directory.toPath())) { "The installation directory cannot be a symbolic link." }
        check(directory.isDirectory || directory.mkdirs()) { "Could not create the installation directory." }
    }

    private fun commit(staging: File, target: File) {
        require(!Files.isSymbolicLink(target.toPath())) { "The installation destination cannot be a symbolic link." }
        val incoming = File(target.parentFile, ".${target.name}.incoming-${UUID.randomUUID()}")
        val backup = File(target.parentFile, ".${target.name}.backup-${UUID.randomUUID()}")
        try {
            check(staging.renameTo(incoming) || copyTree(staging, incoming)) { "Could not prepare the Workshop installation files." }
            if (target.exists()) check(target.renameTo(backup)) { "Could not back up the installed Workshop content." }
            if (!incoming.renameTo(target)) {
                if (backup.exists()) backup.renameTo(target)
                throw IllegalStateException("Could not finish installing Workshop content.")
            }
            backup.deleteRecursively()
        } finally {
            incoming.deleteRecursively()
            if (backup.exists() && !target.exists()) backup.renameTo(target)
        }
    }

    private fun copyTree(source: File, destination: File): Boolean {
        if (source.isDirectory) {
            if (!destination.mkdirs() && !destination.isDirectory) return false
            return source.listFiles().orEmpty().all { copyTree(it, File(destination, it.name)) }
        }
        return runCatching { Files.copy(source.toPath(), destination.toPath()); true }.getOrDefault(false)
    }

    private fun safeName(value: String): String = value
        .replace(Regex("[\\x00-\\x1f<>:\"/\\\\|?*]"), "_")
        .trim().trim('.').take(100).ifBlank { "Workshop Item" }

    companion object {
        const val TERRARIA_APP_ID = 105600
        const val TML_APP_ID = 1281930
        private val installedIdSuffix = Regex(""" \[([1-9][0-9]{0,19})]$""")

        internal fun installedResourceId(entry: File, worlds: Boolean = false): String? {
            val name = if (worlds || entry.extension.equals("zip", true)) entry.nameWithoutExtension else entry.name
            return installedIdSuffix.find(name)?.groupValues?.get(1)
        }

        internal fun installedResourceIds(userData: File, worlds: Boolean): Set<String> = buildSet {
            val folders = if (worlds) listOf("Worlds") else listOf("ResourcePacks", "ResourcePacks.inactive")
            for (folder in folders) {
                val root = File(userData, folder)
                if (Files.isSymbolicLink(root.toPath())) continue
                for (entry in root.listFiles().orEmpty()) {
                    if (entry.name.startsWith('.')) continue
                    val id = installedResourceId(entry, worlds) ?: continue
                    if (Files.isSymbolicLink(entry.toPath())) continue
                    val installed = when {
                        worlds -> entry.isFile && entry.extension.equals("wld", true)
                        entry.isDirectory -> Files.isRegularFile(File(entry, "pack.json").toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)
                        else -> entry.isFile && entry.extension.equals("zip", true)
                    }
                    if (installed) add(id)
                }
            }
        }

        private const val MAX_ARCHIVE_SIZE = 1024L * 1024 * 1024
        private const val MAX_ENTRIES = 20_000
    }
}
