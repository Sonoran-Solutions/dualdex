package com.dualdex.backup

import com.dualdex.backup.CloudRestorePlan.Kind
import com.dualdex.companion.CompanionViewModel
import com.dualdex.emulator.RomIdentity
import com.dualdex.emulator.storage.AtomicSaveFile
import com.dualdex.nuzlocke.NuzlockeRunState
import com.dualdex.nuzlocke.NuzlockeStore
import com.dualdex.nuzlocke.NuzlockeStoreTestApi
import com.dualdex.nuzlocke.NuzlockeWriteQueue
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** A restored Nuzlocke run against writes the app had already queued for the run it replaces. */
@OptIn(NuzlockeStoreTestApi::class)
class NuzlockeRestoreRaceTest {
    @get:Rule val temp = TemporaryFolder()
    private lateinit var tree: BackupTestTree
    private lateinit var coordinator: CloudBackupRestoreCoordinator
    private val dir get() = File(tree.files, "nuzlocke")
    private val disk get() = NuzlockeStore(dir)
    private val romA get() = tree.rom(1)
    private val romB get() = tree.rom(2)

    /** When set, the next write of that ROM blocks before its rename until [release]. */
    @Volatile private var blockedRom: String? = null
    @Volatile private var failMoves = false
    private val entered = CountDownLatch(1)
    private val release = CountDownLatch(1)
    private lateinit var appStore: NuzlockeStore

    @Before fun setUp() {
        tree = BackupTestTree(temp.newFolder("app"))
        coordinator = CloudBackupRestoreCoordinator(tree.files)
        appStore = NuzlockeStore(dir, object : NuzlockeStore.FileOps {
            override fun forceFile(channel: FileChannel) = NuzlockeStore.DefaultFileOps.forceFile(channel)
            override fun forceDir(dir: Path) = NuzlockeStore.DefaultFileOps.forceDir(dir)
            override fun atomicMove(source: Path, target: Path) {
                if (failMoves) throw IOException("disk full")
                if (target.fileName.toString() == "$blockedRom.json") {
                    entered.countDown()
                    check(release.await(10, TimeUnit.SECONDS))
                }
                NuzlockeStore.DefaultFileOps.atomicMove(source, target)
            }
        })
        assertTrue(disk.save(romA, run(romA, 10)))
        val donor = BackupTestTree(temp.newFolder("donor"))
        assertTrue(NuzlockeStore(File(donor.files, "nuzlocke")).save(romA, run(romA, RESTORED)))
        tree.cloudRestore(donor.cloudBackup())
    }

    @After fun clearHook() { AtomicSaveFile.syncHook = null }

    private fun run(rom: String, levelCap: Int) = NuzlockeRunState(rom, enabled = true, levelCap = levelCap)
    private fun cap(rom: String = romA) = disk.load(rom).levelCap
    private fun backupCap() = disk.decode(File(dir, "$romA.json.bak").readText(), romA)?.levelCap
    private fun viewModel() = CompanionViewModel(nuzlockeStore = appStore)
    private fun reviewed() = coordinator.uiModel().conflicts.also { assertEquals(listOf(Kind.NUZLOCKE), it.map { unit -> unit.unit.kind }) }

    @Test fun writeInFlightFinishesFirstAndTheRestoredRunWins() {
        val vm = viewModel()
        vm.setRomIdentity(RomIdentity(romA, "A"))
        val reviewed = reviewed()
        blockedRom = romA
        vm.setNuzlockeLevelCap(20)
        assertTrue(entered.await(10, TimeUnit.SECONDS))
        vm.setNuzlockeLevelCap(21) // Queued behind the blocked one.
        vm.setRomIdentity(RomIdentity(romB, "B"))

        var outcome: CloudBackupRestoreCoordinator.Outcome? = null
        val restore = thread { outcome = coordinator.replaceConflicts(reviewed) }
        // Deterministic hand-over: the restore must reach the file lock the blocked write holds.
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (restore.state != Thread.State.WAITING && System.nanoTime() < deadline) Thread.sleep(1)
        assertEquals(Thread.State.WAITING, restore.state)
        release.countDown()
        restore.join(10_000)
        assertTrue(vm.awaitNuzlockePersistence(10_000))
        assertEquals(1, outcome?.imported)
        assertEquals(RESTORED, cap())
        assertEquals("the newest local progress is what was replaced", 21, backupCap())

        vm.setRomIdentity(RomIdentity(romA, "A"))
        assertEquals(RESTORED, vm.nuzlockeState.value?.levelCap)
    }

    @Test fun writeStillQueuedBehindAnotherRomNeverLandsAfterTheRestore() {
        val vm = viewModel()
        val reviewed = reviewed()
        vm.setRomIdentity(RomIdentity(romB, "B"))
        blockedRom = romB
        vm.setNuzlockeLevelCap(30)
        assertTrue(entered.await(10, TimeUnit.SECONDS))
        vm.setRomIdentity(RomIdentity(romA, "A"))
        vm.setNuzlockeLevelCap(20)
        vm.setRomIdentity(RomIdentity(romB, "B"))
        // ROM B's stuck write must not hold up a restore of ROM A.
        assertEquals(1, coordinator.replaceConflicts(reviewed).imported)
        assertEquals(RESTORED, cap())
        assertEquals(20, backupCap())
        release.countDown()
        assertTrue(vm.awaitNuzlockePersistence(10_000))
        assertEquals(RESTORED, cap())
        assertEquals(30, cap(romB))
        assertEquals(0, dir.list()!!.count { it.endsWith(".tmp") })
    }

    @Test fun retainedFailedRevisionIsNotResurrectedWhenTheGameIsReopened() {
        val vm = viewModel()
        vm.setRomIdentity(RomIdentity(romA, "A"))
        failMoves = true
        vm.setNuzlockeLevelCap(20)
        assertTrue(vm.awaitNuzlockePersistence(10_000))
        vm.setRomIdentity(RomIdentity(romB, "B"))
        failMoves = false
        val queue = NuzlockeWriteQueue.sharedFor(disk)
        assertEquals(20, queue.latestStateForRom(romA)?.levelCap)
        assertEquals(1, coordinator.replaceConflicts(reviewed()).imported)
        assertNull(queue.latestStateForRom(romA))
        assertNull(queue.lastErrorForRom(romA))
        assertEquals(20, backupCap())
        vm.setRomIdentity(RomIdentity(romA, "A"))
        assertEquals(RESTORED, vm.nuzlockeState.value?.levelCap)
        assertNull(vm.nuzlockePersistenceError.value)
        // Playing on writes normally again.
        vm.setNuzlockeLevelCap(60)
        assertTrue(vm.awaitNuzlockePersistence(10_000))
        assertEquals(60, cap())
    }

    @Test fun viewModelStillShowingTheReplacedRunReloadsInsteadOfWritingItBack() {
        val vm = viewModel()
        vm.setRomIdentity(RomIdentity(romA, "A"))
        assertEquals(10, vm.nuzlockeState.value?.levelCap)
        assertEquals(1, coordinator.replaceConflicts(reviewed()).imported)
        vm.setNuzlockeDupesClause(false)
        assertTrue(vm.awaitNuzlockePersistence(10_000))
        assertEquals(RESTORED, cap())
        assertTrue(disk.load(romA).dupesClause)
        assertEquals(RESTORED, vm.nuzlockeState.value?.levelCap)
    }

    @Test fun editDuringTheReplacementIsRefusedInsteadOfAcceptedAndDropped() {
        val queue = NuzlockeWriteQueue.sharedFor(disk)
        val reviewed = reviewed()
        val vm = viewModel()
        vm.setRomIdentity(RomIdentity(romA, "A"))
        var attempts = 0
        AtomicSaveFile.syncHook = {
            if (attempts++ == 0) {
                assertNull(queue.enqueueLatest(disk, romA, run(romA, 30)))
                assertFalse(queue.enqueue(disk, romA, 100, run(romA, 30)))
                vm.setNuzlockeLevelCap(31)
                assertEquals("a refused edit is not shown as saved", 10, vm.nuzlockeState.value?.levelCap)
                // Other games are not affected.
                assertEquals(1L, queue.enqueueLatest(disk, romB, run(romB, 40)))
            }
            it.fd.sync()
        }
        assertEquals(1, coordinator.replaceConflicts(reviewed).imported)
        AtomicSaveFile.syncHook = null
        assertTrue(attempts > 0)
        assertTrue(queue.awaitIdle(10_000))
        assertEquals(RESTORED, cap())
        assertEquals(10, backupCap())
        assertEquals(40, cap(romB))
        assertNull(queue.latestStateForRom(romA))
        // The restore is over: an edit of the restored run is accepted and lands.
        vm.setRomIdentity(RomIdentity(romA, "A"))
        vm.setNuzlockeLevelCap(60)
        assertTrue(vm.awaitNuzlockePersistence(10_000))
        assertEquals(60, cap())
    }

    @Test fun editsAreAcceptedAgainAfterAReplacementThatThrew() {
        val queue = NuzlockeWriteQueue.sharedFor(disk)
        assertTrue(runCatching { queue.replaceForRestore(romA) { throw IOException("disk full") } }.isFailure)
        assertEquals(0L, queue.snapshotForRom(romA).restoreEpoch)
        assertEquals(1L, queue.enqueueLatest(disk, romA, run(romA, 20)))
        assertTrue(queue.awaitIdle())
        assertEquals(20, cap())
    }

    @Test fun failedRestoreKeepsTheQueuedRevision() {
        val queue = NuzlockeWriteQueue.sharedFor(disk)
        failMoves = true
        queue.enqueueLatest(appStore, romA, run(romA, 20))
        assertTrue(queue.awaitIdle())
        assertFalse(queue.replaceForRestore(romA) { false })
        assertEquals(20, queue.latestStateForRom(romA)?.levelCap)
        assertEquals(0L, queue.snapshotForRom(romA).restoreEpoch)
    }

    private companion object {
        const val RESTORED = 55
    }
}
