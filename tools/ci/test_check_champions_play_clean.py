#!/usr/bin/env python3
import hashlib
import shutil
import struct
import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET
import zipfile
import zlib
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import check_champions_play_clean as chk

REPO = Path(__file__).resolve().parents[2]
CLEAN_NOTICES = (REPO / chk.APPROVED_ASSETS[chk.NOTICES]).read_bytes()
BUNDLE = "assets/calc_bundle.js"
JNI_EXPORTS = tuple(f"Java_com_dualdex_core_calc_QuickJsCalcBridge_native{m}" for m in ("Init", "Calculate", "Cleanup"))
SYSTEM, RUNTIME = "Ljava/lang/System;", "Ljava/lang/Runtime;"
LAUNCHER = """<intent-filter>
  <action android:name="android.intent.action.MAIN" /><category android:name="android.intent.category.LAUNCHER" />
</intent-filter>"""
# What AAPT2 compiles today, minus the attributes that the guard ignores.
CLEAN_MANIFEST = f"""<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="com.dualdex.champions">
  <uses-sdk android:minSdkVersion="28" android:targetSdkVersion="34" />
  <application android:label="DualDex Champions" android:allowBackup="false">
    <activity android:name="com.dualdex.champions.app.ChampionsMainActivity" android:exported="true">{LAUNCHER}</activity>
  </application>
</manifest>"""
ROM_FILTER = """<intent-filter>
  <action android:name="android.intent.action.VIEW" /><category android:name="android.intent.category.DEFAULT" />
  <data android:scheme="content" android:mimeType="application/x-gba-rom" />
</intent-filter>"""


def axml(xml, utf8=False):
    """Compile manifest text to binary XML: string pool plus start/end element chunks."""
    strings, body = [], b""

    def ref(s):
        if s not in strings:
            strings.append(s)
        return strings.index(s)

    def visit(node):
        nonlocal body
        attrs = b""
        for key, value in node.attrib.items():
            ns, name = key[1:].split("}") if key[0] == "{" else (None, key)
            kind, data = (0x12, 0xFFFFFFFF * (value == "true")) if value in ("true", "false") else (0x03, ref(value))
            attrs += struct.pack("<IIIHBBI", 0xFFFFFFFF if ns is None else ref(ns), ref(name), 0xFFFFFFFF, 8, 0, kind, data)
        tag = ref(node.tag)
        body += struct.pack("<HHIII", 0x0102, 16, 36 + len(attrs), 1, 0xFFFFFFFF)
        body += struct.pack("<IIHHHHHH", 0xFFFFFFFF, tag, 20, 20, len(node.attrib), 0, 0, 0) + attrs
        for child in node:
            visit(child)
        body += struct.pack("<HHIIIII", 0x0103, 16, 24, 1, 0xFFFFFFFF, 0xFFFFFFFF, tag)

    visit(ET.fromstring(xml))
    offsets, blob = [], b""
    for s in strings:
        offsets.append(len(blob))
        if utf8:
            blob += bytes([len(s), len(s.encode())]) + s.encode() + b"\0"
        else:
            blob += struct.pack("<H", len(s)) + s.encode("utf-16-le") + b"\0\0"
    blob += b"\0" * (-len(blob) % 4)
    start = 28 + 4 * len(strings)
    pool = struct.pack("<HHIIIIII", 1, 28, start + len(blob), len(strings), 0, 0x100 if utf8 else 0, start, 0)
    pool += b"".join(struct.pack("<I", o) for o in offsets) + blob
    return struct.pack("<HHI", 3, 8, 8 + len(pool) + len(body)) + pool + body


def elf(machine=183, soname=chk.CALC_LIB, needed=("liblog.so", "libc.so"), exports=JNI_EXPORTS, imports=("malloc",), aligns=(0x4000, 0x4000),
        info=0x12, other=0, shndx=1, value=0x40, flags=5):
    """A 64-bit shared object with the parts the dynamic linker reads: PT_LOAD, PT_DYNAMIC, DT_GNU_HASH.

    [info], [other], [shndx] and [value] describe the last export; [flags] are those of every PT_LOAD.
    """
    strtab = b"\0"
    def ref(s):
        nonlocal strtab
        strtab += s.encode() + b"\0"
        return len(strtab) - len(s.encode()) - 1
    symbols = [struct.pack("<IBBHQQ", 0, 0, 0, 0, 0, 0)]
    symbols += [struct.pack("<IBBHQQ", ref(s), 0x12, 0, 0, 0, 0) for s in imports]
    symbols += [struct.pack("<IBBHQQ", ref(s), 0x12, 0, 1, 0x40, 4) for s in exports[:-1]]
    symbols += [struct.pack("<IBBHQQ", ref(s), info, other, shndx, value, 4) for s in exports[-1:]]
    first = 1 + len(imports)
    gnu_hash = struct.pack("<IIIIQI", 1, first, 1, 0, 0, first if exports else 0)
    gnu_hash += b"".join(struct.pack("<I", i == len(exports) - 1) for i in range(len(exports)))
    dynamic = [(1, ref(n)) for n in needed] + ([(14, ref(soname))] if soname else [])
    symtab_at = 64 + 56 * (len(aligns) + 1)
    hash_at = symtab_at + 24 * len(symbols)
    strtab_at = hash_at + len(gnu_hash)
    dynamic_at = strtab_at + len(strtab)
    dynamic += [(5, strtab_at), (6, symtab_at), (0x6FFFFEF5, hash_at), (0, 0)]
    size = dynamic_at + 16 * len(dynamic)
    header = b"\x7fELF\x02\x01\x01" + b"\0" * 9
    header += struct.pack("<HHIQQQIHHHHHH", 3, machine, 1, 0, 64, 0, 0, 64, 56, len(aligns) + 1, 0, 0, 0)
    header += b"".join(struct.pack("<IIQQQQQQ", 1, flags, 0, 0, 0, size, size, align) for align in aligns)
    header += struct.pack("<IIQQQQQQ", 2, 6, dynamic_at, dynamic_at, 0, 16 * len(dynamic), 16 * len(dynamic), 8)
    return header + b"".join(symbols) + gnu_hash + strtab + b"".join(struct.pack("<QQ", *d) for d in dynamic)


def dex(cls, *code):
    """A valid DEX with one class whose static method `go(String)` runs [code].

    Items: ("const", register, text), ("call", register, class, method) or a raw 16-bit unit.
    """
    calls = [i for i in code if isinstance(i, tuple) and i[0] == "call"]
    types = {cls, "V", "Ljava/lang/String;", "Ljava/lang/Object;"} | {c[2] for c in calls}
    strings = sorted(types | {"VL", "go"} | {c[3] for c in calls} | {i[2] for i in code if isinstance(i, tuple) and i[0] == "const"})
    types = sorted(types)
    methods = sorted({(types.index(cls), strings.index("go"))} | {(types.index(c[2]), strings.index(c[3])) for c in calls})
    units = []
    for item in code:
        if not isinstance(item, tuple):
            units.append(item)
        elif item[0] == "const":
            units += [0x1A | item[1] << 8, strings.index(item[2])]
        else:
            units += [0x1071, methods.index((types.index(item[2]), strings.index(item[3]))), item[1]]
    units.append(0x000E)  # return-void

    def uleb(n):
        return bytes([n]) if n < 0x80 else bytes([n & 0x7F | 0x80]) + uleb(n >> 7)

    ids = [0x70]
    for count, size in ((len(strings), 4), (len(types), 4), (1, 12), (len(methods), 8), (1, 32)):
        ids.append(ids[-1] + count * size)
    data_at = ids[-1]
    data = struct.pack("<HHHHII", 2, 1, 1, 0, 0, len(units)) + struct.pack(f"<{len(units)}H", *units)
    data += b"\0" * (-len(data) % 4)
    params_at = data_at + len(data)
    data += struct.pack("<IHH", 1, types.index("Ljava/lang/String;"), 0)
    class_data_at = data_at + len(data)
    data += bytes([0, 0, 1, 0]) + uleb(methods.index((types.index(cls), strings.index("go")))) + uleb(9) + uleb(data_at)
    string_ats = []
    for s in strings:
        string_ats.append(data_at + len(data))
        data += uleb(len(s)) + s.encode() + b"\0"
    data += b"\0" * (-len(data) % 4)
    map_at = data_at + len(data)
    items = [(0, 1, 0), (1, len(strings), ids[0]), (2, len(types), ids[1]), (3, 1, ids[2]), (5, len(methods), ids[3]),
             (6, 1, ids[4]), (0x2001, 1, data_at), (0x1001, 1, params_at), (0x2000, 1, class_data_at),
             (0x2002, len(strings), string_ats[0]), (0x1000, 1, map_at)]
    data += struct.pack("<I", len(items)) + b"".join(struct.pack("<HHII", kind, 0, n, at) for kind, n, at in items)

    table = struct.pack(f"<{len(strings)}I", *string_ats) + b"".join(struct.pack("<I", strings.index(t)) for t in types)
    table += struct.pack("<III", strings.index("VL"), types.index("V"), params_at)
    table += b"".join(struct.pack("<HHI", c, 0, n) for c, n in methods)
    table += struct.pack("<8I", types.index(cls), 1, types.index("Ljava/lang/Object;"), 0, 0xFFFFFFFF, 0, class_data_at, 0)
    header = struct.pack("<11I", 0x70 + len(table) + len(data), 0x70, 0x12345678, 0, 0, map_at, len(strings), ids[0], len(types), ids[1], 1)
    header += struct.pack("<9I", ids[2], 0, 0, len(methods), ids[3], 1, ids[4], len(data), data_at)
    rest = header + table + data
    signed = hashlib.sha1(rest).digest() + rest
    return b"dex\n039\0" + struct.pack("<I", zlib.adler32(signed)) + signed


CLEAN_DEX = dex(chk.BRIDGE_CLASS, ("const", 0, "dualdex_calc"), ("call", 0, SYSTEM, "loadLibrary"))


class TempDirTest(unittest.TestCase):
    def setUp(self):
        d = tempfile.TemporaryDirectory()
        self.addCleanup(d.cleanup)
        self.dir = Path(d.name)

    def assertFails(self, errors, fragment):
        self.assertTrue(any(fragment in e for e in errors), f"{fragment!r} not reported in {errors}")


class ApkTest(TempDirTest):
    def check(self, extra=None, drop=(), manifest=CLEAN_MANIFEST, arm64=None):
        entries = {
            "lib/arm64-v8a/libdualdex_calc.so": elf() if arm64 is None else arm64,
            "lib/x86_64/libdualdex_calc.so": elf(machine=62),
            "AndroidManifest.xml": axml(manifest) if isinstance(manifest, str) else manifest,
            "classes.dex": CLEAN_DEX,
            chk.NOTICES: CLEAN_NOTICES,
            BUNDLE: (REPO / chk.APPROVED_ASSETS[BUNDLE]).read_bytes(),
        }
        entries.update(extra or {})
        apk = self.dir / "a.apk"
        with zipfile.ZipFile(apk, "w") as z:
            for name, data in entries.items():
                if name not in drop:
                    z.writestr(name, data)
        return chk.check_apk(apk, REPO)

    def manifest(self, old, new):
        self.assertIn(old, CLEAN_MANIFEST)
        return self.check(manifest=CLEAN_MANIFEST.replace(old, new, 1))

    def test_clean_apk_passes(self):
        self.assertEqual(self.check(), [])
        self.assertEqual(self.check(manifest=axml(CLEAN_MANIFEST, utf8=True)), [])

    # Native libraries

    def test_unexpected_library_names_fail(self):
        for name in ("lib/arm64-v8a/libmgba_libretro.so", "lib/x86_64/libmelondsds_libretro.so", "lib/arm64-v8a/libc++_shared.so",
                     "lib/arm64-v8a/libdualdex_native.so", "lib/armeabi-v7a/libdualdex_calc.so"):
            with self.subTest(name=name):
                self.assertFails(self.check({name: elf()}), name)

    def test_real_emulator_core_under_the_calculator_name_fails(self):
        errors = self.check(arm64=(REPO / "app/src/main/jniLibs/arm64-v8a/libmgba_libretro.so").read_bytes())
        for expected in ("SONAME is mgba_libretro.so", "missing JNI export", "forbidden emulator symbol: retro_run",
                         "dependency not allowed: libz.so"):
            self.assertFails(errors, expected)

    def test_library_identity(self):
        for expected, library in (
            ("does not match arm64-v8a", elf(machine=62)),
            ("SONAME is mgba_libretro.so", elf(soname="mgba_libretro.so")),
            ("SONAME is None", elf(soname=None)),
            (f"missing JNI export {JNI_EXPORTS[1]}", elf(exports=JNI_EXPORTS[:1] + JNI_EXPORTS[2:])),
            ("missing JNI export", elf(exports=())),
            ("unexpected JNI export Java_com_dualdex_emulator_LibretroHost_run", elf(exports=JNI_EXPORTS + ("Java_com_dualdex_emulator_LibretroHost_run",))),
            ("dependency not allowed: libc++_shared.so", elf(needed=("libc.so", "libc++_shared.so"))),
            ("dynamic library loading: dlopen", elf(imports=("dlopen",))),
            ("not an ELF file", b"MZ"),
            ("malformed", elf()[:100]),
            ("not a 64-bit", b"\x7fELF\x01\x01" + bytes(60)),
        ):
            with self.subTest(expected=expected):
                self.assertFails(self.check(arm64=library), expected)

    def test_jni_exports_must_be_callable_functions(self):
        for reason, overrides in (
            ("not STT_FUNC", {"info": 0x11}),  # GLOBAL OBJECT: a variable
            ("not STT_FUNC", {"info": 0x10}),  # GLOBAL NOTYPE
            ("not STB_GLOBAL", {"info": 0x02}),  # LOCAL FUNC
            ("not STB_GLOBAL", {"info": 0x22}),  # WEAK FUNC
            ("not STV_DEFAULT", {"other": 2}),  # HIDDEN
            ("not STV_DEFAULT", {"other": 3}),  # PROTECTED
            ("not in an executable segment", {"flags": 6}),  # RW
            ("not in an executable segment", {"value": 0x100000}),  # outside every segment
            ("not in an executable segment", {"shndx": 0xFFF1}),  # SHN_ABS
        ):
            with self.subTest(reason=reason, overrides=overrides):
                expected = f"JNI export {JNI_EXPORTS[-1]} is {reason}"
                self.assertFails(self.check(arm64=elf(**overrides)), expected)
                self.assertFails(self.check({"lib/x86_64/libdualdex_calc.so": elf(machine=62, **overrides)}), expected)
        self.assertFails(self.check(arm64=elf(shndx=0)), f"missing JNI export {JNI_EXPORTS[-1]}")

    def test_emulator_symbols_fail_whatever_their_type(self):
        for overrides in ({"info": 0x11}, {"info": 0x02}, {"other": 2}, {"value": 0x100000}):
            with self.subTest(overrides=overrides):
                library = elf(exports=JNI_EXPORTS + ("retro_run",), **overrides)
                self.assertFails(self.check(arm64=library), "forbidden emulator symbol: retro_run")

    def test_emulator_symbols_fail(self):
        for symbol in ("retro_init", "retro_run", "rc_client_create", "mCoreCreate", "_ZN7melonDS3NDSC1Ev", "mgba_version"):
            with self.subTest(symbol=symbol):
                self.assertFails(self.check(arm64=elf(exports=JNI_EXPORTS + (symbol,))), f"forbidden emulator symbol: {symbol}")
                self.assertFails(self.check(arm64=elf(imports=(symbol,))), f"forbidden emulator symbol: {symbol}")
        self.assertFails(self.check(arm64=elf() + b"rcheevos/11.6"), "emulator code marker: rcheevos")

    def test_4k_aligned_segments_fail(self):
        self.assertFails(self.check(arm64=elf(aligns=(0x1000,))), "aligned to 0x1000")
        self.assertFails(self.check(arm64=elf(aligns=(0x4000, 0x1000))), "aligned to 0x1000")
        self.assertFails(self.check(arm64=elf(aligns=(0x5000,))), "aligned to 0x5000")
        self.assertEqual(self.check(arm64=elf(aligns=(0x10000,))), [])

    def test_hidden_executable_payload_fails(self):
        for name in ("assets/libmgba_libretro.so", "assets/plugin.dex", "assets/update.APK", "res/raw/x.jar"):
            with self.subTest(name=name):
                self.assertFails(self.check({name: b"x"}), name)
        for name, data in (("assets/core.dat", elf()), ("res/raw/font.bin", b"header" + elf()), ("assets/a.json", CLEAN_DEX),
                           ("META-INF/x", b"PK\x03\x04"), ("classes2.dex", CLEAN_DEX + CLEAN_DEX), ("lib/core.dat", elf())):
            with self.subTest(name=name):
                self.assertFails(self.check({name: data}), f"payload: {name}")

    def test_duplicate_entry_fails(self):
        self.check()
        with self.assertWarns(UserWarning), zipfile.ZipFile(self.dir / "a.apk", "a") as z:
            z.writestr("classes.dex", CLEAN_DEX)
        self.assertFails(chk.check_apk(self.dir / "a.apk", REPO), "duplicate entry: classes.dex")

    # Manifest

    def test_permissions_in_merged_manifest_fail(self):
        for tag in ("uses-permission", "uses-permission-sdk-23", "permission"):
            for permission in ("REQUEST_INSTALL_PACKAGES", "INTERNET", "READ_EXTERNAL_STORAGE", "WRITE_EXTERNAL_STORAGE"):
                with self.subTest(tag=tag, permission=permission):
                    entry = f'<{tag} android:name="android.permission.{permission}" /><application '
                    self.assertFails(self.manifest("<application ", entry), f"forbidden <{tag}>: android.permission.{permission}")

    def test_components_in_merged_manifest_fail(self):
        for tag, name in (("provider", "com.dualdex.library.UpdateFileProvider"), ("service", "a.S"), ("receiver", "a.R"),
                          ("activity-alias", "a.A"), ("activity", "com.dualdex.FrontendLaunchActivity")):
            with self.subTest(tag=tag):
                self.assertFails(self.manifest("<activity ", f'<{tag} android:name="{name}" /><activity '), f"forbidden <{tag}>: {name}")

    def test_wrong_application_id_fails_even_when_the_expected_one_is_a_label(self):
        manifest = CLEAN_MANIFEST.replace("DualDex Champions", "com.dualdex.champions").replace(
            'package="com.dualdex.champions"', 'package="com.dualdex.champions.debug"')
        self.assertFails(self.check(manifest=manifest), "application id is 'com.dualdex.champions.debug'")
        self.assertFails(self.manifest(' package="com.dualdex.champions"', ""), "application id is None")

    def test_rom_opening_intent_filter_fails(self):
        errors = self.manifest(LAUNCHER, LAUNCHER + ROM_FILTER)
        self.assertFails(errors, "may only have the launcher intent filter")
        self.assertFails(errors, "forbidden <data>: content application/x-gba-rom")
        view = '<action android:name="android.intent.action.VIEW" /><category '
        self.assertFails(self.manifest("<category ", view), "may only have the launcher intent filter")

    def test_activity_exports(self):
        other = '<activity android:name="com.dualdex.champions.app.Other" {} /><activity '
        for exported in ("", 'android:exported="true"', 'android:exported="false"'):
            with self.subTest(exported=exported):
                self.assertFails(self.manifest("<activity ", other.format(exported)),
                                 "activity not allowed: com.dualdex.champions.app.Other")
        self.assertFails(self.manifest('android:exported="true"', 'android:exported="false"'), "must be exported")
        self.assertFails(self.manifest(LAUNCHER, ""), "may only have the launcher intent filter")
        self.assertFails(self.manifest("app.ChampionsMainActivity", "app.Renamed"), "expected exactly one")

    def test_unreadable_manifest_fails(self):
        self.assertFails(self.check(manifest=b"<manifest/>"), "not a binary XML document")
        self.assertFails(self.check(manifest=axml(CLEAN_MANIFEST)[:60]), "not a binary XML document")
        data = axml(CLEAN_MANIFEST)
        cut = data[:4] + struct.pack("<I", len(data) - 24) + data[8:-24]
        self.assertFails(self.check(manifest=cut), "unbalanced document")

    # DEX

    def test_dynamic_loading_from_core_domain_fails(self):
        domain = "Lcom/dualdex/nuzlocke/NuzlockeStore;"
        for owner, method in ((SYSTEM, "load"), (RUNTIME, "load"), (RUNTIME, "loadLibrary")):
            with self.subTest(owner=owner, method=method):
                code = dex(domain, ("const", 0, "/data/x.so"), ("call", 0, owner, method))
                self.assertFails(self.check({"classes2.dex": code}), f"dynamic code loading: {owner}->{method}")
        code = dex(domain, ("const", 0, "dualdex_calc"), ("call", 0, SYSTEM, "loadLibrary"))
        self.assertFails(self.check({"classes2.dex": code}), f"native load not allowed: {domain} loads dualdex_calc")

    def test_bridge_may_only_load_the_calculator_constant(self):
        load = ("call", 0, SYSTEM, "loadLibrary")
        for code in (
            [("const", 0, "mgba_libretro"), load],
            [("call", 1, SYSTEM, "loadLibrary")],  # the method parameter
            [("const", 1, "dualdex_calc"), load],  # the constant is in another register
            [0x0138, 4, ("const", 0, "dualdex_calc"), load],  # `if-eqz v1` jumps over the constant
        ):
            with self.subTest(code=code):
                errors = self.check({"classes.dex": dex(chk.BRIDGE_CLASS, *code)})
                self.assertFails(errors, "native load not allowed")
                self.assertFails(errors, "found 0")

    def test_class_loaders_and_emulator_classes_fail(self):
        for name in chk.CLASS_LOADERS:
            with self.subTest(name=name):
                code = dex("La/B;", ("call", 0, f"Ldalvik/system/{name};", "<init>"))
                self.assertFails(self.check({"classes2.dex": code}), f"forbidden reference: Ldalvik/system/{name};")
                self.assertFails(self.check({"classes2.dex": dex("La/B;", ("const", 0, f"dalvik.system.{name}"))}), name)
        self.assertFails(self.check({"classes2.dex": dex("Lcom/dualdex/emulator/LibretroHost;")}), "forbidden reference")

    def test_unreadable_dex_fails(self):
        self.assertFails(self.check({"classes.dex": b"dex\n035"}), "not a supported DEX file")
        self.assertFails(self.check({"classes.dex": CLEAN_DEX[:-4]}), "inconsistent DEX header")
        self.assertFails(self.check({"classes.dex": dex(chk.BRIDGE_CLASS, 0x0073)}), "expected one load")
        code = dex(chk.BRIDGE_CLASS, 0x0073, ("const", 0, "dualdex_calc"), ("call", 0, SYSTEM, "loadLibrary"))
        self.assertFails(self.check({"classes.dex": code}), "unknown opcode")

    # Assets

    def test_substituted_assets_fail(self):
        self.assertFails(self.check({BUNDLE: b"void 0;"}), f"{BUNDLE}: sha256")
        placeholder = "MIT License: QuickJS-NG, @smogon/calc, jQuery. Apache-2.0: Kotlin."
        self.assertEqual(chk.check_notices(placeholder, "x"), [])  # keywords alone used to be enough
        self.assertFails(self.check({chk.NOTICES: placeholder}), f"{chk.NOTICES}: sha256")
        self.assertFails(self.check({chk.NOTICES: CLEAN_NOTICES[:-1]}), f"{chk.NOTICES}: sha256")

    def test_copyleft_notice_leak_fails(self):
        for leak in ("mGBA", "melonDS DS", "rcheevos", "GPLv3", "GNU General Public License", "MPL-2.0", "libretro"):
            with self.subTest(leak=leak):
                self.assertFails(self.check({chk.NOTICES: CLEAN_NOTICES + leak.encode()}), "forbidden emulator/copyleft notice")

    def test_missing_entries_fail(self):
        for name in ("AndroidManifest.xml", "classes.dex", chk.NOTICES, BUNDLE, f"lib/x86_64/{chk.CALC_LIB}"):
            with self.subTest(name=name):
                self.assertFails(self.check(drop=(name,)), name)
        self.assertFails(self.check({chk.NOTICES: ""}), "missing required notice")

    def test_missing_or_corrupt_apk_fails(self):
        self.assertFails(chk.check_apk(self.dir / "none.apk", REPO), "not found")
        (self.dir / "bad.apk").write_bytes(b"not a zip")
        self.assertFails(chk.check_apk(self.dir / "bad.apk", REPO), "unreadable")


class SourceTest(TempDirTest):
    def setUp(self):
        super().setUp()
        for module in chk.MODULES:
            shutil.copytree(REPO / module, self.dir / module, ignore=shutil.ignore_patterns("build", ".cxx"))

    def edit(self, path, old, new):
        file = self.dir / path
        text = file.read_text(encoding="utf-8")
        self.assertIn(old, text)
        file.write_text(text.replace(old, new, 1), encoding="utf-8")
        return chk.check_source(self.dir)

    def add(self, path, text):
        file = self.dir / path
        file.parent.mkdir(parents=True, exist_ok=True)
        file.write_text(text, encoding="utf-8")
        return chk.check_source(self.dir)

    def test_real_repo_passes(self):
        self.assertEqual(chk.check_source(REPO), [])
        self.assertEqual(chk.check_source(self.dir), [])

    def test_manifest_permissions_fail(self):
        manifest = "app-champions/src/main/AndroidManifest.xml"
        for permission in ("REQUEST_INSTALL_PACKAGES", "INTERNET", "READ_EXTERNAL_STORAGE"):
            with self.subTest(permission=permission):
                entry = f'<uses-permission android:name="android.permission.{permission}" />\n    <application'
                self.assertFails(self.edit(manifest, "<application", entry), permission)

    def test_rom_opening_intent_filter_fails(self):
        manifest = "app-champions/src/main/AndroidManifest.xml"
        errors = self.edit(manifest, "</intent-filter>", "</intent-filter>" + ROM_FILTER)
        self.assertFails(errors, "may only have the launcher intent filter")
        self.assertFails(errors, "application/x-gba-rom")

    def test_extra_component_fails(self):
        manifest = "app-champions/src/main/AndroidManifest.xml"
        original = (self.dir / manifest).read_text(encoding="utf-8")
        other = "activity not allowed: com.dualdex.champions.app.Other"
        for entry, expected in (
            ('<activity android:name=".Other" android:exported="true" />', other),
            ('<activity android:name=".Other" android:exported="false" />', other),
            ('<activity android:name="com.dualdex.champions.app.Other" android:exported="false" />', other),
            ('<service android:name=".Sync" />', "forbidden <service>"),
        ):
            with self.subTest(entry=entry):
                self.assertFails(self.edit(manifest, "</activity>", "</activity>" + entry), expected)
                (self.dir / manifest).write_text(original, encoding="utf-8")

    def test_library_or_debug_manifest_permission_fails(self):
        text = ('<manifest xmlns:android="http://schemas.android.com/apk/res/android">'
                '<uses-permission-sdk-23 android:name="android.permission.INTERNET" /></manifest>')
        self.assertFails(self.add("core-calc/src/main/AndroidManifest.xml", text), "INTERNET")
        self.assertFails(self.add("app-champions/src/debug/AndroidManifest.xml", text), "src/debug")

    def test_dynamic_code_loading_fails(self):
        for code in ("val l = DexClassLoader(a, b, c, d)", "System.load(path)", 'System.load("$dir/x.so")',
                     'System . loadLibrary("a" + name)', "Runtime.getRuntime().load(path)", "val f = System::load"):
            for module in chk.MODULES:
                with self.subTest(code=code, module=module):
                    self.assertFails(self.add(f"{module}/src/main/kotlin/X.kt", code), "/X.kt")
                    (self.dir / module / "src/main/kotlin/X.kt").unlink()

    def test_only_the_bridge_may_load_the_calculator(self):
        for module in chk.MODULES:
            self.assertFails(self.add(f"{module}/src/main/kotlin/X.kt", 'System.loadLibrary("dualdex_calc")'), f"{module}/src/main/kotlin/X.kt")
        self.assertFails(self.edit(chk.BRIDGE_SOURCE, '"dualdex_calc"', '"mgba_libretro"'), "native load not allowed")

    def test_native_dlopen_fails(self):
        self.assertFails(self.add("core-calc/src/main/cpp/x.c", "void* h = dlopen(path, 1);"), "dlopen")

    def test_prebuilt_library_fails(self):
        self.assertFails(self.add("app-champions/src/main/jniLibs/x86_64/libmgba_libretro.so", "x"), "libmgba_libretro.so")

    def test_emulator_native_source_fails(self):
        for source in ("libretro_host.c", "pokemon_reader.c"):
            with self.subTest(source=source):
                self.assertFails(self.edit(chk.CMAKE, "    calc_jni.c", f'    calc_jni.c\n    "${{NATIVE_ROOT}}/src/{source}"'), source)
        self.assertFails(self.edit(chk.CMAKE, "find_library", "file(GLOB X ../*)\nfind_library"), "listed explicitly")

    def test_native_link_inputs_are_fixed(self):
        link = "target_link_libraries(dualdex_calc ${log-lib} dl m)"
        for old, new, expected in (
            (link, link + "\ntarget_link_libraries(dualdex_calc rcheevos)", "target_link_libraries(dualdex_calc rcheevos) must be"),
            (link, link + "\nTARGET_LINK_LIBRARIES(dualdex_calc mgba)", "target_link_libraries(dualdex_calc mgba) must be"),
            (link, "target_link_libraries(dualdex_calc ${log-lib} dl m melonds)", "must be"),
            (link, "link_libraries(rcheevos)\n" + link, "command not allowed"),
            (link, 'set_target_properties(dualdex_calc PROPERTIES LINK_FLAGS "-lrcheevos")\n' + link, "command not allowed"),
            (link, 'set(CMAKE_SHARED_LINKER_FLAGS "-lrcheevos")\n' + link, "must be"),
            ("find_library(log-lib log)", "find_library(log-lib mgba)", "must be"),
            ("target_link_libraries(", "#[[\ntarget_link_libraries(", "bracket"),
            ('"-Wl,-z,max-page-size=16384"', '"-Wl,-z,max-page-size=4096"', "must be"),
            ("target_link_options(", "# target_link_options(", "expected exactly one target_link_options"),
        ):
            with self.subTest(new=new):
                original = (self.dir / chk.CMAKE).read_text(encoding="utf-8")
                self.assertFails(self.edit(chk.CMAKE, old, new), expected)
                (self.dir / chk.CMAKE).write_text(original, encoding="utf-8")

    def test_gradle_native_flags_are_fixed(self):
        build = "core-calc/build.gradle.kts"
        self.assertFails(self.edit(build, '"-Wextra"', '"-Wextra", "-DCMAKE_SHARED_LINKER_FLAGS=-lrcheevos"'), "native build flag not allowed")
        self.assertFails(self.edit(build, f'arguments("{chk.FLEXIBLE_PAGES_FLAG}")', ""), f"missing {chk.FLEXIBLE_PAGES_FLAG}")

    def test_dependency_outside_the_scanned_modules_fails(self):
        for module, old in (("app-champions", 'project(":core-calc")'), ("core-calc", 'project(":core-domain")')):
            self.assertFails(self.edit(f"{module}/build.gradle.kts", old, 'project(":app")'), "must not depend on :app")
        self.assertFails(
            self.edit("core-domain/build.gradle.kts", "dependencies {", 'dependencies {\n    api(project(path = ":core-ui"))'),
            "must not depend on :core-ui")

    def test_notice_leak_and_missing_files_fail(self):
        notices = f"app-champions/src/main/{chk.NOTICES}"
        self.assertFails(self.edit(notices, "## 3.", "## rcheevos\n\n## 3."), "rcheevos")
        (self.dir / notices).unlink()
        self.assertFails(chk.check_source(self.dir), "missing")


if __name__ == "__main__":
    unittest.main()
