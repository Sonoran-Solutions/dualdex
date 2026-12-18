import hashlib
import struct
import tempfile
import unittest
from pathlib import Path

import generate_rowe_tables as gen


class RoweTablesGeneratorTest(unittest.TestCase):
    def test_committed_tables_verify_rom_free(self):
        sp_n, mv_n = gen.verify_committed()
        self.assertEqual(sp_n, gen.SPECIES_COUNT)
        self.assertEqual(mv_n, gen.MOVE_COUNT)

    def test_verify_detects_tampering(self):
        with tempfile.TemporaryDirectory() as tmp:
            bs_copy = Path(tmp) / "RoweBaseStatsTable.kt"
            bm_copy = Path(tmp) / "RoweMoveMetaTable.kt"
            bs_copy.write_text(gen.BASE_STATS_OUT.read_text(encoding="utf-8"), encoding="utf-8")
            bm_copy.write_text(gen.MOVE_META_OUT.read_text(encoding="utf-8"), encoding="utf-8")

            # Clean copies pass
            self.assertEqual(gen.verify_committed(bs_copy, bm_copy), (gen.SPECIES_COUNT, gen.MOVE_COUNT))

            # Flip a single base stat digit -> rejected
            tampered_bs = bs_copy.read_text(encoding="utf-8").replace("/* 0 */ 0,", "/* 0 */ 1,", 1)
            bs_copy.write_text(tampered_bs, encoding="utf-8")
            with self.assertRaises(ValueError):
                gen.verify_committed(bs_copy, bm_copy)

            # Restore base stats, tamper a move entry -> rejected
            bs_copy.write_text(gen.BASE_STATS_OUT.read_text(encoding="utf-8"), encoding="utf-8")
            tampered_bm = bm_copy.read_text(encoding="utf-8").replace("/* 0 */ 0,", "/* 0 */ 9,", 1)
            bm_copy.write_text(tampered_bm, encoding="utf-8")
            with self.assertRaises(ValueError):
                gen.verify_committed(bs_copy, bm_copy)

    def test_synthetic_extraction_and_fail_closed_validation(self):
        min_len = max(
            gen.BASE_STATS_OFFSET + gen.SPECIES_COUNT * gen.BASE_STATS_STRIDE,
            gen.BATTLE_MOVES_OFFSET + gen.MOVE_COUNT * gen.BATTLE_MOVES_STRIDE,
        )
        rom = bytearray(min_len)
        # Populate species 1 (Bulbasaur) and species 1551 (Alolan Rattata)
        struct.pack_into("<6HBB", rom, gen.BASE_STATS_OFFSET + 1 * 64, 45, 49, 49, 45, 65, 65, 12, 3)
        struct.pack_into("<6HBB", rom, gen.BASE_STATS_OFFSET + 1551 * 64, 30, 56, 35, 72, 25, 35, 17, 0)
        # Populate move 33 (Tackle, Physical=0), 585 (Moonblast, Special=1), 45 (Growl, Status=2), 344 (Adaptive=3)
        for mid, pwr, mtype, acc, pp, split in (
            (33, 40, 0, 100, 35, 0),
            (585, 95, 18, 100, 15, 1),
            (45, 0, 0, 100, 40, 2),
            (344, 90, 13, 100, 15, 3),
        ):
            off = gen.BATTLE_MOVES_OFFSET + mid * 56
            rom[off + 2] = pwr
            rom[off + 3] = mtype
            rom[off + 4] = acc
            rom[off + 5] = pp
            rom[off + 16] = split

        bs_rows, bm_rows = gen.extract_from_rom_bytes(
            bytes(rom),
            expected_rom_sha256=None,
            expected_base_stats_sha256=None,
            expected_battle_moves_sha256=None,
        )
        self.assertEqual(bs_rows[1], (45, 49, 49, 45, 65, 65, 12, 3))
        self.assertEqual(bs_rows[1551], (30, 56, 35, 72, 25, 35, 17, 0))
        self.assertEqual(bm_rows[33], (40, 0, 100, 35, 0))
        self.assertEqual(bm_rows[585], (95, 18, 100, 15, 1))
        self.assertEqual(bm_rows[45], (0, 0, 100, 40, 2))
        self.assertEqual(bm_rows[344], (90, 13, 100, 15, 3))

        # Wrong ROM SHA-256 must fail closed
        with self.assertRaises(ValueError):
            gen.extract_from_rom_bytes(bytes(rom))

        # Out-of-domain split value (4) must fail closed
        bad_split = bytearray(rom)
        bad_split[gen.BATTLE_MOVES_OFFSET + 33 * 56 + 16] = 4
        with self.assertRaises(ValueError):
            gen.extract_from_rom_bytes(
                bytes(bad_split),
                expected_rom_sha256=None,
                expected_base_stats_sha256=None,
                expected_battle_moves_sha256=None,
            )

        # Out-of-domain u16 base stat (> 255) must fail closed
        bad_stat = bytearray(rom)
        struct.pack_into("<H", bad_stat, gen.BASE_STATS_OFFSET + 1 * 64, 300)
        with self.assertRaises(ValueError):
            gen.extract_from_rom_bytes(
                bytes(bad_stat),
                expected_rom_sha256=None,
                expected_base_stats_sha256=None,
                expected_battle_moves_sha256=None,
            )


if __name__ == "__main__":
    unittest.main()
