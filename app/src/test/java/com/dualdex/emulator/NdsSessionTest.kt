package com.dualdex.emulator

import com.dualdex.emulator.storage.UserFacingErrorMapper
import com.dualdex.settings.SettingsManager
import com.dualdex.system.SystemDescriptor
import com.dualdex.system.SystemId
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile

/** How an NDS ROM reaches the melonDS DS core, and what a DS session does not do. */
class NdsSessionTest {

    private lateinit var baseDir: File
    private lateinit var libDir: File
    private lateinit var bridge: RecordingBridge
    private lateinit var manager: RomSessionManager
    private lateinit var saves: SaveStateManager
    private val core get() = manager.coreCoordinator

    private class RecordingBridge : LibretroCoreBridge {
        val events = mutableListOf<String>()
        var loadCoreOk = true
        var serialized = 0
        var saveRamBytes = 32L
        var flushFails = false
        /** Save memory of each game by file content; null keeps the fixed [saveRamBytes] behavior. */
        var cartridgeSaveBytes: ((File) -> Int)? = null
        /** What the running game has in save memory. The native host gives every DS game a new core state. */
        var saveRam = ByteArray(0)
        override fun loadCore(coreLibPath: String): Boolean {
            events += "core:${File(coreLibPath).name}"
            return loadCoreOk
        }
        override fun loadRom(romPath: String, system: SystemId?): Boolean {
            events += "load:$system"
            return true
        }
        override fun loadGamePath(gamePath: String, system: SystemId): Boolean {
            events += "path:$system:${File(gamePath).extension}"
            cartridgeSaveBytes?.let {
                saveRam = ByteArray(it(File(gamePath))) { 0xFF.toByte() }
                saveRamBytes = saveRam.size.toLong()
            }
            return File(gamePath).isAbsolute && File(gamePath).isFile
        }
        override fun unloadRom(): Boolean {
            events += "unload"
            return true
        }
        override fun flushSaveRam(savePath: String): Boolean {
            if (saveRamBytes == 0L || flushFails) return false
            File(savePath).writeBytes(if (cartridgeSaveBytes != null) saveRam else ByteArray(saveRamBytes.toInt()) { 0x7E })
            return true
        }
        override fun loadSaveRam(savePath: String): Boolean {
            events += "battery"
            if (cartridgeSaveBytes == null) return true
            val bytes = File(savePath).readBytes()
            if (bytes.size != saveRam.size) return false
            saveRam = bytes
            return true
        }
        override fun getSaveRamSize(): Long = saveRamBytes
        override fun serializeStateBytes(): ByteArray {
            serialized++
            return ByteArray(4096) { serialized.toByte() }
        }
        override fun unserializeStateBytes(data: ByteArray): Boolean = true
        override fun setPointer(x: Int, y: Int, pressed: Boolean) { events += "pointer:$x,$y,$pressed" }
        override fun setMicActive(active: Boolean) { events += "mic:$active" }
        override fun setLidClosed(closed: Boolean) { events += "lid:$closed" }
        override fun readNdsMainRam(address: Int, out: ByteArray): Boolean {
            out.fill(0x5A)
            return address == 0x02000000
        }
    }

    @Before
    fun setUp() {
        baseDir = File("build/test_nds_session_${System.nanoTime()}").absoluteFile.apply { mkdirs() }
        libDir = File(baseDir, "lib").apply { mkdirs() }
        bridge = RecordingBridge()
        saves = SaveStateManager(customBaseDir = File(baseDir, "saves"), coreBridge = bridge)
        manager = managerWith(libDir)
    }

    private fun managerWith(nativeLibDir: File?) = RomSessionManager(
        saveStateManager = saves,
        settingsManager = SettingsManager(RomDurableResumeTest.FakeSharedPreferences()),
        customRomCacheDir = File(baseDir, "cache").apply { mkdirs() },
        coreBridge = bridge,
        nativeLibDir = nativeLibDir
    )

    @After
    fun tearDown() {
        core.cleanup()
        baseDir.deleteRecursively()
    }

    private fun installCores(vararg names: String) = names.forEach { File(libDir, it).writeText(it) }
    private fun installBothCores() =
        installCores(CoreLocator.CANONICAL_CORE_FILENAME, CoreLocator.MELONDSDS_CORE_FILENAME)

    private fun rom(name: String, bytes: ByteArray = ByteArray(2048) { name.length.toByte() }) =
        File(baseDir, name).apply { writeBytes(bytes) }

    private fun play(rom: File) = runBlocking { manager.switchRomFile(rom, emptyList()) }

    private fun loads() = bridge.events.filter { it.startsWith("core:") || it.startsWith("load:") || it.startsWith("path:") }

    @Test
    fun ndsLoadsByPathThroughItsOwnCoreAndGbaSwitchesBack() {
        installBothCores()
        for (name in listOf("Emerald.gba", "Red.gb", "Platinum.nds", "Diamond2.nds", "Crystal.gbc")) {
            assertTrue(name, play(rom(name)) is SwitchResult.Success)
        }
        assertEquals(
            listOf(
                "core:libmgba_libretro.so", "load:GBA", "load:GB",
                "core:libmelondsds_libretro.so", "path:NDS:nds", "path:NDS:nds",
                "core:libmgba_libretro.so", "load:GBC"
            ),
            loads()
        )
        assertEquals(File(libDir, "libmgba_libretro.so").absolutePath, core.loadedCorePath)
    }

    @Test
    fun theOldGameIsUnloadedBeforeTheCoreIsReplaced() {
        installBothCores()
        play(rom("Emerald.gba"))
        bridge.events.clear()
        play(rom("Platinum.nds"))
        assertTrue(bridge.events.indexOf("unload") in 0 until bridge.events.indexOf("core:libmelondsds_libretro.so"))
    }

    @Test
    fun anNdsSessionPublishesTheStackedFrameAndConsole18() {
        installBothCores()
        assertTrue(play(rom("Platinum.nds", ndsImage())) is SwitchResult.Success)
        assertEquals(SystemId.NDS, core.activeSystem)
        assertEquals(CoreVideoGeometry(256, 384, 2f / 3f), core.systemVideoGeometry)
        assertEquals(2f / 3f, CoreVideoGeometry.fromFrame(512, 768, core.displayAspectFor(512, 768)).displayAspect, 0f)

        val ra = requireNotNull(core.raRom.value)
        assertEquals(18, SystemDescriptor.forSystem(ra.system).retroAchievementsConsoleId)
        assertEquals("the RetroAchievements DS hash, not the file's MD5", NDS_IMAGE_RA_HASH, ra.md5)
    }

    @Test
    fun aMissingCoreIsExplainedAndLeavesTheRunningGameAlone() {
        installCores(CoreLocator.CANONICAL_CORE_FILENAME)
        play(rom("Emerald.gba"))
        val before = bridge.events.toList()
        val cached = File(baseDir, "cache").list().orEmpty().toSet()

        for (missing in listOf(manager, managerWith(null))) {
            val result = runBlocking { missing.switchRomFile(rom("Platinum.nds"), emptyList()) }
            val failure = result as SwitchResult.Failure
            assertEquals(UserFacingErrorMapper.missingNdsCore(), failure.reason)
            assertTrue("libmelondsds_libretro.so" in failure.reason)
            // Shown to the user as is: the message must survive sanitizing.
            assertEquals(failure.reason, UserFacingErrorMapper.sanitizeUserMessage(failure.reason, "sanitized away"))
        }
        assertEquals(before, bridge.events)
        assertEquals(SystemId.GBA, core.activeSystem)
        assertEquals(cached, File(baseDir, "cache").list().orEmpty().toSet())
    }

    @Test
    fun aCoreThatFailsToLoadEndsCleanlyAndTheNextGameReloadsItsOwn() {
        installBothCores()
        play(rom("Emerald.gba"))
        bridge.loadCoreOk = false
        val failure = play(rom("Platinum.nds")) as SwitchResult.Failure
        assertEquals(UserFacingErrorMapper.missingNdsCore(), failure.reason)
        assertNull(core.activeSystem)
        assertNull(core.loadedCorePath)
        assertNull(saves.activeIdentity)

        bridge.loadCoreOk = true
        bridge.events.clear()
        assertTrue(play(rom("Emerald.gba")) is SwitchResult.Success)
        assertEquals(listOf("core:libmgba_libretro.so", "load:GBA"), loads())
    }

    @Test
    fun aGameWithoutSaveMemoryCanStillBeLeft() {
        installBothCores()
        val homebrew = rom("Homebrew.nds")
        play(homebrew)
        bridge.saveRamBytes = 0
        assertTrue(play(rom("Platinum.nds")) is SwitchResult.Success)
        val identity = RomIdentity.create(RomIdentity.calculateSha256(homebrew), "Homebrew")
        assertFalse(saves.getCanonicalFile(identity, "battery.sav").exists())

        // With save memory, a flush that fails still protects the running game.
        bridge.saveRamBytes = 32
        play(homebrew)
        bridge.flushFails = true
        assertTrue(play(rom("Platinum.nds")) is SwitchResult.Failure)
        assertEquals(SystemId.NDS, core.activeSystem)
    }

    @Test
    fun consecutiveGamesEachGetTheirOwnBatteryAndHomebrewGetsNone() {
        installBothCores()
        val a = rom("GameA.nds", ByteArray(2048) { 0xA })
        val b = rom("GameB.nds", ByteArray(2048) { 0xB })
        val homebrew = rom("Homebrew.nds", ByteArray(2048) { 0xC })
        bridge.cartridgeSaveBytes = { if (it.readBytes()[0] == 0xC.toByte()) 0 else 64 }
        fun battery(rom: File) =
            saves.getCanonicalFile(RomIdentity.create(RomIdentity.calculateSha256(rom), rom.name), "battery.sav")
        val saveA = ByteArray(64) { 0x1A }
        val saveB = ByteArray(64) { 0x2B }
        val blank = ByteArray(64) { 0xFF.toByte() }

        assertTrue(play(a) is SwitchResult.Success)
        assertArrayEquals(blank, bridge.saveRam)
        bridge.saveRam = saveA.copyOf()

        assertTrue(play(b) is SwitchResult.Success)
        assertArrayEquals("B starts without A's battery", blank, bridge.saveRam)
        bridge.saveRam = saveB.copyOf()

        assertTrue(play(homebrew) is SwitchResult.Success)
        assertEquals(0, bridge.saveRam.size)
        assertArrayEquals(saveA, battery(a).readBytes())
        assertArrayEquals(saveB, battery(b).readBytes())

        for ((game, save) in listOf(a to saveA, b to saveB, a to saveA)) {
            bridge.events.clear()
            assertTrue(play(game) is SwitchResult.Success)
            assertArrayEquals(game.name, save, bridge.saveRam)
            assertTrue("installed after the load", bridge.events.lastIndexOf("battery") > bridge.events.indexOf("path:NDS:nds"))
        }
        assertFalse("homebrew has no battery file", battery(homebrew).exists())
        assertArrayEquals(saveA, battery(a).readBytes())
        assertArrayEquals(saveB, battery(b).readBytes())
    }

    @Test
    fun theLidIsOpenForEveryGameAndAfterAReset() {
        installBothCores()
        for (reopen in listOf<() -> Unit>(
            { play(rom("Other.nds")) }, { core.resetCore() }, { core.unloadRom() }, { play(rom("Emerald.gba")) }
        )) {
            play(rom("Platinum.nds"))
            assertFalse(core.ndsLidClosed)
            core.setLidClosed(true)
            assertTrue(core.ndsLidClosed)
            reopen()
            assertFalse(core.ndsLidClosed)
        }
    }

    @Test
    fun turningHardcoreOnOpensTheLid() {
        installBothCores()
        play(rom("Platinum.nds"))
        core.setLidClosed(true)
        bridge.events.clear()
        core.executeExclusive { core.setRaHardcoreLocked(true) }
        assertFalse(core.ndsLidClosed)
        assertEquals("the host agrees", listOf("lid:false"), bridge.events)

        // Neither setting the same mode again nor leaving Hardcore resets the core.
        core.setLidClosed(true)
        core.executeExclusive { core.setRaHardcoreLocked(true) }
        assertTrue(core.ndsLidClosed)
        core.executeExclusive { core.setRaHardcoreLocked(false) }
        assertTrue(core.ndsLidClosed)
    }

    /** Without a bridge, as in the app: the native client may or may not reset the core. */
    @Test
    fun theLidMatchesTheHostAfterTheNativeHardcoreSwitch() {
        for (hostResets in listOf(true, false)) {
            var hostLidClosed = false
            val switches = mutableListOf<Boolean>()
            val native = object : LibretroCoreCoordinator(bridge = null) {
                override fun setLidClosed(closed: Boolean) {
                    hostLidClosed = closed
                    super.setLidClosed(closed)
                }
                override fun raHardcoreNative(active: Boolean) {
                    switches += active
                    if (active && hostResets) hostLidClosed = false
                }
            }
            native.setLidClosed(true)
            assertTrue(native.ndsLidClosed && hostLidClosed)
            native.executeExclusive { native.setRaHardcoreLocked(true) }
            assertEquals(listOf(true), switches)
            assertFalse("host resets: $hostResets", hostLidClosed)
            assertEquals(hostLidClosed, native.ndsLidClosed)
        }
    }

    @Test
    fun rewindIsOffForNdsAndStaysOnForTheOthers() {
        installBothCores()
        core.setRewindEnabled(true)

        play(rom("Platinum.nds"))
        repeat(200) { assertTrue(core.stepFrame()) }
        core.resetCore()
        core.setRewindEnabled(true)
        repeat(200) { core.stepFrame() }
        assertEquals("NDS states are never serialized", 0, bridge.serialized)
        assertEquals(0, core.rewindStats().frameCount)
        assertFalse(core.rewindStep())

        for (name in listOf("Emerald.gba", "Red.gb", "Crystal.gbc")) {
            bridge.serialized = 0
            play(rom(name))
            repeat(200) { core.stepFrame() }
            assertTrue(name, bridge.serialized > 0 && core.rewindStats().frameCount > 0)
            assertTrue(name, core.rewindStep())
        }
    }

    @Test
    fun ndsInputAndRamGoThroughTheBridgeOnlyInAnNdsSession() {
        installBothCores()
        val out = ByteArray(4)
        play(rom("Emerald.gba"))
        assertFalse(core.readNdsMainRam(0x02000000, out))
        assertArrayEquals(ByteArray(4), out)

        play(rom("Platinum.nds"))
        assertTrue(core.readNdsMainRam(0x02000000, out))
        assertArrayEquals(ByteArray(4) { 0x5A }, out)
        assertFalse(core.readNdsMainRam(0x02400000, out))

        bridge.events.clear()
        core.setPointer(-5, 9, true)
        core.setMicActive(true)
        core.setLidClosed(true)
        assertEquals(listOf("pointer:-5,9,true", "mic:true", "lid:true"), bridge.events)
    }

    @Test
    fun theLoopIsPacedAtEachSystemsOwnRate() {
        assertEquals(59.8261, 1e9 / EmulationLoopController.frameIntervalNs(SystemId.NDS), 1e-3)
        for (system in listOf(SystemId.GBA, SystemId.GB, SystemId.GBC, null)) {
            assertEquals(59.7275, 1e9 / EmulationLoopController.frameIntervalNs(system), 1e-3)
        }
    }

    @Test
    fun aLargeRomIsHashedWithoutBeingHeldInMemory() {
        val big = File(baseDir, "Big.nds")
        val size = 64L * 1024 * 1024
        RandomAccessFile(big, "rw").use { it.setLength(size) }

        val before = allocatedBytes()
        val identity = RomIdentity.fromFile(big)
        val allocated = allocatedBytes() - before

        // SHA-256 of 64 MiB of zeros.
        assertEquals("3b6a07d0d404fab4e23b6d34bc6696a6a312dd92821332385e5af7c01c421351", identity.sha256)
        assertTrue("allocated $allocated bytes for a $size byte ROM", allocated < 4L * 1024 * 1024)
    }

    @Test
    fun imagesOver512MiBHaveNoIdentityAndNoHash() {
        val huge = File(baseDir, "Huge.nds")
        RandomAccessFile(huge, "rw").use { it.setLength(RomIdentity.MAX_ROM_BYTES + 1) }
        assertEquals(SystemDescriptor.forSystem(SystemId.NDS).maxRomBytes, RomIdentity.MAX_ROM_BYTES)
        assertEquals("", RomIdentity.calculateSha256(huge))
        assertEquals("", RomIdentity.calculateMd5(huge))
        assertFalse(RomIdentity.fromFile(huge).isValid)
    }

    @Test
    fun retroAchievementsHashMatchesRcheevos() {
        val image = ndsImage()
        assertEquals(NDS_IMAGE_RA_HASH, NdsRetroAchievementsHash.compute(rom("a.nds", image)))
        assertNotEquals(NDS_IMAGE_RA_HASH, RomIdentity.calculateMd5(image))

        val superCard = ByteArray(512).also {
            byteArrayOf(0x2E, 0, 0, 0xEA.toByte()).copyInto(it, 0)
            byteArrayOf(0x44, 0x46, 0x96.toByte(), 0).copyInto(it, 0xB0)
        }
        assertEquals(NDS_IMAGE_RA_HASH, NdsRetroAchievementsHash.compute(rom("b.nds", superCard + image)))

        assertNull("no header", NdsRetroAchievementsHash.compute(rom("short.nds", ByteArray(100))))
        assertNull("missing", NdsRetroAchievementsHash.compute(File(baseDir, "none.nds")))
        assertNull("ARM9 past the end", NdsRetroAchievementsHash.compute(rom("cut.nds", image.copyOf(0x1000))))
        val oversizedCode = image.copyOf().also { it.putU32(0x2C, 16 * 1024 * 1024) }
        assertNull("over 16 MiB of code", NdsRetroAchievementsHash.compute(rom("code.nds", oversizedCode)))
    }

    /** Heap bytes this thread has ever allocated. By reflection: unit tests compile against android.jar. */
    private fun allocatedBytes(): Long {
        val bean = Class.forName("java.lang.management.ManagementFactory").getMethod("getThreadMXBean").invoke(null)
        return Class.forName("com.sun.management.ThreadMXBean")
            .getMethod("getThreadAllocatedBytes", Long::class.javaPrimitiveType)
            .invoke(bean, Thread.currentThread().id) as Long
    }

    private fun ByteArray.putU32(at: Int, value: Int) {
        for (i in 0..3) this[at + i] = (value ushr (8 * i)).toByte()
    }

    /** Synthetic DS image: patterned bytes, a plausible header, and an icon block cut short by the end of file. */
    private fun ndsImage() = ByteArray(0x14500) { (it * 31 + 7 + (it shr 8)).toByte() }.also {
        it.putU32(0x20, 0x200)
        it.putU32(0x2C, 0x12345)
        it.putU32(0x30, 0x13000)
        it.putU32(0x3C, 0x345)
        it.putU32(0x68, 0x14000)
    }

    private companion object {
        /** `rc_hash_generate_from_file(18)` of the vendored rcheevos for [ndsImage]. */
        const val NDS_IMAGE_RA_HASH = "2379c1362384e1b438bc4f2a07ce49d4"
    }
}
