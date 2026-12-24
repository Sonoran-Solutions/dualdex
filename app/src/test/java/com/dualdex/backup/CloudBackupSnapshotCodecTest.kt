package com.dualdex.backup

import com.dualdex.backup.CloudBackupSnapshotCodec.InvalidSnapshotException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipError
import java.util.zip.ZipException
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class CloudBackupSnapshotCodecTest {
    @get:Rule val temp = TemporaryFolder()
    private lateinit var tree: BackupTestTree
    private lateinit var archive: File
    private val rom get() = tree.rom(1)

    @Before fun setUp() {
        tree = BackupTestTree(temp.root)
        archive = tree.snapshot
    }

    private fun sources() = listOf(
        tree.source("saves_v2/$rom/battery.sav", tree.bytes(4096, 7), 1_000),
        tree.source("saves_v2/$rom/quicksave.state", tree.bytes(9000, 3), 2_000),
        tree.source(QuotaBackupSelection.LEGACY_CATALOG_PATH, "x".toByteArray(), 3_000)
    )

    private fun build() = CloudBackupSnapshotCodec.build(sources(), archive)

    /** Writes an arbitrary archive, bypassing the encoder. */
    private fun forge(entries: List<Pair<String, ByteArray>>, deflate: Set<String> = emptySet()): File {
        val file = temp.newFile()
        ZipOutputStream(file.outputStream()).use { zip ->
            for ((name, bytes) in entries) {
                zip.putNextEntry(ZipEntry(name).apply {
                    if (name !in deflate) {
                        method = ZipEntry.STORED
                        size = bytes.size.toLong()
                        crc = CRC32().apply { update(bytes) }.value
                    }
                })
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return file
    }

    /** A structurally perfect archive around [manifest], including a matching digest. */
    private fun forgeWithManifest(
        manifest: String, payload: List<Pair<String, ByteArray>>, deflate: Set<String> = emptySet()
    ) = forge(
        payload + listOf(
            CloudBackupSnapshotCodec.MANIFEST_ENTRY to manifest.toByteArray(),
            CloudBackupSnapshotCodec.MANIFEST_DIGEST_ENTRY to
                CloudBackupSnapshotCodec.sha256(manifest.toByteArray()).toByteArray()
        ), deflate
    )

    private fun manifestFor(vararg payload: Pair<String, ByteArray>) = String(
        CloudBackupSnapshotCodec.encodeManifest(payload.map { (path, bytes) ->
            CloudBackupSnapshotCodec.Entry(path, bytes.size.toLong(), CloudBackupSnapshotCodec.sha256(bytes), 5)
        })
    )

    private fun assertRejected(file: File, message: String? = null) {
        val error = assertThrows(InvalidSnapshotException::class.java) { CloudBackupSnapshotCodec.verify(file) }
        if (message != null) assertEquals(message, error.message)
    }

    @Test fun roundTripIsVerifiedAndDeterministic() {
        val built = build()
        val first = archive.readBytes()
        assertEquals(built, CloudBackupSnapshotCodec.verify(archive))
        assertEquals(listOf(1, 2, 1), built.entries.map { it.pathClass.category.tier })
        assertEquals(rom, built.entries.first().pathClass.romSha256)
        assertArrayEquals(tree.bytes(4096, 7), CloudBackupSnapshotCodec.readEntry(archive, built.entries.first()))
        build()
        assertArrayEquals(first, archive.readBytes())
        assertEquals(listOf(archive.name), archive.parentFile!!.list()!!.toList())
    }

    @Test fun overheadConstantCoversRealHeadersAndManifestLines() {
        val sources = (1..200).map { tree.source("saves_v2/${tree.rom(it)}/quicksave.state", byteArrayOf(1), Long.MAX_VALUE / 2) }
        CloudBackupSnapshotCodec.build(sources, archive)
        assertTrue(archive.length() < 200 * (1 + CloudBackupSnapshotCodec.ENTRY_OVERHEAD_BYTES))
    }

    @Test fun failedBuildKeepsPreviousArchiveAndLeavesNoTempFile() {
        build()
        val before = archive.readBytes()
        val failing = sources() + CloudBackupSnapshotCodec.Source("saves_v2/$rom/slot_1.state", 5, 1) { throw IOException("gone") }
        assertThrows(IOException::class.java) { CloudBackupSnapshotCodec.build(failing, archive) }
        val changed = listOf(CloudBackupSnapshotCodec.Source("saves_v2/$rom/battery.sav", 5, 1) { ByteArray(6) })
        assertThrows(IOException::class.java) { CloudBackupSnapshotCodec.build(changed, archive) }
        assertThrows(IOException::class.java) { CloudBackupSnapshotCodec.build(sources(), archive, maxArchiveBytes = 100) }
        assertArrayEquals(before, archive.readBytes())
        assertEquals(listOf(archive.name), archive.parentFile!!.list()!!.toList())
    }

    @Test fun directorySwappedForAnIdenticalLookingOneIsNoticed() {
        val directory = archive.parentFile!!
        val moved = File(temp.root, "moved")
        val decoy = temp.newFolder("decoy")
        // The path still leads to a perfectly valid archive of the same name, just not to the one being built.
        build()
        val valid = archive.readBytes()
        var temporary = ""
        CloudBackupSnapshotCodec.temporaryCreatedHook = {
            temporary = it
            assertTrue(directory.renameTo(moved))
            Files.createSymbolicLink(directory.toPath(), decoy.toPath())
            File(decoy, it).writeBytes(valid)
        }
        try {
            assertEquals("Snapshot self-check failed", assertThrows(IOException::class.java) { build() }.message)
        } finally {
            CloudBackupSnapshotCodec.temporaryCreatedHook = null
        }
        assertArrayEquals(valid, File(decoy, temporary).readBytes())
        assertEquals(listOf(archive.name), moved.list()!!.toList())
    }

    @Test fun metadataAndManifestMustBeStrictJson() {
        val metadata = com.dualdex.emulator.storage.RomSaveMetadata(rom, "Game").toJson()
        val path = "saves_v2/$rom/metadata.json"
        assertTrue(CloudBackupSnapshotCodec.isContentValid(path, metadata.toByteArray()))
        for (bad in listOf(metadata.replace("\"sha256\"", "sha256"), "$metadata //", metadata.trimEnd().dropLast(1) + ",}")) {
            assertFalse(bad, CloudBackupSnapshotCodec.isContentValid(path, bad.toByteArray()))
        }
        val payload = "saves_v2/$rom/battery.sav" to byteArrayOf(1)
        assertRejected(forgeWithManifest(manifestFor(payload).replace("\"format\"", "format"), listOf(payload)), "Snapshot is malformed")
    }

    @Test fun malformedUtf8IsNeverReplacedAndAccepted() {
        fun damaged(text: String) = text.toByteArray(Charsets.ISO_8859_1).also { assertTrue(0xFF.toByte() in it) }
        assertEquals("Pok\u00e9", CloudBackupSnapshotCodec.decodeStrictUtf8("Pok\u00e9".toByteArray()))
        for (bad in listOf(byteArrayOf(-1), byteArrayOf(0xC3.toByte()), byteArrayOf(0xC0.toByte(), 0x80.toByte()), byteArrayOf(0xED.toByte(), 0xA0.toByte(), 0x80.toByte()))) {
            assertNull(CloudBackupSnapshotCodec.decodeStrictUtf8(bad))
        }
        val metadata = com.dualdex.emulator.storage.RomSaveMetadata(rom, "Game").toJson().replace("Game", "Gam\u00ff")
        val path = "saves_v2/$rom/metadata.json"
        assertTrue(CloudBackupSnapshotCodec.isContentValid(path, metadata.toByteArray()))
        assertFalse(CloudBackupSnapshotCodec.isContentValid(path, damaged(metadata)))
        assertNull(CloudBackupSnapshotCodec.readMetadata(damaged(metadata), rom))
        val payload = "saves_v2/$rom/battery.sav" to byteArrayOf(1)
        val manifest = damaged(manifestFor(payload).replace("DDCS", "DDC\u00ff"))
        assertRejected(forge(listOf(
            payload, CloudBackupSnapshotCodec.MANIFEST_ENTRY to manifest,
            CloudBackupSnapshotCodec.MANIFEST_DIGEST_ENTRY to CloudBackupSnapshotCodec.sha256(manifest).toByteArray()
        )), "Snapshot is malformed")
    }

    @Test fun buildRefusesSymlinkedDirectoryAndUnlistedPaths() {
        val outside = temp.newFolder("outside")
        Files.createSymbolicLink(archive.parentFile!!.toPath(), outside.toPath())
        assertThrows(IOException::class.java) { build() }
        assertTrue(outside.list()!!.isEmpty())
        Files.delete(archive.parentFile!!.toPath())
        assertThrows(IOException::class.java) {
            CloudBackupSnapshotCodec.build(listOf(tree.source("rom_cache/$rom.gba", byteArrayOf(1))), archive)
        }
        assertFalse(archive.exists())
    }

    @Test fun everySingleBitFlipInSaveManifestOrDigestIsRejected() {
        build()
        val original = archive.readBytes()
        val text = String(original, Charsets.ISO_8859_1)
        val battery = text.indexOf(String(tree.bytes(4096, 7), Charsets.ISO_8859_1))
        val manifest = text.indexOf("{\"format\"")
        val digest = text.indexOf(CloudBackupSnapshotCodec.verify(archive).sha256)
        for (offset in listOf(battery, battery + 4095, manifest + 40, manifest + 300, digest, digest + 63)) {
            for (bit in 0..7) {
                val tampered = original.copyOf().also { it[offset] = (it[offset].toInt() xor (1 shl bit)).toByte() }
                assertRejected(temp.newFile().apply { writeBytes(tampered) })
            }
        }
    }

    @Test fun contentSwappedWithValidZipChecksumFailsItsDigest() {
        val path = "saves_v2/$rom/battery.sav"
        assertRejected(
            forgeWithManifest(manifestFor(path to byteArrayOf(1, 2)), listOf(path to byteArrayOf(1, 3))),
            "Snapshot entry digest mismatch"
        )
    }

    @Test fun truncationAtAnyPointIsRejected() {
        build()
        val bytes = archive.readBytes()
        for (length in listOf(0, 1, 100, bytes.size / 2, bytes.size - 30, bytes.size - 1)) {
            assertRejected(temp.newFile().apply { writeBytes(bytes.copyOf(length)) })
        }
    }

    @Test fun traversalAbsoluteWindowsAndNulPathsAreRejected() {
        for (path in listOf("../evil", "/etc/evil", "saves_v2\\\\$rom\\\\battery.sav", "saves_v2/$rom/../../evil", "a\\u0000b")) {
            val good = "saves_v2/$rom/battery.sav"
            val manifest = manifestFor(good to byteArrayOf(1)).replace(good, path)
            assertRejected(forgeWithManifest(manifest, listOf("evil" to byteArrayOf(1))), "Snapshot entry path is not allowlisted")
        }
        // A listed manifest does not hide an extra traversal entry in the ZIP itself.
        val path = "saves_v2/$rom/battery.sav"
        assertRejected(forgeWithManifest(manifestFor(path to byteArrayOf(1)), listOf(path to byteArrayOf(1), "../evil" to byteArrayOf(1))))
    }

    @Test fun duplicateArchiveEntriesAreRejected() {
        val path = "saves_v2/$rom/battery.sav"
        val twin = "saves_v2/$rom/bbttery.sav"
        val file = forgeWithManifest(manifestFor(path to byteArrayOf(1)), listOf(path to byteArrayOf(1), twin to byteArrayOf(1)))
        // ZipOutputStream refuses duplicates, so rename the twin in both headers.
        file.writeBytes(String(file.readBytes(), Charsets.ISO_8859_1).replace(twin, path).toByteArray(Charsets.ISO_8859_1))
        assertEquals(4, ZipFile(file).use { it.size() })
        assertRejected(file, "Snapshot has a duplicate entry")
    }

    @Test fun manifestListingOneStoredEntryTwiceIsRejected() {
        val entry = "saves_v2/$rom/battery.sav" to byteArrayOf(1)
        CloudBackupSnapshotCodec.verify(forgeWithManifest(manifestFor(entry), listOf(entry)))
        assertRejected(forgeWithManifest(manifestFor(entry, entry), listOf(entry)), "Snapshot manifest lists a path twice")
    }

    @Test fun compressedBombsAndOversizedDataAreRejectedBeforeInflation() {
        val path = "saves_v2/$rom/quicksave.state"
        val bomb = ByteArray(64 * 1024 * 1024)
        val file = forgeWithManifest(manifestFor(path to byteArrayOf(1)), listOf(path to bomb), deflate = setOf(path))
        assertTrue(file.length() < 1024 * 1024)
        assertRejected(file, "Snapshot entry is compressed or inconsistent")

        val battery = "saves_v2/$rom/battery.sav"
        val tooBig = ByteArray(QuotaBackupSelection.Category.CANONICAL_BATTERY.maxEntryBytes + 1)
        assertRejected(forgeWithManifest(manifestFor(battery to tooBig), listOf(battery to tooBig)), "Snapshot manifest entry is out of range")
        // The manifest understates the stored size.
        assertRejected(forgeWithManifest(manifestFor(battery to byteArrayOf(1)), listOf(battery to ByteArray(5000))))
        build()
        assertThrows(InvalidSnapshotException::class.java) {
            CloudBackupSnapshotCodec.verify(archive, maxArchiveBytes = archive.length() - 1)
        }
    }

    @Test fun malformedManifestsAreRejected() {
        val path = "saves_v2/$rom/battery.sav"
        val payload = listOf(path to byteArrayOf(1))
        val good = manifestFor(path to byteArrayOf(1))
        CloudBackupSnapshotCodec.verify(forgeWithManifest(good, payload))
        val corrupt = listOf(
            "", "{", "[]", "not json", "{\"entries\":" + "[".repeat(200_000),
            good.replace("\"schemaVersion\":1", "\"schemaVersion\":2"),
            good.replace("DDCS", "XXXX"),
            good.replace("\"tier\":1", "\"tier\":2"),
            good.replace("\"totalBytes\":1", "\"totalBytes\":2"),
            good.replace("\"modifiedAtMs\":5", "\"modifiedAtMs\":-5"),
            good.replace("\"romSha256\":\"$rom\"", "\"romSha256\":\"${tree.rom(2)}\""),
            good.replace("\"magic\"", "\"extra\":1,\"magic\""),
            good.replace(Regex("\"entries\":\\[[^]]*]"), "\"entries\":[]")
        )
        corrupt.forEach { assertRejected(forgeWithManifest(it, payload)) }
        assertRejected(forge(payload + (CloudBackupSnapshotCodec.MANIFEST_ENTRY to good.toByteArray())), "Snapshot entry is missing")
        assertRejected(forgeWithManifest(good, emptyList()), "Snapshot entries do not match the manifest")
    }

    @Test fun symlinkedArchiveIsRejected() {
        build()
        val link = File(temp.root, "link.zip")
        Files.createSymbolicLink(link.toPath(), archive.toPath())
        assertRejected(link, "Snapshot is not a regular file")
    }

    /** Fails without claiming that the archive is damaged, and without naming its path. */
    private fun assertUnreadable(file: File, entry: CloudBackupSnapshotCodec.Entry) {
        for (read in listOf({ CloudBackupSnapshotCodec.verify(file) }, { CloudBackupSnapshotCodec.readEntry(file, entry) })) {
            val error = assertThrows(IOException::class.java) { read() }
            assertFalse(error is InvalidSnapshotException)
            assertEquals("Snapshot could not be read", error.message)
        }
    }

    @Test fun archiveThatCannotBeReadIsNotCalledDamaged() {
        val built = build()
        val entry = built.entries.first()
        assertUnreadable(File(temp.root, "missing.zip"), entry)
        tree.withoutAccess(archive) { assertUnreadable(archive, entry) }
        tree.withoutAccess(archive.parentFile!!) { assertUnreadable(archive, entry) }
        assertEquals(built, CloudBackupSnapshotCodec.verify(archive))
    }

    @Test fun zipErrorCausedByAFailedReadIsNotCalledDamage() {
        // Opens as a regular file of size 0, which ZipFile calls an empty archive, but reading it fails with EIO.
        val file = File("/proc/self/mem")
        assumeTrue(Files.isReadable(file.toPath()))
        assertThrows(ZipException::class.java) { ZipFile(file) }
        assertUnreadable(file, build().entries.first())
    }

    private val zipErrors = listOf<() -> Throwable>(
        { ZipException("error reading zip file") }, { EOFException() }, { IllegalStateException() },
        { ZipError("jzentry == 0") }, { InvalidSnapshotException("Snapshot entry is missing") }
    )

    private fun assertInconclusive(label: String, read: () -> Unit) {
        val thrown = assertThrows(label, IOException::class.java) { read() }
        assertFalse(label, thrown is InvalidSnapshotException)
        assertEquals(label, "Snapshot could not be read", thrown.message)
    }

    /** Every error at every access through `ZipFile`, passing or [lasting], leaves the sound [archive] alone. */
    private fun assertZipErrorsAreInconclusive(label: String, built: CloudBackupSnapshotCodec.Manifest, lasting: Boolean) {
        val before = archive.readBytes()
        for ((index, error) in zipErrors.withIndex()) {
            // Opening the archive, then reading each entry, the manifest and its digest.
            for (skip in 0..2 + built.entries.size) assertInconclusive("$label verify $index/$skip") {
                tree.withZipFault(archive, skip, error, lasting) { CloudBackupSnapshotCodec.verify(archive) }
            }
            for (skip in 0..1) assertInconclusive("$label readEntry $index/$skip") {
                tree.withZipFault(archive, skip, error, lasting) { CloudBackupSnapshotCodec.readEntry(archive, built.entries.first()) }
            }
        }
        assertArrayEquals(before, archive.readBytes())
    }

    @Test fun passingZipErrorOnAGoodArchiveIsNotCalledDamage() {
        val built = build()
        assertZipErrorsAreInconclusive("stored", built, lasting = false)
        assertEquals(built, CloudBackupSnapshotCodec.verify(archive))
    }

    /** `ZipFile` never works here, so only the copy in memory can tell that the archive is sound. */
    @Test fun lastingZipErrorOnAGoodArchiveIsNotCalledDamage() {
        val built = build()
        assertZipErrorsAreInconclusive("stored", built, lasting = true)
        assertEquals(built, CloudBackupSnapshotCodec.verify(archive))
    }

    /** [zip], which has no comment, with one that contains the signature and fields of another end record. */
    private fun withMisleadingComment(zip: ByteArray): ByteArray {
        val comment = tree.littleEndian(30) { putInt(0x06054b50).putInt(0).putShort(3).putShort(3).putInt(46).putInt(Int.MAX_VALUE) }
        return zip.copyOf(zip.size - 2) + tree.littleEndian(2) { putShort(comment.size.toShort()) } + comment
    }

    @Test fun zipErrorOnAnUnusualButGoodArchiveIsNotCalledDamage() {
        val built = build()
        val plain = archive.readBytes()
        for ((label, bytes) in listOf("zip64" to tree.withZip64End(plain), "comment" to withMisleadingComment(plain))) {
            archive.writeBytes(bytes)
            // Whether `ZipFile` accepts these is up to the Java version. That they are sound is not.
            try {
                assertEquals(label, built, CloudBackupSnapshotCodec.verify(archive))
            } catch (e: IOException) {
                assertFalse(label, e is InvalidSnapshotException)
            }
            for (lasting in listOf(false, true)) assertZipErrorsAreInconclusive(label, built, lasting)
        }
    }

    /** The reverse: `ZipFile` ignores the checksum in front of an entry, reading front to back does not. */
    @Test fun passingZipErrorOnAnArchiveOnlyZipFileAcceptsIsNotCalledDamage() {
        val built = build()
        archive.writeBytes(archive.readBytes().also { it[14] = (it[14].toInt() xor 1).toByte() })
        assumeTrue(runCatching { CloudBackupSnapshotCodec.verify(archive) }.isSuccess)
        assertZipErrorsAreInconclusive("local checksum", built, lasting = false)
    }

    @Test fun entryThatAGoodArchiveDoesNotContainIsNotCalledDamage() {
        val built = build()
        val before = archive.readBytes()
        val entry = built.entries.first()
        val stale = mapOf(
            "missing" to entry.copy(relativePath = "saves_v2/${tree.rom(2)}/battery.sav"),
            "digest" to entry.copy(sha256 = "0".repeat(64)),
            "shorter" to entry.copy(sizeBytes = entry.sizeBytes - 1),
            "longer" to entry.copy(sizeBytes = entry.sizeBytes + 1)
        )
        for ((label, wanted) in stale) {
            assertInconclusive(label) { CloudBackupSnapshotCodec.readEntry(archive, wanted) }
            for (lasting in listOf(false, true)) assertInconclusive("$label, lasting=$lasting") {
                tree.withZipFault(archive, lasting = lasting) { CloudBackupSnapshotCodec.readEntry(archive, wanted) }
            }
        }
        assertArrayEquals(before, archive.readBytes())
        assertEquals(built, CloudBackupSnapshotCodec.verify(archive))
        // The same request does reveal damage when the archive itself has any.
        archive.writeBytes(before.also { it[200] = (it[200].toInt() xor 1).toByte() })
        assertThrows(InvalidSnapshotException::class.java) { CloudBackupSnapshotCodec.readEntry(archive, stale.getValue("missing")) }
    }

    @Test fun zipErrorOnADamagedArchiveIsStillCalledDamage() {
        val built = build()
        val good = archive.readBytes()
        val path = "saves_v2/$rom/battery.sav"
        val payload = path to byteArrayOf(1)
        val twin = "saves_v2/$rom/bbttery.sav"
        val duplicate = forgeWithManifest(manifestFor(payload), listOf(payload, twin to byteArrayOf(1))).readBytes()
        val damaged = mapOf(
            "empty" to byteArrayOf(),
            "garbage" to tree.bytes(5000, 11),
            "text" to "not a zip".toByteArray(),
            "half" to good.copyOf(good.size / 2),
            "without end record" to good.copyOf(good.size - 22),
            "one byte short" to good.copyOf(good.size - 1),
            "changed save" to good.copyOf().also { it[200] = (it[200].toInt() xor 1).toByte() },
            "changed save, valid checksum" to
                forgeWithManifest(manifestFor(path to byteArrayOf(1, 2)), listOf(path to byteArrayOf(1, 3))).readBytes(),
            "malformed manifest" to forgeWithManifest("{", listOf(payload)).readBytes(),
            "duplicate entry" to String(duplicate, Charsets.ISO_8859_1).replace(twin, path).toByteArray(Charsets.ISO_8859_1),
            "traversal entry" to forgeWithManifest(manifestFor(payload), listOf(payload, "../evil" to byteArrayOf(1))).readBytes(),
            "traversal in manifest" to forgeWithManifest(
                manifestFor(payload).replace(path, "saves_v2/$rom/../../evil"), listOf("saves_v2/$rom/../../evil" to byteArrayOf(1))
            ).readBytes(),
            "compressed entry" to forgeWithManifest(manifestFor(payload), listOf(payload), deflate = setOf(path)).readBytes()
        )
        fun assertDamaged(label: String, limit: Long = CloudBackupSnapshotCodec.MAX_ARCHIVE_BYTES) {
            val reads = listOf(
                { CloudBackupSnapshotCodec.verify(archive, limit) },
                { CloudBackupSnapshotCodec.verify(archive, limit, requireValidContent = true) }
            )
            for (read in reads) {
                assertThrows(label, InvalidSnapshotException::class.java) { read() }
                for (lasting in listOf(false, true)) assertThrows("$label, lasting=$lasting", InvalidSnapshotException::class.java) {
                    tree.withZipFault(archive, lasting = lasting) { read() }
                }
            }
            assertThrows(label, InvalidSnapshotException::class.java) {
                tree.withZipFault(archive) { CloudBackupSnapshotCodec.readEntry(archive, built.entries.first(), limit) }
            }
        }
        for ((label, bytes) in damaged) {
            archive.writeBytes(bytes)
            assertDamaged(label)
        }
        archive.writeBytes(good)
        assertDamaged("oversized", limit = good.size - 1L)
        assertEquals(built, CloudBackupSnapshotCodec.verify(archive, good.size.toLong()))
    }

    @Test fun endRecordInsideAnEntryNeverHidesACutOffArchive() {
        val path = "saves_v2/$rom/battery.sav"
        val archives = mapOf(
            "built" to tree.withEndRecordsInSave { save ->
                CloudBackupSnapshotCodec.build(listOf(tree.source(path, save)) + sources().drop(1), archive)
                archive.readBytes()
            },
            "extra fields" to tree.withEndRecordsInSave { save -> tree.withEndRecordsInDirectory(tree.archiveOf(path to save)) },
            "comments" to tree.withEndRecordsInDirectory(tree.archiveOf(path to tree.bytes(4096, 7)), asComment = true)
        )
        for ((label, good) in archives) {
            archive.writeBytes(good)
            val built = CloudBackupSnapshotCodec.verify(archive)
            for (lasting in listOf(false, true)) assertZipErrorsAreInconclusive(label, built, lasting)
            for (cut in listOf(1, 22, 40)) {
                archive.writeBytes(good.copyOf(good.size - cut))
                val reads = listOf(
                    { CloudBackupSnapshotCodec.verify(archive) },
                    { CloudBackupSnapshotCodec.readEntry(archive, built.entries.first()) }
                )
                for (read in reads) {
                    assertThrows("$label, $cut", InvalidSnapshotException::class.java) { read() }
                    assertThrows("$label, $cut, fault", InvalidSnapshotException::class.java) {
                        tree.withZipFault(archive, lasting = true) { read() }
                    }
                }
            }
        }
    }

    /** Every save in it is intact, so it must never be given up as damaged. */
    @Test fun damageToTheZipDirectoryAloneIsNotCalledDamage() {
        val built = build()
        val good = archive.readBytes()
        val fields = ByteBuffer.wrap(good).order(ByteOrder.LITTLE_ENDIAN)
        val first = fields.getInt(good.size - 6)
        val second = first + 46 + fields.getShort(first + 28) + fields.getShort(first + 30) + fields.getShort(first + 32)
        for (record in listOf(first, second)) {
            assertEquals(0x02014b50, fields.getInt(record))
            archive.writeBytes(good.copyOf().also { it[record] = 0 })
            assertThrows(ZipException::class.java) { ZipFile(archive) }
            assertUnreadable(archive, built.entries.first())
        }
    }

    @Test fun damagedLengthInTheZipDirectoryIsNotCalledDamage() {
        val entry = build().entries.first()
        val good = archive.readBytes()
        val damaged = tree.withDamagedDirectoryLengths(good)
        assertEquals((sources().size + 2) * 27, damaged.size)
        assertTrue("record 4, comment +1" in damaged)
        val payload = "saves_v2/$rom/battery.sav" to tree.bytes(4096, 7)
        val directories = mapOf(
            "comments" to tree.withEndRecordsInDirectory(tree.archiveOf(payload), asComment = true),
            "extra fields" to tree.withEndRecordsInDirectory(tree.archiveOf(payload))
        ).mapValues { tree.withDamagedDirectoryLengths(it.value) }
        assertTrue(directories.values.all { it.size == 3 * 27 })
        val all = (directories + ("built" to damaged)).flatMap { (directory, archives) ->
            archives.flatMap { (label, bytes) ->
                listOf("$directory, $label" to bytes, "$directory, zip64, $label" to tree.withZip64End(bytes))
            }
        }.toMap()
        for ((label, bytes) in all) {
            archive.writeBytes(bytes)
            // `ZipFile` may ignore the damage, depending on the Java version. Without it, only the copy in memory is left.
            for (read in listOf({ CloudBackupSnapshotCodec.verify(archive) }, { CloudBackupSnapshotCodec.readEntry(archive, entry) })) {
                try {
                    read()
                } catch (e: IOException) {
                    assertFalse(label, e is InvalidSnapshotException)
                }
                assertInconclusive(label) { tree.withZipFault(archive, lasting = true) { read() } }
            }
        }
        // What reviews of the last record's comment length reproduced, without any fault.
        val reproduced = listOf("built, record 4, comment +1", "built, zip64, record 4, comment +98") +
            listOf(1, 22, 23).map { "comments, record 2, comment +$it" }
        for (label in reproduced) {
            archive.writeBytes(all.getValue(label))
            assertUnreadable(archive, entry)
        }
    }

    /** A shorter extra field or comment can also end at what looks like an end record in the rest of it. */
    @Test fun damagedLengthThatLeadsToAnEndRecordInTheDirectoryIsNotCalledDamage() {
        val entry = build().entries.first()
        val good = tree.withEndRecordsInDirectory(archive.readBytes(), asComment = true)
        val shortened = listOf(4880, 4920, 4960).associate { at ->
            assertEquals(0x06054b50, ByteBuffer.wrap(good).order(ByteOrder.LITTLE_ENDIAN).getInt(good.size - 22 - 5000 + at))
            "comment to $at" to good.copyOf().also { tree.setLastDirectoryLength(it, 32, at) }
        }
        val matching = tree.withLengthLeadingToAnEndRecord("saves_v2/$rom/battery.sav")

        // The same with ZIP64 end records in the extra field, in front of an end record that defers to them.
        val zip = tree.archiveOf("saves_v2/$rom/battery.sav" to tree.bytes(4096, 7))
        val zip64 = tree.withEndRecordsInDirectory(zip, endRecords = listOf(4844 to 156))
        val at = zip64.size - 22 - 5000 + 4844
        tree.withZip64End(zip64.copyOf(at + 22)).copyInto(zip64, at, at)
        ByteBuffer.wrap(zip64).order(ByteOrder.LITTLE_ENDIAN).putShort(at + 96, (zip64.size - 1 - (at + 98)).toShort())
        archive.writeBytes(zip64)
        CloudBackupSnapshotCodec.verify(archive)
        tree.setLastDirectoryLength(zip64, 30, 4844)

        for ((label, bytes) in shortened + matching + ("zip64 in extra" to zip64)) {
            for ((end, damaged) in mapOf("plain" to bytes, "zip64" to tree.withZip64End(bytes))) {
                archive.writeBytes(damaged)
                assertInconclusive("$label, $end") { CloudBackupSnapshotCodec.verify(archive) }
                assertInconclusive("$label, $end, readEntry") { CloudBackupSnapshotCodec.readEntry(archive, entry) }
            }
        }
    }

    /** The ZIP64 end record is not part of any save either. */
    @Test fun damagedZip64EndRecordIsNotCalledDamage() {
        build()
        val good = tree.withZip64End(archive.readBytes())
        for (at in good.size - 98 + 4 until good.size - 22) {
            archive.writeBytes(good.copyOf().also { it[at] = (it[at].toInt() xor 1).toByte() })
            assertInconclusive("byte $at") { tree.withZipFault(archive, lasting = true) { CloudBackupSnapshotCodec.verify(archive) } }
        }
    }

    @Test fun cutOffArchiveCommentIsCalledDamage() {
        build()
        val plain = archive.readBytes()
        for ((label, zip) in mapOf("plain" to plain, "zip64" to tree.withZip64End(plain))) {
            val good = withMisleadingComment(zip)
            // Down to and including the end records.
            for (cut in 1..good.size - (plain.size - 22)) {
                archive.writeBytes(good.copyOf(good.size - cut))
                // `ZipFile` may accept a cut off comment, depending on the Java version.
                assertThrows("$label, $cut", InvalidSnapshotException::class.java) {
                    tree.withZipFault(archive, lasting = true) { CloudBackupSnapshotCodec.verify(archive) }
                }
            }
        }
    }

    /** The end record in the last extra field has no comment and fits the archive, wherever that is confirmed from. */
    @Test fun closingEndRecordInAnExtraFieldNeverHidesACutOffArchive() {
        build()
        val zip = tree.archiveOf("saves_v2/$rom/battery.sav" to tree.bytes(4096, 7))
        for ((index, archives) in tree.withClosingEndRecordInDirectory(zip).withIndex()) {
            val (cut, good) = archives
            archive.writeBytes(good)
            val built = CloudBackupSnapshotCodec.verify(archive)
            assertZipErrorsAreInconclusive("$index, $cut", built, lasting = true)

            // The same extra field in the local header too, but not made of valid blocks.
            val copied = good.copyOf()
            val fields = ByteBuffer.wrap(copied).order(ByteOrder.LITTLE_ENDIAN)
            val extra = good.size - 22 - 5000
            val nameBytes = CloudBackupSnapshotCodec.MANIFEST_DIGEST_ENTRY.length
            val localHeader = fields.getInt(extra - nameBytes - 46 + 42)
            if (fields.getShort(localHeader + 28).toInt() == 5000) {
                fields.putShort(extra + 2, -1)
                copied.copyInto(copied, localHeader + 30 + nameBytes, extra, extra + 5000)
            }

            for ((label, bytes) in mapOf("blocks" to good, "copied" to copied)) {
                val short = bytes.copyOf(bytes.size - cut)
                assertEquals(0x06054b50, ByteBuffer.wrap(short).order(ByteOrder.LITTLE_ENDIAN).getInt(short.size - 22))
                archive.writeBytes(short)
                assertThrows("$index, $label, $cut", InvalidSnapshotException::class.java) { CloudBackupSnapshotCodec.verify(archive) }
                assertThrows("$index, $label, $cut, fault", InvalidSnapshotException::class.java) {
                    tree.withZipFault(archive, lasting = true) { CloudBackupSnapshotCodec.verify(archive) }
                }
            }
        }
    }

    @Test fun contentChecksBindIdentityAndKeepOtherPreferenceValuesOut() {
        fun valid(path: String, text: String) = CloudBackupSnapshotCodec.isContentValid(path, text.toByteArray())
        val metadata = tree.metadata(rom).readText()
        assertTrue(valid("saves_v2/$rom/metadata.json", metadata))
        assertFalse(valid("saves_v2/${tree.rom(2)}/metadata.json", metadata))
        tree.nuzlocke(rom)
        val run = File(tree.files, "nuzlocke/$rom.json").readText()
        assertTrue(valid("nuzlocke/$rom.json", run))
        assertFalse(valid("nuzlocke/${tree.rom(2)}.json", run))
        assertFalse(valid("nuzlocke/$rom.json", "{"))
        // 40 levels: org.json would still parse this, so only the depth check can refuse it.
        for (nested in listOf(40, 5_000).map { "[".repeat(it) + "]".repeat(it) }) {
            assertFalse(valid("saves_v2/$rom/metadata.json", metadata.replaceFirst("{", "{\"x\":$nested,")))
            assertFalse(valid("nuzlocke/$rom.json", run.replaceFirst("{", "{\"x\":$nested,")))
        }

        tree.legacyCatalog(rom)
        val catalog = File(tree.prefs, "dualdex_legacy_catalog.xml").readText()
        assertTrue(valid(QuotaBackupSelection.LEGACY_CATALOG_PATH, catalog))
        assertTrue(valid(QuotaBackupSelection.LEGACY_CATALOG_PATH, "<?xml version='1.0' ?>\n<map />\n"))
        assertFalse(valid(QuotaBackupSelection.LEGACY_CATALOG_PATH, catalog.replace("</map>", "<string name=\"token\">s3cret</string></map>")))
    }

    @Test fun boundedReadStopsAtTheLimit() {
        val out = ByteArrayOutputStream()
        out.write(ByteArray(11))
        assertThrows(IOException::class.java) { CloudBackupSnapshotCodec.readBounded(out.toByteArray().inputStream(), 10) }
        assertEquals(11, CloudBackupSnapshotCodec.readBounded(out.toByteArray().inputStream(), 11).size)
    }
}
