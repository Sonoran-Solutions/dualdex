#include "libretro_host.h"
#ifdef DUALDEX_WITH_RCHEEVOS
#include "ra_bridge.h"
#endif
#include "libretro.h"
#include "gba_memory_map.h"
#include "pokemon_reader.h"
#include "libretro_core_options.h"
#include "libretro_rtc.h"
#include <dlfcn.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <pthread.h>
#include <stdatomic.h>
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
static bool g_is_game_loaded = false;
static _Atomic bool g_ra_hardcore_protected = false;
#ifdef DUALDEX_WITH_RCHEEVOS
static RaBridge* g_ra;
#endif
static _Atomic uint32_t g_current_buttons = 0;
static enum retro_pixel_format g_pixel_format = RETRO_PIXEL_FORMAT_RGB565;
static double g_target_fps = 59.7275;
static double g_audio_sample_rate = 32768.0;
static pthread_mutex_t g_timing_mutex = PTHREAD_MUTEX_INITIALIZER;

// Frontend core options + system/save directories (RETRO_ENVIRONMENT_*VARIABLE*, *CORE_OPTIONS*,
// GET_*_DIRECTORY). Lazily initialized under the mutex so setters work before libretro_host_init.
static LibretroCoreOptionsStore g_core_options;
static bool g_core_options_ready = false;
static pthread_mutex_t g_core_options_mutex = PTHREAD_MUTEX_INITIALIZER;

static LibretroCoreOptionsStore* core_options_locked(void) {
    if (!g_core_options_ready) {
        libretro_core_options_init(&g_core_options);
        // Suppress mGBA's auto-SGB 256x224 border so GB frames stay 160x144.
        libretro_core_options_set_override(&g_core_options, LIBRETRO_MGBA_KEY_SGB_BORDERS, LIBRETRO_MGBA_SGB_BORDERS_OFF);
        g_core_options_ready = true;
    }
    return &g_core_options;
}

// Framebuffer storage (GBA max native resolution 240x160)
#define MAX_FB_WIDTH 512
#define MAX_FB_HEIGHT 512
static uint8_t g_fb_storage[MAX_FB_WIDTH * MAX_FB_HEIGHT * 4];
static EmulatorVideoFrame g_current_frame = {0};
static pthread_mutex_t g_video_mutex = PTHREAD_MUTEX_INITIALIZER;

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

static void capture_memory_map(const struct retro_memory_map* mmap) {
    DualDexGbaRegionTable staged;
    gba_memory_map_clear(&staged);
    if (!mmap) {
        // A core that publishes nothing clears any previously captured regions: stale base
        // pointers from an earlier core state must never survive.
        pthread_mutex_lock(&g_memory_map_mutex);
        gba_memory_map_clear(&g_gba_memory_map);
        pthread_mutex_unlock(&g_memory_map_mutex);
        return;
    }

    if (mmap->descriptors) {
        for (unsigned i = 0; i < mmap->num_descriptors; i++) {
            const struct retro_memory_descriptor* d = &mmap->descriptors[i];
            // Only the descriptor scalars and the region base pointer are retained; the
            // descriptor array itself is owned by the caller and is not kept.
            gba_memory_map_add(
                &staged,
                (const uint8_t*)d->ptr,
                (uint32_t)d->start,
                (d->len > 0xFFFFFFFFu) ? 0xFFFFFFFFu : (uint32_t)d->len,
                (uint32_t)d->select,
                (uint32_t)d->disconnect,
                (d->offset > 0xFFFFFFFFu) ? 0xFFFFFFFFu : (uint32_t)d->offset,
                d->flags
            );
        }
    }

    pthread_mutex_lock(&g_memory_map_mutex);
    g_gba_memory_map = staged;
    pthread_mutex_unlock(&g_memory_map_mutex);
}

size_t libretro_host_get_gba_region_count(void) {
    pthread_mutex_lock(&g_memory_map_mutex);
    size_t n = gba_memory_map_count(&g_gba_memory_map);
    pthread_mutex_unlock(&g_memory_map_mutex);
    return n;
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
    }
    pthread_mutex_unlock(&g_memory_map_mutex);
    return ok;
}

bool libretro_host_read_gba_address(uint32_t address, void* out, size_t length) {
    if (!out || length == 0) return false;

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
static bool read_ra_memory(void* user, uint32_t address, uint8_t* out, size_t length) {
    (void)user;
    return libretro_host_read_gba_address(address, out, length);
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
#else
struct RaBridge* libretro_host_ra_client(bool create) {
    (void)create;
    return NULL;
}

void libretro_host_ra_logout(void) {}

void libretro_host_ra_set_hardcore(bool enabled) {
    (void)enabled;
}
#endif

// Environment callback implementation
static bool core_environment_cb(unsigned cmd, void *data) {
    switch (cmd) {
        case RETRO_ENVIRONMENT_SET_MEMORY_MAPS: {
            // Must return true so the core knows the frontend consumed the map. The
            // descriptors are only valid for the duration of this call.
            capture_memory_map((const struct retro_memory_map*)data);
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

// Video refresh callback implementation
static void core_video_refresh_cb(const void *data, unsigned width, unsigned height, size_t pitch) {
    if (!data || width == 0 || height == 0) return;

    pthread_mutex_lock(&g_video_mutex);

    size_t bpp = (g_pixel_format == RETRO_PIXEL_FORMAT_XRGB8888) ? 4 : 2;
    size_t copy_size = width * height * bpp;
    if (copy_size > sizeof(g_fb_storage)) {
        copy_size = sizeof(g_fb_storage);
    }

    if (pitch == width * bpp) {
        memcpy(g_fb_storage, data, copy_size);
    } else {
        // Handle stride / pitch difference
        const uint8_t *src_row = (const uint8_t *)data;
        uint8_t *dst_row = g_fb_storage;
        size_t row_bytes = width * bpp;
        for (unsigned y = 0; y < height; y++) {
            if ((size_t)(dst_row - g_fb_storage) + row_bytes > sizeof(g_fb_storage)) break;
            memcpy(dst_row, src_row, row_bytes);
            src_row += pitch;
            dst_row += row_bytes;
        }
    }

    g_current_frame.width = width;
    g_current_frame.height = height;
    g_current_frame.pixel_format = (int)g_pixel_format;
    g_current_frame.pitch = width * bpp;
    g_current_frame.pixels = g_fb_storage;

    pthread_mutex_unlock(&g_video_mutex);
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

static int16_t core_input_state_cb(unsigned port, unsigned device, unsigned index, unsigned id) {
    (void)index;
    if (port != 0 || device != RETRO_DEVICE_JOYPAD) return 0;

    uint32_t buttons = atomic_load_explicit(&g_current_buttons, memory_order_acquire);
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

#define RESOLVE_SYM(name) do { \
    p_##name = dlsym(g_core_handle, #name); \
    if (!p_##name) { \
        fprintf(stderr, "Failed to resolve Libretro symbol: %s\n", #name); \
        dlclose(g_core_handle); \
        g_core_handle = NULL; \
        return false; \
    } \
} while(0)

bool libretro_host_init(const char* core_lib_path) {
    if (!core_lib_path) return false;
    if (g_core_handle) return true;

    g_core_handle = dlopen(core_lib_path, RTLD_LAZY | RTLD_LOCAL);
    if (!g_core_handle) {
        fprintf(stderr, "Failed to dlopen core library: %s (error: %s)\n", core_lib_path, dlerror());
        return false;
    }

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

    // Initialize core
    p_retro_set_environment(core_environment_cb);
    p_retro_set_video_refresh(core_video_refresh_cb);
    p_retro_set_audio_sample(core_audio_sample_cb);
    p_retro_set_audio_sample_batch(core_audio_sample_batch_cb);
    p_retro_set_input_poll(core_input_poll_cb);
    p_retro_set_input_state(core_input_state_cb);

    p_retro_init();
    return true;
}

bool libretro_host_unload_rom(void) {
    atomic_store_explicit(&g_ra_hardcore_protected, false, memory_order_release);
#ifdef DUALDEX_WITH_RCHEEVOS
    ra_bridge_unload_game(g_ra);
#endif
    if (!g_core_handle) return false;
    libretro_host_clear_audio();
    if (g_is_game_loaded && p_retro_unload_game) {
        p_retro_unload_game();
        g_is_game_loaded = false;
    }
    // The core frees its RAM when the game is unloaded, so every captured region base pointer
    // is dangling from here on and must never be dereferenced.
    libretro_host_clear_memory_regions();
    pokemon_reader_reset();
    return true;
}

bool libretro_host_load_rom(const char* rom_file_path) {
    if (!g_core_handle || !rom_file_path) return false;

    // Unload any previously loaded ROM before loading a new one
    if (g_is_game_loaded) {
        libretro_host_unload_rom();
    }
    // A fresh load republishes the memory map; start from an empty one so a core that does not
    // publish a map cannot inherit the previous ROM's regions.
    libretro_host_clear_memory_regions();

    FILE* f = fopen(rom_file_path, "rb");
    if (!f) {
        fprintf(stderr, "Failed to open ROM file: %s\n", rom_file_path);
        return false;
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

    if (rd != size) {
        free(data);
        return false;
    }

    struct retro_game_info game_info;
    memset(&game_info, 0, sizeof(game_info));
    game_info.path = rom_file_path;
    game_info.data = data;
    game_info.size = size;

    bool ok = p_retro_load_game(&game_info);
    free(data);

    if (ok) {
        g_is_game_loaded = true;
        p_retro_set_controller_port_device(0, RETRO_DEVICE_JOYPAD);
        if (p_retro_get_system_av_info) {
            struct retro_system_av_info av_info;
            memset(&av_info, 0, sizeof(av_info));
            p_retro_get_system_av_info(&av_info);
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

    size_t copy_size = g_current_frame.pitch * g_current_frame.height;
    if (copy_size > dst_capacity) copy_size = dst_capacity;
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
    if (!g_core_handle || !g_is_game_loaded || !p_retro_get_memory_data) {
        if (out_size) *out_size = 0;
        return NULL;
    }

    void* ptr = p_retro_get_memory_data(RETRO_MEMORY_SYSTEM_RAM);
    size_t sz = p_retro_get_memory_size(RETRO_MEMORY_SYSTEM_RAM);

    // CRITICAL FIX: mGBA's libretro.c has a bug in retro_get_memory_size(RETRO_MEMORY_SYSTEM_RAM)
    // where it returns GB_SIZE_WORKING_RAM (32768) instead of GBA_SIZE_EWRAM (262144).
    // In GBA mode, mGBA's wram pointer always points to the full 256 KB (0x40000 = 262144 bytes) EWRAM block.
    if (ptr && sz < 0x40000) {
        sz = 0x40000;
    }

    if (out_size) *out_size = sz;
    return (uint8_t*)ptr;
}

size_t libretro_host_get_save_ram_size(void) {
    if (!g_core_handle || !g_is_game_loaded || !p_retro_get_memory_size) {
        return 0;
    }
    return p_retro_get_memory_size(RETRO_MEMORY_SAVE_RAM);
}

size_t libretro_host_get_save_state_size(void) {
    if (!g_core_handle || !g_is_game_loaded || !p_retro_serialize_size) {
        return 0;
    }
    return p_retro_serialize_size();
}

bool libretro_host_save_state(const char* save_state_path) {
    if (!g_core_handle || !g_is_game_loaded || !save_state_path || !p_retro_serialize_size || !p_retro_serialize) {
        return false;
    }

    size_t sz = p_retro_serialize_size();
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
    size_t expected_sz = p_retro_serialize_size ? p_retro_serialize_size() : 0;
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

    size_t sz = p_retro_serialize_size();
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

    size_t expected_sz = p_retro_serialize_size ? p_retro_serialize_size() : 0;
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
    return libretro_rtc_load_save_file(save_path, ram, ram_size, rtc, rtc_size, &cls);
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

void libretro_host_reset(void) {
    if (g_core_handle && g_is_game_loaded && p_retro_reset) {
        // mGBA re-publishes its memory map from retro_reset, so drop the old regions first:
        // if the core were to republish nothing, stale pointers must not survive.
        libretro_host_clear_memory_regions();
        p_retro_reset();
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
    libretro_host_unload_rom();
    libretro_host_clear_memory_regions();
    if (g_core_handle && p_retro_deinit) {
        p_retro_deinit();
    }
    if (g_core_handle) {
        dlclose(g_core_handle);
        g_core_handle = NULL;
    }
    // Reset all function pointers to prevent dangling pointer access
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
