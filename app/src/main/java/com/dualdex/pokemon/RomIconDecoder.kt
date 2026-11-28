package com.dualdex.pokemon

import android.graphics.Bitmap

/**
 * Decoded 32x32 ARGB species mini-icon (1 or 2 animation frames).
 *
 * Keeps pixel data as plain [IntArray]s so pure JVM unit tests run without Android [Bitmap]
 * mocking. UI views convert a frame on demand via [toBitmap] and blit with `isFilterBitmap = false`.
 */
data class DecodedIcon(
    val width: Int = RomIconDecoder.ICON_WIDTH,
    val height: Int = RomIconDecoder.ICON_HEIGHT,
    val frames: List<IntArray>,
    val isFallback: Boolean = false
) {
    init {
        require(width > 0 && height > 0) { "Icon dimensions must be positive: ${width}x$height" }
        require(frames.isNotEmpty()) { "DecodedIcon must contain at least one frame" }
        val expectedPixels = width * height
        require(frames.all { it.size == expectedPixels }) {
            "Every icon frame must contain exactly $expectedPixels pixels"
        }
    }

    fun frameAt(index: Int): IntArray = frames[index.coerceIn(0, frames.lastIndex)]

    /** Wraps the chosen frame into an Android [Bitmap]. Call only on Android UI/runtime paths. */
    fun toBitmap(frameIndex: Int = 0): Bitmap {
        val pixels = frameAt(frameIndex)
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is DecodedIcon) return false
        if (width != other.width || height != other.height || isFallback != other.isFallback) return false
        if (frames.size != other.frames.size) return false
        for (i in frames.indices) {
            if (!frames[i].contentEquals(other.frames[i])) return false
        }
        return true
    }

    override fun hashCode(): Int {
        var result = width
        result = 31 * result + height
        result = 31 * result + isFallback.hashCode()
        for (frame in frames) {
            result = 31 * result + frame.contentHashCode()
        }
        return result
    }
}

/**
 * Explicit ROM table descriptor for runtime 4bpp mini-icon decoding.
 *
 * Every GBA ROM address uses [Long] arithmetic bounded to the 32 MiB GBA ROM window
 * `[0x08000000, 0x0A000000)` with 4-byte pointer-word alignment validation.
 */
sealed class RomIconTableSpec {
    abstract val paletteTableGba: Long
    abstract val speciesCount: Int
    abstract val paletteCount: Int
    abstract val frameCount: Int

    /**
     * When true, [paletteTableGba] is an array of 8-byte `SpritePalette { const u16 *data; u16 tag; u16 pad; }`
     * entries whose first word points to a 32-byte BGR555 palette. When false, [paletteTableGba]
     * points directly to contiguous 32-byte BGR555 palettes.
     */
    abstract val paletteTableUsesSpritePaletteStruct: Boolean
}

/** Vanilla Gen III / CFRU split-table layout (`gMonIconTable` + `gMonIconPaletteIndices` + `gMonIconPaletteTable`). */
data class VanillaMonIconSpec(
    val iconPtrTableGba: Long,
    val paletteIndexTableGba: Long,
    override val paletteTableGba: Long,
    override val speciesCount: Int = 412,
    override val paletteCount: Int = 6,
    override val paletteTableUsesSpritePaletteStruct: Boolean = true,
    override val frameCount: Int = 2
) : RomIconTableSpec()

/** `pokeemerald-expansion` / H&S unified `gSpeciesInfo` layout (icon pointer + 3-bit palette index fields). */
data class ExpansionSpeciesIconSpec(
    val speciesInfoTableGba: Long,
    val stride: Int,
    val iconPtrOffset: Int,
    val paletteIndexOffset: Int,
    override val paletteTableGba: Long,
    override val speciesCount: Int = 2048,
    override val paletteCount: Int = 6,
    override val paletteTableUsesSpritePaletteStruct: Boolean = true,
    override val frameCount: Int = 2
) : RomIconTableSpec()

/**
 * Pure JVM, fail-closed GBA 4bpp 32x32 species mini-icon decoder and procedural fallback renderer.
 *
 * Decodes icons strictly at runtime from the user's own loaded ROM bytes; no copyrighted sprites
 * or tiles are bundled. Any malformed, unaligned, or out-of-bounds ROM pointer returns `null`.
 */
object RomIconDecoder {
    const val ICON_WIDTH: Int = 32
    const val ICON_HEIGHT: Int = 32
    const val TILES_PER_ROW: Int = 4
    const val TILES_PER_COL: Int = 4
    const val TILE_SIZE: Int = 8
    const val BYTES_PER_TILE: Int = 32
    const val BYTES_PER_FRAME: Int = TILES_PER_ROW * TILES_PER_COL * BYTES_PER_TILE // 512
    const val PALETTE_COLORS: Int = 16
    const val PALETTE_BYTES: Int = PALETTE_COLORS * 2 // 32
    const val SPRITE_PALETTE_ENTRY_BYTES: Int = 8
    const val ROM_BASE: Long = 0x08000000L
    const val ROM_END_CAP: Long = 0x0A000000L
    const val MAX_GBA_ROM_BYTES: Long = ROM_END_CAP - ROM_BASE // 32 MiB

    /** Expands a 15-bit GBA BGR555 color to opaque 32-bit ARGB (`0xFFRRGGBB`). */
    fun bgr555ToArgb(bgr555: Int): Int {
        val r5 = bgr555 and 0x1F
        val g5 = (bgr555 ushr 5) and 0x1F
        val b5 = (bgr555 ushr 10) and 0x1F
        val r8 = (r5 shl 3) or (r5 ushr 2)
        val g8 = (g5 shl 3) or (g5 ushr 2)
        val b8 = (b5 shl 3) or (b5 ushr 2)
        return (0xFF shl 24) or (r8 shl 16) or (g8 shl 8) or b8
    }

    /**
     * Decodes a 16-color GBA BGR555 palette (32 bytes). Index 0 is always fully transparent
     * (`0x00000000`); indices 1..15 are opaque (`0xFFRRGGBB`). Returns `null` if out of bounds.
     */
    fun decodePalette(bytes: ByteArray, offset: Int): IntArray? {
        if (offset < 0 || offset.toLong() > bytes.size.toLong() - PALETTE_BYTES.toLong()) {
            return null
        }
        val palette = IntArray(PALETTE_COLORS)
        palette[0] = 0x00000000
        for (i in 1 until PALETTE_COLORS) {
            val raw = u16(bytes, offset + i * 2)
            palette[i] = bgr555ToArgb(raw)
        }
        return palette
    }

    /**
     * Decodes 1 or 2 frames of GBA 4bpp tiled 32x32 pixels (4x4 tiles of 8x8 pixels = 512 bytes
     * per frame; low nibble = left pixel, high nibble = right pixel). Returns `null` on invalid bounds.
     */
    fun decode4bppTiles(
        tileBytes: ByteArray,
        tileOffset: Int,
        palette: IntArray,
        frameCount: Int = 2
    ): DecodedIcon? {
        if (palette.size != PALETTE_COLORS || frameCount !in 1..2 || tileOffset < 0) {
            return null
        }
        val neededBytes = frameCount.toLong() * BYTES_PER_FRAME.toLong()
        if (tileOffset.toLong() > tileBytes.size.toLong() - neededBytes) {
            return null
        }

        val frames = ArrayList<IntArray>(frameCount)
        for (frameIdx in 0 until frameCount) {
            val pixels = IntArray(ICON_WIDTH * ICON_HEIGHT)
            val frameBase = tileOffset + frameIdx * BYTES_PER_FRAME
            for (tileY in 0 until TILES_PER_COL) {
                for (tileX in 0 until TILES_PER_ROW) {
                    val tileIndex = tileY * TILES_PER_ROW + tileX
                    val tileBase = frameBase + tileIndex * BYTES_PER_TILE
                    val dstTileY = tileY * TILE_SIZE
                    val dstTileX = tileX * TILE_SIZE
                    for (py in 0 until TILE_SIZE) {
                        val rowBase = tileBase + py * 4
                        val dstRowOffset = (dstTileY + py) * ICON_WIDTH + dstTileX
                        for (pxPair in 0 until 4) {
                            val packed = tileBytes[rowBase + pxPair].toInt() and 0xFF
                            val leftIdx = packed and 0x0F
                            val rightIdx = (packed ushr 4) and 0x0F
                            pixels[dstRowOffset + pxPair * 2] = palette[leftIdx]
                            pixels[dstRowOffset + pxPair * 2 + 1] = palette[rightIdx]
                        }
                    }
                }
            }
            frames.add(pixels)
        }
        return DecodedIcon(width = ICON_WIDTH, height = ICON_HEIGHT, frames = frames, isFallback = false)
    }

    /**
     * Decodes [speciesId]'s 32x32 4bpp mini-icon from [romBytes] using [spec].
     *
     * Fails closed (`null`) on empty/truncated ROMs, out-of-range species or palette indices,
     * misaligned pointer words, or pointers outside `[0x08000000, 0x0A000000)`.
     */
    fun decode(romBytes: ByteArray, speciesId: Int, spec: RomIconTableSpec): DecodedIcon? {
        if (romBytes.isEmpty()) return null
        if (spec.speciesCount <= 0 || spec.paletteCount <= 0 || spec.frameCount !in 1..2) return null
        if (speciesId < 0 || speciesId >= spec.speciesCount) return null

        val effectiveRomBytes = minOf(romBytes.size.toLong(), MAX_GBA_ROM_BYTES)
        val tileByteLength = spec.frameCount.toLong() * BYTES_PER_FRAME.toLong()

        val iconDataOff: Long
        val paletteIndex: Int

        when (spec) {
            is VanillaMonIconSpec -> {
                val ptrFieldGba = checkedAdd(spec.iconPtrTableGba, speciesId.toLong() * 4L) ?: return null
                val iconDataGba = readAlignedRomPointer(romBytes, effectiveRomBytes, ptrFieldGba) ?: return null
                iconDataOff = gbaToRomOffset(iconDataGba, tileByteLength, effectiveRomBytes, requireAligned4 = true)
                    ?: return null

                val palIdxFieldGba = checkedAdd(spec.paletteIndexTableGba, speciesId.toLong()) ?: return null
                val palIdxOff = gbaToRomOffset(palIdxFieldGba, 1L, effectiveRomBytes, requireAligned4 = false)
                    ?: return null
                paletteIndex = romBytes[palIdxOff.toInt()].toInt() and 0xFF
            }

            is ExpansionSpeciesIconSpec -> {
                if (spec.stride <= 0 || (spec.stride and 3) != 0) return null
                if (spec.iconPtrOffset < 0 || (spec.iconPtrOffset and 3) != 0) return null
                if (spec.iconPtrOffset.toLong() > spec.stride.toLong() - 4L) return null
                if (spec.paletteIndexOffset < 0 || spec.paletteIndexOffset >= spec.stride) return null

                val rowGba = checkedAdd(spec.speciesInfoTableGba, speciesId.toLong() * spec.stride.toLong())
                    ?: return null
                val rowOff = gbaToRomOffset(rowGba, spec.stride.toLong(), effectiveRomBytes, requireAligned4 = true)
                    ?: return null

                val ptrFieldGba = checkedAdd(rowGba, spec.iconPtrOffset.toLong()) ?: return null
                val iconDataGba = readAlignedRomPointer(romBytes, effectiveRomBytes, ptrFieldGba) ?: return null
                iconDataOff = gbaToRomOffset(iconDataGba, tileByteLength, effectiveRomBytes, requireAligned4 = true)
                    ?: return null

                // Expansion packs monIconPalette into a 3-bit bitfield.
                paletteIndex = (romBytes[(rowOff + spec.paletteIndexOffset.toLong()).toInt()].toInt() and 0x07)
            }
        }

        if (paletteIndex !in 0 until spec.paletteCount) return null

        val paletteOff = resolvePaletteOffset(romBytes, effectiveRomBytes, spec, paletteIndex) ?: return null
        val palette = decodePalette(romBytes, paletteOff.toInt()) ?: return null
        return decode4bppTiles(romBytes, iconDataOff.toInt(), palette, spec.frameCount)
    }

    /**
     * Deterministic original 32x32 geometric type-colored pixel badge used whenever ROM mini-icon
     * tables are unavailable or unverified. Produces two subtly bobbing frames with crisp pixel edges.
     */
    fun renderFallbackIcon(
        speciesId: Int,
        primaryType: PokemonType?,
        secondaryType: PokemonType? = null
    ): DecodedIcon {
        val baseColor = (primaryType?.colorHex?.toInt() ?: 0xFF567482.toInt()) or (0xFF shl 24)
        val accentColor = ((secondaryType ?: primaryType)?.colorHex?.toInt() ?: 0xFF3E5966.toInt()) or (0xFF shl 24)
        val outlineColor = darken(baseColor, 0.35f)
        val highlightColor = lighten(baseColor, 0.35f)
        val emblemColor = 0xFFF4FAF8.toInt()
        val emblemShadow = darken(accentColor, 0.55f)

        val frame0 = drawBadgeFrame(
            speciesId = speciesId,
            yShift = 0,
            primary = baseColor,
            secondary = accentColor,
            outline = outlineColor,
            highlight = highlightColor,
            emblem = emblemColor,
            emblemShadow = emblemShadow
        )
        val frame1 = drawBadgeFrame(
            speciesId = speciesId,
            yShift = -1,
            primary = baseColor,
            secondary = accentColor,
            outline = outlineColor,
            highlight = highlightColor,
            emblem = emblemColor,
            emblemShadow = emblemShadow
        )
        return DecodedIcon(
            width = ICON_WIDTH,
            height = ICON_HEIGHT,
            frames = listOf(frame0, frame1),
            isFallback = true
        )
    }

    /** Original muted 32x32 silhouette badge for spoiler-masked Pokédex entries. */
    fun renderSilhouetteIcon(): DecodedIcon {
        val frame = IntArray(ICON_WIDTH * ICON_HEIGHT)
        val outline = 0xFF1A2C34.toInt()
        val fill = 0xFF2B4652.toInt()
        val glyph = 0xFF8AA8B2.toInt()
        for (y in 4..27) {
            for (x in 4..27) {
                val dx = x - 15.5f
                val dy = y - 15.5f
                val distSq = dx * dx + dy * dy
                when {
                    distSq <= 10.5f * 10.5f -> frame[y * ICON_WIDTH + x] = fill
                    distSq <= 12.0f * 12.0f -> frame[y * ICON_WIDTH + x] = outline
                }
            }
        }
        val qGlyph = arrayOf(
            "..XXX..",
            ".X...X.",
            ".....X.",
            "....X..",
            "...X...",
            ".......",
            "...X..."
        )
        val ox = 9
        val oy = 9
        for (row in qGlyph.indices) {
            for (col in qGlyph[row].indices) {
                if (qGlyph[row][col] == 'X') {
                    val px = ox + col * 2
                    val py = oy + row * 2
                    for (dy in 0..1) {
                        for (dx in 0..1) {
                            frame[(py + dy) * ICON_WIDTH + (px + dx)] = glyph
                        }
                    }
                }
            }
        }
        return DecodedIcon(width = ICON_WIDTH, height = ICON_HEIGHT, frames = listOf(frame), isFallback = true)
    }

    private fun drawBadgeFrame(
        speciesId: Int,
        yShift: Int,
        primary: Int,
        secondary: Int,
        outline: Int,
        highlight: Int,
        emblem: Int,
        emblemShadow: Int
    ): IntArray {
        val pixels = IntArray(ICON_WIDTH * ICON_HEIGHT)
        val cx = 15.5f
        val cy = 16.5f + yShift
        val outerR2 = 12.0f * 12.0f
        val innerR2 = 10.4f * 10.4f

        for (y in 0 until ICON_HEIGHT) {
            for (x in 0 until ICON_WIDTH) {
                val dx = x - cx
                val dy = y - cy
                val d2 = dx * dx + dy * dy
                if (d2 > outerR2) continue
                val color = when {
                    d2 > innerR2 -> outline
                    dy < -7.5f -> highlight
                    dx + dy > 2.0f -> secondary
                    else -> primary
                }
                pixels[y * ICON_WIDTH + x] = color
            }
        }

        // Deterministic 5x5 symmetric geometric crest seeded by speciesId (2x2 pixel blocks = 10x10).
        var seed = (speciesId * 2654435761L xor 0x5A3C96E1L).toInt()
        if (seed == 0) seed = 0x13579BDF
        val ox = 11
        val oy = 12 + yShift
        for (row in 0 until 5) {
            for (col in 0 until 3) {
                val bit = ((seed ushr (row * 3 + col)) and 1) == 1 || (row == 2 && col == 2)
                if (!bit) continue
                val mirrorCol = 4 - col
                plotBlock2x2(pixels, ox + col * 2, oy + row * 2 + 1, emblemShadow)
                plotBlock2x2(pixels, ox + mirrorCol * 2, oy + row * 2 + 1, emblemShadow)
                plotBlock2x2(pixels, ox + col * 2, oy + row * 2, emblem)
                plotBlock2x2(pixels, ox + mirrorCol * 2, oy + row * 2, emblem)
            }
        }
        return pixels
    }

    private fun plotBlock2x2(pixels: IntArray, x: Int, y: Int, color: Int) {
        for (dy in 0..1) {
            val py = y + dy
            if (py !in 0 until ICON_HEIGHT) continue
            val rowOff = py * ICON_WIDTH
            for (dx in 0..1) {
                val px = x + dx
                if (px in 0 until ICON_WIDTH) {
                    pixels[rowOff + px] = color
                }
            }
        }
    }

    private fun resolvePaletteOffset(
        romBytes: ByteArray,
        effectiveRomBytes: Long,
        spec: RomIconTableSpec,
        paletteIndex: Int
    ): Long? {
        return if (spec.paletteTableUsesSpritePaletteStruct) {
            val entryGba = checkedAdd(
                spec.paletteTableGba,
                paletteIndex.toLong() * SPRITE_PALETTE_ENTRY_BYTES.toLong()
            ) ?: return null
            // Validate full 8-byte SpritePalette struct fits inside ROM and is 4-byte aligned.
            gbaToRomOffset(entryGba, SPRITE_PALETTE_ENTRY_BYTES.toLong(), effectiveRomBytes, requireAligned4 = true)
                ?: return null
            val palDataGba = readAlignedRomPointer(romBytes, effectiveRomBytes, entryGba) ?: return null
            gbaToRomOffset(palDataGba, PALETTE_BYTES.toLong(), effectiveRomBytes, requireAligned4 = true)
        } else {
            val palGba = checkedAdd(spec.paletteTableGba, paletteIndex.toLong() * PALETTE_BYTES.toLong())
                ?: return null
            gbaToRomOffset(palGba, PALETTE_BYTES.toLong(), effectiveRomBytes, requireAligned4 = true)
        }
    }

    private fun gbaToRomOffset(
        gbaAddr: Long,
        byteLength: Long,
        effectiveRomBytes: Long,
        requireAligned4: Boolean
    ): Long? {
        if (byteLength <= 0L) return null
        if (gbaAddr < ROM_BASE || gbaAddr >= ROM_END_CAP) return null
        val offset = gbaAddr - ROM_BASE
        if (requireAligned4 && (offset and 3L) != 0L) return null
        if (byteLength > effectiveRomBytes || offset > effectiveRomBytes - byteLength) return null
        return offset
    }

    private fun readAlignedRomPointer(
        romBytes: ByteArray,
        effectiveRomBytes: Long,
        ptrFieldGba: Long
    ): Long? {
        val fieldOff = gbaToRomOffset(ptrFieldGba, 4L, effectiveRomBytes, requireAligned4 = true) ?: return null
        val targetGba = u32(romBytes, fieldOff.toInt())
        if (targetGba < ROM_BASE || targetGba >= ROM_END_CAP) return null
        if (((targetGba - ROM_BASE) and 3L) != 0L) return null
        return targetGba
    }

    private fun checkedAdd(base: Long, delta: Long): Long? {
        if (delta < 0L) return null
        val sum = base + delta
        return if (sum < base) null else sum
    }

    private fun u16(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)

    private fun u32(bytes: ByteArray, offset: Int): Long =
        (bytes[offset].toLong() and 0xFFL) or
            ((bytes[offset + 1].toLong() and 0xFFL) shl 8) or
            ((bytes[offset + 2].toLong() and 0xFFL) shl 16) or
            ((bytes[offset + 3].toLong() and 0xFFL) shl 24)

    private fun darken(argb: Int, factor: Float): Int {
        val r = (((argb ushr 16) and 0xFF) * factor).toInt().coerceIn(0, 255)
        val g = (((argb ushr 8) and 0xFF) * factor).toInt().coerceIn(0, 255)
        val b = ((argb and 0xFF) * factor).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    private fun lighten(argb: Int, amount: Float): Int {
        val r = ((argb ushr 16) and 0xFF).let { (it + (255 - it) * amount).toInt().coerceIn(0, 255) }
        val g = ((argb ushr 8) and 0xFF).let { (it + (255 - it) * amount).toInt().coerceIn(0, 255) }
        val b = (argb and 0xFF).let { (it + (255 - it) * amount).toInt().coerceIn(0, 255) }
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }
}
