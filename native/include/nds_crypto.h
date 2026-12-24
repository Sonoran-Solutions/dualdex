#ifndef DUALDEX_NDS_CRYPTO_H
#define DUALDEX_NDS_CRYPTO_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

/* Clean-room foundation shared by the Nintendo DS Gen 4 and Gen 5 readers:
 * bounds-checked main-RAM access, the Pokemon record cipher, text decoding, and
 * the decoded record / battle types.
 *
 * Written from the public Pokemon data structure documentation and the pret
 * `pokeplatinum` / `pokeheartgold` / `pokediamond` layouts. No GPL code was
 * copied or translated. Provenance: docs/NDS_GEN45_READER_SPEC.md.
 *
 * All NDS integers are LITTLE-endian. Everything here is fail-closed: on any
 * failure the function returns false and clears its whole output. */

/* ---- main RAM access ----------------------------------------------------- */

#define NDS_MAIN_RAM_BASE 0x02000000u
#define NDS_MAIN_RAM_END 0x02400000u /* exclusive: 4 MiB */
#define NDS_MAIN_RAM_SIZE (NDS_MAIN_RAM_END - NDS_MAIN_RAM_BASE)

/* Memory callback. `address` is the ARM9 main-RAM address. Must copy exactly
 * `length` bytes and return true, or return false. The readers only ever pass
 * ranges that satisfy nds_range_valid(). */
typedef bool (*NdsMemoryReadFn)(void* user, uint32_t address, void* out, size_t length);

/* True when [address, address + length) is non-empty and inside main RAM. */
bool nds_range_valid(uint32_t address, size_t length);

/* True for a 4-byte-aligned address inside main RAM. */
bool nds_pointer_valid(uint32_t address);

/* Reads the range twice and succeeds only when both passes agree, so a value
 * that is being rewritten (torn read) is rejected instead of decoded. */
bool nds_read_consistent(NdsMemoryReadFn read, void* user, uint32_t address, void* out,
                         size_t length);

/* Consistent aligned 32-bit read; rejects a misaligned `address`. */
bool nds_read_u32(NdsMemoryReadFn read, void* user, uint32_t address, uint32_t* out);

/* nds_read_u32() whose value must also satisfy nds_pointer_valid(); a NULL
 * pointer is therefore a failure. */
bool nds_read_pointer(NdsMemoryReadFn read, void* user, uint32_t address, uint32_t* out);

uint16_t nds_le16(const uint8_t* p);
uint32_t nds_le32(const uint8_t* p);

/* ---- Pokemon record cipher ----------------------------------------------- */

enum {
    NDS_BOX_RECORD_BYTES = 136,
    NDS_GEN4_PARTY_RECORD_BYTES = 236,
    NDS_GEN5_PARTY_RECORD_BYTES = 220,
    NDS_CORE_OFFSET = 0x08,
    NDS_CORE_BYTES = 128, /* four 32-byte blocks */
    NDS_BLOCK_BYTES = 32,
    NDS_PARTY_CAPACITY = 6,
    NDS_BOX_SLOTS = 30,
    NDS_MOVE_SLOTS = 4,
    NDS_NICKNAME_UNITS = 11, /* raw u16 units including the terminator */
    NDS_OT_NAME_UNITS = 8,
    NDS_NICKNAME_UTF8_BYTES = NDS_NICKNAME_UNITS * 3 + 1,
    NDS_OT_NAME_UTF8_BYTES = NDS_OT_NAME_UNITS * 3 + 1
};

/* XORs each little-endian u16 with the high half of the next LCRNG state
 * (seed = seed * 0x41C64E6D + 0x6073). The cipher is its own inverse. Returns
 * false, leaving `data` untouched, for NULL or an odd length. */
bool nds_crypt_words(uint8_t* data, size_t length, uint32_t seed);

/* 16-bit additive checksum over the 64 plaintext u16 words. */
uint16_t nds_core_checksum(const uint8_t core[NDS_CORE_BYTES]);

/* Decrypts the 0x08..0x87 payload of a stored record, verifies the checksum at
 * 0x06, and writes blocks A, B, C, D in canonical order. */
bool nds_decrypt_core(const uint8_t* record, size_t length, uint8_t out[NDS_CORE_BYTES]);

/* ---- text ---------------------------------------------------------------- */

/* Both decoders read at most `units` u16 values, stop at the 0xFFFF
 * terminator, and always NUL-terminate. Output that does not fit is truncated
 * at a glyph boundary. They return the bytes written excluding the NUL.
 * Unmapped codes and unpaired surrogates become '?'. */
size_t nds_gen4_decode_text(const uint8_t* raw, size_t units, char* out, size_t out_size);
size_t nds_gen5_decode_text(const uint8_t* raw, size_t units, char* out, size_t out_size);

/* ---- decoded records ----------------------------------------------------- */

typedef struct {
    uint8_t hp, attack, defense, speed, sp_attack, sp_defense;
} NdsStatBytes;

typedef struct {
    uint32_t raw;
    uint8_t sleep_turns; /* 0 = awake */
    bool poisoned, burned, frozen, paralyzed, badly_poisoned;
} NdsStatus;

NdsStatus nds_decode_status(uint32_t raw);

typedef enum {
    NDS_GENDER_MALE = 0,
    NDS_GENDER_FEMALE = 1,
    NDS_GENDER_NONE = 2
} NdsGender;

/* A stored (box or party) record. Never holds live battle state. */
typedef struct {
    bool present; /* false = valid empty slot; every other field is then zero */
    uint32_t pid;
    uint16_t ot_id, ot_secret_id;
    bool is_shiny;
    uint16_t species; /* National Dex number; for an Egg, the species inside */
    uint16_t held_item;
    uint32_t experience;
    uint8_t friendship; /* remaining hatch cycles when is_egg */
    uint8_t ability;
    bool hidden_ability; /* Gen 5 only */
    uint8_t nature;      /* 0..24 */
    uint16_t moves[NDS_MOVE_SLOTS];
    uint8_t pp[NDS_MOVE_SLOTS];
    uint8_t pp_ups[NDS_MOVE_SLOTS];
    NdsStatBytes ivs;
    NdsStatBytes evs;
    bool is_egg, is_nicknamed, fateful_encounter;
    uint8_t gender; /* NdsGender */
    uint8_t form;
    uint8_t pokerus;
    char nickname[NDS_NICKNAME_UTF8_BYTES];
    char ot_name[NDS_OT_NAME_UTF8_BYTES];

    /* Party records only; zero for a 136-byte box record. */
    bool has_party_stats;
    NdsStatus status;
    uint8_t level;
    uint16_t current_hp, max_hp;
    uint16_t attack, defense, speed, sp_attack, sp_defense;
} NdsPokemon;

typedef struct {
    uint8_t count; /* 0..6 */
    NdsPokemon members[NDS_PARTY_CAPACITY]; /* slots >= count are cleared */
} NdsPartySnapshot;

typedef struct {
    uint8_t box_index;
    uint8_t occupied; /* number of slots with present == true */
    NdsPokemon slots[NDS_BOX_SLOTS];
} NdsBoxSnapshot;

typedef size_t (*NdsTextDecodeFn)(const uint8_t* raw, size_t units, char* out, size_t out_size);

/* What differs between the two generations' records. Every function taking a
 * format returns false, before touching a record, unless party_record_bytes is
 * one of the two NDS_GEN*_PARTY_RECORD_BYTES sizes and decode_text is set. */
typedef struct {
    size_t party_record_bytes;
    uint16_t species_max, move_max;
    bool has_nature_byte; /* 0x41 nature and 0x42 hidden-ability flag (Gen 5) */
    NdsTextDecodeFn decode_text;
} NdsRecordFormat;

/* Decodes one record. `length` must be 136 (box) or format->party_record_bytes.
 * Returns true with present == false for an empty slot. Rejects a bad checksum,
 * a record the game holds decrypted or has flagged as a Bad Egg, and
 * out-of-range species / move / PP Up / gender / nature / level / HP values. */
bool nds_parse_record(const NdsRecordFormat* format, const uint8_t* bytes, size_t length,
                      NdsPokemon* out);

/* Reads a save-block Party { s32 capacity; s32 count; mons[6] }. The games
 * always initialize that party with capacity 6, so any other capacity is
 * rejected. */
bool nds_read_party(NdsMemoryReadFn read, void* user, const NdsRecordFormat* format,
                    uint32_t party_address, NdsPartySnapshot* out);

/* Reads 30 consecutive 136-byte records. One bad record rejects the box. */
bool nds_read_box(NdsMemoryReadFn read, void* user, const NdsRecordFormat* format,
                  uint32_t box_address, uint8_t box_index, NdsBoxSnapshot* out);

/* ---- live battle state --------------------------------------------------- */

enum { NDS_MAX_BATTLERS = 4, NDS_SIDES = 2, NDS_STAGE_COUNT = 7 };

/* Stat stages, -6..+6 (raw 0..12, 6 = neutral). */
typedef struct {
    int8_t attack, defense, speed, sp_attack, sp_defense, accuracy, evasion;
} NdsStatStages;

/* `raw` is ordered attack, defense, speed, sp. attack, sp. defense, accuracy,
 * evasion. Rejects raw values above 12. */
bool nds_decode_stages(const uint8_t raw[NDS_STAGE_COUNT], NdsStatStages* out);

typedef struct {
    bool present; /* false = no Pokemon in this position */
    uint8_t side; /* 0 = player, 1 = opponent */
    uint8_t party_slot;
    uint16_t species; /* after Transform: the copied species */
    uint8_t form;
    bool is_shiny;
    uint8_t gender; /* NdsGender */
    uint16_t held_item;
    uint16_t ability;
    uint8_t type1, type2;
    uint8_t level;
    uint16_t current_hp, max_hp; /* current_hp == 0 = fainted */
    uint16_t attack, defense, speed, sp_attack, sp_defense; /* before stages */
    uint16_t moves[NDS_MOVE_SLOTS];
    uint8_t pp[NDS_MOVE_SLOTS];
    NdsStatStages stages;
    NdsStatus status;
    uint32_t volatile_raw; /* Gen 4 statusVolatile word; 0 for Gen 5 */
    bool transformed;
    bool illusion; /* Gen 5 only */
    bool substitute;
    uint16_t substitute_hp; /* may exceed max_hp: Baton Pass keeps the user's value */
} NdsBattler;

/* Range checks shared by both generations. */
bool nds_battler_valid(const NdsBattler* battler, uint16_t species_max, uint16_t move_max,
                       uint8_t type_max);

typedef enum {
    NDS_WEATHER_NONE = 0,
    NDS_WEATHER_RAIN,
    NDS_WEATHER_SANDSTORM,
    NDS_WEATHER_SUN,
    NDS_WEATHER_HAIL,
    NDS_WEATHER_FOG /* Gen 4 only */
} NdsWeather;

/* A turn counter is meaningful only while its effect is active. */
typedef struct {
    bool reflect, light_screen, safeguard, mist, stealth_rock;
    uint8_t reflect_turns, light_screen_turns, safeguard_turns, mist_turns;
    uint8_t tailwind_turns;    /* 0 = inactive */
    uint8_t lucky_chant_turns; /* 0 = inactive */
    uint8_t spikes_layers;     /* 0..3 */
    uint8_t toxic_spikes_layers; /* 0..2 */
} NdsSideState;

typedef struct {
    bool in_battle;
    /* Everything below is valid only when in_battle is true. */
    bool is_doubles;
    uint8_t battler_count; /* 2 or 4; odd positions are the opponent */
    NdsBattler battlers[NDS_MAX_BATTLERS];
    NdsWeather weather;
    bool weather_permanent;
    uint32_t weather_turns;   /* 0 when permanent or no weather */
    uint8_t trick_room_turns; /* 0 = inactive */
    uint8_t gravity_turns;    /* 0 = inactive */
    NdsSideState sides[NDS_SIDES]; /* 0 = player, 1 = opponent */
} NdsBattleSnapshot;

/* Requires at least one present battler on each side. */
bool nds_battle_sides_present(const NdsBattleSnapshot* battle);

#ifdef __cplusplus
}
#endif

#endif /* DUALDEX_NDS_CRYPTO_H */
