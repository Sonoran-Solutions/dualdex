package com.dualdex.backup

import com.dualdex.backup.CloudBackupRestoreCoordinator.Outcome
import com.dualdex.backup.CloudBackupStatus.Event
import com.dualdex.backup.CloudRestorePlan.Kind
import com.dualdex.backup.CloudRestorePlan.UnitKey
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class CloudBackupRestoreCoordinatorTest {
    @get:Rule val temp = TemporaryFolder()
    private lateinit var source: BackupTestTree
    private lateinit var target: BackupTestTree
    private var activeRom: String? = null
    private var readOnly = false
    private lateinit var coordinator: CloudBackupRestoreCoordinator
    private val romA get() = source.rom(1)
    private val romB get() = source.rom(2)
    private val staging get() = File(target.files, CloudBackupRestoreStager.STAGING_DIR)

    @Before fun setUp() {
        source = BackupTestTree(temp.newFolder("old-device"))
        target = BackupTestTree(temp.newFolder("new-device"))
        coordinator = CloudBackupRestoreCoordinator(target.files, { readOnly }, { activeRom })
        source.battery(romA, seed = 1)
        source.metadata(romA, "Alpha")
        source.battery(romB, seed = 2)
        source.metadata(romB, "Beta")
    }

    /** Goes through the same policy the Android agent uses. */
    private fun restoreFromCloud() {
        var bytes = ByteArray(0)
        DualDexBackupPolicy(source.files, source.prefs).fullBackup(true, false, 0, {}) { bytes = it.readBytes() }
        DualDexBackupPolicy(target.files, target.prefs).apply {
            restoreFile(bytes.inputStream(), bytes.size.toLong(), target.snapshot, false) { error("must be staged") }
            restoreFinished()
        }
    }

    private fun battery(rom: String) = File(target.files, "saves_v2/$rom/battery.sav")
    private fun live() = target.digests().filterKeys { it.startsWith("saves_v2/") || it.startsWith("nuzlocke/") }
    private val restoreRecord get() = target.status.last(restore = true)

    @Test fun freshInstallImportsEverythingAtStartupAndCleansStaging() {
        restoreFromCloud()
        assertEquals(Outcome(imported = 2), coordinator.importNonConflictingOnStartup())
        assertArrayEquals(source.bytes(4096, 1), battery(romA).readBytes())
        assertArrayEquals(source.bytes(4096, 2), battery(romB).readBytes())
        assertFalse(staging.exists())
        assertEquals(Event.RESTORE_IMPORTED, restoreRecord?.event)
        assertEquals(2L, restoreRecord?.counts?.get("IMPORTED"))
        // Repeating it changes nothing, including the record.
        val before = target.digests()
        assertEquals(Outcome(), coordinator.importNonConflictingOnStartup())
        assertEquals(before, target.digests())
    }

    @Test fun mixedInstallImportsOnlyTheNewRomAndKeepsTheConflictStaged() {
        val local = target.battery(romB, seed = 50).readBytes()
        restoreFromCloud()
        assertEquals(Outcome(imported = 1, conflicts = 1), coordinator.importNonConflictingOnStartup())
        assertArrayEquals(source.bytes(4096, 1), battery(romA).readBytes())
        assertArrayEquals(local, battery(romB).readBytes())
        assertFalse(File(target.files, "saves_v2/$romB/battery.sav.bak").exists())

        // Still there for Settings after another start, and the first import stays on record.
        val before = target.digests()
        assertEquals(Outcome(conflicts = 1), coordinator.importNonConflictingOnStartup())
        assertEquals(before, target.digests())
        assertEquals(Event.RESTORE_PENDING_IMPORT, restoreRecord?.event)
        assertEquals(1L, restoreRecord?.counts?.get("IMPORTED"))
        val model = coordinator.uiModel()
        assertEquals(setOf(UnitKey(Kind.SAVES, romB)), model.conflicts)
        assertTrue(model.canReplace && model.canDiscard)
        assertFalse(model.canImport)
        assertTrue("Beta" in model.replaceMessage && "Alpha" !in model.replaceMessage)
    }

    @Test fun confirmedReplaceBacksUpTheLocalSaveAndCleansStaging() {
        val local = target.battery(romB, seed = 50).readBytes()
        restoreFromCloud()
        coordinator.importNonConflictingOnStartup()
        assertEquals(Outcome(imported = 1), coordinator.replaceConflicts(coordinator.uiModel().conflicts))
        assertArrayEquals(source.bytes(4096, 2), battery(romB).readBytes())
        assertArrayEquals(local, File(target.files, "saves_v2/$romB/battery.sav.bak").readBytes())
        assertFalse(staging.exists())
        assertEquals(Event.RESTORE_IMPORTED, restoreRecord?.event)
    }

    @Test fun replaceTouchesOnlyTheReviewedConflicts() {
        target.battery(romA, seed = 40)
        val localB = target.battery(romB, seed = 50).readBytes()
        restoreFromCloud()
        assertEquals(Outcome(imported = 1, conflicts = 1), coordinator.replaceConflicts(setOf(UnitKey(Kind.SAVES, romA))))
        assertArrayEquals(localB, battery(romB).readBytes())
    }

    @Test fun discardDeletesStagingWithoutTouchingSavesOrFollowingLinks() {
        target.battery(romB, seed = 50)
        restoreFromCloud()
        val outside = temp.newFolder("outside")
        val victim = File(outside, "keep").apply { writeText("x") }
        Files.createSymbolicLink(File(staging, "link").toPath(), outside.toPath())
        val before = live()
        assertTrue(coordinator.discard())
        assertFalse(staging.exists())
        assertTrue(victim.exists())
        assertEquals(before, live())
        assertEquals(Event.RESTORE_DISCARDED, restoreRecord?.event)
        assertEquals(0, coordinator.uiModel().pendingCount)
        assertNull(coordinator.uiModel().stagedLine)
    }

    @Test fun startupWaitsWhileARomIsLoadedAndTheButtonSkipsOnlyThatRom() {
        restoreFromCloud()
        activeRom = romA
        val before = target.digests()
        assertEquals(Outcome(), coordinator.importNonConflictingOnStartup())
        assertEquals(before, target.digests())
        assertEquals(Outcome(imported = 1, deferred = 1, pendingNew = 1), coordinator.importNew())
        assertFalse(battery(romA).exists())
        assertTrue(battery(romB).exists())
    }

    @Test fun newerStorageSchemaBlocksEveryChange() {
        target.battery(romB, seed = 50)
        restoreFromCloud()
        readOnly = true
        val before = target.digests()
        coordinator.importNonConflictingOnStartup()
        coordinator.importNew()
        coordinator.replaceConflicts(setOf(UnitKey(Kind.SAVES, romB)))
        assertFalse(coordinator.discard())
        assertEquals(before, target.digests())
        val model = coordinator.uiModel()
        assertFalse(model.canImport || model.canReplace || model.canDiscard)
    }

    @Test fun damagedStagedSnapshotIsReportedAndNeverApplied() {
        restoreFromCloud()
        val pending = File(staging, "pending.zip")
        pending.writeBytes(pending.readBytes().also { it[200] = (it[200].toInt() xor 1).toByte() })
        assertEquals(Outcome(rejected = 1), coordinator.importNonConflictingOnStartup())
        assertTrue(live().isEmpty())
        assertEquals(Event.RESTORE_REJECTED, restoreRecord?.event)
        val model = coordinator.uiModel()
        assertTrue(model.canDiscard)
        assertFalse(model.canImport || model.canReplace)
    }

    @Test fun deviceTransferConflictIsOfferedInSettingsButNeverImportedAtStartup() {
        val local = target.battery(romB, seed = 50).readBytes()
        val policy = DualDexBackupPolicy(target.files, target.prefs)
        fun transfer(name: String, bytes: ByteArray) = policy.restoreFile(
            bytes.inputStream(), bytes.size.toLong(), File(target.files, "saves_v2/$romB/$name"), false, 1_650_000_000_000
        ) { error("must be staged") }
        transfer("battery.sav", target.bytes(4096, 7))
        transfer("battery.sav.bak", target.bytes(4096, 8))
        policy.restoreFinished()

        assertEquals(Outcome(conflicts = 1), coordinator.importNonConflictingOnStartup())
        assertArrayEquals(local, battery(romB).readBytes())
        assertEquals(Outcome(imported = 1), coordinator.replaceConflicts(coordinator.uiModel().conflicts))
        assertArrayEquals(target.bytes(4096, 7), battery(romB).readBytes())
        assertEquals(1_650_000_000_000, battery(romB).lastModified())
        assertArrayEquals(local, File(target.files, "saves_v2/$romB/battery.sav.bak").readBytes())
        // The old device's recovery copy cannot be imported, so it is kept until the user discards it.
        assertTrue(File(staging, "device_tree/saves_v2/$romB/battery.sav.bak").exists())
        assertEquals(0, coordinator.uiModel().pendingCount)
        assertTrue(coordinator.uiModel().canDiscard)
    }

    @Test fun sameRomStagedTwiceNeverPushesTheLocalSaveOutOfBak() {
        val local = target.battery(romB, seed = 50).readBytes()
        restoreFromCloud()
        target.file("cloud_restore_staging/device_tree/saves_v2/$romB/battery.sav", target.bytes(4096, 7))
        val outcome = coordinator.replaceConflicts(setOf(UnitKey(Kind.SAVES, romB)))
        assertEquals(1, outcome.imported)
        assertArrayEquals(source.bytes(4096, 2), battery(romB).readBytes())
        assertArrayEquals(local, File(target.files, "saves_v2/$romB/battery.sav.bak").readBytes())
        assertEquals(1, outcome.conflicts)
    }

    @Test fun recordedStatusHoldsNoTitlesPathsOrHashes() {
        target.battery(romB, seed = 50)
        restoreFromCloud()
        coordinator.importNonConflictingOnStartup()
        val raw = File(target.files, CloudBackupStatus.FILE_NAME).readText()
        for (secret in listOf(romA, romB, "Alpha", "Beta", "saves_v2", temp.root.path)) assertFalse(secret, secret in raw)
    }
}
