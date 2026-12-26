/*
 * Deterministic corpus + mutation fuzz harness for DualDex's own C modules (ROM-free, core-free).
 *
 *   reader section: pokemon_reader.c, pokemon_text.c, gba_memory_map.c (and rowe_raw_decoder.c
 *                   through the reader);
 *   js section:     js_calc_engine.c over the shipped calculator bundle. Compiled only with
 *                   -DDUALDEX_FUZZ_JS, because it links the QuickJS submodule.
 *
 * Usage: test_native_fuzz_corpus [reader|js]   (default: every compiled-in section)
 *
 * Every input derives from fixed seeds, so a failure always reproduces from the printed case. C leaves
 * the evaluation order of operands and arguments open, so no expression below draws from an Rng more
 * than once, and each section folds the inputs it generated into a pinned fingerprint: a compiler or
 * an edit that changes the corpus fails the run instead of silently testing something else.
 *
 * The binary is useful unsanitized (contracts, crashes), but its purpose is `./ci.sh sanitize-all`:
 * buffers handed to production code are exact-size heap allocations, so ASan reports the first
 * out-of-bounds byte rather than the first one past some padding.
 */
#include "gba_memory_map.h"
#include "pokemon_reader.h"
#include "pokemon_text.h"

#include <inttypes.h>
#include <math.h>
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static unsigned long g_checks = 0;
static unsigned long g_failures = 0;
static char g_case[160] = "(startup)";
/* Set only while a checker self-test provokes a failure on purpose. */
static bool g_quiet = false;

#define CHECK(cond) do { \
    g_checks++; \
    if (!(cond)) { \
        if (g_failures++ < 20 && !g_quiet) fprintf(stderr, "FAIL %s:%d [%s]: %s\n", __FILE__, __LINE__, g_case, #cond); \
    } \
} while (0)

static void* xmalloc(size_t size) {
    void* p = malloc(size ? size : 1);
    if (!p) {
        fprintf(stderr, "out of memory allocating %zu bytes\n", size);
        exit(2);
    }
    return p;
}

/* splitmix64: tiny, well distributed, and identical on every host. */
typedef struct { uint64_t state; } Rng;

static uint64_t rng_next(Rng* r) {
    uint64_t z = (r->state += 0x9E3779B97F4A7C15ull);
    z = (z ^ (z >> 30)) * 0xBF58476D1CE4E5B9ull;
    z = (z ^ (z >> 27)) * 0x94D049BB133111EBull;
    return z ^ (z >> 31);
}

static uint32_t rng_below(Rng* r, uint32_t bound) {
    return bound ? (uint32_t)(rng_next(r) % bound) : 0;
}

static void rng_fill(Rng* r, uint8_t* out, size_t length) {
    size_t i = 0;
    while (i < length) {
        uint64_t word = rng_next(r);
        size_t take = length - i < sizeof(word) ? length - i : sizeof(word);
        memcpy(out + i, &word, take);
        i += take;
    }
}

/*
 * FNV-1a over every generated input: buffers, lengths, capacities, addresses and request text. The
 * expected values change only when the corpus is changed on purpose, which includes the profile
 * offsets (gamedata/gen3) the snapshots are laid out from; the mismatch message prints the new value.
 * Before re-pinning, confirm that gcc and clang still agree on it.
 */
#define CORPUS_SEED 0xCBF29CE484222325ull
#define READER_CORPUS 0x88BA48AF90330396ull
#define JS_CORPUS 0x10C7368946C6013Aull
static uint64_t g_corpus = CORPUS_SEED;

static void corpus_bytes(const void* bytes, size_t length) {
    const uint8_t* p = bytes;
    uint64_t hash = g_corpus;
    for (size_t i = 0; i < length; i++) hash = (hash ^ p[i]) * 0x100000001B3ull;
    g_corpus = hash;
}

static void corpus_u64(uint64_t value) {
    uint8_t bytes[8];
    for (int i = 0; i < 8; i++) bytes[i] = (uint8_t)(value >> (i * 8));
    corpus_bytes(bytes, sizeof(bytes));
}

static void corpus_buffer(const void* bytes, size_t length) {
    corpus_u64(length);
    corpus_bytes(bytes, length);
}

static void check_corpus(const char* section, uint64_t expected) {
    snprintf(g_case, sizeof(g_case), "%s corpus fingerprint: got 0x%016" PRIX64 ", pinned 0x%016" PRIX64,
             section, g_corpus, expected);
    CHECK(g_corpus == expected);
    printf("fuzz %s: corpus fingerprint 0x%016" PRIX64 "\n", section, g_corpus);
    g_corpus = CORPUS_SEED;
}

static void put16(uint8_t* p, uint16_t v) {
    p[0] = (uint8_t)v;
    p[1] = (uint8_t)(v >> 8);
}

static void put32(uint8_t* p, uint32_t v) {
    put16(p, (uint16_t)v);
    put16(p + 2, (uint16_t)(v >> 16));
}

/* ------------------------------------------------------------------------------------------ */
/* pokemon_text.c                                                                               */
/* ------------------------------------------------------------------------------------------ */

static void check_decode(const uint8_t* bytes, size_t length, size_t dst_size) {
    corpus_buffer(bytes, length);
    corpus_u64(dst_size);
    uint8_t* src = xmalloc(length);
    if (length) memcpy(src, bytes, length);
    char* dst = xmalloc(dst_size);
    memset(dst, 0x5A, dst_size ? dst_size : 1);
    size_t written = pokemon_decode_string(src, length, dst, dst_size);
    if (dst_size == 0) {
        CHECK(written == 0);
    } else {
        CHECK(written < dst_size);
        /* No embedded NUL: the reported length is the C string length. */
        CHECK(memchr(dst, '\0', dst_size) == dst + written);
    }
    free(dst);
    free(src);
}

static void fuzz_text(void) {
    static const size_t dst_sizes[] = {0, 1, 2, 3, 4, 5, 6, 7, 8, 16, 31, 32, 33, 64};
    const size_t dst_count = sizeof(dst_sizes) / sizeof(dst_sizes[0]);

    /* Every byte value: alone, repeated without a terminator, and terminated. */
    for (unsigned value = 0; value <= 0xFF; value++) {
        snprintf(g_case, sizeof(g_case), "text byte 0x%02X", value);
        uint8_t run[40];
        memset(run, (int)value, sizeof(run));
        for (size_t d = 0; d < dst_count; d++) {
            check_decode(run, 1, dst_sizes[d]);
            check_decode(run, sizeof(run), dst_sizes[d]);
        }
        run[10] = 0xFF;
        check_decode(run, sizeof(run), 32);
    }

    Rng rng = {0x7E87ull};
    for (int i = 0; i < 4000; i++) {
        snprintf(g_case, sizeof(g_case), "text random %d", i);
        uint8_t bytes[64];
        rng_fill(&rng, bytes, sizeof(bytes));
        const uint32_t length = rng_below(&rng, sizeof(bytes) + 1);
        const uint32_t capacity = rng_below(&rng, (uint32_t)dst_count);
        check_decode(bytes, length, dst_sizes[capacity]);
    }

    snprintf(g_case, sizeof(g_case), "text NULL arguments");
    char dst[8] = "keep";
    uint8_t src[1] = {0xBB};
    CHECK(pokemon_decode_string(NULL, 4, dst, sizeof(dst)) == 0);
    CHECK(pokemon_decode_string(src, 1, NULL, 8) == 0);
    CHECK(strcmp(dst, "keep") == 0);
}

/* ------------------------------------------------------------------------------------------ */
/* gba_memory_map.c                                                                             */
/* ------------------------------------------------------------------------------------------ */

static uint32_t edge_u32(Rng* r) {
    static const uint32_t edges[] = {
        0u, 1u, 2u, 0xFFu, 0x100u, 0x7FFFu, 0x8000u, 0xFFFFu, 0x10000u, 0x3FFFFu, 0x40000u, 0x7FFFFFFFu,
        0x80000000u, 0xFFFFFFF0u, 0xFFFFFFFEu, 0xFFFFFFFFu, 0x02000000u, 0x0203FFFFu, 0x02040000u,
        0x03000000u, 0x03007FFFu, 0x08000000u
    };
    if (rng_below(r, 3) == 0) return (uint32_t)rng_next(r);
    const uint32_t edge = edges[rng_below(r, sizeof(edges) / sizeof(edges[0]))];
    const uint32_t jitter = rng_below(r, 5);
    return edge + jitter - 2u;
}

static void fuzz_memory_map(void) {
    Rng rng = {0x3A9Full};
    enum { BACKING = 0x200 };
    uint8_t* backing = xmalloc(BACKING);
    rng_fill(&rng, backing, BACKING);
    corpus_buffer(backing, BACKING);

    for (int i = 0; i < 3000; i++) {
        snprintf(g_case, sizeof(g_case), "memory map %d", i);
        DualDexGbaRegionTable table;
        gba_memory_map_clear(&table);
        const uint32_t attempts = rng_below(&rng, DUALDEX_GBA_REGION_CAPACITY + 4);
        for (uint32_t k = 0; k < attempts; k++) {
            /* The window never outgrows the backing buffer; everything else is hostile. */
            const uint32_t length = rng_below(&rng, BACKING + 1);
            const uint32_t offset = rng_below(&rng, BACKING - length + 1);
            const size_t before = gba_memory_map_count(&table);
            uint8_t* const host = rng_below(&rng, 16) ? backing : NULL;
            const uint32_t start = edge_u32(&rng);
            const bool with_select = rng_below(&rng, 4) == 0;
            const uint32_t select = with_select ? edge_u32(&rng) : 0;
            const bool with_disconnect = rng_below(&rng, 4) == 0;
            const uint32_t disconnect = with_disconnect ? edge_u32(&rng) : 0;
            const uint64_t flags = rng_next(&rng);
            corpus_u64(host != NULL); corpus_u64(start); corpus_u64(length); corpus_u64(select);
            corpus_u64(disconnect); corpus_u64(offset); corpus_u64(flags);
            const bool added = gba_memory_map_add(&table, host, start, length, select, disconnect, offset, flags);
            CHECK(gba_memory_map_count(&table) == before + (added ? 1u : 0u));
            CHECK(gba_memory_map_count(&table) <= DUALDEX_GBA_REGION_CAPACITY);
        }
        for (int k = 0; k < 24; k++) {
            uint32_t address = edge_u32(&rng);
            DualDexGbaRegion region;
            const uint32_t index = rng_below(&rng, DUALDEX_GBA_REGION_CAPACITY + 2);
            if (gba_memory_map_get(&table, index, &region)) {
                const uint32_t into = rng_below(&rng, region.length + 3);
                address = region.start + into - 1u;
            }
            const bool ordinary = rng_below(&rng, 8) != 0;
            const size_t length = ordinary ? rng_below(&rng, 24) : edge_u32(&rng);
            corpus_u64(address); corpus_u64(length);
            const uint8_t* resolved = NULL;
            const uint8_t* direct = gba_memory_map_resolve(&table, address, length, &resolved);
            CHECK(direct == resolved);
            if (direct) {
                CHECK(length > 0 && direct >= backing && length <= (size_t)(backing + BACKING - direct));
            }
            if (length <= BACKING) {
                uint8_t* out = xmalloc(length);
                memset(out, 0xA5, length ? length : 1);
                const bool ok = gba_memory_map_read(&table, address, out, length);
                CHECK(ok == (direct != NULL));
                if (ok) {
                    CHECK(memcmp(out, direct, length) == 0);
                } else {
                    for (size_t b = 0; b < length; b++) CHECK(out[b] == 0xA5);
                }
                free(out);
            }
        }
    }
    free(backing);
}

/* ------------------------------------------------------------------------------------------ */
/* pokemon_reader.c: single records                                                             */
/* ------------------------------------------------------------------------------------------ */

enum { BOX_BYTES = 80, PARTY_BYTES = 100, EWRAM_BYTES = 0x40000, IWRAM_BYTES = 0x8000 };

static const PokemonStorageLayout LAYOUTS[] = {
    PKMN_STORAGE_VANILLA_GEN3, PKMN_STORAGE_EXPANSION, PKMN_STORAGE_CFRU,
    PKMN_STORAGE_CFRU_UNVERIFIED, PKMN_STORAGE_ROWE_76, (PokemonStorageLayout)99
};
enum { LAYOUT_COUNT = sizeof(LAYOUTS) / sizeof(LAYOUTS[0]) };

static void check_mon(const ParsedPokemon* mon) {
    CHECK(memchr(mon->nickname, '\0', sizeof(mon->nickname)) != NULL);
    CHECK(memchr(mon->ot_name, '\0', sizeof(mon->ot_name)) != NULL);
    /* R.O.W.E. stores a raw 5-bit nature; the reader publishes 25..31 with an empty name. */
    CHECK(mon->nature < 25 || (mon->storage_layout == PKMN_STORAGE_ROWE_76 && mon->nature_name && !mon->nature_name[0]));
    CHECK(mon->hp_iv <= 31 && mon->attack_iv <= 31 && mon->defense_iv <= 31);
    CHECK(mon->speed_iv <= 31 && mon->sp_attack_iv <= 31 && mon->sp_defense_iv <= 31);
    CHECK(mon->ability_slot <= 3 && mon->ability_num <= 3);
    for (int i = 0; i < 4; i++) CHECK(mon->pp_bonuses[i] <= 3);
    CHECK(!(mon->is_valid && mon->is_empty));
}

/*
 * Encodes a record whose checksum matches, so mutations explore the field decoding and not only the
 * checksum rejection. Encryption is symmetric; the checksum covers the plaintext words.
 */
static void build_mon(Rng* rng, uint8_t* out, uint32_t pid, bool plaintext, bool sane_stats) {
    rng_fill(rng, out, PARTY_BYTES);
    const uint32_t otid = (uint32_t)rng_next(rng);
    put32(out, pid);
    put32(out + 4, otid);
    uint8_t plain[48];
    rng_fill(rng, plain, sizeof(plain));
    if (rng_below(rng, 4)) {
        /* Wherever the personality order puts Growth, its species halfword is in range. */
        for (int block = 0; block < 4; block++) put16(plain + block * 12, (uint16_t)(1 + rng_below(rng, 411)));
    }
    uint16_t checksum = 0;
    for (int i = 0; i < 24; i++) checksum = (uint16_t)(checksum + (plain[i * 2] | (plain[i * 2 + 1] << 8)));
    const uint32_t key = plaintext ? 0 : pid ^ otid;
    for (int i = 0; i < 48; i++) out[32 + i] = (uint8_t)(plain[i] ^ (uint8_t)(key >> ((i & 3) * 8)));
    put16(out + 28, plaintext ? 0 : checksum);
    if (sane_stats) {
        const uint16_t max_hp = (uint16_t)(1 + rng_below(rng, 714));
        out[84] = (uint8_t)(1 + rng_below(rng, 100));
        put16(out + 86, (uint16_t)rng_below(rng, max_hp + 1u));
        put16(out + 88, max_hp);
    }
}

static void parse_exact(const uint8_t* record, bool party, PokemonStorageLayout layout, size_t misalign) {
    const size_t size = party ? PARTY_BYTES : BOX_BYTES;
    corpus_buffer(record, size);
    corpus_u64((uint64_t)layout);
    corpus_u64(misalign);
    uint8_t* raw = xmalloc(size + misalign);
    memset(raw, 0, size + misalign);
    memcpy(raw + misalign, record, size);
    ParsedPokemon* mon = xmalloc(sizeof(*mon));
    memset(mon, 0xEE, sizeof(*mon));
    const bool ok = pokemon_parse_single_layout(raw + misalign, party, layout, mon);
    check_mon(mon);
    if (ok) {
        CHECK(mon->is_valid && mon->species > 0 && mon->species < 2000);
        if (party) CHECK(mon->level >= 1 && mon->level <= 100 && mon->max_hp > 0 && mon->current_hp <= mon->max_hp);
    }
    if (layout == PKMN_STORAGE_ROWE_76) CHECK(!ok);
    free(mon);
    free(raw);
}

static void fuzz_single_records(void) {
    Rng rng = {0x51461Eull};
    uint8_t record[PARTY_BYTES];
    unsigned long accepted = 0;

    /* Every substructure order (pid % 24), every layout, with the PID at both ends of its range. */
    for (uint32_t order = 0; order < 24; order++) {
        const uint32_t pids[] = {order + 24u, 0xFFFFFFF0u - 0xFFFFFFF0u % 24u - 24u + order};
        for (size_t p = 0; p < 2; p++) {
            for (int l = 0; l < LAYOUT_COUNT; l++) {
                for (int variant = 0; variant < 4; variant++) {
                    snprintf(g_case, sizeof(g_case), "record order %u pid %zu layout %d variant %d", order, p, l, variant);
                    build_mon(&rng, record, pids[p], (variant & 1) != 0, (variant & 2) != 0);
                    parse_exact(record, true, LAYOUTS[l], (size_t)variant);
                    parse_exact(record, false, LAYOUTS[l], (size_t)variant);
                    ParsedPokemon mon;
                    if (pokemon_parse_single_layout(record, true, LAYOUTS[l], &mon)) accepted++;
                }
            }
        }
    }
    /* Guards the corpus itself: if the encoder drifted, every case would stop at the checksum. */
    CHECK(accepted > 100);

    /* Uniform fills and extreme halfwords over the party stats. */
    for (int fill = 0; fill < 256; fill += 17) {
        snprintf(g_case, sizeof(g_case), "record fill 0x%02X", (unsigned)fill);
        memset(record, fill, sizeof(record));
        for (int l = 0; l < LAYOUT_COUNT; l++) {
            parse_exact(record, true, LAYOUTS[l], 1);
            parse_exact(record, false, LAYOUTS[l], 1);
        }
    }

    for (int i = 0; i < 6000; i++) {
        snprintf(g_case, sizeof(g_case), "record mutation %d", i);
        const uint32_t pid = (uint32_t)rng_next(&rng);
        const bool plaintext = rng_below(&rng, 3) == 0;
        const bool sane_stats = rng_below(&rng, 2) == 0;
        build_mon(&rng, record, pid, plaintext, sane_stats);
        const uint32_t flips = rng_below(&rng, 6);
        for (uint32_t f = 0; f < flips; f++) {
            const uint32_t at = rng_below(&rng, PARTY_BYTES);
            const uint32_t bit = rng_below(&rng, 8);
            record[at] ^= (uint8_t)(1u << bit);
        }
        const bool party = rng_below(&rng, 2) == 0;
        const uint32_t layout = rng_below(&rng, LAYOUT_COUNT);
        const uint32_t misalign = rng_below(&rng, 4);
        parse_exact(record, party, LAYOUTS[layout], misalign);
    }

    snprintf(g_case, sizeof(g_case), "record NULL arguments and names");
    ParsedPokemon mon;
    CHECK(!pokemon_parse_single(NULL, true, &mon));
    CHECK(!pokemon_parse_single(record, true, NULL));
    for (unsigned n = 0; n <= 0xFF; n++) CHECK(pokemon_get_nature_name((uint8_t)n) != NULL);
    CHECK(pokemon_detect_game(NULL) == GAME_UNKNOWN);
    for (int i = 0; i < 500; i++) {
        /* The header title is documented as 16 bytes and need not be terminated. */
        char* title = xmalloc(16);
        rng_fill(&rng, (uint8_t*)title, 16);
        if (rng_below(&rng, 2)) memcpy(title, "POKEMON EMER", 12);
        corpus_buffer(title, 16);
        (void)pokemon_detect_game(title);
        free(title);
    }
}

/* ------------------------------------------------------------------------------------------ */
/* pokemon_reader.c: whole RAM snapshots                                                        */
/* ------------------------------------------------------------------------------------------ */

typedef struct {
    DualDexGbaRegionTable table;
    Rng faults;            /* Independent stream, so injected failures do not shift the corpus. */
    uint32_t fail_one_in;  /* 0 = never fail a mapped read */
    uint64_t rom_salt;
} FuzzBus;

/* EWRAM/IWRAM come through the production memory map; ROM is a synthetic, repeatable function. */
static bool bus_read(void* user, uint32_t address, uint8_t* out, size_t length) {
    FuzzBus* bus = user;
    if (bus->fail_one_in && rng_below(&bus->faults, bus->fail_one_in) == 0) return false;
    if (address >= 0x08000000u && address < 0x0A000000u) {
        for (size_t i = 0; i < length; i++) {
            Rng rom = {bus->rom_salt ^ (address + (uint32_t)i)};
            out[i] = (uint8_t)rng_next(&rom);
        }
        return true;
    }
    return gba_memory_map_read(&bus->table, address, out, length);
}

static void poke(uint8_t* ram, size_t size, uint32_t offset, const void* bytes, size_t length) {
    if (offset < size && length <= size - offset) memcpy(ram + offset, bytes, length);
}

static void poke_gba(uint8_t* ewram, size_t ewram_size, uint8_t* iwram, uint32_t address, uint32_t value, size_t width) {
    uint8_t bytes[4];
    put32(bytes, value);
    if (address >= DUALDEX_GBA_IWRAM_BASE) poke(iwram, IWRAM_BYTES, address - DUALDEX_GBA_IWRAM_BASE, bytes, width);
    else if (address >= DUALDEX_GBA_EWRAM_BASE) poke(ewram, ewram_size, address - DUALDEX_GBA_EWRAM_BASE, bytes, width);
}

/* Lays out a plausible "party loaded, battle running" snapshot, then the caller corrupts it. */
static void seed_snapshot(Rng* rng, const GameMemoryConfig* cfg, uint8_t* ewram, size_t size, uint8_t* iwram) {
    const bool sane_count = rng_below(rng, 8) != 0;
    const uint8_t count = sane_count ? (uint8_t)(1 + rng_below(rng, 6)) : (uint8_t)rng_next(rng);
    const bool plaintext = cfg->storage_layout == PKMN_STORAGE_CFRU || cfg->storage_layout == PKMN_STORAGE_CFRU_UNVERIFIED;
    poke(ewram, size, cfg->player_party_count_offset, &count, 1);
    poke(ewram, size, cfg->enemy_party_count_offset, &count, 1);
    poke_gba(ewram, size, iwram, cfg->player_party_count_gba_address, count, 1);
    poke_gba(ewram, size, iwram, cfg->enemy_party_count_gba_address, count, 1);
    for (uint32_t slot = 0; slot < 6; slot++) {
        uint8_t mon[PARTY_BYTES];
        const uint32_t player_pid = (uint32_t)rng_next(rng);
        build_mon(rng, mon, player_pid, plaintext, true);
        poke(ewram, size, cfg->player_party_offset + slot * PARTY_BYTES, mon, sizeof(mon));
        const uint32_t enemy_pid = (uint32_t)rng_next(rng);
        build_mon(rng, mon, enemy_pid, plaintext, true);
        poke(ewram, size, cfg->enemy_party_offset + slot * PARTY_BYTES, mon, sizeof(mon));
    }

    const bool sane_battlers = rng_below(rng, 6) != 0;
    const uint8_t battlers = sane_battlers ? (rng_below(rng, 3) ? 2 : 4) : (uint8_t)rng_next(rng);
    const uint8_t positions[4] = {0, 1, 2, 3};
    uint8_t indexes[8];
    for (int i = 0; i < 4; i++) put16(indexes + i * 2, (uint16_t)rng_below(rng, 7));
    poke(ewram, size, cfg->battlers_count_offset, &battlers, 1);
    poke(ewram, size, cfg->battler_positions_offset, positions, sizeof(positions));
    poke(ewram, size, cfg->battler_party_indexes_offset, indexes, sizeof(indexes));
    poke_gba(ewram, size, iwram, cfg->battle_battlers_count_gba_address, battlers, 1);
    poke_gba(ewram, size, iwram, cfg->main_struct_gba_address + cfg->main_in_battle_byte_offset,
             1u << (cfg->main_in_battle_bit & 7u), 1);

    /* Save-block and battle pointers: usually in range, sometimes at the very end or wild. */
    const uint32_t pointers[] = {
        cfg->save_block1_ptr_gba_address, cfg->save_block3_ptr_gba_address,
        cfg->pokemon_storage_ptr_gba_address, cfg->battle_struct_ptr_offset ? DUALDEX_GBA_EWRAM_BASE + cfg->battle_struct_ptr_offset : 0,
        cfg->new_bs_ptr_offset ? DUALDEX_GBA_EWRAM_BASE + cfg->new_bs_ptr_offset : 0
    };
    const uint32_t bases[] = {
        cfg->save_block1_base_gba_address, cfg->save_block3_base_gba_address, cfg->pokemon_storage_base_gba_address, 0, 0
    };
    for (size_t i = 0; i < sizeof(pointers) / sizeof(pointers[0]); i++) {
        if (!pointers[i]) continue;
        uint32_t target;
        switch (rng_below(rng, 5)) {
            case 0:  target = edge_u32(rng); break;
            case 1:  target = 0x02040000u - rng_below(rng, 0x200); break;
            case 2:  target = DUALDEX_GBA_EWRAM_BASE + (rng_below(rng, EWRAM_BYTES) & ~3u); break;
            default: target = bases[i] ? bases[i] + (rng_below(rng, 32) * 4u) : DUALDEX_GBA_EWRAM_BASE + (rng_below(rng, 0x20000) & ~3u); break;
        }
        poke_gba(ewram, size, iwram, pointers[i], target, 4);
    }
}

static void mutate(Rng* rng, uint8_t* ram, size_t size, uint32_t focus) {
    if (!size) return;
    const uint32_t rounds = rng_below(rng, 24);
    for (uint32_t i = 0; i < rounds; i++) {
        /* Half of the damage lands near a structure the reader actually looks at. */
        const bool anywhere = rng_below(rng, 2) != 0;
        size_t at = anywhere ? rng_below(rng, (uint32_t)size) : (size_t)focus + rng_below(rng, 0x400);
        at %= size;
        const size_t run = 1 + rng_below(rng, 16);
        const size_t length = run < size - at ? run : size - at;
        switch (rng_below(rng, 5)) {
            case 0:  memset(ram + at, 0x00, length); break;
            case 1:  memset(ram + at, 0xFF, length); break;
            case 2:  memset(ram + at, 0x7F, length); break;
            case 3:  ram[at] ^= (uint8_t)(1u << rng_below(rng, 8)); break;
            default: rng_fill(rng, ram + at, length); break;
        }
    }
}

static void check_snapshot(const PartySnapshot* s) {
    CHECK(s->count <= 6);
    CHECK(s->active_battler_slot >= -1 && s->active_battler_slot < 6);
    CHECK(s->active_battler_index >= -1 && s->active_battler_index < DUALDEX_MAX_BATTLERS);
    CHECK(!(s->active_battler_known && s->active_battler_slot < 0));
    for (int i = 0; i < 6; i++) check_mon(&s->members[i]);
}

/* Drives every public snapshot entry point once and folds the results into a digest. */
static uint64_t drive_reader(FuzzBus* bus, const uint8_t* ewram, size_t size, const uint8_t* iwram,
                             const GameMemoryConfig* cfg, int game, bool scan) {
    uint64_t digest = 1469598103934665603ull;
#define FOLD(value) (digest = (digest ^ (uint64_t)(value)) * 1099511628211ull)
    PartySnapshot* party = xmalloc(sizeof(*party));
    memset(party, 0, sizeof(*party));
    FOLD(pokemon_read_player_party(ewram, size, cfg, party)); check_snapshot(party);
    FOLD(pokemon_read_player_party_gba(bus_read, bus, ewram, size, cfg, party)); check_snapshot(party);
    FOLD(party->count); FOLD(party->members[0].species);
    memset(party, 0, sizeof(*party));
    FOLD(pokemon_read_enemy_party(ewram, size, cfg, party)); check_snapshot(party);
    FOLD(pokemon_read_enemy_party_gba(bus_read, bus, ewram, size, cfg, party)); check_snapshot(party);
    if (game == GAME_ROWE_2_1_9_1) {
        memset(party, 0, sizeof(*party));
        FOLD(pokemon_read_rowe_player_party_gba(bus_read, bus, ewram, size, cfg, party)); check_snapshot(party);
    }
    if (scan) {
        memset(party, 0, sizeof(*party));
        FOLD(pokemon_scan_ewram_for_party(ewram, size, party)); check_snapshot(party);
    }

    BattleStateRaw battle;
    memset(&battle, 0, sizeof(battle));
    FOLD(pokemon_read_battle_lifecycle(bus_read, bus, ewram, size, cfg, &battle));
    ActiveEnemyInfo enemy;
    memset(&enemy, 0, sizeof(enemy));
    memset(party, 0, sizeof(*party));
    const ActiveEnemyState active = pokemon_resolve_active_enemy(bus_read, bus, ewram, size, cfg, party, &enemy);
    FOLD(active);
    if (active == ACTIVE_ENEMY_SLOT) CHECK(enemy.party_slot >= 0 && enemy.party_slot < 6);
    FOLD(pokemon_battle_is_single_opponent(bus_read, bus, ewram, size, cfg));

    PlayerLocationRaw location;
    memset(&location, 0, sizeof(location));
    const bool located = pokemon_read_player_location_gba(bus_read, bus, ewram, size, cfg, &location);
    CHECK(!located || location.is_valid);
    FOLD(located);
    FOLD(pokemon_read_player_location(ewram, size, cfg, &location));
    ChallengeSettingsSnapshot challenge;
    memset(&challenge, 0, sizeof(challenge));
    FOLD(pokemon_read_challenge_settings_gba(bus_read, bus, ewram, size, cfg, &challenge));
    HnsBadgeState badges;
    memset(&badges, 0, sizeof(badges));
    FOLD(pokemon_read_hns_badge_state_gba(bus_read, bus, cfg, &badges));

    /* 0..3 are real battlers; the rest must be refused, never indexed. */
    static const uint8_t battler_indexes[] = {0, 1, 2, 3, 4, 5, 127, 255};
    for (size_t i = 0; i < sizeof(battler_indexes); i++) {
        int8_t* stages = xmalloc(7);
        memset(stages, 0, 7);
        const bool ok = pokemon_read_battle_stat_stages_gba(bus_read, bus, ewram, size, cfg, battler_indexes[i], stages);
        if (ok) for (int s = 0; s < 7; s++) CHECK(stages[s] >= -6 && stages[s] <= 6);
        if (battler_indexes[i] >= DUALDEX_MAX_BATTLERS) CHECK(!ok);
        FOLD(ok);
        FOLD(pokemon_read_battle_stat_stages(ewram, size, cfg, battler_indexes[i], stages));
        free(stages);
    }
    BattlerRuntimeState* runtime = xmalloc(sizeof(*runtime));
    for (int role = 0; role <= 6; role++) {
        memset(runtime, 0, sizeof(*runtime));
        const bool ok = pokemon_read_battler_runtime_state_gba(bus_read, bus, ewram, size, cfg, (BattlerRole)role, runtime);
        CHECK(runtime->battler_index >= -1 && runtime->battler_index < DUALDEX_MAX_BATTLERS);
        CHECK(runtime->type_count <= 3);
        FOLD(ok); FOLD(runtime->status);
    }
    free(runtime);
    LiveBattlerSnapshot live;
    for (int role = 0; role <= 2; role++) {
        memset(&live, 0, sizeof(live));
        FOLD(pokemon_read_live_battler_state_gba(bus_read, bus, ewram, size, cfg, (LiveBattlerRole)role, &live));
        CHECK(live.battler_index >= -1 && live.battler_index < DUALDEX_MAX_BATTLERS);
    }
    FOLD(pokemon_read_battle_ui_state(ewram, size, cfg));
    FOLD(pokemon_read_battle_ui_gba(bus_read, bus, ewram, size, cfg));
    FOLD(pokemon_read_battle_presence(ewram, size, cfg));
    FOLD(pokemon_read_battle_presence_gba(bus_read, bus, ewram, size, cfg));

    PokedexSnapshot dex;
    memset(&dex, 0, sizeof(dex));
    FOLD(pokemon_read_pokedex_gba(bus_read, bus, cfg, &dex));
    CHECK(dex.max_dex_entries >= 0 && dex.max_dex_entries <= DUALDEX_POKEDEX_MAX_BYTES * 8);
    CHECK(dex.seen_count >= 0 && dex.seen_count <= DUALDEX_POKEDEX_MAX_BYTES * 8);
    TrainerCardData card;
    memset(&card, 0, sizeof(card));
    FOLD(pokemon_read_trainer_card(ewram, size, iwram, IWRAM_BYTES, game, &card));
    CHECK(memchr(card.player_name, '\0', sizeof(card.player_name)) != NULL);
    CHECK(card.badge_count <= 16);
    BagData* bag = xmalloc(sizeof(*bag));
    memset(bag, 0, sizeof(*bag));
    FOLD(pokemon_read_bag(ewram, size, iwram, IWRAM_BYTES, game, bag));
    for (int p = 0; p < BAG_POCKET_COUNT; p++) CHECK(bag->pocket_counts[p] <= BAG_MAX_SLOTS_PER_POCKET);
    free(bag);

    PcBoxRawSnapshot* box = xmalloc(sizeof(*box));
    static const int boxes[] = {-1, 0, 13, 24, 25, 255, 0x7FFFFFFF, -0x7FFFFFFF - 1};
    for (size_t i = 0; i < sizeof(boxes) / sizeof(boxes[0]); i++) {
        memset(box, 0, sizeof(*box));
        const PcBoxAvailability got = pokemon_read_pc_box_gba(bus_read, bus, (GbaGameId)game, boxes[i], box);
        if (got == PC_BOX_AVAILABLE) {
            CHECK(box->slot_count <= DUALDEX_PC_BOX_MAX_SLOTS && box->box_index < box->box_count);
            for (int s = 0; s < box->slot_count; s++) check_mon(&box->slots[s].mon);
        }
        FOLD(got);
    }
    free(box);
    free(party);
#undef FOLD
    return digest;
}

static const int GAME_IDS[] = {
    GAME_EMERALD, GAME_FIRERED, GAME_LEAFGREEN, GAME_RUBY, GAME_SAPPHIRE, GAME_GHOST_GREY, GAME_RADICAL_RED,
    GAME_HEART_AND_SOUL, GAME_UNBOUND, GAME_ROWE_2_1_9_1, GAME_EMERALD_LEGACY, GAME_EMERALD_KAIZO,
    GAME_EMERALD_IMPERIUM, GAME_EMERALD_SEAGLASS, GAME_POKEMON_LAZARUS, GAME_GS_CHRONICLES, GAME_POKEMON_ODYSSEY
};
enum { GAME_COUNT = sizeof(GAME_IDS) / sizeof(GAME_IDS[0]) };

static size_t pick_ewram_size(Rng* rng, const GameMemoryConfig* cfg) {
    static const size_t sizes[] = {0, 1, 3, 99, 100, 599, 600, 0x1000, 0x20000, EWRAM_BYTES - 1};
    switch (rng_below(rng, 6)) {
        case 0:  return sizes[rng_below(rng, sizeof(sizes) / sizeof(sizes[0]))];
        case 1: { /* Truncated inside a structure this profile reads. */
            const uint32_t anchors[] = {
                cfg->player_party_offset, cfg->enemy_party_offset, cfg->battle_mons_offset,
                cfg->battler_party_indexes_offset, cfg->battlers_count_offset, cfg->battle_struct_ptr_offset
            };
            const size_t anchor = anchors[rng_below(rng, sizeof(anchors) / sizeof(anchors[0]))] % EWRAM_BYTES;
            const size_t size = anchor + rng_below(rng, 0x180);
            return size < EWRAM_BYTES ? size : EWRAM_BYTES;
        }
        default: return EWRAM_BYTES;
    }
}

static uint64_t run_snapshot(uint64_t seed, int index) {
    Rng rng = {seed ^ ((uint64_t)index * 0x100000001B3ull)};
    const int game = GAME_IDS[index % GAME_COUNT];
    const GameMemoryConfig* cfg = pokemon_get_game_config((GbaGameId)game);
    CHECK(cfg != NULL);
    if (!cfg) return 0;
    const size_t size = pick_ewram_size(&rng, cfg);
    snprintf(g_case, sizeof(g_case), "snapshot %d game %d ewram %zu", index, game, size);

    uint8_t* ewram = xmalloc(size);
    uint8_t* iwram = xmalloc(IWRAM_BYTES);
    if (rng_below(&rng, 4) == 0) {
        rng_fill(&rng, ewram, size);
        rng_fill(&rng, iwram, IWRAM_BYTES);
    } else {
        const int fill = rng_below(&rng, 8) ? 0x00 : 0xFF;
        memset(ewram, fill, size ? size : 1);
        memset(iwram, fill, IWRAM_BYTES);
    }
    if (rng_below(&rng, 8)) seed_snapshot(&rng, cfg, ewram, size, iwram);
    const uint32_t focus = rng_below(&rng, 2) ? cfg->player_party_offset : cfg->battle_mons_offset;
    mutate(&rng, ewram, size, focus);
    mutate(&rng, iwram, IWRAM_BYTES, cfg->save_block1_ptr_gba_address % IWRAM_BYTES);

    FuzzBus bus;
    memset(&bus, 0, sizeof(bus));
    bus.faults.state = rng_next(&rng);
    const bool faulty = rng_below(&rng, 4) == 0;
    bus.fail_one_in = faulty ? 2 + rng_below(&rng, 30) : 0;
    bus.rom_salt = rng_next(&rng);
    gba_memory_map_clear(&bus.table);
    if (size) CHECK(gba_memory_map_add(&bus.table, ewram, DUALDEX_GBA_EWRAM_BASE, (uint32_t)size, 0, 0, 0, 0));
    CHECK(gba_memory_map_add(&bus.table, iwram, DUALDEX_GBA_IWRAM_BASE, IWRAM_BYTES, 0, 0, 0, 0));

    /* The reader caches discovered bases; keep them alive across some frames, as polling does. */
    const bool reset = rng_below(&rng, 3) != 0;
    if (reset) pokemon_reader_reset();
    corpus_u64((uint64_t)game);
    corpus_buffer(ewram, size);
    corpus_buffer(iwram, IWRAM_BYTES);
    corpus_u64(bus.faults.state); corpus_u64(bus.fail_one_in); corpus_u64(bus.rom_salt); corpus_u64(reset);
    const uint64_t digest = drive_reader(&bus, ewram, size, iwram, cfg, game, index % 16 == 0);
    free(iwram);
    free(ewram);
    return digest;
}

static void fuzz_reader_arguments(void) {
    snprintf(g_case, sizeof(g_case), "reader NULL arguments");
    PartySnapshot party;
    BattleStateRaw battle;
    PlayerLocationRaw location;
    TrainerCardData card;
    static BagData bag;
    static PcBoxRawSnapshot box;
    int8_t stages[7] = {0};
    uint8_t byte = 0;
    CHECK(pokemon_get_game_config((GbaGameId)9999) == NULL || pokemon_get_game_config((GbaGameId)9999)->game_id == GAME_UNKNOWN);
    for (int g = 0; g < GAME_COUNT; g++) {
        const GameMemoryConfig* cfg = pokemon_get_game_config((GbaGameId)GAME_IDS[g]);
        pokemon_reader_reset();
        CHECK(pokemon_read_player_party(NULL, 0, cfg, &party) == 0);
        CHECK(pokemon_read_player_party(&byte, 1, cfg, &party) == 0);
        CHECK(pokemon_read_player_party(&byte, 1, cfg, NULL) == 0);
        CHECK(pokemon_read_enemy_party(NULL, 0, cfg, &party) == 0);
        CHECK(pokemon_read_player_party_gba(NULL, NULL, NULL, 0, cfg, &party) == 0);
        CHECK(pokemon_read_battle_lifecycle(NULL, NULL, NULL, 0, cfg, &battle) == BATTLE_LIFECYCLE_UNKNOWN);
        CHECK(!pokemon_read_player_location_gba(NULL, NULL, NULL, 0, cfg, &location));
        CHECK(!pokemon_read_battle_stat_stages(NULL, 0, cfg, 0, stages));
        CHECK(!pokemon_read_trainer_card(NULL, 0, NULL, 0, GAME_IDS[g], &card));
        CHECK(!pokemon_read_bag(NULL, 0, NULL, 0, GAME_IDS[g], &bag));
        CHECK(pokemon_read_pc_box_gba(NULL, NULL, (GbaGameId)GAME_IDS[g], 0, &box) != PC_BOX_AVAILABLE);
    }
    CHECK(pokemon_read_player_party(&byte, 1, NULL, &party) == 0);
    CHECK(pokemon_scan_ewram_for_party(NULL, 0, &party) == 0);
    for (unsigned i = 0; i < 0x10000; i++) {
        const uint8_t count = pokemon_compute_hns_target_count((uint8_t)i, (uint8_t)(i >> 4), (uint8_t)(i >> 8),
                                                               (uint8_t)(i >> 6), (uint8_t)(i >> 12));
        if (count > DUALDEX_MAX_BATTLERS) CHECK(count <= DUALDEX_MAX_BATTLERS);
    }
}

static void fuzz_reader(void) {
    enum { SNAPSHOTS = 1700, REPLAYED = 102 };
    const uint64_t seed = 0xD0A1DE8ull;
    fuzz_text();
    fuzz_memory_map();
    fuzz_single_records();
    fuzz_reader_arguments();

    uint64_t first[REPLAYED];
    pokemon_reader_reset();
    for (int i = 0; i < SNAPSHOTS; i++) {
        const uint64_t digest = run_snapshot(seed, i);
        if (i < REPLAYED) first[i] = digest;
    }
    /* Same seed, same answers: the harness and the reader hold no hidden or uninitialized state. */
    pokemon_reader_reset();
    for (int i = 0; i < REPLAYED; i++) {
        const uint64_t digest = run_snapshot(seed, i);
        CHECK(digest == first[i]);
    }
    pokemon_reader_reset();
    check_corpus("reader", READER_CORPUS);
    printf("fuzz reader: %d mutated RAM snapshots (+%d replayed) over %d profiles\n", SNAPSHOTS, REPLAYED, GAME_COUNT);
}

/* ------------------------------------------------------------------------------------------ */
/* js_calc_engine.c                                                                             */
/* ------------------------------------------------------------------------------------------ */
#ifdef DUALDEX_FUZZ_JS
#include "js_calc_engine.h"
#pragma GCC diagnostic push
#pragma GCC diagnostic ignored "-Wunused-function" /* header-only helper; only part of it is used */
#include "json_lite.h"
#pragma GCC diagnostic pop

#define BUNDLE_PATH "app/src/main/assets/calc_bundle.js"

static const char GOLDEN[] =
    "{\"gen\":3,\"attacker\":{\"species\":\"Swampert\",\"level\":50,\"nature\":\"Adamant\",\"ability\":\"Torrent\"},"
    "\"defender\":{\"species\":\"Blaziken\",\"level\":50,\"nature\":\"Hardy\",\"ability\":\"Blaze\"},"
    "\"move\":{\"name\":\"Earthquake\"},\"field\":{\"gameType\":\"Singles\"}}";

static char* read_file(const char* path) {
    FILE* f = fopen(path, "rb");
    if (!f) return NULL;
    char* text = NULL;
    if (fseek(f, 0, SEEK_END) == 0) {
        const long size = ftell(f);
        if (size > 0 && fseek(f, 0, SEEK_SET) == 0) {
            text = xmalloc((size_t)size + 1);
            if (fread(text, 1, (size_t)size, f) != (size_t)size) {
                free(text);
                text = NULL;
            } else {
                text[size] = '\0';
            }
        }
    }
    fclose(f);
    return text;
}

/* Same contract as number_reject_reason() in test_js_calc.c, plus: damage is never negative. */
static bool is_damage_number(const jl_value* value) {
    if (!jl_is_num(value)) return false;
    const double number = jl_num(value);
    return isfinite(number) && number == floor(number) && number >= 0.0 && number <= 2147483647.0;
}

/* Smallest, largest and summed value of a non-empty array of damage numbers; false for anything else. */
static bool roll_bounds(const jl_value* rolls, double* min, double* max, double* sum) {
    if (jl_len(rolls) <= 0) return false;
    *min = *max = jl_num(jl_at(rolls, 0));
    *sum = 0.0;
    for (int i = 0; i < jl_len(rolls); i++) {
        const jl_value* roll = jl_at(rolls, i);
        if (!is_damage_number(roll)) return false;
        *min = fmin(*min, jl_num(roll));
        *max = fmax(*max, jl_num(roll));
        *sum += jl_num(roll);
    }
    return true;
}

static bool same_rolls(const jl_value* left, const jl_value* right) {
    if (jl_len(left) <= 0 || jl_len(left) != jl_len(right)) return false;
    for (int i = 0; i < jl_len(left); i++) {
        if (!is_damage_number(jl_at(left, i)) || !is_damage_number(jl_at(right, i))) return false;
        if (jl_num(jl_at(left, i)) != jl_num(jl_at(right, i))) return false;
    }
    return true;
}

/* The generic response shapes of tools/calc-bundler/damage-contract.js; change both together. */
static bool damage_shape_ok(const jl_value* doc) {
    const jl_value* damage = jl_get(doc, "damage");
    const jl_value* min = jl_get(doc, "minDamage");
    const jl_value* max = jl_get(doc, "maxDamage");
    const jl_value* range = jl_get(doc, "range");
    double low, high, sum;
    if (jl_len(damage) <= 0 || jl_len(range) != 2 || !roll_bounds(range, &low, &high, &sum)) return false;
    const double range_min = jl_num(jl_at(range, 0)), range_max = jl_num(jl_at(range, 1));
    if (jl_is_arr(jl_at(damage, 0))) {
        /* One roll list per hit: the bounds are the first and last hit's rolls, only the range is a total. */
        double total_min = 0.0, total_max = 0.0;
        for (int i = 0; i < jl_len(damage); i++) {
            if (!roll_bounds(jl_at(damage, i), &low, &high, &sum)) return false;
            total_min += low;
            total_max += high;
        }
        return same_rolls(min, jl_at(damage, 0)) && same_rolls(max, jl_at(damage, jl_len(damage) - 1)) &&
               range_min == total_min && range_max == total_max;
    }
    if (!roll_bounds(damage, &low, &high, &sum)) return false;
    if (!is_damage_number(min) || !is_damage_number(max) || jl_num(min) != low || jl_num(max) != high) return false;
    if (range_min == low && range_max == high) return true;
    /* Fixed damage repeated once per hit (Parental Bond Seismic Toss): the range is its total. */
    return jl_len(damage) > 1 && jl_len(damage) < 16 && low == high && range_min == sum && range_max == sum;
}

/*
 * NULL (script exception) or one well-formed response: a bare failure, or finite integral damage with
 * consistent bounds. Returns whether the response reports success, and frees it.
 */
static bool check_response(char* response) {
    if (!response) return false;
    bool succeeded = false;
    /* json_lite.h refuses an escaped NUL by design, but the engine legitimately echoes one back in a
     * name. Neutralize it so the rest of that response is still checked. */
    for (char* nul = response; (nul = strstr(nul, "\\u0000")) != NULL; nul += 6) memcpy(nul, "\\ufffd", 6);
    jl_value* doc = jl_parse(response);
    CHECK(doc != NULL);
    if (doc) {
        const jl_value* success = jl_get(doc, "success");
        const jl_value* damage = jl_get(doc, "damage");
        CHECK(jl_is_bool(success));
        succeeded = jl_bool(success) != 0;
        if (!succeeded) {
            CHECK(damage == NULL);
        } else {
            CHECK(damage_shape_ok(doc));
        }
        jl_free(doc);
    }
    free(response);
    return succeeded;
}

/* The checker is the only thing standing between a malformed success and a green run, so prove it. */
static void check_response_selftest(void) {
    static const struct { const char* text; bool valid; } cases[] = {
        {"{\"success\":true,\"damage\":[1,2],\"minDamage\":1,\"maxDamage\":2,\"range\":[1,2]}", true},
        {"{\"success\":true,\"damage\":[0],\"minDamage\":0,\"maxDamage\":0,\"range\":[0,0]}", true},
        {"{\"success\":false,\"error\":\"x\"}", true},
        {"{\"success\":true}", false},
        {"{\"success\":true,\"damage\":[null]}", false},
        {"{\"success\":true,\"damage\":[1],\"minDamage\":1,\"maxDamage\":1,\"range\":[null,1]}", false},
        {"{\"success\":true,\"damage\":[null],\"minDamage\":null,\"maxDamage\":null,\"range\":[null,null]}", false},
        {"{\"success\":true,\"damage\":[],\"minDamage\":1,\"maxDamage\":1,\"range\":[1,1]}", false},
        {"{\"success\":true,\"damage\":[[1,2]],\"minDamage\":1,\"maxDamage\":2,\"range\":[1,2]}", false},
        {"{\"success\":true,\"damage\":[1.5],\"minDamage\":1,\"maxDamage\":2,\"range\":[1,2]}", false},
        {"{\"success\":true,\"damage\":[-1],\"minDamage\":1,\"maxDamage\":2,\"range\":[1,2]}", false},
        {"{\"success\":true,\"damage\":[\"1\"],\"minDamage\":1,\"maxDamage\":1,\"range\":[1,1]}", false},
        {"{\"success\":true,\"damage\":[1],\"maxDamage\":1,\"range\":[1,1]}", false},
        {"{\"success\":true,\"damage\":[1],\"minDamage\":1,\"range\":[1,1]}", false},
        {"{\"success\":true,\"damage\":[1],\"minDamage\":1,\"maxDamage\":1}", false},
        {"{\"success\":true,\"damage\":[1],\"minDamage\":1,\"maxDamage\":1,\"range\":[1]}", false},
        {"{\"success\":true,\"damage\":[1],\"minDamage\":1,\"maxDamage\":1,\"range\":[1,2]}", false},
        {"{\"success\":true,\"damage\":[2,1],\"minDamage\":2,\"maxDamage\":1,\"range\":[2,1]}", false},
        {"{\"success\":true,\"damage\":[1e308],\"minDamage\":1,\"maxDamage\":1,\"range\":[1,1]}", false},
        {"{\"success\":false,\"damage\":[1]}", false},
        /* Rolls that contradict the published bounds. */
        {"{\"success\":true,\"damage\":[999],\"minDamage\":1,\"maxDamage\":2,\"range\":[1,2]}", false},
        {"{\"success\":true,\"damage\":[1,2],\"minDamage\":1,\"maxDamage\":3,\"range\":[1,3]}", false},
        {"{\"success\":true,\"damage\":[1,5,2],\"minDamage\":1,\"maxDamage\":2,\"range\":[1,2]}", false},
        /* Fixed damage once per hit: only equal hits may publish their total. */
        {"{\"success\":true,\"damage\":[50,50],\"minDamage\":50,\"maxDamage\":50,\"range\":[100,100]}", true},
        {"{\"success\":true,\"damage\":[50,50],\"minDamage\":50,\"maxDamage\":50,\"range\":[100,101]}", false},
        {"{\"success\":true,\"damage\":[50,50],\"minDamage\":100,\"maxDamage\":100,\"range\":[100,100]}", false},
        {"{\"success\":true,\"damage\":[1,2],\"minDamage\":1,\"maxDamage\":2,\"range\":[3,3]}", false},
        {"{\"success\":true,\"damage\":[1,1,1,1,1,1,1,1,1,1,1,1,1,1,1,1],\"minDamage\":1,\"maxDamage\":1,\"range\":[16,16]}", false},
        /* One roll list per hit. */
        {"{\"success\":true,\"damage\":[[1,2],[3,4]],\"minDamage\":[1,2],\"maxDamage\":[3,4],\"range\":[4,6]}", true},
        {"{\"success\":true,\"damage\":[[1,2],[3,4]],\"minDamage\":[1,2],\"maxDamage\":[3,4],\"range\":[4,7]}", false},
        {"{\"success\":true,\"damage\":[[1,2],[3,4]],\"minDamage\":4,\"maxDamage\":6,\"range\":[4,6]}", false},
        {"{\"success\":true,\"damage\":[[1,2],[3,4]],\"minDamage\":[1,2],\"maxDamage\":[1,2],\"range\":[4,6]}", false},
        {"{\"success\":true,\"damage\":[[1,2],[null]],\"minDamage\":[1,2],\"maxDamage\":[null],\"range\":[1,2]}", false},
        {"{\"success\":true,\"damage\":[[1,2],[]],\"minDamage\":[1,2],\"maxDamage\":[],\"range\":[1,2]}", false},
        {"{\"success\":true,\"damage\":[[1,2],3],\"minDamage\":[1,2],\"maxDamage\":3,\"range\":[4,5]}", false},
        {"{\"success\":true,\"damage\":[[-1,2],[3,4]],\"minDamage\":[-1,2],\"maxDamage\":[3,4],\"range\":[2,6]}", false},
        {"{\"success\":\"true\"}", false},
        {"{}", false}, {"[]", false}, {"", false}, {"{\"success\":true,\"desc\":\"\\u0000\"}", false}
    };
    for (size_t i = 0; i < sizeof(cases) / sizeof(cases[0]); i++) {
        const size_t length = strlen(cases[i].text);
        char* copy = xmalloc(length + 1);
        memcpy(copy, cases[i].text, length + 1);
        const unsigned long failures = g_failures;
        g_quiet = true;
        (void)check_response(copy);
        g_quiet = false;
        const bool accepted = g_failures == failures;
        g_failures = failures;
        snprintf(g_case, sizeof(g_case), "js response checker self-test %zu", i);
        CHECK(accepted == cases[i].valid);
    }
}

/* A hostile request must not degrade the next honest one. */
static void check_golden(const char* expected) {
    char* again = js_calc_calculate(GOLDEN);
    CHECK(again != NULL && strcmp(again, expected) == 0);
    free(again);
}

static bool request(const char* text, size_t length) {
    corpus_buffer(text, length);
    char* exact = xmalloc(length + 1);
    memcpy(exact, text, length);
    exact[length] = '\0';
    const bool succeeded = check_response(js_calc_calculate(exact));
    free(exact);
    return succeeded;
}

static char* nested(const char* open, const char* close, int depth, const char* core) {
    const size_t o = strlen(open), c = strlen(close), k = strlen(core);
    char* out = xmalloc((o + c) * (size_t)depth + k + 1);
    char* p = out;
    for (int i = 0; i < depth; i++, p += o) memcpy(p, open, o);
    memcpy(p, core, k);
    p += k;
    for (int i = 0; i < depth; i++, p += c) memcpy(p, close, c);
    *p = '\0';
    return out;
}

static void fuzz_js_requests(const char* golden) {
    static const char* const fixed[] = {
        "", " ", "null", "true", "0", "-1", "\"\"", "[]", "{}", "{", "[", "\"", "\\", "nul", "NaN", "Infinity",
        "undefined", "{\"gen\":3}", "{\"attacker\":null}", "{\"attacker\":{},\"defender\":{},\"move\":{}}",
        "{\"attacker\":[],\"defender\":[],\"move\":[],\"field\":[]}", "{\"__proto__\":{\"success\":true}}",
        "{\"constructor\":{\"prototype\":{}},\"gen\":\"__proto__\"}",
        /* Invalid UTF-8: stray continuation, truncated and overlong sequences, encoded surrogate, 0xFF. */
        "\x80", "\xC3", "\"\xE2\x82\"", "\"\xC0\x80\"", "\"\xED\xA0\x80\"", "\xFF\xFE\xFF", "\"\xF5\x90\x80\x80\"",
        "\"\\u0000\"", "{\"move\":{\"name\":\"\\u0000\\ud800\"}}"
    };
    static const char* const names[] = {"Missingno", "", " ", "toString", "__proto__", "Blaziken\\u0000", "\\ud800", "\xF0\x9F\x92\xA5"};
    /* `refused`: outside every field's range (or not a number), so no field may accept it. */
    static const struct { const char* text; bool refused; } numbers[] = {
        {"0", false}, {"-0", false}, {"-1", false}, {"1", false}, {"100", false}, {"101", true}, {"255", true},
        {"65535", true}, {"2147483647", true}, {"-2147483648", true}, {"4294967296", true}, {"1e308", true},
        {"1e999", true}, {"-1e999", true}, {"0.5", true}, {"1e-320", true}, {"null", false}, {"\"50\"", true},
        {"[]", true}, {"{}", true}, {"true", true}, {"NaN", true}, {"Infinity", true}
    };
    for (size_t i = 0; i < sizeof(fixed) / sizeof(fixed[0]); i++) {
        snprintf(g_case, sizeof(g_case), "js fixed request %zu", i);
        request(fixed[i], strlen(fixed[i]));
    }
    CHECK(js_calc_calculate(NULL) == NULL);
    check_golden(golden);

    /* Every truncation of a valid request. */
    for (size_t length = 0; length < sizeof(GOLDEN) - 1; length += 3) {
        snprintf(g_case, sizeof(g_case), "js truncated at %zu", length);
        request(GOLDEN, length);
    }
    check_golden(golden);

    char text[1024];
    for (size_t i = 0; i < sizeof(names) / sizeof(names[0]); i++) {
        for (int where = 0; where < 5; where++) {
            snprintf(g_case, sizeof(g_case), "js unknown name %zu field %d", i, where);
            snprintf(text, sizeof(text),
                     "{\"gen\":3,\"attacker\":{\"species\":\"%s\",\"level\":50,\"ability\":\"%s\",\"item\":\"%s\"},"
                     "\"defender\":{\"species\":\"%s\",\"level\":50},\"move\":{\"name\":\"%s\"},\"field\":{\"gameType\":\"Singles\"}}",
                     where == 0 ? names[i] : "Swampert", where == 1 ? names[i] : "Torrent",
                     where == 2 ? names[i] : "Leftovers", where == 3 ? names[i] : "Blaziken",
                     where == 4 ? names[i] : "Earthquake");
            request(text, strlen(text));
        }
    }
    int numeric_cases = 0, numeric_successes = 0;
    for (size_t i = 0; i < sizeof(numbers) / sizeof(numbers[0]); i++) {
        for (int where = 0; where < 4; where++) {
            snprintf(g_case, sizeof(g_case), "js number %s field %d", numbers[i].text, where);
            const char* n = numbers[i].text;
            snprintf(text, sizeof(text),
                     "{\"gen\":%s,\"attacker\":{\"species\":\"Swampert\",\"level\":%s,\"ivs\":{\"atk\":%s},\"evs\":{\"atk\":%s},"
                     "\"boosts\":{\"atk\":%s},\"curHP\":%s},\"defender\":{\"species\":\"Blaziken\",\"level\":50},"
                     "\"move\":{\"name\":\"Earthquake\"},\"field\":{\"gameType\":\"Singles\"}}",
                     where == 0 ? n : "3", where == 1 ? n : "50", where == 2 ? n : "31", where == 2 ? n : "0",
                     where == 3 ? n : "0", where == 3 ? n : "100");
            const bool succeeded = request(text, strlen(text));
            if (numbers[i].refused) CHECK(!succeeded);
            numeric_cases++;
            if (succeeded) numeric_successes++;
        }
    }
    /* Neither the hostile cases nor the honest ones may quietly disappear. */
    CHECK(numeric_cases == 92 && numeric_successes > 0);
    check_golden(golden);

    /* Nesting past any sane request, up to far beyond the engine's own stack limit. */
    static const int depths[] = {64, 65, 500, 5000, 200000};
    for (size_t i = 0; i < sizeof(depths) / sizeof(depths[0]); i++) {
        snprintf(g_case, sizeof(g_case), "js nesting %d", depths[i]);
        char* arrays = nested("[", "]", depths[i], "");
        char* objects = nested("{\"attacker\":", "}", depths[i], "1");
        request(arrays, strlen(arrays));
        request(objects, strlen(objects));
        request(objects, strlen(objects) / 2);
        free(arrays);
        free(objects);
        check_golden(golden);
    }

    /* A 1 MiB name, then a request the 32 MiB runtime limit cannot even represent as a string. */
    static const size_t huge[] = {1u << 20, 40u << 20};
    for (size_t i = 0; i < sizeof(huge) / sizeof(huge[0]); i++) {
        snprintf(g_case, sizeof(g_case), "js huge string %zu", huge[i]);
        char* text_huge = xmalloc(huge[i] + 1);
        memset(text_huge, 'A', huge[i]);
        text_huge[0] = '"';
        text_huge[huge[i] - 1] = '"';
        text_huge[huge[i]] = '\0';
        corpus_buffer(text_huge, huge[i]);
        char* response = js_calc_calculate(text_huge);
        if (huge[i] > (32u << 20)) CHECK(response == NULL);
        check_response(response);
        free(text_huge);
        check_golden(golden);
    }

    Rng rng = {0x15CA1Cull};
    for (int i = 0; i < 600; i++) {
        snprintf(g_case, sizeof(g_case), "js mutation %d", i);
        char mutated[sizeof(GOLDEN)];
        memcpy(mutated, GOLDEN, sizeof(GOLDEN));
        const uint32_t edits = 1 + rng_below(&rng, 4);
        for (uint32_t e = 0; e < edits; e++) {
            /* NUL included: it simply ends the C string early. */
            const uint32_t at = rng_below(&rng, sizeof(GOLDEN) - 1);
            mutated[at] = (char)rng_next(&rng);
        }
        request(mutated, strlen(mutated));
    }
    check_golden(golden);
}

static void fuzz_js_lifecycle(void) {
    snprintf(g_case, sizeof(g_case), "js uninitialized and out-of-range rulesets");
    js_calc_cleanup_all();
    js_calc_cleanup_all();
    CHECK(js_calc_calculate(GOLDEN) == NULL);
    CHECK(!js_calc_init(NULL));
    CHECK(!js_calc_init_ruleset((JsCalcRuleset)-1, "1"));
    CHECK(!js_calc_init_ruleset(JS_CALC_RULESET_COUNT, "1"));
    CHECK(js_calc_calculate_ruleset((JsCalcRuleset)77, GOLDEN) == NULL);

    /* Bundles that fail to load must leave nothing behind and must not block a later good one. */
    static const char* const broken[] = {"(", "throw 1", "throw {toString(){throw 2}}", "\xFF\xFE", "(function f(){f()})()",
                                         "let a=[];for(;;)a.push(new Array(4096).fill(1))"};
    for (size_t i = 0; i < sizeof(broken) / sizeof(broken[0]); i++) {
        snprintf(g_case, sizeof(g_case), "js broken bundle %zu", i);
        CHECK(!js_calc_init(broken[i]));
        CHECK(js_calc_calculate(GOLDEN) == NULL);
    }
    /* Bundles that load but expose a hostile entry point. */
    static const char* const hostile[] = {
        "", "var DualDexCalc=null", "var DualDexCalc=1", "var DualDexCalc={}", "var DualDexCalc={calculateDamage:1}",
        "var DualDexCalc={calculateDamage(){throw new Error('x')}}",
        "var DualDexCalc={calculateDamage(){throw {toString(){throw 1}}}}",
        "var DualDexCalc={calculateDamage(){return {toString(){throw 1}}}}",
        "var DualDexCalc={calculateDamage(){return Symbol('x')}}",
        "var DualDexCalc={calculateDamage:function f(){return f()+1}}",
        "Object.defineProperty(globalThis,'DualDexCalc',{get(){throw new Error('g')}})",
        "var DualDexCalc={get calculateDamage(){throw new Error('g')}}"
    };
    for (int round = 0; round < 8; round++) {
        for (size_t i = 0; i < sizeof(hostile) / sizeof(hostile[0]); i++) {
            snprintf(g_case, sizeof(g_case), "js hostile bundle %zu round %d", i, round);
            CHECK(js_calc_init(hostile[i]));
            CHECK(js_calc_calculate(GOLDEN) == NULL);
            CHECK(js_calc_calculate(GOLDEN) == NULL);
            js_calc_cleanup();
        }
    }
    for (int i = 0; i < 150; i++) {
        snprintf(g_case, sizeof(g_case), "js init/eval/destroy %d", i);
        const JsCalcRuleset ruleset = (JsCalcRuleset)(i % JS_CALC_RULESET_COUNT);
        CHECK(js_calc_init_ruleset(ruleset, "var DualDexCalc={calculateDamage(s){return s+s.length}}"));
        char* echoed = js_calc_calculate_ruleset(ruleset, "ab");
        CHECK(echoed != NULL && strcmp(echoed, "ab2") == 0);
        free(echoed);
        if (i % 3) js_calc_cleanup_ruleset(ruleset); else js_calc_cleanup_all();
    }
    js_calc_cleanup_all();
}

static void fuzz_js(void) {
    check_response_selftest();
    /* First, so the shipped bundle below also proves that nothing hostile lingers in the slots. */
    fuzz_js_lifecycle();
    snprintf(g_case, sizeof(g_case), "js shipped bundle");
    char* bundle = read_file(BUNDLE_PATH);
    CHECK(bundle != NULL);
    if (!bundle) return;
    CHECK(js_calc_init(bundle));
    char* golden = js_calc_calculate(GOLDEN);
    CHECK(golden != NULL && strstr(golden, "\"success\":true") != NULL);
    if (golden) fuzz_js_requests(golden);
    free(golden);
    js_calc_cleanup_all();
    free(bundle);
    check_corpus("js", JS_CORPUS);
    printf("fuzz js: shipped calculator bundle, hostile requests and lifecycles\n");
}
#endif

int main(int argc, char** argv) {
    const char* section = argc > 1 ? argv[1] : "";
    const bool all = section[0] == '\0';
    bool ran = false;
    if (all || strcmp(section, "reader") == 0) {
        fuzz_reader();
        ran = true;
    }
#ifdef DUALDEX_FUZZ_JS
    if (all || strcmp(section, "js") == 0) {
        fuzz_js();
        ran = true;
    }
#endif
    if (!ran) {
        fprintf(stderr, "unknown or not compiled-in section: %s\n", section);
        return 2;
    }
    printf("native fuzz corpus: %lu checks, %lu failures\n", g_checks, g_failures);
    return g_failures ? 1 : 0;
}
