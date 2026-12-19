# CFRU Live Battle Evidence (2-boot)

Task `W4-CFRU-LIVE-BATTLE`. Sanitized numeric results only: no ROM, save, RAM or save-state
bytes, no host paths, no game text. Machine-readable records live in
`tools/rom-evidence/evidence/`.

## Method

A headless mGBA libretro core drove the **production** native readers
(`pokemon_read_battle_lifecycle`, `pokemon_read_player_party_gba`, `pokemon_read_enemy_party_gba`,
`pokemon_resolve_active_enemy`, `pokemon_read_battle_stat_stages_gba`) through the production
libretro host, with independent raw reads of the candidate globals on every frame. Each ROM was
cold-booted twice, with 0 and 60 idle frames of start-up jitter. Unbound booted from a private
battery save that is never committed; the other ROMs used a headless new-game route.

## Result per ROM

| ROM (profile) | Evidence file | Captured modes (`gBattleTypeFlags`, battlers) | `battleStateReadVerified` |
|---|---|---|---|
| Unbound 2.1.1.1 candidate (`unbound`) | `unbound-live-battle-2boot.json` | wild single (`0x4`, 2) incl. a player switch; two-opponent trainer double (`0x20000D`, 4) incl. opponent faints | `true` |
| Radical Red 4.10 (`radical_red`) | `radical-red-4_10.json` → `live_battle_verification` | trainer single (`0xC`, 2) | `true` |
| Pokémon Odyssey 4.1 (`pokemon_odyssey`) | `pokemon-odyssey-4_1.json` → `live_battle_verification` | wild single (`0x4`, 2) | `true` |
| GS Chronicles 2.7.6 (`gs_chronicles`) | `gs-chronicles-2_7_6.json` → `live_battle_verification` | none: no battle was reached | `false` (battle globals stay null) |

`battleUiVerified` and `interactiveControlsVerified` stay `false` on all four profiles.

## Shared CFRU battle globals

Identical on Unbound, Radical Red and Odyssey. They are **not** assumed for GS Chronicles.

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
| `gEnemyPartyCount` / `gEnemyParty` | `0x0202402A` / `0x0202402C` |
| `gMain` (`inBattle` = `+0x439` bit 1) | `0x030030F0` |

`BattlePokemon`: hp `+0x28`, level `+0x2A`, max hp `+0x2C`, stat stages 1..7 at `+0x19..+0x1F`
(`+0x18` is not a stage), personality `+0x48`, OT id `+0x54`.

## What both boots agreed on

- The reader lifecycle is active only while `gMain.inBattle` is set. After exit the stale
  `gBattlersCount` and turn-action number remain in RAM, yet the reader reports no battle, no
  enemy and no stat stages.
- `gEnemyPartyCount` stays 0 for the whole battle on every captured ROM, so enemy occupancy comes
  from the mapped opponent battler, never from the count byte.
- Battlers bind to party records by personality and OT id; the published enemy level and HP match
  the battle record.
- Published stat stages equal the raw byte minus 6. A non-neutral stage was observed on Unbound
  and Radical Red; every stage observed on Odyssey was neutral.
- Unbound: after a player switch the active player slot follows `gBattlerPartyIndexes`. In the
  two-opponent double the reader reports the enemy as ambiguous and names no single active enemy
  or player battler.

## Reader contract (`native/src/pokemon_reader.c`)

- Radical Red publishes an enemy only when the lifecycle is active, `gBattlersCount` is 2 and
  `gBattleTypeFlags` is exactly `0xC`; Odyssey only for exactly `0x4`. Every other mode names no
  enemy (unknown or ambiguous) while keeping the opponent tally.
- A mapped opponent battler whose party index is outside 0..5 yields no enemy snapshot.
- Stat stages for Unbound and the two captured CFRU ROMs are published only behind the
  `gMain.inBattle` lifecycle gate.
- ROM-free replays of these contracts are in `native/tests/test_memory_fixture.c` and
  `native/tests/test_pokemon_reader.c`.

## Calculator consequence

- **Unbound** (`CalcRuleset.UNBOUND_CFRU`): `CalcRequestBoundary` sends an observed active battle
  through `UnboundCalcInputs.prepareLiveBattleSingles`. A forecast is `ESTIMATED` only with
  verified battle-state reads, a trusted observed battler count of exactly 2, and complete
  battle observations for both active battlers. Unread battler count, Doubles, Terrain,
  unmodelled weather/items/abilities/moves, manual or party-shaped operands, and missing live
  state all refuse.
- **Radical Red / Odyssey** (`CalcRuleset.CFRU_TIER_B`): unchanged calculator policy; the flag only
  opens the battle-state readers above.

## Not captured (fail closed)

- Unbound: single-opponent trainer (`0xC`), wild double (`0x5`), ordinary trainer double (`0xD`),
  in-game partner (`0x40000D`), player faint and forced replacement.
- Radical Red: wild single, every double / multi / partner mode, player switch, player faint.
- Odyssey: trainer single, every double / multi / partner mode, player switch, player faint, a
  non-neutral stat stage.
- GS Chronicles: everything; an early story gate ended the capture route before any battle.

## Known limitations

- A battler that changes species mid-battle keeps its party-record species in the reader (seen
  once on Unbound); level and HP still track the battle record. Transformed typing and stats are
  not published.
- The Calc tab still builds party-shaped Unbound operands, so its in-battle Unbound forecasts
  refuse with `LIVE_PARTICIPANT_STATE_UNKNOWN` until a native live-battler reader supplies
  battle-observed ability, types and item (`docs/UNBOUND_CALCULATOR_PLAN.md` §0).
