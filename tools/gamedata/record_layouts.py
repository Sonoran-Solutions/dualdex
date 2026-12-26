#!/usr/bin/env python3
"""Pokemon record layouts (gamedata/layouts/) and text encodings (gamedata/encodings/).

Library behind generate_gamedata.py (which emits the C tables) and profile_decoder.py (which reads
the same definitions to diagnose dumps). Both kinds of file are strict: unknown keys, bad types and
out-of-range values are refused.

Layout file::

    {
      "schemaVersion": 1, "id": "expansion", "base": "vanilla_gen3",      # base is optional
      "storageLayout": "PKMN_STORAGE_EXPANSION",                          # exactly one layout each
      "evidence": ["..."],
      "textEncoding": "gen3_latin",
      "plaintextWhenChecksumZero": false,
      "speciesCount": 2000,                      # valid species are 1..speciesCount-1
      "abilityRule": "field",                    # field | hiddenFlagOrPidParity | unknown
      "shiny": {"below": 8, "notFrom": 128},     # null = the rule is not established
      "fields": {"species": {"block": "growth", "offset": 0, "shift": 0, "bits": 11}, ...}
    }

Everything but schemaVersion/id/base/storageLayout/evidence is inherited; a `null` field is removed.
The container itself (100/80 bytes, XOR key PID ^ OTID, PID % 24 substructure order, party stats at
0x50) is fixed. A build that changes it needs its own native decoder, as R.O.W.E. has.
"""
import json
from pathlib import Path
import re

REPO_ROOT = Path(__file__).resolve().parents[2]
LAYOUT_DIR = REPO_ROOT / 'gamedata' / 'layouts'
ENCODING_DIR = REPO_ROOT / 'gamedata' / 'encodings'
LAYOUTS_OUTPUT = REPO_ROOT / 'native' / 'src' / 'pokemon_layouts_gen.h'
TEXT_OUTPUT = REPO_ROOT / 'native' / 'src' / 'pokemon_text_tables_gen.h'

BLOCKS = {'record': ('PKMN_BLOCK_RECORD', 80), 'growth': ('PKMN_BLOCK_GROWTH', 12),
          'attacks': ('PKMN_BLOCK_ATTACKS', 12), 'evs': ('PKMN_BLOCK_EVS', 12),
          'misc': ('PKMN_BLOCK_MISC', 12)}
STATS = ('hp', 'attack', 'defense', 'speed', 'spAttack', 'spDefense')
# JSON field -> (PokemonRecordLayout member, widest value the ParsedPokemon member can hold)
FIELDS = {
    'species': ('species', 16), 'heldItem': ('held_item', 16), 'experience': ('experience', 32),
    'ppBonuses': ('pp_bonuses', 8), 'friendship': ('friendship', 8),
    **{f'move{i + 1}': (f'moves[{i}]', 16) for i in range(4)},
    **{f'pp{i + 1}': (f'pp[{i}]', 8) for i in range(4)},
    **{f'{stat}Ev': (f'evs[{i}]', 8) for i, stat in enumerate(STATS)},
    **{f'{stat}Iv': (f'ivs[{i}]', 8) for i, stat in enumerate(STATS)},
    'isEgg': ('is_egg', 1), 'abilityNum': ('ability_num', 8),
    'gigantamaxFactor': ('gigantamax_factor', 1),
    'hiddenNatureModifier': ('hidden_nature_modifier', 8), 'shinyModifier': ('shiny_modifier', 1),
}
OPTIONAL_FIELDS = {'abilityNum', 'gigantamaxFactor', 'hiddenNatureModifier', 'shinyModifier'}
ABILITY_RULES = {'field': 'PKMN_ABILITY_FIELD',
                 'hiddenFlagOrPidParity': 'PKMN_ABILITY_HIDDEN_FLAG_OR_PID_PARITY',
                 'unknown': 'PKMN_ABILITY_UNKNOWN'}
INHERITED = ('textEncoding', 'plaintextWhenChecksumZero', 'speciesCount', 'abilityRule', 'shiny')
LAYOUT_KEYS = {'schemaVersion', 'id', 'base', 'storageLayout', 'evidence', 'fields', *INHERITED}
ENCODING_KEYS = {'schemaVersion', 'id', 'evidence', 'terminator', 'fallback', 'ranges', 'glyphs'}
# Storage layouts with a dedicated native decoder instead of a field table.
NATIVE_DECODER_LAYOUTS = {'PKMN_STORAGE_ROWE_76'}
MAX_GLYPH_BYTES = 4     # pokemon_decode_string_with() reserves this much per glyph


class GamedataError(ValueError):
    pass


def fail(where, message):
    raise GamedataError(f'{where}: {message}')


def reject_duplicate_keys(where):
    def hook(pairs):
        seen = {}
        for key, value in pairs:
            if key in seen:
                fail(where, f'duplicate key {key!r}')
            seen[key] = value
        return seen
    return hook


def load_json(path, where=None):
    where = where or path.name
    try:
        raw = json.loads(path.read_text(encoding='utf-8'), object_pairs_hook=reject_duplicate_keys(where))
    except json.JSONDecodeError as error:
        fail(where, f'invalid JSON: {error}')
    if not isinstance(raw, dict):
        fail(where, 'top level must be an object')
    return raw


def parse_int(where, value):
    if type(value) is int:
        number = value
    elif isinstance(value, str) and re.fullmatch(r'0x[0-9A-Fa-f]+', value):
        number = int(value, 16)
    else:
        fail(where, f'expected a JSON integer or "0x" hex string, got {value!r}')
    if number < 0:
        fail(where, 'must not be negative')
    return number


def int_in(where, value, low, high):
    number = parse_int(where, value)
    if not low <= number <= high:
        fail(where, f'{number} is outside {low}..{high}')
    return number


def check_keys(where, value, allowed, required=()):
    if not isinstance(value, dict):
        fail(where, 'must be an object')
    unknown = sorted(set(value) - set(allowed))
    if unknown:
        fail(where, 'unknown key(s): ' + ', '.join(unknown))
    missing = [key for key in required if key not in value]
    if missing:
        fail(where, 'missing required key(s): ' + ', '.join(missing))


def _load_dir(directory, keys):
    files = {}
    for path in sorted(Path(directory).glob('*.json')):
        where = f'{Path(directory).name}/{path.name}'
        raw = load_json(path, where)
        check_keys(where, raw, keys, ('schemaVersion', 'id', 'evidence'))
        if raw['schemaVersion'] != 1 or type(raw['schemaVersion']) is not int:
            fail(where, 'schemaVersion must be 1')
        if raw['id'] != path.stem or not re.fullmatch(r'[a-z][a-z0-9_]*', path.stem):
            fail(where, f'id must equal the file stem {path.stem!r} and match [a-z][a-z0-9_]*')
        evidence = raw['evidence']
        if not isinstance(evidence, list) or not evidence or any(not isinstance(e, str) or not e for e in evidence):
            fail(where, 'evidence must be a non-empty list of strings')
        files[path.stem] = raw
    if not files:
        raise GamedataError(f'no definitions found in {directory}')
    return files


# ---------------------------------------------------------------------------------------------
# Encodings
# ---------------------------------------------------------------------------------------------

def load_encodings(directory=ENCODING_DIR):
    """{id: 256-entry list of glyph strings, None at the terminator}."""
    encodings = {}
    for encoding_id, raw in _load_dir(directory, ENCODING_KEYS).items():
        where = f'encodings/{encoding_id}.json'
        check_keys(where, raw, ENCODING_KEYS, ('terminator', 'fallback', 'glyphs'))

        def glyph(field, text):
            if not isinstance(text, str) or not 1 <= len(text.encode()) <= MAX_GLYPH_BYTES or '\0' in text:
                fail(f'{where}: {field}', f'a glyph must be 1..{MAX_GLYPH_BYTES} UTF-8 bytes, got {text!r}')
            return text

        table = {}

        def put(field, code, text):
            if code in table:
                fail(f'{where}: {field}', f'byte 0x{code:02X} is defined twice')
            table[code] = text

        put('terminator', int_in(f'{where}: terminator', raw['terminator'], 0, 255), None)
        ranges = raw.get('ranges', [])
        if not isinstance(ranges, list):
            fail(f'{where}: ranges', 'must be a list')
        for index, entry in enumerate(ranges):
            field = f'ranges[{index}]'
            check_keys(f'{where}: {field}', entry, ('first', 'glyphs'), ('first', 'glyphs'))
            if not isinstance(entry['glyphs'], str) or not entry['glyphs']:
                fail(f'{where}: {field}.glyphs', 'must be a non-empty string')
            first = int_in(f'{where}: {field}.first', entry['first'], 0, 256 - len(entry['glyphs']))
            for step, char in enumerate(entry['glyphs']):
                put(field, first + step, glyph(field, char))
        check_keys(f'{where}: glyphs', raw['glyphs'], raw['glyphs'] if isinstance(raw['glyphs'], dict) else ())
        for key, text in raw['glyphs'].items():
            put(f'glyphs.{key}', int_in(f'{where}: glyphs.{key}', key, 0, 255), glyph(f'glyphs.{key}', text))
        fallback = glyph('fallback', raw['fallback'])
        encodings[encoding_id] = [table.get(code, fallback) for code in range(256)]
    return encodings


# ---------------------------------------------------------------------------------------------
# Layouts
# ---------------------------------------------------------------------------------------------

class FieldSpec:
    def __init__(self, block, offset, shift, bits):
        self.block, self.offset, self.shift, self.bits = block, offset, shift, bits

    def read(self, blocks):
        data = blocks[self.block][self.offset:self.offset + (self.shift + self.bits + 7) // 8]
        return (int.from_bytes(data, 'little') >> self.shift) & ((1 << self.bits) - 1)

    def write(self, blocks, value):
        """OR `value` into mutable, zero-initialised blocks."""
        if not 0 <= value < 1 << self.bits:
            raise ValueError(f'{value} does not fit {self.bits} bits')
        for index, byte in enumerate((value << self.shift).to_bytes((self.shift + self.bits + 7) // 8, 'little')):
            blocks[self.block][self.offset + index] |= byte

    def __str__(self):
        return f'{self.block}+0x{self.offset:02X} bits {self.shift}..{self.shift + self.bits - 1}'


class RecordLayout:
    def __init__(self, layout_id, storage_layout, chain, evidence, settings, fields, glyphs):
        self.id, self.storage_layout, self.chain, self.evidence = layout_id, storage_layout, chain, evidence
        self.encoding_id = settings['textEncoding']
        self.glyphs = glyphs
        self.plaintext_when_checksum_zero = settings['plaintextWhenChecksumZero']
        self.species_count = settings['speciesCount']
        self.ability_rule = settings['abilityRule']
        self.shiny = settings['shiny']      # (below, not_from) or None
        self.fields = fields                # {JSON name: FieldSpec}


def _parse_field(where, raw, max_bits):
    check_keys(where, raw, ('block', 'offset', 'shift', 'bits', 'note'), ('block', 'offset', 'bits'))
    if raw['block'] not in BLOCKS:
        fail(where, f'block must be one of {", ".join(BLOCKS)}')
    size = BLOCKS[raw['block']][1]
    offset = int_in(f'{where}.offset', raw['offset'], 0, size - 1)
    bits = int_in(f'{where}.bits', raw['bits'], 1, max_bits)
    shift = int_in(f'{where}.shift', raw.get('shift', 0), 0, 31)
    if shift + bits > 32:
        fail(where, 'shift + bits must not exceed 32')
    if offset + (shift + bits + 7) // 8 > size:
        fail(where, f'runs past the end of the {size}-byte {raw["block"]} block')
    if 'note' in raw and not isinstance(raw['note'], str):
        fail(f'{where}.note', 'must be a string')
    return FieldSpec(raw['block'], offset, shift, bits)


def load_layouts(directory=LAYOUT_DIR, encodings=None):
    """{storageLayout enum member: RecordLayout}."""
    encodings = load_encodings() if encodings is None else encodings
    files = _load_dir(directory, LAYOUT_KEYS)
    layouts = {}
    for layout_id, raw in files.items():
        where = f'layouts/{layout_id}.json'
        check_keys(where, raw, LAYOUT_KEYS, ('storageLayout', 'fields'))
        chain = [layout_id]
        while files[chain[-1]].get('base') is not None:
            base = files[chain[-1]]['base']
            if base not in files:
                fail(where, f'base {base!r} does not exist')
            if base in chain:
                fail(where, 'circular base chain: ' + ' -> '.join(chain + [base]))
            chain.append(base)
        settings, fields = {}, {}
        for link in reversed(chain):
            source = files[link]
            settings.update({key: source[key] for key in INHERITED if key in source})
            check_keys(f'layouts/{link}.json: fields', source['fields'], FIELDS)
            for name, value in source['fields'].items():
                if value is None:
                    fields.pop(name, None)
                else:
                    fields[name] = _parse_field(f'layouts/{link}.json: fields.{name}', value, FIELDS[name][1])
        missing = [key for key in INHERITED if key not in settings]
        missing += [f'fields.{name}' for name in FIELDS if name not in fields and name not in OPTIONAL_FIELDS]
        if missing:
            fail(where, 'missing (declare or inherit): ' + ', '.join(missing))
        if settings['textEncoding'] not in encodings:
            fail(where, f'unknown textEncoding {settings["textEncoding"]!r}')
        if type(settings['plaintextWhenChecksumZero']) is not bool:
            fail(where, 'plaintextWhenChecksumZero must be true or false')
        settings['speciesCount'] = int_in(f'{where}: speciesCount', settings['speciesCount'], 2, 0xFFFF)
        rule = settings['abilityRule']
        if rule not in ABILITY_RULES:
            fail(where, f'abilityRule must be one of {", ".join(ABILITY_RULES)}')
        if (rule == 'unknown') == ('abilityNum' in fields):
            fail(where, 'fields.abilityNum must be declared exactly when abilityRule is not "unknown"')
        if settings['shiny'] is not None:
            check_keys(f'{where}: shiny', settings['shiny'], ('below', 'notFrom'), ('below', 'notFrom'))
            below = int_in(f'{where}: shiny.below', settings['shiny']['below'], 1, 0xFFFF)
            settings['shiny'] = (below, int_in(f'{where}: shiny.notFrom', settings['shiny']['notFrom'], below, 0xFFFF))
        storage = raw['storageLayout']
        if storage in layouts:
            fail(where, f'{storage} is already defined by {layouts[storage].id}.json')
        layouts[storage] = RecordLayout(layout_id, storage, chain, raw['evidence'], settings, fields,
                                        encodings[settings['textEncoding']])
    return layouts


def check_storage_enum(layouts, members):
    """Every PokemonStorageLayout member needs a layout file or a dedicated native decoder."""
    unknown = sorted(set(layouts) - set(members))
    if unknown:
        raise GamedataError('storageLayout is not a PokemonStorageLayout member: ' + ', '.join(unknown))
    both = sorted(set(layouts) & NATIVE_DECODER_LAYOUTS)
    if both:
        raise GamedataError('storageLayout has a dedicated native decoder: ' + ', '.join(both))
    missing = [m for m in members if m not in layouts and m not in NATIVE_DECODER_LAYOUTS]
    if missing:
        raise GamedataError('PokemonStorageLayout member(s) without gamedata/layouts/*.json: ' + ', '.join(missing))


# ---------------------------------------------------------------------------------------------
# C emission
# ---------------------------------------------------------------------------------------------

def _banner(source, guard):
    return ['/*', ' * GENERATED FILE - do not edit by hand.', ' *',
            f' * Source of truth: {source} (schemaVersion 1)',
            ' * Regenerate:      python3 tools/gamedata/generate_gamedata.py --write',
            ' * Drift check:     python3 tools/gamedata/generate_gamedata.py --check', ' */',
            f'#ifndef {guard}', f'#define {guard}', '']


def _c_glyph(text):
    raw = text.encode()
    if all(0x20 <= byte < 0x7F and byte not in b'"\\' for byte in raw):
        return f'"{text}"'
    return '"' + ''.join(f'\\x{byte:02X}' for byte in raw) + '"'


def render_text(encodings):
    out = _banner('the gamedata/encodings/ JSON files', 'DUALDEX_POKEMON_TEXT_TABLES_GEN_H') + ['#include "pokemon_text.h"']
    for encoding_id, glyphs in sorted(encodings.items()):
        out += ['', f'/* gamedata/encodings/{encoding_id}.json; NULL is the terminator. */',
                f'const PokemonTextEncoding POKEMON_TEXT_{encoding_id.upper()} = {{{{']
        for row in range(0, 256, 8):
            cells = ', '.join('NULL' if g is None else _c_glyph(g) for g in glyphs[row:row + 8])
            out.append(f'    /* 0x{row:02X} */ {cells},')
        out.append('}};')
    return '\n'.join(out + ['', '#endif /* DUALDEX_POKEMON_TEXT_TABLES_GEN_H */', ''])


def render_layouts(layouts, members):
    out = _banner('the gamedata/layouts/ JSON files', 'DUALDEX_POKEMON_LAYOUTS_GEN_H') + ['#include "pokemon_structs.h"', '']
    out += [f'extern const PokemonTextEncoding POKEMON_TEXT_{name.upper()};'
            for name in sorted({layout.encoding_id for layout in layouts.values()})]
    ordered = [layouts[member] for member in members if member in layouts]
    for layout in ordered:
        below, not_from = layout.shiny or (0, 0)
        out += ['', f'/* gamedata/layouts/{" <- ".join(name + ".json" for name in layout.chain)} */',
                f'static const PokemonRecordLayout RECORD_LAYOUT_{layout.id.upper()} = {{',
                f'    .text = &POKEMON_TEXT_{layout.encoding_id.upper()},',
                f'    .plaintext_when_checksum_zero = {"true" if layout.plaintext_when_checksum_zero else "false"},',
                f'    .species_count = {layout.species_count},',
                f'    .ability_rule = {ABILITY_RULES[layout.ability_rule]},',
                f'    .shiny_below = {below},', f'    .not_shiny_from = {not_from},']
        for name, (member, _) in FIELDS.items():
            spec = layout.fields.get(name)
            if spec:
                out.append(f'    .{member} = {{{BLOCKS[spec.block][0]}, 0x{spec.offset:02X}, {spec.shift}, {spec.bits}}},')
        out.append('};')
    out += ['', '/* Indexed by PokemonStorageLayout; NULL = no field table (dedicated decoder). */',
            'static const PokemonRecordLayout* const POKEMON_RECORD_LAYOUTS[] = {']
    out += [f'    [{layout.storage_layout}] = &RECORD_LAYOUT_{layout.id.upper()},' for layout in ordered]
    # The table must reach the last enum member so an unlisted one indexes a NULL entry.
    if members[-1] not in layouts:
        out.append(f'    [{members[-1]}] = NULL,')
    return '\n'.join(out + ['};', '', '#endif /* DUALDEX_POKEMON_LAYOUTS_GEN_H */', ''])
