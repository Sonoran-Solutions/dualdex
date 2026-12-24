package com.dualdex.emulator

import com.dualdex.emulator.RomSaveIntegrityTest.Companion.HASH_A
import com.dualdex.emulator.storage.SaveStateFiles
import com.dualdex.emulator.storage.UnifiedSaveArchive
import com.dualdex.emulator.storage.UnifiedSaveArchive.Contents
import com.dualdex.emulator.storage.UnifiedSaveArchive.ReadResult
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class SaveStatePolishAndArchiveTest {
    @get:Rule val tmp = TemporaryFolder()
    private val rom = RomIdentity.create(HASH_A, "FireRed")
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
        saves.getStagingFile(rom, SaveStateFiles.UNDO_LOAD).writeText("x")

        saves.setHardcore(true)
        val refused = undo.undoLastLoad(rom)
        assertFalse(refused.success)
        assertTrue(refused.userMessage.orEmpty(), refused.userMessage.orEmpty().contains("Hardcore"))
        assertFalse(undo.isAvailable(rom))
        assertEquals(emptyList<String>(), dir.list()!!.filter { it.startsWith("undo_load") })
        assertFalse(saves.getStagingFile(rom, SaveStateFiles.UNDO_LOAD).exists())
        assertTrue("other states stay", File(dir, SaveStateFiles.QUICK_SAVE).exists())

        saves.setHardcore(false)
        assertFalse("turning Hardcore off does not bring it back", undo.isAvailable(rom))
    }

    @Test
    fun hardcoreLeavesNewerSchemaFilesAloneButStillRefuses() {
        val saves = managerWithLoadedSlot()
        val undo = SaveStateUndoManager(saves) { true }
        saves.setHardcore(true)
        assertFalse(undo.isAvailable(rom))
        assertTrue(saves.canonicalFilePath(rom, SaveStateFiles.UNDO_LOAD).exists())
    }

    // ---- Save archive ----

    private val sav = ByteArray(128 * 1024) { (it * 31).toByte() }
    private val rtc = ByteArray(48) { it.toByte() }

    private fun archive(rtc: ByteArray? = this.rtc): ByteArray = ByteArrayOutputStream().also {
        UnifiedSaveArchive.write(it, Contents(HASH_A, 1_791_639_902_000L, sav, rtc))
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
            assertEquals(HASH_A.lowercase(), contents.romSha256)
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
    fun clockFileIsBoundedAndNeverReadThroughASymlink() {
        assertNull(UnifiedSaveArchive.readRtc(romDir))
        assertTrue(UnifiedSaveArchive.writeRtc(romDir, rtc))
        assertArrayEquals(rtc, UnifiedSaveArchive.readRtc(romDir))
        assertFalse(UnifiedSaveArchive.writeRtc(romDir, ByteArray(UnifiedSaveArchive.MAX_RTC_BYTES + 1)))

        val file = File(romDir, UnifiedSaveArchive.RTC)
        file.writeBytes(ByteArray(UnifiedSaveArchive.MAX_RTC_BYTES + 1))
        assertNull(UnifiedSaveArchive.readRtc(romDir))
        file.delete()
        Files.createSymbolicLink(file.toPath(), tmp.newFile("private").apply { writeBytes(rtc) }.toPath())
        assertNull(UnifiedSaveArchive.readRtc(romDir))
    }

    @Test
    fun exportedArchiveImportsIntoTheSaveManager() {
        val saves = SaveStateManager(customBaseDir = tmp.newFolder(), coreBridge = RomSaveIntegrityTest.TestCoreBridge())
        saves.setActiveGame(rom)
        val contents = (UnifiedSaveArchive.read(archive().inputStream()) as ReadResult.Valid).contents
        assertTrue(saves.importBatterySaveDetailed(rom, contents.batterySav.inputStream()).success)
        assertArrayEquals(sav, saves.canonicalFilePath(rom, SaveStateFiles.BATTERY).readBytes())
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
}
