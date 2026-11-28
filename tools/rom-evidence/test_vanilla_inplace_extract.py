import contextlib
import hashlib
import io
import json
from pathlib import Path
import struct
import tempfile
import unittest

import vanilla_inplace_extract as vi


STRIDES = {
    "gBaseStats": 28, "gSpeciesNames": 11, "gBattleMoves": 12, "gMoveNames": 13,
    "gItems": 44, "gTypeEffectiveness": 3,
}
COUNTS = {
    "gBaseStats": 412, "gSpeciesNames": 412, "gBattleMoves": 355, "gMoveNames": 355,
}
# Use sparse, independent offsets so every table can be relocated without its neighbours.
DEFAULTS = {
    "BPRE": (0x254784, 0x245EE0, 0x250C04, 0x247094, 0x3DB028, 0x24F0C0),
    "BPEE": (0x3203CC, 0x3185C8, 0x31C898, 0x31977C, 0x5839A0, 0x31AC8C),
}
CHART = (
    (0, 5, 5), (0, 8, 5), (10, 10, 5), (10, 11, 5), (10, 12, 20), (10, 15, 20),
    (11, 10, 20), (11, 11, 5), (11, 12, 5), (12, 11, 20), (13, 11, 20), (13, 4, 0),
    (1, 0, 20), (4, 2, 0), (7, 0, 0), (14, 17, 0), (12, 10, 5), (7, 8, 5), (17, 8, 5),
    (16, 16, 20), (0xFE, 0xFE, 0), (0, 7, 0), (1, 7, 0), (0xFF, 0xFF, 0),
)


def gen3(text, stride):
    codes = {" ": 0, "é": 0x1B, "?": 0xAC, "-": 0xAE}
    for decimal in range(10):
        codes[str(decimal)] = 0xA1 + decimal
    for letter in range(26):
        codes[chr(65 + letter)] = 0xBB + letter
        codes[chr(97 + letter)] = 0xD5 + letter
    return (bytes(codes[character] for character in text) + b"\xff").ljust(stride, b"\0")


def build_rom(code="BPRE", *, relocated=False, rebalanced=False, compact=False):
    if compact:
        offsets = (0x1000, 0x4000, 0x6000, 0x8000, 0xA000, 0xF000)
        size = 0x10000
    elif relocated:
        offsets = (0xD04000, 0xC03003, 0xB02000, 0xA01005, 0x901000, 0x801003)
        size = 16 * 1024 * 1024
    else:
        offsets, size = DEFAULTS[code], 16 * 1024 * 1024
    positions = dict(zip(STRIDES, offsets))
    counts = dict(COUNTS, gItems=375 if code == "BPRE" else 377, gTypeEffectiveness=len(CHART))
    rom = bytearray(size)
    rom[0xA0:0xAC] = b"INPLACE TEST"
    rom[0xAC:0xB0] = code.encode("ascii")
    rom[0xB2] = 0x96
    rom[0xBD] = (-(sum(rom[0xA0:0xBD]) + 0x19)) & 0xFF

    def row(table, index):
        stride = STRIDES[table]
        offset = positions[table] + index * stride
        return memoryview(rom)[offset:offset + stride]

    for index in range(1, counts["gBaseStats"]):
        if not 252 <= index <= 276:
            row("gBaseStats", index)[:8] = bytes((50, 60, 70, 80, 90, 100, 12, 3))
        row("gSpeciesNames", index)[:] = gen3(f"Species{index}", 11)
    for index, name in enumerate(("BULBASAUR", "Ivysaur", "VENUSAUR"), 1):
        row("gSpeciesNames", index)[:] = gen3(name, 11)
        row("gBaseStats", index)[0] = (65 if rebalanced else 45) + (index - 1) * 15

    for index in range(1, counts["gBattleMoves"]):
        row("gBattleMoves", index)[1:5] = bytes((50, 0, 100, 20))
        row("gMoveNames", index)[:] = gen3(f"Move{index}", 13)
    row("gMoveNames", 0)[:] = gen3("-", 13)
    row("gMoveNames", 1)[:] = gen3("POUND", 13)
    row("gMoveNames", 2)[:] = gen3("KARATE CHOP", 13)
    row("gBattleMoves", 1)[1:5] = bytes((55 if rebalanced else 40, 0, 100, 35))
    row("gBattleMoves", 2)[1:5] = bytes((65 if rebalanced else 50, 1, 100, 25))
    row("gBattleMoves", 14)[1] = 0
    row("gBattleMoves", 33)[1] = 35

    description = 0x400
    rom[description:description + 10] = gen3("Dummy", 10)
    names = ["????????", "MASTER BALL", "ULTRA BALL", "GREAT BALL", "POKé BALL"]
    for index in range(counts["gItems"]):
        item = row("gItems", index)
        item[:14] = gen3(names[index] if index < len(names) else f"Item{index}", 14)
        struct.pack_into("<H", item, 14, index)
        struct.pack_into("<I", item, 20, vi.ROM_BASE + description)

    for index, triple in enumerate(CHART):
        row("gTypeEffectiveness", index)[:] = bytes(triple)
    return rom, positions, counts


class VanillaInplaceTest(unittest.TestCase):
    def assert_unavailable(self, rom, table):
        report = vi.extract_tables(bytes(rom))
        self.assertNotEqual(report["status"], "OK")
        self.assertFalse(report["tables"][table]["sanity_ok"])
        self.assertIsNone(report["tables"][table]["table_sha256"])
        self.assertIsNone(report["runtime_config"])

    def test_both_families_extract_at_default_and_relocated_addresses(self):
        for code, variant in (("BPRE", "firered-inplace"), ("BPEE", "emerald-inplace")):
            for relocated in (False, True):
                with self.subTest(code=code, relocated=relocated):
                    rom, positions, counts = build_rom(code, relocated=relocated)
                    report = vi.extract_tables(bytes(rom))
                    self.assertEqual((report["status"], report["family"], report["variant"]),
                                     ("OK", "vanilla_inplace", variant))
                    self.assertEqual(report["rom_sha256"], hashlib.sha256(rom).hexdigest())
                    self.assertEqual(set(report["tables"]), set(STRIDES))
                    for name, stride in STRIDES.items():
                        table = report["tables"][name]
                        offset, count = positions[name], counts[name]
                        self.assertEqual(table, {
                            "sanity_ok": True, "gba_address": f"0x{vi.ROM_BASE + offset:08x}",
                            "stride": stride, "count_estimate": count,
                            "table_sha256": hashlib.sha256(rom[offset:offset + stride * count]).hexdigest(),
                        })

    def test_edited_starter_stats_and_move_powers_remain_discoverable(self):
        original, _, _ = build_rom(compact=True)
        modified, _, _ = build_rom(compact=True, rebalanced=True)
        first = vi.extract_tables(bytes(original))
        second = vi.extract_tables(bytes(modified))
        self.assertEqual(second["status"], "OK")
        self.assertEqual(first["runtime_config"], second["runtime_config"])
        for table in ("gBaseStats", "gBattleMoves"):
            self.assertNotEqual(first["tables"][table]["table_sha256"], second["tables"][table]["table_sha256"])

    def test_zeroed_and_late_padded_tables_fail(self):
        for table, stride in STRIDES.items():
            with self.subTest(table=table):
                rom, positions, counts = build_rom(compact=True)
                start = positions[table] + (counts[table] - 2) * stride
                rom[start:start + 2 * stride] = bytes(2 * stride)
                self.assert_unavailable(rom, table)

        rom = bytearray(0x10000)
        rom[0xAC:0xB0] = b"BPRE"
        self.assertEqual(vi.extract_tables(bytes(rom))["status"], "NO_TABLES_FOUND")

    def test_truncation_and_misaligned_records_fail(self):
        for table in STRIDES:
            with self.subTest(table=table):
                rom, positions, counts = build_rom(compact=True)
                start, stride = positions[table], STRIDES[table]
                self.assert_unavailable(rom[:start + counts[table] * stride - 1], table)
        for table in ("gBaseStats", "gBattleMoves", "gItems"):
            with self.subTest(table=table):
                rom, positions, counts = build_rom(compact=True)
                start = positions[table]
                end = start + counts[table] * STRIDES[table]
                rom[start:end + 1] = b"\x00" + rom[start:end]
                self.assert_unavailable(rom, table)

    def test_contradictory_stats_moves_items_and_names_fail(self):
        cases = (
            ("gBaseStats", 2 * 28 + 6, b"\x0a"),
            ("gBaseStats", 0, b"\xff"),
            ("gBattleMoves", 12 + 4, b"\x18"),
            ("gBattleMoves", 100 * 12 + 3, b"\x65"),
            ("gSpeciesNames", 11 + 2, b"\xfe"),
            ("gMoveNames", 2 * 13 + 2, b"\xfe"),
            ("gItems", 2 * 44 + 20, struct.pack("<I", 0x02000100)),
            ("gItems", 3 * 44 + 14, b"\x02"),
        )
        for table, relative, payload in cases:
            with self.subTest(table=table, relative=relative):
                rom, positions, _ = build_rom(compact=True)
                offset = positions[table] + relative
                rom[offset:offset + len(payload)] = payload
                self.assert_unavailable(rom, table)

    def test_chart_conflicting_duplicate_invalid_delimiter_and_missing_anchor_fail(self):
        for row, replacement in (
            (17, (0, 5, 20)), (20, (0xFE, 0xFE, 10)), (21, (0, 5, 20)),
            (13, (4, 2, 10)), (len(CHART) - 1, (0xFF, 0x00, 0)),
        ):
            with self.subTest(row=row, replacement=replacement):
                rom, positions, _ = build_rom(compact=True)
                offset = positions["gTypeEffectiveness"] + row * 3
                rom[offset:offset + 3] = bytes(replacement)
                self.assert_unavailable(rom, "gTypeEffectiveness")

    def test_duplicate_full_table_is_ambiguous(self):
        rom, positions, counts = build_rom(compact=True)
        table = "gBattleMoves"
        offset = positions[table]
        copy = rom[offset:offset + counts[table] * STRIDES[table]]
        rom.extend(copy)
        report = vi.extract_tables(bytes(rom))
        self.assertEqual(report["tables"][table]["reason"], "ambiguous_table")
        self.assertIsNone(report["runtime_config"])

    def test_unsupported_family_and_size_bounds_fail(self):
        rom, _, _ = build_rom(compact=True)
        rom[0x120:0x126] = b"RHHEXP"
        with self.assertRaisesRegex(ValueError, "vanilla table layout"):
            vi.extract_tables(bytes(rom))
        rom[0xAC:0xB0] = b"AXVE"
        with self.assertRaisesRegex(ValueError, "vanilla table layout"):
            vi.extract_tables(bytes(rom))
        with self.assertRaisesRegex(ValueError, "size out of bounds"):
            vi.extract_tables(b"\0" * (vi.FIRST_DATA_OFFSET - 1))

    def test_json_schema_and_private_checkout_guard(self):
        rom, positions, counts = build_rom("BPEE", compact=True)
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            source = root / "fixture.gba"
            source.write_bytes(rom)
            stdout = io.StringIO()
            args = ["--rom", str(source)]
            with contextlib.redirect_stdout(stdout):
                self.assertEqual(vi.main(args), 0)
            payload = stdout.getvalue()
            self.assertNotIn("BULBASAUR", payload)
            self.assertNotIn("ULTRA BALL", payload)
            report = json.loads(payload)
            self.assertEqual((report["schema_version"], report["game_code"]), (1, "BPEE"))
            config = report["runtime_config"]
            self.assertEqual(config["tables"]["species"], dict(
                count=412, baseStatsAddress=vi.ROM_BASE + positions["gBaseStats"], baseStatsStride=28,
                namesAddress=vi.ROM_BASE + positions["gSpeciesNames"], namesStride=11,
            ))
            self.assertEqual(config["tables"]["moves"]["categoryRule"], "BY_TYPE_GEN3")
            self.assertEqual(config["tables"]["moves"]["namesStride"], 13)
            self.assertEqual(config["tables"]["items"]["descPtrOffset"], 20)
            self.assertEqual(config["typeChart"], {
                "address": vi.ROM_BASE + positions["gTypeEffectiveness"],
                "count": counts["gTypeEffectiveness"], "encoding": "GEN3_TRIPLES",
            })

            checkout = root / "checkout"
            checkout.mkdir()
            (checkout / ".git").write_text("gitdir: /fake/worktree")
            alias = root / "checkout_alias"
            alias.symlink_to(checkout, target_is_directory=True)
            for output in (checkout / "report.json", alias / "linked.json"):
                err = io.StringIO()
                with contextlib.redirect_stderr(err):
                    self.assertEqual(vi.main(args + ["--output", str(output)]), 2)
                self.assertIn("outside Git checkouts", err.getvalue())
                self.assertFalse(output.exists())
            approved = checkout / "synthetic.json"
            self.assertEqual(vi.main(args + ["--output", str(approved), "--allow-synthetic"]), 0)
            self.assertEqual(json.loads(approved.read_text()), report)

            private = root / "private.json"
            self.assertEqual(vi.main(args + ["--output", str(private)]), 0)
            self.assertEqual(json.loads(private.read_text()), report)
            private.unlink()
            private.hardlink_to(source)
            with contextlib.redirect_stderr(io.StringIO()):
                self.assertEqual(vi.main(args + ["--output", str(private)]), 2)
            self.assertEqual(source.read_bytes(), rom)

    def test_cli_rejects_oversized_file(self):
        with tempfile.TemporaryDirectory() as folder:
            source = Path(folder) / "oversized.gba"
            with source.open("wb") as handle:
                handle.truncate(vi.MAX_ROM + 1)
            err = io.StringIO()
            with contextlib.redirect_stderr(err):
                self.assertEqual(vi.main(["--rom", str(source)]), 2)
            self.assertIn("size limit", err.getvalue())

    def test_accepts_retail_pokeblock_case_token_in_items_table(self):
        # Retail FireRed & Emerald item "{POKEBLOCK} CASE" uses 55 56 57 58 59 from charmap.txt.
        pokeblock_case = b"\x55\x56\x57\x58\x59\x00\xbd\xbb\xcd\xbf\xff\x00\x00\x00"
        for code in ("BPRE", "BPEE"):
            rom, positions, _ = build_rom(code)
            item_pos = positions["gItems"] + 261 * STRIDES["gItems"]
            rom[item_pos:item_pos + 14] = pokeblock_case
            report = vi.extract_tables(bytes(rom))
            self.assertEqual(report["status"], "OK", f"{code} failed with {{POKEBLOCK}} CASE: {report}")
            self.assertTrue(report["tables"]["gItems"]["sanity_ok"])
            self.assertIsNotNone(report["runtime_config"])

        # Isolated invalid bytes outside documented multi-tile tokens must still be rejected.
        rom, positions, _ = build_rom("BPEE")
        item_pos = positions["gItems"] + 261 * STRIDES["gItems"]
        rom[item_pos:item_pos + 14] = b"\x55\x00\xbd\xbb\xcd\xbf\xff" + b"\x00" * 7
        report = vi.extract_tables(bytes(rom))
        self.assertNotEqual(report["status"], "OK")
        self.assertFalse(report["tables"]["gItems"]["sanity_ok"])
        self.assertEqual(report["tables"]["gItems"]["reason"], "no_valid_anchor")
        self.assertIsNone(report["runtime_config"])


if __name__ == "__main__":
    unittest.main()
