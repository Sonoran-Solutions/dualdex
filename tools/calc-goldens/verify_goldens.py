#!/usr/bin/env python3
"""Generate / verify the vanilla FireRed+Emerald Generation III golden matrix.

The committed fixture file ``vanilla_gen3_goldens.json`` is the single
machine-readable source of truth shared by:

  * the independent oracle           (``gen3_reference.py``, this verifier),
  * the shipped-engine host suite    (``native/tests/test_js_calc.c``), and
  * the production-boundary tests    (``CalcVanillaGoldenBoundaryTest.kt``).

Each fixture records game/profile identity, exact ROM SHA-256s, pinned oracle
commits, the exact engine request, and the expected 16-roll damage vector, so a
reviewer can reproduce every number without running the app.

``vanilla_gen3_authority_goldens.json`` holds the badge boost and Doubles references that only the
Kotlin authority tests read (``VanillaGen3BadgeBoostTest``, ``VanillaGen3DoublesAuthorityTest``).

Usage:
    python3 tools/calc-goldens/verify_goldens.py            # verify (CI)
    python3 tools/calc-goldens/verify_goldens.py --emit     # regenerate
"""

from __future__ import annotations

import argparse
import json
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import gen3_reference  # noqa: E402

FIXTURE_PATH = os.path.join(os.path.dirname(os.path.abspath(__file__)),
                            "vanilla_gen3_goldens.json")
# Badge and Doubles authority references live apart from FIXTURE_PATH: the committed live-ROM evidence
# in tools/vanilla-runtime-probe pins that file's SHA-256, so it must not change for unrelated vectors.
AUTHORITY_PATH = os.path.join(os.path.dirname(FIXTURE_PATH), "vanilla_gen3_authority_goldens.json")
MOVE_TARGETS_PATH = os.path.join(os.path.dirname(FIXTURE_PATH), "gen3_move_targets.json")

# Pinned decompilation revisions the oracle arithmetic was read from.
POKEEMERALD_COMMIT = "5eff78649e7170a877b961ef0b3da13b81a16038"
POKEFIRERED_COMMIT = "c75f352304d529f6ba92d4f74b9cf8b5c3810788"
POKERUBY_COMMIT = "5784633ce4ef7ade1a7f2d2d0c288e3d5e6cdd7f"

# Genuine SHA-256 digests of the exact supported dumps, authenticated by the
# No-Intro DAT-o-MATIC dump records whose SHA-1 values are the ones pret's own
# READMEs name for the builds it decompiles.
PROFILE_SHA256 = {
    "vanilla_firered": [
        # 1616 - Pokemon - FireRed Version (USA, Europe)  (pret pokefirered.gba)
        "3d0c79f1627022e18765766f6cb5ea067f6b5bf7dca115552189ad65a5c3a8ac",
        # 1672 - Pokemon - FireRed Version (USA, Europe) (Rev 1) (pret pokefirered_rev1.gba)
        "729041b940afe031302d630fdbe57c0c145f3f7b6d9b8eca5e98678d0ca4d059",
    ],
    "vanilla_emerald": [
        # 1961 - Pokemon - Emerald Version (USA, Europe)  (pret pokeemerald.gba)
        "a9dec84dfe7f62ab2220bafaef7479da0929d066ece16a6885f6226db19085af",
    ],
}

IVS_MAX = {"hp": 31, "atk": 31, "def": 31, "spa": 31, "spd": 31, "spe": 31}
EVS_ZERO = {"hp": 0, "atk": 0, "def": 0, "spa": 0, "spd": 0, "spe": 0}


def participant(species, **overrides):
    base = {
        "species": species,
        "level": 50,
        "nature": "Hardy",
        "item": None,
        "ability": None,
        "curHP": None,
        "status": None,
        "boosts": None,
        "ivs": dict(IVS_MAX),
        "evs": dict(EVS_ZERO),
    }
    base.update(overrides)
    return base


def fixture(fixture_id, covers, move, attacker=None, defender=None,
            game_type="Singles", weather=None, defender_side=None,
            provenance=""):
    attacker = attacker or participant("Machamp")
    defender = defender or participant("Snorlax")
    return {
        "id": fixture_id,
        "covers": covers,
        # Both bundled vanilla profiles are the same Generation III ruleset and
        # the same pinned content pack; the matrix is asserted against each of
        # them at the boundary, and the per-game distinction is identity/trust.
        "games": ["vanilla_firered", "vanilla_emerald"],
        "evidence": "SOURCE VERIFIED (oracle) + HOST VERIFIED (shipped engine)",
        "provenance": provenance,
        "input": {
            "attacker": attacker,
            "defender": defender,
            "move": {"name": move["name"], "isCrit": bool(move.get("isCrit", False))},
            "field": {
                "gameType": game_type,
                "weather": weather,
                "defenderSide": defender_side,
            },
        },
    }


def build_fixtures():
    fighters = (
        "Machamp (Hardy L50, 31 IV / 0 EV, Atk 150 / SpA 85) vs "
        "Snorlax (Hardy L50, 31 IV / 0 EV, Def 85 / SpD 130, HP 235)"
    )
    return [
        fixture(
            "vg3_a_neutral_physical",
            ["A neutral physical (no STAB, no field)"],
            {"name": "Rock Slide"},
            provenance=(
                "Gen III base damage; Rock is physical by type; Rock vs Normal is 1.0; "
                "Machamp is not a Rock type, so there is no STAB. " + fighters),
        ),
        fixture(
            "vg3_b_neutral_special_type_split",
            ["B neutral special (Gen III type-based category)"],
            {"name": "Crunch"},
            provenance=(
                "Dark is a SPECIAL type in Gen III, so SpA/SpD are used even though "
                "Machamp is a physical attacker. This fails if the pipeline reads a "
                "modern per-move category instead of the generation's partition. " + fighters),
        ),
        fixture(
            "vg3_c_stab_and_type_effectiveness",
            ["C STAB + type effectiveness"],
            {"name": "Karate Chop"},
            provenance=(
                "Fighting is physical; Machamp's Fighting STAB is x1.5 floored, then "
                "Fighting vs Normal x2 floored. Both materially change the result. " + fighters),
        ),
        fixture(
            "vg3_d_critical_hit",
            ["D critical hit x2"],
            {"name": "Rock Slide", "isCrit": True},
            provenance=(
                "Gen III critical multiplier is x2 (gCritMultiplier == 2). A drift to "
                "the modern x1.5 would understate the vector. " + fighters),
        ),
        fixture(
            "vg3_d_crit_ignores_negative_attack_and_positive_defense",
            ["D critical hit ignores unfavourable stat stages"],
            {"name": "Rock Slide", "isCrit": True},
            attacker=participant("Machamp", boosts={"atk": -2, "def": 0, "spa": 0, "spd": 0, "spe": 0}),
            defender=participant("Snorlax", boosts={"atk": 0, "def": 2, "spa": 0, "spd": 0, "spe": 0}),
            provenance=(
                "On a critical hit the engine ignores the attacker's NEGATIVE stages "
                "and the defender's POSITIVE stages, so the vector equals the neutral "
                "critical fixture. " + fighters),
        ),
        fixture(
            "vg3_e_screen_reflect_singles",
            ["E Reflect (Singles x1/2)"],
            {"name": "Strength"},
            defender_side={"isReflect": True, "isLightScreen": False},
            provenance=(
                "Singles Reflect halves the physical base damage before +2. " + fighters),
        ),
        fixture(
            "vg3_e_screen_light_screen_singles",
            ["E Light Screen (Singles x1/2)"],
            {"name": "Hydro Pump"},
            defender_side={"isReflect": False, "isLightScreen": True},
            provenance=(
                "Singles Light Screen halves the special base damage before +2. " + fighters),
        ),
        # The Doubles spread reduction is NOT in this matrix any more: the cartridge applies it
        # only while both opposing battlers are present
        # (`CountAliveMonsInBattle(BATTLE_ALIVE_DEF_SIDE) == 2`), and a vanilla request carries no
        # target-presence operand, so the shape is refused rather than published. Both of its
        # target-presence states are recorded in `cartridgeReferences` instead.
        fixture(
            "vg3_e_doubles_single_target_unreduced",
            ["E Doubles single-target move is NOT reduced (the reachable Doubles geometry)"],
            {"name": "Strength"},
            game_type="Doubles",
            provenance=(
                "The only Doubles geometry left on the verified surface: a single-target move "
                "with no screen. Strength is not a spread move, so the format does not change its "
                "damage and the vector equals the Singles one (62 -> +2 = 64); this fixture fails "
                "if a future change ever starts applying a format-based reduction to a move the "
                "games never reduce. " + fighters),
        ),
        fixture(
            "vg3_f_weather_rain_halves_fire",
            ["F Rain x1/2 on Fire"],
            {"name": "Flamethrower"},
            weather="Rain",
            provenance=(
                "Rain halves a Fire move's base damage before +2. " + fighters),
        ),
        fixture(
            "vg3_f_weather_sun_boosts_fire",
            ["F Sun x1.5 on Fire"],
            {"name": "Flamethrower"},
            weather="Sun",
            provenance=(
                "Sun multiplies a Fire move's base damage by 1.5 (floored) before +2. " + fighters),
        ),
        fixture(
            "vg3_g_burn_guts_boosts_attack",
            ["G burn + Guts x1.5 attack, no burn halving"],
            {"name": "Rock Slide"},
            attacker=participant("Machamp", status="brn", ability="Guts"),
            provenance=(
                "Guts skips the burn halving and multiplies attack by 1.5 (floored) in "
                "the stat step, so the vector is higher than the unburned neutral case. "
                "The ability is explicit: an omitted ability is the engine's species "
                "default (Machamp's is Guts), so a burn fixture must state it. " + fighters),
        ),
        fixture(
            "vg3_h_stat_stage_attack_plus_two",
            ["H non-neutral stat stage (+2 Atk)"],
            {"name": "Rock Slide"},
            attacker=participant("Machamp", boosts={"atk": 2, "def": 0, "spa": 0, "spd": 0, "spe": 0}),
            provenance=(
                "Gen III +2 Attack uses gStatStageRatios {20,10}, i.e. x2 floored, before "
                "the base formula. This is the positive-stage branch. " + fighters),
        ),
    ]


def serialise_request(request_input):
    """Mirror ``buildCalcRequestJson`` for the fields the matrix uses."""
    def mon(p):
        out = {"species": p["species"], "level": p["level"]}
        for key in ("item", "nature", "ability", "curHP", "status"):
            if p.get(key) is not None:
                out[key] = p[key]
        if p.get("ivs") is not None:
            out["ivs"] = {k: p["ivs"][k] for k in ("hp", "atk", "def", "spa", "spd", "spe")}
        if p.get("evs") is not None:
            out["evs"] = {k: p["evs"][k] for k in ("hp", "atk", "def", "spa", "spd", "spe")}
        if p.get("boosts") is not None:
            out["boosts"] = {k: p["boosts"][k] for k in ("atk", "def", "spa", "spd", "spe")}
        return out

    field = {"gameType": request_input["field"].get("gameType", "Singles")}
    if request_input["field"].get("weather") is not None:
        field["weather"] = request_input["field"]["weather"]
    if request_input["field"].get("terrain") is not None:
        field["terrain"] = request_input["field"]["terrain"]
    side = request_input["field"].get("defenderSide")
    if side is not None:
        encoded = {}
        if side.get("isReflect"):
            encoded["isReflect"] = True
        if side.get("isLightScreen"):
            encoded["isLightScreen"] = True
        field["defenderSide"] = encoded

    return json.dumps({
        "gen": 3,
        "attacker": mon(request_input["attacker"]),
        "defender": mon(request_input["defender"]),
        "move": {"name": request_input["move"]["name"],
                 "isCrit": bool(request_input["move"].get("isCrit", False))},
        "field": field,
    }, separators=(",", ":"))


def build_cartridge_references():
    """Source-exact Doubles goldens that are deliberately NOT part of the engine matrix.

    Two format-dependent cartridge branches are covered here, both of which the shipped
    `@smogon/calc` 0.11.0 pipeline expresses differently and which the production gate therefore
    refuses:

      * the **screen** branch — `2 * (damage / 3)` on the pre-roll value while both defending
        battlers are present, `damage / 2` otherwise
        (`CalcLimitation.VANILLA_DOUBLES_SCREEN_NOT_MODELLED`);
      * the **spread** branch — `damage /= 2` while both defending battlers are present, and *no*
        reduction at all against a single remaining foe
        (`CalcLimitation.VANILLA_DOUBLES_SPREAD_NOT_MODELLED`).

    Each branch is recorded in both of its target-presence states, so the operand that the request
    shape cannot carry is visible in the committed data rather than only in prose. They are
    committed so the facts that keep the gates honest are machine-checked: the cartridge vector
    differs from the pipeline's, and it changes with the target-presence operand.
    """
    fighters = (
        "Machamp (Hardy L50, 31 IV / 0 EV, Atk 150) vs "
        "Snorlax (Hardy L50, 31 IV / 0 EV, Def 85, HP 235)"
    )
    screen_anchor = (
        "pret/pokefirered src/pokemon.c:2547 (CalculateBaseDamage, Reflect branch) and :2598 "
        "(Light Screen branch); identical text at pret/pokeemerald src/pokemon.c:3270 and :3321"
    )
    spread_anchor = (
        "pret/pokefirered src/pokemon.c:2553 (physical) and :2604 (special): "
        "`if ((gBattleTypeFlags & BATTLE_TYPE_DOUBLE) && gBattleMoves[move].target == "
        "MOVE_TARGET_BOTH && CountAliveMonsInBattle(BATTLE_ALIVE_DEF_SIDE) == 2) damage /= 2;`; "
        "identical text at pret/pokeemerald src/pokemon.c:3276 and :3327"
    )

    cases = [
        {
            "id": "cartridge_doubles_reflect_both_defenders_present",
            "move": "Strength",
            "defender_side": {"isReflect": True},
            "both_present": True,
            "refused_by": "CalcLimitation.VANILLA_DOUBLES_SCREEN_NOT_MODELLED",
            "anchor": screen_anchor,
            "covers": "Doubles Reflect cartridge arithmetic (outside the VERIFIED surface)",
            "provenance": (
                "Reflect in a Doubles battle with both defending battlers present: "
                "CalculateBaseDamage runs `damage = 2 * (damage / 3)` on the pre-roll value, so "
                "2 * floor(62/3) = 40 and the post-+2 value is 42. " + fighters
            ),
        },
        {
            "id": "cartridge_doubles_reflect_one_defender_present",
            "move": "Strength",
            "defender_side": {"isReflect": True},
            "both_present": False,
            "refused_by": "CalcLimitation.VANILLA_DOUBLES_SCREEN_NOT_MODELLED",
            "anchor": screen_anchor,
            "covers": "Doubles Reflect cartridge arithmetic (outside the VERIFIED surface)",
            "provenance": (
                "The same Reflect with only one defending battler present falls back to "
                "`damage /= 2`, so floor(62/2) = 31 and the post-+2 value is 33: the format label "
                "alone cannot select the branch. " + fighters
            ),
        },
        {
            "id": "cartridge_doubles_spread_both_defenders_present",
            "move": "Rock Slide",
            "defender_side": None,
            "both_present": True,
            "refused_by": "CalcLimitation.VANILLA_DOUBLES_SPREAD_NOT_MODELLED",
            "anchor": spread_anchor,
            "covers": "Doubles spread reduction cartridge arithmetic (outside the VERIFIED surface)",
            "provenance": (
                "Rock Slide targets both opposing battlers, and with both of them present the "
                "cartridge halves the pre-roll damage (floor(58/2) = 29 -> +2 = 31) before the "
                "85-100 roll. " + fighters
            ),
        },
        {
            "id": "cartridge_doubles_spread_one_defender_present",
            "move": "Rock Slide",
            "defender_side": None,
            "both_present": False,
            "refused_by": "CalcLimitation.VANILLA_DOUBLES_SPREAD_NOT_MODELLED",
            "anchor": spread_anchor,
            "covers": "Doubles spread reduction cartridge arithmetic (outside the VERIFIED surface)",
            "provenance": (
                "The same Rock Slide in a Doubles battle with only one opposing battler remaining "
                "is NOT reduced at all: the cartridge vector equals the Singles vector (58 -> +2 = "
                "60), while the shipped pipeline halves it whenever the format label says Doubles. "
                + fighters
            ),
        },
    ]

    references = []
    for case in cases:
        raw = {
            "attacker": participant("Machamp"),
            "defender": participant("Snorlax"),
            "move": {"name": case["move"]},
            "field": {
                "gameType": "Doubles",
                "weather": None,
                "defenderSide": case["defender_side"],
            },
        }
        result = gen3_reference.doubles_cartridge_rolls(raw, case["both_present"])
        references.append({
            "id": case["id"],
            "covers": [case["covers"]],
            "evidence": "SOURCE VERIFIED (pinned pret CalculateBaseDamage)",
            "sourceAnchor": case["anchor"],
            "refusedBy": case["refused_by"],
            "provenance": case["provenance"],
            "request": serialise_request(raw),
            "bothDefendersPresent": result["bothDefendersPresent"],
            "hasScreen": result["hasScreen"],
            "isSpread": result["isSpread"],
            "screenOperation": result["screenOperation"],
            "preRollDamage": result["preRollDamage"],
            "screenedPreRollDamage": result["screenedPreRollDamage"],
            "expected": {
                "damage": result["damage"],
                "minDamage": result["minDamage"],
                "maxDamage": result["maxDamage"],
                "moveType": result["moveType"],
                "moveCategory": result["moveCategory"],
                "movePower": result["movePower"],
            },
        })
    return references


def _expected(result):
    return {key: result[key] for key in ("damage", "minDamage", "maxDamage", "moveType",
                                         "moveCategory", "movePower")}


def _long_stats(stats):
    return {"attack": stats["atk"], "defense": stats["def"], "speed": stats["spe"],
            "spAttack": stats["spa"], "spDefense": stats["spd"]}


GAME_IDS = {"vanilla_emerald": 1, "vanilla_firered": 2, "vanilla_leafgreen": 3,
            "vanilla_ruby": 4, "vanilla_sapphire": 5}


def build_badge_references():
    """Source-exact badge boosts, asserted by ``VanillaGen3BadgeBoostTest``.

    ``boostedRawStats`` is the player battler after every boost the game grants in that battle.
    ``preBoostIsExact`` says whether feeding that value to a calculator which doubles Attack
    *afterwards* still gives the cartridge's result; it is false only for Huge/Pure Power truncation.
    """
    machamp = participant("Machamp")
    huge_exact = participant("Machamp", ability="Huge Power")
    huge_inexact = participant("Machamp", ability="Huge Power", evs={**EVS_ZERO, "atk": 44})
    cases = [
        # (id, game, mask, trainer battle, player's role, player's battler, move)
        *[(f"badge_{game.removeprefix('vanilla_')}_attack_trainer", game, 0x01, True, "attacker",
           machamp, "Rock Slide") for game in GAME_IDS],
        *[(f"badge_{game.removeprefix('vanilla_')}_attack_wild", game, 0x01, False, "attacker",
           machamp, "Rock Slide") for game in GAME_IDS],
        ("badge_emerald_special_attack", "vanilla_emerald", 0x40, True, "attacker", machamp, "Crunch"),
        ("badge_firered_defense", "vanilla_firered", 0x10, True, "defender",
         participant("Snorlax"), "Rock Slide"),
        ("badge_ruby_defense_wild_unboosted", "vanilla_ruby", 0x10, False, "defender",
         participant("Snorlax"), "Rock Slide"),
        ("badge_leafgreen_special_defense", "vanilla_leafgreen", 0x40, True, "defender",
         participant("Snorlax"), "Crunch"),
        ("badge_sapphire_all_badges", "vanilla_sapphire", 0xFF, True, "attacker", machamp, "Rock Slide"),
        ("badge_sapphire_all_badges_wild_speed_only", "vanilla_sapphire", 0xFF, False, "attacker",
         machamp, "Rock Slide"),
        ("badge_emerald_observed_badgeless", "vanilla_emerald", 0x00, True, "attacker", machamp,
         "Rock Slide"),
        ("badge_emerald_irrelevant_badges", "vanilla_emerald", 0xAA, True, "attacker", machamp,
         "Rock Slide"),
        ("badge_emerald_attack_critical", "vanilla_emerald", 0x01, True, "attacker", machamp,
         "Rock Slide", True),
        ("badge_emerald_attack_choice_band", "vanilla_emerald", 0x01, True, "attacker",
         participant("Machamp", item="Choice Band"), "Rock Slide"),
        ("badge_emerald_huge_power_same_truncation", "vanilla_emerald", 0x01, True, "attacker",
         huge_exact, "Rock Slide"),
        ("badge_emerald_huge_power_truncates_differently", "vanilla_emerald", 0x01, True, "attacker",
         huge_inexact, "Rock Slide"),
    ]

    references = []
    for case_id, game, mask, trainer, role, player, move, *crit in cases:
        attacker, defender = ((player, participant("Snorlax")) if role == "attacker"
                              else (participant("Machamp"), player))
        raw = {
            "attacker": attacker,
            "defender": defender,
            "move": {"name": move, "isCrit": bool(crit)},
            "field": {"gameType": "Singles", "weather": None, "defenderSide": None},
        }
        physical = gen3_reference.category_for_type(gen3_reference.MOVES[move][0]) == "Physical"
        used_stat = {("attacker", True): "atk", ("attacker", False): "spa",
                     ("defender", True): "def", ("defender", False): "spd"}[role, physical]
        boost = gen3_reference.badge_boosts_stat(game, mask, used_stat, trainer)
        stats = gen3_reference.raw_stats(player["species"], player["level"], player["ivs"], player["evs"])
        boosted = {
            stat: gen3_reference.badge_boosted(value)
            if stat != "hp" and gen3_reference.badge_boosts_stat(game, mask, stat, trainer) else value
            for stat, value in stats.items()
        }
        doubles_attack = physical and role == "attacker" and player["ability"] == "Huge Power"
        result = gen3_reference.calculate(
            raw,
            attacker_badge_boost=boost and role == "attacker",
            defender_badge_boost=boost and role == "defender",
        )
        references.append({
            "id": case_id,
            "game": game,
            "gameId": GAME_IDS[game],
            "badgeMask": mask,
            "battleKind": "TRAINER" if trainer else "WILD",
            "playerRole": role,
            "attackDoubledByAbility": doubles_attack,
            "rawStats": _long_stats(stats),
            "boostedRawStats": _long_stats(boosted),
            "preBoostIsExact": not (
                doubles_attack and boost
                and boosted["atk"] * 2 != gen3_reference.badge_boosted(stats["atk"] * 2)),
            "request": serialise_request(raw),
            "expected": _expected(result),
        })
    return references


def build_doubles_authority_references():
    """Source-exact Doubles vectors, each in both alive-defender states.

    Asserted by ``VanillaGen3DoublesAuthorityTest``. ``cartridgeReferences`` above stays the evidence
    for the two production gates; this wider matrix covers the moves that must *not* be halved, the
    combined screen and spread, and critical hits.
    """
    reflect = {"isReflect": True}
    light_screen = {"isLightScreen": True}
    # (id, move, defender side, critical, weather)
    cases = [
        ("rock_slide", "Rock Slide", None, False, None),
        ("rock_slide_reflect", "Rock Slide", reflect, False, None),
        ("rock_slide_critical", "Rock Slide", None, True, None),
        ("rock_slide_reflect_critical", "Rock Slide", reflect, True, None),
        ("surf", "Surf", None, False, None),
        ("surf_light_screen", "Surf", light_screen, False, None),
        ("surf_light_screen_rain", "Surf", light_screen, False, "Rain"),
        ("surf_ignores_reflect", "Surf", reflect, False, None),
        ("thunderbolt_light_screen", "Thunderbolt", light_screen, False, None),
        ("strength_reflect", "Strength", reflect, False, None),
        ("strength", "Strength", None, False, None),
        ("earthquake", "Earthquake", None, False, None),
        ("earthquake_reflect", "Earthquake", reflect, False, None),
        ("explosion", "Explosion", None, False, None),
    ]
    references = []
    for case_id, move, side, critical, weather in cases:
        for alive in (2, 1):
            raw = {
                "attacker": participant("Machamp"),
                "defender": participant("Snorlax"),
                "move": {"name": move, "isCrit": critical},
                "field": {"gameType": "Doubles", "weather": weather, "defenderSide": side},
            }
            result = gen3_reference.doubles_rolls(raw, alive)
            references.append({
                "id": f"doubles_{case_id}_{alive}_alive",
                "move": move,
                "aliveDefenderSideCount": alive,
                "screenActive": result["hasScreen"],
                "isCritical": critical,
                "isSpread": result["isSpread"],
                "preRollDamage": result["preRollDamage"],
                "reducedPreRollDamage": result["reducedPreRollDamage"],
                "request": serialise_request(raw),
                "expected": _expected(result),
            })
    return references


def build_document():
    fixtures = []
    for raw in build_fixtures():
        request_str = serialise_request(raw["input"])
        result = gen3_reference.calculate(json.loads(request_str))
        fixtures.append({
            **raw,
            "request": request_str,
            "expected": {
                "damage": result["damage"],
                "minDamage": result["minDamage"],
                "maxDamage": result["maxDamage"],
                "moveType": result["moveType"],
                "moveCategory": result["moveCategory"],
                "movePower": result["movePower"],
            },
        })

    return {
        "schema": "dualdex.vanilla_gen3_goldens.v1",
        "ruleset": "VANILLA_GEN3",
        "mechanicsGeneration": 3,
        "cartridgeReferences": build_cartridge_references(),
        "provenance": {
            "oracle": {
                "kind": "independent Generation III reference implementation",
                "path": "tools/calc-goldens/gen3_reference.py",
                "verified_by": "tools/calc-goldens/verify_goldens.py",
                "sources": [
                    {
                        "project": "pret/pokeemerald",
                        "commit": POKEEMERALD_COMMIT,
                        "use": "CalculateBaseDamage, gStatStageRatios, ApplyRandomDmgMultiplier, critical hits and STAB",
                    },
                    {
                        "project": "pret/pokefirered",
                        "commit": POKEFIRERED_COMMIT,
                        "use": "same Generation III arithmetic and constants as Emerald for every fixture",
                    },
                ],
            },
            "engine": {
                "bundle": "app/src/main/assets/calc_bundle.js",
                "library": "@smogon/calc 0.11.0",
                "hostSuite": "native/tests/test_js_calc.c",
            },
            "profiles": {
                profile_id: {
                    "sha256": hashes,
                    "dataPackId": "gen3_vanilla",
                }
                for profile_id, hashes in PROFILE_SHA256.items()
            },
        },
        "fixtures": fixtures,
    }


def build_authority_document():
    return {
        "schema": "dualdex.vanilla_gen3_authority_goldens.v1",
        "ruleset": "VANILLA_GEN3",
        "mechanicsGeneration": 3,
        "provenance": {
            "oracle": "tools/calc-goldens/gen3_reference.py",
            "sources": [
                {"project": "pret/pokeemerald", "commit": POKEEMERALD_COMMIT},
                {"project": "pret/pokefirered", "commit": POKEFIRERED_COMMIT},
                {"project": "pret/pokeruby", "commit": POKERUBY_COMMIT},
            ],
        },
        "badgeBoostReferences": build_badge_references(),
        "doublesAuthorityReferences": build_doubles_authority_references(),
    }


def _bundled_hashes(profile_id):
    repo_root = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
    path = os.path.join(repo_root, "app", "src", "main", "assets", "profiles",
                        f"{profile_id}.json")
    with open(path, encoding="utf-8") as handle:
        return json.load(handle).get("sha256Hashes", [])


AUTHORITY_SECTIONS = ("badgeBoostReferences", "doublesAuthorityReferences")


def _compare_authority_document(document, expected_doc):
    """Every top-level field and every reference of the committed document must be the generator's."""
    errors = [f"authority {key} != the generator's"
              for key in sorted((set(document) | set(expected_doc)) - set(AUTHORITY_SECTIONS))
              if key not in document or key not in expected_doc or document[key] != expected_doc[key]]
    for section in AUTHORITY_SECTIONS:
        # Checked on the lists: building the dictionaries below would silently drop a duplicate.
        for origin, source in (("committed", document), ("generated", expected_doc)):
            ids = [ref["id"] for ref in source.get(section, [])]
            duplicates = sorted({ref_id for ref_id in ids if ids.count(ref_id) > 1})
            if duplicates:
                errors.append(f"{section}: duplicate {origin} reference ids {duplicates}")
        committed = {ref["id"]: ref for ref in document.get(section, [])}
        expected = {ref["id"]: ref for ref in expected_doc[section]}
        if set(committed) != set(expected):
            errors.append(f"{section} ids differ: {sorted(set(expected) ^ set(committed))}")
        errors += [f"{section}/{ref_id}: committed reference != source-exact oracle"
                   for ref_id in set(committed) & set(expected)
                   if committed[ref_id] != expected[ref_id]]
    return errors


def _check_authority_comparison_detects_drift(expected_doc):
    """Mutation check: a changed, missing or extra field and a duplicated id must each be reported."""
    mutations = {"an undeclared field": {**expected_doc, "undeclared": None}}
    for key in expected_doc:
        mutations[f"missing {key}"] = {k: v for k, v in expected_doc.items() if k != key}
        if key not in AUTHORITY_SECTIONS:
            mutations[f"changed {key}"] = {**expected_doc, key: "drifted"}
    for section in AUTHORITY_SECTIONS:
        references = expected_doc[section]
        # The stale copy comes first, so a dictionary would keep only the correct one.
        stale = {**references[0], "expected": None}
        mutations[f"duplicate id in {section}"] = {**expected_doc, section: [stale, *references]}
    return [f"the authority comparison does not detect {name}"
            for name, document in mutations.items()
            if not _compare_authority_document(document, expected_doc)]


def _verify_authority_references(expected_doc, cartridge_references):
    """Exact comparison of the authority document, plus the facts that make it worth having."""
    with open(AUTHORITY_PATH, encoding="utf-8") as handle:
        document = json.load(handle)
    errors = _compare_authority_document(document, expected_doc)
    errors += _check_authority_comparison_detects_drift(expected_doc)

    badges = {ref["id"]: ref["expected"]["damage"] for ref in expected_doc["badgeBoostReferences"]}
    unboosted = badges["badge_emerald_observed_badgeless"]
    for game in ("emerald", "firered", "leafgreen", "ruby", "sapphire"):
        if badges[f"badge_{game}_attack_trainer"] == unboosted:
            errors.append(f"{game}: the Attack badge does not change a trainer battle's vector")
        wild_boosted = badges[f"badge_{game}_attack_wild"] != unboosted
        if wild_boosted != (game not in ("ruby", "sapphire")):
            errors.append(f"{game}: wrong wild-battle badge rule")

    # The two Doubles entry points must agree wherever both are defined, and a plain Doubles hit must
    # equal the Singles oracle.
    doubles = {ref["id"]: ref["expected"]["damage"]
               for ref in expected_doc["doublesAuthorityReferences"]}
    legacy = {ref["id"]: ref["expected"]["damage"] for ref in cartridge_references}
    for name, gate in (("strength_reflect", "reflect"), ("rock_slide", "spread")):
        for alive, state in ((2, "both_defenders"), (1, "one_defender")):
            if doubles[f"doubles_{name}_{alive}_alive"] != legacy[f"cartridge_doubles_{gate}_{state}_present"]:
                errors.append(f"doubles_{name}_{alive}_alive disagrees with cartridgeReferences")
    for ref in expected_doc["doublesAuthorityReferences"]:
        if ref["reducedPreRollDamage"] != ref["preRollDamage"]:
            continue
        singles = json.loads(ref["request"])
        singles["field"] = {"gameType": "Singles", "weather": singles["field"].get("weather")}
        if gen3_reference.calculate(singles)["damage"] != ref["expected"]["damage"]:
            errors.append(f"{ref['id']}: an unreduced Doubles hit must equal the Singles vector")
    if any(doubles[f"doubles_{move}_2_alive"] != doubles[f"doubles_{move}_1_alive"]
           for move in ("earthquake", "explosion", "strength")):
        errors.append("a move that is not MOVE_TARGET_BOTH must not depend on the alive count")

    # The oracle's hand-entered power and spread columns against the generated pinned table.
    with open(MOVE_TARGETS_PATH, encoding="utf-8") as handle:
        pinned = {move["name"]: move for move in json.load(handle)["moves"]}
    for name, (_, power, spread) in gen3_reference.MOVES.items():
        move = pinned.get(name.upper())
        if move is None or move["power"] != power or (move["target"] == "MOVE_TARGET_BOTH") != spread:
            errors.append(f"oracle move {name} ({power}, spread={spread}) != pinned table {move}")
    return errors


def verify():
    with open(FIXTURE_PATH, encoding="utf-8") as handle:
        document = json.load(handle)

    errors = []

    expected_doc = build_document()
    if document.get("schema") != expected_doc["schema"]:
        errors.append(f"schema mismatch: {document.get('schema')!r}")

    # Provenance hashes must be exactly the bundled profile hashes; a profile
    # edit that changes trust must fail this check rather than silently drift.
    for profile_id, hashes in PROFILE_SHA256.items():
        bundled = _bundled_hashes(profile_id)
        if bundled != hashes:
            errors.append(
                f"{profile_id}: bundled profile hashes {bundled} != fixture provenance {hashes}")

    committed = {fixture["id"]: fixture for fixture in document["fixtures"]}
    expected = {fixture["id"]: fixture for fixture in expected_doc["fixtures"]}
    if set(committed) != set(expected):
        errors.append(f"fixture ids differ: {sorted(set(expected) ^ set(committed))}")

    for fixture_id, expected_fixture in expected.items():
        actual_fixture = committed.get(fixture_id)
        if actual_fixture is None:
            continue
        if actual_fixture.get("request") != expected_fixture["request"]:
            errors.append(f"{fixture_id}: committed request does not match serializer output")
        actual_expected = actual_fixture.get("expected")
        if actual_expected != expected_fixture["expected"]:
            errors.append(
                f"{fixture_id}: golden {actual_expected} != independent oracle "
                f"{expected_fixture['expected']}")

    # Source-exact Doubles screen references (outside the engine matrix).
    committed_refs = {ref["id"]: ref for ref in document.get("cartridgeReferences", [])}
    expected_refs = {ref["id"]: ref for ref in expected_doc["cartridgeReferences"]}
    if set(committed_refs) != set(expected_refs):
        errors.append(
            f"cartridge reference ids differ: {sorted(set(expected_refs) ^ set(committed_refs))}")
    for reference_id, expected_ref in expected_refs.items():
        actual_ref = committed_refs.get(reference_id)
        if actual_ref is None:
            continue
        for key in ("request", "expected", "screenOperation", "preRollDamage",
                    "screenedPreRollDamage", "bothDefendersPresent", "hasScreen", "isSpread",
                    "refusedBy", "sourceAnchor"):
            if actual_ref.get(key) != expected_ref[key]:
                errors.append(
                    f"{reference_id}: committed {key} {actual_ref.get(key)!r} != source-exact "
                    f"oracle {expected_ref[key]!r}")

    # Every refused branch must be recorded in BOTH of its target-presence states, and the two
    # states must genuinely differ. That is the whole reason the production gates exist: if the
    # presence operand stopped changing the vector, a gate would be refusing a shape the pipeline
    # now reproduces, and this check forces the discussion instead of leaving it in prose.
    by_gate: dict[str, dict[bool, list[int]]] = {}
    for ref in expected_refs.values():
        by_gate.setdefault(ref["refusedBy"], {})[bool(ref["bothDefendersPresent"])] = ref["expected"]["damage"]
    if set(by_gate) != {
        "CalcLimitation.VANILLA_DOUBLES_SCREEN_NOT_MODELLED",
        "CalcLimitation.VANILLA_DOUBLES_SPREAD_NOT_MODELLED",
    }:
        errors.append(f"cartridge references cover unexpected gates: {sorted(by_gate)}")
    for gate, states in by_gate.items():
        if set(states) != {True, False}:
            errors.append(
                f"{gate}: references must cover both target-presence states, got {sorted(states)}")
            continue
        if states[True] == states[False]:
            errors.append(
                f"{gate}: the target-presence operand no longer changes the cartridge vector, so "
                "the gate is no longer justified by this evidence")

    # The spread branch must reduce by exactly the pre-roll halving in the both-present state and
    # not at all otherwise: both facts are what the vanilla Doubles spread gate rests on.
    spread = gen3_reference.doubles_cartridge_rolls(
        {
            "attacker": participant("Machamp"),
            "defender": participant("Snorlax"),
            "move": {"name": "Rock Slide"},
            "field": {"gameType": "Doubles", "weather": None, "defenderSide": None},
        },
        True,
    )
    spread_single = gen3_reference.doubles_cartridge_rolls(
        {
            "attacker": participant("Machamp"),
            "defender": participant("Snorlax"),
            "move": {"name": "Rock Slide"},
            "field": {"gameType": "Doubles", "weather": None, "defenderSide": None},
        },
        False,
    )
    # `preRollDamage` is the base damage before the `+2`; `screenedPreRollDamage` is the value the
    # 85-100 roll is applied to, i.e. after the `+2`.
    if spread["screenedPreRollDamage"] != spread["preRollDamage"] // 2 + 2:
        errors.append(
            "the spread reference does not halve the pre-roll damage in the both-present state")
    if spread_single["screenedPreRollDamage"] != spread_single["preRollDamage"] + 2:
        errors.append(
            "the spread reference must NOT reduce the pre-roll damage with a single defender")

    authority_doc = build_authority_document()
    errors += _verify_authority_references(authority_doc, expected_doc["cartridgeReferences"])

    if errors:
        print("VANILLA GEN III GOLDEN VERIFICATION FAILED:")
        for error in errors:
            print(f"  - {error}")
        return 1

    print(f"vanilla Gen III goldens verified: {len(expected)} fixtures, "
          f"all expected rolls match the independent oracle; "
          f"{len(expected_refs)} source-exact Doubles branch references verified (screen and "
          f"spread, both target-presence states, all refused by production); "
          f"{len(authority_doc['badgeBoostReferences'])} badge boost and "
          f"{len(authority_doc['doublesAuthorityReferences'])} Doubles authority references verified; "
          f"profile hashes match "
          f"the bundled FireRed/Emerald profiles")
    return 0


def emit():
    for path, document in ((FIXTURE_PATH, build_document()),
                           (AUTHORITY_PATH, build_authority_document())):
        with open(path, "w", encoding="utf-8") as handle:
            json.dump(document, handle, indent=2)
            handle.write("\n")
        print(f"wrote {path}")
    return 0


def main(argv):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--emit", action="store_true", help="regenerate both fixture files")
    args = parser.parse_args(argv)
    return emit() if args.emit else verify()


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
