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
| `vanilla_firered` | **`true`** | **`true`** (Rev 0: symbol-derived, not ROM-probed; Rev 1 `+0x14` live-probed) | `PC_BOX_AVAILABLE` (`0x03005010`) | `false` |
| `vanilla_leafgreen` | **`true`** | **`true`** (single V1.1 hash) | `PC_BOX_AVAILABLE` (`0x03005010`, shift `0`) | `false` |
| `emerald_legacy` | **`true`** | **`true`** (single 1.1.4 hash) | `PC_BOX_AVAILABLE` (`0x03005F74`) | `false` |
| `emerald_kaizo` | **`true`** | **`true`** (single hash) | `PC_BOX_AVAILABLE` (`0x03005D94`) | `false` |
| `vanilla_ruby` | **`true`** | **`true`** (single V1.1 hash) | `PC_BOX_AVAILABLE` (static `0x020300A0`) | `false` |
| `vanilla_sapphire` | **`true`** | **`true`** (single Rev 2 hash) | `PC_BOX_AVAILABLE` (static `0x020300A0`) | `false` |

## 2. Verified `SaveBlock1`, PC Box, Battle Lifecycle & Battle-UI Addresses

### 2.1 `SaveBlock1` Location & PC Storage

| Game | `gSaveBlock1Ptr` / Window / Size | `gPokemonStoragePtr` / Window | ROM PC Tables (`gBaseStats`, `gSpeciesToNatDex`, shift) |
| --- | --- | --- | --- |
| `emerald` | `0x03005D8C` -> `[0x02025A00, +128)` (`0x3D88`) | `0x03005D94` -> `[0x02029808, +128)` (`0x83D0`) | `0x083203CC`, `0x0831DC82` |
| `firered_rev0` | `0x03005008` -> `[0x0202552C, +128)` (`0x3D68`) | `0x03005010` -> `[0x02029314, +128)` (`0x83D0`) | `0x08254784`, `0x08251FEE`, rev1 `+0x70` |
| `leafgreen` | inherits `0x03005008` (`[0x0202552C, +128)`) | `0x03005010` -> `[0x02029314, +128)` (`0x83D0`) | `0x082547D0`, `0x0825203A`, shift `0` |
| `emerald_legacy` | `0x03005F6C` -> `[0x02025A14, +128)` (`0x3D98`) | `0x03005F74` -> `[0x0202982C, +128)` (`0x83D0`) | `0x08348AF4`, `0x08346290` |
| `emerald_kaizo` | inherits `0x03005D8C` (`[0x02025A00, +128)`) | `0x03005D94` -> `[0x02029808, +128)` (`0x83D0`) | `0x083203CC`, `0x0831DC82` |
| `ruby` | static `0x02025734` (size `44`) | static `0x020300A0` (no pointer, ASLR `0`, `0x83D0`) | `0x081FEC30`, `0x081FC52E`, shift `0` |
| `sapphire` | inherits `0x02025734` (size `44`) | static `0x020300A0` (no pointer, ASLR `0`, `0x83D0`) | `0x081FEBC0`, `0x081FC4BE`, shift `0` |

> [!NOTE]
> Retail Ruby (`AXVE` V1.1) and Sapphire (`AXPE` Rev 2) place `gPokemonStorage` statically at
> `0x020300A0` (no `gPokemonStoragePtr` / ASLR window). `pokemon_read_pc_box_gba()` and
> `tools/gamedata/generate_gamedata.py` support static-base PC storage (`ptr == 0 && base != 0 &&
> aslr == 0`), verified 2-boot (`jitter=0, 60`) across all 14 boxes (`0..13 -> PC_BOX_AVAILABLE`,
> `box 14 -> PC_BOX_UNREADABLE`; `occupied_slots = 0` in fresh new-game runs).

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
- **FireRed Rev 0 & Rev 1**: Normal wild/trainer battles use `battle_controller_player.c` (Oak's Lab tutorial battle uses `SetControllerToOakOrOldMan` `0x080E7651`/`0x080E799D`, which intentionally fails closed to UI `4`). All 5 player/main UI pointers shift by an exact **`+0x14`** between `pokefirered.sym` (Rev 0: `HandleTurnActionSelectionState` `0x08014041`, `RunTurnActionsFunctions` `0x080155C9`, `HandleInputChooseAction` `0x0802E439`, `HandleInputChooseMove` `0x0802EA11`, `CompleteOnInactiveTextPrinter2` `0x08030611`) and `pokefirered_rev1.sym` / live FireRed Rev 1 Route 1 (`0x08014055`, `0x080155DD`, `0x0802E44D`, `0x0802EA25`, `0x08030625`). `pokemon_read_battle_ui_gba()` gates `battle_ui_rev1_rom_shift` (`0x14`) on GBA cartridge header revision byte `0x080000BC` (`0` or `1`, failing closed on unreadable or `> 1`).
- **LeafGreen V1.1**: Live Route 1 wild-battle probe confirms normal battles use `battle_controller_player.c` (`HandleTurnActionSelectionState` `0x08014055`, `RunTurnActionsFunctions` `0x080155DD`, `HandleInputChooseAction` `0x0802E44D`, `HandleInputChooseMove` `0x0802EA25`, `CompleteOnInactiveTextPrinter2` `0x08030625`; Oak's Lab `OakOldMan` fails closed to `4`).

### 2.3 Remaining Targets Before Interactive Touch Controls / Party Switching

- Probe `HandleInputChooseTarget` across all 7 games.
- Probe battle party-menu cursor and action submenu state + wire live providers and physical-device acceptance (`moveSelectionVerified`, `partyCursorVerified`, `partySwitchVerified`, `partyActionMenuVerified`, `interactiveControlsVerified` stay `false`).

### 2.4 Touch Controller Input Rules

`VanillaTouchBattleController` and `BattleInteractionPolicy` refuse input unless every rule holds. The
same checks run before a macro, between its presses, and inside the write itself.

- **RetroAchievements Hardcore.** One check, `isHardcoreBlocked`, covers both sources: the dispatcher's
  `isInteractiveAllowed` and the new `VanillaBattleControlContext.raHardcoreActive`. Either one refuses
  everything, ahead of every other reason. `BattleInteractionPolicy.evaluate` has the same
  `raHardcoreActive` input and then grants no capability. Both default to `false`:
  `CompanionViewModel` still folds Hardcore into `userEnabled`, which blocks input but reports the
  Settings reason until integration passes the flag.
- **Doubles.** Only `playerBattlerCount == 1` is accepted. The native reader counts battler positions,
  so a Double Battle with a fainted partner still reports 2. `HandleInputChooseTarget` is unprobed (§2.3),
  so nothing else proves that a move cannot open the target prompt. Party switching now needs the same
  proof.
- **`gBattlerControllerFuncs` while a menu opens.** Only `COMMAND_MENU`, `ANIMATION_OR_TEXT` and
  `UNKNOWN` may precede the expected menu. Any other state aborts at once instead of waiting for the
  timeout, such as `SELECTION_MESSAGE` when the active Pokémon is trapped.
- **`gPartyMenu.slotId`** (`pret/pokeemerald` and `pret/pokefirered src/party_menu.c`). 0-5 are party
  slots, 6 is CONFIRM (never shown when switching in battle) and 7 is CANCEL. UP from CANCEL lands on
  the last party member. The walk accepts occupied slots and 7, and aborts if a press moves the cursor
  anywhere but the expected slot.
- **Ruby and Sapphire have no `gPartyMenu`.** The cursor lives in sprite data (`gSprites[...].data[0]`),
  so a party reader for them needs its own evidence and must report the same 0-5 / 7 convention.

These rules change no profile flag. `partyCursorVerified`, `partySwitchVerified`,
`partyActionMenuVerified` and `interactiveControlsVerified` stay `false` for all eight games.

## 3. Native Config-Driven UI Reader & Inheritance Isolation

- `pokemon_read_battle_ui_gba()` and `pokemon_read_player_location_gba()` in `native/src/pokemon_reader.c` run off generated `GameMemoryConfig` fields (`native/src/gamedata_configs_gen.h`), with `battle_ui_rev1_rom_shift` gated on header revision byte `0x080000BC` (`<= 1`).
- `tools/gamedata/generate_gamedata.py` marks `BATTLE_UI_FIELDS` non-inheritable across `base` chains so `firered_rev0.json` children (`ghost_grey.json`, `radical_red.json`, `gs_chronicles.json`, `pokemon_odyssey.json`, `unbound.json`) can never inherit parent FireRed Battle UI callbacks.

## 4. ROM-Free Test & Phase 0 Tooling Coverage

- **Native C fixtures (`native/tests/test_memory_fixture.c`, `native/tests/test_pokemon_reader.c`):** Exercises production `CONFIG_EMERALD`, `CONFIG_FIRERED` (both Rev 0 and Rev 1 via `0x080000BC`, plus refusal of cross-revision callbacks and `rev > 1`), `CONFIG_LEAFGREEN`, `CONFIG_EMERALD_LEGACY`, `CONFIG_EMERALD_KAIZO`, `CONFIG_RUBY`, and `CONFIG_SAPPHIRE` explicit `SaveBlock1` ASLR/static resolution, 14-box PC replay (both pointer-based and static-base R/S `0x020300A0` + ROM species/dex lookup), battle lifecycle gating, non-KO `gCurrentTurnActionNumber = 1, 2` vs `gAbsentBattlerFlags = 0`, teardown (`gBattleOutcome != 0` / `gMain.inBattle == 0` with stale `gBattleMons`), and Battle UI menu/cursor decoding (`1`, `2`, `8`, `7`). `test_battle_ui_transitions_all_touch_layouts` drives the full command → opening → move → refusal → turn → command sequence, and Doubles refusal, on all 7 layouts plus Heart & Soul.
- **Kotlin controller tests (`VanillaTouchBattleControllerTest.kt`, `BattleInteractionPolicyTest.kt`):** Hardcore raised before every write of every action, every UI state during menu opening, every party size and cursor slot including CANCEL, impossible slot ids, cursor jumps, and all 8 bundled profiles through the policy.
- **Kotlin unit tests (`app/src/test/java/com/dualdex/battle/VanillaBattleUiAuditTest.kt`, `Wave2VanillaInPlacePackTest.kt`, `RomHackProfileTest.kt`, `ProfileSchemaValidatorTest.kt`, `RomCompatibilityTest.kt`, `Wave4TouchBattleIntegrationTest.kt`):** Verifies unlocked `battleStateReadVerified` / `battleUiVerified` / cursor flags across all 7 Vanilla/In-Place profiles (`vanilla_firered` included), while keeping `moveSelectionVerified`, `party*Verified`, and `interactiveControlsVerified` strictly `false`.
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
  live battle lifecycle, and normal `battle_controller_player.c` Route 1 Battle UI (`0x08014055`,
  `0x080155DD`, `0x0802E44D`, `0x0802EA25`, `0x08030625`, FireRed `+0x14` shift vs Rev 0).
- `vanilla-ruby-v11.json` (`AXVE` V1.1, `0d809099…`), `vanilla-sapphire-rev2.json` (`AXPE` Rev 2,
  `02ca4151…`): all `6/6` tables extracted (`349` items); IWRAM parties (`0x03004350` / `0x03004360`
  / `0x030045B8` / `0x030045C0`), static `SaveBlock1` (`0x02025734`), and static 14-box EWRAM
  `gPokemonStorage` (`0x020300A0`, `occupied_slots = 0` in new-game probes, `PC_BOX_AVAILABLE`
  on boxes `0..13`, `PC_BOX_UNREADABLE` on box `14`) shipped alongside live battle & Battle UI.

## 6. Wave 6 Live In-Battle Singles Calculator ABI (7 Games)

`pokemon_read_live_battler_state_gba()` now supports all 7 Vanilla/In-Place titles (`GAME_EMERALD`, `GAME_FIRERED`, `GAME_LEAFGREEN`, `GAME_RUBY`, `GAME_SAPPHIRE`, `GAME_EMERALD_LEGACY`, `GAME_EMERALD_KAIZO`) using `LIVE_BATTLER_TYPES_VANILLA_GEN3 = 4`, keeping `GAME_GHOST_GREY` fail-closed.

| Symbol | Emerald / Kaizo / Legacy | FireRed / LeafGreen | Ruby / Sapphire | Width / Stride |
| --- | --- | --- | --- | --- |
| `gSideStatuses` | `0x0202428E` | `0x02023DDE` | `0x02024C7A` | `u16[2]` (`stride = 2`) |
| `gStatuses3` | `0x020242AC` | `0x02023DFC` | `0x02024C98` | `u32[4]` |
| `gBattleWeather` | `0x020243CC` | `0x02023F1C` | `0x02024DB8` | `u16` |

- **BattlePokemon `0x58` layout:** Standard Gen III (`+0x0C..+0x12 moves[4]`, `+0x18..+0x1F statStages[8]` with `+0x18` HP stage validated `<= 12` and no `type3` byte, `+0x20 u8 ability` domain `0..77`, `+0x21..+0x22` 0-based Gen III types with `types[2] = 0xFF`, `+0x28/+0x2A/+0x2C/+0x2E` hp/level/maxHP/item, `+0x48/+0x4C/+0x54` pid/status1/otId).
- **Species / PID+OTID domain:** Rejects empty Gen III slots `252..276` and `> 411`; Ruby & Sapphire bind PID/OTID against IWRAM `gPlayerParty` (`0x03004360`) / `gEnemyParty` (`0x030045C0`) via `read_party_region()`.
- **Positive `battle.kind` allowlist:** `BATTLE_KIND_WILD_SINGLE` (`0x14`) on Emerald, Emerald Kaizo, Emerald Legacy, Ruby, and Sapphire; `BATTLE_KIND_TRAINER_SINGLE` (`0x1C`) on FireRed and LeafGreen.
- **Calculator boundary (`CalcRequestBoundary` / `VanillaGen3CalcInputs`):** Rebinds `field.weather` strictly for single-bit ordinary Gen III weather (`0x0001` Rain, `0x0008` Sand, `0x0020` Sun — failing closed on Hail `0x0080`, permanent/overworld weather `0x0004`/`0x0010`/`0x0040`, downpour `0x0002`, and multi-bit masks), defender `Reflect`/`Light Screen` (`0x0001`/`0x0002`, failing closed on other side bits), active `gStatuses3 != 0`, live `moves[4]` containment (refusing unread `status2`/counter moves `Rollout`/`Ice Ball`/`Fury Cutter`/`Spit Up`), species/item/ability domain checks (`1..376` excluding `175` Enigma Berry; `0..77` abilities), and live `rawStats`/`types` (`applyVanillaRawStats` in `calc_bundle.js`); emits `VANILLA_LIVE_BADGE_BOOST_UNREAD` so live Vanilla forecasts cap honestly at `ESTIMATED` while badge flags remain unread.
