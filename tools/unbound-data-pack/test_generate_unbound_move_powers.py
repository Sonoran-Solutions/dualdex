import tempfile
import unittest
from pathlib import Path

import generate_unbound_move_powers as gen


class UnboundMovePowerGeneratorTest(unittest.TestCase):
    def test_committed_table_verifies_rom_free(self):
        gen.verify_committed()

    def test_tampered_table_is_rejected(self):
        original = gen.OUT_PATH.read_text(encoding="utf-8")
        with tempfile.TemporaryDirectory() as tmp:
            tampered = Path(tmp) / "UnboundMovePowerTable.kt"
            tampered.write_text(original.replace("/* 48 */ ", "/* 48 */ 999, ", 1), encoding="utf-8")
            with self.assertRaises(ValueError):
                gen.verify_committed(tampered)

    def test_key_unbound_pre_nerf_powers_are_pinned(self):
        text = gen.OUT_PATH.read_text(encoding="utf-8")
        import re
        m = re.search(r"val POWER: IntArray = intArrayOf\(([\s\S]*?)\)", text)
        self.assertIsNotNone(m)
        cleaned = re.sub(r"/\*.*?\*/", "", m.group(1))
        powers = [int(x) for x in re.findall(r"\d+", cleaned)]
        self.assertEqual(len(powers), 923)
        expected = {
            53: 95,   # Flamethrower
            56: 120,  # Hydro Pump
            57: 95,   # Surf
            58: 95,   # Ice Beam
            59: 120,  # Blizzard
            71: 25,   # Absorb
            85: 95,   # Thunderbolt
            87: 120,  # Thunder
            126: 120, # Fire Blast
            141: 20,  # Leech Life
            257: 100, # Heat Wave
            295: 70,  # Luster Purge
            296: 70,  # Mist Ball
            309: 100, # Meteor Mash
            315: 140, # Overheat
            330: 95,  # Muddy Water
            359: 90,  # Aura Sphere
            369: 140, # Draco Meteor
            370: 90,  # Dragon Pulse
            428: 140, # Leaf Storm
            517: 120, # Origin Pulse
            549: 75,  # Glaciate
            742: 130, # Glacial Lance
        }
        for move_id, power in expected.items():
            self.assertEqual(powers[move_id], power, f"Unbound move {move_id} power mismatch")


if __name__ == "__main__":
    unittest.main()
