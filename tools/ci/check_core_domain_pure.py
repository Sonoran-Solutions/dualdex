#!/usr/bin/env python3
"""Fail-closed check: :core-domain sources never reference the Android platform."""

from __future__ import annotations

import argparse
import re
import sys
from pathlib import Path

SOURCES = "core-domain/src"
# Any qualified reference, not only imports. Comments count too: that keeps the scan simple and strict.
ANDROID_RE = re.compile(r"(?<![\w.])(?:android|androidx|dalvik|com\.google\.android)\.\w")


def check(root: Path) -> list[str]:
    base = root / SOURCES
    sources = sorted(p for p in base.rglob("*") if p.suffix in (".kt", ".java"))
    if not any(p.relative_to(base).parts[0] == "main" for p in sources):
        return [f"{SOURCES}: no main sources found (scanner misconfigured?)"]
    errors = []
    for path in sources:
        for number, line in enumerate(path.read_text(encoding="utf-8").splitlines(), start=1):
            if ANDROID_RE.search(line):
                errors.append(f"{path.relative_to(root)}:{number}: Android reference: {line.strip()}")
    return errors


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[2])
    errors = check(ap.parse_args().root)
    for e in errors:
        print(f"FAIL: {e}", file=sys.stderr)
    if not errors:
        print("OK: core-domain has no Android references")
    return 1 if errors else 0


if __name__ == "__main__":
    sys.exit(main())
