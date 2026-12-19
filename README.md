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
> - **Pokémon Unbound 2.1.1.1:** exact candidate SHA-256 (`7aa25bbf…739f7`), native party/location/map-name reading, 2-boot-verified live battle reads (`battleStateReadVerified = true`, wild single `0x4` + two-opponent trainer double `0x20000D`) and read-only Battle UI + action/move cursors (`battleUiVerified = true`, `commandCursorVerified = true`, `moveCursorVerified = true`, `interactiveControlsVerified = false`), `25 × 30 × 58`-byte CFRU PC Box reading, a host CFRU damage oracle corpus, and production calculator **`ESTIMATED` mode** (Singles ordinary-hit, capped at `ESTIMATED` with `UNBOUND_CFRU_SOURCE_APPROXIMATE`); exact-ROM table/Thumb oracle parity and Thor hardware verification remain open.
> - **Waves 1–3 differentiators & ROM onboarding pipeline (merged on `main` @ `2b0507d`, pending Thor verification):** declarative `gamedata/` native reader (`#8`, `#152`), Nuzlocke tracker + gravestone Party UI, Calc-Driven Best Switch panel, in-app BPS/UPS ROM patcher, `Copy Diagnostics` + multi-handheld display selection, PC Box viewer + Send-to-Calc, vendored MIT RetroAchievements (`rcheevos v12.5.0`) with Hardcore policy, CFRU/expansion/vanilla-inplace extractors + runtime ROM table hydration, clean-room 4bpp `RomIconDecoder` / `RomIconCache` (runtime decoder landed; production currently renders fallback artwork until verified ROM icon-table layouts are populated) & Live Pokédex, experimental R.O.W.E. v2.1.9.1 player-party support (calculator requests stay fail-closed until verified move categories exist), and CI-enforced mGBA core deduplication (`#19`).
> - **Wave 4 (`e218316`) & Wave 5 (`7d13aaa` + PR 5, pending Thor verification):**
>   - **Wave 4 (`#219`):** Live Bag & Trainer Card native reader + UI, hint-first spoiler-safe Guide tab (`GuideEngine` / `GuideScreenView`), bounded `RewindBuffer` & WSOLA pitch-steady Fast-Forward audio (`PitchSteadyAudioProcessor`), `VanillaTouchBattleController`, and clean-room LZ77 runtime Region Map extractor (`RomRegionMapExtractor`).
>   - **Wave 5 (`#221`):** GBA pixel-grid Party tab (`PartyScreenView`, `PartySlotModel`) & clean-room procedural pixel chrome (`PixelChrome`, `DualDexTheme`, `DualDexComponents`, `#178`-safe; Thor visual check & optional ROM-art phase 2 remain open).
>   - **Wave 5 (`#222`):** Dedicated single-owner emulator thread (`EmulatorThreadExecutor`) & serialized command queue in `LibretroCoreCoordinator` with mutex-guarded framebuffer & audio snapshot reads that bypass the emulator command queue (`#5`; Thor long-soak gate remains open).
>   - **Wave 5 (`#220`):** Verified mGBA core provenance (`CoreProvenance` + stripped APK SHA-256 verification in `ci.sh`) & safe ROM title in `DiagnosticsFormatter`; reconciled Settings controller mappings (`X/Y -> Turbo A/Turbo B (mGBA core)`, dual-trigger `HoldSpeedState`); `#75` emulator-neutral `Import .sav` wording, pre-staged `Export / Backup All Saves` ZIP with `SecureDirectoryStream` + checksummed `manifest.json`, persistent schema versioning (`StorageSchemaMigration` v1) with read-only downgrade guard, `UserFacingErrorMapper`, serialized `SaveShareStore`; and `OfflineGuideContent` / `DocsWebViewPolicy` HTTPS hardening (`DocsScreenView`).
>   - **Wave 5 (`#223` & PR 5):** Production runtime wiring of `RewindBuffer` (`Select + L1` / `L2` / `Off`, Hardcore enforcement clearing rewind history) and `VanillaTouchBattleController` (`interactivePolicyLock`, tri-state `BattlePresence` Run feedback — **note: while all 16 verified ROM profiles now have `battleStateReadVerified = true` and 12 also have read-only `battleUiVerified = true`, interactive button injection stays fail-closed across vanilla, CFRU, and Expansion profiles with `interactiveControlsVerified = false` and `moveSelectionVerified = false`; only Heart & Soul 2.0.5 enables `moveSelectionVerified = true`**), plus the inline `#178`-safe About section, [Privacy Policy](docs/PRIVACY_POLICY.md), sideloading install instructions, and FAQ/troubleshooting.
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

**H&S calculator status:** The H&S calculator completed its planned pre-beta baseline with verified arithmetic/oracle evidence across 422 admitted move IDs and a 2,523-scenario oracle corpus, while its live-session production ceiling remains **`ESTIMATED`**. On **2026-12-17**, the project owner explicitly waived the post-beta precondition and lifted the pre-beta freeze early (`state: "lifted-by-owner"`) so bounded, source-audited move/ability/item backlog work can proceed while monotonically preserving the 422-move baseline and 14 hash-locked pre-beta evidence artifacts. See [docs/CALCULATOR_BETA_FREEZE.md](docs/CALCULATOR_BETA_FREEZE.md) and [docs/HNS_CALCULATOR_FINAL_PREBETA_ACCEPTANCE.md](docs/HNS_CALCULATOR_FINAL_PREBETA_ACCEPTANCE.md).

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

DualDex currently bundles 17 ROM profiles (16 exact-hash verified + 1 unverified):

- **Vanilla Gen 3 (Tier A):** Pokémon Emerald (exact), Pokémon FireRed (exact rev 0/1), Pokémon LeafGreen (exact v1.1), Pokémon Ruby (exact v1.0/1.1), Pokémon Sapphire (exact v1.0/1.1) — all 5 have `battleStateReadVerified = true`; Emerald, LeafGreen, Ruby, and Sapphire also have read-only `battleUiVerified = true` / `commandCursorVerified = true` / `moveCursorVerified = true` (`interactiveControlsVerified = false`).
- **Vanilla In-Place Hacks:** Pokémon Emerald Legacy (exact), Pokémon Emerald Kaizo (exact) — `battleStateReadVerified = true` and read-only `battleUiVerified = true` (`interactiveControlsVerified = false`).
- **Heart & Soul (Tier B):** Pokémon Heart & Soul (exact `Release-v2.0.5`) — `battleStateReadVerified = true`, `battleUiVerified = true`, `moveSelectionVerified = true`, bounded `ESTIMATED` calculator (422-move monotonic floor).
- **CFRU Hacks (Tier B):** Pokémon Unbound (exact 2.1.1.1 candidate), Pokémon Radical Red (exact 4.10), Pokémon GS Chronicles (exact 2.7.6), Pokémon Odyssey (exact 4.1) — all 4 have 2-boot-verified `battleStateReadVerified = true`, read-only `battleUiVerified = true` / `commandCursorVerified = true` / `moveCursorVerified = true` (`interactiveControlsVerified = false`), PC Box reading (`25 × 30 × 58` on Unbound/Radical Red/GS Chronicles; `14 × 30 × 80` on Odyssey), and `ESTIMATED` calculators (`UNBOUND_CFRU` / `CFRU_TIER_B`; see [docs/CFRU_LIVE_BATTLE_EVIDENCE.md](docs/CFRU_LIVE_BATTLE_EVIDENCE.md)).
- **pokeemerald-expansion Hacks (Tier B):** Pokémon R.O.W.E. (exact 2.1.9.1 Experimental — also has read-only `battleUiVerified = true` and `21 × 30 × 52` PC Box), Pokémon Emerald Imperium (exact 1.3.1), Pokémon Emerald Seaglass (exact 3.0), Pokémon Lazarus (exact 2.0) — all 4 have `battleStateReadVerified = true` and `EXPANSION_TIER_B` (`ESTIMATED`).
- **Unverified:** Pokémon Ghost Grey (`isVerified = false`, no hashes — recognized/unverified, emulation only; no support claimed).

Profile presence does **not** mean every release of that game or hack is verified. Exact-version detection, memory-layout validation, and calculator accuracy are required before a profile can make authoritative companion claims.

For `0.9.0-beta.1` the owner-approved ROM list is **exact Vanilla FireRed, exact Vanilla Emerald, exact Heart & Soul 2.0.5, and exact Pokémon Unbound 2.1.1.1**.

- **R.O.W.E. (#59)** is **not** a `0.9.0-beta.1` blocker; exact-hash `rowe.json` (`R.O.W.E. v2.1.9.1 Experimental`) ships with verified 76-byte player & enemy party decoding (`PKMN_STORAGE_ROWE_76`), 96-byte `gBattleMons`, `SaveBlock1` location, Singles wild + trainer live battle & read-only Battle UI + cursors (`battleStateReadVerified = true`, `battleUiVerified = true`, `interactiveControlsVerified = false`), `21 × 30 × 52`-byte PC Box storage, and ROM-verified `RoweBaseStatsTable`/`RoweMoveMetaTable` powering `EXPANSION_TIER_B` (`ESTIMATED` Singles ordinary-hit; Doubles and adaptive `split == 3` moves remain fail-closed; Thor hardware testing remains open).
- **Quota-aware cloud backup (#186/#194)** is deferred to post-beta; local atomic saves, device-to-device allowlists, and save sharing cover Early Access needs.

Compatibility is organised in tiers so new hacks can onboard without a full calculator-oracle campaign first:

- **Tier A — Verified Live + Exact Calc.** Verified memory layout and a source/oracle-verified `VERIFIED` damage calculator (or an explicit, fail-closed calculator refusal). Currently the exact Vanilla Gen 3 builds (FireRed, Emerald, LeafGreen, Ruby, Sapphire) hold `VERIFIED` Gen 3 calculator capability with live battle-state reads enabled (`battleStateReadVerified = true`; interactive controls remain `false`). Unbound would require exact-ROM table/Thumb oracle verification before promotion beyond `ESTIMATED`.
- **Tier B — Verified Live + Estimated Calc.** Verified memory layout plus damage numbers capped at an `ESTIMATED` ceiling. Currently Heart & Soul 2.0.5 (`ESTIMATED` live-session ceiling, 422-move monotonic floor), the 4 CFRU hacks (Unbound 2.1.1.1, Radical Red 4.10, GS Chronicles 2.7.6, Pokémon Odyssey 4.1), and the 4 pokeemerald-expansion hacks (R.O.W.E. 2.1.9.1, Emerald Imperium 1.3.1, Emerald Seaglass 3.0, Pokémon Lazarus 2.0).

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
  - **Hold Slow / Fast**: holding L2 runs at `0.5x` slow-mo; holding R2 runs at `4x` fast-forward (handled via `HoldSpeedState`)
  - **Disabled**: L2 / R2 perform no action
- **Select + R1** — fixed hotkey chord (not configurable) that toggles fast-forward between `1x` and your last fast-forward step (with Smart fast-forward optionally dropping to `1x` in menus and on the region map)
- **Rewind (`Select + L1`, `L2`, or `Off`)** — configurable in `Settings -> Emulation -> Rewind Hotkey` when Rewind is enabled (disabled and history cleared automatically while RetroAchievements Hardcore mode is active; setting Rewind Hotkey to `L2` overrides the `L2 / R2` trigger shortcut for `L2`)
- Shortcut inputs (**L2**, **R2**, and whichever button completes the **Select + R1** or **Select + L1** chord) are consumed by DualDex and withheld from the GBA core

Further remapping and per-game binding options remain post-beta backlog. Shortcut behaviour is still subject to the remaining hardware soak before `0.9.0-beta.1`.

The companion itself can be controlled through the Thor's bottom touchscreen (plus the optional translucent on-screen GBA touch overlay in `Auto` / `Always` / `Never` modes).

## Installing DualDex (Android / AYN Thor Sideloading)

> **Note:** Pre-beta `0.9.0-beta.1` has not shipped yet. Only install builds compiled from source or official releases published on the [GitHub Releases](https://github.com/Sonoran-Solutions/dualdex/releases) page. Android refuses to install a release-signed APK over a debug-signed APK (or vice versa): switching signers requires **uninstalling** the existing app, which permanently deletes its app-private storage. **More → Saves → Export / Backup All Saves** archives only canonical `.sav` and `.state` files under `saves_v2/` (it does **not** include legacy `saves/` / `saves_fallback/` files or `.bak` recovery copies), so verify you have exported or copied every save you need before uninstalling.

1. **Enable sideloading ("Install unknown apps"):**
   - Download or transfer the DualDex `.apk` onto your AYN Thor or Android handheld.
   - Open the `.apk` from your file manager or browser. When Android prompts you, tap **Settings** and enable **Allow from this source** for that file manager/browser (or configure **Settings → Apps → Special app access → Install unknown apps**).
   - If you also use DualDex's built-in GitHub Releases updater later, Android will prompt you to grant **Install unknown apps** to DualDex itself (`Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES`).
2. **Launch DualDex & verify dual-screen setup:**
   - Open **DualDex**. On dual-screen handhelds such as the AYN Thor, the main top screen hosts the GBA emulator (`MainActivity`) while the secondary bottom display opens `CompanionPresentation` automatically via `DisplaySelectionPolicy`.
   - On single-display devices (or if no presentation display is attached), DualDex falls back to a split-screen layout.
3. **Select your ROMs folder (SAF):**
   - DualDex ships **zero ROMs or BIOS files**. Supply your own legally obtained `.gba` ROMs.
   - On the companion **Library** tab, tap **ROM Folder** (to grant persistent Storage Access Framework read access to a folder of `.gba` files and tap **Refresh**) or **Open ROM File** to pick a single `.gba` file directly.
4. **Optional: Configure Save Storage mirroring & Save Sharing (SAF):**
   - By default, DualDex stores canonical SHA-256-keyed battery saves (`.sav`) and save states in private internal app storage.
   - In **More → Saves** (or **More → Settings → Save Storage**), you can optionally tap **Choose Folder** to mirror saves to a shared external folder (for example in `Documents`) or **Share Folder** under **Share With Other Emulators** to exchange `<rom>.sav` / `<rom>.srm` files with RetroArch/mGBA/Pizza Boy/My Boy.
   - Use **More → Saves → Export / Backup All Saves** periodically to create a checksummed `.zip` backup archive with `manifest.json`.

## FAQ & Troubleshooting

- **I see an invalid ROM, missing core, or save error message.**
  - DualDex maps internal storage and core errors through `UserFacingErrorMapper` without exposing raw stack traces.
  - *Missing core (`libmgba_libretro.so`):* Reinstall an APK built for your device ABI (`arm64-v8a` for AYN Thor/Android handhelds, `x86_64` for emulators).
  - *Invalid ROM:* Confirm the file is an uncompressed, readable `.gba` ROM (use **Patch ROM (.bps/.ups)** in **Library** if you have a base ROM and patch file).
  - *Invalid battery save (`.sav`):* GBA saves must match the game's expected cartridge save size (for example 64 KiB or 128 KiB). Choose a matching `.sav` exported from a standard GBA emulator.
- **Why are Rewind, Save-State Loads, Cheats, and Interactive Battle Controls disabled?**
  - Check **More → Achievements**: when **RetroAchievements Hardcore mode** is active, DualDex enforces Hardcore policy by locking **Rewind** (and clearing rewind history), blocking **Save-State Loads** (including Quick Load and automatic resume states), disabling **Cheats**, and keeping **Interactive Battle Controls** read-only. Switch to Softcore or sign out of RetroAchievements if you want those features unlocked.
  - Also note: for **Interactive Battle Controls**, **zero** shipped profiles currently enable `interactiveControlsVerified = true`, and only Heart & Soul 2.0.5 enables `moveSelectionVerified = true`. Vanilla, CFRU, and Expansion profiles remain **read-only** for battle UI/cursor observation (`moveSelectionVerified = false`, `interactiveControlsVerified = false`) even when allowed in Settings until per-ROM interactive input proofs are completed.
- **Why did Save Sharing report a conflict instead of overwriting `<rom>.sav`?**
  - `SaveShareStore` uses a **never-clobber** rule: DualDex only overwrites the shared `<rom>.sav` / `<rom>.srm` if it is missing, identical to DualDex's save, or unchanged since DualDex's last export. If another emulator modified the shared file, DualDex leaves it untouched and reports a conflict until you open **More → Saves** and tap **LOAD SAVE** under **Share With Other Emulators** (which backs up your current save as `<rom>.backup-<date>.sav` first).
- **Why did DualDex say my settings/saves are read-only from a newer version?**
  - DualDex embeds persistent storage and settings schema versions (`StorageSchemaMigration`). If you downgrade to an older DualDex build whose supported schema version is lower than the one on disk, DualDex enters read-only schema protection (`isSchemaReadOnly`) and blocks preference/destructive migration writes to protect your newer data. Reinstall the newer DualDex version (or export your saves first).
- **The bottom companion display disconnected or disappeared after sleep/lid fold.**
  - If the secondary `CompanionPresentation` closes or detaches during display transitions, DualDex shows a **Restore Companion** button in the top-right corner of the main emulator screen when a presentation display is available. Tap it to reattach `CompanionPresentation` without interrupting your running game.
- **How do I report a bug without leaking ROMs or saves?**
  - Open **More → Settings → About & Diagnostics**, tap **Copy Diagnostics** (which copies sanitized version, core provenance, display, ROM SHA-256, and capability flags to your local clipboard—never ROM bytes, file paths, or save contents), then tap **Report a Bug** (or open a [GitHub issue](https://github.com/Sonoran-Solutions/dualdex/issues/new)) and paste the diagnostics block.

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

Because DualDex is still pre-beta, keep external backups of any save files you care about (**More → Saves → Export / Backup All Saves** creates a checksummed ZIP archive + `manifest.json` of canonical `.sav` and `.state` files under `saves_v2/`; legacy `saves/` / `saves_fallback/` files and `.bak` recovery copies are outside that archive, so verify every save you need before uninstalling). Save safety and recovery are release blockers for the first public beta.

Android's save-only backup and device-transfer policy, including its cloud-backup limits, is documented in [docs/ANDROID_BACKUP_POLICY.md](docs/ANDROID_BACKUP_POLICY.md). Network and local-data handling are documented in [docs/PRIVACY_POLICY.md](docs/PRIVACY_POLICY.md).

## Project roadmap

The immediate goal is **`0.9.0-beta.1` Early Access on the AYN Thor**, with the owner-approved ROM list above. The full plan lives in [docs/EARLY_ACCESS_PLAN.md](docs/EARLY_ACCESS_PLAN.md).

### What is done

1. **Heart & Soul 2.0.5 core integration** — exact trust, live party/battle/map, bounded calculator (`ESTIMATED` ceiling, frozen).
2. **Navigator + in-game-style Party slots.**
3. **Save safety foundations** — SHA-256 ROM identity, atomic saves, SAF mirror, save-only backup/device-transfer allowlists, stale-observation rejection.
4. **`#153` quick wins** — smart fast-forward, hotkey chords, frontend launch, save sharing, GitHub Releases updater, ten save-state slots, status bar, touch overlay, foe-team panel, L2/R2 quick save/load.
5. **Unbound 2.1.1.1 & 16-ROM compatibility expansion** — exact candidate SHA-256 trust, native party/location/map-name/PC-Box reads, 2-boot-verified live battle reads (`battleStateReadVerified = true`) and read-only Battle UI + cursors (`battleUiVerified = true`, `interactiveControlsVerified = false`), and `ESTIMATED` Singles ordinary-hit calculator (`UNBOUND_CFRU_SOURCE_APPROXIMATE`); all 16 verified Gen 3 / CFRU / Expansion profiles now have `battleStateReadVerified = true` (with Ghost Grey staying unverified).

### What `0.9.0-beta.1` still requires

1. **Finalize Unbound beta posture** — document the current `ESTIMATED` Singles scope (with live battle-state & read-only Battle UI verified, `interactiveControlsVerified = false`) for beta, or complete exact-ROM Thumb oracle verification.
2. **Complete the general release blockers** — signing, diagnostics, tester rings, upgrade-path testing, and the remaining save-recovery edge cases.
3. **Clear the AYN Thor hardware `HOLD` and restore gates** — close outstanding §5 matrix rows/subchecks and the continuous `>= 60`-minute soak (`F1`) in [docs/THOR_HARDWARE_ACCEPTANCE.md](docs/THOR_HARDWARE_ACCEPTANCE.md), plus disposable-device cloud/device-transfer restore (`not run`).
4. **Cut `0.9.0-beta.1-rc1` and promote the exact tested artifact** to `0.9.0-beta.1`.

### Deferred to post-beta

- **R.O.W.E. (#59)** — exact-hash `rowe.json` now ships with 76-byte player & enemy party decoding, Singles live battle + read-only Battle UI/cursors, `21 × 30 × 52` PC Box storage, and ROM-verified `EXPANSION_TIER_B` tables, while Thor hardware verification and interactive battle controls remain post-beta (not a `0.9.0-beta.1` blocker).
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
- [docs/PRIVACY_POLICY.md](docs/PRIVACY_POLICY.md) — zero-telemetry policy, opt-in network behavior, and local storage details
- [docs/MGBA_CORE_PROVENANCE.md](docs/MGBA_CORE_PROVENANCE.md) — pinned mGBA libretro core digests, build toolchain, and MPL-2.0 provenance

## Contributing

DualDex is still early, so bug reports and testing feedback are useful, especially around save behavior, ROM compatibility, battle tracking, and AYN Thor hardware behavior.

If you're reporting a ROM-hack compatibility issue, include the exact hack version whenever possible and paste the **Copy Diagnostics** block from **More → Settings**. Do not upload ROM files to GitHub issues.

## License

DualDex is licensed under the [MIT License](LICENSE).

The bundled mGBA libretro core is licensed separately under the [Mozilla Public License 2.0](https://www.mozilla.org/MPL/2.0/) (loaded dynamically at runtime via `dlopen()`). Vendored `rcheevos` (`v12.5.0`), `QuickJS-NG`, and the bundled `@smogon/calc` calculator library are MIT-licensed.

DualDex is an independent open-source project and is not affiliated with Nintendo, The Pokémon Company, Game Freak, AYN, or individual ROM-hack authors.
