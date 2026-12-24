"""Operands for the optional unbound-cfru.js fields. Numeric inputs only, never expected damage."""
import random

import matrix

DOUBLES = ("is_spread", "target_count", "defender_side_count", "helping_hand", "friend_guard",
           "battery", "power_spot", "steely_spirit")
OPTIONAL = (
    "move_flags", "attacker_item_param", "defender_item_param", "attacker_pinch_active",
    "defender_full_hp", "defender_can_evolve", "move_kind", "terrain", "attacker_grounded",
    "defender_grounded", *DOUBLES, "hits_min", "hits_max", "parental_bond_active", "fixed_damage",
    "attacker_hp", "attacker_max_hp", "defender_hp", "defender_max_hp", "attacker_weight",
    "defender_weight", "attacker_speed", "attacker_speed_stage", "attacker_tailwind",
    "defender_speed", "defender_speed_stage", "defender_tailwind", "attacker_defense",
    "attacker_defense_stage", "defender_attack", "defender_attack_stage",
    "attacker_positive_stages", "defender_status", "attacker_itemless", "defender_item_removable",
    "attacker_metronome_percent", "attacker_species_item_active", "defender_species_item_active",
    "flash_fire_active", "slow_start_active", "stakeout_active", "defender_already_moved",
)
# The two build switches choose a binary instead of being passed to it.
SWITCHES = ("old_ate_boost", "old_gem_boost")
FIELDS = ("doubles", *matrix.FIELDS, *OPTIONAL)

ATTACKER_ABILITIES = (
    0, 18, 33, 34, 37, 55, 62, 65, 66, 67, 68, 72, 73, 79, 82, 83, 85, 88, 91, 92, 93, 95, 96, 99,
    102, 124, 125, 127, 128, 129, 135, 136, 137, 138, 141, 144, 145, 146, 147, 151, 152, 162, 171,
    174, 177, 192, 215, 230, 236, 237, 246)
# Absorption abilities act outside damage_calc.c; test_unbound_cfru.js covers them by hand.
DEFENDER_ABILITIES = (0, 25, 26, 33, 34, 47, 63, 81, 97, 98, 101, 124, 141, 148, 161, 166, 169, 171,
                      177, 186, 208, 246, 248, 249)
ATTACKER_ITEMS = (0, 29, 34, 35, 45, 65, 72, 74, 92, 94, 111, 112, 119, 129)
DEFENDER_ITEMS = (0, 36, 70, 71, 95)
STATUSES = (0, 8, 16, 32, 64, 128)
# move_kind -> (category, move type, power, contact), as in the moves each kind stands for.
KINDS = {
    1: (1, 0, 1), 2: (0, 1, 1), 3: (0, 0, 1), 4: (1, 14, 80), 5: (0, 1, 80), 6: (0, 17, 95),
    7: (1, 14, 100), 8: (0, 0, 70), 9: (0, 17, 65), 10: (0, 2, 55), 11: (1, 10, 150),
    12: (0, 0, 1), 13: (0, 0, 70), 14: (1, 11, 65), 15: (1, 3, 65), 16: (1, 7, 65),
    17: (0, 1, 1), 18: (0, 8, 1), 19: (0, 8, 1), 20: (1, 13, 1), 21: (1, 14, 20), 22: (1, 0, 50),
    23: (1, 15, 70), 24: (0, 1, 100), 25: (0, 1, 75), 26: (1, 12, 120), 27: (0, 4, 100),
}
SPEED = ("attacker_speed", "defender_speed")
PER_KIND = 14
MIXED = 400


def scenario(rng, kind=None):
    """One valid random request: base stats, one move kind, and everything it obliges."""
    pick = rng.choice
    case = {field: rng.randint(60, 260) for field in ("attack", "sp_attack", "defense", "sp_defense")}
    case |= {field: pick((6, 6, 6, rng.randint(0, 12))) for field in
             ("attack_stage", "sp_attack_stage", "defense_stage", "sp_defense_stage")}
    case |= {field: pick(matrix.TYPES) for field in ("defender_type_1", "defender_type_2")}
    case |= {"level": rng.randint(5, 100), "critical": pick((0, 0, 1)), "screens": pick((0, 0, 1, 2, 3)),
             "weather": pick((0, 0, 1, 8, 32, 128)), "attacker_status": pick((0, 0, *STATUSES)),
             "defender_status": pick((0, 0, 3, *STATUSES)), "move_flags": rng.randint(0, 127)}
    if kind is None:
        kind = 0
        case |= {"category": rng.randint(0, 1), "move_type": pick(matrix.TYPES),
                 "power": pick((rng.randint(20, 150), rng.randint(20, 60), 160, 180, 200, 250))}
    else:
        case |= dict(zip(("category", "move_type", "power"), KINDS[kind])) | {"move_kind": kind}
    case |= {"attacker_type_1": pick((case["move_type"], pick(matrix.TYPES))),
             "attacker_type_2": pick(matrix.TYPES)}

    attacker = case["attacker_ability"] = pick(ATTACKER_ABILITIES)
    defender = pick(DEFENDER_ABILITIES)
    if defender == 98 and (case["move_type"] == 11 or (kind == 22 and case["weather"] == 1)):
        defender = 97  # Dry Skin absorbs Water outside damage_calc.c.
    case["defender_ability"] = defender
    item = case["attacker_hold_effect"] = pick(ATTACKER_ITEMS)
    held = case["defender_hold_effect"] = pick(DEFENDER_ITEMS)
    if item == 29:
        case["attacker_item_param"] = rng.randint(0, 1)
    elif item in (72, 94, 129):
        case["attacker_item_param"] = pick((case["move_type"], case["move_type"], pick(matrix.TYPES)))
    elif item in (34, 35, 45, 65):
        case["attacker_species_item_active"] = pick((0, 1, 1))
    elif item == 111:
        case["attacker_metronome_percent"] = 20 * rng.randint(0, 5)
    if held == 95:
        case["defender_item_param"] = pick((case["move_type"], case["move_type"], pick(matrix.TYPES)))
    elif held == 71:
        case["defender_can_evolve"] = rng.randint(0, 1)
    elif held == 36:
        # Two Clamperl would share one weight, which the host looks up by species.
        case["defender_species_item_active"] = 0 if item == 35 else rng.randint(0, 1)

    for side in ("attacker", "defender"):
        if side == "defender" or kind in (11, 12) or attacker == 144:
            case[f"{side}_max_hp"] = rng.randint(100, 400)
            case[f"{side}_hp"] = pick((case[f"{side}_max_hp"], rng.randint(1, case[f"{side}_max_hp"])))
    if attacker in (65, 66, 67, 68):
        case["attacker_pinch_active"] = int(case["attacker_hp"] <= case["attacker_max_hp"] // 3) \
            if "attacker_hp" in case else rng.randint(0, 1)
    if defender in (81, 169):
        case["defender_full_hp"] = int(case["defender_hp"] == case["defender_max_hp"])
    for ability, field in ((18, "flash_fire_active"), (125, "defender_already_moved"),
                           (145, "slow_start_active"), (230, "stakeout_active")):
        if attacker == ability:
            case[field] = rng.randint(0, 1)
    if attacker in (135, 136, 137, 138, 237):
        case["old_ate_boost"] = rng.randint(0, 1)
    if item == 94:
        case["old_gem_boost"] = case.get("old_ate_boost", rng.randint(0, 1))

    if kind == 1:
        case["fixed_damage"] = pick((20, 40))
    elif kind == 5:
        case |= {"attacker_defense": rng.randint(60, 260), "attacker_defense_stage": rng.randint(0, 12)}
    elif kind == 6:
        case |= {"defender_attack": rng.randint(60, 260), "defender_attack_stage": rng.randint(0, 12)}
    elif kind == 9:
        case["defender_item_removable"] = rng.randint(0, 1)
    elif kind == 10:
        case["attacker_itemless"] = int(item == 0 or
                                        (item == 94 and case["attacker_item_param"] == final_type(case)))
    elif kind in (17, 18):
        case["defender_weight"] = pick((rng.randint(1, 600), rng.randint(600, 4600)))
        if kind == 18:
            case["attacker_weight"] = rng.randint(300, 9999)
    elif kind in (19, 20):
        case |= {field: rng.randint(20, 300) for field in SPEED}
        case |= {f"{field}_stage": pick((6, rng.randint(0, 12))) for field in SPEED}
        case |= {f"{side}_tailwind": pick((0, 0, 1)) for side in ("attacker", "defender")}
    elif kind == 21:
        # The host counts real stages; it adds these to stats the damage step never reads.
        case |= {"attack_stage": 6, "sp_attack_stage": 6, "attacker_positive_stages": rng.randint(0, 24)}

    doubles = rng.random() < 0.4
    spread = False
    if doubles:
        side, spread = rng.randint(1, 2), rng.random() < 0.5
        case |= {"is_spread": int(spread), "defender_side_count": side,
                 "target_count": side + rng.randint(0, 1) if spread else 1,
                 "helping_hand": rng.randint(0, 1), "friend_guard": rng.randint(0, 1) if side == 2 else 0,
                 "battery": 0, "power_spot": 0, "steely_spirit": 0}
        partner = pick((None, "battery", "power_spot", "steely_spirit"))
        if partner:
            case[partner] = 1
    if rng.random() < 0.4 or defender == 186:
        case |= {"terrain": rng.randint(1, 4), "attacker_grounded": rng.randint(0, 1),
                 "defender_grounded": rng.randint(0, 1)}
        if case["move_type"] == 4:
            case.setdefault("move_kind", 0)
    if attacker == 151:
        blocked = kind in (1, 2, 3, 9, 14) or (spread and case["target_count"] >= 2)
        case["parental_bond_active"] = 0 if blocked else rng.randint(0, 1)
    elif kind == 0 and rng.random() < 0.3:
        case["hits_min"] = case["hits_max"] = 5 if attacker == 79 else rng.randint(2, 5)
    return {"game_type": "Doubles" if doubles else "Singles", "input": case}


def final_type(case):
    """Type after a type-changing ability, needed to know whether a Gem is consumed."""
    ability = case["attacker_ability"]
    if ability == 138:
        return 0
    return {135: 15, 136: 23, 137: 2, 237: 13}.get(ability, 0) if case["move_type"] == 0 else case["move_type"]


def directed():
    """Attack-canceller transitions that random cases rarely reach. They follow the random cases, so
    those keep their IDs."""
    base = {"level": 50, "power": 80, "category": 0, "move_type": 0, "attack": 123, "sp_attack": 137,
            "defense": 101, "sp_defense": 119, "attack_stage": 6, "sp_attack_stage": 6,
            "defense_stage": 6, "sp_defense_stage": 6, "attacker_type_1": 2, "attacker_type_2": 2,
            "defender_type_1": 0, "defender_type_2": 0, "attacker_status": 0, "weather": 0, "screens": 0,
            "critical": 0, "attacker_ability": 0, "defender_ability": 0, "attacker_hold_effect": 0,
            "defender_hold_effect": 0, "move_flags": 0}
    guarded = dict.fromkeys(DOUBLES, 0) | {"target_count": 1, "defender_side_count": 2, "friend_guard": 1}
    result = [{"game_type": "Doubles", "input": base | guarded | change} for change in (
        {}, {"attacker_ability": 152}, {"attacker_ability": 152, "defender_ability": 148},
        {"category": 1}, {"category": 1, "move_type": 14, "move_kind": 7})]
    # Frostbite with and without move flag 256 (the move thaws its user): Scald, Flame Wheel with
    # Guts, and Facade.
    for change in ({"category": 1, "move_type": 11, "power": 80},
                   {"move_type": 10, "power": 60, "attacker_ability": 62},
                   {"power": 70, "move_kind": 13}):
        result += [{"game_type": "Singles", "input": base | change | {"attacker_status": 32, "move_flags": flags}}
                   for flags in (0, 256)]
    return result


def cases():
    rng = random.Random(20261224)
    result = [scenario(rng, kind) for kind in KINDS for _ in range(PER_KIND)]
    result += [scenario(rng) for _ in range(MIXED)]
    result += directed()
    return [{"id": index, **case} for index, case in enumerate(result)]
