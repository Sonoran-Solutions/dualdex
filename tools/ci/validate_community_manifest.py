#!/usr/bin/env python3
"""Validate DualDex Community Integration Manifests (schema v1).

Usage: validate_community_manifest.py [--profiles-dir DIR] MANIFEST.json [...]

Mirrors every rule and error code of
app/src/main/java/com/dualdex/community/CommunityManifestValidator.kt. Both are tested against
app/src/test/resources/community/manifest_vectors.json; change them together.
See docs/COMMUNITY_MANIFESTS.md. Standard library only.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import re
import sys
import unicodedata
from pathlib import Path
from typing import NamedTuple

SCHEMA_VERSION = 1
MAX_BYTES = 256 * 1024
MAX_DEPTH = 16
MAX_SHA256 = 16
MAX_KEYWORDS = 8
MAX_LEVEL_CAPS = 64
MAX_GUIDE_LINKS = 16
MAX_NUMBER_CHARS = 32
MAX_URL = 512

MANIFEST_ID = re.compile(r"[a-z0-9][a-z0-9_-]{1,47}")
SHA256 = re.compile(r"[0-9a-f]{64}")
ROM_CODE = re.compile(r"[A-Z0-9]{4}")
VERSION = re.compile(r"[A-Za-z0-9][A-Za-z0-9._+-]{0,31}")
KEYWORD = re.compile(r"[A-Za-z0-9][A-Za-z0-9 &'._-]{2,31}")
GAME_CODE_LIKE = re.compile(r"[AB][A-Z0-9]{2}[A-Z]")
HTTPS_URL = re.compile(
    r"https://(?:[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?\.)+[A-Za-z][A-Za-z0-9-]{1,62}"
    r"(?:/[A-Za-z0-9._~!$&'()*+,;=:@%/?#-]*)?"
)

ROOT_KEYS = {
    "schemaVersion", "manifestId", "displayName", "author", "version", "description",
    "sourceUrl", "console", "detection", "capabilities",
}
DETECTION_KEYS = {"sha256", "romCode", "headerKeywords"}
CAPABILITY_KEYS = {"calcFamily", "evPolicy", "levelCaps", "notes", "guideLinks"}
LEVEL_CAP_KEYS = {"milestone", "level"}
GUIDE_LINK_KEYS = {"label", "url"}
CONSOLES = ("gba", "gb", "gbc", "nds")
CALC_FAMILIES = ("vanilla_gen3", "cfru", "expansion", "gen12", "gen45", "none")
EV_POLICIES = ("standard", "disabled")

FORBIDDEN_KEY_PARTS = ("verified", "offset", "memory", "trust", "address")
FORBIDDEN_KEYS = {
    "gameid", "gamedatapackid", "profileid", "status", "script", "scripts", "javascript", "js",
    "wasm", "native", "nativecode", "nativelib", "library", "dex", "bytecode", "executable",
    "exec", "eval", "payload", "code", "binary", "plugin",
}
VANILLA_ROM_CODE_PREFIXES = {"BPE", "BPR", "BPG", "AXV", "AXP"}
UNSUPPORTED_PROFILE_ID = "unsupported_rom"

DEFAULT_PROFILES_DIR = Path(__file__).resolve().parents[2] / "app/src/main/assets/profiles"


class ManifestError(NamedTuple):
    field: str
    code: str
    message: str


class RejectedJson(Exception):
    def __init__(self, code: str, message: str):
        super().__init__(message)
        self.code = code


class BuiltIn(NamedTuple):
    id: str
    name: str
    keywords: tuple[str, ...]
    sha256: tuple[str, ...]


def squash(text: str) -> str:
    folded = unicodedata.normalize("NFKD", text.replace("&", "and"))
    return "".join(c for c in folded if c.isascii() and c.isalnum()).lower()


GENERIC_NAMES = [
    squash(f"Pokemon {name} Version")
    for name in (
        "Red", "Blue", "Green", "Yellow", "Gold", "Silver", "Crystal", "Ruby", "Sapphire", "Emerald",
        "FireRed", "LeafGreen", "Diamond", "Pearl", "Platinum", "HeartGold", "SoulSilver", "Black",
        "White", "Black 2", "White 2",
    )
] + ["pokemongame", "pokemonromhack", "gameboyadvance", "gameboycolor", "nintendods", "usaeuropejapan", "english"]


def load_builtins(profiles_dir: Path) -> list[BuiltIn]:
    """The bundled profile catalog. Raises when missing: collisions could not be ruled out."""
    builtins = []
    for path in sorted(profiles_dir.glob("*.json")):
        doc = json.loads(path.read_text(encoding="utf-8"))
        builtins.append(BuiltIn(
            doc["id"], doc["name"], tuple(doc.get("headerTitles") or ()),
            tuple(h.lower() for h in doc.get("sha256Hashes") or ()),
        ))
    if not builtins:
        raise FileNotFoundError(f"No built-in profiles found in {profiles_dir}")
    return builtins


def nesting_depth(text: str) -> int:
    depth = deepest = 0
    in_string = escaped = False
    for c in text:
        if escaped:
            escaped = False
        elif in_string and c == "\\":
            escaped = True
        elif c == '"':
            in_string = not in_string
        elif in_string:
            pass
        elif c in "{[":
            depth += 1
            deepest = max(deepest, depth)
        elif c in "}]":
            depth -= 1
    return deepest


def _unique_object(pairs: list[tuple[str, object]]) -> dict[str, object]:
    out: dict[str, object] = {}
    for key, value in pairs:
        if key in out:
            raise RejectedJson("DUPLICATE_KEY", "An object repeats the same key")
        out[key] = value
    return out


def _bounded_number(convert):
    def parse(literal: str):
        if len(literal) > MAX_NUMBER_CHARS:
            raise RejectedJson("MALFORMED_JSON", "Not valid JSON: number too long")
        return convert(literal)
    return parse


def _reject_constant(name: str):
    raise RejectedJson("MALFORMED_JSON", f"Not valid JSON: {name}")


def parse_json(raw: bytes) -> object:
    if len(raw) > MAX_BYTES:
        raise RejectedJson("OVERSIZED", f"The file is larger than {MAX_BYTES // 1024} KiB")
    if any(b < 0x20 and b not in b"\t\n\r" for b in raw):
        raise RejectedJson("CONTROL_CHARACTER", "The file contains NUL or control bytes")
    try:
        text = raw.decode("utf-8")
    except UnicodeDecodeError as exc:
        raise RejectedJson("INVALID_ENCODING", "The file is not valid UTF-8 text") from exc
    if nesting_depth(text) > MAX_DEPTH:
        raise RejectedJson("EXCESSIVE_NESTING", f"JSON nesting exceeds {MAX_DEPTH} levels")
    try:
        return json.loads(
            text, object_pairs_hook=_unique_object, parse_constant=_reject_constant,
            parse_int=_bounded_number(int), parse_float=_bounded_number(float),
        )
    except ValueError as exc:
        raise RejectedJson("MALFORMED_JSON", f"Not valid JSON: {exc}") from exc


def _plain_key(key: str) -> str:
    return "".join(c for c in key if c.isascii() and c.isalnum()).lower()


def _is_forbidden(key: str) -> bool:
    plain = _plain_key(key)
    return plain in FORBIDDEN_KEYS or any(part in plain for part in FORBIDDEN_KEY_PARTS)


def _label(key: str) -> str:
    return key if re.fullmatch(r"[A-Za-z0-9_]{1,40}", key) else "<key>"


def _is_forbidden_char(c: str) -> bool:
    category = unicodedata.category(c)
    return category in ("Cc", "Cf", "Cs", "Zl", "Zp") or (category == "Zs" and c != " ")


class Checker:
    def __init__(self, builtins: list[BuiltIn]):
        self.builtins = builtins
        self.errors: list[ManifestError] = []

    def fail(self, field: str, code: str, message: str) -> None:
        error = ManifestError(field, code, message)
        if error not in self.errors:
            self.errors.append(error)

    # ---- Structure ---------------------------------------------------------------------------

    def forbid_escalation(self, node: object, path: str) -> None:
        if isinstance(node, dict):
            for key, value in node.items():
                at = path + _label(key)
                if _is_forbidden(key):
                    self.fail(at, "FORBIDDEN_FIELD",
                              "Community manifests cannot declare memory layouts, verification or code")
                self.forbid_escalation(value, at + ".")
        elif isinstance(node, list):
            for item in node:
                self.forbid_escalation(item, path)

    def known_keys(self, node: dict, path: str, allowed: set[str]) -> None:
        for key in node:
            if key not in allowed and not _is_forbidden(key):
                self.fail(path + _label(key), "UNKNOWN_FIELD", "Unknown field")

    def typed(self, node: dict, path: str, key: str, kind: type, noun: str):
        if key not in node:
            self.fail(path + key, "MISSING_REQUIRED_FIELD", f"{key} is required")
            return None
        if not isinstance(node[key], kind):
            self.fail(path + key, "INVALID_FIELD_TYPE", f"{key} must be {noun}")
            return None
        return node[key]

    def string(self, node: dict, path: str, key: str) -> str | None:
        return self.typed(node, path, key, str, "a string")

    def text(self, node: dict, path: str, key: str, limit: int) -> str | None:
        value = self.string(node, path, key)
        if value is None:
            return None
        if len(value) > limit:
            self.fail(path + key, "STRING_TOO_LONG", f"{key} is limited to {limit} characters")
        elif any(_is_forbidden_char(c) for c in value):
            self.fail(path + key, "CONTROL_CHARACTER", f"{key} contains control or invisible characters")
        elif not value or value[0] == " " or value[-1] == " ":
            self.fail(path + key, "BLANK_OR_PADDED", f"{key} must not be blank or start or end with a space")
        else:
            return value
        return None

    def pattern(self, node: dict, path: str, key: str, regex: re.Pattern, code: str, message: str) -> str | None:
        value = self.string(node, path, key)
        if value is not None and not regex.fullmatch(value):
            self.fail(path + key, code, message)
            return None
        return value

    def url(self, node: dict, path: str, key: str) -> None:
        value = self.string(node, path, key)
        if value is not None and (len(value) > MAX_URL or not HTTPS_URL.fullmatch(value)):
            self.fail(path + key, "INVALID_URL", f"{key} must be a plain https:// web address")

    def choice(self, node: dict, path: str, key: str, options: tuple[str, ...]) -> str | None:
        value = self.string(node, path, key)
        if value is not None and value not in options:
            self.fail(path + key, "INVALID_CHOICE", f"{key} must be one of {', '.join(options)}")
            return None
        return value

    def items(self, node: dict, path: str, key: str, limit: int) -> list:
        if key not in node:
            return []
        value = node[key]
        if not isinstance(value, list):
            self.fail(path + key, "INVALID_FIELD_TYPE", f"{key} must be an array")
        elif not value:
            self.fail(path + key, "EMPTY_LIST", f"{key} must be omitted or non-empty")
        elif len(value) > limit:
            self.fail(path + key, "TOO_MANY_ITEMS", f"{key} is limited to {limit} entries")
        else:
            return value
        return []

    def strings(self, node: dict, path: str, key: str, limit: int, check) -> bool:
        """Checks each entry; True when the list holds any."""
        seen: set[str] = set()
        values = self.items(node, path, key, limit)
        for i, item in enumerate(values):
            at = f"{path}{key}[{i}]"
            if not isinstance(item, str):
                self.fail(at, "INVALID_FIELD_TYPE", f"{key} entries must be strings")
            elif item in seen:
                self.fail(at, "DUPLICATE_ITEM", f"{key} repeats an entry")
            else:
                seen.add(item)
                check(at, item)
        return bool(values)

    # ---- Manifest ----------------------------------------------------------------------------

    def manifest(self, root: dict) -> None:
        self.forbid_escalation(root, "")
        self.known_keys(root, "", ROOT_KEYS)

        version = root.get("schemaVersion")
        if version is None:
            self.fail("schemaVersion", "MISSING_REQUIRED_FIELD", "schemaVersion is required")
        elif not isinstance(version, int) or isinstance(version, bool):
            self.fail("schemaVersion", "INVALID_FIELD_TYPE", "schemaVersion must be an integer")
        elif version != SCHEMA_VERSION:
            self.fail("schemaVersion", "UNSUPPORTED_SCHEMA_VERSION", "Only schemaVersion 1 is supported")

        self.manifest_id(root)
        name = self.text(root, "", "displayName", 64)
        if name is not None and (not squash(name) or any(squash(b.name) == squash(name) for b in self.builtins)):
            self.fail("displayName", "BUILTIN_NAME_COLLISION",
                      "displayName must be distinct from every built-in profile name")
        self.text(root, "", "author", 64)
        self.pattern(root, "", "version", VERSION, "INVALID_VERSION",
                     "version may use letters, digits and . _ + - (max 32)")
        self.text(root, "", "description", 500)
        if "sourceUrl" in root:
            self.url(root, "", "sourceUrl")
        console = self.choice(root, "", "console", CONSOLES)

        detection = self.typed(root, "", "detection", dict, "an object")
        capabilities = self.typed(root, "", "capabilities", dict, "an object")
        if detection is not None:
            self.detection(detection, console)
        if capabilities is not None:
            self.capabilities(capabilities)

    def manifest_id(self, root: dict) -> None:
        value = self.pattern(
            root, "", "manifestId", MANIFEST_ID, "INVALID_MANIFEST_ID",
            "manifestId must be 2-48 characters of a-z, 0-9, _ or -, starting with a letter or digit")
        if value is None:
            return
        normalized = value.replace("-", "_")
        if (normalized.startswith("vanilla") or normalized == UNSUPPORTED_PROFILE_ID
                or any(b.id == normalized for b in self.builtins)):
            self.fail("manifestId", "BUILTIN_ID_COLLISION", "manifestId is reserved for a built-in profile")

    def detection(self, node: dict, console: str | None) -> None:
        path = "detection."
        self.known_keys(node, path, DETECTION_KEYS)
        before = len(self.errors)
        has_sha = self.strings(node, path, "sha256", MAX_SHA256, self.sha256)
        rom_code = None
        if "romCode" in node:
            rom_code = self.pattern(node, path, "romCode", ROM_CODE, "INVALID_ROM_CODE",
                                    "romCode must be 4 characters of A-Z or 0-9")
            if rom_code is not None and console not in (None, "gba"):
                self.fail("detection.romCode", "ROM_CODE_UNSUPPORTED_CONSOLE",
                          "romCode is only defined for gba manifests")
        has_keywords = self.strings(node, path, "headerKeywords", MAX_KEYWORDS, self.keyword)
        if len(self.errors) == before and not has_sha and not has_keywords:
            if rom_code is None:
                self.fail("detection", "NO_DETECTION_RULE",
                          "detection needs a sha256, a headerKeyword or a distinct romCode")
            elif rom_code[:3] in VANILLA_ROM_CODE_PREFIXES:
                self.fail("detection.romCode", "VANILLA_HEADER_HIJACK",
                          "A retail game code needs an exact sha256 or a distinct headerKeyword")

    def sha256(self, field: str, value: str) -> None:
        if not SHA256.fullmatch(value):
            self.fail(field, "INVALID_SHA256", "sha256 must be 64 lowercase hex characters")
        elif any(value in b.sha256 for b in self.builtins):
            self.fail(field, "BUILTIN_SHA256_COLLISION", "This ROM hash belongs to a built-in profile")

    def keyword(self, field: str, value: str) -> None:
        plain = squash(value)
        if not KEYWORD.fullmatch(value) or len(plain) < 4:
            self.fail(field, "INVALID_KEYWORD", "headerKeywords need 4-32 plain characters")
        elif GAME_CODE_LIKE.fullmatch(value.strip().upper()):
            self.fail(field, "VANILLA_HEADER_HIJACK", "A game code is not a distinct hack keyword")
        elif any(plain in name for name in GENERIC_NAMES):
            self.fail(field, "GENERIC_KEYWORD", "This keyword would match official games")
        elif any(plain == squash(b.name) or any(plain == squash(k) for k in b.keywords) for b in self.builtins):
            self.fail(field, "BUILTIN_KEYWORD_COLLISION", "This keyword belongs to a built-in profile")

    def capabilities(self, node: dict) -> None:
        path = "capabilities."
        self.known_keys(node, path, CAPABILITY_KEYS)
        self.choice(node, path, "calcFamily", CALC_FAMILIES)
        if "evPolicy" in node:
            self.choice(node, path, "evPolicy", EV_POLICIES)
        self.level_caps(node)
        if "notes" in node:
            self.text(node, path, "notes", 2000)
        for i, item in enumerate(self.items(node, path, "guideLinks", MAX_GUIDE_LINKS)):
            at = f"{path}guideLinks[{i}]"
            if not isinstance(item, dict):
                self.fail(at, "INVALID_FIELD_TYPE", "Each guide link must be an object")
                continue
            self.known_keys(item, at + ".", GUIDE_LINK_KEYS)
            self.text(item, at + ".", "label", 64)
            self.url(item, at + ".", "url")

    def level_caps(self, node: dict) -> None:
        milestones: set[str] = set()
        previous = 0
        for i, item in enumerate(self.items(node, "capabilities.", "levelCaps", MAX_LEVEL_CAPS)):
            at = f"capabilities.levelCaps[{i}]"
            if not isinstance(item, dict):
                self.fail(at, "INVALID_FIELD_TYPE", "Each level cap must be an object")
                continue
            self.known_keys(item, at + ".", LEVEL_CAP_KEYS)
            milestone = self.text(item, at + ".", "milestone", 64)
            if milestone is not None:
                if milestone in milestones:
                    self.fail(at + ".milestone", "DUPLICATE_ITEM", "Level caps repeat a milestone")
                milestones.add(milestone)
            if "level" not in item:
                self.fail(at + ".level", "MISSING_REQUIRED_FIELD", "level is required")
                continue
            level = item["level"]
            if not isinstance(level, int) or isinstance(level, bool) or not 1 <= level <= 100:
                self.fail(at + ".level", "INVALID_LEVEL", "level must be an integer from 1 to 100")
                continue
            if level <= previous:
                self.fail(at + ".level", "LEVEL_CAPS_NOT_ASCENDING", "Level caps must strictly increase")
            previous = level


def validate(raw: bytes, builtins: list[BuiltIn]) -> tuple[object, list[ManifestError]]:
    """Returns the parsed document and its errors; no errors means the app would accept it."""
    try:
        root = parse_json(raw)
    except RejectedJson as exc:
        return None, [ManifestError("<file>", exc.code, str(exc))]
    if not isinstance(root, dict):
        return root, [ManifestError("<file>", "INVALID_ROOT_TYPE", "The manifest must be a JSON object")]
    if not builtins:
        return root, [ManifestError("<file>", "BUILTIN_CATALOG_UNAVAILABLE",
                                    "Built-in profiles are unavailable, so collisions cannot be checked")]
    checker = Checker(builtins)
    checker.manifest(root)
    return root, checker.errors


def canonical_digest(document: object) -> str:
    """The digest DualDex records and shows for an accepted manifest."""
    text = json.dumps(document, sort_keys=True, separators=(",", ":"), ensure_ascii=False)
    return hashlib.sha256(text.encode("utf-8")).hexdigest()


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Validate DualDex community manifests (schema v1).")
    parser.add_argument("manifests", nargs="+", type=Path)
    parser.add_argument("--profiles-dir", type=Path, default=DEFAULT_PROFILES_DIR,
                        help="built-in profile directory used for collision checks")
    args = parser.parse_args(argv)
    try:
        builtins = load_builtins(args.profiles_dir)
    except (OSError, ValueError, KeyError, TypeError) as exc:
        print(f"error: cannot load built-in profiles: {exc}", file=sys.stderr)
        return 2

    failed = False
    for path in args.manifests:
        try:
            with path.open("rb") as stream:
                raw = stream.read(MAX_BYTES + 1)
        except OSError as exc:
            print(f"FAIL {path}: {exc.strerror}")
            failed = True
            continue
        document, errors = validate(raw, builtins)
        if errors:
            failed = True
            print(f"FAIL {path}")
            for error in errors:
                print(f"  [{error.code}] {error.field}: {error.message}")
        else:
            print(f"OK   {path} (sha256 {canonical_digest(document)})")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
