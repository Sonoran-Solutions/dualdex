# DualDex

DualDex is an open-source Android emulator and live Pokémon companion. It plays GBA, GB, GBC and Nintendo DS games (see [Supported systems](#supported-systems)). It was built first for the **AYN Thor** dual-screen handheld, and it now also adapts to single-screen phones, tablets, foldables and external displays.

The project started from a simple idea: if the Thor already has a second screen, it should be doing something useful while you play. On a dual-screen handheld the top display runs the game and the bottom display shows live party information, battle tools, damage calculations, documentation, saves and other game-specific companion features. On a single screen, DualDex fits the game and the companion into one window (a docked rail, a stacked pane, a modal sheet or a compact battle glance strip), depending on the window's measured size and posture.

For supported ROM profiles, DualDex reads game state directly from the emulator, so your party or current opponent appears in the companion without being entered by hand.

> **Project status:** DualDex is preparing its first Early Access build, **`0.9.0-beta.1`**, which has **not shipped yet**. The development identity is still `0.9.0-dev`.
>
> **Already on `main`:**
> - **Heart & Soul 2.0.5** is complete. Exact `Release-v2.0.5` (upstream commit `1f42b74dff…`) at ROM SHA-256 `edf76ecf2a1c23a65c62ab63b1c0e775965978c81baeed20e249e96b3417679b` is the only H&S build trusted for live memory reads. Its live companion, battle, map and bounded calculator integration has verified arithmetic/oracle evidence across the admitted set and an `ESTIMATED` live-session calculator ceiling ([docs/HNS_CALCULATOR_FINAL_PREBETA_ACCEPTANCE.md](docs/HNS_CALCULATOR_FINAL_PREBETA_ACCEPTANCE.md)).
> - **16 exact-hash verified ROM profiles** (plus 6 unverified profiles: Ghost Grey is emulation only, and five next-wave hacks add a manual calculator but no live reads). All 16 verified profiles have verified live battle-state reads and Battle UI/cursor observation. 15 of the 16 are strictly read-only; only **Heart & Soul 2.0.5** enables Singles tap-to-select move injection (`moveSelectionVerified = true`, through `BattleInputAdapter.executeSelectMove` when enabled in Settings outside RetroAchievements Hardcore). Full interactive touch and party controls (`interactiveControlsVerified` / `partySwitchVerified`) stay fail-closed everywhere (see [ROM profiles](#rom-profiles)).
> - **Adaptive dual-screen and single-screen UI** (adaptive Phases 0–4): session continuity across rotation and fold changes, `DisplayLayoutPolicy` layouts for phones, tablets, foldables and external monitors, an explicit input-ownership router, touch controls v2, a battle glance HUD and compact companion chrome. Hardware acceptance on phones, tablets and foldables is still pending (see [Adaptive layouts](#adaptive-layouts-dual-screen-and-single-screen)).
> - **Navigator** companion shell with in-game-style Party slots and a DS-style 2×2 battle move grid with tap-to-select moves.
> - **Save safety:** SHA-256 ROM identity, atomic battery saves, SAF mirror, session identity binding with stale-observation rejection, save-only Android backup/device-transfer allowlists, and an `Export / Backup All Saves` ZIP with a checksummed manifest.
> - **Quick wins and differentiators:** smart fast-forward, hotkey chords, frontend launch, save sharing, GitHub Releases updater, ten save-state slots with thumbnails, status bar, touch overlay, foe-team panel, L2/R2 quick save/load, declarative `gamedata/` native reader, Nuzlocke tracker, Calc-Driven Best Switch panel, in-app BPS/UPS ROM patcher, `Copy Diagnostics`, PC Box viewer + Send-to-Calc, vendored MIT RetroAchievements (`rcheevos v12.5.0`) with Hardcore policy, Live Bag & Trainer Card, a hint-first spoiler-safe Guide tab, bounded rewind, pitch-steady fast-forward audio, a GBA pixel-grid Party tab, and a dedicated single-owner emulator thread.
>
> **`0.9.0-beta.1` ROM list (owner-approved):** exact Vanilla FireRed (rev 0/1), exact Vanilla Emerald, exact Heart & Soul 2.0.5, and exact Pokémon Unbound 2.1.1.1. **R.O.W.E. (#59)** is deliberately deferred to post-beta. **Quota-aware cloud backup (#186/#194)** is not a promised beta feature, but its agent is already registered in the manifest, so real-device Auto Backup and device-transfer checks must pass before a production release.
>
> The remaining beta gates are hardware and release work, not feature work. AYN Thor hardware acceptance remains at **HOLD** per [docs/THOR_HARDWARE_ACCEPTANCE.md](docs/THOR_HARDWARE_ACCEPTANCE.md): outstanding §5 matrix rows and subchecks and the continuous `>= 60`-minute soak `F1` are still open, as are the unrun disposable-device cloud/device-transfer restore checks. No build has been signed with the permanent production key yet. The operator procedure for these runs is [docs/QA_SOAK_RUNBOOK.md](docs/QA_SOAK_RUNBOOK.md). The Assistant has been removed from the build (source kept under `disabled/assistant/`), and under the [#17 cheat policy](docs/CHEAT_COMPATIBILITY.md) DualDex ships no built-in cheats without exact-target evidence.
>
> See [docs/EARLY_ACCESS_PLAN.md](docs/EARLY_ACCESS_PLAN.md) for the roadmap and parallel execution matrix, and [docs/HNS_ISSUE_40_CLOSURE_AUDIT.md](docs/HNS_ISSUE_40_CLOSURE_AUDIT.md) for exactly what is verified for H&S 2.0.5.

See [RELEASE_CHECKLIST.md](RELEASE_CHECKLIST.md) for the current release plan and the [open issues](https://github.com/Sonoran-Solutions/dualdex/issues) for known bugs and engineering work.

## What DualDex does

### Supported systems

| System | Emulation | Live companion | RetroAchievements |
|---|---|---|---|
| Game Boy Advance | Yes, bundled mGBA core | Yes, on exact-hash verified profiles | Yes, when the ROM has a set |
| Game Boy / Game Boy Color | Bundled mGBA core, including battery saves with real-time-clock data | Gen 1–2 profiles and readers are present. Live reads require runtime verification | Yes, when the ROM has a set |
| Nintendo DS | Bundled melonDS DS core with dual-screen layouts and touch controls | Gen 4–5 profiles and readers are present. Live reads require runtime verification | Yes, when the ROM has a set |

Core digests, toolchains and licences are documented in [mGBA provenance](docs/MGBA_CORE_PROVENANCE.md) and [melonDS DS provenance](docs/MELONDS_CORE_PROVENANCE.md).

### Emulation

DualDex uses **mGBA** for GBA, GB and GBC and **melonDS DS** for Nintendo DS.

Current emulator features include:

- Android `arm64-v8a` support for the AYN Thor and other Android devices, plus `x86_64` builds for development and testing
- OpenGL ES rendering
- Pixel-perfect, sharp bilinear, LCD-grid and CRT-style display options
- Audio through Android `AudioTrack`, with pitch-steady audio during fast-forward
- Fast-forward, battery saves and ten save-state slots with thumbnails
- Bounded rewind for GBA, GB and GBC
- ROM loading from Android storage (SAF) and from frontends such as ES-DE and Daijisho
- Battery-save import/export and save sharing with other emulators

### Live Pokémon companion

For recognized and supported game profiles, DualDex reads Pokémon data directly from emulated memory and shows it in the companion UI.

Depending on the game and profile, that can include:

- Current party, levels, moves, HP, stats, and IVs/EVs where applicable
- Active battle opponent and stat stages
- Type matchups
- Location and map information
- PC Box contents
- Automatic calculator attacker/defender data
- ROM-specific mechanics and custom species data

DualDex must never show confident-looking live data when the exact ROM layout has not been verified. Unsupported or unverified games still play normally, without unsafe companion parsing.

### Damage calculator

DualDex embeds `@smogon/calc` locally through QuickJS-NG. Calculations run on-device and need no network connection.

The calculator can use live party and opponent data when the active game profile provides it. It also supports common field settings such as weather, screens and critical hits. ROM hacks change much more than species names, so calculator behavior follows explicit per-game rulesets (`VANILLA_GEN3`, `HNS_2_0_5`, `UNBOUND_CFRU`, `EXPANSION_TIER_B`, `CFRU_TIER_B`) instead of assuming every GBA Pokémon game uses vanilla Gen 3 mechanics. Each result is labelled **Verified** or **Approximate**, and requests outside a ruleset's proven scope are refused rather than guessed.

| Ruleset | Used by | Result label |
|---|---|---|
| `VANILLA_GEN3` | 5 retail Gen 3 builds, plus Emerald Legacy and Emerald Kaizo | Verified ceiling for retail; Approximate for the two hacks and for live in-battle forecasts |
| `HNS_2_0_5` (Wave 3, 481 moves) | Heart & Soul 2.0.5 | Approximate |
| `UNBOUND_CFRU`, `CFRU_TIER_B` | Unbound; Radical Red, GS Chronicles, Odyssey | Approximate, Singles ordinary hits |
| `EXPANSION_TIER_B` | R.O.W.E., Emerald Imperium, Emerald Seaglass, Lazarus | Approximate, Singles ordinary hits |
| Gen 1 and Gen 2 | Game Boy and Game Boy Color calculator forms | Subject to the selected ruleset's scope |
| Gen 4 and Gen 5 | Nintendo DS calculator forms | Subject to the selected ruleset's scope |

**H&S calculator status:** The H&S calculator completed its planned pre-beta baseline with verified arithmetic/oracle evidence across 422 admitted move IDs and a 2,523-scenario oracle corpus, while its live-session production ceiling remains **`ESTIMATED`**. On **2026-12-17**, the project owner waived the post-beta precondition and lifted the pre-beta freeze early (`state: "lifted-by-owner"`). Bounded, source-audited backlog work has since grown the admitted set to 481 moves ([docs/HNS_POST_BETA_CALC_SLICE.md](docs/HNS_POST_BETA_CALC_SLICE.md)) while monotonically preserving the 422-move baseline and the 14 hash-locked pre-beta evidence artifacts. See [docs/CALCULATOR_BETA_FREEZE.md](docs/CALCULATOR_BETA_FREEZE.md) and [docs/HNS_CALCULATOR_FINAL_PREBETA_ACCEPTANCE.md](docs/HNS_CALCULATOR_FINAL_PREBETA_ACCEPTANCE.md).

### Companion tools

The companion currently includes:

- Party (GBA pixel-grid party screen, Nuzlocke gravestones)
- Battle console, foe-team panel and Calc-Driven Best Switch
- Damage calculator
- Map/location data and the game's region map
- PC Box viewer
- Pokédex with All / Caught / Seen / Unseen and type filters; species you have not seen stay masked
- Bag with search across pockets, and Trainer Card with a badge summary
- Spoiler-safe Guide and game documentation
- RetroAchievements list with progress, All / Locked / Unlocked / Missable filters and a banner naming what Hardcore locks
- Diagnostics inspector with a one-tap sanitized bug report
- Standalone Champions Companion under **More → Battle tools**
- Save management, settings and emulator options

**Assistant status:** Removed from the app build, navigation and Settings. Its implementation and tests are kept under `disabled/assistant/` for possible future reimplementation.

## Adaptive layouts (dual-screen and single-screen)

The adaptive architecture is specified in [docs/SINGLE_SCREEN_ADAPTIVE_PLAN.md](docs/SINGLE_SCREEN_ADAPTIVE_PLAN.md) and landed on `main` in adaptive Phases 0–4. Layout decisions come from the pure-JVM `DisplayLayoutPolicy`, which works from live `WindowMetrics`, window insets and `FoldingFeature` bounds rather than hardcoded device names.

**Dual-screen handhelds and external displays**

- **AYN Thor (primary target, zero-regression anchor):** the game runs on Display 0 and `CompanionPresentation` runs on Display 1. While an external companion display is active, `MainActivity` pins landscape.
- **External monitors (HDMI / USB-C / DeX):** `Settings → Adaptive Display & Touch → External Monitor Role` chooses whether an external monitor shows the **Companion** or the **Game**. Built-in handheld second screens always stay Companion.
- If the companion presentation detaches (for example after sleep or a display change), a **Restore Companion** button reattaches it without interrupting the game.

**Single-screen phones, tablets and foldables**

- **Phones:** portrait uses an aspect-fitted game, a battle glance strip and a bottom touch-control deck. Landscape defaults to game-dominant fullscreen with an opaque side-sheet companion, and you can opt into a docked rail.
- **Tablets:** landscape shows a persistent docked companion rail (`320 dp` and wider) beside the game, and portrait stacks the game above the companion. Split-screen and freeform windows re-resolve the layout without restarting.
- **Foldables (for example the Galaxy Z Fold family):** the cover screen uses the phone solver. The unfolded inner screen uses a rail or stack. Book posture (vertical half-open fold) splits along the crease, and tabletop posture (horizontal half-open fold) puts the game on the top half. Layout presets (**Auto**, **Docked Split**, **50/50 Crease**, **Clamshell Tabletop**, **Fullscreen**) are available from `Settings → Adaptive Display & Touch → Layout Override` and from the in-game **Save / Load** menu.

**Shared building blocks**

- **`EmulationSessionHolder` session continuity:** the running session (core, audio, SRAM/auto-resume, companion state) is retained across rotation, fold/unfold density changes, multi-window resize, display hot-plug and Activity recreation. The single `AdaptiveRootContainer` host never re-parents the live `GLSurfaceView`.
- **`InputOwnershipRouter`:** game, text entry, WebView, modal overlay and dialog focus are tracked explicitly. Typing in companion text fields never reaches the game, and unplugging a controller releases every held input.
- **`TouchOverlayView` v2:** dp-bounded controls (portrait deck, landscape pillarbox gutters, corner-anchored on tablets) with per-pointer pass-through and pressed visuals. Mode is **Auto / Always / Off / Hybrid**, and scale and opacity are adjustable.
- **`BattleGlanceHudView`:** a peek strip that shows the current matchup on single-screen layouts, with TalkBack-friendly matchup nodes.
- **`ChromeDensity.COMPACT`:** compact companion chrome with responsive Battle, Calc, PC Box, Map, Docs, Party and Settings panes for short (`340 dp`) and narrow (`320 dp`) windows.
- **Auto-pause:** `Auto-Pause on Modal Overlay` (on by default) pauses play when a full-screen modal sheet covers more than half of the video. Docked rails keep gameplay live.

The app targets `compileSdk`/`targetSdk 36` (`minSdk 28`), and both activities are resizeable for Android 16/17 large-screen behavior (owner decision `SD-4`). **Hardware status:** the adaptive work is covered by ROM-free unit and geometry fixture tests, but the plan's phone, tablet, foldable and Android 16/17 hardware acceptance matrix has **not** been signed off yet. Treat single-screen support as pre-beta until [docs/QA_SOAK_RUNBOOK.md](docs/QA_SOAK_RUNBOOK.md) records passing results.

## ROM profiles

DualDex bundles **44 ROM profiles** in [`app/src/main/assets/profiles/`](app/src/main/assets/profiles/), including 22 GBA, nine GB/GBC and 13 Nintendo DS profiles. The GBA profiles below include 16 exact-SHA-256 verified profiles and six unverified profiles. Of those six, Ghost Grey is emulation only, and Run & Bun, Inclement Emerald, Inflamed Red, FireRed: Rocket Edition and FireRed Omega can also calculate matchups you type in. Trust is always by SHA-256, never by filename or header title.

| Family | Profile (exact build) | Live battle / read-only Battle UI | Calculator | Evidence |
|---|---|---|---|---|
| Vanilla Gen 3 | Emerald (USA/Europe), FireRed (USA/Europe Rev 0 and Rev 1), LeafGreen (V1.1), Ruby (V1.1), Sapphire (Rev 2) | `battleStateReadVerified`, `battleUiVerified`, command/move cursors: **true** | `VANILLA_GEN3`, **Verified** ceiling for retail builds; live in-battle forecasts are capped at Approximate because badge boosts are not read | [VANILLA_CALCULATOR_EVIDENCE](docs/VANILLA_CALCULATOR_EVIDENCE.md), [VANILLA_BATTLE_UI_EVIDENCE](docs/VANILLA_BATTLE_UI_EVIDENCE.md) |
| Vanilla in-place hacks | Emerald Legacy (v1.1.4), Emerald Kaizo | **true** (as above) | `VANILLA_GEN3`, **Approximate** (hack edits not individually audited) | [VANILLA_BATTLE_UI_EVIDENCE](docs/VANILLA_BATTLE_UI_EVIDENCE.md) |
| Heart & Soul | Heart & Soul `Release-v2.0.5` | **true**, plus `moveSelectionVerified = true` (the only profile with it) | `HNS_2_0_5`, **Approximate** live-session ceiling (422-move monotonic floor, 481 admitted) | [HNS_2_0_5_COMPATIBILITY_EVIDENCE](docs/HNS_2_0_5_COMPATIBILITY_EVIDENCE.md), [HNS_ISSUE_40_CLOSURE_AUDIT](docs/HNS_ISSUE_40_CLOSURE_AUDIT.md) |
| CFRU | Unbound (2.1.1.1 candidate), Radical Red 4.10, GS Chronicles 2.7.6, Pokémon Odyssey 4.1 | **true** (2-boot verified) | `UNBOUND_CFRU` (Unbound) / `CFRU_TIER_B`, **Approximate**, Singles ordinary hits | [CFRU_LIVE_BATTLE_EVIDENCE](docs/CFRU_LIVE_BATTLE_EVIDENCE.md), [UNBOUND_RELEASE_EVIDENCE](docs/UNBOUND_RELEASE_EVIDENCE.md) |
| pokeemerald-expansion | R.O.W.E. 2.1.9.1 Experimental, Emerald Imperium 1.3.1, Emerald Seaglass 3.0, Pokémon Lazarus 2.0 | **true** (2-boot verified) | `EXPANSION_TIER_B`, **Approximate**, Singles ordinary hits | [ROWE_LIVE_BATTLE_AND_LOCATION_EVIDENCE](docs/ROWE_LIVE_BATTLE_AND_LOCATION_EVIDENCE.md), [EXPANSION_TRIO_LIVE_EVIDENCE](docs/EXPANSION_TRIO_LIVE_EVIDENCE.md) |
| Unverified | Ghost Grey | `isVerified = false`, no hashes | none | Emulation only; no companion support claimed |
| Unverified, manual calculator only | Run & Bun, Inclement Emerald | `isVerified = false`, no hashes; live reads refused | `EXPANSION_TIER_B`, **Approximate**, typed-in Singles matchups; Run & Bun always uses 0 EVs | Hack documentation only |
| Unverified, manual calculator only | Inflamed Red | `isVerified = false`, no hashes; live reads refused | `CFRU_TIER_B`, **Approximate**, typed-in Singles matchups | Hack documentation only |
| Unverified, manual calculator only | FireRed: Rocket Edition, FireRed Omega | `isVerified = false`, no hashes; live reads refused | `VANILLA_GEN3`, **Approximate**, typed-in matchups; Rocket Edition refuses Fairy-type matchups and moves whose physical/special category differs from Gen 3's type-based rule | Hack documentation only |

Notes and limits:

- **Interactive controls stay fail-closed.** No shipped profile sets `interactiveControlsVerified = true`, and only Heart & Soul 2.0.5 sets `moveSelectionVerified = true`. Every other profile is read-only for Battle UI and cursor observation.
- **Live calculator scope is narrow.** Live in-battle forecasts are positively allowlisted per profile and battle kind (`native/src/pokemon_reader.c`):
  - **Wild and trainer Singles:** Heart & Soul 2.0.5, Radical Red, Emerald Imperium, Emerald Seaglass, R.O.W.E.
  - **Trainer Singles only:** FireRed, LeafGreen.
  - **Wild Singles only:** Emerald, Ruby, Sapphire, Emerald Legacy, Emerald Kaizo, Unbound, GS Chronicles, Odyssey, Lazarus.

  Forecasts fail closed on unmodelled weather, terrain, rooms, volatiles or fainted battlers. Doubles are refused on all 15 non-H&S profiles; Heart & Soul 2.0.5 admits only a settled, ordinary opposing-hit Doubles subset ([docs/HNS_DOUBLES_AUTHORITY.md](docs/HNS_DOUBLES_AUTHORITY.md)). Other unproven shapes are refused.
- **PC Box reading** is supported on **all 16 verified profiles** (boxes × slots × record bytes):
  - `14 × 30 × 80`: the 5 retail vanilla builds, Emerald Legacy, Emerald Kaizo, Heart & Soul 2.0.5 (Send-to-Calc intentionally disabled; see [docs/HNS_2_0_5_PC_BOX_EVIDENCE.md](docs/HNS_2_0_5_PC_BOX_EVIDENCE.md)), Emerald Imperium, Emerald Seaglass, Lazarus and Odyssey.
  - `25 × 30 × 58`: Unbound, Radical Red and GS Chronicles.
  - `21 × 30 × 52`: R.O.W.E.
- **Open verification:** Unbound's publisher-patch identity and exact-ROM table/Thumb oracle parity are still open. No profile has completed full Thor hardware acceptance of its live battle/calculator matrix: Heart & Soul 2.0.5 has partial Thor wild-battle and tap-to-select evidence, and the other 15 profiles are headless 2-boot verified only. Lazarus trainer battles are not yet verified.

Having a profile does **not** mean every release of that game or hack is verified. Exact-version detection, memory-layout validation and calculator accuracy are required before a profile can make authoritative companion claims.

For `0.9.0-beta.1`, the owner-approved ROM list is **exact Vanilla FireRed, exact Vanilla Emerald, exact Heart & Soul 2.0.5, and exact Pokémon Unbound 2.1.1.1**. R.O.W.E. (#59) is not a beta blocker; its Thor hardware testing and interactive battle controls remain post-beta.

Compatibility is organized in tiers so new hacks can onboard without first running a full calculator-oracle campaign:

- **Tier A (Verified Live + Exact Calc):** verified memory layout and a source/oracle-verified `VERIFIED` calculator, or an explicit fail-closed refusal. This tier currently covers the five exact retail vanilla builds.
- **Tier B (Verified Live + Estimated Calc):** verified memory layout plus damage numbers capped at `ESTIMATED`. This tier currently covers Heart & Soul 2.0.5, the 4 CFRU hacks, the 4 pokeemerald-expansion hacks, and the two vanilla in-place hacks.

At runtime, every ROM falls into one of three trust states:

- **Verified:** the exact game/version SHA-256 is tested and supported.
- **Recognized / Unverified:** DualDex recognizes the game, but the exact build is not confirmed. Live companion features are disabled. This is emulation only, except that the five manual-calculator hacks listed above can still calculate typed-in matchups, always as **Approximate**.
- **Unsupported:** DualDex does not recognize the game. Emulation works, but live companion features are disabled.

## Controls

On the AYN Thor and other handhelds, the standard GBA controls map to physical controls: **D-Pad / Left Stick**, **A / B** (Settings can swap the physical A/B layout on AYN/Retroid handhelds), **L1 / R1**, **Start** and **Select**. **Button X / Y** are forwarded to libretro (`RETRO_DEVICE_ID_JOYPAD_X` / `Y`), which the shipped mGBA core maps to **Turbo A / Turbo B**. They are not app menu shortcuts.

**Hardware keyboards** (USB or Bluetooth) can play while the game owns input: arrow keys for the D-Pad, `Z` = A, `X` = B, `C` / `V` = Turbo A / Turbo B, `A` / `S` = L / R, `Enter` = Start, `Space` = Select. When a companion text field, WebView or dialog has focus, `InputOwnershipRouter` keeps those keys out of the game.

**Desktop shortcuts** (Chromebook, Samsung DeX, Android desktop windowing) work from a physical keyboard and are ignored while a text field has focus:

| Keys | Action |
|---|---|
| `F1` / `Ctrl+M` | Open or close the companion sheet, or focus a docked companion |
| `F5` / `Ctrl+S` | Quick Save |
| `F8` / `Ctrl+L` | Quick Load (refused in RetroAchievements Hardcore mode) |
| `Ctrl+Tab` / `Ctrl+Shift+Tab` | Next / previous companion tab |
| `Esc` | Back out of the open Docs page, sheet or companion sub-screen |
| `F11` / `Alt+Enter` | Show or hide the system bars |

App-level shortcuts:

- **L2 / R2:** behavior follows `Settings → Controls → L2 / R2 Behavior`:
  - **Quick Save / Load** (default): L2 quick-saves and R2 quick-loads. Stale-ROM saves are refused, and Quick Load is disabled in RetroAchievements Hardcore mode.
  - **Speed Down / Up:** L2 steps emulation speed down and R2 steps it up (`1x` to `4x`).
  - **Hold Slow / Fast:** holding L2 runs at `0.5x` slow motion, and holding R2 runs at `4x` fast-forward (`HoldSpeedState`).
  - **Disabled:** L2 / R2 do nothing.
- **Select + R1:** a fixed hotkey chord that toggles fast-forward between `1x` and your last fast-forward step. Smart fast-forward can optionally drop to `1x` in menus and on the region map.
- **Rewind (`Select + L1`, `L2`, or `Off`):** set in `Settings → Emulation → Rewind Hotkey` when Rewind is enabled. Rewind is disabled and its history cleared while RetroAchievements Hardcore mode is active. Setting the Rewind Hotkey to `L2` overrides the L2 / R2 trigger shortcut for `L2`.
- **Companion Toggle Shortcut (`L3`, `R3`, or `Off`):** set in `Settings → Adaptive Display & Touch`. It opens and closes the companion on single-screen layouts.
- **Back:** handles the top-most layer first: an open dialog, then a Docs page, then an open companion sheet, then a companion sub-screen. Only after that does it ask before exiting, or return to your frontend if DualDex was launched from one.
- DualDex consumes the shortcut inputs (**L2**, **R2**, and whichever button completes the **Select + R1** or **Select + L1** chord) and withholds them from the GBA core.

Controller hot-plug is supported: unplugging a USB-C or Bluetooth controller mid-hold releases every held button, and touch controls in **Auto** mode reappear when touch becomes the last input. Further remapping and per-game binding options are post-beta backlog. Shortcut behavior is still subject to the remaining hardware soak before `0.9.0-beta.1`.

On the Thor, the companion is controlled from the bottom touchscreen. On single-screen devices, use the companion pane or sheet directly, plus the optional on-screen touch controls.

## Installing DualDex (Android / AYN Thor sideloading)

> **Note:** Pre-beta `0.9.0-beta.1` has not shipped yet. Only install builds you compiled from source or official releases published on the [GitHub Releases](https://github.com/Sonoran-Solutions/dualdex/releases) page. Android refuses to install a release-signed APK over a debug-signed APK (or the reverse). Switching signers requires **uninstalling** the existing app, which permanently deletes its app-private storage. **More → Saves → Export / Backup All Saves** archives only canonical `.sav` and `.state` files under `saves_v2/`. It does **not** include legacy `saves/` / `saves_fallback/` files or `.bak` recovery copies, so make sure you have exported or copied every save you need before uninstalling. Testers should follow the backup preflight in [docs/QA_SOAK_RUNBOOK.md](docs/QA_SOAK_RUNBOOK.md) before installing debug or beta APKs.

1. **Enable sideloading ("Install unknown apps"):**
   - Download or transfer the DualDex `.apk` to your device.
   - Open the `.apk` from your file manager or browser. When Android prompts you, tap **Settings** and enable **Allow from this source** for that file manager or browser (or use **Settings → Apps → Special app access → Install unknown apps**).
   - If you later use DualDex's built-in GitHub Releases updater, Android will prompt you to grant **Install unknown apps** to DualDex itself (`Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES`).
2. **Launch DualDex and check the layout:**
   - On dual-screen handhelds such as the AYN Thor, the top screen hosts the emulator (`MainActivity`) and the bottom display opens `CompanionPresentation` automatically.
   - On single-screen phones, tablets and foldables, DualDex picks an adaptive single-window layout (see [Adaptive layouts](#adaptive-layouts-dual-screen-and-single-screen)). You can override it in `Settings → Adaptive Display & Touch`.
3. **Select your ROMs folder (SAF):**
   - Supply your own legally obtained `.gba`, `.gb`, `.gbc` or `.nds` ROMs. The Nintendo DS core includes an open-source BIOS replacement.
   - On the companion **Library** tab, tap **ROM Folder** to grant persistent Storage Access Framework read access to your ROM folder, then tap **Refresh**. Or tap **Open ROM File** to pick a single ROM.
4. **Optional: configure save mirroring and save sharing (SAF):**
   - By default, DualDex stores canonical SHA-256-keyed battery saves (`.sav`) and save states in private app storage.
   - In **More → Saves** (or **More → Settings → Save Storage**), tap **Choose Folder** to mirror saves to a shared folder (for example in `Documents`), or tap **Share Folder** under **Share With Other Emulators** to exchange `<rom>.sav` / `<rom>.srm` files with RetroArch, mGBA, Pizza Boy or My Boy.
   - Use **More → Saves → Export / Backup All Saves** regularly to create a checksummed `.zip` backup with `manifest.json`.

## FAQ & troubleshooting

- **I see an invalid ROM, missing core, or save error message.**
  - DualDex maps internal storage and core errors through `UserFacingErrorMapper` without exposing raw stack traces.
  - *Missing core:* reinstall an APK that includes the system's core for your device ABI (`arm64-v8a` for the AYN Thor and Android handhelds/phones, `x86_64` for emulators).
  - *Invalid ROM:* confirm the file is an uncompressed, readable `.gba`, `.gb`, `.gbc` or `.nds` ROM. If you have a base ROM and a patch file, use **Patch ROM (.bps/.ups)** in **Library**.
  - *Invalid battery save (`.sav`):* GBA saves must match the game's expected cartridge save size (for example 64 KiB or 128 KiB). Choose a matching `.sav` exported from a standard GBA emulator.
- **Why are Rewind, save-state loads, cheats and interactive battle controls disabled?**
  - Check **More → Achievements**. While **RetroAchievements Hardcore mode** is active, DualDex locks **Rewind** (and clears rewind history), blocks **save-state loads** (including Quick Load from L2/R2 or the on-screen **Save / Load** menu, and automatic resume states), disables **cheats**, and keeps **interactive battle controls** read-only. All of these follow one switch (`RaHardcorePolicy`), so none can stay unlocked on its own. Fast-forward and the Turbo A / Turbo B buttons are **not** locked. Switch to Softcore or sign out of RetroAchievements to unlock those features. See [docs/RETROACHIEVEMENTS.md](docs/RETROACHIEVEMENTS.md).
  - Separately, **no** shipped profile enables `interactiveControlsVerified = true`, and only Heart & Soul 2.0.5 enables `moveSelectionVerified = true`. Vanilla, CFRU and Expansion profiles stay **read-only** for battle UI and cursor observation until per-ROM interactive input proofs are complete.
- **Why did Save Sharing report a conflict instead of overwriting `<rom>.sav`?**
  - `SaveShareStore` follows a **never-clobber** rule. DualDex only overwrites the shared `<rom>.sav` / `<rom>.srm` if it is missing, identical to DualDex's save, or unchanged since DualDex's last export. If another emulator modified the shared file, DualDex leaves it alone and reports a conflict until you open **More → Saves** and tap **LOAD SAVE** under **Share With Other Emulators**, which first backs up your current save as `<rom>.backup-<date>.sav`.
- **Why did DualDex say my settings or saves are read-only from a newer version?**
  - DualDex stores persistent storage and settings schema versions (`StorageSchemaMigration`). If you downgrade to an older build whose supported schema version is lower than the one on disk, DualDex enters read-only schema protection (`isSchemaReadOnly`) and blocks preference writes and destructive migrations to protect your newer data. Reinstall the newer DualDex version, or export your saves first.
- **The companion display disconnected after sleep, a lid fold or a display change.**
  - If `CompanionPresentation` closes or detaches during a display transition, DualDex shows a **Restore Companion** button on the main emulator screen whenever a presentation display is available. Tap it to reattach the companion without interrupting your game.
- **The game paused when I opened the companion on my phone.**
  - That is `Auto-Pause on Modal Overlay`: a full-screen companion sheet covering more than half of the video pauses play. Turn it off in `Settings → Adaptive Display & Touch`, or use a docked layout preset, which keeps the game running.
- **How do I report a bug without leaking ROMs or saves?**
  - Open **More → Diagnostics** and tap **Copy Sanitized Bug Report**. It copies the build, game (short hash only), profile flags, core, calculator, display and RetroAchievements mode as Markdown. A field that looks like a file path, content URI, account name, credential or email address is replaced with `[redacted]` in both reports. **More → Settings → About & Diagnostics → Copy Diagnostics** gives the longer block with the full ROM SHA-256. Read either one before you post it. Then tap **Report a Bug** (or open a [GitHub issue](https://github.com/Sonoran-Solutions/dualdex/issues/new)) and paste the diagnostics block.

## Building DualDex

### Requirements

- OpenJDK 17
- Android SDK Platform 36 (`android-36`)
- Android NDK `27.2.12479018`
- CMake `3.22.1`
- A host C compiler (GCC or Clang) for the native host suites
- The `native/quickjs` git submodule (`./ci.sh` checks it out at the recorded commit and fails closed if it is missing or stale)

### Clone, test and build

```bash
git clone https://github.com/Sonoran-Solutions/dualdex.git
cd dualdex

./ci.sh test           # full suite: native reader, memory fixture replay, ROM-evidence
                       # tooling, H&S tracker, QuickJS calculator, damage oracles,
                       # data-pack generators, and Kotlin unit tests
./ci.sh build          # assemble the debug APK
./ci.sh all            # test, then build (the default)

# Focused targets while iterating:
./ci.sh fixture-test   # ROM-free production replay, ROWE raw decoder, identity adapter
./ci.sh rowe-test      # host-only ROWE raw decoder + identity adapter synthetic tests
./ci.sh rowe-sanitize  # the rowe-test suite under ASan + UBSan
./ci.sh coverage-test  # H&S debug coverage tests + structural release proof
```

`./ci.sh` is the canonical, deterministic, fail-closed build/test contract, and it is what GitHub Actions runs. The header comment in `ci.sh` lists exactly which suites each target runs. A missing prerequisite, a failing native, calculator or Kotlin test, or a failing build returns a non-zero exit code; nothing is silently skipped. `./ci.sh test` also checks several generated artifacts byte-for-byte against their generators under `tools/`, so change the generator and regenerate rather than hand-editing generated files.

`./ci.sh release` also exists, but it is reserved for maintainers holding the external signing credentials, and it fails closed without them. Release builds are covered in [RELEASE_ENGINEERING.md](RELEASE_ENGINEERING.md), which documents the permanent application ID, the versioning policy, the fail-closed release-signing workflow and artifact verification.

The debug APK is written to:

```text
app/build/outputs/apk/debug/app-debug.apk
```

### QuickJS calculator tests

`./ci.sh test` is the supported way to run the calculator suite. It compiles `native/src/js_calc_engine.c` against `native/quickjs` and runs `native/tests/test_js_calc.c` against `app/src/main/assets/calc_bundle.js`. Fixture coverage, expected-value provenance, the `field.gameType` input contract and the bundle regeneration recipe are documented in [docs/QUICKJS_CALCULATOR_TESTS.md](docs/QUICKJS_CALCULATOR_TESTS.md).

## ROMs, saves, privacy and game files

DualDex does not include Pokémon ROMs, BIOS files or other commercial game data. You are responsible for supplying your own legally obtained game files. The repository is ROM-free by policy: ROMs, battery saves and save states (`*.gba`, `*.sav`, `*.srm`, `*.ss0`–`*.ss9`, and so on) are never committed, and all tests and tooling run on ROM-free fixtures and sanitized evidence.

**Protect your saves.** DualDex is still pre-beta, so keep external backups of any save you care about:

- **More → Saves → Export / Backup All Saves** creates a checksummed ZIP plus `manifest.json` of canonical `.sav` and `.state` files under `saves_v2/`. Legacy `saves/` / `saves_fallback/` files and `.bak` recovery copies are outside that archive, so check every save you need before uninstalling or switching signers.
- Before sideloading a debug or beta APK over an existing install, follow the backup preflight in [docs/QA_SOAK_RUNBOOK.md](docs/QA_SOAK_RUNBOOK.md) (based on §4 of [docs/THOR_HARDWARE_ACCEPTANCE.md](docs/THOR_HARDWARE_ACCEPTANCE.md)).
- RetroAchievements Hardcore mode deliberately blocks save-state loads, so plan Hardcore sessions around battery saves.

Save safety and recovery are release blockers for the first public beta. Android's save-only backup and device-transfer policy, including its cloud-backup limits, is documented in [docs/ANDROID_BACKUP_POLICY.md](docs/ANDROID_BACKUP_POLICY.md). DualDex has zero telemetry, and network access is opt-in. Network and local-data handling are documented in [docs/PRIVACY_POLICY.md](docs/PRIVACY_POLICY.md).

## Project roadmap

The immediate goal is **`0.9.0-beta.1` Early Access on the AYN Thor**, with the owner-approved ROM list above. The full plan lives in [docs/EARLY_ACCESS_PLAN.md](docs/EARLY_ACCESS_PLAN.md).

### What is done

1. **Heart & Soul 2.0.5 core integration:** exact trust, live party/battle/map, and a bounded `ESTIMATED` calculator.
2. **Navigator + in-game-style Party slots.**
3. **Save safety foundations:** SHA-256 ROM identity, atomic saves, SAF mirror, save-only backup/device-transfer allowlists, and stale-observation rejection.
4. **`#153` quick wins and Waves 1–5 differentiators** (see the status block above).
5. **16-profile compatibility expansion:** vanilla Gen 3, the vanilla in-place hacks, CFRU and pokeemerald-expansion profiles, all with 2-boot-verified live battle reads and read-only Battle UI/cursors, plus live Singles calculator snapshots within each ruleset's proven scope.
6. **Adaptive single-screen and dual-screen architecture (Phases 0–4):** `EmulationSessionHolder`, `AdaptiveRootContainer`, `DisplayLayoutPolicy`, `InputOwnershipRouter`, `TouchOverlayView` v2, foldable postures and presets, `BattleGlanceHudView`, and `ChromeDensity.COMPACT` responsive panes ([docs/SINGLE_SCREEN_ADAPTIVE_PLAN.md](docs/SINGLE_SCREEN_ADAPTIVE_PLAN.md)).

### What `0.9.0-beta.1` still requires

1. **Finalize the Unbound beta posture:** document the current `ESTIMATED` Singles scope for beta, or complete exact-ROM Thumb oracle verification.
2. **Complete the general release blockers:** signing, diagnostics, tester rings, upgrade-path testing and the remaining save-recovery edge cases.
3. **Clear the AYN Thor hardware `HOLD` and restore gates:** close the outstanding §5 matrix rows and subchecks and the continuous `>= 60`-minute soak (`F1`) in [docs/THOR_HARDWARE_ACCEPTANCE.md](docs/THOR_HARDWARE_ACCEPTANCE.md), including the adaptive work's Thor zero-regression check, plus disposable-device cloud/device-transfer restore (`not run`). Use [docs/QA_SOAK_RUNBOOK.md](docs/QA_SOAK_RUNBOOK.md).
4. **Cut `0.9.0-beta.1-rc1` and promote the exact tested artifact** to `0.9.0-beta.1`.

### Pending hardware qualification (not a Thor beta blocker)

- **Adaptive single-screen acceptance:** the phone, tablet, foldable, input hot-plug, accessibility, RetroAchievements Hardcore and Android 16/17 matrix from §6.2 of [docs/SINGLE_SCREEN_ADAPTIVE_PLAN.md](docs/SINGLE_SCREEN_ADAPTIVE_PLAN.md), recorded with [docs/QA_SOAK_RUNBOOK.md](docs/QA_SOAK_RUNBOOK.md).
- **Android 16/17 behavior on SDK 36:** the `compileSdk`/`targetSdk 36`, AGP `8.9.1` and Kotlin `2.1.20` upgrade is implemented, ahead of the post-beta slot that owner decision `SD-4` originally planned. What remains is running the Android 16/17 rows (§3.7) of [docs/QA_SOAK_RUNBOOK.md](docs/QA_SOAK_RUNBOOK.md) on hardware.

### Deferred to post-beta

- **R.O.W.E. (#59):** exact-hash `rowe.json` already ships with 76-byte party decoding, Singles live battle + read-only Battle UI/cursors, `21 × 30 × 52` PC Box storage and ROM-verified `EXPANSION_TIER_B` tables. Thor hardware verification and interactive battle controls remain post-beta.
- **Quota-aware cloud backup (#186/#194):** `DualDexBackupAgent` is implemented, host-tested and registered in `AndroidManifest.xml`, so it is active in every build of this revision. Restored cloud saves import at startup when nothing local is in the way; conflicts are resolved in Settings. No real Auto Backup or device transfer has been verified yet. That is required before a production release, so do not rely on it yet.

The compatibility architecture scales in parallel: the declarative `gamedata/` reader ([#8](https://github.com/Sonoran-Solutions/dualdex/issues/8)), Tier B estimated-calculator onboarding, and the Nuzlocke, best-switch, auto-patcher and diagnostics tracks run alongside the release gates. They land in `0.9.0-beta.1` only if they are green and Thor-verified, and otherwise in `0.9.0-beta.2`, without delaying the beta.

### Post-beta roadmap

These issues record the longer-term backlog and keep their individual priorities and prerequisites; the summaries below are not a schedule. New feature work does not enter the frozen release candidate. Most of [#153](https://github.com/Sonoran-Solutions/dualdex/issues/153) is now implemented on `main`; remaining polish and gaps stay governed by [#14](https://github.com/Sonoran-Solutions/dualdex/issues/14) and [#75](https://github.com/Sonoran-Solutions/dualdex/issues/75). [#155](https://github.com/Sonoran-Solutions/dualdex/issues/155) remains post-1.0 research after the medium-effort work in [#154](https://github.com/Sonoran-Solutions/dualdex/issues/154). These issues came out of an October 2026 review of [PokeDaisey](https://github.com/lidor30/pokedaisey), a comparable dual-screen GBA companion. That project is GPLv3 with an attribution clause, so DualDex re-implements the ideas and transcribes only factual data (addresses, struct offsets) with citation.

- [#150](https://github.com/Sonoran-Solutions/dualdex/issues/150) **RetroAchievements.** The full achievement list, progress, rich presence and unlock popups live on the companion screen instead of covering the game. Hardcore mode has to disable state loading, cheats and interactive battle controls.
- [#151](https://github.com/Sonoran-Solutions/dualdex/issues/151) **Party tab in the game's own party-menu style.** Slot frames, backdrop, status icons, mini sprites and small font drawn on the GBA pixel grid at an integer scale. Heart & Soul comes first because its pinned source already supplies every asset, subject to confirming the H&S authors' licence for any bundled art; otherwise assets are extracted from the player's ROM at runtime, as vanilla FireRed/Emerald require. This is the Party gate for the Navigator shell in [#133](https://github.com/Sonoran-Solutions/dualdex/issues/133).
- [#152](https://github.com/Sonoran-Solutions/dualdex/issues/152) **Bootstrap additional games.** Make the profile JSON drive the native reader ([#8](https://github.com/Sonoran-Solutions/dualdex/issues/8)), add headless RAM-fixture capture tooling, and use transcribed address data as a head start for [#59](https://github.com/Sonoran-Solutions/dualdex/issues/59) and [#60](https://github.com/Sonoran-Solutions/dualdex/issues/60). Verification stays fixture-backed and exact-hash gated.
- [#153](https://github.com/Sonoran-Solutions/dualdex/issues/153) **Quick wins (largely shipped on `main`).** Smart fast-forward, hotkey chords, touch overlay, save-state thumbnails, status bar, frontend launch intents, save sharing with other emulators, a GitHub Releases updater, a foe-team panel, and L2/R2 quick save/load. Remaining items (unscoped undo, auto-resume edge cases) stay in the issue rather than on the beta critical path.
- [#154](https://github.com/Sonoran-Solutions/dualdex/issues/154) **Medium-effort additions.** Touch battle controls without cursor reads, a hint-first spoiler-safe guide, a Pokédex tab, the game's own region map, pixel-style chrome, and bag and trainer-card data.
- [#155](https://github.com/Sonoran-Solutions/dualdex/issues/155) **Ambitious or research, post-1.0.** Normal-tempo music during fast-forward, a pixel-exact trainer card, a ROM-side telemetry struct, rewind, and calculator-based switch suggestions.

Related planning documents:

- [Early Access plan and execution matrix](docs/EARLY_ACCESS_PLAN.md)
- [Public beta release checklist](RELEASE_CHECKLIST.md)
- [UI design audit](UI_DESIGN_AUDIT.md)
- [Future platform roadmap](FUTURE_PLATFORM_ROADMAP.md) and [long-term platform roadmap](docs/LONG_TERM_PLATFORM_ROADMAP.md)
- [Next ROM hack candidates](docs/NEXT_ROM_HACKS_CANDIDATES.md)
- [Post-beta Enhanced Battle Console](POST_BETA_ENHANCED_BATTLE_CONSOLE.md)

Long term, the goal is to make DualDex a multi-generation Pokémon companion platform rather than keeping it tied to GBA. GB/GBC, Nintendo DS, a standalone Pokémon Champions companion and later platforms are sequenced in [docs/LONG_TERM_PLATFORM_ROADMAP.md](docs/LONG_TERM_PLATFORM_ROADMAP.md), deliberately behind the GBA `0.9.0-beta.1` release so that platform work does not become feature creep before the first release.

## Technical documentation

- [ARCHITECTURE.md](ARCHITECTURE.md): emulator, native-memory, rendering and companion architecture
- [CONTRIBUTING.md](CONTRIBUTING.md): contributing code and ROM profiles
- [docs/SINGLE_SCREEN_ADAPTIVE_PLAN.md](docs/SINGLE_SCREEN_ADAPTIVE_PLAN.md): single-screen, tablet, foldable and external-display adaptive architecture and its acceptance matrix
- [docs/QA_SOAK_RUNBOOK.md](docs/QA_SOAK_RUNBOOK.md): operator runbook for save-safe installs, the AYN Thor soak and the adaptive hardware acceptance matrix
- [docs/DUALDEX_QA_RUNBOOK.md](docs/DUALDEX_QA_RUNBOOK.md): short device checklist for phones, foldables, dual-screen handhelds, external monitors, GB/GBC clock saves and RetroAchievements Hardcore
- [docs/THOR_HARDWARE_ACCEPTANCE.md](docs/THOR_HARDWARE_ACCEPTANCE.md): AYN Thor hardware acceptance gate and recorded results
- [docs/ROM_SESSION_HARDWARE_ACCEPTANCE.md](docs/ROM_SESSION_HARDWARE_ACCEPTANCE.md): ROM session safety and Thor session evidence
- [docs/QUICKJS_CALCULATOR_TESTS.md](docs/QUICKJS_CALCULATOR_TESTS.md): calculator golden fixtures and their provenance
- [docs/ROM_COMPATIBILITY_PIPELINE.md](docs/ROM_COMPATIBILITY_PIPELINE.md): how new ROM profiles are onboarded and verified
- [docs/RETROACHIEVEMENTS.md](docs/RETROACHIEVEMENTS.md): RetroAchievements integration and Hardcore policy
- [docs/ANDROID_BACKUP_POLICY.md](docs/ANDROID_BACKUP_POLICY.md): save-only backup and device-transfer allowlist
- [docs/PRIVACY_POLICY.md](docs/PRIVACY_POLICY.md): zero-telemetry policy, opt-in network behavior and local storage details
- [docs/MGBA_CORE_PROVENANCE.md](docs/MGBA_CORE_PROVENANCE.md): pinned mGBA libretro core digests, build toolchain and MPL-2.0 provenance

## Contributing

DualDex is still early, so bug reports and testing feedback are useful, especially around save behavior, ROM compatibility, battle tracking, AYN Thor hardware behavior, and single-screen phone/tablet/foldable layouts.

If you're reporting a ROM-hack compatibility issue, include the exact hack version whenever possible and paste the report from **More → Diagnostics → Copy Sanitized Bug Report**. Do not upload ROMs, save files or save states to GitHub issues.

## License

DualDex is licensed under the [MIT License](LICENSE).

The bundled mGBA libretro core is licensed separately under the [Mozilla Public License 2.0](https://www.mozilla.org/MPL/2.0/) and is loaded dynamically at runtime via `dlopen()`. Vendored `rcheevos` (`v12.5.0`), `QuickJS-NG` and the bundled `@smogon/calc` calculator library are MIT-licensed.

## Non-affiliation

DualDex is an independent, unofficial, open-source fan project. It is **not** affiliated with, endorsed by, or sponsored by Nintendo, The Pokémon Company, Game Freak, Creatures Inc., AYN, Samsung, Google, or any individual ROM-hack author. Pokémon and all related names are trademarks of their respective owners and are used here only to describe compatibility.
