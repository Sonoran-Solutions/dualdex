# Adding a ROM

A new Gen III hack should be data: one JSON profile, a diagnostic run, and a fixture. You write C only when the hack changes something the schema cannot describe ([last section](#when-data-is-not-enough)).

| What | Where | Used by |
|---|---|---|
| Memory profile: signature, addresses, pointer chains, save layout, quirks | `gamedata/gen3/<id>.json` | native reader (generated C), doctor |
| Pokémon record bit layouts | `gamedata/layouts/*.json` | same |
| Text encodings | `gamedata/encodings/*.json` | same |
| State-dump fixtures | `gamedata/fixtures/*.json` | `./ci.sh fixture-test` |
| App profile: name, calculator rules, **trust flags** | `app/src/main/assets/profiles/<id>.json` | Kotlin |

The full schema is documented at the top of [generate_gamedata.py](tools/gamedata/generate_gamedata.py) and [record_layouts.py](tools/gamedata/record_layouts.py). Unknown keys, bad ranges and overlapping regions are errors.

## 1. Identify the build

```bash
python3 tools/rom-evidence/rom_identify.py /private/hack.gba
```

It reports the SHA-256, the family, and the closest base profile. [The onboarding pipeline](docs/ROM_COMPATIBILITY_PIPELINE.md) covers extracting addresses for each family.

## 2. Write the profile

Declare only what differs from the base:

```json
{
  "schemaVersion": 2,
  "id": "my_hack",
  "cSymbol": "CONFIG_MY_HACK",
  "gameId": "GAME_MY_HACK",
  "gameName": "Pokemon My Hack v1.2",
  "base": "firered_rev0",
  "evidence": ["Where every overridden address comes from: symbol file, disassembly, capture."],
  "signature": {"sha256": ["<64 lowercase hex digits>"]},
  "pointers": {
    "saveBlock1": {"at": {"gba": "0x03005008"}, "base": {"gba": "0x0202552C"}, "window": 4, "size": "0x3D68"},
    "pokemonStorage": null
  },
  "fields": {
    "storage_layout": "PKMN_STORAGE_CFRU_UNVERIFIED",
    "player_party_offset": {"ewram": "0x24284"}
  }
}
```

- **Pointer chains:** the reader loads a 32-bit address from `at` and accepts it only inside `[base, base + window)` with `size` bytes left. Use `window: 4` for a block that never moves and `128` for the usual randomized save blocks.
- **Not inherited:** `signature`, `saveData`, `quirks`, and the battle UI members. A hack must declare these with its own evidence. Until it does, those features stay closed.
- **`null`** removes an inherited member or pointer chain. PC storage always needs a decision: declare the chain with its `pc_box_*` fields, or close it with `"pokemonStorage": null`.
- **`quirks`** holds build-specific behaviour, such as captured battle flags and the live-battler struct family. Leave it out at first.

Then add `GAME_MY_HACK` to the end of `GbaGameId` in [pokemon_reader.h](native/include/pokemon_reader.h), and generate:

```bash
python3 tools/gamedata/generate_gamedata.py --write
```

```bash
python3 tools/gamedata/generate_gamedata.py --resolve my_hack
```

## 3. Diagnose it

Take a snapshot with a Pokémon in the party, then one in a battle. Either export EWRAM (`0x02000000`, 0x40000 bytes) and IWRAM (`0x03000000`, 0x8000 bytes) from an emulator's memory viewer:

```bash
python3 tools/gamedata/profile_doctor.py my_hack --ewram ewram.bin --iwram iwram.bin --rom hack.gba --state battle
```

or drive the ROM in a headless core, which checks at every `observe` in the movie:

```bash
python3 tools/gamedata/profile_doctor.py my_hack --rom hack.gba --core mgba_libretro.so --movie in.movie --battery-save hack.sav
```

Each line names the profile member to edit:

```text
  PASS  pointers.saveBlock1.at -> save_block1_ptr_gba_address 0x03005008  -> 0x0202552C
  PASS  fields.player_party_count_offset                      0x02024029  2 Pokemon
  FAIL  fields.player_party_offset                            0x02024288  slot 0: hp (record+0x56): expected at most maxHp 15, got 17
        hint: found 2 valid record(s) at 0x02024284 (offset -0x4)
```

| Symptom | Usual cause |
|---|---|
| `player_party_offset` fails, hint gives an address | Wrong offset; use the hint |
| `player_party_offset` fails, hint names a layout | Wrong `storage_layout` |
| Only `checksum` fails, no hint address | New record layout or encryption |
| `pointers.X.at` fails, hint lists words | Wrong pointer address; try those |
| `pointers.X.base` fails | Wrong `base` or `window`, or no save loaded |
| `battler_positions_offset` / `battler_party_indexes_offset` | Hint says which party slot the battler really is |
| All pass, but values look wrong on screen | Pass what you see with `--expect facts.json` |

`--expect` takes any subset of the decoded output, such as `{"playerParty": [{"species": 4, "level": 5}]}`, and points a mismatch at the exact bits.

A clean run on one snapshot can still be luck. Repeat it on a second boot and another map.

## 4. Freeze a fixture

Build the replay tool, which runs the production C reader with your profile:

```bash
./ci.sh fixture-test
```

**Synthetic (preferred):** copy a file from `gamedata/fixtures/`, change `id`, `profile` and `scenario`, and delete `regions` and `expected`. This fills them in:

```bash
python3 tools/gamedata/state_dump.py --write gamedata/fixtures/my_hack_wild_battle.json
```

**From a capture:** this keeps only the ranges the readers use and replaces names, trainer IDs and personalities:

```bash
python3 tools/gamedata/state_dump.py --from-capture my_hack --ewram ewram.bin --iwram iwram.bin --id my_hack_capture
```

Review `expected` like code: it is the production decoder's exact output, and `./ci.sh fixture-test` compares every field. Never commit ROMs, saves or raw RAM.

## 5. Add the app profile

Create `app/src/main/assets/profiles/<id>.json` ([field reference](CONTRIBUTING.md#configuration-fields-reference)) with the same `gameId` number, party addresses and `sha256Hashes` as the memory profile; CI checks that they match. Add a test to `RomHackProfileTest.kt`.

Leave every `*Verified` flag `false`. A passing doctor or fixture is not a support verdict. Flipping a flag needs the evidence in [the pipeline's tier rules](docs/ROM_COMPATIBILITY_PIPELINE.md) and the owner's decision.

Finish with `./ci.sh all`.

## When data is not enough

| The hack… | Then |
|---|---|
| moves or widens a field inside the Pokémon record | add `gamedata/layouts/<id>.json` and a `PokemonStorageLayout` member |
| uses another character set | add `gamedata/encodings/<id>.json` and name it in the layout |
| changes the record container (size, encryption, order), as R.O.W.E. does | write a native decoder |
| changes `struct BattlePokemon` | add a `LiveBattlerFamily` in the reader |
| is not a Gen III game | not covered: Gen I and II have their own readers (`gb_gen1_reader.c`, `gbc_gen2_reader.c`), and later generations need a new memory map and container first |
