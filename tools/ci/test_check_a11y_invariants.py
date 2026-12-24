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


class RuleAssertions(unittest.TestCase):
    def assertRule(self, rule, screen, **extra):
        found = problems(screen, **extra)
        self.assertEqual(len(found), 1, found)
        self.assertIn(f" {rule} ", found[0])

    def assertClean(self, screen, **extra):
        self.assertEqual(problems(screen, **extra), [])


class ViewRules(RuleAssertions):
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


class Bypasses(RuleAssertions):
    """Constructions that an earlier version of the gate let through."""

    CLICK = "setOnClickListener { go() }"

    def test_blank_helper_description_is_rejected(self):
        for value in ('""', '"   "', '"\\t\\u0020"', '""""""', '""" """', "null", 'description = ""'):
            for call in ("makeControl", "AccessibilityHelpers.makeControl"):
                with self.subTest(value=value, call=call):
                    self.assertRule("R1", f"val v = ImageView(context).apply {{ {call}(this, {value}); {self.CLICK} }}")
                    self.assertRule("R1", f"fun f() {{ val v = ImageView(context)\n{call}(v, {value})\nv.{self.CLICK} }}")
        self.assertClean(f'val v = ImageView(context).apply {{ makeControl(view = this, description = "Go"); {self.CLICK} }}')
        self.assertClean(f'val v = ImageView(context).apply {{ makeControl(this, "$a, ${{b(1, "x")}}"); {self.CLICK} }}')

    def test_whitespace_description_is_rejected(self):
        self.assertRule("R1", f'val v = ImageView(context).apply {{ contentDescription = "  "; {self.CLICK} }}')

    def test_description_of_another_view_is_not_credited(self):
        for other in ('icon.contentDescription = "Icon"', 'icon?.contentDescription = "Icon"',
                      'makeControl(icon, "Icon")', 'icon.apply { contentDescription = "Icon" }',
                      'with(icon) { contentDescription = "Icon" }', 'holder.row.contentDescription = "Icon"'):
            with self.subTest(other):
                self.assertRule("R1", f"val row = LinearLayout(context).apply {{ {self.CLICK}; {other} }}")
                self.assertRule("R1", f"fun f() {{ val row = LinearLayout(context)\nrow.{self.CLICK}\n{other} }}")

    def test_every_spelling_of_the_right_receiver_is_credited(self):
        for body in ('.apply { this.contentDescription = "Go"; %s }', '.apply { this@apply.contentDescription = "Go"; %s }',
                     '.also { it.contentDescription = "Go"; it.%s }', '.also { v -> v.contentDescription = "Go"; v.%s }',
                     '.apply { %s }.also { it.contentDescription = "Go" }', '.apply { if (x) { contentDescription = "Go" }; %s }',
                     '.apply { this.apply { contentDescription = "Go" }; %s }'):
            with self.subTest(body):
                self.assertClean("val row = LinearLayout(context)" + body % self.CLICK)
        for later in ('row.contentDescription = "Go"', 'row?.contentDescription = "Go"', 'this.row.contentDescription = "Go"',
                      'row.apply { contentDescription = "Go" }', 'with(row) { contentDescription = "Go" }',
                      'row.also { it.contentDescription = "Go" }'):
            with self.subTest(later):
                self.assertClean(f"fun f() {{ val row = LinearLayout(context)\nrow.{self.CLICK}\n{later} }}")

    def test_implicit_receiver_inside_also_is_another_view(self):
        self.assertRule("R1", f'val row = LinearLayout(context).also {{ contentDescription = "Outer"; it.{self.CLICK} }}')

    def test_description_only_inside_a_listener_is_rejected(self):
        for listener in ('icon.setOnClickListener { icon.contentDescription = "Later" }',
                         'icon.setOnLongClickListener { icon.contentDescription = "Later"; true }',
                         'icon.setOnClickListener(View.OnClickListener { icon.contentDescription = "Later" })',
                         'icon.setOnClickListener(object : View.OnClickListener { override fun onClick(v: View) { icon.contentDescription = "Later" } })',
                         f'icon.{self.CLICK}\nicon.setOnFocusChangeListener {{ _, _ -> icon.contentDescription = "Later" }}',
                         f'icon.{self.CLICK}\nother.setOnClickListener {{ AccessibilityHelpers.makeControl(icon, "Later") }}'):
            with self.subTest(listener):
                self.assertRule("R1", f"fun f() {{ val icon = ImageView(context)\n{listener} }}")
                self.assertClean(f'fun f() {{ val icon = ImageView(context)\n{listener}\nicon.contentDescription = "Now" }}')

    def test_scope_function_inside_a_listener_is_rejected(self):
        for scope in ('icon.apply { contentDescription = "Later" }', 'with(icon) { contentDescription = "Later" }',
                      'icon.also { it.contentDescription = "Later" }', 'icon.run { makeControl(this, "Later") }'):
            for listener in (f"icon.setOnClickListener {{ {scope} }}", f"icon.setOnLongClickListener {{ {scope}; true }}",
                             f"icon.{self.CLICK}\nother.setOnClickListener {{ {scope} }}",
                             f"icon.apply {{ setOnClickListener {{ {scope} }} }}"):
                with self.subTest(listener):
                    self.assertRule("R1", f"fun f() {{ val icon = ImageView(context)\n{listener} }}")
                    self.assertClean(f"fun f() {{ val icon = ImageView(context)\n{listener}\n{scope.replace('Later', 'Now')} }}")
        # What a listener's scope function does later can still make the view clickable or hide it.
        self.assertRule("R1", f"fun f() {{ val icon = ImageView(context)\nother.setOnClickListener {{ icon.apply {{ {self.CLICK} }} }} }}")
        self.assertRule("R4", f"""fun f() {{ val label = TextView(context)
            label.setOnClickListener {{ label.apply {{ importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }} }} }}""")

    def test_labeled_listener_lambda_is_still_a_listener(self):
        for later in ('icon.apply { contentDescription = "Later" }', 'with(icon) { contentDescription = "Later" }',
                      'icon.contentDescription = "Later"'):
            for listener in ("icon.setOnClickListener tap@{ %s }", "icon.setOnClickListener(tap@{ %s })",
                             "icon.setOnClickListener tap@ { %s; return@tap }", "icon.setOnClickListener `on tap`@{ %s }",
                             "icon.setOnClickListener /* why */ tap@ // now\n{ %s }",
                             "icon.setOnLongClickListener _hold1@{ %s; true }", "icon.apply { setOnClickListener tap@{ %s } }"):
                body = listener % later
                with self.subTest(body):
                    self.assertRule("R1", f"fun f() {{ val icon = ImageView(context)\n{body} }}")
                    self.assertClean(f'fun f() {{ val icon = ImageView(context)\n{body}\nicon.contentDescription = "Now" }}')

    def test_labeled_scope_function_still_configures_the_view(self):
        for scope in ("ImageView(context).apply cfg@{ %s }", "ImageView(context).also cfg@{ it.%s }"):
            with self.subTest(scope):
                self.assertRule("R1", "val v = " + scope % self.CLICK)
        self.assertClean(f'val v = ImageView(context).apply cfg@{{ this@cfg.contentDescription = "Go"; {self.CLICK} }}')

    def test_parenthesized_blank_description_is_rejected(self):
        for value in ("(null)", "((null))", '("")', '((""))', '( ( " " ) )', '("""  """)'):
            for body in (f"contentDescription = {value}", f"makeControl(this, {value})", f"makeControl(this, description = {value})"):
                with self.subTest(body):
                    self.assertRule("R1", f"val v = ImageView(context).apply {{ {body}; {self.CLICK} }}")
        for value in ('("Go")', "(name)", '(null) ?: "Go"', '("").plus(name)', '(("") + name)', '(if (x) null else "Go")'):
            with self.subTest(value):
                self.assertClean(f"val v = ImageView(context).apply {{ contentDescription = {value}; {self.CLICK} }}")

    def test_any_constructor_argument_is_recognized(self):
        for argument in ("ctx", "activity", "this", "this@Screen", "parent.context", "requireContext()", "holder.host, null"):
            with self.subTest(argument):
                self.assertRule("R1", f"val v = ImageView({argument}).apply {{ {self.CLICK} }}")
                self.assertRule("R1", f"val v = android.widget.ImageView({argument}).apply {{ {self.CLICK} }}")
        for argument in ("ctx", "activity"):
            self.assertRule("R1", f"val v = ThirdPartyImageView({argument}).apply {{ {self.CLICK} }}")
        found = problems("val v = ImageView(ctx).apply { isClickable = true; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }")
        self.assertEqual([p.split()[1] for p in found], ["R1", "R4"], found)

    def test_custom_view_with_a_null_description_is_not_self_describing(self):
        for value in ("null", '""', '"  "'):
            tile = f"class Tile(context: Context) : View(context) {{ init {{ contentDescription = {value} }} }}"
            with self.subTest(value):
                self.assertRule("R1", f"val t = Tile(ctx).apply {{ {self.CLICK} }}", Tile=tile)
                self.assertRule("R1", "", Tile=tile.replace("init {", f"init {{ {self.CLICK};"))

    def test_clearing_the_description_of_a_control_is_rejected(self):
        tile = 'class Tile(context: Context) : View(context) { init { contentDescription = "Tile" } }'
        self.assertClean(f"val t = Tile(ctx).apply {{ {self.CLICK} }}", Tile=tile)
        self.assertRule("R1", f"val t = Tile(ctx).apply {{ contentDescription = null; {self.CLICK} }}", Tile=tile)
        self.assertRule("R1", f'fun f() {{ val v = ImageView(ctx)\nv.contentDescription = "Go"\nv.{self.CLICK}\nv.contentDescription = null }}')
        self.assertClean("val v = ImageView(ctx).apply { contentDescription = null }")

    def test_custom_view_that_makes_itself_clickable(self):
        tile = "class Tile(context: Context) : FrameLayout(context) { init { " + self.CLICK + " } }"
        self.assertRule("R1", "", Tile=tile)
        self.assertRule("R1", "", Tile=tile.replace("init {", 'val icon = ImageView(context).apply { contentDescription = "Icon" }\ninit {'))
        self.assertClean("", Tile=tile.replace("init {", 'init { contentDescription = "Tile";'))
        self.assertClean("", Tile=tile.replace("FrameLayout", "TextView"))
        # A label is not a handler, and a child's handler is not the container's.
        self.assertClean("", Tile=tile.replace(self.CLICK, "child.setOnClickListener { return@setOnClickListener }"))

    def test_views_declared_in_the_sources_are_recognized_by_name(self):
        tile = "abstract class Base(c: Context) : View(c)\nclass Glyph(c: Context) : Base(c)"
        self.assertRule("R1", f"val g = Glyph(host).apply {{ {self.CLICK} }}", Glyph=tile)

    def test_same_file_name_in_two_directories_is_checked_twice(self):
        bad = f"val v = ImageView(context).apply {{ {self.CLICK} }}"
        found = gate.check({"DualDexTheme.kt": THEME, "DualDexComponents.kt": COMPONENTS, "Row.kt": "", "battle/Row.kt": bad})
        self.assertEqual(len(found), 1, found)
        self.assertTrue(found[0].startswith("battle/Row.kt:1: R1 "), found)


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
            nested = Path(directory, "battle", "tiles", "Bad.kt")
            nested.parent.mkdir(parents=True)
            nested.write_text("val v = ImageView(ctx).apply { isClickable = true }", encoding="utf-8")
            result = self.run_gate("--ui-dir", directory)
            self.assertEqual(result.returncode, 1)
            self.assertIn("battle/tiles/Bad.kt:1: R1", result.stderr)
            nested.unlink()
            Path(directory, "Bad.kt").write_text("val v = ImageView(context).apply { isClickable = true }", encoding="utf-8")
            self.assertEqual(self.run_gate("--ui-dir", directory).returncode, 1)


if __name__ == "__main__":
    unittest.main()
