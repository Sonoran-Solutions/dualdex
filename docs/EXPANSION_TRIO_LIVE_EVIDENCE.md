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
| `battleUiVerified`, cursor flags, `interactiveControlsVerified` | `false` | `false` | `false` | Not probed; callbacks/cursors undeclared |
| PC Box | `PC_BOX_UNSUPPORTED` | `PC_BOX_UNSUPPORTED` | `PC_BOX_UNSUPPORTED` | Section 5 |

Not verified and kept fail-closed for all three: trainer battles, Doubles/Multi, battle-UI
callbacks and cursors, the H&S `BattlePokemon` runtime-state ABI (ability/types/item/volatiles),
field/side statuses, `gBattleStruct`, `SaveBlock1` flags/badges, and `SaveBlock3`.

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
- `pokemon_read_battle_ui_gba()` returned `5` (unknown) while ACTIVE and `0` otherwise.

---

## 4. What Changed in the Repo

- `gamedata/gen3/{emerald_imperium,emerald_seaglass,pokemon_lazarus}.json` declare the fields above
  (`native/src/gamedata_configs_gen.h` regenerated). `native/src/pokemon_reader.c` is unchanged.
- `app/src/main/assets/profiles/*.json` for the three profiles set `battleStateReadVerified: true`
  only.
- ROM-free tests: `native/tests/test_memory_fixture.c` (`test_wave2_expansion_replay`: relocated
  `SaveBlock1`, wild-Single lifecycle, `gCurrentTurnActionNumber = 0,1,2` vs `gAbsentBattlerFlags = 0`,
  ENDING, stale-global teardown), `native/tests/test_pokemon_reader.c` (per-build literals and
  undeclared UI/PC fields), and `Wave2ExpansionPackTest.kt`.

---

## 5. PC Storage (Observed, Not Shipped)

Static: `gPokemonStoragePtr` `0x03006220` / `0x030051C0` / `0x0300366C` (Imperium / Seaglass /
Lazarus), compiled `gPokemonStorage` `0x020113F8` / `0x0200FF6C` / `0x020120C8`, the same
128-byte ASLR window, `sizeof(PokemonStorage) = 0x8560`, 14 boxes x 30 slots x 80-byte `BoxPokemon`
(80-byte stride adds present, no 76-byte stride). Live: the pointer stayed inside the window on
both boots, all 14 box names were terminated at `+0x8344`, and all 14 wallpaper bytes were in domain
at `+0x83C2`; every box was empty in these new-game runs.

It stays `PC_BOX_UNSUPPORTED` because no occupied box slot was ever decoded through
`pokemon_read_pc_box_gba()` (new-game boxes are empty), `tools/gamedata/generate_gamedata.py`
requires vanilla species tables for 80-byte storage, and the reader's species filter does not cover
the expansion species domain. Promotion needs a deposited-mon capture on 2 boots plus that reader
support.

---

## 6. Remaining Gates

- Trainer and Doubles/Multi captures before relying on kinds other than `WILD_SINGLE`.
- Battle-UI callbacks and cursors (`battleUiVerified` and cursor flags stay `false`).
- PC Box (Section 5).
