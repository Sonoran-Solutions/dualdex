package com.dualdex.pokemon

import android.graphics.Bitmap
import com.dualdex.sprites.Gba4bppTileDecoder
import com.dualdex.sprites.GbaRomIconExtractor
import com.dualdex.sprites.GbaRomPointerTable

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

    /** True when each icon sheet is stored as a GBA LZ77 stream. Declared, never auto-detected. */
    abstract val iconDataLz77: Boolean
}

/** Vanilla Gen III / CFRU split-table layout (`gMonIconTable` + `gMonIconPaletteIndices` + `gMonIconPaletteTable`). */
data class VanillaMonIconSpec(
    val iconPtrTableGba: Long,
    val paletteIndexTableGba: Long,
    override val paletteTableGba: Long,
    override val speciesCount: Int = 412,
    override val paletteCount: Int = 6,
    override val paletteTableUsesSpritePaletteStruct: Boolean = true,
    override val frameCount: Int = 2,
    override val iconDataLz77: Boolean = false,
    /** Icon row of Unown B; B..? follow in order. Null when the ROM's Unown rows are unknown. */
    val unownFormBaseId: Int? = null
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
    override val frameCount: Int = 2,
    override val iconDataLz77: Boolean = false
) : RomIconTableSpec()

/**
 * Pure JVM, fail-closed GBA 4bpp 32x32 species mini-icon decoder and procedural fallback renderer.
 *
 * Decodes icons strictly at runtime from the user's own loaded ROM bytes; no copyrighted sprites
 * or tiles are bundled. Any malformed, unaligned, or out-of-bounds ROM pointer returns `null`.
 */
object RomIconDecoder {
    const val ICON_WIDTH: Int = Gba4bppTileDecoder.ICON_SIZE
    const val ICON_HEIGHT: Int = Gba4bppTileDecoder.ICON_SIZE
    const val ROM_BASE: Long = GbaRomPointerTable.ROM_BASE
    const val MAX_GBA_ROM_BYTES: Long = GbaRomPointerTable.MAX_ROM_BYTES // 32 MiB

    /** Expands a 15-bit GBA BGR555 color to opaque 32-bit ARGB (`0xFFRRGGBB`). */
    fun bgr555ToArgb(bgr555: Int): Int = Gba4bppTileDecoder.bgr555ToArgb(bgr555)

    /** Decodes a 16-color palette (index 0 transparent), or `null` if out of bounds. */
    fun decodePalette(bytes: ByteArray, offset: Int): IntArray? = Gba4bppTileDecoder.decodePalette(bytes, offset)

    /** Decodes 1 or 2 consecutive 32x32 4bpp frames. Returns `null` on invalid bounds. */
    fun decode4bppTiles(
        tileBytes: ByteArray,
        tileOffset: Int,
        palette: IntArray,
        frameCount: Int = 2
    ): DecodedIcon? {
        if (frameCount !in 1..2) return null
        val frames = List(frameCount) {
            Gba4bppTileDecoder.decodeIconFrame(tileBytes, palette, it, tileOffset) ?: return null
        }
        return DecodedIcon(frames = frames)
    }

    /** In-memory form of [GbaRomIconExtractor.extract]; fails closed (`null`) in the same cases. */
    fun decode(romBytes: ByteArray, speciesId: Int, spec: RomIconTableSpec): DecodedIcon? =
        GbaRomIconExtractor.extract(GbaRomPointerTable.of(romBytes), speciesId, spec)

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
