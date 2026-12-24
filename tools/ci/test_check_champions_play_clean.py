#!/usr/bin/env python3
import shutil
import struct
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import check_champions_play_clean as chk

REPO = Path(__file__).resolve().parents[2]
CLEAN_NOTICES = "MIT License: QuickJS-NG, @smogon/calc. Apache-2.0: Kotlin. PROVIDED AS IS, EXPRESS OR IMPLIED."
CLEAN_STRINGS = ["manifest", "package", chk.APPLICATION_ID, "application", "activity", "android.intent.action.MAIN"]


def axml(strings, utf8=False):
    """Minimal binary XML document holding only a string pool."""
    offsets, blob = [], b""
    for s in strings:
        offsets.append(len(blob))
        if utf8:
            raw = s.encode()
            blob += bytes([len(s), len(raw)]) + raw + b"\0"
        else:
            blob += struct.pack("<H", len(s)) + s.encode("utf-16-le") + b"\0\0"
    start = 28 + 4 * len(strings)
    pool = struct.pack("<HHIIIIII", 1, 28, start + len(blob), len(strings), 0, 0x100 if utf8 else 0, start, 0)
    pool += b"".join(struct.pack("<I", o) for o in offsets) + blob
    return struct.pack("<HHI", 3, 8, 8 + len(pool)) + pool


class TempDirTest(unittest.TestCase):
    def setUp(self):
        d = tempfile.TemporaryDirectory()
        self.addCleanup(d.cleanup)
        self.dir = Path(d.name)

    def assertFails(self, errors, fragment):
        self.assertTrue(any(fragment in e for e in errors), f"{fragment!r} not reported in {errors}")


class ApkTest(TempDirTest):
    def check(self, extra=None, drop=(), **replace):
        entries = {f"lib/{abi}/{chk.CALC_LIB}": b"\x7fELF" for abi in chk.ABIS}
        entries.update({
            "AndroidManifest.xml": replace.get("manifest", axml(CLEAN_STRINGS)),
            "classes.dex": replace.get("dex", b"dex\n035 Lcom/dualdex/champions/app/ChampionsMainActivity;"),
            chk.NOTICES: replace.get("notices", CLEAN_NOTICES),
        })
        entries.update(extra or {})
        apk = self.dir / "a.apk"
        with zipfile.ZipFile(apk, "w") as z:
            for name, data in entries.items():
                if name not in drop:
                    z.writestr(name, data)
        return chk.check_apk(apk)

    def test_clean_apk_passes(self):
        self.assertEqual(self.check(), [])
        self.assertEqual(self.check(manifest=axml(CLEAN_STRINGS, utf8=True)), [])
        self.assertEqual(self.check({"lib/arm64-v8a/libc++_shared.so": b"x"}), [])

    def test_emulator_libraries_fail(self):
        for name in ("lib/arm64-v8a/libmgba_libretro.so", "lib/x86_64/libmelondsds_libretro.so",
                     "lib/arm64-v8a/libdualdex_native.so", "lib/armeabi-v7a/libdualdex_calc.so"):
            with self.subTest(name=name):
                self.assertFails(self.check({name: b"x"}), name)

    def test_hidden_executable_payload_fails(self):
        for name in ("assets/libmgba_libretro.so", "assets/plugin.dex", "assets/update.APK", "res/raw/x.jar"):
            with self.subTest(name=name):
                self.assertFails(self.check({name: b"x"}), name)

    def test_permissions_in_merged_manifest_fail(self):
        for permission in ("REQUEST_INSTALL_PACKAGES", "INTERNET", "READ_EXTERNAL_STORAGE", "WRITE_EXTERNAL_STORAGE"):
            for utf8 in (False, True):
                with self.subTest(permission=permission, utf8=utf8):
                    name = f"android.permission.{permission}"
                    data = axml(CLEAN_STRINGS + ["uses-permission", name], utf8)
                    self.assertFails(self.check(manifest=data), name)

    def test_updater_provider_and_frontend_activity_fail(self):
        for name in ("provider", "com.dualdex.library.UpdateFileProvider", "com.dualdex.FrontendLaunchActivity"):
            with self.subTest(name=name):
                self.assertFails(self.check(manifest=axml(CLEAN_STRINGS + [name])), name)

    def test_unreadable_or_foreign_manifest_fails(self):
        self.assertFails(self.check(manifest=b"<manifest/>"), "AndroidManifest.xml")
        self.assertFails(self.check(manifest=axml(CLEAN_STRINGS)[:60]), "AndroidManifest.xml")
        self.assertFails(self.check(manifest=axml(["manifest", "com.dualdex"])), "application id")

    def test_forbidden_dex_references_fail(self):
        for ref in (b"Ldalvik/system/DexClassLoader;", b"Lcom/dualdex/emulator/LibretroHost;"):
            with self.subTest(ref=ref):
                self.assertFails(self.check(dex=b"dex\n035" + ref), "forbidden reference")

    def test_copyleft_notice_leak_fails(self):
        for leak in ("mGBA", "melonDS DS", "rcheevos", "GPLv3", "GNU General Public License", "MPL-2.0", "libretro"):
            with self.subTest(leak=leak):
                self.assertFails(self.check(notices=f"{CLEAN_NOTICES}\n## {leak}\n"), "forbidden emulator/copyleft notice")

    def test_missing_entries_fail(self):
        for name in ("AndroidManifest.xml", "classes.dex", chk.NOTICES, f"lib/x86_64/{chk.CALC_LIB}"):
            with self.subTest(name=name):
                self.assertFails(self.check(drop=(name,)), name)
        self.assertFails(self.check(notices=""), "missing required notice")

    def test_missing_or_corrupt_apk_fails(self):
        self.assertFails(chk.check_apk(self.dir / "none.apk"), "not found")
        (self.dir / "bad.apk").write_bytes(b"not a zip")
        self.assertFails(chk.check_apk(self.dir / "bad.apk"), "unreadable")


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

    def test_constant_library_load_passes(self):
        self.assertEqual(self.add("core-calc/src/main/kotlin/X.kt", 'System.loadLibrary("dualdex_calc")'), [])

    def test_native_dlopen_fails(self):
        self.assertFails(self.add("core-calc/src/main/cpp/x.c", "void* h = dlopen(path, 1);"), "dlopen")

    def test_prebuilt_library_fails(self):
        self.assertFails(self.add("app-champions/src/main/jniLibs/x86_64/libmgba_libretro.so", "x"), "libmgba_libretro.so")

    def test_emulator_native_source_fails(self):
        for source in ("libretro_host.c", "pokemon_reader.c"):
            with self.subTest(source=source):
                self.assertFails(self.edit(chk.CMAKE, "    calc_jni.c", f'    calc_jni.c\n    "${{NATIVE_ROOT}}/src/{source}"'), source)
        self.assertFails(self.edit(chk.CMAKE, "find_library", "file(GLOB X ../*)\nfind_library"), "listed explicitly")

    def test_dependency_on_emulator_app_fails(self):
        self.assertFails(
            self.edit("app-champions/build.gradle.kts", 'project(":core-calc")', 'project(":app")'), "must not depend on :app")

    def test_notice_leak_and_missing_files_fail(self):
        notices = f"app-champions/src/main/{chk.NOTICES}"
        self.assertFails(self.edit(notices, "## 3.", "## rcheevos\n\n## 3."), "rcheevos")
        (self.dir / notices).unlink()
        self.assertFails(chk.check_source(self.dir), "missing")


if __name__ == "__main__":
    unittest.main()
