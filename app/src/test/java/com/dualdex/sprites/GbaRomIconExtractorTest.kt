package com.dualdex.sprites

import com.dualdex.companion.ActiveRomSession
import com.dualdex.companion.CompanionTab
import com.dualdex.companion.CompanionViewModel
import com.dualdex.emulator.EmulationPauseGate
import com.dualdex.emulator.LibretroCoreBridge
import com.dualdex.emulator.LibretroCoreCoordinator
import com.dualdex.emulator.LoadedRomStatus
import com.dualdex.emulator.PauseTicket
import com.dualdex.emulator.RomIdentity
import com.dualdex.emulator.RomSessionManager
import com.dualdex.emulator.SaveStateManager
import com.dualdex.emulator.SwitchResult
import com.dualdex.pokemon.DecodedIcon
import com.dualdex.pokemon.RomIconTableSpec
import com.dualdex.pokemon.VanillaMonIconSpec
import com.dualdex.romhack.ProfileMatchMethod
import com.dualdex.romhack.RomCompatibility
import com.dualdex.romhack.RomHackProfile
import com.dualdex.romhack.RuntimeRomTrust
import java.io.File
import java.io.IOException
import java.nio.channels.SeekableByteChannel
import java.nio.file.DirectoryStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.OpenOption
import java.nio.file.Path
import java.nio.file.SecureDirectoryStream
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.FileAttribute
import java.security.MessageDigest
import java.util.concurrent.ConcurrentLinkedDeque
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
    }

    @Test
    fun acceptsARomWhenALinkLiesAboveTheTrustedDirectory() {
        // Android's own layout: /data/user/0 links to /data/data.
        val rom = SyntheticIconRom()
        val user0 = temp.newFolder("user0")
        File(user0, "app/files/rom_cache").mkdirs()
        File(user0, "app/files/rom_cache/rom.gba").writeBytes(rom.bytes)
        val link = Files.createSymbolicLink(temp.root.toPath().resolve("user0_link"), user0.toPath()).toFile()
        val files = File(link, "app/files")
        open(File(files, "rom_cache/rom.gba"), shaOf(rom.bytes), files)!!.close()
    }

    @Test
    fun refusesARomWhenTheTrustedDirectoryIsItselfALink() {
        val rom = SyntheticIconRom()
        val sha = shaOf(rom.bytes)
        val app = temp.newFolder("app")
        val elsewhere = temp.newFolder("elsewhere")
        File(elsewhere, "rom_cache").mkdir()
        val target = File(elsewhere, "rom_cache/rom.gba").apply { writeBytes(rom.bytes) }
        open(target, sha, elsewhere)!!.close()

        val files = Files.createSymbolicLink(app.toPath().resolve("files"), elsewhere.toPath()).toFile()
        assertNull(open(File(files, "rom_cache/rom.gba"), sha, files))
    }

    @Test
    fun refusesEveryRomWithoutDescriptorRelativeTraversal() {
        val rom = SyntheticIconRom()
        val file = romFile(rom)
        var closed = false
        val opened = VerifiedRomFile.open(file, temp.root, shaOf(rom.bytes)) { path ->
            val real = Files.newDirectoryStream(path)
            object : DirectoryStream<Path> by real { // hides that it is a SecureDirectoryStream
                override fun close() { closed = true; real.close() }
            }
        }
        assertNull(opened)
        assertTrue("directory closed", closed)
        open(file)!!.close()
    }

    /** Opens real files, records the channel, and fails to close the directory [failingDepth] levels down. */
    private class FailingCloseDirectory(
        private val real: SecureDirectoryStream<Path>,
        private val failingDepth: Int,
        private val onOpened: (SeekableByteChannel) -> Unit
    ) : SecureDirectoryStream<Path> by real {
        override fun newDirectoryStream(path: Path, vararg options: LinkOption): SecureDirectoryStream<Path> =
            FailingCloseDirectory(real.newDirectoryStream(path, *options), failingDepth - 1, onOpened)

        override fun newByteChannel(
            path: Path,
            options: Set<OpenOption>,
            vararg attrs: FileAttribute<*>
        ): SeekableByteChannel = real.newByteChannel(path, options, *attrs).also(onOpened)

        override fun close() {
            real.close()
            if (failingDepth == 0) throw IOException("injected directory close failure")
        }
    }

    @Test
    fun closesTheOpenedRomWhenClosingAnyDirectoryFails() {
        val rom = SyntheticIconRom()
        val files = temp.newFolder("files")
        val file = File(files, "rom_cache/rom.gba").apply { parentFile!!.mkdir(); writeBytes(rom.bytes) }
        // Depths 0..2 are the parent of files, files, and rom_cache; at 3 nothing fails.
        for (depth in 0..3) {
            var leaf: SeekableByteChannel? = null
            val opened = VerifiedRomFile.open(file, files, shaOf(rom.bytes)) { path ->
                @Suppress("UNCHECKED_CAST")
                val real = Files.newDirectoryStream(path) as SecureDirectoryStream<Path>
                FailingCloseDirectory(real, depth) { leaf = it }
            }
            assertNotNull("the file was opened, depth $depth", leaf)
            if (depth < 3) {
                assertNull("depth $depth", opened)
            } else {
                opened!!.close()
            }
            assertFalse("leaked channel, depth $depth", leaf!!.isOpen)
        }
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

    private fun CompanionViewModel.load(
        rom: SyntheticIconRom,
        file: File,
        sessionToken: Long = 0L,
        profileOf: (RomHackProfile) -> RomHackProfile = { it }
    ): Boolean {
        val sha = shaOf(rom.bytes)
        val profile = profileOf(profile(mapOf(sha to rom.spec), sha))
        return setRomSession(
            RomCompatibility.verified(profile, sha), RomIdentity.create(sha, file.name),
            romFile = file, romTrustedDir = temp.root, sessionToken = sessionToken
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

    private open class CloseGameBridge : LibretroCoreBridge {
        var onFlush: () -> Unit = {}
        var onUnload: () -> Unit = {}
        var flushSucceeds = true
        override fun getSaveRamSize() = 131072L
        override fun getSaveStateSize() = 1024L
        override fun saveState(statePath: String): Boolean {
            File(statePath).writeBytes(ByteArray(1024) { 3 })
            return true
        }
        override fun flushSaveRam(savePath: String): Boolean {
            onFlush()
            if (!flushSucceeds) return false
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
        val identity = RomIdentity.create(sha, "rom.gba")
        val session = saves.setActiveGame(identity)
        assertTrue(vm.load(rom, romFile(rom), session))
        assertPixels(awaitIcon(vm, sha), 0, pattern)
        bridge.onFlush = { saving.countDown(); finishSave.await(5, TimeUnit.SECONDS) }

        vm.selectTab(CompanionTab.SETTINGS)
        val closed = AtomicBoolean()
        val closing = thread { closed.set(vm.closeGame(saves, ActiveRomSession(identity, session))) }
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
        val rom = SyntheticIconRom().addIcon(1, 0, pattern)
        val file = romFile(rom)
        val vm = CompanionViewModel(scope = CoroutineScope(Dispatchers.Default))
        assertTrue(vm.load(rom, file, sessionToken = 1))
        assertTrue(vm.load(rom, file, sessionToken = 2))
        assertFalse("an older load arriving late", vm.load(rom, file, sessionToken = 1))
        assertEquals(2L, vm.activeRomSession.value?.generation)

        assertFalse(vm.clearRomSession(1))
        assertNotNull(vm.activeRomIdentity.value)
        assertPixels(awaitIcon(vm, shaOf(rom.bytes)), 0, pattern)
        assertTrue(vm.clearRomSession(2))
        assertNull(vm.activeRomIdentity.value)
        vm.close()
    }

    /** A real [RomSessionManager] switching a real view model, with every core call recorded. */
    private inner class SwitchRig {
        val rom = SyntheticIconRom().addIcon(1, 0, pattern)
        val sha = shaOf(rom.bytes)
        val source = romFile(rom, "source.gba")
        val coreEvents = CopyOnWriteArrayList<String>()
        val bridge = object : CloseGameBridge() {
            override fun loadRom(romPath: String): Boolean { coreEvents += "load"; return true }
        }.apply {
            onFlush = { coreEvents += "flush" }
            onUnload = { coreEvents += "unload" }
        }
        val saves: SaveStateManager
        val core: LibretroCoreCoordinator
        val vm: CompanionViewModel
        private val manager: RomSessionManager

        init {
            val (saves, core) = saveStates(bridge)
            this.saves = saves
            this.core = core
            vm = CompanionViewModel(scope = CoroutineScope(Dispatchers.Default), coreCoordinator = core)
            manager = RomSessionManager(
                viewModel = vm, saveStateManager = saves, customCoordinator = core, coreBridge = bridge,
                customRomCacheDir = File(temp.newFolder("files"), "rom_cache").apply { mkdir() }
            )
        }

        fun switch(
            title: String = "Synthetic",
            onPause: () -> Unit = {},
            onResume: () -> Unit = {}
        ): SwitchResult = runBlocking {
            manager.switchRomFile(
                source, listOf(profile(mapOf(sha to rom.spec), sha)), title,
                onEmulationPause = onPause, onEmulationResume = onResume
            )
        }

        /** The published session is [token], its core is loaded, and its icons still decode. */
        fun assertSessionIsLive(token: Long) {
            assertEquals(token, saves.romSessionGeneration)
            assertEquals(token, vm.activeRomSession.value?.generation)
            assertEquals(sha, saves.activeIdentity?.sha256)
            assertEquals(sha, vm.activeRomIdentity.value?.sha256)
            assertEquals("load", coreEvents.last { it != "flush" })
            assertPixels(awaitIcon(vm, sha), 0, pattern)
        }
    }

    @Test
    fun closeDelayedUntilTheSameRomWasReopenedLeavesTheNewSessionAlone() {
        val rig = SwitchRig()
        assertTrue(rig.switch() is SwitchResult.Success)
        val session1 = rig.vm.activeRomSession.value!!

        // Accepted for session 1, but the worker stalls before it reaches the save lock.
        val resumeWorker = CountDownLatch(1)
        val closed = AtomicReference<Boolean>()
        val closing = thread {
            resumeWorker.await(5, TimeUnit.SECONDS)
            closed.set(rig.vm.closeGame(rig.saves, session1))
        }
        assertTrue(rig.switch() is SwitchResult.Success)
        val before = rig.coreEvents.toList()
        resumeWorker.countDown()
        closing.join(5_000)

        assertEquals("the reopened game was touched", before, rig.coreEvents.toList())
        assertEquals("refused", false, closed.get())
        rig.assertSessionIsLive(session1.generation + 1)
        rig.vm.close()
    }

    @Test
    fun repeatedCloseNeitherPausesNorResumesTheUnloadedSession() {
        val rig = SwitchRig()
        assertTrue(rig.switch() is SwitchResult.Success)
        val session = rig.vm.activeRomSession.value!!
        val touched = CopyOnWriteArrayList<String>()
        rig.vm.pauseEmulation = { touched += "pause"; null }
        rig.vm.resumeEmulation = { touched += "resume" }

        assertTrue(rig.vm.closeGame(rig.saves, session))
        assertEquals(listOf("pause"), touched.toList())
        assertNull(rig.vm.activeRomSession.value)
        assertNull(rig.vm.activeRomIdentity.value)
        assertTrue("the unloaded session is over", rig.saves.romSessionGeneration > session.generation)
        val before = rig.coreEvents.toList()

        assertFalse(rig.vm.closeGame(rig.saves, session))
        // Nor when the generation still matches but no game is loaded, as after a failed ROM switch.
        assertFalse(rig.vm.closeGame(rig.saves, session.copy(generation = rig.saves.romSessionGeneration)))
        assertEquals("only the first close paused", listOf("pause"), touched.toList())
        assertEquals("the core was touched", before, rig.coreEvents.toList())
        rig.vm.close()
    }

    /** The pause callbacks as EmulationSessionHolder binds them, with a UI thread that runs only on [drain]. */
    private inner class DeferredUi(private val rig: SwitchRig) {
        val gate = EmulationPauseGate { rig.saves.loadedGameGeneration }
        val queue = ConcurrentLinkedDeque<() -> Unit>()
        @Volatile var loopRunning = true

        init {
            rig.vm.pauseEmulation = { gate.pause { loopRunning = false } }
            rig.vm.resumeEmulation = { ticket ->
                gate.resume(ticket, post = { queue.addLast(it) }) { gate.startUnlessPaused { loopRunning = true } }
            }
        }

        /** A ROM switch that uses the callbacks as MainActivity does. */
        fun switch(onPaused: () -> Unit = {}): SwitchResult {
            var pause: PauseTicket? = null
            return rig.switch(
                onPause = { pause = rig.vm.pauseEmulation(); onPaused() },
                onResume = { rig.vm.resumeEmulation(pause) }
            )
        }

        fun drain() { while (queue.isNotEmpty()) queue.removeFirst()() }

        fun assertPaused(why: String) {
            assertTrue(why, gate.isPaused)
            assertFalse(why, loopRunning)
        }

        fun assertRunning(why: String) {
            assertFalse(why, gate.isPaused)
            assertTrue(why, loopRunning)
        }
    }

    @Test
    fun resumeOfAFailedCloseCannotRestartTheLoopAfterALaterCloseSucceeded() {
        val rig = SwitchRig()
        assertTrue(rig.switch() is SwitchResult.Success)
        val session = rig.vm.activeRomSession.value!!
        val ui = DeferredUi(rig)

        rig.bridge.flushSucceeds = false
        assertFalse("close A cannot save", rig.vm.closeGame(rig.saves, session))
        assertEquals("close A's resume is queued", 1, ui.queue.size)
        assertTrue("and has not run", ui.gate.isPaused)

        rig.bridge.flushSucceeds = true
        assertTrue("close B", rig.vm.closeGame(rig.saves, session))
        assertNull(rig.saves.activeIdentity)

        ui.drain()
        assertTrue("the stale resume cleared the pause", ui.gate.isPaused)
        assertFalse("the stale resume restarted the loop", ui.loopRunning)

        // The next game is not held back by the closed one.
        assertTrue(ui.switch() is SwitchResult.Success)
        ui.drain()
        assertFalse(ui.gate.isPaused)
        assertTrue(ui.loopRunning)
        rig.vm.close()
    }

    @Test
    fun failedCloseResumesUnlessAnotherPauseCameFirst() {
        val rig = SwitchRig()
        assertTrue(rig.switch() is SwitchResult.Success)
        val session = rig.vm.activeRomSession.value!!
        val ui = DeferredUi(rig)
        rig.bridge.flushSucceeds = false

        assertFalse(rig.vm.closeGame(rig.saves, session))
        ui.drain()
        assertFalse("the game goes on after a failed close", ui.gate.isPaused)
        assertTrue(ui.loopRunning)

        // The other ticket alone refuses it: the game is still loaded, as while a later close is saving.
        assertFalse(rig.vm.closeGame(rig.saves, session))
        rig.vm.pauseEmulation()
        assertNotNull(rig.saves.activeIdentity)
        ui.drain()
        assertTrue(ui.gate.isPaused)
        assertFalse(ui.loopRunning)
        rig.vm.close()
    }

    @Test
    fun failedCloseCannotClearThePauseOfASwitchWaitingForIt() {
        val rig = SwitchRig()
        assertTrue(rig.switch() is SwitchResult.Success)
        val session = rig.vm.activeRomSession.value!!
        val ui = DeferredUi(rig)

        // 1. Close A holds the save lock while it writes the save.
        val closeSaving = CountDownLatch(1)
        val failClose = CountDownLatch(1)
        rig.bridge.flushSucceeds = false
        rig.bridge.onFlush = { closeSaving.countDown(); failClose.await(5, TimeUnit.SECONDS) }
        val closed = AtomicReference<Boolean>()
        val closing = thread { closed.set(rig.vm.closeGame(rig.saves, session)) }
        assertTrue(closeSaving.await(5, TimeUnit.SECONDS))

        // 2. The switch pauses, then waits for that lock.
        val switchPaused = CountDownLatch(1)
        val switched = AtomicReference<SwitchResult>()
        val switching = thread { switched.set(ui.switch(onPaused = { switchPaused.countDown() })) }
        assertTrue(switchPaused.await(5, TimeUnit.SECONDS))

        // 3. Close A fails and resumes. The switch is held in its own save: the old game is still loaded.
        val switchSaving = CountDownLatch(1)
        val finishSwitch = CountDownLatch(1)
        rig.bridge.onFlush = {
            rig.bridge.flushSucceeds = true
            switchSaving.countDown()
            finishSwitch.await(5, TimeUnit.SECONDS)
        }
        failClose.countDown()
        closing.join(5_000)
        assertEquals(false, closed.get())
        assertTrue(switchSaving.await(5, TimeUnit.SECONDS))
        assertEquals("still the old game", session.generation, rig.saves.loadedGameGeneration)
        assertEquals("close A's resume is queued", 1, ui.queue.size)
        ui.drain()
        ui.assertPaused("close A cleared the switch's pause")

        // 4. Only the switch's own resume ends it.
        finishSwitch.countDown()
        switching.join(5_000)
        assertTrue(switched.get() is SwitchResult.Success)
        ui.assertPaused("resumed before the UI thread ran it")
        ui.drain()
        ui.assertRunning("the new game is held back")
        rig.assertSessionIsLive(session.generation + 1)
        rig.vm.close()
    }

    @Test
    fun lateResumeOfAFailedCloseCannotStartTheNextGameBeforeItIsPublished() {
        val rig = SwitchRig()
        assertTrue(rig.switch() is SwitchResult.Success)
        val ui = DeferredUi(rig)
        rig.bridge.flushSucceeds = false
        assertFalse(rig.vm.closeGame(rig.saves, rig.vm.activeRomSession.value!!))
        rig.bridge.flushSucceeds = true

        // Verification runs after the core load and before publication.
        rig.vm.openVerifiedRom = { file, dir, sha ->
            assertEquals("close A's resume is still queued", 1, ui.queue.size)
            ui.drain()
            ui.assertPaused("the old game's resume started the new game")
            VerifiedRomFile.open(file, dir, sha)
        }
        assertTrue(ui.switch() is SwitchResult.Success)
        ui.drain()
        ui.assertRunning("the new game is held back")
        rig.vm.close()
    }

    @Test
    fun switchResumesItsGameWhenACloseUnloadedThePausedOneFirst() {
        val rig = SwitchRig()
        assertTrue(rig.switch() is SwitchResult.Success)
        val session = rig.vm.activeRomSession.value!!
        val ui = DeferredUi(rig)

        // The close gets the save lock between the switch's pause and its transaction.
        var closed: Boolean? = null
        val result = ui.switch(onPaused = {
            if (closed == null) {
                closed = rig.vm.closeGame(rig.saves, session)
                ui.assertPaused("nothing is loaded")
            }
        })
        assertEquals(true, closed)
        assertTrue(result is SwitchResult.Success)
        ui.drain()
        ui.assertRunning("the unloaded game's pause holds the new one")
        rig.vm.close()
    }

    @Test
    fun failureBeforeTheUnloadKeepsTheGameAndReturnsThePause() {
        val rig = SwitchRig()
        assertTrue(rig.switch() is SwitchResult.Success)
        val session = rig.vm.activeRomSession.value!!
        val ui = DeferredUi(rig)
        rig.bridge.onFlush = { throw LibretroCoreCoordinator.LockTimeoutException("core busy") }

        assertTrue(runCatching { rig.vm.closeGame(rig.saves, session) }.isFailure)
        ui.assertPaused("resumed before the UI thread ran it")
        ui.drain()
        assertEquals(LoadedRomStatus.BOUND, rig.core.loadedRomSnapshot().status)
        ui.assertRunning("the close kept its pause")
        rig.assertSessionIsLive(session.generation)

        assertTrue(ui.switch() is SwitchResult.Failure)
        ui.drain()
        assertEquals(LoadedRomStatus.BOUND, rig.core.loadedRomSnapshot().status)
        ui.assertRunning("the switch kept its pause")
        rig.assertSessionIsLive(session.generation)
        rig.vm.close()
    }

    @Test
    fun failureDuringTheUnloadEndsTheSessionWithoutResumingIt() {
        val rig = SwitchRig()
        assertTrue(rig.switch() is SwitchResult.Success)
        val session = rig.vm.activeRomSession.value!!
        assertPixels(awaitIcon(rig.vm, rig.sha), 0, pattern)
        val ui = DeferredUi(rig)
        rig.bridge.onUnload = { throw IllegalStateException("native unload failed") }

        assertTrue(runCatching { rig.vm.closeGame(rig.saves, session) }.isFailure)
        assertEquals(LoadedRomStatus.UNLOADED, rig.core.loadedRomSnapshot().status)
        assertNull("still advertises the unloaded game", rig.saves.activeIdentity)
        assertNull(rig.saves.loadedGameGeneration)
        assertEquals(session.generation + 1, rig.saves.romSessionGeneration)
        assertNull(rig.vm.activeRomSession.value)
        assertNull(rig.vm.activeRomIdentity.value)
        assertFalse(rig.vm.runtimeRomTrust.value.hasActiveRom)
        assertNull("icons outlived the unload", rig.vm.runtimeIconCache.get(rig.sha, 1))
        assertEquals("the unloaded game was resumed", 0, ui.queue.size)
        ui.assertPaused("nothing is loaded")

        // The next game opens normally.
        rig.bridge.onUnload = {}
        assertTrue(ui.switch() is SwitchResult.Success)
        ui.drain()
        ui.assertRunning("the failed close holds the new game back")
        assertEquals(LoadedRomStatus.BOUND, rig.core.loadedRomSnapshot().status)
        rig.vm.close()
    }

    private fun awaitBlocked(thread: Thread) {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (thread.state != Thread.State.BLOCKED && System.nanoTime() < deadline) Thread.sleep(1)
        assertEquals("not serialized by the gate", Thread.State.BLOCKED, thread.state)
    }

    @Test
    fun pauseDuringALoopStartWaitsAndThenStopsThatLoop() {
        val gate = EmulationPauseGate { 1L }
        val events = CopyOnWriteArrayList<String>()
        val starting = CountDownLatch(1)
        val finishStart = CountDownLatch(1)
        val ui = thread {
            gate.startUnlessPaused {
                events += "starting"
                starting.countDown()
                finishStart.await(5, TimeUnit.SECONDS)
                events += "started"
            }
        }
        assertTrue(starting.await(5, TimeUnit.SECONDS))
        val worker = thread { gate.pause { events += "stopped" }; events += "saving" }
        awaitBlocked(worker)
        assertEquals("the pause overtook the start", listOf("starting"), events.toList())
        finishStart.countDown()
        worker.join(5_000)
        ui.join(5_000)

        assertEquals(listOf("starting", "started", "stopped", "saving"), events.toList())
        assertFalse(gate.startUnlessPaused { events += "transient start" })
        assertEquals("saving", events.last())
    }

    @Test
    fun loopStartDuringAPauseWaitsAndIsRefused() {
        val gate = EmulationPauseGate { 1L }
        val stopping = CountDownLatch(1)
        val finishStop = CountDownLatch(1)
        val worker = thread { gate.pause { stopping.countDown(); finishStop.await(5, TimeUnit.SECONDS) } }
        assertTrue(stopping.await(5, TimeUnit.SECONDS))
        val started = AtomicBoolean()
        val admitted = AtomicReference<Boolean>()
        val ui = thread { admitted.set(gate.startUnlessPaused { started.set(true) }) }
        awaitBlocked(ui)
        finishStop.countDown()
        worker.join(5_000)
        ui.join(5_000)

        assertEquals(false, admitted.get())
        assertFalse("a transient frame loop ran", started.get())
        assertTrue(gate.isPaused)
    }

    @Test
    fun switchDoesNotResumeAGameClosedRightAfterItsPublication() {
        val rig = SwitchRig()
        var closed: Boolean? = null
        var resumed = false
        // An unconfined collector runs inside the publishing call, so before the switch resumes.
        val observer = CoroutineScope(Dispatchers.Unconfined)
        observer.launch {
            rig.vm.activeRomIdentity.drop(1).collect {
                if (closed == null) closed = rig.vm.closeGame(rig.saves, rig.vm.activeRomSession.value!!)
            }
        }
        rig.switch(onResume = { resumed = true })
        observer.cancel()

        assertEquals(true, closed)
        assertNull(rig.saves.activeIdentity)
        assertFalse("the closed game was resumed", resumed)
        rig.vm.close()
    }

    @Test
    fun sessionCapturedDuringPublicationIsNeverMixed() {
        val rig = SwitchRig()
        assertTrue(rig.switch("First name") is SwitchResult.Success)
        val session1 = rig.vm.activeRomSession.value!!

        // An unconfined collector runs inside the publishing call. The title is published after the
        // new generation was accepted and before the new identity: where a mixed pair was visible.
        val atTitle = CopyOnWriteArrayList<ActiveRomSession?>()
        val atIdentity = CopyOnWriteArrayList<ActiveRomSession?>()
        val observers = CoroutineScope(Dispatchers.Unconfined)
        observers.launch { rig.vm.activeRomTitle.drop(1).collect { atTitle += rig.vm.activeRomSession.value } }
        observers.launch { rig.vm.activeRomIdentity.drop(1).collect { atIdentity += rig.vm.activeRomSession.value } }
        assertTrue("same ROM, reopened", rig.switch("Second name") is SwitchResult.Success)
        observers.cancel()

        val session2 = rig.vm.activeRomSession.value!!
        assertEquals(session1.identity.sha256, session2.identity.sha256)
        assertEquals("Second name", session2.identity.displayName)
        assertEquals(session1.generation + 1, session2.generation)
        assertEquals("before the identity: still the old pair", listOf<ActiveRomSession?>(session1), atTitle.toList())
        assertEquals("with the identity: the new pair", listOf<ActiveRomSession?>(session2), atIdentity.toList())

        // So a button press at that moment cannot close the reopened game.
        val before = rig.coreEvents.toList()
        assertFalse(rig.vm.closeGame(rig.saves, atTitle.single()!!))
        assertEquals("the reopened game was touched", before, rig.coreEvents.toList())
        rig.assertSessionIsLive(session2.generation)
        rig.vm.close()
    }

    @Test
    fun closeBetweenTheCoreLoadAndItsPublicationDoesNotUnloadTheNewCore() {
        val rig = SwitchRig()
        assertTrue(rig.switch() is SwitchResult.Success)
        val session1 = rig.vm.activeRomSession.value!!

        // Verification runs after the core load and before publication, so close exactly there.
        val touched = CopyOnWriteArrayList<String>()
        var closed: Boolean? = null
        rig.vm.openVerifiedRom = { file, dir, sha ->
            assertEquals("not published yet", session1, rig.vm.activeRomSession.value)
            assertEquals("already loaded", session1.generation + 1, rig.saves.romSessionGeneration)
            rig.vm.pauseEmulation = { touched += "pause"; null }
            rig.vm.resumeEmulation = { touched += "resume" }
            val before = rig.coreEvents.toList()
            closed = rig.vm.closeGame(rig.saves, session1)
            assertEquals("the new core was touched", before, rig.coreEvents.toList())
            VerifiedRomFile.open(file, dir, sha)
        }
        assertTrue(rig.switch() is SwitchResult.Success)

        assertEquals("refused", false, closed)
        assertEquals("a refused close neither pauses nor resumes the new game", emptyList<String>(), touched.toList())
        rig.assertSessionIsLive(session1.generation + 1)
        rig.vm.close()
    }

    @Test
    fun permanentCloseDuringVerificationPublishesNothingAndClosesTheRom() {
        val rig = SwitchRig()
        val opened = AtomicReference<VerifiedRomFile>()
        val verifying = CountDownLatch(1)
        val resume = CountDownLatch(1)
        rig.vm.openVerifiedRom = { file, dir, sha ->
            VerifiedRomFile.open(file, dir, sha).also {
                opened.set(it)
                verifying.countDown()
                resume.await(5, TimeUnit.SECONDS)
            }
        }
        val result = AtomicReference<SwitchResult>()
        val switching = thread { result.set(rig.switch()) }
        assertTrue(verifying.await(5, TimeUnit.SECONDS))
        assertTrue("verified and still open", opened.get().isOpen)
        rig.vm.close()
        resume.countDown()
        switching.join(5_000)

        assertEquals(SwitchResult.Failure(RomSessionManager.SESSION_ENDED_REASON), result.get())
        assertNull(rig.vm.activeRomIdentity.value)
        assertFalse(rig.vm.runtimeRomTrust.value.hasActiveRom)
        assertNull(rig.vm.runtimeIconCache.get(rig.sha, 1))
        assertFalse("leaked channel", opened.get().isOpen)
    }

    @Test
    fun supersededPublicationClosesTheVerifiedRom() {
        val rom = SyntheticIconRom().addIcon(1, 0, pattern)
        val vm = CompanionViewModel(scope = CoroutineScope(Dispatchers.Default))
        var opened: VerifiedRomFile? = null
        vm.openVerifiedRom = { file, dir, sha -> VerifiedRomFile.open(file, dir, sha).also { opened = it } }
        assertTrue(vm.load(rom, romFile(rom), sessionToken = 2))
        val current = opened!!
        assertFalse(vm.load(rom, File(temp.root, "rom.gba"), sessionToken = 1))
        assertFalse("superseded file closed", opened!!.isOpen)
        assertTrue("the current session keeps its own", current.isOpen)
        vm.close()
        assertFalse(current.isOpen)
    }
}
