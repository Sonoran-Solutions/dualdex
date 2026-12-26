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

    /** AtomicSaveFile gives each staging copy a fresh UUID. Exclude backup and provenance temps. */
    fun stagedBattery(rom: String): File? = File(files, "saves_v2/$rom").listFiles()?.singleOrNull {
        it.name.matches(Regex("""battery\.sav\.[0-9a-f-]{36}\.tmp"""))
    }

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
     * [asComment]. They contain ZIP end records whose comments end exactly where the archive does with
     * so many bytes cut off, as [endRecords] says: offset in the 5,000 bytes to bytes cut off. If
     * [matching], those in the last record also match the archive in every other field.
     *
     * An extra field consists of blocks of the sizes [blocks], and is in the local header too unless
     * [directoryOnly].
     */
    private fun withEndRecordsInDirectory(
        zip: ByteArray,
        endRecords: List<Pair<Int, Int>>,
        asComment: Boolean = false,
        matching: Boolean = true,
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
        val bytes = rezip(zip) { output, entry, write ->
            if (asComment) entry.comment = String(filler, Charsets.US_ASCII) else if (!directoryOnly) entry.extra = filler
            output.putNextEntry(entry)
            // The local header is written by now, the directory record is not.
            if (directoryOnly) entry.extra = filler
            write()
        }
        val lastFiller = bytes.size - 22 - filler.size
        check(bytes.copyOfRange(lastFiller, bytes.size - 22).contentEquals(filler))
        val end = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val (counts, directory) = end.getInt(bytes.size - 14) to end.getInt(bytes.size - 6)
        if (matching) for (at in endRecords.map { lastFiller + it.first }) {
            end.putInt(at + 8, counts).putInt(at + 12, at - directory).putInt(at + 16, directory)
        }
        // `ZipFile` would reject any other comment.
        check(!asComment || CloudBackupSnapshotCodec.decodeStrictUtf8(bytes.copyOfRange(lastFiller, bytes.size - 22)) != null)
        return bytes
    }

    /** The contents of [zip] written anew. [put] starts each entry, changed as it likes, and calls its last argument for the data. */
    private fun rezip(zip: ByteArray, put: (ZipOutputStream, ZipEntry, () -> Unit) -> Unit): ByteArray {
        val out = ByteArrayOutputStream()
        ZipInputStream(zip.inputStream()).use { input ->
            ZipOutputStream(out).use { output ->
                for (entry in generateSequence { input.nextEntry }) {
                    val copy = ZipEntry(entry.name).apply {
                        method = ZipEntry.STORED
                        size = entry.size
                        crc = entry.crc
                    }
                    put(output, copy) { input.copyTo(output) }
                    output.closeEntry()
                }
            }
        }
        return out.toByteArray()
    }

    /**
     * Complete ZIP archives of a valid manifest and the save [path], each with something in its
     * container that the snapshot codec never writes. None gets valid by cutting off 1, 22 or 40 bytes,
     * although most then end with, or in the comment of, what looks like their end record.
     */
    fun nonCanonicalArchives(path: String): Map<String, ByteArray> {
        // With a save of this size, the numbers in every end record below are valid UTF-8.
        val plain = archiveOf(path to bytes(UTF8_SAVE_BYTES, 7))
        val misleading = littleEndian(30) { putInt(0x06054b50).putInt(0).putShort(3).putShort(3).putInt(46).putInt(Int.MAX_VALUE) }
        // Their comments end at the cut. Those of the closing ones are empty, so they would overlap in one archive.
        val hiding = listOf(4920 to 1, 4960 to 22, 4880 to 40)
        val archives = linkedMapOf(
            "timestamps" to rezip(plain) { output, entry, write ->
                entry.time = 0 // Before 1980, which takes an extra field.
                output.putNextEntry(entry)
                write()
            },
            "short entry comments" to rezip(plain) { output, entry, write ->
                entry.comment = "x"
                output.putNextEntry(entry)
                write()
            },
            "entry comments" to withEndRecordsInDirectory(plain, emptyList(), asComment = true),
            "end records in comments" to withEndRecordsInDirectory(plain, hiding, asComment = true, matching = false),
            "end records in extra fields" to withEndRecordsInDirectory(plain, hiding),
            "end records in directory extra fields" to withEndRecordsInDirectory(plain, hiding, directoryOnly = true),
            "archive comment" to withArchiveComment(plain, byteArrayOf('x'.code.toByte())),
            "end record in archive comment" to withArchiveComment(plain, misleading),
            "zip64" to withZip64End(plain),
            "zip64, archive comment" to withArchiveComment(withZip64End(plain), misleading),
            "trailing garbage" to plain + bytes(5, 11),
            "trailing zeros" to plain + ByteArray(100)
        )
        for (cut in listOf(22, 40)) {
            val closing = listOf(5000 - cut to cut)
            archives["closing end record in comments, $cut"] = withEndRecordsInDirectory(plain, closing, asComment = true)
            for (directoryOnly in listOf(false, true)) for (blocks in listOf(listOf(5000), listOf(4982, 18), listOf(4990, 10))) {
                // Only an end record in front of the last block can stay in one piece.
                if (blocks.size > 1 && cut == 22) continue
                archives["closing end record in extra fields, $cut, $blocks, $directoryOnly"] =
                    withEndRecordsInDirectory(plain, closing, blocks = blocks, directoryOnly = directoryOnly)
            }
        }
        return archives
    }

    /** [zip], which has no comment, with this [comment]. */
    private fun withArchiveComment(zip: ByteArray, comment: ByteArray): ByteArray =
        zip.copyOf(zip.size - 2) + littleEndian(2) { putShort(comment.size.toShort()) } + comment

    private fun directoryRecords(zip: ByteArray): List<Int> {
        val fields = ByteBuffer.wrap(zip).order(ByteOrder.LITTLE_ENDIAN)
        val end = zip.size - 22
        val records = generateSequence(fields.getInt(end + 16)) { at ->
            at + 46 + fields.getShort(at + 28) + fields.getShort(at + 30) + fields.getShort(at + 32)
        }.takeWhile { it < end }.toList()
        check(records.size == fields.getShort(end + 10).toInt() && records.all { fields.getInt(it) == 0x02014b50 })
        return records
    }

    /** [zip], which has no archive comment, with its directory records in reverse order. That is just as valid. */
    fun withReversedDirectory(zip: ByteArray): ByteArray {
        val records = directoryRecords(zip)
        val reversed = records.zip(records.drop(1) + (zip.size - 22)) { from, to -> zip.copyOfRange(from, to) }.reversed()
        return reversed.fold(zip.copyOf(records.first())) { bytes, record -> bytes + record } + zip.copyOfRange(zip.size - 22, zip.size)
    }

    private fun littleEndian(size: Int, fill: ByteBuffer.() -> Unit): ByteArray =
        ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN).apply(fill).array()

    /** [zip], which has no comment, with ZIP64 end records and an end record that defers to them. */
    private fun withZip64End(zip: ByteArray): ByteArray {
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
     * [zip], which has no archive comment, with one length in its directory changed at a time. No other
     * byte differs, so every save and the end record are intact.
     */
    fun withDamagedDirectoryLengths(zip: ByteArray): Map<String, ByteArray> {
        val fields = ByteBuffer.wrap(zip).order(ByteOrder.LITTLE_ENDIAN)
        val damaged = LinkedHashMap<String, ByteArray>()
        for ((index, record) in directoryRecords(zip).withIndex()) {
            for ((name, field) in listOf("name" to 28, "extra" to 30, "comment" to 32)) {
                // For the last record, 22 leads exactly to the end of the archive and 23 beyond it.
                // As a block of an extra field, a directory record would have 517 bytes and an end record 1545.
                for (more in listOf(1, 4, 21, 22, 23, 517, 1545, 0x4000)) {
                    val length = (fields.getShort(record + field) + more).toShort()
                    damaged["record $index, $name +$more"] = zip.copyOf().also {
                        ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putShort(record + field, length)
                    }
                }
            }
        }
        return damaged
    }

    /**
     * [zip], which has no archive comment, with the signature of a local header instead of that of a
     * directory record: in each record, in all of them, and all over the directory. Nothing else differs.
     */
    fun withLocalSignaturesInDirectory(zip: ByteArray): Map<String, ByteArray> {
        val records = directoryRecords(zip)
        val signature = littleEndian(4) { putInt(0x04034b50) }
        fun signed(at: List<Int>) = zip.copyOf().also { bytes -> at.forEach { signature.copyInto(bytes, it) } }
        return records.withIndex().associate { (index, record) -> "signature $index" to signed(listOf(record)) } + mapOf(
            "every signature" to signed(records),
            "nothing but signatures" to zip.copyOf().also {
                for (at in records.first() until zip.size - 22) it[at] = signature[(at - records.first()) % 4]
            }
        )
    }

    /**
     * [zip], which has no archive comment, with a first local header that differs from its directory
     * record. `ZipFile` finds every save, and the size of the archive is the same.
     */
    fun withForgedLocalHeader(zip: ByteArray): Map<String, ByteArray> {
        val nameEnd = ByteBuffer.wrap(zip).order(ByteOrder.LITTLE_ENDIAN).getShort(26) + 30
        val extra = zip.copyOf().also {
            ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putShort(26, (nameEnd - 30 - 4).toShort()).putShort(28, 4)
                .putInt(nameEnd - 4, 0xCAFE)
        }
        // Everything behind the first name moves forward by one byte.
        val end = zip.size - 22
        val shifted = zip.copyOf().also {
            val fields = ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN)
            fields.putShort(26, (nameEnd - 30 - 1).toShort())
            for (record in directoryRecords(zip)) {
                val offset = fields.getInt(record + 42)
                if (offset > 0) fields.putInt(record + 42, offset - 1)
            }
        }
        val directory = directoryRecords(zip).first()
        val padding = ByteArray(1)
        val moved = shifted.copyOf().also {
            ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putInt(end + 16, directory - 1)
        }
        fun ByteArray.withoutNameEnd(until: Int) = copyOf(nameEnd - 1) + copyOfRange(nameEnd, until)
        return mapOf(
            "extra field" to extra,
            "short name, padded directory" to shifted.withoutNameEnd(directory) + padding + shifted.copyOfRange(directory, zip.size),
            "short name, trailing byte" to moved.withoutNameEnd(zip.size) + padding
        ).onEach { (label, bytes) -> check(bytes.size == zip.size) { label } }
    }

    /** [zip] with the complete local headers at [first] and [second], which must be equally long, swapped. */
    fun withSwappedLocalHeaders(zip: ByteArray, first: Int, second: Int): ByteArray {
        val fields = ByteBuffer.wrap(zip).order(ByteOrder.LITTLE_ENDIAN)
        val size = 30 + fields.getShort(first + 26)
        check(listOf(first, second).all { fields.getInt(it) == 0x04034b50 && 30 + fields.getShort(it + 26) == size })
        return zip.copyOf().also {
            zip.copyInto(it, first, second, second + size)
            zip.copyInto(it, second, first, first + size)
        }
    }

    /**
     * What [build] makes of two saves, the first of which contains a copy of the second with its local
     * header. The directory points to that copy, so `ZipFile` finds both saves, but the second itself
     * is damaged: once with its checksum intact, once without.
     */
    fun withNestedCopyOfDamagedSave(build: (ByteArray, ByteArray) -> ByteArray): Map<String, ByteArray> {
        val save = bytes(4096, 7)
        fun secondHeader(zip: ByteArray) = 30 + ByteBuffer.wrap(zip).order(ByteOrder.LITTLE_ENDIAN).getShort(26) + 9000
        val plain = build(bytes(9000, 3), save)
        val second = plain.copyOfRange(secondHeader(plain), secondHeader(plain) * 2 - 9000 + save.size)
        val zip = build(bytes(9000, 3).also { second.copyInto(it, 1000) }, save)
        val at = secondHeader(zip)
        check(zip.copyOfRange(at, at + second.size).contentEquals(second))
        val record = directoryRecords(zip).single { ByteBuffer.wrap(zip).order(ByteOrder.LITTLE_ENDIAN).getInt(it + 42) == at }
        ByteBuffer.wrap(zip).order(ByteOrder.LITTLE_ENDIAN).putInt(record + 42, at - 9000 + 1000)
        // CRC-32 is linear, so adding its own polynomial to the data does not change it.
        val polynomial = byteArrayOf(0x41, 0x06, 0x71, 0xDB.toByte(), 0x01)
        return mapOf("checksum differs" to byteArrayOf(1), "checksum matches" to polynomial).mapValues { (_, change) ->
            zip.copyOf().also { change.forEachIndexed { i, b -> it[at + second.size - 100 + i] = (it[at + second.size - 100 + i].toInt() xor b.toInt()).toByte() } }
        }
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

    private companion object {
        const val UTF8_SAVE_BYTES = 4147
    }
}
