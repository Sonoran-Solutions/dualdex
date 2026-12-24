#!/usr/bin/env bash
# Reproducible NDK r27c cross-compile of the melonDS DS libretro core (GPL-3.0-or-later).
#
#   tools/build_melondsds_android.sh --work-dir DIR [--out-dir DIR] [--abi ABI]... [--jobs N]
#
# Fetches melonDS DS and every one of its dependencies at a pinned commit into --work-dir (which
# must be outside this git checkout), builds one shared library per ABI, and writes
#   <out-dir>/<abi>/libmelondsds_libretro.so            jniLibs input (no debug sections)
#   <out-dir>/<abi>/libmelondsds_libretro.stripped.so   what AGP packages (llvm-strip --strip-unneeded)
#   <out-dir>/SHA256SUMS
# It never writes into app/src/main/jniLibs; copy the libraries and update the pins by hand as
# described in docs/MELONDS_CORE_PROVENANCE.md.
set -euo pipefail

readonly NDK_VERSION="27.2.12479018"
readonly CMAKE_SDK_VERSION="3.22.1"
readonly ANDROID_API="28"   # app minSdk
readonly CORE_URL="https://github.com/JesseTG/melonds-ds"
readonly CORE_COMMIT="f394adbacb5722ee97c1b37c8064da9a25818310"   # tag v1.4.0
readonly CORE_TAG="v1.4.0"

# FetchContent name | repository | commit. Upstream pins several of these by tag or branch
# (melonDS itself by branch jtg/fix-uninitialized-opengl), which can move; these cannot.
readonly DEPS=(
  "melonds|https://github.com/JesseTG/melonDS|16f127dbb587a73371827ce79689c5d237c4b59b"
  "libretro-common|https://github.com/libretro/libretro-common|fa8a1b572a444fcb552007019f8caf68281108aa"
  "embed-binaries|https://github.com/andoalon/embed-binaries|078b62beba97e8192c99bfb16d5e17220cfc7598"
  "glm|https://github.com/g-truc/glm|6f14f4792a0cde5d0cf2c910506724d61cb95834"
  "libslirp|https://github.com/JesseTG/libslirp-mirror|e61dbd459c8c06607b3a84694489427e8ec60f17"
  "pntr|https://github.com/robloach/pntr|a47fe167703b0ac3bfad00785b20b0dce6712509"
  "fmt|https://github.com/fmtlib/fmt|1be298e1bd68957e4cd352e1f676f00e07dcfb57"
  "yamc|https://github.com/yohhoy/yamc|4e015a7e8eb0d61c34e6928676c8c78881a72d73"
  "span-lite|https://github.com/martinmoene/span-lite|f63fe2974943b5f555b928b10d910e457fbb93d4"
  "date|https://github.com/HowardHinnant/date|179a6b921ccd6179b5b04dce812a89f71a51b4df"
  "zlib|https://github.com/madler/zlib|da607da739fa6047df13e66a2af6b8bec7c2a498"
)

die() { echo "build_melondsds_android: $*" >&2; exit 1; }

work_dir="" out_dir="" jobs="$(nproc)" abis=()
while [[ $# -gt 0 ]]; do
  case "$1" in
    --work-dir) work_dir="${2:?}"; shift 2 ;;
    --out-dir) out_dir="${2:?}"; shift 2 ;;
    --abi) abis+=("${2:?}"); shift 2 ;;
    --jobs) jobs="${2:?}"; shift 2 ;;
    -h|--help) sed -n '2,13p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
    *) die "unknown argument: $1" ;;
  esac
done
[[ -n "$work_dir" ]] || die "--work-dir is required"
[[ ${#abis[@]} -gt 0 ]] || abis=(arm64-v8a x86_64)
for abi in "${abis[@]}"; do
  [[ "$abi" == arm64-v8a || "$abi" == x86_64 ]] || die "unsupported ABI: $abi"
done

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd -P)"
mkdir -p "$work_dir"; work_dir="$(cd "$work_dir" && pwd -P)"
out_dir="${out_dir:-$work_dir/out}"; mkdir -p "$out_dir"; out_dir="$(cd "$out_dir" && pwd -P)"
for dir in "$work_dir" "$out_dir"; do
  [[ "$dir/" != "$repo_root/"* ]] || die "$dir is inside the DualDex checkout; use a scratch directory"
done

sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}"
ndk="${ANDROID_NDK_HOME:-$sdk/ndk/$NDK_VERSION}"
grep -q "^Pkg.Revision *= *${NDK_VERSION}\$" "$ndk/source.properties" 2>/dev/null \
  || die "NDK $NDK_VERSION (r27c) not found at $ndk"
cmake_bin="$sdk/cmake/$CMAKE_SDK_VERSION/bin"
[[ -x "$cmake_bin/cmake" && -x "$cmake_bin/ninja" ]] || die "SDK CMake $CMAKE_SDK_VERSION not found at $cmake_bin"
strip_tool="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip"

# fetch DIR URL COMMIT: check out exactly COMMIT, reusing a clean earlier checkout.
fetch() {
  local dir="$1" url="$2" commit="$3"
  if [[ ! -d "$dir/.git" ]]; then
    git init -q "$dir"
    git -C "$dir" remote add origin "$url"
  fi
  if [[ "$(git -C "$dir" rev-parse -q --verify HEAD || true)" != "$commit" ]]; then
    git -C "$dir" fetch -q --depth 1 origin "$commit"
    git -C "$dir" -c advice.detachedHead=false checkout -q --force "$commit"
  fi
  [[ "$(git -C "$dir" rev-parse HEAD)" == "$commit" ]] || die "$url did not resolve to $commit"
  [[ -z "$(git -C "$dir" status --porcelain)" ]] || die "$dir has local modifications"
}

src="$work_dir/core"
fetch "$src" "$CORE_URL" "$CORE_COMMIT"
git -C "$src" tag -f "$CORE_TAG" "$CORE_COMMIT" >/dev/null   # upstream embeds `git describe`
for dep in "${DEPS[@]}"; do
  IFS='|' read -r name url commit <<<"$dep"
  fetch "$work_dir/deps/$name-src" "$url" "$commit"
done

SOURCE_DATE_EPOCH="$(git -C "$src" log -1 --format=%ct)"
export SOURCE_DATE_EPOCH LC_ALL=C TZ=UTC

for abi in "${abis[@]}"; do
  build="$work_dir/build-$abi"
  rm -rf "$build"
  mkdir -p "$build/_deps"
  dep_args=()
  for dep in "${DEPS[@]}"; do
    IFS='|' read -r name _ _ <<<"$dep"
    # Upstream adds <base>/melonds-src/cmake to CMAKE_MODULE_PATH, so the sources must also be
    # visible under FetchContent's default location.
    ln -s "$work_dir/deps/$name-src" "$build/_deps/$name-src"
    dep_args+=("-DFETCHCONTENT_SOURCE_DIR_${name^^}=$build/_deps/$name-src")
  done
  # Paths are the only host-specific input, so map them to fixed names. The NDK toolchain always
  # compiles with -g and debug sections still record paths, so the linker drops them: otherwise the
  # BuildID, a hash of the whole output, would differ per directory. It also takes 58 MB to 9 MB.
  flags="-ffile-prefix-map=$build=/build -ffile-prefix-map=$work_dir=/src"
  "$cmake_bin/cmake" -S "$src" -B "$build" -G Ninja \
    -DCMAKE_MAKE_PROGRAM="$cmake_bin/ninja" \
    -DCMAKE_TOOLCHAIN_FILE="$ndk/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI="$abi" -DANDROID_PLATFORM="android-$ANDROID_API" -DANDROID_STL=c++_static \
    -DCMAKE_BUILD_TYPE=Release \
    -DCMAKE_C_FLAGS="$flags" -DCMAKE_CXX_FLAGS="$flags" \
    -DCMAKE_MODULE_LINKER_FLAGS="-Wl,--strip-debug -Wl,-z,max-page-size=16384 -Wl,-soname,libmelondsds_libretro.so" \
    -DENABLE_OPENGL=OFF -DENABLE_OGLRENDERER=OFF -DTRACY_ENABLE=OFF -DBUILD_TESTING=OFF \
    -DFETCHCONTENT_FULLY_DISCONNECTED=ON "${dep_args[@]}"
  "$cmake_bin/cmake" --build "$build" --target melondsds_libretro -j "$jobs"

  built="$build/src/libretro/melondsds_libretro_android.so"
  [[ -s "$built" ]] || die "$abi build produced no library"
  mkdir -p "$out_dir/$abi"
  cp "$built" "$out_dir/$abi/libmelondsds_libretro.so"
  "$strip_tool" --strip-unneeded -o "$out_dir/$abi/libmelondsds_libretro.stripped.so" \
    "$out_dir/$abi/libmelondsds_libretro.so"
done

(cd "$out_dir" && sha256sum */*.so | tee SHA256SUMS && wc -c */*.so)
