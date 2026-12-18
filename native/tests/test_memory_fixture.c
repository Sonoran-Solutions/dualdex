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
        put32(iwram + 0x41D8, 0x020124A8u + 88);
        location(0x124A8 + 88, true);
        iwram[0x6011] = 2; /* gMain.inBattle, bit 1. */
        ewram[0xB0] = 2; /* Wild single; outcome/type flags are zero. */
        ewram[0x238] = 0; ewram[0x239] = 1;
        /* Both battlers map to party slot 0; live HP differs from party HP. */
        put16(ewram + 0x420, 1001); put16(ewram + 0x420 + 0x2A, 31);
        put16(ewram + 0x420 + 0x88, 19); put16(ewram + 0x420 + 0x88 + 0x2A, 22);
    } else {
        /* Pin the CURRENT vanilla location fallback, not a verified SaveBlock pointer. */
        location(layouts[layout].party - (layout == 0 ? 0x38 : 0x238), false);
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
        CHECK(p->current_hp == (l == 2 ? 31 : 40));
        CHECK(out.location.is_valid && out.location.map_group == 3 && out.location.map_num == 7);
        CHECK(out.location.x == 100 && out.location.y == 200 && out.location.local_x == 12);
        if (l == 2) {
            CHECK(out.battle.lifecycle == BATTLE_LIFECYCLE_ACTIVE);
            CHECK(out.battle.kind == BATTLE_KIND_WILD_SINGLE);
            CHECK(out.player.active_battler_known && out.player.active_battler_slot == 0);
            CHECK(out.enemy.count == 1 && out.enemy.members[0].current_hp == 22);
            CHECK(out.enemy.active_battler_index == 1);
        } else {
            CHECK(out.battle.lifecycle == BATTLE_LIFECYCLE_UNKNOWN);
            CHECK(!out.player.active_battler_known && out.enemy.count == 0);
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
        memset(ewram + 0x124A8, 0, 256);
        location(0x124A8 + shifts[i], true);
        put32(iwram + 0x41D8, 0x020124A8u + shifts[i]);
        CHECK(replay(2).location.x == 100);
    }
    const uint32_t invalid[] = {
        0, 0x08000000, 0x030041D8, 0xFFFFFFFF, 0x02000000,
        0x020124A4, 0x020124A9, 0x020124AA, 0x02012528, 0x0203FFFC, 0x02040000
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
        {GAME_EMERALD, 0x5D94, 0x29808}
    };
    for (size_t i = 0; i < sizeof(pcs) / sizeof(pcs[0]); i++) {
        synthetic((unsigned)i);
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
    /* Synthetic test-only lifecycle offsets placed in unused EWRAM/IWRAM scratch space so
     * config-driven lifecycle, Singles/Doubles occupancy, and teardown can be exercised without
     * asserting unverified retail offsets in gamedata/gen3/. */
    enum {
        SYNTH_MAIN_ADDR = 0x03005800u,
        SYNTH_IN_BATTLE_OFF = 0x439u,
        SYNTH_IN_BATTLE_BIT = 1u,
        SYNTH_TYPE_FLAGS = 0x18000u,
        SYNTH_BATTLERS_COUNT = 0x18004u,
        SYNTH_OUTCOME = 0x18005u,
        SYNTH_PARTY_INDEXES = 0x18010u,
        SYNTH_POSITIONS = 0x18020u,
        SYNTH_ABSENT_FLAGS = 0x18024u
    };

    for (unsigned l = 0; l < 2; l++) {
        const GbaGameId game = layouts[l].game;
        const GameMemoryConfig* prod_cfg = pokemon_get_game_config(game);
        CHECK(prod_cfg != NULL);

        /* 1. Production config stays fail-closed for lifecycle, enemy party, and UI cursors.
         * Note: FireRed's legacy unproven battle_mons_offset (0x23F90) overlaps gPlayerPartyCount
         * (0x24029) / gEnemyParty (0x2402C) at battler >= 1, so only battler 0 is staged here. */
        vanilla_setup_two_mon_sides(l);
        const uint8_t boosted[8] = {6, 8, 5, 6, 7, 6, 6, 6};
        vanilla_write_battle_mon(ewram + prod_cfg->battle_mons_offset, 25, 33, boosted);
        write_pair();
        CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);
        pokemon_reader_reset();

        BattleStateRaw raw_battle;
        CHECK(pokemon_read_battle_lifecycle(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), prod_cfg, &raw_battle) ==
              BATTLE_LIFECYCLE_UNKNOWN);
        CHECK(raw_battle.kind == BATTLE_KIND_UNKNOWN);

        PartySnapshot player_snap, enemy_snap;
        CHECK(pokemon_read_player_party_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), prod_cfg, &player_snap) == 2);
        CHECK(!player_snap.active_battler_known && player_snap.active_battler_slot == -1);
        CHECK(pokemon_read_enemy_party_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), prod_cfg, &enemy_snap) == 0);

        ActiveEnemyInfo enemy_info;
        CHECK(pokemon_resolve_active_enemy(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), prod_cfg,
              &enemy_snap, &enemy_info) == ACTIVE_ENEMY_UNKNOWN);
        CHECK(enemy_info.party_slot == -1 && enemy_info.battler_index == -1);

        /* Battle UI stays UNKNOWN (5) with zero battler/cursor/playerCount bits while species != 0,
         * even when fainted (HP=0), and drops to 0 when gBattleMons[0].species == 0 or >= 2000. */
        CHECK(pokemon_read_battle_presence_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), prod_cfg) == 1);
        CHECK(pokemon_read_battle_ui_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), prod_cfg) == 5u);
        CHECK(pokemon_read_battle_ui_state(memory_fixture_ewram(&fixture), sizeof(ewram), prod_cfg) == 5u);

        int8_t stages[7] = {0};
        CHECK(pokemon_read_battle_stat_stages_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), prod_cfg, 0, stages));
        CHECK(stages[0] == 2 && stages[1] == -1 && stages[2] == 0 && stages[3] == 1);

        put16(ewram + prod_cfg->battle_mons_offset + prod_cfg->battle_mons_hp_offset, 0);
        write_pair();
        CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);
        CHECK(pokemon_read_battle_ui_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), prod_cfg) == 5u);

        put16(ewram + prod_cfg->battle_mons_offset, 0);
        write_pair();
        CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);
        CHECK(pokemon_read_battle_presence_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), prod_cfg) == 0);
        CHECK(pokemon_read_battle_ui_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), prod_cfg) == 0u);
        CHECK(!pokemon_read_battle_stat_stages_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), prod_cfg, 0, stages));
        checks++;

        /* 2. Synthetic config-driven Singles wild & trainer active battle. */
        GameMemoryConfig synth_cfg = *prod_cfg;
        synth_cfg.battle_mons_offset = (game == GAME_FIRERED) ? 0x23BE4u : 0x24084u;
        synth_cfg.main_struct_gba_address = SYNTH_MAIN_ADDR;
        synth_cfg.main_in_battle_byte_offset = SYNTH_IN_BATTLE_OFF;
        synth_cfg.main_in_battle_bit = SYNTH_IN_BATTLE_BIT;
        synth_cfg.battle_type_flags_offset = SYNTH_TYPE_FLAGS;
        synth_cfg.battlers_count_offset = SYNTH_BATTLERS_COUNT;
        synth_cfg.battle_outcome_offset = SYNTH_OUTCOME;
        synth_cfg.battler_party_indexes_offset = SYNTH_PARTY_INDEXES;
        synth_cfg.battler_positions_offset = SYNTH_POSITIONS;
        synth_cfg.absent_battler_flags_offset = SYNTH_ABSENT_FLAGS;

        vanilla_setup_two_mon_sides(l);
        iwram[(SYNTH_MAIN_ADDR - DUALDEX_GBA_IWRAM_BASE) + SYNTH_IN_BATTLE_OFF] = 1u << SYNTH_IN_BATTLE_BIT;
        put32(ewram + SYNTH_TYPE_FLAGS, 0u); /* Wild single */
        ewram[SYNTH_BATTLERS_COUNT] = 2;
        ewram[SYNTH_OUTCOME] = 0;
        ewram[SYNTH_POSITIONS] = 0;
        ewram[SYNTH_POSITIONS + 1] = 1;
        put16(ewram + SYNTH_PARTY_INDEXES, 1);     /* Player switched to slot 1 */
        put16(ewram + SYNTH_PARTY_INDEXES + 2, 0); /* Opponent slot 0 */
        ewram[SYNTH_ABSENT_FLAGS] = 0;
        vanilla_write_battle_mon(ewram + synth_cfg.battle_mons_offset, 1, 29, NULL);
        vanilla_write_battle_mon(ewram + synth_cfg.battle_mons_offset + 88, 19, 17, NULL);
        write_pair();
        CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);
        pokemon_reader_reset();

        CHECK(pokemon_read_battle_lifecycle(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), &synth_cfg, &raw_battle) ==
              BATTLE_LIFECYCLE_ACTIVE);
        CHECK(raw_battle.kind == BATTLE_KIND_WILD_SINGLE);
        CHECK(pokemon_read_battle_presence_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), &synth_cfg) == 1);
        CHECK(pokemon_read_player_party_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), &synth_cfg, &player_snap) == 2);
        CHECK(player_snap.active_battler_known && player_snap.active_battler_slot == 1);
        CHECK(player_snap.active_battler_index == 0);
        CHECK(player_snap.members[1].current_hp == 29 && player_snap.members[0].current_hp == 40);
        CHECK(pokemon_resolve_active_enemy(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), &synth_cfg,
              &enemy_snap, &enemy_info) == ACTIVE_ENEMY_SLOT);
        CHECK(enemy_snap.count == 2 && enemy_snap.members[0].current_hp == 17);
        CHECK(enemy_info.party_slot == 0 && enemy_info.battler_index == 1 && enemy_info.opponent_battlers == 1);
        /* Even with lifecycle declared, vanilla battle UI reader keeps cursor/topology bits zero. */
        CHECK(pokemon_read_battle_ui_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), &synth_cfg) == 5u);

        put32(ewram + SYNTH_TYPE_FLAGS, 1u << 3); /* Trainer single */
        write_pair();
        CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);
        CHECK(pokemon_read_battle_lifecycle(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), &synth_cfg, &raw_battle) ==
              BATTLE_LIFECYCLE_ACTIVE);
        CHECK(raw_battle.kind == BATTLE_KIND_TRAINER_SINGLE);
        checks++;

        /* 3. Doubles occupancy (4 battlers) + partial opponent absence. */
        put32(ewram + SYNTH_TYPE_FLAGS, 1u << 0); /* BATTLE_TYPE_DOUBLE */
        ewram[SYNTH_BATTLERS_COUNT] = 4;
        ewram[SYNTH_POSITIONS] = 0;
        ewram[SYNTH_POSITIONS + 1] = 1;
        ewram[SYNTH_POSITIONS + 2] = 2;
        ewram[SYNTH_POSITIONS + 3] = 3;
        put16(ewram + SYNTH_PARTY_INDEXES, 0);
        put16(ewram + SYNTH_PARTY_INDEXES + 2, 0);
        put16(ewram + SYNTH_PARTY_INDEXES + 4, 1);
        put16(ewram + SYNTH_PARTY_INDEXES + 6, 1);
        vanilla_write_battle_mon(ewram + synth_cfg.battle_mons_offset, 25, 35, NULL);
        vanilla_write_battle_mon(ewram + synth_cfg.battle_mons_offset + 88, 19, 25, NULL);
        vanilla_write_battle_mon(ewram + synth_cfg.battle_mons_offset + 176, 1, 31, NULL);
        vanilla_write_battle_mon(ewram + synth_cfg.battle_mons_offset + 264, 16, 21, NULL);
        write_pair();
        CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);

        CHECK(pokemon_read_battle_lifecycle(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), &synth_cfg, &raw_battle) ==
              BATTLE_LIFECYCLE_ACTIVE);
        CHECK(raw_battle.kind == BATTLE_KIND_DOUBLES);
        CHECK(pokemon_read_player_party_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), &synth_cfg, &player_snap) == 2);
        CHECK(!player_snap.active_battler_known && player_snap.active_battler_slot == -1);
        CHECK(pokemon_resolve_active_enemy(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), &synth_cfg,
              &enemy_snap, &enemy_info) == ACTIVE_ENEMY_AMBIGUOUS);
        CHECK(enemy_info.opponent_battlers == 2 && enemy_info.party_slot == -1);

        ewram[SYNTH_ABSENT_FLAGS] = 1u << 3; /* OpponentRight absent */
        write_pair();
        CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);
        CHECK(pokemon_resolve_active_enemy(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), &synth_cfg,
              &enemy_snap, &enemy_info) == ACTIVE_ENEMY_SLOT);
        CHECK(enemy_info.opponent_battlers == 1 && enemy_info.battler_index == 1 && enemy_info.party_slot == 0);
        checks++;

        /* 4. Teardown: outcome set -> ENDING; gMain.inBattle cleared with stale RAM -> INACTIVE. */
        ewram[SYNTH_OUTCOME] = 1;
        write_pair();
        CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);
        CHECK(pokemon_read_battle_lifecycle(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), &synth_cfg, &raw_battle) ==
              BATTLE_LIFECYCLE_ENDING);
        CHECK(pokemon_read_battle_presence_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), &synth_cfg) == 2);
        CHECK(pokemon_read_enemy_party_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), &synth_cfg, &enemy_snap) == 0);
        CHECK(pokemon_resolve_active_enemy(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), &synth_cfg,
              &enemy_snap, &enemy_info) == ACTIVE_ENEMY_NONE_ACTIVE);

        iwram[(SYNTH_MAIN_ADDR - DUALDEX_GBA_IWRAM_BASE) + SYNTH_IN_BATTLE_OFF] = 0;
        write_pair();
        CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);
        CHECK(pokemon_read_battle_lifecycle(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), &synth_cfg, &raw_battle) ==
              BATTLE_LIFECYCLE_INACTIVE);
        CHECK(pokemon_read_battle_presence_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), &synth_cfg) == 0);
        CHECK(pokemon_read_enemy_party_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), &synth_cfg, &enemy_snap) == 0);
        CHECK(pokemon_resolve_active_enemy(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), &synth_cfg,
              &enemy_snap, &enemy_info) == ACTIVE_ENEMY_NONE_ACTIVE);
        CHECK(pokemon_read_player_party_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), &synth_cfg, &player_snap) == 2);
        CHECK(!player_snap.active_battler_known && player_snap.active_battler_slot == -1);
        checks++;
    }
}

static void test_wave2_vanilla_inplace_replay(void) {
    /* 1. Ruby V1.1 & Sapphire Rev 2: authoritative IWRAM parties + static EWRAM SaveBlock1. */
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

        memset(ewram, 0, sizeof(ewram));
        memset(iwram, 0, sizeof(iwram));
        iwram[0x4350u] = 1;
        mon(iwram + 0x4360u, 258 /* Mudkip */, false);
        iwram[0x45B8u] = 1;
        mon(iwram + 0x45C0u, 261 /* Poochyena */, false);
        location(0x25734u, false);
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

        /* Enemy party fails closed when no battle lifecycle gate is declared yet. */
        PartySnapshot enemy_snap;
        CHECK(pokemon_read_enemy_party_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), cfg, &enemy_snap) == 0);

        /* Static SaveBlock1 location reads cleanly without a pointer symbol. */
        PlayerLocationRaw loc;
        CHECK(pokemon_read_player_location_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), cfg, &loc));
        CHECK(loc.is_valid && loc.local_x == 12 && loc.local_y == 34 &&
              loc.x == 100 && loc.y == 200 && loc.map_group == 3 && loc.map_num == 7);

        /* With lifecycle symbols enabled on a synthetic Ruby config, IWRAM enemy party reads when ACTIVE. */
        GameMemoryConfig active_rs = *cfg;
        active_rs.main_struct_gba_address = 0x03001000u;
        active_rs.main_in_battle_byte_offset = 0x439u;
        active_rs.main_in_battle_bit = 1u;
        active_rs.battle_type_flags_offset = 0x22000u;
        active_rs.battlers_count_offset = 0x22004u;
        active_rs.battle_outcome_offset = 0x22008u;
        active_rs.battler_positions_offset = 0x22010u;
        active_rs.battler_party_indexes_offset = 0x22018u;
        active_rs.absent_battler_flags_offset = 0x22020u;
        iwram[0x1000u + 0x439u] = 1u << 1;
        ewram[0x22004u] = 2u;
        ewram[0x22010u] = 0u;
        ewram[0x22011u] = 1u;
        write_pair();
        CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);
        CHECK(pokemon_read_enemy_party_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), &active_rs, &enemy_snap) == 1);
        CHECK(enemy_snap.count == 1 && enemy_snap.members[0].species == 261);
        iwram[0x1000u + 0x439u] = 0u;
        write_pair();
        CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);
        CHECK(pokemon_read_enemy_party_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), &active_rs, &enemy_snap) == 0);
        checks++;
    }

    /* 2. LeafGreen V1.1, Emerald Legacy 1.1.4, and Emerald Kaizo: authoritative static EWRAM party, PC off. */
    const struct { GbaGameId game; uint16_t species; } ewram_cases[] = {
        {GAME_LEAFGREEN, 1},
        {GAME_EMERALD_LEGACY, 252},
        {GAME_EMERALD_KAIZO, 255},
    };
    for (size_t i = 0; i < sizeof(ewram_cases) / sizeof(ewram_cases[0]); i++) {
        const GameMemoryConfig* cfg = pokemon_get_game_config(ewram_cases[i].game);
        CHECK(cfg != NULL);
        CHECK(cfg->player_party_policy == PARTY_DISCOVERY_AUTHORITATIVE_STATIC);
        CHECK(cfg->pokemon_storage_ptr_gba_address == 0u);

        memset(ewram, 0, sizeof(ewram));
        memset(iwram, 0, sizeof(iwram));
        ewram[cfg->player_party_count_offset] = 1;
        mon(ewram + cfg->player_party_offset, ewram_cases[i].species, false);
        write_pair();
        CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);
        pokemon_reader_reset();

        PartySnapshot player_snap;
        CHECK(pokemon_read_player_party_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), cfg, &player_snap) == 1);
        CHECK(player_snap.count == 1 && player_snap.members[0].species == ewram_cases[i].species);

        /* Corrupt authoritative slot fails closed all-or-nothing (no EWRAM scan). */
        ewram[cfg->player_party_offset + 28] ^= 0xFFu;
        write_pair();
        CHECK(memory_fixture_load(&fixture, regions, 2) == FIXTURE_OK);
        CHECK(pokemon_read_player_party_gba(memory_fixture_read, &fixture,
              memory_fixture_ewram(&fixture), sizeof(ewram), cfg, &player_snap) == 0);
        checks++;
    }
}

static void test_wave2_expansion_replay(void) {
    /* Literal addresses independent of production config (Phase 0B evidence bundles:
     * tools/rom-evidence/evidence/{emerald-imperium-1_3_1,emerald-seaglass-3_0,pokemon-lazarus-2_0}.json).
     * Every mon byte is synthetic; no ROM, save, or player identity. */
    static const struct {
        GbaGameId game;
        uint32_t party, count, enemy, enemy_count;
    } wave2[] = {
        {GAME_EMERALD_IMPERIUM, 0x375F8, 0x375F5, 0x37850, 0x375F6},
        {GAME_EMERALD_SEAGLASS, 0x19C20, 0x19C1D, 0x19E78, 0x19C1E},
        {GAME_POKEMON_LAZARUS,  0x1B960, 0x1B95D, 0x1BBB8, 0x1B95E}
    };
    for (size_t i = 0; i < sizeof(wave2) / sizeof(wave2[0]); i++) {
        memset(ewram, 0, sizeof(ewram));
        memset(iwram, 0, sizeof(iwram));
        ewram[wave2[i].count] = 1;
        ewram[wave2[i].enemy_count] = 1;
        mon(ewram + wave2[i].party, 1001, true);
        mon(ewram + wave2[i].enemy, 19, true);
        /* Seed legacy vanilla-relative SaveBlock1 bytes to prove PKMN_STORAGE_EXPANSION
         * without verified SaveBlock1 pointers fails closed instead of guessing. */
        location(wave2[i].party - 0x238, false);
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
        /* Unverified battle, enemy, location, and PC surfaces must stay strictly fail-closed. */
        CHECK(out.battle.lifecycle == BATTLE_LIFECYCLE_UNKNOWN);
        CHECK(!out.player.active_battler_known && out.player.active_battler_slot == -1);
        CHECK(out.enemy.count == 0);
        CHECK(!out.location.is_valid);
        PcBoxRawSnapshot pc;
        CHECK(pokemon_read_pc_box_gba(memory_fixture_read, &fixture, wave2[i].game, -1, &pc) == PC_BOX_UNSUPPORTED);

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
    test_replay(); test_bad_content(); test_pointers(); test_loading(); test_unsupported(); test_pc_box_replay(); test_vanilla_battle_ui_and_lifecycle(); test_wave2_vanilla_inplace_replay(); test_wave2_expansion_replay();
    printf("Memory fixture replay: %u replay/rejection cases passed (all synthetic, ROM-free).\n", checks);
    return 0;
}
