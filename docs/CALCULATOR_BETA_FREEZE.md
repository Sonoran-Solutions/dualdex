# Damage Calculator Feature Freeze: First Public Beta

**Status:** **LIFTED EARLY BY PROJECT OWNER ON 2026-12-17.** The pre-beta freeze took effect upon merge of PR #167 for the `0.9.0-beta.1` milestone. Although `0.9.0-beta.1` has not yet been cut or shipped, the project owner explicitly waived the post-beta precondition on **2026-12-17** so post-beta move, ability, and item backlog work can proceed alongside beta hardening. The 422-move `0.9.0-beta.1` admitted set and its 14 immutable pre-beta evidence artifacts (including `corpus.json`) remain enforced monotonically as a no-regression floor.

**Milestone:** `0.9.0-beta.1` (first public beta — not yet shipped; pre-beta freeze lifted early via project-owner waiver on 2026-12-17).
**Duration:** from merge of PR #167 through explicit project-owner lift waiver on **2026-12-17**.
**Lifting:** explicitly approved by the project owner on **2026-12-17** (`state: "lifted-by-owner"` in `calculator_beta_freeze.json`), waiving the original post-beta precondition. Post-beta admissions are now permitted provided they preserve all 422 baseline admitted moves without silent regressions and maintain SHA-256 integrity of all 14 immutable pre-beta evidence artifacts.

Machine-readable record: [tools/hns-move-mechanics/calculator_beta_freeze.json](../tools/hns-move-mechanics/calculator_beta_freeze.json). The enforcing test is `HnsCalculatorBetaFreezeGuardTest`, which verifies that the production registry monotonically preserves at least the frozen 422 baseline H&S move IDs and families while permitting new post-beta admissions cleanly.

Pinned source: `PokemonHnS-Development/pokehns-expansion`, `Release-v2.0.5`, commit `1f42b74dff0e9fe942419845d040663dd829a973`.

## 1. What the freeze covers

The freeze covers new calculator capability across DualDex, particularly H&S:

- No new damage move families.
- No additional H&S conditional-move coverage slices.
- No new speculative battle-state forecasts.
- No new probability or damage-simulation features.
- No broad new gimmick support.
- No optional ability or item mechanic expansions.
- No unnecessary calculator UI feature expansion.
- No reopening of 100%-coverage ambitions before beta.

Existing supported behaviour remains maintained. Unimplemented move families stay explicitly unsupported unless separately approved as necessary correctness work. Existing refusals must not be turned into optimistic estimates to raise census coverage.

## 2. Final admitted scope at freeze

The admitted set is 422 H&S move IDs, recorded in the snapshot from the production registry (`HnsMoveMechanicsRegistry.classify`):

| Family | Admitted IDs |
|---|---:|
| `ORDINARY_PROVEN_EQUIVALENT` | 357 |
| `VARIABLE_MULTI_HIT_PLAIN` | 12 |
| `FIXED_SINGLE_HIT_RECOIL` | 12 |
| `FIXED_SINGLE_HIT_DRAIN` | 7 |
| `FIXED_TWO_HIT_PLAIN` | 6 |
| `FIXED_SINGLE_HIT_STATUS_DOUBLE` | 6 |
| `FIXED_SINGLE_HIT_SEMI_INVULNERABLE_PREVIEW` | 5 |
| `FIXED_SINGLE_HIT_ESCAPE` | 3 |
| `FIXED_SINGLE_HIT_EARTHQUAKE` | 2 |
| `FIXED_SINGLE_HIT_ROLLOUT` | 2 |
| `FIXED_SINGLE_HIT_EXPLOSION` | 2 |
| `FIXED_SINGLE_HIT_UNDERWATER` | 2 |
| `VARIABLE_MULTI_HIT_SCALE_SHOT` | 1 |
| `FIXED_SINGLE_HIT_BELCH` | 1 |
| `FIXED_SINGLE_HIT_RAPID_SPIN` | 1 |
| `FIXED_SINGLE_HIT_GYRO_BALL` | 1 |
| `FIXED_SINGLE_HIT_BRINE` | 1 |
| `FIXED_SINGLE_HIT_ELECTRO_BALL` | 1 |

Rapid Spin (ID 229) is the final admission in this freeze. Its decision and evidence are in [HNS_MOVE_COVERAGE_SLICE_17_RAPID_SPIN.md](HNS_MOVE_COVERAGE_SLICE_17_RAPID_SPIN.md). Mortal Spin (ID 794, same effect family) is **not** admitted.

Census at freeze: 24,278 eligible requests; FULLY_MODELLED 21,576; CAVEATED_ESTIMATE 462; REFUSED 2,240. Displayable lead pairs 684/1302; displayable lead requests 7,596/8,450. See [HNS_CALCULATOR_FINAL_PREBETA_ACCEPTANCE.md](HNS_CALCULATOR_FINAL_PREBETA_ACCEPTANCE.md) for the reconciliation.

## 3. Permitted exceptions

These changes remain allowed during the freeze.

**Correctness fixes**: incorrect damage results; wrong source metadata; incorrect type effectiveness or immunity; incorrect ability or item arithmetic; invalid acceptance or refusal decisions; malformed calculator responses; misleading damage labels; regressions in existing supported mechanics.

**Safety and reliability**: crashes; stale live-memory state; out-of-domain native reads; trust-boundary violations; corrupt or incomplete JNI observations; security and stability defects; severe performance regressions.

**Necessary beta compatibility repairs**: exact-version corrections for already-approved beta ROM integrations; source or ABI fixes needed to keep existing beta compatibility promises truthful; regression fixes found during AYN Thor testing; release-blocking corrections for the documented beta feature set.

Every exception requires:

1. a concrete issue;
2. a demonstrated problem;
3. a reproducible failing test or equivalent evidence;
4. a bounded fix;
5. regression validation;
6. senior review;
7. explicit documentation of why the change is a bugfix or beta requirement rather than optional expansion.

This exception is **not** permission to add unrelated H&S move families while developing R.O.W.E. or Unbound. A nominal bugfix must not smuggle in a new feature family.

## 4. Enforcement (post-lift monotonic baseline)

With the pre-beta freeze lifted by project-owner approval on **2026-12-17** (`state: "lifted-by-owner"`):

- `HnsCalculatorBetaFreezeGuardTest` enforces the frozen 422-move `0.9.0-beta.1` snapshot as a **monotonic floor**: every baseline move ID must remain admitted in its recorded family (no silent removals or reclassifications), while new post-beta move admissions (IDs beyond the 422 baseline) are permitted cleanly.
- `tools/hns-move-mechanics/check_calculator_beta_freeze.py` verifies the owner-lift metadata, the intact 422-move baseline snapshot, exact SHA-256 hashes for all 14 immutable pre-beta evidence artifacts (`tools/hns-damage-oracle/*-evidence.json`, `tools/hns-damage-oracle/corpus.json`, and `Hns205MoveEffects.kt`), and presence/non-emptiness of the 2 active post-beta calculator artifacts (`calc_bundle.js` and `census.json.gz`), which are validated by their own dedicated CI suites as post-beta work lands.
- Removing or reclassifying any of the 422 baseline admissions still fails until a reviewed exception explicitly updates the snapshot (`DUALDEX_FREEZE_RECORD=true`).
- Every new post-beta move, ability, or item admission still requires source audit, oracle/unit evidence, and fail-closed refusal of unmodelled interactions.

## 5. Post-beta backlog (UNBLOCKED ON 2026-12-17)

Following explicit project-owner approval lifting the pre-beta freeze on **2026-12-17**, the items below are **open for bounded, source-audited post-beta implementation** (each item still requires its own source audit against the pinned H&S 2.0.5 commit and dedicated oracle/unit evidence before admission).

Baseline counts are REFUSED census requests at Slice 17 (24,278 eligible requests), read from `tools/hns-calc-census/census.json.gz`. The "limitation" column summarizes earlier census reasons and general mechanics notes; it was **not** re-audited against the pinned source in this slice and must be source-audited before any post-beta work starts.

| Item | Refused census requests | Source or model limitation |
|---|---:|---|
| Pursuit | 68 | Pursuit's damage doubles against a switching target; switch timing is battle-phase state the calculator does not forecast. |
| OHKO moves (Fissure 8, Sheer Cold 8, Guillotine 10, Horn Drill 44) | 70 | Fixed-result OHKO accuracy and level-based formula are not the ordinary damage path. |
| Assurance | 62 | Doubles the power when the target took damage this turn; that is earlier-turn battle state. |
| Last Resort | 48 | Requires the user's full moveset state; not modelled. |
| Fixed / level-based damage (Night Shade 34, Seismic Toss 18, Dragon Rage 30, Psywave 12, Super Fang 12, Endeavor 36, Wring Out 36) | 178 | Fixed, level-based, HP-percent, or HP-dependent damage formulas. |
| Flail / Reversal | 52 | HP-dependent base power. |
| Sucker Punch | 46 | Depends on the target's chosen move and whether it attacks this turn. |
| Counter / Mirror Coat / Metal Burst / Bide | 38 | Depend on the previous hit received in battle. |
| Belch | 64 | Admitted (Slice 16). The refusals are Berry-state gated (no Berry eaten in those battles), not a family gap. |
| Remaining repeated-strike caveats | not counted separately | Documented in the repeated-strike contract; no new strike sequences are admitted. |
| Additional ability and item support | not counted separately | Each requires its own source audit and is frozen out until after beta. |
| Full battle-phase simulation | not applicable | Out of scope for the calculator; a separate architecture decision. |
| Broader gimmick support (Dynamax, Terastallize, Z-moves) | not counted separately | Refused by the gimmick gate; no support is planned before beta. |

## 6. Relationship to the pre-beta roadmap

The calculator's planned pre-beta feature development is complete with this freeze. The immediate next priorities remain the general beta hardening work in [RELEASE_CHECKLIST.md](../RELEASE_CHECKLIST.md) and [README.md](../README.md):

1. AYN Thor hardware acceptance.
2. Save protection, backup, recovery, and ROM-switch soak testing.
3. Battle/Party/Map presentation verification.
4. Controller shortcuts.
5. Android backup policy for ROM cache and saves. Assistant fallback and Gemini credential work are no longer applicable after the feature was removed from the build.
6. Exact R.O.W.E. and Unbound integration in the established serial order.
7. Release-candidate and public-beta validation.

Those tasks stay open until their own acceptance criteria pass. Hardware status for the calculator is `NOT_RUN`.
