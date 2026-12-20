#include "libretro_core_options.h"
#include "libretro.h"

#include <string.h>

/* Defensive upper bound on NULL-terminated core definition arrays. */
#define CORE_OPTION_DEFINITIONS_SCAN_MAX 4096u

/* Bounded copy: true only when the whole of src (plus NUL) fits in dst. dst is untouched on failure. */
static bool copy_bounded(char* dst, size_t cap, const char* src, size_t src_len) {
    if (!dst || !src || cap == 0 || src_len >= cap) return false;
    memcpy(dst, src, src_len);
    dst[src_len] = '\0';
    return true;
}

static bool copy_cstr(char* dst, size_t cap, const char* src) {
    if (!src) return false;
    /* strnlen is POSIX, so measure manually within cap to stay pure C11. */
    size_t n = 0;
    while (n < cap && src[n] != '\0') n++;
    return copy_bounded(dst, cap, src, n);
}

static bool key_valid(const char* key) {
    if (!key || key[0] == '\0') return false;
    for (size_t i = 0; i < LIBRETRO_CORE_OPTION_KEY_MAX; i++) {
        if (key[i] == '\0') return true;
    }
    return false;
}

static LibretroCoreOptionEntry* find_entry(LibretroCoreOptionsStore* store, const char* key) {
    for (size_t i = 0; i < LIBRETRO_CORE_OPTIONS_MAX; i++) {
        LibretroCoreOptionEntry* e = &store->entries[i];
        if (e->used && strcmp(e->key, key) == 0) return e;
    }
    return NULL;
}

static LibretroCoreOptionEntry* find_or_add_entry(LibretroCoreOptionsStore* store, const char* key) {
    if (!key_valid(key)) return NULL;
    LibretroCoreOptionEntry* e = find_entry(store, key);
    if (e) return e;
    for (size_t i = 0; i < LIBRETRO_CORE_OPTIONS_MAX; i++) {
        e = &store->entries[i];
        if (!e->used) {
            memset(e, 0, sizeof(*e));
            if (!copy_cstr(e->key, sizeof(e->key), key)) return NULL;
            e->used = true;
            return e;
        }
    }
    return NULL;
}

/* A slot with neither a core default nor a frontend override carries no information. */
static void release_if_empty(LibretroCoreOptionEntry* e) {
    if (e->used && !e->has_default && !e->has_override) memset(e, 0, sizeof(*e));
}

/* A new core registration replaces the previously declared option set; overrides are kept. */
static void begin_registration(LibretroCoreOptionsStore* store) {
    for (size_t i = 0; i < LIBRETRO_CORE_OPTIONS_MAX; i++) {
        LibretroCoreOptionEntry* e = &store->entries[i];
        e->has_default = false;
        e->default_value[0] = '\0';
        release_if_empty(e);
    }
}

static void register_default(LibretroCoreOptionsStore* store, const char* key, const char* value, size_t value_len) {
    if (!value || value_len == 0) return;
    LibretroCoreOptionEntry* e = find_or_add_entry(store, key);
    if (!e) return; /* invalid key or full table: the core falls back to its own default */
    if (copy_bounded(e->default_value, sizeof(e->default_value), value, value_len)) {
        e->has_default = true;
    } else {
        release_if_empty(e);
    }
}

static size_t cstr_len_max(const char* s, size_t max) {
    size_t n = 0;
    while (n < max && s[n] != '\0') n++;
    return n;
}

/* "Human desc; val1|val2|..." -> first value. Returns false for malformed strings. */
static bool parse_v0_default(const char* spec, const char** out_value, size_t* out_len) {
    if (!spec) return false;
    const char* semi = strchr(spec, ';');
    if (!semi) return false;
    const char* p = semi + 1;
    while (*p == ' ') p++;
    size_t n = 0;
    while (p[n] != '\0' && p[n] != '|') n++;
    if (n == 0) return false;
    *out_value = p;
    *out_len = n;
    return true;
}

static bool handle_set_variables(LibretroCoreOptionsStore* store, const struct retro_variable* vars) {
    if (!vars) return false;
    begin_registration(store);
    for (unsigned i = 0; i < CORE_OPTION_DEFINITIONS_SCAN_MAX && vars[i].key; i++) {
        const char* value = NULL;
        size_t len = 0;
        if (parse_v0_default(vars[i].value, &value, &len)) {
            register_default(store, vars[i].key, value, len);
        }
    }
    return true;
}

/* Declared default if it is one of the listed values, else values[0] (libretro frontend rule). */
static const char* pick_default(const struct retro_core_option_value* values, const char* default_value) {
    if (default_value && default_value[0] != '\0') {
        for (unsigned v = 0; v < RETRO_NUM_CORE_OPTION_VALUES_MAX && values[v].value; v++) {
            if (strcmp(values[v].value, default_value) == 0) return default_value;
        }
    }
    return values[0].value;
}

static bool handle_set_core_options_v1(LibretroCoreOptionsStore* store, const struct retro_core_option_definition* defs) {
    if (!defs) return false;
    begin_registration(store);
    for (unsigned i = 0; i < CORE_OPTION_DEFINITIONS_SCAN_MAX && defs[i].key; i++) {
        const char* value = pick_default(defs[i].values, defs[i].default_value);
        if (value) register_default(store, defs[i].key, value, cstr_len_max(value, LIBRETRO_CORE_OPTION_VALUE_MAX));
    }
    return true;
}

static bool handle_set_core_options_v2(LibretroCoreOptionsStore* store, const struct retro_core_options_v2* opts) {
    if (!opts || !opts->definitions) return false;
    const struct retro_core_option_v2_definition* defs = opts->definitions;
    begin_registration(store);
    for (unsigned i = 0; i < CORE_OPTION_DEFINITIONS_SCAN_MAX && defs[i].key; i++) {
        const char* value = pick_default(defs[i].values, defs[i].default_value);
        if (value) register_default(store, defs[i].key, value, cstr_len_max(value, LIBRETRO_CORE_OPTION_VALUE_MAX));
    }
    return true;
}

static bool handle_get_variable(LibretroCoreOptionsStore* store, struct retro_variable* var) {
    if (!var) return false;
    const char* value = key_valid(var->key) ? libretro_core_options_get(store, var->key) : NULL;
    var->value = value;
    return value != NULL;
}

static bool handle_get_dir(const char* dir, const char** out) {
    if (!out) return false;
    if (dir[0] == '\0') {
        *out = NULL;
        return false;
    }
    *out = dir;
    return true;
}

void libretro_core_options_init(LibretroCoreOptionsStore* store) {
    if (store) memset(store, 0, sizeof(*store));
}

void libretro_core_options_reset(LibretroCoreOptionsStore* store) {
    libretro_core_options_init(store);
}

bool libretro_core_options_set_override(LibretroCoreOptionsStore* store, const char* key, const char* value) {
    if (!store || !value) return false;
    size_t len = cstr_len_max(value, LIBRETRO_CORE_OPTION_VALUE_MAX);
    if (len >= LIBRETRO_CORE_OPTION_VALUE_MAX) return false;
    LibretroCoreOptionEntry* e = find_or_add_entry(store, key);
    if (!e) return false;
    if (!copy_bounded(e->override_value, sizeof(e->override_value), value, len)) {
        release_if_empty(e);
        return false;
    }
    e->has_override = true;
    store->updated = true;
    return true;
}

void libretro_core_options_clear_overrides(LibretroCoreOptionsStore* store) {
    if (!store) return;
    for (size_t i = 0; i < LIBRETRO_CORE_OPTIONS_MAX; i++) {
        LibretroCoreOptionEntry* e = &store->entries[i];
        if (e->used && e->has_override) {
            e->has_override = false;
            e->override_value[0] = '\0';
            store->updated = true;
            release_if_empty(e);
        }
    }
}

static bool set_dir(char* dst, const char* path) {
    if (!path || path[0] == '\0') {
        dst[0] = '\0';
        return true;
    }
    return copy_cstr(dst, LIBRETRO_CORE_OPTIONS_PATH_MAX, path);
}

bool libretro_core_options_set_system_dir(LibretroCoreOptionsStore* store, const char* path) {
    return store && set_dir(store->system_dir, path);
}

bool libretro_core_options_set_save_dir(LibretroCoreOptionsStore* store, const char* path) {
    return store && set_dir(store->save_dir, path);
}

bool libretro_core_options_apply_gb_defaults(LibretroCoreOptionsStore* store, const char* gb_model_value) {
    const char* model = (gb_model_value && gb_model_value[0] != '\0') ? gb_model_value : LIBRETRO_MGBA_GB_MODEL_AUTODETECT;
    bool ok = libretro_core_options_set_override(store, LIBRETRO_MGBA_KEY_SGB_BORDERS, LIBRETRO_MGBA_SGB_BORDERS_OFF);
    ok = libretro_core_options_set_override(store, LIBRETRO_MGBA_KEY_GB_MODEL, model) && ok;
    return ok;
}

const char* libretro_core_options_get(const LibretroCoreOptionsStore* store, const char* key) {
    if (!store || !key_valid(key)) return NULL;
    for (size_t i = 0; i < LIBRETRO_CORE_OPTIONS_MAX; i++) {
        const LibretroCoreOptionEntry* e = &store->entries[i];
        if (!e->used || strcmp(e->key, key) != 0) continue;
        if (e->has_override) return e->override_value;
        if (e->has_default) return e->default_value;
        return NULL;
    }
    return NULL;
}

bool libretro_core_options_handle_env(LibretroCoreOptionsStore* store, unsigned cmd, void* data, bool* out_handled) {
    bool handled = true;
    bool result = false;
    switch (cmd) {
        case RETRO_ENVIRONMENT_GET_CORE_OPTIONS_VERSION:
            if (data) {
                *(unsigned*)data = 2u;
                result = true;
            }
            break;
        case RETRO_ENVIRONMENT_SET_VARIABLES:
            result = store && handle_set_variables(store, (const struct retro_variable*)data);
            break;
        case RETRO_ENVIRONMENT_SET_CORE_OPTIONS:
            result = store && handle_set_core_options_v1(store, (const struct retro_core_option_definition*)data);
            break;
        case RETRO_ENVIRONMENT_SET_CORE_OPTIONS_INTL: {
            const struct retro_core_options_intl* intl = (const struct retro_core_options_intl*)data;
            result = store && intl && handle_set_core_options_v1(store, intl->us);
            break;
        }
        case RETRO_ENVIRONMENT_SET_CORE_OPTIONS_V2:
            result = store && handle_set_core_options_v2(store, (const struct retro_core_options_v2*)data);
            break;
        case RETRO_ENVIRONMENT_SET_CORE_OPTIONS_V2_INTL: {
            const struct retro_core_options_v2_intl* intl = (const struct retro_core_options_v2_intl*)data;
            result = store && intl && handle_set_core_options_v2(store, intl->us);
            break;
        }
        case RETRO_ENVIRONMENT_GET_VARIABLE:
            if (!store) {
                if (data) ((struct retro_variable*)data)->value = NULL;
                break;
            }
            result = handle_get_variable(store, (struct retro_variable*)data);
            break;
        case RETRO_ENVIRONMENT_GET_VARIABLE_UPDATE:
            if (data) {
                bool* updated = (bool*)data;
                *updated = store ? store->updated : false;
                if (store) store->updated = false;
                result = true;
            }
            break;
        case RETRO_ENVIRONMENT_GET_SYSTEM_DIRECTORY:
            if (!store) {
                if (data) *(const char**)data = NULL;
                break;
            }
            result = handle_get_dir(store->system_dir, (const char**)data);
            break;
        case RETRO_ENVIRONMENT_GET_SAVE_DIRECTORY:
            if (!store) {
                if (data) *(const char**)data = NULL;
                break;
            }
            result = handle_get_dir(store->save_dir, (const char**)data);
            break;
        default:
            handled = false;
            break;
    }
    if (out_handled) *out_handled = handled;
    return result;
}
