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
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.TimeZone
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
        val good = tree.withEndRecordsInSave { save ->
            CloudBackupSnapshotCodec.build(listOf(tree.source(path, save)) + sources().drop(1), archive)
            archive.readBytes()
        }
        archive.writeBytes(good)
        val built = CloudBackupSnapshotCodec.verify(archive)
        for (lasting in listOf(false, true)) assertZipErrorsAreInconclusive("built", built, lasting)
        for (cut in listOf(1, 22, 40)) {
            archive.writeBytes(good.copyOf(good.size - cut))
            assertDamagedWithAndWithoutFault("$cut") { CloudBackupSnapshotCodec.verify(archive) }
            assertDamagedWithAndWithoutFault("$cut, readEntry") { CloudBackupSnapshotCodec.readEntry(archive, built.entries.first()) }
        }
    }

    private fun assertDamagedWithAndWithoutFault(label: String, message: String? = null, read: () -> Unit) {
        val errors = listOf(assertThrows(label, InvalidSnapshotException::class.java) { read() }) +
            listOf(false, true).map { lasting ->
                assertThrows("$label, lasting=$lasting", InvalidSnapshotException::class.java) {
                    tree.withZipFault(archive, lasting = lasting) { read() }
                }
            }
        if (message != null) errors.forEach { assertEquals(label, message, it.message) }
    }

    @Test fun builtArchivesHaveExactlyTheCanonicalSize() {
        val zone = TimeZone.getDefault()
        try {
            val archives = listOf("UTC", "Asia/Tokyo", "America/Los_Angeles", "Pacific/Kiritimati").map {
                TimeZone.setDefault(TimeZone.getTimeZone(it))
                val built = build()
                assertEquals(built, CloudBackupSnapshotCodec.verify(archive))
                archive.readBytes()
            }
            archives.forEach { assertArrayEquals(archives.first(), it) }
        } finally {
            TimeZone.setDefault(zone)
        }
        ZipFile(archive).use { zip ->
            val entries = zip.entries().toList()
            assertEquals(sources().size + 2, entries.size)
            assertTrue(entries.all { it.extra == null && it.comment == null })
            assertNull(zip.comment)
            assertEquals(entries.sumOf { 30 + it.name.length + it.size + 46 + it.name.length } + 22, archive.length())
        }
    }

    /** Complete ones hold a valid manifest and save, but [CloudBackupSnapshotCodec.build] wrote none of them. */
    @Test fun nonCanonicalContainersAreRejectedCompleteAndCutOff() {
        val archives = tree.nonCanonicalArchives("saves_v2/$rom/battery.sav")
        archive.parentFile!!.mkdirs()
        for ((label, bytes) in archives) {
            // The end record is checked first, then extra fields in front of an entry, then the size of the archive.
            val withoutEndRecord = listOf("archive comment", "zip64", "trailing").any { it in label }
            val inLocalHeader = label == "timestamps" || "extra fields" in label && "directory" !in label && !label.endsWith("true")
            archive.writeBytes(bytes)
            val message = when {
                withoutEndRecord -> "Snapshot end record is damaged"
                inLocalHeader -> "Snapshot entry metadata is not canonical"
                else -> "Snapshot container is not canonical"
            }
            assertDamagedWithAndWithoutFault(label, message) { CloudBackupSnapshotCodec.verify(archive) }
            for (cut in listOf(1, 22, 40)) {
                archive.writeBytes(bytes.copyOf(bytes.size - cut))
                assertDamagedWithAndWithoutFault("$label, $cut") { CloudBackupSnapshotCodec.verify(archive) }
            }
        }
    }

    @Test fun cutOffAnywhereInTheZipDirectoryIsCalledDamage() {
        build()
        val good = archive.readBytes()
        val directory = ByteBuffer.wrap(good).order(ByteOrder.LITTLE_ENDIAN).getInt(good.size - 6)
        for (size in directory until good.size) {
            archive.writeBytes(good.copyOf(size))
            assertDamagedWithAndWithoutFault("$size") { CloudBackupSnapshotCodec.verify(archive) }
        }
    }

    /** Without the end record that belongs there, nothing shows that the archive is complete. */
    @Test fun damagedEndRecordIsCalledDamage() {
        build()
        val good = archive.readBytes()
        for (at in good.size - 22 until good.size) for (bit in 0..7) {
            archive.writeBytes(good.copyOf().also { it[at] = (it[at].toInt() xor (1 shl bit)).toByte() })
            assertDamagedWithAndWithoutFault("byte $at, bit $bit", "Snapshot end record is damaged") {
                CloudBackupSnapshotCodec.verify(archive)
            }
        }
    }

    /** `ZipFile` ignores most of a local header, so nothing but our own check finds these. */
    @Test fun forgedLocalHeaderIsCalledDamage() {
        build()
        val good = archive.readBytes()
        for ((directory, zip) in mapOf("built" to good, "reversed" to tree.withReversedDirectory(good))) {
            for ((label, bytes) in tree.withForgedLocalHeader(zip)) {
                archive.writeBytes(bytes)
                ZipFile(archive).use {
                    val battery = it.getInputStream(it.getEntry("saves_v2/$rom/battery.sav")).readBytes()
                    assertArrayEquals(label, tree.bytes(4096, 7), battery)
                }
                assertDamagedWithAndWithoutFault("$directory, $label") { CloudBackupSnapshotCodec.verify(archive) }
            }
        }
    }

    private fun buildBatteries(first: ByteArray, second: ByteArray): ByteArray {
        val saves = listOf(first, second).mapIndexed { i, save -> tree.source("saves_v2/${tree.rom(i + 1)}/battery.sav", save) }
        CloudBackupSnapshotCodec.build(saves, archive)
        return archive.readBytes()
    }

    /** `ZipFile` still finds both saves in [bytes], or the test would show nothing. */
    private fun assertZipFileFindsBatteries(label: String, bytes: ByteArray, first: ByteArray, second: ByteArray) {
        archive.writeBytes(bytes)
        ZipFile(archive).use { zip ->
            listOf(first, second).forEachIndexed { i, save ->
                val entry = zip.getEntry("saves_v2/${tree.rom(i + 1)}/battery.sav")
                assertArrayEquals(label, save, zip.getInputStream(entry).readBytes())
            }
        }
    }

    /** Each header is sound, but in front of the other save. The directory still has every save right. */
    @Test fun swappedLocalHeadersAreCalledDamage() {
        val (first, second) = tree.bytes(4096, 7) to tree.bytes(4096, 3)
        val good = buildBatteries(first, second)
        for ((directory, zip) in mapOf("built" to good, "reversed" to tree.withReversedDirectory(good))) {
            assertZipFileFindsBatteries(directory, zip, first, second)
            CloudBackupSnapshotCodec.verify(archive)
            val swapped = tree.withSwappedLocalHeaders(zip, 0, 4211)
            assertFalse(zip.contentEquals(swapped))
            assertZipFileFindsBatteries(directory, swapped, first, second)
            assertDamagedWithAndWithoutFault(directory) { CloudBackupSnapshotCodec.verify(archive) }
        }
    }

    /** The bytes behind a local header count, not those the directory points to. */
    @Test fun damagedSaveWithASoundCopyInAnotherOneIsCalledDamage() {
        var saves = emptyList<ByteArray>()
        val archives = tree.withNestedCopyOfDamagedSave { first, second ->
            saves = listOf(first, second)
            buildBatteries(first, second)
        }
        for ((label, bytes) in archives) {
            for ((directory, zip) in mapOf("built" to bytes, "reversed" to tree.withReversedDirectory(bytes))) {
                assertZipFileFindsBatteries("$directory, $label", zip, saves[0], saves[1])
                assertDamagedWithAndWithoutFault("$directory, $label") { CloudBackupSnapshotCodec.verify(archive) }
            }
        }
    }

    /** A file that is too short for a moment must neither pass nor be called damaged. */
    @Test fun archiveCutOffWhileReadingIsNotCalledDamage() {
        build()
        val good = archive.readBytes()
        // The first save is read last through this directory, so only our own reads behind that fail.
        val zip = tree.withReversedDirectory(good)
        archive.writeBytes(zip)
        val lastAccess = sources().size + 2
        var accesses = 0
        CloudBackupSnapshotCodec.zipAccessHook = {
            when (accesses++) {
                lastAccess -> RandomAccessFile(archive, "rw").use { it.setLength(8000) }
                lastAccess + 1 -> archive.writeBytes(zip)
            }
        }
        try {
            assertInconclusive("cut off") { CloudBackupSnapshotCodec.verify(archive) }
        } finally {
            CloudBackupSnapshotCodec.zipAccessHook = null
        }
        assertTrue(accesses > lastAccess + 1)
        CloudBackupSnapshotCodec.verify(archive)
    }

    /** What is accepted through `ZipFile` must be exactly what the copy in memory shows to be sound. */
    @Test fun everyBitFlipInALocalHeaderIsJudgedTheSameWithAndWithoutZipFile() {
        val built = build()
        val good = archive.readBytes()
        val nameEnd = 30 + built.entries.first().relativePath.length
        val harmless = sortedSetOf<Int>()
        for (at in 0 until nameEnd) for (bit in 0..7) {
            archive.writeBytes(good.copyOf().also { it[at] = (it[at].toInt() xor (1 shl bit)).toByte() })
            val label = "byte $at, bit $bit"
            val accepted = try {
                CloudBackupSnapshotCodec.verify(archive) == built
            } catch (_: InvalidSnapshotException) {
                false
            }
            if (accepted) {
                harmless += at
                assertInconclusive(label) { tree.withZipFault(archive, lasting = true) { CloudBackupSnapshotCodec.verify(archive) } }
            } else {
                assertDamagedWithAndWithoutFault(label) { CloudBackupSnapshotCodec.verify(archive) }
            }
        }
        // Version, flags without a meaning here, and the time, which the manifest has too.
        assertEquals(setOf(4, 5, 6, 7, 10, 11, 12, 13), harmless)
    }

    /** The same wrong checksum in both places, so they agree with each other but not with the save. */
    @Test fun wrongChecksumInBothHeadersIsCalledDamage() {
        build()
        val bytes = archive.readBytes()
        val directory = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getInt(bytes.size - 6)
        for (at in listOf(14, directory + 16)) bytes[at] = (bytes[at].toInt() xor 1).toByte()
        archive.writeBytes(bytes)
        assertDamagedWithAndWithoutFault("checksum") { CloudBackupSnapshotCodec.verify(archive) }
    }

    /** Reading front to back must stop at the directory, or it takes these records for more entries. */
    @Test fun localSignaturesInTheZipDirectoryAreNotCalledDamage() {
        val entry = build().entries.first()
        val good = archive.readBytes()
        for ((directory, zip) in mapOf("built" to good, "reversed" to tree.withReversedDirectory(good))) {
            for ((label, bytes) in tree.withLocalSignaturesInDirectory(zip).mapKeys { "$directory, ${it.key}" }) {
                archive.writeBytes(bytes)
                assertUnreadable(archive, entry)
                for (read in listOf({ CloudBackupSnapshotCodec.verify(archive) }, { CloudBackupSnapshotCodec.readEntry(archive, entry) })) {
                    assertInconclusive(label) { tree.withZipFault(archive, lasting = true) { read() } }
                }
                assertArrayEquals(label, bytes, archive.readBytes())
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
        val built = build()
        val entry = built.entries.first()
        val good = archive.readBytes()
        val reversed = tree.withReversedDirectory(good)
        assertFalse(good.contentEquals(reversed))
        archive.writeBytes(reversed)
        assertEquals(built, CloudBackupSnapshotCodec.verify(archive))
        for (lasting in listOf(false, true)) assertZipErrorsAreInconclusive("reversed", built, lasting)

        for ((directory, zip) in mapOf("built" to good, "reversed" to reversed)) {
            val damaged = tree.withDamagedDirectoryLengths(zip)
            assertEquals((sources().size + 2) * 3 * 8, damaged.size)
            for ((label, bytes) in damaged.mapKeys { "$directory, ${it.key}" }) {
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
            // What a review of the last record's comment length reproduced, without any fault.
            archive.writeBytes(damaged.getValue("record 4, comment +1"))
            assertUnreadable(archive, entry)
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
