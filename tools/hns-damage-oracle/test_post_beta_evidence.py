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
        self.assertGreaterEqual(pos, 30)
        self.assertGreaterEqual(neg, 5)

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


if __name__ == "__main__":
    unittest.main()
