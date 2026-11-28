# DualDex Early Access Plan (`0.9.0-beta.1`)

**Status: planning document, reconciled against `main` @ `2b0507d` (2026-11-28; Wave 1 PR #215 @ `a59e668`, Wave 2 PR #216 @ `0683edc`, Wave 3 PR #217 @ `2b0507d`).**

`0.9.0-beta.1` has **not** been cut or shipped. DualDex is still pre-beta
(`versionName = 0.9.0-dev`, `versionCode = 1`). This document is the single
source of truth for what the first Early Access build promises, what has landed
on `main` through Waves 1–3, what remains held or deferred, and how the
release gates fit together.

- Release gates and per-item checkboxes: [RELEASE_CHECKLIST.md](../RELEASE_CHECKLIST.md)
- User-facing description: [README.md](../README.md)
- H&S capability boundary: [HNS_ISSUE_40_CLOSURE_AUDIT.md](HNS_ISSUE_40_CLOSURE_AUDIT.md)
- Unbound calculator posture: [UNBOUND_CALCULATOR_PLAN.md](UNBOUND_CALCULATOR_PLAN.md), [UNBOUND_DAMAGE_ORACLE.md](UNBOUND_DAMAGE_ORACLE.md)
- ROM onboarding pipeline: [ROM_COMPATIBILITY_PIPELINE.md](ROM_COMPATIBILITY_PIPELINE.md)
- RetroAchievements integration: [RETROACHIEVEMENTS.md](RETROACHIEVEMENTS.md)

---

## 1. What is already done on `main`

Verified by code, tests, committed evidence, or merged PRs on `main` (`2b0507d`).

| Area | State | Key references |
|---|---|---|
| Exact Heart & Soul 2.0.5 core integration | **Done.** Exact `Release-v2.0.5` / `1f42b74`, SHA-256 `edf76ecf…7679b`; party, data, battle lifecycle (`battleStateReadVerified = true`), location/map, bounded calculator; unsupported surfaces fail closed. | PR #167 (calculator freeze), [HNS_ISSUE_40_CLOSURE_AUDIT.md](HNS_ISSUE_40_CLOSURE_AUDIT.md) |
| H&S calculator coverage | **Done (frozen, `ESTIMATED` ceiling).** Verified arithmetic/oracle evidence across 17 slices (422 admitted move IDs, 2,523-scenario oracle corpus); 16/16 frozen evidence hashes enforced by `check_calculator_beta_freeze.py`; production live-session ceiling remains `CalcSupport.ESTIMATED`; only correctness/beta-blocking fixes until after `0.9.0-beta.1`. | [CALCULATOR_BETA_FREEZE.md](CALCULATOR_BETA_FREEZE.md), [HNS_CALCULATOR_FINAL_PREBETA_ACCEPTANCE.md](HNS_CALCULATOR_FINAL_PREBETA_ACCEPTANCE.md) |
| H&S battle UI / move selection | **Done.** DS-style 2×2 move grid; tap-to-select moves with macro evidence; MoveRefused reporting. | PRs #176, #179, #180, [HNS_BATTLE_MOVE_SELECT_EVIDENCE.md](HNS_BATTLE_MOVE_SELECT_EVIDENCE.md) |
| Navigator shell + in-game-style Party slots | **Done.** | PR #171, [NAVIGATOR_DESIGN.md](NAVIGATOR_DESIGN.md), [navigator/](navigator/) |
| `#153` quick wins | **Done.** Smart fast-forward, hotkey chords, frontend launch (`FrontendLaunchActivity`), save sharing (`SaveShareStore`), GitHub Releases updater, 10 save-state slots with thumbnails, status bar, touch overlay, foe-team panel, L2/R2 quick save/load. | PR #172 (`feat/issue-153-quick-wins`), PR #170 (L2/R2) |
| Save safety foundations & auto-resume hardening | **Done.** SHA-256 ROM identity, atomic battery saves, SAF mirror, session identity binding + stale-observation rejection, save-only backup/D2D allowlists, plus Wave 2 preserved auto-resume and battery import/export/migration backup rotation hardening. | PRs #204–#205, #185, PR #216 (`0683edc`), [ROM_SESSION_OBSERVATION_SAFETY.md](ROM_SESSION_OBSERVATION_SAFETY.md), [ANDROID_BACKUP_POLICY.md](ANDROID_BACKUP_POLICY.md) |
| Assistant removal | **Done.** Removed from build/settings; source retained under `disabled/assistant/`. | PR #182 |
| Built-in cheats fail-closed | **Done.** Empty production catalog; custom cheats user-supplied/unverified. | PR #121, [CHEAT_COMPATIBILITY.md](CHEAT_COMPATIBILITY.md) |
| ROM compatibility states | **Done.** Verified / Recognized-Unverified / Unsupported; no arbitrary FireRed fallback for memory reads. | `app/src/main/java/com/dualdex/romhack/RomCompatibility.kt` |
| Pokémon Unbound 2.1.1.1 native reads & calc | **Partial (`ESTIMATED` calc enabled; battle reads disabled).** Party/location/map-name reading, `UnboundDataPack`, exact candidate SHA-256 bound, and Wave 1 `CalcRuleset.UNBOUND_CFRU` Singles ordinary-hit `ESTIMATED` mode (`unbound_calc_bundle.js` + `UnboundCalcInputs.kt`, `UNBOUND_CFRU_SOURCE_APPROXIMATE`, preserving frozen `calc_bundle.js`) enabled. Shipped `unbound.json` keeps `battleStateReadVerified = false` (`mayReadBattleState = false`), so active-battle live-state requests fail closed. | PRs #207–#213, Wave 1 PR #215 (`a59e668`), [UNBOUND_CALCULATOR_PLAN.md](UNBOUND_CALCULATOR_PLAN.md) |
| Unbound damage oracle | **Host-source corpus merged.** Host CFRU damage oracle, 579-case × 16-roll golden corpus, and JS CFRU core (`tools/calc-bundler/unbound-cfru.js`) at host parity; production `ESTIMATED` Singles mode uses `UNBOUND_CFRU_SOURCE_APPROXIMATE`, while exact-ROM table/Thumb oracle parity remains unverified. | [UNBOUND_DAMAGE_ORACLE.md](UNBOUND_DAMAGE_ORACLE.md) |
| **Wave 1:** Declarative `gamedata/` & ROM evidence tooling (`#8`, `#152`) | **Done (code + CI checks).** `gamedata/gen3/*.json` configs + `tools/gamedata/generate_gamedata.py` generating `native/src/gamedata_configs_gen.h`, plus `tools/rom-evidence/rom_identify.py` and `tools/rom-evidence/rom_observe.py`. | Wave 1 PR #215 (`a59e668`), [ROM_COMPATIBILITY_PIPELINE.md](ROM_COMPATIBILITY_PIPELINE.md) |
| **Wave 1:** Nuzlocke, Best Switch, Patcher, Diagnostics & Display Policy | **Done on `main` (pending Thor verification).** Nuzlocke tracker + gravestone Party UI (`NuzlockeTracker`, `NuzlockeStore`, `NuzlockeWriteQueue`), Calc-Driven Best Switch panel (`SwitchAdvisor`, `SwitchAdvisorPresenter`), in-app BPS/UPS ROM patcher (`RomPatcher`, `BpsPatcher`, `UpsPatcher`, `PatchFlow`), `Copy Diagnostics` + `.github/ISSUE_TEMPLATE/*.yml`, and `DisplaySelectionPolicy`. | Wave 1 PR #215 (`a59e668`) |
| **Wave 2:** PC Box Viewer + Send-to-Calc | **Done on `main` (pending Thor verification).** Read-only PC Box reader (`gamedata/` box layouts, `pokemon_reader.c`, `dualdex_jni.c`, `PcBoxModels`, `PcBoxScreenView`) with Send-to-Calc attacker integration. | Wave 2 PR #216 (`0683edc`) |
| **Wave 2:** RetroAchievements (`rcheevos v12.5.0`) | **Done on `main` (pending Thor verification).** Vendored MIT `rcheevos v12.5.0` (`native/rcheevos/`, commit `14331732`), bounds-checked `ra_bridge.c` GBA bus mapping, `RetroAchievementsService`, `AchievementsScreenView`, and `RaHardcorePolicy` enforcement (blocking state loads including preserved auto-resume, cheats, and companion battle inputs). | Wave 2 PR #216 (`0683edc`), [RETROACHIEVEMENTS.md](RETROACHIEVEMENTS.md) |
| **Wave 2:** Family extractors, Tier-B calc & 7 scaffold profiles | **Done on `main` (scaffolds unverified).** CFRU & Expansion extractors (`cfru_extract.py`, `expansion_extract.py`), fail-closed `RuntimeRomTableReader`, `docs/playbooks/`, `CalcRuleset.EXPANSION_TIER_B` & `CalcRuleset.CFRU_TIER_B` (`expansion_tierb_calc_bundle.js` + `TierBCalcInputs.kt`, `ESTIMATED` Singles ordinary-hit), and 7 unverified scaffold profiles (`isVerified: false`, `sha256Hashes: []`). | Wave 2 PR #216 (`0683edc`), `docs/playbooks/` |
| **Wave 3:** R.O.W.E. v2.1.9.1 Experimental integration (`#59`) | **Done on `main` (Experimental, pending Thor verification).** Exact-hash `rowe.json` (`fdf6a69e…4a772d3`), player-only 76-byte native party reader (`PKMN_STORAGE_ROWE_76`) with `held_item_known` / `ivs_evs_known` provenance, `RoweDataPack` + runtime table hydration (unverified base-stat & accuracy/PP offsets withheld), and `EXPANSION_TIER_B` configured with an `ESTIMATED` ceiling (ordinary-hit calculator requests still refuse fail-closed because bundled/hydrated move categories are unverified); `battleStateReadVerified = false` (no enemy/battle/location/PC Box reads). | Wave 3 PR #217 (`2b0507d`), issue #59 |
| **Wave 3:** Runtime ROM hydration & vanilla in-place extractor | **Done on `main`.** `RuntimeRomPackHydrator` + `RuntimeRomDataPack` (atomic session-scoped hydration, ROM-row vs. National Dex domain separation across Party/Battle/Switch Advisor/PC Box/Pokédex), `tools/rom-evidence/vanilla_inplace_extract.py` (including retail `{POKEBLOCK} CASE` / `{PK}{MN}` tokens), and `docs/playbooks/vanilla_inplace.md`. | Wave 3 PR #217 (`2b0507d`) |
| **Wave 3:** 4bpp ROM Icon Decoder & Live Pokédex (`#154` #3) | **Done on `main` (pending Thor verification; production icons use fallback artwork).** Clean-room runtime 4bpp GBA icon decoder (`RomIconDecoder`, `RomIconCache` with generation-safe invalidation; production sessions currently supply no verified icon-table layout for FireRed/Emerald and render fallback artwork), native anti-cheat-verified Pokédex bitfield reader (`pokemon_reader.c` + `LibretroCoreCoordinator.isPokedexLayoutVerified`), and `PokedexScreenView` (with verified base-stat gating and spoiler-safe filtering). | Wave 3 PR #217 (`2b0507d`), issue #154 |
| **Wave 3:** mGBA core binary deduplication (`#19`) | **Done on `main` (CI-enforced).** Duplicate packaged mGBA shared libraries removed, provenance documented in [MGBA_CORE_PROVENANCE.md](MGBA_CORE_PROVENANCE.md), and enforced by `tools/ci/check_native_core_packaging.py` in `./ci.sh test`. | Wave 3 PR #217 (`2b0507d`), issue #19 |
| Targeted Thor validation (`#168`) | **HOLD (not an RC gate sign-off).** Initial Thor gate ([THOR_HARDWARE_ACCEPTANCE.md](THOR_HARDWARE_ACCEPTANCE.md), `#168`) remains **HOLD** with outstanding §5 matrix rows/subchecks and the continuous `>= 60`-minute soak (`F1`) open. Subsequent Oct 15 targeted ~37-minute mixed session passed selected normal/4× pacing and save/ROM-switch checks ([ROM_SESSION_HARDWARE_ACCEPTANCE.md](ROM_SESSION_HARDWARE_ACCEPTANCE.md)); `F1` soak and cloud/D2D restore remain `NOT_RUN`. | [THOR_HARDWARE_ACCEPTANCE.md](THOR_HARDWARE_ACCEPTANCE.md), [ROM_SESSION_HARDWARE_ACCEPTANCE.md](ROM_SESSION_HARDWARE_ACCEPTANCE.md) |

Nothing above implies that unrun AYN Thor hardware checks, signing-key
generation, tester rings, or a published APK have happened. Those remain open
gates in the release checklist.

---

## 2. What `0.9.0-beta.1` must contain

The beta promise stays narrow: reliable GBA emulation on the AYN Thor, protected
saves, and trustworthy live companion data for an explicitly verified ROM list.

### Included ROMs (owner-approved)

| ROM | Requirement for `0.9.0-beta.1` | Current state |
|---|---|---|
| Exact Vanilla FireRed (rev 0/1) | Regression baseline; party/location + Gen 3 calculator (battle-state reads disabled on shipped profile) | Verified profile, merged, tested; native layout evidence exists (`CONFIG_FIRERED`), while shipped `vanilla_firered.json` sets `battleStateReadVerified = false` (`mayReadBattleState = false`) |
| Exact Vanilla Emerald | Regression baseline; party/location + Gen 3 calculator (battle-state reads disabled on shipped profile) | Verified profile, merged, tested; native layout evidence exists (`CONFIG_EMERALD`), while shipped `vanilla_emerald.json` sets `battleStateReadVerified = false` (`mayReadBattleState = false`) |
| Exact Heart & Soul 2.0.5 | Full supported companion contract (live + `ESTIMATED` bounded calculator) | Complete; frozen (`ESTIMATED` calc ceiling with verified arithmetic/oracle evidence, 16/16 frozen hashes); Thor hardware gate (`#168` / `F1` soak) remains **HOLD** per [THOR_HARDWARE_ACCEPTANCE.md](THOR_HARDWARE_ACCEPTANCE.md) |
| Exact Pokémon Unbound 2.1.1.1 | Live party/location/map-name reads + `ESTIMATED` Singles ordinary-hit calculator (or explicit exact-ROM deferral) | Party/location/map-name reader merged; `ESTIMATED` Singles calculator enabled behind exact-hash gate (`UNBOUND_CFRU_SOURCE_APPROXIMATE`); `battleStateReadVerified = false` disables live battle-state reads on shipped `unbound.json` |

Every supported ROM must be documented with its exact SHA-256, and unsupported
or unverified builds must degrade to emulation-only rather than confident
guesses.

### Required before the RC cut

1. Confirm Unbound's `0.9.0-beta.1` scope (`ESTIMATED` Singles ordinary-hit
   mode with `battleStateReadVerified = false` / live battle-state reads
   disabled and documented as `UNBOUND_CFRU_SOURCE_APPROXIMATE`), or complete
   exact-ROM verification before enabling battle-state reads.
2. Complete the general pre-beta blockers: save recovery paths, ROM switching
   edge cases, cheat gating, controller shortcuts, on-device diagnostics and
   Wave 1/Wave 2 Thor smoke checks, signing, and ring testing (see the release
   checklist).
3. Close the [THOR_HARDWARE_ACCEPTANCE.md](THOR_HARDWARE_ACCEPTANCE.md) **HOLD**
   disposition (`#168`) — complete all outstanding §5 matrix rows/subchecks and
   the continuous `>= 60`-minute real-play soak (`F1`) — plus the
   disposable-device cloud/D2D restore checks that are currently **NOT_RUN**.
4. Generate the permanent production signing key and cut
   `0.9.0-beta.1-rc1` → `0.9.0-beta.1`.

### Deferred / Held out of `0.9.0-beta.1`

| Deferred / held item | Reason | Tracked |
|---|---|---|
| R.O.W.E. (`#59`) | **Experimental Wave 3 integration merged on `main` (`2b0507d`), not a `0.9.0-beta.1` blocker.** Exact-hash `rowe.json` for R.O.W.E. v2.1.9.1 Experimental (`fdf6a69e…4a772d3`) with player-only 76-byte native party reads (`PKMN_STORAGE_ROWE_76`), explicit `held_item_known`/`ivs_evs_known` unavailability reporting, `RoweDataPack` + runtime table hydration, and `EXPANSION_TIER_B` configured with an `ESTIMATED` ceiling (ordinary-hit damage calculations still refuse fail-closed until verified move categories are available); `battleStateReadVerified = false` (no enemy/battle/location/PC box reads) and Thor hardware verification remain open. | Experimental Wave 3 (PR #217), issue #59 |
| Quota-Aware Cloud Backup (`#186`, `#194`, Draft PR #188) | Held for real-GMS retention verification. PR #185 D2D/cloud allowlists, local atomic saves, and save sharing already cover sideloaded Early Access needs. | Held / Post-beta, Draft PR #188, [ANDROID_CLOUD_BACKUP_DESIGN.md](ANDROID_CLOUD_BACKUP_DESIGN.md) |
| Unverified scaffold profiles (Wave 2 + `radical_red.json`) | Seven Wave 2 scaffold profiles (`emerald_imperium`, `emerald_kaizo`, `emerald_legacy`, `emerald_seaglass`, `gs_chronicles`, `pokemon_lazarus`, `pokemon_odyssey`) and `radical_red.json` have `isVerified: false` and empty `sha256Hashes`. They degrade to `RECOGNIZED_UNVERIFIED` / emulation-only until exact hashes and memory layouts are verified. | Post-beta / Tier B onboarding |

**Ghost Grey note:** `ghost_grey.json` stays present but unverified
(`isVerified: false`, no hashes). Do **not** claim Ghost Grey support until the
author's opt-out position is confirmed and exact evidence exists.

---

## 3. Tier A / Tier B compatibility model

The tiered model is what lets the beta stay small while the compatibility
architecture scales to many hacks.

| Tier | Definition | Beta treatment | Current members |
|---|---|---|---|
| **Tier A — Verified Live + Exact Calc** | Exact hash verified, memory layout verified, and a source/oracle-verified `VERIFIED` damage calculator (or a documented, fail-closed calculator refusal) | Advertised as supported | FireRed and Emerald for manual/party Gen 3 calc (noting shipped profiles set `battleStateReadVerified = false` / `mayReadBattleState = false`); H&S/Unbound only if promoted |
| **Tier B — Verified Live + Estimated Calc** | Exact hash verified + verified memory layout, with `CalcSupport.ESTIMATED` (or a documented refusal) for damage numbers | Can be advertised after privacy/hardening gates; results labelled approximate | H&S 2.0.5 (`ESTIMATED` live-session ceiling per [HNS_CALCULATOR_FINAL_PREBETA_ACCEPTANCE.md](HNS_CALCULATOR_FINAL_PREBETA_ACCEPTANCE.md)); Unbound 2.1.1.1 (`ESTIMATED` Singles ordinary-hit mode enabled, `battleStateReadVerified = false`); future verified hacks using `EXPANSION_TIER_B` / `CFRU_TIER_B` |

Rules that keep the tiers honest:

- Tier B never publishes a number as `VERIFIED`; the ceiling caps at
  `CalcSupport.ESTIMATED` and the UI labels it approximate.
- A tier assignment requires an exact SHA-256 match; name/header recognition
  alone stays `RECOGNIZED_UNVERIFIED` (emulation only).
- Any hack promoted to Tier A must ship its oracle corpus and golden tests.

Reference implementation: `app/src/main/java/com/dualdex/calculator/CalcCapabilityPolicy.kt`.

---

## 4. Wave 1–3 tracks (code landed; hardware gate preserved)

These differentiator tracks landed across Wave 1 (PR #215 @ `a59e668`),
Wave 2 (PR #216 @ `0683edc`), and Wave 3 (PR #217 @ `2b0507d`). None of them
waive the `0.9.0-beta.1` hardware or signing gates: each ships in the beta only
once Thor-verified before the RC cut.

| Track | Scope | Current status on `main` (`2b0507d`) |
|---|---|---|
| Declarative `gamedata/` + `#8` / `#152` | Profile-driven native reader (`generate_gamedata.py`), `rom_identify.py`, `rom_observe.py` | **Merged (Wave 1, PR #215)**; host tests in `./ci.sh` |
| Nuzlocke Tracker | Companion tracker for encounters, catches, deaths + gravestone Party UI | **Merged (Wave 1, PR #215)**; unit-tested, pending Thor verification |
| Calc-Driven Best Switch Panel | Uses the verified/bounded calculator to suggest switches in Battle Console | **Merged (Wave 1, PR #215)**; unit-tested, pending Thor verification |
| In-App BPS/UPS Auto-Patcher | Patch a base ROM in-app to a supported hack build | **Merged (Wave 1, PR #215)**; unit-tested, pending Thor verification |
| Diagnostics + Multi-Handheld Display Fix | `Copy Diagnostics`, GitHub issue templates, non-Thor display selection policy | **Merged (Wave 1, PR #215)**; unit-tested, pending Thor verification |
| PC Box Viewer + Send-to-Calc | Read-only PC Box viewer (`PcBoxScreenView`) and Send-to-Calc attacker integration | **Merged (Wave 2, PR #216)**; unit-tested, pending Thor verification |
| RetroAchievements (`rcheevos v12.5.0`) | Vendored MIT client, Hardcore enforcement, preserved auto-resume | **Merged (Wave 2, PR #216)**; native + Kotlin tested, pending Thor verification |
| Family Extractors + Tier-B Calc + Scaffolds | `cfru_extract.py`, `expansion_extract.py`, `RuntimeRomTableReader`, `EXPANSION_TIER_B` / `CFRU_TIER_B`, 7 unverified scaffolds | **Merged (Wave 2, PR #216)**; scaffolds remain `isVerified: false` |
| R.O.W.E. v2.1.9.1 Experimental (`#59`) | Player-only 76-byte native reader, `RoweDataPack`, runtime hydration, `EXPANSION_TIER_B` ceiling (calc refuses fail-closed while move categories are unverified) | **Merged (Wave 3, PR #217)**; unit + native tested, pending Thor verification |
| Runtime ROM Hydration + Vanilla In-Place Extractor | `RuntimeRomPackHydrator`, `RuntimeRomDataPack`, `vanilla_inplace_extract.py` | **Merged (Wave 3, PR #217)**; host + Kotlin tested |
| 4bpp ROM Icon Decoder & Live Pokédex (`#154` #3) | Clean-room `RomIconDecoder` / `RomIconCache` (production currently uses fallback artwork pending verified icon-table layouts), native Pokédex reader, `PokedexScreenView` | **Merged (Wave 3, PR #217)**; native + Kotlin tested, pending Thor verification |
| mGBA Core Deduplication (`#19`) | Removed duplicate `mgba_libretro.so` (retaining canonical `libmgba_libretro.so` across `arm64-v8a` and `x86_64`), added provenance doc + CI packaging guard | **Merged (Wave 3, PR #217)**; CI-enforced (`#19` complete) |

---

## 5. Remaining post-beta backlog

With Waves 1–3 landed on `main` (`2b0507d`), the remaining post-`0.9.0-beta.1`
and Wave 4 backlog focuses on:

1. **Wave 4 companion features (`#154` / `#155`):** Hint-first spoiler-safe Guide tab, Live Bag & Trainer Card views, Ring-buffer Rewind (RA Hardcore-gated) & pitch-steady Fast-Forward audio, expanded vanilla Touch Battle Controls, and runtime-extracted Region Map upgrade.
2. **Quota-Aware Cloud Backup (`#186`/`#194`, Draft PR #188)** held until
   real-GMS retention verification passes on a disposable Android device.
3. **Verifying & onboarding Tier-B hacks** on top of the Wave 2–3 CFRU /
   pokeemerald-expansion / vanilla-inplace extractors, `RuntimeRomPackHydrator`,
   and Tier-B calculator rulesets (promoting the 7 scaffold profiles + `radical_red`
   as exact-ROM evidence is captured, and deepening R.O.W.E. base-stat/move/battle
   evidence).
4. **Calculator freeze lifted** by the owner after `0.9.0-beta.1`; new mechanic
   coverage resumes per the exception rules in [CALCULATOR_BETA_FREEZE.md](CALCULATOR_BETA_FREEZE.md).
5. **Single-screen Android layouts** and Play Store readiness.

---

## 6. Execution matrix

| Workstream | `0.9.0-beta.1` | Waves 1–3 status (`2b0507d`) | Post-beta |
|---|---|---|---|
| Heart & Soul 2.0.5 | Complete, frozen (`ESTIMATED` calc ceiling, 16/16 frozen hashes); Thor gate (`#168` / `F1`) **HOLD** | Frozen (unchanged) | Freeze lifted by owner after release |
| Unbound 2.1.1.1 | `ESTIMATED` Singles calc enabled (`unbound_calc_bundle.js`); `battleStateReadVerified = false` | Wave 1 moved calc into `unbound_calc_bundle.js`; Wave 3 fixed National Dex lookup | Exact-ROM verification / Tier A promotion |
| FireRed / Emerald | Verify at RC time (`battleStateReadVerified = false` on shipped profiles) | `gamedata/` configs, box layouts, Live Pokédex, `RomIconDecoder` (production uses fallback icons pending verified table layouts), vanilla in-place extractor | Keep as regression baselines |
| R.O.W.E. (`#59`) | **Experimental / non-blocker** | **Merged (Wave 3, PR #217)** — player-only 76-byte reader + hydration | Verify base stats, move splits, and enemy/battle reads |
| Cloud Backup (`#186`/`#194`, Draft PR #188) | **Held** (real-GMS retention unverified) | — | Resumes once real-GMS retention verified |
| `gamedata/` + `#8` / `#152` + Extractors + Hydration | Active foundation | **Merged (Waves 1–3)** | Continues for new ROM onboarding |
| Nuzlocke / Best Switch / Patcher / Diagnostics | Optional (ship if Thor-verified) | **Merged (Wave 1, PR #215)**; Thor check open | Continues |
| PC Box Viewer / RetroAchievements / Tier-B Calc | Optional (ship if Thor-verified) | **Merged (Wave 2, PR #216)**; Thor check open | Tier-B scaffold verification continues |
| `RomIconDecoder` / Live Pokédex / mGBA Core Dedup (`#19`) | Optional (`#19` complete) | **Merged (Wave 3, PR #217)**; production icons use fallback pending table layouts; Pokédex pending Thor check | Continues |
| 7 Scaffold Profiles + `radical_red` + `ghost_grey` | **Unverified** (emulation-only) | Scaffolds merged (`isVerified: false`) | Verify exact hashes/layouts (or confirm Ghost Grey opt-out) |
| Thor soak (`#168` / `F1` / §5 **HOLD**), signing, rings | **Required** | **HOLD** (open) | — |
