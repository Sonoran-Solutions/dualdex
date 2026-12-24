# H&S 2.0.5 Post-Beta Calculator Expansion

**Status:** Implemented on `feat/hns-calc-post-beta` after project-owner approval lifting the pre-beta calculator feature freeze (`docs/CALCULATOR_BETA_FREEZE.md`, updated on `feat/compat-wave-foundation`).
**Pinned source:** `PokemonHnS-Development/pokehns-expansion`, `Release-v2.0.5`, commit `1f42b74dff0e9fe942419845d040663dd829a973`.
**Baseline preserved:** All 422 frozen pre-beta H&S moves keep their exact categories and bit-for-bit QuickJS golden outputs; all Vanilla Gen III goldens and the immutable 2,523-scenario `tools/hns-damage-oracle/corpus.json` remain untouched.

## 1. Newly Admitted Move Families (+14 moves: 422 -> 436)

All 14 moves run in Singles (`observedBattlersCount == 2`). The five `FIXED_SINGLE_HIT_FIXED_DAMAGE` moves also run against a selected target in Doubles (see section 6); the other nine are Singles-only. All 14 require neutral defender semi-invulnerable state (`0`) and no Substitute, and fail closed in both Kotlin policy (`HnsPostBetaMoveAuthority` / `HnsGroupCPolicy` / `HnsDoublesAuthority`) and QuickJS (`tools/calc-bundler/entry.js`) when any required live operand is absent or forged.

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

## 6. Wave 4 Admitted Moves (+23 moves: 481 -> 504) & Doubles Extension

Verified against pinned `pokehns-expansion` `Release-v2.0.5` (`1f42b74dff0e9fe942419845d040663dd829a973`). Every move admitted below is Singles-only; the Doubles extension listed here covers selected-target moves from earlier waves. Every move needs a neutral defender semi-invulnerable state and no Substitute, and refuses when any operand it reads is unobserved.

- **Item-dependent moves (+4, `HnsItemDependentMoveAuthority`).** The static C3 audit still marks all eight item-dependent moves as blocking. One request clears only when the battle-effective item (`gBattleMons[].item`, never party storage or manual input) resolves in the pinned tables that `tools/hns-calc-census/generate_hns_item_move_operands.py` generates for both Kotlin and QuickJS.
  - `Knock Off` (282): `x1.5` base-power modifier when `CanBattlerGetOrLoseItem` holds. Mail, Z-Crystals, the Enigma Berry, form-changing items on their own species, Booster Energy with a Paradox species and Ogerpon's masks give no boost. Sticky Hold is not read by this check.
  - `Acrobatics` (512): 110 BP with no item or a matching Gem (`gemBoost`), otherwise 55.
  - `Natural Gift` (363) and `Fling` (374): pinned berry type and power, and pinned Fling power. Both refuse with no usable item, and under Klutz, Embargo or Magic Room.
  - `Poltergeist`, `Judgment`, `Techno Blast` and `Multi-Attack` stayed refused until Wave 6, which also turned the two failure cases above into exact zeros (section 8).
  - QuickJS re-derives the item itself from the raw ID (domain `0..900`), `Klutz`, `Embargo`, `Magic Room` and Neutralizing Gas, and rejects a request whose declared suppression, Gem type or Gem power disagrees with the pinned table. For every Wave 4 move it also requires an integer move ID that matches the move name, ability names that match their numeric IDs, and an Ability Shield flag that the held item, Magic Room and Embargo support.
- **`FIXED_SINGLE_HIT_ALWAYS_CRIT` (+4):** `Storm Throw` (480), `Frost Breath` (524), `Wicked Blow` (745), `Flower Trick` (798). The boundary sets the crit; only an effective Battle Armor or Shell Armor blocks it, and QuickJS rejects a request whose crit flag disagrees. Both armors are `breakable`, so Mold Breaker, Teravolt and Turboblaze restore the crit unless the defender's active Ability Shield keeps the armor.
- **`FIXED_SINGLE_HIT_LIVE_CONDITION` (+12):** `Dream Eater` (138), `Snore` (173), `Return` (216), `Frustration` (218), `Hidden Power` (237), `Weather Ball` (311), `Trump Card` (376), `Punishment` (386), `Sky Drop` (507), `Burn Up` (645), `Raging Bull` (801), `Double Shock` (818). Return, Frustration and Trump Card read friendship and PP only from the slot-matched `gBattleMons` attacker (`friendship`, `moves`, `pp`; Trump Card PP `1..8`), never from a party record or a caller, and refuse without them or while the user is transformed. When Wave 4 shipped the native tuple did not carry those fields, so the three moves refused in the app; Wave 6 (section 8) added them. Hidden Power reads IVs only from the parsed party record whose slot and personality match the observed battler, never from a caller-assembled request, and refuses without that match. `Weather Ball` follows observed rain and sun; sandstorm and hail refuse at the existing live-weather gate, as for every move. `Burn Up` does not make contact.
- **`FIXED_SINGLE_HIT_SITUATIONAL` (+3):** `Future Sight` (248), `Focus Punch` (264), `Doom Desire` (353), each with a `damageScope` caveat. `@smogon/calc` forces the two delayed moves to the typeless `???` type in Gen <= 4 regardless of overrides; `entry.js` restores the pinned type for H&S so STAB, effectiveness and immunities apply.
- **Caveated survival mechanics:** when a move reads the opponent's item or ability (`Knock Off`, the always-crit moves), a caveated identity such as a full-HP `Focus Sash` or `Sturdy` stays in the request with its caveat instead of being neutralized. A caveated identity that would also change the engine's hit refuses.
- **Doubles:** the fixed-damage family and the selected-target members of `FIXED_SINGLE_HIT_POST_DAMAGE_EFFECT` admitted before Wave 6 now also run in Doubles, only with the complete bound four-battler packet and `targetCount == 1`. QuickJS validates the whole `hnsDoubles` packet before any early return, and rejects one attached to a Singles request. Partner species must be below 1573, and `fieldAbilities` must be exactly the effective abilities of the living battlers. An ordinary move may instead carry the abridged list the frozen oracle corpus uses, which holds only Cloud Nine, Air Lock and the aura abilities. `Twister` (spread) and `Uproar` (random target) stay Singles-only, as does every other post-beta family.
- **Abilities:** `Surge Surfer` (207) follows the other speed abilities: irrelevant to a hit unless the attacker has Analytic. Analytic never boosts `EFFECT_FUTURE_SIGHT`, so `Future Sight` and `Doom Desire` do not depend on turn order. The remaining Life Orb, Gem, Scrappy, Sturdy, Swarm, Technician and Sheer Force census blockers were side effects of an unmodelled move and clear with it.
- **Still refused after Wave 4 (admitted in Wave 6, section 8):** `Retaliate` (514), `Stomping Tantrum` (661), `Lash Out` (736) and `Temper Flare` (843), because the runtime reader does not observe `retaliateTimer`, `stompingTantrumTimer` or `lashOutAffected`. Truant's loafing state and Analytic's action order are also unobserved.

**Census effect:** lead matchups displayable 980/1302 (75.3%) → 1024/1302
(78.6%); Singles 974/1284 → 1016/1284, Doubles 6/18 → 8/18. Refused requests
1052 → 830, with no previously displayed request becoming refused. Lead requests
displaying a number 8092/8450 → 8152/8450. Admitted moves 481 → 504.

**Evidence:** `HnsPostBetaWave4Test` (boundary -> serializer -> shipped bundle, against an independent roll oracle), `BattleHnsWave4PresentationTest` (Battle-tab operand wiring), and the `w4_*` cases in `native/tests/test_js_calc.c`.

## 7. Wave 5: attacker-role strike stability, one-hit KO moves and Psywave (+5 moves: 504 -> 509)

Verified against the same pinned source. Three things changed what production admits; one thing changed what the census measures.

- **One-hit KO moves (+4, `FIXED_SINGLE_HIT_FIXED_DAMAGE`):** `Guillotine` (12), `Horn Drill` (32), `Fissure` (90), `Sheer Cold` (329). A landed hit removes the target's current HP (`DoFixedDamageMoveCalc`). It shows an exact zero for a higher-level target and for an effective Sturdy at any HP (`DoesOHKOMoveMissTarget`, `src/battle_util.c:10583`), and for type immunity, including Ice targets of Sheer Cold. Mold Breaker removes Sturdy unless an active Ability Shield keeps it. The level and Sturdy checks are separate from type effectiveness: an Iron Ball lets Fissure hit a Flying target but cannot undo either one. The `damageScope` caveat is conditional on the hit succeeding and on no survival effect (Focus Sash, Focus Band). It says accuracy is excluded, except when No Guard on either side skips that check. Unread target HP, level or either ability refuses.
- **Psywave (+1, 149):** `max(1, level * (50..150) / 100)`. The result carries all 101 rolls, not 16. They are not 101 distinct or equally likely damage values: at level 50 they give 51 values, and `Random() % 101` has a small modulo bias. The app keeps all of them and the Calc screen shows the interval, the real count and every 10th roll. An immune target keeps the count, shown as `Damage Rolls (101): 0 (immune)`.
- **Shared operands:** a battler level that is absent or outside 1..100 is refused by the main engine bundle for every move, not only these; it used to become 50. Fixed-damage percentages use only the observed maximum HP (`maxHpAtHit`), never the one rebuilt from assumed IVs and EVs. When it was not read, moves that do not need it (Psywave, Seismic Toss, Night Shade, Dragon Rage, Sonic Boom) still show their exact damage, but no percentage and no maximum HP.
- **Multi-strike moves, attacker ability:** `hns_repeated_strike_contract.json` lists abilities that are inert between strikes on either side. `Hns205StrikeRoleStability` adds 28 that are inert only for the *attacker* (Sturdy, Intimidate, Chlorophyll, Swift Swim, Poison Point, ...). `generate_hns_strike_role_stability.py` derives this from the 25 move-end states that run between two strikes. It refuses to emit an ability that any handler in that window names; the one reviewed exception is Vital Spirit, which only cures sleep. The attacker dispatch itself names Poison Touch, Toxic Chain, Stench and Poison Puppeteer, which stay refused. The same abilities on the *defender* are still judged by the original list.
- **Multi-strike contact moves, uncommitted foe selection:** `gChosenMoveByBattler == MOVE_NONE` used to refuse, because the foe might be charging Beak Blast. It now clears only when the foe's own party record rules that out: the record matches the observed slot and personality, the foe is not transformed, all four IDs are in domain, at least one is real, and none is Beak Blast (653), Mimic (102), Sketch (166) or Mirror Move (119). Mirror Move matters because it can call a Mimic that failed earlier and so overwrite its own battle slot while the party record still lists Mirror Move. The generator pins every writer of `gChosenMoveByBattler`, of a battle move slot and of `gCalledMove`, then derives which move-calling moves can reach Mimic or Sketch, directly or through each other. Metronome, Copycat, Assist and Sleep Talk are stopped by their ban flags, Me First refuses status moves, Nature Power uses a fixed table, and Snatch, Magic Coat, Dancer and Instruct cannot run any of the three. The record is the one Battle and Switch Advisor already pass for the foe; no new RAM field is read. This refines, and does not contradict, the `MOVE_NONE` rationale in slices 12 and 13. An observed selection, active protection and unread state behave as before.
- **Census baseline:** the neutral baseline now states that the contact-reaction words are observed (no selection, no protection) and gives each defender its own four-move party record. Before this the census could not express the state the reader delivers, so contact multi-strikes were refused for lack of input. Part of the coverage gain therefore comes from this and not from new formulas.

**Engine agreement fix.** `Fake Out` and `Razor Wind` were admitted by the policy but refused by the shipped engine: 22 census requests counted as displayable while the app showed an error. The engine compared a flag that the generated table reports as *unknown* (a config expression) with a resolved value. It now accepts that exact shape, still refuses Razor Wind into Wind Rider, and treats Fake Out as contact on both sides. `HnsCalcCensusTest` now runs **every** displayable census request through the shipped bundle, and `HnsPostBetaWave5Test` does the same for every admitted move, so this class of mismatch fails CI.

### Blocker audit

Each remaining attacker-side ability and item blocker named for this wave was traced to the requests that carry it.

| Blocker | Finding |
|---|---|
| Sturdy, Liquid Ooze, Scrappy, Swarm, Technician, Sheer Force, Aftermath, Quick Draw, Surge Surfer | Not independent: they appear only beside a move that is itself unmodelled, or on a multi-strike transition. They clear with the move. |
| Life Orb, Charcoal, Draco Plate, Expert Belt, Hard Stone, Miracle Seed, Electric Seed, Quick Claw | Same: only beside an unmodelled move. |
| Lagging Tail | Blocks only together with Analytic, which needs the action order it changes (4 requests). |
| Scope Lens | Clears on single-hit moves. On multi-strikes it is outside the reviewed stable hold-effect list, so 6 requests (Dual Chop, Double Kick) stay refused. Left fail-closed; reviewed and accepted in Wave 6 (section 8). |
| Truant | Genuine: the loafing counter is not read. |
| Analytic | Genuine: action order is unknown while the menu is open. |

**Still refused after Wave 5 (section 8 lists what Wave 6 changed):** `Belch` (berry state unread); `Natural Gift` and `Fling` without a usable item; `Magnitude`, `Spit Up`, `Rage Fist`, `Retaliate`, `Beat Up`, `Triple Kick`, `Fury Cutter`, `Stomping Tantrum`, `Lash Out`, `Present`; `Counter`, `Mirror Coat`, `Metal Burst`, `Bide`; `Return`, `Frustration`, `Trump Card` (fields unread in production); `Hidden Power` in the census (the baseline has no attacker IVs); and every Doubles multi-strike. Multi-strikes also stay refused with a hold effect outside the stable list, such as Scope Lens, King's Rock or Leftovers.

**Census effect:** lead matchups displayable 1024/1302 (78.6%) → **1202/1302 (92.3%)**; Singles 1016/1284 → 1194/1284, Doubles 8/18 unchanged. Refused requests 830 → 390: 358 newly displayed are multi-strike requests, 82 are one-hit KO or Psywave. No previously displayed request changed tier. Lead requests displaying a number 8152/8450 → 8344/8450. These figures describe the neutral baseline, not every state a real battle can reach. Barring Mirror Move changes none of them: census foes that know it are only attacked by the two reference leads, which have no multi-strike move. It does refuse such matchups in play.

**Evidence:** `tools/hns-damage-oracle/fixed_damage_evidence.py` compiles `DoFixedDamageMoveCalc` and `DoesOHKOMoveMissTarget` verbatim from the pinned source and compares their output with the shipped bundle: 584 cases, including Psywave at every level 1..100 with all 101 rolls and Fissure into an Iron Ball Flying target, plus 16 malformed requests that must refuse. Type effectiveness is outside those two functions, so the four immunity cases there assert the expected zero directly. Further coverage: `HnsPostBetaWave5Test`, the `w5_*` cases in `native/tests/test_js_calc.c`, and `test_generate_hns_strike_role_stability.py`.

## 8. Wave 6: live move-power operands, random power, growing strikes and between-strike hold effects (+18 moves: 509 -> 527)

Verified against pinned `pokehns-expansion` `Release-v2.0.5` (`1f42b74dff0e9fe942419845d040663dd829a973`). All 18 moves are Singles-only and refuse when an operand they read is unobserved.

### Admitted moves

| Family | Moves | Rule and pinned source |
|---|---|---|
| `FIXED_SINGLE_HIT_LIVE_CONDITION` (+7) | `Fury Cutter` (210) | `min(160, 40 << furyCutterCounter)`; `src/battle_util.c:6257` |
| | `Spit Up` (255) | `100 * stockpileCounter`; fails at 0, shown as an exact zero; `src/battle_util.c:6380`, `src/battle_move_resolution.c:1225` |
| | `Echoed Voice` (497) | `min(200, 40 + 40 * echoedVoiceCounter)`; the counter is battle-wide, so it refuses unless both battlers' reads are present and equal; `src/battle_util.c:6475` |
| | `Rage Fist` (815) | `min(350, 50 + 50 * timesGotHit)`, with a caveat that another hit before it moves adds 50, or, from 6 hits on, that it is already at the 350 BP cap; `src/battle_util.c:6546` |
| | `Retaliate` (514) | x2.0 base-power modifier while the user's own `retaliateTimer == 1`; `src/battle_util.c:6598` |
| | `Stomping Tantrum` (661), `Temper Flare` (843) | x2.0 base-power modifier while `stompingTantrumTimer == 1`; `src/battle_util.c:6610` |
| `FIXED_SINGLE_HIT_RANDOM_POWER` (+2, new) | `Magnitude` (222) | 10/30/50/70/90/110/150 at 5/10/20/30/20/10/5%; Grassy Terrain halves it; `src/battle_move_resolution.c:4281`, `src/battle_util.c:6614` |
| | `Present` (217) | 40/80/120 at 102/76/26 of 256; the other 52 heal the target and are left out of the rolls, as the caveat says; `src/battle_move_resolution.c:1239` |
| `ESCALATING_THREE_HIT` (+2, new) | `Triple Kick` (167), `Triple Axel` (741) | strikes at 1x, 2x and 3x the source power (10 and 20); `src/battle_util.c:6377` |
| `FIXED_SINGLE_HIT_POST_DAMAGE_EFFECT` (+2) | `Thief` (168), `Chloroblast` (763) | ordinary 60 and 150 BP hits; the item theft and the self-damage come after the damage. Singles-only: Kotlin and QuickJS both leave these two out of this family's Doubles extension (section 6); `src/battle_move_resolution.c:3077`, `:2975` |
| `FIXED_SINGLE_HIT_SITUATIONAL` (+1) | `Lash Out` (736) | undoubled 75 BP with a caveat: `lashOutAffected` is cleared before every menu; `src/battle_util.c:6505`, `src/battle_main.c:5336` |
| Item-dependent (+4, `HnsItemDependentMoveAuthority`) | `Poltergeist` (737) | 110 BP; exact zero into an empty item slot. It reads the raw item, so Embargo and Klutz do not matter; `src/battle_move_resolution.c:1301` |
| | `Judgment` (449), `Techno Blast` (546), `Multi-Attack` (672) | Normal, or the type of an effective Plate, Drive or Memory; `src/battle_main.c:6284` |

- **Operand checks:** QuickJS checks these before any strike count, immunity or other zero can answer. The Plate type must be a string naming the pinned type in any letter case, and the boost must be the pinned number. A field word must use only the twelve pinned bits and at most one terrain, and `Magnitude` and the item-dependent moves need it read. A missing or altered value refuses.
- **Random power** shows every tier's 16 rolls repeated by its weight, so the list is the exact distribution of the damaging results, not a sample. `movePower` reports only the likeliest tier.
- **Growing strikes** list each strike's own rolls. Every strike rolls accuracy again (`src/battle_script_commands.c:1094`), so the totals cover 1, 2 or 3 strikes only when a strike can miss. `CalcAuthorizedExecution` recomputes the totals from the strikes and hides an answer that does not add up.
  - *Always 3 strikes:* Skill Link, Loaded Dice, No Guard, Lock-On or Mind Reader on this target, Telekinesis on the target (`src/battle_util.c:10384`), or a total accuracy of at least 100. The total is computed from both moves' 90% in the pinned integer order (`src/battle_util.c:10475`): accuracy and evasion stages, Foresight, Miracle Eye, Keen Eye, Hustle, Wide Lens, Zoom Lens, a used Micle Berry and Gravity. Gravity at neutral stages gives 150, so it shows 3 strikes.
  - *Refused, even when no strike could miss:* any of those operands unread, and fog. The stages also scale the damage. An active Glaive Rush on the target also refuses: it guarantees the hit but doubles its damage (`src/battle_util.c:7481`), which is not modelled for any move.
  - *Also refused, except under Skill Link or Loaded Dice:* an ability or evasion item whose accuracy effect is not modelled, and Zoom Lens when turn order decides whether a strike can miss. No Guard on the target, Compound Eyes and Victory Star also refuse, because the multi-strike ability check does not accept them.
  - Kotlin and QuickJS each work this out, and QuickJS rejects a request that claims other counts.
- **Timers:** both timers are lowered at the end of the turn (`src/battle_main.c:4214`), so 1 is the only doubling value at a menu. An observed 2 refuses.
- **Moves that fail:** `Natural Gift` and `Fling` with no item, or under Klutz, Embargo or Magic Room, now show an exact zero and the reason (`src/battle_move_resolution.c:1232`, `src/battle_util.c:9268`). They used to refuse. A suppressed `Natural Gift` still reports its berry's type, because the type comes from the raw item (`src/battle_main.c:6327`). An unread item, or an item outside the pinned tables such as a non-berry for Natural Gift, still refuses. The move tile reads `No damage` instead of `Damage n/a` for a calculated zero.

### Hold effects between strikes

`Hns205StrikeHoldEffectStability` adds hold effects that cannot act between two strikes: 58 for the attacker and 48 for the target, on top of the 17 already accepted on both sides. This resolves the Scope Lens and Leftovers refusals left open by Wave 5.

`generate_hns_strike_hold_effect_stability.py` proves each one from the pinned source. Between strikes an item can act only through `ItemBattleEffects`, which returns when the effect's timing flag in `gHoldEffectsInfo` is clear. The generator requires every flag checked for that role to be clear, no handler in the 25-state window to name the effect, and every other function naming it to be a reviewed reader. Items that act only when their holder is hit (Focus Sash, Weakness Policy, resist berries) are accepted on the attacker only. King's Rock, Rocky Helmet, Gems, Metronome, HP and status berries, White Herb and Air Balloon are never accepted.

### Native reader

`nativeReadBattlerRuntimeState` grows from 182 to 208 words; indexes 0..181 are unchanged. Offsets are compiled from the pinned headers by `generate_hns_live_battle_layout.py`. Each group has its own observed flag, and a failed read or an impossible value stays unread, never zero.

| Tuple index | Field | Location | Accepted values |
|---|---|---|---|
| 182, 183 | `gBattleMons[].friendship` | byte 45 (`include/pokemon.h:359`) | 0..255 |
| 184, 185..188, 189..192 | `gBattleMons[].moves`, `.pp` (read together) | bytes 12 and 37 (`include/pokemon.h:356`) | move ID below 935 |
| 193, 194, 195 | `volatiles.stockpileCounter`, `.furyCutterCounter` | bits 168 and 224 (`include/constants/battle.h:243`, `:254`) | 0..3, 0..5 |
| 196, 197 | `PartyState.timesGotHit` of the battler's own slot | bit 6, width 5 (`include/battle.h:521`) | 0..31 |
| 198, 199 | `BattlerState.stompingTantrumTimer` | bit 44, width 2 (`include/battle.h:498`) | 0..2 |
| 200, 201 | `gSideTimers[own side].retaliateTimer` | bit 152 (`include/battle.h:148`) | 0..2 |
| 202, 203 | `BattleStruct.echoedVoiceCounter` | bit 7889, width 3 (`include/battle.h:704`) | 0..4 |
| 204, 205 | `volatiles.battlerWithSureHit` (Lock-On target, index + 1) | bit 244, width 3 (`include/constants/battle.h:257`) | 0..4 |
| 206, 207 | `BattlerState.usedMicleBerry` | bit 42, width 1 (`include/battle.h:496`) | 0..1 |

The first two rows are what `Return`, `Frustration` and `Trump Card` were missing, so those three Wave 4 moves now calculate in the app. The reader is tested against synthetic memory only; none of these fields has been checked against a running game.

### Census effect

| | Before | After |
|---|---:|---:|
| Lead matchups displayable | 1202/1302 (92.3%) | **1254/1302 (96.3%)** |
| Singles | 1194/1284 (93.0%) | 1246/1284 (97.0%) |
| Doubles | 8/18 (44.4%) | 8/18 (44.4%) |
| Lead requests displaying a number | 8344/8450 | 8400/8450 |
| `FULLY_MODELLED` | 23422 | 23624 |
| `CAVEATED_ESTIMATE` | 466 | 466 |
| `REFUSED` | 390 | 188 |

Exactly 202 requests changed tier, all from refused to `FULLY_MODELLED`, all Singles and all trainer-to-reference.

**How to read the gain:**

- **Many are zeros.** 78 of the 202 are exact zeros: `Natural Gift` (34) and `Fling` (20) used by trainers with no item, and `Spit Up` (24) with no Stockpile. 28 of the 52 newly covered lead pairs were unblocked only by such zeros. They are correct for that state, but they are not damage predictions.
- **The census input changed.** The baseline now states the counters of a battle's first menu, all zero, and gives a trainer's Pokemon its pinned IVs, friendship, moves and full PP. `trainer_inventory.json` gained `ivs` and `friendship` for this. The 18 `Return`, `Frustration` and `Trump Card` requests come from it. `Rage Fist`, `Fury Cutter` and the timer moves are therefore measured only at their starting power.
- **Not exercised.** No newly displayed census request uses `Triple Axel`, `Temper Flare`, `Poltergeist`, `Judgment`, `Techno Blast` or `Multi-Attack`; tests alone cover them.

**Still refused (188 requests):**

| Move or cause | Requests | Reason |
|---|---:|---|
| `Belch` | 64 | the census baseline does not state whether a berry was eaten |
| `Mirror Coat`, `Bide`, `Metal Burst`, `Counter` | 38 | need damage taken later in the turn |
| `Beat Up` | 10 | needs the whole party |
| `Hidden Power` | 8 | census gap, see below |
| Doubles requests | 34 | Singles-only moves, multi-strikes, and Outrage and Petal Dance with no resolved target |
| Truant, Analytic | 16 | loafing counter and action order unread |
| King's Rock, Covert Cloak, Sitrus Berry on a multi-strike move | 8 | outside the proven hold-effect lists |
| `Twineedle`, `Rising Voltage`, `Expanding Force`, `Shell Side Arm` | 8 | not modelled |
| `Fling` with no item under Technician | 2 | the ability check refuses although the move would fail anyway |

`Hidden Power` works in the app, which fills the request's IVs and the party record from the same Pokemon. The census supplies only the record, so the boundary's equality check refuses. This undercounts coverage. `Covet`, `Twineedle`, `Surging Strikes`, `Population Bomb`, `Struggle`, every Doubles multi-strike and every move this document lists as Singles-only in Doubles also stay refused.

### Evidence

- `tools/hns-damage-oracle/move_power_evidence.py` lifts the power, modifier, random-roll and failure code verbatim from the pinned source, compiles and runs it, and compares the shipped bundle with the result: 730 cases match exactly, including every counter value, all 100 Magnitude rolls, all 256 Present rolls and `Fling` with every catalogue item, and 274 unproven or malformed requests refuse. `Fling` runs the pinned `CanFling`, `CanBattlerGetOrLoseItem` and `GetFlingPowerFromItemId` over all 901 item IDs. The rolls after base power use the reference arithmetic of the frozen corpus. The item-typed moves are outside this file and rest on `HnsPostBetaWave6Test` and the `w6_*` cases.
- `HnsPostBetaWave6Test` runs boundary -> serializer -> shipped bundle, including the native tuple and every catalogue item on both sides of a multi-strike move. `BattleHnsWave4PresentationTest` covers the Battle tab.
- `test_hns_move_power_operands` in `native/tests/test_pokemon_reader.c` covers the reader, and the `w6_*` cases in `native/tests/test_js_calc.c` cover the engine.
- `./ci.sh source-check` re-derives the layout, item operands, hold-effect lists, trainer inventory and executed-C evidence from the pinned checkout.
- The older slice reports compare the trainer inventory with earlier commits. `report_move_coverage.load_inventory()` drops only the two added fields, `ivs` and `friendship`, and only from the entries of a trainer's `party`; the same names anywhere else, and every other field, must still match.

## 9. Verification & Integration Note

- **Differential oracle evidence:** `tools/hns-damage-oracle/post-beta-evidence.json`, `post_beta_evidence.py`, and `test_post_beta_evidence.py` verify 103 positive vectors and 25 fail-closed negative vectors directly against the shipped `app/src/main/assets/calc_bundle.js` (including exact parity between `hns_species_weights.json` and `Hns205SpeciesWeights.kt`).
- **Historical Slice 15–17 census scripts:** `report_semi_invulnerable_coverage.py`, `report_belch_coverage.py`, and `report_rapid_spin_coverage.py` pin their Slice 17 endpoint to immutable commit `1af2f6c4460f623ac8668955af41e476146d8465` (matching Slices 12–14), preventing historical reports from failing once the live census advances.
- **Integrator action required:** Because worker agents may not invoke `./gradlew`, `integrator` should regenerate the committed census artifacts (`tools/hns-calc-census/census.json.gz` and `docs/HNS_CALC_CENSUS.md`) via `DUALDEX_CENSUS_GENERATE=true ./ci.sh test` (or `./gradlew testDebugUnitTest -Pdualdex.census.generate=true --tests com.dualdex.calculator.census.HnsCalcCensusArtifactTest`) during serialized integration, then run `./ci.sh all`.
