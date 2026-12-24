# NDS Gen 4 / Gen 5 memory readers

Clean-room C11 readers for the Nintendo DS Pokémon games.

| File | Contents |
|---|---|
| `native/include/nds_crypto.h`, `native/src/nds_crypto.c` | Main-RAM bounds and torn-read checks, record cipher, text, shared record and battle types |
| `native/include/nds_gen4_reader.h`, `native/src/nds_gen4_reader.c` | Diamond / Pearl / Platinum / HeartGold / SoulSilver |
| `native/include/nds_gen5_reader.h`, `native/src/nds_gen5_reader.c` | Black / White / Black 2 / White 2 |
| `native/tests/test_nds_readers.c` | Synthetic, ROM-free suite, run by `./ci.sh test` |

## Support status

Nothing here has been run against a real game yet. "Sourced" means the layout comes from the
evidence below and is tested only with synthetic RAM.

| Capability | Gen 4 | Gen 5 |
|---|---|---|
| Record decoding (box and party) | Sourced | Sourced |
| Party, PC boxes, badges | Sourced | Sourced |
| Map id | Sourced | **Unknown**: `map_id_ptr` is 0, `map_id_known` is false |
| Live battle, Singles and Doubles | Sourced | **Not available on stock layouts** (see below) |
| Triple / Rotation | n/a | Rejected |
| Link, Safari, Pal Park battles | Rejected | n/a |

Hack variants (Renegade Platinum, Platinum Kaizo, Sacred Gold / Storm Silver, Blaze Black 2 /
Volt White 2 Redux) return their base game's layout. That is an assumption, not evidence. For a
build that moved something, copy the layout struct, change the fields, and pass the copy.

## Provenance

No code was copied or translated from PKHeX, pk3DS, or any other GPL project. GPL-licensed Gen 5
projects (`pokebw2`, `swan`, `NDS-Ironmon-Tracker`, `PMC`) turned up in searches and were not opened.

- **Records, `SaveData`, `BattleSystem`, `BattleContext`, `BattleMon`, Gen 4 character map:** struct
  layouts in pret `pokeplatinum`, `pokeheartgold`, and `pokediamond`.
- **Platinum and HG/SS static addresses:** linker maps on the pret `xmap` branches.
- **Diamond / Pearl static addresses and battle offsets:** address labels and literals in the pret
  `pokediamond` disassembly. Pearl is assumed to share Diamond's addresses.
- **Gen 5 record fields:** the public Gen V data structure description. Bulbapedia refused automated
  access during this work, so these offsets were not re-checked against the live page.
- **Gen 5 party addresses:** published community Lua scripts (addresses only).
- **Gen 5 save offsets:** published save-structure tables. The games keep a save image in RAM, so
  `save_image = first party record - 8 - 0x18E00`. Published cheat codes agree with that mapping:
  Black money `0x0223CDAC` and badges `0x0223CDB0` (save `0x21200` / `0x21204`), White money
  `0x0223CDCC`, and White 2 badges `0x02226728` (save `0x21104`).

## Record format

136-byte box record, plus a battle-stat tail in party records: 236 bytes total in Gen 4, 220 in Gen 5.

| Offset | Field |
|---|---|
| `0x00` | u32 PID |
| `0x04` | flags: bits 0-1 decrypted in place, bit 2 checksum failure |
| `0x06` | u16 checksum: sum of the 64 plaintext words |
| `0x08`-`0x87` | four 32-byte blocks, encrypted with the checksum as seed |
| `0x88`-end | party tail, encrypted with the PID as seed |

Cipher: `seed = seed * 0x41C64E6D + 0x6073`, then XOR each u16 with `seed >> 16`. Stored block order
is entry `((pid >> 13) & 31) % 24` of the 24 permutations of `ABCD` in lexicographic order.

| Block | Fields (offset within the block) |
|---|---|
| A | `00` species, `02` item, `04` OT id, `06` secret id, `08` EXP, `0C` friendship, `0D` ability, `10` EVs |
| B | `00` moves, `08` PP, `0C` PP Ups, `10` IVs + egg (bit 30) + nicknamed (bit 31), `18` fateful / gender / form; Gen 5: `19` nature, `1A` bit 0 hidden ability |
| C | `00` nickname, 11 units |
| D | `00` OT name, 8 units, `1A` Pokérus |
| Tail | `00` status, `04` level, `06` HP, `08` max HP, `0A` Atk, `0C` Def, `0E` Spe, `10` SpA, `12` SpD |

EVs, IVs, and stats are ordered HP, Atk, Def, Spe, SpA, SpD. Gen 4 nature is `PID % 25`. Gen 4 text
uses the game's own character codes; Gen 5 uses UTF-16. Both end at `0xFFFF`.

## Gen 4 pointer chains

| | Diamond / Pearl | Platinum | HG / SS |
|---|---|---|---|
| `sSaveDataPtr` | `0x021C59C8` | `0x021C0794` | `0x021D2228` |
| `sFieldSystem` | `0x021C5A08` | `0x021C07DC` | `0x021D4158` |
| Battle application template | `0x020F2D94` | `0x020EA358` | `0x020FA484` |
| Save body / size | `+0x214` / `0x20000` | `+0x14` / `0x20000` | `+0x10` / `0x23000` |
| Page table | `+0x20224` | `+0x20024` | `+0x23014` |
| Pages: player, party, field, boxes | 1, 2, 6, 35 | 1, 2, 6, 37 | 1, 2, 5, 41 |
| Box stride / first record | `0xFF0` / `+4` | `0xFF0` / `+4` | `0x1000` / `+0` |

- **Stored state:** `sSaveDataPtr` → `SaveData` → page-table entry `{id, size, offset}` → body. The
  entry must carry the requested id, be large enough, and stay inside the body.
- **Battle:** `sFieldSystem` → `[+0]` process manager → `[+4]` child application → `[+0x1C]`
  `BattleSystem` → `[+0x30]` `BattleContext`. The child counts as a battle only if its 16-byte
  template equals the game's battle template and its state is 9 (main loop).
- **`BattleContext`:** `0x180` field conditions, `0x1BC` side masks, `0x1C4` side conditions, `0x219C`
  selected party slots, `0x2D40` four `0xC0`-byte `BattleMon` records. A hack with a larger move table
  shifts the last two; override them in the layout.

The save-block party is a pre-battle copy while a battle runs. Never merge it with live battlers.

## Gen 5 live battle

The public descriptions of this state that turned up are GPL-licensed, so no offsets are shipped.
`nds_gen5_read_battle()` is driven by `NdsGen5BattleLayout`; every stock layout has
`available = false` and the call returns false. The layout in the test file is invented. To enable a
game, capture independent evidence for the exact build, fill in the descriptor, and check that the
game's encodings match the widths and value ranges documented on each member.

## Invariants

1. The callback is only called for non-empty ranges inside `[0x02000000, 0x02400000)`. The check
   cannot wrap.
2. Pointers must be 4-byte aligned and in range before they are followed.
3. Every read is made twice and must match. After reading, pointer chains are resolved again and must
   be unchanged.
4. Any failure returns false and clears the entire output.
5. One invalid record rejects the whole party or box. This includes a Bad Egg.
6. An empty slot is valid: it succeeds with `present == false`.
7. Species, moves, PP Ups, gender, nature, level, HP, types, and stat stages are range-checked.
8. An empty party is accepted only if the stored capacity is 6, so cleared RAM is not an empty party.
