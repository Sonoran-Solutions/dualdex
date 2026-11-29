#!/usr/bin/env python3
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import check_apk_assets_audit as chk

BASE = {
    "classes.dex": b"dex",
    "resources.arsc": b"arsc",
    "assets/a.json": b"{}",
    "assets/b.json": b"[]",
    "lib/arm64-v8a/libx.so": b"arm-x",
    "lib/x86_64/libx.so": b"x86-x",
}


class ApkAuditTest(unittest.TestCase):
    def apk(self, extra=None, drop=()):
        d = tempfile.TemporaryDirectory()
        self.addCleanup(d.cleanup)
        p = Path(d.name) / "t.apk"
        files = {k: v for k, v in BASE.items() if k not in drop}
        files.update(extra or {})
        with zipfile.ZipFile(p, "w", zipfile.ZIP_DEFLATED) as z:
            for k, v in files.items():
                z.writestr(k, v)
        return p

    def test_clean_passes(self):
        errs, sizes = chk.audit(self.apk(), 64)
        self.assertEqual(errs, [])
        self.assertEqual(sizes["dex"], 3)

    def test_forbidden_rejected(self):
        for name in ("assets/rom.gba", "assets/x.sav", "assets/k.keystore", "signing.properties", "assets/a.SS3"):
            errs, _ = chk.audit(self.apk({name: b"z"}), 64)
            self.assertTrue(any("forbidden" in e and name in e for e in errs), name)

    def test_duplicate_asset_rejected(self):
        errs, _ = chk.audit(self.apk({"assets/copy/a.json": b"{}"}), 64)
        self.assertTrue(any("duplicate asset" in e for e in errs))

    def test_duplicate_lib_same_abi_rejected_but_cross_abi_ok(self):
        errs, _ = chk.audit(self.apk({"lib/arm64-v8a/liby.so": b"arm-x"}), 64)
        self.assertTrue(any("duplicate native lib" in e for e in errs))
        errs, _ = chk.audit(self.apk({"lib/x86_64/liby.so": b"other"}), 64)
        self.assertEqual(errs, [])

    def test_oversized_rejected(self):
        errs, _ = chk.audit(self.apk(), 0.000001)
        self.assertTrue(any("exceeds ceiling" in e for e in errs))


if __name__ == "__main__":
    unittest.main()
