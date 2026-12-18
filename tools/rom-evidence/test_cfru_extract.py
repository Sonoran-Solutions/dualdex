import contextlib
import hashlib
import io
import json
from pathlib import Path
import struct
import tempfile
import unittest

import cfru_extract as ce
from ups_identity import MAX_ROM

MIB = 1024 * 1024
BASE_SIZE = 16 * MIB
CFRU_SIZE = 32 * MIB


def _encode_gen3(text: str) -> bytes:
    table = {" ": 0x00, "-": 0xAE, ".": 0xAD, "?": 0xAC, "!": 0xAB}
    for i in range(10):
        table[str(i)] = 0xA1 + i
    for i in range(26):
        table[chr(ord("A") + i)] = 0xBB + i
        table[chr(ord("a") + i)] = 0xD5 + i
    return bytes(table[ch] for ch in text) + b"\xFF"


def _write_gba_header(buf: bytearray, title: str = "POKEMON FIRE", code: str = "BPRE") -> None:
    buf[0xA0:0xA0 + len(title)] = title.encode("ascii")
    buf[0xAC:0xB0] = code.encode("ascii")
    buf[0xB2] = 0x96
    buf[0xBD] = (-(sum(buf[0xA0:0xBD]) + 0x19)) & 0xFF


def _write_species_names(buf: bytearray, offset: int, count: int) -> None:
    for i in range(count):
        label = "??????" if i == 0 else f"Mon{i}"
        encoded = _encode_gen3(label)[:10]
        if encoded[-1] != 0xFF:
            encoded = encoded[:-1] + b"\xFF"
        padded = encoded.ljust(11, b"\x00")
        buf[offset + i * 11:offset + (i + 1) * 11] = padded


def _write_base_stats(buf: bytearray, offset: int, count: int) -> None:
    for i in range(count):
        if i == 0:
            continue
        row = bytearray(28)
        row[0:6] = bytes([45 + (i % 40), 49, 49, 45, 65, 65])
        row[6] = 12 if i <= 3 else (i % 18)
        row[7] = 3 if i <= 3 else (i % 18)
        buf[offset + i * 28:offset + (i + 1) * 28] = row


def _write_battle_moves(buf: bytearray, offset: int, count: int) -> None:
    for i in range(count):
        row = bytearray(12)
        if i > 0:
            row[0] = 0
            row[1] = 40 if i in (1, 10, 33) else (0 if i in (14, 28) else 50)
            row[2] = i % 18
            row[3] = 100
            row[4] = 35
            row[10] = 2 if row[1] == 0 else (i % 2)
        buf[offset + i * 12:offset + (i + 1) * 12] = row


def _write_items(buf: bytearray, offset: int, count: int, pointer_name_offset: int) -> None:
    ptr_text = _encode_gen3("Special Item")
    buf[pointer_name_offset:pointer_name_offset + len(ptr_text)] = ptr_text
    ptr_gba = ce.ROM_BASE + pointer_name_offset
    for i in range(count):
        row = bytearray(44)
        if i == 0:
            row[0] = 0xFF
        elif i == 5:
            struct.pack_into("<I", row, 0, ptr_gba)
        else:
            enc = _encode_gen3(f"Item{i}")[:14]
            if enc[-1] != 0xFF:
                enc = enc[:-1] + b"\xFF"
            row[0:len(enc)] = enc
        struct.pack_into("<H", row, 14, i)
        buf[offset + i * 44:offset + (i + 1) * 44] = row


def _write_type_matrix(buf: bytearray, offset: int, dim: int = 24, neutral: int = 10) -> None:
    matrix = bytearray([neutral] * (dim * dim))
    entries = {
        (0, 5): 5, (0, 7): 0, (0, 8): 5,
        (1, 0): 20, (1, 2): 5, (1, 7): 0, (1, 8): 20,
        (4, 2): 0, (4, 10): 20, (4, 13): 20,
        (7, 0): 0, (7, 8): neutral, (7, 14): 20,
        (10, 10): 5, (10, 11): 5, (10, 12): 20,
        (11, 10): 20, (11, 11): 5, (11, 12): 5,
        (12, 10): 5, (12, 11): 20, (12, 12): 5,
        (13, 4): 0, (13, 11): 20, (13, 12): 5,
        (14, 17): 0,
        (16, 8): 5, (16, 16): 20,
        (17, 8): neutral,
    }
    if dim == 24:
        entries.update({
            (16, 23): 0, (1, 23): 5, (3, 23): 20, (8, 23): 20,
            (23, 0): neutral, (23, 1): 20, (23, 3): 5, (23, 8): 5,
            (23, 10): 5, (23, 16): 20, (23, 17): 20,
        })
    elif dim == 19:
        entries[(16, 18)] = 0
        entries[(18, 16)] = 20
    for (atk, dfn), mult in entries.items():
        if atk < dim and dfn < dim:
            matrix[atk * dim + dfn] = mult
    buf[offset:offset + len(matrix)] = matrix


def _write_icon_table(buf: bytearray, offset: int, count: int, sprite_offset: int) -> None:
    for i in range(count):
        struct.pack_into("<I", buf, offset + i * 4, ce.ROM_BASE + sprite_offset + i * 16)


def _build_synthetic_pair() -> tuple[bytes, bytes]:
    base = bytearray(BASE_SIZE)
    _write_gba_header(base)
    # Place vanilla tables in base 16 MiB
    v_names, v_stats, v_moves, v_items, v_types, v_icons = (
        0x245EE0, 0x254784, 0x250C04, 0x3DB028, 0x24F050, 0x3D37A0
    )
    _write_species_names(base, v_names, 40)
    _write_base_stats(base, v_stats, 40)
    _write_battle_moves(base, v_moves, 40)
    _write_items(base, v_items, 40, 0x3E0000)
    _write_type_matrix(base, v_types, 18)
    _write_icon_table(base, v_icons, 40, 0x400000)

    # Wire literal-pool words in base
    struct.pack_into("<I", base, 0x040FEC, ce.ROM_BASE + v_names)
    struct.pack_into("<I", base, 0x03F7C8, ce.ROM_BASE + v_stats)
    struct.pack_into("<I", base, 0x00E358, ce.ROM_BASE + v_moves)
    struct.pack_into("<I", base, 0x09A958, ce.ROM_BASE + v_items)
    struct.pack_into("<I", base, 0x01E300, ce.ROM_BASE + v_types)
    struct.pack_into("<I", base, 0x096C68, ce.ROM_BASE + v_icons)

    # Build 32 MiB CFRU ROM with repointed tables in upper 16 MiB
    cfru = bytearray(CFRU_SIZE)
    cfru[:BASE_SIZE] = base
    c_names, c_stats, c_moves, c_items, c_types, c_icons = (
        0x1200000, 0x1210000, 0x1220000, 0x1230000, 0x1240000, 0x1250000
    )
    _write_species_names(cfru, c_names, 64)
    _write_base_stats(cfru, c_stats, 64)
    _write_battle_moves(cfru, c_moves, 48)
    _write_items(cfru, c_items, 32, 0x1238000)
    _write_type_matrix(cfru, c_types, 24)
    _write_icon_table(cfru, c_icons, 64, 0x1260000)

    struct.pack_into("<I", cfru, 0x040FEC, ce.ROM_BASE + c_names)
    struct.pack_into("<I", cfru, 0x03F7C8, ce.ROM_BASE + c_stats)
    struct.pack_into("<I", cfru, 0x00E358, ce.ROM_BASE + c_moves)
    struct.pack_into("<I", cfru, 0x09A958, ce.ROM_BASE + c_items)
    struct.pack_into("<I", cfru, 0x01E300, ce.ROM_BASE + c_types)
    struct.pack_into("<I", cfru, 0x096C68, ce.ROM_BASE + c_icons)
    return bytes(base), bytes(cfru)


class CfruExtractTest(unittest.TestCase):
    def test_repointed_table_discovery_with_base_and_standalone(self):
        base, cfru = _build_synthetic_pair()
        for label, report in (
            ("with_base", ce.extract_tables(cfru, base)),
            ("standalone", ce.extract_tables(cfru)),
        ):
            with self.subTest(mode=label):
                self.assertEqual(report["status"], "OK")
                self.assertEqual(report["rom_size"], CFRU_SIZE)
                self.assertEqual(report["rom_sha256"], hashlib.sha256(cfru).hexdigest())
                tables = report["tables"]
                self.assertEqual(set(tables.keys()), {
                    "gSpeciesNames", "gBaseStats", "gBattleMoves",
                    "gItems", "gTypeEffectiveness", "gMonIconTable",
                })
                self.assertEqual(tables["gSpeciesNames"]["gba_address"], "0x09200000")
                self.assertEqual(tables["gSpeciesNames"]["stride"], 11)
                self.assertEqual(tables["gSpeciesNames"]["count_estimate"], 64)
                self.assertTrue(tables["gSpeciesNames"]["sanity_ok"])
                self.assertEqual(
                    tables["gSpeciesNames"]["table_sha256"],
                    hashlib.sha256(cfru[0x1200000:0x1200000 + 64 * 11]).hexdigest(),
                )
                self.assertEqual(tables["gBaseStats"]["gba_address"], "0x09210000")
                self.assertEqual(tables["gBaseStats"]["stride"], 28)
                self.assertEqual(tables["gBaseStats"]["count_estimate"], 64)
                self.assertEqual(tables["gBattleMoves"]["gba_address"], "0x09220000")
                self.assertEqual(tables["gBattleMoves"]["stride"], 12)
                self.assertEqual(tables["gBattleMoves"]["count_estimate"], 48)
                self.assertEqual(tables["gItems"]["gba_address"], "0x09230000")
                self.assertEqual(tables["gItems"]["stride"], 44)
                self.assertEqual(tables["gItems"]["count_estimate"], 32)
                self.assertEqual(tables["gTypeEffectiveness"]["gba_address"], "0x09240000")
                self.assertEqual(tables["gTypeEffectiveness"]["stride"], 24)
                self.assertEqual(tables["gTypeEffectiveness"]["count_estimate"], 24)
                self.assertEqual(tables["gMonIconTable"]["gba_address"], "0x09250000")
                self.assertEqual(tables["gMonIconTable"]["stride"], 4)
                self.assertEqual(tables["gMonIconTable"]["count_estimate"], 64)
                serialized = json.dumps(report)
                self.assertNotIn("Mon1", serialized)
                self.assertNotIn("Special Item", serialized)

    def test_base_comparison_discovers_non_primary_literal_site_and_thumb_ldr(self):
        base, cfru = _build_synthetic_pair()
        base_mut = bytearray(base)
        cfru_mut = bytearray(cfru)
        # Clear primary literal pool site for gBattleMoves in both; put vanilla ptr at custom aligned site
        # and repointed ptr in cfru_mut, plus a Thumb `ldr r0, [pc, #0]` at 0x00E338 pointing to 0x00E33C.
        struct.pack_into("<I", base_mut, 0x00E358, 0)
        struct.pack_into("<I", cfru_mut, 0x00E358, 0)
        struct.pack_into("<H", base_mut, 0x00E338, 0x4800)  # ldr r0, [pc, #0] -> 0x00E33C
        struct.pack_into("<I", base_mut, 0x00E33C, ce.ROM_BASE + 0x250C04)
        struct.pack_into("<H", cfru_mut, 0x00E338, 0x4800)
        struct.pack_into("<I", cfru_mut, 0x00E33C, ce.ROM_BASE + 0x1220000)

        # Also test GF header indirection for gBaseStats via 0x080001BC
        struct.pack_into("<I", cfru_mut, 0x03F7C8, 0x080001BC)
        struct.pack_into("<I", cfru_mut, 0x0001BC, ce.ROM_BASE + 0x1210000)

        report = ce.extract_tables(bytes(cfru_mut), bytes(base_mut))
        self.assertEqual(report["status"], "OK")
        self.assertEqual(report["tables"]["gBattleMoves"]["gba_address"], "0x09220000")
        self.assertEqual(report["tables"]["gBaseStats"]["gba_address"], "0x09210000")

    def test_out_of_range_pointer_refusal(self):
        _, cfru = _build_synthetic_pair()
        bad = bytearray(cfru)
        # Point gSpeciesNames into EWRAM and gBaseStats past 0x0A000000.
        struct.pack_into("<I", bad, 0x040FEC, 0x02024000)
        struct.pack_into("<I", bad, 0x03F7C8, 0x0B000000)
        report = ce.extract_tables(bytes(bad))
        self.assertEqual(report["status"], "PARTIAL")
        for key in ("gSpeciesNames", "gBaseStats"):
            self.assertFalse(report["tables"][key]["sanity_ok"])
            self.assertIsNone(report["tables"][key]["gba_address"])
            self.assertIsNone(report["tables"][key]["table_sha256"])
            self.assertEqual(report["tables"][key]["reason"], "pointer_out_of_range")

    def test_sanity_failure_refusal(self):
        _, cfru = _build_synthetic_pair()
        bad = bytearray(cfru)
        # Wipe repointed gBaseStats and gBattleMoves contents to zeros (valid ROM pointer, failed sanity).
        bad[0x1210000:0x1210000 + 64 * 28] = b"\x00" * (64 * 28)
        bad[0x1220000:0x1220000 + 48 * 12] = b"\xFF" * (48 * 12)
        report = ce.extract_tables(bytes(bad))
        self.assertEqual(report["status"], "PARTIAL")
        self.assertFalse(report["tables"]["gBaseStats"]["sanity_ok"])
        self.assertIsNone(report["tables"]["gBaseStats"]["table_sha256"])
        self.assertFalse(report["tables"]["gBattleMoves"]["sanity_ok"])
        self.assertIsNone(report["tables"]["gBattleMoves"]["table_sha256"])

    def test_size_cap_and_cli_refusal(self):
        with self.assertRaises(ValueError):
            ce.extract_tables(b"\x00" * (ce.MIN_ROM_HEADER - 1))
        with tempfile.TemporaryDirectory() as tmp:
            oversize = Path(tmp) / "too_big.gba"
            with oversize.open("wb") as f:
                f.seek(MAX_ROM)
                f.write(b"\x00")
            err = io.StringIO()
            with contextlib.redirect_stderr(err):
                rc = ce.main(["--rom", str(oversize)])
            self.assertEqual(rc, 2)
            self.assertIn("size limit", err.getvalue())

            _, cfru = _build_synthetic_pair()
            rom_path = Path(tmp) / "cfru.gba"
            rom_path.write_bytes(cfru)
            out = io.StringIO()
            with contextlib.redirect_stdout(out):
                rc = ce.main(["--rom", str(rom_path)])
            self.assertEqual(rc, 0)
            parsed = json.loads(out.getvalue())
            self.assertEqual(parsed["status"], "OK")

    def test_type_chart_refuses_zero_and_constant_blocks(self):
        _, cfru = _build_synthetic_pair()
        for label, payload in (
            ("zeros_576", b"\x00" * 576),
            ("constant_10", b"\x0A" * 576),
            ("constant_1", b"\x01" * 576),
        ):
            with self.subTest(case=label):
                bad = bytearray(cfru)
                bad[0x1240000:0x1240000 + 576] = payload
                report = ce.extract_tables(bytes(bad))
                self.assertEqual(report["status"], "PARTIAL")
                entry = report["tables"]["gTypeEffectiveness"]
                self.assertFalse(entry["sanity_ok"])
                self.assertEqual(entry["count_estimate"], 0)
                self.assertIsNone(entry["table_sha256"])

    def test_type_chart_distinguishes_padded_18x18_and_19x19_from_24x24(self):
        _, cfru = _build_synthetic_pair()
        for dim in (18, 19):
            for pad_byte in (0x00, 0x0A):
                with self.subTest(dim=dim, pad=pad_byte):
                    rom = bytearray(cfru)
                    rom[0x1240000:0x1240000 + 576] = bytes([pad_byte] * 576)
                    _write_type_matrix(rom, 0x1240000, dim=dim, neutral=10)
                    report = ce.extract_tables(bytes(rom))
                    self.assertEqual(report["status"], "OK")
                    entry = report["tables"]["gTypeEffectiveness"]
                    self.assertTrue(entry["sanity_ok"])
                    self.assertEqual(entry["stride"], dim)
                    self.assertEqual(entry["count_estimate"], dim)
                    self.assertEqual(
                        entry["table_sha256"],
                        hashlib.sha256(rom[0x1240000:0x1240000 + dim * dim]).hexdigest(),
                    )

    def test_type_chart_refuses_ambiguous_matching_dimensions(self):
        from unittest import mock

        _, cfru = _build_synthetic_pair()
        with mock.patch.object(ce, "_matches_type_matrix", side_effect=lambda _block, dim: dim in (18, 24)):
            ok, stride, count, err = ce._validate_type_effectiveness(cfru, 0x1240000)
            self.assertFalse(ok)
            self.assertEqual((stride, count), (0, 0))
            self.assertEqual(err, "ambiguous_type_effectiveness")
            report = ce.extract_tables(cfru)
            self.assertEqual(report["status"], "PARTIAL")
            self.assertFalse(report["tables"]["gTypeEffectiveness"]["sanity_ok"])
            self.assertEqual(report["tables"]["gTypeEffectiveness"]["reason"], "ambiguous_type_effectiveness")
            self.assertIsNone(report["tables"]["gTypeEffectiveness"]["table_sha256"])

    def _build_valid_triple_table(self) -> bytes:
        triples = [
            # Standard matchups before 0xFE Foresight separator
            (0, 5, 5), (0, 8, 5),
            (1, 0, 20), (1, 2, 5), (1, 5, 20), (1, 8, 20),
            (4, 2, 0), (4, 10, 20), (4, 13, 20),
            (7, 0, 0), (7, 14, 20),
            (10, 10, 5), (10, 11, 5), (10, 12, 20),
            (11, 10, 20), (11, 11, 5), (11, 12, 5),
            (12, 10, 5), (12, 11, 20), (12, 12, 5),
            (13, 4, 0), (13, 11, 20), (13, 12, 5),
            (14, 17, 0), (16, 8, 5), (16, 16, 20),
            # Foresight section
            (0xFE, 0xFE, 0),
            (0, 7, 0), (1, 7, 0),
            # Terminator
            (0xFF, 0xFF, 0),
        ]
        return b"".join(bytes(t) for t in triples)

    def test_triple_table_fallback_accepts_valid_table_and_rejects_degenerate_or_conflicting(self):
        _, cfru = _build_synthetic_pair()
        valid_triples = self._build_valid_triple_table()
        rom = bytearray(cfru)
        rom[0x1240000:0x1240000 + 576] = b"\xFF" * 576
        rom[0x1240000:0x1240000 + len(valid_triples)] = valid_triples
        report = ce.extract_tables(bytes(rom))
        self.assertEqual(report["status"], "OK")
        entry = report["tables"]["gTypeEffectiveness"]
        self.assertTrue(entry["sanity_ok"])
        self.assertEqual(entry["stride"], 3)
        self.assertEqual(entry["count_estimate"], len(valid_triples) // 3 - 1)

        # Astra counterexample: only Normal->Ghost repeated with multipliers 0, 5, and 20
        single_pair = bytearray()
        for mult in (0, 5, 20) * 7:
            single_pair.extend((0, 7, mult))
        single_pair.extend((0xFF, 0xFF, 0))
        bad1 = bytearray(cfru)
        bad1[0x1240000:0x1240000 + 576] = b"\xFF" * 576
        bad1[0x1240000:0x1240000 + len(single_pair)] = single_pair
        ok1, s1, c1, err1 = ce._validate_type_effectiveness(bytes(bad1), 0x1240000)
        self.assertFalse(ok1)
        self.assertEqual((s1, c1), (0, 0))
        self.assertEqual(err1, "conflicting_type_effectiveness")
        rep1 = ce.extract_tables(bytes(bad1))
        self.assertEqual(rep1["status"], "PARTIAL")
        self.assertFalse(rep1["tables"]["gTypeEffectiveness"]["sanity_ok"])

        # Same pair repeated identically 21 times (no conflict, but lacks distinct matchups/anchors)
        repeated_same = bytes((0, 7, 0)) * 21 + bytes((0xFF, 0xFF, 0))
        bad_repeat = bytearray(cfru)
        bad_repeat[0x1240000:0x1240000 + 576] = b"\xFF" * 576
        bad_repeat[0x1240000:0x1240000 + len(repeated_same)] = repeated_same
        ok_rep, _, _, err_rep = ce._validate_type_effectiveness(bytes(bad_repeat), 0x1240000)
        self.assertFalse(ok_rep)
        self.assertEqual(err_rep, "invalid_type_effectiveness")

        # Valid table with one conflicting duplicate entry in the same section -> rejected
        conflicting = bytearray(valid_triples[:-3])
        conflicting.extend((10, 12, 5))  # Fire -> Grass contradicts earlier (10, 12, 20)
        conflicting.extend((0xFF, 0xFF, 0))
        bad2 = bytearray(cfru)
        bad2[0x1240000:0x1240000 + 576] = b"\xFF" * 576
        bad2[0x1240000:0x1240000 + len(conflicting)] = conflicting
        ok2, s2, c2, err2 = ce._validate_type_effectiveness(bytes(bad2), 0x1240000)
        self.assertFalse(ok2)
        self.assertEqual((s2, c2), (0, 0))
        self.assertEqual(err2, "conflicting_type_effectiveness")

    def _write_move_names(self, buf: bytearray, offset: int, count: int, stride: int = 13) -> None:
        names = {0: "-", 1: "Pound", 2: "Karate Chop"}
        for i in range(count):
            label = names.get(i, f"Move{i}")
            enc = _encode_gen3(label)[:stride]
            if enc[-1] != 0xFF:
                enc = enc[:-1] + b"\xFF"
            buf[offset + i * stride:offset + (i + 1) * stride] = enc.ljust(stride, b"\x00")

    def test_cfru_sparse_24x24_matrix_preferred_over_dead_vanilla_triples(self):
        _, cfru = _build_synthetic_pair()
        rom = bytearray(cfru)
        # Clear legacy literal-pool pointer at 0x01E300 and wire a dead vanilla triple table at Rev 1 pool 0x01E958.
        struct.pack_into("<I", rom, 0x01E300, 0)
        dead_triples = self._build_valid_triple_table()
        rom[0x24F050:0x24F050 + len(dead_triples)] = dead_triples
        struct.pack_into("<I", rom, 0x01E958, ce.ROM_BASE + 0x24F050)

        # Write a real CFRU zero-initialized sparse 24x24 matrix (neutral=0, immune=1, half=5, double=20)
        # in upper ROM and reference it from an aligned code literal pool word (not in static anchor list).
        sparse_off = 0x1244000
        _write_type_matrix(rom, sparse_off, dim=24, neutral=0)
        # Replace dense immune=0 entries with CFRU sparse immune=1.
        for atk, dfn in ((0, 7), (1, 7), (4, 2), (7, 0), (13, 4), (14, 17), (16, 23)):
            rom[sparse_off + atk * 24 + dfn] = 1
        # Keep TYPE_BLANK (0x14) row/col at 0 (neutral).
        struct.pack_into("<I", rom, 0x1280000, ce.ROM_BASE + sparse_off)
        # Also provide gMoveNames via GF header 0x000148 so runtime_config is emitted.
        move_names_off = 0x1270000
        self._write_move_names(rom, move_names_off, 48, stride=13)
        struct.pack_into("<I", rom, 0x000148, ce.ROM_BASE + move_names_off)

        report = ce.extract_tables(bytes(rom))
        self.assertEqual(report["status"], "OK")
        entry = report["tables"]["gTypeEffectiveness"]
        self.assertTrue(entry["sanity_ok"])
        self.assertEqual(entry["gba_address"], f"0x{ce.ROM_BASE + sparse_off:08x}")
        self.assertEqual(entry["stride"], 24)
        self.assertEqual(entry["count_estimate"], 24)
        rc = report["runtime_config"]
        self.assertIsNotNone(rc)
        self.assertEqual(rc["typeChart"]["encoding"], "CFRU_BYTE_MATRIX")
        self.assertEqual(rc["typeChart"]["count"], 24)
        self.assertEqual(rc["typeChart"]["neutralByte"], 0)
        self.assertEqual(rc["typeChart"]["immuneByte"], 1)

    def test_gf_header_icon_move_names_fallback_and_rev1_base(self):
        base, cfru = _build_synthetic_pair()
        base_rev1 = bytearray(base)
        base_rev1[0xBC] = 1  # FireRed Rev 1 version byte
        # Recompute GBA header complement checksum.
        base_rev1[0xBD] = (-(sum(base_rev1[0xA0:0xBD]) + 0x19)) & 0xFF

        rom = bytearray(cfru)
        # Clear primary icon pool site; expose gMonIconTable ONLY via GF header 0x000138.
        struct.pack_into("<I", rom, 0x096C68, 0)
        struct.pack_into("<I", rom, 0x000138, ce.ROM_BASE + 0x1250000)

        # Place gMoveNames at 0x1270000 and wire GF header 0x000148.
        move_names_off = 0x1270000
        self._write_move_names(rom, move_names_off, 48, stride=13)
        struct.pack_into("<I", rom, 0x000148, ce.ROM_BASE + move_names_off)

        for label, report in (
            ("rev1_base", ce.extract_tables(bytes(rom), bytes(base_rev1))),
            ("standalone", ce.extract_tables(bytes(rom))),
        ):
            with self.subTest(mode=label):
                self.assertEqual(report["status"], "OK")
                self.assertEqual(report["tables"]["gMonIconTable"]["gba_address"], "0x09250000")
                rc = report["runtime_config"]
                self.assertIsNotNone(rc)
                self.assertEqual(rc["tables"]["moves"]["namesAddress"], ce.ROM_BASE + move_names_off)
                self.assertEqual(rc["tables"]["moves"]["namesStride"], 13)
                self.assertNotIn("Karate Chop", json.dumps(report))

        # Now clear 0x000148 and verify direct scan fallback requires a 32-bit ROM literal pointer ref.
        struct.pack_into("<I", rom, 0x000148, 0)
        rep_unref = ce.extract_tables(bytes(rom))
        self.assertEqual(rep_unref["status"], "OK")
        self.assertIsNone(rep_unref["runtime_config"])

        struct.pack_into("<I", rom, 0x1280004, ce.ROM_BASE + move_names_off)
        rep_ref = ce.extract_tables(bytes(rom))
        self.assertEqual(rep_ref["status"], "OK")
        self.assertIsNotNone(rep_ref["runtime_config"])
        self.assertEqual(rep_ref["runtime_config"]["tables"]["moves"]["namesAddress"], ce.ROM_BASE + move_names_off)

    def test_cfru_edge_rows_zero_stats_move_gap_empty_items_and_poke_ligatures(self):
        _, cfru = _build_synthetic_pair()
        rom = bytearray(cfru)

        # gBaseStats: insert an egg/placeholder row at slot 20 with 0 stats but nonzero genderRatio.
        egg_off = 0x1210000 + 20 * 28
        rom[egg_off:egg_off + 28] = b"\x00" * 28
        rom[egg_off + 16] = 0xFF  # genderRatio = genderless

        # gBattleMoves: expand to 70 rows with a 19-row all-zero Z-move gap at indices 25..43.
        _write_battle_moves(rom, 0x1220000, 70)
        rom[0x1220000 + 25 * 12:0x1220000 + 44 * 12] = b"\x00" * (19 * 12)

        # gItems: add Poke-ligature (0x53 0x54) + trailing residue after 0xFF in slot 10,
        # and an empty 0xFF placeholder slot at index 20 (past 1..15 sample validation).
        item10 = 0x1230000 + 10 * 44
        rom[item10:item10 + 14] = bytes([0x53, 0x54, 0xBC, 0xD5, 0xE0, 0xE0, 0xFF, 0xDE, 0xAD, 0x00, 0x00, 0x00, 0x00, 0x00])
        item20 = 0x1230000 + 20 * 44
        rom[item20:item20 + 14] = bytes([0xFF]) + b"\x00" * 13

        report = ce.extract_tables(bytes(rom))
        self.assertEqual(report["status"], "OK")
        self.assertEqual(report["tables"]["gBaseStats"]["count_estimate"], 64)
        self.assertEqual(report["tables"]["gBattleMoves"]["count_estimate"], 70)
        self.assertEqual(report["tables"]["gItems"]["count_estimate"], 32)


if __name__ == "__main__":
    unittest.main()
