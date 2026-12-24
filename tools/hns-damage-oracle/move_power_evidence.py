#!/usr/bin/env python3
"""Pinned-C differential evidence for the Wave 6 move powers and failure checks.

`generate` lifts these bodies verbatim out of the pinned source, compiles them on the host against
minimal stubs, and records what they return. Nothing in the expected values is transcribed by hand:

  * the EFFECT_* cases of `CalcMoveBasePower` and `CalcMoveBasePowerAfterModifiers`, plus
    `CalcFuryCutterBasePower` (src/battle_util.c);
  * `CalculateMagnitudeDamage` and the EFFECT_PRESENT, EFFECT_SPIT_UP, EFFECT_NATURAL_GIFT and
    EFFECT_POLTERGEIST pre-attack cases, and `CancelerMoveFailure`'s EFFECT_FLING case
    (src/battle_move_resolution.c);
  * `CanFling`, `CanBattlerGetOrLoseItem` and `GetFlingPowerFromItemId` (src/battle_util.c), run for every
    catalogue item over a `gItemsInfo` table read from the preprocessed source.

Every random roll of the two random-power tables is executed. The damage formula after base power is
the one the frozen corpus already covers, so `check` compares each case with an ordinary-damage
reference (post_beta_evidence.ref_ordinary_rolls) at the power the C returned.

`check` needs no upstream: it replays every recorded case through the shipped QuickJS bundle.

    move_power_evidence.py generate --upstream-dir DIR
    move_power_evidence.py check [--upstream-dir DIR]     # with DIR, also re-executes the pinned C
"""
from __future__ import annotations

import argparse
import copy
import hashlib
import json
import re
import shutil
import subprocess
import sys
import tempfile
from collections import Counter
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools/hns-move-mechanics"))
sys.path.insert(0, str(ROOT / "tools/hns-calc-census"))
from fixed_damage_evidence import run_bundle  # noqa: E402
import generate_hns_item_move_operands as item_operands  # noqa: E402
from generate_hns_move_effects import PINNED_COMMIT, _entry_body, _extract_c_function, _source_macro, verify_git_commit  # noqa: E402
from post_beta_evidence import half_down, make_req  # noqa: E402

EVIDENCE = Path(__file__).with_name("move-power-evidence.json")
ENTRY = ROOT / "tools/calc-bundler/entry.js"
SPEED_CONTRACT = ROOT / "tools/hns-move-mechanics/hns_speed_contract.json"
LIVE, RANDOM_POWER, POST, SITUATIONAL, GROWING = (
    "FIXED_SINGLE_HIT_LIVE_CONDITION", "FIXED_SINGLE_HIT_RANDOM_POWER", "FIXED_SINGLE_HIT_POST_DAMAGE_EFFECT",
    "FIXED_SINGLE_HIT_SITUATIONAL", "ESCALATING_THREE_HIT")
MOVES = {  # id: (symbol, name, effect, family, type, category, power, contact, flags, ability flags)
    167: ("MOVE_TRIPLE_KICK", "Triple Kick", "EFFECT_TRIPLE_KICK", GROWING, "Fighting", "Physical", 10, True, [], []),
    168: ("MOVE_THIEF", "Thief", "EFFECT_STEAL_ITEM", POST, "Dark", "Physical", 60, True, [], []),
    210: ("MOVE_FURY_CUTTER", "Fury Cutter", "EFFECT_FURY_CUTTER", LIVE, "Bug", "Physical", 40, True, [], ["slicingMove"]),
    217: ("MOVE_PRESENT", "Present", "EFFECT_PRESENT", RANDOM_POWER, "Normal", "Physical", 1, False, [], []),
    222: ("MOVE_MAGNITUDE", "Magnitude", "EFFECT_MAGNITUDE", RANDOM_POWER, "Ground", "Physical", 1, False, [], []),
    255: ("MOVE_SPIT_UP", "Spit Up", "EFFECT_SPIT_UP", LIVE, "Normal", "Special", 1, False, [], []),
    363: ("MOVE_NATURAL_GIFT", "Natural Gift", "EFFECT_NATURAL_GIFT", None, "Normal", "Physical", 1, False, [], []),
    374: ("MOVE_FLING", "Fling", "EFFECT_FLING", None, "Dark", "Physical", 1, False, [], []),
    497: ("MOVE_ECHOED_VOICE", "Echoed Voice", "EFFECT_ECHOED_VOICE", LIVE, "Normal", "Special", 40, False, ["soundMove"], []),
    514: ("MOVE_RETALIATE", "Retaliate", "EFFECT_RETALIATE", LIVE, "Normal", "Physical", 70, True, [], []),
    661: ("MOVE_STOMPING_TANTRUM", "Stomping Tantrum", "EFFECT_STOMPING_TANTRUM", LIVE, "Ground", "Physical", 75, True, [], []),
    736: ("MOVE_LASH_OUT", "Lash Out", "EFFECT_LASH_OUT", SITUATIONAL, "Dark", "Physical", 75, True, [], []),
    737: ("MOVE_POLTERGEIST", "Poltergeist", "EFFECT_POLTERGEIST", None, "Ghost", "Physical", 110, False, [], []),
    741: ("MOVE_TRIPLE_AXEL", "Triple Axel", "EFFECT_TRIPLE_KICK", GROWING, "Ice", "Physical", 20, True, [], []),
    763: ("MOVE_CHLOROBLAST", "Chloroblast", "EFFECT_CHLOROBLAST", POST, "Grass", "Special", 150, False, [], []),
    815: ("MOVE_RAGE_FIST", "Rage Fist", "EFFECT_RAGE_FIST", LIVE, "Ghost", "Physical", 50, True, [], ["punchingMove"]),
    843: ("MOVE_TEMPER_FLARE", "Temper Flare", "EFFECT_STOMPING_TANTRUM", LIVE, "Fire", "Physical", 75, True, [], []),
}
# Each counter's whole native domain (tools/hns-layout/group_d_domains.json).
COUNTERS = {210: range(6), 255: range(4), 497: range(5), 815: range(32), 514: range(3), 661: range(3), 843: range(3)}
TIMERS = {514: "hnsRetaliateTimer", 661: "hnsStompingTantrumTimer", 843: "hnsStompingTantrumTimer"}
CHERI, IRON_BALL, FLAME_PLATE, ADAMANT_CRYSTAL, BOOSTER_ENERGY = 514, 484, 250, 792, 764
DIALGA, IRON_TREADS = 483, 1376
MAGIC_ROOM, EMBARGO, PARADOX, FORM_ITEM = 1, 1 << 16, 1 << 17, 1 << 18  # the harness's packed `field` word

HARNESS = r"""
#include <stdint.h>
#include <stdio.h>
#include <stdbool.h>
typedef uint8_t u8; typedef uint16_t u16; typedef uint32_t u32; typedef int32_t s32; typedef uint32_t bool32; typedef u32 uq4_12_t;
#define TRUE 1
#define FALSE 0
#define min(a, b) ((a) < (b) ? (a) : (b))
#define UQ_4_12(n) ((uq4_12_t)((n) * 4096 + 0.5))
#define uq4_12_multiply(a, b) (((a) * (b) + 2048) / 4096)
enum BattlerId { ATTACKER, DEFENDER };
enum Ability { ABILITY_NONE, ABILITY_KLUTZ = 103 }; enum Item { ITEM_NONE, ITEM_ENIGMA_BERRY_E_READER = @E_READER@ };
enum { POCKET_OTHER, POCKET_BERRIES, POCKET_TM_HM }; enum { GEN_5 = 5, GEN_LATEST = 9 };
enum HoldEffect { HOLD_EFFECT_OTHER, HOLD_EFFECT_Z_CRYSTAL, HOLD_EFFECT_BOOSTER_ENERGY, HOLD_EFFECT_OGERPON_MASK };
enum { SPECIES_OGERPON = 1416 };
static const struct { u32 pocket, flingPower, importance, holdEffect, machine, movePower, mail; } gItemsInfo[] = { @ITEMS@ };
struct { bool32 isParadox; } gSpeciesInfo[1];
enum { STATUS_FIELD_MAGIC_ROOM = 1, STATUS_FIELD_GRASSY_TERRAIN = 64 };
enum { RNG_PRESENT, RNG_MAGNITUDE }; enum { CHECK_ALL };
enum { @EFFECTS@ };
struct { u32 item, species; struct { u32 furyCutterCounter, stockpileCounter; bool32 embargo; } volatiles; } gBattleMons[2];
struct { u32 magnitudeBasePower, presentBasePower, echoedVoiceCounter, flingItem; bool32 snatchedMoveIsUsed; struct { u32 stompingTantrumTimer; } battlerState[2]; }
    sBattleStruct, *gBattleStruct = &sBattleStruct;
struct { bool32 lashOutAffected; } gProtectStructs[2]; struct { u32 retaliateTimer; } gSideTimers[2];
struct { bool32 switchInCalc; } sAi, *gAiLogicData = &sAi; struct { u32 timesGotHit; } sParty;
struct Ctx { u32 battlerAtk, abilityAtk, fieldStatuses; };
static u32 gFieldStatuses, gMultiHitCounter, sRandom, sPocket, sAbility, gLastUsedItem; static bool32 sFormItem;
#define B_KLUTZ_FLING_INTERACTION GEN_LATEST
#define GetConfig(config) (config)
#define GetBattlerAbility(b) (sAbility)
#define GetItemTMHMIndex(item) (gItemsInfo[item].machine)
#define GetItemImportance(item) (gItemsInfo[item].importance)
#define GetItemFlingPower(item) (gItemsInfo[item].flingPower)
#define GetItemHoldEffect(item) (gItemsInfo[item].holdEffect)
#define ItemIdToBattleMoveId(item) (item)
#define GetMovePower(item) (gItemsInfo[item].movePower)
#define ItemIsMail(item) (gItemsInfo[item].mail)
#define DoesSpeciesUseHoldItemToChangeForm(species, item) (sFormItem)
#define GET_BASE_SPECIES_ID(species) (species)
#define RandomUniform(tag, lo, hi) (sRandom)
#define PREPARE_BYTE_NUMBER_BUFFER(buffer, digits, value) { (void)(value); }
#define GetBattlerPartyState(b) (&sParty)
#define GetMoveStrikeCount(m) (3)
#define GetItemPocket(item) ((item) == ITEM_NONE ? POCKET_OTHER : sPocket)
#define IsSemiInvulnerable(b, c) (FALSE)
#define BattleScript_ButItFailed (1)
@FUNCTIONS@
static u32 BasePower(u32 effect, u32 basePower)
{
    enum BattlerId battlerAtk = ATTACKER; u32 move = 0; (void)move;
    switch (effect)
    {
@POWER_CASES@
    default: break;
    }
    return basePower;
}
static u32 Modifier(u32 effect, struct Ctx *ctx)
{
    uq4_12_t modifier = UQ_4_12(1.0); u32 battlerAtk = ATTACKER, battlerDef = DEFENDER, atkSide = 0; (void)battlerDef;
    switch (effect)
    {
@MODIFIER_CASES@
    default: break;
    }
    return modifier;
}
static u32 Fails(u32 effect, struct Ctx *ctx)
{
    u32 battleScript = 0;
    switch (effect)
    {
@FAILURE_CASES@
    default: break;
    }
    return battleScript;
}
static u32 FlingFails(struct Ctx *ctx)
{
    u32 battleScript = 0;
    switch (EFFECT_FLING)
    {
@FLING_CASE@
    default: break;
    }
    return battleScript;
}
static u32 PoltergeistFails(void)
{
    u32 battleScript = 0, battlerDef = DEFENDER;
@POLTERGEIST@
    return battleScript;
}
int main(void)
{
    u32 kind, effect, power, value, item, ability, field;
    while (scanf("%u %u %u %u %u %u %u", &kind, &effect, &power, &value, &item, &ability, &field) == 7)
    {
        struct Ctx ctx = { ATTACKER, ability, field };
        gFieldStatuses = field & STATUS_FIELD_MAGIC_ROOM; sPocket = POCKET_BERRIES; sRandom = value;
        gBattleMons[ATTACKER].item = gBattleMons[DEFENDER].item = item;
        gBattleMons[ATTACKER].volatiles.embargo = (field >> 16) & 1;
        gSpeciesInfo[0].isParadox = (field >> 17) & 1; sFormItem = (field >> 18) & 1; sAbility = ability;
        gBattleMons[ATTACKER].volatiles.furyCutterCounter = gBattleMons[ATTACKER].volatiles.stockpileCounter = value;
        sBattleStruct.echoedVoiceCounter = sParty.timesGotHit = gSideTimers[0].retaliateTimer = value;
        sBattleStruct.battlerState[ATTACKER].stompingTantrumTimer = value;
        gProtectStructs[ATTACKER].lashOutAffected = value; gMultiHitCounter = 3 - value;
        u32 result = 0;
        if (kind == 0) result = BasePower(effect, power);
        else if (kind == 1) result = Modifier(effect, &ctx);
        else if (kind == 2) result = Fails(effect, &ctx);
        else if (kind == 3) result = PoltergeistFails();
        else if (kind == 4) { CalculateMagnitudeDamage(); result = sBattleStruct.magnitudeBasePower; }
        else if (kind == 6) result = FlingFails(&ctx) ? 0 : BasePower(EFFECT_FLING, power);
        else if (kind == 5) { Fails(EFFECT_PRESENT, &ctx); result = sBattleStruct.presentBasePower; }
        printf("%u\n", result);
    }
    return 0;
}
"""


def case_block(function: str, label: str, last: str | None = None) -> str:
    """The verbatim `case LABEL:` of a switch, up to the next case at the same indentation."""
    match = re.search(r"^( +)case " + label + r":.*?(?=^\1(?:case|default)\b|\Z)", function, re.S | re.M)
    if not match:
        raise SystemExit(f"missing case {label}")
    if last is None:
        return match.group(0)
    end = re.search(r"^( +)case " + last + r":.*?(?=^\1(?:case|default)\b|\Z)", function[match.start():], re.S | re.M)
    return function[match.start():match.start() + end.end()]


def lift(upstream: Path) -> dict[str, str]:
    util = (upstream / "src/battle_util.c").read_text(encoding="utf-8")
    resolution = (upstream / "src/battle_move_resolution.c").read_text(encoding="utf-8")
    power, after = (_extract_c_function(util, name) for name in ("CalcMoveBasePower", "CalcMoveBasePowerAfterModifiers"))
    failures = next(body for body in map(lambda m: _extract_c_function(resolution, m), re.findall(
        r"^static enum \w+ (Canceler\w+)\(struct BattleContext \*ctx\)$", resolution, re.M)) if "case EFFECT_PRESENT:" in body)
    poltergeist = re.search(r"if \(gBattleMons\[battlerDef\]\.item == ITEM_NONE\)\s*\{\s*battleScript = BattleScript_ButItFailed;\s*\}",
                            resolution[resolution.index("case EFFECT_POLTERGEIST:"):]).group(0)
    move_failure = _extract_c_function(resolution, "CancelerMoveFailure")
    return {
        "CanBattlerGetOrLoseItem": "static bool32 " + _extract_c_function(util, "CanBattlerGetOrLoseItem"),
        "GetFlingPowerFromItemId": "static u32 " + _extract_c_function(util, "GetFlingPowerFromItemId"),
        "CanFling": "static bool32 " + _extract_c_function(util, "CanFling"),
        "flingCase": case_block(move_failure, "EFFECT_FLING"),
        "CalcFuryCutterBasePower": "static u32 " + _extract_c_function(util, "CalcFuryCutterBasePower"),
        "CalculateMagnitudeDamage": "static void " + _extract_c_function(resolution, "CalculateMagnitudeDamage"),
        "powerCases": "".join(case_block(power, e) for e in (
            "EFFECT_FURY_CUTTER", "EFFECT_TRIPLE_KICK", "EFFECT_SPIT_UP", "EFFECT_ECHOED_VOICE", "EFFECT_LASH_OUT", "EFFECT_RAGE_FIST",
            "EFFECT_FLING")),
        "modifierCases": case_block(after, "EFFECT_RETALIATE") + case_block(after, "EFFECT_STOMPING_TANTRUM") +
            case_block(after, "EFFECT_MAGNITUDE", "EFFECT_EARTHQUAKE"),
        "failureCases": case_block(failures, "EFFECT_SPIT_UP") + case_block(failures, "EFFECT_NATURAL_GIFT") + case_block(failures, "EFFECT_PRESENT"),
        "poltergeist": poltergeist,
    }


def effect_order() -> list[str]:
    return sorted({move[2] for move in MOVES.values()} | {"EFFECT_EARTHQUAKE"})


def item_table(upstream: Path) -> tuple[list[str], int]:
    """Every gItemsInfo row as a harness initializer, and the e-Reader Enigma Berry's id."""
    items = item_operands.items
    ids, symbols, table, machine_power, mail = item_operands.read_items(upstream, items.find_cpp_bin(None))
    effects = {"HOLD_EFFECT_Z_CRYSTAL", "HOLD_EFFECT_BOOSTER_ENERGY", "HOLD_EFFECT_OGERPON_MASK"}
    rows = {}
    for key, entry in table:
        item = item_operands.resolve(key, symbols)
        value = lambda field: items._field_value(entry, field)  # noqa: E731
        number = lambda field: item_operands.resolve(value(field) or "0", symbols)  # noqa: E731
        pocket = (value("pocket") or "0").strip()
        effect = (value("holdEffect") or "").strip()
        rows[item] = "{%s, %d, %d, %s, %d, %d, %d}" % (
            pocket if pocket in ("POCKET_BERRIES", "POCKET_TM_HM") else "POCKET_OTHER", number("flingPower"), number("importance"),
            effect if effect in effects else "HOLD_EFFECT_OTHER", item in machine_power, machine_power.get(item, 0), item in mail)
    if sorted(rows) != list(range(len(rows))):
        raise SystemExit("gItemsInfo is not contiguous")
    return [rows[item] for item in range(len(rows))], ids["ITEM_ENIGMA_BERRY_E_READER"]


def run_pinned_c(parts: dict[str, str], rows: list[tuple], items: tuple[list[str], int]) -> list[int]:
    compiler = next((c for c in ("cc", "gcc", "clang") if shutil.which(c)), None)
    if compiler is None:
        raise SystemExit("a host C compiler is required to execute the pinned functions")
    source = (HARNESS.replace("@EFFECTS@", ", ".join(effect_order()))
              .replace("@ITEMS@", ", ".join(items[0])).replace("@E_READER@", str(items[1]))
              .replace("@FUNCTIONS@", "\n".join(parts[name] for name in (
                  "CalcFuryCutterBasePower", "CalculateMagnitudeDamage", "GetFlingPowerFromItemId", "CanBattlerGetOrLoseItem", "CanFling")))
              .replace("@FLING_CASE@", parts["flingCase"])
              .replace("@POWER_CASES@", parts["powerCases"]).replace("@MODIFIER_CASES@", parts["modifierCases"])
              .replace("@FAILURE_CASES@", parts["failureCases"]).replace("@POLTERGEIST@", parts["poltergeist"]))
    with tempfile.TemporaryDirectory(prefix="hns-move-power-") as work:
        path, binary = Path(work, "harness.c"), Path(work, "harness")
        path.write_text(source)
        subprocess.run([compiler, "-std=gnu11", "-O1", "-w", "-Werror=implicit-function-declaration", str(path), "-o", str(binary)],
                       check=True, timeout=60)
        text = "".join(" ".join(map(str, row)) + "\n" for row in rows)
        out = subprocess.run([str(binary)], input=text, capture_output=True, text=True, check=True, timeout=30).stdout
    values = list(map(int, out.split()))
    if len(values) != len(rows):
        raise SystemExit(f"pinned harness answered {len(values)} of {len(rows)} cases")
    return values


def generate(upstream: Path) -> dict:
    verify_git_commit(str(upstream))
    if _source_macro((upstream / "include/config/battle.h").read_text(encoding="utf-8"), "B_UPDATED_MOVE_DATA") != "GEN_LATEST":
        raise SystemExit("changed B_UPDATED_MOVE_DATA")
    lines = (upstream / "src/data/moves_info.h").read_text(encoding="utf-8").splitlines()
    bodies = {name: "\n".join(body) for name, body in _entry_body(lines, 0, len(lines))}
    for symbol, _, effect, _, move_type, category, power, _, _, _ in MOVES.values():
        want = {"effect": effect, "power": str(power), "priority": "0", "type": "TYPE_" + move_type.upper(),
                "category": "DAMAGE_CATEGORY_" + category.upper()}
        for field, value in want.items():
            found = re.search(r"\." + field + r"\s*=\s*([^,\n]+)", bodies[symbol])
            # B_UPDATED_MOVE_DATA is GEN_LATEST (checked above), so a `>= GEN_n` choice takes its first value.
            actual = re.sub(r"^B_UPDATED_MOVE_DATA >= GEN_\d \? (\w+) : \w+$", r"\1", found.group(1).strip()) if found else None
            if actual != value:
                raise SystemExit(f"changed or unreviewed {symbol}.{field}: {actual}, expected {value}")
    parts, items, effect = lift(upstream), item_table(upstream), {name: i for i, name in enumerate(effect_order())}
    rows: list[tuple] = []

    def ask(kind, name, power=0, value=0, item=0, ability=0, field=0) -> int:
        rows.append((kind, effect[name], power, value, item, ability, field))
        return len(rows) - 1

    at = {
        "counters": {str(i): [(ask(0, MOVES[i][2], MOVES[i][6], n), ask(1, MOVES[i][2], value=n)) for n in domain] for i, domain in COUNTERS.items()},
        "lashOut": [ask(0, "EFFECT_LASH_OUT", 75, n) for n in (0, 1)],
        "strikes": {str(i): [ask(0, "EFFECT_TRIPLE_KICK", MOVES[i][6], n) for n in range(3)] for i in (167, 741)},
        "magnitude": [ask(4, "EFFECT_MAGNITUDE", value=n) for n in range(100)],
        "present": [ask(5, "EFFECT_PRESENT", value=n) for n in range(256)],
        "grassyMagnitude": ask(1, "EFFECT_MAGNITUDE", field=64),
        "spitUpFails": [ask(2, "EFFECT_SPIT_UP", value=n) for n in range(4)],
        "naturalGiftFails": {label: ask(2, "EFFECT_NATURAL_GIFT", **kw) for label, kw in {
            "berry": {"item": CHERI}, "noItem": {}, "klutz": {"item": CHERI, "ability": 103},
            "embargo": {"item": CHERI, "field": 1 << 16}, "magicRoom": {"item": CHERI, "field": 1}}.items()},
        # 0 where CanFling refuses, else the power. Every item in an ordinary holder's hands, then each other reason to fail.
        "flingPower": [ask(6, "EFFECT_FLING", 1, item=item) for item in range(len(items[0]))],
        "flingBlockedPower": {label: ask(6, "EFFECT_FLING", 1, **kw) for label, kw in {
            "klutz": {"item": CHERI, "ability": 103}, "embargo": {"item": CHERI, "field": EMBARGO},
            "magicRoom": {"item": CHERI, "field": MAGIC_ROOM}, "paradoxBoosterEnergy": {"item": BOOSTER_ENERGY, "field": PARADOX},
            "formItem": {"item": ADAMANT_CRYSTAL, "field": FORM_ITEM}}.items()},
        "poltergeistFails": {"item": ask(3, "EFFECT_POLTERGEIST", item=481), "noItem": ask(3, "EFFECT_POLTERGEIST")},
    }
    values = run_pinned_c(parts, rows, items)

    def fill(node):
        if isinstance(node, dict):
            return {k: fill(v) for k, v in node.items()}
        if isinstance(node, (list, tuple)):
            return [fill(v) for v in node]
        return values[node]

    doc = fill(at)
    for name in ("magnitude", "present"):  # keep the executed distribution, not 356 separate rolls
        doc[name] = [[power, count] for power, count in sorted(Counter(doc[name]).items())]
    doc["flingItems"] = len(doc["flingPower"])
    doc["flingPower"] = {str(power): item_operands.ranges([i for i, p in enumerate(doc["flingPower"]) if p == power])
                         for power in sorted(set(doc["flingPower"]) - {0})}
    return {"pinnedCommit": PINNED_COMMIT, "sourceSha256": {k: hashlib.sha256(v.encode()).hexdigest() for k, v in parts.items()}, **doc}


def request(move_id: int, *, power: int | None = None, attacker: dict | None = None, defender: dict | None = None, **kwargs) -> dict:
    _, name, effect, family, move_type, category, source_power, contact, flags, ability_flags = MOVES[move_id]
    return make_req(
        move_id=move_id, move_name=name, move_effect=effect, move_family=family, move_type=move_type, move_category=category,
        move_power=source_power if power is None else power, makes_contact=contact, move_flags=flags, move_ability_flags=ability_flags,
        fixed_single_hit=family is not None and family != GROWING, atk_types=["Rock"], def_types=["Rock"] if move_id == 763 else ["Water"],
        extra_attacker={"hnsTransformed": False, "hnsRawItemId": 0, "hnsEmbargo": False, "hnsHoldEffectState": "ACTIVE_EXACT", **(attacker or {})},
        extra_defender={"hnsRawItemId": 0, "hnsEmbargo": False, "hnsHoldEffectState": "ACTIVE_EXACT", **(defender or {})}, **kwargs)


def held(item: int, effect: str) -> dict:
    return {"hnsRawItemId": item, "hnsEffectiveHoldEffect": effect}


def suppressed(item: int, **extra) -> dict:
    return {"hnsRawItemId": item, "hnsHoldEffectState": "SUPPRESSED_NONE", "hnsEffectiveHoldEffect": "HOLD_EFFECT_NONE", **extra}


EFFECTIVENESS = {"Fighting": 1.0, "Dark": 1.0, "Bug": 1.0, "Normal": 1.0, "Ground": 1.0, "Ghost": 1.0, "Ice": 0.5, "Fire": 0.5, "Grass": 2.0}


def rolls(power: int, effectiveness: float = 1.0) -> list[int]:
    """Sixteen rolls at Lv50 with 120 offence into 100 defence: the arithmetic the frozen corpus covers."""
    base = power * 120 * 22 // 100 // 50 + 2
    return [half_down(int(effectiveness * 4096), base * r // 100) if effectiveness != 1.0 else base * r // 100 for r in range(85, 101)]


def replays(doc: dict) -> tuple[list[dict], list[tuple[str, list | None]]]:
    """Every request with its exact expected damage list, or None where the engine must refuse it."""
    requests, expected = [], []

    def add(label, req, damage):
        requests.append(req)
        expected.append((label, damage))

    zero = [0] * 16
    for key, answers in doc["counters"].items():
        move_id, timer = int(key), TIMERS.get(int(key))
        for counter, (power, modifier) in enumerate(answers):
            label = f"{MOVES[move_id][1]} counter {counter}"
            effectiveness = EFFECTIVENESS[MOVES[move_id][4]]
            if timer:
                # Timer 2 exists only before the next menu, so the calculator refuses to show it.
                damage = rolls(half_down(modifier, power), effectiveness) if counter < 2 else None
                add(label, request(move_id, attacker={timer: counter}), damage)
            else:
                damage = zero if power == 0 else rolls(power, effectiveness)
                add(label, request(move_id, power=power), damage)
        if timer:
            add(f"{MOVES[move_id][1]} unread timer", request(move_id), None)
        else:
            top = max(power for power, _ in answers)
            add(f"{MOVES[move_id][1]} above its maximum", request(move_id, power=top + 10), None)
            add(f"{MOVES[move_id][1]} transformed", request(move_id, power=top, attacker={"hnsTransformed": True}), None)
    if any(bool(power) == bool(fails) for (power, _), fails in zip(doc["counters"]["255"], doc["spitUpFails"])):
        raise SystemExit("Spit Up must fail exactly when its resolved power is 0")
    add("Lash Out at the menu", request(736), rolls(doc["lashOut"][0]))
    add("Lash Out claiming the doubled power", request(736, power=doc["lashOut"][1]), None)
    add("Thief", request(168), rolls(60))
    add("Chloroblast", request(763), rolls(150, 2.0))
    for name, move_id in (("magnitude", 222), ("present", 217)):
        weights = [(power, count) for power, count in doc[name] if power]
        divisor = min(count for _, count in weights) if name == "magnitude" else 2
        if any(count % divisor for _, count in weights):
            raise SystemExit(f"{name} weights do not reduce")
        # Present has no terrain case; Magnitude is replayed on both fields.
        terrains = [(name, 0, 4096)] + ([(name + " in Grassy Terrain", 64, doc["grassyMagnitude"])] if move_id == 222 else [])
        for label, field, grass in terrains:
            damage = sorted(roll for power, count in weights for roll in rolls(half_down(grass, power)) * (count // divisor))
            add(label, request(move_id, field_statuses=field), damage)
        add(f"{name} with a claimed power", request(move_id, power=weights[0][0]), None)
    for label, fails in doc["poltergeistFails"].items():
        add(f"Poltergeist {label}", request(737, defender=held(481, "HOLD_EFFECT_FOCUS_SASH") if label == "item" else {}), zero if fails else rolls(110))
    add("Poltergeist unread item", request(737, defender={"hnsRawItemId": None}), None)
    states = {"noItem": ({}, 0), "embargo": (suppressed(CHERI, hnsEmbargo=True), 0),
              "klutz": (suppressed(CHERI, ability="Klutz", hnsEffectiveAbilityId=103), 0),
              "magicRoom": (suppressed(CHERI), 1)}
    for label, (attacker, field) in states.items():
        if not doc["naturalGiftFails"][label]:
            raise SystemExit(f"pinned Natural Gift works with {label}")
        failed = request(363, attacker=attacker, defender=suppressed(0) if field else {}, field_statuses=field)
        if attacker:  # an unusable berry still sets the type
            add(f"Natural Gift {label} without its berry's type", copy.deepcopy(failed), None)
            failed["move"]["overrides"]["type"] = "Fire"
        add(f"Natural Gift {label}", failed, zero)
    if doc["naturalGiftFails"]["berry"]:
        raise SystemExit("pinned Natural Gift fails with a berry")
    berry = request(363, attacker=held(CHERI, "HOLD_EFFECT_CURE_PAR"))
    berry["move"]["overrides"]["type"] = "Fire"
    add("Natural Gift with a Cheri Berry", berry, rolls(80, 0.5))
    add("Natural Gift unread item", request(363, attacker={"hnsRawItemId": None}), None)
    add_fling(doc, add, states)
    for key, powers in doc["strikes"].items():
        move_id = int(key)
        for hp in (200, 30):
            add(f"{MOVES[move_id][1]} at {hp} HP", growing(move_id, hp), [rolls(power, EFFECTIVENESS[MOVES[move_id][4]]) for power in powers])
        forged = growing(move_id, 200)
        forged["hnsRepeatedStrikeNominalCounts"] = [3]
        add(f"{MOVES[move_id][1]} claiming three sure strikes", forged, None)
    return requests, expected


def add_fling(doc: dict, add, states: dict) -> None:
    """Every catalogue item, compared by power (a held item may also boost the hit), then the damage and the failures."""
    zero, dialga, treads = [0] * 16, {"hnsSpeciesId": DIALGA, "hnsBaseSpeciesId": DIALGA}, {"hnsSpeciesId": IRON_TREADS, "hnsBaseSpeciesId": IRON_TREADS}
    machamp, hold = {"hnsSpeciesId": 68, "hnsBaseSpeciesId": 68}, json.loads(SPEED_CONTRACT.read_text())["holdEffects"]
    plates = json.loads(re.search(r"^  plates: (.*),$", ENTRY.read_text(), re.M).group(1))
    power_of = {}
    for power, spec in doc["flingPower"].items():
        for low, _, high in (part.partition("-") for part in spec.split(",")):
            power_of.update({item: int(power) for item in range(int(low), int(high or low) + 1)})

    def fling(item, species, **extra):
        operands = dict(zip(("hnsItemType", "hnsHoldEffectParam"), plates.get(str(item), ())))
        operands["hnsAbilityShield"] = hold[str(item)] == "HOLD_EFFECT_ABILITY_SHIELD"
        return request(374, attacker={**species, **held(item, hold[str(item)]), **operands, **extra}, defender={"hnsSpeciesId": 9})

    for item in range(1, doc["flingItems"]):
        add(f"Fling item {item}", fling(item, machamp), power_of.get(item))
    for item in (CHERI, IRON_BALL, FLAME_PLATE):
        add(f"Fling damage with item {item}", fling(item, machamp), rolls(power_of[item]))
    for label, (attacker, field) in states.items():
        if doc["flingBlockedPower"].get(label, 0) or label == "noItem" and 0 in power_of:
            raise SystemExit(f"pinned Fling works with {label}")
        add(f"Fling {label}", request(374, attacker=attacker, defender=suppressed(0) if field else {}, field_statuses=field), zero)
    for label, item, holder in (("paradoxBoosterEnergy", BOOSTER_ENERGY, treads), ("formItem", ADAMANT_CRYSTAL, dialga)):
        if doc["flingBlockedPower"][label]:
            raise SystemExit(f"pinned Fling works with {label}")
        add(f"Fling {label}", fling(item, holder), None)
    add("Fling unread item", request(374, attacker={"hnsRawItemId": None}), None)


def growing(move_id: int, hp: int) -> dict:
    side = {"hnsSubstitute": False, "hnsEndured": False, "hnsAbilityShield": False}
    req = request(move_id, def_hp=hp, attacker={**side, "hnsSureHitOnDefender": False, "hnsUsedMicleBerry": False},
                  defender={**side, "hnsGlaiveRush": False, "hnsTelekinesis": False, "hnsForesight": False, "hnsMiracleEye": False, "hp": hp, "maxHP": 200, "hnsActiveGimmick": 0, "hnsProtectedMethod": 0, "hnsChosenMove": 33})
    req["move"]["overrides"]["ateBoost"] = False
    req.update(hnsObservedBattlersCount=2, hnsRepeatedStrikePhaseSettled=True, hnsRepeatedStrikeElectrified=False,
               hnsRepeatedStrikeOptionStyle="PER_MOVE_SPLIT", hnsRepeatedStrikeCountMode="ACCURACY_PER_STRIKE",
               hnsRepeatedStrikeNominalCounts=[1, 2, 3])
    return req


def check(doc: dict) -> str:
    requests, expected = replays(doc)
    responses = run_bundle(requests)
    if len(responses) != len(expected):
        raise SystemExit("the shipped bundle did not answer every case")
    refused = 0
    for (label, damage), req, response in zip(expected, requests, responses):
        if damage is None:
            refused += 1
            if response.get("success") is not False:
                raise SystemExit(f"{label}: must be refused, got {response}")
            continue
        if not response.get("success"):
            raise SystemExit(f"{label}: refused: {response.get('error')}")
        if isinstance(damage, int):
            if response["movePower"] != damage:
                raise SystemExit(f"{label}: pinned power {damage}, shipped {response['movePower']}")
            continue
        if "repeatedStrike" not in response:
            if response["damage"] != damage or response["range"] != [damage[0], damage[-1]]:
                raise SystemExit(f"{label}: pinned {damage}, shipped {response}")
            continue
        sequence, hp = response["repeatedStrike"], req["defender"]["hpAtHit"]
        if [sequence["firstStrikeRolls"], *sequence["laterStrikeRolls"]] != damage:
            raise SystemExit(f"{label}: pinned strikes {damage}, shipped {sequence}")
        totals = [[min(hp, sum(strike[i] for strike in damage[:n])) for i in (0, -1)] for n in sequence["nominalCounts"]]
        if totals != [[total["minHpLoss"], total["maxHpLoss"]] for total in sequence["totals"]]:
            raise SystemExit(f"{label}: totals {totals}, shipped {sequence['totals']}")
    return f"{len(expected) - refused} pinned-C cases match the shipped bundle exactly, {refused} unproven or malformed cases refused"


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
            raise SystemExit("move-power-evidence.json is stale relative to the pinned source")
        summary = check(doc)
    print(f"Move-power evidence: {summary}")


if __name__ == "__main__":
    main()
