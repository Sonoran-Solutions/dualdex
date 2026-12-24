# melonDS DS Libretro Core Provenance

This document records the packaging, digests, sources, license, and host contract
of the melonDS DS libretro core that DualDex uses for Nintendo DS games. mGBA,
which plays GBA, GB and GBC, is covered by
[MGBA_CORE_PROVENANCE.md](MGBA_CORE_PROVENANCE.md).

> **Verification status:** the libraries were built and inspected on a host. They
> have **not** been run on an Android device or with a real game yet.

## 1. Packaged Binaries & Pinned Digests

> **CI contract:** `tools/ci/check_native_core_packaging.py` parses both tables.
> The core is optional, but once any ABI carries `libmelondsds_libretro.so`,
> every ABI must, and the files must match these sizes and digests and the pins
> in `MelonDsProvenance` (`CoreProvenance.kt`). `melondsds_libretro.so` is only a
> local-development lookup name and is never packaged.

`app/src/main/jniLibs/<abi>/`, exactly as linked:

| ABI | Filename | Size (bytes) | SHA-256 | ELF BuildID (SHA-1) |
|---|---|---:|---|---|
| `arm64-v8a` | `libmelondsds_libretro.so` | `9350592` | `2640c1c8f930313e4db709b2f5ca61e32838730b58dad4d52d036ddcdddcdee5` | `6b6f4559588b3baf4050288064e7e6f6b687237d` |
| `x86_64` | `libmelondsds_libretro.so` | `8966288` | `e7d92723df40958f1c2b77866b9d3a06ebe60d2837e76a25a2feb8a18dccbb44` | `876b5cd4dfffd2616e22ecf17527d1b0cbe615b3` |

The linker omits debug sections (`-Wl,--strip-debug`) and keeps the symbol table.

### Packaged APK Binaries (AGP `llvm-strip --strip-unneeded`)

| Packaged APK Entry | ABI | Stripped Size (bytes) | Stripped SHA-256 |
|---|---|---:|---|
| `lib/arm64-v8a/libmelondsds_libretro.so` | `arm64-v8a` | `6342504` | `f391a3bfb67177c91bdcb78b587b2401939c9f35518ce631a147400e4504ae7b` |
| `lib/x86_64/libmelondsds_libretro.so` | `x86_64` | `6571384` | `3d9f6f584cd0033f41761ad70b397f103d15ce31d71be75f61c4766dd6dd0c9b` |

These were produced with the NDK's `llvm-strip` directly. Confirm them against a
built APK with `python3 tools/ci/check_native_core_packaging.py --apk <apk>`.

## 2. License

**GPL-3.0-or-later**, as a separate shared library that `native/src/libretro_host.c`
opens with `dlopen()`. DualDex's own source stays under the MIT License, but an APK
that contains this library must be distributed under terms that satisfy the GPL
for the combination. `THIRD_PARTY_NOTICES.md` §1.6 has the notice, the components
inside the library, and what a distributor must do.

The library embeds the open-source `freebios` replacement from melonDS. It
contains no Nintendo BIOS or firmware, and DualDex never asks for one.

## 3. Sources

Upstream pins several dependencies by tag or branch. The build script pins all of
them, and the core itself, by commit:

| Component | Repository | Commit |
|---|---|---|
| melonDS DS `v1.4.0` | <https://github.com/JesseTG/melonds-ds> | `f394adbacb5722ee97c1b37c8064da9a25818310` |
| melonDS (JesseTG fork) | <https://github.com/JesseTG/melonDS> | `16f127dbb587a73371827ce79689c5d237c4b59b` |
| libretro-common | <https://github.com/libretro/libretro-common> | `fa8a1b572a444fcb552007019f8caf68281108aa` |
| embed-binaries | <https://github.com/andoalon/embed-binaries> | `078b62beba97e8192c99bfb16d5e17220cfc7598` |
| glm | <https://github.com/g-truc/glm> | `6f14f4792a0cde5d0cf2c910506724d61cb95834` |
| libslirp | <https://github.com/JesseTG/libslirp-mirror> | `e61dbd459c8c06607b3a84694489427e8ec60f17` |
| pntr | <https://github.com/robloach/pntr> | `a47fe167703b0ac3bfad00785b20b0dce6712509` |
| fmt | <https://github.com/fmtlib/fmt> | `1be298e1bd68957e4cd352e1f676f00e07dcfb57` |
| yamc | <https://github.com/yohhoy/yamc> | `4e015a7e8eb0d61c34e6928676c8c78881a72d73` |
| span-lite | <https://github.com/martinmoene/span-lite> | `f63fe2974943b5f555b928b10d910e457fbb93d4` |
| date | <https://github.com/HowardHinnant/date> | `179a6b921ccd6179b5b04dce812a89f71a51b4df` |
| zlib | <https://github.com/madler/zlib> | `da607da739fa6047df13e66a2af6b8bec7c2a498` |

No source file is modified.

## 4. Building

```bash
tools/build_melondsds_android.sh --work-dir /path/outside/the/checkout
```

- Toolchain: NDK r27c (`27.2.12479018`, clang and LLD 18.0.3), SDK CMake `3.22.1`,
  `android-28`, static libc++, `Release`.
- OpenGL is off, so the core renders in software at 1x and needs no GL context.
- Segments are aligned to 16 KiB, and `DT_SONAME` is `libmelondsds_libretro.so`.
- `DT_NEEDED` is only `libm.so`, `libdl.so`, `libc.so`.
- Reproducible: builds in two different directories on the same host gave identical
  files. Compiler, linker, sources and flags are pinned, and paths are mapped out.
  Debug sections still recorded a path, which changed the BuildID, so they are
  dropped at link time. The final libraries come from relinking those two builds
  with that flag; the script has not been rerun from an empty directory since.

To update the core: change the pins in the script, run it, copy
`<out>/<abi>/libmelondsds_libretro.so` into `jniLibs/<abi>/`, then update the tables
above, `MelonDsProvenance`, and `THIRD_PARTY_NOTICES.md` with its asset copy.

## 5. Host Contract

- **Frame:** XRGB8888, 256×384, the top screen above the touch screen with no gap.
  `NdsDualScreenLayout` splits it.
- **Main RAM:** 4 MiB at `0x02000000`, published through
  `RETRO_ENVIRONMENT_SET_MEMORY_MAPS`. RetroAchievements (console 18) and
  `libretro_host_read_nds_main_ram` read only `[0x02000000, 0x02400000)`.
- **Pointer:** `RETRO_DEVICE_POINTER` spans the whole frame, so the touch screen is
  `y` 0..0x7fff. The host maps touches accordingly.
- **Lid:** the core toggles the lid on the L2+Y combination, not on R3. The host
  sends that for one frame per change, and hides the player's own L2, R2 and R3
  from DS games so nothing else triggers a hotkey.
- **Microphone:** L3 blows into the microphone while held.
- **ROMs:** the host maps the file read-only, up to 512 MiB, and never copies it
  into the JVM heap.
- **Options set before `retro_load_game`:**

| Option | Value |
|---|---|
| `melonds_console_mode` | `ds` |
| `melonds_sysfile_mode` | `builtin` |
| `melonds_boot_mode` | `direct` |
| `melonds_number_of_screen_layouts` | `1` |
| `melonds_screen_layout1` | `top-bottom` |
| `melonds_screen_gap` | `0` |
| `melonds_render_mode` | `software` |
| `melonds_touch_mode` | `touch` |
| `melonds_show_cursor` | `disabled` |
| `melonds_mic_input` | `blow` |
| `melonds_mic_input_active` | `hold` |
| `melonds_network_mode` | `disabled` |
| `melonds_jit_enable` | `disabled` |

The JIT is off because it needs writable-and-executable memory and has not been
tested on a device. The interpreter is slower; measure before enabling the JIT.
