/*
 * ROM-free host tests for libretro_core_options.c and libretro_rtc.c.
 * All save files are synthetic and live in a mkdtemp directory removed on exit.
 */
#define _POSIX_C_SOURCE 200809L

#include "libretro.h"
#include "libretro_core_options.h"
#include "libretro_rtc.h"

#include <dirent.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

static int g_failures = 0;
static int g_checks = 0;
static char g_dir[256];

#define CHECK(cond) do { \
    g_checks++; \
    if (!(cond)) { \
        g_failures++; \
        fprintf(stderr, "FAIL %s:%d: %s\n", __FILE__, __LINE__, #cond); \
    } \
} while (0)

#define SRAM_GB 32768u
#define RTC_MGBA 48u
#define FLASH_1M 131072u

/* ---------------------------------------------------------------- helpers */

static void path_in_dir(char* out, size_t cap, const char* name) {
    snprintf(out, cap, "%s/%s", g_dir, name);
}

static void fill_pattern(uint8_t* p, size_t n, uint8_t seed) {
    for (size_t i = 0; i < n; i++) p[i] = (uint8_t)(seed + i * 31u + (i >> 8));
}

static bool write_file(const char* path, const uint8_t* data, size_t n) {
    FILE* f = fopen(path, "wb");
    if (!f) return false;
    bool ok = fwrite(data, 1, n, f) == n;
    return (fclose(f) == 0) && ok;
}

/* Reads up to cap bytes; returns the file size or -1. */
static long read_file(const char* path, uint8_t* out, size_t cap) {
    FILE* f = fopen(path, "rb");
    if (!f) return -1;
    size_t n = fread(out, 1, cap, f);
    int extra = fgetc(f);
    fclose(f);
    return extra == EOF ? (long)n : -1;
}

static bool file_exists(const char* path) {
    struct stat st;
    return stat(path, &st) == 0;
}

static int count_entries_containing(const char* needle) {
    DIR* d = opendir(g_dir);
    if (!d) return -1;
    int n = 0;
    struct dirent* e;
    while ((e = readdir(d)) != NULL) {
        if (strstr(e->d_name, needle)) n++;
    }
    closedir(d);
    return n;
}

static void clear_dir(void) {
    DIR* d = opendir(g_dir);
    if (!d) return;
    struct dirent* e;
    char p[512];
    while ((e = readdir(d)) != NULL) {
        if (strcmp(e->d_name, ".") == 0 || strcmp(e->d_name, "..") == 0) continue;
        snprintf(p, sizeof(p), "%s/%s", g_dir, e->d_name);
        unlink(p);
    }
    closedir(d);
}

static bool all_bytes(const uint8_t* p, size_t n, uint8_t v) {
    for (size_t i = 0; i < n; i++) if (p[i] != v) return false;
    return true;
}

static const char* get_var(LibretroCoreOptionsStore* s, const char* key, bool* out_ok) {
    struct retro_variable var = { key, "sentinel" };
    bool handled = false;
    *out_ok = libretro_core_options_handle_env(s, RETRO_ENVIRONMENT_GET_VARIABLE, &var, &handled);
    CHECK(handled);
    return var.value;
}

static bool get_update(LibretroCoreOptionsStore* s) {
    bool updated = false, handled = false;
    CHECK(libretro_core_options_handle_env(s, RETRO_ENVIRONMENT_GET_VARIABLE_UPDATE, &updated, &handled));
    CHECK(handled);
    return updated;
}

/* ------------------------------------------------------------ core options */

static LibretroCoreOptionsStore g_store_a;
static LibretroCoreOptionsStore g_store_b;

static void test_version_and_unhandled(void) {
    LibretroCoreOptionsStore* s = &g_store_a;
    libretro_core_options_init(s);
    unsigned version = 0;
    bool handled = false;
    CHECK(libretro_core_options_handle_env(s, RETRO_ENVIRONMENT_GET_CORE_OPTIONS_VERSION, &version, &handled));
    CHECK(handled && version == 2u);
    CHECK(!libretro_core_options_handle_env(s, RETRO_ENVIRONMENT_GET_CORE_OPTIONS_VERSION, NULL, &handled));
    CHECK(handled);
    CHECK(!libretro_core_options_handle_env(s, RETRO_ENVIRONMENT_SET_PIXEL_FORMAT, NULL, &handled));
    CHECK(!handled);
}

static void test_v0_set_variables(void) {
    LibretroCoreOptionsStore* s = &g_store_a;
    libretro_core_options_init(s);
    const struct retro_variable vars[] = {
        { "mgba_sgb_borders", "Use Super Game Boy borders; ON|OFF" },
        { "core_frameskip", "Frameskip;0|1|2" },        /* no space after ';' */
        { "core_malformed", "No separator here" },
        { "core_empty", "Desc; |x" },
        { "core_single", "Desc; only" },
        { NULL, NULL },
    };
    bool handled = false, ok = false;
    CHECK(libretro_core_options_handle_env(s, RETRO_ENVIRONMENT_SET_VARIABLES, (void*)vars, &handled));
    CHECK(handled);

    const char* v = get_var(s, "mgba_sgb_borders", &ok);
    CHECK(ok && v && strcmp(v, "ON") == 0);
    v = get_var(s, "core_frameskip", &ok);
    CHECK(ok && v && strcmp(v, "0") == 0);
    v = get_var(s, "core_single", &ok);
    CHECK(ok && v && strcmp(v, "only") == 0);
    v = get_var(s, "core_malformed", &ok);
    CHECK(!ok && v == NULL);
    v = get_var(s, "core_empty", &ok);
    CHECK(!ok && v == NULL);
    v = get_var(s, "unknown_key", &ok);
    CHECK(!ok && v == NULL);

    /* NULL inputs fail closed without crashing. */
    CHECK(!libretro_core_options_handle_env(s, RETRO_ENVIRONMENT_SET_VARIABLES, NULL, &handled));
    CHECK(!libretro_core_options_handle_env(s, RETRO_ENVIRONMENT_GET_VARIABLE, NULL, &handled));
    struct retro_variable null_key = { NULL, "x" };
    CHECK(!libretro_core_options_handle_env(s, RETRO_ENVIRONMENT_GET_VARIABLE, &null_key, &handled));
    CHECK(null_key.value == NULL);
}

static void test_v1_core_options(void) {
    LibretroCoreOptionsStore* s = &g_store_a;
    libretro_core_options_init(s);
    static struct retro_core_option_definition defs[4];
    memset(defs, 0, sizeof(defs));
    defs[0].key = "mgba_gb_model";
    defs[0].values[0].value = "Autodetect";
    defs[0].values[1].value = "Game Boy";
    defs[0].values[2].value = "Game Boy Color";
    defs[0].default_value = "Game Boy";
    defs[1].key = "v1_null_default";
    defs[1].values[0].value = "first";
    defs[1].values[1].value = "second";
    defs[1].default_value = NULL;
    defs[2].key = "v1_bad_default";
    defs[2].values[0].value = "alpha";
    defs[2].default_value = "not-listed";
    bool handled = false, ok = false;
    CHECK(libretro_core_options_handle_env(s, RETRO_ENVIRONMENT_SET_CORE_OPTIONS, defs, &handled) && handled);
    const char* v = get_var(s, "mgba_gb_model", &ok);
    CHECK(ok && v && strcmp(v, "Game Boy") == 0);
    v = get_var(s, "v1_null_default", &ok);
    CHECK(ok && v && strcmp(v, "first") == 0);
    v = get_var(s, "v1_bad_default", &ok);
    CHECK(ok && v && strcmp(v, "alpha") == 0);

    /* INTL delegates to .us */
    libretro_core_options_init(s);
    struct retro_core_options_intl intl = { defs, NULL };
    CHECK(libretro_core_options_handle_env(s, RETRO_ENVIRONMENT_SET_CORE_OPTIONS_INTL, &intl, &handled) && handled);
    v = get_var(s, "mgba_gb_model", &ok);
    CHECK(ok && v && strcmp(v, "Game Boy") == 0);
    struct retro_core_options_intl intl_null = { NULL, NULL };
    CHECK(!libretro_core_options_handle_env(s, RETRO_ENVIRONMENT_SET_CORE_OPTIONS_INTL, &intl_null, &handled));
}

static struct retro_core_option_v2_definition g_v2_defs[4];

static void build_v2_defs(void) {
    memset(g_v2_defs, 0, sizeof(g_v2_defs));
    g_v2_defs[0].key = "mgba_sgb_borders";
    g_v2_defs[0].values[0].value = "ON";
    g_v2_defs[0].values[1].value = "OFF";
    g_v2_defs[0].default_value = "ON";
    g_v2_defs[1].key = "mgba_gb_model";
    g_v2_defs[1].values[0].value = "Autodetect";
    g_v2_defs[1].values[1].value = "Game Boy";
    g_v2_defs[1].values[2].value = "Super Game Boy";
    g_v2_defs[1].values[3].value = "Game Boy Color";
    g_v2_defs[1].default_value = "Autodetect";
    g_v2_defs[2].key = "v2_null_default";
    g_v2_defs[2].values[0].value = "zero";
    g_v2_defs[2].default_value = NULL;
}

static void test_v2_and_override_precedence(void) {
    LibretroCoreOptionsStore* s = &g_store_a;
    libretro_core_options_init(s);
    build_v2_defs();
    struct retro_core_options_v2 v2 = { NULL, g_v2_defs };
    bool handled = false, ok = false;

    CHECK(!get_update(s));
    CHECK(libretro_core_options_handle_env(s, RETRO_ENVIRONMENT_SET_CORE_OPTIONS_V2, &v2, &handled) && handled);
    const char* v = get_var(s, "mgba_sgb_borders", &ok);
    CHECK(ok && v && strcmp(v, "ON") == 0);
    v = get_var(s, "v2_null_default", &ok);
    CHECK(ok && v && strcmp(v, "zero") == 0);

    /* Overrides win and raise the update flag exactly once. */
    CHECK(libretro_core_options_apply_gb_defaults(s, LIBRETRO_MGBA_GB_MODEL_DMG));
    CHECK(get_update(s));
    CHECK(!get_update(s));
    v = get_var(s, "mgba_sgb_borders", &ok);
    CHECK(ok && v && strcmp(v, LIBRETRO_MGBA_SGB_BORDERS_OFF) == 0);
    v = get_var(s, "mgba_gb_model", &ok);
    CHECK(ok && v && strcmp(v, "Game Boy") == 0);

    /* Overrides survive the core re-registering (v2, intl v2 and v0). */
    CHECK(libretro_core_options_handle_env(s, RETRO_ENVIRONMENT_SET_CORE_OPTIONS_V2, &v2, &handled));
    v = get_var(s, "mgba_gb_model", &ok);
    CHECK(ok && v && strcmp(v, "Game Boy") == 0);
    CHECK(libretro_core_options_set_override(s, "mgba_gb_model", LIBRETRO_MGBA_GB_MODEL_CGB));
    CHECK(get_update(s));
    struct retro_core_options_v2_intl intl = { &v2, NULL };
    CHECK(libretro_core_options_handle_env(s, RETRO_ENVIRONMENT_SET_CORE_OPTIONS_V2_INTL, &intl, &handled) && handled);
    v = get_var(s, "mgba_gb_model", &ok);
    CHECK(ok && v && strcmp(v, "Game Boy Color") == 0);
    const struct retro_variable vars[] = {
        { "mgba_sgb_borders", "SGB borders; ON|OFF" },
        { "mgba_gb_model", "Model; Autodetect|Game Boy|Game Boy Color" },
        { NULL, NULL },
    };
    CHECK(libretro_core_options_handle_env(s, RETRO_ENVIRONMENT_SET_VARIABLES, (void*)vars, &handled));
    v = get_var(s, "mgba_sgb_borders", &ok);
    CHECK(ok && v && strcmp(v, "OFF") == 0);
    v = get_var(s, "mgba_gb_model", &ok);
    CHECK(ok && v && strcmp(v, "Game Boy Color") == 0);
    /* The v0 re-registration replaced the v2 option set. */
    v = get_var(s, "v2_null_default", &ok);
    CHECK(!ok && v == NULL);

    /* Clearing overrides restores core defaults and flags an update. */
    libretro_core_options_clear_overrides(s);
    CHECK(get_update(s));
    v = get_var(s, "mgba_sgb_borders", &ok);
    CHECK(ok && v && strcmp(v, "ON") == 0);

    /* NULL model -> Autodetect; override before any registration is still visible. */
    libretro_core_options_init(s);
    CHECK(libretro_core_options_apply_gb_defaults(s, NULL));
    v = get_var(s, "mgba_gb_model", &ok);
    CHECK(ok && v && strcmp(v, LIBRETRO_MGBA_GB_MODEL_AUTODETECT) == 0);
    CHECK(libretro_core_options_apply_gb_defaults(s, ""));
    v = get_var(s, "mgba_gb_model", &ok);
    CHECK(ok && v && strcmp(v, "Autodetect") == 0);
    CHECK(strcmp(LIBRETRO_MGBA_GB_MODEL_SGB, "Super Game Boy") == 0);
    CHECK(strcmp(LIBRETRO_MGBA_SGB_BORDERS_ON, "ON") == 0);

    /* Independent instances do not share state. */
    libretro_core_options_init(&g_store_b);
    v = get_var(&g_store_b, "mgba_gb_model", &ok);
    CHECK(!ok && v == NULL);
}

static void test_bounds(void) {
    LibretroCoreOptionsStore* s = &g_store_a;
    libretro_core_options_init(s);
    char long_key[LIBRETRO_CORE_OPTION_KEY_MAX + 8];
    memset(long_key, 'k', sizeof(long_key) - 1);
    long_key[sizeof(long_key) - 1] = '\0';
    CHECK(!libretro_core_options_set_override(s, long_key, "v"));
    char long_val[LIBRETRO_CORE_OPTION_VALUE_MAX + 8];
    memset(long_val, 'v', sizeof(long_val) - 1);
    long_val[sizeof(long_val) - 1] = '\0';
    CHECK(!libretro_core_options_set_override(s, "k", long_val));
    CHECK(!libretro_core_options_set_override(s, "", "v"));
    CHECK(!libretro_core_options_set_override(s, NULL, "v"));
    CHECK(!libretro_core_options_set_override(s, "k", NULL));
    CHECK(libretro_core_options_get(s, "k") == NULL);

    char key[32];
    for (int i = 0; i < LIBRETRO_CORE_OPTIONS_MAX; i++) {
        snprintf(key, sizeof(key), "opt_%d", i);
        CHECK(libretro_core_options_set_override(s, key, "x"));
    }
    CHECK(!libretro_core_options_set_override(s, "one_too_many", "x"));
    CHECK(libretro_core_options_set_override(s, "opt_3", "replaced")); /* existing key still updatable */
    CHECK(strcmp(libretro_core_options_get(s, "opt_3"), "replaced") == 0);
}

static void test_directories(void) {
    LibretroCoreOptionsStore* s = &g_store_a;
    libretro_core_options_init(s);
    bool handled = false;
    const char* out = "sentinel";
    CHECK(!libretro_core_options_handle_env(s, RETRO_ENVIRONMENT_GET_SYSTEM_DIRECTORY, &out, &handled));
    CHECK(handled && out == NULL);
    out = "sentinel";
    CHECK(!libretro_core_options_handle_env(s, RETRO_ENVIRONMENT_GET_SAVE_DIRECTORY, &out, &handled));
    CHECK(handled && out == NULL);
    CHECK(!libretro_core_options_handle_env(s, RETRO_ENVIRONMENT_GET_SAVE_DIRECTORY, NULL, &handled));

    CHECK(libretro_core_options_set_system_dir(s, "/data/app/files/system"));
    CHECK(libretro_core_options_set_save_dir(s, "/data/app/files/saves"));
    CHECK(libretro_core_options_handle_env(s, RETRO_ENVIRONMENT_GET_SYSTEM_DIRECTORY, &out, &handled));
    CHECK(out && strcmp(out, "/data/app/files/system") == 0);
    CHECK(libretro_core_options_handle_env(s, RETRO_ENVIRONMENT_GET_SAVE_DIRECTORY, &out, &handled));
    CHECK(out && strcmp(out, "/data/app/files/saves") == 0);

    char huge[LIBRETRO_CORE_OPTIONS_PATH_MAX + 4];
    memset(huge, 'p', sizeof(huge) - 1);
    huge[sizeof(huge) - 1] = '\0';
    CHECK(!libretro_core_options_set_save_dir(s, huge));
    CHECK(libretro_core_options_handle_env(s, RETRO_ENVIRONMENT_GET_SAVE_DIRECTORY, &out, &handled));
    CHECK(out && strcmp(out, "/data/app/files/saves") == 0); /* unchanged */

    CHECK(libretro_core_options_set_save_dir(s, NULL));
    out = "sentinel";
    CHECK(!libretro_core_options_handle_env(s, RETRO_ENVIRONMENT_GET_SAVE_DIRECTORY, &out, &handled));
    CHECK(out == NULL);
}

/* ------------------------------------------------------------------- RTC */

static void test_classify(void) {
    CHECK(libretro_rtc_classify_save_size(SRAM_GB, SRAM_GB, 0) == LIBRETRO_SAVE_CLASS_PURE_SRAM);
    CHECK(libretro_rtc_classify_save_size(SRAM_GB, SRAM_GB, RTC_MGBA) == LIBRETRO_SAVE_CLASS_PURE_SRAM);
    CHECK(libretro_rtc_classify_save_size(SRAM_GB + 44, SRAM_GB, RTC_MGBA) == LIBRETRO_SAVE_CLASS_SRAM_PLUS_RTC_44);
    CHECK(libretro_rtc_classify_save_size(SRAM_GB + 48, SRAM_GB, RTC_MGBA) == LIBRETRO_SAVE_CLASS_SRAM_PLUS_RTC_48);
    CHECK(libretro_rtc_classify_save_size(SRAM_GB + 44, SRAM_GB, 44) == LIBRETRO_SAVE_CLASS_SRAM_PLUS_RTC_44);
    CHECK(libretro_rtc_classify_save_size(SRAM_GB + 48, SRAM_GB, 44) == LIBRETRO_SAVE_CLASS_UNKNOWN);
    CHECK(libretro_rtc_classify_save_size(SRAM_GB + 16, SRAM_GB, 16) == LIBRETRO_SAVE_CLASS_SRAM_PLUS_RTC_EXACT);
    CHECK(libretro_rtc_classify_save_size(SRAM_GB + 44, SRAM_GB, 16) == LIBRETRO_SAVE_CLASS_UNKNOWN);
    CHECK(libretro_rtc_classify_save_size(SRAM_GB + 17, SRAM_GB, RTC_MGBA) == LIBRETRO_SAVE_CLASS_UNKNOWN);
    CHECK(libretro_rtc_classify_save_size(SRAM_GB + 48, SRAM_GB, 0) == LIBRETRO_SAVE_CLASS_UNKNOWN);
    CHECK(libretro_rtc_classify_save_size(SRAM_GB + 44, SRAM_GB, 0) == LIBRETRO_SAVE_CLASS_UNKNOWN);
    CHECK(libretro_rtc_classify_save_size(0, SRAM_GB, RTC_MGBA) == LIBRETRO_SAVE_CLASS_UNKNOWN);
    CHECK(libretro_rtc_classify_save_size(100, SRAM_GB, RTC_MGBA) == LIBRETRO_SAVE_CLASS_UNKNOWN);
    CHECK(libretro_rtc_classify_save_size(0, 0, 0) == LIBRETRO_SAVE_CLASS_UNKNOWN);
    CHECK(libretro_rtc_classify_save_size(SIZE_MAX, SRAM_GB, RTC_MGBA) == LIBRETRO_SAVE_CLASS_UNKNOWN);
    CHECK(libretro_rtc_classify_save_size(FLASH_1M, FLASH_1M, 0) == LIBRETRO_SAVE_CLASS_PURE_SRAM);
    CHECK(libretro_rtc_classify_save_size(FLASH_1M + 48, FLASH_1M, 0) == LIBRETRO_SAVE_CLASS_UNKNOWN);
}

/* mGBA-style contiguous savedata: SRAM immediately followed by the RTC block. */
static uint8_t g_core_buf[FLASH_1M + RTC_MGBA];
static uint8_t g_rtc_disjoint[RTC_MGBA];
static uint8_t g_file[FLASH_1M + 256];
static uint8_t g_readback[FLASH_1M + 256];

static void test_load_pure_sram(void) {
    char path[512];
    path_in_dir(path, sizeof(path), "pure.sav");
    fill_pattern(g_file, SRAM_GB, 7);
    CHECK(write_file(path, g_file, SRAM_GB));

    LibretroSaveClassification cls = LIBRETRO_SAVE_CLASS_UNKNOWN;
    memset(g_core_buf, 0xAA, sizeof(g_core_buf));
    CHECK(libretro_rtc_load_save_file(path, g_core_buf, SRAM_GB, NULL, 0, &cls));
    CHECK(cls == LIBRETRO_SAVE_CLASS_PURE_SRAM);
    CHECK(memcmp(g_core_buf, g_file, SRAM_GB) == 0);
    CHECK(all_bytes(g_core_buf + SRAM_GB, RTC_MGBA, 0xAA)); /* no RTC buffer -> untouched */

    memset(g_core_buf, 0xAA, sizeof(g_core_buf));
    CHECK(libretro_rtc_load_save_file(path, g_core_buf, SRAM_GB, g_core_buf + SRAM_GB, RTC_MGBA, &cls));
    CHECK(cls == LIBRETRO_SAVE_CLASS_PURE_SRAM);
    CHECK(memcmp(g_core_buf, g_file, SRAM_GB) == 0);
    CHECK(all_bytes(g_core_buf + SRAM_GB, RTC_MGBA, 0x00)); /* stale RTC bytes cleared */

    /* Missing file: false, untouched, no backup. */
    path_in_dir(path, sizeof(path), "missing.sav");
    memset(g_core_buf, 0x5A, sizeof(g_core_buf));
    CHECK(!libretro_rtc_load_save_file(path, g_core_buf, SRAM_GB, g_core_buf + SRAM_GB, RTC_MGBA, &cls));
    CHECK(cls == LIBRETRO_SAVE_CLASS_UNKNOWN);
    CHECK(all_bytes(g_core_buf, SRAM_GB + RTC_MGBA, 0x5A));
    CHECK(count_entries_containing(".bak") == 0);

    /* Overlapping SRAM/RTC ranges are rejected. */
    path_in_dir(path, sizeof(path), "pure.sav");
    CHECK(!libretro_rtc_load_save_file(path, g_core_buf, SRAM_GB, g_core_buf + 16, RTC_MGBA, &cls));
    clear_dir();
}

static void test_load_rtc44(void) {
    char path[512];
    path_in_dir(path, sizeof(path), "vba.sav");
    fill_pattern(g_file, SRAM_GB + 44, 11);
    CHECK(write_file(path, g_file, SRAM_GB + 44));

    /* Contiguous (mGBA layout). */
    LibretroSaveClassification cls = LIBRETRO_SAVE_CLASS_UNKNOWN;
    memset(g_core_buf, 0xEE, sizeof(g_core_buf));
    CHECK(libretro_rtc_load_save_file(path, g_core_buf, SRAM_GB, g_core_buf + SRAM_GB, RTC_MGBA, &cls));
    CHECK(cls == LIBRETRO_SAVE_CLASS_SRAM_PLUS_RTC_44);
    CHECK(memcmp(g_core_buf, g_file, SRAM_GB) == 0);
    CHECK(memcmp(g_core_buf + SRAM_GB, g_file + SRAM_GB, 44) == 0);
    CHECK(all_bytes(g_core_buf + SRAM_GB + 44, 4, 0x00));
    CHECK(all_bytes(g_core_buf + SRAM_GB + RTC_MGBA, 16, 0xEE)); /* nothing written past RTC */

    /* Disjoint buffers. */
    memset(g_core_buf, 0xEE, sizeof(g_core_buf));
    memset(g_rtc_disjoint, 0xEE, sizeof(g_rtc_disjoint));
    CHECK(libretro_rtc_load_save_file(path, g_core_buf, SRAM_GB, g_rtc_disjoint, RTC_MGBA, &cls));
    CHECK(cls == LIBRETRO_SAVE_CLASS_SRAM_PLUS_RTC_44);
    CHECK(memcmp(g_core_buf, g_file, SRAM_GB) == 0);
    CHECK(all_bytes(g_core_buf + SRAM_GB, RTC_MGBA, 0xEE));
    CHECK(memcmp(g_rtc_disjoint, g_file + SRAM_GB, 44) == 0);
    CHECK(all_bytes(g_rtc_disjoint + 44, 4, 0x00));
    clear_dir();
}

static void test_rtc48_roundtrip(void) {
    char path[512];
    path_in_dir(path, sizeof(path), "crystal.sav");
    fill_pattern(g_file, SRAM_GB + RTC_MGBA, 23);
    CHECK(write_file(path, g_file, SRAM_GB + RTC_MGBA));

    LibretroSaveClassification cls = LIBRETRO_SAVE_CLASS_UNKNOWN;
    memset(g_core_buf, 0, sizeof(g_core_buf));
    CHECK(libretro_rtc_load_save_file(path, g_core_buf, SRAM_GB, g_core_buf + SRAM_GB, RTC_MGBA, &cls));
    CHECK(cls == LIBRETRO_SAVE_CLASS_SRAM_PLUS_RTC_48);
    CHECK(memcmp(g_core_buf, g_file, SRAM_GB + RTC_MGBA) == 0);

    /* Mutate, flush, verify byte-for-byte and no temp leftovers. */
    g_core_buf[0] ^= 0xFF;
    g_core_buf[SRAM_GB + 47] ^= 0xFF;
    CHECK(libretro_rtc_flush_save_file(path, g_core_buf, SRAM_GB, g_core_buf + SRAM_GB, RTC_MGBA));
    CHECK(read_file(path, g_readback, sizeof(g_readback)) == (long)(SRAM_GB + RTC_MGBA));
    CHECK(memcmp(g_readback, g_core_buf, SRAM_GB + RTC_MGBA) == 0);
    CHECK(count_entries_containing(".tmp.") == 0);
    CHECK(count_entries_containing(".bak") == 0); /* recognized file -> no backup */

    /* Upgrading a 44-byte VBA save to the 48-byte layout needs no backup either. */
    fill_pattern(g_file, SRAM_GB + 44, 5);
    CHECK(write_file(path, g_file, SRAM_GB + 44));
    CHECK(libretro_rtc_flush_save_file(path, g_core_buf, SRAM_GB, g_rtc_disjoint, RTC_MGBA));
    CHECK(read_file(path, g_readback, sizeof(g_readback)) == (long)(SRAM_GB + RTC_MGBA));
    CHECK(memcmp(g_readback + SRAM_GB, g_rtc_disjoint, RTC_MGBA) == 0);
    CHECK(count_entries_containing(".bak") == 0);

    /* Flush to a fresh path works. */
    path_in_dir(path, sizeof(path), "fresh.sav");
    CHECK(libretro_rtc_flush_save_file(path, g_core_buf, SRAM_GB, g_core_buf + SRAM_GB, RTC_MGBA));
    CHECK(read_file(path, g_readback, sizeof(g_readback)) == (long)(SRAM_GB + RTC_MGBA));
    CHECK(count_entries_containing(".tmp.") == 0);

    /* Flush into a missing directory fails without leaving anything behind. */
    path_in_dir(path, sizeof(path), "no_such_dir/x.sav");
    CHECK(!libretro_rtc_flush_save_file(path, g_core_buf, SRAM_GB, NULL, 0));
    clear_dir();
}

static void test_gba_flash(void) {
    char path[512];
    path_in_dir(path, sizeof(path), "emerald.sav");
    fill_pattern(g_file, FLASH_1M, 3);
    CHECK(write_file(path, g_file, FLASH_1M));

    LibretroSaveClassification cls = LIBRETRO_SAVE_CLASS_UNKNOWN;
    memset(g_core_buf, 0xFF, sizeof(g_core_buf));
    CHECK(libretro_rtc_load_save_file(path, g_core_buf, FLASH_1M, NULL, 0, &cls));
    CHECK(cls == LIBRETRO_SAVE_CLASS_PURE_SRAM);
    CHECK(memcmp(g_core_buf, g_file, FLASH_1M) == 0);

    g_core_buf[1234] ^= 0x42;
    CHECK(libretro_rtc_flush_save_file(path, g_core_buf, FLASH_1M, NULL, 0));
    CHECK(read_file(path, g_readback, sizeof(g_readback)) == (long)FLASH_1M);
    CHECK(memcmp(g_readback, g_core_buf, FLASH_1M) == 0);
    CHECK(count_entries_containing(".tmp.") == 0);

    /* 128 KiB + 48 B with no core RTC: rejected, untouched, backed up. */
    fill_pattern(g_file, FLASH_1M + RTC_MGBA, 9);
    CHECK(write_file(path, g_file, FLASH_1M + RTC_MGBA));
    memset(g_core_buf, 0x11, sizeof(g_core_buf));
    CHECK(!libretro_rtc_load_save_file(path, g_core_buf, FLASH_1M, NULL, 0, &cls));
    CHECK(cls == LIBRETRO_SAVE_CLASS_UNKNOWN);
    CHECK(all_bytes(g_core_buf, sizeof(g_core_buf), 0x11));
    CHECK(read_file(path, g_readback, sizeof(g_readback)) == (long)(FLASH_1M + RTC_MGBA));
    CHECK(memcmp(g_readback, g_file, FLASH_1M + RTC_MGBA) == 0);
    char bak[600];
    snprintf(bak, sizeof(bak), "%s.bak", path);
    CHECK(read_file(bak, g_readback, sizeof(g_readback)) == (long)(FLASH_1M + RTC_MGBA));
    CHECK(memcmp(g_readback, g_file, FLASH_1M + RTC_MGBA) == 0);
    clear_dir();
}

static void check_unknown_size(size_t size) {
    char path[512], bak[600];
    path_in_dir(path, sizeof(path), "corrupt.sav");
    fill_pattern(g_file, size, 77);
    CHECK(write_file(path, g_file, size));

    LibretroSaveClassification cls = LIBRETRO_SAVE_CLASS_PURE_SRAM;
    memset(g_core_buf, 0x3C, sizeof(g_core_buf));
    CHECK(!libretro_rtc_load_save_file(path, g_core_buf, SRAM_GB, g_core_buf + SRAM_GB, RTC_MGBA, &cls));
    CHECK(cls == LIBRETRO_SAVE_CLASS_UNKNOWN);
    CHECK(all_bytes(g_core_buf, SRAM_GB + RTC_MGBA, 0x3C));
    CHECK(read_file(path, g_readback, sizeof(g_readback)) == (long)size);
    CHECK(memcmp(g_readback, g_file, size) == 0);
    snprintf(bak, sizeof(bak), "%s.bak", path);
    CHECK(read_file(bak, g_readback, sizeof(g_readback)) == (long)size);
    CHECK(memcmp(g_readback, g_file, size) == 0);

    /* A second load of the same bytes reuses the identical backup instead of piling up copies. */
    CHECK(!libretro_rtc_load_save_file(path, g_core_buf, SRAM_GB, g_core_buf + SRAM_GB, RTC_MGBA, &cls));
    CHECK(count_entries_containing(".bak") == 1);
    CHECK(count_entries_containing(".tmp.") == 0);
    clear_dir();
}

static void test_unknown_sizes(void) {
    check_unknown_size(100);
    check_unknown_size(SRAM_GB + 17);
    check_unknown_size(0);
}

static void test_flush_preserves_unknown(void) {
    char path[512], bak[600], bak1[600];
    path_in_dir(path, sizeof(path), "odd.sav");
    snprintf(bak, sizeof(bak), "%s.bak", path);
    snprintf(bak1, sizeof(bak1), "%s.bak.1", path);

    /* An unrelated earlier backup must never be overwritten. */
    uint8_t old_bak[10];
    fill_pattern(old_bak, sizeof(old_bak), 200);
    CHECK(write_file(bak, old_bak, sizeof(old_bak)));

    fill_pattern(g_file, SRAM_GB + 17, 99);
    CHECK(write_file(path, g_file, SRAM_GB + 17));
    fill_pattern(g_core_buf, SRAM_GB + RTC_MGBA, 1);
    CHECK(libretro_rtc_flush_save_file(path, g_core_buf, SRAM_GB, g_core_buf + SRAM_GB, RTC_MGBA));

    CHECK(read_file(path, g_readback, sizeof(g_readback)) == (long)(SRAM_GB + RTC_MGBA));
    CHECK(memcmp(g_readback, g_core_buf, SRAM_GB + RTC_MGBA) == 0);
    CHECK(read_file(bak, g_readback, sizeof(g_readback)) == (long)sizeof(old_bak));
    CHECK(memcmp(g_readback, old_bak, sizeof(old_bak)) == 0);
    CHECK(read_file(bak1, g_readback, sizeof(g_readback)) == (long)(SRAM_GB + 17));
    CHECK(memcmp(g_readback, g_file, SRAM_GB + 17) == 0);
    CHECK(count_entries_containing(".tmp.") == 0);

    /* preserve_backup reports the path it used. */
    char out[600];
    CHECK(libretro_rtc_preserve_backup(path, out, sizeof(out)));
    char bak2[600];
    snprintf(bak2, sizeof(bak2), "%s.bak.2", path);
    CHECK(strcmp(out, bak2) == 0 && file_exists(bak2));
    CHECK(!libretro_rtc_preserve_backup(NULL, out, sizeof(out)));
    clear_dir();
}

int main(void) {
    snprintf(g_dir, sizeof(g_dir), "/tmp/dualdex_rtc_test_XXXXXX");
    const char* tmpdir = getenv("TMPDIR");
    if (tmpdir && tmpdir[0] && strlen(tmpdir) < 200) snprintf(g_dir, sizeof(g_dir), "%s/dualdex_rtc_test_XXXXXX", tmpdir);
    if (!mkdtemp(g_dir)) {
        perror("mkdtemp");
        return 2;
    }

    test_version_and_unhandled();
    test_v0_set_variables();
    test_v1_core_options();
    test_v2_and_override_precedence();
    test_bounds();
    test_directories();

    test_classify();
    test_load_pure_sram();
    test_load_rtc44();
    test_rtc48_roundtrip();
    test_gba_flash();
    test_unknown_sizes();
    test_flush_preserves_unknown();

    clear_dir();
    rmdir(g_dir);

    printf("core options + RTC tests: %d checks, %d failures\n", g_checks, g_failures);
    return g_failures == 0 ? 0 : 1;
}
