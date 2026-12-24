# NDS companion data packs

Reference tables and guide catalogs for the Gen 4 and Gen 5 games and four hacks of them.

| File | Contents |
|---|---|
| `pokemon/nds/NdsEvolutionTable.kt` | Evolution methods of the retail games, per generation |
| `pokemon/nds/NdsTmCatalog.kt` | TM and HM lists with one location each: D/P, Pt, HG/SS, B/W, B2/W2 |
| `pokemon/nds/NdsHackOverridePack.kt` | Documented species, move and evolution changes of each hack |
| `guide/NdsGuideCatalog.kt` | Boss, level-cap, evolution and tip cards for the Guide tab |

## What is and is not verified

- No ROM, save file or running game was read. Nothing here is evidence about live memory. The status of
  the memory readers is in [NDS_GEN45_READER_SPEC.md](NDS_GEN45_READER_SPEC.md) and has not changed.
- Every DS profile is still unverified (`isVerified: false`). The app shows guides only for a verified
  ROM, so **the DS catalogs are not visible in the Guide tab yet**. The tables have no screen either.
- All text was written for DualDex. Only facts were taken from the sources: levels, types, methods and places.
- Hack values are estimates. `NdsHackOverridePack` always reports `isEstimate = true` and
  `DOCUMENTED_HACK_REFERENCE`, and its `estimateDisclaimer` must be shown with any value. The calculator
  does not apply these values.

## Keys

A catalog is found only by its exact profile ID with `gameId` 0, the value in every DS profile. Because all
DS games share that `gameId`, the profile ID alone tells them apart.

| Profile | Guide | TM list | Hack pack |
|---|---|---|---|
| `nds_diamond`, `nds_pearl` | none | D/P | none |
| `nds_platinum` | own | Pt | none |
| `nds_heartgold`, `nds_soulsilver` | shared by the pair | HG/SS | none |
| `nds_black`, `nds_white` | shared by the pair | B/W | none |
| `nds_black2`, `nds_white2` | shared by the pair | B2/W2 | none |
| `nds_renegade_platinum` | own | none | Fairy type |
| `nds_sacred_gold_storm_silver` | own | none | no Fairy type |
| `nds_blaze_black2_volt_white2_redux` | own | none | Fairy type |
| `nds_platinum_kaizo` | own | none | no Fairy type, notes only |

## Guide rules

- Titles and hints name no species, except the evolving species in an evolution card's title. Every other
  species is named only in the answer and listed in `spoilerSpeciesDexIds`.
- Titles and hints do not name late-story opponents or Champions. Only the answer does.
- `badgeIndex` is the game's badge bit. In Platinum and its hacks, Fantina is fought third but gives bit 4.
  Gen 5 bits are assumed to follow Gym order.
- Rivals, villains, Leagues and later fights have no `badgeIndex`. They are never ticked. Only the one
  marked `isLeagueMilestone` can be highlighted as the next boss, once all eight badges are won.
- `GuideCatalog.levelCapsFor` lists every cap in fight order. For a hack, `note` says where the caps come from.
- There are no area cards for the DS games.

## Sources

Read on 2026-12-24.

| Data | Source |
|---|---|
| Evolutions, TM moves, retail types, stats and item IDs | [PokéAPI CSV data](https://github.com/PokeAPI/pokeapi/tree/master/data/v2/csv); Gen 4 evolutions, item IDs and badge bits compared with the pret revisions pinned in the reader spec |
| TM and HM locations | [Serebii](https://www.serebii.net/) TM pages, own wording; D/P/Pt also compared with [Pokémon Database](https://pokemondb.net/diamond-pearl/tms) |
| Retail boss teams | [Pokémon Database](https://pokemondb.net/) Gym pages, pret for Platinum and HG/SS |
| Renegade Platinum | [community documentation wiki](https://fredericdlugi.github.io/platinum-renegade-wiki/) |
| Sacred Gold / Storm Silver | [ROM Hack Guides](https://romhackguides.com/hacks/sacred-gold-storm-silver/), version 1.0.5; base stats compared with a [copy of the hack's Pokémon Changes document](https://www.emulatorhacks.com/2021/08/sacred-gold-and-storm-silver-pokemon-changes.html) |
| Redux | [community documentation wiki](https://smilingzero.github.io/BlazeBlack2ReduxWiki/), version 1.4.1 |
| Platinum Kaizo | [PokéHarbor listing](https://www.pokeharbor.com/2026/04/pokemon-platinum-kaizo/); level caps only, one source |

## Known limits

- **Sacred Gold / Storm Silver:** the levels are from a log of Sacred Gold. A
  [second list](https://nuzlockeuniversity.ca/2022/01/18/hardcore-nuzlocke-level-caps-by-generation/) gives
  Whitney Lv.24 and Pryce Lv.44 instead of 22 and 43. About a hundred species changed; 21 are listed.
- **Sacred Gold / Storm Silver base stats:** the Pokémon Changes document gives only the changed stats, so the
  rest are the Gen 4 values, not the later buffs to species such as Pidgeot and Ariados. Carnivine's listed
  stats add up to 514, but the document's total says 480.
- **Black / White TM95 (Snarl)** needs an event item that was never released, and its entry says so.
- **Redux:** caps are for Challenge Mode. The answer gives the Normal Mode cap where one is documented.
- **Renegade Platinum and Redux:** custom types and stats are those of the Complete version.
- **Illumise in Renegade Platinum** has types only, because its documented stats do not add up to the
  documented total.
- **Platinum Kaizo:** no source for teams, species, moves or evolutions was checked, so none are listed. Its
  evolution cards describe Platinum and say so.
- **HeartGold / SoulSilver:** Pryce (Lv.34) really is one level below Jasmine (Lv.35).

## Tests

`NdsCompanionDataPacksTest`, `NdsGuideCatalogTest`, `NdsProfileAndDataPackTest` and `GuideEngineTest` check
the ID bounds, the keys above, the spoiler rules, badge order and level caps. They do not prove that a hack's
values match its ROM.
