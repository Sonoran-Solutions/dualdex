/*
 * Runs the production readers on one EWRAM + IWRAM snapshot and prints what they decoded as JSON.
 *
 *     state_dump_replay <GbaGameId number> <ewram.bin> <iwram.bin>
 *
 * Driven by tools/gamedata/state_dump.py, which compares the output with gamedata/fixtures. It calls
 * the same entry points as JNI, with no profile overrides, and prints null for a section whose reader
 * fails closed.
 */
#include "memory_fixture.h"

#include <stdio.h>
#include <stdlib.h>

static MemoryFixture fixture;
static const char* separator = "";

#define COUNT(names) (sizeof(names) / sizeof((names)[0]))

static const char* name_of(const char* const* names, size_t count, int value) {
    return value >= 0 && (size_t)value < count ? names[value] : "invalid";
}

static void text(const char* value) {
    putchar('"');
    for (; *value; value++) {
        if (*value == '"' || *value == '\\') putchar('\\');
        putchar(*value);
    }
    putchar('"');
}

static void key(const char* name) {
    printf("%s\"%s\": ", separator, name);
    separator = ", ";
}

static void open_object(const char* name) {
    key(name);
    putchar('{');
    separator = "";
}

static void close_object(void) {
    putchar('}');
    separator = ", ";
}

static void number(const char* name, long value) {
    key(name);
    printf("%ld", value);
}

static void boolean(const char* name, bool value) {
    key(name);
    fputs(value ? "true" : "false", stdout);
}

static void string(const char* name, const char* value) {
    key(name);
    text(value);
}

static void nothing(const char* name) {
    key(name);
    fputs("null", stdout);
}

/* `null` when the reader marks the value unknown (-1). */
static void optional(const char* name, int value) {
    if (value < 0) nothing(name);
    else number(name, value);
}

static void numbers(const char* name, const long* values, size_t count) {
    key(name);
    for (size_t i = 0; i < count; i++) printf("%s%ld", i ? ", " : "[", values[i]);
    fputs(count ? "]" : "[]", stdout);
}

#define NUMBERS(name, ...) \
    numbers(name, (const long[]){__VA_ARGS__}, sizeof((const long[]){__VA_ARGS__}) / sizeof(long))

static void pokemon(const ParsedPokemon* mon, bool party) {
    static const char* const SHINY[] = {
        [PKMN_SHINY_UNKNOWN] = "unknown", [PKMN_SHINY_NO] = "no", [PKMN_SHINY_YES] = "yes"};
    if (!mon->is_valid) {
        fputs("null", stdout);
        return;
    }
    putchar('{');
    separator = "";
    number("pid", mon->pid);
    number("tid", mon->tid);
    number("sid", mon->sid);
    string("nickname", mon->nickname);
    string("otName", mon->ot_name);
    number("species", mon->species);
    number("heldItem", mon->held_item);
    number("experience", mon->experience);
    number("friendship", mon->friendship);
    boolean("isEgg", mon->is_egg);
    string("nature", mon->nature_name);
    if (mon->hidden_nature < 25) string("effectiveNature", pokemon_get_nature_name(mon->hidden_nature));
    else nothing("effectiveNature");
    optional("abilitySlot", mon->ability_slot_known ? mon->ability_slot : -1);
    boolean("gigantamaxFactor", mon->gigantamax_factor);
    string("shiny", name_of(SHINY, COUNT(SHINY), mon->shiny_state));
    NUMBERS("moves", mon->moves[0], mon->moves[1], mon->moves[2], mon->moves[3]);
    NUMBERS("pp", mon->pp[0], mon->pp[1], mon->pp[2], mon->pp[3]);
    NUMBERS("ppBonuses", mon->pp_bonuses[0], mon->pp_bonuses[1], mon->pp_bonuses[2], mon->pp_bonuses[3]);
    NUMBERS("ivs", mon->hp_iv, mon->attack_iv, mon->defense_iv, mon->speed_iv, mon->sp_attack_iv, mon->sp_defense_iv);
    NUMBERS("evs", mon->hp_ev, mon->attack_ev, mon->defense_ev, mon->speed_ev, mon->sp_attack_ev, mon->sp_defense_ev);
    if (party) {
        number("level", mon->level);
        number("status", mon->status_condition);
        number("hp", mon->current_hp);
        number("maxHp", mon->max_hp);
        NUMBERS("stats", mon->attack, mon->defense, mon->speed, mon->sp_attack, mon->sp_defense);
    }
    close_object();
}

static void party(const char* name, const PartySnapshot* snapshot) {
    key(name);
    putchar('[');
    for (int i = 0; i < snapshot->count; i++) {
        if (i) fputs(", ", stdout);
        pokemon(&snapshot->members[i], true);
    }
    putchar(']');
    separator = ", ";
}

static void battle(const GameMemoryConfig* config, const uint8_t* ewram, PartySnapshot* enemy, ActiveEnemyInfo* active) {
    static const char* const LIFECYCLE[] = {
        [BATTLE_LIFECYCLE_UNKNOWN] = "unknown", [BATTLE_LIFECYCLE_INACTIVE] = "inactive",
        [BATTLE_LIFECYCLE_INITIALIZING] = "initializing", [BATTLE_LIFECYCLE_ACTIVE] = "active",
        [BATTLE_LIFECYCLE_ENDING] = "ending"};
    static const char* const KIND[] = {
        [BATTLE_KIND_NONE] = "none", [BATTLE_KIND_WILD_SINGLE] = "wildSingle",
        [BATTLE_KIND_TRAINER_SINGLE] = "trainerSingle", [BATTLE_KIND_DOUBLES] = "doubles",
        [BATTLE_KIND_MULTI_OR_PARTNER] = "multiOrPartner", [BATTLE_KIND_UNKNOWN] = "unknown"};
    static const char* const ENEMY[] = {
        [ACTIVE_ENEMY_UNKNOWN] = "unknown", [ACTIVE_ENEMY_NONE_ACTIVE] = "noneActive",
        [ACTIVE_ENEMY_SLOT] = "slot", [ACTIVE_ENEMY_AMBIGUOUS] = "ambiguous"};
    BattleStateRaw state = {0};
    pokemon_read_battle_lifecycle(memory_fixture_read, &fixture, ewram, DUALDEX_GBA_EWRAM_SIZE, config, &state);
    open_object("battle");
    string("lifecycle", name_of(LIFECYCLE, COUNT(LIFECYCLE), state.lifecycle));
    string("kind", name_of(KIND, COUNT(KIND), state.kind));
    if (state.lifecycle == BATTLE_LIFECYCLE_ACTIVE) {
        number("typeFlags", state.battle_type_flags);
        long slots[DUALDEX_MAX_BATTLERS], positions[DUALDEX_MAX_BATTLERS];
        for (int i = 0; i < state.battlers_count; i++) {
            slots[i] = state.party_index[i];
            positions[i] = state.position[i];
        }
        numbers("partySlots", slots, state.battlers_count);
        numbers("positions", positions, state.battlers_count);
    }
    string("activeEnemy", name_of(ENEMY, COUNT(ENEMY), pokemon_resolve_active_enemy(
        memory_fixture_read, &fixture, ewram, DUALDEX_GBA_EWRAM_SIZE, config, enemy, active)));
    optional("activeEnemySlot", active->party_slot);
    close_object();
}

static void live_battler(const char* name, const GameMemoryConfig* config, const uint8_t* ewram, LiveBattlerRole role) {
    LiveBattlerSnapshot live;
    if (!pokemon_read_live_battler_state_gba(memory_fixture_read, &fixture, ewram, DUALDEX_GBA_EWRAM_SIZE, config,
                                             role, &live)) {
        nothing(name);
        return;
    }
    open_object(name);
    number("partySlot", live.party_slot);
    number("species", live.species);
    number("level", live.level);
    number("hp", live.hp);
    number("maxHp", live.max_hp);
    NUMBERS("stats", live.attack, live.defense, live.speed, live.sp_attack, live.sp_defense);
    NUMBERS("moves", live.moves[0], live.moves[1], live.moves[2], live.moves[3]);
    boolean("fieldStateObserved", live.field_state_observed);
    close_object();
}

static void location(const GameMemoryConfig* config, const uint8_t* ewram) {
    PlayerLocationRaw where;
    if (!pokemon_read_player_location_gba(memory_fixture_read, &fixture, ewram, DUALDEX_GBA_EWRAM_SIZE, config,
                                          &where)) {
        nothing("location");
        return;
    }
    open_object("location");
    number("mapGroup", where.map_group);
    number("mapNum", where.map_num);
    number("warpId", where.warp_id);
    number("warpX", where.x);
    number("warpY", where.y);
    number("x", where.local_x);
    number("y", where.local_y);
    number("escapeMapGroup", where.escape_map_group);
    number("escapeMapNum", where.escape_map_num);
    boolean("isIndoors", where.is_indoors);
    close_object();
}

static void dex_numbers(const char* name, const uint8_t* bits, int entries) {
    key(name);
    putchar('[');
    const char* comma = "";
    for (int i = 0; i < entries; i++) {
        if (!(bits[i / 8] >> (i % 8) & 1)) continue;
        printf("%s%d", comma, i + 1);
        comma = ", ";
    }
    putchar(']');
}

static void save_data(const GameMemoryConfig* config, const uint8_t* ewram) {
    static const char* const POCKETS[BAG_POCKET_COUNT] = {
        [BAG_POCKET_ITEMS] = "items", [BAG_POCKET_KEY_ITEMS] = "keyItems", [BAG_POCKET_POKE_BALLS] = "pokeBalls",
        [BAG_POCKET_TMS_HMS] = "tmsHms", [BAG_POCKET_BERRIES] = "berries"};
    static BagData bag;
    TrainerCardData card;
    PokedexSnapshot dex;
    if (pokemon_read_trainer_card(ewram, DUALDEX_GBA_EWRAM_SIZE, fixture.iwram, DUALDEX_GBA_IWRAM_SIZE,
                                  config->game_id, &card)) {
        open_object("trainerCard");
        string("playerName", card.player_name);
        number("gender", card.player_gender);
        number("trainerId", card.trainer_id);
        number("secretId", card.secret_id);
        number("money", card.money);
        NUMBERS("playTime", card.play_hours, card.play_minutes, card.play_seconds);
        const uint8_t badges = (uint8_t)card.badge_bits;
        dex_numbers("badges", &badges, 8);
        close_object();
    } else {
        nothing("trainerCard");
    }
    if (pokemon_read_bag(ewram, DUALDEX_GBA_EWRAM_SIZE, fixture.iwram, DUALDEX_GBA_IWRAM_SIZE, config->game_id,
                         &bag)) {
        open_object("bag");
        for (int pocket = 0; pocket < BAG_POCKET_COUNT; pocket++) {
            key(POCKETS[pocket]);
            putchar('[');
            for (int i = 0; i < bag.pocket_counts[pocket]; i++) {
                printf("%s[%u, %u]", i ? ", " : "", bag.pockets[pocket][i].item_id, bag.pockets[pocket][i].quantity);
            }
            putchar(']');
        }
        close_object();
    } else {
        nothing("bag");
    }
    if (pokemon_read_pokedex_gba(memory_fixture_read, &fixture, config, &dex)) {
        open_object("pokedex");
        number("entries", dex.max_dex_entries);
        boolean("nationalDex", dex.national_dex_unlocked);
        dex_numbers("seen", dex.seen_bits, dex.max_dex_entries);
        dex_numbers("caught", dex.caught_bits, dex.max_dex_entries);
        close_object();
    } else {
        nothing("pokedex");
    }
}

static void pc_box(const GameMemoryConfig* config) {
    PcBoxRawSnapshot box;
    if (pokemon_read_pc_box_gba(memory_fixture_read, &fixture, config->game_id, -1, &box) != PC_BOX_AVAILABLE) {
        nothing("pcBox");
        return;
    }
    open_object("pcBox");
    number("box", box.box_index);
    open_object("slots");
    for (int i = 0; i < box.slot_count; i++) {
        if (!box.slots[i].mon.is_valid) continue;
        char name[4];
        snprintf(name, sizeof(name), "%d", i);
        key(name);
        pokemon(&box.slots[i].mon, false);
    }
    close_object();
    close_object();
}

int main(int argc, char** argv) {
    if (argc != 4) {
        fprintf(stderr, "usage: %s <GbaGameId> <ewram.bin> <iwram.bin>\n", argv[0]);
        return 2;
    }
    const GameMemoryConfig* config = pokemon_get_game_config((GbaGameId)atoi(argv[1]));
    const MemoryFixtureRegion regions[] = {{DUALDEX_GBA_EWRAM_BASE, argv[2]}, {DUALDEX_GBA_IWRAM_BASE, argv[3]}};
    const MemoryFixtureResult loaded = memory_fixture_load(&fixture, regions, 2);
    if (!config || loaded != FIXTURE_OK) {
        fprintf(stderr, "%s\n", config ? "cannot load the snapshot" : "unknown game");
        return 2;
    }
    const uint8_t* ewram = memory_fixture_ewram(&fixture);
    PartySnapshot player = {0}, enemy = {0};
    ActiveEnemyInfo active = {0};
    pokemon_reader_reset();
    pokemon_read_player_party_gba(memory_fixture_read, &fixture, ewram, DUALDEX_GBA_EWRAM_SIZE, config, &player);
    pokemon_read_enemy_party_gba(memory_fixture_read, &fixture, ewram, DUALDEX_GBA_EWRAM_SIZE, config, &enemy);
    putchar('{');
    party("playerParty", &player);
    optional("activePlayerSlot", player.active_battler_known ? player.active_battler_slot : -1);
    party("enemyParty", &enemy);
    battle(config, ewram, &enemy, &active);
    open_object("liveBattlers");
    live_battler("player", config, ewram, LIVE_BATTLER_ROLE_PLAYER);
    live_battler("opponent", config, ewram, LIVE_BATTLER_ROLE_OPPONENT);
    close_object();
    location(config, ewram);
    save_data(config, ewram);
    pc_box(config);
    puts("}");
    return 0;
}
