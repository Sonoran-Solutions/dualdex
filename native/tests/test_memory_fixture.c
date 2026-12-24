#define _POSIX_C_SOURCE 200809L
#include "memory_fixture.h"

#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

#define CHECK(condition) do { if (!(condition)) { \
    fprintf(stderr, "%s:%d: %s\n", __FILE__, __LINE__, #condition); exit(1); \
} } while (0)

static MemoryFixture fixture;
static uint8_t ewram[DUALDEX_GBA_EWRAM_SIZE], iwram[DUALDEX_GBA_IWRAM_SIZE];
static char directory[] = "/tmp/dualdex-memory-fixture-XXXXXX";
static char ewram_path[128], iwram_path[128];
static MemoryFixtureRegion regions[2];
static unsigned checks;

/* Literal addresses deliberately independent of the production config. Provenance:
 * vanilla: docs/VANILLA_CALCULATOR_EVIDENCE.md section 7;
 * H&S release (not source-build): docs/HNS_2_0_5_COMPATIBILITY_EVIDENCE.md 11.5/11.6.
 * Every byte below is invented; no captured mon, ROM, save, or player identity. */
static const struct {
    GbaGameId game;
    uint32_t party, count, enemy, enemy_count;
} layouts[] = {
    {GAME_FIRERED, 0x24284, 0x24029, 0x2402C, 0x2402A},
    {GAME_EMERALD, 0x244EC, 0x244E9, 0x24744, 0x244EA},
    {GAME_HEART_AND_SOUL, 0x34764, 0x342A4, 0x342B4, 0x342A5}
};

static void put16(uint8_t* p, uint16_t v) { p[0] = (uint8_t)v; p[1] = (uint8_t)(v >> 8); }
static void put32(uint8_t* p, uint32_t v) {
    for (unsigned i = 0; i < 4; i++) p[i] = (uint8_t)(v >> (8 * i));
}

/* Minimal synthetic GAEM writer, not a decoder. PID 24 selects GAEM; the nonzero
 * checksum and XOR key exercise production decryption, including layout bitfields. */
static void mon(uint8_t* p, uint16_t species, bool expansion) {
    uint8_t plain[48] = {0};
    memset(p, 0, 100);
    put32(p, 24); put32(p + 4, 0x12345678u);
    p[8] = p[20] = 0xFF; /* Empty nickname and OT. */
    p[18] = expansion ? 4 << 3 : 0;
    put16(plain, species | (expansion ? 3 << 11 : 0));
    put16(plain + 2, 15); put32(plain + 4, 8000);
    put16(plain + 12, expansion ? (900 | (7 << 11)) : 33);
    plain[20] = expansion ? (20 | 0x80) : 20;
    plain[24] = 10;
    put32(plain + 40, 0x8000001Fu); /* HP IV=31; ability bit / gigantamax bit. */
    put32(plain + 44, expansion ? 2u << 29 : 0);
    uint16_t sum = 0;
    for (unsigned i = 0; i < sizeof(plain); i += 2)
        sum += (uint16_t)(plain[i] | ((uint16_t)plain[i + 1] << 8));
    CHECK(sum != 0);
    put16(p + 28, sum);
    const uint32_t key = 24u ^ 0x12345678u;
    for (unsigned i = 0; i < sizeof(plain); i++)
        p[32 + i] = plain[i] ^ (uint8_t)(key >> (8 * (i % 4)));
    p[84] = 20;
    put16(p + 86, 40); put16(p + 88, 60);
    for (unsigned i = 90; i < 100; i += 2) put16(p + i, 30 + (i - 90));
}

static void cleanup(void) {
    unlink(ewram_path); unlink(iwram_path); rmdir(directory);
}
static void write_file(const char* path, const uint8_t* bytes, size_t length, bool extra) {
    FILE* file = fopen(path, "wb");
    CHECK(file);
    CHECK(fwrite(bytes, 1, length, file) == length);
    if (extra) CHECK(fputc(0, file) != EOF);
    CHECK(fclose(file) == 0);
}
static void write_pair(void) {
    write_file(ewram_path, ewram, sizeof(ewram), false);
    write_file(iwram_path, iwram, sizeof(iwram), false);
}
static MemoryReplay replay(unsigned layout) {
    write_pair();
    CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);
    MemoryReplay out;
    CHECK(memory_fixture_replay(&fixture, layouts[layout].game, &out));
    checks++;
    return out;
}
static void location(uint32_t base, bool hns) {
    uint8_t* p = ewram + base;
    unsigned pos = hns ? 4 : 0, loc = hns ? 8 : 4, escape = hns ? 0x28 : 0x24;
    put16(p + pos, 12); put16(p + pos + 2, 34);
    p[loc] = 3; p[loc + 1] = 7; p[loc + 2] = 2;
    put16(p + loc + 4, 100); put16(p + loc + 6, 200);
    p[escape] = 1; p[escape + 1] = 2;
}
static void synthetic(unsigned layout) {
    memset(ewram, 0, sizeof(ewram)); memset(iwram, 0, sizeof(iwram));
    bool hns = layout == 2;
    ewram[layouts[layout].count] = ewram[layouts[layout].enemy_count] = 1;
    mon(ewram + layouts[layout].party, hns ? 1001 : 25, hns);
    mon(ewram + layouts[layout].enemy, 19, hns);
    if (hns) {
        put32(iwram + 0x41D8, 0x020124A4u + 92);
        location(0x124A4 + 92, true);
        iwram[0x6011] = 2; /* gMain.inBattle, bit 1. */
        ewram[0xB0] = 2; /* Wild single; outcome/type flags are zero. */
        ewram[0x238] = 0; ewram[0x239] = 1;
        /* Both battlers map to party slot 0; live HP differs from party HP. */
        put16(ewram + 0x420, 1001); put16(ewram + 0x420 + 0x2A, 31);
        put16(ewram + 0x420 + 0x88, 19); put16(ewram + 0x420 + 0x88 + 0x2A, 22);
    } else {
        const GameMemoryConfig* cfg = pokemon_get_game_config(layouts[layout].game);
        put32(iwram + (cfg->save_block1_ptr_gba_address - DUALDEX_GBA_IWRAM_BASE),
              cfg->save_block1_base_gba_address + 4u);
        location((cfg->save_block1_base_gba_address - DUALDEX_GBA_EWRAM_BASE) + 4u, false);
        iwram[(cfg->main_struct_gba_address - DUALDEX_GBA_IWRAM_BASE) + cfg->main_in_battle_byte_offset] =
            (uint8_t)(1u << cfg->main_in_battle_bit);
        ewram[cfg->battlers_count_offset] = 2;
        ewram[cfg->battler_positions_offset] = 0;
        ewram[cfg->battler_positions_offset + 1] = 1;
        put16(ewram + cfg->battle_mons_offset, 25);
        put16(ewram + cfg->battle_mons_offset + cfg->battle_mons_hp_offset, 31);
        put16(ewram + cfg->battle_mons_offset + cfg->battle_mons_size, 19);
        put16(ewram + cfg->battle_mons_offset + cfg->battle_mons_size + cfg->battle_mons_hp_offset, 22);
    }
}

static void test_replay(void) {
    for (unsigned l = 0; l < 3; l++) {
        synthetic(l);
        MemoryReplay out = replay(l);
        CHECK(out.player.count == 1);
        const ParsedPokemon* p = &out.player.members[0];
        CHECK(p->is_valid && p->species == (l == 2 ? 1001 : 25));
        CHECK(p->level == 20 && p->max_hp == 60 && p->attack == 30);
        CHECK(p->held_item == 15 && p->experience == 8000 && p->hp_ev == 10 && p->hp_iv == 31);
        CHECK(p->moves[0] == (l == 2 ? 900 : 33) && p->pp[0] == 20);
        CHECK(p->ability_slot_known && p->ability_slot == (l == 2 ? 2 : 1));
        CHECK(p->gigantamax_factor == (l == 2));
        CHECK(p->hidden_nature == (l == 2 ? (24 ^ 4) : 24));
        CHECK(p->current_hp == 31);
        CHECK(out.location.is_valid && out.location.map_group == 3 && out.location.map_num == 7);
        CHECK(out.location.x == 100 && out.location.y == 200 && out.location.local_x == 12);
        if (l == 2) {
            CHECK(out.battle.lifecycle == BATTLE_LIFECYCLE_ACTIVE);
            CHECK(out.battle.kind == BATTLE_KIND_WILD_SINGLE);
            CHECK(out.player.active_battler_known && out.player.active_battler_slot == 0);
            CHECK(out.enemy.count == 1 && out.enemy.members[0].current_hp == 22);
            CHECK(out.enemy.active_battler_index == 1);
        } else {
            CHECK(out.battle.lifecycle == BATTLE_LIFECYCLE_ACTIVE);
            CHECK(out.battle.kind == BATTLE_KIND_WILD_SINGLE);
            CHECK(out.player.active_battler_known && out.player.active_battler_slot == 0);
            CHECK(out.enemy.count == 1 && out.enemy.members[0].current_hp == 22);
            CHECK(out.enemy.active_battler_index == 1);
        }
        /* Determinism across a different prior game and repeated loads. */
        MemoryReplay ignored;
        CHECK(memory_fixture_replay(&fixture, GAME_HEART_AND_SOUL, &ignored));
        MemoryReplay again = replay(l);
        CHECK(memcmp(&out, &again, sizeof(out)) == 0);
    }
}

static void test_bad_content(void) {
    for (unsigned l = 0; l < 3; l++) {
        synthetic(l);
        const uint8_t counts[] = {0, 2, 6, 7, 255};
        for (unsigned i = 0; i < sizeof(counts); i++) {
            ewram[layouts[l].count] = counts[i];
            MemoryReplay out = replay(l);
            CHECK(out.player.count == 0 && !out.player.active_battler_known);
            CHECK(!out.player.members[0].is_valid);
        }
        ewram[layouts[l].count] = 1;
        const uint16_t invalid[] = {0, 2000, 2047};
        for (unsigned i = 0; i < sizeof(invalid) / sizeof(invalid[0]); i++) {
            mon(ewram + layouts[l].party, invalid[i], l == 2);
            CHECK(replay(l).player.count == 0);
        }
        /* Native numeric validation cannot establish species membership. Preserve the raw
         * unknown ID; the production data-pack/UI boundary owns its unknown label. */
        mon(ewram + layouts[l].party, 1999, l == 2);
        MemoryReplay unknown = replay(l);
        CHECK(unknown.player.count == 1 && unknown.player.members[0].species == 1999);
        ewram[layouts[l].party + 32] ^= 1; /* Bad checksum. */
        CHECK(replay(l).player.count == 0);
    }
    synthetic(2);
    ewram[0x342A5] = 2; /* Enemy count names an empty second slot. */
    CHECK(replay(2).enemy.count == 0);
    ewram[0x342A5] = 1;
    iwram[0x6011] = 0; /* Stale enemy bytes after battle. */
    MemoryReplay ended = replay(2);
    CHECK(ended.enemy.count == 0 && ended.battle.lifecycle == BATTLE_LIFECYCLE_INACTIVE);
}

static void test_pointers(void) {
    const uint32_t shifts[] = {0, 4, 88, 124};
    for (unsigned i = 0; i < sizeof(shifts) / sizeof(shifts[0]); i++) {
        synthetic(2);
        memset(ewram + 0x124A4, 0, 256);
        location(0x124A4 + shifts[i], true);
        put32(iwram + 0x41D8, 0x020124A4u + shifts[i]);
        CHECK(replay(2).location.x == 100);
    }
    const uint32_t invalid[] = {
        0, 0x08000000, 0x030041D8, 0xFFFFFFFF, 0x02000000,
        0x020124A0, 0x020124A5, 0x020124A6, 0x02012524, 0x0203FFFC, 0x02040000
    };
    for (unsigned i = 0; i < sizeof(invalid) / sizeof(invalid[0]); i++) {
        synthetic(2);
        put32(iwram + 0x41D8, invalid[i]);
        MemoryReplay out = replay(2);
        CHECK(!out.location.is_valid && out.location.x == 0);
        CHECK(out.player.count == 1); /* Bad pointer must not destroy independent party data. */
    }
}

static void assert_unloaded(void) {
    uint8_t byte = 0xA5;
    CHECK(memory_fixture_ewram(&fixture) == NULL);
    CHECK(!memory_fixture_read(&fixture, 0x02000000, &byte, 1) && byte == 0xA5);
    CHECK(!memory_fixture_read(&fixture, 0x03000000, &byte, 1));
    MemoryReplay out;
    memset(&out, 0xA5, sizeof(out));
    CHECK(!memory_fixture_replay(&fixture, GAME_FIRERED, &out));
    CHECK(out.player.count == 0 && !out.location.is_valid);
    checks++;
}
static void test_loading(void) {
    synthetic(0); write_pair();
    CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);
    MemoryFixtureRegion reversed[] = {regions[1], regions[0]};
    CHECK(memory_fixture_load(&fixture, reversed, 2) == FIXTURE_OK);
    CHECK(memcmp(memory_fixture_ewram(&fixture), ewram, sizeof(ewram)) == 0);
    uint8_t bytes[4] = {0};
    CHECK(memory_fixture_read(&fixture, 0x0203FFFF, bytes, 1));
    CHECK(memory_fixture_read(&fixture, 0x03007FFC, bytes, 4));
    const uint32_t bad[] = {0x01FFFFFF, 0x0203FFFF, 0x02040000, 0x03007FFF,
                            0x03008000, 0x08000000, 0xFFFFFFFF};
    for (unsigned i = 0; i < sizeof(bad) / sizeof(bad[0]); i++) {
        memset(bytes, 0xA5, sizeof(bytes));
        CHECK(!memory_fixture_read(&fixture, bad[i], bytes, sizeof(bytes)));
        CHECK(bytes[0] == 0xA5 && bytes[3] == 0xA5);
    }
    CHECK(!memory_fixture_read(&fixture, 0x02000000, bytes, SIZE_MAX));
    CHECK(!memory_fixture_read(&fixture, 0x02000000, bytes, 0));
    CHECK(!memory_fixture_read(&fixture, 0x02000000, NULL, 1));
    CHECK(!memory_fixture_read(NULL, 0x02000000, bytes, 1));
    /* Byte reads need not be aligned; pointer alignment is checked by production readers. */
    CHECK(memory_fixture_read(&fixture, 0x02000001, bytes, 3));

    for (unsigned r = 0; r < 2; r++) {
        const uint8_t* data = r ? iwram : ewram;
        size_t length = r ? sizeof(iwram) : sizeof(ewram);
        const size_t short_lengths[] = {0, 1, length - 1};
        for (unsigned i = 0; i < 3; i++) {
            write_pair();
            CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);
            write_file(regions[r].path, data, short_lengths[i], false);
            CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_BAD_LENGTH);
            assert_unloaded();
        }
        write_pair(); write_file(regions[r].path, data, length, true);
        CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_BAD_LENGTH);
        assert_unloaded();
    }
    write_pair();
    MemoryFixtureRegion bad_regions[] = {regions[0], regions[1]};
    const uint32_t bad_bases[] = {0, 0x08000000, 0x02000001, 0x02000004, 0x03000000};
    for (unsigned i = 0; i < sizeof(bad_bases) / sizeof(bad_bases[0]); i++) {
        bad_regions[0].start = bad_bases[i];
        CHECK(memory_fixture_load(&fixture, bad_regions, 2) == FIXTURE_INVALID_REGION);
        assert_unloaded();
    }
    CHECK(memory_fixture_load(&fixture, regions, 1) == FIXTURE_INVALID_REGION);
    CHECK(memory_fixture_load(&fixture, regions, 3) == FIXTURE_INVALID_REGION);
    CHECK(memory_fixture_load(&fixture, NULL, 2) == FIXTURE_INVALID_REGION);
    CHECK(memory_fixture_load(NULL, regions, 2) == FIXTURE_INVALID_REGION);
    bad_regions[0] = regions[0]; bad_regions[1].path = NULL;
    CHECK(memory_fixture_load(&fixture, bad_regions, 2) == FIXTURE_INVALID_REGION);
    assert_unloaded();
    CHECK(unlink(iwram_path) == 0);
    CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_IO_ERROR);
    assert_unloaded();
    write_pair();
    MemoryFixtureRegion swapped[] = {{0x02000000, iwram_path}, {0x03000000, ewram_path}};
    CHECK(memory_fixture_load(&fixture, swapped, 2) == FIXTURE_BAD_LENGTH);
    assert_unloaded();
}

static void test_unsupported(void) {
    synthetic(0); write_pair();
    CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);
    const GbaGameId unsupported[] = {GAME_UNKNOWN, GAME_UNBOUND, GAME_RUBY, (GbaGameId)999};
    for (unsigned i = 0; i < sizeof(unsupported) / sizeof(unsupported[0]); i++) {
        MemoryReplay out;
        CHECK(!memory_fixture_replay(&fixture, unsupported[i], &out));
        CHECK(out.player.count == 0 && out.enemy.count == 0 && !out.location.is_valid);
        CHECK(out.battle.lifecycle == BATTLE_LIFECYCLE_UNKNOWN);
        checks++;
    }
    /* Also exercise the production unknown-layout boundary directly; the harness
     * allowlist alone would not detect a reader regression to a fallback config. */
    CHECK(pokemon_get_game_config(GAME_UNKNOWN) == NULL);
    PartySnapshot party;
    CHECK(pokemon_read_player_party_gba(memory_fixture_read, &fixture,
          memory_fixture_ewram(&fixture), sizeof(ewram), NULL, &party) == 0);
}

static void test_pc_box_replay(void) {
    const struct { GbaGameId game; uint32_t pointer, base; } pcs[] = {
        {GAME_FIRERED, 0x5010, 0x29314},
        {GAME_LEAFGREEN, 0x5010, 0x29314},
        {GAME_EMERALD, 0x5D94, 0x29808},
        {GAME_EMERALD_LEGACY, 0x5F74, 0x2982C},
        {GAME_EMERALD_KAIZO, 0x5D94, 0x29808}
    };
    for (size_t i = 0; i < sizeof(pcs) / sizeof(pcs[0]); i++) {
        synthetic((pcs[i].game == GAME_FIRERED || pcs[i].game == GAME_LEAFGREEN) ? 0u : 1u);
        const uint32_t base = pcs[i].base + 124;
        put32(iwram + pcs[i].pointer, DUALDEX_GBA_EWRAM_BASE + base);
        ewram[base] = 13;
        uint8_t* box = ewram + base + 4 + 13 * 30 * 80;
        uint8_t bytes[100];
        mon(bytes, 25, false);
        memcpy(box + 2 * 80, bytes, 80);
        bytes[32] ^= 1;
        memcpy(box + 3 * 80, bytes, 80);
        mon(bytes, 19, false);
        memcpy(box + 29 * 80, bytes, 80);
        write_pair();
        CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);

        PcBoxRawSnapshot pc;
        CHECK(pokemon_read_pc_box_gba(memory_fixture_read, &fixture, pcs[i].game, -1, &pc) == PC_BOX_AVAILABLE);
        CHECK(pc.box_index == 13 && pc.current_box == 13 && pc.box_count == 14 && pc.slot_count == 30);
        const ParsedPokemon* boxed = &pc.slots[2].mon;
        CHECK(boxed->species == 25 && boxed->held_item == 15 && boxed->moves[0] == 33);
        CHECK(boxed->hp_iv == 31 && boxed->hp_ev == 10 && boxed->nature == 24 && boxed->ability_slot == 1);
        CHECK(boxed->level == 0 && boxed->max_hp == 0 && boxed->attack == 0);
        CHECK(pc.slots[0].mon.species == 0 && pc.slots[3].mon.species == 0 && pc.slots[29].mon.species == 19);
        CHECK(memcmp(fixture.ewram, ewram, sizeof(ewram)) == 0);
        CHECK(memcmp(fixture.iwram, iwram, sizeof(iwram)) == 0);
        checks++;
        CHECK(pokemon_read_pc_box_gba(memory_fixture_read, &fixture, pcs[i].game, 0, &pc) == PC_BOX_AVAILABLE);
        CHECK(pc.box_index == 0 && pc.current_box == 13);
        for (unsigned slot = 0; slot < pc.slot_count; slot++) CHECK(pc.slots[slot].mon.species == 0);
        checks++;

        put32(iwram + pcs[i].pointer, 0x0203FFFC);
        write_pair();
        CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);
        CHECK(pokemon_read_pc_box_gba(memory_fixture_read, &fixture, pcs[i].game, 0, &pc) == PC_BOX_UNREADABLE);
        CHECK(pc.slot_count == 0 && pc.box_count == 0);
        checks++;
    }

    /* Static-base (no gPokemonStoragePtr, ASLR range 0) PC Box replay for Ruby V1.1 & Sapphire Rev 2. */
    const GbaGameId static_pcs[] = {GAME_RUBY, GAME_SAPPHIRE};
    for (size_t i = 0; i < sizeof(static_pcs) / sizeof(static_pcs[0]); i++) {
        synthetic(1u);
        const uint32_t base = 0x300A0u;
        ewram[base] = 13u;
        uint8_t* box = ewram + base + 4u + 13u * 30u * 80u;
        uint8_t bytes[100];
        mon(bytes, 25, false);
        memcpy(box + 2 * 80, bytes, 80);
        mon(bytes, 19, false);
        memcpy(box + 29 * 80, bytes, 80);
        write_pair();
        CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);

        PcBoxRawSnapshot pc;
        CHECK(pokemon_read_pc_box_gba(memory_fixture_read, &fixture, static_pcs[i], -1, &pc) == PC_BOX_AVAILABLE);
        CHECK(pc.box_index == 13 && pc.current_box == 13 && pc.box_count == 14 && pc.slot_count == 30);
        CHECK(pc.slots[2].mon.species == 25 && pc.slots[29].mon.species == 19);
        CHECK(pokemon_read_pc_box_gba(memory_fixture_read, &fixture, static_pcs[i], 0, &pc) == PC_BOX_AVAILABLE);
        for (unsigned slot = 0; slot < pc.slot_count; slot++) CHECK(pc.slots[slot].mon.species == 0);
        CHECK(pokemon_read_pc_box_gba(memory_fixture_read, &fixture, static_pcs[i], 14, &pc) == PC_BOX_UNREADABLE);
        checks++;
    }
}

typedef struct {
    MemoryFixture* fixture;
    bool has_rev;
    uint8_t rev;
} FireRedRomReadCtx;

static bool firered_rom_fixture_read(void* user, uint32_t address, uint8_t* out, size_t length) {
    const FireRedRomReadCtx* ctx = (const FireRedRomReadCtx*)user;
    if (address == 0x080000BCu && length == 1u) {
        if (!ctx->has_rev) return false;
        *out = ctx->rev;
        return true;
    }
    return memory_fixture_read(ctx->fixture, address, out, length);
}

/* ---- Vanilla Emerald & FireRed battle-UI & lifecycle audit fixtures ---- */

static void vanilla_write_battle_mon(uint8_t* mon_dst, uint16_t species, uint16_t hp,
                                     const uint8_t stages[8]) {
    memset(mon_dst, 0, 88);
    put16(mon_dst, species);
    if (stages) {
        memcpy(mon_dst + 0x18, stages, 8);
    } else {
        memset(mon_dst + 0x18, 6, 8);
    }
    put16(mon_dst + 0x28, hp);
    mon_dst[0x2A] = 20;
    put16(mon_dst + 0x2C, 60);
}

static void vanilla_setup_two_mon_sides(unsigned layout_idx) {
    synthetic(layout_idx);
    ewram[layouts[layout_idx].count] = 2;
    ewram[layouts[layout_idx].enemy_count] = 2;
    mon(ewram + layouts[layout_idx].party, 25, false);
    mon(ewram + layouts[layout_idx].party + 100, 1, false);
    mon(ewram + layouts[layout_idx].enemy, 19, false);
    mon(ewram + layouts[layout_idx].enemy + 100, 16, false);
}

static void test_vanilla_battle_ui_and_lifecycle(void) {
    for (unsigned l = 0; l < 2; l++) {
        const GbaGameId game = layouts[l].game;
        const GameMemoryConfig* prod_cfg = pokemon_get_game_config(game);
        CHECK(prod_cfg != NULL);
        CHECK(prod_cfg->main_struct_gba_address != 0);
        CHECK(prod_cfg->battle_mons_offset == ((game == GAME_FIRERED) ? 0x23BE4u : 0x24084u));
        CHECK(prod_cfg->absent_battler_flags_offset == ((game == GAME_FIRERED) ? 0x23D70u : 0x24210u));

        /* 1. Out-of-battle / stale EWRAM stays INACTIVE with gMain.inBattle == 0. */
        vanilla_setup_two_mon_sides(l);
        const uint8_t boosted[8] = {6, 8, 5, 6, 7, 6, 6, 6};
        vanilla_write_battle_mon(ewram + prod_cfg->battle_mons_offset, 25, 33, boosted);
        vanilla_write_battle_mon(ewram + prod_cfg->battle_mons_offset + 88, 19, 17, NULL);
        iwram[(prod_cfg->main_struct_gba_address - DUALDEX_GBA_IWRAM_BASE) + prod_cfg->main_in_battle_byte_offset] = 0;
        write_pair();
        CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);
        pokemon_reader_reset();

        BattleStateRaw raw_battle;
        CHECK(pokemon_read_battle_lifecycle(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), prod_cfg, &raw_battle) ==
              BATTLE_LIFECYCLE_INACTIVE);
        CHECK(raw_battle.kind == BATTLE_KIND_NONE);

        PartySnapshot player_snap, enemy_snap;
        CHECK(pokemon_read_player_party_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), prod_cfg, &player_snap) == 2);
        CHECK(!player_snap.active_battler_known && player_snap.active_battler_slot == -1);
        CHECK(pokemon_read_enemy_party_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), prod_cfg, &enemy_snap) == 0);

        ActiveEnemyInfo enemy_info;
        CHECK(pokemon_resolve_active_enemy(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), prod_cfg,
              &enemy_snap, &enemy_info) == ACTIVE_ENEMY_NONE_ACTIVE);
        CHECK(enemy_info.party_slot == -1 && enemy_info.battler_index == -1);

        CHECK(pokemon_read_battle_presence(memory_fixture_ewram(&fixture), sizeof(ewram), prod_cfg) == 2);
        CHECK(pokemon_read_battle_presence_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), prod_cfg) == 0);
        CHECK(pokemon_read_battle_ui_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), prod_cfg) == 5u);

        int8_t stages[7] = {0};
        CHECK(pokemon_read_battle_stat_stages_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), prod_cfg, 0, stages));
        CHECK(stages[0] == 2 && stages[1] == -1 && stages[2] == 0 && stages[3] == 1);
        checks++;

        /* 2. Production config active Singles wild & trainer battle + Emerald Battle UI decoding. */
        vanilla_setup_two_mon_sides(l);
        iwram[(prod_cfg->main_struct_gba_address - DUALDEX_GBA_IWRAM_BASE) + prod_cfg->main_in_battle_byte_offset] =
            (uint8_t)(1u << prod_cfg->main_in_battle_bit);
        put32(ewram + prod_cfg->battle_type_flags_offset, 0u); /* Wild single */
        ewram[prod_cfg->battlers_count_offset] = 2;
        ewram[prod_cfg->battle_outcome_offset] = 0;
        ewram[prod_cfg->battler_positions_offset] = 0;
        ewram[prod_cfg->battler_positions_offset + 1] = 1;
        put16(ewram + prod_cfg->battler_party_indexes_offset, 1);     /* Player switched to slot 1 */
        put16(ewram + prod_cfg->battler_party_indexes_offset + 2, 0); /* Opponent slot 0 */
        ewram[prod_cfg->absent_battler_flags_offset] = 0;
        vanilla_write_battle_mon(ewram + prod_cfg->battle_mons_offset, 1, 29, NULL);
        vanilla_write_battle_mon(ewram + prod_cfg->battle_mons_offset + 88, 19, 17, NULL);
        if (game == GAME_EMERALD) {
            put32(iwram + (prod_cfg->battle_main_func_gba_address - DUALDEX_GBA_IWRAM_BASE),
                  prod_cfg->action_selection_func_ptr);
            put32(iwram + (prod_cfg->battler_controller_funcs_gba_address - DUALDEX_GBA_IWRAM_BASE),
                  prod_cfg->handle_input_choose_action_func_ptr);
            ewram[prod_cfg->action_selection_cursor_gba_address - DUALDEX_GBA_EWRAM_BASE] = 3;
            ewram[prod_cfg->move_selection_cursor_gba_address - DUALDEX_GBA_EWRAM_BASE] = 2;
        }
        write_pair();
        CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);
        pokemon_reader_reset();

        CHECK(pokemon_read_battle_lifecycle(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), prod_cfg, &raw_battle) ==
              BATTLE_LIFECYCLE_ACTIVE);
        CHECK(raw_battle.kind == BATTLE_KIND_WILD_SINGLE);
        CHECK(pokemon_read_battle_presence_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), prod_cfg) == 1);
        CHECK(pokemon_read_player_party_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), prod_cfg, &player_snap) == 2);
        CHECK(player_snap.active_battler_known && player_snap.active_battler_slot == 1);
        CHECK(player_snap.active_battler_index == 0);
        CHECK(player_snap.members[1].current_hp == 29 && player_snap.members[0].current_hp == 40);
        CHECK(pokemon_resolve_active_enemy(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), prod_cfg,
              &enemy_snap, &enemy_info) == ACTIVE_ENEMY_SLOT);
        CHECK(enemy_snap.count == 2 && enemy_snap.members[0].current_hp == 17);
        CHECK(enemy_info.party_slot == 0 && enemy_info.battler_index == 1 && enemy_info.opponent_battlers == 1);

        if (game == GAME_FIRERED) {
            /* Without ROM header revision (0x080000BC), FireRed battle UI fails closed to UNKNOWN (5). */
            CHECK(pokemon_read_battle_ui_gba(memory_fixture_read, &fixture,
                  memory_fixture_ewram(&fixture), sizeof(ewram), prod_cfg) == 5u);
            FireRedRomReadCtx rom_ctx = {&fixture, true, 0u};
            for (uint8_t rev = 0u; rev <= 1u; rev++) {
                const uint32_t shift = (uint32_t)rev * prod_cfg->battle_ui_rev1_rom_shift;
                rom_ctx.rev = rev;
                put32(iwram + (prod_cfg->battle_main_func_gba_address - DUALDEX_GBA_IWRAM_BASE),
                      (prod_cfg->action_selection_func_ptr & ~1u) + shift + 1u);
                put32(iwram + (prod_cfg->battler_controller_funcs_gba_address - DUALDEX_GBA_IWRAM_BASE),
                      (prod_cfg->handle_input_choose_action_func_ptr & ~1u) + shift + 1u);
                ewram[prod_cfg->action_selection_cursor_gba_address - DUALDEX_GBA_EWRAM_BASE] = 3;
                ewram[prod_cfg->move_selection_cursor_gba_address - DUALDEX_GBA_EWRAM_BASE] = 2;
                write_pair();
                CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);
                uint32_t ui = pokemon_read_battle_ui_gba(firered_rom_fixture_read, &rom_ctx,
                      memory_fixture_ewram(&fixture), sizeof(ewram), prod_cfg);
                CHECK((ui & 15u) == 1u && ((ui >> 8) & 7u) == 4u && ((ui >> 12) & 7u) == 3u);

                /* Cross-revision pointer (e.g. Rev 1 pointer when 0x080000BC==0, or vice versa) must refuse. */
                const uint32_t wrong_shift = (uint32_t)(1u - rev) * prod_cfg->battle_ui_rev1_rom_shift;
                put32(iwram + (prod_cfg->battler_controller_funcs_gba_address - DUALDEX_GBA_IWRAM_BASE),
                      (prod_cfg->handle_input_choose_action_func_ptr & ~1u) + wrong_shift + 1u);
                write_pair();
                CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);
                CHECK((pokemon_read_battle_ui_gba(firered_rom_fixture_read, &rom_ctx,
                      memory_fixture_ewram(&fixture), sizeof(ewram), prod_cfg) & 15u) == 4u);

                put32(iwram + (prod_cfg->battler_controller_funcs_gba_address - DUALDEX_GBA_IWRAM_BASE),
                      (prod_cfg->handle_input_choose_move_func_ptr & ~1u) + shift + 1u);
                write_pair();
                CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);
                CHECK((pokemon_read_battle_ui_gba(firered_rom_fixture_read, &rom_ctx,
                      memory_fixture_ewram(&fixture), sizeof(ewram), prod_cfg) & 15u) == 2u);

                put32(iwram + (prod_cfg->battler_controller_funcs_gba_address - DUALDEX_GBA_IWRAM_BASE),
                      (prod_cfg->controller_wait_for_string_func_ptr & ~1u) + shift + 1u);
                write_pair();
                CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);
                CHECK((pokemon_read_battle_ui_gba(firered_rom_fixture_read, &rom_ctx,
                      memory_fixture_ewram(&fixture), sizeof(ewram), prod_cfg) & 15u) == 8u);

                put32(iwram + (prod_cfg->battle_main_func_gba_address - DUALDEX_GBA_IWRAM_BASE),
                      (prod_cfg->run_turn_actions_func_ptr & ~1u) + shift + 1u);
                write_pair();
                CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);
                CHECK((pokemon_read_battle_ui_gba(firered_rom_fixture_read, &rom_ctx,
                      memory_fixture_ewram(&fixture), sizeof(ewram), prod_cfg) & 15u) == 7u);
            }
            rom_ctx.rev = 2u;
            CHECK(pokemon_read_battle_ui_gba(firered_rom_fixture_read, &rom_ctx,
                  memory_fixture_ewram(&fixture), sizeof(ewram), prod_cfg) == 5u);
        } else {
            uint32_t ui = pokemon_read_battle_ui_gba(memory_fixture_read, &fixture,
                  memory_fixture_ewram(&fixture), sizeof(ewram), prod_cfg);
            CHECK((ui & 15u) == 1u);
            CHECK(((ui >> 4) & 7u) == 1u && ((ui >> 16) & 7u) == 1u);
            CHECK(((ui >> 8) & 7u) == 4u && ((ui >> 12) & 7u) == 3u);

            put32(iwram + (prod_cfg->battler_controller_funcs_gba_address - DUALDEX_GBA_IWRAM_BASE),
                  prod_cfg->handle_input_choose_move_func_ptr);
            ewram[prod_cfg->move_selection_cursor_gba_address - DUALDEX_GBA_EWRAM_BASE] = 1;
            write_pair();
            CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);
            ui = pokemon_read_battle_ui_gba(memory_fixture_read, &fixture,
                  memory_fixture_ewram(&fixture), sizeof(ewram), prod_cfg);
            CHECK((ui & 15u) == 2u && ((ui >> 12) & 7u) == 2u);

            put32(iwram + (prod_cfg->battler_controller_funcs_gba_address - DUALDEX_GBA_IWRAM_BASE),
                  prod_cfg->controller_wait_for_string_func_ptr);
            write_pair();
            CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);
            ui = pokemon_read_battle_ui_gba(memory_fixture_read, &fixture,
                  memory_fixture_ewram(&fixture), sizeof(ewram), prod_cfg);
            CHECK((ui & 15u) == 8u);

            put32(iwram + (prod_cfg->battle_main_func_gba_address - DUALDEX_GBA_IWRAM_BASE),
                  prod_cfg->run_turn_actions_func_ptr);
            write_pair();
            CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);
            ui = pokemon_read_battle_ui_gba(memory_fixture_read, &fixture,
                  memory_fixture_ewram(&fixture), sizeof(ewram), prod_cfg);
            CHECK((ui & 15u) == 7u && ((ui >> 8) & 7u) == 0u && ((ui >> 12) & 7u) == 0u);
        }

        /* Regression (#115): gCurrentTurnActionNumber (2 bytes before gBattleMons:
         * 0x24082 Emerald / 0x23BE2 FireRed) advances 1 -> 2 during normal non-KO turns while
         * real gAbsentBattlerFlags (0x24210 / 0x23D70) stays 0. Both active battlers and
         * Emerald TURN_RUNNING UI state (7) must keep resolving cleanly. */
        for (uint8_t turn_idx = 1u; turn_idx <= 2u; turn_idx++) {
            ewram[prod_cfg->battle_mons_offset - 2u] = turn_idx;
            ewram[prod_cfg->absent_battler_flags_offset] = 0u;
            write_pair();
            CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);
            CHECK(pokemon_read_battle_lifecycle(memory_fixture_read, &fixture,
                  memory_fixture_ewram(&fixture), sizeof(ewram), prod_cfg, &raw_battle) ==
                  BATTLE_LIFECYCLE_ACTIVE);
            CHECK(pokemon_read_player_party_gba(memory_fixture_read, &fixture,
                  memory_fixture_ewram(&fixture), sizeof(ewram), prod_cfg, &player_snap) == 2);
            CHECK(player_snap.active_battler_known && player_snap.active_battler_slot == 1);
            CHECK(pokemon_resolve_active_enemy(memory_fixture_read, &fixture,
                  memory_fixture_ewram(&fixture), sizeof(ewram), prod_cfg,
                  &enemy_snap, &enemy_info) == ACTIVE_ENEMY_SLOT);
            CHECK(enemy_info.party_slot == 0 && enemy_info.battler_index == 1);
            if (game == GAME_EMERALD) {
                uint32_t ui_turn = pokemon_read_battle_ui_gba(memory_fixture_read, &fixture,
                      memory_fixture_ewram(&fixture), sizeof(ewram), prod_cfg);
                CHECK((ui_turn & 15u) == 7u && ((ui_turn >> 4) & 7u) == 1u && ((ui_turn >> 16) & 7u) == 1u);
            }
        }
        ewram[prod_cfg->battle_mons_offset - 2u] = 0u;

        put32(ewram + prod_cfg->battle_type_flags_offset, 1u << 3); /* Trainer single */
        write_pair();
        CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);
        CHECK(pokemon_read_battle_lifecycle(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), prod_cfg, &raw_battle) ==
              BATTLE_LIFECYCLE_ACTIVE);
        CHECK(raw_battle.kind == BATTLE_KIND_TRAINER_SINGLE);
        checks++;

        /* 3. Doubles occupancy (4 battlers) + partial opponent absence. */
        put32(ewram + prod_cfg->battle_type_flags_offset, 1u << 0); /* BATTLE_TYPE_DOUBLE */
        ewram[prod_cfg->battlers_count_offset] = 4;
        ewram[prod_cfg->battler_positions_offset] = 0;
        ewram[prod_cfg->battler_positions_offset + 1] = 1;
        ewram[prod_cfg->battler_positions_offset + 2] = 2;
        ewram[prod_cfg->battler_positions_offset + 3] = 3;
        put16(ewram + prod_cfg->battler_party_indexes_offset, 0);
        put16(ewram + prod_cfg->battler_party_indexes_offset + 2, 0);
        put16(ewram + prod_cfg->battler_party_indexes_offset + 4, 1);
        put16(ewram + prod_cfg->battler_party_indexes_offset + 6, 1);
        vanilla_write_battle_mon(ewram + prod_cfg->battle_mons_offset, 25, 35, NULL);
        vanilla_write_battle_mon(ewram + prod_cfg->battle_mons_offset + 88, 19, 25, NULL);
        vanilla_write_battle_mon(ewram + prod_cfg->battle_mons_offset + 176, 1, 31, NULL);
        vanilla_write_battle_mon(ewram + prod_cfg->battle_mons_offset + 264, 16, 21, NULL);
        write_pair();
        CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);

        CHECK(pokemon_read_battle_lifecycle(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), prod_cfg, &raw_battle) ==
              BATTLE_LIFECYCLE_ACTIVE);
        CHECK(raw_battle.kind == BATTLE_KIND_DOUBLES);
        if (game == GAME_EMERALD) {
            CHECK(pokemon_read_battle_ui_gba(memory_fixture_read, &fixture,
                  memory_fixture_ewram(&fixture), sizeof(ewram), prod_cfg) == (5u | (2u << 16)));
        }
        CHECK(pokemon_read_player_party_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), prod_cfg, &player_snap) == 2);
        CHECK(!player_snap.active_battler_known && player_snap.active_battler_slot == -1);
        CHECK(pokemon_resolve_active_enemy(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), prod_cfg,
              &enemy_snap, &enemy_info) == ACTIVE_ENEMY_AMBIGUOUS);
        CHECK(enemy_info.opponent_battlers == 2 && enemy_info.party_slot == -1);

        ewram[prod_cfg->absent_battler_flags_offset] = 1u << 3; /* OpponentRight absent */
        write_pair();
        CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);
        CHECK(pokemon_resolve_active_enemy(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), prod_cfg,
              &enemy_snap, &enemy_info) == ACTIVE_ENEMY_SLOT);
        CHECK(enemy_info.opponent_battlers == 1 && enemy_info.battler_index == 1 && enemy_info.party_slot == 0);
        checks++;

        /* 4. Teardown: outcome set -> ENDING; gMain.inBattle cleared with stale RAM -> INACTIVE. */
        ewram[prod_cfg->battle_outcome_offset] = 1;
        write_pair();
        CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);
        CHECK(pokemon_read_battle_lifecycle(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), prod_cfg, &raw_battle) ==
              BATTLE_LIFECYCLE_ENDING);
        CHECK(pokemon_read_battle_presence_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), prod_cfg) == 2);
        CHECK(pokemon_read_enemy_party_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), prod_cfg, &enemy_snap) == 0);
        CHECK(pokemon_resolve_active_enemy(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), prod_cfg,
              &enemy_snap, &enemy_info) == ACTIVE_ENEMY_NONE_ACTIVE);

        iwram[(prod_cfg->main_struct_gba_address - DUALDEX_GBA_IWRAM_BASE) + prod_cfg->main_in_battle_byte_offset] = 0;
        write_pair();
        CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);
        CHECK(pokemon_read_battle_lifecycle(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), prod_cfg, &raw_battle) ==
              BATTLE_LIFECYCLE_INACTIVE);
        CHECK(pokemon_read_battle_presence_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), prod_cfg) == 0);
        CHECK(pokemon_read_enemy_party_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), prod_cfg, &enemy_snap) == 0);
        CHECK(pokemon_resolve_active_enemy(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), prod_cfg,
              &enemy_snap, &enemy_info) == ACTIVE_ENEMY_NONE_ACTIVE);
        CHECK(pokemon_read_player_party_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), prod_cfg, &player_snap) == 2);
        CHECK(!player_snap.active_battler_known && player_snap.active_battler_slot == -1);
        checks++;
    }
}

static void test_wave2_vanilla_inplace_replay(void) {
    /* 1. Ruby V1.1 & Sapphire Rev 2: authoritative IWRAM parties, static SaveBlock1, live battle + UI. */
    const GbaGameId rs_games[] = {GAME_RUBY, GAME_SAPPHIRE};
    for (size_t g = 0; g < sizeof(rs_games) / sizeof(rs_games[0]); g++) {
        const GameMemoryConfig* cfg = pokemon_get_game_config(rs_games[g]);
        CHECK(cfg != NULL);
        CHECK(cfg->player_party_gba_address == 0x03004360u);
        CHECK(cfg->player_party_count_gba_address == 0x03004350u);
        CHECK(cfg->enemy_party_gba_address == 0x030045C0u);
        CHECK(cfg->enemy_party_count_gba_address == 0x030045B8u);
        CHECK(cfg->save_block1_base_gba_address == 0x02025734u);
        CHECK(cfg->save_block1_ptr_gba_address == 0u);
        CHECK(cfg->battle_mons_offset == 0x24A80u);
        CHECK(cfg->main_struct_gba_address == 0x03001770u);
        CHECK(cfg->main_in_battle_byte_offset == 0x43Du && cfg->main_in_battle_bit == 1u);
        CHECK(cfg->action_selection_cursor_gba_address == 0x02024E60u);
        CHECK(cfg->move_selection_cursor_gba_address == 0x02024E64u);

        memset(ewram, 0, sizeof(ewram));
        memset(iwram, 0, sizeof(iwram));
        iwram[0x4350u] = 1;
        mon(iwram + 0x4360u, 258 /* Mudkip */, false);
        iwram[0x45B8u] = 1;
        mon(iwram + 0x45C0u, 261 /* Poochyena */, false);
        location(0x25734u, false);
        vanilla_write_battle_mon(ewram + cfg->battle_mons_offset, 258, 18, NULL);
        vanilla_write_battle_mon(ewram + cfg->battle_mons_offset + 88, 261, 14, NULL);
        write_pair();
        CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);
        pokemon_reader_reset();

        PartySnapshot player_snap;
        CHECK(pokemon_read_player_party_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), cfg, &player_snap) == 1);
        CHECK(player_snap.count == 1 && player_snap.members[0].species == 258);
        CHECK(player_snap.members[0].level == 20 && player_snap.members[0].hp_iv == 31);
        /* Without DualDexGbaReadFn, IWRAM cannot be read and must fail closed instead of scanning EWRAM. */
        CHECK(pokemon_read_player_party(memory_fixture_ewram(&fixture), sizeof(ewram), cfg, &player_snap) == 0);

        /* Static gPokemonStorage (0x020300A0, no pointer, ASLR 0) unlocks 14-box PC Box on Ruby & Sapphire. */
        ewram[0x300A0u] = 5u;
        uint8_t rs_box_mon[100];
        mon(rs_box_mon, 283 /* Mudkip */, false);
        memcpy(ewram + 0x300A4u + 5u * 30u * 80u + 80u, rs_box_mon, 80u);
        write_pair();
        CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);
        PcBoxRawSnapshot rs_pc;
        CHECK(pokemon_read_pc_box_gba(memory_fixture_read, &fixture, rs_games[g], -1, &rs_pc) == PC_BOX_AVAILABLE);
        CHECK(rs_pc.box_index == 5u && rs_pc.current_box == 5u && rs_pc.box_count == 14u && rs_pc.slot_count == 30u);
        CHECK(rs_pc.slots[1].mon.species == 283u);
        CHECK(pokemon_read_pc_box_gba(memory_fixture_read, &fixture, rs_games[g], 14, &rs_pc) == PC_BOX_UNREADABLE);

        /* Out-of-battle stale gBattleMons fails closed (INACTIVE, enemy count 0, UI 5). */
        PartySnapshot enemy_snap;
        BattleStateRaw battle_raw;
        CHECK(pokemon_read_battle_lifecycle(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), cfg, &battle_raw) == BATTLE_LIFECYCLE_INACTIVE);
        CHECK(pokemon_read_enemy_party_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), cfg, &enemy_snap) == 0);
        CHECK(pokemon_read_battle_ui_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), cfg) == 5u);

        /* Static SaveBlock1 location reads cleanly without a pointer symbol. */
        PlayerLocationRaw loc;
        CHECK(pokemon_read_player_location_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), cfg, &loc));
        CHECK(loc.is_valid && loc.local_x == 12 && loc.local_y == 34 &&
              loc.x == 100 && loc.y == 200 && loc.map_group == 3 && loc.map_num == 7);

        /* Active Singles wild battle + UI decoding + non-KO turn regression + teardown. */
        iwram[(cfg->main_struct_gba_address - DUALDEX_GBA_IWRAM_BASE) + cfg->main_in_battle_byte_offset] =
            (uint8_t)(1u << cfg->main_in_battle_bit);
        put32(ewram + cfg->battle_type_flags_offset, 0x14u);
        ewram[cfg->battlers_count_offset] = 2u;
        ewram[cfg->battler_positions_offset] = 0u;
        ewram[cfg->battler_positions_offset + 1] = 1u;
        put32(iwram + (cfg->battle_main_func_gba_address - DUALDEX_GBA_IWRAM_BASE), cfg->action_selection_func_ptr);
        put32(iwram + (cfg->battler_controller_funcs_gba_address - DUALDEX_GBA_IWRAM_BASE),
              cfg->handle_input_choose_action_func_ptr);
        ewram[cfg->action_selection_cursor_gba_address - DUALDEX_GBA_EWRAM_BASE] = 3u;
        ewram[cfg->move_selection_cursor_gba_address - DUALDEX_GBA_EWRAM_BASE] = 1u;
        write_pair();
        CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);
        CHECK(pokemon_read_battle_lifecycle(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), cfg, &battle_raw) == BATTLE_LIFECYCLE_ACTIVE);
        CHECK(pokemon_read_enemy_party_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), cfg, &enemy_snap) == 1);
        CHECK(enemy_snap.count == 1 && enemy_snap.members[0].species == 261);
        uint32_t ui = pokemon_read_battle_ui_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), cfg);
        CHECK((ui & 15u) == 1u && ((ui >> 8) & 7u) == 4u && ((ui >> 12) & 7u) == 2u);

        put32(iwram + (cfg->battler_controller_funcs_gba_address - DUALDEX_GBA_IWRAM_BASE),
              cfg->handle_input_choose_move_func_ptr);
        write_pair();
        CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);
        CHECK((pokemon_read_battle_ui_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), cfg) & 15u) == 2u);

        put32(iwram + (cfg->battler_controller_funcs_gba_address - DUALDEX_GBA_IWRAM_BASE),
              cfg->controller_wait_for_string_func_ptr);
        write_pair();
        CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);
        CHECK((pokemon_read_battle_ui_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), cfg) & 15u) == 8u);

        /* Non-KO turn: gCurrentTurnActionNumber (0x24A7E) = 1, 2 while gAbsentBattlerFlags (0x24C0C) = 0. */
        put32(iwram + (cfg->battle_main_func_gba_address - DUALDEX_GBA_IWRAM_BASE), cfg->run_turn_actions_func_ptr);
        for (uint8_t turn_idx = 1u; turn_idx <= 2u; turn_idx++) {
            ewram[cfg->battle_mons_offset - 2u] = turn_idx;
            ewram[cfg->absent_battler_flags_offset] = 0u;
            write_pair();
            CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);
            CHECK(pokemon_read_battle_lifecycle(memory_fixture_read, &fixture,
                  memory_fixture_ewram(&fixture), sizeof(ewram), cfg, &battle_raw) == BATTLE_LIFECYCLE_ACTIVE);
            CHECK((pokemon_read_battle_ui_gba(memory_fixture_read, &fixture,
                  memory_fixture_ewram(&fixture), sizeof(ewram), cfg) & 15u) == 7u);
        }

        /* Outcome set -> ENDING; inBattle cleared with stale gBattleMons -> INACTIVE. */
        ewram[cfg->battle_outcome_offset] = 4u;
        write_pair();
        CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);
        CHECK(pokemon_read_battle_lifecycle(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), cfg, &battle_raw) == BATTLE_LIFECYCLE_ENDING);
        CHECK(pokemon_read_enemy_party_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), cfg, &enemy_snap) == 0);

        iwram[(cfg->main_struct_gba_address - DUALDEX_GBA_IWRAM_BASE) + cfg->main_in_battle_byte_offset] = 0u;
        write_pair();
        CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);
        CHECK(pokemon_read_battle_lifecycle(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), cfg, &battle_raw) == BATTLE_LIFECYCLE_INACTIVE);
        CHECK(pokemon_read_enemy_party_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), cfg, &enemy_snap) == 0);
        checks++;
    }

    /* 2. LeafGreen V1.1, Emerald Legacy 1.1.4, and Emerald Kaizo: authoritative static EWRAM party, SaveBlock1, PC Box, Battle & UI. */
    const struct { GbaGameId game; uint16_t species; } ewram_cases[] = {
        {GAME_LEAFGREEN, 1},
        {GAME_EMERALD_LEGACY, 283},
        {GAME_EMERALD_KAIZO, 280},
    };
    for (size_t i = 0; i < sizeof(ewram_cases) / sizeof(ewram_cases[0]); i++) {
        const GameMemoryConfig* cfg = pokemon_get_game_config(ewram_cases[i].game);
        CHECK(cfg != NULL);
        CHECK(cfg->player_party_policy == PARTY_DISCOVERY_AUTHORITATIVE_STATIC);
        CHECK(cfg->pokemon_storage_ptr_gba_address != 0u);
        CHECK(cfg->save_block1_ptr_gba_address != 0u);
        CHECK(cfg->battle_mons_offset != 0u);
        CHECK(cfg->handle_input_choose_action_func_ptr != 0u);
        CHECK(cfg->handle_input_choose_move_func_ptr != 0u);

        memset(ewram, 0, sizeof(ewram));
        memset(iwram, 0, sizeof(iwram));
        ewram[cfg->player_party_count_offset] = 1;
        mon(ewram + cfg->player_party_offset, ewram_cases[i].species, false);
        ewram[cfg->enemy_party_count_offset] = 1;
        mon(ewram + cfg->enemy_party_offset, 288, false);
        const uint32_t sb1_addr = cfg->save_block1_base_gba_address + 124u;
        put32(iwram + (cfg->save_block1_ptr_gba_address - DUALDEX_GBA_IWRAM_BASE), sb1_addr);
        location(sb1_addr - DUALDEX_GBA_EWRAM_BASE, false);
        const uint32_t pc_addr = cfg->pokemon_storage_base_gba_address + 88u;
        put32(iwram + (cfg->pokemon_storage_ptr_gba_address - DUALDEX_GBA_IWRAM_BASE), pc_addr);
        ewram[(pc_addr - DUALDEX_GBA_EWRAM_BASE) + 0] = 2u;
        uint8_t box_mon[100];
        mon(box_mon, 25, false);
        memcpy(ewram + (pc_addr - DUALDEX_GBA_EWRAM_BASE) + 4u + 2u * 30u * 80u, box_mon, 80u);
        write_pair();
        CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);
        pokemon_reader_reset();

        PartySnapshot player_snap, enemy_snap;
        CHECK(pokemon_read_player_party_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), cfg, &player_snap) == 1);
        CHECK(player_snap.count == 1 && player_snap.members[0].species == ewram_cases[i].species);

        PlayerLocationRaw loc;
        CHECK(pokemon_read_player_location_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), cfg, &loc) && loc.is_valid && loc.map_group == 3);
        PcBoxRawSnapshot pc;
        CHECK(pokemon_read_pc_box_gba(memory_fixture_read, &fixture, ewram_cases[i].game, -1, &pc) == PC_BOX_AVAILABLE);
        CHECK(pc.current_box == 2 && pc.slots[0].mon.species == 25);

        /* Active battle, Battle UI states 1 / 2 / 8 / 7, non-KO turn action counter 1..2, and teardown. */
        iwram[(cfg->main_struct_gba_address - DUALDEX_GBA_IWRAM_BASE) + cfg->main_in_battle_byte_offset] =
            (uint8_t)(1u << cfg->main_in_battle_bit);
        put32(ewram + cfg->battle_type_flags_offset, 0x14u);
        ewram[cfg->battlers_count_offset] = 2u;
        ewram[cfg->battler_positions_offset] = 0u;
        ewram[cfg->battler_positions_offset + 1] = 1u;
        vanilla_write_battle_mon(ewram + cfg->battle_mons_offset, ewram_cases[i].species, 19, NULL);
        vanilla_write_battle_mon(ewram + cfg->battle_mons_offset + 88, 288, 16, NULL);
        put32(iwram + (cfg->battle_main_func_gba_address - DUALDEX_GBA_IWRAM_BASE), cfg->action_selection_func_ptr);
        put32(iwram + (cfg->battler_controller_funcs_gba_address - DUALDEX_GBA_IWRAM_BASE),
              cfg->handle_input_choose_action_func_ptr);
        ewram[cfg->action_selection_cursor_gba_address - DUALDEX_GBA_EWRAM_BASE] = 2u;
        ewram[cfg->move_selection_cursor_gba_address - DUALDEX_GBA_EWRAM_BASE] = 1u;
        write_pair();
        CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);
        BattleStateRaw raw_battle;
        CHECK(pokemon_read_battle_lifecycle(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), cfg, &raw_battle) == BATTLE_LIFECYCLE_ACTIVE);
        CHECK(pokemon_read_enemy_party_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), cfg, &enemy_snap) == 1);
        uint32_t ui = pokemon_read_battle_ui_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), cfg);
        CHECK((ui & 15u) == 1u && ((ui >> 8) & 7u) == 3u && ((ui >> 12) & 7u) == 2u);

        put32(iwram + (cfg->battler_controller_funcs_gba_address - DUALDEX_GBA_IWRAM_BASE),
              cfg->controller_wait_for_string_func_ptr);
        write_pair();
        CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);
        CHECK((pokemon_read_battle_ui_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), cfg) & 15u) == 8u);

        put32(iwram + (cfg->battle_main_func_gba_address - DUALDEX_GBA_IWRAM_BASE), cfg->run_turn_actions_func_ptr);
        for (uint8_t turn_idx = 1u; turn_idx <= 2u; turn_idx++) {
            ewram[cfg->battle_mons_offset - 2u] = turn_idx;
            ewram[cfg->absent_battler_flags_offset] = 0u;
            write_pair();
            CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);
            CHECK(pokemon_read_battle_lifecycle(memory_fixture_read, &fixture,
                  memory_fixture_ewram(&fixture), sizeof(ewram), cfg, &raw_battle) == BATTLE_LIFECYCLE_ACTIVE);
            CHECK((pokemon_read_battle_ui_gba(memory_fixture_read, &fixture,
                  memory_fixture_ewram(&fixture), sizeof(ewram), cfg) & 15u) == 7u);
        }

        iwram[(cfg->main_struct_gba_address - DUALDEX_GBA_IWRAM_BASE) + cfg->main_in_battle_byte_offset] = 0u;
        write_pair();
        CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);
        CHECK(pokemon_read_battle_lifecycle(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), cfg, &raw_battle) == BATTLE_LIFECYCLE_INACTIVE);
        CHECK(pokemon_read_enemy_party_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), cfg, &enemy_snap) == 0);

        /* Corrupt authoritative slot fails closed all-or-nothing (no EWRAM scan). */
        ewram[cfg->player_party_offset + 28] ^= 0xFFu;
        write_pair();
        CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);
        CHECK(pokemon_read_player_party_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), cfg, &player_snap) == 0);
        checks++;
    }
}

static void expansion_write_battle_mon(uint8_t* dst, uint16_t species, uint16_t hp, uint8_t attack_stage) {
    memset(dst, 0, 0x60);
    put16(dst, species);
    memset(dst + 0x18, 6, 8);
    dst[0x18 + 1] = attack_stage;
    put16(dst + 0x2A, hp);
    dst[0x2C] = 20;
    put16(dst + 0x2E, 60);
}

static void test_wave2_expansion_replay(void) {
    /* Literal addresses independent of production config (sanitized evidence bundles:
     * tools/rom-evidence/evidence/{emerald-imperium-1_3_1,emerald-seaglass-3_0,pokemon-lazarus-2_0}.json
     * and docs/EXPANSION_TRIO_LIVE_EVIDENCE.md). Every mon byte is synthetic; no ROM, save,
     * or player identity. */
    static const struct {
        GbaGameId game;
        uint32_t party, count, enemy, enemy_count;
        uint32_t main_iwram, sb1_ptr_iwram, sb1_base, outcome;
        uint32_t stor_ptr_iwram, stor_base;
        uint32_t main_func_iwram, ctrl_iwram, act_cur, mov_cur;
        uint32_t fn_act_sel, fn_run_turn, fn_choose_act, fn_choose_mov, fn_wait_str;
    } wave2[] = {
        {GAME_EMERALD_IMPERIUM, 0x375F8, 0x375F5, 0x37850, 0x375F6, 0x4218, 0x6218, 0x0DB34, 0x6A0,
         0x6220, 0x113F8, 0x4F88, 0x4F5C, 0x840, 0x844,
         0x0807DDD9u, 0x08080299u, 0x0805648Du, 0x08056EA1u, 0x0805F68Du},
        {GAME_EMERALD_SEAGLASS, 0x19C20, 0x19C1D, 0x19E78, 0x19C1E, 0x14B4, 0x51B8, 0x0C958, 0x698,
         0x51C0, 0x0FF6C, 0x2280, 0x2244, 0x834, 0x838,
         0x08083B99u, 0x08085E25u, 0x0805CD35u, 0x0805D5CDu, 0x080666D1u},
        {GAME_POKEMON_LAZARUS,  0x1B960, 0x1B95D, 0x1BBB8, 0x1B95E, 0x14B8, 0x3664, 0x0E50C, 0x6A0,
         0x366C, 0x120C8, 0x2284, 0x2248, 0x83C, 0x840,
         0x08084D21u, 0x080870A1u, 0x0805D649u, 0x0805DF0Du, 0x08066DB5u}
    };
    /* Shared pokeemerald-expansion battle globals (identical in all three builds). */
    enum { X_TYPE_FLAGS = 0x2C0, X_COUNT = 0x344, X_PARTY_IDX = 0x348, X_POSITIONS = 0x350,
           X_TURN_ACTION = 0x35C, X_BATTLE_MONS = 0x360, X_MON_SIZE = 0x60, X_ABSENT = 0x50D,
           X_IN_BATTLE = 0x439 };
    for (size_t i = 0; i < sizeof(wave2) / sizeof(wave2[0]); i++) {
        const GameMemoryConfig* cfg = pokemon_get_game_config(wave2[i].game);
        CHECK(cfg != NULL);
        CHECK(cfg->battle_mons_offset == X_BATTLE_MONS && cfg->absent_battler_flags_offset == X_ABSENT);
        CHECK(cfg->absent_battler_flags_offset != X_TURN_ACTION);
        CHECK(cfg->main_struct_gba_address == DUALDEX_GBA_IWRAM_BASE + wave2[i].main_iwram);
        CHECK(cfg->battle_outcome_offset == wave2[i].outcome);
        /* Battle-UI callbacks/cursors and 14x30x80B Expansion PC storage are declared. */
        CHECK(cfg->battle_main_func_gba_address == DUALDEX_GBA_IWRAM_BASE + wave2[i].main_func_iwram);
        CHECK(cfg->battler_controller_funcs_gba_address == DUALDEX_GBA_IWRAM_BASE + wave2[i].ctrl_iwram);
        CHECK(cfg->pokemon_storage_ptr_gba_address == DUALDEX_GBA_IWRAM_BASE + wave2[i].stor_ptr_iwram);
        CHECK(cfg->pc_box_count == 14u && cfg->pc_box_slots == 30u && cfg->pc_box_mon_stride == 80u);

        /* 1. Overworld: party + ASLR SaveBlock1 location + ASLR PC Box decode; battle surfaces INACTIVE. */
        memset(ewram, 0, sizeof(ewram));
        memset(iwram, 0, sizeof(iwram));
        ewram[wave2[i].count] = 1;
        ewram[wave2[i].enemy_count] = 1;
        mon(ewram + wave2[i].party, 1001, true);
        mon(ewram + wave2[i].enemy, 19, true);
        /* Legacy vanilla-relative SaveBlock1 bytes are decoys: location must come only from
         * the verified gSaveBlock1Ptr window. */
        put16(ewram + wave2[i].party - 0x238, 77);
        put32(iwram + wave2[i].sb1_ptr_iwram, DUALDEX_GBA_EWRAM_BASE + wave2[i].sb1_base + 52);
        location(wave2[i].sb1_base + 52, false);
        /* Relocated 14x30x80B Expansion PC storage (ASLR +52): Box 0 slot 0 (species 1001) + Box 13 slot 29 (species 700). */
        const uint32_t stor_off = wave2[i].stor_base + 52u;
        put32(iwram + wave2[i].stor_ptr_iwram, DUALDEX_GBA_EWRAM_BASE + stor_off);
        ewram[stor_off + 0] = 13u;
        uint8_t box100[100];
        mon(box100, 1001u, true);
        memcpy(ewram + stor_off + 4u, box100, 80);
        mon(box100, 700u, true);
        memcpy(ewram + stor_off + 4u + 13u * 30u * 80u + 29u * 80u, box100, 80);
        write_pair();
        CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);

        MemoryReplay out;
        CHECK(memory_fixture_replay(&fixture, wave2[i].game, &out));
        checks++;
        CHECK(out.player.count == 1);
        const ParsedPokemon* p = &out.player.members[0];
        CHECK(p->is_valid && p->species == 1001);
        CHECK(p->level == 20 && p->max_hp == 60 && p->current_hp == 40 && p->attack == 30);
        CHECK(p->held_item == 15 && p->experience == 8000 && p->hp_ev == 10 && p->hp_iv == 31);
        CHECK(p->moves[0] == 900 && p->pp[0] == 20);
        CHECK(p->ability_slot_known && p->ability_slot == 2);
        CHECK(p->gigantamax_factor);
        CHECK(p->hidden_nature == (24 ^ 4));
        CHECK(out.location.is_valid && out.location.map_group == 3 && out.location.map_num == 7);
        CHECK(out.location.local_x == 12 && out.location.local_y == 34);
        CHECK(out.location.escape_map_group == 1 && out.location.escape_map_num == 2);
        CHECK(out.battle.lifecycle == BATTLE_LIFECYCLE_INACTIVE && out.battle.kind == BATTLE_KIND_NONE);
        CHECK(!out.player.active_battler_known && out.player.active_battler_slot == -1);
        CHECK(out.enemy.count == 0);
        CHECK(pokemon_read_battle_presence_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), cfg) == 0);
        /* Verified Battle-UI layout reports UNKNOWN (5) when inactive. */
        CHECK(pokemon_read_battle_ui_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), cfg) == 5u);
        PcBoxRawSnapshot pc;
        CHECK(pokemon_read_pc_box_gba(memory_fixture_read, &fixture, wave2[i].game, 0, &pc) == PC_BOX_AVAILABLE);
        CHECK(pc.box_index == 0u && pc.box_count == 14u && pc.current_box == 13u && pc.slot_count == 30u);
        CHECK(pc.slots[0].mon.is_valid && pc.slots[0].mon.species == 1001u && pc.slots[0].mon.moves[0] == 900u);
        CHECK(!pc.slots[1].mon.is_valid);
        CHECK(pokemon_read_pc_box_gba(memory_fixture_read, &fixture, wave2[i].game, -1, &pc) == PC_BOX_AVAILABLE);
        CHECK(pc.box_index == 13u && pc.slots[29].mon.is_valid && pc.slots[29].mon.species == 700u);
        CHECK(pokemon_read_pc_box_gba(memory_fixture_read, &fixture, wave2[i].game, 14, &pc) == PC_BOX_UNREADABLE);
        CHECK(pokemon_read_pc_box_gba(memory_fixture_read, &fixture, wave2[i].game, -2, &pc) == PC_BOX_UNREADABLE);

        /* SaveBlock1 and PokemonStorage pointers outside the 128-byte ASLR window fail closed. */
        const uint32_t bad_ptrs[] = {wave2[i].sb1_base + 128, wave2[i].sb1_base - 4, 0};
        const uint32_t bad_stor[] = {wave2[i].stor_base + 128, wave2[i].stor_base - 4, 0};
        for (size_t b = 0; b < sizeof(bad_ptrs) / sizeof(bad_ptrs[0]); b++) {
            put32(iwram + wave2[i].sb1_ptr_iwram, bad_ptrs[b] ? DUALDEX_GBA_EWRAM_BASE + bad_ptrs[b] : 0u);
            put32(iwram + wave2[i].stor_ptr_iwram, bad_stor[b] ? DUALDEX_GBA_EWRAM_BASE + bad_stor[b] : 0u);
            write_pair();
            CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);
            MemoryReplay bad_loc;
            CHECK(memory_fixture_replay(&fixture, wave2[i].game, &bad_loc));
            CHECK(!bad_loc.location.is_valid && bad_loc.player.count == 1);
            CHECK(pokemon_read_pc_box_gba(memory_fixture_read, &fixture, wave2[i].game, 0, &pc) == PC_BOX_UNREADABLE);
            checks++;
        }
        put32(iwram + wave2[i].sb1_ptr_iwram, DUALDEX_GBA_EWRAM_BASE + wave2[i].sb1_base + 52);
        put32(iwram + wave2[i].stor_ptr_iwram, DUALDEX_GBA_EWRAM_BASE + stor_off);

        /* 2. Active wild Single. gCurrentTurnActionNumber (4 bytes before gBattleMons) cycles
         * 0 -> 1 -> 2 on a normal non-KO turn while the real gAbsentBattlerFlags stays 0: both
         * battlers must keep resolving for every value. */
        iwram[wave2[i].main_iwram + X_IN_BATTLE] = 0x02;
        put32(ewram + X_TYPE_FLAGS, 1u << 2);
        ewram[X_COUNT] = 2;
        ewram[X_POSITIONS] = 0; ewram[X_POSITIONS + 1] = 1;
        put16(ewram + X_PARTY_IDX, 0); put16(ewram + X_PARTY_IDX + 2, 0);
        ewram[X_ABSENT] = 0;
        ewram[wave2[i].outcome] = 0;
        expansion_write_battle_mon(ewram + X_BATTLE_MONS, 1001, 33, 6);
        expansion_write_battle_mon(ewram + X_BATTLE_MONS + X_MON_SIZE, 19, 17, 5);
        put32(iwram + wave2[i].main_func_iwram, wave2[i].fn_act_sel);
        put32(iwram + wave2[i].ctrl_iwram, wave2[i].fn_choose_act);
        ewram[wave2[i].act_cur] = 2; /* POKEMON (1-based 3) */
        ewram[wave2[i].mov_cur] = 1; /* Move 2 (1-based 2) */
        for (uint8_t turn_action = 0; turn_action <= 2; turn_action++) {
            ewram[X_TURN_ACTION] = turn_action;
            write_pair();
            CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);
            MemoryReplay live;
            CHECK(memory_fixture_replay(&fixture, wave2[i].game, &live));
            checks++;
            CHECK(live.battle.lifecycle == BATTLE_LIFECYCLE_ACTIVE && live.battle.kind == BATTLE_KIND_WILD_SINGLE);
            CHECK(live.battle.in_battle_flag_readable && live.battle.in_battle_flag);
            CHECK(live.battle.absent_flags_readable && live.battle.absent_battler_flags == 0);
            CHECK(live.battle.battlers_count == 2 && live.battle.battle_type_flags == 4u);
            CHECK(live.player.count == 1 && live.player.active_battler_known);
            CHECK(live.player.active_battler_slot == 0 && live.player.active_battler_index == 0);
            CHECK(live.player.members[0].current_hp == 33);
            CHECK(live.enemy.count == 1 && live.enemy.members[0].current_hp == 17);
            ActiveEnemyInfo info;
            CHECK(pokemon_resolve_active_enemy(memory_fixture_read, &fixture,
                  memory_fixture_ewram(&fixture), sizeof(ewram), cfg, &live.enemy, &info) == ACTIVE_ENEMY_SLOT);
            CHECK(info.party_slot == 0 && info.battler_index == 1 && info.opponent_battlers == 1);
            int8_t stages[7] = {0};
            CHECK(pokemon_read_battle_stat_stages_gba(memory_fixture_read, &fixture,
                  memory_fixture_ewram(&fixture), sizeof(ewram), cfg, 1, stages));
            CHECK(stages[0] == -1 && stages[1] == 0);
            CHECK(pokemon_read_battle_presence_gba(memory_fixture_read, &fixture,
                  memory_fixture_ewram(&fixture), sizeof(ewram), cfg) == 1);
            uint32_t ui = pokemon_read_battle_ui_gba(memory_fixture_read, &fixture,
                  memory_fixture_ewram(&fixture), sizeof(ewram), cfg);
            CHECK((ui & 0xFu) == 1u && ((ui >> 8) & 0xFu) == 3u && ((ui >> 12) & 0xFu) == 2u);
            CHECK(live.location.is_valid && live.location.map_num == 7);
        }

        /* Battle UI state transitions: MOVE_MENU (2), WAIT_FOR_STRING (8), TURN_RUNNING (7, cursors withheld). */
        put32(iwram + wave2[i].ctrl_iwram, wave2[i].fn_choose_mov);
        write_pair();
        CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);
        uint32_t ui = pokemon_read_battle_ui_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), cfg);
        CHECK((ui & 0xFu) == 2u && ((ui >> 8) & 0xFu) == 3u && ((ui >> 12) & 0xFu) == 2u);

        put32(iwram + wave2[i].ctrl_iwram, wave2[i].fn_wait_str);
        write_pair();
        CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);
        ui = pokemon_read_battle_ui_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), cfg);
        CHECK((ui & 0xFu) == 8u);

        put32(iwram + wave2[i].main_func_iwram, wave2[i].fn_run_turn);
        write_pair();
        CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);
        ui = pokemon_read_battle_ui_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), cfg);
        CHECK((ui & 0xFu) == 7u && ((ui >> 8) & 0xFu) == 0u && ((ui >> 12) & 0xFu) == 0u);
        checks++;

        /* 3. gBattleOutcome set -> ENDING: no enemy, no active battler. */
        ewram[wave2[i].outcome] = 1;
        write_pair();
        CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);
        MemoryReplay ending;
        CHECK(memory_fixture_replay(&fixture, wave2[i].game, &ending));
        checks++;
        CHECK(ending.battle.lifecycle == BATTLE_LIFECYCLE_ENDING);
        CHECK(ending.enemy.count == 0 && !ending.player.active_battler_known && ending.player.count == 1);
        CHECK(pokemon_read_battle_presence_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), cfg) == 2);

        /* 4. gMain.inBattle cleared with stale gBattlersCount / gBattleOutcome /
         * gCurrentTurnActionNumber (and even stale gBattleMons) -> INACTIVE. */
        iwram[wave2[i].main_iwram + X_IN_BATTLE] = 0;
        write_pair();
        CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);
        MemoryReplay after;
        CHECK(memory_fixture_replay(&fixture, wave2[i].game, &after));
        checks++;
        CHECK(after.battle.lifecycle == BATTLE_LIFECYCLE_INACTIVE && after.battle.kind == BATTLE_KIND_NONE);
        CHECK(after.enemy.count == 0 && !after.player.active_battler_known);
        CHECK(after.player.count == 1 && after.player.members[0].current_hp == 40);
        CHECK(pokemon_read_battle_ui_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), cfg) == 5u);

        /* Authoritative static count and checksum fail-closed checks. */
        const uint8_t bad_counts[] = {0, 2, 7, 255};
        for (size_t c = 0; c < sizeof(bad_counts); c++) {
            ewram[wave2[i].count] = bad_counts[c];
            write_pair();
            CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);
            MemoryReplay bad;
            CHECK(memory_fixture_replay(&fixture, wave2[i].game, &bad));
            CHECK(bad.player.count == 0 && !bad.player.members[0].is_valid);
            checks++;
        }
        ewram[wave2[i].count] = 1;
        ewram[wave2[i].party + 32] ^= 1; /* Corrupt checksum. */
        write_pair();
        CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);
        MemoryReplay corrupt;
        CHECK(memory_fixture_replay(&fixture, wave2[i].game, &corrupt));
        CHECK(corrupt.player.count == 0);
        checks++;
    }
}

/* === Unbound (CFRU) battle / party / location replay fixtures ===
 * Provenance: docs/UNBOUND_PARTY_LAYOUT_EVIDENCE.md, docs/UNBOUND_LOCATION_EVIDENCE.md,
 * docs/UNBOUND_BATTLE_LIFECYCLE_EVIDENCE.md, docs/UNBOUND_BATTLE_TRAINER_EVIDENCE.md.
 * All bytes below are invented synthetic fixtures; zero ROM/save/RAM capture bytes. */

static void unbound_cfru_mon(uint8_t* p, uint32_t pid, uint32_t otid,
                             uint16_t species, uint16_t item, uint16_t move0,
                             uint8_t level, uint16_t hp, uint16_t max_hp, bool hidden_ability) {
    memset(p, 0, 100);
    put32(p + 0, pid);
    put32(p + 4, otid);
    p[8] = p[20] = 0xFF; /* Empty nickname and OT. */
    put16(p + 28, 0); /* CFRU unencrypted checksum word = 0x0000. */
    /* Fixed GAEM order (plaintext at +32..+79, never PID-permuted or XOR-encrypted). */
    put16(p + 32 + 0, species);
    put16(p + 32 + 2, item);
    put32(p + 32 + 4, 125000u);
    put16(p + 32 + 12, move0);
    p[32 + 20] = 15;
    p[32 + 24] = 84; /* HP EV */
    put32(p + 32 + 40, (hidden_ability ? 0x80000000u : 0u) | 0x1Fu); /* HP IV = 31 */
    p[84] = level;
    put16(p + 86, hp);
    put16(p + 88, max_hp);
    for (unsigned i = 90; i < 100; i += 2) put16(p + i, 100 + (i - 90));
}

static void unbound_battle_mon(uint8_t battler, uint32_t pid, uint32_t otid,
                               uint16_t species, uint16_t hp, uint16_t max_hp,
                               uint8_t type3, const uint8_t stages[7]) {
    uint8_t* m = ewram + 0x23BE4u + (size_t)battler * 0x58u;
    memset(m, 0, 0x58u);
    put16(m + 0x00, species);
    put16(m + 0x02, 120); put16(m + 0x04, 110); put16(m + 0x06, 105);
    put16(m + 0x08, 130); put16(m + 0x0A, 115);
    m[0x18] = type3; /* CFRU type3 (0x14 = TYPE_BLANK), NOT an HP stat stage. */
    for (size_t i = 0; i < 7; i++) m[0x19 + i] = stages[i];
    m[0x20] = 22; /* Intimidate */
    m[0x21] = 11; m[0x22] = 2;
    put16(m + 0x28, hp);
    m[0x2A] = 60;
    put16(m + 0x2C, max_hp);
    put32(m + 0x48, pid);
    put32(m + 0x54, otid);
}

static void unbound_setup_base(bool double_two_opponents) {
    memset(ewram, 0, sizeof(ewram));
    memset(iwram, 0, sizeof(iwram));
    /* SaveBlock1 fixed base 0x0202552C via gSaveBlock1Ptr at 0x03005008. */
    put32(iwram + 0x5008, 0x0202552Cu);
    uint8_t* sb1 = ewram + 0x2552Cu;
    put16(sb1 + 0x00, 21); put16(sb1 + 0x02, 12);
    sb1[0x04] = 56; sb1[0x05] = 6; sb1[0x06] = 1;
    put16(sb1 + 0x08, 21); put16(sb1 + 0x0A, 12);
    sb1[0x24] = 3; sb1[0x25] = 6;

    /* Player party at 0x02024284, count at 0x02024029 (3 members). */
    ewram[0x24029] = 3;
    unbound_cfru_mon(ewram + 0x24284 + 0 * 100, 0x11111113u, 0xAAAA0001u, 130, 176, 127, 60, 200, 250, false);
    unbound_cfru_mon(ewram + 0x24284 + 1 * 100, 0x22222225u, 0xAAAA0001u, 230, 55, 57, 60, 210, 240, true);
    unbound_cfru_mon(ewram + 0x24284 + 2 * 100, 0x33333337u, 0xAAAA0001u, 1002, 494, 434, 60, 180, 220, true);

    /* Enemy party at 0x0202402C. Observed runtime: gEnemyPartyCount (0x0202402A) stays 0! */
    ewram[0x2402A] = 0;
    unbound_cfru_mon(ewram + 0x2402C + 0 * 100, 0x44444443u, 0xBBBB0001u, 646, 0, 57, 58, 201, 201, false);
    unbound_cfru_mon(ewram + 0x2402C + 3 * 100, 0x55555555u, 0xBBBB0002u, 354, 0, 247, 59, 190, 210, false);

    /* Lifecycle gate: gMain.inBattle at 0x030030F0 + 0x439 bit 1 (0x02). */
    iwram[0x30F0 + 0x439] = 0x02;
    ewram[0x23E8A] = 0; /* gBattleOutcome */
    ewram[0x23D70] = 0; /* gAbsentBattlerFlags */

    const uint8_t neutral[7] = {6, 6, 6, 6, 6, 6, 6};
    const uint8_t intimidated[7] = {5, 6, 6, 7, 4, 6, 8};
    if (!double_two_opponents) {
        put32(ewram + 0x22B4C, 0x00000004u); /* BATTLE_TYPE_IS_MASTER (wild single) */
        ewram[0x23BCC] = 2; /* gBattlersCount */
        ewram[0x23BD6 + 0] = 0; ewram[0x23BD6 + 1] = 1;
        ewram[0x23BD6 + 2] = 0xFF; ewram[0x23BD6 + 3] = 0xFF;
        put16(ewram + 0x23BCE + 0, 0);
        put16(ewram + 0x23BCE + 2, 0);
        unbound_battle_mon(0, 0x11111113u, 0xAAAA0001u, 130, 175, 250, 0x14, neutral);
        unbound_battle_mon(1, 0x44444443u, 0xBBBB0001u, 646, 48, 201, 0x14, intimidated);
    } else {
        put32(ewram + 0x22B4C, 0x0020000Du); /* DOUBLE | IS_MASTER | TRAINER | TWO_OPPONENTS */
        ewram[0x23BCC] = 4;
        ewram[0x23BD6 + 0] = 0; ewram[0x23BD6 + 1] = 1;
        ewram[0x23BD6 + 2] = 2; ewram[0x23BD6 + 3] = 3;
        put16(ewram + 0x23BCE + 0, 0);
        put16(ewram + 0x23BCE + 2, 0);
        put16(ewram + 0x23BCE + 4, 1);
        put16(ewram + 0x23BCE + 6, 3);
        unbound_battle_mon(0, 0x11111113u, 0xAAAA0001u, 130, 175, 250, 0x14, neutral);
        unbound_battle_mon(1, 0x44444443u, 0xBBBB0001u, 646, 120, 201, 0x14, intimidated);
        unbound_battle_mon(2, 0x22222225u, 0xAAAA0001u, 230, 205, 240, 23, neutral);
        unbound_battle_mon(3, 0x55555555u, 0xBBBB0002u, 354, 150, 210, 0x14, intimidated);
    }
}

static void unbound_load(void) {
    write_pair();
    CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);
}

static void test_unbound_battle_and_location_fixtures(void) {
    const GameMemoryConfig* cfg = pokemon_get_game_config(GAME_UNBOUND);
    CHECK(cfg != NULL);
    CHECK(cfg->storage_layout == PKMN_STORAGE_CFRU);
    CHECK(cfg->battle_mons_offset == 0x23BE4u && cfg->battle_mons_size == 0x58u);
    CHECK(cfg->battle_mons_stat_stages_offset == 0x18u);

    /* 1. Active wild single battle + CFRU party + verified SaveBlock1 location + PC box fail-closed. */
    unbound_setup_base(false);
    unbound_load();
    const uint8_t* mem = memory_fixture_ewram(&fixture);
    BattleStateRaw battle;
    CHECK(pokemon_read_battle_lifecycle(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, &battle) ==
          BATTLE_LIFECYCLE_ACTIVE);
    CHECK(battle.kind == BATTLE_KIND_WILD_SINGLE && battle.battlers_count == 2);
    CHECK(pokemon_read_battle_presence_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg) == 1);
    CHECK(pokemon_read_battle_ui_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg) == 5);
    CHECK(pokemon_read_battle_ui_state(mem, sizeof(ewram), cfg) == 0); /* EWRAM-only blocked */

    PartySnapshot player, enemy;
    CHECK(pokemon_read_player_party_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, &player) == 3);
    CHECK(player.members[0].species == 130 && player.members[0].held_item == 176 &&
          player.members[0].current_hp == 175 && player.active_battler_known && player.active_battler_slot == 0);
    CHECK(player.members[2].species == 1002 && player.members[2].held_item == 494 &&
          player.members[2].moves[0] == 434 && player.members[2].ability_slot == 2);

    /* Enemy count byte is 0, yet mapped opponent battler 1 publishes slot 0 with live HP 48. */
    CHECK(pokemon_read_enemy_party_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, &enemy) == 1);
    CHECK(enemy.members[0].is_valid && enemy.members[0].species == 646 && enemy.members[0].current_hp == 48);
    ActiveEnemyInfo active_info;
    CHECK(pokemon_resolve_active_enemy(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, &enemy, &active_info) ==
          ACTIVE_ENEMY_SLOT);
    CHECK(active_info.battler_index == 1 && active_info.party_slot == 0);

    /* Stat stages skip +0x18 (type3 = 0x14 = 20) and decode +0x19..+0x1F; EWRAM-only API fails closed. */
    int8_t stages[7] = {0};
    CHECK(!pokemon_read_battle_stat_stages(mem, sizeof(ewram), cfg, 1, stages));
    CHECK(pokemon_read_battle_stat_stages_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, 1, stages));
    CHECK(stages[0] == -1 && stages[1] == 0 && stages[2] == 0 &&
          stages[3] == 1 && stages[4] == -2 && stages[5] == 0 && stages[6] == 2);
    CHECK(pokemon_read_battle_stat_stages_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, 0, stages));
    for (int i = 0; i < 7; i++) CHECK(stages[i] == 0);

    /* SaveBlock1 fixed-base location + PC Box fail-closed. */
    PlayerLocationRaw loc;
    CHECK(pokemon_read_player_location_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, &loc));
    CHECK(loc.is_valid && loc.map_group == 56 && loc.map_num == 6 && loc.x == 21 && loc.y == 12);
    PcBoxRawSnapshot pc;
    CHECK(pokemon_read_pc_box_gba(memory_fixture_read, &fixture, GAME_UNBOUND, -1, &pc) != PC_BOX_AVAILABLE);
    checks++;

    /* 2. Switch to party slot 2 updates active_battler_slot without reordering gPlayerParty. */
    const uint8_t neutral[7] = {6, 6, 6, 6, 6, 6, 6};
    put16(ewram + 0x23BCE + 0, 2);
    unbound_battle_mon(0, 0x33333337u, 0xAAAA0001u, 1002, 160, 220, 0x14, neutral);
    unbound_load();
    CHECK(pokemon_read_player_party_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, &player) == 3);
    CHECK(player.active_battler_known && player.active_battler_slot == 2);
    CHECK(player.members[0].species == 130 && player.members[2].current_hp == 160);
    checks++;

    /* 3. Two-opponent trainer double (0x20000D, 4 battlers, LoadPartyRange 0..2 / 3..5) + absent flank. */
    unbound_setup_base(true);
    unbound_load();
    CHECK(pokemon_read_battle_lifecycle(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, &battle) ==
          BATTLE_LIFECYCLE_ACTIVE);
    CHECK(battle.kind == BATTLE_KIND_MULTI_OR_PARTNER && battle.battlers_count == 4);
    CHECK(pokemon_read_enemy_party_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, &enemy) == 4);
    CHECK(enemy.members[0].is_valid && enemy.members[0].species == 646 && enemy.members[0].current_hp == 120);
    CHECK(!enemy.members[1].is_valid && !enemy.members[2].is_valid);
    CHECK(enemy.members[3].is_valid && enemy.members[3].species == 354 && enemy.members[3].current_hp == 150);
    CHECK(pokemon_read_battle_stat_stages_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, 2, stages));
    CHECK(stages[0] == 0); /* type3 = 23 (Fairy) skipped cleanly */

    /* Opponent A out of Pokemon: gAbsentBattlerFlags bit 1 set -> battler 1 omitted, battler 3 kept. */
    ewram[0x23D70] = 0x02;
    unbound_load();
    CHECK(pokemon_read_battle_lifecycle(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, &battle) ==
          BATTLE_LIFECYCLE_ACTIVE);
    CHECK(pokemon_read_enemy_party_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, &enemy) == 4);
    CHECK(!enemy.members[0].is_valid && enemy.members[3].is_valid && enemy.members[3].species == 354);

    /* Out-of-range absent bit (bit 4 for 4 battlers) and LoadPartyRange violation fail closed. */
    ewram[0x23D70] = 0x10;
    unbound_load();
    CHECK(pokemon_read_battle_lifecycle(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, &battle) ==
          BATTLE_LIFECYCLE_UNKNOWN);
    CHECK(pokemon_read_enemy_party_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, &enemy) == 0);
    ewram[0x23D70] = 0;
    put16(ewram + 0x23BCE + 2, 3); /* Opponent-left (pos 1) must be in 0..2, not 3..5 */
    unbound_load();
    CHECK(pokemon_read_battle_lifecycle(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, &battle) ==
          BATTLE_LIFECYCLE_UNKNOWN);
    checks++;

    /* 4. Outcome banner while inBattle=1 stays ACTIVE; teardown (inBattle=0) suppresses stale EWRAM. */
    unbound_setup_base(false);
    ewram[0x23E8A] = 4; /* BATTLE_OUTCOME_RAN while win/run text still inside inBattle=1 */
    unbound_load();
    CHECK(pokemon_read_battle_lifecycle(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, &battle) ==
          BATTLE_LIFECYCLE_ACTIVE);
    iwram[0x30F0 + 0x439] = 0x00; /* Overworld after Run: all EWRAM battle globals stay stale! */
    unbound_load();
    CHECK(pokemon_read_battle_lifecycle(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, &battle) ==
          BATTLE_LIFECYCLE_INACTIVE);
    CHECK(battle.kind == BATTLE_KIND_NONE);
    CHECK(pokemon_read_battle_presence_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg) == 0);
    CHECK(pokemon_read_enemy_party_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, &enemy) == 0);
    CHECK(!pokemon_read_battle_stat_stages_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, 1, stages));
    CHECK(pokemon_read_battle_ui_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg) == 5);
    checks++;

    /* 5. Fail-closed transitions: unreadable IWRAM, pre-send-out species==0, stale PID mismatch,
     * out-of-range stat stage (>12), uncaptured battle type flags (0xC, 0x5, 0xD, 0x40000D),
     * and shifted SaveBlock1 pointer. */
    unbound_setup_base(false);
    unbound_load();
    CHECK(pokemon_read_battle_lifecycle(NULL, NULL, mem, sizeof(ewram), cfg, &battle) == BATTLE_LIFECYCLE_UNKNOWN);
    CHECK(pokemon_read_battle_presence_gba(NULL, NULL, mem, sizeof(ewram), cfg) == 2);
    CHECK(pokemon_read_enemy_party_gba(NULL, NULL, mem, sizeof(ewram), cfg, &enemy) == 0);

    put16(ewram + 0x23BE4, 0); /* species==0 before send-out */
    unbound_load();
    CHECK(pokemon_read_battle_lifecycle(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, &battle) ==
          BATTLE_LIFECYCLE_INITIALIZING);
    CHECK(pokemon_read_battle_presence_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg) == 2);
    CHECK(pokemon_read_enemy_party_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, &enemy) == 0);

    unbound_setup_base(false);
    put32(ewram + 0x23BE4 + 0x48, 0xDEADBEEFu); /* Stale battler PID mismatch */
    unbound_load();
    CHECK(pokemon_read_battle_lifecycle(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, &battle) ==
          BATTLE_LIFECYCLE_INITIALIZING);

    unbound_setup_base(false);
    ewram[0x23BE4 + 0x19] = 13; /* Invalid Atk stage > 12 */
    unbound_load();
    CHECK(pokemon_read_battle_lifecycle(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, &battle) ==
          BATTLE_LIFECYCLE_UNKNOWN);
    CHECK(!pokemon_read_battle_stat_stages_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, 0, stages));

    const struct { uint32_t flags; uint8_t count; } uncaptured[] = {
        {0x0000000Cu, 2}, /* Single-opponent trainer (NOT_RUN in Phase 0) */
        {0x00000005u, 4}, /* Wild double (NOT_RUN) */
        {0x0000000Du, 4}, /* Ordinary trainer double (NOT_RUN) */
        {0x0040000Du, 4}, /* In-game partner double (NOT_RUN) */
    };
    for (size_t i = 0; i < sizeof(uncaptured) / sizeof(uncaptured[0]); i++) {
        unbound_setup_base(uncaptured[i].count == 4);
        put32(ewram + 0x22B4C, uncaptured[i].flags);
        unbound_load();
        CHECK(pokemon_read_battle_lifecycle(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, &battle) ==
              BATTLE_LIFECYCLE_UNKNOWN);
        CHECK(pokemon_read_battle_presence_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg) == 2);
        CHECK(pokemon_read_enemy_party_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, &enemy) == 0);
    }

    /* SaveBlock1 outside ASLR window (0x0202552C + 4 -> invalid) fails closed without harming party. */
    unbound_setup_base(false);
    put32(iwram + 0x5008, 0x02025530u);
    unbound_load();
    CHECK(!pokemon_read_player_location_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, &loc));
    CHECK(!loc.is_valid);
    CHECK(pokemon_read_player_party_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, &player) == 3);
    checks++;
}

/* Wave 2 CFRU pack (Radical Red 4.10, GS Chronicles 2.7.6, Pokemon Odyssey 4.1) ROM-free fixtures.
 * Verifies authoritative unencrypted fixed-GAEM party replay, fail-closed ability/shiny, fixed-base
 * SaveBlock1 location replay + ASLR drift refusal, fail-closed battle state, and Odyssey's standard
 * 14-box x 30-slot x 80-byte PC Box replay (while Radical Red and GS Chronicles opt out). */
static void test_wave2_cfru_pack_fixtures(void) {
    static const GbaGameId cfru_games[] = {
        GAME_RADICAL_RED, GAME_GS_CHRONICLES, GAME_POKEMON_ODYSSEY
    };

    for (size_t idx = 0; idx < sizeof(cfru_games) / sizeof(cfru_games[0]); idx++) {
        const GbaGameId gid = cfru_games[idx];
        const GameMemoryConfig* cfg = pokemon_get_game_config(gid);
        CHECK(cfg != NULL);
        CHECK(cfg->player_party_policy == PARTY_DISCOVERY_AUTHORITATIVE_STATIC);
        CHECK(cfg->storage_layout == PKMN_STORAGE_CFRU_UNVERIFIED);

        memset(ewram, 0, sizeof(ewram));
        memset(iwram, 0, sizeof(iwram));
        ewram[0x24029] = 2; /* gPlayerPartyCount */
        unbound_cfru_mon(ewram + 0x24284 + 0 * 100, 0x11223344u, 0x00010002u, 6, 0, 53, 50, 153, 153, false);
        unbound_cfru_mon(ewram + 0x24284 + 1 * 100, 0x55667788u, 0x00010002u, 9, 0, 56, 50, 154, 154, true);

        /* Fixed SaveBlock1 base (ASLR patched to 0 in SetSaveBlocksPointers). */
        put32(iwram + 0x5008, 0x0202552Cu);
        put16(ewram + 0x2552C + 0x00, 12);
        put16(ewram + 0x2552C + 0x02, 7);
        ewram[0x2552C + 0x04] = 3;  /* mapGroup */
        ewram[0x2552C + 0x05] = 14; /* mapNum */
        ewram[0x2552C + 0x06] = 0xFF;
        put16(ewram + 0x2552C + 0x08, 12);
        put16(ewram + 0x2552C + 0x0A, 7);

        /* Odyssey standard 14-box x 30-slot x 80-byte PC Box at fixed base 0x02029314. */
        put32(iwram + 0x5010, 0x02029314u);
        ewram[0x29314 + 0] = 2; /* currentBox = 2 */
        /* Write an unencrypted fixed-GAEM BoxPokemon in Box 2, Slot 5 (species #25, Pikachu). */
        uint8_t box_mon_buf[100];
        unbound_cfru_mon(box_mon_buf, 0x99AABBCCu, 0x00010002u, 25, 0, 85, 25, 60, 60, false);
        memcpy(ewram + 0x29314 + 4 + 2 * 30 * 80 + 5 * 80, box_mon_buf, 80);

        pokemon_reader_reset();
        unbound_load();

        const uint8_t* mem = memory_fixture_ewram(&fixture);
        CHECK(mem != NULL);

        PartySnapshot player;
        CHECK(pokemon_read_player_party_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, &player) == 2);
        CHECK(player.count == 2 && player.members[0].species == 6 && player.members[1].species == 9);
        CHECK(!player.members[0].ability_slot_known && player.members[0].shiny_state == PKMN_SHINY_UNKNOWN &&
              !player.members[0].is_shiny);

        PlayerLocationRaw loc;
        CHECK(pokemon_read_player_location_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, &loc));
        CHECK(loc.is_valid && loc.map_group == 3 && loc.map_num == 14 && loc.x == 12 && loc.y == 7);
        CHECK(!loc.is_indoors);

        /* All three Wave 2 CFRU games declare 2-boot-verified battle globals (and read-only Battle UI
         * callbacks), so a clear gMain.inBattle reads as a known overworld with UI fail-closed (5). */
        BattleStateRaw battle;
        CHECK(pokemon_read_battle_lifecycle(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, &battle) ==
              BATTLE_LIFECYCLE_INACTIVE);
        CHECK(pokemon_read_battle_presence_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg) == 0);
        CHECK(pokemon_read_battle_ui_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg) == 5);

        /* PC Box: Odyssey reads 14x30x80; Radical Red & GS Chronicles read 25x30x58 4-segment CFRU. */
        PcBoxRawSnapshot pc;
        PcBoxAvailability pc_avail = pokemon_read_pc_box_gba(memory_fixture_read, &fixture, gid, -1, &pc);
        if (gid == GAME_POKEMON_ODYSSEY) {
            CHECK(pc_avail == PC_BOX_AVAILABLE);
            CHECK(pc.box_count == 14 && pc.slot_count == 30 && pc.current_box == 2 && pc.box_index == 2);
            CHECK(pc.slots[5].mon.is_valid && pc.slots[5].mon.species == 25 && pc.slots[5].national_dex == 25);
            CHECK(!pc.slots[5].mon.ability_slot_known && pc.slots[5].mon.shiny_state == PKMN_SHINY_UNKNOWN);
            CHECK(!pc.slots[0].mon.is_valid);

            /* Shifted gPokemonStoragePtr outside ASLR window (4 bytes) must fail closed. */
            put32(iwram + 0x5010, 0x02029318u);
            unbound_load();
            CHECK(pokemon_read_pc_box_gba(memory_fixture_read, &fixture, gid, -1, &pc) == PC_BOX_UNREADABLE);
        } else {
            CHECK(pc_avail == PC_BOX_AVAILABLE);
            CHECK(pc.box_count == 25 && pc.slot_count == 30 && pc.current_box == 2 && pc.box_index == 2);
        }

        /* Shifted SaveBlock1 pointer outside fixed window must fail closed without harming party. */
        put32(iwram + 0x5008, 0x02025530u);
        unbound_load();
        mem = memory_fixture_ewram(&fixture);
        CHECK(!pokemon_read_player_location_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, &loc));
        CHECK(!loc.is_valid);
        CHECK(pokemon_read_player_party_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, &player) == 2);
        checks++;
    }
}

static void pack_cfru_compressed_mon(
    uint8_t out[58],
    uint32_t pid, uint32_t otid,
    uint16_t species, uint16_t held_item, uint32_t exp,
    const uint16_t moves[4],
    const uint8_t evs[6],
    uint32_t iv_egg_ability,
    uint8_t flags
) {
    memset(out, 0, 58);
    put32(out + 0x00, pid);
    put32(out + 0x04, otid);
    /* Nickname "BOX" in Gen 3 encoding (B=0xBC, O=0xC9, X=0xD2, terminator=0xFF). */
    out[0x08] = 0xBC; out[0x09] = 0xC9; out[0x0A] = 0xD2; out[0x0B] = 0xFF;
    out[0x12] = 0x02; /* language = English */
    out[0x13] = flags;
    out[0x14] = 0xBB; out[0x15] = 0xFF; /* OT "A" */
    put16(out + 0x1C, species);
    put16(out + 0x1E, held_item);
    put32(out + 0x20, exp);
    out[0x24] = 0x05; /* ppBonuses: +1 on moves 0 and 1 */
    out[0x25] = 120;  /* friendship */
    out[0x26] = 4;    /* pokeball */
    const uint16_t m0 = moves[0] & 0x3FFu;
    const uint16_t m1 = moves[1] & 0x3FFu;
    const uint16_t m2 = moves[2] & 0x3FFu;
    const uint16_t m3 = moves[3] & 0x3FFu;
    out[0x27] = (uint8_t)(m0 & 0xFFu);
    out[0x28] = (uint8_t)(((m0 >> 8) & 0x03u) | ((m1 & 0x3Fu) << 2));
    out[0x29] = (uint8_t)(((m1 >> 6) & 0x0Fu) | ((m2 & 0x0Fu) << 4));
    out[0x2A] = (uint8_t)(((m2 >> 4) & 0x3Fu) | ((m3 & 0x03u) << 6));
    out[0x2B] = (uint8_t)((m3 >> 2) & 0xFFu);
    memcpy(out + 0x2C, evs, 6);
    out[0x32] = 0x12; /* pokerus */
    out[0x33] = 0x42; /* metLocation */
    put16(out + 0x34, 0x0105u);
    put32(out + 0x36, iv_egg_ability);
}


/* === CFRU live Singles battle & Battle UI replay (Unbound 2.1.1.1, Radical Red 4.10, GS Chronicles 2.7.6, Pokemon Odyssey 4.1) ===
 * Provenance: docs/CFRU_LIVE_BATTLE_EVIDENCE.md (2-boot headless captures, numbers only). All four
 * share the CFRU battle globals and FireRed Rev 0 Battle UI globals/callbacks; gEnemyPartyCount
 * (0x0202402A) stays 0 for the whole battle, and gCurrentTurnActionNumber (0x02023BE2) walks
 * 0 -> 1 -> 2 during a turn while gAbsentBattlerFlags (0x02023D70) stays 0. Reading the turn
 * counter as the absent mask would hide a live battler. */
static void test_cfru_live_battle_fixtures(void) {
    static const struct {
        GbaGameId gid;
        uint32_t captured_flags;   /* 2-boot-captured Singles mode */
        uint32_t uncaptured_flags; /* uncaptured mode: must name no enemy */
        int kind;
    } roms[] = {
        {GAME_UNBOUND, 0x4u, 0xCu, BATTLE_KIND_WILD_SINGLE},
        {GAME_RADICAL_RED, 0xCu, 0x0040000Du, BATTLE_KIND_TRAINER_SINGLE},
        {GAME_RADICAL_RED, 0x4u, 0x0040000Du, BATTLE_KIND_WILD_SINGLE},
        {GAME_GS_CHRONICLES, 0x4u, 0xCu, BATTLE_KIND_WILD_SINGLE},
        {GAME_POKEMON_ODYSSEY, 0x4u, 0xCu, BATTLE_KIND_WILD_SINGLE},
    };

    for (size_t r = 0; r < sizeof(roms) / sizeof(roms[0]); r++) {
        const GameMemoryConfig* cfg = pokemon_get_game_config(roms[r].gid);
        CHECK(cfg != NULL);
        CHECK(cfg->battle_mons_offset == 0x23BE4u && cfg->battle_mons_size == 0x58u &&
              cfg->battle_mons_hp_offset == 0x28u && cfg->battle_mons_stat_stages_offset == 0x18u);
        CHECK(cfg->absent_battler_flags_offset == 0x23D70u && cfg->absent_battler_flags_offset != 0x23BE2u);

        BattleStateRaw battle;
        PartySnapshot player, enemy;
        ActiveEnemyInfo info;
        int8_t stages[7];
        const uint8_t* mem;

        /* 1. Action menu and mid-turn: gCurrentTurnActionNumber 0, 1, 2 with gAbsentBattlerFlags 0. */
        for (uint8_t turn_action = 0; turn_action <= 2; turn_action++) {
            unbound_setup_base(false);
            put32(ewram + 0x22B4C, roms[r].captured_flags);
            ewram[0x23BE2] = turn_action;
            pokemon_reader_reset();
            unbound_load();
            mem = memory_fixture_ewram(&fixture);

            CHECK(pokemon_read_battle_lifecycle(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, &battle) ==
                  BATTLE_LIFECYCLE_ACTIVE);
            CHECK((int)battle.kind == roms[r].kind && battle.battlers_count == 2);
            CHECK(battle.absent_flags_readable && battle.absent_battler_flags == 0);
            CHECK(pokemon_read_battle_presence_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg) == 1);

            CHECK(pokemon_read_player_party_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, &player) == 3);
            CHECK(player.active_battler_known && player.active_battler_slot == 0 &&
                  player.members[0].current_hp == 175);

            /* The enemy count byte is 0, yet the mapped opponent battler publishes slot 0 with live HP. */
            CHECK(ewram[0x2402A] == 0);
            CHECK(pokemon_read_enemy_party_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, &enemy) == 1);
            CHECK(enemy.members[0].is_valid && enemy.members[0].species == 646 &&
                  enemy.members[0].current_hp == 48 && enemy.opponent_battlers == 1 &&
                  !enemy.active_enemy_ambiguous);
            CHECK(pokemon_resolve_active_enemy(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, &enemy, &info) ==
                  ACTIVE_ENEMY_SLOT);
            CHECK(info.battler_index == 1 && info.party_slot == 0);

            /* Stages skip the +0x18 byte and decode +0x19..+0x1F behind the lifecycle gate. */
            CHECK(pokemon_read_battle_stat_stages_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, 1, stages));
            CHECK(stages[0] == -1 && stages[1] == 0 && stages[2] == 0 &&
                  stages[3] == 1 && stages[4] == -2 && stages[5] == 0 && stages[6] == 2);
            CHECK(pokemon_read_battle_stat_stages_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, 0, stages));
            for (int i = 0; i < 7; i++) CHECK(stages[i] == 0);
        }

        /* 2. A real absent bit still hides the opponent: the mask is honoured, just from 0x23D70. */
        unbound_setup_base(false);
        put32(ewram + 0x22B4C, roms[r].captured_flags);
        ewram[0x23D70] = 0x02;
        pokemon_reader_reset();
        unbound_load();
        mem = memory_fixture_ewram(&fixture);
        CHECK(pokemon_read_enemy_party_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, &enemy) == 0);
        CHECK(pokemon_resolve_active_enemy(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, &enemy, &info) !=
              ACTIVE_ENEMY_SLOT);

        /* 3. Uncaptured modes name no enemy: the other Singles mode and a two-opponent double. */
        unbound_setup_base(false);
        put32(ewram + 0x22B4C, roms[r].uncaptured_flags);
        pokemon_reader_reset();
        unbound_load();
        mem = memory_fixture_ewram(&fixture);
        CHECK(pokemon_read_enemy_party_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, &enemy) == 0);
        CHECK(pokemon_resolve_active_enemy(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, &enemy, &info) ==
              ACTIVE_ENEMY_UNKNOWN);
        /* ...and the lifecycle itself stays UNKNOWN: no player HP overlay, no stat stages. */
        CHECK(pokemon_read_battle_lifecycle(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, &battle) ==
              BATTLE_LIFECYCLE_UNKNOWN);
        CHECK(pokemon_read_battle_presence_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg) == 2);
        CHECK(!pokemon_read_battle_stat_stages_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, 0, stages));
        CHECK(!pokemon_read_battle_stat_stages_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, 1, stages));
        CHECK(pokemon_read_player_party_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, &player) == 3);
        CHECK(!player.active_battler_known && player.members[0].current_hp == 200);

        /* 3b. Battle-2 entry: gMain.inBattle is set and the globals already describe the new
         * battle, but gBattleMons still holds Battle 1's records. A PID or OT ID that does not
         * match the mapped party record keeps the battle INITIALIZING, so the stale HP (9, vs. party HP 200) and
         * stale stages are never applied. */
        for (int stale = 0; stale < 2; stale++) {
            const uint8_t stale_stages[7] = {6, 6, 6, 6, 6, 6, 6};
            unbound_setup_base(false);
            put32(ewram + 0x22B4C, roms[r].captured_flags);
            if (stale == 0) unbound_battle_mon(0, 0x77777771u, 0xAAAA0001u, 130, 9, 250, 0x14, stale_stages);
            else unbound_battle_mon(1, 0x44444443u, 0xCCCC0009u, 646, 9, 201, 0x14, stale_stages);
            pokemon_reader_reset();
            unbound_load();
            mem = memory_fixture_ewram(&fixture);
            CHECK(pokemon_read_battle_lifecycle(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, &battle) ==
                  BATTLE_LIFECYCLE_INITIALIZING);
            CHECK(pokemon_read_player_party_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, &player) == 3);
            CHECK(!player.active_battler_known && player.members[0].current_hp == 200);
            CHECK(pokemon_read_enemy_party_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, &enemy) == 0);
            CHECK(!pokemon_read_battle_stat_stages_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, 0, stages));
            CHECK(!pokemon_read_battle_stat_stages_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, 1, stages));
        }

        /* 3c. The EWRAM-only entry points cannot see gMain.inBattle, so they refuse even a
         * fully valid captured battle rather than publish stale post-battle gBattleMons. */
        unbound_setup_base(false);
        put32(ewram + 0x22B4C, roms[r].captured_flags);
        pokemon_reader_reset();
        unbound_load();
        mem = memory_fixture_ewram(&fixture);
        CHECK(!pokemon_read_battle_stat_stages(mem, sizeof(ewram), cfg, 0, stages));
        CHECK(!pokemon_read_battle_stat_stages(mem, sizeof(ewram), cfg, 1, stages));
        CHECK(pokemon_read_battle_ui_state(mem, sizeof(ewram), cfg) == 0);
        if (roms[r].gid != GAME_UNBOUND) { /* Unbound's own captured double is covered above. */
            unbound_setup_base(true);
            pokemon_reader_reset();
            unbound_load();
            mem = memory_fixture_ewram(&fixture);
            CHECK(pokemon_read_enemy_party_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, &enemy) == 0);
            CHECK(pokemon_resolve_active_enemy(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, &enemy, &info) !=
                  ACTIVE_ENEMY_SLOT);
        }

        /* 4. After the battle every EWRAM global stays stale (count 2, turn action 2, outcome set,
         * gBattleMons intact) and stale UI pointers remain in IWRAM; only gMain.inBattle clears,
         * and it suppresses all of it (UI fails closed to 5). */
        unbound_setup_base(false);
        put32(ewram + 0x22B4C, roms[r].captured_flags);
        ewram[0x23BE2] = 2;
        ewram[0x23E8A] = 1;
        put32(iwram + 0x4F84, 0x08014041u);
        put32(iwram + 0x4FE0, 0x0802E439u);
        iwram[0x30F0 + 0x439] = 0x00;
        pokemon_reader_reset();
        unbound_load();
        mem = memory_fixture_ewram(&fixture);
        CHECK(pokemon_read_battle_lifecycle(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, &battle) ==
              BATTLE_LIFECYCLE_INACTIVE);
        CHECK(pokemon_read_battle_presence_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg) == 0);
        CHECK(pokemon_read_enemy_party_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, &enemy) == 0);
        CHECK(pokemon_resolve_active_enemy(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, &enemy, &info) ==
              ACTIVE_ENEMY_NONE_ACTIVE);
        CHECK(!pokemon_read_battle_stat_stages_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, 1, stages));
        CHECK(pokemon_read_battle_ui_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg) == 5u);
        CHECK(pokemon_read_player_party_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, &player) == 3);
        CHECK(!player.active_battler_known);

        /* 5. Read-only Battle UI & action/move cursors across all four CFRU ROMs (2-boot verified):
         * Action menu (state=1) cursor sweep 0->1->3->2->0 (1-based 1->2->4->3->1),
         * Move menu (state=2) cursor sweep 0->1->2->3->0 (1-based 1->2->3->4->1),
         * RunTurnActions (state=7), CompleteOnInactiveTextPrinter (state=8), and Doubles refusal (5). */
        CHECK(cfg->battle_main_func_gba_address == 0x03004F84u &&
              cfg->action_selection_func_ptr == 0x08014041u &&
              cfg->run_turn_actions_func_ptr == 0x080155C9u &&
              cfg->battler_controller_funcs_gba_address == 0x03004FE0u &&
              cfg->action_selection_cursor_gba_address == 0x02023FF8u &&
              cfg->move_selection_cursor_gba_address == 0x02023FFCu &&
              cfg->handle_input_choose_action_func_ptr == 0x0802E439u &&
              cfg->handle_input_choose_move_func_ptr == 0x0802EA11u &&
              cfg->controller_wait_for_string_func_ptr == 0x08030611u);
        static const uint8_t action_seq[] = {0, 1, 3, 2, 0};
        for (size_t i = 0; i < sizeof(action_seq); i++) {
            unbound_setup_base(false);
            put32(ewram + 0x22B4C, roms[r].captured_flags);
            put32(iwram + 0x4F84, 0x08014041u);
            put32(iwram + 0x4FE0, 0x0802E439u);
            ewram[0x23FF8] = action_seq[i];
            ewram[0x23FFC] = 0;
            pokemon_reader_reset();
            unbound_load();
            mem = memory_fixture_ewram(&fixture);
            uint32_t ui = pokemon_read_battle_ui_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg);
            CHECK((ui & 0xFu) == 1u);
            CHECK(((ui >> 4) & 0xFu) == 1u);
            CHECK(((ui >> 8) & 0xFu) == (uint32_t)(action_seq[i] + 1u));
            CHECK(((ui >> 12) & 0xFu) == 1u);
            CHECK(((ui >> 16) & 0xFu) == 1u);
        }
        static const uint8_t move_seq[] = {0, 1, 2, 3, 0};
        for (size_t i = 0; i < sizeof(move_seq); i++) {
            unbound_setup_base(false);
            put32(ewram + 0x22B4C, roms[r].captured_flags);
            put32(iwram + 0x4F84, 0x08014041u);
            put32(iwram + 0x4FE0, 0x0802EA11u);
            ewram[0x23FF8] = 0;
            ewram[0x23FFC] = move_seq[i];
            pokemon_reader_reset();
            unbound_load();
            mem = memory_fixture_ewram(&fixture);
            uint32_t ui = pokemon_read_battle_ui_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg);
            CHECK((ui & 0xFu) == 2u);
            CHECK(((ui >> 4) & 0xFu) == 1u);
            CHECK(((ui >> 8) & 0xFu) == 1u);
            CHECK(((ui >> 12) & 0xFu) == (uint32_t)(move_seq[i] + 1u));
            CHECK(((ui >> 16) & 0xFu) == 1u);
        }
        /* RunTurnActions -> state=7; CompleteOnInactiveTextPrinter -> state=8. */
        unbound_setup_base(false);
        put32(ewram + 0x22B4C, roms[r].captured_flags);
        put32(iwram + 0x4F84, 0x080155C9u);
        put32(iwram + 0x4FE0, 0x0802E439u);
        pokemon_reader_reset();
        unbound_load();
        mem = memory_fixture_ewram(&fixture);
        CHECK((pokemon_read_battle_ui_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg) & 0xFu) == 7u);

        unbound_setup_base(false);
        put32(ewram + 0x22B4C, roms[r].captured_flags);
        put32(iwram + 0x4F84, 0x08014041u);
        put32(iwram + 0x4FE0, 0x08030611u);
        pokemon_reader_reset();
        unbound_load();
        mem = memory_fixture_ewram(&fixture);
        CHECK((pokemon_read_battle_ui_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg) & 0xFu) == 8u);

        /* Doubles battle (2 player battlers): UI must stay fail-closed (state=5). */
        unbound_setup_base(true);
        put32(iwram + 0x4F84, 0x08014041u);
        put32(iwram + 0x4FE0, 0x0802E439u);
        pokemon_reader_reset();
        unbound_load();
        mem = memory_fixture_ewram(&fixture);
        CHECK((pokemon_read_battle_ui_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg) & 0xFu) == 5u);
        checks++;
    }
}

/*
 * ROM-free CFRU 25-box x 30-slot x 58-byte 4-segment PC Box replay & fail-closed rejection suite.
 * Covers all 4 non-contiguous EWRAM segments (0..18, 19..21, 22..23, 24) shared by
 * Pokemon Unbound v2.1.1.1, Radical Red v4.10, and GS Chronicles v2.7.6.
 */
static void test_cfru_25box_pc_box_replay(void) {
    static const GbaGameId cfru_games[] = {GAME_UNBOUND, GAME_RADICAL_RED, GAME_GS_CHRONICLES};
    static const struct {
        uint8_t box;
        uint32_t ewram_offset;
        uint16_t species;
        uint16_t held_item;
        uint16_t moves[4];
    } seg_probes[] = {
        /* Segment 0 start (Box 0 @ 0x02029318) and end (Box 18 @ 0x02029318 + 18*1740 = 0x02030D70) */
        {0,  0x29318u,                1002u, 200u, {742u, 528u, 85u, 1023u}},
        {18, 0x29318u + 18u * 1740u,  1102u, 221u, {922u, 452u, 369u, 252u}},
        /* Segment 1 start (Box 19 @ 0x0203CB44) and end (Box 21 @ 0x0203D8DC) */
        {19, 0x3CB44u,                942u,  158u, {710u, 394u, 282u, 575u}},
        {21, 0x3CB44u + 2u * 1740u,   445u,  240u, {89u,  200u, 442u, 530u}},
        /* Segment 2 start (Box 22 @ 0x02027434) and end (Box 23 @ 0x02027B00) */
        {22, 0x27434u,                277u,  179u, {412u, 348u, 182u, 521u}},
        {23, 0x27434u + 1u * 1740u,   1293u, 538u, {800u, 611u, 1000u, 1u}},
        /* Segment 3 (Box 24 @ 0x02024638) */
        {24, 0x24638u,                25u,   236u, {85u,  98u,  528u, 417u}},
    };

    for (size_t g = 0; g < sizeof(cfru_games) / sizeof(cfru_games[0]); g++) {
        const GbaGameId gid = cfru_games[g];
        const bool is_unbound = (gid == GAME_UNBOUND);
        memset(ewram, 0, sizeof(ewram));
        memset(iwram, 0, sizeof(iwram));
        put32(iwram + 0x5010, 0x02029314u);
        ewram[0x29314 + 0] = 24; /* currentBox = 24 (segment 3) */

        /* Shiny PID for Unbound (< 16): tid=0x0010, sid=0x0020, pid_lo=0x0030, pid_hi=0x0007 -> sv=7 < 16 */
        const uint32_t shiny_pid = 0x00070030u;
        const uint32_t otid = 0x00200010u;
        const uint8_t evs[6] = {4, 252, 0, 252, 0, 0};
        /* IVs: hp=31, atk=30, def=29, spe=28, spa=27, spdef=26; isEgg=0; hiddenAbility(bit31)=1 */
        const uint32_t iv_hidden =
            (31u << 0) | (30u << 5) | (29u << 10) | (28u << 15) | (27u << 20) | (26u << 25) | (1u << 31);
        const uint32_t iv_egg =
            (15u << 0) | (15u << 5) | (15u << 10) | (15u << 15) | (15u << 20) | (15u << 25) | (1u << 30);

        for (size_t p = 0; p < sizeof(seg_probes) / sizeof(seg_probes[0]); p++) {
            uint8_t mon58[58];
            /* Slot 0: valid mon with hidden ability bit and shiny PID. */
            pack_cfru_compressed_mon(mon58, shiny_pid, otid, seg_probes[p].species,
                                     seg_probes[p].held_item, 125000u, seg_probes[p].moves,
                                     evs, iv_hidden, 0x02u);
            memcpy(ewram + seg_probes[p].ewram_offset + 0u * 58u, mon58, 58);

            /* Slot 1: Bad Egg (flags bit 0 set) -> must be skipped. */
            pack_cfru_compressed_mon(mon58, 0x11223344u, otid, 25u, 0u, 1000u,
                                     seg_probes[p].moves, evs, iv_hidden, 0x03u);
            memcpy(ewram + seg_probes[p].ewram_offset + 1u * 58u, mon58, 58);

            /* Slot 2: valid Egg (bit 30 set, not Bad Egg) -> preserved as is_egg. */
            pack_cfru_compressed_mon(mon58, 0x22334455u, otid, 443u, 0u, 0u,
                                     seg_probes[p].moves, evs, iv_egg, 0x06u);
            memcpy(ewram + seg_probes[p].ewram_offset + 2u * 58u, mon58, 58);

            /* Slot 3: out-of-domain species (>= 2000) -> rejected. */
            pack_cfru_compressed_mon(mon58, 0x33445566u, otid, 2000u, 0u, 500u,
                                     seg_probes[p].moves, evs, iv_hidden, 0x02u);
            memcpy(ewram + seg_probes[p].ewram_offset + 3u * 58u, mon58, 58);

            /* Slot 29 (last slot in box): valid normal-ability mon (bit 31 = 0, pid & 1 = 1). */
            pack_cfru_compressed_mon(mon58, 0x12345679u, otid, seg_probes[p].species,
                                     0u, 8000u, seg_probes[p].moves, evs,
                                     iv_hidden & ~(1u << 31), 0x02u);
            memcpy(ewram + seg_probes[p].ewram_offset + 29u * 58u, mon58, 58);
        }

        unbound_load();

        /* Current box (-1) resolves to Box 24 (segment 3). */
        PcBoxRawSnapshot pc;
        CHECK(pokemon_read_pc_box_gba(memory_fixture_read, &fixture, gid, -1, &pc) == PC_BOX_AVAILABLE);
        CHECK(pc.box_index == 24 && pc.current_box == 24 && pc.box_count == 25 && pc.slot_count == 30);
        CHECK(pc.slots[0].mon.species == 25u);

        /* Verify every probed box across all 4 EWRAM segments. */
        for (size_t p = 0; p < sizeof(seg_probes) / sizeof(seg_probes[0]); p++) {
            CHECK(pokemon_read_pc_box_gba(memory_fixture_read, &fixture, gid, seg_probes[p].box, &pc) == PC_BOX_AVAILABLE);
            CHECK(pc.box_index == seg_probes[p].box && pc.box_count == 25 && pc.current_box == 24 && pc.slot_count == 30);

            const PcBoxRawSlot* s0 = &pc.slots[0];
            CHECK(s0->mon.is_valid && !s0->mon.is_empty && !s0->mon.is_egg);
            CHECK(s0->mon.species == seg_probes[p].species);
            CHECK(s0->mon.held_item == seg_probes[p].held_item);
            CHECK(s0->mon.experience == 125000u);
            CHECK(s0->mon.friendship == 120u);
            CHECK(s0->mon.moves[0] == seg_probes[p].moves[0]);
            CHECK(s0->mon.moves[1] == seg_probes[p].moves[1]);
            CHECK(s0->mon.moves[2] == seg_probes[p].moves[2]);
            CHECK(s0->mon.moves[3] == seg_probes[p].moves[3]);
            CHECK(s0->mon.hp_iv == 31 && s0->mon.attack_iv == 30 && s0->mon.defense_iv == 29 &&
                  s0->mon.speed_iv == 28 && s0->mon.sp_attack_iv == 27 && s0->mon.sp_defense_iv == 26);
            CHECK(s0->mon.hp_ev == 4 && s0->mon.attack_ev == 252 && s0->mon.speed_ev == 252);
            CHECK(strcmp(s0->mon.nickname, "BOX") == 0);
            CHECK(s0->national_dex == 0 && s0->ability_id == -1 && s0->growth_rate == -1);
            if (is_unbound) {
                CHECK(s0->mon.ability_slot_known && s0->mon.ability_slot == 2);
                CHECK(s0->mon.is_shiny && s0->mon.shiny_state == PKMN_SHINY_YES);
                CHECK(pc.slots[29].mon.ability_slot_known && pc.slots[29].mon.ability_slot == 1);
                CHECK(!pc.slots[29].mon.is_shiny && pc.slots[29].mon.shiny_state == PKMN_SHINY_NO);
            } else {
                CHECK(!s0->mon.ability_slot_known && s0->mon.shiny_state == PKMN_SHINY_UNKNOWN && !s0->mon.is_shiny);
                CHECK(!pc.slots[29].mon.ability_slot_known && pc.slots[29].mon.shiny_state == PKMN_SHINY_UNKNOWN);
            }

            /* Slot 1 (Bad Egg), Slot 3 (species >= 2000), Slot 4 (empty) rejected/empty; Slot 2 Egg kept. */
            CHECK(!pc.slots[1].mon.is_valid && pc.slots[1].mon.species == 0);
            CHECK(pc.slots[2].mon.is_valid && pc.slots[2].mon.is_egg && pc.slots[2].mon.species == 443u);
            CHECK(!pc.slots[3].mon.is_valid && pc.slots[3].mon.species == 0);
            CHECK(!pc.slots[4].mon.is_valid && pc.slots[4].mon.species == 0);
            CHECK(pc.slots[29].mon.is_valid && pc.slots[29].mon.species == seg_probes[p].species);
            checks++;
        }

        /* Out-of-range requested box (25 or -2) must fail closed. */
        CHECK(pokemon_read_pc_box_gba(memory_fixture_read, &fixture, gid, 25, &pc) == PC_BOX_UNREADABLE);
        CHECK(pokemon_read_pc_box_gba(memory_fixture_read, &fixture, gid, -2, &pc) == PC_BOX_UNREADABLE);

        /* Out-of-range currentBox (>= 25) must fail closed. */
        ewram[0x29314 + 0] = 25;
        unbound_load();
        CHECK(pokemon_read_pc_box_gba(memory_fixture_read, &fixture, gid, -1, &pc) == PC_BOX_UNREADABLE);
        CHECK(pokemon_read_pc_box_gba(memory_fixture_read, &fixture, gid, 0, &pc) == PC_BOX_UNREADABLE);

        /* Shifted gPokemonStoragePtr (fixed window = 4) must fail closed. */
        ewram[0x29314 + 0] = 0;
        put32(iwram + 0x5010, 0x02029318u);
        unbound_load();
        CHECK(pokemon_read_pc_box_gba(memory_fixture_read, &fixture, gid, 0, &pc) == PC_BOX_UNREADABLE);
        checks++;
    }
}

static void test_hns_pc_box_replay(void) {
    /* Heart & Soul 2.0.5 PC Box replay (gPokemonStoragePtr @ 0x030041DC -> 0x02009EC4 + ASLR 0..124,
     * 14 boxes x 30 slots x 80B Expansion BoxPokemon, sizeof(PokemonStorage) = 0x8560). */
    const uint32_t base = 0x02009EC4u;
    const uint32_t live_aslr[] = {0u, 68u, 76u, 124u};
    PcBoxRawSnapshot pc;
    for (size_t i = 0; i < sizeof(live_aslr) / sizeof(live_aslr[0]); i++) {
        memset(ewram, 0, sizeof(ewram));
        memset(iwram, 0, sizeof(iwram));
        const uint32_t storage = base + live_aslr[i];
        const uint32_t off = storage - DUALDEX_GBA_EWRAM_BASE;
        put32(iwram + 0x41DC, storage);
        ewram[off + 0] = 13u; /* currentBox = 13 */

        /* Box 0 slot 0: Treecko (252, inside old vanilla gap); Box 13 slot 29: Sylveon (700, > 411). */
        uint8_t mon100[100];
        mon(mon100, 252u, true);
        memcpy(ewram + off + 4u, mon100, 80);
        mon(mon100, 700u, true);
        memcpy(ewram + off + 4u + 13u * 30u * 80u + 29u * 80u, mon100, 80);
        /* Box 0 slot 1: Bad Egg (bit 0 of 0x13) must be skipped. */
        mon(mon100, 461u, true);
        mon100[0x13] |= 1u;
        memcpy(ewram + off + 4u + 80u, mon100, 80);

        write_pair();
        CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);

        CHECK(pokemon_read_pc_box_gba(memory_fixture_read, &fixture, GAME_HEART_AND_SOUL, 0, &pc) == PC_BOX_AVAILABLE);
        CHECK(pc.box_index == 0u && pc.box_count == 14u && pc.current_box == 13u && pc.slot_count == 30u);
        CHECK(pc.slots[0].mon.is_valid && pc.slots[0].mon.species == 252u &&
              pc.slots[0].mon.moves[0] == 900u && pc.slots[0].mon.ability_slot_known &&
              pc.slots[0].mon.ability_slot == 2u && pc.slots[0].mon.gigantamax_factor &&
              pc.slots[0].national_dex == 0 && pc.slots[0].ability_id == -1 && pc.slots[0].growth_rate == -1);
        CHECK(!pc.slots[1].mon.is_valid && pc.slots[1].mon.species == 0);

        CHECK(pokemon_read_pc_box_gba(memory_fixture_read, &fixture, GAME_HEART_AND_SOUL, -1, &pc) == PC_BOX_AVAILABLE);
        CHECK(pc.box_index == 13u && pc.slots[29].mon.is_valid && pc.slots[29].mon.species == 700u &&
              pc.slots[29].national_dex == 0);
        checks++;
    }

    /* Fail-closed: pointer below base (0x02009EC0), past 128B ASLR window (0x02009F44), unaligned, or bad currentBox. */
    const uint32_t bad_ptrs[] = {base - 4u, base + 128u, base + 2u, 0u, 0x030041DCu};
    for (size_t i = 0; i < sizeof(bad_ptrs) / sizeof(bad_ptrs[0]); i++) {
        put32(iwram + 0x41DC, bad_ptrs[i]);
        write_pair();
        CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);
        CHECK(pokemon_read_pc_box_gba(memory_fixture_read, &fixture, GAME_HEART_AND_SOUL, 0, &pc) == PC_BOX_UNREADABLE);
    }
    put32(iwram + 0x41DC, base + 76u);
    ewram[(base + 76u - DUALDEX_GBA_EWRAM_BASE) + 0] = 14u;
    write_pair();
    CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);
    CHECK(pokemon_read_pc_box_gba(memory_fixture_read, &fixture, GAME_HEART_AND_SOUL, -1, &pc) == PC_BOX_UNREADABLE);
    CHECK(pokemon_read_pc_box_gba(memory_fixture_read, &fixture, GAME_HEART_AND_SOUL, 14, &pc) == PC_BOX_UNREADABLE);
    checks++;
}

static void rowe_write_slot_76(
    uint8_t* dst, uint32_t pid, uint32_t otid, uint16_t species, uint8_t form,
    uint8_t nature, uint32_t exp, uint16_t move1, uint8_t level, uint16_t hp, uint16_t max_hp
) {
    memset(dst, 0, 76);
    put32(dst + 0x00, pid);
    put32(dst + 0x04, otid);
    dst[0x08] = 0xCC; dst[0x09] = 0xD9; dst[0x0A] = 0xFF; /* "Re" */
    put32(dst + 0x14, ((uint32_t)move1 & 0x3FFu) | ((exp & 0x1FFFFFu) << 10));
    put32(dst + 0x1C, ((uint32_t)species & 0xFFFu) | (((uint32_t)form & 0x1Fu) << 12));
    dst[0x27] = (uint8_t)((nature & 0x1Fu) << 2);
    dst[0x34] = 35;
    dst[0x3C] = level;
    put16(dst + 0x3E, hp);
    put16(dst + 0x40, max_hp);
    put16(dst + 0x42, 20);
    put16(dst + 0x44, 20);
    put16(dst + 0x46, 20);
    put16(dst + 0x48, 20);
    put16(dst + 0x4A, 20);
}

/* R.O.W.E. v2.1.9.1 ROM-free live battle, non-KO turn guard, UI, teardown, and 21x30x52 PC Box replay. */
static void test_rowe_live_battle_ui_and_pc_box_fixtures(void) {
    const GameMemoryConfig* cfg = pokemon_get_game_config(GAME_ROWE_2_1_9_1);
    CHECK(cfg != NULL);
    memset(ewram, 0, sizeof(ewram));
    memset(iwram, 0, sizeof(iwram));

    /* Player party (1 mon: Galarian Farfetch'd #1574) and Enemy party (wild Poochyena #261; gEnemyPartyCount stays 0) */
    ewram[0x25125] = 1;
    ewram[0x25126] = 0;
    rowe_write_slot_76(ewram + 0x25128, 0x10203040u, 0x00010002u, 1574, 0, 4, 1200, 33, 10, 29, 29);
    rowe_write_slot_76(ewram + 0x252F0, 0x20304050u, 0x00010002u, 261, 0, 2, 300, 33, 5, 18, 18);

    /* Active 96-byte gBattleMons[0..1] (species:11 bitfield 0x0E26 -> 1574 with bit 11 set) */
    uint8_t* bm0 = ewram + 0x24C10;
    uint8_t* bm1 = ewram + 0x24C10 + 96;
    const uint8_t bm0_stages[8] = {6, 8, 5, 7, 6, 4, 6, 9};
    const uint8_t bm1_stages[8] = {6, 6, 5, 6, 6, 6, 6, 6};
    put16(bm0 + 0x00, 0x0E26u);
    memcpy(bm0 + 0x18, bm0_stages, 8);
    put16(bm0 + 0x2A, 25u);
    put32(bm0 + 0x4C, 0x10203040u);
    put32(bm0 + 0x58, 0x00010002u);
    put16(bm1 + 0x00, 261u);
    memcpy(bm1 + 0x18, bm1_stages, 8);
    put16(bm1 + 0x2A, 12u);
    put32(bm1 + 0x4C, 0x20304050u);
    put32(bm1 + 0x58, 0x00010002u);

    /* Battle globals + non-KO turn guard (gCurrentTurnActionNumber=2 vs gAbsentBattlerFlags=0) */
    put32(ewram + 0x24B6C, 0x00000004u);
    ewram[0x24BF8] = 2;
    put16(ewram + 0x24BFA, 0);
    put16(ewram + 0x24BFC, 0);
    ewram[0x24C02] = 0;
    ewram[0x24C03] = 1;
    ewram[0x24C0E] = 2; /* gCurrentTurnActionNumber stepped during Turn 1 */
    ewram[0x24DBD] = 0; /* real gAbsentBattlerFlags stays 0 */
    ewram[0x24F32] = 0; /* gBattleOutcome */
    iwram[0x2B90 + 0x439] = 0x02; /* gMain.inBattle bit 1 */
    put32(iwram + 0x4A64, 0x08040E49u); /* HandleTurnActionSelectionState */
    put32(iwram + 0x4AD0, 0x08075791u); /* HandleInputChooseAction */
    ewram[0x250B4] = 1; /* BAG */
    ewram[0x250B8] = 0;

    /* PC Box storage at ASLR-shifted 0x02029A9C + 120 = 0x02029B14, box 0 slot 3 = Alolan Rattata #1551 */
    put32(iwram + 0x4B04, 0x02029B14u);
    ewram[0x29B14 + 0] = 0;
    uint8_t box_slot[76];
    rowe_write_slot_76(box_slot, 0x30405060u, 0x00010002u, 1551, 1, 12, 8888, 33, 0, 0, 0);
    memcpy(ewram + 0x29B14 + 4 + 3 * 52, box_slot, 52);

    pokemon_reader_reset();
    unbound_load();
    const uint8_t* mem = memory_fixture_ewram(&fixture);
    CHECK(mem != NULL);

    BattleStateRaw battle;
    PartySnapshot player, enemy;
    ActiveEnemyInfo info;
    int8_t stages[7] = {0};
    int8_t stages_gba[7] = {0};
    CHECK(pokemon_read_battle_lifecycle(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, &battle) ==
          BATTLE_LIFECYCLE_ACTIVE);
    CHECK(battle.kind == BATTLE_KIND_WILD_SINGLE);
    CHECK(pokemon_read_battle_presence_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg) == 1);
    CHECK(pokemon_read_player_party_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, &player) == 1);
    CHECK(player.active_battler_known && player.active_battler_slot == 0 && player.members[0].current_hp == 25);
    CHECK(pokemon_read_enemy_party_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, &enemy) == 1);
    CHECK(enemy.active_battler_known && enemy.active_battler_slot == 0 &&
          enemy.members[0].species == 261 && enemy.members[0].current_hp == 12);
    CHECK(pokemon_resolve_active_enemy(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, NULL, &info) ==
          ACTIVE_ENEMY_SLOT && info.party_slot == 0 && info.battler_index == 1 && !info.fainted);

    /* Stat stages must mask species:11 (0x0E26 -> 1574) in both EWRAM and GBA-gated readers */
    CHECK(pokemon_read_battle_stat_stages(mem, sizeof(ewram), cfg, 0, stages));
    CHECK(stages[0] == 2 && stages[1] == -1 && stages[2] == 1 && stages[3] == 0 &&
          stages[4] == -2 && stages[5] == 0 && stages[6] == 3);
    CHECK(pokemon_read_battle_stat_stages_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, 0, stages_gba));
    CHECK(memcmp(stages, stages_gba, sizeof(stages)) == 0);
    CHECK(pokemon_read_battle_stat_stages_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, 1, stages_gba));
    CHECK(stages_gba[0] == 0 && stages_gba[1] == -1 && stages_gba[2] == 0);

    uint32_t ui = pokemon_read_battle_ui_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg);
    CHECK((ui & 0xFu) == 1u && ((ui >> 8) & 0xFu) == 2u && ((ui >> 12) & 0xFu) == 1u);

    put32(iwram + 0x4A64, 0x080433C1u); /* RunTurnActions */
    unbound_load();
    ui = pokemon_read_battle_ui_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg);
    CHECK((ui & 0xFu) == 7u);

    /* Post-exit teardown suppresses stale gBattleMons, stat stages, and gEnemyParty */
    iwram[0x2B90 + 0x439] = 0x00;
    ewram[0x24F32] = 4;
    unbound_load();
    CHECK(pokemon_read_battle_lifecycle(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, &battle) ==
          BATTLE_LIFECYCLE_INACTIVE);
    CHECK(pokemon_read_battle_presence_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg) == 0);
    CHECK(pokemon_read_enemy_party_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, &enemy) == 0);
    CHECK(pokemon_resolve_active_enemy(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, NULL, &info) ==
          ACTIVE_ENEMY_NONE_ACTIVE);
    CHECK(!pokemon_read_battle_stat_stages_gba(memory_fixture_read, &fixture, mem, sizeof(ewram), cfg, 0, stages_gba));

    /* PC Box replay across ASLR-shifted base + bounds refusal */
    PcBoxRawSnapshot pc;
    CHECK(pokemon_read_pc_box_gba(memory_fixture_read, &fixture, GAME_ROWE_2_1_9_1, -1, &pc) == PC_BOX_AVAILABLE);
    CHECK(pc.box_count == 21 && pc.slot_count == 30 && pc.current_box == 0 && pc.box_index == 0);
    CHECK(pc.slots[3].mon.is_valid && pc.slots[3].mon.species == 1551 && pc.slots[3].mon.raw_form == 1);
    CHECK(!pc.slots[0].mon.is_valid);
    CHECK(pokemon_read_pc_box_gba(memory_fixture_read, &fixture, GAME_ROWE_2_1_9_1, 21, &pc) == PC_BOX_UNREADABLE);
    checks++;
}

static void test_live_battler_snapshot_replay(void) {
    /* Verify live Singles gBattleMons snapshots across CFRU, Expansion Trio, and R.O.W.E. */
    const GameMemoryConfig* cfru = pokemon_get_game_config(GAME_UNBOUND);
    const GameMemoryConfig* exp  = pokemon_get_game_config(GAME_EMERALD_IMPERIUM);
    const GameMemoryConfig* rowe = pokemon_get_game_config(GAME_ROWE_2_1_9_1);
    CHECK(cfru && exp && rowe);

    /* 1. CFRU (Unbound, Radical Red wild/trainer, GS Chronicles wild 0x58) active Singles + post-exit suppression */
    static const struct { GbaGameId gid; uint32_t flags; uint32_t refused_flags; } cfru_live_cases[] = {
        {GAME_UNBOUND,       0x4u, 0xCu},
        {GAME_RADICAL_RED,   0xCu, 0x0040000Du},
        {GAME_RADICAL_RED,   0x4u, 0x0040000Du},
        {GAME_GS_CHRONICLES, 0x4u, 0xCu},
    };
    const uint8_t* mem = NULL;
    LiveBattlerSnapshot p_snap, e_snap;
    for (size_t c = 0; c < sizeof(cfru_live_cases) / sizeof(cfru_live_cases[0]); c++) {
        const GameMemoryConfig* ccfg = pokemon_get_game_config(cfru_live_cases[c].gid);
        CHECK(ccfg != NULL);
        memset(ewram, 0, sizeof(ewram));
        memset(iwram, 0, sizeof(iwram));
        iwram[(ccfg->main_struct_gba_address - 0x03000000u) + ccfg->main_in_battle_byte_offset] =
            (uint8_t)(1u << ccfg->main_in_battle_bit);
        ewram[ccfg->battlers_count_offset] = 2u;
        put32(ewram + ccfg->battle_type_flags_offset, cfru_live_cases[c].flags);
        ewram[ccfg->absent_battler_flags_offset] = 0u;
        ewram[ccfg->battler_positions_offset + 0] = 0u;
        ewram[ccfg->battler_positions_offset + 1] = 1u;
        put16(ewram + ccfg->battler_party_indexes_offset + 0, 0u);
        put16(ewram + ccfg->battler_party_indexes_offset + 2, 0u);
        put32(ewram + ccfg->new_bs_ptr_offset, 0x020179B4u);
        put32(ewram + ccfg->statuses3_offset + 0u, 0x00080000u);
        put32(ewram + ccfg->statuses3_offset + 4u, 0x00080000u);
        for (uint8_t b = 0; b < 2; b++) {
            uint8_t* m = ewram + ccfg->battle_mons_offset + b * 0x58u;
            put16(m + 0x00, b == 0 ? 6u : 9u);
            put16(m + 0x02, 110u); put16(m + 0x04, 90u); put16(m + 0x06, 100u);
            put16(m + 0x08, 120u); put16(m + 0x0A, 95u);
            put16(m + 0x0C, 53u); put16(m + 0x0E, 163u);
            m[0x18] = 20u;
            for (size_t s = 0x19; s < 0x20; s++) m[s] = 6u;
            m[0x20] = b == 0 ? 66u : 67u;
            m[0x21] = b == 0 ? 10u : 11u;
            m[0x22] = b == 0 ? 2u  : 11u;
            put16(m + 0x28, 150u); m[0x2A] = 50u; put16(m + 0x2C, 150u); put16(m + 0x2E, 176u);
            put32(m + 0x48, 0x11110000u + b); put32(m + 0x54, 0x22220000u + b);
            uint8_t* party = ewram + (b == 0 ? ccfg->player_party_offset : ccfg->enemy_party_offset);
            put32(party + 0x00, 0x11110000u + b); put32(party + 0x04, 0x22220000u + b);
        }
        unbound_load();
        mem = memory_fixture_ewram(&fixture);
        CHECK(mem != NULL);
        CHECK(pokemon_read_live_battler_state_gba(memory_fixture_read, &fixture, mem, sizeof(ewram),
                                                  ccfg, LIVE_BATTLER_ROLE_PLAYER, &p_snap) &&
              p_snap.status == LIVE_BATTLER_OBSERVED && p_snap.species == 6u &&
              p_snap.ability == 66u && p_snap.item == 176u && p_snap.moves[0] == 53u &&
              p_snap.statuses3 == 0x00080000u &&
              p_snap.field_state_observed && p_snap.type_encoding == LIVE_BATTLER_TYPES_CFRU);
        CHECK(pokemon_read_live_battler_state_gba(memory_fixture_read, &fixture, mem, sizeof(ewram),
                                                  ccfg, LIVE_BATTLER_ROLE_OPPONENT, &e_snap) &&
              e_snap.status == LIVE_BATTLER_OBSERVED && e_snap.species == 9u && e_snap.ability == 67u);
        put32(ewram + ccfg->battle_type_flags_offset, cfru_live_cases[c].refused_flags);
        unbound_load();
        mem = memory_fixture_ewram(&fixture);
        CHECK(!pokemon_read_live_battler_state_gba(memory_fixture_read, &fixture, mem, sizeof(ewram),
                                                   ccfg, LIVE_BATTLER_ROLE_PLAYER, &p_snap) &&
              p_snap.status == LIVE_BATTLER_UNAVAILABLE);
        put32(ewram + ccfg->battle_type_flags_offset, cfru_live_cases[c].flags);
        iwram[(ccfg->main_struct_gba_address - 0x03000000u) + ccfg->main_in_battle_byte_offset] = 0u;
        unbound_load();
        mem = memory_fixture_ewram(&fixture);
        CHECK(!pokemon_read_live_battler_state_gba(memory_fixture_read, &fixture, mem, sizeof(ewram),
                                                   ccfg, LIVE_BATTLER_ROLE_PLAYER, &p_snap) &&
              p_snap.status == LIVE_BATTLER_UNAVAILABLE);
    }

    /* 2. Expansion Trio (Emerald Imperium 0x60) active Wild + Trainer Singles + Doubles AMBIGUOUS */
    memset(ewram, 0, sizeof(ewram));
    memset(iwram, 0, sizeof(iwram));
    iwram[(exp->main_struct_gba_address - 0x03000000u) + exp->main_in_battle_byte_offset] =
        (uint8_t)(1u << exp->main_in_battle_bit);
    ewram[exp->battlers_count_offset] = 2u;
    put32(ewram + exp->battle_type_flags_offset, 0x04u);
    /* Non-zero gMoveResultFlags/gHitMarker at legacy 0x580/0x584 must NOT pollute weather/field. */
    put16(ewram + 0x580u, 0x0029u);
    put32(ewram + 0x584u, 0x00000080u);
    put16(ewram + exp->battle_weather_offset, 0x0010u); /* B_WEATHER_SANDSTORM_TEMPORARY */
    put32(ewram + exp->field_statuses_offset, 0x00000000u);
    ewram[exp->battler_positions_offset + 0] = 0u;
    ewram[exp->battler_positions_offset + 1] = 1u;
    put16(ewram + exp->battler_party_indexes_offset + 0, 0u);
    put16(ewram + exp->battler_party_indexes_offset + 2, 0u);
    for (uint8_t b = 0; b < 2; b++) {
        uint8_t* m = ewram + exp->battle_mons_offset + b * 0x60u;
        put16(m + 0x00, b == 0 ? 4u : 7u);
        put16(m + 0x02, 60u); put16(m + 0x04, 55u); put16(m + 0x06, 65u);
        put16(m + 0x08, 70u); put16(m + 0x0A, 58u);
        put16(m + 0x0C, 53u); put16(m + 0x0E, 163u);
        for (size_t s = 0x18; s < 0x20; s++) m[s] = 6u;
        put16(m + 0x20, b == 0 ? 66u : 67u);
        m[0x22] = b == 0 ? 11u : 12u; m[0x23] = m[0x22]; m[0x24] = 10u;
        put16(m + 0x2A, 80u); m[0x2C] = 25u; put16(m + 0x2E, 80u); put16(m + 0x30, 0u);
        put32(m + 0x4C, 0x33330000u + b); put32(m + 0x58, 0x44440000u + b);
        uint8_t* party = ewram + (b == 0 ? exp->player_party_offset : exp->enemy_party_offset);
        put32(party + 0x00, 0x33330000u + b); put32(party + 0x04, 0x44440000u + b);
    }
    unbound_load();
    mem = memory_fixture_ewram(&fixture);
    CHECK(pokemon_read_live_battler_state_gba(memory_fixture_read, &fixture, mem, sizeof(ewram),
                                              exp, LIVE_BATTLER_ROLE_PLAYER, &p_snap) &&
          p_snap.status == LIVE_BATTLER_OBSERVED && p_snap.species == 4u &&
          p_snap.moves[0] == 53u && p_snap.field_state_observed &&
          p_snap.battle_weather == 0x0010u && p_snap.field_statuses == 0u &&
          p_snap.type_encoding == LIVE_BATTLER_TYPES_EXPANSION_1BASED);
    put32(ewram + exp->battle_type_flags_offset, 0x08u); /* 2-boot-verified Trainer Single (0x08) */
    unbound_load();
    mem = memory_fixture_ewram(&fixture);
    CHECK(pokemon_read_live_battler_state_gba(memory_fixture_read, &fixture, mem, sizeof(ewram),
                                              exp, LIVE_BATTLER_ROLE_PLAYER, &p_snap) &&
          p_snap.status == LIVE_BATTLER_OBSERVED && p_snap.battle_weather == 0x0010u);
    put32(ewram + exp->battle_type_flags_offset, 0x0Cu); /* 2-boot-verified Trainer Single (0x0C) */
    unbound_load();
    mem = memory_fixture_ewram(&fixture);
    CHECK(pokemon_read_live_battler_state_gba(memory_fixture_read, &fixture, mem, sizeof(ewram),
                                              exp, LIVE_BATTLER_ROLE_PLAYER, &p_snap) &&
          p_snap.status == LIVE_BATTLER_OBSERVED && p_snap.battle_weather == 0x0010u);
    /* Link (0x0E), Two-Opponents (0x800C), and In-Game Partner (0x0040000C = 1<<22) fail closed as AMBIGUOUS at 2 battlers. */
    const uint32_t exp_disallowed[3] = { 0x0Eu, 0x800Cu, 0x0040000Cu };
    for (size_t f = 0; f < 3; f++) {
        put32(ewram + exp->battle_type_flags_offset, exp_disallowed[f]);
        unbound_load();
        mem = memory_fixture_ewram(&fixture);
        CHECK(!pokemon_read_live_battler_state_gba(memory_fixture_read, &fixture, mem, sizeof(ewram),
                                                   exp, LIVE_BATTLER_ROLE_PLAYER, &p_snap) &&
              p_snap.status == LIVE_BATTLER_AMBIGUOUS);
    }
    ewram[exp->battlers_count_offset] = 4u;
    put32(ewram + exp->battle_type_flags_offset, 0x09u);
    ewram[exp->battler_positions_offset + 2] = 2u;
    ewram[exp->battler_positions_offset + 3] = 3u;
    put16(ewram + exp->battler_party_indexes_offset + 4, 1u);
    put16(ewram + exp->battler_party_indexes_offset + 6, 1u);
    unbound_load();
    mem = memory_fixture_ewram(&fixture);
    CHECK(!pokemon_read_live_battler_state_gba(memory_fixture_read, &fixture, mem, sizeof(ewram),
                                               exp, LIVE_BATTLER_ROLE_PLAYER, &p_snap) &&
          p_snap.status == LIVE_BATTLER_AMBIGUOUS && p_snap.battlers_count == 4u);

    /* 3. Vanilla Gen III (Emerald WILD_SINGLE & Ruby IWRAM party) active Singles + teardown */
    const GameMemoryConfig* em = pokemon_get_game_config(GAME_EMERALD);
    const GameMemoryConfig* rb = pokemon_get_game_config(GAME_RUBY);
    CHECK(em != NULL && rb != NULL);
    memset(ewram, 0, sizeof(ewram));
    memset(iwram, 0, sizeof(iwram));
    iwram[(em->main_struct_gba_address - 0x03000000u) + em->main_in_battle_byte_offset] =
        (uint8_t)(1u << em->main_in_battle_bit);
    ewram[em->battlers_count_offset] = 2u;
    put32(ewram + em->battle_type_flags_offset, 0x14u);
    put16(ewram + em->battle_weather_offset, 0x0020u);
    put16(ewram + em->side_statuses_offset + 2u, 0x0001u);
    ewram[em->battler_positions_offset + 0] = 0u;
    ewram[em->battler_positions_offset + 1] = 1u;
    put16(ewram + em->battler_party_indexes_offset + 0, 0u);
    put16(ewram + em->battler_party_indexes_offset + 2, 0u);
    for (uint8_t b = 0; b < 2; b++) {
        uint8_t* m = ewram + em->battle_mons_offset + b * 0x58u;
        put16(m + 0x00, b == 0 ? 280u : 288u);
        put16(m + 0x02, 60u); put16(m + 0x04, 55u); put16(m + 0x06, 65u);
        put16(m + 0x08, 70u); put16(m + 0x0A, 58u);
        put16(m + 0x0C, 53u); put16(m + 0x0E, 163u);
        for (size_t s = 0x18; s < 0x20; s++) m[s] = 6u;
        m[0x20] = b == 0 ? 66u : 53u;
        m[0x21] = b == 0 ? 10u : 0u; m[0x22] = m[0x21];
        put16(m + 0x28, 80u); m[0x2A] = 25u; put16(m + 0x2C, 80u); put16(m + 0x2E, 0u);
        put32(m + 0x48, 0x77770000u + b); put32(m + 0x54, 0x88880000u + b);
        uint8_t* party = ewram + (b == 0 ? em->player_party_offset : em->enemy_party_offset);
        put32(party + 0x00, 0x77770000u + b); put32(party + 0x04, 0x88880000u + b);
    }
    unbound_load();
    mem = memory_fixture_ewram(&fixture);
    CHECK(pokemon_read_live_battler_state_gba(memory_fixture_read, &fixture, mem, sizeof(ewram),
                                              em, LIVE_BATTLER_ROLE_PLAYER, &p_snap) &&
          p_snap.status == LIVE_BATTLER_OBSERVED && p_snap.species == 280u &&
          p_snap.type_encoding == LIVE_BATTLER_TYPES_VANILLA_GEN3 &&
          p_snap.types[2] == 0xFFu && p_snap.battle_weather == 0x0020u &&
          p_snap.field_state_observed);
    CHECK(pokemon_read_live_battler_state_gba(memory_fixture_read, &fixture, mem, sizeof(ewram),
                                              em, LIVE_BATTLER_ROLE_OPPONENT, &e_snap) &&
          e_snap.status == LIVE_BATTLER_OBSERVED && e_snap.species == 288u &&
          e_snap.side_status == 0x0001u);

    /* Ruby IWRAM parties */
    memset(ewram, 0, sizeof(ewram));
    memset(iwram, 0, sizeof(iwram));
    iwram[(rb->main_struct_gba_address - 0x03000000u) + rb->main_in_battle_byte_offset] =
        (uint8_t)(1u << rb->main_in_battle_bit);
    ewram[rb->battlers_count_offset] = 2u;
    put32(ewram + rb->battle_type_flags_offset, 0x14u);
    ewram[rb->battler_positions_offset + 0] = 0u;
    ewram[rb->battler_positions_offset + 1] = 1u;
    put16(ewram + rb->battler_party_indexes_offset + 0, 0u);
    put16(ewram + rb->battler_party_indexes_offset + 2, 0u);
    for (uint8_t b = 0; b < 2; b++) {
        uint8_t* m = ewram + rb->battle_mons_offset + b * 0x58u;
        put16(m + 0x00, b == 0 ? 283u : 286u);
        put16(m + 0x02, 40u); put16(m + 0x04, 40u); put16(m + 0x06, 40u);
        put16(m + 0x08, 40u); put16(m + 0x0A, 40u);
        put16(m + 0x0C, 33u);
        for (size_t s = 0x18; s < 0x20; s++) m[s] = 6u;
        m[0x20] = b == 0 ? 67u : 50u;
        m[0x21] = b == 0 ? 11u : 17u; m[0x22] = m[0x21];
        put16(m + 0x28, 20u); m[0x2A] = 5u; put16(m + 0x2C, 20u);
        put32(m + 0x48, 0x99990000u + b); put32(m + 0x54, 0xAAAA0000u + b);
        uint32_t gba_addr = (b == 0 ? rb->player_party_gba_address : rb->enemy_party_gba_address);
        uint8_t* party = iwram + (gba_addr - 0x03000000u);
        put32(party + 0x00, 0x99990000u + b); put32(party + 0x04, 0xAAAA0000u + b);
    }
    unbound_load();
    mem = memory_fixture_ewram(&fixture);
    CHECK(pokemon_read_live_battler_state_gba(memory_fixture_read, &fixture, mem, sizeof(ewram),
                                              rb, LIVE_BATTLER_ROLE_PLAYER, &p_snap) &&
          p_snap.status == LIVE_BATTLER_OBSERVED && p_snap.species == 283u);
    CHECK(pokemon_read_live_battler_state_gba(memory_fixture_read, &fixture, mem, sizeof(ewram),
                                              rb, LIVE_BATTLER_ROLE_OPPONENT, &e_snap) &&
          e_snap.status == LIVE_BATTLER_OBSERVED && e_snap.species == 286u);

    /* 4. H&S and Ghost Grey fail closed as UNAVAILABLE */
    CHECK(!pokemon_read_live_battler_state_gba(memory_fixture_read, &fixture, mem, sizeof(ewram),
                                               pokemon_get_game_config(GAME_HEART_AND_SOUL),
                                               LIVE_BATTLER_ROLE_PLAYER, &p_snap) &&
          p_snap.status == LIVE_BATTLER_UNAVAILABLE);
    CHECK(!pokemon_read_live_battler_state_gba(memory_fixture_read, &fixture, mem, sizeof(ewram),
                                               pokemon_get_game_config(GAME_GHOST_GREY),
                                               LIVE_BATTLER_ROLE_PLAYER, &p_snap) &&
          p_snap.status == LIVE_BATTLER_UNAVAILABLE);
    checks++;
}

/* Every gBattlerControllerFuncs / gBattleMainFunc state the touch controller acts on, for all seven
 * vanilla and in-place Gen III layouts plus Heart & Soul, driven from each layout's own pointers. */
static void test_battle_ui_transitions_all_touch_layouts(void) {
    static const GbaGameId games[] = {
        GAME_FIRERED, GAME_LEAFGREEN, GAME_EMERALD, GAME_RUBY, GAME_SAPPHIRE,
        GAME_EMERALD_LEGACY, GAME_EMERALD_KAIZO, GAME_HEART_AND_SOUL,
    };
    for (unsigned g = 0; g < sizeof(games) / sizeof(games[0]); g++) {
        const GameMemoryConfig* cfg = pokemon_get_game_config(games[g]);
        CHECK(cfg != NULL && cfg->battler_controller_funcs_gba_address != 0);
        FireRedRomReadCtx rom = {&fixture, true, 0u};
        const uint32_t main_func = cfg->battle_main_func_gba_address - DUALDEX_GBA_IWRAM_BASE;
        const uint32_t controller = cfg->battler_controller_funcs_gba_address - DUALDEX_GBA_IWRAM_BASE;

        /* Trainer single, player at battler 0. */
        memset(ewram, 0, sizeof(ewram));
        memset(iwram, 0, sizeof(iwram));
        iwram[(cfg->main_struct_gba_address - DUALDEX_GBA_IWRAM_BASE) + cfg->main_in_battle_byte_offset] =
            (uint8_t)(1u << cfg->main_in_battle_bit);
        put32(ewram + cfg->battle_type_flags_offset, 1u << 3);
        ewram[cfg->battlers_count_offset] = 2;
        for (uint8_t b = 0; b < 4; b++) {
            ewram[cfg->battler_positions_offset + b] = b;
            put16(ewram + cfg->battle_mons_offset + b * cfg->battle_mons_size, 25);
        }
        ewram[cfg->action_selection_cursor_gba_address - DUALDEX_GBA_EWRAM_BASE] = 2;
        ewram[cfg->move_selection_cursor_gba_address - DUALDEX_GBA_EWRAM_BASE] = 1;

        const struct { uint32_t main, handler, state; } steps[] = {
            {cfg->action_selection_func_ptr, cfg->handle_input_choose_action_func_ptr, 1}, /* command menu */
            {cfg->action_selection_func_ptr, 0x08000101u, 4},                              /* menu opening */
            {cfg->action_selection_func_ptr, cfg->handle_input_choose_move_func_ptr, 2},   /* move menu */
            {cfg->action_selection_func_ptr, cfg->controller_wait_for_string_func_ptr, 8}, /* refusal text */
            {cfg->run_turn_actions_func_ptr, cfg->handle_input_choose_move_func_ptr, 7},   /* turn running */
            {0x08000101u, cfg->handle_input_choose_action_func_ptr, 5},                    /* unproven phase */
            {cfg->action_selection_func_ptr, cfg->handle_input_choose_action_func_ptr, 1}, /* next turn */
        };
        for (unsigned i = 0; i < sizeof(steps) / sizeof(steps[0]); i++) {
            CHECK(steps[i].main != 0 && steps[i].handler != 0);
            put32(iwram + main_func, steps[i].main);
            put32(iwram + controller, steps[i].handler);
            write_pair();
            CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);
            const uint32_t ui = pokemon_read_battle_ui_gba(firered_rom_fixture_read, &rom,
                memory_fixture_ewram(&fixture), sizeof(ewram), cfg);
            CHECK((ui & 15u) == steps[i].state);
            if (steps[i].state != 5) CHECK(((ui >> 16) & 7u) == 1u);
            if (steps[i].state == 1 || steps[i].state == 2) {
                CHECK(((ui >> 8) & 7u) == 3u && ((ui >> 12) & 7u) == 2u);
            }
        }

        /* Doubles never reports a menu, even at the command menu and with the partner absent. */
        put32(ewram + cfg->battle_type_flags_offset, (1u << 3) | 1u);
        ewram[cfg->battlers_count_offset] = 4;
        for (unsigned absent = 0; absent < 2; absent++) {
            ewram[cfg->absent_battler_flags_offset] = (uint8_t)(absent << 2);
            write_pair();
            CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);
            CHECK(pokemon_read_battle_ui_gba(firered_rom_fixture_read, &rom,
                memory_fixture_ewram(&fixture), sizeof(ewram), cfg) == (5u | (2u << 16)));
        }
        checks++;
    }
}

int main(int argc, char** argv) {
    if (argc == 5 && strcmp(argv[1], "--replay") == 0) {
        GbaGameId game = strcmp(argv[2], "firered") == 0 ? GAME_FIRERED :
                         strcmp(argv[2], "emerald") == 0 ? GAME_EMERALD :
                         strcmp(argv[2], "hns205") == 0 ? GAME_HEART_AND_SOUL : GAME_UNKNOWN;
        MemoryFixtureRegion input[] = {{DUALDEX_GBA_EWRAM_BASE, argv[3]},
                                       {DUALDEX_GBA_IWRAM_BASE, argv[4]}};
        MemoryFixtureResult result = memory_fixture_load(&fixture, input, 2);
        MemoryReplay out;
        if (result != FIXTURE_OK || !memory_fixture_replay(&fixture, game, &out)) {
            fprintf(stderr, "Replay rejected: loader=%d (0=OK, 1=region, 2=I/O, 3=length), layout=%d\n",
                    result, game);
            return 1;
        }
        printf("player=%u enemy=%u location_valid=%d lifecycle=%d\n",
               out.player.count, out.enemy.count, out.location.is_valid, out.battle.lifecycle);
        return 0;
    }
    if (argc != 1) {
        fprintf(stderr, "usage: %s [--replay firered|emerald|hns205 ewram.bin iwram.bin]\n", argv[0]);
        return 2;
    }
    CHECK(mkdtemp(directory));
    CHECK(snprintf(ewram_path, sizeof(ewram_path), "%s/ewram.bin", directory) > 0);
    CHECK(snprintf(iwram_path, sizeof(iwram_path), "%s/iwram.bin", directory) > 0);
    CHECK(atexit(cleanup) == 0);
    regions[0] = (MemoryFixtureRegion){DUALDEX_GBA_EWRAM_BASE, ewram_path};
    regions[1] = (MemoryFixtureRegion){DUALDEX_GBA_IWRAM_BASE, iwram_path};
    test_replay(); test_bad_content(); test_pointers(); test_loading(); test_unsupported(); test_pc_box_replay(); test_vanilla_battle_ui_and_lifecycle(); test_battle_ui_transitions_all_touch_layouts(); test_wave2_vanilla_inplace_replay(); test_wave2_expansion_replay(); test_unbound_battle_and_location_fixtures(); test_wave2_cfru_pack_fixtures(); test_cfru_live_battle_fixtures(); test_cfru_25box_pc_box_replay(); test_hns_pc_box_replay(); test_rowe_live_battle_ui_and_pc_box_fixtures(); test_live_battler_snapshot_replay();
    printf("Memory fixture replay: %u replay/rejection cases passed (all synthetic, ROM-free).\n", checks);
    return 0;
}
