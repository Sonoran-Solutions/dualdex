#!/usr/bin/env python3
"""Static accessibility gate for the companion UI (app/src/main/java/com/dualdex/companion/ui).

The companion builds its views in Kotlin, so no layout linter sees them. This gate checks the four
rules that regress silently:

  R1  A container, image or custom-drawn view with a click handler sets a non-blank
      `contentDescription` (or passes one to AccessibilityHelpers.makeControl), and never a null one.
  R2  The shared button/chip/tab factories keep a minimum height of at least 48 dp.
  R3  Screen titles and section headers are marked as accessibility headings.
  R4  A clickable view is never hidden from accessibility services.

It is a lexical check over one view-construction block at a time, not a Kotlin parser. Only what is
addressed to that view counts: `this`/`it` in its own trailing lambdas, or its variable name in the
scope that declares it. Anything assigned inside a listener body happens later and describes nothing.
Views reached only through a local helper's return value or a holder property are not seen.

Files are found recursively and identified by their path relative to the checked directory.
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
ANDROID_VIEWS = TEXT_VIEWS | {
    "View", "ImageView", "ImageButton", "LinearLayout", "FrameLayout", "RelativeLayout", "GridLayout", "TableLayout",
    "TableRow", "ScrollView", "HorizontalScrollView", "ProgressBar", "SeekBar", "Spinner", "WebView", "ListView",
    "GridView", "SurfaceView", "TextureView", "ViewFlipper", "Space", "AutoCompleteTextView",
}
# A class not declared in the checked sources is still a view when it is named and constructed like one.
VIEW_LIKE = r"(?:[A-Z]\w*)?(?:View|Layout|Button|Text|Bar|Box|Switch)(?=\s*\(\s*(?:[\w.@]*(?:[cC]ontext|[cC]tx|[aA]ctivity)\b|this@))"
# The properties the rules look at, as set on the view itself.
ATTRIBUTE = r"(?:contentDescription|setOnClickListener|setOnLongClickListener|isClickable|isLongClickable|importantForAccessibility)\b"
# SELF marks an attribute that addressed() proved to belong to the view under test.
SELF = "§"
HANDLER = re.compile(rf"{SELF}setOn(?:Long)?ClickListener\b(?!\s*\(\s*null\s*\))|{SELF}is(?:Long)?Clickable\s*=\s*true\b")
DESCRIPTION = re.compile(rf"{SELF}contentDescription\s*=(?!=)\s*")
BLANK = re.compile(r'(?:null|"\s*"|"""\s*""")\s*(?=$|[;,)}\n])')
HIDDEN = re.compile(rf"{SELF}importantForAccessibility\s*=\s*(?:View\.)?IMPORTANT_FOR_ACCESSIBILITY_NO(?:_HIDE_DESCENDANTS)?\b")
LISTENER = re.compile(r"\b(?:set|add)On\w*Listener\b|\baddTextChangedListener\b")
HEADING = re.compile(r"\bisAccessibilityHeading\s*=\s*true\b")
MIN_HEIGHT = re.compile(r"\bminimumHeight\s*=\s*(?:\w+\.)?dp\(\s*([\w.]+)\s*\)")

# The label of a labeled lambda, `tap@{ ... }`. `return@tap` and `this@tap` are not followed by a brace.
LAMBDA_LABEL = re.compile(r"(?:\b[^\W\d]\w*|`[^`\n]+`)@(?=\s*\{)")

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
    """Blanks comments, string contents and lambda labels, keeping offsets, so braces and words in them don't count.

    A labeled lambda `tap@{ }` thus reads as `{ }` to every rule, wherever a lambda may stand.

    String quotes stay, and a literal with something to say keeps one filler character, so an empty or
    whitespace-only contentDescription is still distinguishable from a real one.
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
            spoken = re.sub(r"\\(?:[tnrb]|u0020|u00[aA]0|u200[bB])|\s", "", source[i + quote:end - quote])
            blank(i + quote, end - quote, keep_first=bool(spoken))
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
    return LAMBDA_LABEL.sub(lambda label: " " * len(label.group()), "".join(out))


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


def declared_views(sources):
    """Names of the classes in {file: source} that extend a View, directly or through one another."""
    parents = {}
    for source in sources.values():
        text = mask(source)
        for match in re.finditer(r"\bclass\s+(\w+)(?:\s+@?\w+(?:\s+constructor)?)?\s*\(", text):
            supertype = re.match(r"\s*:\s*(?:[\w.]+\.)?(\w+)", text[closing(text, match.end() - 1):])
            if supertype:
                parents[match.group(1)] = supertype.group(1)
    views = set(ANDROID_VIEWS)
    while True:
        found = {name for name, parent in parents.items() if parent in views and name not in views}
        if not found:
            return frozenset(views)
        views |= found


def trailing_lambdas(text, end):
    """The `.apply { }` / `.also { }` chain starting at end, as [(function, body start, body end)], and its end."""
    found = []
    while True:
        match = re.match(r"\s*\??\.(apply|also)\s*\{", text[end:])
        if not match:
            return found, end
        body = end + match.end()
        end = closing(text, body - 1)
        found.append((match.group(1), body, end - 1))


def blocks(text, views=ANDROID_VIEWS):
    """Yields (offset, type name, variable or None, lambdas) for each view construction.

    `lambdas` are the (function, body) pairs configuring the view, with nested view constructions
    removed, so a child's click handler or description is never credited to its parent.
    """
    constructor = re.compile(rf"\b((?:{'|'.join(sorted(views))})(?=\s*\(\s*[^)\s])|{VIEW_LIKE})\s*\(")
    spans = []
    for match in constructor.finditer(text):
        before = text[max(0, match.start() - 80):match.start()]
        is_object = re.search(r"\bobject\s*:\s*(?:[\w.]+\.)?$", before)
        if re.search(r"(?:\b(?:class|fun|is|as\??)\s+|:\s*)(?:[\w.]+\.)?$", before) and not is_object:
            continue
        end = closing(text, match.end() - 1)
        start = match.start()
        lambdas = []
        anonymous = re.match(r"\s*\{", text[end:]) if is_object else None
        if anonymous:
            body = end + anonymous.end()
            end = closing(text, body - 1)
            lambdas.append(("apply", body, end - 1))
        chained, end = trailing_lambdas(text, end)
        line_start = text.rfind("\n", 0, start) + 1
        name = re.search(r"(?:va[lr]\s+)?(\w+)(?:\s*:\s*[\w<>?.]+)?\s*=\s*(?:object\s*:\s*)?(?:[a-z][\w.]*\.)?$", text[line_start:start])
        # `fun row(): View = LinearLayout(...)` matches the return type, not a variable.
        variable = name.group(1) if name and not name.group(1)[0].isupper() else None
        spans.append((start, end, match.group(1), variable, lambdas + chained))
    for start, end, kind, name, lambdas in spans:
        own = list(text)
        for other_start, other_end, *_ in spans:
            if start < other_start and other_end <= end:
                own[other_start:other_end] = blanked(text[other_start:other_end])
        yield start, kind, name, [(function, "".join(own[low:high])) for function, low, high in lambdas]


def blanked(text):
    return re.sub(r"[^\n]", " ", text)


def without_listener_bodies(text):
    """What a listener does later is not part of how the view is described now."""
    out = text
    for match in LISTENER.finditer(text):
        end = match.end()
        while True:  # Either or both of `(argument)` and a trailing `{ lambda }`.
            opening = re.match(r"\s*[({]", text[end:])
            if not opening:
                break
            start = end + opening.end()
            end = closing(text, start - 1)
            out = out[:start] + blanked(text[start:end - 1]) + out[end - 1:]
            if text[start - 1] == "{":
                break
    return out


def is_blank(text, start):
    """Whether the expression at start is null or a blank literal, inside any number of parentheses."""
    while opening := re.match(r"\s*\(", text[start:]):
        inner = start + opening.end()
        end = closing(text, inner - 1)
        if not re.match(r"\s*(?:$|[;,)}\n])", text[end:]):
            return False  # `(null) ?: name` and `("").plus(name)` are not the literal alone.
        text, start = text[inner:end - 1].strip(), 0
    return bool(BLANK.match(text, start))


def top_level_arguments(text):
    """Splits an argument list at its own commas."""
    parts, depth, last = [], 0, 0
    for i, char in enumerate(text):
        if char in "([{":
            depth += 1
        elif char in ")]}":
            depth -= 1
        elif char == "," and depth == 0:
            parts.append(text[last:i])
            last = i + 1
    return [part.strip() for part in parts + [text[last:]] if part.strip()]


def addressed(text, function, variable=None):
    """The text with SELF before each attribute that belongs to the view; no other attribute has it.

    function: "apply" (the view is `this`), "also" (`it` or a named parameter) or None (`variable`).
    A makeControl call on the view becomes the description assignment it performs.
    """
    if function == "also":
        parameter = re.match(r"\s*(\w+)\s*->", text)
        receiver = parameter.group(1) if parameter else "it"
    else:
        receiver = "this" if function == "apply" else variable
    out = text
    # Inside a scope function on something else, `this` and `it` are no longer the view.
    if function:
        changes_this = r"(?:\.\s*(?:apply|run)|\bwith\s*\([^()]*(?:\([^()]*\)[^()]*)*\))\s*\{"
        changes_it = r"\.\s*(?:also|let)\s*\{(?!\s*\w+\s*->)"
        for match in re.finditer(changes_this if function == "apply" else changes_it, text):
            if receiver not in ("this", "it") or re.search(r"(?<![\w.])this(?:@\w+)?\??$|\(\s*this\s*\)\s*\{$",
                                                          text[:match.start()] if match.group()[0] == "." else match.group()):
                continue
            end = closing(text, match.end() - 1)
            out = out[:match.end()] + blanked(text[match.end():end - 1]) + out[end - 1:]
    name = r"this(?:@\w+)?" if receiver == "this" else rf"(?:this(?:@\w+)?\.)?{re.escape(receiver)}"

    def described(match):
        end = closing(out, match.end() - 1)
        arguments = [re.sub(r"^(?:view|description)\s*=\s*", "", a) for a in top_level_arguments(out[match.end():end - 1])]
        if len(arguments) != 2 or not re.fullmatch(name, arguments[0]):
            return match.group()
        return f"{SELF}contentDescription = {arguments[1]};" + match.group()

    out = re.sub(r"(?<![\w])(?:AccessibilityHelpers\s*\.\s*)?makeControl\s*\(", described, out)
    out = re.sub(rf"(?<![\w.{SELF}]){name}\s*(?:\?|!!)?\.\s*(?={ATTRIBUTE})", SELF, out)
    if function == "apply":
        out = re.sub(rf"(?<![\w.@{SELF}])(?={ATTRIBUTE})", SELF, out)  # `return@setOnClickListener` is a label.
    return out


def configured_later(scope, variable):
    """(offset, function, body) of `variable.apply { }`, `variable.also { }`... and `with(variable) { }` in its scope."""
    names = re.escape(variable)
    for match in re.finditer(rf"(?<![\w.]){names}\s*\??\.\s*(apply|run|also|let)\s*\{{|\bwith\s*\(\s*{names}\s*\)\s*\{{", scope):
        body = scope[match.end():closing(scope, match.end() - 1) - 1]
        yield match.start(), "also" if match.group(1) in ("also", "let") else "apply", body


class ViewState:
    """What the text configuring one view says about it.

    `deferred` parts sit inside a listener body: they can add a handler or hide the view, never describe it.
    """

    def __init__(self, parts, deferred=()):
        parts = list(parts)
        everything = "\n".join(addressed(*part) for part in [*parts, *deferred])
        now = "\n".join(addressed(without_listener_bodies(part[0]), *part[1:]) for part in parts)
        descriptions = [is_blank(now, match.end()) for match in DESCRIPTION.finditer(now)]
        self.clickable = bool(HANDLER.search(everything))
        self.hidden = bool(HIDDEN.search(everything))
        self.described = False in descriptions
        self.cleared = True in descriptions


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


def class_bodies(text, views):
    """Yields (offset, class name, supertype, body) of each view class, without nested classes."""
    for match in re.finditer(r"\bclass\s+(\w+)(?:\s+@?\w+(?:\s+constructor)?)?\s*\(", text):
        if match.group(1) not in views:
            continue
        end = closing(text, match.end() - 1)
        supertype = re.match(r"\s*:\s*(?:[\w.]+\.)?(\w+)", text[end:])
        # The supertype call may be followed by interfaces, but not by another declaration.
        body_start = re.match(r"[^{}=]*\{", text[end:])
        if not supertype or not body_start:
            continue
        start = end + body_start.end()
        body = text[start:closing(text, start - 1) - 1]
        for nested in re.finditer(r"\b(?:class|object|interface)\b[^{}\n]*\{", body):
            nested_end = closing(body, nested.end() - 1)
            body = body[:nested.end()] + blanked(body[nested.end():nested_end - 1]) + body[nested_end - 1:]
        yield match.start(), match.group(1), supertype.group(1), body


def class_state(body, views):
    """The class's own `this`: constructions of child views inside it are someone else."""
    own = list(body)
    for start, *_ in blocks(body, views):
        end = closing(body, body.index("(", start))
        _, end = trailing_lambdas(body, end)
        own[start:end] = blanked(body[start:end])
    return ViewState([("".join(own), "apply")])


def self_describing_classes(sources, views):
    """Custom views that give themselves a real contentDescription, not merely one on a child they build."""
    own, parents = set(), {}
    for source in sources.values():
        for _, name, supertype, body in class_bodies(mask(source), views):
            parents[name] = supertype
            if class_state(body, views).described:
                own.add(name)
    inherited = {name for name in parents if parents[name] in own | TEXT_VIEWS}
    return frozenset(own | inherited)


def check_views(name, source, self_describing=frozenset(), views=ANDROID_VIEWS):
    text = mask(source)
    problems = []
    is_field = {m.group(1) for m in re.finditer(r"(?m)^    (?:private |internal )?(?:lateinit )?va[lr] (\w+)", text)}

    def report(start, kind, label, state):
        line = source.count("\n", 0, start) + 1
        if not state.clickable:
            return
        if kind not in TEXT_VIEWS:
            if state.cleared:
                problems.append(f"{name}:{line}: R1 clickable {label} sets a null or blank contentDescription")
            elif not state.described and kind not in self_describing:
                problems.append(f"{name}:{line}: R1 clickable {label} has no contentDescription")
        if state.hidden:
            problems.append(f"{name}:{line}: R4 clickable {label} is hidden from accessibility services")

    for start, kind, variable, lambdas in blocks(text, views):
        parts, deferred = [(body, function) for function, body in lambdas], []
        if variable:
            low, high = (0, len(text)) if variable in is_field else enclosing_scope(text, start)
            scope = text[low:high]
            parts.append((scope, None, variable))
            now = without_listener_bodies(scope)
            for offset, function, body in configured_later(scope, variable):
                (deferred if now[offset].isspace() else parts).append((body, function))
        report(start, kind, f"{kind} `{variable}`" if variable else kind, ViewState(parts, deferred))
    # A view class that makes itself clickable is held to the same rules wherever it is used.
    for start, kind, supertype, body in class_bodies(text, views):
        if supertype not in TEXT_VIEWS:
            report(start, kind, f"class {kind}", class_state(body, views))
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
    """All problems in {path relative to the UI directory: source}."""
    problems = check_factories(sources)
    views = declared_views(sources)
    self_describing = self_describing_classes(sources, views)
    for name, source in sorted(sources.items()):
        problems += check_views(name, source, self_describing, views)
    return problems


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--ui-dir", type=Path, default=ROOT / UI_DIR)
    args = parser.parse_args()
    sources = {path.relative_to(args.ui_dir).as_posix(): path.read_text(encoding="utf-8")
               for path in sorted(args.ui_dir.rglob("*.kt"))}
    if not sources:
        print(f"error: no Kotlin sources in {args.ui_dir}", file=sys.stderr)
        return 1
    problems = check(sources)
    for problem in problems:
        print(f"error: {problem}", file=sys.stderr)
    if problems:
        print(f"accessibility invariants: {len(problems)} problem(s)", file=sys.stderr)
        return 1
    views = declared_views(sources)
    clickable = sum(ViewState((body, function) for function, body in lambdas).clickable
                    for source in sources.values() for *_, lambdas in blocks(mask(source), views))
    print(f"accessibility invariants: {len(sources)} files, {clickable} clickable view blocks, 0 problems")
    return 0


if __name__ == "__main__":
    sys.exit(main())
