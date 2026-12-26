package com.dualdex.backup

import com.dualdex.backup.CloudBackupStatus.Event
import com.dualdex.emulator.SaveStateManager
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
import java.io.IOException
import java.nio.file.Files

class DualDexBackupPolicyTest {
    @get:Rule val temp = TemporaryFolder()
    private lateinit var tree: BackupTestTree
    private lateinit var policy: DualDexBackupPolicy
    private val mib = 1024L * 1024

    @Before fun setUp() {
        tree = BackupTestTree(temp.newFolder("app"))
        policy = DualDexBackupPolicy(tree.files, tree.prefs)
    }

    /** Runs a cloud backup and returns the one file it streamed, copied before cleanup. */
    private fun cloud(quota: Long = 25 * mib): File {
        val copy = temp.newFile()
        var streamed = 0
        policy.fullBackup(true, false, quota, { error("device transfer in cloud mode") }) { file ->
            streamed++
            assertEquals(tree.snapshot, file)
            assertFalse("transport I/O must not hold the save lock", Thread.holdsLock(SaveStateManager.globalSaveLock))
            file.copyTo(copy, overwrite = true)
        }
        assertEquals(1, streamed)
        assertFalse(tree.snapshot.parentFile!!.exists())
        return copy
    }

    private fun assertCloudRefused(event: Event) {
        val before = tree.digests() - CloudBackupStatus.FILE_NAME
        assertThrows(IOException::class.java) { policy.fullBackup(true, false, 25 * mib, {}, { error("must not stream") }) }
        assertEquals(event, tree.status.last(restore = false)?.event)
        assertEquals(before, tree.digests() - CloudBackupStatus.FILE_NAME)
    }

    private fun paths(archive: File) = CloudBackupSnapshotCodec.verify(archive).entries.map { it.relativePath }

    /** Category totals from the measured Thor data set in docs/ANDROID_BACKUP_POLICY.md. */
    private fun thorTree(): Set<String> {
        val batteries = (1..7).map { tree.battery(tree.rom(it), seed = it, size = 131_072) }
        (1..6).forEach { tree.metadata(tree.rom(it)) }
        repeat(18) { tree.file("saves_v2/${tree.rom(it % 7 + 1)}/slot_${it / 7 + 1}.state", tree.bytes(528_448, it), 1_700_000_000_000 + it) }
        (1..3).forEach { tree.file("saves_v2/${tree.rom(it)}/slot_1.png", tree.bytes(5_718, it)) }
        val recovery = 108_324_370L
        (1..10).forEach { tree.sparse("saves_v2/${tree.rom(it % 7 + 1)}/battery.pre-import-20260101-%06d.sav".format(it), recovery / 31) }
        (1..10).forEach { tree.sparse("saves_v2/${tree.rom(it % 7 + 1)}/slot_$it.state.bak", recovery / 31) }
        (1..5).forEach { tree.sparse("saves/Game_$it.sav.orig.bak", recovery / 31) }
        (1..6).forEach { tree.sparse("saves_fallback/old_$it/battery.sav", recovery / 31) }
        return batteries.map { it.relativeTo(tree.files).path }.toSet()
    }

    @Test fun thorScaleTreeFitsWithoutItsRecoveryCopies() {
        val batteries = thorTree()
        assertTrue(tree.files.walkTopDown().filter { it.isFile }.sumOf { it.length() } > 117_000_000)
        val archive = cloud()
        val packed = paths(archive)
        assertTrue(packed.containsAll(batteries))
        assertEquals(18, packed.count { it.endsWith(".state") })
        assertEquals(7 + 6 + 18, packed.size)
        assertTrue(archive.length() < 20 * mib)
        assertEquals(Event.CLOUD_PREPARED, tree.status.last(restore = false)?.event)
    }

    @Test fun thorScaleBatterySavesAlonePackUnderTwoMebibytes() {
        val batteries = thorTree()
        val archive = cloud(quota = 2 * mib)
        val packed = paths(archive)
        assertTrue(packed.containsAll(batteries))
        assertTrue(archive.length() < 2 * mib * 4 / 5)
        assertEquals(0, packed.count { it.endsWith(".state") })
        assertEquals(Event.CLOUD_PREPARED_PARTIAL, tree.status.last(restore = false)?.event)
        assertEquals(7L, tree.status.last(restore = false)?.counts?.get("ROMS"))
    }

    @Test fun batterySavesOverQuotaAreRefusedAndReported() {
        (1..3).forEach { tree.battery(tree.rom(it), size = 1024 * 1024) }
        assertThrows(IOException::class.java) { policy.fullBackup(true, false, 3 * mib, {}, { error("must not stream") }) }
        val last = tree.status.last(restore = false)!!
        assertEquals(Event.CLOUD_REFUSED_OVER_BUDGET, last.event)
        assertEquals(3L, last.counts["UNPROTECTED_ROMS"])
    }

    @Test fun secretsRomsLogsAndTemporaryFilesNeverEnterTheSnapshot() {
        val rom = tree.rom(1)
        val secret = "SECRET-CANARY-9f2c"
        tree.battery(rom)
        tree.nuzlocke(rom)
        tree.legacyCatalog(rom)
        listOf("dualdex_retroachievements_account.xml", "dualdex_library.xml", "dualdex_settings.xml", "dualdex_cheats.xml")
            .forEach { tree.preference(it, "<string name=\"token\">$secret</string>") }
        listOf(
            "rom_cache/$rom.gba", "frontend_roms/game.gba", "save_staging/x.tmp", "hns-coverage/log.json", "debug.log",
            "saves/Game.sav", "saves_fallback/old/battery.sav", "nuzlocke/$rom.json.tmp", "nuzlocke/notes.txt",
            "saves_v2/$rom/battery.sav.tmp", "saves_v2/$rom/battery.sav.bak", "saves_v2/$rom/undo_load.state",
            "saves_v2/$rom/slot_1.png", "saves_v2/$rom/game.gba", "saves_v2/$rom/token.json"
        ).forEach { tree.file(it, secret.toByteArray()) }
        val archive = cloud()
        assertEquals(
            listOf("saves_v2/$rom/battery.sav", "nuzlocke/$rom.json", QuotaBackupSelection.LEGACY_CATALOG_PATH), paths(archive)
        )
        assertFalse(String(archive.readBytes(), Charsets.ISO_8859_1).contains(secret))

        // A secret inside the one allowlisted preference file keeps that file out.
        tree.preference("dualdex_legacy_catalog.xml", "<string name=\"token\">$secret</string>")
        assertFalse(QuotaBackupSelection.LEGACY_CATALOG_PATH in paths(cloud()))
    }

    @Test fun statesExcludedFromAutoResumeAreNotSent() {
        val rom = tree.rom(1)
        tree.battery(rom)
        tree.file("saves_v2/$rom/slot_1.state", byteArrayOf(1))
        tree.file("saves_v2/$rom/slot_2.state", byteArrayOf(2))
        tree.file("saves_v2/$rom/slot_1.state.no_autoload", byteArrayOf(1))
        assertEquals(listOf("saves_v2/$rom/battery.sav", "saves_v2/$rom/slot_2.state"), paths(cloud()))
    }

    @Test fun damagedMetadataDoesNotBlockItsBatterySave() {
        val rom = tree.rom(1)
        tree.battery(rom)
        tree.file("saves_v2/$rom/metadata.json", "{broken".toByteArray())
        assertEquals(listOf("saves_v2/$rom/battery.sav"), paths(cloud()))
        assertEquals(1L, tree.status.last(restore = false)?.counts?.get("LEFT_OUT"))
    }

    @Test fun statesBehindTheResumeBarrierAreLeftOutAndCounted() {
        val rom = tree.rom(1)
        tree.battery(rom, modified = 1_600_000_000_000)
        tree.file("saves_v2/$rom/slot_1.state", byteArrayOf(1), 1_600_000_200_000)
        tree.file("saves_v2/$rom/resume_barrier", byteArrayOf(1), 1_600_000_400_000)
        tree.file("saves_v2/$rom/slot_2.state", byteArrayOf(2), 1_600_000_500_000)
        assertEquals(listOf("saves_v2/$rom/battery.sav", "saves_v2/$rom/slot_2.state"), paths(cloud()))
        assertEquals(Event.CLOUD_PREPARED_PARTIAL, tree.status.last(restore = false)?.event)
        assertEquals(1L, tree.status.last(restore = false)?.counts?.get("LEFT_OUT"))
    }

    @Test fun emptyBatterySaveIsReportedAsUnprotected() {
        tree.battery(tree.rom(1))
        tree.file("saves_v2/${tree.rom(2)}/battery.sav", ByteArray(0))
        assertEquals(listOf("saves_v2/${tree.rom(1)}/battery.sav"), paths(cloud()))
        val last = tree.status.last(restore = false)!!
        assertEquals(Event.CLOUD_PREPARED_PARTIAL, last.event)
        assertEquals(1L, last.counts["UNPROTECTED_ROMS"])
        assertEquals(1L, last.counts["LEFT_OUT"])
    }

    @Test fun moreBatterySavesThanOneSnapshotHoldsAreRefusedByName() {
        repeat(QuotaBackupSelection.MAX_ENTRIES + 1) { tree.file("saves_v2/%064x/battery.sav".format(it), byteArrayOf(1)) }
        assertCloudRefused(Event.CLOUD_REFUSED_TOO_MANY_FILES)
        assertEquals(QuotaBackupSelection.MAX_ENTRIES + 1L, tree.status.last(restore = false)?.counts?.get("UNPROTECTED_ROMS"))
    }

    @Test fun symlinksInTheSaveTreeAbortCloudBackup() {
        val rom = tree.rom(1)
        val outside = temp.newFolder("outside").apply { File(this, "battery.sav").writeText("x") }
        val saves = File(tree.files, "saves_v2")
        Files.createSymbolicLink(saves.toPath(), outside.toPath())
        assertCloudRefused(Event.CLOUD_FAILED)
        Files.delete(saves.toPath())
        saves.mkdirs()
        Files.createSymbolicLink(File(saves, rom).toPath(), outside.toPath())
        assertCloudRefused(Event.CLOUD_FAILED)
        Files.delete(File(saves, rom).toPath())
        tree.battery(rom)
        for (name in listOf("slot_1.state", "metadata.json")) {
            val link = File(saves, "$rom/$name").toPath()
            Files.createSymbolicLink(link, File(outside, "battery.sav").toPath())
            assertCloudRefused(Event.CLOUD_FAILED)
            Files.delete(link)
        }
        assertEquals(1, paths(cloud()).size)
    }

    @Test fun streamFailurePropagatesWithoutPathsAndCleansUp() {
        tree.battery(tree.rom(1))
        val error = assertThrows(IOException::class.java) {
            policy.fullBackup(true, false, 25 * mib, {}, { throw IOException("/data/secret/${tree.rom(1)}") })
        }
        assertEquals("Cloud snapshot was not backed up", error.message)
        assertNull(error.cause)
        assertFalse(tree.snapshot.parentFile!!.exists())
        assertEquals(Event.CLOUD_FAILED, tree.status.last(restore = false)?.event)
    }

    @Test fun staleTemporarySnapshotsAreRemoved() {
        tree.battery(tree.rom(1))
        tree.file("cloud_backup/snapshot-1.tmp", byteArrayOf(1))
        cloud()
    }

    @Test fun deviceTransferStreamsOnlyThePlatformAllowlist() {
        tree.battery(tree.rom(1))
        for (encrypted in listOf(true, false)) {
            var transfers = 0
            policy.fullBackup(encrypted, true, Long.MAX_VALUE, { transfers++ }, { error("snapshot in device transfer") })
            assertEquals(1, transfers)
            assertEquals(Event.DEVICE_TRANSFER_PREPARED, tree.status.last(restore = false)?.event)
        }
        assertThrows(IOException::class.java) { policy.fullBackup(false, true, 0, { throw IOException("pipe") }, {}) }
        assertEquals(Event.DEVICE_TRANSFER_FAILED, tree.status.last(restore = false)?.event)
    }

    @Test fun unencryptedCloudTransportGetsNothing() {
        tree.battery(tree.rom(1))
        policy.fullBackup(false, false, 25 * mib, { error("transfer") }, { error("snapshot") })
        assertEquals(Event.CLOUD_REFUSED_UNENCRYPTED, tree.status.last(restore = false)?.event)
    }

    @Test fun emptyInstallStreamsNothing() {
        policy.fullBackup(true, false, 25 * mib, { error("transfer") }, { error("snapshot") })
        assertEquals(Event.CLOUD_NOTHING_TO_BACK_UP, tree.status.last(restore = false)?.event)
    }

    @Test fun quotaExceededRecordsOnlyNumbers() {
        tree.battery(tree.rom(1))
        cloud()
        policy.quotaExceeded(30_000_000, 26_214_400)
        assertEquals(
            "rejected by Android: over quota; earlier cloud copy may be lost (bytes=30000000, quota_bytes=26214400)",
            tree.status.diagnosticsSummary()
        )
        val stored = File(tree.files, CloudBackupStatus.FILE_NAME).readText()
        assertFalse(stored, stored.contains(Regex("[0-9a-f]{64}|/|\\.sav|\\.json")))
    }

    // Restore

    private fun restore(path: String, bytes: ByteArray, root: File = tree.files, isDirectory: Boolean = false): Boolean {
        var inPlace = false
        val input = (bytes + byteArrayOf(42)).inputStream()
        val destination = File(root, path)
        policy.restoreFile(input, bytes.size.toLong(), destination, isDirectory) {
            inPlace = true
            input.skip(bytes.size.toLong())
            if (isDirectory) destination.mkdirs() else {
                destination.parentFile!!.mkdirs()
                destination.writeBytes(bytes)
            }
        }
        assertEquals("stream must stay aligned after $path", 42, input.read())
        return inPlace
    }

    @Test fun cloudSnapshotRestoresIntoQuarantineOnly() {
        val donor = BackupTestTree(temp.newFolder("donor"))
        donor.battery(donor.rom(1))
        var bytes = ByteArray(0)
        DualDexBackupPolicy(donor.files, donor.prefs).fullBackup(true, false, 0, {}) { bytes = it.readBytes() }
        assertFalse(restore(QuotaBackupSelection.CLOUD_SNAPSHOT_PATH, bytes))
        policy.restoreFinished()
        assertEquals(setOf(CloudBackupStatus.FILE_NAME, CloudBackupRestoreStager.STAGING_DIR), tree.files.list()!!.toSet())
        assertEquals(Event.RESTORE_PENDING_IMPORT, tree.status.last(restore = true)?.event)
        assertEquals(1L, tree.status.last(restore = true)?.counts?.get("ROMS"))
    }

    @Test fun damagedSnapshotRestoreIsReportedNotThrown() {
        assertFalse(restore(QuotaBackupSelection.CLOUD_SNAPSHOT_PATH, ByteArray(500)))
        policy.restoreFinished()
        assertEquals(Event.RESTORE_REJECTED, tree.status.last(restore = true)?.event)
    }

    @Test fun failedReceiptNeverPromotesASnapshotLeftByAnEarlierRestore() {
        val donor = BackupTestTree(temp.newFolder("donor"))
        donor.battery(donor.rom(1))
        val valid = donor.cloudBackup()
        val oversized = CloudBackupSnapshotCodec.MAX_ARCHIVE_BYTES + 1
        for ((bytes, size) in listOf(valid.copyOf(100) to valid.size.toLong(), ByteArray(oversized.toInt()) to oversized)) {
            tree.file("cloud_restore_staging/incoming.zip", valid) // The app died before onRestoreFinished.
            policy = DualDexBackupPolicy(tree.files, tree.prefs)
            policy.restoreFile(bytes.inputStream(), size, tree.snapshot, false) { error("must be staged") }
            policy.restoreFinished()
            assertEquals(Event.RESTORE_REJECTED, tree.status.last(restore = true)?.event)
            assertTrue(File(tree.files, CloudBackupRestoreStager.STAGING_DIR).list().orEmpty().isEmpty())
        }
    }

    @Test fun transferredFilesThatCouldNotBeKeptAreNotCountedAsKept() {
        val rom = tree.rom(1)
        tree.battery(rom, seed = 9)
        // A directory where the file belongs.
        tree.file("cloud_restore_staging/device_tree/saves_v2/$rom/slot_1.state/x", byteArrayOf(1))
        assertFalse(restore("saves_v2/$rom/battery.sav", byteArrayOf(1)))
        assertFalse(restore("saves_v2/$rom/slot_1.state", byteArrayOf(2)))
        policy.restoreFinished()
        val last = tree.status.last(restore = true)!!
        assertEquals(Event.RESTORE_FILES_INCOMPLETE, last.event)
        assertEquals(1L, last.counts["KEPT_LOCAL"])
        assertEquals(1L, last.counts["NOT_KEPT"])
    }

    @Test fun freshDeviceTransferRestoresInPlace() {
        val rom = tree.rom(1)
        assertTrue(restore("saves_v2", ByteArray(0), isDirectory = true))
        assertTrue(restore("saves_v2/$rom", ByteArray(0), isDirectory = true))
        for (name in listOf("battery.sav", "battery.sav.bak", "slot_1.state")) assertTrue(restore("saves_v2/$rom/$name", byteArrayOf(1)))
        assertTrue(restore("saves/Old.sav", byteArrayOf(1)))
        assertTrue(restore("dualdex_legacy_catalog.xml", byteArrayOf(1), root = tree.prefs))
        policy.restoreFinished()
        assertEquals(5L, tree.status.last(restore = true)?.counts?.get("FILES"))
        assertFalse(File(tree.files, CloudBackupRestoreStager.STAGING_DIR).exists())
    }

    @Test fun deviceTransferNeverMixesIntoARomThatAlreadyHasSaves() {
        val rom = tree.rom(1)
        val local = tree.battery(rom, seed = 9).readBytes()
        val localLegacy = tree.file("saves/Old.sav", byteArrayOf(5)).readBytes()
        assertFalse(restore("saves_v2/$rom/battery.sav", byteArrayOf(1)))
        assertFalse(restore("saves_v2/$rom/auto_resume.state", byteArrayOf(2)))
        assertFalse(restore("saves/Old.sav", byteArrayOf(3)))
        assertTrue(restore("saves_v2/${tree.rom(2)}/battery.sav", byteArrayOf(4)))
        policy.restoreFinished()
        assertArrayEquals(local, File(tree.files, "saves_v2/$rom/battery.sav").readBytes())
        assertArrayEquals(localLegacy, File(tree.files, "saves/Old.sav").readBytes())
        assertFalse(File(tree.files, "saves_v2/$rom/auto_resume.state").exists())
        val kept = File(tree.files, "${CloudBackupRestoreStager.STAGING_DIR}/device_tree/saves_v2/$rom/battery.sav")
        assertArrayEquals(byteArrayOf(1), kept.readBytes())
        assertEquals(3L, tree.status.last(restore = true)?.counts?.get("KEPT_LOCAL"))
    }

    private fun quarantined(path: String) = File(tree.files, "${CloudBackupRestoreStager.STAGING_DIR}/device_tree/$path")

    @Test fun transferredLeftoverPartFileAndItsNeighborAreBothKept() {
        val rom = tree.rom(1)
        tree.battery(rom, seed = 9)
        assertFalse(restore("saves_v2/$rom/battery.sav.part", byteArrayOf(1)))
        assertFalse(restore("saves_v2/$rom/battery.sav", byteArrayOf(2)))
        policy.restoreFinished()
        assertArrayEquals(byteArrayOf(1), quarantined("saves_v2/$rom/battery.sav.part").readBytes())
        assertArrayEquals(byteArrayOf(2), quarantined("saves_v2/$rom/battery.sav").readBytes())
        assertEquals(2L, tree.status.last(restore = true)?.counts?.get("KEPT_LOCAL"))
    }

    @Test fun secondTransferOfTheSameFileNeverOverwritesTheFirst() {
        val rom = tree.rom(1)
        tree.battery(rom, seed = 9)
        repeat(2) {
            assertFalse(restore("saves_v2/$rom/battery.sav", byteArrayOf(it.toByte())))
            policy.restoreFinished()
        }
        // The newest one can be imported; the one before it stays as evidence until discarded.
        assertArrayEquals(byteArrayOf(1), quarantined("saves_v2/$rom/battery.sav").readBytes())
        val older = quarantined("saves_v2/$rom").listFiles()!!.single { it.name != "battery.sav" }
        assertArrayEquals(byteArrayOf(0), older.readBytes())
        assertEquals(1, CloudBackupRestoreStager(tree.files).plan().unusableFiles)
    }

    @Test fun reusedInstanceStartsEverySessionFresh() {
        val rom = tree.rom(1)
        assertTrue(restore("saves_v2/$rom/battery.sav", byteArrayOf(1)))
        policy.restoreFinished()
        assertEquals(1L, tree.status.last(restore = true)?.counts?.get("FILES"))
        val local = tree.battery(rom, seed = 9).readBytes()
        assertFalse(restore("saves_v2/$rom/battery.sav", byteArrayOf(2)))
        policy.restoreFinished()
        assertArrayEquals(local, File(tree.files, "saves_v2/$rom/battery.sav").readBytes())
        val counts = tree.status.last(restore = true)!!.counts
        assertEquals(0L to 1L, counts["FILES"] to counts["KEPT_LOCAL"])
        // A session with a refused snapshot must not make the next one look refused.
        assertFalse(restore(QuotaBackupSelection.CLOUD_SNAPSHOT_PATH, ByteArray(500)))
        policy.restoreFinished()
        assertEquals(Event.RESTORE_REJECTED, tree.status.last(restore = true)?.event)
        assertTrue(restore("saves/Old.sav", byteArrayOf(1)))
        policy.restoreFinished()
        assertEquals(Event.RESTORE_FILES_WRITTEN, tree.status.last(restore = true)?.event)
    }

    @Test fun appRootThatIsItselfALinkIsRefused() {
        val real = temp.newFolder("elsewhere", "files")
        val linked = File(temp.newFolder("app2"), "files")
        Files.createSymbolicLink(linked.toPath(), real.toPath())
        policy = DualDexBackupPolicy(linked, tree.prefs)
        for (root in listOf(linked, real.canonicalFile)) {
            assertFalse(restore("saves/Old.sav", byteArrayOf(1), root = root))
            assertFalse(restore(QuotaBackupSelection.CLOUD_SNAPSHOT_PATH, ByteArray(500), root = root))
        }
        policy.restoreFinished()
        assertTrue(real.list()!!.isEmpty())
    }

    @Test fun metadataWithoutAnySaveIsBackedUp() {
        val rom = tree.rom(1)
        tree.metadata(rom)
        assertEquals(listOf("saves_v2/$rom/metadata.json"), paths(cloud()))
        assertEquals(Event.CLOUD_PREPARED, tree.status.last(restore = false)?.event)
        assertEquals(1L, tree.status.last(restore = false)?.counts?.get("FILES"))
        // A damaged one is counted as left out, not ignored.
        tree.battery(tree.rom(2))
        tree.file("saves_v2/$rom/metadata.json", "{broken".toByteArray())
        assertEquals(listOf("saves_v2/${tree.rom(2)}/battery.sav"), paths(cloud()))
        assertEquals(1L, tree.status.last(restore = false)?.counts?.get("LEFT_OUT"))
    }

    @Test fun unknownEscapingAndSymlinkedDestinationsAreDiscarded() {
        val outside = temp.newFolder("outside")
        assertFalse(restore("rom_cache/game.gba", byteArrayOf(1)))
        assertFalse(restore("saves/../rom_cache/game.gba", byteArrayOf(1)))
        assertFalse(restore("../evil", byteArrayOf(1)))
        assertFalse(restore("dualdex_library.xml", byteArrayOf(1), root = tree.prefs))
        assertFalse(restore("battery.sav", byteArrayOf(1), root = outside))
        Files.createSymbolicLink(File(tree.files, "saves_v2").toPath(), outside.toPath())
        assertFalse(restore("saves_v2/${tree.rom(1)}/battery.sav", byteArrayOf(1)))
        policy.restoreFinished()
        assertNull(tree.status.last(restore = true))
        assertTrue(outside.list()!!.isEmpty())
        assertEquals(listOf("saves_v2"), tree.files.list()!!.toList())
    }

    @Test fun canonicalizedAppRootIsRecognized() {
        // Android resolves /data/user/0 to /data/data before calling the agent.
        val alias = File(temp.root, "alias")
        Files.createSymbolicLink(alias.toPath(), tree.files.parentFile!!.toPath())
        policy = DualDexBackupPolicy(File(alias, "files"), File(alias, "shared_prefs"))
        assertTrue(restore("saves/Old.sav", byteArrayOf(1)))
        assertTrue(restore("saves/Older.sav", byteArrayOf(1), root = File(alias, "files")))
    }
}
