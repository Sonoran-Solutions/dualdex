package com.dualdex.community

import com.dualdex.romhack.RomHackProfile
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID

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
 * digest and enabled flag. The directory and its entries are never followed through symlinks, an
 * existing file is never opened for writing (see [write]), and every file is fully revalidated on
 * read, so an app update that starts bundling a ROM also retires any community manifest that
 * claimed it.
 */
class CommunityManifestStore(
    filesDir: File,
    /** Test seam: runs after the new content is on disk and before it is published. */
    private val beforePublish: () -> Unit = {},
    /** Test seam: runs right after the rename, standing in for a swap that raced it. */
    private val afterPublish: () -> Unit = {}
) {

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
        write(root, path, InstalledCommunityManifest(manifest, enabled = true))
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
        if (current.enabled != enabled) write(root, path, current.copy(enabled = enabled))
    }

    /** Deletes the entry itself; a symlink planted in its place is unlinked, never followed. */
    @Synchronized
    fun remove(manifestId: String) {
        val root = root(create = false) ?: throw notInstalled()
        val path = entry(root, manifestId)
        if (Files.isDirectory(path, NOFOLLOW_LINKS)) throw unreadable()
        if (!Files.deleteIfExists(path)) throw notInstalled()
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

    /**
     * Writes a new, randomly named file and renames it over [path]. The content only ever goes into
     * a file this call created (`CREATE_NEW` fails on any existing name, link or not), and a rename
     * replaces the directory entry, so nothing planted in the folder is opened or truncated.
     *
     * The channel stays open until the end, so the new file's inode cannot be reused, and the file is
     * checked by identity and content on both sides of the rename: a swapped file is refused before it,
     * and one that raced it is reported instead of passing for a successful change.
     * `AtomicSaveFile` is not used: it reopens its fixed-name sidecars, and manifests can be imported
     * again, so they need no previous-good copy.
     */
    private fun write(root: Path, path: Path, entry: InstalledCommunityManifest) {
        val bytes = StrictJson.canonical(
            mapOf(
                "storeVersion" to STORE_VERSION,
                "digest" to entry.manifest.digest,
                "enabled" to entry.enabled,
                "manifest" to entry.manifest.toTree()
            )
        ).toByteArray(Charsets.UTF_8)
        removeAbandonedTempFiles(root)
        val temp = root.resolve("${UUID.randomUUID()}$TEMP_SUFFIX")
        try {
            FileChannel.open(temp, setOf(CREATE_NEW, WRITE, NOFOLLOW_LINKS)).use { channel ->
                val buffer = ByteBuffer.wrap(bytes)
                while (buffer.hasRemaining()) channel.write(buffer)
                channel.force(true)
                val fileKey = fileKey(temp)
                beforePublish()
                // The folder or either name may have been swapped since it was first checked.
                root(create = false)
                if (Files.exists(path, NOFOLLOW_LINKS)) requireOwnFile(path)
                requireWrittenFile(temp, fileKey, bytes)
                Files.move(temp, path, ATOMIC_MOVE, REPLACE_EXISTING)
                afterPublish()
                root(create = false)
                requireWrittenFile(path, fileKey, bytes)
            }
        } catch (e: CommunityManifestStoreException) {
            throw e
        } catch (_: IOException) {
            throw CommunityManifestStoreException("WRITE_FAILED", "Could not save the community profile")
        } finally {
            runCatching { Files.deleteIfExists(temp) }
        }
        // Makes the rename durable. The new content is already in place if this fails.
        runCatching { FileChannel.open(root).use { it.force(true) } }
    }

    /** A regular file with no second name; link counts are skipped where the platform hides them. */
    private fun requireOwnFile(path: Path) {
        val links = try {
            (Files.getAttribute(path, "unix:nlink", NOFOLLOW_LINKS) as? Number)?.toInt()
        } catch (_: UnsupportedOperationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
        if (!Files.isRegularFile(path, NOFOLLOW_LINKS) || (links ?: 1) != 1) {
            throw CommunityManifestStoreException("UNSAFE_STORAGE", "The community profile folder contains a link")
        }
    }

    /** Device and inode, or null where the platform has none; the content check still applies there. */
    private fun fileKey(path: Path): Any? =
        Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS).fileKey()

    /** [path] is still the very file this write created, holding exactly [bytes]. */
    private fun requireWrittenFile(path: Path, fileKey: Any?, bytes: ByteArray) {
        requireOwnFile(path)
        val content = Files.newInputStream(path, NOFOLLOW_LINKS).use { readBounded(it, bytes.size) }
        if (fileKey(path) != fileKey || !bytes.contentEquals(content)) {
            throw CommunityManifestStoreException("UNSAFE_STORAGE", "The community profile was replaced while it was being saved")
        }
    }

    /** Left behind only when the process died mid-write; unlinking never follows a link. */
    private fun removeAbandonedTempFiles(root: Path) = Files.list(root).use { stream ->
        stream.iterator().asSequence().filter { TEMP_NAME.matches(it.fileName.toString()) }.toList()
    }.forEach { runCatching { Files.deleteIfExists(it) } }

    private fun unreadable() = CommunityManifestStoreException("CORRUPT_STORED_MANIFEST", "The stored profile is unreadable or was modified")
    private fun notInstalled() = CommunityManifestStoreException("NOT_INSTALLED", "This profile is not installed")
    private fun tooMany() = CommunityManifestStoreException("TOO_MANY_MANIFESTS", "At most $MAX_MANIFESTS community profiles can be installed")

    companion object {
        const val DIRECTORY = "community_manifests"
        const val MAX_MANIFESTS = 64
        private const val STORE_VERSION = 1L
        private const val TEMP_SUFFIX = ".manifest.tmp"
        private val TEMP_NAME = Regex("[0-9a-f-]{36}\\.manifest\\.tmp")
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
