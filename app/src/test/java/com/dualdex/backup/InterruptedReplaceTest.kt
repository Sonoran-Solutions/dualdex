package com.dualdex.backup

import com.dualdex.emulator.LibretroCoreBridge
import com.dualdex.emulator.RomIdentity
import com.dualdex.emulator.SaveStateManager
import com.dualdex.emulator.storage.AtomicSaveFile
import com.dualdex.emulator.storage.BatteryReplaceJournal
import com.dualdex.emulator.storage.SaveWriteResult
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** The app dies while a restored battery save replaces a local one, and the game is opened again with the real save code. */
class InterruptedReplaceTest {
    @get:Rule val temp = TemporaryFolder()
    private lateinit var tree: BackupTestTree
    private val rom get() = tree.rom(1)
    private val now = System.currentTimeMillis()
    private val restored get() = tree.bytes(SRAM, 1)
    private val local get() = tree.bytes(SRAM, 50)

    /** Contains [local] as its SRAM, plus progress the battery save does not have. */
    private val progress get() = local + tree.bytes(100, 77)

    private class ProcessDeath : Error()

    /** A core whose state is its SRAM followed by everything else. */
    private class FakeCore : LibretroCoreBridge {
        var memory = ByteArray(SRAM + 100)
        override fun loadRom(romPath: String) = true
        override fun unloadRom() = true
        override fun resetCore() = Unit
        override fun stepFrame() = true
        override fun getSaveStateSize() = memory.size.toLong()
        override fun getSaveRamSize() = SRAM.toLong()
        override fun loadSaveRam(savePath: String): Boolean { memory = File(savePath).readBytes() + ByteArray(100); return true }
        override fun flushSaveRam(savePath: String): Boolean { File(savePath).writeBytes(memory.copyOf(SRAM)); return true }
        override fun saveState(statePath: String): Boolean { File(statePath).writeBytes(memory); return true }
        override fun loadState(statePath: String): Boolean { memory = File(statePath).readBytes(); return true }
    }

    @Before fun setUp() {
        tree = BackupTestTree(temp.newFolder("app"))
        val donor = BackupTestTree(temp.newFolder("donor"))
        donor.battery(rom, seed = 1, size = SRAM, modified = now - 90_000)
        tree.battery(rom, seed = 50, size = SRAM, modified = now - 60_000)
        tree.file("saves_v2/$rom/auto_resume.state", progress, now - 30_000)
        tree.cloudRestore(donor.cloudBackup())
    }

    @After fun clearHook() { AtomicSaveFile.syncHook = null }

    private fun live(name: String) = File(tree.files, "saves_v2/$rom/$name")
    private fun digests() = tree.digests(File(tree.files, "saves_v2/$rom")).filterKeys { !it.startsWith("metadata.json") }
    private fun replace() = CloudBackupRestoreCoordinator(tree.files).run { replaceConflicts(uiModel().conflicts) }

    /** Dies while the staged battery is synced. [atDeath] runs first and gets that file. */
    private fun dieWhileStagingTheBattery(atDeath: (File) -> Unit = {}) {
        AtomicSaveFile.syncHook = {
            val staged = tree.stagedBattery(rom)
            if (staged != null) {
                atDeath(staged)
                throw ProcessDeath()
            }
            it.fd.sync()
        }
        assertThrows(ProcessDeath::class.java) { replace() }
        AtomicSaveFile.syncHook = null
        assertTrue(live(BatteryReplaceJournal.FILE_NAME).exists())
        assertNull(tree.bootState(rom))
    }

    /** Opens the game, as `RomSessionManager` does. Returns the manager, the core and what resumed. */
    private fun open(): Triple<SaveStateManager, FakeCore, String?> {
        val core = FakeCore()
        val manager = SaveStateManager(customBaseDir = tree.files, coreBridge = core)
        val identity = RomIdentity(rom, "Game")
        manager.setActiveGame(identity)
        manager.loadBatterySave(identity)
        return Triple(manager, core, manager.loadNewestResumeState(identity))
    }

    /** What pausing does, twice. */
    private fun pauseTwice(manager: SaveStateManager) = repeat(2) {
        val identity = RomIdentity(rom, "Game")
        assertTrue(manager.flushBatterySave(identity) is SaveWriteResult.Success)
        assertTrue(manager.saveAutoResume(identity))
    }

    @Test fun deathBeforeTheSwapNeverLosesTheProgressInTheAutoResumeState() {
        dieWhileStagingTheBattery()
        val (manager, core, resumed) = open()
        assertEquals("auto_resume.state", resumed)
        assertArrayEquals(progress, core.memory)
        assertFalse(live("resume_barrier").exists())
        assertFalse(live(BatteryReplaceJournal.FILE_NAME).exists())
        pauseTwice(manager)
        assertArrayEquals(progress, live("auto_resume.state").readBytes())
        assertArrayEquals(local, live("battery.sav").readBytes())
        assertEquals("auto_resume.state", tree.bootState(rom))
        assertEquals("the restore can still be chosen", 1, CloudBackupRestoreCoordinator(tree.files).uiModel().conflicts.size)
    }

    @Test fun deathAfterTheSwapKeepsTheRestoredSaveProtected() {
        dieWhileStagingTheBattery { staged ->
            Files.move(staged.toPath(), live("battery.sav").toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
        val (manager, core, resumed) = open()
        assertNull(resumed)
        assertArrayEquals(restored, core.memory.copyOf(SRAM))
        assertTrue(live("resume_barrier").exists())
        assertFalse(live(BatteryReplaceJournal.FILE_NAME).exists())
        pauseTwice(manager)
        assertArrayEquals(restored, live("battery.sav").readBytes())
    }

    @Test fun rollbackRestoresExactlyWhatWasThereBefore() {
        // An earlier barrier, a state from the future, and one whose `.bak` is from the future.
        tree.file("saves_v2/$rom/resume_barrier", byteArrayOf(1), now - 45_000)
        tree.file("saves_v2/$rom/slot_1.state", tree.bytes(SRAM + 100, 5), now + 86_400_000)
        val slot2 = tree.file("saves_v2/$rom/slot_2.state", tree.bytes(SRAM + 100, 6), now + 86_400_000)
        assertTrue(AtomicSaveFile.writeBytes(slot2, tree.bytes(SRAM + 100, 7)))
        val before = digests() - "resume_barrier"
        val barrier = live("resume_barrier").lastModified()
        dieWhileStagingTheBattery()
        assertTrue(live("slot_1.state.no_autoload").exists())
        assertFalse(live("slot_2.state.bak.mtime").exists())
        assertTrue(BatteryReplaceJournal.recover(live("")))
        assertEquals(before, digests() - "resume_barrier" - checkNotNull(tree.stagedBattery(rom)).name)
        assertEquals(barrier, live("resume_barrier").lastModified())
        assertEquals("slot_1.state", tree.bootState(rom))
        assertTrue("settling again changes nothing", BatteryReplaceJournal.recover(live("")))
    }

    /** A `.bak` from the future whose provenance record does not describe it must stay unverified. */
    @Test fun rollbackNeverMakesAnUnverifiedBackupEligible() {
        val slot = live("slot_1.state")
        val future = now + 86_400_000
        val size = SRAM + 100
        val records = listOf("${future - 5000}:$size", "$future:${size - 1}", "garbage", "", "$future:$size:1")
        for (record in records) {
            live("slot_1.state.no_autoload").delete()
            slot.delete()
            tree.file("saves_v2/$rom/slot_1.state.bak", tree.bytes(size, 6), future)
            val provenance = tree.file("saves_v2/$rom/slot_1.state.bak.mtime", record.toByteArray())
            dieWhileStagingTheBattery()
            assertTrue(BatteryReplaceJournal.recover(live("")))
            assertArrayEquals(record, record.toByteArray(), provenance.readBytes())
            assertTrue(live("auto_resume.state").delete())
            assertEquals(record, AtomicSaveFile.RecoveryOutcome.RESTORED_WITHOUT_ORIGINAL_TIMESTAMP, AtomicSaveFile.restoreBackupDetailed(slot))
            assertNull(record, tree.bootState(rom))
            tree.file("saves_v2/$rom/auto_resume.state", progress, now - 30_000)
        }
    }

    @Test fun rollbackRestoresTheExactBytesOfAVerifiedRecord() {
        val slot = live("slot_1.state")
        val future = (now + 86_400_000) / 1000 * 1000
        tree.file("saves_v2/$rom/slot_1.state.bak", tree.bytes(SRAM + 100, 6), future)
        val record = " $future:${SRAM + 100}\n"
        val provenance = tree.file("saves_v2/$rom/slot_1.state.bak.mtime", record.toByteArray())
        dieWhileStagingTheBattery()
        assertFalse("removed while the replacement is unsettled", provenance.exists())
        assertTrue(BatteryReplaceJournal.recover(live("")))
        assertEquals(record, provenance.readText())
        assertEquals(AtomicSaveFile.RecoveryOutcome.RESTORED_WITH_ORIGINAL_TIMESTAMP, AtomicSaveFile.restoreBackupDetailed(slot))
    }

    @Test fun backupChangedAfterItsRecordWasRemovedStaysUnverified() {
        val slot = live("slot_1.state")
        val future = now + 86_400_000
        val backup = tree.file("saves_v2/$rom/slot_1.state.bak", tree.bytes(SRAM + 100, 6), future)
        tree.file("saves_v2/$rom/slot_1.state.bak.mtime", "${backup.lastModified()}:${SRAM + 100}".toByteArray())
        dieWhileStagingTheBattery()
        tree.file("saves_v2/$rom/slot_1.state.bak", tree.bytes(SRAM + 50, 7), future + 60_000)
        assertTrue(BatteryReplaceJournal.recover(live("")))
        assertEquals(AtomicSaveFile.RecoveryOutcome.RESTORED_WITHOUT_ORIGINAL_TIMESTAMP, AtomicSaveFile.restoreBackupDetailed(slot))
        assertEquals("auto_resume.state", tree.bootState(rom))
    }

    @Test fun startupSettlesEveryGameAndTheReplacementCanBeRepeated() {
        dieWhileStagingTheBattery()
        CloudBackupRestoreCoordinator(tree.files).importNonConflictingOnStartup()
        assertEquals("auto_resume.state", tree.bootState(rom))
        assertEquals(1, replace().imported)
        assertArrayEquals(restored, live("battery.sav").readBytes())
        assertArrayEquals(local, live("battery.sav.bak").readBytes())
        assertNull(tree.bootState(rom))
        assertFalse(live(BatteryReplaceJournal.FILE_NAME).exists())
    }

    @Test fun newerStorageSchemaIsNeverSettledByAnOlderApp() {
        dieWhileStagingTheBattery()
        val before = digests()
        CloudBackupRestoreCoordinator(tree.files, isReadOnly = { true }).run { uiModel(); importNonConflictingOnStartup() }
        assertEquals(before, digests())
    }

    private companion object { const val SRAM = 4096 }
}
