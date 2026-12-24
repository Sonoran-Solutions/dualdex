#!/usr/bin/env python3
"""Fail-closed check: every JNI-referenced com.dualdex class is kept by its module's R8 rules."""

from __future__ import annotations

import argparse
import re
import sys
from pathlib import Path

# Keep-rules file -> native source dirs whose JNI classes it must cover.
RULES = {
    "app/proguard-rules.pro": ("app/src/main/cpp", "native/src"),
    "core-calc/consumer-rules.pro": ("core-calc/src/main/cpp",),
}
FIND_CLASS_RE = re.compile(r'FindClass\s*\(\s*\w+\s*,\s*"(com/dualdex/[^"]+)"')
SYMBOL_RE = re.compile(r"\bJava_(com_dualdex_[A-Za-z0-9_]+)\b")


def decode_symbol(mangled: str) -> list[str]:
    """Decode a JNI short name tail (after `Java_`) into [package parts..., Class, method]."""
    result = []
    cur = []
    i = 0
    while i < len(mangled):
        if mangled.startswith("_0", i) and i + 6 <= len(mangled) and re.fullmatch(
            r"[0-9a-fA-F]{4}", mangled[i + 2 : i + 6]
        ):
            cur.append(chr(int(mangled[i + 2 : i + 6], 16)))
            i += 6
        elif mangled.startswith("_1", i):
            cur.append("_")
            i += 2
        elif mangled.startswith("_2", i):
            cur.append(";")
            i += 2
        elif mangled.startswith("_3", i):
            cur.append("[")
            i += 2
        elif mangled[i] == "_":
            result.append("".join(cur))
            cur = []
            i += 1
        else:
            cur.append(mangled[i])
            i += 1
    result.append("".join(cur))
    return result


def native_class_from_symbol(mangled: str) -> str:
    parts = decode_symbol(mangled)
    if len(parts) < 3:
        raise ValueError(f"unparseable JNI symbol Java_{mangled}")
    return ".".join(parts[:-1])  # last part is the method name (overload suffix not used here)


def discover(root: Path, c_dirs: tuple[str, ...]) -> dict[str, set[str]]:
    """Return {dotted class name: {citations}}."""
    found: dict[str, set[str]] = {}
    for d in c_dirs:
        base = root / d
        if not base.is_dir():
            raise SystemExit(f"FAIL: missing source dir {d}")
        for path in sorted(base.rglob("*")):
            if path.suffix not in (".c", ".h", ".cpp", ".cc"):
                continue
            text = path.read_text(encoding="utf-8", errors="replace")
            rel = path.relative_to(root).as_posix()
            for m in FIND_CLASS_RE.finditer(text):
                found.setdefault(m.group(1).replace("/", "."), set()).add(rel)
            for m in SYMBOL_RE.finditer(text):
                found.setdefault(native_class_from_symbol(m.group(1)), set()).add(rel)
    return found


def strip_comments(rules_text: str) -> str:
    return re.sub(r"#[^\n]*", "", rules_text)


def class_rule_errors(rules: str, cls: str) -> list[str]:
    """Problems with the rules that name [cls]. JNI needs its original name, so -keep may not weaken that."""
    found = re.findall(r"(-keep\w*)((?:\s*,\s*\w+)*)\s+(?:\w+\s+)*class\s+" + re.escape(cls) + r"(?![\w.$*?])", rules)
    weak = sorted({m for _, modifiers in found for m in re.findall(r"\w+", modifiers) if m.startswith("allow")})
    errors = [f"{m} on JNI class {cls}" for m in weak]
    if not any(option == "-keep" and "allow" not in modifiers for option, modifiers in found):
        errors.append(f"no -keep for JNI class {cls}")
    return errors


def check_module(root: Path, rules_file: str, c_dirs: tuple[str, ...]) -> list[str]:
    rules_path = root / rules_file
    if not rules_path.is_file():
        return [f"{rules_file}: file missing"]
    rules = strip_comments(rules_path.read_text(encoding="utf-8"))
    errors = []
    native_rules = re.findall(r"-keepclasseswithmembernames([^-{]*)\{[^}]*native\s+<methods>", rules)
    if any("allowobfuscation" in modifiers for modifiers in native_rules):
        errors.append(f"{rules_file}: allowobfuscation on native <methods>")
    if not native_rules:
        errors.append(f"{rules_file}: missing -keepclasseswithmembernames for native <methods>")
    classes = discover(root, c_dirs)
    if not classes:
        errors.append(f"{rules_file}: no JNI classes discovered (scanner misconfigured?)")
    for cls, cites in sorted(classes.items()):
        errors += [f"{rules_file}: {e} (referenced in {', '.join(sorted(cites))})" for e in class_rule_errors(rules, cls)]
    return errors


def check(root: Path) -> list[str]:
    return [e for rules_file, c_dirs in RULES.items() for e in check_module(root, rules_file, c_dirs)]


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--root", type=Path, default=Path.cwd())
    args = ap.parse_args()
    errors = check(args.root)
    if errors:
        for e in errors:
            print(f"FAIL: {e}", file=sys.stderr)
        return 1
    covered = sum(len(discover(args.root, c_dirs)) for c_dirs in RULES.values())
    print(f"OK: proguard JNI rules cover {covered} JNI classes")
    return 0


if __name__ == "__main__":
    sys.exit(main())
