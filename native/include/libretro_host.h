#ifndef DUALDEX_LIBRETRO_HOST_H
#define DUALDEX_LIBRETRO_HOST_H

#include <stdbool.h>
#include <stdint.h>
#include <stddef.h>

#include "gba_memory_map.h"

struct RaBridge;
struct retro_memory_map;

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

// ---------------------------------------------------------------------------
// System / core identity and memory capabilities
//
// Every GBA-specific memory path (EWRAM pointer, GBA address reads, the 256 KiB mGBA EWRAM size
// workaround) is gated on these so a GB/GBC/NDS/unknown session fails closed instead of
// reading a non-GBA RAM block with GBA offsets.
// ---------------------------------------------------------------------------

typedef enum {
    DUALDEX_SYSTEM_UNKNOWN = 0,
    DUALDEX_SYSTEM_GBA = 1,
    DUALDEX_SYSTEM_GB = 2,
    DUALDEX_SYSTEM_GBC = 3,
    DUALDEX_SYSTEM_NDS = 4
} DualDexSystemId;

typedef enum {
    DUALDEX_CORE_UNKNOWN = 0,
    DUALDEX_CORE_MGBA = 1,
    DUALDEX_CORE_OTHER = 2,
    DUALDEX_CORE_MELONDSDS = 3
} DualDexCoreId;

/** GBA EWRAM size mGBA really backs RETRO_MEMORY_SYSTEM_RAM with in GBA mode. */
#define DUALDEX_MGBA_GBA_EWRAM_BYTES 0x40000u

/** DS main RAM, [0x02000000, 0x02400000). It overlaps the start of GBA EWRAM, which is 256 KiB. */
#define DUALDEX_NDS_MAIN_RAM_BASE  0x02000000u
#define DUALDEX_NDS_MAIN_RAM_BYTES 0x00400000u
#define DUALDEX_NDS_MAIN_RAM_END   (DUALDEX_NDS_MAIN_RAM_BASE + DUALDEX_NDS_MAIN_RAM_BYTES)

typedef struct {
    DualDexSystemId system_id;
    DualDexCoreId   core_id;
    bool   supports_gba_ewram_direct;  // RETRO_MEMORY_SYSTEM_RAM is GBA EWRAM
    bool   supports_gba_address_map;   // libretro_host_read_gba_address() is meaningful
    bool   supports_gb_wram_banks;     // GB/GBC banked WRAM semantics apply
    bool   supports_nds_main_ram;      // libretro_host_read_nds_main_ram() is meaningful
    size_t expected_system_ram_bytes;  // 0x40000 GBA, 0x2000 GB, 0x8000 GBC, 0x400000 NDS, 0 unknown
    bool   apply_mgba_gba_ewram_size_workaround; // only GBA + mGBA
} DualDexMemoryCapabilities;

/** System from a ROM path's extension (.gba/.gb/.gbc/.nds, case-insensitive); UNKNOWN otherwise. */
DualDexSystemId libretro_host_detect_system_from_path(const char* rom_file_path);

/**
 * MGBA when the name/path contains "mgba", MELONDSDS for "melonDS DS" or "melondsds" (both
 * case-insensitive), OTHER for any other name, UNKNOWN for NULL/empty.
 */
DualDexCoreId libretro_host_detect_core_from_name(const char* core_name_or_path);

/** System of the loaded ROM (UNKNOWN when nothing is loaded). */
DualDexSystemId libretro_host_get_active_system(void);

/** Override the active system (explicit callers and host tests). */
void libretro_host_set_active_system(DualDexSystemId system_id);

/** Core detected by libretro_host_init() (UNKNOWN when no core is loaded). */
DualDexCoreId libretro_host_get_active_core(void);

/** Override the active core (host tests). */
void libretro_host_set_active_core(DualDexCoreId core_id);

DualDexMemoryCapabilities libretro_host_get_memory_capabilities_for(DualDexSystemId system_id, DualDexCoreId core_id);
DualDexMemoryCapabilities libretro_host_get_memory_capabilities(void);

/**
 * Size of the EWRAM block that may be dereferenced through @p raw_ptr.
 *
 * Returns 0 (refuse) unless @p system_id is GBA and @p raw_ptr is non-NULL. mGBA reports the GB
 * WRAM size for RETRO_MEMORY_SYSTEM_RAM whatever it emulates, and @p system_id is only the
 * frontend's (file name) opinion, so for GBA + mGBA the 0x40000 floor applies only when
 * @p mapped_ewram, the backing of the full 256 KiB at 0x02000000 in the core's own memory map
 * (NULL when it published none), is that same block; otherwise the read is refused. Any other GBA
 * core's @p reported_size is returned unchanged.
 */
size_t libretro_host_effective_ewram_size(DualDexSystemId system_id, DualDexCoreId core_id,
                                          const void* raw_ptr, size_t reported_size,
                                          const void* mapped_ewram);

/**
 * The active system when the running core's own evidence agrees with it, else UNKNOWN. The core
 * picks its hardware from the ROM contents, so a Game Boy ROM named `.bin` is active as GBA but
 * never confirmed. Evidence is the published memory map, or, before the core publishes one (mGBA
 * does on its first frame or serialize call), the native geometry reported at load. NDS needs all
 * 4 MiB of main RAM: in the published map, or, from a core that published none, as
 * RETRO_MEMORY_SYSTEM_RAM. A map that covers those 4 MiB in turn never confirms GBA.
 */
DualDexSystemId libretro_host_get_confirmed_system(void);

/**
 * Make the core at @p core_lib_path the running one. A core already loaded from that path is kept;
 * any other is first unloaded with libretro_host_unload_core(). On failure no core is loaded. The
 * system and save directories have to be set before this call: melonDS DS reads them during it.
 */
bool libretro_host_load_core(const char* core_lib_path);

/** Same as libretro_host_load_core(). */
bool libretro_host_init(const char* core_lib_path);

/**
 * Unload the game and the core library. Nothing of the core survives: its memory map, last frame,
 * options, timing, pixel format and function pointers are all reset, as is the input state. The
 * system and save directories are kept for the next core.
 */
void libretro_host_unload_core(void);

/**
 * Load a ROM file into the emulator core. The system comes from the file extension
 * (see libretro_host_detect_system_from_path()).
 */
bool libretro_host_load_rom(const char* rom_file_path);

/**
 * Load a ROM whose system the frontend already decided. The system is made active before
 * retro_load_game, and GB/GBC loads first apply the mGBA defaults for that hardware
 * (mgba_sgb_borders = OFF, mgba_gb_model = Game Boy / Game Boy Color). UNKNOWN falls back to
 * extension detection. An out-of-range value, or a system the loaded core does not emulate (NDS on
 * mGBA, anything else on melonDS DS), is refused before the current game is unloaded. NDS goes
 * through libretro_host_load_game_path().
 */
bool libretro_host_load_rom_for_system(const char* rom_file_path, DualDexSystemId system_id);

/** Largest file libretro_host_load_game_path() accepts, the largest DS card (512 MiB). */
#define DUALDEX_MAX_GAME_PATH_BYTES (512 * 1024 * 1024)

/**
 * Load a large ROM by mapping the file read-only, so its bytes are never copied into a host buffer.
 * @p rom_file_path must be absolute, have no ".." component, and name a regular file (not a symlink)
 * of 1 byte to DUALDEX_MAX_GAME_PATH_BYTES. Anything else is refused before the current game is
 * unloaded. @p system_id is treated as in libretro_host_load_rom_for_system(), and NDS loads first
 * apply libretro_host_apply_nds_default_options(). A core that sets need_fullpath gets the checked path
 * and no data instead of the mapping.
 */
bool libretro_host_load_game_path(const char* rom_file_path, DualDexSystemId system_id);

/**
 * Unload currently loaded ROM from core. Its last video frame is withdrawn with it and every button is
 * released. melonDS DS keeps the battery of an unloaded game, so the next load reinitializes that core.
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

/**
 * Starts loading the achievement set of the running game. rcheevos permanently disables every
 * achievement whose memory it cannot read when the set arrives, which can be before the first frame,
 * so the core is first made to publish its memory map.
 */
void libretro_host_ra_load_game(const char* md5, uint32_t console_id);
void libretro_host_set_ra_hardcore_protected(bool protected_session);
bool libretro_host_is_ra_hardcore_protected(void);

/**
 * Get pointer to the most recent video frame buffer.
 */
bool libretro_host_get_video_frame(EmulatorVideoFrame* out_frame);

/**
 * Byte capacity of the host framebuffer that core frames are copied into. The largest frame is both DS
 * screens at 4x, 1024 x 1536 XRGB8888 (6 MiB). Mirrored by CoreVideoGeometry.MAX_FRAME_BYTES.
 */
#define DUALDEX_VIDEO_FRAME_CAPACITY_BYTES (8u * 1024u * 1024u)

/**
 * Overflow-safe geometry check for a frame of @p width x @p height in @p pixel_format
 * (0 = 0RGB1555, 1 = XRGB8888, 2 = RGB565) whose source rows are @p pitch bytes apart, packed
 * into @p buffer_capacity bytes.
 *
 * Rejects zero dimensions, unknown formats, `pitch < width * bpp`, and any packed size
 * (`width * bpp * height`) that overflows or exceeds @p buffer_capacity. On success stores the
 * packed row size and total size; on failure stores 0 to both (when non-NULL).
 */
bool libretro_host_validate_video_frame(unsigned int width, unsigned int height, size_t pitch,
                                        int pixel_format, size_t buffer_capacity,
                                        size_t* out_row_bytes, size_t* out_total_bytes);

/**
 * Copy one core frame into the host framebuffer and publish its metadata (what the libretro
 * video callback does). A frame that fails libretro_host_validate_video_frame() against
 * DUALDEX_VIDEO_FRAME_CAPACITY_BYTES is rejected whole: nothing is copied and the previously
 * published frame and metadata stay intact. A NULL @p data (libretro frame dupe) is a no-op.
 *
 * @return true only when the frame was copied and published.
 */
bool libretro_host_ingest_video_frame(const void* data, unsigned int width, unsigned int height,
                                      size_t pitch, int pixel_format);

/**
 * Retrieve pending 16-bit PCM audio samples from the core audio buffer.
 * @return Number of samples read (samples = frames * 2 for stereo).
 */
size_t libretro_host_get_audio_samples(int16_t* out_buffer, size_t max_samples);

/**
 * Set the current controller button state bitmask.
 */
void libretro_host_set_input_buttons(uint32_t button_mask);

// ---------------------------------------------------------------------------
// Nintendo DS input. Safe from any thread; only an NDS session reports any of it to its core.
// Unloading the ROM or the core resets all three, and the buttons above.
// ---------------------------------------------------------------------------

/** Largest pointer coordinate; the libretro pointer spans [-DUALDEX_POINTER_MAX, DUALDEX_POINTER_MAX]. */
#define DUALDEX_POINTER_MAX 0x7fff

/**
 * Touch position (RETRO_DEVICE_POINTER, index 0). The coordinates span the whole video frame, both
 * screens, so with the stacked layout the touch screen is y >= 0. -0x8000 is clamped to -0x7fff. A
 * press released again before any frame ran is still reported for one frame.
 */
void libretro_host_set_pointer(int16_t x, int16_t y, bool pressed);

/** Blow into the microphone for as long as this is on (RETRO_DEVICE_ID_JOYPAD_L3). */
void libretro_host_set_mic_active(bool active);

/**
 * Close or open the lid. Cores only offer a toggle key, so the host presses it for one frame whenever
 * the lid has to change: L2+Y on melonDS DS (the game sees that frame's Y press), R3 on other cores.
 * Resetting the console opens the lid.
 */
void libretro_host_set_lid_closed(bool closed);
bool libretro_host_is_lid_closed(void);

/**
 * Get a direct pointer to the 256 KB EWRAM memory block for zero-copy Pokemon parsing.
 * NULL until the core itself confirms a GBA session (see libretro_host_get_confirmed_system()).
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
    DualDexAddressSpaceKind address_space; // inferred semantics of the guest window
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
 * Fails closed while a non-GBA game is loaded (see libretro_host_get_active_system()).
 *
 * @return true only when the whole request was satisfied from a single mapped region.
 */
bool libretro_host_read_gba_address(uint32_t address, void* out, size_t length);

/** Linear addresses of CGB WRAM banks 2..7 (0x1000 bytes each) in mGBA's published map. */
#define DUALDEX_CGB_WRAM_BANK2_BASE 0x10000u
#define DUALDEX_CGB_WRAM_BANKS_END  0x16000u

/**
 * Read @p length bytes of physical GB/GBC work RAM through the core-published map:
 *   0x0C000..0x0CFFF  WRAM bank 0
 *   0x0D000..0x0DFFF  physical WRAM bank 1, never whichever bank SVBK currently selects
 *   0x10000..0x15FFF  CGB WRAM banks 2..7 (GBC sessions only)
 *
 * Fails closed (false, @p out untouched) unless a GB/GBC session is active, for any other
 * address, for a read that crosses a 0x1000 bank boundary, for an unmapped bank, and when the
 * only region covering the address is a CPU-switched window.
 */
bool libretro_host_read_gb_wram(uint32_t address, void* out, size_t length);

/**
 * Read any address the GB/GBC core mapped (WRAM as above, plus HRAM, cartridge RAM, I/O, ...).
 * Echo RAM (0xE000..0xFDFF) is only readable if the core maps it. Fails closed for unmapped
 * addresses and for every non-GB/GBC session.
 */
bool libretro_host_read_gb_address(uint32_t address, void* out, size_t length);

/**
 * Read @p len bytes of DS main RAM at @p addr, which must lie with the whole read inside
 * [DUALDEX_NDS_MAIN_RAM_BASE, DUALDEX_NDS_MAIN_RAM_END); mirrors are not translated. Fails closed
 * (false, @p out untouched) unless libretro_host_get_confirmed_system() is NDS.
 */
bool libretro_host_read_nds_main_ram(uint32_t addr, uint8_t* out, size_t len);

/**
 * Classify one published descriptor for @p system_id from its geometry. GBA regions are FIXED;
 * GB/GBC banked windows are SWITCHED_WINDOW unless a non-zero backing offset (or an address
 * beyond the 16-bit bus) pins a specific PHYSICAL_BANK; NDS/unknown stay UNKNOWN.
 */
DualDexAddressSpaceKind libretro_host_infer_address_space(DualDexSystemId system_id, uint64_t start,
                                                          uint64_t offset);

/**
 * Copy a core-published memory map into @p out (cleared first), tagging each region for
 * @p system_id. Unmappable descriptors (NULL ptr or zero len) are skipped as the libretro spec
 * allows. A mappable descriptor that cannot be stored (more than DUALDEX_GBA_REGION_CAPACITY
 * mappable descriptors, or start/len/offset beyond 32 bits) fails closed: @p out is left empty
 * and false is returned, so a partial map is never produced. A NULL @p mmap yields an empty
 * table and false.
 */
bool libretro_host_capture_memory_map_table(const struct retro_memory_map* mmap,
                                            DualDexSystemId system_id,
                                            DualDexGbaRegionTable* out);

/**
 * Capture @p mmap for the active system and publish it as the host's region table (what
 * RETRO_ENVIRONMENT_SET_MEMORY_MAPS does). On failure the published table is cleared.
 */
bool libretro_host_capture_memory_map(const struct retro_memory_map* mmap);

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
 * Get active core cartridge battery save RAM size in bytes, without any RTC block.
 */
size_t libretro_host_get_save_ram_size(void);

/**
 * Size in bytes of the cartridge's RTC block (48 for MBC3 RTC carts on mGBA), 0 without one.
 * libretro_host_flush_save_ram() writes save RAM followed by this block.
 */
size_t libretro_host_get_rtc_size(void);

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
 *
 * Fails closed (false, nothing copied, outputs untouched) when no frame is published or the
 * full frame (`pitch * height`) does not fit in @p dst_capacity; frames are never truncated.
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
 * Fixed melonDS DS options: DS mode with built-in system files and direct boot, one stacked
 * 256x384 layout without a gap, software renderer, touch input, "blow" microphone on hold, no
 * network, no JIT. Applied when that core loads and again before every NDS game.
 */
void libretro_host_apply_nds_default_options(void);

/**
 * libretro_host_unload_core() plus clearing the system and save directories.
 */
void libretro_host_cleanup(void);

#ifdef __cplusplus
}
#endif

#endif // DUALDEX_LIBRETRO_HOST_H
