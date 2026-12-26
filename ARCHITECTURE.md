# DualDex Technical Architecture

DualDex is an Android emulator with a live Pokémon companion. One app process runs a libretro core, reads verified game state from emulated memory, and shows it on a second display or in the same window.

It was built first for the AYN Thor. The layout engine now also covers phones, tablets, foldables and external monitors, though hardware acceptance for those is still open (see [README.md](README.md#adaptive-layouts-dual-screen-and-single-screen)).

---

## 0. Gradle Modules

| Module | Role |
|---|---|
| `:core-domain` | Plain Kotlin/JVM domain code with no Android references |
| `:core-calc` | QuickJS damage calculator library (`libdualdex_calc.so`) for `:app-champions` |
| `:app` | The DualDex emulator and companion described below |
| `:app-champions` | Offline, permission-free DualDex Champions shell for Google Play |

See [docs/PACKAGING_SPLIT_PREP.md](docs/PACKAGING_SPLIT_PREP.md) §0 for what each module contains today.

---

## 1. Components and data flow

```mermaid
graph TB
    subgraph "Game surface"
        MA["MainActivity"]
        ROOT["AdaptiveRootContainer"]
        GL["EmulatorSurfaceView (OpenGL ES 2.0)"]
        INP["InputManager / InputOwnershipRouter"]
        AUDIO["AudioDriver (AudioTrack)"]
    end

    subgraph "Core ownership"
        CO["LibretroCoreCoordinator"]
        RS["RomSessionManager"]
        SS["SaveStateManager"]
        RA["RetroAchievementsService + RaHardcorePolicy"]
    end

    subgraph "Native C11"
        LH["libretro_host.c"]
        MGBA["libmgba_libretro.so (GBA, GB, GBC)"]
        NDS["libmelondsds_libretro.so (NDS)"]
        PR["pokemon_reader.c (Gen 3 family)"]
        BR["ra_bridge.c (rcheevos)"]
        QJS["js_calc_engine.c (QuickJS-NG)"]
    end

    subgraph "Companion"
        CVM["CompanionViewModel"]
        UI["CompanionScreenView"]
        CALC["DamageCalculator + CalcCapabilityPolicy"]
    end

    MA --> ROOT --> GL
    INP --> CO
    RS --> CO
    SS --> CO
    CO --> LH --> MGBA
    LH --> NDS
    LH --> GL
    LH --> AUDIO
    CO --> PR --> CVM
    CO --> BR --> RA
    RA -->|"Hardcore policy"| CO
    CVM --> UI
    UI --> CALC --> QJS
```

The companion UI runs in one of two hosts: `CompanionPresentation` on a second display, or the companion pane, rail or sheet inside `AdaptiveRootContainer` on a single screen.

### Companion navigation

There are five primary destinations: **Library**, **Party**, **Battle**, **Map** and **More**. More opens Pokédex, Bag & Trainer, Guide, Calculator, Type Matchups, Champions Companion, Saves, Docs, Cheats, Achievements and Settings, and expands the Diagnostics inspector in place.

The Assistant was removed from the build. Its source and tests are under `disabled/assistant/`, outside the app source sets.

## 2. Systems and cores

`SystemDescriptor` holds the static facts for each system: extensions, native size, aspect ratio, ROM and save limits, rewind budget, and whether the bundled core can run it.

| System | Core | State on this branch |
|---|---|---|
| GBA | Bundled mGBA | Emulation, live companion on verified profiles, RetroAchievements |
| GB / GBC | Bundled mGBA | Emulation, battery saves with clock data, Gen 1–2 calculator and profile-gated readers, RetroAchievements |
| NDS | Bundled melonDS DS | Emulation, dual-screen layouts, touch and lid controls, Gen 4–5 calculator and profile-gated readers, RetroAchievements |

`CoreLocator` resolves the core for the selected system in `nativeLibraryDir`, and `libretro_host.c` loads it with `dlopen()`. If a build lacks the required core, `RomSessionManager` refuses the ROM before copying it or unloading the current game. See the core provenance for [mGBA](docs/MGBA_CORE_PROVENANCE.md) and [melonDS DS](docs/MELONDS_CORE_PROVENANCE.md).

### Battery saves

Saves are keyed by ROM SHA-256 and written atomically. Game Boy cartridges with a real-time clock append a footer after the cartridge RAM. `libretro_rtc.c` classifies the file by size (44-byte, 48-byte or the core's exact size) and treats an unexpected size as unknown rather than silently dropping the clock data.

`SaveStateManager` uses `BatterySaveFormat` to validate imports, recovery and backup rotation against the sizes the core accepts. A canonical `.sav` keeps cartridge RAM and clock data together. Unified save archives split the clock data into a separate entry and join it back on restore.

## 3. Live memory and trust

A ROM gets live companion data only when its SHA-256 and the profile's runtime evidence authorize the read. Bundled profiles live in `app/src/main/assets/profiles/`. The 16 verified profiles are all for GBA. Filenames and header titles never grant trust.

For Gen 3 family games, `pokemon_reader.c` parses party and battle structures at offsets defined by the profile. The vanilla layout is a 100-byte party record whose 48-byte block is XOR-decrypted with `PID ^ OTID`, unscrambled using `PID % 24`, and checked against its 16-bit checksum. Some CFRU and expansion games use other record layouts; the profile selects the right one. Records that fail validation are discarded.

Gen 3 memory profiles are declarative. The generator turns `gamedata/` addresses, pointer chains, record layouts, text tables, save offsets and per-build quirks into C tables that the reader uses without per-game branches. See [ADDING_A_ROM.md](ADDING_A_ROM.md).

Observations are bound to the ROM session that produced them, so data read just before a ROM switch is rejected.

## 4. Damage calculator

`@smogon/calc` runs on-device inside QuickJS-NG, with no network access. `CalcRuleset` selects the mechanics and `CalcCapabilityPolicy` decides whether a request is Verified, Approximate or refused.

| Ruleset | Scope |
|---|---|
| `VANILLA_GEN3` | Verified ceiling for the five retail builds; Approximate for Emerald Legacy and Emerald Kaizo |
| `HNS_2_0_5` | Heart & Soul 2.0.5, Wave 3 (481 admitted moves). Approximate live ceiling |
| `UNBOUND_CFRU`, `CFRU_TIER_B` | Unbound; Radical Red, GS Chronicles, Odyssey. Approximate, Singles ordinary hits |
| `EXPANSION_TIER_B` | R.O.W.E., Emerald Imperium, Emerald Seaglass, Lazarus. Approximate, Singles ordinary hits |

Separate Gen 1–2 and Gen 4–5 bundles back the companion's calculator forms for those generations. Live operands require the corresponding runtime trust checks.

Expected values and their sources are in [docs/QUICKJS_CALCULATOR_TESTS.md](docs/QUICKJS_CALCULATOR_TESTS.md).

## 5. Displays and layout

`DisplayLayoutPolicy` is pure JVM code. It takes window metrics, insets and fold bounds and returns a layout, without checking device names.

- **Dual-screen handheld:** the game stays on the main display and `CompanionPresentation` runs on the second one.
- **External monitor:** the External Monitor Role setting chooses whether the monitor shows the companion or the game.
- **Phone, tablet, foldable:** one window holds the game with a companion pane, rail or sheet, and can split along a fold.

`EmulationSessionHolder` keeps the running game across rotation, folding, resizing and Activity recreation. `InputOwnershipRouter` keeps typed text out of the game. If a second display goes away, **Restore Companion** reattaches it when it returns.

The full design is in [docs/SINGLE_SCREEN_ADAPTIVE_PLAN.md](docs/SINGLE_SCREEN_ADAPTIVE_PLAN.md).

## 6. RetroAchievements Hardcore

`RaHardcorePolicy.isHardcoreActive` is the only switch. Every restriction derives from it:

| Locked in Hardcore | Not locked |
|---|---|
| Cheats, save-state loads, auto-resume, rewind, touch battle controls | Battery saves, normal controller input, fast-forward, Turbo A / Turbo B |

The coordinator checks the policy at the core boundary and publishes it alongside the corresponding ROM in `RaCoreSession`. The companion reads that policy to show what is locked.

The locks can be on before achievements are tracked: they also protect a game while its set is loading and while a saved sign-in is being retried offline. `RaSessionState` always carries the coordinator's policy, and the companion shows that state as **HARDCORE LOCKS ON** instead of **HARDCORE ACTIVE**.

Two kinds of test cover this:

- `RaHardcoreSingleSwitchContractTest` is structural. It checks that every `may*` capability flips with the switch, that each one maps to exactly one assist in the list shown to the player, that only the coordinator builds a policy outside the `retroachievements` package, and that each capability is read somewhere outside the companion UI. It does not prove that every call site is guarded.
- `RetroAchievementsTest`, `Wave4RewindIntegrationTest` and `SaveSafetyFaultInjectionTest` drive the coordinator and check that state loads, cheats, auto-resume and rewind are actually refused.

The service resolves the RetroAchievements console ID from the ROM's system. The native bridge validates it against the confirmed system before using that console's memory map. GBA, GB and GBC use the cached ROM MD5 for lookup. Nintendo DS uses its console-specific RetroAchievements hash.

## 7. Diagnostics

`DiagnosticsInspectorModel` builds the More → Diagnostics rows and the bug report from the same data. It shows a short ROM hash and never receives paths, content URIs or credentials as fields. The finished report also passes through `DiagnosticsFormatter.redact`, which removes storage paths, `content://` and `file://` URIs, tokens, cookies, keys and email-like text.

## 8. Performance

Performance targets and how to measure them are in [docs/QA_SOAK_RUNBOOK.md](docs/QA_SOAK_RUNBOOK.md#38-lifecycle--performance-gates-from-62). Record measured values with the device and build they came from.
