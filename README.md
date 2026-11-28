# DualDex

DualDex is an open-source Android GBA emulator and live Pokémon companion built primarily for the **AYN Thor** dual-screen handheld.

The project started from a pretty simple idea: if the Thor already has a second screen, it should be doing something useful while you play. The top display runs the game, while the bottom display can show live party information, battle tools, damage calculations, documentation, saves, and other game-specific companion features.

DualDex reads game state directly from the emulator for supported ROM profiles, so information like your party or current opponent can be pulled into the companion without having to enter everything by hand.

> **Project status:** DualDex is preparing its first Early Access build, **`0.9.0-beta.1`**, which has **not shipped yet** (the development identity is still `0.9.0-dev`).
>
> **Already on `main`:**
> - **Heart & Soul 2.0.5** is complete — exact `Release-v2.0.5` (upstream commit `1f42b74dff…`) at ROM SHA-256 `edf76ecf2a1c23a65c62ab63b1c0e775965978c81baeed20e249e96b3417679b` is the only H&S build trusted for live memory reads. Its core live-companion, battle, map and bounded calculator integration is frozen behind a correctness-only freeze, with verified arithmetic/oracle evidence across its admitted set and an `ESTIMATED` live-session calculator ceiling ([docs/HNS_CALCULATOR_FINAL_PREBETA_ACCEPTANCE.md](docs/HNS_CALCULATOR_FINAL_PREBETA_ACCEPTANCE.md)).
> - **Navigator** companion shell with in-game-style Party slots and a DS-style 2×2 battle move grid with tap-to-select moves.
> - **Save safety:** SHA-256 ROM identity, atomic battery saves, SAF mirror, session identity binding with stale-observation rejection, and save-only Android backup/device-transfer allowlists.
> - **Quick wins:** smart fast-forward, hotkey chords, frontend launch, save sharing, GitHub Releases updater, ten save-state slots with thumbnails, status bar, touch overlay, foe-team panel, L2/R2 quick save/load.
> - **Pokémon Unbound 2.1.1.1:** native party/location/map-name reading, a 579-case host CFRU damage oracle corpus, and production calculator **`ESTIMATED` mode** (Singles ordinary-hit, capped at `ESTIMATED` with `UNBOUND_CFRU_SOURCE_APPROXIMATE` behind the exact candidate SHA-256 gate) are enabled; live battle-state reads remain disabled on the shipped `unbound.json` profile (`battleStateReadVerified = false` / `mayReadBattleState = false`, so active-battle live-state requests fail closed) and exact-ROM table/oracle parity remains unverified.
> - **Waves 1–3 differentiators & ROM onboarding pipeline (merged on `main` @ `2b0507d`, pending Thor verification):** declarative `gamedata/` native reader (`#8`, `#152`), Nuzlocke tracker + gravestone Party UI, Calc-Driven Best Switch panel, in-app BPS/UPS ROM patcher, `Copy Diagnostics` + multi-handheld display selection, PC Box viewer + Send-to-Calc, vendored MIT RetroAchievements (`rcheevos v12.5.0`) with Hardcore policy, CFRU/expansion/vanilla-inplace extractors + runtime ROM table hydration, clean-room 4bpp `RomIconDecoder` / `RomIconCache` (runtime decoder landed; production currently renders fallback artwork until verified ROM icon-table layouts are populated) & Live Pokédex, experimental R.O.W.E. v2.1.9.1 player-party support (calculator requests stay fail-closed until verified move categories exist), and CI-enforced mGBA core deduplication (`#19`).
>
> **`0.9.0-beta.1` ROM list (owner-approved):** exact Vanilla FireRed (rev 0/1), exact Vanilla Emerald, exact Heart & Soul 2.0.5, and exact Pokémon Unbound 2.1.1.1. **R.O.W.E. (#59)** and **quota-aware cloud backup (#186/#194)** are deliberately deferred to post-beta. Compatibility tiers are **Tier A** (verified live memory + `VERIFIED` calculator) and **Tier B** (verified live memory + `ESTIMATED` calculator), so new CFRU and pokeemerald-expansion hacks can onboard safely without waiting for a full oracle campaign.
>
> Remaining beta gates are hardware/release work, not feature work: AYN Thor hardware acceptance remains at **HOLD** per [docs/THOR_HARDWARE_ACCEPTANCE.md](docs/THOR_HARDWARE_ACCEPTANCE.md) (outstanding §5 matrix rows/subchecks and the continuous `>= 60`-minute soak `F1` remain open, alongside the unrun disposable-device cloud/device-transfer restore checks), and no build has been signed with the permanent production key. The Assistant has been removed from the build (source kept under `disabled/assistant/`), and the [#17 cheat policy](docs/CHEAT_COMPATIBILITY.md) ships no built-in cheats without exact-target evidence.
>
> See [docs/EARLY_ACCESS_PLAN.md](docs/EARLY_ACCESS_PLAN.md) for the roadmap and parallel execution matrix, and [docs/HNS_ISSUE_40_CLOSURE_AUDIT.md](docs/HNS_ISSUE_40_CLOSURE_AUDIT.md) for exactly what is verified for H&S 2.0.5.

See [RELEASE_CHECKLIST.md](RELEASE_CHECKLIST.md) for the current release plan and the [open issues](https://github.com/Sonoran-Solutions/dualdex/issues) for known bugs and engineering work.

## What DualDex does

### GBA emulation

DualDex uses an embedded **mGBA libretro core** for Game Boy Advance emulation.

Current emulator features include:

- Android `arm64-v8a` support for the AYN Thor, plus `x86_64` builds for development/testing
- OpenGL ES rendering
- Pixel-perfect, sharp bilinear, LCD-grid, and CRT-style display options
- Audio through Android `AudioTrack`
- Fast-forward support
- Battery saves and save states
- ROM loading from Android storage
- Battery-save import/export support

The emulator runs on the Thor's main display while the companion UI is presented on the second display.

### Live Pokémon companion

For recognized and supported game profiles, DualDex can read Pokémon data directly from emulated memory and surface it in the companion UI.

Depending on the game/profile, that can include:

- Current party
- Levels, moves, HP, stats, IVs, and EVs where applicable
- Active battle opponent
- Type matchups
- Location/map information
- Automatic calculator attacker/defender data
- ROM-specific mechanics and custom species data

One of the current beta-hardening goals is making sure DualDex never shows confident-looking live data when the exact ROM layout has not been verified. Unsupported or unverified games should still be playable as normal GBA games without unsafe companion parsing.

### Damage calculator

DualDex embeds `@smogon/calc` locally through QuickJS-NG. Calculations run on-device and do not require a network connection.

The calculator can use live party and opponent data when that information is available from the active game profile. It also supports common field settings such as weather, screens, and critical hits.

ROM hacks can change a lot more than species names, so calculator behavior is being moved toward explicit per-game/version rules rather than assuming every GBA Pokémon game follows vanilla Gen 3 mechanics.

**H&S calculator status:** The H&S calculator has completed its planned pre-beta feature development with verified arithmetic/oracle evidence across its 422 admitted move IDs and 2,523-scenario oracle corpus, while its live-session production ceiling remains **`ESTIMATED`**. New mechanic coverage is deferred until after the first public beta. Only correctness and beta-blocking fixes are allowed during the freeze. The freeze takes effect when the reviewed final-calculator PR is merged into `main`, and it lasts until after the first public `0.9.0-beta.1` release. See [docs/CALCULATOR_BETA_FREEZE.md](docs/CALCULATOR_BETA_FREEZE.md) and [docs/HNS_CALCULATOR_FINAL_PREBETA_ACCEPTANCE.md](docs/HNS_CALCULATOR_FINAL_PREBETA_ACCEPTANCE.md).

### Companion tools

The bottom-screen companion currently includes tools for things such as:

- Party information
- Damage calculations
- Type matchups
- Map/location data
- Save management
- Game documentation
- Settings and emulator options

**Assistant status:** Removed from the app build, navigation, and Settings. We decided not to use it for now. Its implementation and tests are retained under `disabled/assistant/` for possible future reimplementation.

## ROM profiles

DualDex currently includes profiles for:

- Pokémon FireRed (exact rev 0/1)
- Pokémon Emerald (exact)
- Pokémon Heart & Soul (exact 2.0.5)
- Pokémon Unbound (exact 2.1.1.1 candidate)
- Pokémon Ghost Grey (recognized, **unverified** — no support claimed)
- Pokémon Radical Red (recognized, **unverified**)

Profile presence does **not** mean every release of that game or hack is verified. Exact-version detection, memory-layout validation, and calculator accuracy are required before a profile can make authoritative companion claims.

For `0.9.0-beta.1` the owner-approved ROM list is **exact Vanilla FireRed, exact Vanilla Emerald, exact Heart & Soul 2.0.5, and exact Pokémon Unbound 2.1.1.1**.

- **R.O.W.E. (#59)** is **not** a `0.9.0-beta.1` blocker; experimental Wave 3 player-only 76-byte party support (`rowe.json`, `RoweDataPack` + runtime table hydration) is merged on `main` with `battleStateReadVerified = false` and `EXPANSION_TIER_B` configured with an `ESTIMATED` ceiling, while ordinary-hit calculator requests still refuse fail-closed because move categories remain unverified (alongside base-stat/move/battle verification and Thor testing).
- **Quota-aware cloud backup (#186/#194)** is deferred to post-beta; local atomic saves, device-to-device allowlists, and save sharing cover Early Access needs.

Compatibility is organised in tiers so new hacks can onboard without a full calculator-oracle campaign first:

- **Tier A — Verified Live + Exact Calc.** Verified memory layout and a source/oracle-verified `VERIFIED` damage calculator (or an explicit, fail-closed calculator refusal). Currently FireRed and Emerald hold `VERIFIED` Gen 3 calculator capability for manual/party inputs (noting their shipped profiles keep live battle-state reads disabled: `battleStateReadVerified = false` / `mayReadBattleState = false`, separate from native layout evidence); Unbound would require exact-ROM table/oracle verification and battle-state verification before promotion.
- **Tier B — Verified Live + Estimated Calc.** Verified memory layout plus damage numbers capped at an `ESTIMATED` ceiling. Currently Heart & Soul 2.0.5 (live party/battle/map and battle-state reads enabled; verified arithmetic/oracle evidence across the admitted set, production ceiling `ESTIMATED`) and Pokémon Unbound 2.1.1.1 (exact-hash-gated Singles ordinary-hit `ESTIMATED` mode enabled; live battle-state reads disabled on the shipped profile with `battleStateReadVerified = false`).

Runtime trust still uses three explicit states:

- **Verified** — exact game/version SHA-256 is tested and supported
- **Recognized / Unverified** — DualDex recognizes the game, but the exact build is not confirmed (emulation only)
- **Unsupported** — emulation works, but live companion features are disabled

See [docs/EARLY_ACCESS_PLAN.md](docs/EARLY_ACCESS_PLAN.md) for the full roadmap and execution matrix.

## Controls

Standard GBA controls are mapped to the AYN Thor's physical controls: **D-Pad / Left Stick**, **A / B** (with a Settings toggle to swap physical A/B layout on AYN/Retroid handhelds), **L1 / R1**, **Start**, and **Select**. **Button X / Y** are forwarded to libretro (`RETRO_DEVICE_ID_JOYPAD_X` / `Y`), which the shipped mGBA core maps to **Turbo A / Turbo B** (not an app menu shortcut).

App-level shortcuts are implemented on `main`; only the **L2 / R2** trigger mode is configurable in Settings (`Settings -> Controls`):

- **L2 / R2** — behaviour follows the Settings "L2 / R2 Behavior" mode:
  - **Quick Save / Load** (default): L2 quick-saves, R2 quick-loads (refuses stale-ROM saves; Quick Load is disabled in RetroAchievements Hardcore mode)
  - **Speed Down / Up**: L2 steps emulation speed down, R2 steps it up (`1x`–`4x`)
  - **Hold Slow / Fast**: holding L2 runs at `0.5x` slow-mo; holding R2 runs at `4x` fast-forward
  - **Disabled**: L2 / R2 perform no action
- **Select + R1** — fixed hotkey chord (not configurable) that toggles fast-forward between `1x` and your last fast-forward step (with Smart fast-forward optionally dropping to `1x` in menus and on the region map)
- Shortcut inputs (**L2**, **R2**, and whichever button — **Select** or **R1** — completes the **Select + R1** chord) are consumed by DualDex and withheld from the GBA core

Further remapping and per-game binding options remain post-beta backlog. Shortcut behaviour is still subject to the remaining hardware soak before `0.9.0-beta.1`.

The companion itself can be controlled through the Thor's bottom touchscreen (plus the optional translucent on-screen GBA touch overlay in `Auto` / `Always` / `Never` modes).

## Building DualDex

### Requirements

- Android SDK Platform 34 (`android-34`)
- Android NDK `27.2.12479018`
- CMake `3.22.1`
- OpenJDK 17

### Clone and build

```bash
git clone https://github.com/Sonoran-Solutions/dualdex.git
cd dualdex

./ci.sh test     # native reader + H&S tracker + QuickJS calculator + data-pack
                 # generator tests + Kotlin tests
./ci.sh build    # assemble the debug APK
./ci.sh all      # test, then build
./ci.sh release  # assemble the production-signed release APK (requires
                 # external signing credentials; fails closed if missing)
```

`./ci.sh` is the canonical, fail-closed build/test contract and is what GitHub
Actions runs. The underlying Gradle tasks are `testDebugUnitTest` and
`assembleDebug`.

`./ci.sh test` runs five disjoint suites and reports them separately: the
native reader runner, the H&S tracker selftests, the host QuickJS damage
calculator suite (the real engine, linked against the pinned QuickJS submodule
and executing the shipped `calc_bundle.js`), the H&S data-pack generator
tests (the real extraction code against synthetic fixtures, pinning the
fail-closed ability-enum parser contract), and the Kotlin unit tests. The
QuickJS submodule is required by `test` as well as `build`; `ci.sh` initializes
and verifies it at the recorded commit before compiling.

The debug APK is written to:

```text
app/build/outputs/apk/debug/app-debug.apk
```

Release builds are covered in [RELEASE_ENGINEERING.md](RELEASE_ENGINEERING.md),
which documents the permanent application ID, the versioning policy, the
fail-closed release-signing workflow, and artifact verification.

### Native parser tests

```bash
gcc -O2 \
  -I native/include \
  native/src/pokemon_reader.c \
  native/src/pokemon_text.c \
  native/tests/test_pokemon_reader.c \
  -o native/test_runner

./native/test_runner
```

### QuickJS calculator tests

`./ci.sh test` is the supported way to run the calculator suite; it compiles
`native/src/js_calc_engine.c` against `native/quickjs` and runs
`native/tests/test_js_calc.c` against `app/src/main/assets/calc_bundle.js`.
Fixture coverage, expected-value provenance, the `field.gameType` input
contract, and the bundle regeneration recipe are documented in
[docs/QUICKJS_CALCULATOR_TESTS.md](docs/QUICKJS_CALCULATOR_TESTS.md).

## ROMs, saves, and game files

DualDex does not include Pokémon ROMs, BIOS files, or other commercial game data. You are responsible for supplying your own legally obtained game files.

Because DualDex is still pre-beta, keep external backups of any save files you care about. Save safety and recovery are release blockers for the first public beta.

Android's save-only backup and device-transfer policy, including its cloud-backup limits, is documented in [docs/ANDROID_BACKUP_POLICY.md](docs/ANDROID_BACKUP_POLICY.md).

## Project roadmap

The immediate goal is **`0.9.0-beta.1` Early Access on the AYN Thor**, with the owner-approved ROM list above. The full plan lives in [docs/EARLY_ACCESS_PLAN.md](docs/EARLY_ACCESS_PLAN.md).

### What is done

1. **Heart & Soul 2.0.5 core integration** — exact trust, live party/battle/map, bounded calculator (`ESTIMATED` ceiling, frozen).
2. **Navigator + in-game-style Party slots.**
3. **Save safety foundations** — SHA-256 ROM identity, atomic saves, SAF mirror, save-only backup/device-transfer allowlists, stale-observation rejection.
4. **`#153` quick wins** — smart fast-forward, hotkey chords, frontend launch, save sharing, GitHub Releases updater, ten save-state slots, status bar, touch overlay, foe-team panel, L2/R2 quick save/load.
5. **Unbound 2.1.1.1 baseline** — exact candidate SHA-256 trust, native party/location/map-name reads (`battleStateReadVerified = false`), and `ESTIMATED` Singles ordinary-hit calculator enabled (`UNBOUND_CFRU_SOURCE_APPROXIMATE`).

### What `0.9.0-beta.1` still requires

1. **Finalize Unbound beta posture** — document the current `ESTIMATED` Singles scope (with `battleStateReadVerified = false` / live battle-state reads disabled on the shipped profile) for beta, or complete exact-ROM table/oracle verification.
2. **Complete the general release blockers** — signing, diagnostics, tester rings, upgrade-path testing, and the remaining save-recovery edge cases.
3. **Clear the AYN Thor hardware `HOLD` and restore gates** — close outstanding §5 matrix rows/subchecks and the continuous `>= 60`-minute soak (`F1`) in [docs/THOR_HARDWARE_ACCEPTANCE.md](docs/THOR_HARDWARE_ACCEPTANCE.md), plus disposable-device cloud/device-transfer restore (`not run`).
4. **Cut `0.9.0-beta.1-rc1` and promote the exact tested artifact** to `0.9.0-beta.1`.

### Deferred to post-beta

- **R.O.W.E. (#59)** — experimental player-party reader merged on `main` (PR #217); base-stat, verified move-category/calculator, battle-state, and Thor verification remain deferred to post-beta, keeping the beta honest.
- **Quota-aware cloud backup (#186/#194)** — design spike only today.

The compatibility architecture intentionally scales in parallel: the declarative `gamedata/` reader ([#8](https://github.com/Sonoran-Solutions/dualdex/issues/8)), Tier B estimated-calculator onboarding, and the Nuzlocke / best-switch / auto-patcher / diagnostics tracks run alongside the release gates and land in `0.9.0-beta.1` only if green and Thor-verified, otherwise in `0.9.0-beta.2` without delaying the beta.

### Post-beta roadmap

These issues record the longer-term backlog and retain their individual priorities and prerequisites; the one-line summaries below are not a schedule. New feature work does not enter the frozen release candidate. Most of [#153](https://github.com/Sonoran-Solutions/dualdex/issues/153) is now implemented on `main`; remaining polish and any gaps stay governed by [#14](https://github.com/Sonoran-Solutions/dualdex/issues/14) and [#75](https://github.com/Sonoran-Solutions/dualdex/issues/75). [#155](https://github.com/Sonoran-Solutions/dualdex/issues/155) remains post-1.0 research after the medium-effort work in [#154](https://github.com/Sonoran-Solutions/dualdex/issues/154). They came out of an October 2026 review of [PokeDaisey](https://github.com/lidor30/pokedaisey), a comparable dual-screen GBA companion; that project is GPLv3 with an attribution clause, so DualDex re-implements the ideas and transcribes only factual data (addresses, struct offsets) with citation.

- [#150](https://github.com/Sonoran-Solutions/dualdex/issues/150) **RetroAchievements.** The full achievement list, progress, rich presence and unlock popups live on the companion screen instead of covering the game. Hardcore mode has to disable state loading, cheats and interactive battle controls.
- [#151](https://github.com/Sonoran-Solutions/dualdex/issues/151) **Party tab in the game's own party-menu style.** Slot frames, backdrop, status icons, mini sprites and small font drawn on the GBA pixel grid at an integer scale; Heart & Soul first because its pinned source already supplies every asset, subject to confirming the H&S authors' licence for any bundled art, otherwise extracted from the player's ROM at runtime as vanilla FireRed/Emerald must be. This is the Party gate for the Navigator shell in [#133](https://github.com/Sonoran-Solutions/dualdex/issues/133).
- [#152](https://github.com/Sonoran-Solutions/dualdex/issues/152) **Bootstrap additional games.** Make the profile JSON drive the native reader ([#8](https://github.com/Sonoran-Solutions/dualdex/issues/8)), add headless RAM-fixture capture tooling, and use transcribed address data as a head start for [#59](https://github.com/Sonoran-Solutions/dualdex/issues/59) and [#60](https://github.com/Sonoran-Solutions/dualdex/issues/60). Verification stays fixture-backed and exact-hash gated.
- [#153](https://github.com/Sonoran-Solutions/dualdex/issues/153) **Quick wins — largely shipped on `main`.** Smart fast-forward, hotkey chords, touch overlay, save-state thumbnails, status bar, frontend launch intents, save sharing with other emulators, a GitHub Releases updater, a foe-team panel, and L2/R2 quick save/load. Remaining items (unscoped undo, auto-resume edge cases) stay in the issue rather than on the beta critical path.
- [#154](https://github.com/Sonoran-Solutions/dualdex/issues/154) **Medium-effort additions.** Touch battle controls without cursor reads, a hint-first spoiler-safe guide, a Pokédex tab, the game's own region map, pixel-style chrome, bag and trainer-card data.
- [#155](https://github.com/Sonoran-Solutions/dualdex/issues/155) **Ambitious or research, post-1.0.** Normal-tempo music during fast-forward, a pixel-exact trainer card, a ROM-side telemetry struct, rewind, and calculator-based switch suggestions.

- [Early Access plan and execution matrix](docs/EARLY_ACCESS_PLAN.md)
- [Public beta release checklist](RELEASE_CHECKLIST.md)
- [UI design audit](UI_DESIGN_AUDIT.md)
- [Future platform roadmap](FUTURE_PLATFORM_ROADMAP.md)
- [Post-beta Enhanced Battle Console](POST_BETA_ENHANCED_BATTLE_CONSOLE.md)

Long term, the goal is to make DualDex a multi-generation Pokémon companion platform rather than keeping it permanently tied to GBA. The broader platform roadmap remains separated from this GBA pre-beta sequence so DS/3DS/Switch work does not become feature creep before the first release.

## Technical documentation

- [ARCHITECTURE.md](ARCHITECTURE.md) — current emulator, native-memory, rendering, and companion architecture
- [CONTRIBUTING.md](CONTRIBUTING.md) — information for contributing code and ROM profiles

## Contributing

DualDex is still early, so bug reports and testing feedback are useful, especially around save behavior, ROM compatibility, battle tracking, and AYN Thor hardware behavior.

If you're reporting a ROM-hack compatibility issue, include the exact hack version whenever possible. Do not upload ROM files to GitHub issues.

## License

DualDex is licensed under the [MIT License](LICENSE).

The bundled mGBA libretro core is licensed separately under the [Mozilla Public License 2.0](https://www.mozilla.org/MPL/2.0/). Additional third-party notices and dependency provenance are being prepared as part of the public release process.

DualDex is an independent open-source project and is not affiliated with Nintendo, The Pokémon Company, Game Freak, AYN, or individual ROM-hack authors.
