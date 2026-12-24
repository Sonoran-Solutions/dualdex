#!/usr/bin/env python3
"""The fixed-damage check must fail when the evidence and the shipped bundle disagree."""
import copy
import json
import unittest

import fixed_damage_evidence as evidence


class FixedDamageEvidenceTest(unittest.TestCase):
    def setUp(self):
        self.doc = json.loads(evidence.EVIDENCE.read_text())

    def test_committed_evidence_covers_the_whole_psywave_domain(self):
        self.assertEqual({str(level) for level in range(1, 101)}, set(self.doc["psywave"]))
        self.assertTrue(all(len(rolls) == 101 for rolls in self.doc["psywave"].values()))
        self.assertEqual(len(evidence.LEVEL_PAIRS) * len(evidence.HP_VALUES) * 2, len(self.doc["ohko"]))

    def test_one_changed_value_is_reported(self):
        for mutate in (lambda d: d["psywave"]["50"].__setitem__(40, 1), lambda d: d["ohko"][0].__setitem__("damage", 99)):
            doc = copy.deepcopy(self.doc)
            mutate(doc)
            with self.assertRaises(SystemExit):
                evidence.check(doc)

    def test_iron_ball_grounding_never_revives_a_failed_one_hit_ko(self):
        cases = [(51, 0, 0), (50, evidence.STURDY, 0), (51, evidence.STURDY, 0), (50, 0, 200)]
        answers = evidence.run_bundle([evidence.request(90, 50, level, 200, ability, iron_ball=True, def_types=("Flying",))
                                       for level, ability, _ in cases])
        self.assertEqual([[damage] * 16 for *_, damage in cases], [answer["damage"] for answer in answers])

    def test_one_hit_ko_scope_is_conditional_and_silent_on_accuracy_under_no_guard(self):
        rolled, sure = evidence.run_bundle([evidence.request(12, 50, 50, 200, 0, no_guard=flag) for flag in (False, True)])
        for answer in (rolled, sure):
            self.assertTrue(answer["damageScope"].startswith("If the hit succeeds and the target is not protected"))
        self.assertIn("Accuracy is", rolled["damageScope"])
        self.assertNotIn("Accuracy is", sure["damageScope"])


if __name__ == "__main__":
    unittest.main()
