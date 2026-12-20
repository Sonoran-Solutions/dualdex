#ifndef DUALDEX_GBC_GEN2_READER_H
#define DUALDEX_GBC_GEN2_READER_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

/* Clean-room Game Boy Color Gen 2 (Gold / Silver / Crystal, US) WRAM reader.
 *
 * Written from the public Gen 2 WRAM structure documentation and the pret
 * `pokegold` / `pokecrystal` disassembly memory layouts (symbol names are
 * quoted in comments for traceability). No GPL code was copied or translated.
 *
 * Every multi-byte integer in Gen 2 WRAM is BIG-endian. All readers are
 * fail-closed: on any failure they return false and clear the whole output. */

enum {
    GBC_GEN2_PARTY_CAPACITY = 6,
    GBC_GEN2_PARTY_STRUCT_BYTES = 48,
    GBC_GEN2_BATTLE_STRUCT_BYTES = 32,
    GBC_GEN2_NAME_BYTES = 11,       /* raw name field, 0x50-terminated */
    GBC_GEN2_NAME_UTF8_BYTES = 34,  /* 11 glyphs x 3 UTF-8 bytes + NUL */
    GBC_GEN2_MOVE_SLOTS = 4,
    GBC_GEN2_SPECIES_LIST_END = 0xFF,
    GBC_GEN2_SPECIES_EGG = 0xFD,    /* wPartySpecies marker for an Egg */
    GBC_GEN2_SPECIES_MAX = 251,
    GBC_GEN2_WRAM_BANK_BYTES = 0x1000
};

/* Memory callback using the mGBA libretro linear WRAM address space
 * (docs/LONG_TERM_PLATFORM_ROADMAP.md section 3.1):
 *   0x0C000..0x0CFFF  WRAM bank 0
 *   0x0D000..0x0DFFF  physical WRAM bank 1 (NOT the SVBK-switched bank)
 *   0x10000..0x15FFF  CGB WRAM banks 2..7, 0x1000 bytes each
 * Must copy exactly `length` bytes and return true, or return false. A single
 * callback never crosses a bank boundary. The caller must keep the memory
 * immutable (paused core) for the duration of one reader call. */
typedef bool (*GbcGen2MemoryReadFn)(void* user, uint32_t address, void* out, size_t length);

/* Maps (WRAM bank, CPU address) to the linear address above. Fail-closed:
 * bank 0 only accepts 0xC000..0xCFFF, banks 1..7 only 0xD000..0xDFFF, and
 * banks > 7 are rejected. `*out_addr` is untouched on failure. */
bool gbc_gen2_wram_bank_to_linear_addr(uint8_t bank, uint16_t cpu_addr, uint32_t* out_addr);

/* Reads `length` bytes from one WRAM bank. Rejects NULL arguments, zero
 * length, invalid bank/address pairs, and ranges that would run past the end
 * of the bank. This is the entry point for CGB bank 2..7 state. */
bool gbc_gen2_read_wram_bank(GbcGen2MemoryReadFn read, void* user, uint8_t bank,
                             uint16_t cpu_addr, void* out, size_t length);

typedef enum {
    GBC_GEN2_GOLD_SILVER = 0,
    GBC_GEN2_CRYSTAL = 1
} GbcGen2Variant;

/* CPU addresses, named after the pret symbols. Addresses below 0xD000 are in
 * WRAM bank 0, the rest are in physical WRAM bank 1. */
typedef struct {
    uint16_t party_count;        /* wPartyCount */
    uint16_t party_species;      /* wPartySpecies (count + 1 bytes, 0xFF end) */
    uint16_t party_mons;         /* wPartyMons (6 x 48) */
    uint16_t party_mon_ot;       /* wPartyMonOTs (6 x 11) */
    uint16_t party_mon_nicks;    /* wPartyMonNicknames (6 x 11) */
    uint16_t battle_mode;        /* wBattleMode */
    uint16_t cur_battle_mon;     /* wCurBattleMon */
    uint16_t battle_mon;         /* wBattleMon (32-byte battle_struct) */
    uint16_t enemy_mon;          /* wEnemyMon (32-byte battle_struct) */
    uint16_t player_stat_levels; /* wPlayerStatLevels (7 bytes) */
    uint16_t enemy_stat_levels;  /* wEnemyStatLevels (7 bytes) */
} GbcGen2MemoryConfig;

/* Returns NULL for an unknown variant. */
const GbcGen2MemoryConfig* gbc_gen2_memory_config(GbcGen2Variant variant);

typedef struct {
    uint8_t attack, defense, speed, special;
    uint8_t hp; /* derived from the low bit of the other four */
} GbcGen2Dvs;

/* Exact Gen 2 shiny rule: Def == Spd == Spc == 10 and Attack bit 1 set. */
bool gbc_gen2_dvs_are_shiny(const GbcGen2Dvs* dvs);

typedef struct {
    uint8_t species;   /* National Dex 1..251; for an Egg, the species inside */
    bool is_egg;       /* wPartySpecies entry was 0xFD */
    uint8_t held_item;
    uint8_t moves[GBC_GEN2_MOVE_SLOTS];
    uint16_t ot_id;
    uint32_t experience;
    uint16_t stat_exp[5]; /* HP, Attack, Defense, Speed, Special */
    GbcGen2Dvs dvs;
    bool is_shiny;
    uint8_t pp[GBC_GEN2_MOVE_SLOTS];
    uint8_t pp_ups[GBC_GEN2_MOVE_SLOTS];
    uint8_t happiness; /* friendship, or remaining hatch cycles when is_egg */
    uint8_t pokerus;
    uint16_t caught_data;
    uint8_t level;
    uint8_t status;
    uint16_t current_hp, max_hp;
    uint16_t attack, defense, speed, sp_attack, sp_defense;
    char nickname[GBC_GEN2_NAME_UTF8_BYTES];
    char ot_name[GBC_GEN2_NAME_UTF8_BYTES];
} GbcGen2Pokemon;

typedef struct {
    uint8_t count; /* 0..6 */
    GbcGen2Pokemon members[GBC_GEN2_PARTY_CAPACITY]; /* slots >= count are cleared */
} GbcGen2PartySnapshot;

typedef struct {
    uint8_t species; /* National Dex 1..251 */
    uint8_t held_item;
    uint8_t moves[GBC_GEN2_MOVE_SLOTS];
    GbcGen2Dvs dvs;
    bool is_shiny;
    uint8_t pp[GBC_GEN2_MOVE_SLOTS];
    uint8_t pp_ups[GBC_GEN2_MOVE_SLOTS];
    uint8_t happiness;
    uint8_t level;
    uint8_t status;
    uint16_t current_hp, max_hp;
    uint16_t attack, defense, speed, sp_attack, sp_defense; /* live stats */
    uint8_t type1, type2;
} GbcGen2BattleMon;

/* Stat stages, -6..+6 (raw 1..13, 7 = neutral). */
typedef struct {
    int8_t attack, defense, speed, sp_attack, sp_defense, accuracy, evasion;
} GbcGen2StatStages;

typedef struct {
    bool in_battle;      /* wBattleMode is 1 (wild) or 2 (trainer) */
    uint8_t battle_mode; /* raw wBattleMode */
    /* Everything below is valid only when in_battle is true. */
    uint8_t party_count;
    uint8_t active_party_slot; /* wCurBattleMon, < party_count */
    GbcGen2BattleMon player;
    GbcGen2BattleMon enemy;
    GbcGen2StatStages player_stages;
    GbcGen2StatStages enemy_stages;
} GbcGen2BattleSnapshot;

/* Decodes a Gen 2 (English) text field into NUL-terminated UTF-8, stopping at
 * the 0x50 terminator or after `raw_length` bytes. Unmapped bytes become '?'.
 * Returns the number of bytes written excluding the NUL; output that does not
 * fit is truncated at a glyph boundary. NULL/zero-size output returns 0. */
size_t gbc_gen2_decode_text(const uint8_t* raw, size_t raw_length, char* out, size_t out_size);

/* Decodes and validates one 48-byte party_struct (names are left empty).
 * Rejects species 0 or > 251 and level 0 or > 100; for non-eggs also rejects
 * max HP 0 and current HP > max HP. `is_egg` comes from wPartySpecies. */
bool gbc_gen2_parse_party_struct(const uint8_t* bytes, size_t length, bool is_egg,
                                 GbcGen2Pokemon* out);

/* Decodes and validates one 32-byte battle_struct (non-egg rejections). */
bool gbc_gen2_parse_battle_struct(const uint8_t* bytes, size_t length, GbcGen2BattleMon* out);

bool gbc_gen2_read_party(GbcGen2MemoryReadFn read, void* user, GbcGen2Variant variant,
                         GbcGen2PartySnapshot* out);

/* Returns true with in_battle == false when wBattleMode is 0. Returns false
 * for an unknown wBattleMode, or when a battle is flagged but its state does
 * not validate (e.g. battle mons not loaded yet); callers should retry later. */
bool gbc_gen2_read_battle(GbcGen2MemoryReadFn read, void* user, GbcGen2Variant variant,
                          GbcGen2BattleSnapshot* out);

#ifdef __cplusplus
}
#endif

#endif /* DUALDEX_GBC_GEN2_READER_H */
