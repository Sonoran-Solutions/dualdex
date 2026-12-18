# Vanilla Gen III Battle-State & Battle-UI Audit (`BPEE` / `BPRE`)

Audit of committed `pret/pokeemerald` and `pret/pokefirered` memory evidence, native reader
contracts, and `VanillaTouchBattleController` readiness for:

- `vanilla_emerald` (`app/src/main/assets/profiles/vanilla_emerald.json`, `BPEE`, `gameId = 1`,
  SHA-256 `a9dec84dfe7f62ab2220bafaef7479da0929d066ece16a6885f6226db19085af`)
- `vanilla_firered` (`app/src/main/assets/profiles/vanilla_firered.json`, `BPRE`, `gameId = 2`,
  Rev 0 SHA-256 `3d0c79f1627022e18765766f6cb5ea067f6b5bf7dca115552189ad65a5c3a8ac`,
  Rev 1 SHA-256 `729041b940afe031302d630fdbe57c0c145f3f7b6d9b8eca5e98678d0ca4d059`)

## 1. Verdict: Fail-Closed Flags Must Stay `false`

**Neither `battleStateReadVerified` nor any Battle-UI / cursor flag (`battleUiVerified`,
`commandCursorVerified`, `moveCursorVerified`, `partyCursorVerified`, `moveSelectionVerified`,
`partySwitchVerified`, `partyActionMenuVerified`, `interactiveControlsVerified`) can be enabled
from the committed symbol evidence today.**

All of these flags MUST remain `false` in `vanilla_emerald.json` and `vanilla_firered.json` until
the missing retail ROM addresses and native reader paths listed in §3 are probed and verified.

## 2. Committed Evidence Audit (`gamedata/gen3/` & Native Reader)

### 2.1 What Is Proven Today

| Surface | Emerald (`gamedata/gen3/emerald.json`) | FireRed Rev 0/1 (`gamedata/gen3/firered_rev0.json`) | Status |
| --- | --- | --- | --- |
| Player party & count | `0x244EC` / `0x244E9` | `0x24284` / `0x24029` | Proven (`pret` symbols + `audit_vanilla_layout.py`) |
| Enemy party & count | `0x24744` / `0x244EA` | `0x2402C` / `0x2402A` | Proven (`src/pokemon.c` declaration order; gated on battle lifecycle) |
| `struct BattlePokemon` stride / fields | size `88`, `hp = 0x28`, `statStages = 0x18` | size `88`, `hp = 0x28`, `statStages = 0x18` | Source-verified (`include/pokemon.h`) |
| PC storage & ROM tables | `gPokemonStoragePtr` `0x03005D94`, `gPokemonStorage` `0x02029808` (+128B ASLR) | `gPokemonStoragePtr` `0x03005010`, `gPokemonStorage` `0x02029314` (+128B ASLR, Rev 1 ROM shift `0x70`) | Proven |
| Rev 0 / Rev 1 RAM equivalence | N/A | 889 EWRAM+IWRAM symbols identical | Proven (`audit_vanilla_layout.py`) |

### 2.2 What Is Unproven, Contradicted, or Undeclared

1. **`battle_mons_offset` is unproven/contradicted on retail images:**
   - `emerald.json` declares `0x24064` and `firered_rev0.json` declares `0x23F90`.
   - As documented in [VANILLA_CALCULATOR_EVIDENCE.md](VANILLA_CALCULATOR_EVIDENCE.md) §§5.1, 7.1, 7.3,
     `gBattleMons` sits in linker-ordered EWRAM `.bss` after asset-dependent translation units, so
     stubbed-asset decompilation builds cannot prove its retail address.
   - `tools/vanilla-runtime-probe/probe.py` observed opening-battle `BattlePokemon` records at
     **Emerald `0x02024084`** and **FireRed Rev 0 `0x02023BE4`** (diagnostic opening-scene addresses
     only), and retail FireRed Rev 0 has **zero** literal references to `0x02023F90`.
   - Furthermore, FireRed's legacy `0x23F90` base (`4 × 88 = 0x160` bytes -> `0x23F90..0x240EF`)
     structurally collides with proven `gPlayerPartyCount` (`0x24029`), `gEnemyPartyCount` (`0x2402A`),
     and `gEnemyParty` (`0x2402C`) starting right inside `gBattleMons[1]` (`0x23FE8..0x2403F`), proving
     `0x23F90` cannot hold 4 `BattlePokemon` structs in retail FireRed.
2. **Battle lifecycle globals are completely undeclared:**
   - Neither `emerald.json` nor `firered_rev0.json` declares `main_struct_gba_address`,
     `main_in_battle_byte_offset`, `main_in_battle_bit` (`gMain.inBattle`), `battlers_count_offset`,
     `battle_type_flags_offset`, `battle_outcome_offset`, `battler_party_indexes_offset`,
     `battler_positions_offset`, or `absent_battler_flags_offset`.
   - In `native/src/pokemon_reader.c`, `pokemon_read_battle_lifecycle()` returns
     `BATTLE_LIFECYCLE_UNKNOWN` when `layout_declares_lifecycle_gate(config)` or the battle global
     offsets are absent; `pokemon_read_enemy_party_gba()` returns `0`; `pokemon_resolve_active_enemy()`
     returns `ACTIVE_ENEMY_UNKNOWN`.
   - Enabling `battleStateReadVerified: true` without declaring `gMain.inBattle` would activate
     `read_legacy_battle_presence()`, which inspects `gBattleMons[0].species` (not cleared on battle
     exit) while leaving enemy-party reads disabled.
3. **Battle UI controller/cursor offsets & native reader path are absent:**
   - `pokemon_read_battle_ui_gba()` (`native/src/pokemon_reader.c`) currently reads controller
     callbacks and cursors **only** for `GAME_HEART_AND_SOUL` (using hardcoded constants in
     `native/src/hns_live_battle_layout_gen.h`). Every other game delegates to
     `pokemon_read_battle_ui_state()`, which returns only `0` or `5` (`UNKNOWN`) with zero battler
     index, zero player battler count, and zero cursor fields.
   - `CompanionViewModel.vanillaWildBattleProvider` and `vanillaPartyMenuCursorProvider` default to
     `null` (fail-closed) in production.

## 3. Exact Offsets & Work Required Before Promotion

### 3.1 Phase 0 Local ROM Probe Targets for `battleStateReadVerified: true`

For retail **Emerald (`BPEE`)**, **FireRed Rev 0 (`BPRE` rev 0)**, and **FireRed Rev 1 (`BPRE` rev 1)**
(note: confirm Rev 1 EWRAM/IWRAM addresses match Rev 0 for retail builds, not just stubbed builds):

- `gMain` (`main_struct_gba_address` in IWRAM) and `inBattle` byte/bit (`main_in_battle_byte_offset`,
  `main_in_battle_bit`)
- `gBattleMons` (`battle_mons_offset` in EWRAM)
- `gBattlersCount` (`battlers_count_offset`)
- `gBattleTypeFlags` (`battle_type_flags_offset`) + verification of `BATTLE_TYPE_DOUBLE`,
  `BATTLE_TYPE_LINK`, `BATTLE_TYPE_TRAINER`, `BATTLE_TYPE_MULTI` bit positions
- `gBattleOutcome` (`battle_outcome_offset`)
- `gBattlerPartyIndexes` (`battler_party_indexes_offset`)
- `gBattlerPositions` (`battler_positions_offset`)
- `gAbsentBattlerFlags` (`absent_battler_flags_offset`)
- Wire `CompanionViewModel.vanillaWildBattleProvider` to authoritative `gBattleTypeFlags` state.

### 3.2 Additional Targets for `battleUiVerified`, Cursor Flags, and Touch Controls

1. **Command & Move Menu (`battleUiVerified`, `commandCursorVerified`, `moveCursorVerified`,
   `moveSelectionVerified`, `interactiveControlsVerified`):**
   - `gBattleMainFunc` (IWRAM) and ROM Thumb addresses for `HandleTurnActionSelectionState` and
     `RunTurnActions`
   - `gBattlerControllerFuncs` (IWRAM, 4 × `u32`) and ROM Thumb addresses for
     `HandleInputChooseAction`, `HandleInputChooseMove`, `HandleInputChooseTarget`,
     `Controller_WaitForString` (and disambiguation from Oak/Safari/link controllers)
   - `gActionSelectionCursor` (EWRAM, 4 bytes) and `gMoveSelectionCursor` (EWRAM, 4 bytes)
   - Extend `GameMemoryConfig` and `pokemon_read_battle_ui_gba()` to decode these config-driven fields
     for `GAME_EMERALD` and `GAME_FIRERED` (never hardcoding H&S addresses).
2. **Party Switching (`partyCursorVerified`, `partySwitchVerified`, `partyActionMenuVerified`):**
   - Retail EWRAM/IWRAM addresses for battle party-menu cursor slot and action submenu state, plus
     a native reader wired to `CompanionViewModel.vanillaPartyMenuCursorProvider`.

## 4. ROM-Free Test & Phase 0 Tooling Coverage

- **Native C fixtures (`native/tests/test_memory_fixture.c`):** Exercises Vanilla Emerald and
  FireRed fail-closed production behavior (lifecycle `UNKNOWN`, empty enemy party, `UNKNOWN` battle
  UI state, stat stages) as well as synthetic config-driven Vanilla Singles, Doubles occupancy,
  teardown (`gBattleOutcome != 0` / `gMain.inBattle == 0` with stale `gBattleMons`), and UI gating.
- **Kotlin unit tests (`app/src/test/java/com/dualdex/battle/VanillaBattleUiAuditTest.kt`):**
  Verifies that shipped `vanilla_emerald.json` and `vanilla_firered.json` keep all battle-state,
  battle-UI, cursor, and interactive flags `false`, and verifies fail-closed controller/availability
  behavior for Doubles, trainer Run blocks, and missing party-cursor support.
- **Phase 0 batch extractor (`tools/rom-evidence/phase0_batch_extract.py`):** Scans a private local
  ROM directory, runs `rom_identify.py --json`, dispatches `vanilla_inplace_extract.py` /
  `cfru_extract.py` (with auto-detected FireRed Rev 0 `--base`) / `expansion_extract.py` (plus
  optional `rom_observe.py`), and emits sanitized JSON reports outside Git checkouts.

## 5. Phase 0B Vanilla / In-Place Local Probe Findings

Sanitized, ROM-free evidence manifests are committed under `tools/rom-evidence/evidence/`:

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
