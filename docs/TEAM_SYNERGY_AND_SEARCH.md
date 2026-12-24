# Team Synergy and Companion Search

Two offline companion features: a type audit of the player's own party (`com.dualdex.team`) and a
typo-tolerant search over the active data pack (`com.dualdex.search`). Neither uses the network, and
the audit takes only the player's party as input, so no opponent data can reach it.

## Team Synergy

`TeamSynergyAnalyzer.analyze(party, pack)` feeds the collapsible **Team Synergy** card on the Party
screen (`TeamSynergyCard`). The card is inline and opens no dialog (#178).

### Ruleset

- Every matchup goes through `GameDataPack.getEffectiveness`. Gen III packs use the 17-type chart in
  which Steel resists Ghost and Dark; Heart & Soul, R.O.W.E. and the modern pack use the 18-type
  chart; hydrated ROM packs use the chart read from the ROM.
- Stellar is left out: it is always neutral in static matchups.
- Eggs, empty slots and invalid slots are skipped. Members whose typing the pack cannot resolve
  (including Unbound forms marked "form unverified") are counted and reported, not guessed.

### Abilities

A modifier applies only when the pack declares an ability for the member's known slot. Packs without
declarations (vanilla Gen III, Unbound, generic modern) therefore use typing alone, and the card says
so.

| Effect | Abilities |
|---|---|
| Immune | Levitate, Earth Eater (Ground); Flash Fire, Well-Baked Body (Fire); Water Absorb, Storm Drain*, Dry Skin (Water); Volt Absorb, Lightning Rod*, Motor Drive (Electric); Sap Sipper (Grass); Wonder Guard (everything that is not super effective) |
| Reduced | Thick Fat (Fire, Ice ×0.5); Heatproof, Water Bubble (Fire ×0.5); Purifying Salt (Ghost ×0.5); Filter, Solid Rock, Prism Armor (super-effective hits ×0.75) |
| Increased | Dry Skin (Fire ×1.25); Fluffy (Fire ×2) |

\* Only from Generation V; earlier these abilities redirected moves without granting immunity.

Results between the usual steps keep their direction: anything above 1× and below 4× counts as weak,
so a 4× weakness behind Solid Rock (3×) is "weak", not "4x".

**Limits.** These are *declared* abilities. When Heart & Soul's ability randomizer is observed on, all
abilities are treated as unknown. Its Legendary Abilities setting (on by default) can also replace
slot 0 of some legendaries; the affected species list is not in the repository, so those members
still show the declared ability. If the run randomizes types or turns Fairy off, the card warns that
it uses the standard types. Held items, weather and Gravity are not considered.

### Alerts, coverage and suggestions

- **Shared weakness:** three or more members weak, or two with no resist or immunity in the party.
- **4x weakness:** a member takes 4× or more and nobody resists that type.
- **No resist:** at least one member is weak and nobody resists. The card hides this when a shared
  weakness for the same type already says it.
- **Offense** counts typed damaging moves, including variable-power moves such as Low Kick. Status,
  fixed-damage and OHKO moves are ignored, as are moves whose type is not known from the party record
  (Struggle, Hidden Power, Natural Gift, Revelation Dance; Future Sight, Doom Desire and Beat Up
  before Gen V). Freeze-Dry, Flying Press, Thousand Arrows, Scrappy, Mind's Eye, Normalize, Liquid
  Voice and the four "-ate" abilities follow their own rules.
- A defending type is a **gap** when no move hits it for more than 1×. Common dual-type walls such as
  Steel/Flying and Water/Ground are checked separately.
- **Suggestions** score all single and dual typings: points for resisting problem types and for STAB
  that closes gaps, minus points for new weaknesses. A typing weak to something three or more members
  are already weak to is excluded. Ties go to single types, then chart order. A suggested typing is
  an archetype; the ROM may have no species with it.

## Search

`PokedexLogic.buildEntries` and the Pokédex screen both rank through `CompanionSearchEngine`. The
screen's **Filters** panel adds up to two types (both must match) and a minimum base stat total.

### Matching

Names are folded for case, accents and full-width letters; apostrophes and periods are dropped; other
punctuation separates words; ♀/♂ become `f`/`m`. The tiers below never overlap in score, and ties go
to the lower ID.

| Tier | Example |
|---|---|
| 1. Exact | `farfetchd` → Farfetch'd |
| 2. Prefix | `char` → Charizard |
| 3. Word start, initials, shorthand | `punch` → Fire Punch, `sd` → Swords Dance, `eq` → Earthquake |
| 4. Substring | `quake` → Earthquake |
| 5. Ordered letters (3+) | `garchmp` → Garchomp |
| 6. Typo | one edit for 4–6 letters, two for 7 or more; swapping neighbours is one edit |

Shorthand is a short fixed table for names that initials cannot find or rank, such as `eq` and `cc`.
`#25` and `025` find exactly that dex number; `25` also lists numbers containing 25. A type name lists
that type after name matches.

### Filters

- Species: types, resists (an immunity counts), immune, base-stat minimums, and Pokédex status.
  Defensive filters use typing only, since abilities belong to individuals.
- Stat filters match only species whose base stats the pack verifies, as in the Pokédex detail view.
- Species masked by spoiler protection match by dex number only, and never pass a type, defensive or
  stat filter.
- Moves: type, category and minimum power. Moves with an unverified category never match a category.

The engine supports more than the screen exposes: the defensive, single-stat and move filters have no
UI yet. `FuzzyMatcher.rank` also works on item and ability names.

### Cost

Query and target are each cut to 64 characters before matching, so one comparison is at most
O(query × target) = 64 × 64 steps with three rows of memory. Queries are never compiled as regular
expressions.
