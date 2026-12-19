# CFRU Live Battle & Read-Only Battle UI Evidence (2-boot)

Tasks `W4-CFRU-LIVE-BATTLE` and `W5-CFRU-GSC-BATTLE-AND-UI`. Sanitized numeric results only: no
ROM, save, RAM or save-state bytes, no host paths, no game text. Machine-readable records live in
`tools/rom-evidence/evidence/`.

## Method

A headless mGBA libretro core drove the **production** native readers
(`pokemon_read_battle_lifecycle`, `pokemon_read_player_party_gba`, `pokemon_read_enemy_party_gba`,
`pokemon_resolve_active_enemy`, `pokemon_read_battle_stat_stages_gba`, `pokemon_read_battle_ui_gba`)
through the production libretro host, with independent raw reads of the candidate globals on every
frame. Each ROM was cold-booted twice, with 0 and 60 idle frames of start-up jitter. Unbound booted
from a private battery save that is never committed; Radical Red, GS Chronicles (Route 29 tall
grass after talking to Mom), and Pokémon Odyssey used headless new-game routes.

## Result per ROM

| ROM (profile) | Evidence file | Captured modes (`gBattleTypeFlags`, battlers) | `battleStateReadVerified` | Read-only Battle UI & cursors (`battleUiVerified` / `commandCursorVerified` / `moveCursorVerified`) |
|---|---|---|---|---|
| Unbound 2.1.1.1 candidate (`unbound`) | `unbound-live-battle-2boot.json` | wild single (`0x4`, 2) incl. a player switch; two-opponent trainer double (`0x20000D`, 4) incl. opponent faints | `true` | `true` (2-boot action/move menu + cursor sweep + `RunTurnActions` + teardown) |
| Radical Red 4.10 (`radical_red`) | `radical-red-4_10.json` → `live_battle_verification` & `battle_ui_verification` | trainer single (`0xC`, 2) | `true` | `true` (2-boot action/move menu + cursor sweep + `RunTurnActions` + teardown) |
| GS Chronicles 2.7.6 (`gs_chronicles`) | `gs-chronicles-2_7_6.json` → `live_battle_verification` | wild single (`0x4`, 2) incl. non-KO turn with live Attack stage `-1` and `RUN` teardown | `true` | `true` (2-boot action/move menu + cursor sweep + `RunTurnActions` + teardown) |
| Pokémon Odyssey 4.1 (`pokemon_odyssey`) | `pokemon-odyssey-4_1.json` → `live_battle_verification` & `battle_ui_verification` | wild single (`0x4`, 2) | `true` | `true` (2-boot action/move menu + cursor sweep + `RunTurnActions` + teardown) |

`moveSelectionVerified` and `interactiveControlsVerified` stay `false` on all four profiles (read-only UI observation only; no automated battle button injection).

## Shared CFRU battle & Battle UI globals

Identical across all four 2-boot-verified FireRed Rev 0 CFRU ROMs (Unbound 2.1.1.1, Radical Red 4.10, GS Chronicles 2.7.6, and Pokémon Odyssey 4.1).

| Symbol | Address |
|---|---|
| `gBattleTypeFlags` | `0x02022B4C` |
| `gBattlersCount` | `0x02023BCC` |
| `gBattlerPartyIndexes` | `0x02023BCE` |
| `gBattlerPositions` | `0x02023BD6` |
| `gCurrentTurnActionNumber` | `0x02023BE2` |
| `gBattleMons` (`0x58` each) | `0x02023BE4` |
| `gAbsentBattlerFlags` | `0x02023D70` |
| `gBattleOutcome` | `0x02023E8A` |
| `gActionSelectionCursor` | `0x02023FF8` |
| `gMoveSelectionCursor` | `0x02023FFC` |
| `gEnemyPartyCount` / `gEnemyParty` | `0x0202402A` / `0x0202402C` |
| `gMain` (`inBattle` = `+0x439` bit 1) | `0x030030F0` |
| `gBattleMainFunc` | `0x03004F84` |
| `gBattlerControllerFuncs` | `0x03004FE0` |

FireRed Rev 0 ROM UI callback entry points (identical across all four ROMs; CFRU installs in-place Thumb trampolines at the original entry addresses where hooked):

| Callback | Address |
|---|---|
| `HandleTurnActionSelectionState` (`action_selection_func_ptr`) | `0x08014041` |
| `RunTurnActions` (`run_turn_actions_func_ptr`) | `0x080155C9` |
| `HandleInputChooseAction` (`handle_input_choose_action_func_ptr`) | `0x0802E439` |
| `HandleInputChooseMove` (`handle_input_choose_move_func_ptr`) | `0x0802EA11` |
| `CompleteOnInactiveTextPrinter` (`controller_wait_for_string_func_ptr`) | `0x08030611` |

`BattlePokemon`: hp `+0x28`, level `+0x2A`, max hp `+0x2C`, stat stages 1..7 at `+0x19..+0x1F`
(`+0x18` is not a stage), personality `+0x48`, OT id `+0x54`.

## What both boots agreed on

- The reader lifecycle is active only while `gMain.inBattle` is set. After exit the stale
  `gBattlersCount`, turn-action number, and IWRAM UI pointers remain in RAM, yet the reader reports
  no battle (`INACTIVE`), no enemy, no stat stages, and fail-closed UI state `5` (`UNKNOWN`).
- `gEnemyPartyCount` stays 0 for the whole battle on every captured ROM, so enemy occupancy comes
  from the mapped opponent battler, never from the count byte.
- `gCurrentTurnActionNumber` (`0x02023BE2`) walks `0 -> 1 -> 2` during non-KO turns while
  `gAbsentBattlerFlags` (`0x02023D70`) stays `0` on all four ROMs.
- Battlers bind to party records by personality and OT id; the published enemy level and HP match
  the battle record.
- Published stat stages equal the raw byte minus 6. A non-neutral stage was observed on Unbound,
  Radical Red, and GS Chronicles (`Attack = -1` after Growl); every stage observed on Odyssey was
  neutral.
- Read-only Battle UI (`pokemon_read_battle_ui_gba`): on both boots of all four ROMs, action menu
  returned `0x11111` (`state=1, battler=1, players=1`) with action cursor sweep `[1, 2, 4, 3, 1]`
  (raw `[0, 1, 3, 2, 0]`), move menu returned `0x11112` (`state=2`) with move cursor sweep
  `[1, 2, 1]` (raw `[0, 1, 0]`), turn execution observed `state=7` (`TURN_RUNNING`), and post-exit
  teardown returned `state=5` (`UNKNOWN`).
- Unbound: after a player switch the active player slot follows `gBattlerPartyIndexes`. In the
  two-opponent double the reader reports the enemy as ambiguous and names no single active enemy
  or player battler.

## Reader contract (`native/src/pokemon_reader.c`)

- Radical Red publishes an enemy only when the lifecycle is active, `gBattlersCount` is 2 and
  `gBattleTypeFlags` is exactly `0xC`; GS Chronicles and Odyssey only for exactly `0x4`. Every
  other mode names no enemy (unknown or ambiguous) while keeping the opponent tally.
- A mapped opponent battler whose party index is outside 0..5 yields no enemy snapshot.
- Stat stages and read-only Battle UI for all four CFRU ROMs are published only behind the
  `gMain.inBattle` lifecycle gate; Doubles and inactive states fail closed (`state=5`).
- ROM-free replays of these contracts are in `native/tests/test_memory_fixture.c` and
  `native/tests/test_pokemon_reader.c`.

## Calculator consequence

- **Unbound** (`CalcRuleset.UNBOUND_CFRU`): `CalcRequestBoundary` sends an observed active battle
  through `UnboundCalcInputs.prepareLiveBattleSingles`. A forecast is `ESTIMATED` only with
  verified battle-state reads, a trusted observed battler count of exactly 2, and complete
  battle observations for both active battlers. Unread battler count, Doubles, Terrain,
  unmodelled weather/items/abilities/moves, manual or party-shaped operands, and missing live
  state all refuse.
- **Radical Red / GS Chronicles / Odyssey** (`CalcRuleset.CFRU_TIER_B`): unchanged calculator
  policy; the profile flags open only the verified live battle-state and read-only Battle UI
  readers above.

## Not captured (fail closed)

- Unbound: single-opponent trainer (`0xC`), wild double (`0x5`), ordinary trainer double (`0xD`),
  in-game partner (`0x40000D`), player faint and forced replacement.
- Radical Red: wild single (`0x4`), every double / multi / partner mode, player switch, player faint.
- GS Chronicles: trainer single (`0xC`), every double / multi / partner mode, player switch, player faint.
- Odyssey: trainer single (`0xC`), every double / multi / partner mode, player switch, player faint, a
  non-neutral stat stage.
- All four CFRU ROMs: interactive battle move selection (`moveSelectionVerified = false`), party
  switching (`partySwitchVerified = false`), and `interactiveControlsVerified = false`.

## Known limitations

- A battler that changes species mid-battle keeps its party-record species in the reader (seen
  once on Unbound); level and HP still track the battle record. Transformed typing and stats are
  not published.
- The Calc tab still builds party-shaped Unbound operands, so its in-battle Unbound forecasts
  refuse with `LIVE_PARTICIPANT_STATE_UNKNOWN` until a native live-battler reader supplies
  battle-observed ability, types and item (`docs/UNBOUND_CALCULATOR_PLAN.md` §0).
