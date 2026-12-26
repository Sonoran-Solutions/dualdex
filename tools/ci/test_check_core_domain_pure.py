#!/usr/bin/env python3
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import check_core_domain_pure as chk


class CoreDomainPureTest(unittest.TestCase):
    def errors(self, source, source_set="main"):
        with tempfile.TemporaryDirectory() as d:
            root = Path(d)
            for name, text in (("main", "package a\n"), (source_set, source)):
                path = root / chk.SOURCES / name / "kotlin/A.kt"
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text(text)
            return chk.check(root)

    def test_pure_source_passes(self):
        self.assertEqual(self.errors("import java.io.File\nval androidVersion = x.android.y\n"), [])

    def test_android_references_fail(self):
        for line in ("import android.content.Context", "import androidx.annotation.Keep",
                     "val x = android.os.Build.VERSION.SDK_INT", "import com.google.android.material.R",
                     "import dalvik.system.DexFile"):
            for source_set in ("main", "test"):
                with self.subTest(line=line, source_set=source_set):
                    self.assertEqual(len(self.errors(line, source_set)), 1)

    def test_missing_sources_fail(self):
        with tempfile.TemporaryDirectory() as d:
            self.assertTrue(chk.check(Path(d)))

    def test_real_repo_passes(self):
        self.assertEqual(chk.check(Path(__file__).resolve().parents[2]), [])


if __name__ == "__main__":
    unittest.main()
