#ifndef DUALDEX_POKEMON_READER_H
#define DUALDEX_POKEMON_READER_H

#include "pokemon_structs.h"
#include <stddef.h>
#include <stdint.h>
#include <stdbool.h>

#ifdef __cplusplus
extern "C" {
#endif

/**
 * Supported Game Identifiers
 */
typedef enum {
    GAME_UNKNOWN = 0,
    GAME_EMERALD,
    GAME_FIRERED,
    GAME_LEAFGREEN,
    GAME_RUBY,
    GAME_SAPPHIRE,
    GAME_GHOST_GREY,     // Custom FireRed binary hack
    GAME_RADICAL_RED,    // CFRU FireRed hack
    GAME_HEART_AND_SOUL, // pokeemerald-expansion Heart & Soul 2.0
    GAME_UNBOUND,        // CFRU FireRed hack (Pokemon Unbound)
    GAME_ROWE_2_1_9_1 = 10, // pokeemerald-expansion R.O.W.E. v2.1.9.1 Experimental (76-byte packed player party)
    // Pre-allocated Wave 2 ROM hack slots (fail closed until gamedata/gen3/<hack>.json lands)
    GAME_EMERALD_LEGACY = 11,
    GAME_EMERALD_KAIZO = 12,
    GAME_EMERALD_IMPERIUM = 13,
    GAME_EMERALD_SEAGLASS = 14,
    GAME_POKEMON_LAZARUS = 15,
    GAME_GS_CHRONICLES = 16,
    GAME_POKEMON_ODYSSEY = 17
} GbaGameId;

/**
 * Policy for discovering the active player party in EWRAM.
 */
typedef enum {
    PARTY_DISCOVERY_HEURISTIC = 0,            // Legacy/hack discovery: static candidate -> cached candidate -> pattern scan
    PARTY_DISCOVERY_AUTHORITATIVE_STATIC = 1  // Exact symbol evidence: authoritative count bounds and validates static party; fail-closed, no scan
} PartyDiscoveryPolicy;

/**
 * How the battle globals are turned into a lifecycle verdict.
 *
 * CFRU_CAPTURED trusts only the exact gBattleTypeFlags values this build declares
 * (`battle_type_flags_*`), binds every battler to its party record by PID/OTID, and takes enemy
 * occupancy from mapped battlers because the enemy count byte stays zero for the whole battle
 * (docs/CFRU_LIVE_BATTLE_EVIDENCE.md, docs/UNBOUND_BATTLE_TRAINER_EVIDENCE.md).
 */
typedef enum {
    BATTLE_STATE_ENGINE_FLAGS = 0,
    BATTLE_STATE_CFRU_CAPTURED = 1
} BattleStateModel;

/**
 * Which struct BattlePokemon / field-state ABI the live battler snapshot decodes. NONE keeps the
 * snapshot unavailable; a build opts in only with captured evidence.
 */
typedef enum {
    LIVE_BATTLER_FAMILY_NONE = 0,
    LIVE_BATTLER_FAMILY_VANILLA_GEN3 = 1,
    LIVE_BATTLER_FAMILY_EXPANSION = 2,
    LIVE_BATTLER_FAMILY_ROWE = 3,
    LIVE_BATTLER_FAMILY_CFRU = 4,          // with the gNewBS / terrain / Battle Circus extension
    LIVE_BATTLER_FAMILY_CFRU_NO_EXT = 5    // CFRU BattlePokemon without that extension (Odyssey)
} LiveBattlerFamily;

/** One bag pocket: ItemSlot array offset inside SaveBlock1 and its slot count. */
typedef struct {
    uint16_t offset;
    uint8_t capacity;
} BagPocketLayout;

/** Pokedex bitfields and the three-part National Dex unlock check. */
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
    uint32_t dex_bytes;              // 0 = this build declares no Pokedex layout
    int      max_dex_entries;
} PokedexLayout;

/**
 * Trainer card, bag and Pokedex members of SaveBlock1/SaveBlock2, generated from the profile's
 * `saveData` section. `money`, `flags` and the pockets are SaveBlock1-relative; the encryption key
 * is SaveBlock2-relative. A pocket table with zero capacities means the bag is undeclared.
 */
typedef struct {
    uint16_t key_offset;
    uint16_t money_offset;
    uint16_t flags_offset;
    uint16_t first_badge_flag;
    BagPocketLayout pockets[BAG_POCKET_COUNT];
    PokedexLayout pokedex;
} SaveDataLayout;

/**
 * Battle lifecycle as reported by the game's own battle state, deliberately finer-grained than
 * "in battle / not in battle" because the transition windows are exactly where a reader that
 * guesses will show a stale opponent.
 *
 *   INACTIVE      the engine does not own a battle; no battle-derived value may be presented.
 *   INITIALIZING  the engine has taken over but the battler set is not yet authoritative.
 *   ACTIVE        gBattlersCount is a supported value (2 or 4) and battle state may be read.
 *   ENDING        an outcome has been recorded; the battle is finishing. Treated as not-active
 *                 for presentation so teardown can never surface the previous opponent.
 *   UNKNOWN       the layout cannot answer (no symbol declaration, unreadable memory, or a
 *                 self-inconsistent snapshot). Never treated as either in or out of battle.
 */
typedef enum {
    BATTLE_LIFECYCLE_UNKNOWN = 0,
    BATTLE_LIFECYCLE_INACTIVE = 1,
    BATTLE_LIFECYCLE_INITIALIZING = 2,
    BATTLE_LIFECYCLE_ACTIVE = 3,
    BATTLE_LIFECYCLE_ENDING = 4
} BattleLifecycleState;

/**
 * Battle shape, derived only from exact compiled battle globals. MULTI_OR_PARTNER covers every
 * battle the single-opponent history cannot describe (multi battles, in-game partners, two
 * opponents); it is reported as unsupported rather than reduced to one enemy.
 */
typedef enum {
    BATTLE_KIND_NONE = 0,
    BATTLE_KIND_WILD_SINGLE = 1,
    BATTLE_KIND_TRAINER_SINGLE = 2,
    BATTLE_KIND_DOUBLES = 3,
    BATTLE_KIND_MULTI_OR_PARTNER = 4,
    BATTLE_KIND_UNKNOWN = 5
} BattleKind;

/**
 * Whether an opponent can be named for the battle currently being fought.
 *
 *   NONE_ACTIVE     no battle is active (or it is initializing/ending); the enemy side is empty.
 *   SLOT            exactly one opponent battler is present and its party slot is authoritative.
 *   AMBIGUOUS       more than one opponent battler is present. A single-opponent surface must
 *                   not pick one, so no slot is reported.
 *   UNKNOWN         the battle is active but the authoritative state cannot be read.
 */
typedef enum {
    ACTIVE_ENEMY_UNKNOWN = 0,      // the authoritative state could not be read
    ACTIVE_ENEMY_NONE_ACTIVE = 1,  // the authoritative state says there is no active opponent
    ACTIVE_ENEMY_SLOT = 2,         // exactly one opponent, with an authoritative party slot
    ACTIVE_ENEMY_AMBIGUOUS = 3     // more than one opponent; no single enemy may be named
} ActiveEnemyState;

/** Maximum number of battlers the upstream battle engine can have (MAX_BATTLERS_COUNT). */
#define DUALDEX_MAX_BATTLERS 4

/**
 * A point-in-time, self-consistent snapshot of the exact compiled battle globals.
 *
 * Every field is reported as read, including the ones a caller does not need, because the
 * lifecycle decision is a consistency judgement over the whole set rather than over one word.
 */
typedef struct {
    BattleLifecycleState lifecycle;
    BattleKind           kind;
    bool     in_battle_flag_readable;  // gMain.inBattle was readable through a verified region
    bool     in_battle_flag;           // its decoded value
    bool     counters_readable;        // gBattlersCount / gBattleTypeFlags / gBattleOutcome read
    uint8_t  battlers_count;           // gBattlersCount
    uint32_t battle_type_flags;        // gBattleTypeFlags
    uint8_t  battle_outcome;           // gBattleOutcome
    bool     party_indexes_readable;   // gBattlerPartyIndexes read for 0..battlers_count-1
    bool     positions_readable;       // gBattlerPositions read for 0..battlers_count-1
    bool     absent_flags_readable;    // gAbsentBattlerFlags read
    uint8_t  absent_battler_flags;     // gAbsentBattlerFlags
    int16_t  party_index[DUALDEX_MAX_BATTLERS];   // gBattlerPartyIndexes[], -1 when unavailable
    uint8_t  position[DUALDEX_MAX_BATTLERS];      // gBattlerPositions[], 0xFF when unavailable
} BattleStateRaw;

/**
 * Authoritative resolution of the opponent for the frame.
 *
 * The only way this can produce a slot is:
 *     opponent battler -> gBattlerPositions[battler] side bit -> gBattlerPartyIndexes[battler]
 *     -> a slot inside the authoritative enemy count
 * with the battler itself known present, alive and carrying a plausible live species word.
 * There is no species comparison, no HP comparison, no "first living enemy" and no slot-0
 * default anywhere on that path.
 */
typedef struct {
    ActiveEnemyState state;
    int8_t  battler_index;    // opponent battler the slot came from, -1 when unknown
    int8_t  party_slot;       // enemy party slot, -1 when unknown/ambiguous/none
    uint8_t opponent_battlers; // number of active opponent battlers observed
    bool    fainted;          // the resolved opponent is at 0 HP (a forced-switch window)
} ActiveEnemyInfo;

/**
 * Game memory offset configuration.
 *
 * Unit discipline, stated once and never mixed implicitly:
 *   - every `*_offset` field is relative to the start of the EWRAM buffer
 *     (absolute GBA address 0x02000000) unless its name says otherwise;
 *   - `save_block1_ptr_gba_address` is an ABSOLUTE GBA address, because the active SaveBlock1
 *     pointer lives in IWRAM (0x03000000...) while SaveBlock1 itself lives in EWRAM;
 *   - `save_block1_*_offset` are offsets relative to the resolved SaveBlock1 base;
 *   - `save_block1_aslr_range` / `save_block1_size` are byte counts.
 *
 * A zero value means "this layout does not declare the field", which is how a
 * GAME_UNKNOWN or an unsupported hack fails closed instead of inheriting another game's
 * addresses.
 */
typedef struct {
    GbaGameId game_id;
    const char* game_name;
    uint32_t player_party_offset;      // EWRAM-relative
    uint32_t player_party_count_offset;// EWRAM-relative
    uint32_t enemy_party_offset;       // EWRAM-relative (gEnemyParty)
    uint32_t enemy_party_count_offset; // EWRAM-relative (gEnemyPartyCount; never derived from
                                       // enemy_party_offset, which is a separate symbol)
    uint32_t player_party_gba_address;       // absolute GBA address (e.g. IWRAM for Ruby/Sapphire), 0 = use player_party_offset
    uint32_t player_party_count_gba_address; // absolute GBA address for player party count, 0 = use player_party_count_offset
    uint32_t enemy_party_gba_address;        // absolute GBA address (e.g. IWRAM for Ruby/Sapphire), 0 = use enemy_party_offset
    uint32_t enemy_party_count_gba_address;  // absolute GBA address for enemy party count, 0 = use enemy_party_count_offset
    uint32_t battle_mons_offset;       // EWRAM-relative for gBattleMons
    uint32_t battle_mons_size;         // sizeof(struct BattlePokemon)
    uint32_t battle_mons_hp_offset;    // offset of hp within struct BattlePokemon
    uint32_t battle_mons_stat_stages_offset; // offset of statStages within struct BattlePokemon

    // Live BattlePokemon observation (Heart & Soul 2.0.5 only; every other layout leaves all
    // seven zero so an unsupported game fails closed instead of reinterpreting a vanilla
    // BattlePokemon through the H&S structure). The values must equal the generated ABI table
    // in native/src/hns_battle_pokemon_layout_gen.h; the reader cross-checks them at runtime.
    uint32_t battle_mons_ability_offset;     // offset of `ability` within struct BattlePokemon
    uint32_t battle_mons_ability_size;       // compiled byte width of `ability`
    uint32_t battle_mons_types_offset;       // offset of `types` within struct BattlePokemon
    uint32_t battle_mons_type_count;         // element count of `types`
    uint32_t battle_mons_type_width;         // compiled byte width of one `types` element
    uint32_t battle_mons_item_offset;        // offset of `item` within struct BattlePokemon
    uint32_t battle_mons_item_size;          // compiled byte width of `item`
    uint32_t battle_mons_attack_offset;      // offset of attack within struct BattlePokemon
    uint32_t battle_mons_attack_size;        // compiled byte width of attack
    uint32_t battle_mons_defense_offset;     // offset of defense within struct BattlePokemon
    uint32_t battle_mons_defense_size;       // compiled byte width of defense
    uint32_t battle_mons_speed_offset;       // offset of speed within struct BattlePokemon
    uint32_t battle_mons_speed_size;         // compiled byte width of speed
    uint32_t battle_mons_spattack_offset;    // offset of spAttack within struct BattlePokemon
    uint32_t battle_mons_spattack_size;      // compiled byte width of spAttack
    uint32_t battle_mons_spdefense_offset;   // offset of spDefense within struct BattlePokemon
    uint32_t battle_mons_spdefense_size;     // compiled byte width of spDefense
    // Gap C4e live-state fields (Heart & Soul 2.0.5 only). Every other layout leaves them zero,
    // and the reader requires them to equal the generated live-battle ABI table, so a vanilla
    // BattlePokemon is never reinterpreted through this structure.
    uint32_t battle_mons_max_hp_offset;      // offset of maxHP within struct BattlePokemon
    uint32_t battle_mons_status_offset;      // offset of status1 within struct BattlePokemon
    uint32_t battle_mons_personality_offset; // offset of personality within struct BattlePokemon
    uint32_t battle_mons_personality_size;
    uint32_t battle_mons_volatiles_offset;   // offset of `volatiles` within struct BattlePokemon
    uint32_t battle_mons_volatile_electrified_bit;       // 0-based bit within volatiles
    uint32_t battle_mons_volatile_glaive_rush_bit;       // 0-based bit within volatiles
    uint32_t battle_mons_volatile_minimize_bit;          // 0-based bit within volatiles
    uint32_t battle_mons_volatile_semi_invulnerable_bit; // 0-based bit within volatiles
    uint32_t battle_mons_volatile_semi_invulnerable_width;
    uint32_t battle_mons_volatile_charge_timer_bit;      // 0-based bit within volatiles
    uint32_t battle_mons_volatile_charge_timer_width;    // bit width of the charge-timer field
    uint32_t battle_mons_volatile_tar_shot_bit;          // 0-based bit within volatiles
    // Gap C4e correction (review round 4): persistent volatiles the pinned ordinary-damage
    // path reads. `foresight` / `miracleEye` bypass Ghost / Dark type immunities;
    // `root` / `smackDown` ground the holder while `telekinesis` / `magnetRise` unground it;
    // `gastroAcid` makes GetBattlerAbility() return ABILITY_NONE; `roostActive` makes
    // GetBattlerTypes() drop the Flying type. Every other layout leaves these zero.
    uint32_t battle_mons_volatile_foresight_bit;         // 0-based bit within volatiles
    uint32_t battle_mons_volatile_miracle_eye_bit;       // 0-based bit within volatiles
    uint32_t battle_mons_volatile_root_bit;              // 0-based bit within volatiles
    uint32_t battle_mons_volatile_smack_down_bit;        // 0-based bit within volatiles
    uint32_t battle_mons_volatile_telekinesis_bit;       // 0-based bit within volatiles
    uint32_t battle_mons_volatile_magnet_rise_bit;       // 0-based bit within volatiles
    uint32_t battle_mons_volatile_gastro_acid_bit;       // 0-based bit within volatiles
    uint32_t battle_mons_volatile_roost_active_bit;      // 0-based bit within volatiles
    // `substitute` redirects the computed damage and `endured` caps it at HP-1
    // (pinned GetAdjustedDamage); both are read on the ordinary path.
    uint32_t battle_mons_volatile_substitute_bit;        // 0-based bit within volatiles
    uint32_t battle_mons_volatile_endured_bit;           // 0-based bit within volatiles
    uint32_t battle_mons_volatile_slow_start_timer_bit;
    uint32_t battle_mons_volatile_slow_start_timer_width;
    uint32_t battle_mons_volatile_flash_fire_boosted_bit;
    uint32_t battle_mons_volatile_transformed_bit;
    uint32_t battle_mons_volatile_booster_energy_activated_bit;
    uint32_t battle_mons_volatile_paradox_boosted_stat_bit;
    uint32_t battle_mons_volatile_paradox_boosted_stat_width;
    uint32_t battle_mons_volatile_vessel_of_ruin_bit;
    uint32_t battle_mons_volatile_sword_of_ruin_bit;
    uint32_t battle_mons_volatile_tablets_of_ruin_bit;
    uint32_t battle_mons_volatile_beads_of_ruin_bit;
    uint32_t battle_mons_volatile_embargo_bit;
    uint32_t battle_mons_volatile_metronome_item_counter_bit;
    uint32_t battle_mons_volatile_metronome_item_counter_width;
    uint32_t battle_mons_volatile_transformed_mon_species_bit;
    uint32_t battle_mons_volatile_transformed_mon_species_width;
    uint32_t save_block1_flags_offset;       // struct-relative offset of SaveBlock1.flags
    uint32_t save_block1_badges_offset;      // struct-relative offset of SaveBlock1 badge byte (flags[272])

    uint32_t battler_party_indexes_offset;   // EWRAM-relative gBattlerPartyIndexes, 0 = unavailable
    uint32_t battlers_count_offset;          // EWRAM-relative gBattlersCount, 0 = unavailable
    uint32_t battle_type_flags_offset;       // EWRAM-relative gBattleTypeFlags, 0 = unavailable
    uint32_t battle_outcome_offset;          // EWRAM-relative gBattleOutcome, 0 = unavailable
    uint32_t battler_positions_offset;       // EWRAM-relative gBattlerPositions, 0 = unavailable
    uint32_t absent_battler_flags_offset;    // EWRAM-relative gAbsentBattlerFlags, 0 = unavailable
    // Gap C4e battle-global live state. `gFieldStatuses` is a battle-global word (Ion Deluge is
    // one bit); `gBattleStruct` is a pointer to the heap-allocated battle struct, read afresh on
    // every observation. 0 means "this layout does not declare the symbol" and the corresponding
    // class is then reported unobserved rather than guessed.
    uint32_t field_statuses_offset;          // EWRAM-relative gFieldStatuses, 0 = unavailable
    uint32_t field_status_ion_deluge_mask;   // pinned STATUS_FIELD_ION_DELUGE bit
    // Gap C4e correction: the live Ready path must not read an unobserved weather word or
    // defender-side status word as "neutral". `gBattleWeather` is the battle-global u16 weather
    // flags word; `gSideStatuses[NUM_BATTLE_SIDES]` holds the per-side status words (Reflect /
    // Light Screen). Both are EWRAM globals (like gFieldStatuses), 0 means "this layout does not
    // declare the symbol" and the corresponding class is reported unobserved rather than guessed.
    uint32_t battle_weather_offset;          // EWRAM-relative gBattleWeather, 0 = unavailable
    uint32_t side_statuses_offset;           // EWRAM-relative gSideStatuses[], 0 = unavailable
    uint32_t side_statuses_stride;           // bytes per side in gSideStatuses[]
    uint32_t side_status_reflect_mask;       // pinned SIDE_STATUS_REFLECT bit
    uint32_t side_status_light_screen_mask;  // pinned SIDE_STATUS_LIGHTSCREEN bit
    uint32_t statuses3_offset;               // EWRAM-relative gStatuses3[4] (u32[4]), 0 = unavailable
    uint32_t statuses4_offset;               // EWRAM-relative gStatuses4[4] (u32[4]), 0 = unavailable
    uint32_t terrain_type_offset;            // EWRAM-relative CFRU gTerrainType (u8), 0 = unavailable
    uint32_t battle_circus_flags_offset;     // EWRAM-relative CFRU gBattleCircusFlags (u32), 0 = unavailable
    uint32_t new_bs_ptr_offset;              // EWRAM-relative CFRU gNewBS pointer (u32), 0 = unavailable
    uint32_t battle_struct_ptr_offset;       // EWRAM-relative gBattleStruct pointer, 0 = unavailable
    uint32_t battle_struct_gimmick_offset;   // struct BattleStruct-relative gimmick offset
    uint32_t battle_struct_event_state_offset; // struct BattleStruct-relative eventState offset
    uint32_t event_state_switch_in_bit;      // bit offset of EventStates.switchIn
    uint32_t event_state_switch_in_width;    // bit width of EventStates.switchIn
    uint32_t battle_struct_battler_state_offset; // struct BattleStruct-relative battlerState offset
    uint32_t battler_state_size;             // sizeof(struct BattlerState)
    uint32_t battler_state_switch_in_bit;    // bit offset of BattlerState.switchIn
    uint32_t battler_state_is_first_turn_bit;
    uint32_t battler_state_is_first_turn_width;
    uint32_t battle_gimmick_usable_offset;
    uint32_t battle_gimmick_player_select_offset;
    uint32_t battle_struct_supreme_overlord_counter_offset;
    uint32_t supreme_overlord_counter_stride;
    uint32_t supreme_overlord_counter_count;
    uint32_t battle_gimmick_dynamax_value;
    uint32_t battle_action_use_move_value;
    uint32_t battle_action_exec_script_value;
    uint32_t battle_current_move_gba_address;
    uint32_t run_turn_actions_func_ptr;
    uint32_t battle_main_cb1_func_ptr;
    uint32_t battle_main_cb1_offset;
    uint32_t battle_turn_action_number_gba_address;
    uint32_t battle_actions_by_turn_order_gba_address;
    uint32_t battle_battler_by_turn_order_gba_address;
    uint32_t battle_current_action_func_id_gba_address;
    uint32_t battle_battler_attacker_gba_address;
    uint32_t battle_battlers_count_gba_address;
    uint32_t max_battlers_count;             // compiled MAX_BATTLERS_COUNT
    uint32_t switch_in_events_count;         // compiled SWITCH_IN_EVENTS_COUNT sentinel
    // Wider Group B settlement gate. The switch-in event fields above reset only after
    // replacement data is installed, so a pending proof also requires H&S's battle-main
    // callback to be at the stable action-selection function. Both are exact H&S 2.0.5
    // release-ROM symbols; 0 disables the phase proof for other layouts.
    uint32_t battle_main_func_gba_address;    // IWRAM address of gBattleMainFunc
    uint32_t action_selection_func_ptr;       // Thumb pointer to HandleTurnActionSelectionState
    uint32_t battler_controller_funcs_gba_address; // GBA address of gBattlerControllerFuncs[4]
    uint32_t action_selection_cursor_gba_address;  // GBA address of gActionSelectionCursor[4]
    uint32_t move_selection_cursor_gba_address;    // GBA address of gMoveSelectionCursor[4]
    uint32_t handle_input_choose_action_func_ptr;  // Thumb pointer to HandleInputChooseAction
    uint32_t handle_input_choose_move_func_ptr;    // Thumb pointer to HandleInputChooseMove
    uint32_t handle_input_choose_target_func_ptr;  // Thumb pointer to HandleInputChooseTarget (0 if undeclared)
    uint32_t controller_wait_for_string_func_ptr;  // Thumb pointer to Controller_WaitForString (0 if undeclared)
    uint32_t battle_ui_rev1_rom_shift;             // shift of battle-UI ROM callbacks in an admitted rev 1 (0 = none)
    uint32_t battle_gimmick_active_offset;   // struct BattleGimmickData-relative activeGimmick
    uint32_t battle_gimmick_side_stride;     // activeGimmick bytes per side (PARTY_SIZE)
    uint32_t battle_gimmick_party_count;     // PARTY_SIZE
    uint32_t battle_gimmick_count;           // GIMMICKS_COUNT domain bound

    // Belch party-state authority: gBattleStruct->partyState[side][partySlot].ateBerry.
    // Offsets and widths are compiled from the pinned source (hns_live_battle_layout_gen.h).
    // A zero offset disables the read; the observation then stays unread, never false.
    uint32_t battle_struct_party_state_offset; // struct BattleStruct-relative partyState offset
    uint32_t party_state_entry_size;         // sizeof(struct PartyState)
    uint32_t party_state_side_stride;        // bytes per side in partyState[]
    uint32_t party_state_side_count;         // NUM_BATTLE_SIDES
    uint32_t party_state_party_count;        // PARTY_SIZE
    uint32_t party_state_ate_berry_bit;      // bit index of PartyState.ateBerry from struct start

    // Battle lifecycle gate. `gMain.inBattle` is the upstream flag the battle engine itself sets
    // on entering a battle and clears when returning to the overworld, so it distinguishes
    // "the engine owns the frame" from "an old gBattleMons species word is still lying around".
    // Both fields are ABSOLUTE GBA addresses because `struct Main gMain` lives in IWRAM
    // (0x03000000...) while the battle globals live in EWRAM; 0 means "this layout does not
    // declare the symbol" and every lifecycle decision then degrades to UNKNOWN rather than
    // guessing.
    uint32_t main_struct_gba_address;        // absolute GBA address of `gMain`, 0 = unavailable
    uint32_t main_in_battle_byte_offset;     // byte containing the `inBattle` bit
    uint8_t  main_in_battle_bit;             // bit index of `inBattle` inside that byte (zero-based)

    // SaveBlock1 resolution. When `save_block1_ptr_gba_address` is non-zero the active base is
    // read from that absolute GBA address (IWRAM) on every call; a zero value selects the legacy
    // "derive from the party offset" behaviour used by the vanilla games (never CFRU).
    uint32_t save_block1_ptr_gba_address;    // absolute GBA address, 0 = legacy derivation
    uint32_t save_block1_base_gba_address;   // absolute GBA address of the ASLR storage block
    uint32_t save_block1_aslr_range;         // aligned window in bytes; 4 = exact base, 0 = undeclared
    uint32_t save_block1_size;               // sizeof(struct SaveBlock1)
    uint32_t save_block1_pos_offset;         // struct-relative offset of SaveBlock1.pos
    uint32_t save_block1_location_offset;    // struct-relative offset of SaveBlock1.location
    uint32_t save_block1_escape_warp_offset; // struct-relative offset of SaveBlock1.escapeWarp
    uint8_t  location_max_map_group;        // inclusive bound; 0 preserves the vanilla bound of 35

    // SaveBlock3 resolution (Heart & Soul 2.0.5 ChallengeSettings). Both fields are absolute
    // GBA addresses; a zero value means "this layout does not declare SaveBlock3" and the
    // challenge-settings reader fails closed. Unlike SaveBlock1, SaveBlock3 never moves:
    // SetSaveBlocksPointers() re-bases only gSaveBlock2Ptr/gSaveBlock1Ptr/gPokemonStoragePtr,
    // and gSaveBlock3Ptr is statically initialised to &gSaveblock3. The pointer is still read
    // from IWRAM on every call and required to equal the compiled base, so a stale pointer,
    // a different binary, or an unreadable IWRAM byte can never authorize a read.
    uint32_t save_block3_ptr_gba_address;    // absolute GBA address of `gSaveBlock3Ptr`, 0 = unavailable
    uint32_t save_block3_base_gba_address;   // absolute GBA address of the compiled `gSaveblock3`

    // SaveBlock2 and the trainer/bag/Pokedex members. `save_data` is never inherited: a NULL
    // pointer keeps those readers closed even when the build inherits SaveBlock1.
    uint32_t save_block2_ptr_gba_address;    // absolute GBA address of `gSaveBlock2Ptr`, 0 = unavailable
    uint32_t save_block2_size;               // sizeof(struct SaveBlock2)
    const SaveDataLayout* save_data;         // NULL = trainer card, bag and Pokedex unavailable

    // Exact-build PC storage. Either a dynamic IWRAM pointer + ASLR window
    // (`pokemon_storage_ptr_gba_address != 0 && pokemon_storage_aslr_range >= 4`) or a static
    // EWRAM base (`pokemon_storage_ptr_gba_address == 0 && pokemon_storage_base_gba_address != 0 &&
    // pokemon_storage_aslr_range == 0`) must be declared; otherwise PC box reads fail closed.
    // Note on static-base games (Ruby/Sapphire): before a save is loaded (or on a fresh boot),
    // EWRAM at gPokemonStorage is zero-initialized (currentBox == 0, empty slots) until the
    // save loader populates it; callers rely on save-load gating/slot validation.
    uint32_t pokemon_storage_ptr_gba_address;  // gPokemonStoragePtr in IWRAM (0 = static EWRAM base)
    uint32_t pokemon_storage_base_gba_address; // compiled gPokemonStorage in EWRAM
    uint32_t pokemon_storage_aslr_range;       // 4-byte aligned window, including offset zero
    uint32_t pokemon_storage_size;             // sizeof(struct PokemonStorage), without ASLR padding
    uint32_t pc_box_current_offset;            // offset of the current box byte
    uint32_t pc_box_mons_offset;               // offset of boxes[0][0]
    uint8_t  pc_box_count;
    uint8_t  pc_box_slots;
    uint8_t  pc_box_mon_stride;
    uint32_t pc_box_species_info_gba_address;  // ROM gSpeciesInfo (rev 0)
    uint32_t pc_box_species_dex_gba_address;   // ROM sSpeciesToNationalPokedexNum (rev 0)
    uint32_t pc_box_rev1_rom_shift;            // shift of both ROM tables in an admitted rev 1
    uint8_t  pc_box_segment1_start_box;        // first box index in EWRAM segment 1 (0 = contiguous)
    uint32_t pc_box_segment1_gba_address;      // absolute EWRAM base of segment 1
    uint8_t  pc_box_segment2_start_box;        // first box index in EWRAM segment 2 (0 = unused)
    uint32_t pc_box_segment2_gba_address;      // absolute EWRAM base of segment 2
    uint8_t  pc_box_segment3_start_box;        // first box index in EWRAM segment 3 (0 = unused)
    uint32_t pc_box_segment3_gba_address;      // absolute EWRAM base of segment 3

    PokemonStorageLayout storage_layout;     // which BoxPokemon bit layout to parse
    PartyDiscoveryPolicy player_party_policy;// Discovery policy: authoritative static vs heuristic

    // Build quirks (profile `quirks` section, never inherited). Zero is always the conservative
    // answer: no captured mode, no live battler snapshot.
    BattleStateModel battle_state_model;
    uint32_t battle_type_flags_wild_single;    // exact captured gBattleTypeFlags, 0 = not captured
    uint32_t battle_type_flags_trainer_single; // exact captured gBattleTypeFlags, 0 = not captured
    uint32_t battle_type_flags_two_opponents;  // exact captured gBattleTypeFlags, 0 = not captured
    bool     battle_outcome_is_diagnostic;     // gBattleOutcome does not mark teardown on this build
    LiveBattlerFamily live_battler_family;
    bool     live_battler_wild_single;         // wild singles have capture evidence
    bool     live_battler_trainer_single;      // trainer singles have capture evidence
    uint32_t new_bs_ability_override_offset;   // *gNewBS-relative per-battler ability override
    uint32_t new_bs_gem_used_offset;           // *gNewBS-relative byte holding the consumed-gem bit
    uint32_t new_bs_gem_used_mask;             // the consumed-gem bit in that byte
    uint32_t new_bs_dynamax_timer_offset;      // *gNewBS-relative per-battler Dynamax timer
    uint32_t save_block1_player_party_offset;  // SaveBlock1.playerParty, used only when no SaveBlock1
                                               // base is declared; 0 = the Emerald offset (0x238)

    bool     has_evs;                  // False for Ghost Grey
    bool     has_ivs;                  // False for Ghost Grey
} GameMemoryConfig;

/**
 * Bounds-checked reader for an absolute emulated GBA address.
 *
 * Implementations must return false rather than perform an unchecked access, so a reader built
 * on top of this can never be handed memory outside a verified region.
 */
typedef bool (*DualDexGbaReadFn)(void* user, uint32_t gba_address, uint8_t* out, size_t length);

/**
 * Get nature name string from index (0 - 24).
 */
const char* pokemon_get_nature_name(uint8_t nature_index);

/**
 * Decrypt and parse a single 100-byte GBA Pokémon structure using the vanilla Gen 3 layout.
 *
 * @param raw_bytes Pointer to 100 bytes of Pokémon data (or 80 for PC box)
 * @param is_party_mon True if full 100 bytes (party), false if 80 bytes (box)
 * @param out_pokemon Pointer to ParsedPokemon destination struct
 * @return True if parsing succeeded and checksum is valid
 */
bool pokemon_parse_single(const uint8_t* raw_bytes, bool is_party_mon, ParsedPokemon* out_pokemon);

/**
 * Decrypt and parse a single 100-byte GBA Pokémon structure with an explicit storage layout.
 *
 * The vanilla entry point above is exactly this function with PKMN_STORAGE_VANILLA_GEN3, so
 * FireRed/Emerald require a matching decrypted checksum. The expansion layout changes how the ability slot,
 * the mint nature and the shiny verdict are derived; species/move/item/IV extraction is shared
 * because H&S 2.0.5 uses the same widened fields DualDex already reads. Only CFRU accepts
 * plaintext records and a zero-checksum fixed GAEM record; its IDs are full halfwords and its
 * ability slot and shiny verdict are reported as unknown.
 */
bool pokemon_parse_single_layout(
    const uint8_t* raw_bytes,
    bool is_party_mon,
    PokemonStorageLayout storage_layout,
    ParsedPokemon* out_pokemon
);

/**
 * Detect game version from a 16-byte ROM header title string (at ROM offset 0xA0).
 */
GbaGameId pokemon_detect_game(const char* rom_title_16);

/**
 * Reset cached party memory offsets (e.g. on ROM load or core reset).
 */
void pokemon_reader_reset(void);

/**
 * Get memory configuration for a detected game.
 *
 * @return The configuration for a supported game, or NULL when the game is unknown/unsupported.
 *
 * Fail-closed contract: there is no FireRed (or any other) fallback. A caller that receives NULL
 * must not parse memory; every reader in this header also rejects an unusable configuration on its
 * own, so an unknown ROM can never be interpreted through an arbitrary supported layout.
 */
const GameMemoryConfig* pokemon_get_game_config(GbaGameId game_id);

#define DUALDEX_PC_BOX_MAX_SLOTS 30

typedef enum {
    PC_BOX_UNSUPPORTED = 0,
    PC_BOX_UNREADABLE = 1,
    PC_BOX_AVAILABLE = 2
} PcBoxAvailability;

typedef struct {
    ParsedPokemon mon;
    uint16_t national_dex; // 0 if unknown
    int8_t ability_id;    // -1 if unknown, 0 if the selected ability is None
    int8_t growth_rate;   // -1 if unknown
} PcBoxRawSlot;

typedef struct {
    uint8_t box_index;
    uint8_t box_count;
    uint8_t current_box;
    uint8_t slot_count;
    PcBoxRawSlot slots[DUALDEX_PC_BOX_MAX_SLOTS];
} PcBoxRawSnapshot;

/**
 * Read exactly one box through the supplied read-only address map. A negative index of -1
 * selects the game's current box. Callers must hold the core lock and verify the loaded ROM.
 * A successful snapshot preserves physical slot indices. Empty and invalid records have species 0.
 * Box records carry no party level/stats; optional ROM lookups supply dex, ability and growth rate.
 * On failure, the output is cleared.
 */
PcBoxAvailability pokemon_read_pc_box_gba(
    DualDexGbaReadFn read, void* user, GbaGameId game_id, int box_index, PcBoxRawSnapshot* out
);

/** Maximum byte width of Pokédex seen/caught bitfields (160 bytes = 1280 bits). */
#define DUALDEX_POKEDEX_MAX_BYTES 160

/**
 * Point-in-time, anti-cheat-verified Pokédex seen/caught snapshot.
 *
 * Bit `(dexNum - 1)` in `seen_bits` / `caught_bits` corresponds to National Dex #`dexNum`
 * (`1 .. max_dex_entries`). When `valid == 0`, all fields are zeroed and callers must treat
 * live Pokédex state as unavailable rather than empty.
 */
typedef struct {
    int valid;                                    // 1 = read verified, 0 = unavailable / failed closed
    int max_dex_entries;                          // e.g. 386 for vanilla Gen III, up to 1280 for Expansion
    int national_dex_unlocked;                    // 0 or 1
    uint8_t seen_bits[DUALDEX_POKEDEX_MAX_BYTES]; // bit (dexNum - 1)
    uint8_t caught_bits[DUALDEX_POKEDEX_MAX_BYTES];
    int seen_count;
    int caught_count;
} PokedexSnapshot;

/**
 * Read the live Pokédex seen/caught bitfields and National Dex unlock flag through the
 * bounds-checked absolute-address reader.
 *
 * Fail-closed contract:
 *   - `*out` is zeroed on entry and remains zeroed (`valid == 0`) on every failure;
 *   - only layouts with proven SaveBlock1/SaveBlock2 Pokédex offsets (currently vanilla FireRed
 *     and vanilla Emerald) are read; all other profiles return 0 without touching memory;
 *   - `gSaveBlock1Ptr` and `gSaveBlock2Ptr` must resolve to 4-byte-aligned EWRAM addresses
 *     whose required SaveBlock spans stay inside EWRAM;
 *   - SaveBlock2 `seen` must match BOTH SaveBlock1 anti-cheat copies (`seen1` and `seen2`);
 *   - `caught` must be a subset of `seen` (`(owned[i] & ~seen[i]) == 0` for all bytes).
 *
 * @return 1 when `out->valid == 1`, 0 otherwise.
 */
int pokemon_read_pokedex_gba(
    DualDexGbaReadFn read,
    void* user,
    const GameMemoryConfig* cfg,
    PokedexSnapshot* out
);

/**
 * Read the trainer card from verified vanilla FireRed or Emerald RAM.
 * Both save blocks must fit entirely in EWRAM and in the supplied buffer.
 * A non-NULL output is cleared on failure.
 */
bool pokemon_read_trainer_card(
    const uint8_t* ewram, size_t ewram_size,
    const uint8_t* iwram, size_t iwram_size,
    int game_id, TrainerCardData* out
);

/**
 * Read the bag from the same verified save layouts as the trainer card.
 * Each pocket contains its occupied slots in save order. A non-NULL output
 * is cleared on failure.
 */
bool pokemon_read_bag(
    const uint8_t* ewram, size_t ewram_size,
    const uint8_t* iwram, size_t iwram_size,
    int game_id, BagData* out
);

/**
 * Parse the active player party from a 256 KB EWRAM buffer.
 *
 * Fails closed: returns 0 with a zeroed snapshot when @p config is NULL or describes
 * GAME_UNKNOWN.
 *
 * When @p config->player_party_policy is PARTY_DISCOVERY_AUTHORITATIVE_STATIC, the reader
 * treats player_party_count_offset as an authoritative bounds check. If the count is 0,
 * it returns 0 immediately and clears any cached offset without scanning EWRAM. If the
 * count is 1..6, exactly those slots are parsed at player_party_offset; any invalid slot
 * fails closed (all-or-nothing, no scan). A count > 6 fails closed.
 *
 * When @p config->player_party_policy is PARTY_DISCOVERY_HEURISTIC, the configured-offset path,
 * the cached-offset path, and the blind EWRAM scan are used as fallbacks for layouts lacking
 * exact symbol authority.
 *
 * This entry point has no absolute-address reader, so a layout that gates its battle state
 * through an IWRAM symbol (Heart & Soul 2.0.5 `gMain.inBattle`) reports no active battler from
 * it. Use pokemon_read_player_party_gba() for those layouts.
 *
 * @param ewram Pointer to the 256 KB EWRAM memory block (base 0x02000000)
 * @param ewram_size Size of EWRAM buffer (typically 262144 bytes)
 * @param config Game configuration defining memory offsets
 * @param out_snapshot Pointer to PartySnapshot destination struct
 * @return Number of valid Pokémon parsed into the snapshot (0 when empty or the layout is unusable)
 */
uint8_t pokemon_read_player_party(
    const uint8_t* ewram,
    size_t ewram_size,
    const GameMemoryConfig* config,
    PartySnapshot* out_snapshot
);

/**
 * Player party plus authoritative battle state, using a bounds-checked absolute-address reader.
 *
 * Identical to pokemon_read_player_party() except that the battle lifecycle and the active
 * battler -> party slot mapping are resolved from the exact compiled battle globals. When
 * @p read is NULL, or the configuration does not declare the battle symbols, the party is still
 * parsed but no active battler is reported: the snapshot's `active_battler_slot` stays -1 and
 * `active_battler_known` stays false rather than defaulting to slot 0.
 *
 * @param read Bounds-checked absolute GBA address reader, or NULL when unavailable.
 * @param user Opaque pointer forwarded to @p read.
 */
uint8_t pokemon_read_player_party_gba(
    DualDexGbaReadFn read,
    void* user,
    const uint8_t* ewram,
    size_t ewram_size,
    const GameMemoryConfig* config,
    PartySnapshot* out_snapshot
);

/**
 * Dedicated R.O.W.E. v2.1.9.1 Experimental packed 76-byte player-only party reader.
 *
 * Performs the five-read coherence check (count -> 456 bytes -> count -> 456 bytes -> count)
 * through rowe_raw_read_player_party() over the bounded GBA reader (or bounded EWRAM buffer
 * when @p read is NULL). Never scans EWRAM and never touches enemy, battle, or location state.
 *
 * Returns:
 *   0..6 on a coherent read (0 = valid empty party, 1..6 = occupied party count)
 *   -1   on any invalid configuration, count > 6, out-of-bounds/short read, coherence mismatch,
 *        or partially initialized occupied slot (species == 0); out_snapshot is cleared.
 */
int pokemon_read_rowe_player_party_gba(
    DualDexGbaReadFn read,
    void* user,
    const uint8_t* ewram,
    size_t ewram_size,
    const GameMemoryConfig* config,
    PartySnapshot* out_snapshot
);

/**
 * Parse enemy/opponent party from EWRAM during a battle.
 *
 * Fails closed: returns 0 with a zeroed snapshot when @p config is NULL or describes GAME_UNKNOWN.
 *
 * When @p config declares `enemy_party_count_offset`, that symbol is authoritative:
 *   count == 0    -> empty snapshot, nothing scanned;
 *   count 1..6    -> exactly those slots at enemy_party_offset;
 *   count > 6     -> fail closed (no scan, no truncation);
 *   any corrupt claimed slot -> fail closed.
 * The player-party blind-scan fallback is never used for a layout with an authoritative count.
 *
 * @param ewram Pointer to EWRAM
 * @param ewram_size Size of EWRAM
 * @param config Game configuration
 * @param out_snapshot Destination struct
 * @return Number of valid enemy Pokémon parsed (0 when the layout is unusable)
 */
uint8_t pokemon_read_enemy_party(
    const uint8_t* ewram,
    size_t ewram_size,
    const GameMemoryConfig* config,
    PartySnapshot* out_snapshot
);

/**
 * Enemy party plus authoritative active-opponent resolution, using an absolute-address reader.
 *
 * This is the battle-lifecycle-aware form of pokemon_read_enemy_party():
 *   - the enemy party is only populated while a battle is ACTIVE, bounded by the authoritative
 *     gEnemyPartyCount;
 *   - `out_snapshot->active_battler_slot` is set only from
 *     gBattlerPositions -> side, then gBattlerPartyIndexes, then the authoritative enemy count;
 *   - in a battle with two active opponent battlers nothing is chosen and
 *     `out_snapshot->active_enemy_ambiguous` is set instead;
 *   - during encounter transitions (opponent fainted, replacement not yet resolvable) the slot
 *     stays unknown rather than retaining the previous opponent.
 *
 * @param read Bounds-checked absolute GBA address reader, or NULL when unavailable.
 * @param user Opaque pointer forwarded to @p read.
 */
uint8_t pokemon_read_enemy_party_gba(
    DualDexGbaReadFn read,
    void* user,
    const uint8_t* ewram,
    size_t ewram_size,
    const GameMemoryConfig* config,
    PartySnapshot* out_snapshot
);

/**
 * Classify the battle lifecycle from exact compiled battle state.
 *
 * Uses, in order of authority: `gMain.inBattle` (the engine's own flag), `gBattlersCount`,
 * `gBattlerPositions`, `gBattlerPartyIndexes`, `gAbsentBattlerFlags`, `gBattleTypeFlags` and
 * `gBattleOutcome`. A snapshot that is not self-consistent (an unreadable region, a battler
 * count outside {2,4}, a party index outside the authoritative party bounds, or a side bit that
 * contradicts the declared battler count) degrades to UNKNOWN instead of being interpreted.
 *
 * Returns BATTLE_LIFECYCLE_UNKNOWN when @p read or @p state is NULL or the configuration does
 * not declare the symbols.
 */
BattleLifecycleState pokemon_read_battle_lifecycle(
    DualDexGbaReadFn read,
    void* user,
    const uint8_t* ewram,
    size_t ewram_size,
    const GameMemoryConfig* config,
    BattleStateRaw* out_state
);

/**
 * Resolve the active opponent through authoritative battler state.
 *
 * `out_info->party_slot` is only ever set from `gBattlerPartyIndexes[opponent battler]` where the
 * opponent battler is identified by `gBattlerPositions`' side bit and the resulting slot is
 * inside the authoritative enemy party count. Species/HP coincidence, first-living-enemy and
 * slot-0 fallbacks are deliberately absent.
 *
 * The returned state preserves the difference between "the authoritative state says there is no
 * opponent" and "the authoritative state could not be read":
 *
 *   BATTLE_LIFECYCLE_INACTIVE      -> ACTIVE_ENEMY_NONE_ACTIVE
 *   BATTLE_LIFECYCLE_INITIALIZING  -> ACTIVE_ENEMY_NONE_ACTIVE
 *   BATTLE_LIFECYCLE_ENDING        -> ACTIVE_ENEMY_NONE_ACTIVE
 *   BATTLE_LIFECYCLE_UNKNOWN       -> ACTIVE_ENEMY_UNKNOWN
 *   BATTLE_LIFECYCLE_ACTIVE        -> ACTIVE_ENEMY_SLOT, or ACTIVE_ENEMY_AMBIGUOUS when two
 *                                     opponent battlers are present, or ACTIVE_ENEMY_UNKNOWN
 *                                     when the battle is real but the enemy party is unreadable
 *
 * ACTIVE_ENEMY_UNKNOWN is what an unreadable `gMain.inBattle` gate produces: the reader cannot
 * tell "no battle" from "a battle it cannot see", so it must not claim either. UNKNOWN carries no
 * slot, so it stays fail-closed.
 */
ActiveEnemyState pokemon_resolve_active_enemy(
    DualDexGbaReadFn read,
    void* user,
    const uint8_t* ewram,
    size_t ewram_size,
    const GameMemoryConfig* config,
    PartySnapshot* out_enemy_snapshot,
    ActiveEnemyInfo* out_info
);

/**
 * True when a battle is active and exactly one opponent battler is present, so the caller may
 * present an opponent. Never true for doubles, partner or multi battles.
 */
bool pokemon_battle_is_single_opponent(
    DualDexGbaReadFn read,
    void* user,
    const uint8_t* ewram,
    size_t ewram_size,
    const GameMemoryConfig* config
);

/**
 * Dynamically scan the entire 256 KB EWRAM for the active party.
 * Essential for pokeemerald-expansion (Heart & Soul) and ROM hacks
 * where gPlayerParty is placed at non-standard memory addresses.
 *
 * Layout-independent, but NOT a trust decision: only call this for a game whose layout was
 * verified (i.e. from pokemon_read_player_party, which rejects unknown games first).
 */
uint8_t pokemon_scan_ewram_for_party(
    const uint8_t* ewram,
    size_t ewram_size,
    PartySnapshot* out_snapshot
);

typedef struct {
    int16_t map_group;
    int16_t map_num;
    int8_t  warp_id;
    int16_t x;
    int16_t y;
    int16_t local_x;
    int16_t local_y;
    int16_t escape_map_group;
    int16_t escape_map_num;
    bool    is_indoors;
    bool    is_valid;
} PlayerLocationRaw;

/**
 * Status of a challenge-settings snapshot.
 *
 *   UNAVAILABLE       the read never happened: the configuration does not declare SaveBlock3,
 *                     the pointer is unreadable/invalid, or the bytes are unreadable. No field
 *                     carries a value and no default may be substituted.
 *   OBSERVED          every field was decoded from live memory and is inside the pinned
 *                     source's value domain.
 *   OBSERVED_INVALID  the bytes were read, but at least one multi-bit field holds a value the
 *                     pinned source never assigns (e.g. LevelCap == 3). Each such field is
 *                     flagged; observed fields are still reported, nothing is coerced.
 */
typedef enum {
    CHALLENGE_SETTINGS_UNAVAILABLE = 0,
    CHALLENGE_SETTINGS_OBSERVED = 1,
    CHALLENGE_SETTINGS_OBSERVED_INVALID = 2
} ChallengeSettingsStatus;

/**
 * One decoded field. `observed` is the provenance flag: a source field being 0 is a legitimate
 * observed value and must never be confused with "unknown" (observed == false). For multi-bit
 * fields `invalid` marks a value outside the pinned source's domain; `raw` always holds the
 * decoded bits when observed. 1-bit fields can never be invalid (any bit is in domain).
 */
typedef struct {
    bool    observed;
    bool    invalid;
    uint8_t raw;
} ChallengeSettingField;

/**
 * A point-in-time snapshot of SaveBlock3.challengeSettings for the exact H&S 2.0.5 build.
 *
 * `status` is the authoritative verdict for the whole struct; the individual fields preserve
 * provenance so a consumer can distinguish "observed off" from "not read" without consulting
 * source defaults, which are never used as runtime observations.
 */
typedef struct {
    ChallengeSettingsStatus status;
    ChallengeSettingField option_style;               // 0 = per-move split, 1 = type-decided
    ChallengeSettingField tx_mode_fairy_types;
    ChallengeSettingField tx_random_type;
    ChallengeSettingField tx_random_type_effectiveness;
    ChallengeSettingField tx_random_abilities;
    ChallengeSettingField tx_random_moves;
    ChallengeSettingField tx_challenges_no_evs;
    ChallengeSettingField tx_challenges_base_stat_equalizer;
    ChallengeSettingField tx_challenges_mirror;
    ChallengeSettingField tx_challenges_mirror_thief; // source: tx_Challenges_Mirror_Thief
    ChallengeSettingField tx_challenges_trainer_scaling_ivs;
    ChallengeSettingField tx_challenges_trainer_scaling_evs;
    ChallengeSettingField tx_challenges_max_party_ivs;
    ChallengeSettingField tx_mode_sturdy;
    ChallengeSettingField tx_challenges_level_cap;
    ChallengeSettingField tx_challenges_exp_multiplier;
    ChallengeSettingField tx_mode_legendary_abilities;
} ChallengeSettingsSnapshot;

/**
 * Read the active player position and map coordinates from SaveBlock1 in EWRAM.
 *
 * Fails closed: returns false when @p config is NULL or describes GAME_UNKNOWN, and never falls
 * back to a cached party offset or a FireRed-style SaveBlock1 base for an unknown game.
 *
 * This entry point has no IWRAM access, so for a layout that resolves SaveBlock1 through an
 * IWRAM pointer (Heart & Soul 2.0.5 or Unbound) it always fails closed. Use
 * pokemon_read_player_location_gba() with a region-checked reader for those layouts.
 */
bool pokemon_read_player_location(
    const uint8_t* ewram,
    size_t ewram_size,
    const GameMemoryConfig* config,
    PlayerLocationRaw* out_location
);

/**
 * Read the active player position and map coordinates using a bounds-checked absolute-address
 * reader.
 *
 * When @p config declares `save_block1_ptr_gba_address`, the active SaveBlock1 base is read from
 * that absolute GBA address on every call (Heart & Soul 2.0.5 randomizes it inside
 * `gSaveblock1` by an aligned offset in a 128-byte window), validated to fall inside the
 * expected EWRAM window, and then used for the location fields. Nothing is scanned or guessed:
 * an out-of-range, misaligned, truncated or unmapped pointer fails closed.
 *
 * CFRU configs without a declared pointer fail closed. For other configs without a pointer,
 * behaviour is identical to
 * pokemon_read_player_location() and @p read is unused.
 *
 * @param read Bounds-checked absolute GBA address reader, or NULL when unavailable.
 * @param user Opaque pointer forwarded to @p read.
 */
bool pokemon_read_player_location_gba(
    DualDexGbaReadFn read,
    void* user,
    const uint8_t* ewram,
    size_t ewram_size,
    const GameMemoryConfig* config,
    PlayerLocationRaw* out_location
);

/**
 * Read the pinned H&S 2.0.5 SaveBlock3.challengeSettings through the bounds-checked
 * absolute-address reader, and decode it into a typed snapshot.
 *
 * This is a MEMORY-READ / OBSERVABILITY API only: it changes no emulator memory and enables no
 * calculator capability.
 *
 * Fail-closed contract. The snapshot is OBSERVED only when, in order:
 *   1. @p config declares SaveBlock3 (both `save_block3_*` addresses non-zero; every other
 *      game's layout zeroes them, so a wrong profile can never authorize the read);
 *   2. `gSaveBlock3Ptr` (IWRAM) is readable through @p read;
 *   3. the pointer equals the compiled `gSaveblock3` address exactly (SaveBlock3 never moves;
 *      a stale pointer, another binary's pointer, or an out-of-EWRAM value fails closed);
 *   4. the whole 32-byte struct is readable through @p read.
 * Any failure returns false with a zeroed, UNAVAILABLE snapshot. Nothing is ever scanned,
 * guessed, cached, or substituted with a source default.
 *
 * Decoding uses the generated layout table
 * (`native/src/hns_challenge_settings_layout_gen.h`), which is compiled evidence from the pinned
 * upstream source. A multi-bit field whose value the pinned source never assigns (its
 * `valid_values` mask rejects it) is flagged invalid and the snapshot status is
 * CHALLENGE_SETTINGS_OBSERVED_INVALID; 1-bit fields are always in domain. optionStyle is a
 * 1-bit source field (0 = per-move split, 1 = type decides physical/special), so it has no
 * out-of-domain encoding; its source enum meaning is preserved in the raw value.
 *
 * @return true only when the snapshot status is OBSERVED or OBSERVED_INVALID.
 */
bool pokemon_read_challenge_settings_gba(
    DualDexGbaReadFn read,
    void* user,
    const uint8_t* ewram,
    size_t ewram_size,
    const GameMemoryConfig* config,
    ChallengeSettingsSnapshot* out_snapshot
);

/**
 * Read battle stat stages for a battler (0 = player, 1 = opponent).
 * Returns true if in battle and stat stages read successfully into out_stages (7 signed ints: atk, def, spe, spa, spd, acc, eva).
 * Values are stages in range -6..+6.
 * Returns false for a NULL or GAME_UNKNOWN configuration.
 * Unbound also returns false: this EWRAM-only API cannot read its gMain.inBattle gate.
 */
bool pokemon_read_battle_stat_stages(
    const uint8_t* ewram,
    size_t ewram_size,
    const GameMemoryConfig* config,
    uint8_t battler_index,
    int8_t out_stages[7]
);

/**
 * Read Atk..Evasion stages (-6..+6), using the IWRAM lifecycle gate for Unbound and R.O.W.E.
 * Both require an active battle, an in-range battler with valid species, and
 * all seven raw stages in 0..12; failure leaves out_stages untouched.
 * Other games delegate to pokemon_read_battle_stat_stages() unchanged.
 */
bool pokemon_read_battle_stat_stages_gba(
    DualDexGbaReadFn read,
    void* user,
    const uint8_t* ewram,
    size_t ewram_size,
    const GameMemoryConfig* config,
    uint8_t battler_index,
    int8_t out_stages[7]
);

/**
 * Which active battler a live observation is requested for.
 *
 * The resolution of the concrete battler index is never the caller's job: the reader reuses the
 * same authoritative machinery the HP/stat-stage surfaces use.
 */
typedef enum {
    BATTLER_ROLE_PLAYER   = 0,  // the active player-side battler
    BATTLER_ROLE_INDEX_0 = 2,
    BATTLER_ROLE_INDEX_1 = 3,
    BATTLER_ROLE_INDEX_2 = 4,
    BATTLER_ROLE_INDEX_3 = 5,
    BATTLER_ROLE_OPPONENT = 1   // the single active opponent battler
} BattlerRole;

/**
 * Status of a live battler runtime observation.
 *
 *   UNAVAILABLE       no observation exists: the layout does not declare the live fields, the
 *                     lifecycle is not authoritatively ACTIVE, the battler could not be resolved,
 *                     the resolved battler is fainted (a pre-replacement transition window), or
 *                     the required BattlePokemon bytes were unreadable. No field carries a value
 *                     and nothing is retained from a previous observation.
 *   AMBIGUOUS         the battle is active but more than one battler is present on the requested
 *                     side (player or opponent doubles/partner), so a single-battler surface must
 *                     not name one. Nothing is observed.
 *   OBSERVED          every field was decoded from live `gBattleMons` state.
 *   OBSERVED_INVALID  the bytes were read, but at least one observed value is outside the pinned
 *                     source's domain. Values are reported verbatim and flagged, never coerced.
 */
typedef enum {
    BATTLER_RUNTIME_STATE_UNAVAILABLE = 0,
    BATTLER_RUNTIME_STATE_AMBIGUOUS = 1,
    BATTLER_RUNTIME_STATE_OBSERVED = 2,
    BATTLER_RUNTIME_STATE_OBSERVED_INVALID = 3
} BattlerRuntimeStateStatus;

/**
 * The effective ability, current type state and current held-item identity of one authoritative
 * active battler, read directly from the running battle engine's `gBattleMons[battler]`
 * (Heart & Soul 2.0.5).
 *
 * This is LIVE COMBAT STATE, not a declaration:
 *   - `ability_id` is the engine's CURRENT identity for the battler. It is not the party's
 *     stored ability slot, not the species' declared slot ability, and not derived from any
 *     challenge setting. Naming an observed ID against the pinned ability catalogue happens
 *     above this layer; the catalogue is never used to produce the ID.
 *   - `types` are the engine's current type words, exposed verbatim (TYPE_NONE 0 stays 0,
 *     duplicates are preserved). They are not the species' static typings.
 *   - `item_id` is the engine's CURRENT held-item identity for the battler, read from
 *     `gBattleMons[battler].item`. It is NOT the party structure's stored item: the battle
 *     engine rewrites this word when an item is consumed, knocked off, swapped, stolen or
 *     flung, so it is the only authoritative answer to "what is this battler holding now".
 *     ITEM_NONE (0) is an authoritative "no item", never an unknown.
 */
typedef struct {
    BattlerRuntimeStateStatus status;
    int8_t   battler_index;        // the gBattleMons entry that was read, -1 when not observed
    int8_t   party_slot;           // authoritative gBattlerPartyIndexes slot, -1 when unknown
    bool     party_slot_known;     // true only when the slot came from authoritative state
    bool     species_observed;     // current gBattleMons species word was decoded from live memory
    uint16_t species_id;           // current battle form, never inferred from stored party species
    bool     ability_observed;     // the ability word was decoded from live memory
    bool     ability_invalid;      // outside the pinned enum Ability domain (still reported raw)
    uint16_t ability_id;           // the engine's current effective ability identity
    bool     types_observed;       // the type words were decoded from live memory
    uint8_t  type_count;           // number of observed type slots (0 when not observed)
    uint8_t  types[3];             // current type values, verbatim
    bool     types_invalid;        // at least one value outside the pinned enum Type domain
    bool     item_observed;        // the item word was decoded from live memory
    bool     item_invalid;         // outside the pinned ITEMS_COUNT domain (still reported raw)
    uint16_t item_id;              // the engine's current held-item identity (ITEM_NONE = 0)
    bool     stats_observed;       // the raw battle stat words were decoded from live memory
    uint16_t raw_attack;           // engine's current attack word
    uint16_t raw_defense;          // engine's current defense word
    uint16_t raw_speed;            // engine's current speed word
    uint16_t raw_sp_attack;        // engine's current spAttack word
    uint16_t raw_sp_defense;       // engine's current spDefense word
    bool     stages_observed;      // statStages was decoded from live memory
    bool     stages_invalid;       // any stage byte was outside the valid 0..12 range (out-of-domain)
    int8_t   stat_stages[8];       // stat stages decoded as offset from neutral (-6..+6): [0]=HP, [1]=Atk, [2]=Def, [3]=Spe, [4]=SpA, [5]=SpD, [6]=Acc, [7]=Eva
    bool     badges_observed;      // SaveBlock1 badge byte was decoded
    bool     badge_boost_atk;      // Badge 1 (Atk) active for this battler in this battle
    bool     badge_boost_def;      // Badge 6 (Def) active for this battler in this battle
    bool     badge_boost_spe;      // Badge 3 (Spe) active for this battler in this battle
    bool     badge_boost_spa;      // Badge 7 (SpA) active for this battler in this battle
    bool     badge_boost_spd;      // Badge 7 (SpD) active for this battler in this battle
    uint8_t  raw_badges_byte;      // verbatim flags[0x10C] byte (SaveBlock1+0x1A98, Attack badge bit 7)
    uint8_t  absent_battler_flags;  // gAbsentBattlerFlags (0 when not readable)
    bool     absent_flags_readable; // true when gAbsentBattlerFlags was actually read; false for both 'none absent' and 'unreadable'
    uint8_t  battlers_count;        // gBattlersCount (0 when not readable)
    bool     battlers_count_readable; // true when gBattlersCount was actually read

    // Gap C4e live damage operands.
    bool     hp_observed;          // hp and max_hp were decoded from live memory
    uint16_t hp;                   // engine's current HP (gBattleMons[battler].hp)
    uint16_t max_hp;               // engine's current max HP (gBattleMons[battler].maxHP)
    bool     status_observed;      // status1 was decoded from live memory
    uint32_t status1;              // engine's current status word (0 = no status)
    bool     personality_observed;
    uint32_t personality;
    bool     volatiles_observed;   // the damage-relevant volatile bits were decoded
    bool     volatile_electrified; // VOLATILE_ELECTRIFIED (Electrify: forces the move Electric)
    bool     volatile_glaive_rush; // VOLATILE_GLAIVE_RUSH (defender takes x2 from any incoming move)
    bool     volatile_minimize;    // VOLATILE_MINIMIZE (only relevant to flagged moves; recorded)
    uint8_t  volatile_semi_invulnerable; // enum SemiInvulnerableState (only relevant to flagged moves)
    uint8_t  volatile_charge_timer; // VOLATILE_CHARGE_TIMER raw value (0 = not charging)
    bool     volatile_tar_shot;     // VOLATILE_TAR_SHOT (defender takes x2 from Fire moves)
    // Gap C4e correction (review round 4): persistent volatiles read by the pinned damage
    // path on ordinary EFFECT_HIT moves. All are decoded from the same generated volatile
    // window, so [volatiles_observed] gates them all; an observed `false` is authoritative.
    bool     volatile_foresight;    // VOLATILE_FORESIGHT (Normal/Fighting bypasses Ghost immunity)
    bool     volatile_miracle_eye;  // VOLATILE_MIRACLE_EYE (Psychic bypasses Dark immunity)
    bool     volatile_root;         // VOLATILE_ROOT (Ingrain grounds the holder)
    bool     volatile_smack_down;   // VOLATILE_SMACK_DOWN (grounds the holder)
    bool     volatile_telekinesis;  // VOLATILE_TELEKINESIS (ungrounds the holder)
    bool     volatile_magnet_rise;  // VOLATILE_MAGNET_RISE (ungrounds the holder)
    bool     volatile_gastro_acid;  // VOLATILE_GASTRO_ACID (suppresses the effective ability)
    bool     volatile_roost_active; // VOLATILE_ROOST_ACTIVE (GetBattlerTypes drops Flying)
    bool     volatile_substitute;   // VOLATILE_SUBSTITUTE (GetAdjustedDamage redirects the hit)
    bool     volatile_endured;      // VOLATILE_ENDURED (GetAdjustedDamage caps damage at HP-1)
    uint8_t  volatile_slow_start_timer;
    bool     volatile_flash_fire_boosted;
    bool     volatile_transformed;
    bool     volatile_booster_energy_activated;
    uint8_t  volatile_paradox_boosted_stat;
    bool     volatile_vessel_of_ruin;
    bool     volatile_sword_of_ruin;
    bool     volatile_tablets_of_ruin;
    bool     volatile_beads_of_ruin;
    bool     volatile_neutralizing_gas;
    bool     heal_block_observed;
    bool     volatile_heal_block;
    bool     volatile_embargo;
    uint8_t  volatile_metronome_item_counter;
    uint16_t volatile_transformed_mon_species;
    bool     gimmick_observed;     // gBattleStruct->gimmick.activeGimmick was decoded
    uint8_t  active_gimmick;       // enum Gimmick for this battler's party slot
    bool     field_statuses_readable; // gFieldStatuses was actually read
    uint32_t field_statuses;       // battle-global status word (Ion Deluge and terrain bits)

    // Gap C4e correction: live field conditions the ordinary Ready path depends on.
    bool     weather_readable;     // gBattleWeather was actually read (0 is an observed clear)
    uint16_t battle_weather;       // engine's current weather flags word (0 = clear)
    bool     side_statuses_readable; // the observed battler's gSideStatuses[side] was read
    uint32_t side_statuses;        // engine's current status word for the observed battler's side
    bool     switch_in_phase_observed; // event state, active switchIn flags, and battle callback read
    bool     switch_in_events_settled; // event complete, flags clear, and stable action selection active
    bool     first_turn_observed;
    uint8_t  is_first_turn;
    bool     supreme_overlord_counter_observed;
    uint8_t  supreme_overlord_counter;
    bool     selected_gimmick_observed;
    uint8_t  selected_gimmick; // enum Gimmick: NONE when playerSelect is false
    // PartyState.ateBerry for the battler's authoritative party slot. `ate_berry_observed` is
    // false when the bit was not read (missing pointer, invalid mapping, short read); an observed
    // false is `ate_berry_observed == true && ate_berry == false`, never a default.
    bool     ate_berry_observed;
    bool     ate_berry;
    bool     autotomize_count_observed;
    uint8_t  volatile_autotomize_count;
    // Live move-power operands (Wave 6). Every group has its own observed flag and is published
    // only when the read succeeded AND the value is inside the domain the pinned source can
    // produce, so an unread or corrupt word is never a zero counter, zero PP or zero friendship.
    bool     friendship_observed;
    uint8_t  friendship;               // gBattleMons[battler].friendship
    bool     moves_observed;           // moves[] and pp[] were read together
    uint16_t moves[4];                 // gBattleMons[battler].moves (MOVE_NONE = empty slot)
    uint8_t  pp[4];                    // gBattleMons[battler].pp
    bool     move_counters_observed;
    uint8_t  volatile_stockpile_counter;   // 0..3
    uint8_t  volatile_fury_cutter_counter; // 0..5
    bool     times_got_hit_observed;
    uint8_t  times_got_hit;            // PartyState.timesGotHit of the authoritative party slot
    bool     stomping_tantrum_timer_observed;
    uint8_t  stomping_tantrum_timer;   // 0..2; the damage path tests == 1
    bool     retaliate_timer_observed;
    uint8_t  retaliate_timer;          // 0..2 for this battler's own side; tests == 1
    bool     echoed_voice_counter_observed;
    uint8_t  echoed_voice_counter;     // 0..4, battle-global
    // Accuracy operands of the moves that roll accuracy on every strike.
    bool     sure_hit_target_observed;
    uint8_t  volatile_battler_with_sure_hit; // 0 = none, else target battler index + 1 (Lock-On, Mind Reader)
    bool     used_micle_berry_observed;
    bool     used_micle_berry;
    uint16_t analytic_current_move;
    bool     contact_reaction_state_observed;
    uint16_t chosen_move;
    uint8_t  protected_method;
    bool     rollout_state_observed;
    uint8_t  volatile_rollout_timer;
    uint8_t  volatile_recharge_timer;
    bool     volatile_defense_curl;
    bool     volatile_multiple_turns;
    uint16_t locked_move;
    bool     analytic_turn_order_observed;
    uint8_t  analytic_turn_order; // 0 UNKNOWN, 1 LAST_TO_MOVE, 2 NOT_LAST_TO_MOVE
    // This battler's gBattlerPositions value (bit 0 = side), which any battler index can hold.
    // Independent of doubles_observed.
    bool     battler_position_observed;
    uint8_t  battler_position;
    bool doubles_observed;
    uint32_t doubles_operands[58]; // version 1, count, absent, Follow Me x2, action flags (Mold Breaker/Pledge); 4 x 13 records
} BattlerRuntimeState;

/**
 * Authoritative H&S badge possession state, read from SaveBlock1.flags[272].
 */
typedef struct {
    bool    observed;
    bool    badge_atk;      // Badge 1: Falkner / Zephyr -> Attack
    bool    badge_spe;      // Badge 3: Whitney / Plain -> Speed
    bool    badge_def;      // Badge 6: Jasmine / Mineral -> Defense
    bool    badge_spa;      // Badge 7: Pryce / Glacier -> SpAtk
    bool    badge_spd;      // Badge 7: Pryce / Glacier -> SpDef
    uint8_t raw_badges_byte;// flags[272] verbatim
} HnsBadgeState;

/**
 * Read the player's authoritative badge possession state from SaveBlock1.flags[272].
 * Returns false when SaveBlock1 or the badge flags are unreadable or unverified.
 */
bool pokemon_read_hns_badge_state_gba(
    DualDexGbaReadFn read,
    void* user,
    const GameMemoryConfig* config,
    HnsBadgeState* out_badges
);

/**
 * Read the effective ability, current types, current held item, raw battle stat words,
 * stat stages, and badge boost eligibility of the active battler for @p role,
 * straight from the running H&S 2.0.5 battle engine.
 *
 * Fail-closed contract. An OBSERVED/AMBIGUOUS verdict requires, in order:
 *   1. @p config declares the live BattlePokemon layout (only the exact H&S 2.0.5 layout does;
 *      vanilla and every other game fail closed with UNAVAILABLE);
 *   2. the declared layout equals the generated ABI table exactly (drift cannot read);
 *   3. the authoritative lifecycle (gMain.inBattle + the compiled battle globals) is ACTIVE —
 *      INACTIVE, INITIALIZING, ENDING and UNKNOWN all return false with no state retained, so
 *      battle teardown and pre-battle frames can never publish an observation;
 *   4. the battler is resolved through the same authoritative path every other battle surface
 *      uses (player: the single present player-side battler per `gBattlerPositions` via the shared
 *      single-player resolver — AMBIGUOUS when two player-side battlers are present and UNAVAILABLE
 *      while it is fainted, never a defaulted battler 0; opponent:
 *      pokemon_resolve_active_enemy's battler, which is AMBIGUOUS in doubles, never "the first
 *      enemy", and rejected while at 0 HP);
 *      INDEX_0..INDEX_3 instead select an explicit engine index and read its own authoritative
 *      gBattlerPositions/gBattlerPartyIndexes mapping. Legacy roles remain ambiguous in Doubles.
 *      Four-battler observations append a versioned minimal partner/global packet only after two
 *      identical reads agree with the selected participant; missing/torn packets remain unobserved.
 *   5. the battler index is inside the compiled battler count and the battler is not absent;
 *   6. the complete ability, types, item, stat, and stage bytes are readable through the bounds-checked reader.
 *
 * Observed values outside the pinned enum domains (ability > HNS_BATTLE_POKEMON_ABILITY_ID_MAX,
 * a type byte > HNS_BATTLE_POKEMON_TYPE_ID_MAX, an item > HNS_BATTLE_POKEMON_ITEM_ID_MAX) are
 * reported verbatim with status OBSERVED_INVALID — never substituted, defaulted or renamed.
 * ITEM_NONE (0) is inside the domain and is an authoritative "no held item".
 *
 * @return true only when the snapshot status is OBSERVED or OBSERVED_INVALID.
 */
bool pokemon_read_battler_runtime_state_gba(
    DualDexGbaReadFn read,
    void* user,
    const uint8_t* ewram,
    size_t ewram_size,
    const GameMemoryConfig* config,
    BattlerRole role,
    BattlerRuntimeState* out_state
);

/**
 * Read battle UI state:
 * 0 = UNKNOWN / NOT_IN_BATTLE
 * 1 = COMMAND_MENU (Fight, Bag, Pokemon, Run)
 * 2 = MOVE_MENU (4 move selection)
 * 3 = PARTY_MENU (Party screen)
 * 4 = ANIMATION_OR_TEXT (Battle script running / dialogue)
 * 5 = UNKNOWN / TRANSITION (Active battle, but menu state not authoritatively verified)
 * 6 = TARGET_SELECT (no automated target confirmation)
 * 7 = TURN_RUNNING (H&S ACTIVE singles lifecycle, pinned RunTurnActions battle-main callback)
 *
 * Returns 0 for a NULL or GAME_UNKNOWN configuration.
 */
uint8_t pokemon_read_battle_ui_state(
    const uint8_t* ewram,
    size_t ewram_size,
    const GameMemoryConfig* config
);

/** Exact H&S menu reader, using the lifecycle/IWRAM gate and player-side battler positions.
 * Packed JNI contract: state bits 0..3; battler+1 bits 4..6; actionCursor+1 bits 8..10;
 * moveCursor+1 bits 12..14; player battler count bits 16..18. Zero means unavailable
 * for battler/cursors/count. Out-of-domain cursors are never clamped. Other layouts
 * retain pokemon_read_battle_ui_state() with no cursor or topology authority.
 */
uint32_t pokemon_read_battle_ui_gba(
    DualDexGbaReadFn read, void* user, const uint8_t* ewram, size_t ewram_size,
    const GameMemoryConfig* config
);

/**
 * Read battle presence independently from the UI controller state:
 * 0 = NOT_OBSERVED, 1 = OBSERVED, 2 = UNKNOWN (reader/configuration unavailable).
 *
 * A NULL or GAME_UNKNOWN configuration always reports 2 (UNKNOWN), never NOT_OBSERVED.
 *
 * This entry point has no absolute-address reader. For a layout that declares the authoritative
 * lifecycle gate (Heart & Soul 2.0.5 `gMain.inBattle`) the gate is unreachable, so it always
 * reports 2 (UNKNOWN). Use pokemon_read_battle_presence_gba() for those layouts.
 */
uint8_t pokemon_read_battle_presence(
    const uint8_t* ewram,
    size_t ewram_size,
    const GameMemoryConfig* config
);

/**
 * Authoritative battle presence via the bounds-checked absolute-address reader.
 *
 * For a layout that declares the lifecycle gate, presence is derived from
 * pokemon_read_battle_lifecycle() and from nothing else:
 *
 *   ACTIVE              -> 1 (OBSERVED)
 *   INACTIVE            -> 0 (NOT_OBSERVED)
 *   INITIALIZING        -> 2 (UNKNOWN)
 *   ENDING              -> 2 (UNKNOWN)
 *   UNKNOWN             -> 2 (UNKNOWN)
 *
 * In particular, a stale but plausible `gBattleMons[0].species` together with
 * `gMain.inBattle == false` reports NOT_OBSERVED, never OBSERVED, and a battle that is starting or
 * tearing down is never reported as running.
 *
 * Layouts that declare no lifecycle gate (FireRed, Emerald and the other vanilla titles) keep the
 * historical EWRAM-only reading unchanged.
 */
uint8_t pokemon_read_battle_presence_gba(
    DualDexGbaReadFn read,
    void* user,
    const uint8_t* ewram,
    size_t ewram_size,
    const GameMemoryConfig* config
);

/**
 * H&S 2.0.5 spread-move target classes, carried with the EXACT values of the
 * pinned `enum MoveTarget` (pokehns-expansion 1f42b74d, include/constants/battle.h):
 *
 *   TARGET_NONE=0, TARGET_SELECTED=1, TARGET_SMART=2, TARGET_DEPENDS=3,
 *   TARGET_OPPONENT=4, TARGET_RANDOM=5, TARGET_BOTH=6, TARGET_USER=7,
 *   TARGET_ALLY=8, TARGET_USER_AND_ALLY=9, TARGET_USER_OR_ALLY=10,
 *   TARGET_FOES_AND_ALLY=11, TARGET_FIELD=12, TARGET_OPPONENTS_FIELD=13,
 *   TARGET_ALL_BATTLERS=14.
 *
 * These are the internal spread target classes relevant to
 * `pokemon_compute_hns_target_count`, NOT a renumbered copy of the pinned enum;
 * the values must stay bit-identical to the pinned enum members so generated
 * data (Hns205MoveEffects.SpreadTargetClass) and this reader can never drift.
 *
 * Used to compute `GetMoveTargetCount(ctx)` from battle state
 * (`gAbsentBattlerFlags`, `gBattlersCount`, and the attacker/defender battler
 * indices). Only spread classes are enumerated here; every other class —
 * including any unknown or unsupported value — fails closed with a count of 0.
 */
typedef enum {
    HNS_MOVE_TARGET_BOTH = 6,
    HNS_MOVE_TARGET_FOES_AND_ALLY = 11,
    HNS_MOVE_TARGET_OPPONENTS_FIELD = 13,
} HnsMoveTargetClass;

/**
 * Compute the runtime target count for a move in the current H&S 2.0.5 battle,
 * equivalent to the upstream `GetMoveTargetCount(ctx)` semantics.
 *
 * H&S halves a spread move only when the count of currently present targets is
 * exactly 2 (`B_MULTIPLE_TARGETS_DMG GEN_3`). The count depends on:
 *   - `gAbsentBattlerFlags`: which battlers are currently absent (fainted/forced-out);
 *   - the move's static target class (`TARGET_BOTH`, `TARGET_FOES_AND_ALLY`, etc.);
 *   - the attacker and defender battler indices.
 *
 * For the supported ordinary EFFECT_HIT subset, the target class is purely static:
 * `GetBattlerMoveTargetType` only adds dynamic overrides for EFFECT_CURSE (non-Ghost
 * -> TARGET_USER), CanBattlerHitBothFoesInTerrain, and EFFECT_TERA_STARSTORM -- none
 * of which apply to EFFECT_HIT.
 *
 * @param absent_battler_flags  gAbsentBattlerFlags (1 byte from EWRAM)
 * @param battlers_count        gBattlersCount (2 for singles, 4 for doubles)
 * @param attacker_battler      the attacking battler's gBattleMons index
 * @param defender_battler      the defending battler's gBattleMons index
 * @param move_target_class     the move's static target class (from gMovesInfo[move].target),
 *                              as one of the HnsMoveTargetClass spread values
 * @return the number of present targets, or 0 when the inputs are insufficient
 *         (invalid battler count or out-of-range battler indices) or the target
 *         class is not a supported spread class (fail-closed). In particular a
 *         single-target class such as TARGET_SELECTED never yields a count here:
 *         the boundary refuses to assert "1" without authoritative state.
 */
uint8_t pokemon_compute_hns_target_count(
    uint8_t absent_battler_flags,
    uint8_t battlers_count,
    uint8_t attacker_battler,
    uint8_t defender_battler,
    uint8_t move_target_class
);

/**
 * Outcome of reading a live in-battle `gBattleMons` snapshot for verified
 * non-H&S battle-capable ROM hacks (CFRU, pokeemerald-expansion, and R.O.W.E.).
 */
typedef enum {
    LIVE_BATTLER_UNAVAILABLE = 0,
    LIVE_BATTLER_OBSERVED    = 1,
    LIVE_BATTLER_AMBIGUOUS   = 2,
} LiveBattlerStatus;

/** Which side's active Singles battler to read from `gBattleMons`. */
typedef enum {
    LIVE_BATTLER_ROLE_PLAYER   = 0,
    LIVE_BATTLER_ROLE_OPPONENT = 1,
} LiveBattlerRole;

/**
 * Family-specific type ID encoding stored in `LiveBattlerSnapshot.types[0..2]`.
 *
 *   CFRU             : 0=Normal..8=Steel, 9=Mystery, 10=Fire..17=Dark, 20=Blank (no 3rd type), 23=Fairy
 *   EXPANSION_1BASED : 1=Normal..9=Steel, 10=Mystery (no 3rd type), 11=Fire..18=Dark, 19=Fairy, 20=Stellar
 *   ROWE_0BASED      : 0=Normal..8=Steel, 9=Mystery (no 3rd type), 10=Fire..17=Dark, 18=Fairy
 */
typedef enum {
    LIVE_BATTLER_TYPES_UNKNOWN          = 0,
    LIVE_BATTLER_TYPES_CFRU             = 1,
    LIVE_BATTLER_TYPES_EXPANSION_1BASED = 2,
    LIVE_BATTLER_TYPES_ROWE_0BASED      = 3,
    LIVE_BATTLER_TYPES_VANILLA_GEN3     = 4,
} LiveBattlerTypeEncoding;

/**
 * Live in-battle `struct BattlePokemon` snapshot for verified Singles battles
 * on CFRU (0x58), pokeemerald-expansion (0x60), R.O.W.E. (0x60), and Vanilla Gen III (0x58) layouts.
 *
 * Always gated strictly behind `pokemon_read_battle_lifecycle(...) == BATTLE_LIFECYCLE_ACTIVE`
 * and PID/OTID binding to the mapped party slot so stale EWRAM can never be published.
 */
typedef struct {
    LiveBattlerStatus       status;
    int8_t                  battler_index;        // gBattleMons index (0..3), -1 when unavailable
    int8_t                  party_slot;           // gBattlerPartyIndexes slot (0..5), -1 when unavailable
    uint8_t                 battlers_count;       // gBattlersCount (0 when unavailable)
    uint8_t                 absent_battler_flags; // gAbsentBattlerFlags
    LiveBattlerTypeEncoding type_encoding;        // family encoding of types[0..2]
    uint16_t                species;
    uint16_t                attack;
    uint16_t                defense;
    uint16_t                speed;
    uint16_t                sp_attack;
    uint16_t                sp_defense;
    uint16_t                moves[4];             // live gBattleMons[b].moves[0..3] (+0x0C)
    uint16_t                hp;
    uint16_t                max_hp;
    uint8_t                 level;
    uint16_t                item;
    uint16_t                ability;
    uint8_t                 types[3];             // [0]=type1, [1]=type2, [2]=type3 (sentinel when absent)
    uint32_t                status1;              // raw Gen 3 status1 word
    int8_t                  stat_stages[8];       // offset from neutral (-6..+6): [0]=0(HP), [1]=Atk..[7]=Eva
    uint32_t                personality;
    uint32_t                ot_id;
    bool                    field_state_observed; // true only when all required field/side/volatile words were read
    uint16_t                battle_weather;       // raw gBattleWeather
    uint32_t                field_statuses;       // raw gFieldStatuses (Expansion/R.O.W.E.) or gTerrainType (CFRU)
    uint32_t                side_status;          // raw gSideStatuses[side]
    uint32_t                statuses3;            // raw gStatuses3[battler]
    uint32_t                statuses4;            // raw gStatuses4[battler] (Expansion/R.O.W.E.) or 0
    uint32_t                extra_battle_flags;   // nonzero on CFRU Circus/Dynamax/Gem/NeutralizingGas/invalid gNewBS
} LiveBattlerSnapshot;

/**
 * Read a verified live Singles battler snapshot from `gBattleMons` plus authoritative
 * field/side/volatile globals for all 14 2-boot-verified non-H&S layouts (Unbound,
 * Radical Red, Odyssey, Emerald Imperium, Emerald Seaglass, Pokemon Lazarus, R.O.W.E. 2.1.9.1,
 * Emerald, FireRed, LeafGreen, Ruby, Sapphire, Emerald Legacy, and Emerald Kaizo).
 *
 * Fails closed (LIVE_BATTLER_UNAVAILABLE, returns false) for H&S, Ghost Grey,
 * GS Chronicles (unverified BattlePokemon/field ABI), GAME_UNKNOWN, inactive/initializing/
 * ending battles, uncaptured battle kinds (Expansion Trio/Unbound/Odyssey allow WILD_SINGLE
 * only; Radical Red allows TRAINER_SINGLE only; R.O.W.E. allows WILD_SINGLE/TRAINER_SINGLE),
 * stale/unbound PID/OTID, fainted (hp == 0) or absent battlers, undeclared field/side/volatile
 * globals, or out-of-domain fields. Reports LIVE_BATTLER_AMBIGUOUS (returns false) for
 * Doubles/Multi battles (`gBattlersCount > 2` or multiple present battlers on the side).
 */
bool pokemon_read_live_battler_state_gba(
    DualDexGbaReadFn read,
    void* user,
    const uint8_t* ewram,
    size_t ewram_size,
    const GameMemoryConfig* config,
    LiveBattlerRole role,
    LiveBattlerSnapshot* out
);

#ifdef __cplusplus
}
#endif

#endif // DUALDEX_POKEMON_READER_H
