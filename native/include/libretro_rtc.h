#ifndef DUALDEX_LIBRETRO_RTC_H
#define DUALDEX_LIBRETRO_RTC_H

/*
 * Battery-save (.sav) classification, pre-run load and crash-safe flush for libretro cores that
 * expose RETRO_MEMORY_SAVE_RAM plus an optional RETRO_MEMORY_RTC block (MBC3 RTC carts: Pokemon
 * Gold/Silver/Crystal).
 *
 * mGBA exposes 48 bytes of RTC state (struct GBMBCRTCSaveBuffer) immediately after SRAM and only
 * parses both on the first retro_run (_doDeferredSetup), so callers must load before that run.
 * Files in the wild are pure SRAM, SRAM + 44-byte RTC (VBA/BGB, 32-bit timestamp) or SRAM + 48-byte
 * RTC (mGBA/Gambatte, 64-bit timestamp). Anything else is UNKNOWN and handled fail-closed: the
 * live buffers and the original file are never modified, and a byte-identical backup is kept.
 */

#include <stdbool.h>
#include <stddef.h>

#ifdef __cplusplus
extern "C" {
#endif

#define LIBRETRO_RTC_FOOTER_VBA_BYTES 44u
#define LIBRETRO_RTC_FOOTER_MGBA_BYTES 48u

typedef enum {
    LIBRETRO_SAVE_CLASS_UNKNOWN = 0,
    LIBRETRO_SAVE_CLASS_PURE_SRAM,
    LIBRETRO_SAVE_CLASS_SRAM_PLUS_RTC_44,
    LIBRETRO_SAVE_CLASS_SRAM_PLUS_RTC_48,
    LIBRETRO_SAVE_CLASS_SRAM_PLUS_RTC_EXACT
} LibretroSaveClassification;

/*
 * Classify a save file length against the core's SRAM and RTC sizes. sram_size == 0 is always
 * UNKNOWN. With rtc_size == 0 only file_size == sram_size is accepted.
 */
LibretroSaveClassification libretro_rtc_classify_save_size(size_t file_size, size_t sram_size, size_t rtc_size);

/* Number of RTC footer bytes a classification carries for the given sizes (0 for PURE/UNKNOWN). */
size_t libretro_rtc_footer_bytes(LibretroSaveClassification cls, size_t rtc_size);

/*
 * Copy save_path, untouched, to the first free "<save_path>.bak", "<save_path>.bak.1", ... via a
 * fsynced temp file. An existing backup is never overwritten; if one is already byte-identical it
 * is reused. On success writes the backup path to out_backup_path (if non-NULL and it fits).
 */
bool libretro_rtc_preserve_backup(const char* save_path, char* out_backup_path, size_t out_backup_cap);

/*
 * Load save_path into the core buffers. rtc_ptr may be NULL / rtc_size 0 for carts without RTC;
 * the SRAM and RTC ranges must not overlap (contiguous mGBA layout is fine).
 * - UNKNOWN: backs up the original, leaves buffers and file untouched, returns false.
 * - PURE_SRAM: copies SRAM and zeroes the RTC buffer.
 * - SRAM+RTC: copies SRAM, zeroes the RTC buffer, then copies the footer into it (44-byte footers
 *   leave the trailing bytes zero).
 * A missing/unreadable file or short read returns false without touching the buffers.
 * *out_class (if non-NULL) receives the classification (UNKNOWN when the file cannot be sized).
 */
bool libretro_rtc_load_save_file(const char* save_path, void* sram_ptr, size_t sram_size,
                                 void* rtc_ptr, size_t rtc_size, LibretroSaveClassification* out_class);

/*
 * Atomically replace save_path with SRAM (+ RTC when rtc_ptr && rtc_size > 0) using a sibling temp
 * file, checked write/flush/fsync/close, rename, and a best-effort parent directory fsync. An
 * existing file of UNKNOWN size is backed up first; if that backup fails nothing is written.
 */
bool libretro_rtc_flush_save_file(const char* save_path, const void* sram_ptr, size_t sram_size,
                                  const void* rtc_ptr, size_t rtc_size);

#ifdef __cplusplus
}
#endif

#endif /* DUALDEX_LIBRETRO_RTC_H */
