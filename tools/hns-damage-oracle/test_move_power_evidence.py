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

    def test_fling_evidence_is_the_pinned_function_over_the_whole_catalogue(self):
        self.assertEqual(901, self.doc["flingItems"])
        self.assertLessEqual({"CanFling", "CanBattlerGetOrLoseItem", "GetFlingPowerFromItemId", "flingCase"}, set(self.doc["sourceSha256"]))
        requests, expected = evidence.replays(self.doc)
        cases = {label: damage for label, damage in expected if label.startswith("Fling")}
        self.assertEqual(900, sum(label.startswith("Fling item ") for label in cases))
        self.assertEqual((130, 10, 90), tuple(cases[f"Fling item {item}"] for item in (484, 514, 250)))
        # Mail, the e-Reader Enigma Berry, a Z-Crystal and a reusable HM cannot be flung.
        for item in (199, 581, 357, 682):
            self.assertIsNone(cases[f"Fling item {item}"])
        for label in ("noItem", "klutz", "embargo", "magicRoom"):
            self.assertEqual([0] * 16, cases[f"Fling {label}"])
        for label in ("paradoxBoosterEnergy", "formItem", "unread item"):
            self.assertIsNone(cases[f"Fling {label}"])

    def test_one_changed_value_is_reported(self):
        mutations = {
            "fury cutter power": lambda d: d["counters"]["210"][3].__setitem__(0, 170),
            "retaliate multiplier": lambda d: d["counters"]["514"][1].__setitem__(1, 4096),
            "magnitude weight": lambda d: d["magnitude"][0].__setitem__(1, 10),
            "present power": lambda d: d["present"][1].__setitem__(0, 50),
            "grassy magnitude": lambda d: d.__setitem__("grassyMagnitude", 4096),
            "poltergeist failure": lambda d: d["poltergeistFails"].__setitem__("noItem", 0),
            "natural gift failure": lambda d: d["naturalGiftFails"].__setitem__("klutz", 0),
            "fling power": lambda d: d["flingPower"].__setitem__("130", "136,484"),
            "fling failure": lambda d: d["flingBlockedPower"].__setitem__("klutz", 10),
            "unflingable item": lambda d: d["flingPower"].__setitem__("50", d["flingPower"]["50"] + ",199"),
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
