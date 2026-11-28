package com.dualdex.pokemon

import android.graphics.Bitmap

/**
 * Clean-room GBA BIOS LZ77 (`0x10`, SWI `0x11` / `0x12`) decompressor.
 *
 * Strictly bounds-checks every header field, input byte, and back-reference displacement,
 * returning `null` on malformed, truncated, or oversized streams without throwing.
 */
object GbaLz77 {
    const val MAGIC_LZ77: Int = 0x10
    const val DEFAULT_MAX_OUTPUT_BYTES: Int = 65536

    /**
     * Decompresses a GBA LZ77 (`0x10`) stream starting at [offset] in [rom].
     *
     * Returns `null` if [offset] is out of bounds, the magic byte is not `0x10`, the 24-bit
     * little-endian uncompressed length is `0` or exceeds [maxOutputBytes], any read overruns
     * [rom], or any back-reference has `disp > outPos` or writes past the declared output size.
     */
    fun decompress(
        rom: ByteArray,
        offset: Int,
        maxOutputBytes: Int = DEFAULT_MAX_OUTPUT_BYTES
    ): ByteArray? {
        if (maxOutputBytes <= 0 || offset < 0 || rom.size - offset < 4) {
            return null
        }
        if ((rom[offset].toInt() and 0xFF) != MAGIC_LZ77) {
            return null
        }

        val uncompressedSize =
            (rom[offset + 1].toInt() and 0xFF) or
                ((rom[offset + 2].toInt() and 0xFF) shl 8) or
                ((rom[offset + 3].toInt() and 0xFF) shl 16)
        if (uncompressedSize <= 0 || uncompressedSize > maxOutputBytes) {
            return null
        }

        val out = ByteArray(uncompressedSize)
        var inPos = offset + 4
        var outPos = 0

        while (outPos < uncompressedSize) {
            if (inPos >= rom.size) return null
            val flags = rom[inPos++].toInt() and 0xFF

            for (bit in 7 downTo 0) {
                if (outPos >= uncompressedSize) break
                val isCompressed = ((flags ushr bit) and 1) != 0
                if (!isCompressed) {
                    if (inPos >= rom.size) return null
                    out[outPos++] = rom[inPos++]
                } else {
                    if (rom.size - inPos < 2) return null
                    val b1 = rom[inPos++].toInt() and 0xFF
                    val b2 = rom[inPos++].toInt() and 0xFF
                    val len = ((b1 ushr 4) and 0x0F) + 3
                    val disp = (((b1 and 0x0F) shl 8) or b2) + 1
                    if (disp > outPos || outPos + len > uncompressedSize) return null
                    for (i in 0 until len) {
                        out[outPos] = out[outPos - disp]
                        outPos++
                    }
                }
            }
        }
        return out
    }
}

/**
 * Explicit ROM graphics descriptor for runtime GBA region-map backdrop extraction.
 *
 * All offsets are raw ROM file offsets (not `0x08000000`-based GBA addresses) and are
 * strictly gated on [romSha256Allowlist].
 */
data class RegionMapGraphicsSpec(
    val id: String,
    val romSha256Allowlist: Set<String>,
    val tilesOffset: Int,
    val tilesLz77: Boolean,
    val tilemapOffset: Int,
    val tilemapLz77: Boolean,
    val paletteOffset: Int,
    val paletteLz77: Boolean,
    val paletteCount: Int,
    val is8bpp: Boolean,
    val mapWidthTiles: Int = 32,
    val mapHeightTiles: Int = 20,
    val cropX: Int = 0,
    val cropY: Int = 0,
    val cropWidth: Int = 240,
    val cropHeight: Int = 160
)

/**
 * Decoded ARGB region-map backdrop rendered from the user's loaded ROM bytes.
 *
 * Keeps pixel storage as a plain [IntArray] so JVM unit tests run without Android [Bitmap]
 * mocking. UI views convert to an Android [Bitmap] on demand via [toBitmap].
 */
data class DecodedRegionMap(
    val width: Int,
    val height: Int,
    val argbPixels: IntArray,
    val romSha256: String,
    val specId: String
) {
    init {
        require(width > 0 && height > 0) { "Map dimensions must be positive: ${width}x$height" }
        require(width.toLong() * height.toLong() == argbPixels.size.toLong()) {
            "Expected ${width.toLong() * height.toLong()} pixels for ${width}x$height map, got ${argbPixels.size}"
        }
    }

    /** Wraps the decoded ARGB pixels into an Android [Bitmap]. Call only on Android UI paths. */
    fun toBitmap(): Bitmap =
        Bitmap.createBitmap(argbPixels, width, height, Bitmap.Config.ARGB_8888)

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is DecodedRegionMap) return false
        return width == other.width &&
            height == other.height &&
            romSha256 == other.romSha256 &&
            specId == other.specId &&
            argbPixels.contentEquals(other.argbPixels)
    }

    override fun hashCode(): Int {
        var result = width
        result = 31 * result + height
        result = 31 * result + argbPixels.contentHashCode()
        result = 31 * result + romSha256.hashCode()
        result = 31 * result + specId.hashCode()
        return result
    }
}

/**
 * Clean-room, fail-closed runtime GBA region-map backdrop extractor and renderer.
 *
 * Decodes 4bpp and 8bpp GBA BG tilemaps + tiles + BGR555 palettes strictly at runtime from
 * the user's loaded ROM bytes; no copyrighted game art, tiles, or palettes are bundled.
 */
object RomRegionMapExtractor {
    const val TILE_SIZE: Int = 8
    const val BYTES_PER_TILE_4BPP: Int = 32
    const val BYTES_PER_TILE_8BPP: Int = 64
    const val PALETTE_4BPP_COLORS: Int = 16
    const val PALETTE_4BPP_BYTES: Int = PALETTE_4BPP_COLORS * 2 // 32
    const val PALETTE_8BPP_COLORS: Int = 256
    const val PALETTE_8BPP_BYTES: Int = PALETTE_8BPP_COLORS * 2 // 512
    const val MAX_PALETTE_BANKS: Int = 16
    const val MAX_MAP_TILES_DIM: Int = 256

    private data class ByteSlice(
        val bytes: ByteArray,
        val baseOffset: Int,
        val length: Int
    )

    /**
     * Registry of verified ROM graphics specs keyed by [RegionId].
     *
     * Intentionally empty until exact offsets, compression flags, and SHA-256 allowlists are
     * verified from documented `pret/pokeemerald` / `pret/pokefirered` (or ROM-hack) evidence.
     * Never guess ROM offsets here: [specFor] must remain fail-closed (`null`) for unverified ROMs.
     */
    private val VERIFIED_SPECS: Map<RegionId, List<RegionMapGraphicsSpec>> = emptyMap()

    /**
     * Returns a verified [RegionMapGraphicsSpec] for [romSha256] and [region], or `null` when
     * no verified graphics offsets are registered for that ROM/region.
     *
     * To register a verified ROM backdrop, add a [RegionMapGraphicsSpec] with exact `pret`-verified
     * file offsets and the matching lowercase SHA-256 allowlist to [VERIFIED_SPECS].
     */
    fun specFor(romSha256: String, region: RegionId): RegionMapGraphicsSpec? {
        val canonicalSha = canonicalSha(romSha256)
        if (canonicalSha.isEmpty() || !region.hasCanvas) return null
        return VERIFIED_SPECS[region]?.firstOrNull { spec ->
            spec.romSha256Allowlist.any { it.trim().equals(canonicalSha, ignoreCase = true) }
        }
    }

    /**
     * Extracts and renders a GBA region-map backdrop from [romBytes] using [spec].
     *
     * Strictly gates on [romSha256] matching [RegionMapGraphicsSpec.romSha256Allowlist],
     * validates every tilemap entry, bounds-checks tiles/palette/crop dimensions, and returns
     * `null` on any mismatch, corruption, or out-of-bounds offset.
     */
    fun decodeFromSpec(
        romBytes: ByteArray,
        romSha256: String,
        spec: RegionMapGraphicsSpec
    ): DecodedRegionMap? {
        val canonicalSha = canonicalSha(romSha256)
        if (canonicalSha.isEmpty() || spec.id.isEmpty() || romBytes.isEmpty()) return null
        if (spec.romSha256Allowlist.none { it.trim().equals(canonicalSha, ignoreCase = true) }) {
            return null
        }
        if (!validateGeometry(spec)) return null

        val entryCount = spec.mapWidthTiles * spec.mapHeightTiles
        val requiredTilemapBytes = entryCount * 2
        val tilemapSlice = resolveSlice(
            romBytes = romBytes,
            offset = spec.tilemapOffset,
            lz77 = spec.tilemapLz77,
            minBytes = requiredTilemapBytes,
            maxLz77Bytes = maxOf(GbaLz77.DEFAULT_MAX_OUTPUT_BYTES, requiredTilemapBytes)
        ) ?: return null

        val requiredPaletteBytes = if (spec.is8bpp) {
            PALETTE_8BPP_BYTES
        } else {
            spec.paletteCount * PALETTE_4BPP_BYTES
        }
        val paletteSlice = resolveSlice(
            romBytes = romBytes,
            offset = spec.paletteOffset,
            lz77 = spec.paletteLz77,
            minBytes = requiredPaletteBytes,
            maxLz77Bytes = GbaLz77.DEFAULT_MAX_OUTPUT_BYTES
        ) ?: return null

        val bytesPerTile = if (spec.is8bpp) BYTES_PER_TILE_8BPP else BYTES_PER_TILE_4BPP
        val tilesSlice = resolveSlice(
            romBytes = romBytes,
            offset = spec.tilesOffset,
            lz77 = spec.tilesLz77,
            minBytes = bytesPerTile,
            maxLz77Bytes = GbaLz77.DEFAULT_MAX_OUTPUT_BYTES
        ) ?: return null

        if (!validateTilemapEntries(tilemapSlice, entryCount, tilesSlice.length, bytesPerTile, spec)) {
            return null
        }

        val palette = decodePalettes(paletteSlice, spec)
        val outPixels = renderCroppedPixels(tilemapSlice, tilesSlice, palette, bytesPerTile, spec)
        return DecodedRegionMap(
            width = spec.cropWidth,
            height = spec.cropHeight,
            argbPixels = outPixels,
            romSha256 = canonicalSha,
            specId = spec.id
        )
    }

    private fun validateGeometry(spec: RegionMapGraphicsSpec): Boolean {
        if (spec.mapWidthTiles !in 1..MAX_MAP_TILES_DIM) return false
        if (spec.mapHeightTiles !in 1..MAX_MAP_TILES_DIM) return false
        if (spec.paletteCount !in 1..MAX_PALETTE_BANKS) return false
        if (spec.cropWidth <= 0 || spec.cropHeight <= 0) return false
        if (spec.cropX < 0 || spec.cropY < 0) return false
        val fullWidth = spec.mapWidthTiles.toLong() * TILE_SIZE.toLong()
        val fullHeight = spec.mapHeightTiles.toLong() * TILE_SIZE.toLong()
        if (spec.cropX.toLong() + spec.cropWidth.toLong() > fullWidth) return false
        if (spec.cropY.toLong() + spec.cropHeight.toLong() > fullHeight) return false
        return true
    }

    private fun resolveSlice(
        romBytes: ByteArray,
        offset: Int,
        lz77: Boolean,
        minBytes: Int,
        maxLz77Bytes: Int
    ): ByteSlice? {
        if (lz77) {
            val decompressed = GbaLz77.decompress(romBytes, offset, maxOutputBytes = maxLz77Bytes)
                ?: return null
            if (decompressed.size < minBytes) return null
            return ByteSlice(decompressed, 0, decompressed.size)
        }
        if (offset < 0 || offset > romBytes.size) return null
        val available = romBytes.size - offset
        if (available < minBytes) return null
        return ByteSlice(romBytes, offset, available)
    }

    private fun validateTilemapEntries(
        tilemapSlice: ByteSlice,
        entryCount: Int,
        availableTileBytes: Int,
        bytesPerTile: Int,
        spec: RegionMapGraphicsSpec
    ): Boolean {
        for (i in 0 until entryCount) {
            val entry = u16(tilemapSlice.bytes, tilemapSlice.baseOffset + i * 2)
            val tileIndex = entry and 0x03FF
            val tileEnd = (tileIndex.toLong() + 1L) * bytesPerTile.toLong()
            if (tileEnd > availableTileBytes.toLong()) return false
            if (!spec.is8bpp) {
                val palBank = (entry ushr 12) and 0x0F
                if (palBank >= spec.paletteCount) return false
            }
        }
        return true
    }

    private fun decodePalettes(paletteSlice: ByteSlice, spec: RegionMapGraphicsSpec): IntArray {
        return if (spec.is8bpp) {
            IntArray(PALETTE_8BPP_COLORS).also { palette ->
                palette[0] = 0x00000000
                for (i in 1 until PALETTE_8BPP_COLORS) {
                    val raw = u16(paletteSlice.bytes, paletteSlice.baseOffset + i * 2)
                    palette[i] = RomIconDecoder.bgr555ToArgb(raw)
                }
            }
        } else {
            IntArray(spec.paletteCount * PALETTE_4BPP_COLORS).also { palettes ->
                for (bank in 0 until spec.paletteCount) {
                    val bankBase = bank * PALETTE_4BPP_COLORS
                    val byteBase = paletteSlice.baseOffset + bank * PALETTE_4BPP_BYTES
                    palettes[bankBase] = 0x00000000
                    for (i in 1 until PALETTE_4BPP_COLORS) {
                        val raw = u16(paletteSlice.bytes, byteBase + i * 2)
                        palettes[bankBase + i] = RomIconDecoder.bgr555ToArgb(raw)
                    }
                }
            }
        }
    }

    private fun renderCroppedPixels(
        tilemapSlice: ByteSlice,
        tilesSlice: ByteSlice,
        palette: IntArray,
        bytesPerTile: Int,
        spec: RegionMapGraphicsSpec
    ): IntArray {
        val outPixels = IntArray(spec.cropWidth * spec.cropHeight)
        val minTx = spec.cropX / TILE_SIZE
        val maxTx = (spec.cropX + spec.cropWidth - 1) / TILE_SIZE
        val minTy = spec.cropY / TILE_SIZE
        val maxTy = (spec.cropY + spec.cropHeight - 1) / TILE_SIZE

        for (ty in minTy..maxTy) {
            val tileOriginY = ty * TILE_SIZE
            val pyStart = maxOf(0, spec.cropY - tileOriginY)
            val pyEnd = minOf(TILE_SIZE, spec.cropY + spec.cropHeight - tileOriginY)

            for (tx in minTx..maxTx) {
                val tileOriginX = tx * TILE_SIZE
                val pxStart = maxOf(0, spec.cropX - tileOriginX)
                val pxEnd = minOf(TILE_SIZE, spec.cropX + spec.cropWidth - tileOriginX)

                val entryIndex = ty * spec.mapWidthTiles + tx
                val entry = u16(tilemapSlice.bytes, tilemapSlice.baseOffset + entryIndex * 2)
                val tileIndex = entry and 0x03FF
                val hFlip = (entry and 0x0400) != 0
                val vFlip = (entry and 0x0800) != 0
                val palBase = if (spec.is8bpp) 0 else ((entry ushr 12) and 0x0F) * PALETTE_4BPP_COLORS
                val tileBase = tilesSlice.baseOffset + tileIndex * bytesPerTile

                for (py in pyStart until pyEnd) {
                    val srcY = if (vFlip) (TILE_SIZE - 1) - py else py
                    val dstRowOffset = (tileOriginY + py - spec.cropY) * spec.cropWidth + (tileOriginX - spec.cropX)
                    for (px in pxStart until pxEnd) {
                        val srcX = if (hFlip) (TILE_SIZE - 1) - px else px
                        val colorIndex = if (spec.is8bpp) {
                            tilesSlice.bytes[tileBase + srcY * TILE_SIZE + srcX].toInt() and 0xFF
                        } else {
                            val packed = tilesSlice.bytes[tileBase + srcY * 4 + (srcX ushr 1)].toInt() and 0xFF
                            if ((srcX and 1) == 0) packed and 0x0F else (packed ushr 4) and 0x0F
                        }
                        outPixels[dstRowOffset + px] = palette[palBase + colorIndex]
                    }
                }
            }
        }
        return outPixels
    }

    private fun u16(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)

    private fun canonicalSha(raw: String?): String = raw?.trim()?.lowercase().orEmpty()
}

/**
 * Thread-safe bounded LRU cache for decoded GBA region-map backdrops, keyed by
 * `(romSha256, specId, bindingGeneration)`.
 *
 * Mirrors [RomIconCache] session-binding isolation: switching or clearing the active ROM
 * immediately clears cached entries and advances [bindingGeneration] so stale or in-flight
 * decodes from a prior ROM session never leak across sessions.
 */
class RomRegionMapCache(
    val maxEntries: Int = DEFAULT_MAX_ENTRIES
) {
    init {
        require(maxEntries > 0) { "maxEntries must be positive: $maxEntries" }
    }

    data class Key(
        val romSha256: String,
        val specId: String,
        val bindingGeneration: Long
    )

    private data class CacheEntry(
        val spec: RegionMapGraphicsSpec,
        val map: DecodedRegionMap
    )

    private val lock = Any()
    private val cache = object : LinkedHashMap<Key, CacheEntry>(maxEntries + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, CacheEntry>?): Boolean {
            return size > maxEntries
        }
    }

    private var boundRomSha256: String? = null
    private var boundRomBytes: ByteArray? = null
    private var bindingGeneration: Long = 0L

    @Volatile
    internal var mapDecoder: (ByteArray, String, RegionMapGraphicsSpec) -> DecodedRegionMap? =
        RomRegionMapExtractor::decodeFromSpec

    /**
     * Binds the active ROM image and SHA-256 for on-demand region-map decoding.
     * Immediately clears cached entries and increments [bindingGeneration] so any prior ROM
     * session or in-flight decode is invalidated.
     */
    fun bindRom(romSha256: String?, romBytes: ByteArray?) {
        val canonical = canonicalSha(romSha256)
        synchronized(lock) {
            bindingGeneration++
            cache.clear()
            boundRomSha256 = canonical.takeIf { it.isNotEmpty() }
            boundRomBytes = romBytes?.copyOf()
        }
    }

    /** Clears all cached backdrops and releases any bound ROM reference. */
    fun clear() {
        synchronized(lock) {
            bindingGeneration++
            cache.clear()
            boundRomSha256 = null
            boundRomBytes = null
        }
    }

    fun size(): Int = synchronized(lock) { cache.size }

    fun activeRomSha256(): String? = synchronized(lock) { boundRomSha256 }

    /** Monotonically increases on every [bindRom] and [clear] call. */
    fun bindingGeneration(): Long = synchronized(lock) { bindingGeneration }

    /** Returns an already-cached backdrop matching the exact [spec] for the current binding, or `null` on miss/mismatch. */
    fun getCached(
        romSha256: String?,
        spec: RegionMapGraphicsSpec,
        expectedBindingGeneration: Long? = null
    ): DecodedRegionMap? {
        val canonical = canonicalSha(romSha256)
        if (canonical.isEmpty() || spec.id.isEmpty()) return null
        if (spec.romSha256Allowlist.none { it.equals(canonical, ignoreCase = true) }) return null
        synchronized(lock) {
            if (expectedBindingGeneration != null && bindingGeneration != expectedBindingGeneration) {
                return null
            }
            return cache[Key(canonical, spec.id, bindingGeneration)]?.takeIf { it.spec == spec }?.map
        }
    }

    /**
     * Returns a cached or lazily decoded region-map backdrop for the currently bound ROM.
     *
     * Returns `null` if [romSha256] does not match the active bound ROM, if
     * [expectedBindingGeneration] is stale, or if decoding fails. If [bindRom] or [clear]
     * advances [bindingGeneration] while decoding is in flight, the stale result is discarded.
     */
    fun getMap(
        romSha256: String?,
        spec: RegionMapGraphicsSpec,
        expectedBindingGeneration: Long? = null
    ): DecodedRegionMap? {
        val canonical = canonicalSha(romSha256)
        if (canonical.isEmpty() || spec.id.isEmpty()) return null
        if (spec.romSha256Allowlist.none { it.equals(canonical, ignoreCase = true) }) return null

        val capturedGen: Long
        val capturedBoundSha: String?
        val romBytesSnapshot: ByteArray?
        val key: Key

        synchronized(lock) {
            if (expectedBindingGeneration != null && bindingGeneration != expectedBindingGeneration) {
                return null
            }
            if (canonical != boundRomSha256) {
                return null
            }
            key = Key(canonical, spec.id, bindingGeneration)
            cache[key]?.takeIf { it.spec == spec }?.let { return it.map }
            capturedGen = bindingGeneration
            capturedBoundSha = boundRomSha256
            romBytesSnapshot = boundRomBytes
        }

        val decoded = if (romBytesSnapshot != null) {
            mapDecoder(romBytesSnapshot, canonical, spec)
        } else {
            null
        } ?: return null

        synchronized(lock) {
            if (bindingGeneration == capturedGen &&
                boundRomSha256 == capturedBoundSha &&
                (expectedBindingGeneration == null || bindingGeneration == expectedBindingGeneration)
            ) {
                cache[key] = CacheEntry(spec, decoded)
                return decoded
            }
        }
        return null
    }

    /**
     * Decodes (or fetches from cache) using caller-supplied [romBytes] and [spec], keyed by
     * `(romSha256, spec.id, bindingGeneration)`.
     *
     * Refuses specs whose allowlist excludes [romSha256], requires exact descriptor equality on
     * cache hits, and refuses foreign SHAs or mismatched caller bytes while a ROM is actively
     * bound so caller-supplied bytes can never poison [getMap] for the bound ROM.
     */
    fun getOrDecode(
        romSha256: String,
        romBytes: ByteArray?,
        spec: RegionMapGraphicsSpec?,
        expectedBindingGeneration: Long? = null
    ): DecodedRegionMap? {
        val canonical = canonicalSha(romSha256)
        if (canonical.isEmpty() || spec == null || spec.id.isEmpty()) return null
        if (spec.romSha256Allowlist.none { it.equals(canonical, ignoreCase = true) }) return null

        val capturedGen: Long
        val capturedBoundSha: String?
        val decodeBytes: ByteArray?
        val key: Key

        synchronized(lock) {
            if (expectedBindingGeneration != null && bindingGeneration != expectedBindingGeneration) {
                return null
            }
            if (boundRomSha256 != null) {
                if (canonical != boundRomSha256) return null
                val boundBytes = boundRomBytes ?: return null
                if (romBytes == null || (romBytes !== boundBytes && !romBytes.contentEquals(boundBytes))) {
                    return null
                }
                decodeBytes = boundBytes
            } else {
                decodeBytes = romBytes
            }
            key = Key(canonical, spec.id, bindingGeneration)
            cache[key]?.takeIf { it.spec == spec }?.let { return it.map }
            capturedGen = bindingGeneration
            capturedBoundSha = boundRomSha256
        }

        val decoded = if (decodeBytes != null) {
            mapDecoder(decodeBytes, canonical, spec)
        } else {
            null
        } ?: return null

        synchronized(lock) {
            if (bindingGeneration == capturedGen &&
                boundRomSha256 == capturedBoundSha &&
                (expectedBindingGeneration == null || bindingGeneration == expectedBindingGeneration)
            ) {
                cache[key] = CacheEntry(spec, decoded)
                return decoded
            }
        }
        return null
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES: Int = 8

        private fun canonicalSha(raw: String?): String = raw?.trim()?.lowercase().orEmpty()
    }
}
