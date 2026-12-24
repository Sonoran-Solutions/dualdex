#!/usr/bin/env python3
"""Generate the item operands of H&S 2.0.5's item-dependent moves from the pinned source.

Knock Off, Acrobatics, Natural Gift, Fling, Judgment, Techno Blast and Multi-Attack read the held item. The tables they need are
derived from the preprocessed pinned build and written twice, once for the Kotlin capability
authority and once for the independent QuickJS revalidation:

  app/src/main/java/com/dualdex/pokemon/hns/Hns205ItemMoveOperands.kt   (whole file)
  tools/calc-bundler/entry.js                                          (marked block)

Usage:
  generate_hns_item_move_operands.py --upstream-dir <pokehns-expansion> [--cpp-bin <cpp>] [--check]
"""
import argparse
import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools/hns-items"))
import generate_hns_items as items  # noqa: E402

KOTLIN = ROOT / "app/src/main/java/com/dualdex/pokemon/hns/Hns205ItemMoveOperands.kt"
ENTRY = ROOT / "tools/calc-bundler/entry.js"
BEGIN = "// BEGIN GENERATED H&S item-move operands (tools/hns-calc-census/generate_hns_item_move_operands.py)"
END = "// END GENERATED H&S item-move operands"
# DoesSpeciesUseHoldItemToChangeForm (src/battle_util.c:8602).
FORM_METHODS = {
    "FORM_CHANGE_BATTLE_MEGA_EVOLUTION_ITEM", "FORM_CHANGE_BATTLE_PRIMAL_REVERSION",
    "FORM_CHANGE_BATTLE_ULTRA_BURST", "FORM_CHANGE_ITEM_HOLD", "FORM_CHANGE_BEGIN_BATTLE",
}

# Items whose secondary type becomes the type of Judgment, Techno Blast and Multi-Attack.
TYPE_ITEM_COUNTS = {"HOLD_EFFECT_PLATE": 17, "HOLD_EFFECT_DRIVE": 4, "HOLD_EFFECT_MEMORY": 17}


def fail(message):
    raise items.GenerationError(message)


def strip_markers(text):
    return re.sub(r"(?m)^\s*#.*$", "", text)


def resolve(expr, symbols):
    return items._eval_simple_expr(expr.strip(), symbols)


def definition(text, name):
    """Offset of the initialized definition of array [name], never its extern declaration."""
    match = re.search(re.escape(name) + r"\[[^\]]*\]\s*=\s*\{", text)
    if not match:
        fail(f"no initialized definition of {name}")
    return match.start()


def braced(text, start):
    """The body of the first brace block at or after [start]."""
    opening = text.index("{", start)
    depth = 0
    for pos in range(opening, len(text)):
        depth += {"{": 1, "}": -1}.get(text[pos], 0)
        if depth == 0:
            return text[opening + 1:pos]
    fail("unterminated initializer")


def read_items(upstream, cpp):
    """(ids, symbols, gItemsInfo rows, TM/HM move power by item, ItemIsMail ids) of the preprocessed source."""
    # The enum is read from the full translation unit: its TM/HM aliases depend on IS_HNS, which the
    # constants header alone does not define.
    item_c = strip_markers(items.run_cpp(cpp, str(upstream), "src/item.c"))
    ids, count = items.parse_item_enum(item_c)
    symbols = items.parse_all_enum_symbols(item_c)
    symbols.update(ids)
    table = items.extract_designated_entries(
        item_c, definition(item_c, "gItemsInfo"), r"[A-Za-z0-9_]+", "gItemsInfo")
    if len({resolve(k, symbols) for k, _ in table}) != count:
        fail(f"gItemsInfo has {len(table)} rows for {count} items")

    # gTMHMItemMoveIds: [index] = { ITEM_TM_x, MOVE_x }
    machines = {}
    body = braced(item_c, definition(item_c, "gTMHMItemMoveIds"))
    for item, move in re.findall(r"\{\s*(ITEM_[A-Z0-9_]+)\s*,\s*(MOVE_[A-Z0-9_]+)\s*\}", body):
        if item != "ITEM_NONE":
            machines[ids[item]] = move
    if len(machines) < 50:
        fail(f"only {len(machines)} TM/HM move mappings")

    move_c = strip_markers(items.run_cpp(cpp, str(upstream), "src/move.c"))
    move_symbols = items.parse_all_enum_symbols(move_c)
    move_power = {}
    for key, entry in items.extract_designated_entries(
            move_c, definition(move_c, "gMovesInfo"), r"[A-Za-z0-9_]+", "gMovesInfo"):
        power = items._field_value(entry, "power")
        move_power[key] = resolve(power, move_symbols) if power else 0

    mail_c = strip_markers(items.run_cpp(cpp, str(upstream), "src/mail_data.c"))
    mail_body = braced(mail_c, re.search(r"ItemIsMail\(enum Item \w+\)\s*\{", mail_c).start())
    mail = {ids[s] for s in re.findall(r"case\s+(ITEM_[A-Z0-9_]+)\s*:", mail_body)}
    if not mail:
        fail("ItemIsMail names no item")
    return ids, symbols, table, {item: move_power.get(move, 0) for item, move in machines.items()}, mail


def extract(upstream, cpp):
    ids, symbols, table, machine_power, mail = read_items(upstream, cpp)
    fling, berries, effects, gems, type_items, plates = {}, set(), {}, {}, {}, {}
    for key, entry in table:
        item = resolve(key, symbols)
        pocket = (items._field_value(entry, "pocket") or "0").strip()
        effects[item] = (items._field_value(entry, "holdEffect") or "HOLD_EFFECT_NONE").strip()
        if pocket == "POCKET_BERRIES":
            berries.add(item)
        if effects[item] == "HOLD_EFFECT_GEMS":
            gem_type = re.search(r"\bTYPE_([A-Z]+)\b", items._field_value(entry, "secondaryId") or "")
            param = items._field_value(entry, "holdEffectParam")
            if not gem_type or not param:
                fail(f"Gem {key} has no pinned type or parameter")
            gems[item] = (gem_type.group(1).capitalize(), resolve(param, symbols))
        if effects[item] in TYPE_ITEM_COUNTS:
            # EFFECT_CHANGE_TYPE_ON_ITEM returns GetItemSecondaryId(heldItem) (src/battle_main.c:6284).
            item_type = re.search(r"\bTYPE_([A-Z]+)\b", items._field_value(entry, "secondaryId") or "")
            if not item_type:
                fail(f"{key} has no pinned secondary type")
            type_items[item] = item_type.group(1).capitalize()
        if effects[item] == "HOLD_EFFECT_PLATE":
            plates[item] = resolve(items._field_value(entry, "holdEffectParam") or "0", symbols)
        if item == 0:
            continue
        importance = items._field_value(entry, "importance")
        importance = resolve(importance, symbols) if importance else 0
        if pocket == "POCKET_TM_HM":
            # GetFlingPowerFromItemId + CanFling's reusable-machine refusal.
            power = machine_power.get(item, 0)
            power = power if power > 1 else 10
            if item in machine_power and importance == 1:
                power = 0
        else:
            raw = items._field_value(entry, "flingPower")
            power = resolve(raw, symbols) if raw else 0
        if power:
            fling[item] = power

    battle_util = strip_markers(items.run_cpp(cpp, str(upstream), "src/battle_util.c"))
    first_berry = min(berries)
    gifts = {}
    gift_body = braced(battle_util, definition(battle_util, "gNaturalGiftTable"))
    for index, move_type, power in re.findall(
            r"\[([^\]]*)\]\s*=\s*\{\s*TYPE_([A-Z]+)\s*,\s*(\d+)\s*\}", gift_body):
        symbol = re.search(r"ITEM_[A-Z0-9_]+", index).group(0)
        if ids[symbol] not in berries:
            fail(f"{symbol} has a Natural Gift row outside the Berries pocket")
        gifts[ids[symbol]] = (move_type.capitalize(), int(power))
    if first_berry not in gifts:
        fail("the first berry has no Natural Gift row")

    fixed = mail | {ids["ITEM_ENIGMA_BERRY_E_READER"]}
    fixed |= {i for i, e in effects.items() if e == "HOLD_EFFECT_Z_CRYSTAL"}
    booster = sorted(i for i, e in effects.items() if e == "HOLD_EFFECT_BOOSTER_ENERGY")
    masks = sorted(i for i, e in effects.items() if e == "HOLD_EFFECT_OGERPON_MASK")

    pokemon_c = strip_markers(items.run_cpp(cpp, str(upstream), "src/pokemon.c"))
    form_items = {}
    for match in re.finditer(r"const struct FormChange (s\w+)\[\]\s*=\s*\{", pokemon_c):
        held = set()
        for row in items._split_top_level_commas(braced(pokemon_c, match.start())):
            fields = [f.strip() for f in row.strip().strip("{}").split(",")]
            if fields[0] in FORM_METHODS and len(fields) > 2 and fields[2] in ids:
                held.add(ids[fields[2]])
            elif fields[0] in FORM_METHODS and len(fields) > 2 and fields[2] not in ("0", ""):
                fail(f"unresolved form-change item {fields[2]} in {match.group(1)}")
        form_items[match.group(1)] = frozenset(held - {0})
    species_by_items, paradox = {}, set()
    rows = items.extract_designated_entries(
        pokemon_c, definition(pokemon_c, "gSpeciesInfo"), r"\d+", "gSpeciesInfo")
    if len(rows) < 1000:
        fail(f"gSpeciesInfo has only {len(rows)} rows")
    for key, entry in rows:
        species = int(key)
        value = items._field_value(entry, "isParadox")
        if value and value.strip() in ("1", "TRUE", "true"):
            paradox.add(species)
        form = items._field_value(entry, "formChangeTable")
        if form and form.strip() not in ("NULL", "((void *)0)", "((void*)0)"):
            name = form.strip()
            if name not in form_items:
                fail(f"unknown form-change table {name}")
            if form_items[name]:
                species_by_items.setdefault(form_items[name], set()).add(species)
    counts = {effect: sum(effects[i] == effect for i in type_items) for effect in TYPE_ITEM_COUNTS}
    if counts != TYPE_ITEM_COUNTS:
        fail(f"changed type-changing items: {counts}")
    if set(plates.values()) != {20}:
        fail(f"a Plate no longer boosts its type by 20%: {plates}")
    if len(gems) != 18:
        fail(f"{len(gems)} type Gems, expected 18")
    if not paradox:
        fail("no Paradox species found")

    by_power = {}
    for item, power in fling.items():
        by_power.setdefault(power, set()).add(item)
    return {
        "fling": {p: sorted(v) for p, v in sorted(by_power.items())},
        "gifts": dict(sorted(gifts.items())),
        "gems": dict(sorted(gems.items())),
        "types": dict(sorted(type_items.items())),
        "plates": {i: (type_items[i], p) for i, p in sorted(plates.items())},
        "fixed": sorted(fixed),
        "forms": sorted((sorted(s), sorted(i)) for i, s in species_by_items.items()),
        "booster": booster, "masks": masks, "paradox": sorted(paradox),
    }


def ranges(values):
    out = []
    for value in values:
        if out and out[-1][1] == value - 1:
            out[-1][1] = value
        else:
            out.append([value, value])
    return ",".join(str(a) if a == b else f"{a}-{b}" for a, b in out)


def render_kotlin(d):
    lines = [
        "// Generated by tools/hns-calc-census/generate_hns_item_move_operands.py; do not edit.",
        f"// Pinned source: {items.PINNED_COMMIT}",
        "package com.dualdex.pokemon.hns",
        "",
        "/**",
        " * Raw held-item operands of the item-dependent H&S moves: GetFlingPowerFromItemId/CanFling,",
        " * gNaturalGiftTable and CanBattlerGetOrLoseItem (src/battle_util.c). Every set is an exact",
        " * pinned table; an item outside it has no known operand and must fail closed.",
        " */",
        "internal object Hns205ItemMoveOperands {",
        "    data class NaturalGift(val type: String, val power: Int)",
        "",
        "    private fun ids(spec: String): Set<Int> = spec.split(',').flatMapTo(LinkedHashSet()) { part ->",
        "        val bounds = part.split('-').map(String::toInt)",
        "        bounds.first()..bounds.last()",
        "    }",
        "",
        "    /** Fling power by item; reusable machines and zero-power items are absent. */",
        "    val flingPowerById: Map<Int, Int> = listOf(",
    ]
    lines += [f'        {p} to "{ranges(v)}",' for p, v in d["fling"].items()]
    lines += [
        "    ).flatMap { (power, spec) -> ids(spec).map { it to power } }.toMap()",
        "",
        "    val naturalGiftById: Map<Int, NaturalGift> = mapOf(",
    ]
    lines += [f'        {i} to NaturalGift("{t}", {p}),' for i, (t, p) in d["gifts"].items()]
    lines += [
        "    )",
        "",
        "    /** Type a held Plate, Drive or Memory gives Judgment, Techno Blast or Multi-Attack. */",
        "    val typeByItemId: Map<Int, String> = mapOf(",
    ]
    lines += [f'        {i} to "{t}",' for i, t in d["types"].items()]
    lines += [
        "    )",
        "",
        "    /** Mail, the e-Reader Enigma Berry and Z-Crystals: never removable from any holder. */",
        f'    val neverRemovableItemIds: Set<Int> = ids("{ranges(d["fixed"])}")',
        "",
        f'    val boosterEnergyItemIds: Set<Int> = ids("{ranges(d["booster"])}")',
        f'    val ogerponMaskItemIds: Set<Int> = ids("{ranges(d["masks"])}")',
        f'    val paradoxSpeciesIds: Set<Int> = ids("{ranges(d["paradox"])}")',
        "",
        "    /** DoesSpeciesUseHoldItemToChangeForm: holder species -> items that change its form. */",
        "    val formChangeItemIdsBySpecies: Map<Int, Set<Int>> = listOf(",
    ]
    lines += [f'        "{ranges(s)}" to "{ranges(i)}",' for s, i in d["forms"]]
    lines += [
        "    ).flatMap { (species, held) -> ids(held).let { set -> ids(species).map { it to set } } }.toMap()",
        "}",
        "",
    ]
    return "\n".join(lines)


def render_js(d):
    gifts = {str(i): [t, p] for i, (t, p) in d["gifts"].items()}
    gems = {str(i): [t, p] for i, (t, p) in d["gems"].items()}
    plates = {str(i): [t, p] for i, (t, p) in d["plates"].items()}
    fling = [[p, ranges(v)] for p, v in d["fling"].items()]
    forms = [[ranges(s), ranges(i)] for s, i in d["forms"]]
    dump = lambda v: json.dumps(v, separators=(",", ":"))  # noqa: E731
    return "\n".join([
        BEGIN,
        f"const HNS_ITEM_MOVE_OPERANDS = {{",
        f"  fling: {dump(fling)},",
        f"  naturalGift: {dump(gifts)},",
        f"  gems: {dump(gems)},",
        f"  plates: {dump(plates)},",
        f"  types: {dump({str(i): t for i, t in d['types'].items()})},",
        f"  neverRemovable: {dump(ranges(d['fixed']))},",
        f"  boosterEnergy: {dump(ranges(d['booster']))},",
        f"  ogerponMasks: {dump(ranges(d['masks']))},",
        f"  paradoxSpecies: {dump(ranges(d['paradox']))},",
        f"  formChange: {dump(forms)}",
        "};",
        END,
    ])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--upstream-dir", required=True)
    parser.add_argument("--cpp-bin")
    parser.add_argument("--check", action="store_true")
    args = parser.parse_args()
    upstream = Path(args.upstream_dir)
    items.verify_git_commit(str(upstream))
    data = extract(upstream, items.find_cpp_bin(args.cpp_bin))
    kotlin, block = render_kotlin(data), render_js(data)
    entry = ENTRY.read_text()
    if entry.count(BEGIN) != 1 or entry.count(END) != 1:
        fail("entry.js must contain exactly one generated operand block")
    head, rest = entry.split(BEGIN)
    updated = head + block + rest.split(END)[1]
    if args.check:
        if not KOTLIN.exists() or KOTLIN.read_text() != kotlin or entry != updated:
            fail("generated item-move operands are stale")
    else:
        KOTLIN.write_text(kotlin)
        ENTRY.write_text(updated)
    print(f"item-move operands: {sum(map(len, data['fling'].values()))} fling, {len(data['gifts'])} "
          f"Natural Gift, {len(data['fixed'])} never removable, {len(data['forms'])} form groups, "
          f"{len(data['paradox'])} Paradox species")


if __name__ == "__main__":
    try:
        main()
    except (items.GenerationError, OSError) as exc:
        print(f"error: {exc}", file=sys.stderr)
        sys.exit(1)
