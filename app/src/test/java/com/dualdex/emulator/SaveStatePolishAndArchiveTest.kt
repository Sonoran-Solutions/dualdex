package com.dualdex.emulator

import com.dualdex.emulator.RomDurableResumeTest.FakeSharedPreferences
import com.dualdex.emulator.storage.AtomicSaveFile
import com.dualdex.emulator.storage.BatterySaveFormat
import com.dualdex.emulator.storage.LegacySaveCatalog
import com.dualdex.emulator.storage.SaveStateFiles
import com.dualdex.emulator.storage.UnifiedSaveArchive
import com.dualdex.emulator.storage.UnifiedSaveArchive.Contents
import com.dualdex.emulator.storage.UnifiedSaveArchive.ReadResult
import com.dualdex.settings.SettingsManager
import com.dualdex.settings.StorageSchemaMigration
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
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
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class SaveStatePolishAndArchiveTest {
    @get:Rule val tmp = TemporaryFolder()
    private val rom = RomIdentity.create(ROM_SHA, "FireRed")
    private val key = rom.storageKey
    private lateinit var root: File
    private lateinit var romDir: File
    private lateinit var thumbs: SaveStateThumbnailStore

    @Before
    fun setUp() {
        root = tmp.newFolder("saves_v2")
        romDir = File(root, key).apply { mkdirs() }
        thumbs = SaveStateThumbnailStore(root)
    }

    @After
    fun tearDown() {
        AtomicSaveFile.syncHook = null
        AtomicSaveFile.backupHook = null
        AtomicSaveFile.atomicMoveHook = null
    }

    // ---- Thumbnails ----

    private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3)
    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 9)

    @Test
    fun thumbnailRoundTripReplacesAndLeavesNoTempFiles() {
        assertNull(thumbs.read(key, 1))
        assertTrue(thumbs.write(key, 1, png))
        assertArrayEquals(png, thumbs.read(key, 1))
        assertTrue(thumbs.write(key, 1, jpeg))
        assertArrayEquals(jpeg, thumbs.read(key, 1))
        assertEquals(listOf("slot_1.png"), romDir.list()!!.toList())
    }

    @Test
    fun thumbnailKeysAndSlotsCannotLeaveTheSavesFolder() {
        File(tmp.root, "slot_1.png").writeBytes(png)
        assertNotEquals("the key must contain letters for the uppercase case to test anything", key, key.uppercase())
        for (bad in listOf("", ".", "..", "../", "$key/..", "../saves_v2/$key", key.uppercase(), key.dropLast(1), "$key\n")) {
            assertNull(bad, thumbs.read(bad, 1))
            assertFalse(bad, thumbs.write(bad, 1, png))
            thumbs.delete(bad, 1)
        }
        for (slot in listOf(-1, 0, SaveStateFiles.SLOT_COUNT + 1)) assertFalse(thumbs.write(key, slot, png))
        assertTrue(File(tmp.root, "slot_1.png").exists())
        assertEquals(0, romDir.list()!!.size)
    }

    @Test
    fun thumbnailSymlinksAreNeverFollowed() {
        val outside = tmp.newFile("outside.png").apply { writeBytes(png) }
        Files.createSymbolicLink(File(romDir, "slot_1.png").toPath(), outside.toPath())
        assertNull(thumbs.read(key, 1))
        assertFalse(thumbs.write(key, 1, jpeg))
        assertArrayEquals(png, outside.readBytes())

        val linkedKey = "b".repeat(64)
        val outsideDir = tmp.newFolder("elsewhere").apply { File(this, "slot_2.png").writeBytes(png) }
        Files.createSymbolicLink(File(root, linkedKey).toPath(), outsideDir.toPath())
        assertNull(thumbs.read(linkedKey, 2))
        assertFalse(thumbs.write(linkedKey, 2, jpeg))
        thumbs.delete(linkedKey, 2)
        assertArrayEquals(png, File(outsideDir, "slot_2.png").readBytes())
    }

    @Test
    fun oversizedOrNonImageThumbnailsAreRefusedOnBothSides() {
        val tooBig = png + ByteArray(SaveStateThumbnailStore.MAX_BYTES)
        assertFalse(thumbs.write(key, 1, tooBig))
        assertFalse(thumbs.write(key, 1, "not an image".toByteArray()))
        assertFalse(thumbs.write(key, 1, ByteArray(0)))
        File(romDir, "slot_1.png").writeBytes(tooBig)
        File(romDir, "slot_2.png").writeBytes("not an image".toByteArray())
        assertNull(thumbs.read(key, 1))
        assertNull(thumbs.read(key, 2))
    }

    @Test
    fun orphanCleanupFollowsSlotDeletionButKeepsRecoverableSlots() {
        for (slot in 1..3) assertTrue(thumbs.write(key, slot, png))
        File(romDir, "slot_1.png.bak").writeBytes(png)
        File(romDir, "slot_2.state").writeBytes(byteArrayOf(1))
        File(romDir, "slot_3.state.bak").writeBytes(byteArrayOf(1))
        thumbs.deleteOrphans(key)
        assertEquals(
            setOf("slot_2.png", "slot_2.state", "slot_3.png", "slot_3.state.bak"),
            romDir.list()!!.toSet()
        )
    }

    @Test
    fun savingASlotReplacesItsThumbnailOrRemovesTheOldOne() {
        var frame: () -> ByteArray? = { png }
        val base = tmp.newFolder()
        val saves = SaveStateManager(
            customBaseDir = base, coreBridge = RomSaveIntegrityTest.TestCoreBridge(), customFrameCapture = { frame() }
        )
        saves.setActiveGame(rom)
        val store = SaveStateThumbnailStore(saves.canonicalBaseDirPath())
        val failures = listOf<() -> ByteArray?>({ null }, { throw IOException("no frame") }, { "not an image".toByteArray() })
        for (failure in failures) {
            frame = { png }
            assertTrue(saves.saveSlot(rom, 1))
            assertTrue(saves.saveSlot(rom, 2))
            assertArrayEquals(png, store.read(key, 1))
            frame = failure
            assertTrue("the save itself still succeeds", saves.saveSlot(rom, 1))
            assertNull("the old picture shows another state", store.read(key, 1))
            assertFalse(saves.canonicalFilePath(rom, "slot_1.png").exists())
            assertArrayEquals("other slots keep theirs", png, store.read(key, 2))
        }
    }

    @Test
    fun aFailedSaveKeepsTheThumbnailOfTheStateStillInTheSlot() {
        val bridge = RomSaveIntegrityTest.TestCoreBridge()
        val saves = SaveStateManager(customBaseDir = tmp.newFolder(), coreBridge = bridge, customFrameCapture = { png })
        saves.setActiveGame(rom)
        assertTrue(saves.saveSlot(rom, 1))
        bridge.saveStateResult = false
        AtomicSaveFile.syncHook = { throw IOException("disk full") }
        assertFalse(saves.saveSlot(rom, 1))
        assertArrayEquals(png, SaveStateThumbnailStore(saves.canonicalBaseDirPath()).read(key, 1))
    }

    // ---- Undo and Hardcore ----

    private fun managerWithLoadedSlot(): SaveStateManager {
        val saves = SaveStateManager(customBaseDir = tmp.newFolder(), coreBridge = RomSaveIntegrityTest.TestCoreBridge())
        saves.setActiveGame(rom)
        assertTrue(saves.quickSave(rom))
        assertTrue(saves.quickLoad(rom))
        return saves
    }

    private fun SaveStateManager.setHardcore(active: Boolean) =
        coreCoordinator.executeExclusive { coreCoordinator.setRaHardcoreLocked(active) }

    @Test
    fun undoRestoresTheStateFromBeforeAQuickLoad() {
        val saves = managerWithLoadedSlot()
        val undo = SaveStateUndoManager(saves)
        assertTrue(undo.isAvailable(rom))
        assertTrue(undo.undoLastLoad(rom).success)
        assertFalse(undo.isAvailable(RomIdentity.create("b".repeat(64), "Other")))
    }

    @Test
    fun hardcoreDisablesUndoAndErasesTheSnapshotForGood() {
        val saves = managerWithLoadedSlot()
        val undo = SaveStateUndoManager(saves)
        val dir = saves.canonicalRomDirPath(rom)
        for (name in listOf("undo_load.state.bak", "undo_load.state.bak.mtime", "undo_load.state.no_autoload")) {
            File(dir, name).writeText("x")
        }
        val staged = saves.getStagingFile(rom, SaveStateFiles.UNDO_LOAD).apply { writeText("x") }
        val unrelated = listOf(
            File(dir, "undo_load.state.keep"), File(dir, "undo_load"),
            File(staged.parentFile, "${staged.name}.keep"), saves.getStagingFile(rom, SaveStateFiles.QUICK_SAVE)
        ).onEach { it.writeText("x") }

        saves.setHardcore(true)
        val refused = undo.undoLastLoad(rom)
        assertFalse(refused.success)
        assertTrue(refused.userMessage.orEmpty(), refused.userMessage.orEmpty().contains("Hardcore"))
        assertFalse(undo.isAvailable(rom))
        assertEquals(
            setOf("undo_load", "undo_load.state.keep"), dir.list()!!.filter { it.startsWith("undo_load") }.toSet()
        )
        assertFalse(staged.exists())
        for (file in unrelated) assertTrue(file.name, file.exists())
        assertTrue("other states stay", File(dir, SaveStateFiles.QUICK_SAVE).exists())

        saves.setHardcore(false)
        assertFalse("turning Hardcore off does not bring it back", undo.isAvailable(rom))
    }

    @Test
    fun hardcoreEndsUndoEvenWhenNothingAsksAboutItMeanwhile() {
        val saves = managerWithLoadedSlot()
        val snapshot = saves.canonicalFilePath(rom, SaveStateFiles.UNDO_LOAD)
        assertTrue(snapshot.exists())
        saves.setHardcore(true)
        saves.setHardcore(false)
        // No undo manager, screen or query existed until here.
        assertFalse(snapshot.exists())
        assertFalse(saves.hasUndoLoad(rom))
        assertFalse(saves.undoLoad(rom))
        assertFalse(SaveStateUndoManager(saves).isAvailable(rom))

        assertTrue("a load after Hardcore can be undone again", saves.quickLoad(rom))
        assertTrue(SaveStateUndoManager(saves).isAvailable(rom))
    }

    @Test
    fun loadingARomStraightIntoHardcoreEndsUndo() {
        val saves = managerWithLoadedSlot()
        val snapshot = saves.canonicalFilePath(rom, SaveStateFiles.UNDO_LOAD)
        val core = saves.coreCoordinator
        core.armRaHardcore(true)
        assertTrue(core.loadVerifiedRom("rom.gba", rom.copy(md5 = "0123456789abcdef".repeat(2))))
        assertTrue(core.raHardcorePolicy.isHardcoreActive)
        assertFalse(snapshot.exists())
        saves.setHardcore(false)
        assertFalse(saves.hasUndoLoad(rom))
    }

    @Test
    fun hardcoreIsNoticedOnAReplacedCoordinator() {
        val saves = managerWithLoadedSlot()
        val replacement = LibretroCoreCoordinator(RomSaveIntegrityTest.TestCoreBridge())
        saves.coreCoordinator = replacement
        assertTrue(saves.quickLoad(rom))
        assertTrue(saves.hasUndoLoad(rom))
        saves.setHardcore(true)
        saves.setHardcore(false)
        assertFalse(saves.hasUndoLoad(rom))
    }

    @Test
    fun hardcoreLeavesNewerSchemaFilesAloneButStillRefuses() {
        val newer = FakeSharedPreferences().apply {
            edit().putInt(StorageSchemaMigration.KEY_STORAGE_SCHEMA_VERSION, 99).apply()
        }
        val saves = SaveStateManager(
            customBaseDir = tmp.newFolder(), coreBridge = RomSaveIntegrityTest.TestCoreBridge(),
            customSettingsManager = SettingsManager(newer)
        )
        saves.setActiveGame(rom)
        val snapshot = saves.getCanonicalFile(rom, SaveStateFiles.UNDO_LOAD).apply { writeText("x") }
        saves.setHardcore(true)
        assertFalse(SaveStateUndoManager(saves).isAvailable(rom))
        assertTrue(snapshot.exists())
    }

    // ---- Save archive ----

    private val sav = ByteArray(128 * 1024) { (it * 31).toByte() }
    private val rtc = ByteArray(48) { it.toByte() }

    private fun archive(rtc: ByteArray? = this.rtc): ByteArray = ByteArrayOutputStream().also {
        UnifiedSaveArchive.write(it, Contents(ROM_SHA, 1_791_639_902_000L, sav, rtc))
    }.toByteArray()

    private fun entries(zip: ByteArray): LinkedHashMap<String, ByteArray> = LinkedHashMap<String, ByteArray>().also { out ->
        ZipInputStream(zip.inputStream()).use { z ->
            while (true) { val e = z.nextEntry ?: break; out[e.name] = z.readBytes() }
        }
    }

    private fun zip(files: Map<String, ByteArray>): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { z -> files.forEach { (n, b) -> z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() } }
    }.toByteArray()

    private fun assertRejected(zip: ByteArray, reason: String) {
        val result = UnifiedSaveArchive.read(zip.inputStream())
        assertTrue("accepted, expected: $reason", result is ReadResult.Rejected)
        val actual = (result as ReadResult.Rejected).reason
        assertTrue(actual, actual.contains(reason))
    }

    /** Rewrites every entry through a plain ZIP writer after [change]. */
    private fun rewritten(change: LinkedHashMap<String, ByteArray>.() -> Unit) = zip(entries(archive()).apply(change))

    private fun manifestWith(change: JSONObject.() -> Unit) = rewritten {
        val json = JSONObject(String(getValue("manifest.json"))).apply(change)
        put("manifest.json", json.toString().toByteArray())
    }

    @Test
    fun archiveRoundTripsWithAndWithoutClock() {
        for (clock in listOf(rtc, null)) {
            val zip = archive(clock)
            assertEquals(
                listOfNotNull("battery.sav", "battery.rtc".takeIf { clock != null }, "manifest.json"),
                entries(zip).keys.toList()
            )
            val contents = (UnifiedSaveArchive.read(zip.inputStream()) as ReadResult.Valid).contents
            assertEquals(ROM_SHA, contents.romSha256)
            assertEquals(1_791_639_902_000L, contents.exportedAtMs)
            assertArrayEquals(sav, contents.batterySav)
            assertArrayEquals(clock, contents.rtc)
        }
    }

    @Test
    fun archiveSurvivesAPlainRewrite() {
        assertTrue(UnifiedSaveArchive.read(rewritten { }.inputStream()) is ReadResult.Valid)
    }

    @Test
    fun zipSlipAndUnexpectedNamesAreRejected() {
        for (name in listOf("../battery.sav", "/battery.sav", "a/battery.sav", "..\\battery.sav", "battery.sav/", "extra.txt", "BATTERY.SAV")) {
            assertRejected(rewritten { put(name, remove("battery.rtc")!!) }, "unexpected files")
        }
        assertRejected(rewritten { put("extra.txt", ByteArray(1)) }, "unexpected files")
    }

    @Test
    fun symlinkEntriesAreRejected() {
        val zip = archive()
        val entry = centralEntry(zip, "battery.sav")
        zip[entry + 41] = 0xA1.toByte() // S_IFLNK in the high byte of the Unix mode
        assertRejected(zip, "link")
    }

    @Test
    fun oversizedEntriesAndZipBombsAreRejected() {
        assertRejected(rewritten { put("battery.rtc", ByteArray(UnifiedSaveArchive.MAX_RTC_BYTES + 1)) }, "too large")
        val bomb = rewritten { put("battery.sav", ByteArray(64 * 1024 * 1024)) }
        assertTrue("the bomb itself is small", bomb.size < 256 * 1024)
        assertRejected(bomb, "too large")

        // The same bomb with a directory that lies about its size is stopped while inflating.
        val entry = centralEntry(bomb, "battery.sav")
        for (i in 0 until 4) bomb[entry + 24 + i] = 0
        assertRejected(bomb, "too large")
    }

    @Test
    fun oversizedInputIsNotReadToTheEnd() {
        val endless = object : java.io.InputStream() {
            var served = 0L
            override fun read(): Int { served++; return 0 }
            override fun read(b: ByteArray, off: Int, len: Int): Int { served += len; return len }
        }
        assertTrue(UnifiedSaveArchive.read(endless) is ReadResult.Rejected)
        assertTrue(endless.served < 16L * 1024 * 1024)
    }

    @Test
    fun tamperedDataFailsItsChecksum() {
        assertRejected(rewritten { put("battery.sav", sav.copyOf().also { it[100] = (it[100] + 1).toByte() }) }, "checksum")
        assertRejected(rewritten { put("battery.rtc", rtc.copyOf().also { it[0] = 99 }) }, "checksum")
        assertRejected(rewritten { put("battery.sav", sav.copyOf(sav.size - 1)) }, "checksum")
    }

    @Test
    fun manifestMustDescribeExactlyTheFilesPresent() {
        assertRejected(rewritten { remove("manifest.json") }, "no manifest")
        assertRejected(rewritten { remove("battery.rtc") }, "do not match its manifest")
        assertRejected(manifestWith { getJSONArray("files").remove(1) }, "do not match its manifest")
        assertRejected(manifestWith { put("format", "something-else") }, "not a DualDex")
        assertRejected(manifestWith { put("version", 2) }, "different version")
        assertRejected(manifestWith { put("romSha256", "../../x") }, "damaged")
        assertRejected(manifestWith { remove("files") }, "damaged")
        assertRejected(rewritten { put("manifest.json", "{".toByteArray()) }, "damaged")
    }

    @Test
    fun truncatedOrPaddedArchivesAreRejected() {
        val zip = archive()
        for (cut in listOf(0, 1, 21, 22, zip.size / 2, zip.size - 1)) {
            assertTrue("cut $cut", UnifiedSaveArchive.read(zip.copyOf(cut).inputStream()) is ReadResult.Rejected)
        }
        assertTrue(UnifiedSaveArchive.read((zip + ByteArray(1)).inputStream()) is ReadResult.Rejected)
    }

    @Test
    fun emptyClockEntriesAreRejected() {
        val empty = ByteArray(0)
        val emptySha = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
        val zip = rewritten {
            put("battery.rtc", empty)
            val json = JSONObject(String(getValue("manifest.json")))
            json.getJSONArray("files").getJSONObject(1).put("sizeBytes", 0).put("sha256", emptySha)
            put("manifest.json", json.toString().toByteArray())
        }
        assertRejected(zip, "clock data is empty")
    }

    // ---- Save archive through the save manager ----

    /**
     * A core whose `.sav` is SRAM followed by its clock. Loading mirrors `libretro_rtc_load_save_file()`:
     * the same sizes are accepted, and the clock is zeroed before whatever footer there is is copied in.
     */
    private class CartBridge(sramBytes: Int, private val rtcBytes: Int) : LibretroCoreBridge {
        var sram = ByteArray(sramBytes) { 0x11 }
        var clock = ByteArray(rtcBytes) { 0x22 }
        var resets = 0
        var refuseCandidate = false
        var loads = 0

        override fun getSaveRamSize(): Long = sram.size.toLong()
        override fun getRtcSize(): Long = rtcBytes.toLong()
        override fun flushSaveRam(savePath: String): Boolean { File(savePath).writeBytes(sram + clock); return true }
        override fun loadSaveRam(savePath: String): Boolean {
            if (refuseCandidate && "__import_candidate" in savePath) return false
            val bytes = File(savePath).readBytes()
            if (bytes.size.toLong() !in BatterySaveFormat(sram.size.toLong(), rtcBytes.toLong()).acceptedBytes) return false
            loads++
            clock = bytes.copyOfRange(sram.size, bytes.size).copyOf(rtcBytes)
            sram = bytes.copyOf(sram.size)
            return true
        }
        override fun saveState(statePath: String): Boolean { File(statePath).writeBytes(ByteArray(262144)); return true }
        override fun resetCore() { resets++ }
    }

    /** A state of the size [CartBridge] reports. */
    private val validState = ByteArray(RomDurableResumeTest.STATE_SIZE_256K) { 9 }
    private val gbSram = ByteArray(32 * 1024) { (it * 7).toByte() }
    private val otherSram = ByteArray(32 * 1024) { (it * 13 + 1).toByte() }
    private val otherClock = ByteArray(48) { (100 + it).toByte() }

    private fun manager(bridge: LibretroCoreBridge) =
        SaveStateManager(customBaseDir = tmp.newFolder(), coreBridge = bridge).apply { setActiveGame(rom) }

    private fun SaveStateManager.battery() = canonicalFilePath(rom, SaveStateFiles.BATTERY)

    private fun SaveStateManager.exported(): Contents {
        val out = ByteArrayOutputStream()
        assertTrue(exportSaveArchive(rom) { out }.success)
        return (UnifiedSaveArchive.read(out.toByteArray().inputStream()) as ReadResult.Valid).contents
    }

    private fun gbArchive(sram: ByteArray = gbSram, rtc: ByteArray? = this.rtc, sha: String = ROM_SHA) = Contents(sha, 1L, sram, rtc)

    /** A clock cartridge that is running [otherSram] and [otherClock], stored, with a resume state. */
    private fun clockGame(): Pair<SaveStateManager, CartBridge> {
        val bridge = CartBridge(32 * 1024, 48).apply { sram = otherSram; clock = otherClock }
        val saves = manager(bridge)
        assertTrue(saves.flushBatterySave(rom) is com.dualdex.emulator.storage.SaveWriteResult.Success)
        saves.getCanonicalFile(rom, SaveStateFiles.AUTO_RESUME).writeText("resume")
        return saves to bridge
    }

    private fun assertUntouched(saves: SaveStateManager, bridge: CartBridge) {
        assertArrayEquals("live SRAM", otherSram, bridge.sram)
        assertArrayEquals("live clock", otherClock, bridge.clock)
        assertArrayEquals("stored save", otherSram + otherClock, saves.battery().readBytes())
        assertEquals("no reset", 0, bridge.resets)
        assertTrue("resume state kept", saves.canonicalFilePath(rom, SaveStateFiles.AUTO_RESUME).exists())
        assertFalse(saves.canonicalFilePath(rom, SaveStateFiles.RESUME_BARRIER).exists())
        assertEquals(
            "no temp files", emptyList<String>(),
            saves.battery().parentFile!!.parentFile!!.parentFile!!.walkTopDown()
                .filter { it.isFile && !Files.isSymbolicLink(it.toPath()) && (it.name.endsWith(".tmp") || "__import_" in it.name) }
                .map { it.name }.toList()
        )
    }

    @Test
    fun sramAndClockSurviveExportAndImportByteForByte() {
        val source = CartBridge(32 * 1024, 48).apply { sram = gbSram; clock = rtc }
        val contents = manager(source).exported()
        assertArrayEquals(gbSram, contents.batterySav)
        assertArrayEquals(rtc, contents.rtc)

        val (saves, bridge) = clockGame()
        assertTrue(saves.importSaveArchive(rom, contents).success)
        assertArrayEquals(gbSram, bridge.sram)
        assertArrayEquals(rtc, bridge.clock)
        assertEquals(1, bridge.resets)
        assertArrayEquals("one file holds both", gbSram + rtc, saves.battery().readBytes())
        assertFalse(saves.canonicalFilePath(rom, UnifiedSaveArchive.RTC).exists())
        assertFalse(saves.canonicalFilePath(rom, SaveStateFiles.AUTO_RESUME).exists())
        assertArrayEquals("previous save", otherSram + otherClock, File(saves.battery().path + ".bak").readBytes())
        assertTrue(saves.loadBatterySave(rom))
        assertArrayEquals(rtc, bridge.clock)
    }

    @Test
    fun saveWithoutClockImportsIntoAClockGameAndResetsItsClock() {
        val noClock = ByteArray(48)
        val (saves, bridge) = clockGame()
        assertTrue(saves.importSaveArchive(rom, gbArchive(rtc = null)).success)
        assertArrayEquals(gbSram, bridge.sram)
        assertArrayEquals("the replaced save's clock must not leak into the imported one", noClock, bridge.clock)
        assertArrayEquals(gbSram, saves.battery().readBytes())
        assertArrayEquals("previous save", otherSram + otherClock, File(saves.battery().path + ".bak").readBytes())

        // The same after a reload, whatever clock the core had, and the next flush stores it.
        bridge.clock = otherClock
        assertTrue(saves.loadBatterySave(rom))
        assertArrayEquals(gbSram, bridge.sram)
        assertArrayEquals(noClock, bridge.clock)
        assertTrue(saves.flushBatterySave(rom) is com.dualdex.emulator.storage.SaveWriteResult.Success)
        assertArrayEquals(gbSram + noClock, saves.battery().readBytes())
    }

    @Test
    fun aShortClockFooterIsPaddedLikeTheNativeCore() {
        val (saves, bridge) = clockGame()
        assertTrue(saves.importSaveArchive(rom, gbArchive(rtc = rtc.copyOf(44))).success)
        assertArrayEquals(rtc.copyOf(44) + ByteArray(4), bridge.clock)
    }

    @Test
    fun gamesWithoutAClockExportNone() {
        val bridge = CartBridge(128 * 1024, 0).apply { sram = sav }
        val contents = manager(bridge).exported()
        assertArrayEquals(sav, contents.batterySav)
        assertNull(contents.rtc)
        val target = CartBridge(128 * 1024, 0)
        val saves = manager(target)
        assertTrue(saves.importSaveArchive(rom, contents).success)
        assertArrayEquals(sav, target.sram)
        assertArrayEquals(sav, saves.battery().readBytes())
    }

    @Test
    fun dsSavesLargerThanTheGbaLimitRoundTripThroughBothImportPaths() {
        val bridge = CartBridge(1024 * 1024, 0)
        val saves = manager(bridge)
        assertTrue(saves.coreCoordinator.loadRom("game.nds"))
        val original = bridge.sram.copyOf()
        val archive = saves.exported()
        val replacement = ByteArray(original.size) { 0x37 }
        assertTrue(saves.importBatterySave(rom, replacement.inputStream()))
        assertArrayEquals(replacement, bridge.sram)
        assertTrue(saves.importSaveArchive(rom, archive).success)
        assertArrayEquals(original, bridge.sram)
        assertArrayEquals(original, saves.battery().readBytes())
    }

    @Test
    fun aFailedImportRestoresSramClockAndStoredSave() {
        val failures = mapOf<String, (CartBridge) -> Unit>(
            "core refuses the candidate" to { it.refuseCandidate = true },
            "disk write fails" to { AtomicSaveFile.syncHook = { throw IOException("disk full") } },
            // The pre-import copy is a new file, so only the commit itself rotates a backup.
            "backup rotation fails" to { AtomicSaveFile.backupHook = { _, _ -> false } },
            "backup rotation throws" to { AtomicSaveFile.backupHook = { _, _ -> throw IllegalStateException("boom") } }
        )
        for ((name, fail) in failures) {
            val (saves, bridge) = clockGame()
            fail(bridge)
            val outcome = saves.importSaveArchive(rom, gbArchive())
            tearDown()
            assertFalse(name, outcome.success)
            assertUntouched(saves, bridge)
        }
    }

    @Test
    fun aSaveReplacedBeforeTheFailureIsPutBack() {
        val (saves, bridge) = clockGame()
        // Stands in for a commit that reached the disk but could not be verified.
        AtomicSaveFile.backupHook = { target, _ -> target.writeBytes(ByteArray(9)); false }
        assertFalse(saves.importSaveArchive(rom, gbArchive()).success)
        assertUntouched(saves, bridge)
    }

    @Test
    fun unusableArchivesAreRefusedBeforeAnythingChanges() {
        val bad = listOf(
            gbArchive(rtc = ByteArray(0)), gbArchive(rtc = ByteArray(47)), gbArchive(rtc = ByteArray(49)),
            gbArchive(sram = ByteArray(0)), gbArchive(sram = ByteArray(8 * 1024)), gbArchive(sram = gbSram + rtc),
            gbArchive(sha = "b".repeat(64))
        )
        for (contents in bad) {
            val (saves, bridge) = clockGame()
            assertFalse(saves.importSaveArchive(rom, contents).success)
            assertUntouched(saves, bridge)
        }
        val plain = CartBridge(32 * 1024, 0)
        assertFalse("a clock the game cannot use is not dropped silently", manager(plain).importSaveArchive(rom, gbArchive()).success)
        assertEquals(0, plain.resets)
    }

    @Test
    fun importNeverWritesThroughASymlink() {
        val names = AtomicSaveFile.siblingNames(UnifiedSaveArchive.RTC) +
            AtomicSaveFile.siblingNames(SaveStateFiles.BATTERY).drop(1) + SaveStateFiles.RESUME_BARRIER
        for (name in names) {
            val (saves, bridge) = clockGame()
            val sentinel = tmp.newFile().apply { writeText("outside") }
            val link = saves.canonicalFilePath(rom, name).toPath()
            Files.deleteIfExists(link)
            Files.createSymbolicLink(link, sentinel.toPath())
            assertFalse(name, saves.importSaveArchive(rom, gbArchive()).success)
            assertEquals(name, "outside", sentinel.readText())
            assertTrue(name, Files.isSymbolicLink(link))
            assertArrayEquals(name, otherSram, bridge.sram)
            assertArrayEquals(name, otherSram + otherClock, saves.battery().readBytes())
            assertEquals(name, 0, bridge.resets)
        }
    }

    @Test
    fun importRefusesLinkedSaveAndStagingFolders() {
        val (saves, bridge) = clockGame()
        val outside = tmp.newFolder()
        val staging = saves.getStagingFile(rom, "x").parentFile!!
        staging.deleteRecursively()
        Files.createSymbolicLink(staging.toPath(), outside.toPath())
        assertFalse(saves.importSaveArchive(rom, gbArchive()).success)
        assertEquals(0, outside.list()!!.size)
        assertArrayEquals(otherSram, bridge.sram)
    }

    @Test
    fun atomicWritesRefuseLinksAndDoNotUsePredictableTempNames() {
        val bytes = "new".toByteArray()
        val source = tmp.newFile().apply { writeBytes(bytes) }
        for (linked in AtomicSaveFile.siblingNames("battery.rtc")) {
            val dir = tmp.newFolder()
            val sentinel = tmp.newFile().apply { writeText("outside") }
            Files.createSymbolicLink(File(dir, linked).toPath(), sentinel.toPath())
            assertFalse(linked, AtomicSaveFile.writeBytes(File(dir, "battery.rtc"), bytes))
            assertFalse(linked, AtomicSaveFile.copyFromStaging(source, File(dir, "battery.rtc")))
            assertFalse(linked, AtomicSaveFile.restoreBackup(File(dir, "battery.rtc")))
            assertEquals(linked, "outside", sentinel.readText())
            assertEquals(linked, listOf(linked), dir.list()!!.toList())
        }

        // A linked source, or one in a linked folder, would be laundered into a regular file.
        val sourceLink = File(tmp.newFolder(), "link").also { Files.createSymbolicLink(it.toPath(), source.toPath()) }
        val folderLink = File(tmp.newFolder(), "link").also { Files.createSymbolicLink(it.toPath(), source.parentFile!!.toPath()) }
        for (linked in listOf(sourceLink, File(folderLink, source.name))) {
            val target = File(tmp.newFolder(), "battery.rtc")
            assertFalse(AtomicSaveFile.copyFromStaging(linked, target))
            assertFalse(target.exists())
        }

        val dir = tmp.newFolder()
        var during = emptyList<String>()
        AtomicSaveFile.syncHook = { during = dir.list()!!.toList() }
        assertTrue(AtomicSaveFile.writeBytes(File(dir, "battery.rtc"), bytes))
        assertEquals(1, during.size)
        assertNotEquals("battery.rtc.tmp", during.single())
        assertTrue(during.single(), AtomicSaveFile.isInternalSidecarName(during.single()))
        assertEquals(listOf("battery.rtc"), dir.list()!!.toList())
    }

    /** Replaces the ROM's save folder with a link to a folder holding a usable save and a temp file. */
    private fun linkRomFolderOutside(saves: SaveStateManager): File {
        val outside = tmp.newFolder()
        File(outside, "battery.sav").writeBytes(gbSram + rtc)
        File(outside, "battery.sav.tmp").writeText("sentinel")
        val folder = saves.battery().parentFile!!
        assertTrue(folder.deleteRecursively())
        Files.createSymbolicLink(folder.toPath(), outside.toPath())
        return outside
    }

    @Test
    fun recoveryInALinkedFolderTouchesNothing() {
        val (saves, bridge) = clockGame()
        val outside = linkRomFolderOutside(saves)
        val sizes = BatterySaveFormat(32L * 1024, 48).acceptedBytes
        fun assertOutsideUntouched(step: String) {
            assertEquals(step, setOf("battery.sav", "battery.sav.tmp"), outside.list()!!.toSet())
            assertEquals(step, "sentinel", File(outside, "battery.sav.tmp").readText())
        }
        for (validSizes in listOf(sizes, emptySet())) {
            assertEquals(
                AtomicSaveFile.RecoveryOutcome.UNAVAILABLE,
                AtomicSaveFile.recoverInterruptedDetailed(saves.battery(), validSizes)
            )
            assertOutsideUntouched("recovery with $validSizes")
        }
        saves.getBatterySaveInfo(rom)
        assertOutsideUntouched("save info")
        val loads = bridge.loads
        assertFalse(saves.loadBatterySave(rom))
        assertOutsideUntouched("load")
        assertEquals(loads, bridge.loads)
        assertArrayEquals(otherSram, bridge.sram)
    }

    @Test
    fun recoveryRefusesALinkedSaveOfAValidSize() {
        val dir = tmp.newFolder()
        val outside = tmp.newFile().apply { writeBytes(gbSram) }
        val target = File(dir, "battery.sav")
        Files.createSymbolicLink(target.toPath(), outside.toPath())
        File(dir, "battery.sav.bak").writeBytes(otherSram)
        assertFalse(AtomicSaveFile.recoverInterrupted(target, 32L * 1024))
        assertFalse(AtomicSaveFile.recoverInterrupted(target))
        assertArrayEquals(gbSram, outside.readBytes())
        assertTrue(Files.isSymbolicLink(target.toPath()))
    }

    @Test
    fun loadingRefusesALinkedSaveFile() {
        val (saves, bridge) = clockGame()
        val outside = tmp.newFile().apply { writeBytes(gbSram + rtc) }
        val link = saves.battery().toPath()
        Files.delete(link)
        Files.createSymbolicLink(link, outside.toPath())
        assertFalse(saves.loadBatterySave(rom))
        assertEquals(0, bridge.loads)
        assertArrayEquals(otherSram, bridge.sram)
        assertArrayEquals(gbSram + rtc, outside.readBytes())
    }

    @Test
    fun loadingRefusesALinkedStagingFolderOrFile() {
        for (linkFolder in listOf(true, false)) {
            val (saves, bridge) = clockGame()
            val outside = tmp.newFolder()
            val victim = File(outside, "victim").apply { writeText("outside") }
            val staged = saves.getStagingFile(rom, SaveStateFiles.BATTERY)
            if (linkFolder) {
                assertTrue(staged.parentFile!!.deleteRecursively())
                Files.createSymbolicLink(staged.parentFile!!.toPath(), outside.toPath())
            } else {
                Files.deleteIfExists(staged.toPath())
                Files.createSymbolicLink(staged.toPath(), victim.toPath())
            }
            assertFalse(saves.loadBatterySave(rom))
            assertEquals(0, bridge.loads)
            assertEquals(listOf("victim"), outside.list()!!.toList())
            assertEquals("outside", victim.readText())
            assertArrayEquals(otherSram + otherClock, saves.battery().readBytes())
        }
    }

    /** Every file below [dir] with its content, so a test can tell that nothing in it changed. */
    private fun contentsOf(dir: File): Map<String, String> =
        dir.walkTopDown().filter { it.isFile }.associate { it.relativeTo(dir).path to it.readBytes().contentToString() }

    /** Links [saves]' staging folder, or only its copy of [fileName], to a sentinel outside. Returns the sentinel. */
    private fun linkStagingOutside(saves: SaveStateManager, rom: RomIdentity, fileName: String, linkFolder: Boolean): File {
        val staged = saves.getStagingFile(rom, fileName)
        // Same name as the staged copy, so a copy through a linked folder would land on it.
        val sentinel = File(tmp.newFolder(), staged.name).apply { writeText("outside") }
        if (linkFolder) {
            assertTrue(staged.parentFile!!.deleteRecursively())
            Files.createSymbolicLink(staged.parentFile!!.toPath(), sentinel.parentFile!!.toPath())
        } else {
            Files.deleteIfExists(staged.toPath())
            Files.createSymbolicLink(staged.toPath(), sentinel.toPath())
        }
        return sentinel
    }

    @Test
    fun statesAreNeverStagedThroughALink() {
        for (linkFolder in listOf(true, false)) {
            val (saves, _) = clockGame()
            val sentinel = linkStagingOutside(saves, rom, SaveStateFiles.AUTO_RESUME, linkFolder)
            assertNull(saves.loadNewestResumeState(rom))
            assertFalse(saves.loadAutoResume(rom))
            assertFalse(saves.saveAutoResume(rom))
            assertEquals("outside", sentinel.readText())
            assertEquals(listOf(sentinel.name), sentinel.parentFile!!.list()!!.toList())
            assertEquals("resume", saves.canonicalFilePath(rom, SaveStateFiles.AUTO_RESUME).readText())
        }
    }

    @Test
    fun aRomSwitchSkipsBootResumeWhenStagingIsLinked() = runBlocking {
        val romFile = tmp.newFile("game.gba").apply { writeBytes(ByteArray(2048) { 0x33 }) }
        val identity = RomIdentity.fromFile(romFile, "Game")
        val state = ByteArray(RomDurableResumeTest.STATE_SIZE_256K) { 7 }
        for (link in listOf(null, true, false)) {
            val bridge = RomDurableResumeTest.TestCoreBridge()
            val saves = SaveStateManager(customBaseDir = tmp.newFolder(), coreBridge = bridge)
            saves.getCanonicalFile(identity, SaveStateFiles.AUTO_RESUME).writeBytes(state)
            val sentinel = link?.let { linkStagingOutside(saves, identity, SaveStateFiles.AUTO_RESUME, linkFolder = it) }
            val sessions = RomSessionManager(
                saveStateManager = saves,
                settingsManager = SettingsManager(FakeSharedPreferences()),
                customRomCacheDir = tmp.newFolder(),
                coreBridge = bridge
            )
            assertTrue(sessions.switchRomFile(romFile, emptyList(), preferredTitle = "Game") is SwitchResult.Success)
            if (sentinel == null) {
                assertArrayEquals("resumes normally", state, saves.getStagingFile(identity, SaveStateFiles.AUTO_RESUME).readBytes())
            } else {
                assertEquals("outside", sentinel.readText())
                assertEquals(listOf(sentinel.name), sentinel.parentFile!!.list()!!.toList())
            }
            assertArrayEquals(state, saves.canonicalFilePath(identity, SaveStateFiles.AUTO_RESUME).readBytes())
        }
    }

    @Test
    fun aLinkedSavesRootIsNeverRecoveredReadOrWritten() {
        val (saves, bridge) = clockGame()
        val savesRoot = saves.canonicalBaseDirPath()
        val outside = tmp.newFolder()
        val outsideRom = File(outside, key).apply { mkdirs() }
        for (name in listOf(SaveStateFiles.BATTERY, SaveStateFiles.slotState(1), SaveStateFiles.AUTO_RESUME, SaveStateFiles.PRESERVED_AUTO_RESUME)) {
            File(outsideRom, name).writeText("save")
            File(outsideRom, "$name.bak").writeText("backup")
            File(outsideRom, "$name.tmp").writeText("sentinel")
            File(outsideRom, "$name.${java.util.UUID.randomUUID()}.tmp").writeText("sentinel")
        }
        File(outsideRom, SaveStateFiles.slotThumbnail(1)).writeBytes(png)
        val before = contentsOf(outside)
        assertTrue(savesRoot.deleteRecursively())
        Files.createSymbolicLink(savesRoot.toPath(), outside.toPath())

        fun step(name: String, action: () -> Unit) {
            action()
            assertEquals(name, before, contentsOf(outside))
        }
        step("recovery") {
            assertEquals(AtomicSaveFile.RecoveryOutcome.UNAVAILABLE, AtomicSaveFile.recoverInterruptedDetailed(saves.battery()))
        }
        step("delete") { AtomicSaveFile.deleteWithSiblings(saves.battery()) }
        step("write") { assertFalse(AtomicSaveFile.writeBytes(File(savesRoot, "new/battery.sav"), gbSram)) }
        step("save info") {
            assertFalse(saves.getBatterySaveInfo(rom).exists)
            assertFalse(saves.getSlotInfo(rom, 1).exists)
        }
        step("battery load") { assertFalse(saves.loadBatterySave(rom)) }
        step("slot load") { assertFalse(saves.loadSlot(rom, 1)) }
        step("slot save") { assertFalse(saves.saveSlot(rom, 1)) }
        step("boot resume") { assertNull(saves.loadNewestResumeState(rom)) }
        step("skipped boot resume") { assertEquals(PreserveAutoResumeResult.None, saves.preserveSkippedAutoResume(rom)) }
        step("resume barrier") { assertFalse(saves.clearAutoResume(rom)) }
        step("thumbnails") { SaveStateThumbnailStore(savesRoot).delete(key, 1) }
        step("ROM load") { saves.setActiveGame(rom) }
        assertEquals(0, bridge.loads)
    }

    /** Links [name] in the ROM's otherwise normal save folder to a new file outside holding [content]. */
    private fun linkOutside(saves: SaveStateManager, name: String, content: String): File {
        val sentinel = tmp.newFile().apply { writeText(content) }
        val link = saves.canonicalFilePath(rom, name).toPath()
        Files.deleteIfExists(link)
        Files.createSymbolicLink(link, sentinel.toPath())
        return sentinel
    }

    @Test
    fun linkedMetadataIsNeitherReadNorWritten() {
        val content = """{"sha256":"$ROM_SHA","displayName":"outside","createdAt":1,"updatedAt":1,"saveGeneration":41}"""
        for (name in AtomicSaveFile.siblingNames("metadata.json")) {
            val (saves, _) = clockGame()
            val metadata = saves.canonicalFilePath(rom, "metadata.json")
            val before = metadata.readText()
            val sentinel = linkOutside(saves, name, content)
            saves.setActiveGame(rom)
            assertTrue("$name: the save itself still succeeds", saves.saveSlot(rom, 1))
            assertEquals(name, content, sentinel.readText())
            assertTrue(name, Files.isSymbolicLink(saves.canonicalFilePath(rom, name).toPath()))
            if (name != metadata.name) assertEquals(name, before, metadata.readText())
        }
    }

    @Test
    fun unreadableLinkedMetadataDoesNotStopTheGame() {
        val (saves, _) = clockGame()
        val link = saves.canonicalFilePath(rom, "metadata.json").toPath()
        Files.delete(link)
        // Reading through this link would throw.
        Files.createSymbolicLink(link, tmp.newFolder().toPath())
        saves.setActiveGame(rom)
        assertTrue(saves.saveSlot(rom, 1))
    }

    @Test
    fun aLinkedPreservationMarkerIsNotReadAndDoesNotBlockResumeSaves() {
        // Control: the same content in a regular marker does preserve the state.
        val (control, _) = clockGame()
        control.canonicalFilePath(rom, SaveStateFiles.AUTO_RESUME).writeBytes(validState)
        control.canonicalFilePath(rom, SaveStateFiles.PRESERVED_AUTO_RESUME).writeText(SaveStateFiles.AUTO_RESUME)
        control.setActiveGame(rom)
        assertTrue(control.hasPreservedAutoResume(rom))
        assertFalse(control.saveAutoResume(rom))

        for (name in AtomicSaveFile.siblingNames(SaveStateFiles.PRESERVED_AUTO_RESUME)) {
            val (saves, _) = clockGame()
            val sentinel = linkOutside(saves, name, SaveStateFiles.AUTO_RESUME)
            saves.setActiveGame(rom)
            assertNull(name, saves.preservedAutoResume.value)
            assertFalse(name, saves.hasPreservedAutoResume(rom))
            assertTrue(name, saves.saveAutoResume(rom))
            assertNotEquals(name, "resume", saves.canonicalFilePath(rom, SaveStateFiles.AUTO_RESUME).readText())
            assertEquals(name, SaveStateFiles.AUTO_RESUME, sentinel.readText())
        }
    }

    @Test
    fun aMarkerCannotPreserveATruncatedState() {
        // Without a backup of the right size there is nothing to recover the state from.
        for (backup in listOf(null, "resume")) {
            val (saves, _) = clockGame()
            val state = saves.canonicalFilePath(rom, SaveStateFiles.AUTO_RESUME)
            assertEquals("resume", state.readText())
            if (backup != null) File("${state.path}.bak").writeText(backup)
            val marker = saves.canonicalFilePath(rom, SaveStateFiles.PRESERVED_AUTO_RESUME).apply { writeText(state.name) }
            saves.setActiveGame(rom)
            assertFalse(saves.hasPreservedAutoResume(rom))
            assertFalse("the unusable marker is dropped", marker.exists())
            assertEquals(PreserveAutoResumeResult.None, saves.preserveSkippedAutoResume(rom))
            assertTrue(saves.saveAutoResume(rom))
            assertEquals(validState.size.toLong(), state.length())
        }
    }

    @Test
    fun aMarkerStillPreservesATruncatedStateThatItsBackupRestores() {
        val (saves, _) = clockGame()
        val state = saves.canonicalFilePath(rom, SaveStateFiles.AUTO_RESUME)
        File("${state.path}.bak").writeBytes(validState)
        saves.canonicalFilePath(rom, SaveStateFiles.PRESERVED_AUTO_RESUME).writeText(state.name)
        saves.setActiveGame(rom)
        assertTrue(saves.hasPreservedAutoResume(rom))
        assertArrayEquals(validState, state.readBytes())
        assertFalse(saves.saveAutoResume(rom))
    }

    @Test
    fun readOnlyStorageDoesNotPreserveATruncatedState() {
        for ((content, preserved) in listOf("resume".toByteArray() to false, validState to true)) {
            val base = tmp.newFolder()
            File(base, "saves_v2/$key").mkdirs()
            File(base, "saves_v2/$key/${SaveStateFiles.AUTO_RESUME}").writeBytes(content)
            val prefs = FakeSharedPreferences()
            prefs.edit().putInt(StorageSchemaMigration.KEY_STORAGE_SCHEMA_VERSION, Int.MAX_VALUE).commit()
            val saves = SaveStateManager(
                customBaseDir = base, coreBridge = CartBridge(32 * 1024, 48), customSettingsManager = SettingsManager(prefs)
            )
            for (marker in listOf(false, true)) {
                if (marker) File(base, "saves_v2/$key/${SaveStateFiles.PRESERVED_AUTO_RESUME}").writeText(SaveStateFiles.AUTO_RESUME)
                saves.setActiveGame(rom)
                assertEquals(preserved, saves.preserveSkippedAutoResume(rom) is PreserveAutoResumeResult.Preserved)
                assertEquals(preserved, saves.hasPreservedAutoResume(rom))
            }
        }
    }

    @Test
    fun aSkippedResumeIsStillPreservedWhenTheOldMarkerIsALink() {
        val (saves, _) = clockGame()
        assertTrue(saves.saveAutoResume(rom))
        val sentinel = linkOutside(saves, SaveStateFiles.PRESERVED_AUTO_RESUME, SaveStateFiles.QUICK_SAVE)
        assertTrue(saves.preserveSkippedAutoResume(rom) is PreserveAutoResumeResult.Preserved)
        val marker = saves.canonicalFilePath(rom, SaveStateFiles.PRESERVED_AUTO_RESUME)
        assertFalse(Files.isSymbolicLink(marker.toPath()))
        assertEquals(SaveStateFiles.AUTO_RESUME, marker.readText())
        assertEquals(SaveStateFiles.QUICK_SAVE, sentinel.readText())
    }

    @Test
    fun aMarkerCannotPreserveALinkedState() {
        val (saves, _) = clockGame()
        val sentinel = linkOutside(saves, SaveStateFiles.QUICK_SAVE, "outside")
        saves.canonicalFilePath(rom, SaveStateFiles.PRESERVED_AUTO_RESUME).writeText(SaveStateFiles.QUICK_SAVE)
        saves.setActiveGame(rom)
        assertFalse(saves.hasPreservedAutoResume(rom))
        assertTrue(saves.saveAutoResume(rom))
        assertEquals("outside", sentinel.readText())
    }

    @Test
    fun bootResumeDoesNotFollowLinkedFreshnessFiles() {
        val (control, _) = clockGame()
        assertTrue(control.saveAutoResume(rom))
        assertTrue(control.preserveSkippedAutoResume(rom) is PreserveAutoResumeResult.Preserved)
        for (name in listOf(SaveStateFiles.RESUME_BARRIER, SaveStateFiles.BATTERY)) {
            val (saves, _) = clockGame()
            assertTrue(saves.saveAutoResume(rom))
            // An old file outside would let every state pass as newer.
            val sentinel = linkOutside(saves, name, "outside").apply { setLastModified(1_000L) }
            assertEquals(name, PreserveAutoResumeResult.None, saves.preserveSkippedAutoResume(rom))
            assertNull(name, saves.loadNewestResumeState(rom))
            assertEquals(name, "outside", sentinel.readText())
        }
    }

    @Test
    fun oldBranchMigrationRefusesALinkedProgressMarker() {
        for (exists in listOf(true, false)) {
            val base = tmp.newFolder()
            val oldDir = File(base, "saves_fallback/${rom.legacyStorageKey}").apply { mkdirs() }
            File(oldDir, SaveStateFiles.BATTERY).writeText("old save")
            val outside = File(tmp.newFolder(), "marker").apply { if (exists) writeText("outside") }
            Files.createSymbolicLink(File(oldDir, ".migration_in_progress").toPath(), outside.toPath())
            val saves = SaveStateManager(customBaseDir = base, coreBridge = CartBridge(32 * 1024, 48))
            assertFalse(saves.migrateOldBranchDirIfPresent(rom))
            assertEquals(exists, outside.exists())
            if (exists) assertEquals("outside", outside.readText())
            assertEquals("old save", File(oldDir, SaveStateFiles.BATTERY).readText())
        }
    }

    @Test
    fun oldBranchMigrationRefusesLinkedFolders() {
        for (linkRoot in listOf(true, false)) for (resuming in listOf(true, false)) {
            val base = tmp.newFolder()
            val outside = tmp.newFolder()
            val outsideRom = if (linkRoot) File(outside, rom.legacyStorageKey).apply { mkdirs() } else outside
            File(outsideRom, SaveStateFiles.BATTERY).writeText("outside")
            if (resuming) File(outsideRom, ".migration_in_progress").writeText("1")
            val before = contentsOf(outside)
            val legacyRoot = File(base, "saves_fallback")
            val link = if (linkRoot) legacyRoot else File(legacyRoot.apply { mkdirs() }, rom.legacyStorageKey)
            Files.createSymbolicLink(link.toPath(), outside.toPath())

            // Even a marker that is created and deleted again would leave a new modification time.
            assertTrue(outsideRom.setLastModified(1_000_000L))
            val saves = SaveStateManager(customBaseDir = base, coreBridge = CartBridge(32 * 1024, 48))
            assertFalse(saves.migrateOldBranchDirIfPresent(rom))
            saves.setActiveGame(rom)
            assertEquals(before, contentsOf(outside))
            assertEquals(1_000_000L, outsideRom.lastModified())
            assertTrue(Files.isSymbolicLink(link.toPath()))
            assertFalse(saves.battery().exists())
        }
    }

    @Test
    fun aDanglingLegacyRootLinkIsNotFollowed() {
        val base = tmp.newFolder()
        val outside = File(tmp.newFolder(), "missing")
        Files.createSymbolicLink(File(base, "saves_fallback").toPath(), outside.toPath())
        SaveStateManager(customBaseDir = base, coreBridge = CartBridge(32 * 1024, 48)).setActiveGame(rom)
        assertFalse(outside.exists())
    }

    /** An old-branch folder holding [files], and a manager that has not opened the ROM yet. */
    private fun oldBranch(files: Map<String, ByteArray>): Pair<SaveStateManager, File> {
        val base = tmp.newFolder()
        val oldDir = File(base, "saves_fallback/${rom.legacyStorageKey}").apply { mkdirs() }
        for ((name, bytes) in files) File(oldDir, name).writeBytes(bytes)
        return SaveStateManager(customBaseDir = base, coreBridge = CartBridge(32 * 1024, 48)) to oldDir
    }

    @Test
    fun oldBranchMigrationDoesNotCopyALinkedPreservationMarker() {
        val marker = SaveStateFiles.PRESERVED_AUTO_RESUME
        val target = SaveStateFiles.AUTO_RESUME
        // Control: a regular marker is migrated and does preserve the state.
        val (control, _) = oldBranch(mapOf(target to validState, marker to target.toByteArray()))
        control.setActiveGame(rom)
        assertTrue(control.hasPreservedAutoResume(rom))

        val (saves, oldDir) = oldBranch(mapOf(target to validState))
        val sentinel = tmp.newFile().apply { writeText(target) }
        Files.createSymbolicLink(File(oldDir, marker).toPath(), sentinel.toPath())
        saves.setActiveGame(rom)
        assertArrayEquals("the other files still migrate", validState, saves.canonicalFilePath(rom, target).readBytes())
        assertFalse(saves.canonicalFilePath(rom, marker).exists())
        assertNull(saves.preservedAutoResume.value)
        assertTrue(saves.saveAutoResume(rom))
        assertEquals(target, sentinel.readText())
        assertFalse("the migration is complete", oldDir.exists())
    }

    @Test
    fun oldBranchMigrationDoesNotCopyLinkedSaves() {
        for (name in listOf(SaveStateFiles.BATTERY, SaveStateFiles.RESUME_BARRIER, SaveStateFiles.slotState(1))) {
            val (saves, oldDir) = oldBranch(mapOf(SaveStateFiles.QUICK_SAVE to validState))
            val sentinel = tmp.newFile().apply { writeBytes(validState) }
            Files.createSymbolicLink(File(oldDir, name).toPath(), sentinel.toPath())
            saves.setActiveGame(rom)
            assertFalse(name, saves.canonicalFilePath(rom, name).exists())
            assertArrayEquals(name, validState, sentinel.readBytes())
            // With the battery save or barrier missing, the state might be older than it: explicit loads only.
            val expected = if (name == SaveStateFiles.slotState(1)) SaveStateFiles.QUICK_SAVE else null
            assertEquals(name, expected, saves.loadNewestResumeState(rom))
            assertTrue(name, saves.quickLoad(rom))
        }
    }

    /** A folder with one regular save in each legacy location, and the catalog that scans it. */
    private fun legacyFolders(): Pair<File, LegacySaveCatalog> {
        val base = tmp.newFolder()
        for (path in listOf(LEGACY_SAVE, LEGACY_STAGED_SAVE)) {
            File(base, path).apply { parentFile!!.mkdirs() }.writeBytes(gbSram)
        }
        return base to LegacySaveCatalog(customLegacyDir = File(base, "saves"), customFallbackDir = File(base, "saves_fallback"))
    }

    private fun LegacySaveCatalog.discoveredIn(base: File): Set<String> =
        discoverCandidates().map { it.sourceFile.relativeTo(base).path }.toSet()

    @Test
    fun legacyDiscoverySkipsLinks() {
        val (plain, plainCatalog) = legacyFolders()
        assertEquals(setOf(LEGACY_SAVE, LEGACY_STAGED_SAVE), plainCatalog.discoveredIn(plain))

        val expected = mapOf(
            "saves" to setOf(LEGACY_STAGED_SAVE),
            "saves_fallback" to setOf(LEGACY_SAVE),
            "saves_fallback/legacy_Linked" to setOf(LEGACY_SAVE, LEGACY_STAGED_SAVE),
            "saves/Linked.sav" to setOf(LEGACY_SAVE, LEGACY_STAGED_SAVE),
            "saves/Linked_slot_1.state" to setOf(LEGACY_SAVE, LEGACY_STAGED_SAVE),
            "saves_fallback/legacy_Old/linked.sav" to setOf(LEGACY_SAVE, LEGACY_STAGED_SAVE)
        )
        for ((path, found) in expected) {
            val (base, catalog) = legacyFolders()
            // Holds a save wherever the link would put it: as a root, a legacy_ folder or a file.
            val outside = tmp.newFolder()
            File(outside, "Secret.sav").writeBytes(gbSram)
            File(outside, "legacy_Secret").apply { mkdirs() }.let { File(it, "battery.sav").writeBytes(gbSram) }
            val before = contentsOf(outside)
            val link = File(base, path).apply { deleteRecursively() }
            val linksFile = path.endsWith(".sav") || path.endsWith(".state")
            Files.createSymbolicLink(link.toPath(), (if (linksFile) File(outside, "Secret.sav") else outside).toPath())
            assertEquals(path, found, catalog.discoveredIn(base))
            assertEquals(path, before, contentsOf(outside))
        }
    }

    @Test
    fun assigningALegacySaveRefusesLinksMadeAfterDiscovery() {
        val links = listOf(LEGACY_SAVE, LEGACY_STAGED_SAVE).flatMap { save ->
            val folders = generateSequence(File(save).parentFile) { it.parentFile }.map { it.path }
            (listOf(save, "$save.orig.bak", "$save.migrated.bak") + folders).map { save to it }
        }
        for ((save, path) in links) {
            val (base, catalog) = legacyFolders()
            val source = File(base, save)
            val candidate = catalog.discoverCandidates().single { it.sourceFile == source }
            val outside = tmp.newFolder()
            val link = File(base, path)
            // Through a linked folder the source path still leads to a save, outside.
            val linksFolder = link.isDirectory
            val sentinel = if (linksFolder) File(outside, source.relativeTo(link).path) else File(outside, "sentinel")
            sentinel.apply { parentFile!!.mkdirs() }.writeBytes(gbSram)
            link.deleteRecursively()
            Files.createSymbolicLink(link.toPath(), (if (linksFolder) outside else sentinel).toPath())
            assertTrue(path, source.isFile)
            val before = contentsOf(outside)
            val besideSource = source.parentFile!!.list()!!.toSet()
            val target = tmp.newFolder()

            assertFalse(path, catalog.assignCandidateToRom(candidate, rom, target).isSuccess)
            assertEquals(path, before, contentsOf(outside))
            assertEquals("$path: no backup is written", besideSource, source.parentFile!!.list()!!.toSet())
            assertTrue(path, Files.isSymbolicLink(link.toPath()))
            assertEquals(path, emptyList<String>(), target.list()!!.toList())
        }
    }

    @Test
    fun aBackupIsOnlyRestoredByAnAtomicMove() {
        val sizes = BatterySaveFormat(32L * 1024, 48).acceptedBytes
        val full = gbSram + rtc
        val torn = ByteArray(100) { 5 }
        for (failure in listOf(java.nio.file.AtomicMoveNotSupportedException("a", "b", "injected"), IOException("injected"))) {
            val dir = tmp.newFolder()
            val target = File(dir, "battery.sav").apply { writeBytes(torn) }
            val backup = File(dir, "battery.sav.bak").apply { writeBytes(full) }
            var refused = 0
            AtomicSaveFile.atomicMoveHook = { _, to -> if (to == target) { refused++; throw failure } }
            assertFalse(AtomicSaveFile.restoreBackup(target))
            assertFalse(AtomicSaveFile.recoverInterrupted(target, sizes))
            assertEquals(2, refused)
            assertArrayEquals("target", torn, target.readBytes())
            assertArrayEquals("backup", full, backup.readBytes())
            assertFalse(dir.list()!!.any { it.endsWith(".tmp") })

            AtomicSaveFile.atomicMoveHook = null
            assertTrue(AtomicSaveFile.recoverInterrupted(target, sizes))
            assertArrayEquals(full, target.readBytes())
        }
    }

    @Test
    fun anInterruptedBackupRestoreNeverLeavesASaveWithoutItsClock() {
        val dir = tmp.newFolder()
        val sizes = BatterySaveFormat(32L * 1024, 48).acceptedBytes
        val full = gbSram + rtc
        val torn = ByteArray(100)
        val target = File(dir, "battery.sav").apply { writeBytes(torn) }
        File(dir, "battery.sav.bak").writeBytes(full)

        // The copy stops after the SRAM, which alone has the size of a valid save.
        var interruptions = 0
        AtomicSaveFile.syncHook = { stream ->
            if (stream.channel.size() == full.size.toLong()) {
                interruptions++
                assertArrayEquals("the save is not written in place", torn, target.readBytes())
                stream.channel.truncate(gbSram.size.toLong())
            }
        }
        assertFalse(AtomicSaveFile.recoverInterrupted(target, sizes))
        assertEquals("the backup is copied to a synced temp file", 1, interruptions)
        assertArrayEquals("a partial copy is never published", torn, target.readBytes())
        assertArrayEquals(full, File(dir, "battery.sav.bak").readBytes())
        assertFalse(dir.list()!!.any { it.endsWith(".tmp") })

        AtomicSaveFile.syncHook = null
        assertTrue(AtomicSaveFile.recoverInterrupted(target, sizes))
        assertEquals(32_816L, target.length())
        assertArrayEquals(full, target.readBytes())
        assertArrayEquals(full, File(dir, "battery.sav.bak").readBytes())
        assertFalse(dir.list()!!.any { it.endsWith(".tmp") })
    }

    @Test
    fun leftoverTempFilesAreRemovedOnRecoveryButOtherFilesStay() {
        val dir = tmp.newFolder()
        val target = File(dir, "battery.sav").apply { writeText("save") }
        val leftovers = listOf("battery.sav.tmp", "battery.sav.${java.util.UUID.randomUUID()}.tmp", "battery.sav.bak.mtime.${java.util.UUID.randomUUID()}.tmp")
        val others = listOf("battery.sav.mine.tmp", "xbattery.sav.tmp")
        for (name in leftovers + others) File(dir, name).writeText("x")
        assertTrue(AtomicSaveFile.recoverInterrupted(target))
        assertEquals((others + "battery.sav").toSet(), dir.list()!!.toSet())
    }

    @Test
    fun aSaveWithItsClockIsNotMistakenForAnInterruptedWrite() {
        val (saves, bridge) = clockGame()
        val backup = File(saves.battery().path + ".bak").apply { writeBytes(gbSram) }
        assertEquals(32L * 1024 + 48, saves.getBatterySaveInfo(rom).sizeBytes)
        assertTrue(saves.loadBatterySave(rom))
        assertArrayEquals(otherSram, bridge.sram)
        assertArrayEquals(otherClock, bridge.clock)

        bridge.sram = sav.copyOf(32 * 1024)
        assertTrue(saves.flushBatterySave(rom) is com.dualdex.emulator.storage.SaveWriteResult.Success)
        assertArrayEquals("the replaced save becomes the backup", otherSram + otherClock, backup.readBytes())

        saves.battery().writeBytes(ByteArray(100))
        assertTrue(saves.loadBatterySave(rom))
        assertArrayEquals("a truncated save is recovered with its clock", otherClock, bridge.clock)
        assertArrayEquals(otherSram, bridge.sram)
    }

    @Test
    fun failedExportNeverOpensTheDestination() {
        val bridge = RomSaveIntegrityTest.TestCoreBridge().apply { flushSaveRamResult = false }
        var opened = false
        val outcome = manager(bridge).exportSaveArchive(rom) { opened = true; ByteArrayOutputStream() }
        assertFalse(outcome.success)
        assertFalse(opened)
    }

    @Test
    fun splitAndJoinAreInverse() {
        val format = BatterySaveFormat(32L * 1024, 48)
        val (sram, clock) = format.split(gbSram + rtc)!!
        assertArrayEquals(gbSram, sram)
        assertArrayEquals(rtc, clock)
        assertArrayEquals(gbSram + rtc, format.join(sram, clock))
        assertNull(format.split(gbSram)!!.second)
        assertNull(format.split(gbSram + ByteArray(1)))
        assertNull(BatterySaveFormat(32L * 1024, 0).split(gbSram + rtc))
    }

    @Test
    fun suggestedFileNamesAreSafe() {
        assertEquals("Pokemon_Emerald-save.zip", UnifiedSaveArchive.suggestedFileName("Pokemon Emerald"))
        assertEquals("etc_passwd-save.zip", UnifiedSaveArchive.suggestedFileName("../../etc/passwd"))
        assertEquals("game-save.zip", UnifiedSaveArchive.suggestedFileName("///"))
    }

    /** Offset of [name]'s central directory record. */
    private fun centralEntry(zip: ByteArray, name: String): Int =
        (0 until zip.size - 46).first { at ->
            zip[at] == 'P'.code.toByte() && zip[at + 1] == 'K'.code.toByte() && zip[at + 2].toInt() == 1 && zip[at + 3].toInt() == 2 &&
                String(zip, at + 46, minOf(name.length, zip.size - at - 46)) == name
        }

    private companion object {
        const val LEGACY_SAVE = "saves/Game.sav"
        const val LEGACY_STAGED_SAVE = "saves_fallback/legacy_Old/battery.sav"

        /** Contains letters, so a wrong-case key differs from it. */
        const val ROM_SHA = "0a1b2c3d4e5f60718293a4b5c6d7e8f90a1b2c3d4e5f60718293a4b5c6d7e8f9"
    }
}
