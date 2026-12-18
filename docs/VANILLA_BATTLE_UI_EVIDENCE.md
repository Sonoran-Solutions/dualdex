# Vanilla Gen III Battle-State & Battle-UI Audit (`BPEE` / `BPRE`)

Audit of committed `pret/pokeemerald` and `pret/pokefirered` memory evidence, native reader
contracts, and `VanillaTouchBattleController` readiness for:

- `vanilla_emerald` (`app/src/main/assets/profiles/vanilla_emerald.json`, `BPEE`, `gameId = 1`,
  SHA-256 `a9dec84dfe7f62ab2220bafaef7479da0929d066ece16a6885f6226db19085af`)
- `vanilla_firered` (`app/src/main/assets/profiles/vanilla_firered.json`, `BPRE`, `gameId = 2`,
  Rev 0 SHA-256 `3d0c79f1627022e18765766f6cb5ea067f6b5bf7dca115552189ad65a5c3a8ac`,
  Rev 1 SHA-256 `729041b940afe031302d630fdbe57c0c145f3f7b6d9b8eca5e98678d0ca4d059`)

## 1. Verdict & Capability Status

Two-boot jittered mGBA live-battle probes (`jitter=0, 60`) plus ROM Thumb literal cross-verification
have proven all live-battle lifecycle globals (`gMain.inBattle`, `gBattleMons`, `gBattleTypeFlags`,
`gBattlersCount`, `gBattlerPartyIndexes`, `gBattlerPositions`, `gAbsentBattlerFlags`,
`gBattleOutcome`) for **Vanilla Emerald (`BPEE`)** and **Vanilla FireRed (`BPRE` Rev 0 & Rev 1)**,
as well as battle-UI callbacks & action/move cursors for **Vanilla Emerald (`BPEE`)**.

| Capability Flag | `vanilla_emerald` | `vanilla_firered` | Basis |
| --- | --- | --- | --- |
| `battleStateReadVerified` | **`true`** | **`true`** | 2-boot live probe + ROM Thumb literal verification (`audit_vanilla_layout.py` confirms 889 EWRAM/IWRAM symbols identical between FireRed Rev 0 and Rev 1) |
| `battleUiVerified` | **`true`** | `false` | Emerald single exact SHA-256 (`a9dec84d…`) pins `gBattleMainFunc`, `gBattlerControllerFuncs`, and ROM Thumb handlers; FireRed ROM pointers shift between Rev 0 & Rev 1 (only Rev 1 probed locally) |
| `commandCursorVerified` | **`true`** | `false` | Emerald `gActionSelectionCursor` (`0x020244AC`) stepped `[0, 1, 3, 2, 0]` cleanly |
| `moveCursorVerified` | **`true`** | `false` | Emerald `gMoveSelectionCursor` (`0x020244B0`) stepped `[0, 1, 0]` cleanly |
| `moveSelectionVerified` / `interactiveControlsVerified` / `party*Verified` | `false` | `false` | Interactive battle controls and party-menu cursor remain closed until dedicated end-to-end input verification |

## 2. Verified Live-Battle & Battle-UI Addresses

### 2.1 Proven RAM Lifecycle & Battle Globals (`gamedata/gen3/emerald.json`, `firered_rev0.json`)

| Symbol | Emerald (`BPEE`) | FireRed Rev 0/1 (`BPRE`) | Evidence Summary |
| --- | --- | --- | --- |
| `gMain` + `inBattle` | `0x030022C0` `+0x439` bit `1` (794 ROM hits) | `0x030030F0` `+0x439` bit `1` (586 ROM hits) | Overworld `0` -> Active `1` -> Post-exit `0` while `gBattleMons[0].species` stays stale (`280` / `1`) |
| `gBattleMons` (size `88`, hp `+0x28`, statStages `+0x18`) | `0x02024084` (397 ROM hits; replaces legacy `0x24064`) | `0x02023BE4` (380 ROM hits; replaces colliding `0x23F90`) | Read live species & HP across 2 jittered boots |
| `gBattleTypeFlags` | `0x02022FEC` (428 ROM hits) | `0x02022B4C` (305 ROM hits) | `0x14` (`IS_MASTER\|FIRST_BATTLE`) / `0x1C` (`+TRAINER`) |
| `gBattlersCount` | `0x0202406C` (155 ROM hits) | `0x02023BCC` (154 ROM hits) | `2` in Singles |
| `gBattlerPartyIndexes` | `0x0202406E` (386 ROM hits) | `0x02023BCE` (293 ROM hits) | `[0, 0]` |
| `gBattlerPositions` | `0x02024076` (32 ROM hits) | `0x02023BD6` (30 ROM hits) | `[0, 1]` |
| `gAbsentBattlerFlags` | `0x02024210` (67 ROM hits) | `0x02023D70` (68 ROM hits) | Stays `0x00` throughout full 2-boot non-KO turn while `gCurrentTurnActionNumber` (`0x02024082` / `0x02023BE2`) cycles `[0, 1, 2]`; `Cmd_faintpokemon`/`bics` Thumb sites verified |
| `gBattleOutcome` | `0x0202433A` (61 ROM hits) | `0x02023E8A` (47 ROM hits) | `0x00 -> 0x01` (`WON`, Emerald) and `0x00 -> 0x02` (`LOST`, FireRed) prior to teardown |

### 2.2 Battle-UI Callbacks & Cursors (Emerald Shipped; FireRed Rev 1 Evidence Only)

- **Vanilla Emerald (`gamedata/gen3/emerald.json`, config-driven `pokemon_read_battle_ui_gba`):**
  - `gBattleMainFunc`: `0x03005D04` (`53` hits) — `HandleTurnActionSelectionState` = `0x0803BE75`, `RunTurnActions` = `0x0803D819`.
  - `gBattlerControllerFuncs`: `0x03005D60` (`258` hits) — `HandleInputChooseAction` = `0x08057589`, `HandleInputChooseMove` = `0x08057BFD`, `Controller_WaitForString` = `0x080597B5` (`HandleInputChooseTarget` stays `0` until probed in Doubles).
  - `gActionSelectionCursor`: `0x020244AC` (`21` hits); `gMoveSelectionCursor`: `0x020244B0` (`32` hits).
- **Vanilla FireRed (`tools/rom-evidence/evidence/vanilla-firered-rev1.json` only):**
  - Rev 1 observed `gBattleMainFunc` `0x03004F84` (`46` hits; Rev 1 `HandleTurnActionSelectionState` `0x08014055`, `RunTurnActions` `0x080155DD`), `gBattlerControllerFuncs` `0x03004FE0` (`230` hits; Rev 1 `HandleInputChooseAction` `0x080E7651`, `HandleInputChooseMove` `0x080E799D`), `gActionSelectionCursor` `0x02023FF8` (`29` hits), `gMoveSelectionCursor` `0x02023FFC` (`35` hits).
  - Kept undeclared in `firered_rev0.json` because `GAME_FIRERED` is shared across Rev 0 & Rev 1 and ROM function pointers shift between revisions.

### 2.3 Remaining Targets Before Interactive Touch Controls / Party Switching

- Probe FireRed Rev 0 ROM callbacks (`HandleTurnActionSelectionState`, `RunTurnActions`, `HandleInputChooseAction`, `HandleInputChooseMove`, `Controller_WaitForString`) and both games' `HandleInputChooseTarget`.
- Probe battle party-menu cursor and action submenu state + wire `CompanionViewModel.vanillaWildBattleProvider` and `vanillaPartyMenuCursorProvider` (`moveSelectionVerified`, `partyCursorVerified`, `partySwitchVerified`, `partyActionMenuVerified`, `interactiveControlsVerified` stay `false`).

## 3. Native Config-Driven UI Reader & Inheritance Isolation

- `native/include/pokemon_reader.h`, `tools/gamedata/generate_gamedata.py`, and `pokemon_read_battle_ui_gba()` in `native/src/pokemon_reader.c` now drive battle-UI decoding purely from `GameMemoryConfig` fields (`GAME_HEART_AND_SOUL` and `GAME_EMERALD` share one implementation; lifecycle-gated layouts without UI fields like `GAME_FIRERED` and `GAME_UNBOUND` fail closed to `5` when `ACTIVE` and `0` when inactive).
- All child configs inheriting from `emerald.json` (`emerald_legacy`, `emerald_kaizo`) and `firered_rev0.json` (`leafgreen`, `ghost_grey`, `radical_red`, `gs_chronicles`, `pokemon_odyssey`) explicitly override newly added battle lifecycle / UI fields to `null` (while `unbound.json` retains its own verified layout).

## 4. ROM-Free Test & Phase 0 Tooling Coverage

- **Native C fixtures (`native/tests/test_memory_fixture.c`, `native/tests/test_pokemon_reader.c`):** Exercises production `CONFIG_EMERALD` and `CONFIG_FIRERED` lifecycle gating, active Singles/Doubles occupancy, teardown (`gBattleOutcome != 0` / `gMain.inBattle == 0` with stale `gBattleMons`), and Emerald Battle UI menu/cursor decoding.
- **Kotlin unit tests (`app/src/test/java/com/dualdex/battle/VanillaBattleUiAuditTest.kt`):** Verifies the unlocked read/UI capabilities on `vanilla_emerald.json` & `vanilla_firered.json` while keeping interactive battle controls, move selection, and party switching strictly `false`.
- **Phase 0 batch extractor (`tools/rom-evidence/phase0_batch_extract.py`):** Scans a private local ROM directory, runs `rom_identify.py --json`, dispatches `vanilla_inplace_extract.py` / `cfru_extract.py` / `expansion_extract.py`, and emits sanitized JSON reports outside Git checkouts.

## 5. Phase 0B & Live-Battle Evidence Manifests

Sanitized, ROM-free evidence manifests are committed under `tools/rom-evidence/evidence/` (including 2-boot `live_battle_probe` addenda in `vanilla-emerald.json` and `vanilla-firered-rev1.json`):

- `vanilla-emerald.json` (`BPEE`, `a9dec84d…`), `emerald-kaizo.json` (`BPEE`, `ceb218cf…`),
  `emerald-legacy-1_1_4.json` (`BPEE`, `9ca1c7be…`): all `6/6` tables extracted (`runtime_config`
  valid, `gMoveNames` tolerates Kaizo's 2 in-place edited trailing-glyph rows within the <=5%
  Gen III glyph-only guard). Opening-battle probe on Emerald & Emerald Kaizo confirmed
  `gPlayerParty` (`0x020244EC`), `gEnemyParty` (`0x02024744`), and opening `gBattleMons`
  (`0x02024084`, Torchic `280` vs Poochyena `288`).
- `vanilla-firered-rev1.json` (`BPRE` Rev 1, `729041b9…`), `vanilla-leafgreen-v11.json` (`BPGE` V1.1,
  `2f978f63…`): all `6/6` tables extracted (`runtime_config` valid); opening-battle probe confirmed
  `gPlayerParty` (`0x02024284`), `gEnemyParty` (`0x0202402C`), and opening `gBattleMons`
  (`0x02023BE4`, Bulbasaur `1` vs Charmander `4`), matching FireRed Rev 0.
- `vanilla-ruby-v11.json` (`AXVE` V1.1, `0d809099…`), `vanilla-sapphire-rev2.json` (`AXPE` Rev 2,
  `02ca4151…`): all `6/6` tables extracted (`runtime_config` valid with `349` items and empty `0xFF`
  dummy placeholder descriptions). Literal-pool + Thumb `LDR` audit explains the legacy
  `party-count-inside-party` waiver in `gamedata/gen3/ruby.json` / `sapphire.json`: the legacy
  EWRAM offsets (`0x24490`/`0x2448C`/`0x246E8`/`0x246E4`) have `0` ROM literal hits; retail Ruby
  and Sapphire store `gPlayerPartyCount` (`0x03004350`), `gPlayerParty` (`0x03004360`),
  `gEnemyPartyCount` (`0x030045B8`), and `gEnemyParty` (`0x030045C0`) in **IWRAM** (plus static
  `gSaveBlock1` at `0x02025734` EWRAM). Resolving that waiver cleanly requires adding IWRAM party
  reader support to `GameMemoryConfig` / `pokemon_reader.c` in a dedicated native reader change.
