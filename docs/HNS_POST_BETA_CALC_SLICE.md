# H&S 2.0.5 Post-Beta Calculator Expansion

**Status:** Implemented on `feat/hns-calc-post-beta` after project-owner approval lifting the pre-beta calculator feature freeze (`docs/CALCULATOR_BETA_FREEZE.md`, updated on `feat/compat-wave-foundation`).
**Pinned source:** `PokemonHnS-Development/pokehns-expansion`, `Release-v2.0.5`, commit `1f42b74dff0e9fe942419845d040663dd829a973`.
**Baseline preserved:** All 422 frozen pre-beta H&S moves keep their exact categories and bit-for-bit QuickJS golden outputs; all Vanilla Gen III goldens and the immutable 2,523-scenario `tools/hns-damage-oracle/corpus.json` remain untouched.

## 1. Newly Admitted Move Families (+14 moves: 422 -> 436)

All 14 moves are Singles-only (`observedBattlersCount == 2`), require neutral defender semi-invulnerable state (`0`) and no Substitute, and fail closed in both Kotlin policy (`HnsPostBetaMoveAuthority` / `HnsGroupCPolicy` / `HnsDoublesAuthority`) and QuickJS (`tools/calc-bundler/entry.js`) when any required live operand is absent or forged.

| Category | Moves (Pinned IDs) | Mechanics & Fail-Closed Contract |
|---|---|---|
| `FIXED_SINGLE_HIT_FIXED_DAMAGE` | `Sonic Boom` (49), `Seismic Toss` (69), `Dragon Rage` (82), `Night Shade` (101), `Super Fang` (162) | Group C type/ability immunities run first (Ghost immune to Seismic Toss/Sonic Boom/Super Fang unless Scrappy/Mind's Eye/Ring Target; Normal immune to Night Shade unless Ring Target; Fairy immune to Dragon Rage unless Ring Target; Wonder Guard blocks non-super-effective types). Non-immune damage bypasses stats, STAB, crits, and random variance: 20 HP (`Sonic Boom`), 40 HP (`Dragon Rage`), attacker level 1..100 (`Seismic Toss` / `Night Shade`), `max(1, floor(defenderHp / 2))` (`Super Fang`, fails closed if live defender HP is unobserved). |
| `FIXED_SINGLE_HIT_HP_SCALED` | `Flail` (175), `Reversal` (179), `Eruption` (284), `Water Spout` (323) | Requires authoritative live attacker HP/maxHP (`1 <= hp <= maxHp <= 65535`); fails closed if unobserved. `Flail`/`Reversal` use pinned `hpFraction = floor(48 * hp / maxHp)` (`<=1: 200, <=4: 150, <=9: 100, <=16: 80, <=32: 40, else: 20`). `Eruption`/`Water Spout` use `max(1, floor(150 * hp / maxHp))`. Dynamic BP feeds `CalcMoveBasePowerAfterModifiers` (including Technician `<= 60`). |
| `FIXED_SINGLE_HIT_SITUATIONAL` | `Pursuit` (228), `Assurance` (372), `Last Resort` (387), `Sucker Punch` (389) | Emits explicit `damageScope` caveats for unforecasted turn conditions. `Pursuit` (40 BP base; optional `hnsPursuitSwitching = true` -> 80 BP before Technician). `Assurance` (60 BP base; optional `hnsAssuranceTargetDamaged = true` -> 120 BP before Technician). `Last Resort` (140 BP). `Sucker Punch` (70 BP, priority +1; Psychic Terrain grounded-target refusal + Dazzling/Queenly Majesty/Armor Tail immunity). |
| `FIXED_SINGLE_HIT_MORTAL_SPIN` | `Mortal Spin` (794) | Same `EFFECT_RAPID_SPIN` selected-hit family as `Rapid Spin` (229), kept in its own category so ID 229's frozen category is unchanged. Poison Physical 30 BP, `makesContact = true`, `sheerForceAffected = true` (x1.3 Sheer Force, x1.5 Technician). Post-hit poison and hazard cleanup happen after damage. |

## 2. Explicitly Deferred Incoming-Damage Moves

`Counter` (68), `Mirror Coat` (243), and `Metal Burst` (368) remain explicitly refused (`HnsMoveMechanicsCategory.UNSUPPORTED_STATE_DEPENDENT`, `HnsMoveMechanicsRegistry.deferredIncomingDamageMoveIds`). Their `pokehns-expansion` damage formulas (`2 * physicalDmg`, `2 * specialDmg`, `floor(1.5 * lastDmg)`) depend on incoming damage taken earlier in the current turn (`gProtectStructs[battler]`), which is absent at the pre-action battle menu.

## 3. Newly Handled High-Impact Census Abilities (+6 abilities)

| Ability (ID) | Policy Clearance (`HnsAbilityContextPolicy`) | QuickJS Engine Support (`entry.js`) |
|---|---|---|
| `Heavy Metal` (134), `Light Metal` (135) | `PROVEN_IRRELEVANT` on both sides for all admitted non-weight selected-strike moves (`weight_ability_non_weight_move`). | N/A (weight not read by admitted moves). |
| `Scrappy` (113), `Mind's Eye` (300) | `PROVEN_IRRELEVANT` on defender side and on non-Ghost or non-Normal/Fighting attacker contexts. | Bypasses Ghost type immunity (`0 -> 1.0`) for Normal/Fighting moves (including fixed-damage Seismic Toss / Sonic Boom / Super Fang). |
| `Infiltrator` (151) | `PROVEN_IRRELEVANT` on defender side and on attacker side when no defender side statuses or Substitute are active. | Bypasses defender Reflect / Light Screen when attacker has Infiltrator. |
| `Unaware` (109) | `PROVEN_IRRELEVANT` on attacker side when relevant defender defense stage is 0, and on defender side when relevant attacker offense stage is 0. | Zeroes opposing stat stage (`defStage = 0` for attacker Unaware; `atkStage = 0` for defender Unaware unless Mold Breaker-suppressed without Ability Shield). |

## 4. Wave 2 Admitted Move Families (+9 moves: 436 -> 445)

Added on `feat/w5-hns-sb1-fix-and-calc-wave2`, verified against pinned `pokehns-expansion` `Release-v2.0.5` (`1f42b74dff0e9fe942419845d040663dd829a973`). All 9 moves are Singles-only (`observedBattlersCount == 2`), require neutral defender semi-invulnerable state (`0`) and no Substitute, and fail closed when any required live operand is absent or forged.

| Category | Moves (Pinned IDs) | Mechanics & Fail-Closed Contract |
|---|---|---|
| `FIXED_SINGLE_HIT_WEIGHT_SCALED` | `Low Kick` (67), `Grass Knot` (447), `Heavy Slam` (484), `Heat Crash` (535) | Pinned 1,426-entry species weight table (`tools/calc-bundler/hns_species_weights.json`, synchronized to `Hns205SpeciesWeights.kt` in hectograms). Implements `GetBattlerWeight` (`src/battle_util.c:6053-6086`): `Heavy Metal` (`* 2`) and `Light Metal` (`floor(/ 2)`) including `Mold Breaker` / `Ability Shield` suppression, then `Float Stone` (`floor(/ 2)`), floor `1`. `Low Kick` / `Grass Knot` use `sWeightToDamageTable` (`<100:20, <250:40, <500:60, <1000:80, <2000:100, >=2000:120`); `Heavy Slam` / `Heat Crash` use `sHeatCrashPowerTable[min(5, floor(atkW / defW))]` (`[40, 40, 60, 80, 100, 120]`). Dynamic BP feeds `Technician` (`<= 60`). Fails closed on missing/zero species weight, `Float Stone` with `UNKNOWN` hold-effect state, or active `hnsAutotomizeCount != 0`; emits explicit `damageScope` caveat noting unmodelled `Autotomize` (and `Minimize` for `Heavy Slam`/`Heat Crash`). `Heavy Metal` (134) and `Light Metal` (135) are now modelled on active weight-scaled moves (`weight_scaled_metal_ability_exact`) while staying `PROVEN_IRRELEVANT` on non-weight moves and on the attacker side of `Low Kick`/`Grass Knot`. |
| `FIXED_SINGLE_HIT_PSYSHOCK` | `Psyshock` (473, 80 BP), `Psystrike` (540, 100 BP), `Secret Sword` (548, 85 BP, `slicingMove`) | Special moves targeting defender's physical Defense (`src/battle_util.c:7224-7256`: `usesDefStat = !wonderRoom`, `defStage = STAT_DEF`, raw `spDef` under Wonder Room). `Light Screen` (not `Reflect`) reduces damage (`IsBattleMoveSpecial`), `Fur Coat` / `Marvel Scale` / `Grass Pelt` / `Flower Gift` / `Assault Vest` / Ruin follow `usesDefStat`, `Unaware` attacker reads defender `STAT_DEF` stage, and `Secret Sword` retains pinned `slicingMove` (`Sharpness` x1.5). |
| `FIXED_SINGLE_HIT_CROSS_STAT_ATTACK` | `Foul Play` (492, 95 BP), `Body Press` (704, 80 BP) | Implements `CalcAttackStat` (`src/battle_util.c:6926-6950`): `Foul Play` uses defender's raw `Attack` and `STAT_ATK` stage (defender `Unaware` ignores it; attacker Burn/abilities/items still apply). `Body Press` (pinned H&S ID `704`, not `776`) uses attacker's raw `Defense` and `STAT_DEF` stage (or `STAT_SPDEF` stage when Wonder Room is active; defender `Unaware` ignores it). |

## 5. Verification & Integration Note

- **Differential oracle evidence:** `tools/hns-damage-oracle/post-beta-evidence.json`, `post_beta_evidence.py`, and `test_post_beta_evidence.py` verify 63 positive vectors and 13 fail-closed negative vectors directly against the shipped `app/src/main/assets/calc_bundle.js` (including exact parity between `hns_species_weights.json` and `Hns205SpeciesWeights.kt`).
- **Historical Slice 15–17 census scripts:** `report_semi_invulnerable_coverage.py`, `report_belch_coverage.py`, and `report_rapid_spin_coverage.py` pin their Slice 17 endpoint to immutable commit `1af2f6c4460f623ac8668955af41e476146d8465` (matching Slices 12–14), preventing historical reports from failing once the live census advances.
- **Integrator action required:** Because worker agents may not invoke `./gradlew`, `integrator` should regenerate the committed census artifacts (`tools/hns-calc-census/census.json.gz` and `docs/HNS_CALC_CENSUS.md`) via `DUALDEX_CENSUS_GENERATE=true ./ci.sh test` (or `./gradlew testDebugUnitTest -Pdualdex.census.generate=true --tests com.dualdex.calculator.census.HnsCalcCensusArtifactTest`) during serialized integration, then run `./ci.sh all`.
