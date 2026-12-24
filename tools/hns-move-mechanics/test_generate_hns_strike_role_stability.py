#!/usr/bin/env python3
"""Upstream-free tests of the strike-role stability generator's fail-closed readers."""
import unittest
from unittest import mock

import generate_hns_strike_role_stability as gen

RESOLUTION = """static enum MoveEndResult (*const sMoveEndHandlers[])(void) =
{
    [%s] = First,
    [MOVEEND_MULTIHIT_MOVE] = Second,
    [MOVEEND_LATER] = Never,
};
"""


class StrikeRoleStabilityTest(unittest.TestCase):
    def test_committed_contract_is_consistent(self):
        gen.main(["--check"])

    def test_reviewed_list_may_not_overlap_the_both_role_list(self):
        with mock.patch.object(gen, "ATTACKER_STABLE", gen.ATTACKER_STABLE + ("Insomnia",)):
            with self.assertRaises(ValueError):
                gen.ability_ids()

    def test_dispatched_abilities_are_never_claimed(self):
        self.assertFalse({gen.symbol(name) for name in gen.ATTACKER_STABLE} & gen.ATTACKER_DISPATCH)

    def test_window_stops_at_the_multihit_state(self):
        with mock.patch.object(gen, "_extract_c_function", side_effect=lambda text, name: name), \
                mock.patch.object(gen, "case_block", side_effect=lambda text, label: label):
            states, bodies = gen.between_strike_window(RESOLUTION % "MOVEEND_SET_VALUES", "")
            self.assertEqual(["MOVEEND_SET_VALUES", "MOVEEND_MULTIHIT_MOVE"], states)
            self.assertNotIn("Never", bodies)
            with self.assertRaises(ValueError):
                gen.between_strike_window(RESOLUTION % "MOVEEND_OTHER", "")

    def test_missing_ability_case_is_refused(self):
        with self.assertRaises(ValueError):
            gen.case_block("switch (caseID) {}", "ABILITYEFFECT_MOVE_END_ATTACKER")


if __name__ == "__main__":
    unittest.main()
