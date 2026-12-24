package com.dualdex.sprites

import com.dualdex.companion.CompanionTab
import com.dualdex.companion.CompanionViewModel
import com.dualdex.emulator.LibretroCoreBridge
import com.dualdex.emulator.LibretroCoreCoordinator
import com.dualdex.emulator.RomIdentity
import com.dualdex.emulator.SaveStateManager
import com.dualdex.pokemon.DecodedIcon
import com.dualdex.pokemon.RomIconTableSpec
import com.dualdex.pokemon.VanillaMonIconSpec
import com.dualdex.romhack.ProfileMatchMethod
import com.dualdex.romhack.RomCompatibility
import com.dualdex.romhack.RomHackProfile
import com.dualdex.romhack.RuntimeRomTrust
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GbaRomIconExtractorTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val base = GbaRomPointerTable.ROM_BASE
    private val pattern = { f: Int, x: Int, y: Int -> (x * 3 + y * 5 + f) % 16 }

    private fun extract(rom: SyntheticIconRom, species: Int, spec: RomIconTableSpec = rom.spec, form: Int = 0) =
        GbaRomIconExtractor.extract(GbaRomPointerTable.of(rom.bytes), species, spec, form)

    private fun assertPixels(icon: DecodedIcon?, palette: Int, pixelOf: (Int, Int, Int) -> Int) {
        assertEquals(2, icon!!.frames.size)
        for (f in 0..1) {
            val expected = IntArray(1024) { SyntheticIconRom.argbOf(palette, pixelOf(f, it % 32, it / 32)) }
            assertArrayEquals("frame $f", expected, icon.frames[f])
        }
    }

    // ---- Extraction ----

    @Test
    fun extractsUncompressedIconsPixelByPixel() {
        val other = { _: Int, x: Int, _: Int -> x % 16 }
        val rom = SyntheticIconRom().addIcon(1, palette = 0, pattern).addIcon(5, palette = 2, other)
        assertPixels(extract(rom, 1), 0, pattern)
        assertPixels(extract(rom, 5), 2, other)
    }

    @Test
    fun extractsLz77IconsPixelByPixelEvenAtTheEndOfTheRom() {
        val rom = SyntheticIconRom(lz77 = true).addIcon(1, palette = 1, pattern)
        assertPixels(extract(rom, 1), 1, pattern)
        // Same icon with the ROM cut right after its stream: 4 header + 1024 data + 128 flag bytes.
        val cut = GbaRomPointerTable.of(rom.bytes.copyOf(SyntheticIconRom.ICONS + 1156))
        assertPixels(GbaRomIconExtractor.extract(cut, 1, rom.spec), 1, pattern)
        val truncated = GbaRomPointerTable.of(rom.bytes.copyOf(SyntheticIconRom.ICONS + 1155))
        assertNull(GbaRomIconExtractor.extract(truncated, 1, rom.spec))
    }

    @Test
    fun compressionIsDeclaredNeverGuessed() {
        val raw = SyntheticIconRom().addIcon(1, 0, pattern)
        assertNull(extract(raw, 1, raw.spec.copy(iconDataLz77 = true)))
        val small = SyntheticIconRom(lz77 = true).addIcon(1, 0, pattern)
        SyntheticIconRom.literalLz77(ByteArray(512)).copyInto(small.bytes, SyntheticIconRom.ICONS)
        assertNull("one frame is not a two-frame sheet", extract(small, 1))
    }

    @Test
    fun rejectsBadIconPointers() {
        val badPointers = longArrayOf(
            0L, 0x02000000L, base - 4, base + 0x4000, base + 0x4000 - 1020, base + 0x1002, 0x0A000000L, 0xFFFFFFFFL,
            base + SyntheticIconRom.PALETTE_TABLE // would draw a table as pixels
        )
        for (pointer in badPointers) {
            val rom = SyntheticIconRom().addIcon(1, 0, pattern)
            rom.u32(SyntheticIconRom.POINTERS + 4, pointer)
            assertNull("pointer 0x${pointer.toString(16)}", extract(rom, 1))
        }
    }

    @Test
    fun rejectsBadSpeciesPalettesAndTables() {
        val rom = SyntheticIconRom().addIcon(1, 0, pattern)
        assertNotNull(extract(rom, 1))
        assertNull(extract(rom, -1))
        assertNull(extract(rom, 8))

        val spec = rom.spec
        assertNull("unaligned", extract(rom, 1, spec.copy(iconPtrTableGba = spec.iconPtrTableGba + 2)))
        assertNull("overlapping", extract(rom, 1, spec.copy(paletteIndexTableGba = spec.iconPtrTableGba + 31)))
        assertNull("past the end", extract(rom, 1, spec.copy(speciesCount = 0x1000)))
        assertNull("not in ROM", extract(rom, 1, spec.copy(paletteTableGba = 0L)))
        assertNull(GbaRomIconExtractor.extract(GbaRomPointerTable.of(ByteArray(0)), 1, spec))

        rom.bytes[SyntheticIconRom.PALETTE_INDICES + 1] = 3
        assertNull("palette index out of range", extract(rom, 1))
        rom.bytes[SyntheticIconRom.PALETTE_INDICES + 1] = 0
        rom.u32(SyntheticIconRom.PALETTE_TABLE, base + 0x3FF0)
        assertNull("palette straddles the end", extract(rom, 1))
    }

    @Test
    fun rejectsPalettePointersIntoAnyTable() {
        val tables = mapOf(
            "icon pointers" to SyntheticIconRom.POINTERS, // 0x08000100
            "last icon pointer" to SyntheticIconRom.POINTERS + 28,
            "ends inside the icon pointers" to SyntheticIconRom.POINTERS - 28,
            "palette indices" to SyntheticIconRom.PALETTE_INDICES,
            "palette table" to SyntheticIconRom.PALETTE_TABLE
        )
        for ((name, target) in tables) {
            val rom = SyntheticIconRom().addIcon(1, 0, pattern)
            rom.u32(SyntheticIconRom.PALETTE_TABLE, base + target)
            assertNull(name, extract(rom, 1))
        }
        // Directly before a table is still fine.
        val rom = SyntheticIconRom().addIcon(1, 0, pattern)
        rom.u32(SyntheticIconRom.PALETTE_TABLE, base + SyntheticIconRom.POINTERS - 32)
        assertNotNull(extract(rom, 1))
    }

    @Test
    fun rejectsCompressedSheetsThatRunIntoATable() {
        // A literal stream at 0x08001000 with the palette-index table inside it, at 0x08001004.
        val rom = SyntheticIconRom(lz77 = true).addIcon(1, 0) { _, _, _ -> 0 }
        val stream = base + SyntheticIconRom.ICONS
        assertNotNull(extract(rom, 1))
        assertEquals(0, rom.bytes[SyntheticIconRom.ICONS + 4 + 1].toInt())
        assertNull(extract(rom, 1, rom.spec.copy(paletteIndexTableGba = stream + 4)))
        // The stream uses 1156 bytes: a table over its last byte is rejected, one right after is not.
        assertNull(extract(rom, 1, rom.spec.copy(paletteIndexTableGba = stream + 1155)))
        assertNotNull(extract(rom, 1, rom.spec.copy(paletteIndexTableGba = stream + 1156)))
    }

    @Test
    fun unownUsesItsLetterOnlyWhenTheLayoutIsKnown() {
        // Two bits each from bytes 3..0, base 4, mod 28.
        assertEquals(0, GbaRomIconExtractor.unownForm(0L))
        assertEquals(27, GbaRomIconExtractor.unownForm(0x00010203L))
        assertEquals(0, GbaRomIconExtractor.unownForm(0x00010300L)) // 28 % 28
        assertEquals(3, GbaRomIconExtractor.unownForm(0x03030303L)) // 255 % 28
        assertEquals(3, GbaRomIconExtractor.formFor(201, 0x03030303L))
        assertEquals(0, GbaRomIconExtractor.formFor(25, 0x03030303L))

        val rom = SyntheticIconRom(speciesCount = 240).addIcon(201, 0, pattern).addIcon(215, 1, pattern)
        val known = rom.spec.copy(unownFormBaseId = 213)
        assertPixels(extract(rom, 201, known), 0, pattern)
        assertPixels(extract(rom, 201, known, form = 3), 1, pattern)
        assertNull(extract(rom, 201, rom.spec, form = 3))
        assertNull(extract(rom, 25, known, form = 3))
        assertNull(extract(rom, 201, known, form = 28))
    }

    // ---- Which ROMs may be read ----

    private val sha = "a".repeat(64)
    private fun profile(tables: Map<String, RomIconTableSpec>, vararg hashes: String = arrayOf(sha)) = RomHackProfile(
        id = "synthetic", name = "Synthetic", baseGame = "FireRed", gameId = 2, sha256Hashes = hashes.toList(),
        isVerified = true, memoryLayoutVerified = true, iconTables = tables
    )

    private fun trust(profile: RomHackProfile, sha256: String) =
        RuntimeRomTrust.from(RomCompatibility.verified(profile, sha256), sha256)

    @Test
    fun onlyAnExactlyVerifiedRomResolvesTables() {
        val spec = SyntheticIconRom().spec
        val declared = profile(mapOf(sha to spec))
        val verified = trust(declared, sha)
        assertEquals(spec, RuntimeIconTables.resolve(declared, verified))
        assertNull("no table", RuntimeIconTables.resolve(profile(emptyMap()), verified))
        assertNull(RuntimeIconTables.resolve(declared, RuntimeRomTrust()))
        assertNull(RuntimeIconTables.resolve(declared, verified.copy(matchMethod = ProfileMatchMethod.DEFAULT_FALLBACK)))
        assertNull(RuntimeIconTables.resolve(declared, verified.copy(activeRomSha256 = "b".repeat(64))))
        assertNull(RuntimeIconTables.resolve(declared, verified.copy(profileVerified = false)))
        assertNull(RuntimeIconTables.resolve(declared, verified.copy(memoryLayoutVerified = false)))

        val other = "b".repeat(64)
        val twoBuilds = profile(mapOf(sha to spec), sha, other)
        assertNull("a table is never shared with another build", RuntimeIconTables.resolve(twoBuilds, trust(twoBuilds, other)))
    }

    @Test
    fun everyPinnedVanillaProfileHashHasItsOwnRetailTable() {
        val profilesDir = listOf("src/main/assets/profiles", "app/src/main/assets/profiles").map(::File).first { it.isDirectory }
        val pinned = RuntimeIconTables.RETAIL_BUILDS.mapNotNull { it.sha256 }.toSet()
        val vanilla = com.dualdex.romhack.ProfileLoader.loadAllProfiles(profilesDir).filter { it.id.startsWith("vanilla_") }
        assertEquals(5, vanilla.size)
        assertEquals(vanilla.flatMap { it.sha256Hashes }.toSet(), pinned)
        for (profile in vanilla) for (hash in profile.sha256Hashes) {
            val build = RuntimeIconTables.RETAIL_BUILDS.single { it.sha256 == hash }
            assertTrue(build.name, build.name.startsWith(profile.baseGame))
            assertEquals(build.spec, RuntimeIconTables.resolve(profile, trust(profile, hash)))
        }
    }

    @Test
    fun retailTablesMatchThePretSymbolLayout() {
        assertEquals(11, RuntimeIconTables.RETAIL_BUILDS.size)
        assertEquals(11, RuntimeIconTables.RETAIL_BUILDS.map { it.sha1 }.toSet().size)
        val fireRed = RuntimeIconTables.RETAIL_BUILDS.first().spec
        assertEquals(VanillaMonIconSpec(0x083D37A0L, 0x083D3E80L, 0x083D4038L, 440, unownFormBaseId = 413), fireRed)
        val emerald = RuntimeIconTables.RETAIL_BUILDS.single { it.name == "Emerald" }.spec
        assertEquals(0x0857C388L, emerald.paletteIndexTableGba)
        assertEquals(0x0857C540L, emerald.paletteTableGba)
        val sapphire = RuntimeIconTables.RETAIL_BUILDS.last().spec
        assertEquals(0x083BC478L, sapphire.paletteIndexTableGba)
        assertEquals(0x083BC630L, sapphire.paletteTableGba)
    }

    // ---- Cache ----

    private fun romFile(rom: SyntheticIconRom, name: String = "rom.gba"): File =
        temp.newFile(name).apply { writeBytes(rom.bytes) }

    private fun shaOf(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun open(file: File, sha256: String = shaOf(file.readBytes()), dir: File = temp.root): VerifiedRomFile? =
        VerifiedRomFile.open(file, dir, sha256)

    /** Runs loads inline, so the first get() returns null and the second sees the result. */
    private fun inlineCache(maxEntries: Int = 48) =
        RuntimePokemonIconCache(CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined, maxEntries)

    private class QueueDispatcher : CoroutineDispatcher() {
        val queue = ArrayDeque<Runnable>()
        override fun dispatch(context: CoroutineContext, block: Runnable) { queue.add(block) }
        fun runAll() { while (queue.isNotEmpty()) queue.removeFirst().run() }
    }

    @Test
    fun cacheReturnsNullUntilTheBackgroundLoadPublishes() {
        val rom = SyntheticIconRom().addIcon(1, 0, pattern)
        val sha = shaOf(rom.bytes)
        val io = QueueDispatcher()
        val cache = RuntimePokemonIconCache(CoroutineScope(io), io)
        cache.bind(open(romFile(rom))!!, rom.spec)
        val before = cache.revision.value
        assertNull(cache.get(sha, 1))
        assertNull(cache.get(sha, 1))
        assertEquals("one load per icon", 1, io.queue.size)
        assertEquals(before, cache.revision.value)
        io.runAll()
        assertTrue(cache.revision.value > before)
        assertPixels(cache.get(sha.uppercase(), 1), 0, pattern)
        assertNull("another ROM's hash", cache.get("b".repeat(64), 1))
        assertNull(cache.get(null, 1))
    }

    @Test
    fun failedIconsAreNotRetriedAndNeverRepaint() {
        val rom = SyntheticIconRom()
        val sha = shaOf(rom.bytes)
        val io = QueueDispatcher()
        val cache = RuntimePokemonIconCache(CoroutineScope(io), io)
        cache.bind(open(romFile(rom))!!, rom.spec)
        val before = cache.revision.value
        assertNull(cache.get(sha, 1))
        io.runAll()
        assertNull(cache.get(sha, 1))
        assertEquals(0, io.queue.size)
        assertEquals(before, cache.revision.value)
    }

    @Test
    fun cacheIsBoundedAndEvictsLeastRecentlyUsed() {
        val rom = SyntheticIconRom()
        for (species in 1..3) rom.addIcon(species, 0, pattern)
        val sha = shaOf(rom.bytes)
        val cache = inlineCache(maxEntries = 4) // two two-frame icons
        cache.bind(open(romFile(rom))!!, rom.spec)
        cache.get(sha, 1)
        cache.get(sha, 2)
        assertNotNull(cache.get(sha, 1)) // 2 is now the oldest
        cache.get(sha, 3)
        assertEquals(4, cache.size())
        assertNotNull(cache.get(sha, 1))
        assertNotNull(cache.get(sha, 3))
        assertNull(cache.get(sha, 2))
    }

    @Test
    fun switchingOrClosingTheRomDropsEveryIconAndStaleLoads() {
        val romA = SyntheticIconRom().addIcon(1, 0, pattern).addIcon(2, 0, pattern)
        val romB = SyntheticIconRom().addIcon(1, 2, pattern)
        val shaA = shaOf(romA.bytes)
        val shaB = shaOf(romB.bytes)
        val io = QueueDispatcher()
        val cache = RuntimePokemonIconCache(CoroutineScope(io), io)
        val openA = open(romFile(romA, "a.gba"))!!
        val openB = open(romFile(romB, "b.gba"))!!
        cache.bind(openA, romA.spec)
        cache.get(shaA, 1)
        io.runAll()
        assertEquals(2, cache.size())

        cache.get(shaA, 2) // still queued when the ROM changes
        cache.bind(openB, romB.spec)
        assertFalse("the old ROM file is closed", openA.isOpen)
        assertEquals(0, cache.size())
        assertNull(cache.get(shaA, 1))
        assertNull(cache.get(shaB, 1))
        io.runAll()
        assertPixels(cache.get(shaB, 1), 2, pattern)
        assertEquals("the stale load left nothing behind", 2, cache.size())

        cache.purge() // core unload: icons go, a recovered session may load them again
        assertEquals(0, cache.size())
        assertTrue(openB.isOpen)
        val afterPurge = cache.revision.value
        cache.purge()
        assertEquals(afterPurge, cache.revision.value)
        cache.get(shaB, 1)
        cache.clear()
        assertFalse("closing the session closes its file", openB.isOpen)
        io.runAll()
        assertEquals(0, cache.size())
        assertNull(cache.get(shaB, 1))
        assertEquals(0, io.queue.size)
    }

    // ---- Verified ROM file ----

    @Test
    fun onlyBytesMatchingTheDigestOpen() {
        val file = romFile(SyntheticIconRom().addIcon(1, 0, pattern))
        val sha = shaOf(file.readBytes())
        assertNull("made-up digest", open(file, "a".repeat(64)))
        open(file, sha.uppercase())!!.use { assertEquals(sha, it.sha256) }

        // Replaced after the caller hashed it, with the same length and timestamp.
        val modified = file.lastModified()
        file.writeBytes(file.readBytes().also { it[SyntheticIconRom.ICONS]++ })
        assertTrue(file.setLastModified(modified))
        assertNull(open(file, sha))
    }

    @Test
    fun replacedRomBytesAreNeverDecodedUnderTheOldDigest() {
        val original = SyntheticIconRom().addIcon(1, 0, pattern).addIcon(2, 0, pattern)
        val other = SyntheticIconRom().addIcon(1, 2) { _, x, _ -> x % 16 }.addIcon(2, 2) { _, x, _ -> x % 16 }
        assertEquals(original.bytes.size, other.bytes.size)
        val sha = shaOf(original.bytes)

        // Another file renamed over the pathname: reads stay on the verified file.
        val renamed = romFile(original, "renamed.gba")
        val renamedModified = renamed.lastModified()
        val cache = inlineCache()
        cache.bind(open(renamed)!!, original.spec)
        val replacement = romFile(other, "replacement.gba")
        Files.move(replacement.toPath(), renamed.toPath(), StandardCopyOption.REPLACE_EXISTING)
        assertTrue(renamed.setLastModified(renamedModified))
        assertArrayEquals(other.bytes, renamed.readBytes())
        cache.get(sha, 1)
        assertPixels(cache.get(sha, 1), 0, pattern)
        cache.clear()

        // The same file overwritten in place: its bytes no longer match, so nothing is decoded.
        val overwritten = romFile(original, "overwritten.gba")
        val overwrittenModified = overwritten.lastModified()
        cache.bind(open(overwritten)!!, original.spec)
        cache.get(sha, 1)
        assertPixels(cache.get(sha, 1), 0, pattern)
        overwritten.writeBytes(other.bytes)
        assertTrue(overwritten.setLastModified(overwrittenModified))
        cache.get(sha, 2)
        assertNull(cache.get(sha, 2))
        assertPixels(cache.get(sha, 1), 0, pattern)
    }

    @Test
    fun refusesLinksDirectoriesMissingEmptyAndOutsideFiles() {
        val rom = SyntheticIconRom().addIcon(1, 0, pattern)
        val sha = shaOf(rom.bytes)
        val files = temp.newFolder("files")
        val cacheDir = File(files, "rom_cache").apply { mkdir() }
        val real = File(cacheDir, "rom.gba").apply { writeBytes(rom.bytes) }
        open(real, sha, files)!!.close()

        val link = Files.createSymbolicLink(cacheDir.toPath().resolve("link.gba"), real.toPath()).toFile()
        assertNull("symlinked file", open(link, sha, files))
        assertNull("directory", open(cacheDir, sha, files))
        assertNull("missing", open(File(cacheDir, "missing.gba"), sha, files))
        assertNull("empty", open(File(cacheDir, "empty.gba").apply { createNewFile() }, dir = files))
        assertNull("outside the trusted directory", open(romFile(rom, "outside.gba"), sha, files))
        assertNull("climbs out", open(File(files, "../outside.gba"), sha, files))
    }

    @Test
    fun refusesARomBelowASymlinkedParentDirectory() {
        val rom = SyntheticIconRom().addIcon(1, 0, pattern)
        val sha = shaOf(rom.bytes)
        val files = temp.newFolder("files")
        val elsewhere = temp.newFolder("elsewhere")
        val inside = File(files, "real").apply { mkdir() }
        for (target in listOf(elsewhere, inside)) {
            File(target, "synthetic.bin").writeBytes(rom.bytes)
            val romCache = files.toPath().resolve("rom_cache")
            Files.deleteIfExists(romCache)
            Files.createSymbolicLink(romCache, target.toPath())
            val throughLink = File(files, "rom_cache/synthetic.bin")
            assertTrue("the leaf itself is a regular file", Files.isRegularFile(throughLink.toPath(), LinkOption.NOFOLLOW_LINKS))
            assertNull(target.name, open(throughLink, sha, files))
        }

        // A link above the trusted directory is the system's (/data/user/0 on Android) and is fine.
        val alias = Files.createSymbolicLink(temp.root.toPath().resolve("alias"), files.toPath()).toFile()
        open(File(alias, "real/synthetic.bin"), sha, alias)!!.close()
    }

    @Test
    fun handlesTheLargestRomAndWritesNothing() {
        val rom = SyntheticIconRom().addIcon(1, 0, pattern)
        // A sparse 32 MiB image: the largest legal ROM.
        val file = romFile(rom)
        java.io.RandomAccessFile(file, "rw").use { it.setLength(GbaRomPointerTable.MAX_ROM_BYTES) }
        val sha = shaOf(file.readBytes())
        val modified = file.lastModified()
        val cache = inlineCache()
        val opened = open(file, sha)!!
        cache.bind(opened, rom.spec)
        cache.get(sha, 1)
        assertPixels(cache.get(sha, 1), 0, pattern)
        // A read that spans a chunk boundary, and the very last byte.
        val boundary = GbaRomPointerTable.ROM_BASE + VerifiedRomFile.CHUNK_BYTES
        assertArrayEquals(ByteArray(8), opened.table.read(boundary - 4, 8))
        assertEquals(0, opened.table.readByte(GbaRomPointerTable.ROM_LAST))
        cache.clear()
        assertNull("closed", opened.table.readByte(GbaRomPointerTable.ROM_LAST))
        assertEquals(listOf("rom.gba"), temp.root.list()!!.toList())
        assertEquals(modified, file.lastModified())
        assertEquals(GbaRomPointerTable.MAX_ROM_BYTES, file.length())

        java.io.RandomAccessFile(file, "rw").use { it.setLength(GbaRomPointerTable.MAX_ROM_BYTES + 1) }
        assertNull("oversized", open(file))
    }

    // ---- Session wiring ----

    private fun CompanionViewModel.load(rom: SyntheticIconRom, file: File, profileOf: (RomHackProfile) -> RomHackProfile = { it }) {
        val sha = shaOf(rom.bytes)
        val profile = profileOf(profile(mapOf(sha to rom.spec), sha))
        setRomSession(
            RomCompatibility.verified(profile, sha), RomIdentity.create(sha, file.name),
            romFile = file, romTrustedDir = temp.root
        )
    }

    private fun awaitIcon(vm: CompanionViewModel, sha: String, species: Int = 1): DecodedIcon? {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (System.nanoTime() < deadline) {
            vm.runtimeIconCache.get(sha, species)?.let { return it }
            Thread.sleep(5)
        }
        return null
    }

    @Test
    fun viewModelExtractsOnlyForVerifiedSessionsAndDropsIconsWhenTheyEnd() {
        val rom = SyntheticIconRom().addIcon(1, 0, pattern)
        val file = romFile(rom)
        val sha = shaOf(rom.bytes)
        val vm = CompanionViewModel(scope = CoroutineScope(Dispatchers.Default))

        vm.load(rom, file)
        assertPixels(awaitIcon(vm, sha), 0, pattern)
        vm.clearRomSession()
        assertEquals(0, vm.runtimeIconCache.size())
        assertNull(vm.runtimeIconCache.get(sha, 1))

        // Same file and tables, but the profile was never verified: nothing is bound to load.
        vm.load(rom, file) { it.copy(isVerified = false, memoryLayoutVerified = false) }
        assertNull(vm.runtimeIconCache.get(sha, 1))
        Thread.sleep(50)
        assertNull(vm.runtimeIconCache.get(sha, 1))
        assertEquals(0, vm.runtimeIconCache.size())
    }

    // ---- Close Game (needs no view, so a detached Settings screen cannot delay it) ----

    private class CloseGameBridge : LibretroCoreBridge {
        var onFlush: () -> Unit = {}
        var onUnload: () -> Unit = {}
        override fun getSaveRamSize() = 131072L
        override fun getSaveStateSize() = 1024L
        override fun saveState(statePath: String): Boolean {
            File(statePath).writeBytes(ByteArray(1024) { 3 })
            return true
        }
        override fun flushSaveRam(savePath: String): Boolean {
            onFlush()
            File(savePath).writeBytes(ByteArray(131072) { 5 })
            return true
        }
        override fun unloadRom(): Boolean {
            onUnload()
            return true
        }
    }

    private fun saveStates(bridge: CloseGameBridge) = LibretroCoreCoordinator(bridge).let { core ->
        SaveStateManager(customBaseDir = temp.newFolder("saves"), customCoordinator = core).also { it.coreBridge = bridge } to core
    }

    @Test
    fun closeGameEndsTheIconSessionEvenAfterLeavingSettingsDuringTheSave() {
        val rom = SyntheticIconRom().addIcon(1, 0, pattern).addIcon(2, 0, pattern)
        val sha = shaOf(rom.bytes)
        val saving = CountDownLatch(1)
        val finishSave = CountDownLatch(1)
        val bridge = CloseGameBridge()
        val (saves, core) = saveStates(bridge)
        val vm = CompanionViewModel(scope = CoroutineScope(Dispatchers.Default), coreCoordinator = core)
        vm.load(rom, romFile(rom))
        val identity = vm.activeRomIdentity.value!!
        saves.setActiveGame(identity)
        assertPixels(awaitIcon(vm, sha), 0, pattern)
        bridge.onFlush = { saving.countDown(); finishSave.await(5, TimeUnit.SECONDS) }

        vm.selectTab(CompanionTab.SETTINGS)
        val closed = AtomicBoolean()
        val closing = thread { closed.set(vm.closeGame(saves, identity)) }
        assertTrue(saving.await(5, TimeUnit.SECONDS))
        vm.selectTab(CompanionTab.PARTY) // Settings is detached while the save is still running
        assertEquals("still open until the save succeeds", identity, vm.activeRomIdentity.value)
        vm.runtimeIconCache.get(sha, 2) // a decode that may still be pending at the unload
        finishSave.countDown()
        closing.join(5_000)

        assertTrue(closed.get())
        assertNull(vm.activeRomIdentity.value)
        assertFalse(vm.runtimeRomTrust.value.hasActiveRom)
        assertNull(vm.runtimeIconCache.get(sha, 1))
        Thread.sleep(50)
        assertEquals("no pending decode published", 0, vm.runtimeIconCache.size())
        vm.close()
    }

    @Test
    fun lateCloseGameCleanupNeverEndsANewerSession() {
        val romA = SyntheticIconRom().addIcon(1, 0, pattern)
        val romB = SyntheticIconRom().addIcon(1, 2, pattern)
        val fileA = romFile(romA, "a.gba")
        val fileB = romFile(romB, "b.gba")
        val bridge = CloseGameBridge()
        val (saves, core) = saveStates(bridge)
        val vm = CompanionViewModel(scope = CoroutineScope(Dispatchers.Default), coreCoordinator = core)

        // Reopening the very same ROM is a new session too.
        for ((rom, file, palette) in listOf(Triple(romB, fileB, 2), Triple(romA, fileA, 0))) {
            vm.load(romA, fileA)
            val identityA = vm.activeRomIdentity.value!!
            saves.setActiveGame(identityA)
            bridge.onUnload = { vm.load(rom, file) } // opened before Close Game gets to its cleanup
            assertTrue(vm.closeGame(saves, identityA))
            assertEquals(shaOf(rom.bytes), vm.activeRomIdentity.value?.sha256)
            assertPixels(awaitIcon(vm, shaOf(rom.bytes)), palette, pattern)
        }

        val current = vm.romSessionToken
        assertFalse(vm.clearRomSession(current - 1))
        assertNotNull(vm.activeRomIdentity.value)
        assertTrue(vm.clearRomSession(current))
        assertNull(vm.activeRomIdentity.value)
        vm.close()
    }
}
