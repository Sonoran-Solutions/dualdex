#!/usr/bin/env python3
"""Source-backed oracle for the optional unbound-cfru.js operands.

Without arguments: ROM-free and source-free integrity check of extended_corpus.json.
--verify / --regenerate compile the external pinned CFRU source, like oracle.py.
"""
import argparse
import json
import os
from pathlib import Path
import re
import shutil
import tempfile

import extended_matrix as matrix
from oracle import COMMIT, FLAGS, Runner, encoded, require, sha, source_identity

ROOT = Path(__file__).resolve().parent
CORPUS = ROOT / "extended_corpus.json"
# Identity of the pinned commit's tree and of the damage source it contains.
CFRU_TREE = "aef5036b507a6649feb6c80cc496fb4ee314575b"
DAMAGE_SOURCE_SHA256 = "c24aae2e8cb02adf1c91f9ad27ffcd0ff24e643977eb209124f34e1d8543768f"
HARNESS_FILES = ("extended_host.c", "extended_matrix.py", "extended_oracle.py", "matrix.py",
                 "oracle.py", "unsupported.h")
# Exact-ROM evidence for Unbound 2.1.1.1 (docs/UNBOUND_BATTLE_GLOBALS_EVIDENCE.md) shows
# FROSTBITE, PORTAL_POWER, OLD_ATE_BOOST and OLD_GEM_BOOST enabled. The first two only add
# mechanics; the last two change shared ones, so both settings are compiled.
BUILDS = {0: ["-DFROSTBITE", "-DPORTAL_POWER"],
          1: ["-DFROSTBITE", "-DPORTAL_POWER", "-DOLD_ATE_BOOST", "-DOLD_GEM_BOOST"]}
# Real engine helpers the 24-field host stubs out.
SOURCE_FUNCTIONS = {
    "src/ability_util.c": ("IsMoldBreakerAbility", "IsTargetAbilityIgnored", "IsUnnerveAbility",
                           "UnnerveOnOpposingField"),
    "src/battle_util.c": ("CountBoosts", "CanNeverMakeContactByItemEffect",
                          "CanNeverMakeContactByAbilityItemEffect", "CanNeverMakeContact",
                          "IsContactMove", "CheckContact", "CheckSoundMove", "BypassesScreens",
                          "CalcMoveSplit", "GetBaseMoveTargetByGrounding",
                          "ItemEffectIgnoresSunAndRain", "CheckGrounding"),
    "src/battle_start_turn_start.c": ("BoostSpeedInWeather", "BoostSpeedByItemEffect", "SpeedCalc"),
    "src/general_bs_commands.c": ("atk94_damagetohalftargethp",),
}
TABLES = {"src": "assembly/data/move_tables.json", "abilities": "assembly/data/ability_tables.json"}


def harness_hash():
    return sha(b"".join(name.encode() + b"\0" + (ROOT / name).read_bytes() + b"\0"
                        for name in HARNESS_FILES))


def function_text(text, name):
    match = re.search(rf"^[\w][\w \t\*]*\b{name}\([^;{{]*\)\s*\{{", text, re.M)
    require(match, f"source function missing: {name}")
    end = text.index("\n}", match.start())
    return text[match.start():end + 2]


def write_headers(source, work):
    (work / "extended_fields.h").write_text("".join(f"F_{name},\n" for name in matrix.FIELDS))
    functions = [function_text((source / path).read_text(), name)
                 for path, names in SOURCE_FUNCTIONS.items() for name in names]
    (work / "extended_source.h").write_text("\n\n".join(functions) + "\n")

    host = (ROOT / "extended_host.c").read_text() + "\n".join(functions)
    kept = []
    for line in (ROOT / "unsupported.h").read_text().splitlines():
        name = re.fullmatch(r"UNSUPPORTED\((\w+)\)", line)
        if not (name and re.search(rf"^[\w][\w \t\*]*\b{name[1]}\([^;{{]*\)\s*\{{", host, re.M)):
            kept.append(line)
    (work / "extended_unsupported.h").write_text("\n".join(kept) + "\n")

    def table(declaration, flags):
        members = {}
        for flag, names in flags.items():
            for name in names:
                members.setdefault(name, []).append(flag)
        rows = [f"#ifdef {name}\n[{name}] = {{{', '.join(f'.{flag} = 1' for flag in flags_set)}}},\n#endif"
                for name, flags_set in members.items()]
        return declaration + " = {\n" + "\n".join(rows) + "\n};\n"

    moves = json.loads((source / TABLES["src"]).read_text())
    abilities = json.loads((source / TABLES["abilities"]).read_text())
    ignored = {"gMoldBreakerIgnoredAbilities": abilities["gMoldBreakerIgnoredAbilities"]}
    (work / "extended_tables.h").write_text(
        table("static const struct SpecialMoveFlags source_move_flags[MOVES_COUNT]", moves)
        + table("const struct SpecialAbilityFlags gSpecialAbilityFlags[256]", ignored))


def switch(case):
    values = {case["input"][name] for name in matrix.SWITCHES if name in case["input"]}
    require(len(values) <= 1, "build switches must agree within a case")
    return values.pop() if values else 0


def line(case):
    values = {"doubles": int(case["game_type"] == "Doubles"), **case["input"]}
    return " ".join(str(values.get(name, -1)) for name in matrix.FIELDS)


def run_cases(selected, source, work, cc):
    """Engine rolls for every case, from the binary built with that case's switches."""
    runner = Runner(work)
    identity = source_identity(source, runner)
    write_headers(source, work)
    rolls = [None] * len(selected)
    for value, defines in BUILDS.items():
        binary = work / f"extended-{value}"
        runner.run([cc, *FLAGS, "-Wno-override-init", *defines, "-I", str(source), "-I", str(work),
                    str(ROOT / "extended_host.c"), "-o", str(binary)], seconds=120)
        indices = [index for index, case in enumerate(selected) if switch(case) == value]
        data = [line(selected[index]) for index in indices]
        forward = runner.run([str(binary)], data=("\n".join(data) + "\n").encode()).splitlines()
        backward = runner.run([str(binary)], data=("\n".join(reversed(data)) + "\n").encode()).splitlines()
        require(len(forward) == len(indices), "missing or extra engine results")
        require(backward == forward[::-1], "engine results depend on case ordering")
        for index, output in zip(indices, forward):
            rolls[index] = list(map(int, output.split()))
    require(source_identity(source, runner) == identity, "private source changed during build")
    return identity, rolls


def check(document):
    require(set(document) == {"schema_version", "provenance", "cases"}, "corpus fields")
    require(document["schema_version"] == 1, "schema version")
    provenance = document["provenance"]
    require(set(provenance) == {"authority", "cfru_commit", "cfru_tree", "damage_source_sha256",
                               "harness_sha256", "builds", "flags"}, "provenance fields")
    require(provenance["authority"] == "host-compiled-source-only", "authority")
    require(provenance["cfru_commit"] == COMMIT, "CFRU commit")
    require(provenance["cfru_tree"] == CFRU_TREE, "CFRU tree")
    require(provenance["damage_source_sha256"] == DAMAGE_SOURCE_SHA256, "damage source hash")
    require(provenance["harness_sha256"] == harness_hash(), "stale harness hash: regenerate")
    require(provenance["flags"] == FLAGS, "compiler flags")
    require(provenance["builds"] == {str(key): value for key, value in BUILDS.items()}, "build switches")
    expected = matrix.cases()
    require(len(document["cases"]) == len(expected), "matrix case count")
    for entry, selected in zip(document["cases"], expected):
        rolls = entry.get("rolls")
        require({key: value for key, value in entry.items() if key != "rolls"} == selected,
                f"case {selected['id']} differs from matrix")
        require(isinstance(rolls, list) and len(rolls) == 16 and all(type(v) is int for v in rolls),
                "exactly 16 integer rolls required")
        require(rolls == sorted(rolls) and (rolls[0] >= 1 or rolls[-1] == 0), "invalid roll vector")
    return len(expected)


def generate(source, work, cc):
    selected = matrix.cases()
    identity, rolls = run_cases(selected, source, work, cc)
    document = {"schema_version": 1, "provenance": {
        "authority": "host-compiled-source-only", **identity, "harness_sha256": harness_hash(),
        "builds": {str(key): value for key, value in BUILDS.items()}, "flags": FLAGS,
    }, "cases": [{**case, "rolls": values} for case, values in zip(selected, rolls)]}
    check(document)
    return document


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--verify", action="store_true", help="compile private source and compare every case")
    mode.add_argument("--regenerate", action="store_true", help="replace corpus from private source")
    parser.add_argument("--source", type=Path, default=os.environ.get("CFRU_SOURCE_DIR"))
    parser.add_argument("--cc", default=os.environ.get("CC", "cc"))
    args = parser.parse_args()
    if not args.regenerate:
        raw = CORPUS.read_bytes()
        document = json.loads(raw)
        count = check(document)
        require(raw == encoded(document), "corpus serialization is not canonical")
        print(f"PASS: {count} extended cases; schema, matrix, provenance, monotonicity")
    if not (args.verify or args.regenerate):
        return 0
    if args.source is None or not args.source.exists():
        require(args.verify, "regeneration requires --source PATH or CFRU_SOURCE_DIR")
        print("SKIP: private CFRU source absent (no engine verification performed)")
        return 0
    require(shutil.disk_usage(ROOT).free >= 20 * 1024**3, "need 20 GiB disk reserve")
    work = Path(tempfile.mkdtemp(prefix="unbound-extended-oracle-"))
    try:
        generated = generate(args.source.resolve(), work, args.cc)
        if args.regenerate:
            CORPUS.write_bytes(encoded(generated))
            print(f"PASS: regenerated {len(generated['cases'])} source-backed extended cases")
        else:
            require(generated == document, "private engine outputs differ from committed corpus")
            print(f"PASS: private engine reproduced all {len(generated['cases'])} extended cases, forward and reversed")
        shutil.rmtree(work)
    except BaseException:
        print(f"FAILED: retained bounded build diagnostics in {work}")
        raise
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except (ValueError, RuntimeError, OSError) as error:
        raise SystemExit(f"FAIL: {error}")
