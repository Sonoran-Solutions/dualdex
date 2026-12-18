#!/usr/bin/env python3
"""Generate and verify numeric-only R.O.W.E. v2.1.9.1 ROM species & move tables.

Reads ONLY the pinned numeric fields from the exact R.O.W.E. v2.1.9.1 Experimental ROM
(`fdf6a69e...`):
- `gBaseStats` (`0x08502C54`, 1960 x 64): u16 base stats at +0/+2/+4/+6/+8/+10
  (HP/Atk/Def/Spe/SpA/SpD) and type1/type2 bytes at +12/+13.
- `gBattleMoves` (`0x08435298`, 943 x 56): power (+2), type (+3), accuracy (+4), pp (+5),
  and split (+0x10: 0=Physical, 1=Special, 2=Status, 3=Adaptive -> fail-closed).

Emits zero game text into:
- `app/src/main/java/com/dualdex/pokemon/rowe/RoweBaseStatsTable.kt`
- `app/src/main/java/com/dualdex/pokemon/rowe/RoweMoveMetaTable.kt`

Regeneration requires `--rom <path>` (developer-only; never commit ROMs).
CI verification uses `--verify` (100% ROM-free; checks SHA-256 pins, digests, and byte-exactness).
"""
from __future__ import annotations

import argparse
import hashlib
import re
import struct
import sys
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[2]
BASE_STATS_OUT = REPO_ROOT / "app/src/main/java/com/dualdex/pokemon/rowe/RoweBaseStatsTable.kt"
MOVE_META_OUT = REPO_ROOT / "app/src/main/java/com/dualdex/pokemon/rowe/RoweMoveMetaTable.kt"

EXPECTED_ROM_SHA256 = "fdf6a69e9556efd4b7ff96829c0fba85072e6d91c3ec96faed744765c4a772d3"

BASE_STATS_ADDR = 0x08502C54
BASE_STATS_OFFSET = BASE_STATS_ADDR - 0x08000000
BASE_STATS_STRIDE = 64
SPECIES_COUNT = 1960
EXPECTED_BASE_STATS_SHA256 = "e1bfcfc8110b60470d2ad8475101cd75056d6cbcf3a42f0462f5cdd85b024f20"

BATTLE_MOVES_ADDR = 0x08435298
BATTLE_MOVES_OFFSET = BATTLE_MOVES_ADDR - 0x08000000
BATTLE_MOVES_STRIDE = 56
MOVE_COUNT = 943
EXPECTED_BATTLE_MOVES_SHA256 = "52978c7e16a4ec4191425c59686b35c4039460af41e80d6ca7415e132a49c9bc"

VALID_TYPE_IDS = frozenset({0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18})
VALID_SPLIT_VALUES = frozenset({0, 1, 2, 3})


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def base_stats_digest(rows: list[tuple[int, int, int, int, int, int, int, int]]) -> str:
    buf = bytearray()
    for hp, atk, df, spe, spa, spd, t1, t2 in rows:
        buf += struct.pack("<6HBB", hp, atk, df, spe, spa, spd, t1, t2)
    return sha256_bytes(bytes(buf))


def move_meta_digest(rows: list[tuple[int, int, int, int, int]]) -> str:
    buf = bytearray()
    for pwr, mtype, acc, pp, split in rows:
        buf += struct.pack("<5B", pwr, mtype, acc, pp, split)
    return sha256_bytes(bytes(buf))


def extract_from_rom_bytes(
    rom: bytes,
    *,
    expected_rom_sha256: str | None = EXPECTED_ROM_SHA256,
    expected_base_stats_sha256: str | None = EXPECTED_BASE_STATS_SHA256,
    expected_battle_moves_sha256: str | None = EXPECTED_BATTLE_MOVES_SHA256,
) -> tuple[list[tuple[int, int, int, int, int, int, int, int]], list[tuple[int, int, int, int, int]]]:
    rom_sha = sha256_bytes(rom)
    if expected_rom_sha256 is not None and rom_sha != expected_rom_sha256:
        raise ValueError(f"ROM SHA-256 mismatch: expected {expected_rom_sha256}, got {rom_sha}")

    bs_end = BASE_STATS_OFFSET + SPECIES_COUNT * BASE_STATS_STRIDE
    bm_end = BATTLE_MOVES_OFFSET + MOVE_COUNT * BATTLE_MOVES_STRIDE
    if len(rom) < max(bs_end, bm_end):
        raise ValueError(f"ROM too short ({len(rom)} bytes)")

    bs_span = rom[BASE_STATS_OFFSET:bs_end]
    bs_sha = sha256_bytes(bs_span)
    if expected_base_stats_sha256 is not None and bs_sha != expected_base_stats_sha256:
        raise ValueError(
            f"gBaseStats SHA-256 mismatch: expected {expected_base_stats_sha256}, got {bs_sha}"
        )

    bm_span = rom[BATTLE_MOVES_OFFSET:bm_end]
    bm_sha = sha256_bytes(bm_span)
    if expected_battle_moves_sha256 is not None and bm_sha != expected_battle_moves_sha256:
        raise ValueError(
            f"gBattleMoves SHA-256 mismatch: expected {expected_battle_moves_sha256}, got {bm_sha}"
        )

    species_rows: list[tuple[int, int, int, int, int, int, int, int]] = []
    for sid in range(SPECIES_COUNT):
        row = bs_span[sid * BASE_STATS_STRIDE : (sid + 1) * BASE_STATS_STRIDE]
        hp, atk, df, spe, spa, spd = struct.unpack_from("<6H", row, 0)
        t1, t2 = row[12], row[13]
        for stat in (hp, atk, df, spe, spa, spd):
            if stat > 255:
                raise ValueError(f"Species {sid} u16 base stat {stat} exceeds 8-bit packed domain")
        if any((hp, atk, df, spe, spa, spd)) and (t1 not in VALID_TYPE_IDS or t2 not in VALID_TYPE_IDS):
            raise ValueError(f"Species {sid} has invalid type IDs ({t1}, {t2})")
        species_rows.append((hp, atk, df, spe, spa, spd, t1, t2))

    move_rows: list[tuple[int, int, int, int, int]] = []
    for mid in range(MOVE_COUNT):
        row = bm_span[mid * BATTLE_MOVES_STRIDE : (mid + 1) * BATTLE_MOVES_STRIDE]
        pwr, mtype, acc, pp, split = row[2], row[3], row[4], row[5], row[16]
        if mid > 0:
            if mtype not in VALID_TYPE_IDS:
                raise ValueError(f"Move {mid} has invalid type ID {mtype}")
            if split not in VALID_SPLIT_VALUES:
                raise ValueError(f"Move {mid} has invalid split value {split}")
        move_rows.append((pwr, mtype, acc, pp, split))

    return species_rows, move_rows


def _format_int_array(values: list[int], per_line: int = 12) -> str:
    rows = []
    for base in range(0, len(values), per_line):
        chunk = ", ".join(str(v) for v in values[base : base + per_line])
        rows.append(f"        /* {base} */ {chunk},")
    rows[-1] = rows[-1].rstrip(",")
    return "\n".join(rows)


def render_base_stats_kotlin(
    rows: list[tuple[int, int, int, int, int, int, int, int]],
    generator_sha: str,
) -> str:
    if len(rows) != SPECIES_COUNT:
        raise ValueError(f"Expected {SPECIES_COUNT} species rows, got {len(rows)}")
    stats_a: list[int] = []
    stats_b: list[int] = []
    types: list[int] = []
    for sid, (hp, atk, df, spe, spa, spd, t1, t2) in enumerate(rows):
        for v in (hp, atk, df, spe, spa, spd, t1, t2):
            if not (0 <= v <= 255):
                raise ValueError(f"Species {sid} field out of u8 bounds: {v}")
        stats_a.append(hp | (atk << 8) | (df << 16))
        stats_b.append(spe | (spa << 8) | (spd << 16))
        types.append(t1 | (t2 << 8))
    digest = base_stats_digest(rows)
    return (
        "package com.dualdex.pokemon.rowe\n\n"
        "/**\n"
        " * Generated by tools/rom-evidence/generate_rowe_tables.py. DO NOT EDIT.\n"
        " * Numbers only: exact R.O.W.E. v2.1.9.1 gBaseStats (0x08502C54, 1960 x 64):\n"
        " * u16 base stats at +0/+2/+4/+6/+8/+10 (HP/Atk/Def/Spe/SpA/SpD) and types at +12/+13.\n"
        " * Regenerate with --rom <private-rom>; ROM-free integrity check: --verify.\n"
        " */\n"
        "internal object RoweBaseStatsTable {\n"
        f'    const val ROM_SHA256: String = "{EXPECTED_ROM_SHA256}"\n'
        f'    const val BASE_STATS_SHA256: String = "{EXPECTED_BASE_STATS_SHA256}"\n'
        f'    const val GENERATOR_SHA256: String = "{generator_sha}"\n'
        f"    const val SPECIES_COUNT: Int = {SPECIES_COUNT}\n"
        f'    const val DATA_DIGEST: String = "{digest}"\n\n'
        "    // Packed (hp | (atk << 8) | (def << 16))\n"
        "    private val STATS_A: IntArray = intArrayOf(\n"
        f"{_format_int_array(stats_a)}\n"
        "    )\n\n"
        "    // Packed (spe | (spa << 8) | (spd << 16))\n"
        "    private val STATS_B: IntArray = intArrayOf(\n"
        f"{_format_int_array(stats_b)}\n"
        "    )\n\n"
        "    // Packed (type1Id | (type2Id << 8))\n"
        "    private val TYPES: IntArray = intArrayOf(\n"
        f"{_format_int_array(types)}\n"
        "    )\n\n"
        "    fun hasNonZeroStats(id: Int): Boolean =\n"
        "        id in 1 until SPECIES_COUNT && (STATS_A[id] != 0 || STATS_B[id] != 0)\n\n"
        "    fun baseHp(id: Int): Int = STATS_A[id] and 0xFF\n"
        "    fun baseAtk(id: Int): Int = (STATS_A[id] ushr 8) and 0xFF\n"
        "    fun baseDef(id: Int): Int = (STATS_A[id] ushr 16) and 0xFF\n"
        "    fun baseSpe(id: Int): Int = STATS_B[id] and 0xFF\n"
        "    fun baseSpA(id: Int): Int = (STATS_B[id] ushr 8) and 0xFF\n"
        "    fun baseSpD(id: Int): Int = (STATS_B[id] ushr 16) and 0xFF\n"
        "    fun type1Id(id: Int): Int = TYPES[id] and 0xFF\n"
        "    fun type2Id(id: Int): Int = (TYPES[id] ushr 8) and 0xFF\n"
        "}\n"
    )


def render_move_meta_kotlin(
    rows: list[tuple[int, int, int, int, int]],
    generator_sha: str,
) -> str:
    if len(rows) != MOVE_COUNT:
        raise ValueError(f"Expected {MOVE_COUNT} move rows, got {len(rows)}")
    core: list[int] = []
    acc_pp: list[int] = []
    for mid, (pwr, mtype, acc, pp, split) in enumerate(rows):
        for v in (pwr, mtype, acc, pp, split):
            if not (0 <= v <= 255):
                raise ValueError(f"Move {mid} field out of u8 bounds: {v}")
        if mid > 0 and split not in VALID_SPLIT_VALUES:
            raise ValueError(f"Move {mid} has invalid split value {split}")
        core.append(pwr | (mtype << 8) | (split << 16))
        acc_pp.append(acc | (pp << 8))
    digest = move_meta_digest(rows)
    return (
        "package com.dualdex.pokemon.rowe\n\n"
        "/**\n"
        " * Generated by tools/rom-evidence/generate_rowe_tables.py. DO NOT EDIT.\n"
        " * Numbers only: exact R.O.W.E. v2.1.9.1 gBattleMoves (0x08435298, 943 x 56):\n"
        " * power (+2), type (+3), accuracy (+4), pp (+5), split (+0x10: 0=Phys, 1=Spec, 2=Stat, 3=Adaptive).\n"
        " * Regenerate with --rom <private-rom>; ROM-free integrity check: --verify.\n"
        " */\n"
        "internal object RoweMoveMetaTable {\n"
        f'    const val ROM_SHA256: String = "{EXPECTED_ROM_SHA256}"\n'
        f'    const val BATTLE_MOVES_SHA256: String = "{EXPECTED_BATTLE_MOVES_SHA256}"\n'
        f'    const val GENERATOR_SHA256: String = "{generator_sha}"\n'
        f"    const val MOVE_COUNT: Int = {MOVE_COUNT}\n"
        "    const val SPLIT_PHYSICAL: Int = 0\n"
        "    const val SPLIT_SPECIAL: Int = 1\n"
        "    const val SPLIT_STATUS: Int = 2\n"
        "    const val SPLIT_ADAPTIVE: Int = 3\n"
        f'    const val DATA_DIGEST: String = "{digest}"\n\n'
        "    // Packed (power | (typeId << 8) | (split << 16))\n"
        "    private val CORE: IntArray = intArrayOf(\n"
        f"{_format_int_array(core)}\n"
        "    )\n\n"
        "    // Packed (accuracy | (pp << 8))\n"
        "    private val ACC_PP: IntArray = intArrayOf(\n"
        f"{_format_int_array(acc_pp)}\n"
        "    )\n\n"
        "    fun power(id: Int): Int = CORE[id] and 0xFF\n"
        "    fun typeId(id: Int): Int = (CORE[id] ushr 8) and 0xFF\n"
        "    fun split(id: Int): Int = (CORE[id] ushr 16) and 0xFF\n"
        "    fun accuracy(id: Int): Int = ACC_PP[id] and 0xFF\n"
        "    fun pp(id: Int): Int = (ACC_PP[id] ushr 8) and 0xFF\n"
        "    fun isAdaptiveSplit(id: Int): Boolean =\n"
        "        id in 1 until MOVE_COUNT && split(id) == SPLIT_ADAPTIVE\n"
        "    fun isSplitVerified(id: Int): Boolean =\n"
        "        id in 1 until MOVE_COUNT && split(id) in SPLIT_PHYSICAL..SPLIT_STATUS\n"
        "}\n"
    )


def _parse_int_array(text: str, name: str) -> list[int]:
    m = re.search(rf"private val {name}: IntArray = intArrayOf\(([\s\S]*?)\)", text)
    if not m:
        raise ValueError(f"Missing {name} IntArray")
    cleaned = re.sub(r"/\*.*?\*/", "", m.group(1))
    return [int(tok) for tok in re.findall(r"\d+", cleaned)]


def verify_committed(
    base_stats_path: Path = BASE_STATS_OUT,
    move_meta_path: Path = MOVE_META_OUT,
) -> tuple[int, int]:
    gen_sha = sha256_bytes(Path(__file__).read_bytes())

    bs_text = base_stats_path.read_text(encoding="utf-8")
    stats_a = _parse_int_array(bs_text, "STATS_A")
    stats_b = _parse_int_array(bs_text, "STATS_B")
    types = _parse_int_array(bs_text, "TYPES")
    if not (len(stats_a) == len(stats_b) == len(types) == SPECIES_COUNT):
        raise ValueError("RoweBaseStatsTable array length mismatch")
    bs_rows = [
        (
            a & 0xFF,
            (a >> 8) & 0xFF,
            (a >> 16) & 0xFF,
            b & 0xFF,
            (b >> 8) & 0xFF,
            (b >> 16) & 0xFF,
            t & 0xFF,
            (t >> 8) & 0xFF,
        )
        for a, b, t in zip(stats_a, stats_b, types)
    ]
    expected_bs = render_base_stats_kotlin(bs_rows, gen_sha)
    if bs_text != expected_bs:
        raise ValueError("RoweBaseStatsTable.kt does not match canonical generator output")
    m_bs_dig = re.search(r'const val DATA_DIGEST: String = "([0-9a-f]{64})"', bs_text)
    if not m_bs_dig or m_bs_dig.group(1) != base_stats_digest(bs_rows):
        raise ValueError("DATA_DIGEST mismatch in RoweBaseStatsTable.kt")

    bm_text = move_meta_path.read_text(encoding="utf-8")
    core = _parse_int_array(bm_text, "CORE")
    acc_pp = _parse_int_array(bm_text, "ACC_PP")
    if not (len(core) == len(acc_pp) == MOVE_COUNT):
        raise ValueError("RoweMoveMetaTable array length mismatch")
    bm_rows = [
        (c & 0xFF, (c >> 8) & 0xFF, ap & 0xFF, (ap >> 8) & 0xFF, (c >> 16) & 0xFF)
        for c, ap in zip(core, acc_pp)
    ]
    expected_bm = render_move_meta_kotlin(bm_rows, gen_sha)
    if bm_text != expected_bm:
        raise ValueError("RoweMoveMetaTable.kt does not match canonical generator output")
    m_bm_dig = re.search(r'const val DATA_DIGEST: String = "([0-9a-f]{64})"', bm_text)
    if not m_bm_dig or m_bm_dig.group(1) != move_meta_digest(bm_rows):
        raise ValueError("DATA_DIGEST mismatch in RoweMoveMetaTable.kt")

    adaptive_ids = [i for i in range(1, MOVE_COUNT) if bm_rows[i][4] == 3]
    if adaptive_ids != [344, 729, 825]:
        raise ValueError(f"Unexpected R.O.W.E. adaptive move set: {adaptive_ids}")
    return len(bs_rows), len(bm_rows)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    group = parser.add_mutually_exclusive_group(required=True)
    group.add_argument("--rom", type=Path, help="Private R.O.W.E. v2.1.9.1 ROM for regeneration")
    group.add_argument("--verify", action="store_true", help="ROM-free integrity verification")
    args = parser.parse_args(argv)
    try:
        if args.verify:
            sp_n, mv_n = verify_committed()
            print(
                f"OK: {BASE_STATS_OUT.relative_to(REPO_ROOT)} ({sp_n} species) and "
                f"{MOVE_META_OUT.relative_to(REPO_ROOT)} ({mv_n} moves) verified"
            )
            return 0
        rom = args.rom.read_bytes()
        bs_rows, bm_rows = extract_from_rom_bytes(rom)
        gen_sha = sha256_bytes(Path(__file__).read_bytes())
        BASE_STATS_OUT.write_text(render_base_stats_kotlin(bs_rows, gen_sha), encoding="utf-8")
        MOVE_META_OUT.write_text(render_move_meta_kotlin(bm_rows, gen_sha), encoding="utf-8")
        print(
            f"Wrote {BASE_STATS_OUT.relative_to(REPO_ROOT)} ({len(bs_rows)} species, "
            f"digest={base_stats_digest(bs_rows)[:16]}...) and "
            f"{MOVE_META_OUT.relative_to(REPO_ROOT)} ({len(bm_rows)} moves, "
            f"digest={move_meta_digest(bm_rows)[:16]}...)"
        )
        return 0
    except (OSError, ValueError) as exc:
        print(f"FAIL: {exc}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
