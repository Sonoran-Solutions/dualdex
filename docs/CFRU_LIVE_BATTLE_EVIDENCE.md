# CFRU Live Battle & Read-Only Battle UI Evidence (2-boot)

Tasks `W4-CFRU-LIVE-BATTLE`, `W5-CFRU-GSC-BATTLE-AND-UI`, and `W6-CFRU-GSC-LIVE-CALC`. Sanitized
numeric results only: no ROM, save, RAM or save-state bytes, no host paths, no game text.
Machine-readable records live in `tools/rom-evidence/evidence/`.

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
| Radical Red 4.10 (`radical_red`) | `radical-red-4_10.json` → `live_battle_verification`, `battle_ui_verification` & `live_battle_calc_abi_verification` | trainer single (`0xC`, 2) & Route 1 wild single (`0x4`, 2) | `true` | `true` (2-boot action/move menu + cursor sweep + `RunTurnActions` + teardown) |
| GS Chronicles 2.7.6 (`gs_chronicles`) | `gs-chronicles-2_7_6.json` → `live_battle_verification` & `live_battle_calc_abi_verification` | wild single (`0x4`, 2) incl. non-KO turn with live Attack stage `-1` and `RUN` teardown | `true` | `true` (2-boot action/move menu + cursor sweep + `RunTurnActions` + teardown) |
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

`BattlePokemon` (`0x58` bytes): species `+0x00`, stats `+0x02..+0x0B`, `moves[4]` `+0x0C..+0x13`,
`+0x18` (`type3`, `20 = TYPE_BLANK` on Unbound, Radical Red & GS Chronicles; vanilla FireRed
`statStages[0]` `0..12` on Odyssey, validated `<= 12` and normalized to `20`), stat stages 1..7
`+0x19..+0x1F`, `u8 ability` `+0x20`, `type1`/`type2` `+0x21..+0x22`, hp `+0x28`, level `+0x2A`,
max hp `+0x2C`, `u16 item` `+0x2E`, personality `+0x48`, `u32 status1` `+0x4C`, OT id `+0x54`.

### Live Battle Calculator ABI & Field/Side/Volatile Globals (2-Boot + Disassembly Verified)

Recorded under `live_battle_calc_abi_verification` in each manifest (all **4/4 CFRU ROMs** verified):

| Symbol | Address | Scope & 2-Boot Observation |
|---|---|---|
| `gBattleWeather` (`u16`) | `0x02023F1C` | Shared (all 4 CFRU ROMs); observed `0` across all boots (`0x0001` Rain / `0x0008` Sand / `0x0020` Sun single-bit mapping is `SOURCE_APPROXIMATE`; all other non-zero masks fail closed) |
| `gSideStatuses[2]` (`u16`, stride 2) | `0x02023DDE` | Shared; observed `[0, 0]` across all boots |
| `gStatuses3[4]` (`u32`, stride 4) | `0x02023DFC` | Shared; observed `[0x00080000, 0x00080000]` (`STATUS3_SWITCH_IN_ABILITY_DONE`) on Unbound, Radical Red & GS Chronicles; `[0, 0]` on Odyssey |
| `gTerrainType` (`u8`) | `0x0203E028` | CFRU only (Unbound, Radical Red, GS Chronicles; 0 ROM hits on Odyssey); observed `0` |
| `gBattleCircusFlags` (`u32`) | `0x0203E044` | CFRU only (Unbound, Radical Red, GS Chronicles); observed `0` |
| `gNewBS` (`u32` EWRAM ptr) | `0x0203E038` | CFRU only (live target `0x020179B4`, Capstone-verified per-ROM struct offsets): Unbound `ability +0x7C+b` (`0x089C2B4C`), `gem +0x105 & 0x80` (`0x089D23C0`), `dynamax +0x1EA+b` (`0x089D9EDC`); GS Chronicles `ability +0x7C+b` (`0x09C7E4FC`), `gem +0x105 & 0x80` (`0x09C8D09C`), `dynamax +0x1EA+b` (`0x09C948B4`); Radical Red `ability +0x71+b` (`0x090755B0`), `gem +0xE7 & 0x02` (`0x090855A8`), `dynamax +0x1A6+b` (`0x0908D7BC`) |

- **GS Chronicles 2.7.6 ability width & `gNewBS` proof (Capstone disassembly + 2-boot live):**
  `GetAbilityLocation @ 0x09C7E4FC` and `GetAbilityLocationIgnoreMoldBreaker @ 0x09C7E538` read
  strictly `u8` at `gBattleMons[bank] + 0x20` (`0..255`), consulting `IsAbilitySuppressed @ 0x09C7E4E0`
  (`gStatuses3[b] & 0x08000000` and `IsAbilitySuppressedByBattleCircus @ 0x09C7E4C4` on
  `gBattleCircusFlags @ 0x0203E044`) and `(*gNewBS)[0x7C + b]`. `gBaseStats @ 0x09798E18` (1,313
  entries) has max ability byte `254` and folds Pure Power into `37` (Huge Power: Meditite 356 /
  Medicham 357) and Solid Rock into `101` (Filter: Camerupt 340). `gem_boost @ 0x09C8D09C` checks
  `(*gNewBS)[0x105] & 0x80` (with Rain mask `0x1007` and Sun mask `0x0860` on `gBattleWeather @
  0x02023F1C`), and `IsDynamaxed @ 0x09C948B4` reads `(*gNewBS)[0x1EA + b]`. Both Route 29 wild-single
  boots (`j=0, 60`) verified `pokemon_read_live_battler_state_gba()` for player & opponent (`type3=20`,
  `moves[4]`, `statuses3=0x00080000`, `*gNewBS=0x020179B4`, post-Growl `-1` Attack stage, and
  pre-overworld / post-RUN `UNAVAILABLE` teardown).
- **Radical Red 4.10 ability width & dual-Singles proof (Capstone disassembly + 2-boot wild & trainer):**
  `ABILITY(bank)` at `0x090757D0` executes `ldrb` at `gBattleMons[bank] + 0x20` (strictly `u8`,
  `0..255`), consulting `IsAbilitySuppressed @ 0x09075580` (`gStatuses3[b] & 0x08000000`,
  `gBattleCircusFlags`) and `GetAbilityLocation @ 0x090755B0` (`(*gNewBS)[0x71 + b]`).
  `PopulateDamageCalcStruct @ 0x09083F18` likewise stores `u8`. `gBaseStats @ 0x097B98EC` stores
  folded `u8` IDs (`37` Huge Power for Pure Power, `100` Solid Rock for Filter); IDs `256..264`
  exist only in cosmetic display `sAbilityNames @ 0x090E32C0`. Both Oak's Lab trainer single (`0xC`)
  and Route 1 wild single (`0x4`, including expanded Gen 9 species `1324`) are 2-boot verified
  through production battle and live-battler readers.
- **Pokémon Odyssey 4.1 non-CFRU layout proof:** `atk05_damagecalc` hook (`0x09215600`) uses `ldrb`
  at `gBattleMons + 0x20`, `+0x18` holds vanilla `statStages[0] = 6` on both boots, and CFRU extended
  globals (`gTerrainType`, `gBattleCircusFlags`, `gNewBS`) have 0 ROM hits.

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

- Radical Red publishes an enemy and live-battler snapshots only when the lifecycle is active,
  `gBattlersCount` is 2 and `gBattleTypeFlags` is `0xC` (trainer single) or `0x4` (wild single);
  GS Chronicles and Odyssey only for `0x4` (wild single). Every other mode names no enemy (unknown
  or ambiguous) while keeping the opponent tally.
- A mapped opponent battler whose party index is outside 0..5 yields no enemy snapshot.
- Stat stages and read-only Battle UI for all four CFRU ROMs are published only behind the
  `gMain.inBattle` lifecycle gate; Doubles and inactive states fail closed (`state=5`).
- ROM-free replays of these contracts are in `native/tests/test_memory_fixture.c` and
  `native/tests/test_pokemon_reader.c`.

## Calculator consequence

- **Unbound** (`CalcRuleset.UNBOUND_CFRU`): `CalcRequestBoundary` wires live Singles snapshots from
  `pokemon_read_live_battler_state_gba()` (`BATTLE_KIND_WILD_SINGLE` only) through
  `UnboundCalcInputs.prepareLiveBattleSingles`. Live `moves[4]`, `gBattleWeather`, defender
  `gSideStatuses`, `gStatuses3` (masking only neutral `0x00080000`), `gTerrainType`,
  `gBattleCircusFlags`, and `*gNewBS` (Dynamax/Gem/Neutralizing Gas) are bound authoritatively; any
  unmodelled field/volatile/gimmick, fainted battler (`hp == 0`), stale move, bench selection, or
  Doubles battle fails closed.
- **Radical Red / GS Chronicles / Odyssey** (`CalcRuleset.CFRU_TIER_B`): all three are now wired
  into `pokemon_read_live_battler_state_gba()` with positive 2-boot-verified battle-kind allowlists
  (`WILD_SINGLE` and `TRAINER_SINGLE` on Radical Red; `WILD_SINGLE` on GS Chronicles and Odyssey)
  and the same live `moves[4]` and field/side/volatile fail-closed boundary (Unbound, Radical Red,
  and GS Chronicles allow only neutral `STATUS3_SWITCH_IN_ABILITY_DONE = 0x00080000` and inspect
  their per-ROM Capstone-verified `*gNewBS` offsets; Odyssey allows zero `statuses3` bits and
  refuses Aether/Fairy/Sand); read-only Battle UI readers are also verified across all four ROMs.

## Not captured (fail closed)

- Unbound: single-opponent trainer (`0xC`), wild double (`0x5`), ordinary trainer double (`0xD`),
  in-game partner (`0x40000D`), player faint and forced replacement.
- Radical Red: every double / multi / partner mode, player switch, player faint.
- GS Chronicles: trainer single (`0xC`), every double / multi / partner mode, player switch, player faint.
- Odyssey: trainer single (`0xC`), every double / multi / partner mode, player switch, player faint, a
  non-neutral stat stage.
- All four CFRU ROMs: interactive battle move selection (`moveSelectionVerified = false`), party
  switching (`partySwitchVerified = false`), and `interactiveControlsVerified = false`.

## Known limitations

- A battler that changes species mid-battle keeps its party-record species in the party reader
  (seen once on Unbound), whereas `pokemon_read_live_battler_state_gba()` reads live `gBattleMons`
  species, stats, `moves[4]`, types, ability, item, HP, and `status1` directly and fails closed on
  stale moves, unmodelled types (e.g. active 3rd type / Odyssey Aether), or active volatiles.
