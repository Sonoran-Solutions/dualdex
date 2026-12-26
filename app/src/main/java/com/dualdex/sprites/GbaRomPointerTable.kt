package com.dualdex.sprites

/**
 * Bounds-checked reads of a GBA cartridge image by GBA address.
 *
 * Every read is validated against the real ROM length before a byte is fetched, so a corrupt or
 * relocated table yields null, never another part of the ROM. [readAt] receives a file offset and
 * a length that are already inside the ROM.
 */
class GbaRomPointerTable private constructor(
    romLength: Long,
    private val readAt: (offset: Long, length: Int) -> ByteArray?
) {
    private val romLength = romLength.coerceIn(0L, MAX_ROM_BYTES)

    /** File offset of [address], or null unless all [length] bytes lie in the ROM and are aligned. */
    fun offsetOf(address: Long, length: Long, alignment: Int = 4): Long? {
        if (length <= 0L || address !in ROM_BASE..ROM_LAST) return null
        val offset = address - ROM_BASE
        if (offset % alignment != 0L || length > romLength || offset > romLength - length) return null
        return offset
    }

    fun read(address: Long, length: Int, alignment: Int = 4): ByteArray? {
        val offset = offsetOf(address, length.toLong(), alignment) ?: return null
        return readAt(offset, length)?.takeIf { it.size == length }
    }

    fun readByte(address: Long): Int? = read(address, 1, alignment = 1)?.let { it[0].toInt() and 0xFF }

    /** Reads the aligned pointer stored at [address]; null unless it is itself an aligned ROM pointer. */
    fun readPointer(address: Long): Long? {
        val raw = read(address, 4) ?: return null
        val target = (0..3).fold(0L) { acc, i -> acc or ((raw[i].toLong() and 0xFF) shl (8 * i)) }
        return target.takeIf { offsetOf(it, 1L) != null }
    }

    /** Bytes available from [address] to the end of the ROM, or 0 when it is not a ROM address. */
    fun remaining(address: Long): Long =
        offsetOf(address, 1L, alignment = 1)?.let { romLength - it } ?: 0L

    companion object {
        const val ROM_BASE = 0x08000000L
        const val ROM_LAST = 0x09FFFFFFL
        const val MAX_ROM_BYTES = ROM_LAST - ROM_BASE + 1

        fun of(rom: ByteArray): GbaRomPointerTable =
            GbaRomPointerTable(rom.size.toLong()) { offset, length ->
                rom.copyOfRange(offset.toInt(), offset.toInt() + length)
            }

        /** Reads through [readAt], whose bytes must already be trusted; see [VerifiedRomFile]. */
        internal fun of(romLength: Long, readAt: (offset: Long, length: Int) -> ByteArray?): GbaRomPointerTable =
            GbaRomPointerTable(romLength, readAt)
    }
}
