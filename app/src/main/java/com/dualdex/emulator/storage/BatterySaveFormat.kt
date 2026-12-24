package com.dualdex.emulator.storage

/**
 * The `.sav` sizes a cartridge reads and the one it writes, from the core's battery RAM and RTC
 * sizes. Mirrors `libretro_rtc_classify_save_size()`: an MBC3 clock cartridge reads plain SRAM,
 * SRAM + 44 (VBA) and SRAM + 48 (mGBA), but always writes the last. Without an RTC only the plain
 * SRAM size is valid.
 *
 * SRAM and clock are only ever stored together, as one `.sav`. Anything that keeps them apart (a save
 * archive) converts with [split] and [join].
 */
data class BatterySaveFormat(val sramBytes: Long, val rtcBytes: Long) {
    /** Size of the file the core writes. */
    val canonicalBytes: Long get() = sramBytes + rtcBytes

    /** Every size the core loads. */
    val acceptedBytes: Set<Long> =
        setOf(0L, VBA_RTC_FOOTER_BYTES, MGBA_RTC_FOOTER_BYTES, rtcBytes)
            .filter { it <= rtcBytes }
            .map { sramBytes + it }
            .toSet()

    /** [save] as its SRAM and its clock (null when it has none), or null when the core would not load it. */
    fun split(save: ByteArray): Pair<ByteArray, ByteArray?>? {
        if (save.size.toLong() !in acceptedBytes) return null
        val sram = sramBytes.toInt()
        return save.copyOf(sram) to save.copyOfRange(sram, save.size).takeIf { it.isNotEmpty() }
    }

    /**
     * The `.sav` made of [sram] and [rtc], or null when the core would not load it. Without [rtc],
     * [sram] may already end with its clock.
     */
    fun join(sram: ByteArray, rtc: ByteArray?): ByteArray? {
        if (rtc != null && (rtc.isEmpty() || sram.size.toLong() != sramBytes)) return null
        val save = if (rtc != null) sram + rtc else sram
        return save.takeIf { it.size.toLong() in acceptedBytes }
    }

    companion object {
        const val VBA_RTC_FOOTER_BYTES = 44L
        const val MGBA_RTC_FOOTER_BYTES = 48L

        /** Null when the core reports no battery RAM. */
        fun of(sramBytes: Long, rtcBytes: Long): BatterySaveFormat? =
            if (sramBytes > 0L) BatterySaveFormat(sramBytes, rtcBytes.coerceAtLeast(0L)) else null
    }
}
