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

    @Test fun passingZipErrorOnAGoodArchiveIsNotCalledDamage() {
        val built = build()
        val entry = built.entries.first()
        val before = archive.readBytes()
        val errors = listOf<() -> Throwable>(
            { ZipException("error reading zip file") }, { EOFException() }, { IllegalStateException() },
            { ZipError("jzentry == 0") }, { InvalidSnapshotException("Snapshot entry is missing") }
        )
        fun assertInconclusive(skip: Int, error: () -> Throwable, read: () -> Unit) {
            val thrown = assertThrows(IOException::class.java) { tree.withZipFault(archive, skip, error, read) }
            assertFalse("$skip ${error()}", thrown is InvalidSnapshotException)
            assertEquals("Snapshot could not be read", thrown.message)
        }
        for (error in errors) {
            // Opening the archive, then reading the manifest, its digest and each entry.
            for (skip in 0..2 + built.entries.size) assertInconclusive(skip, error) { CloudBackupSnapshotCodec.verify(archive) }
            for (skip in 0..1) assertInconclusive(skip, error) { CloudBackupSnapshotCodec.readEntry(archive, entry) }
        }
        assertEquals(built, CloudBackupSnapshotCodec.verify(archive))
        assertArrayEquals(before, archive.readBytes())
    }

    @Test fun zipErrorOnADamagedArchiveIsStillCalledDamage() {
        val built = build()
        val good = archive.readBytes()
        val flipped = good.copyOf().also { it[200] = (it[200].toInt() xor 1).toByte() }
        for (bytes in listOf(byteArrayOf(), "not a zip".toByteArray(), good.copyOf(good.size / 2), flipped)) {
            archive.writeBytes(bytes)
            tree.withZipFault(archive) { assertRejected(archive) }
            tree.withZipFault(archive) {
                assertThrows(InvalidSnapshotException::class.java) { CloudBackupSnapshotCodec.readEntry(archive, built.entries.first()) }
            }
        }
        archive.writeBytes(good)
        val limit = good.size.toLong()
        val error = tree.withZipFault(archive) {
            assertThrows(InvalidSnapshotException::class.java) { CloudBackupSnapshotCodec.verify(archive, limit - 1) }
        }
        assertEquals("Snapshot size is out of range", error.message)
    }

    /** If they disagreed, a good archive could be called damaged, or a damaged one stay pending for good. */
    @Test fun memoryAndFileReadersAgreeOnEveryBitOfTheZipStructure() {
        val built = build()
        val good = archive.readBytes()
        val text = String(good, Charsets.ISO_8859_1)
        val manifestEnd = text.indexOf(built.sha256) + built.sha256.length
        val firstData = text.indexOf(String(tree.bytes(4096, 7), Charsets.ISO_8859_1))
        val variants = ((0 until firstData) + (manifestEnd until good.size)).flatMap { offset ->
            (0..7).map { bit -> "$offset/$bit" to good.copyOf().also { it[offset] = (it[offset].toInt() xor (1 shl bit)).toByte() } }
        } + listOf("prefix" to ByteArray(7) + good, "suffix" to good + ByteArray(7))
        val disagreements = variants.filter { (_, bytes) ->
            archive.writeBytes(bytes)
            fun outcome(read: () -> Unit) = runCatching(read).exceptionOrNull()
            val fromFile = outcome { CloudBackupSnapshotCodec.verify(archive) }
            val afterFault = outcome { tree.withZipFault(archive) { CloudBackupSnapshotCodec.verify(archive) } }
            if (fromFile == null) afterFault is InvalidSnapshotException else fromFile !is InvalidSnapshotException
        }
        assertEquals(emptyList<String>(), disagreements.map { it.first })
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
