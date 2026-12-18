# R.O.W.E. v2.1.9.1 Data Tables, Location, and Live Battle Evidence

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
    - `3` = Adaptive (3 moves: `344` Volt Tackle, `729` Shell Side Arm, `825` Seasonal Beam) -> **`categoryVerified = false` (strictly refused by `TierBCalcInputs` with `TIER_B_MOVE_NOT_MODELLED`)**.
  - Move IDs `1..621` align 1-to-1 with `MoveDatabase` names (with R.O.W.E. power/type edits such as `Cut = 70 Steel Physical`, `Strength = 80 Fighting Physical`, `Fire Blast = 120 Fire Special`); IDs `622..942` omit Z-Moves and are served only when the exact ROM is hydrated.

---

## 2. Verified `SaveBlock1` Location (Wired into Production C Reader)

Static disassembly of `SetSaveBlocksPointers` (`0x080b2c40`) and `MoveSaveBlocks_ResetHeap` (`0x080b2d6c`) plus 2-boot jittered (`jitter = 0, 60`) headless mGBA captures through production `pokemon_read_player_location_gba()`:

| Field | Value | Proof |
|---|---|---|
| `save_block1_ptr_gba_address` | `0x03004AFC` | Embedded symbol `gSaveBlock1Ptr` |
| `save_block1_base_gba_address` | `0x0202642C` | `SetSaveBlocksPointers` literal pool |
| `save_block1_aslr_range` | `128` (`offset & 0x7C`) | `movs r0, #0x7c; ands r4, r0` (`0x080b2c50`) |
| `save_block1_size` | `0x35F0` | `MoveSaveBlocks_ResetHeap` literal pool |
| `pos` / `location` / `escapeWarp` | `+0x00` / `+0x04` / `+0x24` | 2-boot live decode: Room `(25,40)` `(5,5)` -> Littleroot `(0,9)` `(15,9)` -> Route 101 `(0,16)` `(10,18)` |

Wired into [rowe_2_1_9_1.json](../gamedata/gen3/rowe_2_1_9_1.json) (`native/src/gamedata_configs_gen.h`) and covered by ROM-free C fixtures in `test_rowe_raw_decoder.c` and `test_pokemon_reader.c`.

---

## 3. Observed Live Wild Battle Layout & Remaining Fail-Closed Gate

2-boot jittered (`jitter = 0, 60`) wild battle captures on Route 101 verified:

- **Lifecycle gate**: `gMain = 0x03002B90`, `inBattle` at `+0x439` bit `1` (mask `0x02`: `0x00` overworld -> `0x02` active battle -> `0x00` post-RUN teardown), `gBattleTypeFlags = 0x02024B6C` (`0x4`), `gBattlersCount = 0x02024BF8` (`2`), `gBattlerPartyIndexes = 0x02024BFA`, `gAbsentBattlerFlags = 0x02024DBD`, `gBattleOutcome = 0x02024F32` (`0 -> 4`), `gActionSelectionCursor = 0x020250B4` (`0 -> 1 -> 3`), `gMoveSelectionCursor = 0x020250B8` (`0 -> 1`).
- **`struct BattlePokemon` at `gBattleMons = 0x02024C10`**: **96-byte (`0x60`) stride** with:
  - `+0x00` (`u16`): **`species:11` bitfield** (observed `0x0E26` on Galarian Farfetch'd = species `1574` with bit 11 set; requires `& 0x07FF` masking!)
  - `+0x02..+0x0B`: `attack/defense/speed/spAttack/spDefense` (`5 × u16`)
  - `+0x0C..+0x13`: `moves[4]` (`4 × u16`); `+0x18..+0x1F`: `statStages[8]` (`8 × u8`)
  - `+0x20`: `ability` (`u16`); `+0x22..+0x24`: `type1/type2/type3` (`3 × u8`); `+0x25..+0x28`: `pp[4]` (`4 × u8`)
  - `+0x2A`: `hp` (`u16`); `+0x2C`: `level` (`u8`); `+0x2E`: `maxHP` (`u16`); `+0x30`: `item` (`u16`)
  - `+0x4C`: `personality` (`u32`); `+0x50`: `status1` (`u32`); `+0x54`: `status2` (`u32`); `+0x58`: `otId` (`u32`).
- **`gEnemyParty` (`0x020252F0`)**: packed 76-byte slots matching `PKMN_STORAGE_ROWE_76`; wild battles leave `gEnemyPartyCount` (`0x02025126`) at `0`.

**Why `battleStateReadVerified` stays `false` on `app/src/main/assets/profiles/rowe.json`**: `native/src/pokemon_reader.c` intentionally keeps `GAME_ROWE_2_1_9_1` / `PKMN_STORAGE_ROWE_76` fail-closed in `pokemon_read_battle_lifecycle()` and `pokemon_read_enemy_party_gba()`. Promoting `battleStateReadVerified: true` requires a dedicated `pokemon_reader.c` implementation for R.O.W.E.'s 76-byte enemy party and 96-byte `BattlePokemon` (`species & 0x07FF` bitfield) plus trainer/Doubles capture.
