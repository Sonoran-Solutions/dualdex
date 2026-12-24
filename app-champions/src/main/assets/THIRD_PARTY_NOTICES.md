# Third-Party Notices

DualDex Champions' first-party source code is licensed under the MIT License
(Copyright (c) 2026 DualDex Contributors, full text in §3.1). The app also ships
the third-party components listed below. Each component stays under its own
license.

This file is the Play-clean subset of the repository's root
`THIRD_PARTY_NOTICES.md`. It lists only what this app ships.
`ChampionsNoticeSubsetTest` (part of `./ci.sh test`) fails when it drifts from
the root file.

DualDex Champions ships no games, BIOS files, save data, or emulator. It is an
independent project and is not affiliated with Nintendo, The Pokémon Company, or
Game Freak.

---

## 1. Calculator components

### 1.1 QuickJS-NG

| Field | Value |
|---|---|
| License | **MIT**, <https://github.com/quickjs-ng/quickjs/blob/master/LICENSE> |
| Upstream | <https://github.com/quickjs-ng/quickjs.git> |
| Pinned submodule commit | `25e19942427cf8a7ea995720a0617c3a4f1f958b` |
| How it ships | Compiled from source and statically linked into `libdualdex_calc.so`. Runs the bundled damage calculator. |

Copyright (c) 2017-2026 Fabrice Bellard
Copyright (c) 2017-2024 Charlie Gordon
Copyright (c) 2023-2026 Ben Noordhuis
Copyright (c) 2023-2026 Saúl Ibarra Corretgé

Licensed under the MIT License (full text in §3.1).

### 1.2 `@smogon/calc`

| Field | Value |
|---|---|
| License | **MIT**, <https://github.com/smogon/damage-calc/blob/master/LICENSE> |
| Upstream | <https://github.com/smogon/damage-calc> (npm `@smogon/calc`) |
| Version | `@smogon/calc@0.11.0` |
| How it ships | Bundled and minified into the `calc_bundle.js` asset. |

Copyright (c) 2013-2025 Honko and other contributors

Licensed under the MIT License (full text in §3.1). The npm package declares
`"license": "MIT"` but contains no license file, so the copyright line above comes
from the upstream repository's `LICENSE`.

### 1.3 jQuery

| Field | Value |
|---|---|
| License | **MIT**, <https://github.com/jquery/jquery/blob/2.0.3/MIT-LICENSE.txt> |
| Upstream | <https://github.com/jquery/jquery> |
| Version | jQuery JavaScript Library v2.0.3 |
| How it ships | `@smogon/calc@0.11.0` adapts jQuery's `extend` and type-check helpers in its `src/util.ts`. They are minified into `calc_bundle.js` with the rest of that package. |

Copyright 2013 jQuery Foundation and other contributors, <http://jquery.com/>
Copyright 2005, 2013 jQuery Foundation, Inc. and other contributors

The first line is from jQuery's license file, the second from the notice in
`src/util.ts`. Licensed under the MIT License (full text in §3.1).

## 2. Kotlin standard library

`org.jetbrains.kotlin:kotlin-stdlib` `1.9.24` is licensed under **Apache-2.0**
(<https://www.apache.org/licenses/LICENSE-2.0>). Upstream:
<https://github.com/JetBrains/kotlin>.

## 3. License texts

### 3.1 MIT License (DualDex Champions, QuickJS-NG, @smogon/calc, jQuery)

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

### 3.2 Apache License 2.0 (Kotlin)

Full text: <https://www.apache.org/licenses/LICENSE-2.0>.
