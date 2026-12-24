# Expansion Trio Location, Live Battle, and PC Storage Evidence

Targets (exact release ROMs, `pokeemerald-expansion`, `PKMN_STORAGE_EXPANSION`):

| Profile | Release | SHA-256 | Evidence manifest |
|---|---|---|---|
| `emerald_imperium` (`gameId` 13) | Emerald Imperium v1.3.1 | `79bfd6266f7980452c864a20ffe47783b8bb91ec9957174ed416b77d3facb3a0` | [emerald-imperium-1_3_1.json](../tools/rom-evidence/evidence/emerald-imperium-1_3_1.json) |
| `emerald_seaglass` (`gameId` 14) | Emerald Seaglass v3.0 | `6098296dca53655bb51493658d74ba206abe6bacbbe60db8d4f497367926809f` | [emerald-seaglass-3_0.json](../tools/rom-evidence/evidence/emerald-seaglass-3_0.json) |
| `pokemon_lazarus` (`gameId` 15) | Pokemon Lazarus v2.0 | `d756b2783dede0bb2c534d1f07713bef733cf53500388e3912f14220a7e16e97` | [pokemon-lazarus-2_0.json](../tools/rom-evidence/evidence/pokemon-lazarus-2_0.json) |

Each manifest gained two sanitized sections: `static_layout_verification` (addresses and
instruction/literal counts only) and `live_runtime_verification` (decoded reader outputs only).
No ROM, save, RAM bytes, host paths, or game text are committed.

Method: Thumb literal-pool census and disassembly of `SetSaveBlocksPointers` /
`MoveSaveBlocks_ResetHeap`, then 2-boot (`jitter = 0, 60` frames) headless mGBA runs
(core SHA-256 `ca73e52d…`) from a new game, read exclusively through the production C readers
(`pokemon_read_battle_lifecycle`, `pokemon_read_player_party_gba`, `pokemon_read_enemy_party_gba`,
`pokemon_resolve_active_enemy`, `pokemon_read_battle_stat_stages_gba`,
`pokemon_read_player_location_gba`, `pokemon_read_battle_presence_gba`,
`pokemon_read_battle_ui_gba`, `pokemon_read_pc_box_gba`) against the committed
`gamedata/gen3/*.json` configs.

---

## 1. Capability Verdict

| Capability | Imperium 1.3.1 | Seaglass 3.0 | Lazarus 2.0 | Basis |
|---|---|---|---|---|
| Party (`isVerified`, `memoryLayoutVerified`) | `true` (unchanged) | `true` (unchanged) | `true` (unchanged) | Earlier party-loaded verification |
| `SaveBlock1` location (gamedata `save_block1_*`) | **verified** | **verified** | **verified** | Section 2 |
| `battleStateReadVerified` | **`true`** | **`true`** | **`true`** | Section 3 (wild Singles, 2 boots) |
| `battleUiVerified`, `commandCursorVerified`, `moveCursorVerified` | **`true`** | **`true`** | **`true`** | Section 4 (read-only UI + cursors, 2 boots) |
| `moveSelectionVerified`, `partyCursorVerified`, `interactiveControlsVerified` | `false` | `false` | `false` | Interactive battle controls remain fail-closed |
| PC Box (`14 × 30 × 80B` Expansion) | **`PC_BOX_AVAILABLE`** | **`PC_BOX_AVAILABLE`** | **`PC_BOX_AVAILABLE`** | Section 5 (14/14 boxes, 2 boots; `occupied_slots: 0` in new-game runs) |

Not verified and kept fail-closed: Pokemon Lazarus trainer battles (custom early overworld has no
trainer battle before story progression), Doubles/Multi on all three, interactive battle controls
(`moveSelectionVerified` / `partySwitchVerified` / `interactiveControlsVerified`), `gBattleStruct`,
`SaveBlock1` flags/badges, and `SaveBlock3`.
Live-battle calculator reads (`pokemon_read_live_battler_state_gba`) are positively gated to
2-boot-verified `BATTLE_KIND_WILD_SINGLE` + `BATTLE_KIND_TRAINER_SINGLE` on Emerald Imperium and
Emerald Seaglass, and `BATTLE_KIND_WILD_SINGLE` only on Pokemon Lazarus (Sections 3a–3b). They fail
closed on any non-zero terrain/room (`gFieldStatuses`), non-screen defender side status
(`gSideStatuses`), volatile (`gStatuses3`/`gStatuses4`), unmodelled weather bitmasks, or fainted
battler (`hp == 0`).

---

## 2. `SaveBlock1` Location

`SetSaveBlocksPointers` masks the random offset with `0x7C` (128-byte, 4-aligned ASLR window).

| Field | Imperium | Seaglass | Lazarus |
|---|---|---|---|
| `SetSaveBlocksPointers` | `0x0816D2F0` | `0x0815EDB0` | `0x0816E9C4` |
| `save_block1_ptr_gba_address` | `0x03006218` | `0x030051B8` | `0x03003664` |
| `save_block1_base_gba_address` | `0x0200DB34` | `0x0200C958` | `0x0200E50C` |
| `save_block1_size` | `0x3844` | `0x3594` | `0x3B3C` |
| `pos` / `location` / `escapeWarp` | `+0x00` / `+0x04` / `+0x24` | same | same |
| Live checkpoints (2 boots) | 10 | 6 | 10 |
| Distinct ASLR offsets observed | 6 | 6 | 9 |

Every checkpoint (lab, town/city, route, grass, after battle; Lazarus also re-enters the lab so
`escapeWarp` changes) returned `is_valid = true` from `pokemon_read_player_location_gba()` and
matched an independent raw read of the relocated `SaveBlock1` for map group/num, position, and
escape warp. The pointer moved between checkpoints in every run, exercising the relocation.

---

## 3. Live Battle Globals

Shared by all three builds: `gBattleTypeFlags 0x020002C0`, `gBattlersCount 0x02000344`,
`gBattlerPartyIndexes 0x02000348`, `gBattlerPositions 0x02000350`,
`gCurrentTurnActionNumber 0x0200035C`, `gBattleMons 0x02000360` (`sizeof(BattlePokemon) = 0x60`,
`statStages +0x18`, `hp +0x2A`), `gAbsentBattlerFlags 0x0200050D`, `gMain.inBattle` at `+0x439`
bit 1. Per build:

| Symbol | Imperium | Seaglass | Lazarus |
|---|---|---|---|
| `gMain` | `0x03004218` | `0x030014B4` | `0x030014B8` |
| `gBattleOutcome` | `0x020006A0` | `0x02000698` | `0x020006A0` |

`gMain` correction: the earlier `ram_symbols_candidate.gMain` values (`0x030063C4`, `0x030056CC`,
`0x03003BC0`) are `gTasks`. The verified addresses come from `InitMainCallbacks` /
`MoveSaveBlocks_ResetHeap` literals and the live `inBattle` transition.

### `gAbsentBattlerFlags` is not `gCurrentTurnActionNumber`

The byte 4 bytes before `gBattleMons` (`0x0200035C`) is `gCurrentTurnActionNumber`: statically it is
used with increment/compare-against-register stores (1 increment site, 0 OR/BIC stores), while
`0x0200050D` is used mostly through bit tests and OR/BIC stores (124 / 79 / 109 bit tests, 9 / 11 / 12
OR+BIC stores, 0 increments for Imperium / Seaglass / Lazarus). Live, on a deliberately non-KO turn (a stat-lowering move, both battlers alive afterwards)
in every one of the 8 observed battles:

- `gCurrentTurnActionNumber` cycled `0 -> 1 -> 2` and rested at `2`;
- `gAbsentBattlerFlags` stayed `0` on every ACTIVE frame of every turn (`absent_nonzero_frames = 0`
  over 13,646 / 21,693 / 17,377 ACTIVE frames for Imperium / Seaglass / Lazarus);
- both battlers resolved on every settled ACTIVE frame (`unresolved_active_frames = 0`), and the
  enemy Attack stage read `-1` through `pokemon_read_battle_stat_stages_gba()`.

Seaglass's second battle additionally starts with a stale `gCurrentTurnActionNumber = 2` from the
previous battle while `gAbsentBattlerFlags` is `0`.

### Lifecycle

Wild Singles, 2 boots per build (Imperium 2 battles, Seaglass 4, Lazarus 2):
`INACTIVE -> (INITIALIZING) -> ACTIVE (WILD_SINGLE, gBattlersCount 2, positions [0,1], party indexes [0,0])
-> ENDING (gBattleOutcome 1, enemy party withheld) -> INACTIVE`.

- At the action menu, production party/enemy HP and species matched raw `gBattleMons` in all battles.
- After exit, `gBattlersCount = 2`, `gBattleOutcome = 1`, and `gCurrentTurnActionNumber = 2` stay
  stale while `gMain.inBattle` is clear; the reader reports `INACTIVE`, no enemy, no active battler.
  (`gBattleMons` species words were observed cleared by teardown.)
- A battle that follows an earlier one briefly reads `ENDING` (stale `gBattleOutcome`) before
  `ACTIVE`; nothing battle-derived is published in that window.
- A few isolated ACTIVE frames (1 / 17 / 9 in total) returned a party count of `0` while the game
  re-encrypted a party slot; these fail closed and never produced a wrong mon.
- Prior to Wave 5 UI callback wiring, `pokemon_read_battle_ui_gba()` failed closed to `5` while ACTIVE and `0` otherwise; Wave 5 wires the verified read-only callbacks and cursors below (Section 4).

### 3a. Live Battle Calculator ABI & Field/Side/Volatile Globals (2-Boot Verified)

A second 2-boot (`jitter = 0, 60`) wild-Singles pass verified every `BattlePokemon` (`0x60`) field
read by `pokemon_read_live_battler_state_gba()` (`+0x00` species, `+0x02..+0x0B` stats, `+0x0C..+0x13`
`moves[4]`, `+0x18..+0x1F` `statStages`, `+0x20` `u16 ability`, `+0x22..+0x24` 1-based `types[3]`
with `10 = TYPE_MYSTERY`, `+0x2A` `hp`, `+0x2C` `level`, `+0x2E` `maxHP`, `+0x30` `u16 item`,
`+0x4C` `personality`, `+0x50` `u32 status1`, `+0x58` `otId`) plus the ROM ability tables and
battle-global field/side/volatile words (recorded in each manifest under
`live_battle_calc_abi_verification`):

| Symbol / Table | Imperium 1.3.1 | Seaglass 3.0 | Lazarus 2.0 |
|---|---|---|---|
| `gBattleWeather` (`u16`) | `0x02000754` (`TryChangeWeather` `0x080BC01C`) | `0x0200074C` (`TryChangeWeather` `0x080C11C8`) | `0x02000754` (`TryChangeWeather` `0x080C2150`) |
| `gFieldStatuses` (`u32`) | `0x02000874` (`TryChangeTerrain` `0x080A2FEA`) | `0x02000868` (`TryChangeTerrain` `0x080A8D60`) | `0x02000870` (`TryChangeTerrain` `0x080A9B66`) |
| `gSideStatuses[2]` (`u32`, stride 4) | `0x0200058C` (75 hits) | `0x02000584` (73 hits) | `0x0200058C` (72 hits) |
| `gStatuses3[4]` (`u32`, stride 4) | `0x020005D4` (154 hits) | `0x020005CC` (143 hits) | `0x020005D4` (142 hits) |
| `gStatuses4[4]` (`u32`, stride 4) | `0x020005E4` (30 hits) | `0x020005DC` (26 hits) | `0x020005E4` (29 hits) |
| ROM ability table (stride 28) | `0x087134A0` (`32/32`) | `0x086E15B0` (`32/32`) | `0x088DD968` (`31/32`; ID `47` custom -> fail-closed) |

### 3b. Wave 6 `gBattleWeather` / `gFieldStatuses` Correction, Weather Bitmasks, and 2-Boot `TRAINER_SINGLE` Proof

Recorded under `wave6_weather_bitmasks_and_trainer_verification` in each manifest:

- **PR #254 offset fix & 2-site `gFieldStatuses` corroboration:** Capstone Thumb disassembly of
  `TryChangeWeather`, `sWeatherTable`, `ClearWeather`, and `TryChangeTerrain` revealed that PR #254's
  initial addresses (`0x02000580`/`0x02000584` on Imperium & Lazarus, `0x02000578`/`0x0200057C` on
  Seaglass) were `gMoveResultFlags` (tested against `0x29 = MOVE_RESULT_NO_EFFECT`) and `gHitMarker`
  (observed non-zero `0x2000400`/`0x2000000` during Turn 1 on all three ROMs, plus `0x4` in
  `gMoveResultFlags` on Lazarus `jitter = 0`), while `gSideStatuses`, `gStatuses3`, and `gStatuses4`
  were exact. Each ROM's true `gFieldStatuses` (`100`/`100`/`108` ROM literal-pool hits) is
  independently corroborated at two separate functions: `TryChangeTerrain` (`0x080BC096` / `0x080C1242` /
  `0x080C21D2`, clearing `~TERRAIN_ANY = 0xFFFFEC3F`) and the terrain-setting move command
  (`0x080A2FEA` / `0x080A8D60` / `0x080A9B66`, testing `0x0080`/`0x0100`/`0x0200` and clearing
  `0xFFFFEC3F`). Imperium's `+4` delta relative to Lazarus (`0x02000874` vs `0x02000870`) is caused
  by 4 extra EWRAM bytes between `gBattleWeather` (`0x02000754`) and the `gBattleStruct` pointer
  (`0x02000830` vs `0x0200082C`), which shifts `gBattleStruct`, `gActionSelectionCursor` (`0x840` vs
  `0x83C`), `gMoveSelectionCursor` (`0x844` vs `0x840`), and `gFieldStatuses` uniformly by `+4`
  while keeping `gFieldStatuses - gActionSelectionCursor == +0x34` identical across all three builds.
  Rewiring to the ROM-proven offsets eliminated Turn-1 false refusals (`battle_weather == 0`,
  `field_statuses == 0` before and after Turn 1 across both boots).
- **ROM-disassembly-proven `gBattleWeather` bitmasks (`ROM_DISASM_VERIFIED_CLEAR_LIVE_BASELINE`):**
  All three builds share identical 6-byte `sWeatherTable` records `{u16 temp, u16 perm, u16 rock}`
  (`0x085221BC` Imperium, `0x084F8F54` Seaglass, `0x085A94DC` Lazarus): `[1]` Rain `0x0001`/`0x0004`
  (Damp Rock `69`), `[2]` Sun `0x0040`/`0x0080` (Heat Rock `71`), `[3]` Sandstorm `0x0010`/`0x0020`
  (Smooth Rock `74`), `[4]` Hail `0x0200`/`0x0400` (`72`), `[5]` Primal Sun `0x0100`, `[6]` Primal
  Rain `0x0008`, `[7]` Strong Winds `0x0800` (`TryChangeWeather` primal guard `0x00000908`), `[8]`
  Snow `0x1000`/`0x2000` (`72`), `[9]` Fog `0x4000`/`0x8000` — corroborated by `ClearWeather`
  (`0x08096634` / `0x0809B9F8` / `0x0809C9A0`) testing `0x000F` Rain, `0x0030` Sand, `0x01C0` Sun,
  `0x0600` Hail, `0x0800` Strong Winds, `0x3000` Snow, and `0x4000`/`0x8000` Fog. `CalcRequestBoundary`
  (`EXPANSION_1BASED`) accepts only exact single-bit ordinary weather: `0x0000` (clear), `0x0001`
  (`Rain`), `0x0010` (`Sand`), and `0x0040` (`Sun`), failing closed (`FIELD_CONDITION_NOT_MODELLED`)
  on Downpour (`0x0002`), Permanent (`0x0004`/`0x0020`/`0x0080`), Primal (`0x0008`/`0x0100`), Hail
  (`0x0200`/`0x0400`), Strong Winds (`0x0800`), Snow (`0x1000`/`0x2000`), Fog (`0x4000`/`0x8000`),
  overworld two-bit pairs (`0x0005`/`0x0030`/`0x00C0`), and any multi-bit mask.
- **2-boot (`jitter = 0, 60`) `TRAINER_SINGLE` live-battler ABI proof (Imperium & Seaglass):**
  Both jittered boots walked Route 101 -> Oldale -> Route 103 `(0, 18, 9, 3)` and triggered Rival
  May (`gBattleTypeFlags = 0x0C`, `BATTLE_KIND_TRAINER_SINGLE`). Production
  `pokemon_read_live_battler_state_gba()` returned `LIVE_BATTLER_OBSERVED` for both player and
  opponent pre- and post-Turn-1 (Imperium: Charmander `4` vs Mudkip `258`, enemy HP `20 -> 16`;
  Seaglass: Torchic `255` vs Mudkip `258`, enemy HP `20 -> 16`), with valid `moves[4]`, `ability`,
  1-based `types`, `hp/max_hp`, `pid`/`otid`, and `battle_weather == field_statuses == side_status ==
  statuses3 == statuses4 == 0`. `pokemon_read_live_battler_state_gba()` now allows
  `BATTLE_KIND_WILD_SINGLE || BATTLE_KIND_TRAINER_SINGLE` on Imperium and Seaglass (accepted
  residual: `classify_battle_kind` accepts non-multi/link/partner trainer single flag combinations
  such as `0x08` and `0x0C` while rejecting Doubles `0x01`, Link `0x02`, Multi `0x40`, Two-Opponents
  `0x8000`, and In-Game Partner `0x00400000`), while keeping Pokemon Lazarus strictly
  `BATTLE_KIND_WILD_SINGLE`-only (re-verified across 2 boots pre- and post-Turn-1 with the corrected
  `gBattleWeather`/`gFieldStatuses` offsets).

### 3c. Tier-B Calculator Coverage

Results for the Expansion ruleset (this trio and R.O.W.E.) remain `ESTIMATED`. The formulas follow
upstream `pokeemerald-expansion`; except for R.O.W.E.'s move table they are **not** ROM-verified
per hack. Live reads are gated exactly as in Sections 3a and 3b: the coverage below widens what a
request may state, not what is read from memory.

| Area | Request -> `TierBCalcInputs.kt` -> `expansion_tierb_calc_bundle.js` |
|---|---|
| Field | Four terrains with derived grounding; Snow, Hail, Harsh Sunlight, Heavy Rain, Strong Winds; Singles Reflect / Light Screen |
| Status | Burn, Frostbite (manual only), Poison, Toxic, Paralysis, Sleep, Freeze |
| Moves | Defense-targeting (Psyshock), Body Press, Foul Play, stage-ignoring, Knock Off, Acrobatics, HP- and status-scaled power, Stored Power, Weather Ball, Freeze-Dry, Flying Press, level / fixed damage, recoil, two-hit and two-to-five-hit |
| Abilities and items | Extended attacker, defender, aura, Ruin, and type-changing abilities; plates, Gems, Resist Berries, species-locked items |

- Multi-hit results are 16 values from the distribution of the total: exact minimum and maximum, with
  quantiles between them. They are not 16 individual rolls.
- Both abilities must be stated for terrain, any weather beyond Rain / Sun / Sand, any status beyond
  Burn, and every move in the Moves row. Terrain also needs both items, Knock Off the target's item,
  and Acrobatics and two-to-five-hit moves (Loaded Dice) the user's item. Missing state is refused.
- Terrain is manual-only: no live reader decodes it, so any request with a live-read participant that
  carries a terrain is refused.
- A raw status word must be exactly one status (sleep turns, one status bit, or Toxic with its counter).
  Combined or unknown bits are refused; the CFRU rulesets still accept only `0` and `16`.
- Final modifiers are ordered by unmodified battler speed, which every request carries.
- **Engine only, refused by the app:** Doubles (spread, screens, partner effects) and weight- or
  speed-scaled moves (Low Kick, Heavy Slam, Gyro Ball, Electro Ball). The engine models them when every
  operand is explicit, but `DamageCalculationRequest` carries no target count, partner state, weight,
  or effective speed.
- Also refused: abilities that read battle history (Supreme Overlord, Stakeout, Analytic, Slow Start,
  Protosynthesis, Quark Drive, Flash Fire on a Fire move); Flower Gift on a Cherrim in sun, because its
  form is not known; Parental Bond with a move that can change a stat the second strike reads, any
  guaranteed stat-stage move, or a Marvel Scale target; and Tera Blast.
- Tests: `tools/calc-bundler/test_expansion_tierb.js` pins the arithmetic;
  `TierBExpansionMechanicsTest.kt` executes every admitted move, ability, and item in the shipped
  bundle and covers the refusals.

---

## 4. Read-Only Battle UI & Cursors (2-Boot Production C Proof)

Verified statically via Thumb disassembly (`RunTurnActions` loading `gBattleOutcome` /
`gCurrentTurnActionNumber` / `gBattlersCount`, and `CompleteOnInactiveTextPrinter` calling
`IsTextPrinterActive(0)` -> `gBattlerControllerEndFuncs[battler]`) and live across 2 jittered boots
(`jitter = 0, 60`) through production `pokemon_read_battle_ui_gba()`:

| Field | Imperium 1.3.1 | Seaglass 3.0 | Lazarus 2.0 |
|---|---|---|---|
| `battle_main_func_gba_address` | `0x03004F88` | `0x03002280` | `0x03002284` |
| `action_selection_func_ptr` (`HandleTurnActionSelectionState`) | `0x0807DDD9` | `0x08083B99` | `0x08084D21` |
| `run_turn_actions_func_ptr` (`RunTurnActions`) | `0x08080299` | `0x08085E25` | `0x080870A1` |
| `battler_controller_funcs_gba_address` | `0x03004F5C` | `0x03002244` | `0x03002248` |
| `handle_input_choose_action_func_ptr` (`HandleInputChooseAction`) | `0x0805648D` | `0x0805CD35` | `0x0805D649` |
| `handle_input_choose_move_func_ptr` (`HandleInputChooseMove`) | `0x08056EA1` | `0x0805D5CD` | `0x0805DF0D` |
| `controller_wait_for_string_func_ptr` (`CompleteOnInactiveTextPrinter`) | `0x0805F68D` | `0x080666D1` | `0x08066DB5` |
| `action_selection_cursor_gba_address` | `0x02000840` | `0x02000834` | `0x0200083C` |
| `move_selection_cursor_gba_address` | `0x02000844` | `0x02000838` | `0x02000840` |

Across both jittered boots (`jitter = 0, 60`) for all three builds, `pokemon_read_battle_ui_gba()`
reported:
- Overworld / post-exit teardown (`BATTLE_LIFECYCLE_INACTIVE`): state `5` (`UNKNOWN`, cursors withheld);
- Battle intro -> Action Menu: `[5, 4, 1]`, with 1-based action cursor transitions `[1, 2, 4, 3, 1]`
  (`FIGHT -> BAG -> RUN -> POKEMON -> FIGHT`);
- Move Menu: state `2`, with 1-based move cursor transitions `[1, 2, 1]`;
- Non-KO Turn 1 execution (`RunTurnActions` -> back to `ACTION_MENU`): `[7, 5, 4, 1]`.

Interactive controls (`moveSelectionVerified`, `partyCursorVerified`, `partyActionMenuVerified`,
`partySwitchVerified`, `interactiveControlsVerified`) remain `false`.

---

## 5. PC Storage (`14 × 30 × 80`-Byte `PKMN_STORAGE_EXPANSION`, 2-Boot Proof)

Static Thumb disassembly confirms identical `struct PokemonStorage` layouts (`sizeof = 0x8560`,
`currentBox` at `+0`, `boxes` at `+4`, `14` boxes `0..13` (`cmp r0, #0xd`), `30` slots `0..29`
(`cmp r3, #0x1d`), `80`-byte (`0x50`) encrypted `BoxPokemon`, `128`-byte ASLR window):

| Field | Imperium 1.3.1 | Seaglass 3.0 | Lazarus 2.0 |
|---|---|---|---|
| `pokemon_storage_ptr_gba_address` | `0x03006220` | `0x030051C0` | `0x0300366C` |
| `pokemon_storage_base_gba_address` | `0x020113F8` | `0x0200FF6C` | `0x020120C8` |
| `StorageGetCurrentBox` / `StorageSetCurrentBox` / `GetBoxMonDataAt` | `0x081D784C` / `0x081D7858` / `0x081D786C` | `0x081C6C8C` / `0x081C6C98` / `0x081C6CAC` | `0x081E0DCC` / `0x081E0DD8` / `0x081E0DEC` |
| 2-boot ASLR offsets (`jitter = 0, 60`) | `+32`, `+56` | `+80`, `+100` | `+16`, `+112` |
| Production `pokemon_read_pc_box_gba()` (`0..13`) | `14/14 PC_BOX_AVAILABLE` (`0` failed) | `14/14 PC_BOX_AVAILABLE` (`0` failed) | `14/14 PC_BOX_AVAILABLE` (`0` failed) |
| Out-of-bounds (`box = 14`, `box = -2`) | `PC_BOX_UNREADABLE` | `PC_BOX_UNREADABLE` | `PC_BOX_UNREADABLE` |

**Empty-storage disclosure:** All 2-boot new-game runs observed `occupied_slots = 0` (every PC box
was empty at the start of a new game). Encrypted `PKMN_STORAGE_EXPANSION` 80-byte `BoxPokemon`
decryption (including Expansion species IDs `> 411`, e.g. `1001` and `700`, plus out-of-window ASLR
pointer refusal) is verified via ROM-free C replay fixtures in `native/tests/test_memory_fixture.c`
(`test_wave2_expansion_replay`) using the `PKMN_STORAGE_EXPANSION` species-domain support merged in
PR #244.

---

## 6. What Changed in the Repo

- `gamedata/gen3/{emerald_imperium,emerald_seaglass,pokemon_lazarus}.json` declare the verified
  location, battle lifecycle, read-only Battle UI + cursors, `14 × 30 × 80B` Expansion PC Box, and
  ROM-disassembly-proven live-battle field/side/volatile fields (`native/src/gamedata_configs_gen.h`
  regenerated), and `native/src/pokemon_reader.c` implements `pokemon_read_live_battler_state_gba()`
  gated to `BATTLE_KIND_WILD_SINGLE || BATTLE_KIND_TRAINER_SINGLE` on Imperium and Seaglass and
  `BATTLE_KIND_WILD_SINGLE` on Lazarus.
- `app/src/main/assets/profiles/{emerald_imperium,emerald_seaglass,pokemon_lazarus}.json` set
  `battleStateReadVerified: true`, `battleUiVerified: true`, `commandCursorVerified: true`, and
  `moveCursorVerified: true`, keeping `moveSelectionVerified`, `partyCursorVerified`, and
  `interactiveControlsVerified` at `false`.
- ROM-free tests: `native/tests/test_memory_fixture.c` (`test_wave2_expansion_replay`: relocated
  `SaveBlock1`, relocated `14 × 30 × 80B` Expansion PC storage + OOB/ASLR rejection, wild-Single
  lifecycle, `gCurrentTurnActionNumber = 0,1,2` vs `gAbsentBattlerFlags = 0`, Battle UI states
  `1 / 2 / 8 / 7 / 5` + cursors, ENDING, stale-global teardown), `native/tests/test_pokemon_reader.c`,
  `Wave2ExpansionPackTest.kt`, `RomHackProfileTest.kt`, and `ProfileSchemaValidatorTest.kt`.

---

## 7. Remaining Gates

- Pokemon Lazarus Trainer Singles capture (once story progression reaches a trainer) and Doubles/Multi captures on all three builds.
- Interactive battle controls (`moveSelectionVerified`, `partySwitchVerified`, `interactiveControlsVerified`).
- Live occupied-PC-box capture (post-deposit) when available on real saves.
