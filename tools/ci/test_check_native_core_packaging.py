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


def add_nds_core(root: Path) -> dict[str, bytes]:
    """Add a consistent NDS core to a with_kt sample repo; returns its APK entries."""
    source, packaged, apk = {}, {}, {}
    for abi in guard.SUPPORTED_ABIS:
        data, stripped = f"nds-{abi}".encode(), f"nds-stripped-{abi}".encode()
        (root / guard.JNILIBS_DIR / abi / guard.NDS_CORE).write_bytes(data)
        source[abi] = (len(data), hashlib.sha256(data).hexdigest())
        packaged[abi] = (len(stripped), hashlib.sha256(stripped).hexdigest())
        apk[f"lib/{abi}/{guard.NDS_CORE}"] = stripped
    (root / guard.NDS_PROVENANCE_DOC).write_text(
        "\n".join(
            [f"| `{a}` | `{guard.NDS_CORE}` | `{n}` | `{s}` | `00` |" for a, (n, s) in source.items()]
            + [f"| `lib/{a}/{guard.NDS_CORE}` | `{a}` | `{n}` | `{s}` |" for a, (n, s) in packaged.items()]
        ),
        encoding="utf-8",
    )
    with (root / guard.CORE_PROVENANCE_KT).open("a", encoding="utf-8") as kt:
        for name, pins in ((guard.NDS_KT_SOURCE_MAP, source), (guard.NDS_KT_APK_MAP, packaged)):
            rows = ", ".join(f'"{a}" to "{s}"' for a, (_, s) in pins.items())
            kt.write(f"\nval {name}: Map<String, String> = mapOf({rows})\n")
    return apk


class NdsCorePackagingTest(unittest.TestCase):
    def setUp(self) -> None:
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        _, _, arm, x86 = write_sample_repo(self.root, with_kt=True)
        self.mgba_apk = {"lib/arm64-v8a/libmgba_libretro.so": arm, "lib/x86_64/libmgba_libretro.so": x86}

    def lib(self, abi: str, name: str = guard.NDS_CORE) -> Path:
        return self.root / guard.JNILIBS_DIR / abi / name

    def apk_problems(self, entries: dict[str, bytes]) -> list[str]:
        apk = self.root / "app.apk"
        write_sample_apk(apk, {**self.mgba_apk, **entries})
        return guard.verify_apk(self.root, apk)

    def assert_problem(self, text: str, problems: list[str]) -> None:
        self.assertTrue(any(text in p for p in problems), problems)

    def test_absent_core_is_fine(self) -> None:
        self.assertEqual(guard.verify(self.root), [])
        self.assertEqual(self.apk_problems({}), [])
        self.assertEqual(guard.main(["--root", str(self.root)]), 0)

    def test_complete_core_passes(self) -> None:
        apk = add_nds_core(self.root)
        self.assertEqual(guard.verify(self.root), [])
        self.assertEqual(self.apk_problems(apk), [])
        self.assertEqual(guard.main(["--root", str(self.root)]), 0)

    def test_core_must_cover_every_abi(self) -> None:
        apk = add_nds_core(self.root)
        self.lib("x86_64").unlink()
        self.assert_problem("missing NDS core binary", guard.verify(self.root))
        apk.pop(f"lib/x86_64/{guard.NDS_CORE}")
        self.assert_problem("missing packaged NDS core binary", self.apk_problems(apk))

    def test_tampered_core_is_rejected(self) -> None:
        apk = add_nds_core(self.root)
        self.lib("arm64-v8a").write_bytes(b"tampered")
        self.assert_problem("size or sha256 mismatch", guard.verify(self.root))
        apk[f"lib/arm64-v8a/{guard.NDS_CORE}"] = b"tampered"
        self.assert_problem("size or sha256 mismatch", self.apk_problems(apk))

    def test_core_without_provenance_is_rejected(self) -> None:
        apk = add_nds_core(self.root)
        (self.root / guard.NDS_PROVENANCE_DOC).unlink()
        self.assert_problem("missing provenance document", guard.verify(self.root))
        self.assert_problem("missing provenance document", self.apk_problems(apk))

    def test_kotlin_pins_must_match(self) -> None:
        add_nds_core(self.root)
        kt = self.root / guard.CORE_PROVENANCE_KT
        good = kt.read_text(encoding="utf-8")
        for name in (guard.NDS_KT_SOURCE_MAP, guard.NDS_KT_APK_MAP):
            kt.write_text(good.replace(name, "RENAMED"), encoding="utf-8")
            self.assert_problem(name, guard.verify(self.root))

    def test_unprefixed_name_is_rejected(self) -> None:
        self.lib("x86_64", guard.NDS_FORBIDDEN_DUPLICATE).write_bytes(b"dev build")
        self.assert_problem("unprefixed core filename", guard.verify(self.root))
        self.assert_problem(
            "unprefixed core filename", self.apk_problems({f"lib/x86_64/{guard.NDS_FORBIDDEN_DUPLICATE}": b"dev"})
        )


if __name__ == "__main__":
    unittest.main()
