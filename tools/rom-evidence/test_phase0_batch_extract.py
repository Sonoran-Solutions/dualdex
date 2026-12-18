import contextlib
import hashlib
import io
import json
from pathlib import Path
import struct
import tempfile
import unittest
from unittest.mock import patch

import cfru_extract as ce
import phase0_batch_extract as p0
import test_cfru_extract as tce
import test_expansion_extract as tee
import test_vanilla_inplace_extract as tvi


def _build_retail_firered_rev0_rom() -> bytearray:
    """Build a synthetic 16 MiB BPRE rev 0 ROM with valid vanilla table anchors."""
    base_rom, _, _ = tvi.build_rom("BPRE", relocated=False)
    base_rom[0xA0:0xAC] = b"POKEMON FIRE"
    base_rom[0xAC:0xB0] = b"BPRE"
    base_rom[0xB2] = 0x96
    base_rom[0xBC] = 0x00  # rev 0
    base_rom[0xBD] = (-(sum(base_rom[0xA0:0xBD]) + 0x19)) & 0xFF
    return base_rom


def _build_cfru_rom_from_base(base_rom: bytearray) -> bytearray:
    """Build a synthetic 32 MiB BPRE CFRU ROM sharing literal-pool sites with base_rom."""
    rom = bytearray(32 * 1024 * 1024)
    tce._write_gba_header(rom, title="POKEMON UNBD", code="BPRE")

    table_specs = {
        "gSpeciesNames": (0x1100000, 11, 520),
        "gBaseStats": (0x1200000, 28, 520),
        "gBattleMoves": (0x1300000, 12, 420),
        "gItems": (0x1400000, 44, 420),
        "gTypeEffectiveness": (0x1500000, 24, 24),
        "gMonIconTable": (0x1600000, 4, 520),
    }

    tce._write_species_names(rom, table_specs["gSpeciesNames"][0], 520)
    tce._write_base_stats(rom, table_specs["gBaseStats"][0], 520)
    tce._write_battle_moves(rom, table_specs["gBattleMoves"][0], 420)
    tce._write_items(rom, table_specs["gItems"][0], 420, pointer_name_offset=0x1480000)
    tce._write_type_matrix(rom, table_specs["gTypeEffectiveness"][0], dim=24)
    tce._write_icon_table(rom, table_specs["gMonIconTable"][0], 520, sprite_offset=0x1620000)

    for name, (off, _, _) in table_specs.items():
        site = ce.ANCHORS[name]["literal_pool_offsets"][0]
        ptr = ce.ROM_BASE + off
        struct.pack_into("<I", rom, site, ptr)
        struct.pack_into("<I", base_rom, site, ce.ROM_BASE + 0x200000)

    return rom


class Phase0BatchExtractTest(unittest.TestCase):
    def test_batch_extract_all_families_and_auto_firered_base(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            roms_dir = root / "private_roms"
            nested_dir = roms_dir / "nested"
            out_dir = root / "reports_out"
            nested_dir.mkdir(parents=True)

            firered_rom = _build_retail_firered_rev0_rom()
            emerald_rom, _, _ = tvi.build_rom("BPEE", relocated=True)
            emerald_rom[0xA0:0xAC] = b"EMER HACK   "
            emerald_rom[0xBD] = (-(sum(emerald_rom[0xA0:0xBD]) + 0x19)) & 0xFF
            cfru_rom = _build_cfru_rom_from_base(firered_rom)
            # Re-fix FireRed header complement if needed (site writes were > 0xC0).
            expansion_rom = tee._build_synthetic_expansion_rom()
            unknown_rom = bytearray(0x4000)
            unknown_rom[0xA0:0xAC] = b"MYSTERY GAME"
            unknown_rom[0xAC:0xB0] = b"XXXX"
            unknown_rom[0xB2] = 0x96
            unknown_rom[0xBD] = (-(sum(unknown_rom[0xA0:0xBD]) + 0x19)) & 0xFF

            (roms_dir / "firered_rev0.gba").write_bytes(firered_rom)
            (roms_dir / "emerald_reloc.gba").write_bytes(emerald_rom)
            (nested_dir / "cfru_hack.gba").write_bytes(cfru_rom)
            (nested_dir / "expansion_hack.gba").write_bytes(expansion_rom)
            (roms_dir / "unknown_rom.gba").write_bytes(unknown_rom)
            # Non-.gba files must be ignored.
            (roms_dir / "save_file.sav").write_bytes(b"\xAA" * 128)
            (roms_dir / "notes.txt").write_text("private notes", encoding="utf-8")

            stdout = io.StringIO()
            stderr = io.StringIO()
            with contextlib.redirect_stdout(stdout), contextlib.redirect_stderr(stderr):
                rc = p0.main([
                    "--roms-dir", str(roms_dir),
                    "--out-dir", str(out_dir),
                    "--allow-synthetic",
                ])
            self.assertEqual(rc, 0, msg=stderr.getvalue())

            summary_path = out_dir / "phase0-summary.json"
            self.assertTrue(summary_path.is_file())
            summary_raw = summary_path.read_text(encoding="utf-8")
            summary = json.loads(summary_raw)

            self.assertEqual(summary["schema_version"], 1)
            self.assertEqual(summary["status"], "OK")
            self.assertEqual(summary["verdict"], "NOT_A_SUPPORT_VERDICT")
            self.assertEqual(summary["rom_count"], 5)
            self.assertEqual(summary["extracted_ok_count"], 4)
            self.assertEqual(summary["error_count"], 0)
            self.assertFalse(summary["observe_enabled"])

            firered_sha = hashlib.sha256(firered_rom).hexdigest()
            self.assertEqual(summary["base_firered_sha256"], firered_sha)

            by_label = {entry["label"]: entry for entry in summary["roms"]}
            self.assertEqual(set(by_label), {
                "firered_rev0.gba",
                "emerald_reloc.gba",
                "cfru_hack.gba",
                "expansion_hack.gba",
                "unknown_rom.gba",
            })

            self.assertEqual(by_label["firered_rev0.gba"]["family"], "vanilla-retail")
            self.assertEqual(by_label["firered_rev0.gba"]["extractor"], "vanilla_inplace_extract.py")
            self.assertEqual(by_label["firered_rev0.gba"]["extraction_status"], "OK")
            self.assertTrue(by_label["firered_rev0.gba"]["has_runtime_config"])

            self.assertEqual(by_label["emerald_reloc.gba"]["family"], "emerald-inplace")
            self.assertEqual(by_label["emerald_reloc.gba"]["extractor"], "vanilla_inplace_extract.py")
            self.assertEqual(by_label["emerald_reloc.gba"]["extraction_status"], "OK")
            self.assertTrue(by_label["emerald_reloc.gba"]["has_runtime_config"])

            self.assertEqual(by_label["cfru_hack.gba"]["family"], "cfru-inplace")
            self.assertEqual(by_label["cfru_hack.gba"]["extractor"], "cfru_extract.py")
            self.assertEqual(by_label["cfru_hack.gba"]["extraction_status"], "OK")
            self.assertFalse(by_label["cfru_hack.gba"]["has_runtime_config"])

            self.assertEqual(by_label["expansion_hack.gba"]["family"], "pokeemerald-expansion")
            self.assertEqual(by_label["expansion_hack.gba"]["extractor"], "expansion_extract.py")
            self.assertEqual(by_label["expansion_hack.gba"]["extraction_status"], "OK")

            self.assertEqual(by_label["unknown_rom.gba"]["family"], "unknown")
            self.assertIsNone(by_label["unknown_rom.gba"]["extractor"])
            self.assertEqual(by_label["unknown_rom.gba"]["extraction_status"], "SKIPPED_UNKNOWN_FAMILY")

            # Verify per-ROM reports exist, carry expected sanitized metadata, and never leak paths/bytes.
            cfru_report = json.loads((out_dir / by_label["cfru_hack.gba"]["report_file"]).read_text(encoding="utf-8"))
            self.assertEqual(cfru_report["extraction"]["base_rom_sha256"], firered_sha)
            self.assertEqual(cfru_report["extraction"]["status"], "OK")

            emerald_report = json.loads((out_dir / by_label["emerald_reloc.gba"]["report_file"]).read_text(encoding="utf-8"))
            self.assertIsNotNone(emerald_report["runtime_config"])
            self.assertEqual(emerald_report["runtime_config"]["tables"]["id"], "vanilla_inplace_bpee")

            all_json_text = summary_raw + "".join(
                (out_dir / entry["report_file"]).read_text(encoding="utf-8")
                for entry in summary["roms"]
            )
            for forbidden in (str(root), "BULBASAUR", "MASTER BALL", "Special Item", "Species1", "private notes"):
                self.assertNotIn(forbidden, all_json_text)

    def test_private_checkout_guard_and_symlink_refusal(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            roms_dir = root / "roms"
            roms_dir.mkdir()
            checkout = root / "checkout"
            checkout.mkdir()
            (checkout / ".git").write_text("gitdir: /fake/worktree", encoding="utf-8")
            alias = root / "checkout_alias"
            alias.symlink_to(checkout, target_is_directory=True)

            for bad_out in (checkout / "out", alias / "out"):
                err = io.StringIO()
                with contextlib.redirect_stderr(err):
                    rc = p0.main(["--roms-dir", str(roms_dir), "--out-dir", str(bad_out)])
                self.assertEqual(rc, 2)
                self.assertIn("outside Git checkouts", err.getvalue())
                self.assertFalse((bad_out / "phase0-summary.json").exists())

            # With --allow-synthetic, writing into the checkout succeeds for synthetic tests.
            rc = p0.main([
                "--roms-dir", str(roms_dir),
                "--out-dir", str(checkout / "synthetic_out"),
                "--allow-synthetic",
            ])
            self.assertEqual(rc, 0)
            summary = json.loads((checkout / "synthetic_out" / "phase0-summary.json").read_text(encoding="utf-8"))
            self.assertEqual(summary["status"], "NO_ROMS_FOUND")
            self.assertEqual(summary["rom_count"], 0)

    def test_overwrite_guard_core_movie_pairing_and_corrupt_rom_isolation(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            roms_dir = root / "roms"
            out_dir = root / "out"
            roms_dir.mkdir()

            rom, _, _ = tvi.build_rom("BPEE", compact=True)
            (roms_dir / "valid.gba").write_bytes(rom)
            (roms_dir / "corrupt.gba").write_bytes(b"\x00" * 16)

            core = root / "mgba_libretro.so"
            core.write_bytes(b"ELF")
            movie = root / "test.movie"
            movie.write_text("run 10 0\nobserve start\n", encoding="utf-8")

            # Missing --movie when --core is passed fails closed.
            err = io.StringIO()
            with contextlib.redirect_stderr(err):
                rc = p0.main([
                    "--roms-dir", str(roms_dir),
                    "--out-dir", str(out_dir),
                    "--core", str(core),
                    "--allow-synthetic",
                ])
            self.assertEqual(rc, 2)
            self.assertIn("--core and --movie must be supplied together", err.getvalue())

            # Partial batch: valid.gba succeeds, corrupt.gba records IDENTIFY_ERROR cleanly.
            err = io.StringIO()
            with contextlib.redirect_stderr(err):
                rc = p0.main([
                    "--roms-dir", str(roms_dir),
                    "--out-dir", str(out_dir),
                    "--allow-synthetic",
                ])
            self.assertEqual(rc, 1)
            summary = json.loads((out_dir / "phase0-summary.json").read_text(encoding="utf-8"))
            self.assertEqual(summary["status"], "PARTIAL")
            self.assertEqual(summary["rom_count"], 2)
            self.assertEqual(summary["extracted_ok_count"], 1)
            self.assertEqual(summary["error_count"], 1)

            # Re-running without --overwrite refuses to clobber existing summary.
            err = io.StringIO()
            with contextlib.redirect_stderr(err):
                rc = p0.main([
                    "--roms-dir", str(roms_dir),
                    "--out-dir", str(out_dir),
                    "--allow-synthetic",
                ])
            self.assertEqual(rc, 2)
            self.assertIn("--overwrite", err.getvalue())

    def test_optional_rom_observe_wiring(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            roms_dir = root / "roms"
            out_dir = root / "out"
            roms_dir.mkdir()

            rom, _, _ = tvi.build_rom("BPEE", compact=True)
            rom_path = roms_dir / "emerald.gba"
            rom_path.write_bytes(rom)
            core = root / "mgba_libretro.so"
            core.write_bytes(b"ELF")
            movie = root / "test.movie"
            movie.write_text("run 10 0\nobserve start\n", encoding="utf-8")

            real_run_json = p0._run_json_tool

            def fake_run_json(cmd, *, timeout=120):
                if Path(cmd[1]).name == "rom_observe.py":
                    out_arg = Path(cmd[cmd.index("--output") + 1])
                    out_arg.write_text(json.dumps({
                        "schema_version": 1,
                        "status": "OBSERVED",
                        "verdict": "NOT_A_SUPPORT_VERDICT",
                        "observations": {"start": {"regions": {}, "probes": []}},
                    }) + "\n", encoding="utf-8")
                    return 0, None, ""
                return real_run_json(cmd, timeout=timeout)

            with patch.object(p0, "_run_json_tool", side_effect=fake_run_json):
                rc = p0.main([
                    "--roms-dir", str(roms_dir),
                    "--out-dir", str(out_dir),
                    "--core", str(core),
                    "--movie", str(movie),
                    "--allow-synthetic",
                ])
            self.assertEqual(rc, 0)
            summary = json.loads((out_dir / "phase0-summary.json").read_text(encoding="utf-8"))
            self.assertTrue(summary["observe_enabled"])
            self.assertEqual(summary["status"], "OK")
            entry = summary["roms"][0]
            self.assertEqual(entry["observation_status"], "OBSERVED")
            self.assertTrue((out_dir / entry["observation_file"]).is_file())
            per_rom = json.loads((out_dir / entry["report_file"]).read_text(encoding="utf-8"))
            self.assertEqual(per_rom["observation"]["status"], "OBSERVED")


if __name__ == "__main__":
    unittest.main()
