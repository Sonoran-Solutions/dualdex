#include "pokemon_reader.h"
#include "rowe_raw_decoder.h"
#include "pokemon_text.h"
#include "gba_memory_map.h"
#include "hns_battle_pokemon_layout_gen.h"
#include "hns_live_battle_layout_gen.h"
#include "hns_field_status_gen.h"
#include <string.h>
#include <stdio.h>

#ifdef __ANDROID__
#include <android/log.h>
#define LOG_PARTY(...) __android_log_print(ANDROID_LOG_INFO, "DualDex_Party", __VA_ARGS__)
#else
#define LOG_PARTY(...) do {} while(0)
#endif

static const char* NATURE_NAMES[25] = {
    "Hardy", "Lonely", "Brave", "Adamant", "Naughty",
    "Bold", "Docile", "Relaxed", "Impish", "Lax",
    "Timid", "Hasty", "Serious", "Jolly", "Naive",
    "Modest", "Mild", "Quiet", "Bashful", "Rash",
    "Calm", "Gentle", "Sassy", "Careful", "Quirky"
};

// Substructure block indices for [G, A, E, M] in the 48-byte decrypted array (multiples of 12 bytes)
// Derived from the standard 24 permutation orders of GAEM
static const uint8_t SUBSTRUCT_BLOCK_INDEX[24][4] = {
    // G, A, E, M
    {0, 1, 2, 3}, // 0:  GAEM
    {0, 1, 3, 2}, // 1:  GAME
    {0, 2, 1, 3}, // 2:  GEAM
    {0, 3, 1, 2}, // 3:  GEMA
    {0, 2, 3, 1}, // 4:  GMAE
    {0, 3, 2, 1}, // 5:  GMEA
    {1, 0, 2, 3}, // 6:  AGEM
    {1, 0, 3, 2}, // 7:  AGME
    {2, 0, 1, 3}, // 8:  AEGM
    {3, 0, 1, 2}, // 9:  AEMG
    {2, 0, 3, 1}, // 10: AMGE
    {3, 0, 2, 1}, // 11: AMEG
    {1, 2, 0, 3}, // 12: EGAM
    {1, 3, 0, 2}, // 13: EGMA
    {2, 1, 0, 3}, // 14: EAGM
    {3, 1, 0, 2}, // 15: EAMG
    {2, 3, 0, 1}, // 16: EMGA
    {3, 2, 0, 1}, // 17: EMAG
    {1, 2, 3, 0}, // 18: MGAE
    {1, 3, 2, 0}, // 19: MGEA
    {2, 1, 3, 0}, // 20: MAGE
    {3, 1, 2, 0}, // 21: MAEG
    {2, 3, 1, 0}, // 22: MEGA
    {3, 2, 1, 0}  // 23: MEAG
};

// Standard game configurations.
//
// Every CONFIG_* GameMemoryConfig is generated from the declarative, evidence-annotated configs in
// gamedata/gen3/*.json (the single source of truth; base inheritance, explicit EWRAM/IWRAM/ROM
// units and strict validation) by tools/gamedata/generate_gamedata.py. Never edit the generated
// header by hand: change the JSON and run `python3 tools/gamedata/generate_gamedata.py --write`;
// `--check` fails when the header is stale. The per-game provenance and policy audits live with
// the values, both in the JSON and as comments in the generated header.
#include "gamedata_configs_gen.h"

const char* pokemon_get_nature_name(uint8_t nature_index) {
    if (nature_index < 25) {
        return NATURE_NAMES[nature_index];
    }
    return "Unknown";
}

GbaGameId pokemon_detect_game(const char* rom_title_16) {
    if (!rom_title_16) return GAME_UNKNOWN;

    char title_buf[17] = {0};
    strncpy(title_buf, rom_title_16, 16);
    title_buf[16] = '\0';

    // Check custom hack headers first
    if (strstr(title_buf, "HEARTSOUL") != NULL || strstr(title_buf, "HNS") != NULL || strstr(title_buf, "HEART") != NULL) {
        return GAME_HEART_AND_SOUL;
    }
    if (strstr(title_buf, "GHOST") != NULL || strstr(title_buf, "GREY") != NULL) {
        return GAME_GHOST_GREY;
    }
    if (strstr(title_buf, "RADICAL") != NULL) {
        return GAME_RADICAL_RED;
    }
    if (strstr(title_buf, "UNBOUND") != NULL) {
        return GAME_UNBOUND;
    }

    // Check title in ROM header (offset 0xA0)
    if (strncmp(title_buf, "POKEMON EMER", 12) == 0) return GAME_EMERALD;
    if (strncmp(title_buf, "POKEMON FIRE", 12) == 0) return GAME_FIRERED;
    if (strncmp(title_buf, "POKEMON LEAF", 12) == 0) return GAME_LEAFGREEN;
    if (strncmp(title_buf, "POKEMON RUBY", 12) == 0) return GAME_RUBY;
    if (strncmp(title_buf, "POKEMON SAPP", 12) == 0) return GAME_SAPPHIRE;

    return GAME_UNKNOWN;
}

const GameMemoryConfig* pokemon_get_game_config(GbaGameId game_id) {
    switch (game_id) {
        case GAME_HEART_AND_SOUL: return &CONFIG_HEART_AND_SOUL;
        case GAME_EMERALD: return &CONFIG_EMERALD;
        case GAME_FIRERED: return &CONFIG_FIRERED;
        case GAME_LEAFGREEN: return &CONFIG_LEAFGREEN;
        case GAME_RUBY: return &CONFIG_RUBY;
        case GAME_SAPPHIRE: return &CONFIG_SAPPHIRE;
        case GAME_GHOST_GREY: return &CONFIG_GHOST_GREY;
        case GAME_RADICAL_RED: return &CONFIG_RADICAL_RED;
        case GAME_UNBOUND: return &CONFIG_UNBOUND;
        case GAME_ROWE_2_1_9_1: return &CONFIG_ROWE_2_1_9_1;
        case GAME_EMERALD_LEGACY: return &CONFIG_EMERALD_LEGACY;
        case GAME_EMERALD_KAIZO: return &CONFIG_EMERALD_KAIZO;
        case GAME_EMERALD_IMPERIUM: return &CONFIG_EMERALD_IMPERIUM;
        case GAME_EMERALD_SEAGLASS: return &CONFIG_EMERALD_SEAGLASS;
        case GAME_POKEMON_LAZARUS: return &CONFIG_POKEMON_LAZARUS;
        case GAME_GS_CHRONICLES: return &CONFIG_GS_CHRONICLES;
        case GAME_POKEMON_ODYSSEY: return &CONFIG_POKEMON_ODYSSEY;
        // Fail closed: unknown or out-of-range IDs have no memory layout. Returning another
        // game's configuration here would silently reinterpret arbitrary ROM memory and is exactly
        // the fail-open behaviour this boundary exists to prevent.
        case GAME_UNKNOWN:
        default: return NULL;
    }
}

/**
 * A configuration is only usable when it names a real layout that is not the unknown sentinel.
 * Every memory reader below rejects an unusable configuration instead of guessing addresses.
 */
static bool config_is_usable(const GameMemoryConfig* config) {
    return config != NULL && config->game_id != GAME_UNKNOWN;
}

static inline uint16_t read16_le(const uint8_t* ptr) {
    return (uint16_t)ptr[0] | ((uint16_t)ptr[1] << 8);
}

static inline uint32_t read32_le(const uint8_t* ptr) {
    return (uint32_t)ptr[0] |
           ((uint32_t)ptr[1] << 8) |
           ((uint32_t)ptr[2] << 16) |
           ((uint32_t)ptr[3] << 24);
}

bool pokemon_parse_single(const uint8_t* raw_bytes, bool is_party_mon, ParsedPokemon* out) {
    return pokemon_parse_single_layout(raw_bytes, is_party_mon, PKMN_STORAGE_VANILLA_GEN3, out);
}

/**
 * Shiny verdict for the expansion layout.
 *
 * H&S 2.0.5 computes `(shinyValue < shinyOdds) ^ shinyModifier`, and `shinyOdds` is read from
 * the player's `SaveBlock3.challengeSettings.tx_Features_ShinyChance`, selecting from
 * {8, 16, 32, 64, 128}. The SaveBlock3 challenge-settings reader (`pokemon_read_challenge_settings_gba`)
 * does observe `tx_Features_ShinyChance`, but this per-Pokemon verdict is derived from the party slot
 * alone and is not handed the challenge-settings snapshot, so it stays independent of that read and
 * is only reported when every possible odds value agrees:
 *   - shinyValue < 8    -> shiny for all odds;
 *   - shinyValue >= 128 -> not shiny for all odds;
 *   - otherwise the odds decide, and DualDex reports UNKNOWN rather than inventing a value.
 */
static PokemonShinyState expansion_shiny_state(uint16_t shiny_value, uint8_t shiny_modifier) {
    bool base;
    if (shiny_value < 8) {
        base = true;
    } else if (shiny_value >= 128) {
        base = false;
    } else {
        return PKMN_SHINY_UNKNOWN;
    }

    bool shiny = base ^ (shiny_modifier != 0);
    return shiny ? PKMN_SHINY_YES : PKMN_SHINY_NO;
}

bool pokemon_parse_single_layout(
    const uint8_t* raw_bytes,
    bool is_party_mon,
    PokemonStorageLayout storage_layout,
    ParsedPokemon* out
) {
    if (!raw_bytes || !out) return false;

    memset(out, 0, sizeof(ParsedPokemon));
    out->storage_layout = storage_layout;
    // R.O.W.E. v2.1.9.1 uses a packed 76-byte unencrypted layout and must NEVER
    // enter the legacy 100-byte encrypted Gen III parser.
    if (storage_layout == PKMN_STORAGE_ROWE_76) return false;
    const bool is_cfru = storage_layout == PKMN_STORAGE_CFRU ||
                         storage_layout == PKMN_STORAGE_CFRU_UNVERIFIED;

    const RawGbaPokemon* raw = (const RawGbaPokemon*)raw_bytes;

    // Check if empty slot
    if (raw->pid == 0 && raw->otid == 0) {
        out->is_empty = true;
        return false;
    }

    out->pid = raw->pid;
    out->tid = (uint16_t)(raw->otid & 0xFFFF);
    out->sid = (uint16_t)((raw->otid >> 16) & 0xFFFF);

    // Decode nickname & OT name
    pokemon_decode_string(raw->nickname, sizeof(raw->nickname), out->nickname, sizeof(out->nickname));
    pokemon_decode_string(raw->ot_name, sizeof(raw->ot_name), out->ot_name, sizeof(out->ot_name));

    // 1. Decrypt 48 bytes of substructures
    uint32_t key = raw->pid ^ raw->otid;
    uint32_t decrypted_words[12];
    const uint8_t* raw_subs = raw->raw_substructures;

    // Only the configured CFRU layout permits zero-checksum plaintext in fixed GAEM order.
    // A zero checksum alone is not evidence of the storage layout.
    uint32_t order;
    if (is_cfru && raw->checksum == 0) {
        for (int i = 0; i < 12; i++) {
            decrypted_words[i] = read32_le(raw_subs + (i * 4));
        }
        order = 0; // fixed GAEM order: Growth, Attacks, EVs, Misc
    } else {
        // Attempt A: Standard GBA encryption (XOR with pid ^ otid)
        for (int i = 0; i < 12; i++) {
            decrypted_words[i] = read32_le(raw_subs + (i * 4)) ^ key;
        }

        // Checksum verification
        uint16_t calc_checksum = 0;
        const uint8_t* dec_u8 = (const uint8_t*)decrypted_words;
        for (int i = 0; i < 24; i++) {
            calc_checksum += read16_le(dec_u8 + (i * 2));
        }

        order = raw->pid % 24;

        // No unencrypted fallback: CFRU plaintext was observed only with a zero checksum and fixed
        // GAEM order (UNBOUND_PARTY_LAYOUT_EVIDENCE.md); a nonzero-checksum plaintext record is
        // unobserved, so it fails closed rather than being decoded in a guessed order.
        if (calc_checksum != raw->checksum) {
            out->is_valid = false;
            return false;
        }
    }
    out->is_valid = true;

    // Locate substructures G, A, E, M using permutation table
    const uint8_t* dec_bytes = (const uint8_t*)decrypted_words;
    const uint8_t* g_ptr = dec_bytes + (SUBSTRUCT_BLOCK_INDEX[order][0] * 12);
    const uint8_t* a_ptr = dec_bytes + (SUBSTRUCT_BLOCK_INDEX[order][1] * 12);
    const uint8_t* e_ptr = dec_bytes + (SUBSTRUCT_BLOCK_INDEX[order][2] * 12);
    const uint8_t* m_ptr = dec_bytes + (SUBSTRUCT_BLOCK_INDEX[order][3] * 12);

    // 4. Growth (G)
    // In pokeemerald-expansion: species is 11 bits (0..2047), bits 11..15 are teraType (0..30)
    uint16_t raw_species = read16_le(g_ptr + 0);
    out->species = is_cfru ? raw_species : raw_species & 0x07FF;

    uint16_t raw_item = read16_le(g_ptr + 2);
    out->held_item = is_cfru ? raw_item : raw_item & 0x03FF;

    uint32_t raw_exp = read32_le(g_ptr + 4);
    out->experience = raw_exp & 0x001FFFFF;

    uint8_t pp_bonuses = g_ptr[8];
    out->pp_bonuses[0] = (pp_bonuses >> 0) & 0x03;
    out->pp_bonuses[1] = (pp_bonuses >> 2) & 0x03;
    out->pp_bonuses[2] = (pp_bonuses >> 4) & 0x03;
    out->pp_bonuses[3] = (pp_bonuses >> 6) & 0x03;
    out->friendship = g_ptr[9];

    // 5. Attacks (A)
    // In pokeemerald-expansion: each move is 11 bits (0..2047), evolutionTracker in upper bits
    for (int i = 0; i < 4; i++) {
        uint16_t raw_move = read16_le(a_ptr + (i * 2));
        out->moves[i] = is_cfru ? raw_move : raw_move & 0x07FF;
        out->pp[i] = a_ptr[8 + i] & 0x7F;
    }

    // 6. EVs (E)
    out->hp_ev = e_ptr[0];
    out->attack_ev = e_ptr[1];
    out->defense_ev = e_ptr[2];
    out->speed_ev = e_ptr[3];
    out->sp_attack_ev = e_ptr[4];
    out->sp_defense_ev = e_ptr[5];

    // 7. Misc (M): IVs, Egg, Ability
    //
    // The layouts agree on the IV packing and on the egg bit; they disagree on what bit 31 of
    // the IV word means and on where the ability slot lives, so the two are resolved separately
    // rather than by reusing one game's meaning for the other.
    uint32_t iv_word = read32_le(m_ptr + 4);
    out->hp_iv = (uint8_t)((iv_word >> 0) & 0x1F);
    out->attack_iv = (uint8_t)((iv_word >> 5) & 0x1F);
    out->defense_iv = (uint8_t)((iv_word >> 10) & 0x1F);
    out->speed_iv = (uint8_t)((iv_word >> 15) & 0x1F);
    out->sp_attack_iv = (uint8_t)((iv_word >> 20) & 0x1F);
    out->sp_defense_iv = (uint8_t)((iv_word >> 25) & 0x1F);
    out->is_egg = (bool)((iv_word >> 30) & 0x01);
    out->held_item_known = true;
    out->ivs_evs_known = true;

    uint16_t pid_hi = (uint16_t)((out->pid >> 16) & 0xFFFF);
    uint16_t pid_lo = (uint16_t)(out->pid & 0xFFFF);
    out->shiny_value = (uint16_t)((out->tid ^ out->sid ^ pid_hi ^ pid_lo) & 0xFFFF);

    if (storage_layout == PKMN_STORAGE_EXPANSION) {
        // pokeemerald-expansion: bit 31 of the IV word is `gigantamaxFactor`.
        // `abilityNum` is 2 bits at 29..30 of the word at PokemonSubstruct3 offset 8.
        out->gigantamax_factor = (bool)((iv_word >> 31) & 0x01);
        uint32_t ribbon_word = read32_le(m_ptr + 8);
        out->ability_num = (uint8_t)((ribbon_word >> 29) & 0x03);
        out->ability_slot = out->ability_num;
        out->ability_slot_known = true;

        // `hiddenNatureModifier` is 5 bits at bits 3..7 of the byte at BoxPokemon 0x12 and XORs
        // the personality nature into the stat-effective "mint" nature used by
        // CalculateMonStats(). GetNature() (and the summary screen's displayed nature) stays
        // pid % 25.
        uint8_t nature_byte = raw_bytes[0x12];
        uint8_t hidden_nature_modifier = (uint8_t)((nature_byte >> 3) & 0x1F);
        // `shinyModifier` is bit 14 of the 16-bit word at BoxPokemon 0x1E.
        uint16_t shiny_word = read16_le(raw_bytes + 0x1E);
        out->shiny_modifier = (uint8_t)((shiny_word >> 14) & 0x01);
        out->shiny_state = expansion_shiny_state(out->shiny_value, out->shiny_modifier);
        out->is_shiny = (out->shiny_state == PKMN_SHINY_YES);
        out->hidden_nature_modifier = hidden_nature_modifier;
        out->hidden_nature = (uint8_t)((out->pid % 25) ^ hidden_nature_modifier);
        out->nature_modified = (hidden_nature_modifier != 0);
    } else if (storage_layout == PKMN_STORAGE_CFRU) {
        // Exact-ROM rules: UNBOUND_PARTY_SEMANTICS_EVIDENCE.md. Consumers resolve empty
        // ability slots against base stats; this reader reports the stored selection only.
        out->ability_slot = (iv_word >> 31) ? 2 : (out->pid & 1);
        out->ability_num = out->ability_slot;
        out->ability_slot_known = true;
        out->is_shiny = out->shiny_value < 16;
        out->shiny_state = out->is_shiny ? PKMN_SHINY_YES : PKMN_SHINY_NO;
    } else if (!is_cfru) {
        // Vanilla Gen 3: bit 31 of the IV word is the ability slot. Unchanged.
        out->ability_slot = (uint8_t)((iv_word >> 31) & 0x01);
        out->ability_slot_known = true;
        out->ability_num = out->ability_slot;
    }

    // 8. Derived Properties
    // Displayed nature is pid % 25: H&S's GetNature() is
    // `personality % NUM_NATURES` and the summary screen stores it in `sum->nature`.
    out->nature = (uint8_t)(out->pid % 25);
    out->nature_name = pokemon_get_nature_name(out->nature);
    if (storage_layout != PKMN_STORAGE_EXPANSION) {
        out->hidden_nature = out->nature;
    }

    if (storage_layout != PKMN_STORAGE_EXPANSION && !is_cfru) {
        out->is_shiny = (((out->tid ^ out->sid) ^ (pid_hi ^ pid_lo)) < 8);
        out->shiny_state = out->is_shiny ? PKMN_SHINY_YES : PKMN_SHINY_NO;
    }

    // 9. Battle stats (if party Pokémon, offsets 0x50 - 0x63)
    if (is_party_mon) {
        out->status_condition = raw->status_condition;
        out->level = raw->level;
        out->current_hp = raw->current_hp;
        out->max_hp = raw->max_hp;
        out->attack = raw->attack;
        out->defense = raw->defense;
        out->speed = raw->speed;
        out->sp_attack = raw->sp_attack;
        out->sp_defense = raw->sp_defense;

        // A valid party Pokémon MUST have real runtime battle stats.
        // Box Pokémon (80 bytes) do not have battle stats (level and max_hp are 0).
        if (out->level == 0 || out->level > 100 ||
            out->max_hp == 0 || out->max_hp > 2000 ||
            out->current_hp > out->max_hp) {
            out->is_valid = false;
            return false;
        }
    } else {
        out->level = 0;
    }

    // CFRU reads the full halfword so an out-of-domain ID fails here instead of aliasing
    // through a mask; identity mapping belongs to the data pack.
    return (out->species > 0 && out->species < 2000);
}

enum {
    PC_BOX_MON_BYTES = 80,
    PC_BOX_CFRU_COMPRESSED_BYTES = 58,
    GEN3_LAST_SPECIES = 411,
    GEN3_LAST_ABILITY = 76
};

// Decompress a 58-byte CFRU CompressedPokemon (Unbound v2.1.1.1 DecompressPokemon 0x08a0478c,
// Radical Red v4.10 0x090b6924, GS Chronicles v2.7.6 0x09cbde10) into an 80-byte plaintext
// fixed-GAEM BoxPokemon (checksum == 0) suitable for pokemon_parse_single_layout().
static void decompress_cfru_box_mon(const uint8_t src[PC_BOX_CFRU_COMPRESSED_BYTES],
                                    uint8_t dst[PC_BOX_MON_BYTES]) {
    memset(dst, 0, PC_BOX_MON_BYTES);
    memcpy(dst + 0x00, src + 0x00, 0x1C); // pid, otid, nickname[10], language, flags, otName[7], markings
    memcpy(dst + 0x20, src + 0x1C, 0x0B); // Growth: species, heldItem, exp, ppBonuses, friendship, pokeball
    memcpy(dst + 0x38, src + 0x2C, 0x06); // EVs: hp, atk, def, spd, spa, spdef
    memcpy(dst + 0x44, src + 0x32, 0x08); // Misc: pokerus, metLocation, metInfo, iv_egg_ability

    // 4 x 10-bit packed moves across src[0x27..0x2B] -> little-endian u16s at dst[0x2C..0x33].
    const uint16_t m0 = (uint16_t)(src[0x27] | ((uint16_t)(src[0x28] & 0x03u) << 8));
    const uint16_t m1 = (uint16_t)((src[0x28] >> 2) | ((uint16_t)(src[0x29] & 0x0Fu) << 6));
    const uint16_t m2 = (uint16_t)((src[0x29] >> 4) | ((uint16_t)(src[0x2A] & 0x3Fu) << 4));
    const uint16_t m3 = (uint16_t)((src[0x2A] >> 6) | ((uint16_t)src[0x2B] << 2));
    dst[0x2C] = (uint8_t)(m0 & 0xFFu); dst[0x2D] = (uint8_t)(m0 >> 8);
    dst[0x2E] = (uint8_t)(m1 & 0xFFu); dst[0x2F] = (uint8_t)(m1 >> 8);
    dst[0x30] = (uint8_t)(m2 & 0xFFu); dst[0x31] = (uint8_t)(m2 >> 8);
    dst[0x32] = (uint8_t)(m3 & 0xFFu); dst[0x33] = (uint8_t)(m3 >> 8);
}

static bool resolve_cfru_pc_box_address(
    const GameMemoryConfig* config,
    uint32_t storage_base,
    uint8_t box_index,
    size_t box_bytes,
    uint32_t* out_address
) {
    const uint32_t ewram_end = DUALDEX_GBA_EWRAM_BASE + DUALDEX_GBA_EWRAM_SIZE;
    const uint8_t seg_starts[3] = {
        config->pc_box_segment1_start_box,
        config->pc_box_segment2_start_box,
        config->pc_box_segment3_start_box
    };
    const uint32_t seg_addrs[3] = {
        config->pc_box_segment1_gba_address,
        config->pc_box_segment2_gba_address,
        config->pc_box_segment3_gba_address
    };

    bool saw_empty = false;
    uint8_t prev_start = 0;
    for (int k = 0; k < 3; k++) {
        const bool has_start = seg_starts[k] != 0;
        const bool has_addr = seg_addrs[k] != 0;
        if (has_start != has_addr) return false;
        if (!has_start) {
            saw_empty = true;
            continue;
        }
        if (saw_empty || seg_starts[k] <= prev_start || seg_starts[k] >= config->pc_box_count) return false;
        if (seg_addrs[k] < DUALDEX_GBA_EWRAM_BASE || (seg_addrs[k] & 3u)) return false;
        const uint8_t next_start = (k + 1 < 3 && seg_starts[k + 1]) ? seg_starts[k + 1] : config->pc_box_count;
        const uint64_t seg_bytes = (uint64_t)(next_start - seg_starts[k]) * box_bytes;
        if ((uint64_t)seg_addrs[k] + seg_bytes > ewram_end) return false;
        prev_start = seg_starts[k];
    }

    const uint8_t seg0_boxes = seg_starts[0] ? seg_starts[0] : config->pc_box_count;
    const uint64_t seg0_end = (uint64_t)config->pc_box_mons_offset + (uint64_t)seg0_boxes * box_bytes;
    if (seg0_end > config->pokemon_storage_size) return false;

    uint32_t address = storage_base + config->pc_box_mons_offset + (uint32_t)box_index * (uint32_t)box_bytes;
    for (int k = 0; k < 3 && seg_starts[k]; k++) {
        if (box_index >= seg_starts[k]) {
            address = seg_addrs[k] + (uint32_t)(box_index - seg_starts[k]) * (uint32_t)box_bytes;
        }
    }
    if (address < DUALDEX_GBA_EWRAM_BASE || address > ewram_end - box_bytes) return false;
    *out_address = address;
    return true;
}

static void read_pc_box_species(DualDexGbaReadFn read, void* user, const GameMemoryConfig* config,
                                uint32_t shift, PcBoxRawSlot* slot) {
    const uint16_t species = slot->mon.species;
    // Kanto and Johto internal IDs are National Dex numbers. Hoenn IDs are reordered.
    if (species > 251) {
        uint8_t dex[2];
        if (read(user, config->pc_box_species_dex_gba_address + shift + (species - 1u) * 2,
                 dex, sizeof(dex))) {
            const uint16_t national_dex = read16_le(dex);
            if (national_dex >= 252 && national_dex <= 386) slot->national_dex = national_dex;
        }
    }

    // pret SpeciesInfo: 28-byte entries, growth rate at 0x13, two abilities at 0x16.
    uint8_t info[5];
    if (read(user, config->pc_box_species_info_gba_address + shift + species * 28u + 0x13,
             info, sizeof(info))) {
        if (info[0] < 6) slot->growth_rate = (int8_t)info[0];
        const uint8_t ability = info[3 + slot->mon.ability_slot];
        if (ability <= GEN3_LAST_ABILITY) slot->ability_id = (int8_t)ability;
    }
}

static void populate_parsed_from_rowe_slot(
    const RoweRawSlot* slot,
    bool is_party_mon,
    ParsedPokemon* m
) {
    memset(m, 0, sizeof(*m));
    m->is_valid = true;
    m->is_empty = false;
    m->storage_layout = PKMN_STORAGE_ROWE_76;
    m->pid = slot->pid;
    m->tid = (uint16_t)(slot->otid & 0xFFFFu);
    m->sid = (uint16_t)((slot->otid >> 16) & 0xFFFFu);
    pokemon_decode_string(slot->nickname, sizeof(slot->nickname), m->nickname, sizeof(m->nickname));
    m->ot_name[0] = '\0';
    m->species = slot->species;
    m->raw_form = slot->form;
    m->held_item = 0;
    m->held_item_known = false;
    m->ivs_evs_known = false;
    m->nature = slot->nature;
    m->nature_name = (slot->nature < 25) ? pokemon_get_nature_name(slot->nature) : "";
    m->hidden_nature = slot->nature;
    m->nature_modified = false;
    m->is_shiny = false;
    m->shiny_state = PKMN_SHINY_UNKNOWN;
    m->ability_slot = 0;
    m->ability_slot_known = false;
    m->is_egg = false;
    m->friendship = 0;
    m->experience = slot->experience;
    for (int j = 0; j < 4; j++) {
        m->moves[j] = slot->moves[j];
    }
    if (is_party_mon) {
        m->level = slot->level;
        for (int j = 0; j < 4; j++) {
            m->pp[j] = slot->pp[j];
        }
        m->current_hp = slot->hp;
        m->max_hp = slot->max_hp;
        m->attack = slot->attack;
        m->defense = slot->defense;
        m->speed = slot->speed;
        m->sp_attack = slot->sp_attack;
        m->sp_defense = slot->sp_defense;
        m->status_condition = slot->status;
    }
}

PcBoxAvailability pokemon_read_pc_box_gba(
    DualDexGbaReadFn read, void* user, GbaGameId game_id, int box_index, PcBoxRawSnapshot* out
) {
    if (!out) return PC_BOX_UNREADABLE;
    memset(out, 0, sizeof(*out));
    const GameMemoryConfig* config = pokemon_get_game_config(game_id);
    if (!config ||
        (!config->pokemon_storage_ptr_gba_address && !config->pokemon_storage_base_gba_address)) {
        return PC_BOX_UNSUPPORTED;
    }
    if (!read || box_index < -1 || box_index >= config->pc_box_count) return PC_BOX_UNREADABLE;

    const uint32_t ewram_end = DUALDEX_GBA_EWRAM_BASE + DUALDEX_GBA_EWRAM_SIZE;
    const uint32_t size = config->pokemon_storage_size;
    const uint32_t window = config->pokemon_storage_aslr_range;
    const bool has_pointer = (config->pokemon_storage_ptr_gba_address != 0);
    const bool is_cfru_compressed = (config->pc_box_mon_stride == PC_BOX_CFRU_COMPRESSED_BYTES);
    const bool is_expansion = (config->storage_layout == PKMN_STORAGE_EXPANSION);
    const bool is_rowe_box = (config->storage_layout == PKMN_STORAGE_ROWE_76 &&
                              config->pc_box_mon_stride == ROWE_RAW_BOX_SLOT_BYTES);
    const size_t box_bytes = (size_t)config->pc_box_slots * config->pc_box_mon_stride;
    if (!size || size > DUALDEX_GBA_EWRAM_SIZE ||
        (has_pointer ? (window < 4) : (window != 0)) ||
        !config->pc_box_slots || config->pc_box_slots > DUALDEX_PC_BOX_MAX_SLOTS ||
        config->pc_box_current_offset >= config->pc_box_mons_offset) return PC_BOX_UNREADABLE;

    if (is_cfru_compressed) {
        const bool is_cfru_layout = config->storage_layout == PKMN_STORAGE_CFRU ||
                                    config->storage_layout == PKMN_STORAGE_CFRU_UNVERIFIED;
        if (!is_cfru_layout || window != 4) return PC_BOX_UNREADABLE;
    } else if (is_rowe_box) {
        const uint64_t mons_end = (uint64_t)config->pc_box_mons_offset + config->pc_box_count * box_bytes;
        if (mons_end > size ||
            config->pc_box_segment1_start_box || config->pc_box_segment1_gba_address ||
            config->pc_box_segment2_start_box || config->pc_box_segment2_gba_address ||
            config->pc_box_segment3_start_box || config->pc_box_segment3_gba_address) {
            return PC_BOX_UNREADABLE;
        }
    } else {
        const uint64_t mons_end = (uint64_t)config->pc_box_mons_offset + config->pc_box_count * box_bytes;
        if (config->pc_box_mon_stride != PC_BOX_MON_BYTES || mons_end > size ||
            config->pc_box_segment1_start_box || config->pc_box_segment1_gba_address ||
            config->pc_box_segment2_start_box || config->pc_box_segment2_gba_address ||
            config->pc_box_segment3_start_box || config->pc_box_segment3_gba_address) {
            return PC_BOX_UNREADABLE;
        }
        if (is_expansion &&
            (config->pc_box_species_info_gba_address ||
             config->pc_box_species_dex_gba_address ||
             config->pc_box_rev1_rom_shift)) {
            return PC_BOX_UNREADABLE;
        }
    }

    uint32_t base = config->pokemon_storage_base_gba_address;
    if (has_pointer) {
        uint8_t ptr[4];
        if (!read(user, config->pokemon_storage_ptr_gba_address, ptr, sizeof(ptr))) return PC_BOX_UNREADABLE;
        base = read32_le(ptr);
        const uint32_t window_start = config->pokemon_storage_base_gba_address;
        if (base < DUALDEX_GBA_EWRAM_BASE || base > ewram_end - size || (base & 3u) ||
            base < window_start || base - window_start > window - 4) return PC_BOX_UNREADABLE;
    } else {
        if (base < DUALDEX_GBA_EWRAM_BASE || base > ewram_end - size || (base & 3u)) {
            return PC_BOX_UNREADABLE;
        }
    }

    uint8_t current;
    if (!read(user, base + config->pc_box_current_offset, &current, 1) ||
        current >= config->pc_box_count) return PC_BOX_UNREADABLE;
    if (box_index == -1) box_index = current;

    uint32_t address = 0;
    if (is_cfru_compressed) {
        if (!resolve_cfru_pc_box_address(config, base, (uint8_t)box_index, box_bytes, &address)) {
            return PC_BOX_UNREADABLE;
        }
    } else {
        address = base + config->pc_box_mons_offset + (uint32_t)(box_index * box_bytes);
    }

    _Alignas(4) uint8_t raw[DUALDEX_PC_BOX_MAX_SLOTS * PC_BOX_MON_BYTES];
    if (box_bytes > sizeof(raw) || !read(user, address, raw, box_bytes)) return PC_BOX_UNREADABLE;

    out->box_index = (uint8_t)box_index;
    out->box_count = config->pc_box_count;
    out->current_box = current;
    out->slot_count = config->pc_box_slots;

    uint8_t revision = 0;
    bool read_revision = !is_cfru_compressed && !is_rowe_box && config->pc_box_rev1_rom_shift != 0;
    for (uint8_t i = 0; i < out->slot_count; i++) {
        ParsedPokemon mon;
        if (is_cfru_compressed) {
            _Alignas(4) uint8_t decompressed[PC_BOX_MON_BYTES];
            decompress_cfru_box_mon(raw + (size_t)i * PC_BOX_CFRU_COMPRESSED_BYTES, decompressed);
            if (!pokemon_parse_single_layout(decompressed, false, config->storage_layout, &mon) ||
                (decompressed[0x13] & 1u)) continue; // BoxPokemon.isBadEgg
            PcBoxRawSlot* slot = &out->slots[i];
            slot->mon = mon;
            slot->national_dex = 0; // Resolved via CFRU data pack by raw species ID.
            slot->ability_id = -1;
            slot->growth_rate = -1;
            continue;
        }

        if (is_rowe_box) {
            const uint8_t* slot_bytes = raw + (size_t)i * ROWE_RAW_BOX_SLOT_BYTES;
            RoweRawSlot raw_slot;
            if (!rowe_raw_decode_box_slot(slot_bytes, ROWE_RAW_BOX_SLOT_BYTES, &raw_slot) ||
                raw_slot.species == 0 || raw_slot.species >= 1960) {
                continue;
            }
            PcBoxRawSlot* slot = &out->slots[i];
            populate_parsed_from_rowe_slot(&raw_slot, false, &slot->mon);
            slot->national_dex = 0; // Resolved via R.O.W.E. data pack by raw species ID.
            slot->ability_id = -1;
            slot->growth_rate = -1;
            continue;
        }

        const uint8_t* slot_bytes = raw + (size_t)i * PC_BOX_MON_BYTES;
        if (!pokemon_parse_single_layout(slot_bytes, false, config->storage_layout, &mon) ||
            (slot_bytes[0x13] & 1u) || // BoxPokemon.isBadEgg
            (!is_expansion && ((mon.species > 251 && mon.species < 277) || mon.species > GEN3_LAST_SPECIES))) continue;
        PcBoxRawSlot* slot = &out->slots[i];
        slot->mon = mon;
        slot->national_dex = (!is_expansion && mon.species <= 251) ? mon.species : 0;
        slot->ability_id = -1;
        slot->growth_rate = -1;
        // Both FireRed revisions share RAM addresses. Only their ROM tables moved.
        if (read_revision) {
            if (!read(user, 0x080000BCu, &revision, 1)) revision = 0xFF;
            read_revision = false;
        }
        if (revision <= 1 && config->pc_box_species_info_gba_address &&
            config->pc_box_species_dex_gba_address && mon.ability_slot_known && mon.ability_slot < 2) {
            read_pc_box_species(read, user, config, revision * config->pc_box_rev1_rom_shift, slot);
        }
    }
    return PC_BOX_AVAILABLE;
}

typedef struct {
    uint16_t offset;
    uint8_t capacity;
} BagPocketLayout;

typedef struct {
    uint32_t sb1_ptr_addr;
    uint32_t sb2_ptr_addr;
    uint32_t sb1_size;
    uint32_t sb2_size;
    uint16_t key_offset;
    uint16_t money_offset;
    uint16_t flags_offset;
    uint16_t first_badge_flag;
    BagPocketLayout pockets[BAG_POCKET_COUNT];
} VanillaSaveLayout;

// Offsets and sizes from pret/pokefirered and pret/pokeemerald include/global.h,
// flags from include/constants/flags.h, and pointer addresses from the symbols branches.
static const VanillaSaveLayout* vanilla_save_layout_for_game(int game_id) {
    static const VanillaSaveLayout firered = {
        .sb1_ptr_addr = 0x03005008u, .sb2_ptr_addr = 0x0300500Cu,
        .sb1_size = 0x3D68u, .sb2_size = 0xF24u,
        .key_offset = 0xF20u, .money_offset = 0x290u,
        .flags_offset = 0xEE0u, .first_badge_flag = 0x820u,
        .pockets = {
            [BAG_POCKET_ITEMS] = {0x310u, 42},
            [BAG_POCKET_KEY_ITEMS] = {0x3B8u, 30},
            [BAG_POCKET_POKE_BALLS] = {0x430u, 13},
            [BAG_POCKET_TMS_HMS] = {0x464u, 58},
            [BAG_POCKET_BERRIES] = {0x54Cu, 43},
        },
    };
    static const VanillaSaveLayout emerald = {
        .sb1_ptr_addr = 0x03005D8Cu, .sb2_ptr_addr = 0x03005D90u,
        .sb1_size = 0x3D88u, .sb2_size = 0xF2Cu,
        .key_offset = 0xACu, .money_offset = 0x490u,
        .flags_offset = 0x1270u, .first_badge_flag = 0x867u,
        .pockets = {
            [BAG_POCKET_ITEMS] = {0x560u, 30},
            [BAG_POCKET_KEY_ITEMS] = {0x5D8u, 30},
            [BAG_POCKET_POKE_BALLS] = {0x650u, 16},
            [BAG_POCKET_TMS_HMS] = {0x690u, 64},
            [BAG_POCKET_BERRIES] = {0x790u, 46},
        },
    };
    switch (game_id) {
        case GAME_FIRERED: return &firered;
        case GAME_EMERALD: return &emerald;
        default: return NULL;
    }
}

typedef struct {
    uint32_t sb1_seen1_off;
    uint32_t sb1_seen2_off;
    uint32_t sb1_nat_flag_byte_off;
    uint8_t  sb1_nat_flag_mask;
    uint32_t sb1_nat_var_off;
    uint16_t nat_var_val;
    uint32_t sb2_owned_off;
    uint32_t sb2_seen_off;
    uint32_t sb2_nat_magic_off;
    uint8_t  nat_magic_val;
    uint32_t dex_bytes;
    int      max_dex_entries;
} PokedexLayout;

static bool pokedex_layout_for_game(GbaGameId game_id, PokedexLayout* out_layout) {
    if (!out_layout) return false;
    switch (game_id) {
        case GAME_FIRERED:
            out_layout->sb1_seen1_off         = 0x05F8u;
            out_layout->sb1_seen2_off         = 0x3A18u;
            out_layout->sb1_nat_flag_byte_off = 0x0FE8u; // SB1.flags(0xEE0) + (FLAG_SYS_NATIONAL_DEX(0x840) >> 3)
            out_layout->sb1_nat_flag_mask     = 0x01u;   // bit (0x840 & 7)
            out_layout->sb1_nat_var_off       = 0x109Cu; // SB1.vars(0x1000) + (VAR_NATIONAL_DEX(0x404E) - 0x4000) * 2
            out_layout->nat_var_val           = 0x6258u; // pokefirered src/event_data.c EnableNationalPokedex/IsNationalPokedexEnabled
            out_layout->sb2_owned_off         = 0x0028u;
            out_layout->sb2_seen_off          = 0x005Cu;
            out_layout->sb2_nat_magic_off     = 0x001Bu;
            out_layout->nat_magic_val         = 0xB9u;
            out_layout->dex_bytes             = 52u;
            out_layout->max_dex_entries       = 386;
            return true;
        case GAME_EMERALD:
            out_layout->sb1_seen1_off         = 0x0988u;
            out_layout->sb1_seen2_off         = 0x3B24u;
            out_layout->sb1_nat_flag_byte_off = 0x1382u; // SB1.flags(0x1270) + (FLAG_SYS_NATIONAL_DEX(0x896) >> 3)
            out_layout->sb1_nat_flag_mask     = 0x40u;   // bit (0x896 & 7) == 6
            out_layout->sb1_nat_var_off       = 0x1428u; // SB1.vars(0x139C) + (VAR_NATIONAL_DEX(0x4046) - 0x4000) * 2
            out_layout->nat_var_val           = 0x0302u;
            out_layout->sb2_owned_off         = 0x0028u;
            out_layout->sb2_seen_off          = 0x005Cu;
            out_layout->sb2_nat_magic_off     = 0x001Au;
            out_layout->nat_magic_val         = 0xDAu;
            out_layout->dex_bytes             = 52u;
            out_layout->max_dex_entries       = 386;
            return true;
        default:
            return false;
    }
}

static bool save_block_ptr_valid_in_ewram(uint32_t base, uint32_t required_span) {
    if ((base & 3u) != 0u) return false;
    if (required_span == 0u || required_span > DUALDEX_GBA_EWRAM_SIZE) return false;
    const uint32_t ewram_start = DUALDEX_GBA_EWRAM_BASE;
    const uint32_t ewram_end = DUALDEX_GBA_EWRAM_BASE + DUALDEX_GBA_EWRAM_SIZE;
    return base >= ewram_start && base <= ewram_end - required_span;
}

static const uint8_t* resolve_vanilla_save_block(
    const uint8_t* ewram, size_t ewram_size,
    const uint8_t* iwram, size_t iwram_size,
    uint32_t ptr_addr, uint32_t block_size
) {
    if (!iwram || !ewram || ptr_addr < DUALDEX_GBA_IWRAM_BASE) return NULL;
    const size_t ptr_offset = ptr_addr - DUALDEX_GBA_IWRAM_BASE;
    if (ptr_offset > DUALDEX_GBA_IWRAM_SIZE - 4u ||
        ptr_offset > iwram_size || iwram_size - ptr_offset < 4u) {
        return NULL;
    }
    const uint32_t base = read32_le(iwram + ptr_offset);
    if (!save_block_ptr_valid_in_ewram(base, block_size)) return NULL;
    const size_t offset = base - DUALDEX_GBA_EWRAM_BASE;
    if (offset > ewram_size || block_size > ewram_size - offset) return NULL;
    return ewram + offset;
}

static bool resolve_vanilla_save_blocks(
    const uint8_t* ewram, size_t ewram_size,
    const uint8_t* iwram, size_t iwram_size,
    const VanillaSaveLayout* layout, const uint8_t** sb1, const uint8_t** sb2
) {
    if (!layout) return false;
    *sb1 = resolve_vanilla_save_block(ewram, ewram_size, iwram, iwram_size,
                                      layout->sb1_ptr_addr, layout->sb1_size);
    *sb2 = resolve_vanilla_save_block(ewram, ewram_size, iwram, iwram_size,
                                      layout->sb2_ptr_addr, layout->sb2_size);
    return *sb1 && *sb2 &&
           (*sb1 + layout->sb1_size <= *sb2 || *sb2 + layout->sb2_size <= *sb1);
}

static bool validate_vanilla_save_header(
    const uint8_t* sb1,
    const uint8_t* sb2,
    const VanillaSaveLayout* layout,
    TrainerCardData* out_card
) {
    TrainerCardData card = {0};
    const size_t encoded_name_size = 8;
    if (!memchr(sb2, 0xFF, encoded_name_size)) return false;
    const size_t name_length = pokemon_decode_string(sb2, encoded_name_size,
                                                     card.player_name, sizeof(card.player_name));
    if (strspn(card.player_name, " ") == name_length) return false;

    card.player_gender = sb2[0x08];
    card.trainer_id = read16_le(sb2 + 0x0A);
    card.secret_id = read16_le(sb2 + 0x0C);
    card.play_hours = read16_le(sb2 + 0x0E);
    card.play_minutes = sb2[0x10];
    card.play_seconds = sb2[0x11];
    card.money = read32_le(sb1 + layout->money_offset) ^ read32_le(sb2 + layout->key_offset);
    if (card.player_gender > 1 || card.play_minutes >= 60 || card.play_seconds >= 60 ||
        card.money > 999999u) {
        return false;
    }
    if (out_card) *out_card = card;
    return true;
}

bool pokemon_read_trainer_card(
    const uint8_t* ewram, size_t ewram_size,
    const uint8_t* iwram, size_t iwram_size,
    int game_id, TrainerCardData* out
) {
    if (!out) return false;
    memset(out, 0, sizeof(*out));
    const VanillaSaveLayout* layout = vanilla_save_layout_for_game(game_id);
    const uint8_t *sb1, *sb2;
    if (!resolve_vanilla_save_blocks(ewram, ewram_size, iwram, iwram_size,
                                     layout, &sb1, &sb2)) {
        return false;
    }

    TrainerCardData card = {0};
    if (!validate_vanilla_save_header(sb1, sb2, layout, &card)) {
        return false;
    }

    const uint8_t* flags = sb1 + layout->flags_offset;
    for (unsigned i = 0; i < 8; i++) {
        const unsigned flag = layout->first_badge_flag + i;
        if ((flags[flag / 8u] & (1u << (flag % 8u))) != 0u) {
            card.badge_bits |= (uint16_t)(1u << i);
            card.badge_count++;
        }
    }
    card.valid = true;
    *out = card;
    return true;
}

bool pokemon_read_bag(
    const uint8_t* ewram, size_t ewram_size,
    const uint8_t* iwram, size_t iwram_size,
    int game_id, BagData* out
) {
    if (!out) return false;
    memset(out, 0, sizeof(*out));
    const VanillaSaveLayout* layout = vanilla_save_layout_for_game(game_id);
    const uint8_t *sb1, *sb2;
    if (!resolve_vanilla_save_blocks(ewram, ewram_size, iwram, iwram_size,
                                     layout, &sb1, &sb2)) {
        return false;
    }
    // Reject zero-filled / uninitialized SaveBlock RAM consistently with Trainer Card validation.
    if (!validate_vanilla_save_header(sb1, sb2, layout, NULL)) {
        return false;
    }

    BagData bag = {0};
    const uint16_t key = (uint16_t)read32_le(sb2 + layout->key_offset);
    for (size_t pocket = 0; pocket < BAG_POCKET_COUNT; pocket++) {
        const BagPocketLayout* spec = &layout->pockets[pocket];
        for (size_t i = 0; i < spec->capacity; i++) {
            const uint8_t* slot = sb1 + spec->offset + i * 4u;
            const uint16_t item = read16_le(slot);
            if (item == 0) continue;
            const uint16_t quantity = read16_le(slot + 2) ^ key;
            if (item > 0x178u || quantity == 0 || quantity > 999u) return false;
            bag.pockets[pocket][bag.pocket_counts[pocket]++] = (BagSlotData){item, quantity};
        }
    }
    bag.valid = true;
    *out = bag;
    return true;
}

static int pokedex_popcount_bits(const uint8_t* bits, int max_entries) {
    int count = 0;
    for (int i = 0; i < max_entries; i++) {
        if ((bits[i >> 3] & (uint8_t)(1u << (i & 7))) != 0u) {
            count++;
        }
    }
    return count;
}

int pokemon_read_pokedex_gba(
    DualDexGbaReadFn read,
    void* user,
    const GameMemoryConfig* cfg,
    PokedexSnapshot* out
) {
    if (!out) return 0;
    memset(out, 0, sizeof(*out));
    if (!read || !config_is_usable(cfg)) return 0;

    const VanillaSaveLayout* save_layout = vanilla_save_layout_for_game(cfg->game_id);
    PokedexLayout layout;
    if (!save_layout || !pokedex_layout_for_game(cfg->game_id, &layout)) {
        return 0;
    }
    if (layout.dex_bytes == 0u || layout.dex_bytes > DUALDEX_POKEDEX_MAX_BYTES ||
        layout.max_dex_entries <= 0 ||
        (uint32_t)layout.max_dex_entries > layout.dex_bytes * 8u) {
        return 0;
    }

    uint32_t sb1_needed = layout.sb1_seen1_off + layout.dex_bytes;
    if (layout.sb1_seen2_off + layout.dex_bytes > sb1_needed) {
        sb1_needed = layout.sb1_seen2_off + layout.dex_bytes;
    }
    if (layout.sb1_nat_flag_byte_off + 1u > sb1_needed) {
        sb1_needed = layout.sb1_nat_flag_byte_off + 1u;
    }
    if (layout.sb1_nat_var_off + 2u > sb1_needed) {
        sb1_needed = layout.sb1_nat_var_off + 2u;
    }
    uint32_t sb2_needed = layout.sb2_owned_off + layout.dex_bytes;
    if (layout.sb2_seen_off + layout.dex_bytes > sb2_needed) {
        sb2_needed = layout.sb2_seen_off + layout.dex_bytes;
    }
    if (layout.sb2_nat_magic_off + 1u > sb2_needed) {
        sb2_needed = layout.sb2_nat_magic_off + 1u;
    }

    uint8_t ptr_raw[4];
    if (!read(user, save_layout->sb1_ptr_addr, ptr_raw, sizeof(ptr_raw))) return 0;
    const uint32_t sb1_base = read32_le(ptr_raw);
    if (!read(user, save_layout->sb2_ptr_addr, ptr_raw, sizeof(ptr_raw))) return 0;
    const uint32_t sb2_base = read32_le(ptr_raw);

    if (!save_block_ptr_valid_in_ewram(sb1_base, sb1_needed) ||
        !save_block_ptr_valid_in_ewram(sb2_base, sb2_needed)) {
        return 0;
    }

    uint8_t owned[DUALDEX_POKEDEX_MAX_BYTES];
    uint8_t seen[DUALDEX_POKEDEX_MAX_BYTES];
    uint8_t seen1[DUALDEX_POKEDEX_MAX_BYTES];
    uint8_t seen2[DUALDEX_POKEDEX_MAX_BYTES];
    uint8_t nat_magic = 0u;
    uint8_t nat_flag_byte = 0u;
    uint8_t nat_var_raw[2] = {0u, 0u};

    if (!read(user, sb2_base + layout.sb2_owned_off, owned, layout.dex_bytes) ||
        !read(user, sb2_base + layout.sb2_seen_off, seen, layout.dex_bytes) ||
        !read(user, sb1_base + layout.sb1_seen1_off, seen1, layout.dex_bytes) ||
        !read(user, sb1_base + layout.sb1_seen2_off, seen2, layout.dex_bytes) ||
        !read(user, sb2_base + layout.sb2_nat_magic_off, &nat_magic, 1u) ||
        !read(user, sb1_base + layout.sb1_nat_flag_byte_off, &nat_flag_byte, 1u) ||
        !read(user, sb1_base + layout.sb1_nat_var_off, nat_var_raw, sizeof(nat_var_raw))) {
        return 0;
    }

    // Anti-cheat invariant: SaveBlock2 seen must match both SaveBlock1 mirror copies.
    if (memcmp(seen, seen1, layout.dex_bytes) != 0 ||
        memcmp(seen, seen2, layout.dex_bytes) != 0) {
        return 0;
    }

    // Structural invariant: caught must be a subset of seen across every byte.
    for (uint32_t i = 0; i < layout.dex_bytes; i++) {
        if ((owned[i] & (uint8_t)(~seen[i])) != 0u) {
            return 0;
        }
    }

    memcpy(out->seen_bits, seen, layout.dex_bytes);
    memcpy(out->caught_bits, owned, layout.dex_bytes);

    // Clear trailing padding bits beyond max_dex_entries so stored bits match counts exactly.
    const uint32_t full_bytes = (uint32_t)layout.max_dex_entries / 8u;
    const uint32_t rem_bits = (uint32_t)layout.max_dex_entries % 8u;
    if (full_bytes < layout.dex_bytes) {
        if (rem_bits > 0u) {
            const uint8_t mask = (uint8_t)((1u << rem_bits) - 1u);
            out->seen_bits[full_bytes] &= mask;
            out->caught_bits[full_bytes] &= mask;
            for (uint32_t i = full_bytes + 1u; i < layout.dex_bytes; i++) {
                out->seen_bits[i] = 0u;
                out->caught_bits[i] = 0u;
            }
        } else {
            for (uint32_t i = full_bytes; i < layout.dex_bytes; i++) {
                out->seen_bits[i] = 0u;
                out->caught_bits[i] = 0u;
            }
        }
    }

    const uint16_t nat_var = read16_le(nat_var_raw);
    const bool nat_unlocked = (nat_magic == layout.nat_magic_val) &&
                              ((nat_flag_byte & layout.sb1_nat_flag_mask) != 0u) &&
                              (nat_var == layout.nat_var_val);

    out->valid = 1;
    out->max_dex_entries = layout.max_dex_entries;
    out->national_dex_unlocked = nat_unlocked ? 1 : 0;
    out->seen_count = pokedex_popcount_bits(out->seen_bits, layout.max_dex_entries);
    out->caught_count = pokedex_popcount_bits(out->caught_bits, layout.max_dex_entries);
    return 1;
}

static uint32_t s_cached_player_party_offset = 0;
static uint32_t s_cached_enemy_party_offset = 0;

/**
 * Last observed battle lifecycle.
 *
 * This one cached value exists for a single reason: to detect a battle-exit edge so that every
 * battle-derived cache is cleared the moment the battle ends, even though the readers that
 * consume those caches are called from a different entry point than the lifecycle probe. It is
 * overwritten by every observation and is fully cleared by pokemon_reader_reset(), so it can
 * never outlive the battle or the ROM it belongs to.
 */
static BattleLifecycleState s_last_battle_lifecycle = BATTLE_LIFECYCLE_UNKNOWN;

void pokemon_reader_reset(void) {
    s_cached_player_party_offset = 0;
    s_cached_enemy_party_offset = 0;
    s_last_battle_lifecycle = BATTLE_LIFECYCLE_UNKNOWN;
}

/**
 * Drop every battle-derived cache. Called on a battle-exit edge, and from
 * pokemon_reader_reset() through the reset above. The player-party cache is deliberately NOT
 * cleared here: it is not battle-derived, and clearing it would make the location reader and
 * the vanilla enemy path lose their anchor for a frame.
 */
static void clear_battle_derived_cache(void) {
    s_cached_enemy_party_offset = 0;
}

// ---------------------------------------------------------------------------
// Authoritative battle state
//
// DualDex previously answered "are we in a battle?" by testing whether
// gBattleMons[0].species looked plausible. That word is EWRAM .bss: it is not cleared when a
// battle ends, so it can still hold the previous opponent after returning to the overworld, and
// "slot 0" was then inferred from nothing but that coincidence.
//
// The readers below use the upstream battle state itself:
//   * `gMain.inBattle` (IWRAM) is set by the engine in CB2_InitBattleInternal() and cleared in
//     ReturnFromBattleToOverworld()/FreeRestoreBattleData(): it is the lifecycle signal.
//   * `gBattlersCount` is 2 or 4 once the battle controllers are initialised and 0 otherwise.
//   * `gBattlerPositions[battler]` gives the side (bit 1) and flank (bit 2) of each battler.
//   * `gBattlerPartyIndexes[battler]` gives that battler's slot in its own side's party.
//   * `gAbsentBattlerFlags` marks battlers that are not present at all.
//
// Any inconsistency between those (an unreadable region, a count outside {2,4}, a party index
// outside the authoritative count, a side/position that contradicts the battler count) resolves
// to UNKNOWN. Unknown is a first-class answer: it is never converted to slot 0.
// ---------------------------------------------------------------------------

/**
 * EWRAM-relative offset of `gBattlerPartyIndexes`, or 0 when the layout cannot supply it.
 *
 * Layouts that carry compiled symbol evidence declare `battler_party_indexes_offset` directly.
 * The remaining layouts fall back to the historical `gBattleMons - 24` back-off that shipped
 * before any symbol evidence existed: it is retained ONLY so that FireRed/Emerald behaviour is
 * unchanged, is never applied to a layout that declares the symbol (Heart & Soul 2.0.5 declares
 * it, and on 2.0.5 the real distance is 732 bytes, not 24), and is explicitly unverified for
 * the vanilla games.
 */
#define LEGACY_BATTLER_PARTY_INDEXES_BACKOFF 24u

static uint32_t battler_party_indexes_offset(const GameMemoryConfig* config) {
    if (!config) return 0;
    if (config->battler_party_indexes_offset != 0) return config->battler_party_indexes_offset;
    if (config->battle_mons_offset >= LEGACY_BATTLER_PARTY_INDEXES_BACKOFF) {
        return config->battle_mons_offset - LEGACY_BATTLER_PARTY_INDEXES_BACKOFF;
    }
    return 0;
}

static uint32_t battler_positions_offset(const GameMemoryConfig* config) {
    if (!config) return 0;
    return config->battler_positions_offset;
}

static uint32_t absent_battler_flags_offset(const GameMemoryConfig* config) {
    if (!config) return 0;
    return config->absent_battler_flags_offset;
}

/**
 * Battle shape from the exact compiled flags.
 *
 * Everything that a single-opponent surface cannot describe — multi battles, in-game partners,
 * two-opponent battles and link battles — is reported as MULTI_OR_PARTNER, never reduced to one
 * enemy. The classification is deliberately flag-driven rather than derived from the number of
 * living opponents.
 */
static BattleKind classify_battle_kind(uint32_t flags, uint8_t battlers_count) {
    // H&S 2.0.5 include/constants/battle.h:
    //   BATTLE_TYPE_DOUBLE              (1 << 0)
    //   BATTLE_TYPE_LINK                (1 << 1)
    //   BATTLE_TYPE_TRAINER             (1 << 3)
    //   BATTLE_TYPE_MULTI               (1 << 6)
    //   BATTLE_TYPE_TWO_OPPONENTS       (1 << 15)
    //   BATTLE_TYPE_INGAME_PARTNER      (1 << 22)
    const uint32_t BATTLE_TYPE_DOUBLE = 1u << 0;
    const uint32_t BATTLE_TYPE_LINK = 1u << 1;
    const uint32_t BATTLE_TYPE_TRAINER = 1u << 3;
    const uint32_t BATTLE_TYPE_MULTI = 1u << 6;
    const uint32_t BATTLE_TYPE_TWO_OPPONENTS = 1u << 15;
    const uint32_t BATTLE_TYPE_INGAME_PARTNER = 1u << 22;
    const uint32_t MULTI_MASK = BATTLE_TYPE_MULTI | BATTLE_TYPE_TWO_OPPONENTS |
                                BATTLE_TYPE_INGAME_PARTNER | BATTLE_TYPE_LINK;

    if (battlers_count == 2) {
        if (flags & MULTI_MASK) return BATTLE_KIND_MULTI_OR_PARTNER;
        if (flags & BATTLE_TYPE_DOUBLE) return BATTLE_KIND_UNKNOWN; // inconsistent with 2 battlers
        return (flags & BATTLE_TYPE_TRAINER) ? BATTLE_KIND_TRAINER_SINGLE : BATTLE_KIND_WILD_SINGLE;
    }

    if (battlers_count == DUALDEX_MAX_BATTLERS) {
        if (flags & MULTI_MASK) return BATTLE_KIND_MULTI_OR_PARTNER;
        if (flags & BATTLE_TYPE_DOUBLE) return BATTLE_KIND_DOUBLES;
        return BATTLE_KIND_UNKNOWN; // four battlers without a doubles/multi flag
    }

    return BATTLE_KIND_UNKNOWN;
}

static bool read_gba_u8(DualDexGbaReadFn read, void* user, uint32_t address, uint8_t* out) {
    if (!read || !out) return false;
    return read(user, address, out, 1);
}

/**
 * Read the engine's own `gMain.inBattle` flag.
 *
 * Both the struct base and the byte offset are declared per layout. The read goes through the
 * caller's bounds-checked absolute-address reader, so an unmapped IWRAM fails closed rather
 * than being satisfied by an EWRAM alias.
 */
static bool read_main_in_battle(
    DualDexGbaReadFn read,
    void* user,
    const GameMemoryConfig* config,
    bool* out_value,
    bool* out_readable
) {
    if (out_readable) *out_readable = false;
    if (!out_value) return false;
    *out_value = false;

    if (!config || !read) return false;
    if (config->main_struct_gba_address == 0) return false;
    if (config->main_in_battle_byte_offset >= 0x1000) return false; // structurally impossible
    if (config->main_in_battle_bit > 7) return false;

    uint8_t byte = 0;
    uint32_t address = config->main_struct_gba_address + config->main_in_battle_byte_offset;
    if (!read_gba_u8(read, user, address, &byte)) return false;

    *out_value = (byte & (uint8_t)(1u << config->main_in_battle_bit)) != 0;
    if (out_readable) *out_readable = true;
    return true;
}

/**
 * True when the layout declares `gMain.inBattle`, i.e. an authoritative lifecycle gate exists.
 *
 * Only such a layout is allowed to report ACTIVE/INACTIVE. A layout without the gate falls back to
 * the historical EWRAM-only reading, which is exactly the behaviour FireRed/Emerald shipped with.
 */
static bool layout_declares_lifecycle_gate(const GameMemoryConfig* config) {
    return config != NULL &&
           config->main_struct_gba_address != 0 &&
           config->main_in_battle_byte_offset != 0;
}

/**
 * CFRU ROMs other than Unbound whose live Singles battle was captured on two boots
 * (docs/CFRU_LIVE_BATTLE_EVIDENCE.md). Like Unbound, their enemy count byte stays zero for the
 * whole battle, so occupancy comes from mapped opponent battlers. Returns the one captured
 * gBattleTypeFlags value for the ROM, or 0. Every other mode keeps an empty enemy snapshot
 * (ACTIVE_ENEMY_UNKNOWN while a battle is active) until it is captured.
 */
static bool cfru_is_sibling_battle_layout(const GameMemoryConfig* config) {
    if (!config) return false;
    return config->game_id == GAME_RADICAL_RED ||
           config->game_id == GAME_GS_CHRONICLES ||
           config->game_id == GAME_POKEMON_ODYSSEY;
}

static bool cfru_captured_single_flags_match(const GameMemoryConfig* config, uint32_t battle_type_flags) {
    if (!config) return false;
    switch (config->game_id) {
        case GAME_RADICAL_RED:
            return battle_type_flags == 0x4u || battle_type_flags == 0xCu; // wild single & trainer single
        case GAME_GS_CHRONICLES:
            return battle_type_flags == 0x4u; // wild single
        case GAME_POKEMON_ODYSSEY:
            return battle_type_flags == 0x4u; // wild single
        default:
            return false;
    }
}

/**
 * Read the compiled battle globals needed for a lifecycle decision.
 *
 * Ordering matters: `gMain.inBattle` is read first because when the engine says it is not in a
 * battle, nothing else in the snapshot may be interpreted. `gBattlersCount` is only trusted when
 * it is a value the engine itself can produce (2 for singles, MAX_BATTLERS_COUNT for doubles),
 * which also means a partially initialised battle is never mistaken for a live one.
 *
 * When the layout declares the authoritative IWRAM flag and it cannot be read, the snapshot is
 * UNKNOWN and nothing else in it may be interpreted: unreadable `gMain.inBattle` is
 * indistinguishable from any of "not in battle", "initializing", "active" or "tearing down", so
 * a battle-like EWRAM snapshot must not be promoted to ACTIVE on its own.
 */
static bool read_battle_globals(
    DualDexGbaReadFn read,
    void* user,
    const uint8_t* ewram,
    size_t ewram_size,
    const GameMemoryConfig* config,
    BattleStateRaw* out
) {
    if (!config || !out) return false;
    if (!ewram || ewram_size == 0) return false;

    memset(out, 0, sizeof(*out));
    out->lifecycle = BATTLE_LIFECYCLE_UNKNOWN;
    out->kind = BATTLE_KIND_UNKNOWN;
    for (int i = 0; i < DUALDEX_MAX_BATTLERS; i++) {
        out->party_index[i] = -1;
        out->position[i] = 0xFF;
    }

    const uint32_t count_off = config->battlers_count_offset;
    const uint32_t type_off = config->battle_type_flags_offset;
    const uint32_t outcome_off = config->battle_outcome_offset;
    if (count_off == 0 || count_off >= ewram_size) return false;
    if (type_off == 0 || type_off + 4 > ewram_size) return false;
    if (outcome_off == 0 || outcome_off >= ewram_size) return false;

    read_main_in_battle(read, user, config, &out->in_battle_flag, &out->in_battle_flag_readable);

    out->battlers_count = ewram[count_off];
    out->battle_type_flags = read32_le(ewram + type_off);
    out->battle_outcome = ewram[outcome_off];
    out->counters_readable = true;

    // When this layout declares the authoritative gate and it is unavailable, the answer is
    // UNKNOWN. The EWRAM globals below look perfectly battle-shaped during a real battle, so
    // interpreting them here is precisely how a stale opponent would be resurrected.
    if (layout_declares_lifecycle_gate(config) && !out->in_battle_flag_readable) {
        out->lifecycle = BATTLE_LIFECYCLE_UNKNOWN;
        out->kind = BATTLE_KIND_UNKNOWN;
        return true;
    }

    // The engine's own flag is the lifecycle authority.
    if (out->in_battle_flag_readable && !out->in_battle_flag) {
        out->lifecycle = BATTLE_LIFECYCLE_INACTIVE;
        out->kind = BATTLE_KIND_NONE;
        return true;
    }

    if (out->battlers_count != 2 && out->battlers_count != DUALDEX_MAX_BATTLERS) {
        // Either the engine has taken over but the controllers are not set up yet, or the flag
        // was unreadable and the count does not describe a battle. Both are transitions.
        out->lifecycle = BATTLE_LIFECYCLE_INITIALIZING;
        out->kind = BATTLE_KIND_UNKNOWN;
        return true;
    }

    if (out->battle_outcome != 0 && config->game_id != GAME_UNBOUND) {
        // An outcome is recorded as soon as the battle engine decides it, while teardown is still
        // in progress. Reporting ENDING keeps the previous opponent off screen during teardown.
        out->lifecycle = BATTLE_LIFECYCLE_ENDING;
        out->kind = BATTLE_KIND_UNKNOWN;
        return true;
    }

    // Positions and party indexes are only meaningful per battler, so they are read per battler
    // and validated against the authoritative party bounds by the caller.
    const uint32_t pos_off = battler_positions_offset(config);
    const uint32_t idx_off = battler_party_indexes_offset(config);
    const uint32_t absent_off = absent_battler_flags_offset(config);

    if (pos_off != 0 && pos_off + out->battlers_count <= ewram_size) {
        out->positions_readable = true;
        for (uint8_t b = 0; b < out->battlers_count; b++) {
            uint8_t pos = ewram[pos_off + b];
            out->position[b] = pos;
            // B_POSITION_ABSENT and anything past MAX_POSITION_COUNT cannot come from a battler
            // the engine is actually using.
            if (pos >= DUALDEX_MAX_BATTLERS) out->positions_readable = false;
        }
    }

    if (idx_off != 0 && idx_off + ((size_t)out->battlers_count * 2) <= ewram_size) {
        out->party_indexes_readable = true;
        for (uint8_t b = 0; b < out->battlers_count; b++) {
            uint16_t idx = read16_le(ewram + idx_off + ((size_t)b * 2));
            // A party slot is 0..5; anything else cannot be a real slot in a 6-mon party.
            if (idx > 5) out->party_indexes_readable = false;
            out->party_index[b] = (int16_t)idx;
        }
    }

    if (absent_off != 0 && absent_off < ewram_size) {
        out->absent_flags_readable = true;
        out->absent_battler_flags = ewram[absent_off];
    }

    // A self-consistent active battle needs the side/position and slot mapping for every battler.
    if (!out->positions_readable || !out->party_indexes_readable) {
        out->lifecycle = BATTLE_LIFECYCLE_INITIALIZING;
        out->kind = BATTLE_KIND_UNKNOWN;
        return true;
    }

    // A single battle must describe exactly one flank per side; a doubles battle both.
    {
        const uint8_t expected_flanks = (out->battlers_count == 2) ? 1u : 2u;
        uint8_t player_flanks = 0, opponent_flanks = 0;
        for (uint8_t b = 0; b < out->battlers_count; b++) {
            uint8_t pos = out->position[b];
            if ((pos & 0x1u) == 0) player_flanks++;
            else opponent_flanks++;
        }
        if (player_flanks != expected_flanks || opponent_flanks != expected_flanks) {
            out->lifecycle = BATTLE_LIFECYCLE_INITIALIZING;
            out->kind = BATTLE_KIND_UNKNOWN;
            return true;
        }
    }

    const bool cfru_sibling = cfru_is_sibling_battle_layout(config);
    if (config->game_id == GAME_UNBOUND || cfru_sibling) {
        // Radical Red / GS Chronicles / Odyssey (docs/CFRU_LIVE_BATTLE_EVIDENCE.md): only
        // 2-boot-captured Singles modes are trusted; every other mode stays UNKNOWN. They share
        // Unbound's stale post-battle gBattleMons, so the same PID/OTID binding applies.
        // docs/UNBOUND_BATTLE_TRAINER_EVIDENCE.md: only wild single (0x4) and
        // two-opponent trainer double (0x20000D) were captured. Single-opponent trainer,
        // wild double, ordinary trainer double and in-game partner fail closed until captured.
        // Other CFRU modes/bits are source-only too. Outcome is diagnostic; gMain.inBattle
        // stays authoritative through the win/run screen and teardown (both evidence docs).
        const bool two_opponents = !cfru_sibling &&
            out->battle_type_flags == 0x20000Du && out->battlers_count == 4;
        const bool single_ok = cfru_sibling
            ? cfru_captured_single_flags_match(config, out->battle_type_flags)
            : (out->battle_type_flags == 0x4u);
        if ((!two_opponents && !(single_ok && out->battlers_count == 2)) ||
            !out->absent_flags_readable ||
            (out->absent_battler_flags >> out->battlers_count) != 0) {
            return true; // UNKNOWN, never fall back to the H&S flag definitions.
        }
        uint8_t positions_seen = 0;
        uint8_t slots_seen[2] = {0, 0};
        for (uint8_t b = 0; b < out->battlers_count; b++) {
            const uint8_t pos = out->position[b];
            const uint8_t slot = (uint8_t)out->party_index[b];
            const uint8_t side = pos & 1u;
            if ((positions_seen & (1u << pos)) || (!two_opponents && pos > 1) ||
                (slots_seen[side] & (1u << slot)) ||
                (two_opponents && side && (pos == 1 ? slot >= 3 : slot < 3))) {
                return true;
            }
            positions_seen |= (uint8_t)(1u << pos);
            slots_seen[side] |= (uint8_t)(1u << slot);
            if (out->absent_battler_flags & (1u << b)) continue;
            const size_t mon = config->battle_mons_offset + (size_t)b * config->battle_mons_size;
            if (!config->battle_mons_offset || config->battle_mons_size != 0x58 ||
                mon + config->battle_mons_size > ewram_size) return true;
            const uint16_t species = read16_le(ewram + mon);
            if (species == 0) {
                // Send-out has not filled gBattleMons yet, even though indexes/count are set.
                out->lifecycle = BATTLE_LIFECYCLE_INITIALIZING;
                return true;
            }
            if (species >= 2000) return true;
            const uint32_t party_base = side ? config->enemy_party_offset : config->player_party_offset;
            const size_t party = (size_t)party_base + (size_t)slot * sizeof(RawGbaPokemon);
            if (!party_base || party + sizeof(RawGbaPokemon) > ewram_size) return true;
            // Unbound leaves gBattleMons intact at teardown. Bind every present battler to
            // its mapped record before trusting HP, including during later battles/send-outs.
            // unbound_observe.py / battle evidence: personality +0x48, OT ID +0x54.
            if (read32_le(ewram + mon + 0x48) != read32_le(ewram + party) ||
                read32_le(ewram + mon + 0x54) != read32_le(ewram + party + 4)) {
                out->lifecycle = BATTLE_LIFECYCLE_INITIALIZING;
                return true;
            }
            // UNBOUND_BATTLE_LIFECYCLE_EVIDENCE.md: +0x18 is type3 (observed 20),
            // not an HP stage. Validate only Atk..Evasion at +0x19..+0x1F.
            for (size_t s = 0x19; s < 0x20; s++) {
                if (ewram[mon + s] > 12) return true;
            }
        }
        out->lifecycle = BATTLE_LIFECYCLE_ACTIVE;
        out->kind = two_opponents ? BATTLE_KIND_MULTI_OR_PARTNER
                  : (out->battle_type_flags == 0xCu) ? BATTLE_KIND_TRAINER_SINGLE : BATTLE_KIND_WILD_SINGLE;
        return true;
    }

    out->lifecycle = BATTLE_LIFECYCLE_ACTIVE;
    out->kind = classify_battle_kind(out->battle_type_flags, out->battlers_count);
    return true;
}

BattleLifecycleState pokemon_read_battle_lifecycle(
    DualDexGbaReadFn read,
    void* user,
    const uint8_t* ewram,
    size_t ewram_size,
    const GameMemoryConfig* config,
    BattleStateRaw* out_state
) {
    BattleStateRaw scratch;
    BattleStateRaw* out = out_state ? out_state : &scratch;

    memset(out, 0, sizeof(*out));
    out->lifecycle = BATTLE_LIFECYCLE_UNKNOWN;
    out->kind = BATTLE_KIND_UNKNOWN;

    // Fail closed: an unknown game has no battle layout at all, and a NULL reader cannot reach
    // the IWRAM lifecycle flag, so neither may produce "active".
    if (!config_is_usable(config)) {
        s_last_battle_lifecycle = BATTLE_LIFECYCLE_UNKNOWN;
        return BATTLE_LIFECYCLE_UNKNOWN;
    }

    if (read && ewram && ewram_size > 0) {
        read_battle_globals(read, user, ewram, ewram_size, config, out);
    }

    // A layout that declares no authoritative lifecycle gate, or no battle globals at all,
    // cannot answer this question. It reports UNKNOWN rather than NOT_IN_BATTLE, because "the
    // layout cannot tell" and "the game is not in a battle" are different answers and only one of
    // them is evidence. Legacy layouts (FireRed/Emerald and the other vanilla titles) keep their
    // historical EWRAM-only presence path instead of inheriting an H&S-only symbol.
    if (!layout_declares_lifecycle_gate(config) ||
        config->battlers_count_offset == 0 || config->battle_type_flags_offset == 0 ||
        config->battle_outcome_offset == 0) {
        out->lifecycle = BATTLE_LIFECYCLE_UNKNOWN;
        out->kind = BATTLE_KIND_UNKNOWN;
    }

    if (s_last_battle_lifecycle == BATTLE_LIFECYCLE_ACTIVE &&
        out->lifecycle != BATTLE_LIFECYCLE_ACTIVE) {
        // Battle-exit (or entry-into-teardown) edge: drop every battle-derived cache so a stale
        // opponent cannot survive into the overworld or the next battle.
        clear_battle_derived_cache();
    }
    s_last_battle_lifecycle = out->lifecycle;

    return out->lifecycle;
}

static uint8_t scan_ewram_for_party_layout(
    const uint8_t* ewram,
    size_t ewram_size,
    PokemonStorageLayout storage_layout,
    PartySnapshot* out_snapshot
);

static bool parse_party_mon(
    const uint8_t* raw,
    PokemonStorageLayout storage_layout,
    ParsedPokemon* out
);

uint8_t pokemon_scan_ewram_for_party(
    const uint8_t* ewram,
    size_t ewram_size,
    PartySnapshot* out_snapshot
) {
    // The layout-blind entry point keeps vanilla semantics; layout-aware callers go through the
    // implementation below with their own storage layout.
    return scan_ewram_for_party_layout(ewram, ewram_size, PKMN_STORAGE_VANILLA_GEN3, out_snapshot);
}

static uint8_t scan_ewram_for_party_layout(
    const uint8_t* ewram,
    size_t ewram_size,
    PokemonStorageLayout storage_layout,
    PartySnapshot* out_snapshot
) {
    if (!ewram || ewram_size < sizeof(RawGbaPokemon) || !out_snapshot) return 0;

    memset(out_snapshot, 0, sizeof(PartySnapshot));

    size_t best_offset = 0;
    int best_score = -1;
    PartySnapshot best_snapshot;
    memset(&best_snapshot, 0, sizeof(PartySnapshot));

    size_t max_offset = ewram_size - sizeof(RawGbaPokemon);
    for (size_t off = 0; off <= max_offset; off += 4) {
        const RawGbaPokemon* raw = (const RawGbaPokemon*)(ewram + off);

        // Fast rejection filter - party mon MUST have valid battle stats
        if (raw->pid == 0 || raw->otid == 0) continue;
        if (raw->max_hp == 0 || raw->max_hp > 2000) continue;
        if (raw->current_hp > raw->max_hp) continue;
        if (raw->level == 0 || raw->level > 100) continue;
        if (raw->attack == 0 || raw->defense == 0) continue;

        // Substructure decryption & parsing
        ParsedPokemon test_mon;
        if (!parse_party_mon((const uint8_t*)raw, storage_layout, &test_mon)) continue;

        // Ensure this is slot 0 of the party, not slot 1-5.
        // If the preceding 100 bytes is ALREADY a valid party Pokemon, skip 'off'
        if (off >= sizeof(RawGbaPokemon)) {
            ParsedPokemon prev_mon;
            if (parse_party_mon(ewram + off - sizeof(RawGbaPokemon), storage_layout, &prev_mon)) {
                continue; // Skip: preceding slot is part of the party
            }
        }

        // Candidate party starting at 'off'
        PartySnapshot candidate_snap;
        memset(&candidate_snap, 0, sizeof(PartySnapshot));
        candidate_snap.members[candidate_snap.count++] = test_mon;

        for (uint8_t slot = 1; slot < 6; slot++) {
            size_t next_off = off + (slot * sizeof(RawGbaPokemon));
            if (next_off + sizeof(RawGbaPokemon) > ewram_size) break;
            ParsedPokemon next_mon;
            if (parse_party_mon(ewram + next_off, storage_layout, &next_mon)) {
                candidate_snap.members[candidate_snap.count++] = next_mon;
            } else break;
        }

        // Calculate confidence score for this candidate
        int score = candidate_snap.count * 100;

        // Live EWRAM .bss section bonus: live game party resides in BSS (>= 0x20000).
        // Low memory (< 0x20000) holds SaveBlock serialization buffers which are static snapshots.
        if (off >= 0x20000) {
            score += 1000;
        }

        // Check preceding 4 bytes for gPlayerPartyCount matching candidate_snap.count
        bool party_count_matched = false;
        if (off >= 4) {
            for (int b = 1; b <= 4; b++) {
                if (ewram[off - b] == candidate_snap.count) {
                    party_count_matched = true;
                    break;
                }
            }
        }
        if (party_count_matched) {
            score += 500;
        }

        // Battle stats realism bonus
        for (uint8_t i = 0; i < candidate_snap.count; i++) {
            const ParsedPokemon* m = &candidate_snap.members[i];
            if (m->max_hp >= 10 && m->attack > 0 && m->defense > 0 && m->speed > 0) {
                score += 50;
            }
            if (m->moves[0] > 0) {
                score += 20;
            }
        }

        // Empty slot following party check
        if (candidate_snap.count < 6) {
            size_t next_empty_off = off + (candidate_snap.count * sizeof(RawGbaPokemon));
            if (next_empty_off + sizeof(RawGbaPokemon) <= ewram_size) {
                const RawGbaPokemon* empty_raw = (const RawGbaPokemon*)(ewram + next_empty_off);
                if (empty_raw->pid == 0 && empty_raw->otid == 0) {
                    score += 50;
                }
            }
        }

        if (score >= best_score) {
            best_score = score;
            best_offset = off;
            best_snapshot = candidate_snap;
        }
    }

    if (best_score > 0 && best_snapshot.count > 0) {
        *out_snapshot = best_snapshot;
        s_cached_player_party_offset = (uint32_t)best_offset;
        s_cached_enemy_party_offset = (uint32_t)(best_offset + (6 * sizeof(RawGbaPokemon)));
        LOG_PARTY("EWRAM scan found party at offset 0x%X (count=%d, score=%d, lead='%s', species=%d, lvl=%d, hp=%d/%d)",
                  (unsigned int)best_offset, best_snapshot.count, best_score,
                  best_snapshot.members[0].nickname, best_snapshot.members[0].species,
                  best_snapshot.members[0].level, best_snapshot.members[0].current_hp,
                  best_snapshot.members[0].max_hp);
        return best_snapshot.count;
    }

    return 0;
}

/**
 * Parse one party-slot candidate using the storage layout the caller's configuration declares.
 * Successful parsing includes layout-specific species validation.
 */
static bool parse_party_mon(
    const uint8_t* raw,
    PokemonStorageLayout storage_layout,
    ParsedPokemon* out
) {
    return pokemon_parse_single_layout(raw, true, storage_layout, out);
}

/**
 * Tactical state of one battler, read from the compiled battler arrays.
 *
 * `present` means the battle engine considers the battler to be taking part: its side/position
 * is a real position, `gAbsentBattlerFlags` does not mark it absent, and its live
 * `struct BattlePokemon` carries a plausible species word. `alive` additionally requires HP > 0.
 */
typedef struct {
    bool    index_valid;
    bool    present;
    bool    alive;
    int16_t party_index;
    uint8_t position;
    uint16_t species;
    uint16_t hp;
} BattlerTacticalState;

static inline uint16_t read_battle_mon_species(
    const uint8_t* mon,
    const GameMemoryConfig* config
) {
    uint16_t raw = read16_le(mon);
    if (config && config->storage_layout == PKMN_STORAGE_ROWE_76) {
        // R.O.W.E. v2.1.9.1 struct BattlePokemon packs species:11 at +0x00 (upper bits are flags).
        return (uint16_t)(raw & 0x07FFu);
    }
    return raw;
}

static void read_battler_tactical_state(
    const uint8_t* ewram,
    size_t ewram_size,
    const GameMemoryConfig* config,
    const BattleStateRaw* state,
    uint8_t battler,
    BattlerTacticalState* out
) {
    memset(out, 0, sizeof(*out));
    out->party_index = -1;
    out->position = 0xFF;
    if (!config || !state || !ewram) return;
    if (battler >= state->battlers_count || battler >= DUALDEX_MAX_BATTLERS) return;
    if (!state->positions_readable || !state->party_indexes_readable) return;

    out->index_valid = true;
    out->party_index = state->party_index[battler];
    out->position = state->position[battler];

    bool absent = state->absent_flags_readable &&
                  ((state->absent_battler_flags & (uint8_t)(1u << battler)) != 0);
    if (absent) return;
    if (out->party_index < 0) return;

    const size_t mon_off = (size_t)config->battle_mons_offset +
                           ((size_t)battler * config->battle_mons_size);
    if (config->battle_mons_offset == 0 || config->battle_mons_size == 0) return;
    if (mon_off + config->battle_mons_size > ewram_size) return;

    const uint8_t* mon = ewram + mon_off;
    out->species = read_battle_mon_species(mon, config);
    const uint16_t max_species = (config->storage_layout == PKMN_STORAGE_ROWE_76) ? 1960u : 2000u;
    if (out->species == 0 || out->species >= max_species) return;

    if (config->battle_mons_hp_offset + 2 > config->battle_mons_size) return;
    out->hp = read16_le(mon + config->battle_mons_hp_offset);
    out->present = true;
    out->alive = (out->hp > 0);
}

/** Side of a battler position: bit 1 of `enum BattlerPosition` (B_SIDE_OPPONENT == 1). */
static inline bool position_is_opponent_side(uint8_t position) {
    return (position & 0x1u) != 0;
}

/**
 * Write a live `struct BattlePokemon` reading of `battler` into a party slot declared by the
 * engine.
 *
 * Only HP is propagated. Species is deliberately NOT compared against the party slot's species:
 * H&S 2.0.5 applies `FORM_CHANGE_BEGIN_BATTLE` and in-battle form changes, and Transform
 * overwrites `gBattleMons[battler].species`, so requiring equality would silently turn a real
 * active battler into "unknown". The slot number itself is authoritative — it comes from
 * `gBattlerPartyIndexes` and has already been bounds-checked against the authoritative party
 * count — so equality would add risk without adding authority.
 */
static void apply_battle_mon_hp(
    const uint8_t* ewram,
    size_t ewram_size,
    const GameMemoryConfig* config,
    uint8_t battler,
    const BattlerTacticalState* tactical,
    PartySnapshot* out_snapshot
) {
    if (!config || !tactical || !out_snapshot) return;
    if (!tactical->present || tactical->party_index < 0) return;
    if (tactical->party_index >= out_snapshot->count) return;
    if (battler >= DUALDEX_MAX_BATTLERS) return;
    if (config->battle_mons_offset == 0 || config->battle_mons_size == 0) return;

    const size_t mon_off = (size_t)config->battle_mons_offset +
                           ((size_t)battler * config->battle_mons_size);
    if (mon_off + config->battle_mons_size > ewram_size) return;

    uint16_t hp = read16_le(ewram + mon_off + config->battle_mons_hp_offset);
    if (hp <= out_snapshot->members[tactical->party_index].max_hp) {
        out_snapshot->members[tactical->party_index].current_hp = hp;
    }
}

/**
 * Authoritative resolution of the single active player-side battler.
 *
 * The active player battler is whichever battler `gBattlerPositions` puts on the player side and
 * marks present. It is battler 0 in every non-link battle H&S 2.0.5 can start, but the index is
 * taken from the resolution rather than assumed, so a topology where it is not 0 still resolves
 * correctly and a topology with a partner (two present player-side battlers) does not resolve at
 * all instead of guessing. The slot is `gBattlerPartyIndexes[battler]`, and `alive` is the
 * battler's live HP — a fainted battler is a forced-switch transition, never a live battler.
 *
 * Every battle surface that speaks of "the player's active battler" must resolve through this
 * helper so there is exactly one player-side authority and no battler-0 default anywhere.
 */
typedef struct {
    bool    resolved;       // exactly one present player-side battler exists
    uint8_t battler;        // its gBattleMons index (valid only when resolved)
    int16_t party_index;    // gBattlerPartyIndexes[battler], -1 when unavailable
    bool    alive;          // the battler's current HP is above 0
    uint8_t present_count;  // number of present player-side battlers observed (0, 1 or 2+)
} PlayerBattlerResolution;

static void resolve_single_player_battler(
    const uint8_t* ewram,
    size_t ewram_size,
    const GameMemoryConfig* config,
    const BattleStateRaw* state,
    PlayerBattlerResolution* out
) {
    if (!out) return;
    memset(out, 0, sizeof(*out));
    out->party_index = -1;
    if (!config || !state) return;
    if (state->lifecycle != BATTLE_LIFECYCLE_ACTIVE) return;
    if (!state->positions_readable || !state->party_indexes_readable) return;
    if (state->battlers_count < 2) return;

    int8_t  player_battler = -1;

    for (uint8_t b = 0; b < state->battlers_count && b < DUALDEX_MAX_BATTLERS; b++) {
        BattlerTacticalState tactical;
        read_battler_tactical_state(ewram, ewram_size, config, state, b, &tactical);
        if (!tactical.index_valid || position_is_opponent_side(tactical.position)) continue;
        if (!tactical.present) continue;
        out->present_count++;
        if (player_battler < 0) player_battler = (int8_t)b;
    }

    // Two player-side battlers means this is not a single-participant battle surface.
    if (out->present_count != 1 || player_battler < 0) return;

    BattlerTacticalState active;
    read_battler_tactical_state(ewram, ewram_size, config, state, (uint8_t)player_battler, &active);
    out->resolved = true;
    out->battler = (uint8_t)player_battler;
    out->party_index = active.party_index;
    out->alive = active.alive;
}

/**
 * Authoritative player-side battler -> party slot.
 *
 * The single active player battler comes from `resolve_single_player_battler()`; the slot is its
 * `gBattlerPartyIndexes` entry, validated against the authoritative player party count. No species
 * comparison, no HP comparison, no slot-0 default: when any of that is unavailable the slot stays
 * unknown.
 */
static void sync_live_player_battle_mon(
    const uint8_t* ewram,
    size_t ewram_size,
    const GameMemoryConfig* config,
    const BattleStateRaw* state,
    PartySnapshot* out_snapshot
) {
    if (!config || !state || !out_snapshot || !ewram) return;

    if (config->game_id == GAME_UNBOUND && state->lifecycle == BATTLE_LIFECYCLE_ACTIVE) {
        // A double has no single active player, but both HP readings follow their mapped slots.
        for (uint8_t b = 0; b < state->battlers_count; b++) {
            BattlerTacticalState tactical;
            read_battler_tactical_state(ewram, ewram_size, config, state, b, &tactical);
            if (!position_is_opponent_side(tactical.position)) {
                apply_battle_mon_hp(ewram, ewram_size, config, b, &tactical, out_snapshot);
            }
        }
    }

    PlayerBattlerResolution player;
    resolve_single_player_battler(ewram, ewram_size, config, state, &player);

    // A fainted player battler whose replacement is still being announced is a transition: the
    // slot is withheld until the engine's mapping actually moves, exactly as on the enemy side.
    if (!player.resolved || !player.alive) return;
    if (player.party_index < 0 || player.party_index >= out_snapshot->count) return;

    BattlerTacticalState active;
    read_battler_tactical_state(ewram, ewram_size, config, state, player.battler, &active);
    apply_battle_mon_hp(ewram, ewram_size, config, player.battler, &active, out_snapshot);
    out_snapshot->active_battler_slot = (int8_t)player.party_index;
    out_snapshot->active_battler_index = (int8_t)player.battler;
    out_snapshot->active_battler_known = true;
}

/**
 * Count the opponent-side battlers the engine currently has present.
 *
 * This is the only place a "how many enemies are there" question is answered, and it answers it
 * from `gBattlerPositions`' side bit plus `gAbsentBattlerFlags` — never from how many enemy
 * party slots happen to contain data.
 */
static uint8_t count_active_opponent_battlers(
    const uint8_t* ewram,
    size_t ewram_size,
    const GameMemoryConfig* config,
    const BattleStateRaw* state
) {
    uint8_t count = 0;
    if (!state || state->lifecycle != BATTLE_LIFECYCLE_ACTIVE) return 0;
    if (!state->positions_readable || !state->party_indexes_readable) return 0;

    for (uint8_t b = 0; b < state->battlers_count && b < DUALDEX_MAX_BATTLERS; b++) {
        BattlerTacticalState tactical;
        read_battler_tactical_state(ewram, ewram_size, config, state, b, &tactical);
        if (tactical.index_valid && position_is_opponent_side(tactical.position) && tactical.present) {
            count++;
        }
    }
    return count;
}

/**
 * Authoritative opponent battler -> enemy party slot.
 *
 * Resolves the single present opponent through `gBattlerPositions` then
 * `gBattlerPartyIndexes`, and writes the resulting slot and live HP into the enemy snapshot.
 * Two present opponents, or an unusable snapshot, leave the slot unknown (`-1`) and set
 * `active_enemy_ambiguous`/`active_battler_known` accordingly — this function never picks one
 * enemy out of several and never falls back to slot 0.
 */
static void sync_live_enemy_battle_mon(
    const uint8_t* ewram,
    size_t ewram_size,
    const GameMemoryConfig* config,
    const BattleStateRaw* state,
    PartySnapshot* out_snapshot
) {
    if (!config || !state || !out_snapshot || !ewram) return;

    out_snapshot->opponent_battlers = count_active_opponent_battlers(ewram, ewram_size, config, state);
    if (!state->positions_readable || !state->party_indexes_readable) return;
    if (out_snapshot->opponent_battlers == 0) return;

    if (out_snapshot->opponent_battlers > 1) {
        // Doubles / multi / partner battle: a single-opponent surface cannot name one enemy
        // without inventing it, so it reports the ambiguity instead.
        out_snapshot->active_enemy_ambiguous = true;
        return;
    }

    if (out_snapshot->count == 0) return;

    for (uint8_t b = 0; b < state->battlers_count && b < DUALDEX_MAX_BATTLERS; b++) {
        BattlerTacticalState tactical;
        read_battler_tactical_state(ewram, ewram_size, config, state, b, &tactical);
        if (!tactical.index_valid || !position_is_opponent_side(tactical.position)) continue;
        if (!tactical.present) continue;

        if (tactical.party_index < 0 || tactical.party_index >= out_snapshot->count) {
            // The engine's slot does not exist in the authoritative enemy party: fail closed
            // rather than clamp to a neighbouring slot.
            return;
        }

        apply_battle_mon_hp(ewram, ewram_size, config, b, &tactical, out_snapshot);
        out_snapshot->active_battler_slot = (int8_t)tactical.party_index;
        // The battler index is the loop's own resolved index, taken from the same iteration that
        // produced the slot. It is deliberately not derived from opponent_battlers (which happens
        // to equal 1 in an ordinary single battle and would therefore hide the error).
        out_snapshot->active_battler_index = (int8_t)b;
        out_snapshot->active_battler_known = true;
        return;
    }
}

/**
 * Read `length` bytes from either an explicit absolute GBA address (`gba_address != 0`, via the
 * bounds-checked `DualDexGbaReadFn`, with fallback to `ewram` only when `gba_address` lies in
 * EWRAM) or an EWRAM-relative `ewram_offset`. Fails closed on NULL/out-of-bounds/IWRAM-without-read.
 */
static bool read_party_region(
    DualDexGbaReadFn read,
    void* user,
    const uint8_t* ewram,
    size_t ewram_size,
    uint32_t gba_address,
    uint32_t ewram_offset,
    uint8_t* out,
    size_t length
) {
    if (!out || length == 0) return false;
    if (gba_address != 0) {
        if (read != NULL) {
            return read(user, gba_address, out, length);
        }
        if (ewram != NULL && gba_address >= DUALDEX_GBA_EWRAM_BASE) {
            uint32_t off = gba_address - DUALDEX_GBA_EWRAM_BASE;
            if (length <= ewram_size && (size_t)off <= ewram_size - length) {
                memcpy(out, ewram + off, length);
                return true;
            }
        }
        return false;
    }
    if (ewram_offset == 0 || ewram == NULL) return false;
    if (length > ewram_size || (size_t)ewram_offset > ewram_size - length) return false;
    memcpy(out, ewram + ewram_offset, length);
    return true;
}

static uint8_t read_authoritative_player_party(
    DualDexGbaReadFn read,
    void* user,
    const uint8_t* ewram,
    size_t ewram_size,
    const GameMemoryConfig* config,
    const BattleStateRaw* battle_state,
    PartySnapshot* out_snapshot
) {
    // 1. Config validation: must declare both player party & count (either absolute GBA or EWRAM).
    bool has_gba = (config->player_party_gba_address != 0 || config->player_party_count_gba_address != 0);
    if (has_gba) {
        if (config->player_party_gba_address == 0 || config->player_party_count_gba_address == 0) {
            s_cached_player_party_offset = 0;
            return 0;
        }
    } else if (config->player_party_offset == 0 || config->player_party_count_offset == 0) {
        s_cached_player_party_offset = 0;
        return 0;
    }

    // 2. Read authoritative count (bounds-checked through read_party_region)
    uint8_t count = 0;
    if (!read_party_region(read, user, ewram, ewram_size,
                           config->player_party_count_gba_address,
                           config->player_party_count_offset,
                           &count, 1)) {
        s_cached_player_party_offset = 0;
        return 0;
    }

    // 3. Validate count range:
    // A count of 0 is a legitimate empty party at boot.
    // Return empty snapshot immediately, clear any cached offset, and DO NOT scan EWRAM.
    if (count == 0) {
        s_cached_player_party_offset = 0;
        return 0;
    }

    // Counts outside 0..6 are invalid. Fail closed, clear cache, and DO NOT scan.
    if (count > 6) {
        s_cached_player_party_offset = 0;
        return 0;
    }

    // 4. Read and bounds-check the entire count * sizeof(RawGbaPokemon) range
    uint8_t raw_buf[6 * sizeof(RawGbaPokemon)];
    size_t party_bytes = (size_t)count * sizeof(RawGbaPokemon);
    if (!read_party_region(read, user, ewram, ewram_size,
                           config->player_party_gba_address,
                           config->player_party_offset,
                           raw_buf, party_bytes)) {
        s_cached_player_party_offset = 0;
        return 0;
    }

    // 5. Parse exactly count slots using config->storage_layout.
    // Every claimed occupied slot must parse successfully. If any slot is corrupt or
    // fails validation, fail closed (all-or-nothing), clear cache, and do not scan.
    for (uint8_t i = 0; i < count; i++) {
        const uint8_t* mon_ptr = raw_buf + ((size_t)i * sizeof(RawGbaPokemon));
        if (!parse_party_mon(mon_ptr, config->storage_layout, &out_snapshot->members[i])) {
            // Corrupt or invalid authoritative slot: fail closed all-or-nothing
            s_cached_player_party_offset = 0;
            memset(out_snapshot, 0, sizeof(PartySnapshot));
            out_snapshot->active_battler_slot = -1;
            out_snapshot->active_battler_index = -1;
            return 0;
        }
    }

    // 6. Authoritative snapshot valid:
    // Snapshot count is bounded to exactly the authoritative count.
    // Slots count..5 remain zeroed from the initial memset in pokemon_read_player_party.
    out_snapshot->count = count;
    s_cached_player_party_offset = (uint32_t)config->player_party_offset;

    // 7. Synchronize live battle HP and the active battler slot from authoritative battle state.
    // Without battle state (no reader / no declared battle symbols) nothing is derived: the
    // snapshot keeps active_battler_slot == -1 and active_battler_known == false.
    sync_live_player_battle_mon(ewram, ewram_size, config, battle_state, out_snapshot);

    return count;
}

static uint8_t read_heuristic_player_party(
    DualDexGbaReadFn read,
    void* user,
    const uint8_t* ewram,
    size_t ewram_size,
    const GameMemoryConfig* config,
    const BattleStateRaw* battle_state,
    PartySnapshot* out_snapshot
) {
    // 1. Try configured static party address/offset (fast, reliable path for vanilla & supported hacks)
    uint8_t raw_buf[6 * sizeof(RawGbaPokemon)];
    if (config->player_party_gba_address != 0) {
        if (read_party_region(read, user, ewram, ewram_size, config->player_party_gba_address, 0,
                              raw_buf, sizeof(RawGbaPokemon))) {
            ParsedPokemon first_mon;
            if (parse_party_mon(raw_buf, config->storage_layout, &first_mon)) {
                uint8_t valid_count = 0;
                out_snapshot->members[valid_count++] = first_mon;
                for (uint8_t i = 1; i < 6; i++) {
                    if (read_party_region(read, user, ewram, ewram_size,
                                          config->player_party_gba_address + ((uint32_t)i * sizeof(RawGbaPokemon)),
                                          0, raw_buf, sizeof(RawGbaPokemon)) &&
                        parse_party_mon(raw_buf, config->storage_layout, &out_snapshot->members[valid_count])) {
                        valid_count++;
                    } else break;
                }
                bool count_verified = true;
                if (config->player_party_count_gba_address != 0) {
                    uint8_t expected_count = 0;
                    if (!read_party_region(read, user, ewram, ewram_size,
                                           config->player_party_count_gba_address, 0, &expected_count, 1) ||
                        expected_count != valid_count || expected_count == 0 || expected_count > 6) {
                        count_verified = false;
                    }
                }
                if (count_verified && valid_count > 0) {
                    out_snapshot->count = valid_count;
                    s_cached_player_party_offset = 0;
                    sync_live_player_battle_mon(ewram, ewram_size, config, battle_state, out_snapshot);
                    return valid_count;
                }
            }
        }
    }
    if (config->player_party_offset != 0 && config->player_party_offset + sizeof(RawGbaPokemon) <= ewram_size) {
        ParsedPokemon first_mon;
        const uint8_t* mon_ptr = ewram + config->player_party_offset;
        if (parse_party_mon(mon_ptr, config->storage_layout, &first_mon)) {
            uint8_t valid_count = 0;
            out_snapshot->members[valid_count++] = first_mon;
            for (uint8_t i = 1; i < 6; i++) {
                const uint8_t* p = ewram + config->player_party_offset + (i * sizeof(RawGbaPokemon));
                if (parse_party_mon(p, config->storage_layout, &out_snapshot->members[valid_count])) {
                    valid_count++;
                } else break;
            }

            bool count_verified = true;
            if (config->player_party_count_offset > 0 && config->player_party_count_offset < ewram_size) {
                uint8_t expected_count = ewram[config->player_party_count_offset];
                if (expected_count != valid_count || expected_count == 0 || expected_count > 6) {
                    count_verified = false;
                }
            }

            if (count_verified && valid_count > 0) {
                out_snapshot->count = valid_count;
                s_cached_player_party_offset = (uint32_t)config->player_party_offset;
                sync_live_player_battle_mon(ewram, ewram_size, config, battle_state, out_snapshot);
                return valid_count;
            }
        }
    }
    if (!ewram) return 0;

    // 2. Try cached dynamically scanned offset
    if (s_cached_player_party_offset > 0 && s_cached_player_party_offset + sizeof(RawGbaPokemon) <= ewram_size) {
        ParsedPokemon first_mon;
        const uint8_t* mon_ptr = ewram + s_cached_player_party_offset;
        if (parse_party_mon(mon_ptr, config->storage_layout, &first_mon)) {
            uint8_t valid_count = 0;
            out_snapshot->members[valid_count++] = first_mon;
            for (uint8_t i = 1; i < 6; i++) {
                const uint8_t* p = ewram + s_cached_player_party_offset + (i * sizeof(RawGbaPokemon));
                if (parse_party_mon(p, config->storage_layout, &out_snapshot->members[valid_count])) {
                    valid_count++;
                } else break;
            }
            out_snapshot->count = valid_count;
            sync_live_player_battle_mon(ewram, ewram_size, config, battle_state, out_snapshot);
            return valid_count;
        } else {
            s_cached_player_party_offset = 0;
        }
    }

    // 3. Fallback: Dynamic EWRAM Pattern Scan (ROM hacks, custom builds)
    uint8_t count = scan_ewram_for_party_layout(ewram, ewram_size, config->storage_layout, out_snapshot);
    if (count > 0) {
        sync_live_player_battle_mon(ewram, ewram_size, config, battle_state, out_snapshot);
    }
    return count;
}

typedef struct {
    DualDexGbaReadFn read;
    void* user;
} RoweGbaReadCtx;

static size_t rowe_gba_read_adapter(void* context, uint32_t address, uint8_t* out, size_t length) {
    const RoweGbaReadCtx* ctx = (const RoweGbaReadCtx*)context;
    if (!ctx || !ctx->read || !out || length == 0) return 0;
    return ctx->read(ctx->user, address, out, length) ? length : 0;
}

typedef struct {
    const uint8_t* ewram;
    size_t ewram_size;
} RoweEwramReadCtx;

static size_t rowe_ewram_read_adapter(void* context, uint32_t address, uint8_t* out, size_t length) {
    const RoweEwramReadCtx* ctx = (const RoweEwramReadCtx*)context;
    if (!ctx || !ctx->ewram || !out || length == 0) return 0;
    if (address < DUALDEX_GBA_EWRAM_BASE) return 0;
    const uint32_t offset = address - DUALDEX_GBA_EWRAM_BASE;
    if (length > ctx->ewram_size || (size_t)offset > ctx->ewram_size - length) return 0;
    memcpy(out, ctx->ewram + offset, length);
    return length;
}

int pokemon_read_rowe_player_party_gba(
    DualDexGbaReadFn read,
    void* user,
    const uint8_t* ewram,
    size_t ewram_size,
    const GameMemoryConfig* config,
    PartySnapshot* out_snapshot
) {
    if (!out_snapshot) return -1;
    memset(out_snapshot, 0, sizeof(PartySnapshot));
    out_snapshot->active_battler_slot = -1;
    out_snapshot->active_battler_index = -1;

    if (!config_is_usable(config) ||
        config->storage_layout != PKMN_STORAGE_ROWE_76 ||
        config->player_party_policy != PARTY_DISCOVERY_AUTHORITATIVE_STATIC ||
        config->player_party_count_offset != (ROWE_RAW_PLAYER_COUNT_ADDRESS - DUALDEX_GBA_EWRAM_BASE) ||
        config->player_party_offset != (ROWE_RAW_PLAYER_PARTY_ADDRESS - DUALDEX_GBA_EWRAM_BASE)) {
        return -1;
    }

    RoweRawParty raw_party;
    bool read_ok = false;
    if (read != NULL) {
        RoweGbaReadCtx ctx = { .read = read, .user = user };
        read_ok = rowe_raw_read_player_party(rowe_gba_read_adapter, &ctx, &raw_party);
    } else if (ewram != NULL && ewram_size > 0) {
        RoweEwramReadCtx ctx = { .ewram = ewram, .ewram_size = ewram_size };
        read_ok = rowe_raw_read_player_party(rowe_ewram_read_adapter, &ctx, &raw_party);
    } else {
        return -1;
    }

    if (!read_ok || raw_party.count > ROWE_RAW_CAPACITY) {
        memset(out_snapshot, 0, sizeof(PartySnapshot));
        out_snapshot->active_battler_slot = -1;
        out_snapshot->active_battler_index = -1;
        return -1;
    }

    for (uint8_t i = 0; i < raw_party.count; i++) {
        const RoweRawSlot* slot = &raw_party.members[i];
        // A zero species inside an occupied slot indicates partial initialization: fail closed all-or-nothing.
        if (slot->species == 0) {
            memset(out_snapshot, 0, sizeof(PartySnapshot));
            out_snapshot->active_battler_slot = -1;
            out_snapshot->active_battler_index = -1;
            return -1;
        }
        populate_parsed_from_rowe_slot(slot, true, &out_snapshot->members[i]);
    }

    out_snapshot->count = raw_party.count;
    if (out_snapshot->count > 0 && read != NULL && ewram != NULL && ewram_size > 0 &&
        config->battlers_count_offset != 0 && config->battle_type_flags_offset != 0 &&
        config->battle_mons_offset != 0 && config->battle_mons_size == 0x60u) {
        BattleStateRaw battle_state;
        if (pokemon_read_battle_lifecycle(read, user, ewram, ewram_size, config, &battle_state) ==
            BATTLE_LIFECYCLE_ACTIVE) {
            PlayerBattlerResolution player;
            resolve_single_player_battler(ewram, ewram_size, config, &battle_state, &player);
            if (player.resolved && player.party_index >= 0 &&
                player.party_index < out_snapshot->count) {
                const size_t mon_off = (size_t)config->battle_mons_offset +
                                       ((size_t)player.battler * config->battle_mons_size);
                if (mon_off + config->battle_mons_size <= ewram_size) {
                    const uint8_t* mon = ewram + mon_off;
                    const ParsedPokemon* pm = &out_snapshot->members[player.party_index];
                    const uint32_t pm_otid = (uint32_t)pm->tid | ((uint32_t)pm->sid << 16);
                    if (read32_le(mon + 0x4Cu) == pm->pid &&
                        read32_le(mon + 0x58u) == pm_otid) {
                        sync_live_player_battle_mon(ewram, ewram_size, config, &battle_state,
                                                    out_snapshot);
                    }
                }
            }
        }
    }
    return (int)raw_party.count;
}

uint8_t pokemon_read_player_party(
    const uint8_t* ewram,
    size_t ewram_size,
    const GameMemoryConfig* config,
    PartySnapshot* out_snapshot
) {
    return pokemon_read_player_party_gba(NULL, NULL, ewram, ewram_size, config, out_snapshot);
}

uint8_t pokemon_read_player_party_gba(
    DualDexGbaReadFn read,
    void* user,
    const uint8_t* ewram,
    size_t ewram_size,
    const GameMemoryConfig* config,
    PartySnapshot* out_snapshot
) {
    if (!out_snapshot) return 0;
    memset(out_snapshot, 0, sizeof(PartySnapshot));
    out_snapshot->active_battler_slot = -1;
    out_snapshot->active_battler_index = -1;

    // Fail closed: without an explicitly supported layout there is no party to read. Neither the
    // static offsets, the cached scan offset, nor the blind EWRAM scan may run for an unknown
    // game, or arbitrary memory would be presented as a party.
    if (!config_is_usable(config)) return 0;

    // Distinct packed 76-byte R.O.W.E. player-only path: dispatch before any battle lifecycle
    // helper or legacy 100-byte / heuristic EWRAM code can run.
    if (config->storage_layout == PKMN_STORAGE_ROWE_76) {
        int res = pokemon_read_rowe_player_party_gba(read, user, ewram, ewram_size, config, out_snapshot);
        return res > 0 ? (uint8_t)res : 0;
    }

    if (!ewram && (config->player_party_gba_address == 0 || !read)) return 0;

    // Battle state is only consulted to place the active battler and to sync live HP. The party
    // itself is read the same way with or without it, so a layout without battle symbols still
    // reports its party; it simply never claims to know which slot is active.
    BattleStateRaw battle_state;
    bool have_battle_state = false;
    if (read && ewram && config->battlers_count_offset != 0 && config->battle_type_flags_offset != 0) {
        have_battle_state = true;
        pokemon_read_battle_lifecycle(read, user, ewram, ewram_size, config, &battle_state);
    }

    if (config->player_party_policy == PARTY_DISCOVERY_AUTHORITATIVE_STATIC) {
        return read_authoritative_player_party(read, user, ewram, ewram_size, config,
                                               have_battle_state ? &battle_state : NULL, out_snapshot);
    }
    return read_heuristic_player_party(read, user, ewram, ewram_size, config,
                                       have_battle_state ? &battle_state : NULL, out_snapshot);
}

static uint8_t read_unbound_enemy_party(
    const uint8_t* ewram,
    size_t ewram_size,
    const GameMemoryConfig* config,
    const BattleStateRaw* state,
    PartySnapshot* out_snapshot
) {
    // UNBOUND_BATTLE_TRAINER_EVIDENCE.md: neither 0x24028 nor 0x2402A is an
    // occupancy signal. Publish only mapped, present battlers, preserving physical slots.
    // ponytail: reserve/bench records stay unavailable; add them only with occupancy evidence.
    if (!state || state->lifecycle != BATTLE_LIFECYCLE_ACTIVE) return 0;
    if (!config->enemy_party_offset ||
        config->enemy_party_offset + 6 * sizeof(RawGbaPokemon) > ewram_size) return 0;

    PartySnapshot snapshot = {0};
    snapshot.active_battler_slot = -1;
    snapshot.active_battler_index = -1;
    for (uint8_t b = 0; b < state->battlers_count; b++) {
        BattlerTacticalState tactical;
        read_battler_tactical_state(ewram, ewram_size, config, state, b, &tactical);
        if (!tactical.present || !position_is_opponent_side(tactical.position)) continue;
        if (tactical.party_index < 0 || tactical.party_index >= 6) return 0;
        const uint8_t slot = (uint8_t)tactical.party_index;
        const uint8_t* raw = ewram + config->enemy_party_offset + slot * sizeof(RawGbaPokemon);
        if (!parse_party_mon(raw, config->storage_layout, &snapshot.members[slot]) ||
            tactical.hp > snapshot.members[slot].max_hp) return 0;
        if (snapshot.count <= slot) snapshot.count = slot + 1;
        apply_battle_mon_hp(ewram, ewram_size, config, b, &tactical, &snapshot);
    }
    sync_live_enemy_battle_mon(ewram, ewram_size, config, state, &snapshot);
    *out_snapshot = snapshot;
    return snapshot.count;
}

/**
 * Read the enemy party from the authoritative `gEnemyPartyCount` symbol.
 *
 * Contract (fixed for this layout family):
 *   count == 0     -> empty snapshot; nothing is scanned and no stale slot is resurrected;
 *   count 1..6     -> exactly those slots at `enemy_party_offset`;
 *   count > 6      -> fail closed (no scan, no truncation);
 *   corrupt slot   -> fail closed (all-or-nothing), cache cleared.
 *
 * The count is only trusted while a battle is ACTIVE. `gEnemyPartyCount` is an EWRAM global that
 * the engine recalculates from `gEnemyParty` when a battle starts, and `ZeroEnemyPartyMons()` is
 * only called on some exit paths, so "count > 0 outside a battle" is an ordinary state and must
 * not be interpreted as a live opponent.
 */
static uint8_t read_authoritative_enemy_party(
    DualDexGbaReadFn read,
    void* user,
    const uint8_t* ewram,
    size_t ewram_size,
    const GameMemoryConfig* config,
    const BattleStateRaw* battle_state,
    PartySnapshot* out_snapshot
) {
    bool has_gba = (config->enemy_party_gba_address != 0 || config->enemy_party_count_gba_address != 0);
    if (has_gba) {
        if (config->enemy_party_gba_address == 0 || config->enemy_party_count_gba_address == 0) return 0;
    } else if (config->enemy_party_offset == 0 || config->enemy_party_count_offset == 0) {
        return 0;
    }

    if (battle_state && battle_state->lifecycle != BATTLE_LIFECYCLE_ACTIVE) {
        // Overworld / initializing / ending: the enemy side has no active participant. Report
        // empty rather than whatever the last battle left in gEnemyParty.
        clear_battle_derived_cache();
        return 0;
    }

    uint8_t count = 0;
    if (!read_party_region(read, user, ewram, ewram_size,
                           config->enemy_party_count_gba_address,
                           config->enemy_party_count_offset,
                           &count, 1)) {
        clear_battle_derived_cache();
        return 0;
    }
    if (count == 0) {
        clear_battle_derived_cache();
        return 0;
    }
    if (count > 6) {
        // More slots than a Gen 3 party can hold: not a party, so nothing may be read from it.
        clear_battle_derived_cache();
        return 0;
    }

    uint8_t raw_buf[6 * sizeof(RawGbaPokemon)];
    size_t party_bytes = (size_t)count * sizeof(RawGbaPokemon);
    if (!read_party_region(read, user, ewram, ewram_size,
                           config->enemy_party_gba_address,
                           config->enemy_party_offset,
                           raw_buf, party_bytes)) {
        clear_battle_derived_cache();
        return 0;
    }

    for (uint8_t i = 0; i < count; i++) {
        const uint8_t* mon_ptr = raw_buf + ((size_t)i * sizeof(RawGbaPokemon));
        if (!parse_party_mon(mon_ptr, config->storage_layout, &out_snapshot->members[i])) {
            clear_battle_derived_cache();
            memset(out_snapshot, 0, sizeof(PartySnapshot));
            out_snapshot->active_battler_slot = -1;
            out_snapshot->active_battler_index = -1;
            return 0;
        }
    }

    out_snapshot->count = count;
    s_cached_enemy_party_offset = (uint32_t)config->enemy_party_offset;
    sync_live_enemy_battle_mon(ewram, ewram_size, config, battle_state, out_snapshot);
    return count;
}

/**
 * Candidate-offset and blind-scan enemy discovery.
 *
 * Retained only for layouts that declare no authoritative enemy count. Heart & Soul 2.0.5 does
 * not take this path: its authoritative reader above can never reach a scan.
 */
static uint8_t read_heuristic_enemy_party(
    const uint8_t* ewram,
    size_t ewram_size,
    const GameMemoryConfig* config,
    PartySnapshot* out_snapshot
) {
    // Player party must be located to know the player's OTID
    if (s_cached_player_party_offset == 0 || s_cached_player_party_offset + sizeof(RawGbaPokemon) > ewram_size) {
        return 0;
    }

    const RawGbaPokemon* player_mon = (const RawGbaPokemon*)(ewram + s_cached_player_party_offset);
    uint32_t player_otid = player_mon->otid;

    // Candidate enemy party locations:
    // 1. Configured enemy_party_offset (e.g. 0x345A4 for Heart & Soul, 0x24744 for Emerald)
    // 2. Expansion layout: player_offset + 1200 (gPlayerParty 600B + gPlayerPartyBackup 600B)
    // 3. Standard layout: player_offset + 600 (gPlayerParty 600B)
    // 4. Cached dynamic offset
    size_t candidate_offsets[4];
    int num_candidates = 0;

    if (config && config->enemy_party_offset > 0 && config->enemy_party_offset + sizeof(RawGbaPokemon) <= ewram_size) {
        if (config->enemy_party_offset != s_cached_player_party_offset) {
            candidate_offsets[num_candidates++] = config->enemy_party_offset;
        }
    }
    if (s_cached_enemy_party_offset > 0 && s_cached_enemy_party_offset + sizeof(RawGbaPokemon) <= ewram_size) {
        candidate_offsets[num_candidates++] = s_cached_enemy_party_offset;
    }
    if (s_cached_player_party_offset + (12 * sizeof(RawGbaPokemon)) + sizeof(RawGbaPokemon) <= ewram_size) {
        candidate_offsets[num_candidates++] = s_cached_player_party_offset + (12 * sizeof(RawGbaPokemon));
    }
    if (s_cached_player_party_offset + (6 * sizeof(RawGbaPokemon)) + sizeof(RawGbaPokemon) <= ewram_size) {
        candidate_offsets[num_candidates++] = s_cached_player_party_offset + (6 * sizeof(RawGbaPokemon));
    }

    for (int c = 0; c < num_candidates; c++) {
        size_t off = candidate_offsets[c];
        const RawGbaPokemon* raw = (const RawGbaPokemon*)(ewram + off);

        // Fast reject: not an enemy mon
        if (raw->pid == 0 || raw->otid == 0 || raw->otid == player_otid) continue;
        if (raw->max_hp == 0 || raw->max_hp > 2000) continue;
        if (raw->current_hp > raw->max_hp) continue;
        // Do NOT reject fainted mon (raw->current_hp == 0)! Slot 0 is still slot 0 when fainted!
        if (raw->level == 0 || raw->level > 100) continue;
        if (raw->attack == 0 || raw->defense == 0) continue;

        ParsedPokemon test_mon;
        if (!parse_party_mon((const uint8_t*)raw, config->storage_layout, &test_mon)) continue;
        // Do NOT reject test_mon.current_hp == 0!

        // Found active enemy party!
        uint8_t count = 0;
        out_snapshot->members[count++] = test_mon;
        for (uint8_t slot = 1; slot < 6; slot++) {
            size_t next_off = off + (slot * sizeof(RawGbaPokemon));
            if (next_off + sizeof(RawGbaPokemon) > ewram_size) break;
            ParsedPokemon next_mon;
            if (parse_party_mon(ewram + next_off, config->storage_layout, &next_mon)) {
                out_snapshot->members[count++] = next_mon;
            } else break;
        }
        out_snapshot->count = count;
        s_cached_enemy_party_offset = (uint32_t)off;

        sync_live_enemy_battle_mon(ewram, ewram_size, config, NULL, out_snapshot);
        return count;
    }

    // Fallback: Full EWRAM scan for an active enemy party (wild or trainer battle)
    // Live parties in GBA games reside in the BSS area (>= 0x20000)
    size_t scan_start = 0x20000;
    if (scan_start + sizeof(RawGbaPokemon) < ewram_size) {
        size_t scan_end = ewram_size - sizeof(RawGbaPokemon);
        for (size_t off = scan_start; off <= scan_end; off += 4) {
            if (off == s_cached_player_party_offset) continue;
            const RawGbaPokemon* raw = (const RawGbaPokemon*)(ewram + off);
            if (raw->pid == 0 || raw->otid == 0 || raw->otid == player_otid) continue;
            if (raw->max_hp == 0 || raw->max_hp > 2000) continue;
            if (raw->current_hp > raw->max_hp) continue;
            if (raw->level == 0 || raw->level > 100) continue;
            if (raw->attack == 0 || raw->defense == 0) continue;

            // Ensure this is slot 0 of enemy party, not slot 1-5
            if (off >= sizeof(RawGbaPokemon)) {
                ParsedPokemon prev_mon;
                if (parse_party_mon(ewram + off - sizeof(RawGbaPokemon), config->storage_layout, &prev_mon)) {
                    continue; // Preceding slot is already a party mon
                }
            }

            ParsedPokemon test_mon;
            if (!parse_party_mon((const uint8_t*)raw, config->storage_layout, &test_mon)) continue;

            // Found enemy party via scan!
            uint8_t count = 0;
            out_snapshot->members[count++] = test_mon;
            for (uint8_t slot = 1; slot < 6; slot++) {
                size_t next_off = off + (slot * sizeof(RawGbaPokemon));
                if (next_off + sizeof(RawGbaPokemon) > ewram_size) break;
                ParsedPokemon next_mon;
                if (parse_party_mon(ewram + next_off, config->storage_layout, &next_mon)) {
                    out_snapshot->members[count++] = next_mon;
                } else break;
            }
            out_snapshot->count = count;
            s_cached_enemy_party_offset = (uint32_t)off;

            sync_live_enemy_battle_mon(ewram, ewram_size, config, NULL, out_snapshot);
            return count;
        }
    }

    s_cached_enemy_party_offset = 0;
    return 0;
}

uint8_t pokemon_read_enemy_party(
    const uint8_t* ewram,
    size_t ewram_size,
    const GameMemoryConfig* config,
    PartySnapshot* out_snapshot
) {
    return pokemon_read_enemy_party_gba(NULL, NULL, ewram, ewram_size, config, out_snapshot);
}

/**
 * Dedicated R.O.W.E. v2.1.9.1 Experimental packed 76-byte enemy party reader.
 *
 * R.O.W.E. leaves gEnemyPartyCount (0x02025126) at 0 during wild battles while storing the active
 * opponent in gEnemyParty (0x020252F0, 6 x 76-byte packed slots) and 96-byte gBattleMons
 * (0x02024C10, species:11 at +0x00, hp at +0x2A, personality at +0x4C, otId at +0x58).
 * Publish only mapped, present opponent battlers bound by PID + OTID coherence, preserving physical
 * slot indices and syncing live HP from gBattleMons.
 */
static uint8_t read_rowe_enemy_party(
    const uint8_t* ewram,
    size_t ewram_size,
    const GameMemoryConfig* config,
    const BattleStateRaw* state,
    PartySnapshot* out_snapshot
) {
    if (!state || state->lifecycle != BATTLE_LIFECYCLE_ACTIVE) {
        clear_battle_derived_cache();
        return 0;
    }
    if (!ewram || !config->enemy_party_offset ||
        (size_t)config->enemy_party_offset + ROWE_RAW_PARTY_BYTES > ewram_size ||
        !config->battle_mons_offset || config->battle_mons_size != 0x60u) {
        return 0;
    }

    PartySnapshot snapshot;
    memset(&snapshot, 0, sizeof(snapshot));
    snapshot.active_battler_slot = -1;
    snapshot.active_battler_index = -1;

    for (uint8_t b = 0; b < state->battlers_count && b < DUALDEX_MAX_BATTLERS; b++) {
        BattlerTacticalState tactical;
        read_battler_tactical_state(ewram, ewram_size, config, state, b, &tactical);
        if (!tactical.present || !position_is_opponent_side(tactical.position)) continue;
        if (tactical.party_index < 0 || tactical.party_index >= ROWE_RAW_CAPACITY) return 0;

        const uint8_t slot = (uint8_t)tactical.party_index;
        const uint8_t* raw = ewram + config->enemy_party_offset + ((size_t)slot * ROWE_RAW_SLOT_BYTES);
        RoweRawSlot raw_slot;
        if (!rowe_raw_decode_slot(raw, ROWE_RAW_SLOT_BYTES, &raw_slot) ||
            raw_slot.species == 0 || raw_slot.species >= 1960 ||
            raw_slot.max_hp == 0 || tactical.hp > raw_slot.max_hp) {
            return 0;
        }

        const size_t mon_off = (size_t)config->battle_mons_offset +
                               ((size_t)b * config->battle_mons_size);
        if (mon_off + config->battle_mons_size > ewram_size) return 0;
        const uint8_t* mon = ewram + mon_off;
        if (read32_le(mon + 0x4Cu) != raw_slot.pid ||
            read32_le(mon + 0x58u) != raw_slot.otid) {
            return 0;
        }

        populate_parsed_from_rowe_slot(&raw_slot, true, &snapshot.members[slot]);
        if (snapshot.count <= slot) snapshot.count = (uint8_t)(slot + 1);
        apply_battle_mon_hp(ewram, ewram_size, config, b, &tactical, &snapshot);
    }

    sync_live_enemy_battle_mon(ewram, ewram_size, config, state, &snapshot);
    *out_snapshot = snapshot;
    return snapshot.count;
}

uint8_t pokemon_read_enemy_party_gba(
    DualDexGbaReadFn read,
    void* user,
    const uint8_t* ewram,
    size_t ewram_size,
    const GameMemoryConfig* config,
    PartySnapshot* out_snapshot
) {
    if (!out_snapshot) return 0;
    memset(out_snapshot, 0, sizeof(PartySnapshot));
    out_snapshot->active_battler_slot = -1;
    out_snapshot->active_battler_index = -1;

    // Fail closed: enemy-party candidates are derived from layout offsets, so an unknown game
    // must not be read or scanned at all.
    if (!config_is_usable(config)) return 0;
    if (!ewram && (config->enemy_party_gba_address == 0 || !read)) return 0;

    BattleStateRaw battle_state;
    bool have_battle_state = false;
    if (read && ewram && config->battlers_count_offset != 0 && config->battle_type_flags_offset != 0) {
        have_battle_state = true;
        pokemon_read_battle_lifecycle(read, user, ewram, ewram_size, config, &battle_state);
    } else if (config->storage_layout == PKMN_STORAGE_ROWE_76 ||
               config->enemy_party_count_offset != 0 ||
               config->enemy_party_count_gba_address != 0) {
        // Authoritative / R.O.W.E. enemy layouts require the lifecycle gate; without an
        // absolute-address reader that gate is unavailable, so no opponent may be reported.
        return 0;
    }

    if (config->storage_layout == PKMN_STORAGE_ROWE_76) {
        if (!ewram || !have_battle_state) return 0;
        return read_rowe_enemy_party(ewram, ewram_size, config, &battle_state, out_snapshot);
    }

    const bool cfru_sibling = cfru_is_sibling_battle_layout(config);
    if (cfru_sibling &&
        (!have_battle_state || battle_state.battlers_count != 2 ||
         !cfru_captured_single_flags_match(config, battle_state.battle_type_flags))) {
        // Uncaptured mode: name no enemy, but keep the opponent tally so the resolver reports
        // UNKNOWN / AMBIGUOUS instead of claiming that nobody is there.
        if (have_battle_state && battle_state.lifecycle == BATTLE_LIFECYCLE_ACTIVE) {
            out_snapshot->opponent_battlers =
                count_active_opponent_battlers(ewram, ewram_size, config, &battle_state);
        }
        return 0;
    }
    if (config->game_id == GAME_UNBOUND || cfru_sibling) {
        if (!ewram) return 0;
        return read_unbound_enemy_party(ewram, ewram_size, config,
                                       have_battle_state ? &battle_state : NULL, out_snapshot);
    }
    if (config->enemy_party_count_offset != 0 || config->enemy_party_count_gba_address != 0) {
        return read_authoritative_enemy_party(read, user, ewram, ewram_size, config,
                                              have_battle_state ? &battle_state : NULL, out_snapshot);
    }
    if (!ewram) return 0;
    return read_heuristic_enemy_party(ewram, ewram_size, config, out_snapshot);
}

ActiveEnemyState pokemon_resolve_active_enemy(
    DualDexGbaReadFn read,
    void* user,
    const uint8_t* ewram,
    size_t ewram_size,
    const GameMemoryConfig* config,
    PartySnapshot* out_enemy_snapshot,
    ActiveEnemyInfo* out_info
) {
    ActiveEnemyInfo scratch;
    ActiveEnemyInfo* info = out_info ? out_info : &scratch;
    memset(info, 0, sizeof(*info));
    info->state = ACTIVE_ENEMY_UNKNOWN;
    info->battler_index = -1;
    info->party_slot = -1;

    PartySnapshot local_snapshot;
    PartySnapshot* snapshot = out_enemy_snapshot ? out_enemy_snapshot : &local_snapshot;
    if (out_enemy_snapshot) snapshot->active_battler_index = -1;

    if (!config_is_usable(config) || !read || !ewram || ewram_size == 0) {
        return ACTIVE_ENEMY_UNKNOWN;
    }
    if ((config->enemy_party_count_offset == 0 && config->storage_layout != PKMN_STORAGE_ROWE_76) ||
        (config->storage_layout == PKMN_STORAGE_ROWE_76 && config->enemy_party_offset == 0) ||
        config->battler_party_indexes_offset == 0 ||
        config->battler_positions_offset == 0 || config->battlers_count_offset == 0) {
        return ACTIVE_ENEMY_UNKNOWN;
    }

    const uint8_t count = pokemon_read_enemy_party_gba(read, user, ewram, ewram_size, config, snapshot);

    BattleStateRaw battle_state;
    pokemon_read_battle_lifecycle(read, user, ewram, ewram_size, config, &battle_state);

    info->opponent_battlers = snapshot->opponent_battlers;

    // Preserve the distinction the API makes between "the authoritative state says there is no
    // opponent" and "the authoritative state could not be read at all".
    switch (battle_state.lifecycle) {
        case BATTLE_LIFECYCLE_UNKNOWN:
            // The gate itself was unreadable. Claiming NONE_ACTIVE here would assert knowledge
            // DualDex does not have: it cannot tell "no battle" from "battle we cannot see".
            info->state = ACTIVE_ENEMY_UNKNOWN;
            return info->state;
        case BATTLE_LIFECYCLE_INACTIVE:
        case BATTLE_LIFECYCLE_INITIALIZING:
        case BATTLE_LIFECYCLE_ENDING:
            // The engine's own state says there is no presentable opponent right now.
            info->state = ACTIVE_ENEMY_NONE_ACTIVE;
            return info->state;
        case BATTLE_LIFECYCLE_ACTIVE:
            break;
        default:
            info->state = ACTIVE_ENEMY_UNKNOWN;
            return info->state;
    }
    if (info->opponent_battlers == 0) {
        info->state = ACTIVE_ENEMY_NONE_ACTIVE;
        return info->state;
    }
    if (info->opponent_battlers > 1) {
        info->state = ACTIVE_ENEMY_AMBIGUOUS;
        return info->state;
    }
    if (count == 0) {
        // A battle is active with one opponent battler, but the authoritative enemy party could
        // not be read. That is exactly the window where guessing would be wrong.
        info->state = ACTIVE_ENEMY_UNKNOWN;
        return info->state;
    }

    if (snapshot->active_battler_known) {
        info->state = ACTIVE_ENEMY_SLOT;
        info->party_slot = snapshot->active_battler_slot;
        info->battler_index = snapshot->active_battler_index;
        info->fainted = snapshot->members[snapshot->active_battler_slot].current_hp == 0;
        return info->state;
    }

    for (uint8_t b = 0; b < battle_state.battlers_count && b < DUALDEX_MAX_BATTLERS; b++) {
        BattlerTacticalState tactical;
        read_battler_tactical_state(ewram, ewram_size, config, &battle_state, b, &tactical);
        if (tactical.index_valid && position_is_opponent_side(tactical.position) && tactical.present) {
            info->battler_index = (int8_t)b;
            info->fainted = !tactical.alive;
            break;
        }
    }
    info->state = ACTIVE_ENEMY_UNKNOWN;
    return info->state;
}

bool pokemon_battle_is_single_opponent(
    DualDexGbaReadFn read,
    void* user,
    const uint8_t* ewram,
    size_t ewram_size,
    const GameMemoryConfig* config
) {
    ActiveEnemyInfo info;
    return pokemon_resolve_active_enemy(read, user, ewram, ewram_size, config, NULL, &info) ==
           ACTIVE_ENEMY_SLOT;
}

bool pokemon_read_player_location(
    const uint8_t* ewram,
    size_t ewram_size,
    const GameMemoryConfig* config,
    PlayerLocationRaw* out_location
) {
    return pokemon_read_player_location_gba(NULL, NULL, ewram, ewram_size, config, out_location);
}

/**
 * Resolve the active SaveBlock1 base through the compiled `gSaveBlock1Ptr` symbol.
 *
 * Heart & Soul 2.0.5 calls `SetSaveBlocksPointers()`, which does
 *     gSaveBlock1Ptr = (void *)(&gSaveblock1) + ((offset + Random()) & (SAVEBLOCK_MOVE_RANGE - 4));
 * so the active SaveBlock1 base is NOT the EWRAM base and not even a fixed address: it moves by
 * a 4-byte-aligned amount inside a 128-byte window on every save-block rebuild.
 *
 * The pointer is therefore read from IWRAM on every call, validated against the exact compiled
 * window, and translated through the region-checked reader. A pointer that is unreadable,
 * misaligned, outside the window, or whose SaveBlock1 would not fit in EWRAM fails closed; no
 * EWRAM scan or "plausible-looking" base is ever substituted.
 *
 * @param out_base Receives the absolute GBA address of the active SaveBlock1.
 */
static bool resolve_save_block1_base(
    DualDexGbaReadFn read,
    void* user,
    const GameMemoryConfig* config,
    uint32_t* out_base
) {
    if (!read || !config || !out_base) return false;
    if (config->save_block1_ptr_gba_address == 0) return false;
    if (config->save_block1_base_gba_address == 0 || config->save_block1_aslr_range < 4) return false;

    uint8_t raw[4];
    if (!read(user, config->save_block1_ptr_gba_address, raw, sizeof(raw))) {
        return false; // gSaveBlock1Ptr is not readable through a verified region.
    }

    uint32_t base = read32_le(raw);

    // The pointer is a 32-bit GBA address; anything outside 32-bit EWRAM is already invalid.
    if (base < DUALDEX_GBA_EWRAM_BASE ||
        base >= DUALDEX_GBA_EWRAM_BASE + DUALDEX_GBA_EWRAM_SIZE) {
        return false;
    }

    // `SetSaveBlocksPointers` aligns the offset to 4 bytes, so an unaligned base did not come
    // from the game's own save-block setup.
    if ((base & 0x3u) != 0) return false;

    // The randomized window starts at the compiled gSaveblock1 symbol. Requiring the base to
    // fall inside it rejects both a stale pointer from another ROM and EWRAM base itself.
    uint32_t window_start = config->save_block1_base_gba_address;
    uint32_t window_last = window_start + config->save_block1_aslr_range - 4;
    if (base < window_start || base > window_last) return false;

    // The whole SaveBlock1 must still live inside EWRAM from that base.
    if (config->save_block1_size == 0) return false;
    if (base > DUALDEX_GBA_EWRAM_BASE + DUALDEX_GBA_EWRAM_SIZE - config->save_block1_size) {
        return false;
    }

    *out_base = base;
    return true;
}

static bool decode_location_fields(
    const uint8_t* sb1,
    size_t sb1_available,
    const GameMemoryConfig* config,
    PlayerLocationRaw* out_location
) {
    // The highest field this reader touches is escapeWarp (WarpData, 8 bytes) and the reader
    // only proceeds when the whole span is present, so a truncated range can never be read past.
    size_t needed = config->save_block1_escape_warp_offset + 8;
    if (config->save_block1_location_offset + 8 > needed) {
        needed = config->save_block1_location_offset + 8;
    }
    if (config->save_block1_pos_offset + 4 > needed) {
        needed = config->save_block1_pos_offset + 4;
    }
    if (sb1_available < needed) return false;

    const uint8_t* pos = sb1 + config->save_block1_pos_offset;
    const uint8_t* location = sb1 + config->save_block1_location_offset;
    const uint8_t* escape = sb1 + config->save_block1_escape_warp_offset;

    // Coords16 pos
    int16_t pos_x = (int16_t)read16_le(pos + 0);
    int16_t pos_y = (int16_t)read16_le(pos + 2);

    // WarpData location: s8 mapGroup, s8 mapNum, s8 warpId, padding, s16 x, s16 y
    int16_t map_group = (int16_t)(int8_t)location[0];
    int16_t map_num = (int16_t)(int8_t)location[1];
    int8_t warp_id = (int8_t)location[2];
    int16_t warp_x = (int16_t)read16_le(location + 4);
    int16_t warp_y = (int16_t)read16_le(location + 6);

    // WarpData escapeWarp
    int16_t esc_group = (int16_t)(int8_t)escape[0];
    int16_t esc_num = (int16_t)(int8_t)escape[1];

    // Preserve the legacy bound unless this layout declares a verified wider domain.
    int16_t max_map_group = config->location_max_map_group ? config->location_max_map_group : 35;
    if (map_group < 0 || map_group > max_map_group || map_num < 0 || map_num > 130) {
        return false;
    }

    out_location->map_group = map_group;
    out_location->map_num = map_num;
    out_location->warp_id = warp_id;
    out_location->x = warp_x;
    out_location->y = warp_y;
    out_location->local_x = pos_x;
    out_location->local_y = pos_y;
    out_location->escape_map_group = esc_group;
    out_location->escape_map_num = esc_num;
    // CFRU map groups do not establish FireRed-style indoor/outdoor semantics.
    out_location->is_indoors = config->storage_layout != PKMN_STORAGE_CFRU &&
                               config->storage_layout != PKMN_STORAGE_CFRU_UNVERIFIED &&
                               map_group != 0;
    out_location->is_valid = true;
    return true;
}

static size_t save_block1_location_span(const GameMemoryConfig* config) {
    size_t span = config->save_block1_escape_warp_offset + 8;
    if (config->save_block1_location_offset + 8 > span) span = config->save_block1_location_offset + 8;
    if (config->save_block1_pos_offset + 4 > span) span = config->save_block1_pos_offset + 4;
    return span;
}

bool pokemon_read_player_location_gba(
    DualDexGbaReadFn read,
    void* user,
    const uint8_t* ewram,
    size_t ewram_size,
    const GameMemoryConfig* config,
    PlayerLocationRaw* out_location
) {
    if (!out_location) return false;
    memset(out_location, 0, sizeof(PlayerLocationRaw));

    // Fail closed: an unknown game has no SaveBlock1 layout at all.
    if (!config_is_usable(config)) return false;

    // Layouts whose active SaveBlock1 base comes from a compiled pointer symbol. The pointer and
    // the fields are both read through the bounds-checked absolute-address reader, so no raw
    // pointer arithmetic escapes to a caller.
    if (config->save_block1_ptr_gba_address != 0) {
        uint32_t base = 0;
        if (!resolve_save_block1_base(read, user, config, &base)) return false;

        uint8_t sb1[64];
        size_t span = save_block1_location_span(config);
        if (span > sizeof(sb1)) return false;

        if (!read(user, base, sb1, span)) return false;
        return decode_location_fields(sb1, span, config, out_location);
    }

    // Expansion, CFRU, and R.O.W.E. 76-byte need their own verified SaveBlock1 pointer path,
    // never a static or legacy guess. ASLR-windowed SaveBlock1 layouts also require a pointer symbol.
    if (config->storage_layout == PKMN_STORAGE_EXPANSION ||
        config->storage_layout == PKMN_STORAGE_CFRU ||
        config->storage_layout == PKMN_STORAGE_CFRU_UNVERIFIED ||
        config->storage_layout == PKMN_STORAGE_ROWE_76 ||
        config->save_block1_aslr_range != 0) return false;

    // Static SaveBlock1 (e.g. Ruby/Sapphire fixed EWRAM gSaveBlock1 at 0x02025734).
    if (config->save_block1_base_gba_address != 0) {
        uint8_t sb1[64];
        size_t span = save_block1_location_span(config);
        if (span > sizeof(sb1) || config->save_block1_size < span) return false;

        if (!read_party_region(read, user, ewram, ewram_size,
                               config->save_block1_base_gba_address, 0, sb1, span)) {
            return false;
        }
        return decode_location_fields(sb1, span, config, out_location);
    }

    // Legacy layouts: SaveBlock1 is located relative to the live party offset.
    if (!ewram || ewram_size == 0) return false;

    const uint8_t* sb1 = NULL;
    uint32_t party_off = s_cached_player_party_offset;
    if (party_off == 0) {
        if (config->player_party_offset > 0 && config->player_party_offset + 100 <= ewram_size) {
            party_off = (uint32_t)config->player_party_offset;
        }
    }

    if (party_off == 0) return false;

    // In Emerald / Ruby / Sapphire: SaveBlock1.playerParty is at offset 0x238
    // In FireRed / LeafGreen: SaveBlock1.playerParty is at offset 0x38
    bool is_firered = (config->game_id == GAME_FIRERED);
    size_t sb1_party_offset = is_firered ? 0x38 : 0x238;

    if (party_off >= sb1_party_offset && party_off - sb1_party_offset + sizeof(PlayerLocationRaw) <= ewram_size) {
        sb1 = ewram + (party_off - sb1_party_offset);
    } else {
        return false;
    }

    GameMemoryConfig legacy = *config;
    legacy.save_block1_pos_offset = 0x00;
    legacy.save_block1_location_offset = 0x04;
    legacy.save_block1_escape_warp_offset = 0x24;

    return decode_location_fields(sb1, ewram_size - (size_t)(sb1 - ewram), &legacy, out_location);
}

// ---------------------------------------------------------------------------
// Heart & Soul 2.0.5 ChallengeSettings (SaveBlock3) reader.
//
// The struct is 32 bytes at SaveBlock3 + 16, and SaveBlock3 never moves:
// SetSaveBlocksPointers() re-bases only gSaveBlock2Ptr/gSaveBlock1Ptr/
// gPokemonStoragePtr, and gSaveBlock3Ptr is statically initialised to
// &gSaveblock3 (src/load_save.c). The pointer is still read from IWRAM through
// the bounds-checked reader on every call and required to equal the compiled
// base exactly, so an unreadable IWRAM byte, a stale pointer, or a pointer from
// a different binary can only fail closed.
//
// Field positions come from the generated layout table
// (native/src/hns_challenge_settings_layout_gen.h), compiled evidence from the
// pinned upstream source — never from this file's own copy of the struct.
// ---------------------------------------------------------------------------

#include "hns_challenge_settings_layout_gen.h"

static void zero_challenge_settings_snapshot(ChallengeSettingsSnapshot* out) {
    memset(out, 0, sizeof(*out));
    out->status = CHALLENGE_SETTINGS_UNAVAILABLE;
}

static void challenge_field_set(ChallengeSettingField* field,
                                const HnsChallengeFieldLayout* layout,
                                uint8_t byte_value) {
    uint8_t raw = (byte_value >> layout->bit_offset) & layout->domain_mask;
    field->observed = true;
    field->raw = raw;
    field->invalid = ((layout->valid_values >> raw) & 1u) == 0u;
}

static const HnsChallengeFieldLayout* challenge_layout_by_name(const char* name) {
    for (size_t i = 0; i < HNS_CHALLENGE_FIELD_COUNT; i++) {
        if (strcmp(HNS_CHALLENGE_FIELD_LAYOUT[i].name, name) == 0) {
            return &HNS_CHALLENGE_FIELD_LAYOUT[i];
        }
    }
    return NULL; // unreachable: the generated table is fixed
}

static void decode_challenge_fields(
    const uint8_t* cs_bytes,
    size_t cs_available,
    ChallengeSettingsSnapshot* out
) {
    if (cs_available < HNS_CHALLENGE_SETTINGS_SIZEOF) return; // truncated

    static const char* k_field_names[] = {
        "optionStyle",
        "tx_Mode_Fairy_Types",
        "tx_Random_Type",
        "tx_Random_TypeEffectiveness",
        "tx_Random_Abilities",
        "tx_Random_Moves",
        "tx_Challenges_NoEVs",
        "tx_Challenges_BaseStatEqualizer",
        "tx_Challenges_Mirror",
        "tx_Challenges_Mirror_Thief",
        "tx_Challenges_TrainerScalingIVs",
        "tx_Challenges_TrainerScalingEVs",
        "tx_Challenges_MaxPartyIVs",
        "tx_Mode_Sturdy",
        "tx_Challenges_LevelCap",
        "tx_Challenges_ExpMultiplier",
        "tx_Mode_Legendary_Abilities"
    };
    ChallengeSettingField* k_field_targets[] = {
        &out->option_style,
        &out->tx_mode_fairy_types,
        &out->tx_random_type,
        &out->tx_random_type_effectiveness,
        &out->tx_random_abilities,
        &out->tx_random_moves,
        &out->tx_challenges_no_evs,
        &out->tx_challenges_base_stat_equalizer,
        &out->tx_challenges_mirror,
        &out->tx_challenges_mirror_thief,
        &out->tx_challenges_trainer_scaling_ivs,
        &out->tx_challenges_trainer_scaling_evs,
        &out->tx_challenges_max_party_ivs,
        &out->tx_mode_sturdy,
        &out->tx_challenges_level_cap,
        &out->tx_challenges_exp_multiplier,
        &out->tx_mode_legendary_abilities
    };

    bool any_invalid = false;
    for (size_t i = 0; i < sizeof(k_field_names) / sizeof(k_field_names[0]); i++) {
        const HnsChallengeFieldLayout* layout = challenge_layout_by_name(k_field_names[i]);
        if (!layout) {
            // The generated table is fixed at compile time; a missing entry is
            // a build error, not a runtime condition. Fail closed anyway.
            return;
        }
        if ((size_t)layout->byte_offset >= HNS_CHALLENGE_SETTINGS_SIZEOF) return;
        challenge_field_set(k_field_targets[i], layout, cs_bytes[layout->byte_offset]);
        if (k_field_targets[i]->invalid) any_invalid = true;
    }

    out->status = any_invalid
        ? CHALLENGE_SETTINGS_OBSERVED_INVALID
        : CHALLENGE_SETTINGS_OBSERVED;
}

bool pokemon_read_challenge_settings_gba(
    DualDexGbaReadFn read,
    void* user,
    const uint8_t* ewram,
    size_t ewram_size,
    const GameMemoryConfig* config,
    ChallengeSettingsSnapshot* out_snapshot
) {
    (void)ewram;
    (void)ewram_size;

    if (!out_snapshot) return false;
    zero_challenge_settings_snapshot(out_snapshot);
    if (!read || !config || !config_is_usable(config)) return false;

    // Only a layout that explicitly declares SaveBlock3 may authorize this read.
    // Every other game's config leaves both addresses zero, so a wrong profile
    // (or a GAME_UNKNOWN ROM) can never inherit the H&S layout.
    if (config->save_block3_ptr_gba_address == 0 ||
        config->save_block3_base_gba_address == 0) {
        return false;
    }

    uint8_t raw_ptr[4];
    if (!read(user, config->save_block3_ptr_gba_address, raw_ptr, sizeof(raw_ptr))) {
        return false; // gSaveBlock3Ptr is not readable through a verified region.
    }
    uint32_t base = read32_le(raw_ptr);

    // SaveBlock3 is statically initialised to the compiled gSaveblock3 symbol
    // and is never re-based, so only the exact compiled address is valid.
    if (base != config->save_block3_base_gba_address) return false;

    // The whole struct must sit inside EWRAM.
    uint32_t cs_base = base + HNS_SAVEBLOCK3_CHALLENGE_SETTINGS_OFFSET;
    if (cs_base < DUALDEX_GBA_EWRAM_BASE ||
        cs_base > DUALDEX_GBA_EWRAM_BASE + DUALDEX_GBA_EWRAM_SIZE -
            HNS_CHALLENGE_SETTINGS_SIZEOF) {
        return false;
    }

    uint8_t cs_bytes[HNS_CHALLENGE_SETTINGS_SIZEOF];
    if (!read(user, cs_base, cs_bytes, sizeof(cs_bytes))) {
        return false; // truncated/unreadable window: never a partial snapshot.
    }

    decode_challenge_fields(cs_bytes, sizeof(cs_bytes), out_snapshot);
    if (out_snapshot->status == CHALLENGE_SETTINGS_UNAVAILABLE) {
        zero_challenge_settings_snapshot(out_snapshot);
        return false;
    }
    return true;
}

// ---------------------------------------------------------------------------
// Live battler runtime state (issue #9): authoritative gBattleMons observation.
// ---------------------------------------------------------------------------

/**
 * True when the layout declares the live ability/types fields.
 *
 * Every non-H&S layout leaves all five fields zero, so this is the gate that makes an
 * unsupported game fail closed instead of reinterpreting its (different-sized) BattlePokemon
 * through the H&S 2.0.5 structure.
 */
static bool battle_pokemon_layout_declared(const GameMemoryConfig* config) {
    return config->battle_mons_ability_offset != 0 &&
           config->battle_mons_ability_size != 0 &&
           config->battle_mons_types_offset != 0 &&
           config->battle_mons_type_count != 0 &&
           config->battle_mons_type_width != 0 &&
           config->battle_mons_item_offset != 0 &&
           config->battle_mons_item_size != 0 &&
           config->battle_mons_attack_offset != 0 &&
           config->battle_mons_attack_size != 0 &&
           config->battle_mons_defense_offset != 0 &&
           config->battle_mons_defense_size != 0 &&
           config->battle_mons_speed_offset != 0 &&
           config->battle_mons_speed_size != 0 &&
           config->battle_mons_spattack_offset != 0 &&
           config->battle_mons_spattack_size != 0 &&
           config->battle_mons_spdefense_offset != 0 &&
           config->battle_mons_spdefense_size != 0 &&
           config->battle_mons_stat_stages_offset != 0 &&
           config->battle_mons_max_hp_offset != 0 &&
           config->battle_mons_status_offset != 0 &&
           config->battle_mons_volatiles_offset != 0 &&
           config->field_statuses_offset != 0 &&
           config->battle_weather_offset != 0 &&
           config->side_statuses_offset != 0 &&
           config->side_statuses_stride != 0 &&
           config->battle_struct_ptr_offset != 0;
}

/**
 * Drift guard: a layout that declares the live fields must equal the generated ABI table
 * exactly. Only a layout that names itself after this ABI is allowed to pass, so a stale or
 * hand-edited config can never authorize a read at guessed offsets.
 */
static bool battle_pokemon_layout_matches_pinned_abi(const GameMemoryConfig* config) {
    return config->battle_mons_size == HNS_BATTLE_POKEMON_SIZEOF &&
           HNS_BATTLE_POKEMON_SPECIES_OFFSET + HNS_BATTLE_POKEMON_SPECIES_SIZE <= HNS_BATTLE_POKEMON_SIZEOF &&
           config->battle_mons_ability_offset == HNS_BATTLE_POKEMON_ABILITY_OFFSET &&
           config->battle_mons_ability_size == HNS_BATTLE_POKEMON_ABILITY_SIZE &&
           config->battle_mons_types_offset == HNS_BATTLE_POKEMON_TYPES_OFFSET &&
           config->battle_mons_type_count == HNS_BATTLE_POKEMON_TYPE_COUNT &&
           config->battle_mons_type_width == HNS_BATTLE_POKEMON_TYPE_ELEMENT_SIZE &&
           config->battle_mons_item_offset == HNS_BATTLE_POKEMON_ITEM_OFFSET &&
           config->battle_mons_item_size == HNS_BATTLE_POKEMON_ITEM_SIZE &&
           config->battle_mons_attack_offset == HNS_BATTLE_POKEMON_ATTACK_OFFSET &&
           config->battle_mons_attack_size == HNS_BATTLE_POKEMON_ATTACK_SIZE &&
           config->battle_mons_defense_offset == HNS_BATTLE_POKEMON_DEFENSE_OFFSET &&
           config->battle_mons_defense_size == HNS_BATTLE_POKEMON_DEFENSE_SIZE &&
           config->battle_mons_speed_offset == HNS_BATTLE_POKEMON_SPEED_OFFSET &&
           config->battle_mons_speed_size == HNS_BATTLE_POKEMON_SPEED_SIZE &&
           config->battle_mons_spattack_offset == HNS_BATTLE_POKEMON_SPATTACK_OFFSET &&
           config->battle_mons_spattack_size == HNS_BATTLE_POKEMON_SPATTACK_SIZE &&
           config->battle_mons_spdefense_offset == HNS_BATTLE_POKEMON_SPDEFENSE_OFFSET &&
           config->battle_mons_spdefense_size == HNS_BATTLE_POKEMON_SPDEFENSE_SIZE &&
           config->battle_mons_stat_stages_offset == HNS_BATTLE_POKEMON_STAT_STAGES_OFFSET &&
           config->battle_mons_max_hp_offset == HNS_LIVE_BP_MAX_HP_OFFSET &&
           config->battle_mons_status_offset == HNS_LIVE_BP_STATUS_OFFSET &&
           config->battle_mons_personality_offset == HNS_LIVE_BP_PERSONALITY_OFFSET &&
           config->battle_mons_personality_size == HNS_LIVE_BP_PERSONALITY_SIZE &&
           config->battle_mons_volatiles_offset == HNS_LIVE_BP_VOLATILES_OFFSET &&
           config->battle_mons_volatile_electrified_bit == HNS_LIVE_BP_VOLATILE_ELECTRIFIED_BIT &&
           config->battle_mons_volatile_glaive_rush_bit == HNS_LIVE_BP_VOLATILE_GLAIVE_RUSH_BIT &&
           config->battle_mons_volatile_minimize_bit == HNS_LIVE_BP_VOLATILE_MINIMIZE_BIT &&
           config->battle_mons_volatile_semi_invulnerable_bit == HNS_LIVE_BP_VOLATILE_SEMI_INVULNERABLE_BIT &&
           config->battle_mons_volatile_semi_invulnerable_width == HNS_LIVE_BP_VOLATILE_SEMI_INVULNERABLE_WIDTH &&
           config->battle_mons_volatile_charge_timer_bit == HNS_LIVE_BP_VOLATILE_CHARGE_TIMER_BIT &&
           config->battle_mons_volatile_charge_timer_width == HNS_LIVE_BP_VOLATILE_CHARGE_TIMER_WIDTH &&
           config->battle_mons_volatile_tar_shot_bit == HNS_LIVE_BP_VOLATILE_TAR_SHOT_BIT &&
           config->battle_mons_volatile_foresight_bit == HNS_LIVE_BP_VOLATILE_FORESIGHT_BIT &&
           config->battle_mons_volatile_miracle_eye_bit == HNS_LIVE_BP_VOLATILE_MIRACLE_EYE_BIT &&
           config->battle_mons_volatile_root_bit == HNS_LIVE_BP_VOLATILE_ROOT_BIT &&
           config->battle_mons_volatile_smack_down_bit == HNS_LIVE_BP_VOLATILE_SMACK_DOWN_BIT &&
           config->battle_mons_volatile_telekinesis_bit == HNS_LIVE_BP_VOLATILE_TELEKINESIS_BIT &&
           config->battle_mons_volatile_magnet_rise_bit == HNS_LIVE_BP_VOLATILE_MAGNET_RISE_BIT &&
           config->battle_mons_volatile_gastro_acid_bit == HNS_LIVE_BP_VOLATILE_GASTRO_ACID_BIT &&
           config->battle_mons_volatile_roost_active_bit == HNS_LIVE_BP_VOLATILE_ROOST_ACTIVE_BIT &&
           config->battle_mons_volatile_substitute_bit == HNS_LIVE_BP_VOLATILE_SUBSTITUTE_BIT &&
           config->battle_mons_volatile_endured_bit == HNS_LIVE_BP_VOLATILE_ENDURED_BIT &&
           config->battle_mons_volatile_slow_start_timer_bit == HNS_LIVE_BP_VOLATILE_SLOW_START_TIMER_BIT &&
           config->battle_mons_volatile_slow_start_timer_width == HNS_LIVE_BP_VOLATILE_SLOW_START_TIMER_WIDTH &&
           config->battle_mons_volatile_flash_fire_boosted_bit == HNS_LIVE_BP_VOLATILE_FLASH_FIRE_BOOSTED_BIT &&
           config->battle_mons_volatile_transformed_bit == HNS_LIVE_BP_VOLATILE_TRANSFORMED_BIT &&
           config->battle_mons_volatile_booster_energy_activated_bit == HNS_LIVE_BP_VOLATILE_BOOSTER_ENERGY_ACTIVATED_BIT &&
           config->battle_mons_volatile_paradox_boosted_stat_bit == HNS_LIVE_BP_VOLATILE_PARADOX_BOOSTED_STAT_BIT &&
           config->battle_mons_volatile_paradox_boosted_stat_width == HNS_LIVE_BP_VOLATILE_PARADOX_BOOSTED_STAT_WIDTH &&
           config->battle_mons_volatile_vessel_of_ruin_bit == HNS_LIVE_BP_VOLATILE_VESSEL_OF_RUIN_BIT &&
           config->battle_mons_volatile_sword_of_ruin_bit == HNS_LIVE_BP_VOLATILE_SWORD_OF_RUIN_BIT &&
           config->battle_mons_volatile_tablets_of_ruin_bit == HNS_LIVE_BP_VOLATILE_TABLETS_OF_RUIN_BIT &&
           config->battle_mons_volatile_beads_of_ruin_bit == HNS_LIVE_BP_VOLATILE_BEADS_OF_RUIN_BIT &&
           config->battle_mons_volatile_embargo_bit == HNS_LIVE_BP_VOLATILE_EMBARGO_BIT &&
           config->battle_mons_volatile_metronome_item_counter_bit == HNS_LIVE_BP_VOLATILE_METRONOME_ITEM_COUNTER_BIT &&
           config->battle_mons_volatile_metronome_item_counter_width == HNS_LIVE_BP_VOLATILE_METRONOME_ITEM_COUNTER_WIDTH &&
           config->battle_mons_volatile_transformed_mon_species_bit == HNS_LIVE_BP_VOLATILE_TRANSFORMED_MON_SPECIES_BIT &&
           config->battle_mons_volatile_transformed_mon_species_width == HNS_LIVE_BP_VOLATILE_TRANSFORMED_MON_SPECIES_WIDTH &&
           config->battle_struct_gimmick_offset == HNS_LIVE_BATTLE_STRUCT_GIMMICK_OFFSET &&
           config->battle_struct_event_state_offset == HNS_LIVE_BATTLE_STRUCT_EVENT_STATE_OFFSET &&
           config->event_state_switch_in_bit == HNS_LIVE_EVENT_STATE_SWITCH_IN_BIT &&
           config->event_state_switch_in_width == HNS_LIVE_EVENT_STATE_SWITCH_IN_WIDTH &&
           config->battle_struct_battler_state_offset == HNS_LIVE_BATTLE_STRUCT_BATTLER_STATE_OFFSET &&
           config->battler_state_size == HNS_LIVE_BATTLER_STATE_SIZE &&
           config->battler_state_switch_in_bit == HNS_LIVE_BATTLER_STATE_SWITCH_IN_BIT &&
           config->battler_state_is_first_turn_bit == HNS_LIVE_BATTLER_STATE_IS_FIRST_TURN_BIT &&
           config->battler_state_is_first_turn_width == HNS_LIVE_BATTLER_STATE_IS_FIRST_TURN_WIDTH &&
           config->battle_gimmick_usable_offset == HNS_LIVE_BATTLE_GIMMICK_USABLE_OFFSET &&
           config->battle_gimmick_player_select_offset == HNS_LIVE_BATTLE_GIMMICK_PLAYER_SELECT_OFFSET &&
           config->battle_gimmick_dynamax_value == HNS_LIVE_GIMMICK_DYNAMAX_VALUE &&
           config->battle_action_use_move_value == HNS_LIVE_B_ACTION_USE_MOVE &&
           config->battle_action_exec_script_value == HNS_LIVE_B_ACTION_EXEC_SCRIPT &&
           config->battle_current_move_gba_address == HNS_LIVE_GCURRENTMOVE_GBA_ADDRESS &&
           config->run_turn_actions_func_ptr == HNS_LIVE_RUN_TURN_ACTIONS_FUNC_PTR &&
           config->battle_main_cb1_func_ptr == HNS_LIVE_BATTLE_MAIN_CB1_FUNC_PTR &&
           config->battle_main_cb1_offset == HNS_LIVE_MAIN_CALLBACK1_OFFSET &&
           config->battle_turn_action_number_gba_address == HNS_LIVE_GCURRENTTURNACTIONNUMBER_GBA_ADDRESS &&
           config->battle_actions_by_turn_order_gba_address == HNS_LIVE_GACTIONSBYTURNORDER_GBA_ADDRESS &&
           config->battle_battler_by_turn_order_gba_address == HNS_LIVE_GBATTLERBYTURNORDER_GBA_ADDRESS &&
           config->battle_current_action_func_id_gba_address == HNS_LIVE_GCURRENTACTIONFUNCID_GBA_ADDRESS &&
           config->battle_battler_attacker_gba_address == HNS_LIVE_GBATTLERATTACKER_GBA_ADDRESS &&
           config->battle_battlers_count_gba_address == HNS_LIVE_GBATTLERSCOUNT_GBA_ADDRESS &&
           config->battle_struct_supreme_overlord_counter_offset == HNS_LIVE_BATTLE_STRUCT_SUPREME_OVERLORD_COUNTER_OFFSET &&
           config->supreme_overlord_counter_stride == HNS_LIVE_SUPREME_OVERLORD_COUNTER_STRIDE &&
           config->supreme_overlord_counter_count == HNS_LIVE_SUPREME_OVERLORD_COUNTER_COUNT &&
           config->max_battlers_count == HNS_LIVE_MAX_BATTLERS_COUNT &&
           config->switch_in_events_count == HNS_LIVE_SWITCH_IN_EVENTS_COUNT &&
           config->battle_gimmick_active_offset == HNS_LIVE_BATTLE_GIMMICK_ACTIVE_OFFSET &&
           config->battle_gimmick_side_stride == HNS_LIVE_BATTLE_GIMMICK_PARTY_COUNT &&
           config->battle_gimmick_party_count == HNS_LIVE_BATTLE_GIMMICK_PARTY_COUNT &&
           config->battle_gimmick_count == HNS_LIVE_BATTLE_GIMMICK_COUNT &&
           config->battle_struct_party_state_offset == HNS_LIVE_BATTLE_STRUCT_PARTY_STATE_OFFSET &&
           config->party_state_entry_size == HNS_LIVE_PARTY_STATE_SIZE &&
           config->party_state_side_stride == HNS_LIVE_BATTLE_PARTY_STATE_SIDE_STRIDE &&
           config->party_state_side_count == HNS_LIVE_BATTLE_PARTY_STATE_SIDE_COUNT &&
           config->party_state_party_count == HNS_LIVE_BATTLE_PARTY_STATE_PARTY_COUNT &&
           config->party_state_ate_berry_bit == HNS_LIVE_PARTY_STATE_ATE_BERRY_BIT;
}

/*
 * Read the pinned switch-in event state and stable action-selection callback.
 * `BATTLE_LIFECYCLE_ACTIVE` proves only that the battle topology is valid. The event counter and
 * BattlerState.switchIn flags reset inside Cmd_switchineffects, after Cmd_switchindataupdate has
 * already installed the replacement battler. gBattleMainFunc remains outside the action-selection
 * callback across the entire action/script/controller sequence, including that earlier window.
 * A settled proof therefore requires the event sentinel, clear active switchIn flags, and the
 * exact action-selection callback. Any missing read leaves the phase unobserved.
 */
static bool read_switch_in_phase(
    DualDexGbaReadFn read,
    void* user,
    size_t ewram_size,
    const GameMemoryConfig* config,
    uint8_t battlers_count,
    BattlerRuntimeState* out_state
) {
    if (!read || !config || !out_state || config->battle_struct_ptr_offset == 0 ||
        (battlers_count != 2 && battlers_count != 4) ||
        battlers_count > config->max_battlers_count || config->battler_state_size == 0 ||
        config->event_state_switch_in_width == 0 || config->event_state_switch_in_width > 16 ||
        config->battle_main_func_gba_address != HNS_LIVE_BATTLE_MAIN_FUNC_GBA_ADDRESS ||
        config->action_selection_func_ptr != HNS_LIVE_ACTION_SELECTION_FUNC_PTR) {
        return false;
    }

    uint8_t ptr_bytes[4];
    if (config->battle_struct_ptr_offset > ewram_size ||
        sizeof(ptr_bytes) > ewram_size - config->battle_struct_ptr_offset ||
        !read(user, DUALDEX_GBA_EWRAM_BASE + config->battle_struct_ptr_offset,
              ptr_bytes, sizeof(ptr_bytes))) {
        return false;
    }
    const uint32_t bs_ptr = read32_le(ptr_bytes);
    if (bs_ptr < DUALDEX_GBA_EWRAM_BASE) return false;
    const size_t bs_offset = (size_t)(bs_ptr - DUALDEX_GBA_EWRAM_BASE);
    if (bs_offset >= ewram_size) return false;

    const uint32_t event_byte_offset = config->event_state_switch_in_bit / 8u;
    const uint32_t event_bit_offset = config->event_state_switch_in_bit % 8u;
    const uint32_t event_byte_count = (event_bit_offset + config->event_state_switch_in_width + 7u) / 8u;
    if (event_byte_count == 0 || event_byte_count > 4 ||
        bs_offset > ewram_size || config->battle_struct_event_state_offset > ewram_size - bs_offset ||
        event_byte_offset > ewram_size - bs_offset - config->battle_struct_event_state_offset ||
        event_byte_count > ewram_size - bs_offset - config->battle_struct_event_state_offset - event_byte_offset) {
        return false;
    }
    uint8_t event_bytes[4] = {0};
    const uint32_t event_address = DUALDEX_GBA_EWRAM_BASE +
        (uint32_t)(bs_offset + config->battle_struct_event_state_offset + event_byte_offset);
    if (!read(user, event_address, event_bytes, event_byte_count)) return false;
    uint32_t event_word = 0;
    for (uint32_t i = 0; i < event_byte_count; i++) {
        event_word |= (uint32_t)event_bytes[i] << (8u * i);
    }
    const uint32_t event_mask = (1u << config->event_state_switch_in_width) - 1u;
    const uint32_t event_index = (event_word >> event_bit_offset) & event_mask;

    bool any_battler_switching_in = false;
    const uint32_t flag_byte_offset = config->battler_state_switch_in_bit / 8u;
    const uint32_t flag_bit_offset = config->battler_state_switch_in_bit % 8u;
    for (uint8_t battler = 0; battler < battlers_count; battler++) {
        const size_t state_offset = bs_offset + config->battle_struct_battler_state_offset +
            (size_t)battler * config->battler_state_size;
        if (state_offset > ewram_size || config->battler_state_size > ewram_size - state_offset ||
            flag_byte_offset >= config->battler_state_size) {
            return false;
        }
        uint8_t flag_byte = 0;
        const uint32_t flag_address = DUALDEX_GBA_EWRAM_BASE +
            (uint32_t)(state_offset + flag_byte_offset);
        if (!read(user, flag_address, &flag_byte, sizeof(flag_byte))) return false;
        any_battler_switching_in |= ((flag_byte >> flag_bit_offset) & 1u) != 0;
    }

    uint8_t main_func_bytes[4];
    if (!read(user, config->battle_main_func_gba_address,
              main_func_bytes, sizeof(main_func_bytes))) return false;
    const bool action_selection_stable =
        read32_le(main_func_bytes) == config->action_selection_func_ptr;

    out_state->switch_in_phase_observed = true;
    out_state->switch_in_events_settled =
        event_index == config->switch_in_events_count && !any_battler_switching_in &&
        action_selection_stable;
    return true;
}

bool pokemon_read_hns_badge_state_gba(
    DualDexGbaReadFn read,
    void* user,
    const GameMemoryConfig* config,
    HnsBadgeState* out_badges
) {
    if (!out_badges) return false;
    memset(out_badges, 0, sizeof(*out_badges));
    if (!read || !config || !config_is_usable(config)) return false;
    if (config->save_block1_badges_offset == 0) return false;
    uint32_t sb1_base = 0;
    if (!resolve_save_block1_base(read, user, config, &sb1_base)) return false;

    /*
     * H&S 2.0.5 badge flags, derived from the pinned upstream source
     * (pokehns-expansion commit 1f42b74, include/constants/flags.h and
     *  include/config/battle.h):
     *
     *   SYSTEM_FLAGS             = 0x860
     *   FLAG_BADGE01_GET (Atk)   = 0x867  -> flags[0x867/8]=flags[0x10C], bit 7
     *   FLAG_BADGE03_GET (Spe)   = 0x869  -> flags[0x869/8]=flags[0x10D], bit 1
     *   FLAG_BADGE06_GET (Def)   = 0x86C  -> flags[0x86C/8]=flags[0x10D], bit 4
     *   FLAG_BADGE07_GET (SpA+SpD)= 0x86D -> flags[0x86D/8]=flags[0x10D], bit 5
     *
     *   SaveBlock1.flags starts at save_block1_flags_offset (0x198C from sb1).
     *   flags[0x10C] is at sb1+0x198C+0x10C = sb1+0x1A98.
     *   flags[0x10D] is at sb1+0x198C+0x10D = sb1+0x1A99.
     *
     *   save_block1_badges_offset is pinned to 0x1A98 (the offset of flags[0x10C]
     *   from the start of SaveBlock1). The second badge byte (flags[0x10D]) is
     *   at offset save_block1_badges_offset + 1.
     */
    uint8_t byte0 = 0; /* flags[0x10C]: FLAG_BADGE01_GET (Atk, bit 7) */
    uint8_t byte1 = 0; /* flags[0x10D]: FLAG_BADGE03/06/07_GET (Spe/Def/SpA+SpD) */
    if (!read(user, sb1_base + config->save_block1_badges_offset,     &byte0, 1)) return false;
    if (!read(user, sb1_base + config->save_block1_badges_offset + 1, &byte1, 1)) return false;

    out_badges->observed = true;
    out_badges->raw_badges_byte = byte0;
    out_badges->badge_atk = (byte0 & (1u << 7)) != 0; /* FLAG_BADGE01_GET: 0x867 % 8 = 7 */
    out_badges->badge_spe = (byte1 & (1u << 1)) != 0; /* FLAG_BADGE03_GET: 0x869 % 8 = 1 */
    out_badges->badge_def = (byte1 & (1u << 4)) != 0; /* FLAG_BADGE06_GET: 0x86C % 8 = 4 */
    out_badges->badge_spa = (byte1 & (1u << 5)) != 0; /* FLAG_BADGE07_GET: 0x86D % 8 = 5 */
    out_badges->badge_spd = (byte1 & (1u << 5)) != 0; /* FLAG_BADGE07_GET: same flag */
    return true;
}


/*
 * IsLastMonToMove's arrays are reusable global storage. Publish an answer only while the
 * release-ROM RunTurnActionsFunctions callback is executing the current B_ACTION_USE_MOVE for the
 * attacker represented by gCurrentTurnActionNumber. Action selection and turn setup callbacks
 * therefore never make a stale prior-turn order authoritative.
 */
static void read_analytic_turn_order(
    DualDexGbaReadFn read,
    void* user,
    size_t ewram_size,
    const GameMemoryConfig* config,
    uint8_t requested_battler,
    BattlerRuntimeState* out_state
) {
    if (!read || !config || !out_state || requested_battler >= HNS_LIVE_MAX_BATTLERS_COUNT) return;
    uint8_t phase_bytes[4];
    uint8_t main_callback_bytes[4];
    uint8_t action_func = 0, turn_index = 0, attacker = 0, count = 0;
    uint8_t actions[HNS_LIVE_MAX_BATTLERS_COUNT];
    uint8_t order[HNS_LIVE_MAX_BATTLERS_COUNT];
    if (!read(user, config->main_struct_gba_address + config->battle_main_cb1_offset,
              main_callback_bytes, sizeof(main_callback_bytes)) ||
        read32_le(main_callback_bytes) != config->battle_main_cb1_func_ptr ||
        !read(user, config->battle_main_func_gba_address, phase_bytes, sizeof(phase_bytes)) ||
        !read(user, config->battle_current_action_func_id_gba_address, &action_func, 1) ||
        !read(user, config->battle_turn_action_number_gba_address, &turn_index, 1) ||
        !read(user, config->battle_battler_attacker_gba_address, &attacker, 1) ||
        !read(user, config->battle_battlers_count_gba_address, &count, 1) ||
        !read(user, config->battle_actions_by_turn_order_gba_address, actions, sizeof(actions)) ||
        !read(user, config->battle_battler_by_turn_order_gba_address, order, sizeof(order))) return;
    uint32_t callback = (uint32_t)phase_bytes[0] | ((uint32_t)phase_bytes[1] << 8) |
                       ((uint32_t)phase_bytes[2] << 16) | ((uint32_t)phase_bytes[3] << 24);
    if (callback != config->run_turn_actions_func_ptr ||
        action_func != config->battle_action_exec_script_value || count != 2 ||
        turn_index >= count || attacker != requested_battler ||
        order[turn_index] != requested_battler || actions[turn_index] != config->battle_action_use_move_value ||
        count > HNS_LIVE_MAX_BATTLERS_COUNT) return;

    uint8_t absent = 0;
    if (config->absent_battler_flags_offset == 0 ||
        !read(user, DUALDEX_GBA_EWRAM_BASE + config->absent_battler_flags_offset, &absent, 1)) return;
    bool seen[HNS_LIVE_MAX_BATTLERS_COUNT] = { false };
    int attacker_position = -1;
    for (uint8_t i = 0; i < count; i++) {
        if (order[i] >= count || seen[order[i]]) return;
        seen[order[i]] = true;
        if (order[i] == requested_battler) attacker_position = i;
    }
    if (attacker_position < 0) return;

    bool last = true;
    for (uint8_t i = (uint8_t)(attacker_position + 1); i < count; i++) {
        uint8_t other = order[i];
        uint8_t hp_bytes[HNS_LIVE_BP_HP_SIZE];
        const uint32_t hp_addr = DUALDEX_GBA_EWRAM_BASE + config->battle_mons_offset +
                                 (uint32_t)other * config->battle_mons_size + HNS_LIVE_BP_HP_OFFSET;
        if (other >= count || config->battle_mons_size == 0 ||
            config->battle_mons_offset + ((size_t)other + 1) * config->battle_mons_size > ewram_size ||
            !read(user, hp_addr, hp_bytes, sizeof(hp_bytes))) return;
        const uint16_t hp = (uint16_t)(hp_bytes[0] | ((uint16_t)hp_bytes[1] << 8));
        const bool alive = hp != 0 && (absent & (1u << other)) == 0;
        if (alive && actions[i] == config->battle_action_use_move_value) {
            last = false;
            break;
        }
    }
    uint8_t move_bytes[2];
    if (!read(user, config->battle_current_move_gba_address, move_bytes, sizeof(move_bytes))) return;
    out_state->analytic_current_move = (uint16_t)(move_bytes[0] | ((uint16_t)move_bytes[1] << 8));
    if (out_state->analytic_current_move == 0) return;
    out_state->analytic_turn_order_observed = true;
    out_state->analytic_turn_order = last ? 1 : 2;
}

static uint32_t read_packed_bits_le(const uint8_t* bytes, unsigned bit, unsigned width) {
    uint32_t value = 0;
    for (unsigned i = 0; i < width; i++)
        value |= ((bytes[(bit + i) / 8] >> ((bit + i) % 8)) & 1u) << i;
    return value;
}

/* Version 1 packet: exact source ABI, not inferred team state. Record order is
 * index, position, party slot, HP, species, raw ability, item, Gastro Acid,
 * Neutralizing Gas, transformed, semi-invulnerable, Ruin flags, Helping Hand.
 * Repeated reads below detect torn global/partner operands. */
static bool read_doubles_operands(DualDexGbaReadFn read, void* user,
                                 const uint8_t* ewram, size_t ewram_size,
                                 const GameMemoryConfig* config, uint32_t expected_type_flags, uint32_t out[58]) {
    BattleStateRaw b;
    if (pokemon_read_battle_lifecycle(read, user, ewram, ewram_size, config, &b) !=
        BATTLE_LIFECYCLE_ACTIVE || b.battlers_count != 4 || !b.absent_flags_readable ||
        b.battle_type_flags != expected_type_flags ||
        !(b.battle_type_flags & HNS_LIVE_DOUBLES_BATTLE_TYPE_MASK))
        return false;
    memset(out, 0, 58 * sizeof(*out));
    out[0] = 1; out[1] = b.battlers_count; out[2] = b.absent_battler_flags;
    uint8_t side[HNS_LIVE_DOUBLES_SIDE_TIMER_SIZE];
    for (unsigned i = 0; i < 2; i++) {
        if (!read(user, HNS_LIVE_GSIDETIMERS_GBA_ADDRESS + i * sizeof(side), side, sizeof(side)))
            return false;
        out[3 + i] = read_packed_bits_le(side, HNS_LIVE_DOUBLES_FOLLOW_ME_BIT,
                                       HNS_LIVE_DOUBLES_FOLLOW_ME_WIDTH);
    }
    uint8_t ptr[4], mold;
    if (!read(user, DUALDEX_GBA_EWRAM_BASE + config->battle_struct_ptr_offset, ptr, 4)) return false;
    uint32_t bs = read32_le(ptr);
    if (bs < DUALDEX_GBA_EWRAM_BASE || bs >= DUALDEX_GBA_EWRAM_BASE + ewram_size ||
        !read(user, bs + HNS_LIVE_DOUBLES_MOLD_BREAKER_BIT / 8, &mold, 1)) return false;
    out[5] = (mold >> (HNS_LIVE_DOUBLES_MOLD_BREAKER_BIT % 8)) & 1u;
    if (!read(user, bs + HNS_LIVE_DOUBLES_PLEDGE_BIT / 8, &mold, 1)) return false;
    out[5] |= ((mold >> (HNS_LIVE_DOUBLES_PLEDGE_BIT % 8)) & 1u) << 1;
    for (unsigned i = 0; i < 4; i++) {
        uint8_t mon[HNS_BATTLE_POKEMON_SIZEOF], protect[HNS_LIVE_DOUBLES_PROTECT_SIZE];
        if (!read(user, DUALDEX_GBA_EWRAM_BASE + config->battle_mons_offset + i * sizeof(mon), mon, sizeof(mon)) ||
            !read(user, HNS_LIVE_GPROTECTSTRUCTS_GBA_ADDRESS + i * sizeof(protect), protect, sizeof(protect))) return false;
        uint32_t* r = out + 6 + i * 13;
        const uint8_t* v = mon + HNS_LIVE_BP_VOLATILES_OFFSET;
        r[0] = i; r[1] = b.position[i]; r[2] = b.party_index[i];
        r[3] = read16_le(mon + HNS_LIVE_BP_HP_OFFSET);
        r[4] = read16_le(mon + HNS_BATTLE_POKEMON_SPECIES_OFFSET);
        r[5] = read16_le(mon + HNS_BATTLE_POKEMON_ABILITY_OFFSET);
        r[6] = read16_le(mon + HNS_BATTLE_POKEMON_ITEM_OFFSET);
        r[7] = read_packed_bits_le(v, HNS_LIVE_BP_VOLATILE_GASTRO_ACID_BIT, 1);
        r[8] = read_packed_bits_le(v, HNS_LIVE_BP_VOLATILE_NEUTRALIZING_GAS_BIT, 1);
        r[9] = read_packed_bits_le(v, HNS_LIVE_BP_VOLATILE_TRANSFORMED_BIT, 1);
        r[10] = read_packed_bits_le(v, HNS_LIVE_BP_VOLATILE_SEMI_INVULNERABLE_BIT,
                                  HNS_LIVE_BP_VOLATILE_SEMI_INVULNERABLE_WIDTH);
        r[11] = read_packed_bits_le(v, HNS_LIVE_BP_VOLATILE_VESSEL_OF_RUIN_BIT, 1) |
                read_packed_bits_le(v, HNS_LIVE_BP_VOLATILE_SWORD_OF_RUIN_BIT, 1) << 1 |
                read_packed_bits_le(v, HNS_LIVE_BP_VOLATILE_TABLETS_OF_RUIN_BIT, 1) << 2 |
                read_packed_bits_le(v, HNS_LIVE_BP_VOLATILE_BEADS_OF_RUIN_BIT, 1) << 3;
        r[12] = read_packed_bits_le(protect, HNS_LIVE_DOUBLES_HELPING_HAND_BIT,
                                   HNS_LIVE_DOUBLES_HELPING_HAND_WIDTH);
    }
    return true;
}

/* Compiler-packed fields may cross a byte boundary (Rollout starts at bit 212). */
static uint16_t hns_volatile_field(const uint8_t* bytes, unsigned bit, unsigned width) {
    uint16_t value = 0;
    for (unsigned i = 0; i < width; i++)
        value |= (uint16_t)(((bytes[(bit + i) / 8] >> ((bit + i) % 8)) & 1u) << i);
    return value;
}

/* One compiled bitfield of the heap-allocated gBattleStruct. Only the bytes holding the field are
 * read, and a null, stale or out-of-EWRAM address leaves the caller's operand unobserved. */
static bool read_battle_struct_field(DualDexGbaReadFn read, void* user, size_t ewram_size, uint32_t bs_ptr,
                                     uint32_t member_offset, uint32_t bit, uint32_t width, uint32_t* out) {
    uint8_t bytes[3];
    const uint32_t addr = bs_ptr + member_offset + bit / 8u;
    const uint32_t length = (bit % 8u + width + 7u) / 8u;
    if (width == 0 || width > 16 || length > sizeof(bytes) || addr < DUALDEX_GBA_EWRAM_BASE ||
        (size_t)(addr - DUALDEX_GBA_EWRAM_BASE) + length > ewram_size ||
        !read(user, addr, bytes, length)) {
        return false;
    }
    *out = hns_volatile_field(bytes, bit % 8u, width);
    return true;
}

bool pokemon_read_battler_runtime_state_gba(
    DualDexGbaReadFn read,
    void* user,
    const uint8_t* ewram,
    size_t ewram_size,
    const GameMemoryConfig* config,
    BattlerRole role,
    BattlerRuntimeState* out_state
) {
    if (!out_state) return false;
    // Every failure below leaves this zeroed UNAVAILABLE snapshot in place: no field is ever
    // carried over from a previous observation, a previous battler or a previous battle.
    memset(out_state, 0, sizeof(*out_state));
    out_state->status = BATTLER_RUNTIME_STATE_UNAVAILABLE;
    out_state->battler_index = -1;
    out_state->party_slot = -1;

    if (!read || !config || !config_is_usable(config) || !ewram || ewram_size == 0) {
        return false;
    }
    if (!battle_pokemon_layout_declared(config) ||
        !battle_pokemon_layout_matches_pinned_abi(config)) {
        return false;
    }

    // The lifecycle decision is the engine's own authoritative state, exactly as for every
    // other battle surface. Nothing is published from INACTIVE, INITIALIZING, ENDING or
    // UNKNOWN frames, so battle teardown and pre-battle garbage can never present itself as
    // live combat state.
    BattleStateRaw battle;
    if (pokemon_read_battle_lifecycle(read, user, ewram, ewram_size, config, &battle) !=
        BATTLE_LIFECYCLE_ACTIVE) {
        return false;
    }

    // Resolve which gBattleMons entry this role observes. Both paths reuse the authoritative
    // per-side resolution the HP/party surfaces use — the player role never defaults to battler 0
    // and the opponent role never picks "the first enemy".
    int8_t battler = -1;
    int16_t party_slot = -1;
    if (role >= BATTLER_ROLE_INDEX_0 && role <= BATTLER_ROLE_INDEX_3) {
        battler = (int8_t)(role - BATTLER_ROLE_INDEX_0);
        if (battler >= battle.battlers_count || !battle.positions_readable ||
            !battle.party_indexes_readable || !battle.absent_flags_readable) return false;
        party_slot = battle.party_index[(uint8_t)battler];
    } else if (role == BATTLER_ROLE_PLAYER) {
        // Player side: the single present player-side battler per gBattlerPositions. In a battle
        // with two present player-side battlers (doubles/partner) nothing is chosen and the
        // observation is explicitly AMBIGUOUS; a fainted battler is a pre-replacement transition,
        // not a live battler, and observes nothing.
        PlayerBattlerResolution player;
        resolve_single_player_battler(ewram, ewram_size, config, &battle, &player);
        if (!player.resolved) {
            if (player.present_count > 1) {
                out_state->status = BATTLER_RUNTIME_STATE_AMBIGUOUS;
            }
            return false; // no observation is published without a single resolved player battler
        }
        if (!player.alive) {
            return false; // faint/replacement window: the outgoing battler is not live state
        }
        battler = (int8_t)player.battler;
        party_slot = player.party_index;
    } else if (role == BATTLER_ROLE_OPPONENT) {
        ActiveEnemyInfo info;
        PartySnapshot scratch;
        ActiveEnemyState enemy = pokemon_resolve_active_enemy(
            read, user, ewram, ewram_size, config, &scratch, &info);
        if (enemy == ACTIVE_ENEMY_AMBIGUOUS) {
            out_state->status = BATTLER_RUNTIME_STATE_AMBIGUOUS;
            return false; // no observation is published for a multi-opponent battle
        }
        if (enemy != ACTIVE_ENEMY_SLOT) return false;
        if (info.fainted) {
            return false; // 0 HP is a forced-switch window, not a presentable live battler
        }
        battler = info.battler_index;
        party_slot = info.party_slot;
    }

    if (battler < 0 || (uint8_t)battler >= battle.battlers_count ||
        (uint8_t)battler >= DUALDEX_MAX_BATTLERS) {
        return false;
    }
    if (party_slot < 0 || party_slot > 5) {
        return false; // provenance requires an authoritative party slot; never default to slot 0
    }
    if (battle.absent_flags_readable &&
        (battle.absent_battler_flags & (1u << (uint8_t)battler))) {
        return false; // an absent battler is not a live battler
    }

    const uint32_t mon_base = DUALDEX_GBA_EWRAM_BASE + config->battle_mons_offset +
                              (uint32_t)(uint8_t)battler * config->battle_mons_size;

    // The active species is mutable BattlePokemon state: form changes and Transform update this
    // word, while the stored party species can remain stale. Publish it only from this
    // lifecycle- and battler-resolved live record.
    uint8_t species_bytes[HNS_BATTLE_POKEMON_SPECIES_SIZE];
    if (HNS_BATTLE_POKEMON_SPECIES_SIZE == 2 &&
        read(user, mon_base + HNS_BATTLE_POKEMON_SPECIES_OFFSET,
             species_bytes, sizeof(species_bytes))) {
        out_state->species_observed = true;
        out_state->species_id = (uint16_t)(species_bytes[0] | (species_bytes[1] << 8));
    }

    // The complete required field bytes must be readable through the bounds-checked reader;
    // a truncated or unmapped window fails closed rather than yielding a partial observation.
    uint8_t ability_bytes[HNS_BATTLE_POKEMON_ABILITY_SIZE];
    if (HNS_BATTLE_POKEMON_ABILITY_SIZE > sizeof(ability_bytes)) return false;
    if (!read(user, mon_base + HNS_BATTLE_POKEMON_ABILITY_OFFSET,
              ability_bytes, sizeof(ability_bytes))) {
        return false;
    }

    uint16_t ability = 0;
    for (unsigned i = 0; i < HNS_BATTLE_POKEMON_ABILITY_SIZE; i++) {
        ability |= (uint16_t)(ability_bytes[i] << (8u * i)); // little-endian, APCS-GNU
    }

    uint8_t type_bytes[HNS_BATTLE_POKEMON_TYPE_COUNT * HNS_BATTLE_POKEMON_TYPE_ELEMENT_SIZE];
    if (HNS_BATTLE_POKEMON_TYPE_COUNT * HNS_BATTLE_POKEMON_TYPE_ELEMENT_SIZE > sizeof(type_bytes) ||
        HNS_BATTLE_POKEMON_TYPE_COUNT > sizeof(out_state->types)) {
        return false;
    }
    if (!read(user, mon_base + HNS_BATTLE_POKEMON_TYPES_OFFSET,
              type_bytes, HNS_BATTLE_POKEMON_TYPE_COUNT * HNS_BATTLE_POKEMON_TYPE_ELEMENT_SIZE)) {
        return false;
    }

    // Current held-item identity. This is the battle engine's live item word, not the party
    // structure's stored item; the engine rewrites it when an item is consumed, knocked off,
    // swapped, stolen or flung. ITEM_NONE (0) is an authoritative "no item".
    uint8_t item_bytes[HNS_BATTLE_POKEMON_ITEM_SIZE];
    if (HNS_BATTLE_POKEMON_ITEM_SIZE > sizeof(item_bytes)) return false;
    if (!read(user, mon_base + HNS_BATTLE_POKEMON_ITEM_OFFSET,
              item_bytes, sizeof(item_bytes))) {
        return false;
    }

    uint16_t item = 0;
    for (unsigned i = 0; i < HNS_BATTLE_POKEMON_ITEM_SIZE; i++) {
        item |= (uint16_t)(item_bytes[i] << (8u * i)); // little-endian, APCS-GNU
    }

    // Raw battle stat words (attack, defense, speed, spAttack, spDefense)
    uint8_t stat_bytes[10];
    if (sizeof(stat_bytes) != 10 ||
        HNS_BATTLE_POKEMON_ATTACK_OFFSET + sizeof(stat_bytes) > HNS_BATTLE_POKEMON_SIZEOF) {
        return false;
    }
    if (!read(user, mon_base + HNS_BATTLE_POKEMON_ATTACK_OFFSET,
              stat_bytes, sizeof(stat_bytes))) {
        return false;
    }
    uint16_t raw_atk = (uint16_t)(stat_bytes[0] | (stat_bytes[1] << 8));
    uint16_t raw_def = (uint16_t)(stat_bytes[2] | (stat_bytes[3] << 8));
    uint16_t raw_spe = (uint16_t)(stat_bytes[4] | (stat_bytes[5] << 8));
    uint16_t raw_spa = (uint16_t)(stat_bytes[6] | (stat_bytes[7] << 8));
    uint16_t raw_spd = (uint16_t)(stat_bytes[8] | (stat_bytes[9] << 8));

    // Stat stages
    uint8_t stage_bytes[HNS_BATTLE_POKEMON_STAT_STAGES_COUNT];
    if (sizeof(stage_bytes) != 8 ||
        HNS_BATTLE_POKEMON_STAT_STAGES_OFFSET + sizeof(stage_bytes) > HNS_BATTLE_POKEMON_SIZEOF) {
        return false;
    }
    if (!read(user, mon_base + HNS_BATTLE_POKEMON_STAT_STAGES_OFFSET,
              stage_bytes, sizeof(stage_bytes))) {
        return false;
    }

    /*
     * Gap C4e live damage operands. Each read is independent: a failure leaves only that
     * field unobserved (its `*_observed` flag stays false), never a defaulted value, so a
     * caller can distinguish "observed neutral" from "not read". The whole observation still
     * fails only when a field that the OBSERVED verdict depends on is out of domain.
     */
    uint8_t live_hp_bytes[HNS_LIVE_BP_HP_SIZE];
    uint8_t live_max_hp_bytes[HNS_LIVE_BP_MAX_HP_SIZE];
    uint8_t live_status_bytes[HNS_LIVE_BP_STATUS_SIZE];
    bool hp_ok = HNS_LIVE_BP_HP_SIZE == 2 &&
                 read(user, mon_base + HNS_LIVE_BP_HP_OFFSET, live_hp_bytes, sizeof(live_hp_bytes));
    bool max_hp_ok = HNS_LIVE_BP_MAX_HP_SIZE == 2 &&
                     read(user, mon_base + HNS_LIVE_BP_MAX_HP_OFFSET, live_max_hp_bytes, sizeof(live_max_hp_bytes));
    bool status_ok = HNS_LIVE_BP_STATUS_SIZE == 4 &&
                     read(user, mon_base + HNS_LIVE_BP_STATUS_OFFSET, live_status_bytes, sizeof(live_status_bytes));
    if (hp_ok) {
        out_state->hp_observed = true;
        out_state->hp = (uint16_t)(live_hp_bytes[0] | (live_hp_bytes[1] << 8));
    }
    if (max_hp_ok) {
        out_state->max_hp = (uint16_t)(live_max_hp_bytes[0] | (live_max_hp_bytes[1] << 8));
    }
    if (status_ok) {
        out_state->status_observed = true;
        out_state->status1 = (uint32_t)live_status_bytes[0] |
                             ((uint32_t)live_status_bytes[1] << 8) |
                             ((uint32_t)live_status_bytes[2] << 16) |
                             ((uint32_t)live_status_bytes[3] << 24);
    }
    uint8_t personality_bytes[HNS_LIVE_BP_PERSONALITY_SIZE];
    if (HNS_LIVE_BP_PERSONALITY_SIZE == 4 &&
        read(user, mon_base + HNS_LIVE_BP_PERSONALITY_OFFSET,
             personality_bytes, sizeof(personality_bytes))) {
        out_state->personality_observed = true;
        out_state->personality = (uint32_t)personality_bytes[0] |
                                 ((uint32_t)personality_bytes[1] << 8) |
                                 ((uint32_t)personality_bytes[2] << 16) |
                                 ((uint32_t)personality_bytes[3] << 24);
    }

    /* Move-power operands stored as plain BattlePokemon members. Trump Card reads the PP of the
     * selected slot and Return / Frustration the friendship byte; the party record is not a
     * substitute because Transform and mid-battle gains write only one of the two copies. */
    uint8_t friendship_byte = 0;
    if (read(user, mon_base + HNS_LIVE_BP_FRIENDSHIP_OFFSET, &friendship_byte, HNS_LIVE_BP_FRIENDSHIP_SIZE)) {
        out_state->friendship_observed = true;
        out_state->friendship = friendship_byte;
    }
    uint8_t move_bytes[HNS_LIVE_BP_MOVES_SLOTS * HNS_LIVE_BP_MOVES_STRIDE];
    uint8_t pp_bytes[HNS_LIVE_BP_PP_SLOTS * HNS_LIVE_BP_PP_STRIDE];
    if (read(user, mon_base + HNS_LIVE_BP_MOVES_OFFSET, move_bytes, sizeof(move_bytes)) &&
        read(user, mon_base + HNS_LIVE_BP_PP_OFFSET, pp_bytes, sizeof(pp_bytes))) {
        bool moves_valid = true;
        uint16_t moves[HNS_LIVE_BP_MOVES_SLOTS];
        for (unsigned i = 0; i < HNS_LIVE_BP_MOVES_SLOTS; i++) {
            moves[i] = (uint16_t)(move_bytes[2 * i] | (move_bytes[2 * i + 1] << 8));
            if (moves[i] >= HNS_LIVE_MOVES_COUNT) moves_valid = false;
        }
        if (moves_valid) {
            out_state->moves_observed = true;
            memcpy(out_state->moves, moves, sizeof(moves));
            memcpy(out_state->pp, pp_bytes, sizeof(pp_bytes));
        }
    }

    /* The damage-relevant volatile bits live in a generated window of `volatiles` (now 42
     * bytes: the ordinary subset needs electrified, glaiveRush, chargeTimer and tarShot, the
     * persistent states the pinned damage path reads — foresight, miracleEye, root,
     * smackDown, telekinesis, magnetRise, gastroAcid — plus roostActive (bit 318), and the
     * GetAdjustedDamage states substitute and endured (bit 322)). Read exactly the generated
     * window so a bit can never be located outside the bytes that were actually read. */
    uint8_t volatile_bytes[HNS_LIVE_BP_VOLATILE_WINDOW_BYTES];
    if (HNS_LIVE_BP_VOLATILES_OFFSET + sizeof(volatile_bytes) <= HNS_BATTLE_POKEMON_SIZEOF &&
        HNS_LIVE_BP_VOLATILE_WINDOW_BYTES > 0 &&
        HNS_LIVE_BP_VOLATILE_SEMI_INVULNERABLE_WIDTH <= 8 &&
        HNS_LIVE_BP_VOLATILE_CHARGE_TIMER_WIDTH <= 8 &&
        HNS_LIVE_BP_VOLATILE_SLOW_START_TIMER_WIDTH <= 8 &&
        HNS_LIVE_BP_VOLATILE_PARADOX_BOOSTED_STAT_WIDTH <= 8 &&
        read(user, mon_base + HNS_LIVE_BP_VOLATILES_OFFSET, volatile_bytes, sizeof(volatile_bytes))) {
        out_state->volatiles_observed = true;
        #define HNS_LIVE_VOLATILE_BIT(bytes, bit) \
            (((bytes)[(bit) / 8] >> ((bit) % 8)) & 1u)
        #define HNS_LIVE_VOLATILE_FIELD(bytes, bit, width) \
            hns_volatile_field(bytes, bit, width)
        out_state->volatile_electrified =
            HNS_LIVE_VOLATILE_BIT(volatile_bytes, HNS_LIVE_BP_VOLATILE_ELECTRIFIED_BIT) != 0;
        out_state->volatile_glaive_rush =
            HNS_LIVE_VOLATILE_BIT(volatile_bytes, HNS_LIVE_BP_VOLATILE_GLAIVE_RUSH_BIT) != 0;
        out_state->volatile_minimize =
            HNS_LIVE_VOLATILE_BIT(volatile_bytes, HNS_LIVE_BP_VOLATILE_MINIMIZE_BIT) != 0;
        out_state->autotomize_count_observed = true;
        out_state->volatile_autotomize_count =
            (uint8_t)HNS_LIVE_VOLATILE_FIELD(volatile_bytes,
                                             HNS_LIVE_BP_VOLATILE_AUTOTOMIZE_COUNT_BIT,
                                             HNS_LIVE_BP_VOLATILE_AUTOTOMIZE_COUNT_WIDTH);
        const uint32_t stockpile = HNS_LIVE_VOLATILE_FIELD(volatile_bytes,
            HNS_LIVE_BP_VOLATILE_STOCKPILE_COUNTER_BIT, HNS_LIVE_BP_VOLATILE_STOCKPILE_COUNTER_WIDTH);
        const uint32_t fury_cutter = HNS_LIVE_VOLATILE_FIELD(volatile_bytes,
            HNS_LIVE_BP_VOLATILE_FURY_CUTTER_COUNTER_BIT, HNS_LIVE_BP_VOLATILE_FURY_CUTTER_COUNTER_WIDTH);
        if (stockpile <= 3 && fury_cutter <= 5) {
            out_state->move_counters_observed = true;
            out_state->volatile_stockpile_counter = (uint8_t)stockpile;
            out_state->volatile_fury_cutter_counter = (uint8_t)fury_cutter;
        }
        const uint32_t sure_hit = HNS_LIVE_VOLATILE_FIELD(volatile_bytes,
            HNS_LIVE_BP_VOLATILE_BATTLER_WITH_SURE_HIT_BIT, HNS_LIVE_BP_VOLATILE_BATTLER_WITH_SURE_HIT_WIDTH);
        if (sure_hit <= HNS_LIVE_MAX_BATTLERS_COUNT) {
            out_state->sure_hit_target_observed = true;
            out_state->volatile_battler_with_sure_hit = (uint8_t)sure_hit;
        }
        out_state->volatile_semi_invulnerable =
            HNS_LIVE_VOLATILE_FIELD(volatile_bytes,
                                    HNS_LIVE_BP_VOLATILE_SEMI_INVULNERABLE_BIT,
                                    HNS_LIVE_BP_VOLATILE_SEMI_INVULNERABLE_WIDTH);
        out_state->volatile_charge_timer =
            HNS_LIVE_VOLATILE_FIELD(volatile_bytes,
                                    HNS_LIVE_BP_VOLATILE_CHARGE_TIMER_BIT,
                                    HNS_LIVE_BP_VOLATILE_CHARGE_TIMER_WIDTH);
        out_state->volatile_tar_shot =
            HNS_LIVE_VOLATILE_BIT(volatile_bytes, HNS_LIVE_BP_VOLATILE_TAR_SHOT_BIT) != 0;
        out_state->volatile_foresight =
            HNS_LIVE_VOLATILE_BIT(volatile_bytes, HNS_LIVE_BP_VOLATILE_FORESIGHT_BIT) != 0;
        out_state->volatile_miracle_eye =
            HNS_LIVE_VOLATILE_BIT(volatile_bytes, HNS_LIVE_BP_VOLATILE_MIRACLE_EYE_BIT) != 0;
        out_state->volatile_root =
            HNS_LIVE_VOLATILE_BIT(volatile_bytes, HNS_LIVE_BP_VOLATILE_ROOT_BIT) != 0;
        out_state->volatile_smack_down =
            HNS_LIVE_VOLATILE_BIT(volatile_bytes, HNS_LIVE_BP_VOLATILE_SMACK_DOWN_BIT) != 0;
        out_state->volatile_telekinesis =
            HNS_LIVE_VOLATILE_BIT(volatile_bytes, HNS_LIVE_BP_VOLATILE_TELEKINESIS_BIT) != 0;
        out_state->volatile_magnet_rise =
            HNS_LIVE_VOLATILE_BIT(volatile_bytes, HNS_LIVE_BP_VOLATILE_MAGNET_RISE_BIT) != 0;
        out_state->volatile_gastro_acid =
            HNS_LIVE_VOLATILE_BIT(volatile_bytes, HNS_LIVE_BP_VOLATILE_GASTRO_ACID_BIT) != 0;
        out_state->volatile_roost_active =
            HNS_LIVE_VOLATILE_BIT(volatile_bytes, HNS_LIVE_BP_VOLATILE_ROOST_ACTIVE_BIT) != 0;
        out_state->volatile_substitute =
            HNS_LIVE_VOLATILE_BIT(volatile_bytes, HNS_LIVE_BP_VOLATILE_SUBSTITUTE_BIT) != 0;
        out_state->volatile_endured =
            HNS_LIVE_VOLATILE_BIT(volatile_bytes, HNS_LIVE_BP_VOLATILE_ENDURED_BIT) != 0;
        out_state->volatile_slow_start_timer =
            HNS_LIVE_VOLATILE_FIELD(volatile_bytes, HNS_LIVE_BP_VOLATILE_SLOW_START_TIMER_BIT,
                                    HNS_LIVE_BP_VOLATILE_SLOW_START_TIMER_WIDTH);
        out_state->volatile_flash_fire_boosted =
            HNS_LIVE_VOLATILE_BIT(volatile_bytes, HNS_LIVE_BP_VOLATILE_FLASH_FIRE_BOOSTED_BIT) != 0;
        out_state->volatile_transformed =
            HNS_LIVE_VOLATILE_BIT(volatile_bytes, HNS_LIVE_BP_VOLATILE_TRANSFORMED_BIT) != 0;
        out_state->volatile_booster_energy_activated =
            HNS_LIVE_VOLATILE_BIT(volatile_bytes, HNS_LIVE_BP_VOLATILE_BOOSTER_ENERGY_ACTIVATED_BIT) != 0;
        out_state->volatile_paradox_boosted_stat =
            HNS_LIVE_VOLATILE_FIELD(volatile_bytes, HNS_LIVE_BP_VOLATILE_PARADOX_BOOSTED_STAT_BIT,
                                    HNS_LIVE_BP_VOLATILE_PARADOX_BOOSTED_STAT_WIDTH);
        out_state->volatile_vessel_of_ruin =
            HNS_LIVE_VOLATILE_BIT(volatile_bytes, HNS_LIVE_BP_VOLATILE_VESSEL_OF_RUIN_BIT) != 0;
        out_state->volatile_sword_of_ruin =
            HNS_LIVE_VOLATILE_BIT(volatile_bytes, HNS_LIVE_BP_VOLATILE_SWORD_OF_RUIN_BIT) != 0;
        out_state->volatile_tablets_of_ruin =
            HNS_LIVE_VOLATILE_BIT(volatile_bytes, HNS_LIVE_BP_VOLATILE_TABLETS_OF_RUIN_BIT) != 0;
        out_state->volatile_beads_of_ruin =
            HNS_LIVE_VOLATILE_BIT(volatile_bytes, HNS_LIVE_BP_VOLATILE_BEADS_OF_RUIN_BIT) != 0;
        out_state->volatile_neutralizing_gas =
            HNS_LIVE_VOLATILE_BIT(volatile_bytes, HNS_LIVE_BP_VOLATILE_NEUTRALIZING_GAS_BIT) != 0;
        out_state->heal_block_observed = true;
        out_state->volatile_heal_block =
            HNS_LIVE_VOLATILE_BIT(volatile_bytes, HNS_LIVE_BP_VOLATILE_HEAL_BLOCK_BIT) != 0;
        out_state->volatile_embargo =
            HNS_LIVE_VOLATILE_BIT(volatile_bytes, HNS_LIVE_BP_VOLATILE_EMBARGO_BIT) != 0;
        out_state->volatile_metronome_item_counter = (uint8_t)HNS_LIVE_VOLATILE_FIELD(
            volatile_bytes, HNS_LIVE_BP_VOLATILE_METRONOME_ITEM_COUNTER_BIT,
            HNS_LIVE_BP_VOLATILE_METRONOME_ITEM_COUNTER_WIDTH);
        out_state->volatile_transformed_mon_species = (uint16_t)HNS_LIVE_VOLATILE_FIELD(
            volatile_bytes, HNS_LIVE_BP_VOLATILE_TRANSFORMED_MON_SPECIES_BIT,
            HNS_LIVE_BP_VOLATILE_TRANSFORMED_MON_SPECIES_WIDTH);
        uint8_t locked_move_bytes[HNS_LIVE_LOCKED_MOVE_STRIDE];
        if (read(user, HNS_LIVE_GLOCKEDMOVES_GBA_ADDRESS + battler * HNS_LIVE_LOCKED_MOVE_STRIDE,
                 locked_move_bytes, sizeof(locked_move_bytes))) {
            out_state->rollout_state_observed = true;
            out_state->volatile_recharge_timer = (uint8_t)HNS_LIVE_VOLATILE_FIELD(volatile_bytes,
                HNS_LIVE_BP_VOLATILE_RECHARGE_TIMER_BIT, HNS_LIVE_BP_VOLATILE_RECHARGE_TIMER_WIDTH);
            out_state->locked_move = (uint16_t)(locked_move_bytes[0] | (locked_move_bytes[1] << 8));
            out_state->volatile_rollout_timer = (uint8_t)HNS_LIVE_VOLATILE_FIELD(volatile_bytes,
                HNS_LIVE_BP_VOLATILE_ROLLOUT_TIMER_BIT, HNS_LIVE_BP_VOLATILE_ROLLOUT_TIMER_WIDTH);
            out_state->volatile_defense_curl = HNS_LIVE_VOLATILE_BIT(volatile_bytes,
                HNS_LIVE_BP_VOLATILE_DEFENSE_CURL_BIT) != 0;
            out_state->volatile_multiple_turns = HNS_LIVE_VOLATILE_BIT(volatile_bytes,
                HNS_LIVE_BP_VOLATILE_MULTIPLE_TURNS_BIT) != 0;
        }
        #undef HNS_LIVE_VOLATILE_BIT
        #undef HNS_LIVE_VOLATILE_FIELD
    }

    /* Conservative Beak Blast predicate: any chosen Beak Blast is unresolved regardless of
     * action kind/order. No guessed gChosenActionByBattler address is read. Two identical reads
     * bind chosen move and protection to this active battler, with unread kept distinct from 0. */
    uint8_t contact_before[3], contact_after[3];
    uint32_t chosen_address = HNS_LIVE_GCHOSENMOVEBYBATTLER_GBA_ADDRESS + battler * HNS_LIVE_CHOSEN_MOVE_STRIDE;
    uint32_t protect_address = HNS_LIVE_GPROTECTSTRUCTS_GBA_ADDRESS + battler * HNS_LIVE_DOUBLES_PROTECT_SIZE;
    if (read(user, chosen_address, contact_before, 2) &&
        read(user, protect_address, contact_before + 2, 1) &&
        read(user, chosen_address, contact_after, 2) &&
        read(user, protect_address, contact_after + 2, 1) &&
        memcmp(contact_before, contact_after, sizeof(contact_before)) == 0) {
        uint16_t chosen = (uint16_t)(contact_before[0] | (contact_before[1] << 8));
        if (chosen < HNS_LIVE_MOVES_COUNT) {
            out_state->contact_reaction_state_observed = true;
            out_state->chosen_move = chosen;
            out_state->protected_method = contact_before[2] & ((1u << HNS_LIVE_PROTECTED_WIDTH) - 1u);
        }
    }

    out_state->battler_index = battler;
    out_state->party_slot = (int8_t)party_slot;
    out_state->party_slot_known = true;
    out_state->ability_observed = true;
    out_state->ability_id = ability;
    out_state->ability_invalid = ability > HNS_BATTLE_POKEMON_ABILITY_ID_MAX;

    out_state->type_count = HNS_BATTLE_POKEMON_TYPE_COUNT;
    out_state->types_observed = true;
    bool any_type_invalid = false;
    for (unsigned t = 0; t < HNS_BATTLE_POKEMON_TYPE_COUNT; t++) {
        out_state->types[t] = type_bytes[t]; // verbatim: sentinels and duplicates preserved
        if (type_bytes[t] > HNS_BATTLE_POKEMON_TYPE_ID_MAX) any_type_invalid = true;
    }
    out_state->types_invalid = any_type_invalid;

    out_state->item_observed = true;
    out_state->item_id = item;
    out_state->item_invalid = item > HNS_BATTLE_POKEMON_ITEM_ID_MAX;

    out_state->stats_observed = true;
    out_state->raw_attack = raw_atk;
    out_state->raw_defense = raw_def;
    out_state->raw_speed = raw_spe;
    out_state->raw_sp_attack = raw_spa;
    out_state->raw_sp_defense = raw_spd;

    out_state->stages_observed = true;
    bool any_stage_invalid = false;
    for (int s = 0; s < 8; s++) {
        int raw_stage = (int)stage_bytes[s];
        /* Upstream H&S only produces stages 0..12 (neutral=6, range -6..+6).
         * A raw byte outside 0..12 indicates memory corruption or a profile
         * mismatch. Coercing an out-of-range value would silently pass a
         * corrupted stage into the calculator; reject it as out-of-domain
         * so the observation fails closed instead. */
        if (raw_stage < 0 || raw_stage > 12) {
            any_stage_invalid = true;
        }
        out_state->stat_stages[s] = (int8_t)(raw_stage - 6);
    }
    out_state->stages_invalid = any_stage_invalid;

    if ((battle.position[(uint8_t)battler] & 1u) == 0) {
        HnsBadgeState badges;
        if (pokemon_read_hns_badge_state_gba(read, user, config, &badges)) {
            out_state->badges_observed = true;
            out_state->raw_badges_byte = badges.raw_badges_byte;
            #define HNS_BATTLE_TYPE_BADGE_EXCLUSIONS (0x02u | 0x800u | 0x3F0100u | 0x2000000u | 0x8000000u)
            if ((battle.battle_type_flags & HNS_BATTLE_TYPE_BADGE_EXCLUSIONS) == 0) {
                out_state->badge_boost_atk = badges.badge_atk;
                out_state->badge_boost_def = badges.badge_def;
                out_state->badge_boost_spe = badges.badge_spe;
                out_state->badge_boost_spa = badges.badge_spa;
                out_state->badge_boost_spd = badges.badge_spd;
            }
        }
    }

    /* Populate battle-level state for target-count computation (Gap C4c). */
    if (battle.absent_flags_readable) {
        out_state->absent_battler_flags = battle.absent_battler_flags;
        out_state->absent_flags_readable = true;
    }
    if (battle.counters_readable) {
        out_state->battlers_count = battle.battlers_count;
        out_state->battlers_count_readable = true;
        (void)read_switch_in_phase(read, user, ewram_size, config,
                                   battle.battlers_count, out_state);
    }

    /* Battle-global `gFieldStatuses`. Read once per observation and stored UNMASKED: every pinned
     * bit (hns_field_status_gen.h) and any unexpected bit reach the policy exactly as read, which
     * decides each bit itself. It is the same word for every battler, so the boundary cross-checks
     * the two observations agree. A readable 0 is an observed clear field, distinct from unread. */
    if (config->field_statuses_offset != 0) {
        uint8_t fs_bytes[4];
        if (read(user, DUALDEX_GBA_EWRAM_BASE + config->field_statuses_offset,
                 fs_bytes, sizeof(fs_bytes))) {
            out_state->field_statuses_readable = true;
            out_state->field_statuses = (uint32_t)fs_bytes[0] |
                                        ((uint32_t)fs_bytes[1] << 8) |
                                        ((uint32_t)fs_bytes[2] << 16) |
                                        ((uint32_t)fs_bytes[3] << 24);
        }
    }

    /* Battle-global `gBattleWeather` (u16 flags word). Like field statuses it is the same word
     * for every battler, so the boundary cross-checks the two observations agree; 0 is an
     * observed clear weather, distinct from never-read. */
    if (config->battle_weather_offset != 0) {
        uint8_t weather_bytes[2];
        if (read(user, DUALDEX_GBA_EWRAM_BASE + config->battle_weather_offset,
                 weather_bytes, sizeof(weather_bytes))) {
            out_state->weather_readable = true;
            out_state->battle_weather = (uint16_t)(weather_bytes[0] |
                                                   (weather_bytes[1] << 8));
        }
    }

    /*
     * Per-side status word `gSideStatuses[side]` for THIS battler's side. Reflect and Light
     * Screen are the only bits the ordinary subset models; the word is read for the observed
     * battler's own side (derived from the authoritative gBattlerPositions side bit, never from
     * the request's attacker/defender role). A failed read leaves it unobserved, never zero.
     */
    if (config->side_statuses_offset != 0 &&
        config->side_statuses_stride != 0 &&
        battle.positions_readable) {
        const uint32_t side = (uint32_t)(battle.position[battler] & 0x1u);
        const uint32_t side_addr = DUALDEX_GBA_EWRAM_BASE + config->side_statuses_offset +
                                   side * config->side_statuses_stride;
        uint8_t side_bytes[4];
        if (read(user, side_addr, side_bytes, sizeof(side_bytes))) {
            out_state->side_statuses_readable = true;
            out_state->side_statuses = (uint32_t)side_bytes[0] |
                                       ((uint32_t)side_bytes[1] << 8) |
                                       ((uint32_t)side_bytes[2] << 16) |
                                       ((uint32_t)side_bytes[3] << 24);
        }
    }

    /* `gSideTimers[side].retaliateTimer` for this battler's own side (Retaliate). */
    if (battle.positions_readable) {
        const uint32_t retaliate_addr = HNS_LIVE_GSIDETIMERS_GBA_ADDRESS +
            (uint32_t)(battle.position[battler] & 0x1u) * HNS_LIVE_DOUBLES_SIDE_TIMER_SIZE +
            HNS_LIVE_SIDE_TIMER_RETALIATE_TIMER_BIT / 8u;
        uint8_t retaliate = 0;
        if (read(user, retaliate_addr, &retaliate, 1) && retaliate <= 2) {
            out_state->retaliate_timer_observed = true;
            out_state->retaliate_timer = retaliate;
        }
    }

    /*
     * `GetActiveGimmick(battler) == gBattleStruct->gimmick.activeGimmick[side][partyIndex]`.
     * `gBattleStruct` is a heap pointer, so read the pointer word afresh and require it to fall
     * inside the EWRAM window this observation was handed before dereferencing the byte. A null,
     * stale or out-of-EWRAM pointer leaves the gimmick unobserved (never "NONE").
     */
    if (config->battle_struct_ptr_offset != 0) {
        uint8_t ptr_bytes[4];
        if (read(user, DUALDEX_GBA_EWRAM_BASE + config->battle_struct_ptr_offset,
                 ptr_bytes, sizeof(ptr_bytes))) {
            uint32_t bs_ptr = (uint32_t)ptr_bytes[0] |
                              ((uint32_t)ptr_bytes[1] << 8) |
                              ((uint32_t)ptr_bytes[2] << 16) |
                              ((uint32_t)ptr_bytes[3] << 24);
            uint32_t byte_addr = bs_ptr + config->battle_struct_gimmick_offset +
                                 config->battle_gimmick_active_offset +
                                 (uint32_t)(battle.position[(uint8_t)battler] & 1u) * config->battle_gimmick_side_stride +
                                 (uint32_t)party_slot;
            if (bs_ptr >= DUALDEX_GBA_EWRAM_BASE &&
                (size_t)(bs_ptr - DUALDEX_GBA_EWRAM_BASE) < ewram_size &&
                byte_addr >= DUALDEX_GBA_EWRAM_BASE &&
                (size_t)(byte_addr - DUALDEX_GBA_EWRAM_BASE) < ewram_size) {
                uint8_t gimmick = 0;
                if (read(user, byte_addr, &gimmick, 1)) {
                    out_state->gimmick_observed = true;
                    out_state->active_gimmick = gimmick;
                }

                /*
                 * `gBattleStruct->partyState[side][partySlot].ateBerry`. The entry is indexed by the
                 * battler's side and its CURRENT authoritative party slot, so the flag belongs to the
                 * party member and never to the battler position. Only the byte holding the bit is
                 * read; a short, out-of-EWRAM or out-of-domain address leaves the flag unobserved.
                 */
                const uint32_t party_side = (uint32_t)(battle.position[(uint8_t)battler] & 1u);
                const uint32_t ate_bit = config->party_state_ate_berry_bit;
                if (config->battle_struct_party_state_offset != 0 &&
                    config->party_state_entry_size != 0 &&
                    party_side < config->party_state_side_count &&
                    (uint32_t)party_slot < config->party_state_party_count &&
                    ate_bit / 8u < config->party_state_entry_size) {
                    const uint32_t entry_addr = bs_ptr + config->battle_struct_party_state_offset +
                        party_side * config->party_state_side_stride +
                        (uint32_t)party_slot * config->party_state_entry_size + ate_bit / 8u;
                    uint8_t flags = 0;
                    if (entry_addr >= DUALDEX_GBA_EWRAM_BASE &&
                        (size_t)(entry_addr - DUALDEX_GBA_EWRAM_BASE) < ewram_size &&
                        read(user, entry_addr, &flags, 1)) {
                        out_state->ate_berry_observed = true;
                        out_state->ate_berry = ((flags >> (ate_bit % 8u)) & 1u) != 0;
                    }
                }

                /* Rage Fist: PartyState.timesGotHit, same authoritative side/slot entry as above. */
                uint32_t counter_value = 0;
                if (config->battle_struct_party_state_offset != 0 &&
                    party_side < config->party_state_side_count &&
                    (uint32_t)party_slot < config->party_state_party_count &&
                    read_battle_struct_field(read, user, ewram_size, bs_ptr,
                        config->battle_struct_party_state_offset +
                            party_side * config->party_state_side_stride +
                            (uint32_t)party_slot * config->party_state_entry_size,
                        HNS_LIVE_PARTY_STATE_TIMES_GOT_HIT_BIT,
                        HNS_LIVE_PARTY_STATE_TIMES_GOT_HIT_WIDTH, &counter_value)) {
                    out_state->times_got_hit_observed = true;
                    out_state->times_got_hit = (uint8_t)counter_value;
                }
                /* Stomping Tantrum / Temper Flare and Echoed Voice. */
                if (read_battle_struct_field(read, user, ewram_size, bs_ptr,
                        config->battle_struct_battler_state_offset +
                            (uint32_t)battler * config->battler_state_size,
                        HNS_LIVE_BATTLER_STATE_STOMPING_TANTRUM_TIMER_BIT,
                        HNS_LIVE_BATTLER_STATE_STOMPING_TANTRUM_TIMER_WIDTH, &counter_value) &&
                    counter_value <= 2) {
                    out_state->stomping_tantrum_timer_observed = true;
                    out_state->stomping_tantrum_timer = (uint8_t)counter_value;
                }
                /* Triple Kick / Triple Axel: a used Micle Berry raises the accuracy of this move. */
                if (read_battle_struct_field(read, user, ewram_size, bs_ptr,
                        config->battle_struct_battler_state_offset +
                            (uint32_t)battler * config->battler_state_size,
                        HNS_LIVE_BATTLER_STATE_USED_MICLE_BERRY_BIT,
                        HNS_LIVE_BATTLER_STATE_USED_MICLE_BERRY_WIDTH, &counter_value)) {
                    out_state->used_micle_berry_observed = true;
                    out_state->used_micle_berry = counter_value != 0;
                }
                if (read_battle_struct_field(read, user, ewram_size, bs_ptr, 0,
                        HNS_LIVE_BATTLE_STRUCT_ECHOED_VOICE_COUNTER_BIT,
                        HNS_LIVE_BATTLE_STRUCT_ECHOED_VOICE_COUNTER_WIDTH, &counter_value) &&
                    counter_value <= 4) {
                    out_state->echoed_voice_counter_observed = true;
                    out_state->echoed_voice_counter = (uint8_t)counter_value;
                }

                const uint32_t battler_state_addr = bs_ptr + config->battle_struct_battler_state_offset +
                    (uint32_t)battler * config->battler_state_size +
                    HNS_LIVE_BATTLER_STATE_IS_FIRST_TURN_BIT / 8;
                uint8_t first_turn_byte = 0;
                if (config->battler_state_is_first_turn_width == 2 &&
                    HNS_LIVE_BATTLER_STATE_IS_FIRST_TURN_BIT % 8 +
                        config->battler_state_is_first_turn_width <= 8 &&
                    battler_state_addr >= DUALDEX_GBA_EWRAM_BASE &&
                    (size_t)(battler_state_addr - DUALDEX_GBA_EWRAM_BASE) < ewram_size &&
                    read(user, battler_state_addr, &first_turn_byte, 1)) {
                    const uint32_t shift = HNS_LIVE_BATTLER_STATE_IS_FIRST_TURN_BIT % 8;
                    out_state->first_turn_observed = true;
                    out_state->is_first_turn = (uint8_t)((first_turn_byte >> shift) & 0x3u);
                }

                const uint32_t counter_addr = bs_ptr + config->battle_struct_supreme_overlord_counter_offset +
                    (uint32_t)battler * config->supreme_overlord_counter_stride;
                uint8_t counter = 0;
                if (config->supreme_overlord_counter_stride == 1 &&
                    config->supreme_overlord_counter_count == HNS_LIVE_MAX_BATTLERS_COUNT &&
                    counter_addr >= DUALDEX_GBA_EWRAM_BASE &&
                    (size_t)(counter_addr - DUALDEX_GBA_EWRAM_BASE) < ewram_size &&
                    read(user, counter_addr, &counter, 1)) {
                    out_state->supreme_overlord_counter_observed = true;
                    out_state->supreme_overlord_counter = counter;
                }

                const uint32_t usable_addr = bs_ptr + config->battle_struct_gimmick_offset +
                    config->battle_gimmick_usable_offset + battler;
                const uint32_t select_addr = bs_ptr + config->battle_struct_gimmick_offset +
                    config->battle_gimmick_player_select_offset;
                uint8_t usable = 0, player_select = 0;
                if (usable_addr >= DUALDEX_GBA_EWRAM_BASE &&
                    (size_t)(usable_addr - DUALDEX_GBA_EWRAM_BASE) < ewram_size &&
                    select_addr >= DUALDEX_GBA_EWRAM_BASE &&
                    (size_t)(select_addr - DUALDEX_GBA_EWRAM_BASE) < ewram_size &&
                    read(user, usable_addr, &usable, 1) && read(user, select_addr, &player_select, 1) &&
                    player_select <= 1) {
                    const uint8_t selected_gimmick = player_select != 0 ? usable : 0;
                    if (selected_gimmick < config->battle_gimmick_count) {
                        out_state->selected_gimmick_observed = true;
                        out_state->selected_gimmick = selected_gimmick;
                    }
                }
            }
        }
    }

    read_analytic_turn_order(read, user, ewram_size, config, battler, out_state);

    if (!out_state->hp_observed || out_state->hp == 0) return false;
    if (battle.battlers_count == 4) {
        uint32_t first[58], second[58];
        if (read_doubles_operands(read, user, ewram, ewram_size, config, battle.battle_type_flags, first) &&
            read_doubles_operands(read, user, ewram, ewram_size, config, battle.battle_type_flags, second) &&
            memcmp(first, second, sizeof(first)) == 0 &&
            first[1] == battle.battlers_count && first[2] == battle.absent_battler_flags) {
            const uint32_t* r = first + 6 + (uint8_t)battler * 13;
            if (r[1] == battle.position[(uint8_t)battler] && r[2] == (uint32_t)party_slot &&
                r[3] == out_state->hp && r[4] == out_state->species_id &&
                r[5] == out_state->ability_id && r[6] == out_state->item_id) {
                memcpy(out_state->doubles_operands, first, sizeof(first));
                out_state->doubles_observed = true;
            }
        }
    }
    out_state->status = (out_state->ability_invalid || out_state->types_invalid ||
                         out_state->item_invalid || out_state->stages_invalid ||
                         (out_state->volatiles_observed && out_state->volatile_semi_invulnerable >= HNS_LIVE_SEMI_INVULNERABLE_COUNT) ||
                         (out_state->volatiles_observed &&
                          out_state->volatile_paradox_boosted_stat >= HNS_LIVE_NUM_STATS) ||
                         (out_state->volatiles_observed &&
                          out_state->volatile_transformed_mon_species >= HNS_LIVE_NUM_SPECIES) ||
                         (out_state->supreme_overlord_counter_observed &&
                          out_state->supreme_overlord_counter > 5))
        ? BATTLER_RUNTIME_STATE_OBSERVED_INVALID
        : BATTLER_RUNTIME_STATE_OBSERVED;
    return true;
}

bool pokemon_read_battle_stat_stages(
    const uint8_t* ewram,
    size_t ewram_size,
    const GameMemoryConfig* config,
    uint8_t battler_index,
    int8_t out_stages[7]
) {
    // This EWRAM-only API cannot reach the authoritative IWRAM gate of Unbound or the captured
    // CFRU ROMs. The H&S runtime ABI reader also deliberately remains unavailable for CFRU
    // (including type3).
    if (config && (config->game_id == GAME_UNBOUND || cfru_is_sibling_battle_layout(config))) return false;
    if (!ewram || !config_is_usable(config) || config->battle_mons_offset == 0 ||
        config->battle_mons_offset + ((size_t)(battler_index + 1) * config->battle_mons_size) > ewram_size) {
        return false;
    }

    const uint8_t* b = ewram + config->battle_mons_offset + (battler_index * config->battle_mons_size);
    uint16_t species = read_battle_mon_species(b, config);
    const uint16_t max_species = (config->storage_layout == PKMN_STORAGE_ROWE_76) ? 1960u : 2000u;
    if (species == 0 || species >= max_species) return false;

    // Stat stages in struct BattlePokemon live at a layout-declared offset (0x18 for both the
    // vanilla Gen 3 and the H&S 2.0.5 layouts, but declared per game rather than assumed).
    // statStages[8]: 0=HP(unused), 1=ATK, 2=DEF, 3=SPEED, 4=SPATK, 5=SPDEF, 6=ACC, 7=EVASION
    // Default neutral stage in Gen 3 is 6 (range 0..12)
    uint32_t stages_offset = config->battle_mons_stat_stages_offset;
    if (stages_offset == 0 || stages_offset + 8 > config->battle_mons_size ||
        config->battle_mons_offset + (battler_index * config->battle_mons_size) + stages_offset + 8 > ewram_size) {
        return false;
    }
    const uint8_t* stages = b + stages_offset;
    out_stages[0] = (int8_t)((int)stages[1] - 6); // Atk
    out_stages[1] = (int8_t)((int)stages[2] - 6); // Def
    out_stages[2] = (int8_t)((int)stages[3] - 6); // Spe
    out_stages[3] = (int8_t)((int)stages[4] - 6); // SpA
    out_stages[4] = (int8_t)((int)stages[5] - 6); // SpD
    out_stages[5] = (int8_t)((int)stages[6] - 6); // Acc
    out_stages[6] = (int8_t)((int)stages[7] - 6); // Eva

    for (int i = 0; i < 7; i++) {
        if (out_stages[i] < -6) out_stages[i] = -6;
        if (out_stages[i] > 6) out_stages[i] = 6;
    }
    return true;
}

bool pokemon_read_battle_stat_stages_gba(
    DualDexGbaReadFn read,
    void* user,
    const uint8_t* ewram,
    size_t ewram_size,
    const GameMemoryConfig* config,
    uint8_t battler_index,
    int8_t out_stages[7]
) {
    // R.O.W.E., Unbound, and the captured CFRU ROMs keep stale gBattleMons after a battle, so their stages
    // are only published behind the gMain.inBattle lifecycle gate.
    if (!config || (config->game_id != GAME_UNBOUND && config->storage_layout != PKMN_STORAGE_ROWE_76 &&
                    !cfru_is_sibling_battle_layout(config))) {
        return pokemon_read_battle_stat_stages(ewram, ewram_size, config, battler_index, out_stages);
    }

    BattleStateRaw battle;
    if (!out_stages ||
        pokemon_read_battle_lifecycle(read, user, ewram, ewram_size, config, &battle) !=
            BATTLE_LIFECYCLE_ACTIVE ||
        battler_index >= battle.battlers_count || battler_index >= DUALDEX_MAX_BATTLERS) {
        return false;
    }

    const size_t mon = config->battle_mons_offset + (size_t)battler_index * config->battle_mons_size;
    const size_t stages_offset = config->battle_mons_stat_stages_offset;
    if (!config->battle_mons_offset || config->battle_mons_size < 2 ||
        mon + config->battle_mons_size > ewram_size ||
        !stages_offset || stages_offset + 8 > config->battle_mons_size) {
        return false;
    }
    const uint16_t species = read_battle_mon_species(ewram + mon, config);
    const uint16_t max_species = (config->storage_layout == PKMN_STORAGE_ROWE_76) ? 1960u : 2000u;
    if (species == 0 || species >= max_species) return false;

    // Skip CFRU type3 at the base, and validate everything before publishing any stages.
    const uint8_t* stages = ewram + mon + stages_offset + 1;
    for (size_t i = 0; i < 7; i++) {
        if (stages[i] > 12) return false;
    }
    for (size_t i = 0; i < 7; i++) {
        out_stages[i] = (int8_t)((int)stages[i] - 6);
    }
    return true;
}

static bool layout_declares_battle_ui_gba(const GameMemoryConfig* config) {
    return config != NULL &&
           layout_declares_lifecycle_gate(config) &&
           config->battle_main_func_gba_address != 0 &&
           config->action_selection_func_ptr != 0 &&
           config->battler_controller_funcs_gba_address != 0 &&
           config->action_selection_cursor_gba_address != 0 &&
           config->move_selection_cursor_gba_address != 0 &&
           config->handle_input_choose_action_func_ptr != 0 &&
           config->handle_input_choose_move_func_ptr != 0;
}

static uint32_t shifted_thumb_target(uint32_t ptr, uint32_t shift) {
    return ptr != 0 ? ((ptr & ~1u) + shift) : 0;
}

uint32_t pokemon_read_battle_ui_gba(
    DualDexGbaReadFn read, void* user, const uint8_t* ewram, size_t ewram_size,
    const GameMemoryConfig* config
) {
    if (!layout_declares_battle_ui_gba(config)) {
        if (layout_declares_lifecycle_gate(config)) {
            // Authoritative lifecycle without verified controller/menu layout fails closed to
            // UNKNOWN (5) while ACTIVE, or NONE (0) when not in battle.
            return pokemon_read_battle_lifecycle(read, user, ewram, ewram_size, config, NULL) ==
                   BATTLE_LIFECYCLE_ACTIVE ? 5 : 0;
        }
        return pokemon_read_battle_ui_state(ewram, ewram_size, config);
    }
    BattleStateRaw battle;
    uint8_t bytes[4];
    if (!read || pokemon_read_battle_lifecycle(read, user, ewram, ewram_size, config, &battle) !=
            BATTLE_LIFECYCLE_ACTIVE || !battle.absent_flags_readable ||
        !read(user, config->battle_main_func_gba_address, bytes, sizeof(bytes))) {
        return 5;
    }
    uint32_t ui_shift = 0;
    if (config->battle_ui_rev1_rom_shift != 0) {
        uint8_t revision = 0xFF;
        if (!read(user, 0x080000BCu, &revision, 1) || revision > 1) {
            return 5;
        }
        ui_shift = (uint32_t)revision * config->battle_ui_rev1_rom_shift;
    }
    const uint32_t callback = read32_le(bytes) & ~1u;
    uint8_t players = 0;
    int battler = -1;
    for (uint8_t b = 0; b < battle.battlers_count; b++) {
        if ((battle.position[b] & 1u) == 0) {
            players++;
            if (!(battle.absent_battler_flags & (1u << b))) battler = b;
        }
    }
    // Count all player positions: doubles are refused even with an absent partner.
    // No arbitrary flank is chosen; gActiveBattler (battle-loop scratch) is never read.
    if (players != 1 || battler < 0) return 5u | ((uint32_t)players << 16);
    if (battle.kind != BATTLE_KIND_WILD_SINGLE && battle.kind != BATTLE_KIND_TRAINER_SINGLE) return 5;
    const uint32_t run_turn_fn = shifted_thumb_target(config->run_turn_actions_func_ptr, ui_shift);
    if (run_turn_fn != 0 && callback == run_turn_fn) {
        return 7u | ((uint32_t)(battler + 1) << 4) | ((uint32_t)players << 16);
    }
    // A different callback is not evidence that the selected move was accepted.
    if (callback != shifted_thumb_target(config->action_selection_func_ptr, ui_shift)) return 5;
    if (!read(user, config->battler_controller_funcs_gba_address + (uint32_t)battler * 4u,
              bytes, sizeof(bytes))) return 5;
    uint32_t handler = read32_le(bytes) & ~1u;
    uint32_t state = 4;
    if (handler == shifted_thumb_target(config->handle_input_choose_action_func_ptr, ui_shift)) state = 1;
    else if (handler == shifted_thumb_target(config->handle_input_choose_move_func_ptr, ui_shift)) state = 2;
    else {
        const uint32_t target_fn = shifted_thumb_target(config->handle_input_choose_target_func_ptr, ui_shift);
        const uint32_t wait_fn = shifted_thumb_target(config->controller_wait_for_string_func_ptr, ui_shift);
        if (target_fn != 0 && handler == target_fn) state = 6;
        // Still in action selection, so this string is a selection-time refusal (choice lock, Disable,
        // Taunt, no PP). The engine waits for the player's A/B on it; it never returns to the menu by itself.
        else if (wait_fn != 0 && handler == wait_fn) state = 8;
    }
    uint8_t action, move;
    if (!read(user, config->action_selection_cursor_gba_address + (uint32_t)battler, &action, 1) ||
        !read(user, config->move_selection_cursor_gba_address + (uint32_t)battler, &move, 1)) return 5;
    return state | ((uint32_t)(battler + 1) << 4) | ((uint32_t)players << 16) |
           (action < 4 ? (uint32_t)(action + 1) << 8 : 0) |
           (move < 4 ? (uint32_t)(move + 1) << 12 : 0);
}

uint8_t pokemon_read_battle_ui_state(
    const uint8_t* ewram,
    size_t ewram_size,
    const GameMemoryConfig* config
) {
    if (config && (config->game_id == GAME_UNBOUND || cfru_is_sibling_battle_layout(config))) {
        return 0; // IWRAM gate unavailable
    }
    if (!ewram || !config_is_usable(config) || config->battle_mons_offset == 0 ||
        config->battle_mons_offset + config->battle_mons_size > ewram_size) {
        return 0; // UNKNOWN
    }

    const uint8_t* b0 = ewram + config->battle_mons_offset;
    uint16_t b0_species = read_battle_mon_species(b0, config);
    if (b0_species == 0 || b0_species >= 2000) {
        return 0; // NOT IN BATTLE
    }

    // EWRAM battle-mon data proves neither menu nor cursor state.  This includes a fainted
    // battler: HP == 0 may be animation, text, forced-switch transition, or opponent action.
    // Menu readers must come from authoritative controller-state evidence in future work.
    return 5;
}

/**
 * Legacy EWRAM-only battle presence.
 *
 * `gBattleMons[0].species` is EWRAM `.bss`: the engine does not clear it when a battle ends, so a
 * plausible species word is not evidence that a battle is running. This reading is retained ONLY
 * for layouts that declare no authoritative lifecycle gate (FireRed, Emerald and the other vanilla
 * titles), whose behaviour is deliberately unchanged by this work.
 */
static uint8_t read_legacy_battle_presence(
    const uint8_t* ewram,
    size_t ewram_size,
    const GameMemoryConfig* config
) {
    if (!ewram || !config_is_usable(config) || config->battle_mons_offset == 0 ||
        config->battle_mons_offset + config->battle_mons_size > ewram_size) {
        return 2; // UNKNOWN: reader unavailable or malformed memory range
    }

    uint16_t species = read_battle_mon_species(ewram + config->battle_mons_offset, config);
    if (species == 0) return 0;
    if (species >= 2000) return 2;
    return 1; // A plausible live battle-mon is observed; UI state remains unknown.
}

uint8_t pokemon_read_battle_presence(
    const uint8_t* ewram,
    size_t ewram_size,
    const GameMemoryConfig* config
) {
    return pokemon_read_battle_presence_gba(NULL, NULL, ewram, ewram_size, config);
}

uint8_t pokemon_read_battle_presence_gba(
    DualDexGbaReadFn read,
    void* user,
    const uint8_t* ewram,
    size_t ewram_size,
    const GameMemoryConfig* config
) {
    // Fail closed before anything else: an unknown game has no layout, so "the layout cannot
    // tell" must never be reported as NOT_OBSERVED.
    if (!ewram || !config_is_usable(config)) return 2; // UNKNOWN

    // A layout that declares the authoritative lifecycle gate answers presence from that gate and
    // from nothing else. Without an absolute-address reader the gate is unreachable, so the answer
    // is UNKNOWN rather than a reconstruction from stale EWRAM.
    if (layout_declares_lifecycle_gate(config)) {
        if (config->battlers_count_offset == 0 || config->battle_type_flags_offset == 0 ||
            config->battle_outcome_offset == 0) {
            return 2; // UNKNOWN: the layout cannot supply a complete lifecycle snapshot
        }
        if (!read || ewram_size == 0) return 2; // UNKNOWN: the lifecycle gate is unreachable

        BattleStateRaw state;
        switch (pokemon_read_battle_lifecycle(read, user, ewram, ewram_size, config, &state)) {
            case BATTLE_LIFECYCLE_ACTIVE:
                return 1; // OBSERVED
            case BATTLE_LIFECYCLE_INACTIVE:
                // The engine itself says no battle is running. This is the case that a stale
                // gBattleMons species word used to be mistaken for.
                return 0; // NOT_OBSERVED
            case BATTLE_LIFECYCLE_INITIALIZING:
            case BATTLE_LIFECYCLE_ENDING:
            case BATTLE_LIFECYCLE_UNKNOWN:
            default:
                // Starting up, tearing down, or the authority is unreadable. None of those is
                // evidence that a battle is running, and none is evidence that it is not.
                return 2; // UNKNOWN
        }
    }

    return read_legacy_battle_presence(ewram, ewram_size, config);
}

/* ---- H&S 2.0.5 runtime target count (Gap C4c) ---- */

/*
 * BATTLE_PARTNER(id) = (id) ^ BIT_FLANK, where BIT_FLANK = 2.
 * Battler positions: 0=PlayerLeft, 1=OpponentLeft, 2=PlayerRight, 3=OpponentRight.
 * Partner of PlayerLeft(0) is PlayerRight(2), and vice versa.
 * Partner of OpponentLeft(1) is OpponentRight(3), and vice versa.
 */
#define HNS_BIT_FLANK 2
#define HNS_BATTLE_PARTNER(id) ((uint8_t)((id) ^ HNS_BIT_FLANK))

/*
 * IsBattlerAlive: a battler is alive when it is not absent (gAbsentBattlerFlags)
 * and has nonzero HP. We approximate "alive" as "not absent" because the absent
 * flags already capture fainted/forced-out battlers in the authoritative lifecycle
 * resolution. A battler that is present but at 0 HP is in a transition window
 * and should not be counted as a live target.
 *
 * However, for the target-count function we only need the absent flags: the upstream
 * GetMoveTargetCount uses IsBattlerAlive which checks HP > 0 AND not absent.
 * Since we are computing the count for the ATTACKER's move (the attacker is alive),
 * and the count is about how many targets are present on the opposing side, we
 * check absent flags for the relevant opponents.
 */
uint8_t pokemon_compute_hns_target_count(
    uint8_t absent_battler_flags,
    uint8_t battlers_count,
    uint8_t attacker_battler,
    uint8_t defender_battler,
    uint8_t move_target_class
) {
    /* Validate inputs: battlers must be in range, count must be 2 or 4 */
    if (battlers_count != 2 && battlers_count != 4) return 0;
    if (attacker_battler >= battlers_count) return 0;
    if (defender_battler >= battlers_count) return 0;

    switch (move_target_class) {
    case HNS_MOVE_TARGET_BOTH:
    case HNS_MOVE_TARGET_FOES_AND_ALLY: {
        /*
         * TARGET_BOTH: counts present opponents (defender + its partner).
         * TARGET_FOES_AND_ALLY: counts present opponents + attacker's partner.
         *
         * Upstream code (battle_util.c:6122):
         *   TARGET_BOTH:
         *     return !(gAbsentBattlerFlags & (1u << battlerDef))
         *          + !(gAbsentBattlerFlags & (1u << BATTLE_PARTNER(battlerDef)));
         *   TARGET_FOES_AND_ALLY:
         *     return !(gAbsentBattlerFlags & (1u << battlerDef))
         *          + !(gAbsentBattlerFlags & (1u << BATTLE_PARTNER(battlerDef)))
         *          + !(gAbsentBattlerFlags & (1u << BATTLE_PARTNER(battlerAtk)));
         */
        uint8_t def_present = !(absent_battler_flags & (1u << defender_battler));
        uint8_t def_partner = HNS_BATTLE_PARTNER(defender_battler);
        uint8_t def_partner_present = 0;
        if (def_partner < battlers_count) {
            def_partner_present = !(absent_battler_flags & (1u << def_partner));
        }

        uint8_t count = def_present + def_partner_present;

        if (move_target_class == HNS_MOVE_TARGET_FOES_AND_ALLY) {
            uint8_t atk_partner = HNS_BATTLE_PARTNER(attacker_battler);
            if (atk_partner < battlers_count) {
                count += !(absent_battler_flags & (1u << atk_partner));
            }
        }

        return count;
    }
    case HNS_MOVE_TARGET_OPPONENTS_FIELD:
        return 1;
    default:
        /* Every other class fails closed. Single-target classes
         * (TARGET_SELECTED=1, TARGET_OPPONENT=4, TARGET_RANDOM=5, ...),
         * user-targeting classes and any unknown value must NOT yield a
         * fabricated count of 1: upstream returns IsBattlerAlive(...), which
         * requires authoritative per-battler HP state this pure function does
         * not have. Return 0 so the boundary fails closed, matching the
         * Kotlin rule (Hns205MoveEffects target classes 6/11/13 only). */
        return 0;
    }
}

/* ---- Live Singles battler snapshot reader (CFRU, Expansion Trio, R.O.W.E.) ---- */

bool pokemon_read_live_battler_state_gba(
    DualDexGbaReadFn read,
    void* user,
    const uint8_t* ewram,
    size_t ewram_size,
    const GameMemoryConfig* config,
    LiveBattlerRole role,
    LiveBattlerSnapshot* out
) {
    if (!out) return false;
    memset(out, 0, sizeof(*out));
    out->status = LIVE_BATTLER_UNAVAILABLE;
    out->battler_index = -1;
    out->party_slot = -1;

    if (!read || !ewram || ewram_size == 0 || !config_is_usable(config)) {
        return false;
    }
    if (role != LIVE_BATTLER_ROLE_PLAYER && role != LIVE_BATTLER_ROLE_OPPONENT) {
        return false;
    }

    // Explicit allowlist of 2-boot-verified non-H&S families. H&S 2.0.5 uses its
    // dedicated BattlerRuntimeState pipeline; Ghost Grey and unknown
    // layouts stay fail-closed without reading memory.
    bool is_cfru = false;
    bool is_odyssey = false;
    bool is_rowe = false;
    bool is_vanilla_gen3 = false;
    bool requires_cfru_ext = false;
    bool requires_expansion_field = false;
    LiveBattlerTypeEncoding type_encoding = LIVE_BATTLER_TYPES_UNKNOWN;
    uint16_t max_species = 2000u;

    switch (config->game_id) {
        case GAME_UNBOUND:
        case GAME_RADICAL_RED:
        case GAME_GS_CHRONICLES:
            if (config->battle_mons_offset == 0 ||
                config->battle_mons_size != 0x58u ||
                config->battle_mons_stat_stages_offset != 0x18u) {
                return false;
            }
            is_cfru = true;
            requires_cfru_ext = true;
            type_encoding = LIVE_BATTLER_TYPES_CFRU;
            break;

        case GAME_POKEMON_ODYSSEY:
            if (config->battle_mons_offset == 0 ||
                config->battle_mons_size != 0x58u ||
                config->battle_mons_stat_stages_offset != 0x18u) {
                return false;
            }
            is_cfru = true;
            is_odyssey = true;
            type_encoding = LIVE_BATTLER_TYPES_CFRU;
            break;

        case GAME_EMERALD_IMPERIUM:
        case GAME_EMERALD_SEAGLASS:
        case GAME_POKEMON_LAZARUS:
            if (config->battle_mons_offset == 0 ||
                config->battle_mons_size != 0x60u ||
                config->battle_mons_stat_stages_offset != 0x18u) {
                return false;
            }
            requires_expansion_field = true;
            type_encoding = LIVE_BATTLER_TYPES_EXPANSION_1BASED;
            break;

        case GAME_ROWE_2_1_9_1:
            if (config->storage_layout != PKMN_STORAGE_ROWE_76 ||
                config->battle_mons_offset == 0 ||
                config->battle_mons_size != 0x60u ||
                config->battle_mons_stat_stages_offset != 0x18u) {
                return false;
            }
            is_rowe = true;
            requires_expansion_field = true;
            type_encoding = LIVE_BATTLER_TYPES_ROWE_0BASED;
            max_species = 1960u;
            break;

        case GAME_EMERALD:
        case GAME_FIRERED:
        case GAME_LEAFGREEN:
        case GAME_RUBY:
        case GAME_SAPPHIRE:
        case GAME_EMERALD_LEGACY:
        case GAME_EMERALD_KAIZO:
            if (config->battle_mons_offset == 0 ||
                config->battle_mons_size != 0x58u ||
                config->battle_mons_stat_stages_offset != 0x18u ||
                config->side_statuses_stride != 2u) {
                return false;
            }
            is_vanilla_gen3 = true;
            type_encoding = LIVE_BATTLER_TYPES_VANILLA_GEN3;
            max_species = GEN3_LAST_SPECIES + 1u;
            break;

        default:
            return false;
    }

    // Require every family-specific field/side/volatile global to be explicitly declared.
    if (config->battle_weather_offset == 0u ||
        config->battle_weather_offset + 2u > ewram_size ||
        config->side_statuses_offset == 0u ||
        (config->side_statuses_stride != 2u && config->side_statuses_stride != 4u) ||
        config->side_statuses_offset + ((size_t)config->side_statuses_stride * 2u) > ewram_size ||
        config->statuses3_offset == 0u ||
        config->statuses3_offset + 16u > ewram_size) {
        return false;
    }
    if (requires_cfru_ext) {
        if (config->terrain_type_offset == 0u ||
            config->terrain_type_offset >= ewram_size ||
            config->battle_circus_flags_offset == 0u ||
            config->battle_circus_flags_offset + 4u > ewram_size ||
            config->new_bs_ptr_offset == 0u ||
            config->new_bs_ptr_offset + 4u > ewram_size) {
            return false;
        }
    }
    if (requires_expansion_field) {
        if (config->field_statuses_offset == 0u ||
            config->field_statuses_offset + 4u > ewram_size ||
            config->statuses4_offset == 0u ||
            config->statuses4_offset + 16u > ewram_size) {
            return false;
        }
    }

    BattleStateRaw battle;
    if (pokemon_read_battle_lifecycle(read, user, ewram, ewram_size, config, &battle) !=
        BATTLE_LIFECYCLE_ACTIVE) {
        return false;
    }
    if (!battle.absent_flags_readable ||
        battle.battlers_count > DUALDEX_MAX_BATTLERS ||
        (battle.absent_battler_flags >> battle.battlers_count) != 0u) {
        return false;
    }

    // Doubles / Multi / Partner battles fail closed as AMBIGUOUS rather than
    // collapsing to a single side slot.
    if (battle.battlers_count > 2u ||
        battle.kind == BATTLE_KIND_DOUBLES ||
        battle.kind == BATTLE_KIND_MULTI_OR_PARTNER) {
        out->status = LIVE_BATTLER_AMBIGUOUS;
        out->battlers_count = battle.battlers_count;
        out->absent_battler_flags = battle.absent_battler_flags;
        return false;
    }
    if (battle.battlers_count != 2u) {
        return false;
    }

    // Positive per-game Singles battle-kind allowlist matching 2-boot evidence:
    //   - Unbound / GS Chronicles / Odyssey / Pokemon Lazarus / Hoenn Vanilla+Kaizo+Legacy: WILD_SINGLE only
    //   - FireRed / LeafGreen: TRAINER_SINGLE only
    //   - Radical Red / Emerald Imperium / Emerald Seaglass / R.O.W.E. 2.1.9.1: WILD_SINGLE or TRAINER_SINGLE
    bool kind_allowed = false;
    switch (config->game_id) {
        case GAME_UNBOUND:
        case GAME_GS_CHRONICLES:
        case GAME_POKEMON_ODYSSEY:
        case GAME_POKEMON_LAZARUS:
        case GAME_EMERALD:
        case GAME_RUBY:
        case GAME_SAPPHIRE:
        case GAME_EMERALD_LEGACY:
        case GAME_EMERALD_KAIZO:
            kind_allowed = (battle.kind == BATTLE_KIND_WILD_SINGLE);
            break;
        case GAME_FIRERED:
        case GAME_LEAFGREEN:
            kind_allowed = (battle.kind == BATTLE_KIND_TRAINER_SINGLE);
            break;
        case GAME_RADICAL_RED:
        case GAME_EMERALD_IMPERIUM:
        case GAME_EMERALD_SEAGLASS:
        case GAME_ROWE_2_1_9_1:
            kind_allowed = (battle.kind == BATTLE_KIND_WILD_SINGLE ||
                            battle.kind == BATTLE_KIND_TRAINER_SINGLE);
            break;
        default:
            kind_allowed = false;
            break;
    }
    if (!kind_allowed) {
        return false;
    }

    const uint8_t target_side = (role == LIVE_BATTLER_ROLE_PLAYER) ? 0u : 1u;
    int matched_battler = -1;
    uint8_t matched_count = 0u;
    for (uint8_t b = 0; b < battle.battlers_count; b++) {
        if ((battle.position[b] & 1u) != target_side) continue;
        if (battle.absent_battler_flags & (1u << b)) continue;
        matched_battler = (int)b;
        matched_count++;
    }
    if (matched_count == 0u) {
        return false;
    }
    if (matched_count > 1u) {
        out->status = LIVE_BATTLER_AMBIGUOUS;
        out->battlers_count = battle.battlers_count;
        out->absent_battler_flags = battle.absent_battler_flags;
        return false;
    }

    const int16_t party_slot_raw = battle.party_index[matched_battler];
    if (party_slot_raw < 0 || party_slot_raw >= 6) {
        return false;
    }
    const uint8_t party_slot = (uint8_t)party_slot_raw;

    const size_t mon_off = (size_t)config->battle_mons_offset +
                           ((size_t)matched_battler * config->battle_mons_size);
    if (mon_off + config->battle_mons_size > ewram_size) {
        return false;
    }
    const uint8_t* mon = ewram + mon_off;

    // Validate Atk..Eva stat stages at +0x19..+0x1F before publishing anything.
    // On CFRU (Unbound/Radical Red), +0x18 is type3 (blank=20); on Odyssey & Vanilla Gen III
    // (+Kaizo/+Legacy), +0x18 is statStages[0] (validated <= 12, no 3rd type);
    // on Expansion/R.O.W.E., +0x18 is the unused HP stage.
    if ((is_odyssey || is_vanilla_gen3) && mon[0x18u] > 12u) {
        return false;
    }
    int8_t stages[8];
    stages[0] = 0;
    for (size_t i = 1; i < 8; i++) {
        const uint8_t raw_stage = mon[0x18u + i];
        if (raw_stage > 12u) {
            return false;
        }
        stages[i] = (int8_t)((int)raw_stage - 6);
    }

    const uint16_t species    = read_battle_mon_species(mon, config);
    const uint16_t attack     = read16_le(mon + 0x02u);
    const uint16_t defense    = read16_le(mon + 0x04u);
    const uint16_t speed      = read16_le(mon + 0x06u);
    const uint16_t sp_attack  = read16_le(mon + 0x08u);
    const uint16_t sp_defense = read16_le(mon + 0x0Au);
    const uint16_t moves[4]   = {
        read16_le(mon + 0x0Cu),
        read16_le(mon + 0x0Eu),
        read16_le(mon + 0x10u),
        read16_le(mon + 0x12u),
    };

    uint16_t hp = 0;
    uint16_t max_hp = 0;
    uint8_t level = 0;
    uint16_t item = 0;
    uint16_t ability = 0;
    uint8_t types[3] = {0, 0, 0};
    uint32_t personality = 0;
    uint32_t status1 = 0;
    uint32_t ot_id = 0;

    if (is_cfru || is_vanilla_gen3) {
        // Gen III / CFRU struct BattlePokemon (0x58 bytes):
        //   +0x0C..+0x12 moves[4], +0x18 type3 (CFRU) or statStages[0] (Odyssey/Vanilla),
        //   +0x19..+0x1F statStages[1..7], +0x20 u8 ability (0..255; Vanilla 0..77; Radical Red folds
        //   Pure Power -> 37 and Filter -> 100 in ABILITY(bank) @ 0x090757D0),
        //   +0x21 type1, +0x22 type2, +0x28 hp, +0x2A level, +0x2C maxHP,
        //   +0x2E item, +0x48 personality, +0x4C status1, +0x54 otId
        ability     = mon[0x20u];
        types[0]    = mon[0x21u];
        types[1]    = mon[0x22u];
        types[2]    = is_vanilla_gen3 ? 0xFFu : (is_odyssey ? 20u : mon[0x18u]);
        hp          = read16_le(mon + 0x28u);
        level       = mon[0x2Au];
        max_hp      = read16_le(mon + 0x2Cu);
        item        = read16_le(mon + 0x2Eu);
        personality = read32_le(mon + 0x48u);
        status1     = read32_le(mon + 0x4Cu);
        ot_id       = read32_le(mon + 0x54u);
    } else {
        // pokeemerald-expansion & R.O.W.E. struct BattlePokemon (0x60 bytes):
        //   +0x0C..+0x12 moves[4], +0x18..+0x1F statStages[0..7], +0x20 u16 ability,
        //   +0x22..+0x24 types[0..2], +0x2A hp, +0x2C level, +0x2E maxHP,
        //   +0x30 item, +0x4C personality, +0x50 status1, +0x58 otId
        ability     = read16_le(mon + 0x20u);
        types[0]    = mon[0x22u];
        types[1]    = mon[0x23u];
        types[2]    = mon[0x24u];
        hp          = read16_le(mon + 0x2Au);
        level       = mon[0x2Cu];
        max_hp      = read16_le(mon + 0x2Eu);
        item        = read16_le(mon + 0x30u);
        personality = read32_le(mon + 0x4Cu);
        status1     = read32_le(mon + 0x50u);
        ot_id       = read32_le(mon + 0x58u);
    }

    // Bind live gBattleMons entry to its mapped party record via PID & OT ID so
    // stale post-battle or mid-send-out EWRAM can never be published.
    const uint32_t party_base = target_side ? config->enemy_party_offset : config->player_party_offset;
    const uint32_t party_gba = target_side ? config->enemy_party_gba_address : config->player_party_gba_address;
    if (is_rowe) {
        if (party_base == 0u) {
            return false;
        }
        const size_t party_off = (size_t)party_base + ((size_t)party_slot * ROWE_RAW_SLOT_BYTES);
        if (party_off + ROWE_RAW_SLOT_BYTES > ewram_size) {
            return false;
        }
        RoweRawSlot raw_slot;
        if (!rowe_raw_decode_slot(ewram + party_off, ROWE_RAW_SLOT_BYTES, &raw_slot) ||
            personality != raw_slot.pid || ot_id != raw_slot.otid) {
            return false;
        }
    } else {
        uint8_t party_hdr[8] = {0};
        const uint32_t slot_off = (uint32_t)party_slot * (uint32_t)sizeof(RawGbaPokemon);
        const uint32_t party_addr = (party_gba != 0u) ? (party_gba + slot_off) : 0u;
        const uint32_t ewram_slot_off = (party_base != 0u) ? (party_base + slot_off) : 0u;
        if (!read_party_region(read, user, ewram, ewram_size, party_addr, ewram_slot_off, party_hdr, 8u)) {
            return false;
        }
        if (personality != read32_le(party_hdr) || ot_id != read32_le(party_hdr + 4u)) {
            return false;
        }
    }

    // Strict field domain validation before publishing (fainted hp == 0 fails closed).
    if (species == 0u || species >= max_species ||
        (is_vanilla_gen3 && ((species >= 252u && species <= 276u) || ability > 77u)) ||
        level == 0u || level > 100u ||
        max_hp == 0u || max_hp > 2000u ||
        hp == 0u || hp > max_hp ||
        attack == 0u || attack > 2000u ||
        defense == 0u || defense > 2000u ||
        speed == 0u || speed > 2000u ||
        sp_attack == 0u || sp_attack > 2000u ||
        sp_defense == 0u || sp_defense > 2000u) {
        return false;
    }

    // Read authoritative battle-global field, side, and volatile state words.
    const uint16_t battle_weather = read16_le(ewram + config->battle_weather_offset);
    const size_t side_off = (size_t)config->side_statuses_offset +
                            ((size_t)target_side * config->side_statuses_stride);
    const uint32_t side_status = (config->side_statuses_stride == 2u)
        ? (uint32_t)read16_le(ewram + side_off)
        : read32_le(ewram + side_off);
    const uint32_t statuses3 = read32_le(ewram + config->statuses3_offset + ((size_t)matched_battler * 4u));
    uint32_t statuses4 = 0u;
    uint32_t field_statuses = 0u;
    uint32_t extra_battle_flags = 0u;

    if (requires_expansion_field) {
        field_statuses = read32_le(ewram + config->field_statuses_offset);
        statuses4 = read32_le(ewram + config->statuses4_offset + ((size_t)matched_battler * 4u));
    } else if (requires_cfru_ext) {
        field_statuses = (uint32_t)ewram[config->terrain_type_offset];
        if (read32_le(ewram + config->battle_circus_flags_offset) != 0u) {
            extra_battle_flags |= 0x01u;
        }
        const uint32_t new_bs_ptr = read32_le(ewram + config->new_bs_ptr_offset);
        if (new_bs_ptr < DUALDEX_GBA_EWRAM_BASE || (new_bs_ptr & 3u) != 0u) {
            extra_battle_flags |= 0x10u;
        } else {
            const size_t new_bs_off = (size_t)(new_bs_ptr - DUALDEX_GBA_EWRAM_BASE);
            // Capstone-verified per-ROM gNewBS struct offsets (Unbound & GS Chronicles match; Radical Red differs):
            //   Unbound 2.1.1.1:       ability override +0x7C+b (0x089C2B4C), gem +0x105 & 0x80 (0x089D23C0), dynamax +0x1EA+b (0x089D9EDC)
            //   GS Chronicles 2.7.6:   ability override +0x7C+b (0x09C7E4FC), gem +0x105 & 0x80 (0x09C8D09C), dynamax +0x1EA+b (0x09C948B4)
            //   Radical Red 4.10:      ability override +0x71+b (0x090755B0), gem +0xE7  & 0x02 (0x090855A8), dynamax +0x1A6+b (0x0908D7BC)
            const size_t dmax_off = (config->game_id == GAME_RADICAL_RED) ? 0x1A6u : 0x1EAu;
            const size_t gem_off  = (config->game_id == GAME_RADICAL_RED) ? 0xE7u  : 0x105u;
            const uint8_t gem_mask = (config->game_id == GAME_RADICAL_RED) ? 0x02u : 0x80u;
            const size_t ab_off   = (config->game_id == GAME_RADICAL_RED) ? 0x71u  : 0x7Cu;
            const size_t required_span = dmax_off + 4u;
            if (new_bs_off + required_span > ewram_size) {
                extra_battle_flags |= 0x10u;
            } else {
                // Active Dynamax timer (*gNewBS)[dmax_off + bank]
                if (ewram[new_bs_off + dmax_off + (size_t)matched_battler] != 0u) {
                    extra_battle_flags |= 0x02u;
                }
                // Consumed Gem flag (*gNewBS)[gem_off] & gem_mask
                if ((ewram[new_bs_off + gem_off] & gem_mask) != 0u) {
                    extra_battle_flags |= 0x04u;
                }
                // Neutralizing Gas / ability override (*gNewBS)[ab_off + bank]
                if (ewram[new_bs_off + ab_off + (size_t)matched_battler] != 0u) {
                    extra_battle_flags |= 0x08u;
                }
            }
        }
    }

    out->status               = LIVE_BATTLER_OBSERVED;
    out->battler_index        = (int8_t)matched_battler;
    out->party_slot           = (int8_t)party_slot;
    out->battlers_count       = battle.battlers_count;
    out->absent_battler_flags = battle.absent_battler_flags;
    out->type_encoding        = type_encoding;
    out->species              = species;
    out->attack               = attack;
    out->defense              = defense;
    out->speed                = speed;
    out->sp_attack            = sp_attack;
    out->sp_defense           = sp_defense;
    memcpy(out->moves, moves, sizeof(moves));
    out->hp                   = hp;
    out->max_hp               = max_hp;
    out->level                = level;
    out->item                 = item;
    out->ability              = ability;
    out->types[0]             = types[0];
    out->types[1]             = types[1];
    out->types[2]             = types[2];
    out->status1              = status1;
    memcpy(out->stat_stages, stages, sizeof(stages));
    out->personality          = personality;
    out->ot_id                = ot_id;
    out->field_state_observed = (extra_battle_flags & 0x10u) == 0u;
    out->battle_weather       = battle_weather;
    out->field_statuses       = field_statuses;
    out->side_status          = side_status;
    out->statuses3            = statuses3;
    out->statuses4            = statuses4;
    out->extra_battle_flags   = extra_battle_flags;
    return true;
}
