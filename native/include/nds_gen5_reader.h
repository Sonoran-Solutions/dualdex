#ifndef DUALDEX_NDS_GEN5_READER_H
#define DUALDEX_NDS_GEN5_READER_H

#include "nds_crypto.h"

#ifdef __cplusplus
extern "C" {
#endif

/* Clean-room Gen 5 (Black / White / Black 2 / White 2, US) main-RAM reader.
 *
 * The built-in layouts are for the US releases only. RAM addresses differ by
 * language, so a European or Japanese release needs a copied layout whose
 * `save_image` has its own evidence.
 *
 * Record fields follow the public Gen V data structure documentation. The games
 * keep an image of the save file at a fixed main-RAM address, so stored state is
 * read at `save_image + documented save offset`. Evidence and gaps are listed in
 * docs/NDS_GEN45_READER_SPEC.md. */

enum {
    NDS_GEN5_BOX_COUNT = 24,
    NDS_GEN5_SPECIES_MAX = 649,
    NDS_GEN5_MOVE_MAX = 559,
    NDS_GEN5_TYPE_MAX = 16
};

typedef enum {
    NDS_GEN5_BLACK_US = 0,
    NDS_GEN5_WHITE_US,
    NDS_GEN5_BLACK2_US,
    NDS_GEN5_WHITE2_US,
    /* Hacks inherit their base game's layout; override a copy if one moved. */
    NDS_GEN5_BLAZE_BLACK2_REDUX,
    NDS_GEN5_VOLT_WHITE2_REDUX
} NdsGen5Variant;

/* Raw battle mode values accepted from NdsGen5BattleLayout.mode. */
typedef enum {
    NDS_GEN5_MODE_SINGLE = 0,
    NDS_GEN5_MODE_DOUBLE = 1,
    NDS_GEN5_MODE_TRIPLE = 2,  /* rejected */
    NDS_GEN5_MODE_ROTATION = 3 /* rejected */
} NdsGen5BattleMode;

/* Describes where live battle values are. NO STOCK LAYOUT IS SHIPPED: the only
 * known public descriptions of this state are GPL-licensed, so `available` is
 * false for every variant and nds_gen5_read_battle() fails closed. An
 * integrator with independent evidence for an exact build fills in a copy.
 *
 * Unless noted, a member is a byte offset. Widths are fixed by the comments;
 * all values are little-endian. */
typedef struct {
    bool available;
    uint32_t context_ptr;   /* absolute address of a u32 context pointer; NULL = no battle */
    uint32_t context_bytes; /* every offset below must stay inside this size */

    /* From the context. */
    uint32_t mode;             /* u8 NdsGen5BattleMode */
    uint32_t weather;          /* u8: 0 none, 1 sun, 2 rain, 3 hail, 4 sandstorm */
    uint32_t weather_turns;    /* u8: 0xFF = permanent */
    uint32_t trick_room_turns; /* u8 */
    uint32_t gravity_turns;    /* u8 */
    uint32_t sides;            /* side records: player, opponent */
    uint32_t side_stride;
    uint32_t battlers; /* battler records: player, opponent, player, opponent */
    uint32_t battler_stride;

    /* From a side record; each is a u8 turn or layer count. */
    uint32_t side_reflect, side_light_screen, side_safeguard, side_mist, side_tailwind;
    uint32_t side_lucky_chant, side_spikes, side_toxic_spikes, side_stealth_rock;

    /* From a battler record. */
    uint32_t mon_species;       /* u16, 0 = empty position */
    uint32_t mon_held_item;     /* u16 */
    uint32_t mon_ability;       /* u16 */
    uint32_t mon_current_hp;    /* u16 */
    uint32_t mon_max_hp;        /* u16 */
    uint32_t mon_stats;         /* u16[5]: Atk, Def, Spe, SpA, SpD */
    uint32_t mon_moves;         /* u16[4] */
    uint32_t mon_pp;            /* u8[4] */
    uint32_t mon_stages;        /* u8[7]: Atk, Def, Spe, SpA, SpD, Acc, Eva; 6 = neutral */
    uint32_t mon_types;         /* u8[2] */
    uint32_t mon_level;         /* u8 */
    uint32_t mon_form;          /* u8 */
    uint32_t mon_gender;        /* u8 NdsGender */
    uint32_t mon_party_slot;    /* u8 */
    uint32_t mon_status;        /* u32, party-record status encoding */
    uint32_t mon_transformed;   /* u8 boolean */
    uint32_t mon_illusion;      /* u8 boolean */
    uint32_t mon_substitute_hp; /* u16, 0 = no Substitute */
} NdsGen5BattleLayout;

/* Everything that can move between builds. Pass a modified copy for a hack. */
typedef struct {
    uint32_t save_image;    /* absolute address of save offset 0 */
    uint32_t party_offset;  /* save offset of the Party struct */
    uint32_t boxes_offset;  /* save offset of box 1, slot 1 */
    uint32_t box_stride;
    uint32_t badges_offset; /* save offset of the u8 badge mask */
    uint32_t map_id_ptr;    /* absolute address of a u16 zone id; 0 = unknown (all stock) */
    NdsGen5BattleLayout battle;
} NdsGen5Layout;

/* Returns NULL for an unknown variant. */
const NdsGen5Layout* nds_gen5_layout(NdsGen5Variant variant);

/* One 136-byte box or 220-byte party record; see nds_parse_record(). */
bool nds_gen5_parse_box_pokemon(const uint8_t* bytes, size_t length, NdsPokemon* out);
bool nds_gen5_parse_party_pokemon(const uint8_t* bytes, size_t length, NdsPokemon* out);

bool nds_gen5_read_party(NdsMemoryReadFn read, void* user, const NdsGen5Layout* layout,
                         NdsPartySnapshot* out);

/* An all-zero box cannot be told from cleared RAM, so this also requires a valid
 * party (possibly empty) in the same save image. */
bool nds_gen5_read_box(NdsMemoryReadFn read, void* user, const NdsGen5Layout* layout,
                       uint8_t box_index, NdsBoxSnapshot* out);

typedef struct {
    uint8_t badges_mask;
    bool map_id_known; /* false when the layout has no map_id_ptr */
    uint16_t map_id;
} NdsGen5Progress;

/* The badge byte has no checksum of its own, so this first requires a valid
 * party in the same save image as proof that a game is loaded. */
bool nds_gen5_read_progress(NdsMemoryReadFn read, void* user, const NdsGen5Layout* layout,
                            NdsGen5Progress* out);

/* Returns false unless layout->battle.available. Otherwise returns true with
 * in_battle == false when the context pointer is NULL, and false for Triple and
 * Rotation battles or any state that does not validate. */
bool nds_gen5_read_battle(NdsMemoryReadFn read, void* user, const NdsGen5Layout* layout,
                          NdsBattleSnapshot* out);

#ifdef __cplusplus
}
#endif

#endif /* DUALDEX_NDS_GEN5_READER_H */
