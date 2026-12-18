#!/usr/bin/env python3
"""Host-only, read-only CFRU FireRed ROM table locator and sanity verifier.

Discovers repointed CFRU ROM tables (gSpeciesNames, gBaseStats, gBattleMoves,
gItems, gTypeEffectiveness, gMonIconTable) and gMoveNames by comparing a local
32 MiB CFRU FireRed ROM against an optional 16 MiB vanilla FireRed (rev 0 or
rev 1) base ROM, FireRed GF-header/literal-pool anchors, and pointer-verified
CFRU table signatures.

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
MIN_ROM_HEADER = 0xC0
MAX_TABLE_COUNT = 4096
GF_HEADER_WINDOW = (0x08000100, 0x08000200)

# Standard Gen 3 glyph set for structural terminator/text validation only (no text is emitted).
_GEN3_GLYPHS = (
    {
        0x00, 0x1B, 0x2D, 0xAB, 0xAC, 0xAD, 0xAE, 0xB0, 0xB1, 0xB2, 0xB3, 0xB4,
        0xB5, 0xB6, 0xB7, 0xB8, 0xB9, 0xBA, 0xF0, 0xF1, 0xF2, 0xF3, 0xF4, 0xF5, 0xF6,
    }
    | set(range(0xA1, 0xAB))   # 0-9
    | set(range(0xBB, 0xD5))   # A-Z
    | set(range(0xD5, 0xEF))   # a-z
)
# Documented multi-tile Gen III name tokens from pret/pokefirered & pret/pokeemerald charmap.txt:
# {POKEBLOCK} = 55 56 57 58 59, {PK}{MN} = 53 54. Isolated bytes outside full tokens are rejected.
_GEN3_MULTI_TILE_TOKENS = (b"\x55\x56\x57\x58\x59", b"\x53\x54")
_GEN3_PADDING = {0x00, 0xFF}

# Standard Gen 3 move-1 / move-2 anchor bytes ("Pound\xFF", "Karate Chop\xFF") for gMoveNames fallback.
_MOVE1_MIXED = bytes((0xCA, 0xE3, 0xE9, 0xE2, 0xD8, 0xFF))
_MOVE2_MIXED = bytes((0xC5, 0xD5, 0xE6, 0xD5, 0xE8, 0xD9, 0x00, 0xBD, 0xDC, 0xE3, 0xE4, 0xFF))
_MOVE1_UPPER = bytes((0xCA, 0xC9, 0xCF, 0xC8, 0xBE, 0xFF))
_MOVE2_UPPER = bytes((0xC5, 0xBB, 0xCC, 0xBB, 0xCE, 0xBF, 0x00, 0xBD, 0xC2, 0xC9, 0xCA, 0xFF))

# Known FireRed rev 0 / rev 1 literal-pool word file offsets, Thumb `ldr` PCs, and GF header slots.
ANCHORS = {
    "gSpeciesNames": {
        "literal_pool_offsets": (0x040FEC,),
        "thumb_ldr_pcs": (0x040FD2,),
        "header_offsets": (0x000144,),
        "stride": 11,
    },
    "gBaseStats": {
        "literal_pool_offsets": (0x03F7C8,),
        "thumb_ldr_pcs": (0x012F28, 0x040D80),
        "header_offsets": (0x0001BC,),
        "stride": 28,
    },
    "gBattleMoves": {
        "literal_pool_offsets": (0x00E358, 0x016010, 0x016354),
        "thumb_ldr_pcs": (0x00E338, 0x015FEC, 0x016330, 0x015F6A, 0x028A04),
        "header_offsets": (0x0001CC,),
        "stride": 12,
    },
    "gItems": {
        "literal_pool_offsets": (0x09A958,),
        "thumb_ldr_pcs": (0x09A94E,),
        "header_offsets": (0x0001C8,),
        "stride": 44,
    },
    "gTypeEffectiveness": {
        "literal_pool_offsets": (
            0x01E300, 0x01E280,
            0x01E944, 0x01EA84, 0x01EB58, 0x01EEBC,  # FireRed rev 0 atk06_typecalc pools
            0x01E958, 0x01EA98, 0x01EB6C, 0x01EED0,  # FireRed rev 1 atk06_typecalc pools
        ),
        "thumb_ldr_pcs": (0x01E2A0,),
        "header_offsets": (),
        "stride": None,
    },
    "gMonIconTable": {
        "literal_pool_offsets": (0x096C68, 0x096CFC),
        "thumb_ldr_pcs": (0x096C50,),
        "header_offsets": (0x000138,),
        "stride": 4,
    },
}


def _sha256(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def _u16(rom: bytes, offset: int) -> int:
    return struct.unpack_from("<H", rom, offset)[0]


def _u32(rom: bytes, offset: int) -> int:
    return struct.unpack_from("<I", rom, offset)[0]


def is_valid_rom_pointer(address: int, rom_size: int) -> bool:
    """True iff `address` falls inside [0x08000000, 0x0A000000) and within `rom_size`."""
    return ROM_BASE <= address < ROM_END_CAP and (address - ROM_BASE) < rom_size


def _count_aligned_rom_refs(rom: bytes, gba_address: int) -> int:
    """Count 4-byte-aligned literal occurrences of `gba_address` in `rom`."""
    needle = struct.pack("<I", gba_address)
    count = 0
    pos = 0
    while True:
        idx = rom.find(needle, pos)
        if idx < 0:
            break
        if (idx & 3) == 0:
            count += 1
        pos = idx + 1
    return count


def _decode_thumb_ldr_pool_offset(rom: bytes, pc_offset: int) -> int | None:
    """Return literal-pool file offset for a Thumb `ldr rd, [pc, #imm]` at `pc_offset`, or None."""
    if pc_offset < 0 or pc_offset + 2 > len(rom) or (pc_offset & 1):
        return None
    insn = _u16(rom, pc_offset)
    if (insn >> 11) != 0b01001:
        return None
    pool_offset = ((pc_offset + 4) & ~3) + (insn & 0xFF) * 4
    if pool_offset + 4 > len(rom):
        return None
    return pool_offset


def _valid_gen3_terminated(
    raw: bytes, *, allow_empty: bool = False, allow_trailing_residue: bool = False
) -> bool:
    """True iff `raw` holds a bounded 0xFF-terminated Gen 3 string."""
    if not raw or 0xFF not in raw:
        return False
    term = raw.index(0xFF)
    if term == 0:
        if not allow_empty:
            return False
        return allow_trailing_residue or all(b in _GEN3_PADDING for b in raw[1:])
    if not allow_trailing_residue and any(b not in _GEN3_PADDING for b in raw[term + 1:]):
        return False
    body = raw[:term]
    i = 0
    while i < len(body):
        if body[i] in _GEN3_GLYPHS:
            i += 1
            continue
        matched = False
        for token in _GEN3_MULTI_TILE_TOKENS:
            if body.startswith(token, i):
                i += len(token)
                matched = True
                break
        if not matched:
            return False
    return True


def _validate_species_names(rom: bytes, offset: int) -> tuple[bool, int, int, str | None]:
    stride = 11
    avail = (len(rom) - offset) // stride
    if avail < 16:
        return False, stride, 0, "insufficient_bytes"
    sample_ok = sum(
        1 for i in range(1, min(16, avail))
        if _valid_gen3_terminated(rom[offset + i * stride:offset + (i + 1) * stride])
    )
    if sample_ok < 12:
        return False, stride, 0, "invalid_gen3_names"
    count = 0
    limit = min(avail, MAX_TABLE_COUNT)
    for i in range(limit):
        entry = rom[offset + i * stride:offset + (i + 1) * stride]
        if not _valid_gen3_terminated(entry, allow_empty=(i == 0)):
            break
        count += 1
    if count < 16:
        return False, stride, 0, "count_below_minimum"
    return True, stride, count, None


def _valid_base_stat_row(entry: bytes, *, allow_zero_stats: bool = False) -> bool:
    if len(entry) != 28:
        return False
    stats = entry[:6]
    t1, t2 = entry[6], entry[7]
    if t1 >= 32 or t2 >= 32:
        return False
    if all(b == 0 for b in stats):
        return allow_zero_stats
    return all(b > 0 for b in stats)


def _validate_base_stats(rom: bytes, offset: int) -> tuple[bool, int, int, str | None]:
    stride = 28
    avail = (len(rom) - offset) // stride
    if avail < 16:
        return False, stride, 0, "insufficient_bytes"
    sample_ok = sum(
        1 for i in range(1, min(11, avail))
        if _valid_base_stat_row(rom[offset + i * stride:offset + (i + 1) * stride])
    )
    if sample_ok < 9:
        return False, stride, 0, "invalid_base_stats"
    last_nonzero = 0
    zero_run = 0
    limit = min(avail, MAX_TABLE_COUNT)
    for i in range(limit):
        entry = rom[offset + i * stride:offset + (i + 1) * stride]
        if not _valid_base_stat_row(entry, allow_zero_stats=True):
            break
        if all(b == 0 for b in entry[:6]):
            if i > 0:
                zero_run += 1
                if zero_run > 32:
                    break
        else:
            zero_run = 0
            last_nonzero = i
    count = last_nonzero + 1
    if count < 16:
        return False, stride, 0, "count_below_minimum"
    return True, stride, count, None


def _valid_battle_move_row(entry: bytes) -> bool:
    if len(entry) != 12:
        return False
    move_type, accuracy, pp, split = entry[2], entry[3], entry[4], entry[10]
    return move_type < 32 and accuracy <= 100 and pp <= 64 and split <= 2


def _validate_battle_moves(rom: bytes, offset: int) -> tuple[bool, int, int, str | None]:
    stride = 12
    avail = (len(rom) - offset) // stride
    if avail < 16:
        return False, stride, 0, "insufficient_bytes"
    sample_rows = [rom[offset + i * stride:offset + (i + 1) * stride] for i in range(1, min(36, avail))]
    if not all(_valid_battle_move_row(r) for r in sample_rows):
        return False, stride, 0, "invalid_move_fields"
    if not any(10 <= r[1] <= 250 for r in sample_rows):
        return False, stride, 0, "no_plausible_move_powers"
    last_nonzero = 0
    zero_run = 0
    limit = min(avail, MAX_TABLE_COUNT)
    for i in range(limit):
        entry = rom[offset + i * stride:offset + (i + 1) * stride]
        if not _valid_battle_move_row(entry):
            break
        if all(b == 0 for b in entry):
            if i > 0:
                zero_run += 1
                if zero_run > 32:
                    break
        else:
            zero_run = 0
            last_nonzero = i
    count = last_nonzero + 1
    if count < 16:
        return False, stride, 0, "count_below_minimum"
    return True, stride, count, None


def _valid_item_row(rom: bytes, entry: bytes, *, allow_empty: bool = False) -> bool:
    if len(entry) != 44:
        return False
    item_id = struct.unpack_from("<H", entry, 14)[0]
    if item_id >= MAX_TABLE_COUNT:
        return False
    if entry[3] in (0x08, 0x09):
        ptr = struct.unpack_from("<I", entry, 0)[0]
        if not is_valid_rom_pointer(ptr, len(rom)):
            return False
        name_off = ptr - ROM_BASE
        span = rom[name_off:min(len(rom), name_off + 64)]
        return 0xFF in span and _valid_gen3_terminated(
            span[:span.index(0xFF) + 1], allow_empty=allow_empty
        )
    return _valid_gen3_terminated(
        entry[:14], allow_empty=allow_empty, allow_trailing_residue=True
    )


def _validate_items(rom: bytes, offset: int) -> tuple[bool, int, int, str | None]:
    stride = 44
    avail = (len(rom) - offset) // stride
    if avail < 16:
        return False, stride, 0, "insufficient_bytes"
    sample_ok = sum(
        1 for i in range(1, min(16, avail))
        if _valid_item_row(rom, rom[offset + i * stride:offset + (i + 1) * stride])
    )
    if sample_ok < 12:
        return False, stride, 0, "invalid_item_records"
    count = 0
    limit = min(avail, MAX_TABLE_COUNT)
    for i in range(limit):
        entry = rom[offset + i * stride:offset + (i + 1) * stride]
        if not _valid_item_row(rom, entry, allow_empty=True):
            break
        count += 1
    if count < 16:
        return False, stride, 0, "count_below_minimum"
    return True, stride, count, None


def _detect_type_matrix_encoding(block: bytes, dim: int) -> tuple[int, int] | None:
    """Return `(neutral, immune)` if `block` is a valid `dim x dim` Gen 6+ matrix, else None.

    Supports both dense encodings (`immune=0`, `neutral=10` or `neutral=1`) and CFRU's
    zero-initialized sparse encoding (`neutral=0`, `immune=1`, `half=5`, `double=20`).
    """
    if len(block) != dim * dim:
        return None
    unique = set(block)
    if not unique <= {0, 1, 5, 10, 20}:
        return None

    candidates: list[tuple[int, int]] = []
    if 10 in unique and 1 not in unique and {0, 5, 10, 20} <= unique:
        candidates.append((10, 0))
    if 1 in unique and 10 not in unique and {0, 1, 5, 20} <= unique:
        # Either dense (neutral=1, immune=0) or CFRU sparse (neutral=0, immune=1).
        candidates.append((1, 0))
        candidates.append((0, 1))
    if not candidates:
        return None

    def cell(atk: int, dfn: int) -> int:
        return block[atk * dim + dfn]

    matched: list[tuple[int, int]] = []
    for neutral, immune in candidates:
        core_checks = (
            (0, 0, neutral),   # Normal -> Normal
            (0, 5, 5),         # Normal -> Rock
            (0, 7, immune),    # Normal -> Ghost
            (0, 8, 5),         # Normal -> Steel
            (1, 0, 20),        # Fighting -> Normal
            (1, 2, 5),         # Fighting -> Flying
            (1, 7, immune),    # Fighting -> Ghost
            (1, 8, 20),        # Fighting -> Steel
            (4, 2, immune),    # Ground -> Flying
            (4, 10, 20),       # Ground -> Fire
            (4, 13, 20),       # Ground -> Electric
            (7, 0, immune),    # Ghost -> Normal
            (7, 8, neutral),   # Ghost -> Steel (Gen 6+)
            (7, 14, 20),       # Ghost -> Psychic
            (10, 10, 5),       # Fire -> Fire
            (10, 11, 5),       # Fire -> Water
            (10, 12, 20),      # Fire -> Grass
            (11, 10, 20),      # Water -> Fire
            (11, 11, 5),       # Water -> Water
            (11, 12, 5),       # Water -> Grass
            (12, 10, 5),       # Grass -> Fire
            (12, 11, 20),      # Grass -> Water
            (12, 12, 5),       # Grass -> Grass
            (13, 4, immune),   # Electric -> Ground
            (13, 11, 20),      # Electric -> Water
            (13, 12, 5),       # Electric -> Grass
            (14, 17, immune),  # Psychic -> Dark
            (16, 8, 5),        # Dragon -> Steel
            (16, 16, 20),      # Dragon -> Dragon
            (17, 8, neutral),  # Dark -> Steel (Gen 6+)
        )
        if any(cell(atk, dfn) != expected for atk, dfn, expected in core_checks):
            continue

        if dim == 24:
            # CFRU places TYPE_FAIRY at index 23 (0x17).
            fairy_checks = (
                (16, 23, immune),   # Dragon -> Fairy
                (1, 23, 5),         # Fighting -> Fairy
                (3, 23, 20),        # Poison -> Fairy
                (8, 23, 20),        # Steel -> Fairy
                (23, 0, neutral),   # Fairy -> Normal
                (23, 1, 20),        # Fairy -> Fighting
                (23, 3, 5),         # Fairy -> Poison
                (23, 8, 5),         # Fairy -> Steel
                (23, 10, 5),        # Fairy -> Fire
                (23, 16, 20),       # Fairy -> Dragon
                (23, 17, 20),       # Fairy -> Dark
            )
            if any(cell(atk, dfn) != expected for atk, dfn, expected in fairy_checks):
                continue
        elif dim > 18:
            if not any(cell(dim - 1, c) != 0 for c in range(dim)):
                continue
            if not any(cell(r, dim - 1) != 0 for r in range(dim)):
                continue
        matched.append((neutral, immune))

    return matched[0] if len(matched) == 1 else None


def _matches_type_matrix(block: bytes, dim: int) -> bool:
    """Validate an N x N Gen 6+ type-effectiveness matrix at exact row stride `dim`."""
    return _detect_type_matrix_encoding(block, dim) is not None


def _validate_type_effectiveness(rom: bytes, offset: int) -> tuple[bool, int, int, str | None]:
    # 1. Evaluate all candidate N x N CFRU matrix dimensions; fail closed on ambiguity.
    matching_dims = [
        dim for dim in (24, 20, 19, 18)
        if offset + dim * dim <= len(rom) and _matches_type_matrix(rom[offset:offset + dim * dim], dim)
    ]
    if len(matching_dims) == 1:
        dim = matching_dims[0]
        return True, dim, dim, None
    if len(matching_dims) > 1:
        return False, 0, 0, "ambiguous_type_effectiveness"

    # 2. Check vanilla-style 3-byte triple table terminated by (0xFF, ...).
    stride = 3
    avail = (len(rom) - offset) // stride
    required_anchors = (
        # Immunities (0)
        (0, 7, 0),    # Normal -> Ghost
        (1, 7, 0),    # Fighting -> Ghost
        (4, 2, 0),    # Ground -> Flying
        (7, 0, 0),    # Ghost -> Normal
        (13, 4, 0),   # Electric -> Ground
        (14, 17, 0),  # Psychic -> Dark
        # Super effective (20)
        (1, 0, 20),   # Fighting -> Normal
        (10, 12, 20), # Fire -> Grass
        (11, 10, 20), # Water -> Fire
        (12, 11, 20), # Grass -> Water
        (13, 11, 20), # Electric -> Water
        # Not very effective (5)
        (0, 5, 5),    # Normal -> Rock
        (10, 10, 5),  # Fire -> Fire
        (10, 11, 5),  # Fire -> Water
        (11, 11, 5),  # Water -> Water
        (11, 12, 5),  # Water -> Grass
        (12, 10, 5),  # Grass -> Fire
        (12, 12, 5),  # Grass -> Grass
    )
    if avail >= 21:
        count = 0
        section_pairs: dict[tuple[int, int], int] = {}
        all_pairs: dict[tuple[int, int], int] = {}
        seen_mults: set[int] = set()
        for i in range(min(avail, 512)):
            atk, dfn, mult = rom[offset + i * 3:offset + i * 3 + 3]
            if atk == 0xFF:
                if (
                    len(all_pairs) >= 20
                    and {0, 5, 20} <= seen_mults
                    and all(all_pairs.get((a, d)) == m for a, d, m in required_anchors)
                ):
                    return True, stride, count, None
                break
            if atk == 0xFE:
                if dfn != 0xFE or mult != 0:
                    break
                section_pairs.clear()
                count += 1
                continue
            if atk >= 32 or dfn >= 32 or mult not in (0, 5, 10, 20):
                break
            pair = (atk, dfn)
            if pair in section_pairs and section_pairs[pair] != mult:
                return False, 0, 0, "conflicting_type_effectiveness"
            if pair in all_pairs and all_pairs[pair] != mult:
                return False, 0, 0, "conflicting_type_effectiveness"
            section_pairs[pair] = mult
            all_pairs[pair] = mult
            seen_mults.add(mult)
            count += 1
    return False, 0, 0, "invalid_type_effectiveness"


def _scan_direct_type_effectiveness(rom: bytes) -> list[int]:
    """Discover pointer-referenced CFRU type charts when vanilla FireRed hooks were replaced."""
    # Search for row-0 prefixes of 24x24 CFRU matrices (sparse or dense).
    matrix_hits: list[tuple[int, int]] = []  # (refs, gba_addr)
    seen: set[int] = set()
    for neutral, immune in ((0, 1), (10, 0), (1, 0)):
        prefix = bytes((neutral, neutral, neutral, neutral, neutral, 5, neutral, immune, 5))
        pos = 0
        while True:
            idx = rom.find(prefix, pos)
            if idx < 0:
                break
            if idx not in seen and idx + 24 * 24 <= len(rom):
                if _matches_type_matrix(rom[idx:idx + 24 * 24], 24):
                    addr = ROM_BASE + idx
                    refs = _count_aligned_rom_refs(rom, addr)
                    if refs > 0:
                        seen.add(idx)
                        matrix_hits.append((refs, addr))
            pos = idx + 1
    if len(matrix_hits) == 1:
        return [matrix_hits[0][1]]
    if len(matrix_hits) > 1:
        # Prefer unique repointed upper-ROM candidate if present; fail closed if still ambiguous.
        upper = [item for item in matrix_hits if item[1] >= 0x08800000]
        if len(upper) == 1:
            return [upper[0][1]]
        return []

    # Fallback: pointer-referenced repointed triple table (e.g. expanded FireRed hacks).
    triple_hits: list[tuple[int, int]] = []
    prefix = bytes((0, 5, 5, 0, 8, 5))
    pos = 0
    while True:
        idx = rom.find(prefix, pos)
        if idx < 0:
            break
        if idx not in seen:
            ok, stride, _, _ = _validate_type_effectiveness(rom, idx)
            if ok and stride == 3:
                addr = ROM_BASE + idx
                refs = _count_aligned_rom_refs(rom, addr)
                if refs > 0:
                    seen.add(idx)
                    triple_hits.append((refs, addr))
        pos = idx + 1
    if len(triple_hits) == 1:
        return [triple_hits[0][1]]
    upper = [item for item in triple_hits if item[1] >= 0x08800000]
    if len(upper) == 1:
        return [upper[0][1]]
    return []


def _validate_mon_icon_table(rom: bytes, offset: int) -> tuple[bool, int, int, str | None]:
    stride = 4
    avail = (len(rom) - offset) // stride
    if avail < 16:
        return False, stride, 0, "insufficient_bytes"
    for i in range(1, 16):
        ptr = _u32(rom, offset + i * 4)
        if not is_valid_rom_pointer(ptr, len(rom)) or (ptr % 4) != 0:
            return False, stride, 0, "invalid_icon_pointer"
    count = 0
    limit = min(avail, MAX_TABLE_COUNT)
    for i in range(limit):
        ptr = _u32(rom, offset + i * 4)
        if i == 0 and ptr == 0:
            count += 1
            continue
        if not is_valid_rom_pointer(ptr, len(rom)) or (ptr % 4) != 0:
            break
        count += 1
    if count < 16:
        return False, stride, 0, "count_below_minimum"
    return True, stride, count, None


def _locate_move_names(rom: bytes, min_count: int) -> tuple[int, int, int] | None:
    """Return `(gba_address, stride, count)` for gMoveNames, or None if unavailable."""
    def probe_table(offset: int, stride: int) -> int:
        avail = (len(rom) - offset) // stride
        if avail < 16:
            return 0
        ok = 0
        for i in range(min(avail, MAX_TABLE_COUNT)):
            entry = rom[offset + i * stride:offset + (i + 1) * stride]
            if not _valid_gen3_terminated(entry, allow_empty=(i == 0), allow_trailing_residue=True):
                break
            ok += 1
        return ok

    # 1. Check GF header slot 0x000148 (stride 13) first.
    if len(rom) >= 0x14C:
        hdr_ptr = _u32(rom, 0x000148)
        if is_valid_rom_pointer(hdr_ptr, len(rom)):
            off = hdr_ptr - ROM_BASE
            cnt = probe_table(off, 13)
            if cnt >= max(16, min(min_count, 355)):
                return hdr_ptr, 13, cnt

    # 2. Scan for pointer-referenced Gen 3 move-1 ("Pound") + move-2 ("Karate Chop") tables.
    scored: list[tuple[int, int, int, int, int, int]] = []
    seen: set[tuple[int, int]] = set()
    for p1, p2 in ((_MOVE1_MIXED, _MOVE2_MIXED), (_MOVE1_UPPER, _MOVE2_UPPER)):
        pos = 0
        while True:
            idx = rom.find(p1, pos)
            if idx < 0:
                break
            for stride in (13, 17):
                if idx >= stride and rom[idx + stride:idx + stride + len(p2)] == p2:
                    start = idx - stride
                    if (start, stride) in seen:
                        continue
                    seen.add((start, stride))
                    cnt = probe_table(start, stride)
                    if cnt >= 16:
                        addr = ROM_BASE + start
                        refs = _count_aligned_rom_refs(rom, addr)
                        if refs > 0:
                            scored.append((
                                1 if cnt >= min_count else 0,
                                1 if stride == 13 else 0,
                                refs,
                                cnt,
                                addr,
                                stride,
                            ))
            pos = idx + 1
    if not scored:
        return None
    scored.sort(reverse=True)
    _, _, _, cnt, addr, stride = scored[0]
    return addr, stride, cnt


VALIDATORS = {
    "gSpeciesNames": _validate_species_names,
    "gBaseStats": _validate_base_stats,
    "gBattleMoves": _validate_battle_moves,
    "gItems": _validate_items,
    "gTypeEffectiveness": _validate_type_effectiveness,
    "gMonIconTable": _validate_mon_icon_table,
}


def _candidate_sites_for_table(table_name: str, rom: bytes, base: bytes | None) -> list[int]:
    spec = ANCHORS[table_name]
    sites: list[int] = []
    seen: set[int] = set()

    def add_site(offset: int | None) -> None:
        if offset is not None and 0 <= offset <= len(rom) - 4 and offset not in seen:
            seen.add(offset)
            sites.append(offset)

    # 1. Explicit FireRed rev 0 / rev 1 literal-pool offsets.
    for off in spec["literal_pool_offsets"]:
        add_site(off)

    # 2. Thumb `ldr rd, [pc, #imm]` PCs in ROM (and in base if supplied).
    for pc in spec["thumb_ldr_pcs"]:
        add_site(_decode_thumb_ldr_pool_offset(rom, pc))
        if base is not None:
            add_site(_decode_thumb_ldr_pool_offset(base, pc))

    # 3. CFRU / FireRed GF header pointer slots (work identically on FireRed rev 0 and rev 1).
    for off in spec["header_offsets"]:
        add_site(off)

    # 4. If a 16 MiB vanilla FireRed (rev 0 or rev 1) base ROM is provided, discover all
    #    literal-pool words in `base` matching the vanilla table pointer found at the anchor
    #    sites (including header slots), then inspect those same sites in `rom`.
    if base is not None:
        base_ptrs: set[int] = set()
        for off in list(sites):
            if off + 4 <= len(base):
                val = _u32(base, off)
                if is_valid_rom_pointer(val, len(base)):
                    base_ptrs.add(val)
        if base_ptrs:
            aligned_end = (len(base) // 4) * 4
            for off in range(0, aligned_end, 4):
                val = _u32(base, off)
                if val in base_ptrs:
                    add_site(off)

    return sites


def _resolve_candidate_pointer(rom: bytes, site_offset: int) -> tuple[int | None, str | None]:
    """Read literal at `site_offset`, handling at most 1 level of GF-header indirection."""
    ptr = _u32(rom, site_offset)
    if ptr == 0:
        return None, "null_pointer"
    if not is_valid_rom_pointer(ptr, len(rom)):
        return None, "pointer_out_of_range"
    if GF_HEADER_WINDOW[0] <= ptr < GF_HEADER_WINDOW[1]:
        cell_off = ptr - ROM_BASE
        if cell_off + 4 > len(rom):
            return None, "pointer_out_of_range"
        deref = _u32(rom, cell_off)
        if not is_valid_rom_pointer(deref, len(rom)):
            return None, "pointer_out_of_range"
        return deref, None
    return ptr, None


def _build_runtime_config(rom: bytes, tables: dict) -> dict | None:
    """Build a sanitized RuntimeRomTableConfig-compatible spec when all core tables are verified."""
    required = ("gSpeciesNames", "gBaseStats", "gBattleMoves", "gItems", "gTypeEffectiveness")
    if not all(tables[k]["sanity_ok"] for k in required):
        return None

    def address(name: str) -> int:
        return int(tables[name]["gba_address"], 16)

    species_count = min(tables["gSpeciesNames"]["count_estimate"], tables["gBaseStats"]["count_estimate"])
    move_count = tables["gBattleMoves"]["count_estimate"]
    move_names = _locate_move_names(rom, move_count)
    if move_names is None:
        return None
    move_names_addr, move_names_stride, _ = move_names

    type_entry = tables["gTypeEffectiveness"]
    type_addr = address("gTypeEffectiveness")
    is_matrix = type_entry["stride"] >= 18
    type_off = type_addr - ROM_BASE
    if is_matrix:
        has_fairy = type_entry["stride"] == 24
        steel_resists_ghost_dark = False
    else:
        triples = [
            tuple(rom[type_off + i * 3:type_off + i * 3 + 3])
            for i in range(type_entry["count_estimate"])
        ]
        has_fairy = any(a == 23 or d == 23 for a, d, _ in triples if a < 0xFE)
        steel_resists_ghost_dark = any((a, d, m) in ((7, 8, 5), (17, 8, 5)) for a, d, m in triples)
    type_chart: dict = {
        "address": type_addr,
        "count": type_entry["count_estimate"],
        "encoding": "CFRU_BYTE_MATRIX" if is_matrix else "GEN3_TRIPLES",
    }
    if is_matrix:
        enc = _detect_type_matrix_encoding(
            rom[type_off:type_off + type_entry["stride"] * type_entry["count_estimate"]],
            type_entry["stride"],
        )
        if enc is not None:
            type_chart["neutralByte"], type_chart["immuneByte"] = enc

    # Detect whether gBattleMoves uses modern physical/special split (nonzero split=1 entries).
    mv_off = address("gBattleMoves") - ROM_BASE
    has_split = any(rom[mv_off + i * 12 + 10] in (0, 1) and rom[mv_off + i * 12 + 1] > 0 for i in range(1, min(move_count, 100))) and any(
        rom[mv_off + i * 12 + 10] == 1 for i in range(1, min(move_count, 200))
    )

    config: dict = {
        "tables": {
            "id": "cfru_inplace_bpre",
            "layoutVersion": "CFRU_BYTE" if is_matrix else "GEN3_VANILLA_BYTE",
            "species": {
                "baseStatsAddress": address("gBaseStats"),
                "baseStatsStride": 28,
                "count": species_count,
                "namesAddress": address("gSpeciesNames"),
                "namesStride": 11,
            },
            "moves": {
                "movesAddress": address("gBattleMoves"),
                "movesStride": 12,
                "count": move_count,
                "namesAddress": move_names_addr,
                "namesStride": move_names_stride,
                "ppOffset": 4,
                "categoryRule": "CFRU_SPLIT_BYTE" if has_split else "BY_TYPE_GEN3",
            },
            "items": {
                "itemsAddress": address("gItems"),
                "itemsStride": 44,
                "count": tables["gItems"]["count_estimate"],
                "nameOffset": 0,
                "nameMaxLength": 14,
                "nameIsPointer": False,
                "descPtrOffset": 20,
            },
        },
        "generation": 8 if is_matrix else (6 if has_fairy else 3),
        "hasFairyType": has_fairy,
        "hasPhysicalSpecialSplit": has_split,
        "steelResistsGhostDark": steel_resists_ghost_dark,
        "typeChart": type_chart,
    }
    if tables["gMonIconTable"]["sanity_ok"]:
        config["iconTableSpec"] = {
            "address": address("gMonIconTable"),
            "count": tables["gMonIconTable"]["count_estimate"],
            "stride": 4,
        }
    return config


def extract_tables(rom: bytes, base: bytes | None = None) -> dict:
    """Inspect a CFRU FireRed ROM against an optional FireRed rev 0 or rev 1 base ROM."""
    require(MIN_ROM_HEADER <= len(rom) <= MAX_ROM, "ROM size out of bounds")
    if base is not None:
        require(MIN_ROM_HEADER <= len(base) <= MAX_ROM, "base ROM size out of bounds")

    tables = {}
    valid_count = 0
    for name, validator in VALIDATORS.items():
        sites = _candidate_sites_for_table(name, rom, base)
        chosen = None
        saw_out_of_range = False
        saw_sanity_fail = False
        last_error = "no_anchor_sites"
        last_addr = None

        # Prefer repointed candidates (when base is present and differs) before un-repointed ones.
        ordered_candidates: list[tuple[bool, int, int]] = []
        for site in sites:
            ptr, err = _resolve_candidate_pointer(rom, site)
            if err is not None:
                if err == "pointer_out_of_range":
                    saw_out_of_range = True
                last_error = err
                continue
            assert ptr is not None
            repointed = base is None or site + 4 > len(base) or _u32(base, site) != ptr
            ordered_candidates.append((repointed, site, ptr))

        ordered_candidates.sort(key=lambda item: (not item[0], item[1]))

        tried_ptrs: set[int] = set()
        # On CFRU hacks, atk06_typecalc is hooked into upper ROM and reads a 24x24 byte matrix,
        # leaving vanilla FireRed's 3-byte triple table and literal pools intact as dead data.
        # Prefer a uniquely pointer-referenced 24x24 CFRU matrix before falling back to vanilla pools.
        if name == "gTypeEffectiveness":
            for ptr in _scan_direct_type_effectiveness(rom):
                offset = ptr - ROM_BASE
                ok, stride, count, err = validator(rom, offset)
                if ok and stride == 24:
                    span = rom[offset:offset + count * stride]
                    chosen = {
                        "gba_address": f"0x{ptr:08x}",
                        "stride": stride,
                        "count_estimate": count,
                        "sanity_ok": True,
                        "table_sha256": _sha256(span),
                    }
                    valid_count += 1
                    break

        for _, _, ptr in ordered_candidates:
            if chosen is not None:
                break
            if ptr in tried_ptrs:
                continue
            tried_ptrs.add(ptr)
            offset = ptr - ROM_BASE
            ok, stride, count, err = validator(rom, offset)
            if ok:
                span = rom[offset:offset + count * stride]
                chosen = {
                    "gba_address": f"0x{ptr:08x}",
                    "stride": stride,
                    "count_estimate": count,
                    "sanity_ok": True,
                    "table_sha256": _sha256(span),
                }
                valid_count += 1
                break
            saw_sanity_fail = True
            last_addr = f"0x{ptr:08x}"
            last_error = err or "sanity_check_failed"

        if chosen is None and name == "gTypeEffectiveness" and not saw_sanity_fail:
            for ptr in _scan_direct_type_effectiveness(rom):
                if ptr in tried_ptrs:
                    continue
                offset = ptr - ROM_BASE
                ok, stride, count, err = validator(rom, offset)
                if ok:
                    span = rom[offset:offset + count * stride]
                    chosen = {
                        "gba_address": f"0x{ptr:08x}",
                        "stride": stride,
                        "count_estimate": count,
                        "sanity_ok": True,
                        "table_sha256": _sha256(span),
                    }
                    valid_count += 1
                    break

        if chosen is None:
            reason = (
                "pointer_out_of_range"
                if saw_out_of_range and not saw_sanity_fail
                else last_error
            )
            chosen = {
                "gba_address": last_addr if saw_sanity_fail else None,
                "stride": ANCHORS[name]["stride"] or 0,
                "count_estimate": 0,
                "sanity_ok": False,
                "table_sha256": None,
                "reason": reason,
            }
        tables[name] = chosen

    if valid_count == len(VALIDATORS):
        status = "OK"
    elif valid_count > 0:
        status = "PARTIAL"
    else:
        status = "NO_TABLES_FOUND"

    return {
        "schema_version": 1,
        "rom_sha256": _sha256(rom),
        "rom_size": len(rom),
        "base_rom_sha256": _sha256(base) if base is not None else None,
        "tables": tables,
        "runtime_config": _build_runtime_config(rom, tables) if status == "OK" else None,
        "status": status,
    }


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--rom", type=Path, required=True, help="Local CFRU FireRed ROM (<= 64 MiB)")
    parser.add_argument("--base", type=Path, help="Optional local 16 MiB vanilla FireRed (rev 0 or rev 1) ROM")
    args = parser.parse_args(argv)
    try:
        rom = read_local(args.rom, MAX_ROM)
        base = read_local(args.base, MAX_ROM) if args.base else None
        report = extract_tables(rom, base)
    except (ValueError, OSError) as error:
        print(f"FAIL: {error}", file=sys.stderr)
        return 2
    print(json.dumps(report, indent=2, sort_keys=True))
    return 0


if __name__ == "__main__":
    sys.exit(main())
