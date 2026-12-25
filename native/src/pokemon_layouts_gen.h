/*
 * GENERATED FILE - do not edit by hand.
 *
 * Source of truth: the gamedata/layouts/ JSON files (schemaVersion 1)
 * Regenerate:      python3 tools/gamedata/generate_gamedata.py --write
 * Drift check:     python3 tools/gamedata/generate_gamedata.py --check
 */
#ifndef DUALDEX_POKEMON_LAYOUTS_GEN_H
#define DUALDEX_POKEMON_LAYOUTS_GEN_H

#include "pokemon_structs.h"

extern const PokemonTextEncoding POKEMON_TEXT_GEN3_LATIN;

/* gamedata/layouts/vanilla_gen3.json */
static const PokemonRecordLayout RECORD_LAYOUT_VANILLA_GEN3 = {
    .text = &POKEMON_TEXT_GEN3_LATIN,
    .plaintext_when_checksum_zero = false,
    .species_count = 2000,
    .ability_rule = PKMN_ABILITY_FIELD,
    .shiny_below = 8,
    .not_shiny_from = 8,
    .species = {PKMN_BLOCK_GROWTH, 0x00, 0, 11},
    .held_item = {PKMN_BLOCK_GROWTH, 0x02, 0, 10},
    .experience = {PKMN_BLOCK_GROWTH, 0x04, 0, 21},
    .pp_bonuses = {PKMN_BLOCK_GROWTH, 0x08, 0, 8},
    .friendship = {PKMN_BLOCK_GROWTH, 0x09, 0, 8},
    .moves[0] = {PKMN_BLOCK_ATTACKS, 0x00, 0, 11},
    .moves[1] = {PKMN_BLOCK_ATTACKS, 0x02, 0, 11},
    .moves[2] = {PKMN_BLOCK_ATTACKS, 0x04, 0, 11},
    .moves[3] = {PKMN_BLOCK_ATTACKS, 0x06, 0, 11},
    .pp[0] = {PKMN_BLOCK_ATTACKS, 0x08, 0, 7},
    .pp[1] = {PKMN_BLOCK_ATTACKS, 0x09, 0, 7},
    .pp[2] = {PKMN_BLOCK_ATTACKS, 0x0A, 0, 7},
    .pp[3] = {PKMN_BLOCK_ATTACKS, 0x0B, 0, 7},
    .evs[0] = {PKMN_BLOCK_EVS, 0x00, 0, 8},
    .evs[1] = {PKMN_BLOCK_EVS, 0x01, 0, 8},
    .evs[2] = {PKMN_BLOCK_EVS, 0x02, 0, 8},
    .evs[3] = {PKMN_BLOCK_EVS, 0x03, 0, 8},
    .evs[4] = {PKMN_BLOCK_EVS, 0x04, 0, 8},
    .evs[5] = {PKMN_BLOCK_EVS, 0x05, 0, 8},
    .ivs[0] = {PKMN_BLOCK_MISC, 0x04, 0, 5},
    .ivs[1] = {PKMN_BLOCK_MISC, 0x04, 5, 5},
    .ivs[2] = {PKMN_BLOCK_MISC, 0x04, 10, 5},
    .ivs[3] = {PKMN_BLOCK_MISC, 0x04, 15, 5},
    .ivs[4] = {PKMN_BLOCK_MISC, 0x04, 20, 5},
    .ivs[5] = {PKMN_BLOCK_MISC, 0x04, 25, 5},
    .is_egg = {PKMN_BLOCK_MISC, 0x04, 30, 1},
    .ability_num = {PKMN_BLOCK_MISC, 0x04, 31, 1},
};

/* gamedata/layouts/expansion.json <- vanilla_gen3.json */
static const PokemonRecordLayout RECORD_LAYOUT_EXPANSION = {
    .text = &POKEMON_TEXT_GEN3_LATIN,
    .plaintext_when_checksum_zero = false,
    .species_count = 2000,
    .ability_rule = PKMN_ABILITY_FIELD,
    .shiny_below = 8,
    .not_shiny_from = 128,
    .species = {PKMN_BLOCK_GROWTH, 0x00, 0, 11},
    .held_item = {PKMN_BLOCK_GROWTH, 0x02, 0, 10},
    .experience = {PKMN_BLOCK_GROWTH, 0x04, 0, 21},
    .pp_bonuses = {PKMN_BLOCK_GROWTH, 0x08, 0, 8},
    .friendship = {PKMN_BLOCK_GROWTH, 0x09, 0, 8},
    .moves[0] = {PKMN_BLOCK_ATTACKS, 0x00, 0, 11},
    .moves[1] = {PKMN_BLOCK_ATTACKS, 0x02, 0, 11},
    .moves[2] = {PKMN_BLOCK_ATTACKS, 0x04, 0, 11},
    .moves[3] = {PKMN_BLOCK_ATTACKS, 0x06, 0, 11},
    .pp[0] = {PKMN_BLOCK_ATTACKS, 0x08, 0, 7},
    .pp[1] = {PKMN_BLOCK_ATTACKS, 0x09, 0, 7},
    .pp[2] = {PKMN_BLOCK_ATTACKS, 0x0A, 0, 7},
    .pp[3] = {PKMN_BLOCK_ATTACKS, 0x0B, 0, 7},
    .evs[0] = {PKMN_BLOCK_EVS, 0x00, 0, 8},
    .evs[1] = {PKMN_BLOCK_EVS, 0x01, 0, 8},
    .evs[2] = {PKMN_BLOCK_EVS, 0x02, 0, 8},
    .evs[3] = {PKMN_BLOCK_EVS, 0x03, 0, 8},
    .evs[4] = {PKMN_BLOCK_EVS, 0x04, 0, 8},
    .evs[5] = {PKMN_BLOCK_EVS, 0x05, 0, 8},
    .ivs[0] = {PKMN_BLOCK_MISC, 0x04, 0, 5},
    .ivs[1] = {PKMN_BLOCK_MISC, 0x04, 5, 5},
    .ivs[2] = {PKMN_BLOCK_MISC, 0x04, 10, 5},
    .ivs[3] = {PKMN_BLOCK_MISC, 0x04, 15, 5},
    .ivs[4] = {PKMN_BLOCK_MISC, 0x04, 20, 5},
    .ivs[5] = {PKMN_BLOCK_MISC, 0x04, 25, 5},
    .is_egg = {PKMN_BLOCK_MISC, 0x04, 30, 1},
    .ability_num = {PKMN_BLOCK_MISC, 0x08, 29, 2},
    .gigantamax_factor = {PKMN_BLOCK_MISC, 0x04, 31, 1},
    .hidden_nature_modifier = {PKMN_BLOCK_RECORD, 0x12, 3, 5},
    .shiny_modifier = {PKMN_BLOCK_RECORD, 0x1E, 14, 1},
};

/* gamedata/layouts/cfru.json <- vanilla_gen3.json */
static const PokemonRecordLayout RECORD_LAYOUT_CFRU = {
    .text = &POKEMON_TEXT_GEN3_LATIN,
    .plaintext_when_checksum_zero = true,
    .species_count = 2000,
    .ability_rule = PKMN_ABILITY_HIDDEN_FLAG_OR_PID_PARITY,
    .shiny_below = 16,
    .not_shiny_from = 16,
    .species = {PKMN_BLOCK_GROWTH, 0x00, 0, 16},
    .held_item = {PKMN_BLOCK_GROWTH, 0x02, 0, 16},
    .experience = {PKMN_BLOCK_GROWTH, 0x04, 0, 21},
    .pp_bonuses = {PKMN_BLOCK_GROWTH, 0x08, 0, 8},
    .friendship = {PKMN_BLOCK_GROWTH, 0x09, 0, 8},
    .moves[0] = {PKMN_BLOCK_ATTACKS, 0x00, 0, 16},
    .moves[1] = {PKMN_BLOCK_ATTACKS, 0x02, 0, 16},
    .moves[2] = {PKMN_BLOCK_ATTACKS, 0x04, 0, 16},
    .moves[3] = {PKMN_BLOCK_ATTACKS, 0x06, 0, 16},
    .pp[0] = {PKMN_BLOCK_ATTACKS, 0x08, 0, 7},
    .pp[1] = {PKMN_BLOCK_ATTACKS, 0x09, 0, 7},
    .pp[2] = {PKMN_BLOCK_ATTACKS, 0x0A, 0, 7},
    .pp[3] = {PKMN_BLOCK_ATTACKS, 0x0B, 0, 7},
    .evs[0] = {PKMN_BLOCK_EVS, 0x00, 0, 8},
    .evs[1] = {PKMN_BLOCK_EVS, 0x01, 0, 8},
    .evs[2] = {PKMN_BLOCK_EVS, 0x02, 0, 8},
    .evs[3] = {PKMN_BLOCK_EVS, 0x03, 0, 8},
    .evs[4] = {PKMN_BLOCK_EVS, 0x04, 0, 8},
    .evs[5] = {PKMN_BLOCK_EVS, 0x05, 0, 8},
    .ivs[0] = {PKMN_BLOCK_MISC, 0x04, 0, 5},
    .ivs[1] = {PKMN_BLOCK_MISC, 0x04, 5, 5},
    .ivs[2] = {PKMN_BLOCK_MISC, 0x04, 10, 5},
    .ivs[3] = {PKMN_BLOCK_MISC, 0x04, 15, 5},
    .ivs[4] = {PKMN_BLOCK_MISC, 0x04, 20, 5},
    .ivs[5] = {PKMN_BLOCK_MISC, 0x04, 25, 5},
    .is_egg = {PKMN_BLOCK_MISC, 0x04, 30, 1},
    .ability_num = {PKMN_BLOCK_MISC, 0x04, 31, 1},
};

/* gamedata/layouts/cfru_unverified.json <- cfru.json <- vanilla_gen3.json */
static const PokemonRecordLayout RECORD_LAYOUT_CFRU_UNVERIFIED = {
    .text = &POKEMON_TEXT_GEN3_LATIN,
    .plaintext_when_checksum_zero = true,
    .species_count = 2000,
    .ability_rule = PKMN_ABILITY_UNKNOWN,
    .shiny_below = 0,
    .not_shiny_from = 0,
    .species = {PKMN_BLOCK_GROWTH, 0x00, 0, 16},
    .held_item = {PKMN_BLOCK_GROWTH, 0x02, 0, 16},
    .experience = {PKMN_BLOCK_GROWTH, 0x04, 0, 21},
    .pp_bonuses = {PKMN_BLOCK_GROWTH, 0x08, 0, 8},
    .friendship = {PKMN_BLOCK_GROWTH, 0x09, 0, 8},
    .moves[0] = {PKMN_BLOCK_ATTACKS, 0x00, 0, 16},
    .moves[1] = {PKMN_BLOCK_ATTACKS, 0x02, 0, 16},
    .moves[2] = {PKMN_BLOCK_ATTACKS, 0x04, 0, 16},
    .moves[3] = {PKMN_BLOCK_ATTACKS, 0x06, 0, 16},
    .pp[0] = {PKMN_BLOCK_ATTACKS, 0x08, 0, 7},
    .pp[1] = {PKMN_BLOCK_ATTACKS, 0x09, 0, 7},
    .pp[2] = {PKMN_BLOCK_ATTACKS, 0x0A, 0, 7},
    .pp[3] = {PKMN_BLOCK_ATTACKS, 0x0B, 0, 7},
    .evs[0] = {PKMN_BLOCK_EVS, 0x00, 0, 8},
    .evs[1] = {PKMN_BLOCK_EVS, 0x01, 0, 8},
    .evs[2] = {PKMN_BLOCK_EVS, 0x02, 0, 8},
    .evs[3] = {PKMN_BLOCK_EVS, 0x03, 0, 8},
    .evs[4] = {PKMN_BLOCK_EVS, 0x04, 0, 8},
    .evs[5] = {PKMN_BLOCK_EVS, 0x05, 0, 8},
    .ivs[0] = {PKMN_BLOCK_MISC, 0x04, 0, 5},
    .ivs[1] = {PKMN_BLOCK_MISC, 0x04, 5, 5},
    .ivs[2] = {PKMN_BLOCK_MISC, 0x04, 10, 5},
    .ivs[3] = {PKMN_BLOCK_MISC, 0x04, 15, 5},
    .ivs[4] = {PKMN_BLOCK_MISC, 0x04, 20, 5},
    .ivs[5] = {PKMN_BLOCK_MISC, 0x04, 25, 5},
    .is_egg = {PKMN_BLOCK_MISC, 0x04, 30, 1},
};

/* Indexed by PokemonStorageLayout; NULL = no field table (dedicated decoder). */
static const PokemonRecordLayout* const POKEMON_RECORD_LAYOUTS[] = {
    [PKMN_STORAGE_VANILLA_GEN3] = &RECORD_LAYOUT_VANILLA_GEN3,
    [PKMN_STORAGE_EXPANSION] = &RECORD_LAYOUT_EXPANSION,
    [PKMN_STORAGE_CFRU] = &RECORD_LAYOUT_CFRU,
    [PKMN_STORAGE_CFRU_UNVERIFIED] = &RECORD_LAYOUT_CFRU_UNVERIFIED,
    [PKMN_STORAGE_ROWE_76] = NULL,
};

#endif /* DUALDEX_POKEMON_LAYOUTS_GEN_H */
