#include "libretro_host.h"
#ifdef DUALDEX_WITH_RCHEEVOS
#include "ra_bridge.h"
#endif
#include "libretro.h"
#include "gba_memory_map.h"
#include "pokemon_reader.h"
#include "libretro_core_options.h"
#include "libretro_rtc.h"
#include <ctype.h>
#include <dlfcn.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <fcntl.h>
#include <pthread.h>
#include <stdatomic.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

// Core function pointers
static void (*p_retro_init)(void);
static void (*p_retro_deinit)(void);
static unsigned (*p_retro_api_version)(void);
static void (*p_retro_set_environment)(retro_environment_t);
static void (*p_retro_set_video_refresh)(retro_video_refresh_t);
static void (*p_retro_set_audio_sample)(retro_audio_sample_t);
static void (*p_retro_set_audio_sample_batch)(retro_audio_sample_batch_t);
static void (*p_retro_set_input_poll)(retro_input_poll_t);
static void (*p_retro_set_input_state)(retro_input_state_t);
static void (*p_retro_set_controller_port_device)(unsigned, unsigned);
static void (*p_retro_reset)(void);
static void (*p_retro_run)(void);
static size_t (*p_retro_serialize_size)(void);
static bool (*p_retro_serialize)(void*, size_t);
static bool (*p_retro_unserialize)(const void*, size_t);
static bool (*p_retro_load_game)(const struct retro_game_info*);
static void (*p_retro_unload_game)(void);
static void (*p_retro_get_system_info)(struct retro_system_info*);
static void (*p_retro_get_system_av_info)(struct retro_system_av_info*);
static void* (*p_retro_get_memory_data)(unsigned);
static size_t (*p_retro_get_memory_size)(unsigned);
static void (*p_retro_cheat_reset)(void);
static void (*p_retro_cheat_set)(unsigned, bool, const char*);

static void* g_core_handle = NULL;
static char g_core_path[LIBRETRO_CORE_OPTIONS_PATH_MAX];  // of g_core_handle, "" when none
static bool g_is_game_loaded = false;
static bool g_core_need_fullpath = false;  // retro_system_info::need_fullpath of g_core_handle
static bool g_core_saw_game = false;       // retro_load_game was called since the last retro_init
// System of the loaded ROM and identity of the loaded core. Every GBA-only memory path is gated
// on these; both read as UNKNOWN whenever nothing is loaded.
static _Atomic int g_active_system = DUALDEX_SYSTEM_UNKNOWN;
static _Atomic int g_active_core = DUALDEX_CORE_UNKNOWN;
static _Atomic bool g_ra_hardcore_protected = false;
// mGBA parses SRAM + RTC once, on the first retro_run or on the first serialize call, whichever
// comes first. Only touched by the core owner thread.
static bool g_core_has_stepped = false;
static bool g_core_setup_forced = false;
// Native geometry the core reported at load: which hardware it emulates, before it publishes a map.
static unsigned g_base_width = 0;
static unsigned g_base_height = 0;
#ifdef DUALDEX_WITH_RCHEEVOS
static RaBridge* g_ra;
#endif
static _Atomic uint32_t g_current_buttons = 0;
#define DEFAULT_PIXEL_FORMAT RETRO_PIXEL_FORMAT_RGB565
#define DEFAULT_TARGET_FPS 59.7275
#define DEFAULT_CORE_SAMPLE_RATE 32768.0
static enum retro_pixel_format g_pixel_format = DEFAULT_PIXEL_FORMAT;
static double g_target_fps = DEFAULT_TARGET_FPS;
static double g_audio_sample_rate = DEFAULT_CORE_SAMPLE_RATE;
static pthread_mutex_t g_timing_mutex = PTHREAD_MUTEX_INITIALIZER;

// Nintendo DS touch screen, microphone and lid. The atomics are what the frontend asked for, from
// any thread; the plain statics are what the running frame reports to the core and belong to the
// core owner thread (see latch_nds_input).
#define POINTER_PRESSED (UINT64_C(1) << 32)  // x in bits 0-15, y in bits 16-31
static _Atomic uint64_t g_pointer = 0;
static _Atomic uint64_t g_pointer_tap = 0;  // last press no frame has seen yet
static _Atomic bool g_mic_active = false;
static _Atomic bool g_lid_closed = false;
static uint64_t g_frame_pointer = 0;
static bool g_core_lid_closed = false;
static bool g_frame_lid_toggle = false;

// Frontend core options + system/save directories (RETRO_ENVIRONMENT_*VARIABLE*, *CORE_OPTIONS*,
// GET_*_DIRECTORY). Lazily initialized under the mutex so setters work before libretro_host_init.
static LibretroCoreOptionsStore g_core_options;
static bool g_core_options_ready = false;
static pthread_mutex_t g_core_options_mutex = PTHREAD_MUTEX_INITIALIZER;

static void core_options_apply_host_defaults_locked(void) {
    // Suppress mGBA's auto-SGB 256x224 border so GB frames stay 160x144.
    libretro_core_options_set_override(&g_core_options, LIBRETRO_MGBA_KEY_SGB_BORDERS, LIBRETRO_MGBA_SGB_BORDERS_OFF);
}

static LibretroCoreOptionsStore* core_options_locked(void) {
    if (!g_core_options_ready) {
        libretro_core_options_init(&g_core_options);
        core_options_apply_host_defaults_locked();
        g_core_options_ready = true;
    }
    return &g_core_options;
}

// Framebuffer storage: frames are stored packed (pitch == width * bpp). Anything that does not fit
// whole is rejected rather than truncated (see libretro_host_ingest_video_frame).
static uint8_t g_fb_storage[DUALDEX_VIDEO_FRAME_CAPACITY_BYTES];
static EmulatorVideoFrame g_current_frame = {0};
static pthread_mutex_t g_video_mutex = PTHREAD_MUTEX_INITIALIZER;

// ---------------------------------------------------------------------------
// System / core identity and memory capabilities
// ---------------------------------------------------------------------------

static bool ascii_equal_ci(const char* a, const char* b) {
    for (; *a && *b; a++, b++) {
        if (tolower((unsigned char)*a) != tolower((unsigned char)*b)) return false;
    }
    return *a == *b;
}

static bool ascii_contains_ci(const char* haystack, const char* needle) {
    size_t n = strlen(needle);
    for (const char* h = haystack; *h; h++) {
        size_t i = 0;
        while (i < n && h[i] && tolower((unsigned char)h[i]) == tolower((unsigned char)needle[i])) i++;
        if (i == n) return true;
    }
    return false;
}

DualDexSystemId libretro_host_detect_system_from_path(const char* rom_file_path) {
    if (!rom_file_path) return DUALDEX_SYSTEM_UNKNOWN;
    const char* name = rom_file_path;
    for (const char* c = rom_file_path; *c; c++) {
        if (*c == '/' || *c == '\\') name = c + 1;
    }
    const char* dot = strrchr(name, '.');
    if (!dot || dot == name) return DUALDEX_SYSTEM_UNKNOWN;
    const char* ext = dot + 1;
    if (ascii_equal_ci(ext, "gba")) return DUALDEX_SYSTEM_GBA;
    if (ascii_equal_ci(ext, "gb")) return DUALDEX_SYSTEM_GB;
    if (ascii_equal_ci(ext, "gbc")) return DUALDEX_SYSTEM_GBC;
    if (ascii_equal_ci(ext, "nds")) return DUALDEX_SYSTEM_NDS;
    return DUALDEX_SYSTEM_UNKNOWN;
}

DualDexCoreId libretro_host_detect_core_from_name(const char* core_name_or_path) {
    if (!core_name_or_path || !*core_name_or_path) return DUALDEX_CORE_UNKNOWN;
    if (ascii_contains_ci(core_name_or_path, "mgba")) return DUALDEX_CORE_MGBA;
    // "melonDS DS" / libmelondsds_libretro.so. The older "melonDS" core has other option names and
    // hotkeys, so it is not this one.
    if (ascii_contains_ci(core_name_or_path, "melonds ds") || ascii_contains_ci(core_name_or_path, "melondsds")) {
        return DUALDEX_CORE_MELONDSDS;
    }
    return DUALDEX_CORE_OTHER;
}

DualDexSystemId libretro_host_get_active_system(void) {
    return (DualDexSystemId)atomic_load_explicit(&g_active_system, memory_order_acquire);
}

void libretro_host_set_active_system(DualDexSystemId system_id) {
    atomic_store_explicit(&g_active_system, (int)system_id, memory_order_release);
}

DualDexCoreId libretro_host_get_active_core(void) {
    return (DualDexCoreId)atomic_load_explicit(&g_active_core, memory_order_acquire);
}

void libretro_host_set_active_core(DualDexCoreId core_id) {
    atomic_store_explicit(&g_active_core, (int)core_id, memory_order_release);
}

DualDexMemoryCapabilities libretro_host_get_memory_capabilities_for(DualDexSystemId system_id, DualDexCoreId core_id) {
    DualDexMemoryCapabilities caps;
    memset(&caps, 0, sizeof(caps));
    caps.system_id = system_id;
    caps.core_id = core_id;
    switch (system_id) {
        case DUALDEX_SYSTEM_GBA:
            caps.supports_gba_ewram_direct = true;
            caps.supports_gba_address_map = true;
            caps.expected_system_ram_bytes = DUALDEX_MGBA_GBA_EWRAM_BYTES;
            caps.apply_mgba_gba_ewram_size_workaround = (core_id == DUALDEX_CORE_MGBA);
            break;
        case DUALDEX_SYSTEM_GB:
            caps.supports_gb_wram_banks = true;
            caps.expected_system_ram_bytes = 0x2000;
            break;
        case DUALDEX_SYSTEM_GBC:
            caps.supports_gb_wram_banks = true;
            caps.expected_system_ram_bytes = 0x8000;
            break;
        case DUALDEX_SYSTEM_NDS:
            caps.supports_nds_main_ram = true;
            caps.expected_system_ram_bytes = DUALDEX_NDS_MAIN_RAM_BYTES;
            break;
        case DUALDEX_SYSTEM_UNKNOWN:
        default:
            caps.system_id = DUALDEX_SYSTEM_UNKNOWN;
            break;
    }
    return caps;
}

DualDexMemoryCapabilities libretro_host_get_memory_capabilities(void) {
    return libretro_host_get_memory_capabilities_for(libretro_host_get_active_system(),
                                                     libretro_host_get_active_core());
}

size_t libretro_host_effective_ewram_size(DualDexSystemId system_id, DualDexCoreId core_id,
                                          const void* raw_ptr, size_t reported_size,
                                          const void* mapped_ewram) {
    if (system_id != DUALDEX_SYSTEM_GBA || !raw_ptr) return 0;
    // mGBA's retro_get_memory_size(RETRO_MEMORY_SYSTEM_RAM) reports the GB working-RAM size
    // (32 KiB) even in GBA mode, while its pointer backs the full 256 KiB GBA EWRAM. The floor is
    // only true for that exact pairing: applied to a GB/GBC/NDS block or another core it would
    // license reads up to 8x past the real allocation. system_id comes from a file name, so mGBA
    // must itself map this very block as GBA EWRAM before the floor (or any access) is granted.
    DualDexMemoryCapabilities caps = libretro_host_get_memory_capabilities_for(system_id, core_id);
    if (!caps.apply_mgba_gba_ewram_size_workaround) return reported_size;
    if (mapped_ewram != raw_ptr) return 0;
    return reported_size < DUALDEX_MGBA_GBA_EWRAM_BYTES ? DUALDEX_MGBA_GBA_EWRAM_BYTES : reported_size;
}

// ---------------------------------------------------------------------------
// Emulated GBA memory-region map (RETRO_ENVIRONMENT_SET_MEMORY_MAPS)
//
// mGBA publishes its GBA address space through this environment command, including
// IWRAM (0x03000000) and EWRAM (0x02000000). DualDex previously ignored the command
// and reached EWRAM only through retro_get_memory_data(RETRO_MEMORY_SYSTEM_RAM), which
// cannot express IWRAM at all -- and the active SaveBlock1 pointer lives in IWRAM.
//
// The core hands us a *stack-local* descriptor array, so only the descriptor scalars and
// the region base pointers are copied; the caller-owned array is never retained.
// ---------------------------------------------------------------------------
static DualDexGbaRegionTable g_gba_memory_map;
static pthread_mutex_t g_memory_map_mutex = PTHREAD_MUTEX_INITIALIZER;

void libretro_host_clear_memory_regions(void) {
    pthread_mutex_lock(&g_memory_map_mutex);
    gba_memory_map_clear(&g_gba_memory_map);
    pthread_mutex_unlock(&g_memory_map_mutex);
}

DualDexAddressSpaceKind libretro_host_infer_address_space(DualDexSystemId system_id, uint64_t start,
                                                          uint64_t offset) {
    switch (system_id) {
        case DUALDEX_SYSTEM_GBA:
            // The GBA bus has no bank switching: EWRAM, IWRAM, I/O, VRAM, ROM and SRAM windows
            // always show the same backing bytes.
            return DUALDEX_ADDR_SPACE_FIXED;
        case DUALDEX_SYSTEM_GB:
        case DUALDEX_SYSTEM_GBC: {
            // Addresses beyond the 16-bit bus can only name a specific physical bank.
            if (start > 0xFFFFu) return DUALDEX_ADDR_SPACE_PHYSICAL_BANK;
            if (start >= 0xD000u && start < 0xE000u) {
                // WRAM bank window. A non-zero backing offset pins one physical bank of the
                // WRAM buffer (mGBA: start=0xD000, offset=0x1000 is bank 1); otherwise it is
                // the CGB-switchable window (DMG has only bank 1, so it is fixed there).
                if (offset != 0) return DUALDEX_ADDR_SPACE_PHYSICAL_BANK;
                return system_id == DUALDEX_SYSTEM_GBC ? DUALDEX_ADDR_SPACE_SWITCHED_WINDOW
                                                       : DUALDEX_ADDR_SPACE_FIXED;
            }
            // MBC-switched ROM bank and cartridge-RAM windows.
            if ((start >= 0x4000u && start < 0x8000u) || (start >= 0xA000u && start < 0xC000u)) {
                return DUALDEX_ADDR_SPACE_SWITCHED_WINDOW;
            }
            // VRAM is banked on CGB only.
            if (start >= 0x8000u && start < 0xA000u) {
                return system_id == DUALDEX_SYSTEM_GBC ? DUALDEX_ADDR_SPACE_SWITCHED_WINDOW
                                                       : DUALDEX_ADDR_SPACE_FIXED;
            }
            return DUALDEX_ADDR_SPACE_FIXED;
        }
        case DUALDEX_SYSTEM_NDS:
        case DUALDEX_SYSTEM_UNKNOWN:
        default:
            return DUALDEX_ADDR_SPACE_UNKNOWN;
    }
}

bool libretro_host_capture_memory_map_table(const struct retro_memory_map* mmap,
                                            DualDexSystemId system_id,
                                            DualDexGbaRegionTable* out) {
    if (!out) return false;
    gba_memory_map_clear(out);
    if (!mmap) return false;
    if (!mmap->descriptors) return true;  // an explicitly empty map

    for (unsigned i = 0; i < mmap->num_descriptors; i++) {
        const struct retro_memory_descriptor* d = &mmap->descriptors[i];
        // The libretro spec allows descriptors with no backing storage (unmapped/open bus);
        // they can never be read, so they are skipped without affecting the rest of the map.
        if (!d->ptr || d->len == 0) continue;

        // A mappable descriptor that cannot be represented exactly (or does not fit in the
        // table) fails the whole capture: a truncated map could silently drop or alias a
        // region a reader depends on.
        // Widen before comparing so 32-bit size_t builds don't trip -Werror=type-limits.
        bool ok = (uint64_t)d->start <= 0xFFFFFFFFu && (uint64_t)d->len <= 0xFFFFFFFFu &&
            (uint64_t)d->offset <= 0xFFFFFFFFu &&
            gba_memory_map_add_tagged(
                out,
                (const uint8_t*)d->ptr,
                (uint32_t)d->start,
                (uint32_t)d->len,
                (uint32_t)d->select,
                (uint32_t)d->disconnect,
                (uint32_t)d->offset,
                d->flags,
                libretro_host_infer_address_space(system_id, (uint64_t)d->start, (uint64_t)d->offset)
            );
        if (!ok) {
            gba_memory_map_clear(out);
            return false;
        }
    }
    return true;
}

bool libretro_host_capture_memory_map(const struct retro_memory_map* mmap) {
    // Only the descriptor scalars and the region base pointers are retained; the caller-owned
    // descriptor array is not kept. A failed capture (or a NULL map) publishes an empty table:
    // stale base pointers from an earlier core state must never survive, and a partial map is
    // never published.
    DualDexGbaRegionTable staged;
    bool ok = libretro_host_capture_memory_map_table(mmap, libretro_host_get_active_system(), &staged);
    if (!ok) {
        gba_memory_map_clear(&staged);
        if (mmap) {
            fprintf(stderr, "Rejected core memory map: unrepresentable descriptor or more than %d mappable regions\n",
                    DUALDEX_GBA_REGION_CAPACITY);
        }
    }

    pthread_mutex_lock(&g_memory_map_mutex);
    g_gba_memory_map = staged;
    pthread_mutex_unlock(&g_memory_map_mutex);
    return ok;
}

size_t libretro_host_get_gba_region_count(void) {
    pthread_mutex_lock(&g_memory_map_mutex);
    size_t n = gba_memory_map_count(&g_gba_memory_map);
    pthread_mutex_unlock(&g_memory_map_mutex);
    return n;
}

// Backing of the whole 4 MiB DS main RAM in the core's map. It starts at the GBA EWRAM address, but
// EWRAM is 256 KiB, so only a DS core can publish this. Caller holds g_memory_map_mutex.
static const uint8_t* mapped_nds_main_ram_locked(void) {
    return gba_memory_map_resolve(&g_gba_memory_map, DUALDEX_NDS_MAIN_RAM_BASE, DUALDEX_NDS_MAIN_RAM_BYTES, NULL);
}

// Backing of the whole 256 KiB GBA EWRAM in the core's map, NULL unless one region covers it. A
// region that also covers DS main RAM is not EWRAM.
static const uint8_t* mapped_gba_ewram(void) {
    pthread_mutex_lock(&g_memory_map_mutex);
    const uint8_t* base = mapped_nds_main_ram_locked() ? NULL
        : gba_memory_map_resolve(&g_gba_memory_map, DUALDEX_GBA_EWRAM_BASE, DUALDEX_GBA_EWRAM_SIZE, NULL);
    pthread_mutex_unlock(&g_memory_map_mutex);
    return base;
}

// The core's own RETRO_MEMORY_SYSTEM_RAM block when it is large enough to be DS main RAM. mGBA always
// reports 32 KiB, so its GBA or GB memory can never qualify.
static const uint8_t* system_ram_as_nds_main_ram(void) {
    if (!g_core_handle || !g_is_game_loaded || !p_retro_get_memory_data || !p_retro_get_memory_size) return NULL;
    return p_retro_get_memory_size(RETRO_MEMORY_SYSTEM_RAM) >= DUALDEX_NDS_MAIN_RAM_BYTES
        ? (const uint8_t*)p_retro_get_memory_data(RETRO_MEMORY_SYSTEM_RAM) : NULL;
}

// Copies from confirmed DS main RAM, or only confirms it when out is NULL. A published map is
// authoritative: system RAM counts only for a core that published none.
static bool access_nds_main_ram(size_t offset, void* out, size_t length) {
    if (libretro_host_get_active_system() != DUALDEX_SYSTEM_NDS) return false;
    const uint8_t* system_ram = system_ram_as_nds_main_ram();
    pthread_mutex_lock(&g_memory_map_mutex);
    const uint8_t* base = gba_memory_map_count(&g_gba_memory_map) > 0 ? mapped_nds_main_ram_locked() : system_ram;
    if (base && out) memcpy(out, base + offset, length);
    pthread_mutex_unlock(&g_memory_map_mutex);
    return base != NULL;
}

bool libretro_host_read_nds_main_ram(uint32_t addr, uint8_t* out, size_t len) {
    if (!out || len == 0 || addr < DUALDEX_NDS_MAIN_RAM_BASE || addr >= DUALDEX_NDS_MAIN_RAM_END) return false;
    if (len > DUALDEX_NDS_MAIN_RAM_END - addr) return false;
    return access_nds_main_ram(addr - DUALDEX_NDS_MAIN_RAM_BASE, out, len);
}

DualDexSystemId libretro_host_get_confirmed_system(void) {
    bool gba, gb;
    if (libretro_host_get_gba_region_count() > 0) {
        gba = mapped_gba_ewram() != NULL;
        pthread_mutex_lock(&g_memory_map_mutex);
        gb = !gba && gba_memory_map_resolve(&g_gba_memory_map, 0xC000u, 0x1000u, NULL) != NULL;
        pthread_mutex_unlock(&g_memory_map_mutex);
    } else {
        gba = g_base_width == 240 && g_base_height == 160;
        gb = (g_base_width == 160 && g_base_height == 144) ||
             (g_base_width == 256 && g_base_height == 224);  // with a Super Game Boy border
    }
    DualDexSystemId system = libretro_host_get_active_system();
    switch (system) {
        case DUALDEX_SYSTEM_GBA: return gba ? system : DUALDEX_SYSTEM_UNKNOWN;
        case DUALDEX_SYSTEM_GB:
        case DUALDEX_SYSTEM_GBC: return gb ? system : DUALDEX_SYSTEM_UNKNOWN;
        case DUALDEX_SYSTEM_NDS: return access_nds_main_ram(0, NULL, 0) ? system : DUALDEX_SYSTEM_UNKNOWN;
        default: return DUALDEX_SYSTEM_UNKNOWN;
    }
}

bool libretro_host_get_gba_region(size_t index, DualDexGbaMemoryRegion* out_region) {
    if (!out_region) return false;

    pthread_mutex_lock(&g_memory_map_mutex);
    DualDexGbaRegion region;
    bool ok = gba_memory_map_get(&g_gba_memory_map, index, &region);
    if (ok) {
        out_region->start = region.start;
        out_region->len = region.length;
        out_region->select = region.select;
        out_region->disconnect = region.disconnect;
        out_region->offset = region.offset;
        out_region->flags = region.flags;
        out_region->present = region.present;
        out_region->address_space = region.address_space;
    }
    pthread_mutex_unlock(&g_memory_map_mutex);
    return ok;
}

bool libretro_host_read_gba_address(uint32_t address, void* out, size_t length) {
    if (!out || length == 0) return false;
    // A loaded non-GBA game publishes its own (e.g. 16-bit GB) map; GBA addresses mean nothing
    // there, so fail closed rather than resolve them against a foreign table. The atomic active
    // system is the only gate: it is GBA only once a GBA load has been identified, so the
    // check is race-free and also fails closed while a load is in flight or no game is loaded.
    if (libretro_host_get_active_system() != DUALDEX_SYSTEM_GBA) return false;

    pthread_mutex_lock(&g_memory_map_mutex);
    bool ok = !mapped_nds_main_ram_locked() && gba_memory_map_read(&g_gba_memory_map, address, out, length);
    pthread_mutex_unlock(&g_memory_map_mutex);

    return ok;
}

static bool gb_session_active(void) {
    return libretro_host_get_memory_capabilities().supports_gb_wram_banks;
}

// Resolves only against regions that name stable backing bytes, so the CGB window at 0xD000 can
// never stand in for physical bank 1. Caller holds g_memory_map_mutex.
static bool read_unswitched_region_locked(uint32_t address, void* out, size_t length) {
    DualDexGbaRegionTable one;
    one.count = 1;
    for (size_t i = 0; gba_memory_map_get(&g_gba_memory_map, i, &one.regions[0]); i++) {
        DualDexAddressSpaceKind kind = one.regions[0].address_space;
        if (kind != DUALDEX_ADDR_SPACE_FIXED && kind != DUALDEX_ADDR_SPACE_PHYSICAL_BANK) continue;
        if (gba_memory_map_read(&one, address, out, length)) return true;
    }
    return false;
}

static bool is_gb_wram_address(uint32_t address) {
    return (address >= 0xC000u && address < 0xE000u) ||
           (address >= DUALDEX_CGB_WRAM_BANK2_BASE && address < DUALDEX_CGB_WRAM_BANKS_END);
}

bool libretro_host_read_gb_wram(uint32_t address, void* out, size_t length) {
    if (!out || length == 0 || !gb_session_active() || !is_gb_wram_address(address)) return false;
    if (address >= DUALDEX_CGB_WRAM_BANK2_BASE &&
        libretro_host_get_active_system() != DUALDEX_SYSTEM_GBC) return false;
    // Every bank is 0x1000 bytes and 0x1000-aligned in this address space.
    if (length > 0x1000u - (address & 0xFFFu)) return false;

    pthread_mutex_lock(&g_memory_map_mutex);
    bool ok = read_unswitched_region_locked(address, out, length);
    pthread_mutex_unlock(&g_memory_map_mutex);
    return ok;
}

bool libretro_host_read_gb_address(uint32_t address, void* out, size_t length) {
    if (!out || length == 0 || !gb_session_active()) return false;
    if (is_gb_wram_address(address)) return libretro_host_read_gb_wram(address, out, length);

    pthread_mutex_lock(&g_memory_map_mutex);
    bool ok = gba_memory_map_read(&g_gba_memory_map, address, out, length);
    pthread_mutex_unlock(&g_memory_map_mutex);
    return ok;
}

void libretro_host_set_ra_hardcore_protected(bool protected_session) {
    atomic_store_explicit(&g_ra_hardcore_protected, protected_session, memory_order_release);
}

bool libretro_host_is_ra_hardcore_protected(void) {
    if (atomic_load_explicit(&g_ra_hardcore_protected, memory_order_acquire)) return true;
#ifdef DUALDEX_WITH_RCHEEVOS
    return ra_bridge_is_active(g_ra) && ra_bridge_is_hardcore(g_ra);
#else
    return false;
#endif
}

#ifdef DUALDEX_WITH_RCHEEVOS
static size_t query_serialize_size(void);

static bool read_ra_memory(void* user, uint32_t address, uint8_t* out, size_t length) {
    (void)user;
    // Each reader refuses every session but its own system's.
    return libretro_host_read_gba_address(address, out, length) ||
           libretro_host_read_gb_address(address, out, length) ||
           libretro_host_read_nds_main_ram(address, out, length);
}

struct RaBridge* libretro_host_ra_client(bool create) {
    if (create && !g_ra) g_ra = ra_bridge_create(read_ra_memory, NULL);
    return g_ra;
}

void libretro_host_ra_logout(void) {
    ra_bridge_destroy(g_ra);
    g_ra = NULL;
}

void libretro_host_ra_set_hardcore(bool enabled) {
    bool was_hardcore = ra_bridge_is_hardcore(g_ra);
    bool active = ra_bridge_is_active(g_ra);
    ra_bridge_set_hardcore(g_ra, enabled);
    if (ra_bridge_take_reset_request(g_ra) || (enabled && active && !was_hardcore)) {
        libretro_host_cheat_reset();
        libretro_host_reset();
    }
}

void libretro_host_ra_load_game(const char* md5, uint32_t console_id) {
    if (!g_ra) return;
    if (g_core_handle && g_is_game_loaded && libretro_host_get_gba_region_count() == 0) {
        (void)query_serialize_size();
    }
    ra_bridge_load_game(g_ra, md5, console_id, libretro_host_get_confirmed_system());
}
#else
struct RaBridge* libretro_host_ra_client(bool create) {
    (void)create;
    return NULL;
}

void libretro_host_ra_logout(void) {}

void libretro_host_ra_set_hardcore(bool enabled) {
    (void)enabled;
}

void libretro_host_ra_load_game(const char* md5, uint32_t console_id) {
    (void)md5;
    (void)console_id;
}
#endif

// Environment callback implementation
static bool core_environment_cb(unsigned cmd, void *data) {
    switch (cmd) {
        case RETRO_ENVIRONMENT_SET_MEMORY_MAPS: {
            // Must return true so the core knows the frontend consumed the map. The
            // descriptors are only valid for the duration of this call.
            // A rejected map is published as empty (fail closed); the core still learns that
            // the frontend consumed the command.
            (void)libretro_host_capture_memory_map((const struct retro_memory_map*)data);
            return true;
        }
        case RETRO_ENVIRONMENT_SET_PIXEL_FORMAT: {
            const enum retro_pixel_format *fmt = (const enum retro_pixel_format *)data;
            if (!fmt) return false;
            if (*fmt == RETRO_PIXEL_FORMAT_RGB565 ||
                *fmt == RETRO_PIXEL_FORMAT_XRGB8888 ||
                *fmt == RETRO_PIXEL_FORMAT_0RGB1555) {
                g_pixel_format = *fmt;
                return true;
            }
            return false;
        }
        case RETRO_ENVIRONMENT_GET_CAN_DUPE: {
            bool *b = (bool *)data;
            if (b) *b = true;
            return true;
        }
        default: {
            bool handled = false;
            pthread_mutex_lock(&g_core_options_mutex);
            bool ok = libretro_core_options_handle_env(core_options_locked(), cmd, data, &handled);
            pthread_mutex_unlock(&g_core_options_mutex);
            return handled && ok;
        }
    }
}

bool libretro_host_validate_video_frame(unsigned int width, unsigned int height, size_t pitch,
                                        int pixel_format, size_t buffer_capacity,
                                        size_t* out_row_bytes, size_t* out_total_bytes) {
    if (out_row_bytes) *out_row_bytes = 0;
    if (out_total_bytes) *out_total_bytes = 0;
    if (width == 0 || height == 0) return false;

    size_t bpp;
    switch (pixel_format) {
        case RETRO_PIXEL_FORMAT_0RGB1555: bpp = 2; break;
        case RETRO_PIXEL_FORMAT_RGB565:   bpp = 2; break;
        case RETRO_PIXEL_FORMAT_XRGB8888: bpp = 4; break;
        default: return false;
    }

    if ((size_t)width > SIZE_MAX / bpp) return false;
    size_t row_bytes = (size_t)width * bpp;
    if (pitch < row_bytes) return false;  // corrupted/undersized stride
    // The source span (height rows of `pitch` bytes) must be addressable. This bounds against
    // SIZE_MAX, not buffer_capacity: a wide-stride surface whose span exceeds the destination
    // is still valid as long as the packed pixels fit.
    if ((size_t)height > SIZE_MAX / pitch) return false;
    if ((size_t)height > buffer_capacity / row_bytes) return false;
    size_t total_bytes = row_bytes * (size_t)height;
    if (total_bytes > buffer_capacity) return false;

    if (out_row_bytes) *out_row_bytes = row_bytes;
    if (out_total_bytes) *out_total_bytes = total_bytes;
    return true;
}

bool libretro_host_ingest_video_frame(const void* data, unsigned int width, unsigned int height,
                                      size_t pitch, int pixel_format) {
    if (!data) return false;  // libretro frame dupe: keep the previous frame

    size_t row_bytes = 0, total_bytes = 0;
    if (!libretro_host_validate_video_frame(width, height, pitch, pixel_format, sizeof(g_fb_storage),
                                            &row_bytes, &total_bytes)) {
        // Reject the whole frame: never copy part of it and never publish geometry that does
        // not describe what is actually in g_fb_storage. The previous valid frame stays intact.
        return false;
    }

    pthread_mutex_lock(&g_video_mutex);
    if (pitch == row_bytes) {
        memcpy(g_fb_storage, data, total_bytes);
    } else {
        // Index each row from the base instead of stepping a pointer, so no pointer is ever
        // formed past the final scanline (the source may carry no trailing stride padding).
        const uint8_t* src = (const uint8_t*)data;
        uint8_t* dst_row = g_fb_storage;
        for (unsigned int y = 0; y < height; y++) {
            memcpy(dst_row, src + (size_t)y * pitch, row_bytes);
            dst_row += row_bytes;
        }
    }

    g_current_frame.width = width;
    g_current_frame.height = height;
    g_current_frame.pixel_format = pixel_format;
    g_current_frame.pitch = row_bytes;
    g_current_frame.pixels = g_fb_storage;
    pthread_mutex_unlock(&g_video_mutex);
    return true;
}

// Video refresh callback implementation
static void core_video_refresh_cb(const void *data, unsigned width, unsigned height, size_t pitch) {
    (void)libretro_host_ingest_video_frame(data, width, height, pitch, (int)g_pixel_format);
}

// Target audio rate requested by frontend/AudioTrack (default 48000 Hz)
#define DEFAULT_TARGET_AUDIO_RATE 48000
static uint32_t g_target_audio_rate = DEFAULT_TARGET_AUDIO_RATE;

// Native audio ring buffer (stores resampled stereo PCM)
// 16384 samples = 8192 stereo frames = ~170 ms capacity
#define AUDIO_RING_BUFFER_SIZE (16384)
static int16_t g_audio_ring_buffer[AUDIO_RING_BUFFER_SIZE];
static size_t g_audio_write_pos = 0;
static size_t g_audio_read_pos = 0;
static pthread_mutex_t g_audio_mutex = PTHREAD_MUTEX_INITIALIZER;

// Resampler persistent state for continuous phase across batches
static double g_resample_phase = 0.0;
static int16_t g_last_left = 0;
static int16_t g_last_right = 0;
static bool g_has_last_samples = false;

void libretro_host_clear_audio(void) {
    pthread_mutex_lock(&g_audio_mutex);
    g_audio_write_pos = 0;
    g_audio_read_pos = 0;
    g_resample_phase = 0.0;
    g_has_last_samples = false;
    pthread_mutex_unlock(&g_audio_mutex);
}

void libretro_host_set_target_audio_sample_rate(uint32_t rate) {
    if (rate >= 8000 && rate <= 96000) {
        pthread_mutex_lock(&g_audio_mutex);
        g_target_audio_rate = rate;
        g_resample_phase = 0.0;
        g_has_last_samples = false;
        pthread_mutex_unlock(&g_audio_mutex);
    }
}

uint32_t libretro_host_get_output_sample_rate(void) {
    pthread_mutex_lock(&g_audio_mutex);
    uint32_t rate = g_target_audio_rate;
    pthread_mutex_unlock(&g_audio_mutex);
    return rate;
}

static inline void push_audio_sample(int16_t left, int16_t right) {
    g_audio_ring_buffer[g_audio_write_pos] = left;
    g_audio_write_pos = (g_audio_write_pos + 1) % AUDIO_RING_BUFFER_SIZE;
    g_audio_ring_buffer[g_audio_write_pos] = right;
    g_audio_write_pos = (g_audio_write_pos + 1) % AUDIO_RING_BUFFER_SIZE;
}

static size_t core_audio_sample_batch_cb(const int16_t *data, size_t frames) {
    if (!data || frames == 0) return 0;

    pthread_mutex_lock(&g_timing_mutex);
    double sample_rate = g_audio_sample_rate;
    pthread_mutex_unlock(&g_timing_mutex);

    pthread_mutex_lock(&g_audio_mutex);

    double in_rate = sample_rate > 8000.0 ? sample_rate : 65536.0;
    double out_rate = (double)g_target_audio_rate;

    if (in_rate == out_rate) {
        // Direct passthrough when input and output rates match
        size_t count = frames * 2;
        for (size_t i = 0; i < count; i++) {
            g_audio_ring_buffer[g_audio_write_pos] = data[i];
            g_audio_write_pos = (g_audio_write_pos + 1) % AUDIO_RING_BUFFER_SIZE;
        }
    } else {
        // High-precision linear interpolation resampler with continuous phase
        double ratio = in_rate / out_rate;
        while (g_resample_phase < (double)frames) {
            size_t idx0 = (size_t)g_resample_phase;
            double frac = g_resample_phase - (double)idx0;

            int16_t l0, r0, l1, r1;
            if (idx0 == 0 && g_has_last_samples && frac < 0.0001) {
                l0 = g_last_left;
                r0 = g_last_right;
            } else {
                l0 = data[idx0 * 2];
                r0 = data[idx0 * 2 + 1];
            }

            if (idx0 + 1 < frames) {
                l1 = data[(idx0 + 1) * 2];
                r1 = data[(idx0 + 1) * 2 + 1];
            } else {
                l1 = l0;
                r1 = r0;
            }

            int32_t out_l = (int32_t)(l0 + (l1 - l0) * frac);
            int32_t out_r = (int32_t)(r0 + (r1 - r0) * frac);
            if (out_l > 32767) out_l = 32767; else if (out_l < -32768) out_l = -32768;
            if (out_r > 32767) out_r = 32767; else if (out_r < -32768) out_r = -32768;

            push_audio_sample((int16_t)out_l, (int16_t)out_r);
            g_resample_phase += ratio;
        }

        g_resample_phase -= (double)frames;
        g_last_left = data[(frames - 1) * 2];
        g_last_right = data[(frames - 1) * 2 + 1];
        g_has_last_samples = true;
    }

    // Latency limiter: Cap backlog to 4096 samples (2048 stereo frames = ~42.6ms at 48kHz).
    // One emulation frame produces ~1607 samples at 48kHz, so 4096 is ~2.5 frames.
    // This allows normal frame jitter without ever dropping samples, while bounding lag.
    size_t available = (g_audio_write_pos >= g_audio_read_pos)
        ? (g_audio_write_pos - g_audio_read_pos)
        : (AUDIO_RING_BUFFER_SIZE - g_audio_read_pos + g_audio_write_pos);
    if (available > 4096) {
        g_audio_read_pos = (g_audio_write_pos + AUDIO_RING_BUFFER_SIZE - 2048) % AUDIO_RING_BUFFER_SIZE;
    }

    pthread_mutex_unlock(&g_audio_mutex);
    return frames;
}

static void core_audio_sample_cb(int16_t left, int16_t right) {
    int16_t buf[2] = {left, right};
    core_audio_sample_batch_cb(buf, 1);
}

size_t libretro_host_get_audio_samples(int16_t* out_buffer, size_t max_samples) {
    if (!out_buffer || max_samples == 0) return 0;

    pthread_mutex_lock(&g_audio_mutex);
    size_t available = (g_audio_write_pos >= g_audio_read_pos)
        ? (g_audio_write_pos - g_audio_read_pos)
        : (AUDIO_RING_BUFFER_SIZE - g_audio_read_pos + g_audio_write_pos);

    size_t to_read = (available < max_samples) ? available : max_samples;
    for (size_t i = 0; i < to_read; i++) {
        out_buffer[i] = g_audio_ring_buffer[g_audio_read_pos];
        g_audio_read_pos = (g_audio_read_pos + 1) % AUDIO_RING_BUFFER_SIZE;
    }
    pthread_mutex_unlock(&g_audio_mutex);
    return to_read;
}

// Input poll and state callbacks
static void core_input_poll_cb(void) {
    // No-op, polled externally
}

// Fixes the pointer and lid hotkey for one frame, so a core that asks for x, y and pressed separately
// never sees a mix of two touches. Runs on the core thread right before retro_run.
static void latch_nds_input(void) {
    uint64_t pointer = atomic_load_explicit(&g_pointer, memory_order_acquire);
    uint64_t tap = atomic_exchange_explicit(&g_pointer_tap, 0, memory_order_acq_rel);
    // A tap that began and ended between two frames is still pressed for one of them.
    g_frame_pointer = !(pointer & POINTER_PRESSED) && tap ? tap : pointer;

    // The core only offers a toggle that acts on a press edge, so press it for one frame when the lid
    // is not where it should be, and always release it for the next.
    bool closed = atomic_load_explicit(&g_lid_closed, memory_order_acquire);
    g_frame_lid_toggle = !g_frame_lid_toggle && closed != g_core_lid_closed;
    if (g_frame_lid_toggle) g_core_lid_closed = closed;
}

static void reset_nds_lid(void) {
    atomic_store_explicit(&g_lid_closed, false, memory_order_release);
    g_core_lid_closed = false;
    g_frame_lid_toggle = false;
}

static void reset_nds_input(void) {
    atomic_store_explicit(&g_pointer, 0, memory_order_release);
    atomic_store_explicit(&g_pointer_tap, 0, memory_order_release);
    atomic_store_explicit(&g_mic_active, false, memory_order_release);
    g_frame_pointer = 0;
    reset_nds_lid();
}

static int16_t clamp_pointer(int16_t v) { return v < -DUALDEX_POINTER_MAX ? -DUALDEX_POINTER_MAX : v; }

void libretro_host_set_pointer(int16_t x, int16_t y, bool pressed) {
    uint64_t packed = (uint64_t)(uint16_t)clamp_pointer(x) | (uint64_t)(uint16_t)clamp_pointer(y) << 16 |
                      (pressed ? POINTER_PRESSED : 0);
    atomic_store_explicit(&g_pointer, packed, memory_order_release);
    if (pressed) atomic_store_explicit(&g_pointer_tap, packed, memory_order_release);
}

void libretro_host_set_mic_active(bool active) {
    atomic_store_explicit(&g_mic_active, active, memory_order_release);
}

void libretro_host_set_lid_closed(bool closed) {
    atomic_store_explicit(&g_lid_closed, closed, memory_order_release);
}

bool libretro_host_is_lid_closed(void) {
    return atomic_load_explicit(&g_lid_closed, memory_order_acquire);
}

static int16_t nds_pointer_state(unsigned index, unsigned id) {
    if (index != 0) return 0;
    switch (id) {
        case RETRO_DEVICE_ID_POINTER_X:       return (int16_t)(uint16_t)g_frame_pointer;
        case RETRO_DEVICE_ID_POINTER_Y:       return (int16_t)(uint16_t)(g_frame_pointer >> 16);
        case RETRO_DEVICE_ID_POINTER_PRESSED:
        case RETRO_DEVICE_ID_POINTER_COUNT:   return (g_frame_pointer & POINTER_PRESSED) ? 1 : 0;
        default: return 0;
    }
}

static int16_t core_input_state_cb(unsigned port, unsigned device, unsigned index, unsigned id) {
    if (port != 0) return 0;
    const bool nds = libretro_host_get_active_system() == DUALDEX_SYSTEM_NDS;
    if (nds && device == RETRO_DEVICE_POINTER) return nds_pointer_state(index, id);
    if (device != RETRO_DEVICE_JOYPAD) return 0;

    uint32_t buttons = atomic_load_explicit(&g_current_buttons, memory_order_acquire);
    if (nds) {
        // melonDS DS closes the lid on L2+Y and changes its screen layout on R3; other DS cores use R3
        // for the lid. None of the three is a DS button, so the player's own L2/R2 stay out: they
        // would turn an ordinary Y press into a lid toggle.
        const bool chord = libretro_host_get_active_core() == DUALDEX_CORE_MELONDSDS;
        switch (id) {
            case RETRO_DEVICE_ID_JOYPAD_L3: return atomic_load_explicit(&g_mic_active, memory_order_acquire) ? 1 : 0;
            case RETRO_DEVICE_ID_JOYPAD_R3: return g_frame_lid_toggle && !chord ? 1 : 0;
            case RETRO_DEVICE_ID_JOYPAD_L2: return g_frame_lid_toggle && chord ? 1 : 0;
            case RETRO_DEVICE_ID_JOYPAD_R2: return 0;
            case RETRO_DEVICE_ID_JOYPAD_Y:  if (g_frame_lid_toggle && chord) return 1; break;
            default: break;
        }
    }
    switch (id) {
        case RETRO_DEVICE_ID_JOYPAD_B:      return (buttons & DUALDEX_BTN_B) ? 1 : 0;
        case RETRO_DEVICE_ID_JOYPAD_Y:      return (buttons & DUALDEX_BTN_Y) ? 1 : 0;
        case RETRO_DEVICE_ID_JOYPAD_SELECT: return (buttons & DUALDEX_BTN_SELECT) ? 1 : 0;
        case RETRO_DEVICE_ID_JOYPAD_START:  return (buttons & DUALDEX_BTN_START) ? 1 : 0;
        case RETRO_DEVICE_ID_JOYPAD_UP:     return (buttons & DUALDEX_BTN_UP) ? 1 : 0;
        case RETRO_DEVICE_ID_JOYPAD_DOWN:   return (buttons & DUALDEX_BTN_DOWN) ? 1 : 0;
        case RETRO_DEVICE_ID_JOYPAD_LEFT:   return (buttons & DUALDEX_BTN_LEFT) ? 1 : 0;
        case RETRO_DEVICE_ID_JOYPAD_RIGHT:  return (buttons & DUALDEX_BTN_RIGHT) ? 1 : 0;
        case RETRO_DEVICE_ID_JOYPAD_A:      return (buttons & DUALDEX_BTN_A) ? 1 : 0;
        case RETRO_DEVICE_ID_JOYPAD_X:      return (buttons & DUALDEX_BTN_X) ? 1 : 0;
        case RETRO_DEVICE_ID_JOYPAD_L:      return (buttons & DUALDEX_BTN_L) ? 1 : 0;
        case RETRO_DEVICE_ID_JOYPAD_R:      return (buttons & DUALDEX_BTN_R) ? 1 : 0;
        case RETRO_DEVICE_ID_JOYPAD_L2:     return (buttons & DUALDEX_BTN_L2) ? 1 : 0;
        case RETRO_DEVICE_ID_JOYPAD_R2:     return (buttons & DUALDEX_BTN_R2) ? 1 : 0;
        default: return 0;
    }
}

// Also starts a core again after retro_deinit, which may drop the callbacks (melonDS DS does).
static void initialize_core(void) {
    p_retro_set_environment(core_environment_cb);
    p_retro_set_video_refresh(core_video_refresh_cb);
    p_retro_set_audio_sample(core_audio_sample_cb);
    p_retro_set_audio_sample_batch(core_audio_sample_batch_cb);
    p_retro_set_input_poll(core_input_poll_cb);
    p_retro_set_input_state(core_input_state_cb);
    p_retro_init();
    g_core_saw_game = false;
}

// melonDS DS keeps its battery buffer, and the flag that says the buffer is already in the cartridge,
// from one game to the next: retro_unload_game drops neither. The next game would then run without the
// battery restored for it, or, on a card without save memory, expose the last game's. Only retro_deinit
// clears both. A refused retro_load_game can leave them behind too, so any attempt counts.
static void discard_previous_core_state(void) {
    if (!g_core_saw_game || libretro_host_get_active_core() != DUALDEX_CORE_MELONDSDS) return;
    p_retro_deinit();
    g_pixel_format = DEFAULT_PIXEL_FORMAT;
    initialize_core();
}

static void clear_core_symbols(void) {
    p_retro_init = NULL;
    p_retro_deinit = NULL;
    p_retro_api_version = NULL;
    p_retro_set_environment = NULL;
    p_retro_set_video_refresh = NULL;
    p_retro_set_audio_sample = NULL;
    p_retro_set_audio_sample_batch = NULL;
    p_retro_set_input_poll = NULL;
    p_retro_set_input_state = NULL;
    p_retro_set_controller_port_device = NULL;
    p_retro_reset = NULL;
    p_retro_run = NULL;
    p_retro_serialize_size = NULL;
    p_retro_serialize = NULL;
    p_retro_unserialize = NULL;
    p_retro_load_game = NULL;
    p_retro_unload_game = NULL;
    p_retro_get_system_info = NULL;
    p_retro_get_system_av_info = NULL;
    p_retro_get_memory_data = NULL;
    p_retro_get_memory_size = NULL;
    p_retro_cheat_reset = NULL;
    p_retro_cheat_set = NULL;
}

#define RESOLVE_SYM(name) do { \
    p_##name = dlsym(g_core_handle, #name); \
    if (!p_##name) { \
        fprintf(stderr, "Failed to resolve Libretro symbol: %s\n", #name); \
        return false; \
    } \
} while(0)

static bool resolve_core_symbols(void) {
    RESOLVE_SYM(retro_init);
    RESOLVE_SYM(retro_deinit);
    RESOLVE_SYM(retro_api_version);
    RESOLVE_SYM(retro_set_environment);
    RESOLVE_SYM(retro_set_video_refresh);
    RESOLVE_SYM(retro_set_audio_sample);
    RESOLVE_SYM(retro_set_audio_sample_batch);
    RESOLVE_SYM(retro_set_input_poll);
    RESOLVE_SYM(retro_set_input_state);
    RESOLVE_SYM(retro_set_controller_port_device);
    RESOLVE_SYM(retro_reset);
    RESOLVE_SYM(retro_run);
    RESOLVE_SYM(retro_serialize_size);
    RESOLVE_SYM(retro_serialize);
    RESOLVE_SYM(retro_unserialize);
    RESOLVE_SYM(retro_load_game);
    RESOLVE_SYM(retro_unload_game);
    RESOLVE_SYM(retro_get_system_info);
    RESOLVE_SYM(retro_get_system_av_info);
    RESOLVE_SYM(retro_get_memory_data);
    RESOLVE_SYM(retro_get_memory_size);
    p_retro_cheat_reset = (void (*)(void))dlsym(g_core_handle, "retro_cheat_reset");
    p_retro_cheat_set = (void (*)(unsigned, bool, const char*))dlsym(g_core_handle, "retro_cheat_set");
    return true;
}

// Core identity gates the mGBA-only EWRAM size workaround and which systems the core may load. Also
// records whether the core opens the ROM file itself.
// retro_get_system_info may be called before retro_init; the library's file name is the fallback.
static DualDexCoreId identify_core(const char* core_lib_path) {
    struct retro_system_info info;
    memset(&info, 0, sizeof(info));
    p_retro_get_system_info(&info);
    g_core_need_fullpath = info.need_fullpath;
    DualDexCoreId core = libretro_host_detect_core_from_name(info.library_name);
    if (core == DUALDEX_CORE_MGBA || core == DUALDEX_CORE_MELONDSDS) return core;
    const char* base = core_lib_path;
    for (const char* c = core_lib_path; *c; c++) {
        if (*c == '/' || *c == '\\') base = c + 1;
    }
    core = libretro_host_detect_core_from_name(base);
    // A core is loaded, just not an identifiable one.
    return core == DUALDEX_CORE_UNKNOWN ? DUALDEX_CORE_OTHER : core;
}

bool libretro_host_load_core(const char* core_lib_path) {
    if (!core_lib_path || !*core_lib_path || strlen(core_lib_path) >= sizeof(g_core_path)) return false;
    if (g_core_handle) {
        if (strcmp(g_core_path, core_lib_path) == 0) return true;
        libretro_host_unload_core();
    }

    g_core_handle = dlopen(core_lib_path, RTLD_LAZY | RTLD_LOCAL);
    if (!g_core_handle) {
        const char* error = dlerror();
        fprintf(stderr, "Failed to dlopen core library: %s (error: %s)\n", core_lib_path, error ? error : "unknown");
        return false;
    }
    if (!resolve_core_symbols()) {
        clear_core_symbols();
        dlclose(g_core_handle);
        g_core_handle = NULL;
        return false;
    }
    strcpy(g_core_path, core_lib_path);  // length checked above
    libretro_host_set_active_core(identify_core(core_lib_path));
    // melonDS DS declares more options than the fixed table holds. Overrides set before it registers
    // them keep their slots; whatever does not fit falls back to the core's own default.
    if (libretro_host_get_active_core() == DUALDEX_CORE_MELONDSDS) libretro_host_apply_nds_default_options();

    initialize_core();
    return true;
}

bool libretro_host_init(const char* core_lib_path) {
    return libretro_host_load_core(core_lib_path);
}

void libretro_host_unload_core(void) {
    libretro_host_unload_rom();
    libretro_host_clear_memory_regions();
    if (g_core_handle) {
        p_retro_deinit();
        // Nothing may call into, or keep a pointer from, the library once it is unmapped.
        clear_core_symbols();
        dlclose(g_core_handle);
        g_core_handle = NULL;
    }
    g_core_path[0] = '\0';
    g_core_need_fullpath = false;
    g_core_saw_game = false;
    libretro_host_set_active_system(DUALDEX_SYSTEM_UNKNOWN);
    libretro_host_set_active_core(DUALDEX_CORE_UNKNOWN);

    g_pixel_format = DEFAULT_PIXEL_FORMAT;
    pthread_mutex_lock(&g_timing_mutex);
    g_target_fps = DEFAULT_TARGET_FPS;
    g_audio_sample_rate = DEFAULT_CORE_SAMPLE_RATE;
    pthread_mutex_unlock(&g_timing_mutex);

    // Options belong to the core, the directories to the app: the next core reads those while it is
    // being loaded.
    pthread_mutex_lock(&g_core_options_mutex);
    memset(g_core_options.entries, 0, sizeof(g_core_options.entries));
    g_core_options.updated = false;
    core_options_apply_host_defaults_locked();
    pthread_mutex_unlock(&g_core_options_mutex);
}

bool libretro_host_unload_rom(void) {
    atomic_store_explicit(&g_ra_hardcore_protected, false, memory_order_release);
#ifdef DUALDEX_WITH_RCHEEVOS
    ra_bridge_unload_game(g_ra);
#endif
    atomic_store_explicit(&g_current_buttons, 0, memory_order_release);
    if (!g_core_handle) return false;
    libretro_host_clear_audio();
    if (g_is_game_loaded && p_retro_unload_game) {
        p_retro_unload_game();
        g_is_game_loaded = false;
    }
    g_core_has_stepped = false;
    g_core_setup_forced = false;
    g_base_width = g_base_height = 0;
    reset_nds_input();
    // The next session must not be laid out from (or show) this one's last frame.
    pthread_mutex_lock(&g_video_mutex);
    memset(&g_current_frame, 0, sizeof(g_current_frame));
    pthread_mutex_unlock(&g_video_mutex);
    libretro_host_set_active_system(DUALDEX_SYSTEM_UNKNOWN);
    // The core frees its RAM when the game is unloaded, so every captured region base pointer
    // is dangling from here on and must never be dereferenced.
    libretro_host_clear_memory_regions();
    pokemon_reader_reset();
    return true;
}

bool libretro_host_load_rom(const char* rom_file_path) {
    return libretro_host_load_rom_for_system(rom_file_path, DUALDEX_SYSTEM_UNKNOWN);
}

// Each bundled core emulates only its own systems, so the pairing is refused here rather than left to
// the core: mGBA would run a DS ROM as garbage, and DS memory must never carry a GBA label.
static bool core_accepts_system(DualDexSystemId system_id) {
    switch (libretro_host_get_active_core()) {
        case DUALDEX_CORE_MGBA:      return system_id != DUALDEX_SYSTEM_NDS;
        case DUALDEX_CORE_MELONDSDS: return system_id == DUALDEX_SYSTEM_NDS;
        default:                     return true;
    }
}

static void drop_previous_game(void) {
    if (g_is_game_loaded) libretro_host_unload_rom();
    // A fresh load republishes the memory map; start from an empty one so a core that does not
    // publish a map cannot inherit the previous ROM's regions.
    libretro_host_clear_memory_regions();
    libretro_host_set_active_system(DUALDEX_SYSTEM_UNKNOWN);
}

// data is NULL and size 0 for a core that reads rom_file_path itself (need_fullpath).
static bool start_game(const char* rom_file_path, const void* data, size_t size, DualDexSystemId system_id);

static bool resolve_load_system(const char* rom_file_path, DualDexSystemId* system_id) {
    if (!g_core_handle || !rom_file_path) return false;
    if ((int)*system_id < DUALDEX_SYSTEM_UNKNOWN || (int)*system_id > DUALDEX_SYSTEM_NDS) return false;
    if (*system_id == DUALDEX_SYSTEM_UNKNOWN) *system_id = libretro_host_detect_system_from_path(rom_file_path);
    if (core_accepts_system(*system_id)) return true;
    fprintf(stderr, "The loaded core does not emulate system %d\n", (int)*system_id);
    return false;
}

// An absolute path without ".." components. Parent directories may be symlinks: Android's own
// /data/user/0 is one.
static bool is_canonical_absolute_path(const char* path) {
    if (path[0] != '/') return false;
    for (const char* p = path; (p = strstr(p, "/..")) != NULL; p += 3) {
        if (p[3] == '/' || p[3] == '\0') return false;
    }
    return true;
}

bool libretro_host_load_game_path(const char* rom_file_path, DualDexSystemId system_id) {
    if (!resolve_load_system(rom_file_path, &system_id) || !is_canonical_absolute_path(rom_file_path)) return false;

    // O_NONBLOCK only keeps a FIFO from blocking the open; the fstat below then rejects it.
    int fd = open(rom_file_path, O_RDONLY | O_CLOEXEC | O_NOFOLLOW | O_NONBLOCK);
    if (fd < 0) {
        fprintf(stderr, "Failed to open ROM file: %s\n", rom_file_path);
        return false;
    }
    struct stat st;
    void* data = MAP_FAILED;
    size_t size = 0;
    if (fstat(fd, &st) == 0 && S_ISREG(st.st_mode) && st.st_size > 0 && st.st_size <= DUALDEX_MAX_GAME_PATH_BYTES) {
        size = (size_t)st.st_size;
        data = g_core_need_fullpath ? NULL : mmap(NULL, size, PROT_READ, MAP_PRIVATE, fd, 0);
    }
    close(fd);
    if (data == MAP_FAILED) {
        fprintf(stderr, "Refused ROM file (not a regular file of 1 byte to 512 MiB, or unmappable): %s\n", rom_file_path);
        return false;
    }
    if (!data) return start_game(rom_file_path, NULL, 0, system_id);
    // melonDS DS copies the ROM inside retro_load_game and libretro lets data go right after it.
    bool ok = start_game(rom_file_path, data, size, system_id);
    munmap(data, size);
    return ok;
}

bool libretro_host_load_rom_for_system(const char* rom_file_path, DualDexSystemId system_id) {
    if (!resolve_load_system(rom_file_path, &system_id)) return false;
    // A DS card is up to 512 MiB, so it is mapped instead of read into the heap.
    if (system_id == DUALDEX_SYSTEM_NDS) return libretro_host_load_game_path(rom_file_path, system_id);

    // Before the new ROM is allocated, so both never sit in memory together.
    drop_previous_game();
    FILE* f = fopen(rom_file_path, "rb");
    if (!f) {
        fprintf(stderr, "Failed to open ROM file: %s\n", rom_file_path);
        return false;
    }
    if (g_core_need_fullpath) {
        fclose(f);
        return start_game(rom_file_path, NULL, 0, system_id);
    }

    fseek(f, 0, SEEK_END);
    size_t size = ftell(f);
    fseek(f, 0, SEEK_SET);

    void* data = malloc(size);
    if (!data) {
        fclose(f);
        return false;
    }
    size_t rd = fread(data, 1, size, f);
    fclose(f);

    bool ok = rd == size && start_game(rom_file_path, data, size, system_id);
    free(data);
    return ok;
}

static bool start_game(const char* rom_file_path, const void* data, size_t size, DualDexSystemId system_id) {
    drop_previous_game();
    discard_previous_core_state();

    struct retro_game_info game_info;
    memset(&game_info, 0, sizeof(game_info));
    game_info.path = rom_file_path;
    game_info.data = data;
    game_info.size = size;

    // Set before retro_load_game: the core reads its hardware model there and publishes its memory
    // map from that call or a later one, and the captured regions are tagged for this system.
    if (system_id == DUALDEX_SYSTEM_GB) {
        libretro_host_apply_gb_default_options(LIBRETRO_MGBA_GB_MODEL_DMG);
    } else if (system_id == DUALDEX_SYSTEM_GBC) {
        libretro_host_apply_gb_default_options(LIBRETRO_MGBA_GB_MODEL_CGB);
    } else if (system_id == DUALDEX_SYSTEM_NDS) {
        libretro_host_apply_nds_default_options();
    }
    reset_nds_input();
    libretro_host_set_active_system(system_id);
    g_core_has_stepped = false;
    g_core_setup_forced = false;
    g_core_saw_game = true;
    bool ok = p_retro_load_game(&game_info);

    if (!ok) {
        libretro_host_set_active_system(DUALDEX_SYSTEM_UNKNOWN);
        libretro_host_clear_memory_regions();
    }
    if (ok) {
        g_is_game_loaded = true;
        p_retro_set_controller_port_device(0, RETRO_DEVICE_JOYPAD);
        if (p_retro_get_system_av_info) {
            struct retro_system_av_info av_info;
            memset(&av_info, 0, sizeof(av_info));
            p_retro_get_system_av_info(&av_info);
            g_base_width = av_info.geometry.base_width;
            g_base_height = av_info.geometry.base_height;
            pthread_mutex_lock(&g_timing_mutex);
            if (av_info.timing.fps > 10.0 && av_info.timing.fps < 200.0) {
                g_target_fps = av_info.timing.fps;
            }
            if (av_info.timing.sample_rate >= 8000.0 && av_info.timing.sample_rate <= 96000.0) {
                g_audio_sample_rate = av_info.timing.sample_rate;
            }
            pthread_mutex_unlock(&g_timing_mutex);
        }
        libretro_host_clear_audio();
        pokemon_reader_reset();
    }
    return ok;
}

void libretro_host_step_frame(void) {
    if (g_core_handle && g_is_game_loaded && p_retro_run) {
        g_core_has_stepped = true;
        latch_nds_input();
        p_retro_run();
#ifdef DUALDEX_WITH_RCHEEVOS
        if (g_ra) ra_bridge_do_frame(g_ra);
#endif
    }
}

bool libretro_host_get_video_frame(EmulatorVideoFrame* out_frame) {
    if (!out_frame) return false;

    pthread_mutex_lock(&g_video_mutex);
    *out_frame = g_current_frame;
    pthread_mutex_unlock(&g_video_mutex);

    return (out_frame->pixels != NULL);
}

bool libretro_host_copy_video_frame(void* dst, size_t dst_capacity, unsigned int* out_w, unsigned int* out_h, size_t* out_pitch, int* out_fmt) {
    if (!dst || dst_capacity == 0) return false;

    pthread_mutex_lock(&g_video_mutex);
    if (!g_current_frame.pixels || g_current_frame.width == 0 || g_current_frame.height == 0) {
        pthread_mutex_unlock(&g_video_mutex);
        return false;
    }

    // Fail closed rather than truncate: a partial copy reported with full width/height/pitch
    // would make the caller read past what was written.
    size_t row_bytes = 0, copy_size = 0;
    if (!libretro_host_validate_video_frame(g_current_frame.width, g_current_frame.height,
                                            g_current_frame.pitch, g_current_frame.pixel_format,
                                            dst_capacity, &row_bytes, &copy_size) ||
        row_bytes != g_current_frame.pitch) {
        pthread_mutex_unlock(&g_video_mutex);
        return false;
    }
    memcpy(dst, g_current_frame.pixels, copy_size);

    if (out_w) *out_w = g_current_frame.width;
    if (out_h) *out_h = g_current_frame.height;
    if (out_pitch) *out_pitch = g_current_frame.pitch;
    if (out_fmt) *out_fmt = g_current_frame.pixel_format;

    pthread_mutex_unlock(&g_video_mutex);
    return true;
}

void libretro_host_set_input_buttons(uint32_t button_mask) {
    atomic_store_explicit(&g_current_buttons, button_mask, memory_order_release);
}

uint8_t* libretro_host_get_ewram(size_t* out_size) {
    if (out_size) *out_size = 0;
    DualDexSystemId system = libretro_host_get_confirmed_system();
    if (!g_core_handle || !g_is_game_loaded || !p_retro_get_memory_data || !p_retro_get_memory_size ||
        system != DUALDEX_SYSTEM_GBA) {
        return NULL;
    }

    void* ptr = p_retro_get_memory_data(RETRO_MEMORY_SYSTEM_RAM);
    size_t sz = p_retro_get_memory_size(RETRO_MEMORY_SYSTEM_RAM);

    size_t effective_sz = libretro_host_effective_ewram_size(
        system, libretro_host_get_active_core(), ptr, sz, mapped_gba_ewram());
    if (effective_sz == 0) return NULL;

    if (out_size) *out_size = effective_sz;
    return (uint8_t*)ptr;
}

size_t libretro_host_get_save_ram_size(void) {
    if (!g_core_handle || !g_is_game_loaded || !p_retro_get_memory_size) {
        return 0;
    }
    return p_retro_get_memory_size(RETRO_MEMORY_SAVE_RAM);
}

// The only caller of retro_serialize_size: the call makes mGBA run its deferred setup (publishing
// its memory map), which libretro_host_load_save_ram() has to know about. 0 when the core cannot serialize.
static size_t query_serialize_size(void) {
    if (!p_retro_serialize_size) return 0;
    g_core_setup_forced = true;
    return p_retro_serialize_size();
}

size_t libretro_host_get_save_state_size(void) {
    return g_core_handle && g_is_game_loaded ? query_serialize_size() : 0;
}

bool libretro_host_save_state(const char* save_state_path) {
    if (!g_core_handle || !g_is_game_loaded || !save_state_path || !p_retro_serialize_size || !p_retro_serialize) {
        return false;
    }

    size_t sz = query_serialize_size();
    if (sz == 0) return false;

    void* buf = malloc(sz);
    if (!buf) return false;

    bool ok = p_retro_serialize(buf, sz);
    if (ok) {
        FILE* f = fopen(save_state_path, "wb");
        if (f) {
            size_t written = fwrite(buf, 1, sz, f);
            int flush_rc = fflush(f);
            int fsync_rc = fsync(fileno(f));
            int close_rc = fclose(f);
            if (written != sz || flush_rc != 0 || fsync_rc != 0 || close_rc != 0) {
                ok = false;
            }
        } else {
            ok = false;
        }
    }
    free(buf);
    return ok;
}

bool libretro_host_load_state(const char* save_state_path) {
    if (libretro_host_is_ra_hardcore_protected()) return false;
    if (!g_core_handle || !g_is_game_loaded || !save_state_path || !p_retro_unserialize) {
        return false;
    }

    FILE* f = fopen(save_state_path, "rb");
    if (!f) return false;

    fseek(f, 0, SEEK_END);
    long file_size = ftell(f);
    fseek(f, 0, SEEK_SET);
    if (file_size <= 0) {
        fclose(f);
        return false;
    }

    size_t sz = (size_t)file_size;
    size_t expected_sz = query_serialize_size();
    if (expected_sz > 0 && sz != expected_sz) {
        fprintf(stderr, "Save state size mismatch: file has %zu bytes, core expects %zu bytes\n", sz, expected_sz);
        fclose(f);
        return false;
    }

    void* buf = malloc(sz);
    if (!buf) {
        fclose(f);
        return false;
    }
    size_t rd = fread(buf, 1, sz, f);
    fclose(f);

    bool ok = false;
    if (rd == sz) {
        ok = p_retro_unserialize(buf, sz);
#ifdef DUALDEX_WITH_RCHEEVOS
        if (ok) ra_bridge_reset(g_ra);
#endif
    }
    free(buf);
    return ok;
}

bool libretro_host_serialize_state_bytes(uint8_t* out_buf, size_t capacity, size_t* out_size) {
    if (out_size) *out_size = 0;
    if (libretro_host_is_ra_hardcore_protected()) return false;
    if (!g_core_handle || !g_is_game_loaded || !out_buf || !p_retro_serialize_size || !p_retro_serialize) {
        return false;
    }

    size_t sz = query_serialize_size();
    if (sz == 0 || sz > DUALDEX_MAX_REWIND_STATE_BYTES || capacity < sz) {
        return false;
    }

    if (!p_retro_serialize(out_buf, sz)) {
        return false;
    }
    if (out_size) *out_size = sz;
    return true;
}

bool libretro_host_unserialize_state_bytes(const uint8_t* data, size_t size) {
    if (libretro_host_is_ra_hardcore_protected()) return false;
    if (!g_core_handle || !g_is_game_loaded || !data || size == 0 ||
        size > DUALDEX_MAX_REWIND_STATE_BYTES || !p_retro_unserialize) {
        return false;
    }

    size_t expected_sz = query_serialize_size();
    if (expected_sz == 0 || expected_sz > DUALDEX_MAX_REWIND_STATE_BYTES || size != expected_sz) {
        return false;
    }

    bool ok = p_retro_unserialize(data, size);
    if (ok) {
#ifdef DUALDEX_WITH_RCHEEVOS
        ra_bridge_reset(g_ra);
#endif
        libretro_host_clear_audio();
    }
    return ok;
}

// Query SRAM plus the optional RTC block (MBC3 RTC carts). A core without RTC reports NULL/0.
static bool query_save_buffers(void** sram, size_t* sram_size, void** rtc, size_t* rtc_size) {
    if (!g_core_handle || !g_is_game_loaded || !p_retro_get_memory_data || !p_retro_get_memory_size) {
        return false;
    }
    *sram = p_retro_get_memory_data(RETRO_MEMORY_SAVE_RAM);
    *sram_size = p_retro_get_memory_size(RETRO_MEMORY_SAVE_RAM);
    *rtc = p_retro_get_memory_data(RETRO_MEMORY_RTC);
    *rtc_size = *rtc ? p_retro_get_memory_size(RETRO_MEMORY_RTC) : 0;
    return *sram && *sram_size > 0;
}

bool libretro_host_load_save_ram(const char* save_path) {
    void *ram, *rtc;
    size_t ram_size, rtc_size;
    if (!save_path || !query_save_buffers(&ram, &ram_size, &rtc, &rtc_size)) return false;
    LibretroSaveClassification cls = LIBRETRO_SAVE_CLASS_UNKNOWN;
    if (!libretro_rtc_load_save_file(save_path, ram, ram_size, rtc, rtc_size, &cls)) return false;
    // A serialize-size query before the first frame already made the core parse its (then blank)
    // RTC block. No frame has run, so a reset only makes it parse the one just loaded.
    if (rtc_size > 0 && g_core_setup_forced && !g_core_has_stepped) libretro_host_reset();
    return true;
}

size_t libretro_host_get_rtc_size(void) {
    void *ram, *rtc;
    size_t ram_size, rtc_size;
    return query_save_buffers(&ram, &ram_size, &rtc, &rtc_size) ? rtc_size : 0;
}

bool libretro_host_flush_save_ram(const char* save_path) {
    void *ram, *rtc;
    size_t ram_size, rtc_size;
    if (!save_path || !query_save_buffers(&ram, &ram_size, &rtc, &rtc_size)) return false;
    return libretro_rtc_flush_save_file(save_path, ram, ram_size, rtc, rtc_size);
}

bool libretro_host_set_core_option(const char* key, const char* value) {
    pthread_mutex_lock(&g_core_options_mutex);
    bool ok = libretro_core_options_set_override(core_options_locked(), key, value);
    pthread_mutex_unlock(&g_core_options_mutex);
    return ok;
}

bool libretro_host_set_system_directory(const char* dir_path) {
    pthread_mutex_lock(&g_core_options_mutex);
    bool ok = libretro_core_options_set_system_dir(core_options_locked(), dir_path);
    pthread_mutex_unlock(&g_core_options_mutex);
    return ok;
}

bool libretro_host_set_save_directory(const char* dir_path) {
    pthread_mutex_lock(&g_core_options_mutex);
    bool ok = libretro_core_options_set_save_dir(core_options_locked(), dir_path);
    pthread_mutex_unlock(&g_core_options_mutex);
    return ok;
}

void libretro_host_apply_gb_default_options(const char* gb_model_value) {
    pthread_mutex_lock(&g_core_options_mutex);
    (void)libretro_core_options_apply_gb_defaults(core_options_locked(), gb_model_value);
    pthread_mutex_unlock(&g_core_options_mutex);
}

void libretro_host_apply_nds_default_options(void) {
    static const char* const options[][2] = {
        { "melonds_console_mode", "ds" },
        { "melonds_sysfile_mode", "builtin" },          // no BIOS or firmware dumps needed
        { "melonds_boot_mode", "direct" },              // straight into the game
        { "melonds_number_of_screen_layouts", "1" },    // nothing may change the frame shape
        { "melonds_screen_layout1", "top-bottom" },
        { "melonds_screen_gap", "0" },
        { "melonds_render_mode", "software" },
        { "melonds_touch_mode", "touch" },
        { "melonds_show_cursor", "disabled" },
        { "melonds_mic_input", "blow" },
        { "melonds_mic_input_active", "hold" },
        { "melonds_network_mode", "disabled" },
        { "melonds_jit_enable", "disabled" },           // the interpreter runs on every ABI
    };
    pthread_mutex_lock(&g_core_options_mutex);
    for (size_t i = 0; i < sizeof(options) / sizeof(options[0]); i++) {
        (void)libretro_core_options_set_override(core_options_locked(), options[i][0], options[i][1]);
    }
    pthread_mutex_unlock(&g_core_options_mutex);
}

void libretro_host_reset(void) {
    if (g_core_handle && g_is_game_loaded && p_retro_reset) {
        // mGBA re-publishes its memory map from retro_reset, so drop the old regions first:
        // if the core were to republish nothing, stale pointers must not survive.
        libretro_host_clear_memory_regions();
        p_retro_reset();
        reset_nds_lid();  // a DS boots with its lid open
#ifdef DUALDEX_WITH_RCHEEVOS
        ra_bridge_reset(g_ra);
#endif
        libretro_host_clear_audio();
        pokemon_reader_reset();
    }
}

double libretro_host_get_target_fps(void) {
    pthread_mutex_lock(&g_timing_mutex);
    double fps = g_target_fps;
    pthread_mutex_unlock(&g_timing_mutex);
    return fps;
}

double libretro_host_get_sample_rate(void) {
    pthread_mutex_lock(&g_timing_mutex);
    double rate = g_audio_sample_rate;
    pthread_mutex_unlock(&g_timing_mutex);
    return rate;
}

void libretro_host_cleanup(void) {
    libretro_host_unload_core();
    pthread_mutex_lock(&g_core_options_mutex);
    libretro_core_options_reset(&g_core_options);
    g_core_options_ready = false;
    pthread_mutex_unlock(&g_core_options_mutex);
}

void libretro_host_cheat_reset(void) {
    if (p_retro_cheat_reset) {
        p_retro_cheat_reset();
    }
}

void libretro_host_cheat_set(unsigned index, bool enabled, const char* code) {
    /* Reject every cheat_set (including enabled=false) under Hardcore protection:
     * packaged mGBA ignores the enabled flag and still applies the code. */
    if (libretro_host_is_ra_hardcore_protected()) return;
    if (p_retro_cheat_set && code) {
        p_retro_cheat_set(index, enabled, code);
    }
}
