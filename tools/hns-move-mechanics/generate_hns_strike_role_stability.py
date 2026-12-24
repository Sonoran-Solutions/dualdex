#!/usr/bin/env python3
"""Attacker-role strike stability and contact-reaction moveset facts for H&S 2.0.5 multi-strikes.

`hns_repeated_strike_contract.json` lists abilities that change nothing between strikes on EITHER
side. Many more change nothing when the *attacker* holds them: the only attacker-ability dispatch
between two strikes is ABILITYEFFECT_MOVE_END_ATTACKER, and it names four abilities. This generator
re-derives that from the pinned source and refuses to emit an ability any handler in the
between-strike window names.

It also emits the facts behind the MOVE_NONE contact proof: which moves have Beak Blast's effect,
and which moves can rewrite a battler's own move slots (so the party record stops describing them),
either directly (Mimic, Sketch) or by calling a move that does (Mirror Move).

    generate_hns_strike_role_stability.py --upstream-dir DIR           # regenerate
    generate_hns_strike_role_stability.py --upstream-dir DIR --check   # byte-for-byte source check
    generate_hns_strike_role_stability.py --check                      # committed-output consistency
"""
import argparse
import hashlib
import json
import re
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from generate_hns_move_effects import (  # noqa: E402
    PINNED_COMMIT, _entry_body, _extract_c_function, _source_macro, parse_move_enum, verify_git_commit)

ROOT = Path(__file__).resolve().parents[2]
CONTRACT = ROOT / "tools/hns-move-mechanics/hns_strike_role_stability.json"
KOTLIN = ROOT / "app/src/main/java/com/dualdex/pokemon/hns/Hns205StrikeRoleStability.kt"
IDENTITIES = ROOT / "tools/hns-move-mechanics/hns_speed_contract.json"
BOTH_ROLES = ROOT / "tools/hns-move-mechanics/hns_repeated_strike_contract.json"

# Reviewed attacker abilities. A name here is a claim; the source checks below can only reject it.
ATTACKER_STABLE = (
    "Sturdy", "Sand Veil", "Volt Absorb", "Water Absorb", "Suction Cups", "Intimidate",
    "Lightning Rod", "Swift Swim", "Chlorophyll", "Poison Point", "Inner Focus", "Thick Fat",
    "Early Bird", "Flame Body", "Run Away", "Keen Eye", "Hyper Cutter", "Pickup", "Hustle",
    "Cute Charm", "Guts", "Rock Head", "Vital Spirit", "Shell Armor", "No Guard", "Heavy Metal",
    "Moody", "Moxie",
)
# Named in the window, but only for a state the sequence authority already refuses.
WINDOW_EXCEPTIONS = {
    "ABILITY_VITAL_SPIRIT": "TryImmunityAbilityHealStatus cures sleep only; a sleeping attacker is refused",
}
WINDOW_FIRST, WINDOW_LAST = "MOVEEND_SET_VALUES", "MOVEEND_MULTIHIT_MOVE"
ATTACKER_DISPATCH = {"ABILITY_POISON_TOUCH", "ABILITY_TOXIC_CHAIN", "ABILITY_STENCH", "ABILITY_POISON_PUPPETEER"}
# Every assignment to gChosenMoveByBattler in src/: two resets, the encored own move, the selected own slot.
CHOSEN_MOVE_WRITERS = {
    "src/battle_main.c": ["MOVE_NONE", "MOVE_NONE", "gBattleMons[battler].volatiles.encoredMove", "GetBattlerChosenMove(battler)"],
    "src/recorded_battle.c": ["GetBattlerChosenMove(battler)"],
}
# Every assignment to a battle move slot in src/: AI simulation, the player's own reorder (live and
# replayed), a script command nothing uses, then Mimic and Sketch. Transform copies the whole struct.
MOVE_SLOT_WRITERS = {
    "src/battle_ai_util.c": ["0", "gAiThinkingStruct->saved[battlerId].moves[moveIndex]"],
    "src/battle_controller_player.c": ["moveInfo->moves[i]"],
    "src/battle_script_commands.c": ["bufferPoke->moves[i]", "gLastMoves[gBattlerTarget]", "gLastPrintedMoves[gBattlerTarget]"],
    "src/recorded_battle.c": ["movePp.moves[j]"],
}
# The only effects whose script runs one of those two commands.
SLOT_WRITER_EFFECTS = {"mimicattackcopy": "EFFECT_MIMIC", "copymovepermanently": "EFFECT_SKETCH"}
# Every way one move runs another: the disobedience slot pick (own slots), CancelerCallSubmove, Dancer, Instruct.
CALLED_MOVE_WRITERS = {
    "src/battle_move_resolution.c": ["gBattleMons[ctx->battlerAtk].moves[gCurrMovePos]", "calledMove"],
    "src/battle_script_commands.c": ["move"],
    "src/battle_util.c": ["move"],
}
# CancelerCallSubmove's callers: (function that filters the called move, the ban flag it reads).
SUBMOVE_CALLERS = {
    "EFFECT_MIRROR_MOVE": ("MoveEndMirrorMove", "mirrorMoveBanned"),
    "EFFECT_METRONOME": ("InvalidMetronomeMove", "metronomeBanned"),
    "EFFECT_ASSIST": ("GetAssistMove", "assistBanned"),
    "EFFECT_SLEEP_TALK": ("GetSleepTalkMove", "sleepTalkBanned"),
    "EFFECT_COPYCAT": ("GetCopycatMove", "copycatBanned"),
    "EFFECT_ME_FIRST": ("GetMeFirstMove", None),  # refuses every status move
    "EFFECT_NATURE_POWER": ("GetNaturePowerMove", None),  # a fixed table
}
# Flags through which Dancer, Instruct, Snatch and Magic Coat/Bounce could run a move for another battler.
FOREIGN_USE_FLAGS = ("danceMove", "snatchAffected", "magicCoatAffected")


def digest(text):
    return hashlib.sha256(re.sub(r"\s+", "", text).encode()).hexdigest()


def symbol(name):
    return "ABILITY_" + re.sub(r"[^A-Z0-9]+", "_", name.upper())


def case_block(function, label):
    """One `case LABEL:` of AbilityBattleEffects, up to the next ABILITYEFFECT_ case."""
    match = re.search(r"case " + label + r":.*?(?=\n    case ABILITYEFFECT_|\Z)", function, re.S)
    if not match:
        raise ValueError(f"Missing {label}")
    return match.group(0)


def between_strike_window(resolution, util):
    """Every handler the engine runs between two strikes, in table order, plus the ability dispatches they reach."""
    table = re.search(r"sMoveEndHandlers\[\]\)\(void\)\s*=\s*\{(.*?)\n\};", resolution, re.S)
    if not table:
        raise ValueError("Missing move-end handler table")
    rows = re.findall(r"\[(MOVEEND_\w+)\]\s*=\s*(\w+)", table.group(1))
    names = [state for state, _ in rows]
    if names[0] != WINDOW_FIRST:
        raise ValueError("Changed first move-end state")
    window = rows[:names.index(WINDOW_LAST) + 1]
    bodies = {handler: _extract_c_function(resolution, handler) for _, handler in window}
    effects = _extract_c_function(util, "AbilityBattleEffects")
    for label in ("ABILITYEFFECT_MOVE_END_ATTACKER", "ABILITYEFFECT_ATK_SYNCHRONIZE"):
        bodies[label] = case_block(effects, label)
    bodies["TryImmunityAbilityHealStatus"] = _extract_c_function(util, "TryImmunityAbilityHealStatus")
    return [state for state, _ in window], bodies


def writers(upstream, target):
    """Every right-hand side assigned to the lvalue matching `target`, by source file."""
    found = {}
    for path in sorted((upstream / "src").rglob("*.c")):
        text = path.read_text(encoding="utf-8", errors="replace")
        values = re.findall(target + r"\s*=(?!=)\s*([^;]+);", text)
        values = [re.sub(r"\s+", " ", v).strip() for v in values if v.strip() != "{0}"]  # a definition
        if values:
            found[str(path.relative_to(upstream))] = values
    return found


def move_flag(body, name):
    """A gMovesInfo boolean under B_UPDATED_MOVE_FLAGS = GEN_LATEST; anything not understood is an error."""
    values = re.findall(r"^\s*\." + name + r"\s*=\s*(.+?),\s*(?://.*)?$", body, re.M)
    if not values:
        return False
    if len(values) != 1:
        raise ValueError(f"Duplicate .{name}")
    if values[0] in ("TRUE", "FALSE"):
        return values[0] == "TRUE"
    comparison = r"B_UPDATED_MOVE_FLAGS (>=|<) GEN_[1-9]"
    if not re.fullmatch(comparison + r"|\(" + comparison + r"(?: \|\| " + comparison + r")*\)", values[0]):
        raise ValueError(f"Unreviewed .{name} expression: {values[0]}")
    # GEN_LATEST is at least every named generation, so `>=` holds and `<` does not.
    return ">=" in values[0]


def slot_rewriting_callers(bodies, effects, rewriters):
    """Submove callers that can end up running one of `rewriters`, directly or through another caller."""
    callers = {effects[effect][0]: flag for effect, (_, flag) in SUBMOVE_CALLERS.items() if flag}
    reached = set(rewriters)
    while True:
        found = {caller for caller, flag in callers.items()
                 if any(not move_flag(bodies[move], flag) for move in reached - {caller})}
        if found <= reached:
            return sorted(reached - set(rewriters))
        reached |= found


def audit_submoves(upstream, resolution, bodies, effects):
    """Prove the caller table above is the whole set and return the moves that can rewrite a slot indirectly."""
    called = writers(upstream, r"\bgCalledMove")
    called.pop("src/battle_main.c", None)  # the definition, checked below
    if called != CALLED_MOVE_WRITERS:
        raise ValueError(f"Changed gCalledMove writers: {called}")
    if not re.search(r"\bgCalledMove = 0;", (upstream / "src/battle_main.c").read_text(encoding="utf-8")):
        raise ValueError("Changed gCalledMove definition")
    canceler = _extract_c_function(resolution, "CancelerCallSubmove")
    if sorted(re.findall(r"case (EFFECT_\w+):", canceler)) != sorted(SUBMOVE_CALLERS):
        raise ValueError("Changed submove-calling effects")
    filters = {name: _extract_c_function(resolution, name) for name, _ in SUBMOVE_CALLERS.values()}
    for effect, (name, flag) in SUBMOVE_CALLERS.items():
        if len(effects.get(effect, [])) != 1:
            raise ValueError(f"{effect} must belong to exactly one move")
        if flag and f"IsMove{flag[0].upper()}{flag[1:]}(" not in filters[name]:
            raise ValueError(f"{name} no longer reads .{flag}")
    if not re.search(r"if \(IsBattleMoveStatus\(move\)[^{]*\)\s*return MOVE_NONE;", filters["GetMeFirstMove"]):
        raise ValueError("Me First no longer refuses status moves")
    rewriters = [move for effect in SLOT_WRITER_EFFECTS.values() for move in effects.get(effect, [])]
    if len(rewriters) != 2:
        raise ValueError(f"Changed move-slot rewriting moves: {rewriters}")
    callers = slot_rewriting_callers(bodies, effects, rewriters)
    environments = (upstream / "src/data/battle_environment.h").read_text(encoding="utf-8")
    for move in rewriters + callers:
        if re.search(r"\b" + move + r"\b", filters["GetNaturePowerMove"] + environments):
            raise ValueError(f"Nature Power can call {move}")
        if not re.search(r"\.category\s*=\s*DAMAGE_CATEGORY_STATUS,", bodies[move]):
            raise ValueError(f"Me First can call {move}")
        if flags := [flag for flag in FOREIGN_USE_FLAGS if move_flag(bodies[move], flag)]:
            raise ValueError(f"Another battler can run {move}: {flags}")
        if not move_flag(bodies[move], "instructBanned"):
            raise ValueError(f"Instruct can repeat {move}")
    return rewriters, callers, {"CancelerCallSubmove": canceler, **filters}


def derive(upstream):
    verify_git_commit(str(upstream))
    read = lambda rel: (upstream / rel).read_text(encoding="utf-8")
    resolution, util, scripts = map(read, (
        "src/battle_move_resolution.c", "src/battle_util.c", "src/battle_script_commands.c"))
    states, bodies = between_strike_window(resolution, util)
    dispatched = set(re.findall(r"case (ABILITY_\w+):", bodies["ABILITYEFFECT_MOVE_END_ATTACKER"]))
    if dispatched != ATTACKER_DISPATCH:
        raise ValueError(f"Changed attacker between-strike ability dispatch: {sorted(dispatched)}")
    named = {ability for body in bodies.values() for ability in re.findall(r"\bABILITY_[A-Z0-9_]+\b", body)}
    claimed = {symbol(name) for name in ATTACKER_STABLE}
    conflicts = (claimed & named) - set(WINDOW_EXCEPTIONS)
    if conflicts:
        raise ValueError(f"Between-strike handlers name claimed abilities: {sorted(conflicts)}")
    ability_enum = read("include/constants/abilities.h")
    if missing := [a for a in sorted(claimed) if not re.search(r"\b" + a + r"\b", ability_enum)]:
        raise ValueError(f"Unknown pinned abilities: {missing}")

    if (found := writers(upstream, r"gChosenMoveByBattler\[[^\]]+\]")) != CHOSEN_MOVE_WRITERS:
        raise ValueError(f"Changed gChosenMoveByBattler writers: {found}")
    if (found := writers(upstream, r"gBattleMons\[[^\]]+\]\.moves\[[^\]]+\]")) != MOVE_SLOT_WRITERS:
        raise ValueError(f"Changed battle move-slot writers: {found}")
    battle_scripts = "\n".join(p.read_text(encoding="utf-8") for p in sorted((upstream / "data").glob("battle_scripts*.s")))
    for command, uses in (*((command, 1) for command in SLOT_WRITER_EFFECTS), ("updatebattlermoves", 0)):
        if len(re.findall(r"^\s*" + command + r"\b", battle_scripts, re.M)) != uses:
            raise ValueError(f"Changed uses of {command}")
    if _source_macro(read("include/config/battle.h"), "B_UPDATED_MOVE_FLAGS") != "GEN_LATEST":
        raise ValueError("Changed B_UPDATED_MOVE_FLAGS")
    ids = parse_move_enum(read("include/constants/moves.h"))
    lines = read("src/data/moves_info.h").splitlines()
    move_bodies = {name: "\n".join(body) for name, body in _entry_body(lines, 0, len(lines))}
    by_effect = {}
    for name, body in move_bodies.items():
        if match := re.search(r"\.effect\s*=\s*(EFFECT_\w+)", body):
            by_effect.setdefault(match.group(1), []).append(name)
    beak = [ids[name] for name in by_effect.get("EFFECT_BEAK_BLAST", [])]
    if len(beak) != 1:
        raise ValueError(f"Changed Beak Blast moves: {beak}")
    rewriters, callers, submove_bodies = audit_submoves(upstream, resolution, move_bodies, by_effect)
    return {
        "pinnedCommit": PINNED_COMMIT,
        "attackerStableAbilityIds": ability_ids(),
        "beakBlastMoveIds": beak,
        # Everything the MOVE_NONE proof must bar; the caller subset is listed separately for review.
        "moveSlotRewritingMoveIds": sorted(ids[name] for name in rewriters + callers),
        "moveSlotRewritingCallerIds": sorted(ids[name] for name in callers),
        "submoveCallerSha256": {name: digest(body) for name, body in submove_bodies.items()},
        "betweenStrikeStates": states,
        "attackerAbilityDispatch": sorted(ATTACKER_DISPATCH),
        "windowExceptions": WINDOW_EXCEPTIONS,
        "windowSha256": {name: digest(body) for name, body in bodies.items()},
    }


def ability_ids():
    ids = {name: int(i) for i, name in json.loads(IDENTITIES.read_text())["abilities"].items()}
    both = set(json.loads(BOTH_ROLES.read_text())["stableAbilityIds"])
    result = sorted(ids[name] for name in ATTACKER_STABLE)
    if len(set(result)) != len(ATTACKER_STABLE) or both & set(result):
        raise ValueError("Attacker-role abilities must be distinct from the both-role list")
    return result


def render_kotlin(contract):
    ints = lambda key: ", ".join(map(str, contract[key]))
    return f"""package com.dualdex.pokemon.hns

/**
 * Generated by tools/hns-move-mechanics/generate_hns_strike_role_stability.py from
 * pokehns-expansion {contract["pinnedCommit"]}. Do not edit.
 */
object Hns205StrikeRoleStability {{
    /** Abilities that change no damage operand between strikes when the ATTACKER holds them. */
    val attackerStableAbilityIds: Set<Int> = setOf({ints("attackerStableAbilityIds")})
    val beakBlastMoveIds: Set<Int> = setOf({ints("beakBlastMoveIds")})
    /** Mimic, Sketch and every move that can call one (Mirror Move): a battler knowing one may hold moves its party record does not list. */
    val moveSlotRewritingMoveIds: Set<Int> = setOf({ints("moveSlotRewritingMoveIds")})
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
        if contract["attackerStableAbilityIds"] != ability_ids() or contract["pinnedCommit"] != PINNED_COMMIT:
            raise SystemExit("strike-role stability contract disagrees with its reviewed ability list")
    else:
        parser.error("--upstream-dir is required to regenerate")
    outputs = {CONTRACT: json.dumps(contract, indent=2, sort_keys=True) + "\n", KOTLIN: render_kotlin(contract)}
    for path, text in outputs.items():
        if not args.check:
            path.write_text(text)
        elif not path.is_file() or path.read_text() != text:
            raise SystemExit(f"stale generated file: {path.relative_to(ROOT)}")
    print(f"strike-role stability: {len(contract['attackerStableAbilityIds'])} attacker abilities, "
          f"{len(contract['betweenStrikeStates'])} between-strike states ({'checked' if args.check else 'written'})")


if __name__ == "__main__":
    main()
