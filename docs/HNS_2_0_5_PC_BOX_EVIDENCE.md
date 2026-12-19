# Pokémon Heart & Soul v2.0.5 — PC Box Layout & Runtime Evidence

This document records the exact upstream ABI proof, official release ROM disassembly, native reader boundary, and 2-boot headless mGBA runtime verification enabling the PC Box Viewer for **Pokémon Heart & Soul v2.0.5** (`GAME_HEART_AND_SOUL`, ROM SHA-256 `edf76ecf2a1c23a65c62ab63b1c0e775965978c81baeed20e249e96b3417679b`).

Sanitized machine-readable evidence: [hns-2_0_5-pc-box.json](../tools/rom-evidence/evidence/hns-2_0_5-pc-box.json).

---

## 1. Upstream Source & Compiled ABI (`Release-v2.0.5` @ `1f42b74`)

From `PokemonHnS-Development/pokehns-expansion` tag `Release-v2.0.5` (`1f42b74dff0e9fe942419845d040663dd829a973`):

- `include/pokemon_storage_system.h`:
  - `TOTAL_BOXES_COUNT = 14`, `IN_BOX_ROWS = 5`, `IN_BOX_COLUMNS = 6` -> `IN_BOX_COUNT = 30`
  - `MAX_FUSION_STORAGE = 4`
  - `struct PokemonStorage`:
    - `+0x0000`: `u8 currentBox` (padded to 4-byte alignment under `-mabi=apcs-gnu`)
    - `+0x0004`: `struct BoxPokemon boxes[14][30]` (`14 × 30 × 80 = 33,600 = 0x8340` bytes)
    - `+0x8344`: `u8 boxNames[14][9]` (`126 = 0x7E` bytes)
    - `+0x83C2`: `u8 boxWallpapers[14]` (`14 = 0x0E` bytes)
    - `+0x83D0`: `struct Pokemon fusions[4]` (`4 × 100 = 400 = 0x190` bytes)
    - Total `sizeof(struct PokemonStorage) = 0x8560` (`34,144` bytes).
- `include/load_save.h` & `src/load_save.c`:
  - `SAVEBLOCK_MOVE_RANGE = 128`; `sizeof(struct PokemonStorageASLR) = 34,144 + 128 = 34,272` (`0x85E0`, matching `readelf -s` on the pinned ELF).
  - `SetSaveBlocksPointers()` computes `offset = (offset + Random()) & (128 - 4)` (`& 0x7C`) and writes `gSaveblock2 + offset`, `gSaveblock1 + offset`, and `gPokemonStorage + offset` simultaneously.
- `include/pokemon.h`:
  - `struct BoxPokemon` is standard 80-byte encrypted `pokeemerald-expansion` layout (`PKMN_STORAGE_EXPANSION`): `personality` (`+0x00`), `otId` (`+0x04`), `nickname[10]` (`+0x08`), `language:3 / hiddenNatureModifier:5` (`+0x12`), `isBadEgg:1` (`+0x13` bit 0), `checksum` (`+0x1C`), `hpLost:14 / shinyModifier:1` (`+0x1E`), `secure` 48-byte encrypted substructures (`+0x20..+0x4F`).

---

## 2. Official Release ROM Disassembly Proof

Verified directly on the official `Release-v2.0.5` binary (`edf76ecf2a1c23a65c62ab63b1c0e775965978c81baeed20e249e96b3417679b`):

| Function / Literal | ROM Address | Verified Behavior / Value |
|---|---|---|
| `SetSaveBlocksPointers` | `0x0817bdd4` | `movs r3, #0x7c` (`SAVEBLOCK_MOVE_RANGE - 4 = 124`); writes `gSaveblock2 + off` -> `0x030041D4`, `gSaveblock1 + off` -> `0x030041D8`, `gPokemonStorage + off` -> `0x030041DC` |
| `gPokemonStorage` literal | `0x0817be14` | **`0x02009EC4`** (4 bytes below plain `make hns` `0x02009EC8`, matching `make BUILD=hns release USE_LTO_ON_RELEASE=0`; pinning `0x02009EC4` ensures `offset == 0` stays inside the 128-byte ASLR window) |
| `gPokemonStoragePtr` literal | `0x030041DC` | 78 aligned ROM references across storage & save routines |
| `sizeof(struct PokemonStorage)` literal | `0x0817bf2c` | **`0x00008560`** (`34,144` bytes in `MoveSaveBlocks_ResetHeap`) |
| `StorageGetCurrentBox` | `0x081db52c` | `ldr r3, =0x030041dc; ldr r3, [r3]; ldrb r0, [r3, #0]` -> `currentBox` at `+0x00` |
| `GetBoxedMonPtr` | `0x081db774` | Bounds-checks `boxId <= 13` (`14` boxes) and `slot <= 29` (`30` slots), computes `*0x030041dc + 4 + boxId * 2400 + slot * 80` (`+0x04` boxes offset, `80`-byte stride) |

---

## 3. 2-Boot Live Runtime Verification (Bundled mGBA Core)

Verified with production `pokemon_read_pc_box_gba()` against the official `Release-v2.0.5` ROM in the bundled mGBA core (SHA-256 `ca73e52df7d4c699c43c0f1d58dc757b9f40455f02bcc4db6f15f5566748eceb`) across 2 jittered boots (`boot_jitter_frames = 0, 60`):

| Boot | Jitter | Frame | `gSaveBlock1Ptr` (`0x030041D8`) | `gPokemonStoragePtr` (`0x030041DC`) | Shared ASLR Delta | `pokemon_read_pc_box_gba` (`-1` & `0..13`) | Out-of-bounds (`box=14`) |
|---|---|---|---|---|---|---|---|
| 0 | 0 | 3100 | `0x020124F0` | `0x02009F10` | `+76` (exact match) | `PC_BOX_AVAILABLE` (`14/14` boxes, `currentBox=0`, `30` slots/box, `0` failed, `0` phantom slots) | `PC_BOX_UNREADABLE` |
| 1 | 60 | 3160 | `0x020124E8` | `0x02009F08` | `+68` (exact match) | `PC_BOX_AVAILABLE` (`14/14` boxes, `currentBox=0`, `30` slots/box, `0` failed, `0` phantom slots) | `PC_BOX_UNREADABLE` |

Note: Both fresh-boot runtime captures probe an empty PC storage (`occupied_slots: 0` across all 14 boxes); non-empty Expansion 80-byte `BoxPokemon` decryption (including Gen 3 starter and Gen 4+ species `> 411`) is verified by ROM-free C fixtures in `native/tests/test_memory_fixture.c` and `native/tests/test_pokemon_reader.c`.

---

## 4. Native Reader & UI Fail-Closed Contract

- **Expansion species domain (`native/src/pokemon_reader.c`):** `pokemon_read_pc_box_gba()` previously applied the Vanilla Gen III species filter (`(species > 251 && species < 277) || species > 411`) to all 80-byte layouts, which would have silently dropped Gen 3 starters (`252..276`) and Gen 4+ / regional / mega forms (`> 411`). For `PKMN_STORAGE_EXPANSION`, `pokemon_read_pc_box_gba()` now preserves the full `1..1999` Expansion species domain validated by `pokemon_parse_single_layout()` while still rejecting `BadEgg` (`0x13` bit 0), invalid checksums, and out-of-window pointers.
- **No vanilla ROM species table misreads:** Both `tools/gamedata/generate_gamedata.py` and `pokemon_read_pc_box_gba()` enforce that `PKMN_STORAGE_EXPANSION` 80-byte PC storage omits vanilla Gen III `pc_box_species_info_gba_address`, `pc_box_species_dex_gba_address`, and `pc_box_rev1_rom_shift`.
- **UI & Calculator safety (`PcBoxModels.kt` / `HeartAndSoul205DataPack`):** Slots report `national_dex = 0`, `ability_id = -1`, `growth_rate = -1`. Species names and icons resolve through `HeartAndSoul205DataPack.getSpeciesByRomSpeciesId(mon.species)` across all 1,427 H&S species/forms, while `canSendToCalc` stays fail-closed (`false`) because PC box records carry no live level/stats and H&S challenge toggles can override declared abilities.
