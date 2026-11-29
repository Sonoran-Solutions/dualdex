# mGBA Libretro Core Provenance

This document records the canonical packaging, cryptographic hashes, build
metadata, licensing, and observed runtime behavior of the mGBA libretro core
binaries packaged in `app/src/main/jniLibs/`.

## 1. Packaged Binaries & Pinned Digests

DualDex packages **one** canonical core shared library per supported Android ABI
under `app/src/main/jniLibs/<abi>/libmgba_libretro.so` (matching `ndk.abiFilters`
in `app/build.gradle.kts`).

> **CI contract:** `tools/ci/check_native_core_packaging.py` parses the table
> below and fails closed if any supported ABI is missing `libmgba_libretro.so`,
> contains `mgba_libretro.so`, contains duplicate-content `.so` files, or
> diverges from these pinned SHA-256 digests or byte sizes.

| ABI | Filename | Size (bytes) | SHA-256 | ELF BuildID (SHA-1) |
|---|---|---:|---|---|
| `arm64-v8a` | `libmgba_libretro.so` | `6708656` | `84c3b528dd71727bef2f8c388c153675e865435316b67142128df0a87d9a6805` | `e8e895ea40f98a7410e0079dd6381b54be8eb99a` |
| `x86_64` | `libmgba_libretro.so` | `6574680` | `ddb02b2bf406a0a42795c9f7feb5a1f34e2fcc50abe531eb2f4bc14ddcb9db11` | `5466b2d28a22e5ad7704a2919b38a3ab46eae391` |

### Packaged APK Binaries (AGP `llvm-strip --strip-unneeded`)

During APK packaging (`assembleDebug` / `assembleRelease`), AGP strips
`app/src/main/jniLibs/<abi>/libmgba_libretro.so` with NDK `27.2.12479018`
`llvm-strip --strip-unneeded`. `CoreProvenance.PINNED_SHA256_BY_ABI` pins these
runtime-extracted APK digests, and
`tools/ci/check_native_core_packaging.py --apk <apk>` verifies the built APK
entries against them:

| Packaged APK Entry | ABI | Stripped Size (bytes) | Stripped SHA-256 |
|---|---|---:|---|
| `lib/arm64-v8a/libmgba_libretro.so` | `arm64-v8a` | `2470552` | `7f66653496d5b832e4a6de60f350327f91a900337d23dac87cd69bd9fa4848b4` |
| `lib/x86_64/libmgba_libretro.so` | `x86_64` | `2506488` | `80a9429e74ffb6d9b016e3f594e002f613ae1767be471e7466d138cca449896c` |

### Core lookup in the app

- `com.dualdex.emulator.CoreLocator` resolves `libmgba_libretro.so` first inside
  `applicationInfo.nativeLibraryDir`.
- `mgba_libretro.so` is retained **only** as a secondary local-development
  fallback lookup and is **never** packaged in `app/src/main/jniLibs/` (issue
  `#19`).

## 2. License

- **License:** **Mozilla Public License 2.0 (MPL-2.0)** — mGBA upstream
  (`https://mgba.io/`, `https://github.com/mgba-emu/mgba`).
- DualDex loads the mGBA libretro core dynamically at runtime via `dlopen()` in
  `native/src/libretro_host.c` without statically linking it into
  `libdualdex_native.so`.
- Before public distribution, release packaging must ship MPL-2.0 notices and
  exact upstream source attribution alongside DualDex's third-party notices
  (tracked in `RELEASE_CHECKLIST.md` Phase 10).

## 3. Upstream Provenance & Verified Binary Inspection

All metadata below was observed directly by inspecting the committed ELF shared
objects (`readelf`, `file`, `strings`, `sha256sum`) and cross-referencing
existing repository compatibility records:

- **Embedded version (`projectVersion`):** `0.11-1-e31759b`
- **Attributed upstream mGBA commit:** `e31759b24e7a4e3899285ff720d7b573ac328ae7`
  (recorded in `docs/HNS_2_0_5_COMPATIBILITY_EVIDENCE.md`,
  `docs/HNS_ISSUE_1_CLOSURE_AUDIT.md`, and `docs/CHEAT_COMPATIBILITY.md`; built
  originally from a local `cores/mgba-src` checkout that is not vendored in this
  repository).
- **Toolchain observed in `.comment` / `.note.android.ident` (both `arm64-v8a` and `x86_64`):**
  - `.comment`: `Android (12470979, +pgo, +bolt, +lto, +mlgo, based on r522817c) clang version 18.0.3`, `Linker: LLD 18.0.3`.
  - `.note.android.ident`: Android API `28`, NDK `r27c` (build `12479018`).
- **ELF characteristics (both ABIs):**
  - `ET_DYN` 64-bit LSB shared objects (`ARM aarch64` and `x86-64`), `BIND_NOW`.
  - `DT_NEEDED`: `libm.so`, `libz.so`, `libdl.so`, `libc.so`.
  - `DT_SONAME`: `mgba_libretro.so` (artifact of upstream libretro build naming;
    because DualDex opens the file by path via `dlopen()`, renaming the
    packaged file to Android-standard `libmgba_libretro.so` works cleanly
    without duplicating the binary).
  - Both binaries are currently unstripped (`with debug_info, not stripped`).
- **Initial repository history:**
  - `1d869d85` (2026-09-03): committed `mgba_libretro.so` for `arm64-v8a` and
    `x86_64`.
  - `c0d2c58c` (2026-09-03): added `libmgba_libretro.so` (byte-identical copies)
    alongside `useLegacyPackaging = true` in `app/build.gradle.kts` so Android
    extracts `.so` files to `nativeLibraryDir`.
  - Issue `#19` cleanup: removed the duplicate `mgba_libretro.so` files (~13.3 MB
    saved across the two ABIs) and pinned this manifest.

## 4. Observed Packaged Core Behavior

- **Memory map & zero-copy RAM access:** mGBA publishes GBA address regions
  (including EWRAM at `0x02000000` and IWRAM at `0x03000000`) through
  `RETRO_ENVIRONMENT_SET_MEMORY_MAPS`, and `RETRO_MEMORY_SYSTEM_RAM` maps
  256 KiB EWRAM (`native/src/libretro_host.c`, `ARCHITECTURE.md`).
- **Supported extensions (`retro_get_system_info`):** `gba|gb|gbc|sgb`
  (DualDex's companion features target GBA ROMs/profiles).
- **Cheats (`retro_cheat_set`):** Dispatches codes to mGBA's GBA cheat parser
  without returning per-code semantic confirmation
  (`docs/CHEAT_COMPATIBILITY.md`).
- **Save states:** Embedded state checks validate ROM/BIOS/core compatibility;
  save states are not guaranteed portable across core updates.
