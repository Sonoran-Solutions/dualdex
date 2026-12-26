#!/usr/bin/env bash
#
# Sonoran canonical DualDex CI contract (ORCH-090).
#
# One command vocabulary shared by humans, Antigravity, agents, and GitHub
# Actions. Run from the repo root:
#
#   ./ci.sh test     # community manifest validator tests +
#                    # native reader + native memory safety + memory fixture replay +
#                    # ROM-evidence tooling +
#                    # native fuzz corpus + accessibility invariants +
#                    # H&S tracker selftests +
#                    # QuickJS calculator suite + H&S differential damage oracle
#                    # (committed corpus, ROM-free) + data-pack generator tests
#                    # + Unbound host damage oracle integrity and JS parity (ROM-free)
#                    # + Unbound species-table integrity (ROM-free)
#                    # + H&S census source-reader tests + module boundary checks
#                    # + Kotlin unit tests for all four modules
#                    # (which include the committed issue #84 census artifact check)
#   ./ci.sh fixture-test # gamedata generator check/tests, app profile cross-check, state dumps + ROM-free production replay
#                    # + isolated ROWE raw decoder + identity adapter
#   ./ci.sh rowe-test # host-only raw decoder + identity adapter synthetic tests
#   ./ci.sh rowe-sanitize # same focused suite with ASan + UBSan (compiler required)
#   ./ci.sh sanitize-all # all 18 ROM-free native suites (readers, memory safety, RetroAchievements
#                    # bridge, calculator goldens + damage oracle, tracker selftests, fuzz corpus)
#                    # under ASan + UBSan + LeakSanitizer; not part of `test`
#   ./ci.sh a11y-check # static accessibility invariants of the companion UI + checker tests
#   ./ci.sh coverage-test # focused H&S debug coverage tests + structural release proof
#   ./ci.sh champions-build # assemble the Play-clean DualDex Champions debug APK and verify it
#   ./ci.sh build    # assemble and verify the debug APKs (DualDex + DualDex Champions)
#   ./ci.sh all      # test then build (default)
#   ./ci.sh release  # assemble the production-signed DualDex release APK (requires
#                    # external signing credentials; fails closed if missing)
#
# The contract is deterministic, non-interactive, and fail-closed: every
# authoritative check is required. A missing host C compiler, a missing or
# stale QuickJS submodule, a failing native test, a failing calculator test, a
# failing Gradle test, or a failing build all fail the command with a non-zero
# exit code.

set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")"

# Resolve a host C compiler: prefer gcc, fall back to clang.
find_cc() {
  if command -v gcc >/dev/null 2>&1; then
    printf 'gcc\n'
  elif command -v clang >/dev/null 2>&1; then
    printf 'clang\n'
  else
    printf '\n'
  fi
}

# QuickJS (native/quickjs) is required by the native build (assembleDebug).
# Check it out at the exact commit recorded by this superproject and fail
# closed, so a stale or wrong submodule checkout cannot corrupt the build.
init_submodules() {
  echo "== verifying native/quickjs submodule =="
  local expected actual
  expected="$(git rev-parse "HEAD:native/quickjs" 2>/dev/null || true)"
  actual="$(git -C native/quickjs rev-parse HEAD 2>/dev/null || true)"
  if [ "$expected" != "$actual" ] && ! git submodule update --init --recursive; then
    echo "error: failed to initialize/update the native/quickjs submodule (required to build)" >&2
    return 1
  fi

  actual="$(git -C native/quickjs rev-parse HEAD 2>/dev/null || true)"
  if [ -z "$expected" ] || [ "$expected" != "$actual" ]; then
    echo "error: native/quickjs is not at the superproject-recorded commit (expected ${expected:-unset}, got ${actual:-unset})" >&2
    return 1
  fi
  echo "  native/quickjs @ ${actual}"
}

# Host-only snapshots through the production memory map and readers. No emulator,
# ROM, upstream checkout, Android SDK, or QuickJS required for the focused target.
fixture_test() {
  # The reader's memory configs, record layouts and text tables are generated from gamedata/; the
  # committed headers must match byte-for-byte before they are compiled into the replay below.
  echo "== gamedata: generated headers are current + app profile cross-check + tests =="
  python3 tools/gamedata/generate_gamedata.py --check
  python3 tools/ci/check_profiles_schema.py
  python3 -m unittest discover -s tools/gamedata -p 'test_*.py' -v
  echo "== ROM-free native memory fixture replay =="
  local cc
  cc="$(find_cc)"
  if [ -z "$cc" ]; then
    echo "error: no host C compiler found; fixture replay is required" >&2
    return 1
  fi
  mkdir -p native/build
  "$cc" -O2 -std=c11 -Wall -Wextra \
    -I native/include \
    native/src/pokemon_reader.c \
    native/src/rowe_raw_decoder.c \
    native/src/pokemon_text.c \
    native/src/gba_memory_map.c \
    native/tests/memory_fixture.c \
    native/tests/test_memory_fixture.c \
    -o native/build/test_memory_fixture
  ./native/build/test_memory_fixture
  echo "== JSON state dumps replayed through the production decoder (gamedata/fixtures) =="
  "$cc" -O2 -std=c11 -Wall -Wextra -Werror \
    -I native/include -I native/tests \
    native/src/pokemon_reader.c \
    native/src/rowe_raw_decoder.c \
    native/src/pokemon_text.c \
    native/src/gba_memory_map.c \
    native/tests/memory_fixture.c \
    native/tests/state_dump_replay.c \
    -o native/build/state_dump_replay
  python3 tools/gamedata/state_dump.py --check
  rowe_raw_test
}

# Shared production R.O.W.E. raw decoder + host identity adapter synthetic suite.
rowe_raw_test() {
  local cc
  cc="$(find_cc)"
  if [ -z "$cc" ]; then
    echo "error: no host C compiler; ROWE raw fixture tests are required" >&2
    return 1
  fi
  mkdir -p native/build
  "$cc" -O2 -std=c11 -Wall -Wextra -Werror "$@" \
    -I native/include -I native/tests \
    native/src/pokemon_reader.c native/src/rowe_raw_decoder.c native/src/pokemon_text.c \
    native/src/gba_memory_map.c native/tests/memory_fixture.c \
    native/tests/test_rowe_raw_decoder.c -o native/build/test_rowe_raw_decoder
  ./native/build/test_rowe_raw_decoder
  "$cc" -O2 -std=c11 -Wall -Wextra -Werror "$@" \
    -I native/include -I native/tests native/src/rowe_raw_decoder.c \
    native/tests/rowe_identity_adapter.c native/tests/test_rowe_identity_adapter.c \
    -o native/build/test_rowe_identity_adapter
  ./native/build/test_rowe_identity_adapter
  echo "== R.O.W.E. v2.1.9.1 generated numeric tables integrity =="
  python3 tools/rom-evidence/generate_rowe_tables.py --verify
  (cd tools/rom-evidence && python3 -m unittest test_rowe_tables_generator -v)
}

native_test() {
  echo "== native C test runner =="
  local cc
  cc="$(find_cc)"
  if [ -z "$cc" ]; then
    echo "error: no host C compiler (gcc or clang) found; the native test suite is required" >&2
    return 1
  fi

  mkdir -p native/build
  "$cc" -O2 \
    -I native/include \
    native/src/pokemon_reader.c \
    native/src/rowe_raw_decoder.c \
    native/src/pokemon_text.c \
    native/src/gba_memory_map.c \
    native/tests/test_pokemon_reader.c \
    -o native/build/test_runner
  ./native/build/test_runner
  echo "== GB Gen 1 / GBC Gen 2 reader tests (synthetic WRAM, ROM-free) =="
  "$cc" -O2 -std=c11 -Wall -Wextra -Werror \
    -I native/include \
    native/src/gb_gen1_reader.c \
    native/src/gbc_gen2_reader.c \
    native/tests/test_gb_gbc_readers.c \
    -o native/build/test_gb_gbc_readers
  ./native/build/test_gb_gbc_readers
  echo "== NDS Gen 4 / Gen 5 reader tests (synthetic main RAM, ROM-free) =="
  "$cc" -O2 -std=c11 -Wall -Wextra -Werror \
    -I native/include \
    native/src/nds_crypto.c \
    native/src/nds_gen4_reader.c \
    native/src/nds_gen5_reader.c \
    native/src/nds_wire.c \
    native/tests/test_nds_readers.c \
    -o native/build/test_nds_readers
  ./native/build/test_nds_readers
  echo "== libretro core options + MBC3 RTC save tests (ROM-free) =="
  "$cc" -O2 -std=c11 -Wall -Wextra -Werror \
    -I native/include \
    native/src/libretro_core_options.c \
    native/src/libretro_rtc.c \
    native/tests/test_core_options_rtc.c \
    -o native/build/test_core_options_rtc
  ./native/build/test_core_options_rtc
  # Descriptor offset math, fail-closed memory-map capture, system/core-gated EWRAM sizing and
  # video frame bounds. Links the real libretro_host.c but never dlopens a core or loads a ROM.
  # _POSIX_C_SOURCE exposes fileno/fsync, which libretro_host.c uses, under strict -std=c11.
  echo "== native memory safety tests (ROM-free, core-free) =="
  "$cc" -O2 -std=c11 -D_POSIX_C_SOURCE=200809L -Wall -Wextra -Werror \
    -I native/include \
    native/src/gba_memory_map.c \
    native/src/libretro_core_options.c \
    native/src/libretro_rtc.c \
    native/src/libretro_host.c \
    native/src/pokemon_reader.c \
    native/src/rowe_raw_decoder.c \
    native/src/pokemon_text.c \
    native/tests/test_native_memory_safety.c \
    -ldl -lpthread \
    -o native/build/test_native_memory_safety
  ./native/build/test_native_memory_safety
  echo "== native reader fuzz corpus (fixed seeds, ROM-free) =="
  "$cc" -O2 -std=c11 -Wall -Wextra -Werror \
    -I native/include \
    native/src/pokemon_reader.c \
    native/src/rowe_raw_decoder.c \
    native/src/pokemon_text.c \
    native/src/gba_memory_map.c \
    native/tests/test_native_fuzz_corpus.c \
    -o native/build/test_native_fuzz_corpus
  ./native/build/test_native_fuzz_corpus reader
  echo "== RetroAchievements native bridge tests (rcheevos, ROM-free) =="
  mkdir -p native/build/ra_objs
  (
    cd native/build/ra_objs
    "$cc" -O2 -std=c11 -D_GNU_SOURCE -DRC_CLIENT_SUPPORTS_HASH -Wno-unused-parameter -c \
      -I ../../../native/rcheevos/include \
      ../../../native/rcheevos/src/*.c \
      ../../../native/rcheevos/src/rapi/*.c \
      ../../../native/rcheevos/src/rcheevos/*.c \
      ../../../native/rcheevos/src/rhash/*.c
  )
  "$cc" -O2 -std=c11 -D_GNU_SOURCE -Wall -Wextra -Werror \
    -I native/include -I native/rcheevos/include \
    native/src/gba_memory_map.c \
    native/src/ra_bridge.c \
    native/tests/test_ra_bridge.c \
    native/build/ra_objs/*.o \
    -lm -lpthread \
    -o native/build/test_ra_bridge
  ./native/build/test_ra_bridge
  echo "== ROM evidence tooling (synthetic, no ROM/core) =="
  python3 -m unittest discover -s tools/rom-evidence -v
}

# The H&S runtime probe is a developer tool that `ci.sh` deliberately does not ship, but its
# `--selftest` mode is PURE: no ROM, no emulator core, no environment. It exercises the fail-closed
# state machines that the opponent voluntary-switch and player forced-replacement evidence depends
# on, so it belongs in the canonical gate rather than only in the probe's own build script. It is a
# separate suite from `native/build/test_runner`: that one covers the production reader, this one
# covers the evidence harness. Both are required, and the counts are reported separately so neither
# can be mistaken for the other.
tracker_selftest() {
  echo "== H&S runtime probe pure tracker selftests =="
  local cc
  cc="$(find_cc)"
  if [ -z "$cc" ]; then
    echo "error: no host C compiler found; the tracker selftest suite is required" >&2
    return 1
  fi

  mkdir -p native/build
  "$cc" -O2 \
    -I native/include \
    tools/hns-runtime-probe/runtime_battle_probe.c \
    native/src/pokemon_reader.c \
    native/src/rowe_raw_decoder.c \
    native/src/pokemon_text.c \
    native/src/gba_memory_map.c \
    native/src/libretro_host.c \
    native/src/libretro_core_options.c \
    native/src/libretro_rtc.c \
    -ldl -lpthread \
    -o native/build/runtime_battle_probe_selftest
  ./native/build/runtime_battle_probe_selftest --selftest
}

# Generated map data integrity. This is mandatory and self-contained: it reads
# only the committed generated file, so it needs no ROM, no network, and no
# upstream checkout. It proves the pinned H&S 2.0.5 mapping has not been
# hand-edited or left stale, because `--verify-digests` re-derives the mapping
# digest from the file and compares it with the digest the file records.
#
# Byte-for-byte regeneration against the pinned upstream checkout is a separate,
# explicit developer command (`--check`) and deliberately not required here.
hns_map_data_check() {
  echo "== H&S 2.0.5 generated map data integrity =="
  python3 tools/hns-map-data/generate_hns_map_data.py --verify-digests
  # The route analyzer is cited as evidence about the pinned 2.0.5 build, so its provenance boundary
  # is part of the canonical gate: these tests drive the real `verify_provenance` against synthetic
  # git repositories and pin the fail-closed contract (wrong revision, modified or deleted read
  # source, non-git directory) with no upstream checkout, ROM or network.
  python3 -m unittest discover -s tools/hns-map-data -p 'test_hns_route.py' -t tools/hns-map-data -v
}

# Unbound exact-ROM species table (issue #26). Mandatory and ROM-free: `--verify` reads only the
# committed generated Kotlin table, checks its ROM/table pins, structure, form-class counts and
# mapping digest, and requires it to be byte-for-byte generator output. Regeneration needs the
# owner's private ROM and is a developer-only command (tools/unbound-data-pack/README.md).
unbound_data_pack_check() {
  echo "== Unbound generated species table integrity =="
  python3 tools/unbound-data-pack/generate_unbound_species.py --verify
  python3 tools/unbound-data-pack/generate_unbound_names.py --verify
  python3 tools/unbound-data-pack/generate_unbound_move_powers.py --verify
  python3 tools/unbound-data-pack/generate_unbound_map_data.py --verify
  (cd tools/unbound-data-pack && python3 -m unittest -v)
}

# Vanilla Gen III golden-fixture verification. Mandatory and self-contained:
# it re-derives every committed expected roll from the independent Generation III
# oracle (tools/calc-goldens/gen3_reference.py) and fails closed when a committed
# golden, the exact engine request, or a bundled FireRed/Emerald profile hash
# drifts. It needs no ROM, no network, and no emulator. The SAME fixture file is
# executed by the shipped engine in calc_test() and driven through the production
# boundary by the Kotlin suite.
calc_goldens_check() {
  echo "== vanilla FireRed/Emerald golden matrix (independent oracle) =="
  python3 tools/calc-goldens/verify_goldens.py
  python3 tools/calc-goldens/test_audit_vanilla_layout.py
  # ROM-free verdict/mutation tests only; runtime replay remains developer-only.
  python3 tools/vanilla-runtime-probe/test_probe.py
  # The Generation III move table the vanilla Doubles spread gate rests on. Self-contained: it
  # re-parses the committed artifact and checks it is internally consistent with the pinned source's
  # schema, and the host calculator suite proves it against the engine over the whole move list.
  echo "== Generation III move-target table =="
  python3 tools/calc-goldens/verify_move_targets.py
}

# H&S data-pack generator tests. Mandatory and self-contained: they drive the
# real extraction code (extract_abilities incl. run_cpp and the table
# cross-checks) against tiny synthetic fixtures through a stub preprocessor, so
# they need no upstream checkout, no ARM toolchain, no ROM, and no network. They
# pin the fail-closed enum-parser contract: an assignment the parser cannot
# resolve (unresolved alias, parenthesized initializer, arithmetic) must raise,
# never invent a sequential ID, and the ABILITIES_COUNT_GEN* anchor pattern of
# the pinned header must resolve explicitly instead of by counter coincidence.
hns_generator_test() {
  echo "== calculator beta freeze: frozen evidence inventory hashes =="
  python3 tools/hns-move-mechanics/check_calculator_beta_freeze.py
  (cd tools/hns-move-mechanics && python3 -m unittest test_calculator_beta_freeze_check -v)
  echo "== H&S attacker-role strike stability contract =="
  python3 tools/hns-move-mechanics/generate_hns_strike_role_stability.py --check
  (cd tools/hns-move-mechanics && python3 -m unittest test_generate_hns_strike_role_stability -v)
  python3 tools/hns-move-mechanics/generate_hns_strike_hold_effect_stability.py --check
  (cd tools/hns-move-mechanics && python3 -m unittest test_generate_hns_strike_hold_effect_stability -v)
  echo "== H&S fixed-point accumulator tests =="
  node tools/calc-bundler/test_fixed_point.js
  echo "== calculator response contract and H&S operand bounds (shipped bundle) =="
  node tools/calc-bundler/test_damage_contract.js
  echo "== Expansion Tier-B UQ4.12 calculator tests =="
  node tools/calc-bundler/test_expansion_tierb.js
  echo "== H&S runtime-layout and release-phase evidence tests =="
  (cd tools/hns-layout && python3 -m unittest test_hns_live_layout -v)
  echo "== H&S data-pack generator tests =="
  (cd tools/hns-data-pack && python3 -m unittest test_generate_hns_data_pack test_generate_hns_evolutions -v)
  echo "== H&S type-system generator tests =="
  (cd tools/hns-type-system && python3 -m unittest test_generate_hns_type_system -v)
  echo "== H&S item-catalogue generator tests =="
  (cd tools/hns-items && python3 -m unittest test_generate_hns_items -v)
  echo "== H&S item capability audit checker tests =="
  (cd tools/hns-items && python3 -m unittest test_generate_hns_item_audit -v)
  echo "== H&S move-effect generator tests =="
  (cd tools/hns-move-mechanics && python3 -m unittest test_generate_hns_move_effects -v)
  echo "== H&S field-status audit generator tests =="
  (cd tools/hns-field-status && python3 -m unittest test_generate_hns_field_status -v)
  # The issue #84 census' pinned trainer-source reader. Self-contained: it drives the real reader
  # against synthetic fixtures in the pinned source's own shapes, so it needs no upstream checkout
  # and pins the fail-closed contract (an unknown trainer or party field, a party pool or
  # party-order AI flag, a partySize/party mismatch, an unresolvable species/item/move symbol, a
  # non-constant initializer or a stray preprocessor directive must raise, never be skipped).
  echo "== H&S Group E closure reconciliation =="
  python3 tools/hns-group-e/generate_closure.py --check
  (cd tools/hns-group-e && python3 -m unittest test_closure -v)
  echo "== H&S trainer census source-reader tests =="
  (cd tools/hns-calc-census && python3 -m unittest test_hns_trainer_source -v)
}

# Locate the ARM preprocessor the data-pack generator drives. Fail-closed: the
# source validation job refuses to run its data-pack verification without one
# instead of silently skipping it.
find_hns_cpp() {
  if [ -n "${ARM_CPP:-}" ] && [ -x "${ARM_CPP}" ]; then
    printf '%s\n' "$ARM_CPP"
    return 0
  fi
  if command -v arm-none-eabi-cpp >/dev/null 2>&1; then
    command -v arm-none-eabi-cpp
    return 0
  fi
  local candidate
  for candidate in \
    /opt/devkitpro/devkitARM/bin/arm-none-eabi-cpp \
    /usr/bin/arm-none-eabi-cpp \
    "$HOME"/opt/*/bin/arm-none-eabi-cpp \
    "$HOME"/devkit*/devkitARM/bin/arm-none-eabi-cpp \
    /opt/*/bin/arm-none-eabi-cpp; do
    if [ -x "$candidate" ]; then
      printf '%s\n' "$candidate"
      return 0
    fi
  done
  return 1
}

# The QuickJS damage calculator is production code: the same js_calc_engine.c
# and the same committed bundle (app/src/main/assets/calc_bundle.js) the APK
# ships. Compiling it for the host against the pinned QuickJS sources lets the
# canonical gate EXECUTE damage calculations instead of only compiling them for
# Android. This is a third, separate suite (the reader runner is
# native/build/test_runner, the evidence harness is
# native/build/runtime_battle_probe_selftest): its fixture expectations are the
# independently derived Gen III goldens documented in
# native/tests/test_js_calc.c and docs/QUICKJS_CALCULATOR_TESTS.md.
#
# Sources, defines, and link libraries mirror app/src/main/cpp/CMakeLists.txt so
# host and Android compile the same engine from the same pinned dependency.
calc_suites=(test_js_calc test_js_calc_gen12 test_js_calc_gen45 test_js_calc_modern test_js_calc_all_rulesets)
calc_test() {
  echo "== QuickJS damage calculator suite (host) =="
  local cc
  cc="$(find_cc)"
  if [ -z "$cc" ]; then
    echo "error: no host C compiler (gcc or clang) found; the calculator suite is required" >&2
    return 1
  fi

  # The calculator links QuickJS, so the pinned submodule must be initialized
  # and verified at the recorded commit BEFORE compiling. A fresh checkout can
  # therefore run `./ci.sh test` without `./ci.sh build` as a setup step.
  init_submodules

  # Compile the production engine once for all five host binaries.
  mkdir -p native/build
  local flags=(-O2 -std=c11 -Wall -Wextra -D_GNU_SOURCE -DCONFIG_VERSION='"2024-01-13"'
               -DCONFIG_BIGNUM -fno-strict-aliasing -I native/include -I native/quickjs)
  local objects=() src obj suite
  for src in native/quickjs/{quickjs,libregexp,libunicode,dtoa}.c native/src/js_calc_engine.c; do
    obj="native/build/${src##*/}.o"
    "$cc" "${flags[@]}" -c "$src" -o "$obj"
    objects+=("$obj")
  done

  for suite in "${calc_suites[@]}"; do
    echo "== QuickJS $suite (host) =="
    "$cc" "${flags[@]}" "native/tests/$suite.c" "${objects[@]}" -lm -ldl -lpthread -o "native/build/$suite"
    "./native/build/$suite"
  done
  node tools/calc-bundler/test_gen12_calc.js
  node tools/calc-bundler/test_gen45_calc.js
  node tools/calc-bundler/test_champions_and_gen69.js

  echo "== QuickJS calculator fuzz corpus (fixed seeds) =="
  "$cc" -O2 -std=c11 \
    -D_GNU_SOURCE \
    -DCONFIG_VERSION='"2024-01-13"' \
    -DCONFIG_BIGNUM \
    -DDUALDEX_FUZZ_JS \
    -fno-strict-aliasing \
    -I native/include \
    -I native/quickjs \
    native/quickjs/quickjs.c \
    native/quickjs/libregexp.c \
    native/quickjs/libunicode.c \
    native/quickjs/dtoa.c \
    native/src/js_calc_engine.c \
    native/src/pokemon_reader.c \
    native/src/rowe_raw_decoder.c \
    native/src/pokemon_text.c \
    native/src/gba_memory_map.c \
    native/tests/test_native_fuzz_corpus.c \
    -lm -ldl -lpthread \
    -o native/build/test_native_fuzz_corpus_js
  ./native/build/test_native_fuzz_corpus_js js
}

# Every ROM-free native suite that `test` runs (reader, GB/GBC, memory safety, RetroAchievements
# bridge, calculator goldens, damage oracle, runtime tracker selftests) plus the fuzz corpus with the
# real QuickJS engine, under AddressSanitizer, UndefinedBehaviorSanitizer and LeakSanitizer. Nothing
# is suppressed and the first report aborts. Objects are compiled once and shared; builds and suites
# run in parallel, at most one per CPU, and each suite's log is printed whole.
sanitize_all() {
  echo "== native suites + fuzz corpus under ASan/UBSan/LSan =="
  local cc
  cc="$(find_cc)"
  if [ -z "$cc" ]; then
    echo "error: no host C compiler (gcc or clang) found; the sanitizer gate is required" >&2
    return 1
  fi
  init_submodules

  local out=native/build/sanitize
  local san=(-O1 -g -fno-omit-frame-pointer -fsanitize=address,undefined -fno-sanitize-recover=all)
  local own=("${san[@]}" -std=c11 -D_GNU_SOURCE -Wall -Wextra -I native/include -I native/tests)
  local js=(-DCONFIG_VERSION='"2024-01-13"' -DCONFIG_BIGNUM -fno-strict-aliasing)
  local rc=(-DRC_CLIENT_SUPPORTS_HASH -I native/rcheevos/include)
  rm -rf "$out"
  mkdir -p "$out/rcheevos"

  local pids=() pid src limit
  limit="${JOBS:-$(nproc)}"
  [[ "$limit" =~ ^[1-9][0-9]*$ ]] || { echo "invalid JOBS: $limit" >&2; return 1; }
  sanitize_spawn() {
    while [ "$(jobs -rp | wc -l)" -ge "$limit" ]; do wait -n || true; done # Status is read below.
    "$@" & pids+=("$!")
  }
  for src in quickjs libregexp libunicode dtoa; do
    sanitize_spawn "$cc" "${san[@]}" -std=c11 -D_GNU_SOURCE "${js[@]}" -w -I native/quickjs \
      -c "native/quickjs/$src.c" -o "$out/$src.o"
  done
  for src in native/rcheevos/src/*.c native/rcheevos/src/{rapi,rcheevos,rhash}/*.c; do
    sanitize_spawn "$cc" "${san[@]}" -std=c11 -D_GNU_SOURCE "${rc[@]}" -w \
      -c "$src" -o "$out/rcheevos/$(basename "$src" .c).o"
  done
  local nds=(nds_crypto nds_gen4_reader nds_gen5_reader nds_wire)
  for src in pokemon_reader rowe_raw_decoder pokemon_text gba_memory_map "${nds[@]}" gb_gen1_reader \
      gbc_gen2_reader libretro_core_options libretro_rtc libretro_host; do
    sanitize_spawn "$cc" "${own[@]}" -Werror -c "native/src/$src.c" -o "$out/$src.o"
  done
  sanitize_spawn "$cc" "${own[@]}" "${rc[@]}" -Werror -c native/src/ra_bridge.c -o "$out/ra_bridge.o"
  sanitize_spawn "$cc" "${own[@]}" "${js[@]}" -isystem native/quickjs \
    -c native/src/js_calc_engine.c -o "$out/js_calc_engine.o"
  for src in memory_fixture rowe_identity_adapter test_pokemon_reader test_memory_fixture \
      test_rowe_raw_decoder test_rowe_identity_adapter test_native_memory_safety \
      test_gb_gbc_readers test_nds_readers state_dump_replay test_core_options_rtc test_ra_bridge "${calc_suites[@]}" \
      test_hns_damage_oracle test_native_fuzz_corpus; do
    sanitize_spawn "$cc" "${own[@]}" "${rc[@]}" -DDUALDEX_FUZZ_JS -DDUALDEX_WRAP_MALLOC \
      -c "native/tests/$src.c" -o "$out/$src.o"
  done
  sanitize_spawn "$cc" "${own[@]}" -c tools/hns-runtime-probe/runtime_battle_probe.c \
    -o "$out/runtime_battle_probe.o"
  local failed=0
  for pid in "${pids[@]}"; do wait "$pid" || failed=1; done
  if [ "$failed" -ne 0 ]; then
    echo "error: a sanitizer build step failed" >&2
    return 1
  fi

  local reader=(pokemon_reader rowe_raw_decoder pokemon_text gba_memory_map)
  local host=(libretro_core_options libretro_rtc libretro_host)
  local engine=(js_calc_engine quickjs libregexp libunicode dtoa)
  local rcheevos=()
  for src in "$out"/rcheevos/*.o; do rcheevos+=("rcheevos/$(basename "$src" .o)"); done
  local suites=()
  pids=()
  sanitize_run() { # name, then the program arguments, `--` and the objects it links besides its own
    local name="$1" object arguments=() objects=() link=(-lm -ldl -lpthread)
    [ "$name" != test_ra_bridge ] || link+=(-Wl,--wrap=malloc) # Its allocation failure injection.
    shift
    while [ "$1" != "--" ]; do arguments+=("$1"); shift; done
    shift
    for object in "$name" "$@"; do objects+=("$out/$object.o"); done
    "$cc" "${san[@]}" "${objects[@]}" "${link[@]}" -o "$out/$name" || return 1
    export ASAN_OPTIONS=detect_leaks=1 UBSAN_OPTIONS=print_stacktrace=1
    if [ "$name" = state_dump_replay ]; then
      python3 tools/gamedata/state_dump.py --check --replay "$out/$name"
    else
      "./$out/$name" "${arguments[@]}"
    fi
  }
  sanitize_suite() {
    suites+=("$1")
    sanitize_spawn sanitize_run "$@" >"$out/$1.log" 2>&1
  }
  local suite
  for suite in "${calc_suites[@]}"; do
    sanitize_suite "$suite" -- "${engine[@]}"
  done
  sanitize_suite test_hns_damage_oracle -- "${engine[@]}"
  sanitize_suite test_native_fuzz_corpus -- "${reader[@]}" "${engine[@]}"
  sanitize_suite test_pokemon_reader -- "${reader[@]}"
  sanitize_suite test_memory_fixture -- "${reader[@]}" memory_fixture
  sanitize_suite state_dump_replay -- "${reader[@]}" memory_fixture
  sanitize_suite test_nds_readers -- "${nds[@]}"
  sanitize_suite test_rowe_raw_decoder -- "${reader[@]}" memory_fixture
  sanitize_suite test_rowe_identity_adapter -- rowe_raw_decoder rowe_identity_adapter
  sanitize_suite test_native_memory_safety -- "${reader[@]}" "${host[@]}"
  sanitize_suite test_gb_gbc_readers -- gb_gen1_reader gbc_gen2_reader
  sanitize_suite test_core_options_rtc -- libretro_core_options libretro_rtc
  sanitize_suite test_ra_bridge -- gba_memory_map ra_bridge "${rcheevos[@]}"
  sanitize_suite runtime_battle_probe --selftest -- "${reader[@]}" "${host[@]}"
  local i status
  for i in "${!suites[@]}"; do
    status=0
    wait "${pids[$i]}" || status=$?
    echo "-- ${suites[$i]}"
    cat "$out/${suites[$i]}.log"
    if [ "$status" -ne 0 ]; then
      echo "error: ${suites[$i]} failed under sanitizers (exit $status)" >&2
      failed=1
    fi
  done
  [ "$failed" -eq 0 ] || return 1
  echo "== sanitize-all: ${#suites[@]} suites clean =="
}

# H&S 2.0.5 differential damage oracle (issue #90). ROM-free and upstream-free: the committed golden
# corpus (tools/hns-damage-oracle/corpus.json) was generated from the pinned H&S battle engine by the
# oracle's developer-only `regenerate` command. Here it is only READ: its schema, provenance,
# staleness against the scenario matrix and the existing hand-derived/ROM-observed fixture
# cross-references are checked, and then every scenario is executed through the shipped QuickJS
# calculator (same engine, bundle and compile flags as calc_test) comparing all 16 rolls exactly.
hns_damage_oracle_test() {
  echo "== H&S differential damage oracle: tool tests and corpus check =="
  (cd tools/hns-damage-oracle && python3 -m unittest test_hns_damage_oracle -v)
  python3 tools/hns-damage-oracle/generate_hns_damage_oracle.py check
  python3 tools/hns-damage-oracle/semi_invulnerable_evidence.py check
  python3 tools/hns-damage-oracle/belch_evidence.py check
  python3 tools/hns-damage-oracle/rapid_spin_evidence.py check
  (cd tools/hns-damage-oracle && python3 -m unittest test_rapid_spin_evidence_check -v)
  python3 tools/hns-damage-oracle/post_beta_evidence.py check
  (cd tools/hns-damage-oracle && python3 -m unittest test_post_beta_evidence -v)
  python3 tools/hns-damage-oracle/fixed_damage_evidence.py check
  (cd tools/hns-damage-oracle && python3 -m unittest test_fixed_damage_evidence -v)
  python3 tools/hns-damage-oracle/move_power_evidence.py check
  (cd tools/hns-damage-oracle && python3 -m unittest test_move_power_evidence -v)
  echo "== H&S differential damage oracle: shipped calculator vs pinned engine =="
  local cc
  cc="$(find_cc)"
  if [ -z "$cc" ]; then
    echo "error: no host C compiler found; the differential oracle suite is required" >&2
    return 1
  fi
  init_submodules
  mkdir -p native/build
  "$cc" -O2 -std=c11 \
    -D_GNU_SOURCE \
    -DCONFIG_VERSION='"2024-01-13"' \
    -DCONFIG_BIGNUM \
    -fno-strict-aliasing \
    -I native/include \
    -I native/quickjs \
    native/quickjs/quickjs.c \
    native/quickjs/libregexp.c \
    native/quickjs/libunicode.c \
    native/quickjs/dtoa.c \
    native/src/js_calc_engine.c \
    native/tests/test_hns_damage_oracle.c \
    -lm -ldl -lpthread \
    -o native/build/test_hns_damage_oracle
  ./native/build/test_hns_damage_oracle
}

unbound_damage_oracle_test() {
  echo "== Unbound host damage oracle: integrity, tool tests and JS parity =="
  python3 tools/unbound-damage-oracle/oracle.py
  (cd tools/unbound-damage-oracle && python3 -m unittest discover -p 'test_*.py' -v)
  node tools/unbound-damage-oracle/test_js_parity.js
}

gradle_test() {
  python3 tools/ci/check_hns_coverage_release.py
  echo "== gradle unit tests (self-contained: no ROM, no network) =="
  local census_args=()
  case "${DUALDEX_CENSUS_GENERATE:-false}" in
    false) ;;
    true) census_args+=("-Pdualdex.census.generate=true") ;;
    *) echo "error: DUALDEX_CENSUS_GENERATE must be true or false" >&2; return 2 ;;
  esac
  case "${DUALDEX_CENSUS_FULL:-false}" in
    false) ;;
    true)
      if [[ "${DUALDEX_CENSUS_GENERATE:-false}" != "true" ]]; then
        echo "error: DUALDEX_CENSUS_FULL=true requires DUALDEX_CENSUS_GENERATE=true" >&2
        return 2
      fi
      census_args+=("-Pdualdex.census.full=true")
      ;;
    *) echo "error: DUALDEX_CENSUS_FULL must be true or false" >&2; return 2 ;;
  esac
  # :core-domain is a plain JVM module, so its test task is `test`, not `testDebugUnitTest`.
  ./gradlew :core-domain:test :core-calc:testDebugUnitTest :app-champions:testDebugUnitTest \
    :app:testDebugUnitTest "${census_args[@]}"
  if [[ "${DUALDEX_CENSUS_GENERATE:-false}" == "true" ]]; then
    python3 tools/hns-calc-census/report_fixed_two_coverage.py
    python3 tools/hns-calc-census/report_variable_multi_hit_coverage.py
    python3 tools/hns-calc-census/report_scale_shot_coverage.py
    python3 tools/hns-calc-census/report_semi_invulnerable_coverage.py --write
    python3 tools/hns-calc-census/report_belch_coverage.py --write
    python3 tools/hns-calc-census/report_rapid_spin_coverage.py --write
  else
    python3 tools/hns-calc-census/report_fixed_two_coverage.py --check
    python3 tools/hns-calc-census/report_variable_multi_hit_coverage.py --check
    python3 tools/hns-calc-census/report_scale_shot_coverage.py --check
    python3 tools/hns-calc-census/report_semi_invulnerable_coverage.py
    python3 tools/hns-calc-census/report_belch_coverage.py
    python3 tools/hns-calc-census/report_rapid_spin_coverage.py
  fi
  python3 tools/hns-calc-census/report_hit_escape_negative_control.py --check
  python3 tools/hns-calc-census/report_fixed_two_negative_control.py --check
  python3 tools/hns-calc-census/report_variable_multi_hit_negative_control.py --check
  python3 tools/hns-calc-census/check_scale_shot_negative_control.py
  python3 tools/hns-damage-oracle/repeated_strike_evidence.py check
  python3 tools/hns-damage-oracle/test_repeated_strike_evidence.py
  python3 tools/hns-damage-oracle/variable_multi_hit_evidence.py check
  python3 tools/hns-damage-oracle/scale_shot_evidence.py check
  python3 tools/hns-damage-oracle/test_scale_shot_evidence.py
  python3 tools/hns-damage-oracle/report_hit_escape_evidence.py --check
}

# Explicit source validation against the pinned Heart & Soul 2.0.5 checkout.
#
# Deliberately separate from `test`: the canonical gate must stay self-contained, so
# the upstream cross-check lives here and is run by its own CI job. This command
# FAILS when the pinned checkout is missing, unreachable or at the wrong revision --
# it never degrades to a silent skip. It needs no ROM and no emulator.
# Regenerate the pinned upstream's gitignored build-time artifacts
# (include/constants/{map_groups,layouts,map_event_ids,region_map_sections}.h,
# src/data/{map_group_count,tutor_moves}.h and
# src/data/pokemon/teachable_learnsets.h) in place within $HNS_UPSTREAM_DIR,
# using upstream's own committed tools from upstream's own committed JSON
# sources. $1 = host C++ compiler binary, $2 = provisioning output directory.
#
# Every required operation propagates failure explicitly. Callers invoke this
# in contexts where bash suppresses errexit for the whole command list (`if !`,
# `||` chains); an inner `set -e` does NOT re-enable errexit there, so a plain
# `set -e` block would silently ignore an early failure whenever a later
# command succeeded (e.g. a dev checkout with pre-existing generated headers).
# Do not replace the explicit `|| exit 1` propagation with set -e.
regen_upstream_headers() {
  local cc_bin="$1" prov_build="$2"
  local upstream="${HNS_UPSTREAM_DIR:?HNS_UPSTREAM_DIR must be set}"
  (
    cd "$upstream" || exit 1
    for required in \
      tools/mapjson/mapjson.cpp tools/mapjson/json11.cpp \
      tools/jsonproc/jsonproc.cpp tools/jsonproc/inja.hpp \
      tools/learnset_helpers/make_tutors.py \
      tools/learnset_helpers/make_teaching_types.py \
      tools/learnset_helpers/make_teachables.py \
      src/data/pokemon/all_learnables.json \
      src/data/pokemon/special_movesets.json \
      data/maps/map_groups.json data/layouts/layouts.json \
      src/data/region_map/region_map_sections.json \
      src/data/region_map/region_map_sections.constants.json.txt; do
      if [ ! -e "$required" ]; then
        echo "error: $required missing from pinned upstream checkout; it is required" >&2
        echo "       to generate the build-time headers the source validation preprocesses" >&2
        exit 1
      fi
    done
    "$cc_bin" -O2 -std=c++17 -w -I tools/jsonproc tools/jsonproc/jsonproc.cpp \
      -o "$prov_build/jsonproc" || exit 1
    "$cc_bin" -O2 -std=c++17 -w tools/mapjson/json11.cpp tools/mapjson/mapjson.cpp \
      -o "$prov_build/mapjson" || exit 1
    "$prov_build/mapjson" groups hns data/maps/map_groups.json data/maps/*/*.json \
      data/maps include/constants || exit 1
    "$prov_build/mapjson" layouts hns data/layouts/layouts.json data/layouts include/constants || exit 1
    "$prov_build/mapjson" event_constants emerald data/maps/*/*.json \
      include/constants/map_event_ids.h || exit 1
    "$prov_build/jsonproc" src/data/region_map/region_map_sections.json \
      src/data/region_map/region_map_sections.constants.json.txt \
      include/constants/region_map_sections.h || exit 1
    python3 tools/learnset_helpers/make_tutors.py "$prov_build/all_tutors.json" || exit 1
    python3 tools/learnset_helpers/make_teaching_types.py \
      "$prov_build/all_teaching_types.json" || exit 1
    python3 tools/learnset_helpers/make_teachables.py --build POKEMON_HNS \
      "$prov_build" || exit 1
  )
}

source_check() {
  echo "== H&S 2.0.5 source validation against the pinned upstream checkout =="
  local upstream="${HNS_UPSTREAM_DIR:-}"
  if [ -z "$upstream" ]; then
    for candidate in "upstream-hns/pokehns-expansion" "../upstream-hns/pokehns-expansion"; do
      if [ -f "$candidate/data/maps/map_groups.json" ]; then
        upstream="$candidate"
        break
      fi
    done
  fi
  if [ -z "$upstream" ]; then
    echo "error: pinned Heart & Soul upstream checkout not found; set HNS_UPSTREAM_DIR" >&2
    echo "       (a checkout of 1f42b74dff0e9fe942419845d040663dd829a973 / Release-v2.0.5 is required)" >&2
    return 1
  fi
  export HNS_UPSTREAM_DIR="$upstream"
  python3 tools/hns-group-e/generate_closure.py --check --upstream-dir "$upstream"

  # 1. The generated table must regenerate byte-for-byte from the pinned source.
  python3 tools/hns-map-data/generate_hns_map_data.py \
    --upstream-dir "$upstream" --check

  # 1b. The committed cross-region inventory must match what the analyzer derives from the pinned
  #     source -- the functional/dead classification, and the script-warp candidate list with its
  #     file and line references. The analyzer verifies the checkout revision and the cleanliness of
  #     every path it reads before producing any of it, and this check also fails when an edge it
  #     could not decide has no verdict in the manual audit section. Without this, the committed
  #     table could drift from the source it claims to describe while the tool kept working.
  python3 tools/hns-map-data/hns_route.py \
    --upstream-dir "$upstream" inventory \
    --check tools/hns-runtime-probe/evidence/hns-cross-region-inventory.json \
    --check-embedded tools/hns-runtime-probe/evidence/location-runtime-evidence.json

  # 1c. The analyzer's metatile/warp model must match the pinned engine sources. The self-contained
  #     `test` target skips BehaviourModelTest for lack of a checkout, so this is where it runs. It
  #     fails rather than skips when HNS_UPSTREAM_DIR (exported above) is unusable.
  HNS_UPSTREAM_DIR="$upstream" python3 -m unittest discover \
    -s tools/hns-map-data -p 'test_hns_route.py' -t tools/hns-map-data -v

  # 2. The committed Kotlin data pack (species, moves, AND the ability catalogue
  #    with its per-species slot declarations) must regenerate byte-for-byte from
  #    the pinned source. This is the check that actually compares the committed
  #    ability catalogue against upstream; it needs the ARM preprocessor the
  #    generator drives, so locate it fail-closed rather than skipping silently.
  local cpp_bin
  if ! cpp_bin="$(find_hns_cpp)"; then
    echo "error: arm-none-eabi-cpp not found; the data-pack verification is required." >&2
    echo "       Install gcc-arm-none-eabi (or devkitARM) or set ARM_CPP." >&2
    return 1
  fi
  # Materialize the pinned upstream's generated headers. The gitignored build
  # artifacts included by the preprocessed sources (include/constants/{
  # map_groups,layouts,map_event_ids,region_map_sections}.h and src/data/{
  # map_group_count,tutor_moves}.h plus src/data/pokemon/teachable_learnsets.h)
  # are produced by the upstream build's own committed tools from committed JSON
  # sources within the checkout: tools/mapjson, tools/jsonproc and the
  # tools/learnset_helpers scripts. A dev checkout that has been built already
  # has them; a sparse CI checkout does not, so build the tools with the host
  # C++ compiler and regenerate exactly those files. Fail closed: refuse if the
  # sources for the tools or their JSON inputs are missing, and refuse to run if
  # generation leaves the checkout's tracked files modified. This is not faking
  # headers: it is upstream's own toolchain generating upstream's own headers
  # from upstream's own data.
  echo "== regenerating pinned upstream build-time headers (mapjson/jsonproc) =="
  local cc_bin
  cc_bin="$(command -v g++ || command -v clang++)" || {
    echo "error: no host C++ compiler (g++ or clang++) found; building mapjson/jsonproc" >&2
    echo "       to generate the pinned upstream's include/constants headers is required" >&2
    return 1
  }
  local prov_build preflight
  prov_build="$(mktemp -d)"
  preflight="$(mktemp)"
  trap 'rm -rf "$prov_build"; rm -f "$preflight"' RETURN
  if ! regen_upstream_headers "$cc_bin" "$prov_build"; then
    echo "error: regenerating the pinned upstream's build-time headers failed;" >&2
    echo "       refusing to validate against a possibly stale provisioning" >&2
    return 1
  fi
  if [ -n "$(git -C "$upstream" status --porcelain --untracked-files=no)" ]; then
    echo "error: regenerating upstream build-time headers modified tracked files in" >&2
    echo "       $upstream; refusing to validate from a dirty checkout" >&2
    return 1
  fi

  # 1b. The challenge-settings layout table must regenerate byte-for-byte from the pinned
  # source, compiled with the pinned ARM toolchain (same toolchain/flags as §10 of the
  # compatibility evidence). This is the source-check for the runtime challenge-settings
  # reader: sizeof/offsetof/bit positions for SaveBlock3.challengeSettings. It compiles the
  # pinned global.h, so it must run AFTER the build-time headers above are materialized.
  echo "== challenge-settings layout verification (pinned upstream) =="
  python3 tools/hns-layout/generate_hns_challenge_layout.py \
    --upstream-dir "$upstream" --verify

  # 1c. The live BattlePokemon layout table (current species and ability
  #     offset/width, types
  #     offset/count/width, enum domains) must regenerate byte-for-byte from the
  #     pinned source, compiled with the same pinned ARM toolchain. This is the
  #     source-check for the runtime live-battler reader; it compiles the pinned
  #     global.h, so it must run AFTER the build-time headers above are
  #     materialized.
  echo "== battle-pokemon layout verification (pinned upstream) =="
  python3 tools/hns-layout/generate_hns_battle_pokemon_layout.py \
    --upstream-dir "$upstream" --verify

  # 1c-bis. The live battle-state layout table (HP/maxHP/status1, volatile bit
  #     positions, BattleStruct event fields, gimmick active array, and the
  #     stable action-selection callback gate) must regenerate byte-for-byte
  #     from the pinned source/release symbols, compiled with the same pinned ARM toolchain.
  #     This is the source-check for the C4e live-state readers; it compiles
  #     the pinned global.h/battle.h, so it must run AFTER the build-time
  #     headers above are materialized.
  echo "== live battle-state layout verification (pinned upstream) =="
  python3 tools/hns-layout/generate_hns_live_battle_layout.py \
    --upstream-dir "$upstream" --verify

  # 1d. The H&S type-system matrix and Fairy mappings must regenerate byte-for-byte from the pinned source.
  echo "== type-system matrix and fairy mappings verification (pinned upstream) =="
  python3 tools/hns-type-system/generate_hns_type_system.py \
    --upstream-dir "$upstream" --verify

  # 1e. The exact held-item identity catalogue (enum Item + gItemsInfo) must
  #     regenerate byte-for-byte from the pinned source. This is the source-check
  #     for the H&S item domain and per-item hold effects (Gap C3); it needs the
  #     ARM preprocessor because the item table's initializers depend on the
  #     build's own config macros.
  echo "== held-item catalogue verification (pinned upstream) =="
  python3 tools/hns-items/generate_hns_items.py \
    --upstream-dir "$upstream" --cpp-bin "$cpp_bin" --verify

  # Base-species identity and CanEvolve are generated from the same pinned, preprocessed
  # gSpeciesInfo / evolution tables used by the battle engine. This is required by the
  # species-qualified Group D item predicates (Orbs, Thick Club, Eviolite, etc.).
  echo "== H&S species item-mechanics authority verification (pinned upstream) =="
  python3 tools/hns-items/generate_hns_species_mechanics.py \
    --upstream-dir "$upstream" --cpp-bin "$cpp_bin" --check

  # Fling powers, Natural Gift powers/types and type-changing item operands.
  echo "== item-move operand verification (pinned upstream) =="
  python3 tools/hns-calc-census/generate_hns_item_move_operands.py \
    --upstream-dir "$upstream" --cpp-bin "$cpp_bin" --check

  # The Evolution Readiness Advisor's H&S rules come from the same preprocessed gSpeciesInfo.
  echo "== H&S evolution table verification (pinned upstream) =="
  python3 tools/hns-data-pack/generate_hns_evolutions.py \
    --upstream-dir "$upstream" --cpp-bin "$cpp_bin" --check

  # 1f. The move-effect / ordinary-move map must regenerate byte-for-byte from the
  #     pinned source. This is the source-check for the move-mechanics capability
  #     gate (Gap C4a). It parses the raw designated initializers, so it needs no
  #     preprocessor and no config macro expansion.
  echo "== move-effect / ordinary-move map verification (pinned upstream) =="
  python3 tools/hns-move-mechanics/generate_hns_move_effects.py \
    --upstream-dir "$upstream" --verify
  python3 tools/hns-move-mechanics/test_gyro_speed_contract.py --upstream-dir "$upstream"
  python3 tools/hns-move-mechanics/test_electro_speed_contract.py --upstream-dir "$upstream"
  python3 tools/hns-move-mechanics/test_rollout_contract.py --upstream-dir "$upstream"
  python3 tools/hns-move-mechanics/test_hit_escape_contract.py --upstream-dir "$upstream"
  python3 tools/hns-move-mechanics/test_fixed_two_contract.py --upstream-dir "$upstream"
  python3 tools/hns-move-mechanics/test_variable_multi_hit_contract.py --upstream-dir "$upstream"
  python3 tools/hns-move-mechanics/test_scale_shot_contract.py --upstream-dir "$upstream"
  python3 tools/hns-move-mechanics/test_semi_invulnerable_preview_contract.py --upstream-dir "$upstream"
  python3 tools/hns-move-mechanics/test_belch_contract.py --upstream-dir "$upstream"
  python3 tools/hns-move-mechanics/test_rapid_spin_contract.py --upstream-dir "$upstream"
  python3 tools/hns-move-mechanics/generate_hns_strike_role_stability.py --upstream-dir "$upstream" --check
  python3 tools/hns-move-mechanics/generate_hns_strike_hold_effect_stability.py --upstream-dir "$upstream" --check
  python3 tools/hns-damage-oracle/fixed_damage_evidence.py check --upstream-dir "$upstream"
  python3 tools/hns-damage-oracle/move_power_evidence.py check --upstream-dir "$upstream"

  # Reviewed per-hold-effect item capability decisions must cover the exact pinned item domain,
  # every pinned HOLD_EFFECT_* reference and every literal item-identity read; the generated
  # inventory/Kotlin audit and the request-local rule evidence must match. Never inferred from a
  # grep miss: categories are reviewed input in tools/hns-items/decisions.json.
  echo "== H&S held-item capability audit verification (pinned upstream) =="
  python3 tools/hns-items/generate_hns_item_audit.py \
    --upstream-dir "$upstream" --cpp-bin "$cpp_bin" --check

  # The pinned gFieldStatuses bit table (all twelve STATUS_FIELD_* bits and STATUS_FIELD_TERRAIN_ANY)
  # must still match the reviewed audit and the generated Kotlin enum / native header; every pinned
  # field-status read must be a reviewed reference site, and every request-local field rule must be
  # reviewed, implemented in HnsFieldContextPolicy.kt and cite unchanged pinned lines.
  echo "== H&S field-status audit verification (pinned upstream) =="
  python3 tools/hns-field-status/generate_hns_field_status.py \
    --upstream-dir "$upstream" --check

  # Reviewed per-ability capability decisions must cover the exact pinned enum
  # and ability-info table. The generator never infers neutrality from a grep miss.
  echo "== H&S ability capability audit verification (pinned upstream) =="
  python3 tools/hns-abilities/generate_hns_ability_audit.py \
    --upstream-dir "$upstream" --cpp-bin "$cpp_bin" --check

  # Regression for the bootstrap's error propagation itself (this is the
  # scenario the regeneration block must guard against: a dev checkout with
  # pre-existing generated headers lets later commands succeed, so an early
  # failure is only caught if every required operation propagates explicitly).
  # Exercises the production path against the real pinned checkout: an
  # injected early compiler failure must fail the check before the data-pack
  # verification or Gradle stages, and a working compiler must regenerate all
  # provisioning artifacts. See tools/ci/test_bootstrap_fail_closed.sh.
  # Re-entry guard: the regression test itself drives source_check; the guard
  # suppresses ONLY this recursive invocation of the regression suite. It must
  # never skip the mandatory stages below (target-header preflight, data-pack
  # --verify, Kotlin upstream validation): a test-recursion flag may prevent
  # another test invocation, it must not prevent the verification this command
  # promises to perform.
  if [ -z "${DUALDEX_BOOTSTRAP_REGRESSION_ACTIVE:-}" ]; then
    echo "== source-check bootstrap fail-closed regression =="
    DUALDEX_BOOTSTRAP_REGRESSION_ACTIVE=1 \
      tools/ci/test_bootstrap_fail_closed.sh "$cc_bin" "$upstream" || return 1
  fi

  echo "  data-pack preprocessor: $cpp_bin"

  # Preflight: the ARM preprocessor must resolve the real target C-library
  # headers (<string.h> via include/global.h). A bare gcc-arm-none-eabi install
  # without libnewlib-arm-none-eabi (or devkitARM without newlib) fails exactly
  # here, so fail closed with the remedy instead of a fatal include error in the
  # middle of the generator run.
  printf '#include <string.h>\n' > "$preflight"
  if ! "$cpp_bin" -E "$preflight" >/dev/null 2>&1; then
    echo "error: $cpp_bin cannot preprocess <string.h>; install the target C-library" >&2
    echo "       headers (e.g. libnewlib-arm-none-eabi on Ubuntu, or devkitARM's newlib)" >&2
    echo "       or point ARM_CPP at a toolchain that resolves them." >&2
    return 1
  fi
  rm -f "$preflight"

  python3 tools/hns-data-pack/generate_hns_data_pack.py \
    --upstream-dir "$upstream" --cpp-bin "$cpp_bin" --verify

  # 2b. The committed issue #84 trainer census inventory must re-derive byte-for-byte from the
  #     pinned trainer source. It is the input the Kotlin census decides every policy request
  #     from, so a drift here would silently change what the committed census report measures.
  #     It reads `src/data/trainers.h` plus the same preprocessed species/ability/move/item
  #     tables the generators above use, so it runs after they have been verified.
  echo "== H&S trainer census inventory verification (pinned upstream) =="
  python3 tools/hns-calc-census/generate_hns_trainer_census.py \
    --upstream-dir "$upstream" --cpp-bin "$cpp_bin" --check

  # 3. The Kotlin tests must re-derive the mapping from that source independently,
  #    and must fail (not skip) if it is missing or wrong. The issue #84 census runs here too:
  #    it derives the census from the (now re-verified) inventory and fails when the committed
  #    `tools/hns-calc-census/census.json.gz` or `docs/HNS_CALC_CENSUS.md` is stale.
  ./gradlew :app:testDebugUnitTest -Pdualdex.hns.upstreamCheck=true
}

native_core_packaging_check() {
  echo "== mGBA native core packaging guard =="
  python3 tools/ci/check_native_core_packaging.py
  python3 -m unittest discover -s tools/ci -p 'test_check_native_core_packaging.py' -v
}

community_manifest_check() {
  echo "== community manifest validator tests =="
  python3 tools/ci/test_validate_community_manifest.py -v
}

proguard_jni_check() {
  echo "== R8/ProGuard JNI keep-rule guard =="
  python3 tools/ci/check_proguard_jni_rules.py
  python3 tools/ci/test_check_proguard_jni_rules.py -v
  python3 tools/ci/test_check_apk_assets_audit.py -v
}

a11y_check() {
  echo "== companion UI accessibility invariants =="
  python3 tools/ci/check_a11y_invariants.py
  python3 -m unittest discover -s tools/ci -p 'test_check_a11y_invariants.py' -v
}

# Module boundaries of docs/PACKAGING_SPLIT_PREP.md: :core-domain stays Android-free and
# :app-champions stays Play-clean. Source-level only; champions_build also verifies the APK.
module_split_check() {
  echo "== module split guards: pure core-domain, Play-clean app-champions =="
  python3 tools/ci/check_core_domain_pure.py
  python3 tools/ci/test_check_core_domain_pure.py -v
  python3 tools/ci/check_champions_play_clean.py
  python3 tools/ci/test_check_champions_play_clean.py -v
}

champions_build() {
  echo "== gradle :app-champions:assembleDebug =="
  local apk=app-champions/build/outputs/apk/debug/app-champions-debug.apk
  init_submodules
  ./gradlew :app-champions:assembleDebug
  python3 tools/ci/check_champions_play_clean.py --apk "$apk"
  python3 tools/ci/check_apk_assets_audit.py --apk "$apk"
}

gradle_build() {
  native_core_packaging_check
  echo "== gradle assembleDebug =="
  init_submodules
  ./gradlew :app:assembleDebug
  python3 tools/ci/check_native_core_packaging.py --apk app/build/outputs/apk/debug/app-debug.apk
  python3 tools/ci/check_apk_assets_audit.py --apk app/build/outputs/apk/debug/app-debug.apk
  champions_build
}

gradle_release() {
  echo "== gradle assembleRelease (production signing required) =="
  init_submodules
  ./gradlew :app:assembleRelease
}

# Dispatch only when ci.sh is executed. When it is sourced as a library (e.g.
# by tools/ci/test_bootstrap_fail_closed.sh, which drives source_check and
# regen_upstream_headers directly), the command vocabulary must not run.
if [[ "${BASH_SOURCE[0]}" == "$0" ]]; then
case "${1:-all}" in
  test)         native_core_packaging_check; proguard_jni_check; community_manifest_check; a11y_check; module_split_check; native_test; fixture_test; tracker_selftest; calc_test; hns_damage_oracle_test; unbound_damage_oracle_test; calc_goldens_check; hns_map_data_check; unbound_data_pack_check; hns_generator_test; gradle_test ;;
  coverage-test) python3 tools/ci/check_hns_coverage_release.py; ./gradlew :app:testDebugUnitTest --tests "com.dualdex.coverage.HnsCoverageTest" --tests "com.dualdex.battle.BattleConsoleTest.battleCoverage*" ;;
  fixture-test) fixture_test ;;
  rowe-test)    rowe_raw_test ;;
  rowe-sanitize) rowe_raw_test -O1 -g -fno-omit-frame-pointer -fsanitize=address,undefined -fno-sanitize-recover=all ;;
  sanitize-all) sanitize_all ;;
  a11y-check)   a11y_check ;;
  source-check) source_check ;;
  champions-build) module_split_check; champions_build ;;
  build)        gradle_build ;;
  all)          native_core_packaging_check; proguard_jni_check; community_manifest_check; a11y_check; module_split_check; native_test; fixture_test; tracker_selftest; calc_test; hns_damage_oracle_test; unbound_damage_oracle_test; calc_goldens_check; hns_map_data_check; unbound_data_pack_check; hns_generator_test; gradle_test; gradle_build ;;
  release)      gradle_release ;;
  *)            echo "usage: $0 [test|fixture-test|rowe-test|rowe-sanitize|sanitize-all|a11y-check|coverage-test|source-check|champions-build|build|all|release]" >&2; exit 2 ;;
esac
fi
