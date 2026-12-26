package com.dualdex.emulator

import com.dualdex.emulator.storage.AtomicSaveFile
import com.dualdex.emulator.storage.BatterySaveFormat
import com.dualdex.emulator.storage.SaveShareStore
import com.dualdex.emulator.storage.SaveWriteResult
import com.dualdex.settings.SettingsManager
import com.dualdex.system.SystemId
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Battery saves whose valid sizes differ from the one written: recovery, import, and refused saves. */
class BatterySaveFormatsTest {

    private lateinit var baseDir: File
    private lateinit var bridge: CartridgeBridge
    private lateinit var saves: SaveStateManager
    private lateinit var manager: RomSessionManager
    private var shared: ByteArray? = null

    /** Accepts and writes the sizes `libretro_rtc.c` does for the loaded cartridge. */
    private class CartridgeBridge : LibretroCoreBridge {
        var sram = SRAM
        var rtc = 48
        var refuseLoads = false
        var gba = false // what the core sees in the ROM, whatever its name says
        var loaded: ByteArray? = null

        override fun loadRom(romPath: String, system: SystemId?): Boolean {
            loaded = null
            return true
        }
        override fun getSaveRamSize(): Long = sram.toLong()
        override fun getRtcSize(): Long = rtc.toLong()
        override fun isGbaConfirmed(): Boolean = gba
        override fun loadSaveRam(savePath: String): Boolean {
            val bytes = File(savePath).readBytes()
            val footer = bytes.size - sram
            if (refuseLoads || !(footer == 0 || rtc >= 48 && (footer == 44 || footer == 48))) return false
            loaded = bytes
            return true
        }
        override fun flushSaveRam(savePath: String): Boolean {
            File(savePath).writeBytes((loaded ?: ByteArray(0)).copyOf(sram + rtc))
            return true
        }
    }

    private class FakeShareStore(val test: BatterySaveFormatsTest) : SaveShareStore() {
        override fun isEnabled() = true
        override fun export(
            identity: RomIdentity, canonicalDir: File, canonicalBytes: ByteArray, targetBaseName: String?
        ) = Status.WRITTEN
        override fun readShared(identity: RomIdentity, maxAllowedBytes: Int): Pair<String, ByteArray>? =
            test.shared?.takeIf { it.size <= maxAllowedBytes }?.let { "game.sav" to it }
        override fun writeBackup(identity: RomIdentity, canonicalSave: File, ext: String) = true
    }

    @Before
    fun setUp() {
        baseDir = File("build/test_battery_formats_${System.nanoTime()}").apply { mkdirs() }
        bridge = CartridgeBridge()
        saves = SaveStateManager(
            customBaseDir = File(baseDir, "saves"), coreBridge = bridge, customShareStore = FakeShareStore(this)
        )
        manager = RomSessionManager(
            saveStateManager = saves,
            settingsManager = SettingsManager(RomDurableResumeTest.FakeSharedPreferences()),
            customRomCacheDir = File(baseDir, "cache").apply { mkdirs() },
            coreBridge = bridge
        )
    }

    @After
    fun tearDown() {
        baseDir.deleteRecursively()
    }

    private fun rom(name: String) = File(baseDir, name).apply { if (!exists()) writeBytes(ByteArray(2048) { name.length.toByte() }) }
    private fun identityOf(rom: File) = RomIdentity.create(RomIdentity.calculateSha256(rom), rom.name)
    private fun play(rom: File) = runBlocking { manager.switchRomFile(rom, emptyList()) }
    private fun save(size: Int, fill: Int) = ByteArray(size) { fill.toByte() }

    private val crystal get() = rom("Crystal.gbc")
    private val battery get() = saves.getCanonicalFile(identityOf(crystal), "battery.sav")
    private val backup get() = File(battery.parentFile, "battery.sav.bak")
    private fun rejectedCopies() =
        battery.parentFile!!.listFiles { f -> f.name.startsWith("battery.rejected-") }!!.toList()

    @Test
    fun acceptedSizesFollowTheCartridge() {
        val mbc3 = requireNotNull(BatterySaveFormat.of(32768, 48))
        assertEquals(setOf(32768L, 32812L, 32816L), mbc3.acceptedBytes)
        assertEquals(32816L, mbc3.canonicalBytes)
        val gba = requireNotNull(BatterySaveFormat.of(131072, 0))
        assertEquals(setOf(131072L), gba.acceptedBytes)
        assertEquals(131072L, gba.canonicalBytes)
        assertNull(BatterySaveFormat.of(0, 0))
    }

    @Test
    fun anOlderBackupNeverReplacesAValidSaveOfAnotherFormat() {
        for (size in MBC3_SIZES) {
            battery.writeBytes(save(size, 0x11))
            backup.writeBytes(save(32816, 0x22))

            assertTrue(play(crystal) is SwitchResult.Success)

            assertArrayEquals("$size loaded", save(size, 0x11), bridge.loaded)
            assertEquals(size.toLong(), saves.getBatterySaveInfo(identityOf(crystal)).sizeBytes)
            assertArrayEquals("$size kept", save(size, 0x11), battery.readBytes())
            assertArrayEquals(save(32816, 0x22), backup.readBytes())
            saves.activeIdentity = null // the next switch must not flush over the next seeded save
        }
    }

    @Test
    fun aTruncatedSaveIsRecoveredFromABackupOfAnyFormat() {
        for (size in MBC3_SIZES) {
            battery.writeBytes(save(100, 0x11))
            backup.writeBytes(save(size, 0x22))
            assertTrue(AtomicSaveFile.recoverInterrupted(battery, BatterySaveFormat(32768, 48).acceptedBytes))
            assertArrayEquals(save(size, 0x22), battery.readBytes())
        }
        // A backup that is no valid save either is left alone.
        battery.writeBytes(save(100, 0x11))
        backup.writeBytes(save(32832, 0x22))
        assertFalse(AtomicSaveFile.recoverInterrupted(battery, BatterySaveFormat(32768, 48).acceptedBytes))
        assertArrayEquals(save(100, 0x11), battery.readBytes())
    }

    @Test
    fun theFirstFlushConvertsTheFormatAndKeepsTheOldSaveAsBackup() {
        battery.writeBytes(save(32812, 0x11))
        backup.writeBytes(save(32816, 0x22))
        play(crystal)

        assertTrue(saves.flushBatterySave(identityOf(crystal)) is SaveWriteResult.Success)

        assertEquals(32816L, battery.length())
        assertArrayEquals(save(32812, 0x11), backup.readBytes())
    }

    @Test
    fun anotherRomsSaveIsNotJudgedByTheLoadedCartridge() {
        battery.writeBytes(save(32816, 0x11)) // newer
        backup.writeBytes(save(32768, 0x22))
        bridge.rtc = 0 // a 32 KiB cartridge without a clock is loaded instead
        play(rom("Red.gb"))

        assertEquals(32816L, saves.getBatterySaveInfo(identityOf(crystal)).sizeBytes)
        assertArrayEquals(save(32816, 0x11), battery.readBytes())
    }

    @Test
    fun everyMbc3FormatImports() {
        play(crystal)
        MBC3_SIZES.forEachIndexed { i, size ->
            val bytes = save(size, 0x30 + i)
            assertTrue("$size", saves.importBatterySave(identityOf(crystal), bytes.inputStream()))
            assertArrayEquals(bytes, battery.readBytes())
            assertArrayEquals(bytes, bridge.loaded)
        }
    }

    @Test
    fun everyMbc3FormatImportsFromTheSharedFolder() {
        play(crystal)
        MBC3_SIZES.forEachIndexed { i, size ->
            val bytes = save(size, 0x40 + i)
            shared = bytes
            assertTrue("$size", saves.loadSharedSave(identityOf(crystal)))
            assertArrayEquals(bytes, battery.readBytes())
        }
    }

    @Test
    fun aGameBoySaveIsNeverCutToFit() {
        play(crystal)
        val original = save(32816, 0x11)
        assertTrue(saves.importBatterySave(identityOf(crystal), original.inputStream()))
        for (size in listOf(32832, 32784, 32815, 32800)) {
            val foreign = save(size, 0x22)
            assertFalse("$size", saves.importBatterySave(identityOf(crystal), foreign.inputStream()))
            shared = foreign
            assertFalse("$size shared", saves.loadSharedSave(identityOf(crystal)))
            assertArrayEquals(original, battery.readBytes())
            assertArrayEquals(original, bridge.loaded)
        }
        // Without a clock the old rule would have matched SRAM + 16.
        bridge.rtc = 0
        play(rom("Red.gb"))
        assertFalse(saves.importBatterySave(identityOf(rom("Red.gb")), save(32784, 0x22).inputStream()))
    }

    @Test
    fun aGbaSaveStillLosesTheStandaloneMgbaFooter() {
        bridge.sram = 131072
        bridge.rtc = 0
        bridge.gba = true
        val emerald = rom("Emerald.gba")
        play(emerald)
        val withFooter = save(131072, 0x11) + save(16, 0x22)
        assertTrue(saves.importBatterySave(identityOf(emerald), withFooter.inputStream()))
        assertArrayEquals(save(131072, 0x11), bridge.loaded)
    }

    @Test
    fun aGameBoySaveIsNotCutWhenTheFileNameHidesItsSystem() {
        bridge.rtc = 0
        val rom = rom("Red.bin")
        play(rom)
        assertEquals("the name alone says GBA", SystemId.GBA, saves.coreCoordinator.activeSystem)
        val canonical = saves.getCanonicalFile(identityOf(rom), "battery.sav")
        val original = save(32768, 0x11)
        val foreign = save(32784, 0x22)
        assertTrue(saves.importBatterySave(identityOf(rom), original.inputStream()))

        fun assertRefused(case: String) {
            assertFalse(case, saves.importBatterySave(identityOf(rom), foreign.inputStream()))
            shared = foreign
            assertFalse("$case, shared", saves.loadSharedSave(identityOf(rom)))
            assertArrayEquals(case, original, canonical.readBytes())
            assertArrayEquals(case, original, bridge.loaded)
        }
        assertRefused("misnamed")

        // A real GBA game under the same name does lose the footer.
        bridge.gba = true
        assertTrue(saves.importBatterySave(identityOf(rom), foreign.inputStream()))
        assertArrayEquals(save(32768, 0x22), canonical.readBytes())
        assertTrue(saves.importBatterySave(identityOf(rom), original.inputStream()))

        bridge.gba = false
        assertTrue(saves.coreCoordinator.loadRom("mystery.rom"))
        assertNull(saves.coreCoordinator.activeSystem)
        bridge.loaded = original
        assertRefused("unknown system")
    }

    @Test
    fun aRefusedSaveOfValidSizeNeverReplacesTheBackup() {
        val refused = save(32816, 0x11)
        val good = save(32816, 0x22)
        battery.writeBytes(refused)
        backup.writeBytes(good)
        bridge.refuseLoads = true
        val id = identityOf(crystal)
        assertTrue(play(crystal) is SwitchResult.Success)

        // First the refused bytes, then this session's own, are replaced; also through export.
        repeat(3) { flush ->
            bridge.loaded = save(32816, 0x50 + flush)
            val ok = if (flush == 2) saves.exportBatterySave(id, java.io.ByteArrayOutputStream())
            else saves.flushBatterySave(id) is SaveWriteResult.Success
            assertTrue(ok)
            assertArrayEquals(bridge.loaded, battery.readBytes())
            assertArrayEquals("backup after write $flush", good, backup.readBytes())
        }
        assertArrayEquals(refused, rejectedCopies().single().readBytes())

        // Neither an import the core accepts nor a reload ends the protection.
        bridge.refuseLoads = false
        val imported = save(32816, 0x33)
        assertTrue(saves.importBatterySave(id, imported.inputStream()))
        assertArrayEquals(imported, battery.readBytes())
        assertArrayEquals(good, backup.readBytes())
        repeat(3) { flush ->
            if (flush == 2) assertTrue(saves.loadBatterySave(id))
            bridge.loaded = save(32816, 0x44 + flush)
            assertTrue(saves.flushBatterySave(id) is SaveWriteResult.Success)
            assertArrayEquals(bridge.loaded, battery.readBytes())
            assertArrayEquals("backup after import and flush $flush", good, backup.readBytes())
        }

        // The next session starts from a save the core takes, so rotation resumes.
        val previous = battery.readBytes()
        play(crystal)
        bridge.loaded = save(32816, 0x77)
        assertTrue(saves.flushBatterySave(id) is SaveWriteResult.Success)
        assertArrayEquals(previous, backup.readBytes())
    }

    @Test
    fun rejectionEndsWithTheSession() {
        battery.writeBytes(save(32816, 0x11))
        bridge.refuseLoads = true
        play(crystal)
        bridge.refuseLoads = false
        play(crystal)
        val previous = battery.readBytes()
        bridge.loaded = save(32816, 0x44)
        assertTrue(saves.flushBatterySave(identityOf(crystal)) is SaveWriteResult.Success)
        assertArrayEquals(previous, backup.readBytes())
    }

    @Test
    fun preservingARefusedSaveNeverWritesThroughALink() {
        val original = save(1234, 9)
        battery.writeBytes(original)
        val copyName = "battery.rejected-${RomIdentity.calculateSha256(battery).take(16)}.sav"
        val victim = File(baseDir, "other.sav").apply { writeBytes(save(500, 7)) }
        val identicalVictim = File(baseDir, "same.sav").apply { writeBytes(original) }

        // A link with matching contents is no independent copy and must not be trusted either.
        for ((name, target) in listOf("$copyName.tmp" to victim, copyName to victim, copyName to identicalVictim)) {
            val before = target.readBytes()
            val link = File(battery.parentFile, name).toPath()
            Files.createSymbolicLink(link, target.absoluteFile.toPath())

            assertTrue("$name -> ${target.name}", play(crystal) is SwitchResult.Failure)

            assertArrayEquals(before, target.readBytes())
            assertTrue(Files.isSymbolicLink(link))
            assertArrayEquals(original, battery.readBytes())
            assertNull(saves.activeIdentity)
            Files.delete(link)
        }

        // An interrupted attempt's plain temp file and a damaged copy are replaced.
        File(battery.parentFile, "$copyName.tmp").writeBytes(save(3, 1))
        File(battery.parentFile, copyName).writeBytes(save(3, 1))
        assertTrue(play(crystal) is SwitchResult.Success)
        assertArrayEquals(original, rejectedCopies().single().readBytes())
    }

    @Test
    fun aRefusedSaveThatIsItselfALinkStopsTheSwitch() {
        val outside = File(baseDir, "outside.sav").apply { writeBytes(save(1234, 9)) }
        Files.createSymbolicLink(battery.toPath(), outside.absoluteFile.toPath())
        assertTrue(play(crystal) is SwitchResult.Failure)
        assertArrayEquals(save(1234, 9), outside.readBytes())
        assertTrue(rejectedCopies().isEmpty())
    }

    @Test
    fun aLinkOfValidSizeIsNeitherLoadedNorReported() {
        val outside = File(baseDir, "outside.sav").apply { writeBytes(save(32816, 9)) }
        backup.writeBytes(save(32816, 0x22))
        Files.createSymbolicLink(battery.toPath(), outside.absoluteFile.toPath())
        val id = identityOf(crystal)

        assertFalse(saves.getBatterySaveInfo(id).exists)
        assertTrue(play(crystal) is SwitchResult.Failure)
        assertNull("never reached the core", bridge.loaded)

        // The same once the ROM is active, when recovery and info know the valid sizes.
        saves.setActiveGame(id)
        assertFalse(saves.loadBatterySave(id))
        assertFalse(saves.getBatterySaveInfo(id).exists)
        assertFalse(saves.exportBatterySave(id, java.io.ByteArrayOutputStream()))
        assertNull(bridge.loaded)
        assertTrue(Files.isSymbolicLink(battery.toPath()))
        assertArrayEquals(save(32816, 9), outside.readBytes())
        assertArrayEquals(save(32816, 0x22), backup.readBytes())
    }

    @Test
    fun recoveryNeverWritesThroughALinkedExclusionMarker() {
        val victim = File(baseDir, "victim.sav").apply { writeBytes(save(500, 7)) }
        val link = File(battery.parentFile, "battery.sav.no_autoload.tmp").toPath()
        Files.createSymbolicLink(link, victim.absoluteFile.toPath())
        backup.writeBytes(save(32816, 0x22))
        val id = identityOf(crystal)

        // A truncated and a missing save both ask for recovery from the backup.
        for (truncated in listOf(true, false)) {
            if (truncated) battery.writeBytes(save(100, 0x11)) else battery.delete()
            saves.activeIdentity = null

            assertFalse(saves.getBatterySaveInfo(id).exists)
            assertTrue(play(crystal) is SwitchResult.Failure)
            saves.setActiveGame(id)
            assertFalse(saves.loadBatterySave(id))
            assertFalse(saves.getBatterySaveInfo(id).exists)

            assertArrayEquals(save(500, 7), victim.readBytes())
            assertTrue(Files.isSymbolicLink(link))
            assertEquals(truncated, battery.exists())
            assertArrayEquals(save(32816, 0x22), backup.readBytes())
            assertNull(bridge.loaded)
        }

        // Without the link the same backup is recovered.
        saves.activeIdentity = null
        Files.delete(link)
        assertTrue(play(crystal) is SwitchResult.Success)
        assertArrayEquals(save(32816, 0x22), bridge.loaded)
    }

    @Test
    fun importRefusesLinkedStagingCandidateOrStagingDirectoryWithoutTouchingBackup() {
        assertTrue(play(crystal) is SwitchResult.Success)
        val id = requireNotNull(saves.activeIdentity)
        backup.writeBytes(save(32816, 0x22))
        val stagingRoot = saves.getStagingFile(id, "import_candidate.tmp").parentFile!!
        val candidateLink = File(stagingRoot, "${id.storageKey}__import_candidate.tmp").toPath()
        Files.createSymbolicLink(candidateLink, backup.absoluteFile.toPath())

        val candidateOutcome = saves.importBatterySaveDetailed(id, java.io.ByteArrayInputStream(save(32816, 0x77)))
        assertFalse("import must refuse linked staging candidate", candidateOutcome.success)
        assertArrayEquals("protected .bak must be untouched", save(32816, 0x22), backup.readBytes())
        assertTrue("link itself must remain untouched", Files.isSymbolicLink(candidateLink))

        // Linked rollback target must also be refused before nativeFlushSaveRam writes through it.
        Files.delete(candidateLink)
        val rollbackLink = File(stagingRoot, "${id.storageKey}__import_rollback.sav").toPath()
        Files.createSymbolicLink(rollbackLink, backup.absoluteFile.toPath())
        val rollbackOutcome = saves.importBatterySaveDetailed(id, java.io.ByteArrayInputStream(save(32816, 0x77)))
        assertFalse("import must refuse linked rollback file", rollbackOutcome.success)
        assertArrayEquals("protected .bak must be untouched", save(32816, 0x22), backup.readBytes())

        // Linked save_staging root must also be refused.
        Files.delete(rollbackLink)
        stagingRoot.deleteRecursively()
        val outsideDir = File(baseDir, "outside_staging").apply { mkdirs() }
        Files.createSymbolicLink(stagingRoot.toPath(), outsideDir.absoluteFile.toPath())
        val dirOutcome = saves.importBatterySaveDetailed(id, java.io.ByteArrayInputStream(save(32816, 0x77)))
        assertFalse("import must refuse linked save_staging directory", dirOutcome.success)
        assertArrayEquals("protected .bak must be untouched", save(32816, 0x22), backup.readBytes())
    }

    private companion object {
        const val SRAM = 32768
        val MBC3_SIZES = listOf(32768, 32812, 32816)
    }
}
