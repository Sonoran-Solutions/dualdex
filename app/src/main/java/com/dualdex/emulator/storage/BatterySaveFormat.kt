package com.dualdex.emulator.storage

/**
 * The `.sav` sizes a cartridge reads and the one it writes, from the core's battery RAM and RTC
 * sizes. Mirrors `libretro_rtc_classify_save_size()`: an MBC3 clock cartridge reads plain SRAM,
 * SRAM + 44 (VBA) and SRAM + 48 (mGBA), but always writes the last. Without an RTC only the plain
 * SRAM size is valid.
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

    companion object {
        const val VBA_RTC_FOOTER_BYTES = 44L
        const val MGBA_RTC_FOOTER_BYTES = 48L

        /** Null when the core reports no battery RAM. */
        fun of(sramBytes: Long, rtcBytes: Long): BatterySaveFormat? =
            if (sramBytes > 0L) BatterySaveFormat(sramBytes, rtcBytes.coerceAtLeast(0L)) else null
    }
}
