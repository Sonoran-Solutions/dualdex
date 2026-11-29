package com.dualdex.emulator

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
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Random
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
        SaveBackupExporter.syncHookForTest = null
        SaveBackupExporter.moveFileHookForTest = null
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

        // (a) Real mid-write failure AFTER payload bytes have already been written to the staging file.
        var bytesWrittenBeforeFailure = 0L
        val partialResult = SaveBackupExporter.exportToFile(
            canonicalBaseDir = canonicalBaseDir,
            destFile = destZip,
            storageSchemaVersion = StorageSchemaMigration.CURRENT_STORAGE_SCHEMA_VERSION,
            exportedAtMs = 1_750_000_000_000L
        ) { raw ->
            object : FilterOutputStream(raw) {
                override fun write(b: Int) {
                    if (bytesWrittenBeforeFailure > 0L) {
                        throw IOException("/data/user/0/com.dualdex/secret: ENOSPC mid-write")
                    }
                    out.write(b)
                    bytesWrittenBeforeFailure += 1L
                }

                override fun write(b: ByteArray, off: Int, len: Int) {
                    if (bytesWrittenBeforeFailure > 0L) {
                        throw IOException("/data/user/0/com.dualdex/secret: ENOSPC mid-write")
                    }
                    out.write(b, off, len)
                    bytesWrittenBeforeFailure += len.toLong()
                }
            }
        }
        assertTrue(bytesWrittenBeforeFailure > 0L)
        assertTrue(partialResult is SaveBackupExporter.ExportResult.Failure)
        val partialFailure = partialResult as SaveBackupExporter.ExportResult.Failure
        assertFalse(partialFailure.reason.contains("/data/"))
        assertFalse(partialFailure.reason.contains("ENOSPC"))
        assertArrayEquals(sentinel, destZip.readBytes())
        assertEquals(listOf(destZip.name), destDir.listFiles()?.map { it.name })

        // (b) Real central-directory failure inside ZipOutputStream.finish()/flush()/close()
        // after all entries (including manifest.json) are closed.
        var cenFailureInjected = false
        val finishFailResult = SaveBackupExporter.exportToFile(
            canonicalBaseDir = canonicalBaseDir,
            destFile = destZip,
            storageSchemaVersion = StorageSchemaMigration.CURRENT_STORAGE_SCHEMA_VERSION,
            exportedAtMs = 1_750_000_000_000L
        ) { raw ->
            object : FilterOutputStream(raw) {
                private fun containsCenHeader(buf: ByteArray, off: Int, len: Int): Boolean {
                    for (i in off..(off + len - 4)) {
                        if (buf[i] == 0x50.toByte() &&
                            buf[i + 1] == 0x4B.toByte() &&
                            buf[i + 2] == 0x01.toByte() &&
                            buf[i + 3] == 0x02.toByte()
                        ) {
                            return true
                        }
                    }
                    return false
                }

                override fun write(b: ByteArray, off: Int, len: Int) {
                    if (containsCenHeader(b, off, len)) {
                        cenFailureInjected = true
                        throw IOException("/data/user/0/com.dualdex/secret: ENOSPC during central directory")
                    }
                    out.write(b, off, len)
                }
            }
        }

        assertTrue("Expected failure injection while writing ZIP central directory", cenFailureInjected)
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
}
