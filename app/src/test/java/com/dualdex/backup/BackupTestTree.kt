package com.dualdex.backup

import com.dualdex.emulator.storage.RomSaveMetadata
import com.dualdex.emulator.storage.SaveStateFiles
import com.dualdex.nuzlocke.NuzlockeRunState
import com.dualdex.nuzlocke.NuzlockeStore
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.junit.Assume.assumeFalse

/** Synthetic app-private storage under a temp folder. Contains no ROM or real save bytes. */
internal class BackupTestTree(root: File) {
    val files = File(root, "files").apply { mkdirs() }
    val prefs = File(root, "shared_prefs").apply { mkdirs() }
    val snapshot get() = File(files, QuotaBackupSelection.CLOUD_SNAPSHOT_PATH)
    val status get() = CloudBackupStatus(files)

    fun rom(index: Int): String = CloudBackupSnapshotCodec.sha256("rom-$index".toByteArray())

    fun bytes(size: Int, seed: Int): ByteArray = ByteArray(size) { (it * 31 + seed).toByte() }

    fun file(path: String, bytes: ByteArray, modified: Long = 1_700_000_000_000): File = File(files, path).apply {
        parentFile!!.mkdirs()
        writeBytes(bytes)
        setLastModified(modified)
    }

    fun sparse(path: String, size: Long): File = File(files, path).apply {
        parentFile!!.mkdirs()
        RandomAccessFile(this, "rw").use { it.setLength(size) }
    }

    fun battery(rom: String, seed: Int = 1, size: Int = 4096, modified: Long = 1_700_000_000_000) =
        file("saves_v2/$rom/battery.sav", bytes(size, seed), modified)

    fun metadata(rom: String, name: String = "Game") =
        file("saves_v2/$rom/metadata.json", RomSaveMetadata(rom, name, createdAt = 1, updatedAt = 1).toJson().toByteArray())

    fun nuzlocke(rom: String) = check(NuzlockeStore(File(files, "nuzlocke")).save(rom, NuzlockeRunState(rom, enabled = true)))

    fun preference(name: String, body: String) = File(prefs, name).writeText(
        "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>\n$body\n</map>\n"
    )

    fun legacyCatalog(rom: String) = preference(
        "dualdex_legacy_catalog.xml", "    <string name=\"assigned_${"c".repeat(64)}\">$rom</string>"
    )

    /** What booting [rom] would auto-resume, by the same inputs as `SaveStateManager.loadNewestResumeState`. */
    fun bootState(rom: String): String? {
        val dir = File(files, "saves_v2/$rom")
        return SaveStateFiles.newestResumeState(dir, File(dir, SaveStateFiles.RESUME_BARRIER).lastModified())?.name
    }

    /** The bytes an encrypted cloud backup of this tree hands to Android. */
    fun cloudBackup(): ByteArray {
        var bytes: ByteArray? = null
        DualDexBackupPolicy(files, prefs).fullBackup(true, false, 0, { error("not a transfer") }) { bytes = it.readBytes() }
        return checkNotNull(bytes)
    }

    /** Delivers [bytes] the way the Android agent does. */
    fun cloudRestore(bytes: ByteArray) = DualDexBackupPolicy(files, prefs).run {
        restoreFile(bytes.inputStream(), bytes.size.toLong(), snapshot, false) { error("must be staged") }
        restoreFinished()
    }

    /** Delivers device-transfer files the way the Android agent does; each must be quarantined. */
    fun deviceRestore(modified: Long, vararg contents: Pair<String, ByteArray>) = DualDexBackupPolicy(files, prefs).run {
        for ((path, bytes) in contents) {
            restoreFile(bytes.inputStream(), bytes.size.toLong(), File(files, path), false, modified) { error("must be staged") }
        }
        restoreFinished()
    }

    /** A structurally perfect archive with arbitrary contents, which the production backup would refuse to pack. */
    fun archiveOf(vararg contents: Pair<String, ByteArray>): ByteArray {
        val file = File(files.parentFile, "forged/archive.zip")
        CloudBackupSnapshotCodec.build(contents.map { (path, bytes) -> source(path, bytes) }, file)
        return file.readBytes()
    }

    /**
     * What [build] makes of a 4,096-byte save containing two ZIP end records. The comment of one ends
     * exactly where the archive does without its last byte, that of the other where it does without
     * its own 22-byte end record.
     */
    fun withEndRecordsInSave(build: (ByteArray) -> ByteArray): ByteArray {
        val save = bytes(4096, 7)
        val plain = build(save)
        val start = String(plain, Charsets.ISO_8859_1).indexOf(String(save, Charsets.ISO_8859_1))
        check(start >= 0)
        val fields = ByteBuffer.wrap(save).order(ByteOrder.LITTLE_ENDIAN)
        for ((at, cut) in listOf(1000 to 1, 2000 to 22)) {
            val comment = plain.size - cut - (start + at + 22)
            check(comment in 0..0xFFFF)
            fields.putInt(at, 0x06054b50).putShort(at + 20, comment.toShort())
        }
        return build(save).also { check(it.size == plain.size) }
    }

    /**
     * [zip] with 5,000 more bytes in the directory record of every entry, as its extra field or its
     * [asComment]. They contain ZIP end records whose comments end exactly where the archive does
     * without its last byte, without its own end record, and cut off inside the last directory record,
     * or as [endRecords] says: their offsets in the 5,000 bytes, and how much is cut off. If [matching],
     * those in the last record also match the archive in every other field.
     *
     * An extra field consists of blocks of the sizes [blocks], and is in the local header too unless
     * [directoryOnly].
     */
    fun withEndRecordsInDirectory(
        zip: ByteArray,
        asComment: Boolean = false,
        endRecords: List<Pair<Int, Int>> = listOf(4920 to 1, 4960 to 22, 4880 to 40),
        // `ZipFile` rejects comments that are not UTF-8, which these numbers are only for some archives.
        matching: Boolean = !asComment,
        blocks: List<Int> = listOf(5000),
        directoryOnly: Boolean = false
    ): ByteArray {
        val filler = ByteArray(5000)
        val fields = ByteBuffer.wrap(filler).order(ByteOrder.LITTLE_ENDIAN)
        check(blocks.sum() == filler.size)
        if (!asComment) blocks.fold(0) { at, size ->
            fields.putShort(at, 0x7777).putShort(at + 2, (size - 4).toShort())
            at + size
        }
        for ((at, cut) in endRecords) {
            fields.putInt(at, 0x06054b50).putShort(at + 20, (filler.size - at - cut).toShort())
        }
        val out = ByteArrayOutputStream()
        ZipInputStream(zip.inputStream()).use { input ->
            ZipOutputStream(out).use { output ->
                for (entry in generateSequence { input.nextEntry }) {
                    val copy = ZipEntry(entry.name).apply {
                        method = ZipEntry.STORED
                        size = entry.size
                        crc = entry.crc
                        if (asComment) comment = String(filler, Charsets.US_ASCII) else if (!directoryOnly) extra = filler
                    }
                    output.putNextEntry(copy)
                    // The local header is written by now, the directory record is not.
                    if (directoryOnly) copy.extra = filler
                    input.copyTo(output)
                    output.closeEntry()
                }
            }
        }
        val bytes = out.toByteArray()
        val lastFiller = bytes.size - 22 - filler.size
        check(bytes.copyOfRange(lastFiller, bytes.size - 22).contentEquals(filler))
        val end = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val (counts, directory) = end.getInt(bytes.size - 14) to end.getInt(bytes.size - 6)
        if (matching) for (at in endRecords.map { lastFiller + it.first }) {
            end.putInt(at + 8, counts).putInt(at + 12, at - directory).putInt(at + 16, directory)
        }
        check(!asComment || CloudBackupSnapshotCodec.decodeStrictUtf8(bytes.copyOfRange(lastFiller, bytes.size - 22)) != null)
        return bytes
    }

    /**
     * [withEndRecordsInDirectory] whose end records have no comment, with how much must be cut off for
     * the archive to end with one of them. They would overlap, so each gets its own archive.
     */
    fun withClosingEndRecordInDirectory(zip: ByteArray): List<Pair<Int, ByteArray>> =
        listOf(false, true).flatMap { directoryOnly ->
            // 40 bytes less end right behind the first of two blocks, inside it, or inside the only one.
            listOf(22 to listOf(5000), 40 to listOf(5000), 40 to listOf(4982, 18), 40 to listOf(4990, 10)).map { (cut, blocks) ->
                cut to withEndRecordsInDirectory(
                    zip, endRecords = listOf(5000 - cut to cut), blocks = blocks, directoryOnly = directoryOnly
                )
            }
        }

    /**
     * [withEndRecordsInDirectory] made of the save [path], with the last extra field, or the last
     * comment, 80 bytes too short according to its record. That leads to an end record in the rest of
     * it which matches the archive but for its last byte. Every save and the real end record are intact.
     */
    fun withLengthLeadingToAnEndRecord(path: String): Map<String, ByteArray> =
        mapOf("extra" to 30, "comment" to 32).mapValues { (name, field) ->
            // With a save of this size, the numbers in the end record are valid UTF-8.
            withEndRecordsInDirectory(
                archiveOf(path to bytes(4147, 7)), asComment = name == "comment", endRecords = listOf(4920 to 1), matching = true
            ).also { setLastDirectoryLength(it, field, 4920) }
        }

    /** Changes the length at [field] of the last directory record of [zip], which was 5,000, to [length]. */
    fun setLastDirectoryLength(zip: ByteArray, field: Int, length: Int) {
        val fields = ByteBuffer.wrap(zip).order(ByteOrder.LITTLE_ENDIAN)
        val record = zip.size - 22 - 5000 - CloudBackupSnapshotCodec.MANIFEST_DIGEST_ENTRY.length - 46
        check(fields.getInt(record) == 0x02014b50 && fields.getShort(record + field).toInt() == 5000)
        fields.putShort(record + field, length.toShort())
    }

    fun littleEndian(size: Int, fill: ByteBuffer.() -> Unit): ByteArray =
        ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN).apply(fill).array()

    /** [zip], which has no comment, with ZIP64 end records and an end record that defers to them. */
    fun withZip64End(zip: ByteArray): ByteArray {
        val end = zip.size - 22
        val old = ByteBuffer.wrap(zip).order(ByteOrder.LITTLE_ENDIAN)
        check(old.getInt(end) == 0x06054b50)
        val count = old.getShort(end + 10).toLong()
        val zip64End = littleEndian(56) {
            putInt(0x06064b50).putLong(44).putShort(45).putShort(45).putInt(0).putInt(0)
            putLong(count).putLong(count).putLong(old.getInt(end + 12).toLong()).putLong(old.getInt(end + 16).toLong())
        }
        val locator = littleEndian(20) { putInt(0x07064b50).putInt(0).putLong(end.toLong()).putInt(1) }
        val newEnd = littleEndian(22) { putInt(0x06054b50).putInt(0).putShort(-1).putShort(-1).putInt(-1).putInt(-1).putShort(0) }
        return zip.copyOf(end) + zip64End + locator + newEnd
    }

    /**
     * [zip], which has no archive comment and no ZIP64 end records, with one length in its directory changed
     * at a time. No other byte differs, so every save and the end record are intact.
     */
    fun withDamagedDirectoryLengths(zip: ByteArray): Map<String, ByteArray> {
        val fields = ByteBuffer.wrap(zip).order(ByteOrder.LITTLE_ENDIAN)
        val end = zip.size - 22
        val records = generateSequence(fields.getInt(end + 16)) { at ->
            at + 46 + fields.getShort(at + 28) + fields.getShort(at + 30) + fields.getShort(at + 32)
        }.takeWhile { it < end }.toList()
        check(records.size == fields.getShort(end + 10).toInt() && records.all { fields.getInt(it) == 0x02014b50 })
        val damaged = LinkedHashMap<String, ByteArray>()
        for ((index, record) in records.withIndex()) {
            for ((name, field) in listOf("name" to 28, "extra" to 30, "comment" to 32)) {
                // For the last record, 22 leads exactly to the end of the archive and 23 beyond it. So does 98 [withZip64End].
                // As a block of an extra field, a directory record would have 517 bytes and an end record 1545.
                for (more in listOf(1, 4, 21, 22, 23, 98, 517, 1545, 0x4000)) {
                    val length = (fields.getShort(record + field) + more).toShort()
                    damaged["record $index, $name +$more"] = zip.copyOf().also {
                        ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putShort(record + field, length)
                    }
                }
            }
        }
        return damaged
    }

    fun source(path: String, bytes: ByteArray, modified: Long = 1_700_000_000_000) =
        CloudBackupSnapshotCodec.Source(path, bytes.size.toLong(), modified) { bytes }

    /** Runs [block] while this process may neither read nor enter [file]. */
    fun withoutAccess(file: File, block: () -> Unit) {
        val permissions = Files.getPosixFilePermissions(file.toPath())
        Files.setPosixFilePermissions(file.toPath(), emptySet())
        try {
            assumeFalse("root ignores file permissions", Files.isReadable(file.toPath()))
            block()
        } finally {
            Files.setPosixFilePermissions(file.toPath(), permissions)
        }
    }

    /**
     * Runs [block] while the access to [file] through `ZipFile` after [skip] successful ones fails
     * with [error]: once, like after a brief I/O error, or from then on if [lasting]. Reading the
     * file any other way works all along.
     */
    fun <T> withZipFault(
        file: File,
        skip: Int = 0,
        error: () -> Throwable = { ZipException("error reading zip file") },
        lasting: Boolean = false,
        block: () -> T
    ): T {
        var accesses = 0
        CloudBackupSnapshotCodec.zipAccessHook = {
            if (it == file) {
                val access = accesses++
                if (access == skip || lasting && access > skip) throw error()
            }
        }
        try {
            return block().also { check(accesses > skip) { "the fault never happened" } }
        } finally {
            CloudBackupSnapshotCodec.zipAccessHook = null
        }
    }

    /** Every regular file below the app storage with its content digest. */
    fun digests(root: File = files): Map<String, String> = root.walkTopDown().filter { it.isFile }
        .associate { it.relativeTo(root).path to CloudBackupSnapshotCodec.sha256(it.readBytes()) }
}
