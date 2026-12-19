#!/usr/bin/env python3
"""Unit tests for post-beta H&S 2.0.5 differential oracle evidence and JS parity."""
import copy
import json
import unittest
from pathlib import Path

import post_beta_evidence as pbe


class PostBetaEvidenceTest(unittest.TestCase):
    def test_committed_artifact_matches_oracle_and_shipped_js_bundle(self):
        pos, neg = pbe.verify_artifact()
        self.assertGreaterEqual(pos, 103)
        self.assertGreaterEqual(neg, 25)

    def test_corrupted_roll_fails_verification(self):
        doc = json.loads(Path(pbe.EVIDENCE_PATH).read_text())
        corrupted = copy.deepcopy(doc)
        corrupted["positiveVectors"][0]["expectedRolls"][0] += 1
        with self.assertRaises(AssertionError):
            pbe.verify_artifact(corrupted)

    def test_flail_tier_boundaries(self):
        # 48 * hp // max_hp thresholds: <=1 -> 200, <=4 -> 150, <=9 -> 100, <=16 -> 80, <=32 -> 40, >32 -> 20
        self.assertEqual(pbe.flail_bp(1, 48), 200)
        self.assertEqual(pbe.flail_bp(2, 48), 150)
        self.assertEqual(pbe.flail_bp(4, 48), 150)
        self.assertEqual(pbe.flail_bp(5, 48), 100)
        self.assertEqual(pbe.flail_bp(9, 48), 100)
        self.assertEqual(pbe.flail_bp(10, 48), 80)
        self.assertEqual(pbe.flail_bp(16, 48), 80)
        self.assertEqual(pbe.flail_bp(17, 48), 40)
        self.assertEqual(pbe.flail_bp(32, 48), 40)
        self.assertEqual(pbe.flail_bp(33, 48), 20)
        self.assertEqual(pbe.flail_bp(48, 48), 20)

    def test_user_hp_scaled_boundaries(self):
        self.assertEqual(pbe.user_hp_bp(150, 200, 200), 150)
        self.assertEqual(pbe.user_hp_bp(150, 100, 200), 75)
        self.assertEqual(pbe.user_hp_bp(150, 1, 300), 1)

    def test_weight_scaled_boundaries_and_modifiers(self):
        # sWeightToDamageTable: <100->20, <250->40, <500->60, <1000->80, <2000->100, >=2000->120
        for weight, expected in [
            (1, 20), (99, 20), (100, 40), (249, 40), (250, 60),
            (499, 60), (500, 80), (999, 80), (1000, 100), (1999, 100), (2000, 120), (9999, 120),
        ]:
            self.assertEqual(pbe.low_kick_bp(weight), expected, f"weight={weight}")

        # sHeatCrashPowerTable: ratio 0..5+ -> 40, 40, 60, 80, 100, 120
        for atk_w, def_w, expected in [
            (10, 100, 40), (100, 100, 40), (199, 100, 40),
            (200, 100, 60), (300, 100, 80), (400, 100, 100), (500, 100, 120), (5000, 100, 120),
        ]:
            self.assertEqual(pbe.heat_crash_bp(atk_w, def_w), expected, f"{atk_w}/{def_w}")

        # GetBattlerWeight: Heavy Metal (*2), Light Metal (//2), Float Stone (//2), floor 1.
        self.assertEqual(pbe.battler_weight(9), 855)
        self.assertEqual(pbe.battler_weight(9, heavy_metal=True), 1710)
        self.assertEqual(pbe.battler_weight(9, light_metal=True), 427)
        self.assertEqual(pbe.battler_weight(9, light_metal=True, float_stone=True), 213)
        # Gastly (92) is 1 hg -> Light Metal + Float Stone floors at 1.
        self.assertEqual(pbe.battler_weight(92, light_metal=True, float_stone=True), 1)

    def test_kotlin_species_weights_table_matches_json(self):
        import re
        kt_path = pbe.ROOT / "app/src/main/java/com/dualdex/calculator/Hns205SpeciesWeights.kt"
        kt_text = kt_path.read_text()
        body = re.search(r"intArrayOf\((.*?)\)", kt_text, re.S)
        self.assertIsNotNone(body)
        cleaned = re.sub(r"/\*.*?\*/", "", body.group(1))
        arr = [int(x.strip()) for x in cleaned.split(",") if x.strip()]
        positive = {idx: w for idx, w in enumerate(arr) if w > 0}
        self.assertEqual(positive, pbe.SPECIES_WEIGHTS)


if __name__ == "__main__":
    unittest.main()
