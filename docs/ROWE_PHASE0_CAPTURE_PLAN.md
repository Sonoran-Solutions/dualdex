# R.O.W.E. v2.1.9.1 — Phase 0 Audit & Capture Plan

Audit date: 2026-12-17. Scope: exact-release audit of `app/src/main/assets/profiles/rowe.json`,
`gamedata/gen3/rowe_2_1_9_1.json`, `app/src/main/java/com/dualdex/pokemon/rowe/RoweDataPack.kt`,
`tools/rom-evidence/rowe_data_contract.json`, and `tools/rom-evidence/evidence/static-symbols.json`,
plus exact Phase 0 capture commands for remaining fail-closed gaps.

Exact target ROM identity (private local file; never committed):
- Release: **Pokémon R.O.W.E. v2.1.9.1 Experimental**
- Size: `33,554,432` bytes (`CRC32 ad252fd3`)
- SHA-1: `81bd0f4bfa1c04ab2c6faab1bddd10e8a390ea77`
- SHA-256: `fdf6a69e9556efd4b7ff96829c0fba85072e6d91c3ec96faed744765c4a772d3`

---

## 1. Audited Status Matrix (Verified vs. Deliberately Fail-Closed)

| Subsystem | Current repo state | Independent evidence | Phase 0 gate required before enabling |
|---|---|---|---|
| **Exact ROM identity & profile** | `rowe.json` (`schemaVersion: 1`, `gameId: 10`, `isVerified: true`, `memoryLayoutVerified: true`) | `patch-identity.json`, `ROWE_2_1_9_1_RELEASE_EVIDENCE.md` | Complete. Keep `headerTitles: []` so bare Emerald never matches. |
| **Player party (`gPlayerParty`)** | `rowe_2_1_9_1.json` (`0x02025128`, count `0x02025125`, `PKMN_STORAGE_ROWE_76`, 5-read coherence via `rowe_raw_read_player_party`) | `static-symbols.json`, `ROWE_2_1_9_1_PARTY_LAYOUT_EVIDENCE.md`, `native/tests/test_rowe_*.c` | Complete for 76-byte player party reads. |
| **Static ROM tables (`RoweDataPack`)** | `gSpeciesNames` (`0x084180A4` ×13), `gMoveNames` (`0x0841E42C` ×17, safe `1..942`), `gBaseStats` (`0x08502C54` ×64, types `+12/+13`), `gBattleMoves` (`0x08435298` ×56, power `+2`, type `+3`), `gItems` (`0x08F76D78` ×56, 1000 rows), form table (`0x085E700C`), 19×19 UQ4.12 type matrix (`0x0842C182`) | `rowe_data_contract.json`, `ROWE_2_1_9_1_DATA_TEXT_EVIDENCE.md`, `RoweIntegrationTest.kt` | **Gap 1:** Verify `gBattleMoves` split/category byte offset (`categoryRule` currently `UNVERIFIED`), accuracy/PP offsets, and `gBaseStats` base stat byte offsets `0..5` (`baseStatsVerified` currently `false`) so hydrated R.O.W.E. moves pass the Expansion Tier-B `categoryVerified` gate. |
| **Expansion Tier-B Calculator** | `CalcRuleset.EXPANSION_TIER_B` (`ESTIMATED`, Singles ordinary-hit, 32 core abilities, 27 held items, 301 reviewed moves, UQ4.12 half-down/half-up arithmetic) | `expansion-tierb-entry.js`, `test_expansion_tierb.js`, `TierBCalcInputs.kt`, `CalcTierBCapabilityTest.kt` | Manual & out-of-battle party calcs ready once `gBattleMoves` category offset is verified in `RoweDataPack.kt`. Live battle calcs remain gated on `battleStateReadVerified`. |
| **Enemy party (`gEnemyParty`)** | **Fail-closed:** `enemyPartyOffset: 0` in `rowe.json`, undeclared in `rowe_2_1_9_1.json` | `static-symbols.json` names `gEnemyParty` (`0x020252F0`) and `gEnemyPartyCount` (`0x02025126`), **but** `ROWE_2_1_9_1_PARTY_LAYOUT_EVIDENCE.md` observed `gEnemyPartyCount == 0` during a visible wild battle! | **Gap 2:** Capture wild battle, trainer battle, and post-battle teardown; verify why wild `gEnemyPartyCount` read 0, confirm exact enemy slot count/stride (76-byte vs alternate struct), and prove teardown clearing. |
| **Battle state (`gBattleMons` & lifecycle)** | **Fail-closed:** `battleStateReadVerified: false`, `battleUiVerified: false`, `interactiveControlsVerified: false` | None yet (no battle globals in `static-symbols.json`'s 6-symbol subset). | **Gap 3:** Inspect all 150 embedded symbols at `0x08FB0670` and capture live battle RAM to verify `gBattleMons` base/stride/field offsets, `gBattleTypeFlags`, `gBattlersCount`, `gBattleOutcome`, `gMain.inBattle`, and `gBattleWeather` / `gSideStatuses`. |
| **Location & Badges (`SaveBlock1`)** | **Fail-closed:** undeclared in `rowe_2_1_9_1.json` | `static-symbols.json` names `gSaveBlock1Ptr` (`0x03004AFC`, pointer drifts per boot: `0x02026460 -> 0x0202644C`) and `gSaveBlock2Ptr` (`0x03004B00`). `gRegionMapEntries` (`0x08FD278C`) has 213 lead rows (count unverified). | **Gap 4:** Verify `pos.x`, `pos.y`, `mapGroup`, `mapNum`, and badge/flag offsets inside `*gSaveBlock1Ptr` across two map crossings + save/reload, plus confirm `gRegionMapEntries` exact record count from its ROM accessor. |
| **PC Box storage (`gPokemonStoragePtr`)** | **Fail-closed:** undeclared in `rowe_2_1_9_1.json` | None yet (R.O.W.E. uses a custom 76-byte party struct; boxed mon stride cannot be assumed to be vanilla 80 bytes). | **Gap 5:** Locate `gPokemonStoragePtr` (check 150-symbol table and SaveBlock/PC accessors), verify box count, slots-per-box, boxed mon byte stride, and packed field offsets across a deposit/withdraw checkpoint. |

---

## 2. Exact Phase 0 Local Probe Commands

Keep all ROMs, saves, states, screenshots, and raw outputs **outside** any Git working tree
(e.g., `/private/` or `/tmp/dualdex-phase0-rowe/`, verifying `/tmp/.git` does not interfere or
using `TMPDIR=/dev/shm`).

### Prerequisites
```bash
# Build the read-only host libretro probe adapter once:
./tools/vanilla-runtime-probe/build.sh

# Set local paths (outside Git):
export ROWE_ROM="/private/rowe-2.1.9.1.gba"
export MGBA_CORE="/private/mgba_libretro.so"
export OUT_DIR="/dev/shm/dualdex-phase0-rowe"
mkdir -p "$OUT_DIR"
```

### Step A — Exact Identity, Embedded 150-Symbol Inventory & Static Data Contract
```bash
# 1. Confirm exact ROM identity and the 6 pinned party/save symbols:
python3 tools/rom-evidence/rowe_symbols.py --rom "$ROWE_ROM" \
  > "$OUT_DIR/rowe-static-symbols.json"

# 2. Reproduce the sanitized static data/text contract:
python3 tools/rom-evidence/rowe_data.py --rom "$ROWE_ROM" \
  > "$OUT_DIR/rowe-data-contract.json"

# 3. Inspect all 150 embedded symbol names + addresses at 0x08FB0670 (local-only,
#    do NOT commit raw output — check for gBattleMons, gBattleTypeFlags, gBattlersCount,
#    gBattleOutcome, gMain, gPokemonStoragePtr, gBattleWeather, gSideStatuses):
python3 - <<'PY' > "$OUT_DIR/rowe-all-150-symbols.json"
import json, os, sys
sys.path.insert(0, "tools/rom-evidence")
from rowe_symbols import TABLE, COUNT, symbol_table
from ups_identity import MAX_ROM, read_local
rom = read_local(os.environ["ROWE_ROM"], MAX_ROM)
syms = symbol_table(rom, TABLE, COUNT)
print(json.dumps({k: f"0x{v:08x}" for k, v in sorted(syms.items())}, indent=2))
PY
```

### Step B — Multi-Boot EWRAM/IWRAM Pointer & Stability Probe (`rom_observe.py`)
Runs 3 boots with 60-frame boot jitter to confirm which addresses are static vs. drifting across
boots, explicitly probing `gPlayerParty`, `gEnemyParty`, `gSaveBlock1Ptr`, and `gSaveBlock2Ptr`:
```bash
python3 tools/rom-evidence/rom_observe.py \
  --rom "$ROWE_ROM" \
  --core "$MGBA_CORE" \
  --movie tools/rom-evidence/rowe-phase0-battle-stability.movie \
  --boots 3 \
  --boot-jitter 60 \
  --probe player_party_count=0x02025125:1 \
  --probe player_party=0x02025128:456 \
  --probe enemy_party_count=0x02025126:1 \
  --probe enemy_party=0x020252f0:456 \
  --probe saveblock1_ptr=0x03004afc:4 \
  --probe saveblock2_ptr=0x03004b00:4 \
  --output "$OUT_DIR/rowe-multiboot-stability.json"
```

### Step C — Targeted Runtime Captures (`rowe_observe.py`)
1. **Wild & Trainer Battle / Enemy Party / `gBattleMons`** (from private ordinary-gameplay battle
   checkpoints — wild encounter AND trainer battle):
```bash
# Wild battle / turn / heal checkpoint:
python3 tools/rom-evidence/rowe_observe.py \
  --rom "$ROWE_ROM" \
  --core "$MGBA_CORE" \
  --initial-state /private/rowe-wild-battle.state \
  --movie tools/rom-evidence/rowe-battle-heal.movie \
  --output "$OUT_DIR/rowe-wild-battle-observed.json" \
  --screens "$OUT_DIR/screens-wild"

# Trainer battle checkpoint (confirm gEnemyPartyCount > 0 and 76-byte enemy slots vs wild):
python3 tools/rom-evidence/rowe_observe.py \
  --rom "$ROWE_ROM" \
  --core "$MGBA_CORE" \
  --initial-state /private/rowe-trainer-battle.state \
  --movie tools/rom-evidence/rowe-battle-heal.movie \
  --output "$OUT_DIR/rowe-trainer-battle-observed.json" \
  --screens "$OUT_DIR/screens-trainer"
```

2. **Overworld Location (`*gSaveBlock1Ptr`) & PC Box Checkpoint**:
```bash
python3 tools/rom-evidence/rowe_observe.py \
  --rom "$ROWE_ROM" \
  --core "$MGBA_CORE" \
  --initial-state /private/rowe-overworld-checkpoint.state \
  --movie tools/rom-evidence/rowe-phase0-location-pc.movie \
  --output "$OUT_DIR/rowe-location-pc-observed.json" \
  --screens "$OUT_DIR/screens-location-pc"
```

### Step D — Local-Only Accessor Verification (`arm-none-eabi-objdump`)
Keep all disassembly local; commit only sanitized contract metadata, addresses, and span digests:
```bash
# 1. Inspect gBattleMoves (0x08435298, stride 56) split/category, accuracy, and PP accessors
#    near the verified power (0x08044060..0x08044104) and type (0x0804225C..0x08042300) loaders:
arm-none-eabi-objdump -D -b binary -m arm -M force-thumb --adjust-vma=0x08000000 \
  --start-address=0x08042240 --stop-address=0x08044200 "$ROWE_ROM" \
  > "$OUT_DIR/objdump-battle-moves.txt"

# 2. Inspect gBaseStats (0x08502C54, stride 64) base HP/Atk/Def/Spe/SpA/SpD loaders
#    near the verified type1/type2 (+12/+13) accessor (0x080A192A..0x080A1944):
arm-none-eabi-objdump -D -b binary -m arm -M force-thumb --adjust-vma=0x08000000 \
  --start-address=0x080A1870 --stop-address=0x080A1A80 "$ROWE_ROM" \
  > "$OUT_DIR/objdump-base-stats.txt"

# 3. Inspect gRegionMapEntries (0x08FD278C, stride 8) bounds near 0x0817ABA0..0x0817ABBC:
arm-none-eabi-objdump -D -b binary -m arm -M force-thumb --adjust-vma=0x08000000 \
  --start-address=0x0817AB40 --stop-address=0x0817AC40 "$ROWE_ROM" \
  > "$OUT_DIR/objdump-region-map.txt"
```

---

## 3. Promotion Checklist (Post-Phase 0)

Only promote a fail-closed field after all evidence gates pass and ROM-free fixtures are committed:
1. **`RoweDataPack.kt` move categories & base stats:**
   - Verified `gBattleMoves` category byte/bitfield offset -> replace `MoveCategoryRule.UNVERIFIED`
     with exact verified rule; verify `baseStatsVerified = true` once `+0..+5` stat bytes match
     displayed UI stats for observed species.
2. **`gamedata/gen3/rowe_2_1_9_1.json` & `rowe.json` enemy party:**
   - Only declare `enemy_party_offset` / `enemy_party_count_offset` after resolving the wild-battle
     `gEnemyPartyCount == 0` contradiction and proving teardown clearing + 76-byte enemy decoder.
3. **`gamedata/gen3/rowe_2_1_9_1.json` & `rowe.json` live battle (`battleStateReadVerified`):**
   - Singles promotion (`battleStateReadVerified: true` and read-only `battleUiVerified: true`) requires
     proving `gBattleMons` layout (including `species:11` bitfield and stat stages), `gBattleTypeFlags`,
     `gBattlersCount`, `gBattleOutcome`, `gAbsentBattlerFlags` (non-KO turn), and `gMain.inBattle`
     across 2-boot Singles wild + trainer battles and KO/RUN teardown, backed by ROM-free C replay
     fixtures in `native/tests/test_memory_fixture.c`. **Doubles remain fail-closed at the
     calculator/UI layer** until multi-battler Doubles captures are separately recorded.
4. **Location & PC Box:**
   - Only declare `SaveBlock1` location/badge offsets and `gPokemonStoragePtr` boxed-slot layout
     after two-crossing runtime verification and ROM-free C fixtures.
