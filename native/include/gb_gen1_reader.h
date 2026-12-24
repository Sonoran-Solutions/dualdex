#ifndef DUALDEX_GB_GEN1_READER_H
#define DUALDEX_GB_GEN1_READER_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

/* Clean-room Game Boy Gen 1 (Red / Blue / Yellow, US/EU) WRAM reader.
 *
 * Written from the public Gen 1 WRAM structure documentation and the pret
 * `pokered` / `pokeyellow` disassembly memory layouts (symbol names are quoted
 * in comments for traceability). No GPL code was copied or translated.
 *
 * Every multi-byte integer in Gen 1 WRAM is BIG-endian. All readers are
 * fail-closed: on any failure they return false and clear the whole output. */

enum {
    GB_GEN1_PARTY_CAPACITY = 6,
    GB_GEN1_PARTY_STRUCT_BYTES = 44,
    GB_GEN1_BATTLE_STRUCT_BYTES = 29,
    GB_GEN1_NAME_BYTES = 11,       /* raw name field, 0x50-terminated */
    GB_GEN1_NAME_UTF8_BYTES = 34,  /* 11 glyphs x 3 UTF-8 bytes + NUL */
    GB_GEN1_MOVE_SLOTS = 4,
    GB_GEN1_SPECIES_LIST_END = 0xFF,
    GB_GEN1_NATIONAL_SPECIES_MAX = 151
};

/* Memory callback. `address` is the exact GB CPU/WRAM address: bank 0 is
 * 0xC000..0xCFFF and physical bank 1 is 0xD000..0xDFFF. Must copy exactly
 * `length` bytes and return true, or return false. The reader never issues a
 * single read that spans the 0xCFFF/0xD000 bank boundary (wEnemyMon does
 * straddle it; such reads are split into two callbacks). The caller must keep
 * the memory immutable (paused core) for the duration of one reader call. */
typedef bool (*GbGen1MemoryReadFn)(void* user, uint32_t address, void* out, size_t length);

typedef enum {
    GB_GEN1_RED_BLUE = 0,
    GB_GEN1_YELLOW = 1
} GbGen1Variant;

/* WRAM addresses, named after the pret symbols. */
typedef struct {
    uint16_t party_count;        /* wPartyCount */
    uint16_t party_species;      /* wPartySpecies (count + 1 bytes, 0xFF end) */
    uint16_t party_mons;         /* wPartyMons (6 x 44) */
    uint16_t party_mon_ot;       /* wPartyMonOT (6 x 11) */
    uint16_t party_mon_nicks;    /* wPartyMonNicks (6 x 11) */
    uint16_t is_in_battle;       /* wIsInBattle */
    uint16_t battle_mon;         /* wBattleMon (29-byte battle_struct) */
    uint16_t enemy_mon;          /* wEnemyMon (29-byte battle_struct) */
    uint16_t player_mon_number;  /* wPlayerMonNumber */
    uint16_t player_stat_levels; /* wPlayerMonStatMods */
    uint16_t enemy_stat_levels;  /* wEnemyMonStatMods */
    uint16_t obtained_badges;    /* wObtainedBadges */
} GbGen1MemoryConfig;

/* Returns NULL for an unknown variant. */
const GbGen1MemoryConfig* gb_gen1_memory_config(GbGen1Variant variant);

/* Internal index (0x00..0xFF) -> National Dex number (1..151).
 * Returns 0 for MissingNo. / unused indices. */
uint16_t gb_gen1_internal_to_national_species(uint8_t internal_id);

typedef struct {
    uint8_t attack, defense, speed, special;
    uint8_t hp; /* derived from the low bit of the other four */
} GbGen1Dvs;

typedef struct {
    uint8_t internal_species;
    uint16_t national_species;
    uint16_t current_hp;
    uint8_t box_level;
    uint8_t status;
    uint8_t type1, type2;
    uint8_t catch_rate_or_held_item;
    uint8_t moves[GB_GEN1_MOVE_SLOTS];
    uint16_t ot_id;
    uint32_t experience;
    uint16_t stat_exp[5]; /* HP, Attack, Defense, Speed, Special */
    GbGen1Dvs dvs;
    uint8_t pp[GB_GEN1_MOVE_SLOTS];
    uint8_t pp_ups[GB_GEN1_MOVE_SLOTS];
    uint8_t level;
    uint16_t max_hp, attack, defense, speed, special;
    char nickname[GB_GEN1_NAME_UTF8_BYTES];
    char ot_name[GB_GEN1_NAME_UTF8_BYTES];
} GbGen1Pokemon;

typedef struct {
    uint8_t count; /* 0..6 */
    GbGen1Pokemon members[GB_GEN1_PARTY_CAPACITY]; /* slots >= count are cleared */
    uint8_t badges_mask; /* wObtainedBadges, bit 0 = Boulder .. bit 7 = Earth */
} GbGen1PartySnapshot;

typedef struct {
    uint8_t internal_species;
    uint16_t national_species;
    uint16_t current_hp;
    uint8_t party_pos; /* battle_struct +3 (PartyPos / BoxLevel) */
    uint8_t status;
    uint8_t type1, type2;
    uint8_t catch_rate;
    uint8_t moves[GB_GEN1_MOVE_SLOTS];
    GbGen1Dvs dvs;
    uint8_t level;
    uint16_t max_hp;
    uint16_t attack, defense, speed, special; /* live, battle-modified stats */
    uint8_t pp[GB_GEN1_MOVE_SLOTS];
    uint8_t pp_ups[GB_GEN1_MOVE_SLOTS];
} GbGen1BattleMon;

/* Stat stages, -6..+6 (raw 1..13, 7 = neutral). */
typedef struct {
    int8_t attack, defense, speed, special, accuracy, evasion;
} GbGen1StatStages;

typedef struct {
    bool in_battle;            /* wIsInBattle is 1 (wild) or 2 (trainer) */
    uint8_t is_in_battle_raw;  /* raw wIsInBattle; 0xFF = lost battle */
    /* Everything below is valid only when in_battle is true. */
    uint8_t party_count;
    uint8_t active_party_slot; /* wPlayerMonNumber, < party_count */
    uint8_t badges_mask;
    GbGen1BattleMon player;
    GbGen1BattleMon enemy;
    GbGen1StatStages player_stages;
    GbGen1StatStages enemy_stages;
} GbGen1BattleSnapshot;

/* Decodes a Gen 1 (English) text field into NUL-terminated UTF-8, stopping at
 * the 0x50 terminator or after `raw_length` bytes. Unmapped bytes become '?'.
 * Returns the number of bytes written excluding the NUL; output that does not
 * fit is truncated at a glyph boundary. NULL/zero-size output returns 0. */
size_t gb_gen1_decode_text(const uint8_t* raw, size_t raw_length, char* out, size_t out_size);

/* Decodes and validates one 44-byte party_struct (names are left empty).
 * Rejects unknown species, level 0 or > 100, max HP 0, current HP > max HP. */
bool gb_gen1_parse_party_struct(const uint8_t* bytes, size_t length, GbGen1Pokemon* out);

/* Decodes and validates one 29-byte battle_struct (same rejections). */
bool gb_gen1_parse_battle_struct(const uint8_t* bytes, size_t length, GbGen1BattleMon* out);

bool gb_gen1_read_party(GbGen1MemoryReadFn read, void* user, GbGen1Variant variant,
                        GbGen1PartySnapshot* out);

/* Returns true with in_battle == false when wIsInBattle is neither 1 nor 2.
 * Returns false when a battle is flagged but its state does not validate
 * (e.g. the battle mons are not loaded yet); callers should retry later. */
bool gb_gen1_read_battle(GbGen1MemoryReadFn read, void* user, GbGen1Variant variant,
                         GbGen1BattleSnapshot* out);

#ifdef __cplusplus
}
#endif

#endif /* DUALDEX_GB_GEN1_READER_H */
