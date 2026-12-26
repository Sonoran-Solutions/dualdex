# QuickJS calculator tests

The damage calculator is production code: `native/src/js_calc_engine.c` embeds
QuickJS-NG and evaluates `app/src/main/assets/calc_bundle.js`, which wraps
`@smogon/calc` behind the `DualDexCalc.calculateDamage(json)` global.

`./ci.sh test` compiles that engine for the host against the pinned QuickJS
submodule and **executes** real damage calculations, so a calculator regression
fails the canonical gate instead of only surfacing on a handheld.

```bash
./ci.sh test        # native reader + H&S tracker + QuickJS calculator + Kotlin
./ci.sh all         # the same, then `./ci.sh build`
```

The QuickJS submodule is required by `test` as well as `build`. `ci.sh`
initializes it and verifies it against the commit recorded by the superproject
before anything is compiled, so a fresh checkout can run `./ci.sh test` without
`./ci.sh build` as an undocumented setup step. A missing compiler, a missing or
stale submodule, a compile/link failure, a bundle that fails to evaluate, and a
failing assertion all exit non-zero. Nothing is silently skipped.

## What the host build links

`calc_test()` in `ci.sh` mirrors `app/src/main/cpp/CMakeLists.txt`:

| | Android (`CMakeLists.txt`) | Host (`ci.sh calc_test`) |
|---|---|---|
| Engine | `native/src/js_calc_engine.c` | same file |
| Dependency | `native/quickjs` submodule @ recorded commit | same commit, verified |
| Defines | `_GNU_SOURCE`, `CONFIG_VERSION="2024-01-13"`, `CONFIG_BIGNUM` | same |
| QuickJS sources | `quickjs.c`, `libregexp.c`, `libunicode.c`, `dtoa.c` | same |
| Compile option | `-fno-strict-aliasing` | same |
| Bundle | `assets/calc_bundle.js` from the APK | `app/src/main/assets/calc_bundle.js` |
| Output | `libdualdex_native.so` | `native/build/test_js_calc` (gitignored) |

`js_calc_engine.c` needs Android logging on one error path. That boundary is a
per-file conditional in the same style as `native/src/pokemon_reader.c`:
`__ANDROID__` builds keep `__android_log_print(..., "DualDex_JNI", ...)`; host
builds print the same tag and message to `stderr`. No header is shadowed, no
second engine exists, and no damage logic is duplicated.

`native/tests/json_lite.h` is a small test-only JSON reader (no new dependency).
It lives in `native/tests/`, which is not on the Android include path, so it can
never leak into production builds. It rejects malformed input instead of
partially accepting it, and it is what lets the suite assert typed values
(numbers, strings, arrays) rather than substrings - a substring check such as
`"minDamage":22` also matches `"minDamage":220`.

## Threading (issue #177)

The app reaches the engine through JNI from several threads (coroutine pools and
the UI), but one QuickJS runtime is not thread-safe. Its stack-overflow check is
also relative to the stack top it last recorded. Before the fix, any thread
other than the initialising one failed with "Maximum call stack size exceeded",
and concurrent calls corrupted the runtime's heap (a native abort on device).

`js_calc_engine.c` now serialises init, calculate and cleanup behind one mutex.
Each calculation calls `JS_UpdateStackTop` on the calling thread, with a 512 KiB
limit that fits inside a 1 MiB Android Java-thread stack.
`api_calculate_from_other_threads` runs a fixture from two concurrent threads
and requires the initialising thread's exact result every time. Without the fix
the suite aborts.

## Fixture coverage

| Fixture | Purpose |
|---|---|
| `gen3_spread_move_no_field` | no `field` at all behaves as singles |
| `gen3_spread_move_empty_field` | `field` present, `gameType` omitted |
| `gen3_spread_move_null_game_type` | explicit `null` means "not specified" |
| `gen3_spread_move_empty_game_type` | explicit `""` means "not specified" |
| `gen3_spread_move_lowercase_singles` | the lowercase spelling the app used to send |
| `gen3_spread_move_canonical_singles` | core golden for the spread-move regression |
| `gen3_spread_move_lowercase_doubles` | lowercase doubles keeps doubles behaviour |
| `gen3_spread_move_canonical_doubles` | library doubles behaviour preserved |
| `gen3_spread_move_uppercase_rejected` | other casings are rejected, not coerced |
| `gen3_spread_move_unsupported_rejected` | unknown format is an error |
| `gen3_spread_move_non_string_rejected` | non-string format is an error |
| `gen3_spread_move_proto_rejected` | `__proto__` must not pass the whitelist |
| `gen3_spread_move_constructor_rejected` | `constructor` must not pass the whitelist |
| `gen3_spread_move_to_string_rejected` | `toString` must not pass the whitelist |
| `gen3_spread_move_has_own_property_rejected` | `hasOwnProperty` must not pass the whitelist |
| `gen3_special_type_split_crunch` | Gen III is type-based: Dark Crunch is special |
| `gen3_stab_and_type_effectiveness` | STAB ×1.5 then per-type effectiveness, floored in order |
| `gen3_choice_band_item` | Choice Band ×1.5 attack, natures, dual-type effectiveness |
| `gen3_ability_thick_fat_fire` | control case: no ability specified |
| `gen3_ability_thick_fat_halves_fire` | Thick Fat halves the Fire attack form |
| `gen3_reflect_physical_singles` | singles Reflect is ×1/2 |
| `gen3_reflect_doubles_pipeline_arithmetic` | the shipped `@smogon/calc` Doubles screen arithmetic (post-roll `×2/3`) — deliberately NOT the cartridge's `2 * (damage / 3)`, which is why production refuses this shape for exact vanilla (`VANILLA_DOUBLES_SCREEN_NOT_MODELLED`) |
| `gen3_light_screen_special_singles` | singles Light Screen is ×1/2 |
| `gen3_crit_doubles_the_attack_form` | the Crit checkbox path: Generation III crits are ×2 |
| `gen3_explicit_guts_boosts_a_statused_attacker` | a whitelisted ability must reach the pipeline |
| `gen3_unmodelled_ability_is_silently_ignored` | the silent-degradation path the policy gates |
| `gen8_generic_engine_smoke` | generic modern-generation coverage (not H&S) |
| `invalid_json_input`, `unknown_species`, `unknown_move` | error contract |

Each fixture states generation, level, nature, IVs, EVs, item, ability, move,
and field conditions explicitly, so no expectation depends on a hidden default.

### Expected-value provenance

Expectations are derived from the documented Generation III mechanics - stat
formula, then

```text
base   = floor(floor(floor(2*L/5 + 2) * BP * A / D) / 50)
damage = base -> attack-form mods routed through the damage value
              (burn, Reflect/Light Screen, spread penalty)
              -> +2 -> critical -> STAB -> per-type effectiveness
rolls  = floor(damage * r / 100) for r = 85..100, minimum 1
```

and verified against the pinned library's ADV implementation
(`calculateADV`/`calculateAttackADV`/`calculateDefenseADV` in the bundle) so the
rounding order is modelled exactly rather than assumed. The arithmetic for each
fixture is written next to it in `native/tests/test_js_calc.c`, and every Gen III
fixture asserts the complete 16-entry roll vector, so a rounding change cannot
hide behind a matching min/max pair.

These numbers were computed independently and then cross-checked against the
engine; they were not produced by running the engine and copying its output.

### H&S Group D Attack-stat regressions

`check_group_d_attack_modifier_accumulation()` compares all 16 shipped-bundle rolls for the
`Overgrow × offensive badge` regression at raw Attack 255. The pinned combined UQ4.12 modifier
produces Attack 421; a second oracle vector at 420 proves the fixture fails if the old sequential
integer rounding returns. Separate Overgrow-only and inactive-Overgrow-plus-badge controls verify
each modifier independently. The committed differential corpus also covers Hustle's physical,
special, and defender contexts and Guts with burn/poison on Physical moves, no-status and
Special-move controls, a badge combination, and a critical-hit combination. Production authorizes
Guts only from the boundary-observed raw `status1` and authoritative Physical category.

### Vanilla FireRed / Emerald golden matrix

`run_vanilla_golden_matrix()` in this suite reads
`tools/calc-goldens/vanilla_gen3_goldens.json`, executes each fixture's **exact**
production-serialised request against the shipped bundle, and asserts the full 16-roll
vector for the neutral physical, neutral special (Gen III type split), STAB + type
effectiveness, critical hit (and crit stage-ignore), Singles Reflect / Light Screen,
a Doubles single-target (unreduced) control, Rain/Sun, burn + Guts, and stat-stage branches.

Doubles **screens** and Doubles **spread** moves are deliberately absent from this matrix: the
cartridge conditions both on how many opposing battlers are actually present, which the request shape
cannot carry, so production refuses them
(`CalcLimitation.VANILLA_DOUBLES_SCREEN_NOT_MODELLED`, `CalcLimitation.VANILLA_DOUBLES_SPREAD_NOT_MODELLED`)
and their source-exact vectors live in the fixture file's `cartridgeReferences` block instead. The
same suite also proves the move table the spread gate rests on, over the whole Generation III move
list, and asserts that the shipped engine does not produce either committed cartridge vector.

The same fixture file is used by two other checks, so none of the three can drift:

* `tools/calc-goldens/verify_goldens.py` re-derives every expected roll from the
  independent Generation III oracle `tools/calc-goldens/gen3_reference.py` and checks that
  the bundled FireRed/Emerald profile SHA-256s match the golden provenance;
* `app/src/test/java/com/dualdex/calculator/CalcVanillaGoldenBoundaryTest.kt` drives the
  real `CalcRequestBoundary` for both exact profiles, proves `Ready` / `VERIFIED`, and
  asserts the production serialisation is identical to the executed request.

The matrix, its pinned pret commits, and the exact supported ROM hashes are documented in
[VANILLA_CALCULATOR_EVIDENCE.md](VANILLA_CALCULATOR_EVIDENCE.md).

### The numeric oracle and the parser are tested too

The assertion helpers, the response-validation path, and the test-only reader
are part of the fail-closed contract, so the suite also runs self-tests over
them (`oracle_self_test`, `smoke_path_self_test`, `parser_self_test`).

**What every successful response must satisfy** (with or without a golden
vector), enforced by `validate_success_response()` — the single path used both
for real engine responses and for the synthetic self-test responses:

| Requirement | When |
|---|---|
| every damage element is a finite integral number in range | always |
| `minDamage` / `maxDamage` present and valid | always |
| `minDamage == damage[0]`, `maxDamage == damage[last]` | always without a golden; exact golden equality with one |
| `range` is a 2-element array equal to the vector endpoints | always |
| exact equality with the independently derived golden values | only when a golden vector exists |

"No precomputed golden" therefore means *validate structure and internal
consistency*, not *skip the numeric checks* — which is what the Gen 8 smoke
fixture relies on.

- **Exact, non-truncating comparisons.** `check_number_shape()` requires the
  JSON number type, a finite value, exact integrality, and representable bounds
  *before* any conversion, and `check_number()` then compares the original
  parsed value against the expected integer. A fractional response
  (`minDamage: 51.9` where 51 is expected - exactly what a lost flooring step
  produces) fails instead of being truncated into a pass, and a missing or
  wrong-typed field fails even when the expectation is zero, so `jl_num()`'s
  zero fallback can never fake a match.
  Self-tests cover fractional scalars and array elements, missing fields,
  missing elements, wrong types (string/boolean/null/array/object), values
  outside the representable range, wrong-length roll vectors, and - as positive
  controls, so a checker that rejected everything could not pass - exact
  integral values including zero, negative values, and the range limit.
- **The no-golden (smoke) branch is covered too.** `smoke_path_self_test` feeds
  `validate_success_response()` synthetic responses with `expect_rolls == NULL`:
  an internally consistent response must be accepted, while wrong/missing/typed
  `minDamage` and `maxDamage`, string or fractional interior elements, a missing
  element, a non-array `damage` field, a `range` that disagrees with the vector,
  a missing `range`, and wrong `movePower`/`moveType` must all be rejected.
- **Strict JSON (see `json_lite.h`).** Rejected: leading zeros (`051`), a
  trailing decimal point (`51.`), a bare fraction (`-.1`), a leading `+`,
  `1e` with no digits, `1e999` (non-finite), `NaN`, embedded NUL escapes
  (which would otherwise alias a shorter value or key through C string
  comparison), trailing commas, missing colons, unterminated arrays, and
  trailing garbage. Accepted, with positive controls: `0`, negative and
  fractional numbers, exponent forms, nested objects/arrays, escapes, and
  UTF-8 escapes.

## H&S 2.0.5 differential damage oracle (issue #90)

`./ci.sh test` also runs `native/build/test_hns_damage_oracle`: every scenario of the committed golden
corpus `tools/hns-damage-oracle/corpus.json` is turned into the H&S request production builds
(`DamageCalculator.kt` `buildCalcRequestJson` shape: pinned species/move overrides, live raw stats,
stat stages, badge boosts, attacker HP), executed by the same QuickJS engine and bundle as the suite
above, and compared **roll by roll, all 16, exactly**. Each mismatch prints one
`HNS_ORACLE_MISMATCH {...}` JSON line (scenario, surface, first differing roll, expected and actual
vectors, the exact request) and fails the gate unless the scenario is registered in
`tools/hns-damage-oracle/known_divergences.json` with its tracking issue and its current QuickJS
16-roll output pinned. Only that exact wrong vector is accepted; a different wrong vector fails even
for an already registered scenario. A registered scenario that starts to match fails too. The runner
self-tests its own mismatch detection (one altered roll at each of the 16 indices,
refused/short/fractional/string responses, duplicate IDs, wrong commit, wrong backend).

**Current result.** 1,375 scenarios (1,259 on the production-modelled surface, 116 engine-only);
1,367 match all 16 rolls exactly. The eight remaining registered divergences are six #97 type-based
option-style vectors (pinned H&S makes Ghost special and Dark physical) and two #100 Doubles spread
vectors (post-Generation-III spread moves). The Attack-stat accumulator resolves #98's
`badge-pinch-overgrow-a255` vector, and the Guts Physical-category gate resolves #99's burn- and
poison-statused Psychic vectors. Both issues' registered scenarios now match all 16 pinned rolls.

**What the oracle is.** The expected vectors are measured from the **real pinned H&S battle engine**
(`PokemonHnS-Development/pokehns-expansion` @ `1f42b74dff0e9fe942419845d040663dd829a973`): the pinned
tree's own pokeemerald-expansion battle test runner, built with `make BUILD=hns TEST=1` and run
headlessly, executes each hit once per damage roll (`WITH_RNG(RNG_DAMAGE_MODIFIER, v)`, crit forced,
secondary effects off) and captures the HP-bar damage. See
[tools/hns-damage-oracle/README.md](../tools/hns-damage-oracle/README.md) for the backend decision
(Option A; the runtime-probe fallback was not needed), the one harness include-order patch the pinned
test runner needs to compile, how rolls are captured and verified, and the schema.

**What it is not.** It never calls `calculateHnsDamage`, `calc_bundle.js`, `@smogon/calc` or Kotlin
damage code, and it uses no ROM, BIOS or save. Normal CI never builds it: CI only *reads* the committed
corpus.

**Toolchain / upstream dependency.** Regeneration (developer only) needs a clean checkout of the
pinned commit (`HNS_UPSTREAM_DIR`), the Arm GNU Toolchain 13.2.rel1, a host C/C++ compiler, `make`,
`patch` and libpng:

```bash
HNS_UPSTREAM_DIR=<pinned checkout> python3 tools/hns-damage-oracle/generate_hns_damage_oracle.py regenerate
HNS_UPSTREAM_DIR=<pinned checkout> python3 tools/hns-damage-oracle/generate_hns_damage_oracle.py verify --order reversed
```

**Provenance rules.** An oracle golden is only valid with its provenance: pinned repository, commit and
tree; backend kind and build command; SHA-256 of the pinned `mgba-rom-test` binary and of every harness
patch; the ARM `gcc --version` line and SHA-256 of `arm-none-eabi-gcc` and `cc1`; generator version and
SHA-256 of the generated test source; schema version. No timestamps and no machine paths are allowed
(the serialiser rejects them) and the serialisation is canonical, so regeneration is byte-comparable.
`generate_hns_damage_oracle.py check` (in `./ci.sh test`) rejects a corpus from another commit or
backend, a non-canonical file, or one that is stale relative to the scenario matrix or the generated
test source. `HnsDamageOracleAuthorityTest` (Kotlin) proves that the species/move identity, battle
types, base stats, move power/type/category (both option styles, Fairy on/off), ability and item
identities and badge-boost verdicts the engine used agree with DualDex's own production sources.

### Three kinds of expected values

| Kind | Where | Authority | Trust |
|---|---|---|---|
| **ROM/runtime-observed** | Gap C4d goldens (`tools/hns-runtime-probe/evidence/`), vanilla runtime replays | a real hit in the official release ROM, captured by the developer probe | strongest for *that one hit*, but a single roll and sometimes faint-capped |
| **Hand-derived, source-backed** | `native/tests/test_js_calc.c` H&S fixtures (C1, C4a, C4b, C4e, C4f); vanilla `gen3_reference.py` | arithmetic written out from the pinned source by a reviewer | exact over 16 rolls, but only as good as the transcription; one PR per mechanic |
| **Oracle-generated** | `tools/hns-damage-oracle/corpus.json` | the pinned H&S battle code itself, executed | exact over 16 rolls, cheap to extend; trusted because it reproduces the two kinds above |

The oracle does **not** replace the other two. `fixture_crossref.json` maps 33 existing hand-derived,
ROM-observed and upstream-test fixtures to oracle scenarios and `check` requires the oracle to reproduce
each one exactly; those fixtures stay in place as independent controls on the oracle itself. An
oracle/fixture disagreement is investigated, never resolved by editing whichever side is inconvenient.

### Post-beta Wave 5 fixtures

| Check | Expected values come from |
|---|---|
| `w5_*` in `native/tests/test_js_calc.c` | the target's HP, or an exact zero, hand-derived from `DoesOHKOMoveMissTarget`; forged, unread and out-of-domain requests (including absent, null and zero levels) must refuse |
| `fixed_damage_evidence.py check` | `DoFixedDamageMoveCalc` and `DoesOHKOMoveMissTarget`, lifted verbatim from the pinned source, compiled on the host and executed (Psywave at levels 1..100 with all 101 rolls; one-hit KO by level, HP and Sturdy, also into an Iron Ball Flying target) |
| `HnsCalcCensusTest`, "every displayable census request calculates in the shipped bundle" | no numbers: it asserts that the engine accepts everything the policy displays. Requests are streamed as NDJSON through one Node process, so neither side holds the whole census |

`check` needs no upstream checkout. `./ci.sh source-check` re-executes the pinned C and compares it with
the committed JSON. To regenerate:

```bash
python3 tools/hns-damage-oracle/fixed_damage_evidence.py generate --upstream-dir <pinned checkout>
```

The accuracy roll is stubbed to succeed, so a recorded KO miss is one no roll could change. The lifted
functions do not cover type effectiveness; those four cases assert the expected zero directly.

### Post-beta Wave 6 fixtures

| Check | Expected values come from |
|---|---|
| `w6_*` in `native/tests/test_js_calc.c` | hand-derived powers, types, weights and failure reasons; forged, unread and out-of-domain operands must refuse |
| `move_power_evidence.py check` | the pinned power, modifier, random-roll, `Fling` item and failure code, lifted verbatim, compiled on the host and executed. The rolls after base power use the reference arithmetic of the frozen corpus |

Regenerate with `python3 tools/hns-damage-oracle/move_power_evidence.py generate --upstream-dir <pinned checkout>`.

## `field.gameType` input contract

`@smogon/calc` compares `field.gameType` **case-sensitively** against
`"Singles"` / `"Doubles"` (its own `Field` default is `"Singles"`). Anything
else selects the non-singles damage path, which halves Gen III/IV spread moves
(Rock Slide, Earthquake, Surf, ...) and weakens Reflect/Light Screen.

`normalizeGameType()` at the `entry.js` boundary is the single place that
decides the format:

| Input | Result |
|---|---|
| omitted / `null` / `""` / whitespace-only | `Singles` |
| `"singles"` / `"Singles"` | `Singles` |
| `"doubles"` / `"Doubles"` | `Doubles` |
| any other string, or a non-string | `{"success": false, "error": ...}` |

Unknown values are never coerced. The whitelist is a `Map`, not an object
literal: an object lookup also resolves inherited `Object.prototype` members, so
`"__proto__"`, `"constructor"`, `"toString"`, `"valueOf"`, and
`"hasOwnProperty"` returned objects/functions that passed a truthiness check,
were handed to `new Field(...)`, and silently selected the doubles path
(26-31 instead of 51-60) instead of being rejected. Those names now fail with
the unsupported-format error, each guarded by its own fixture.

Kotlin builds requests from `CalcGameTypes.SINGLES` / `CalcGameTypes.DOUBLES`,
and `CalcGameTypeRequestTest` pins the value the application actually
serialises.

### Defect record (issue #29)

The application sent `"singles"`, so every spread move was treated as doubles:

```text
Machamp (Hardy L50, 0 EV) Rock Slide vs Snorlax (Hardy L50, 0 EV)
  before: 26-31  (accidentally the doubles value)
  after:  51-60  (correct singles value)
```

`gen3_spread_move_lowercase_singles` reproduces the historical request and now
requires the corrected singles result. Note the shape of the pre-fix failures:
only the inputs that reached the old `|| 'singles'` fallback were wrong -
omitted `field`, an empty `field`, `null`, `""`, and the lowercase spelling -
while an explicit canonical `"Singles"` was forwarded unchanged and produced
51-60 even before the fix. That is why the pre-fix run failed
`gen3_spread_move_lowercase_singles` (and the equivalence group) but not
`gen3_spread_move_canonical_singles`.

## Response contract

`entry.js` refuses numeric input the games cannot store (level 1..100, IVs 0..31, EVs 0..255, stages
-6..+6 including H&S `statStages`, 16-bit HP, raw stats 1..65535 on both the vanilla and H&S paths, and
nothing beyond 32 bits anywhere) instead of letting it overflow into `null` rolls or be clamped.

Every `success: true` response then has to match one of these shapes or it becomes a failure. Every
number in it is a finite non-negative integer.

| Shape | `damage` | `minDamage` / `maxDamage` | `range` |
|---|---|---|---|
| Single hit | non-empty roll list | its smallest / largest roll | `[minDamage, maxDamage]` |
| Fixed damage, multi-hit | the same number once per hit (2..15), e.g. `[50, 50]` | that number | their total twice, e.g. `[100, 100]` |
| Multi-hit | one non-empty roll list per hit | the first / last hit's roll list | `[sum of hit minimums, sum of hit maximums]` |
| H&S repeated strike | empty | total HP loss bounds | empty; see `repeatedStrike` |

The two multi-hit shapes are `@smogon/calc`'s own output, passed through unchanged. Their totals are not
cartridge-accurate for Gen III: the library assumes three hits for 2-5 hit moves such as Fury Attack and
repeats Triple Kick's first 10 BP strike instead of escalating it. The app only uses a matrix total
when the requested move has a known fixed hit count and the matrix contains exactly that many hits.
Otherwise it treats the result as per-hit only (`DamageCalculationResponse.isPerHitOnly`) and hides the
damage range, rolls, engine description and KO estimate. A matrix never supplies single-hit KO odds.

The same rules live in `tools/calc-bundler/damage-contract.js`, `parseCalcResponseJson` and the fuzz
corpus's `check_response`; `test_damage_contract.js`, `CalcResponseContractTest` and the corpus
self-test hold each one to the same contradictory responses.

## Regenerating the shipped bundle

`tools/calc-bundler/entry.js` is the source of truth; `calc_bundle.js` is
generated and committed. With the pinned lockfile:

```bash
cd tools/calc-bundler
npm ci
./node_modules/.bin/esbuild entry.js --bundle --minify --format=iife \
  --outfile=../../app/src/main/assets/calc_bundle.js
```

Pinned versions: `@smogon/calc` 0.11.0, `esbuild` 0.28.2 (from
`package-lock.json`). Verification performed for this change:

- rebuilding the pre-change `entry.js` reproduces the original bundle
  byte-for-byte (`sha256 f9f0075c8612408bc215826ea55bc53db07d92a87ebc141287ec19fc2aa07546`),
  confirming the toolchain and flags;
- consecutive regenerations of the changed bundle are identical
  (`sha256 b60315d5be5e938f7894dd1ea63664161d631e34f718ee07a89e7026e76e8802`);
- running the pre- and post-change bundles side by side over 3360 request
  variants shows zero differences for explicit canonical `Singles`/`Doubles`
  inputs (280/280 byte-identical outputs), so the library damage path is
  untouched; all differences are the intended format normalisation.

The H&S held-item / PR #78 follow-up added four echo fields to the `calculateHnsDamage` result
(`attackerAbility`, `defenderAbility`, `attackerItem`, `defenderItem`) and nothing else; the damage
arithmetic is untouched. Consecutive regenerations of that bundle are identical
(`sha256 d53d93d2b6140f39dd3d5d93e2f0820768f69d55be8ec18757a50bac0050f857`), and every pre-existing
host check still passes against it. `check_pr78_tera_shell_truant_and_item_stripping` uses the echoes to
prove that Tera Shell/Truant reach the H&S path unmodified (no constructor/default-ability substitution)
and equal the neutral-control vector and the independent H&S oracle, and that a stripped H&S item
reaches the engine as no item and equals the explicit `ITEM_NONE` request.

Minified output renames identifiers, so a textual diff of the artifact is
unreadable by construction; the run-time equivalence check above is the drift
evidence.

Regeneration is a deliberate, reviewable step. `./ci.sh test` uses the
committed bundles and never regenerates them (it does run plain-`node` checks
of committed artifacts, such as `test_gen12_calc.js` below).

## Gen 1-2 calculator (`gen12_calc_bundle.js`) and calculator rulesets

`native/include/js_calc_engine.h` assigns separate QuickJS runtimes to DEFAULT (0),
GEN12 (1), GEN45 (2), CHAMPIONS (3) and GEN69 (4). The legacy `js_calc_init`,
`js_calc_calculate` and `js_calc_cleanup` functions address DEFAULT. Android
passes explicit IDs through JNI and keeps only one of DEFAULT and GEN12 loaded
at a time to limit memory use. `CalcRulesetIdParityTest` checks the Kotlin IDs
against the header. `native/tests/test_js_calc_all_rulesets.c` loads all five
bundles together and checks damage before and after individual slot cleanups.

Every slot is serialized by
the same lock, has the same 32 MiB / 512 KiB limits, and re-anchors the stack
top on each call. `js_calc_cleanup_ruleset(r)` frees only `r`;
`js_calc_cleanup_all()` frees every slot. Out-of-range rulesets fail closed.

`tools/calc-bundler/gen12_entry.js` (+ `gen12-math.js`) wraps @smogon/calc
0.11.0's `calculateRBYGSC` but supplies cartridge stats: `Stats.calcStatRBYFromDV`
hard-codes the maximum Stat Exp term (+63), and `calculate()` clones both
Pokemon, which would rebuild that. The entry installs the true
DV/Stat Exp stats (`floor(min(255, ceil(sqrt(x))) / 4)`) on every clone, keeps
them as `rawStats` for modifier-ignoring crits, and exposes Gen 1 badge boosts
(`floor(x * 9 / 8)`) and live battle-struct `liveStats` as the non-crit stats.
`liveStats.atk` with burn is refused (the battle struct already holds the halved
Attack, and the damage routine would halve it again). Gen 2 Hidden Power is
derived from the attacker's DVs.

```bash
cd tools/calc-bundler && npm run build:gen12     # regenerate; rebuild twice and compare sha256sum
node tools/calc-bundler/test_gen12_calc.js       # fast check of the shipped artifact in a vm sandbox
```

`native/tests/test_js_calc_gen12.c` (run by `calc_test()` together with the
Node check) asserts all 39 rolls of each hand-derived Gen 1-2 golden, with the
arithmetic next to every fixture, plus raw/effective stats, Stat Exp rounding
boundaries, fail-closed inputs, and ruleset isolation, cleanup and
cross-thread calls. The Gen 1-2 bundle evaluates in its own context, so the
Gen III / H&S goldens and `calc_bundle.js` are untouched.

## Gen 4-5 calculator (`gen45_calc_bundle.js`)

`tools/calc-bundler/gen45_entry.js` is a strict contract in front of
@smogon/calc 0.11.0's `calculateDPP` (Gen 4) and `calculateBWXY` (Gen 5), and
runs in its own context, `JS_CALC_RULESET_GEN45`. Its header lists the library
defaults it corrects or refuses. Results are always labelled as estimates.

```bash
cd tools/calc-bundler && npm run build:gen45     # esbuild --bundle --minify --format=iife; rebuild twice and compare sha256sum
node tools/calc-bundler/test_gen45_calc.js       # the shipped artifact in a vm sandbox
python3 tools/ci/test_check_profiles_schema.py   # DS profile verification rules
```

**Golden provenance.** The expected rolls are not engine output. Two reference
chains in `test_gen45_calc.js` are written from the Gen 4 and Gen 5 damage
formulas, share no code or data with the bundle, and take hand-written operands
for each case. `native/tests/test_js_calc_gen45.c` holds the same requests and
vectors as literals and runs them through the real QuickJS engine. To add a
golden, add the case with its operands to `CASES`, then copy its line from
`node tools/calc-bundler/test_gen45_calc.js --dump` into the C fixtures.
`Gen45CalcIntegrationTest` covers the Kotlin side against the same bundle.

**Multi-hit rolls.** `hitDamage` has one 16-roll vector per hit. `damage` adds
them at equal roll index: its first and last values are the exact minimum and
maximum, but each hit rolls on its own, so it leaves out possible totals (two
hits of 37 or 38 can total 75). `synchronizedRolls: true` marks such an answer,
and the Calc tab shows the rolls of each hit and the total range instead.

**Critical hits.** `requestedIsCrit` echoes the request and `isCrit` is what was
applied. They differ for Frost Breath and Storm Throw, which always crit, and
when Battle Armor, Shell Armor or an immunity prevents a critical hit. Lucky
Chant is not an input.

**Held items the library does not list** (Exp. Share, Lucky Egg and similar) are
sent as `hasInertHeldItem: true`. They change nothing except Acrobatics, which
is 55 power while anything is held. Fling and Natural Gift are refused. Klutz stops
an item's effect but not its possession, so Acrobatics stays at 55 power with any
held item, including a Flying Gem, which Klutz keeps from being used up.

**Refused rather than approximated:** Gen 5 operands that would wrap around the
16- or 32-bit intermediate values, a type override on a move that is always
typeless (Struggle; Future Sight and Doom Desire in Gen 4), and names that only
exist on `Object.prototype`.

**Drayano hacks.** The calculator applies no hack's own tables. The partial
reference in `NdsHackOverridePack` is for display only (see
[NDS_COMPANION_DATA_PACKS.md](NDS_COMPANION_DATA_PACKS.md)).
`NdsDrayanoOverrides` only knows which hacks have the Fairy type (Renegade
Platinum and Blaze Black 2 / Volt White 2 Redux) and supplies the main-series Fairy typings and six Fairy
moves for them. All other stats, types, abilities and moves are the original
game's unless they are typed in or read from a running battle. Every result for a
hack says so, manual or live, with the Fairy option on or off.

## Gen 6-9 (`gen69_calc_bundle.js`) and Champions (`champions_calc_bundle.js`)

`JS_CALC_RULESET_GEN69` and `JS_CALC_RULESET_CHAMPIONS` are further slots of the
same engine. Both entries (`tools/calc-bundler/gen69_entry.js`,
`champions_entry.js`) share the fail-closed request parsing in
`modern-common.js`: an unknown key, name or out-of-range value is an error, and
anything the engine fills in is listed in `assumptions`.

- `gen69` takes `gen` 6, 7, 8 or 9 and accepts only that generation's mechanics
  (Mega/Primal in 6-7, Z-Moves in 7, Dynamax in 8, Terastallization in 9).
  Legends: Arceus is not modelled.
- `champions` takes `mode: "champions_sp"` (Stat Points: 0-32 per stat, 66 in
  total, flat Level 50) or `mode: "gen9_ev"` (EVs, IVs, level); a request never
  mixes them. SP map to `EV = 8 * SP - 4` (0 for 0 SP), which gives exactly
  `HP = base + SP + 75` and `floor((base + SP + 20) * nature)`.
- `champions-data.js` holds the Champions Mega registry, move changes and new
  abilities, with sources in its header. Abilities that 0.11.0 cannot reproduce
  exactly are refused, not approximated. Tera is accepted but reported as
  hypothetical in SP mode. Roster and regulation legality are not checked.

Rules `modern-common.js` adds around the engine, for both bundles:

- **Turn order.** Trick Room and priority decide the power of Fishious Rend, Bolt
  Beak, Payback and Analytic. The target is assumed to use a priority 0 move
  (reported); a Speed tie is refused for these. Assurance, Avalanche and Revenge
  depend on an event instead: `move.isPowerDoubled`. Speed 1809+ wraps around in
  Trick Room in Gen 6-9 and `gen9_ev`, but not in `champions_sp`.
- **`speed.movePriority`** is the effective priority, including Prankster, Gale
  Wings, Triage and Grassy Glide. `speed.first` is within one bracket and is
  `unknown` when both sides always move last (Lagging Tail, Stall).
- **Disguise / Ice Face.** The intact form takes the first strike (Ice Face:
  physical only). `abilityOn: false` or the broken form turns that off. Mold
  Breaker and its equivalents (Teravolt, Turboblaze, Sunsteel Strike, Moongeist
  Beam, Photon Geyser) bypass it unless protected by Ability Shield.
  Neutralizing Gas does not suppress Disguise or Ice Face, matching official
  Gen 8/9 rules, Pokemon Showdown, and `@smogon/calc`.
- **Noice Face.** Eiscue with `abilityOn: false` is calculated and reported as
  `Eiscue-Noice` (base Def 70, SpD 50, Spe 130). When a multi-strike physical move breaks
  an intact Ice Face, strike 1 deals 0 and the remaining strikes hit Noice Face, with
  everything but the form carried over. `speed.first` and order-dependent power still
  use the intact form's Speed, since the order is settled before the hit;
  `speed.defenderAfterMove` and `firstAfterMove` use the Noice Face Speed. `defender`
  describes the Pokemon before the hit. A Download boost that the form change would
  flip is refused.
- **Speed after the move.** `speed.defenderAfterMove` and `firstAfterMove` appear when a
  connecting move changes a Speed stage or breaks an Ice Face. Modelled stage changes are the
  moves that always lower the target's Speed (Icy Wind, Bulldoze, Rock Tomb, Low Sweep, ...),
  Max Strike (target -1) and Max Airstream (user +1, reported as `speed.attackerAfterMove`),
  including Clear Body and its equivalents, Contrary, Simple and Mold Breaker. Shield Dust and
  Sheer Force do not stop the Max Moves' effects. Parental Bond applies the target's stage change
  once per strike, so twice wherever the move strikes twice (not for spread moves with several
  targets). When its first strike breaks an intact Disguise or Ice Face, the Speeds after a
  Speed-lowering move are left out and disclosed instead.
  `firstAfterMove` is left out, and `assumptions` names the cause, when something else can
  change a Speed or force a switch: moves that change the user's own Speed (Flame Charge,
  Trailblaze, Rapid Spin, Scale Shot, Aqua Step, Hammer Arm, Ice Hammer, V-create, ...), weather
  and terrain moves (Max Geyser, Max Flare, Max Lightning, Ice Spinner, ...), possible paralysis
  (Nuzzle, Body Slam, ...), item removal (Knock Off, Thief, ...), switching moves (U-turn, Dragon
  Tail, ...), G-Max Foam Burst, and reactive abilities and items. `defenderAfterMove` is left out
  too when the target's Speed is the uncertain one; that includes Max Hailstorm, whose hail can
  restore the Ice Face. The turn order before the move is not affected.
- **Reactive abilities and items** are never modelled, only disclosed, and that also happens for
  hits that have no post-move Speeds to report:
  - Inactive Unburden on either side while its holder has any item, in Magic Room too. Which hits
    use up or remove an item is not modelled.
  - Mirror Herb and Opportunist when the other side's Speed can rise (Max Airstream, Flame Charge,
    or Contrary turning a drop into a boost).
  - Weak Armor, Rattled, Steam Engine, Motor Drive (when it absorbs the move), Anger Shell, Gooey,
    Cotton Down, and Mirror Armor when it reflects a Speed drop.
  - White Herb, Salac Berry, Eject Button, Eject Pack, Red Card, Emergency Exit and Wimp Out.

  A Speed drop is resolved in the games' order: Covert Cloak, Shield Dust and Sheer Force remove the
  secondary effect; Contrary or Simple changes its stages; Clear Amulet stops what is still a drop;
  Clear Body, Mirror Armor and the like come last. So Clear Amulet does not stop the boost that
  Contrary makes of a drop, and leaves Mirror Armor nothing to reflect. A stopped drop is not reported.
- **Rivalry** needs both genders, but only when the attacker has it and it is not suppressed.
- **Spicy Spray** burns on every strike, so multi-strike physical moves into it are
  refused unless the attacker cannot be burned: it already has a status, is Fire-type
  (after Terastallization), has Thermal Exchange, Water Veil, Water Bubble, Purifying
  Salt or Comatose in effect, or is grounded on Misty Terrain. Other protection (Leaf
  Guard, Safeguard, ...) is not recognised and stays refused.
- **Neutralizing Gas** is applied before entry effects, Speed abilities and the
  construction of the move, so a suppressed ability changes neither the Max Move (Pixilate)
  nor the default number of strikes (Skill Link). An explicit `move.hits` is kept.
  Ability Shield prevents the suppression, except in Magic Room.
- **Dynamax** floors current and maximum HP alike, ignores Choice Scarf and turns
  status moves into Max Guard. A protected Dynamaxed target is behind Max Guard,
  which also stops Max Moves.
- **Dragon Darts** strikes each target once in Doubles, twice in Singles or with
  `hitsSingleTarget`; `hits` overrides both. It remains a two-strike move in every case, so
  a single dart gets neither the 60 BP Terastallization floor nor a Parental Bond strike.
- **Fixed damage** (Super Fang, Nature's Madness, Ruination, Endeavor, Seismic Toss,
  Night Shade, Sonic Boom, Dragon Rage, Final Gambit) respects immunities. Other
  moves without a power model (Counter, OHKO moves, Beat Up, ...) are refused, so a
  successful 0 means immunity, protection or failure.

```bash
cd tools/calc-bundler && npm run build:champions && npm run build:gen69   # regenerate; rebuild twice and compare sha256sum
node tools/calc-bundler/test_champions_and_gen69.js                       # fast check of the shipped artifacts
```

`native/tests/test_js_calc_modern.c` runs both bundles through the production
engine, including ruleset isolation. Both checks are part of `calc_test()`.

## Scope

This suite establishes calculator execution and regression coverage for the
input contract and vanilla Gen III rules. It does **not** establish H&S 2.0.5
compatibility: those fixtures need the hack's own species/move/item data and
belong to issue #9. `gen8_generic_engine_smoke` is generic engine coverage, not
H&S coverage.

## Which ruleset is sent, and why (`gen` is not a default)

`CalcCapabilityPolicy` decides the `gen` value that
`app/src/main/java/com/dualdex/calculator/CalcRequestBoundary.kt` authorises, and
`CalcCapabilityPolicyTest` asserts it. Two of these fixtures exist specifically to
pin that decision and the silent-degradation and exact-match input contracts around it:

- `gen3_crit_doubles_the_attack_form` pins the ×2 critical-hit multiplier. Heart
  & Soul 2.0.5 deliberately keeps this at its Generation III value
  (`B_CRIT_MULTIPLIER == GEN_3` in the pinned upstream source), so the modern
  pipeline's ×1.5 would understate every critical hit in both supported builds.
- `gen3_unmodelled_ability_is_silently_ignored` is a deliberate negative
  fixture: an ability the ADV pipeline does not model returns an unmodified
  number with no error. That is why `CalcCapabilityPolicy` carries an explicit
  ability whitelist instead of passing ability names through, and why anything
  outside it is refused or downgraded rather than reported as verified.
- `gen3_rain_halves_a_fire_attack` and `gen3_lowercase_rain_is_ignored_by_the_engine`
  pin that weather is an **exact-match** input: the canonical spelling halves a
  Fire attack while `"rain"` is silently read as no weather at all. The capability
  policy therefore rewrites an accepted spelling to its canonical form before
  authorising a request, rather than validating leniently and forwarding verbatim.

The full ruleset decision, the per-mechanic capability matrix for H&S 2.0.5, and the
individual behaviours the ADV pipeline is *demonstrated* to share with that hack are
documented in [HNS_2_0_5_CALCULATOR_CAPABILITY.md](HNS_2_0_5_CALCULATOR_CAPABILITY.md).
That document also records why a resolving H&S name is evidence of identity only, and
not of the engine computing from H&S data.
