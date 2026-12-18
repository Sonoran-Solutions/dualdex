# CFRU 25-Box Compressed PC Storage Evidence

This document records the exact-ROM static proof for the **CFRU 25-box × 30-slot × 58-byte `CompressedPokemon` 4-segment PC storage layout** shared by:

| Game | Profile ID | Exact ROM SHA-256 | `GetBoxMonDataAt` hook | `DecompressPokemon` | `gBoxPtrTable` (25 × `u32`) |
|---|---|---|---|---|---|
| Pokémon Unbound v2.1.1.1 | `unbound` | `7aa25bbf568f7cfcf6ee1cf2e9e6ff637350b3d0705c2375cabb6baa7d9739f7` | `0x08A04954` | `0x08A0478C` | `0x08A6CB2C` |
| Pokémon Radical Red v4.10 | `radical_red` | `679d112cdfe699c2793d82c7e7999ac9dfca9e222ad5a85d4f8f1e457cd0283f` | `0x090B6B38` | `0x090B6924` | `0x09148930` |
| Pokémon GS Chronicles v2.7.6 | `gs_chronicles` | `83de12ab57692aa39d5eff5314d404aed06b466b038ace637a8b84c9c25f1569` | `0x09CBDFD8` | `0x09CBDE10` | `0x09D0EE10` |

## 1. Pointer, ASLR, and 4 Non-Contiguous EWRAM Segments

All three builds patch FireRed's `SetSaveBlocksPointers` (`0x0804C058`) so ASLR offset is `0` (`0021 0021`), pinning `gPokemonStoragePtr` (`0x03005010` in IWRAM) to the fixed EWRAM base `0x02029314` (`pokemon_storage_aslr_range = 4`).

- `currentBox`: `u8` at `0x02029314 + 0x00` (valid values `0..24`).
- Dimensions: `25` boxes × `30` slots/box × `58` bytes/slot (`1740` = `0x6CC` bytes per box).
- All 25 entries of `gBoxPtrTable` in all three ROMs resolve identically to the following 4 non-contiguous EWRAM segments:

| Segment | Boxes | Box count | EWRAM start | EWRAM end (exclusive) | Byte size |
|---|---|---|---|---|---|
| Segment 0 (`gPokemonStoragePtr + 4`) | `0..18` | 19 | `0x02029318` | `0x0203143C` | `33,060` (`0x8124`) |
| Segment 1 | `19..21` | 3 | `0x0203CB44` | `0x0203DFA8` | `5,220` (`0x1464`) |
| Segment 2 | `22..23` | 2 | `0x02027434` | `0x020281CC` | `3,480` (`0x0D98`) |
| Segment 3 | `24` | 1 | `0x02024638` | `0x02024D04` | `1,740` (`0x06CC`) |

`pokemon_storage_size` is `4 + 33060 = 33064` (`0x8128`), covering `currentBox` plus Segment 0 (`0x02029314..0x0203143C`). All four segments are 4-byte aligned, strictly non-overlapping, and contained within EWRAM (`0x02000000..0x02040000`).

## 2. 58-Byte (`0x3A`) `CompressedPokemon` Layout

Static Thumb disassembly of `DecompressPokemon` in Unbound (`0x08A0478C..0x08A0483E`), GS Chronicles (`0x09CBDE10`, instruction-for-instruction identical), and Radical Red (`0x090B6924`, identical 58-byte input offsets and 4×10-bit move unpacking; only sets bit 7 on decompressed `dst + 0x4F`) proves the exact unencrypted 58-byte slot layout:

| Compressed offset | Size | Destination in 80-byte fixed-GAEM `BoxPokemon` | Contents |
|---|---|---|---|
| `0x00..0x1B` | 28 B | `0x00..0x1B` | `personality` (4), `otId` (4), `nickname[10]`, `language` (1), `flags` (1: bit 0 `isBadEgg`, bit 1 `hasSpecies`, bit 2 `isEgg`), `otName[7]`, `markings` (1) |
| `0x1C..0x26` | 11 B | `0x20..0x2A` (Growth) | `species` (`u16`), `heldItem` (`u16`), `experience` (`u32`), `ppBonuses` (`u8`), `friendship` (`u8`), `pokeball` (`u8`) |
| `0x27..0x2B` | 5 B | `0x2C..0x33` (Attacks) | 4 × 10-bit little-endian packed move IDs (`move[0..3]` in `0..1023`) |
| `0x2C..0x31` | 6 B | `0x38..0x3D` (EVs) | `hpEV`, `attackEV`, `defenseEV`, `speedEV`, `spAttackEV`, `spDefenseEV` |
| `0x32..0x39` | 8 B | `0x44..0x4B` (Misc) | `pokerus` (`u8`), `metLocation` (`u8`), `originsInfo` (`u16`), `iv_egg_ability` (`u32`: 6×5-bit IVs, bit 30 `isEgg`, bit 31 hidden-ability flag) |

Bit-level unpacking of the 4 × 10-bit move IDs across `src[0x27..0x2B]`:

```c
move[0] = src[0x27] | ((src[0x28] & 0x03) << 8);
move[1] = (src[0x28] >> 2) | ((src[0x29] & 0x0F) << 6);
move[2] = (src[0x29] >> 4) | ((src[0x2A] & 0x3F) << 4);
move[3] = (src[0x2A] >> 6) | (src[0x2B] << 2);
```

Decompressing into a zeroed 80-byte buffer leaves `checksum` (`dst[0x1C..0x1D]`) equal to `0`, allowing `pokemon_read_pc_box_gba()` to feed the decompressed record directly into `pokemon_parse_single_layout(..., false, config->storage_layout, &mon)`.

## 3. Fail-Closed Guarantees

- **Pointer pinning**: `pokemon_storage_aslr_range = 4` rejects any `gPokemonStoragePtr` value other than `0x02029314` before reading box memory.
- **Bounds & segment checks**: Both `tools/gamedata/generate_gamedata.py` (compile-time) and `resolve_cfru_pc_box_address()` (runtime) enforce 4-byte alignment, strictly increasing segment boundaries, non-overlapping EWRAM spans, and `box_index < 25` / `currentBox < 25`.
- **Slot validation**: Empty slots (`pid == 0 && otid == 0`), `isBadEgg` (`flags & 1`), and out-of-domain species (`species == 0 || species >= 2000`) are omitted.
- **Per-game storage semantics**:
  - `GAME_UNBOUND` (`PKMN_STORAGE_CFRU`) reports verified Unbound ability slot (`bit 31 ? 2 : (pid & 1)`) and shiny threshold (`< 16`).
  - `GAME_RADICAL_RED` and `GAME_GS_CHRONICLES` (`PKMN_STORAGE_CFRU_UNVERIFIED`) keep `ability_slot_known = false` and `shiny_state = PKMN_SHINY_UNKNOWN`.
- **Species / calculator boundaries**: Native CFRU PC Box reads omit vanilla Gen III ROM species tables (`national_dex = 0`, `ability_id = -1`, `growth_rate = -1`). `PcBoxSlot.speciesName(pack)` resolves display names via `pack.getSpeciesByRomSpeciesId(mon.species)` (e.g. `UnboundDataPack` / `RuntimeRomDataPack`), while `canSendToCalc` stays fail-closed (`false`) until exact CFRU growth-rate and ability tables are wired.
