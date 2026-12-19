# DualDex Early Access Plan (`0.9.0-beta.1`)

**Status: planning document, reconciled against `main` @ `7d13aaa` (2026-11-28; Wave 1 PR #215 @ `a59e668`, Wave 2 PR #216 @ `0683edc`, Wave 3 PR #217 @ `2b0507d`, Wave 4 PR #219 @ `e218316`, Wave 5 PRs #221 @ `fcda719`, #222 @ `bc42c2b`, #220 @ `c470c08`, #223 @ `7d13aaa`, plus PR 5 About/Privacy/Docs).**

`0.9.0-beta.1` has **not** been cut or shipped. DualDex is still pre-beta
(`versionName = 0.9.0-dev`, `versionCode = 1`). This document is the single
source of truth for what the first Early Access build promises, what has landed
on `main` through Waves 1–5, what remains held or deferred, and how the
release gates fit together.

- Release gates and per-item checkboxes: [RELEASE_CHECKLIST.md](../RELEASE_CHECKLIST.md)
- User-facing description, sideloading install & FAQ: [README.md](../README.md)
- Privacy policy: [PRIVACY_POLICY.md](PRIVACY_POLICY.md)
- H&S capability boundary: [HNS_ISSUE_40_CLOSURE_AUDIT.md](HNS_ISSUE_40_CLOSURE_AUDIT.md)
- Unbound calculator posture: [UNBOUND_CALCULATOR_PLAN.md](UNBOUND_CALCULATOR_PLAN.md), [UNBOUND_DAMAGE_ORACLE.md](UNBOUND_DAMAGE_ORACLE.md)
- ROM onboarding pipeline: [ROM_COMPATIBILITY_PIPELINE.md](ROM_COMPATIBILITY_PIPELINE.md)
- RetroAchievements integration: [RETROACHIEVEMENTS.md](RETROACHIEVEMENTS.md)

---

## 1. What is already done on `main`

Verified by code, tests, committed evidence, or merged PRs on `main` (`7d13aaa`, plus PR 5 About/Privacy/Docs).

| Area | State | Key references |
|---|---|---|
| Exact Heart & Soul 2.0.5 core integration | **Done.** Exact `Release-v2.0.5` / `1f42b74`, SHA-256 `edf76ecf…7679b`; party, data, battle lifecycle (`battleStateReadVerified = true`), location/map, bounded calculator; unsupported surfaces fail closed. | PR #167 (calculator freeze), [HNS_ISSUE_40_CLOSURE_AUDIT.md](HNS_ISSUE_40_CLOSURE_AUDIT.md) |
| H&S calculator coverage | **Pre-beta baseline done; freeze lifted early by owner waiver (2026-12-17, `ESTIMATED` ceiling).** Verified arithmetic/oracle evidence across 17 pre-beta slices (422 admitted move IDs, 2,523-scenario oracle corpus); 422-move baseline enforced monotonically (`HnsCalculatorBetaFreezeGuardTest`) and 14 immutable pre-beta evidence hashes (incl. `corpus.json`) locked by `check_calculator_beta_freeze.py`; production live-session ceiling remains `CalcSupport.ESTIMATED`; bounded source-audited post-beta backlog work unblocked by owner waiver (`state: "lifted-by-owner"`). | [CALCULATOR_BETA_FREEZE.md](CALCULATOR_BETA_FREEZE.md), [HNS_CALCULATOR_FINAL_PREBETA_ACCEPTANCE.md](HNS_CALCULATOR_FINAL_PREBETA_ACCEPTANCE.md) |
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
| **Wave 3–4:** R.O.W.E. v2.1.9.1 integration (`#59`) | **Implemented (pending Thor verification).** Exact-hash `rowe.json` (`fdf6a69e…4a772d3`), 76-byte native player & enemy party reader (`PKMN_STORAGE_ROWE_76`), 96-byte `gBattleMons` + Singles wild/trainer live battle & read-only Battle UI/cursors (`battleStateReadVerified = true`, `battleUiVerified = true`, `interactiveControlsVerified = false`), `SaveBlock1` location, `21 × 30 × 52`-byte PC Box reader, and ROM-verified `RoweBaseStatsTable`/`RoweMoveMetaTable` powering `EXPANSION_TIER_B` (`ESTIMATED` Singles ordinary-hit; Doubles and adaptive `split == 3` moves remain fail-closed). | Wave 3 PR #217 / #242, Wave 4, issue #59 |
| **Wave 3:** Runtime ROM hydration & vanilla in-place extractor | **Done on `main`.** `RuntimeRomPackHydrator` + `RuntimeRomDataPack` (atomic session-scoped hydration, ROM-row vs. National Dex domain separation across Party/Battle/Switch Advisor/PC Box/Pokédex), `tools/rom-evidence/vanilla_inplace_extract.py` (including retail `{POKEBLOCK} CASE` / `{PK}{MN}` tokens), and `docs/playbooks/vanilla_inplace.md`. | Wave 3 PR #217 (`2b0507d`) |
| **Wave 3:** 4bpp ROM Icon Decoder & Live Pokédex (`#154` #3) | **Done on `main` (pending Thor verification; production icons use fallback artwork).** Clean-room runtime 4bpp GBA icon decoder (`RomIconDecoder`, `RomIconCache` with generation-safe invalidation; production sessions currently supply no verified icon-table layout for FireRed/Emerald and render fallback artwork), native anti-cheat-verified Pokédex bitfield reader (`pokemon_reader.c` + `LibretroCoreCoordinator.isPokedexLayoutVerified`), and `PokedexScreenView` (with verified base-stat gating and spoiler-safe filtering). | Wave 3 PR #217 (`2b0507d`), issue #154 |
| **Wave 3:** mGBA core binary deduplication (`#19`) | **Done on `main` (CI-enforced).** Duplicate packaged mGBA shared libraries removed, provenance documented in [MGBA_CORE_PROVENANCE.md](MGBA_CORE_PROVENANCE.md), and enforced by `tools/ci/check_native_core_packaging.py` in `./ci.sh test`. | Wave 3 PR #217 (`2b0507d`), issue #19 |
| **Wave 4:** Bag & Trainer Card, Guide, Rewind/WSOLA Audio, Vanilla Touch Battle, Region Map | **Done on `main` (pending Thor verification).** Live Bag & Trainer Card (`pokemon_reader.c`, `dualdex_jni.c`), hint-first spoiler-safe Guide tab (`GuideEngine`, `GuideScreenView`), `RewindBuffer` & `PitchSteadyAudioProcessor` (WSOLA FF audio), `VanillaTouchBattleController` (normalize-then-walk), and clean-room LZ77 `RomRegionMapExtractor`. Note: shipped `vanilla_firered.json` and `vanilla_emerald.json` still set `battleStateReadVerified = false`, so vanilla touch battle controls remain fail-closed until exact ROM battle-UI offsets are verified. | Wave 4 PR #219 (`e218316`), issues #154 / #155 |
| **Wave 5 (#221):** GBA Pixel-Grid Party Tab & Clean-Room Pixel Chrome (`#151`, `#154`) | **Done on `main` (pending Thor visual verification & optional ROM-art phase 2).** `PartyScreenView.kt` / `PartySlotModel` / `PartySlotView.kt` and clean-room procedural `PixelChrome.kt` / `PixelChromeDrawables.kt` / `DualDexTheme.kt` / `DualDexComponents.kt` (`#178`-safe). | Wave 5 PR #221 (`fcda719`) |
| **Wave 5 (#222):** Dedicated Emulator Thread & Command Queue (`#5`) | **Done on `main` (pending Thor long-soak hardware gate).** Single-owner `EmulatorThreadExecutor` (`"DualDexEmuCore"`) and serialized command queue in `LibretroCoreCoordinator.kt` with mutex-guarded framebuffer & audio snapshot reads that bypass the command queue (`EmulatorSurfaceView.kt`, `libretro_host.c`) and stress tests (`EmulatorThreadCommandQueueTest.kt`). | Wave 5 PR #222 (`bc42c2b`), issue #5 |
| **Wave 5 (#220):** Beta Hardening (`#14`, `#75`, Diagnostics, Docs WebView) | **Done on `main` (pending Thor verification).** `CoreProvenance.kt` + `ci.sh` stripped APK SHA-256 verification and safe ROM title in `DiagnosticsFormatter`; reconciled `ControllerMappingSummary` (`X/Y -> Turbo A/Turbo B (mGBA core)`, dual-trigger `HoldSpeedState`); `#75` emulator-neutral `Import .sav` / `Import Battery Save (.sav)` wording, pre-staged `Export / Backup All Saves` ZIP (`SaveBackupExporter` with `SecureDirectoryStream` + `manifest.json`), `StorageSchemaMigration` v1 + read-only downgrade guard, `UserFacingErrorMapper`, serialized `SaveShareStore`; and `OfflineGuideContent` / `DocsWebViewPolicy` hardening (`DocsScreenView.kt`). | Wave 5 PR #220 (`c470c08`), issues #14, #75 |
| **Wave 5 (#223):** Production Wiring for Rewind & Vanilla Touch Battle | **Done on `main` (pending Thor verification).** `RewindBuffer` wired on the emulator thread (Settings toggle, hotkey `Select + L1` / `L2` / `Off`, `L2TriggerPressTracker` + `HoldSpeedState`, `RewindPreferenceSynchronizer`, Hardcore enforcement clearing rewind history) and `VanillaTouchBattleController` wired into `BattleConsoleScreenView` / `CompanionViewModel` (atomic locked write revalidation under `interactivePolicyLock`, tri-state `BattlePresence` Run feedback; shipped `vanilla_firered.json` / `vanilla_emerald.json` stay fail-closed with `battleStateReadVerified = false`). | Wave 5 PR #223 (`7d13aaa`) |
| **Wave 5 (PR 5):** In-App `#178`-Safe About Section, Privacy Policy & Docs Reconciliation | **Done in this PR.** Pure-JVM `AboutSectionSummary` + inline Settings About card (version, mGBA core attribution, MIT/MPL-2.0 notices, inline offline privacy summary, strict `https://` action links), `docs/PRIVACY_POLICY.md`, sideloading install & FAQ/troubleshooting in `README.md`, and Wave 4–5 doc/audit reconciliation. | PR 5 (`w5-about-docs`), [PRIVACY_POLICY.md](PRIVACY_POLICY.md) |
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
| Exact Heart & Soul 2.0.5 | Full supported companion contract (live + `ESTIMATED` bounded calculator) | Complete; pre-beta freeze lifted early by owner waiver on 2026-12-17 (`ESTIMATED` calc ceiling, 422-move monotonic floor + 14 hash-locked pre-beta evidence artifacts); Thor hardware gate (`#168` / `F1` soak) remains **HOLD** per [THOR_HARDWARE_ACCEPTANCE.md](THOR_HARDWARE_ACCEPTANCE.md) |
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
| R.O.W.E. (`#59`) | **Not a `0.9.0-beta.1` blocker.** Exact-hash `rowe.json` for R.O.W.E. v2.1.9.1 Experimental (`fdf6a69e…4a772d3`) with verified 76-byte player & enemy party decoding, 96-byte `gBattleMons`, `SaveBlock1` location, Singles wild + trainer live battle & read-only Battle UI + cursors (`battleStateReadVerified = true`, `battleUiVerified = true`, `interactiveControlsVerified = false`), `21 × 30 × 52`-byte PC Box storage, and ROM-verified `RoweBaseStatsTable`/`RoweMoveMetaTable` under `EXPANSION_TIER_B` (`ESTIMATED` Singles ordinary-hit; Doubles and interactive battle controls remain fail-closed); Thor hardware verification remains open. | Wave 3 (PR #217/#242) + Wave 4, issue #59 |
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

## 4. Wave 1–5 tracks (code landed; hardware gate preserved)

These differentiator and hardening tracks landed across Wave 1 (PR #215 @ `a59e668`),
Wave 2 (PR #216 @ `0683edc`), Wave 3 (PR #217 @ `2b0507d`), Wave 4 (PR #219 @ `e218316`),
and Wave 5 (PRs #221 @ `fcda719`, #222 @ `bc42c2b`, #220 @ `c470c08`, #223 @ `7d13aaa`,
plus PR 5). None of them waive the `0.9.0-beta.1` hardware or signing gates: each
ships in the beta only once Thor-verified before the RC cut.

| Track | Scope | Current status on `main` (`7d13aaa` + PR 5) |
|---|---|---|
| Declarative `gamedata/` + `#8` / `#152` | Profile-driven native reader (`generate_gamedata.py`), `rom_identify.py`, `rom_observe.py` | **Merged (Wave 1, PR #215)**; host tests in `./ci.sh` |
| Nuzlocke Tracker | Companion tracker for encounters, catches, deaths + gravestone Party UI | **Merged (Wave 1, PR #215)**; unit-tested, pending Thor verification |
| Calc-Driven Best Switch Panel | Uses the verified/bounded calculator to suggest switches in Battle Console | **Merged (Wave 1, PR #215)**; unit-tested, pending Thor verification |
| In-App BPS/UPS Auto-Patcher | Patch a base ROM in-app to a supported hack build | **Merged (Wave 1, PR #215)**; unit-tested, pending Thor verification |
| Diagnostics + Multi-Handheld Display Fix | `Copy Diagnostics`, GitHub issue templates, non-Thor display selection policy | **Merged (Wave 1, PR #215)**; enhanced in Wave 5 PR #220; pending Thor verification |
| PC Box Viewer + Send-to-Calc | Read-only PC Box viewer (`PcBoxScreenView`) and Send-to-Calc attacker integration | **Merged (Wave 2, PR #216)**; unit-tested, pending Thor verification |
| RetroAchievements (`rcheevos v12.5.0`) | Vendored MIT client, Hardcore enforcement, preserved auto-resume | **Merged (Wave 2, PR #216)**; native + Kotlin tested, pending Thor verification |
| Family Extractors + Tier-B Calc + Scaffolds | `cfru_extract.py`, `expansion_extract.py`, `RuntimeRomTableReader`, `EXPANSION_TIER_B` / `CFRU_TIER_B`, 7 unverified scaffolds | **Merged (Wave 2, PR #216)**; scaffolds remain `isVerified: false` |
| R.O.W.E. v2.1.9.1 Experimental (`#59`) | Player-only 76-byte native reader, `RoweDataPack`, runtime hydration, `EXPANSION_TIER_B` ceiling (calc refuses fail-closed while move categories are unverified) | **Merged (Wave 3, PR #217)**; unit + native tested, pending Thor verification |
| Runtime ROM Hydration + Vanilla In-Place Extractor | `RuntimeRomPackHydrator`, `RuntimeRomDataPack`, `vanilla_inplace_extract.py` | **Merged (Wave 3, PR #217)**; host + Kotlin tested |
| 4bpp ROM Icon Decoder & Live Pokédex (`#154` #3) | Clean-room `RomIconDecoder` / `RomIconCache` (production currently uses fallback artwork pending verified icon-table layouts), native Pokédex reader, `PokedexScreenView` | **Merged (Wave 3, PR #217)**; native + Kotlin tested, pending Thor verification |
| mGBA Core Deduplication (`#19`) | Removed duplicate `mgba_libretro.so` (retaining canonical `libmgba_libretro.so` across `arm64-v8a` and `x86_64`), added provenance doc + CI packaging guard | **Merged (Wave 3, PR #217)**; stripped APK digest check added in Wave 5 PR #220 (`#19` complete) |
| Bag & Trainer Card, Guide, Rewind/WSOLA, Vanilla Touch Battle, Region Map | Live Bag & Trainer Card, hint-first `GuideEngine`/`GuideScreenView`, `RewindBuffer`, `PitchSteadyAudioProcessor`, `VanillaTouchBattleController`, `RomRegionMapExtractor` | **Merged (Wave 4, PR #219)**; Rewind & Vanilla Touch Battle wired into production runtime in Wave 5 PR #223 (`vanilla_firered.json` / `vanilla_emerald.json` stay `battleStateReadVerified = false`); pending Thor verification |
| GBA Pixel-Grid Party Tab & Procedural Pixel Chrome (`#151`, `#154`) | `PartyScreenView`, `PartySlotModel`, `PixelChrome`, `DualDexTheme`, `DualDexComponents` (`#178`-safe) | **Merged (Wave 5, PR #221)**; unit-tested; Thor visual verification & optional ROM-art phase 2 open |
| Dedicated Emulator Thread & Command Queue (`#5`) | `EmulatorThreadExecutor` (`"DualDexEmuCore"`), serialized `LibretroCoreCoordinator` queue, snapshot isolation | **Merged (Wave 5, PR #222)**; stress-tested on JVM; Thor long-soak `F1` open |
| Diagnostics, `#14` Controls, `#75` Backup/Schema/Errors, Docs WebView | `CoreProvenance`, `ControllerMappingSummary`, `HoldSpeedState`, `SaveBackupExporter`, `StorageSchemaMigration`, `UserFacingErrorMapper`, `DocsWebViewPolicy`, `OfflineGuideContent` | **Merged (Wave 5, PR #220)**; unit-tested, pending Thor verification |
| In-App About Section, Privacy Policy & Docs Sync | `AboutSectionSummary`, inline `#178`-safe Settings About card, `docs/PRIVACY_POLICY.md`, sideloading/FAQ docs | **This PR (Wave 5 PR 5)**; unit-tested |

---

## 5. Remaining post-beta backlog

With Waves 1–5 landed on `main` (`7d13aaa`, plus PR 5), the remaining post-`0.9.0-beta.1`
backlog focuses on:

1. **Verifying hardware & optional Phase 2 enhancements:** AYN Thor visual verification of Navigator/pixel-grid Party chrome and optional ROM-art phase 2 (`#151`), plus verifying vanilla FireRed/Emerald exact battle-UI offsets before unlocking `battleStateReadVerified = true` on `vanilla_firered.json` / `vanilla_emerald.json`.
2. **Quota-Aware Cloud Backup (`#186`/`#194`, Draft PR #188)** held until
   real-GMS retention verification passes on a disposable Android device.
3. **Verifying & onboarding Tier-B hacks** on top of the Wave 2–3 CFRU /
   pokeemerald-expansion / vanilla-inplace extractors, `RuntimeRomPackHydrator`,
   and Tier-B calculator rulesets (promoting the 7 scaffold profiles + `radical_red`
   as exact-ROM evidence is captured, and deepening R.O.W.E. base-stat/move/battle
   evidence).
4. **Calculator freeze lifted early (2026-12-17 owner waiver):** Although
   `0.9.0-beta.1` has not yet shipped, the project owner explicitly lifted the
   pre-beta freeze (`state: "lifted-by-owner"`) so bounded, source-audited
   move/ability/item backlog work can proceed while monotonically preserving the
   422-move baseline and 14 immutable pre-beta evidence hashes per
   [CALCULATOR_BETA_FREEZE.md](CALCULATOR_BETA_FREEZE.md).
5. **Single-screen Android layouts** and Play Store readiness.

---

## 6. Execution matrix

| Workstream | `0.9.0-beta.1` | Waves 1–5 status (`7d13aaa` + PR 5) | Post-beta |
|---|---|---|---|
| Heart & Soul 2.0.5 | Complete (`ESTIMATED` calc ceiling; freeze lifted early by owner waiver 2026-12-17, 422-move floor + 14 immutable hashes enforced); Thor gate (`#168` / `F1`) **HOLD** | Freeze lifted early by owner (`state: "lifted-by-owner"`, 2026-12-17) | Bounded source-audited move/ability/item backlog work active |
| Unbound 2.1.1.1 | `ESTIMATED` Singles calc enabled (`unbound_calc_bundle.js`); `battleStateReadVerified = false` | Wave 1 moved calc into `unbound_calc_bundle.js`; Wave 3 fixed National Dex lookup | Exact-ROM verification / Tier A promotion |
| FireRed / Emerald | Verify at RC time (`battleStateReadVerified = false` on shipped profiles) | `gamedata/` configs, box layouts, Live Pokédex, `RomIconDecoder` (fallback icons pending table layouts), vanilla in-place extractor, `VanillaTouchBattleController` wired (stays fail-closed until `battleStateReadVerified = true`) | Keep as regression baselines; verify battle-UI offsets |
| R.O.W.E. (`#59`) | **Experimental / non-blocker** | **Merged (Wave 3, PR #217)** — player-only 76-byte reader + hydration | Verify base stats, move splits, and enemy/battle reads |
| Cloud Backup (`#186`/`#194`, Draft PR #188) | **Held** (real-GMS retention unverified) | — | Resumes once real-GMS retention verified |
| `gamedata/` + `#8` / `#152` + Extractors + Hydration | Active foundation | **Merged (Waves 1–3)** | Continues for new ROM onboarding |
| Nuzlocke / Best Switch / Patcher / Diagnostics | Optional (ship if Thor-verified) | **Merged (Wave 1, PR #215)**; hardened in Wave 5 PR #220; Thor check open | Continues |
| PC Box Viewer / RetroAchievements / Tier-B Calc | Optional (ship if Thor-verified) | **Merged (Wave 2, PR #216)**; Thor check open | Tier-B scaffold verification continues |
| `RomIconDecoder` / Live Pokédex / mGBA Core Dedup (`#19`) | Optional (`#19` complete) | **Merged (Wave 3, PR #217)**; stripped APK digest check in Wave 5 PR #220; production icons use fallback pending table layouts; Pokédex pending Thor check | Continues |
| Bag & Trainer Card / Guide / Rewind & WSOLA Audio / Region Map | Optional (ship if Thor-verified) | **Merged (Wave 4, PR #219)**; Rewind wired in Wave 5 PR #223; Thor check open | Continues |
| Pixel-Grid Party Tab / Dedicated Core Thread (`#5`) / `#75` Backup & Schema / About & Privacy | Core stability & polish | **Merged (Wave 5 PRs #221, #222, #220, #223 + PR 5)**; Thor visual/soak checks open | Optional ROM-art phase 2 (`#151`) |
| 7 Scaffold Profiles + `radical_red` + `ghost_grey` | **Unverified** (emulation-only) | Scaffolds merged (`isVerified: false`) | Verify exact hashes/layouts (or confirm Ghost Grey opt-out) |
| Thor soak (`#168` / `F1` / §5 **HOLD**), signing, rings | **Required** | **HOLD** (open) | — |
