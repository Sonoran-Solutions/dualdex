package com.dualdex.pokemon

import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RomRegionMapExtractorTest {

    private sealed class LzToken {
        data class Literal(val byte: Int) : LzToken()
        data class BackRef(val disp: Int, val len: Int) : LzToken()
    }

    @Test
    fun lz77DecompressesLiteralOnlyPayloadsAcrossMultipleFlagBytes() {
        val payload = ByteArray(19) { idx -> (idx * 13 + 7).toByte() }
        val compressed = encodeLz77Literals(payload)
        val rom = ByteArray(16) + compressed + ByteArray(8)

        val decoded = GbaLz77.decompress(rom, offset = 16)
        assertNotNull(decoded)
        assertArrayEquals(payload, decoded)
    }

    @Test
    fun lz77DecompressesOverlappingBackReferencesWithDispOneAndDispGreaterThanOne() {
        // 1) RLE-like disp=1: literal 0x5A, then copy disp=1 len=10 -> 11 bytes of 0x5A.
        val rleStream = encodeLz77Tokens(
            uncompressedSize = 11,
            tokens = listOf(
                LzToken.Literal(0x5A),
                LzToken.BackRef(disp = 1, len = 10)
            )
        )
        val decodedRle = GbaLz77.decompress(rleStream, 0)
        assertNotNull(decodedRle)
        assertArrayEquals(ByteArray(11) { 0x5A.toByte() }, decodedRle)

        // 2) Alternating disp=2 overlap: literals [0xAA, 0xBB], then disp=2 len=7 -> 9 alternating bytes.
        val altStream = encodeLz77Tokens(
            uncompressedSize = 9,
            tokens = listOf(
                LzToken.Literal(0xAA),
                LzToken.Literal(0xBB),
                LzToken.BackRef(disp = 2, len = 7)
            )
        )
        val decodedAlt = GbaLz77.decompress(altStream, 0)
        assertNotNull(decodedAlt)
        assertArrayEquals(
            byteArrayOf(
                0xAA.toByte(), 0xBB.toByte(), 0xAA.toByte(), 0xBB.toByte(),
                0xAA.toByte(), 0xBB.toByte(), 0xAA.toByte(), 0xBB.toByte(), 0xAA.toByte()
            ),
            decodedAlt
        )
    }

    @Test
    fun lz77RejectsInvalidHeadersOversizedOutputsTruncationsAndBadBackRefs() {
        // Empty / negative offset / short header
        assertNull(GbaLz77.decompress(ByteArray(0), 0))
        assertNull(GbaLz77.decompress(ByteArray(16), -1))
        assertNull(GbaLz77.decompress(byteArrayOf(0x10, 0x01, 0x00), 0))

        // Bad magic byte (0x11 instead of 0x10)
        assertNull(GbaLz77.decompress(byteArrayOf(0x11, 0x01, 0x00, 0x00, 0x00, 0x42), 0))

        // Zero uncompressed length
        assertNull(GbaLz77.decompress(byteArrayOf(0x10, 0x00, 0x00, 0x00, 0x00), 0))

        // Uncompressed length exceeds maxOutputBytes
        val payload10 = encodeLz77Literals(ByteArray(10) { it.toByte() })
        assertNull(GbaLz77.decompress(payload10, 0, maxOutputBytes = 9))
        assertNotNull(GbaLz77.decompress(payload10, 0, maxOutputBytes = 10))
        assertNull(GbaLz77.decompress(payload10, 0, maxOutputBytes = 0))

        // Truncated before flag byte / inside literal / inside back-ref
        assertNull(GbaLz77.decompress(byteArrayOf(0x10, 0x02, 0x00, 0x00), 0))
        assertNull(GbaLz77.decompress(byteArrayOf(0x10, 0x02, 0x00, 0x00, 0x00, 0x11), 0))
        assertNull(
            GbaLz77.decompress(
                byteArrayOf(0x10, 0x04, 0x00, 0x00, 0x40.toByte(), 0x11, 0x00),
                0
            )
        )

        // disp > outPos (flag bit 7 = 1 on first byte, disp = 1 when outPos = 0)
        val badDispAtStart = encodeLz77Tokens(
            uncompressedSize = 3,
            tokens = listOf(LzToken.BackRef(disp = 1, len = 3))
        )
        assertNull(GbaLz77.decompress(badDispAtStart, 0))

        // disp > outPos mid-stream (2 literals, then disp = 3)
        val badDispMid = encodeLz77Tokens(
            uncompressedSize = 5,
            tokens = listOf(
                LzToken.Literal(1),
                LzToken.Literal(2),
                LzToken.BackRef(disp = 3, len = 3)
            )
        )
        assertNull(GbaLz77.decompress(badDispMid, 0))

        // Back-reference overruns declared uncompressedSize
        val overshoot = encodeLz77Tokens(
            uncompressedSize = 4,
            tokens = listOf(
                LzToken.Literal(0x11),
                LzToken.BackRef(disp = 1, len = 4) // 1 + 4 = 5 > 4
            )
        )
        assertNull(GbaLz77.decompress(overshoot, 0))
    }

    @Test
    fun decodes4bppLz77MapWithFlipsMultiplePaletteBanksAndCrop() {
        val sha = "0123456789abcdef".repeat(4)

        // Two 4bpp tiles (32 bytes each):
        // Tile 0: asymmetric pattern where top-left (0,0)=1, (1,0)=2, (7,0)=3, (0,7)=4, (7,7)=5.
        val tiles = ByteArray(64)
        // Tile 0, row 0: pair 0 -> low=1 (x=0), high=2 (x=1); pair 3 -> low=0 (x=6), high=3 (x=7)
        tiles[0] = 0x21.toByte()
        tiles[3] = 0x30.toByte()
        // Tile 0, row 7: pair 0 -> low=4 (x=0), high=0 (x=1); pair 3 -> low=0 (x=6), high=5 (x=7)
        tiles[7 * 4 + 0] = 0x04.toByte()
        tiles[7 * 4 + 3] = 0x50.toByte()
        // Tile 1: all pixel color index 1
        for (i in 32 until 64) {
            tiles[i] = 0x11.toByte()
        }

        // 3 sub-palettes (3 * 32 = 96 bytes):
        // Bank 0: slot 0 = white (must stay transparent), 1=red, 2=green, 3=blue, 4=yellow, 5=cyan
        // Bank 2: slot 1 = magenta (r=31,g=0,b=31 -> 0x7C1F)
        val palettes = ByteArray(3 * 32)
        writeU16(palettes, 0, 0x7FFF) // index 0 must render as transparent 0x00000000
        writeU16(palettes, 1 * 2, 0x001F) // red
        writeU16(palettes, 2 * 2, 0x03E0) // green
        writeU16(palettes, 3 * 2, 0x7C00) // blue
        writeU16(palettes, 4 * 2, 0x03FF) // yellow
        writeU16(palettes, 5 * 2, 0x7FE0) // cyan
        writeU16(palettes, 2 * 32 + 1 * 2, 0x7C1F) // bank 2, color 1 = magenta

        // 3x2 tilemap (24x16 pixels):
        // Row 0: (0,0)=tile0 normal bank0 | (1,0)=tile0 H-flip bank0 | (2,0)=tile1 normal bank2
        // Row 1: (0,1)=tile0 V-flip bank0 | (1,1)=tile0 HV-flip bank0 | (2,1)=tile0 normal bank0
        val tilemap = ByteArray(3 * 2 * 2)
        writeU16(tilemap, 0 * 2, 0x0000) // tile 0, bank 0
        writeU16(tilemap, 1 * 2, 0x0400) // tile 0, H-flip, bank 0
        writeU16(tilemap, 2 * 2, 0x2001) // tile 1, bank 2
        writeU16(tilemap, 3 * 2, 0x0800) // tile 0, V-flip, bank 0
        writeU16(tilemap, 4 * 2, 0x0C00) // tile 0, H+V flip, bank 0
        writeU16(tilemap, 5 * 2, 0x0000) // tile 0, bank 0

        val tilesLz = encodeLz77Literals(tiles)
        val mapLz = encodeLz77Literals(tilemap)
        val palLz = encodeLz77Literals(palettes)

        val tilesOff = 0x10
        val mapOff = 0x10 + tilesLz.size + 4
        val palOff = mapOff + mapLz.size + 4
        val rom = ByteArray(palOff + palLz.size + 8)
        System.arraycopy(tilesLz, 0, rom, tilesOff, tilesLz.size)
        System.arraycopy(mapLz, 0, rom, mapOff, mapLz.size)
        System.arraycopy(palLz, 0, rom, palOff, palLz.size)

        val fullSpec = RegionMapGraphicsSpec(
            id = "test_4bpp_lz",
            romSha256Allowlist = setOf(sha.uppercase()), // verify case-insensitive allowlist match
            tilesOffset = tilesOff,
            tilesLz77 = true,
            tilemapOffset = mapOff,
            tilemapLz77 = true,
            paletteOffset = palOff,
            paletteLz77 = true,
            paletteCount = 3,
            is8bpp = false,
            mapWidthTiles = 3,
            mapHeightTiles = 2,
            cropX = 0,
            cropY = 0,
            cropWidth = 24,
            cropHeight = 16
        )

        val decoded = RomRegionMapExtractor.decodeFromSpec(rom, sha, fullSpec)
        assertNotNull(decoded)
        assertEquals(24, decoded!!.width)
        assertEquals(16, decoded.height)
        assertEquals(sha, decoded.romSha256)
        assertEquals("test_4bpp_lz", decoded.specId)

        val red = 0xFFFF0000.toInt()
        val green = 0xFF00FF00.toInt()
        val blue = 0xFF0000FF.toInt()
        val yellow = 0xFFFFFF00.toInt()
        val cyan = 0xFF00FFFF.toInt()
        val magenta = 0xFFFF00FF.toInt()

        fun px(x: Int, y: Int): Int = decoded.argbPixels[y * 24 + x]

        // Tile (0,0) normal
        assertEquals(red, px(0, 0))
        assertEquals(green, px(1, 0))
        assertEquals(0x00000000, px(2, 0))
        assertEquals(blue, px(7, 0))
        assertEquals(yellow, px(0, 7))
        assertEquals(cyan, px(7, 7))

        // Tile (1,0) H-flipped (x in 8..15): (0,0)->(15,0), (1,0)->(14,0), (7,0)->(8,0), (7,7)->(8,7)
        assertEquals(blue, px(8, 0))
        assertEquals(green, px(14, 0))
        assertEquals(red, px(15, 0))
        assertEquals(cyan, px(8, 7))
        assertEquals(yellow, px(15, 7))

        // Tile (2,0) bank 2 tile 1 -> magenta
        assertEquals(magenta, px(16, 0))
        assertEquals(magenta, px(23, 7))

        // Tile (0,1) V-flipped (y in 8..15): row 7 -> y=8, row 0 -> y=15
        assertEquals(yellow, px(0, 8))
        assertEquals(cyan, px(7, 8))
        assertEquals(red, px(0, 15))
        assertEquals(green, px(1, 15))
        assertEquals(blue, px(7, 15))

        // Tile (1,1) H+V flipped (x in 8..15, y in 8..15): (0,0)->(15,15), (7,7)->(8,8)
        assertEquals(cyan, px(8, 8))
        assertEquals(yellow, px(15, 8))
        assertEquals(blue, px(8, 15))
        assertEquals(green, px(14, 15))
        assertEquals(red, px(15, 15))

        // Mid-tile crop rectangle: x in 7..16 (width 10), y in 7..9 (height 3)
        val croppedSpec = fullSpec.copy(cropX = 7, cropY = 7, cropWidth = 10, cropHeight = 3)
        val cropped = RomRegionMapExtractor.decodeFromSpec(rom, sha, croppedSpec)
        assertNotNull(cropped)
        assertEquals(10, cropped!!.width)
        assertEquals(3, cropped.height)
        for (cy in 0 until 3) {
            for (cx in 0 until 10) {
                assertEquals(px(7 + cx, 7 + cy), cropped.argbPixels[cy * 10 + cx])
            }
        }
    }

    @Test
    fun decodes8bppUncompressedTilemapAnd256ColorPalette() {
        val sha = "f".repeat(64)
        val tilesOff = 0x40
        val mapOff = 0x200
        val palOff = 0x300
        val rom = ByteArray(0x600)

        // Two 8bpp tiles (64 bytes each):
        // Tile 0: (0,0) = color 0 (transparent), (1,0) = color 200, (7,7) = color 255
        rom[tilesOff + 0] = 0
        rom[tilesOff + 1] = 200.toByte()
        rom[tilesOff + 63] = 255.toByte()
        // Tile 1: (0,0) = color 17
        rom[tilesOff + 64] = 17

        // 256-color BGR555 palette (512 bytes)
        writeU16(rom, palOff + 0, 0x7FFF) // index 0 must remain transparent
        writeU16(rom, palOff + 17 * 2, 0x03E0) // green
        writeU16(rom, palOff + 200 * 2, 0x001F) // red
        writeU16(rom, palOff + 255 * 2, 0x7C00) // blue

        // 2x1 tilemap (16x8 pixels):
        // (0,0) = tile 0 H+V flipped, upper nibble palette bits set (ignored in 8bpp)
        // (1,0) = tile 1 normal
        writeU16(rom, mapOff + 0, 0xFC00) // tile 0, H+V flip, palBits=15 (ignored in 8bpp)
        writeU16(rom, mapOff + 2, 0x0001) // tile 1

        val spec = RegionMapGraphicsSpec(
            id = "test_8bpp_raw",
            romSha256Allowlist = setOf(sha),
            tilesOffset = tilesOff,
            tilesLz77 = false,
            tilemapOffset = mapOff,
            tilemapLz77 = false,
            paletteOffset = palOff,
            paletteLz77 = false,
            paletteCount = 1,
            is8bpp = true,
            mapWidthTiles = 2,
            mapHeightTiles = 1,
            cropX = 0,
            cropY = 0,
            cropWidth = 16,
            cropHeight = 8
        )

        val decoded = RomRegionMapExtractor.decodeFromSpec(rom, sha, spec)
        assertNotNull(decoded)
        assertEquals(16, decoded!!.width)
        assertEquals(8, decoded.height)

        fun px(x: Int, y: Int): Int = decoded.argbPixels[y * 16 + x]

        // Tile 0 was H+V flipped: (7,7)->(0,0), (1,0)->(6,7), (0,0)->(7,7)
        assertEquals(0xFF0000FF.toInt(), px(0, 0)) // color 255 = blue
        assertEquals(0xFFFF0000.toInt(), px(6, 7)) // color 200 = red
        assertEquals(0x00000000, px(7, 7)) // color 0 = transparent

        // Tile 1 normal: (0,0)->(8,0)
        assertEquals(0xFF00FF00.toInt(), px(8, 0)) // color 17 = green
    }

    @Test
    fun rejectsShaMismatchOutOfBoundsCorruptLz77BadTileOrBankAndInvalidCrop() {
        val sha = "a".repeat(64)
        val rom = ByteArray(0x400)
        val validSpec = RegionMapGraphicsSpec(
            id = "valid_4bpp",
            romSha256Allowlist = setOf(sha),
            tilesOffset = 0x40,
            tilesLz77 = false,
            tilemapOffset = 0x100,
            tilemapLz77 = false,
            paletteOffset = 0x200,
            paletteLz77 = false,
            paletteCount = 2,
            is8bpp = false,
            mapWidthTiles = 2,
            mapHeightTiles = 2,
            cropX = 0,
            cropY = 0,
            cropWidth = 16,
            cropHeight = 16
        )

        assertNotNull(RomRegionMapExtractor.decodeFromSpec(rom, sha, validSpec))

        // SHA-256 mismatch or blank
        assertNull(RomRegionMapExtractor.decodeFromSpec(rom, "b".repeat(64), validSpec))
        assertNull(RomRegionMapExtractor.decodeFromSpec(rom, "", validSpec))

        // Out-of-range offsets
        assertNull(RomRegionMapExtractor.decodeFromSpec(rom, sha, validSpec.copy(tilesOffset = -1)))
        assertNull(RomRegionMapExtractor.decodeFromSpec(rom, sha, validSpec.copy(tilesOffset = rom.size - 16)))
        assertNull(RomRegionMapExtractor.decodeFromSpec(rom, sha, validSpec.copy(tilemapOffset = rom.size - 4)))
        assertNull(RomRegionMapExtractor.decodeFromSpec(rom, sha, validSpec.copy(paletteOffset = rom.size - 32)))

        // Corrupt LZ77 stream (magic byte at tilesOffset is 0x00, not 0x10)
        assertNull(RomRegionMapExtractor.decodeFromSpec(rom, sha, validSpec.copy(tilesLz77 = true)))
        assertNull(RomRegionMapExtractor.decodeFromSpec(rom, sha, validSpec.copy(tilemapLz77 = true)))
        assertNull(RomRegionMapExtractor.decodeFromSpec(rom, sha, validSpec.copy(paletteLz77 = true)))

        // Tilemap references palette bank >= paletteCount (bank 2 when paletteCount = 2)
        val badBankRom = rom.copyOf()
        writeU16(badBankRom, 0x100 + 6, 0x2000)
        assertNull(RomRegionMapExtractor.decodeFromSpec(badBankRom, sha, validSpec))

        // Tilemap references tile index beyond available ROM bytes
        val badTileRom = rom.copyOf()
        writeU16(badTileRom, 0x100, 100)
        assertNull(RomRegionMapExtractor.decodeFromSpec(badTileRom, sha, validSpec))

        // Invalid crops (outside 16x16 full map or non-positive)
        assertNull(RomRegionMapExtractor.decodeFromSpec(rom, sha, validSpec.copy(cropX = -1)))
        assertNull(RomRegionMapExtractor.decodeFromSpec(rom, sha, validSpec.copy(cropY = -1)))
        assertNull(RomRegionMapExtractor.decodeFromSpec(rom, sha, validSpec.copy(cropWidth = 0)))
        assertNull(RomRegionMapExtractor.decodeFromSpec(rom, sha, validSpec.copy(cropHeight = 0)))
        assertNull(RomRegionMapExtractor.decodeFromSpec(rom, sha, validSpec.copy(cropX = 1, cropWidth = 16)))
        assertNull(RomRegionMapExtractor.decodeFromSpec(rom, sha, validSpec.copy(cropY = 1, cropHeight = 16)))

        // specFor stays fail-closed until verified ROM offsets exist
        for (region in RegionId.entries) {
            assertNull(RomRegionMapExtractor.specFor(sha, region))
        }
    }

    @Test
    fun decodedRegionMapImplementsStructuralEqualityAndHashCode() {
        val a = DecodedRegionMap(2, 2, intArrayOf(1, 2, 3, 4), "sha", "spec")
        val b = DecodedRegionMap(2, 2, intArrayOf(1, 2, 3, 4), "sha", "spec")
        val c = DecodedRegionMap(2, 2, intArrayOf(1, 2, 3, 9), "sha", "spec")
        assertEquals(a, b)
        assertEquals(a.hashCode(), b.hashCode())
        assertNotEquals(a, c)
    }

    @Test
    fun cacheIsolatesRomsInvalidatesOnSwitchOrGenerationBumpAndDiscardsStaleDecodes() {
        val shaA = "a".repeat(64)
        val shaB = "b".repeat(64)
        val romA = buildMinimal4bppRom(bgr555 = 0x001F) // red
        val romB = buildMinimal4bppRom(bgr555 = 0x7C00) // blue
        val specA = minimalSpec("map_a", shaA)
        val specA2 = minimalSpec("map_a_alt", shaA)
        val specB = minimalSpec("map_b", shaB)

        val cache = RomRegionMapCache(maxEntries = 2)
        val decodeCalls = AtomicInteger(0)
        cache.mapDecoder = { bytes, sha, spec ->
            decodeCalls.incrementAndGet()
            RomRegionMapExtractor.decodeFromSpec(bytes, sha, spec)
        }

        // Bind ROM A and verify caching for matching (romSha256, specId, bindingGeneration)
        cache.bindRom(shaA, romA)
        val genA = cache.bindingGeneration()
        val first = cache.getMap(shaA, specA, expectedBindingGeneration = genA)
        assertNotNull(first)
        assertEquals(0xFFFF0000.toInt(), first!!.argbPixels[0])
        assertEquals(1, decodeCalls.get())
        assertEquals(1, cache.size())

        // Cache hit does not invoke decoder again
        val second = cache.getMap(shaA, specA, expectedBindingGeneration = genA)
        assertEquals(first, second)
        assertEquals(1, decodeCalls.get())
        assertEquals(first, cache.getCached(shaA, specA, expectedBindingGeneration = genA))
        // getCached must also require full descriptor equality (different crop sharing specId must miss)
        assertNull(cache.getCached(shaA, specA.copy(cropWidth = 4), expectedBindingGeneration = genA))

        // A spec reusing the same id with a different allowlist must fail closed before cache lookup
        val foreignAllowlistSameId = specA.copy(romSha256Allowlist = setOf(shaB))
        assertNull(cache.getCached(shaA, foreignAllowlistSameId, expectedBindingGeneration = genA))
        assertNull(cache.getMap(shaA, foreignAllowlistSameId, expectedBindingGeneration = genA))
        assertNull(cache.getOrDecode(shaA, romA, foreignAllowlistSameId, expectedBindingGeneration = genA))
        assertEquals(1, decodeCalls.get())

        // getOrDecode with a foreign SHA while ROM A is bound must fail closed without polluting cache
        assertNull(cache.getOrDecode(shaB, romB, specB))
        assertNull(cache.getCached(shaB, specB))
        assertEquals(1, cache.size())
        assertEquals(1, decodeCalls.get())

        // Same specId with altered/invalid geometry must NOT hit the previous spec's cached entry
        val invalidGeometrySameId = specA.copy(cropWidth = 0)
        assertNull(cache.getMap(shaA, invalidGeometrySameId, expectedBindingGeneration = genA))
        assertNull(cache.getOrDecode(shaA, romA, invalidGeometrySameId, expectedBindingGeneration = genA))

        // Caller-supplied bytes differing from the bound ROM must fail closed and never poison getMap
        val poisonedSpec = minimalSpec("map_a_poison", shaA)
        assertNull(cache.getOrDecode(shaA, romB, poisonedSpec, expectedBindingGeneration = genA))
        assertNull(cache.getCached(shaA, poisonedSpec, expectedBindingGeneration = genA))
        // Mutating the array previously passed to bindRom must not affect the bound snapshot or cache
        val mutatedRomA = romA.copyOf()
        cache.bindRom(shaA, mutatedRomA)
        val genA2 = cache.bindingGeneration()
        writeU16(mutatedRomA, 0x100 + 2, 0x03E0) // mutate caller's array to green after bindRom
        assertNull(cache.getOrDecode(shaA, mutatedRomA, poisonedSpec, expectedBindingGeneration = genA2))
        val genuine = cache.getMap(shaA, poisonedSpec, expectedBindingGeneration = genA2)
        assertNotNull(genuine)
        assertEquals(0xFFFF0000.toInt(), genuine!!.argbPixels[0])
        val callsAfterPoisonCheck = decodeCalls.get()

        // Switching ROM invalidates immediately and advances generation
        cache.bindRom(shaB, romB)
        val genB = cache.bindingGeneration()
        assertTrue(genB > genA)
        assertEquals(0, cache.size())
        assertNull(cache.getCached(shaA, specA))
        assertNull(cache.getMap(shaA, specA))
        assertNull(cache.getMap(shaB, specB, expectedBindingGeneration = genA))

        val mapB = cache.getMap(shaB, specB, expectedBindingGeneration = genB)
        assertNotNull(mapB)
        assertEquals(0xFF0000FF.toInt(), mapB!!.argbPixels[0])
        assertEquals(callsAfterPoisonCheck + 1, decodeCalls.get())

        // Generation bump even with the SAME SHA-256 invalidates previous generation cache
        cache.bindRom(shaB, romB)
        val genB2 = cache.bindingGeneration()
        assertTrue(genB2 > genB)
        assertEquals(0, cache.size())
        assertNull(cache.getCached(shaB, specB, expectedBindingGeneration = genB))

        // LRU eviction at maxEntries = 2 using getOrDecode
        cache.bindRom(shaA, romA)
        val specA3 = minimalSpec("map_a_3", shaA)
        assertNotNull(cache.getOrDecode(shaA, romA, specA))
        assertNotNull(cache.getOrDecode(shaA, romA, specA2))
        assertEquals(2, cache.size())
        // Touch specA so specA2 becomes LRU, then insert specA3 -> specA2 evicted
        assertNotNull(cache.getCached(shaA, specA))
        assertNotNull(cache.getOrDecode(shaA, romA, specA3))
        assertEquals(2, cache.size())
        assertNotNull(cache.getCached(shaA, specA))
        assertNull(cache.getCached(shaA, specA2))
        assertNotNull(cache.getCached(shaA, specA3))

        // In-flight decode discarded if bindRom bumps generation mid-flight
        val entered = CountDownLatch(1)
        val proceed = CountDownLatch(1)
        cache.bindRom(shaA, romA)
        cache.mapDecoder = { bytes, sha, spec ->
            entered.countDown()
            assertTrue(proceed.await(5, TimeUnit.SECONDS))
            RomRegionMapExtractor.decodeFromSpec(bytes, sha, spec)
        }
        val staleResult = AtomicReference<DecodedRegionMap?>()
        val worker = thread {
            staleResult.set(cache.getMap(shaA, specA))
        }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        cache.bindRom(shaB, romB)
        proceed.countDown()
        worker.join(5000)
        assertFalse(worker.isAlive)
        assertNull(staleResult.get())
        assertEquals(0, cache.size())

        cache.clear()
        assertEquals(0, cache.size())
        assertNull(cache.activeRomSha256())
    }

    private fun minimalSpec(id: String, sha: String) = RegionMapGraphicsSpec(
        id = id,
        romSha256Allowlist = setOf(sha),
        tilesOffset = 0x20,
        tilesLz77 = false,
        tilemapOffset = 0x80,
        tilemapLz77 = false,
        paletteOffset = 0x100,
        paletteLz77 = false,
        paletteCount = 1,
        is8bpp = false,
        mapWidthTiles = 1,
        mapHeightTiles = 1,
        cropX = 0,
        cropY = 0,
        cropWidth = 8,
        cropHeight = 8
    )

    private fun buildMinimal4bppRom(bgr555: Int): ByteArray {
        val rom = ByteArray(0x200)
        rom[0x20] = 0x11.toByte()
        writeU16(rom, 0x80, 0)
        writeU16(rom, 0x100 + 2, bgr555)
        return rom
    }

    private fun encodeLz77Literals(data: ByteArray): ByteArray {
        val tokens = data.map { LzToken.Literal(it.toInt() and 0xFF) }
        return encodeLz77Tokens(data.size, tokens)
    }

    private fun encodeLz77Tokens(uncompressedSize: Int, tokens: List<LzToken>): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(0x10)
        out.write(uncompressedSize and 0xFF)
        out.write((uncompressedSize ushr 8) and 0xFF)
        out.write((uncompressedSize ushr 16) and 0xFF)

        var idx = 0
        while (idx < tokens.size) {
            var flags = 0
            val block = ByteArrayOutputStream()
            for (bit in 7 downTo 0) {
                if (idx >= tokens.size) break
                when (val tok = tokens[idx++]) {
                    is LzToken.Literal -> block.write(tok.byte and 0xFF)
                    is LzToken.BackRef -> {
                        flags = flags or (1 shl bit)
                        val lenEnc = (tok.len - 3) and 0x0F
                        val dispEnc = (tok.disp - 1) and 0x0FFF
                        block.write((lenEnc shl 4) or ((dispEnc ushr 8) and 0x0F))
                        block.write(dispEnc and 0xFF)
                    }
                }
            }
            out.write(flags)
            block.writeTo(out)
        }
        return out.toByteArray()
    }

    private fun writeU16(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = (value and 0xFF).toByte()
        buf[offset + 1] = ((value ushr 8) and 0xFF).toByte()
    }
}
