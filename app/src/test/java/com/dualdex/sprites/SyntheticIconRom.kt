package com.dualdex.sprites

import com.dualdex.pokemon.VanillaMonIconSpec

/** Builds minimal GBA images with made-up icons. No byte comes from any real game. */
internal class SyntheticIconRom(private val speciesCount: Int = 8, private val lz77: Boolean = false, size: Int = 0x4000) {
    val bytes = ByteArray(size)
    val spec = VanillaMonIconSpec(
        iconPtrTableGba = GbaRomPointerTable.ROM_BASE + POINTERS,
        paletteIndexTableGba = GbaRomPointerTable.ROM_BASE + PALETTE_INDICES,
        paletteTableGba = GbaRomPointerTable.ROM_BASE + PALETTE_TABLE,
        speciesCount = speciesCount,
        paletteCount = 3,
        iconDataLz77 = lz77
    )
    private var nextIcon = ICONS

    init {
        for (palette in 0 until 3) {
            u32(PALETTE_TABLE + palette * 8, GbaRomPointerTable.ROM_BASE + PALETTES + palette * 32)
            for (color in 0 until 16) u16(PALETTES + palette * 32 + color * 2, colorOf(palette, color))
        }
    }

    /** Stores a two-frame icon whose pixel (x, y) of frame f is [pixelOf] (0..15). */
    fun addIcon(species: Int, palette: Int, pixelOf: (f: Int, x: Int, y: Int) -> Int): SyntheticIconRom {
        val sheet = ByteArray(1024)
        for (f in 0..1) for (y in 0 until 32) for (x in 0 until 32) {
            val at = f * 512 + (y / 8 * 4 + x / 8) * 32 + (y % 8) * 4 + (x % 8) / 2
            sheet[at] = (sheet[at].toInt() or (pixelOf(f, x, y) shl (4 * (x % 2)))).toByte()
        }
        val stored = if (lz77) literalLz77(sheet) else sheet
        stored.copyInto(bytes, nextIcon)
        u32(POINTERS + species * 4, GbaRomPointerTable.ROM_BASE + nextIcon)
        bytes[PALETTE_INDICES + species] = palette.toByte()
        nextIcon += (stored.size + 3) / 4 * 4
        return this
    }

    fun u16(at: Int, value: Int) = repeat(2) { bytes[at + it] = (value shr (8 * it)).toByte() }
    fun u32(at: Int, value: Long) = repeat(4) { bytes[at + it] = (value shr (8 * it)).toByte() }

    companion object {
        const val POINTERS = 0x100
        const val PALETTE_INDICES = 0x900
        const val PALETTE_TABLE = 0xB00
        const val PALETTES = 0xC00
        const val ICONS = 0x1000

        fun colorOf(palette: Int, color: Int): Int = (palette * 7 + color) or ((31 - color) shl 5) or (color shl 11)

        /** Expected ARGB, computed independently of the decoder under test. */
        fun argbOf(palette: Int, color: Int): Int {
            if (color == 0) return 0
            val raw = colorOf(palette, color)
            fun channel(shift: Int): Int {
                val c = raw / (1 shl shift) % 32
                return c * 8 + c / 4
            }
            return (0xFF000000L + channel(0) * 65536L + channel(5) * 256L + channel(10)).toInt()
        }

        fun literalLz77(data: ByteArray): ByteArray {
            val header = byteArrayOf(0x10, data.size.toByte(), (data.size shr 8).toByte(), (data.size shr 16).toByte())
            return data.toList().chunked(8).fold(header) { out, chunk -> out + 0 + chunk.toByteArray() }
        }
    }
}
