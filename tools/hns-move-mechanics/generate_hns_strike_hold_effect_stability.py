#!/usr/bin/env python3
"""Hold effects that change nothing between the strikes of an H&S 2.0.5 multi-strike move, by role.

`hns_repeated_strike_contract.json` lists hold effects that are inert on EITHER side. This generator
derives more from the pinned source, separately for the attacker and the target.

Between two strikes the engine runs the move-end states up to MOVEEND_MULTIHIT_MOVE. Inside that
window a held item can act only through ItemBattleEffects, which returns at once unless the hold
effect's own timing flag is set in gHoldEffectsInfo. So an effect is inert in a role when

  * every timing flag the window checks for that role is clear;
  * no handler in the window names the effect; and
  * every other engine function that names it is a reviewed reader, listed in READERS below: it
    computes an operand, and never consumes the item, changes a stat, status or HP, or ends the move.

A name in the claim lists is only a claim: the checks can reject it, never add one.

    generate_hns_strike_hold_effect_stability.py --upstream-dir DIR           # regenerate
    generate_hns_strike_hold_effect_stability.py --upstream-dir DIR --check   # byte-for-byte source check
    generate_hns_strike_hold_effect_stability.py --check                      # committed-output consistency
"""
import argparse
import json
import re
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from generate_hns_move_effects import PINNED_COMMIT, _extract_c_function, verify_git_commit  # noqa: E402
from generate_hns_strike_role_stability import between_strike_window, digest  # noqa: E402

ROOT = Path(__file__).resolve().parents[2]
CONTRACT = ROOT / "tools/hns-move-mechanics/hns_strike_hold_effect_stability.json"
KOTLIN = ROOT / "app/src/main/java/com/dualdex/pokemon/hns/Hns205StrikeHoldEffectStability.kt"
BOTH_ROLES = ROOT / "tools/hns-move-mechanics/hns_repeated_strike_contract.json"

EITHER_ROLE = (
    # End of turn, or outside battle.
    "LEFTOVERS", "BLACK_SLUDGE", "FLAME_ORB", "TOXIC_ORB", "BINDING_BAND", "SAFETY_GOGGLES",
    "LUCKY_EGG", "EXP_SHARE", "DOUBLE_PRIZE", "FRIENDSHIP_UP", "REPEL", "CAN_ALWAYS_RUN", "PREVENT_EVOLVE",
    # Turn order, speed, accuracy, switching, hazards and durations.
    "QUICK_CLAW", "LAGGING_TAIL", "MACHO_BRACE", "POWER_ITEM", "QUICK_POWDER", "WIDE_LENS", "ZOOM_LENS",
    "SHED_SHELL", "HEAVY_DUTY_BOOTS", "LIGHT_CLAY", "DAMP_ROCK", "HEAT_ROCK", "ICY_ROCK", "SMOOTH_ROCK",
    "TERRAIN_EXTENDER", "GRIP_CLAW", "BIG_ROOT", "DESTINY_KNOT",
    # Damage operands that are the same for every strike.
    "PLATE", "LIGHT_BALL", "THICK_CLUB", "DEEP_SEA_TOOTH", "DEEP_SEA_SCALE", "SOUL_DEW", "METAL_POWDER",
    "ADAMANT_ORB", "LUSTROUS_ORB", "GRISEOUS_ORB", "SCOPE_LENS", "LEEK", "LUCKY_PUNCH", "FLOAT_STONE",
    "DRIVE", "MEMORY", "MEGA_STONE",
)
# These act only when their holder is hit, and the attacker is not hit during its own move.
ATTACKER_ONLY = ("FOCUS_SASH", "FOCUS_BAND", "RESIST_BERRY", "STICKY_BARB", "ABSORB_BULB", "CELL_BATTERY",
                 "LUMINOUS_MOSS", "SNOWBALL", "WEAKNESS_POLICY", "ENIGMA_BERRY")
# Never claimed, whatever the flags say: flinching, contact damage, consumed or strike-counting effects.
NEVER = {"FLINCH", "ROCKY_HELMET", "GEMS", "METRONOME", "AIR_BALLOON", "WHITE_HERB", "MIRROR_HERB",
         "JABOCA_BERRY", "ROWAP_BERRY", "KEE_BERRY", "MARANGA_BERRY", "BOOSTER_ENERGY", "BERSERK_GENE"}

# The timings each role's window handlers pass to ItemBattleEffects.
ITEM_HANDLERS = {
    "MoveEndItemEffectsAttacker1": ("attacker", ["IsOnAttackerAfterHitActivation", "IsOnStatusChangeActivation", "IsOnHpThresholdActivation"]),
    "MoveEndItemEffectsTarget": ("target", ["IsOnTargetHitActivation", "IsOnStatusChangeActivation"]),
    "MoveEndHpThresholdItemsTarget": ("target", ["IsOnHpThresholdActivation"]),
}
# Reviewed functions that name a claimed effect, with why they cannot act between strikes.
READERS = {
    "battle_hold_effects.c:ItemBattleEffects": "acts only when its timing flag is set",
    "battle_hold_effects.c:TryDoublePrize": "reached only through ItemBattleEffects",
    "battle_util.c:CalcAttackStat": "operand", "battle_util.c:CalcDefenseStat": "operand",
    "battle_util.c:CalcMoveBasePowerAfterModifiers": "operand",
    "battle_util.c:GetHoldEffectCritChanceIncrease": "operand", "battle_util.c:IsBattlerLeekAffected": "operand",
    "battle_util.c:GetBattlerWeight": "operand", "battle_util.c:GetTotalAccuracy": "accuracy operand",
    "battle_main.c:GetBattlerTotalSpeedStat": "speed operand",
    "battle_main.c:TryChangingTurnOrderEffects": "before any move", "battle_main.c:HandleTurnActionSelectionState": "before any move",
    "battle_main.c:IsRunningFromBattleImpossible": "running", "battle_util.c:HandleAction_Run": "running",
    "battle_util.c:TryRunFromBattle": "running", "battle_script_commands.c:Cmd_jumpifcantswitch": "switching",
    "battle_main.c:DoesPartyHoldDoublePrizeItem": "prize money",
    "battle_end_turn.c:HandleEndTurnThirdEventBlock": "end of turn", "battle_end_turn.c:HandleEndTurnWrap": "end of turn",
    "battle_end_turn.c:HandleEndTurnWeatherDamage": "end of turn",
    "battle_script_commands.c:Cmd_getexp": "after a faint", "battle_script_commands.c:ApplyExperienceMultipliers": "after a faint",
    "battle_script_commands.c:BS_TryFlingHoldEffect": "Fling only",
    "battle_script_commands.c:BS_SetAuroraVeil": "sets a screen", "battle_script_commands.c:TrySetLightScreen": "sets a screen",
    "battle_script_commands.c:TrySetReflect": "sets a screen", "battle_script_commands.c:SetMoveEffect": "sets a screen, bursts a held Gem, or eats a berry; no admitted move has such an effect",
    "battle_util.c:SetWrapTurns": "trapping moves", "battle_util.c:GetDrainedBigRootHp": "draining moves",
    "battle_util.c:TryChangeBattleTerrain": "sets terrain", "battle_util.c:sBattleWeatherInfo": "weather duration table",
    "battle_util.c:IsBattlerAffectedByHazards": "switching in", "battle_util.c:IsAffectedByPowderMove": "powder moves",
    "battle_dynamax.c:CanDynamax": "before any move", "battle_terastal.c:CanTerastallize": "before any move",
    "battle_anim_new.c:AnimTask_TechnoBlast": "animation",
    "daycare.c:DetermineEggSpeciesAndParentSlots": "breeding", "daycare.c:GetParentToInheritNature": "breeding",
    "daycare.c:InheritIVs": "breeding", "pokemon.c:MonGainEVs": "after a faint",
    "pokemon.c:CalculateFriendshipBonuses": "friendship", "pokemon.c:GetEvolutionTargetSpecies": "evolution",
    "pokemon.c:DoesMonMeetAdditionalConditions": "evolution",
}
# Reviewed sites that do act, but on behalf of a target holder only.
TARGET_ONLY_SITES = {"battle_util.c:GetAdjustedDamage", "battle_util.c:GetDefenderItemsModifier"}


def references(upstream):
    """{hold effect: {file:function-or-table}} for every non-AI, non-debug source reference."""
    found = {}
    for path in sorted((upstream / "src").glob("*.c")):
        if path.name.startswith("battle_ai") or path.name == "battle_debug.c":
            continue
        scope = None
        for line in path.read_text(encoding="utf-8", errors="replace").splitlines():
            if re.match(r"[A-Za-z_]", line) and (match := re.search(r"(\w+)\s*(?:\(|\[)", line)):
                scope = match.group(1)
            for effect in re.findall(r"\bHOLD_EFFECT_[A-Z0-9_]+\b", line):
                found.setdefault(effect, set()).add(f"{path.name}:{scope}")
    return found


def hold_effect_flags(text):
    """{hold effect: [timing flags set]} from gHoldEffectsInfo; a non-literal flag is an error."""
    table = {}
    for effect, body in re.findall(r"\[(HOLD_EFFECT_\w+)\]\s*=\s*\{(.*?)\n    \}", text, re.S):
        flags = re.findall(r"\.(\w+)\s*=\s*([^,\n]+)", body)
        if effect in table or any(value not in ("TRUE", "FALSE") for _, value in flags):
            raise ValueError(f"Unreviewed hold-effect entry {effect}: {flags}")
        table[effect] = [name for name, value in flags if value == "TRUE"]
    return table


def judge(effect, role, flags, checked, sites, window_names):
    """Raise unless the pinned source proves `effect` inert between strikes for a `role` holder."""
    if effect not in flags:
        raise ValueError(f"Unknown pinned hold effect {effect}")
    if effect in window_names:
        raise ValueError(f"A between-strike handler names {effect}")
    if active := sorted(set(flags[effect]) & checked[role]):
        raise ValueError(f"{effect} can act between strikes for the {role}: {active}")
    allowed = set(READERS) | (TARGET_ONLY_SITES if role == "attacker" else set())
    if unreviewed := sorted(sites.get(effect, set()) - allowed):
        raise ValueError(f"Unreviewed {role} use of {effect}: {unreviewed}")


def claims():
    qualify = lambda names: sorted("HOLD_EFFECT_" + name for name in names)
    both = set(json.loads(BOTH_ROLES.read_text())["stableHoldEffects"])
    attacker, target = qualify(EITHER_ROLE + ATTACKER_ONLY), qualify(EITHER_ROLE)
    if len(set(attacker)) != len(attacker) or both & set(attacker):
        raise ValueError("Claims must be distinct from each other and from the both-role list")
    if set(attacker) & set(qualify(NEVER)):
        raise ValueError("A barred hold effect was claimed")
    return attacker, target


def derive(upstream):
    verify_git_commit(str(upstream))
    read = lambda rel: (upstream / rel).read_text(encoding="utf-8")
    states, bodies = between_strike_window(read("src/battle_move_resolution.c"), read("src/battle_util.c"))
    hold = read("src/battle_hold_effects.c")
    timings = dict(re.findall(r"^bool32 (\w+)\(enum HoldEffect holdEffect\)\s*\{ return gHoldEffectsInfo\[holdEffect\]\.(\w+); \}", hold, re.M))
    checked, callers = {"attacker": set(), "target": set()}, {}
    for name, body in bodies.items():
        if used := re.findall(r"ItemBattleEffects\([^;{]*?(Is\w+Activation)\)", body):
            callers[name] = used
    if callers != {name: used for name, (_, used) in ITEM_HANDLERS.items()}:
        raise ValueError(f"Changed between-strike item handlers: {callers}")
    for role, used in ITEM_HANDLERS.values():
        checked[role] |= {timings[timing] for timing in used}
    dispatcher = _extract_c_function(hold, "ItemBattleEffects")
    if not re.search(r"if \(holdEffect == HOLD_EFFECT_NONE\s*\|\| !timing\(holdEffect\)[^)]*\)\)\s*return effect;", dispatcher):
        raise ValueError("ItemBattleEffects no longer returns on a clear timing flag")
    flags = hold_effect_flags(read("src/data/hold_effects.h"))
    sites = references(upstream)
    window_names = {effect for body in bodies.values() for effect in re.findall(r"\bHOLD_EFFECT_[A-Z0-9_]+\b", body)}
    attacker, target = claims()
    for role, effects in (("attacker", attacker), ("target", target)):
        for effect in effects:
            judge(effect, role, flags, checked, sites, window_names)
    used = {site for effect in attacker for site in sites.get(effect, ())}
    if stale := sorted(set(READERS) - used):
        raise ValueError(f"Reviewed readers no longer used: {stale}")
    return {
        "pinnedCommit": PINNED_COMMIT,
        "attackerStableHoldEffects": attacker,
        "targetStableHoldEffects": target,
        "betweenStrikeStates": states,
        "checkedTimingFlags": {role: sorted(names) for role, names in checked.items()},
        "referenceSites": {effect: sorted(sites.get(effect, ())) for effect in attacker},
        "sourceSha256": {**{name: digest(bodies[name]) for name in ITEM_HANDLERS}, "ItemBattleEffects": digest(dispatcher)},
    }


def render_kotlin(contract):
    names = lambda key: ",\n".join(f'        "{effect}"' for effect in contract[key])
    return f"""package com.dualdex.pokemon.hns

/**
 * Generated by tools/hns-move-mechanics/generate_hns_strike_hold_effect_stability.py from
 * pokehns-expansion {contract["pinnedCommit"]}. Do not edit.
 *
 * Hold effects that cannot act between two strikes, on top of
 * [Hns205MoveEffects.repeatedStrikeStableHoldEffects], for a holder in each role.
 */
object Hns205StrikeHoldEffectStability {{
    val attackerStableHoldEffects: Set<String> = setOf(
{names("attackerStableHoldEffects")}
    )
    val targetStableHoldEffects: Set<String> = setOf(
{names("targetStableHoldEffects")}
    )
}}
"""


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--upstream-dir", type=Path)
    parser.add_argument("--check", action="store_true")
    args = parser.parse_args(argv)
    if args.upstream_dir:
        contract = derive(args.upstream_dir)
    elif args.check:
        contract = json.loads(CONTRACT.read_text())
        if (contract["attackerStableHoldEffects"], contract["targetStableHoldEffects"]) != claims() or contract["pinnedCommit"] != PINNED_COMMIT:
            raise SystemExit("strike hold-effect contract disagrees with its reviewed claims")
    else:
        parser.error("--upstream-dir is required to regenerate")
    outputs = {CONTRACT: json.dumps(contract, indent=2, sort_keys=True) + "\n", KOTLIN: render_kotlin(contract)}
    for path, text in outputs.items():
        if not args.check:
            path.write_text(text)
        elif not path.is_file() or path.read_text() != text:
            raise SystemExit(f"stale generated file: {path.relative_to(ROOT)}")
    print(f"strike hold-effect stability: {len(contract['attackerStableHoldEffects'])} attacker, "
          f"{len(contract['targetStableHoldEffects'])} target ({'checked' if args.check else 'written'})")


if __name__ == "__main__":
    main()
