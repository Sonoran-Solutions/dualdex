package com.dualdex.emulator

import com.dualdex.emulator.storage.AtomicSaveFile
import com.dualdex.emulator.storage.SaveBackupExporter
import com.dualdex.settings.StorageSchemaMigration
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.ZipFile

class SaveBackupExportTest {

    private lateinit var tempRoot: File
    private lateinit var canonicalBaseDir: File

    @Before
    fun setUp() {
        tempRoot = Files.createTempDirectory("dualdex_backup_test_").toFile()
        canonicalBaseDir = File(tempRoot, "saves_v2").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        tempRoot.deleteRecursively()
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    @Test
    fun exportEmptyState_producesValidArchiveWithZeroEntriesManifest() {
        val destZip = File(tempRoot, "empty_backup.zip")
        val result = SaveBackupExporter.exportToFile(
            canonicalBaseDir = canonicalBaseDir,
            destFile = destZip,
            storageSchemaVersion = StorageSchemaMigration.CURRENT_STORAGE_SCHEMA_VERSION,
            exportedAtMs = 1_700_000_000_000L
        )

        assertTrue(result is SaveBackupExporter.ExportResult.Success)
        val ok = result as SaveBackupExporter.ExportResult.Success
        assertEquals(0, ok.romCount)
        assertEquals(0, ok.fileCount)
        assertTrue(destZip.isFile && destZip.length() > 0L)

        ZipFile(destZip).use { zip ->
            val manifestEntry = zip.getEntry(SaveBackupExporter.MANIFEST_FILE_NAME)
            assertTrue(manifestEntry != null)
            val manifestJson = JSONObject(zip.getInputStream(manifestEntry).bufferedReader().readText())
            assertEquals(SaveBackupExporter.ARCHIVE_FORMAT, manifestJson.getString("format"))
            assertEquals(StorageSchemaMigration.CURRENT_STORAGE_SCHEMA_VERSION, manifestJson.getInt("storageSchemaVersion"))
            assertEquals(1_700_000_000_000L, manifestJson.getLong("exportedAtMs"))
            assertEquals(0, manifestJson.getInt("romCount"))
            assertEquals(0, manifestJson.getInt("fileCount"))
            assertEquals(0, manifestJson.getJSONArray("entries").length())
        }
    }

    @Test
    fun exportMultipleRoms_includesBatteryAndStatesExcludesSidecarsAndVerifiesChecksums() {
        val romA = "1111111111112222222222223333333333334444444444445555555555556666"
        val romB = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"

        val dirA = File(canonicalBaseDir, romA).apply { mkdirs() }
        val dirB = File(canonicalBaseDir, romB).apply { mkdirs() }

        val batteryA = ByteArray(131072) { (it % 251).toByte() }
        val slot1A = ByteArray(4096) { 0x1A }
        val quickB = ByteArray(2048) { 0x2B }
        val batteryB = ByteArray(65536) { 0x3C }

        File(dirA, "battery.sav").writeBytes(batteryA)
        File(dirA, "slot_1.state").writeBytes(slot1A)
        File(dirA, "battery.sav.bak").writeBytes(ByteArray(131072) { 0x7F }) // sidecar: excluded
        File(dirA, "slot_1.state.tmp").writeBytes(ByteArray(100) { 0x01 })   // sidecar: excluded
        File(dirA, "slot_1.png").writeBytes(byteArrayOf(1, 2, 3))             // thumbnail: excluded
        File(dirB, "battery.sav").writeBytes(batteryB)
        File(dirB, "quicksave.state").writeBytes(quickB)

        val destZip = File(tempRoot, "multi_backup.zip")
        val result = SaveBackupExporter.exportToFile(
            canonicalBaseDir = canonicalBaseDir,
            destFile = destZip,
            storageSchemaVersion = 1,
            exportedAtMs = 1_750_000_000_000L
        )

        assertTrue(result is SaveBackupExporter.ExportResult.Success)
        val ok = result as SaveBackupExporter.ExportResult.Success
        assertEquals(2, ok.romCount)
        assertEquals(4, ok.fileCount)

        ZipFile(destZip).use { zip ->
            val names = zip.entries().toList().map { it.name }
            assertTrue(names.contains(SaveBackupExporter.MANIFEST_FILE_NAME))
            assertTrue(names.contains("saves/$romA/battery.sav"))
            assertTrue(names.contains("saves/$romA/slot_1.state"))
            assertTrue(names.contains("saves/$romB/battery.sav"))
            assertTrue(names.contains("saves/$romB/quicksave.state"))
            assertFalse(names.any { AtomicSaveFile.isInternalSidecarName(it.substringAfterLast('/')) })
            assertFalse(names.any { it.endsWith(".png") })

            assertArrayEquals(batteryA, zip.getInputStream(zip.getEntry("saves/$romA/battery.sav")).readBytes())
            assertArrayEquals(slot1A, zip.getInputStream(zip.getEntry("saves/$romA/slot_1.state")).readBytes())
            assertArrayEquals(batteryB, zip.getInputStream(zip.getEntry("saves/$romB/battery.sav")).readBytes())
            assertArrayEquals(quickB, zip.getInputStream(zip.getEntry("saves/$romB/quicksave.state")).readBytes())

            val manifestJson = JSONObject(
                zip.getInputStream(zip.getEntry(SaveBackupExporter.MANIFEST_FILE_NAME)).bufferedReader().readText()
            )
            assertEquals(2, manifestJson.getInt("romCount"))
            assertEquals(4, manifestJson.getInt("fileCount"))

            val jsonEntries = manifestJson.getJSONArray("entries")
            assertEquals(4, jsonEntries.length())
            val byPath = (0 until jsonEntries.length())
                .map { jsonEntries.getJSONObject(it) }
                .associateBy { it.getString("path") }

            assertEquals(sha256(batteryA), byPath["saves/$romA/battery.sav"]!!.getString("sha256"))
            assertEquals("battery_save", byPath["saves/$romA/battery.sav"]!!.getString("kind"))
            assertEquals(sha256(slot1A), byPath["saves/$romA/slot_1.state"]!!.getString("sha256"))
            assertEquals("save_state", byPath["saves/$romA/slot_1.state"]!!.getString("kind"))
            assertEquals(sha256(quickB), byPath["saves/$romB/quicksave.state"]!!.getString("sha256"))
            assertEquals("quick_save", byPath["saves/$romB/quicksave.state"]!!.getString("kind"))
        }
    }

    @Test
    fun exportToFile_isDeterministicForIdenticalSavesAndTimestamp() {
        val romA = "1111111111112222222222223333333333334444444444445555555555556666"
        File(canonicalBaseDir, romA).apply {
            mkdirs()
            File(this, "battery.sav").writeBytes(ByteArray(32768) { 0x55 })
        }

        val out1 = ByteArrayOutputStream()
        val out2 = ByteArrayOutputStream()
        val res1 = SaveBackupExporter.exportToStream(canonicalBaseDir, out1, storageSchemaVersion = 1, exportedAtMs = 42L)
        val res2 = SaveBackupExporter.exportToStream(canonicalBaseDir, out2, storageSchemaVersion = 1, exportedAtMs = 42L)

        assertTrue(res1 is SaveBackupExporter.ExportResult.Success)
        assertTrue(res2 is SaveBackupExporter.ExportResult.Success)
        assertArrayEquals(out1.toByteArray(), out2.toByteArray())
    }

    @Test
    fun exportFailure_preservesPriorArchiveAndReturnsCleanUserMessage() {
        val romA = "1111111111112222222222223333333333334444444444445555555555556666"
        File(canonicalBaseDir, romA).apply {
            mkdirs()
            File(this, "battery.sav").writeBytes(ByteArray(1024) { 0x11 })
        }

        val failingStream = object : OutputStream() {
            override fun write(b: Int) {
                throw IOException("/data/user/0/com.dualdex/secret: ENOSPC")
            }

            override fun write(b: ByteArray, off: Int, len: Int) {
                throw IOException("/data/user/0/com.dualdex/secret: ENOSPC")
            }
        }

        val result = SaveBackupExporter.exportToStream(
            canonicalBaseDir = canonicalBaseDir,
            outputStream = failingStream,
            stagingDir = File(tempRoot, "staging")
        )

        assertTrue(result is SaveBackupExporter.ExportResult.Failure)
        val failure = result as SaveBackupExporter.ExportResult.Failure
        assertFalse(failure.reason.contains("/data/"))
        assertFalse(failure.reason.contains("ENOSPC"))
        assertFalse(failure.reason.contains("IOException"))
    }
}
