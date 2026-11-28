#!/usr/bin/env python3
"""Fail-closed packaging guard for bundled mGBA libretro core binaries (issue #19).

Verifies that:
1. docs/MGBA_CORE_PROVENANCE.md records valid pinned SHA-256 digests and byte sizes
   for each supported ABI (arm64-v8a, x86_64).
2. app/src/main/jniLibs/ contains exactly the supported ABI directories and no
   stray files.
3. Each supported ABI directory contains libmgba_libretro.so (non-empty regular
   file), does NOT contain the duplicate filename mgba_libretro.so, and contains
   no duplicate-content .so files.
4. Each packaged libmgba_libretro.so matches the pinned SHA-256 digest and byte
   size recorded in docs/MGBA_CORE_PROVENANCE.md.
"""

from __future__ import annotations

import argparse
import hashlib
import re
import sys
from pathlib import Path

SUPPORTED_ABIS = ("arm64-v8a", "x86_64")
CANONICAL_CORE = "libmgba_libretro.so"
FORBIDDEN_DUPLICATE = "mgba_libretro.so"
PROVENANCE_DOC = Path("docs/MGBA_CORE_PROVENANCE.md")
JNILIBS_DIR = Path("app/src/main/jniLibs")

# Matches markdown rows such as:
# | `arm64-v8a` | `libmgba_libretro.so` | `6708656` | `84c3...` | `...` |
PROVENANCE_ROW_RE = re.compile(
    r"^\|\s*`(?P<abi>[A-Za-z0-9_-]+)`\s*\|\s*`(?P<filename>[^`]+)`\s*\|\s*`?(?P<size>\d+)`?\s*\|\s*`(?P<sha256>[0-9a-f]{64})`\s*\|"
)


def parse_provenance(doc_path: Path) -> dict[str, tuple[int, str]]:
    """Parse pinned (size_bytes, sha256) entries per ABI from MGBA_CORE_PROVENANCE.md."""
    if not doc_path.is_file():
        raise ValueError(f"missing provenance document: {doc_path}")

    entries: dict[str, tuple[int, str]] = {}
    for line_no, raw_line in enumerate(doc_path.read_text(encoding="utf-8").splitlines(), start=1):
        match = PROVENANCE_ROW_RE.match(raw_line.strip())
        if not match:
            continue
        abi = match.group("abi")
        filename = match.group("filename")
        size = int(match.group("size"))
        sha256 = match.group("sha256")
        if filename != CANONICAL_CORE:
            raise ValueError(
                f"{doc_path}:{line_no}: expected canonical filename {CANONICAL_CORE!r}, got {filename!r}"
            )
        if abi in entries:
            raise ValueError(f"{doc_path}:{line_no}: duplicate provenance entry for ABI {abi!r}")
        if size <= 0:
            raise ValueError(f"{doc_path}:{line_no}: invalid byte size {size} for ABI {abi!r}")
        entries[abi] = (size, sha256)

    missing = [abi for abi in SUPPORTED_ABIS if abi not in entries]
    if missing:
        raise ValueError(f"{doc_path}: missing pinned provenance rows for ABI(s): {', '.join(missing)}")
    unexpected = sorted(set(entries) - set(SUPPORTED_ABIS))
    if unexpected:
        raise ValueError(f"{doc_path}: unexpected ABI row(s) in provenance doc: {', '.join(unexpected)}")
    return entries


def sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        while chunk := handle.read(65536):
            digest.update(chunk)
    return digest.hexdigest()


def verify(root: Path) -> list[str]:
    """Return a list of verification errors; an empty list means all checks pass."""
    root = Path(root)
    problems: list[str] = []

    try:
        pinned = parse_provenance(root / PROVENANCE_DOC)
    except ValueError as exc:
        return [str(exc)]

    jni_root = root / JNILIBS_DIR
    if not jni_root.is_dir():
        return [f"missing native library directory: {JNILIBS_DIR}"]

    top_entries = sorted(jni_root.iterdir(), key=lambda p: p.name)
    for entry in top_entries:
        if entry.is_symlink() or not entry.is_dir():
            problems.append(f"unexpected non-directory entry under {JNILIBS_DIR}: {entry.name}")
        elif entry.name not in SUPPORTED_ABIS:
            problems.append(f"unexpected ABI directory under {JNILIBS_DIR}: {entry.name}")

    for abi in SUPPORTED_ABIS:
        abi_dir = jni_root / abi
        if not abi_dir.is_dir():
            problems.append(f"missing ABI directory: {JNILIBS_DIR / abi}")
            continue

        forbidden = abi_dir / FORBIDDEN_DUPLICATE
        if forbidden.exists() or forbidden.is_symlink():
            problems.append(
                f"duplicate core filename present (issue #19): {JNILIBS_DIR / abi / FORBIDDEN_DUPLICATE}"
            )

        canonical = abi_dir / CANONICAL_CORE
        if canonical.is_symlink() or not canonical.is_file():
            problems.append(f"missing canonical core binary: {JNILIBS_DIR / abi / CANONICAL_CORE}")

        digests_seen: dict[str, str] = {}
        for item in sorted(abi_dir.iterdir(), key=lambda p: p.name):
            rel = JNILIBS_DIR / abi / item.name
            if item.is_symlink():
                problems.append(f"symlinks are not allowed in jniLibs: {rel}")
                continue
            if not item.is_file():
                problems.append(f"unexpected non-file entry in jniLibs: {rel}")
                continue
            if item.suffix != ".so":
                problems.append(f"unexpected non-.so file in jniLibs: {rel}")
                continue
            size = item.stat().st_size
            if size == 0:
                problems.append(f"empty shared library in jniLibs: {rel}")
                continue
            digest = sha256_file(item)
            if digest in digests_seen:
                problems.append(
                    f"duplicate-content .so files in {JNILIBS_DIR / abi}: "
                    f"{digests_seen[digest]} and {item.name} share sha256 {digest}"
                )
            else:
                digests_seen[digest] = item.name

            if item.name == CANONICAL_CORE:
                expected_size, expected_sha = pinned[abi]
                if size != expected_size:
                    problems.append(
                        f"{rel}: size mismatch (expected {expected_size} bytes per {PROVENANCE_DOC}, got {size})"
                    )
                if digest != expected_sha:
                    problems.append(
                        f"{rel}: sha256 mismatch (expected {expected_sha} per {PROVENANCE_DOC}, got {digest})"
                    )

    return problems


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--root",
        type=Path,
        default=Path(__file__).resolve().parents[2],
        help="Repository root directory (defaults to the DualDex checkout).",
    )
    args = parser.parse_args(argv)

    problems = verify(args.root)
    if problems:
        for problem in problems:
            print(f"CORE PACKAGING CHECK FAILED: {problem}", file=sys.stderr)
        return 1

    print(
        f"native core packaging: verified {CANONICAL_CORE} for {', '.join(SUPPORTED_ABIS)} "
        f"against {PROVENANCE_DOC} (no duplicates)"
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
