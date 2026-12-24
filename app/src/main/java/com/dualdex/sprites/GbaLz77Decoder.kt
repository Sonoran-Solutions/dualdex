package com.dualdex.sprites

/**
 * Clean-room GBA BIOS LZ77 (`0x10`, SWI `0x11` / `0x12`) decompressor.
 *
 * Strictly bounds-checks every header field, input byte, and back-reference displacement,
 * returning `null` on malformed, truncated, or oversized streams without throwing.
 */
object GbaLz77Decoder {
    const val MAGIC_LZ77: Int = 0x10
    const val DEFAULT_MAX_OUTPUT_BYTES: Int = 65536

    /** A decoded stream: its output and how many input bytes, header included, it occupied. */
    class Decompressed(val bytes: ByteArray, val consumedInputBytes: Int)

    /** Output size declared by the header at [offset], or `null` if the header or size is invalid. */
    fun decompressedSize(
        rom: ByteArray,
        offset: Int = 0,
        maxOutputBytes: Int = DEFAULT_MAX_OUTPUT_BYTES
    ): Int? {
        if (offset < 0 || rom.size - offset < 4) return null
        if ((rom[offset].toInt() and 0xFF) != MAGIC_LZ77) return null
        val size =
            (rom[offset + 1].toInt() and 0xFF) or
                ((rom[offset + 2].toInt() and 0xFF) shl 8) or
                ((rom[offset + 3].toInt() and 0xFF) shl 16)
        return size.takeIf { it in 1..maxOutputBytes }
    }

    /** The output of [decompressMeasured] alone. */
    fun decompress(
        rom: ByteArray,
        offset: Int = 0,
        maxOutputBytes: Int = DEFAULT_MAX_OUTPUT_BYTES
    ): ByteArray? = decompressMeasured(rom, offset, maxOutputBytes)?.bytes

    /**
     * Decompresses a GBA LZ77 (`0x10`) stream starting at [offset] in [rom].
     *
     * Returns `null` if [offset] is out of bounds, the magic byte is not `0x10`, the 24-bit
     * little-endian uncompressed length is `0` or exceeds [maxOutputBytes], any read overruns
     * [rom], or any back-reference has `disp > outPos` or writes past the declared output size.
     */
    fun decompressMeasured(
        rom: ByteArray,
        offset: Int = 0,
        maxOutputBytes: Int = DEFAULT_MAX_OUTPUT_BYTES
    ): Decompressed? {
        val uncompressedSize = decompressedSize(rom, offset, maxOutputBytes) ?: return null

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
        return Decompressed(out, inPos - offset)
    }
}
