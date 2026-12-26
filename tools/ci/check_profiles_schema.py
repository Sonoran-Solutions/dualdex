#!/usr/bin/env python3
"""Fail-closed schema, trust-invariant, and gamedata cross-check for ROM profiles.

Validates every profile JSON under app/src/main/assets/profiles/*.json against
the schemaVersion=1 contract, trust/capability flag invariants, GBA memory
address bounds, URL safety, catalog uniqueness (no duplicate IDs or colliding
SHA-256 hashes), regression guards, and gamedata/gen3/*.json + pokemon_reader.h
layout consistency.
"""

from __future__ import annotations

import argparse
import json
import re
import sys
from pathlib import Path
from urllib.parse import urlparse

CURRENT_SCHEMA_VERSION = 1

ID_SLUG_RE = re.compile(r"^[a-z0-9_]+$")
SHA256_HEX_RE = re.compile(r"^[0-9a-f]{64}$")
NDS_GAME_CODE_RE = re.compile(r"^[A-Z0-9]{4}$")
SYSTEM_IDS = ("gba", "gb", "gbc", "nds")

EWRAM_BASE = 0x02000000
EWRAM_END = 0x0203FFFF
IWRAM_BASE = 0x03000000
IWRAM_END = 0x03007FFF
ROM_BASE = 0x08000000
ROM_END = 0x09FFFFFF

BOOLEAN_FIELDS = (
    "hasEvs",
    "hasIvs",
    "hasPhysSpecSplit",
    "steelResistsGhostDark",
    "cfruOffsets",
    "isVerified",
    "interactiveControlsVerified",
    "memoryLayoutVerified",
    "battleStateReadVerified",
    "battleUiVerified",
    "commandCursorVerified",
    "moveCursorVerified",
    "partyCursorVerified",
    "moveSelectionVerified",
    "partySwitchVerified",
    "partyActionMenuVerified",
)

# Optional per-build party mini-icon tables: {sha256: {...}}. Mirrors ProfileSchemaValidator.kt.
ICON_TABLE_ADDRESSES = {"iconPointerTable": 4, "paletteIndexTable": 1, "paletteTable": 4}
ICON_TABLE_COUNTS = {
    "speciesCount": (1, 4096),
    "paletteCount": (1, 16),
    "frameCount": (1, 2),
    "unownFormBase": (1, 4096),
}
ICON_TABLE_FLAGS = ("paletteTableHasPointers", "lz77")

BATTLE_READ_GUARD_IDS: tuple[str, ...] = ()


def is_exact_int(value: object) -> bool:
    return isinstance(value, int) and not isinstance(value, bool)


def is_valid_gba_address_or_unset(value: int) -> bool:
    return (
        value == 0
        or EWRAM_BASE <= value <= EWRAM_END
        or IWRAM_BASE <= value <= IWRAM_END
        or ROM_BASE <= value <= ROM_END
    )


def is_valid_https_url(url: str) -> bool:
    if not url or not url.strip():
        return False
    if any(ch.isspace() or ord(ch) < 0x20 for ch in url):
        return False
    if not url.startswith("https://"):
        return False
    parsed = urlparse(url)
    return parsed.scheme == "https" and bool(parsed.netloc)


def parse_native_game_ids(header_path: Path) -> dict[str, int]:
    text = header_path.read_text(encoding="utf-8")
    enum_match = re.search(r"typedef\s+enum\s*\{([\s\S]*?)\}\s*GbaGameId\s*;", text)
    if not enum_match:
        raise ValueError(f"Unable to locate GbaGameId enum in {header_path}")
    entry_re = re.compile(r"^\s*(GAME_[A-Z0-9_]+)(?:\s*=\s*(\d+))?\s*,?\s*(?://.*)?$")
    mapping: dict[str, int] = {}
    next_id = 0
    for line in enum_match.group(1).splitlines():
        if not line.lstrip().startswith("GAME_"):
            continue
        m = entry_re.match(line)
        if not m:
            raise ValueError(f"Unable to parse GbaGameId entry: {line}")
        gid = int(m.group(2)) if m.group(2) is not None else next_id
        next_id = gid + 1
        mapping[m.group(1)] = gid
    return mapping


def parse_int_or_hex(value: object) -> int:
    if isinstance(value, int) and not isinstance(value, bool):
        return value
    if isinstance(value, str):
        return int(value, 0)
    raise ValueError(f"Expected int or hex string, got {value!r}")


def _non_inheritable_gamedata_fields() -> frozenset[str]:
    gen_dir = str(Path(__file__).resolve().parents[1] / "gamedata")
    if gen_dir not in sys.path:
        sys.path.insert(0, gen_dir)
    from generate_gamedata import NON_INHERITABLE_FIELDS  # noqa: PLC0415
    return NON_INHERITABLE_FIELDS


def resolve_gamedata_fields(configs: dict[str, dict], cfg_id: str) -> dict[str, object]:
    # `pointers` and `quirks` are left out: only party addresses and hasEvs/hasIvs are compared.
    non_inheritable = _non_inheritable_gamedata_fields()
    cfg = configs[cfg_id]
    base_id = cfg.get("base")
    merged: dict[str, object] = {}
    if base_id:
        for key, val in resolve_gamedata_fields(configs, base_id).items():
            if key not in non_inheritable:
                merged[key] = val
    for key, val in cfg.get("fields", {}).items():
        if val is None:
            merged.pop(key, None)
        else:
            merged[key] = val
    return merged


IWRAM_BASE = 0x03000000


def extract_gamedata_gba_address(field_val: object) -> int:
    if field_val is None:
        return 0
    if isinstance(field_val, dict):
        if "ewram" in field_val:
            return EWRAM_BASE + parse_int_or_hex(field_val["ewram"])
        if "iwram" in field_val:
            return IWRAM_BASE + parse_int_or_hex(field_val["iwram"])
        if "gba" in field_val:
            return parse_int_or_hex(field_val["gba"])
    return 0


def extract_gamedata_party_address(resolved: dict[str, object], side: str) -> int:
    addr = extract_gamedata_gba_address(resolved.get(f"{side}_party_offset"))
    if addr != 0:
        return addr
    return extract_gamedata_gba_address(resolved.get(f"{side}_party_gba_address"))


def extract_gamedata_bool(field_val: object) -> bool | None:
    if isinstance(field_val, bool):
        return field_val
    if isinstance(field_val, dict) and isinstance(field_val.get("value"), bool):
        return field_val["value"]
    return None


def validate_icon_tables(tables: object, hashes: list) -> list[str]:
    if tables is None:
        return []
    if not isinstance(tables, dict):
        return ["iconTables must be an object keyed by ROM SHA-256"]
    errors: list[str] = []
    for sha256, table in tables.items():
        path = f"iconTables.{sha256}"
        if sha256 not in hashes:
            errors.append(f"{path} must be one of this profile's sha256Hashes")
        if not isinstance(table, dict):
            errors.append(f"{path} must be an object")
            continue
        for name, alignment in ICON_TABLE_ADDRESSES.items():
            value = table.get(name)
            if not is_exact_int(value) or not ROM_BASE <= value <= ROM_END or value % alignment:
                errors.append(f"{path}.{name} must be a {alignment}-byte aligned GBA ROM address")
        for name, (low, high) in ICON_TABLE_COUNTS.items():
            if name in table or name == "speciesCount":
                value = table.get(name)
                if not is_exact_int(value) or not low <= value <= high:
                    errors.append(f"{path}.{name} must be an integer in {low}..{high}")
        for name in ICON_TABLE_FLAGS:
            if name in table and not isinstance(table[name], bool):
                errors.append(f"{path}.{name} must be a boolean")
    return errors


def validate_profile_doc(doc: object, source_name: str) -> list[str]:
    errors: list[str] = []
    if not isinstance(doc, dict):
        return [f"{source_name}: JSON root must be an object"]

    pid = doc.get("id") if isinstance(doc.get("id"), str) else "<unknown>"

    # 1. schemaVersion
    if "schemaVersion" not in doc or doc["schemaVersion"] is None:
        errors.append(f"{source_name} ({pid}): missing required schemaVersion")
    elif not is_exact_int(doc["schemaVersion"]):
        errors.append(f"{source_name} ({pid}): schemaVersion must be an integer")
    elif doc["schemaVersion"] != CURRENT_SCHEMA_VERSION:
        errors.append(
            f"{source_name} ({pid}): unsupported schemaVersion {doc['schemaVersion']} "
            f"(expected {CURRENT_SCHEMA_VERSION})"
        )

    # 2. Required identity fields
    for req in ("id", "name", "baseGame", "engine"):
        val = doc.get(req)
        if not isinstance(val, str) or not val.strip():
            errors.append(f"{source_name} ({pid}): field '{req}' must be a non-blank string")

    if isinstance(doc.get("id"), str) and doc["id"].strip():
        if not ID_SLUG_RE.match(doc["id"]):
            errors.append(f"{source_name} ({pid}): id '{doc['id']}' must match [a-z0-9_]+")
        elif Path(source_name).stem != doc["id"]:
            errors.append(
                f"{source_name} ({pid}): filename stem '{Path(source_name).stem}' "
                f"does not match profile id '{doc['id']}'"
            )

    game_id = doc.get("gameId", 0)
    if not is_exact_int(game_id) or game_id < 0:
        errors.append(f"{source_name} ({pid}): gameId must be an integer >= 0")

    # 2b. System and NDS game codes
    system_id = doc.get("systemId", "gba")
    game_codes = doc.get("gameCodes", [])
    if system_id not in SYSTEM_IDS:
        errors.append(f"{source_name} ({pid}): systemId must be one of {', '.join(SYSTEM_IDS)}")
    if not isinstance(game_codes, list) or not all(isinstance(c, str) for c in game_codes):
        errors.append(f"{source_name} ({pid}): gameCodes must be an array of strings")
    elif system_id == "nds":
        if (
            not game_codes
            or len(set(game_codes)) != len(game_codes)
            or not all(NDS_GAME_CODE_RE.fullmatch(c) for c in game_codes)
        ):
            errors.append(f"{source_name} ({pid}): an NDS profile needs distinct 4-character uppercase gameCodes")
        # These address the GBA readers, which must never run on a DS core.
        if any(doc.get(f, 0) != 0 for f in ("gameId", "playerPartyOffset", "enemyPartyOffset")):
            errors.append(
                f"{source_name} ({pid}): an NDS profile must leave gameId, playerPartyOffset and enemyPartyOffset at 0"
            )
    elif game_codes:
        errors.append(f"{source_name} ({pid}): gameCodes is only valid for NDS profiles")

    # 3. Boolean field types
    for bfield in BOOLEAN_FIELDS:
        if bfield in doc and not isinstance(doc[bfield], bool):
            errors.append(f"{source_name} ({pid}): field '{bfield}' must be a boolean")

    # 4. SHA-256 hash integrity
    hashes = doc.get("sha256Hashes", [])
    if not isinstance(hashes, list):
        errors.append(f"{source_name} ({pid}): sha256Hashes must be an array")
        hashes = []
    else:
        seen_hashes: set[str] = set()
        for idx, h in enumerate(hashes):
            if not isinstance(h, str) or not SHA256_HEX_RE.match(h):
                errors.append(
                    f"{source_name} ({pid}): sha256Hashes[{idx}] must be a 64-char lowercase hex string"
                )
            elif h in seen_hashes:
                errors.append(f"{source_name} ({pid}): duplicate sha256 hash '{h}'")
            else:
                seen_hashes.add(h)

    errors.extend(f"{source_name} ({pid}): {err}" for err in validate_icon_tables(doc.get("iconTables"), hashes))

    # 5. Trust / verification invariants (fail closed)
    is_verified = doc.get("isVerified", False) is True
    memory_layout_verified = doc.get("memoryLayoutVerified", False) is True
    battle_state_read_verified = doc.get("battleStateReadVerified", False) is True
    battle_ui_verified = doc.get("battleUiVerified", False) is True
    interactive_controls_verified = doc.get("interactiveControlsVerified", False) is True
    command_cursor_verified = doc.get("commandCursorVerified", False) is True
    move_cursor_verified = doc.get("moveCursorVerified", False) is True
    party_cursor_verified = doc.get("partyCursorVerified", False) is True
    move_selection_verified = doc.get("moveSelectionVerified", False) is True
    party_switch_verified = doc.get("partySwitchVerified", False) is True
    party_action_menu_verified = doc.get("partyActionMenuVerified", False) is True

    if is_verified and len(hashes) == 0:
        errors.append(f"{source_name} ({pid}): isVerified=true requires non-empty sha256Hashes")
    # gameId selects a GBA layout. A DS layout belongs to its own reader, and gameId stays 0 there.
    lacks_game_id = system_id != "nds" and (not is_exact_int(game_id) or game_id <= 0)
    if is_verified and lacks_game_id:
        errors.append(f"{source_name} ({pid}): isVerified=true requires gameId > 0")
    if memory_layout_verified and not is_verified:
        errors.append(f"{source_name} ({pid}): memoryLayoutVerified=true requires isVerified=true")
    if memory_layout_verified and lacks_game_id:
        errors.append(f"{source_name} ({pid}): memoryLayoutVerified=true requires gameId > 0")
    if battle_state_read_verified and not memory_layout_verified:
        errors.append(
            f"{source_name} ({pid}): battleStateReadVerified=true requires memoryLayoutVerified=true"
        )
    if battle_ui_verified and not battle_state_read_verified:
        errors.append(
            f"{source_name} ({pid}): battleUiVerified=true requires battleStateReadVerified=true"
        )
    if interactive_controls_verified and (not battle_state_read_verified or not battle_ui_verified):
        errors.append(
            f"{source_name} ({pid}): interactiveControlsVerified=true requires battleStateReadVerified and battleUiVerified"
        )
    if command_cursor_verified and not battle_ui_verified:
        errors.append(f"{source_name} ({pid}): commandCursorVerified=true requires battleUiVerified=true")
    if move_cursor_verified and not battle_ui_verified:
        errors.append(f"{source_name} ({pid}): moveCursorVerified=true requires battleUiVerified=true")
    if party_cursor_verified and not battle_ui_verified:
        errors.append(f"{source_name} ({pid}): partyCursorVerified=true requires battleUiVerified=true")
    if move_selection_verified and not (battle_ui_verified and command_cursor_verified and move_cursor_verified):
        errors.append(
            f"{source_name} ({pid}): moveSelectionVerified=true requires battleUiVerified, commandCursorVerified, moveCursorVerified"
        )
    if party_action_menu_verified and not (battle_ui_verified and party_cursor_verified):
        errors.append(
            f"{source_name} ({pid}): partyActionMenuVerified=true requires battleUiVerified and partyCursorVerified"
        )
    if party_switch_verified and not (
        battle_ui_verified and command_cursor_verified and party_cursor_verified and party_action_menu_verified
    ):
        errors.append(
            f"{source_name} ({pid}): partySwitchVerified=true requires battleUiVerified, commandCursorVerified, partyCursorVerified, partyActionMenuVerified"
        )

    # 6. Memory offsets
    for offset_field in ("playerPartyOffset", "enemyPartyOffset"):
        if offset_field in doc:
            val = doc[offset_field]
            if not is_exact_int(val) or not is_valid_gba_address_or_unset(val):
                errors.append(
                    f"{source_name} ({pid}): {offset_field}={val!r} must be 0 or within GBA EWRAM/IWRAM/ROM bounds"
                )

    # 7. docsUrl safety
    docs_url = doc.get("docsUrl")
    if docs_url is not None:
        if not isinstance(docs_url, str):
            errors.append(f"{source_name} ({pid}): docsUrl must be a string or null")
        elif docs_url.strip() and not is_valid_https_url(docs_url):
            errors.append(f"{source_name} ({pid}): docsUrl '{docs_url}' must be a valid https:// URL")

    # 8. customSpecies sanity
    custom_species = doc.get("customSpecies")
    if custom_species is not None:
        if not isinstance(custom_species, dict):
            errors.append(f"{source_name} ({pid}): customSpecies must be an object")
        else:
            for key, entry in custom_species.items():
                if not key.isdigit() or int(key) <= 0:
                    errors.append(f"{source_name} ({pid}): customSpecies key '{key}' must be a positive integer")
                    continue
                if not isinstance(entry, dict):
                    errors.append(f"{source_name} ({pid}): customSpecies.{key} must be an object")
                    continue
                for sf in ("name", "type1"):
                    if not isinstance(entry.get(sf), str) or not entry[sf].strip():
                        errors.append(f"{source_name} ({pid}): customSpecies.{key}.{sf} must be a non-blank string")
                t2 = entry.get("type2")
                if t2 is not None and (not isinstance(t2, str) or not t2.strip()):
                    errors.append(f"{source_name} ({pid}): customSpecies.{key}.type2 must be null or non-blank string")
                for stat in ("hp", "atk", "def", "spa", "spd", "spe"):
                    if stat in entry and (not is_exact_int(entry[stat]) or entry[stat] < 0):
                        errors.append(
                            f"{source_name} ({pid}): customSpecies.{key}.{stat} must be an integer >= 0"
                        )

    return errors


def verify_repository(root: Path) -> tuple[list[str], int]:
    errors: list[str] = []
    profiles_dir = root / "app/src/main/assets/profiles"
    if not profiles_dir.is_dir():
        return [f"Missing profiles directory: {profiles_dir}"], 0

    profile_files = sorted(profiles_dir.glob("*.json"))
    if not profile_files:
        return [f"No profile JSON files found in {profiles_dir}"], 0

    loaded: list[tuple[Path, dict]] = []
    for path in profile_files:
        try:
            doc = json.loads(path.read_text(encoding="utf-8"))
        except Exception as exc:
            errors.append(f"{path.name}: malformed JSON ({exc})")
            continue
        errors.extend(validate_profile_doc(doc, path.name))
        if isinstance(doc, dict):
            loaded.append((path, doc))

    # Catalog-level checks: duplicate IDs and colliding SHA-256 hashes.
    seen_ids: dict[str, str] = {}
    seen_hashes: dict[str, str] = {}
    profiles_by_id: dict[str, dict] = {}
    for path, doc in loaded:
        pid = doc.get("id")
        if isinstance(pid, str) and pid:
            if pid in seen_ids:
                errors.append(f"Duplicate profile id '{pid}' in {seen_ids[pid]} and {path.name}")
            else:
                seen_ids[pid] = path.name
                profiles_by_id[pid] = doc
        hashes = doc.get("sha256Hashes")
        if isinstance(hashes, list):
            for h in hashes:
                if isinstance(h, str) and h:
                    norm = h.lower()
                    if norm in seen_hashes and seen_hashes[norm] != pid:
                        errors.append(
                            f"Colliding sha256 '{norm}' between '{seen_hashes[norm]}' and '{pid}' ({path.name})"
                        )
                    else:
                        seen_hashes[norm] = str(pid)

    # Regression guard: all 16 verified ROM profiles now have 2-boot live battle verification; vanilla, rowe & CFRU keep interactive controls closed.
    for guarded_id in BATTLE_READ_GUARD_IDS:
        if guarded_id not in profiles_by_id:
            errors.append(f"Missing expected profile '{guarded_id}'")
        elif profiles_by_id[guarded_id].get("battleStateReadVerified", False) is not False:
            errors.append(f"Regression: '{guarded_id}' must keep battleStateReadVerified=false")
    for non_interactive_id in (
        "vanilla_firered",
        "vanilla_emerald",
        "rowe",
        "unbound",
        "radical_red",
        "gs_chronicles",
        "pokemon_odyssey",
    ):
        if profiles_by_id.get(non_interactive_id, {}).get("interactiveControlsVerified", False) is not False:
            errors.append(f"Regression: '{non_interactive_id}' must keep interactiveControlsVerified=false")
        if profiles_by_id.get(non_interactive_id, {}).get("moveSelectionVerified", False) is not False:
            errors.append(f"Regression: '{non_interactive_id}' must keep moveSelectionVerified=false")

    # Cross-check against gamedata/gen3/*.json and native/include/pokemon_reader.h.
    header_path = root / "native/include/pokemon_reader.h"
    gamedata_dir = root / "gamedata/gen3"
    if not header_path.is_file():
        errors.append(f"Missing native header: {header_path}")
    elif not gamedata_dir.is_dir():
        errors.append(f"Missing gamedata directory: {gamedata_dir}")
    else:
        native_ids = parse_native_game_ids(header_path)
        gd_configs: dict[str, dict] = {}
        gd_by_game_id: dict[int, dict] = {}
        for gd_path in sorted(gamedata_dir.glob("*.json")):
            gd_doc = json.loads(gd_path.read_text(encoding="utf-8"))
            gd_configs[gd_doc["id"]] = gd_doc
            sym = gd_doc.get("gameId")
            if sym not in native_ids:
                errors.append(f"gamedata/{gd_path.name}: unknown gameId symbol '{sym}'")
            else:
                gd_by_game_id[native_ids[sym]] = gd_doc

        for pid, doc in profiles_by_id.items():
            gid = doc.get("gameId", 0)
            if not is_exact_int(gid):
                continue
            if gid == 0:
                if doc.get("systemId", "gba") != "nds" and (
                    doc.get("isVerified", False) or doc.get("memoryLayoutVerified", False)
                ):
                    errors.append(f"{pid}: gameId=0 scaffold cannot claim verification")
                continue
            if gid not in gd_by_game_id:
                errors.append(f"{pid}: gameId={gid} has no matching gamedata/gen3/*.json config")
                continue
            gd_doc = gd_by_game_id[gid]
            # The app profile stays the trust gate; gamedata only mirrors which builds it names.
            gd_hashes = gd_doc.get("signature", {}).get("sha256", [])
            if sorted(doc.get("sha256Hashes") or []) != sorted(gd_hashes):
                errors.append(f"{pid}: sha256Hashes differ from gamedata/{gd_doc['id']} signature.sha256")
            resolved = resolve_gamedata_fields(gd_configs, gd_doc["id"])
            expected_player = extract_gamedata_party_address(resolved, "player")
            expected_enemy = extract_gamedata_party_address(resolved, "enemy")
            actual_player = doc.get("playerPartyOffset", 0)
            actual_enemy = doc.get("enemyPartyOffset", 0)
            if actual_player != expected_player:
                errors.append(
                    f"{pid}: playerPartyOffset {actual_player} != gamedata/{gd_doc['id']} {expected_player}"
                )
            if actual_enemy != expected_enemy:
                errors.append(
                    f"{pid}: enemyPartyOffset {actual_enemy} != gamedata/{gd_doc['id']} {expected_enemy}"
                )
            gd_evs = extract_gamedata_bool(resolved.get("has_evs"))
            gd_ivs = extract_gamedata_bool(resolved.get("has_ivs"))
            if gd_evs is not None and doc.get("hasEvs") != gd_evs:
                errors.append(f"{pid}: hasEvs {doc.get('hasEvs')} != gamedata/{gd_doc['id']} {gd_evs}")
            if gd_ivs is not None and doc.get("hasIvs") != gd_ivs:
                errors.append(f"{pid}: hasIvs {doc.get('hasIvs')} != gamedata/{gd_doc['id']} {gd_ivs}")

    return errors, len(profile_files)


def main() -> int:
    default_root = Path(__file__).resolve().parents[2]
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=default_root)
    args = parser.parse_args()

    errors, count = verify_repository(args.root)
    if errors:
        for err in errors:
            print(f"PROFILE SCHEMA CHECK FAILED: {err}", file=sys.stderr)
        return 1
    print(f"PASS: verified {count} ROM profiles (schemaVersion={CURRENT_SCHEMA_VERSION}, invariants, catalog uniqueness, gamedata cross-check)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
