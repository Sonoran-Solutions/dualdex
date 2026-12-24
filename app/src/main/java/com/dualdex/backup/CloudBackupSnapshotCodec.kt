package com.dualdex.backup

import com.dualdex.emulator.SaveStateManager
import com.dualdex.emulator.storage.JsonDepthGuard
import com.dualdex.emulator.storage.RomSaveMetadata
import com.dualdex.nuzlocke.NuzlockeStore
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Deterministic, bounded cloud snapshot container: a ZIP of STORED entries, then `manifest.json`,
 * then `manifest.sha256`, which binds the exact manifest bytes and doubles as the completion marker.
 *
 * The digest detects corruption, truncation and partial edits. It is not a signature: no key
 * survives a reinstall, so someone who can rewrite the whole cloud dataset can also rewrite the
 * digest. The path grammar, size caps and staged import bound what such an archive can do.
 */
object CloudBackupSnapshotCodec {
    const val FORMAT = "dualdex-cloud-snapshot"
    const val MAGIC = "DDCS"
    const val SCHEMA_VERSION = 1
    const val MANIFEST_ENTRY = "manifest.json"
    const val MANIFEST_DIGEST_ENTRY = "manifest.sha256"
    const val MAX_ENTRIES = QuotaBackupSelection.MAX_ENTRIES
    const val MAX_ARCHIVE_BYTES = QuotaBackupSelection.MAX_PAYLOAD_BYTES

    /** Upper bound on one entry's ZIP headers plus its manifest line; charged by the selector. */
    const val ENTRY_OVERHEAD_BYTES = 1024L
    private const val MAX_MANIFEST_BYTES = MAX_ENTRIES * ENTRY_OVERHEAD_BYTES.toInt()

    class InvalidSnapshotException(message: String) : IOException(message)

    class Source(
        val relativePath: String,
        val sizeBytes: Long,
        val modifiedAtMillis: Long,
        val read: () -> ByteArray
    )

    data class Entry(
        val relativePath: String,
        val sizeBytes: Long,
        val sha256: String,
        val modifiedAtMillis: Long
    ) {
        val pathClass: QuotaBackupSelection.PathClass = QuotaBackupSelection.classify(relativePath)
            ?: throw InvalidSnapshotException("Snapshot entry path is not allowlisted")
    }

    data class Manifest(val sha256: String, val entries: List<Entry>)

    /**
     * Builds and re-verifies the archive in a private temp file next to [destination], then renames
     * it into place atomically. On any failure [destination] is untouched and the temp file is gone.
     */
    @Throws(IOException::class)
    fun build(sources: List<Source>, destination: File, maxArchiveBytes: Long = MAX_ARCHIVE_BYTES): Manifest {
        if (sources.size !in 1..MAX_ENTRIES) throw IOException("Snapshot entry count is out of range")
        val directory = destination.parentFile ?: throw IOException("Snapshot has no parent directory")
        requireNoSymlinks(directory.absoluteFile.parentFile ?: directory, destination)
        Files.createDirectories(directory.toPath())
        val temp = Files.createTempFile(directory.toPath(), "snapshot-", ".tmp")
        try {
            val entries = ArrayList<Entry>(sources.size)
            FileOutputStream(temp.toFile()).use { output ->
                val zip = ZipOutputStream(output)
                for (source in sources) {
                    val bytes = source.read()
                    if (bytes.size.toLong() != source.sizeBytes) throw IOException("Snapshot source changed while reading")
                    entries += Entry(source.relativePath, source.sizeBytes, sha256(bytes), source.modifiedAtMillis)
                    zip.putStored(source.relativePath, bytes)
                }
                val manifestBytes = encodeManifest(entries)
                zip.putStored(MANIFEST_ENTRY, manifestBytes)
                zip.putStored(MANIFEST_DIGEST_ENTRY, sha256(manifestBytes).toByteArray(Charsets.US_ASCII))
                zip.finish()
                output.fd.sync()
            }
            val manifest = verify(temp.toFile(), maxArchiveBytes)
            if (manifest.entries != entries) throw IOException("Snapshot self-check failed")
            Files.move(
                temp, destination.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING
            )
            runCatching { FileChannel.open(directory.toPath(), StandardOpenOption.READ).use { it.force(true) } }
            return manifest
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    /**
     * Validates structure, manifest and every entry digest. Nothing is extracted.
     * [requireValidContent] also applies [isContentValid] to every entry.
     */
    @Throws(InvalidSnapshotException::class)
    fun verify(
        archive: File,
        maxArchiveBytes: Long = MAX_ARCHIVE_BYTES,
        requireValidContent: Boolean = false
    ): Manifest = reading(archive) { zip ->
        if (archive.length() !in 1..maxArchiveBytes) throw InvalidSnapshotException("Snapshot size is out of range")
        val names = HashSet<String>()
        for (entry in zip.entries()) {
            if (names.size >= MAX_ENTRIES + 2) throw InvalidSnapshotException("Snapshot has too many entries")
            if (!names.add(entry.name)) throw InvalidSnapshotException("Snapshot has a duplicate entry")
            // STORED only: the uncompressed total can then never exceed the bounded archive size.
            if (entry.method != ZipEntry.STORED || entry.size != entry.compressedSize) {
                throw InvalidSnapshotException("Snapshot entry is compressed or inconsistent")
            }
        }
        val manifestBytes = zip.readEntry(MANIFEST_ENTRY, MAX_MANIFEST_BYTES)
        val digest = String(zip.readEntry(MANIFEST_DIGEST_ENTRY, SHA256_HEX_CHARS), Charsets.US_ASCII)
        if (digest != sha256(manifestBytes)) throw InvalidSnapshotException("Snapshot manifest digest mismatch")
        val entries = decodeManifest(manifestBytes)
        if (names != entries.mapTo(hashSetOf(MANIFEST_ENTRY, MANIFEST_DIGEST_ENTRY)) { it.relativePath }) {
            throw InvalidSnapshotException("Snapshot entries do not match the manifest")
        }
        var total = 0L
        for (entry in entries) {
            total += entry.sizeBytes
            if (total > maxArchiveBytes) throw InvalidSnapshotException("Snapshot contents are too large")
            val bytes = zip.readVerified(entry)
            if (requireValidContent && !isContentValid(entry.relativePath, bytes)) {
                throw InvalidSnapshotException("Snapshot entry content is invalid")
            }
        }
        Manifest(digest, entries)
    }

    /** Reads one entry again, re-checking its size and digest. */
    @Throws(InvalidSnapshotException::class)
    fun readEntry(archive: File, entry: Entry): ByteArray = reading(archive) { it.readVerified(entry) }

    /** Semantic check shared by backup selection and restore planning. Saves and states are opaque. */
    fun isContentValid(relativePath: String, bytes: ByteArray): Boolean {
        val pathClass = QuotaBackupSelection.classify(relativePath) ?: return false
        val rom = pathClass.romSha256
        return when (pathClass.category) {
            QuotaBackupSelection.Category.CANONICAL_BATTERY, QuotaBackupSelection.Category.STATE -> bytes.isNotEmpty()
            QuotaBackupSelection.Category.SAVE_METADATA ->
                RomSaveMetadata.fromJson(String(bytes, Charsets.UTF_8))?.sha256.equals(rom, ignoreCase = true)
            QuotaBackupSelection.Category.NUZLOCKE -> rom != null && runCatching {
                NuzlockeStore(File("")).decode(String(bytes, Charsets.UTF_8), rom) != null
            }.getOrDefault(false)
            QuotaBackupSelection.Category.LEGACY_ASSIGNMENTS -> {
                // Only hash-to-hash assignments: a stray value of any other shape keeps the file out.
                val rest = String(bytes, Charsets.UTF_8).replace(ASSIGNMENT, "")
                EMPTY_PREFERENCES.matches(rest)
            }
        }
    }

    internal fun encodeManifest(entries: List<Entry>): ByteArray = buildString {
        // Every string below comes from a fixed ASCII grammar, so no JSON escaping is needed.
        append("{\"format\":\"$FORMAT\",\"magic\":\"$MAGIC\",\"schemaVersion\":$SCHEMA_VERSION,")
        append("\"entryCount\":${entries.size},\"totalBytes\":${entries.sumOf { it.sizeBytes }},\"entries\":[")
        entries.joinTo(this, ",") { entry ->
            val rom = entry.pathClass.romSha256?.let { "\"$it\"" } ?: "null"
            "\n{\"path\":\"${entry.relativePath}\",\"kind\":\"${entry.pathClass.category}\"," +
                "\"tier\":${entry.pathClass.category.tier},\"romSha256\":$rom,\"sizeBytes\":${entry.sizeBytes}," +
                "\"sha256\":\"${entry.sha256}\",\"modifiedAtMs\":${entry.modifiedAtMillis}}"
        }
        append("\n]}\n")
    }.toByteArray(Charsets.UTF_8)

    private fun decodeManifest(bytes: ByteArray): List<Entry> {
        val text = String(bytes, Charsets.UTF_8)
        if (!JsonDepthGuard.isSafe(text)) throw InvalidSnapshotException("Snapshot is malformed")
        val root = JSONObject(text)
        if (root.optString("format") != FORMAT || root.optString("magic") != MAGIC) {
            throw InvalidSnapshotException("Not a DualDex cloud snapshot")
        }
        if (root.optInt("schemaVersion", -1) != SCHEMA_VERSION) {
            throw InvalidSnapshotException("Unsupported snapshot schema version")
        }
        val array = root.getJSONArray("entries")
        if (array.length() !in 1..MAX_ENTRIES) throw InvalidSnapshotException("Snapshot entry count is out of range")
        val entries = (0 until array.length()).map { index ->
            val item = array.getJSONObject(index)
            Entry(
                item.getString("path"), item.getLong("sizeBytes"), item.getString("sha256"), item.getLong("modifiedAtMs")
            ).also {
                if (it.sizeBytes !in 1..it.pathClass.category.maxEntryBytes || !SHA256_HEX.matches(it.sha256) ||
                    it.modifiedAtMillis <= 0
                ) throw InvalidSnapshotException("Snapshot manifest entry is out of range")
            }
        }
        if (entries.distinctBy { it.relativePath }.size != entries.size) {
            throw InvalidSnapshotException("Snapshot manifest lists a path twice")
        }
        // Canonical form only: rejects unknown, repeated or contradictory fields in one comparison.
        if (!encodeManifest(entries).contentEquals(bytes)) throw InvalidSnapshotException("Snapshot manifest is not canonical")
        return entries
    }

    private fun <T> reading(archive: File, block: (ZipFile) -> T): T = try {
        if (!Files.isRegularFile(archive.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            throw InvalidSnapshotException("Snapshot is not a regular file")
        }
        ZipFile(archive).use(block)
    } catch (e: InvalidSnapshotException) {
        throw e
    } catch (_: Exception) {
        throw InvalidSnapshotException("Snapshot is malformed")
    } catch (_: StackOverflowError) { // JsonDepthGuard bounds nesting first; this is the backstop.
        throw InvalidSnapshotException("Snapshot is malformed")
    }

    private fun ZipFile.readVerified(entry: Entry): ByteArray =
        readEntry(entry.relativePath, entry.sizeBytes.toInt()).also {
            if (it.size.toLong() != entry.sizeBytes || sha256(it) != entry.sha256) {
                throw InvalidSnapshotException("Snapshot entry digest mismatch")
            }
        }

    private fun ZipFile.readEntry(name: String, maxBytes: Int): ByteArray {
        val entry = getEntry(name) ?: throw InvalidSnapshotException("Snapshot entry is missing")
        return getInputStream(entry).use { readBounded(it, maxBytes) }
    }

    private fun ZipOutputStream.putStored(name: String, bytes: ByteArray) {
        putNextEntry(ZipEntry(name).apply {
            method = ZipEntry.STORED
            size = bytes.size.toLong()
            compressedSize = size
            crc = CRC32().apply { update(bytes) }.value
            time = 0L
        })
        write(bytes)
        closeEntry()
    }

    internal fun readBounded(input: InputStream, maxBytes: Int): ByteArray =
        when (val result = SaveStateManager.readStreamBounded(input, maxBytes)) {
            is SaveStateManager.BoundedReadResult.Success -> result.bytes
            SaveStateManager.BoundedReadResult.TooLarge -> throw InvalidSnapshotException("Backup data exceeds its size limit")
        }

    internal fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it) }

    /**
     * Rejects a [target] outside [root], and any symlink at [root] itself or below it. The parents
     * of [root] are created by the platform, not the app, and may be links (`/data/user/0` is one).
     */
    @Throws(IOException::class)
    internal fun requireNoSymlinks(root: File, target: File) {
        val base = root.toPath().toAbsolutePath().normalize()
        val path = target.toPath().toAbsolutePath()
        if (path != path.normalize() || !path.startsWith(base)) throw IOException("Backup path escapes app storage")
        if (Files.isSymbolicLink(base)) throw IOException("Refusing symlink in backup storage")
        var current = base
        for (part in base.relativize(path)) {
            current = current.resolve(part)
            if (Files.isSymbolicLink(current)) throw IOException("Refusing symlink in backup storage")
        }
    }

    private const val SHA256_HEX_CHARS = 64
    private val SHA256_HEX = Regex("[0-9a-f]{64}")
    private val ASSIGNMENT = Regex("<string name=\"assigned_[0-9a-f]{64}\">[0-9a-fA-F]{64}</string>")
    private val EMPTY_PREFERENCES = Regex("\\s*<\\?xml[^<>]*\\?>\\s*<map\\s*(/>|>\\s*</map>)\\s*")
}
