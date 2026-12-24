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

## 5. Wave 3 Admitted Move Families (+36 moves: 445 -> 481) & #252 Fixes

Added on `feat/w6-hns-calc-wave3`, verified against pinned `pokehns-expansion` `Release-v2.0.5` (`1f42b74dff0e9fe942419845d040663dd829a973`):

- **Claude Fable `#252` closures:**
  - `weight_scaled_metal_ability_exact` now returns `HnsAbilityRequestRelevance.RELEVANT` (cleared via `HnsAbilityContextPolicy.isExactWeightScaledMetalAbility` in `CalcCapabilityPolicy`), never falsely `PROVEN_IRRELEVANT`.
  - Fixed stale SaveBlock1 base `0x020124A8 -> 0x020124A4` (and ASLR deltas `92, 120`) in `docs/HNS_ISSUE_40_CLOSURE_AUDIT.md`.
  - `DamageCalculator.kt` now emits explicit `hnsMoveFamily` for every post-beta move category, plus `hnsMinimize` and `hnsAutotomizeCount`.
  - Wired `volatileMinimize` ×2 (`GetMinimizeModifier`, `src/battle_util.c:7501,7722`) across the 7 admitted `B_UPDATED_MOVE_FLAGS = GEN_LATEST` `minimizeDoubleDamage` moves (`Stomp` 23, `Body Slam` 34, `Dragon Rush` 407, `Heavy Slam` 484, `Heat Crash` 535, `Steamroller` 537, `Supercell Slam` 844; `Flying Press` 560 and Z-move `Malicious Moonsault` are also flagged in `moves_info.h` and remain unadmitted), failing closed when `defenderMinimize` / `hnsMinimize` is unobserved.
  - Wired compiled-evidence `Volatiles.autotomizeCount` (bit `256`, width `8` via `tools/hns-layout/generate_hns_live_battle_layout.py`) through `pokemon_reader.{h,c}`, `dualdex_jni.c` (`BATTLER_RUNTIME_STATE_TUPLE_LEN = 182`), `HnsBattlerRuntimeState.kt`, `CalcModels.kt`, `CalcRequestBoundary.kt`, and `HnsPostBetaMoveAuthority.kt` so weight-scaled moves fail closed on active or unread live `Autotomize`.
- **Terrain Seeds (`HnsItemContextPolicy.kt`):** `Electric Seed` (451), `Psychic Seed` (452), `Misty Seed` (453), and `Grassy Seed` (454) clear as `PROVEN_IRRELEVANT` (`terrain_seed_no_matching_terrain`) in settled Singles when `gFieldStatuses` proves the seed's matching terrain bit is clear.
- **Wave 3 Singles Move Families (+36 moves -> 481 total admitted):**
  - `FIXED_SINGLE_HIT_POST_DAMAGE_EFFECT` (+13): `Jump Kick` (26), `High Jump Kick` (136), `Supercell Slam` (844) (`Reckless` ×1.2 per `src/battle_util.c:6668`), `Twister` (239), `Uproar` (253), `Sky Uppercut` (327), `Smack Down` (479), `Circle Throw` (509), `Dragon Tail` (525), `Hurricane` (542), `Fell Stinger` (565), `Stone Axe` (758), `Ceaseless Edge` (773).
  - `FIXED_SINGLE_HIT_IGNORE_DEF_STAGES` (+2): `Chip Away` (498), `Darkest Lariat` (626) (ignore defender Defense stages).
  - `FIXED_SINGLE_HIT_TARGET_HP_SCALED` (+2): `Wring Out` (378), `Crush Grip` (462) (`max(1, floor(120 * defenderHp / defenderMaxHp))`).
  - `FIXED_SINGLE_HIT_FACADE` (+1): `Facade` (263) (`×2.0` Q12 BP on Burn/Poison/Paralysis/Frostbite and ignores Burn halving).
  - `FIXED_SINGLE_HIT_SOLAR` (+2): `Solar Beam` (76), `Solar Blade` (632) (damaging-turn preview; `×0.5` Q12 BP in Rain/Sandstorm/Hail/Snow/Fog unless weather is suppressed by Cloud Nine/Air Lock, with Utility Umbrella shielding Rain only).
  - `FIXED_SINGLE_HIT_CHARGE_PREVIEW` (+4): `Razor Wind` (13), `Skull Bash` (130), `Sky Attack` (143, Sheer Force ×1.3), `Meteor Beam` (728, explicit caveat that the charge-turn `+1 Sp. Atk` boost is not applied) (one-strike damaging-turn preview at current stats).
  - `FIXED_SINGLE_HIT_SITUATIONAL` (+7 -> 11): `False Swipe` (206) & `Hold Back` (610) (clamped to `max(0, defenderHp - 1)`), `Fake Out` (252, +3 priority, `makesContact = true`, Sheer Force ×1.3) & `First Impression` (623, +2 priority) with Psychic Terrain & Dazzling/Queenly Majesty/Armor Tail gates, `Revenge` (279), `Avalanche` (419), `Payback` (371) with explicit doubling caveats/toggles.
  - `FIXED_SINGLE_HIT_EXACT_FORMULA` (+5): `Endeavor` (283, `max(0, defenderHp - attackerHp)` after immunities), `Synchronoise` (485, shared-type check), `Stored Power` (500) & `Power Trip` (644) (`20 + 20 * sum(posAtkStages[1..7])`), `Freeze-Dry` (573, `2.0x` vs Water).

## 6. Wave 4 Admitted Moves (+23 moves: 481 -> 504) & Wave 5 Extensions

Verified against pinned `pokehns-expansion` `Release-v2.0.5` (`1f42b74dff0e9fe942419845d040663dd829a973`). Every move below is Singles-only, needs a neutral defender semi-invulnerable state and no Substitute, and refuses when any operand it reads is unobserved.

- **Item-dependent moves (+4, `HnsItemDependentMoveAuthority`).** The static C3 audit still marks all eight item-dependent moves as blocking. One request clears only when the battle-effective item (`gBattleMons[].item`, never party storage or manual input) resolves in the pinned tables that `tools/hns-calc-census/generate_hns_item_move_operands.py` generates for both Kotlin and QuickJS.
  - `Knock Off` (282): `x1.5` base-power modifier when `CanBattlerGetOrLoseItem` holds. Mail, Z-Crystals, the Enigma Berry, form-changing items on their own species, Booster Energy with a Paradox species and Ogerpon's masks give no boost. Sticky Hold is not read by this check.
  - `Acrobatics` (512): 110 BP with no item or a matching Gem (`gemBoost`), otherwise 55.
  - `Natural Gift` (363) and `Fling` (374): pinned berry type and power, and pinned Fling power. Both refuse with no usable item, and under Klutz, Embargo or Magic Room.
  - `Poltergeist`, `Judgment`, `Techno Blast` and `Multi-Attack` stay refused.
  - QuickJS re-derives the item itself from the raw ID (domain `0..900`), `Klutz`, `Embargo`, `Magic Room` and Neutralizing Gas, and rejects a request whose declared suppression, Gem type or Gem power disagrees with the pinned table.
- **`FIXED_SINGLE_HIT_ALWAYS_CRIT` (+4):** `Storm Throw` (480), `Frost Breath` (524), `Wicked Blow` (745), `Flower Trick` (798). The boundary sets the crit; only an effective Battle Armor or Shell Armor blocks it, and QuickJS rejects a request whose crit flag disagrees. Both armors are `breakable`, so Mold Breaker, Teravolt and Turboblaze restore the crit unless the defender's active Ability Shield keeps the armor.
- **`FIXED_SINGLE_HIT_LIVE_CONDITION` (+12):** `Dream Eater` (138), `Snore` (173), `Return` (216), `Frustration` (218), `Hidden Power` (237), `Weather Ball` (311), `Trump Card` (376), `Punishment` (386), `Sky Drop` (507), `Burn Up` (645), `Raging Bull` (801), `Double Shock` (818). Return, Frustration and Trump Card read friendship and PP only from the slot-matched `gBattleMons` attacker (`friendship`, `moves`, `pp`; Trump Card PP `0..8`), never from a party record or a caller, and refuse without them or while the user is transformed. **The native runtime tuple does not carry those three fields yet, so these three moves refuse in the app** until the reader is extended. Hidden Power still needs the player's IVs. `Weather Ball` follows observed rain and sun; sandstorm and hail refuse at the existing live-weather gate, as for every move. `Burn Up` does not make contact.
- **`FIXED_SINGLE_HIT_SITUATIONAL` (+3):** `Future Sight` (248), `Focus Punch` (264), `Doom Desire` (353), each with a `damageScope` caveat. `@smogon/calc` forces the two delayed moves to the typeless `???` type in Gen <= 4 regardless of overrides; `entry.js` restores the pinned type for H&S so STAB, effectiveness and immunities apply.
- **Caveated survival mechanics:** when a move reads the opponent's item or ability (`Knock Off`, the always-crit moves), a caveated identity such as a full-HP `Focus Sash` or `Sturdy` stays in the request with its caveat instead of being neutralized. A caveated identity that would also change the engine's hit refuses.
- **Doubles:** the fixed-damage family and the selected-target members of `FIXED_SINGLE_HIT_POST_DAMAGE_EFFECT` now also run in Doubles, only with the complete bound four-battler packet and `targetCount == 1`. QuickJS validates the whole `hnsDoubles` packet before any early return, and rejects one attached to a Singles request. `Twister` (spread) and `Uproar` (random target) stay Singles-only, as does every other post-beta family.
- **Abilities:** `Surge Surfer` (207) follows the other speed abilities: irrelevant to a hit unless the attacker has Analytic. Analytic never boosts `EFFECT_FUTURE_SIGHT`, so `Future Sight` and `Doom Desire` do not depend on turn order. The remaining Life Orb, Gem, Scrappy, Sturdy, Swarm, Technician and Sheer Force census blockers were side effects of an unmodelled move and clear with it.
- **Still refused:** `Retaliate` (514), `Stomping Tantrum` (661), `Lash Out` (736) and `Temper Flare` (843), because the runtime reader does not observe `retaliateTimer`, `stompingTantrumTimer` or `lashOutAffected`. Truant's loafing state and Analytic's action order are also unobserved.

**Census effect:** lead matchups displayable 980/1302 (75.3%) → 1024/1302
(78.6%); Singles 974/1284 → 1016/1284, Doubles 6/18 → 8/18. Refused requests
1052 → 830, with no previously displayed request becoming refused. Lead requests
displaying a number 8092/8450 → 8152/8450. Admitted moves 481 → 504.

**Evidence:** `HnsPostBetaWave4Test` (boundary -> serializer -> shipped bundle, against an independent roll oracle), `BattleHnsWave4PresentationTest` (Battle-tab operand wiring), and the `w4_*` cases in `native/tests/test_js_calc.c`.

## 7. Verification & Integration Note

- **Differential oracle evidence:** `tools/hns-damage-oracle/post-beta-evidence.json`, `post_beta_evidence.py`, and `test_post_beta_evidence.py` verify 103 positive vectors and 25 fail-closed negative vectors directly against the shipped `app/src/main/assets/calc_bundle.js` (including exact parity between `hns_species_weights.json` and `Hns205SpeciesWeights.kt`).
- **Historical Slice 15–17 census scripts:** `report_semi_invulnerable_coverage.py`, `report_belch_coverage.py`, and `report_rapid_spin_coverage.py` pin their Slice 17 endpoint to immutable commit `1af2f6c4460f623ac8668955af41e476146d8465` (matching Slices 12–14), preventing historical reports from failing once the live census advances.
- **Integrator action required:** Because worker agents may not invoke `./gradlew`, `integrator` should regenerate the committed census artifacts (`tools/hns-calc-census/census.json.gz` and `docs/HNS_CALC_CENSUS.md`) via `DUALDEX_CENSUS_GENERATE=true ./ci.sh test` (or `./gradlew testDebugUnitTest -Pdualdex.census.generate=true --tests com.dualdex.calculator.census.HnsCalcCensusArtifactTest`) during serialized integration, then run `./ci.sh all`.
