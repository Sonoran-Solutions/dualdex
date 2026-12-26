# DualDex Single-Screen, Tablet & Galaxy Z Fold 8 Adaptive Architecture Plan (Final Revised Architecture)

*Baseline verified against DualDex `origin/main @ 26945ca` (100% programmatic Android Views, `compileSdk/targetSdk 34`, `minSdk 28`, AGP `8.5.2`, Kotlin `1.9.24`, Gradle `8.8`, 4 direct runtime dependencies) and aligned with [LONG_TERM_PLATFORM_ROADMAP.md](LONG_TERM_PLATFORM_ROADMAP.md) (`G0`, `S0`/`F0`, `D-1..D-6`). Synthesizes independent Principal Architect reviews by **Astra (`gpt-6.3-astra`)** and **Fable (`claude-fable-5-2`)** with direct `origin/main` codebase adjudications.*

> [!IMPORTANT]
> **GBA `0.9.0-beta.1` (`G0`) Release & Dual-Screen Zero-Regression Guarantee:** Adaptive single-screen work lands cleanly behind DualDex's canonical `./ci.sh` gates without disrupting the active GBA beta cut or existing dual-screen handhelds (**AYN Thor**, **AYANEO Pocket DS**). Whenever an external companion display is active (`EXTERNAL_PRESENTATION`), `MainActivity` pins landscape programmatically and preserves the exact Display 0 game + Display 1 [CompanionPresentation.kt](../app/src/main/java/com/dualdex/companion/CompanionPresentation.kt#L24-L106) architecture.

---

## 1. Executive Summary & Target Device Strategy

Today, DualDex hard-locks both activities to `android:screenOrientation="landscape"` ([AndroidManifest.xml](../app/src/main/AndroidManifest.xml#L27-L45)) and falls back to a weighted **50/50 vertical split inside landscape** (`setupSplitScreen()` in [MainActivity.kt](../app/src/main/java/com/dualdex/MainActivity.kt#L997-L1052)) whenever [DisplaySelectionPolicy.kt](../app/src/main/java/com/dualdex/DisplaySelectionPolicy.kt#L23-L59) finds no secondary physical display. On a 20:9 phone (`~867 × 396 dp` safe landscape), each half receives `~198 dp` height — shrinking GBA to `~297 × 198 dp` and leaving `<90 dp` of Companion content after fixed chrome. Worse, every display switch calls `setContentView(...)` and re-parents the live `GLSurfaceView`, risking black flashes, stale density constants, focus-bound input loss, and orphaned WebViews.

### 1.1 Three Non-Negotiable Architectural Guarantees

1. **Session & Surface Continuity:** A running emulation session (`LibretroCoreCoordinator`, `CompanionViewModel`, SRAM/auto-resume saves, audio) and its live [EmulatorSurfaceView.kt](../app/src/main/java/com/dualdex/emulator/EmulatorSurfaceView.kt#L375-L416) GL surface survive rotation, Cover↔Inner fold DPI switches, multi-window resize, display hot-plug, and unexpected Activity recreation with zero black-screen tears or lost progress.
2. **Explicit Input & Focus Ownership:** Physical gamepads, Bluetooth/desktop keyboard play (`Z/X/C/V/A/S/Enter/Space`), Companion `EditText`/`WebView` typing, modal `AlertDialog`s, Display 1 `CompanionPresentation`, and touch controls coexist without stealing focus or leaving stuck held buttons.
3. **Measured-Geometry Layout Feasibility:** Every pane, rail, glance HUD, and control cluster is computed from live `WindowMetrics`, differentiated `WindowInsetsCompat`, and `FoldingFeature` bounds — never hardcoded device names or unverified dp assumptions.

### 1.2 Target Device Classes & Form-Factor Strategy

| Device Class | Representative Hardware & Postures | Primary Gameplay & Companion UX | Touch & Physical Controls Strategy |
|---|---|---|---|
| **0. Dual-Screen Handhelds (Zero-Regression Anchor)** | **AYN Thor**, **AYANEO Pocket DS** (Display 0 + Display 1 `PRESENTATION`) | **Unchanged:** Full Display 0 Game + Full Display 1 `CompanionPresentation`; **programmatic `SCREEN_ORIENTATION_LANDSCAPE` lock** active exclusively in this topology. | Physical built-in controls; touch overlay hidden (`AUTO`) unless forced `ALWAYS`. External HDMI/DeX monitors on phones/tablets respect `SD-1` role routing. |
| **1. Android Slab Phones** | `360–430 dp` portrait × `780–930 dp` landscape (19.5:9–20:9) | **Portrait Touch-First:** Top aspect-fitted Game (`412 × 275 dp` GBA, `295 dp` w/ 20 dp status bar) + flexible middle **Battle Glance HUD** (`0 / 1-row / 2-row`) + bottom thumb-anchored **Portrait Control Deck** (`236–296 dp`), with 1-tap expand to full Companion overlay.<br>**Landscape Controller / Touch:** Defaults to **Game-Dominant Fullscreen** + button/chord-opened **Opaque Side-Sheet Companion** (`340–380 dp`). Optional user override for **Docked 320 dp Right Rail** (`547 × 365 dp` GBA = 92% height fill on `867 × 396 dp`). | **Portrait:** Dedicated bottom control deck (zero overlap over game pixels).<br>**Landscape Touch:** Left/Right `~136–151 dp` pillarbox gutters outside 3:2 video.<br>**Telescopic/BT Pad** (Backbone, GameSir G8, Kishi): Auto-hides via capability + last-input-wins without re-laying-out panes. |
| **2. Android Tablets** | **8.8" Compact** (`~1192 × 676 dp` usable), **11"** (`~1280 × 720 dp`), **14.6" Ultra** (`~1538 × 880 dp`) | **Landscape Side-by-Side:** Aspect-fitted left Game (`872 × 581`, `960 × 640`, `1218 × 812 dp`) + persistent **Docked Right Companion Rail** (`320–460 dp`, collapsible via 1-tap header toggle).<br>**Portrait Stack:** Top aspect-fitted Game + full persistent **Docked Bottom Companion** (`500–700+ dp`). | **Controller / Keyboard:** Full `Z/X/C/V/A/S` + gamepad support.<br>**Tablet Touch:** **DP-bounded (`124–144 dp` D-pad, `52–60 dp` A/B), bottom-corner edge-anchored** controls — never proportional to screen width. |
| **3. Foldables & Galaxy Z Fold 8 Family** *(Geometry-Driven)* | **Cover** (short wide `~10:16` Fold 8 `1972×1248` & tall `21:9` Ultra/Fold 7 `2520×1080`), **Wide/Book** (`~4:3` Fold 8 `2448×1848`), **Near-Square** (`2504×2256` Fold 8 Ultra & `2184×1968` Fold 7), **Flex / Tabletop** | **Cover:** Uses Portrait Handheld solver; short wide covers (`~117 dp` spare middle height) auto-collapse HUD to 1-row strip/pill.<br>**Book (`HALF_OPENED` vertical / occluding):** Crease-aligned Left Game + Right Companion avoiding `foldingFeature.bounds`.<br>**Wide/Near-Square `FLAT`:** Defaults to **320–360 dp Right Rail** (`+63–73%` larger GBA video than 50/50!) or Top/Bottom stack when `height > width` (`SD-2`), with 1-tap **50/50 Crease**, **Fullscreen**, and **Clamshell** presets.<br>**Flex Tabletop (`HALF_OPENED` horizontal + manual 1-tap `FLAT` Clamshell toggle):** Top half max-fit Game (`93%` fill); bottom half (`~414 dp`) horizontal **Left D-Pad + Center Glance HUD + Right A/B/L/R** (touch) or full 2-col Companion (controller). | **Unfolded Touch Ergonomics:** Touch clusters always anchor to **outer left and outer right bottom corners** of the device (or tabletop lower half) — never stranding A/B on the left crease half away from the user's right thumb. |

> [!NOTE]
> **Honest Foldable Hardware Framing:** Samsung's physical panel specifications — Galaxy Z Fold 8 (`1972×1248` cover, `2448×1848` inner), Galaxy Z Fold 8 Ultra (`2520×1080` cover, `2504×2256` inner), and Galaxy Z Fold 7 (`2520×1080` cover, `2184×1968` inner) — do **not** establish fixed logical `dp` windows or a universal `52 dp` taskbar. Android logical `densityDpi` differs from physical PPI, user display-zoom alters `widthDp`/`heightDp`, and `FoldingFeature` is omitted in split-screen/freeform multi-window. All `dp` examples in this plan are **synthetic verification fixtures**; production layout decisions read live `WindowMetrics`, `WindowInsetsCompat`, and `WindowLayoutInfo` with deterministic no-hinge fallbacks at every size.

---

## 2. P0 Foundation — Session Continuity, Single Permanent Root Host & `GLSurfaceView` Stability

```mermaid
flowchart TD
    HOLDER["EmulationSessionHolder (Activity-Scoped AndroidX ViewModel)"]
    CORE["CoreOwner + LibretroCoreCoordinator + AudioDriver"]
    CVM["CompanionViewModel (Pure Kotlin, Retained Across Recreation)"]
    INP["InputManager + HoldSpeedState + ChordMatcher"]

    ACT["MainActivity (configChanges incl. density + Recreation Fallback)"]
    ROOT["AdaptiveRootContainer (Single Permanent setContentView Root)"]
    GAME["gamePaneHost: GameFrameLayout -> EmulatorSurfaceView (Attached Once)"]
    TOUCH["touchControlsLayer: TouchOverlayView (DP-Bounded, Pass-Through)"]
    HUD["glanceHudView: BattleGlanceHudView (1-Row / 2-Row / Peek Pill)"]
    COMP["localCompanionHost: Activity-Context CompanionScreenView"]
    PRES["CompanionPresentation: Display-1-Context CompanionScreenView"]

    HOLDER --> CORE
    HOLDER --> CVM
    HOLDER --> INP
    ACT --> HOLDER
    ACT --> ROOT
    ROOT --> GAME
    ROOT --> TOUCH
    ROOT --> HUD
    ROOT --> COMP
    ACT -. "External Display Only" .-> PRES
    CVM --> HUD
    CVM --> COMP
    CVM --> PRES
```

### 2.1 Two-Layer Session Continuity (Adjudicating `configChanges` + `density` vs. Retained `EmulationSessionHolder`)

Astra and Fable each surfaced a critical half of DualDex's lifecycle vulnerability:
- **Why `density` must be handled in-place (Fable):** Folding between Cover and Inner displays on Samsung foldables crosses logical `densityDpi` buckets. If `density` is omitted from `android:configChanges`, every fold/unfold destroys and recreates `MainActivity`, interrupting audio, tearing down the GL surface, and rebuilding the entire session on the most frequent foldable gesture.
- **Why `configChanges` alone is unsafe (Astra):** `android:configChanges` cannot intercept every recreation trigger (`fontScale`, `locale`, system resource resets, multi-window engine restarts, or background memory pressure). Today, `MainActivity` constructs a fresh `CompanionViewModel()` field ([MainActivity.kt](../app/src/main/java/com/dualdex/MainActivity.kt#L63)), skips `handleLaunchIntent(intent)` when `savedInstanceState != null` (`:639`), and calls `LibretroCoreCoordinator.defaultInstance.cleanup()` in `onDestroy()` (`:1174–1195`) — while [CoreOwner.kt](../app/src/main/java/com/dualdex/emulator/CoreOwner.kt#L8-L20) only guards stale-Activity races, *not* single-Activity recreation.

**Adjudicated Architecture — Both Layers Working Together:**

1. **Layer A — Retained `EmulationSessionHolder` (AndroidX `ViewModel`, already on classpath via `appcompat:1.7.0`):**
   - Owns `CompanionViewModel` (kept pure-Kotlin), active `RomIdentity`, `CoreOwner` token, `InputManager` + `HoldSpeedState`, and native core initialization state.
   - **Clear Activity-Bound Closures on Detach:** In `MainActivity.onDestroy()`, null out all Activity-capturing lambdas (`viewModel.pauseEmulation` / `resumeEmulation` at [MainActivity.kt](../app/src/main/java/com/dualdex/MainActivity.kt#L498-L499) and static picker hooks `CoverArt.pickRequest`, `PatchFlow.pickPatchRequest`, `SaveShareStore.requestFolderPicker`, `SaveBackupExporter.requestBackupExport` at `:558–573`), rebinding them cleanly in `onCreate()`.
   - **Explicit 6-Transition Lifecycle Contract:**
     - *In-place resize / fold posture:* `AdaptiveRootContainer` recomputes `ResolvedAdaptiveLayout` and re-lays-out panes; zero core, audio, or GL teardown.
     - *In-place `onConfigurationChanged` (`densityDpi` / `uiMode` delta):* Rebuilds only density-baked chrome (§2.2) while `EmulatorSurfaceView` and native core keep running uninterrupted.
     - *Unexpected Activity recreation (`isChangingConfigurations == true`):* `onDestroy()` flushes SRAM precautionarily (`flushBatterySave`), keeps `EmulationSessionHolder` + loaded `LibretroCoreCoordinator` + `CompanionViewModel` alive, and attaches the newly created `EmulatorSurfaceView` directly to the live session in `onCreate()`.
     - *Process death (`savedInstanceState != null` & fresh `EmulationSessionHolder`):* Reloads persisted `RomIdentity` + `saveStateManager` auto-resume state deterministically.
     - *Explicit ROM switch:* Existing `RomSessionManager` pause-loop → flush → load flow.
     - *Intentional termination (`isFinishing && !isChangingConfigurations`):* Flushes `.sav`, releases `CoreOwner`, stops polling/audio, and calls `LibretroCoreCoordinator.defaultInstance.cleanup()` in `EmulationSessionHolder.onCleared()`.
   - **Fix `FrontendLaunchActivity` Trampoline Recreation ([FrontendLaunchActivity.kt](../app/src/main/java/com/dualdex/FrontendLaunchActivity.kt#L28-L87)):** Move async `content://` SAF ROM copy into a small retained `FrontendCopyViewModel` (keyed by intent URI) so a rotation or fold mid-copy completes and forwards `EXTRA_ROM_PATH` to `MainActivity` instead of stranding a blank translucent task when `savedInstanceState != null`.

2. **Layer B — Expanded `configChanges` + Targeted In-Place `densityDpi` Chrome Rebuild:**
   - Declare `android:configChanges="orientation|keyboardHidden|screenSize|screenLayout|smallestScreenSize|density|keyboard|navigation|uiMode"` and `android:resizeableActivity="true"` on both `MainActivity` and `FrontendLaunchActivity` ([AndroidManifest.xml](../app/src/main/AndroidManifest.xml#L27-L45)).
   - Because `Context.dp()` ([DualDexTheme.kt](../app/src/main/java/com/dualdex/companion/ui/DualDexTheme.kt#L199)) is evaluated at View construction and [GameStatusBar.kt](../app/src/main/java/com/dualdex/emulator/GameStatusBar.kt#L69-L138) caches `barH` and `density` in fields, `MainActivity.onConfigurationChanged(newConfig)` compares `newConfig.densityDpi != lastAppliedDensityDpi` (and night-mode bits). On a density change, it calls `GameFrameLayout.refreshDensityMetrics()`, `TouchOverlayView.invalidateGeometry()`, `BattleGlanceHudView.rebuildChrome()`, and rebuilds `localCompanionView` in place (extending `rebuildCompanionForStyleChange()` at [MainActivity.kt](../app/src/main/java/com/dualdex/MainActivity.kt#L843-L852)) — **never detaching `EmulatorSurfaceView`**.

### 2.2 Single Permanent Root Host (`AdaptiveRootContainer`) & `GLSurfaceView` Stability

In `origin/main`, `gameContainer()` ([MainActivity.kt](../app/src/main/java/com/dualdex/MainActivity.kt#L788-L790)) calls `removeView(it)` *before* `gameFrameFor()` (`:989–994`) checks `emu.parent as? GameFrameLayout`, defeating container reuse and detaching `EmulatorSurfaceView` on every `setupDisplays()` / `setupSplitScreen()` `setContentView(...)` call (`:980, 1051`). Detaching `GLSurfaceView` destroys its `SurfaceHolder`, stopping the GL render thread and risking the silent black-screen failure documented at [EmulatorSurfaceView.kt](../app/src/main/java/com/dualdex/emulator/EmulatorSurfaceView.kt#L375-L381) and `:409–416`.

- **Install `AdaptiveRootContainer` Once:** `MainActivity.onCreate()` calls `setContentView(adaptiveRootContainer)` **once**. Children remain permanently attached in explicit Z-order:
  1. `gamePaneHost` (`GameFrameLayout` wrapping `EmulatorSurfaceView` — **attached once, never reparented**).
  2. `touchControlsLayer` (`TouchOverlayView` — decoupled from `GameFrameLayout`'s 3:2 box so controls occupy pillarboxes/decks cleanly).
  3. `glanceHudView` (`BattleGlanceHudView` — lightweight single-screen battle/party glance strip or floating peek pill).
  4. `overlayScrimView` (`View` — tap-to-dismiss dim scrim active only during modal Companion sheet modes).
  5. `localCompanionHost` (`FrameLayout` — hosts Activity-context `CompanionScreenView` in both docked and modal-sheet modes).
  6. `floatingChromeLayer` (`FrameLayout` — hosts Display 1 `"Restore Companion"` pill when in `EXTERNAL_PRESENTATION`).
- **Surface-Safe Layout & Animation Rules:**
  - Mode transitions reposition `gamePaneHost`, `touchControlsLayer`, `glanceHudView`, and `localCompanionHost` via `onMeasure`/`onLayout` using `ResolvedAdaptiveLayout` pixel rectangles.
  - **Snap `gamePaneHost`; animate only overlays:** Never animate `gamePaneHost` width/height (every intermediate frame triggers `surfaceChanged` + `glViewport` thrash). Snap `gamePaneHost` immediately; animate `localCompanionHost.translationX`/`translationY` and `overlayScrimView.alpha` only when opening/closing a modal sheet.
  - **No `setZOrderOnTop(true)` and no rounded-corner outline clipping over `SurfaceView`:** Keep `EmulatorSurfaceView` at standard window Z-order so `touchControlsLayer`, `overlayScrimView`, and opaque rectangular `localCompanionHost` composite reliably above it across Qualcomm/Mali GPUs.
- **Thread-Safe `CoreVideoGeometry` Publisher:**
  - Replace hardcoded `gbaAspect = 1.5f` ([EmulatorSurfaceView.kt](../app/src/main/java/com/dualdex/emulator/EmulatorSurfaceView.kt#L419-L479) and [GameStatusBar.kt](../app/src/main/java/com/dualdex/emulator/GameStatusBar.kt#L51-L55)) with an immutable `CoreVideoGeometry(fbWidth, fbHeight, displayAspect)` (distinguishing raw framebuffer size from intended display aspect ratio, defaulting to `3:2` before the first valid GBA frame).
  - Because `frameMetadata` is written on the GL thread ([EmulatorSurfaceView.kt](../app/src/main/java/com/dualdex/emulator/EmulatorSurfaceView.kt#L547-L552)), publish changes to `AdaptiveRootContainer` on the main thread **only when `(fbWidth, fbHeight, displayAspect)` changes** — never reading `frameMetadata` unsynchronized during `onMeasure`.

### 2.3 `CompanionScreenView` Context Separation & Hot-Plug Disposal Fix

- **Separate Instances per Display Context (Rejecting Cross-Display View Re-Parenting):** `CompanionPresentation` runs under Display 1's `Context` and `DisplayMetrics` ([CompanionPresentation.kt](../app/src/main/java/com/dualdex/companion/CompanionPresentation.kt#L67-L89)), whereas `localCompanionHost` runs under `MainActivity`'s `Context`. Never re-parent a single `CompanionScreenView` across `MainActivity` and `CompanionPresentation`.
- **Deterministic `release()` Lifecycle (Fixing [MainActivity.kt](../app/src/main/java/com/dualdex/MainActivity.kt#L1014-L1049)):**
  - `CompanionScreenView.onDetachedFromWindow()` ([CompanionScreenView.kt](../app/src/main/java/com/dualdex/companion/ui/CompanionScreenView.kt#L631-L644)) cancels `viewScope`, while [DocsScreenView.kt](../app/src/main/java/com/dualdex/companion/ui/DocsScreenView.kt#L973-L1027) pauses its cached `WebView` on detach and destroys native WebView resources **only** when `release()` is invoked.
  - Keep **one** `localCompanionView` alive inside `localCompanionHost` across single-screen mode switches (`VISIBLE` when docked or sheet-open; `GONE` when collapsed so cached Docs WebView state survives). Call `localCompanionView.release()` and clear the reference whenever switching to `EXTERNAL_PRESENTATION`, rebuilding for density/theme changes, or tearing down `MainActivity` permanently. `CompanionPresentation.onStop()` (`:91–97`) continues to `release()` its own Display 1 instance.

---

## 3. Orthogonal Pure-JVM `DisplayLayoutPolicy` (Replacing the Conflated 6-Mode Table)

### 3.1 Five Orthogonal Input Dimensions (100% Pure-JVM, Zero Robolectric Required)

Following [DisplaySelectionPolicy.kt](../app/src/main/java/com/dualdex/DisplaySelectionPolicy.kt#L6-L59)'s pure-Kotlin `DisplayDescriptor` design, `DisplayLayoutPolicy.resolve(...)` consumes plain immutable JVM value types so every layout rule and edge case runs in milliseconds under `./ci.sh test`:

1. **Display Topology (`DisplayTopology`):** `SINGLE_WINDOW` vs. `EXTERNAL_COMPANION_DISPLAY(displayId)` (selected via `DisplaySelectionPolicy` + external HDMI/DeX role preference `SD-1`).
2. **Window Metrics, Differentiated Safe Insets & Fold Geometry (`WindowGeometrySnapshot`):**
   - `windowBoundsPx: RectPx`, `density: Float`, coarse `SizeBucketV2` (`COMPACT <600 dp`, `MEDIUM 600..<840`, `EXPANDED 840..<1200`, `LARGE 1200..<1600`, `XLARGE >=1600`).
   - **Differentiated Safe Insets (Never Blindly Subtracted From Every Pane):**
     - `renderSafeInsets`: `systemBars() ∪ displayCutout()` (keeps game pixels clear of punch-hole cameras and status/nav bars; replaces deprecated `LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES`, which Android 15+ treats as `ALWAYS`).
     - `touchSafeInsets`: `renderSafeInsets` + gesture/taskbar margins for thumb controls.
     - `imeInsets`: `WindowInsetsCompat.Type.ime()` — routed **exclusively** to `localCompanionHost` bottom padding/scroll so soft-keyboard entry never resizes or shifts `gamePaneHost` or `touchControlsLayer`.
   - `fold: FoldSnapshot?`: `(boundsInRoot: RectPx, orientation: VERTICAL | HORIZONTAL, state: FLAT | HALF_OPENED, isSeparating: Boolean, isOccluding: Boolean)` collected from lifecycle-bound `WindowInfoTracker.getOrCreate(activity).windowLayoutInfo(activity)`, converted into `AdaptiveRootContainer` coordinates once, with **mandatory no-hinge fallback** whenever `fold == null` (delayed emission, slab/tablet, or split-screen/freeform multi-window).
3. **Touch Controls Visibility State (`TouchControlsState` — Decoupled From Pane Layout!):**
   - `preference`: `AUTO_LAST_INPUT`, `ALWAYS`, `CONTROLLER_ONLY`, `HYBRID_UTILITY_ONLY`.
   - **Stability Rule:** Live gamepad wake/sleep or connection events toggle `touchControlsLayer` visibility (and reclaim bottom-deck space between `PORTRAIT_DECK` and `DOCKED_BOTTOM` **only** when `preference == CONTROLLER_ONLY` or user explicitly switches arrangement) — **never** causing an involuntary screen re-layout mid-battle when a Bluetooth pad sleeps!
4. **Active Core Presentation Spec (`CorePresentationSpec`):**
   - `GBA` (`aspect = 1.5f`, `statusBarHeightDp = 0` or `20`), `GB_GBC` (`aspect = 10f / 9f`), `NDS` (multi-viewport composition spec, Milestone `DS`), or `STANDALONE_COMPANION` (`gamePaneRect = null`, shared by `:app-champions` and Switch/3DS Level 1).
5. **User Layout Override (`UserLayoutOverride`):**
   - `AUTO`, `GAME_FULLSCREEN`, `DOCKED_SPLIT` (rail/bottom), `CREASE_EQUAL_SPLIT` (50/50 on unfolded foldables), and `CLAMSHELL_TABLETOP` (1-tap manual horizontal split when `FLAT` on Fold 8's firm hinge or when posture events are absent, active whenever `safeHeightDp >= 540`).

### 3.2 Verifiable Output Contract (`ResolvedAdaptiveLayout`)

```kotlin
data class ResolvedAdaptiveLayout(
    val gamePaneRect: RectPx?,                    // null only in STANDALONE_COMPANION
    val videoViewportRect: RectPx?,               // exact aspect-fitted game rect (excluding optional 20 dp status bar)
    val companionHostMode: CompanionHostMode,     // EXTERNAL_PRESENTATION | DOCKED_RIGHT | DOCKED_BOTTOM | MODAL_SIDE_SHEET | MODAL_FULL_SHEET
    val companionPaneRect: RectPx?,               // docked pane bounds or modal sheet target bounds
    val glanceHudMode: GlanceHudMode,             // NONE | FLOATING_PEEK_PILL | COMPACT_STRIP_1ROW | TACTICAL_HUD_2ROW
    val glanceHudRect: RectPx?,
    val touchControlsLayout: TouchControlsLayout, // HIDDEN | PORTRAIT_DECK | LANDSCAPE_PILLARBOX | TABLETOP_SPLIT_DECK | CORNER_ANCHORED_BOUNDED
    val touchControlsRect: RectPx?,
    val orientationLock: OrientationPolicy,       // LOCK_LANDSCAPE (EXTERNAL_PRESENTATION only) | UNLOCKED_USER
    val chromeDensity: ChromeDensity              // STANDARD | COMPACT
)
```

### 3.3 Geometry Solver Rules & Verified Math Across Every Target Fixture

All dimensions below account for the optional **`20 dp` `GameStatusBar`** ([GameStatusBar.kt](../app/src/main/java/com/dualdex/emulator/GameStatusBar.kt#L50-L71)) and enforce `minCompanionRailWidth = 320 dp`, `minDockedBottomHeight = 340 dp`, and `≥ 48 dp` primary touch targets ([DualDexTheme.kt](../app/src/main/java/com/dualdex/companion/ui/DualDexTheme.kt#L151)):

| Scenario & Synthetic Usable Fixture (`W × H dp`) | Resolved Arrangement (`CompanionHostMode` + `GlanceHudMode`) | Game Video Rect (`3:2` GBA, w/o → w/ `20 dp` Status Bar) | Companion / HUD & Touch Controls Allocation (Verified Sum = `100%` Fit) |
|---|---|---|---|
| **AYN Thor / Pocket DS** (`Display 0 + Display 1`) | `EXTERNAL_PRESENTATION` + `LOCK_LANDSCAPE` | Full Display 0 safe rect | Full Display 1 `CompanionPresentation` (`STANDARD` chrome); zero regression. |
| **20:9 Phone Portrait — Touch** (`412 × 843 dp`) | `MODAL_FULL_SHEET` (on-demand) + **`TACTICAL_HUD_2ROW`** | `412 × 275 dp` (`295 dp` pane w/ bar) | Deck `272 dp` (`PORTRAIT_DECK`) + Middle HUD `276 dp` (`296 dp` w/o bar) = **`843 dp`** (`≥ 180 dp` 2-row threshold met with margin!). |
| **20:9 Phone Portrait — GB/C `10:9`** (`412 × 843 dp`) | `MODAL_FULL_SHEET` + **`COMPACT_STRIP_1ROW`** | `412 × 371 dp` (`391 dp` pane w/ bar) | Deck `264 dp` + Middle 1-Row Strip `188 dp` (`72..179/188 dp` adaptive band; auto-drops to 1-row when `<180 dp`). |
| **Short Wide Fold 8 Cover Fixture** (`460 × 700 dp`) | `MODAL_FULL_SHEET` + **`COMPACT_STRIP_1ROW`** | `460 × 307 dp` (`327 dp` pane w/ bar) | Deck `256 dp` + Middle 1-Row Strip **`117 dp`** (`137 dp` w/o bar). Avoids `268 dp` HUD overflow completely! |
| **Phone Portrait — `CONTROLLER_ONLY`** (`412 × 843 dp`) | **`DOCKED_BOTTOM`** (`COMPACT` chrome) | `412 × 275 dp` (`295 dp` pane w/ bar) | Full persistent Companion gets **`548 dp`** (`568 dp` w/o bar). |
| **20:9 Phone Landscape — Default** (`867 × 396 dp`) | **`MODAL_SIDE_SHEET`** (`360 × 396 dp` overlay) + `FLOATING_PEEK_PILL` | `594 × 396 dp` (`564 × 376 dp` w/ bar) | Symmetric **`136–151 dp` left/right pillarboxes** hold `LANDSCAPE_PILLARBOX` touch controls completely outside game pixels! |
| **20:9 Phone Landscape — Opt-In Rail** (`867 × 396 dp`, `DOCKED_SPLIT`) | **`DOCKED_RIGHT`** (`320 × 396 dp`, `COMPACT` chrome) | `545 × 363 dp` (`92%` height fill!) | Explicit user override for telescopic controllers (`547 dp` game pane + `2 dp` divider + `320 dp` rail = `867 dp`). |
| **Wide Fold `FLAT` Inner Fixture** (`933 × 624 dp`) | **`DOCKED_RIGHT`** (`340 × 624 dp` rail; 1-tap `CREASE_EQUAL_SPLIT` or `GAME_FULLSCREEN`) | **`591 × 394 dp`** (**+61% area** vs. 50/50's `466 × 311`!) | `591 dp` game pane + `2 dp` divider + `340 dp` rail = `933 dp`. Touch mode uses `CORNER_ANCHORED_BOUNDED` at outer device corners (or `GAME_FULLSCREEN` `933 × 622 dp`). |
| **Vertical `HALF_OPENED` Book** (Wide `933 × 624` or Ultra `750 × 832`) | **`DOCKED_RIGHT`** snapped to `fold.bounds.right` | Left half `0..fold.left` (`466 × 311` or `374 × 249`) | Right half `fold.right..W` (`~466` or `~374 dp`). Zero widgets or touch targets cross an angled or occluding hinge! |
| **Near-Square `FLAT` Inner Fixture** (`750 × 832 dp` Ultra / Fold 7 portrait axis) | **`DOCKED_BOTTOM`** (controller) or `PORTRAIT_DECK` + `COMPACT_STRIP_1ROW` (touch) | **`750 × 500 dp`** (**4× larger** than 50/50 vertical split's `374 × 249`!) | Remaining `312–332 dp` bottom region hosts outer-corner touch deck + 1-row glance strip, or user-selected `DOCKED_RIGHT` (`428 × 285` game + `320` rail). |
| **Flex / Tabletop Clamshell** (`704 × 852 dp`, hinge `y = 438`) | Upper Game + Lower **`TABLETOP_SPLIT_DECK`** (touch) or **`DOCKED_BOTTOM`** (controller) | **`657 × 438 dp`** (`93%` width; `627 × 418` w/ bar) | Lower `704 × 414 dp`: Touch = **Left D-pad (`180 dp`) + Center `TACTICAL_HUD_2ROW` (`344 dp`) + Right A/B/L/R (`180 dp`)** horizontally; Controller = full `704 × 414 dp` 2-col Companion. |
| **8.8" / 11" / 14.6" Tablets Landscape** (`1192×676` / `1280×720` / `1538×880`) | **`DOCKED_RIGHT`** (`340 / 380 / 440 dp` rail, collapsible) | `850×567` / `898×599` / `1096×731 dp` | Rail Feasibility Solver reserves `railW` *first*, then fits 3:2 video (86–92% height fill). Touch controls are dp-bounded & bottom-corner anchored. |

### 3.4 Resolving the Right-Edge Drawer vs. Android Gesture Nav & `SurfaceView` Compositing

- **No Right-Edge Swipe-to-Open & No Landscape Bottom-Sheet:** Android gesture navigation owns both left and right screen edges for system Back (and in immersive mode `BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE`, the first edge swipe reveals system bars). Meanwhile, a bottom sheet in `396 dp` landscape covers the entire game.
- **Button/Chord-Opened Opaque `MODAL_SIDE_SHEET` & `MODAL_FULL_SHEET`:**
  - **Open strictly via:** (1) On-screen `Companion` utility pill or `BattleGlanceHudView` expand tap, (2) Configurable controller shortcut (`L3` / `R3` / chord), or (3) Non-intrusive battle peek tap.
  - **Close via:** Tap `overlayScrimView`, tap `[✕ / Collapse]` header action, swipe-to-close *starting inside the open sheet header/handle*, controller shortcut, or system Back.
  - **Zero `SurfaceView` Clipping Artifacts:** Render `localCompanionHost` as an opaque rectangular `DualDexTheme.Color.background` panel with a crisp `1–2 dp` border stroke (no rounded-corner `ViewOutlineProvider` clipping over `EmulatorSurfaceView`).
  - **Coordinated Battle Auto-Open Rules ([CompanionScreenView.kt](../app/src/main/java/com/dualdex/companion/ui/CompanionScreenView.kt#L603-L615)):**
    - `EXTERNAL_PRESENTATION` / `DOCKED_*`: Existing `BattleAutoOpenReturn` switches to `BATTLE` tab (unless user is actively typing in an `EditText`) and restores the prior tab on battle exit.
    - Collapsed (`MODAL_*` closed): Updates `BattleGlanceHudView` / pulses `FLOATING_PEEK_PILL` without forcibly hijacking gameplay; if the user manually dismisses the sheet mid-battle, suppresses auto-reopen until the *next* distinct battle; layout/resize transitions never replay `wasInBattle`!

---

## 4. Input Ownership, Keyboard Play, Gamepad Hot-Plug & Modernized `TouchOverlayView`

### 4.1 Explicit Input Ownership State Machine (`InputOwnershipRouter`)

Filtering `MainActivity.dispatchKeyEvent` solely on `SOURCE_GAMEPAD` / `SOURCE_JOYSTICK` would **break existing keyboard gameplay** (`Z, X, C, V, A, S, Enter, Space` + D-pad arrows in [InputManager.kt](../app/src/main/java/com/dualdex/emulator/InputManager.kt#L202-L218)), whereas routing `SOURCE_KEYBOARD` unconditionally would prevent typing `a/s/z/x/c/v/space/enter` into Companion editors ([AchievementsScreenView.kt](../app/src/main/java/com/dualdex/companion/ui/AchievementsScreenView.kt#L146), [CheatsScreenView.kt](../app/src/main/java/com/dualdex/companion/ui/CheatsScreenView.kt#L355-L387), [DualDexComponents.kt](../app/src/main/java/com/dualdex/companion/ui/DualDexComponents.kt#L204)) and [DocsScreenView.kt](../app/src/main/java/com/dualdex/companion/ui/DocsScreenView.kt#L636) `WebView`. Furthermore, `Activity.dispatchKeyEvent` never sees events dispatched to `AlertDialog` windows or Display 1's `CompanionPresentation` window, and unconsumed `KEYCODE_BUTTON_B` synthesizes `KEYCODE_BACK`!

Install one shared **`InputOwnershipRouter`** across `MainActivity` and `CompanionPresentation` (preserving automated battle arbitration in [ControllerInputRouter.kt](../app/src/main/java/com/dualdex/emulator/ControllerInputRouter.kt#L14-L57)):

| Active Ownership State | Trigger Condition | Physical Gamepad (`isTrueGamepadEvent`: `KEYCODE_BUTTON_*` or `isFromSource(GAMEPAD/JOYSTICK)`) | Hardware / BT Keyboard (`Z/X/C/V/A/S/Enter/Space/Arrows`) | `KEYCODE_BUTTON_B` & System `BACK` |
|---|---|---|---|---|
| **`1. DIALOG`** | Modal `AlertDialog` window active (Cheats, Saves, Exit confirm) | Standard Android dialog focus navigation (`releaseAllInputs()` on dialog entry). | Standard dialog focus / text entry. | `B` / `BACK` dismisses dialog normally. |
| **`2. TEXT_ENTRY`** | Focused view has `onCheckIsTextEditor() == true` (`EditText`) | Routes to `InputManager` if game is visible & unpaused (`EXTERNAL` / `DOCKED` / `MODAL_SIDE_SHEET`); consumed as no-op if paused. | **100% routed to focused `EditText` / IME** (zero gameplay side effects!). | `BUTTON_B` consumed (never fires Activity Back!); system `BACK` dismisses IME first. |
| **`3. WEBVIEW`** | Focused view is inside `DocsScreenView` `WebView` | Routes to `InputManager` if game is visible & unpaused. | Routed to `WebView` scrolling / in-page search. | `BUTTON_B` consumed by game; system `BACK` runs `WebView.goBack()` if `canGoBack()`. |
| **`4. MODAL_OVERLAY`** | `MODAL_FULL_SHEET` covers `>50%` of video & pause-on-overlay (`SD-3`) is active | `L3`/`R3`/Companion chord closes sheet; D-pad/A/B navigate Companion Views. | Companion View traversal; `Esc` closes sheet. | `BUTTON_B` or system `BACK` closes sheet and resumes `GAME`. |
| **`5. GAME` (Default)** | Gameplay active (even if user tapped a non-text Companion tab/button on Display 0 or Display 1!) | **100% routed to `InputManager` → `ControllerInputRouter`**. | **`InputManager` bindings (`Z/X/C/V/A/S/Enter/Space/Arrows`) routed to game!** | `BUTTON_B` mapped to GBA B/A and **consumed**; system `BACK` enters layered Back callback. |

- **Fix Generic Motion Bitmask Bug ([InputManager.kt](../app/src/main/java/com/dualdex/emulator/InputManager.kt#L135-L138)):** `(event.source and InputDevice.SOURCE_GAMEPAD) != 0` matches shared low `SOURCE_CLASS_*` bits on mice, styluses, and touchpads when hoisted to Activity level. Replace with `event.actionMasked == MotionEvent.ACTION_MOVE && (event.isFromSource(InputDevice.SOURCE_JOYSTICK) || event.isFromSource(InputDevice.SOURCE_GAMEPAD))`.
- **Mandatory Held-State Recovery (`InputManager.releaseAllInputs()`):** Currently `MainActivity.onWindowFocusChanged(false)` (`:1123–1128`) and `onPause()` (`:1132`) only call `resetTriggers()` (`InputManager.kt:128–133`), leaving [ChordMatcher.kt](../app/src/main/java/com/dualdex/emulator/ChordMatcher.kt#L21-L46) `held`/`withheld`, stick/hat directions, `holdSpeedState`, and `ControllerInputRouter` masks stuck pressed. Implement `releaseAllInputs()` clearing **all** physical keys, axes, triggers, chords, speed holds, `touchMask`, and `ControllerInputRouter.setPhysicalMask(0)` on: `onPause()`, window-focus loss to external windows (excluding focus handoff to `CompanionPresentation` while dual-screen game runs!), `onInputDeviceRemoved(activeDeviceId)`, `DIALOG` / paused `MODAL_OVERLAY` entry, and ROM unload. Track consumed key-downs by `(deviceId, keyCode)` so an orphaned key-up after a state change is swallowed cleanly.
- **Tap-Game Focus Hand-Back & Companion Shortcut:** Tapping `gamePaneHost` requests focus on `EmulatorSurfaceView` and hides any open soft IME. Default Companion toggle shortcut to **`L3` (`KEYCODE_BUTTON_THUMBL`) or `R3` (`KEYCODE_BUTTON_THUMBR`)**, plus an optional user-configurable chord in `ChordMatcher` (never defaulting to `SELECT+START`, which passes the first button to the game per `ChordMatcher.kt:6–8` and collides with in-game combos).

### 4.2 Modernized `TouchOverlayView` (Grounded in Exact `origin/main` Baseline)

[TouchOverlayView.kt](../app/src/main/java/com/dualdex/emulator/TouchOverlayView.kt#L60-L155) **already** implements multi-pointer hit evaluation (`:109–119`), `HapticFeedbackConstants.VIRTUAL_KEY` feedback (`:123`), and `InputDeviceListener` registration (`:140–155`), and is only constrained to 3:2 when `GameStatusBar` is enabled ([GameStatusBar.kt](../app/src/main/java/com/dualdex/emulator/GameStatusBar.kt#L108-L129)). Upgrade it into a production handheld control surface:

1. **DP-Calibrated, Bounded & Thumb-Anchored Layouts:** Replace `val u = min(w, h) / 10f` (`:81` — which yields cramped targets in small splits and oversized ~140 dp buttons on 14.6" tablets) with dp-bounded cluster specs (`124–144 dp` 8-way D-pad, `52–60 dp` A/B buttons, `64 × 36 dp` L/R shoulders, `52 × 28 dp` START/SELECT, user scale `80%–125%`, opacity `25%–90%`) anchored inside `touchSafeInsets` across `PORTRAIT_DECK`, `LANDSCAPE_PILLARBOX`, `TABLETOP_SPLIT_DECK`, and `CORNER_ANCHORED_BOUNDED`.
2. **Per-Pointer Gesture Ownership & Empty-Space Pass-Through:** Replace unconditional `return true` (`:125`) with tracked pointer ownership: on `ACTION_DOWN`, claim the sequence (`return true`) **only** when `(x, y)` hits an interactive control/utility target (plus ergonomic D-pad slop radius `1.25×`); otherwise `return false` so taps on `gamePaneHost` or `BattleGlanceHudView` pass straight through. Once claimed, retain multi-finger D-pad sliding + simultaneous `B+A+R` chorded play cleanly across `ACTION_POINTER_DOWN`/`MOVE`/`POINTER_UP`/`CANCEL`, and reset `lastMask = 0` on layout transitions.
3. **Guarded Touch Utility Pills & Accessibility (`≥ 48 dp` Targets):**
   - **Companion Toggle** (1-tap open/close; subtle accent pulse when `isInBattle` is true).
   - **Fast-Forward** (tap toggle or hold, synced with `applySpeedStep`).
   - **Rewind** (press-and-hold; hidden/disabled automatically under RetroAchievements Hardcore mode).
   - **Pause / Save Menu (`Quick Save` & Guarded `Quick Load`):** Never place an instant 1-tap `Quick Load` next to gameplay buttons. Place `Quick Save` (deliberate tap + toast) and `Quick Load` (**long-press or confirm menu**) inside a compact Pause/State pill, reusing [MainActivity.kt](../app/src/main/java/com/dualdex/MainActivity.kt#L203-L222)'s ROM-identity and RetroAchievements Hardcore restrictions. Expose utility buttons via `ExploreByTouchHelper` virtual accessibility nodes for TalkBack / Switch Access.
4. **Pressed-State Visuals:** Render active button fills, rim strokes, and active D-pad directional quadrant highlights on `Canvas` alongside existing `VIRTUAL_KEY` haptics.
5. **Capability Classification + Last-Input-Wins Gamepad Visibility:**
   - Tighten `hasPhysicalGamepad()` (`:128–132`): require `!d.isVirtual`, `SOURCE_GAMEPAD`, and `d.hasKeys(KEYCODE_BUTTON_A, KEYCODE_BUTTON_B, KEYCODE_BUTTON_START).count { it } >= 2` (supporting D-pad-only retro pads without requiring `AXIS_X`, while rejecting accelerometers, styluses, mice, and composite BT keyboards).
   - Support 4 user modes (`AUTO_LAST_INPUT`, `ALWAYS`, `CONTROLLER_ONLY`, `HYBRID_UTILITY_ONLY`). In `AUTO_LAST_INPUT`, physical gamepad button presses hide the overlay, while tapping `gamePaneHost` reveals a non-intrusive 3-second `[🎮 Show Touch Controls]` recovery pill so an idle connected controller never strands a touch player.

### 4.3 Layered `OnBackPressedCallback` Precedence

Register deterministic `OnBackPressedCallback` layers (with `KEYCODE_BUTTON_B` already consumed in `GAME`/`TEXT_ENTRY`/`WEBVIEW` states so GBA `B` never triggers Back!):
1. System IME dismissal or active modal `AlertDialog`.
2. Expanded transient utility/state popup.
3. Visible & focused `DocsScreenView` `WebView` (`canGoBack() == true`).
4. Close open `MODAL_SIDE_SHEET` / `MODAL_FULL_SHEET` Companion overlay.
5. Navigate back from secondary `MORE` sub-screens (`Achievements`, `Cheats`, `Patch`, `Settings`) to primary tab.
6. Active ROM session: if launched from an external frontend (`backToFrontend.isEnabled` at [MainActivity.kt](../app/src/main/java/com/dualdex/MainActivity.kt#L477-L486)), preserve `moveTaskToBack(true)` return-to-frontend behavior; otherwise open an explicit, gamepad-navigable **Pause / Exit Session** confirmation sheet (superior to a fragile timed double-Back toast).

---

## 5. Responsive Companion Chrome, Sub-Screens & Build/Platform Compliance

### 5.1 Three-Tier Companion Information Architecture

Because [BattleConsoleScreenView.kt](../app/src/main/java/com/dualdex/companion/ui/BattleConsoleScreenView.kt#L742) (`:742, 2104`) requires `64 dp` minimum move-tile height (`128 dp` for a 2×2 grid alone), shrinking outer chrome cannot turn the full `CompanionScreenView` into a `115–276 dp` portrait strip. DualDex uses **three shared-ViewModel presentations**:

1. **`BattleGlanceHudView` (Purpose-Built Single-Screen Strip/Pill, `44–280 dp` high):** Binds directly to `CompanionViewModel` state flows with zero duplicated calc logic.
   - *Overworld:* Compact 6-slot party HP/status mini-bar + active route/Nuzlocke chip + `[Companion ↗]` button.
   - *In-Battle `COMPACT_STRIP_1ROW` (`72–179 dp`, e.g., Fold 8 Cover & GB/C portrait):* Player vs. Foe HP%, typing badges, speed/turn-order indicator, top damage range summary, and `[Battle Console ↗]` button.
   - *In-Battle `TACTICAL_HUD_2ROW` (`≥ 180 dp`, e.g., 20:9 GBA portrait & Tabletop center):* Adds a compact `2×2` move-damage & effectiveness summary grid (`38–42 dp` glance chips) + 1-tap expand to full Companion.
2. **`CompanionScreenView` — `ChromeDensity.COMPACT` (Docked Rails `320–420 dp` wide, Short Bottom Panes & Modal Sheets):**
   - Slims Navigator outer shell+bezel inset ([CompanionScreenView.kt](../app/src/main/java/com/dualdex/companion/ui/CompanionScreenView.kt#L176-L180)) from `18 dp` combined to `4 dp` (`2 dp` per side).
   - Condenses `contextBar` (`:184–265`) to `28–32 dp` (hiding redundant host clock/battery, adding a `48 × 48 dp` `[⇥ Collapse / ✕]` button) and bottom tab bar (`:266–296`) from `60 dp` to `48 dp`, reducing fixed vertical chrome from `~114–120 dp` to **`~80–84 dp`**.
3. **`CompanionScreenView` — `ChromeDensity.STANDARD`:** Unchanged on Display 1 (`CompanionPresentation`) and large `> 420 dp` tablet panes.

### 5.2 Per-Screen Responsive Fixes & IME Inset Isolation

| Screen / Component (`origin/main` Path) | Verified Single-Screen Defect | Concrete Fix |
|---|---|---|
| **`PartySlotView`** ([PartySlotView.kt](../app/src/main/java/com/dualdex/companion/ui/PartySlotView.kt#L499-L515)) | Line `503` falls back to `resources.displayMetrics.heightPixels / 2` when measured `UNSPECIFIED` inside a `ScrollView`, mis-sizing grids in rails, sheets, and split-screen. | Preserve `PartySlotModel.chooseGrid()`; pass the enclosing Companion content viewport height budget explicitly instead of display-global `heightPixels / 2`. |
| **`BattleConsoleScreenView`** ([BattleConsoleScreenView.kt](../app/src/main/java/com/dualdex/companion/ui/BattleConsoleScreenView.kt#L742)) | `64 dp` move tiles + multi-badge headers crowd `<340 dp` rails and `<420 dp` heights. | Allow `52 dp` compact move tiles under `ChromeDensity.COMPACT` when viewport height `<420 dp`; wrap or horizontally scroll field/weather chips under `<360 dp` width. |
| **`CalcTabScreenView`** ([CalcTabScreenView.kt](../app/src/main/java/com/dualdex/companion/ui/CalcTabScreenView.kt#L60-L241)) | Raw pixel literals (`20`, `16` at `:61, 73, 89, 105–153, 179`), non-theme colors (`:60–222`), and `Spinner` popup (`:227–241`) inside side sheets. | Replace raw `px` with `DualDexTheme.Spacing` tokens (`compact = 8 dp`, `standard = 12 dp` — avoiding `20px → 20dp` padding inflation!) and `DualDexTheme.Color`; test `Spinner` inside `MODAL_SIDE_SHEET` and swap to a themed dialog picker only if popup anchoring/focus breaks. |
| **`PcBoxScreenView`** ([PcBoxScreenView.kt](../app/src/main/java/com/dualdex/companion/ui/PcBoxScreenView.kt#L68-L95)) | Six `48 dp` columns + five `2 dp` gaps + `16 dp` padding = `314 dp` before outer chrome, squeezing cells in `320 dp` rails. | **Preserve authentic 6×5 box grid** (spatial memory matters); allow `44–48 dp` cells inside a clean horizontal+vertical scroll container when content width `<314 dp`, plus optional compact list view. |
| **`MapScreenView`** ([MapScreenView.kt](../app/src/main/java/com/dualdex/companion/ui/MapScreenView.kt#L115-L212)) | Top pill + 3 region buttons (`:182–201`) + bottom `AREA INFO` card collide on narrow/short panes. | Collapse region buttons into a single dropdown/segmented chip based on **measured label width** vs. available width; make `AREA INFO` collapsible to a `40 dp` peek bar when height `<420 dp`. |
| **`DocsScreenView`** ([DocsScreenView.kt](../app/src/main/java/com/dualdex/companion/ui/DocsScreenView.kt#L672-L749)) | Four text buttons (`Back`, `Forward`, `Reload`, `External`) overflow narrow rails. | Replace text buttons with `48 × 48 dp` accessible icon buttons (`contentDescription` preserved) + ellipsized title; keep cached `WebView` alive across sheet toggles and destroy via `release()` (`:1019–1027`). |
| **`SettingsScreenView`** ([SettingsScreenView.kt](../app/src/main/java/com/dualdex/companion/ui/SettingsScreenView.kt#L763-L768)) | Hardcoded `"AYN Thor physical hardware controller mapping."` copy; no adaptive layout/touch controls settings. | Generalize copy to `"Physical controller mapping (gamepads & dual-screen handhelds)"` (retaining AYN/Retroid A↔B guidance) and expose Layout Override, External Monitor Role (`SD-1`), Touch Mode/Scale/Opacity, Companion Shortcut, Pause-on-Overlay (`SD-3`), and **Reset Adaptive Defaults**. |
| **`EditText` / `IME` Handling** (Calc, Cheats `:387`, RA `:146`) | Soft keyboard overlaps bottom editors or shifts gameplay. | Apply `WindowInsetsCompat.Type.ime()` bottom inset + `requestChildRectangleOnScreen` strictly to `localCompanionHost` scroll containers; `gamePaneHost` ignores `ime()` insets. |

### 5.3 Gradle, Jetpack WindowManager & Decoupled Android 15–17 SDK Migration

- **Verified `androidx.window:window:1.5.1` Metadata:** Google Maven AAR metadata for `androidx.window:window:1.5.1` specifies **`minCompileSdk = 34`** and **`minAndroidGradlePluginVersion = 8.1.1`** — compatible with DualDex's current `compileSdk = 34` ([app/build.gradle.kts](../app/build.gradle.kts#L85)) and **AGP `8.5.2`** ([build.gradle.kts](../build.gradle.kts#L2)). Transitive `kotlinx-coroutines-android` and `androidx.lifecycle` are **already** on DualDex's runtime classpath via `appcompat:1.7.0` (used in [FrontendLaunchActivity.kt](../app/src/main/java/com/dualdex/FrontendLaunchActivity.kt#L9-L13)).
- **Mandatory Phase 0 Kotlin `1.9.24` Compile Spike:** Day 1 of Phase 0 verifies `implementation("androidx.window:window:1.5.1")` against Kotlin `1.9.24` via `./ci.sh all` (confirming Kotlin ABI metadata compatibility and exact `WindowSizeClass` v1.5 symbols before any code depends on them). Keep `window-testing` and Robolectric **out** of `app/build.gradle.kts` unless an instrumented `androidTest` suite is added later; `DisplayLayoutPolicyTest` runs on pure JVM JUnit 4.
- **Decoupled `compileSdk/targetSdk 34 → 35/36` Path (`SD-4`):**
  1. **Deliver Adaptive Architecture on `compileSdk 34 / targetSdk 34` First:** Replace `android:windowFullscreen` (`res/values/themes.xml:3`) with `WindowCompat.setDecorFitsSystemWindows(window, false)`, `WindowInsetsControllerCompat` (`BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE`), and explicit `systemBars() ∪ displayCutout()` inset consumption. Test large-screen/foldable compliance immediately on Android 16/17 images by enabling **`UNIVERSAL_RESIZABLE_BY_DEFAULT`** in App Compatibility Flags. Do **not** declare `android:appCategory="game"` as a shortcut around large-screen resizability (`:app-champions` is a utility companion, and DualDex natively supports every size class).
  2. **Standalone Post-Beta Toolchain Upgrade PR (`compileSdk/targetSdk 35 → 36`):** Because `compileSdk 35` requires AGP `≥ 8.6.0` and `compileSdk 36` requires AGP `≥ 8.9.1` (+ Kotlin `2.0+`), perform the AGP/Kotlin/SDK bump as an isolated build-infrastructure PR (`SD-4`) with zero mixed UI refactoring.
  - **Implementation status (`2026-12-24`):** the upgrade is implemented in PR #295 (W4C): `compileSdk`/`targetSdk 36`, AGP `8.9.1`, Kotlin `2.1.20` and Gradle `8.11.1`. It precedes the beta and shares its PR with predictive Back and desktop shortcuts, so it departs from the sequencing above. The two steps, and the `compileSdk 34` / AGP `8.5.2` / Kotlin `1.9.24` figures in this section, record the original plan.

### 5.4 Reuse Bridge for GB/GBC, NDS & Standalone `:app-champions` ([LONG_TERM_PLATFORM_ROADMAP.md](LONG_TERM_PLATFORM_ROADMAP.md))

Platform-expansion work stays strictly in its own roadmap milestones, reusing three clean seams established here:
1. **GB / GBC (`#1B`, `10:9`):** Supplies `CorePresentationSpec(aspect = 10f / 9f)` once `F0`/`A1` suppresses mGBA SGB `256×224` borders; `DisplayLayoutPolicy`'s flexible `midH` automatically selects `COMPACT_STRIP_1ROW` on 20:9 portrait phones (`188 dp` remaining).
2. **Nintendo DS (`#2`, Dual `4:3`):** Extends `CorePresentationSpec` in Milestone `DS` with a dedicated dual-viewport composer + `RETRO_DEVICE_POINTER` touch transform (replacing naive zero-margin `416×312×2` stacking with hinge-clear top/bottom clamshell and top-sidecar layouts).
3. **Standalone `:app-champions` & Switch/3DS Level 1 (`#1A`, `F5` / `D-1`):** Consumes `WindowGeometrySnapshot`, `FoldSnapshot`, `ChromeDensity`, and the responsive Companion views from shared `:core-ui` **without inheriting `EmulationSessionHolder` or `EmulatorSurfaceView`** (`gamePaneRect = null`): Compact 1-pane (`<600 dp`), Crease-Aware 2-pane (`600–1199 dp` Fold 8 / tablet), Large 3-pane (`≥1200 dp`), plus Display 1 `CompanionActivity` on AYN Thor post-`S0`.

---

## 6. Staged Implementation Plan, Approved Decisions & Senior Review Audit Trail

### 6.1 Realistic Effort Bands & Staged Delivery (1 Experienced Senior Android Engineer)

Incorporating Astra and Fable's ~2× scope realism check, effort is budgeted honestly across three delivery tiers (strictly GBA scope; GB/GBC, NDS, and Champions are budgeted separately in [LONG_TERM_PLATFORM_ROADMAP.md](LONG_TERM_PLATFORM_ROADMAP.md)):
- **Prototype (Phase 0 + Portrait Unlock Proof-of-Life):** **1.5–2 weeks**
- **Focused Shippable MVP (Phases 0, 1A, 1B, 2 — Session Continuity, Single Root, Input Router, Phone Portrait/Landscape, Tablet Rail, Thor Parity):** **5–6.5 weeks**
- **Full Release-Quality GBA Adaptive (Phases 0–4 — + Fold 8 / Ultra Postures & Tabletop Deck, Purpose-Built `BattleGlanceHudView`, All 7 Sub-Screen Passes, Full API 28–37 & Hardware Soak):** **9–12.5 weeks**

| Phase | Focused PR Scope | Effort | Concrete Verification & Exit Gates |
|---|---|---|---|
| **Phase 0 — Build Spike, Leak Fix & Input Quick Wins** *(Zero layout change)* | `window:1.5.1` + Kotlin `1.9.24` compile spike; fix `CompanionScreenView` hot-plug `release()` (`MainActivity.kt:1014–1049`); add `keyboard\|navigation` to `configChanges`; fix `InputManager.kt:136` `isFromSource` + `releaseAllInputs()`; fix `PartySlotView.kt:503` pane budget. | **0.5–1w** (3–5d) | `./ci.sh all` green; expanded `InputManagerShortcutTest` & `PartySlotModelTest`; zero AYN Thor diff. |
| **Phase 1A — `EmulationSessionHolder` & Permanent `AdaptiveRootContainer`** | Extract retained AndroidX `ViewModel` (`EmulationSessionHolder`) separating config-recreation vs. process death vs. exit; fix `FrontendLaunchActivity` async copy retention; single permanent `AdaptiveRootContainer` (zero `GLSurfaceView` reparenting); thread-safe `CoreVideoGeometry`; `density\|uiMode` + targeted density-delta chrome rebuild. | **1.5–2w** | Forced `Activity.recreate()`, simulated `densityDpi` switch, and Display 1 hot-plug keep game/audio/SRAM live with **0 `surfaceDestroyed` events** on in-place transitions and **0 duplicate polling loops**. |
| **Phase 1B — Edge-to-Edge Insets, `InputOwnershipRouter` & Layered Back** | Separate PR: `setDecorFitsSystemWindows(false)`, differentiated `renderSafe`/`touchSafe`/`ime` insets (with `displayCutout()`), shared `InputOwnershipRouter` (`GAME`/`TEXT_ENTRY`/`WEBVIEW`/`MODAL_OVERLAY`/`DIALOG` + `CompanionPresentation` forwarding + `BUTTON_B` consumption), layered `OnBackPressedCallback`, `UNIVERSAL_RESIZABLE_BY_DEFAULT` check. | **1–1.5w** | Typing `Z X C V A S Enter Space` in Calc/Cheats/RA `EditText` triggers **0 game inputs**; keyboard play works in `GAME`; unplugging gamepad mid-hold clears input in 1 frame; IME never moves `EmulatorSurfaceView`. |
| **Phase 2 — `DisplayLayoutPolicy`, Phone/Tablet Modes & `TouchOverlayView` v2** *(MVP Cut Line)* | Pure-JVM `DisplayLayoutPolicy` + `DisplayLayoutPolicyTest`; programmatic landscape lock in `EXTERNAL_PRESENTATION` + single-screen orientation unlock (`MainActivity` & `FrontendLaunchActivity`); dp-bounded `TouchOverlayView` (`PORTRAIT_DECK`, `LANDSCAPE_PILLARBOX`, `CORNER_ANCHORED_BOUNDED`, pointer pass-through, pressed visuals, guarded Quick Load, capability + last-input-wins); opaque `MODAL_SIDE_SHEET` / `MODAL_FULL_SHEET`. | **2–2.5w** | **MVP Gate:** Pure-JVM geometry fixture suite + hardware verification on 20:9 phone (portrait touch + landscape USB-C/BT controller), 11" tablet, and **AYN Thor zero-regression check**; `./ci.sh all` green. |
| **Phase 3 — Foldable Postures, Tabletop Deck & `BattleGlanceHudView`** | Lifecycle-safe `WindowInfoTracker` collection + root-coordinate `FoldSnapshot` + no-hinge fallback; vertical `HALF_OPENED` Book Split, `FLAT` Rail/50:50/Fullscreen presets, horizontal `HALF_OPENED` + manual 1-tap `CLAMSHELL_TABLETOP` (`TABLETOP_SPLIT_DECK`); purpose-built `BattleGlanceHudView` (`PEEK_PILL` / `1ROW` / `2ROW`) + coordinated `BattleAutoOpenReturn`. | **1.5–2.5w** | Verified on Fold 8 Cover (`~10:16`), Tall Cover (`21:9`), Wide Inner (`~4:3`), Near-Square Inner (`~9:10` both rotations), `HALF_OPENED` vertical & horizontal postures, and split-screen/freeform windows. |
| **Phase 4 — `ChromeDensity.COMPACT`, 7 Sub-Screens & Qualification Soak** | `ChromeDensity.COMPACT` (`~80–84 dp` chrome); responsive polish across `BattleConsole`, `CalcTab`, `PcBox`, `Map`, `Docs`, `PartySlot`, `Settings`; full API 28–37, accessibility (`1.3×` font scale, TalkBack utility nodes, 3-button & gesture nav), and performance soak. | **2.5–3w** | All Companion tabs pass `320 dp` width & `340 dp` height touch-target (`≥48 dp`) audit; `./ci.sh coverage-test` + final `./ci.sh all` candidate green. |

### 6.2 Mandatory Device, Interruption & Performance Acceptance Matrix

- **Lifecycle & Interruption Gates:** (1) 20× rapid portrait↔landscape rotations with active battle audio/SRAM intact; (2) Cover → Inner → Cover fold across DPI buckets with zero stale layout px; (3) `FLAT` → `HALF_OPENED` Tabletop → `FLAT` with 0 black frames; (4) Controller unplugged while holding `Right + A + R2` releases all masks immediately; (5) Keyboard typing `Z X C V A S Enter Space` into Cheats/RA/Calc; (6) 10× external display attach/detach with 0 orphaned `WebView` instances; (7) Background kill / process-death auto-resume; (8) ES-DE / Daijisho `FrontendLaunchActivity` launch + Back `moveTaskToBack(true)` round-trip; (9) RetroAchievements Hardcore Quick-Load & Rewind blocks enforced on touch utility bar.
- **Device & API Matrix:** API 28 legacy baseline; API 35 enforced edge-to-edge; API 36/37 `UNIVERSAL_RESIZABLE_BY_DEFAULT` + Predictive Back; `360 dp` & `412 dp` slab phones; Fold 8 short wide cover + `~4:3` inner & Fold 7 / Fold 8 Ultra tall cover + near-square inner (physical Fold 7/8 hardware + foldable AVDs); 8.8" & 11–14.6" tablets (full + split-screen/freeform); **AYN Thor dual-display handheld**; USB-C controller, BT controller, BT keyboard; gesture nav, 3-button nav, and `1.3×` font scale.
- **Measured Performance Budgets:** 59.73 fps GBA frame pacing without audio underruns during panel toggles; **0 `surfaceDestroyed` callbacks** across in-place mode switches; `<16 ms` main-thread frame time on modal sheet open/close; stable Java/native heap after 25 Companion open/close/rebuild cycles; **exactly 1** active emulation loop and **1** `10 Hz` RAM poller across any recreation sequence.

### 6.3 Approved Owner Decisions (`2026-12-19`)

| ID | Phase | Status | Approved Decision |
|---|---|---|---|
| **SD-1** | Phase 2 | **Approved** | **Built-in handheld auto-Companion on Display 1 (AYN Thor unchanged) + configurable `External Monitor Role: Companion \| Game`** for HDMI/DeX monitors (fixing [DisplaySelectionPolicy.kt](../app/src/main/java/com/dualdex/DisplaySelectionPolicy.kt#L35-L58) phone-on-TV inversion). |
| **SD-2** | Phase 3 | **Approved** | **Geometry-fitted `320–360 dp` Right Rail (landscape) / Top-Bottom Stack (portrait) when unfolded `FLAT`**, snapping to **50/50 Crease Split** automatically when `HALF_OPENED`. |
| **SD-3** | Phase 1B / 2 | **Approved** | **Configurable auto-pause (`ON` by default)** when `MODAL_FULL_SHEET` obscures `>50%` of gameplay (`videoViewportRect`); docked rails and non-covering side sheets keep gameplay live. |
| **SD-4** | Phase 0 / Post-Phase 4 | **Approved** | **Ship adaptive architecture on `compileSdk/targetSdk 34` first** (verified with `UNIVERSAL_RESIZABLE_BY_DEFAULT` on Fold 7/8 hardware + API 36/37 images), and run `targetSdk 36` + AGP `8.9.1+` / Kotlin `2.0+` as a separate standalone post-beta infra PR. *(Original sequencing; the upgrade was implemented early, in PR #295. See §5.3.)* |

---

## 7. Cross-Family Senior Review Audit Trail (Astra + Fable Synthesis)

| Review Topic | Astra (`gpt-6.3-astra`) Catch | Fable (`claude-fable-5-2`) Catch | Principal Architect Adjudication & Resolution |
|---|---|---|---|
| **Session Lifecycle vs. `density` in `configChanges`** | **P0:** Activity recreation destroys `CompanionViewModel` (`MainActivity.kt:63`), tears down `LibretroCoreCoordinator` (`:1195`), skips launch intent (`:639`), and breaks `FrontendLaunchActivity` async copy (`:30, 68`); warned against `density` without full refresh. | **P0:** Leaving `density` out causes Cover↔Inner fold to recreate `MainActivity` and interrupt gameplay; recommended declaring `density` + rebuilding density-baked chrome (`rebuildCompanionForStyleChange` `:843` + `GameStatusBar.kt:69, 135`). | **Synthesized Both Layers (§2.1):** Retain session + `CompanionViewModel` + core ownership in `EmulationSessionHolder` (AndroidX `ViewModel`, handling unexpected `fontScale`/locale/system recreation & process death) **AND** declare `density` with targeted in-place chrome rebuild so Cover↔Inner folds are 100% seamless; fixed `FrontendLaunchActivity` async copy retention. |
| **`GLSurfaceView` Re-Parenting & Companion Hot-Plug** | **P0:** `gameContainer()` (`:789`) detaches before `gameFrameFor()` (`:990`), risking `EmulatorSurfaceView.kt:375, 409` silent black screen; `CompanionPresentation` requires its own Display-1-context View; `DocsScreenView` WebView needs `release()` (`:1019`). | **P0:** Mode switches must never call `setContentView` or detach `GLSurfaceView`; never animate game pane bounds (`surfaceChanged` thrash); avoid rounded-corner clipping over `SurfaceView`; publish `frameMetadata` aspect from GL thread safely; fix `:1014` hot-plug leak. | **Unified Permanent Host (§2.2, §2.3):** Single `AdaptiveRootContainer` installed once; `EmulatorSurfaceView` never detached; game bounds snap while only sheets/scrims animate (opaque rectangular bounds); separate Activity vs. Presentation `CompanionScreenView` instances with deterministic `release()`; main-thread `CoreVideoGeometry` publisher. |
| **6-Mode Conflation, Orientation Lock & Geometry Math** | **P0:** 6 modes conflate topology/posture/input/overrides; `840 dp` fails full-height GBA + `320 dp` rail math (`1192×676` leaves `178 dp`); portrait `275+268+300 = 843 dp` leaves `0 dp` for `20 dp` status bar or GB/C (`172 dp`) or Fold 8 Cover (`120 dp`); Wide Fold 50/50 wastes 75% area (`320 dp` rail = `+73%` game) & strands right-thumb controls; tabletop lower `414 dp` can't stack HUD+controls vertically; missed vertical `HALF_OPENED` book; corrected Fold 7 inner to `2184×1968`. | **P0:** Unlocking orientation globally regresses **AYN Thor**; gamepad sleep/wake must **never** re-layout panes mid-battle; Ultra/Fold 7 vertical-hinge window is `~750×832 dp` (`850×720` is rotated horizontal hinge); `FoldingFeature` is absent in split-screen (needs no-hinge fallback); slab landscape rail must be opt-in; flagged phone HDMI/DeX external-display inversion; treat all Fold 8 dp specs as provisional fixtures. | **Replaced with 5-Dimension Pure-JVM `DisplayLayoutPolicy` (§1.2, §3.1–3.3):** Pinned landscape programmatically in `EXTERNAL_PRESENTATION`; decoupled touch visibility from pane layout; solved rail feasibility before fitting video; added flexible `midH` portrait/cover HUD bands (`0 / 1-row / 2-row`), horizontal `TABLETOP_SPLIT_DECK`, outer-corner unfolded controls, corrected Fold 7 (`2184×1968`) & Ultra axes, added no-hinge fallbacks, and locked `SD-1` for HDMI/DeX monitors. |
| **Right-Edge Drawer vs. Gesture Nav & Landscape Sheet** | Right-edge swipe collides with Android Back / Predictive Back; recommended button-opened opaque panel in MVP and coordinated `CompanionScreenView.kt:608` battle auto-open rules. | Gesture nav claims both edges and immersive swipe only reveals system bars; `396 dp` landscape bottom sheet covers the entire game — lock swipe-to-open and use a side sheet opened by pill/chord only. | **Adopted Opaque Button/Chord-Opened `MODAL_SIDE_SHEET` / `MODAL_FULL_SHEET` (§3.4):** Zero right-edge swipe-to-open; swipe only to close from open sheet header; coordinated `BattleAutoOpenReturn` state machine. |
| **Input Routing, Keyboard Play & Held-State Reset** | **P1:** `InputManager.kt:136` source bitmask bug (`isFromSource` needed); `InputManager.kt:205–216` maps `Z/X/C/V/A/S/Enter/Space`, breaking `EditText` typing (`Achievements:146`, `Cheats:355, 387`, `DualDexComponents:204`); `resetTriggers()` (`:128`) misses held keys/axes/`ChordMatcher`; preserve `ControllerInputRouter` automation; `L3`/`R3` over `SELECT+START`. | **P1:** Filtering `SOURCE_GAMEPAD` breaks keyboard play (`:203–216`); Activity dispatch misses `AlertDialog` and `CompanionPresentation` windows; unhandled `KEYCODE_BUTTON_B` falls back to `BACK`; release all held buttons on focus loss. | **Built Shared 5-State `InputOwnershipRouter` (§4.1):** Installed across Activity + `CompanionPresentation`, separating `DIALOG`, `TEXT_ENTRY`, `WEBVIEW`, `MODAL_OVERLAY`, and `GAME`; preserves keyboard play in `GAME` and full typing in `TEXT_ENTRY`; consumes `BUTTON_B`; fixes `isFromSource`; adds authoritative `releaseAllInputs()`; defaults toggle to `L3`/`R3`. |
| **`TouchOverlayView` Baseline, Sizing & Utility Safety** | Noted haptics already exist (`:123`) and 3:2 clamp only applies when `GameStatusBar` is on (`:103–129`); bound tablet control size (`min/10` makes huge controls); guard `Quick Load` (reuse `MainActivity.kt:203–222` RA Hardcore checks); `BUTTON_A + AXIS_X` rejects D-pad-only pads; add recovery UI & accessibility nodes. | Confirmed haptics exist (`:121`) and status-bar nuance; `min(w,h)/10` yields ~140 dp tablet buttons (requires dp-sized rewrite); `AXIS_X` re-admits mouse/sensor false positives — combine `hasKeys` with last-input-wins; per-pointer down ownership for empty-space pass-through. | **Synthesized Complete `TouchOverlayView` v2 Spec (§4.2):** Accurate baseline citation; dp-bounded thumb-anchored clusters; per-pointer ownership pass-through; `Quick Load` guarded behind long-press/confirm with RA Hardcore check; `ExploreByTouchHelper` accessibility; capability (`>=2` gamepad keys, no `AXIS_X` requirement) + last-input-wins + 3s recovery pill. |
| **Companion Sub-Screens, WindowManager & Effort Scope** | Proved `200 dp` pane (`112 dp` content) cannot fit `64 dp × 2` move tiles (`BattleConsole:742, 2104`) → needs purpose-built Glance HUD; keep 6-col PC box (`314 dp`) scrollable; don't inflate `20px → 20dp` in Calc; fix `PartySlotView:503`; verified AGP table (`compileSdk 35 → 8.6.0`, `36 → 8.9.1`); estimated **8–13w** full / **5–7w** MVP. | Proved portrait strip needs dedicated Battle HUD view; flagged `PartySlotView.kt:503` `heightPixels / 2` bug; verified `window:1.5.1` AAR metadata (`minCompileSdk=34`, `minAGP=8.1.1`) + Kotlin `1.9.24` spike; feed policy plain data (drop Robolectric/`window-testing`); split Phase 1 PRs + add Phase 0; cut NDS/Champions from GBA budget; estimated **9–13w** full / **4–6w** MVP. | **Incorporated Every Item (§5, §6):** Added 3-tier IA with `BattleGlanceHudView`; fixed `PartySlotView:503`, semantic `CalcTab` tokens, scrollable 6×5 `PcBox`; verified `window:1.5.1` on `compileSdk 34` + Day-1 Kotlin `1.9.24` spike + pure-JVM tests; decoupled `targetSdk 36` PR; added Phase 0, split Phase 1A/1B, cut NDS/Champions to bridge seams, and re-baselined effort to **5–6.5w MVP / 9–12.5w Release-Quality**. |
