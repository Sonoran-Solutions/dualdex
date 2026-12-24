# Third-Party Notices

DualDex's first-party source code is licensed under the [MIT License](LICENSE)
(Copyright (c) 2026 DualDex Contributors). The DualDex APK also ships, links,
or bundles the third-party components listed below. Each component stays under
its own license. Those terms apply to that component only and do not relicense
DualDex.

This file is mirrored byte-for-byte at `app/src/main/assets/THIRD_PARTY_NOTICES.md`
so the app can show it. `ThirdPartyNoticeIntegrityTest` (part of `./ci.sh test`)
fails if the two copies differ, or if any of these drift from their sources: the
mGBA provenance record, the QuickJS-NG submodule pin, the `@smogon/calc` version
and the jQuery code inside it, or the direct Gradle dependency coordinates in the
module build files.
`app-champions/src/main/assets/THIRD_PARTY_NOTICES.md` is the Play-clean subset
for DualDex Champions; `ChampionsNoticeSubsetTest` checks it against this file.

DualDex ships no ROMs, BIOS files, save data, or other copyrighted game assets.
DualDex is an independent project and is not affiliated with Nintendo, The
Pokémon Company, Game Freak, AYN, or individual ROM-hack authors.

---

## 1. Shipped native components

### 1.1 mGBA libretro core (`libmgba_libretro.so`)

| Field | Value |
|---|---|
| License | **MPL-2.0** (Mozilla Public License 2.0), <https://www.mozilla.org/MPL/2.0/> |
| Upstream | mGBA, <https://mgba.io/>, <https://github.com/mgba-emu/mgba> |
| Embedded version (`projectVersion`) | `0.11-1-e31759b` |
| Upstream commit | `e31759b24e7a4e3899285ff720d7b573ac328ae7` |
| Source of the build | Originally built from a local `cores/mgba-src @ e31759b` checkout of the upstream commit above. That checkout is not vendored in this repository. |
| Packaged files | `app/src/main/jniLibs/arm64-v8a/libmgba_libretro.so`, `app/src/main/jniLibs/x86_64/libmgba_libretro.so` |
| Pinned digests | See [docs/MGBA_CORE_PROVENANCE.md](docs/MGBA_CORE_PROVENANCE.md) §1. Unstripped repository SHA-256: arm64-v8a `84c3b528dd71727bef2f8c388c153675e865435316b67142128df0a87d9a6805`, x86_64 `ddb02b2bf406a0a42795c9f7feb5a1f34e2fcc50abe531eb2f4bc14ddcb9db11`. Stripped APK-entry SHA-256: arm64-v8a `7f66653496d5b832e4a6de60f350327f91a900337d23dac87cd69bd9fa4848b4`, x86_64 `80a9429e74ffb6d9b016e3f594e002f613ae1767be471e7466d138cca449896c`. |

Copyright (c) Jeffrey Pfau and mGBA contributors. Upstream distributes mGBA
under the Mozilla Public License, v. 2.0. A copy of the MPL is available at
<https://mozilla.org/MPL/2.0/>.

**Compliance obligations and boundary**

- **Separate file, dynamic boundary.** DualDex opens the core at runtime with
  `dlopen()` from `native/src/libretro_host.c` and talks to it only through the
  public libretro API. The core is not statically linked into
  `libdualdex_native.so`. Under MPL-2.0 the core is the "Covered Software" and
  DualDex is a "Larger Work" (MPL-2.0 §3.3). DualDex's own files stay under MIT.
- **Source availability (MPL-2.0 §3.2).** Anyone who distributes the APK in
  Executable Form must (a) tell recipients how to get the Source Code Form of
  the core reasonably and at no more than the cost of distribution, and (b)
  keep the MPL-2.0 terms on the core. The corresponding source is upstream mGBA
  at commit `e31759b24e7a4e3899285ff720d7b573ac328ae7`
  (<https://github.com/mgba-emu/mgba/tree/e31759b24e7a4e3899285ff720d7b573ac328ae7>).
  DualDex has not modified that source. Release notes for any public build must
  link to that commit, or attach a source archive of it, next to the APK
  (`RELEASE_CHECKLIST.md` Phase 10).
- **Notices.** Keep this section and upstream's copyright and license notices
  with every distributed build. Do not remove or alter the MPL-2.0 notices in
  the core's source.
- **Modifications.** If the core is ever rebuilt from modified sources, those
  modified MPL-covered files must be published under MPL-2.0. This section and
  `docs/MGBA_CORE_PROVENANCE.md` must then be updated with the new commit,
  version, and digests.

### 1.2 QuickJS-NG (`native/quickjs`)

| Field | Value |
|---|---|
| License | **MIT**, <https://github.com/quickjs-ng/quickjs/blob/master/LICENSE> |
| Upstream | <https://github.com/quickjs-ng/quickjs.git> (git submodule `native/quickjs`, see `.gitmodules`) |
| Pinned submodule commit | `25e19942427cf8a7ea995720a0617c3a4f1f958b` |
| How it ships | Compiled from source (`quickjs.c`, `libregexp.c`, `libunicode.c`, `dtoa.c`) and statically linked into `libdualdex_native.so` (`app/src/main/cpp/CMakeLists.txt`) and into `libdualdex_calc.so` (`core-calc/src/main/cpp/CMakeLists.txt`, DualDex Champions only). Runs the bundled damage calculator. |

Copyright Fabrice Bellard, Charlie Gordon, Ben Noordhuis, Saúl Ibarra
Corretgé, and QuickJS-NG contributors. Licensed under the MIT License (full text
in §5.1). The exact copyright lines in the pinned submodule's `LICENSE` file are
authoritative and must accompany distributed builds.

### 1.3 rcheevos (`native/rcheevos`)

| Field | Value |
|---|---|
| License | **MIT**, `native/rcheevos/LICENSE` |
| Upstream | <https://github.com/RetroAchievements/rcheevos> |
| Version / commit | Tag `v12.5.0`, commit `1433173220a7eaede6a9ed7a18e94117be1821e0` (`native/rcheevos/PROVENANCE.md`) |
| How it ships | Vendored, unmodified portable C subset. Compiled as a static library and linked into `libdualdex_native.so`. |

Copyright (c) 2018 RetroAchievements.org. Licensed under the MIT License (full
text in §5.1 and `native/rcheevos/LICENSE`).

### 1.4 libretro API header (`native/include/libretro.h`)

| Field | Value |
|---|---|
| License | **MIT** (stated in the header itself) |
| Upstream | libretro / RetroArch, <https://github.com/libretro/RetroArch> |
| How it ships | API header only. It defines the ABI that `libretro_host.c` uses to `dlopen()` the mGBA core. |

Copyright (C) 2010-2024 The RetroArch team. Licensed under the MIT License
(full text in §5.1 and the header).

### 1.5 LLVM libc++ runtime (`libc++_shared.so`)

| Field | Value |
|---|---|
| License | **Apache-2.0 WITH LLVM-exception**, <https://llvm.org/LICENSE.txt> |
| Upstream | Android NDK `27.2.12479018` (LLVM libc++) |
| How it ships | The native build selects `-DANDROID_STL=c++_shared` (`app/build.gradle.kts`), so AGP packages the NDK's `libc++_shared.so` next to `libdualdex_native.so`
(check with `unzip -l app-debug.apk | grep libc++_shared`). |

Under the LLVM exception, binaries built against libc++ have no attribution
requirement. It is listed here so the inventory is complete.

## 2. Bundled JavaScript

### 2.1 `@smogon/calc`

| Field | Value |
|---|---|
| License | **MIT**, <https://github.com/smogon/damage-calc/blob/master/LICENSE> |
| Upstream | <https://github.com/smogon/damage-calc> (npm `@smogon/calc`) |
| Version | `@smogon/calc@0.11.0` (`tools/calc-bundler/package.json` range `^0.11.0`, locked to `0.11.0` in `tools/calc-bundler/package-lock.json`) |
| How it ships | Bundled and minified by `tools/calc-bundler/` into `calc_bundle.js` and `gen12_calc_bundle.js` under `app/src/main/assets/`. `unbound_calc_bundle.js` and `expansion_tierb_calc_bundle.js` contain only first-party DualDex code. |

Copyright (c) 2013-2025 Honko and other contributors

Licensed under the MIT License (full text in §5.1). The npm package declares
`"license": "MIT"` but contains no license file, so the copyright line above comes
from the upstream repository's `LICENSE`.

### 2.2 jQuery

| Field | Value |
|---|---|
| License | **MIT**, <https://github.com/jquery/jquery/blob/2.0.3/MIT-LICENSE.txt> |
| Upstream | <https://github.com/jquery/jquery> |
| Version | jQuery JavaScript Library v2.0.3 |
| How it ships | `@smogon/calc@0.11.0` adapts jQuery's `extend` and type-check helpers in its `src/util.ts`. They are minified into the same bundles as the rest of that package. |

Copyright 2013 jQuery Foundation and other contributors, <http://jquery.com/>
Copyright 2005, 2013 jQuery Foundation, Inc. and other contributors

The first line is from jQuery's license file, the second from the notice in
`src/util.ts`. Licensed under the MIT License (full text in §5.1).

## 3. Direct runtime Android / Kotlin dependencies

These are the direct `implementation(...)` coordinates in `app/build.gradle.kts`.
All are licensed under **Apache-2.0**
(<https://www.apache.org/licenses/LICENSE-2.0>). Their transitive AndroidX and
Kotlin artifacts come from the same Google / JetBrains Apache-2.0 projects.

| Coordinate | License | Upstream |
|---|---|---|
| `androidx.core:core-ktx:1.13.1` | Apache-2.0 | <https://developer.android.com/jetpack/androidx/releases/core> |
| `androidx.appcompat:appcompat:1.7.0` | Apache-2.0 | <https://developer.android.com/jetpack/androidx/releases/appcompat> |
| `androidx.documentfile:documentfile:1.0.0` | Apache-2.0 | <https://developer.android.com/jetpack/androidx/releases/documentfile> |
| `androidx.window:window:1.5.1` | Apache-2.0 | <https://developer.android.com/jetpack/androidx/releases/window> |
| `com.google.android.material:material:1.12.0` | Apache-2.0 | <https://github.com/material-components/material-components-android> |

The Kotlin standard library (`org.jetbrains.kotlin:kotlin-stdlib`, aligned with
the Kotlin Gradle plugin `1.9.24` in the root `build.gradle.kts`) is added
implicitly by the Kotlin Android plugin. It is Apache-2.0,
<https://github.com/JetBrains/kotlin>.

Apache-2.0 obligations: give recipients a copy of the license, keep this
notice, carry forward any upstream `NOTICE` content shipped in the artifacts,
and do not imply endorsement by the licensors.

## 4. Test & Build Dependencies (not shipped in the APK)

### 4.1 Direct test and compile-only dependencies (all modules)

| Coordinate | Scope | License | Upstream |
|---|---|---|---|
| `junit:junit:4.13.2` | `testImplementation` | EPL-1.0, <https://www.eclipse.org/legal/epl-v10.html> | <https://github.com/junit-team/junit4> |
| `org.json:json:20240303` | `testImplementation`, and `compileOnly` in `:core-domain` (Android provides the runtime classes) | Public Domain (since `20231013`), <https://github.com/stleary/JSON-java/blob/master/LICENSE> | <https://github.com/stleary/JSON-java> |

JUnit 4 pulls in `org.hamcrest:hamcrest-core:1.3` (BSD-3-Clause) as a test-only
transitive dependency. There are currently no `androidTestImplementation`
dependencies. Any that get added must be listed here.

### 4.2 Build tooling

| Tool | Version | License | Role |
|---|---|---|---|
| `esbuild` | `0.28.2` (with matching `@esbuild/*` platform binaries) | MIT, <https://github.com/evanw/esbuild> | Build-time JS bundler for `tools/calc-bundler/`. Not shipped. |
| Android Gradle Plugin (`com.android.application`, `com.android.library`) | `8.5.2` | Apache-2.0 | Build only |
| Kotlin Gradle Plugin (`org.jetbrains.kotlin.android`, `org.jetbrains.kotlin.jvm`) | `1.9.24` | Apache-2.0 | Build only |
| Gradle wrapper | `8.8` | Apache-2.0 | Build only |
| Android NDK / CMake | `27.2.12479018` / `3.22.1` | Apache-2.0 (NDK), BSD-3-Clause (CMake) | Build only (except the `libc++_shared.so` runtime in §1.5) |

## 5. License texts

### 5.1 MIT License (QuickJS-NG, rcheevos, libretro.h, @smogon/calc, jQuery)

> Permission is hereby granted, free of charge, to any person obtaining a copy
> of this software and associated documentation files (the "Software"), to deal
> in the Software without restriction, including without limitation the rights
> to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
> copies of the Software, and to permit persons to whom the Software is
> furnished to do so, subject to the following conditions:
>
> The above copyright notice and this permission notice shall be included in
> all copies or substantial portions of the Software.
>
> THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
> IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
> FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
> AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
> LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
> OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
> SOFTWARE.

### 5.2 Mozilla Public License 2.0 (mGBA)

Full text: <https://www.mozilla.org/MPL/2.0/>. Key terms for distributors:
§3.2 (Executable Form must come with a way to get the Source Code Form, under
MPL-2.0), §3.3 (Larger Works may combine MPL files with differently licensed
files), and §3.4 (keep all MPL license notices).

### 5.3 Apache License 2.0 (AndroidX, Material Components, Kotlin)

Full text: <https://www.apache.org/licenses/LICENSE-2.0>. Key terms: §4(a)
give recipients a copy of the license, §4(c) keep attribution notices, and
§4(d) include any upstream `NOTICE` file contents.

### 5.4 Eclipse Public License 1.0 (JUnit 4, test-only)

Full text: <https://www.eclipse.org/legal/epl-v10.html>. JUnit 4 is used only
to build and run host tests and is never distributed in the APK.
