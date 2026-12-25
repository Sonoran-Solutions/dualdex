/*
 * GENERATED FILE - do not edit by hand.
 *
 * Source of truth: the gamedata/gen3/ JSON configs (schemaVersion 2)
 * Generator:       tools/gamedata/generate_gamedata.py
 * Regenerate:      python3 tools/gamedata/generate_gamedata.py --write
 * Drift check:     python3 tools/gamedata/generate_gamedata.py --check
 *
 * Defines one `static const GameMemoryConfig` per supported game, GAME_CONFIGS[] (indexed by
 * GbaGameId, NULL for GAME_UNKNOWN) and ROM_TITLE_RULES[]. Included exactly once, by
 * native/src/pokemon_reader.c. Undeclared members stay zero, which every reader treats as
 * "this layout does not declare the field" (fail closed).
 */
#ifndef DUALDEX_GAMEDATA_CONFIGS_GEN_H
#define DUALDEX_GAMEDATA_CONFIGS_GEN_H

#include "pokemon_reader.h"
#include "hns_battle_pokemon_layout_gen.h"
#include "hns_field_status_gen.h"
#include "hns_live_battle_layout_gen.h"

/*
 * CONFIG_EMERALD - gamedata/gen3/emerald.json
 *
 * Evidence:
 *   - pret/pokeemerald symbols branch: pokeemerald.sym pins PC RAM symbols and both ROM tables; gPokemonStorage includes 0x80 bytes of ASLR padding.
 *   - PC layout: include/pokemon_storage_system.h and include/pokemon.h (boxes aligned at +4); src/load_save.c SetSaveBlocksPointers uses aligned offsets 0..124.
 *   - pret/pokeemerald src/pokemon.c + sym_ewram.txt: gPlayerPartyCount 0x020244E9, gPlayerParty 0x020244EC.
 *   - pokeemerald src/pokemon.c:76-77 declares gPlayerPartyCount then gEnemyPartyCount as the first two EWRAM objects.
 *   - PR #70 layout audit: docs/VANILLA_CALCULATOR_EVIDENCE.md section 7; tools/calc-goldens/audit_vanilla_layout.py.
 *   - Live-battle & battle-UI 2-boot probe + ROM Thumb cross-check (docs/VANILLA_BATTLE_UI_EVIDENCE.md, tools/rom-evidence/evidence/vanilla-emerald.json): gMain 0x030022C0 (+0x439 bit 1), gBattleMons 0x02024084, gBattleTypeFlags 0x02022FEC, gBattlersCount 0x0202406C, gBattlerPartyIndexes 0x0202406E, gBattlerPositions 0x02024076, gAbsentBattlerFlags 0x02024210, gBattleOutcome 0x0202433A, gSideStatuses 0x0202428E, gStatuses3 0x020242AC, gBattleWeather 0x020243CC, gBattleMainFunc 0x03005D04, gBattlerControllerFuncs 0x03005D60, gActionSelectionCursor 0x020244AC, gMoveSelectionCursor 0x020244B0.
 *   - SaveBlock1 2-boot probe + SetSaveBlocksPointers (0x08076C14/0x08076D0C): gSaveBlock1Ptr 0x03005D8C -> [0x02025A00, 0x02025A80) (ASLR 128, size 0x3D88, pos 0x00, location 0x04, escapeWarp 0x24).
 *   - Save data: pret include/global.h (SaveBlock1/SaveBlock2, ItemSlot arrays), include/constants/flags.h (badge and National Dex flags), src/event_data.c (National Dex var/magic) and the symbols branches (gSaveBlock2Ptr).
 *
 * Notes:
 *   Policy audit: PARTY_DISCOVERY_AUTHORITATIVE_STATIC. While SaveBlock1 is allocated on the heap,
 *   live player party memory is a fixed EWRAM global and never shifts at runtime.
 *   Enemy count: always the byte immediately after the player count, never a separate
 *   gEnemyParty - 4. The previous value 0x24740 named the byte after the enemy party array, not the
 *   symbol; it was latent because pokemon_read_enemy_party_gba checks the authoritative lifecycle gate.
 *   Battle lifecycle & UI audit (docs/VANILLA_BATTLE_UI_EVIDENCE.md): retail BPEE (single exact SHA-256)
 *   probed across 2 jittered boots with ROM Thumb literal verification: gMain.inBattle, battle globals,
 *   and battle-UI menu/cursor symbols are pinned; HandleInputChooseTarget remains undeclared (0).
 */
static const SaveDataLayout SAVE_DATA_EMERALD = {
    .key_offset = 0xAC,
    .money_offset = 0x490,
    .flags_offset = 0x1270,
    .first_badge_flag = 0x867,
    .pockets[BAG_POCKET_ITEMS].offset = 0x560,
    .pockets[BAG_POCKET_ITEMS].capacity = 30,
    .pockets[BAG_POCKET_KEY_ITEMS].offset = 0x5D8,
    .pockets[BAG_POCKET_KEY_ITEMS].capacity = 30,
    .pockets[BAG_POCKET_POKE_BALLS].offset = 0x650,
    .pockets[BAG_POCKET_POKE_BALLS].capacity = 16,
    .pockets[BAG_POCKET_TMS_HMS].offset = 0x690,
    .pockets[BAG_POCKET_TMS_HMS].capacity = 64,
    .pockets[BAG_POCKET_BERRIES].offset = 0x790,
    .pockets[BAG_POCKET_BERRIES].capacity = 46,
    .pokedex.sb1_seen1_off = 0x988,
    .pokedex.sb1_seen2_off = 0x3B24,
    .pokedex.sb1_nat_flag_byte_off = 0x1382,
    .pokedex.sb1_nat_flag_mask = 0x40,
    .pokedex.sb1_nat_var_off = 0x1428,
    .pokedex.nat_var_val = 0x302,
    .pokedex.sb2_owned_off = 0x28,
    .pokedex.sb2_seen_off = 0x5C,
    .pokedex.sb2_nat_magic_off = 0x1A,
    .pokedex.nat_magic_val = 0xDA,
    .pokedex.dex_bytes = 52,
    .pokedex.max_dex_entries = 386,
};

static const GameMemoryConfig CONFIG_EMERALD = {
    .game_id = GAME_EMERALD,
    .game_name = "Pokemon Emerald",
    .player_party_offset = 0x244EC,
    .player_party_count_offset = 0x244E9,
    .enemy_party_offset = 0x24744,
    .enemy_party_count_offset = 0x244EA,
    .battle_mons_offset = 0x24084,
    .battle_mons_size = 88,
    .battle_mons_hp_offset = 0x28,
    .battle_mons_stat_stages_offset = 0x18,
    .battler_party_indexes_offset = 0x2406E,
    .battlers_count_offset = 0x2406C,
    .battle_type_flags_offset = 0x22FEC,
    .battle_outcome_offset = 0x2433A,
    .battler_positions_offset = 0x24076,
    .absent_battler_flags_offset = 0x24210,
    .battle_weather_offset = 0x243CC,
    .side_statuses_offset = 0x2428E,
    .side_statuses_stride = 2,
    .statuses3_offset = 0x242AC,
    .run_turn_actions_func_ptr = 0x0803D819,
    .battle_main_func_gba_address = 0x03005D04,
    .action_selection_func_ptr = 0x0803BE75,
    .battler_controller_funcs_gba_address = 0x03005D60,
    .action_selection_cursor_gba_address = 0x020244AC,
    .move_selection_cursor_gba_address = 0x020244B0,
    .handle_input_choose_action_func_ptr = 0x08057589,
    .handle_input_choose_move_func_ptr = 0x08057BFD,
    .controller_wait_for_string_func_ptr = 0x080597B5,
    .main_struct_gba_address = 0x030022C0,
    .main_in_battle_byte_offset = 0x439,
    .main_in_battle_bit = 1,
    .save_block1_ptr_gba_address = 0x03005D8C,
    .save_block1_base_gba_address = 0x02025A00,
    .save_block1_aslr_range = 128,
    .save_block1_size = 15752,
    .save_block1_pos_offset = 0x0,
    .save_block1_location_offset = 0x4,
    .save_block1_escape_warp_offset = 0x24,
    .save_block2_ptr_gba_address = 0x03005D90,
    .save_block2_size = 3884,
    .save_data = &SAVE_DATA_EMERALD,
    .pokemon_storage_ptr_gba_address = 0x03005D94,
    .pokemon_storage_base_gba_address = 0x02029808,
    .pokemon_storage_aslr_range = 128,
    .pokemon_storage_size = 33744,
    .pc_box_current_offset = 0x0,
    .pc_box_mons_offset = 0x4,
    .pc_box_count = 14,
    .pc_box_slots = 30,
    .pc_box_mon_stride = 80,
    .pc_box_species_info_gba_address = 0x083203CC,
    .pc_box_species_dex_gba_address = 0x0831DC82,
    .player_party_policy = PARTY_DISCOVERY_AUTHORITATIVE_STATIC,
    .live_battler_family = LIVE_BATTLER_FAMILY_VANILLA_GEN3,
    .live_battler_wild_single = true,
    .has_evs = true,
    .has_ivs = true,
};

/*
 * CONFIG_FIRERED - gamedata/gen3/firered_rev0.json
 *
 * Evidence:
 *   - pret/pokefirered symbols branch: pokefirered.sym and pokefirered_rev1.sym pin PC RAM symbols and both ROM tables.
 *   - PC layout: include/pokemon_storage_system.h and include/pokemon.h (boxes aligned at +4); src/load_save.c SetSaveBlocksPointers uses aligned offsets 0..124.
 *   - pret/pokefirered src/pokemon.c + sym_ewram.txt: gPlayerPartyCount 0x02024029, gPlayerParty 0x02024284, gEnemyParty 0x0202402C.
 *   - pokefirered src/pokemon.c:59-60 declares gPlayerPartyCount then gEnemyPartyCount as the first two EWRAM objects.
 *   - PR #70 layout audit: docs/VANILLA_CALCULATOR_EVIDENCE.md section 7; tools/calc-goldens/audit_vanilla_layout.py.
 *   - audit_vanilla_layout.py check_revision_equivalence: Rev 0 and Rev 1 place every EWRAM/IWRAM symbol at identical addresses.
 *   - Live-battle 2-boot probe on FireRed Rev 1 + ROM Thumb literal verification (docs/VANILLA_BATTLE_UI_EVIDENCE.md, tools/rom-evidence/evidence/vanilla-firered-rev1.json): gMain 0x030030F0 (+0x439 bit 1), gBattleMons 0x02023BE4, gBattleTypeFlags 0x02022B4C, gBattlersCount 0x02023BCC, gBattlerPartyIndexes 0x02023BCE, gBattlerPositions 0x02023BD6, gAbsentBattlerFlags 0x02023D70, gSideStatuses 0x02023DDE, gStatuses3 0x02023DFC, gBattleOutcome 0x02023E8A, gBattleWeather 0x02023F1C.
 *   - SaveBlock1 2-boot probe + SetSaveBlocksPointers (0x0804C0A0/0x0804C184) + pret/pokefirered rev0/rev1 symbol equivalence: gSaveBlock1Ptr 0x03005008 -> [0x0202552C, 0x020255AC) (ASLR 128, size 0x3D68, pos 0x00, location 0x04, escapeWarp 0x24).
 *   - FireRed Rev 0 vs Rev 1 Battle UI callback proof (pret/pokefirered pokefirered.sym vs pokefirered_rev1.sym + Route 1 2-boot wild-battle live probe on FireRed Rev 1): normal battles use battle_controller_player.c (Oak's Lab tutorial uses OakOldMan at 0x080E7651/0x080E799D), and all 5 player/main Battle UI callbacks shift by an exact +0x14 between Rev 0 (0x08014041, 0x080155C9, 0x0802E439, 0x0802EA11, 0x08030611) and Rev 1 (0x08014055, 0x080155DD, 0x0802E44D, 0x0802EA25, 0x08030625).
 *   - Save data: pret include/global.h (SaveBlock1/SaveBlock2, ItemSlot arrays), include/constants/flags.h (badge and National Dex flags), src/event_data.c (National Dex var/magic) and the symbols branches (gSaveBlock2Ptr).
 *
 * Notes:
 *   Root of the FireRed-engine family (LeafGreen, Ghost Grey, Radical Red, Unbound inherit from it).
 *   The id names Rev 0 as the reference build; Rev 1 shares this RAM layout (see evidence) and the
 *   shipped vanilla_firered profile accepts both exact hashes.
 *   Policy audit: PARTY_DISCOVERY_AUTHORITATIVE_STATIC. Offset 0x24029 is the true gPlayerPartyCount
 *   global (upstream orders gEnemyParty at 0x2402C before gPlayerParty at 0x24284), not padding.
 *   Battle UI audit (docs/VANILLA_BATTLE_UI_EVIDENCE.md): Battle UI callbacks use Rev 0 pointers
 *   with battle_ui_rev1_rom_shift = 0x14 gated on GBA header revision byte 0x080000BC (0 or 1);
 *   Battle UI fields are non-inheritable so children (Ghost Grey, CFRU hacks) stay strictly isolated.
 */
static const SaveDataLayout SAVE_DATA_FIRERED = {
    .key_offset = 0xF20,
    .money_offset = 0x290,
    .flags_offset = 0xEE0,
    .first_badge_flag = 0x820,
    .pockets[BAG_POCKET_ITEMS].offset = 0x310,
    .pockets[BAG_POCKET_ITEMS].capacity = 42,
    .pockets[BAG_POCKET_KEY_ITEMS].offset = 0x3B8,
    .pockets[BAG_POCKET_KEY_ITEMS].capacity = 30,
    .pockets[BAG_POCKET_POKE_BALLS].offset = 0x430,
    .pockets[BAG_POCKET_POKE_BALLS].capacity = 13,
    .pockets[BAG_POCKET_TMS_HMS].offset = 0x464,
    .pockets[BAG_POCKET_TMS_HMS].capacity = 58,
    .pockets[BAG_POCKET_BERRIES].offset = 0x54C,
    .pockets[BAG_POCKET_BERRIES].capacity = 43,
    .pokedex.sb1_seen1_off = 0x5F8,
    .pokedex.sb1_seen2_off = 0x3A18,
    .pokedex.sb1_nat_flag_byte_off = 0xFE8,
    .pokedex.sb1_nat_flag_mask = 0x1,
    .pokedex.sb1_nat_var_off = 0x109C,
    .pokedex.nat_var_val = 0x6258,
    .pokedex.sb2_owned_off = 0x28,
    .pokedex.sb2_seen_off = 0x5C,
    .pokedex.sb2_nat_magic_off = 0x1B,
    .pokedex.nat_magic_val = 0xB9,
    .pokedex.dex_bytes = 52,
    .pokedex.max_dex_entries = 386,
};

static const GameMemoryConfig CONFIG_FIRERED = {
    .game_id = GAME_FIRERED,
    .game_name = "Pokemon FireRed",
    .player_party_offset = 0x24284,
    .player_party_count_offset = 0x24029,
    .enemy_party_offset = 0x2402C,
    // gEnemyPartyCount is the byte immediately after gPlayerPartyCount (src/pokemon.c:59-60); 0x24028 is the linker's .ALIGN(4) padding byte.
    .enemy_party_count_offset = 0x2402A,
    .battle_mons_offset = 0x23BE4,
    .battle_mons_size = 88,
    .battle_mons_hp_offset = 0x28,
    .battle_mons_stat_stages_offset = 0x18,
    .battler_party_indexes_offset = 0x23BCE,
    .battlers_count_offset = 0x23BCC,
    .battle_type_flags_offset = 0x22B4C,
    .battle_outcome_offset = 0x23E8A,
    .battler_positions_offset = 0x23BD6,
    .absent_battler_flags_offset = 0x23D70,
    .battle_weather_offset = 0x23F1C,
    .side_statuses_offset = 0x23DDE,
    .side_statuses_stride = 2,
    .statuses3_offset = 0x23DFC,
    .run_turn_actions_func_ptr = 0x080155C9,
    .battle_main_func_gba_address = 0x03004F84,
    .action_selection_func_ptr = 0x08014041,
    .battler_controller_funcs_gba_address = 0x03004FE0,
    .action_selection_cursor_gba_address = 0x02023FF8,
    .move_selection_cursor_gba_address = 0x02023FFC,
    .handle_input_choose_action_func_ptr = 0x0802E439,
    .handle_input_choose_move_func_ptr = 0x0802EA11,
    .controller_wait_for_string_func_ptr = 0x08030611,
    .battle_ui_rev1_rom_shift = 20,
    .main_struct_gba_address = 0x030030F0,
    .main_in_battle_byte_offset = 0x439,
    .main_in_battle_bit = 1,
    .save_block1_ptr_gba_address = 0x03005008,
    .save_block1_base_gba_address = 0x0202552C,
    .save_block1_aslr_range = 128,
    .save_block1_size = 15720,
    .save_block1_pos_offset = 0x0,
    .save_block1_location_offset = 0x4,
    .save_block1_escape_warp_offset = 0x24,
    .save_block2_ptr_gba_address = 0x0300500C,
    .save_block2_size = 3876,
    .save_data = &SAVE_DATA_FIRERED,
    .pokemon_storage_ptr_gba_address = 0x03005010,
    .pokemon_storage_base_gba_address = 0x02029314,
    .pokemon_storage_aslr_range = 128,
    .pokemon_storage_size = 33744,
    .pc_box_current_offset = 0x0,
    .pc_box_mons_offset = 0x4,
    .pc_box_count = 14,
    .pc_box_slots = 30,
    .pc_box_mon_stride = 80,
    .pc_box_species_info_gba_address = 0x08254784,
    .pc_box_species_dex_gba_address = 0x08251FEE,
    .pc_box_rev1_rom_shift = 112,
    .player_party_policy = PARTY_DISCOVERY_AUTHORITATIVE_STATIC,
    .live_battler_family = LIVE_BATTLER_FAMILY_VANILLA_GEN3,
    .live_battler_trainer_single = true,
    .save_block1_player_party_offset = 0x38,
    .has_evs = true,
    .has_ivs = true,
};

/*
 * CONFIG_LEAFGREEN - gamedata/gen3/leafgreen.json
 * Inherits: firered_rev0.json
 *
 * Evidence:
 *   - Same FireRed/LeafGreen engine layout as firered_rev0 (pokefirered builds both from one source, src/pokemon.c:59-60).
 *   - Phase 0B ROM & runtime audit (tools/rom-evidence/evidence/vanilla-leafgreen-v11.json) verified LeafGreen V1.1 matches firered_rev0 EWRAM party offsets (gPlayerPartyCount 0x02024029, gEnemyPartyCount 0x0202402A, gEnemyParty 0x0202402C, gPlayerParty 0x02024284).
 *   - 2-boot live-battle, SaveBlock1, PC-Box, and Route 1 battle-UI probes (docs/VANILLA_BATTLE_UI_EVIDENCE.md, tools/rom-evidence/evidence/vanilla-leafgreen-v11.json): exact single SHA-256 (2f978f63...) pins gSaveBlock1Ptr 0x03005008 (-> [0x0202552C, 0x020255AC)), gPokemonStoragePtr 0x03005010 (-> [0x02029314, 0x02029394)), gBaseStats 0x082547D0, gSpeciesToNationalPokedexNum 0x0825203A, gSideStatuses 0x02023DDE, gStatuses3 0x02023DFC, gBattleWeather 0x02023F1C, plus live normal-battle player UI callbacks (0x08014055, 0x080155DD, 0x0802E44D, 0x0802EA25, 0x08030625) and cursors (0x02023FF8, 0x02023FFC).
 *
 * Notes:
 *   Inherits FireRed RAM battle globals, gMain (0x030030F0 +0x439 bit 1), and SaveBlock1 (0x03005008) from firered_rev0.
 *   Declares LeafGreen V1.1 PC storage tables (pc_box_rev1_rom_shift = 0) and exact V1.1 battle-UI callbacks explicitly; HandleInputChooseTarget remains 0 and moveSelectionVerified stays false.
 */
static const GameMemoryConfig CONFIG_LEAFGREEN = {
    .game_id = GAME_LEAFGREEN,
    .game_name = "Pokemon LeafGreen",
    .player_party_offset = 0x24284,
    .player_party_count_offset = 0x24029,
    .enemy_party_offset = 0x2402C,
    // gEnemyPartyCount is the byte immediately after gPlayerPartyCount (src/pokemon.c:59-60); 0x24028 is the linker's .ALIGN(4) padding byte.
    .enemy_party_count_offset = 0x2402A,
    .battle_mons_offset = 0x23BE4,
    .battle_mons_size = 88,
    .battle_mons_hp_offset = 0x28,
    .battle_mons_stat_stages_offset = 0x18,
    .battler_party_indexes_offset = 0x23BCE,
    .battlers_count_offset = 0x23BCC,
    .battle_type_flags_offset = 0x22B4C,
    .battle_outcome_offset = 0x23E8A,
    .battler_positions_offset = 0x23BD6,
    .absent_battler_flags_offset = 0x23D70,
    .battle_weather_offset = 0x23F1C,
    .side_statuses_offset = 0x23DDE,
    .side_statuses_stride = 2,
    .statuses3_offset = 0x23DFC,
    .run_turn_actions_func_ptr = 0x080155DD,
    .battle_main_func_gba_address = 0x03004F84,
    .action_selection_func_ptr = 0x08014055,
    .battler_controller_funcs_gba_address = 0x03004FE0,
    .action_selection_cursor_gba_address = 0x02023FF8,
    .move_selection_cursor_gba_address = 0x02023FFC,
    .handle_input_choose_action_func_ptr = 0x0802E44D,
    .handle_input_choose_move_func_ptr = 0x0802EA25,
    .controller_wait_for_string_func_ptr = 0x08030625,
    .main_struct_gba_address = 0x030030F0,
    .main_in_battle_byte_offset = 0x439,
    .main_in_battle_bit = 1,
    .save_block1_ptr_gba_address = 0x03005008,
    .save_block1_base_gba_address = 0x0202552C,
    .save_block1_aslr_range = 128,
    .save_block1_size = 15720,
    .save_block1_pos_offset = 0x0,
    .save_block1_location_offset = 0x4,
    .save_block1_escape_warp_offset = 0x24,
    .pokemon_storage_ptr_gba_address = 0x03005010,
    .pokemon_storage_base_gba_address = 0x02029314,
    .pokemon_storage_aslr_range = 128,
    .pokemon_storage_size = 33744,
    .pc_box_current_offset = 0x0,
    .pc_box_mons_offset = 0x4,
    .pc_box_count = 14,
    .pc_box_slots = 30,
    .pc_box_mon_stride = 80,
    .pc_box_species_info_gba_address = 0x082547D0,
    .pc_box_species_dex_gba_address = 0x0825203A,
    .pc_box_rev1_rom_shift = 0,
    .player_party_policy = PARTY_DISCOVERY_AUTHORITATIVE_STATIC,
    .live_battler_family = LIVE_BATTLER_FAMILY_VANILLA_GEN3,
    .live_battler_trainer_single = true,
    .has_evs = true,
    .has_ivs = true,
};

/*
 * CONFIG_RUBY - gamedata/gen3/ruby.json
 *
 * Evidence:
 *   - Phase 0B ROM & runtime audit (tools/rom-evidence/evidence/vanilla-ruby-v11.json): retail Ruby places gPlayerPartyCount 0x03004350, gPlayerParty 0x03004360, gEnemyPartyCount 0x030045B8, and gEnemyParty 0x030045C0 in IWRAM, with static gSaveBlock1 at 0x02025734.
 *   - 2-boot live-battle & battle-UI probes + ROM hit scan (docs/VANILLA_BATTLE_UI_EVIDENCE.md, tools/rom-evidence/evidence/vanilla-ruby-v11.json): exact single SHA-256 (0d809099...) pins gMain 0x03001770 (+0x43D bit 1), gBattleMons 0x02024A80, gBattleTypeFlags 0x020239F8, gBattlersCount 0x02024A68, gBattlerPartyIndexes 0x02024A6A, gBattlerPositions 0x02024A72, gAbsentBattlerFlags 0x02024C0C, gBattleOutcome 0x02024D26, gSideStatuses 0x02024C7A, gStatuses3 0x02024C98, gBattleWeather 0x02024DB8, gBattleMainFunc 0x030042D4 (0x08012325, 0x080138F1), gBattlerControllerFuncs 0x03004330 (0x0802C099, 0x0802C68D, 0x0802D90D), gActionSelectionCursor 0x02024E60, gMoveSelectionCursor 0x02024E64.
 *   - Static PC storage (pret/pokeruby pokeruby_rev1.sym + 2-boot live PC Box probe): gPokemonStorage sits statically in EWRAM at 0x020300A0 (size 0x83D0, cur_box +0, boxes +4, 14 x 30 x 80) (empty boxes; ROM tables from sym + table extraction), with gBaseStats 0x081FEC30 and gSpeciesToNationalPokedexNum 0x081FC52E.
 *
 * Notes:
 *   Root of the Ruby/Sapphire family. Party discovery uses verified IWRAM addresses via
 *   PARTY_DISCOVERY_AUTHORITATIVE_STATIC; live battle, battle-UI callbacks/cursors, and static EWRAM
 *   PC storage (0x020300A0, no gPokemonStoragePtr/ASLR) are verified for the pinned Ruby V1.1 hash.
 */
static const GameMemoryConfig CONFIG_RUBY = {
    .game_id = GAME_RUBY,
    .game_name = "Pokemon Ruby",
    .player_party_gba_address = 0x03004360,
    .player_party_count_gba_address = 0x03004350,
    .enemy_party_gba_address = 0x030045C0,
    .enemy_party_count_gba_address = 0x030045B8,
    .battle_mons_offset = 0x24A80,
    .battle_mons_size = 88,
    .battle_mons_hp_offset = 0x28,
    .battle_mons_stat_stages_offset = 0x18,
    .battler_party_indexes_offset = 0x24A6A,
    .battlers_count_offset = 0x24A68,
    .battle_type_flags_offset = 0x239F8,
    .battle_outcome_offset = 0x24D26,
    .battler_positions_offset = 0x24A72,
    .absent_battler_flags_offset = 0x24C0C,
    .battle_weather_offset = 0x24DB8,
    .side_statuses_offset = 0x24C7A,
    .side_statuses_stride = 2,
    .statuses3_offset = 0x24C98,
    .run_turn_actions_func_ptr = 0x080138F1,
    .battle_main_func_gba_address = 0x030042D4,
    .action_selection_func_ptr = 0x08012325,
    .battler_controller_funcs_gba_address = 0x03004330,
    .action_selection_cursor_gba_address = 0x02024E60,
    .move_selection_cursor_gba_address = 0x02024E64,
    .handle_input_choose_action_func_ptr = 0x0802C099,
    .handle_input_choose_move_func_ptr = 0x0802C68D,
    .controller_wait_for_string_func_ptr = 0x0802D90D,
    .main_struct_gba_address = 0x03001770,
    .main_in_battle_byte_offset = 0x43D,
    .main_in_battle_bit = 1,
    .save_block1_base_gba_address = 0x02025734,
    .save_block1_size = 44,
    .save_block1_pos_offset = 0x0,
    .save_block1_location_offset = 0x4,
    .save_block1_escape_warp_offset = 0x24,
    .pokemon_storage_base_gba_address = 0x020300A0,
    .pokemon_storage_size = 33744,
    .pc_box_current_offset = 0x0,
    .pc_box_mons_offset = 0x4,
    .pc_box_count = 14,
    .pc_box_slots = 30,
    .pc_box_mon_stride = 80,
    .pc_box_species_info_gba_address = 0x081FEC30,
    .pc_box_species_dex_gba_address = 0x081FC52E,
    .player_party_policy = PARTY_DISCOVERY_AUTHORITATIVE_STATIC,
    .live_battler_family = LIVE_BATTLER_FAMILY_VANILLA_GEN3,
    .live_battler_wild_single = true,
    .has_evs = true,
    .has_ivs = true,
};

/*
 * CONFIG_SAPPHIRE - gamedata/gen3/sapphire.json
 * Inherits: ruby.json
 *
 * Evidence:
 *   - Phase 0B ROM & runtime audit (tools/rom-evidence/evidence/vanilla-sapphire-rev2.json): Sapphire Rev 2 matches Ruby V1.1 IWRAM party symbols (gPlayerPartyCount 0x03004350, gPlayerParty 0x03004360, gEnemyPartyCount 0x030045B8, gEnemyParty 0x030045C0) and static EWRAM gSaveBlock1 0x02025734.
 *   - 2-boot live-battle & battle-UI probes + ROM hit scan (docs/VANILLA_BATTLE_UI_EVIDENCE.md, tools/rom-evidence/evidence/vanilla-sapphire-rev2.json): exact single SHA-256 (02ca4151...) matches Ruby V1.1 across all 15 RAM/IWRAM addresses and all 5 battle-UI callback entry points (0x08012325, 0x080138F1, 0x0802C099, 0x0802C68D, 0x0802D90D).
 *   - Static PC storage (pret/pokeruby pokesapphire_rev2.sym + 2-boot live PC Box probe): gPokemonStorage sits statically in EWRAM at 0x020300A0 (size 0x83D0, cur_box +0, boxes +4, 14 x 30 x 80) (empty boxes; ROM tables from sym + table extraction), with Sapphire Rev 2 gBaseStats 0x081FEBC0 and gSpeciesToNationalPokedexNum 0x081FC4BE (-0x70 vs Ruby V1.1).
 *
 * Notes:
 *   Declares static EWRAM PC storage (with Sapphire Rev 2 ROM species tables) and explicit battle-UI fields per per-build rules.
 */
static const GameMemoryConfig CONFIG_SAPPHIRE = {
    .game_id = GAME_SAPPHIRE,
    .game_name = "Pokemon Sapphire",
    .player_party_gba_address = 0x03004360,
    .player_party_count_gba_address = 0x03004350,
    .enemy_party_gba_address = 0x030045C0,
    .enemy_party_count_gba_address = 0x030045B8,
    .battle_mons_offset = 0x24A80,
    .battle_mons_size = 88,
    .battle_mons_hp_offset = 0x28,
    .battle_mons_stat_stages_offset = 0x18,
    .battler_party_indexes_offset = 0x24A6A,
    .battlers_count_offset = 0x24A68,
    .battle_type_flags_offset = 0x239F8,
    .battle_outcome_offset = 0x24D26,
    .battler_positions_offset = 0x24A72,
    .absent_battler_flags_offset = 0x24C0C,
    .battle_weather_offset = 0x24DB8,
    .side_statuses_offset = 0x24C7A,
    .side_statuses_stride = 2,
    .statuses3_offset = 0x24C98,
    .run_turn_actions_func_ptr = 0x080138F1,
    .battle_main_func_gba_address = 0x030042D4,
    .action_selection_func_ptr = 0x08012325,
    .battler_controller_funcs_gba_address = 0x03004330,
    .action_selection_cursor_gba_address = 0x02024E60,
    .move_selection_cursor_gba_address = 0x02024E64,
    .handle_input_choose_action_func_ptr = 0x0802C099,
    .handle_input_choose_move_func_ptr = 0x0802C68D,
    .controller_wait_for_string_func_ptr = 0x0802D90D,
    .main_struct_gba_address = 0x03001770,
    .main_in_battle_byte_offset = 0x43D,
    .main_in_battle_bit = 1,
    .save_block1_base_gba_address = 0x02025734,
    .save_block1_size = 44,
    .save_block1_pos_offset = 0x0,
    .save_block1_location_offset = 0x4,
    .save_block1_escape_warp_offset = 0x24,
    .pokemon_storage_base_gba_address = 0x020300A0,
    .pokemon_storage_size = 33744,
    .pc_box_current_offset = 0x0,
    .pc_box_mons_offset = 0x4,
    .pc_box_count = 14,
    .pc_box_slots = 30,
    .pc_box_mon_stride = 80,
    .pc_box_species_info_gba_address = 0x081FEBC0,
    .pc_box_species_dex_gba_address = 0x081FC4BE,
    .player_party_policy = PARTY_DISCOVERY_AUTHORITATIVE_STATIC,
    .live_battler_family = LIVE_BATTLER_FAMILY_VANILLA_GEN3,
    .live_battler_wild_single = true,
    .has_evs = true,
    .has_ivs = true,
};

/*
 * CONFIG_GHOST_GREY - gamedata/gen3/ghost_grey.json
 * Inherits: firered_rev0.json
 *
 * Evidence:
 *   - Values migrated unchanged from native/src/pokemon_reader.c CONFIG_GHOST_GREY at 3d0a0e4; no symbol or runtime evidence recorded.
 *   - app/src/main/assets/profiles/ghost_grey.json declares a HexManiacAdvance FireRed binary hack with no exact hash.
 *
 * Notes:
 *   PC storage layout is unverified for this build.
 *   In-place FireRed binary hack: inherits the FireRed party addresses but declares no gBattleMons,
 *   so battle readers fail closed. The enemy count keeps the legacy 0x24028 value: the PR #70
 *   correction to 0x2402A was applied only to layouts with symbol evidence.
 */
static const GameMemoryConfig CONFIG_GHOST_GREY = {
    .game_id = GAME_GHOST_GREY,
    .game_name = "Pokemon Ghost Grey",
    .player_party_offset = 0x24284,
    .player_party_count_offset = 0x24029,
    .enemy_party_offset = 0x2402C,
    .enemy_party_count_offset = 0x24028,
    .player_party_policy = PARTY_DISCOVERY_HEURISTIC,
    // Ghost Grey removes EVs
    .has_evs = false,
    // Ghost Grey removes IVs
    .has_ivs = false,
};

/*
 * CONFIG_RADICAL_RED - gamedata/gen3/radical_red.json
 * Inherits: firered_rev0.json
 *
 * Evidence:
 *   - Phase 0B sanitized static & 3-boot stability evidence: tools/rom-evidence/evidence/radical-red-4_10.json.
 *   - Exact ROM SHA-256 679d112cdfe699c2793d82c7e7999ac9dfca9e222ad5a85d4f8f1e457cd0283f (app/src/main/assets/profiles/radical_red.json).
 *   - DecryptBoxMon (0x0803f8f8..0x0803f940) and GetSubstruct (0x0803f940..0x0803f9a0) match Unbound FIXED_GAEM_UNENCRYPTED byte-for-byte.
 *   - SetSaveBlocksPointers (0x0804c058) patches ASLR to 0 (00210021); 3-boot rom_observe pins gSaveBlock1Ptr=0x0202552C and stable EWRAM party globals.
 *   - PC storage: CFRU 25-box x 30-slot x 58-byte 4-segment CompressedPokemon (DecompressPokemon 0x090b6924, gBoxPtrTable 0x09148930), docs/UNBOUND_PC_BOX_EVIDENCE.md.
 *   - 2-boot (jitter=0,60) party-loaded headless mGBA capture verifies production pokemon_read_player_party_gba (count=1, species=152, lv=5, HP=20/20, moves=[33,45], checksum_zero=true, ability_slot_known=false) and production pokemon_read_pc_box_gba (PC_BOX_AVAILABLE across all 25 boxes, current_box=0, gPokemonStoragePtr=0x02029314, 0 failed boxes, 0 phantom slots).
 *   - Battle UI & cursors: 2-boot (jitter=0,60) live capture via pokemon_read_battle_ui_gba (gBattleMainFunc 0x03004F84, gBattlerControllerFuncs 0x03004FE0, cursors 0x02023FF8/0x02023FFC, callbacks 0x08014041/0x080155C9/0x0802E439/0x0802EA11/0x08030611), docs/CFRU_LIVE_BATTLE_EVIDENCE.md.
 *   - 2-boot (jitter=0,60) live Route 1 wild-single capture (gBattleTypeFlags 0x4) complements the trainer-single capture (0xC), verifying both WILD_SINGLE and TRAINER_SINGLE through production battle & live-battler readers.
 *
 * Notes:
 *   Profile promotes isVerified=true and memoryLayoutVerified=true after 2-boot party-loaded runtime capture (tools/rom-evidence/evidence/radical-red-4_10.json).
 *   PC storage uses CFRU 25-box x 30-slot x 58-byte CompressedPokemon across 4 fixed EWRAM segments (0..18 @ 0x02029318, 19..21 @ 0x0203CB44, 22..23 @ 0x02027434, 24 @ 0x02024638).
 *   Battle globals: CFRU addresses shared with Unbound, verified by 2-boot (jitter=0,60) live trainer-single (0xC) and Route 1 wild-single (0x4) captures, docs/CFRU_LIVE_BATTLE_EVIDENCE.md. gEnemyPartyCount stays 0 in battle; the reader names an enemy and publishes live-battler snapshots only in those two captured Singles modes.
 *   Read-only Battle UI callbacks and action/move cursors are 2-boot verified; interactive controls stay false.
 *   storage_layout stays PKMN_STORAGE_CFRU_UNVERIFIED so ability slot and shiny state remain fail-closed (UNKNOWN) without Unbound-specific assumptions.
 */
static const GameMemoryConfig CONFIG_RADICAL_RED = {
    .game_id = GAME_RADICAL_RED,
    .game_name = "Pokemon Radical Red",
    .player_party_offset = 0x24284,
    .player_party_count_offset = 0x24029,
    .enemy_party_offset = 0x2402C,
    // gEnemyPartyCount is the byte immediately after gPlayerPartyCount (src/pokemon.c:59-60); 0x24028 is the linker's .ALIGN(4) padding byte.
    .enemy_party_count_offset = 0x2402A,
    .battle_mons_offset = 0x23BE4,
    .battle_mons_size = 88,
    .battle_mons_hp_offset = 0x28,
    .battle_mons_stat_stages_offset = 0x18,
    .battler_party_indexes_offset = 0x23BCE,
    .battlers_count_offset = 0x23BCC,
    .battle_type_flags_offset = 0x22B4C,
    .battle_outcome_offset = 0x23E8A,
    .battler_positions_offset = 0x23BD6,
    .absent_battler_flags_offset = 0x23D70,
    .battle_weather_offset = 0x23F1C,
    .side_statuses_offset = 0x23DDE,
    .side_statuses_stride = 2,
    .side_status_reflect_mask = 0x1,
    .side_status_light_screen_mask = 0x2,
    .statuses3_offset = 0x23DFC,
    .terrain_type_offset = 0x3E028,
    .battle_circus_flags_offset = 0x3E044,
    .new_bs_ptr_offset = 0x3E038,
    .run_turn_actions_func_ptr = 0x080155C9,
    .battle_main_func_gba_address = 0x03004F84,
    .action_selection_func_ptr = 0x08014041,
    .battler_controller_funcs_gba_address = 0x03004FE0,
    .action_selection_cursor_gba_address = 0x02023FF8,
    .move_selection_cursor_gba_address = 0x02023FFC,
    .handle_input_choose_action_func_ptr = 0x0802E439,
    .handle_input_choose_move_func_ptr = 0x0802EA11,
    .controller_wait_for_string_func_ptr = 0x08030611,
    .main_struct_gba_address = 0x030030F0,
    .main_in_battle_byte_offset = 0x439,
    .main_in_battle_bit = 1,
    .save_block1_ptr_gba_address = 0x03005008,
    .save_block1_base_gba_address = 0x0202552C,
    .save_block1_aslr_range = 4,
    // CFRU/FireRed extent for bounds only; not runtime-verified.
    .save_block1_size = 15720,
    .save_block1_pos_offset = 0x0,
    .save_block1_location_offset = 0x4,
    .save_block1_escape_warp_offset = 0x24,
    .location_max_map_group = 56,
    .pokemon_storage_ptr_gba_address = 0x03005010,
    .pokemon_storage_base_gba_address = 0x02029314,
    .pokemon_storage_aslr_range = 4,
    // currentBox header (4B) + segment 0 (19 boxes x 30 slots x 58B = 33060B).
    .pokemon_storage_size = 33064,
    .pc_box_current_offset = 0x0,
    .pc_box_mons_offset = 0x4,
    .pc_box_count = 25,
    .pc_box_slots = 30,
    .pc_box_mon_stride = 58,
    .pc_box_segment1_start_box = 19,
    .pc_box_segment1_gba_address = 0x0203CB44,
    .pc_box_segment2_start_box = 22,
    .pc_box_segment2_gba_address = 0x02027434,
    .pc_box_segment3_start_box = 24,
    .pc_box_segment3_gba_address = 0x02024638,
    .storage_layout = PKMN_STORAGE_CFRU_UNVERIFIED,
    .player_party_policy = PARTY_DISCOVERY_AUTHORITATIVE_STATIC,
    .battle_state_model = BATTLE_STATE_CFRU_CAPTURED,
    .battle_type_flags_wild_single = 0x4,
    .battle_type_flags_trainer_single = 0xC,
    .live_battler_family = LIVE_BATTLER_FAMILY_CFRU,
    .live_battler_wild_single = true,
    .live_battler_trainer_single = true,
    // Capstone: 0x090755B0 reads *gNewBS + 0x71 + battler.
    .new_bs_ability_override_offset = 0x71,
    // Capstone: 0x090855A8.
    .new_bs_gem_used_offset = 0xE7,
    .new_bs_gem_used_mask = 0x2,
    // Capstone: 0x0908D7BC.
    .new_bs_dynamax_timer_offset = 0x1A6,
    .has_evs = true,
    .has_ivs = true,
};

/*
 * CONFIG_HEART_AND_SOUL - gamedata/gen3/heart_and_soul_2_0_5.json
 *
 * Evidence:
 *   - Symbol table of the exact upstream build: PokemonHnS-Development/pokehns-expansion tag Release-v2.0.5 @ 1f42b74dff0e9fe942419845d040663dd829a973.
 *   - Build: make -j hns TOOLCHAIN=<arm-gnu-toolchain-13.2.rel1> (+ make BUILD=hns syms); ARM7TDMI, -mabi=apcs-gnu, -mthumb -mthumb-interop, -O2.
 *   - Official release ROM SHA-256 edf76ecf2a1c23a65c62ab63b1c0e775965978c81baeed20e249e96b3417679b; party group, gMain and IWRAM pointers runtime-verified in the bundled mGBA core.
 *   - docs/HNS_2_0_5_COMPATIBILITY_EVIDENCE.md sections 11.5, 11.6 and 14.
 *   - BattlePokemon / live battle ABI: native/src/hns_battle_pokemon_layout_gen.h and hns_live_battle_layout_gen.h (generated from the pinned source).
 *   - PC storage ABI & 2-boot runtime verification: docs/HNS_2_0_5_PC_BOX_EVIDENCE.md and tools/rom-evidence/evidence/hns-2_0_5-pc-box.json (SetSaveBlocksPointers 0x0817bdd4, MoveSaveBlocks_ResetHeap 0x0817bf2c, StorageGetCurrentBox 0x081db52c, GetBoxedMonPtr 0x081db774).
 *
 * Notes:
 *   PC boxes enabled: gPokemonStoragePtr (IWRAM 0x030041DC) -> gPokemonStorage (EWRAM 0x02009EC4, 128-byte ASLR window, sizeof(PokemonStorage)=0x8560, currentBox +0x00, boxes +0x04, 14x30x80B Expansion BoxPokemon).
 *   Deliberately a root config (no base): every value is pinned from this exact build, and inheriting
 *   vanilla Emerald values would let an Emerald edit silently change an exact-build layout.
 *
 *   Symbol                     absolute GBA address   size
 *     gBattleTypeFlags         0x020000AC             4
 *     gBattlersCount           0x020000B0             1
 *     gBattleOutcome           0x0200012C             1
 *     gBattlerPartyIndexes     0x02000144             8
 *     gBattlerPositions        0x02000238             4
 *     gAbsentBattlerFlags      0x0200030A             1
 *     gBattleControllerExec... 0x020002F4             4
 *     gBattleMons              0x02000420             0x220 (4 battlers x 136 bytes)
 *     gSaveblock3              0x0200921C             0x34 (source build; release ROM 0x02009218)
 *     gSaveblock1              0x020124A4             0x3E10 (release ROM literal at 0x0817be10; source build 0x020124A8; 15760-byte block + 128-byte window)
 *     gSaveBlock1Ptr           0x030041D8             4   (IWRAM; release ROM value, see below)
 *     gSaveBlock3Ptr           0x03000178             4   (IWRAM)
 *     gMain                    0x03005BD8             0x43C (IWRAM)
 *
 *   Release-ROM party group (used below): gPlayerPartyCount 0x020342A4, gEnemyPartyCount 0x020342A5,
 *   gEnemyParty 0x020342B4, gPlayerParty 0x02034764. A from-source make hns build reports the party
 *   group 4 bytes higher and gMain 0x18 lower; reading the release ROM at those compiled addresses
 *   yields a shifted party, an empty enemy party and a permanently-clear in-battle flag.
 *
 *   IWRAM note: a from-source build places gSaveBlock1Ptr at 0x030041C0, but the official 2.0.5
 *   release binary uses 0x030041D8: gSaveBlock1Ptr, gSaveBlock2Ptr and gPokemonStoragePtr were found
 *   as three adjacent words holding base+88 for the compiled gSaveblock1/gSaveblock2/gPokemonStorage
 *   EWRAM bases, pinning the IWRAM triple at 0x030041D4/0x030041D8/0x030041DC.
 *
 *   Struct layout (DWARF-probed with the same headers and flags, not host sizeof): BoxPokemon 80,
 *   Pokemon 100, BattlePokemon 136, ChallengeSettings 32, SaveBlock1 15760. Coords16 is 4-aligned
 *   under -mabi=apcs-gnu, so SaveBlock1.pos is at 0x04 because 2.0.5 added u16 saveVersion at 0x00.
 *   BattlePokemon: statStages 0x18, ability 0x20, types 0x22, pp 0x25, hp 0x2A, level 0x2C,
 *   maxHP 0x2E, item 0x30, status1 0x50.
 *
 *   gMain.inBattle is set by CB2_InitBattleInternal() once battle data is prepared and cleared by
 *   ReturnFromBattleToOverworld()/FreeRestoreBattleData(), so it is the authoritative "the engine
 *   owns a battle" signal that gBattleMons[0].species is not.
 *
 *   The previous H&S offsets were stale (they matched neither the tagged source nor the compiled
 *   image), and gBattlerPartyIndexes was being read as gBattleMons - 24, wrong by 732 bytes on 2.0.5.
 */
static const GameMemoryConfig CONFIG_HEART_AND_SOUL = {
    .game_id = GAME_HEART_AND_SOUL,
    .game_name = "Pokemon Heart & Soul",
    .player_party_offset = 0x34764,
    .player_party_count_offset = 0x342A4,
    .enemy_party_offset = 0x342B4,
    .enemy_party_count_offset = 0x342A5,
    .battle_mons_offset = 0x420,
    .battle_mons_size = 136,
    .battle_mons_hp_offset = 0x2A,
    .battle_mons_stat_stages_offset = 0x18,
    // Live BattlePokemon observation: generated ABI table macros, so the production layout and the source-check evidence cannot drift apart without failing to compile (cross-checked at runtime by battle_pokemon_layout_matches_pinned_abi).
    .battle_mons_ability_offset = HNS_BATTLE_POKEMON_ABILITY_OFFSET,
    .battle_mons_ability_size = HNS_BATTLE_POKEMON_ABILITY_SIZE,
    .battle_mons_types_offset = HNS_BATTLE_POKEMON_TYPES_OFFSET,
    .battle_mons_type_count = HNS_BATTLE_POKEMON_TYPE_COUNT,
    .battle_mons_type_width = HNS_BATTLE_POKEMON_TYPE_ELEMENT_SIZE,
    .battle_mons_item_offset = HNS_BATTLE_POKEMON_ITEM_OFFSET,
    .battle_mons_item_size = HNS_BATTLE_POKEMON_ITEM_SIZE,
    .battle_mons_attack_offset = HNS_BATTLE_POKEMON_ATTACK_OFFSET,
    .battle_mons_attack_size = HNS_BATTLE_POKEMON_ATTACK_SIZE,
    .battle_mons_defense_offset = HNS_BATTLE_POKEMON_DEFENSE_OFFSET,
    .battle_mons_defense_size = HNS_BATTLE_POKEMON_DEFENSE_SIZE,
    .battle_mons_speed_offset = HNS_BATTLE_POKEMON_SPEED_OFFSET,
    .battle_mons_speed_size = HNS_BATTLE_POKEMON_SPEED_SIZE,
    .battle_mons_spattack_offset = HNS_BATTLE_POKEMON_SPATTACK_OFFSET,
    .battle_mons_spattack_size = HNS_BATTLE_POKEMON_SPATTACK_SIZE,
    .battle_mons_spdefense_offset = HNS_BATTLE_POKEMON_SPDEFENSE_OFFSET,
    .battle_mons_spdefense_size = HNS_BATTLE_POKEMON_SPDEFENSE_SIZE,
    // Gap C4e live damage operands, all from the generated live-battle ABI table.
    .battle_mons_max_hp_offset = HNS_LIVE_BP_MAX_HP_OFFSET,
    .battle_mons_status_offset = HNS_LIVE_BP_STATUS_OFFSET,
    .battle_mons_personality_offset = HNS_LIVE_BP_PERSONALITY_OFFSET,
    .battle_mons_personality_size = HNS_LIVE_BP_PERSONALITY_SIZE,
    .battle_mons_volatiles_offset = HNS_LIVE_BP_VOLATILES_OFFSET,
    .battle_mons_volatile_electrified_bit = HNS_LIVE_BP_VOLATILE_ELECTRIFIED_BIT,
    .battle_mons_volatile_glaive_rush_bit = HNS_LIVE_BP_VOLATILE_GLAIVE_RUSH_BIT,
    .battle_mons_volatile_minimize_bit = HNS_LIVE_BP_VOLATILE_MINIMIZE_BIT,
    .battle_mons_volatile_semi_invulnerable_bit = HNS_LIVE_BP_VOLATILE_SEMI_INVULNERABLE_BIT,
    .battle_mons_volatile_semi_invulnerable_width = HNS_LIVE_BP_VOLATILE_SEMI_INVULNERABLE_WIDTH,
    .battle_mons_volatile_charge_timer_bit = HNS_LIVE_BP_VOLATILE_CHARGE_TIMER_BIT,
    .battle_mons_volatile_charge_timer_width = HNS_LIVE_BP_VOLATILE_CHARGE_TIMER_WIDTH,
    .battle_mons_volatile_tar_shot_bit = HNS_LIVE_BP_VOLATILE_TAR_SHOT_BIT,
    .battle_mons_volatile_foresight_bit = HNS_LIVE_BP_VOLATILE_FORESIGHT_BIT,
    .battle_mons_volatile_miracle_eye_bit = HNS_LIVE_BP_VOLATILE_MIRACLE_EYE_BIT,
    .battle_mons_volatile_root_bit = HNS_LIVE_BP_VOLATILE_ROOT_BIT,
    .battle_mons_volatile_smack_down_bit = HNS_LIVE_BP_VOLATILE_SMACK_DOWN_BIT,
    .battle_mons_volatile_telekinesis_bit = HNS_LIVE_BP_VOLATILE_TELEKINESIS_BIT,
    .battle_mons_volatile_magnet_rise_bit = HNS_LIVE_BP_VOLATILE_MAGNET_RISE_BIT,
    .battle_mons_volatile_gastro_acid_bit = HNS_LIVE_BP_VOLATILE_GASTRO_ACID_BIT,
    .battle_mons_volatile_roost_active_bit = HNS_LIVE_BP_VOLATILE_ROOST_ACTIVE_BIT,
    .battle_mons_volatile_substitute_bit = HNS_LIVE_BP_VOLATILE_SUBSTITUTE_BIT,
    .battle_mons_volatile_endured_bit = HNS_LIVE_BP_VOLATILE_ENDURED_BIT,
    .battle_mons_volatile_slow_start_timer_bit = HNS_LIVE_BP_VOLATILE_SLOW_START_TIMER_BIT,
    .battle_mons_volatile_slow_start_timer_width = HNS_LIVE_BP_VOLATILE_SLOW_START_TIMER_WIDTH,
    .battle_mons_volatile_flash_fire_boosted_bit = HNS_LIVE_BP_VOLATILE_FLASH_FIRE_BOOSTED_BIT,
    .battle_mons_volatile_transformed_bit = HNS_LIVE_BP_VOLATILE_TRANSFORMED_BIT,
    .battle_mons_volatile_booster_energy_activated_bit = HNS_LIVE_BP_VOLATILE_BOOSTER_ENERGY_ACTIVATED_BIT,
    .battle_mons_volatile_paradox_boosted_stat_bit = HNS_LIVE_BP_VOLATILE_PARADOX_BOOSTED_STAT_BIT,
    .battle_mons_volatile_paradox_boosted_stat_width = HNS_LIVE_BP_VOLATILE_PARADOX_BOOSTED_STAT_WIDTH,
    .battle_mons_volatile_vessel_of_ruin_bit = HNS_LIVE_BP_VOLATILE_VESSEL_OF_RUIN_BIT,
    .battle_mons_volatile_sword_of_ruin_bit = HNS_LIVE_BP_VOLATILE_SWORD_OF_RUIN_BIT,
    .battle_mons_volatile_tablets_of_ruin_bit = HNS_LIVE_BP_VOLATILE_TABLETS_OF_RUIN_BIT,
    .battle_mons_volatile_beads_of_ruin_bit = HNS_LIVE_BP_VOLATILE_BEADS_OF_RUIN_BIT,
    .battle_mons_volatile_embargo_bit = HNS_LIVE_BP_VOLATILE_EMBARGO_BIT,
    .battle_mons_volatile_metronome_item_counter_bit = HNS_LIVE_BP_VOLATILE_METRONOME_ITEM_COUNTER_BIT,
    .battle_mons_volatile_metronome_item_counter_width = HNS_LIVE_BP_VOLATILE_METRONOME_ITEM_COUNTER_WIDTH,
    .battle_mons_volatile_transformed_mon_species_bit = HNS_LIVE_BP_VOLATILE_TRANSFORMED_MON_SPECIES_BIT,
    .battle_mons_volatile_transformed_mon_species_width = HNS_LIVE_BP_VOLATILE_TRANSFORMED_MON_SPECIES_WIDTH,
    .save_block1_flags_offset = 0x198C,
    .save_block1_badges_offset = 0x1A98,
    .battler_party_indexes_offset = 0x144,
    .battlers_count_offset = 0xB0,
    .battle_type_flags_offset = 0xAC,
    .battle_outcome_offset = 0x12C,
    .battler_positions_offset = 0x238,
    .absent_battler_flags_offset = 0x30A,
    // gFieldStatuses is 0x020002E8 on the official release ROM (artifacts-default/pokehns.map); 0x020002F4 there is gBattleControllerExecFlags. Runtime transitions via runtime_battle_probe verify 0x2E8.
    .field_statuses_offset = 0x2E8,
    // Generated from the pinned battle.h.
    .field_status_ion_deluge_mask = HNS_STATUS_FIELD_ION_DELUGE,
    // Gap C4e: gBattleWeather 0x02000390 and gSideStatuses 0x02000324 in pokehns-release.elf and the from-source build; runtime-verified (compatibility evidence section 14).
    .battle_weather_offset = 0x390,
    .side_statuses_offset = 0x324,
    // sizeof(u32)
    .side_statuses_stride = 4,
    // SIDE_STATUS_REFLECT (1u << 0)
    .side_status_reflect_mask = 0x1,
    // SIDE_STATUS_LIGHTSCREEN (1u << 1)
    .side_status_light_screen_mask = 0x2,
    // gBattleStruct is a POINTER to the heap-allocated battle struct, read afresh each observation and required to point inside EWRAM before any byte is dereferenced.
    .battle_struct_ptr_offset = 0xB4,
    .battle_struct_gimmick_offset = HNS_LIVE_BATTLE_STRUCT_GIMMICK_OFFSET,
    .battle_struct_event_state_offset = HNS_LIVE_BATTLE_STRUCT_EVENT_STATE_OFFSET,
    .event_state_switch_in_bit = HNS_LIVE_EVENT_STATE_SWITCH_IN_BIT,
    .event_state_switch_in_width = HNS_LIVE_EVENT_STATE_SWITCH_IN_WIDTH,
    .battle_struct_battler_state_offset = HNS_LIVE_BATTLE_STRUCT_BATTLER_STATE_OFFSET,
    .battler_state_size = HNS_LIVE_BATTLER_STATE_SIZE,
    .battler_state_switch_in_bit = HNS_LIVE_BATTLER_STATE_SWITCH_IN_BIT,
    .battler_state_is_first_turn_bit = HNS_LIVE_BATTLER_STATE_IS_FIRST_TURN_BIT,
    .battler_state_is_first_turn_width = HNS_LIVE_BATTLER_STATE_IS_FIRST_TURN_WIDTH,
    .battle_gimmick_usable_offset = HNS_LIVE_BATTLE_GIMMICK_USABLE_OFFSET,
    .battle_gimmick_player_select_offset = HNS_LIVE_BATTLE_GIMMICK_PLAYER_SELECT_OFFSET,
    .battle_struct_supreme_overlord_counter_offset = HNS_LIVE_BATTLE_STRUCT_SUPREME_OVERLORD_COUNTER_OFFSET,
    .supreme_overlord_counter_stride = HNS_LIVE_SUPREME_OVERLORD_COUNTER_STRIDE,
    .supreme_overlord_counter_count = HNS_LIVE_SUPREME_OVERLORD_COUNTER_COUNT,
    .battle_gimmick_dynamax_value = HNS_LIVE_GIMMICK_DYNAMAX_VALUE,
    .battle_action_use_move_value = HNS_LIVE_B_ACTION_USE_MOVE,
    .battle_action_exec_script_value = HNS_LIVE_B_ACTION_EXEC_SCRIPT,
    .battle_current_move_gba_address = HNS_LIVE_GCURRENTMOVE_GBA_ADDRESS,
    .run_turn_actions_func_ptr = HNS_LIVE_RUN_TURN_ACTIONS_FUNC_PTR,
    .battle_main_cb1_func_ptr = HNS_LIVE_BATTLE_MAIN_CB1_FUNC_PTR,
    .battle_main_cb1_offset = HNS_LIVE_MAIN_CALLBACK1_OFFSET,
    .battle_turn_action_number_gba_address = HNS_LIVE_GCURRENTTURNACTIONNUMBER_GBA_ADDRESS,
    .battle_actions_by_turn_order_gba_address = HNS_LIVE_GACTIONSBYTURNORDER_GBA_ADDRESS,
    .battle_battler_by_turn_order_gba_address = HNS_LIVE_GBATTLERBYTURNORDER_GBA_ADDRESS,
    .battle_current_action_func_id_gba_address = HNS_LIVE_GCURRENTACTIONFUNCID_GBA_ADDRESS,
    .battle_battler_attacker_gba_address = HNS_LIVE_GBATTLERATTACKER_GBA_ADDRESS,
    .battle_battlers_count_gba_address = HNS_LIVE_GBATTLERSCOUNT_GBA_ADDRESS,
    .max_battlers_count = HNS_LIVE_MAX_BATTLERS_COUNT,
    .switch_in_events_count = HNS_LIVE_SWITCH_IN_EVENTS_COUNT,
    .battle_main_func_gba_address = HNS_LIVE_BATTLE_MAIN_FUNC_GBA_ADDRESS,
    .action_selection_func_ptr = HNS_LIVE_ACTION_SELECTION_FUNC_PTR,
    .battler_controller_funcs_gba_address = HNS_LIVE_GBATTLERCONTROLLERFUNCS_GBA_ADDRESS,
    .action_selection_cursor_gba_address = HNS_LIVE_GACTIONSELECTIONCURSOR_GBA_ADDRESS,
    .move_selection_cursor_gba_address = HNS_LIVE_GMOVESELECTIONCURSOR_GBA_ADDRESS,
    .handle_input_choose_action_func_ptr = HNS_LIVE_HANDLEINPUTCHOOSEACTION_FUNC_PTR,
    .handle_input_choose_move_func_ptr = HNS_LIVE_HANDLEINPUTCHOOSEMOVE_FUNC_PTR,
    .handle_input_choose_target_func_ptr = HNS_LIVE_HANDLEINPUTCHOOSETARGET_FUNC_PTR,
    .controller_wait_for_string_func_ptr = HNS_LIVE_CONTROLLER_WAITFORSTRING_FUNC_PTR,
    .battle_gimmick_active_offset = HNS_LIVE_BATTLE_GIMMICK_ACTIVE_OFFSET,
    .battle_gimmick_side_stride = HNS_LIVE_BATTLE_GIMMICK_PARTY_COUNT,
    .battle_gimmick_party_count = HNS_LIVE_BATTLE_GIMMICK_PARTY_COUNT,
    .battle_gimmick_count = HNS_LIVE_BATTLE_GIMMICK_COUNT,
    .battle_struct_party_state_offset = HNS_LIVE_BATTLE_STRUCT_PARTY_STATE_OFFSET,
    .party_state_entry_size = HNS_LIVE_PARTY_STATE_SIZE,
    .party_state_side_stride = HNS_LIVE_BATTLE_PARTY_STATE_SIDE_STRIDE,
    .party_state_side_count = HNS_LIVE_BATTLE_PARTY_STATE_SIDE_COUNT,
    .party_state_party_count = HNS_LIVE_BATTLE_PARTY_STATE_PARTY_COUNT,
    .party_state_ate_berry_bit = HNS_LIVE_PARTY_STATE_ATE_BERRY_BIT,
    // gMain (IWRAM, 0x43C bytes); inBattle is in the byte at +0x439 (DWARF DW_AT_data_bit_offset 8649).
    .main_struct_gba_address = 0x03005BD8,
    .main_in_battle_byte_offset = 0x439,
    .main_in_battle_bit = 1,
    .save_block1_ptr_gba_address = 0x030041D8,
    // Official release ROM gSaveblock1 literal at 0x0817be10 (0x020124A4, 4 bytes below plain make hns 0x020124A8); the 128-byte window covers all ASLR offsets 0..124.
    .save_block1_base_gba_address = 0x020124A4,
    .save_block1_aslr_range = 128,
    .save_block1_size = 15760,
    .save_block1_pos_offset = 0x4,
    .save_block1_location_offset = 0x8,
    .save_block1_escape_warp_offset = 0x28,
    // SaveBlock3 (ChallengeSettings): gSaveBlock3Ptr runtime-verified at 0x03000178 holding 0x02009218 (4 below the from-source 0x0200921C). The reader requires the pointer VALUE to equal this base exactly.
    .save_block3_ptr_gba_address = 0x03000178,
    .save_block3_base_gba_address = 0x02009218,
    // gPokemonStoragePtr (IWRAM); verified in release ROM SetSaveBlocksPointers (0x0817bdf8), StorageGetCurrentBox (0x081db52c), GetBoxedMonPtr (0x081db7a4), and 2-boot headless mGBA runtime probe.
    .pokemon_storage_ptr_gba_address = 0x030041DC,
    // Release ROM gPokemonStorage EWRAM base (0x02009EC4 at 0x0817be14, 4 bytes below plain make hns 0x02009EC8).
    .pokemon_storage_base_gba_address = 0x02009EC4,
    .pokemon_storage_aslr_range = 128,
    // sizeof(struct PokemonStorage) = 34144 bytes (currentBox + 14x30x80B boxes + names + wallpapers + 4 fusions); verified in Release-v2.0.5 ELF and release ROM MoveSaveBlocks_ResetHeap (0x0817bf2c).
    .pokemon_storage_size = 34144,
    .pc_box_current_offset = 0x0,
    .pc_box_mons_offset = 0x4,
    .pc_box_count = 14,
    .pc_box_slots = 30,
    .pc_box_mon_stride = 80,
    .storage_layout = PKMN_STORAGE_EXPANSION,
    .player_party_policy = PARTY_DISCOVERY_AUTHORITATIVE_STATIC,
    .has_evs = true,
    .has_ivs = true,
};

/*
 * CONFIG_UNBOUND - gamedata/gen3/unbound.json
 * Inherits: firered_rev0.json
 *
 * Evidence:
 *   - Party: exact-ROM getters and observed count/base/100-byte stride, docs/UNBOUND_PARTY_LAYOUT_EVIDENCE.md.
 *   - Battle globals: exact-candidate globals, docs/UNBOUND_BATTLE_TRAINER_EVIDENCE.md (Production implications).
 *   - Battle lifecycle and BattlePokemon layout: docs/UNBOUND_BATTLE_LIFECYCLE_EVIDENCE.md.
 *   - SaveBlock1: fixed base, the pointer must match exactly, docs/UNBOUND_LOCATION_EVIDENCE.md.
 *   - PC storage: CFRU 25-box x 30-slot x 58-byte 4-segment CompressedPokemon (DecompressPokemon 0x08a0478c, gBoxPtrTable 0x08a6cb2c), docs/UNBOUND_PC_BOX_EVIDENCE.md.
 *   - Battle UI & cursors: 2-boot (jitter=0,60) live capture via pokemon_read_battle_ui_gba (gBattleMainFunc 0x03004F84, gBattlerControllerFuncs 0x03004FE0, cursors 0x02023FF8/0x02023FFC, callbacks 0x08014041/0x080155C9/0x0802E439/0x0802EA11/0x08030611), docs/CFRU_LIVE_BATTLE_EVIDENCE.md.
 *   - Exact ROM SHA-256 7aa25bbf568f7cfcf6ee1cf2e9e6ff637350b3d0705c2375cabb6baa7d9739f7 (app/src/main/assets/profiles/unbound.json).
 *
 * Notes:
 *   PC storage uses CFRU 25-box x 30-slot x 58-byte CompressedPokemon across 4 fixed EWRAM segments (0..18 @ 0x02029318, 19..21 @ 0x0203CB44, 22..23 @ 0x02027434, 24 @ 0x02024638).
 *   CFRU on FireRed: player party, party counts, BattlePokemon size (0x58), hp (+0x28) and statStages
 *   (+0x18) are inherited unchanged from firered_rev0. Unbound's +0x18 is type3; stages 1..7 are at
 *   +0x19..0x1F. The enemy count byte stays zero; only mapped opponent battlers establish occupancy.
 *   Read-only Battle UI callbacks and action/move cursors are 2-boot verified; interactive controls stay false.
 */
static const GameMemoryConfig CONFIG_UNBOUND = {
    .game_id = GAME_UNBOUND,
    .game_name = "Pokemon Unbound",
    .player_party_offset = 0x24284,
    .player_party_count_offset = 0x24029,
    .enemy_party_offset = 0x2402C,
    // gEnemyPartyCount is the byte immediately after gPlayerPartyCount (src/pokemon.c:59-60); 0x24028 is the linker's .ALIGN(4) padding byte.
    .enemy_party_count_offset = 0x2402A,
    .battle_mons_offset = 0x23BE4,
    .battle_mons_size = 88,
    .battle_mons_hp_offset = 0x28,
    .battle_mons_stat_stages_offset = 0x18,
    .battler_party_indexes_offset = 0x23BCE,
    .battlers_count_offset = 0x23BCC,
    .battle_type_flags_offset = 0x22B4C,
    .battle_outcome_offset = 0x23E8A,
    .battler_positions_offset = 0x23BD6,
    .absent_battler_flags_offset = 0x23D70,
    .battle_weather_offset = 0x23F1C,
    .side_statuses_offset = 0x23DDE,
    .side_statuses_stride = 2,
    .side_status_reflect_mask = 0x1,
    .side_status_light_screen_mask = 0x2,
    .statuses3_offset = 0x23DFC,
    .terrain_type_offset = 0x3E028,
    .battle_circus_flags_offset = 0x3E044,
    .new_bs_ptr_offset = 0x3E038,
    .run_turn_actions_func_ptr = 0x080155C9,
    .battle_main_func_gba_address = 0x03004F84,
    .action_selection_func_ptr = 0x08014041,
    .battler_controller_funcs_gba_address = 0x03004FE0,
    .action_selection_cursor_gba_address = 0x02023FF8,
    .move_selection_cursor_gba_address = 0x02023FFC,
    .handle_input_choose_action_func_ptr = 0x0802E439,
    .handle_input_choose_move_func_ptr = 0x0802EA11,
    .controller_wait_for_string_func_ptr = 0x08030611,
    .main_struct_gba_address = 0x030030F0,
    .main_in_battle_byte_offset = 0x439,
    .main_in_battle_bit = 1,
    .save_block1_ptr_gba_address = 0x03005008,
    .save_block1_base_gba_address = 0x0202552C,
    .save_block1_aslr_range = 4,
    // CFRU/FireRed extent for bounds only; not runtime-verified.
    .save_block1_size = 15720,
    .save_block1_pos_offset = 0x0,
    .save_block1_location_offset = 0x4,
    .save_block1_escape_warp_offset = 0x24,
    .location_max_map_group = 56,
    .pokemon_storage_ptr_gba_address = 0x03005010,
    .pokemon_storage_base_gba_address = 0x02029314,
    .pokemon_storage_aslr_range = 4,
    // currentBox header (4B) + segment 0 (19 boxes x 30 slots x 58B = 33060B).
    .pokemon_storage_size = 33064,
    .pc_box_current_offset = 0x0,
    .pc_box_mons_offset = 0x4,
    .pc_box_count = 25,
    .pc_box_slots = 30,
    .pc_box_mon_stride = 58,
    .pc_box_segment1_start_box = 19,
    .pc_box_segment1_gba_address = 0x0203CB44,
    .pc_box_segment2_start_box = 22,
    .pc_box_segment2_gba_address = 0x02027434,
    .pc_box_segment3_start_box = 24,
    .pc_box_segment3_gba_address = 0x02024638,
    .storage_layout = PKMN_STORAGE_CFRU,
    .player_party_policy = PARTY_DISCOVERY_AUTHORITATIVE_STATIC,
    .battle_state_model = BATTLE_STATE_CFRU_CAPTURED,
    .battle_type_flags_wild_single = 0x4,
    .battle_type_flags_two_opponents = 0x20000D,
    .battle_outcome_is_diagnostic = true,
    .live_battler_family = LIVE_BATTLER_FAMILY_CFRU,
    .live_battler_wild_single = true,
    // Capstone: 0x089C2B4C reads *gNewBS + 0x7C + battler.
    .new_bs_ability_override_offset = 0x7C,
    // Capstone: 0x089D23C0.
    .new_bs_gem_used_offset = 0x105,
    .new_bs_gem_used_mask = 0x80,
    // Capstone: 0x089D9EDC.
    .new_bs_dynamax_timer_offset = 0x1EA,
    .has_evs = true,
    .has_ivs = true,
};

/*
 * CONFIG_ROWE_2_1_9_1 - gamedata/gen3/rowe_2_1_9_1.json
 *
 * Evidence:
 *   - Exact-release ROM identity: Pokemon R.O.W.E. v2.1.9.1 Experimental, 33,554,432 bytes, CRC32 ad252fd3, SHA-256 fdf6a69e9556efd4b7ff96829c0fba85072e6d91c3ec96faed744765c4a772d3 (tools/rom-evidence/evidence/patch-identity.json).
 *   - docs/ROWE_2_1_9_1_RELEASE_EVIDENCE.md: embedded symbols gPlayerPartyCount 0x02025125, gPlayerParty 0x02025128, gEnemyParty 0x020252F0, gSaveBlock1Ptr 0x03004AFC, gMain 0x03002B90, gBattleTypeFlags 0x02024B6C, gBattlersCount 0x02024BF8, gBattlerPartyIndexes 0x02024BFA, gBattleMons 0x02024C10, gAbsentBattlerFlags 0x02024DBD, gBattleOutcome 0x02024F32, gActionSelectionCursor 0x020250B4, gMoveSelectionCursor 0x020250B8, gBattlerControllerFuncs 0x03004AD0.
 *   - docs/ROWE_2_1_9_1_PARTY_LAYOUT_EVIDENCE.md and docs/ROWE_PLAYER_PARTY_ADAPTER_DESIGN.md: packed 76-byte unencrypted party layout (6 slots, 456 bytes), five-read coherence protocol via rowe_raw_read_player_party.
 *   - docs/ROWE_LIVE_BATTLE_AND_LOCATION_EVIDENCE.md and tools/rom-evidence/evidence/rowe-phase0-runtime.json: SetSaveBlocksPointers (0x080b2c40) and MoveSaveBlocks_ResetHeap (0x080b2c90) pin gSaveblock1 0x0202642C (size 0x35F0) and gPokemonStoragePtr 0x03004B04 -> gPokemonStorage 0x02029A9C (size 0x80D0, ASLR mask 0x7C / range 128); GetBoxMonDataAt (0x08121b74) and GetBoxMonData (0x0809b120) pin 21 boxes x 30 slots x 52-byte BoxPokemon at +4; verified across 2 jittered boots.
 *   - docs/ROWE_LIVE_BATTLE_AND_LOCATION_EVIDENCE.md: 2-boot jittered wild battle, full non-KO turn (gCurrentTurnActionNumber 0x02024C0E [0,1,2] vs gAbsentBattlerFlags 0x02024DBD [0]), opponent KO (outcome 0->1), RUN teardown (outcome 0->4, gMain.inBattle 2->0), 96-byte BattlePokemon (species:11 at +0x00, hp +0x2A, personality +0x4C, otId +0x58), gBattlerPositions 0x02024C02, gBattleMainFunc 0x03004A64 (HandleTurnActionSelectionState 0x08040E49, RunTurnActions 0x080433C1), HandleInputChooseAction 0x08075791, HandleInputChooseMove 0x080760B1, and CompleteOnInactiveTextPrinter 0x08077EF5.
 *
 * Notes:
 *   Deliberately a root config (no base): R.O.W.E. v2.1.9.1 uses a packed 76-byte unencrypted
 *   party layout (PKMN_STORAGE_ROWE_76) and a 52-byte BoxPokemon PC layout that are
 *   binary-incompatible with the legacy 100-byte / 80-byte Gen III encrypted parsers.
 *   gEnemyPartyCount (0x02025126) remains 0 during wild battles and stays deliberately undeclared;
 *   enemy party reads publish mapped, PID+OTID-verified opponent battlers through read_rowe_enemy_party.
 */
static const GameMemoryConfig CONFIG_ROWE_2_1_9_1 = {
    .game_id = GAME_ROWE_2_1_9_1,
    .game_name = "Pokemon R.O.W.E. v2.1.9.1",
    // gPlayerParty (6 x 76-byte packed slots = 456 bytes; 0x02025128)
    .player_party_offset = 0x25128,
    // gPlayerPartyCount (u8, 0..6; 0x02025125)
    .player_party_count_offset = 0x25125,
    // gEnemyParty (6 x 76-byte packed slots = 456 bytes; 0x020252F0)
    .enemy_party_offset = 0x252F0,
    // gBattleMons[4] (4 x 96-byte struct BattlePokemon with species:11 at +0x00; 0x02024C10)
    .battle_mons_offset = 0x24C10,
    .battle_mons_size = 96,
    .battle_mons_hp_offset = 0x2A,
    .battle_mons_stat_stages_offset = 0x18,
    // gBattlerPartyIndexes[4] (4 x u16; 0x02024BFA)
    .battler_party_indexes_offset = 0x24BFA,
    // gBattlersCount (u8; 0x02024BF8)
    .battlers_count_offset = 0x24BF8,
    // gBattleTypeFlags (u32; 0x02024B6C)
    .battle_type_flags_offset = 0x24B6C,
    // gBattleOutcome (u8; 0x02024F32)
    .battle_outcome_offset = 0x24F32,
    // gBattlerPositions[4] (4 x u8; 0x02024C02, verified via BattleInit 0x08033684 and 2-boot live probe)
    .battler_positions_offset = 0x24C02,
    // gAbsentBattlerFlags (u8; 0x02024DBD, embedded symbol, 0 throughout non-KO turn)
    .absent_battler_flags_offset = 0x24DBD,
    // gFieldStatuses (u32; 0x02025108, 122 ROM hits, verified via InitBattle 0x0803F078 & Terrain 0x080378A2)
    .field_statuses_offset = 0x25108,
    // gBattleWeather (u16; 0x02024FD4, 74 ROM hits, verified via TryChangeWeather 0x0804B318 & sWeatherTable 0x0842C726)
    .battle_weather_offset = 0x24FD4,
    // gSideStatuses[2] (2 x u32 stride 4; 0x02024E34, 96 ROM hits, 2-boot live verified)
    .side_statuses_offset = 0x24E34,
    .side_statuses_stride = 4,
    .side_status_reflect_mask = 0x1,
    .side_status_light_screen_mask = 0x2,
    // gStatuses3[4] (4 x u32; 0x02024E64, 155 ROM hits, 2-boot live verified)
    .statuses3_offset = 0x24E64,
    // gStatuses4[4] (4 x u32; 0x02024E74, 9 ROM hits, 2-boot live verified)
    .statuses4_offset = 0x24E74,
    // RunTurnActions (Thumb pointer; 2-boot live verified during Turn 1 execution)
    .run_turn_actions_func_ptr = 0x080433C1,
    // gBattleMainFunc in IWRAM (verified via 0x0803ce00 and 2-boot live battle)
    .battle_main_func_gba_address = 0x03004A64,
    // HandleTurnActionSelectionState (Thumb pointer; 2-boot live verified)
    .action_selection_func_ptr = 0x08040E49,
    // gBattlerControllerFuncs[4] in IWRAM (embedded symbol 0x03004ad0)
    .battler_controller_funcs_gba_address = 0x03004AD0,
    // gActionSelectionCursor[4] in EWRAM (embedded symbol 0x020250b4; transitions [0,1,3,2,0])
    .action_selection_cursor_gba_address = 0x020250B4,
    // gMoveSelectionCursor[4] in EWRAM (embedded symbol 0x020250b8; transitions [0,1,0])
    .move_selection_cursor_gba_address = 0x020250B8,
    // HandleInputChooseAction (Thumb pointer; 2-boot live verified)
    .handle_input_choose_action_func_ptr = 0x08075791,
    // HandleInputChooseMove (Thumb pointer; 2-boot live verified)
    .handle_input_choose_move_func_ptr = 0x080760B1,
    // CompleteOnInactiveTextPrinter / Controller_WaitForString (Thumb pointer; 2-boot live verified)
    .controller_wait_for_string_func_ptr = 0x08077EF5,
    // gMain in IWRAM (embedded symbol 0x03002b90)
    .main_struct_gba_address = 0x03002B90,
    .main_in_battle_byte_offset = 0x439,
    .main_in_battle_bit = 1,
    // gSaveBlock1Ptr in IWRAM (embedded symbol 0x03004afc)
    .save_block1_ptr_gba_address = 0x03004AFC,
    // Compiled gSaveblock1 base in EWRAM (SetSaveBlocksPointers @ 0x080b2c40)
    .save_block1_base_gba_address = 0x0202642C,
    .save_block1_aslr_range = 128,
    .save_block1_size = 13808,
    .save_block1_pos_offset = 0x0,
    .save_block1_location_offset = 0x4,
    .save_block1_escape_warp_offset = 0x24,
    // gPokemonStoragePtr in IWRAM (SetSaveBlocksPointers @ 0x080b2c62)
    .pokemon_storage_ptr_gba_address = 0x03004B04,
    // Compiled gPokemonStorage base in EWRAM (SetSaveBlocksPointers @ 0x080b2c64)
    .pokemon_storage_base_gba_address = 0x02029A9C,
    .pokemon_storage_aslr_range = 128,
    .pokemon_storage_size = 32976,
    .pc_box_current_offset = 0x0,
    .pc_box_mons_offset = 0x4,
    .pc_box_count = 21,
    .pc_box_slots = 30,
    .pc_box_mon_stride = 52,
    .storage_layout = PKMN_STORAGE_ROWE_76,
    .player_party_policy = PARTY_DISCOVERY_AUTHORITATIVE_STATIC,
    .live_battler_family = LIVE_BATTLER_FAMILY_ROWE,
    .live_battler_wild_single = true,
    .live_battler_trainer_single = true,
    .has_evs = true,
    .has_ivs = true,
};

/*
 * CONFIG_EMERALD_LEGACY - gamedata/gen3/emerald_legacy.json
 * Inherits: emerald.json
 *
 * Evidence:
 *   - Inherits Emerald EWRAM party layout (gPlayerPartyCount 0x020244E9, gEnemyPartyCount 0x020244EA, gPlayerParty 0x020244EC, gEnemyParty 0x02024744) and battle EWRAM globals (gBattleMons 0x02024084, gActionSelectionCursor 0x020244AC, gMoveSelectionCursor 0x020244B0).
 *   - 2-boot live-battle, SaveBlock1, PC-Box, and battle-UI probes (docs/VANILLA_BATTLE_UI_EVIDENCE.md, tools/rom-evidence/evidence/emerald-legacy-1_1_4.json): exact single SHA-256 (9ca1c7be...) pins shifted IWRAM globals (gMain 0x030024A0, gBattleMainFunc 0x03005EE4, gBattlerControllerFuncs 0x03005F40, gSaveBlock1Ptr 0x03005F6C -> [0x02025A14, 0x02025A94) size 0x3D98, gPokemonStoragePtr 0x03005F74 -> [0x0202982C, 0x020298AC)), ROM PC tables (0x08348AF4, 0x08346290), and battle-UI callbacks (0x0803C385, 0x0803DD29, 0x08057E1D, 0x08058491, 0x0805A0E9).
 *
 * Notes:
 *   EWRAM party/battle/cursor addresses match Emerald; IWRAM globals shift +0x1E0 cleanly.
 *   HandleInputChooseTarget remains 0 and moveSelectionVerified stays false.
 */
static const GameMemoryConfig CONFIG_EMERALD_LEGACY = {
    .game_id = GAME_EMERALD_LEGACY,
    .game_name = "Pokemon Emerald Legacy",
    .player_party_offset = 0x244EC,
    .player_party_count_offset = 0x244E9,
    .enemy_party_offset = 0x24744,
    .enemy_party_count_offset = 0x244EA,
    .battle_mons_offset = 0x24084,
    .battle_mons_size = 88,
    .battle_mons_hp_offset = 0x28,
    .battle_mons_stat_stages_offset = 0x18,
    .battler_party_indexes_offset = 0x2406E,
    .battlers_count_offset = 0x2406C,
    .battle_type_flags_offset = 0x22FEC,
    .battle_outcome_offset = 0x2433A,
    .battler_positions_offset = 0x24076,
    .absent_battler_flags_offset = 0x24210,
    .battle_weather_offset = 0x243CC,
    .side_statuses_offset = 0x2428E,
    .side_statuses_stride = 2,
    .statuses3_offset = 0x242AC,
    .run_turn_actions_func_ptr = 0x0803DD29,
    .battle_main_func_gba_address = 0x03005EE4,
    .action_selection_func_ptr = 0x0803C385,
    .battler_controller_funcs_gba_address = 0x03005F40,
    .action_selection_cursor_gba_address = 0x020244AC,
    .move_selection_cursor_gba_address = 0x020244B0,
    .handle_input_choose_action_func_ptr = 0x08057E1D,
    .handle_input_choose_move_func_ptr = 0x08058491,
    .controller_wait_for_string_func_ptr = 0x0805A0E9,
    .main_struct_gba_address = 0x030024A0,
    .main_in_battle_byte_offset = 0x439,
    .main_in_battle_bit = 1,
    .save_block1_ptr_gba_address = 0x03005F6C,
    .save_block1_base_gba_address = 0x02025A14,
    .save_block1_aslr_range = 128,
    .save_block1_size = 15768,
    .save_block1_pos_offset = 0x0,
    .save_block1_location_offset = 0x4,
    .save_block1_escape_warp_offset = 0x24,
    .pokemon_storage_ptr_gba_address = 0x03005F74,
    .pokemon_storage_base_gba_address = 0x0202982C,
    .pokemon_storage_aslr_range = 128,
    .pokemon_storage_size = 33744,
    .pc_box_current_offset = 0x0,
    .pc_box_mons_offset = 0x4,
    .pc_box_count = 14,
    .pc_box_slots = 30,
    .pc_box_mon_stride = 80,
    .pc_box_species_info_gba_address = 0x08348AF4,
    .pc_box_species_dex_gba_address = 0x08346290,
    .player_party_policy = PARTY_DISCOVERY_AUTHORITATIVE_STATIC,
    .live_battler_family = LIVE_BATTLER_FAMILY_VANILLA_GEN3,
    .live_battler_wild_single = true,
    .has_evs = true,
    .has_ivs = true,
};

/*
 * CONFIG_EMERALD_KAIZO - gamedata/gen3/emerald_kaizo.json
 * Inherits: emerald.json
 *
 * Evidence:
 *   - Inherits Emerald EWRAM party layout (gPlayerPartyCount 0x020244E9, gEnemyPartyCount 0x020244EA, gPlayerParty 0x020244EC, gEnemyParty 0x02024744).
 *   - 2-boot live-battle, SaveBlock1, PC-Box, and battle-UI probes + ROM byte-parity check (docs/VANILLA_BATTLE_UI_EVIDENCE.md, tools/rom-evidence/evidence/emerald-kaizo.json): exact single SHA-256 (ceb218cf...) matches vanilla Emerald RAM/IWRAM symbols (gSaveBlock1Ptr 0x03005D8C, gPokemonStoragePtr 0x03005D94, gMain 0x030022C0, gBattleMons 0x02024084), ROM PC species tables (0x083203CC, 0x0831DC82), and all 5 battle-UI Thumb functions byte-for-byte.
 *
 * Notes:
 *   Inherits Emerald battle globals and SaveBlock1; declares PC storage and battle-UI callbacks/cursors explicitly.
 *   HandleInputChooseTarget remains 0 and moveSelectionVerified stays false.
 */
static const GameMemoryConfig CONFIG_EMERALD_KAIZO = {
    .game_id = GAME_EMERALD_KAIZO,
    .game_name = "Pokemon Emerald Kaizo",
    .player_party_offset = 0x244EC,
    .player_party_count_offset = 0x244E9,
    .enemy_party_offset = 0x24744,
    .enemy_party_count_offset = 0x244EA,
    .battle_mons_offset = 0x24084,
    .battle_mons_size = 88,
    .battle_mons_hp_offset = 0x28,
    .battle_mons_stat_stages_offset = 0x18,
    .battler_party_indexes_offset = 0x2406E,
    .battlers_count_offset = 0x2406C,
    .battle_type_flags_offset = 0x22FEC,
    .battle_outcome_offset = 0x2433A,
    .battler_positions_offset = 0x24076,
    .absent_battler_flags_offset = 0x24210,
    .battle_weather_offset = 0x243CC,
    .side_statuses_offset = 0x2428E,
    .side_statuses_stride = 2,
    .statuses3_offset = 0x242AC,
    .run_turn_actions_func_ptr = 0x0803D819,
    .battle_main_func_gba_address = 0x03005D04,
    .action_selection_func_ptr = 0x0803BE75,
    .battler_controller_funcs_gba_address = 0x03005D60,
    .action_selection_cursor_gba_address = 0x020244AC,
    .move_selection_cursor_gba_address = 0x020244B0,
    .handle_input_choose_action_func_ptr = 0x08057589,
    .handle_input_choose_move_func_ptr = 0x08057BFD,
    .controller_wait_for_string_func_ptr = 0x080597B5,
    .main_struct_gba_address = 0x030022C0,
    .main_in_battle_byte_offset = 0x439,
    .main_in_battle_bit = 1,
    .save_block1_ptr_gba_address = 0x03005D8C,
    .save_block1_base_gba_address = 0x02025A00,
    .save_block1_aslr_range = 128,
    .save_block1_size = 15752,
    .save_block1_pos_offset = 0x0,
    .save_block1_location_offset = 0x4,
    .save_block1_escape_warp_offset = 0x24,
    .pokemon_storage_ptr_gba_address = 0x03005D94,
    .pokemon_storage_base_gba_address = 0x02029808,
    .pokemon_storage_aslr_range = 128,
    .pokemon_storage_size = 33744,
    .pc_box_current_offset = 0x0,
    .pc_box_mons_offset = 0x4,
    .pc_box_count = 14,
    .pc_box_slots = 30,
    .pc_box_mon_stride = 80,
    .pc_box_species_info_gba_address = 0x083203CC,
    .pc_box_species_dex_gba_address = 0x0831DC82,
    .player_party_policy = PARTY_DISCOVERY_AUTHORITATIVE_STATIC,
    .live_battler_family = LIVE_BATTLER_FAMILY_VANILLA_GEN3,
    .live_battler_wild_single = true,
    .has_evs = true,
    .has_ivs = true,
};

/*
 * CONFIG_EMERALD_IMPERIUM - gamedata/gen3/emerald_imperium.json
 *
 * Evidence:
 *   - Phase 0B sanitized static + multiboot runtime evidence: tools/rom-evidence/evidence/emerald-imperium-1_3_1.json.
 *   - Exact release ROM SHA-256 79bfd6266f7980452c864a20ffe47783b8bb91ec9957174ed416b77d3facb3a0 (32 MiB, RHHEXP v1.10.0).
 *   - Static Thumb analysis confirms standard encrypted 100-byte Gen III Pokemon structs (PKMN_STORAGE_EXPANSION; EncryptBoxMon/DecryptBoxMon at 0x081bdc9c; gEnemyParty - gPlayerParty = 600 bytes).
 *   - 2-boot (jitter=0,60) party-loaded headless mGBA capture verifies production pokemon_read_player_party_gba at gPlayerPartyCount 0x020375F5 / gPlayerParty 0x020375F8 (count=1, species=4, lv=5, HP=20/20, moves=[10,45,206], checksum_valid=true); profile promotes isVerified=true and memoryLayoutVerified=true (battleStateReadVerified was promoted later by the Wave 4 wild-Single evidence below).
 *   - Wave 4 location/PC/live-battle evidence: docs/EXPANSION_TRIO_LIVE_EVIDENCE.md and tools/rom-evidence/evidence/emerald-imperium-1_3_1.json (static_layout_verification, live_runtime_verification).
 *   - SetSaveBlocksPointers at 0x0816D2F0 (Thumb): offset mask 0x7C (128-byte ASLR window) over compiled gSaveblock1 0x0200DB34 and gPokemonStorage 0x020113F8; MoveSaveBlocks_ResetHeap copies sizeof(SaveBlock1) 0x3844 and sizeof(PokemonStorage) 0x8560.
 *   - SaveBlock1 pos +0x00 / location +0x04 / escapeWarp +0x24 (49-55 ldrb +4/+5 map group/num sites, none at +8/+9).
 *   - Battle globals (ROM literal hits): gBattleMons 0x02000360 (482; sizeof(BattlePokemon) 0x60, hp +0x2A, statStages +0x18), gBattleTypeFlags 0x020002C0 (472), gBattlersCount 0x02000344 (167), gBattlerPartyIndexes 0x02000348 (283; unaligned 0x02000346 has 0), gBattlerPositions 0x02000350 (656), gAbsentBattlerFlags 0x0200050D (81; bit-test/OR/BIC use only), gBattleOutcome 0x020006A0 (51), gMain 0x03004218 (672; inBattle +0x439 bit 1).
 *   - 2-boot (jitter=0,60) headless mGBA wild-battle probes through production pokemon_read_battle_lifecycle / pokemon_read_player_party_gba / pokemon_read_enemy_party_gba / pokemon_resolve_active_enemy / pokemon_read_battle_stat_stages_gba / pokemon_read_player_location_gba: INACTIVE -> ACTIVE (WILD_SINGLE) -> non-KO turn (gCurrentTurnActionNumber 0x0200035C cycles 0,1,2 while gAbsentBattlerFlags stays 0) -> ENDING (gBattleOutcome 1) -> INACTIVE with stale gBattlersCount 2 / gBattleOutcome 1 / gCurrentTurnActionNumber 2 (gBattleMons species words cleared by teardown).
 *   - Wave 5 PC Box & Battle UI evidence: StorageGetCurrentBox 0x081D784C (+0), StorageSetCurrentBox 0x081D7858 (cmp #0xD -> 14 boxes), GetBoxMonDataAt 0x081D786C (14 x 30 x 80B, boxes +4, size 0x8560), gPokemonStoragePtr 0x03006220 -> 0x020113F8 (ASLR 128); Battle UI gBattleMainFunc 0x03004F88 (HandleTurnActionSelectionState 0x0807DDD9, RunTurnActions 0x08080299), gBattlerControllerFuncs 0x03004F5C (HandleInputChooseAction 0x0805648D, HandleInputChooseMove 0x08056EA1, CompleteOnInactiveTextPrinter 0x0805F68D), cursors 0x02000840 / 0x02000844, verified 2-boot through production pokemon_read_pc_box_gba() and pokemon_read_battle_ui_gba().
 *
 * Notes:
 *   Root config (no base): every address is pinned to Emerald Imperium v1.3.1 so vanilla Emerald edits cannot shift this build.
 *   gMain correction: the Phase 0B candidate 0x030063C4 is gTasks (Task func/data records); gMain 0x03004218 comes from InitMainCallbacks / MoveSaveBlocks_ResetHeap literals and the live inBattle transition.
 *   gCurrentTurnActionNumber (0x0200035C, 4 bytes before gBattleMons) is NOT gAbsentBattlerFlags (0x0200050D); see docs/EXPANSION_TRIO_LIVE_EVIDENCE.md section 3.
 *   Read-only Battle UI callbacks/cursors and 14x30x80B Expansion PC Box storage are verified (interactive battle controls, H&S BattlePokemon runtime-state ABI, field/side statuses, gBattleStruct, SaveBlock1 flags/badges, and SaveBlock3 stay undeclared).
 */
static const GameMemoryConfig CONFIG_EMERALD_IMPERIUM = {
    .game_id = GAME_EMERALD_IMPERIUM,
    .game_name = "Pokemon Emerald Imperium",
    .player_party_offset = 0x375F8,
    .player_party_count_offset = 0x375F5,
    .enemy_party_offset = 0x37850,
    .enemy_party_count_offset = 0x375F6,
    .battle_mons_offset = 0x360,
    .battle_mons_size = 96,
    .battle_mons_hp_offset = 0x2A,
    .battle_mons_stat_stages_offset = 0x18,
    .battler_party_indexes_offset = 0x348,
    .battlers_count_offset = 0x344,
    .battle_type_flags_offset = 0x2C0,
    .battle_outcome_offset = 0x6A0,
    .battler_positions_offset = 0x350,
    .absent_battler_flags_offset = 0x50D,
    .field_statuses_offset = 0x874,
    .battle_weather_offset = 0x754,
    .side_statuses_offset = 0x58C,
    .side_statuses_stride = 4,
    .side_status_reflect_mask = 0x1,
    .side_status_light_screen_mask = 0x2,
    .statuses3_offset = 0x5D4,
    .statuses4_offset = 0x5E4,
    .run_turn_actions_func_ptr = 0x08080299,
    .battle_main_func_gba_address = 0x03004F88,
    .action_selection_func_ptr = 0x0807DDD9,
    .battler_controller_funcs_gba_address = 0x03004F5C,
    .action_selection_cursor_gba_address = 0x02000840,
    .move_selection_cursor_gba_address = 0x02000844,
    .handle_input_choose_action_func_ptr = 0x0805648D,
    .handle_input_choose_move_func_ptr = 0x08056EA1,
    .controller_wait_for_string_func_ptr = 0x0805F68D,
    .main_struct_gba_address = 0x03004218,
    .main_in_battle_byte_offset = 0x439,
    .main_in_battle_bit = 1,
    .save_block1_ptr_gba_address = 0x03006218,
    .save_block1_base_gba_address = 0x0200DB34,
    .save_block1_aslr_range = 128,
    .save_block1_size = 14404,
    .save_block1_pos_offset = 0x0,
    .save_block1_location_offset = 0x4,
    .save_block1_escape_warp_offset = 0x24,
    .pokemon_storage_ptr_gba_address = 0x03006220,
    .pokemon_storage_base_gba_address = 0x020113F8,
    .pokemon_storage_aslr_range = 128,
    .pokemon_storage_size = 34144,
    .pc_box_current_offset = 0x0,
    .pc_box_mons_offset = 0x4,
    .pc_box_count = 14,
    .pc_box_slots = 30,
    .pc_box_mon_stride = 80,
    .storage_layout = PKMN_STORAGE_EXPANSION,
    .player_party_policy = PARTY_DISCOVERY_AUTHORITATIVE_STATIC,
    .live_battler_family = LIVE_BATTLER_FAMILY_EXPANSION,
    .live_battler_wild_single = true,
    .live_battler_trainer_single = true,
    .has_evs = true,
    .has_ivs = true,
};

/*
 * CONFIG_EMERALD_SEAGLASS - gamedata/gen3/emerald_seaglass.json
 *
 * Evidence:
 *   - Phase 0B sanitized static + multiboot runtime evidence: tools/rom-evidence/evidence/emerald-seaglass-3_0.json.
 *   - Exact release ROM SHA-256 6098296dca53655bb51493658d74ba206abe6bacbbe60db8d4f497367926809f (16 MiB, RHHEXP v1.9.2).
 *   - Static Thumb analysis confirms standard encrypted 100-byte Gen III Pokemon structs (PKMN_STORAGE_EXPANSION; EncryptBoxMon/DecryptBoxMon at 0x081a92e4; gEnemyParty - gPlayerParty = 600 bytes).
 *   - 3-boot title stability + 2-boot jittered (0/60 frames) party-loaded runtime observation in bundled mGBA core via production pokemon_read_player_party() verifies gPlayerPartyCount 0x02019C1D (count=1, c_reader_count=1) and checksum-valid starter decode at gPlayerParty 0x02019C20 (species 255, Lv 5, moves [10, 45]).
 *   - Wave 4 location/PC/live-battle evidence: docs/EXPANSION_TRIO_LIVE_EVIDENCE.md and tools/rom-evidence/evidence/emerald-seaglass-3_0.json (static_layout_verification, live_runtime_verification).
 *   - SetSaveBlocksPointers at 0x0815EDB0 (Thumb): offset mask 0x7C (128-byte ASLR window) over compiled gSaveblock1 0x0200C958 and gPokemonStorage 0x0200FF6C; MoveSaveBlocks_ResetHeap copies sizeof(SaveBlock1) 0x3594 and sizeof(PokemonStorage) 0x8560.
 *   - SaveBlock1 pos +0x00 / location +0x04 / escapeWarp +0x24 (49-55 ldrb +4/+5 map group/num sites, none at +8/+9).
 *   - Battle globals (ROM literal hits): gBattleMons 0x02000360 (460; sizeof(BattlePokemon) 0x60, hp +0x2A, statStages +0x18), gBattleTypeFlags 0x020002C0 (388), gBattlersCount 0x02000344 (168), gBattlerPartyIndexes 0x02000348 (257; unaligned 0x02000346 has 0), gBattlerPositions 0x02000350 (614), gAbsentBattlerFlags 0x0200050D (80; bit-test/OR/BIC use only), gBattleOutcome 0x02000698 (53), gMain 0x030014B4 (590; inBattle +0x439 bit 1).
 *   - 2-boot (jitter=0,60) headless mGBA wild-battle probes through production pokemon_read_battle_lifecycle / pokemon_read_player_party_gba / pokemon_read_enemy_party_gba / pokemon_resolve_active_enemy / pokemon_read_battle_stat_stages_gba / pokemon_read_player_location_gba: INACTIVE -> ACTIVE (WILD_SINGLE) -> non-KO turn (gCurrentTurnActionNumber 0x0200035C cycles 0,1,2 while gAbsentBattlerFlags stays 0) -> ENDING (gBattleOutcome 1) -> INACTIVE with stale gBattlersCount 2 / gBattleOutcome 1 / gCurrentTurnActionNumber 2 (gBattleMons species words cleared by teardown).
 *   - Wave 5 PC Box & Battle UI evidence: StorageGetCurrentBox 0x081C6C8C (+0), StorageSetCurrentBox 0x081C6C98 (cmp #0xD -> 14 boxes), GetBoxMonDataAt 0x081C6CAC (14 x 30 x 80B, boxes +4, size 0x8560), gPokemonStoragePtr 0x030051C0 -> 0x0200FF6C (ASLR 128); Battle UI gBattleMainFunc 0x03002280 (HandleTurnActionSelectionState 0x08083B99, RunTurnActions 0x08085E25), gBattlerControllerFuncs 0x03002244 (HandleInputChooseAction 0x0805CD35, HandleInputChooseMove 0x0805D5CD, CompleteOnInactiveTextPrinter 0x080666D1), cursors 0x02000834 / 0x02000838, verified 2-boot through production pokemon_read_pc_box_gba() and pokemon_read_battle_ui_gba().
 *
 * Notes:
 *   Root config (no base): every address is pinned to Emerald Seaglass v3.0 so vanilla Emerald edits cannot shift this build.
 *   gMain correction: the Phase 0B candidate 0x030056CC is gTasks (Task func/data records); gMain 0x030014B4 comes from InitMainCallbacks / MoveSaveBlocks_ResetHeap literals and the live inBattle transition.
 *   gCurrentTurnActionNumber (0x0200035C, 4 bytes before gBattleMons) is NOT gAbsentBattlerFlags (0x0200050D); see docs/EXPANSION_TRIO_LIVE_EVIDENCE.md section 3.
 *   Read-only Battle UI callbacks/cursors and 14x30x80B Expansion PC Box storage are verified (interactive battle controls, H&S BattlePokemon runtime-state ABI, field/side statuses, gBattleStruct, SaveBlock1 flags/badges, and SaveBlock3 stay undeclared).
 */
static const GameMemoryConfig CONFIG_EMERALD_SEAGLASS = {
    .game_id = GAME_EMERALD_SEAGLASS,
    .game_name = "Pokemon Emerald Seaglass",
    .player_party_offset = 0x19C20,
    .player_party_count_offset = 0x19C1D,
    .enemy_party_offset = 0x19E78,
    .enemy_party_count_offset = 0x19C1E,
    .battle_mons_offset = 0x360,
    .battle_mons_size = 96,
    .battle_mons_hp_offset = 0x2A,
    .battle_mons_stat_stages_offset = 0x18,
    .battler_party_indexes_offset = 0x348,
    .battlers_count_offset = 0x344,
    .battle_type_flags_offset = 0x2C0,
    .battle_outcome_offset = 0x698,
    .battler_positions_offset = 0x350,
    .absent_battler_flags_offset = 0x50D,
    .field_statuses_offset = 0x868,
    .battle_weather_offset = 0x74C,
    .side_statuses_offset = 0x584,
    .side_statuses_stride = 4,
    .side_status_reflect_mask = 0x1,
    .side_status_light_screen_mask = 0x2,
    .statuses3_offset = 0x5CC,
    .statuses4_offset = 0x5DC,
    .run_turn_actions_func_ptr = 0x08085E25,
    .battle_main_func_gba_address = 0x03002280,
    .action_selection_func_ptr = 0x08083B99,
    .battler_controller_funcs_gba_address = 0x03002244,
    .action_selection_cursor_gba_address = 0x02000834,
    .move_selection_cursor_gba_address = 0x02000838,
    .handle_input_choose_action_func_ptr = 0x0805CD35,
    .handle_input_choose_move_func_ptr = 0x0805D5CD,
    .controller_wait_for_string_func_ptr = 0x080666D1,
    .main_struct_gba_address = 0x030014B4,
    .main_in_battle_byte_offset = 0x439,
    .main_in_battle_bit = 1,
    .save_block1_ptr_gba_address = 0x030051B8,
    .save_block1_base_gba_address = 0x0200C958,
    .save_block1_aslr_range = 128,
    .save_block1_size = 13716,
    .save_block1_pos_offset = 0x0,
    .save_block1_location_offset = 0x4,
    .save_block1_escape_warp_offset = 0x24,
    .pokemon_storage_ptr_gba_address = 0x030051C0,
    .pokemon_storage_base_gba_address = 0x0200FF6C,
    .pokemon_storage_aslr_range = 128,
    .pokemon_storage_size = 34144,
    .pc_box_current_offset = 0x0,
    .pc_box_mons_offset = 0x4,
    .pc_box_count = 14,
    .pc_box_slots = 30,
    .pc_box_mon_stride = 80,
    .storage_layout = PKMN_STORAGE_EXPANSION,
    .player_party_policy = PARTY_DISCOVERY_AUTHORITATIVE_STATIC,
    .live_battler_family = LIVE_BATTLER_FAMILY_EXPANSION,
    .live_battler_wild_single = true,
    .live_battler_trainer_single = true,
    .has_evs = true,
    .has_ivs = true,
};

/*
 * CONFIG_POKEMON_LAZARUS - gamedata/gen3/pokemon_lazarus.json
 *
 * Evidence:
 *   - Phase 0B sanitized static + multiboot runtime evidence: tools/rom-evidence/evidence/pokemon-lazarus-2_0.json.
 *   - Exact release ROM SHA-256 d756b2783dede0bb2c534d1f07713bef733cf53500388e3912f14220a7e16e97 (32 MiB, RHHEXP v1.9.4).
 *   - Static Thumb analysis confirms standard encrypted 100-byte Gen III Pokemon structs (PKMN_STORAGE_EXPANSION; EncryptBoxMon/DecryptBoxMon at 0x081c2df0; gEnemyParty - gPlayerParty = 600 bytes).
 *   - 3-boot title stability + 2-boot jittered (0/60 frames) party-loaded runtime observation in bundled mGBA core via production pokemon_read_player_party() verifies gPlayerPartyCount 0x0201B95D (count=1, c_reader_count=1) and checksum-valid starter decode at gPlayerParty 0x0201B960 (species 728, Lv 5, moves [1, 55, 45]).
 *   - Wave 4 location/PC/live-battle evidence: docs/EXPANSION_TRIO_LIVE_EVIDENCE.md and tools/rom-evidence/evidence/pokemon-lazarus-2_0.json (static_layout_verification, live_runtime_verification).
 *   - SetSaveBlocksPointers at 0x0816E9C4 (Thumb): offset mask 0x7C (128-byte ASLR window) over compiled gSaveblock1 0x0200E50C and gPokemonStorage 0x020120C8; MoveSaveBlocks_ResetHeap copies sizeof(SaveBlock1) 0x3B3C and sizeof(PokemonStorage) 0x8560.
 *   - SaveBlock1 pos +0x00 / location +0x04 / escapeWarp +0x24 (49-55 ldrb +4/+5 map group/num sites, none at +8/+9).
 *   - Battle globals (ROM literal hits): gBattleMons 0x02000360 (465; sizeof(BattlePokemon) 0x60, hp +0x2A, statStages +0x18), gBattleTypeFlags 0x020002C0 (449), gBattlersCount 0x02000344 (164), gBattlerPartyIndexes 0x02000348 (261; unaligned 0x02000346 has 0), gBattlerPositions 0x02000350 (614), gAbsentBattlerFlags 0x0200050D (79; bit-test/OR/BIC use only), gBattleOutcome 0x020006A0 (53), gMain 0x030014B8 (654; inBattle +0x439 bit 1).
 *   - 2-boot (jitter=0,60) headless mGBA wild-battle probes through production pokemon_read_battle_lifecycle / pokemon_read_player_party_gba / pokemon_read_enemy_party_gba / pokemon_resolve_active_enemy / pokemon_read_battle_stat_stages_gba / pokemon_read_player_location_gba: INACTIVE -> ACTIVE (WILD_SINGLE) -> non-KO turn (gCurrentTurnActionNumber 0x0200035C cycles 0,1,2 while gAbsentBattlerFlags stays 0) -> ENDING (gBattleOutcome 1) -> INACTIVE with stale gBattlersCount 2 / gBattleOutcome 1 / gCurrentTurnActionNumber 2 (gBattleMons species words cleared by teardown).
 *   - Wave 5 PC Box & Battle UI evidence: StorageGetCurrentBox 0x081E0DCC (+0), StorageSetCurrentBox 0x081E0DD8 (cmp #0xD -> 14 boxes), GetBoxMonDataAt 0x081E0DEC (14 x 30 x 80B, boxes +4, size 0x8560), gPokemonStoragePtr 0x0300366C -> 0x020120C8 (ASLR 128); Battle UI gBattleMainFunc 0x03002284 (HandleTurnActionSelectionState 0x08084D21, RunTurnActions 0x080870A1), gBattlerControllerFuncs 0x03002248 (HandleInputChooseAction 0x0805D649, HandleInputChooseMove 0x0805DF0D, CompleteOnInactiveTextPrinter 0x08066DB5), cursors 0x0200083C / 0x02000840, verified 2-boot through production pokemon_read_pc_box_gba() and pokemon_read_battle_ui_gba().
 *
 * Notes:
 *   Root config (no base): every address is pinned to Pokemon Lazarus v2.0 so vanilla Emerald edits cannot shift this build.
 *   gMain correction: the Phase 0B candidate 0x03003BC0 is gTasks (Task func/data records); gMain 0x030014B8 comes from InitMainCallbacks / MoveSaveBlocks_ResetHeap literals and the live inBattle transition.
 *   gCurrentTurnActionNumber (0x0200035C, 4 bytes before gBattleMons) is NOT gAbsentBattlerFlags (0x0200050D); see docs/EXPANSION_TRIO_LIVE_EVIDENCE.md section 3.
 *   Read-only Battle UI callbacks/cursors and 14x30x80B Expansion PC Box storage are verified (interactive battle controls, H&S BattlePokemon runtime-state ABI, field/side statuses, gBattleStruct, SaveBlock1 flags/badges, and SaveBlock3 stay undeclared).
 */
static const GameMemoryConfig CONFIG_POKEMON_LAZARUS = {
    .game_id = GAME_POKEMON_LAZARUS,
    .game_name = "Pokemon Lazarus",
    .player_party_offset = 0x1B960,
    .player_party_count_offset = 0x1B95D,
    .enemy_party_offset = 0x1BBB8,
    .enemy_party_count_offset = 0x1B95E,
    .battle_mons_offset = 0x360,
    .battle_mons_size = 96,
    .battle_mons_hp_offset = 0x2A,
    .battle_mons_stat_stages_offset = 0x18,
    .battler_party_indexes_offset = 0x348,
    .battlers_count_offset = 0x344,
    .battle_type_flags_offset = 0x2C0,
    .battle_outcome_offset = 0x6A0,
    .battler_positions_offset = 0x350,
    .absent_battler_flags_offset = 0x50D,
    .field_statuses_offset = 0x870,
    .battle_weather_offset = 0x754,
    .side_statuses_offset = 0x58C,
    .side_statuses_stride = 4,
    .side_status_reflect_mask = 0x1,
    .side_status_light_screen_mask = 0x2,
    .statuses3_offset = 0x5D4,
    .statuses4_offset = 0x5E4,
    .run_turn_actions_func_ptr = 0x080870A1,
    .battle_main_func_gba_address = 0x03002284,
    .action_selection_func_ptr = 0x08084D21,
    .battler_controller_funcs_gba_address = 0x03002248,
    .action_selection_cursor_gba_address = 0x0200083C,
    .move_selection_cursor_gba_address = 0x02000840,
    .handle_input_choose_action_func_ptr = 0x0805D649,
    .handle_input_choose_move_func_ptr = 0x0805DF0D,
    .controller_wait_for_string_func_ptr = 0x08066DB5,
    .main_struct_gba_address = 0x030014B8,
    .main_in_battle_byte_offset = 0x439,
    .main_in_battle_bit = 1,
    .save_block1_ptr_gba_address = 0x03003664,
    .save_block1_base_gba_address = 0x0200E50C,
    .save_block1_aslr_range = 128,
    .save_block1_size = 15164,
    .save_block1_pos_offset = 0x0,
    .save_block1_location_offset = 0x4,
    .save_block1_escape_warp_offset = 0x24,
    .pokemon_storage_ptr_gba_address = 0x0300366C,
    .pokemon_storage_base_gba_address = 0x020120C8,
    .pokemon_storage_aslr_range = 128,
    .pokemon_storage_size = 34144,
    .pc_box_current_offset = 0x0,
    .pc_box_mons_offset = 0x4,
    .pc_box_count = 14,
    .pc_box_slots = 30,
    .pc_box_mon_stride = 80,
    .storage_layout = PKMN_STORAGE_EXPANSION,
    .player_party_policy = PARTY_DISCOVERY_AUTHORITATIVE_STATIC,
    .live_battler_family = LIVE_BATTLER_FAMILY_EXPANSION,
    .live_battler_wild_single = true,
    .has_evs = true,
    .has_ivs = true,
};

/*
 * CONFIG_GS_CHRONICLES - gamedata/gen3/gs_chronicles.json
 * Inherits: firered_rev0.json
 *
 * Evidence:
 *   - Phase 0B sanitized static & 3-boot stability evidence: tools/rom-evidence/evidence/gs-chronicles-2_7_6.json.
 *   - Exact ROM SHA-256 83de12ab57692aa39d5eff5314d404aed06b466b038ace637a8b84c9c25f1569 (app/src/main/assets/profiles/gs_chronicles.json).
 *   - DecryptBoxMon (0x0803f8f8..0x0803f940) and GetSubstruct (0x0803f940..0x0803f9a0) match Unbound FIXED_GAEM_UNENCRYPTED byte-for-byte.
 *   - SetSaveBlocksPointers (0x0804c058) patches ASLR to 0 (00210021); 3-boot rom_observe pins gSaveBlock1Ptr=0x0202552C and stable EWRAM party globals.
 *   - PC storage: CFRU 25-box x 30-slot x 58-byte 4-segment CompressedPokemon (DecompressPokemon 0x09cbde10, gBoxPtrTable 0x09d0ee10), docs/UNBOUND_PC_BOX_EVIDENCE.md.
 *   - 2-boot (jitter=0,60) party-loaded headless mGBA capture verifies production pokemon_read_player_party_gba (count=1, species=152, lv=5, HP=21/21, moves=[33,45,74], checksum_zero=true, ability_slot_known=false) and production pokemon_read_pc_box_gba (PC_BOX_AVAILABLE across all 25 boxes, current_box=0, gPokemonStoragePtr=0x02029314, 0 failed boxes, 0 phantom slots).
 *   - 2-boot (jitter=0,60) live Route 29 wild-single battle capture (gBattleTypeFlags 0x4) + non-KO turn + teardown + Battle UI/cursors + live-battler ABI (BattlePokemon 0x58, u8 ability max 254, type3=20, moves[4], gBattleWeather/gSideStatuses/gStatuses3/gTerrainType/gBattleCircusFlags/gNewBS 0x020179B4 with Capstone offsets +0x7C/+0x105&0x80/+0x1EA) verified via production C readers, docs/CFRU_LIVE_BATTLE_EVIDENCE.md.
 *
 * Notes:
 *   Profile promotes isVerified=true and memoryLayoutVerified=true after 2-boot party-loaded runtime capture (tools/rom-evidence/evidence/gs-chronicles-2_7_6.json).
 *   PC storage uses CFRU 25-box x 30-slot x 58-byte CompressedPokemon across 4 fixed EWRAM segments (0..18 @ 0x02029318, 19..21 @ 0x0203CB44, 22..23 @ 0x02027434, 24 @ 0x02024638).
 *   Battle globals and live-battler field/side/volatile globals: CFRU addresses shared with Unbound, verified by 2-boot (jitter=0,60) live Route 29 wild-single captures (gBattleTypeFlags 0x4) + Capstone disassembly, docs/CFRU_LIVE_BATTLE_EVIDENCE.md. gEnemyPartyCount stays 0 in battle; the reader names an enemy and publishes live-battler snapshots only in that captured mode.
 *   Read-only Battle UI callbacks and action/move cursors are 2-boot verified; interactive controls stay false.
 *   storage_layout stays PKMN_STORAGE_CFRU_UNVERIFIED so ability slot and shiny state remain fail-closed (UNKNOWN) without Unbound-specific assumptions.
 */
static const GameMemoryConfig CONFIG_GS_CHRONICLES = {
    .game_id = GAME_GS_CHRONICLES,
    .game_name = "Pokemon GS Chronicles",
    .player_party_offset = 0x24284,
    .player_party_count_offset = 0x24029,
    .enemy_party_offset = 0x2402C,
    // gEnemyPartyCount is the byte immediately after gPlayerPartyCount (src/pokemon.c:59-60); 0x24028 is the linker's .ALIGN(4) padding byte.
    .enemy_party_count_offset = 0x2402A,
    .battle_mons_offset = 0x23BE4,
    .battle_mons_size = 88,
    .battle_mons_hp_offset = 0x28,
    .battle_mons_stat_stages_offset = 0x18,
    .battler_party_indexes_offset = 0x23BCE,
    .battlers_count_offset = 0x23BCC,
    .battle_type_flags_offset = 0x22B4C,
    .battle_outcome_offset = 0x23E8A,
    .battler_positions_offset = 0x23BD6,
    .absent_battler_flags_offset = 0x23D70,
    .battle_weather_offset = 0x23F1C,
    .side_statuses_offset = 0x23DDE,
    .side_statuses_stride = 2,
    .side_status_reflect_mask = 0x1,
    .side_status_light_screen_mask = 0x2,
    .statuses3_offset = 0x23DFC,
    .terrain_type_offset = 0x3E028,
    .battle_circus_flags_offset = 0x3E044,
    .new_bs_ptr_offset = 0x3E038,
    .run_turn_actions_func_ptr = 0x080155C9,
    .battle_main_func_gba_address = 0x03004F84,
    .action_selection_func_ptr = 0x08014041,
    .battler_controller_funcs_gba_address = 0x03004FE0,
    .action_selection_cursor_gba_address = 0x02023FF8,
    .move_selection_cursor_gba_address = 0x02023FFC,
    .handle_input_choose_action_func_ptr = 0x0802E439,
    .handle_input_choose_move_func_ptr = 0x0802EA11,
    .controller_wait_for_string_func_ptr = 0x08030611,
    .main_struct_gba_address = 0x030030F0,
    .main_in_battle_byte_offset = 0x439,
    .main_in_battle_bit = 1,
    .save_block1_ptr_gba_address = 0x03005008,
    .save_block1_base_gba_address = 0x0202552C,
    .save_block1_aslr_range = 4,
    // CFRU/FireRed extent for bounds only; not runtime-verified.
    .save_block1_size = 15720,
    .save_block1_pos_offset = 0x0,
    .save_block1_location_offset = 0x4,
    .save_block1_escape_warp_offset = 0x24,
    .location_max_map_group = 56,
    .pokemon_storage_ptr_gba_address = 0x03005010,
    .pokemon_storage_base_gba_address = 0x02029314,
    .pokemon_storage_aslr_range = 4,
    // currentBox header (4B) + segment 0 (19 boxes x 30 slots x 58B = 33060B).
    .pokemon_storage_size = 33064,
    .pc_box_current_offset = 0x0,
    .pc_box_mons_offset = 0x4,
    .pc_box_count = 25,
    .pc_box_slots = 30,
    .pc_box_mon_stride = 58,
    .pc_box_segment1_start_box = 19,
    .pc_box_segment1_gba_address = 0x0203CB44,
    .pc_box_segment2_start_box = 22,
    .pc_box_segment2_gba_address = 0x02027434,
    .pc_box_segment3_start_box = 24,
    .pc_box_segment3_gba_address = 0x02024638,
    .storage_layout = PKMN_STORAGE_CFRU_UNVERIFIED,
    .player_party_policy = PARTY_DISCOVERY_AUTHORITATIVE_STATIC,
    .battle_state_model = BATTLE_STATE_CFRU_CAPTURED,
    .battle_type_flags_wild_single = 0x4,
    .live_battler_family = LIVE_BATTLER_FAMILY_CFRU,
    .live_battler_wild_single = true,
    // Capstone: 0x09C7E4FC reads *gNewBS + 0x7C + battler.
    .new_bs_ability_override_offset = 0x7C,
    // Capstone: 0x09C8D09C.
    .new_bs_gem_used_offset = 0x105,
    .new_bs_gem_used_mask = 0x80,
    // Capstone: 0x09C948B4.
    .new_bs_dynamax_timer_offset = 0x1EA,
    .has_evs = true,
    .has_ivs = true,
};

/*
 * CONFIG_POKEMON_ODYSSEY - gamedata/gen3/pokemon_odyssey.json
 * Inherits: firered_rev0.json
 *
 * Evidence:
 *   - Phase 0B sanitized static & 3-boot stability + live 2-mon party/SaveBlock1/PC-Box C-reader verification: tools/rom-evidence/evidence/pokemon-odyssey-4_1.json.
 *   - Exact ROM SHA-256 edbfda62690e299ed42c63e22f5849a86372514c69577cde8431ebdef362ecba (app/src/main/assets/profiles/pokemon_odyssey.json).
 *   - DecryptBoxMon (0x0803f8f8..0x0803f940) and GetSubstruct (0x0803f940..0x0803f9a0) match Unbound FIXED_GAEM_UNENCRYPTED byte-for-byte; live 2-mon party (species 353/354, Lv 5, HP 24/24 & 23/23) decoded cleanly across 2 jittered boots via pokemon_read_player_party_gba.
 *   - SetSaveBlocksPointers (0x0804c058) patches ASLR to 0 (00210021); live boots pin gSaveBlock1Ptr=0x0202552C and gPokemonStoragePtr=0x02029314.
 *   - GetBoxMonDataAt (0x0808ba18) is unhooked vanilla FireRed 14-box x 30-slot x 80-byte storage at 0x02029318 with gBaseStats 0x08254784 and gSpeciesToNationalPokedexNum 0x08251FEE; verified PC_BOX_AVAILABLE via pokemon_read_pc_box_gba.
 *   - Battle UI & cursors: 2-boot (jitter=0,60) live capture via pokemon_read_battle_ui_gba (gBattleMainFunc 0x03004F84, gBattlerControllerFuncs 0x03004FE0, cursors 0x02023FF8/0x02023FFC, callbacks 0x08014041/0x080155C9/0x0802E439/0x0802EA11/0x08030611), docs/CFRU_LIVE_BATTLE_EVIDENCE.md.
 *
 * Notes:
 *   Standard FireRed 14-box x 30-slot x 80-byte PC storage at fixed base 0x02029314 (ASLR patched to zero -> window 4) with unencrypted fixed-GAEM BoxPokemon.
 *   Battle globals: CFRU addresses shared with Unbound, verified by a 2-boot (jitter=0,60) live wild-single capture (gBattleTypeFlags 0x4), docs/CFRU_LIVE_BATTLE_EVIDENCE.md. gEnemyPartyCount stays 0 in battle; the reader names an enemy only in that captured mode.
 *   Read-only Battle UI callbacks and action/move cursors are 2-boot verified; interactive controls stay false.
 *   storage_layout stays PKMN_STORAGE_CFRU_UNVERIFIED so ability slot and shiny state remain fail-closed (UNKNOWN) without Unbound-specific assumptions.
 */
static const GameMemoryConfig CONFIG_POKEMON_ODYSSEY = {
    .game_id = GAME_POKEMON_ODYSSEY,
    .game_name = "Pokemon Odyssey",
    .player_party_offset = 0x24284,
    .player_party_count_offset = 0x24029,
    .enemy_party_offset = 0x2402C,
    // gEnemyPartyCount is the byte immediately after gPlayerPartyCount (src/pokemon.c:59-60); 0x24028 is the linker's .ALIGN(4) padding byte.
    .enemy_party_count_offset = 0x2402A,
    .battle_mons_offset = 0x23BE4,
    .battle_mons_size = 88,
    .battle_mons_hp_offset = 0x28,
    .battle_mons_stat_stages_offset = 0x18,
    .battler_party_indexes_offset = 0x23BCE,
    .battlers_count_offset = 0x23BCC,
    .battle_type_flags_offset = 0x22B4C,
    .battle_outcome_offset = 0x23E8A,
    .battler_positions_offset = 0x23BD6,
    .absent_battler_flags_offset = 0x23D70,
    .battle_weather_offset = 0x23F1C,
    .side_statuses_offset = 0x23DDE,
    .side_statuses_stride = 2,
    .side_status_reflect_mask = 0x1,
    .side_status_light_screen_mask = 0x2,
    .statuses3_offset = 0x23DFC,
    .run_turn_actions_func_ptr = 0x080155C9,
    .battle_main_func_gba_address = 0x03004F84,
    .action_selection_func_ptr = 0x08014041,
    .battler_controller_funcs_gba_address = 0x03004FE0,
    .action_selection_cursor_gba_address = 0x02023FF8,
    .move_selection_cursor_gba_address = 0x02023FFC,
    .handle_input_choose_action_func_ptr = 0x0802E439,
    .handle_input_choose_move_func_ptr = 0x0802EA11,
    .controller_wait_for_string_func_ptr = 0x08030611,
    .main_struct_gba_address = 0x030030F0,
    .main_in_battle_byte_offset = 0x439,
    .main_in_battle_bit = 1,
    .save_block1_ptr_gba_address = 0x03005008,
    .save_block1_base_gba_address = 0x0202552C,
    .save_block1_aslr_range = 4,
    // CFRU/FireRed extent for bounds only; not runtime-verified.
    .save_block1_size = 15720,
    .save_block1_pos_offset = 0x0,
    .save_block1_location_offset = 0x4,
    .save_block1_escape_warp_offset = 0x24,
    .location_max_map_group = 56,
    .pokemon_storage_ptr_gba_address = 0x03005010,
    .pokemon_storage_base_gba_address = 0x02029314,
    .pokemon_storage_aslr_range = 4,
    .pokemon_storage_size = 33744,
    .pc_box_current_offset = 0x0,
    .pc_box_mons_offset = 0x4,
    .pc_box_count = 14,
    .pc_box_slots = 30,
    .pc_box_mon_stride = 80,
    .pc_box_species_info_gba_address = 0x08254784,
    .pc_box_species_dex_gba_address = 0x08251FEE,
    .pc_box_rev1_rom_shift = 0,
    .storage_layout = PKMN_STORAGE_CFRU_UNVERIFIED,
    .player_party_policy = PARTY_DISCOVERY_AUTHORITATIVE_STATIC,
    .battle_state_model = BATTLE_STATE_CFRU_CAPTURED,
    .battle_type_flags_wild_single = 0x4,
    .live_battler_family = LIVE_BATTLER_FAMILY_CFRU_NO_EXT,
    .live_battler_wild_single = true,
    .has_evs = true,
    .has_ivs = true,
};

/* Indexed by GbaGameId; GAME_UNKNOWN stays NULL. */
static const GameMemoryConfig* const GAME_CONFIGS[] = {
    [GAME_EMERALD] = &CONFIG_EMERALD,
    [GAME_FIRERED] = &CONFIG_FIRERED,
    [GAME_LEAFGREEN] = &CONFIG_LEAFGREEN,
    [GAME_RUBY] = &CONFIG_RUBY,
    [GAME_SAPPHIRE] = &CONFIG_SAPPHIRE,
    [GAME_GHOST_GREY] = &CONFIG_GHOST_GREY,
    [GAME_RADICAL_RED] = &CONFIG_RADICAL_RED,
    [GAME_HEART_AND_SOUL] = &CONFIG_HEART_AND_SOUL,
    [GAME_UNBOUND] = &CONFIG_UNBOUND,
    [GAME_ROWE_2_1_9_1] = &CONFIG_ROWE_2_1_9_1,
    [GAME_EMERALD_LEGACY] = &CONFIG_EMERALD_LEGACY,
    [GAME_EMERALD_KAIZO] = &CONFIG_EMERALD_KAIZO,
    [GAME_EMERALD_IMPERIUM] = &CONFIG_EMERALD_IMPERIUM,
    [GAME_EMERALD_SEAGLASS] = &CONFIG_EMERALD_SEAGLASS,
    [GAME_POKEMON_LAZARUS] = &CONFIG_POKEMON_LAZARUS,
    [GAME_GS_CHRONICLES] = &CONFIG_GS_CHRONICLES,
    [GAME_POKEMON_ODYSSEY] = &CONFIG_POKEMON_ODYSSEY,
};

/* First match wins: hack keywords, then retail title prefixes. */
typedef struct {
    GbaGameId game_id;
    bool prefix;       // match only at the start of the title
    const char* text;
} RomTitleRule;

static const RomTitleRule ROM_TITLE_RULES[] = {
    {GAME_GHOST_GREY, false, "GHOST"},
    {GAME_GHOST_GREY, false, "GREY"},
    {GAME_RADICAL_RED, false, "RADICAL"},
    {GAME_HEART_AND_SOUL, false, "HEARTSOUL"},
    {GAME_HEART_AND_SOUL, false, "HNS"},
    {GAME_HEART_AND_SOUL, false, "HEART"},
    {GAME_UNBOUND, false, "UNBOUND"},
    {GAME_EMERALD, true, "POKEMON EMER"},
    {GAME_FIRERED, true, "POKEMON FIRE"},
    {GAME_LEAFGREEN, true, "POKEMON LEAF"},
    {GAME_RUBY, true, "POKEMON RUBY"},
    {GAME_SAPPHIRE, true, "POKEMON SAPP"},
};

#endif /* DUALDEX_GAMEDATA_CONFIGS_GEN_H */
