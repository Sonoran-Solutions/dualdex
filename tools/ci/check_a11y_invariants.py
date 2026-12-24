#!/usr/bin/env python3
"""Static accessibility gate for the companion UI (app/src/main/java/com/dualdex/companion/ui).

The companion builds its views in Kotlin, so no layout linter sees them. This gate checks the four
rules that regress silently:

  R1  A container, image or custom-drawn view with a click handler sets `contentDescription`
      (or calls AccessibilityHelpers.makeControl, which requires one).
  R2  The shared button/chip/tab factories keep a minimum height of at least 48 dp.
  R3  Screen titles and section headers are marked as accessibility headings.
  R4  A clickable view is never hidden from accessibility services.

It is a lexical check over one view-construction block at a time, not a Kotlin parser. A click
handler attached to a variable outside its construction block (R1) is matched by variable name.
Views reached only through a local helper's return value or a holder property are not seen.
"""

import argparse
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
UI_DIR = "app/src/main/java/com/dualdex/companion/ui"
MIN_TARGET_DP = 48

# Views that speak their own text need no description. Everything else that is clickable does.
TEXT_VIEWS = {"TextView", "Button", "EditText", "CheckBox", "Switch", "RadioButton", "ToggleButton"}
VIEW_CTOR = re.compile(r"\b((?:[A-Z]\w*)?(?:View|Layout|Button|Text|Bar|Box|Switch))\s*\(\s*(?:context|this\.context)\b")
HANDLER = re.compile(r"\bsetOn(?:Long)?ClickListener\b(?!\s*\(\s*null\s*\))|\bisClickable\s*=\s*true\b")
DESCRIBED = re.compile(r"\bcontentDescription\s*=(?!\s*(?:null\b|\"\"))|\bmakeControl\s*\(")
HIDDEN = re.compile(r"\bimportantForAccessibility\s*=\s*(?:View\.)?IMPORTANT_FOR_ACCESSIBILITY_NO(?:_HIDE_DESCENDANTS)?\b")
HEADING = re.compile(r"\bisAccessibilityHeading\s*=\s*true\b")
MIN_HEIGHT = re.compile(r"\bminimumHeight\s*=\s*(?:\w+\.)?dp\(\s*([\w.]+)\s*\)")

# (file, declaration) of every shared factory whose result the user taps.
TOUCH_FACTORIES = [
    ("DualDexComponents.kt", "fun smallButton("),
    ("DualDexComponents.kt", "private fun button("),
    ("DualDexComponents.kt", "fun styledInput("),
    ("DualDexComponents.kt", "fun menuRow("),
    ("DualDexComponents.kt", "class DualDexNavigationItem("),
    ("DualDexComponents.kt", "class DualDexSegmentedControl("),
]
HEADING_FACTORIES = [
    ("DualDexComponents.kt", "fun screenTitle("),
    ("DualDexComponents.kt", "fun sectionTitle("),
    ("DualDexComponents.kt", "fun pixelSectionBanner("),
]
# Local helpers named like a title or section header must mark headings as well.
LOCAL_HEADING = re.compile(r"\bfun\s+(title|screenTitle|sectionTitle|sectionHeader)\s*\(")


def mask(source):
    """Blanks comments and string contents, keeping offsets, so braces and words in them don't count.

    String quotes stay, and a non-empty literal keeps one filler character, so an empty
    contentDescription is still distinguishable from a real one.
    """
    out = list(source)
    i, n = 0, len(source)

    def blank(start, end, keep_first=False):
        for k in range(start, min(end, n)):
            if out[k] != "\n":
                out[k] = " "
        if keep_first and start < end:
            out[start] = "x"

    def string_end(start):
        if source.startswith('"""', start):
            end = source.find('"""', start + 3)
            return (n if end < 0 else end + 3), 3
        k = start + 1
        while k < n and source[k] not in '"\n':
            if source[k] == "\\":
                k += 2
            elif source.startswith("${", k):
                k = template_end(k + 2)
            else:
                k += 1
        return min(k + 1, n), 1

    def template_end(k):
        depth = 1
        while k < n and depth:
            if source[k] == '"':
                k = string_end(k)[0]
                continue
            depth += {"{": 1, "}": -1}.get(source[k], 0)
            k += 1
        return k

    while i < n:
        if source.startswith("//", i):
            end = source.find("\n", i)
            end = n if end < 0 else end
            blank(i, end)
            i = end
        elif source.startswith("/*", i):
            end = source.find("*/", i + 2)
            end = n if end < 0 else end + 2
            blank(i, end)
            i = end
        elif source[i] == '"':
            end, quote = string_end(i)
            blank(i + quote, end - quote, keep_first=True)
            i = end
        elif source[i] == "'":
            match = re.match(r"'(?:\\u[0-9a-fA-F]{4}|\\.|[^'\\\n])'", source[i:])
            if match:
                blank(i + 1, i + match.end() - 1)
                i += match.end()
            else:
                i += 1
        else:
            i += 1
    return "".join(out)


def closing(text, start):
    """Offset just past the bracket that closes text[start]."""
    pairs = {"(": ")", "{": "}", "[": "]"}
    stack = []
    for i in range(start, len(text)):
        if text[i] in pairs:
            stack.append(pairs[text[i]])
        elif stack and text[i] == stack[-1]:
            stack.pop()
            if not stack:
                return i + 1
    return len(text)


def blocks(text):
    """Yields (offset, type name, variable or None, own text) for each view construction.

    `own text` is the trailing `.apply { ... }` with nested view constructions removed, so a child's
    click handler or description is never credited to its parent.
    """
    spans = []
    for match in VIEW_CTOR.finditer(text):
        if re.search(r"\b(?:class|fun|is|as\??|:)\s+$", text[max(0, match.start() - 8):match.start()]):
            continue
        end = closing(text, text.index("(", match.start()))
        start = match.start()
        anonymous = re.match(r"\s*\{", text[end:]) if re.search(r"\bobject\s*:\s*$", text[:start]) else None
        if anonymous:
            end = closing(text, end + anonymous.end() - 1)
        while True:
            trailing = re.match(r"\s*\.(?:apply|also)\s*\{", text[end:])
            if not trailing:
                break
            end = closing(text, end + trailing.end() - 1)
        line_start = text.rfind("\n", 0, start) + 1
        name = re.search(r"(?:va[lr]\s+)?(\w+)(?:\s*:\s*[\w<>?.]+)?\s*=\s*(?:object\s*:\s*)?$", text[line_start:start])
        # `fun row(): View = LinearLayout(...)` matches the return type, not a variable.
        variable = name.group(1) if name and not name.group(1)[0].isupper() else None
        spans.append((start, end, match.group(1), variable))
    for start, end, kind, name in spans:
        own = list(text[start:end])
        for other_start, other_end, _, _ in spans:
            if start < other_start and other_end <= end:
                for k in range(other_start - start, other_end - start):
                    if own[k] != "\n":
                        own[k] = " "
        yield start, kind, name, "".join(own)


def without_listener_bodies(own):
    """What a click does later is not part of how the view is described or hidden now."""
    out = own
    for match in reversed(list(re.finditer(r"\bsetOn\w+Listener\s*\{", own))):
        end = closing(own, match.end() - 1)
        out = out[:match.end()] + re.sub(r"[^\n]", " ", own[match.end():end - 1]) + out[end - 1:]
    return out


def enclosing_scope(text, offset):
    """The innermost brace block around offset, where a local view variable is visible."""
    depth = 0
    for i in range(offset - 1, -1, -1):
        if text[i] == "}":
            depth += 1
        elif text[i] == "{":
            if depth == 0:
                return i, closing(text, i)
            depth -= 1
    return 0, len(text)


def self_describing_classes(sources):
    """Custom views that set their own contentDescription, not merely one on a child they build."""
    names = set()
    for source in sources.values():
        text = mask(source)
        for match in re.finditer(r"\bclass\s+(\w+)[^{(]*\(", text):
            body_start = text.find("{", closing(text, match.end() - 1))
            if body_start < 0:
                continue
            body = text[body_start:closing(text, body_start)]
            children = "".join(own for _, _, _, own in blocks(body))
            if len(re.findall(r"(?<![.\w])contentDescription\s*=", body)) > \
                    len(re.findall(r"(?<![.\w])contentDescription\s*=", children)):
                names.add(match.group(1))
    return names


def check_views(name, source, self_describing=frozenset()):
    text = mask(source)
    problems = []
    is_field = {m.group(1) for m in re.finditer(r"(?m)^    (?:private |internal )?(?:lateinit )?va[lr] (\w+)", text)}
    for start, kind, variable, own in blocks(text):
        setup = without_listener_bodies(own)
        clickable = bool(HANDLER.search(setup))
        described = bool(DESCRIBED.search(setup))
        hidden = bool(HIDDEN.search(setup))
        if variable:
            low, high = (0, len(text)) if variable in is_field else enclosing_scope(text, start)
            scope = text[low:high]
            reference = rf"\b{re.escape(variable)}\??\."
            clickable = clickable or bool(re.search(reference + HANDLER.pattern.replace(r"|\b", rf"|{reference}"), scope))
            described = described or bool(re.search(
                reference + r"contentDescription\s*=(?!\s*(?:null\b|\"\"))"
                rf"|\bmakeControl\s*\(\s*{re.escape(variable)}\b", scope))
            hidden = hidden or bool(re.search(reference + HIDDEN.pattern, scope))
        if not clickable:
            continue
        line = source.count("\n", 0, start) + 1
        label = f"{kind} `{variable}`" if variable else kind
        if kind not in TEXT_VIEWS and kind not in self_describing and not described:
            problems.append(f"{name}:{line}: R1 clickable {label} has no contentDescription")
        if hidden:
            problems.append(f"{name}:{line}: R4 clickable {label} is hidden from accessibility services")
    return problems


def declaration_body(text, declaration):
    """Text of a function or class from its declaration to the end of its body, or None."""
    start = text.find(declaration)
    if start < 0:
        return None
    end = closing(text, text.index("(", start))
    brace = text.find("{", end)
    return text[start:closing(text, brace)] if brace >= 0 else text[start:]


def touch_target_dp(source):
    match = re.search(r"\bconst val touchTarget\s*=\s*(\d+)", mask(source))
    return int(match.group(1)) if match else None


def check_factories(sources):
    problems = []
    token = touch_target_dp(sources.get("DualDexTheme.kt", ""))
    if token is None or token < MIN_TARGET_DP:
        problems.append(f"DualDexTheme.kt: R2 Spacing.touchTarget is {token}, expected at least {MIN_TARGET_DP}")

    def height(argument):
        if argument.isdigit():
            return int(argument)
        return token if argument.endswith("Spacing.touchTarget") else None

    for name, declaration in TOUCH_FACTORIES:
        body = declaration_body(mask(sources.get(name, "")), declaration)
        if body is None:
            problems.append(f"{name}: R2 factory `{declaration}` not found; update TOUCH_FACTORIES")
            continue
        heights = [height(m.group(1)) for m in MIN_HEIGHT.finditer(body)]
        if not heights or any(value is None or value < MIN_TARGET_DP for value in heights):
            problems.append(f"{name}: R2 `{declaration}` has no minimumHeight of at least {MIN_TARGET_DP} dp")
    for name, declaration in HEADING_FACTORIES:
        body = declaration_body(mask(sources.get(name, "")), declaration)
        if body is None:
            problems.append(f"{name}: R3 factory `{declaration}` not found; update HEADING_FACTORIES")
        elif not HEADING.search(body):
            problems.append(f"{name}: R3 `{declaration}` does not set isAccessibilityHeading")
    known = {(name, declaration.split("(")[0]) for name, declaration in HEADING_FACTORIES}
    for name, source in sorted(sources.items()):
        text = mask(source)
        for match in LOCAL_HEADING.finditer(text):
            if (name, f"fun {match.group(1)}") in known:
                continue
            body = declaration_body(text[match.start():], match.group(0))
            if not HEADING.search(body) and not re.search(r"\b(?:screenTitle|sectionTitle|pixelSectionBanner)\s*\(", body[len(match.group(0)):]):
                line = source.count("\n", 0, match.start()) + 1
                problems.append(f"{name}:{line}: R3 `{match.group(1)}()` does not mark an accessibility heading")
    return problems


def check(sources):
    """All problems in {file name: source}."""
    problems = check_factories(sources)
    self_describing = self_describing_classes(sources)
    for name, source in sorted(sources.items()):
        problems += check_views(name, source, self_describing)
    return problems


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--ui-dir", type=Path, default=ROOT / UI_DIR)
    args = parser.parse_args()
    sources = {path.name: path.read_text(encoding="utf-8") for path in sorted(args.ui_dir.glob("*.kt"))}
    if not sources:
        print(f"error: no Kotlin sources in {args.ui_dir}", file=sys.stderr)
        return 1
    problems = check(sources)
    for problem in problems:
        print(f"error: {problem}", file=sys.stderr)
    if problems:
        print(f"accessibility invariants: {len(problems)} problem(s)", file=sys.stderr)
        return 1
    clickable = sum(1 for source in sources.values() for _, _, _, own in blocks(mask(source)) if HANDLER.search(own))
    print(f"accessibility invariants: {len(sources)} files, {clickable} clickable view blocks, 0 problems")
    return 0


if __name__ == "__main__":
    sys.exit(main())
