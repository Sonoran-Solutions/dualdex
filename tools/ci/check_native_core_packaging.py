#!/usr/bin/env python3
"""Fail-closed packaging guard for the bundled libretro core binaries (issue #19).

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
5. The NDS core libmelondsds_libretro.so is optional, but when any ABI carries it,
   every ABI does, and it meets the same rules against
   docs/MELONDS_CORE_PROVENANCE.md and MelonDsProvenance in CoreProvenance.kt.
"""

from __future__ import annotations

import argparse
import hashlib
import re
import sys
import zipfile
from pathlib import Path

SUPPORTED_ABIS = ("arm64-v8a", "x86_64")
CANONICAL_CORE = "libmgba_libretro.so"
FORBIDDEN_DUPLICATE = "mgba_libretro.so"
PROVENANCE_DOC = Path("docs/MGBA_CORE_PROVENANCE.md")
NDS_CORE = "libmelondsds_libretro.so"
NDS_FORBIDDEN_DUPLICATE = "melondsds_libretro.so"
NDS_PROVENANCE_DOC = Path("docs/MELONDS_CORE_PROVENANCE.md")
NDS_KT_APK_MAP = "MELONDSDS_APK_SHA256_BY_ABI"
NDS_KT_SOURCE_MAP = "MELONDSDS_SOURCE_SHA256_BY_ABI"
CORE_PROVENANCE_KT = Path("app/src/main/java/com/dualdex/emulator/CoreProvenance.kt")
JNILIBS_DIR = Path("app/src/main/jniLibs")

# Matches markdown rows such as:
# | `arm64-v8a` | `libmgba_libretro.so` | `6708656` | `84c3...` | `...` |
PROVENANCE_ROW_RE = re.compile(
    r"^\|\s*`(?P<abi>[A-Za-z0-9_-]+)`\s*\|\s*`(?P<filename>[^`]+)`\s*\|\s*`?(?P<size>\d+)`?\s*\|\s*`(?P<sha256>[0-9a-f]{64})`\s*\|"
)

# Matches packaged APK rows such as:
# | `lib/arm64-v8a/libmgba_libretro.so` | `arm64-v8a` | `2470552` | `7f66...` |
PACKAGED_PROVENANCE_ROW_RE = re.compile(
    r"^\|\s*`(?P<entry>lib/[^`]+)`\s*\|\s*`(?P<abi>[A-Za-z0-9_-]+)`\s*\|\s*`?(?P<size>\d+)`?\s*\|\s*`(?P<sha256>[0-9a-f]{64})`\s*\|"
)

KT_PIN_MAP_RE = re.compile(
    r"val\s+(?P<name>PINNED_SHA256_BY_ABI|PINNED_UNSTRIPPED_SHA256_BY_ABI|MELONDSDS_APK_SHA256_BY_ABI|MELONDSDS_SOURCE_SHA256_BY_ABI)\s*:\s*Map<String,\s*String>\s*=\s*mapOf\((?P<body>[^)]*)\)",
    re.DOTALL,
)
KT_PIN_ENTRY_RE = re.compile(r'"(?P<abi>[A-Za-z0-9_-]+)"\s+to\s+"(?P<sha256>[0-9a-fA-F]{64})"')


def parse_provenance(doc_path: Path, core: str = CANONICAL_CORE) -> dict[str, tuple[int, str]]:
    """Parse pinned (size_bytes, sha256) entries per ABI from the provenance doc of core."""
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
        if filename != core:
            raise ValueError(
                f"{doc_path}:{line_no}: expected canonical filename {core!r}, got {filename!r}"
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


def parse_packaged_provenance(doc_path: Path, core: str = CANONICAL_CORE) -> dict[str, tuple[int, str]]:
    """Parse packaged APK (stripped_size, stripped_sha256) entries from the provenance doc of core."""
    if not doc_path.is_file():
        raise ValueError(f"missing provenance document: {doc_path}")

    entries: dict[str, tuple[int, str]] = {}
    for line_no, raw_line in enumerate(doc_path.read_text(encoding="utf-8").splitlines(), start=1):
        match = PACKAGED_PROVENANCE_ROW_RE.match(raw_line.strip())
        if not match:
            continue
        entry = match.group("entry")
        abi = match.group("abi")
        size = int(match.group("size"))
        sha256 = match.group("sha256")
        expected_entry = f"lib/{abi}/{core}"
        if entry != expected_entry:
            raise ValueError(
                f"{doc_path}:{line_no}: expected packaged entry {expected_entry!r}, got {entry!r}"
            )
        if abi in entries:
            raise ValueError(f"{doc_path}:{line_no}: duplicate packaged provenance entry for ABI {abi!r}")
        if size <= 0:
            raise ValueError(f"{doc_path}:{line_no}: invalid packaged byte size {size} for ABI {abi!r}")
        entries[abi] = (size, sha256)
    return entries


def parse_core_provenance_kt(kt_path: Path) -> dict[str, dict[str, str]]:
    """Parse PINNED_SHA256_BY_ABI (and any other pin map present) from CoreProvenance.kt."""
    if not kt_path.is_file():
        raise ValueError(f"missing CoreProvenance.kt: {kt_path}")

    text = kt_path.read_text(encoding="utf-8")
    maps: dict[str, dict[str, str]] = {}
    for map_match in KT_PIN_MAP_RE.finditer(text):
        map_name = map_match.group("name")
        body = map_match.group("body")
        entries: dict[str, str] = {}
        for entry_match in KT_PIN_ENTRY_RE.finditer(body):
            abi = entry_match.group("abi")
            sha = entry_match.group("sha256").lower()
            if abi in entries:
                raise ValueError(f"{kt_path}: duplicate ABI {abi!r} in {map_name}")
            entries[abi] = sha
        maps[map_name] = entries

    if "PINNED_SHA256_BY_ABI" not in maps:
        raise ValueError(f"{kt_path}: missing PINNED_SHA256_BY_ABI map")

    pinned = maps["PINNED_SHA256_BY_ABI"]
    missing = [abi for abi in SUPPORTED_ABIS if abi not in pinned]
    if missing:
        raise ValueError(f"{kt_path}: missing PINNED_SHA256_BY_ABI entries for ABI(s): {', '.join(missing)}")
    unexpected = sorted(set(pinned) - set(SUPPORTED_ABIS))
    if unexpected:
        raise ValueError(f"{kt_path}: unexpected ABI entries in PINNED_SHA256_BY_ABI: {', '.join(unexpected)}")
    return maps


def nds_core_bundled(root: Path) -> bool:
    """True when any ABI directory carries the NDS core, which then has to be complete."""
    return any((root / JNILIBS_DIR / abi / NDS_CORE).exists() for abi in SUPPORTED_ABIS)


def verify_nds_sources(root: Path) -> list[str]:
    """Verify the committed NDS core and its Kotlin pins against its provenance doc."""
    problems: list[str] = []
    for abi in SUPPORTED_ABIS:
        rel = JNILIBS_DIR / abi / NDS_FORBIDDEN_DUPLICATE
        if (root / rel).exists() or (root / rel).is_symlink():
            problems.append(f"unprefixed core filename present: {rel}")
    if not nds_core_bundled(root):
        return problems

    try:
        pinned = parse_provenance(root / NDS_PROVENANCE_DOC, NDS_CORE)
        packaged = parse_packaged_provenance(root / NDS_PROVENANCE_DOC, NDS_CORE)
        kt_maps = parse_core_provenance_kt(root / CORE_PROVENANCE_KT)
    except ValueError as exc:
        return problems + [str(exc)]

    for abi in SUPPORTED_ABIS:
        rel = JNILIBS_DIR / abi / NDS_CORE
        path = root / rel
        if path.is_symlink() or not path.is_file():
            problems.append(f"missing NDS core binary (bundled for another ABI): {rel}")
        else:
            actual = (path.stat().st_size, sha256_file(path))
            if actual != pinned[abi]:
                problems.append(
                    f"{rel}: size or sha256 mismatch (expected {pinned[abi]} per {NDS_PROVENANCE_DOC}, got {actual})"
                )
        if abi not in packaged:
            problems.append(f"{NDS_PROVENANCE_DOC}: missing packaged APK provenance row for ABI {abi}")
        for map_name, documented in ((NDS_KT_SOURCE_MAP, pinned), (NDS_KT_APK_MAP, packaged)):
            kt_sha = kt_maps.get(map_name, {}).get(abi)
            if abi in documented and kt_sha != documented[abi][1]:
                problems.append(
                    f"{CORE_PROVENANCE_KT}: {map_name}[{abi!r}] ({kt_sha}) "
                    f"does not match {NDS_PROVENANCE_DOC} ({documented[abi][1]})"
                )
    return problems


def verify_nds_apk(root: Path, apk_path: Path, entries: dict[str, tuple[int, str]]) -> list[str]:
    """Verify the NDS core among the APK entries, given as name -> (size, sha256)."""
    problems = [
        f"{apk_path}: unprefixed core filename present in APK: lib/{abi}/{NDS_FORBIDDEN_DUPLICATE}"
        for abi in SUPPORTED_ABIS
        if f"lib/{abi}/{NDS_FORBIDDEN_DUPLICATE}" in entries
    ]
    in_apk = any(f"lib/{abi}/{NDS_CORE}" in entries for abi in SUPPORTED_ABIS)
    if not in_apk and not nds_core_bundled(root):
        return problems
    try:
        packaged = parse_packaged_provenance(root / NDS_PROVENANCE_DOC, NDS_CORE)
    except ValueError as exc:
        return problems + [str(exc)]
    for abi in SUPPORTED_ABIS:
        name = f"lib/{abi}/{NDS_CORE}"
        if name not in entries:
            problems.append(f"{apk_path}: missing packaged NDS core binary: {name}")
        elif entries[name] != packaged.get(abi):
            problems.append(
                f"{apk_path}: {name} size or sha256 mismatch "
                f"(expected {packaged.get(abi)} per {NDS_PROVENANCE_DOC}, got {entries[name]})"
            )
    return problems


def sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        while chunk := handle.read(65536):
            digest.update(chunk)
    return digest.hexdigest()


def verify_apk(root: Path, apk_path: Path) -> list[str]:
    """Verify packaged APK lib/<abi>/libmgba_libretro.so entries match CoreProvenance.kt pins."""
    root = Path(root)
    apk_path = Path(apk_path)
    problems: list[str] = []

    try:
        kt_maps = parse_core_provenance_kt(root / CORE_PROVENANCE_KT)
    except ValueError as exc:
        return [str(exc)]

    pinned_packaged = kt_maps["PINNED_SHA256_BY_ABI"]
    doc_path = root / PROVENANCE_DOC
    doc_packaged: dict[str, tuple[int, str]] = {}
    if doc_path.is_file():
        try:
            doc_packaged = parse_packaged_provenance(doc_path)
        except ValueError as exc:
            problems.append(str(exc))

    if not apk_path.is_file():
        return problems + [f"missing APK for packaging verification: {apk_path}"]

    try:
        with zipfile.ZipFile(apk_path, "r") as zf:
            names = zf.namelist()
            lib_entries = [n for n in names if n.startswith("lib/") and n.endswith(".so")]
            seen_abis = {n.split("/")[1] for n in lib_entries if len(n.split("/")) == 3}
            unexpected_abis = sorted(seen_abis - set(SUPPORTED_ABIS))
            for abi in unexpected_abis:
                problems.append(f"{apk_path}: unexpected ABI directory in APK: lib/{abi}")

            entries_seen: dict[str, tuple[int, str]] = {}
            for abi in SUPPORTED_ABIS:
                canonical_entry = f"lib/{abi}/{CANONICAL_CORE}"
                forbidden_entry = f"lib/{abi}/{FORBIDDEN_DUPLICATE}"
                if forbidden_entry in names:
                    problems.append(f"{apk_path}: duplicate core filename present in APK: {forbidden_entry}")
                if canonical_entry not in names:
                    problems.append(f"{apk_path}: missing packaged canonical core binary: {canonical_entry}")
                    continue

                abi_so_entries = [n for n in lib_entries if n.startswith(f"lib/{abi}/")]
                digests_seen: dict[str, str] = {}
                for entry_name in sorted(abi_so_entries):
                    with zf.open(entry_name, "r") as member:
                        digest = hashlib.sha256()
                        size = 0
                        while chunk := member.read(65536):
                            digest.update(chunk)
                            size += len(chunk)
                    actual_sha = digest.hexdigest()
                    entries_seen[entry_name] = (size, actual_sha)
                    if size == 0:
                        problems.append(f"{apk_path}: empty shared library in APK: {entry_name}")
                        continue
                    if actual_sha in digests_seen:
                        problems.append(
                            f"{apk_path}: duplicate-content .so files in lib/{abi}: "
                            f"{digests_seen[actual_sha]} and {entry_name} share sha256 {actual_sha}"
                        )
                    else:
                        digests_seen[actual_sha] = entry_name

                    if entry_name == canonical_entry:
                        expected_sha = pinned_packaged[abi]
                        if actual_sha != expected_sha:
                            problems.append(
                                f"{apk_path}: {canonical_entry} sha256 mismatch "
                                f"(expected {expected_sha} per {CORE_PROVENANCE_KT}, got {actual_sha})"
                            )
                        if abi in doc_packaged:
                            doc_size, doc_sha = doc_packaged[abi]
                            if size != doc_size:
                                problems.append(
                                    f"{apk_path}: {canonical_entry} size mismatch "
                                    f"(expected {doc_size} bytes per {PROVENANCE_DOC}, got {size})"
                                )
                            if actual_sha != doc_sha:
                                problems.append(
                                    f"{apk_path}: {canonical_entry} sha256 mismatch "
                                    f"(expected {doc_sha} per {PROVENANCE_DOC}, got {actual_sha})"
                                )
            problems.extend(verify_nds_apk(root, apk_path, entries_seen))
    except zipfile.BadZipFile as exc:
        problems.append(f"{apk_path}: invalid APK zip archive: {exc}")

    return problems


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

    kt_path = root / CORE_PROVENANCE_KT
    if kt_path.is_file():
        try:
            kt_maps = parse_core_provenance_kt(kt_path)
            doc_packaged = parse_packaged_provenance(root / PROVENANCE_DOC)
            missing_packaged = [abi for abi in SUPPORTED_ABIS if abi not in doc_packaged]
            if missing_packaged:
                problems.append(
                    f"{PROVENANCE_DOC}: missing packaged APK provenance rows for ABI(s): {', '.join(missing_packaged)}"
                )
            else:
                kt_pinned = kt_maps["PINNED_SHA256_BY_ABI"]
                for abi in SUPPORTED_ABIS:
                    _, doc_sha = doc_packaged[abi]
                    if kt_pinned.get(abi) != doc_sha:
                        problems.append(
                            f"{CORE_PROVENANCE_KT}: PINNED_SHA256_BY_ABI[{abi!r}] ({kt_pinned.get(abi)}) "
                            f"does not match packaged digest in {PROVENANCE_DOC} ({doc_sha})"
                        )
            kt_unstripped = kt_maps.get("PINNED_UNSTRIPPED_SHA256_BY_ABI")
            if kt_unstripped is not None:
                for abi in SUPPORTED_ABIS:
                    _, unstripped_sha = pinned[abi]
                    if kt_unstripped.get(abi) != unstripped_sha:
                        problems.append(
                            f"{CORE_PROVENANCE_KT}: PINNED_UNSTRIPPED_SHA256_BY_ABI[{abi!r}] ({kt_unstripped.get(abi)}) "
                            f"does not match {PROVENANCE_DOC} ({unstripped_sha})"
                        )
        except ValueError as exc:
            problems.append(str(exc))

    problems.extend(verify_nds_sources(root))
    return problems


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--root",
        type=Path,
        default=Path(__file__).resolve().parents[2],
        help="Repository root directory (defaults to the DualDex checkout).",
    )
    parser.add_argument(
        "--apk",
        type=Path,
        default=None,
        help="Optional built APK path to verify packaged stripped core digests.",
    )
    args = parser.parse_args(argv)

    problems = verify(args.root)
    if args.apk is not None:
        problems.extend(verify_apk(args.root, args.apk))
    if problems:
        for problem in problems:
            print(f"CORE PACKAGING CHECK FAILED: {problem}", file=sys.stderr)
        return 1

    apk_note = f" and APK {args.apk}" if args.apk is not None else ""
    print(
        f"native core packaging: verified {CANONICAL_CORE} for {', '.join(SUPPORTED_ABIS)} "
        f"against {PROVENANCE_DOC}{apk_note} (no duplicates)"
    )
    if nds_core_bundled(args.root):
        print(f"native core packaging: verified {NDS_CORE} against {NDS_PROVENANCE_DOC}")
    else:
        print(f"native core packaging: {NDS_CORE} is not bundled; NDS games will report a missing core")
    return 0


if __name__ == "__main__":
    sys.exit(main())
