#!/usr/bin/env python3
"""Fail-closed APK audit: forbidden payloads, duplicate assets/native libs, size ceiling."""

from __future__ import annotations

import argparse
import hashlib
import re
import sys
import zipfile
from pathlib import Path

FORBIDDEN_RE = re.compile(
    r"(\.(gba|gb|gbc|nds|sav|srm|ss[0-9]|bios|jks|keystore)$)|(^|/)signing\.properties$",
    re.IGNORECASE,
)
MIB = 1024 * 1024


def categorize(name: str) -> str:
    if name.startswith("lib/"):
        return "lib"
    if name.startswith("assets/"):
        return "assets"
    if re.fullmatch(r"classes\d*\.dex", name):
        return "dex"
    if name.startswith("res/") or name == "resources.arsc":
        return "res"
    return "other"


def audit(apk: Path, max_mib: float) -> tuple[list[str], dict[str, int]]:
    errors: list[str] = []
    sizes = {"lib": 0, "assets": 0, "dex": 0, "res": 0, "other": 0}
    asset_hashes: dict[str, list[str]] = {}
    lib_hashes: dict[tuple[str, str], list[str]] = {}
    with zipfile.ZipFile(apk) as z:
        for info in z.infolist():
            if info.is_dir():
                continue
            name = info.filename
            sizes[categorize(name)] += info.file_size
            if FORBIDDEN_RE.search(name):
                errors.append(f"forbidden file packaged: {name}")
            if name.startswith("assets/") and info.file_size > 0:
                asset_hashes.setdefault(hashlib.sha256(z.read(info)).hexdigest(), []).append(name)
            m = re.fullmatch(r"lib/([^/]+)/[^/]+\.so", name)
            if m and info.file_size > 0:
                key = (m.group(1), hashlib.sha256(z.read(info)).hexdigest())
                lib_hashes.setdefault(key, []).append(name)
    for digest, names in asset_hashes.items():
        if len(names) > 1:
            errors.append(f"duplicate asset content sha256={digest[:12]}: {', '.join(sorted(names))}")
    for (abi, digest), names in lib_hashes.items():
        if len(names) > 1:
            errors.append(f"duplicate native lib content in {abi} sha256={digest[:12]}: {', '.join(sorted(names))}")
    total = apk.stat().st_size
    sizes["total_apk"] = total
    if total > max_mib * MIB:
        errors.append(f"APK size {total / MIB:.2f} MiB exceeds ceiling {max_mib:g} MiB")
    return errors, sizes


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--apk", type=Path, required=True)
    ap.add_argument("--max-apk-mib", type=float, default=64)
    args = ap.parse_args()
    if not args.apk.is_file():
        print(f"FAIL: APK not found: {args.apk}", file=sys.stderr)
        return 1
    try:
        errors, sizes = audit(args.apk, args.max_apk_mib)
    except zipfile.BadZipFile as e:
        print(f"FAIL: not a valid APK/zip: {e}", file=sys.stderr)
        return 1
    print("APK uncompressed breakdown (MiB): " + ", ".join(
        f"{k}={v / MIB:.2f}" for k, v in sizes.items() if k != "total_apk"
    ) + f"; apk file total={sizes['total_apk'] / MIB:.2f}")
    for e in errors:
        print(f"FAIL: {e}", file=sys.stderr)
    if not errors:
        print("OK: APK asset audit passed")
    return 1 if errors else 0


if __name__ == "__main__":
    sys.exit(main())
