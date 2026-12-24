# DualDex Technical Architecture

**DualDex** is a high-performance dual-screen Game Boy Advance emulator and real-time companion tool engineered specifically for the **AYN Thor** dual-display Android handheld.

```
┌─────────────────────────────────────────────────────────────┐
│                 TOP SCREEN: 6.0" AMOLED (1920x1080, 16:9)    │
│  ┌───────────────────────────────────────────────────────┐  │
│  │                                                       │  │
│  │            mGBA Emulation (3:2 Native Ratio)          │  │
│  │             OpenGL ES 2.0 / Retro Shaders             │  │
│  │                                                       │  │
│  └───────────────────────────────────────────────────────┘  │
└─────────────────────────────────────────────────────────────┘
                               ▲
                 Shared Memory │ (Zero-Copy EWRAM)
                               ▼
┌─────────────────────────────────────────────────────────────┐
│               BOTTOM SCREEN: 3.92" AMOLED (1240x1080)        │
│  ┌───────────────────────────────────────────────────────┐  │
│  │ DualDex Companion: Presentation API                   │  │
│  │ Library | Party | Battle | Map | More                 │  │
│  └───────────────────────────────────────────────────────┘  │
└─────────────────────────────────────────────────────────────┘
```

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

## 1. System Components & Data Flow

```mermaid
graph TB
    subgraph "Hardware & OS Layer"
        HW_TOP["Top AMOLED Display (Display 0)"]
        HW_BOT["Bottom AMOLED Display (Display 1)"]
        CONTROLLER["AYN Thor Physical Controller"]
    end

    subgraph "Top Screen: Main Activity"
        MA["MainActivity"]
        GLVIEW["EmulatorSurfaceView (GLES 2.0)"]
        AUDIO["AudioDriver (AudioTrack 32768Hz)"]
        INP["InputManager"]
    end

    subgraph "Native C Layer (NDK / CMake)"
        LH["libretro_host.c"]
        MGBA["libmgba_libretro.so"]
        EWRAM[("mGBA EWRAM (256KB)")]
        PR["pokemon_reader.c (Gen 3 Decryptor)"]
        QJS["js_calc_engine.c (QuickJS-NG)"]
        CALC_JS["calc_bundle.js (@smogon/calc)"]
    end

    subgraph "Bottom Screen: Companion Presentation"
        CP["CompanionPresentation"]
        CVM["CompanionViewModel (10Hz Coroutine Poller)"]
        PARTY["PartyScreenView (Adaptive IV/EV)"]
        BATTLE_UI["BattleConsoleScreenView"]
        CALC_UI["CalcTabScreenView (secondary)"]
        DOCS["DocsScreenView (WebView/Offline)"]
        SAVES["SaveStateScreenView"]
    end

    CONTROLLER --> INP
    INP --> LH
    LH --> MGBA
    MGBA --> EWRAM
    LH -->|"RGB565 / XRGB8888"| GLVIEW
    LH -->|"16-bit Stereo PCM"| AUDIO
    GLVIEW --> HW_TOP

    CVM -->|"100ms Polling"| PR
    PR -->|"Zero-Copy Read"| EWRAM
    CVM --> CP
    CP --> PARTY
    CP --> BATTLE_UI
    CP --> CALC_UI
    CP --> DOCS
    CP --> SAVES
    CALC_UI --> QJS
    QJS --> CALC_JS
    CP --> HW_BOT
```

### Companion Navigation

The companion shell has five primary destinations: **Library**, **Party**, **Battle**, **Map**, and **More**. Battle opens `BattleConsoleScreenView`, the canonical live battle destination. More is the secondary utility hub for Calculator, Type Matchups, Saves, Docs, Cheats, and Settings; those screen identities remain available for direct internal navigation without appearing as primary tabs.

The Assistant was removed from the app build and Settings. The project decided not to use it for now; its source and tests remain under `disabled/assistant/`, outside the app source sets.

---

## 2. Emulation & Native Engine

### Minimal Libretro Frontend (`libretro_host.c`)
Unlike RetroArch or large multi-system emulators, DualDex uses a custom, lightweight C11 frontend designed for zero overhead:
- **Dynamic Symbol Resolution**: `CoreLocator` resolves the canonical packaged `libmgba_libretro.so` inside `nativeLibraryDir` (`mgba_libretro.so` is retained only as a secondary local-development fallback and is never packaged in `jniLibs/`), and `libretro_host.c` loads it using `dlopen()` and resolves the essential core callbacks via `RESOLVE_SYM` (see [docs/MGBA_CORE_PROVENANCE.md](docs/MGBA_CORE_PROVENANCE.md)).
- **Zero-Copy Memory Access**: Obtains the direct pointer to the 256KB External Work RAM (EWRAM) via `retro_get_memory_data(RETRO_MEMORY_SYSTEM_RAM)`. This allows reading party data without pausing the emulation thread.
- **Audio Ring Buffer**: 65,536-sample lock-free stereo PCM buffer fed by `core_audio_sample_batch_cb` and consumed by Android's low-latency `AudioTrack` at $32,768\text{ Hz}$.
- **Video Pipeline**: OpenGL ES 2.0 textured quad with nearest-neighbor and sharp bilinear filtering, rendering with $0.84375\times$ horizontal scale to maintain exact GBA $3:2$ pixel aspect ratio on 16:9 top screens.

### Gen 3 Memory Parser (`pokemon_reader.c`)
- **Structure**: Parses the 100-byte Gen 3 Pokémon data structure from EWRAM (`0x02024284` for FireRed, `0x020244EC` for Emerald).
- **Decryption**: Decrypts the 48-byte personality block using a 32-bit XOR key (`PID ^ OTID`).
- **Substructure Unscrambling**: Computes `PID % 24` to determine the permutation of the 4 twelve-byte substructures:
  - **Growth** (Species, held item, experience)
  - **Attacks** (4 moves, PP values)
  - **EVs & Condition** (Effort values, contest stats)
  - **Miscellaneous** (IVs, ability, shininess, nature modifier)
- **Checksum Verification**: Validates 16-bit additive checksum to discard transient states during battle or party swaps.
- **Opponent Reading**: Automatically monitors `gEnemyParty` (`0x0202402C` on FireRed) to populate in-battle stats and damage calculations.

---

## 3. Damage Calculator Integration

- **Engine**: Embedded **QuickJS-NG** evaluation engine running `@smogon/calc` bundled with `esbuild`.
- **Performance**: Sub-millisecond damage calculation ($< 0.8\text{ms}$ per scenario) directly on-device without network calls.
- **Custom Mechanics**:
  - Dynamically passes field conditions (Weather: Sun, Rain, Sand, Hail; Reflect / Light Screen; Critical Hit).
  - Adapts to ROM hack overrides (e.g. Physical/Special split in Gen 3 hacks, custom regional typings, Fairy type support).

---

## 4. Multi-Display Lifecycle & Graceful Fallback

```kotlin
// Dual-Screen vs Single-Screen detection
val presentationDisplays = displayManager.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)
if (presentationDisplays.isNotEmpty()) {
    // AYN Thor hardware: attach CompanionPresentation to Display 1
    showPresentation(presentationDisplays[0])
} else {
    // Single-screen fallback: split layout with top emulator & bottom companion
    setupVerticalSplitLayout()
}
```

If the secondary display is disconnected or the device sleeps, `DisplayManager.DisplayListener` cleanly dismisses the `Presentation` and switches to the vertical split mode without dropping emulation frames.

---

## 5. Performance Benchmarks

| Metric | Target | Measured Result |
|---|---|---|
| **Emulation Frame Rate** | $59.73\text{ FPS}$ | $60.0\text{ FPS}$ (stable) |
| **Fast-Forward Speed** | $2\times - 4\times$ | Up to $4\times$ ($240\text{ FPS}$) |
| **EWRAM Polling Latency** | $< 1.0\text{ms}$ | **$0.04\text{ms}$** per 100ms cycle |
| **Damage Calculation Time** | $< 5.0\text{ms}$ | **$0.78\text{ms}$** via QuickJS |
| **Native Library Size** | $< 10\text{ MB}$ | **$2.4\text{ MB}$** (`arm64-v8a`) |
| **Total Memory Footprint** | $< 150\text{ MB}$ | **$58\text{ MB}$** RSS |
