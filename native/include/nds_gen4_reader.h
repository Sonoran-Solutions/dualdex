#ifndef DUALDEX_NDS_GEN4_READER_H
#define DUALDEX_NDS_GEN4_READER_H

#include "nds_crypto.h"

#ifdef __cplusplus
extern "C" {
#endif

/* Clean-room Gen 4 (Diamond / Pearl / Platinum / HeartGold / SoulSilver, US)
 * main-RAM reader, written from the pret `pokeplatinum`, `pokeheartgold`, and
 * `pokediamond` layouts (symbol names are quoted for traceability).
 *
 * The game allocates everything on Nitro heaps, so no record has a fixed
 * address. Each read walks a pointer chain from a static variable and checks
 * every hop; see docs/NDS_GEN45_READER_SPEC.md. The caller should keep the core
 * paused for one call; a change seen during the call is rejected anyway. */

enum {
    NDS_GEN4_PARTY_RECORD_BYTES = 236,
    NDS_GEN4_BOX_COUNT = 18,
    NDS_GEN4_SPECIES_MAX = 493,
    NDS_GEN4_MOVE_MAX = 467,
    NDS_GEN4_TYPE_MAX = 17, /* includes the unused ??? type (9) */
    NDS_GEN4_BATTLE_MON_BYTES = 0xC0
};

typedef enum {
    NDS_GEN4_DIAMOND_US = 0,
    NDS_GEN4_PEARL_US,
    NDS_GEN4_PLATINUM_US,
    NDS_GEN4_HEARTGOLD_US,
    NDS_GEN4_SOULSILVER_US,
    /* Hacks inherit their base game's layout until a build proves otherwise;
     * copy that layout and override fields for one that moved something. */
    NDS_GEN4_RENEGADE_PLATINUM,
    NDS_GEN4_PLATINUM_KAIZO,
    NDS_GEN4_SACRED_GOLD_STORM_SILVER
} NdsGen4Variant;

/* Everything that can move between builds. Pass a modified copy for a hack. */
typedef struct {
    /* Static variables and rodata (absolute addresses). */
    uint32_t save_data_ptr;    /* sSaveDataPtr */
    uint32_t field_system_ptr; /* sFieldSystem / sFieldSysPtr */
    uint32_t battle_template;  /* gBattleApplicationTemplate / gOverlayTemplate_Battle */

    /* SaveData: the page table maps a page id to its place in the body. */
    uint32_t save_body_offset;
    uint32_t save_body_bytes;
    uint32_t save_page_table_offset;
    uint8_t page_player, page_party, page_field_state, page_boxes;

    uint32_t box_records_offset; /* first BoxPokemon inside the storage page */
    uint32_t box_stride;
    bool has_kanto_badges;

    /* BattleContext. An enlarged move table shifts all of these. */
    uint32_t field_conditions_offset; /* fieldConditionsMask */
    uint32_t selected_slots_offset;   /* selectedPartySlot[4] */
    uint32_t battle_mons_offset;      /* battleMons[4] */
} NdsGen4Layout;

/* Returns NULL for an unknown variant. */
const NdsGen4Layout* nds_gen4_layout(NdsGen4Variant variant);

/* One 136-byte BoxPokemon or 236-byte Pokemon; see nds_parse_record(). */
bool nds_gen4_parse_box_pokemon(const uint8_t* bytes, size_t length, NdsPokemon* out);
bool nds_gen4_parse_party_pokemon(const uint8_t* bytes, size_t length, NdsPokemon* out);

/* The save-block party. The game copies it into the battle and writes it back
 * afterwards, so during a battle it holds pre-battle HP/PP/status; use
 * nds_gen4_read_battle() for live values. */
bool nds_gen4_read_party(NdsMemoryReadFn read, void* user, const NdsGen4Layout* layout,
                         NdsPartySnapshot* out);

bool nds_gen4_read_box(NdsMemoryReadFn read, void* user, const NdsGen4Layout* layout,
                       uint8_t box_index, NdsBoxSnapshot* out);

typedef struct {
    uint16_t trainer_id, trainer_secret_id;
    uint8_t badges_mask;       /* Sinnoh or Johto */
    uint8_t kanto_badges_mask; /* HeartGold / SoulSilver only */
    uint16_t map_id;           /* map header id */
    int32_t x, z;              /* tile coordinates */
} NdsGen4Progress;

bool nds_gen4_read_progress(NdsMemoryReadFn read, void* user, const NdsGen4Layout* layout,
                            NdsGen4Progress* out);

/* Returns true with in_battle == false when the running field sub-application
 * is not the battle, or the battle is in its intro / result phase. Returns
 * false when a running battle does not validate (e.g. battlers not loaded yet;
 * retry later) and for link, Safari and Pal Park battles. */
bool nds_gen4_read_battle(NdsMemoryReadFn read, void* user, const NdsGen4Layout* layout,
                          NdsBattleSnapshot* out);

#ifdef __cplusplus
}
#endif

#endif /* DUALDEX_NDS_GEN4_READER_H */
