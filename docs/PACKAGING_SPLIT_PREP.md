# Packaging Split Prep: `:app-emulator` / `:app-champions` (Roadmap §2.5, `F5`)

**Status:** Partly landed (Wave 6A). `:core-domain`, `:core-calc` and the
Play-clean `:app-champions` exist next to `:app`, which is still the emulator app
under its old module name. Section 0 describes what landed. Sections 1–4 are the
original spec and use the target name `:app-emulator` for today's `:app`.

**Decisions it follows:** `D-1` (monorepo with two app targets) and `D-2`
(integrated GPLv3 `:app-emulator` once `melonDS DS` is embedded, first-party
source stays MIT). See [LONG_TERM_PLATFORM_ROADMAP.md](LONG_TERM_PLATFORM_ROADMAP.md)
§2.5 and §5. Licensing inventory: [THIRD_PARTY_NOTICES.md](../THIRD_PARTY_NOTICES.md).

---

## 0. Landed state (Wave 8 integration)

The Android modules compile against SDK 36. Both apps target SDK 36. All four
modules use Kotlin 2.1.20 and JVM 17, with AGP 8.9.1 for the Android modules.

```text
:core-domain  (org.jetbrains.kotlin.jvm, no android.*)
   ▲      ▲
   │      └── :core-calc  (com.android.library, libdualdex_calc.so)
   │             ▲
 :app         :app-champions
```

| Module | Contents today |
|---|---|
| `:core-domain` | `com.dualdex.nuzlocke`, `guide`, `system`, `state`, `BattlePresence`, `JsonDepthGuard`, the Gen III species ID map and the `ParsedPokemon` / `PlayerLocation` models. Live state adapters and profile-backed tests stay in `:app`. |
| `:core-calc` | `com.dualdex.core.calc.QuickJsCalcBridge`, its JSON contract, and `libdualdex_calc.so` (QuickJS-NG + `js_calc_engine.c` only). It packages `calc_bundle.js`, copied at build time from the one committed file in `app/src/main/assets/`. |
| `:app` | The emulator app (`com.dualdex`). Depends on `:core-domain` only. |
| `:app-champions` | `com.dualdex.champions`: one offline Activity that runs a sample calculation and shows its notices subset. No permissions and no AndroidX (`androidx.core` would add a permission to the merged manifest). |

**Deferred, on purpose:**

- **`:app` → `:app-emulator` rename (step 1).** Cosmetic, and a ~250-file move would
  conflict with every open feature PR. It gets its own commit after those merge.
- **`:app` → `:core-calc` dependency and the `DamageCalculator` move (step 4).** `:app`
  still links QuickJS into `libdualdex_native.so`. Depending on `:core-calc` now would
  ship a second copy of the engine in its APK.
- **`coverage`.** `HnsCoverage` calls the per-variant `HnsCoverageFactory`
  (`app/src/debug`, `app/src/release`), and its API uses battle, calculator and
  profile types that are still in `:app`.
- **The rest of `battle`, `calculator`, `pokemon` and `romhack` (step 3).** They depend
  on each other through `GameDataPack` and `RomHackProfile`, so they must move together,
  along with the generators that write into `app/src/main/java/`.
- **`:core-ui` (step 5) and the `store` / `sideload` flavors (step 6).**
- **A Champions release target.** `:app-champions` has the same `validateReleaseSigning`
  gate as `:app`, but `./ci.sh release` still builds only `:app`.

**Gates:** `./ci.sh test` runs the unit tests of all four modules,
`check_core_domain_pure.py` and the source half of `check_champions_play_clean.py`.
`./ci.sh champions-build` (also part of `build`) builds the Champions APK and checks its
contents, not only its file names: ELF identity, exports, dependencies and 16 KB segment
alignment, the merged manifest tree, native-load and class-loader references in the dex, hidden
executables, and a byte-for-byte match of the packaged bundle and notices.

---

## 1. Baseline before the split (`origin/main @ 994b13f`)

### 1.1 Build configuration

| Item | Current value | Split impact |
|---|---|---|
| Modules | `settings.gradle.kts`: `include(":app")` | Becomes several modules (§2) |
| Plugins | AGP `8.5.2`, Kotlin Android `1.9.24`, Gradle `8.8` | Unchanged. Library modules add `com.android.library` and `org.jetbrains.kotlin.jvm`. |
| SDK | `compileSdk 34`, `minSdk 28`, `targetSdk 34`, NDK `27.2.12479018` | Same in every module. Do not bump as part of the split. |
| `applicationId` / `namespace` | `com.dualdex` / `com.dualdex` | `:app-emulator` keeps `com.dualdex` so existing installs keep upgrading. `:app-champions` gets a new id (for example `com.dualdex.champions`). |
| `ndk.abiFilters` | `arm64-v8a`, `x86_64` | `:app-emulator` only |
| `externalNativeBuild` | `app/src/main/cpp/CMakeLists.txt` → `libdualdex_native.so` (reader, libretro host, QuickJS-NG, rcheevos) | Splits into an emulator-side lib and a calc-only lib (§2, `:core-calc`) |
| `jniLibs` | `app/src/main/jniLibs/<abi>/libmgba_libretro.so` (MPL-2.0) | `:app-emulator` only |
| `packaging.jniLibs.useLegacyPackaging` | `true` (extracts `.so` to `nativeLibraryDir` so `CoreLocator` can `dlopen()` by path) | `:app-emulator` only. `:app-champions` has no `jniLibs` dir, and `libcalc` loads via `System.loadLibrary`, so it keeps the AGP default (`false`). |
| `packaging.resources.excludes` | `/META-INF/{AL2.0,LGPL2.1}` | Copy into both app modules |
| R8 | `isMinifyEnabled = enableMinify` (off by default), `proguard-rules.pro` keeps JNI classes `LibretroHost`, `PokemonBridge`, `DamageCalculator`, `ParsedPokemon`, `PlayerLocation` | Move JNI keep rules to `consumer-rules.pro` in the module that owns each class |
| Release signing | `validateReleaseSigning` wired to `preReleaseBuild` | Copy into both app modules (human-only, AGENTS.md §4) |
| `BuildConfig.GIT_COMMIT_SHA` | Computed in `app/build.gradle.kts` | Both app modules. Move to a shared convention script or `buildSrc` only once a second consumer exists. |

### 1.2 Manifest inventory (`app/src/main/AndroidManifest.xml`)

| Entry | Purpose | `:app-emulator` | `:app-champions` |
|---|---|---|---|
| `INTERNET` | `AppUpdater` (GitHub Releases), `RaHttp` (RetroAchievements), `CoverArt`, `DocsScreenView` | Keep | **Remove** in `CH0`/`CH1` (offline). Add back only with a Data Safety review. |
| `READ_EXTERNAL_STORAGE` (`maxSdkVersion=32`) | Legacy ROM loading | Keep | **Remove** (SAF/Photo Picker only) |
| `REQUEST_INSTALL_PACKAGES` | `library/AppUpdater.kt` gives the downloaded APK to the system installer (`canRequestPackageInstalls`, `ACTION_VIEW`) | Keep in the sideload/GitHub Releases build. **Remove** in any Play or F-Droid flavor. | **Never declared.** Add a CI merged-manifest check. |
| `.DualDexApp` (Application) | App init | Keep | Own `Application` with no emulator init |
| `.MainActivity` (launcher, `singleTask`, landscape) | Emulator on top screen + companion presentation | Keep | Replace with the standalone companion Activity (`F2`/`F6`), with no forced orientation (see `SINGLE_SCREEN_ADAPTIVE_PLAN.md`) |
| `.FrontendLaunchActivity` (exported, no intent filter) | ES-DE / Daijisho launch by component name | Keep | **Remove** |
| `.library.UpdateFileProvider` (`${applicationId}.updates`, `@xml/update_paths`) | Shares the updater's cached APK | Keep (dropped along with the updater in Play/F-Droid flavors) | **Remove** |

### 1.3 Source package inventory (`app/src/main/java/com/dualdex/`)

Counts are `*.kt` files. "Android" means the package imports `android.*`,
`androidx.*`, or `com.google.android.*`. "JNI" means it declares `external fun`
or calls `System.loadLibrary`.

| Package | Files | Android | JNI | Target module |
|---|---:|---:|---:|---|
| `com.dualdex` (root: `MainActivity`, `FrontendLaunchActivity`, `DualDexApp`, `BuildInfo*`, `DiagnosticsFormatter`, `DisplaySelectionPolicy`, `L2TriggerPressTracker`) | 8 | 3 | 0 | `:app-emulator`. Pure formatters/policies (`BuildInfoFormatter`, `DiagnosticsFormatter`, `DisplaySelectionPolicy`) go to `:core-domain` / `:core-ui`. |
| `battle` | 11 | 2 (`BattleInputAdapter`, `HnsFieldDiagnostics`) | 0 | Pure models → `:core-domain`. Android adapters → `:app-emulator`. |
| `calculator` (+ `census`) | 41 | 1 (`DamageCalculator`) | 1 (`DamageCalculator`) | Request/response models → `:core-domain`. `DamageCalculator` + bundles → `:core-calc`. |
| `cheats` | 3 | 1 | 0 | `:app-emulator` |
| `companion` | 4 | 2 (`CompanionPresentation`, `CompanionViewModel`) | 0 | `CompanionViewModel` → `:core-ui`. `CompanionPresentation` (second-display binding to `MainActivity`) → `:app-emulator`. |
| `companion/ui` (`DualDexTheme`, `DualDexComponents`, screens) | 31 | 25 | 0 | `:core-ui`, except emulator-only screens (save states, cheats, RA) → `:app-emulator` |
| `coverage` | 1 | 0 | 0 | `:core-domain` |
| `emulator` (+ `storage`) | 31 | 16 | 1 (`LibretroHost`) | `:app-emulator` |
| `guide` | 3 | 0 | 0 | `:core-domain` |
| `library` (`AppUpdater`, `UpdateFileProvider`, `PatchFlow`, `LibraryStore`, `CoverArt`) | 13 | 4 | 0 | `:app-emulator` (the updater is sideload-only) |
| `nuzlocke` | 4 | 0 | 0 | `:core-domain` |
| `pokemon` (+ `hns`, `rowe`, `unbound`) | 57 | 2 (`RomRegionMapExtractor`, `RomIconDecoder`) | 1 (`PokemonBridge`) | Pure models/decoders → `:core-domain`. `PokemonBridge` (live memory JNI) and the ROM extractors → `:app-emulator`. |
| `retroachievements` | 5 | 2 | 0 | `:app-emulator` |
| `romhack` (`ProfileLoader`, profiles) | 6 | 1 (`ProfileLoader`) | 0 | Profile models → `:core-domain`. The asset-backed loader → `:app-emulator`. |
| `settings` | 5 | 2 (`SettingsManager`, `StorageSchemaMigration`) | 0 | `AboutSectionSummary` → `:core-ui`. Android persistence → each app module. |

`SystemId` and `SystemDescriptor` landed in `:app` after this baseline and are now
in `:core-domain`.

---

## 2. Target module graph

```text
:core-domain  (org.jetbrains.kotlin.jvm, no Android/JNI)
   ▲      ▲
   │      └──────────────┐
:core-calc (com.android.library)   :core-ui (com.android.library)
   ▲   ▲                    ▲   ▲
   │   └───────┐  ┌─────────┘   │
   │        :app-champions      │
   └──────── :app-emulator ─────┘
```

| Module | Plugin | Contents | Must not contain |
|---|---|---|---|
| `:core-domain` | `org.jetbrains.kotlin.jvm` | `SystemId`, `SystemDescriptor`, party/battle/game-data models, profile/ruleset models, calculator request/response contracts, 6-state provenance, nuzlocke, guide, coverage, census | Any `android.*` import, JNI, assets. CI checks it compiles as plain JVM. |
| `:core-calc` (roadmap `D-1`) | `com.android.library` + CMake | `DamageCalculator`, a calc-only native lib (`js_calc_engine.c` + QuickJS-NG, MIT), `calc_bundle.js` / `unbound_calc_bundle.js` / `expansion_tierb_calc_bundle.js`, future `gen12`/`champions` bundles | mGBA, libretro host, `pokemon_reader`, rcheevos |
| `:core-ui` | `com.android.library` | `DualDexTheme`, `DualDexComponents`, adaptive layout policy, `CompanionViewModel`, shared companion screens (party, calc, map, docs, settings/about with `THIRD_PARTY_NOTICES.md` viewer) | Emulator-only screens, any `jniLibs` |
| `:app-emulator` | `com.android.application` | Current `:app` minus moved code: `MainActivity`, `FrontendLaunchActivity`, `emulator/*`, `LibretroHost`, `PokemonBridge`, `cheats`, `retroachievements`, `library/AppUpdater` + `UpdateFileProvider`, `jniLibs/libmgba_libretro.so` (MPL-2.0), the emulator native lib (reader + libretro host + rcheevos) | Nothing new. Future GPLv3 `melonDS DS` core goes here only (`D-2`). |
| `:app-champions` | `com.android.application` | Standalone companion Activity, Champions team builder / Pokepaste import, manual/import sessions, clean-room static features | **Zero** emulator `.so` cores, **zero** `REQUEST_INSTALL_PACKAGES`, **zero** runtime `.so`/JS downloads (JSON data packs only, signed and hashed, roadmap §2.4), no `INTERNET` in `CH0`/`CH1` |

### 2.1 Distribution and licensing per target

| Concern | `:app-emulator` | `:app-champions` |
|---|---|---|
| Channel | GitHub Releases sideload (self-updater). Optional Play or F-Droid flavor (`productFlavors { sideload; store }`) whose `store` manifest uses `tools:node="remove"` on `REQUEST_INSTALL_PACKAGES` and `UpdateFileProvider`, and whose source set leaves out `AppUpdater` | Google Play |
| Combined license | MIT first-party + MPL-2.0 mGBA today. **GPLv3** for the combined APK once `melonDS DS` is embedded (`D-2`), with first-party files still MIT | MIT first-party + MIT QuickJS-NG / `@smogon/calc` + Apache-2.0 AndroidX |
| Source obligations | MPL-2.0 §3.2 link to mGBA `e31759b` (THIRD_PARTY_NOTICES §1.1). GPLv3 corresponding source for melonDS DS **and** the combined work's build scripts once it lands. | MIT/Apache notices only |
| Notices asset | Full `THIRD_PARTY_NOTICES.md` | A generated subset without the mGBA, rcheevos, and libretro sections. Its own parity test keeps it in sync with the root file. |
| Play Data Safety | n/a (sideload). The `store` flavor declares RA network + account token. | "No data collected/shared" in `CH0`/`CH1`. Revisit before adding `INTERNET` or OCR. |
| R8 | Keep rules for `LibretroHost`, `PokemonBridge`, `ParsedPokemon`, `PlayerLocation` (`consumer-rules.pro` in the owning module) | Keep rules for `DamageCalculator` only (from `:core-calc` consumer rules) |

### 2.2 Clean-room guardrail

Every parser that lands in `:core-domain` (for `.pk4`–`.pk9`, GARC/RomFS, Gen 4–9
decryptors) must be clean-room per roadmap §2.3. No GPLv3 PKHeX/pk3DS code may
enter any module, because MIT `:core-domain` is shared with the Play target.

---

## 3. Migration sequence

Each step is its own commit (or PR) and must pass its gate before the next one
starts. The repo-wide gate for the final candidate is a single `./ci.sh all`
(AGENTS.md §2a). The `ci.sh` targets need small updates as paths move. Make
those updates in the same commit as the move, never afterwards.

| # | Step | Verification gate |
|---|---|---|
| 0 | **Prep (this PR).** `THIRD_PARTY_NOTICES.md` + asset mirror + `ThirdPartyNoticeIntegrityTest`. | `./ci.sh test` |
| 1 | **Deferred** (§0). **Rename `:app` → `:app-emulator`** (`git mv app app-emulator`, `include(":app-emulator")`). No code changes. Update `ci.sh`, `tools/ci/*.py`, and test path lookups (`app/src/main/...` → `app-emulator/src/main/...`, including `ThirdPartyNoticeIntegrityTest` constants). `applicationId` stays `com.dualdex`. | `./ci.sh all`. `check_native_core_packaging.py --apk` and `check_apk_assets_audit.py` give byte-identical results to before. The APK `lib/` and `assets/` entry lists match the pre-rename APK. |
| 2 | **Landed.** **Create empty `:core-domain`** (`kotlin.jvm`, JVM 17) and add it as a dependency of `:app-emulator`. Add a CI grep check: no `import android` under `core-domain/`. | `./ci.sh test` |
| 3 | **Partly landed** (§0). **Move pure packages into `:core-domain`**, keeping package names (`com.dualdex.nuzlocke`, `guide`, `coverage`, `calculator/census`, `pokemon/hns`, `pokemon/rowe`, `pokemon/unbound`, pure `battle`/`calculator`/`romhack` models). Move their tests too. Do it one package per commit; anything that needs Android stays behind. | `./ci.sh test` per commit. The JUnit test count across modules equals the pre-move count, with no tests dropped. |
| 4 | **Partly landed**: the library exists, `DamageCalculator` has not moved (§0). **Create `:core-calc`**: split `CMakeLists.txt` into `libdualdex_calc.so` (QuickJS-NG + `js_calc_engine.c`) and the emulator-side `libdualdex_native.so`. Move `DamageCalculator` and the calc bundles. Update `proguard-rules.pro` → `consumer-rules.pro` and `check_proguard_jni_rules.py`. | `./ci.sh test` (calculator goldens unchanged, `docs/QUICKJS_CALCULATOR_TESTS.md`). `./ci.sh build`. The APK still passes the asset audit, with no duplicate assets across modules. |
| 5 | **Create `:core-ui`**: move `DualDexTheme`, `DualDexComponents`, `CompanionViewModel`, shared screens, and `AboutSectionSummary`. Add the in-app notices viewer that reads `THIRD_PARTY_NOTICES.md` from assets. | `./ci.sh coverage-test`, `./ci.sh test`, and a manual Thor dual-screen smoke |
| 6 | **Add `store` / `sideload` flavors to `:app-emulator`** (optional). The `store` flavor removes `REQUEST_INSTALL_PACKAGES`, `UpdateFileProvider`, and `AppUpdater`. | `./ci.sh all` (default variant stays sideload). Merged-manifest check: the `store` manifest has no `REQUEST_INSTALL_PACKAGES`. |
| 7 | **Landed** without `:core-ui`. **Add `:app-champions`** on `:core-domain` + `:core-calc` + `:core-ui`, with its own manifest (no permissions) and notices subset. | New `ci.sh` target (for example `champions-build`) and a fail-closed check: (a) no `lib/*/libmgba_libretro.so` or any `*_libretro.so` in the APK, (b) the merged manifest has no `REQUEST_INSTALL_PACKAGES`, `INTERNET`, or storage permission, (c) no `DexClassLoader`/`System.load(` with a non-constant path, (d) the notices subset passes its parity test. Plus `./ci.sh all`. |
| 8 | **Docs.** Update `ARCHITECTURE.md`, `CONTRIBUTING.md`, `AGENTS.md` §2 (target list), and `RELEASE_ENGINEERING.md` (per-target signing and channels). | Diff review |

**Rollback:** every step is a pure move or an addition. Reverting the step's
commit restores the previous green state. Don't combine moves with behavior
changes.

---

## 4. Open items for the executing PR

- Confirm the `:app-champions` `applicationId` (`com.dualdex.champions` today) and
  replace the placeholder launcher icon, with fan-tool IP review (roadmap §3.2).
- Decide whether the `store` flavor of `:app-emulator` ships at all, or whether
  Play gets only `:app-champions`.
- Decide whether `INTERNET` in `:app-champions` (`CH2+` data-pack updates) needs a
  Data Safety re-declaration.
- Choose the GPLv3 source-offer mechanism (release-attached source archive or
  tagged commit) before Milestone `DS` embeds `melonDS DS`.
