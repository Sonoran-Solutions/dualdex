package com.dualdex.emulator

import android.net.FakeUri
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.dualdex.emulator.storage.AtomicSaveFile
import com.dualdex.emulator.storage.MirrorStatus
import com.dualdex.emulator.storage.SaveBackupExporter
import com.dualdex.emulator.storage.SaveShareStore
import com.dualdex.emulator.storage.SaveStateFiles
import com.dualdex.emulator.storage.SaveWriteResult
import com.dualdex.emulator.storage.UserFacingErrorMapper
import com.dualdex.settings.SettingsManager
import com.dualdex.settings.StorageSchemaMigration
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.DirectoryStream
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.Random
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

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
        SaveBackupExporter.syncHookForTest = null
        SaveBackupExporter.moveFileHookForTest = null
        SaveBackupExporter.directoryStreamOpenerForTest = null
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
            assertEquals(SaveBackupExporter.MANIFEST_FILE_NAME, names.last())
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
        val staging = File(tempRoot, "staging")
        val res1 = SaveBackupExporter.exportToStream(canonicalBaseDir, out1, stagingDir = staging, storageSchemaVersion = 1, exportedAtMs = 42L)
        val res2 = SaveBackupExporter.exportToStream(canonicalBaseDir, out2, stagingDir = staging, storageSchemaVersion = 1, exportedAtMs = 42L)

        assertTrue(res1 is SaveBackupExporter.ExportResult.Success)
        assertTrue(res2 is SaveBackupExporter.ExportResult.Success)
        assertArrayEquals(out1.toByteArray(), out2.toByteArray())
        assertEquals(0, staging.listFiles()?.size ?: 0)
    }

    @Test
    fun exportToFileFailure_afterPartialWriteAndDuringFinish_preservesPreExistingArchiveAndLeavesNoTempFiles() {
        val destDir = File(tempRoot, "exports").apply { mkdirs() }
        val destZip = File(destDir, "existing_backup.zip")
        val sentinel = "PREEXISTING_SENTINEL_ARCHIVE_BYTES_DO_NOT_OVERWRITE".toByteArray()
        destZip.writeBytes(sentinel)

        // Write > 16 KB of incompressible payload so BufferedOutputStream flushes real payload
        // bytes to the staging file on disk before completing.
        val romA = "1111111111112222222222223333333333334444444444445555555555556666"
        val payloadA = ByteArray(64 * 1024).also { Random(42L).nextBytes(it) }
        File(canonicalBaseDir, romA).apply {
            mkdirs()
            File(this, "battery.sav").writeBytes(payloadA)
        }

        // (a) Real mid-write failure AFTER payload bytes have already been flushed past the 16 KiB buffer.
        var bytesWrittenBeforeFailure = 0L
        val partialResult = SaveBackupExporter.exportToFile(
            canonicalBaseDir = canonicalBaseDir,
            destFile = destZip,
            storageSchemaVersion = StorageSchemaMigration.CURRENT_STORAGE_SCHEMA_VERSION,
            exportedAtMs = 1_750_000_000_000L
        ) { raw ->
            object : FilterOutputStream(raw) {
                override fun write(b: Int) {
                    if (bytesWrittenBeforeFailure > 20_000L) {
                        throw IOException("/data/user/0/com.dualdex/secret: ENOSPC mid-write")
                    }
                    out.write(b)
                    bytesWrittenBeforeFailure += 1L
                }

                override fun write(b: ByteArray, off: Int, len: Int) {
                    if (bytesWrittenBeforeFailure > 20_000L) {
                        throw IOException("/data/user/0/com.dualdex/secret: ENOSPC mid-write")
                    }
                    out.write(b, off, len)
                    bytesWrittenBeforeFailure += len.toLong()
                }
            }
        }
        assertTrue(bytesWrittenBeforeFailure > 20_000L)
        assertTrue(partialResult is SaveBackupExporter.ExportResult.Failure)
        val partialFailure = partialResult as SaveBackupExporter.ExportResult.Failure
        assertFalse(partialFailure.reason.contains("/data/"))
        assertFalse(partialFailure.reason.contains("ENOSPC"))
        assertArrayEquals(sentinel, destZip.readBytes())
        assertEquals(listOf(destZip.name), destDir.listFiles()?.map { it.name })

        // (b) Real central-directory failure directly inside ZipOutputStream.finish()
        // after all entries (including manifest.json) are closed.
        var cenFailureInjected = false
        var cenTriggeredInsideFinish = false
        val finishFailResult = SaveBackupExporter.exportToFile(
            canonicalBaseDir = canonicalBaseDir,
            destFile = destZip,
            storageSchemaVersion = StorageSchemaMigration.CURRENT_STORAGE_SCHEMA_VERSION,
            exportedAtMs = 1_750_000_000_000L
        ) { raw ->
            object : FilterOutputStream(raw) {
                private val window = ByteArray(4)
                private var seen = 0

                private fun pushAndCheckCen(byteVal: Int) {
                    window[0] = window[1]
                    window[1] = window[2]
                    window[2] = window[3]
                    window[3] = byteVal.toByte()
                    if (seen < 4) seen++
                    if (seen == 4 &&
                        window[0] == 0x50.toByte() &&
                        window[1] == 0x4B.toByte() &&
                        window[2] == 0x01.toByte() &&
                        window[3] == 0x02.toByte()
                    ) {
                        cenFailureInjected = true
                        cenTriggeredInsideFinish = Thread.currentThread().stackTrace.any { frame ->
                            frame.className == ZipOutputStream::class.java.name && frame.methodName == "finish"
                        }
                        throw IOException("/data/user/0/com.dualdex/secret: ENOSPC during central directory")
                    }
                }

                override fun write(b: Int) {
                    pushAndCheckCen(b)
                    out.write(b)
                }

                override fun write(b: ByteArray, off: Int, len: Int) {
                    for (i in off until (off + len)) {
                        pushAndCheckCen(b[i].toInt())
                    }
                    out.write(b, off, len)
                }
            }
        }

        assertTrue("Expected failure injection while writing ZIP central directory", cenFailureInjected)
        assertTrue("Expected central-directory failure to trigger inside ZipOutputStream.finish()", cenTriggeredInsideFinish)
        assertTrue(finishFailResult is SaveBackupExporter.ExportResult.Failure)
        val failure = finishFailResult as SaveBackupExporter.ExportResult.Failure
        assertFalse(failure.reason.contains("/data/"))
        assertFalse(failure.reason.contains("ENOSPC"))
        assertFalse(failure.reason.contains("IOException"))
        assertArrayEquals(sentinel, destZip.readBytes())
        assertEquals(listOf(destZip.name), destDir.listFiles()?.map { it.name })
    }

    @Test
    fun exportToStream_handlesPartialWriteFlushFailureAndStagingFailureWithoutHeapFallback() {
        val romA = "1111111111112222222222223333333333334444444444445555555555556666"
        File(canonicalBaseDir, romA).apply {
            mkdirs()
            File(this, "battery.sav").writeBytes(ByteArray(1024) { 0x11 })
        }

        val staging = File(tempRoot, "staging").apply { mkdirs() }
        val partialFailingStream = object : OutputStream() {
            var written = 0
            override fun write(b: Int) {
                written++
                if (written > 16) throw IOException("/data/user/0/com.dualdex/secret: ENOSPC")
            }

            override fun write(b: ByteArray, off: Int, len: Int) {
                written += len
                if (written > 16) throw IOException("/data/user/0/com.dualdex/secret: ENOSPC")
            }
        }
        val partialResult = SaveBackupExporter.exportToStream(canonicalBaseDir, partialFailingStream, stagingDir = staging)
        assertTrue(partialResult is SaveBackupExporter.ExportResult.Failure)
        assertEquals(0, staging.listFiles()?.size ?: 0)

        val flushFailingStream = object : OutputStream() {
            override fun write(b: Int) = Unit
            override fun write(b: ByteArray, off: Int, len: Int) = Unit
            override fun flush() {
                throw IOException("flush failed")
            }
        }
        val flushResult = SaveBackupExporter.exportToStream(canonicalBaseDir, flushFailingStream, stagingDir = staging)
        assertTrue(flushResult is SaveBackupExporter.ExportResult.Failure)
        assertEquals(0, staging.listFiles()?.size ?: 0)

        // Passing a regular file as stagingDir makes temp creation fail; must fail closed instead of buffering in RAM.
        val notADir = File(tempRoot, "not_a_dir").apply { writeText("occupied") }
        val out = ByteArrayOutputStream()
        val stagingFail = SaveBackupExporter.exportToStream(canonicalBaseDir, out, stagingDir = notADir)
        assertTrue(stagingFail is SaveBackupExporter.ExportResult.Failure)
        assertEquals(0, out.size())
    }

    @Test
    fun exportRejectsSymlinksInsideSavesAndDestinationInsideCanonicalRoot() {
        val romA = "1111111111112222222222223333333333334444444444445555555555556666"
        val dirA = File(canonicalBaseDir, romA).apply { mkdirs() }
        val outsideSecret = File(tempRoot, "outside_secret.sav").apply { writeBytes(ByteArray(256) { 0x44 }) }

        // Destination inside canonical saves root must be refused before creating anything.
        val destInsideRoot = File(dirA, "backup.zip")
        val containedResult = SaveBackupExporter.exportToFile(canonicalBaseDir, destInsideRoot)
        assertTrue(containedResult is SaveBackupExporter.ExportResult.Failure)
        assertFalse(destInsideRoot.exists())

        // Symlink inside saves root must be rejected (never followed or silently skipped).
        val symlinkSav = File(dirA, "battery.sav").toPath()
        Files.createSymbolicLink(symlinkSav, outsideSecret.toPath())
        val symlinkResult = SaveBackupExporter.exportToFile(canonicalBaseDir, File(tempRoot, "out.zip"))
        assertTrue(symlinkResult is SaveBackupExporter.ExportResult.Failure)
    }

    @Test
    fun exportRejectsMissingOrNonDirectorySavesRoot() {
        val missingDir = File(tempRoot, "does_not_exist")
        val missingResult = SaveBackupExporter.exportToFile(missingDir, File(tempRoot, "out.zip"))
        assertTrue(missingResult is SaveBackupExporter.ExportResult.Failure)

        val fileInsteadOfDir = File(tempRoot, "not_dir").apply { writeText("x") }
        val fileResult = SaveBackupExporter.exportToFile(fileInsteadOfDir, File(tempRoot, "out2.zip"))
        assertTrue(fileResult is SaveBackupExporter.ExportResult.Failure)
    }

    @Test
    fun saveStateManager_abortsBackupWhenLiveSramFlushFails() {
        val bridge = RomSaveIntegrityTest.TestCoreBridge().apply {
            flushSaveRamResult = false
        }
        val ssm = SaveStateManager(customBaseDir = tempRoot, coreBridge = bridge)
        val identity = RomIdentity.create(RomSaveIntegrityTest.HASH_A, "Emerald")
        ssm.setActiveGame(identity)

        val out = ByteArrayOutputStream()
        val result = ssm.exportAllSavesBackup(out)
        assertTrue(result is SaveBackupExporter.ExportResult.Failure)
        assertEquals(0, out.size())
    }

    @Test
    fun saveStateManager_rejectsOversizedBatteryImportWithoutReadingFullStream() {
        val bridge = RomSaveIntegrityTest.TestCoreBridge().apply {
            configuredSaveRamSize = RomSaveIntegrityTest.SRAM_SIZE_128K.toLong()
        }
        val ssm = SaveStateManager(customBaseDir = tempRoot, coreBridge = bridge)
        val identity = RomIdentity.create(RomSaveIntegrityTest.HASH_A, "Emerald")
        ssm.setActiveGame(identity)

        var bytesRead = 0L
        val giantStream = object : InputStream() {
            private val totalSimulated = 300L * 1024L * 1024L
            override fun read(): Int {
                if (bytesRead >= totalSimulated) return -1
                bytesRead++
                return 0x5A
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (bytesRead >= totalSimulated) return -1
                val chunk = minOf(len.toLong(), totalSimulated - bytesRead).toInt()
                java.util.Arrays.fill(b, off, off + chunk, 0x5A.toByte())
                bytesRead += chunk
                return chunk
            }
        }

        val outcome = ssm.importBatterySaveDetailed(identity, giantStream)
        assertFalse(outcome.success)
        assertTrue(outcome.userMessage!!.contains("battery save", ignoreCase = true))
        assertTrue("Stream read must remain tightly bounded, read=$bytesRead", bytesRead < 256L * 1024L)
    }

    @Test
    fun saveStateManager_refusesSaveMutationsWhenSchemaIsNewerReadOnly() {
        val prefs = RomDurableResumeTest.FakeSharedPreferences().apply {
            edit()
                .putInt(StorageSchemaMigration.KEY_STORAGE_SCHEMA_VERSION, 99)
                .putInt(StorageSchemaMigration.KEY_SETTINGS_SCHEMA_VERSION, 99)
                .apply()
        }
        val settings = SettingsManager(prefs)
        assertTrue(settings.isSchemaReadOnly)

        val bridge = RomSaveIntegrityTest.TestCoreBridge()
        val ssm = SaveStateManager(
            customBaseDir = tempRoot,
            coreBridge = bridge,
            customSettingsManager = settings
        )
        val identity = RomIdentity.create(RomSaveIntegrityTest.HASH_A, "FireRed")
        ssm.setActiveGame(identity)

        assertFalse(ssm.saveSlot(identity, 1))
        assertFalse(ssm.quickSave(identity))
        assertFalse(ssm.saveAutoResume(identity))
        assertTrue(ssm.flushBatterySave(identity) is SaveWriteResult.Failure)
        val importOutcome = ssm.importBatterySaveDetailed(
            identity,
            ByteArray(RomSaveIntegrityTest.SRAM_SIZE_128K) { 0x11 }.inputStream()
        )
        assertFalse(importOutcome.success)
    }

    @Test
    fun exportToFile_propagatesSyncFailureAndRefusesNonAtomicMoveFallback_andLocalStagingUsesAppStorageError() {
        val romA = "1111111111112222222222223333333333334444444444445555555555556666"
        File(canonicalBaseDir, romA).apply {
            mkdirs()
            File(this, "battery.sav").writeBytes(ByteArray(1024) { 0x11 })
        }

        val destDir = File(tempRoot, "dest_atomic").apply { mkdirs() }
        val destZip = File(destDir, "existing.zip")
        val sentinel = "SENTINEL_BACKUP_ARCHIVE".toByteArray()
        destZip.writeBytes(sentinel)

        // (a) fd.sync() failure must propagate and preserve existing destination without temp files.
        SaveBackupExporter.syncHookForTest = {
            throw IOException("fsync failed")
        }
        val syncFail = try {
            SaveBackupExporter.exportToFile(canonicalBaseDir, destZip)
        } finally {
            SaveBackupExporter.syncHookForTest = null
        }
        assertTrue(syncFail is SaveBackupExporter.ExportResult.Failure)
        assertArrayEquals(sentinel, destZip.readBytes())
        assertEquals(listOf(destZip.name), destDir.listFiles()?.map { it.name })

        // (b) AtomicMoveNotSupportedException must NOT fall back to non-atomic REPLACE_EXISTING.
        SaveBackupExporter.moveFileHookForTest = { _, _ ->
            throw AtomicMoveNotSupportedException("tmp", "dest", "cross-device")
        }
        val nonAtomicFail = try {
            SaveBackupExporter.exportToFile(canonicalBaseDir, destZip)
        } finally {
            SaveBackupExporter.moveFileHookForTest = null
        }
        assertTrue(nonAtomicFail is SaveBackupExporter.ExportResult.Failure)
        assertArrayEquals(sentinel, destZip.readBytes())
        assertEquals(listOf(destZip.name), destDir.listFiles()?.map { it.name })

        // (c) Local staging failure must report an app-storage error, never a bad SAF destination.
        val notADir = File(tempRoot, "occupied_staging").apply { writeText("x") }
        val stagedFail = SaveBackupExporter.stageBackupArchive(canonicalBaseDir, stagingDir = notADir)
        assertTrue(stagedFail is SaveBackupExporter.StagedBackup.Failed)
        val stageFailure = (stagedFail as SaveBackupExporter.StagedBackup.Failed).failure
        assertEquals(UserFacingErrorMapper.backupStagingFailed(), stageFailure.reason)
        assertFalse(stageFailure.reason.contains("chosen backup location", ignoreCase = true))
    }

    @Test
    fun exportToFile_rejectsParentTraversalAndSymlinkedParentInsideCanonicalRoot() {
        val romA = "1111111111112222222222223333333333334444444444445555555555556666"
        val dirA = File(canonicalBaseDir, romA).apply { mkdirs() }
        File(dirA, "battery.sav").writeBytes(ByteArray(1024) { 0x33 })

        // Parent traversal component must be rejected even if the normalized target lands outside.
        val traversalOut = File(dirA, "../../escaped_backup.zip")
        val traversalResult = SaveBackupExporter.exportToFile(canonicalBaseDir, traversalOut)
        assertTrue(traversalResult is SaveBackupExporter.ExportResult.Failure)
        assertFalse(File(tempRoot, "escaped_backup.zip").exists())

        // Symlinked parent pointing inside canonicalBaseDir must be rejected via resolved parent.
        val symlinkParent = File(tempRoot, "link_into_saves").toPath()
        Files.createSymbolicLink(symlinkParent, dirA.toPath())
        val symlinkDest = File(symlinkParent.toFile(), "backup.zip")
        val symlinkParentResult = SaveBackupExporter.exportToFile(canonicalBaseDir, symlinkDest)
        assertTrue(symlinkParentResult is SaveBackupExporter.ExportResult.Failure)
        assertFalse(File(dirA, "backup.zip").exists())
    }

    @Test
    fun saveStateManager_missingSavesRootFailsBeforeFlush_whileExistingEmptySavesRootSucceeds() {
        val missingRootBase = File(tempRoot, "fresh_uninitialized_root").apply { mkdirs() }
        val bridgeMissing = RomSaveIntegrityTest.TestCoreBridge()
        val ssmMissing = SaveStateManager(customBaseDir = missingRootBase, coreBridge = bridgeMissing)
        val identity = RomIdentity.create(RomSaveIntegrityTest.HASH_A, "Emerald")
        ssmMissing.activeIdentity = identity

        val missingOut = ByteArrayOutputStream()
        val missingResult = ssmMissing.exportAllSavesBackup(missingOut)
        assertTrue(missingResult is SaveBackupExporter.ExportResult.Failure)
        assertEquals(UserFacingErrorMapper.missingSavesRoot(), (missingResult as SaveBackupExporter.ExportResult.Failure).reason)
        assertFalse("Missing saves_v2 root must NOT be created by backup check", ssmMissing.canonicalBaseDirPath().exists())
        assertFalse("Must NOT flush SRAM before validating saves root", bridgeMissing.events.any { it.startsWith("flushSaveRam") })
        assertEquals(0, missingOut.size())

        // Compare against a genuinely existing, empty saves_v2 root.
        val existingEmptyBase = File(tempRoot, "existing_empty_root").apply { mkdirs() }
        File(existingEmptyBase, "saves_v2").mkdirs()
        val ssmEmpty = SaveStateManager(customBaseDir = existingEmptyBase, coreBridge = RomSaveIntegrityTest.TestCoreBridge())

        val emptyOut = ByteArrayOutputStream()
        val emptyResult = ssmEmpty.exportAllSavesBackup(emptyOut)
        assertTrue(emptyResult is SaveBackupExporter.ExportResult.Success)
        val ok = emptyResult as SaveBackupExporter.ExportResult.Success
        assertEquals(0, ok.romCount)
        assertEquals(0, ok.fileCount)
        assertTrue(emptyOut.size() > 0)
    }

    @Test
    fun saveStateManager_backupStagingFlushesCanonicalLocallyWithoutSyncSafOrShareIo() {
        var mirrorCalls = 0
        var shareExportCalls = 0
        val throwingMirror = object : com.dualdex.emulator.storage.SafMirrorStore() {
            override fun isSafConfigured(): Boolean = true
            override fun mirrorFile(identity: RomIdentity, fileName: String, canonicalFile: File): MirrorStatus {
                mirrorCalls++
                error("Synchronous SAF mirror must not run during backup staging")
            }
        }
        val throwingShare = object : SaveShareStore() {
            override fun export(identity: RomIdentity, canonicalSave: File): Status {
                shareExportCalls++
                error("Synchronous share export must not run during backup staging")
            }
        }

        val bridge = RomSaveIntegrityTest.TestCoreBridge().apply {
            currentSramBytes = ByteArray(RomSaveIntegrityTest.SRAM_SIZE_128K) { 0x6B }
        }
        val ssm = SaveStateManager(
            customBaseDir = tempRoot,
            customSafStore = throwingMirror,
            coreBridge = bridge,
            customShareStore = throwingShare
        )
        val identity = RomIdentity.create(RomSaveIntegrityTest.HASH_A, "Emerald")
        ssm.setActiveGame(identity)

        val out = ByteArrayOutputStream()
        val result = ssm.exportAllSavesBackup(out)
        assertTrue(result is SaveBackupExporter.ExportResult.Success)
        assertEquals(0, mirrorCalls)
        assertEquals(0, shareExportCalls)
        assertTrue(ssm.getCanonicalFile(identity, "battery.sav").isFile)
    }

    @Test
    fun saveStateManager_loadSharedSaveRejectsOversizedStreamAtProviderBoundary() {
        val bridge = RomSaveIntegrityTest.TestCoreBridge().apply {
            configuredSaveRamSize = RomSaveIntegrityTest.SRAM_SIZE_128K.toLong()
        }
        var bytesRead = 0L
        var backupCalled = false
        val oversizedShareStore = object : SaveShareStore() {
            override fun openSharedInputStream(identity: RomIdentity): Pair<String, InputStream> {
                val giant = object : InputStream() {
                    private val totalSimulated = 300L * 1024L * 1024L
                    override fun read(): Int {
                        if (bytesRead >= totalSimulated) return -1
                        bytesRead++
                        return 0x42
                    }

                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                        if (bytesRead >= totalSimulated) return -1
                        val chunk = minOf(len.toLong(), totalSimulated - bytesRead).toInt()
                        java.util.Arrays.fill(b, off, off + chunk, 0x42.toByte())
                        bytesRead += chunk
                        return chunk
                    }
                }
                return "Emerald.sav" to giant
            }

            override fun writeBackup(identity: RomIdentity, canonicalSave: File, ext: String): Boolean {
                backupCalled = true
                return true
            }
        }
        val ssm = SaveStateManager(
            customBaseDir = tempRoot,
            coreBridge = bridge,
            customShareStore = oversizedShareStore
        )
        val identity = RomIdentity.create(RomSaveIntegrityTest.HASH_A, "Emerald")
        ssm.setActiveGame(identity)
        bridge.events.clear()

        assertFalse(ssm.loadSharedSave(identity))
        assertTrue("Provider read must stay tightly bounded, read=$bytesRead", bytesRead < 256L * 1024L)
        assertFalse("Must not back up or flush before rejecting oversized shared stream", backupCalled)
        assertFalse(bridge.events.any { it.startsWith("flushSaveRam") })
    }

    @Test
    fun saveStateManager_readOnlyNewerSchema_preservesSavesMarkersAndSidecarsByteForByte() {
        val prefs = RomDurableResumeTest.FakeSharedPreferences().apply {
            edit()
                .putInt(StorageSchemaMigration.KEY_STORAGE_SCHEMA_VERSION, 99)
                .putInt(StorageSchemaMigration.KEY_SETTINGS_SCHEMA_VERSION, 99)
                .apply()
        }
        val settings = SettingsManager(prefs)
        assertTrue(settings.isSchemaReadOnly)

        val identity = RomIdentity.create(RomSaveIntegrityTest.HASH_A, "FireRed")
        val romDir = File(canonicalBaseDir, identity.storageKey).apply { mkdirs() }

        // Pre-populate saves, markers, undo state, and sidecars that startup/inspection/load/export would otherwise mutate.
        val battery = File(romDir, "battery.sav").apply {
            writeBytes(ByteArray(RomSaveIntegrityTest.SRAM_SIZE_128K) { 0x1A })
        }
        val batteryBak = File(romDir, "battery.sav.bak").apply {
            writeBytes(ByteArray(RomSaveIntegrityTest.SRAM_SIZE_128K) { 0x1B })
        }
        val batteryBakMtime = File(romDir, "battery.sav.bak.mtime").apply {
            writeText("1700000000000:${RomSaveIntegrityTest.SRAM_SIZE_128K}")
        }
        val batteryTmp = File(romDir, "battery.sav.tmp").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val slot1 = File(romDir, "slot_1.state").apply {
            writeBytes(ByteArray(RomSaveIntegrityTest.STATE_SIZE_256K) { 0x2A })
        }
        val slot1Bak = File(romDir, "slot_1.state.bak").apply {
            writeBytes(ByteArray(RomSaveIntegrityTest.STATE_SIZE_256K) { 0x2B })
        }
        val slot1NoAuto = File(romDir, "slot_1.state.no_autoload").apply { writeText("1") }
        val quick = File(romDir, "quicksave.state").apply {
            writeBytes(ByteArray(RomSaveIntegrityTest.STATE_SIZE_256K) { 0x3A })
        }
        val quickNoAuto = File(romDir, "quicksave.state.no_autoload").apply { writeText("1") }
        val undo = File(romDir, SaveStateFiles.UNDO_LOAD).apply {
            writeBytes(ByteArray(RomSaveIntegrityTest.STATE_SIZE_256K) { 0x4A })
        }
        // Invalid/corrupt marker + .bak/.tmp that startup recovery would normally delete or rotate.
        val preservedMarker = File(romDir, SaveStateFiles.PRESERVED_AUTO_RESUME).apply {
            writeText("invalid_future_marker_name")
        }
        val preservedMarkerBak = File(romDir, "${SaveStateFiles.PRESERVED_AUTO_RESUME}.bak").apply {
            writeText(SaveStateFiles.AUTO_RESUME)
        }
        val preservedMarkerTmp = File(romDir, "${SaveStateFiles.PRESERVED_AUTO_RESUME}.tmp").apply {
            writeText("partial")
        }
        val metadata = File(romDir, "metadata.json").apply { writeText("""{"futureField":true}""") }

        fun snapshotDir(): Map<String, ByteArray> =
            romDir.listFiles()!!.sortedBy { it.name }.associate { it.name to it.readBytes() }

        val before = snapshotDir()

        val bridge = RomSaveIntegrityTest.TestCoreBridge().apply {
            currentSramBytes = ByteArray(RomSaveIntegrityTest.SRAM_SIZE_128K) { 0x7E }
        }
        val ssm = SaveStateManager(
            customBaseDir = tempRoot,
            coreBridge = bridge,
            customSettingsManager = settings
        )

        // Exercise startup marker recovery, slot/battery inspection, loads (with undo snapshot), and exports.
        ssm.setActiveGame(identity)
        assertTrue(ssm.getSlotInfo(identity, 1).exists)
        assertEquals(SaveStateFiles.SLOT_COUNT, ssm.getAllSlotsInfo(identity).size)
        assertTrue(ssm.getBatterySaveInfo(identity).exists)
        assertTrue(ssm.loadSlotDetailed(identity, 1).success)
        assertTrue(ssm.quickLoadDetailed(identity).success)
        assertTrue(ssm.loadBatterySave(identity))
        assertNull(ssm.loadNewestResumeState(identity))

        val exportedSav = ByteArrayOutputStream()
        assertTrue(ssm.exportBatterySave(identity, exportedSav))
        assertArrayEquals(bridge.currentSramBytes, exportedSav.toByteArray())

        val exportedBackup = ByteArrayOutputStream()
        assertTrue(ssm.exportAllSavesBackup(exportedBackup) is SaveBackupExporter.ExportResult.Success)

        val after = snapshotDir()
        assertEquals(before.keys, after.keys)
        for ((name, expectedBytes) in before) {
            assertArrayEquals("File $name must be preserved byte-for-byte in read-only schema mode", expectedBytes, after[name])
        }
        // Explicitly assert key sidecars/markers still exist untouched.
        assertTrue(batteryTmp.exists())
        assertTrue(batteryBakMtime.exists())
        assertTrue(slot1NoAuto.exists())
        assertTrue(quickNoAuto.exists())
        assertTrue(preservedMarker.exists())
        assertTrue(preservedMarkerBak.exists())
        assertTrue(preservedMarkerTmp.exists())
        assertTrue(undo.exists())
        assertTrue(metadata.exists())
    }

    @Test
    fun saveStateManager_safBackupExportRefusesNonEmptyOrUnknownSizeAndCleansUpOnlyFreshEmptyFailure() {
        val sentinelFile = File(tempRoot, "existing_backup_sentinel.zip")
        val sentinelBytes = "PREEXISTING_SENTINEL_BACKUP_ZIP".toByteArray()
        sentinelFile.writeBytes(sentinelBytes)
        val fakeUri = FakeUri("content://com.example.provider/doc/existing_backup.zip")
        val stagingFolder = File(tempRoot, "save_staging")
        fun assertNoBackupTempFilesRemain() {
            val remaining = stagingFolder.listFiles()?.filter { it.name.startsWith("backup_export_") }.orEmpty()
            assertTrue("Staged backup temp files must be cleaned up, remaining=$remaining", remaining.isEmpty())
        }

        var openCalls = 0
        var deleteCalls = 0
        val nonEmptyGateway = object : SaveStateManager.SafBackupTargetGateway {
            override fun queryDocumentSizeBytes(uri: Uri): Long = sentinelFile.length()
            override fun openOutputStream(uri: Uri): OutputStream? {
                openCalls++
                return sentinelFile.outputStream()
            }
            override fun deleteDocument(uri: Uri): Boolean {
                deleteCalls++
                return sentinelFile.delete()
            }
        }

        // 1. Staging failure (live SRAM flush fails) must NEVER open or delete pre-existing SAF document.
        val failingBridge = RomSaveIntegrityTest.TestCoreBridge().apply { flushSaveRamResult = false }
        val ssmFailStage = SaveStateManager(customBaseDir = tempRoot, coreBridge = failingBridge)
        val identity = RomIdentity.create(RomSaveIntegrityTest.HASH_A, "Emerald")
        ssmFailStage.setActiveGame(identity)

        val stageFailResult = ssmFailStage.exportAllSavesBackup(fakeUri, nonEmptyGateway)
        assertTrue(stageFailResult is SaveBackupExporter.ExportResult.Failure)
        assertEquals(0, openCalls)
        assertEquals(0, deleteCalls)
        assertTrue(sentinelFile.exists())
        assertArrayEquals(sentinelBytes, sentinelFile.readBytes())
        assertNoBackupTempFilesRemain()

        // 2. Pre-existing non-empty document (initialSize > 0L): openOutputStream and deleteDocument
        // must NEVER be called, sentinel bytes untouched, and staged temp file cleaned up.
        val okBridge = RomSaveIntegrityTest.TestCoreBridge().apply {
            currentSramBytes = ByteArray(RomSaveIntegrityTest.SRAM_SIZE_128K) { 0x41 }
        }
        val ssmOkStage = SaveStateManager(customBaseDir = tempRoot, coreBridge = okBridge)
        ssmOkStage.setActiveGame(identity)

        val nonEmptyResult = ssmOkStage.exportAllSavesBackup(fakeUri, nonEmptyGateway)
        assertTrue(nonEmptyResult is SaveBackupExporter.ExportResult.Failure)
        assertEquals(
            "Selected destination already contains data or could not be verified as a new empty file. Choose a new file name to protect existing backups.",
            (nonEmptyResult as SaveBackupExporter.ExportResult.Failure).reason
        )
        assertEquals(0, openCalls)
        assertEquals(0, deleteCalls)
        assertTrue(sentinelFile.exists())
        assertArrayEquals(sentinelBytes, sentinelFile.readBytes())
        assertNoBackupTempFilesRemain()

        // 3. Unknown-size document (initialSize == null): openOutputStream and deleteDocument
        // must NEVER be called, sentinel bytes untouched, and staged temp file cleaned up.
        val unknownSizeGateway = object : SaveStateManager.SafBackupTargetGateway {
            override fun queryDocumentSizeBytes(uri: Uri): Long? = null
            override fun openOutputStream(uri: Uri): OutputStream? {
                openCalls++
                return sentinelFile.outputStream()
            }
            override fun deleteDocument(uri: Uri): Boolean {
                deleteCalls++
                return sentinelFile.delete()
            }
        }
        val unknownSizeResult = ssmOkStage.exportAllSavesBackup(fakeUri, unknownSizeGateway)
        assertTrue(unknownSizeResult is SaveBackupExporter.ExportResult.Failure)
        assertEquals(
            "Selected destination already contains data or could not be verified as a new empty file. Choose a new file name to protect existing backups.",
            (unknownSizeResult as SaveBackupExporter.ExportResult.Failure).reason
        )
        assertEquals(0, openCalls)
        assertEquals(0, deleteCalls)
        assertTrue(sentinelFile.exists())
        assertArrayEquals(sentinelBytes, sentinelFile.readBytes())
        assertNoBackupTempFilesRemain()

        // 4. Confirmed freshly created 0-byte document (initialSize == 0L) whose copy/write fails
        // mid-stream AFTER writing partial bytes MUST clean up both the partial remote document
        // (deleteDocument) and the local staged temp file.
        val emptyFreshFile = File(tempRoot, "fresh_empty.zip").apply { writeBytes(ByteArray(0)) }
        var freshOpenCalls = 0
        var freshDeleteCalls = 0
        var partialBytesWritten = 0
        var fileLengthBeforeDelete = -1L
        val freshMidWriteFailGateway = object : SaveStateManager.SafBackupTargetGateway {
            override fun queryDocumentSizeBytes(uri: Uri): Long = 0L
            override fun openOutputStream(uri: Uri): OutputStream {
                freshOpenCalls++
                val backing = emptyFreshFile.outputStream()
                return object : OutputStream() {
                    override fun write(b: Int) {
                        backing.write(b)
                        backing.flush()
                        partialBytesWritten++
                        if (partialBytesWritten >= 64) {
                            throw IOException("SAF mid-stream write failed after partial bytes")
                        }
                    }

                    override fun write(b: ByteArray, off: Int, len: Int) {
                        val toWrite = minOf(len, (64 - partialBytesWritten).coerceAtLeast(1))
                        backing.write(b, off, toWrite)
                        backing.flush()
                        partialBytesWritten += toWrite
                        if (partialBytesWritten >= 64) {
                            throw IOException("SAF mid-stream write failed after partial bytes")
                        }
                    }

                    override fun close() {
                        backing.close()
                    }
                }
            }
            override fun deleteDocument(uri: Uri): Boolean {
                freshDeleteCalls++
                fileLengthBeforeDelete = emptyFreshFile.length()
                return emptyFreshFile.delete()
            }
        }
        val stagedForMidWrite = ssmOkStage.stageBackupForExport() as SaveBackupExporter.StagedBackup.Ready
        assertTrue(stagedForMidWrite.tempFile.exists())
        val freshFailResult = ssmOkStage.exportStagedBackupWithGateway(stagedForMidWrite, fakeUri, freshMidWriteFailGateway)
        assertTrue(freshFailResult is SaveBackupExporter.ExportResult.Failure)
        assertEquals(1, freshOpenCalls)
        assertTrue("Expected partial bytes written before mid-stream failure", partialBytesWritten >= 64)
        assertTrue("Expected partial destination file before cleanup", fileLengthBeforeDelete >= 64L)
        assertEquals(1, freshDeleteCalls)
        assertFalse(emptyFreshFile.exists())
        assertFalse("Local staged temp file must be cleaned up on failure", stagedForMidWrite.tempFile.exists())
        assertNoBackupTempFilesRemain()
    }

    @Test
    fun saveStateManager_stageBackupValidatesContainmentAndCatchesLocalIoFailures() {
        val bridge = RomSaveIntegrityTest.TestCoreBridge()
        val ssm = SaveStateManager(customBaseDir = tempRoot, coreBridge = bridge)
        val identity = RomIdentity.create(RomSaveIntegrityTest.HASH_A, "Emerald")
        ssm.setActiveGame(identity)

        // Symlinked battery.sav in active ROM directory must fail closed BEFORE nativeFlushSaveRam runs.
        val romDir = ssm.getCanonicalRomDir(identity)
        val outsideTarget = File(tempRoot, "outside_target.sav").apply { writeBytes(ByteArray(64)) }
        Files.createSymbolicLink(File(romDir, "battery.sav").toPath(), outsideTarget.toPath())
        bridge.events.clear()

        val symlinkStaged = ssm.stageBackupForExport()
        assertTrue(symlinkStaged is SaveBackupExporter.StagedBackup.Failed)
        assertFalse(
            "Must fail containment check before calling nativeFlushSaveRam",
            bridge.events.any { it.startsWith("flushSaveRam") }
        )

        // Uncaught RuntimeException inside nativeFlushSaveRam must be caught and mapped inside stageBackupForExport().
        File(romDir, "battery.sav").delete()
        val throwingBridge = object : LibretroCoreBridge by bridge {
            override fun flushSaveRam(savePath: String): Boolean {
                throw IllegalStateException("/data/user/0/com.dualdex/boom")
            }
        }
        val ssmThrowing = SaveStateManager(customBaseDir = tempRoot, coreBridge = throwingBridge)
        ssmThrowing.setActiveGame(identity)
        val mappedFailure = ssmThrowing.stageBackupForExport()
        assertTrue(mappedFailure is SaveBackupExporter.StagedBackup.Failed)
        val failureReason = (mappedFailure as SaveBackupExporter.StagedBackup.Failed).failure.reason
        assertEquals(UserFacingErrorMapper.backupStagingFailed(), failureReason)
        assertFalse(failureReason.contains("/data/"))
    }

    @Test
    fun saveStateManager_readOnlyInspectionCreatesNoDirsAndDisablesStaleUndo() {
        val prefs = RomDurableResumeTest.FakeSharedPreferences().apply {
            edit()
                .putInt(StorageSchemaMigration.KEY_STORAGE_SCHEMA_VERSION, 99)
                .putInt(StorageSchemaMigration.KEY_SETTINGS_SCHEMA_VERSION, 99)
                .apply()
        }
        val settings = SettingsManager(prefs)
        val bridge = RomSaveIntegrityTest.TestCoreBridge()
        val ssm = SaveStateManager(
            customBaseDir = tempRoot,
            coreBridge = bridge,
            customSettingsManager = settings
        )

        val unvisitedRom = RomIdentity.create(RomSaveIntegrityTest.HASH_B, "Ruby")
        val inspectedDir = ssm.canonicalRomDirPath(unvisitedRom)
        val inspectedQuick = ssm.canonicalFilePath(unvisitedRom, SaveStateFiles.QUICK_SAVE)
        assertFalse(inspectedDir.exists())
        assertFalse(inspectedQuick.exists())
        assertFalse(ssm.getSlotInfo(unvisitedRom, 1).exists)
        assertFalse(ssm.getBatterySaveInfo(unvisitedRom).exists)
        assertFalse("Read-only inspection must not create ROM directory", inspectedDir.exists())

        // Pre-populate slot_1.state and an OLD stale undo_load.state on disk before activating in read-only mode.
        val rom = RomIdentity.create(RomSaveIntegrityTest.HASH_A, "FireRed")
        val romDir = File(canonicalBaseDir, rom.storageKey).apply { mkdirs() }
        val slot1 = File(romDir, "slot_1.state").apply {
            writeBytes(ByteArray(RomSaveIntegrityTest.STATE_SIZE_256K) { 0x11 })
        }
        val staleUndoBytes = ByteArray(RomSaveIntegrityTest.STATE_SIZE_256K) { 0x77 }
        val staleUndo = File(romDir, SaveStateFiles.UNDO_LOAD).apply {
            writeBytes(staleUndoBytes)
        }

        ssm.setActiveGame(rom)
        assertFalse("Pre-existing undo_load.state must NOT be advertised in read-only mode", ssm.hasUndoLoad(rom))
        assertTrue(ssm.loadSlotDetailed(rom, 1).success)
        assertFalse("Load in read-only mode skips undo snapshot, so hasUndoLoad must stay false", ssm.hasUndoLoad(rom))

        bridge.events.clear()
        assertFalse("undoLoad must refuse in read-only mode", ssm.undoLoad(rom))
        assertFalse(bridge.events.any { it.startsWith("loadState") })
        assertArrayEquals(staleUndoBytes, staleUndo.readBytes())
        assertTrue(slot1.exists())
    }

    @Test
    fun saveStateManager_readOnlyStartupKeepsPendingResumeInMemoryAndFailedLiveExportFailsClosed() {
        val prefs = RomDurableResumeTest.FakeSharedPreferences().apply {
            edit()
                .putInt(StorageSchemaMigration.KEY_STORAGE_SCHEMA_VERSION, 99)
                .putInt(StorageSchemaMigration.KEY_SETTINGS_SCHEMA_VERSION, 99)
                .apply()
        }
        val settings = SettingsManager(prefs)
        val bridge = RomSaveIntegrityTest.TestCoreBridge()
        val ssm = SaveStateManager(
            customBaseDir = tempRoot,
            coreBridge = bridge,
            customSettingsManager = settings
        )

        val rom = RomIdentity.create(RomSaveIntegrityTest.HASH_A, "Emerald")
        val romDir = File(canonicalBaseDir, rom.storageKey).apply { mkdirs() }
        val staleDiskSav = ByteArray(RomSaveIntegrityTest.SRAM_SIZE_128K) { 0x22 }
        File(romDir, SaveStateFiles.BATTERY).writeBytes(staleDiskSav)
        val autoResume = File(romDir, SaveStateFiles.AUTO_RESUME).apply {
            writeBytes(ByteArray(RomSaveIntegrityTest.STATE_SIZE_256K) { 0x33 })
        }
        val markerFile = File(romDir, SaveStateFiles.PRESERVED_AUTO_RESUME)

        // 1. Read-only startup with pending resume keeps ROM loaded and preserves reference in memory only.
        val romFile = File(tempRoot, "emerald.gba").apply { writeBytes(ByteArray(2048) { 0x44 }) }
        val detectedIdentity = RomIdentity.fromFile(romFile, "Pokemon Emerald")
        val detectedRomDir = File(canonicalBaseDir, detectedIdentity.storageKey).apply { mkdirs() }
        val baseTime = 1_700_000_000_000L
        File(detectedRomDir, SaveStateFiles.BATTERY).apply {
            writeBytes(staleDiskSav)
            setLastModified(baseTime)
        }
        File(detectedRomDir, SaveStateFiles.AUTO_RESUME).apply {
            writeBytes(ByteArray(RomSaveIntegrityTest.STATE_SIZE_256K) { 0x33 })
            setLastModified(baseTime + 5_000L)
        }
        val detectedMarker = File(detectedRomDir, SaveStateFiles.PRESERVED_AUTO_RESUME)

        ssm.coreCoordinator.armRaHardcore(true)
        val sessionManager = RomSessionManager(
            saveStateManager = ssm,
            settingsManager = settings,
            customRomCacheDir = File(tempRoot, "rom_cache"),
            coreBridge = bridge
        )
        val switchRes = kotlinx.coroutines.runBlocking {
            sessionManager.switchRomFile(romFile, loadedProfiles = emptyList(), preferredTitle = "Pokemon Emerald")
        }
        assertTrue("Read-only startup with pending resume must keep ROM loaded", switchRes is SwitchResult.Success)
        assertEquals(LoadedRomStatus.BOUND, ssm.coreCoordinator.loadedRomSnapshot().status)
        assertTrue(ssm.hasPreservedAutoResume(detectedIdentity))
        assertFalse("Must NOT write marker file in read-only mode", detectedMarker.exists())
        val preserved = ssm.preservedAutoResumeFor(detectedIdentity)!!
        assertTrue(ssm.keepCurrentSessionOverPreservedAutoResume(detectedIdentity, preserved))
        assertFalse(ssm.hasPreservedAutoResume(detectedIdentity))
        assertFalse(detectedMarker.exists())

        // 2. Active battery export must fail closed if live SRAM capture fails (never fall back to stale canonical file).
        ssm.setActiveGame(rom)
        assertTrue(autoResume.exists())
        assertFalse(markerFile.exists())
        bridge.flushSaveRamResult = false
        val failedExportOut = ByteArrayOutputStream()
        assertFalse(
            "Live battery export must fail when live SRAM capture fails in read-only mode",
            ssm.exportBatterySave(rom, failedExportOut)
        )
        assertEquals(0, failedExportOut.size())
    }

    @Test
    fun saveShareStore_rejectsNullStreamAndOversizedStreamWithoutOverwrite_andRunsOffGlobalSaveLock() {
        val shareDir = File(tempRoot, "share_folder").apply { mkdirs() }
        val canonicalDir = File(tempRoot, "canonical_rom").apply { mkdirs() }
        val canonicalSav = File(canonicalDir, "battery.sav").apply {
            writeBytes(ByteArray(RomSaveIntegrityTest.SRAM_SIZE_128K) { 0x11 })
        }
        val existingShareBytes = "EXTERNAL_EMULATOR_SAVE_DO_NOT_CLOBBER".toByteArray()
        val existingShareFile = File(shareDir, "Emerald.sav").apply {
            writeBytes(existingShareBytes)
        }
        val identity = RomIdentity.create(RomSaveIntegrityTest.HASH_A, "Emerald")

        // (a) Existing shared doc whose openInputStream returns null must FAIL CLOSED (no overwrite).
        var outputOpenedOnNull = false
        val nullStreamStore = object : SaveShareStore() {
            override fun isEnabled(): Boolean = true
            override fun shareFolder(): DocumentFile = DocumentFile.fromFile(shareDir)
            override fun romBaseName(identity: RomIdentity): String = "Emerald"
            override fun openSharedFileInputStream(doc: DocumentFile): InputStream? = null
            override fun openSharedFileOutputStream(doc: DocumentFile): OutputStream? {
                outputOpenedOnNull = true
                return super.openSharedFileOutputStream(doc)
            }
        }
        assertEquals(SaveShareStore.Status.FAILED, nullStreamStore.export(identity, canonicalSav))
        assertFalse(outputOpenedOnNull)
        assertArrayEquals(existingShareBytes, existingShareFile.readBytes())

        // (b) Oversized existing shared doc fails closed with CONFLICT without reading unbounded bytes.
        var bytesRead = 0L
        var outputOpenedOnOversize = false
        val oversizedStore = object : SaveShareStore() {
            override fun isEnabled(): Boolean = true
            override fun shareFolder(): DocumentFile = DocumentFile.fromFile(shareDir)
            override fun romBaseName(identity: RomIdentity): String = "Emerald"
            override fun openSharedFileInputStream(doc: DocumentFile): InputStream = object : InputStream() {
                private val totalSimulated = 300L * 1024L * 1024L
                override fun read(): Int {
                    if (bytesRead >= totalSimulated) return -1
                    bytesRead++
                    return 0x3A
                }

                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (bytesRead >= totalSimulated) return -1
                    val chunk = minOf(len.toLong(), totalSimulated - bytesRead).toInt()
                    java.util.Arrays.fill(b, off, off + chunk, 0x3A.toByte())
                    bytesRead += chunk
                    return chunk
                }
            }
            override fun openSharedFileOutputStream(doc: DocumentFile): OutputStream? {
                outputOpenedOnOversize = true
                return super.openSharedFileOutputStream(doc)
            }
        }
        assertEquals(SaveShareStore.Status.CONFLICT, oversizedStore.export(identity, canonicalSav))
        assertFalse(outputOpenedOnOversize)
        assertTrue("Provider hash read must be strictly bounded, read=$bytesRead", bytesRead <= SaveShareStore.DEFAULT_MAX_SHARED_SAVE_BYTES + 1L)
        assertArrayEquals(existingShareBytes, existingShareFile.readBytes())

        // (c) SaveStateManager.flushBatterySave must release globalSaveLock BEFORE invoking SaveShareStore.export.
        var lockHeldDuringShareExport = true
        var shareCalled = false
        val lockCheckingShareStore = object : SaveShareStore() {
            override fun isEnabled(): Boolean = true
            override fun export(
                identity: RomIdentity,
                canonicalDir: File,
                canonicalBytes: ByteArray,
                targetBaseName: String?
            ): Status {
                shareCalled = true
                lockHeldDuringShareExport = Thread.holdsLock(SaveStateManager.globalSaveLock)
                return Status.WRITTEN
            }
        }
        val bridge = RomSaveIntegrityTest.TestCoreBridge().apply {
            currentSramBytes = ByteArray(RomSaveIntegrityTest.SRAM_SIZE_128K) { 0x55 }
        }
        val ssm = SaveStateManager(
            customBaseDir = tempRoot,
            coreBridge = bridge,
            customShareStore = lockCheckingShareStore
        )
        ssm.setActiveGame(identity)
        assertTrue(ssm.flushBatterySave(identity, mirrorSafAsync = false) is SaveWriteResult.Success)
        assertTrue(shareCalled)
        assertFalse("SaveShareStore.export must NOT run while holding globalSaveLock", lockHeldDuringShareExport)
    }

    @Test
    fun exportFailsClosedWhenSecureDirectoryStreamUnavailable() {
        val romA = "1111111111112222222222223333333333334444444444445555555555556666"
        File(canonicalBaseDir, romA).apply {
            mkdirs()
            File(this, "battery.sav").writeBytes(ByteArray(1024) { 0x19 })
        }

        // Plain DirectoryStream (NOT SecureDirectoryStream) must fail closed without reading files.
        var closedNonSecure = false
        SaveBackupExporter.directoryStreamOpenerForTest = {
            object : DirectoryStream<Path> {
                override fun iterator(): MutableIterator<Path> = mutableListOf<Path>().iterator()
                override fun close() {
                    closedNonSecure = true
                }
            }
        }
        val destZip = File(tempRoot, "non_secure.zip")
        val nonSecureResult = SaveBackupExporter.exportToFile(canonicalBaseDir, destZip)
        assertTrue(nonSecureResult is SaveBackupExporter.ExportResult.Failure)
        assertTrue(closedNonSecure)
        assertFalse(destZip.exists())

        // Exception opening directory stream must also fail closed.
        SaveBackupExporter.directoryStreamOpenerForTest = {
            throw IOException("SecureDirectoryStream unavailable")
        }
        val throwingResult = SaveBackupExporter.exportToFile(canonicalBaseDir, destZip)
        assertTrue(throwingResult is SaveBackupExporter.ExportResult.Failure)
        assertFalse(destZip.exists())
    }

    @Test
    fun flushBatterySave_whileHoldingGlobalSaveLock_runsShareExportOffLockAndSkipsStaleSequence() {
        val identity = RomIdentity.create(RomSaveIntegrityTest.HASH_A, "Emerald")
        val exportedPayloads = CopyOnWriteArrayList<Byte>()
        val lockStatesDuringExport = CopyOnWriteArrayList<Boolean>()
        val exportStarted = CountDownLatch(1)
        val allowExportToFinish = CountDownLatch(1)
        val exportFinished = CountDownLatch(1)

        val shareStore = object : SaveShareStore() {
            override fun isEnabled(): Boolean = true
            override fun export(
                identity: RomIdentity,
                canonicalDir: File,
                canonicalBytes: ByteArray,
                targetBaseName: String?
            ): Status {
                lockStatesDuringExport.add(Thread.holdsLock(SaveStateManager.globalSaveLock))
                exportStarted.countDown()
                allowExportToFinish.await(2, TimeUnit.SECONDS)
                exportedPayloads.add(canonicalBytes[0])
                exportFinished.countDown()
                return Status.WRITTEN
            }
        }

        val bridge = RomSaveIntegrityTest.TestCoreBridge().apply {
            currentSramBytes = ByteArray(RomSaveIntegrityTest.SRAM_SIZE_128K) { 0x11 }
        }
        val ssm = SaveStateManager(
            customBaseDir = tempRoot,
            coreBridge = bridge,
            customShareStore = shareStore
        )
        ssm.setActiveGame(identity)

        // 1. Calling flushBatterySave(..., mirrorSafAsync = false) while holding globalSaveLock
        // (as RomSessionManager, restartGame, and closeGame do) must NOT run or await share export under the lock.
        synchronized(SaveStateManager.globalSaveLock) {
            val res = ssm.flushBatterySave(identity, mirrorSafAsync = false)
            assertTrue(res is SaveWriteResult.Success)
            assertTrue(exportStarted.await(2, TimeUnit.SECONDS))
            assertEquals(listOf(false), lockStatesDuringExport.toList())
        }
        allowExportToFinish.countDown()
        assertTrue(exportFinished.await(2, TimeUnit.SECONDS))
        assertEquals(listOf(0x11.toByte()), exportedPayloads.toList())

        // 2. Submitting an older snapshot sequence after a newer flush must skip the stale snapshot
        // so the newer shared save is never overwritten.
        val queuedTasks = ArrayList<Runnable>()
        val manualExecutor = object : AbstractExecutorService() {
            @Volatile
            private var shutdownFlag = false
            override fun shutdown() { shutdownFlag = true }
            override fun shutdownNow(): MutableList<Runnable> {
                shutdownFlag = true
                return queuedTasks.toMutableList().also { queuedTasks.clear() }
            }
            override fun isShutdown(): Boolean = shutdownFlag
            override fun isTerminated(): Boolean = shutdownFlag && queuedTasks.isEmpty()
            override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean = true
            override fun execute(command: Runnable) {
                queuedTasks.add(command)
            }
        }

        val recordedBytes = ArrayList<Byte>()
        val orderedShareStore = object : SaveShareStore() {
            override fun isEnabled(): Boolean = true
            override fun export(
                identity: RomIdentity,
                canonicalDir: File,
                canonicalBytes: ByteArray,
                targetBaseName: String?
            ): Status {
                assertFalse("Share export must never hold globalSaveLock", Thread.holdsLock(SaveStateManager.globalSaveLock))
                recordedBytes.add(canonicalBytes[0])
                return Status.WRITTEN
            }
        }
        val orderedBridge = RomSaveIntegrityTest.TestCoreBridge().apply {
            currentSramBytes = ByteArray(RomSaveIntegrityTest.SRAM_SIZE_128K) { 0x22 }
        }
        val orderedSsm = SaveStateManager(
            customBaseDir = tempRoot,
            coreBridge = orderedBridge,
            customShareStore = orderedShareStore,
            customShareExportExecutor = manualExecutor
        )
        orderedSsm.setActiveGame(identity)

        // Queue flush #1 (0x22) and flush #2 (0x33) inside globalSaveLock before draining.
        synchronized(SaveStateManager.globalSaveLock) {
            assertTrue(orderedSsm.flushBatterySave(identity, mirrorSafAsync = false) is SaveWriteResult.Success)
            orderedBridge.currentSramBytes = ByteArray(RomSaveIntegrityTest.SRAM_SIZE_128K) { 0x33 }
            assertTrue(orderedSsm.flushBatterySave(identity, mirrorSafAsync = false) is SaveWriteResult.Success)
        }
        assertEquals(2, queuedTasks.size)

        // Drain queued tasks in order: seq=1 (0x22) is superseded by seq=2 (0x33) and skipped.
        queuedTasks.forEach { it.run() }
        queuedTasks.clear()
        assertEquals(listOf(0x33.toByte()), recordedBytes)

        // Also explicitly submit an older snapshot sequence after seq=2 already completed: must be skipped.
        val staleSnapshot = SaveStateManager.ShareExportSnapshot(
            identity = identity,
            canonicalDir = orderedSsm.canonicalRomDirPath(identity),
            bytes = ByteArray(RomSaveIntegrityTest.SRAM_SIZE_128K) { 0x11 },
            sequence = 1L
        )
        orderedSsm.submitShareExport(staleSnapshot)
        queuedTasks.forEach { it.run() }
        queuedTasks.clear()
        assertEquals(listOf(0x33.toByte()), recordedBytes)
    }

    @Test
    fun delayedShareExportAcrossRomSwitchTargetsOriginalRomFilename() {
        val shareDir = File(tempRoot, "share_rom_switch").apply { mkdirs() }
        val romA = RomIdentity.create(RomSaveIntegrityTest.HASH_A, "FireRed")
        val romB = RomIdentity.create(RomSaveIntegrityTest.HASH_B, "Emerald")
        val romABytes = ByteArray(RomSaveIntegrityTest.SRAM_SIZE_128K) { 0x41 }
        var activeRomUriName = "CustomFireRedRun"
        val createdFileNames = ArrayList<String>()
        val writtenFileNames = ArrayList<String>()
        val queuedTasks = ArrayList<Runnable>()
        val manualExecutor = object : AbstractExecutorService() {
            override fun shutdown() {}
            override fun shutdownNow(): MutableList<Runnable> = mutableListOf()
            override fun isShutdown(): Boolean = false
            override fun isTerminated(): Boolean = false
            override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean = true
            override fun execute(command: Runnable) { queuedTasks.add(command) }
        }
        // Run PRODUCTION SaveShareStore.export(4-arg) against a recording file provider so we prove
        // production code actually writes ROM A's bytes to CustomFireRedRun.sav (not ROM B's name).
        val shareStore = object : SaveShareStore() {
            override fun isEnabled(): Boolean = true
            override fun shareFolder(): DocumentFile = DocumentFile.fromFile(shareDir)
            override fun romBaseName(identity: RomIdentity): String = activeRomUriName
            override fun createSharedFile(dir: DocumentFile, fileName: String): DocumentFile {
                createdFileNames.add(fileName)
                val target = File(shareDir, fileName).apply { createNewFile() }
                return DocumentFile.fromFile(target)
            }
            override fun openSharedFileInputStream(doc: DocumentFile): InputStream =
                File(shareDir, doc.name!!).inputStream()
            override fun openSharedFileOutputStream(doc: DocumentFile): OutputStream {
                val name = doc.name!!
                writtenFileNames.add(name)
                return File(shareDir, name).outputStream()
            }
        }
        val bridge = RomSaveIntegrityTest.TestCoreBridge().apply {
            currentSramBytes = romABytes.copyOf()
        }
        val ssm = SaveStateManager(
            customBaseDir = tempRoot,
            coreBridge = bridge,
            customShareStore = shareStore,
            customShareExportExecutor = manualExecutor
        )
        ssm.setActiveGame(romA)

        // Flush ROM A inside globalSaveLock (as RomSessionManager does before switching to ROM B).
        synchronized(SaveStateManager.globalSaveLock) {
            assertTrue(ssm.flushBatterySave(romA, mirrorSafAsync = false) is SaveWriteResult.Success)
        }
        // Switch lastPlayedRomUri to ROM B BEFORE the delayed export task runs.
        activeRomUriName = "CustomEmeraldRun"
        ssm.setActiveGame(romB)

        assertEquals(1, queuedTasks.size)
        queuedTasks.forEach { it.run() }

        assertEquals(listOf("CustomFireRedRun.sav"), createdFileNames)
        assertEquals(listOf("CustomFireRedRun.sav"), writtenFileNames)
        val romAShared = File(shareDir, "CustomFireRedRun.sav")
        assertTrue("Production export must create CustomFireRedRun.sav", romAShared.isFile)
        assertArrayEquals(romABytes, romAShared.readBytes())
        assertFalse(
            "Delayed export must never target ROM B's filename",
            File(shareDir, "CustomEmeraldRun.sav").exists()
        )
    }

    @Test
    fun inFlightShareExportCannotOverwriteCompletedSharedImport() {
        val identity = RomIdentity.create(RomSaveIntegrityTest.HASH_A, "Emerald")
        val exportInFlight = CountDownLatch(1)
        val allowExportToFinish = CountDownLatch(1)
        val importStarted = CountDownLatch(1)
        val exportWaitSucceeded = AtomicReference<Boolean?>(null)
        val importedBytes = ByteArray(RomSaveIntegrityTest.SRAM_SIZE_128K) { 0x99.toByte() }
        val eventOrder = CopyOnWriteArrayList<String>()

        val shareStore = object : SaveShareStore() {
            override fun isEnabled(): Boolean = true
            override fun export(
                identity: RomIdentity,
                canonicalDir: File,
                canonicalBytes: ByteArray,
                targetBaseName: String?
            ): Status {
                eventOrder.add("export_start")
                exportInFlight.countDown()
                val released = allowExportToFinish.await(3, TimeUnit.SECONDS)
                exportWaitSucceeded.set(released)
                if (!released) {
                    eventOrder.add("export_timeout")
                    return Status.FAILED
                }
                // Simulate writing older export's hash marker while finishing.
                markInSync(canonicalDir, canonicalBytes)
                eventOrder.add("export_end")
                return Status.WRITTEN
            }

            override fun readShared(identity: RomIdentity, maxAllowedBytes: Int): Pair<String, ByteArray> {
                eventOrder.add("import_read")
                return "Emerald.sav" to importedBytes
            }

            override fun writeBackup(identity: RomIdentity, canonicalSave: File, ext: String): Boolean = true

            override fun markInSync(canonicalDir: File, bytes: ByteArray) {
                super.markInSync(canonicalDir, bytes)
                if (bytes[0] == 0x99.toByte()) {
                    eventOrder.add("import_mark_in_sync")
                }
            }
        }

        val bridge = RomSaveIntegrityTest.TestCoreBridge().apply {
            currentSramBytes = ByteArray(RomSaveIntegrityTest.SRAM_SIZE_128K) { 0x11 }
        }
        val ssm = SaveStateManager(
            customBaseDir = tempRoot,
            coreBridge = bridge,
            customShareStore = shareStore
        )
        ssm.setActiveGame(identity)

        // Start an in-flight background share export with older bytes (0x11).
        synchronized(SaveStateManager.globalSaveLock) {
            assertTrue(ssm.flushBatterySave(identity, mirrorSafAsync = false) is SaveWriteResult.Success)
        }
        assertTrue("Background share export never started", exportInFlight.await(3, TimeUnit.SECONDS))

        // Start loadSharedSave (0x99) concurrently while the older export is mid-flight.
        val importResult = AtomicReference<Boolean?>(null)
        val importThread = Thread {
            importStarted.countDown()
            importResult.set(ssm.loadSharedSave(identity))
        }.apply { start() }
        assertTrue("Importer thread never started", importStarted.await(3, TimeUnit.SECONDS))

        // Deterministically wait until importThread is actually BLOCKED on shareExportIoLock
        // while export still holds it (if serialization were missing, importThread would proceed
        // into import_read and terminate instead of blocking).
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
        while (importThread.state != Thread.State.BLOCKED && System.nanoTime() < deadline) {
            if (!importThread.isAlive) break
            Thread.yield()
        }
        assertEquals(
            "Importer thread must block on shareExportIoLock while export is in-flight (events=$eventOrder)",
            Thread.State.BLOCKED,
            importThread.state
        )
        assertFalse(
            "Importer must not read shared save while in-flight export holds shareExportIoLock",
            eventOrder.contains("import_read")
        )

        allowExportToFinish.countDown()
        importThread.join(5_000L)
        assertFalse("Importer thread did not finish in time", importThread.isAlive)
        assertEquals("Export latch timed out unexpectedly", true, exportWaitSucceeded.get())
        assertEquals(true, importResult.get())

        val exportEndIdx = eventOrder.indexOf("export_end")
        val importReadIdx = eventOrder.indexOf("import_read")
        val importMarkIdx = eventOrder.indexOf("import_mark_in_sync")
        assertTrue("In-flight export must finish before import proceeds: $eventOrder", exportEndIdx in 0 until importReadIdx)
        assertTrue("Import must mark in sync after export finishes: $eventOrder", importMarkIdx > exportEndIdx)

        val expectedImportHash = SaveShareStore.sha256(importedBytes)
        val actualLastHash = File(ssm.canonicalRomDirPath(identity), SaveShareStore.LAST_EXPORT).readText().trim()
        assertEquals(
            "Final shared_export.sha256 must match the imported save, not the older in-flight export",
            expectedImportHash,
            actualLastHash
        )
    }

    @Test
    fun failedImportDoesNotCancelQueuedShareExport() {
        val shareDir = File(tempRoot, "share_failed_import").apply { mkdirs() }
        val identity = RomIdentity.create(RomSaveIntegrityTest.HASH_A, "Emerald")
        val flushedBytes = ByteArray(RomSaveIntegrityTest.SRAM_SIZE_128K) { 0x42 }
        val queuedTasks = ArrayList<Runnable>()
        val manualExecutor = object : AbstractExecutorService() {
            override fun shutdown() {}
            override fun shutdownNow(): MutableList<Runnable> = mutableListOf()
            override fun isShutdown(): Boolean = false
            override fun isTerminated(): Boolean = false
            override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean = true
            override fun execute(command: Runnable) { queuedTasks.add(command) }
        }
        val shareStore = object : SaveShareStore() {
            override fun isEnabled(): Boolean = true
            override fun shareFolder(): DocumentFile = DocumentFile.fromFile(shareDir)
            override fun romBaseName(identity: RomIdentity): String = "Emerald"
            override fun readShared(identity: RomIdentity, maxAllowedBytes: Int): Pair<String, ByteArray>? = null
            override fun createSharedFile(dir: DocumentFile, fileName: String): DocumentFile {
                val target = File(shareDir, fileName).apply { createNewFile() }
                return DocumentFile.fromFile(target)
            }
            override fun openSharedFileInputStream(doc: DocumentFile): InputStream =
                File(shareDir, doc.name!!).inputStream()
            override fun openSharedFileOutputStream(doc: DocumentFile): OutputStream =
                File(shareDir, doc.name!!).outputStream()
        }
        val bridge = RomSaveIntegrityTest.TestCoreBridge().apply {
            currentSramBytes = flushedBytes.copyOf()
        }
        val ssm = SaveStateManager(
            customBaseDir = tempRoot,
            coreBridge = bridge,
            customShareStore = shareStore,
            customShareExportExecutor = manualExecutor
        )
        ssm.setActiveGame(identity)

        // Queue a valid flush export.
        synchronized(SaveStateManager.globalSaveLock) {
            assertTrue(ssm.flushBatterySave(identity, mirrorSafAsync = false) is SaveWriteResult.Success)
        }
        val seqAfterFlush = ssm.currentShareExportSeq(identity)

        // Failed battery import (truncated candidate) and failed loadSharedSave (null readShared)
        // must NOT advance the share-export sequence or cancel the queued valid export.
        assertFalse(ssm.importBatterySaveDetailed(identity, ByteArray(16) { 0x01 }.inputStream()).success)
        assertFalse(ssm.loadSharedSave(identity))
        assertEquals(seqAfterFlush, ssm.currentShareExportSeq(identity))

        assertEquals(1, queuedTasks.size)
        queuedTasks.forEach { it.run() }

        val exportedFile = File(shareDir, "Emerald.sav")
        assertTrue("Valid queued export must still write after failed imports", exportedFile.isFile)
        assertArrayEquals(flushedBytes, exportedFile.readBytes())
    }
}
