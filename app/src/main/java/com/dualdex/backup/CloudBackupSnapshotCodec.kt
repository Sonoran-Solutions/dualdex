package com.dualdex.backup

import com.dualdex.emulator.SaveStateManager
import com.dualdex.emulator.storage.JsonDepthGuard
import com.dualdex.emulator.storage.RomSaveMetadata
import com.dualdex.nuzlocke.NuzlockeStore
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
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

    /**
     * The archive was read completely and its contents are wrong. Any doubt about that is a plain
     * [IOException] instead: it says nothing about the archive, which must then be left alone.
     */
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

    /** Called with the temporary file's name right after it was created. For tests. */
    @Volatile
    internal var temporaryCreatedHook: ((String) -> Unit)? = null

    /** Called with the archive before `ZipFile` opens it and before each entry is read through that. For tests. */
    @Volatile
    internal var zipAccessHook: ((File) -> Unit)? = null

    /**
     * Builds and re-verifies the archive in a private temp file next to [destination], then renames
     * it into place atomically. On any failure [destination] is untouched and the temp file is gone.
     *
     * The temp file is created, read back, published and deleted through the open directory, so
     * replacing that directory with a link meanwhile fails the build and changes nothing elsewhere.
     */
    @Throws(IOException::class)
    fun build(sources: List<Source>, destination: File, maxArchiveBytes: Long = MAX_ARCHIVE_BYTES): Manifest {
        if (sources.size !in 1..MAX_ENTRIES) throw IOException("Snapshot entry count is out of range")
        val path = destination.absoluteFile.parentFile ?: throw IOException("Snapshot has no parent directory")
        val root = path.parentFile ?: path
        requireNoSymlinks(root, destination)
        return AnchoredDirectory.open(root, path, create = true).use { buildIn(it, sources, destination, maxArchiveBytes) }
    }

    /** [build] through [directory], which the caller already opened as the parent of [destination]. */
    @Throws(IOException::class)
    internal fun buildIn(
        directory: AnchoredDirectory,
        sources: List<Source>,
        destination: File,
        maxArchiveBytes: Long
    ): Manifest {
        if (sources.size !in 1..MAX_ENTRIES) throw IOException("Snapshot entry count is out of range")
        val path = destination.absoluteFile.parentFile ?: throw IOException("Snapshot has no parent directory")
        val temp = "snapshot-${UUID.randomUUID()}.tmp"
        val channel = directory.create(temp)
        try {
            val written = MessageDigest.getInstance("SHA-256")
            val entries = channel.use {
                temporaryCreatedHook?.invoke(temp)
                val output = DigestOutputStream(BufferedOutputStream(Channels.newOutputStream(it)), written)
                writeArchive(sources, output).also { _ ->
                    output.flush()
                    channel.force(true)
                }
            }
            // `ZipFile` can only open a path, which might name another file by now. So the bytes
            // behind the open directory must also be the ones written above.
            val manifest = verify(File(path, temp), maxArchiveBytes)
            if (manifest.entries != entries || !directory.isAt(path) ||
                !directory.read(temp).use(::digestOf).contentEquals(written.digest())
            ) throw IOException("Snapshot self-check failed")
            directory.rename(temp, directory, destination.name)
            runCatching { FileChannel.open(path.toPath(), StandardOpenOption.READ).use { it.force(true) } }
            return manifest
        } finally {
            directory.deleteIfExists(temp) // Already gone after a successful rename.
        }
    }

    private fun writeArchive(sources: List<Source>, output: OutputStream): List<Entry> {
        val zip = ZipOutputStream(output)
        val entries = sources.map { source ->
            val bytes = source.read()
            if (bytes.size.toLong() != source.sizeBytes) throw IOException("Snapshot source changed while reading")
            zip.putStored(source.relativePath, bytes)
            Entry(source.relativePath, source.sizeBytes, sha256(bytes), source.modifiedAtMillis)
        }
        val manifestBytes = encodeManifest(entries)
        zip.putStored(MANIFEST_ENTRY, manifestBytes)
        zip.putStored(MANIFEST_DIGEST_ENTRY, sha256(manifestBytes).toByteArray(Charsets.US_ASCII))
        zip.finish()
        return entries
    }

    private fun digestOf(input: InputStream): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) return digest.digest()
            digest.update(buffer, 0, read)
        }
    }

    /**
     * Validates structure, manifest and every entry digest. Nothing is extracted.
     * [requireValidContent] also applies [isContentValid] to every entry.
     * Throws [InvalidSnapshotException] only for damage, any other [IOException] if it cannot be read.
     */
    @Throws(IOException::class)
    fun verify(
        archive: File,
        maxArchiveBytes: Long = MAX_ARCHIVE_BYTES,
        requireValidContent: Boolean = false
    ): Manifest = verifyFile(archive, maxArchiveBytes, requireValidContent)
        ?: confirmDamage(archive, maxArchiveBytes, requireValidContent)

    /**
     * Reads one entry again, re-checking its size and digest. Fails like [verify], and takes the
     * same limit: an [entry] that a sound archive does not contain is no damage.
     */
    @Throws(IOException::class)
    fun readEntry(archive: File, entry: Entry, maxArchiveBytes: Long = MAX_ARCHIVE_BYTES): ByteArray =
        readingZip(archive) { _, zip ->
            zipAccessHook?.invoke(archive)
            val found = zip.getEntry(entry.relativePath) ?: throw IOException("Entry is missing")
            zip.getInputStream(found).use { readBounded(it, entry.sizeBytes.toInt()) }.also {
                if (it.size.toLong() != entry.sizeBytes || sha256(it) != entry.sha256) throw IOException("Entry differs")
            }
        } ?: confirmDamage(archive, maxArchiveBytes, requireValidContent = false)

    /** Semantic check shared by backup selection and restore planning. Saves and states are opaque. */
    fun isContentValid(relativePath: String, bytes: ByteArray): Boolean {
        val pathClass = QuotaBackupSelection.classify(relativePath) ?: return false
        val rom = pathClass.romSha256
        return when (pathClass.category) {
            QuotaBackupSelection.Category.CANONICAL_BATTERY, QuotaBackupSelection.Category.STATE -> bytes.isNotEmpty()
            QuotaBackupSelection.Category.SAVE_METADATA -> rom != null && readMetadata(bytes, rom) != null
            QuotaBackupSelection.Category.NUZLOCKE ->
                rom != null && decodeStrictUtf8(bytes)?.let { NuzlockeStore.validateStrictJson(it, rom) } == true
            // Only hash-to-hash assignments: a stray value of any other shape keeps the file out.
            QuotaBackupSelection.Category.LEGACY_ASSIGNMENTS ->
                decodeStrictUtf8(bytes)?.let { EMPTY_PREFERENCES.matches(it.replace(ASSIGNMENT, "")) } == true
        }
    }

    /** The identity record of [romSha256], or null. Nothing in it is parsed before the bytes pass as strict JSON. */
    internal fun readMetadata(bytes: ByteArray, romSha256: String): RomSaveMetadata? =
        decodeStrictUtf8(bytes)?.takeIf { JsonDepthGuard.isStrict(it) }?.let(RomSaveMetadata::fromJson)
            ?.takeIf { it.sha256.equals(romSha256, ignoreCase = true) }

    /** Null for malformed UTF-8, which `String(bytes)` would silently replace with U+FFFD. */
    internal fun decodeStrictUtf8(bytes: ByteArray): String? = try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes)).toString()
    } catch (_: CharacterCodingException) {
        null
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
        val text = decodeStrictUtf8(bytes)
        if (text == null || !JsonDepthGuard.isStrict(text)) throw InvalidSnapshotException("Snapshot is malformed")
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

    /** What [verifyEntries] keeps of an entry it has read. */
    private class Found(val sizeBytes: Long, val sha256: String, val isContentValid: Boolean)

    /** Every check of [verify], in one pass over the [entries] of an archive, each with a way to read up to so many bytes of it. */
    private fun verifyEntries(
        archiveBytes: Long,
        maxArchiveBytes: Long,
        requireValidContent: Boolean,
        entries: Sequence<Pair<ZipEntry, (Int) -> ByteArray>>
    ): Manifest {
        if (archiveBytes !in 1..maxArchiveBytes) throw InvalidSnapshotException("Snapshot size is out of range")
        val found = HashMap<String, Found?>()
        val ownFiles = HashMap<String, ByteArray>()
        var total = 0L
        for ((entry, read) in entries) {
            val name = entry.name
            if (found.size >= MAX_ENTRIES + 2) throw InvalidSnapshotException("Snapshot has too many entries")
            if (name in found) throw InvalidSnapshotException("Snapshot has a duplicate entry")
            // STORED only: the uncompressed total can then never exceed the bounded archive size.
            if (entry.method != ZipEntry.STORED || entry.size != entry.compressedSize) {
                throw InvalidSnapshotException("Snapshot entry is compressed or inconsistent")
            }
            total += entry.size
            if (total > maxArchiveBytes) throw InvalidSnapshotException("Snapshot contents are too large")
            val isOwnFile = name == MANIFEST_ENTRY || name == MANIFEST_DIGEST_ENTRY
            val maxBytes = when (name) {
                MANIFEST_ENTRY -> MAX_MANIFEST_BYTES
                MANIFEST_DIGEST_ENTRY -> SHA256_HEX_CHARS
                else -> QuotaBackupSelection.classify(name)?.category?.maxEntryBytes ?: 0
            }
            found[name] = null
            // Not worth reading otherwise: no manifest that passes below can list such an entry.
            if (entry.size <= maxBytes) {
                val bytes = read(maxBytes)
                if (isOwnFile) ownFiles[name] = bytes
                else found[name] = Found(
                    bytes.size.toLong(), sha256(bytes), !requireValidContent || isContentValid(name, bytes)
                )
            }
        }
        val manifestBytes = ownFiles[MANIFEST_ENTRY]
        val digestBytes = ownFiles[MANIFEST_DIGEST_ENTRY]
        if (manifestBytes == null || digestBytes == null) throw InvalidSnapshotException("Snapshot entry is missing")
        val digest = String(digestBytes, Charsets.US_ASCII)
        if (digest != sha256(manifestBytes)) throw InvalidSnapshotException("Snapshot manifest digest mismatch")
        val listed = decodeManifest(manifestBytes)
        if (found.keys != listed.mapTo(hashSetOf(MANIFEST_ENTRY, MANIFEST_DIGEST_ENTRY)) { it.relativePath }) {
            throw InvalidSnapshotException("Snapshot entries do not match the manifest")
        }
        for (entry in listed) {
            val actual = found[entry.relativePath]
            if (actual == null || actual.sizeBytes != entry.sizeBytes || actual.sha256 != entry.sha256) {
                throw InvalidSnapshotException("Snapshot entry digest mismatch")
            }
            if (!actual.isContentValid) throw InvalidSnapshotException("Snapshot entry content is invalid")
        }
        return Manifest(digest, listed)
    }

    /** [verify] through `ZipFile`. Null if that failed for whatever reason. */
    private fun verifyFile(archive: File, maxArchiveBytes: Long, requireValidContent: Boolean): Manifest? =
        readingZip(archive) { size, zip ->
            verifyEntries(size, maxArchiveBytes, requireValidContent, zip.entries().asSequence().map { entry ->
                entry to { maxBytes ->
                    zipAccessHook?.invoke(archive)
                    zip.getInputStream(entry).use { readBounded(it, maxBytes) }
                }
            })
        }

    /**
     * Runs [block] with the size of [archive] and the open archive. Null if anything in there fails,
     * which proves nothing about the contents: Android's `ZipFile` also reports failed reads as
     * [java.util.zip.ZipException] or as a missing entry, and the next read may work again. So
     * [confirmDamage] alone decides what is called invalid.
     */
    private fun <T : Any> readingZip(archive: File, block: (Long, ZipFile) -> T): T? {
        val attributes = try {
            // Unlike `Files.isRegularFile` and `File.length`, this throws when the file cannot be examined.
            Files.readAttributes(archive.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        } catch (_: Exception) {
            throw unreadable()
        }
        if (!attributes.isRegularFile) throw InvalidSnapshotException("Snapshot is not a regular file")
        try {
            zipAccessHook?.invoke(archive)
            return ZipFile(archive).use { block(attributes.size(), it) }
        } catch (_: Exception) {
        } catch (_: InternalError) { // ZipFile throws its subclass ZipError when listing entries fails.
        } catch (_: StackOverflowError) { // JsonDepthGuard bounds nesting first; this is the backstop.
        }
        return null
    }

    /**
     * Decides what a failure to read [archive] means. Throws [InvalidSnapshotException] only if the
     * whole archive fails verification twice more: through a newly opened `ZipFile`, and as a
     * complete copy in memory, where no read can fail. Otherwise the archive may be fine, whatever
     * the caller wanted from it, and this throws a plain [IOException].
     */
    private fun confirmDamage(archive: File, maxArchiveBytes: Long, requireValidContent: Boolean): Nothing {
        try {
            if (verifyFile(archive, maxArchiveBytes, requireValidContent) == null) {
                val bytes = try {
                    readWhole(archive, maxArchiveBytes)
                } catch (e: InvalidSnapshotException) {
                    throw e
                } catch (_: Exception) {
                    throw unreadable()
                }
                verifyBytes(bytes, maxArchiveBytes, requireValidContent)
            }
        } catch (_: OutOfMemoryError) {
            // Not confirmed.
        }
        throw unreadable()
    }

    /**
     * [verify] on a complete archive in memory, so every failure is damage. This reads the entries
     * front to back and takes nothing from the ZIP directory behind them. Damage to that alone
     * therefore passes, unless the archive is, or looks, cut off there.
     */
    private fun verifyBytes(bytes: ByteArray, maxArchiveBytes: Long, requireValidContent: Boolean) {
        var entryCount = 0
        var directoryOffset = 0L
        var builtDirectoryBytes = 0L
        try {
            ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
                val entries = generateSequence { zip.nextEntry }.map { entry ->
                    // `ZipInputStream` accepts neither gaps nor, for a stored entry, a trailing data
                    // descriptor, so these sizes add up to exactly where the directory starts.
                    val variableBytes = entry.name.toByteArray().size + (entry.extra?.size ?: 0)
                    entryCount++
                    directoryOffset += ZIP_LOCAL_HEADER_BYTES + variableBytes + entry.size
                    builtDirectoryBytes += ZIP_DIRECTORY_HEADER_BYTES + variableBytes
                    entry to { maxBytes: Int -> readBounded(zip, maxBytes) }
                }
                verifyEntries(bytes.size.toLong(), maxArchiveBytes, requireValidContent, entries)
            }
        } catch (e: InvalidSnapshotException) {
            throw e
        } catch (_: Exception) {
            throw InvalidSnapshotException("Snapshot is malformed")
        } catch (_: StackOverflowError) {
            throw InvalidSnapshotException("Snapshot is malformed")
        }
        if (isCutOff(bytes, entryCount, directoryOffset, builtDirectoryBytes)) throw InvalidSnapshotException("Snapshot is cut off")
    }

    /**
     * Whether [bytes] end inside the ZIP directory at [directoryOffset] or the end record behind it,
     * rather than being complete with a damaged directory. Entry data, extra fields and comments may
     * contain anything, also what looks like an end record, so where the [entryCount] directory
     * records lead decides. Only if that is nowhere sensible, one of them must be damaged, and an end
     * record that fits everything else known about the archive shows that nothing is missing.
     *
     * A damaged length can also lead exactly to the end of [bytes], as if the end record were cut
     * off. It is not if it follows a directory of [builtDirectoryBytes], the size [build] gives it:
     * records with the name and extra field of the local headers, and no comments.
     */
    private fun isCutOff(bytes: ByteArray, entryCount: Int, directoryOffset: Long, builtDirectoryBytes: Long): Boolean {
        val latest = bytes.size - ZIP_END_BYTES
        val end = directoryEnd(bytes, entryCount, directoryOffset)
        if (end == bytes.size) {
            val built = directoryOffset + builtDirectoryBytes
            return built > latest || !isMatchingEnd(bytes, built.toInt(), entryCount, directoryOffset)
        }
        if (end != null && hasSignature(bytes, end, ZIP_END_SIGNATURE)) return !isEnd(bytes, end)
        if (end != null && hasSignature(bytes, end, ZIP64_END_SIGNATURE)) return (end..latest).none { isEnd(bytes, it) }
        val earliest = maxOf(directoryOffset, latest.toLong() - ZIP_MAX_COMMENT_BYTES)
        return (latest.toLong() downTo earliest).none { isMatchingEnd(bytes, it.toInt(), entryCount, directoryOffset) }
    }

    /** Where the [entryCount] directory records from [directoryOffset] on end, or null if they are not all in [bytes]. */
    private fun directoryEnd(bytes: ByteArray, entryCount: Int, directoryOffset: Long): Int? {
        var end = directoryOffset
        repeat(entryCount) {
            if (end + ZIP_DIRECTORY_HEADER_BYTES > bytes.size) return null
            val at = end.toInt()
            if (!hasSignature(bytes, at, ZIP_DIRECTORY_SIGNATURE)) return null
            // The sizes of the name, the extra field and the comment.
            end += ZIP_DIRECTORY_HEADER_BYTES + uint16(bytes, at + 28) + uint16(bytes, at + 30) + uint16(bytes, at + 32)
        }
        return if (end <= bytes.size) end.toInt() else null
    }

    /** Whether an end record is [at] this offset whose comment ends exactly with [bytes]. */
    private fun isEnd(bytes: ByteArray, at: Int): Boolean =
        hasSignature(bytes, at, ZIP_END_SIGNATURE) && at + ZIP_END_BYTES <= bytes.size &&
            at + ZIP_END_BYTES + uint16(bytes, at + 20) == bytes.size

    /**
     * [isEnd], for an archive on one disk with [entryCount] entries, whose directory starts at
     * [directoryOffset] and reaches up to this record, or up to the ZIP64 one it belongs to.
     */
    private fun isMatchingEnd(bytes: ByteArray, at: Int, entryCount: Int, directoryOffset: Long): Boolean {
        if (!isEnd(bytes, at) || uint16(bytes, at + 4) != 0 || uint16(bytes, at + 6) != 0) return false
        if (listOf(at + 8, at + 10).any { uint16(bytes, it) != entryCount && uint16(bytes, it) != 0xFFFF }) return false
        val fields = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        fun uint32(offset: Int) = fields.getInt(offset).toLong() and 0xFFFFFFFFL
        if (uint32(at + 16) == directoryOffset && uint32(at + 12) == at - directoryOffset) return true

        val locator = at - ZIP64_LOCATOR_BYTES
        if (locator < directoryOffset || !hasSignature(bytes, locator, ZIP64_LOCATOR_SIGNATURE)) return false
        val zip64 = fields.getLong(locator + 8)
        if (zip64 !in directoryOffset..locator.toLong() - ZIP64_END_BYTES) return false
        val zip64At = zip64.toInt()
        return hasSignature(bytes, zip64At, ZIP64_END_SIGNATURE) &&
            fields.getLong(zip64At + 24) == entryCount.toLong() && fields.getLong(zip64At + 32) == entryCount.toLong() &&
            fields.getLong(zip64At + 40) == zip64 - directoryOffset && fields.getLong(zip64At + 48) == directoryOffset
    }

    private fun uint16(bytes: ByteArray, at: Int): Int =
        (bytes[at].toInt() and 0xFF) or ((bytes[at + 1].toInt() and 0xFF) shl 8)

    private fun hasSignature(bytes: ByteArray, at: Int, signature: ByteArray): Boolean =
        at + signature.size <= bytes.size && signature.indices.all { bytes[at + it] == signature[it] }

    /** All bytes of [archive]. Throws a plain [IOException] unless exactly its size could be read. */
    private fun readWhole(archive: File, maxArchiveBytes: Long): ByteArray =
        Files.newByteChannel(archive.toPath(), StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS).use { channel ->
            val size = channel.size()
            if (size > maxArchiveBytes) throw InvalidSnapshotException("Snapshot size is out of range")
            val input = Channels.newInputStream(channel)
            val bytes = ByteArray(Math.toIntExact(size))
            var filled = 0
            while (filled < bytes.size) {
                val read = input.read(bytes, filled, minOf(bytes.size - filled, 64 * 1024))
                if (read < 0) throw IOException("Snapshot changed while reading")
                filled += read
            }
            if (input.read() >= 0) throw IOException("Snapshot changed while reading")
            bytes
        }

    /** No cause: filesystem messages contain paths. */
    private fun unreadable() = IOException("Snapshot could not be read")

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

    /**
     * Whether something is at [file], links included. False only if it is confirmed missing: throws
     * when that cannot be told, for example behind a directory this process may not enter, which
     * `Files.exists` reports as missing.
     */
    @Throws(IOException::class)
    internal fun isPresent(file: File): Boolean = try {
        Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        true
    } catch (_: NoSuchFileException) {
        false
    }

    private const val SHA256_HEX_CHARS = 64
    private const val ZIP_LOCAL_HEADER_BYTES = 30
    private const val ZIP_DIRECTORY_HEADER_BYTES = 46
    private const val ZIP_END_BYTES = 22
    private const val ZIP_MAX_COMMENT_BYTES = 0xFFFF
    private const val ZIP64_END_BYTES = 56
    private const val ZIP64_LOCATOR_BYTES = 20
    private val ZIP_DIRECTORY_SIGNATURE = byteArrayOf(0x50, 0x4B, 0x01, 0x02)
    private val ZIP_END_SIGNATURE = byteArrayOf(0x50, 0x4B, 0x05, 0x06)
    private val ZIP64_END_SIGNATURE = byteArrayOf(0x50, 0x4B, 0x06, 0x06)
    private val ZIP64_LOCATOR_SIGNATURE = byteArrayOf(0x50, 0x4B, 0x06, 0x07)
    private val SHA256_HEX = Regex("[0-9a-f]{64}")
    private val ASSIGNMENT = Regex("<string name=\"assigned_[0-9a-f]{64}\">[0-9a-fA-F]{64}</string>")
    private val EMPTY_PREFERENCES = Regex("\\s*<\\?xml[^<>]*\\?>\\s*<map\\s*(/>|>\\s*</map>)\\s*")
}
