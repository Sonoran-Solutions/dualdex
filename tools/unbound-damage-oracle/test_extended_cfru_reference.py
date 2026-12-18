"""Independent Python CFRU integer-truncation reference checks for extended mechanics."""
import json
from pathlib import Path
import subprocess
import unittest


ROOT = Path(__file__).resolve().parent
CFRU_JS = ROOT.parent / "calc-bundler" / "unbound-cfru.js"

BASE = {
    "level": 50, "power": 80, "move_type": 0, "category": 0,
    "attack": 123, "sp_attack": 137, "defense": 101, "sp_defense": 119,
    "attacker_type_1": 0, "attacker_type_2": 0, "defender_type_1": 0, "defender_type_2": 0,
    "attack_stage": 6, "sp_attack_stage": 6, "defense_stage": 6, "sp_defense_stage": 6,
    "attacker_status": 0, "weather": 0, "screens": 0, "critical": 0,
    "attacker_ability": 0, "defender_ability": 0,
    "attacker_hold_effect": 0, "defender_hold_effect": 0,
}


def run_js(cases):
    script = (
        f"const {{ calculateUnboundDamage }} = require({json.dumps(str(CFRU_JS))});\n"
        "const cases = JSON.parse(require('fs').readFileSync(0, 'utf8'));\n"
        "console.log(JSON.stringify(cases.map(c => calculateUnboundDamage(c))));\n"
    )
    proc = subprocess.run(
        ["node", "-e", script],
        input=json.dumps(cases),
        text=True,
        capture_output=True,
        check=True,
        timeout=15,
    )
    return json.loads(proc.stdout)


def roll_vector(damage):
    return [max(1, damage * r // 100) for r in range(85, 101)] if damage else [0] * 16


class ExtendedCfruReferenceTest(unittest.TestCase):
    def test_extended_abilities_items_and_sandstorm_order_of_operations(self):
        scenarios = [
            # Choice Band (29, 0) + Gorilla Tactics (215): Atk 123 -> 184 (GT) -> 276 (CB).
            # floor(22*80*276/101)=4809 -> /50+2=98 -> STAB 147.
            (BASE | {"attacker_ability": 215, "attacker_hold_effect": 29, "attacker_item_param": 0}, roll_vector(147)),
            # Choice Specs (29, 1) + Solar Power (96) + Sun (32) + Fire (10) STAB vs Normal:
            # SpA 137 -> 205 (SP) -> 307 (Specs); floor(22*80*307/119)=4540 -> /50+2=92;
            # Sun 1.5x -> 138; STAB 1.5x -> 207.
            (BASE | {
                "category": 1, "move_type": 10, "attacker_type_1": 10, "attacker_type_2": 10,
                "weather": 32, "attacker_ability": 96, "attacker_hold_effect": 29, "attacker_item_param": 1,
            }, roll_vector(207)),
            # Eviolite (71) + Sandstorm (8) on Rock (5) defender: SpD 119 -> 178 (Eviolite) -> 267 (Sand).
            # Special Water (11) BP 80 vs Rock (5) 2x, no STAB: floor(22*80*137/267)=903 -> /50+2=20 -> 2x=40.
            (BASE | {
                "category": 1, "move_type": 11, "weather": 8, "defender_type_1": 5, "defender_type_2": 5,
                "defender_hold_effect": 71, "defender_can_evolve": 1,
            }, roll_vector(40)),
            # Iron Fist (93) + Charcoal (129, 10) + Fire Punch (BP 75, contact+punch) vs Fluffy (161):
            # BP 75 -> 90 (IF) -> 108 (Charcoal); floor(22*108*123/101)=2893 -> /50+2=59;
            # CFRU damage_calc.c:3159-3167 Fluffy: Fire *2 -> 118, then contact /2 -> 59 (no STAB).
            (BASE | {
                "power": 75, "move_type": 10, "attacker_ability": 93, "defender_ability": 161,
                "attacker_hold_effect": 129, "attacker_item_param": 10, "move_flags": 2 | 4,
            }, roll_vector(59)),
            # Flame Plate (72, 10) gives the same x1.2 Fire BP boost as Charcoal (129, 10).
            (BASE | {
                "power": 75, "move_type": 10, "attacker_ability": 93, "defender_ability": 161,
                "attacker_hold_effect": 72, "attacker_item_param": 10, "move_flags": 2 | 4,
            }, roll_vector(59)),
            # Neuroforce (236) + Expert Belt (92) vs Filter (101) on 2x Fighting (1) vs Normal (0):
            # BP 80 -> 100 (NF); floor(22*100*123/101)=2679 -> /50+2=55;
            # Expert Belt 1.2x -> 66; Filter 0.75x -> 49; 2x -> 98.
            (BASE | {
                "move_type": 1, "attacker_ability": 236, "defender_ability": 101,
                "attacker_hold_effect": 92,
            }, roll_vector(98)),
            # Transistor (72) Electric (13) STAB vs Water (11) 2x + Multiscale (81) full HP:
            # BP 90 -> 135; Special: floor(22*135*137/119)=3419 -> /50+2=70;
            # Multiscale /2 -> 35; STAB 52; 2x -> 104.
            (BASE | {
                "power": 90, "category": 1, "move_type": 13,
                "attacker_type_1": 13, "attacker_type_2": 13,
                "defender_type_1": 11, "defender_type_2": 11,
                "attacker_ability": 72, "defender_ability": 81, "defender_full_hp": 1,
            }, roll_vector(104)),
            # Flare Boost (147) burned Special Normal STAB BP 80 -> 120:
            # floor(22*120*137/119)=3039 -> /50+2=62 -> STAB 93 (burn does not halve special).
            (BASE | {
                "category": 1, "attacker_status": 16, "attacker_ability": 147,
            }, roll_vector(93)),
            # Steelworker (174) Steel (8) BP 80 -> 120 vs Fairy (23) 2x, no STAB:
            # floor(22*120*123/101)=3215 -> /50+2=66 -> 2x = 132.
            (BASE | {
                "move_type": 8, "defender_type_1": 23, "defender_type_2": 23, "attacker_ability": 174,
            }, roll_vector(132)),
            # Dragon's Maw (73) Dragon (16) vs Fairy (23) -> still immune [0]*16.
            (BASE | {
                "move_type": 16, "defender_type_1": 23, "defender_type_2": 23, "attacker_ability": 73,
            }, [0] * 16),
        ]
        actuals = run_js([s[0] for s in scenarios])
        for idx, ((_, expected), actual) in enumerate(zip(scenarios, actuals)):
            with self.subTest(scenario=idx):
                self.assertEqual(actual, expected)


if __name__ == "__main__":
    unittest.main()
