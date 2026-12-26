# Training & Speed Advisor

The **Training & Speed** button on the Party screen opens a read-only sheet for the selected Pokémon: EV budget,
evolution readiness, Speed tiers and target-spread planning. The logic is in `com.dualdex.training`; the sheet text is
built by `TrainingSheetModel` and drawn by `TrainingSpeedDialog` through `DualDexComponents.showDialog`.

## Player side only

Inputs are one `ParsedPokemon` from the player's own party and the active `GameDataPack`'s static tables. No opponent
data is read. Speed tiers are fixed reference spreads, not the current opponent. The sheet is a snapshot from the
moment it was opened.

## Stat formulas

All divisions are integer floors.

- HP: `((2*base + iv + ev/4) * level) / 100 + level + 10`; Shedinja is always 1.
- Other stats: `((((2*base + iv + ev/4) * level) / 100 + 5) * n) / 10`, where `n` is 11, 10 or 9.

The nature used is `hiddenNature`, which is what H&S computes stats from after a mint. "Wasted" EVs are those that can
be removed without lowering the stat at that level, found by evaluating the formula, so level and nature rounding are
included. Arguments outside level 1..100, IV 0..31, EV 0..255 or base 1..255 are rejected, never clamped.

A record is refused, with no plan at all, when a stat's EVs are over the game's per-stat cap, the EV total is over 510,
or the nature ID is outside 0..24.

### Unverified base stats

Projected stats need `GameDataPack.hasVerifiedBaseStats`. The bundled Gen III pack, used for FireRed and Emerald (and for
LeafGreen, Ruby and Sapphire until their tables are read from the ROM), carries later-generation base stats: its Raichu has
110 base Speed, not 100. For a species without verified base stats the sheet therefore hides projected stats, "next
point", stat changes of a target spread, and EVs needed to outspeed a tier, and says why. It still shows the EV
budget and caps, EVs past a multiple of 4, berry and battle counts, evolutions, and the observed Speed stat against the
reference tiers at the current level. Tier examples only list species with verified base stats.

If the game's own current stats differ from the formula, the sheet says so. Gen III applies new EVs only when stats are
recalculated (level-up or PC withdrawal). H&S features such as hyper training or the base-stat equalizer also cause it.

## Rules by game

| Rule | Gen III pack | H&S 2.0.5 | Other packs |
|---|---|---|---|
| Per-stat EV cap (total 510) | 255 | 252 | 255 to Gen V, 252 from Gen VI |
| Training item shown | Macho Brace ×2 | Power item +8 | +4 to Gen VI, +8 from Gen VII |
| Paralysis | ×0.25 | ×0.25 | ×0.25 to Gen VI, ×0.5 from Gen VII |

H&S reports generation 8 but its pinned config sets `B_PARALYSIS_SPEED` to `GEN_3`, so its paralysis is ×0.25. "Other
packs" follow the pack's declared generation, not the hack's verified source.

- **EVs per battle:** `(yield + power item) * Macho Brace * Pokérus`. A Pokémon holds one item, so Macho Brace and a
  Power item never combine.
- **EV-reducing berries:** each lowers a stat by 10. Gen IV alone also drops anything still above 100 straight to 100.
  The rule therefore splits at Gen IV, not between Gen V and Gen VI. In Gen III only Emerald's berries lower EVs.
  The sheet shows what the berries really remove (30 → 0) apart from the EVs to earn back (+4).

## Effective Speed

Each step floors, in this order: stage, ability, held item, Tailwind, paralysis. Gen III doubles Speed for Swift Swim and
Chlorophyll before the stage ratio, which can change the result by one point. This order is the one used by the pinned
H&S source and pret/pokeemerald. DS and later official games chain 4096-based modifiers and can differ by one point.
Active Unburden ignores the held item, because it starts only once that item is gone. Badge boosts are not included. "EVs to outspeed" requires being strictly faster; a tie does not count.

## Evolution data

`GameDataPack.getEvolutions` returns `null` when a pack has no evolution data and an empty list when the species does
not evolve. Data exists for:

- **Retail Gen III:** `Gen3Evolutions.kt`, transcribed from pret/pokeemerald `d2e25d26`. It is also used for the exact
  LeafGreen, Ruby and Sapphire images that load tables from the ROM.
- **H&S 2.0.5:** `Hns205Evolutions.kt`, generated from the pinned source by
  `tools/hns-data-pack/generate_hns_evolutions.py` and re-checked by `./ci.sh source-check`.

R.O.W.E., Unbound and all other hacks show "No evolution data"; retail evolutions are never substituted.

| Status | Meaning |
|---|---|
| `READY_NOW` | Every condition DualDex can check is met, including item evolutions (the item is named; the Bag is not checked) |
| `APPROACHING` | At most 3 levels and at most 30 friendship short |
| `FUTURE` | Further away, a trade, or a condition that is unmet or cannot be read (location, weather, Beauty) |
| `UNAVAILABLE_IN_GAME` | The running game can never trigger it: Espeon and Umbreon in FireRed/LeafGreen, which have no clock, and Milcery's short clockwise spins in H&S 2.0.5 |
| `FINAL_OR_UNKNOWN` | Does not evolve, cannot evolve as this individual, or no data |

Time of day is shown as a reminder and does not hold back `READY_NOW`. The friendship threshold is 220 in both tables.
An Everstone triggers a warning whenever a ready evolution would be blocked; H&S lets Kadabra evolve regardless. H&S
challenge settings (evolution limit, no EVs) and randomizers are not read, so they can still change what happens.

Milcery's 63 H&S spin evolutions follow `src/field_player_avatar.c`. The game keeps counting for 60 frames (1 second)
after the last turn, so its 5- and 10-second limits are 4 and 9 seconds of actual turning, and the text gives both. The
count restarts only after taking a step or evolving. 14 of the 63 need a short clockwise spin, which H&S 2.0.5 can never
trigger: `SPIN_CW_SHORT` and `EVO_NONE` are both 0, so the game takes that spin for no evolution at all.
