package com.dualdex.sprites

/**
 * Clean-room GBA 4bpp tile and BGR555 palette decoder. Pure JVM; the only place these pixel
 * formats are decoded for species icons.
 *
 * A tile is 8×8 pixels in 32 bytes, one nibble per pixel, low nibble on the left. A party
 * mini-icon frame is 4×4 tiles (32×32 pixels, 512 bytes) and a second frame directly follows it.
 */
object Gba4bppTileDecoder {
    const val TILE_SIZE = 8
    const val BYTES_PER_TILE = 32
    const val ICON_TILES = 4
    const val ICON_SIZE = ICON_TILES * TILE_SIZE
    const val BYTES_PER_ICON_FRAME = ICON_TILES * ICON_TILES * BYTES_PER_TILE
    const val PALETTE_COLORS = 16
    const val PALETTE_BYTES = PALETTE_COLORS * 2

    /** Expands a 15-bit BGR555 colour to opaque ARGB; full 5-bit intensity maps to 255. */
    fun bgr555ToArgb(bgr555: Int): Int {
        fun expand(c: Int) = (c shl 3) or (c shr 2)
        val r = expand(bgr555 and 0x1F)
        val g = expand((bgr555 shr 5) and 0x1F)
        val b = expand((bgr555 shr 10) and 0x1F)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    /** Decodes 16 colours; index 0 is always transparent. Null when [bytes] is too short. */
    fun decodePalette(bytes: ByteArray, offset: Int = 0): IntArray? {
        if (offset < 0 || offset > bytes.size - PALETTE_BYTES) return null
        return IntArray(PALETTE_COLORS) { i ->
            if (i == 0) {
                0
            } else {
                val at = offset + i * 2
                bgr555ToArgb((bytes[at].toInt() and 0xFF) or ((bytes[at + 1].toInt() and 0xFF) shl 8))
            }
        }
    }

    /**
     * Decodes 32×32 frame [frame] of the icon sheet starting at [offset] to row-major ARGB.
     * Null when the frame does not fit in [bytes] or [palette] is not a 16-colour palette.
     */
    fun decodeIconFrame(bytes: ByteArray, palette: IntArray, frame: Int = 0, offset: Int = 0): IntArray? {
        if (palette.size != PALETTE_COLORS || frame !in 0..1 || offset < 0) return null
        val base = offset.toLong() + frame * BYTES_PER_ICON_FRAME
        if (base > bytes.size.toLong() - BYTES_PER_ICON_FRAME) return null
        val pixels = IntArray(ICON_SIZE * ICON_SIZE)
        for (i in 0 until BYTES_PER_ICON_FRAME) {
            val packed = bytes[base.toInt() + i].toInt() and 0xFF
            val tile = i / BYTES_PER_TILE
            val inTile = i % BYTES_PER_TILE
            val x = (tile % ICON_TILES) * TILE_SIZE + (inTile % 4) * 2
            val y = (tile / ICON_TILES) * TILE_SIZE + inTile / 4
            pixels[y * ICON_SIZE + x] = palette[packed and 0x0F]
            pixels[y * ICON_SIZE + x + 1] = palette[packed shr 4]
        }
        return pixels
    }
}
