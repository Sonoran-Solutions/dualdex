package com.dualdex.sprites

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GbaLz77DecoderTest {
    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    @Test
    fun decodesLiteralsAndBackReferences() {
        // Flags 0b00010000: three literals, then copy 3 bytes from 3 back.
        assertArrayEquals(
            "abcabc".toByteArray(),
            GbaLz77Decoder.decompress(bytes(0x10, 6, 0, 0, 0x10, 'a'.code, 'b'.code, 'c'.code, 0x00, 0x02))
        )
        val long = ByteArray(1000) { (it * 31).toByte() }
        assertArrayEquals(long, GbaLz77Decoder.decompress(SyntheticIconRom.literalLz77(long)))
    }

    @Test
    fun reportsExactlyTheInputBytesItUsed() {
        // Four header bytes, one flag byte, three literals, and one two-byte copy; the rest is not ours.
        val stream = bytes(0x10, 6, 0, 0, 0x10, 'a'.code, 'b'.code, 'c'.code, 0x00, 0x02)
        val decoded = GbaLz77Decoder.decompressMeasured(ByteArray(3) + stream + ByteArray(20), offset = 3)!!
        assertArrayEquals("abcabc".toByteArray(), decoded.bytes)
        assertEquals(stream.size, decoded.consumedInputBytes)
        assertEquals(4 + 1024 + 128, GbaLz77Decoder.decompressMeasured(SyntheticIconRom.literalLz77(ByteArray(1024)))!!.consumedInputBytes)
    }

    @Test
    fun overlappingBackReferenceRepeatsLikeRle() {
        // One literal, then copy 18 bytes from 1 back.
        assertArrayEquals(ByteArray(19) { 7 }, GbaLz77Decoder.decompress(bytes(0x10, 19, 0, 0, 0x40, 7, 0xF0, 0x00)))
    }

    @Test
    fun rejectsBadOrTruncatedHeader() {
        assertNull(GbaLz77Decoder.decompress(bytes(0x11, 1, 0, 0, 0, 1)))
        assertNull(GbaLz77Decoder.decompress(bytes(0x10, 1, 0)))
        assertNull(GbaLz77Decoder.decompress(bytes(0x10, 0, 0, 0, 0)))
    }

    @Test
    fun rejectsTruncatedStream() {
        val valid = bytes(0x10, 6, 0, 0, 0x10, 1, 2, 3, 0x00, 0x02)
        for (length in 0 until valid.size) {
            assertNull("prefix of $length bytes", GbaLz77Decoder.decompress(valid.copyOf(length)))
        }
    }

    @Test
    fun rejectsLookbackBeforeOutputAndOverrun() {
        assertNull("nothing written yet", GbaLz77Decoder.decompress(bytes(0x10, 3, 0, 0, 0x80, 0x00, 0x00)))
        assertNull("disp 2 with 1 byte out", GbaLz77Decoder.decompress(bytes(0x10, 4, 0, 0, 0x40, 9, 0x00, 0x01)))
        assertNull("copy past declared size", GbaLz77Decoder.decompress(bytes(0x10, 3, 0, 0, 0x40, 9, 0x00, 0x00)))
    }

    @Test
    fun refusesDecompressionBombs() {
        val cap = GbaLz77Decoder.DEFAULT_MAX_OUTPUT_BYTES
        assertEquals(64 * 1024, cap)
        // Smallest streams for a run of zeros: a literal, then 18-byte copies from 1 back.
        fun zeros(size: Int): ByteArray {
            var remaining = size - 1
            var out = bytes(0x10, size and 0xFF, (size shr 8) and 0xFF, size shr 16, 0x7F, 0)
            var slots = 7
            while (remaining > 0) {
                if (slots == 0) { out += 0xFF.toByte(); slots = 8 }
                val run = remaining.coerceIn(3, 18)
                out += bytes((run - 3) shl 4, 0)
                remaining -= run
                slots--
            }
            return out
        }
        // 1 + 18 * 3640 = 65521 fits under the cap; the next whole run past it does not.
        assertEquals(65521, GbaLz77Decoder.decompress(zeros(65521))?.size)
        assertNull(GbaLz77Decoder.decompress(zeros(65539)))
        assertNull(GbaLz77Decoder.decompress(bytes(0x10, 0xFF, 0xFF, 0xFF, 0x7F, 0, 0xF0, 0)))
    }
}
