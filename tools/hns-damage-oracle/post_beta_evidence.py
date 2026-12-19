#!/usr/bin/env python3
"""Post-beta H&S 2.0.5 differential damage oracle & JS parity check.

Independent Python reference implementation of the pinned `pokehns-expansion`
(`1f42b74dff0e9fe942419845d040663dd829a973`) formulas for all 23 newly admitted
post-beta moves (Wave 1 +14, Wave 2 +9 -> 445 total) and newly modelled ability paths:

  - Wave 1 (+14 moves):
    - Fixed / level / percent damage: Sonic Boom (49), Seismic Toss (69),
      Dragon Rage (82), Night Shade (101), Super Fang (162)
    - Attacker-HP-ratio scaled: Flail (175), Reversal (179),
      Eruption (284), Water Spout (323)
    - Situational / conditional: Pursuit (228), Assurance (372),
      Last Resort (387), Sucker Punch (389)
    - Rapid-Spin family expansion: Mortal Spin (794)
    - Post-beta engine abilities: Scrappy (113), Mind's Eye (300),
      Infiltrator (151), Unaware (109)
  - Wave 2 (+9 moves):
    - Weight-scaled: Low Kick (67), Grass Knot (447), Heavy Slam (484), Heat Crash (535)
      with pinned species weights + Heavy Metal (x2), Light Metal (/2), Float Stone (/2)
    - Defense-swap Special: Psyshock (473), Psystrike (540), Secret Sword (548)
    - Cross-stat Attack: Foul Play (492), Body Press (704)

Leaves the immutable pre-beta `corpus.json` untouched and stores post-beta
vectors in `post-beta-evidence.json`.
"""
from __future__ import annotations

import argparse
import json
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
EVIDENCE_PATH = Path(__file__).with_name("post-beta-evidence.json")
BUNDLE_PATH = ROOT / "app/src/main/assets/calc_bundle.js"
RUNNER_PATH = ROOT / "tools/calc-bundler/run_production_request.js"
WEIGHTS_PATH = ROOT / "tools/calc-bundler/hns_species_weights.json"
PINNED_COMMIT = "1f42b74dff0e9fe942419845d040663dd829a973"

_WEIGHTS_DOC = json.loads(WEIGHTS_PATH.read_text())
assert _WEIGHTS_DOC["pinnedCommit"] == PINNED_COMMIT, "Species weights commit mismatch"
SPECIES_WEIGHTS: dict[int, int] = {int(k): int(v) for k, v in _WEIGHTS_DOC["weights"].items()}

Q12_ONE = 4096

STAGE_RATIOS = [
    (10, 40), (10, 35), (10, 30), (10, 25), (10, 20), (10, 15),
    (10, 10),
    (15, 10), (20, 10), (25, 10), (30, 10), (35, 10), (40, 10),
]


def half_down(mod: int, val: int) -> int:
    return (mod * val + 2047) // Q12_ONE


def half_up(mod: int, val: int) -> int:
    return (mod * val + 2048) // Q12_ONE


def flail_bp(hp: int, max_hp: int) -> int:
    frac = (48 * hp) // max_hp
    if frac <= 1:
        return 200
    if frac <= 4:
        return 150
    if frac <= 9:
        return 100
    if frac <= 16:
        return 80
    if frac <= 32:
        return 40
    return 20


def user_hp_bp(source_power: int, hp: int, max_hp: int) -> int:
    return max(1, (hp * source_power) // max_hp)


def battler_weight(
    species_id: int,
    *,
    heavy_metal: bool = False,
    light_metal: bool = False,
    float_stone: bool = False,
) -> int:
    """Pinned src/battle_util.c:6053-6086 GetBattlerWeight (no Autotomize)."""
    weight = SPECIES_WEIGHTS[species_id]
    if heavy_metal:
        weight *= 2
    elif light_metal:
        weight //= 2
    if float_stone:
        weight //= 2
    return max(1, weight)


def low_kick_bp(target_weight: int) -> int:
    """Pinned src/battle_util.c:6162-6170 sWeightToDamageTable."""
    if target_weight < 100:
        return 20
    if target_weight < 250:
        return 40
    if target_weight < 500:
        return 60
    if target_weight < 1000:
        return 80
    if target_weight < 2000:
        return 100
    return 120


HEAT_CRASH_TABLE = (40, 40, 60, 80, 100, 120)


def heat_crash_bp(attacker_weight: int, defender_weight: int) -> int:
    """Pinned src/battle_util.c:6173 sHeatCrashPowerTable."""
    ratio = attacker_weight // defender_weight
    return HEAT_CRASH_TABLE[min(ratio, len(HEAT_CRASH_TABLE) - 1)]


def ref_ordinary_rolls(
    *,
    level: int,
    bp: int,
    atk: int,
    dfn: int,
    atk_stage: int = 0,
    def_stage: int = 0,
    stab: bool = False,
    effectiveness: float = 1.0,
    crit: bool = False,
    burned: bool = False,
    bp_mods_half_up: tuple[int, ...] = (),
    def_mods_half_up: tuple[int, ...] = (),
    other_mods_half_down: tuple[int, ...] = (),
) -> list[int]:
    """Independent UQ4.12 reference for H&S 2.0.5 single-hit damage."""
    if effectiveness == 0.0:
        return [0] * 16
    if crit:
        atk_stage = max(0, atk_stage)
        def_stage = min(0, def_stage)
    ar_n, ar_d = STAGE_RATIOS[atk_stage + 6]
    dr_n, dr_d = STAGE_RATIOS[def_stage + 6]
    eff_atk = max(1, (atk * ar_n) // ar_d)
    eff_def = max(1, (dfn * dr_n) // dr_d)
    if def_mods_half_up:
        def_acc = Q12_ONE
        for m in def_mods_half_up:
            def_acc = half_up(m, def_acc)
        eff_def = max(1, half_down(def_acc, eff_def))

    bp_acc = Q12_ONE
    for m in bp_mods_half_up:
        bp_acc = half_up(m, bp_acc)
    final_bp = half_down(bp_acc, bp)

    dmg = (final_bp * eff_atk * ((2 * level) // 5 + 2)) // eff_def // 50 + 2
    if crit:
        dmg = half_down(8192, dmg)

    other_acc = Q12_ONE
    for m in other_mods_half_down:
        other_acc = half_down(m, other_acc)

    rolls = []
    for r in range(85, 101):
        x = (dmg * r) // 100
        if stab:
            x = half_down(6144, x)
        if effectiveness != 1.0:
            x = half_down(int(round(effectiveness * Q12_ONE)), x)
        if burned:
            x = half_down(2048, x)
        x = half_down(other_acc, x)
        if x == 0:
            x = 1
        rolls.append(x)
    return rolls


def make_req(
    *,
    move_id: int,
    move_name: str,
    move_effect: str | None,
    move_family: str | None,
    move_type: str,
    move_category: str,
    move_power: int,
    makes_contact: bool,
    sheer_force: bool | None = False,
    unknown_sheer_force: bool = False,
    move_flags: list[str] | None = None,
    move_ability_flags: list[str] | None = None,
    is_ordinary: bool = False,
    fixed_single_hit: bool = True,
    effective_priority: int = 0,
    weather: str | None = None,
    weather_word: int = 0,
    atk_species: str = "Machamp",
    atk_species_id: int | None = None,
    atk_types: list[str] | None = None,
    atk_level: int = 50,
    atk_ability: str = "Insomnia",
    atk_ability_id: int = 15,
    atk_hp: int = 200,
    atk_max_hp: int = 200,
    atk_raw: int = 120,
    atk_def_raw: int = 100,
    atk_status1: int = 0,
    atk_stages: list[int] | None = None,
    atk_item: str | None = None,
    atk_hold_effect: str | None = None,
    def_species: str = "Blastoise",
    def_species_id: int | None = None,
    def_types: list[str] | None = None,
    def_ability: str = "Insomnia",
    def_ability_id: int = 15,
    def_hp: int = 200,
    def_max_hp: int = 200,
    def_atk_raw: int = 100,
    def_raw: int = 100,
    def_spdef_raw: int | None = None,
    def_stages: list[int] | None = None,
    def_item: str | None = None,
    def_hold_effect: str | None = None,
    def_ability_shield: bool = False,
    def_semi: int = 0,
    def_sub: bool = False,
    field_statuses: int = 0,
    reflect: bool = False,
    light_screen: bool = False,
    is_crit: bool = False,
    game_type: str = "Singles",
    extra_attacker: dict | None = None,
    extra_defender: dict | None = None,
    extra_move: dict | None = None,
) -> dict:
    atk_types = atk_types or ["Fighting"]
    def_types = def_types or ["Water"]
    atk_stages = atk_stages or [0, 0, 0, 0, 0, 0, 0, 0]
    def_stages = def_stages or [0, 0, 0, 0, 0, 0, 0, 0]
    atk_obj = {
        "species": atk_species,
        "level": atk_level,
        "ability": atk_ability,
        "hnsEffectiveAbilityId": atk_ability_id,
        "hp": atk_hp,
        "maxHP": atk_max_hp,
        "overrides": {"types": atk_types},
        "rawStats": {
            "attack": atk_raw, "defense": atk_def_raw, "speed": 100,
            "spAttack": atk_raw, "spDefense": 100,
        },
        "statStages": atk_stages,
        "status1": atk_status1,
        "hnsSubstitute": False,
        "hnsGastroAcid": False,
        "hnsNeutralizingGas": False,
        "hnsAutotomizeCount": 0,
        "hnsActiveGimmick": 0,
        "hnsSelectedGimmick": 0,
        "hnsHoldEffectState": "ACTIVE_EXACT" if atk_hold_effect else "SUPPRESSED_NONE",
        "hnsEffectiveHoldEffect": atk_hold_effect or "HOLD_EFFECT_NONE",
    }
    if atk_species_id is not None:
        atk_obj["hnsSpeciesId"] = atk_species_id
    if atk_item:
        atk_obj["item"] = atk_item
    if extra_attacker:
        atk_obj.update(extra_attacker)
    def_obj = {
        "species": def_species,
        "level": 50,
        "ability": def_ability,
        "hnsEffectiveAbilityId": def_ability_id,
        "hpAtHit": def_hp,
        "maxHpAtHit": def_max_hp,
        "overrides": {"types": def_types},
        "rawStats": {
            "attack": def_atk_raw, "defense": def_raw, "speed": 90,
            "spAttack": def_atk_raw, "spDefense": def_raw if def_spdef_raw is None else def_spdef_raw,
        },
        "statStages": def_stages,
        "status1": 0,
        "hnsSemiInvulnerableState": def_semi,
        "hnsMinimize": False,
        "hnsAutotomizeCount": 0,
        "hnsSubstitute": def_sub,
        "hnsGastroAcid": False,
        "hnsNeutralizingGas": False,
        "hnsAbilityShield": def_ability_shield,
        "hnsHoldEffectState": "ACTIVE_EXACT" if def_hold_effect else "SUPPRESSED_NONE",
        "hnsEffectiveHoldEffect": def_hold_effect or "HOLD_EFFECT_NONE",
    }
    if def_species_id is not None:
        def_obj["hnsSpeciesId"] = def_species_id
    if def_item:
        def_obj["item"] = def_item
    if extra_defender:
        def_obj.update(extra_defender)
    move_obj = {
        "name": move_name,
        "isCrit": is_crit,
        "hnsMoveId": move_id,
        "hnsIsOrdinary": is_ordinary,
        "hnsFixedSingleHit": fixed_single_hit,
        "hnsMakesContact": makes_contact,
        "hnsUnknownContact": False,
        "hnsUnknownPunching": False,
        "hnsUnknownSheerForce": unknown_sheer_force,
        "hnsMoveFlags": [] if move_flags is None else list(move_flags),
        "hnsMoveAbilityFlags": [] if move_ability_flags is None else list(move_ability_flags),
        "effectivePriority": effective_priority,
        "overrides": {
            "basePower": move_power,
            "type": move_type,
            "category": move_category,
        },
    }
    if move_effect is not None:
        move_obj["hnsMoveEffect"] = move_effect
    if sheer_force is not None:
        move_obj["hnsSheerForceAffected"] = sheer_force
    if move_family is not None:
        move_obj["hnsMoveFamily"] = move_family
    if extra_move:
        move_obj.update(extra_move)
    return {
        "gen": 3,
        "typeSystem": "hns_2_0_5",
        "attacker": atk_obj,
        "defender": def_obj,
        "move": move_obj,
        "field": {
            "gameType": game_type,
            "hnsFieldStatuses": field_statuses,
            "hnsWeatherWord": weather_word,
            **({"weather": weather} if weather else {}),
            "defenderSide": {
                "isReflect": reflect,
                "isLightScreen": light_screen,
            },
        },
    }


def build_scenarios() -> dict:
    positive = [
        # --- 1. Fixed & level-based damage ---
        {
            "id": "fixed-seismic-toss-lv50",
            "family": "FIXED_SINGLE_HIT_FIXED_DAMAGE",
            "request": make_req(
                move_id=69, move_name="Seismic Toss", move_effect="EFFECT_LEVEL_DAMAGE",
                move_family="FIXED_SINGLE_HIT_FIXED_DAMAGE",
                move_type="Fighting", move_category="Physical", move_power=1, makes_contact=True,
                atk_level=50, def_types=["Water"],
            ),
            "expectedRolls": [50] * 16,
            "expectedScope": "Fixed level-based damage (equals attacker level).",
        },
        {
            "id": "fixed-seismic-toss-lv73-super-effective-still-fixed",
            "family": "FIXED_SINGLE_HIT_FIXED_DAMAGE",
            "request": make_req(
                move_id=69, move_name="Seismic Toss", move_effect="EFFECT_LEVEL_DAMAGE",
                move_family="FIXED_SINGLE_HIT_FIXED_DAMAGE",
                move_type="Fighting", move_category="Physical", move_power=1, makes_contact=True,
                atk_level=73, def_types=["Normal"], is_crit=True,
            ),
            "expectedRolls": [73] * 16,
        },
        {
            "id": "fixed-seismic-toss-ghost-immune",
            "family": "FIXED_SINGLE_HIT_FIXED_DAMAGE",
            "request": make_req(
                move_id=69, move_name="Seismic Toss", move_effect="EFFECT_LEVEL_DAMAGE",
                move_family="FIXED_SINGLE_HIT_FIXED_DAMAGE",
                move_type="Fighting", move_category="Physical", move_power=1, makes_contact=True,
                atk_level=50, def_species="Gengar", def_types=["Ghost", "Poison"],
            ),
            "expectedRolls": [0] * 16,
            "expectedImmunityKind": "type",
        },
        {
            "id": "fixed-seismic-toss-scrappy-hits-ghost",
            "family": "FIXED_SINGLE_HIT_FIXED_DAMAGE",
            "request": make_req(
                move_id=69, move_name="Seismic Toss", move_effect="EFFECT_LEVEL_DAMAGE",
                move_family="FIXED_SINGLE_HIT_FIXED_DAMAGE",
                move_type="Fighting", move_category="Physical", move_power=1, makes_contact=True,
                atk_level=50, atk_ability="Scrappy", atk_ability_id=113,
                def_species="Gengar", def_types=["Ghost", "Poison"],
            ),
            "expectedRolls": [50] * 16,
        },
        {
            "id": "fixed-night-shade-lv64",
            "family": "FIXED_SINGLE_HIT_FIXED_DAMAGE",
            "request": make_req(
                move_id=101, move_name="Night Shade", move_effect="EFFECT_LEVEL_DAMAGE",
                move_family="FIXED_SINGLE_HIT_FIXED_DAMAGE",
                move_type="Ghost", move_category="Special", move_power=1, makes_contact=False,
                atk_level=64, def_types=["Water"],
            ),
            "expectedRolls": [64] * 16,
        },
        {
            "id": "fixed-night-shade-normal-immune",
            "family": "FIXED_SINGLE_HIT_FIXED_DAMAGE",
            "request": make_req(
                move_id=101, move_name="Night Shade", move_effect="EFFECT_LEVEL_DAMAGE",
                move_family="FIXED_SINGLE_HIT_FIXED_DAMAGE",
                move_type="Ghost", move_category="Special", move_power=1, makes_contact=False,
                atk_level=64, def_species="Snorlax", def_types=["Normal"],
            ),
            "expectedRolls": [0] * 16,
            "expectedImmunityKind": "type",
        },
        {
            "id": "fixed-night-shade-ring-target-hits-normal",
            "family": "FIXED_SINGLE_HIT_FIXED_DAMAGE",
            "request": make_req(
                move_id=101, move_name="Night Shade", move_effect="EFFECT_LEVEL_DAMAGE",
                move_family="FIXED_SINGLE_HIT_FIXED_DAMAGE",
                move_type="Ghost", move_category="Special", move_power=1, makes_contact=False,
                atk_level=64, def_species="Snorlax", def_types=["Normal"],
                def_item="Ring Target", def_hold_effect="HOLD_EFFECT_RING_TARGET",
            ),
            "expectedRolls": [64] * 16,
        },
        {
            "id": "fixed-dragon-rage-40",
            "family": "FIXED_SINGLE_HIT_FIXED_DAMAGE",
            "request": make_req(
                move_id=82, move_name="Dragon Rage", move_effect="EFFECT_FIXED_HP_DAMAGE",
                move_family="FIXED_SINGLE_HIT_FIXED_DAMAGE",
                move_type="Dragon", move_category="Special", move_power=1, makes_contact=False,
                def_types=["Water"],
            ),
            "expectedRolls": [40] * 16,
        },
        {
            "id": "fixed-dragon-rage-fairy-immune",
            "family": "FIXED_SINGLE_HIT_FIXED_DAMAGE",
            "request": make_req(
                move_id=82, move_name="Dragon Rage", move_effect="EFFECT_FIXED_HP_DAMAGE",
                move_family="FIXED_SINGLE_HIT_FIXED_DAMAGE",
                move_type="Dragon", move_category="Special", move_power=1, makes_contact=False,
                def_species="Clefable", def_types=["Fairy"],
            ),
            "expectedRolls": [0] * 16,
            "expectedImmunityKind": "type",
        },
        {
            "id": "fixed-dragon-rage-wonder-guard-blocked",
            "family": "FIXED_SINGLE_HIT_FIXED_DAMAGE",
            "request": make_req(
                move_id=82, move_name="Dragon Rage", move_effect="EFFECT_FIXED_HP_DAMAGE",
                move_family="FIXED_SINGLE_HIT_FIXED_DAMAGE",
                move_type="Dragon", move_category="Special", move_power=1, makes_contact=False,
                def_species="Shedinja", def_types=["Bug", "Ghost"],
                def_ability="Wonder Guard", def_ability_id=25,
            ),
            "expectedRolls": [0] * 16,
            "expectedImmunityKind": "ability",
        },
        {
            "id": "fixed-sonic-boom-20",
            "family": "FIXED_SINGLE_HIT_FIXED_DAMAGE",
            "request": make_req(
                move_id=49, move_name="Sonic Boom", move_effect="EFFECT_FIXED_HP_DAMAGE",
                move_family="FIXED_SINGLE_HIT_FIXED_DAMAGE",
                move_type="Normal", move_category="Special", move_power=1, makes_contact=False,
                def_types=["Water"],
            ),
            "expectedRolls": [20] * 16,
        },
        {
            "id": "fixed-sonic-boom-ghost-immune",
            "family": "FIXED_SINGLE_HIT_FIXED_DAMAGE",
            "request": make_req(
                move_id=49, move_name="Sonic Boom", move_effect="EFFECT_FIXED_HP_DAMAGE",
                move_family="FIXED_SINGLE_HIT_FIXED_DAMAGE",
                move_type="Normal", move_category="Special", move_power=1, makes_contact=False,
                def_species="Gengar", def_types=["Ghost", "Poison"],
            ),
            "expectedRolls": [0] * 16,
            "expectedImmunityKind": "type",
        },
        {
            "id": "fixed-super-fang-half-odd-hp",
            "family": "FIXED_SINGLE_HIT_FIXED_DAMAGE",
            "request": make_req(
                move_id=162, move_name="Super Fang", move_effect="EFFECT_FIXED_PERCENT_DAMAGE",
                move_family="FIXED_SINGLE_HIT_FIXED_DAMAGE",
                move_type="Normal", move_category="Physical", move_power=1, makes_contact=True,
                def_hp=151, def_max_hp=200, def_types=["Water"],
            ),
            "expectedRolls": [75] * 16,
        },
        {
            "id": "fixed-super-fang-min-1-at-1hp",
            "family": "FIXED_SINGLE_HIT_FIXED_DAMAGE",
            "request": make_req(
                move_id=162, move_name="Super Fang", move_effect="EFFECT_FIXED_PERCENT_DAMAGE",
                move_family="FIXED_SINGLE_HIT_FIXED_DAMAGE",
                move_type="Normal", move_category="Physical", move_power=1, makes_contact=True,
                def_hp=1, def_max_hp=200, def_types=["Water"],
            ),
            "expectedRolls": [1] * 16,
        },
        {
            "id": "fixed-super-fang-ghost-immune",
            "family": "FIXED_SINGLE_HIT_FIXED_DAMAGE",
            "request": make_req(
                move_id=162, move_name="Super Fang", move_effect="EFFECT_FIXED_PERCENT_DAMAGE",
                move_family="FIXED_SINGLE_HIT_FIXED_DAMAGE",
                move_type="Normal", move_category="Physical", move_power=1, makes_contact=True,
                def_hp=120, def_max_hp=120, def_species="Gengar", def_types=["Ghost", "Poison"],
            ),
            "expectedRolls": [0] * 16,
            "expectedImmunityKind": "type",
        },
        # --- 2. HP-ratio scaled moves ---
        {
            "id": "hp-scaled-flail-full-hp-20bp",
            "family": "FIXED_SINGLE_HIT_HP_SCALED",
            "request": make_req(
                move_id=175, move_name="Flail", move_effect="EFFECT_FLAIL",
                move_family="FIXED_SINGLE_HIT_HP_SCALED",
                move_type="Normal", move_category="Physical", move_power=1, makes_contact=True,
                atk_hp=200, atk_max_hp=200, atk_raw=120, def_raw=100,
            ),
            "expectedRolls": ref_ordinary_rolls(level=50, bp=flail_bp(200, 200), atk=120, dfn=100),
        },
        {
            "id": "hp-scaled-flail-1hp-200bp",
            "family": "FIXED_SINGLE_HIT_HP_SCALED",
            "request": make_req(
                move_id=175, move_name="Flail", move_effect="EFFECT_FLAIL",
                move_family="FIXED_SINGLE_HIT_HP_SCALED",
                move_type="Normal", move_category="Physical", move_power=1, makes_contact=True,
                atk_hp=1, atk_max_hp=200, atk_raw=120, def_raw=100,
            ),
            "expectedRolls": ref_ordinary_rolls(level=50, bp=flail_bp(1, 200), atk=120, dfn=100),
        },
        {
            "id": "hp-scaled-flail-mid-hp-80bp-technician-inactive",
            "family": "FIXED_SINGLE_HIT_HP_SCALED",
            "request": make_req(
                move_id=175, move_name="Flail", move_effect="EFFECT_FLAIL",
                move_family="FIXED_SINGLE_HIT_HP_SCALED",
                move_type="Normal", move_category="Physical", move_power=1, makes_contact=True,
                atk_hp=60, atk_max_hp=200, atk_ability="Technician", atk_ability_id=101,
                atk_raw=120, def_raw=100,
            ),
            "expectedRolls": ref_ordinary_rolls(level=50, bp=flail_bp(60, 200), atk=120, dfn=100),
        },
        {
            "id": "hp-scaled-flail-40bp-technician-active",
            "family": "FIXED_SINGLE_HIT_HP_SCALED",
            "request": make_req(
                move_id=175, move_name="Flail", move_effect="EFFECT_FLAIL",
                move_family="FIXED_SINGLE_HIT_HP_SCALED",
                move_type="Normal", move_category="Physical", move_power=1, makes_contact=True,
                atk_hp=100, atk_max_hp=200, atk_ability="Technician", atk_ability_id=101,
                atk_raw=120, def_raw=100,
            ),
            "expectedRolls": ref_ordinary_rolls(
                level=50, bp=flail_bp(100, 200), atk=120, dfn=100, bp_mods_half_up=(6144,)
            ),
        },
        {
            "id": "hp-scaled-reversal-stab-150bp",
            "family": "FIXED_SINGLE_HIT_HP_SCALED",
            "request": make_req(
                move_id=179, move_name="Reversal", move_effect="EFFECT_FLAIL",
                move_family="FIXED_SINGLE_HIT_HP_SCALED",
                move_type="Fighting", move_category="Physical", move_power=1, makes_contact=True,
                atk_types=["Fighting"], atk_hp=16, atk_max_hp=200, atk_raw=130, def_raw=100,
            ),
            "expectedRolls": ref_ordinary_rolls(
                level=50, bp=flail_bp(16, 200), atk=130, dfn=100, stab=True
            ),
        },
        {
            "id": "hp-scaled-eruption-full-hp-150bp",
            "family": "FIXED_SINGLE_HIT_HP_SCALED",
            "request": make_req(
                move_id=284, move_name="Eruption", move_effect="EFFECT_POWER_BASED_ON_USER_HP",
                move_family="FIXED_SINGLE_HIT_HP_SCALED",
                move_type="Fire", move_category="Special", move_power=150, makes_contact=False,
                atk_types=["Fire"], atk_hp=200, atk_max_hp=200, atk_raw=140, def_raw=100,
                def_types=["Normal"],
            ),
            "expectedRolls": ref_ordinary_rolls(
                level=50, bp=user_hp_bp(150, 200, 200), atk=140, dfn=100, stab=True
            ),
        },
        {
            "id": "hp-scaled-eruption-half-hp-75bp",
            "family": "FIXED_SINGLE_HIT_HP_SCALED",
            "request": make_req(
                move_id=284, move_name="Eruption", move_effect="EFFECT_POWER_BASED_ON_USER_HP",
                move_family="FIXED_SINGLE_HIT_HP_SCALED",
                move_type="Fire", move_category="Special", move_power=150, makes_contact=False,
                atk_types=["Fire"], atk_hp=100, atk_max_hp=200, atk_raw=140, def_raw=100,
                def_types=["Normal"],
            ),
            "expectedRolls": ref_ordinary_rolls(
                level=50, bp=user_hp_bp(150, 100, 200), atk=140, dfn=100, stab=True
            ),
        },
        {
            "id": "hp-scaled-water-spout-low-hp-min-1bp",
            "family": "FIXED_SINGLE_HIT_HP_SCALED",
            "request": make_req(
                move_id=323, move_name="Water Spout", move_effect="EFFECT_POWER_BASED_ON_USER_HP",
                move_family="FIXED_SINGLE_HIT_HP_SCALED",
                move_type="Water", move_category="Special", move_power=150, makes_contact=False,
                atk_types=["Water"], atk_hp=1, atk_max_hp=300, atk_raw=140, def_raw=100,
                def_types=["Normal"],
            ),
            "expectedRolls": ref_ordinary_rolls(
                level=50, bp=user_hp_bp(150, 1, 300), atk=140, dfn=100, stab=True
            ),
        },
        # --- 3. Situational / conditional moves ---
        {
            "id": "situational-pursuit-base-40bp",
            "family": "FIXED_SINGLE_HIT_SITUATIONAL",
            "request": make_req(
                move_id=228, move_name="Pursuit", move_effect="EFFECT_PURSUIT",
                move_family="FIXED_SINGLE_HIT_SITUATIONAL",
                move_type="Dark", move_category="Physical", move_power=40, makes_contact=True,
                atk_types=["Dark"], atk_raw=120, def_raw=100, def_types=["Water"],
            ),
            "expectedRolls": ref_ordinary_rolls(level=50, bp=40, atk=120, dfn=100, stab=True),
            "expectedScope": "Base non-switching hit (40 BP). Doubles to 80 BP if the target switches out.",
        },
        {
            "id": "situational-pursuit-switching-80bp-technician-inactive",
            "family": "FIXED_SINGLE_HIT_SITUATIONAL",
            "request": make_req(
                move_id=228, move_name="Pursuit", move_effect="EFFECT_PURSUIT",
                move_family="FIXED_SINGLE_HIT_SITUATIONAL",
                move_type="Dark", move_category="Physical", move_power=40, makes_contact=True,
                atk_types=["Dark"], atk_ability="Technician", atk_ability_id=101,
                atk_raw=120, def_raw=100, def_types=["Water"],
                extra_move={"hnsPursuitSwitching": True},
            ),
            "expectedRolls": ref_ordinary_rolls(level=50, bp=80, atk=120, dfn=100, stab=True),
            "expectedScope": "Switching target hit (80 BP).",
        },
        {
            "id": "situational-assurance-base-60bp-technician-active",
            "family": "FIXED_SINGLE_HIT_SITUATIONAL",
            "request": make_req(
                move_id=372, move_name="Assurance", move_effect="EFFECT_ASSURANCE",
                move_family="FIXED_SINGLE_HIT_SITUATIONAL",
                move_type="Dark", move_category="Physical", move_power=60, makes_contact=True,
                atk_types=["Dark"], atk_ability="Technician", atk_ability_id=101,
                atk_raw=120, def_raw=100, def_types=["Water"],
            ),
            "expectedRolls": ref_ordinary_rolls(
                level=50, bp=60, atk=120, dfn=100, stab=True, bp_mods_half_up=(6144,)
            ),
            "expectedScope": "Base hit (60 BP; assumes target has not taken damage this turn). Doubles to 120 BP if target already took damage this turn.",
        },
        {
            "id": "situational-assurance-damaged-120bp",
            "family": "FIXED_SINGLE_HIT_SITUATIONAL",
            "request": make_req(
                move_id=372, move_name="Assurance", move_effect="EFFECT_ASSURANCE",
                move_family="FIXED_SINGLE_HIT_SITUATIONAL",
                move_type="Dark", move_category="Physical", move_power=60, makes_contact=True,
                atk_types=["Dark"], atk_raw=120, def_raw=100, def_types=["Water"],
                extra_move={"hnsAssuranceTargetDamaged": True},
            ),
            "expectedRolls": ref_ordinary_rolls(level=50, bp=120, atk=120, dfn=100, stab=True),
            "expectedScope": "Target-damaged hit (120 BP).",
        },
        {
            "id": "situational-last-resort-140bp",
            "family": "FIXED_SINGLE_HIT_SITUATIONAL",
            "request": make_req(
                move_id=387, move_name="Last Resort", move_effect="EFFECT_LAST_RESORT",
                move_family="FIXED_SINGLE_HIT_SITUATIONAL",
                move_type="Normal", move_category="Physical", move_power=140, makes_contact=True,
                atk_types=["Normal"], atk_raw=120, def_raw=100, def_types=["Water"],
            ),
            "expectedRolls": ref_ordinary_rolls(level=50, bp=140, atk=120, dfn=100, stab=True),
            "expectedScope": "Assumes all other known moves have been used this battle; otherwise Last Resort fails.",
        },
        {
            "id": "situational-sucker-punch-70bp-priority",
            "family": "FIXED_SINGLE_HIT_SITUATIONAL",
            "request": make_req(
                move_id=389, move_name="Sucker Punch", move_effect="EFFECT_SUCKER_PUNCH",
                move_family="FIXED_SINGLE_HIT_SITUATIONAL",
                move_type="Dark", move_category="Physical", move_power=70, makes_contact=True,
                effective_priority=1, atk_types=["Dark"], atk_raw=120, def_raw=100,
                def_types=["Psychic"],
            ),
            "expectedRolls": ref_ordinary_rolls(
                level=50, bp=70, atk=120, dfn=100, stab=True, effectiveness=2.0
            ),
            "expectedScope": "Assumes target selects a damaging move this turn; fails if target uses a status move or acts first.",
        },
        {
            "id": "situational-sucker-punch-blocked-by-dazzling",
            "family": "FIXED_SINGLE_HIT_SITUATIONAL",
            "request": make_req(
                move_id=389, move_name="Sucker Punch", move_effect="EFFECT_SUCKER_PUNCH",
                move_family="FIXED_SINGLE_HIT_SITUATIONAL",
                move_type="Dark", move_category="Physical", move_power=70, makes_contact=True,
                effective_priority=1, atk_types=["Dark"], atk_raw=120, def_raw=100,
                def_types=["Psychic"], def_ability="Dazzling", def_ability_id=219,
            ),
            "expectedRolls": [0] * 16,
            "expectedImmunityKind": "ability",
        },
        # --- 4. Mortal Spin ---
        {
            "id": "mortal-spin-neutral-30bp",
            "family": "FIXED_SINGLE_HIT_MORTAL_SPIN",
            "request": make_req(
                move_id=794, move_name="Mortal Spin", move_effect="EFFECT_RAPID_SPIN",
                move_family="FIXED_SINGLE_HIT_MORTAL_SPIN",
                move_type="Poison", move_category="Physical", move_power=30,
                makes_contact=True, sheer_force=True,
                atk_types=["Poison"], atk_raw=100, def_raw=100, def_types=["Water"],
            ),
            "expectedRolls": ref_ordinary_rolls(level=50, bp=30, atk=100, dfn=100, stab=True),
        },
        {
            "id": "mortal-spin-sheer-force-life-orb",
            "family": "FIXED_SINGLE_HIT_MORTAL_SPIN",
            "request": make_req(
                move_id=794, move_name="Mortal Spin", move_effect="EFFECT_RAPID_SPIN",
                move_family="FIXED_SINGLE_HIT_MORTAL_SPIN",
                move_type="Poison", move_category="Physical", move_power=30,
                makes_contact=True, sheer_force=True,
                atk_types=["Poison"], atk_ability="Sheer Force", atk_ability_id=125,
                atk_item="Life Orb", atk_hold_effect="HOLD_EFFECT_LIFE_ORB",
                atk_raw=100, def_raw=100, def_types=["Water"],
            ),
            "expectedRolls": ref_ordinary_rolls(
                level=50, bp=30, atk=100, dfn=100, stab=True,
                bp_mods_half_up=(5325,), other_mods_half_down=(5324,),
            ),
        },
        {
            "id": "mortal-spin-steel-immune",
            "family": "FIXED_SINGLE_HIT_MORTAL_SPIN",
            "request": make_req(
                move_id=794, move_name="Mortal Spin", move_effect="EFFECT_RAPID_SPIN",
                move_family="FIXED_SINGLE_HIT_MORTAL_SPIN",
                move_type="Poison", move_category="Physical", move_power=30,
                makes_contact=True, sheer_force=True,
                atk_types=["Poison"], atk_raw=100, def_raw=100, def_types=["Steel"],
            ),
            "expectedRolls": [0] * 16,
            "expectedImmunityKind": "type",
        },
        # --- 5. Post-beta abilities ---
        {
            "id": "ability-minds-eye-normal-hits-ghost",
            "family": "POST_BETA_ABILITY",
            "request": make_req(
                move_id=33, move_name="Tackle", move_effect="EFFECT_HIT", move_family=None,
                move_type="Normal", move_category="Physical", move_power=40, makes_contact=True,
                is_ordinary=True, atk_types=["Normal"], atk_ability="Mind's Eye", atk_ability_id=300,
                atk_raw=120, def_raw=100, def_species="Gengar", def_types=["Ghost", "Poison"],
            ),
            "expectedRolls": ref_ordinary_rolls(level=50, bp=40, atk=120, dfn=100, stab=True),
        },
        {
            "id": "ability-infiltrator-bypasses-reflect",
            "family": "POST_BETA_ABILITY",
            "request": make_req(
                move_id=33, move_name="Tackle", move_effect="EFFECT_HIT", move_family=None,
                move_type="Normal", move_category="Physical", move_power=40, makes_contact=True,
                is_ordinary=True, atk_types=["Normal"], atk_ability="Infiltrator", atk_ability_id=151,
                atk_raw=120, def_raw=100, def_types=["Water"], reflect=True,
            ),
            "expectedRolls": ref_ordinary_rolls(level=50, bp=40, atk=120, dfn=100, stab=True),
        },
        {
            "id": "ability-unaware-attacker-ignores-def-boost",
            "family": "POST_BETA_ABILITY",
            "request": make_req(
                move_id=33, move_name="Tackle", move_effect="EFFECT_HIT", move_family=None,
                move_type="Normal", move_category="Physical", move_power=40, makes_contact=True,
                is_ordinary=True, atk_types=["Normal"], atk_ability="Unaware", atk_ability_id=109,
                atk_raw=120, def_raw=100, def_stages=[0, 0, 4, 0, 0, 0, 0, 0], def_types=["Water"],
            ),
            "expectedRolls": ref_ordinary_rolls(level=50, bp=40, atk=120, dfn=100, stab=True),
        },
        {
            "id": "ability-unaware-defender-ignores-atk-boost",
            "family": "POST_BETA_ABILITY",
            "request": make_req(
                move_id=33, move_name="Tackle", move_effect="EFFECT_HIT", move_family=None,
                move_type="Normal", move_category="Physical", move_power=40, makes_contact=True,
                is_ordinary=True, atk_types=["Normal"], atk_stages=[0, 4, 0, 0, 0, 0, 0, 0],
                atk_raw=120, def_raw=100, def_ability="Unaware", def_ability_id=109,
                def_types=["Water"],
            ),
            "expectedRolls": ref_ordinary_rolls(level=50, bp=40, atk=120, dfn=100, stab=True),
        },
        {
            "id": "ability-unaware-defender-suppressed-by-mold-breaker",
            "family": "POST_BETA_ABILITY",
            "request": make_req(
                move_id=33, move_name="Tackle", move_effect="EFFECT_HIT", move_family=None,
                move_type="Normal", move_category="Physical", move_power=40, makes_contact=True,
                is_ordinary=True, atk_types=["Normal"], atk_ability="Mold Breaker", atk_ability_id=104,
                atk_stages=[0, 2, 0, 0, 0, 0, 0, 0],
                atk_raw=120, def_raw=100, def_ability="Unaware", def_ability_id=109,
                def_types=["Water"],
            ),
            "expectedRolls": ref_ordinary_rolls(
                level=50, bp=40, atk=120, dfn=100, atk_stage=2, stab=True
            ),
        },
        {
            "id": "ability-unaware-defender-preserved-by-ability-shield",
            "family": "POST_BETA_ABILITY",
            "request": make_req(
                move_id=33, move_name="Tackle", move_effect="EFFECT_HIT", move_family=None,
                move_type="Normal", move_category="Physical", move_power=40, makes_contact=True,
                is_ordinary=True, atk_types=["Normal"], atk_ability="Mold Breaker", atk_ability_id=104,
                atk_stages=[0, 2, 0, 0, 0, 0, 0, 0],
                atk_raw=120, def_raw=100, def_ability="Unaware", def_ability_id=109,
                def_ability_shield=True, def_types=["Water"],
            ),
            "expectedRolls": ref_ordinary_rolls(level=50, bp=40, atk=120, dfn=100, stab=True),
        },
        # --- 6. Wave 2: Weight-scaled moves ---
        {
            "id": "weight-low-kick-vs-pikachu-20bp",
            "family": "FIXED_SINGLE_HIT_WEIGHT_SCALED",
            "request": make_req(
                move_id=67, move_name="Low Kick", move_effect="EFFECT_LOW_KICK",
                move_family="FIXED_SINGLE_HIT_WEIGHT_SCALED",
                move_type="Fighting", move_category="Physical", move_power=1, makes_contact=True,
                atk_types=["Fighting"], atk_raw=120, def_species="Pikachu", def_species_id=25,
                def_types=["Electric"], def_raw=100,
            ),
            "expectedRolls": ref_ordinary_rolls(
                level=50, bp=low_kick_bp(battler_weight(25)), atk=120, dfn=100, stab=True
            ),
            "expectedScope": "Weight-scaled base power (fails closed on active Autotomize).",
        },
        {
            "id": "weight-low-kick-null-effect-production-shape-vs-snorlax-120bp",
            "family": "FIXED_SINGLE_HIT_WEIGHT_SCALED",
            "request": make_req(
                move_id=67, move_name="Low Kick", move_effect=None,
                move_family=None,
                move_type="Fighting", move_category="Physical", move_power=1, makes_contact=True,
                sheer_force=None, unknown_sheer_force=True,
                atk_types=["Fighting"], atk_raw=120, def_species="Snorlax", def_species_id=143,
                def_types=["Normal"], def_raw=100,
            ),
            "expectedRolls": ref_ordinary_rolls(
                level=50, bp=low_kick_bp(battler_weight(143)), atk=120, dfn=100, stab=True, effectiveness=2.0
            ),
        },
        {
            "id": "weight-low-kick-vs-blastoise-heavy-metal-100bp",
            "family": "FIXED_SINGLE_HIT_WEIGHT_SCALED",
            "request": make_req(
                move_id=67, move_name="Low Kick", move_effect="EFFECT_LOW_KICK",
                move_family="FIXED_SINGLE_HIT_WEIGHT_SCALED",
                move_type="Fighting", move_category="Physical", move_power=1, makes_contact=True,
                atk_types=["Fighting"], atk_raw=120, def_species="Blastoise", def_species_id=9,
                def_ability="Heavy Metal", def_ability_id=134, def_types=["Water"], def_raw=100,
            ),
            "expectedRolls": ref_ordinary_rolls(
                level=50, bp=low_kick_bp(battler_weight(9, heavy_metal=True)), atk=120, dfn=100, stab=True
            ),
        },
        {
            "id": "weight-low-kick-vs-blastoise-light-metal-60bp",
            "family": "FIXED_SINGLE_HIT_WEIGHT_SCALED",
            "request": make_req(
                move_id=67, move_name="Low Kick", move_effect="EFFECT_LOW_KICK",
                move_family="FIXED_SINGLE_HIT_WEIGHT_SCALED",
                move_type="Fighting", move_category="Physical", move_power=1, makes_contact=True,
                atk_types=["Fighting"], atk_raw=120, def_species="Blastoise", def_species_id=9,
                def_ability="Light Metal", def_ability_id=135, def_types=["Water"], def_raw=100,
            ),
            "expectedRolls": ref_ordinary_rolls(
                level=50, bp=low_kick_bp(battler_weight(9, light_metal=True)), atk=120, dfn=100, stab=True
            ),
        },
        {
            "id": "weight-low-kick-mold-breaker-suppresses-heavy-metal-80bp",
            "family": "FIXED_SINGLE_HIT_WEIGHT_SCALED",
            "request": make_req(
                move_id=67, move_name="Low Kick", move_effect="EFFECT_LOW_KICK",
                move_family="FIXED_SINGLE_HIT_WEIGHT_SCALED",
                move_type="Fighting", move_category="Physical", move_power=1, makes_contact=True,
                atk_types=["Fighting"], atk_ability="Mold Breaker", atk_ability_id=104,
                atk_raw=120, def_species="Blastoise", def_species_id=9,
                def_ability="Heavy Metal", def_ability_id=134, def_types=["Water"], def_raw=100,
            ),
            "expectedRolls": ref_ordinary_rolls(
                level=50, bp=low_kick_bp(battler_weight(9)), atk=120, dfn=100, stab=True
            ),
        },
        {
            "id": "weight-low-kick-ability-shield-preserves-heavy-metal-100bp",
            "family": "FIXED_SINGLE_HIT_WEIGHT_SCALED",
            "request": make_req(
                move_id=67, move_name="Low Kick", move_effect="EFFECT_LOW_KICK",
                move_family="FIXED_SINGLE_HIT_WEIGHT_SCALED",
                move_type="Fighting", move_category="Physical", move_power=1, makes_contact=True,
                atk_types=["Fighting"], atk_ability="Mold Breaker", atk_ability_id=104,
                atk_raw=120, def_species="Blastoise", def_species_id=9,
                def_ability="Heavy Metal", def_ability_id=134, def_ability_shield=True,
                def_types=["Water"], def_raw=100,
            ),
            "expectedRolls": ref_ordinary_rolls(
                level=50, bp=low_kick_bp(battler_weight(9, heavy_metal=True)), atk=120, dfn=100, stab=True
            ),
        },
        {
            "id": "weight-low-kick-light-metal-plus-float-stone-40bp",
            "family": "FIXED_SINGLE_HIT_WEIGHT_SCALED",
            "request": make_req(
                move_id=67, move_name="Low Kick", move_effect="EFFECT_LOW_KICK",
                move_family="FIXED_SINGLE_HIT_WEIGHT_SCALED",
                move_type="Fighting", move_category="Physical", move_power=1, makes_contact=True,
                atk_types=["Fighting"], atk_raw=120, def_species="Blastoise", def_species_id=9,
                def_ability="Light Metal", def_ability_id=135,
                def_item="Float Stone", def_hold_effect="HOLD_EFFECT_FLOAT_STONE",
                def_types=["Water"], def_raw=100,
            ),
            "expectedRolls": ref_ordinary_rolls(
                level=50,
                bp=low_kick_bp(battler_weight(9, light_metal=True, float_stone=True)),
                atk=120, dfn=100, stab=True,
            ),
        },
        {
            "id": "weight-low-kick-technician-active-at-20bp",
            "family": "FIXED_SINGLE_HIT_WEIGHT_SCALED",
            "request": make_req(
                move_id=67, move_name="Low Kick", move_effect="EFFECT_LOW_KICK",
                move_family="FIXED_SINGLE_HIT_WEIGHT_SCALED",
                move_type="Fighting", move_category="Physical", move_power=1, makes_contact=True,
                atk_types=["Fighting"], atk_ability="Technician", atk_ability_id=101,
                atk_raw=120, def_species="Pikachu", def_species_id=25, def_types=["Electric"], def_raw=100,
            ),
            "expectedRolls": ref_ordinary_rolls(
                level=50, bp=low_kick_bp(battler_weight(25)), atk=120, dfn=100, stab=True, bp_mods_half_up=(6144,)
            ),
        },
        {
            "id": "weight-grass-knot-vs-snorlax-120bp",
            "family": "FIXED_SINGLE_HIT_WEIGHT_SCALED",
            "request": make_req(
                move_id=447, move_name="Grass Knot", move_effect="EFFECT_LOW_KICK",
                move_family="FIXED_SINGLE_HIT_WEIGHT_SCALED",
                move_type="Grass", move_category="Special", move_power=1, makes_contact=True,
                atk_types=["Grass"], atk_raw=130, def_species="Snorlax", def_species_id=143,
                def_types=["Normal"], def_raw=100,
            ),
            "expectedRolls": ref_ordinary_rolls(
                level=50, bp=low_kick_bp(battler_weight(143)), atk=130, dfn=100, stab=True
            ),
        },
        {
            "id": "weight-heavy-slam-snorlax-vs-pikachu-120bp",
            "family": "FIXED_SINGLE_HIT_WEIGHT_SCALED",
            "request": make_req(
                move_id=484, move_name="Heavy Slam", move_effect="EFFECT_HEAT_CRASH",
                move_family="FIXED_SINGLE_HIT_WEIGHT_SCALED",
                move_type="Steel", move_category="Physical", move_power=1, makes_contact=True,
                atk_species="Snorlax", atk_species_id=143, atk_types=["Normal"], atk_raw=120,
                def_species="Pikachu", def_species_id=25, def_types=["Electric"], def_raw=100,
            ),
            "expectedRolls": ref_ordinary_rolls(
                level=50,
                bp=heat_crash_bp(battler_weight(143), battler_weight(25)),
                atk=120, dfn=100, effectiveness=0.5,
            ),
            "expectedScope": "Weight-ratio base power (Minimize x2 modelled; fails closed on active Autotomize).",
        },
        {
            "id": "weight-heavy-slam-attacker-heavy-metal-ratio-3-80bp",
            "family": "FIXED_SINGLE_HIT_WEIGHT_SCALED",
            "request": make_req(
                move_id=484, move_name="Heavy Slam", move_effect="EFFECT_HEAT_CRASH",
                move_family="FIXED_SINGLE_HIT_WEIGHT_SCALED",
                move_type="Steel", move_category="Physical", move_power=1, makes_contact=True,
                atk_species="Machamp", atk_species_id=68, atk_types=["Steel"],
                atk_ability="Heavy Metal", atk_ability_id=134, atk_raw=120,
                def_species="Blastoise", def_species_id=9, def_types=["Normal"], def_raw=100,
            ),
            "expectedRolls": ref_ordinary_rolls(
                level=50,
                bp=heat_crash_bp(battler_weight(68, heavy_metal=True), battler_weight(9)),
                atk=120, dfn=100, stab=True,
            ),
        },
        {
            "id": "weight-heat-crash-defender-light-metal-ratio-3-80bp",
            "family": "FIXED_SINGLE_HIT_WEIGHT_SCALED",
            "request": make_req(
                move_id=535, move_name="Heat Crash", move_effect="EFFECT_HEAT_CRASH",
                move_family="FIXED_SINGLE_HIT_WEIGHT_SCALED",
                move_type="Fire", move_category="Physical", move_power=1, makes_contact=True,
                atk_species="Machamp", atk_species_id=68, atk_types=["Fire"], atk_raw=120,
                def_species="Blastoise", def_species_id=9, def_ability="Light Metal", def_ability_id=135,
                def_types=["Normal"], def_raw=100,
            ),
            "expectedRolls": ref_ordinary_rolls(
                level=50,
                bp=heat_crash_bp(battler_weight(68), battler_weight(9, light_metal=True)),
                atk=120, dfn=100, stab=True,
            ),
        },
        # --- 7. Wave 2: Psyshock defense-swap family ---
        {
            "id": "psyshock-targets-physical-defense-not-spdef",
            "family": "FIXED_SINGLE_HIT_PSYSHOCK",
            "request": make_req(
                move_id=473, move_name="Psyshock", move_effect="EFFECT_PSYSHOCK",
                move_family="FIXED_SINGLE_HIT_PSYSHOCK",
                move_type="Psychic", move_category="Special", move_power=80, makes_contact=False,
                atk_types=["Psychic"], atk_raw=130, def_raw=70, def_spdef_raw=200, def_types=["Water"],
            ),
            "expectedRolls": ref_ordinary_rolls(level=50, bp=80, atk=130, dfn=70, stab=True),
        },
        {
            "id": "psyshock-reduced-by-light-screen-not-reflect",
            "family": "FIXED_SINGLE_HIT_PSYSHOCK",
            "request": make_req(
                move_id=473, move_name="Psyshock", move_effect="EFFECT_PSYSHOCK",
                move_family="FIXED_SINGLE_HIT_PSYSHOCK",
                move_type="Psychic", move_category="Special", move_power=80, makes_contact=False,
                atk_types=["Psychic"], atk_raw=130, def_raw=70, def_spdef_raw=200, def_types=["Water"],
                light_screen=True,
            ),
            "expectedRolls": ref_ordinary_rolls(
                level=50, bp=80, atk=130, dfn=70, stab=True, other_mods_half_down=(2048,)
            ),
        },
        {
            "id": "psyshock-reflect-does-not-reduce-special-move",
            "family": "FIXED_SINGLE_HIT_PSYSHOCK",
            "request": make_req(
                move_id=473, move_name="Psyshock", move_effect="EFFECT_PSYSHOCK",
                move_family="FIXED_SINGLE_HIT_PSYSHOCK",
                move_type="Psychic", move_category="Special", move_power=80, makes_contact=False,
                atk_types=["Psychic"], atk_raw=130, def_raw=70, def_spdef_raw=200, def_types=["Water"],
                reflect=True,
            ),
            "expectedRolls": ref_ordinary_rolls(level=50, bp=80, atk=130, dfn=70, stab=True),
        },
        {
            "id": "psyshock-fur-coat-doubles-defense",
            "family": "FIXED_SINGLE_HIT_PSYSHOCK",
            "request": make_req(
                move_id=473, move_name="Psyshock", move_effect="EFFECT_PSYSHOCK",
                move_family="FIXED_SINGLE_HIT_PSYSHOCK",
                move_type="Psychic", move_category="Special", move_power=80, makes_contact=False,
                atk_types=["Psychic"], atk_raw=130, def_raw=70, def_spdef_raw=200,
                def_ability="Fur Coat", def_ability_id=169, def_types=["Water"],
            ),
            "expectedRolls": ref_ordinary_rolls(
                level=50, bp=80, atk=130, dfn=70, stab=True, def_mods_half_up=(8192,)
            ),
        },
        {
            "id": "psyshock-wonder-room-uses-spdef-with-def-stage",
            "family": "FIXED_SINGLE_HIT_PSYSHOCK",
            "request": make_req(
                move_id=473, move_name="Psyshock", move_effect="EFFECT_PSYSHOCK",
                move_family="FIXED_SINGLE_HIT_PSYSHOCK",
                move_type="Psychic", move_category="Special", move_power=80, makes_contact=False,
                atk_types=["Psychic"], atk_raw=130, def_raw=70, def_spdef_raw=200,
                def_stages=[0, 0, 2, 0, 0, 0, 0, 0], field_statuses=4, def_types=["Water"],
            ),
            "expectedRolls": ref_ordinary_rolls(
                level=50, bp=80, atk=130, dfn=200, def_stage=2, stab=True
            ),
        },
        {
            "id": "psystrike-100bp-attacker-unaware-ignores-def-boost",
            "family": "FIXED_SINGLE_HIT_PSYSHOCK",
            "request": make_req(
                move_id=540, move_name="Psystrike", move_effect="EFFECT_PSYSHOCK",
                move_family="FIXED_SINGLE_HIT_PSYSHOCK",
                move_type="Psychic", move_category="Special", move_power=100, makes_contact=False,
                atk_types=["Psychic"], atk_ability="Unaware", atk_ability_id=109,
                atk_raw=130, def_raw=80, def_spdef_raw=200,
                def_stages=[0, 0, 4, 0, 0, 0, 0, 0], def_types=["Water"],
            ),
            "expectedRolls": ref_ordinary_rolls(level=50, bp=100, atk=130, dfn=80, stab=True),
        },
        {
            "id": "secret-sword-85bp-sharpness-slicing-boost",
            "family": "FIXED_SINGLE_HIT_PSYSHOCK",
            "request": make_req(
                move_id=548, move_name="Secret Sword", move_effect="EFFECT_PSYSHOCK",
                move_family="FIXED_SINGLE_HIT_PSYSHOCK",
                move_type="Fighting", move_category="Special", move_power=85, makes_contact=False,
                move_ability_flags=["slicingMove"],
                atk_types=["Fighting"], atk_ability="Sharpness", atk_ability_id=292,
                atk_raw=130, def_raw=80, def_spdef_raw=200, def_types=["Normal"],
            ),
            "expectedRolls": ref_ordinary_rolls(
                level=50, bp=85, atk=130, dfn=80, stab=True, effectiveness=2.0, bp_mods_half_up=(6144,)
            ),
        },
        # --- 8. Wave 2: Cross-stat attack family (Foul Play, Body Press) ---
        {
            "id": "foul-play-uses-defender-attack-and-stage",
            "family": "FIXED_SINGLE_HIT_CROSS_STAT_ATTACK",
            "request": make_req(
                move_id=492, move_name="Foul Play", move_effect="EFFECT_FOUL_PLAY",
                move_family="FIXED_SINGLE_HIT_CROSS_STAT_ATTACK",
                move_type="Dark", move_category="Physical", move_power=95, makes_contact=True,
                atk_types=["Dark"], atk_raw=60,
                def_atk_raw=180, def_raw=100, def_stages=[0, 2, 0, 0, 0, 0, 0, 0], def_types=["Water"],
            ),
            "expectedRolls": ref_ordinary_rolls(
                level=50, bp=95, atk=180, dfn=100, atk_stage=2, stab=True
            ),
        },
        {
            "id": "foul-play-defender-unaware-ignores-defender-atk-stage-and-burn-halves",
            "family": "FIXED_SINGLE_HIT_CROSS_STAT_ATTACK",
            "request": make_req(
                move_id=492, move_name="Foul Play", move_effect="EFFECT_FOUL_PLAY",
                move_family="FIXED_SINGLE_HIT_CROSS_STAT_ATTACK",
                move_type="Dark", move_category="Physical", move_power=95, makes_contact=True,
                atk_types=["Dark"], atk_raw=60, atk_status1=0x10,
                def_atk_raw=180, def_raw=100, def_ability="Unaware", def_ability_id=109,
                def_stages=[0, 2, 0, 0, 0, 0, 0, 0], def_types=["Water"],
            ),
            "expectedRolls": ref_ordinary_rolls(
                level=50, bp=95, atk=180, dfn=100, atk_stage=0, stab=True, burned=True
            ),
        },
        {
            "id": "body-press-uses-attacker-defense-and-def-stage",
            "family": "FIXED_SINGLE_HIT_CROSS_STAT_ATTACK",
            "request": make_req(
                move_id=704, move_name="Body Press", move_effect="EFFECT_BODY_PRESS",
                move_family="FIXED_SINGLE_HIT_CROSS_STAT_ATTACK",
                move_type="Fighting", move_category="Physical", move_power=80, makes_contact=True,
                atk_types=["Fighting"], atk_raw=60, atk_def_raw=190,
                atk_stages=[0, 0, 2, 0, 0, 0, 0, 0], def_raw=100, def_types=["Water"],
            ),
            "expectedRolls": ref_ordinary_rolls(
                level=50, bp=80, atk=190, dfn=100, atk_stage=2, stab=True
            ),
        },
        {
            "id": "body-press-defender-unaware-ignores-attacker-def-stage",
            "family": "FIXED_SINGLE_HIT_CROSS_STAT_ATTACK",
            "request": make_req(
                move_id=704, move_name="Body Press", move_effect="EFFECT_BODY_PRESS",
                move_family="FIXED_SINGLE_HIT_CROSS_STAT_ATTACK",
                move_type="Fighting", move_category="Physical", move_power=80, makes_contact=True,
                atk_types=["Fighting"], atk_raw=60, atk_def_raw=190,
                atk_stages=[0, 0, 4, 0, 0, 0, 0, 0], def_raw=100,
                def_ability="Unaware", def_ability_id=109, def_types=["Water"],
            ),
            "expectedRolls": ref_ordinary_rolls(
                level=50, bp=80, atk=190, dfn=100, atk_stage=0, stab=True
            ),
        },
        {
            "id": "body-press-wonder-room-uses-attacker-spdef-stage-with-raw-defense",
            "family": "FIXED_SINGLE_HIT_CROSS_STAT_ATTACK",
            "request": make_req(
                move_id=704, move_name="Body Press", move_effect="EFFECT_BODY_PRESS",
                move_family="FIXED_SINGLE_HIT_CROSS_STAT_ATTACK",
                move_type="Fighting", move_category="Physical", move_power=80, makes_contact=True,
                atk_types=["Fighting"], atk_raw=60, atk_def_raw=190,
                atk_stages=[0, 0, 0, 0, 0, 2, 0, 0], def_raw=100, def_spdef_raw=140,
                field_statuses=4, def_types=["Water"],
            ),
            "expectedRolls": ref_ordinary_rolls(
                level=50, bp=80, atk=190, dfn=140, atk_stage=2, stab=True
            ),
        },
        # --- 9. Minimize x2 (Fable #252 fix) ---
        {
            "id": "minimize-body-slam-doubles-damage",
            "family": "MINIMIZE_DOUBLE_DAMAGE",
            "request": make_req(
                move_id=34, move_name="Body Slam", move_effect="EFFECT_HIT", move_family=None,
                move_type="Normal", move_category="Physical", move_power=85, makes_contact=True,
                sheer_force=True, is_ordinary=True,
                atk_types=["Normal"], atk_raw=120, def_raw=100, def_types=["Water"],
                extra_defender={"hnsMinimize": True},
            ),
            "expectedRolls": ref_ordinary_rolls(
                level=50, bp=85, atk=120, dfn=100, stab=True, other_mods_half_down=(8192,)
            ),
        },
        {
            "id": "minimize-heavy-slam-doubles-damage",
            "family": "MINIMIZE_DOUBLE_DAMAGE",
            "request": make_req(
                move_id=484, move_name="Heavy Slam", move_effect="EFFECT_HEAT_CRASH",
                move_family="FIXED_SINGLE_HIT_WEIGHT_SCALED",
                move_type="Steel", move_category="Physical", move_power=1, makes_contact=True,
                atk_species="Snorlax", atk_species_id=143, atk_types=["Steel"], atk_raw=120,
                def_species="Pikachu", def_species_id=25, def_types=["Normal"], def_raw=100,
                extra_defender={"hnsMinimize": True},
            ),
            "expectedRolls": ref_ordinary_rolls(
                level=50, bp=120, atk=120, dfn=100, stab=True, other_mods_half_down=(8192,)
            ),
        },
        {
            "id": "minimize-tackle-not-doubled",
            "family": "MINIMIZE_DOUBLE_DAMAGE",
            "request": make_req(
                move_id=33, move_name="Tackle", move_effect="EFFECT_HIT", move_family=None,
                move_type="Normal", move_category="Physical", move_power=40, makes_contact=True,
                is_ordinary=True,
                atk_types=["Normal"], atk_raw=120, def_raw=100, def_types=["Water"],
                extra_defender={"hnsMinimize": True},
            ),
            "expectedRolls": ref_ordinary_rolls(level=50, bp=40, atk=120, dfn=100, stab=True),
        },
        # --- 10. Wave 3: Post-damage-effect & airborne-neutral moves ---
        {
            "id": "w3-high-jump-kick-reckless-130bp",
            "family": "FIXED_SINGLE_HIT_POST_DAMAGE_EFFECT",
            "request": make_req(
                move_id=136, move_name="High Jump Kick", move_effect="EFFECT_RECOIL_IF_MISS",
                move_family="FIXED_SINGLE_HIT_POST_DAMAGE_EFFECT",
                move_type="Fighting", move_category="Physical", move_power=130, makes_contact=True,
                atk_types=["Fighting"], atk_ability="Reckless", atk_ability_id=120,
                atk_raw=120, def_raw=100, def_types=["Water"],
            ),
            "expectedRolls": ref_ordinary_rolls(
                level=50, bp=130, atk=120, dfn=100, stab=True, bp_mods_half_up=(4915,)
            ),
        },
        {
            "id": "w3-supercell-slam-minimize-doubles",
            "family": "FIXED_SINGLE_HIT_POST_DAMAGE_EFFECT",
            "request": make_req(
                move_id=844, move_name="Supercell Slam", move_effect="EFFECT_RECOIL_IF_MISS",
                move_family="FIXED_SINGLE_HIT_POST_DAMAGE_EFFECT",
                move_type="Electric", move_category="Physical", move_power=100, makes_contact=True,
                atk_types=["Electric"], atk_raw=120, def_raw=100, def_types=["Normal"],
                extra_defender={"hnsMinimize": True},
            ),
            "expectedRolls": ref_ordinary_rolls(
                level=50, bp=100, atk=120, dfn=100, stab=True, other_mods_half_down=(8192,)
            ),
        },
        {
            "id": "w3-smack-down-50bp",
            "family": "FIXED_SINGLE_HIT_POST_DAMAGE_EFFECT",
            "request": make_req(
                move_id=479, move_name="Smack Down", move_effect="EFFECT_SMACK_DOWN",
                move_family="FIXED_SINGLE_HIT_POST_DAMAGE_EFFECT",
                move_type="Rock", move_category="Physical", move_power=50, makes_contact=False,
                atk_types=["Rock"], atk_raw=120, def_raw=100, def_types=["Flying"],
            ),
            "expectedRolls": ref_ordinary_rolls(
                level=50, bp=50, atk=120, dfn=100, stab=True, effectiveness=2.0
            ),
        },
        {
            "id": "w3-dragon-tail-60bp-technician",
            "family": "FIXED_SINGLE_HIT_POST_DAMAGE_EFFECT",
            "request": make_req(
                move_id=525, move_name="Dragon Tail", move_effect="EFFECT_HIT_SWITCH_TARGET",
                move_family="FIXED_SINGLE_HIT_POST_DAMAGE_EFFECT",
                move_type="Dragon", move_category="Physical", move_power=60, makes_contact=True,
                effective_priority=-6, atk_types=["Dragon"], atk_ability="Technician", atk_ability_id=101,
                atk_raw=120, def_raw=100, def_types=["Water"],
            ),
            "expectedRolls": ref_ordinary_rolls(
                level=50, bp=60, atk=120, dfn=100, stab=True, bp_mods_half_up=(6144,)
            ),
        },
        {
            "id": "w3-uproar-soundproof-blocked",
            "family": "FIXED_SINGLE_HIT_POST_DAMAGE_EFFECT",
            "request": make_req(
                move_id=253, move_name="Uproar", move_effect="EFFECT_UPROAR",
                move_family="FIXED_SINGLE_HIT_POST_DAMAGE_EFFECT",
                move_type="Normal", move_category="Special", move_power=90, makes_contact=False,
                move_flags=["soundMove"], atk_types=["Normal"], atk_raw=120, def_raw=100,
                def_ability="Soundproof", def_ability_id=43, def_types=["Water"],
            ),
            "expectedRolls": [0] * 16,
            "expectedImmunityKind": "ability",
        },
        {
            "id": "w3-hurricane-sheer-force-110bp",
            "family": "FIXED_SINGLE_HIT_POST_DAMAGE_EFFECT",
            "request": make_req(
                move_id=542, move_name="Hurricane", move_effect="EFFECT_HIT",
                move_family="FIXED_SINGLE_HIT_POST_DAMAGE_EFFECT",
                move_type="Flying", move_category="Special", move_power=110, makes_contact=False,
                sheer_force=True, move_flags=["windMove"],
                atk_types=["Flying"], atk_ability="Sheer Force", atk_ability_id=125,
                atk_raw=130, def_raw=100, def_types=["Water"],
            ),
            "expectedRolls": ref_ordinary_rolls(
                level=50, bp=110, atk=130, dfn=100, stab=True, bp_mods_half_up=(5325,)
            ),
        },
        {
            "id": "w3-hurricane-wind-rider-blocked",
            "family": "FIXED_SINGLE_HIT_POST_DAMAGE_EFFECT",
            "request": make_req(
                move_id=542, move_name="Hurricane", move_effect="EFFECT_HIT",
                move_family="FIXED_SINGLE_HIT_POST_DAMAGE_EFFECT",
                move_type="Flying", move_category="Special", move_power=110, makes_contact=False,
                sheer_force=True, move_flags=["windMove"],
                atk_types=["Flying"], atk_raw=130, def_raw=100,
                def_ability="Wind Rider", def_ability_id=274, def_types=["Water"],
            ),
            "expectedRolls": [0] * 16,
            "expectedImmunityKind": "ability",
        },
        {
            "id": "w3-sky-uppercut-iron-fist-85bp",
            "family": "FIXED_SINGLE_HIT_POST_DAMAGE_EFFECT",
            "request": make_req(
                move_id=327, move_name="Sky Uppercut", move_effect="EFFECT_HIT",
                move_family="FIXED_SINGLE_HIT_POST_DAMAGE_EFFECT",
                move_type="Fighting", move_category="Physical", move_power=85, makes_contact=True,
                move_ability_flags=["punchingMove"],
                atk_types=["Fighting"], atk_ability="Iron Fist", atk_ability_id=89,
                atk_raw=120, def_raw=100, def_types=["Water"],
            ),
            "expectedRolls": ref_ordinary_rolls(
                level=50, bp=85, atk=120, dfn=100, stab=True, bp_mods_half_up=(4915,)
            ),
        },
        {
            "id": "w3-stone-axe-sharpness-65bp",
            "family": "FIXED_SINGLE_HIT_POST_DAMAGE_EFFECT",
            "request": make_req(
                move_id=758, move_name="Stone Axe", move_effect="EFFECT_STONE_AXE",
                move_family="FIXED_SINGLE_HIT_POST_DAMAGE_EFFECT",
                move_type="Rock", move_category="Physical", move_power=65, makes_contact=True,
                sheer_force=True, move_ability_flags=["slicingMove"],
                atk_types=["Rock"], atk_ability="Sharpness", atk_ability_id=292,
                atk_raw=120, def_raw=100, def_types=["Water"],
            ),
            "expectedRolls": ref_ordinary_rolls(
                level=50, bp=65, atk=120, dfn=100, stab=True, bp_mods_half_up=(6144,)
            ),
        },
        # --- 11. Wave 3: Defense-stage-ignoring moves ---
        {
            "id": "w3-chip-away-ignores-def-plus-4",
            "family": "FIXED_SINGLE_HIT_IGNORE_DEF_STAGES",
            "request": make_req(
                move_id=498, move_name="Chip Away", move_effect="EFFECT_HIT",
                move_family="FIXED_SINGLE_HIT_IGNORE_DEF_STAGES",
                move_type="Normal", move_category="Physical", move_power=70, makes_contact=True,
                atk_types=["Normal"], atk_raw=120, def_raw=100,
                def_stages=[0, 0, 4, 0, 0, 0, 0, 0], def_types=["Water"],
            ),
            "expectedRolls": ref_ordinary_rolls(level=50, bp=70, atk=120, dfn=100, stab=True),
        },
        {
            "id": "w3-darkest-lariat-ignores-def-minus-2",
            "family": "FIXED_SINGLE_HIT_IGNORE_DEF_STAGES",
            "request": make_req(
                move_id=626, move_name="Darkest Lariat", move_effect="EFFECT_HIT",
                move_family="FIXED_SINGLE_HIT_IGNORE_DEF_STAGES",
                move_type="Dark", move_category="Physical", move_power=85, makes_contact=True,
                atk_types=["Dark"], atk_raw=120, def_raw=100,
                def_stages=[0, 0, -2, 0, 0, 0, 0, 0], def_types=["Water"],
            ),
            "expectedRolls": ref_ordinary_rolls(level=50, bp=85, atk=120, dfn=100, stab=True),
        },
        # --- 12. Wave 3: Target-HP-scaled moves ---
        {
            "id": "w3-wring-out-full-hp-120bp",
            "family": "FIXED_SINGLE_HIT_TARGET_HP_SCALED",
            "request": make_req(
                move_id=378, move_name="Wring Out", move_effect="EFFECT_POWER_BASED_ON_TARGET_HP",
                move_family="FIXED_SINGLE_HIT_TARGET_HP_SCALED",
                move_type="Normal", move_category="Special", move_power=120, makes_contact=True,
                atk_types=["Normal"], atk_raw=120, def_hp=200, def_max_hp=200, def_raw=100, def_types=["Water"],
            ),
            "expectedRolls": ref_ordinary_rolls(level=50, bp=120, atk=120, dfn=100, stab=True),
        },
        {
            "id": "w3-crush-grip-half-hp-60bp-technician",
            "family": "FIXED_SINGLE_HIT_TARGET_HP_SCALED",
            "request": make_req(
                move_id=462, move_name="Crush Grip", move_effect="EFFECT_POWER_BASED_ON_TARGET_HP",
                move_family="FIXED_SINGLE_HIT_TARGET_HP_SCALED",
                move_type="Normal", move_category="Physical", move_power=120, makes_contact=True,
                atk_types=["Normal"], atk_ability="Technician", atk_ability_id=101,
                atk_raw=120, def_hp=100, def_max_hp=200, def_raw=100, def_types=["Water"],
            ),
            "expectedRolls": ref_ordinary_rolls(
                level=50, bp=60, atk=120, dfn=100, stab=True, bp_mods_half_up=(6144,)
            ),
        },
        {
            "id": "w3-wring-out-1hp-floor-1bp",
            "family": "FIXED_SINGLE_HIT_TARGET_HP_SCALED",
            "request": make_req(
                move_id=378, move_name="Wring Out", move_effect="EFFECT_POWER_BASED_ON_TARGET_HP",
                move_family="FIXED_SINGLE_HIT_TARGET_HP_SCALED",
                move_type="Normal", move_category="Special", move_power=120, makes_contact=True,
                atk_types=["Normal"], atk_raw=120, def_hp=1, def_max_hp=300, def_raw=100, def_types=["Water"],
            ),
            "expectedRolls": ref_ordinary_rolls(level=50, bp=1, atk=120, dfn=100, stab=True),
        },
        # --- 13. Wave 3: Facade ---
        {
            "id": "w3-facade-neutral-70bp",
            "family": "FIXED_SINGLE_HIT_FACADE",
            "request": make_req(
                move_id=263, move_name="Facade", move_effect="EFFECT_FACADE",
                move_family="FIXED_SINGLE_HIT_FACADE",
                move_type="Normal", move_category="Physical", move_power=70, makes_contact=True,
                atk_types=["Normal"], atk_raw=120, atk_status1=0, def_raw=100, def_types=["Water"],
            ),
            "expectedRolls": ref_ordinary_rolls(level=50, bp=70, atk=120, dfn=100, stab=True),
        },
        {
            "id": "w3-facade-burned-140bp-no-burn-halving",
            "family": "FIXED_SINGLE_HIT_FACADE",
            "request": make_req(
                move_id=263, move_name="Facade", move_effect="EFFECT_FACADE",
                move_family="FIXED_SINGLE_HIT_FACADE",
                move_type="Normal", move_category="Physical", move_power=70, makes_contact=True,
                atk_types=["Normal"], atk_raw=120, atk_status1=0x10, def_raw=100, def_types=["Water"],
            ),
            "expectedRolls": ref_ordinary_rolls(
                level=50, bp=70, atk=120, dfn=100, stab=True, burned=False, bp_mods_half_up=(8192,)
            ),
        },
        # --- 14. Wave 3: Solar Beam / Solar Blade ---
        {
            "id": "w3-solar-beam-clear-120bp",
            "family": "FIXED_SINGLE_HIT_SOLAR",
            "request": make_req(
                move_id=76, move_name="Solar Beam", move_effect="EFFECT_SOLAR_BEAM",
                move_family="FIXED_SINGLE_HIT_SOLAR",
                move_type="Grass", move_category="Special", move_power=120, makes_contact=False,
                atk_types=["Grass"], atk_raw=130, def_raw=100, def_types=["Normal"],
            ),
            "expectedRolls": ref_ordinary_rolls(level=50, bp=120, atk=130, dfn=100, stab=True),
        },
        {
            "id": "w3-solar-beam-rain-halved-60bp",
            "family": "FIXED_SINGLE_HIT_SOLAR",
            "request": make_req(
                move_id=76, move_name="Solar Beam", move_effect="EFFECT_SOLAR_BEAM",
                move_family="FIXED_SINGLE_HIT_SOLAR",
                move_type="Grass", move_category="Special", move_power=120, makes_contact=False,
                atk_types=["Grass"], atk_raw=130, def_raw=100, def_types=["Normal"],
                weather="Rain", weather_word=1,
            ),
            "expectedRolls": ref_ordinary_rolls(
                level=50, bp=120, atk=130, dfn=100, stab=True, bp_mods_half_up=(2048,)
            ),
        },
        {
            "id": "w3-solar-blade-sandstorm-halved-with-sharpness",
            "family": "FIXED_SINGLE_HIT_SOLAR",
            "request": make_req(
                move_id=632, move_name="Solar Blade", move_effect="EFFECT_SOLAR_BEAM",
                move_family="FIXED_SINGLE_HIT_SOLAR",
                move_type="Grass", move_category="Physical", move_power=125, makes_contact=True,
                move_ability_flags=["slicingMove"],
                atk_types=["Grass"], atk_ability="Sharpness", atk_ability_id=292,
                atk_raw=130, def_raw=100, def_types=["Normal"],
                weather="Sand", weather_word=0x20,
            ),
            "expectedRolls": ref_ordinary_rolls(
                level=50, bp=125, atk=130, dfn=100, stab=True, bp_mods_half_up=(2048, 6144)
            ),
            "expectedScope": "Damaging-turn hit preview (excludes charge turn; halves BP in Rain, Sandstorm, Hail, Snow, or Fog).",
        },
        {
            "id": "w3-solar-beam-rain-utility-umbrella-not-halved",
            "family": "FIXED_SINGLE_HIT_SOLAR",
            "request": make_req(
                move_id=76, move_name="Solar Beam", move_effect="EFFECT_SOLAR_BEAM",
                move_family="FIXED_SINGLE_HIT_SOLAR",
                move_type="Grass", move_category="Special", move_power=120, makes_contact=False,
                atk_types=["Grass"], atk_raw=120, atk_item="Utility Umbrella",
                atk_hold_effect="HOLD_EFFECT_UTILITY_UMBRELLA",
                def_raw=100, def_types=["Normal"], weather="Rain", weather_word=0x1,
            ),
            "expectedRolls": ref_ordinary_rolls(level=50, bp=120, atk=120, dfn=100, stab=True),
            "expectedScope": "Damaging-turn hit preview (excludes charge turn; halves BP in Rain, Sandstorm, Hail, Snow, or Fog).",
        },
        {
            "id": "w3-solar-beam-sandstorm-utility-umbrella-still-halved",
            "family": "FIXED_SINGLE_HIT_SOLAR",
            "request": make_req(
                move_id=76, move_name="Solar Beam", move_effect="EFFECT_SOLAR_BEAM",
                move_family="FIXED_SINGLE_HIT_SOLAR",
                move_type="Grass", move_category="Special", move_power=120, makes_contact=False,
                atk_types=["Grass"], atk_raw=120, atk_item="Utility Umbrella",
                atk_hold_effect="HOLD_EFFECT_UTILITY_UMBRELLA",
                def_raw=100, def_types=["Normal"], weather="Sand", weather_word=0x20,
            ),
            "expectedRolls": ref_ordinary_rolls(
                level=50, bp=120, atk=120, dfn=100, stab=True, bp_mods_half_up=(2048,)
            ),
            "expectedScope": "Damaging-turn hit preview (excludes charge turn; halves BP in Rain, Sandstorm, Hail, Snow, or Fog).",
        },
        # --- 15. Wave 3: Charge previews ---
        {
            "id": "w3-meteor-beam-charge-preview-explicit-spa-caveat",
            "family": "FIXED_SINGLE_HIT_CHARGE_PREVIEW",
            "request": make_req(
                move_id=728, move_name="Meteor Beam", move_effect="EFFECT_TWO_TURNS_ATTACK",
                move_family="FIXED_SINGLE_HIT_CHARGE_PREVIEW",
                move_type="Rock", move_category="Special", move_power=120, makes_contact=False,
                atk_types=["Rock"], atk_raw=120, def_raw=100, def_types=["Normal"],
            ),
            "expectedRolls": ref_ordinary_rolls(level=50, bp=120, atk=120, dfn=100, stab=True),
            "expectedScope": "Damaging-turn preview at current stats; does not include the +1 Sp. Atk gained on the charge turn.",
        },
        {
            "id": "w3-sky-attack-sheer-force-140bp",
            "family": "FIXED_SINGLE_HIT_CHARGE_PREVIEW",
            "request": make_req(
                move_id=143, move_name="Sky Attack", move_effect="EFFECT_TWO_TURNS_ATTACK",
                move_family="FIXED_SINGLE_HIT_CHARGE_PREVIEW",
                move_type="Flying", move_category="Physical", move_power=140, makes_contact=False,
                sheer_force=None, unknown_sheer_force=True,
                atk_types=["Flying"], atk_ability="Sheer Force", atk_ability_id=125,
                atk_raw=120, def_raw=100, def_types=["Normal"],
            ),
            "expectedRolls": ref_ordinary_rolls(
                level=50, bp=140, atk=120, dfn=100, stab=True, bp_mods_half_up=(5325,)
            ),
        },
        {
            "id": "w3-skull-bash-130bp-no-sheer-force",
            "family": "FIXED_SINGLE_HIT_CHARGE_PREVIEW",
            "request": make_req(
                move_id=130, move_name="Skull Bash", move_effect="EFFECT_TWO_TURNS_ATTACK",
                move_family="FIXED_SINGLE_HIT_CHARGE_PREVIEW",
                move_type="Normal", move_category="Physical", move_power=130, makes_contact=True,
                sheer_force=None, unknown_sheer_force=True,
                atk_types=["Normal"], atk_ability="Sheer Force", atk_ability_id=125,
                atk_raw=120, def_raw=100, def_types=["Water"],
            ),
            "expectedRolls": ref_ordinary_rolls(level=50, bp=130, atk=120, dfn=100, stab=True),
        },
        # --- 16. Wave 3: Situational expansion ---
        {
            "id": "w3-revenge-doubled-120bp",
            "family": "FIXED_SINGLE_HIT_SITUATIONAL",
            "request": make_req(
                move_id=279, move_name="Revenge", move_effect="EFFECT_REVENGE",
                move_family="FIXED_SINGLE_HIT_SITUATIONAL",
                move_type="Fighting", move_category="Physical", move_power=60, makes_contact=True,
                effective_priority=-4, atk_types=["Fighting"], atk_raw=120, def_raw=100, def_types=["Water"],
                extra_move={"hnsRevengeDoubled": True},
            ),
            "expectedRolls": ref_ordinary_rolls(level=50, bp=120, atk=120, dfn=100, stab=True),
        },
        {
            "id": "w3-payback-base-50bp-technician",
            "family": "FIXED_SINGLE_HIT_SITUATIONAL",
            "request": make_req(
                move_id=371, move_name="Payback", move_effect="EFFECT_PAYBACK",
                move_family="FIXED_SINGLE_HIT_SITUATIONAL",
                move_type="Dark", move_category="Physical", move_power=50, makes_contact=True,
                atk_types=["Dark"], atk_ability="Technician", atk_ability_id=101,
                atk_raw=120, def_raw=100, def_types=["Water"],
            ),
            "expectedRolls": ref_ordinary_rolls(
                level=50, bp=50, atk=120, dfn=100, stab=True, bp_mods_half_up=(6144,)
            ),
        },
        {
            "id": "w3-fake-out-sheer-force-40bp",
            "family": "FIXED_SINGLE_HIT_SITUATIONAL",
            "request": make_req(
                move_id=252, move_name="Fake Out", move_effect="EFFECT_FIRST_TURN_ONLY",
                move_family="FIXED_SINGLE_HIT_SITUATIONAL",
                move_type="Normal", move_category="Physical", move_power=40, makes_contact=True,
                sheer_force=True, effective_priority=3,
                atk_types=["Normal"], atk_ability="Sheer Force", atk_ability_id=125,
                atk_raw=120, def_raw=100, def_types=["Water"],
                extra_move={"hnsUnknownContact": True},
            ),
            "expectedRolls": ref_ordinary_rolls(
                level=50, bp=40, atk=120, dfn=100, stab=True, bp_mods_half_up=(5325,)
            ),
        },
        {
            "id": "w3-first-impression-blocked-by-dazzling",
            "family": "FIXED_SINGLE_HIT_SITUATIONAL",
            "request": make_req(
                move_id=623, move_name="First Impression", move_effect="EFFECT_FIRST_TURN_ONLY",
                move_family="FIXED_SINGLE_HIT_SITUATIONAL",
                move_type="Bug", move_category="Physical", move_power=90, makes_contact=True,
                effective_priority=2, atk_types=["Bug"], atk_raw=120, def_raw=100,
                def_ability="Dazzling", def_ability_id=219, def_types=["Water"],
            ),
            "expectedRolls": [0] * 16,
            "expectedImmunityKind": "ability",
        },
        {
            "id": "w3-false-swipe-caps-at-defender-hp-minus-1",
            "family": "FIXED_SINGLE_HIT_SITUATIONAL",
            "request": make_req(
                move_id=206, move_name="False Swipe", move_effect="EFFECT_FALSE_SWIPE",
                move_family="FIXED_SINGLE_HIT_SITUATIONAL",
                move_type="Normal", move_category="Physical", move_power=40, makes_contact=True,
                atk_types=["Normal"], atk_raw=160, def_hp=10, def_max_hp=200, def_raw=80, def_types=["Water"],
            ),
            "expectedRolls": [9] * 16,
            "expectedScope": "Always leaves the target with at least 1 HP.",
        },
        # --- 17. Wave 3: Exact live-state formula moves ---
        {
            "id": "w3-freeze-dry-4x-vs-water-flying",
            "family": "FIXED_SINGLE_HIT_EXACT_FORMULA",
            "request": make_req(
                move_id=573, move_name="Freeze-Dry", move_effect="EFFECT_SUPER_EFFECTIVE_ON_ARG",
                move_family="FIXED_SINGLE_HIT_EXACT_FORMULA",
                move_type="Ice", move_category="Special", move_power=70, makes_contact=False,
                sheer_force=True, atk_types=["Ice"], atk_raw=120, def_raw=100,
                def_species="Gyarados", def_types=["Water", "Flying"],
            ),
            "expectedRolls": ref_ordinary_rolls(
                level=50, bp=70, atk=120, dfn=100, stab=True, effectiveness=4.0
            ),
        },
        {
            "id": "w3-stored-power-plus-6-boosts-140bp",
            "family": "FIXED_SINGLE_HIT_EXACT_FORMULA",
            "request": make_req(
                move_id=500, move_name="Stored Power", move_effect="EFFECT_STORED_POWER",
                move_family="FIXED_SINGLE_HIT_EXACT_FORMULA",
                move_type="Psychic", move_category="Special", move_power=20, makes_contact=False,
                atk_types=["Psychic"], atk_raw=120, atk_stages=[0, 0, 2, 2, 0, 2, 0, 0],
                def_raw=100, def_types=["Water"],
            ),
            "expectedRolls": ref_ordinary_rolls(level=50, bp=140, atk=120, dfn=100, stab=True),
        },
        {
            "id": "w3-power-trip-plus-2-boosts-60bp-technician",
            "family": "FIXED_SINGLE_HIT_EXACT_FORMULA",
            "request": make_req(
                move_id=644, move_name="Power Trip", move_effect="EFFECT_STORED_POWER",
                move_family="FIXED_SINGLE_HIT_EXACT_FORMULA",
                move_type="Dark", move_category="Physical", move_power=20, makes_contact=True,
                atk_types=["Dark"], atk_ability="Technician", atk_ability_id=101,
                atk_raw=120, atk_stages=[0, 0, 2, 0, 0, 0, 0, 0], def_raw=100, def_types=["Water"],
            ),
            "expectedRolls": ref_ordinary_rolls(
                level=50, bp=60, atk=120, dfn=100, stab=True, bp_mods_half_up=(6144,)
            ),
        },
        {
            "id": "w3-synchronoise-no-shared-type-zero",
            "family": "FIXED_SINGLE_HIT_EXACT_FORMULA",
            "request": make_req(
                move_id=485, move_name="Synchronoise", move_effect="EFFECT_SYNCHRONOISE",
                move_family="FIXED_SINGLE_HIT_EXACT_FORMULA",
                move_type="Psychic", move_category="Special", move_power=120, makes_contact=False,
                atk_types=["Psychic"], atk_raw=120, def_raw=100, def_types=["Water"],
            ),
            "expectedRolls": [0] * 16,
            "expectedImmunityKind": "move",
        },
        {
            "id": "w3-synchronoise-shared-type-120bp",
            "family": "FIXED_SINGLE_HIT_EXACT_FORMULA",
            "request": make_req(
                move_id=485, move_name="Synchronoise", move_effect="EFFECT_SYNCHRONOISE",
                move_family="FIXED_SINGLE_HIT_EXACT_FORMULA",
                move_type="Psychic", move_category="Special", move_power=120, makes_contact=False,
                atk_types=["Water", "Psychic"], atk_raw=120, def_raw=100, def_types=["Water"],
            ),
            "expectedRolls": ref_ordinary_rolls(level=50, bp=120, atk=120, dfn=100, stab=True),
        },
        {
            "id": "w3-synchronoise-typeless-mystery-does-not-match",
            "family": "FIXED_SINGLE_HIT_EXACT_FORMULA",
            "request": make_req(
                move_id=485, move_name="Synchronoise", move_effect="EFFECT_SYNCHRONOISE",
                move_family="FIXED_SINGLE_HIT_EXACT_FORMULA",
                move_type="Psychic", move_category="Special", move_power=120, makes_contact=False,
                atk_types=["???"], atk_raw=120, def_raw=100, def_types=["???"],
            ),
            "expectedRolls": [0] * 16,
            "expectedImmunityKind": "move",
        },
        {
            "id": "w3-endeavor-exact-hp-delta-120",
            "family": "FIXED_SINGLE_HIT_EXACT_FORMULA",
            "request": make_req(
                move_id=283, move_name="Endeavor", move_effect="EFFECT_ENDEAVOR",
                move_family="FIXED_SINGLE_HIT_EXACT_FORMULA",
                move_type="Normal", move_category="Physical", move_power=1, makes_contact=True,
                atk_hp=50, atk_max_hp=200, def_hp=170, def_max_hp=200, def_types=["Water"],
            ),
            "expectedRolls": [120] * 16,
        },
        {
            "id": "w3-endeavor-ghost-immune",
            "family": "FIXED_SINGLE_HIT_EXACT_FORMULA",
            "request": make_req(
                move_id=283, move_name="Endeavor", move_effect="EFFECT_ENDEAVOR",
                move_family="FIXED_SINGLE_HIT_EXACT_FORMULA",
                move_type="Normal", move_category="Physical", move_power=1, makes_contact=True,
                atk_hp=50, atk_max_hp=200, def_hp=170, def_max_hp=200,
                def_species="Gengar", def_types=["Ghost", "Poison"],
            ),
            "expectedRolls": [0] * 16,
            "expectedImmunityKind": "type",
        },
    ]

    # Fail-closed negative controls: missing live HP, Doubles, semi-invulnerable, forged metadata
    missing_atk_hp = make_req(
        move_id=175, move_name="Flail", move_effect="EFFECT_FLAIL",
        move_family="FIXED_SINGLE_HIT_HP_SCALED",
        move_type="Normal", move_category="Physical", move_power=1, makes_contact=True,
    )
    del missing_atk_hp["attacker"]["hp"]

    missing_def_hp = make_req(
        move_id=162, move_name="Super Fang", move_effect="EFFECT_FIXED_PERCENT_DAMAGE",
        move_family="FIXED_SINGLE_HIT_FIXED_DAMAGE",
        move_type="Normal", move_category="Physical", move_power=1, makes_contact=True,
    )
    del missing_def_hp["defender"]["hpAtHit"]

    doubles_seismic = make_req(
        move_id=69, move_name="Seismic Toss", move_effect="EFFECT_LEVEL_DAMAGE",
        move_family="FIXED_SINGLE_HIT_FIXED_DAMAGE",
        move_type="Fighting", move_category="Physical", move_power=1, makes_contact=True,
        game_type="Doubles",
    )

    semi_pursuit = make_req(
        move_id=228, move_name="Pursuit", move_effect="EFFECT_PURSUIT",
        move_family="FIXED_SINGLE_HIT_SITUATIONAL",
        move_type="Dark", move_category="Physical", move_power=40, makes_contact=True,
        def_semi=1,
    )

    forged_mortal_spin = make_req(
        move_id=794, move_name="Mortal Spin", move_effect="EFFECT_RAPID_SPIN",
        move_family="FIXED_SINGLE_HIT_RAPID_SPIN",
        move_type="Poison", move_category="Physical", move_power=30,
        makes_contact=True, sheer_force=True,
    )

    low_kick_no_species = make_req(
        move_id=67, move_name="Low Kick", move_effect="EFFECT_LOW_KICK",
        move_family="FIXED_SINGLE_HIT_WEIGHT_SCALED",
        move_type="Fighting", move_category="Physical", move_power=1, makes_contact=True,
    )

    low_kick_zero_weight = make_req(
        move_id=67, move_name="Low Kick", move_effect="EFFECT_LOW_KICK",
        move_family="FIXED_SINGLE_HIT_WEIGHT_SCALED",
        move_type="Fighting", move_category="Physical", move_power=1, makes_contact=True,
        def_species_id=1229,
    )

    low_kick_autotomize = make_req(
        move_id=67, move_name="Low Kick", move_effect="EFFECT_LOW_KICK",
        move_family="FIXED_SINGLE_HIT_WEIGHT_SCALED",
        move_type="Fighting", move_category="Physical", move_power=1, makes_contact=True,
        def_species_id=143, extra_defender={"hnsAutotomizeCount": 1},
    )

    low_kick_unknown_float_stone = make_req(
        move_id=67, move_name="Low Kick", move_effect="EFFECT_LOW_KICK",
        move_family="FIXED_SINGLE_HIT_WEIGHT_SCALED",
        move_type="Fighting", move_category="Physical", move_power=1, makes_contact=True,
        def_species_id=143, def_item="Float Stone",
        extra_defender={"hnsHoldEffectState": "UNKNOWN", "hnsEffectiveItemId": 495},
    )

    heavy_slam_no_attacker_species = make_req(
        move_id=484, move_name="Heavy Slam", move_effect="EFFECT_HEAT_CRASH",
        move_family="FIXED_SINGLE_HIT_WEIGHT_SCALED",
        move_type="Steel", move_category="Physical", move_power=1, makes_contact=True,
        def_species_id=25,
    )

    doubles_psyshock = make_req(
        move_id=473, move_name="Psyshock", move_effect="EFFECT_PSYSHOCK",
        move_family="FIXED_SINGLE_HIT_PSYSHOCK",
        move_type="Psychic", move_category="Special", move_power=80, makes_contact=False,
        game_type="Doubles",
    )

    secret_sword_missing_slicing = make_req(
        move_id=548, move_name="Secret Sword", move_effect="EFFECT_PSYSHOCK",
        move_family="FIXED_SINGLE_HIT_PSYSHOCK",
        move_type="Fighting", move_category="Special", move_power=85, makes_contact=False,
        move_ability_flags=[],
    )

    body_press_wrong_id_776 = make_req(
        move_id=776, move_name="Body Press", move_effect="EFFECT_BODY_PRESS",
        move_family="FIXED_SINGLE_HIT_CROSS_STAT_ATTACK",
        move_type="Fighting", move_category="Physical", move_power=80, makes_contact=True,
    )

    wring_out_missing_def_hp = make_req(
        move_id=378, move_name="Wring Out", move_effect="EFFECT_POWER_BASED_ON_TARGET_HP",
        move_family="FIXED_SINGLE_HIT_TARGET_HP_SCALED",
        move_type="Normal", move_category="Special", move_power=120, makes_contact=True,
    )
    del wring_out_missing_def_hp["defender"]["hpAtHit"]

    endeavor_missing_atk_hp = make_req(
        move_id=283, move_name="Endeavor", move_effect="EFFECT_ENDEAVOR",
        move_family="FIXED_SINGLE_HIT_EXACT_FORMULA",
        move_type="Normal", move_category="Physical", move_power=1, makes_contact=True,
    )
    del endeavor_missing_atk_hp["attacker"]["hp"]

    stored_power_missing_stages = make_req(
        move_id=500, move_name="Stored Power", move_effect="EFFECT_STORED_POWER",
        move_family="FIXED_SINGLE_HIT_EXACT_FORMULA",
        move_type="Psychic", move_category="Special", move_power=20, makes_contact=False,
    )
    del stored_power_missing_stages["attacker"]["statStages"]

    false_swipe_missing_def_hp = make_req(
        move_id=206, move_name="False Swipe", move_effect="EFFECT_FALSE_SWIPE",
        move_family="FIXED_SINGLE_HIT_SITUATIONAL",
        move_type="Normal", move_category="Physical", move_power=40, makes_contact=True,
    )
    del false_swipe_missing_def_hp["defender"]["hpAtHit"]

    facade_invalid_status = make_req(
        move_id=263, move_name="Facade", move_effect="EFFECT_FACADE",
        move_family="FIXED_SINGLE_HIT_FACADE",
        move_type="Normal", move_category="Physical", move_power=70, makes_contact=True,
        atk_status1=0x4000,
    )

    facade_sleep_status = make_req(
        move_id=263, move_name="Facade", move_effect="EFFECT_FACADE",
        move_family="FIXED_SINGLE_HIT_FACADE",
        move_type="Normal", move_category="Physical", move_power=70, makes_contact=True,
        atk_status1=0x1,
    )

    facade_freeze_status = make_req(
        move_id=263, move_name="Facade", move_effect="EFFECT_FACADE",
        move_family="FIXED_SINGLE_HIT_FACADE",
        move_type="Normal", move_category="Physical", move_power=70, makes_contact=True,
        atk_status1=0x20,
    )

    chip_away_doubles = make_req(
        move_id=498, move_name="Chip Away", move_effect="EFFECT_HIT",
        move_family="FIXED_SINGLE_HIT_IGNORE_DEF_STAGES",
        move_type="Normal", move_category="Physical", move_power=70, makes_contact=True,
        game_type="Doubles",
    )

    body_slam_missing_minimize = make_req(
        move_id=34, move_name="Body Slam", move_effect="EFFECT_HIT", move_family=None,
        move_type="Normal", move_category="Physical", move_power=85, makes_contact=True,
        sheer_force=True, is_ordinary=True,
    )
    del body_slam_missing_minimize["defender"]["hnsMinimize"]

    heavy_slam_missing_minimize = make_req(
        move_id=484, move_name="Heavy Slam", move_effect="EFFECT_HEAT_CRASH",
        move_family="FIXED_SINGLE_HIT_WEIGHT_SCALED",
        move_type="Steel", move_category="Physical", move_power=1, makes_contact=True,
        atk_species_id=143, def_species_id=25,
    )
    del heavy_slam_missing_minimize["defender"]["hnsMinimize"]

    low_kick_missing_autotomize = make_req(
        move_id=67, move_name="Low Kick", move_effect="EFFECT_LOW_KICK",
        move_family="FIXED_SINGLE_HIT_WEIGHT_SCALED",
        move_type="Fighting", move_category="Physical", move_power=1, makes_contact=True,
        def_species_id=143,
    )
    del low_kick_missing_autotomize["defender"]["hnsAutotomizeCount"]

    wring_out_forged_bp = make_req(
        move_id=378, move_name="Wring Out", move_effect="EFFECT_POWER_BASED_ON_TARGET_HP",
        move_family="FIXED_SINGLE_HIT_TARGET_HP_SCALED",
        move_type="Normal", move_category="Special", move_power=80, makes_contact=True,
    )

    negative = [
        {"id": "fail-flail-missing-attacker-hp", "request": missing_atk_hp},
        {"id": "fail-super-fang-missing-defender-hp", "request": missing_def_hp},
        {"id": "fail-seismic-toss-doubles", "request": doubles_seismic},
        {"id": "fail-pursuit-semi-invulnerable", "request": semi_pursuit},
        {"id": "fail-mortal-spin-wrong-family", "request": forged_mortal_spin},
        {"id": "fail-low-kick-missing-defender-species-id", "request": low_kick_no_species},
        {"id": "fail-low-kick-zero-weight-species", "request": low_kick_zero_weight},
        {"id": "fail-low-kick-autotomize-active", "request": low_kick_autotomize},
        {"id": "fail-low-kick-missing-autotomize-count", "request": low_kick_missing_autotomize},
        {"id": "fail-low-kick-float-stone-unknown-hold-state", "request": low_kick_unknown_float_stone},
        {"id": "fail-heavy-slam-missing-attacker-species-id", "request": heavy_slam_no_attacker_species},
        {"id": "fail-heavy-slam-missing-hns-minimize", "request": heavy_slam_missing_minimize},
        {"id": "fail-body-slam-missing-hns-minimize", "request": body_slam_missing_minimize},
        {"id": "fail-psyshock-doubles", "request": doubles_psyshock},
        {"id": "fail-secret-sword-missing-slicing-flag", "request": secret_sword_missing_slicing},
        {"id": "fail-body-press-wrong-move-id-776", "request": body_press_wrong_id_776},
        {"id": "fail-wring-out-missing-defender-hp", "request": wring_out_missing_def_hp},
        {"id": "fail-wring-out-forged-bp", "request": wring_out_forged_bp},
        {"id": "fail-endeavor-missing-attacker-hp", "request": endeavor_missing_atk_hp},
        {"id": "fail-stored-power-missing-stages", "request": stored_power_missing_stages},
        {"id": "fail-false-swipe-missing-defender-hp", "request": false_swipe_missing_def_hp},
        {"id": "fail-facade-invalid-status-word", "request": facade_invalid_status},
        {"id": "fail-facade-sleep-status", "request": facade_sleep_status},
        {"id": "fail-facade-freeze-status", "request": facade_freeze_status},
        {"id": "fail-chip-away-doubles", "request": chip_away_doubles},
    ]

    return {
        "schemaVersion": 1,
        "pinnedCommit": PINNED_COMMIT,
        "admittedMoveIds": [
            13, 26, 49, 67, 69, 76, 82, 101, 130, 136, 143, 162, 175, 179, 206, 228,
            239, 252, 253, 263, 279, 283, 284, 323, 327, 371, 372, 378, 387, 389,
            419, 447, 462, 473, 479, 484, 485, 492, 498, 500, 509, 525, 535, 540,
            542, 548, 565, 573, 610, 623, 626, 632, 644, 704, 728, 758, 773, 794, 844,
        ],
        "deferredIncomingDamageMoveIds": [68, 243, 368],
        "positiveVectors": positive,
        "negativeVectors": negative,
    }


def run_js(request: dict) -> dict:
    proc = subprocess.run(
        ["node", str(RUNNER_PATH), str(BUNDLE_PATH)],
        input=json.dumps(request),
        text=True,
        capture_output=True,
        check=True,
    )
    return json.loads(proc.stdout)


def verify_artifact(doc: dict | None = None) -> tuple[int, int]:
    expected = build_scenarios()
    if doc is None:
        doc = json.loads(EVIDENCE_PATH.read_text())
    if doc != expected:
        raise AssertionError("post-beta-evidence.json is stale relative to post_beta_evidence.py")

    for vec in doc["positiveVectors"]:
        resp = run_js(vec["request"])
        if not resp.get("success"):
            raise AssertionError(f"{vec['id']}: JS returned failure: {resp}")
        got = resp["damage"]
        if got != vec["expectedRolls"]:
            raise AssertionError(f"{vec['id']}: expected {vec['expectedRolls']}, got {got}")
        if "expectedScope" in vec and resp.get("damageScope") != vec["expectedScope"]:
            raise AssertionError(
                f"{vec['id']}: expected damageScope={vec['expectedScope']!r}, got {resp.get('damageScope')!r}"
            )
        if "expectedImmunityKind" in vec:
            cause = resp.get("immunityCause") or {}
            if cause.get("kind") != vec["expectedImmunityKind"]:
                raise AssertionError(
                    f"{vec['id']}: expected immunity kind {vec['expectedImmunityKind']!r}, got {cause!r}"
                )

    for vec in doc["negativeVectors"]:
        resp = run_js(vec["request"])
        if resp.get("success"):
            raise AssertionError(f"{vec['id']}: expected fail-closed refusal, got success: {resp}")

    return len(doc["positiveVectors"]), len(doc["negativeVectors"])


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("command", choices=["write", "check"])
    args = parser.parse_args()
    doc = build_scenarios()
    if args.command == "write":
        EVIDENCE_PATH.write_text(json.dumps(doc, indent=2, sort_keys=True) + "\n")
        pos, neg = verify_artifact(doc)
        print(f"Wrote and verified post-beta-evidence.json ({pos} positive, {neg} negative vectors)")
    else:
        pos, neg = verify_artifact()
        print(f"Verified post-beta-evidence.json ({pos} positive, {neg} negative vectors)")


if __name__ == "__main__":
    main()
