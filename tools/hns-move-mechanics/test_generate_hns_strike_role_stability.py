#!/usr/bin/env python3
"""Upstream-free tests of the strike-role stability generator's fail-closed readers."""
import json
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

    def test_mirror_move_is_barred_with_the_moves_it_can_call(self):
        contract = json.loads(gen.CONTRACT.read_text())
        self.assertEqual([102, 119, 166], contract["moveSlotRewritingMoveIds"])
        self.assertEqual([119], contract["moveSlotRewritingCallerIds"])
        self.assertIn("setOf(102, 119, 166)", gen.KOTLIN.read_text())

    def test_callers_are_found_through_other_callers(self):
        effects = {effect: [effect.replace("EFFECT", "MOVE")] for effect in gen.SUBMOVE_CALLERS}
        banned = {flag for _, flag in gen.SUBMOVE_CALLERS.values() if flag}

        def bodies(**allowed):
            """Every move bans every caller except those listed for it."""
            names = [names[0] for names in effects.values()] + ["MOVE_MIMIC"]
            return {name: "\n".join(f"        .{flag} = TRUE," for flag in banned - set(allowed.get(name, ()))) for name in names}

        find = lambda table: gen.slot_rewriting_callers(table, effects, ["MOVE_MIMIC"])
        self.assertEqual([], find(bodies()))
        self.assertEqual(["MOVE_MIRROR_MOVE"], find(bodies(MOVE_MIMIC=["mirrorMoveBanned"])))
        # Metronome -> Mirror Move -> Mimic: nothing calls Mimic for Metronome directly.
        self.assertEqual(["MOVE_METRONOME", "MOVE_MIRROR_MOVE"],
                         find(bodies(MOVE_MIMIC=["mirrorMoveBanned"], MOVE_MIRROR_MOVE=["metronomeBanned"])))

    def test_move_flags_resolve_or_fail(self):
        flag = lambda value: gen.move_flag(f"        .copycatBanned = {value},", "copycatBanned")
        self.assertTrue(flag("TRUE"))
        self.assertTrue(flag("B_UPDATED_MOVE_FLAGS >= GEN_5"))
        self.assertTrue(flag("(B_UPDATED_MOVE_FLAGS >= GEN_7 || B_UPDATED_MOVE_FLAGS < GEN_3)"))
        self.assertFalse(flag("B_UPDATED_MOVE_FLAGS < GEN_3"))
        self.assertFalse(gen.move_flag("", "copycatBanned"))
        for unknown in ("B_OTHER >= GEN_5", "B_UPDATED_MOVE_FLAGS >= GEN_5 && FOO"):
            with self.assertRaises(ValueError):
                flag(unknown)


if __name__ == "__main__":
    unittest.main()
