#!/usr/bin/env python3
"""Fail-closed Play-clean guard for :app-champions (docs/PACKAGING_SPLIT_PREP.md, step 7).

Source tree (always checked), for every module :app-champions ships: no permission, emulator
component, ROM-opening intent filter, prebuilt library, dynamic code loading, emulator native source
or link input, dependency on :app, or emulator notice.
--apk additionally inspects a built APK by content, not by file name: ELF identity, symbols,
dependencies and 16 KB alignment, the merged manifest, dex method calls, hidden executables, and the
packaged calculator bundle and notices, which must equal their committed sources byte for byte.
"""

from __future__ import annotations

import argparse
import hashlib
import re
import sys
import xml.etree.ElementTree as ET
import zipfile
from pathlib import Path

from apk_formats import Dex, FormatError, Symbol, parse_axml, parse_elf

# Every module packaged into the APK. A project dependency outside this list is an error.
MODULES = ("app-champions", "core-calc", "core-domain")
APPLICATION_ID = "com.dualdex.champions"
NAMESPACE = "com.dualdex.champions.app"
MAIN_ACTIVITY = f"{NAMESPACE}.ChampionsMainActivity"  # the only component allowed, exported or not
NOTICES = "assets/THIRD_PARTY_NOTICES.md"
# Packaged asset -> the committed file it must equal.
APPROVED_ASSETS = {
    NOTICES: f"app-champions/src/main/{NOTICES}",
    "assets/calc_bundle.js": "app/src/main/assets/calc_bundle.js",
}

ABIS = {"arm64-v8a": 183, "x86_64": 62}  # ABI -> ELF e_machine
CALC_LIB = "libdualdex_calc.so"
CALC_LIB_NAME = "dualdex_calc"
# C only: libc++_shared.so is not linked, so it must not be packaged either.
ALLOWED_NEEDED = {"liblog.so", "libdl.so", "libm.so", "libc.so"}
PAGE_SIZE = 0x4000  # 16 KB devices refuse libraries whose PT_LOAD segments are aligned to less
JNI_SOURCE = "core-calc/src/main/cpp/calc_jni.c"
BRIDGE_SOURCE = "core-calc/src/main/kotlin/com/dualdex/core/calc/QuickJsCalcBridge.kt"
BRIDGE_CLASS = "Lcom/dualdex/core/calc/QuickJsCalcBridge;"
JNI_EXPORT_RE = re.compile(r"\bJava_\w+")
FORBIDDEN_SYMBOL_RE = re.compile(r"^_*(?:retro_|rc_|mCore|GBA|NDS)|mgba|melonds|rcheevos|libretro", re.IGNORECASE)
FORBIDDEN_IMPORTS = {"dlopen", "android_dlopen_ext"}
FORBIDDEN_LIB_TEXT_RE = re.compile(rb"mgba|melonds|rcheevos|libretro", re.IGNORECASE)

CMAKE = "core-calc/src/main/cpp/CMakeLists.txt"
ALLOWED_NATIVE_SOURCES = {
    "calc_jni.c",
    "${NATIVE_ROOT}/src/js_calc_engine.c",
    "${NATIVE_ROOT}/quickjs/quickjs.c",
    "${NATIVE_ROOT}/quickjs/libregexp.c",
    "${NATIVE_ROOT}/quickjs/libunicode.c",
    "${NATIVE_ROOT}/quickjs/dtoa.c",
}
PAGE_SIZE_LINK_OPTION = f"-Wl,-z,max-page-size={PAGE_SIZE}"
# The only commands that file may use. A tuple also fixes the arguments; None leaves them open.
CMAKE_COMMANDS: dict[str, tuple[str, ...] | None] = {
    "cmake_minimum_required": None,
    "project": (CALC_LIB_NAME, "C"),
    "set": ("NATIVE_ROOT", "${CMAKE_CURRENT_SOURCE_DIR}/../../../../native"),
    "add_library": None,  # its sources are checked against ALLOWED_NATIVE_SOURCES
    "target_include_directories": None,
    "target_compile_definitions": None,
    "target_compile_options": (CALC_LIB_NAME, "PRIVATE", "-fno-strict-aliasing"),
    "find_library": ("log-lib", "log"),
    "target_link_libraries": (CALC_LIB_NAME, "${log-lib}", "dl", "m"),
    "target_link_options": (CALC_LIB_NAME, "PRIVATE", PAGE_SIZE_LINK_OPTION),
}
FLEXIBLE_PAGES_FLAG = "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON"
NATIVE_BUILD_FLAGS = {"-std=c11", "-Wall", "-Wextra", "-DANDROID_STL=none", FLEXIBLE_PAGES_FLAG}

ANDROID = "{http://schemas.android.com/apk/res/android}"
ALLOWED_MANIFEST_TAGS = {"manifest", "uses-sdk", "application", "activity", "intent-filter", "action", "category"}
LAUNCHER_FILTER = [("action", "android.intent.action.MAIN"), ("category", "android.intent.category.LAUNCHER")]
FORBIDDEN_COMPONENTS = ("FrontendLaunchActivity", "UpdateFileProvider")

CLASS_LOADERS = ("DexClassLoader", "PathClassLoader", "InMemoryDexClassLoader", "DelegateLastClassLoader")
CLASS_LOADER_RE = re.compile("|".join(CLASS_LOADERS))
# The one allowed load is System.loadLibrary("dualdex_calc") in BRIDGE_SOURCE.
LOAD_CALL_RE = re.compile(
    r"(?:\bSystem\s*\.\s*load(?:Library)?|\bgetRuntime\s*\(\s*\)\s*\.\s*load(?:Library)?|\bruntime\s*\.\s*load(?:Library)?)"
    r"\s*\(\s*(?:\"[^\"$\\]*\"\s*\))?"
)
ALLOWED_LOAD_RE = re.compile(rf'System\.loadLibrary\("{CALC_LIB_NAME}"\)')
LOAD_REFERENCE_RE = re.compile(r"\b(?:System|Runtime)\s*::\s*load|\bimport\s+(?:static\s+)?java\.lang\.System\.load")
DLOPEN_RE = re.compile(r"\b(?:android_)?dlopen\w*\s*\(")
LOAD_LIBRARY = "Ljava/lang/System;->loadLibrary"
FORBIDDEN_METHODS = {"Ljava/lang/System;->load", "Ljava/lang/Runtime;->load", "Ljava/lang/Runtime;->loadLibrary"}
# Matched against every dex string, which covers type descriptors and names used through reflection.
FORBIDDEN_DEX_RE = re.compile(
    "|".join(CLASS_LOADERS) + r"|dalvik[./]system[./]DexFile|Lcom/dualdex/(?:emulator|library|retroachievements)/|libretro")

FORBIDDEN_NOTICE_RE = re.compile(
    r"mgba|melonds|rcheevos|retroachievements|libretro|\b[AL]?GPL|GNU (?:\w+ )?General Public|\bMPL\b|Mozilla",
    re.IGNORECASE,
)
REQUIRED_NOTICES = ("QuickJS-NG", "@smogon/calc", "jQuery", "MIT License", "Apache-2.0")
EXECUTABLE_SUFFIXES = (".so", ".dex", ".jar", ".apk")


def check_notices(text: str, where: str) -> list[str]:
    errors = [f"{where}: missing required notice: {n}" for n in REQUIRED_NOTICES if n not in text]
    found = sorted({m.group(0).lower() for m in FORBIDDEN_NOTICE_RE.finditer(text)})
    return errors + [f"{where}: forbidden emulator/copyleft notice: {n}" for n in found]


def check_manifest(root: ET.Element, where: str, merged: bool) -> list[str]:
    """Check a source manifest, or the [merged] one of the APK, which must also be complete."""
    errors = []
    package = root.get("package")
    if root.tag != "manifest":
        errors.append(f"{where}: root element is <{root.tag}>")
    if package != APPLICATION_ID and (merged or package is not None):
        errors.append(f"{where}: application id is {package!r}, not {APPLICATION_ID}")
    for node in root.iter():
        name = node.get(f"{ANDROID}name", "")
        if node.tag not in ALLOWED_MANIFEST_TAGS or name.endswith(FORBIDDEN_COMPONENTS):
            errors.append(f"{where}: forbidden <{node.tag}>: {name or ' '.join(node.attrib.values())}")

    launchers = 0
    for activity in root.iter("activity"):
        name = activity.get(f"{ANDROID}name", "")
        if not merged and name.startswith("."):
            name = NAMESPACE + name
        filters = activity.findall("intent-filter")
        if name != MAIN_ACTIVITY:
            errors.append(f"{where}: activity not allowed: {name}")
            continue
        launchers += 1
        if activity.get(f"{ANDROID}exported") != "true":
            errors.append(f"{where}: {name} must be exported")
        content = [[(e.tag, e.get(f"{ANDROID}name")) for e in f] for f in filters]
        if content != [LAUNCHER_FILTER] or filters[0].attrib:
            errors.append(f"{where}: {name} may only have the launcher intent filter, found {content}")
    if merged and launchers != 1:
        errors.append(f"{where}: expected exactly one {MAIN_ACTIVITY}, found {launchers}")
    return errors


def check_manifest_source(path: Path, rel: str) -> list[str]:
    try:
        return check_manifest(ET.parse(path).getroot(), rel, merged=False)
    except ET.ParseError as exc:
        return [f"{rel}: unparseable manifest: {exc}"]


def check_code(text: str, rel: str) -> list[str]:
    errors = [f"{rel}: dynamic class loading: {m.group(0)}" for m in CLASS_LOADER_RE.finditer(text)]
    errors += [f"{rel}: native load not allowed: {m.group(0).strip()}"
               for m in LOAD_CALL_RE.finditer(text) if rel != BRIDGE_SOURCE or not ALLOWED_LOAD_RE.fullmatch(m.group(0))]
    errors += [f"{rel}: indirect native load: {m.group(0)}" for m in LOAD_REFERENCE_RE.finditer(text)]
    return errors + [f"{rel}: dynamic library loading: {m.group(0)}" for m in DLOPEN_RE.finditer(text)]


def check_cmake(text: str) -> list[str]:
    if re.search(r"\[=*\[", text):
        return [f"{CMAKE}: bracket comments and arguments are not supported"]
    text = re.sub(r"#[^\n]*", "", text)
    sources = set(re.findall(r"[^\s\"()]+\.(?:c|cc|cpp|S|a|so)\b", text))
    errors = [f"{CMAKE}: source not allowed in {CALC_LIB}: {s}" for s in sorted(sources - ALLOWED_NATIVE_SOURCES)]
    if "calc_jni.c" not in sources:
        errors.append(f"{CMAKE}: calc_jni.c not found (scanner misconfigured?)")

    command_re = re.compile(r"(\w+)\s*\(([^()]*)\)")
    if command_re.sub("", text).strip():
        errors.append(f"{CMAKE}: unsupported syntax: {command_re.sub('', text).split()[0]}")
    seen = []
    for name, arguments in command_re.findall(text):
        name = name.lower()
        args = tuple(re.sub(r'"([^"]*)"', r"\1", arguments).split())
        seen.append(name)
        if name not in CMAKE_COMMANDS:
            errors.append(f"{CMAKE}: command not allowed (sources and libraries must be listed explicitly): {name}")
        elif CMAKE_COMMANDS[name] not in (None, args):
            errors.append(f"{CMAKE}: {name}({' '.join(args)}) must be {name}({' '.join(CMAKE_COMMANDS[name])})")
        elif name == "add_library" and (args[:2] != (CALC_LIB_NAME, "SHARED") or set(args[2:]) - ALLOWED_NATIVE_SOURCES):
            errors.append(f"{CMAKE}: add_library must build only {CALC_LIB} from its allowed sources")
    for name in ("add_library", "target_link_libraries", "target_link_options"):
        if seen.count(name) != 1:
            errors.append(f"{CMAKE}: expected exactly one {name}, found {seen.count(name)}")
    return errors


def check_gradle(module: str, text: str) -> list[str]:
    rel = f"{module}/build.gradle.kts"
    errors = [f"{rel}: must not depend on :{name}"
              for name in re.findall(r"project\s*\([^)\"']*[\"']:([^\"']+)[\"']", text) if name not in MODULES]
    errors += [f"{rel}: must not add {kind} directories, they bypass this scan"
               for kind in re.findall(r"\b(jniLibs|java|kotlin)\s*\.\s*srcDir", text)]
    if module == "core-calc":
        flags = set(re.findall(r"\"(-[^\"]*)\"", re.sub(r"//[^\n]*", "", text)))
        errors += [f"{rel}: native build flag not allowed: {f}" for f in sorted(flags - NATIVE_BUILD_FLAGS)]
        if FLEXIBLE_PAGES_FLAG not in flags:
            errors.append(f"{rel}: missing {FLEXIBLE_PAGES_FLAG}")
    return errors


def check_source(root: Path) -> list[str]:
    errors = []
    for required in ("app-champions/src/main/AndroidManifest.xml", f"app-champions/src/main/{NOTICES}", CMAKE,
                     JNI_SOURCE, BRIDGE_SOURCE, *(f"{m}/build.gradle.kts" for m in MODULES)):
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
        errors += check_gradle(module, (root / module / "build.gradle.kts").read_text(encoding="utf-8"))
    if code_files == 0:
        errors.append("no source files scanned (scanner misconfigured?)")
    errors += check_cmake((root / CMAKE).read_text(encoding="utf-8"))
    notices = f"app-champions/src/main/{NOTICES}"
    return errors + check_notices((root / notices).read_text(encoding="utf-8"), notices)


def callable_error(symbol: Symbol) -> str | None:
    """Why the runtime could not resolve and call the defined [symbol] as a JNI function, or None."""
    for ok, reason in (
        (symbol.type == 2, "not STT_FUNC"),
        (symbol.bind == 1, "not STB_GLOBAL"),
        (symbol.visibility == 0, "not STV_DEFAULT"),
        (symbol.executable, "not in an executable segment"),
    ):
        if not ok:
            return reason
    return None


def check_library(data: bytes, abi: str, jni_exports: set[str], where: str) -> list[str]:
    try:
        elf = parse_elf(data)
    except FormatError as exc:
        return [f"{where}: {exc}"]
    errors = []
    if elf.machine != ABIS[abi]:
        errors.append(f"{where}: ELF machine {elf.machine} does not match {abi}")
    if elf.soname != CALC_LIB:
        errors.append(f"{where}: SONAME is {elf.soname}, not {CALC_LIB}")
    errors += [f"{where}: dependency not allowed: {n}" for n in elf.needed if n not in ALLOWED_NEEDED]
    jni_symbols = [s for s in elf.symbols if s.defined and s.name.startswith("Java_")]
    exports = {s.name for s in jni_symbols}
    errors += [f"{where}: JNI export {s.name} is {reason}" for s in jni_symbols if (reason := callable_error(s))]
    errors += [f"{where}: missing JNI export {s}" for s in sorted(jni_exports - exports)]
    errors += [f"{where}: unexpected JNI export {s}" for s in sorted(exports - jni_exports)]
    symbols = sorted({s.name for s in elf.symbols})  # any type, binding or visibility
    undefined = {s.name for s in elf.symbols if not s.defined}
    errors += [f"{where}: forbidden emulator symbol: {s}" for s in symbols if FORBIDDEN_SYMBOL_RE.search(s)]
    errors += [f"{where}: dynamic library loading: {s}" for s in sorted(undefined & FORBIDDEN_IMPORTS)]
    text = {m.group(0).decode().lower() for m in FORBIDDEN_LIB_TEXT_RE.finditer(data)}
    errors += [f"{where}: emulator code marker: {t}" for t in sorted(text)]
    for s in elf.loads:
        if s.align < PAGE_SIZE or s.align & (s.align - 1) or (s.vaddr - s.offset) % s.align:
            errors.append(f"{where}: PT_LOAD at {s.offset:#x} is aligned to {s.align:#x}, 16 KB pages need {PAGE_SIZE:#x}")
    return errors


def check_dex(files: dict[str, bytes]) -> list[str]:
    errors, loads = [], 0
    for where, data in files.items():
        try:
            dex = Dex(data)
            errors += [f"{where}: forbidden reference: {s}" for s in dex.strings if FORBIDDEN_DEX_RE.search(s)]
            errors += [f"{where}: dynamic code loading: {m}" for m in sorted(FORBIDDEN_METHODS.intersection(dex.methods))]
            if LOAD_LIBRARY not in dex.methods:
                continue
            if LOAD_LIBRARY in dex.method_handles():
                errors.append(f"{where}: indirect native load through a method handle")
            for call in dex.calls():
                if call.method != LOAD_LIBRARY:
                    continue
                if call.caller == BRIDGE_CLASS and call.constant == CALC_LIB_NAME:
                    loads += 1
                else:
                    errors.append(f"{where}: native load not allowed: {call.caller} loads {call.constant or 'a computed name'}")
        except FormatError as exc:
            errors.append(f"{where}: {exc}")
    if loads != 1:
        errors.append(f"APK: expected one load of {CALC_LIB_NAME} in {BRIDGE_CLASS}, found {loads}")
    return errors


def check_payload(name: str, data: bytes) -> list[str]:
    """Reject executable content in an entry outside lib/, whatever the entry is called."""
    is_dex = re.fullmatch(r"classes\d*\.dex", name) is not None
    if name.lower().endswith(EXECUTABLE_SUFFIXES) and not is_dex:
        return [f"APK: executable payload outside lib/: {name}"]
    found = [("ELF", b"\x7fELF" in data), ("DEX", data.count(b"dex\n0") > is_dex), ("ZIP", data.startswith(b"PK\x03\x04"))]
    return [f"APK: hidden {kind} payload: {name}" for kind, hit in found if hit]


def check_apk(apk: Path, root: Path) -> list[str]:
    if not apk.is_file():
        return [f"APK not found: {apk}"]
    jni_source = root / JNI_SOURCE
    jni_exports = set(JNI_EXPORT_RE.findall(jni_source.read_text(encoding="utf-8"))) if jni_source.is_file() else set()
    if not jni_exports:
        return [f"{JNI_SOURCE}: no JNI functions found (scanner misconfigured?)"]
    errors = []
    try:
        with zipfile.ZipFile(apk) as z:
            names = z.namelist()
            errors += [f"APK: duplicate entry: {n}" for n in sorted({n for n in names if names.count(n) > 1})]
            entries = {n: z.read(n) for n in names}
    except (zipfile.BadZipFile, OSError) as exc:
        return [f"APK unreadable: {exc}"]

    for name, data in entries.items():
        lib = re.fullmatch(r"lib/([^/]+)/([^/]+)", name)
        if not lib:
            errors += check_payload(name, data)
        elif lib[1] not in ABIS or lib[2] != CALC_LIB:
            errors.append(f"APK: native library not allowed: {name}")
        else:
            errors += check_library(data, lib[1], jni_exports, f"APK {name}")
    errors += [f"APK: missing lib/{abi}/{CALC_LIB}" for abi in ABIS if f"lib/{abi}/{CALC_LIB}" not in entries]

    if "AndroidManifest.xml" in entries:
        try:
            errors += check_manifest(parse_axml(entries["AndroidManifest.xml"]), "APK AndroidManifest.xml", merged=True)
        except FormatError as exc:
            errors.append(f"APK AndroidManifest.xml: {exc}")
    else:
        errors.append("APK: missing AndroidManifest.xml")

    dex = {f"APK {n}": data for n, data in entries.items() if re.fullmatch(r"classes\d*\.dex", n)}
    errors += check_dex(dex) if dex else ["APK: no classes.dex"]

    for name, source in APPROVED_ASSETS.items():
        if name not in entries:
            errors.append(f"APK: missing {name}")
        elif not (root / source).is_file():
            errors.append(f"missing {source}")
        else:
            packaged, approved = (hashlib.sha256(d).hexdigest() for d in (entries[name], (root / source).read_bytes()))
            if packaged != approved:
                errors.append(f"APK {name}: sha256 {packaged[:16]} differs from {source} ({approved[:16]})")
    if NOTICES in entries:
        errors += check_notices(entries[NOTICES].decode("utf-8", errors="replace"), f"APK {NOTICES}")
    return errors


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[2])
    ap.add_argument("--apk", type=Path, help="also verify this built app-champions APK")
    args = ap.parse_args()
    errors = check_source(args.root)
    if args.apk is not None:
        errors += check_apk(args.apk, args.root)
    for e in errors:
        print(f"FAIL: {e}", file=sys.stderr)
    if not errors:
        print("OK: app-champions is Play-clean (source tree" + (f" and {args.apk})" if args.apk else ")"))
    return 1 if errors else 0


if __name__ == "__main__":
    sys.exit(main())
