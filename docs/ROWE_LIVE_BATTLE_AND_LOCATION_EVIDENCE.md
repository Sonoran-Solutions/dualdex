# R.O.W.E. v2.1.9.1 Data Tables, Location, Live Battle, UI, and PC Box Evidence

Target release: **Pokémon R.O.W.E. v2.1.9.1 Experimental** (`33,554,432` bytes, CRC32 `ad252fd3`, SHA-256 `fdf6a69e9556efd4b7ff96829c0fba85072e6d91c3ec96faed744765c4a772d3`).
Sanitized runtime evidence: [rowe-phase0-runtime.json](../tools/rom-evidence/evidence/rowe-phase0-runtime.json).

---

## 1. Verified ROM Numeric Tables (`gBaseStats` & `gBattleMoves`)

Generated via [generate_rowe_tables.py](../tools/rom-evidence/generate_rowe_tables.py) (numbers only, zero game text, SHA-256 pinned, verified ROM-free via `--verify` in `./ci.sh rowe-test` and `./ci.sh test`):

- **`gBaseStats`** (`0x08502C54`, `1960 × 64` bytes, SHA-256 `e1bfcfc8110b60470d2ad8475101cd75056d6cbcf3a42f0462f5cdd85b024f20` -> `RoweBaseStatsTable.kt`):
  - Little-endian `u16` base stats at `+0` (HP), `+2` (Atk), `+4` (Def), `+6` (Spe), `+8` (SpA), `+10` (SpD) (all observed values `<= 255`), and `type1`/`type2` (`0..18`, `18 = Fairy`) at `+12`/`+13`.
  - Captures all 115 R.O.W.E. species stat/type adjustments (e.g., Arbok Poison/Dark `75/95/75/65/79/80`, Raichu `70/100/55/100/80/110`) plus alternate-form slots (`1501..1959`).
- **`gBattleMoves`** (`0x08435298`, `943 × 56` bytes, SHA-256 `52978c7e16a4ec4191425c59686b35c4039460af41e80d6ca7415e132a49c9bc` -> `RoweMoveMetaTable.kt`):
  - `power` (`+2`), `type` (`+3`), `accuracy` (`+4`), `pp` (`+5`), and `split` (`+0x10`):
    - `0` = Physical (343 moves), `1` = Special (225 moves), `2` = Status (371 moves) -> `categoryVerified = true`.
    - `3` = Adaptive (3 moves: `344` Volt Tackle, `729` Shell Side Arm, `825` Seasonal Beam) -> **`categoryVerified = false`**: no single category is theirs. `TierBCalcInputs` calculates them as `Adaptive` (staged raw Attack strictly above staged raw Sp. Atk is Physical, otherwise Special) only when both abilities are stated, and otherwise still refuses with `TIER_B_MOVE_NOT_MODELLED`. Volt Tackle uses R.O.W.E.'s power of 90; Shell Side Arm and Seasonal Beam need the hydrated ROM pack; Shell Side Arm is also refused against contact-reading abilities (Tough Claws, Fluffy).
  - Move IDs `1..621` align 1-to-1 with `MoveDatabase` names (with R.O.W.E. power/type edits such as `Cut = 70 Steel Physical`, `Strength = 80 Fighting Physical`, `Fire Blast = 120 Fire Special`); IDs `622..942` omit Z-Moves and are served only when the exact ROM is hydrated.

---

## 2. Verified `SaveBlock1` Location (Wired into Production C Reader)

Static disassembly of `SetSaveBlocksPointers` (`0x080b2c40`) and `MoveSaveBlocks_ResetHeap` (`0x080b2c90`) plus 2-boot jittered (`jitter = 0, 60`) headless mGBA captures through production `pokemon_read_player_location_gba()`:

| Field | Value | Proof |
|---|---|---|
| `save_block1_ptr_gba_address` | `0x03004AFC` | Embedded symbol `gSaveBlock1Ptr` |
| `save_block1_base_gba_address` | `0x0202642C` | `SetSaveBlocksPointers` literal pool |
| `save_block1_aslr_range` | `128` (`offset & 0x7C`) | `movs r0, #0x7c; ands r4, r0` (`0x080b2c50`) |
| `save_block1_size` | `0x35F0` | `MoveSaveBlocks_ResetHeap` literal pool |
| `pos` / `location` / `escapeWarp` | `+0x00` / `+0x04` / `+0x24` | 2-boot live decode: Room `(25,40)` `(5,5)` -> Littleroot `(0,9)` `(15,9)` -> Route 101 `(0,16)` `(10,18)` |

---

## 3. Verified Live Battle, Enemy Party, and Battle UI (2-Boot Production C Proof)

Verified across 2 independent jittered boots (`jitter = 0, 60`, mGBA core SHA-256 `ca73e52df7d4c699c43c0f1d58dc757b9f40455f02bcc4db6f15f5566748eceb`) through the compiled production C readers (`pokemon_read_battle_lifecycle`, `pokemon_read_battle_presence_gba`, `pokemon_read_rowe_player_party_gba`, `pokemon_read_enemy_party_gba`, `pokemon_resolve_active_enemy`, and `pokemon_read_battle_ui_gba`):

### Lifecycle, Globals & Non-KO Turn Guard
| Field | Value | Proof |
|---|---|---|
| `main_struct_gba_address` / `inBattle` | `0x03002B90`, `+0x439` bit `1` | Embedded symbol `gMain`; `0 -> 2 -> 0` (overworld -> active -> post-exit) |
| `battle_type_flags_offset` | `0x24B6C` (`0x02024B6C`) | Embedded symbol `gBattleTypeFlags` (`0x00000004` wild single; `0x0000000c` Route 102 trainer single -> `BATTLE_KIND_TRAINER_SINGLE`) |
| `battlers_count_offset` | `0x24BF8` (`0x02024BF8`) | Embedded symbol `gBattlersCount` (`2`) |
| `battler_party_indexes_offset` | `0x24BFA` (`0x02024BFA`) | Embedded symbol `gBattlerPartyIndexes[4]` (`[0, 0]`) |
| `battler_positions_offset` | `0x24C02` (`0x02024C02`) | Disassembly `0x08033684` (`34` ROM hits) + 2-boot live `[0, 1, 255, 255]` |
| `absent_battler_flags_offset` | `0x24DBD` (`0x02024DBD`) | Embedded symbol `gAbsentBattlerFlags` (`63` ROM hits); stays `0` throughout full non-KO Turn 1 (wild + trainer) while `gCurrentTurnActionNumber` (`0x02024C0E`) steps `[0, 1, 2]` |
| `battle_outcome_offset` | `0x24F32` (`0x02024F32`) | Embedded symbol `gBattleOutcome` (`0 -> 4` on RUN; `0 -> 1` on wild/trainer KO) |
| `battle_mons_offset` / `size` | `0x24C10`, `96` bytes (`0x60`) | Embedded symbol `gBattleMons` (`905` ROM hits); `+0x00` **`species:11` bitfield** (`& 0x07FF`, proven on `0x0E26 -> 1574`), `+0x18` `statStages[8]` (live trainer Defense stage drop `6 -> 5` after Turn 1), `+0x20` `u16 ability`, `+0x2A` `hp`, `+0x2E` `maxHP`, `+0x4C` `personality`, `+0x58` `otId` |
| `enemy_party_offset` | `0x252F0` (`0x020252F0`) | Embedded symbol `gEnemyParty` (`6 × 76`-byte packed `PKMN_STORAGE_ROWE_76`). `gEnemyPartyCount` (`0x02025126`) stays `0` during both wild and Route 102 trainer battles and remains deliberately undeclared; `read_rowe_enemy_party()` publishes mapped, PID+OTID-verified (`+0x4C`/`+0x58`) active opponent battlers and syncs live HP from `gBattleMons` |

### Route 102 Trainer Battle 2-Boot Confirmation (`jitter = 0, 60`)
- Both jittered boots reached Route 102 `(0, 17, 33, 16)` and triggered `BATTLE_TYPE_TRAINER` (`gBattleTypeFlags = 0x0000000c`, `gEnemyPartyCount = 0`).
- Production C decoded `BATTLE_LIFECYCLE_ACTIVE` / `BATTLE_KIND_TRAINER_SINGLE`, `presence = 1`, `active_player_slot = 0`, `enemy_count = 1`, `ACTIVE_ENEMY_SLOT` (`slot = 0`, `battler = 1`), `ui = 1 (ACTION_MENU) -> 2 (MOVE_MENU) -> [7, 5, 4, 1]` across Turn 1 (`gCurrentTurnActionNumber = [0, 1, 2]`, `gAbsentBattlerFlags = [0]`), live stat stage change (`6 -> 5` at `+0x18` on `jitter = 0`), and clean post-KO teardown (`BATTLE_LIFECYCLE_INACTIVE`, `presence = 0`, `enemy_count = 0`, `ACTIVE_ENEMY_NONE_ACTIVE`, `ui = 5` on `jitter = 60`).
- **Doubles remain fail-closed at the calculator/UI layer** until multi-battler Doubles captures are separately recorded. The extended Tier-B coverage and its limits are in [EXPANSION_TRIO_LIVE_EVIDENCE.md](EXPANSION_TRIO_LIVE_EVIDENCE.md) (Section 3c); it changes no live-read gate here.

### Live Battle Calculator ABI & Field/Side/Volatile Globals (2-Boot Wild + Route 102 Trainer Verified)
Recorded under `live_battle_calc_abi_verification` and `wave6_weather_bitmasks_and_trainer_verification` in `rowe-phase0-runtime.json`:
- **2-boot `BattlePokemon` (`0x60`) verification (`jitter = 0, 60`, wild single `0x4` + Route 102 trainer single `0xC`):** confirmed `+0x00` `species:11` (`684`, `43`, `882`, `261`, `222`, `16`), `+0x02..+0x0B` stats, `+0x0C..+0x13` `moves[4]`, `+0x18..+0x1F` `statStages`, `+0x20` `u16 ability`, `+0x22..+0x24` **0-based** `types[3]` (`9 = TYPE_MYSTERY`), `+0x2A` `hp`, `+0x2C` `level`, `+0x2E` `maxHP`, `+0x30` `u16 item`, `+0x4C` `personality`, `+0x50` `u32 status1`, `+0x58` `otId`. In the Route 102 Trainer Singles (`0xC`) 2-boot pass through production `pokemon_read_live_battler_state_gba()`, both boots returned `LIVE_BATTLER_OBSERVED` pre- and post-Turn-1 (`j=0`: enemy HP `20 -> 7`; `j=60`: enemy HP `20 -> 11`), with `battle_weather == field_statuses == side_status == statuses3 == statuses4 == 0`.
- **Field/side/volatile EWRAM globals (Wave 6 Capstone disassembly proof + live verification):**
  - `gBattleWeather 0x02024FD4` (`74` ROM literal-pool hits; `TryChangeWeather` `0x0804B318` literal `[0x0804B358]`, `sWeatherTable` `0x0842C726` `[0x0804B35C]`, `ClearWeather` `0x0805B02C` `[0x0805B048]` clearing via `& 0x000001FF` `[0x0805B04C]`; replaces PR #254's `0x02024E26`, which was `gMoveResultFlags` and went non-zero `0x4` on Turn 1 of `jitter = 60`!).
  - `gFieldStatuses 0x02025108` (`122` ROM literal-pool hits; corroborated across 3 independent functions: `InitBattle` clear `0x0803F078` `[0x0803F108]` right beside `gBattleWeather` `[0x0803F114]` and `gHitMarker` `[0x0803F118]`, `TERRAIN_ANY = 0x03C0` check `0x080378A2` `[0x080378BC]`, and `GetTerrainType` `0x0804B37E` `[0x0804B390]`; replaces PR #254's `0x02024E28`, which was `gHitMarker`).
  - `gSideStatuses 0x02024E34` (stride 4, `96` hits), `gStatuses3 0x02024E64` (stride 4, `155` hits), `gStatuses4 0x02024E74` (stride 4, `9` hits) — audited and confirmed exact.
- **ROM-disassembly-proven `gBattleWeather` bitmasks (`ROM_DISASM_VERIFIED_CLEAR_LIVE_BASELINE`):** 6-byte `sWeatherTable` (`0x0842C726`) decodes `[1]` Rain `0x0001`/`0x0004` (`rock=69`), `[2]` Sun `0x0020`/`0x0040` (`rock=71`), `[3]` Sandstorm `0x0008`/`0x0010` (`rock=74`), `[4]` Hail `0x0080`/`0x0100` (`rock=72`), and `ClearWeather` masks `0x01FF`. `CalcRequestBoundary` (`ROWE_0BASED`) accepts only exact single-bit `0x0000` (clear), `0x0001` (`Rain`), `0x0008` (`Sand`), and `0x0020` (`Sun`), failing closed (`FIELD_CONDITION_NOT_MODELLED`) on Downpour (`0x0002`), Permanent (`0x0004`/`0x0010`/`0x0040`), Hail (`0x0080`/`0x0100`), high/source-assumed bits (`0x0200..0x8000`), overworld two-bit pairs (`0x0005`/`0x0018`/`0x0060`), and any multi-bit mask.
- **ROM ability table (`0x08422C58`, stride 21):** all `32/32` modelled Expansion abilities match (ID `31` uses Gen 3 spelling `"Lightningrod"`). `pokemon_read_live_battler_state_gba()` allows `BATTLE_KIND_WILD_SINGLE` and `BATTLE_KIND_TRAINER_SINGLE` on R.O.W.E., enforces `hp > 0`, and `CalcRequestBoundary` rebinds ordinary weather + defender Reflect/Light Screen authoritatively while failing closed on unmodelled weather masks, terrain (`gFieldStatuses != 0`), non-screen defender side statuses, any non-zero `statuses3`/`statuses4`, or moves absent from live `moves[4]`.

### Battle UI Callbacks & Cursors (Read-Only)
| Field | Value | Proof |
|---|---|---|
| `battle_main_func_gba_address` | `0x03004A64` | Disassembly `0x0803CE00` (`40` ROM hits) + 2-boot live transitions |
| `action_selection_func_ptr` | `0x08040E49` | `HandleTurnActionSelectionState` (2-boot live verified) |
| `run_turn_actions_func_ptr` | `0x080433C1` | `RunTurnActions` (2-boot live verified -> UI state `7` `TURN_RUNNING`) |
| `battler_controller_funcs_gba_address` | `0x03004AD0` | Embedded symbol `gBattlerControllerFuncs[4]` |
| `handle_input_choose_action_func_ptr` | `0x08075791` | `HandleInputChooseAction` (2-boot live -> UI state `1` `ACTION_MENU`) |
| `handle_input_choose_move_func_ptr` | `0x080760B1` | `HandleInputChooseMove` (2-boot live -> UI state `2` `MOVE_MENU`) |
| `controller_wait_for_string_func_ptr` | `0x08077EF5` | `CompleteOnInactiveTextPrinter` (disassembly `0x08077EF4` + 2-boot live -> UI state `8`) |
| `action_selection_cursor_gba_address` | `0x020250B4` | Embedded symbol `gActionSelectionCursor[4]`; 2-boot verified `[0, 1, 3, 2, 0]` (1-based `[1, 2, 4, 3, 1]`) |
| `move_selection_cursor_gba_address` | `0x020250B8` | Embedded symbol `gMoveSelectionCursor[4]`; 2-boot verified `[0, 1, 0]` (1-based `[1, 2, 1]`) |

Interactive controls (`moveSelectionVerified`, `partyCursorVerified`, `partyActionMenuVerified`, `partySwitchVerified`, `interactiveControlsVerified`) remain `false`.

---

## 4. Verified PC Box Storage (`21 × 30 × 52`-Byte `BoxPokemon`)

Disassembly of `SetSaveBlocksPointers` (`0x080b2c62`), `MoveSaveBlocks_ResetHeap` (`0x080b2cd2`), `StorageGetCurrentBox` (`0x08121b50`), `StorageSetCurrentBox` (`0x08121b5c`), `GetBoxMonDataAt` (`0x08121b74`), and `GetBoxMonData` (`0x0809b120`) plus 2-boot jittered (`jitter = 0, 60`) live verification through production `pokemon_read_pc_box_gba()`:

| Field | Value | Proof |
|---|---|---|
| `pokemon_storage_ptr_gba_address` | `0x03004B04` | `SetSaveBlocksPointers` (`0x080b2c62`), `37` ROM literal hits |
| `pokemon_storage_base_gba_address` | `0x02029A9C` | `SetSaveBlocksPointers` (`0x080b2c64`) |
| `pokemon_storage_aslr_range` | `128` (`offset & 0x7C`) | Lockstep ASLR delta with `gSaveBlock1Ptr` (`+88` at `jitter=0`, `+120` at `jitter=60`) |
| `pokemon_storage_size` | `0x80D0` (`32,976` bytes) | `MoveSaveBlocks_ResetHeap` (`0x080b2cd8`) |
| `pc_box_current_offset` / `pc_box_mons_offset` | `0` / `4` | `StorageGetCurrentBox` (`+0`) & `GetBoxMonDataAt` (`+4`) |
| `pc_box_count` / `pc_box_slots` / `pc_box_mon_stride` | `21` / `30` / `52` (`0x34`) | `cmp r0, #0x14; cmp r3, #0x1d; movs r1, #0x34` (`GetBoxMonDataAt`), `21 × 30 × 52 = 32,760` bytes; `GetBoxMonData` proves bytes `0x00..0x33` match `RoweRawSlot[0x00..0x33]` (`rowe_raw_decode_box_slot`) |

Across both jittered boots, production `pokemon_read_pc_box_gba()` returned `PC_BOX_AVAILABLE` for all `21/21` boxes (`0` failed, `current_box = 0`) and failed closed (`PC_BOX_UNREADABLE`) for `box_index = 21` and out-of-window ASLR pointers.

---

## 5. Wired Configuration & ROM-Free Fixtures

- Wired into [rowe_2_1_9_1.json](../gamedata/gen3/rowe_2_1_9_1.json) (`native/src/gamedata_configs_gen.h`) and [rowe.json](../app/src/main/assets/profiles/rowe.json) (`battleStateReadVerified: true`, `battleUiVerified: true`, `commandCursorVerified: true`, `moveCursorVerified: true`, `interactiveControlsVerified: false`).
- Covered by ROM-free C unit & replay fixtures in `native/tests/test_rowe_raw_decoder.c`, `native/tests/test_pokemon_reader.c`, and `native/tests/test_memory_fixture.c` (ASan + UBSan clean via `./ci.sh rowe-sanitize`).
