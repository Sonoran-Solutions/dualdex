# Game Boy / Game Boy Color compatibility evidence

Covers the Gen 1 (Red, Blue, Yellow) and Gen 2 (Gold, Silver, Crystal) US/EU builds: native readers,
static data packs and profiles.

**Status: Tier B.** Addresses and tables come from public disassemblies and are tested against synthetic
memory only. No retail ROM has been booted against these readers, so every profile keeps all verification
flags `false` and live memory stays locked.

## Sources

No assembly was copied or translated. A one-off script transcribed numeric facts (addresses, stats, ids)
and names from these revisions; map and item names were then reworded for display.

| Repository | `master` | `symbols` branch |
|---|---|---|
| `pret/pokered` | `1982c0c7c5fee5ce28c6e3406cca1f4dc6b2b9c7` | `c88672bb44df548ac21d7f6651047ffc43fd3750` |
| `pret/pokeyellow` | `b452f2ab07185075140061c5084ab866d5e4a794` | `2dcc4b8f9b3819a898ddaa8e03c70321e7fac446` |
| `pret/pokegold` | `c44dc94067075f80e4d890cb06687440c9f34ce0` | `4b57c3aa3169d7a077f9044d4bbdd1caabc10cc7` |
| `pret/pokecrystal` | `d3fbbe803e2f899c4edb16090cee2b746ccbf42c` | `3b13ca4fa74171364afd6bba61a6e8560212860b` |

Red and Blue share every address below, as do Gold and Silver, and Crystal 1.0 and 1.1. Species stats,
moves and type charts were compared across the versions of each generation and are identical.

## Added addresses

| Symbol | Red/Blue | Yellow |
|---|---|---|
| `wCurMap`, `wYCoord`, `wXCoord` | `D35E`, `D361`, `D362` | `D35D`, `D360`, `D361` |
| `wCurrentBoxNum` | `D5A0` | `D59F` |
| `wBoxCount`, `wBoxSpecies`, `wBoxMons` | `DA80`, `DA81`, `DA96` | `DA7F`, `DA80`, `DA95` |
| `wBoxMonOT`, `wBoxMonNicks` | `DD2A`, `DE06` | `DD29`, `DE05` |
| `wPlayerBattleStatus1`, `wEnemyBattleStatus1` | `D062`, `D067` | `D061`, `D066` |

| Symbol | Gold/Silver | Crystal |
|---|---|---|
| `wJohtoBadges`, `wKantoBadges` | `D57C`, `D57D` | `D857`, `D858` |
| `wMapGroup`, `wMapNumber`, `wYCoord`, `wXCoord` | `DA00`..`DA03` | `DCB5`..`DCB8` |
| `wTimeOfDay` | `D157` | `D269` |
| `wCurBox` | `D8BC` | `DB72` |
| `wPlayerScreens`, `wEnemyScreens` | `CBDD`, `CBDE` | `C6FF`, `C700` |
| `wPlayerSafeguardCount`, `wEnemySafeguardCount` | `CBDF`, `CBE3` | `C701`, `C705` |
| `wBattleWeather`, `wWeatherCount` | `CBE8`, `CBE9` | `C70A`, `C70B` |
| `sBox` (active box, SRAM bank 1) | `AD6C` | `AD10` |
| `sBox1`..`sBox7`, `sBox8`..`sBox14` | banks 2 and 3 from `A000`, stride `450` | same |

## Behaviour that callers must know

- **Gen 1 badges boost stats, not all eight.** Boulder, Thunder, Soul and Volcano raise Attack, Defense,
  Speed and Special by 1.125x. The game writes the result into `wBattleMon`, so live stats already include it.
- **Gen 2 badges** also boost one move type each by 1.125x. That happens inside the damage calculation, so
  it must be applied from the badge masks (`Gen2DataPack.badgeBoostedTypes`). Stat boosts are already live.
  Two exceptions make a plain 1.125x wrong (`DoBadgeTypeBoosts`, `engine/battle/misc.asm`):
  - The game adds `max(1, damage / 8)` with integer division, capped at 65535, so low damage always
    gains at least 1.
  - Type boosts are off in link battles, and in Crystal also in the Battle Tower.
- **Gen 2 item ids differ by version.** `0x46`, `0x73`, `0x74` and `0x81` are items only in Crystal.
  `Gen2Items.name` therefore requires a variant.
- **Gen 2 map numbers differ by version.** Groups 3, 4, 11, 20 and 22 are numbered differently in
  Gold/Silver and Crystal. `Gen2MapNames.name` therefore requires a variant.
- **Only the active PC box is current.** Gen 1 keeps it in WRAM. Gen 2 keeps it in `sBox`, and its numbered
  slot is stale until the game saves or changes box.
- **Gen 1 species ids** are internal indices. `Gen1DataPack.getSpecies` takes a National Dex number;
  `getSpeciesByRomSpeciesId` takes the internal index.
- **Before a save is loaded**, Gen 1 WRAM reads as Pallet Town (0, 0). The Gen 2 location reader rejects
  this state because map group 0 is invalid.
- Hidden Power, Return and most other effect-driven moves have stored power 1. Gen 1 Night Shade and Bide,
  and Gen 2 Guillotine and Bide, are stored with power 0 but still deal damage, so the packs classify them
  as physical rather than status. All of these display as "Variable".
- **Gen 2 Curse** has the `???` type, which `PokemonType` cannot represent. It is listed as Ghost for
  display, and `Gen2DataPack.isMoveAuthoritative` is `false` for it.
- **PC box records are rejected** when an occupied slot's OT or nickname has no `0x50` terminator.
- **Profiles match only their own system.** `gb_*` and `gbc_*` profiles are candidates only for Game Boy
  and Game Boy Color ROMs, decided by file extension, and never for GBA ROMs.

## Retail hashes

SHA-1 values are from the `pret` READMEs and match the No-Intro entries in `libretro/libretro-database`.
SHA-256 values are from the ROM fixtures in PyBoy's `conftest.py`
(`Baekalfen/PyBoy@42f1bb423d5cea35f8afdcd5a890a8c57d1c6472`), which name the game but give no SHA-1 or
revision. The cartridge catalog of `Gekkio/gb-hardware-db` (`config/games.json`, checked 2026-12-23) lists
all four SHA-1/SHA-256 pairs below as Rev 0 dumps. No owned dump has been hashed here. A profile without a
pinned SHA-256 has an empty hash list.

`gbc_crystal` pins **USA Rev 0 (1.0) only**. Rev 1 (1.1) is a different file with SHA-256
`fdcc3c8c43813cf8731fc037d2a6d191bac75439c34b24ba1c27526e6acdc8a2`; it is not pinned, so it can be
recognized by file name but not by hash.

| Profile | SHA-1 | SHA-256 |
|---|---|---|
| `gb_red` | `ea9bcae617fdf159b045185467ae58b2e4a48b9a` | `5ca7ba01642a3b27b0cc0b5349b52792795b62d3ed977e98a09390659af96b7b` |
| `gb_blue` | `d7037c83e1ae5b39bde3c30787637ba1d4c48ce2` | `2a951313c2640e8c2cb21f25d1db019ae6245d9c7121f754fa61afd7bee6452d` |
| `gb_yellow` | `cc7d03262ebfaf2f06772c1a480c7d9d5f4a38e1` | not sourced |
| `gbc_gold` | `d8b8a3600a465308c9953dfa04f0081c05bdcb94` | `fb0016d27b1e5374e1ec9fcad60e6628d8646103b5313ca683417f52b97e7e4e` |
| `gbc_silver` | `49b163f7e57702bc939d642a18f591de55d92dae` | not sourced |
| `gbc_crystal` | 1.0 `f4cd194bdee0d04ca4eac29e09b8e4e9d818c133`; 1.1 `f2f52230b536214ef7c9924f483392993e226cfb` | `d6702e353dcbe2d2c69183046c878ef13a0dae4006e8cdff521cca83dd1582fe` (1.0, USA Rev 0) |

## ROM hack scaffolds

All three have no hashes and no verified layout; the retail addresses above must not be assumed for them.

| Profile | Data pack | Basis |
|---|---|---|
| `gbc_polished_crystal` | none (`UnverifiedDataPack`) | Fairy type, category split and natures from its `FEATURES.md` and type constants at `Rangi42/polishedcrystal@fd406b556b0c7926b2e3eb51236a1df4ae66950d`; EV support from the task brief |
| `gbc_crystal_clear` | `gen2_gsc` | Vanilla Gen 2 mechanics, from the task brief; not checked against a build |
| `gbc_prism` | none (`UnverifiedDataPack`) | Gas and Sound types and the category split are community-reported; `PokemonType` cannot represent Gas or Sound |

`hasEvs` and `hasIvs` are `false` for games that use Stat Exp and DVs.

## To reach a verified profile

1. Hash an owned dump and confirm that its SHA-1 and SHA-256 both match the table; fill in Yellow and Silver.
2. Run the two-boot runtime capture and compare every reader with the in-game screens.
3. Only then set the verification flags, one capability at a time.
