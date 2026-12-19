# Vanilla & In-Place Gen III SaveBlock1, PC-Box, Battle-State & Battle-UI Audit

Audit of committed `pret/pokeemerald`, `pret/pokefirered`, and `pret/pokeruby` memory evidence,
native reader contracts, and `VanillaTouchBattleController` readiness across the Gen III Vanilla
and In-Place family:

- `vanilla_emerald` (`app/src/main/assets/profiles/vanilla_emerald.json`, `BPEE`, `gameId = 1`,
  SHA-256 `a9dec84dfe7f62ab2220bafaef7479da0929d066ece16a6885f6226db19085af`)
- `vanilla_firered` (`app/src/main/assets/profiles/vanilla_firered.json`, `BPRE`, `gameId = 2`,
  Rev 0 SHA-256 `3d0c79f1627022e18765766f6cb5ea067f6b5bf7dca115552189ad65a5c3a8ac`,
  Rev 1 SHA-256 `729041b940afe031302d630fdbe57c0c145f3f7b6d9b8eca5e98678d0ca4d059`)
- `vanilla_leafgreen` (`app/src/main/assets/profiles/vanilla_leafgreen.json`, `BPGE` V1.1, `gameId = 3`,
  SHA-256 `2f978f635b9593f6ca26ec42481c53a6b39f6cddd894ad5c062c1419fac58825`)
- `vanilla_ruby` (`app/src/main/assets/profiles/vanilla_ruby.json`, `AXVE` V1.1, `gameId = 4`,
  SHA-256 `0d80909998a901c7edef5942068585bc855a85aec7e083aa6aeff84a5b2f8ec0`)
- `vanilla_sapphire` (`app/src/main/assets/profiles/vanilla_sapphire.json`, `AXPE` Rev 2, `gameId = 5`,
  SHA-256 `02ca41513580a8b780989dee428df747b52a0b1a55bec617886b4059eb1152fb`)
- `emerald_legacy` (`app/src/main/assets/profiles/emerald_legacy.json`, `BPEE` v1.1.4, `gameId = 11`,
  SHA-256 `9ca1c7be17fa26a52f4a8f24517e21438684b49a916d1f85ad8c8cd955520f68`)
- `emerald_kaizo` (`app/src/main/assets/profiles/emerald_kaizo.json`, `BPEE`, `gameId = 12`,
  SHA-256 `ceb218cf629343dff7fc284f8c2de246fbc7f3e817a24f8b096b8d7102cbac4b`)

## 1. Verdict & Capability Status

Two-boot jittered mGBA live probes (`jitter=0, 60`), production C reader (`probe_host.so`)
verification, and ROM literal/Thumb cross-checks have verified explicit `SaveBlock1` location,
live-battle lifecycle globals, and exact-hash battle-UI callbacks/cursors across the sibling pack:

| Profile | `battleStateReadVerified` | `battleUiVerified` / Cursors | PC Box (`pokemon_read_pc_box_gba`) | Interactive / Party Controls |
| --- | --- | --- | --- | --- |
| `vanilla_emerald` | **`true`** | **`true`** | `PC_BOX_AVAILABLE` (`0x03005D94`) | `false` |
| `vanilla_firered` | **`true`** | `false` (Rev 0/1 shift) | `PC_BOX_AVAILABLE` (`0x03005010`) | `false` |
| `vanilla_leafgreen` | **`true`** | **`true`** (single V1.1 hash) | `PC_BOX_AVAILABLE` (`0x03005010`, shift `0`) | `false` |
| `emerald_legacy` | **`true`** | **`true`** (single 1.1.4 hash) | `PC_BOX_AVAILABLE` (`0x03005F74`) | `false` |
| `emerald_kaizo` | **`true`** | **`true`** (single hash) | `PC_BOX_AVAILABLE` (`0x03005D94`) | `false` |
| `vanilla_ruby` | **`true`** | **`true`** (single V1.1 hash) | `PC_BOX_UNSUPPORTED` (static `0x020300A0`) | `false` |
| `vanilla_sapphire` | **`true`** | **`true`** (single Rev 2 hash) | `PC_BOX_UNSUPPORTED` (static `0x020300A0`) | `false` |

## 2. Verified `SaveBlock1`, PC Box, Battle Lifecycle & Battle-UI Addresses

### 2.1 `SaveBlock1` Location & PC Storage

| Game | `gSaveBlock1Ptr` / Window / Size | `gPokemonStoragePtr` / Window | ROM PC Tables (`gBaseStats`, `gSpeciesToNatDex`, shift) |
| --- | --- | --- | --- |
| `emerald` | `0x03005D8C` -> `[0x02025A00, +128)` (`0x3D88`) | `0x03005D94` -> `[0x02029808, +128)` (`0x83D0`) | `0x083203CC`, `0x0831DC82` |
| `firered_rev0` | `0x03005008` -> `[0x0202552C, +128)` (`0x3D68`) | `0x03005010` -> `[0x02029314, +128)` (`0x83D0`) | `0x08254784`, `0x08251FEE`, rev1 `+0x70` |
| `leafgreen` | inherits `0x03005008` (`[0x0202552C, +128)`) | `0x03005010` -> `[0x02029314, +128)` (`0x83D0`) | `0x082547D0`, `0x0825203A`, shift `0` |
| `emerald_legacy` | `0x03005F6C` -> `[0x02025A14, +128)` (`0x3D98`) | `0x03005F74` -> `[0x0202982C, +128)` (`0x83D0`) | `0x08348AF4`, `0x08346290` |
| `emerald_kaizo` | inherits `0x03005D8C` (`[0x02025A00, +128)`) | `0x03005D94` -> `[0x02029808, +128)` (`0x83D0`) | `0x083203CC`, `0x0831DC82` |
| `ruby` / `sapphire` | static `0x02025734` (size `44`) | static `0x020300A0` (2-boot `cur_box=0`; disabled) | `pokemon_read_pc_box_gba` requires non-zero pointer |

> [!NOTE]
> Static EWRAM `gPokemonStorage` at `0x020300A0` (`.boxes` at `0x020300A4`, `23`/`25` ROM hits in
> both Ruby V1.1 and Sapphire Rev 2, `cur_box=0` across 2 boots) stays disabled in `ruby.json` /
> `sapphire.json` until static-storage support (`pokemon_storage_ptr_gba_address == 0`) is added to
> `pokemon_reader.c` and `tools/gamedata/generate_gamedata.py`.

### 2.2 Proven Battle Lifecycle & Battle-UI Globals

| Symbol | `emerald` / `kaizo` | `emerald_legacy` | `firered` / `leafgreen` | `ruby` / `sapphire` |
| --- | --- | --- | --- | --- |
| `gMain` + `inBattle` | `0x030022C0` `+0x439` bit `1` | `0x030024A0` `+0x439` bit `1` | `0x030030F0` `+0x439` bit `1` | `0x03001770` `+0x43D` bit `1` |
| `gBattleMons` (`88`, hp `40`, st `0x18`) | `0x02024084` | `0x02024084` | `0x02023BE4` | `0x02024A80` (`363` hits) |
| `gBattleTypeFlags` | `0x02022FEC` | `0x02022FEC` | `0x02022B4C` | `0x020239F8` (`251` hits) |
| `gBattlersCount` | `0x0202406C` | `0x0202406C` | `0x02023BCC` | `0x02024A68` (`147` hits) |
| `gBattlerPartyIndexes` | `0x0202406E` | `0x0202406E` | `0x02023BCE` | `0x02024A6A` (`255` hits) |
| `gBattlerPositions` | `0x02024076` | `0x02024076` | `0x02023BD6` | `0x02024A72` (`29` hits) |
| `gCurrentTurnActionNumber` | `0x02024082` | `0x02024082` | `0x02023BE2` | `0x02024A7E` (`20` hits) |
| `gAbsentBattlerFlags` | `0x02024210` | `0x02024210` | `0x02023D70` | `0x02024C0C` (`67` hits) |
| `gBattleOutcome` | `0x0202433A` | `0x0202433A` | `0x02023E8A` | `0x02024D26` (`39` hits; `0x24D1E` is a menu startup flag) |
| `gBattleMainFunc` | `0x03005D04` | `0x03005EE4` | `0x03004F84` | `0x030042D4` (`46` hits) |
| `gBattlerControllerFuncs` | `0x03005D60` | `0x03005F40` | `0x03004FE0` | `0x03004330` (`163` hits) |
| `gActionSelectionCursor` | `0x020244AC` | `0x020244AC` | `0x02023FF8` | `0x02024E60` (`20` hits) |
| `gMoveSelectionCursor` | `0x020244B0` | `0x020244B0` | `0x02023FFC` | `0x02024E64` (`29` hits) |

ROM Thumb callback pointers shipped per exact-hash config (`HandleInputChooseTarget` remains `0`):

- **Emerald & Emerald Kaizo** (all 5 Thumb functions byte-identical): `HandleTurnActionSelectionState` `0x0803BE75`, `RunTurnActions` `0x0803D819`, `HandleInputChooseAction` `0x08057589`, `HandleInputChooseMove` `0x08057BFD`, `Controller_WaitForString` `0x080597B5`.
- **Emerald Legacy 1.1.4**: `HandleTurnActionSelectionState` `0x0803C385`, `RunTurnActions` `0x0803DD29`, `HandleInputChooseAction` `0x08057E1D`, `HandleInputChooseMove` `0x08058491`, `Controller_WaitForString` `0x0805A0E9`.
- **LeafGreen V1.1**: `HandleTurnActionSelectionState` `0x08014055`, `RunTurnActions` `0x080155DD`, `HandleInputChooseAction` `0x080E7629`, `HandleInputChooseMove` `0x080E7975`, `Controller_WaitForString` `0x080E891D`.
- **Ruby V1.1 & Sapphire Rev 2**: `HandleTurnActionSelectionState` `0x08012325`, `RunTurnActions` `0x080138F1`, `HandleInputChooseAction` `0x0802C099`, `HandleInputChooseMove` `0x0802C68D`, `Controller_WaitForString` (move-refusal handler) `0x0802D90D`.
- **FireRed Rev 0/1**: RAM battle/UI globals pinned (`vanilla-firered-rev1.json`), but ROM callbacks stay undeclared (`battleUiVerified = false`) until a Rev 0 ROM is probed.

### 2.3 Remaining Targets Before Interactive Touch Controls / Party Switching

- Probe FireRed Rev 0 ROM callbacks (`HandleTurnActionSelectionState`, `RunTurnActions`, `HandleInputChooseAction`, `HandleInputChooseMove`, `Controller_WaitForString`) and `HandleInputChooseTarget` across all 7 games.
- Probe battle party-menu cursor and action submenu state + wire live providers and physical-device acceptance (`moveSelectionVerified`, `partyCursorVerified`, `partySwitchVerified`, `partyActionMenuVerified`, `interactiveControlsVerified` stay `false`).

## 3. Native Config-Driven UI Reader & Inheritance Isolation

- `pokemon_read_battle_ui_gba()` and `pokemon_read_player_location_gba()` in `native/src/pokemon_reader.c` run off generated `GameMemoryConfig` fields (`native/src/gamedata_configs_gen.h`).
- Unverified CFRU/binary hacks inheriting from `firered_rev0.json` (`ghost_grey.json`, `radical_red.json`, `gs_chronicles.json`, `pokemon_odyssey.json`) continue to explicitly clear battle/UI fields so they fail closed.

## 4. ROM-Free Test & Phase 0 Tooling Coverage

- **Native C fixtures (`native/tests/test_memory_fixture.c`, `native/tests/test_pokemon_reader.c`):** Exercises production `CONFIG_EMERALD`, `CONFIG_FIRERED`, `CONFIG_LEAFGREEN`, `CONFIG_EMERALD_LEGACY`, `CONFIG_EMERALD_KAIZO`, `CONFIG_RUBY`, and `CONFIG_SAPPHIRE` explicit `SaveBlock1` ASLR/static resolution, 14-box PC replay (on pointer-based games; `PC_BOX_UNSUPPORTED` on R/S), battle lifecycle gating, non-KO `gCurrentTurnActionNumber = 1, 2` vs `gAbsentBattlerFlags = 0`, teardown (`gBattleOutcome != 0` / `gMain.inBattle == 0` with stale `gBattleMons`), and Battle UI menu/cursor decoding (`1`, `2`, `8`, `7`).
- **Kotlin unit tests (`app/src/test/java/com/dualdex/battle/VanillaBattleUiAuditTest.kt`, `Wave2VanillaInPlacePackTest.kt`, `RomHackProfileTest.kt`, `ProfileSchemaValidatorTest.kt`):** Verifies unlocked `battleStateReadVerified` / `battleUiVerified` / cursor flags across all 6 exact-UI profiles + `vanilla_firered` (`battleUiVerified = false`), while keeping `moveSelectionVerified`, `party*Verified`, and `interactiveControlsVerified` strictly `false`.
- **Phase 0 batch extractor (`tools/rom-evidence/phase0_batch_extract.py`):** Scans a private local ROM directory, runs `rom_identify.py --json`, dispatches `vanilla_inplace_extract.py` / `cfru_extract.py` / `expansion_extract.py`, and emits sanitized JSON reports outside Git checkouts.

## 5. Phase 0B & Wave 4 Live-Battle Evidence Manifests

Sanitized, ROM-free evidence manifests are committed under `tools/rom-evidence/evidence/` (including 2-boot `saveblock1_pc_probe` / `live_battle_probe` addenda in all 7 Vanilla/In-Place manifests):

- `vanilla-emerald.json` (`BPEE`, `a9dec84d…`), `emerald-kaizo.json` (`BPEE`, `ceb218cf…`),
  `emerald-legacy-1_1_4.json` (`BPEE`, `9ca1c7be…`): all `6/6` tables extracted; 2-boot probes
  plus live production C reader checks verify explicit `SaveBlock1`, 14-box PC Box (`PC_BOX_AVAILABLE`),
  live battle lifecycle, and Battle UI (`1` / `2` / `7`).
- `vanilla-firered-rev1.json` (`BPRE` Rev 1, `729041b9…`), `vanilla-leafgreen-v11.json` (`BPGE` V1.1,
  `2f978f63…`): all `6/6` tables extracted; 2-boot probes plus live C reader checks verify explicit
  `SaveBlock1` (`0x03005008`), 14-box PC Box (`0x03005010`, LeafGreen `pc_box_rev1_rom_shift = 0`),
  live battle lifecycle, and LeafGreen V1.1 Battle UI callbacks & cursors.
- `vanilla-ruby-v11.json` (`AXVE` V1.1, `0d809099…`), `vanilla-sapphire-rev2.json` (`AXPE` Rev 2,
  `02ca4151…`): all `6/6` tables extracted (`349` items); IWRAM parties (`0x03004350` / `0x03004360`
  / `0x030045B8` / `0x030045C0`) and static `SaveBlock1` (`0x02025734`) shipped; 2-boot probes plus
  live C reader checks confirm `gMain` (`0x03001770 + 0x43D` bit `1`), battle globals including
  `gBattleOutcome` (`0x02024D26`), and Battle UI callbacks & cursors. Static EWRAM `gPokemonStorage`
  (`0x020300A0`, `cur_box = 0` over 2 boots) remains disabled pending static PC reader support.
