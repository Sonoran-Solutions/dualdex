package com.dualdex.emulator

import com.dualdex.pokemon.Gen1GameVariant
import com.dualdex.pokemon.Gen2GameVariant
import com.dualdex.settings.SettingsManager
import com.dualdex.system.SystemDescriptor
import com.dualdex.system.SystemId
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/** How a GB/GBC/GBA ROM switch reaches the core: system, options, save order, geometry. */
class GameBoySystemWiringTest {

    private lateinit var baseDir: File
    private lateinit var bridge: RecordingBridge
    private lateinit var saves: SaveStateManager
    private lateinit var manager: RomSessionManager
    private val core get() = manager.coreCoordinator

    private class RecordingBridge : LibretroCoreBridge {
        val events = mutableListOf<String>()
        var acceptsSave = true
        var loadOk = true
        override fun loadRom(romPath: String, system: SystemId?): Boolean {
            events += "load:$system"
            return loadOk
        }
        override fun setCoreOption(key: String, value: String): Boolean {
            events += "option:$key=$value"
            return true
        }
        override fun loadSaveRam(savePath: String): Boolean {
            events += "loadSave"
            return acceptsSave
        }
        override fun flushSaveRam(savePath: String): Boolean {
            File(savePath).writeBytes(ByteArray(32) { 0x7E })
            return true
        }
        override fun stepFrame(): Boolean {
            events += "step"
            return true
        }
    }

    @Before
    fun setUp() {
        baseDir = File("build/test_gb_wiring_${System.nanoTime()}").apply { mkdirs() }
        bridge = RecordingBridge()
        saves = SaveStateManager(customBaseDir = File(baseDir, "saves"), coreBridge = bridge)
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

    private fun rom(name: String, fill: Byte) = File(baseDir, name).apply { writeBytes(ByteArray(2048) { fill }) }

    private fun play(rom: File) = runBlocking { manager.switchRomFile(rom, emptyList()) }

    private fun identityOf(rom: File) = RomIdentity.create(RomIdentity.calculateSha256(rom), rom.name)

    private fun seedBattery(rom: File, bytes: ByteArray): File =
        saves.getCanonicalFile(identityOf(rom), "battery.sav").apply { writeBytes(bytes) }

    @Test
    fun eachSwitchLoadsWithTheSystemOfItsSourceFile() {
        for ((name, system) in listOf("Red.gb" to SystemId.GB, "Crystal.gbc" to SystemId.GBC, "Emerald.gba" to SystemId.GBA)) {
            bridge.events.clear()
            assertTrue(play(rom(name, name.length.toByte())) is SwitchResult.Success)
            assertEquals(listOf("load:$system"), bridge.events.filter { it.startsWith("load:") })
            assertEquals(system, core.activeSystem)
        }
    }

    @Test
    fun raConsoleFollowsTheLoadedSystem() {
        for ((name, console) in listOf("Red.gb" to 4, "Crystal.gbc" to 6, "Emerald.gba" to 5)) {
            play(rom(name, name.length.toByte()))
            val system = requireNotNull(core.raRom.value).system
            assertEquals(console, SystemDescriptor.forSystem(system).retroAchievementsConsoleId)
        }
    }

    @Test
    fun dmgPaletteIsSetBeforeAGbLoadOnlyAndCanBeCleared() {
        core.dmgPalettePreset = "Dark Green"
        play(rom("Red.gb", 1))
        core.dmgPalettePreset = null
        play(rom("Blue.gb", 2))
        play(rom("Crystal.gbc", 3))
        assertEquals(
            listOf(
                "option:mgba_gb_colors=Dark Green", "load:GB",
                "option:mgba_gb_colors=Grayscale", "load:GB",
                "load:GBC"
            ),
            bridge.events.filter { it.startsWith("option:") || it.startsWith("load:") }
        )
    }

    @Test
    fun batterySaveIsLoadedAfterTheRomAndBeforeTheFirstFrame() {
        val crystal = rom("Crystal.gbc", 4)
        seedBattery(crystal, ByteArray(32768 + 48))
        assertTrue(play(crystal) is SwitchResult.Success)
        core.stepFrame()
        assertEquals(
            listOf("load:GBC", "loadSave", "step"),
            bridge.events.filter { it == "load:GBC" || it == "loadSave" || it == "step" }
        )
    }

    @Test
    fun aSaveTheCoreRejectsSurvivesTheNextFlush() {
        val crystal = rom("Crystal.gbc", 5)
        val original = ByteArray(1234) { (it % 251).toByte() }
        val battery = seedBattery(crystal, original)
        bridge.acceptsSave = false

        repeat(2) { assertTrue(play(crystal) is SwitchResult.Success) } // the second switch flushes first

        assertEquals("the session's own save was flushed", 32L, battery.length())
        val kept = battery.parentFile!!.listFiles { f -> f.name.startsWith("battery.rejected-") && f.name.endsWith(".sav") }!!
        assertTrue(kept.any { it.readBytes().contentEquals(original) })
        assertArrayEquals(original, kept.first { it.length() == original.size.toLong() }.readBytes())
    }

    @Test
    fun aRejectedSaveThatCannotBeKeptAbortsTheSwitch() {
        val crystal = rom("Crystal.gbc", 6)
        val original = ByteArray(1234) { 9 }
        val battery = seedBattery(crystal, original)
        val digest = RomIdentity.calculateSha256(battery).take(16)
        // A non-empty directory where the copy's temp file belongs makes the backup fail.
        File(battery.parentFile, "battery.rejected-$digest.sav.tmp/occupied").mkdirs()
        bridge.acceptsSave = false

        val result = play(crystal)

        assertTrue(result is SwitchResult.Failure)
        assertArrayEquals(original, battery.readBytes())
        assertNull(core.activeSystem)
        assertNull(saves.activeIdentity)
    }

    @Test
    fun geometryIsPublishedAtLoadAndClearedAtUnload() {
        assertNull(core.systemVideoGeometry)
        play(rom("Red.gb", 1))
        assertEquals(CoreVideoGeometry(160, 144, 10f / 9f), core.systemVideoGeometry)
        assertEquals(10f / 9f, core.displayAspectFor(160, 144), 0f)
        // The previous GBA game's frame, or an SGB border, keeps its own shape.
        assertEquals(1.5f, CoreVideoGeometry.fromFrame(240, 160, core.displayAspectFor(240, 160)).displayAspect, 0f)
        assertEquals(CoreVideoGeometry.SQUARE_PIXELS, core.displayAspectFor(256, 224), 0f)

        play(rom("Emerald.gba", 2))
        assertEquals(CoreVideoGeometry.GBA_DEFAULT, core.systemVideoGeometry)

        core.unloadRom()
        assertNull(core.systemVideoGeometry)
        assertNull(core.activeSystem)
    }

    @Test
    fun aFailedLoadPublishesNoSystem() {
        bridge.loadOk = false
        assertTrue(play(rom("Red.gb", 1)) is SwitchResult.Failure)
        assertNull(core.activeSystem)
        assertNull(core.systemVideoGeometry)
        assertNull(core.raRom.value)
    }

    @Test
    fun gameBoyReadsAreNullWithoutAGameBoySession() {
        play(rom("Emerald.gba", 2))
        assertNull(core.readGen1Party(Gen1GameVariant.RED_BLUE))
        assertNull(core.readGen1Battle(Gen1GameVariant.YELLOW))
        assertNull(core.readGen2Party(Gen2GameVariant.GOLD_SILVER))
        assertNull(core.readGen2Battle(Gen2GameVariant.CRYSTAL))
    }

    @Test
    fun nativeIdsMatchDualDexSystemId() {
        assertEquals(listOf(1, 2, 3, 4), listOf(SystemId.GBA, SystemId.GB, SystemId.GBC, SystemId.NDS).map { it.nativeId })
        assertEquals(0, null.nativeId)
    }

    @Test
    fun consoleShadersExtendTheFourOriginalFilters() {
        assertEquals(listOf("NEAREST", "SHARP_BILINEAR", "LCD_GRID", "CRT_SCANLINE"), ShaderFilter.values().map { it.name })
        assertEquals(listOf("DMG_GREEN", "GBA_COLOR_CORRECT", "GBC_LCD_GRID"), ConsoleShader.values().map { it.name })
    }
}
