#!/usr/bin/env python3
"""Synthetic tests for check_a11y_invariants.py: each rule must accept good code and reject bad."""

import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import check_a11y_invariants as gate  # noqa: E402

THEME = "object Spacing { const val touchTarget = 48 }"
COMPONENTS = """
object DualDexComponents {
    fun screenTitle(context: Context) = label(context).apply { isAccessibilityHeading = true }
    fun sectionTitle(context: Context) = label(context).apply { isAccessibilityHeading = true }
    fun pixelSectionBanner(context: Context): View { return row.apply { isAccessibilityHeading = true } }
    fun smallButton(context: Context) = Button(context).apply { minimumHeight = context.dp(48) }
    private fun button(context: Context) = Button(context).apply { minimumHeight = context.dp(DualDexTheme.Spacing.touchTarget) }
    fun styledInput(context: Context) = EditText(context).apply { minimumHeight = context.dp(56) }
    fun menuRow(context: Context) = row.apply { minimumHeight = context.dp(48) }
}
class DualDexNavigationItem(context: Context) : LinearLayout(context) { init { minimumHeight = context.dp(48) } }
class DualDexSegmentedControl(context: Context) : LinearLayout(context) { init { minimumHeight = dp(48) } }
"""


def problems(screen="", components=COMPONENTS, theme=THEME, **extra):
    sources = {"DualDexTheme.kt": theme, "DualDexComponents.kt": components, "Screen.kt": screen}
    sources.update({f"{name}.kt": text for name, text in extra.items()})
    return gate.check(sources)


class ViewRules(unittest.TestCase):
    def assertRule(self, rule, screen, **extra):
        found = problems(screen, **extra)
        self.assertEqual(len(found), 1, found)
        self.assertIn(f" {rule} ", found[0])

    def assertClean(self, screen, **extra):
        self.assertEqual(problems(screen, **extra), [])

    def test_baseline_fixture_is_clean(self):
        self.assertClean("")

    def test_icon_without_description_is_rejected(self):
        for kind in ("ImageView", "ImageButton", "LinearLayout", "FrameLayout", "View"):
            with self.subTest(kind):
                self.assertRule("R1", f"val icon = {kind}(context).apply {{ setOnClickListener {{ go() }} }}")

    def test_long_click_and_is_clickable_count_as_interactive(self):
        self.assertRule("R1", "val v = ImageView(context).apply { setOnLongClickListener { go() } }")
        self.assertRule("R1", "val v = ImageView(context).apply { isClickable = true }")

    def test_described_views_pass(self):
        self.assertClean('val v = ImageView(context).apply { contentDescription = "Close"; setOnClickListener { go() } }')
        self.assertClean("val v = ImageView(context).apply { contentDescription = name; setOnClickListener { go() } }")
        self.assertClean('val v = LinearLayout(context).apply { AccessibilityHelpers.makeControl(this, "Row"); isClickable = true }')

    def test_empty_or_null_description_does_not_count(self):
        for value in ('""', "null"):
            with self.subTest(value):
                self.assertRule("R1", f"val v = ImageView(context).apply {{ contentDescription = {value}; setOnClickListener {{ go() }} }}")

    def test_text_views_and_static_images_need_no_description(self):
        self.assertClean("val v = TextView(context).apply { setOnClickListener { go() } }")
        self.assertClean("val v = ImageView(context).apply { setImageBitmap(b) }")
        self.assertClean("val v = ImageView(context).apply { setOnClickListener(null) }")

    def test_child_description_is_not_credited_to_the_parent(self):
        self.assertRule("R1", """
            val row = LinearLayout(context).apply {
                setOnClickListener { go() }
                addView(ImageView(context).apply { contentDescription = "Icon" })
            }""")

    def test_child_handler_is_not_blamed_on_the_parent(self):
        self.assertClean("""
            val row = LinearLayout(context).apply {
                addView(ImageView(context).apply { contentDescription = "Go"; setOnClickListener { go() } })
            }""")

    def test_description_set_only_on_click_does_not_count(self):
        self.assertRule("R1", 'val v = ImageView(context).apply { setOnClickListener { contentDescription = "Later" } }')

    def test_handler_and_description_attached_through_the_variable(self):
        handler = "fun f() { val v = ImageView(context)\n v.setOnClickListener { go() }\n"
        self.assertRule("R1", handler + "}")
        self.assertClean(handler + 'v.contentDescription = "Close" }')
        self.assertClean(handler + 'AccessibilityHelpers.makeControl(v, "Close") }')

    def test_same_variable_name_in_another_function_does_not_excuse(self):
        self.assertRule("R1", """
            fun a() { val v = ImageView(context).apply { setOnClickListener { go() } } }
            fun b() { val v = ImageView(context); v.contentDescription = "Other" }""")

    def test_comments_and_strings_are_ignored(self):
        self.assertClean("// val v = ImageView(context).apply { setOnClickListener { } }")
        self.assertRule("R1", """val v = ImageView(context).apply {
            // contentDescription = "Close"
            tag = "contentDescription = x }"
            setOnClickListener { go() }
        }""")

    def test_self_describing_custom_view(self):
        tile = 'class TileView(context: Context) : View(context) { fun bind(s: String) { contentDescription = s } }'
        mute = "class TileView(context: Context) : View(context) { fun bind(s: String) { invalidate() } }"
        use = "val t = TileView(context).apply { setOnClickListener { go() } }"
        self.assertClean(use, TileView=tile)
        self.assertRule("R1", use, TileView=mute)

    def test_describing_only_a_child_is_not_self_describing(self):
        self.assertRule("R1", "val t = TileView(context).apply { setOnClickListener { go() } }", TileView="""
            class TileView(context: Context) : FrameLayout(context) {
                val icon = ImageView(context).apply { contentDescription = "Icon" }
            }""")

    def test_hidden_clickable_view_is_rejected(self):
        for value in ("IMPORTANT_FOR_ACCESSIBILITY_NO", "View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS"):
            with self.subTest(value):
                self.assertRule("R4", f"val v = TextView(context).apply {{ setOnClickListener {{ go() }}; importantForAccessibility = {value} }}")
        self.assertRule("R4", """fun f() { val v = TextView(context).apply { setOnClickListener { go() } }
            v.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }""")

    def test_decorative_view_may_be_hidden(self):
        self.assertClean("val v = ImageView(context).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }")


class FactoryRules(unittest.TestCase):
    def test_short_or_missing_minimum_height_is_rejected(self):
        for old, new in (("dp(56)", "dp(40)"), ("minimumHeight = context.dp(56)", "textSize = 12f")):
            with self.subTest(new):
                found = problems(components=COMPONENTS.replace(old, new))
                self.assertEqual(len(found), 1, found)
                self.assertIn("R2 `fun styledInput(`", found[0])

    def test_shrinking_the_shared_token_is_rejected(self):
        found = problems(theme=THEME.replace("48", "44"))
        self.assertTrue(any("Spacing.touchTarget is 44" in p for p in found), found)
        self.assertTrue(any("private fun button(" in p for p in found), found)

    def test_removed_factory_fails_closed(self):
        found = problems(components=COMPONENTS.replace("fun menuRow(", "fun renamedRow("))
        self.assertEqual(len(found), 1, found)
        self.assertIn("not found", found[0])

    def test_unmarked_shared_heading_is_rejected(self):
        found = problems(components=COMPONENTS.replace("isAccessibilityHeading = true", "textSize = 1f", 1))
        self.assertEqual(len(found), 1, found)
        self.assertIn("R3 `fun screenTitle(`", found[0])

    def test_local_section_header(self):
        bad = "private fun sectionHeader(text: String) = TextView(context).apply { textSize = 12f }"
        found = problems(bad)
        self.assertEqual(len(found), 1, found)
        self.assertIn(" R3 ", found[0])
        self.assertEqual(problems(bad.replace("textSize = 12f", "isAccessibilityHeading = true")), [])


class CommandLine(unittest.TestCase):
    def run_gate(self, *args):
        return subprocess.run([sys.executable, gate.__file__, *args], capture_output=True, text=True, timeout=60)

    def test_repository_passes(self):
        result = self.run_gate()
        self.assertEqual(result.returncode, 0, result.stderr)

    def test_violation_and_empty_directory_exit_nonzero(self):
        with tempfile.TemporaryDirectory() as directory:
            self.assertEqual(self.run_gate("--ui-dir", directory).returncode, 1)
            for name, text in (("DualDexTheme.kt", THEME), ("DualDexComponents.kt", COMPONENTS)):
                Path(directory, name).write_text(text, encoding="utf-8")
            self.assertEqual(self.run_gate("--ui-dir", directory).returncode, 0)
            Path(directory, "Bad.kt").write_text("val v = ImageView(context).apply { isClickable = true }", encoding="utf-8")
            self.assertEqual(self.run_gate("--ui-dir", directory).returncode, 1)


if __name__ == "__main__":
    unittest.main()
