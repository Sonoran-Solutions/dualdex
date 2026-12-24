package com.dualdex.backup

import com.dualdex.backup.CloudBackupRestoreStager.ApplyResult
import com.dualdex.backup.CloudRestorePlan.Classification
import com.dualdex.backup.CloudRestorePlan.Kind
import com.dualdex.backup.CloudRestorePlan.UnitKey
import com.dualdex.emulator.storage.SaveStateFiles
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class CloudBackupRestoreStagerTest {
    @get:Rule val temp = TemporaryFolder()
    private lateinit var source: BackupTestTree
    private lateinit var target: BackupTestTree
    private lateinit var stager: CloudBackupRestoreStager
    private val romA get() = source.rom(1)
    private val romB get() = source.rom(2)
    private val stagingDir get() = File(target.files, CloudBackupRestoreStager.STAGING_DIR)

    @Before fun setUp() {
        source = BackupTestTree(temp.newFolder("old-device"))
        target = BackupTestTree(temp.newFolder("new-device"))
        stager = CloudBackupRestoreStager(target.files)
        source.battery(romA, seed = 1, modified = 1_600_000_000_000)
        source.metadata(romA, "Alpha")
        source.file("saves_v2/$romA/auto_resume.state", source.bytes(5000, 9), 1_600_000_100_000)
        source.battery(romB, seed = 2)
        source.nuzlocke(romA)
        source.legacyCatalog(romA)
    }

    private fun snapshotBytes(tree: BackupTestTree = source): ByteArray {
        var bytes: ByteArray? = null
        DualDexBackupPolicy(tree.files, tree.prefs).fullBackup(true, false, 0, { error("not a transfer") }) { bytes = it.readBytes() }
        return checkNotNull(bytes)
    }

    private fun receive(bytes: ByteArray = snapshotBytes()): CloudRestorePlan {
        assertTrue(stager.receiveSnapshot(bytes.inputStream(), bytes.size.toLong()))
        return stager.finishRestore()
    }

    private fun CloudRestorePlan.of(rom: String, kind: Kind = Kind.SAVES) = items.single { it.romSha256 == rom && it.kind == kind }
    private fun replace(rom: String) = stager.replaceConflicts(setOf(UnitKey(Kind.SAVES, rom)), null)
        .entries.single { it.key.unit == UnitKey(Kind.SAVES, rom) }.value
    private fun live(path: String) = File(target.files, path)

    @Test fun stagingAndPlanningNeverTouchLiveSaves() {
        target.battery(romA, seed = 50)
        val before = target.digests().filterKeys { !it.startsWith(CloudBackupRestoreStager.STAGING_DIR) }
        val plan = receive()
        assertEquals(Classification.CONFLICT_LOCAL_EXISTS, plan.of(romA).classification)
        assertEquals("Alpha", plan.of(romA).displayName)
        assertEquals(Classification.SAFE_TO_IMPORT_NEW, plan.of(romB).classification)
        assertEquals(Classification.SAFE_TO_IMPORT_NEW, plan.of(romA, Kind.NUZLOCKE).classification)
        assertEquals(before, target.digests().filterKeys { !it.startsWith(CloudBackupRestoreStager.STAGING_DIR) })
    }

    @Test fun freshDeviceImportsEverythingWithOriginalTimestamps() {
        receive()
        val results = stager.applyNonConflicting(activeRomSha256 = null)
        assertEquals(setOf(ApplyResult.APPLIED), results.values.toSet())
        for (path in listOf(
            "saves_v2/$romA/battery.sav", "saves_v2/$romA/metadata.json", "saves_v2/$romA/auto_resume.state",
            "saves_v2/$romB/battery.sav", "nuzlocke/$romA.json"
        )) assertArrayEquals(path, File(source.files, path).readBytes(), live(path).readBytes())
        assertEquals(1_600_000_000_000, live("saves_v2/$romA/battery.sav").lastModified())
        assertEquals("auto_resume.state", SaveStateFiles.newestResumeState(live("saves_v2/$romA"))?.name)
        // The assignment file is keyed by the old device's paths and is never applied.
        assertFalse(File(target.prefs, "dualdex_legacy_catalog.xml").exists())
        assertTrue(stager.plan().items.isEmpty())
        assertFalse(File(stagingDir, "pending.zip").exists())
    }

    @Test fun conflictingLocalSaveIsNeverOverwrittenWithoutAChoice() {
        val local = target.battery(romA, seed = 50).readBytes()
        receive()
        val results = stager.applyNonConflicting(null).mapKeys { it.key.romSha256 to it.key.kind }
        assertEquals(ApplyResult.NOT_APPLICABLE, results[romA to Kind.SAVES])
        assertEquals(ApplyResult.APPLIED, results[romB to Kind.SAVES])
        assertArrayEquals(local, live("saves_v2/$romA/battery.sav").readBytes())
        assertFalse(live("saves_v2/$romA/auto_resume.state").exists())
        // Only the undecided conflict is left, and it survives a new instance.
        val remaining = CloudBackupRestoreStager(target.files).plan()
        assertEquals(listOf(romA), remaining.items.map { it.romSha256 })
        assertArrayEquals(local, live("saves_v2/$romA/battery.sav").readBytes())
    }

    @Test fun anyLocalStateOrBackupCopyCountsAsAConflict() {
        for (name in listOf("battery.sav.bak", "slot_1.state", "battery.pre-import-20260101-000000.sav")) {
            target.file("saves_v2/$romB/$name", byteArrayOf(1))
            assertEquals(name, Classification.CONFLICT_LOCAL_EXISTS, receive().of(romB).classification)
            live("saves_v2/$romB/$name").delete()
        }
        target.metadata(romB)
        assertEquals(Classification.SAFE_TO_IMPORT_NEW, receive().of(romB).classification)
    }

    @Test fun explicitReplaceKeepsLocalInBakAndBlocksOlderStatesFromBooting() {
        val local = target.battery(romA, seed = 50).readBytes()
        val localState = target.file("saves_v2/$romA/auto_resume.state", target.bytes(5000, 77), 1_690_000_000_000).readBytes()
        receive()
        assertEquals(ApplyResult.APPLIED, replace(romA))
        assertArrayEquals(File(source.files, "saves_v2/$romA/battery.sav").readBytes(), live("saves_v2/$romA/battery.sav").readBytes())
        assertArrayEquals(local, live("saves_v2/$romA/battery.sav.bak").readBytes())
        assertArrayEquals(localState, live("saves_v2/$romA/auto_resume.state").readBytes())
        val barrier = live("saves_v2/$romA/resume_barrier").lastModified()
        assertNull(SaveStateFiles.newestResumeState(live("saves_v2/$romA"), barrier))
    }

    @Test fun retriedReplaceKeepsTheLocalSaveInBak() {
        val local = target.battery(romA, seed = 50).readBytes()
        receive()
        // A directory where the barrier belongs makes the step after the battery swap fail.
        val blocker = live("saves_v2/$romA/resume_barrier/x").apply { mkdirs() }
        assertEquals(ApplyResult.FAILED, replace(romA))
        assertEquals(Classification.CONFLICT_LOCAL_EXISTS, stager.plan().of(romA).classification)
        blocker.parentFile!!.deleteRecursively()
        assertEquals(ApplyResult.APPLIED, replace(romA))
        assertArrayEquals(source.bytes(4096, 1), live("saves_v2/$romA/battery.sav").readBytes())
        assertArrayEquals(local, live("saves_v2/$romA/battery.sav.bak").readBytes())
    }

    @Test fun localMetadataAloneDoesNotBlockAnImport() {
        val localMetadata = target.metadata(romA, "Local name").readBytes()
        receive()
        assertEquals(setOf(ApplyResult.APPLIED), stager.applyNonConflicting(null).values.toSet())
        assertArrayEquals(localMetadata, live("saves_v2/$romA/metadata.json").readBytes())
        assertArrayEquals(source.bytes(4096, 1), live("saves_v2/$romA/battery.sav").readBytes())
    }

    @Test fun replacingWithOnlyCollidingStatesKeepsTheStagedCopy() {
        val local = target.file("saves_v2/$romA/auto_resume.state", target.bytes(5000, 77)).readBytes()
        assertTrue(File(source.files, "saves_v2/$romA/battery.sav").delete())
        receive()
        assertEquals(ApplyResult.NOT_APPLICABLE, replace(romA))
        assertArrayEquals(local, live("saves_v2/$romA/auto_resume.state").readBytes())
        assertEquals(Classification.CONFLICT_LOCAL_EXISTS, stager.plan().of(romA).classification)
    }

    @Test fun snapshotWithOnlyInvalidUnitsLeftIsSetAside() {
        receive()
        val saves = File(target.files, "saves_v2").apply { mkdirs() }
        Files.createSymbolicLink(File(saves, romA).toPath(), temp.newFolder("outside").toPath())
        stager.applyNonConflicting(null)
        assertArrayEquals(source.bytes(4096, 2), live("saves_v2/$romB/battery.sav").readBytes())
        assertEquals(listOf("rejected.zip"), stagingDir.list()!!.toList())
        assertEquals(1, stager.plan().unusableFiles)
        assertTrue(stager.discard())
        assertFalse(stagingDir.exists())
    }

    @Test fun loadedRomIsDeferredAndUnknownConflictsAreIgnored() {
        receive()
        val results = stager.applyNonConflicting(activeRomSha256 = romB.uppercase())
        assertEquals(ApplyResult.DEFERRED_ROM_ACTIVE, results.entries.single { it.key.romSha256 == romB }.value)
        assertFalse(live("saves_v2/$romB").exists())
        assertEquals(ApplyResult.NOT_APPLICABLE, replace(romB))
        assertEquals(setOf(ApplyResult.APPLIED), stager.applyNonConflicting(null).values.toSet())
    }

    @Test fun symlinkedTargetsAreRejectedAndNothingIsWrittenThroughThem() {
        val outside = temp.newFolder("outside")
        val saves = File(target.files, "saves_v2")
        // Save root.
        Files.createSymbolicLink(saves.toPath(), outside.toPath())
        assertEquals(Classification.REJECTED_INVALID, receive().of(romA).classification)
        stager.applyNonConflicting(null)
        assertTrue(outside.list()!!.isEmpty())
        Files.delete(saves.toPath())
        // ROM directory.
        saves.mkdirs()
        Files.createSymbolicLink(File(saves, romA).toPath(), outside.toPath())
        assertEquals(Classification.REJECTED_INVALID, receive().of(romA).classification)
        assertEquals(Classification.SAFE_TO_IMPORT_NEW, stager.plan().of(romB).classification)
        stager.applyNonConflicting(null)
        assertTrue(outside.list()!!.isEmpty())
        Files.delete(File(saves, romA).toPath())
        // Save file and its write-side sidecar.
        for (name in listOf("battery.sav", "battery.sav.tmp")) {
            val link = File(saves, "$romA/$name")
            link.parentFile!!.mkdirs()
            Files.createSymbolicLink(link.toPath(), File(outside, "victim").toPath())
            assertEquals(name, Classification.REJECTED_INVALID, receive().of(romA).classification)
            Files.delete(link.toPath())
        }
        assertTrue(outside.list()!!.isEmpty())
    }

    @Test fun symlinkedQuarantineReceivesNothingButStreamIsConsumed() {
        val outside = temp.newFolder("outside")
        Files.createSymbolicLink(stagingDir.toPath(), outside.toPath())
        val input = (snapshotBytes() + byteArrayOf(42)).inputStream()
        assertFalse(stager.receiveSnapshot(input, input.available() - 1L))
        assertEquals(42, input.read())
        assertTrue(outside.list()!!.isEmpty())
    }

    @Test fun damagedSnapshotIsSetAsideAndEarlierPendingOneSurvives() {
        receive()
        val good = File(stagingDir, "pending.zip").readBytes()
        val bad = snapshotBytes().also { it[200] = (it[200].toInt() xor 1).toByte() }
        assertNotNull(receive(bad).rejection)
        assertArrayEquals(bad, File(stagingDir, "rejected.zip").readBytes())
        assertArrayEquals(good, File(stagingDir, "pending.zip").readBytes())
        assertEquals(3, stager.plan().items.size)
    }

    @Test fun truncatedOrOversizedStreamsAreNotStaged() {
        val bytes = snapshotBytes()
        assertFalse(stager.receiveSnapshot(bytes.copyOf(100).inputStream(), bytes.size.toLong()))
        assertNotNull(stager.finishRestore().rejection)
        val size = CloudBackupSnapshotCodec.MAX_ARCHIVE_BYTES + 1
        assertFalse(stager.receiveSnapshot(ByteArray(size.toInt()).inputStream(), size))
        assertEquals(emptyList<String>(), stagingDir.list().orEmpty().toList())
    }

    @Test fun pendingSnapshotTamperedAfterStagingIsNotApplied() {
        receive()
        val pending = File(stagingDir, "pending.zip")
        pending.writeBytes(pending.readBytes().also { it[200] = (it[200].toInt() xor 1).toByte() })
        assertNotNull(stager.plan().rejection)
        assertTrue(stager.applyNonConflicting(null).isEmpty())
        assertFalse(live("saves_v2").exists())
    }

    @Test fun nextCloudBackupCarriesSavesThatWereNeverImported() {
        target.battery(romA, seed = 50)
        receive()
        val next = File(temp.root, "next.zip").apply { writeBytes(snapshotBytes(target)) }
        val manifest = CloudBackupSnapshotCodec.verify(next)
        val byPath = manifest.entries.associateBy { it.relativePath }
        assertArrayEquals(target.bytes(4096, 50), CloudBackupSnapshotCodec.readEntry(next, byPath.getValue("saves_v2/$romA/battery.sav")))
        assertArrayEquals(source.bytes(4096, 2), CloudBackupSnapshotCodec.readEntry(next, byPath.getValue("saves_v2/$romB/battery.sav")))
        // States of a ROM with a local save belong to the other timeline and stay behind.
        assertFalse("saves_v2/$romA/auto_resume.state" in byPath)
    }
}
