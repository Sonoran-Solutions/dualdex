#ifndef DUALDEX_LIBRETRO_HOST_H
#define DUALDEX_LIBRETRO_HOST_H

#include <stdbool.h>
#include <stdint.h>
#include <stddef.h>

#include "gba_memory_map.h"

struct RaBridge;

#ifdef __cplusplus
extern "C" {
#endif

// Controller button bitmasks matching GBA + AYN Thor layout
#define DUALDEX_BTN_B         (1 << 0)
#define DUALDEX_BTN_Y         (1 << 1)
#define DUALDEX_BTN_SELECT    (1 << 2)
#define DUALDEX_BTN_START     (1 << 3)
#define DUALDEX_BTN_UP        (1 << 4)
#define DUALDEX_BTN_DOWN      (1 << 5)
#define DUALDEX_BTN_LEFT      (1 << 6)
#define DUALDEX_BTN_RIGHT     (1 << 7)
#define DUALDEX_BTN_A         (1 << 8)
#define DUALDEX_BTN_X         (1 << 9)
#define DUALDEX_BTN_L         (1 << 10)
#define DUALDEX_BTN_R         (1 << 11)
#define DUALDEX_BTN_L2        (1 << 12)
#define DUALDEX_BTN_R2        (1 << 13)

typedef struct {
    unsigned int width;
    unsigned int height;
    int          pixel_format; // 0=0RGB1555, 1=XRGB8888, 2=RGB565
    const void*  pixels;
    size_t       pitch;
} EmulatorVideoFrame;

typedef struct {
    bool   is_loaded;
    char   rom_title[17];
    double target_fps;
    double sample_rate;
} EmulatorCoreStatus;

/**
 * Initialize the Libretro host and load the core from shared library path (e.g. mgba_libretro.so).
 */
bool libretro_host_init(const char* core_lib_path);

/**
 * Load a ROM file into the emulator core.
 */
bool libretro_host_load_rom(const char* rom_file_path);

/**
 * Unload currently loaded ROM from core.
 */
bool libretro_host_unload_rom(void);

/**
 * Run a single frame of emulation (calls retro_run).
 */
void libretro_host_step_frame(void);

/* The coordinator lock serializes the RetroAchievements client with the core. */
struct RaBridge* libretro_host_ra_client(bool create);
void libretro_host_ra_logout(void);
void libretro_host_ra_set_hardcore(bool enabled);
void libretro_host_set_ra_hardcore_protected(bool protected_session);
bool libretro_host_is_ra_hardcore_protected(void);

/**
 * Get pointer to the most recent video frame buffer.
 */
bool libretro_host_get_video_frame(EmulatorVideoFrame* out_frame);

/**
 * Retrieve pending 16-bit PCM audio samples from the core audio buffer.
 * @return Number of samples read (samples = frames * 2 for stereo).
 */
size_t libretro_host_get_audio_samples(int16_t* out_buffer, size_t max_samples);

/**
 * Set the current controller button state bitmask.
 */
void libretro_host_set_input_buttons(uint32_t button_mask);

/**
 * Get a direct pointer to the 256 KB EWRAM memory block for zero-copy Pokemon parsing.
 */
uint8_t* libretro_host_get_ewram(size_t* out_size);

/**
 * Maximum number of libretro memory-map regions DualDex retains at once.
 *
 * mGBA publishes 11 descriptors for GBA (IWRAM, EWRAM, SRAM/Flash, 3x ROM mirrors,
 * BIOS, VRAM, palette RAM, OAM, mmapped I/O), so 16 leaves headroom without
 * allowing an unbounded core-controlled allocation.
 */
#define DUALDEX_GBA_MAX_MEMORY_REGIONS DUALDEX_GBA_REGION_CAPACITY

/** Captured metadata for one libretro memory-map region (no caller-owned pointers are kept). */
typedef struct {
    uint32_t start;       // first emulated address covered
    uint32_t len;         // region length in bytes
    uint32_t select;      // address bits that select this region
    uint32_t disconnect;  // address bits masked out before translation
    uint32_t offset;      // descriptor offset added after translation
    uint64_t flags;       // RETRO_MEMDESC_* flags
    bool     present;     // false for an unused slot
} DualDexGbaMemoryRegion;

/**
 * Read @p length bytes from an emulated GBA address through the region descriptors the core
 * published with RETRO_ENVIRONMENT_SET_MEMORY_MAPS.
 *
 * Understands at least 0x02000000.. (EWRAM) and 0x03000000.. (IWRAM). The read is
 * bounds-checked against the exact captured region, so a request that starts outside a mapped
 * region, that runs past the end of one, or that arrives before any map was captured fails
 * closed with false and leaves @p out untouched.
 *
 * @return true only when the whole request was satisfied from a single mapped region.
 */
bool libretro_host_read_gba_address(uint32_t address, void* out, size_t length);

/**
 * Number of memory-map regions currently captured (0 when no ROM is loaded or the core
 * published no map). Exposed for diagnostics and host tests.
 */
size_t libretro_host_get_gba_region_count(void);

/**
 * Copy captured region metadata at @p index. Returns false when @p index is out of range.
 */
bool libretro_host_get_gba_region(size_t index, DualDexGbaMemoryRegion* out_region);

/**
 * Drop every captured region. Called on ROM unload, core reset and cleanup so that stale
 * pointers can never outlive the core state they describe.
 */
void libretro_host_clear_memory_regions(void);

/**
 * Maximum state buffer size (16 MiB) accepted for in-memory rewind snapshots.
 */
#define DUALDEX_MAX_REWIND_STATE_BYTES (16u * 1024u * 1024u)

/**
 * Save state to file.
 */
bool libretro_host_save_state(const char* save_state_path);

/**
 * Load state from file.
 */
bool libretro_host_load_state(const char* save_state_path);

/**
 * Serialize the active core state directly into a caller-provided memory buffer.
 * Fails closed if no ROM is loaded, retro_serialize_size() is 0 or exceeds
 * DUALDEX_MAX_REWIND_STATE_BYTES, or @p capacity is insufficient.
 */
bool libretro_host_serialize_state_bytes(uint8_t* out_buf, size_t capacity, size_t* out_size);

/**
 * Restore the active core state from an in-memory snapshot buffer and clear stale audio.
 * Fails closed under RetroAchievements Hardcore protection or on size mismatch.
 */
bool libretro_host_unserialize_state_bytes(const uint8_t* data, size_t size);

/**
 * Load cartridge battery save RAM (SRAM / Flash 128KB) plus any RETRO_MEMORY_RTC footer from a
 * .sav file (pure SRAM, SRAM+44B or SRAM+48B RTC). Must run before the first frame: mGBA parses
 * SRAM and RTC on its first retro_run. Unrecognized sizes fail closed and are backed up to
 * "<save_path>.bak[.N]"; live buffers and the original file are left untouched.
 */
bool libretro_host_load_save_ram(const char* save_path);

/**
 * Atomically flush cartridge battery save RAM (+ RTC block when the core exposes one) to a .sav
 * file via temp file + fsync + rename. An existing unrecognized file is backed up first.
 */
bool libretro_host_flush_save_ram(const char* save_path);

/**
 * Get active core cartridge battery save RAM size in bytes.
 */
size_t libretro_host_get_save_ram_size(void);

/**
 * Get active core serialize state size in bytes.
 */
size_t libretro_host_get_save_state_size(void);

/**
 * Reset emulation core (soft reset).
 */
void libretro_host_reset(void);

/**
 * Get core target FPS (typically 59.7275).
 */
double libretro_host_get_target_fps(void);

/**
 * Get core audio sample rate in Hz (typically 32768 or 44100).
 */
double libretro_host_get_sample_rate(void);

/**
 * Thread-safe copy of the most recent video frame buffer and metadata into dst.
 */
bool libretro_host_copy_video_frame(void* dst, size_t dst_capacity, unsigned int* out_w, unsigned int* out_h, size_t* out_pitch, int* out_fmt);

/**
 * Flush/clear audio ring buffer to eliminate latency buildup.
 */
void libretro_host_clear_audio(void);

/**
 * Set target audio output sample rate for resampler (default: 48000 Hz).
 */
void libretro_host_set_target_audio_sample_rate(uint32_t rate);

/**
 * Get the target audio output sample rate.
 */
uint32_t libretro_host_get_output_sample_rate(void);

/**
 * Clear all active cheats in emulator core.
 */
void libretro_host_cheat_reset(void);

/**
 * Set or add a cheat code in the emulator core.
 * Supported formats: Action Replay (AR v3), GameShark, CodeBreaker.
 */
void libretro_host_cheat_set(unsigned index, bool enabled, const char* code);

/**
 * Set a frontend core-option override (e.g. "mgba_gb_model" = "Game Boy Color"). Overrides take
 * precedence over core defaults, survive core re-registration, and raise GET_VARIABLE_UPDATE.
 * Set before libretro_host_load_rom for options the core only reads at load time.
 */
bool libretro_host_set_core_option(const char* key, const char* value);

/** Directory reported for RETRO_ENVIRONMENT_GET_SYSTEM_DIRECTORY (NULL/"" = unset, query fails). */
bool libretro_host_set_system_directory(const char* dir_path);

/** Directory reported for RETRO_ENVIRONMENT_GET_SAVE_DIRECTORY (NULL/"" = unset, query fails). */
bool libretro_host_set_save_directory(const char* dir_path);

/**
 * Apply mGBA GB/GBC defaults: mgba_sgb_borders = "OFF" and mgba_gb_model = gb_model_value
 * (NULL/"" = "Autodetect"). See LIBRETRO_MGBA_GB_MODEL_* in libretro_core_options.h.
 */
void libretro_host_apply_gb_default_options(const char* gb_model_value);

/**
 * Unload ROM and core. Also resets core options and directories to their defaults.
 */
void libretro_host_cleanup(void);

#ifdef __cplusplus
}
#endif

#endif // DUALDEX_LIBRETRO_HOST_H
