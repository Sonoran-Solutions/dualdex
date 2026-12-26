# DualDex Public Beta Task List

This checklist tracks work recommended before a wider public beta, followed by longer-term work for broader Android support and possible Play Store distribution.

> **Planning source of truth:** [docs/EARLY_ACCESS_PLAN.md](docs/EARLY_ACCESS_PLAN.md) holds the `0.9.0-beta.1` scope decision, the Tier A/B compatibility model, and the parallel differentiator matrix. This checklist holds the gates.
>
> **`0.9.0-beta.1` has not been cut or shipped.** Boxes below are checked only when the work is genuinely merged and verified on `main`; unrun AYN Thor hardware checks, human-only signing steps, and tester rings stay open even where related code exists.

## Release Readiness Principles

Before working down the individual tasks, keep the following release-level rules in place. The goal for `0.9.0-beta.1` is not to make DualDex feature-complete; it is to make a narrow set of core promises trustworthy enough for other people to use with real save data.

### Scope and Product Focus

- **H&S calculator feature freeze (lifted early by explicit project-owner waiver on 2026-12-17; `state: "lifted-by-owner"`).**
  - The H&S calculator completed its planned pre-beta feature set (422 admitted move IDs, 2,523-scenario oracle corpus) under PR #167. Although `0.9.0-beta.1` has not yet shipped, the project owner explicitly waived the post-beta precondition on **2026-12-17** so bounded, source-audited move/ability/item backlog work can proceed alongside beta hardening.
  - The 422-move `0.9.0-beta.1` admitted set remains enforced monotonically as a no-regression floor (`HnsCalculatorBetaFreezeGuardTest`), and all 14 immutable pre-beta evidence artifacts (including `corpus.json`) remain SHA-256 hash-locked (`check_calculator_beta_freeze.py`). See [docs/CALCULATOR_BETA_FREEZE.md](docs/CALCULATOR_BETA_FREEZE.md).
  - Every new post-beta move, ability, or item admission still requires source audit against the pinned H&S 2.0.5 commit, oracle/unit evidence, and fail-closed refusal of unmodelled interactions.
  - General beta hardening gates (AYN Thor acceptance, save protection and recovery, presentation verification, controller shortcuts, and release-candidate validation) remain open and unwaived.
- [ ] **Feature-freeze major additions until the beta blockers are complete.**
  - Do not add new major companion features, broad single-screen work, ads, cloud saves, or speculative emulator features during hardening.
  - H&S 2.0.5 retains an `ESTIMATED` live-session calculator ceiling (pre-beta freeze lifted early by owner waiver on 2026-12-17 with the 422-move baseline monotonically preserved); Unbound 2.1.1.1 now has 2-boot-verified live battle reads and read-only Battle UI/cursors (`battleStateReadVerified = true`, `battleUiVerified = true`, `interactiveControlsVerified = false`) alongside production `ESTIMATED` Singles ordinary-hit calculator mode, and remaining compatibility work is either keeping that scoped `ESTIMATED` beta posture documented or completing exact-ROM Thumb oracle verification.
  - **Owner decision:** R.O.W.E. (#59) and quota-aware cloud backup (#186/#194) as a promised feature are deferred to post-beta; neither feature is a beta prerequisite. `DualDexBackupAgent` is nevertheless registered in `AndroidManifest.xml`, so any production release that contains it needs the real-device backup gate under [Android Backups](#android-backups) first.
  - Put other good new ideas into issues/backlog instead of expanding the beta scope.
- [ ] Keep the initial beta promise narrow:
  - Reliable GBA Pokémon emulation on AYN Thor.
  - Protected/recoverable saves.
  - Trustworthy live companion data for a small, explicitly verified set of ROM versions.
- [x] Remove the Assistant from the app build and Settings; the project decided not to use it for now. Its source and tests are retained under `disabled/assistant/`.
- [ ] Treat Cheats as optional/experimental if they are not fully verified by release time rather than delaying the core beta.
- [ ] Avoid unnecessary rewrites during beta hardening.
  - No full Compose rewrite.
  - No large dependency modernization project unless required for a blocker.
  - Prefer targeted architecture fixes that preserve already-working behavior.

### Pre-beta ROM Integration Sequence

Owner-approved sequence for `0.9.0-beta.1` (see [docs/EARLY_ACCESS_PLAN.md](docs/EARLY_ACCESS_PLAN.md)):

- **Included:** exact Vanilla FireRed (rev 0/1), exact Vanilla Emerald, exact Heart & Soul 2.0.5, exact Pokémon Unbound 2.1.1.1.
- **Deferred to post-beta:** R.O.W.E. (#59) and quota-aware cloud backup (#186/#194) as a promised feature. The registered backup agent still needs its real-device gate before it ships.
- **Not claimed:** Ghost Grey remains unverified pending the author's opt-out confirmation.

Steps:

1. [x] **Finish exact Heart & Soul 2.0.5 completely.**
   - Close its remaining calculator/ruleset, exact-trust, battle, location, and capability-evidence gaps.
   - Do not start another ROM integration while H&S still has unresolved first-class support blockers.
   - **Complete as of the #40 closure audit** ([docs/HNS_ISSUE_40_CLOSURE_AUDIT.md](docs/HNS_ISSUE_40_CLOSURE_AUDIT.md)): exact `Release-v2.0.5` / SHA-256 `edf76ecf…7679b` is intentionally trusted; #1, #9 and #11 are closed; every **core** live companion capability H&S exposes — party/data, battle lifecycle, location/map and the bounded calculator — is evidence-backed at the level the UI promises, and every unsupported capability **within those core surfaces** fails closed. Note that H&S 2.0.5 has verified arithmetic/oracle evidence across its 422 admitted move IDs and 2,523-scenario oracle corpus while its production calculator ceiling remains `ESTIMATED` ([docs/HNS_CALCULATOR_FINAL_PREBETA_ACCEPTANCE.md](docs/HNS_CALCULATOR_FINAL_PREBETA_ACCEPTANCE.md)).
   - This step certifies the core H&S live-companion/battle/map/calculator integration only. It does **not** certify optional **Cheats**: the #17 implementation now denies built-in cheats without exact-target code approval (the production catalog is empty; see [cheat compatibility](docs/CHEAT_COMPATIBILITY.md)). The Assistant has since been removed from the build, so its offline fallback issue (#13) is no longer in scope. Custom cheats remain user-supplied/unverified. Review and hardware acceptance remain part of step 2.
   - The AYN Thor RC matrix remains **HOLD** per [docs/THOR_HARDWARE_ACCEPTANCE.md](docs/THOR_HARDWARE_ACCEPTANCE.md) (outstanding §5 matrix rows/subchecks and the `>= 60`-minute continuous soak `F1` remain open) — it moves into step 2 below, which is where this checklist always placed it.
2. [ ] **Finish the remaining general pre-beta product/release blockers using H&S as the primary complex validation ROM.**
   - Keep exact vanilla FireRed/Emerald as regression baselines (both now have `battleStateReadVerified = true`, and Emerald also has read-only `battleUiVerified = true`, while `interactiveControlsVerified = false` and `moveSelectionVerified = false` keep touch input injection closed).
   - Exercise H&S through save safety and recovery, ROM switching, process death/reboot, suspend/resume, fast-forward, save states, cheat gating, backup policy, controller shortcuts, second-display reconnect, and close the remaining [docs/THOR_HARDWARE_ACCEPTANCE.md](docs/THOR_HARDWARE_ACCEPTANCE.md) **HOLD** items (outstanding §5 matrix rows/subchecks and the continuous `>= 60`-minute soak `F1`).
   - **This is the active phase.** Hardware soak is required before beta but was never a prerequisite for declaring the H&S software integration complete. Carried-in items are listed as R1-R7 in the closure audit.
3. [x] **Native Pokémon Unbound 2.1.1.1 integration (party, location, map names, 25-box PC storage, 2-boot live battle reads & read-only Battle UI/cursors).**
   - Exact candidate SHA-256 `7aa25bbf…739f7` is bound in `app/src/main/assets/profiles/unbound.json`; readers are behind the exact-hash runtime trust gate and fail closed otherwise. Shipped `unbound.json` enables 2-boot-verified `battleStateReadVerified = true` and read-only `battleUiVerified = true` / `commandCursorVerified = true` / `moveCursorVerified = true` (`moveSelectionVerified = false`, `interactiveControlsVerified = false`; see [docs/CFRU_LIVE_BATTLE_EVIDENCE.md](docs/CFRU_LIVE_BATTLE_EVIDENCE.md)).
   - `UnboundDataPack` and the generated exact-ROM species/name tables are merged (PRs #207-#213).
   - Host CFRU damage oracle + golden corpus and the dependency-free JS core (`tools/calc-bundler/unbound-cfru.js`) are merged with host parity.
4. [ ] **Finalize Unbound's beta calculator posture (`ESTIMATED` mode enabled; exact-ROM Thumb oracle verification open).**
   - Production calculator **`ESTIMATED` mode** (`CalcRuleset.UNBOUND_CFRU`, Singles ordinary-hit, capped at `CalcSupport.ESTIMATED` with `UNBOUND_CFRU_SOURCE_APPROXIMATE`) is **enabled** behind the exact candidate SHA-256 gate (`7aa25bbf…`), with `battleStateReadVerified = true` enabling observed live Singles forecasts when live-battler observations are supplied (while Doubles/unmodelled moves/modifiers/incomplete live state refuse fail-closed).
   - Either keep `0.9.0-beta.1` scoped explicitly to `ESTIMATED` Singles forecasts in release notes, or complete exact-ROM Thumb oracle verification before promoting beyond `ESTIMATED`.
   - Exact-ROM Thumb oracle execution remains **UNVERIFIED** ([docs/UNBOUND_DAMAGE_ORACLE.md](docs/UNBOUND_DAMAGE_ORACLE.md)).
5. [ ] **Only after the compatibility sequence above, cut the release candidate and proceed through the beta rings.**

**Deferred to post-beta (owner decision):**

- **R.O.W.E. (#59).** Bespoke unencrypted 76-byte party layout; exact-hash `rowe.json` (`fdf6a69e…4a772d3`) now ships with verified player & enemy 76-byte party decoding (`PKMN_STORAGE_ROWE_76`), 96-byte `gBattleMons`, `SaveBlock1` location, Singles wild + trainer live battle & read-only Battle UI + cursors (`battleStateReadVerified = true`, `battleUiVerified = true`, `interactiveControlsVerified = false`), `21 × 30 × 52`-byte PC Box storage, and ROM-verified `RoweBaseStatsTable`/`RoweMoveMetaTable` powering `EXPANSION_TIER_B` (`ESTIMATED` Singles ordinary-hit; Doubles and adaptive `split == 3` moves remain fail-closed). Thor hardware validation remains open; not a `0.9.0-beta.1` blocker.
- **Quota-aware cloud backup (#186/#194).** The agent in [docs/ANDROID_CLOUD_BACKUP_DESIGN.md](docs/ANDROID_CLOUD_BACKUP_DESIGN.md) is implemented, registered and host-tested, including the startup import and the Settings conflict choices. **Open before a production release ships with it:** real-device Auto Backup and device-transfer QA on disposable devices (hardware pending). Local atomic saves, save sharing and explicit export cover sideloaded Early Access.
- **Ghost Grey** stays unverified (`ghost_grey.json` has `isVerified: false` and no hashes) pending the author's opt-out confirmation. Do not claim support.

Compatibility scales through the **Tier A / Tier B** model in [docs/EARLY_ACCESS_PLAN.md](docs/EARLY_ACCESS_PLAN.md): Tier A is verified live memory + exact calculator, Tier B is verified live memory + estimated calculator. Tier B lets CFRU and pokeemerald-expansion hacks onboard without a full 17-slice oracle campaign, and is not part of the `0.9.0-beta.1` blocker set.

### Lock Permanent App Identity Before Distribution

- [x] Decide whether the current Android application ID/package (`com.dualdex`) is the permanent identity before distributing public builds. **Decision: `com.dualdex` is the permanent public application ID** (see [RELEASE_ENGINEERING.md](RELEASE_ENGINEERING.md)).
- [ ] Generate and begin testing with the permanent production signing key before public beta.
- [x] Establish release versioning infrastructure and policy before the first public APK. **Policy established: monotonic `versionCode` (+1 per distributed build) with `versionName` carrying the semantic version. Current development identity on `main` is `0.9.0-dev`, `versionCode = 1`.** (see [RELEASE_ENGINEERING.md](RELEASE_ENGINEERING.md))
- [ ] Set/cut the actual first public beta as `0.9.0-beta.1`. **Not yet cut: DualDex remains pre-beta pending compatibility work. The beta `versionName` is set intentionally at release time; `versionCode 1` may be used for it if no `versionCode 1` build has been distributed externally.**
- [x] Introduce a persistent storage/settings schema version so future releases can run explicit migrations rather than relying on old files continuing to work by accident. **Merged in Wave 5 PR #220 (`c470c08`): `StorageSchemaMigration` (v1) + `SettingsManager.isSchemaReadOnly` read-only downgrade guard.**
- [ ] Create a known-good pre-hardening tag/branch before the deeper save/core/profile refactors so regressions are easy to bisect or revert.

### Make Save Protection a Product Rule

- [ ] Treat preservation of the user's battery save as higher priority than preserving UI state, save states, or convenience features.
- [x] Add a simple `Export/Backup All Saves` path before public beta if practical. **Merged in Wave 5 PR #220 (`c470c08`): `SaveBackupExporter` pre-staged ZIP with `SecureDirectoryStream` & checksummed `manifest.json` via `More → Saves → Export / Backup All Saves`.**
- [ ] Never perform a destructive save/storage migration without retaining the previous data until the new format is confirmed valid.
- [ ] Test migrations from existing development storage into the new per-ROM identity scheme.

### Release in Rings

Do not go directly from one developer device to a public beta.

1. [ ] Test a release-signed build on the primary development Thor.
2. [ ] Give the exact build to roughly 3–5 trusted Thor testers.
3. [ ] Expand to roughly 10–20 testers once installation, updates, saves, and device behavior look stable.
4. [ ] Only then publish the wider GitHub beta.

- [ ] Collect device/Android/build diagnostics from each testing ring.
- [ ] Use feedback from these rings to fix release blockers rather than adding features.

### Test Upgrades, Not Only Fresh Installs

For every beta candidate:

- [ ] Test a clean install.
- [ ] Test installing the new signed APK over the previous beta.
- [ ] Verify ROM folder permissions survive the update.
- [ ] Verify Continue/last-ROM behavior survives the update.
- [ ] Verify battery saves survive and load correctly.
- [ ] Verify settings survive or migrate correctly.
- [ ] Verify save states are either compatible or clearly identified as incompatible.
- [ ] Test the transition from current debug/development builds to the permanent release-signed build and document any required save export/import step.

### Hardware Soak Testing

Before promoting a release candidate (AYN Thor gate currently **HOLD** per [docs/THOR_HARDWARE_ACCEPTANCE.md](docs/THOR_HARDWARE_ACCEPTANCE.md)):

- [ ] Run a continuous `>= 60`-minute real-play soak on AYN Thor (`F1` in [docs/THOR_HARDWARE_ACCEPTANCE.md](docs/THOR_HARDWARE_ACCEPTANCE.md)) and close all remaining §5 matrix rows/subchecks (`A2`, `A4`/`E3`, `B2`, `B3`, `C1`/`C4`/X-Y `C5`, `D1`–`D5`, `E5`, `G1`, `O1`, and vanilla FireRed/Emerald baselines) rather than relying on short or mixed sessions.
- [ ] Exercise normal speed and fast-forward.
- [ ] Exercise save/load state repeatedly.
- [ ] Suspend/resume the app multiple times.
- [ ] Switch ROMs repeatedly.
- [ ] Use the companion tabs and calculator throughout the session.
- [ ] Watch for memory growth, audio drift, thermal issues, battery drain, frame pacing problems, stale companion data, and crashes that only appear after extended play.

### Battle Tab Readiness

- [ ] **Finish the Battle tab features required for the AYN Thor beta.** Validate the battle, party, field, and profile-aware presentation on-device, and document any remaining limitations before the beta release.

### Make Compatibility Claims Conservative

- [ ] Publish exact verified ROM versions/hashes instead of claiming generic support based only on a hack name.
- [ ] Maintain a compatibility matrix per verified ROM/version, for example:
  - Party reading
  - Battle/enemy tracking
  - Damage calculator
  - Type chart
  - Map/location
  - Battery saves/import/export
  - Cheats, if offered
- [ ] Label incomplete support as experimental/unverified instead of presenting approximate data confidently.
- [ ] Rewrite the release-facing README around what is actually verified at release time: installation, screenshots, exact compatibility, save backup, known limitations, bug reporting, privacy, and non-affiliation.

### Release Candidate Discipline

- [ ] Cut a release candidate such as `0.9.0-beta.1-rc1` once the checklist is substantially complete.
- [ ] Test the **exact release-candidate APK** that will become the beta.
- [ ] Do not add unrelated polish/features to an RC.
- [ ] If a blocker is found, fix only the blocker and cut `rc2`/later rather than silently changing the tested artifact.
- [ ] Promote the same tested commit/artifact lineage to `0.9.0-beta.1` once the RC passes the tester rings and soak tests.

> **Target beta promise:** DualDex runs GBA Pokémon games reliably on the AYN Thor, protects the user's saves, and provides trustworthy live companion information for a small documented list of exact ROM versions. The `0.9.0-beta.1` ROM list is exact FireRed (rev 0/1) + exact Emerald + exact H&S 2.0.5 + exact Unbound 2.1.1.1, followed by RC/cut and the beta rings. R.O.W.E. and cloud backup as a promised feature moved to post-beta; the registered backup agent still has to pass its real-device gate. Full plan: [docs/EARLY_ACCESS_PLAN.md](docs/EARLY_ACCESS_PLAN.md).

## Phase 1 — Release Blockers

### Save Safety and ROM Switching

- [x] Change save identity from detected profile name to a unique ROM identity.
  - SHA-256 ROM identity is the save/state key; two FireRed-based hacks no longer share a `.sav`, quicksave, or save-state file (PRs #204-#205, `RomHackDetector`).
  - The loaded ROM's identity is bound to the session and stale companion observations are rejected.
- [ ] Store friendly metadata alongside the ROM-specific save ID.
  - ROM display name
  - Detected hack/profile
  - ROM SHA-256
  - Last played date
- [ ] Create a safe ROM-switching sequence:
  1. Stop/pause emulation.
  2. Flush the currently loaded ROM's battery save.
  3. Create/update backup.
  4. Unload the current ROM from mGBA.
  5. Clear/reset companion state.
  6. Load new ROM.
  7. Load the correct battery save.
  8. Resume emulation.
- [ ] Explicitly call the Libretro unload-game path before loading another ROM.
- [x] Make battery save writes atomic.
  - Write to a temporary file first, verify, then replace the main `.sav`.
- [x] Keep at least one automatic `.sav.bak` backup.
  - A mirror is also written through SAF where available.
- [ ] Test battery-save recovery from a backup end to end on hardware (covered by the hardware soak section; not yet run on the exact beta build).
- [ ] Safely handle failed save imports.
  - Do not overwrite the existing save until the imported save has been validated successfully.
- [ ] Test intentionally switching rapidly between several ROMs.
- [ ] Test exiting/killing DualDex immediately after an in-game save.
- [ ] Test app pause/resume while saving.
- [ ] Test battery-save recovery from a backup.

### Save Import / Export Cleanup

- [x] Remove My Boy!-specific wording from the import UI. **Merged in Wave 5 PR #220 (`c470c08`) (`SaveStateScreenView`, `UserFacingErrorMapper`).**
- [x] Rename the feature to something emulator-neutral such as `Import Battery Save (.sav)` or `Import GBA Save`. **Merged in Wave 5 PR #220 (`c470c08`): `Import .sav` / `Import Battery Save (.sav)` wording.**
- [ ] Update help text to explain that standard GBA `.sav` files from compatible emulators are supported.
- [ ] Mention tested compatibility rather than implying exclusivity.
  - DualDex
  - RetroArch/mGBA
  - My Boy!
  - Other emulators using standard GBA SRAM/Flash saves
- [ ] Add validation for known common GBA save sizes.
- [ ] Continue stripping/converting known emulator-specific footer data when safe.
- [ ] Test import/export round trips against multiple emulators.
- [ ] Add a warning before replacing an existing DualDex battery save.
- [ ] Automatically back up the existing save before an import.

### ROM Detection and Unsupported Games

- [ ] Replace the current `unknown ROM -> fallback profile` behavior.
- [ ] Introduce explicit ROM compatibility states:
  - **Verified** — exact ROM/version hash supported.
  - **Recognized / Unverified** — likely known hack, but exact version not verified.
  - **Unsupported** — emulator works but companion memory features are unavailable.
- [ ] Never display memory-derived Pokémon information using an arbitrary fallback profile.
- [ ] Disable unsafe companion features when ROM layout is unknown.
  - Live party reading
  - Opponent reading
  - Location tracking
  - Auto-filled damage calculations
  - Hack-specific mechanics
- [ ] Allow safe generic features for unsupported ROMs.
  - GBA emulation
  - Save states
  - Battery saves
  - Shaders
  - Controls
- [ ] Show the user exactly why a feature is disabled.
- [ ] Display detected ROM SHA/version information in the UI.
- [ ] Add a `Report Unsupported ROM` flow that copies useful diagnostics.

### ROM Profile Architecture

- [ ] Refactor profiles so JSON configuration actually controls the native memory parser.
- [ ] Stop relying on a new hard-coded native `gameId` for every ROM hack.
- [ ] Separate **engine/layout profiles** from **individual ROM profiles**.

> Tracked in [#8](https://github.com/Sonoran-Solutions/dualdex/issues/8). The concrete list of fields a profile-driven reader needs to cover the common hack families, plus the headless RAM-fixture capture tooling that verifies them without ROMs in CI, is in [#152](https://github.com/Sonoran-Solutions/dualdex/issues/152).

#### Engine / Layout Profile

Should define things such as:

- Party memory layout
- Player party offset
- Party count offset
- Enemy party offset
- Battle struct layout
- Location structure
- EV/IV representation
- Save RAM behavior
- Base engine family
- Other low-level memory differences

Potential families include vanilla FireRed, vanilla Emerald, CFRU, pokeemerald-expansion, and other common decomp engines.

#### ROM Profile

Should define:

- Hack name
- Developer
- Base game
- Engine/layout profile
- Supported versions
- SHA-256 hashes
- Custom species
- Custom typings
- Mechanics overrides
- Generation rules
- Documentation URL
- Version-specific memory overrides where necessary

- [ ] Allow multiple supported versions of the same hack without creating an entirely new native enum.
- [ ] Validate profile JSON on startup/build.
- [ ] Fail clearly if a profile contains invalid or missing offsets.
- [ ] Add schema/version information to profile JSON so the format can evolve later.

### Emulator Core Thread Safety

- [x] Make one thread responsible for operations that mutate mGBA state. **Merged in Wave 5 PR #222 (`bc42c2b`): `EmulatorThreadExecutor` (`"DualDexEmuCore"`).**
- [x] Add an emulator command queue or equivalent. **Merged in Wave 5 PR #222 (`bc42c2b`): serialized queue in `LibretroCoreCoordinator`.**
- [x] Route core operations through it:
  - Load ROM
  - Unload ROM
  - Reset
  - Save state
  - Load state
  - Apply cheats
  - Flush/load SRAM
- [x] Ensure these operations do not race against `retro_run()`. **Verified on JVM via `EmulatorThreadCommandQueueTest` (PR #222).**
- [ ] Keep read-only memory polling clearly separated and verified as safe.
- [ ] Stress-test save states while fast-forwarding. *(Host stress coverage in `EmulatorThreadCommandQueueTest`; AYN Thor hardware soak remains open.)*
- [ ] Stress-test ROM switching while companion polling is active. *(Host stress coverage in `EmulatorThreadCommandQueueTest`; AYN Thor hardware soak remains open.)*

### Controller Functionality

- [x] Wire L2 to actual quick-save behavior. **PR #170**; stale-ROM quick saves are refused (PR #170 review follow-up).
- [x] Wire R2 to actual quick-load behavior. **PR #170**, same stale-ROM guard.
- [x] Wire the fast-forward shortcut to the emulator speed toggle. Persistent speed is restored at startup (PR #170).
- [x] Ensure shortcut buttons are not passed through to the GBA core. Trigger chords are consumed by DualDex.
- [x] Hotkey chords and optional analog-trigger fast-forward/slow motion are selectable in Settings ("L2 / R2 Behavior", PR #172 / #170; dual-trigger `HoldSpeedState` in PR #220; Rewind hotkey `Select + L1` / `L2` / `Off` in PR #223).
- [x] Reconcile the Settings controller map with the implementation. **Merged in Wave 5 PR #220 (`c470c08`): `ControllerMappingSummary` maps `X / Y` to `Turbo A (X) / Turbo B (Y) (mGBA core)` and removes phantom Menu shortcuts (`SavesAndSettingsUiTest`).**
- [ ] Add optional per-game button remapping later if practical ([#153](https://github.com/Sonoran-Solutions/dualdex/issues/153), post-beta).
- [ ] Verify every controller feature advertised in README and Settings actually works on the exact beta build (hardware gate; not yet run).

## Phase 2 — Public Beta Infrastructure

### Versioning

- [x] Establish versioning infrastructure and rules before release. **Monotonic `versionCode` policy in [RELEASE_ENGINEERING.md](RELEASE_ENGINEERING.md).**
- [x] Include version number in Settings/About. **About & Diagnostics shows version, versionCode, and build type from `BuildConfig` metadata.**
- [ ] Set/cut the actual first public beta as `0.9.0-beta.1`. **Current development identity is `0.9.0-dev`; the beta version is set at the release cut once product/compatibility requirements are satisfied.**

> **Ready to produce a beta later does not mean a beta has been produced.** The
> release-engineering infrastructure is in place, but DualDex is still pre-beta.

### Android Signing

- [ ] Generate a permanent production signing key.
- [ ] Back the signing key up securely in more than one safe location.
- [x] Never ship a public release signed using a temporary/debug key. **Enforced fail-closed in `app/build.gradle.kts`: release has no debug-signing fallback and fails without credentials.**
- [ ] Use the same signing identity for all future public builds.
- [x] Document the release-signing process. **Documented in [RELEASE_ENGINEERING.md](RELEASE_ENGINEERING.md) (no secrets committed; key generation/backup remain human steps).**

### GitHub Releases

- [ ] Create an official GitHub Release for every beta build.
- [ ] Attach signed APK.
- [ ] Include version, date, supported ROM/hack versions, known issues, installation instructions, upgrade notes, and SHA-256 checksum.
- [ ] Create a changelog.
- [ ] Tag releases consistently.

### CI

- [x] Add GitHub Actions or equivalent CI. **`.github/workflows/ci.yml` runs the canonical `./ci.sh` targets.**
- [x] Run Kotlin unit tests on every PR/push. **`Native & Unit Tests` job.**
- [x] Run native C parser tests. **Same job (native reader runner + H&S tracker selftests).**
- [x] Run native calculator tests. **Same job (host QuickJS damage calculator suite).**
- [x] Build a debug APK to catch integration failures. **`Build Debug APK` job.**
- [ ] Eventually automate signed release builds after the signing process is mature.

### Documentation Cleanup

- [x] Fix incorrect Git clone URL. **README clone block now uses `https://github.com/Sonoran-Solutions/dualdex.git`.**
- [x] Fix `gameId` documentation inconsistency. **Profile validation committed (PR #184, `fix/issue-15-game-id-drift`).**
- [x] Audit tests for stale hard-coded `gameId` assumptions. **Covered by the same PR; `RomHackDetector`/profile tests own game identity.**
- [x] Update supported-ROM list to match reality. **README now lists all 16 exact-hash verified builds (Vanilla Gen 3, Vanilla In-Place, H&S 2.0.5, CFRU, and Expansion) and marks Ghost Grey unverified.**
- [x] Document specific supported hack versions rather than only hack names. **Exact hashes are in the profile JSON and [docs/EARLY_ACCESS_PLAN.md](docs/EARLY_ACCESS_PLAN.md).**
- [x] Mark experimental/unverified support clearly. **Three-state runtime model plus the Tier A/B model.**
- [x] Remove outdated feature claims. **README status/roadmap/controls sections reconciled with `main`.**
- [x] Verify README controller mappings against the shipped Settings UI (`ControllerMappingSummary`, PR #220 + PR 5).
- [x] Add installation instructions for sideloading. **Added in `README.md` (Wave 5 PR 5).**
- [x] Add an FAQ. **Added in `README.md` (Wave 5 PR 5).**
- [x] Add troubleshooting instructions. **Added in `README.md` (Wave 5 PR 5).**
- [x] Document the Assistant's removal from the build and Settings, and the decision not to use it for now.

## Phase 3 — Diagnostics and Supportability

### In-App Diagnostics

- [x] Add `Copy Diagnostics` button. **Merged in Wave 1 (PR #215, `SettingsScreenView`); pending Thor smoke check.**
- [ ] Include all diagnostics fields (**mGBA/core version and ROM title landed in Wave 5 PR #220 (`c470c08`); DualDex git commit/build ID is not yet surfaced in `BuildInfo`**):
  - DualDex version
  - Git commit/build ID *(not yet included in `BuildInfo`)*
  - Android version
  - Device model
  - Display information
  - CPU ABI
  - mGBA/core version *(landed in PR #220 via `CoreProvenance` + stripped APK SHA-256 verification)*
  - ROM title *(landed in PR #220 via `DiagnosticsFormatter.selectSafeRomTitle`)*
  - ROM SHA-256 or shortened hash
  - Detected profile
  - Compatibility state
  - Engine/layout profile
  - Current companion features enabled/disabled
- [x] Never include ROM contents, save contents, or user-supplied credentials in diagnostics/crash output.
- [ ] Add optional debug-log export later.

### GitHub Issue Templates

- [x] Create `Bug Report` template. **Merged in Wave 1 (PR #215, `.github/ISSUE_TEMPLATE/`).**
- [x] Create `ROM Compatibility Request` template.
- [x] Create `Feature Request` template.
- [x] Ask users to paste DualDex diagnostics.
- [x] Require hack version/patch version for compatibility reports.
- [x] Make clear that ROM files should never be uploaded to GitHub issues.

### Crash Handling

- [x] Improve user-facing errors instead of showing raw exception messages where possible. **Merged in Wave 5 PR #220 (`c470c08`): `UserFacingErrorMapper` + `SaveUserErrorTest`.**
- [x] Handle missing mGBA core, invalid ROM, invalid save, corrupt save state, unsupported ROM, missing storage permission, and invalid persisted ROM URI. **Merged in Wave 5 PR #220 (`c470c08`).**
- [ ] Preserve saves when something crashes.
- [ ] Consider opt-in crash reporting later.

## Phase 4 — Privacy and Security

### Assistant (Retired)

- [x] Remove Assistant screens, navigation, and Settings controls from the app build.
- [x] Clear any legacy Gemini key and model preferences when settings are initialized.
- [x] Retain the implementation and tests under `disabled/assistant/` for possible future reimplementation.
- [x] Record the project decision not to use the feature for now.

### Android Backups

- [x] Keep `android:allowBackup` enabled and define explicit save-only allowlists for cloud backup and device transfer.
- [x] Add Android 12+ `dataExtractionRules` and Android 11-and-earlier `fullBackupContent` rules.
- [x] Exclude ROM caches/copies, sensitive preferences, debug data, generated caches, and dedicated save staging.
- [x] Include canonical battery saves, save states, metadata, and unmigrated legacy/recovery saves.
- [x] Document storage scope, backup-size limitations, and independent save-export guidance in [ANDROID_BACKUP_POLICY.md](docs/ANDROID_BACKUP_POLICY.md).
- [x] Register `DualDexBackupAgent` in `AndroidManifest.xml` and cover it with host tests (no real transport has run it).
- [ ] **Gate for any production release containing the agent:** on a disposable Android device/profile, verify Auto Backup and restore on an encrypted cloud transport, and device-to-device transfer; do not use the owner's only saves for restore experiments.
- [ ] On AYN Thor, after confirming version/signing compatibility and preserving save digests, verify existing saves, ROM loading, companion operation, and effective installed rules.

### Privacy Policy

- [x] Write a basic privacy policy before adding advertising or Play Store distribution. **Added `docs/PRIVACY_POLICY.md` + inline Settings offline privacy summary (Wave 5 PR 5).**
- [x] Explain networking behavior. **Documented in `docs/PRIVACY_POLICY.md` (opt-in RetroAchievements, GitHub Releases `AppUpdater`, optional SteamGridDB `CoverArt`, `DocsScreenView` WebView).**
- [ ] Explain any future crash analytics.
- [ ] Explain advertising SDK behavior if ads are eventually introduced.

## Phase 5 — Usability / Beta Polish

### First-Run Experience

- [ ] Add lightweight onboarding.
- [ ] Explain that DualDex does not include ROMs.
- [ ] Let user choose ROM folder.
- [ ] Explain dual-screen behavior on AYN Thor.
- [ ] Explain unsupported-ROM behavior.
- [ ] Point users to Settings and save import.

### Game Library

- [ ] Persist URI permissions for individually selected ROMs.
- [ ] Gracefully handle a ROM that was deleted or moved.
- [ ] Detect duplicate ROMs.
- [ ] Show detected profile/compatibility state beside each ROM.
- [ ] Show hack/version when known.
- [ ] Optionally remember last-played date.
- [ ] Consider optional recursive scanning for nested ROM folders ([#153](https://github.com/Sonoran-Solutions/dualdex/issues/153)).
- [ ] Consider cover art much later; not needed for beta ([#153](https://github.com/Sonoran-Solutions/dualdex/issues/153)).

### Save UI

- [ ] Clearly distinguish in-game/battery saves, save states, and quicksaves.
- [ ] Explain that save states may not remain compatible between emulator/core versions.
- [ ] Add confirmation before overwriting save-state slots.
- [ ] Separate automatic resume state from the user's manual quicksave so `onPause()` cannot overwrite an intentional quicksave.
- [ ] Consider save-state screenshots, ten slots and one-level undo later ([#153](https://github.com/Sonoran-Solutions/dualdex/issues/153)). Note: the automatic resume state is currently written on pause but never loaded; see the same issue.

### About Page

- [ ] Add DualDex version, open-source link, license information, mGBA attribution/license, support/Patreon link, bug-report link, compatibility documentation, and privacy policy. *(Inline `#178`-safe Settings About section landed in Wave 5 PR 5 with DualDex version, MIT/MPL-2.0/mGBA/rcheevos/QuickJS-NG attributions, bug-report/compatibility/privacy links, and offline privacy summary; Patreon/support link and Thor smoke check remain open.)*
- [x] Add `Copy Diagnostics`. **Implemented in `SettingsScreenView` (Wave 1, PR #215); pending Thor smoke check and optional surfacing on a dedicated About page.**

### APK Cleanup

- [x] Remove duplicated mGBA shared library. **Merged in Wave 3 (PR #217 @ `2b0507d`); provenance in [docs/MGBA_CORE_PROVENANCE.md](docs/MGBA_CORE_PROVENANCE.md) and enforced in CI by `tools/ci/check_native_core_packaging.py`.**
- [x] Check other ABIs for duplicate native binaries. **Verified (`arm64-v8a`, `x86_64`) and CI-enforced; stripped APK SHA-256 verification added in Wave 5 PR #220 (`c470c08`).**
- [ ] Audit packaged assets for other duplicates.
- [ ] Check final APK size.
- [ ] Enable release optimization/minification after confirming it does not break JNI.
- [ ] Test actual release builds, not only debug builds.

### Documentation / WebView Polish

- [x] Fix the offline guide so hack-specific Ghost Grey information is not shown for unrelated profiles. **Verified in `OfflineGuideContent` (PR #220 `c470c08` + `SecondaryScreensUiTest`).**
- [x] Review embedded docs WebView security and navigation behavior. **Hardened in Wave 5 PR #220 (`c470c08`): `DocsWebViewPolicy` + `DocsScreenPolicyTest`.**
- [x] Prefer HTTPS documentation sources. **Enforced in `DocsWebViewPolicy.normalizeDocsUrl` (PR #220).**
- [x] Consider restricting external navigation or opening unrelated links in the system browser. **Enforced in `DocsWebViewPolicy.decideNavigation` (PR #220).**

## Phase 6 — ROM Hack Compatibility

Do not block beta indefinitely for this. Aim for roughly **5–8 highly tested games/hacks** rather than dozens of partially working ones.

### `0.9.0-beta.1` ROM Target (owner-approved)

- [ ] Exact Vanilla FireRed (rev 0/1)
- [ ] Exact Vanilla Emerald
- [ ] Exact Heart & Soul 2.0.5
- [ ] Exact Pokémon Unbound 2.1.1.1

Not in `0.9.0-beta.1` beta-blocker scope: **Ghost Grey** remains recognized/unverified (emulation only, no hashes). Additional Tier-B & Vanilla exact-hash profiles (**Radical Red 4.10**, **GS Chronicles 2.7.6**, **Pokémon Odyssey 4.1**, **R.O.W.E. 2.1.9.1**, **Emerald Imperium 1.3.1**, **Emerald Seaglass 3.0**, **Pokémon Lazarus 2.0**, **Emerald Legacy**, **Emerald Kaizo**, **LeafGreen v1.1**, **Ruby**, **Sapphire**) have exact-hash runtime/battle verification on `main` (16/16 verified profiles with `battleStateReadVerified = true`), but Thor hardware sign-off for those extra profiles is post-beta and does not expand the `0.9.0-beta.1` gate.

### For Every Supported Hack

- [ ] Verify exact version.
- [ ] Record SHA-256.
- [ ] Verify party reading.
- [ ] Verify enemy reading.
- [ ] Verify active battlers.
- [ ] Verify IVs/EVs.
- [ ] Verify moves.
- [ ] Verify typings.
- [ ] Verify custom species.
- [ ] Verify damage calculator assumptions.
- [ ] Verify type chart generation.
- [ ] Verify map/location functionality where supported.
- [ ] Verify battery saving.
- [ ] Verify save import/export.
- [ ] Verify cheats if advertised.
- [ ] Document anything intentionally unsupported.

## Phase 7 — AYN Thor Beta Release

### Recommended Beta Model

- [ ] Release the AYN Thor beta for free.
- [ ] Do **not** add advertising to the Thor beta.
- [ ] Include an optional Patreon/support link.
- [ ] Keep core features available to everyone.
- [ ] Use Patreon for supporting development, early preview builds, development updates, ROM-hack priority voting, and community/support perks.
- [ ] Treat Patreon as support/convenience rather than DRM around an MIT project.

### Beta Messaging

- [ ] Clearly label the software as beta.
- [ ] Warn users to keep external backups of important saves.
- [ ] Publish known issues.
- [ ] Give users an easy compatibility-request process.

## Phase 8 — Single-Screen Android Support

Treat this as a separate product milestone after the Thor beta is stable.

### Goal

Make DualDex useful on standard Android phones, Android gaming handhelds, tablets, and other devices with only one display.

### Layout Modes

- [ ] Create a proper single-screen layout system instead of treating it only as a fallback.
- [ ] Add configurable layouts such as:
  - **Gameplay Mode** — emulator nearly full-screen; companion opens on demand.
  - **Split Mode** — emulator on top, companion below.
  - **Side-by-Side Mode** — useful for tablets and wide handhelds.
  - **Drawer / Slide-Up Companion** — gameplay full-screen with temporary companion panel.
  - **Quick Overlay** — small battle/type information overlay without opening the full companion.
- [ ] Remember preferred layout per device.
- [ ] Allow companion panel size adjustment.
- [ ] Automatically choose reasonable defaults based on screen size/aspect ratio.
- [ ] Ensure controller navigation works without relying on touchscreen interaction.

### Single-Screen UX

- [ ] Add controller shortcut to open/close companion.
- [ ] Add shortcut to switch companion tabs.
- [ ] Avoid covering critical gameplay UI.
- [ ] Test portrait phones where applicable.
- [ ] Test landscape phones.
- [ ] Test 16:9 handhelds.
- [ ] Test wider 20:9/21:9 displays.
- [ ] Test tablets.

### Device Abstraction

- [ ] Stop assuming AYN Thor dimensions in presentation/layout code.
- [ ] Create device/display capability detection.
- [ ] Treat dual-screen mode as one presentation strategy rather than the architecture itself.
- [ ] Keep emulator and companion UI logically independent of screen arrangement.

## Phase 9 — Possible Play Store Edition

Only tackle this after the core beta is stable.

### Play Store Version

- [ ] Research current Google Play emulator and ROM-related policy before submission.
- [ ] Confirm bundled mGBA/core licensing and distribution requirements.
- [ ] Ensure no copyrighted ROM data is distributed.
- [ ] Add proper Play Store privacy/data-safety declarations.
- [ ] Build a Play Store-compatible Android App Bundle.
- [ ] Meet current target SDK requirements.
- [ ] Add store listing screenshots for standard phones/handhelds.
- [ ] Clearly explain that users supply their own legally obtained ROMs.

### Possible Monetization

Potential split:

**AYN Thor / GitHub Edition**

- Free
- No ads
- Full dual-screen functionality
- Patreon/support link

**Google Play / General Android Edition**

- Free
- Potentially light advertising
- Designed for standard single-screen devices
- Optional one-time ad removal or supporter unlock, depending on Play policy/business model

- [ ] If ads are used, keep them away from gameplay.
- [ ] No interstitials triggered during gameplay.
- [ ] No ads on save/load actions.
- [ ] Prefer Home/Library/About placements.
- [ ] Measure whether advertising revenue is actually worth the added complexity.
- [ ] Consider a cheap one-time `Remove Ads` purchase instead of requiring a recurring Patreon subscription for ordinary Play Store users.

## Phase 10 — Licensing / Distribution Cleanup

- [ ] Add a third-party notices file for bundled libraries and cores.
- [ ] Document mGBA version/build provenance and MPL-2.0 obligations.
- [ ] Review QuickJS-NG, damage calculator, and other bundled dependency licenses.
- [ ] Ensure ROMs, BIOS files, and copyrighted game assets are never distributed with releases.
- [ ] Add a clear non-affiliation disclaimer covering Nintendo, The Pokémon Company, Game Freak, AYN, and ROM-hack authors.

## Phase 11 — Later Improvements

These should **not delay the initial beta**. Items with an issue number were scoped in the October 2026 PokeDaisey review (see the README's post-beta roadmap); the rest are still unscoped. Each linked issue keeps its own priority and prerequisites: the beta-relevant fixes that [#153](https://github.com/Sonoran-Solutions/dualdex/issues/153) overlaps stay governed by [#14](https://github.com/Sonoran-Solutions/dualdex/issues/14) and [#75](https://github.com/Sonoran-Solutions/dualdex/issues/75) above, its other additions are post-beta, and [#155](https://github.com/Sonoran-Solutions/dualdex/issues/155) is post-1.0 research that follows the [#154](https://github.com/Sonoran-Solutions/dualdex/issues/154) work.

- [ ] RetroAchievements with the full achievement experience on the companion screen ([#150](https://github.com/Sonoran-Solutions/dualdex/issues/150)).
- [ ] Party tab drawn in the game's own party-menu style, H&S first with bundled art only if the H&S authors' licence allows it, otherwise runtime extraction from the player's ROM ([#151](https://github.com/Sonoran-Solutions/dualdex/issues/151)); the Party gate for the Navigator shell ([#133](https://github.com/Sonoran-Solutions/dualdex/issues/133)).
- [ ] Profile-driven native reader, headless fixture capture and transcribed hack address data to bootstrap new games ([#152](https://github.com/Sonoran-Solutions/dualdex/issues/152)).
- [ ] Smart fast-forward that drops to 1× in menus and on the region map without a per-game table ([#153](https://github.com/Sonoran-Solutions/dualdex/issues/153)).
- [ ] User-configurable controller bindings, hotkey chords, analog-trigger fast-forward ([#153](https://github.com/Sonoran-Solutions/dualdex/issues/153)).
- [ ] On-screen touch controls shown only when no gamepad is attached ([#153](https://github.com/Sonoran-Solutions/dualdex/issues/153)).
- [ ] Automatic update checker for GitHub builds ([#153](https://github.com/Sonoran-Solutions/dualdex/issues/153)).
- [ ] Frontend launch intents for ES-DE, Cocoon, iiSU and Daijisho ([#153](https://github.com/Sonoran-Solutions/dualdex/issues/153)).
- [ ] Plain `.sav`/`.srm` save sharing with RetroArch and other emulators, with dated backups on save replacement ([#153](https://github.com/Sonoran-Solutions/dualdex/issues/153); coordinate with [#75](https://github.com/Sonoran-Solutions/dualdex/issues/75)).
- [ ] Save-state screenshots, ten slots, one-level undo ([#153](https://github.com/Sonoran-Solutions/dualdex/issues/153)).
- [ ] Optional status bar above the game: location, money, clock, battery ([#153](https://github.com/Sonoran-Solutions/dualdex/issues/153)).
- [ ] Foe-team panel with the trainer's next pick ([#153](https://github.com/Sonoran-Solutions/dualdex/issues/153)).
- [ ] Touch battle controls driven by `gBattlerControllerFuncs` state and normalise-then-walk input, no cursor reads ([#154](https://github.com/Sonoran-Solutions/dualdex/issues/154)).
- [ ] Hint-first, spoiler-safe guide tab generated from decomp map data, with save-flag done-ticks ([#154](https://github.com/Sonoran-Solutions/dualdex/issues/154)); supersedes "better offline hack documentation".
- [ ] Pokédex tab with seen/caught flags that honour the anti-cheat copies ([#154](https://github.com/Sonoran-Solutions/dualdex/issues/154)).
- [ ] Expanded map support: the game's own region map, player marker and tap-to-name ([#154](https://github.com/Sonoran-Solutions/dualdex/issues/154)).
- [ ] Bag tab and trainer-card data ([#154](https://github.com/Sonoran-Solutions/dualdex/issues/154)).
- [ ] Normal-tempo music during fast-forward, pixel-exact trainer card, ROM-side telemetry struct, rewind, calculator-based switch suggestions ([#155](https://github.com/Sonoran-Solutions/dualdex/issues/155), research).
- [ ] In-app compatibility database updates.
- [ ] Downloadable ROM profiles without releasing a new APK.
- [ ] Community-maintained profile repository.
- [ ] Multiple save backup generations.
- [ ] Cloud save support.
- [ ] Per-game companion customization.
- [ ] More calculator mechanics for modern ROM hacks.
- [ ] More emulator cores/systems only if the Pokémon companion concept eventually justifies it.

## Recommended Bug-Fix Order

The static audit produced GitHub issues **#1–#19**. Work through the following order before adding substantial new ROM-hack support. The ordering intentionally handles user-data safety and core ownership first, because several later fixes become safer and cleaner once those foundations exist.

### Tier 1 — Protect Saves and Stabilize the Emulator Core

1. [ ] **#2 — Give every ROM a unique save/state identity.**
   - This prevents different ROMs or hack versions from sharing SRAM, save states, or cheats.
2. [ ] **#3 — Make battery-save writes/imports atomic and recoverable.**
   - Add backups before relying on public testers' real saves.
3. [x] **#5 — Serialize libretro mutations on the emulator thread.**
   - **Merged in Wave 5 PR #222 (`bc42c2b`):** `EmulatorThreadExecutor` (`"DualDexEmuCore"`) + serialized command queue in `LibretroCoreCoordinator` + `EmulatorThreadCommandQueueTest`. AYN Thor long-soak (`F1`) remains open.
4. [ ] **#4 — Make ROM switching a safe transaction.**
   - Build the switch process on top of #2, #3, and #5 so it can flush, unload, reset, load, and restore safely.

### Tier 2 — Make Live Companion Data Trustworthy

5. [ ] **#1 — Fix battle lifecycle and active-enemy tracking.**
   - Prefer one coherent battle snapshot and explicit battle state rather than enemy-party heuristics.
6. [ ] **#7 — Add Verified / Recognized-Unverified / Unsupported ROM states.**
   - Never parse an unknown ROM using arbitrary FireRed/default offsets.
7. [ ] **#8 — Make engine/layout profiles authoritative for native memory parsing.**
   - Do this before adding many more ROM hacks.
8. [ ] **#9 — Make the damage calculator profile/version aware.**
   - Stop hard-coding Gen 3 rules for hacks that use modern mechanics.
9. [ ] **#16 — Clear stale party/location/battle state when the active game becomes invalid or changes.**
10. [ ] **#11 — Move map/location routing and SaveBlock behavior into engine/layout profiles.**

### Tier 3 — Fix Public-Beta UX and Feature Reliability

11. [ ] **#10 — Fix cached Docs tab lifecycle bug.** The Assistant screen has been retired from the build.
12. [ ] **#14 — Implement the controller shortcuts currently advertised by DualDex.**
13. [ ] **#6 — Persist direct-ROM URI permissions and recover cleanly from stale URIs.**
14. [ ] **#12 — Define Android backup/data-transfer policy for ROM cache and saves.** The policy and host regressions are implemented, and safe same-signer AYN Thor update, save-integrity, ROM-load, companion, and installed-rule checks passed on 2026-10-12. Keep this open until disposable cloud/device-transfer restore validation is complete; details are in [ANDROID_BACKUP_POLICY.md](docs/ANDROID_BACKUP_POLICY.md). Gemini credential and Assistant disclosure work is retired after the feature removal.
15. [x] **#13 — Retire the Assistant fallback from the app build.** Its source is retained under `disabled/assistant/`; the project decided not to use it for now.

### Tier 4 — Cleanup and Regression Prevention

16. [ ] **#15 — Eliminate stale/duplicated `gameId` assumptions across native, Kotlin, tests, and docs.**
17. [ ] **#17 — Key cheat presets to verified ROM versions instead of display-name heuristics.** Implementation and ROM-free evidence: [cheat compatibility](docs/CHEAT_COMPATIBILITY.md). Empty production catalog; legacy built-ins quarantined. Pending reviewed merge and hardware smoke checks.
18. [ ] **#18 — Fix the HomeScreenView coroutine/lifecycle leak.**
19. [x] **#19 — Remove duplicate packaged mGBA core binaries.** **Merged in Wave 3 (PR #217 @ `2b0507d`), CI-enforced by `tools/ci/check_native_core_packaging.py`.**

### Audit Exit Gate

Before moving from bug fixing back to ROM-hack expansion:

- [ ] Issues #2, #3, #4, #5, #7, and #8 are complete.
- [ ] Issue #1 has regression coverage for switches, faints, and battle end.
- [ ] Supported ROMs cannot display live data under an unverified memory layout.
- [ ] Save corruption/cross-ROM contamination tests pass.
- [ ] Repeated save/load/switch stress testing produces no core race failures.
- [ ] At least FireRed, Emerald, and one modern-mechanics hack have calculator golden tests.

## Suggested Development Order

1. **Complete audit Tier 1: save safety + emulator core ownership (#2, #3, #5, #4).**
2. **Complete audit Tier 2: trustworthy battle/ROM/profile/calculator state (#1, #7, #8, #9, #16, #11).**
3. **Complete audit Tier 3 public-beta reliability fixes (#10, #14, #6, #12).**
4. **Complete audit Tier 4 cleanup/regression work (#15, #17, #18, #19).**
5. **Finish save-import wording + cross-emulator validation.**
6. **Add diagnostics and GitHub issue templates.**
7. **Clean up documentation and supported-version tables.**
8. **Set up permanent signing, CI, and GitHub release process.**
9. **Finish privacy policy and general network disclosure work.**
10. **Finalize Unbound beta scope (`ESTIMATED` Singles mode enabled with `battleStateReadVerified = false`; exact-ROM verification open).**
11. **Run the complete per-ROM beta compatibility matrix for FireRed, Emerald, H&S 2.0.5 and Unbound.**
12. **Release free AYN Thor beta.**
13. **Use actual beta feedback to determine priorities.**
14. **Build first-class single-screen layouts.**
15. **Evaluate a Google Play/general-Android release.**
16. **Only then decide whether ads are actually worth adding.**

## Beta Definition of Done

DualDex is ready for `0.9.0-beta.1` when:

- A bad or unsupported ROM cannot produce confidently incorrect companion information.
- Switching games cannot reasonably destroy or cross-contaminate saves.
- Battery saves are backed up and recoverable.
- Every advertised controller shortcut actually works.
- Supported ROM versions are documented and tested.
- Public builds are permanently signed and reproducible.
- A tester can send useful diagnostics without sending their ROM.
- ROM, save, and user credential handling is appropriate for someone else's device.
- Installation and update instructions are clear.
- The AYN Thor experience is polished enough that the remaining issues are legitimately beta bugs rather than missing release infrastructure.
