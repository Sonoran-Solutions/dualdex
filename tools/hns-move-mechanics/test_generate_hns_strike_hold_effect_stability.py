#!/usr/bin/env python3
"""Upstream-free tests of the strike hold-effect generator's fail-closed checks."""
import json
import unittest
from unittest import mock

import generate_hns_strike_hold_effect_stability as gen

CHECKED = {"attacker": {"onAttackerAfterHit", "onStatusChange", "onHpThreshold"},
           "target": {"onTargetAfterHit", "onStatusChange", "onHpThreshold"}}


def judge(effect, role, flags=(), sites=(), window=()):
    gen.judge(effect, role, {effect: list(flags)}, CHECKED, {effect: set(sites)}, set(window))


class StrikeHoldEffectStabilityTest(unittest.TestCase):
    def setUp(self):
        self.contract = json.loads(gen.CONTRACT.read_text())

    def test_committed_contract_is_consistent(self):
        gen.main(["--check"])

    def test_the_whole_window_and_every_item_timing_was_checked(self):
        self.assertEqual(25, len(self.contract["betweenStrikeStates"]))
        self.assertEqual("MOVEEND_MULTIHIT_MOVE", self.contract["betweenStrikeStates"][-1])
        self.assertEqual({role: sorted(flags) for role, flags in CHECKED.items()}, self.contract["checkedTimingFlags"])

    def test_reactive_items_are_never_admitted(self):
        attacker, target = self.contract["attackerStableHoldEffects"], self.contract["targetStableHoldEffects"]
        for name in gen.NEVER | {"RESTORE_PCT_HP", "CURE_STATUS", "ATTACK_UP", "MENTAL_HERB"}:
            self.assertNotIn("HOLD_EFFECT_" + name, attacker + target)
        for name in ("FOCUS_SASH", "FOCUS_BAND", "RESIST_BERRY", "WEAKNESS_POLICY", "STICKY_BARB"):
            self.assertIn("HOLD_EFFECT_" + name, attacker)
            self.assertNotIn("HOLD_EFFECT_" + name, target)

    def test_a_timing_flag_rejects_only_the_role_it_fires_for(self):
        judge("HOLD_EFFECT_X", "attacker", ["onTargetAfterHit", "leftovers"])
        for role, flag in (("target", "onTargetAfterHit"), ("attacker", "onAttackerAfterHit"),
                           ("attacker", "onHpThreshold"), ("target", "onStatusChange")):
            with self.assertRaises(ValueError):
                judge("HOLD_EFFECT_X", role, [flag])

    def test_an_unreviewed_reader_or_a_window_handler_rejects(self):
        judge("HOLD_EFFECT_X", "target", sites=["battle_util.c:CalcAttackStat"])
        with self.assertRaises(ValueError):
            judge("HOLD_EFFECT_X", "target", sites=["battle_util.c:NewFunction"])
        with self.assertRaises(ValueError):
            judge("HOLD_EFFECT_X", "attacker", window=["HOLD_EFFECT_X"])
        with self.assertRaises(ValueError):
            gen.judge("HOLD_EFFECT_Y", "attacker", {}, CHECKED, {}, set())

    def test_endure_and_resist_sites_reject_a_target_holder(self):
        for site in gen.TARGET_ONLY_SITES:
            judge("HOLD_EFFECT_X", "attacker", sites=[site])
            with self.assertRaises(ValueError):
                judge("HOLD_EFFECT_X", "target", sites=[site])

    def test_barred_or_duplicated_claims_are_refused(self):
        for extra in ("FLINCH", "ROCKY_HELMET", "LIFE_ORB", "LEFTOVERS"):
            with mock.patch.object(gen, "EITHER_ROLE", gen.EITHER_ROLE + (extra,)), self.assertRaises(ValueError):
                gen.claims()

    def test_flag_table_reads_literals_only(self):
        entry = "    [HOLD_EFFECT_X] =\n    {\n        .onHpThreshold = %s,\n        .leftovers = FALSE,\n    },\n"
        self.assertEqual({"HOLD_EFFECT_X": ["onHpThreshold"]}, gen.hold_effect_flags(entry % "TRUE"))
        with self.assertRaises(ValueError):
            gen.hold_effect_flags(entry % "B_CONFIG >= GEN_5")


if __name__ == "__main__":
    unittest.main()
