#!/usr/bin/env python3
"""Pinned-C differential evidence for the Wave 5 one-hit KO moves and Psywave.

`generate` lifts `DoFixedDamageMoveCalc` and `DoesOHKOMoveMissTarget` verbatim out of the pinned
`src/battle_util.c`, compiles them on the host against minimal stubs, and records what they return.
Nothing in the expected values is transcribed by hand. The accuracy roll is stubbed to succeed, so a
recorded OHKO miss is one that no roll could turn into a hit. Type effectiveness is not executed here.

`check` needs no upstream: it replays every recorded case through the shipped QuickJS bundle.

    fixed_damage_evidence.py generate --upstream-dir DIR
    fixed_damage_evidence.py check [--upstream-dir DIR]     # with DIR, also re-executes the pinned C
"""
from __future__ import annotations

import argparse
import hashlib
import json
import re
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools/hns-move-mechanics"))
from generate_hns_move_effects import PINNED_COMMIT, _entry_body, _extract_c_function, verify_git_commit  # noqa: E402
from post_beta_evidence import BUNDLE_PATH, make_req  # noqa: E402

EVIDENCE = Path(__file__).with_name("fixed-damage-evidence.json")
FUNCTIONS = ("DoFixedDamageMoveCalc", "DoesOHKOMoveMissTarget")
MOVES = {  # id: (symbol, name, type, category, contact)
    12: ("MOVE_GUILLOTINE", "Guillotine", "Normal", "Physical", True),
    32: ("MOVE_HORN_DRILL", "Horn Drill", "Normal", "Physical", True),
    90: ("MOVE_FISSURE", "Fissure", "Ground", "Physical", False),
    149: ("MOVE_PSYWAVE", "Psywave", "Psychic", "Special", False),
    329: ("MOVE_SHEER_COLD", "Sheer Cold", "Ice", "Special", False),
}
HP_VALUES = (1, 7, 100, 200, 714)
LEVEL_PAIRS = ((1, 1), (50, 50), (50, 51), (51, 50), (100, 1), (1, 100), (100, 100), (99, 100))
STURDY, MOLD_BREAKER, INSOMNIA, NO_GUARD = 5, 104, 15, 99

HARNESS = r"""
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <stdbool.h>
typedef uint8_t u8; typedef uint16_t u16; typedef uint32_t u32; typedef int32_t s32; typedef uint32_t bool32;
#define TRUE 1
#define FALSE 0
#define UNUSED __attribute__((unused))
enum { GEN_1 = 1, GEN_2, GEN_3, GEN_4, GEN_5, GEN_6, GEN_7, GEN_8, GEN_9, GEN_LATEST = GEN_9 };
@CONFIG@
enum { EFFECT_NONE, EFFECT_LEVEL_DAMAGE, EFFECT_PSYWAVE, EFFECT_FIXED_HP_DAMAGE, EFFECT_FIXED_PERCENT_DAMAGE,
       EFFECT_FINAL_GAMBIT, EFFECT_BEAT_UP, EFFECT_REFLECT_DAMAGE, EFFECT_ENDEAVOR, EFFECT_OHKO };
enum { B_BEAT_UP }; enum DamageCategory { DAMAGE_CATEGORY_PHYSICAL, DAMAGE_CATEGORY_SPECIAL };
enum { GIMMICK_NONE, GIMMICK_DYNAMAX }; enum { ABILITY_NONE = 0, ABILITY_STURDY = 5, ABILITY_NO_GUARD = 99 };
enum { RNG_ACCURACY };
@FLAGS@
struct BattleContext { u32 battlerAtk, battlerDef, move; bool32 aiCalc; };
struct BattleCalcValues { u32 battlerAtk, battlerDef, move; u32 abilities[2]; };
struct { u16 hp; u8 level; struct { u32 battlerWithSureHit; } volatiles; } gBattleMons[2];
struct { u32 moveResultFlags[2]; } sBattleStruct, *gBattleStruct = &sBattleStruct;
struct { bool32 criticalHit; } gSpecialStatuses[2]; struct { u32 physicalDmg, specialDmg; } gProtectStructs[2];
static u32 sEffect, sRandom, sGimmick;
#define GetMoveEffect(m) (sEffect)
#define Random() (sRandom)
#define GetConfig(c) (GEN_LATEST)
#define GetMoveFixedHPDamage(m) (abort(), 0)
#define GetMoveDamagePercentage(m) (abort(), 0)
#define GetNonDynamaxHP(b) (gBattleMons[b].hp)
#define CalcBeatUpDamage(c) (abort(), 0)
#define GetMoveReflectDamage_DamagePercent(m) (abort(), 0)
#define GetReflectDamageMoveDamageCategory(a, m) (abort(), DAMAGE_CATEGORY_PHYSICAL)
#define GetActiveGimmick(b) (sGimmick)
#define IsAbilityAndRecord(b, a, x) ((a) == (x))
#define GetMoveAccuracy(m) (30)
#define MoveHasIncreasedAccByTenOnSameType(m) (FALSE)
#define IS_BATTLER_OF_TYPE(b, t) (FALSE)
#define GetMoveType(m) (0)
#define RandomPercentage(tag, odds) (TRUE)
@FUNCTIONS@
int main(void)
{
    u32 kind, atkLevel, defLevel, hp, ability, random;
    while (scanf("%u %u %u %u %u %u", &kind, &atkLevel, &defLevel, &hp, &ability, &random) == 6)
    {
        gBattleMons[0].level = atkLevel; gBattleMons[0].hp = 100;
        gBattleMons[1].level = defLevel; gBattleMons[1].hp = hp;
        sBattleStruct.moveResultFlags[1] = 0; sRandom = random;
        sEffect = kind ? EFFECT_OHKO : EFFECT_PSYWAVE;
        struct BattleCalcValues cv = { 0, 1, 0, { ABILITY_NONE, ability } };
        struct BattleContext ctx = { 0, 1, 0, FALSE };
        printf("%d\n", kind && DoesOHKOMoveMissTarget(&cv) ? 0 : DoFixedDamageMoveCalc(&ctx));
    }
    return 0;
}
"""


def run_pinned_c(functions: list[str], config: str, flags: str, rows: list[tuple]) -> list[int]:
    compiler = next((c for c in ("cc", "gcc", "clang") if shutil.which(c)), None)
    if compiler is None:
        raise SystemExit("a host C compiler is required to execute the pinned functions")
    source = HARNESS.replace("@CONFIG@", config).replace("@FLAGS@", flags).replace("@FUNCTIONS@", "\n".join(functions))
    with tempfile.TemporaryDirectory(prefix="hns-fixed-damage-") as work:
        path = Path(work, "harness.c")
        path.write_text(source)
        binary = Path(work, "harness")
        subprocess.run([compiler, "-std=gnu11", "-O1", "-w", str(path), "-o", str(binary)], check=True, timeout=60)
        text = "".join(" ".join(map(str, row)) + "\n" for row in rows)
        out = subprocess.run([str(binary)], input=text, capture_output=True, text=True, check=True, timeout=30).stdout
    values = list(map(int, out.split()))
    if len(values) != len(rows):
        raise SystemExit(f"pinned harness answered {len(values)} of {len(rows)} cases")
    return values


def generate(upstream: Path) -> dict:
    verify_git_commit(str(upstream))
    util = (upstream / "src/battle_util.c").read_text(encoding="utf-8")
    functions = ["s32 " + _extract_c_function(util, FUNCTIONS[0]), "bool32 " + _extract_c_function(util, FUNCTIONS[1])]
    config = re.search(r"^#define B_PSYWAVE_DMG\s+\w+", (upstream / "include/config/battle.h").read_text(), re.M).group(0)
    flags = "\n".join(re.findall(r"^#define MOVE_RESULT_\w+\s+\(1 << \d+\)", (upstream / "include/constants/battle.h").read_text(), re.M))
    lines = (upstream / "src/data/moves_info.h").read_text(encoding="utf-8").splitlines()
    bodies = {name: "\n".join(body) for name, body in _entry_body(lines, 0, len(lines))}
    for move_id, (symbol, _, move_type, category, contact) in MOVES.items():
        body = bodies[symbol]
        want = {"effect": "EFFECT_PSYWAVE" if move_id == 149 else "EFFECT_OHKO", "power": "1", "priority": "0",
                "type": "TYPE_" + move_type.upper(), "target": "TARGET_SELECTED",
                "category": "DAMAGE_CATEGORY_" + category.upper()}
        for field, value in want.items():
            if re.search(r"\." + field + r"\s*=\s*([^,\n]+)", body).group(1).strip() != value:
                raise SystemExit(f"changed {symbol}.{field}")
        if ("makesContact" in body) != contact or ("noAffectOnSameTypeTarget" in body) != (move_id == 329):
            raise SystemExit(f"changed {symbol} contact or same-type immunity")

    psywave = [(0, level, 50, 100, 0, roll) for level in range(1, 101) for roll in range(101)]
    ohko = [(1, a, d, hp, ability, 0) for a, d in LEVEL_PAIRS for hp in HP_VALUES for ability in (0, STURDY)]
    values = run_pinned_c(functions, config, flags, psywave + ohko)
    return {
        "pinnedCommit": PINNED_COMMIT,
        "functionSha256": {name: hashlib.sha256(text.encode()).hexdigest() for name, text in zip(FUNCTIONS, functions)},
        "config": " ".join(config.split()),
        "psywave": {str(level): values[(level - 1) * 101:level * 101] for level in range(1, 101)},
        "ohko": [{"attackerLevel": a, "defenderLevel": d, "defenderHp": hp, "effectiveDefenderAbility": ability, "damage": value}
                 for (_, a, d, hp, ability, _), value in zip(ohko, values[len(psywave):])],
    }


def request(move_id: int, atk_level: int, def_level: int, hp: int, def_ability: int, *, mold_breaker=False,
            shield=False, iron_ball=False, no_guard=False, def_types=("Water",)) -> dict:
    _, name, move_type, category, contact = MOVES[move_id]
    item, item_id, effect = (("Ability Shield", 758, "HOLD_EFFECT_ABILITY_SHIELD") if shield else
                             ("Iron Ball", 484, "HOLD_EFFECT_IRON_BALL") if iron_ball else (None, None, None))
    atk_ability, atk_ability_id = (("Mold Breaker", MOLD_BREAKER) if mold_breaker else
                                   ("No Guard", NO_GUARD) if no_guard else ("Insomnia", INSOMNIA))
    req = make_req(
        move_id=move_id, move_name=name, move_effect="EFFECT_PSYWAVE" if move_id == 149 else "EFFECT_OHKO",
        move_family="FIXED_SINGLE_HIT_FIXED_DAMAGE", move_type=move_type, move_category=category, move_power=1,
        makes_contact=contact, atk_level=atk_level, def_hp=hp, def_max_hp=max(hp, 714), def_types=list(def_types),
        atk_ability=atk_ability, atk_ability_id=atk_ability_id,
        def_ability="Sturdy" if def_ability == STURDY else "Insomnia", def_ability_id=def_ability or INSOMNIA,
        def_ability_shield=shield, def_hold_effect=effect, def_item=item,
        extra_defender={"hnsRawItemId": item_id, "hnsEmbargo": False} if item else {})
    req["defender"]["level"] = def_level
    return req


def replays(doc: dict) -> tuple[list[dict], list[tuple[str, list[int] | None]]]:
    """Every request with its exact expected damage list, or None where the engine must refuse it."""
    requests, expected = [], []

    def add(label, req, damage):
        requests.append(req)
        expected.append((label, damage))

    for level, rolls in doc["psywave"].items():
        add(f"psywave L{level}", request(149, int(level), 50, 100, 0), rolls)
    for row in doc["ohko"]:
        a, d, hp, ability, damage = (row[k] for k in (
            "attackerLevel", "defenderLevel", "defenderHp", "effectiveDefenderAbility", "damage"))
        for move_id in (12, 32, 90, 329):
            add(f"{MOVES[move_id][1]} {row}", request(move_id, a, d, hp, ability), [damage] * 16)
        # Iron Ball grounds a Flying target for the type check alone; the pinned eligibility result stands.
        add(f"Fissure vs Flying with Iron Ball {row}",
            request(90, a, d, hp, ability, iron_ball=True, def_types=("Flying",)), [damage] * 16)
        if ability == 0:
            # Mold Breaker makes GetBattlerAbility return ABILITY_NONE for a breakable Sturdy...
            add(f"Mold Breaker {row}", request(12, a, d, hp, STURDY, mold_breaker=True), [damage] * 16)
        else:
            # ...unless the target holds an Ability Shield, which leaves Sturdy effective.
            add(f"Ability Shield {row}", request(12, a, d, hp, STURDY, mold_breaker=True, shield=True), [damage] * 16)
    zero = [0] * 16
    add("Guillotine vs Ghost", request(12, 50, 50, 200, 0, def_types=("Ghost",)), zero)
    add("Fissure vs Flying", request(90, 50, 50, 200, 0, def_types=("Flying",)), zero)
    add("Sheer Cold vs Ice", request(329, 50, 50, 200, 0, def_types=("Water", "Ice")), zero)
    add("Psywave vs Dark", request(149, 50, 50, 200, 0, def_types=("Dark",)), [0] * 101)

    def without(req, side, key):
        del req[side][key]
        return req

    base = lambda move_id=12: request(move_id, 50, 50, 200, 0)
    add("unread target HP", without(base(), "defender", "hpAtHit"), None)
    add("unread target ability", without(base(), "defender", "hnsEffectiveAbilityId"), None)
    for bad in (101, 0, -1, 50.5, None):
        add(f"target level {bad}", request(12, 100, bad, 200, 0), None)
        add(f"Psywave level {bad}", request(149, bad, 50, 200, 0), None)
    add("absent target level", without(base(), "defender", "level"), None)
    add("absent Psywave level", without(base(149), "attacker", "level"), None)
    unordered = base()
    unordered["defender"]["maxHpAtHit"] = 199
    add("target HP above its maximum", unordered, None)
    forged = base()
    forged["move"]["hnsMoveEffect"] = "EFFECT_LEVEL_DAMAGE"
    add("forged effect", forged, None)
    return requests, expected


BATCH = r"""
const fs = require('fs'), vm = require('vm');
vm.runInThisContext(fs.readFileSync(process.argv[1], 'utf8'));
process.stdout.write(JSON.stringify(JSON.parse(fs.readFileSync(0, 'utf8')).map(r => JSON.parse(DualDexCalc.calculateDamage(JSON.stringify(r))))));
"""


def run_bundle(requests: list[dict]) -> list[dict]:
    out = subprocess.run(["node", "-e", BATCH, str(BUNDLE_PATH)], input=json.dumps(requests), capture_output=True,
                         text=True, check=True, timeout=60).stdout
    return json.loads(out)


def check(doc: dict) -> str:
    requests, expected = replays(doc)
    responses = run_bundle(requests)
    if len(responses) != len(expected):
        raise SystemExit("the shipped bundle did not answer every case")
    refused = 0
    for (label, damage), response in zip(expected, responses):
        if damage is None:
            refused += 1
            if response.get("success") is not False:
                raise SystemExit(f"{label}: must be refused, got {response}")
        elif not response.get("success") or response["damage"] != damage or response["range"] != [damage[0], damage[-1]]:
            raise SystemExit(f"{label}: pinned {damage}, shipped {response}")
        elif response["defenderMaxHP"] != 714:  # every request observes this maximum
            raise SystemExit(f"{label}: reported a maximum HP nobody observed: {response}")
    return f"{len(expected) - refused} pinned-C cases match the shipped bundle exactly, {refused} malformed cases refused"


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("command", choices=("generate", "check"))
    parser.add_argument("--upstream-dir", type=Path)
    args = parser.parse_args()
    if args.command == "generate":
        if not args.upstream_dir:
            parser.error("generate needs --upstream-dir")
        doc = generate(args.upstream_dir)
        summary = check(doc)
        EVIDENCE.write_text(json.dumps(doc, sort_keys=True, separators=(",", ":")) + "\n")
    else:
        doc = json.loads(EVIDENCE.read_text())
        if doc["pinnedCommit"] != PINNED_COMMIT or args.upstream_dir and doc != generate(args.upstream_dir):
            raise SystemExit("fixed-damage-evidence.json is stale relative to the pinned source")
        summary = check(doc)
    print(f"Fixed-damage evidence: {summary}")


if __name__ == "__main__":
    main()
