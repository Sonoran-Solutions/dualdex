#!/usr/bin/env python3
"""Attacker-role strike stability and contact-reaction moveset facts for H&S 2.0.5 multi-strikes.

`hns_repeated_strike_contract.json` lists abilities that change nothing between strikes on EITHER
side. Many more change nothing when the *attacker* holds them: the only attacker-ability dispatch
between two strikes is ABILITYEFFECT_MOVE_END_ATTACKER, and it names four abilities. This generator
re-derives that from the pinned source and refuses to emit an ability any handler in the
between-strike window names.

It also emits the facts behind the MOVE_NONE contact proof: which moves have Beak Blast's effect,
and which moves can rewrite a battler's own move slots (so the party record stops describing them).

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
    PINNED_COMMIT, _entry_body, _extract_c_function, parse_move_enum, verify_git_commit)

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


def chosen_move_writers(upstream):
    found = {}
    for path in sorted((upstream / "src").rglob("*.c")):
        text = path.read_text(encoding="utf-8", errors="replace")
        values = re.findall(r"gChosenMoveByBattler\[[^\]]+\]\s*=(?!=)\s*([^;]+);", text)
        values = [re.sub(r"\s+", " ", v).strip() for v in values if v.strip() != "{0}"]  # the definition
        if values:
            found[str(path.relative_to(upstream))] = values
    return found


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

    if chosen_move_writers(upstream) != CHOSEN_MOVE_WRITERS:
        raise ValueError(f"Changed gChosenMoveByBattler writers: {chosen_move_writers(upstream)}")
    # Mimic and Sketch are the only scripted replacements of a battler's own slot; Transform is a volatile.
    if len(re.findall(r"gBattleMons\[gBattlerAttacker\]\.moves\[gCurrMovePos\]\s*=(?!=)", scripts)) != 2:
        raise ValueError("Changed battle move-slot writers")
    ids = parse_move_enum(read("include/constants/moves.h"))
    lines = read("src/data/moves_info.h").splitlines()
    by_effect = {}
    for name, body in _entry_body(lines, 0, len(lines)):
        if match := re.search(r"\.effect\s*=\s*(EFFECT_\w+)", "\n".join(body)):
            by_effect.setdefault(match.group(1), []).append(ids[name])
    moves = lambda *effects: sorted(i for effect in effects for i in by_effect.get(effect, []))
    beak, rewriters = moves("EFFECT_BEAK_BLAST"), moves("EFFECT_MIMIC", "EFFECT_SKETCH")
    if len(beak) != 1 or len(rewriters) != 2:
        raise ValueError(f"Changed Beak Blast or move-slot rewriting moves: {beak} {rewriters}")
    return {
        "pinnedCommit": PINNED_COMMIT,
        "attackerStableAbilityIds": ability_ids(),
        "beakBlastMoveIds": beak,
        "moveSlotRewritingMoveIds": rewriters,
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
    /** Mimic and Sketch: a battler knowing one may hold moves its party record does not list. */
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
