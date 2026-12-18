#!/usr/bin/env python3
"""Locate vanilla-layout FireRed/LeafGreen and Emerald ROM tables by structural anchors.

This host-only probe reports addresses, strides, counts and hashes. It does not
export table contents or confer runtime memory-layout trust.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import struct
import sys

from cfru_extract import ROM_BASE, ROM_END_CAP, _GEN3_GLYPHS, _GEN3_PADDING, _valid_gen3_terminated, is_valid_rom_pointer
from rom_identify import FIRERED_CODES, find_expansion_marker, header_fields
from rowe_observe import require_private_directory
from ups_identity import read_local, require

MAX_ROM = ROM_END_CAP - ROM_BASE
FIRST_DATA_OFFSET = 0xC0
MAX_CANDIDATES = 128
SPECIES_COUNT = 412  # Includes ID zero, through Chimecho. Egg is outside the base-stat table.
MOVE_COUNT = 355
ITEM_COUNTS = {"BPRE": 375, "BPGE": 375, "BPEE": 377, "AXVE": 349, "AXPE": 349}
RUBY_SAPPHIRE_CODES = ("AXVE", "AXPE")
LAYOUT = "GEN3_VANILLA_BYTE"


def _gen3_anchor(text):
    # Byte pattern for canonical names, accepting either title case or retail capitals.
    glyphs = {" ": b"\x00", "é": b"\x1b", "É": b"\x06"}
    pattern = []
    for glyph in text:
        if glyph in glyphs:
            pattern.append(re.escape(glyphs[glyph]))
        else:
            code = ord(glyph.upper()) - ord("A")
            pattern.append(b"[" + bytes((0xBB + code, 0xD5 + code)) + b"]")
    return b"".join(pattern) + b"\xff"


def _name_rows_pattern(stride, names):
    return b"".join(_gen3_anchor(name) + rb"[\x00\xff]{%d}" % (stride - len(name) - 1) for name in names)


SPECIES_NAMES = re.compile(_name_rows_pattern(11, ("Bulbasaur", "Ivysaur", "Venusaur")))
MOVE_NAMES = re.compile(_name_rows_pattern(13, ("Pound", "Karate Chop")))
ITEM_NAMES = re.compile(
    rb"(?s)" + rb".{30}".join(
        _name_rows_pattern(14, (name,)) for name in ("Master Ball", "Ultra Ball", "Great Ball")
    )
    + rb".{30}(?:" + _name_rows_pattern(14, ("Poké Ball",)) + b"|"
    + _name_rows_pattern(14, ("Poke Ball",)) + b")"
)
# Keep the starter typing and move PP/type anchors while allowing changed stats/power.
STARTER_STATS = re.compile(rb"(?s)[^\x00]{6}\x0c\x03(?:.{20}[^\x00]{6}\x0c\x03){2}")
STARTER_MOVES = re.compile(rb"(?s).[^\x00]\x00[\x01-\x64]\x23.{8}[^\x00]\x01[\x01-\x64]\x19")
# Both retail layouts start with these distinct matchups. The entire chart is checked below.
TYPE_START = re.compile(rb"\x00\x05\x05\x00\x08\x05\x0a\x0a\x05")
TYPE_ANCHORS = {
    (0, 7): 0, (1, 7): 0, (4, 2): 0, (7, 0): 0, (13, 4): 0, (14, 17): 0,
    (0, 5): 5, (0, 8): 5, (10, 10): 5, (10, 11): 5, (11, 12): 5,
    (1, 0): 20, (10, 12): 20, (11, 10): 20, (12, 11): 20, (13, 11): 20,
}


def _valid_names(rom, offset, stride, count):
    dirty_tails = 0
    for index in range(count):
        row = rom[offset + index * stride:offset + (index + 1) * stride]
        if index == 0 and not any(row):
            continue
        if 0xFF not in row:
            return False
        term = row.index(0xFF)
        if not _valid_gen3_terminated(row[:term + 1], allow_empty=index == 0):
            return False
        if index > 0 and not any(row[:term]):
            return False
        tail = row[term + 1:]
        if any(b not in _GEN3_PADDING for b in tail):
            # In-place hacks sometimes shorten a name without zero-filling past 0xFF;
            # permit only valid Gen III glyph leftovers in <= 5% of rows.
            if any(b not in (_GEN3_GLYPHS | _GEN3_PADDING | {0xFF}) for b in tail):
                return False
            dirty_tails += 1
            if dirty_tails > max(1, count // 20):
                return False
    return True


def _valid_stats(rom, offset, stride, count):
    if any(rom[offset:offset + stride]):
        return False
    for index in range(1, count):
        pos = offset + index * stride
        row = rom[pos:pos + stride]
        # The base layouts reserve IDs 252–276 for old Unown slots.
        if 252 <= index <= 276 and not any(row):
            continue
        if 0 in row[:6] or max(row[6:8]) > 17:
            return False
    return True


def _valid_moves(rom, offset, stride, count):
    if any(rom[offset:offset + stride]):
        return False
    for index in range(1, count):
        pos = offset + index * stride
        move_type, accuracy, pp = rom[pos + 2:pos + 5]
        if move_type > 17 or accuracy > 100 or not 1 <= pp <= 64:
            return False
    # Independently distinguish a status row and another early damaging row.
    swords_dance = offset + 14 * stride
    tackle = offset + 33 * stride
    return rom[swords_dance + 1:swords_dance + 3] == b"\x00\x00" and (
        rom[tackle + 1] > 0 and rom[tackle + 2] == 0
    )


# Documented multi-tile Gen III item-name tokens from pret/pokeemerald & pret/pokefirered charmap.txt:
# {POKEBLOCK} = 55 56 57 58 59 (used in "{POKEBLOCK} CASE"), {PK}{MN} = 53 54.
ITEM_SPECIAL_TOKENS = (b"\x55\x56\x57\x58\x59", b"\x53\x54")


def _valid_item_name(raw, *, allow_empty=False):
    if not raw or 0xFF not in raw:
        return False
    term = raw.index(0xFF)
    if term == 0:
        return allow_empty and all(b in (0x00, 0xFF) for b in raw[1:])
    if any(b not in (0x00, 0xFF) for b in raw[term + 1:]):
        return False
    prefix = bytes(raw[:term])
    for token in ITEM_SPECIAL_TOKENS:
        prefix = prefix.replace(token, b"\x00")
    return _valid_gen3_terminated(prefix + b"\xff", allow_empty=False)


def _valid_items(rom, offset, stride, count):
    for index in range(count):
        pos = offset + index * stride
        row = rom[pos:pos + stride]
        if index == 0 and not any(row):
            continue
        item_id = struct.unpack_from("<H", row, 14)[0]
        pointer = struct.unpack_from("<I", row, 20)[0]
        if item_id not in (0, index) or (index in range(1, 5) and item_id != index):
            return False
        if not _valid_item_name(row[:14], allow_empty=index == 0):
            return False
        if index == 0 and pointer == 0:
            continue
        if pointer < ROM_BASE + FIRST_DATA_OFFSET or not is_valid_rom_pointer(pointer, len(rom)):
            return False
        desc_offset = pointer - ROM_BASE
        terminator = rom.find(b"\xff", desc_offset, desc_offset + 256)
        if terminator < desc_offset:
            return False
        # Ruby/Sapphire placeholder slots (and index 0) may point to an empty 0xFF dummy desc.
        if terminator == desc_offset or not any(rom[desc_offset:terminator]):
            if 1 <= index <= 4:
                return False
            if index > 0 and rom[desc_offset] != 0xFF:
                return False
    return True


def _chart_count(rom, offset):
    pairs = {}
    saw_foresight = False
    for index in range(min(512, (len(rom) - offset) // 3)):
        pos = offset + index * 3
        attack, defend, multiplier = rom[pos:pos + 3]
        if attack == 0xFF:
            if (defend, multiplier) == (0xFF, 0) and saw_foresight and len(pairs) >= 20 and all(
                pairs.get(pair) == value for pair, value in TYPE_ANCHORS.items()
            ):
                return index + 1  # Include the terminator in the hashed span and reader spec.
            return 0
        if attack == 0xFE:
            if (defend, multiplier) != (0xFE, 0) or saw_foresight:
                return 0
            saw_foresight = True
            continue
        if max(attack, defend) > 17 or 9 in (attack, defend) or multiplier not in (0, 5, 10, 20):
            return 0
        pair = (attack, defend)
        if pairs.setdefault(pair, multiplier) != multiplier:
            return 0
    return 0


def _locate(rom, pattern, stride, probe, *, skip=0, alignment=1):
    found = None
    reason = "no_valid_anchor"
    for index, match in enumerate(pattern.finditer(rom, FIRST_DATA_OFFSET)):
        if index >= MAX_CANDIDATES:
            found, reason = None, "too_many_anchor_candidates"
            break
        offset = match.start() - skip * stride
        if offset < FIRST_DATA_OFFSET or offset % alignment:
            continue
        count = probe(offset)
        if not count:
            continue
        if found is not None:
            found, reason = None, "ambiguous_table"
            break
        found = (offset, count)
    if found is None:
        return dict(gba_address=None, stride=stride, count_estimate=0, sanity_ok=False,
                    table_sha256=None, reason=reason)
    offset, count = found
    span = rom[offset:offset + stride * count]
    return dict(gba_address=f"0x{ROM_BASE + offset:08x}", stride=stride, count_estimate=count,
                sanity_ok=True, table_sha256=hashlib.sha256(span).hexdigest())


def _runtime_config(tables, code):
    def address(name):
        return int(tables[name]["gba_address"], 16)

    return {
        "tables": {
            "id": f"vanilla_inplace_{code.lower()}",
            "layoutVersion": LAYOUT,
            "species": dict(baseStatsAddress=address("gBaseStats"), baseStatsStride=28,
                            count=SPECIES_COUNT, namesAddress=address("gSpeciesNames"), namesStride=11),
            "moves": dict(movesAddress=address("gBattleMoves"), movesStride=12, count=MOVE_COUNT,
                          namesAddress=address("gMoveNames"), namesStride=13, ppOffset=4,
                          categoryRule="BY_TYPE_GEN3"),
            "items": dict(itemsAddress=address("gItems"), itemsStride=44, count=ITEM_COUNTS[code],
                          nameOffset=0, nameMaxLength=14, nameIsPointer=False, descPtrOffset=20),
        },
        "generation": 3,
        "hasFairyType": False,
        "hasPhysicalSpecialSplit": False,
        "steelResistsGhostDark": True,
        "typeChart": dict(address=address("gTypeEffectiveness"),
                          count=tables["gTypeEffectiveness"]["count_estimate"], encoding="GEN3_TRIPLES"),
    }


def extract_tables(rom):
    """Validate vanilla-sized table domains at their current addresses, including relocated tables."""
    require(FIRST_DATA_OFFSET <= len(rom) <= MAX_ROM, "ROM size out of bounds")
    code = header_fields(rom)["game_code"]
    require(code in ITEM_COUNTS and not find_expansion_marker(rom),
            "expected a FireRed/LeafGreen or Emerald image with vanilla table layout")

    def fixed(stride, count, validator):
        def probe(offset):
            return count if offset + stride * count <= len(rom) and validator(rom, offset, stride, count) else 0
        return probe

    tables = {
        "gBaseStats": _locate(rom, STARTER_STATS, 28, fixed(28, SPECIES_COUNT, _valid_stats), skip=1, alignment=4),
        "gSpeciesNames": _locate(rom, SPECIES_NAMES, 11, fixed(11, SPECIES_COUNT, _valid_names), skip=1),
        "gBattleMoves": _locate(rom, STARTER_MOVES, 12, fixed(12, MOVE_COUNT, _valid_moves), skip=1, alignment=4),
        "gMoveNames": _locate(rom, MOVE_NAMES, 13, fixed(13, MOVE_COUNT, _valid_names), skip=1),
        "gItems": _locate(rom, ITEM_NAMES, 44, fixed(44, ITEM_COUNTS[code], _valid_items), skip=1, alignment=4),
        "gTypeEffectiveness": _locate(rom, TYPE_START, 3, lambda offset: _chart_count(rom, offset)),
    }
    valid = sum(table["sanity_ok"] for table in tables.values())
    status = "OK" if valid == len(tables) else "PARTIAL" if valid else "NO_TABLES_FOUND"
    variant = (
        "firered-inplace" if code in FIRERED_CODES
        else "emerald-inplace" if code == "BPEE"
        else "ruby-inplace" if code == "AXVE"
        else "sapphire-inplace"
    )
    return dict(schema_version=1, rom_sha256=hashlib.sha256(rom).hexdigest(), rom_size=len(rom),
                game_code=code, family="vanilla_inplace",
                variant=variant,
                layout_version=LAYOUT, tables=tables, status=status,
                runtime_config=_runtime_config(tables, code) if status == "OK" else None)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--rom", type=Path, required=True, help="Local Gen III ROM (<= 32 MiB)")
    parser.add_argument("--output", type=Path, help="New private report path outside Git checkouts")
    parser.add_argument("--allow-synthetic", action="store_true", help="Allow checkout output for synthetic fixtures")
    args = parser.parse_args(argv)
    try:
        if args.output is not None and not args.allow_synthetic:
            require_private_directory(args.output)
        report = extract_tables(read_local(args.rom, MAX_ROM))
        rendered = json.dumps(report, indent=2, sort_keys=True)
        if args.output is None:
            print(rendered)
        else:
            with args.output.open("x", encoding="utf-8") as output:
                output.write(rendered + "\n")
    except (ValueError, OSError) as error:
        print(f"FAIL: {error}", file=sys.stderr)
        return 2
    return 0


if __name__ == "__main__":
    sys.exit(main())
