# DualDex Long-Term Platform & Pokémon Champions Roadmap (Final Revised Architecture)

*Baseline grounded in DualDex `origin/main @ 6713898` (cited host/JNI/manifest files unchanged from `dc686fb`), bundled `cores/mgba-src @ e31759b` (`libmgba_libretro.so`, MPL-2.0), `@smogon/calc@0.11.0` on QuickJS-NG, and the `ChampionsHelper` companion prototype (`78dff2d`). Synthesizes independent frontier architecture reviews by **Astra (`gpt-6.3-astra`)** and **Fable (`claude-fable-5-2`)** with Principal Architect codebase adjudications.*

> [!IMPORTANT]
> **GBA `0.9.0-beta.1` Release Boundary Preserved:** Per [FUTURE_PLATFORM_ROADMAP.md](../FUTURE_PLATFORM_ROADMAP.md#L3-L5), zero platform-expansion work interrupts the current GBA beta closure sequence (Heart & Soul 2.0.5, R.O.W.E., Pokémon Unbound, beta cut) or high-ROI GBA profile additions ([NEXT_ROM_HACKS_CANDIDATES.md](NEXT_ROM_HACKS_CANDIDATES.md): *Run & Bun*, *Inflamed Red*, *Inclement Emerald*, *FireRed: Rocket Edition*, *FireRed Omega*). Once post-beta expansion begins, this document explicitly supersedes [FUTURE_PLATFORM_ROADMAP.md](../FUTURE_PLATFORM_ROADMAP.md#L37)'s "Nintendo DS first" recommendation by inserting **Shared Foundations (`F0`)**, **Pokémon Champions**, and **GB/GBC** ahead of NDS.

---

## 1. Executive Summary & Revised Platform Matrix

DualDex's durable moat is **turning trustworthy game observations into version-accurate battle intelligence across two screens** — whether those observations originate from an embedded libretro core, a user-imported team sheet, manual competitive scouting, or a future read-only external provider.

### 1.1 Revised Platform Sequencing, Risk & Effort Matrix

*Effort bands reflect **1 experienced senior engineer-weeks** after **Shared Foundations (`F0`: 3–5 weeks)**, explicitly separated into **Prototype** (boots / proof-of-life), **MVP** (narrow usable vertical slice), and **Release-Quality** (full DualDex evidence bar: ROM-free fixtures, calc goldens, save/crash safety, hardware qualification).*

| Priority & Target | Architecture & Packaging | Technical Feasibility | Security, Licensing & Play Store Verdict | Effort: Prototype / MVP / Release-Quality | Go / No-Go Gate |
|---|---|---|---|---|---|
| **#0 — GBA `0.9.0-beta.1` + Next GBA Wave** | Existing MIT app + bundled `libmgba_libretro.so` (MPL-2.0) | **Proven** | **Low** on GitHub Releases (`REQUEST_INSTALL_PACKAGES` in [AndroidManifest.xml](../app/src/main/AndroidManifest.xml#L8) blocks Play Store as-is; add MPL-2.0 source/notice bundle) | Existing beta plan (+1–3w per decomp/CFRU GBA hack) | **ACTIVE — Must ship before `F0`** |
| **Foundations (`F0` + `S0` Focus Spike)** | System capabilities, memory safety, ruleset calc router, clean-room specs, standalone companion Activity | **Very High** | Eliminates critical OOB memory hazard & separates Play-safe companion packaging from sideloaded emulator APK | **1w** (`S0` Thor focus spike) + **3–5w** (`F0` core foundations) | **MANDATORY PREREQUISITE** before Milestones A–D |
| **#1A — Pokémon Champions** *(Official Android & Switch VGC platform)* | **Play-safe standalone target (`:app-champions`)** sharing domain/calc/UI modules; manual/import-first + Showdown `champions` mod calc bundle | **Very High** *(zero native/ROM risk; parallelizable with GB/GBC)* | **Low (Tier `CH0`/`CH1`)** if shipped as separate Play-clean target with zero runtime permissions, fan-tool IP hygiene, & non-tournament positioning. *(Phase `CH3` `MediaProjection` deferred to optional research)* | **1–2w** / **4–6w** (`CH0`/`CH1`) / **8–12w** (+ ~1w/quarter regulation pack upkeep) | **STRONG GO** *(Dual-display coexistence gated on `S0`; single-screen phone works unconditionally)* |
| **#1B — GB / GBC** *(Gen 1–2 + Polished Crystal, Prism, Crystal Clear)* | **Embedded — reuse bundled `libmgba_libretro.so`** (`M_CORE_GB` already compiled into shipped ARM64/x86_64 `.so`) | **Very High** | **Low** (MPL-2.0 already shipped; zero new native binary). Requires fixing 5 GBA-hardcoded host hazards & `@smogon/calc` Gen 1–2 `+63` Stat Exp bug | **1–2w** / **3–5w** (party + RTC) / **6–9w** (vanilla Gen 1+2 live battle) + **2–5w/hack** | **GO** *(Immediately after `F0` native memory & RTC fixes)* |
| **#2 — Nintendo DS** *(Gen 4–5 + Platinum Kaizo, Renegade Platinum, SGSS, BB2/VW2 Redux)* | **Embedded `melonDS DS` (`libmelondsds_libretro.so`)** with dual-surface UV crop + configurable Top Sidecar HUD | **High** | **Medium–High — GPLv3 approved (`D-2`).** Reject Play-banned downloaded `.so` plugins; distribute integrated `:app-emulator` APK under **GPLv3** (keeping first-party DualDex source MIT) after quick external standalone melonDS IPC sanity check | **2–3w** / **6–9w** (Platinum boot + UX + party) / **14–20w** (Gen 4 full) + **5–9w** (Gen 5) | **CONDITIONAL GO** *(Gated on `DS0`: Thor ARM64 JIT + Platinum Kaizo save soak)* |
| **#3 — Nintendo Switch** *(Gen 8–9: SwSh, BDSP, SV; Tera Raids & Legends separate)* | **HARD NO-GO Embedded.** Ship **Level 1 Non-Invasive Companion** (Pokepaste, clean-room `.pk8`/`.pk9` SAF, Gen 8–9 calc); demote `sys-botbase` / GDB / UVC | **High (Level 1)** / **No-Go (Embedded)** | **Low (Level 1)**. **High risk on `sys-botbase`** (write/input-injection server, CFW ban exposure, no Switch 2 path) & **Existential on embedded** (driver/RAM mismatch, keys, §1201/store risk) | **1–2w** / **4–6w** (SwSh/SV Level 1 MVP) / **4–8w** (full Level 1, +3–5w Tera Raid sim; Legends separate) | **GO for Level 1** *(Decoupled from 3DS!)* / **RESEARCH-ONLY** for Botbase/UVC |
| **#4 — Nintendo 3DS** *(Gen 6–7 + Photonic Sun, Eternal X, Rising Ruby)* | **Level 1 Clean-Room Static Companion first**; demote live **Azahar UDP RPC (`45987`)** to security-gated research *(Do NOT embed `azahar_libretro`)* | **High (Level 1)** / **Uncertain (Live RPC)** | **Critical security blocker on current Azahar RPC:** upstream binds `0.0.0.0` (LAN-wide), unauthenticated, with guest RAM write commands! Embedded `azahar_libretro` is GPLv3+ & broken (#2667) | **1–2w** (`D0` spike) / **3–6w** (Level 1 static + Gen 6–7 calc) / **8–16w+** (Live, *if* gated API lands) | **GO for Level 1** / **HOLD Live RPC** until localhost-only read-only provider exists |

### 1.2 Capability & Integration Level Model

Extend [FUTURE_PLATFORM_ROADMAP.md](../FUTURE_PLATFORM_ROADMAP.md#L45-L55) Levels 0–4 so non-emulator products (Champions, Switch Level 1, 3DS Level 1) are first-class citizens without fake ROM metadata:

| Capability Tier | Session Owner | Data Source & Trust Model | Target Platforms |
|---|---|---|---|
| **Level 0 — Emulator Execution** | DualDex (`LibretroHost`) | Validated saves, states, controls, audio/video; live RAM readers disabled (`fail-closed`) | Unverified GB/GBC/GBA/NDS ROMs |
| **Level 1 / `CH0` — Static & Prep Companion** | External console/app or offline | Versioned `GameDataPack`, Team Builder, Coverage/Speed analytics, Pokepaste/SAF `.pk*` import, manual calculator | **Champions `CH0`**, **Switch Level 1**, **3DS Level 1**, unrecognized hacks |
| **`CH1` — Interactive Competitive Console** | External app (`Champions`) | 4-of-6 Team Preview, `<25 ms` 2v2 Doubles matrix, explicit **6-state provenance** (`Confirmed` → `Estimated` / `Unknown`) | **Pokémon Champions MVP** |
| **Level 2 — Verified Live Party** | DualDex or restricted provider | Exact content/build hash verified; live player party, stats, moves, items, HP/status | GBA, **GB/GBC (`A1`)**, **NDS (`DS2`)** |
| **Level 3 — Verified Live Battle** | DualDex or restricted provider | Active battlers, stages, field weather/terrain/screens, auto-populated exact damage calculator | GBA, **GB/GBC (`A2`)**, **NDS (`DS2`/`DS3`)** *(3DS conditional on safe provider)* |

---

## 2. Shared Cross-Platform Foundations (`S0` + `F0`: Build Before Platform Divergence)

Avoid a months-long speculative framework rewrite: extract only the concrete seams required by **GB/GBC (embedded RAM)** and **Pokémon Champions (standalone non-ROM companion)**.

```mermaid
flowchart TD
    UI["Adaptive Companion UI (Presentation OR Standalone Activity)"]
    VM["Battle & Team Domain (CompanionViewModel)"]
    SNAP["VersionedBattleSnapshot + Per-Field Provenance"]
    CALC["Multi-Ruleset QuickJS Engine (Gen12 / Gen3-H&S / Gen4-9 / Champions)"]
    PACK["Deterministic GameDataPack + Provenance Manifest"]

    EMB["Embedded Libretro Reader (SystemMemoryMap + MemoryCapabilities)"]
    MAN["Manual / Import Session (SP Team Sheet, Pokepaste, Clean-Room .pk*)"]
    EXT["Restricted External Provider (Research Only: Localhost Read-Only)"]

    UI --> VM
    VM --> SNAP
    SNAP --> CALC
    PACK --> CALC
    EMB --> SNAP
    MAN --> SNAP
    EXT -. "Gated on Security Boundary" .-> SNAP
```

### 2.1 Native Memory Safety & Multi-System `LibretroHost` (`F1`)

1. **ELIMINATE CRITICAL OOB HAZARD in `libretro_host_get_ewram()` ([libretro_host.c](../native/src/libretro_host.c#L631-L649)):**
   - *Bug:* Lines `643–645` unconditionally force any `RETRO_MEMORY_SYSTEM_RAM` size `< 0x40000` up to `256 KiB` (`0x40000`) to work around mGBA's GBA-mode size reporting bug. For a 32 KiB GB game (`0x8000`), this hands an **8× out-of-bounds readable range** to **12 JNI call sites** ([dualdex_jni.c](../app/src/main/cpp/dualdex_jni.c#L562) at `:562, 615, 857, 914, 979, 1015, 1042, 1069, 1196, 1382, 1404, 2027`).
   - *Fix:* Gate the `0x40000` override strictly on `g_active_system == SYSTEM_GBA && core == CORE_MGBA`, introduce `MemoryCapabilities` per `SystemId`, and route all JNI reader entrypoints through a system-dispatched reader table that refuses GBA reads when `g_active_system != SYSTEM_GBA`.
2. **Fix Descriptor Offset Math in [gba_memory_map.c](../native/src/gba_memory_map.c#L74-L84):**
   - *Bug:* Line `75` uses `delta > region->length` instead of `delta >= region->length`, and lines `78–80` compute `region_offset = delta + region->offset` and compare `region_offset > region->length` (`offset` is an offset into the *backing host buffer* `region->base`, whereas `region->length` is the *guest window length*). Because mGBA's GB WRAM Bank 1 descriptor (`0xD000`) sets `offset = 0x1000, len = 0x1000`, `region_offset >= 0x1000` rejects every read!
   - *Fix:* Validate guest range first (`delta < region->length && length <= region->length - delta`), check overflow on `region->offset + delta`, and index `region->base + region->offset + delta`. Rename to `system_memory_map.*`, check `system_memory_map_add()` return values in [libretro_host.c](../native/src/libretro_host.c#L97-L106) (fail closed if capacity exceeded), and tag regions with address-space semantics (fixed vs. physical bank vs. CPU-switched window).
3. **`SystemDescriptor`, Core Options, Pre-Run RTC & `.gba` De-Hardcoding:**
   - Define `SystemId` (`GBA`, `GB`, `GBC`, `NDS`) carrying valid extensions, `av_info` aspect ratio (replacing hardcoded `gbaAspect = 1.5f` in [EmulatorSurfaceView.kt](../app/src/main/java/com/dualdex/emulator/EmulatorSurfaceView.kt#L418-L424) and `:468–479`), RetroAchievements `rcheevos` console ID + hardcore policy, and save/rewind budgets.
   - Implement `RETRO_ENVIRONMENT_GET_VARIABLE` / `SET_VARIABLES` / `SET_CORE_OPTIONS_V2` (currently stubbed `false` at [libretro_host.c](../native/src/libretro_host.c#L227-L230)) plus `GET_SYSTEM_DIRECTORY` / `GET_SAVE_DIRECTORY`.
   - De-hardcode `.gba` across [RomSessionManager.kt](../app/src/main/java/com/dualdex/emulator/RomSessionManager.kt#L283) (`:283, 466–481, 558`), [RomScanCache.kt](../app/src/main/java/com/dualdex/library/RomScanCache.kt#L103), [PatchFlow.kt](../app/src/main/java/com/dualdex/library/PatchFlow.kt#L114-L230), [FrontendLaunch.kt](../app/src/main/java/com/dualdex/library/FrontendLaunch.kt#L49), and [LibraryOnboardingModel.kt](../app/src/main/java/com/dualdex/library/LibraryOnboardingModel.kt#L27) **without** altering existing GBA `.sav` paths or save transactions.
   - Fix frame metadata/buffer mismatch across [libretro_host.c](../native/src/libretro_host.c#L54-L56) (`:242–267`) and [EmulatorSurfaceView.kt](../app/src/main/java/com/dualdex/emulator/EmulatorSurfaceView.kt#L259): currently `core_video_refresh_cb` clamps copied bytes to `512×512×4` while exporting unclamped `width`/`height`/`pitch`, risking buffer over-reads on oversized frames. Reject frames exceeding capacity (or reallocate both native & direct `ByteBuffer` atomically).

### 2.2 Source-Agnostic Observation & Provenance Contract (`F2`)

Decouple `CompanionViewModel` from `LibretroHost` via `GameStateProvider` emitting `VersionedBattleSnapshot`:
- Every snapshot carries `(sessionId, sourceKind, sequenceOrFrame, timestampMs, rulesetId, packVersion)` and invalidates immediately on ROM reset, title transition, battle exit, or provider disconnect.
- Every combatant field carries explicit **6-state provenance**: `CONFIRMED`, `IMPORTED`, `INFERRED`, `ESTIMATED`, `UNKNOWN`, or `UNSUPPORTED`. Embedded verified RAM emits `CONFIRMED` (or `UNKNOWN` on hidden fields); CTS Champions/Switch sessions preserve uncertainty through calculation output.

### 2.3 Clean-Room Binary Parsers (`F3` — Mandatory License Guardrail)

> [!WARNING]
> **Prohibition on Copying GPLv3 PKHeX / pk3DS Code:** `PKHeX` (`PokeCrypto.cs`, `.pk*` structs) and `pk3DS` (GARC/RomFS extractors) are **GPLv3**. Porting or translating their code into DualDex's MIT repository violates MIT licensing. All Gen 4–9 Pokémon binary parsers (`.pk4`–`.pk9`, party/box decryptors) and static ROM data extractors **must** be implemented clean-room from public format specifications (Bulbapedia data-structure specs, `pret` MIT/BSD disassemblies) and verified against synthetic ROM-free fixtures.

### 2.4 Multi-Ruleset `CalculatorEngine` & Deterministic Data-Pack Pipeline (`F4`)

Stop expanding [tools/calc-bundler/entry.js](../tools/calc-bundler/entry.js) (which couples generic calc calls with Gen 3 / H&S custom logic). Keep the existing Gen 3 / H&S bundle untouched (preserving all goldens in `native/tests/test_js_calc.c`) and route by `rulesetId` to dedicated QuickJS bundles:
1. **`gen12_calc_bundle.js`:** Fixes `@smogon/calc@0.11.0`'s broken Gen 1–2 Stat Exp math (detailed in §3.1).
2. **`champions_calc_bundle.js`:** Generated from a pinned Pokémon Showdown `data/mods/champions` commit (detailed in §3.2).
3. **Deterministic `GameDataPack` Contract:** Every generated pack (`app/src/main/assets/packs/<ruleset>/<version>.json`) records `(schemaVersion, generatorVersion, upstreamCommit, contentSha256, licenseManifest, validFrom, validUntil)`. Enforce byte-for-byte reproducibility in `./ci.sh test`. Optional remote updates may fetch signed/hashed **JSON data packs only** — never executable JS or `.so` binaries.

### 2.5 Distribution & Licensing Architecture (`F5`)

DualDex's current manifest declares `REQUEST_INSTALL_PACKAGES` ([AndroidManifest.xml](../app/src/main/AndroidManifest.xml#L8)) for its GitHub Releases self-updater, which Google Play restricts, alongside `INTERNET` (`:5`) and legacy storage (`:6`). Meanwhile, Google Play's Device & Network Abuse policy strictly prohibits downloading executable native `.so` cores at runtime.

- **Approved Monorepo Multi-Target Structure (`D-1`, `D-2`):**
  1. **`:app-emulator` (GitHub Releases Sideload APK; optional Play flavor without `REQUEST_INSTALL_PACKAGES`):** Ships MPL-2.0 `libmgba_libretro.so` (add reproducible MPL-2.0 source/notice compliance doc). When `melonDS DS` (`GPLv3+`) is embedded in Milestone `DS`, distribute the combined `:app-emulator` APK under **GPLv3** while keeping all first-party DualDex source files **MIT-licensed**.
  2. **`:app-champions` (Play-Store-Ready Standalone App Target):** Built from shared `:core-domain`, `:core-calc`, and `:core-ui` Gradle modules. Zero emulator `.so` binaries, zero `REQUEST_INSTALL_PACKAGES`, zero runtime permissions in Tier `CH0`/`CH1`, and clean fan-tool IP boundaries.

### 2.6 Standalone Multi-Display Companion & Global Input-Focus Spike (`S0` / `F6` — 1-Week Hardware Gate)

Shared by **Pokémon Champions, 3DS, and Switch**: [MainActivity.kt](../app/src/main/java/com/dualdex/MainActivity.kt#L1054-L1092) binds `CompanionPresentation` to `MainActivity`'s own `Context`, and [MainActivity.kt](../app/src/main/java/com/dualdex/MainActivity.kt#L1130-L1143) tears down rendering/audio on `onPause()`. While DualDex already has reusable `DisplayManager` discovery ([MainActivity.kt](../app/src/main/java/com/dualdex/MainActivity.kt#L854-L915)), launching a standalone `CompanionActivity` on Display 1 via `ActivityOptions.setLaunchDisplayId()` exposes Android's **single global window-focus hazard**:
- Tapping Display 1 transfers window focus away from the game on Display 0 (`taskAffinity` alone never assigns a display or preserves focus).
- Unity games (Champions) and external emulators (Azahar) may pause rendering/audio on focus loss, physical gamepad controls route to whichever window holds focus, and soft-keyboard (`IME`) popups can disrupt Display 0.
- **`S0` Mandatory 9-Point AYN Thor Qualification Matrix:** Test (1) Game launched first → Companion on Display 1, (2) Companion first → Game on Display 0, (3) Touch Display 1 without pausing Display 0, (4) Touch return to Display 0, (5) Physical controller sticks/buttons stay routed to Display 0 (or non-focusable/focus-handoff window flags), (6) Soft keyboard (`IME`) entry on Display 1, (7) Clamshell sleep/wake & display hotplug, (8) Background memory pressure recreation, and (9) 30-min concurrent thermal/frame-pacing soak. *Single-screen slab phones, tablets, and foldables (including Galaxy Z Fold 8) are governed by the companion adaptive architecture in [SINGLE_SCREEN_ADAPTIVE_PLAN.md](SINGLE_SCREEN_ADAPTIVE_PLAN.md) (`SD-1`..`SD-4`), remaining unconditionally supported regardless of Thor focus behavior.*

---

## 3. Platform-by-Platform Revised Architecture & Phased Plans

### 3.1 Game Boy / Game Boy Color (Gen 1–2 + Polished Crystal, Prism, Crystal Clear)

- **Core Verification:** `cores/mgba-src @ e31759b` (`src/platform/libretro/libretro.c:1335–1338`) compiles `M_CORE_GB` (`gba|gb|gbc|sgb`, built-in HLE BIOS) directly into the shipped ARM64 and x86_64 `libmgba_libretro.so`.
- **Five Mandatory Host & Memory Fixes Before Booting Any GB/GBC ROM:**
  1. **Remove 256 KiB EWRAM Clamp (`libretro_host.c:640–645`):** Prevent 8× OOB reads on 32 KiB GB WRAM (§2.1).
  2. **Fix Descriptor Offset Validation (`gba_memory_map.c:75–80`):** Unblock `0xD000` reads (§2.1).
  3. **Respect Physical vs. Switched CGB WRAM Banking:** In mGBA (`libretro.c:1855–1866, 1911–1921`), `0xD000` **always maps physical WRAM Bank 1** — *not* the bank currently selected in `SVBK` (`0xFF70`) — while CGB Banks 2–7 map linearly at `0x10000–0x15FFF` only when hardware model ≥ CGB. Readers must explicitly address Bank 0 (`0xC000`), physical Bank 1 (`0xD000`), linear CGB Banks 2–7 (`0x10000+`), and SRAM/RTC separately.
  4. **Suppress Auto-SGB `256×224` Borders:** With `GET_VARIABLE` returning `false`, mGBA auto-detects Pokémon Red/Blue as Super Game Boy (`gb.c:941–942`) with SGB borders on (`video.c:309`), emitting `256×224` frames instead of `160×144` (`10:9`). Serve `mgba_gb_model` per system (`DMG`/`CGB`) and `mgba_sgb_borders = OFF`.
  5. **Pre-`retro_run` MBC3 RTC & Save-Size Contract:** mGBA stores 48B of RTC state immediately after SRAM (`libretro.c:2257–2263`, accepting 44B/48B footers in `mbc.c:638–681`) and parses it during `_doDeferredSetup` (`libretro.c:1260–1279`) on the **first `retro_run`**. Fix [libretro_host.c](../native/src/libretro_host.c#L780-L805)'s exact-size check (`file_size != ram_size`) to classify pure SRAM (`32 KiB`), SRAM+44B, and SRAM+48B *before* the first `retro_run`, persist `RETRO_MEMORY_RTC` atomically on flush, preserve untouched user backups on unrecognized sizes, and test wall-clock elapsed time across cold boots vs. save states.
- **Critical Gen 1–2 Calculator Fix (`@smogon/calc@0.11.0` Hardcoded `+63` & `clone()` Trap):**
  - *Root Cause Verified in Source:* `@smogon/calc@0.11.0`'s `Stats.calcStatRBYFromDV` (`@smogon/calc/dist/stats.js:130–137`) **completely ignores `evs`** and hardcodes `+ 63` (max 65,535 Stat Exp). Worse, pre-injecting `pokemon.rawStats`/`stats` before calling `calculate()` fails because `calculate()` (`@smogon/calc/dist/calc.js:23`) calls `attacker.clone()` (`@smogon/calc/dist/pokemon.js:179–199`), which reconstructs `new Pokemon(...)` and overwrites `rawStats` and `stats` back to `+63`! (e.g., L50 Base-100 Atk, 15 DV, 0 Stat Exp yields **120 Atk** in cartridge math vs. **151 Atk** in stock `@smogon/calc`).
  - *Adjudicated Architecture (`gen12_calc_bundle.js`):* Override `Pokemon` stat computation/cloning in the wrapper entrypoint so every Pokémon carries:
    1. **Exact RBY/GSC `rawStats`** computed from 16-bit cartridge `StatExp` (0 for wild/untrained trainers):
       $$E = \left\lfloor \frac{\min(255, \lceil \sqrt{\text{StatExp}} \rceil)}{4} \right\rfloor, \quad \text{HP} = \left\lfloor \frac{(2(B + \text{DV}) + E)L}{100} \right\rfloor + L + 10, \quad \text{Other} = \left\lfloor \frac{(2(B + \text{DV}) + E)L}{100} \right\rfloor + 5$$
       preserving `rawStats` across `clone()` so critical hits (`ignoreMods` at `@smogon/calc/dist/mechanics/gen12.js:128–138`) use true unboosted/un-badged stats.
    2. **Live Battle Modified Stats (Gen 1 Badge Boosts & Stage Glitch):** In active battles, inject live battle-struct stats separately from party structs so Gen 1's `1.125×` badge boosts, burn/paralysis drops, derived HP DV, Gen 1 unified Special vs. Gen 2 split Special base stats (sharing 1 Special DV & Stat Exp), and Gen 2 type-precedence/items/Hidden Power match hardware bit-for-bit.
- **Phased Plan (`6–9w` Vanilla Release-Quality; `+2–5w` per Major Hack):**
  - **Phase A1 (3–5w):** `SystemId::GB`/`GBC`, core options, pre-run RTC persistence + battery interoperability tests, `gb_gen1_reader.c` (Red/Blue → Yellow; 256-entry internal-to-national map) and `gbc_gen2_reader.c` (Crystal → Gold/Silver) for Level 2 party reading.
  - **Phase A2 (3–4w):** Live Gen 1–2 battle-struct readers + `gen12_calc_bundle.js` with `test_js_calc.c` Stat Exp / badge-boost / crit goldens.
  - **Phase A3 (2–5w per hack, exact SHA-256 gated):** **Polished Crystal** (public source `Rangi42/polishedcrystal`; relocated WRAM symbols + modern Phys/Spec/Fairy/Abilities/Natures/0–255 EV ruleset bundle) → **Crystal Clear** (vanilla Gen 2 mechanics, custom WRAM hooks) → **Prism** (custom Gas/Sound types & mechanics pack).

---

### 3.2 Pokémon Champions & `ChampionsHelper` Integration

- **Verified Competitive Baseline (Dec 2026):**
  - Official Play! Pokémon VGC platform (launched **Apr 8, 2026** on Switch/Switch 2; **Jun 17, 2026** on Android/iOS). Level 50 Singles & Doubles; **Mega Evolution only** (1 per battle) through **Regulation Set M-D** (live **Dec 2, 2026 – Mar 2, 2027**, adding Heatran; keep Omni Ring future mechanics data-driven rather than hardcoding Tera assumptions).
  - **Stat Points (SP) Canonical Math:** IVs are removed (fixed 31-IV equivalent). Players allocate **66 SP total, max 32 SP per stat**:
    $$\text{HP}_{50} = B + \text{SP} + 75, \qquad \text{Other}_{50} = \left\lfloor (B + \text{SP} + 20) \times \text{Nature} \right\rfloor$$
    At an EV-expecting adapter boundary, $\text{EV}(s) = 0 \text{ if } s=0 \text{ else } 8s - 4$ is bit-exact at Level 50 (`1 SP = 4 EV`, `32 SP = 252 EV`). **Keep SP canonical in all domain models and never run a 510-EV sum check:** `32 / 32 / 2 = 66 SP` is legal in Champions but maps to `252 / 252 / 12 = 516 EV` (*mandatory regression fixture*).
- **Why Stock `@smogon/calc@0.11.0` Is Insufficient (`champions_calc_bundle.js`):**
  - `@smogon/calc@0.11.0` has **no Champions mode** and lacks new Champions/Z-A Megas (e.g., **Mega Tatsugiri**) and abilities (**Mega Sol, Piercing Drill, Dragonize, Spicy Spray**). Upstream Pokémon Showdown's `data/mods/champions` overrides **261 moves (23 base-power changes), 258 items, 13 abilities, and 3 status conditions**.
  - *Solution:* Check upstream `@smogon/calc` for native Champions support first; build `tools/champions-data/generate_champions_pack.js` pinned to an exact Showdown commit to emit both `champions_reg_m_d_pack.json` and move/item/ability/species overrides for `champions_calc_bundle.js`, **golden-tested directly against Showdown's `champions` simulator** across Doubles spread (`0.75×`), Mega toggles, Screens/Tailwind/Weather/Terrain/Ruin, Protect, and multi-hit moves.
  - *Recurring Regulation Operations:* Four regulations in 8 months (`M-A` → `M-D`) means budgeting a **~1-week data-pack update every 2–3 months**. Ship data-only regulation packs with historical regulation retention (so saved Reg M-B/M-C teams remain valid) and an automatic UI staleness banner after a regulation's scheduled end date.
- **6-State Uncertainty UX & Meta Data Separation (`ChampionsCalcBoundary`):**
  - Separate authoritative mechanics/legality packs from optional third-party usage data (`championsbattledata.com`, which permits app attribution but restricts permanent database mirroring/redistribution). Ship first-party offline manual archetypes (`0 SP / 32 SP / 32 SP+ / Scarf / Bulky`) for `CH0`/`CH1` MVP, then dated, attributed, expiring offline snapshots in `CH2` once written terms are confirmed (`D-5`); never call third-party APIs on the live battle hot path, and remain 100% functional when usage data is absent.
  - Every opponent value displays its 6-state provenance (`Confirmed`, `Imported`, `Inferred`, `Estimated`, `Unknown`, `Unsupported`), and calculated damage ranges inherit the weakest provenance of their inputs. Multi-hypothesis reverse HP% narrowing must retain all roll/crit/item-compatible spreads rather than promoting guesses to `Confirmed`.
- **Vetted `ChampionsHelper` (`78dff2d`) Porting & Exact Defect Remediation:**
  - *Confirm Reuse License First (`D-4`):* Add an MIT `LICENSE` to `ChampionsHelper` prior to porting logic.
  - *Port & Upgrade in Native Kotlin:*
    1. **Mega-on-Base Regulation Model (`ChampionsHelper` `m0-data-pipeline/ingest.js:56–98`):** Base species holding a legal Mega Stone unlocks an in-battle Mega toggle while surfacing Mega formes in Speed Tiers & Compare. Measured Reg M-B JSON total is **669,769 B (~654 KiB raw, 76,929 B / ~75 KiB gzipped)** — trivial for offline Android assets.
    2. **Team Prep Analytics (`ChampionsHelper` `m1-app/web/src/CoverageMatrix.jsx:17–65`, `TeamAnalysis.jsx:27–76`, `TeamBuilder.jsx:85–97`):** Port defensive weakness tallies (`≥3` shared), Species/Item Clause equivalence warnings, offensive coverage matrix, and gap-plug learnset recommender — upgrading gap-plug to account for dual-typing, STAB, Mega formes, and immunity abilities (Levitate, Flash Fire, Earth Eater, Well-Baked Body, Storm Drain).
    3. **Tie-Grouped Speed Ladder (`ChampionsHelper` `m1-app/web/src/SpeedTiers.jsx:54–67`) & Accessible Team-Sheet Styling:** Upgrade with exact stages `-6..+6`, Scarf `1.5×`, Tailwind `2×`, Paralysis `0.5×`, Weather/Terrain `2×`, **priority-bracket-aware Trick Room ordering** (not naive list reversal), inline active-team SP pins, WCAG-compliant non-color-only chips, and thumb-friendly Top-50 Meta Quick-Pick Grid.
  - *Exact `ChampionsHelper` Bugs Fixed/Discarded:*
    - **`ChampionsHelper` `m0-data-pipeline/ingest.js:31–54, 78, 86`:** Delete hardcoded `moves: ['protect']` probe and dead retry expression (`!speciesRejected && problems.length === 0` at `:53` is unreachable whenever `problems` is non-null, silently dropping legal non-Protect species and Megas). Validate species/forme/stone legality directly against Showdown's format ruleset.
    - **`ChampionsHelper` `m0-data-pipeline/ingest.js:100–107`:** Pre-evolution moves are already flattened in the mod, **but 39 battle/alternate formes have empty learnsets** (Aegislash-Blade, Palafin-Hero, Mimikyu-Busted, etc.) because `collectLearnset` lacks `changesFrom` / `baseSpecies` learnset inheritance fallback.
    - **`ChampionsHelper` `m1-app/web/src/TeamAnalysis.jsx:40–55`:** Counts `Status` moves toward super-effective offensive coverage (`CoverageMatrix.jsx:32, 48` already excluded them) — unify on damaging moves only.
    - **Copyright/Legacy Cleanup:** Strip exported Showdown `shortDesc`/`desc` strings (`ingest.js:139, 148, 156`), eliminate `play.pokemonshowdown.com` sprite hotlinks (`DamageCalc.jsx:29`), discard broken `DamageCalc.jsx:159` (`base_stats.hp` denominator, `damage[0]` multihit bug, no Doubles/Mega), and remove 508-EV / `0 IV` presets (`EVSpreadEditor.jsx:15`, `SpeedTiers.jsx:9–12`).
- **Policy Boundaries & Phased Delivery (`4–6w` `CH0`/`CH1` MVP; `8–12w` Full Release-Quality):**
  - **HARD NEVER (`CH4`):** Never read Champions RAM, hook Unity/IL2CPP, MITM TLS, inject inputs, or use `AccessibilityService`.
  - **Tournament Positioning Gate (`D-3`):** Frame explicitly for **Team Preparation, Ranked Practice, Matchup Study & Post-Match Analysis**; display clear notice that external assistance is prohibited during active sanctioned Play! Pokémon tournament matches unless event rules state otherwise.
  - **Measured Performance Targets:** Benchmark warm & cold QuickJS 2v2 matrix latency (`<25 ms` p95 target) and end-to-end user tap-to-answer matchup workflow (`<3 s` target) on AYN Thor during `CH1`/`CH2`.
  - **Phase `CH0`/`CH1` (4–6w MVP → 8–12w Full):** Standalone `:app-champions` app target (single-screen phone + Display 1 Thor layout post-`S0`), Reg M-D Showdown generator + simulator goldens, SP Team Builder + Pokepaste `SP:`/`EVs:` import/export, 4-of-6 Preview → 2v2 Battle Console with 6-state provenance.
  - **Phase `CH2` (Optional, +2–3w):** One-shot Android Photo Picker Team-Sheet / Rental Screenshot OCR (zero `MediaProjection` permission) plus attributed, expiring offline meta archetype snapshots (`D-5`).
  - **Phase `CH3` (Strictly Deferred Research, `D-6`):** Opt-in `MediaProjection` (`FOREGROUND_SERVICE_MEDIA_PROJECTION`) faces Android 14+ per-session consent prompts, default-display capture constraints on multi-display devices, and `FLAG_SECURE` black-frame risk. Defer until `CH0`–`CH2` succeed in production; if ever prototyped, prefer one-shot Team Preview capture over continuous capture.

---

### 3.3 Nintendo DS (Gen 4–5 + Platinum Kaizo & Drayano Hacks)

- **Stage 0 Gate (`DS0`, 1–2 Weeks — Must Pass Before Full NDS Build):**
  1. **GPLv3 & Architecture Decision (`D-2` Approved):** `melonDS DS` (`libmelondsds_libretro.so`) is **GPLv3+**. User-downloaded `.so` plugins are rejected (banned by Google Play and legally dubious under GPLv3 combined-work doctrine). Ship the integrated `:app-emulator` APK under **GPLv3** (keeping DualDex's first-party source MIT, with complete MPL/GPL source notices) — *after* a 2-day sanity check confirming whether standalone Android `melonDS` exposes any viable safe external companion IPC (currently none upstream).
  2. **ARM64 JIT & Platinum Kaizo Save-Integrity Gate:** Benchmark the exact Android ARM64 `libmelondsds_libretro.so` artifact on AYN Thor, qualify **Vanilla Platinum** saves first, and execute the [FUTURE_PLATFORM_ROADMAP.md](../FUTURE_PLATFORM_ROADMAP.md#L139-L143) **Platinum Kaizo save soak** (repeated battery saves, cold boots, save-state restores, suspend/resume, 2-hour play soak). Retain DeSmuME evaluation strictly as a fallback if melonDS DS fails save integrity.
- **Honest Framebuffer, Dual-Window Rendering & 512 MiB ROM Budget:**
  - *Framebuffer Sizing:* At 1× native software resolution (`libretro_host.c` has no `SET_HW_RENDER`), tightly stacked DS `256×384` (`393,216 B` XRGB8888) **already fits** inside existing `512×512×4` (`1,048,576 B`) native ([libretro_host.c:54–56](../native/src/libretro_host.c#L54-L56)) and Kotlin ([EmulatorSurfaceView.kt:259](../app/src/main/java/com/dualdex/emulator/EmulatorSurfaceView.kt#L259)) buffers! Instead of assuming 1× needs dynamic FB, fix the silent byte-clamping bug (`libretro_host.c:244–267`) and expose **named logical screen rectangles + touch transforms** from a core layout adapter so future `>1×` scaling or hybrid layouts reallocate safely.
  - *Dual-Surface Rendering Reality:* Display 0 (`MainActivity`) and Display 1 (`CompanionPresentation`) are distinct Android `Surface`s with independent panel vsyncs. Drive both from **one emulation owner** publishing versioned frames via either a shared EGL texture context or two `256×192` sub-uploads, mapping bottom-screen touch `(u, v)` to `RETRO_DEVICE_POINTER` (replacing joypad-only [libretro_host.c:424–441](../native/src/libretro_host.c#L424-L441)).
  - *End-to-End 512 MiB ROM & Rewind Budget:* Upstream `melondsds_libretro.info` sets `needs_fullpath=false`, so path loading is negotiated at runtime and does not prevent core-side RAM allocation. Stream SHA-256 hashing in [RomSessionManager.kt](../app/src/main/java/com/dualdex/emulator/RomSessionManager.kt#L471-L480) (never heap-read a 512 MiB B2W2 ROM into a `ByteArray`), use `mmap` or negotiated path loading in [libretro_host.c:542–562](../native/src/libretro_host.c#L542-L562) to eliminate double host+core heap peaks, and **disable NDS rewind initially** (uncompressed ~12–16 MiB states at 10 Hz would consume ~3.5 GiB/30s vs. [RewindBuffer.kt:202](../app/src/main/java/com/dualdex/emulator/RewindBuffer.kt#L202)'s 32 MiB budget).
- **Hardware-Independent Top HUD & Non-Colliding Controls UX:**
  - Centered 4:3 (`1440×1080`) on a `1920×1080` top panel leaves **two `240×1080` gutters**, not a single `480×1080` panel. Compute from real display metrics/insets and offer three modes: **(1) Left-Aligned DS Top + `480×1080` Right Battle Sidecar HUD**, **(2) Centered DS Top + Symmetric `240 px` Mini-Indicators**, and **(3) Unobstructed Centered DS Top (Companion on Display 1)**. Add subtle AMOLED pixel-shift/low-luminance burn-in mitigation and integer-prescale / sharp-bilinear filtering to prevent `5.625×` (`1080/192`) pixel shimmer.
  - Because `L2`/`R2` are already bound to rewind and hold-speed in [MainActivity.kt:110–138](../app/src/main/java/com/dualdex/MainActivity.kt#L110-L138), provide a persistent on-screen touch toggle pill + remappable chord/button for the Display 1 DS-Touch ↔ Full-Companion flip, with `<16 ms` swap latency verified as an instrumented frame-time acceptance test.
- **Clean-Room Gen 4–5 Decryption & Dynamic Heap Safety (`14–20w` Gen 4; `+5–9w` Gen 5):**
  - Implement clean-room LCG PRNG decryptor (`0x41C64E6D`/`0x6073`, 24-order block unshuffle, 16-bit additive checksum) for Gen 4 (`136B` box / `236B` party) and Gen 5 (`136B` box / `220B` party), keeping party records strictly distinct from live `BattleSystem`/`BtlClient` structs.
  - Full 4 MiB DS Main RAM spans `0x02000000..0x02400000` (exclusive; document any reserved ARM9 stack/DTCM ceiling explicitly). Resolve Nitro SDK dynamic heap pointers only via exact `(GameCode, Revision, Region, SHA-256)` ARM9 root tables + battle-overlay presence + alignment/range validation + double-read consistency, accounting for Transform/Illusion/Substitute/Mimic state without brittle naive move-list equality checks.
  - Qualification order: **Vanilla Platinum** (`pret/pokeplatinum` reference) → **HGSS** → **Platinum Kaizo / Renegade Platinum / SGSS** → **Vanilla BW / B2W2** → **Blaze Black 2 / Volt White 2 Redux**.

---

### 3.4 Nintendo 3DS (Gen 6–7) — Static Companion First, Live RPC Demoted to Gated Research

> [!CAUTION]
> **Critical Azahar RPC Security Finding:** Upstream Azahar's UDP RPC server (`src/core/rpc/udp_server.cpp` & `rpc_server.cpp`, port `45987`, upstream issue #2829) binds **`0.0.0.0` (all network interfaces on the user's Wi-Fi/LAN)**, has **zero authentication**, and exposes **guest memory write operations**. Pointing DualDex's client at `127.0.0.1` does **not** create a localhost security boundary! Furthermore, `ENABLE_SCRIPTING` availability in official Android Azahar APKs is unverified, multi-packet UDP reads are non-atomic across 6-slot parties, 3DS + DualDex creates a 3-surface layout/focus conflict on 2 physical screens, and `azahar_libretro` (Azahar relicensed GPL-3.0-or-later; libretro docs still list GPLv2+) has the fatal one-shot `setup_memory_maps()` / `NULL` `retro_get_memory_data()` defect (upstream issue #2667).

- **Go Path — Level 1 Clean-Room Static Companion (`3–6 Weeks`, Zero Emulator Risk):**
  - Reuse the standalone companion Activity (`F2`/`F6`) with user-directed local clean-room GARC/RomFS extraction (zero GPLv3 `pk3DS` code copied; zero Nintendo game assets redistributed) for XY, ORAS, SM, USUM, and major hacks (*Photonic Sun*, *Eternal X*, *Rising Ruby*).
  - Split **Gen 6** and **Gen 7** calculator rulesets explicitly: Gen 6 vs. Gen 7 Mega speed turn-order rules, Primal Reversion, Gen 7 `1.5×` grounded Terrains, Z-Moves (`useZ` + `0.25×` chip through Protect), Ultra Burst, Aura abilities, Aurora Veil, and asymmetric SOS/Horde targeting rules.
- **Conditional Research Gate (`D0`, `1–2 Weeks`) Before Any Live 3DS Work (`D-6`):**
  - **No safe provider = no consumer live 3DS bridge.** Live memory polling (`8–16+ weeks` including clean-room `232B`/`260B` `ek6`/`ek7` decryptor, checksum torn-read retries, and `(TitleID, UpdateVersion, code.ips, romfs)` fingerprinting) proceeds **only if** upstream Azahar accepts or ships an Android-enabled, **localhost-only (`127.0.0.1`), explicit opt-in, read-only companion API** and passes the `S0` AYN Thor single-display-hybrid + Display 1 companion focus/thermal soak. *(Review PKLab's Gen 2–7 external companion UX concepts clean-room during `D0` without importing non-MIT code.)*

---

### 3.5 Nintendo Switch (Gen 8–9) — Level 1 Companion Only; Hardware Bridges Demoted to Research

- **Embedded Switch Emulation: HARD NO-GO.**
  - Grounded strictly in engineering and product economics: zero libretro core exists; multi-GB guest RAM + custom Turnip Vulkan driver churn breaks 8 GB handhelds (AYN Thor Lite/Base) and bloats DualDex's lean footprint; `prod.keys`/firmware dependencies, GPLv3/.NET runtime mismatches, and post-Yuzu DMCA §1201 / app-store enforcement create unacceptable project risk relative to a clean companion.
- **Primary Product Path — Level 1 Non-Invasive Switch Companion (`4–6w` MVP / `4–8w` Full Core SwSh/SV, Decoupled from 3DS):**
  - Can ship immediately after Champions (`F2`/`F4`/`F6`) — **no dependency on 3DS or NDS**.
  - **Split Switch into Independent Ruleset Architectures:**
    1. **Sword / Shield (`Gen 8`):** Dynamax HP multipliers (`1.5×–2.0×`), Max Moves, Gen 8 items/terrains.
    2. **BDSP:** Distinct Sinnoh Gen 8 mechanics & content pack.
    3. **Scarlet / Violet (`Gen 9`):** Terastallization, Stellar type, Protosynthesis/Quark Drive, Ruin abilities.
    4. **SV Tera Raid Simulator (`+3–5 Weeks` dedicated module):** Full encounter model (boss `5×–30×` HP scaling, Tera Shield damage multipliers & charge thresholds, scripted boss stat/ability resets, Cheer buffs) — not a thin 1v1 calc wrapper.
    5. **Legends: Arceus & Legends: Z-A (Separate Feasibility Studies):** Not supported by `@smogon/calc`; PLA (Effort Levels 0–10, Agile/Strong turn-timeline) and LZA (real-time cooldowns, Plus Moves, Switch 2 platform) require bespoke calculators if ever scheduled.
  - **Hardened Local-Only Imports:** Pokepaste/Showdown text, manual team builder, size-bounded & schema-validated clean-room `.pk8`/`.pb8`/`.pa8`/`.pk9` SAF file import, and optional Photo Picker screenshot OCR. All trainer/OT metadata stays 100% local on-device.
- **`sys-botbase` / `usb-botbase`, Emulator GDB Stubs & UVC HDMI Capture → Unscheduled Experimental Research (`D-6`):**
  - `sys-botbase` is an unauthenticated remote-control & arbitrary-RAM-write daemon (the SysBot automation backend) carrying Nintendo online-ban risk for CFW users, store/reputational policy exposure, and zero Switch 2 path. Emulator debugger stubs halt guest execution (snapshot-only at best), and Android UVC HDMI capture lacks a standard OS API. Exclude all three from committed consumer milestones; any future live CFW exploration must stay isolated from consumer builds behind a read-only provider review.

---

## 4. Recommended Execution Sequence

1. **Gate `G0` (Active Now):** Finish GBA `0.9.0-beta.1` + high-ROI GBA ROM hacks ([NEXT_ROM_HACKS_CANDIDATES.md](NEXT_ROM_HACKS_CANDIDATES.md): *Run & Bun*, *Inflamed Red*, *Inclement Emerald*, *FireRed: Rocket Edition*, *FireRed Omega*).
2. **Stage `S0` (1 week, right after `G0`):** Run the **9-point AYN Thor Dual-Display & Global Input-Focus Hardware Spike** against Pokémon Champions and Azahar (proceeding under Approved Owner Decisions `D-1`..`D-6`).
3. **Foundations `F0` (3–5 weeks):** Land `MemoryCapabilities` (eliminating `get_ewram()` 256 KiB OOB), `system_memory_map` offset fix, `SystemDescriptor`/`.gba` de-hardcoding, `VersionedBattleSnapshot` + 6-state provenance, multi-bundle QuickJS router, deterministic pack CI checks, `:app-emulator` / `:app-champions` Gradle target split, and the adaptive single-screen/tablet/foldable UI & input foundation ([SINGLE_SCREEN_ADAPTIVE_PLAN.md](SINGLE_SCREEN_ADAPTIVE_PLAN.md)).
4. **Parallel Wave 1 — Champions Tier `CH0`/`CH1` (`4–6w` MVP → `8–12w` Full) + GB/GBC Vanilla (`6–9w` Full, `+2–5w/hack`):**
   - *Champions* unlocks the largest modern competitive audience with zero native/ROM risk; *GB/GBC* proves multi-system embedded emulation on the already-shipped `libmgba_libretro.so`.
5. **Wave 2 — Nintendo DS (`DS0` `1–2w` gate → `14–20w` Gen 4 → `+5–9w` Gen 5):** Execute after Thor ARM64 JIT qualification and Platinum Kaizo save-integrity soak under approved GPLv3 `:app-emulator` packaging (`D-2`).
6. **Wave 3 — Switch Level 1 (`4–6w` MVP / `4–8w` Full) & 3DS Level 1 (`3–6w`) Static Companions:** Reuse Champions standalone companion infrastructure (`F6`); hold live 3DS RPC unless a localhost-only read-only Azahar Android API is proven safe (`D-6`).

---

## 5. Approved Owner Decisions (`2026-12-19`)

| ID | Milestone | Status | Approved Decision |
|---|---|---|---|
| **D-1** | `F0` / `Champions` | **Approved** | **Monorepo with 2 app targets:** `:app-emulator` (GitHub Releases sideload APK) + `:app-champions` (Play-clean standalone target sharing `:core-domain`, `:core-calc`, `:core-ui`, zero `REQUEST_INSTALL_PACKAGES`, zero emulator `.so` binaries). |
| **D-2** | `NDS DS0` | **Approved** | **Integrated GPLv3 `:app-emulator` APK when bundling `melonDS DS`:** Keep all first-party DualDex source MIT-licensed, include complete MPL/GPL source notices, and reject Play-banned dynamic `.so` plugin downloads. |
| **D-3** | `Champions CH1` | **Approved** | **Strict fan-tool IP hygiene + Prep & Practice positioning:** Zero ripped sprites or Showdown `desc`/`shortDesc` strings, geometric type badges, and explicit *"Prep & Practice — not for active sanctioned Play! Pokémon tournament play"* notice. |
| **D-4** | `Champions CH1` | **Approved** | **Add MIT `LICENSE` to `ChampionsHelper` prior to porting logic** into DualDex's MIT codebase. |
| **D-5** | `Champions CH2` | **Approved** | **First-party manual SP archetypes for `CH0`/`CH1` MVP**, followed by attributed, expiring offline `championsbattledata.com` snapshots in `CH2` once written redistribution terms are confirmed (with 100% offline manual fallback). |
| **D-6** | `Post-MVP` | **Approved** | **Exclude `sys-botbase` & write-capable `0.0.0.0` Azahar RPC from consumer builds; strictly defer `MediaProjection` (`CH3`) past `CH0`–`CH2`** until safe read-only boundaries exist. |

---

## 6. Cross-Family Senior Review Audit Trail (Astra + Fable Synthesis)

| Review Topic | Astra (`gpt-6.3-astra`) Finding | Fable (`claude-fable-5-2`) Finding | Principal Architect Adjudication & Incorporation |
|---|---|---|---|
| **Gen 1–2 `@smogon/calc` Stat Exp Bug** | **Critical:** `stats.js:127–135` ignores `evs` and hardcodes `+63`; warns that **recalculation, `clone()`, critical hits, and modifiers** must preserve real Stat Exp math. | **Critical:** Confirmed `calcStatRBYFromDV` hardcodes `+63` via live run; suggested reading computed stats from RAM and injecting into `stats`/`rawStats` (`gen12.js:126–134`). | **Synthesized & Verified in Source (`calc.js:23`, `pokemon.js:179–199`):** Pre-injecting `rawStats` alone is **wiped out by `attacker.clone()`** inside `calculate()`! Final plan overrides `Pokemon` stat calc/cloning in `gen12_calc_bundle.js` to preserve true Stat Exp `rawStats` (for `ignoreMods` crits) *and* supports live battle-struct badge boosts (§2.4, §3.1). |
| **`get_ewram()` 256 KiB OOB & GB Host Traps** | **Critical:** `libretro_host.c:631–648` forces `<256 KiB` RAM to `256 KiB` across 12 JNI sites; `0xD000` is physical Bank 1; `libretro_host.c:780–804` rejects RTC-suffixed saves. | **Critical:** Flagged exact same `0x40000` OOB hazard, exact-size `.sav` rejection, pre-first-`retro_run` `_doDeferredSetup` RTC requirement, **plus auto-SGB `256×224` border detection** on Red/Blue (`gb.c:941–942`). | **Incorporated all 5 hazards** as blocking `F0`/`A1` prerequisites (§2.1, §3.1). |
| **Champions Ruleset & `@smogon/calc@0.11.0` Gaps** | Confirmed `EV = 8*SP - 4` (`HP = B+SP+75`) and flagged the **`32/32/2 = 66 SP → 516 EV` validator trap**; warned stock Gen 9 calc is not Champions-complete; proposed **6-state provenance**. | Quantified exact `0.11.0` gaps: **no Champions mode**, missing **Mega Tatsugiri** + **4 abilities** (*Mega Sol, Piercing Drill, Dragonize, Spicy Spray*), and Showdown `champions` mod's **261 move (23 BP) / 258 item / 13 ability / 3 status overrides**; verified **Reg M-D** went live Dec 2, 2026; flagged quarterly pack upkeep. | **Combined both:** Keep SP canonical (`32/32/2` regression fixture), generate overrides + packs deterministically from pinned Showdown `data/mods/champions` with simulator goldens, adopt 6-state provenance, and budget quarterly data-only pack releases (§2.4, §3.2). |
| **`ChampionsHelper` Code Audit** | Flagged `ingest.js` `Protect` probe false negatives, copyright on exported `desc` strings, missing root `LICENSE`, priority-aware Trick Room, and `championsbattledata.com` anti-mirroring rules. | Verified `ingest.js:53` retry logic is **dead code**, pre-evo moves are already flattened **but 39 battle formes have empty learnsets** (`:100–107`), and `TeamAnalysis.jsx:43–52` (not `CoverageMatrix.jsx:32`) fails to exclude `Status` moves. | **Verified directly in `ChampionsHelper` source (`ingest.js`, `CoverageMatrix.jsx`, `TeamAnalysis.jsx`):** Adopted Fable's exact root causes + Astra's licensing, priority-Trick-Room, and data-separation rules (§3.2). |
| **Multi-Display & Global Input Focus** | Noted `MainActivity.kt:854–915` already has dynamic display lookup (`taskAffinity` doesn't place displays); specified **9-scenario Thor qualification matrix** + single-screen phone support. | Emphasized Android's **single global input focus** across Champions, 3DS & Switch: tapping Display 1 steals focus from Display 0 (Unity pause-on-focus-loss, gamepad routing) → **must run a 1-week Thor spike first**. | **Merged into `S0` (1-Week Hardware Gate)** ahead of UI work, combining Fable's global-focus/gamepad diagnosis with Astra's 9-scenario acceptance matrix & `DisplayManager` reuse (§2.6, §4). |
| **NDS Framebuffer, ROM Loading & UX** | Noted `512×512` fits native `256×384` **but `libretro_host.c:244–267` clamps bytes while keeping larger metadata**; `melondsds_libretro.info` has `needs_fullpath=false`; `1920×1080` leaves two `240 px` gutters; `L2`/`R2` collide with rewind/speed (`MainActivity.kt:110–138`); `0x02400000` 4 MiB bound; restore **Platinum Kaizo save gate**. | Confirmed `256×384` fits `512×512` and host lacks `SET_HW_RENDER`; noted separate EGL surfaces/vsyncs, `240 px` gutters + **AMOLED burn-in** + **`5.625×` scaling shimmer**, `<16 ms` as measured test, `RomSessionManager` cache-copy cost, and suggested quick external-melonDS check. | **Synthesized all points:** Dropped false "dynamic FB required for 1× DS" claim while fixing the `:244–267` truncation bug; budgeted full 512 MiB `RomSessionManager` + `mmap`/negotiated loading + disabled rewind; added 3 HUD alignments + burn-in/scaling + non-`L2`/`R2` toggle + Platinum Kaizo save gate (§3.3). |
| **Licensing, Play Policy & Clean-Room Parsers** | Rejected Play-banned downloaded `.so` plugins and "plugins dodge GPL" myth; flagged `REQUEST_INSTALL_PACKAGES` (`AndroidManifest.xml:8`) + MPL-2.0 source compliance; recommended **separate Champions app target in monorepo**. | Flagged exact same Play plugin & `REQUEST_INSTALL_PACKAGES` conflict, **plus critical warning against porting `.pk8`/`.pk9`/`ek6`/`ek7` from GPLv3 PKHeX/pk3DS into MIT DualDex**. | **Adopted both:** Split `:app-champions` (Play-safe) from `:app-emulator` (GPLv3 when NDS lands, MPL/GPL notice audit), and mandated **100% clean-room binary parsers** (§2.3, §2.5, §5). |
| **3DS Azahar RPC & Switch `sys-botbase` Security** | **Critical:** Verified `udp_server.cpp` binds `0.0.0.0` and `rpc_server.cpp` allows writes; `sys-botbase` allows remote writes/control; demoted both to **conditional research** gated on server-side read-only boundaries; decoupled Switch Level 1 from 3DS; separated Tera Raids & Legends. | **Critical:** Flagged Azahar #2829 (`0.0.0.0`, unauthenticated, read/write) & non-atomic UDP torn reads; noted `sys-botbase` is SysBot's input-injection backend (CFW ban/store risk, no Switch 2 path), PLA/LZA aren't in `@smogon/calc`, and UVC lacks Android APIs. | **Unified Verdict:** Demoted live Azahar RPC (until localhost-only read-only Android API exists) and `sys-botbase`/GDB/UVC to **unscheduled security-gated research**; promoted **Switch Level 1** (decoupled from 3DS, with Tera Raids & Legends scoped honestly) and **3DS Level 1** clean-room static companions (§3.4, §3.5). |
| **Effort Bands & Sequencing** | Split estimates into staged milestones with exit criteria (`F0` 2–4w, `GB/GBC` 5–8w, `Champions` 4–6w MVP / 7–12w full, `DS` 12–20w Gen 4 + 5–9w Gen 5); run Champions `CH0` alongside GB/GBC. | Budgeted `Foundations` 3–5w, `GB/GBC` 6–9w, `Champions` 5–8w + quarterly upkeep, `DS Gen 4` 4–6 months; put `S0` focus spike + `Foundations` first, then `Champions` & `GB/GBC`. | **Harmonized into Prototype / MVP / Release-Quality bands** and placed `G0 (GBA Beta) → S0 (1w Thor Focus Spike) → F0 (3–5w Foundations) → Parallel Champions + GB/GBC → NDS → Switch/3DS Level 1` (§1.1, §4). |
