package com.dualdex.sprites

import com.dualdex.companion.CompanionViewModel
import com.dualdex.emulator.RomIdentity
import com.dualdex.pokemon.DecodedIcon
import com.dualdex.pokemon.RomIconTableSpec
import com.dualdex.pokemon.VanillaMonIconSpec
import com.dualdex.romhack.ProfileMatchMethod
import com.dualdex.romhack.RomCompatibility
import com.dualdex.romhack.RomHackProfile
import com.dualdex.romhack.RuntimeRomTrust
import java.io.File
import java.nio.file.Files
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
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
        val io = QueueDispatcher()
        val cache = RuntimePokemonIconCache(CoroutineScope(io), io)
        cache.bind(sha, romFile(rom), rom.spec)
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
        val io = QueueDispatcher()
        val cache = RuntimePokemonIconCache(CoroutineScope(io), io)
        cache.bind(sha, romFile(rom), rom.spec)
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
        val cache = inlineCache(maxEntries = 4) // two two-frame icons
        cache.bind(sha, romFile(rom), rom.spec)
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
        val romA = SyntheticIconRom().addIcon(1, 0, pattern)
        val romB = SyntheticIconRom().addIcon(1, 2, pattern)
        val shaB = "b".repeat(64)
        val io = QueueDispatcher()
        val cache = RuntimePokemonIconCache(CoroutineScope(io), io)
        val fileB = romFile(romB, "b.gba")
        cache.bind(sha, romFile(romA, "a.gba"), romA.spec)
        cache.get(sha, 1)
        io.runAll()
        assertEquals(2, cache.size())

        cache.get(sha, 2) // still queued when the ROM changes
        cache.bind(shaB, fileB, romB.spec)
        assertEquals(0, cache.size())
        assertNull(cache.get(sha, 1))
        assertNull(cache.get(shaB, 1))
        io.runAll()
        assertPixels(cache.get(shaB, 1), 2, pattern)
        assertEquals("the stale load left nothing behind", 2, cache.size())

        cache.purge() // core unload: icons go, a recovered session may load them again
        assertEquals(0, cache.size())
        val afterPurge = cache.revision.value
        cache.purge()
        assertEquals(afterPurge, cache.revision.value)
        cache.get(shaB, 1)
        cache.clear()
        io.runAll()
        assertEquals(0, cache.size())
        assertNull(cache.get(shaB, 1))

        cache.bind(shaB, fileB, null)
        assertNull(cache.get(shaB, 1))
        assertEquals(0, io.queue.size)
    }

    @Test
    fun refusesSymlinksDirectoriesMissingAndChangedFiles() {
        val rom = SyntheticIconRom().addIcon(1, 0, pattern)
        val real = romFile(rom)
        val link = Files.createSymbolicLink(temp.root.toPath().resolve("link.gba"), real.toPath()).toFile()
        for (file in listOf(link, temp.newFolder("dir.gba"), File(temp.root, "missing.gba"))) {
            val cache = inlineCache()
            cache.bind(sha, file, rom.spec)
            cache.get(sha, 1)
            assertNull(file.name, cache.get(sha, 1))
        }
        val cache = inlineCache()
        cache.bind(sha, real, rom.spec)
        real.appendBytes(ByteArray(4)) // no longer the file that was hashed
        cache.get(sha, 1)
        assertNull(cache.get(sha, 1))
    }

    @Test
    fun readsOnlyTheRangesAnIconNeedsAndWritesNothing() {
        val rom = SyntheticIconRom().addIcon(1, 0, pattern)
        // A sparse 32 MiB image: the largest legal ROM.
        val file = romFile(rom)
        java.io.RandomAccessFile(file, "rw").use { it.setLength(GbaRomPointerTable.MAX_ROM_BYTES) }
        val modified = file.lastModified()
        val cache = inlineCache()
        cache.bind(sha, file, rom.spec)
        cache.get(sha, 1)
        assertPixels(cache.get(sha, 1), 0, pattern)
        cache.clear()
        assertEquals(listOf("rom.gba"), temp.root.list()!!.toList())
        assertEquals(modified, file.lastModified())
        assertEquals(GbaRomPointerTable.MAX_ROM_BYTES, file.length())

        java.io.RandomAccessFile(file, "rw").use { it.setLength(GbaRomPointerTable.MAX_ROM_BYTES + 1) }
        assertNull("oversized", GbaRomPointerTable.withFile(file) { it })
    }

    // ---- Session wiring ----

    @Test
    fun viewModelExtractsOnlyForVerifiedSessionsAndDropsIconsWhenTheyEnd() {
        val rom = SyntheticIconRom().addIcon(1, 0, pattern)
        val file = romFile(rom)
        val identity = RomIdentity(sha, "Synthetic")
        val declared = profile(mapOf(sha to rom.spec))
        val vm = CompanionViewModel(scope = CoroutineScope(Dispatchers.Default))
        fun load(): DecodedIcon? {
            val deadline = System.nanoTime() + 5_000_000_000L
            while (System.nanoTime() < deadline) {
                vm.runtimeIconCache.get(sha, 1)?.let { return it }
                Thread.sleep(5)
            }
            return null
        }

        vm.setRomSession(RomCompatibility.verified(declared, sha), identity, romFile = file)
        assertPixels(load(), 0, pattern)
        vm.clearRomSession()
        assertEquals(0, vm.runtimeIconCache.size())
        assertNull(vm.runtimeIconCache.get(sha, 1))

        // Same file and tables, but the profile was never verified: nothing is bound to load.
        val unverified = declared.copy(isVerified = false, memoryLayoutVerified = false)
        vm.setRomSession(RomCompatibility.verified(unverified, sha), identity, romFile = file)
        assertNull(vm.runtimeIconCache.get(sha, 1))
        Thread.sleep(50)
        assertNull(vm.runtimeIconCache.get(sha, 1))
        assertEquals(0, vm.runtimeIconCache.size())
    }
}
