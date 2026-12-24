package com.dualdex.community

import com.dualdex.emulator.storage.AtomicSaveFile
import com.dualdex.romhack.RomHackProfile
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

data class InstalledCommunityManifest(val manifest: CommunityManifestV1, val enabled: Boolean)

/** A stored file that no longer passes validation. It is never used, only listed for removal. */
data class RejectedCommunityManifest(val manifestId: String, val errors: List<CommunityManifestError>)

data class CommunityManifestListing(
    val installed: List<InstalledCommunityManifest> = emptyList(),
    val rejected: List<RejectedCommunityManifest> = emptyList()
)

class CommunityManifestStoreException(val code: String, message: String) : IOException(message) {
    fun toError() = CommunityManifestError("<storage>", code, message.orEmpty())
}

/**
 * Manifests under `filesDir/community_manifests/<manifestId>.json`, each wrapped with its canonical
 * digest and enabled flag. The directory and its entries are never followed through symlinks, and
 * every file is fully revalidated on read, so an app update that starts bundling a ROM also retires
 * any community manifest that claimed it.
 */
class CommunityManifestStore(filesDir: File) {

    private val rootPath: Path = File(filesDir, DIRECTORY).toPath()

    /** The verified real directory, or null when it does not exist and [create] is false. */
    private fun root(create: Boolean): Path? {
        if (!Files.exists(rootPath, NOFOLLOW_LINKS)) {
            if (!create) return null
            Files.createDirectories(rootPath.parent)
            Files.createDirectory(rootPath)
        }
        val contained = Files.isDirectory(rootPath, NOFOLLOW_LINKS) &&
            rootPath.toRealPath() == rootPath.parent.toRealPath().resolve(DIRECTORY)
        if (!contained) throw CommunityManifestStoreException("UNSAFE_STORAGE", "The community profile folder is not a regular folder")
        return rootPath
    }

    private fun entry(root: Path, manifestId: String): Path {
        if (!CommunityManifestValidator.MANIFEST_ID.matches(manifestId)) {
            throw CommunityManifestStoreException("INVALID_MANIFEST_ID", "Invalid manifest id")
        }
        return root.resolve("$manifestId.json")
    }

    private fun entries(root: Path): List<Path> = Files.list(root).use { stream ->
        stream.iterator().asSequence()
            .filter { path ->
                val name = path.fileName.toString()
                name.endsWith(".json") && CommunityManifestValidator.MANIFEST_ID.matches(name.removeSuffix(".json"))
            }
            .toList()
    }.sortedBy { it.fileName.toString() }

    @Synchronized
    fun list(builtIns: List<RomHackProfile>): CommunityManifestListing {
        val root = root(create = false) ?: return CommunityManifestListing()
        val installed = mutableListOf<InstalledCommunityManifest>()
        val rejected = mutableListOf<RejectedCommunityManifest>()
        entries(root).forEachIndexed { index, path ->
            val id = path.fileName.toString().removeSuffix(".json")
            try {
                if (index >= MAX_MANIFESTS) throw tooMany()
                installed += read(path, id, builtIns)
            } catch (e: InvalidEntry) {
                rejected += RejectedCommunityManifest(id, e.errors)
            } catch (e: CommunityManifestStoreException) {
                rejected += RejectedCommunityManifest(id, listOf(e.toError()))
            } catch (_: IOException) {
                rejected += RejectedCommunityManifest(id, listOf(unreadable().toError()))
            }
        }
        return CommunityManifestListing(installed, rejected)
    }

    @Synchronized
    fun add(manifest: CommunityManifestV1) {
        val root = checkNotNull(root(create = true))
        val path = entry(root, manifest.manifestId)
        if (Files.exists(path, NOFOLLOW_LINKS)) {
            throw CommunityManifestStoreException("DUPLICATE_MANIFEST_ID", "A profile with this id is already installed; remove it first")
        }
        if (entries(root).size >= MAX_MANIFESTS) throw tooMany()
        write(path, InstalledCommunityManifest(manifest, enabled = true))
    }

    @Synchronized
    fun setEnabled(manifestId: String, enabled: Boolean, builtIns: List<RomHackProfile>) {
        val root = root(create = false) ?: throw notInstalled()
        val path = entry(root, manifestId)
        if (!Files.exists(path, NOFOLLOW_LINKS)) throw notInstalled()
        val current = try {
            read(path, manifestId, builtIns)
        } catch (_: InvalidEntry) {
            throw CommunityManifestStoreException("INVALID_STORED_MANIFEST", "This profile is no longer valid; remove it")
        }
        if (current.enabled != enabled) write(path, current.copy(enabled = enabled))
    }

    /** Deletes the entry itself; a symlink planted in its place is unlinked, never followed. */
    @Synchronized
    fun remove(manifestId: String) {
        val root = root(create = false) ?: throw notInstalled()
        val path = entry(root, manifestId)
        if (Files.isDirectory(path, NOFOLLOW_LINKS)) throw unreadable()
        if (!Files.deleteIfExists(path)) throw notInstalled()
        sidecars(path).forEach { Files.deleteIfExists(it) }
    }

    private class InvalidEntry(val errors: List<CommunityManifestError>) : Exception()

    private fun read(path: Path, id: String, builtIns: List<RomHackProfile>): InstalledCommunityManifest {
        if (!Files.isRegularFile(path, NOFOLLOW_LINKS)) throw unreadable()
        val bytes = Files.newInputStream(path, NOFOLLOW_LINKS).use { readBounded(it, MAX_STORED_BYTES) }
            ?: throw unreadable()
        val envelope = try {
            StrictJson.parse(String(bytes, Charsets.UTF_8), CommunityManifestValidator.MAX_DEPTH + 1) as? Map<*, *>
        } catch (_: StrictJson.JsonException) {
            null
        }
        val enabled = envelope?.get("enabled") as? Boolean
        if (envelope == null || enabled == null || envelope["storeVersion"] != STORE_VERSION) throw unreadable()
        return when (val result = CommunityManifestValidator.validateTree(envelope["manifest"], builtIns)) {
            is ManifestValidation.Invalid -> throw InvalidEntry(result.errors)
            is ManifestValidation.Valid -> {
                if (result.manifest.manifestId != id || result.manifest.digest != envelope["digest"]) throw unreadable()
                InstalledCommunityManifest(result.manifest, enabled)
            }
        }
    }

    private fun write(path: Path, entry: InstalledCommunityManifest) {
        // AtomicSaveFile opens its sidecars by name and would write through a planted link.
        if ((sidecars(path) + path).any { Files.isSymbolicLink(it) }) {
            throw CommunityManifestStoreException("UNSAFE_STORAGE", "The community profile folder contains a link")
        }
        val bytes = StrictJson.canonical(
            mapOf(
                "storeVersion" to STORE_VERSION,
                "digest" to entry.manifest.digest,
                "enabled" to entry.enabled,
                "manifest" to entry.manifest.toTree()
            )
        ).toByteArray(Charsets.UTF_8)
        if (!AtomicSaveFile.writeBytes(path.toFile(), bytes)) {
            throw CommunityManifestStoreException("WRITE_FAILED", "Could not save the community profile")
        }
        // Manifests can be imported again, so no previous-good copy is kept beside a verified write.
        sidecars(path).forEach { runCatching { Files.deleteIfExists(it) } }
    }

    private fun sidecars(path: Path): List<Path> {
        val file = path.toFile()
        return listOf(
            File("${file.path}.tmp"), File("${file.path}.bak"), File("${file.path}.bak.mtime.tmp"),
            AtomicSaveFile.backupProvenanceFile(file), AtomicSaveFile.autoLoadExcludedFile(file)
        ).map { it.toPath() }
    }

    private fun unreadable() = CommunityManifestStoreException("CORRUPT_STORED_MANIFEST", "The stored profile is unreadable or was modified")
    private fun notInstalled() = CommunityManifestStoreException("NOT_INSTALLED", "This profile is not installed")
    private fun tooMany() = CommunityManifestStoreException("TOO_MANY_MANIFESTS", "At most $MAX_MANIFESTS community profiles can be installed")

    companion object {
        const val DIRECTORY = "community_manifests"
        const val MAX_MANIFESTS = 64
        private const val STORE_VERSION = 1L
        private const val MAX_STORED_BYTES = CommunityManifestValidator.MAX_BYTES + 4 * 1024

        /** Reads at most [limit] bytes; null when the stream holds more. */
        internal fun readBounded(input: InputStream, limit: Int): ByteArray? {
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) return out.toByteArray()
                if (out.size() + read > limit) return null
                out.write(buffer, 0, read)
            }
        }
    }
}
