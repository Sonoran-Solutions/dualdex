# NDS Gen 4 / Gen 5 memory readers

Clean-room C11 readers for the Nintendo DS Pokémon games.

| File | Contents |
|---|---|
| `native/include/nds_crypto.h`, `native/src/nds_crypto.c` | Main-RAM bounds and torn-read checks, record cipher, text, shared record and battle types |
| `native/include/nds_gen4_reader.h`, `native/src/nds_gen4_reader.c` | Diamond / Pearl / Platinum / HeartGold / SoulSilver |
| `native/include/nds_gen5_reader.h`, `native/src/nds_gen5_reader.c` | Black / White / Black 2 / White 2 |
| `native/tests/test_nds_readers.c` | Synthetic, ROM-free suite, run by `./ci.sh test` |

Evolution, TM, hack-change and guide tables are separate; see
[NDS_COMPANION_DATA_PACKS.md](NDS_COMPANION_DATA_PACKS.md).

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

### Pinned sources

Checked on 2026-12-23. Git sources are pinned by commit, web pages by archive snapshot.

| Id | Source | Revision |
|---|---|---|
| PT | [pret/pokeplatinum](https://github.com/pret/pokeplatinum/tree/f3ce199706771ace106a4e501f9d30e7b9d0c02f) | `f3ce199706771ace106a4e501f9d30e7b9d0c02f` |
| PT-MAP | [`platinumus.xMAP`](https://github.com/pret/pokeplatinum/blob/9fb8495ff03633f139fed01a0b7e2aaa01aaa272/platinumus.xMAP), `xmap` branch | `9fb8495ff03633f139fed01a0b7e2aaa01aaa272` |
| HG | [pret/pokeheartgold](https://github.com/pret/pokeheartgold/tree/da82c9d3c31ead534cc587721d8ab383fc608006) | `da82c9d3c31ead534cc587721d8ab383fc608006` |
| HG-MAP | [`heartgoldus.xMAP`](https://github.com/pret/pokeheartgold/blob/a81a3fed05f0b69968011b555a8a905f69cfe4d4/heartgoldus.xMAP) and [`soulsilverus.xMAP`](https://github.com/pret/pokeheartgold/blob/a81a3fed05f0b69968011b555a8a905f69cfe4d4/soulsilverus.xMAP), `xmap` branch | `a81a3fed05f0b69968011b555a8a905f69cfe4d4` |
| DP | [pret/pokediamond](https://github.com/pret/pokediamond/tree/b623abef1b4dfe204ca50aab42447ac00c134290) | `b623abef1b4dfe204ca50aab42447ac00c134290` |
| DP-SAVE | [`arm9/asm/save.s`](https://github.com/pret/pokediamond/blob/512d22cff9098f9c3636ca018355a851d011effc/arm9/asm/save.s), the last revision before it was decompiled | `512d22cff9098f9c3636ca018355a851d011effc` |
| PK5 | [BW PK5 Structure](https://web.archive.org/web/20261022195918/https://projectpokemon.org/home/docs/gen-5/bw-save-structure-r60/) (its URL says "save structure") | snapshot 2026-10-22 |
| BW-SAVE | [BW Save Structure](https://web.archive.org/web/20261027182411/https://projectpokemon.org/home/docs/gen-5/bw-save-structure-r73/) | snapshot 2026-10-27 |
| B2W2-SAVE | [B2W2 Save Structure](https://web.archive.org/web/20261022195917/https://projectpokemon.org/home/docs/gen-5/b2w2-save-structure-r72/) | snapshot 2026-10-22 |
| BW-AR | US Black / White cheat codes: [list 1](https://web.archive.org/web/20260602220645/https://projectpokemon.org/home/forums/topic/12639-pokemon-blackwhite-code-list-for-uscanada-relased-games/), [list 2](https://web.archive.org/web/20240321034910/https://almarsguides.com/retro/walkthroughs/NDS/Games/PokemonWhite/ActionReplay/) | snapshots 2026-06-02, 2024-03-21 |
| B2W2-AR | Black 2 / White 2 cheat codes: [list 1](https://web.archive.org/web/20260817015259/https://inazumalife.com/en/pokemon-black-2-white-2-cheats/), [list 2](https://web.archive.org/web/20260818210328/https://retrododo.com/pokemon-white-2-cheats/) | snapshots 2026-08-17, 2026-08-18 |

These revisions were pinned after the readers were written, so they show where each fact can be
checked, not which revision was first read. The rows below marked "re-checked" were compared with
the pinned revision on that date; the others were not.

### Gen 4 (US releases)

| Fact | Source |
|---|---|
| Records, `SaveData`, `BattleSystem`, `BattleContext`, `BattleMon`, character map | struct layouts in PT, HG, DP |
| Platinum static addresses (`sSaveDataPtr`, `sFieldSystem`, `gBattleApplicationTemplate`) | PT-MAP, re-checked |
| HeartGold / SoulSilver static addresses (`sSaveDataPtr`, `sFieldSysPtr`, `gOverlayTemplate_Battle`) | HG-MAP, re-checked: identical in both games |
| Diamond `sSaveDataPtr` `0x021C59C8` and page table `+0x20224` | DP-SAVE, re-checked |
| Diamond `sFieldSystem` `0x021C5A08` | DP `arm9/asm/unk_020372D4.s`, re-checked |
| Diamond battle template `0x020F2D94` | DP `arm9/asm/unk_020377F0.s`, re-checked |
| Pearl addresses | **Assumed** equal to Diamond |
| Save party capacity is always 6 | PT `src/party.c`, `Party_Init`, re-checked |
| Baton Pass keeps the Substitute's HP | PT `src/battle/battle_lib.c` lines 2106-2108, re-checked |

### Gen 5 (US releases only)

The built-in Gen 5 layouts are for the **US** releases. RAM addresses differ by language, so the
built-in layouts must not be used for European or Japanese releases. For example, the map position
is at `0x0224F92C` in the commonly shared White script but at `0x0224F78C` in Japanese White
([thread](https://projectpokemon.org/home/forums/topic/15140-pokemon-bw-lua-scripts/)). The save image
address of the European and Japanese releases has not been researched.
A read at the wrong address is expected to fail validation, but that is not a substitute for
identifying the ROM's region first. Supporting another release needs a copied layout whose
`save_image` has its own evidence.

Record fields come from PK5. Save offsets are the same in every table: boxes `0x400` with stride
`0x1000`, party `0x18E00` (first record `0x18E08`), and the money / badge block at `0x21200` in Black /
White and `0x21100` in Black 2 / White 2. Money is the block's first word and the badge mask is at
`+4`. BW-SAVE lists the `0x21200` block without a description; its meaning comes from the cheat codes.

The party addresses originally came from community Lua scripts whose links were not recorded. The
cheat codes confirm them independently, because the games keep a contiguous save image in RAM:
`save_image = money address - money save offset`, and party slot 1 is `save_image + 0x18E08`.

| Game (US) | Money address | Badge address | `save_image` | Party slot 1 | Source |
|---|---|---|---|---|---|
| Black | `0x0223CDAC` | `0x0223CDB0` (derived) | `0x0221BBAC` | `0x022349B4` | BW-AR list 1 |
| White | `0x0223CDCC` | `0x0223CDD0` | `0x0221BBCC` | `0x022349D4` | BW-AR lists 1 and 2 |
| Black 2 | `0x022266E4` | `0x022266E8` (derived) | `0x022055E4` | `0x0221E3EC` | B2W2-AR list 1 |
| White 2 | `0x02226724` | `0x02226728` | `0x02205624` | `0x0221E42C` | B2W2-AR lists 1 and 2 |

The B2W2-AR pages do not state a region. That their codes are for the US releases is inferred from the
match with the US party addresses.

`Real96/PokeLua` also publishes per-language Gen 5 addresses. It is GPL-3.0, so it was not opened and
is not a source here.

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
  entry must carry the requested id, be large enough, and stay inside the body, and the whole body
  must fit in main RAM.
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
   be unchanged. A read that uses two save pages re-resolves both.
4. Any failure returns false and clears the entire output.
5. One invalid record rejects the whole party or box. This includes a Bad Egg.
6. An empty slot is valid: it succeeds with `present == false`.
7. Species, moves, PP Ups, gender, nature, level, HP, types, and stat stages are range-checked.
8. A party is accepted only if its stored capacity is 6, so cleared RAM is not an empty party.
9. A Gen 5 box is reported only when the party in the same save image is valid, so cleared RAM is not
   an empty box. A Gen 4 box is covered by the page-table check.
10. Substitute HP is not compared with max HP, because Baton Pass can hand a large Substitute to a
    Pokémon with less HP. In Gen 4 an active Substitute must have 1 to 65535 HP.
11. Caller-supplied layouts and record formats are untrusted. Record sizes must be 236 or 220 bytes, a
    text decoder is required, and offsets are bounded before they are added.
