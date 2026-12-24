#!/usr/bin/env python3
"""The move-power check must fail when the evidence and the shipped bundle disagree."""
import copy
import json
import unittest

import move_power_evidence as evidence


class MovePowerEvidenceTest(unittest.TestCase):
    def setUp(self):
        self.doc = json.loads(evidence.EVIDENCE.read_text())

    def test_committed_evidence_covers_every_counter_and_roll(self):
        self.assertEqual({str(move): len(domain) for move, domain in evidence.COUNTERS.items()},
                         {move: len(answers) for move, answers in self.doc["counters"].items()})
        self.assertEqual(100, sum(count for _, count in self.doc["magnitude"]))
        self.assertEqual(256, sum(count for _, count in self.doc["present"]))

    def test_one_changed_value_is_reported(self):
        mutations = {
            "fury cutter power": lambda d: d["counters"]["210"][3].__setitem__(0, 170),
            "retaliate multiplier": lambda d: d["counters"]["514"][1].__setitem__(1, 4096),
            "magnitude weight": lambda d: d["magnitude"][0].__setitem__(1, 10),
            "present power": lambda d: d["present"][1].__setitem__(0, 50),
            "grassy magnitude": lambda d: d.__setitem__("grassyMagnitude", 4096),
            "poltergeist failure": lambda d: d["poltergeistFails"].__setitem__("noItem", 0),
            "natural gift failure": lambda d: d["naturalGiftFails"].__setitem__("klutz", 0),
            "spit up failure": lambda d: d["spitUpFails"].__setitem__(0, 0),
            "triple kick strike": lambda d: d["strikes"]["167"].__setitem__(2, 20),
            "lash out power": lambda d: d["lashOut"].__setitem__(0, 150),
        }
        for label, mutate in mutations.items():
            with self.subTest(label):
                doc = copy.deepcopy(self.doc)
                mutate(doc)
                self.assertNotEqual(self.doc, doc)
                with self.assertRaises(SystemExit):
                    evidence.check(doc)


if __name__ == "__main__":
    unittest.main()
