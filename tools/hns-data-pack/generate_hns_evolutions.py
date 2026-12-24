#!/usr/bin/env python3
"""Generate the H&S 2.0.5 evolution table from the pinned, preprocessed gSpeciesInfo."""
import argparse
import re
import sys
from pathlib import Path

import generate_hns_data_pack as data_pack

ROOT = Path(__file__).resolve().parents[2]
OUTPUT = ROOT / "app/src/main/java/com/dualdex/pokemon/hns/Hns205Evolutions.kt"
CHUNK = 120

# include/regions.h GetRegionForSectionId() can only return these regions in this build, so a rule that
# requires another region can never fire and a rule that excludes one is unconditional.
REACHABLE_REGIONS = {"REGION_HISUI", "REGION_JOHTO", "REGION_KANTO", "REGION_ALOLA", "REGION_HOENN"}
TIMES = {
    ("IF_TIME", "TIME_DAY"): "during the day",
    ("IF_TIME", "TIME_EVENING"): "in the evening",
    ("IF_TIME", "TIME_NIGHT"): "at night",
    ("IF_NOT_TIME", "TIME_NIGHT"): "at any time except night",
}
# EVO_SPIN's parameter is an enum EvoSpinDirections (include/constants/pokemon.h), matched exactly.
# src/field_player_avatar.c: every turn sets spinTimeout = 60, and UpdateSpinData keeps counting VBlanksSpinning
# until it runs out, so the count is the time from first to last turn plus 60 frames. CanTriggerSpinEvolution
# then compares VBlanksSpinning / 60 with 5 and 10, i.e. 4 and 9 seconds of actual turning.
SPIN_TIMEOUT = "including the 1 second after the last turn"
SPIN_UNDER_5 = f"for less than 4 seconds (under 5 counted, {SPIN_TIMEOUT})"
SPIN_5_TO_10 = f"for at least 4 but under 9 seconds (5 to under 10 counted, {SPIN_TIMEOUT})"
SPINS = {
    "SPIN_CW_SHORT": "by a short clockwise spin",
    "SPIN_CW_LONG": f"by spinning clockwise {SPIN_5_TO_10}",
    "SPIN_CCW_SHORT": f"by spinning counterclockwise {SPIN_UNDER_5}",
    "SPIN_CCW_LONG": f"by spinning counterclockwise {SPIN_5_TO_10}",
    "SPIN_EITHER": f"by spinning in either direction for at least 9 seconds (10 or more counted, {SPIN_TIMEOUT})",
}
# SPIN_CW_SHORT and EVO_NONE are both 0, and CanTriggerSpinEvolution skips the party check on EVO_NONE.
CW_SHORT_BUG = "H&S 2.0.5 bug: the game gives this spin the same value as no evolution, so it never triggers"
WEATHERS = {"WEATHER_RAIN": "in rain", "WEATHER_FOG": "in fog"}


def fail(message):
    raise ValueError(message)


def title(symbol, prefix):
    if not symbol.startswith(prefix):
        fail(f"expected a {prefix}* symbol, got {symbol!r}")
    return symbol[len(prefix):].replace("_", " ").title()


def parse_enum(output, prefix):
    """Numeric values of `PREFIX_X = <int | PREFIX_Y>` / implicit enumerators in the preprocessed source."""
    marker = re.search(r"\b" + prefix + r"NONE\s*(?:=\s*0\s*)?,", output)
    if not marker:
        fail(f"no {prefix}* enum in preprocessed source")
    body = output[marker.start():output.index("}", marker.start())]
    body = re.sub(r"^\s*#.*$", "", body, flags=re.M)
    values, previous = {}, -1
    for entry in body.split(","):
        entry = entry.strip()
        if not entry:
            continue
        m = re.fullmatch(r"(\w+)(?:\s*=\s*(.+))?", entry, re.S)
        if not m:
            fail(f"unparsed enumerator {entry!r}")
        name, raw = m.group(1), m.group(2)
        if raw is None:
            value = previous + 1
        elif re.fullmatch(r"\d+", raw.strip()):
            value = int(raw)
        else:
            value = resolve_sum(raw, values)
        if value is None:
            break  # Trailing bookkeeping constants; anything a rule needs is checked on lookup.
        values[name] = previous = value
    return values


def resolve_sum(raw, values):
    total = 0
    for term in raw.replace("(", " ").replace(")", " ").split("+"):
        term = term.strip()
        if term.isdigit():
            total += int(term)
        elif term in values:
            total += values[term]
        else:
            return None
    return total


def parse_weathers(upstream):
    text = (Path(upstream) / "include/constants/weather.h").read_text()
    out = {}
    for name, value in re.findall(r"#define\s+(WEATHER_\w+)\s+(\d+)\b", text):
        out[int(value)] = name
    return out


def kstr(text):
    return '"' + text.replace("\\", "\\\\").replace('"', '\\"').replace("$", "\\$") + '"'


class Renderer:
    def __init__(self, species_names, items, moves, weathers):
        self.names, self.items, self.moves, self.weathers = species_names, items, moves, weathers

    def lookup(self, table, symbol):
        if symbol not in table:
            fail(f"unresolved constant {symbol}")
        return table[symbol]

    def threshold(self, raw):
        m = re.fullmatch(r"\(\((\d+) >= (\d+)\) \? (\d+) : (\d+)\)|(\d+)", raw)
        if not m:
            fail(f"unparsed friendship threshold {raw!r}")
        if m.group(5):
            return int(m.group(5))
        return int(m.group(3)) if int(m.group(1)) >= int(m.group(2)) else int(m.group(4))

    def condition(self, kind, args):
        """Kotlin expression, None when always true, or False when never satisfiable in this build."""
        def there(text, routine=False):
            return f"at({kstr(text)}{', routine = true' if routine else ''})"

        if (kind, args[0] if args else None) in TIMES:
            return there(TIMES[(kind, args[0])], True)
        if kind == "IF_MIN_FRIENDSHIP":
            return f"MinFriendship({self.threshold(args[0])})"
        if kind == "IF_KNOWS_MOVE":
            return f"KnowsMove({self.lookup(self.moves, args[0])})"
        if kind == "IF_HOLD_ITEM":
            return f"HoldsItem({self.lookup(self.items, args[0])})"
        if kind == "IF_GENDER":
            return f"Gender(female = {({'0x00': 'false', '0xFE': 'true'})[args[0]]})"
        if kind in ("IF_ATK_GT_DEF", "IF_ATK_EQ_DEF", "IF_ATK_LT_DEF"):
            return f"AttackVsDefense({({'GT': 1, 'EQ': 0, 'LT': -1})[kind[7:9]]})"
        if kind.startswith("IF_PID_"):
            size, name = (10, "UpperPidMod10") if "UPPER_MODULO_10" in kind else (100, "PidMod100")
            n = int(args[0])
            low, high = {"GT": (n + 1, size - 1), "EQ": (n, n), "LT": (0, n - 1)}[kind[-2:]]
            return f"{name}({low}, {high})"
        if kind in ("IF_AMPED_NATURE", "IF_LOW_KEY_NATURE"):
            return f"AmpedNature({'true' if kind == 'IF_AMPED_NATURE' else 'false'})"
        if kind == "IF_REGION":
            return there(f"in {title(args[0], 'REGION_')}") if args[0] in REACHABLE_REGIONS else False
        if kind == "IF_NOT_REGION":
            return there(f"outside {title(args[0], 'REGION_')}", True) if args[0] in REACHABLE_REGIONS else None
        if kind == "IF_IN_MAPSEC":
            return there(f"in {title(args[0], 'MAPSEC_')}")
        if kind == "IF_IN_MAP":
            return there(f"in {title(args[0], 'MAP_')}")
        if kind == "IF_WEATHER":
            return there(WEATHERS[self.weathers[int(args[0])].replace("_HORIZONTAL", "").replace("_DIAGONAL", "")])
        if kind == "IF_MIN_BEAUTY":
            return there(f"with Beauty {args[0]} or more")
        if kind == "IF_SPECIES_IN_PARTY":
            return there(f"with {self.names[int(args[0])]} in the party")
        if kind == "IF_TYPE_IN_PARTY":
            return there(f"with a {title(args[0], 'TYPE_')}-type in the party")
        if kind == "IF_TRADE_PARTNER_SPECIES":
            return there(f"for {self.names[int(args[0])]}")
        if kind == "IF_RECOIL_DAMAGE_GE":
            return there(f"after taking {args[0]} recoil damage without fainting")
        if kind == "IF_CURRENT_DAMAGE_GE":
            return there(f"while missing {args[0]} or more HP")
        if kind == "IF_CRITICAL_HITS_GE":
            return there(f"after landing {args[0]} critical hits in one battle")
        if kind == "IF_USED_MOVE_X_TIMES":
            return there(f"after using {title(args[0], 'MOVE_')} {args[1]} times")
        if kind == "IF_DEFEAT_X_WITH_ITEMS":
            return there(f"after defeating {args[2]} {self.names[int(args[0])]} holding "
                         f"{title(args[1], 'ITEM_')}")
        if kind == "IF_MIN_OVERWORLD_STEPS":
            return there(f"after walking {args[0]} steps together")
        if kind == "IF_BAG_ITEM_COUNT":
            return there(f"with {args[1]} {title(args[0], 'ITEM_')} in the Bag")
        fail(f"unhandled evolution condition {kind}({', '.join(args)})")

    def rule(self, species_id, method, param, target, raw_conditions):
        """Kotlin EvolutionRule expression, or None when it can never fire in this build."""
        conditions = []
        for kind, raw in raw_conditions:
            rendered = self.condition(kind, [a.strip() for a in raw.split(",")] if raw else [])
            if rendered is False:
                return None
            if rendered:
                conditions.append(rendered)
        fields = []
        if method in ("EVO_LEVEL", "EVO_LEVEL_BATTLE_ONLY"):
            kotlin_method = "LEVEL_UP"
            if int(param):
                fields.append(f"level = {int(param)}")
            if method == "EVO_LEVEL_BATTLE_ONLY":
                conditions.insert(0, 'at("during a battle")')
        elif method == "EVO_ITEM":
            kotlin_method = "USE_ITEM"
            fields.append(f"itemId = {self.lookup(self.items, param)}")
        elif method == "EVO_TRADE":
            kotlin_method = "TRADE"
        else:
            kotlin_method = "OTHER"
            text = {
                "EVO_SPLIT_FROM_EVO": f"when {self.names[species_id]} evolves with an empty party slot",
                "EVO_BATTLE_END": "at the end of a battle",
                "EVO_SCRIPT_TRIGGER": "through an in-game event",
            }.get(method) or (self.lookup(SPINS, param) if method == "EVO_SPIN"
                              else fail(f"unhandled evolution method {method}"))
            conditions.insert(0, f"at({kstr(text)})")
            if method == "EVO_SPIN" and param == "SPIN_CW_SHORT":
                fields.append("unavailableReason = CW_SHORT_BUG")
        if conditions:
            fields.append(f"conditions = listOf({', '.join(conditions)})")
        # GetEvolutionTargetSpecies: P_KADABRA_EVERSTONE is GEN_LATEST in the pinned config.
        if self.names[species_id] == "Kadabra":
            fields.append("ignoresEverstone = true")
        return f"EvolutionRule({', '.join([kotlin_method, str(target)] + fields)})"


def build(upstream, cpp):
    output = data_pack.run_cpp(cpp, str(upstream), "src/pokemon.c")
    entries = data_pack.extract_designated_entries(
        output, output.index("gSpeciesInfo[] ="), r"\d+", "gSpeciesInfo")
    species = data_pack.extract_species(cpp, str(upstream))
    names = {sid: info["name"] for sid, info in species.items()}
    renderer = Renderer(names, parse_enum(output, "ITEM_"), parse_enum(output, "MOVE_"), parse_weathers(upstream))
    config = (Path(upstream) / "include/config/pokemon.h").read_text()
    if not re.search(r"#define\s+P_KADABRA_EVERSTONE\s+GEN_LATEST\b", config):
        fail("P_KADABRA_EVERSTONE changed; review the Everstone exception")

    table = {}
    for raw_id, body in entries:
        species_id = int(raw_id)
        start = re.search(r"\.evolutions\s*=", body)
        if not start or species_id not in names:
            continue
        m = re.match(r"\s*\(const struct Evolution\[\]\)\s*\{(.*?)\{\s*0xFFFF\s*\}", body[start.end():], re.S)
        if not m:
            fail(f"unparsed .evolutions for species {species_id}")
        text = m.group(1)
        row = re.compile(
            r"\{\s*(EVO_\w+)\s*,\s*(\w+)\s*,\s*(\d+)\s*"
            r"(?:,\s*\(\(const struct EvolutionParam\[\]\)\s*\{(.*?)\{\s*CONDITIONS_END\s*\}\s*\}\s*\)\s*)?\}", re.S)
        if re.sub(r"[\s,]", "", row.sub("", text)):
            fail(f"unparsed evolution text for species {species_id}: {row.sub('', text).strip()!r}")
        rules = []
        for method, param, target, conditions in row.findall(text):
            if method == "EVO_NONE" or int(target) == 0:
                continue
            if int(target) not in names:
                fail(f"species {species_id} evolves into {target}, which the data pack does not contain")
            pairs = re.findall(r"\{\s*(IF_\w+)\s*(?:,\s*([^{}]*?)\s*)?\}", conditions)
            if len(pairs) != conditions.count("{"):
                fail(f"unparsed conditions for species {species_id}: {conditions!r}")
            rendered = renderer.rule(species_id, method, param, int(target), pairs)
            if rendered and rendered not in rules:
                rules.append(rendered)
        if rules:
            table[species_id] = rules
    if len(table) < 400:
        fail(f"only {len(table)} evolving species extracted")
    return names, table


def render(names, table):
    ids = sorted(table)
    chunks = [ids[i:i + CHUNK] for i in range(0, len(ids), CHUNK)]
    lines = [
        "// Generated by tools/hns-data-pack/generate_hns_evolutions.py; do not edit.",
        f"// Pinned source: {data_pack.PINNED_COMMIT_SHA}",
        "package com.dualdex.pokemon.hns",
        "",
        "import com.dualdex.pokemon.EvolutionCondition.AmpedNature",
        "import com.dualdex.pokemon.EvolutionCondition.AttackVsDefense",
        "import com.dualdex.pokemon.EvolutionCondition.Circumstance",
        "import com.dualdex.pokemon.EvolutionCondition.Gender",
        "import com.dualdex.pokemon.EvolutionCondition.HoldsItem",
        "import com.dualdex.pokemon.EvolutionCondition.KnowsMove",
        "import com.dualdex.pokemon.EvolutionCondition.MinFriendship",
        "import com.dualdex.pokemon.EvolutionCondition.PidMod100",
        "import com.dualdex.pokemon.EvolutionCondition.UpperPidMod10",
        "import com.dualdex.pokemon.EvolutionMethod.LEVEL_UP",
        "import com.dualdex.pokemon.EvolutionMethod.OTHER",
        "import com.dualdex.pokemon.EvolutionMethod.TRADE",
        "import com.dualdex.pokemon.EvolutionMethod.USE_ITEM",
        "import com.dualdex.pokemon.EvolutionRule",
        "",
        "/**",
        " * Evolutions declared by the pinned H&S 2.0.5 `gSpeciesInfo[].evolutions` table, in source order.",
        " * Rules that no region of this build can satisfy are omitted. Challenge settings (evolution limit)",
        " * and the evolution randomizer are runtime state and are not represented here.",
        " */",
        "internal object Hns205Evolutions {",
        f"    private val rules = HashMap<Int, List<EvolutionRule>>({len(table) * 2})",
        "",
        "    init {",
        *[f"        registerChunk{i + 1}()" for i in range(len(chunks))],
        "    }",
        "",
        f"    private const val CW_SHORT_BUG = {kstr(CW_SHORT_BUG)}",
        "",
        "    fun get(speciesId: Int): List<EvolutionRule> = rules[speciesId].orEmpty()",
        "",
        "    private fun at(text: String, routine: Boolean = false) = Circumstance(text, routine)",
    ]
    for index, chunk in enumerate(chunks):
        lines += ["", f"    private fun registerChunk{index + 1}() {{"]
        for species_id in chunk:
            lines.append(f"        rules[{species_id}] = listOf( // {names[species_id]}")
            lines += [f"            {rule}," for rule in table[species_id]]
            lines.append("        )")
        lines.append("    }")
    return "\n".join(lines + ["}", ""])


def main(argv=None):
    parser = argparse.ArgumentParser()
    parser.add_argument("--upstream-dir", required=True)
    parser.add_argument("--cpp-bin", required=True)
    parser.add_argument("--check", action="store_true")
    args = parser.parse_args(argv)
    data_pack.verify_git_commit(args.upstream_dir)
    names, table = build(args.upstream_dir, args.cpp_bin)
    # Raw bytes, because text mode would hide line-ending changes.
    output = render(names, table).encode("utf-8")
    if args.check:
        if not OUTPUT.exists() or OUTPUT.read_bytes() != output:
            fail(f"generated evolution table is stale: {OUTPUT}")
    else:
        OUTPUT.write_bytes(output)
    print(f"evolution table: {len(table)} species, {sum(map(len, table.values()))} rules")


if __name__ == "__main__":
    try:
        main()
    except (ValueError, KeyError, OSError, RuntimeError) as exc:
        print(f"error: {exc!r}", file=sys.stderr)
        sys.exit(1)
