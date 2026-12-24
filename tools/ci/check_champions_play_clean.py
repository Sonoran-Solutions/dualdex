#!/usr/bin/env python3
"""Fail-closed Play-clean guard for :app-champions (docs/PACKAGING_SPLIT_PREP.md, step 7).

Source tree (always checked): no permission, emulator component, prebuilt library,
dynamic code loading, emulator native source, dependency on :app, or emulator notice.
--apk additionally inspects a built APK: native libraries, merged manifest, dex and notices.
"""

from __future__ import annotations

import argparse
import re
import struct
import sys
import xml.etree.ElementTree as ET
import zipfile
from pathlib import Path

MODULES = ("app-champions", "core-calc")
APPLICATION_ID = "com.dualdex.champions"
NOTICES = "assets/THIRD_PARTY_NOTICES.md"
ABIS = ("arm64-v8a", "x86_64")
CALC_LIB = "libdualdex_calc.so"
ALLOWED_LIBS = {CALC_LIB, "libc++_shared.so"}
CMAKE = "core-calc/src/main/cpp/CMakeLists.txt"
ALLOWED_NATIVE_SOURCES = {
    "calc_jni.c",
    "${NATIVE_ROOT}/src/js_calc_engine.c",
    "${NATIVE_ROOT}/quickjs/quickjs.c",
    "${NATIVE_ROOT}/quickjs/libregexp.c",
    "${NATIVE_ROOT}/quickjs/libunicode.c",
    "${NATIVE_ROOT}/quickjs/dtoa.c",
}

FORBIDDEN_COMPONENTS = ("FrontendLaunchActivity", "UpdateFileProvider")
CLASS_LOADERS = ("DexClassLoader", "PathClassLoader", "InMemoryDexClassLoader", "DelegateLastClassLoader")
CLASS_LOADER_RE = re.compile("|".join(CLASS_LOADERS))
# System.load / Runtime.load / loadLibrary are allowed only with one plain string literal.
LOAD_CALL_RE = re.compile(
    r"(?:\bSystem\s*\.\s*load(?:Library)?|\bgetRuntime\s*\(\s*\)\s*\.\s*load(?:Library)?|\bruntime\s*\.\s*load(?:Library)?)"
    r"\s*\(\s*(\"[^\"$\\]*\"\s*\))?"
)
LOAD_REFERENCE_RE = re.compile(r"\b(?:System|Runtime)\s*::\s*load|\bimport\s+(?:static\s+)?java\.lang\.System\.load")
DLOPEN_RE = re.compile(r"\b(?:android_)?dlopen\w*\s*\(")
FORBIDDEN_NOTICE_RE = re.compile(
    r"mgba|melonds|rcheevos|retroachievements|libretro|\b[AL]?GPL|GNU (?:\w+ )?General Public|\bMPL\b|Mozilla",
    re.IGNORECASE,
)
REQUIRED_NOTICES = ("QuickJS-NG", "@smogon/calc", "MIT License", "Apache-2.0")
FORBIDDEN_DEX = tuple(f"/{name};".encode() for name in CLASS_LOADERS) + (
    b"Lcom/dualdex/emulator/", b"Lcom/dualdex/library/", b"Lcom/dualdex/retroachievements/", b"libretro",
)
EXECUTABLE_SUFFIXES = (".so", ".dex", ".jar", ".apk")


def check_notices(text: str, where: str) -> list[str]:
    errors = [f"{where}: missing required notice: {n}" for n in REQUIRED_NOTICES if n not in text]
    found = sorted({m.group(0).lower() for m in FORBIDDEN_NOTICE_RE.finditer(text)})
    return errors + [f"{where}: forbidden emulator/copyleft notice: {n}" for n in found]


def check_manifest_source(path: Path, rel: str) -> list[str]:
    try:
        tree = ET.parse(path)
    except ET.ParseError as exc:
        return [f"{rel}: unparseable manifest: {exc}"]
    errors = []
    for node in tree.iter():
        name = next((v for k, v in node.attrib.items() if k.endswith("}name")), "")
        if "permission" in node.tag:
            errors.append(f"{rel}: forbidden <{node.tag}>: {name}")
        if node.tag == "provider" or name.endswith(FORBIDDEN_COMPONENTS):
            errors.append(f"{rel}: forbidden component <{node.tag}>: {name}")
    return errors


def check_code(text: str, rel: str) -> list[str]:
    errors = [f"{rel}: dynamic class loading: {m.group(0)}" for m in CLASS_LOADER_RE.finditer(text)]
    errors += [f"{rel}: non-constant native load: {m.group(0).strip()}"
               for m in LOAD_CALL_RE.finditer(text) if m.group(1) is None]
    errors += [f"{rel}: indirect native load: {m.group(0)}" for m in LOAD_REFERENCE_RE.finditer(text)]
    return errors + [f"{rel}: dynamic library loading: {m.group(0)}" for m in DLOPEN_RE.finditer(text)]


def check_cmake(text: str) -> list[str]:
    text = re.sub(r"#[^\n]*", "", text)
    sources = set(re.findall(r"[^\s\"()]+\.(?:c|cc|cpp|S|a|so)\b", text))
    errors = [f"{CMAKE}: source not allowed in {CALC_LIB}: {s}" for s in sorted(sources - ALLOWED_NATIVE_SOURCES)]
    if "calc_jni.c" not in sources:
        errors.append(f"{CMAKE}: calc_jni.c not found (scanner misconfigured?)")
    if re.search(r"\bGLOB(?:_RECURSE)?\b|\b(?:add_subdirectory|include|FetchContent\w*|ExternalProject\w*)\s*\(", text, re.IGNORECASE):
        errors.append(f"{CMAKE}: sources must be listed explicitly")
    return errors


def check_source(root: Path) -> list[str]:
    errors = []
    for required in ("app-champions/src/main/AndroidManifest.xml", f"app-champions/src/main/{NOTICES}", CMAKE,
                     *(f"{m}/build.gradle.kts" for m in MODULES)):
        if not (root / required).is_file():
            errors.append(f"missing {required}")
    if errors:
        return errors

    code_files = 0
    for module in MODULES:
        for path in sorted((root / module / "src").rglob("*")):
            if not path.is_file():
                continue
            rel = path.relative_to(root).as_posix()
            if path.suffix in EXECUTABLE_SUFFIXES:
                errors.append(f"{rel}: prebuilt executable code is not allowed")
            elif path.name == "AndroidManifest.xml":
                errors += check_manifest_source(path, rel)
            elif path.suffix in (".kt", ".java", ".c", ".h", ".cc", ".cpp"):
                code_files += 1
                errors += check_code(path.read_text(encoding="utf-8"), rel)
        build = (root / module / "build.gradle.kts").read_text(encoding="utf-8")
        if re.search(r"project\s*\([^)]*[\"']:app[\"']", build):
            errors.append(f"{module}/build.gradle.kts: must not depend on :app")
        if re.search(r"jniLibs\s*\.\s*srcDir", build):
            errors.append(f"{module}/build.gradle.kts: must not add jniLibs directories")
    if code_files == 0:
        errors.append("no source files scanned (scanner misconfigured?)")
    errors += check_cmake((root / CMAKE).read_text(encoding="utf-8"))
    notices = f"app-champions/src/main/{NOTICES}"
    return errors + check_notices((root / notices).read_text(encoding="utf-8"), notices)


def manifest_strings(data: bytes) -> list[str]:
    """Return the string pool of a binary AndroidManifest.xml; raise ValueError if malformed.

    Every element name, attribute name and string value used by the document is in this pool.
    """
    try:
        if struct.unpack_from("<HH", data, 0) != (0x0003, 8) or struct.unpack_from("<I", data, 4)[0] != len(data):
            raise ValueError("not a binary XML document")
        pool = 8
        kind, _, _, count, _, flags, strings_start, _ = struct.unpack_from("<HHIIIIII", data, pool)
        if kind != 0x0001 or count == 0:
            raise ValueError("no string pool")
        out = []
        for i in range(count):
            at = pool + strings_start + struct.unpack_from("<I", data, pool + 28 + 4 * i)[0]
            if flags & 0x100:  # UTF-8: character length, byte length, bytes
                at += 2 if data[at] & 0x80 else 1
                size = data[at]
                at += 1
                if size & 0x80:
                    size = (size & 0x7F) << 8 | data[at]
                    at += 1
                raw, encoding = data[at:at + size], "utf-8"
            else:
                size = struct.unpack_from("<H", data, at)[0]
                at += 2
                if size & 0x8000:
                    size = (size & 0x7FFF) << 16 | struct.unpack_from("<H", data, at)[0]
                    at += 2
                size *= 2
                raw, encoding = data[at:at + size], "utf-16-le"
            if len(raw) != size:
                raise ValueError("truncated string pool")
            out.append(raw.decode(encoding))
        return out
    except (struct.error, IndexError, UnicodeDecodeError) as exc:
        raise ValueError(f"malformed string pool: {exc}") from exc


def check_apk_manifest(data: bytes) -> list[str]:
    where = "APK AndroidManifest.xml"
    try:
        strings = manifest_strings(data)
    except ValueError as exc:
        return [f"{where}: {exc}"]
    errors = []
    if APPLICATION_ID not in strings:
        errors.append(f"{where}: application id is not {APPLICATION_ID}")
    for s in strings:
        if s.startswith("uses-permission") or s == "permission" or ".permission." in s:
            errors.append(f"{where}: forbidden permission entry: {s}")
        if s == "provider" or s.endswith(FORBIDDEN_COMPONENTS):
            errors.append(f"{where}: forbidden component: {s}")
    return errors


def check_apk(apk: Path) -> list[str]:
    if not apk.is_file():
        return [f"APK not found: {apk}"]
    errors = []
    try:
        with zipfile.ZipFile(apk) as z:
            names = z.namelist()
            for name in names:
                lib = re.fullmatch(r"lib/([^/]+)/([^/]+)", name)
                if lib:
                    if lib[1] not in ABIS or lib[2] not in ALLOWED_LIBS:
                        errors.append(f"APK: native library not allowed: {name}")
                elif name.lower().endswith(EXECUTABLE_SUFFIXES) and not re.fullmatch(r"classes\d*\.dex", name):
                    errors.append(f"APK: executable payload outside lib/: {name}")
            errors += [f"APK: missing lib/{abi}/{CALC_LIB}" for abi in ABIS if f"lib/{abi}/{CALC_LIB}" not in names]

            if "AndroidManifest.xml" in names:
                errors += check_apk_manifest(z.read("AndroidManifest.xml"))
            else:
                errors.append("APK: missing AndroidManifest.xml")

            dex = [n for n in names if re.fullmatch(r"classes\d*\.dex", n)]
            if not dex:
                errors.append("APK: no classes.dex")
            for name in dex:
                code = z.read(name)
                errors += [f"APK {name}: forbidden reference: {n.decode()}" for n in FORBIDDEN_DEX if n in code]

            if NOTICES in names:
                errors += check_notices(z.read(NOTICES).decode("utf-8", errors="replace"), f"APK {NOTICES}")
            else:
                errors.append(f"APK: missing {NOTICES}")
    except (zipfile.BadZipFile, OSError) as exc:
        errors.append(f"APK unreadable: {exc}")
    return errors


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[2])
    ap.add_argument("--apk", type=Path, help="also verify this built app-champions APK")
    args = ap.parse_args()
    errors = check_source(args.root)
    if args.apk is not None:
        errors += check_apk(args.apk)
    for e in errors:
        print(f"FAIL: {e}", file=sys.stderr)
    if not errors:
        print("OK: app-champions is Play-clean (source tree" + (f" and {args.apk})" if args.apk else ")"))
    return 1 if errors else 0


if __name__ == "__main__":
    sys.exit(main())
