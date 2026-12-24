#ifndef DUALDEX_LIBRETRO_CORE_OPTIONS_H
#define DUALDEX_LIBRETRO_CORE_OPTIONS_H

/*
 * Frontend-side libretro core-option and directory store.
 *
 * Handles the v0 (SET_VARIABLES), v1 (SET_CORE_OPTIONS[_INTL]) and v2 (SET_CORE_OPTIONS_V2[_INTL])
 * registration APIs, GET_VARIABLE / GET_VARIABLE_UPDATE queries, and the system/save directory
 * queries. Every table is fixed-capacity: no heap allocation, every string is a bounded owned copy
 * with guaranteed NUL termination. Strings that do not fit are rejected rather than truncated, so
 * a truncated key or value can never be reported to the core.
 *
 * A store is plain data and is not internally synchronized; callers sharing one instance across
 * threads must serialize access (libretro_host.c wraps its global instance in a mutex).
 */

#include <stdbool.h>
#include <stddef.h>

#ifdef __cplusplus
extern "C" {
#endif

#define LIBRETRO_CORE_OPTIONS_MAX 64
#define LIBRETRO_CORE_OPTION_KEY_MAX 128
#define LIBRETRO_CORE_OPTION_VALUE_MAX 256
#define LIBRETRO_CORE_OPTIONS_PATH_MAX 4096

/* Exact option keys/values from upstream mGBA libretro (libretro.c / libretro_core_options.h). */
#define LIBRETRO_MGBA_KEY_GB_MODEL "mgba_gb_model"
#define LIBRETRO_MGBA_KEY_SGB_BORDERS "mgba_sgb_borders"
#define LIBRETRO_MGBA_GB_MODEL_AUTODETECT "Autodetect"
#define LIBRETRO_MGBA_GB_MODEL_DMG "Game Boy"
#define LIBRETRO_MGBA_GB_MODEL_CGB "Game Boy Color"
#define LIBRETRO_MGBA_GB_MODEL_SGB "Super Game Boy"
#define LIBRETRO_MGBA_SGB_BORDERS_OFF "OFF"
#define LIBRETRO_MGBA_SGB_BORDERS_ON "ON"

typedef struct {
    bool used;
    bool has_default;
    bool has_override;
    char key[LIBRETRO_CORE_OPTION_KEY_MAX];
    char default_value[LIBRETRO_CORE_OPTION_VALUE_MAX];
    char override_value[LIBRETRO_CORE_OPTION_VALUE_MAX];
} LibretroCoreOptionEntry;

typedef struct {
    LibretroCoreOptionEntry entries[LIBRETRO_CORE_OPTIONS_MAX];
    bool updated;
    char system_dir[LIBRETRO_CORE_OPTIONS_PATH_MAX];
    char save_dir[LIBRETRO_CORE_OPTIONS_PATH_MAX];
} LibretroCoreOptionsStore;

/* Empty store: no options, no overrides, no directories, not dirty. */
void libretro_core_options_init(LibretroCoreOptionsStore* store);
void libretro_core_options_reset(LibretroCoreOptionsStore* store);

/*
 * Set a frontend override. Overrides take precedence over core defaults and survive later core
 * registrations. Marks the store updated. Returns false (store unchanged) for NULL/empty key,
 * NULL value, a key/value that does not fit, or a full table.
 */
bool libretro_core_options_set_override(LibretroCoreOptionsStore* store, const char* key, const char* value);
void libretro_core_options_clear_overrides(LibretroCoreOptionsStore* store);

/* NULL or "" clears the directory. Returns false (unchanged) if the path does not fit. */
bool libretro_core_options_set_system_dir(LibretroCoreOptionsStore* store, const char* path);
bool libretro_core_options_set_save_dir(LibretroCoreOptionsStore* store, const char* path);

/*
 * GB/GBC defaults for mGBA: mgba_sgb_borders = "OFF" (keeps frames 160x144 on SGB-enhanced carts)
 * and mgba_gb_model = gb_model_value, or "Autodetect" when NULL/empty.
 */
bool libretro_core_options_apply_gb_defaults(LibretroCoreOptionsStore* store, const char* gb_model_value);

/*
 * Effective value for key (override, else core default), or NULL. The pointer refers to storage
 * inside the store and stays valid until the entry is next modified.
 */
const char* libretro_core_options_get(const LibretroCoreOptionsStore* store, const char* key);

/*
 * Environment dispatcher. Sets *out_handled to true and returns the command's result for every
 * option/directory command this module owns; sets *out_handled to false and returns false for
 * every other command.
 */
bool libretro_core_options_handle_env(LibretroCoreOptionsStore* store, unsigned cmd, void* data, bool* out_handled);

#ifdef __cplusplus
}
#endif

#endif /* DUALDEX_LIBRETRO_CORE_OPTIONS_H */
