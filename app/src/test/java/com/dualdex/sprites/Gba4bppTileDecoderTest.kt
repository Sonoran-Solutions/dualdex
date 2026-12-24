package com.dualdex.sprites

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class Gba4bppTileDecoderTest {
    private val palette = IntArray(16) { if (it == 0) 0 else 0xFF000000.toInt() or it }

    @Test
    fun expandsEveryChannelToFullRange() {
        assertEquals(0xFF000000.toInt(), Gba4bppTileDecoder.bgr555ToArgb(0))
        assertEquals(0xFFFF0000.toInt(), Gba4bppTileDecoder.bgr555ToArgb(0x001F))
        assertEquals(0xFF00FF00.toInt(), Gba4bppTileDecoder.bgr555ToArgb(0x03E0))
        assertEquals(0xFF0000FF.toInt(), Gba4bppTileDecoder.bgr555ToArgb(0x7C00))
        assertEquals("bit 15 is ignored", 0xFFFFFFFF.toInt(), Gba4bppTileDecoder.bgr555ToArgb(0xFFFF))
        for (c in 0..31) assertEquals(c * 8 + c / 4, Gba4bppTileDecoder.bgr555ToArgb(c) shr 16 and 0xFF)
    }

    @Test
    fun paletteIndexZeroIsTransparentAndShortPalettesFail() {
        val white = ByteArray(32) { if (it % 2 == 0) 0xFF.toByte() else 0x7F }
        val colors = Gba4bppTileDecoder.decodePalette(white)!!
        assertEquals(0, colors[0])
        assertEquals(0xFFFFFFFF.toInt(), colors[1])
        assertEquals(0xFFFFFFFF.toInt(), colors[15])
        assertNull(Gba4bppTileDecoder.decodePalette(ByteArray(31)))
        assertNull(Gba4bppTileDecoder.decodePalette(white, 1))
        assertNull(Gba4bppTileDecoder.decodePalette(white, -1))
    }

    @Test
    fun lowNibbleIsTheLeftPixelAndTilesRunRowByRow() {
        val sheet = ByteArray(1024)
        sheet[0] = 0x21 // tile 0, row 0
        sheet[4] = 0x03 // tile 0, row 1
        sheet[32] = 0x04 // tile 1
        sheet[4 * 32] = 0x05 // tile 4: second tile row
        sheet[511] = 0x60 // last pixel of frame 0
        sheet[512] = 0x07 // first pixel of frame 1
        val frame0 = Gba4bppTileDecoder.decodeIconFrame(sheet, palette, frame = 0)!!
        val expected0 = IntArray(1024)
        expected0[0] = palette[1]
        expected0[1] = palette[2]
        expected0[32] = palette[3]
        expected0[8] = palette[4]
        expected0[8 * 32] = palette[5]
        expected0[1023] = palette[6]
        assertArrayEquals(expected0, frame0)

        val expected1 = IntArray(1024)
        expected1[0] = palette[7]
        assertArrayEquals(expected1, Gba4bppTileDecoder.decodeIconFrame(sheet, palette, frame = 1))
    }

    @Test
    fun rejectsTruncatedSheetsAndBadArguments() {
        assertNotNull(Gba4bppTileDecoder.decodeIconFrame(ByteArray(512), palette))
        assertNull(Gba4bppTileDecoder.decodeIconFrame(ByteArray(511), palette))
        assertNull(Gba4bppTileDecoder.decodeIconFrame(ByteArray(1023), palette, frame = 1))
        assertNull(Gba4bppTileDecoder.decodeIconFrame(ByteArray(2048), palette, frame = 2))
        assertNull(Gba4bppTileDecoder.decodeIconFrame(ByteArray(512), IntArray(15)))
        assertNull(Gba4bppTileDecoder.decodeIconFrame(ByteArray(512), palette, offset = -1))
        assertNull(Gba4bppTileDecoder.decodeIconFrame(ByteArray(512), palette, offset = Int.MAX_VALUE))
    }
}
