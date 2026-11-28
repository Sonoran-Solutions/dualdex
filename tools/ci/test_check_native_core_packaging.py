#!/usr/bin/env python3
"""Unit tests for tools/ci/check_native_core_packaging.py."""

from __future__ import annotations

import hashlib
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import check_native_core_packaging as guard


def write_sample_repo(root: Path) -> tuple[bytes, bytes]:
    arm_bytes = b"\x7fELF-arm64-sample"
    x86_bytes = b"\x7fELF-x86_64-sample"
    arm_sha = hashlib.sha256(arm_bytes).hexdigest()
    x86_sha = hashlib.sha256(x86_bytes).hexdigest()

    (root / "app/src/main/jniLibs/arm64-v8a").mkdir(parents=True, exist_ok=True)
    (root / "app/src/main/jniLibs/x86_64").mkdir(parents=True, exist_ok=True)
    (root / "app/src/main/jniLibs/arm64-v8a/libmgba_libretro.so").write_bytes(arm_bytes)
    (root / "app/src/main/jniLibs/x86_64/libmgba_libretro.so").write_bytes(x86_bytes)

    doc = root / "docs/MGBA_CORE_PROVENANCE.md"
    doc.parent.mkdir(parents=True, exist_ok=True)
    doc.write_text(
        "\n".join([
            "# Provenance",
            "| ABI | Filename | Size (bytes) | SHA-256 | ELF BuildID (SHA-1) |",
            "|---|---|---:|---|---|",
            f"| `arm64-v8a` | `libmgba_libretro.so` | `{len(arm_bytes)}` | `{arm_sha}` | `0000` |",
            f"| `x86_64` | `libmgba_libretro.so` | `{len(x86_bytes)}` | `{x86_sha}` | `1111` |",
        ]),
        encoding="utf-8",
    )
    return arm_bytes, x86_bytes


class CheckNativeCorePackagingTest(unittest.TestCase):
    def test_valid_layout_passes(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            write_sample_repo(root)
            self.assertEqual(guard.verify(root), [])

    def test_rejects_duplicate_mgba_libretro_filename(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            arm_bytes, _ = write_sample_repo(root)
            (root / "app/src/main/jniLibs/arm64-v8a/mgba_libretro.so").write_bytes(arm_bytes)
            problems = guard.verify(root)
            self.assertTrue(any("duplicate core filename" in p for p in problems), problems)

    def test_rejects_duplicate_content_under_arbitrary_name(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            _, x86_bytes = write_sample_repo(root)
            (root / "app/src/main/jniLibs/x86_64/libextra_copy.so").write_bytes(x86_bytes)
            problems = guard.verify(root)
            self.assertTrue(any("duplicate-content .so files" in p for p in problems), problems)

    def test_rejects_sha256_mismatch(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            write_sample_repo(root)
            (root / "app/src/main/jniLibs/arm64-v8a/libmgba_libretro.so").write_bytes(b"\x7fELF-tampered-bytes")
            problems = guard.verify(root)
            self.assertTrue(any("sha256 mismatch" in p for p in problems), problems)

    def test_rejects_missing_canonical_binary(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            write_sample_repo(root)
            (root / "app/src/main/jniLibs/x86_64/libmgba_libretro.so").unlink()
            problems = guard.verify(root)
            self.assertTrue(any("missing canonical core binary" in p for p in problems), problems)

    def test_rejects_unexpected_abi_directory(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            write_sample_repo(root)
            (root / "app/src/main/jniLibs/armeabi-v7a").mkdir(parents=True)
            problems = guard.verify(root)
            self.assertTrue(any("unexpected ABI directory" in p for p in problems), problems)


if __name__ == "__main__":
    unittest.main()
