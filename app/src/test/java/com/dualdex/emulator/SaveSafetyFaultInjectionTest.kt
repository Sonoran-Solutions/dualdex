package com.dualdex.emulator

import android.net.FakeUri
import com.dualdex.emulator.storage.AtomicSaveFile
import com.dualdex.emulator.storage.SaveBackupExporter
import com.dualdex.emulator.storage.SaveStateFiles
import com.dualdex.emulator.storage.SaveWriteResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

/**
 * Pure-JVM fault injection for the save-safety contracts: atomic `.sav` commits, `.sav.bak`
 * recovery, fail-closed battery imports, ROM-switch isolation, RetroAchievements Hardcore gates,
 * and the Android backup refusal semantics analysed for issue #194
 * (`docs/BACKUP_REFUSAL_ISSUE_194_ANALYSIS.md`).
 *
 * The synthetic core below mirrors two properties of the native host that matter here:
 * `libretro_host_load_save_ram` rejects any file whose size differs from the core's SRAM size, and
 * a freshly loaded ROM starts with its own SRAM rather than the previous ROM's. Every SRAM and
 * state image carries the owning ROM's SHA-256 in its first bytes, so a cross-ROM write is
 * detectable from file contents alone.
 *
 * Scope note: a same-size but internally corrupt `battery.sav` is indistinguishable from a valid
 * one (the store has no content checksum), so the canonical file stays authoritative in that case
 * and that behaviour is not asserted here.
 */
class SaveSafetyFaultInjectionTest {

    @get:Rule val tmp = TemporaryFolder()

    private lateinit var baseDir: File
    private lateinit var bridge: FaultCoreBridge
    private lateinit var ssm: SaveStateManager

    private val identity = RomIdentity.create("ab".repeat(32), "Fault Injection ROM")
    private val gen1 = filled(0x11)
    private val gen2 = filled(0x22)
    private val gen3 = filled(0x33)

    @Before
    fun setUp() {
        baseDir = tmp.newFolder("app_files")
        bridge = FaultCoreBridge()
        ssm = SaveStateManager(customBaseDir = baseDir, coreBridge = bridge)
    }

    @After
    fun tearDown() {
        AtomicSaveFile.syncHook = null
        AtomicSaveFile.backupHook = null
        AtomicSaveFile.preserveTimestampHook = null
        AtomicSaveFile.beforeRestoreCopyHook = null
        runCatching { ssm.coreCoordinator.cleanup() }
    }

    // ------------------------------------------------------------------------------------
    // Synthetic collaborators
    // ------------------------------------------------------------------------------------

    private class FaultCoreBridge : LibretroCoreBridge {
        @Volatile var ramSize: Long = SRAM_SIZE.toLong()
        @Volatile var stateSize: Long = STATE_SIZE.toLong()
        @Volatile var loadedRomTag: String? = null
        @Volatile var sram: ByteArray = ByteArray(SRAM_SIZE) { 0x55 }
        @Volatile var failFlush = false
        @Volatile var shortFlushBytes: Int? = null
        @Volatile var rejectImportCandidate = false
        @Volatile var rejectImportRollback = false
        val refuseRomTags: MutableSet<String> = Collections.synchronizedSet(mutableSetOf<String>())
        val events: MutableList<String> = Collections.synchronizedList(mutableListOf<String>())
        val violations: MutableList<String> = Collections.synchronizedList(mutableListOf<String>())
        val cheatSets = AtomicInteger(0)
        private val frames = AtomicInteger(0)

        override fun loadRom(romPath: String): Boolean {
            val tag = File(romPath).nameWithoutExtension
            events += "loadRom:$tag"
            if (tag in refuseRomTags) return false
            loadedRomTag = tag
            sram = sramOf(tag, 0) // a newly inserted cartridge never inherits the previous ROM's SRAM
            return true
        }

        override fun unloadRom(): Boolean {
            events += "unloadRom"
            loadedRomTag = null
            return true
        }

        override fun getSaveRamSize(): Long = ramSize
        override fun getSaveStateSize(): Long = stateSize

        override fun saveState(statePath: String): Boolean {
            events += "saveState"
            File(statePath).writeBytes(stateOf(loadedRomTag.orEmpty()))
            return true
        }

        override fun loadState(statePath: String): Boolean {
            events += "loadState"
            val file = File(statePath)
            if (!file.isFile || file.length() != stateSize) return false
            val expectedOwner = loadedRomTag
            if (expectedOwner != null && !hasOwner(file.readBytes(), expectedOwner)) {
                violations += "loadState delivered another ROM's state to $expectedOwner"
                return false
            }
            return true
        }

        override fun serializeStateBytes(): ByteArray {
            val frame = frames.get()
            return ByteArray(256) { ((it + frame) and 0xFF).toByte() }
        }

        override fun unserializeStateBytes(data: ByteArray): Boolean {
            events += "unserialize"
            return true
        }

        override fun loadSaveRam(savePath: String): Boolean {
            val file = File(savePath)
            events += "loadSaveRam:${file.name}"
            // Mirrors libretro_host_load_save_ram: a size mismatch is refused, never partially loaded.
            if (!file.isFile || file.length() != ramSize) return false
            if (rejectImportCandidate && savePath.contains("__import_candidate")) return false
            if (rejectImportRollback && savePath.contains("__import_rollback")) return false
            val bytes = file.readBytes()
            val expectedOwner = loadedRomTag
            if (expectedOwner != null && !hasOwner(bytes, expectedOwner)) {
                violations += "loadSaveRam delivered another ROM's SRAM to $expectedOwner"
            }
            sram = bytes
            return true
        }

        override fun flushSaveRam(savePath: String): Boolean {
            val file = File(savePath)
            events += "flushSaveRam:${file.name}"
            if (failFlush) return false
            val shortBytes = shortFlushBytes
            if (shortBytes != null) {
                // Mirrors libretro_host_flush_save_ram: a short write leaves a torn file and reports failure.
                file.writeBytes(sram.copyOf(shortBytes))
                return false
            }
            file.writeBytes(sram)
            return true
        }

        override fun resetCore() {
            events += "resetCore"
        }

        override fun stepFrame(): Boolean {
            frames.incrementAndGet()
            return true
        }

        override fun cheatSet(index: Int, enabled: Boolean, code: String) {
            cheatSets.incrementAndGet()
        }
    }

    /** Serves [goodBytes] bytes, then fails every further read. */
    private class FailingInputStream(private val goodBytes: Int) : InputStream() {
        private var served = 0
        @Volatile var closed = false

        override fun read(): Int {
            if (served < goodBytes) {
                served++
                return 0x42
            }
            throw IOException("injected read failure")
        }

        override fun close() {
            closed = true
        }
    }

    private class FailingOutputStream(private val failAfterBytes: Int) : OutputStream() {
        private var written = 0

        override fun write(b: Int) {
            if (written >= failAfterBytes) throw IOException("injected write failure")
            written++
        }
    }

    // ------------------------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------------------------

    private fun flushOk(id: RomIdentity): Boolean = ssm.flushBatterySave(id) is SaveWriteResult.Success

    /** Commits [older] then [newer] so `battery.sav` holds [newer] and `battery.sav.bak` holds [older]. */
    private fun seedTwoGenerations(older: ByteArray = gen1, newer: ByteArray = gen2): File {
        ssm.setActiveGame(identity)
        bridge.sram = older
        assertTrue(flushOk(identity))
        bridge.sram = newer
        assertTrue(flushOk(identity))
        val dir = ssm.getCanonicalRomDir(identity)
        assertArrayEquals(newer, File(dir, BATTERY).readBytes())
        assertArrayEquals(older, File(dir, BATTERY_BAK).readBytes())
        return dir
    }

    private fun eventsSince(mark: Int): List<String> = bridge.events.toList().drop(mark)

    private fun newSession(streamOpener: ((android.net.Uri) -> InputStream?)? = null): RomSessionManager =
        RomSessionManager(
            saveStateManager = ssm,
            customRomCacheDir = File(baseDir, "rom_cache").apply { mkdirs() },
            coreBridge = bridge,
            customStreamOpener = streamOpener
        )

    private fun romFile(name: String, fill: Int): File =
        File(tmp.root, name).apply { writeBytes(ByteArray(1024) { fill.toByte() }) }

    private fun assertOwnedSaveTree(savesRoot: File) {
        val owned = savesRoot.walkTopDown().filter { file ->
            file.isFile && (
                file.name == BATTERY || file.name == BATTERY_BAK ||
                    SaveStateManager.isPreImportBatteryBackupName(file.name) ||
                    file.name.endsWith(".state") || file.name.endsWith(".state.bak")
                )
        }.toList()
        assertTrue("expected save files to inspect", owned.isNotEmpty())
        for (file in owned) {
            val owner = requireNotNull(file.parentFile).name
            assertTrue(
                "${file.name} in slot $owner must only ever hold that ROM's data",
                hasOwner(file.readBytes(), owner)
            )
        }
    }

    // ------------------------------------------------------------------------------------
    // 1. Atomic `.sav` temp-write crash mid-flush
    // ------------------------------------------------------------------------------------

    @Test
    fun atomicWrite_tornTempWrite_keepsCommittedSavAndBakAndNextWriteRecovers() {
        val dir = tmp.newFolder("atomic_torn")
        val target = File(dir, "game.sav")
        val staging = File(dir, "incoming.staging").apply { writeBytes(gen3) }
        assertTrue(AtomicSaveFile.writeBytes(target, gen1))
        assertTrue(AtomicSaveFile.writeBytes(target, gen2))

        // The device runs out of space after 100 bytes reached the temp file.
        AtomicSaveFile.syncHook = { stream ->
            stream.channel.truncate(100L)
            throw IOException("injected ENOSPC during fsync")
        }
        assertFalse(AtomicSaveFile.writeBytes(target, gen3))
        assertFalse(AtomicSaveFile.copyFromStaging(staging, target))
        assertArrayEquals("committed save must survive a torn temp write", gen2, target.readBytes())
        assertArrayEquals("previous-good backup must survive a torn temp write", gen1, File(dir, "game.sav.bak").readBytes())
        assertEquals(emptyList<String>(), strayTempFiles(dir))

        AtomicSaveFile.syncHook = null
        assertTrue(AtomicSaveFile.writeBytes(target, gen3))
        assertArrayEquals(gen3, target.readBytes())
        assertArrayEquals(gen2, File(dir, "game.sav.bak").readBytes())
        assertEquals(emptyList<String>(), strayTempFiles(dir))
    }

    @Test
    fun atomicWrite_processKilledBeforeRename_neverPromotesLeftoverTemp() {
        val dir = tmp.newFolder("atomic_killed")
        val target = File(dir, "game.sav")
        val leftover = File(dir, "game.sav.tmp")
        assertTrue(AtomicSaveFile.writeBytes(target, gen1))
        assertTrue(AtomicSaveFile.writeBytes(target, gen2))

        // A complete but never-renamed temp file is still uncommitted data.
        leftover.writeBytes(gen3)
        assertTrue(AtomicSaveFile.recoverInterrupted(target, SRAM_SIZE.toLong()))
        assertArrayEquals(gen2, target.readBytes())
        assertArrayEquals(gen1, File(dir, "game.sav.bak").readBytes())
        assertFalse("uncommitted temp must be discarded, not promoted", leftover.exists())

        // A torn leftover that is never recovered is simply overwritten by the next commit.
        leftover.writeBytes(ByteArray(37) { 0x7F })
        assertTrue(AtomicSaveFile.writeBytes(target, gen3))
        assertArrayEquals(gen3, target.readBytes())
        assertArrayEquals(gen2, File(dir, "game.sav.bak").readBytes())
        assertEquals(emptyList<String>(), strayTempFiles(dir))
    }

    @Test
    fun atomicWrite_failureAfterBackupRotation_leavesCommittedSavAndAValidBak() {
        val dir = tmp.newFolder("atomic_rotation")
        val target = File(dir, "game.sav")
        val bak = File(dir, "game.sav.bak")
        assertTrue(AtomicSaveFile.writeBytes(target, gen1))
        assertTrue(AtomicSaveFile.writeBytes(target, gen2))

        AtomicSaveFile.backupHook = { source, destination ->
            source.copyTo(destination, overwrite = true)
            throw IOException("injected failure between rotation and rename")
        }
        assertFalse(AtomicSaveFile.writeBytes(target, gen3))
        assertArrayEquals("the rename never happened, so the committed save stands", gen2, target.readBytes())
        assertArrayEquals("the rotated backup must be a whole committed generation", gen2, bak.readBytes())
        assertEquals(emptyList<String>(), strayTempFiles(dir))

        AtomicSaveFile.backupHook = null
        assertTrue(AtomicSaveFile.writeBytes(target, gen3))
        assertArrayEquals(gen3, target.readBytes())
        assertArrayEquals(gen2, bak.readBytes())
    }

    @Test
    fun flush_nativeShortWrite_failsClosedAndLaterFlushCommitsCleanly() {
        ssm.setActiveGame(identity)
        bridge.sram = gen1
        assertTrue(flushOk(identity))
        val dir = ssm.getCanonicalRomDir(identity)
        val canonical = File(dir, BATTERY)

        bridge.sram = gen2
        bridge.shortFlushBytes = 4096
        val failed = ssm.flushBatterySave(identity)
        assertTrue("a torn native flush must be reported as a failure", failed is SaveWriteResult.Failure)
        assertArrayEquals("a torn staging file must never reach battery.sav", gen1, canonical.readBytes())
        assertFalse("no backup rotation may happen for a refused flush", File(dir, BATTERY_BAK).exists())
        assertEquals(emptyList<String>(), strayTempFiles(dir))

        bridge.shortFlushBytes = null
        assertTrue(flushOk(identity))
        assertArrayEquals(gen2, canonical.readBytes())
        assertArrayEquals(gen1, File(dir, BATTERY_BAK).readBytes())
    }

    @Test
    fun flush_fsyncFailureDuringCanonicalCommit_keepsPriorSavAndBakThenRecovers() {
        val dir = seedTwoGenerations()
        val canonical = File(dir, BATTERY)

        bridge.sram = gen3
        AtomicSaveFile.syncHook = { throw IOException("injected fsync failure") }
        assertTrue(ssm.flushBatterySave(identity) is SaveWriteResult.Failure)
        assertArrayEquals(gen2, canonical.readBytes())
        assertArrayEquals(gen1, File(dir, BATTERY_BAK).readBytes())
        assertEquals(emptyList<String>(), strayTempFiles(dir))

        AtomicSaveFile.syncHook = null
        assertTrue(flushOk(identity))
        assertArrayEquals(gen3, canonical.readBytes())
        assertArrayEquals(gen2, File(dir, BATTERY_BAK).readBytes())
        // A fresh load of the recovered file round-trips into the core.
        assertTrue(ssm.loadBatterySave(identity))
        assertArrayEquals(gen3, bridge.sram)
    }

    // ------------------------------------------------------------------------------------
    // 2. `.sav.bak` automatic recovery
    // ------------------------------------------------------------------------------------

    @Test
    fun bakRecovery_missingPrimary_restoresFromBakWithoutConsumingIt() {
        val dir = seedTwoGenerations()
        val canonical = File(dir, BATTERY)
        assertTrue(canonical.delete())

        assertTrue(ssm.loadBatterySave(identity))
        assertArrayEquals(gen1, bridge.sram)
        assertArrayEquals(gen1, canonical.readBytes())
        assertArrayEquals("recovery copies the backup; it must not move or delete it", gen1, File(dir, BATTERY_BAK).readBytes())
        assertEquals(emptyList<String>(), strayTempFiles(dir))
    }

    @Test
    fun bakRecovery_zeroBytePrimary_restoresFromBak() {
        val dir = seedTwoGenerations()
        val canonical = File(dir, BATTERY)
        canonical.writeBytes(ByteArray(0))

        assertTrue(ssm.loadBatterySave(identity))
        assertArrayEquals(gen1, bridge.sram)
        assertArrayEquals(gen1, canonical.readBytes())
        assertArrayEquals(gen1, File(dir, BATTERY_BAK).readBytes())
    }

    @Test
    fun bakRecovery_truncatedPrimary_restoresFromBakAndNextFlushKeepsHistory() {
        val dir = seedTwoGenerations()
        val canonical = File(dir, BATTERY)
        canonical.writeBytes(gen2.copyOf(1000))

        assertTrue(ssm.loadBatterySave(identity))
        assertArrayEquals(gen1, bridge.sram)
        assertArrayEquals(gen1, canonical.readBytes())

        bridge.sram = gen3
        assertTrue(flushOk(identity))
        assertArrayEquals(gen3, canonical.readBytes())
        assertArrayEquals("the recovered generation stays available as the backup", gen1, File(dir, BATTERY_BAK).readBytes())
    }

    @Test
    fun bakRecovery_corruptPrimaryFlushedBeforeRecovery_neverRotatesCorruptBytesOverValidBak() {
        val dir = seedTwoGenerations()
        val canonical = File(dir, BATTERY)

        // Truncated primary, then a flush arrives before any load ran recovery.
        canonical.writeBytes(gen2.copyOf(1000))
        bridge.sram = gen3
        assertTrue(flushOk(identity))
        assertArrayEquals(gen3, canonical.readBytes())
        assertArrayEquals("truncated bytes must not replace the valid backup", gen1, File(dir, BATTERY_BAK).readBytes())

        // Same for a zero-byte primary.
        canonical.writeBytes(ByteArray(0))
        bridge.sram = filled(0x44)
        assertTrue(flushOk(identity))
        assertArrayEquals(filled(0x44), canonical.readBytes())
        assertArrayEquals("an empty primary must not replace the valid backup", gen1, File(dir, BATTERY_BAK).readBytes())
    }

    @Test
    fun bakRecovery_markerWriteFailure_failsClosedThenRecoversOnRetry() {
        val dir = seedTwoGenerations()
        val canonical = File(dir, BATTERY)
        assertTrue(canonical.delete())
        val mark = bridge.events.size

        // The durable recovery marker cannot be written, so no backup bytes may be copied yet.
        AtomicSaveFile.syncHook = { throw IOException("injected marker write failure") }
        assertFalse(ssm.loadBatterySave(identity))
        assertFalse("a failed recovery must not leave a partial primary", canonical.exists())
        assertArrayEquals(gen1, File(dir, BATTERY_BAK).readBytes())
        assertEquals(emptyList<String>(), strayTempFiles(dir))
        assertEquals("nothing may reach the core from a failed recovery", emptyList<String>(), eventsSince(mark))

        AtomicSaveFile.syncHook = null
        assertTrue(ssm.loadBatterySave(identity))
        assertArrayEquals(gen1, bridge.sram)
        assertArrayEquals(gen1, canonical.readBytes())
        assertArrayEquals(gen1, File(dir, BATTERY_BAK).readBytes())
    }

    @Test
    fun bakRecovery_truncatedBak_isNeverRestoredOverMissingPrimary() {
        val dir = seedTwoGenerations()
        val canonical = File(dir, BATTERY)
        val bak = File(dir, BATTERY_BAK)
        assertTrue(canonical.delete())
        val tornBak = gen1.copyOf(500)
        bak.writeBytes(tornBak)
        val liveBefore = bridge.sram

        assertFalse(ssm.loadBatterySave(identity))
        assertFalse("a torn backup must not be promoted to battery.sav", canonical.exists())
        assertArrayEquals("load must not delete or rewrite the backup", tornBak, bak.readBytes())
        assertArrayEquals(liveBefore, bridge.sram)
    }

    @Test
    fun bakRecovery_wrongSizePrimaryWithoutBak_isRefusedByCoreButNeverDeletedByLoad() {
        ssm.setActiveGame(identity)
        val canonical = ssm.getCanonicalFile(identity, BATTERY)
        val oddSized = ByteArray(1000) { 0x31 }
        canonical.writeBytes(oddSized)
        val liveBefore = bridge.sram

        assertFalse(ssm.loadBatterySave(identity))
        assertArrayEquals("an unusable save is left for manual recovery, not deleted", oddSized, canonical.readBytes())
        assertFalse(File(requireNotNull(canonical.parentFile), BATTERY_BAK).exists())
        assertArrayEquals("a refused file must not partially overwrite live SRAM", liveBefore, bridge.sram)
    }

    // ------------------------------------------------------------------------------------
    // 3. Corrupt / truncated / oversized `.sav` import refusal
    // ------------------------------------------------------------------------------------

    @Test
    fun import_invalidSizedPayloads_areRefusedBeforeAnyMutation() {
        val dir = seedTwoGenerations()
        val before = snapshotTree(baseDir)
        val mark = bridge.events.size
        val payloads = listOf(
            "empty (0 B)" to ByteArray(0),
            "single byte" to ByteArray(1) { 0x01 },
            "truncated 32 KiB" to ByteArray(32 * 1024) { 0x66 },
            "one byte short" to ByteArray(SRAM_SIZE - 1) { 0x66 },
            "one byte long" to ByteArray(SRAM_SIZE + 1) { 0x66 },
            "15-byte footer (not the mGBA RTC footer)" to ByteArray(SRAM_SIZE + 15) { 0x66 },
            "17-byte footer (not the mGBA RTC footer)" to ByteArray(SRAM_SIZE + 17) { 0x66 },
            "largest tolerated read, still wrong size" to ByteArray(SRAM_SIZE + 48) { 0x66 },
            "just over the read bound" to ByteArray(SRAM_SIZE + 49) { 0x66 },
            "double size" to ByteArray(SRAM_SIZE * 2) { 0x66 },
            "oversized 1 MiB" to ByteArray(1024 * 1024) { 0x66 }
        )

        for ((label, payload) in payloads) {
            val outcome = ssm.importBatterySaveDetailed(identity, ByteArrayInputStream(payload))
            assertFalse("$label must be refused", outcome.success)
            assertEquals("$label must not touch any save, backup, sidecar or staging file", before, snapshotTree(baseDir))
            assertEquals("$label must not reach the core", emptyList<String>(), eventsSince(mark))
            assertArrayEquals("$label must not change live SRAM", gen2, bridge.sram)
        }
        assertArrayEquals(gen2, File(dir, BATTERY).readBytes())
        assertArrayEquals(gen1, File(dir, BATTERY_BAK).readBytes())
    }

    @Test
    fun import_sourceStreamFailsMidRead_isRefusedBeforeAnyMutation() {
        seedTwoGenerations()
        val before = snapshotTree(baseDir)
        val mark = bridge.events.size
        val source = FailingInputStream(goodBytes = 4096)

        val outcome = ssm.importBatterySaveDetailed(identity, source)

        assertFalse(outcome.success)
        assertTrue("the source must be closed even when it fails", source.closed)
        assertEquals(before, snapshotTree(baseDir))
        assertEquals(emptyList<String>(), eventsSince(mark))
        assertArrayEquals(gen2, bridge.sram)
    }

    @Test
    fun import_sameSizePayloadRejectedByCore_rollsBackLiveSramAndTouchesNothingOnDisk() {
        val dir = seedTwoGenerations()
        val before = snapshotTree(ssm.canonicalBaseDirPath())
        val mark = bridge.events.size
        bridge.rejectImportCandidate = true

        val outcome = ssm.importBatterySaveDetailed(identity, ByteArrayInputStream(filled(0x00)))

        assertFalse(outcome.success)
        assertEquals("no save, backup or pre-import copy may change", before, snapshotTree(ssm.canonicalBaseDirPath()))
        assertArrayEquals("live SRAM must be rolled back to what the game had", gen2, bridge.sram)
        assertFalse("a refused import must not reset the running game", eventsSince(mark).contains("resetCore"))
        assertEquals(emptyList<String>(), strayTempFiles(baseDir))
        assertEquals(
            "import scratch files must be removed",
            emptyList<String>(),
            File(baseDir, "save_staging").listFiles().orEmpty().map { it.name }.filter { it.contains("__import_") }
        )
        assertArrayEquals(gen2, File(dir, BATTERY).readBytes())
    }

    @Test
    fun import_canonicalCommitFails_rollsBackLiveSramAndKeepsSavAndBak() {
        val dir = seedTwoGenerations()
        val mark = bridge.events.size
        // Rotation of the existing battery.sav into .bak fails, so the commit must abort.
        AtomicSaveFile.backupHook = { _, _ -> false }

        val outcome = ssm.importBatterySaveDetailed(identity, ByteArrayInputStream(gen3))

        assertFalse(outcome.success)
        assertArrayEquals(gen2, File(dir, BATTERY).readBytes())
        assertArrayEquals(gen1, File(dir, BATTERY_BAK).readBytes())
        assertArrayEquals("live SRAM must be rolled back after a failed commit", gen2, bridge.sram)
        assertFalse(eventsSince(mark).contains("resetCore"))
        assertEquals(emptyList<String>(), strayTempFiles(dir))
    }

    private fun rollbackSnapshots(): List<File> =
        File(baseDir, "save_staging").listFiles().orEmpty().filter { "__import_rollback" in it.name }

    /** Stores [stored], plays on to [live], then imports [imported]: the core takes it, the disk and the rollback fail. */
    private fun importWithRefusedRollback(
        id: RomIdentity, stored: ByteArray, live: ByteArray, imported: ByteArray
    ): SaveOpOutcome {
        bridge.sram = stored
        assertTrue(flushOk(id))
        bridge.sram = live
        // Only the commit of battery.sav itself rotates a backup here.
        AtomicSaveFile.backupHook = { _, _ -> false }
        bridge.rejectImportRollback = true
        val outcome = ssm.importBatterySaveDetailed(id, ByteArrayInputStream(imported))
        AtomicSaveFile.backupHook = null
        bridge.rejectImportRollback = false
        assertArrayEquals("the core is left running the unconfirmed import", imported, bridge.sram)
        return outcome
    }

    @Test
    fun import_rollbackRefusedByCore_keepsSnapshotAndNeverPersistsUnconfirmedSram() {
        ssm.setActiveGame(identity)
        val outcome = importWithRefusedRollback(identity, stored = gen1, live = gen2, imported = gen3)
        assertFalse(outcome.success)
        assertEquals(SaveStateManager.LIVE_BATTERY_BLOCKED_MESSAGE, outcome.userMessage)
        assertArrayEquals("the pre-import game must stay recoverable", gen2, rollbackSnapshots().single().readBytes())

        val canonical = ssm.getCanonicalFile(identity, BATTERY)
        val saves = snapshotTree(ssm.canonicalBaseDirPath())
        assertFalse(flushOk(identity))
        assertFalse(ssm.exportBatterySave(identity, ByteArrayOutputStream()))
        // Boot resume would load any of these states, and with them the unconfirmed SRAM.
        assertFalse(ssm.saveAutoResume(identity))
        assertFalse(ssm.saveSlot(identity, 1))
        assertFalse(ssm.quickSave(identity))
        assertFalse(ssm.restartGame(identity))
        assertArrayEquals("the stored save must survive", gen1, canonical.readBytes())
        assertEquals("nothing may be written while blocked", saves, snapshotTree(ssm.canonicalBaseDirPath()))

        // A refused import changes nothing; it must not lift the block either.
        bridge.rejectImportCandidate = true
        assertFalse(ssm.importBatterySaveDetailed(identity, ByteArrayInputStream(gen1)).success)
        bridge.rejectImportCandidate = false
        assertFalse(flushOk(identity))

        // Closing is the way out: it unloads without writing, and a reload saves normally again.
        assertTrue(ssm.closeGame(identity))
        assertEquals(saves, snapshotTree(ssm.canonicalBaseDirPath()))
        ssm.setActiveGame(identity)
        assertTrue(ssm.loadBatterySave(identity))
        assertArrayEquals(gen1, bridge.sram)
        bridge.sram = gen2
        assertTrue(flushOk(identity))
        assertArrayEquals(gen2, canonical.readBytes())
        assertEquals("the snapshot is still there", 1, rollbackSnapshots().size)
    }

    @Test
    fun import_afterRefusedRollback_reloadingTheSaveOrACompleteImportLiftsTheBlock() {
        ssm.setActiveGame(identity)
        importWithRefusedRollback(identity, stored = gen1, live = gen2, imported = gen3)
        assertTrue(ssm.loadBatterySave(identity))
        assertArrayEquals(gen1, bridge.sram)
        assertTrue(flushOk(identity))

        importWithRefusedRollback(identity, stored = gen1, live = gen2, imported = gen3)
        assertFalse(flushOk(identity))
        assertTrue(ssm.importBatterySaveDetailed(identity, ByteArrayInputStream(gen2)).success)
        assertTrue(flushOk(identity))
        assertArrayEquals(gen2, ssm.getCanonicalFile(identity, BATTERY).readBytes())
    }

    @Test
    fun import_afterRefusedRollback_switchingRomsIsAllowedAndDiscardsTheUnconfirmedSram() = runBlocking<Unit> {
        val session = newSession()
        val romA = romFile("blocked_a.gba", 0x0A)
        val romB = romFile("blocked_b.gba", 0x0B)
        suspend fun switch(rom: File) = session.switchRomFile(rom, emptyList(), rom.nameWithoutExtension)
        assertTrue(switch(romA) is SwitchResult.Success)
        val idA = requireNotNull(ssm.activeIdentity)
        val stored = sramOf(idA.sha256, 1)
        importWithRefusedRollback(idA, stored, live = sramOf(idA.sha256, 2), imported = sramOf(idA.sha256, 3))
        val savesOfA = snapshotTree(ssm.canonicalRomDirPath(idA))

        assertTrue("a blocked save must not trap the player in this ROM", switch(romB) is SwitchResult.Success)
        assertEquals(savesOfA, snapshotTree(ssm.canonicalRomDirPath(idA)))
        assertTrue(switch(romA) is SwitchResult.Success)
        assertArrayEquals(stored, bridge.sram)
        assertTrue(flushOk(idA))
        assertEquals(emptyList<String>(), bridge.violations.toList())
    }

    @Test
    fun import_validPayload_keepsThePreviousSaveRecoverableTwice() {
        val dir = seedTwoGenerations()

        val outcome = ssm.importBatterySaveDetailed(identity, ByteArrayInputStream(gen3))

        assertTrue("control: a valid payload is accepted, so the refusals above are meaningful", outcome.success)
        assertArrayEquals(gen3, File(dir, BATTERY).readBytes())
        assertArrayEquals(gen2, File(dir, BATTERY_BAK).readBytes())
        val preImport = dir.listFiles { file -> SaveStateManager.isPreImportBatteryBackupName(file.name) }.orEmpty()
        assertEquals(1, preImport.size)
        assertArrayEquals(gen2, preImport[0].readBytes())
        assertArrayEquals(gen3, bridge.sram)
    }

    // ------------------------------------------------------------------------------------
    // 4. Rapid ROM-switch races
    // ------------------------------------------------------------------------------------

    @Test
    fun romSwitch_rapidSequentialSwitches_neverCrossWriteSramBetweenSlots() {
        val session = newSession()
        val files = listOf(romFile("a.gba", 0x11), romFile("b.gba", 0x22))
        val ids = files.mapIndexed { index, file -> RomIdentity.fromFile(file, "ROM $index") }
        val lastPlayed = mutableMapOf<String, ByteArray>()

        runBlocking {
            for (round in 0 until 8) {
                val which = round % 2
                val result = session.switchRomFile(files[which], emptyList(), "ROM $which")
                assertTrue("switch $round must succeed", result is SwitchResult.Success)
                val tag = ids[which].sha256
                val resumed = lastPlayed[tag]
                if (resumed != null) {
                    assertArrayEquals("returning to a ROM must restore that ROM's own SRAM", resumed, bridge.sram)
                }
                // The game writes a new in-game save; only the next switch flushes it.
                val played = sramOf(tag, round + 1)
                bridge.sram = played
                lastPlayed[tag] = played
            }
        }
        assertTrue(flushOk(ids[1]))

        for (id in ids) {
            val expected = requireNotNull(lastPlayed[id.sha256])
            assertArrayEquals(expected, ssm.getCanonicalFile(id, BATTERY).readBytes())
        }
        assertOwnedSaveTree(ssm.canonicalBaseDirPath())
        assertEquals(emptyList<String>(), bridge.violations.toList())
        assertEquals(emptyList<String>(), strayTempFiles(baseDir))
    }

    @Test
    fun romSwitch_concurrentSwitchesAndStaleCallbacks_keepEverySlotOwnedByItsRom() {
        val session = newSession()
        val fileA = romFile("a.gba", 0x11)
        val fileB = romFile("b.gba", 0x22)
        val idA = RomIdentity.fromFile(fileA, "ROM A")
        val idB = RomIdentity.fromFile(fileB, "ROM B")

        val results = runBlocking {
            val switches = (0 until 10).map { round ->
                async(Dispatchers.Default) {
                    if (round % 2 == 0) {
                        session.switchRomFile(fileA, emptyList(), "ROM A")
                    } else {
                        session.switchRomFile(fileB, emptyList(), "ROM B")
                    }
                }
            }
            // Lifecycle callbacks and shortcuts that captured an identity before a switch landed.
            val staleCallbacks = listOf(
                // Bounded so the fsync-heavy commits keep this test to a few seconds on slow disks.
                async(Dispatchers.Default) {
                    repeat(30) {
                        ssm.flushBatterySave(idA)
                        ssm.flushBatterySave(idB)
                        ssm.quickSave(idA)
                        ssm.saveAutoResume(idB)
                    }
                },
                async(Dispatchers.Default) {
                    repeat(10) { round ->
                        ssm.importBatterySave(idB, ByteArrayInputStream(sramOf(idB.sha256, 100 + round)))
                        ssm.loadBatterySave(idA)
                    }
                }
            )
            staleCallbacks.awaitAll()
            switches.awaitAll()
        }

        assertTrue("every serialized switch must complete", results.all { it is SwitchResult.Success })
        assertOwnedSaveTree(ssm.canonicalBaseDirPath())
        assertEquals(emptyList<String>(), bridge.violations.toList())
        assertEquals(emptyList<String>(), strayTempFiles(baseDir))
    }

    @Test
    fun romSwitch_staleCallbacksAfterSwitch_cannotFlushImportLoadOrCloseAcrossSlots() {
        val session = newSession()
        val fileA = romFile("a.gba", 0x11)
        val fileB = romFile("b.gba", 0x22)
        val idA = RomIdentity.fromFile(fileA, "ROM A")
        val idB = RomIdentity.fromFile(fileB, "ROM B")
        runBlocking {
            assertTrue(session.switchRomFile(fileA, emptyList(), "ROM A") is SwitchResult.Success)
            bridge.sram = sramOf(idA.sha256, 1)
            assertTrue(session.switchRomFile(fileB, emptyList(), "ROM B") is SwitchResult.Success)
        }
        val liveB = sramOf(idB.sha256, 1)
        bridge.sram = liveB
        val before = snapshotTree(ssm.canonicalBaseDirPath())
        val mark = bridge.events.size
        val loopCalls = mutableListOf<String>()

        // Every call below carries ROM A's identity while the core holds ROM B.
        assertTrue(ssm.flushBatterySave(idA) is SaveWriteResult.Failure)
        assertFalse(ssm.importBatterySaveDetailed(idA, ByteArrayInputStream(sramOf(idA.sha256, 9))).success)
        assertFalse(ssm.loadBatterySave(idA))
        val exported = ByteArrayOutputStream()
        assertFalse(ssm.exportBatterySave(idA, exported))
        assertEquals(0, exported.size())
        assertFalse(ssm.saveAutoResume(idA))
        assertFalse(ssm.restartGame(idA))
        assertFalse(ssm.closeGame(idA, { loopCalls += "pause" }, { loopCalls += "resume" }))

        assertEquals("a stale Close Game must leave ROM B's loop alone", emptyList<String>(), loopCalls)
        assertEquals("stale callbacks must not touch either ROM's files", before, snapshotTree(ssm.canonicalBaseDirPath()))
        assertEquals("stale callbacks must not reach the core", emptyList<String>(), eventsSince(mark))
        assertArrayEquals(liveB, bridge.sram)
        val active = requireNotNull(ssm.activeIdentity)
        assertEquals(idB.sha256, active.sha256)
        assertArrayEquals(sramOf(idA.sha256, 1), ssm.getCanonicalFile(idA, BATTERY).readBytes())
    }

    @Test
    fun romSwitch_flushBeforeSwitchFails_abortsAndLeavesOldRomRunningWithBothSlotsIntact() {
        val session = newSession()
        val fileA = romFile("a.gba", 0x11)
        val fileB = romFile("b.gba", 0x22)
        val idA = RomIdentity.fromFile(fileA, "ROM A")
        val idB = RomIdentity.fromFile(fileB, "ROM B")
        runBlocking { assertTrue(session.switchRomFile(fileA, emptyList(), "ROM A") is SwitchResult.Success) }
        val savedA = sramOf(idA.sha256, 1)
        bridge.sram = savedA
        assertTrue(flushOk(idA))
        val unsavedA = sramOf(idA.sha256, 2)
        bridge.sram = unsavedA
        val mark = bridge.events.size

        bridge.failFlush = true
        val refused = runBlocking { session.switchRomFile(fileB, emptyList(), "ROM B") }

        assertTrue(refused is SwitchResult.Failure)
        val stillActive = requireNotNull(ssm.activeIdentity)
        assertEquals("the old ROM must stay active when its SRAM could not be flushed", idA.sha256, stillActive.sha256)
        assertEquals(idA.sha256, bridge.loadedRomTag)
        assertArrayEquals("unsaved progress must still be live in the core", unsavedA, bridge.sram)
        assertFalse("the old ROM must not be unloaded", eventsSince(mark).contains("unloadRom"))
        assertFalse("the new ROM must not be loaded", eventsSince(mark).any { it.startsWith("loadRom") })
        assertArrayEquals(savedA, ssm.getCanonicalFile(idA, BATTERY).readBytes())
        assertFalse(ssm.canonicalFilePath(idB, BATTERY).exists())
        assertEquals(emptyList<String>(), strayTempFiles(baseDir))

        bridge.failFlush = false
        runBlocking { assertTrue(session.switchRomFile(fileB, emptyList(), "ROM B") is SwitchResult.Success) }
        assertArrayEquals(unsavedA, ssm.getCanonicalFile(idA, BATTERY).readBytes())
        assertArrayEquals(savedA, File(ssm.getCanonicalRomDir(idA), BATTERY_BAK).readBytes())
        assertOwnedSaveTree(ssm.canonicalBaseDirPath())
    }

    @Test
    fun romSwitch_newRomRejectedByCore_failsClosedWithoutWritingOldSramIntoNewSlot() {
        val session = newSession()
        val fileA = romFile("a.gba", 0x11)
        val fileB = romFile("b.gba", 0x22)
        val idA = RomIdentity.fromFile(fileA, "ROM A")
        val idB = RomIdentity.fromFile(fileB, "ROM B")
        runBlocking { assertTrue(session.switchRomFile(fileA, emptyList(), "ROM A") is SwitchResult.Success) }
        val playedA = sramOf(idA.sha256, 1)
        bridge.sram = playedA

        bridge.refuseRomTags += idB.sha256
        val rejected = runBlocking { session.switchRomFile(fileB, emptyList(), "ROM B") }

        assertTrue(rejected is SwitchResult.Failure)
        assertNull("no ROM may be reported active after a failed load", ssm.activeIdentity)
        assertNull(bridge.loadedRomTag)
        assertArrayEquals("ROM A was flushed before it was unloaded", playedA, ssm.getCanonicalFile(idA, BATTERY).readBytes())
        // With no active ROM every late save callback is refused for both identities.
        assertTrue(ssm.flushBatterySave(idA) is SaveWriteResult.Failure)
        assertTrue(ssm.flushBatterySave(idB) is SaveWriteResult.Failure)
        assertFalse(ssm.quickSave(idB))
        assertFalse(ssm.canonicalFilePath(idB, BATTERY).exists())
        assertEquals(emptyList<String>(), strayTempFiles(baseDir))

        bridge.refuseRomTags.clear()
        runBlocking { assertTrue(session.switchRomFile(fileA, emptyList(), "ROM A") is SwitchResult.Success) }
        assertArrayEquals(playedA, bridge.sram)
        assertEquals(emptyList<String>(), bridge.violations.toList())
    }

    @Test
    fun romSwitch_incomingRomStreamFailsMidCopy_leavesRunningSessionAndSavesUntouched() {
        val failingSource = FailingInputStream(goodBytes = 512)
        val session = newSession(streamOpener = { failingSource })
        val fileA = romFile("a.gba", 0x11)
        val idA = RomIdentity.fromFile(fileA, "ROM A")
        runBlocking { assertTrue(session.switchRomFile(fileA, emptyList(), "ROM A") is SwitchResult.Success) }
        val playedA = sramOf(idA.sha256, 1)
        bridge.sram = playedA
        val before = snapshotTree(ssm.canonicalBaseDirPath())
        val mark = bridge.events.size

        val failed = runBlocking {
            session.switchRom(FakeUri("content://roms/b.gba"), emptyList(), "ROM B")
        }

        assertTrue(failed is SwitchResult.Failure)
        assertTrue(failingSource.closed)
        val stillActive = requireNotNull(ssm.activeIdentity)
        assertEquals(idA.sha256, stillActive.sha256)
        assertEquals("a failed ROM copy must not pause, flush or unload the running game", emptyList<String>(), eventsSince(mark))
        assertEquals(before, snapshotTree(ssm.canonicalBaseDirPath()))
        assertArrayEquals(playedA, bridge.sram)
        assertEquals("a partial ROM copy must not be left in the cache", emptyList<String>(), strayTempFiles(baseDir))
    }

    // ------------------------------------------------------------------------------------
    // 5. RetroAchievements Hardcore state / rewind / cheat refusal
    // ------------------------------------------------------------------------------------

    @Test
    fun hardcore_refusesEveryStateLoadPathWithoutTouchingFilesOrCore() {
        ssm.setActiveGame(identity)
        assertTrue(ssm.quickSave(identity))
        assertTrue(ssm.saveSlot(identity, 1))
        assertTrue(ssm.saveAutoResume(identity))
        assertTrue("softcore control: the slot loads and arms undo", ssm.loadSlot(identity, 1))
        assertTrue(ssm.hasUndoLoad(identity))

        val core = ssm.coreCoordinator
        core.executeExclusive { core.setRaHardcoreLocked(true) }
        val before = snapshotTree(baseDir)
        val mark = bridge.events.size

        assertFalse(ssm.loadSlot(identity, 1))
        assertFalse(ssm.loadSlotDetailed(identity, 1).success)
        assertFalse(ssm.quickLoad(identity))
        assertFalse(ssm.quickLoadDetailed(identity).success)
        assertFalse(ssm.loadAutoResume(identity))
        assertNull(ssm.loadNewestResumeState(identity))
        assertFalse(ssm.undoLoad(identity))
        val slotFile = ssm.getCanonicalFile(identity, SaveStateFiles.slotState(1))
        assertFalse("the coordinator itself must refuse a direct state load", core.loadState(slotFile.absolutePath))

        assertEquals("no state may reach the core in Hardcore", emptyList<String>(), eventsSince(mark))
        assertEquals("a refused load must not delete, rotate or rewrite any state", before, snapshotTree(baseDir))

        core.executeExclusive { core.setRaHardcoreLocked(false) }
        assertTrue("leaving Hardcore restores state loading", ssm.quickLoad(identity))
    }

    @Test
    fun hardcore_leavesBatterySavPersistenceFullyWorking() {
        ssm.setActiveGame(identity)
        val core = ssm.coreCoordinator
        core.executeExclusive { core.setRaHardcoreLocked(true) }
        assertTrue(core.raHardcorePolicy.isHardcoreActive)
        val dir = ssm.getCanonicalRomDir(identity)
        val canonical = File(dir, BATTERY)

        bridge.sram = gen1
        assertTrue("in-game saves must persist in Hardcore", flushOk(identity))
        bridge.sram = gen2
        assertTrue(flushOk(identity))
        assertArrayEquals(gen2, canonical.readBytes())
        assertArrayEquals(gen1, File(dir, BATTERY_BAK).readBytes())

        bridge.sram = filled(0x7E)
        assertTrue("the battery save must load in Hardcore", ssm.loadBatterySave(identity))
        assertArrayEquals(gen2, bridge.sram)

        val exported = ByteArrayOutputStream()
        assertTrue(ssm.exportBatterySave(identity, exported))
        assertArrayEquals(gen2, exported.toByteArray())
        // Export syncs live SRAM to the canonical file, rotating the prior gen2 into `.bak`.
        assertArrayEquals(gen2, File(dir, BATTERY_BAK).readBytes())

        // `.bak` recovery is SRAM persistence, not a save state, and must keep working.
        bridge.sram = filled(0x5A)
        assertTrue(canonical.delete())
        assertTrue(ssm.loadBatterySave(identity))
        assertArrayEquals(gen2, bridge.sram)
        assertArrayEquals(gen2, canonical.readBytes())
        assertTrue(core.raHardcorePolicy.isHardcoreActive)
    }

    @Test
    fun hardcore_refusesRewindAndCheatsWhileSramFlushStillCommits() {
        val rewindBridge = FaultCoreBridge()
        val core = LibretroCoreCoordinator(
            bridge = rewindBridge,
            rewindBuffer = RewindBuffer(maxBytes = 1024 * 1024, keyframeInterval = 4, captureIntervalFrames = 1)
        )
        val manager = SaveStateManager(customBaseDir = tmp.newFolder("hardcore_rewind"), customCoordinator = core)
        try {
            core.setRewindEnabled(true)
            assertTrue(core.loadVerifiedRom("${identity.sha256}.gba", identity))
            manager.setActiveGame(identity)
            repeat(3) { assertTrue(core.stepFrame()) }
            assertEquals("softcore control: rewind history is captured", 3, core.rewindStats().frameCount)

            core.executeExclusive { core.setRaHardcoreLocked(true) }
            assertEquals("entering Hardcore must drop rewind history", 0, core.rewindStats().frameCount)
            repeat(3) { assertTrue(core.stepFrame()) }
            assertEquals("Hardcore must not capture rewind snapshots", 0, core.rewindStats().frameCount)
            assertFalse(core.rewindStep())
            core.cheatSet(0, true, "82025840 0044")
            core.cheatSet(0, false, "82025840 0044")
            assertEquals(0, rewindBridge.cheatSets.get())
            assertFalse(rewindBridge.events.toList().contains("unserialize"))
            assertFalse(rewindBridge.events.toList().contains("loadState"))

            val played = sramOf(identity.sha256, 5)
            rewindBridge.sram = played
            assertTrue(manager.flushBatterySave(identity) is SaveWriteResult.Success)
            assertArrayEquals(played, manager.getCanonicalFile(identity, BATTERY).readBytes())
            rewindBridge.sram = sramOf(identity.sha256, 6)
            assertTrue(manager.loadBatterySave(identity))
            assertArrayEquals(played, rewindBridge.sram)

            core.executeExclusive { core.setRaHardcoreLocked(false) }
            repeat(2) { assertTrue(core.stepFrame()) }
            assertTrue("leaving Hardcore restores rewind capture", core.rewindStats().frameCount > 0)
            assertTrue(core.rewindStep())
            core.cheatSet(0, true, "82025840 0044")
            assertEquals(1, rewindBridge.cheatSets.get())
        } finally {
            runCatching { core.cleanup() }
        }
    }

    // ------------------------------------------------------------------------------------
    // 6. Backup refusal / partial-restore dataset safety (issue #194)
    // ------------------------------------------------------------------------------------

    /**
     * Executable statement of AOSP `android-14.0.0_r75` `LocalTransport`: one mutable archive per
     * package, replaced in place by the first data chunk and deleted by `cancelFullBackup()`.
     * This is a host-side model of the framework/transport control flow cited in
     * `docs/BACKUP_REFUSAL_ISSUE_194_ANALYSIS.md`, not the real transport; it pins the #194
     * semantics so a future agent design cannot silently assume rollback-on-refusal. Real-transport
     * evidence stays with the opt-in `backup-acceptance` gate on `feat/186-quota-aware-backup`.
     */
    private class LocalTransportModel(val quotaBytes: Long = 25L * 1024 * 1024) {
        var archive: ByteArray? = null
            private set
        private var pending: ByteArrayOutputStream? = null
        private var sentBytes = 0L

        fun performFullBackup(): Int {
            pending = null
            sentBytes = 0L
            return TRANSPORT_OK
        }

        fun checkFullBackupSize(size: Long): Int = when {
            size <= 0L -> TRANSPORT_PACKAGE_REJECTED
            size > quotaBytes -> TRANSPORT_QUOTA_EXCEEDED
            else -> TRANSPORT_OK
        }

        fun sendBackupData(chunk: ByteArray): Int {
            sentBytes += chunk.size
            if (sentBytes > quotaBytes) return TRANSPORT_QUOTA_EXCEEDED
            val stream = pending ?: ByteArrayOutputStream().also {
                pending = it
                archive = ByteArray(0) // new FileOutputStream(tarball) truncates the previous dataset
            }
            stream.write(chunk)
            archive = stream.toByteArray()
            return TRANSPORT_OK
        }

        fun finishBackup(): Int {
            pending = null
            return TRANSPORT_OK
        }

        /** "For now we can't roll back, so just tear everything down." */
        fun cancelFullBackup() {
            pending = null
            archive = null
        }
    }

    private class FullBackupOutputModel(private val sink: ((ByteArray) -> Unit)?) {
        var measuredBytes = 0L
            private set

        fun fullBackupFile(path: String, bytes: ByteArray) {
            measuredBytes += bytes.size
            sink?.invoke(encodeEntry(path, bytes))
        }
    }

    /** Agent with the `feat/186-quota-aware-backup` contract: refuse by throwing, never by emitting nothing. */
    private class SnapshotAgentModel(private val savesRoot: File) {
        var refuse = false
        var returnEmptyInsteadOfThrowing = false
        var failOnCall: Int? = null
        var failAfterEntries = 0
        var calls = 0
        val quotaCallbacks = mutableListOf<Pair<Long, Long>>()

        fun onFullBackup(output: FullBackupOutputModel) {
            calls++
            if (refuse) {
                if (returnEmptyInsteadOfThrowing) return
                throw IOException("Backup refused or incomplete")
            }
            val entries = savesRoot.walkTopDown()
                .filter { it.isFile && (it.name == BATTERY || it.name == "metadata.json") }
                .map { it.relativeTo(savesRoot).invariantSeparatorsPath to it.readBytes() }
                .sortedBy { it.first }
                .toList()
            entries.forEachIndexed { index, (path, bytes) ->
                if (failOnCall == calls && index == failAfterEntries) throw IOException("injected emission failure")
                output.fullBackupFile(path, bytes)
            }
        }

        fun onQuotaExceeded(backupDataBytes: Long, quotaBytes: Long) {
            quotaCallbacks += backupDataBytes to quotaBytes
        }
    }

    /**
     * `PerformFullTransportBackupTask` for one package: the transport transaction opens first, the
     * agent is called once to measure and once to stream, the framework writes its own manifest
     * before the agent's streaming pass, and an agent exception in either pass is not reported to
     * the transport as a failed stream.
     */
    private fun runFullBackup(transport: LocalTransportModel, agent: SnapshotAgentModel): Int {
        assertEquals(TRANSPORT_OK, transport.performFullBackup())
        val measure = FullBackupOutputModel(sink = null)
        try {
            agent.onFullBackup(measure)
        } catch (_: IOException) {
            // doMeasureFullBackup still reports the measured size from its finally block.
        }
        val preflight = transport.checkFullBackupSize(measure.measuredBytes)
        if (preflight == TRANSPORT_QUOTA_EXCEEDED) agent.onQuotaExceeded(measure.measuredBytes, transport.quotaBytes)
        if (preflight != TRANSPORT_OK) {
            transport.cancelFullBackup()
            return preflight
        }
        var status = transport.sendBackupData(encodeEntry(FRAMEWORK_MANIFEST, ByteArray(64) { 0x4D }))
        val stream = FullBackupOutputModel(sink = { chunk ->
            if (status == TRANSPORT_OK) status = transport.sendBackupData(chunk)
        })
        try {
            agent.onFullBackup(stream)
        } catch (_: IOException) {
            // doFullBackup writes end-of-data and completes the operation with result 0 regardless.
        }
        transport.finishBackup()
        return status
    }

    /** What a restore of the current transport dataset yields: path -> SHA-256, or null when no dataset exists. */
    private fun restorableDataset(transport: LocalTransportModel): Map<String, String>? {
        val archive = transport.archive ?: return null
        return decodeArchive(archive).entries
            .filterKeys { it != FRAMEWORK_MANIFEST }
            .mapValues { sha256(it.value) }
    }

    private fun localEssentials(savesRoot: File): Map<String, String> =
        savesRoot.walkTopDown()
            .filter { it.isFile && (it.name == BATTERY || it.name == "metadata.json") }
            .associate { it.relativeTo(savesRoot).invariantSeparatorsPath to sha256(it.readBytes()) }

    private fun seedBackedUpDatasetA(transport: LocalTransportModel, agent: SnapshotAgentModel): Map<String, String> {
        assertEquals(TRANSPORT_OK, runFullBackup(transport, agent))
        val datasetA = requireNotNull(restorableDataset(transport))
        assertEquals(localEssentials(ssm.canonicalBaseDirPath()), datasetA)
        assertEquals("restore reads do not consume the dataset", datasetA, restorableDataset(transport))
        return datasetA
    }

    @Test
    fun issue194_agentRefusalBeforeEmission_losesPriorTransportDatasetButNeverLocalSaves() {
        seedTwoGenerations()
        val savesRoot = ssm.canonicalBaseDirPath()
        val transport = LocalTransportModel()
        val agent = SnapshotAgentModel(savesRoot)
        seedBackedUpDatasetA(transport, agent)
        val localBefore = snapshotTree(baseDir)

        agent.refuse = true
        val status = runFullBackup(transport, agent)

        assertEquals("a refusal measures zero bytes, which the transport rejects", TRANSPORT_PACKAGE_REJECTED, status)
        assertEquals("the refused attempt never reaches the streaming pass", 3, agent.calls)
        assertNull("cancelFullBackup deletes the previous archive: this is the #194 loss", restorableDataset(transport))
        assertEquals("a refused backup must never change local saves", localBefore, snapshotTree(baseDir))
    }

    @Test
    fun issue194_returningAnEmptyBackupInsteadOfThrowing_losesThePriorDatasetTheSameWay() {
        seedTwoGenerations()
        val transport = LocalTransportModel()
        val agent = SnapshotAgentModel(ssm.canonicalBaseDirPath())
        seedBackedUpDatasetA(transport, agent)

        agent.refuse = true
        agent.returnEmptyInsteadOfThrowing = true

        assertEquals(TRANSPORT_PACKAGE_REJECTED, runFullBackup(transport, agent))
        assertNull("swallowing the refusal does not preserve the previous dataset", restorableDataset(transport))
    }

    @Test
    fun issue194_quotaExceededAtPreflight_notifiesAgentAndLosesPriorDatasetButNeverLocalSaves() {
        seedTwoGenerations()
        val savesRoot = ssm.canonicalBaseDirPath()
        val transport = LocalTransportModel(quotaBytes = 200_000L)
        val agent = SnapshotAgentModel(savesRoot)
        seedBackedUpDatasetA(transport, agent)

        // A second ROM's save pushes the essential set over the transport quota.
        val secondRom = File(savesRoot, "cd".repeat(32)).apply { mkdirs() }
        File(secondRom, BATTERY).writeBytes(filled(0x66))
        val localBefore = snapshotTree(baseDir)
        val measured = localEssentials(savesRoot).keys.sumOf { File(savesRoot, it).length() }

        val status = runFullBackup(transport, agent)

        assertEquals(TRANSPORT_QUOTA_EXCEEDED, status)
        assertEquals("onQuotaExceeded is a notification, not a retry hook", listOf(measured to 200_000L), agent.quotaCallbacks)
        assertNull("the over-quota attempt is cancelled, which deletes the previous dataset", restorableDataset(transport))
        assertEquals(localBefore, snapshotTree(baseDir))
    }

    @Test
    fun issue194_failureAfterPreflight_commitsAnIncompleteReplacementReportedAsSuccess() {
        seedTwoGenerations()
        val savesRoot = ssm.canonicalBaseDirPath()
        val transport = LocalTransportModel()
        val agent = SnapshotAgentModel(savesRoot)
        val datasetA = seedBackedUpDatasetA(transport, agent)

        bridge.sram = gen3
        assertTrue(flushOk(identity))
        val datasetB = localEssentials(savesRoot)
        assertNotEquals(datasetA, datasetB)
        val localBefore = snapshotTree(baseDir)

        // Measurement succeeds; the streaming pass fails after the first of two files.
        agent.failOnCall = agent.calls + 2
        agent.failAfterEntries = 1
        val status = runFullBackup(transport, agent)

        assertEquals("the framework reports the interrupted stream as a successful backup", TRANSPORT_OK, status)
        val committed = requireNotNull(restorableDataset(transport))
        assertEquals(1, committed.size)
        assertNotEquals("the previous dataset is gone", datasetA, committed)
        assertNotEquals("and the replacement is incomplete", datasetB, committed)
        assertEquals(localBefore, snapshotTree(baseDir))
    }

    @Test
    fun issue194_onlyACompleteReplacementLeavesARestorableDatasetAndItIsNotAVersionHistory() {
        seedTwoGenerations()
        val savesRoot = ssm.canonicalBaseDirPath()
        val transport = LocalTransportModel()
        val agent = SnapshotAgentModel(savesRoot)
        val datasetA = seedBackedUpDatasetA(transport, agent)

        bridge.sram = gen3
        assertTrue(flushOk(identity))

        assertEquals(TRANSPORT_OK, runFullBackup(transport, agent))
        val datasetB = requireNotNull(restorableDataset(transport))
        assertEquals(localEssentials(savesRoot), datasetB)
        assertNotEquals("a successful backup replaces the single dataset; A is not retained", datasetA, datasetB)
    }

    @Test
    fun issue194_interruptedOrCorruptRestore_staysStagedAndNeverClobbersCanonicalSavOrBak() {
        val dir = seedTwoGenerations()
        val canonical = File(dir, BATTERY)
        val bak = File(dir, BATTERY_BAK)
        val restoredPayload = filled(0x77)
        val expectedSha = sha256(restoredPayload)
        val staged = File(File(baseDir, "restore_staging/session-1").apply { mkdirs() }, BATTERY)

        // Restore interrupted half way through the file.
        staged.writeBytes(restoredPayload.copyOf(SRAM_SIZE / 2))
        assertFalse(commitValidatedRestore(staged, canonical, expectedSha))
        // Restore delivered the right size but damaged content.
        staged.writeBytes(restoredPayload.copyOf().also { it[4096] = 0x00 })
        assertFalse(commitValidatedRestore(staged, canonical, expectedSha))
        // Restore never delivered the file at all.
        assertTrue(staged.delete())
        assertFalse(commitValidatedRestore(staged, canonical, expectedSha))
        assertArrayEquals(gen2, canonical.readBytes())
        assertArrayEquals(gen1, bak.readBytes())

        // A complete restore whose commit fails still leaves the local save authoritative.
        staged.writeBytes(restoredPayload)
        AtomicSaveFile.backupHook = { _, _ -> false }
        assertFalse(commitValidatedRestore(staged, canonical, expectedSha))
        assertArrayEquals(gen2, canonical.readBytes())
        assertArrayEquals(gen1, bak.readBytes())
        assertArrayEquals("a failed commit keeps the staged payload for retry", restoredPayload, staged.readBytes())
        AtomicSaveFile.backupHook = null

        // Only a complete, verified payload is committed, and the local save it replaces is kept.
        assertTrue(commitValidatedRestore(staged, canonical, expectedSha))
        assertArrayEquals(restoredPayload, canonical.readBytes())
        assertArrayEquals("the replaced local save stays recoverable", gen2, bak.readBytes())
        assertEquals(emptyList<String>(), strayTempFiles(dir))
    }

    /** The staged-restore rule: validate size and digest in staging, then commit through [AtomicSaveFile]. */
    private fun commitValidatedRestore(staged: File, canonical: File, expectedSha256: String): Boolean {
        if (!staged.isFile || staged.length() != SRAM_SIZE.toLong()) return false
        if (sha256(staged.readBytes()) != expectedSha256) return false
        return AtomicSaveFile.copyFromStaging(
            stagingFile = staged,
            targetFile = canonical,
            expectedPriorSizes = setOf(SRAM_SIZE.toLong())
        )
    }

    @Test
    fun manualExport_failedDestinationStream_keepsEarlierArchiveAndLocalSavesIntact() {
        seedTwoGenerations()
        val earlierArchive = File(tmp.root, "dualdex-backup-1.zip")
        val first = FileOutputStream(earlierArchive).use { ssm.exportAllSavesBackup(it) }
        assertTrue("control: the independent manual archive is written", first is SaveBackupExporter.ExportResult.Success)
        val earlierBytes = earlierArchive.readBytes()
        assertTrue(earlierBytes.isNotEmpty())
        val localBefore = snapshotTree(ssm.canonicalBaseDirPath())

        val failed = ssm.exportAllSavesBackup(FailingOutputStream(failAfterBytes = 128))

        assertTrue(failed is SaveBackupExporter.ExportResult.Failure)
        assertArrayEquals("a later failed export must not disturb an earlier archive", earlierBytes, earlierArchive.readBytes())
        assertEquals(localBefore, snapshotTree(ssm.canonicalBaseDirPath()))
        assertEquals("the staged archive must be discarded", emptyList<String>(), strayTempFiles(baseDir))
    }

    private companion object {
        const val SRAM_SIZE = 131072
        const val STATE_SIZE = 4096
        const val BATTERY = SaveStateFiles.BATTERY
        const val BATTERY_BAK = "${SaveStateFiles.BATTERY}.bak"
        const val FRAMEWORK_MANIFEST = "_manifest"

        // android.app.backup.BackupTransport result codes.
        const val TRANSPORT_OK = 0
        const val TRANSPORT_PACKAGE_REJECTED = -1002
        const val TRANSPORT_QUOTA_EXCEEDED = -1005

        fun filled(value: Int): ByteArray = ByteArray(SRAM_SIZE) { value.toByte() }

        /** SRAM image whose leading bytes name the owning ROM. */
        fun sramOf(tag: String, generation: Int): ByteArray = owned(ByteArray(SRAM_SIZE) { 0x5A }, tag, generation)

        fun stateOf(tag: String): ByteArray = owned(ByteArray(STATE_SIZE) { 0x33 }, tag, 0)

        private fun owned(bytes: ByteArray, tag: String, generation: Int): ByteArray {
            val header = tag.toByteArray(Charsets.US_ASCII)
            System.arraycopy(header, 0, bytes, 0, header.size)
            bytes[header.size] = generation.toByte()
            return bytes
        }

        fun hasOwner(bytes: ByteArray, tag: String): Boolean {
            val header = tag.toByteArray(Charsets.US_ASCII)
            return bytes.size > header.size && bytes.copyOf(header.size).contentEquals(header)
        }

        fun sha256(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

        /** Relative path -> content digest for every file under [root]. */
        fun snapshotTree(root: File): Map<String, String> =
            root.walkTopDown()
                .filter { it.isFile }
                .associate { it.relativeTo(root).invariantSeparatorsPath to sha256(it.readBytes()) }
                .toSortedMap()

        fun strayTempFiles(root: File): List<String> =
            root.walkTopDown()
                .filter { it.isFile && (it.name.endsWith(".tmp") || it.name.startsWith("incoming_")) }
                .map { it.relativeTo(root).invariantSeparatorsPath }
                .sorted()
                .toList()

        fun encodeEntry(path: String, bytes: ByteArray): ByteArray =
            "$path\n${bytes.size}\n".toByteArray(Charsets.UTF_8) + bytes

        class DecodedArchive(val entries: Map<String, ByteArray>, val truncated: Boolean)

        fun decodeArchive(archive: ByteArray): DecodedArchive {
            val entries = linkedMapOf<String, ByteArray>()
            var position = 0
            while (position < archive.size) {
                val nameEnd = indexOfNewline(archive, position)
                if (nameEnd < 0) return DecodedArchive(entries, true)
                val sizeEnd = indexOfNewline(archive, nameEnd + 1)
                if (sizeEnd < 0) return DecodedArchive(entries, true)
                val name = String(archive, position, nameEnd - position, Charsets.UTF_8)
                val size = String(archive, nameEnd + 1, sizeEnd - nameEnd - 1, Charsets.UTF_8).toIntOrNull()
                    ?: return DecodedArchive(entries, true)
                val start = sizeEnd + 1
                if (size < 0 || start + size > archive.size) return DecodedArchive(entries, true)
                entries[name] = archive.copyOfRange(start, start + size)
                position = start + size
            }
            return DecodedArchive(entries, false)
        }

        private fun indexOfNewline(bytes: ByteArray, from: Int): Int {
            for (index in from until bytes.size) {
                if (bytes[index] == '\n'.code.toByte()) return index
            }
            return -1
        }
    }
}
