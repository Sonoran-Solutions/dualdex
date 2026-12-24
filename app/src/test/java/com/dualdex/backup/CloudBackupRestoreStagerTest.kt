package com.dualdex.backup

import com.dualdex.backup.CloudBackupRestoreStager.ApplyResult
import com.dualdex.backup.CloudBackupRestoreStager.DiscardResult
import com.dualdex.backup.CloudRestorePlan.Classification
import com.dualdex.backup.CloudRestorePlan.Kind
import com.dualdex.backup.CloudRestorePlan.UnitKey
import com.dualdex.emulator.storage.AtomicSaveFile
import com.dualdex.emulator.storage.BatteryReplaceJournal
import com.dualdex.emulator.storage.SaveStateFiles
import com.dualdex.nuzlocke.AreaEncounter
import com.dualdex.nuzlocke.EncounterOutcome
import com.dualdex.nuzlocke.NuzlockeRunState
import com.dualdex.nuzlocke.NuzlockeStore
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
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

    private fun snapshotBytes(tree: BackupTestTree = source) = tree.cloudBackup()

    private fun receive(bytes: ByteArray = snapshotBytes()): CloudRestorePlan {
        assertTrue(stager.receiveSnapshot(bytes.inputStream(), bytes.size.toLong()))
        return stager.finishRestore()
    }

    private fun CloudRestorePlan.of(rom: String, kind: Kind = Kind.SAVES) = items.single { it.romSha256 == rom && it.kind == kind }
    private fun replace(rom: String) = stager.replaceConflicts(
        stager.plan().items.filter { it.classification == Classification.CONFLICT_LOCAL_EXISTS && it.unit == UnitKey(Kind.SAVES, rom) }
            .mapTo(hashSetOf()) { it.reviewed }, null
    )
        .entries.single { it.key.unit == UnitKey(Kind.SAVES, rom) }.value
    private fun live(path: String) = File(target.files, path)

    /** Stands in for the process dying: nothing in the import catches an [Error]. */
    private class ProcessDeath : Error()

    @After fun clearHooks() {
        AtomicSaveFile.syncHook = null
        CloudBackupSnapshotCodec.temporaryCreatedHook = null
    }

    /** Dies at the first file sync for which [now] holds. */
    private fun dieDuringReplace(rom: String, now: () -> Boolean) {
        AtomicSaveFile.syncHook = { if (now()) throw ProcessDeath() else it.fd.sync() }
        assertThrows(ProcessDeath::class.java) { replace(rom) }
        AtomicSaveFile.syncHook = null
        stager = CloudBackupRestoreStager(target.files)
    }

    /**
     * The save steps of opening and closing [rom] without playing: settle an interrupted replacement,
     * auto-resume, then the unchanged-SRAM check. `InterruptedReplaceTest` runs the real code.
     */
    private fun launchAndFlush(rom: String) {
        assertTrue(BatteryReplaceJournal.recover(live("saves_v2/$rom")))
        val battery = live("saves_v2/$rom/battery.sav")
        val sram = target.bootState(rom)?.let { live("saves_v2/$rom/$it") }?.readBytes() ?: battery.readBytes()
        if (!sram.contentEquals(battery.readBytes())) assertTrue(AtomicSaveFile.writeBytes(battery, sram))
    }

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
        // A directory where the barrier belongs makes writing it fail.
        val blocker = live("saves_v2/$romA/resume_barrier/x").apply { mkdirs() }
        assertEquals(ApplyResult.FAILED, replace(romA))
        // The barrier comes first, so its failure leaves the live save and `.bak` alone.
        assertArrayEquals(local, live("saves_v2/$romA/battery.sav").readBytes())
        assertFalse(live("saves_v2/$romA/battery.sav.bak").exists())
        assertEquals(Classification.CONFLICT_LOCAL_EXISTS, stager.plan().of(romA).classification)
        blocker.parentFile!!.deleteRecursively()
        assertEquals(ApplyResult.APPLIED, replace(romA))
        assertArrayEquals(source.bytes(4096, 1), live("saves_v2/$romA/battery.sav").readBytes())
        assertArrayEquals(local, live("saves_v2/$romA/battery.sav.bak").readBytes())
    }

    @Test fun deathRightAfterTheSwapNeverResumesALocalStateOrRotatesTheOriginalAway() {
        val local = target.battery(romA, seed = 50).readBytes()
        target.file("saves_v2/$romA/slot_1.state", target.bytes(5000, 77), 1_710_000_000_000)
        val battery = live("saves_v2/$romA/battery.sav")
        val bak = live("saves_v2/$romA/battery.sav.bak")
        receive()
        assertEquals("slot_1.state", target.bootState(romA))
        dieDuringReplace(romA) { battery.readBytes().contentEquals(source.bytes(4096, 1)) }
        assertArrayEquals(source.bytes(4096, 1), battery.readBytes())
        assertNull(target.bootState(romA))
        launchAndFlush(romA)
        assertArrayEquals(source.bytes(4096, 1), battery.readBytes())
        assertArrayEquals(local, bak.readBytes())
        assertEquals(ApplyResult.APPLIED, replace(romA))
        assertArrayEquals(local, bak.readBytes())
        assertNull(target.bootState(romA))
    }

    @Test fun deathBetweenBarrierAndSwapLeavesTheLocalSaveInPlace() {
        val local = target.battery(romA, seed = 50).readBytes()
        val state = target.file("saves_v2/$romA/slot_1.state", local, 1_710_000_000_000) // Same SRAM, more progress.
        receive()
        dieDuringReplace(romA) { live("saves_v2/$romA/battery.sav.tmp").exists() }
        assertNull("barred while the replacement is unsettled", target.bootState(romA))
        launchAndFlush(romA)
        assertEquals("slot_1.state", target.bootState(romA))
        assertArrayEquals(local, state.readBytes())
        assertArrayEquals(local, live("saves_v2/$romA/battery.sav").readBytes())
        assertEquals(ApplyResult.APPLIED, replace(romA))
        assertArrayEquals(local, live("saves_v2/$romA/battery.sav.bak").readBytes())
    }

    @Test fun barrierCoversLocalStatesFromTheFuture() {
        target.battery(romA, seed = 50)
        val future = System.currentTimeMillis() + 86_400_000
        target.file("saves_v2/$romA/slot_1.state", target.bytes(5000, 77), future)
        receive()
        assertEquals(ApplyResult.APPLIED, replace(romA))
        assertNull(target.bootState(romA))
        assertTrue(live("saves_v2/$romA/resume_barrier").lastModified() <= System.currentTimeMillis())
        // Progress made from now on is not held back until the future date has passed.
        target.file("saves_v2/$romA/auto_resume.state", target.bytes(5000, 78), System.currentTimeMillis() + 1000)
        assertEquals("auto_resume.state", target.bootState(romA))
    }

    @Test fun snapshotFromAClockAheadKeepsItsOrderAndNeverLandsInTheFuture() {
        val t = 1_700_000_000_000
        val rom = source.rom(3)
        source.battery(rom, modified = t)
        source.file("saves_v2/$rom/auto_resume.state", byteArrayOf(1), t + 3000)
        source.file("saves_v2/$rom/slot_1.state", byteArrayOf(2), t + 5000)
        assertEquals("slot_1.state", source.bootState(rom))
        stager = CloudBackupRestoreStager(target.files) { t + 1000 }
        receive()
        stager.applyNonConflicting(null)
        assertEquals("slot_1.state", target.bootState(rom))
        val times = listOf("battery.sav", "auto_resume.state", "slot_1.state").map { live("saves_v2/$rom/$it").lastModified() }
        assertEquals(listOf(t - 4000, t - 1000, t + 1000), times)
    }

    @Test fun orderSurvivesWhenShiftedTimesWouldFallBefore1970() {
        val rom = source.rom(3)
        source.battery(rom, modified = 5000)
        source.file("saves_v2/$rom/auto_resume.state", byteArrayOf(1), 6000)
        source.file("saves_v2/$rom/slot_1.state", byteArrayOf(2), 7000)
        source.file("saves_v2/$rom/slot_2.state", byteArrayOf(3), 1_700_000_100_000)
        stager = CloudBackupRestoreStager(target.files) { 1_700_000_000_000 }
        receive()
        stager.applyNonConflicting(null)
        val times = listOf("battery.sav", "auto_resume.state", "slot_1.state", "slot_2.state").map { live("saves_v2/$rom/$it").lastModified() }
        assertEquals(listOf(1000L, 2000L, 3000L, 1_700_000_000_000L), times)
    }

    @Test fun replacingWithABatteryFromTheFutureNeverHoldsBackNewProgress() {
        val now = 1_700_000_000_000
        target.battery(romA, seed = 50, modified = now - 5000)
        target.file("saves_v2/$romA/auto_resume.state", target.bytes(5000, 77), now - 1000)
        // One state, and one recoverable `.bak`, from a time when this device's clock was ahead.
        target.file("saves_v2/$romA/slot_1.state", target.bytes(5000, 78), now + 86_400_000)
        val slot2 = target.file("saves_v2/$romA/slot_2.state", target.bytes(5000, 79), now + 86_400_000)
        assertTrue(AtomicSaveFile.writeBytes(slot2, target.bytes(5000, 80)))
        slot2.setLastModified(now - 2000)
        source.battery(romA, seed = 1, modified = now + 50_000)
        File(source.files, "saves_v2/$romA/auto_resume.state").setLastModified(now + 60_000)
        stager = CloudBackupRestoreStager(target.files) { now }
        receive()
        assertEquals(ApplyResult.APPLIED, replace(romA))
        assertEquals(now - 10_000, live("saves_v2/$romA/battery.sav").lastModified())
        assertEquals(now, live("saves_v2/$romA/resume_barrier").lastModified())
        assertNull(target.bootState(romA))
        // Boot recovery of the old `.bak` must not bring its future date back into play.
        assertTrue(slot2.delete())
        AtomicSaveFile.recoverInterrupted(slot2)
        assertTrue(slot2.exists())
        assertNull(target.bootState(romA))
        target.file("saves_v2/$romA/quicksave.state", target.bytes(5000, 81), now + 1000)
        assertEquals("quicksave.state", target.bootState(romA))
    }

    @Test fun truncatedLocalSaveNeverPushesAValidBackupOut() {
        val good = target.file("saves_v2/$romA/battery.sav.bak", target.bytes(4096, 60)).readBytes()
        target.file("saves_v2/$romA/battery.sav", byteArrayOf(1, 2, 3))
        receive()
        assertEquals(ApplyResult.APPLIED, replace(romA))
        assertArrayEquals(source.bytes(4096, 1), live("saves_v2/$romA/battery.sav").readBytes())
        assertArrayEquals(good, live("saves_v2/$romA/battery.sav.bak").readBytes())
        val aside = live("saves_v2/$romA").list()!!.single { it.startsWith("battery.pre-import-") }
        assertArrayEquals(byteArrayOf(1, 2, 3), live("saves_v2/$romA/$aside").readBytes())
    }

    @Test fun equallyTruncatedRestoredSaveNeverPushesAValidBackupOut() {
        // Local save, its `.bak`, restored save.
        for ((local, backup, restored) in listOf(Triple(3, 4096, 3), Triple(3, 4096, 5), Triple(5000, 4096, 5000), Triple(8192, 131_088, 8192))) {
            val name = "$local/$backup/$restored"
            live("saves_v2/$romB").deleteRecursively()
            val good = target.file("saves_v2/$romB/battery.sav.bak", target.bytes(backup, 60)).readBytes()
            val canonical = target.battery(romB, seed = 50, size = local).readBytes()
            receive(target.archiveOf("saves_v2/$romB/battery.sav" to target.bytes(restored, 7)))
            assertEquals(name, ApplyResult.APPLIED, replace(romB))
            assertArrayEquals(name, target.bytes(restored, 7), live("saves_v2/$romB/battery.sav").readBytes())
            assertArrayEquals(name, good, live("saves_v2/$romB/battery.sav.bak").readBytes())
            val aside = live("saves_v2/$romB").list()!!.single { it.startsWith("battery.pre-import-") }
            assertArrayEquals(name, canonical, live("saves_v2/$romB/$aside").readBytes())
        }
    }

    @Test fun validLocalSaveStillReplacesAnOlderBackup() {
        target.file("saves_v2/$romA/battery.sav.bak", target.bytes(4096, 60))
        val local = target.battery(romA, seed = 50).readBytes()
        receive()
        assertEquals(ApplyResult.APPLIED, replace(romA))
        assertArrayEquals(local, live("saves_v2/$romA/battery.sav.bak").readBytes())
        assertTrue(live("saves_v2/$romA").list()!!.none { it.startsWith("battery.pre-import-") })
    }

    @Test fun malformedNuzlockeRunNeverDisplacesAGoodPendingOne() {
        val good = NuzlockeStore(File(source.files, "nuzlocke"))
        assertTrue(good.save(romA, NuzlockeRunState(romA, enabled = true, levelCap = 55)))
        receive()
        val bad = """{"romSha256":"$romA","schemaVersion":1,"encounters":"bad","fallen":42}"""
        val run = File(source.files, "nuzlocke/$romA.json").readText()
        // Complete runs in text that `JSONTokener` parses although it is not JSON.
        val lenient = listOf(
            run.replace("\"enabled\"", "enabled"), run.replace("\"$romA\"", "'$romA'"), "/* run */ $run",
            run.trimEnd().dropLast(1) + ",}", run.replace("\"enabled\":", "\"enabled\"=")
        )
        for (json in lenient + bad) {
            assertTrue(json != run)
            assertEquals("Snapshot entry content is invalid", receive(target.archiveOf("nuzlocke/$romA.json" to json.toByteArray())).rejection)
        }
        // A byte that is not UTF-8, inside a string of a complete run.
        assertTrue(good.save(romA, NuzlockeRunState(romA, encounters = mapOf(
            "1" to AreaEncounter("1", "Route", 1, "Name", 5, EncounterOutcome.CAUGHT, 1)
        ))))
        val text = File(source.files, "nuzlocke/$romA.json").readText()
        assertTrue(CloudBackupSnapshotCodec.isContentValid("nuzlocke/$romA.json", text.toByteArray()))
        val badUtf8 = text.replace("Route", "Rout\u00ff").toByteArray(Charsets.ISO_8859_1)
        assertEquals("Snapshot entry content is invalid", receive(target.archiveOf("nuzlocke/$romA.json" to badUtf8)).rejection)
        assertEquals(setOf(ApplyResult.APPLIED), stager.applyNonConflicting(null).values.toSet())
        assertEquals(55, NuzlockeStore(live("nuzlocke")).load(romA).levelCap)
    }

    @Test fun unownedFilesWithTemporaryLookingNamesSurvive() {
        val names = listOf("import.tmp", "incoming.zip.part", "resolved.tmp")
        names.forEach { target.file("cloud_restore_staging/$it", byteArrayOf(7)) }
        val leftover = target.file("cloud_restore_staging/import-${java.util.UUID.randomUUID()}.tmp", byteArrayOf(8))
        target.battery(romB, seed = 50) // Keeps something undecided, so decisions get recorded too.
        receive()
        stager.applyNonConflicting(null)
        names.forEach { assertArrayEquals(it, byteArrayOf(7), File(stagingDir, it).readBytes()) }
        assertFalse("an interrupted import's own file is cleaned up", leftover.exists())
        assertEquals((names + listOf("pending.zip", "resolved.txt")).sorted(), stagingDir.list()!!.sorted())
    }

    @Test fun stagingReplacedByALinkDuringReceiptCannotReachOutside() {
        val outside = temp.newFolder("outside")
        val moved = File(target.files, "moved-staging")
        val bytes = snapshotBytes()
        for (complete in listOf(false, true)) {
            var temporary = ""
            val input = object : java.io.InputStream() {
                val body = bytes.copyOf(if (complete) bytes.size else 1000).inputStream()
                override fun read() = body.read()
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (temporary.isEmpty()) {
                        temporary = stagingDir.list()!!.single()
                        assertTrue(stagingDir.renameTo(moved))
                        Files.createSymbolicLink(stagingDir.toPath(), outside.toPath())
                        for (name in listOf("incoming.zip.part", "incoming.zip", temporary)) File(outside, name).writeText("sentinel")
                    }
                    return body.read(b, off, len)
                }
            }
            assertFalse(stager.receiveSnapshot(input, bytes.size.toLong()))
            for (name in listOf("incoming.zip.part", "incoming.zip", temporary)) assertEquals(name, "sentinel", File(outside, name).readText())
            assertEquals("the temporary file is removed from where it really is", 0, moved.list()!!.size)
            Files.delete(stagingDir.toPath())
            assertTrue(moved.delete())
        }
    }

    @Test fun stagingReplacedByALinkWhileSnapshotsAreMergedCannotReachOutside() {
        target.battery(romA, seed = 50)
        receive()
        val pending = File(stagingDir, "pending.zip").readBytes()
        val outside = temp.newFolder("outside")
        val moved = File(target.files, "moved-staging")
        val next = target.archiveOf("saves_v2/${source.rom(3)}/battery.sav" to byteArrayOf(9))
        assertTrue(stager.receiveSnapshot(next.inputStream(), next.size.toLong()))
        var names = emptyList<String>()
        CloudBackupSnapshotCodec.temporaryCreatedHook = { temporary ->
            assertTrue(File(stagingDir, temporary).exists())
            names = listOf(temporary, "pending.zip", "incoming.zip", "rejected.zip", "resolved.txt")
            assertTrue(stagingDir.renameTo(moved))
            Files.createSymbolicLink(stagingDir.toPath(), outside.toPath())
            for (name in names) File(outside, name).writeText("sentinel")
        }
        assertThrows(IOException::class.java) { stager.finishRestore() }
        CloudBackupSnapshotCodec.temporaryCreatedHook = null
        assertEquals(5, names.size)
        for (name in names) assertEquals(name, "sentinel", File(outside, name).readText())
        assertEquals(names.size, outside.list()!!.size)
        assertEquals("the temporary file is removed from where it really is", listOf("incoming.zip", "pending.zip"), moved.list()!!.sorted())
        assertArrayEquals(pending, File(moved, "pending.zip").readBytes())
        // With the real directory back, the same merge succeeds.
        Files.delete(stagingDir.toPath())
        assertTrue(moved.renameTo(stagingDir))
        assertEquals(setOf(romA, romB, source.rom(3)), stager.finishRestore().items.map { it.romSha256 }.toSet())
    }

    @Test fun stagingReplacedByAnotherDirectoryDuringAMergeKeepsThatDirectoryUntouched() {
        target.battery(romA, seed = 50)
        receive()
        val moved = File(target.files, "moved-staging")
        val next = target.archiveOf("saves_v2/${source.rom(3)}/battery.sav" to byteArrayOf(9))
        assertTrue(stager.receiveSnapshot(next.inputStream(), next.size.toLong()))
        val original = target.digests(stagingDir)
        var names = emptyList<String>()
        CloudBackupSnapshotCodec.temporaryCreatedHook = { temporary ->
            names = listOf(temporary, "incoming.zip", "rejected.zip", "pending.zip", "resolved.txt")
            assertTrue(stagingDir.renameTo(moved))
            assertTrue(stagingDir.mkdir())
            for (name in names) File(stagingDir, name).writeText("sentinel $name")
        }
        assertThrows(IOException::class.java) { stager.finishRestore() }
        CloudBackupSnapshotCodec.temporaryCreatedHook = null
        assertEquals(5, names.size)
        for (name in names) assertEquals("sentinel $name", File(stagingDir, name).readText())
        assertEquals(names.sorted(), stagingDir.list()!!.sorted())
        assertEquals("only the merge's own temporary file is gone", original, target.digests(moved))
        // With the real directory back, the same merge succeeds.
        assertTrue(stagingDir.deleteRecursively())
        assertTrue(moved.renameTo(stagingDir))
        assertEquals(setOf(romA, romB, source.rom(3)), stager.finishRestore().items.map { it.romSha256 }.toSet())
    }

    @Test fun statesBehindTheResumeBarrierStayUnbootableAfterBackupAndFreshRestore() {
        val rom = source.rom(3)
        source.battery(rom, modified = 1_600_000_000_000)
        source.file("saves_v2/$rom/slot_1.state", byteArrayOf(1), 1_600_000_200_000)
        source.file("saves_v2/$rom/resume_barrier", byteArrayOf(1), 1_600_000_400_000)
        assertNull(source.bootState(rom))
        receive()
        stager.applyNonConflicting(null)
        assertTrue(live("saves_v2/$rom/battery.sav").exists())
        assertNull(target.bootState(rom))
        assertEquals("a state the barrier allows still travels", "auto_resume.state", target.bootState(romA))
    }

    @Test fun replaceThenBackupThenFreshRestoreNeverBootsTheReplacedTimeline() {
        target.battery(romA, seed = 50)
        target.file("saves_v2/$romA/slot_1.state", target.bytes(5000, 77), 1_710_000_000_000)
        receive()
        assertEquals(ApplyResult.APPLIED, replace(romA))
        assertNull(target.bootState(romA))
        val third = BackupTestTree(temp.newFolder("third-device"))
        third.cloudRestore(target.cloudBackup())
        CloudBackupRestoreStager(third.files).applyNonConflicting(null)
        assertArrayEquals(source.bytes(4096, 1), File(third.files, "saves_v2/$romA/battery.sav").readBytes())
        assertNull(third.bootState(romA))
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
        assertEquals(Classification.BLOCKED_SLOTS_IN_USE, stager.plan().of(romA).classification)
    }

    @Test fun snapshotWithOnlyInvalidUnitsLeftIsSetAside() {
        receive()
        val saves = File(target.files, "saves_v2").apply { mkdirs() }
        val link = File(saves, romA).toPath()
        Files.createSymbolicLink(link, temp.newFolder("outside").toPath())
        stager.applyNonConflicting(null)
        assertArrayEquals(source.bytes(4096, 2), live("saves_v2/$romB/battery.sav").readBytes())
        // The link is a local problem: the staged copy is fine and stays usable.
        assertEquals(listOf("pending.zip", "resolved.txt"), stagingDir.list()!!.sorted())
        assertEquals(DiscardResult.STALE_REVIEW, stager.discard(stager.plan().discardToken))
        Files.delete(link)
        // Staged before contents were checked on receipt.
        val bad = target.archiveOf("saves_v2/$romA/metadata.json" to "{}".toByteArray())
        target.file("cloud_restore_staging/pending.zip", bad)
        stager.applyNonConflicting(null)
        assertEquals(listOf("rejected.zip"), stagingDir.list()!!.toList())
        assertEquals(1, stager.plan().unusableFiles)
        assertEquals(DiscardResult.DISCARDED, stager.discard(stager.plan().discardToken))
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

    @Test fun symlinkedQuarantineNeverLosesFilesOutsideOfIt() {
        val outside = temp.newFolder("outside")
        val names = listOf("incoming.zip.part", "incoming.zip", "import.tmp", "resolved.txt")
        names.forEach { File(outside, it).writeText("sentinel") }
        Files.createSymbolicLink(stagingDir.toPath(), outside.toPath())
        val bytes = snapshotBytes()
        assertFalse(stager.receiveSnapshot(bytes.inputStream(), bytes.size.toLong()))
        assertFalse(stager.quarantineDeviceFile("saves_v2/$romA/battery.sav", byteArrayOf(1).inputStream(), 1))
        stager.applyNonConflicting(null)
        assertEquals(DiscardResult.FAILED, stager.discard(stager.plan().discardToken))
        assertThrows(IOException::class.java) { stager.finishRestore() }
        names.forEach { assertEquals(it, "sentinel", File(outside, it).readText()) }
        assertEquals(names.size, outside.list()!!.size)
    }

    @Test fun symlinkedStorageRootIsRefused() {
        val real = temp.newFolder("elsewhere")
        val root = File(temp.root, "linked-files")
        Files.createSymbolicLink(root.toPath(), real.toPath())
        val bytes = snapshotBytes()
        assertFalse(CloudBackupRestoreStager(root).receiveSnapshot(bytes.inputStream(), bytes.size.toLong()))
        assertTrue(real.list()!!.isEmpty())
    }

    @Test fun invalidContentsNeverDisplaceThePendingSnapshotOrItsDecisions() {
        target.battery(romA, seed = 50)
        receive()
        stager.applyNonConflicting(null) // Leaves romA undecided and records the rest as done.
        val before = listOf("pending.zip", "resolved.txt").associateWith { File(stagingDir, it).readBytes() }
        val nested = "[".repeat(5_000) + "]".repeat(5_000)
        val wrongRom = File(source.files, "saves_v2/$romA/metadata.json").readBytes()
        for ((path, bytes) in listOf(
            "saves_v2/$romB/metadata.json" to wrongRom,
            "saves_v2/$romB/metadata.json" to "{\"sha256\":\"$romB\",\"x\":$nested}".toByteArray(),
            "nuzlocke/$romB.json" to "{\"romSha256\":\"$romB\",\"x\":$nested}".toByteArray(),
            "nuzlocke/$romB.json" to "{}".toByteArray()
        )) {
            val forged = target.archiveOf("saves_v2/$romB/battery.sav" to byteArrayOf(1), path to bytes)
            assertEquals("Snapshot entry content is invalid", receive(forged).rejection)
            before.forEach { (name, content) -> assertArrayEquals(name, content, File(stagingDir, name).readBytes()) }
            assertFalse(File(stagingDir, "incoming.zip").exists())
        }
        assertEquals(listOf(romA), stager.plan().items.map { it.romSha256 })
    }

    @Test fun unrelatedNewerSnapshotKeepsUndecidedUnitsOfTheEarlierOne() {
        target.battery(romA, seed = 50)
        receive()
        stager.applyNonConflicting(null) // romB and the Nuzlocke run are decided, romA is not.
        val romC = source.rom(3)
        val plan = receive(target.archiveOf("saves_v2/$romC/battery.sav" to byteArrayOf(9)))
        assertEquals(setOf(romA, romC), plan.items.map { it.romSha256 }.toSet())
        assertEquals("Alpha", plan.of(romA).displayName)
        assertEquals(1_600_000_000_000, plan.of(romA).entries.first { it.relativePath.endsWith(".sav") }.modifiedAtMillis)
        assertFalse(File(stagingDir, "incoming.zip").exists())
        assertEquals(ApplyResult.APPLIED, replace(romA))
        assertArrayEquals(source.bytes(4096, 1), live("saves_v2/$romA/battery.sav").readBytes())
        stager.applyNonConflicting(null)
        assertArrayEquals(byteArrayOf(9), live("saves_v2/$romC/battery.sav").readBytes())
        assertFalse(stagingDir.exists())
    }

    @Test fun newerCopyOfTheSameSaveWinsButOneWithoutABatteryOnlyAdds() {
        receive()
        val added = receive(target.archiveOf("saves_v2/$romA/slot_2.state" to byteArrayOf(5))).of(romA)
        assertEquals(
            setOf("battery.sav", "metadata.json", "auto_resume.state", "slot_2.state"),
            added.entries.map { it.relativePath.substringAfterLast('/') }.toSet()
        )
        val newer = receive(target.archiveOf("saves_v2/$romA/battery.sav" to byteArrayOf(8)))
        assertEquals(1, newer.of(romA).entries.size)
        assertEquals(Classification.SAFE_TO_IMPORT_NEW, newer.of(romB).classification)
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

    @Test fun unreadablePendingSnapshotSurvivesLaterReceiptsAndMergesOnceReadable() {
        target.battery(romA, seed = 50)
        receive()
        stager.applyNonConflicting(null) // Leaves romA undecided and records the rest as done.
        val pending = File(stagingDir, "pending.zip")
        val decisions = File(stagingDir, "resolved.txt")
        val (snapshotA, decided) = pending.readBytes() to decisions.readBytes()
        val romC = source.rom(3)
        val snapshotB = target.archiveOf("saves_v2/$romC/battery.sav" to byteArrayOf(9))
        val malformed = snapshotB.copyOf(snapshotB.size / 2)
        target.withoutAccess(pending) {
            for (received in listOf(snapshotB, malformed)) {
                val plan = receive(received)
                assertNotNull(plan.rejection)
                assertTrue(plan.items.isEmpty())
                // Only the snapshot that just arrived is set aside.
                assertArrayEquals(received, File(stagingDir, "rejected.zip").readBytes())
                assertArrayEquals(decided, decisions.readBytes())
                assertEquals(listOf("pending.zip", "rejected.zip", "resolved.txt"), stagingDir.list()!!.sorted())
            }
            val plan = stager.plan()
            assertFalse(plan.isComplete)
            assertNull("what cannot be read cannot be discarded", plan.discardToken)
            assertTrue(stager.applyNonConflicting(null).isEmpty())
        }
        assertArrayEquals(snapshotA, pending.readBytes())
        assertArrayEquals(decided, decisions.readBytes())
        assertEquals(listOf(romA), stager.plan().items.map { it.romSha256 })
        val merged = receive(snapshotB)
        assertNull(merged.rejection)
        assertEquals(setOf(romA, romC), merged.items.map { it.romSha256 }.toSet())
        assertEquals(ApplyResult.APPLIED, replace(romA))
        stager.applyNonConflicting(null)
        assertArrayEquals(source.bytes(4096, 1), live("saves_v2/$romA/battery.sav").readBytes())
        assertArrayEquals(byteArrayOf(9), live("saves_v2/$romC/battery.sav").readBytes())
    }

    @Test fun passingZipErrorOnThePendingSnapshotNeverCostsItsSaves() {
        target.battery(romA, seed = 50)
        receive()
        stager.applyNonConflicting(null) // Leaves romA undecided and records the rest as done.
        val pending = File(stagingDir, "pending.zip")
        val decisions = File(stagingDir, "resolved.txt")
        val (snapshotA, decided) = pending.readBytes() to decisions.readBytes()
        val romC = source.rom(3)
        val snapshotB = target.archiveOf("saves_v2/$romC/battery.sav" to byteArrayOf(9))
        fun assertOnlySetAside(received: ByteArray) {
            assertArrayEquals(snapshotA, pending.readBytes())
            assertArrayEquals(decided, decisions.readBytes())
            assertArrayEquals(received, File(stagingDir, "rejected.zip").readBytes())
            assertEquals(listOf("pending.zip", "rejected.zip", "resolved.txt"), stagingDir.list()!!.sorted())
        }
        val reads = CloudBackupSnapshotCodec.verify(pending).entries.size + 3
        // While it is verified for the merge, then while its undecided entries are copied.
        for (skip in listOf(0, 1, reads - 1, reads, reads + 1)) for (lasting in listOf(false, true)) {
            val plan = target.withZipFault(pending, skip, lasting = lasting) { receive(snapshotB) }
            assertNotNull(plan.rejection)
            assertFalse(plan.isComplete)
            assertOnlySetAside(snapshotB)
        }
        val malformed = snapshotB.copyOf(snapshotB.size / 2)
        assertNotNull(receive(malformed).rejection)
        assertOnlySetAside(malformed)
        val unread = target.withZipFault(pending) { stager.plan() }
        assertFalse(unread.isComplete)
        assertNull(unread.discardToken)
        assertTrue(target.withZipFault(pending) { stager.applyNonConflicting(null) }.isEmpty())
        assertOnlySetAside(malformed)

        val merged = receive(snapshotB)
        assertNull(merged.rejection)
        assertEquals(setOf(romA, romC), merged.items.map { it.romSha256 }.toSet())
        assertEquals(ApplyResult.APPLIED, replace(romA))
        stager.applyNonConflicting(null)
        assertArrayEquals(source.bytes(4096, 1), live("saves_v2/$romA/battery.sav").readBytes())
        assertArrayEquals(byteArrayOf(9), live("saves_v2/$romC/battery.sav").readBytes())
    }

    @Test fun corruptPendingSnapshotIsSetAsideForTheNextOne() {
        val romC = source.rom(3)
        val next = target.archiveOf("saves_v2/$romC/battery.sav" to byteArrayOf(9))
        val good = snapshotBytes()
        val corrupt = listOf(
            byteArrayOf(), "not a zip".toByteArray(), good.copyOf(good.size / 2), good.copyOf(good.size - 1),
            good.copyOf().also { it[200] = (it[200].toInt() xor 1).toByte() }
        )
        for (bytes in corrupt) for (fault in listOf(false, true)) {
            receive()
            val pending = File(stagingDir, "pending.zip").apply { writeBytes(bytes) }
            assertThrows(CloudBackupSnapshotCodec.InvalidSnapshotException::class.java) { CloudBackupSnapshotCodec.verify(pending) }
            val plan = if (fault) target.withZipFault(pending) { receive(next) } else receive(next)
            assertNull(plan.rejection)
            assertEquals(listOf(romC), plan.items.map { it.romSha256 })
            assertArrayEquals(bytes, File(stagingDir, "rejected.zip").readBytes())
            assertArrayEquals(next, pending.readBytes())
            assertTrue(stagingDir.deleteRecursively())
        }
    }

    @Test fun cutOffPendingSnapshotWithAnEndRecordInAnEntryBlocksNothing() {
        val romC = source.rom(3)
        val next = target.archiveOf("saves_v2/$romC/battery.sav" to byteArrayOf(9))
        val path = "saves_v2/$romA/battery.sav"
        val good = target.withEndRecordsInSave { target.archiveOf(path to it) }
        target.battery(romB, seed = 50)
        for (cut in listOf(1, 22, 40)) {
            val bytes = good.copyOf(good.size - cut)
            assertNull(receive(good).rejection)
            val pending = File(stagingDir, "pending.zip").apply { writeBytes(bytes) }

            val plan = stager.plan()
            assertNotNull(plan.rejection)
            assertTrue(plan.isComplete)
            val backup = File(temp.root, "backup.zip").apply { writeBytes(target.cloudBackup()) }
            assertEquals(listOf("saves_v2/$romB/battery.sav"), CloudBackupSnapshotCodec.verify(backup).entries.map { it.relativePath })

            val merged = receive(next)
            assertNull(merged.rejection)
            assertEquals(listOf(romC), merged.items.map { it.romSha256 })
            assertArrayEquals(bytes, File(stagingDir, "rejected.zip").readBytes())
            assertArrayEquals(next, pending.readBytes())

            pending.writeBytes(bytes)
            assertEquals(DiscardResult.DISCARDED, stager.discard(stager.plan().discardToken))
            assertFalse(stagingDir.exists())
        }
    }

    @Test fun nonCanonicalSnapshotIsSetAsideAndEarlierPendingOneSurvives() {
        receive()
        val pending = File(stagingDir, "pending.zip")
        val good = pending.readBytes()
        for ((label, complete) in target.nonCanonicalArchives("saves_v2/${source.rom(3)}/battery.sav")) {
            for (cut in listOf(0, 1, 22, 40)) {
                val bytes = complete.copyOf(complete.size - cut)
                val plan = receive(bytes)
                assertNotNull("$label, $cut", plan.rejection)
                assertTrue("$label, $cut", plan.isComplete)
                assertArrayEquals("$label, $cut", good, pending.readBytes())
                assertArrayEquals("$label, $cut", bytes, File(stagingDir, "rejected.zip").readBytes())
            }
            target.cloudRestore(complete)
            assertEquals(label, CloudBackupStatus.Event.RESTORE_REJECTED, target.status.last(restore = true)?.event)
            assertArrayEquals(label, good, pending.readBytes())
        }
        assertEquals(3, stager.plan().items.size)
    }

    @Test fun cloudBackupIsRefusedWhileStagedSavesCannotBeRead() {
        target.battery(romA, seed = 50)
        receive()
        target.withoutAccess(File(stagingDir, "pending.zip")) {
            assertThrows(IOException::class.java) { target.cloudBackup() }
            assertEquals(CloudBackupStatus.Event.CLOUD_FAILED, target.status.last(restore = false)?.event)
        }
        val next = File(temp.root, "next.zip").apply { writeBytes(target.cloudBackup()) }
        assertTrue(CloudBackupSnapshotCodec.verify(next).entries.any { it.relativePath == "saves_v2/$romB/battery.sav" })
    }

    @Test fun cloudBackupIsRefusedWhenAPassingZipErrorHidesStagedSaves() {
        target.battery(romA, seed = 50)
        receive()
        val pending = File(stagingDir, "pending.zip")
        val before = pending.readBytes()
        val reads = CloudBackupSnapshotCodec.verify(pending).entries.size + 3
        // While it is verified, then while its entries are planned.
        for (skip in listOf(0, reads - 1, reads, reads + 1)) {
            for (lasting in listOf(false, true)) {
                target.withZipFault(pending, skip, lasting = lasting) {
                    assertThrows(IOException::class.java) { target.cloudBackup() }
                }
                assertEquals(CloudBackupStatus.Event.CLOUD_FAILED, target.status.last(restore = false)?.event)
                assertArrayEquals(before, pending.readBytes())
            }
        }
        val next = File(temp.root, "next.zip").apply { writeBytes(target.cloudBackup()) }
        assertTrue(CloudBackupSnapshotCodec.verify(next).entries.any { it.relativePath == "saves_v2/$romB/battery.sav" })
    }

    @Test fun cloudBackupIsRefusedWhileTheZipDirectoryOfStagedSavesIsDamaged() {
        val staged = "saves_v2/$romA/battery.sav"
        target.battery(romB, seed = 50)
        val good = target.archiveOf(staged to target.bytes(4096, 7))
        assertNull(receive(good).rejection)
        val pending = File(stagingDir, "pending.zip")
        for ((directory, zip) in mapOf("built" to good, "reversed" to target.withReversedDirectory(good))) {
            val damaged = target.withDamagedDirectoryLengths(zip)
            assertEquals(3 * 3 * 8, damaged.size)
            fun assertRefused(label: String, bytes: ByteArray) {
                val failure = assertThrows(label, IOException::class.java) { target.cloudBackup() }
                assertFalse(label, failure is CloudBackupSnapshotCodec.InvalidSnapshotException)
                assertEquals(label, CloudBackupStatus.Event.CLOUD_FAILED, target.status.last(restore = false)?.event)
                assertArrayEquals(label, bytes, pending.readBytes())
            }
            for ((label, bytes) in damaged.mapKeys { "$directory, ${it.key}" }) {
                pending.writeBytes(bytes)
                target.withZipFault(pending, lasting = true) {
                    assertFalse(label, stager.plan().isComplete)
                    assertRefused(label, bytes)
                }
            }
            // The case from a review needs no fault.
            val reproduced = damaged.getValue("record 2, comment +1")
            pending.writeBytes(reproduced)
            assertRefused("$directory, no fault", reproduced)
            for ((label, bytes) in target.withLocalSignaturesInDirectory(zip).mapKeys { "$directory, ${it.key}" }) {
                pending.writeBytes(bytes)
                assertFalse(label, stager.plan().isComplete)
                assertRefused(label, bytes)
                target.withZipFault(pending, lasting = true) { assertRefused("$label, fault", bytes) }
            }
        }

        pending.writeBytes(good)
        val next = File(temp.root, "next.zip").apply { writeBytes(target.cloudBackup()) }
        assertTrue(CloudBackupSnapshotCodec.verify(next).entries.any { it.relativePath == staged })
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

    @Test fun quarantinedDeviceFilesNeverEnterACloudBackup() {
        target.battery(romA, seed = 50)
        target.battery(romB, seed = 60)
        target.deviceRestore(1_650_000_000_000, "saves_v2/$romA/battery.sav" to target.bytes(4096, 7))
        assertTrue(live("saves_v2/$romA").deleteRecursively())
        val next = File(temp.root, "next.zip").apply { writeBytes(snapshotBytes(target)) }
        assertEquals(listOf("saves_v2/$romB/battery.sav"), CloudBackupSnapshotCodec.verify(next).entries.map { it.relativePath })
        assertEquals(Classification.SAFE_TO_IMPORT_NEW, stager.plan().of(romA).classification)
    }

    @Test fun transferredStatesNeverBecomeEligibleForAutoResume() {
        val base = "saves_v2/$romA"
        val transferred = arrayOf(
            "$base/battery.sav" to target.bytes(4096, 7), "$base/slot_1.state" to byteArrayOf(1),
            "$base/slot_1.state.no_autoload" to byteArrayOf(1), "$base/slot_2.state" to byteArrayOf(2)
        )
        // Imported next to nothing, after the local save that caused the quarantine is gone.
        target.battery(romA, seed = 50)
        target.deviceRestore(1_650_000_000_000, *transferred)
        assertTrue(live(base).deleteRecursively())
        stager.applyNonConflicting(null)
        assertArrayEquals(byteArrayOf(1), live("$base/slot_1.state").readBytes())
        assertEquals(1_650_000_000_000, live("$base/slot_1.state").lastModified())
        assertTrue(live("$base/slot_1.state.no_autoload").exists())
        assertNull(target.bootState(romA))
        // Imported over a local save.
        assertTrue(live(base).deleteRecursively())
        target.battery(romA, seed = 50)
        target.deviceRestore(1_650_000_000_000, *transferred)
        assertEquals(ApplyResult.APPLIED, replace(romA))
        assertTrue(live("$base/slot_2.state").exists())
        assertNull(target.bootState(romA))
    }
}
