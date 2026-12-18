#!/usr/bin/env python3
"""Host-only, read-only pokeemerald-expansion ROM table locator and sanity verifier.

Detects the RHHEXP / RHH_EXP expansion marker, parses the GF ROM Header at
0x08000100 (file offset 0x100) for gSpeciesInfo, gMovesInfo, gItemsInfo, and
gTypesInfo / gTypeEffectivenessTable pointers (with bounded anchor discovery for
pokeemerald-expansion v1.9+ builds whose gTypesInfo/gTypeEffectivenessTable are
outside the GF header), and validates bounded strides and structural sanity probes.

Clean-room MIT implementation. Emits only sanitized numeric/hash JSON metadata;
never extracts or prints species, move, item, or story text.
"""
import argparse
import hashlib
import json
from pathlib import Path
import struct
import sys

from ups_identity import MAX_ROM, read_local, require

ROM_BASE = 0x08000000
ROM_END_CAP = 0x0A000000
GF_HEADER_OFFSET = 0x100
GF_HEADER_END = 0x200
EXPANSION_MARKERS = (b"RHHEXP", b"RHH_EXP")
MAX_TABLE_COUNT = 4096
MAX_SPECIES_STRIDE = 320

# Standard GF ROM Header pointer offsets inside [0x100, 0x200).
GF_SLOT_SPECIES_INFO = 0x1BC
GF_SLOT_ITEMS_INFO = 0x1C8
GF_SLOT_MOVES_INFO = 0x1CC
GF_TYPES_INFO_CANDIDATE_SLOTS = (0x1EC, 0x1D8, 0x1DC, 0x1E0, 0x1E4, 0x1E8, 0x1F0, 0x1F4, 0x1F8, 0x1FC)

# Upstream pokeemerald-expansion `enum Type` (include/constants/pokemon.h):
# TYPE_NONE=0, TYPE_NORMAL=1, ..., TYPE_STEEL=9, TYPE_MYSTERY=10,
# TYPE_FIRE=11, TYPE_WATER=12, TYPE_GRASS=13, ..., TYPE_FAIRY=19, TYPE_STELLAR=20.
TYPE_NONE = 0
TYPE_NORMAL = 1
TYPE_FIGHTING = 2
TYPE_FLYING = 3
TYPE_POISON = 4
TYPE_GROUND = 5
TYPE_ROCK = 6
TYPE_BUG = 7
TYPE_GHOST = 8
TYPE_STEEL = 9
TYPE_MYSTERY = 10
TYPE_FIRE = 11
TYPE_WATER = 12
TYPE_GRASS = 13
TYPE_ELECTRIC = 14
TYPE_PSYCHIC = 15
TYPE_ICE = 16
TYPE_DRAGON = 17
TYPE_DARK = 18
TYPE_FAIRY = 19
TYPE_STELLAR = 20

# Vanilla Gen 3 type IDs (for GEN3_VANILLA_BYTE layout fallback only).
GEN3_TYPE_POISON = 3
GEN3_TYPE_BUG = 6
GEN3_TYPE_FIRE = 10
GEN3_TYPE_GRASS = 12
GEN3_TYPE_ELECTRIC = 13

LAYOUT_EXPANSION_V1_9_BITFIELD = "EXPANSION_V1_9_BITFIELD"
LAYOUT_EXPANSION_V1_13_PTR_ITEM = "EXPANSION_V1_13_PTR_ITEM"
LAYOUT_GEN3_VANILLA_BYTE = "GEN3_VANILLA_BYTE"

LAYOUT_ALIASES = {
    "EXPANSION_V1_9_INLINE_ITEM": LAYOUT_EXPANSION_V1_9_BITFIELD,
}

# Explicitly pinned record layouts; unknown layout versions fail closed.
SUPPORTED_LAYOUTS = {
    LAYOUT_EXPANSION_V1_9_BITFIELD: {
        "description": "pokeemerald-expansion v1.9.0-v1.10.0 packed MoveInfo bitfields + inline Item name[20] at +0x14",
        "move_layout": "PACKED_BITFIELD",
        "item_layout": "EXPANSION_V1_9_INLINE_ITEM",
        "uses_expansion_types": True,
        "move_min_stride": 16,
        "move_max_stride": 128,
        "move_name_ptr_offset": 0x00,
        "move_desc_ptr_offset": 0x04,
        "move_combat_word_offset": 0x0A,    # u16: type:5 | category:2 | power:9
        "move_accuracy_word_offset": 0x0C,  # u16: accuracy:7 | target:9
        "move_pp_offset": 0x0E,             # u8
        "item_min_stride": 44,
        "item_max_stride": 128,
        "item_name_is_pointer": False,
        "item_name_offset": 0x14,           # u8 name[ITEM_NAME_LENGTH] (v1.9.0/v1.10.0 include/item.h)
        "item_name_len": 20,
        "item_desc_ptr_offset": 0x0C,       # const u8 *description
        "type_id_min": 1,
        "type_id_max": 20,
    },
    LAYOUT_EXPANSION_V1_13_PTR_ITEM: {
        "description": "pokeemerald-expansion v1.13.0 packed MoveInfo bitfields + pointer-backed Item name at +0x14",
        "move_layout": "PACKED_BITFIELD",
        "item_layout": "EXPANSION_V1_13_PTR_ITEM",
        "uses_expansion_types": True,
        "move_min_stride": 16,
        "move_max_stride": 128,
        "move_name_ptr_offset": 0x00,
        "move_desc_ptr_offset": 0x04,
        "move_combat_word_offset": 0x0A,    # u16: type:5 | category:2 | power:9
        "move_accuracy_word_offset": 0x0C,  # u16: accuracy:7 | target:9
        "move_pp_offset": 0x0E,             # u8
        "item_min_stride": 44,
        "item_max_stride": 128,
        "item_name_is_pointer": True,
        "item_name_offset": 0x14,           # const u8 *name (v1.13.0 include/item.h; pluralName ptr at +0x18)
        "item_desc_ptr_offset": 0x0C,       # const u8 *description
        "type_id_min": 1,
        "type_id_max": 20,
    },
    LAYOUT_GEN3_VANILLA_BYTE: {
        "description": "Vanilla/pre-bitfield Gen 3 BattleMove byte fields + inline-name Item at +0x00",
        "move_layout": "GEN3_VANILLA_BYTE",
        "item_layout": "GEN3_VANILLA_INLINE_ITEM",
        "uses_expansion_types": False,
        "move_min_stride": 12,
        "move_max_stride": 128,
        "move_power_offset": 0x01,          # u8
        "move_type_offset": 0x02,           # u8
        "move_accuracy_offset": 0x03,       # u8
        "move_pp_offset": 0x04,             # u8
        "item_min_stride": 24,
        "item_max_stride": 128,
        "item_name_is_pointer": False,
        "item_name_offset": 0x00,           # u8 name[14]
        "item_name_len": 14,
        "item_desc_ptr_offset": 0x14,       # const u8 *description
        "type_id_min": 0,
        "type_id_max": 20,
    },
}

# Standard Gen 3 / pokeemerald charmap.txt printable glyphs (including &, ;, {PK}{MN}, {POKEBLOCK}, %, (, )).
_GEN3_GLYPHS = (
    {
        0x00, 0x1B, 0x2D, 0x36,
        0x53, 0x54, 0x55, 0x56, 0x57, 0x58, 0x59, 0x5B, 0x5C, 0x5D,
        0xAB, 0xAC, 0xAD, 0xAE, 0xB0, 0xB1, 0xB2, 0xB3, 0xB4, 0xB5, 0xB6, 0xB8, 0xBA, 0xF0,
    }
    | set(range(0xA1, 0xAB))
    | set(range(0xBB, 0xD5))
    | set(range(0xD5, 0xEF))
)
_GEN3_PADDING = {0x00, 0xFF}

# Encoded Gen 3 anchors for gTypesInfo fallback discovery: "Normal\xff", "Fighting\xff", "Flying\xff".
_TYPE_NAME_NORMAL = bytes([0xC8, 0xE3, 0xE6, 0xE1, 0xD5, 0xE0, 0xFF])
_TYPE_NAME_FIGHTING = bytes([0xC0, 0xDD, 0xDB, 0xDC, 0xE8, 0xDD, 0xE2, 0xDB, 0xFF])
_TYPE_NAME_FLYING = bytes([0xC0, 0xE0, 0xED, 0xDD, 0xE2, 0xDB, 0xFF])


def _sha256(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def _u16(rom: bytes, offset: int) -> int:
    return struct.unpack_from("<H", rom, offset)[0]


def _u32(rom: bytes, offset: int) -> int:
    return struct.unpack_from("<I", rom, offset)[0]


def is_valid_rom_pointer(address: int, rom_size: int) -> bool:
    """True iff `address` falls inside [0x08000200, 0x0A000000) and within `rom_size`."""
    return (ROM_BASE + GF_HEADER_END) <= address < ROM_END_CAP and (address - ROM_BASE) < rom_size


def _valid_gen3_terminated(raw: bytes, *, allow_empty: bool = False, allow_newline: bool = False) -> bool:
    if not raw or 0xFF not in raw:
        return False
    term = raw.index(0xFF)
    if term == 0:
        return allow_empty and all(b in _GEN3_PADDING for b in raw[1:])
    if any(b not in _GEN3_PADDING for b in raw[term + 1:]):
        return False
    glyphs = _GEN3_GLYPHS | ({0xFE} if allow_newline else set())
    return all(b in glyphs for b in raw[:term])


def _valid_gen3_pointer_text(
    rom: bytes,
    ptr: int,
    *,
    allow_empty: bool = False,
    allow_newline: bool = False,
    max_scan: int = 256,
) -> bool:
    if not is_valid_rom_pointer(ptr, len(rom)):
        return False
    off = ptr - ROM_BASE
    span = rom[off:min(len(rom), off + max_scan)]
    if 0xFF not in span:
        return False
    return _valid_gen3_terminated(
        span[:span.index(0xFF) + 1],
        allow_empty=allow_empty,
        allow_newline=allow_newline,
    )


def find_expansion_marker(rom: bytes) -> dict | None:
    """Locate the RHHEXP / RHH_EXP marker in `rom`, reporting only offset and header-window status."""
    for marker in EXPANSION_MARKERS:
        offset = rom.find(marker)
        if offset >= 0:
            return {
                "marker": marker.decode("ascii"),
                "file_offset": f"0x{offset:08x}",
                "in_rom_header_window": GF_HEADER_OFFSET <= offset < GF_HEADER_END,
            }
    return None


def parse_rhh_header(rom: bytes, marker: dict | None) -> dict | None:
    """Parse optional struct RhhRomHeader counts/version when a valid RHHEXP header block is present."""
    if not marker or marker.get("marker") != "RHHEXP":
        return None
    offset = int(marker["file_offset"], 16)
    if offset < GF_HEADER_OFFSET or offset + 24 > len(rom):
        return None
    major, minor, patch, tagged, moves_count, species_count, abilities_count = struct.unpack_from(
        "<BBBBHHH", rom, offset + 6
    )
    abilities_ptr, items_count, item_name_length = struct.unpack_from("<IHH", rom, offset + 16)
    if not (1 <= major <= 9 and minor <= 99 and patch <= 99 and tagged in (0, 1)):
        return None
    if not (34 <= moves_count <= MAX_TABLE_COUNT and 10 <= species_count <= MAX_TABLE_COUNT):
        return None
    if not (16 <= items_count <= MAX_TABLE_COUNT and 1 <= abilities_count <= MAX_TABLE_COUNT):
        return None
    if not is_valid_rom_pointer(abilities_ptr, len(rom)):
        return None
    return {
        "version": f"{major}.{minor}.{patch}",
        "tagged": bool(tagged),
        "moves_count": moves_count,
        "species_count": species_count,
        "abilities_count": abilities_count,
        "abilities_gba_address": f"0x{abilities_ptr:08x}",
        "items_count": items_count,
        "item_name_length": item_name_length,
    }


def _is_plausible_species_row(
    entry: bytes,
    layout_spec: dict,
    *,
    allow_zero: bool = False,
    allow_zero_stats_metadata: bool = False,
) -> bool:
    stats = entry[:6]
    if all(b == 0 for b in entry):
        return allow_zero
    t_max = layout_spec["type_id_max"]
    if all(b == 0 for b in stats):
        if not allow_zero_stats_metadata:
            return False
        return 0 <= entry[6] <= t_max and 0 <= entry[7] <= t_max
    if any(b == 0 for b in stats):
        return False
    t1_min = layout_spec["type_id_min"]
    return t1_min <= entry[6] <= t_max and 0 <= entry[7] <= t_max


def _detect_species_inline_name_offset(rom: bytes, offset: int, stride: int, count: int) -> int | None:
    """Locate inline Gen 3 speciesName[12..13] offset inside struct SpeciesInfo when present."""
    sample_indices = [
        i for i in range(1, min(count, 64))
        if any(rom[offset + i * stride:offset + i * stride + 6])
    ][:12]
    if len(sample_indices) < 6:
        return None
    for cand in (0x2C, 0x28, 0x30, 0x34, 0x24, 0x20, 0x18, 0x10):
        if cand + 12 > stride:
            continue
        ok = 0
        for i in sample_indices:
            raw = rom[offset + i * stride + cand:offset + i * stride + cand + 13]
            if _valid_gen3_terminated(raw):
                ok += 1
        if ok >= len(sample_indices) - 1:
            return cand
    return None


def _probe_species_info(
    rom: bytes,
    offset: int,
    layout_name: str,
    *,
    rhh_header: dict | None = None,
) -> tuple[bool, int, int, str | None]:
    """Detect struct SpeciesInfo stride (28..320, 4-byte aligned) and validate species rows."""
    layout_spec = SUPPORTED_LAYOUTS[layout_name]
    if layout_spec["uses_expansion_types"]:
        exp_grass, exp_poison, exp_fire = TYPE_GRASS, TYPE_POISON, TYPE_FIRE
        exp_bug, exp_electric = TYPE_BUG, TYPE_ELECTRIC
    else:
        exp_grass, exp_poison, exp_fire = GEN3_TYPE_GRASS, GEN3_TYPE_POISON, GEN3_TYPE_FIRE
        exp_bug, exp_electric = GEN3_TYPE_BUG, GEN3_TYPE_ELECTRIC

    best_stride = None
    best_score = -1

    for stride in range(28, MAX_SPECIES_STRIDE + 1, 4):
        if offset + 12 * stride > len(rom):
            continue
        # Validate SPECIES_NONE sentinel (row 0): zero base stats (metadata bytes allowed).
        row0 = rom[offset:offset + stride]
        if not _is_plausible_species_row(row0, layout_spec, allow_zero=True, allow_zero_stats_metadata=True):
            continue
        if any(b != 0 for b in row0[:6]):
            continue

        sample_max = min(30, (len(rom) - offset) // stride)
        if sample_max < 11:
            continue
        rows = [rom[offset + i * stride:offset + (i + 1) * stride] for i in range(1, sample_max)]
        # Allow disabled-family zero rows (pokeemerald-expansion config/species_enabled.h),
        # while strictly rejecting any malformed row.
        if not all(_is_plausible_species_row(r, layout_spec, allow_zero=True) for r in rows):
            continue
        nonzero_rows = [(i + 1, r) for i, r in enumerate(rows) if any(r[:6])]
        if len(nonzero_rows) < 8:
            continue
        if sum(nonzero_rows[0][1][:6]) < 150:
            continue

        by_id = dict(nonzero_rows)
        score = 1
        # Species 1..3 Grass/Poison (Bulbasaur line) & Species 4 Fire (Charmander).
        if 1 in by_id and by_id[1][6] == exp_grass and by_id[1][7] == exp_poison:
            score += 4
        if 2 in by_id and by_id[2][6] == exp_grass and by_id[2][7] == exp_poison:
            score += 2
        if 3 in by_id and by_id[3][6] == exp_grass and by_id[3][7] == exp_poison:
            score += 2
        if 4 in by_id and by_id[4][6] == exp_fire and by_id[4][7] in (exp_fire, TYPE_NONE):
            score += 2
        # Fallback anchors when Kanto starters are disabled via config/species_enabled.h (e.g. Lazarus):
        # Caterpie(10)/Metapod(11) Bug, Weedle(13)/Kakuna(14)/Beedrill(15) Bug/Poison, Pikachu(25) Electric.
        if 10 in by_id and by_id[10][6] == exp_bug and by_id[10][7] in (exp_bug, TYPE_NONE):
            score += 3
        if 11 in by_id and by_id[11][6] == exp_bug and by_id[11][7] in (exp_bug, TYPE_NONE):
            score += 2
        if 13 in by_id and by_id[13][6] == exp_bug and by_id[13][7] == exp_poison:
            score += 3
        if 14 in by_id and by_id[14][6] == exp_bug and by_id[14][7] == exp_poison:
            score += 2
        if 25 in by_id and by_id[25][6] == exp_electric and by_id[25][7] in (exp_electric, TYPE_NONE):
            score += 3

        if score > best_score:
            best_score = score
            best_stride = stride

    if best_stride is None or best_score < 5:
        return False, 0, 0, "species_sanity_probe_failed"

    avail = min((len(rom) - offset) // best_stride, MAX_TABLE_COUNT)
    if rhh_header is not None and rhh_header["species_count"] <= avail:
        avail = rhh_header["species_count"]
        max_zero_run = avail
    else:
        max_zero_run = 32

    last_nonzero = 0
    zero_run = 0
    for i in range(avail):
        entry = rom[offset + i * best_stride:offset + (i + 1) * best_stride]
        if not _is_plausible_species_row(
            entry,
            layout_spec,
            allow_zero=True,
            allow_zero_stats_metadata=(i == 0),
        ):
            break
        if i == 0 and all(b == 0 for b in entry[:6]):
            continue
        if all(b == 0 for b in entry):
            zero_run += 1
            if zero_run > max_zero_run:
                break
        else:
            zero_run = 0
            last_nonzero = i
    count = last_nonzero + 1
    if count < 10:
        return False, best_stride, 0, "count_below_minimum"
    return True, best_stride, count, None


def _decode_move_fields(rom: bytes, row: bytes, layout_name: str) -> tuple[bool, int, int, int, int, int]:
    """Decode (valid, power, move_type, category, accuracy, pp) for a pinned MoveInfo layout."""
    spec = SUPPORTED_LAYOUTS[layout_name]
    if spec["move_layout"] == "PACKED_BITFIELD":
        combat_off = spec["move_combat_word_offset"]
        acc_off = spec["move_accuracy_word_offset"]
        pp_off = spec["move_pp_offset"]
        if pp_off >= len(row) or acc_off + 2 > len(row) or combat_off + 2 > len(row):
            return False, 0, 0, 0, 0, 0
        combat_word = struct.unpack_from("<H", row, combat_off)[0]
        move_type = combat_word & 0x1F
        category = (combat_word >> 5) & 0x03
        power = (combat_word >> 7) & 0x1FF
        acc_word = struct.unpack_from("<H", row, acc_off)[0]
        accuracy = acc_word & 0x7F
        pp = row[pp_off]
        return True, power, move_type, category, accuracy, pp
    if spec["move_layout"] == "GEN3_VANILLA_BYTE":
        p_off = spec["move_power_offset"]
        t_off = spec["move_type_offset"]
        a_off = spec["move_accuracy_offset"]
        pp_off = spec["move_pp_offset"]
        if max(p_off, t_off, a_off, pp_off) >= len(row):
            return False, 0, 0, 0, 0, 0
        power = row[p_off]
        move_type = row[t_off]
        accuracy = row[a_off]
        pp = row[pp_off]
        category = 2 if power == 0 else 0
        return True, power, move_type, category, accuracy, pp
    return False, 0, 0, 0, 0, 0


def _valid_move_row_for_layout(
    rom: bytes,
    row: bytes,
    layout_name: str,
    *,
    allow_zero: bool = False,
    allow_sentinel_zero: bool = False,
) -> bool:
    if all(b == 0 for b in row):
        return allow_zero
    spec = SUPPORTED_LAYOUTS[layout_name]
    ok, power, move_type, category, accuracy, pp = _decode_move_fields(rom, row, layout_name)
    if not ok:
        return False
    if allow_sentinel_zero:
        if power != 0 or not (0 <= move_type <= spec["type_id_max"]):
            return False
    elif not (spec["type_id_min"] <= move_type <= spec["type_id_max"]):
        return False
    if category > 2 or accuracy > 100 or pp > 64:
        return False
    if spec["move_layout"] == "PACKED_BITFIELD":
        name_ptr = struct.unpack_from("<I", row, spec["move_name_ptr_offset"])[0]
        desc_ptr = struct.unpack_from("<I", row, spec["move_desc_ptr_offset"])[0]
        if not (allow_sentinel_zero and name_ptr == 0):
            if not _valid_gen3_pointer_text(rom, name_ptr, allow_empty=allow_sentinel_zero, max_scan=64):
                return False
        if not (allow_sentinel_zero and desc_ptr == 0):
            if not _valid_gen3_pointer_text(
                rom, desc_ptr, allow_empty=allow_sentinel_zero, allow_newline=True, max_scan=256
            ):
                return False
    return True


def _probe_moves_info(
    rom: bytes,
    offset: int,
    layout_name: str,
    *,
    rhh_header: dict | None = None,
) -> tuple[bool, int, int, str | None]:
    """Detect gMovesInfo / gBattleMoves stride using pinned layout rules and verify move anchors."""
    spec = SUPPORTED_LAYOUTS[layout_name]
    expected_normal = TYPE_NORMAL if spec["uses_expansion_types"] else 0

    for stride in range(spec["move_min_stride"], spec["move_max_stride"] + 1, 4):
        if offset + 36 * stride > len(rom):
            continue

        sample_ok = True
        for idx in range(1, 36):
            row = rom[offset + idx * stride:offset + (idx + 1) * stride]
            if not _valid_move_row_for_layout(rom, row, layout_name):
                sample_ok = False
                break
        if not sample_ok:
            continue

        # Verify canonical move anchors: Pound(1,40), Swords Dance(14,0), Sand Attack(28,0), Tackle(33,40).
        anchor_ok = True
        for mid, exp_power, exp_cat in ((1, 40, 0), (14, 0, 2), (28, 0, 2), (33, 40, 0)):
            row = rom[offset + mid * stride:offset + (mid + 1) * stride]
            ok, power, move_type, category, _, _ = _decode_move_fields(rom, row, layout_name)
            if not ok or power != exp_power:
                anchor_ok = False
                break
            if spec["move_layout"] == "PACKED_BITFIELD" and category != exp_cat:
                anchor_ok = False
                break
            if mid in (1, 33) and move_type != expected_normal:
                anchor_ok = False
                break
        if not anchor_ok:
            continue

        avail = min((len(rom) - offset) // stride, MAX_TABLE_COUNT)
        if rhh_header is not None and rhh_header["moves_count"] <= avail:
            avail = rhh_header["moves_count"]
        last_nonzero = 0
        zero_run = 0
        for i in range(avail):
            row = rom[offset + i * stride:offset + (i + 1) * stride]
            if not _valid_move_row_for_layout(
                rom,
                row,
                layout_name,
                allow_zero=(i == 0 or zero_run < 8),
                allow_sentinel_zero=(i == 0),
            ):
                break
            if i == 0:
                continue
            if all(b == 0 for b in row):
                zero_run += 1
                if zero_run > 8:
                    break
            else:
                zero_run = 0
                last_nonzero = i
        count = last_nonzero + 1
        if count >= 34:
            return True, stride, count, None

    return False, 0, 0, "moves_sanity_probe_failed"


def _valid_item_entry(rom: bytes, entry: bytes, layout_name: str, *, allow_empty: bool = False) -> bool:
    if allow_empty and all(b == 0 for b in entry):
        return True
    spec = SUPPORTED_LAYOUTS[layout_name]
    desc_off = spec["item_desc_ptr_offset"]
    if desc_off + 4 > len(entry):
        return False
    desc_ptr = struct.unpack_from("<I", entry, desc_off)[0]
    if not (allow_empty and desc_ptr == 0):
        if not _valid_gen3_pointer_text(rom, desc_ptr, allow_empty=allow_empty, allow_newline=True, max_scan=256):
            return False

    if spec["item_name_is_pointer"]:
        name_off = spec["item_name_offset"]
        if name_off + 4 > len(entry):
            return False
        name_ptr = struct.unpack_from("<I", entry, name_off)[0]
        if allow_empty and name_ptr == 0:
            return True
        return _valid_gen3_pointer_text(rom, name_ptr, allow_empty=allow_empty, max_scan=64)

    name_off = spec["item_name_offset"]
    name_len = spec["item_name_len"]
    if name_off + name_len > len(entry):
        return False
    return _valid_gen3_terminated(entry[name_off:name_off + name_len], allow_empty=allow_empty)


def _probe_items_info(
    rom: bytes,
    offset: int,
    layout_name: str,
    *,
    rhh_header: dict | None = None,
) -> tuple[bool, int, int, str | None]:
    spec = SUPPORTED_LAYOUTS[layout_name]
    for stride in range(spec["item_min_stride"], spec["item_max_stride"] + 1, 4):
        if offset + 16 * stride > len(rom):
            continue
        ok = sum(
            1 for i in range(1, 16)
            if _valid_item_entry(rom, rom[offset + i * stride:offset + (i + 1) * stride], layout_name)
        )
        if ok < 12:
            continue
        avail = min((len(rom) - offset) // stride, MAX_TABLE_COUNT)
        if rhh_header is not None and rhh_header["items_count"] <= avail:
            avail = rhh_header["items_count"]
        last_nonzero = 0
        zero_run = 0
        for i in range(avail):
            entry = rom[offset + i * stride:offset + (i + 1) * stride]
            if not _valid_item_entry(rom, entry, layout_name, allow_empty=(i == 0 or zero_run < 8)):
                break
            if i == 0:
                continue
            if all(b == 0 for b in entry):
                zero_run += 1
                if zero_run > 8:
                    break
            else:
                zero_run = 0
                last_nonzero = i
        count = last_nonzero + 1
        if count >= 16:
            return True, stride, count, None
    return False, 0, 0, "items_sanity_probe_failed"


def _probe_types_info(rom: bytes, offset: int) -> tuple[bool, int, int, str | None]:
    # 1. uq4_12_t (u16 or u32) N x N effectiveness table (values in {0x0000, 0x0800, 0x1000, 0x2000}).
    valid_uq4_12 = {0x0000, 0x0800, 0x1000, 0x2000}
    for elem_size, fmt in ((2, "H"), (4, "I")):
        for dim in range(25, 17, -1):
            byte_len = dim * dim * elem_size
            if offset + byte_len <= len(rom):
                vals = struct.unpack_from(f"<{dim * dim}{fmt}", rom, offset)
                last_row = vals[(dim - 1) * dim:dim * dim]
                normal_ghost_zero = (vals[1 * dim + 8] == 0x0000) or (vals[7] == 0x0000)
                if (
                    all(v in valid_uq4_12 for v in vals)
                    and {0x0000, 0x1000} <= set(vals)
                    and normal_ghost_zero
                    and any(v != 0 for v in last_row)
                ):
                    return True, dim * elem_size, dim, None

    # 2. struct TypeInfo array (stride 16..64, inline name at +0 or pointer at +0).
    for stride in range(16, 65, 4):
        if offset + 18 * stride > len(rom):
            continue
        ok = 0
        for i in range(18):
            entry = rom[offset + i * stride:offset + (i + 1) * stride]
            if _valid_gen3_terminated(entry[:min(16, stride)]):
                ok += 1
            else:
                ptr = struct.unpack_from("<I", entry, 0)[0]
                if _valid_gen3_pointer_text(rom, ptr, max_scan=32):
                    ok += 1
        if ok >= 16:
            return True, stride, 18, None

    return False, 0, 0, "types_sanity_probe_failed"


def _locate_expansion_types_and_chart(rom: bytes) -> tuple[dict | None, dict | None]:
    """Bounded anchor scan for gTypesInfo and its adjacent u32/u16 UQ4.12 gTypeEffectivenessTable."""
    pos = GF_HEADER_END
    found_types = None
    found_chart = None
    while True:
        pos = rom.find(_TYPE_NAME_NORMAL, pos)
        if pos < 0:
            break
        fpos = rom.find(_TYPE_NAME_FIGHTING, pos + len(_TYPE_NAME_NORMAL), pos + 68)
        if fpos > 0:
            stride = fpos - pos
            if 16 <= stride <= 64 and stride % 4 == 0 and pos >= GF_HEADER_END + stride:
                fly_off = pos + 2 * stride
                if rom[fly_off:fly_off + len(_TYPE_NAME_FLYING)] == _TYPE_NAME_FLYING:
                    tstart = pos - stride
                    # Count valid TypeInfo entries starting at tstart (TYPE_NONE..TYPE_STELLAR).
                    # struct TypeInfo stores inline name[13] followed immediately by other fields,
                    # so validate the Gen 3 glyph prefix up to the 0xFF terminator within +0..+12.
                    count = 0
                    for i in range(25):
                        eoff = tstart + i * stride
                        if eoff + stride > len(rom):
                            break
                        name_field = rom[eoff:eoff + min(13, stride)]
                        if 0xFF not in name_field:
                            break
                        if not _valid_gen3_terminated(name_field[:name_field.index(0xFF) + 1]):
                            break
                        count += 1
                    if count >= 19:
                        if found_types is not None:
                            # Ambiguous match -> fail closed.
                            return None, None
                        # Check immediately preceding u32 or u16 UQ4.12 gTypeEffectivenessTable
                        # first so its exact dimension pins gTypesInfo count (avoiding trailing
                        # adjacent data rows like trainer classes).
                        valid_uq4_12 = {0x0000, 0x0800, 0x1000, 0x2000}
                        for elem_size, fmt, enc in (
                            (4, "I", "EXPANSION_UQ4_12_U32_MATRIX"),
                            (2, "H", "EXPANSION_UQ4_12_MATRIX"),
                        ):
                            for dim in (21, 20, 22, 19):
                                if dim > count:
                                    continue
                                byte_len = dim * dim * elem_size
                                base = tstart - byte_len
                                if base < GF_HEADER_END:
                                    continue
                                vals = struct.unpack_from(f"<{dim * dim}{fmt}", rom, base)
                                if (
                                    all(v in valid_uq4_12 for v in vals)
                                    and vals[TYPE_NORMAL * dim + TYPE_GHOST] == 0x0000
                                    and vals[TYPE_NORMAL * dim + TYPE_ROCK] == 0x0800
                                    and vals[TYPE_FIGHTING * dim + TYPE_NORMAL] == 0x2000
                                    and vals[TYPE_FIGHTING * dim + TYPE_GHOST] == 0x0000
                                ):
                                    cspan = rom[base:base + byte_len]
                                    found_chart = {
                                        "gba_address": f"0x{ROM_BASE + base:08x}",
                                        "stride": dim * elem_size,
                                        "count_estimate": dim,
                                        "element_bytes": elem_size,
                                        "encoding": enc,
                                        "sanity_ok": True,
                                        "table_sha256": _sha256(cspan),
                                    }
                                    count = dim
                                    break
                            if found_chart is not None:
                                break
                        span = rom[tstart:tstart + count * stride]
                        found_types = {
                            "gba_address": f"0x{ROM_BASE + tstart:08x}",
                            "stride": stride,
                            "count_estimate": count,
                            "sanity_ok": True,
                            "table_sha256": _sha256(span),
                        }
        pos += 1
    return found_types, found_chart


def _inspect_slot(rom: bytes, slot_offset: int, probe_fn) -> dict:
    ptr = _u32(rom, slot_offset)
    if ptr == 0:
        return {
            "gba_address": None,
            "stride": 0,
            "count_estimate": 0,
            "sanity_ok": False,
            "table_sha256": None,
            "reason": "null_pointer",
        }
    if not is_valid_rom_pointer(ptr, len(rom)):
        return {
            "gba_address": None,
            "stride": 0,
            "count_estimate": 0,
            "sanity_ok": False,
            "table_sha256": None,
            "reason": "pointer_out_of_range",
        }
    offset = ptr - ROM_BASE
    ok, stride, count, err = probe_fn(rom, offset)
    if not ok:
        return {
            "gba_address": f"0x{ptr:08x}",
            "stride": stride,
            "count_estimate": 0,
            "sanity_ok": False,
            "table_sha256": None,
            "reason": err,
        }
    span = rom[offset:offset + count * stride]
    return {
        "gba_address": f"0x{ptr:08x}",
        "stride": stride,
        "count_estimate": count,
        "sanity_ok": True,
        "table_sha256": _sha256(span),
    }


def _build_runtime_config(tables: dict, layout_name: str, species_inline_name_offset: int | None) -> dict:
    spec = SUPPORTED_LAYOUTS[layout_name]
    sp = tables["gSpeciesInfo"]
    mv = tables["gMovesInfo"]
    it = tables["gItemsInfo"]
    species_cfg = {
        "baseStatsAddress": int(sp["gba_address"], 16),
        "baseStatsStride": sp["stride"],
        "count": sp["count_estimate"],
        "type1Offset": 6,
        "type2Offset": 7,
        "baseStatsVerified": True,
    }
    if species_inline_name_offset is not None:
        species_cfg["inlineNameOffset"] = species_inline_name_offset
        species_cfg["inlineNameMaxLength"] = 13

    if spec["move_layout"] == "PACKED_BITFIELD":
        moves_cfg = {
            "movesAddress": int(mv["gba_address"], 16),
            "movesStride": mv["stride"],
            "count": mv["count_estimate"],
            "categoryRule": "PACKED_BITFIELD",
            "packedCombatWordOffset": spec["move_combat_word_offset"],
            "packedAccuracyWordOffset": spec["move_accuracy_word_offset"],
            "ppOffset": spec["move_pp_offset"],
            "inlineNamePtrOffset": spec["move_name_ptr_offset"],
            "accuracyPpVerified": True,
        }
    else:
        moves_cfg = {
            "movesAddress": int(mv["gba_address"], 16),
            "movesStride": mv["stride"],
            "count": mv["count_estimate"],
            "powerOffset": spec["move_power_offset"],
            "typeOffset": spec["move_type_offset"],
            "accuracyOffset": spec["move_accuracy_offset"],
            "ppOffset": spec["move_pp_offset"],
            "categoryRule": "BY_TYPE_GEN3",
            "accuracyPpVerified": True,
        }

    items_cfg = {
        "itemsAddress": int(it["gba_address"], 16),
        "itemsStride": it["stride"],
        "count": it["count_estimate"],
        "nameOffset": spec["item_name_offset"],
        "nameMaxLength": spec.get("item_name_len", 20),
        "nameIsPointer": spec["item_name_is_pointer"],
        "descPtrOffset": spec["item_desc_ptr_offset"],
    }

    type_chart = None
    chart_entry = tables.get("gTypeEffectivenessTable")
    if chart_entry and chart_entry.get("sanity_ok"):
        type_chart = {
            "address": int(chart_entry["gba_address"], 16),
            "count": chart_entry["count_estimate"],
            "elementBytes": chart_entry["element_bytes"],
            "encoding": chart_entry["encoding"],
        }

    return {
        "tables": {
            "layoutVersion": layout_name,
            "species": species_cfg,
            "moves": moves_cfg,
            "items": items_cfg,
        },
        "generation": 9 if spec["uses_expansion_types"] else 3,
        "hasFairyType": spec["uses_expansion_types"],
        "hasStellarType": bool(chart_entry and chart_entry.get("count_estimate", 0) >= 21),
        "hasPhysicalSpecialSplit": spec["uses_expansion_types"],
        "steelResistsGhostDark": not spec["uses_expansion_types"],
        "typeChart": type_chart,
    }


def _extract_with_layout(
    rom: bytes,
    layout_name: str,
    marker: dict | None,
    rhh_header: dict | None,
    core_ptrs_valid: bool,
) -> dict:
    species_entry = _inspect_slot(
        rom, GF_SLOT_SPECIES_INFO, lambda r, off: _probe_species_info(r, off, layout_name, rhh_header=rhh_header)
    )
    species_inline_name_offset = None
    if species_entry["sanity_ok"]:
        sp_off = int(species_entry["gba_address"], 16) - ROM_BASE
        species_inline_name_offset = _detect_species_inline_name_offset(
            rom, sp_off, species_entry["stride"], species_entry["count_estimate"]
        )
        if species_inline_name_offset is not None:
            species_entry["inline_name_offset"] = species_inline_name_offset

    items_entry = _inspect_slot(
        rom, GF_SLOT_ITEMS_INFO, lambda r, off: _probe_items_info(r, off, layout_name, rhh_header=rhh_header)
    )
    if items_entry["sanity_ok"]:
        items_entry["item_layout"] = SUPPORTED_LAYOUTS[layout_name]["item_layout"]
    tables = {
        "gSpeciesInfo": species_entry,
        "gMovesInfo": _inspect_slot(
            rom, GF_SLOT_MOVES_INFO, lambda r, off: _probe_moves_info(r, off, layout_name, rhh_header=rhh_header)
        ),
        "gItemsInfo": items_entry,
    }

    # Optional gTypesInfo / gTypeEffectivenessTable extension slot in GF header,
    # falling back to bounded anchor discovery when absent from the GF header.
    types_entry = {
        "gba_address": None,
        "stride": 0,
        "count_estimate": 0,
        "sanity_ok": False,
        "table_sha256": None,
        "reason": "not_in_gf_header",
    }
    first_bad_types = None
    for slot in GF_TYPES_INFO_CANDIDATE_SLOTS:
        ptr = _u32(rom, slot)
        if ptr == 0:
            continue
        candidate = _inspect_slot(rom, slot, _probe_types_info)
        if candidate["sanity_ok"]:
            types_entry = candidate
            break
        if first_bad_types is None:
            first_bad_types = candidate
    else:
        anchor_types, anchor_chart = _locate_expansion_types_and_chart(rom)
        if anchor_types is not None:
            types_entry = anchor_types
            if anchor_chart is not None:
                tables["gTypeEffectivenessTable"] = anchor_chart
        elif first_bad_types is not None:
            types_entry = first_bad_types
    tables["gTypesInfo"] = types_entry

    gf_header_valid = marker is not None and core_ptrs_valid
    core_ok = sum(1 for k in ("gSpeciesInfo", "gMovesInfo", "gItemsInfo") if tables[k]["sanity_ok"])
    if marker is None:
        status = "NOT_EXPANSION"
    elif not core_ptrs_valid:
        status = "INVALID_HEADER"
    elif core_ok == 3:
        status = "OK"
    elif core_ok > 0:
        status = "PARTIAL"
    else:
        status = "NO_TABLES_FOUND"

    report = {
        "schema_version": 1,
        "layout_version": layout_name,
        "rom_sha256": _sha256(rom),
        "rom_size": len(rom),
        "expansion_marker": marker,
        "gf_header_valid": gf_header_valid,
        "tables": tables,
        "status": status,
        "runtime_config": _build_runtime_config(tables, layout_name, species_inline_name_offset) if status == "OK" else None,
    }
    if rhh_header is not None:
        report["rhh_header"] = rhh_header
    return report


def extract_expansion_tables(rom: bytes, *, layout: str | None = None) -> dict:
    """Inspect a local pokeemerald-expansion ROM and return sanitized numeric JSON metadata."""
    require(GF_HEADER_END <= len(rom) <= MAX_ROM, "ROM size out of bounds")
    resolved_layout = None
    if layout is not None:
        resolved_layout = LAYOUT_ALIASES.get(layout, layout)
        require(resolved_layout in SUPPORTED_LAYOUTS, f"Unsupported layout version: {layout}")

    marker = find_expansion_marker(rom)
    rhh_header = parse_rhh_header(rom, marker)
    core_ptrs_valid = all(
        is_valid_rom_pointer(_u32(rom, slot), len(rom))
        for slot in (GF_SLOT_SPECIES_INFO, GF_SLOT_MOVES_INFO, GF_SLOT_ITEMS_INFO)
    )

    if resolved_layout is not None:
        return _extract_with_layout(rom, resolved_layout, marker, rhh_header, core_ptrs_valid)

    candidate_order = (
        LAYOUT_EXPANSION_V1_9_BITFIELD,
        LAYOUT_EXPANSION_V1_13_PTR_ITEM,
        LAYOUT_GEN3_VANILLA_BYTE,
    )
    candidates = [
        _extract_with_layout(rom, candidate_layout, marker, rhh_header, core_ptrs_valid)
        for candidate_layout in candidate_order
    ]
    priority = {
        LAYOUT_EXPANSION_V1_9_BITFIELD: 2,
        LAYOUT_EXPANSION_V1_13_PTR_ITEM: 1,
        LAYOUT_GEN3_VANILLA_BYTE: 0,
    }
    return max(
        candidates,
        key=lambda report: (
            sum(1 for k in ("gSpeciesInfo", "gMovesInfo", "gItemsInfo") if report["tables"][k]["sanity_ok"]),
            priority.get(report["layout_version"], 0),
        ),
    )


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--rom", type=Path, required=True, help="Local pokeemerald-expansion ROM (<= 64 MiB)")
    parser.add_argument(
        "--layout",
        default=None,
        help="Optional pinned layout version (EXPANSION_V1_9_BITFIELD, EXPANSION_V1_13_PTR_ITEM, or GEN3_VANILLA_BYTE)",
    )
    args = parser.parse_args(argv)
    try:
        rom = read_local(args.rom, MAX_ROM)
        report = extract_expansion_tables(rom, layout=args.layout)
    except (ValueError, OSError) as error:
        print(f"FAIL: {error}", file=sys.stderr)
        return 2
    print(json.dumps(report, indent=2, sort_keys=True))
    return 0


if __name__ == "__main__":
    sys.exit(main())
