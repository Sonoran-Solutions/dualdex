#!/usr/bin/env python3
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import check_proguard_jni_rules as chk

GOOD_RULES = """
-keepclasseswithmembernames class * { native <methods>; }
-keep class com.dualdex.a.Foo { *; }
-keep class com.dualdex.a.Bar_baz { <init>(...); }
"""
C_SRC = """
JNIEXPORT void JNICALL Java_com_dualdex_a_Foo_nativeGo(JNIEnv* e, jobject t) {}
static void f(JNIEnv* env) { (*env)->FindClass(env, "com/dualdex/a/Bar_baz"); (*env)->FindClass(env, "java/lang/String"); }
"""


CALC_RULES = """
-keepclasseswithmembernames class * { native <methods>; }
-keep class com.dualdex.calc.Bridge { *; }
"""
CALC_SRC = "JNIEXPORT void JNICALL Java_com_dualdex_calc_Bridge_nativeGo(JNIEnv* e, jobject t) {}"


class ProguardJniRulesTest(unittest.TestCase):
    def make(self, rules, src=C_SRC, calc_rules=CALC_RULES):
        d = tempfile.TemporaryDirectory()
        self.addCleanup(d.cleanup)
        root = Path(d.name)
        (root / "app/src/main/cpp").mkdir(parents=True)
        (root / "native/src").mkdir(parents=True)
        (root / "app/src/main/cpp/x.c").write_text(src)
        if rules is not None:
            (root / "app/proguard-rules.pro").write_text(rules)
        (root / "core-calc/src/main/cpp").mkdir(parents=True)
        (root / "core-calc/src/main/cpp/y.c").write_text(CALC_SRC)
        if calc_rules is not None:
            (root / "core-calc/consumer-rules.pro").write_text(calc_rules)
        return root

    def test_valid_passes(self):
        self.assertEqual(chk.check(self.make(GOOD_RULES)), [])

    def test_missing_class_fails_with_citation(self):
        errs = chk.check(self.make(GOOD_RULES.replace("Foo", "Other")))
        self.assertEqual(len(errs), 1)
        self.assertIn("com.dualdex.a.Foo", errs[0])
        self.assertIn("app/src/main/cpp/x.c", errs[0])

    def test_library_consumer_rules_are_required(self):
        self.assertIn("core-calc/consumer-rules.pro: file missing", chk.check(self.make(GOOD_RULES, calc_rules=None)))
        errs = chk.check(self.make(GOOD_RULES, calc_rules=CALC_RULES.replace("Bridge", "Other")))
        self.assertEqual(len(errs), 1)
        self.assertIn("com.dualdex.calc.Bridge", errs[0])

    def test_missing_rules_file_fails(self):
        self.assertIn("file missing", chk.check(self.make(None))[0])

    def test_missing_native_rule_fails(self):
        rules = GOOD_RULES.replace("-keepclasseswithmembernames class * { native <methods>; }", "")
        self.assertTrue(any("native" in e for e in chk.check(self.make(rules))))

    def test_commented_keep_does_not_count(self):
        rules = GOOD_RULES.replace("-keep class com.dualdex.a.Foo", "# -keep class com.dualdex.a.Foo")
        self.assertTrue(any("a.Foo" in e for e in chk.check(self.make(rules))))

    def test_commented_native_rule_does_not_count(self):
        rules = GOOD_RULES.replace("-keepclasseswithmembernames", "# -keepclasseswithmembernames")
        self.assertTrue(any("missing -keepclasseswithmembernames" in e for e in chk.check(self.make(rules))))
        rules = GOOD_RULES.replace("{ native <methods>; }", "{\n    # native <methods>;\n}")
        self.assertTrue(any("missing -keepclasseswithmembernames" in e for e in chk.check(self.make(rules))))

    def test_allowobfuscation_fails(self):
        for old, new, expected in (
            ("-keep class com.dualdex.a.Foo", "-keep,allowobfuscation class com.dualdex.a.Foo", "allowobfuscation on JNI class"),
            ("-keep class com.dualdex.a.Foo", "-keep, allowshrinking ,allowobfuscation class com.dualdex.a.Foo", "no -keep for"),
            ("-keepclasseswithmembernames class", "-keepclasseswithmembernames,allowobfuscation class", "on native <methods>"),
        ):
            with self.subTest(new=new):
                self.assertTrue(any(expected in e for e in chk.check(self.make(GOOD_RULES.replace(old, new)))))

    def test_rule_that_does_not_keep_the_class_name_fails(self):
        for new in ("-keepclassmembers class com.dualdex.a.Foo", "-keep class com.dualdex.a.Foo$Inner"):
            with self.subTest(new=new):
                rules = GOOD_RULES.replace("-keep class com.dualdex.a.Foo", new)
                self.assertTrue(any("no -keep for JNI class com.dualdex.a.Foo" in e for e in chk.check(self.make(rules))))

    def test_underscore_escape_decoding(self):
        self.assertEqual(chk.native_class_from_symbol("com_dualdex_a_Bar_1baz_nativeX"), "com.dualdex.a.Bar_baz")
        self.assertEqual(chk.decode_symbol("com_dualdex_a_B_1c_m"), ["com", "dualdex", "a", "B_c", "m"])

    def test_real_repo_passes(self):
        root = Path(__file__).resolve().parents[2]
        self.assertEqual(chk.check(root), [])


if __name__ == "__main__":
    unittest.main()
