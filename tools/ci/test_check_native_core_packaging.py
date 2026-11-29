#!/usr/bin/env python3
"""Unit tests for tools/ci/check_native_core_packaging.py."""

from __future__ import annotations

import hashlib
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import check_native_core_packaging as guard


def write_sample_repo(root: Path, with_kt: bool = False) -> tuple[bytes, bytes, bytes, bytes]:
    arm_bytes = b"\x7fELF-arm64-sample"
    x86_bytes = b"\x7fELF-x86_64-sample"
    arm_sha = hashlib.sha256(arm_bytes).hexdigest()
    x86_sha = hashlib.sha256(x86_bytes).hexdigest()

    arm_stripped = b"\x7fELF-arm64-stripped"
    x86_stripped = b"\x7fELF-x86_64-stripped"
    arm_stripped_sha = hashlib.sha256(arm_stripped).hexdigest()
    x86_stripped_sha = hashlib.sha256(x86_stripped).hexdigest()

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
            "",
            "| Packaged APK Entry | ABI | Stripped Size (bytes) | Stripped SHA-256 |",
            "|---|---|---:|---|",
            f"| `lib/arm64-v8a/libmgba_libretro.so` | `arm64-v8a` | `{len(arm_stripped)}` | `{arm_stripped_sha}` |",
            f"| `lib/x86_64/libmgba_libretro.so` | `x86_64` | `{len(x86_stripped)}` | `{x86_stripped_sha}` |",
        ]),
        encoding="utf-8",
    )

    if with_kt:
        kt = root / "app/src/main/java/com/dualdex/emulator/CoreProvenance.kt"
        kt.parent.mkdir(parents=True, exist_ok=True)
        kt.write_text(
            "\n".join([
                "object CoreProvenance {",
                "    val PINNED_SHA256_BY_ABI: Map<String, String> = mapOf(",
                f'        "arm64-v8a" to "{arm_stripped_sha}",',
                f'        "x86_64" to "{x86_stripped_sha}"',
                "    )",
                "    val PINNED_UNSTRIPPED_SHA256_BY_ABI: Map<String, String> = mapOf(",
                f'        "arm64-v8a" to "{arm_sha}",',
                f'        "x86_64" to "{x86_sha}"',
                "    )",
                "}",
            ]),
            encoding="utf-8",
        )
    return arm_bytes, x86_bytes, arm_stripped, x86_stripped


def write_sample_apk(apk_path: Path, entries: dict[str, bytes]) -> None:
    with zipfile.ZipFile(apk_path, "w") as zf:
        for name, data in entries.items():
            zf.writestr(name, data)


class CheckNativeCorePackagingTest(unittest.TestCase):
    def test_valid_layout_passes(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            write_sample_repo(root)
            self.assertEqual(guard.verify(root), [])

    def test_rejects_duplicate_mgba_libretro_filename(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            arm_bytes, _, _, _ = write_sample_repo(root)
            (root / "app/src/main/jniLibs/arm64-v8a/mgba_libretro.so").write_bytes(arm_bytes)
            problems = guard.verify(root)
            self.assertTrue(any("duplicate core filename" in p for p in problems), problems)

    def test_rejects_duplicate_content_under_arbitrary_name(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            _, x86_bytes, _, _ = write_sample_repo(root)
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

    def test_apk_passes_when_packaged_stripped_entries_match_pins(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            _, _, arm_stripped, x86_stripped = write_sample_repo(root, with_kt=True)
            apk = root / "app-debug.apk"
            write_sample_apk(apk, {
                "lib/arm64-v8a/libmgba_libretro.so": arm_stripped,
                "lib/x86_64/libmgba_libretro.so": x86_stripped,
            })
            self.assertEqual(guard.verify(root), [])
            self.assertEqual(guard.verify_apk(root, apk), [])

    def test_apk_rejects_mismatched_hash_and_missing_abi(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            _, _, arm_stripped, x86_stripped = write_sample_repo(root, with_kt=True)

            bad_hash_apk = root / "bad-hash.apk"
            write_sample_apk(bad_hash_apk, {
                "lib/arm64-v8a/libmgba_libretro.so": b"tampered-stripped",
                "lib/x86_64/libmgba_libretro.so": x86_stripped,
            })
            hash_problems = guard.verify_apk(root, bad_hash_apk)
            self.assertTrue(any("sha256 mismatch" in p for p in hash_problems), hash_problems)

            missing_abi_apk = root / "missing-abi.apk"
            write_sample_apk(missing_abi_apk, {
                "lib/arm64-v8a/libmgba_libretro.so": arm_stripped,
            })
            missing_problems = guard.verify_apk(root, missing_abi_apk)
            self.assertTrue(any("missing packaged canonical core binary" in p for p in missing_problems), missing_problems)


if __name__ == "__main__":
    unittest.main()
