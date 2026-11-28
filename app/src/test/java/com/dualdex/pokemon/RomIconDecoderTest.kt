package com.dualdex.pokemon

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RomIconDecoderTest {

    @Test
    fun expandsBgr555ToArgbAndKeepsPaletteIndexZeroTransparent() {
        assertEquals(0xFF000000.toInt(), RomIconDecoder.bgr555ToArgb(0x0000))
        assertEquals(0xFFFF0000.toInt(), RomIconDecoder.bgr555ToArgb(0x001F)) // pure red
        assertEquals(0xFF00FF00.toInt(), RomIconDecoder.bgr555ToArgb(0x03E0)) // pure green
        assertEquals(0xFF0000FF.toInt(), RomIconDecoder.bgr555ToArgb(0x7C00)) // pure blue
        assertEquals(0xFFFFFFFF.toInt(), RomIconDecoder.bgr555ToArgb(0x7FFF)) // white
        // Mid-value 16 -> (16 shl 3) or (16 ushr 2) = 128 + 4 = 132 (0x84)
        assertEquals(0xFF848484.toInt(), RomIconDecoder.bgr555ToArgb((16 shl 10) or (16 shl 5) or 16))

        val palBytes = ByteArray(32)
        // Store a non-zero bright white at index 0; decoder must still emit transparent 0x00000000.
        writeU16(palBytes, 0, 0x7FFF)
        writeU16(palBytes, 2, 0x001F) // index 1 = red
        writeU16(palBytes, 4, 0x03E0) // index 2 = green
        writeU16(palBytes, 6, 0x7C00) // index 3 = blue

        val pal = RomIconDecoder.decodePalette(palBytes, 0)
        assertNotNull(pal)
        assertEquals(0x00000000, pal!![0])
        assertEquals(0xFFFF0000.toInt(), pal[1])
        assertEquals(0xFF00FF00.toInt(), pal[2])
        assertEquals(0xFF0000FF.toInt(), pal[3])
    }

    @Test
    fun decodes4bppTwoFrameTilesInExpectedTileAndNibbleOrder() {
        val palette = IntArray(16).apply {
            this[0] = 0x00000000
            this[1] = 0xFFFF0000.toInt() // red
            this[2] = 0xFF00FF00.toInt() // green
            this[3] = 0xFF0000FF.toInt() // blue
            this[4] = 0xFFFFFF00.toInt() // yellow
        }
        val tiles = ByteArray(1024)
        // Frame 0, tile (0,0), row 0, pair 0: low nibble=1 (x=0,y=0), high nibble=2 (x=1,y=0)
        tiles[0] = 0x21.toByte()
        // Frame 0, tile (3,3) (tile index 15 -> byte 15*32 = 480), row 7 (+28), pair 3 (+3): low=0, high=3 (x=31,y=31)
        tiles[15 * 32 + 7 * 4 + 3] = 0x30.toByte()
        // Frame 1 (offset 512), tile (0,0), row 0, pair 0: low=4 (x=0,y=0), high=0 (x=1,y=0)
        tiles[512] = 0x04.toByte()

        val icon = RomIconDecoder.decode4bppTiles(tiles, 0, palette, frameCount = 2)
        assertNotNull(icon)
        assertEquals(32, icon!!.width)
        assertEquals(32, icon.height)
        assertEquals(2, icon.frames.size)
        assertFalse(icon.isFallback)

        val f0 = icon.frameAt(0)
        assertEquals(0xFFFF0000.toInt(), f0[0])              // (0, 0) = index 1 (red)
        assertEquals(0xFF00FF00.toInt(), f0[1])              // (1, 0) = index 2 (green)
        assertEquals(0x00000000, f0[2])                      // (2, 0) = index 0 (transparent)
        assertEquals(0x00000000, f0[31 * 32 + 30])           // (30, 31) = index 0
        assertEquals(0xFF0000FF.toInt(), f0[31 * 32 + 31])   // (31, 31) = index 3 (blue)

        val f1 = icon.frameAt(1)
        assertEquals(0xFFFFFF00.toInt(), f1[0])              // (0, 0) = index 4 (yellow)
        assertEquals(0x00000000, f1[1])                      // (1, 0) = index 0
    }

    @Test
    fun decodesVanillaMonIconSpecWithSpritePaletteAndContiguousPalette() {
        val rom = ByteArray(0x4000)
        val iconPtrTable = 0x0100
        val palIdxTable = 0x0400
        val spritePalTable = 0x0600
        val rawPal0 = 0x0800
        val rawPal1 = 0x0820
        val iconData = 0x1000

        // Species 25 (Pikachu) uses palette index 1 and points to iconData.
        writeU32(rom, iconPtrTable + 25 * 4, RomIconDecoder.ROM_BASE + iconData)
        rom[palIdxTable + 25] = 1

        // SpritePalette[1] = { data = ROM_BASE + rawPal1, tag = 56001 }
        writeU32(rom, spritePalTable + 1 * 8, RomIconDecoder.ROM_BASE + rawPal1)
        writeU16(rom, spritePalTable + 1 * 8 + 4, 56001)

        // Palette 1 color index 5 = pure yellow (r=31, g=31, b=0 -> 0x03FF)
        writeU16(rom, rawPal1 + 5 * 2, 0x03FF)
        // Frame 0 pixel (0,0) = 5, pixel (1,0) = 0; Frame 1 pixel (0,0) = 0, pixel (1,0) = 5
        rom[iconData] = 0x05.toByte()
        rom[iconData + 512] = 0x50.toByte()

        val spritePalSpec = VanillaMonIconSpec(
            iconPtrTableGba = RomIconDecoder.ROM_BASE + iconPtrTable,
            paletteIndexTableGba = RomIconDecoder.ROM_BASE + palIdxTable,
            paletteTableGba = RomIconDecoder.ROM_BASE + spritePalTable,
            speciesCount = 64,
            paletteCount = 6,
            paletteTableUsesSpritePaletteStruct = true
        )
        val decodedSpritePal = RomIconDecoder.decode(rom, 25, spritePalSpec)
        assertNotNull(decodedSpritePal)
        assertEquals(0xFFFFFF00.toInt(), decodedSpritePal!!.frameAt(0)[0])
        assertEquals(0x00000000, decodedSpritePal.frameAt(0)[1])
        assertEquals(0x00000000, decodedSpritePal.frameAt(1)[0])
        assertEquals(0xFFFFFF00.toInt(), decodedSpritePal.frameAt(1)[1])

        // Contiguous 32-byte palette array mode (paletteTableGba = rawPal0; pal 1 sits at rawPal0 + 32 = rawPal1).
        val contiguousSpec = spritePalSpec.copy(
            paletteTableGba = RomIconDecoder.ROM_BASE + rawPal0,
            paletteTableUsesSpritePaletteStruct = false
        )
        val decodedContiguous = RomIconDecoder.decode(rom, 25, contiguousSpec)
        assertEquals(decodedSpritePal, decodedContiguous)
    }

    @Test
    fun decodesExpansionSpeciesIconSpecAndMasksPaletteIndexToThreeBits() {
        val rom = ByteArray(0x4000)
        val speciesTable = 0x0200
        val stride = 64
        val iconPtrOffset = 0x20
        val palIdxOffset = 0x24
        val spritePalTable = 0x1000
        val pal2Offset = 0x1200
        val iconDataOffset = 0x1400

        val speciesId = 10
        val row = speciesTable + speciesId * stride
        writeU32(rom, row + iconPtrOffset, RomIconDecoder.ROM_BASE + iconDataOffset)
        // Upper 5 bits are packed with unrelated bitfields; only lower 3 bits (2) name the palette!
        rom[row + palIdxOffset] = (0xF8 or 2).toByte()

        writeU32(rom, spritePalTable + 2 * 8, RomIconDecoder.ROM_BASE + pal2Offset)
        writeU16(rom, pal2Offset + 1 * 2, 0x7C00) // pure blue at index 1
        rom[iconDataOffset] = 0x01.toByte()

        val spec = ExpansionSpeciesIconSpec(
            speciesInfoTableGba = RomIconDecoder.ROM_BASE + speciesTable,
            stride = stride,
            iconPtrOffset = iconPtrOffset,
            paletteIndexOffset = palIdxOffset,
            paletteTableGba = RomIconDecoder.ROM_BASE + spritePalTable,
            speciesCount = 32,
            paletteCount = 6,
            paletteTableUsesSpritePaletteStruct = true
        )
        val decoded = RomIconDecoder.decode(rom, speciesId, spec)
        assertNotNull(decoded)
        assertEquals(0xFF0000FF.toInt(), decoded!!.frameAt(0)[0])
        assertEquals(0x00000000, decoded.frameAt(0)[1])
    }

    @Test
    fun rejectsUnalignedOutOfBoundsAnd32MiBBoundaryPointersFailClosed() {
        val rom = ByteArray(0x2000)
        val validSpec = VanillaMonIconSpec(
            iconPtrTableGba = RomIconDecoder.ROM_BASE + 0x0100,
            paletteIndexTableGba = RomIconDecoder.ROM_BASE + 0x0200,
            paletteTableGba = RomIconDecoder.ROM_BASE + 0x0300,
            speciesCount = 16,
            paletteCount = 6,
            paletteTableUsesSpritePaletteStruct = false
        )
        // Empty ROM
        assertNull(RomIconDecoder.decode(ByteArray(0), 1, validSpec))
        // Species out of bounds
        assertNull(RomIconDecoder.decode(rom, -1, validSpec))
        assertNull(RomIconDecoder.decode(rom, 16, validSpec))

        // Unaligned icon pointer table base
        assertNull(RomIconDecoder.decode(rom, 1, validSpec.copy(iconPtrTableGba = RomIconDecoder.ROM_BASE + 0x0102)))

        // Unaligned icon data pointer (+2)
        writeU32(rom, 0x0100 + 4, RomIconDecoder.ROM_BASE + 0x0802)
        assertNull(RomIconDecoder.decode(rom, 1, validSpec))

        // Pointer below GBA ROM base (EWRAM address)
        writeU32(rom, 0x0100 + 4, 0x02000000L)
        assertNull(RomIconDecoder.decode(rom, 1, validSpec))

        // Pointer at / beyond 32 MiB cap (0x0A000000)
        writeU32(rom, 0x0100 + 4, 0x0A000000L)
        assertNull(RomIconDecoder.decode(rom, 1, validSpec))

        // Tile sheet straddling ROM end (only 512 bytes left for a 1024-byte 2-frame icon)
        writeU32(rom, 0x0100 + 4, RomIconDecoder.ROM_BASE + (rom.size - 512))
        assertNull(RomIconDecoder.decode(rom, 1, validSpec))

        // Out-of-range palette index
        writeU32(rom, 0x0100 + 4, RomIconDecoder.ROM_BASE + 0x0800)
        rom[0x0200 + 1] = 6 // paletteCount is 6 (valid 0..5)
        assertNull(RomIconDecoder.decode(rom, 1, validSpec))

        // Expansion spec with unaligned stride or iconPtrOffset
        val badExp = ExpansionSpeciesIconSpec(
            speciesInfoTableGba = RomIconDecoder.ROM_BASE + 0x0100,
            stride = 30,
            iconPtrOffset = 4,
            paletteIndexOffset = 8,
            paletteTableGba = RomIconDecoder.ROM_BASE + 0x0300,
            speciesCount = 8
        )
        assertNull(RomIconDecoder.decode(rom, 1, badExp))
        assertNull(RomIconDecoder.decode(rom, 1, badExp.copy(stride = 32, iconPtrOffset = 2)))
    }

    @Test
    fun rendersDeterministicProceduralFallbackIcons() {
        val fire1 = RomIconDecoder.renderFallbackIcon(6, PokemonType.FIRE, PokemonType.FLYING)
        val fire2 = RomIconDecoder.renderFallbackIcon(6, PokemonType.FIRE, PokemonType.FLYING)
        val water = RomIconDecoder.renderFallbackIcon(9, PokemonType.WATER, null)

        assertEquals(32, fire1.width)
        assertEquals(32, fire1.height)
        assertEquals(2, fire1.frames.size)
        assertTrue(fire1.isFallback)
        assertEquals(fire1, fire2)
        assertNotEquals(fire1, water)
        // Corners remain transparent; center badge is opaque.
        assertEquals(0x00000000, fire1.frameAt(0)[0])
        assertEquals(0xFF, (fire1.frameAt(0)[16 * 32 + 16] ushr 24) and 0xFF)
    }

    @Test
    fun cacheIsolatesRomsBySha256EnforcesLruAndClearsOnRomSwitch() {
        val romA = buildSingleSpeciesRom(speciesId = 25, bgr555Color = 0x001F) // red
        val romB = buildSingleSpeciesRom(speciesId = 25, bgr555Color = 0x7C00) // blue
        val spec = singleSpeciesSpec()

        val cache = RomIconCache(maxEntries = 2)
        val shaA = "a".repeat(64)
        val shaB = "b".repeat(64)

        val iconA = cache.getOrDecode(shaA, 25, romA, spec, PokemonType.ELECTRIC)
        val iconB = cache.getOrDecode(shaB, 25, romB, spec, PokemonType.ELECTRIC)
        assertFalse(iconA.isFallback)
        assertFalse(iconB.isFallback)
        assertEquals(0xFFFF0000.toInt(), iconA.frameAt(0)[0])
        assertEquals(0xFF0000FF.toInt(), iconB.frameAt(0)[0])
        assertEquals(2, cache.size())

        // Touch (shaA, 25), then insert a 3rd entry -> (shaB, 25) evicted, size capped at 2.
        assertEquals(iconA, cache.getOrDecode(shaA, 25, null, null))
        cache.getOrDecode(shaA, 1, null, null, PokemonType.GRASS)
        assertEquals(2, cache.size())

        // Binding a ROM and switching to another clears previous session entries immediately.
        cache.bindRom(shaA, romA, spec)
        assertEquals(0, cache.size())
        val boundA = cache.getIcon(shaA, 25, PokemonType.ELECTRIC)
        assertEquals(0xFFFF0000.toInt(), boundA.frameAt(0)[0])
        assertEquals(1, cache.size())

        cache.bindRom(shaB, romB, spec)
        assertEquals(0, cache.size())
        val boundB = cache.getIcon(shaB, 25, PokemonType.ELECTRIC)
        assertEquals(0xFF0000FF.toInt(), boundB.frameAt(0)[0])

        // Requesting an unbound SHA falls back gracefully instead of leaking ROM B's art.
        val fallback = cache.getIcon("c".repeat(64), 25, PokemonType.ELECTRIC)
        assertTrue(fallback.isFallback)

        cache.clear()
        assertEquals(0, cache.size())
        assertNull(cache.activeRomSha256())
    }

    @Test
    fun sameDigestRebindDuringInFlightDecodeDiscardsStaleIconAndNeverCachesIt() {
        val romRed = buildSingleSpeciesRom(speciesId = 25, bgr555Color = 0x001F) // red
        val romBlue = buildSingleSpeciesRom(speciesId = 25, bgr555Color = 0x7C00) // blue
        val specOld = singleSpeciesSpec()
        val specNew = specOld.copy(paletteCount = 4)
        val sha = "a".repeat(64)

        val cache = RomIconCache(maxEntries = 4)
        cache.bindRom(sha, romRed, specOld)

        val entered = CountDownLatch(1)
        val proceed = CountDownLatch(1)
        cache.iconDecoder = { bytes, speciesId, spec ->
            entered.countDown()
            assertTrue(proceed.await(5, TimeUnit.SECONDS))
            RomIconDecoder.decode(bytes, speciesId, spec)
        }

        val inFlightResult = AtomicReference<DecodedIcon>()
        val worker = thread {
            inFlightResult.set(cache.getIcon(sha, 25, PokemonType.ELECTRIC))
        }

        assertTrue(entered.await(5, TimeUnit.SECONDS))
        // Rebind with the SAME SHA-256 digest but a new spec/image while decode is in flight.
        cache.bindRom(sha, romBlue, specNew)
        proceed.countDown()
        worker.join(5000)
        assertFalse(worker.isAlive)

        // Stale red decode must be discarded (fallback returned) and never cached.
        assertTrue(inFlightResult.get().isFallback)
        assertEquals(0, cache.size())

        // Also test getOrDecode under same-digest rebind while decode is in flight.
        val enteredOrDecode = CountDownLatch(1)
        val proceedOrDecode = CountDownLatch(1)
        cache.iconDecoder = { bytes, speciesId, spec ->
            enteredOrDecode.countDown()
            assertTrue(proceedOrDecode.await(5, TimeUnit.SECONDS))
            RomIconDecoder.decode(bytes, speciesId, spec)
        }
        val orDecodeResult = AtomicReference<DecodedIcon>()
        val worker2 = thread {
            orDecodeResult.set(cache.getOrDecode(sha, 25, romRed, specOld, PokemonType.ELECTRIC))
        }
        assertTrue(enteredOrDecode.await(5, TimeUnit.SECONDS))
        cache.bindRom(sha, romBlue, specNew.copy(paletteCount = 5))
        proceedOrDecode.countDown()
        worker2.join(5000)
        assertFalse(worker2.isAlive)

        assertTrue(orDecodeResult.get().isFallback)
        assertEquals(0, cache.size())

        // Reset decoder to normal and verify subsequent lookup uses the new binding (blue).
        cache.iconDecoder = RomIconDecoder::decode
        val freshBlue = cache.getIcon(sha, 25, PokemonType.ELECTRIC)
        assertFalse(freshBlue.isFallback)
        assertEquals(0xFF0000FF.toInt(), freshBlue.frameAt(0)[0])
        assertEquals(1, cache.size())
    }

    @Test
    fun clearDuringInFlightGetOrDecodeNeverRepopulatesClearedCache() {
        val rom = buildSingleSpeciesRom(speciesId = 25, bgr555Color = 0x001F)
        val spec = singleSpeciesSpec()
        val sha = "b".repeat(64)

        val cache = RomIconCache(maxEntries = 4)
        cache.bindRom(sha, rom, spec)

        val entered = CountDownLatch(1)
        val proceed = CountDownLatch(1)
        cache.iconDecoder = { bytes, speciesId, tableSpec ->
            entered.countDown()
            assertTrue(proceed.await(5, TimeUnit.SECONDS))
            RomIconDecoder.decode(bytes, speciesId, tableSpec)
        }

        val result = AtomicReference<DecodedIcon>()
        val worker = thread {
            result.set(cache.getOrDecode(sha, 25, rom, spec, PokemonType.ELECTRIC))
        }

        assertTrue(entered.await(5, TimeUnit.SECONDS))
        cache.clear()
        proceed.countDown()
        worker.join(5000)
        assertFalse(worker.isAlive)

        assertTrue(result.get().isFallback)
        assertEquals(0, cache.size())
        assertNull(cache.activeRomSha256())
    }

    @Test
    fun staleExpectedBindingGenerationNeverInsertsFallbackUnderReboundRom() {
        val shaA = "a".repeat(64)
        val shaB = "b".repeat(64)
        val cache = RomIconCache(maxEntries = 4)
        cache.bindRom(shaA, null, null)
        val genA = cache.bindingGeneration()

        // ROM B binds before an in-flight render from ROM A reaches getIcon().
        cache.bindRom(shaB, null, null)
        val genB = cache.bindingGeneration()
        assertTrue(genB > genA)

        // Passing genA must not insert ROM A's Fairy-typed Clefairy fallback under ROM B's SHA.
        val stale = cache.getIcon(
            romSha256 = shaB,
            speciesId = 35,
            primaryType = PokemonType.FAIRY,
            expectedBindingGeneration = genA
        )
        assertTrue(stale.isFallback)
        assertEquals("Stale expectedBindingGeneration must not populate cache", 0, cache.size())

        // Passing the current genB caches normally.
        val fresh = cache.getIcon(
            romSha256 = shaB,
            speciesId = 35,
            primaryType = PokemonType.NORMAL,
            expectedBindingGeneration = genB
        )
        assertTrue(fresh.isFallback)
        assertEquals(1, cache.size())
    }

    @Test
    fun readBoundedRomBytesEnforcesExactCapWithoutOversizedReads() {
        val exact = java.io.File.createTempFile("bounded-rom-exact", ".gba")
        val over = java.io.File.createTempFile("bounded-rom-over", ".gba")
        val empty = java.io.File.createTempFile("bounded-rom-empty", ".gba")
        try {
            exact.writeBytes(ByteArray(128) { it.toByte() })
            over.writeBytes(ByteArray(129) { it.toByte() })
            empty.writeBytes(ByteArray(0))

            val readExact = com.dualdex.emulator.RomSessionManager.readBoundedRomBytes(exact, 128)
            assertNotNull(readExact)
            assertEquals(128, readExact!!.size)
            assertNull(com.dualdex.emulator.RomSessionManager.readBoundedRomBytes(over, 128))
            assertNull(com.dualdex.emulator.RomSessionManager.readBoundedRomBytes(empty, 128))
        } finally {
            exact.delete()
            over.delete()
            empty.delete()
        }
    }

    private fun singleSpeciesSpec() = VanillaMonIconSpec(
        iconPtrTableGba = RomIconDecoder.ROM_BASE + 0x0100,
        paletteIndexTableGba = RomIconDecoder.ROM_BASE + 0x0300,
        paletteTableGba = RomIconDecoder.ROM_BASE + 0x0400,
        speciesCount = 64,
        paletteCount = 2,
        paletteTableUsesSpritePaletteStruct = false
    )

    private fun buildSingleSpeciesRom(speciesId: Int, bgr555Color: Int): ByteArray {
        val rom = ByteArray(0x2000)
        writeU32(rom, 0x0100 + speciesId * 4, RomIconDecoder.ROM_BASE + 0x0800)
        rom[0x0300 + speciesId] = 0
        writeU16(rom, 0x0400 + 1 * 2, bgr555Color)
        rom[0x0800] = 0x01.toByte()
        return rom
    }

    private fun writeU16(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = (value and 0xFF).toByte()
        buf[offset + 1] = ((value ushr 8) and 0xFF).toByte()
    }

    private fun writeU32(buf: ByteArray, offset: Int, value: Long) {
        buf[offset] = (value and 0xFFL).toByte()
        buf[offset + 1] = ((value ushr 8) and 0xFFL).toByte()
        buf[offset + 2] = ((value ushr 16) and 0xFFL).toByte()
        buf[offset + 3] = ((value ushr 24) and 0xFFL).toByte()
    }
}
