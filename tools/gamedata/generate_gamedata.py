#!/usr/bin/env python3
"""Generate the native ROM-profile tables from the declarative gamedata/ definitions.

`gamedata/gen3/*.json` is the single source of truth for every `GameMemoryConfig` the native
reader compiles. This tool resolves `base` inheritance, validates every value strictly and emits
one `static const GameMemoryConfig CONFIG_<NAME>` initializer per config, plus the ROM title rules
and the GbaGameId lookup table (native/src/gamedata_configs_gen.h). It also emits the Pokemon
record layouts and text tables from gamedata/layouts/ and gamedata/encodings/ (record_layouts.py).

    python3 tools/gamedata/generate_gamedata.py --check   # exit 1 if a generated header is stale
    python3 tools/gamedata/generate_gamedata.py --write   # regenerate the headers
    python3 tools/gamedata/generate_gamedata.py --resolve unbound   # print one resolved config

Exit status: 0 success, 1 stale/missing header (--check), 2 invalid configs or usage.

Config file shape (schemaVersion 2)::

    {
      "schemaVersion": 2,
      "id": "unbound",                     # must equal the file stem
      "base": "firered_rev0",              # optional; inherit `fields` from another config
      "cSymbol": "CONFIG_UNBOUND",
      "gameId": "GAME_UNBOUND",            # GbaGameId member; exactly one config per member
      "gameName": "Pokemon Unbound",
      "evidence": ["..."],                 # required, non-empty: where the values come from
      "notes": ["..."],                    # optional free-form lines
      "waivers": {"<check-id>": "reason"}, # optional; see CONSISTENCY_CHECKS
      "signature": {                       # which ROM this is
        "sha256": ["<64 hex digits>"],     #   exact builds; must equal the app profile's list
        "headerTitle": {"contains": ["UNBOUND"]}   # optional; or {"prefix": [...]}
      },
      "pointers": {                        # pointer chains, see POINTER_CHAINS
        "saveBlock1": {"at": {"gba": "0x03005008"}, "base": {"gba": "0x0202552C"},
                       "window": 4, "size": "0x3D68"}
      },
      "saveData": {...},                   # optional; trainer card, bag, Pokedex (parse_save_data)
      "quirks": { "<QUIRK_FIELDS member>": <value>, ... },    # optional
      "fields": { "<GameMemoryConfig member>": <value>, ... }
    }

`cSymbol`, `gameId`, `gameName`, `evidence`, `notes`, `waivers`, `signature`, `saveData` and
`quirks` are never inherited. A pointer chain reads a 32-bit address `at` a fixed location and
accepts it only inside [base, base + window) with `size` bytes left; `pointers` and `quirks` are
other spellings of GameMemoryConfig members, so each member has exactly one place to be declared.
A `null` chain or slot removes what the base declared (`"pokemonStorage": null` also drops the
pc_box_* members). A waiver
names one cross-field consistency check that this config is allowed to fail, with the reason; it
is emitted into the header, and a waiver for a check that passes is itself an error. `fields` are merged
over the base's resolved fields; `null` removes an inherited field (the C member is then left zero,
which the reader treats as "not declared").

Field values carry their unit explicitly:

* EWRAM-relative offsets (`*_offset` members the header documents as EWRAM-relative) and absolute
  GBA addresses (`*_gba_address`, `*_func_ptr`) MUST be tagged objects - a bare number is refused
  because it does not say which address space it is in:
      {"ewram": "0x24284"}     EWRAM-relative offset (0x0..0x3FFFF)
      {"iwram": "0x41D8"}      IWRAM-relative offset (0x0..0x7FFF), absolute fields only
      {"gba": "0x02024284"}    absolute GBA address; converted to an EWRAM offset where needed
      {"symbol": "HNS_..."}    a macro from a pinned generated ABI header (emitted verbatim)
* Struct-relative offsets, sizes, counts, bits, widths, masks and opaque values accept a JSON
  integer, a "0x" hex string, {"value": ...} or {"symbol": ...}.
* Enums accept a member name; booleans accept true/false.
* Any tagged object may also carry "note": "...", emitted as a comment above the member.
"""
import argparse
import ast
import json
from pathlib import Path
import re
import sys

import record_layouts
from record_layouts import GamedataError, check_keys, fail, int_in, load_json, parse_int

REPO_ROOT = Path(__file__).resolve().parents[2]
CONFIG_DIR = REPO_ROOT / 'gamedata' / 'gen3'
OUTPUT = REPO_ROOT / 'native' / 'src' / 'gamedata_configs_gen.h'
READER_H = REPO_ROOT / 'native' / 'include' / 'pokemon_reader.h'
STRUCTS_H = REPO_ROOT / 'native' / 'include' / 'pokemon_structs.h'
# Only these pinned generated ABI headers may be referenced through {"symbol": ...}.
SYMBOL_HEADERS = (
    'hns_battle_pokemon_layout_gen.h',
    'hns_live_battle_layout_gen.h',
    'hns_field_status_gen.h',
)
SCHEMA_VERSION = 2

EWRAM_BASE, EWRAM_SIZE = 0x02000000, 0x00040000
IWRAM_BASE, IWRAM_SIZE = 0x03000000, 0x00008000
ROM_BASE, ROM_SIZE = 0x08000000, 0x02000000
REGIONS = {
    'ewram': (EWRAM_BASE, EWRAM_SIZE),
    'iwram': (IWRAM_BASE, IWRAM_SIZE),
    'rom': (ROM_BASE, ROM_SIZE),
}
PARTY_BYTES = 6 * 100           # PARTY_SIZE x sizeof(struct Pokemon), legacy 100-byte layouts
ROWE_76_PARTY_BYTES = 6 * 76    # PARTY_SIZE x ROWE_RAW_SLOT_BYTES, packed 76-byte player layout
BOX_MON_BYTES = 80
CFRU_COMPRESSED_BOX_MON_BYTES = 58
ROWE_76_BOX_MON_BYTES = 52
MAX_BOX_SLOTS = 30
GEN3_SPECIES_COUNT = 412        # includes index 0 and excludes the egg sentinel
GEN3_SPECIES_INFO_BYTES = 28
NUM_BATTLE_STATS = 8            # statStages[] length
MAX_BITS = 0x10000              # sanity bound for bit positions inside a compiled struct

TOP_LEVEL_KEYS = {'schemaVersion', 'id', 'base', 'cSymbol', 'gameId', 'gameName',
                  'evidence', 'notes', 'waivers', 'signature', 'pointers', 'saveData', 'quirks', 'fields'}
REQUIRED_TOP_LEVEL = ('schemaVersion', 'id', 'cSymbol', 'gameId', 'gameName', 'evidence', 'signature',
                      'fields')
# Members every resolved config must declare (directly or through `base`).
# For non-ROWE76 configs, player/enemy party & count may be declared as either EWRAM offsets
# (`*_offset`) or absolute GBA addresses (`*_gba_address`), checked in resolve().
REQUIRED_FIELDS = ('player_party_policy', 'has_evs', 'has_ivs')
# Packed 76-byte layout (PKMN_STORAGE_ROWE_76): player/enemy party (6 x 76B), verified SaveBlock1
# location, verified 96-byte BattlePokemon/lifecycle/UI, and verified 52-byte PC Box are permitted;
# gEnemyPartyCount (0 during wild battles) and H&S SaveBlock3 stay undeclared (fail-closed).
ROWE_76_REQUIRED_FIELDS = ('player_party_offset', 'player_party_count_offset', 'storage_layout',
                           'player_party_policy', 'has_evs', 'has_ivs')
ROWE_76_FORBIDDEN_FIELDS = (
    'enemy_party_count_offset',
    'save_block3_ptr_gba_address',
)
VALUE_TAGS = {'ewram', 'iwram', 'gba', 'symbol', 'value'}

EWRAM_OFFSET_FIELDS = {
    'player_party_offset', 'player_party_count_offset', 'enemy_party_offset',
    'enemy_party_count_offset', 'battle_mons_offset', 'battler_party_indexes_offset',
    'battlers_count_offset', 'battle_type_flags_offset', 'battle_outcome_offset',
    'battler_positions_offset', 'absent_battler_flags_offset', 'field_statuses_offset',
    'battle_weather_offset', 'side_statuses_offset', 'statuses3_offset', 'statuses4_offset',
    'terrain_type_offset', 'battle_circus_flags_offset', 'new_bs_ptr_offset',
    'battle_struct_ptr_offset',
}
# Minimum byte span read at each EWRAM-relative offset member. Multi-slot/stride members
# (battle_mons_offset, side_statuses_offset) are additionally checked in check_consistency.
EWRAM_OFFSET_WIDTHS = {
    'player_party_offset': PARTY_BYTES,
    'player_party_count_offset': 1,
    'enemy_party_offset': PARTY_BYTES,
    'enemy_party_count_offset': 1,
    'battle_mons_offset': 1,
    'battler_party_indexes_offset': 8,
    'battlers_count_offset': 1,
    'battle_type_flags_offset': 4,
    'battle_outcome_offset': 1,
    'battler_positions_offset': 4,
    'absent_battler_flags_offset': 1,
    'field_statuses_offset': 4,
    'battle_weather_offset': 2,
    'side_statuses_offset': 4,
    'statuses3_offset': 16,
    'statuses4_offset': 16,
    'terrain_type_offset': 1,
    'battle_circus_flags_offset': 4,
    'new_bs_ptr_offset': 4,
    'battle_struct_ptr_offset': 4,
}
# Absolute GBA address members and the regions each may point into.
GBA_ADDRESS_FIELDS = {
    'player_party_gba_address': ('ewram', 'iwram'),
    'player_party_count_gba_address': ('ewram', 'iwram'),
    'enemy_party_gba_address': ('ewram', 'iwram'),
    'enemy_party_count_gba_address': ('ewram', 'iwram'),
    'battle_current_move_gba_address': ('ewram', 'iwram'),
    'battle_turn_action_number_gba_address': ('ewram', 'iwram'),
    'battle_actions_by_turn_order_gba_address': ('ewram', 'iwram'),
    'battle_battler_by_turn_order_gba_address': ('ewram', 'iwram'),
    'battle_current_action_func_id_gba_address': ('ewram', 'iwram'),
    'battle_battler_attacker_gba_address': ('ewram', 'iwram'),
    'battle_battlers_count_gba_address': ('ewram', 'iwram'),
    'battle_main_func_gba_address': ('ewram', 'iwram'),
    'battler_controller_funcs_gba_address': ('ewram', 'iwram'),
    'action_selection_cursor_gba_address': ('ewram', 'iwram'),
    'move_selection_cursor_gba_address': ('ewram', 'iwram'),
    'main_struct_gba_address': ('iwram',),
    'save_block1_ptr_gba_address': ('iwram',),
    'save_block1_base_gba_address': ('ewram',),
    'save_block2_ptr_gba_address': ('iwram',),
    'save_block3_ptr_gba_address': ('iwram',),
    'save_block3_base_gba_address': ('ewram',),
    'pokemon_storage_ptr_gba_address': ('iwram',),
    'pokemon_storage_base_gba_address': ('ewram',),
    'pc_box_species_info_gba_address': ('rom',),
    'pc_box_species_dex_gba_address': ('rom',),
    'pc_box_segment1_gba_address': ('ewram',),
    'pc_box_segment2_gba_address': ('ewram',),
    'pc_box_segment3_gba_address': ('ewram',),
    'action_selection_func_ptr': ('rom',),
    'run_turn_actions_func_ptr': ('rom',),
    'battle_main_cb1_func_ptr': ('rom',),
    'handle_input_choose_action_func_ptr': ('rom',),
    'handle_input_choose_move_func_ptr': ('rom',),
    'handle_input_choose_target_func_ptr': ('rom',),
    'controller_wait_for_string_func_ptr': ('rom',),
}
# Bytes the reader touches at each absolute address member. Region membership of the start
# address alone is not enough: the whole [address, address + width) span must stay inside the one
# region. The *_func_ptr members are code-pointer VALUES compared against reads, never read
# themselves, so only their first byte must be inside ROM.
GBA_ADDRESS_WIDTHS = {
    'player_party_gba_address': PARTY_BYTES,
    'player_party_count_gba_address': 1,
    'enemy_party_gba_address': PARTY_BYTES,
    'enemy_party_count_gba_address': 1,
    'battle_current_move_gba_address': 2,
    'battle_turn_action_number_gba_address': 1,
    'battle_actions_by_turn_order_gba_address': 4,     # HNS_LIVE_MAX_BATTLERS_COUNT
    'battle_battler_by_turn_order_gba_address': 4,     # HNS_LIVE_MAX_BATTLERS_COUNT
    'battle_current_action_func_id_gba_address': 1,
    'battle_battler_attacker_gba_address': 1,
    'battle_battlers_count_gba_address': 1,
    'battle_main_func_gba_address': 4,                 # a function pointer
    'battler_controller_funcs_gba_address': 16,        # gBattlerControllerFuncs[4]
    'action_selection_cursor_gba_address': 4,          # gActionSelectionCursor[4]
    'move_selection_cursor_gba_address': 4,            # gMoveSelectionCursor[4]
    'main_struct_gba_address': 1,                      # composite reads are checked per member
    'save_block1_ptr_gba_address': 4,                  # a pointer
    'save_block1_base_gba_address': 4,
    'save_block2_ptr_gba_address': 4,                  # a pointer
    'save_block3_ptr_gba_address': 4,                  # a pointer
    'save_block3_base_gba_address': 16 + 32,            # HNS_SAVEBLOCK3_CHALLENGE_SETTINGS_OFFSET (16) + HNS_CHALLENGE_SETTINGS_SIZEOF (32)
    'pokemon_storage_ptr_gba_address': 4,
    'pokemon_storage_base_gba_address': 1,
    'pc_box_species_info_gba_address': GEN3_SPECIES_COUNT * GEN3_SPECIES_INFO_BYTES,
    'pc_box_species_dex_gba_address': (GEN3_SPECIES_COUNT - 1) * 2,
    'pc_box_segment1_gba_address': 1,                  # full segment span checked in check_pc_storage
    'pc_box_segment2_gba_address': 1,
    'pc_box_segment3_gba_address': 1,
    'action_selection_func_ptr': 1,
    'run_turn_actions_func_ptr': 1,
    'battle_main_cb1_func_ptr': 1,
    'handle_input_choose_action_func_ptr': 1,
    'handle_input_choose_move_func_ptr': 1,
    'handle_input_choose_target_func_ptr': 1,
    'controller_wait_for_string_func_ptr': 1,
}
STRUCT_OFFSET_FIELDS = {
    'battle_mons_hp_offset', 'battle_mons_stat_stages_offset', 'battle_mons_ability_offset',
    'battle_mons_types_offset', 'battle_mons_item_offset', 'battle_mons_attack_offset',
    'battle_mons_defense_offset', 'battle_mons_speed_offset', 'battle_mons_spattack_offset',
    'battle_mons_spdefense_offset', 'battle_mons_max_hp_offset', 'battle_mons_status_offset',
    'battle_mons_personality_offset', 'battle_mons_volatiles_offset', 'save_block1_flags_offset',
    'save_block1_badges_offset', 'battle_struct_gimmick_offset', 'battle_struct_event_state_offset',
    'battle_struct_battler_state_offset', 'battle_gimmick_usable_offset',
    'battle_gimmick_player_select_offset', 'battle_struct_supreme_overlord_counter_offset',
    'battle_main_cb1_offset', 'battle_gimmick_active_offset', 'battle_struct_party_state_offset',
    'main_in_battle_byte_offset', 'save_block1_pos_offset', 'save_block1_location_offset',
    'save_block1_escape_warp_offset',
    'pc_box_current_offset', 'pc_box_mons_offset', 'new_bs_ability_override_offset',
    'new_bs_gem_used_offset', 'new_bs_dynamax_timer_offset', 'save_block1_player_party_offset',
}
BYTES_FIELDS = {
    'battle_mons_size', 'battle_mons_ability_size', 'battle_mons_type_width',
    'battle_mons_item_size', 'battle_mons_attack_size', 'battle_mons_defense_size',
    'battle_mons_speed_size', 'battle_mons_spattack_size', 'battle_mons_spdefense_size',
    'battle_mons_personality_size', 'side_statuses_stride', 'battler_state_size',
    'supreme_overlord_counter_stride', 'battle_gimmick_side_stride', 'party_state_entry_size',
    'party_state_side_stride', 'save_block1_aslr_range', 'save_block1_size', 'save_block2_size',
    'pokemon_storage_aslr_range', 'pokemon_storage_size', 'pc_box_mon_stride',
    'pc_box_rev1_rom_shift', 'battle_ui_rev1_rom_shift',
}
COUNT_FIELDS = {
    'battle_mons_type_count', 'max_battlers_count', 'switch_in_events_count',
    'supreme_overlord_counter_count', 'battle_gimmick_party_count', 'battle_gimmick_count',
    'party_state_side_count', 'party_state_party_count', 'location_max_map_group',
    'pc_box_count', 'pc_box_slots',
    'pc_box_segment1_start_box', 'pc_box_segment2_start_box', 'pc_box_segment3_start_box',
}
PC_STORAGE_FIELDS = (
    'pokemon_storage_ptr_gba_address', 'pokemon_storage_base_gba_address',
    'pokemon_storage_aslr_range', 'pokemon_storage_size', 'pc_box_current_offset',
    'pc_box_mons_offset', 'pc_box_count', 'pc_box_slots', 'pc_box_mon_stride',
)
PC_SPECIES_FIELDS = ('pc_box_species_info_gba_address', 'pc_box_species_dex_gba_address')
PC_BOX_SEGMENT_PAIRS = (
    ('pc_box_segment1_start_box', 'pc_box_segment1_gba_address'),
    ('pc_box_segment2_start_box', 'pc_box_segment2_gba_address'),
    ('pc_box_segment3_start_box', 'pc_box_segment3_gba_address'),
)
PC_BOX_SEGMENT_FIELDS = tuple(name for pair in PC_BOX_SEGMENT_PAIRS for name in pair)
BATTLE_UI_ROM_PTR_FIELDS = (
    'action_selection_func_ptr',
    'run_turn_actions_func_ptr',
    'handle_input_choose_action_func_ptr',
    'handle_input_choose_move_func_ptr',
    'handle_input_choose_target_func_ptr',
    'controller_wait_for_string_func_ptr',
)
BATTLE_UI_FIELDS = frozenset({
    'battle_main_func_gba_address',
    'battler_controller_funcs_gba_address',
    'action_selection_cursor_gba_address',
    'move_selection_cursor_gba_address',
    *BATTLE_UI_ROM_PTR_FIELDS,
    'battle_ui_rev1_rom_shift',
})
LIVE_BATTLE_FIELD_EXTRA_OFFSETS = frozenset({
    'battle_weather_offset',
    'side_statuses_offset',
    'side_statuses_stride',
    'statuses3_offset',
    'statuses4_offset',
    'terrain_type_offset',
    'battle_circus_flags_offset',
    'new_bs_ptr_offset',
})
# Build-specific behaviour, declared under `quirks`. Never inherited: each one states what was
# captured on that exact build, and leaving it out is always the conservative choice.
QUIRK_FIELDS = frozenset({
    'battle_state_model', 'battle_type_flags_wild_single', 'battle_type_flags_trainer_single',
    'battle_type_flags_two_opponents', 'battle_outcome_is_diagnostic', 'live_battler_family',
    'live_battler_wild_single', 'live_battler_trainer_single', 'new_bs_ability_override_offset',
    'new_bs_gem_used_offset', 'new_bs_gem_used_mask', 'new_bs_dynamax_timer_offset',
    'save_block1_player_party_offset',
})
NEW_BS_QUIRKS = ('new_bs_ability_override_offset', 'new_bs_gem_used_offset', 'new_bs_gem_used_mask',
                 'new_bs_dynamax_timer_offset')
# `pointers` section: chain -> slot -> GameMemoryConfig member.
POINTER_CHAINS = {
    'saveBlock1': {'at': 'save_block1_ptr_gba_address', 'base': 'save_block1_base_gba_address',
                   'window': 'save_block1_aslr_range', 'size': 'save_block1_size'},
    'saveBlock2': {'at': 'save_block2_ptr_gba_address', 'size': 'save_block2_size'},
    'saveBlock3': {'at': 'save_block3_ptr_gba_address', 'base': 'save_block3_base_gba_address'},
    'pokemonStorage': {'at': 'pokemon_storage_ptr_gba_address', 'base': 'pokemon_storage_base_gba_address',
                       'window': 'pokemon_storage_aslr_range', 'size': 'pokemon_storage_size'},
    'battleStruct': {'at': 'battle_struct_ptr_offset'},
    'cfruNewBattleStruct': {'at': 'new_bs_ptr_offset'},
}
POINTER_MEMBERS = {member: f'pointers.{chain}.{slot}'
                   for chain, slots in POINTER_CHAINS.items() for slot, member in slots.items()}
NON_INHERITABLE_FIELDS = (BATTLE_UI_FIELDS | LIVE_BATTLE_FIELD_EXTRA_OFFSETS | QUIRK_FIELDS
                          | set(POINTER_CHAINS['saveBlock2'].values()))
MASK_FIELDS = {'field_status_ion_deluge_mask', 'side_status_reflect_mask',
               'side_status_light_screen_mask', 'battle_type_flags_wild_single',
               'battle_type_flags_trainer_single', 'battle_type_flags_two_opponents',
               'new_bs_gem_used_mask'}
VALUE_FIELDS = {'battle_gimmick_dynamax_value', 'battle_action_use_move_value',
                'battle_action_exec_script_value'}
ENUM_FIELDS = {'storage_layout': 'PokemonStorageLayout',
               'player_party_policy': 'PartyDiscoveryPolicy',
               'battle_state_model': 'BattleStateModel', 'live_battler_family': 'LiveBattlerFamily'}
BOOL_FIELDS = {'has_evs', 'has_ivs', 'battle_outcome_is_diagnostic', 'live_battler_wild_single',
               'live_battler_trainer_single'}
TOP_LEVEL_FIELDS = {'game_id', 'game_name', 'save_data'}    # `gameId` / `gameName` / `saveData`
# All Wave 2 GbaGameId enum slots (11..17) now have committed gamedata/gen3/<hack>.json
# configs, so no enum slot may be missing silently.
PREALLOCATED_OPTIONAL_GAME_IDS = frozenset()


def classify(name):
    """Unit kind of a GameMemoryConfig member, or None when this tool does not know it."""
    if name in TOP_LEVEL_FIELDS:
        return 'top'
    if name in EWRAM_OFFSET_FIELDS:
        return 'ewram_offset'
    if name in GBA_ADDRESS_FIELDS:
        return 'gba_address'
    for kind, names in (('struct_offset', STRUCT_OFFSET_FIELDS), ('bytes', BYTES_FIELDS),
                        ('count', COUNT_FIELDS), ('mask', MASK_FIELDS), ('value', VALUE_FIELDS)):
        if name in names:
            return kind
    if name in ENUM_FIELDS:
        return 'enum'
    if name in BOOL_FIELDS:
        return 'bool'
    if name.endswith('_bit'):
        return 'bit'
    if name.endswith('_width'):
        return 'width'
    return None


# ---------------------------------------------------------------------------------------------
# C header facts (read-only)
# ---------------------------------------------------------------------------------------------

def strip_c_comments(text):
    text = re.sub(r'/\*.*?\*/', ' ', text, flags=re.S)
    return re.sub(r'//[^\n]*', '', text)


def parse_struct_fields(header_text):
    """Ordered (name, C type) members of `GameMemoryConfig`."""
    match = re.search(r'typedef\s+struct\s*\{([^{}]*)\}\s*GameMemoryConfig\s*;',
                      strip_c_comments(header_text), re.S)
    if not match:
        raise GamedataError('GameMemoryConfig typedef not found in pokemon_reader.h')
    fields = []
    for decl in match.group(1).split(';'):
        decl = ' '.join(decl.split())
        if not decl:
            continue
        member = re.fullmatch(r'(const \w+\s*\*|[A-Za-z_][A-Za-z0-9_]*)\s*([A-Za-z_][A-Za-z0-9_]*)', decl)
        if not member:
            raise GamedataError(f'unsupported GameMemoryConfig member declaration: {decl!r}')
        fields.append((member.group(2), member.group(1).replace(' ', '')))
    return fields


def parse_enum(header_text, name):
    """Ordered member names of `typedef enum { ... } name;`."""
    match = re.search(r'typedef\s+enum\s*\{([^{}]*)\}\s*' + re.escape(name) + r'\s*;',
                      strip_c_comments(header_text), re.S)
    if not match:
        raise GamedataError(f'enum {name} not found')
    members = []
    for item in match.group(1).split(','):
        item = item.strip()
        if item:
            members.append(item.split('=')[0].strip())
    return members


_NUMBER = re.compile(r'\b(0[xX][0-9A-Fa-f]+|[0-9]+)[uUlL]*\b')


def evaluate_c_integer(expression):
    """Evaluate the small integer-constant subset used by the pinned generated headers."""
    tree = ast.parse(_NUMBER.sub(lambda m: str(int(m.group(1), 0)), expression), mode='eval')

    def walk(node):
        if isinstance(node, ast.Expression):
            return walk(node.body)
        if isinstance(node, ast.Constant) and type(node.value) is int:
            return node.value
        if isinstance(node, ast.BinOp) and isinstance(node.op, (ast.LShift, ast.BitOr, ast.Add)):
            left, right = walk(node.left), walk(node.right)
            if isinstance(node.op, ast.LShift):
                return left << right
            return left | right if isinstance(node.op, ast.BitOr) else left + right
        raise GamedataError(f'unsupported macro expression {expression!r}')
    return walk(tree)


def parse_symbols(header_dir):
    """{macro: (value, header file name)} for the allowlisted generated ABI headers."""
    symbols = {}
    for name in SYMBOL_HEADERS:
        text = (header_dir / name).read_text(encoding='utf-8')
        for line in strip_c_comments(text).splitlines():
            define = re.match(r'\s*#\s*define\s+([A-Z][A-Z0-9_]*)\s+(\S.*?)\s*$', line)
            if define and not define.group(1).endswith('_H'):
                try:
                    value = evaluate_c_integer(define.group(2))
                except (GamedataError, SyntaxError):
                    continue   # non-integer macros cannot be referenced
                symbols[define.group(1)] = (value, name)
    return symbols


class CFacts:
    """Everything the generator reads from the committed C headers."""

    def __init__(self, root=REPO_ROOT):
        reader = (root / 'native' / 'include' / 'pokemon_reader.h').read_text(encoding='utf-8')
        structs = (root / 'native' / 'include' / 'pokemon_structs.h').read_text(encoding='utf-8')
        self.fields = parse_struct_fields(reader)
        self.types = dict(self.fields)
        self.enums = {
            'GbaGameId': parse_enum(reader, 'GbaGameId'),
            'PartyDiscoveryPolicy': parse_enum(reader, 'PartyDiscoveryPolicy'),
            'PokemonStorageLayout': parse_enum(structs, 'PokemonStorageLayout'),
            'BattleStateModel': parse_enum(reader, 'BattleStateModel'),
            'LiveBattlerFamily': parse_enum(reader, 'LiveBattlerFamily'),
        }
        self.symbols = parse_symbols(root / 'native' / 'src')
        unknown = [name for name, _ in self.fields if classify(name) is None]
        if unknown:
            raise GamedataError('GameMemoryConfig members without a unit classification in '
                                'generate_gamedata.py (classify them before use): ' + ', '.join(unknown))
        known = (TOP_LEVEL_FIELDS | EWRAM_OFFSET_FIELDS | set(GBA_ADDRESS_FIELDS) | STRUCT_OFFSET_FIELDS
                 | BYTES_FIELDS | COUNT_FIELDS | MASK_FIELDS | VALUE_FIELDS | set(ENUM_FIELDS) | BOOL_FIELDS)
        stale = sorted(known - set(self.types))
        if stale:
            raise GamedataError('generate_gamedata.py classifies members GameMemoryConfig no longer '
                                'has: ' + ', '.join(stale))
        if set(EWRAM_OFFSET_WIDTHS) != EWRAM_OFFSET_FIELDS:
            raise GamedataError('generate_gamedata.py EWRAM_OFFSET_WIDTHS out of sync with EWRAM_OFFSET_FIELDS')

    def type_max(self, name):
        return 0xFF if self.types[name] == 'uint8_t' else 0xFFFFFFFF


# ---------------------------------------------------------------------------------------------
# Loading and inheritance
# ---------------------------------------------------------------------------------------------

def check_text(where, value, *, comment, allow_empty=False):
    if not isinstance(value, str) or (not value and not allow_empty) or any(not (0x20 <= ord(c) <= 0x7E) for c in value):
        fail(where, 'must be a non-empty printable-ASCII string')
    if comment and ('/*' in value or '*/' in value or value.endswith('\\')):
        fail(where, 'must not contain "/*", "*/" or end in a backslash (emitted as a C comment)')
    return value


def check_lines(where, value, required):
    if value is None and not required:
        return []
    if not isinstance(value, list) or (required and not value):
        fail(where, 'must be a ' + ('non-empty ' if required else '') + 'list of strings')
    # Evidence entries must say something; notes may contain blank spacer lines.
    return [check_text(f'{where}[{i}]', line, comment=True, allow_empty=not required)
            for i, line in enumerate(value)]


def load_config_dir(config_dir):
    """{id: raw config dict} for every *.json in config_dir, with top-level validation."""
    configs = {}
    paths = sorted(Path(config_dir).glob('*.json'))
    if not paths:
        raise GamedataError(f'no configs found in {config_dir}')
    for path in paths:
        where = path.name
        raw = load_json(path)
        unknown = sorted(set(raw) - TOP_LEVEL_KEYS)
        if unknown:
            fail(where, 'unknown top-level key(s): ' + ', '.join(unknown))
        for key in REQUIRED_TOP_LEVEL:
            if key not in raw:
                fail(where, f'missing required key {key!r}')
        if type(raw['schemaVersion']) is not int or raw['schemaVersion'] != SCHEMA_VERSION:
            fail(where, f'schemaVersion must be {SCHEMA_VERSION}')
        if not isinstance(raw['id'], str) or raw['id'] != path.stem:
            fail(where, f'id must equal the file stem {path.stem!r}')
        if not re.fullmatch(r'[a-z][a-z0-9_]*', path.stem):
            fail(where, 'config ids must match [a-z][a-z0-9_]*')
        base = raw.get('base')
        if base is not None and not isinstance(base, str):
            fail(where, 'base must be a config id string or null')
        if not isinstance(raw['cSymbol'], str) or not re.fullmatch(r'CONFIG_[A-Z0-9_]+', raw['cSymbol']):
            fail(where, 'cSymbol must match CONFIG_[A-Z0-9_]+')
        check_text(f'{where}: gameName', raw['gameName'], comment=False)
        check_lines(f'{where}: evidence', raw['evidence'], required=True)
        check_lines(f'{where}: notes', raw.get('notes'), required=False)
        waivers = raw.get('waivers', {})
        if not isinstance(waivers, dict):
            fail(where, 'waivers must be an object of {check-id: reason}')
        for check, reason in waivers.items():
            if check not in CONSISTENCY_CHECKS:
                fail(where, f'unknown waiver {check!r} (waivable: {", ".join(sorted(CONSISTENCY_CHECKS))})')
            check_text(f'{where}: waivers.{check}', reason, comment=True)
        if not isinstance(raw['fields'], dict):
            fail(where, 'fields must be an object')
        check_signature(f'{where}: signature', raw['signature'])
        raw['fields'] = lower_sections(where, raw)
        configs[path.stem] = raw
    return configs


def check_signature(where, signature):
    check_keys(where, signature, ('sha256', 'headerTitle'), ('sha256',))
    hashes = signature['sha256']
    if (not isinstance(hashes, list) or len(set(map(str, hashes))) != len(hashes) or
            any(not isinstance(h, str) or not re.fullmatch(r'[0-9a-f]{64}', h) for h in hashes)):
        fail(f'{where}.sha256', 'must be a list of distinct lowercase SHA-256 hex digests')
    title = signature.get('headerTitle')
    if title is None:
        return
    check_keys(f'{where}.headerTitle', title, ('contains', 'prefix'))
    if len(title) != 1:
        fail(f'{where}.headerTitle', 'needs exactly one of contains, prefix')
    texts = next(iter(title.values()))
    if not isinstance(texts, list) or not texts:
        fail(f'{where}.headerTitle', 'must be a non-empty list of strings')
    for text in texts:
        # A keyword of one or two letters would claim unrelated ROMs.
        if not 3 <= len(check_text(f'{where}.headerTitle', text, comment=False)) <= 16:
            fail(f'{where}.headerTitle', f'{text!r} must be 3..16 characters')


def lower_sections(where, raw):
    """`fields` plus the members declared through `pointers` and `quirks`."""
    fields = raw['fields']
    for name in fields:
        if name in POINTER_MEMBERS:
            fail(f'{where}: fields.{name}', f'is declared through {POINTER_MEMBERS[name]}')
        if name in QUIRK_FIELDS:
            fail(f'{where}: fields.{name}', 'is declared through the quirks section')
    lowered = dict(fields)
    pointers = raw.get('pointers', {})
    check_keys(f'{where}: pointers', pointers, POINTER_CHAINS)
    for chain, slots in pointers.items():
        members = POINTER_CHAINS[chain]
        if slots is None:
            closed = set(members.values())
            if chain == 'pokemonStorage':       # the box layout means nothing without the storage
                closed |= {*PC_STORAGE_FIELDS, *PC_SPECIES_FIELDS, *PC_BOX_SEGMENT_FIELDS, 'pc_box_rev1_rom_shift'}
            for name in closed & set(fields):
                if fields[name] is not None:
                    fail(f'{where}: fields.{name}', f'is declared, but pointers.{chain} is null')
            lowered.update(dict.fromkeys(closed))
            continue
        check_keys(f'{where}: pointers.{chain}', slots, members)
        lowered.update({members[slot]: value for slot, value in slots.items()})
    quirks = raw.get('quirks', {})
    check_keys(f'{where}: quirks', quirks, QUIRK_FIELDS)
    if None in quirks.values():
        fail(f'{where}: quirks', 'quirks are never inherited; omit a quirk instead of setting it to null')
    lowered.update(quirks)
    return lowered


def member_label(name):
    """Where a member is spelled in the config file, for error messages."""
    if name in POINTER_MEMBERS:
        return f'{POINTER_MEMBERS[name]} -> {name}'
    return f'quirks.{name}' if name in QUIRK_FIELDS else f'fields.{name}'


def base_chain(configs, config_id):
    """[config_id, base, base-of-base, ...]; refuses missing bases and cycles."""
    chain = [config_id]
    while True:
        base = configs[chain[-1]].get('base')
        if base is None:
            return chain
        if base not in configs:
            fail(f'{chain[-1]}.json', f'base {base!r} does not exist')
        if base in chain:
            fail(f'{config_id}.json', 'circular base chain: ' + ' -> '.join(chain + [base]))
        chain.append(base)


def merged_fields(configs, config_id):
    """Raw field entries after applying the base chain (root first, `null` removes)."""
    merged = {}
    for link in reversed(base_chain(configs, config_id)):
        for name, value in configs[link]['fields'].items():
            # Battle UI callback/cursor pointers and per-build live-battle field/volatile offsets stay per-build.
            if link != config_id and name in NON_INHERITABLE_FIELDS:
                continue
            if value is None:
                merged.pop(name, None)
            else:
                merged[name] = (value, link)
    return merged


# ---------------------------------------------------------------------------------------------
# Value parsing
# ---------------------------------------------------------------------------------------------

def in_region(address, region):
    start, size = REGIONS[region]
    return start <= address < start + size


class Value:
    """A resolved member value: the integer used for validation and the C text emitted."""

    def __init__(self, number, text, note=None):
        self.number, self.text, self.note = number, text, note


def parse_field(facts, where, name, raw, *, rowe_76=False):
    kind = classify(name)
    note = None
    if isinstance(raw, dict):
        extra = set(raw) - VALUE_TAGS - {'note'}
        tags = sorted(set(raw) & VALUE_TAGS)
        if extra:
            fail(where, 'unknown key(s) in value object: ' + ', '.join(sorted(extra)))
        if len(tags) != 1:
            fail(where, 'a value object needs exactly one of ' + ', '.join(sorted(VALUE_TAGS)))
        if 'note' in raw:
            note = check_text(f'{where}.note', raw['note'], comment=True)
        tag, payload = tags[0], raw[tags[0]]
    else:
        tag, payload = None, raw

    if kind == 'bool':
        if tag not in (None, 'value') or type(payload) is not bool:
            fail(where, 'expected true or false')
        return Value(int(payload), 'true' if payload else 'false', note)
    if kind == 'enum':
        members = facts.enums[ENUM_FIELDS[name]]
        if tag not in (None, 'value') or payload not in members:
            fail(where, f'expected one of {", ".join(members)}')
        return Value(members.index(payload), payload, note)

    if tag == 'symbol':
        if not isinstance(payload, str) or payload not in facts.symbols:
            fail(where, f'unknown symbol {payload!r} (allowed headers: {", ".join(SYMBOL_HEADERS)})')
        # Emitted verbatim, so the macro's own value must already be in the member's unit; the
        # range checks below refuse e.g. an absolute address used for an EWRAM-relative member.
        number, text = facts.symbols[payload][0], payload
    elif kind == 'ewram_offset':
        if tag == 'ewram':
            number = parse_int(where, payload)
        elif tag == 'gba':
            absolute = parse_int(where, payload)
            if not in_region(absolute, 'ewram'):
                fail(where, f'0x{absolute:08X} is not an EWRAM address (0x02000000..0x0203FFFF)')
            number = absolute - EWRAM_BASE
        else:
            fail(where, 'EWRAM-relative member needs an explicit {"ewram": ...} or {"gba": ...} tag')
        text = f'0x{number:X}'
    elif kind == 'gba_address':
        regions = GBA_ADDRESS_FIELDS[name]
        if tag == 'gba':
            number = parse_int(where, payload)
        elif tag in ('ewram', 'iwram') and tag in regions:
            offset = parse_int(where, payload)
            base, size = REGIONS[tag]
            if offset >= size:
                fail(where, f'{tag} offset 0x{offset:X} is outside {tag.upper()} (size 0x{size:X})')
            number = base + offset
        else:
            fail(where, 'absolute GBA address member needs an explicit {"gba": ...}' +
                 ''.join(f' or {{"{r}": ...}}' for r in regions if r != 'rom') + ' tag')
        text = f'0x{number:08X}'
    else:
        if tag not in (None, 'value'):
            fail(where, f'{tag!r} tag is only valid for address members; use a plain number')
        number = parse_int(where, payload)
        text = f'0x{number:X}' if kind in ('struct_offset', 'mask') else str(number)

    # Region and range checks apply to every spelling, including symbols.
    if kind == 'ewram_offset':
        if number == 0:
            fail(where, 'offset 0 means "undeclared" to the reader; use null to leave it undeclared')
        if number >= EWRAM_SIZE:
            fail(where, f'EWRAM offset 0x{number:X} is outside EWRAM (size 0x{EWRAM_SIZE:X})')
        width = ROWE_76_PARTY_BYTES if (rowe_76 and name == 'player_party_offset') else EWRAM_OFFSET_WIDTHS[name]
        if number + width > EWRAM_SIZE:
            fail(where, f'EWRAM offset 0x{number:X} + {width} bytes runs past the end of EWRAM (size 0x{EWRAM_SIZE:X})')
    elif kind == 'gba_address':
        regions = GBA_ADDRESS_FIELDS[name]
        if number == 0:
            fail(where, 'address 0 means "undeclared" to the reader; use null to leave it undeclared')
        owner = [region for region in regions if in_region(number, region)]
        if not owner:
            fail(where, f'0x{number:08X} is outside the allowed region(s) ' + '/'.join(r.upper() for r in regions))
        width = GBA_ADDRESS_WIDTHS[name]
        if not in_region(number + width - 1, owner[0]):
            fail(where, f'0x{number:08X} + {width} bytes runs past the end of {owner[0].upper()}')
    elif kind == 'bit' and number >= MAX_BITS:
        fail(where, f'bit position {number} is implausibly large')
    elif kind == 'mask' and number == 0:
        fail(where, 'a mask must have at least one bit set; use null to leave it undeclared')
    if number > facts.type_max(name):
        fail(where, f'value 0x{number:X} does not fit {facts.types[name]}')
    return Value(number, text, note)


# ---------------------------------------------------------------------------------------------
# Resolution and cross-field consistency
# ---------------------------------------------------------------------------------------------

class Resolved:
    def __init__(self, raw, chain, values):
        self.id = raw['id']
        self.c_symbol = raw['cSymbol']
        self.game_id = raw['gameId']
        self.game_name = raw['gameName']
        self.evidence = list(raw['evidence'])
        self.notes = list(raw.get('notes') or [])
        self.waivers = dict(raw.get('waivers') or {})
        self.chain = chain
        self.raw = raw           # the config file itself, without inherited values
        self.values = values     # {member: Value}, only declared members
        self.sha256 = list(raw['signature']['sha256'])
        title = raw['signature'].get('headerTitle') or {}
        self.title_match = next(iter(title), None)      # 'contains', 'prefix' or None
        self.titles = list(title.get(self.title_match, []))
        self.save_data = None    # {SaveDataLayout member: C text}, see parse_save_data

    def matches_title(self, title):
        return any(title.startswith(text) if self.title_match == 'prefix' else text in title
                   for text in self.titles)

    def get(self, name):
        value = self.values.get(name)
        return None if value is None else value.number

    def as_json(self):
        return dict(id=self.id, chain=self.chain, cSymbol=self.c_symbol, gameId=self.game_id,
                    gameName=self.game_name,
                    fields={name: value.text for name, value in self.values.items()})


def resolve(facts, configs, config_id):
    raw = configs[config_id]
    where = f'{config_id}.json'
    chain = base_chain(configs, config_id)
    if raw['gameId'] not in facts.enums['GbaGameId'] or raw['gameId'] == 'GAME_UNKNOWN':
        fail(where, 'gameId must be a GbaGameId member other than GAME_UNKNOWN')
    # Every key of every config in the chain is validated BEFORE `null` removes anything, so a
    # misspelled member can never hide behind `"typo": null`.
    for link in base_chain(configs, config_id):
        for name in configs[link]['fields']:
            field_where = f'{link}.json: {member_label(name)}'
            kind = classify(name) if name in facts.types else None
            if kind is None:
                fail(field_where, 'unknown GameMemoryConfig member')
            if kind == 'top':
                fail(field_where, f'{name} is set through the top-level gameId/gameName/saveData keys')
    values = {}
    merged = merged_fields(configs, config_id)
    is_rowe_76 = ('storage_layout' in merged and merged['storage_layout'][0] == 'PKMN_STORAGE_ROWE_76')
    for name, (entry, origin) in merged.items():
        values[name] = parse_field(facts, f'{origin}.json: {member_label(name)}', name, entry,
                                   rowe_76=is_rowe_76)
    required_fields = ROWE_76_REQUIRED_FIELDS if is_rowe_76 else REQUIRED_FIELDS
    for name in required_fields:
        if name not in values:
            fail(where, f'missing required field {name!r} (declare it or inherit it through base)')
    if not is_rowe_76:
        for side in ('player', 'enemy'):
            off_pair = (f'{side}_party_offset', f'{side}_party_count_offset')
            gba_pair = (f'{side}_party_gba_address', f'{side}_party_count_gba_address')
            has_off = [f in values for f in off_pair]
            has_gba = [f in values for f in gba_pair]
            if any(has_off) and any(has_gba):
                fail(where, f'{side} party cannot mix EWRAM offsets and absolute GBA addresses')
            if any(has_off) and not all(has_off):
                missing = off_pair[0] if not has_off[0] else off_pair[1]
                fail(where, f'missing required field {missing!r} (declare it or inherit it through base)')
            if any(has_gba) and not all(has_gba):
                missing = gba_pair[0] if not has_gba[0] else gba_pair[1]
                fail(where, f'missing required field {missing!r} (declare it or inherit it through base)')
            if not any(has_off) and not any(has_gba):
                fail(where, f'missing required field {off_pair[0]!r} (or {gba_pair[0]!r})')
    resolved = Resolved(raw, chain, values)
    check_consistency(where, resolved)
    check_pc_storage(where, resolved, raw['fields'])
    check_battle_ui(where, resolved)
    check_quirks(where, resolved)
    if raw.get('saveData') is not None:
        resolved.save_data = parse_save_data(f'{where}: saveData', raw['saveData'], resolved)
    return resolved


# Cross-field checks that a config may waive explicitly (with a reason) for legacy values whose
# bit-for-bit preservation matters more than tidiness. Range, region, type and physical
# memory/struct bounds checks never waive.
CONSISTENCY_CHECKS = {
    'party-overlap': 'the player and enemy party arrays overlap',
    'party-count-inside-party': 'a party count byte lies inside a party array',
    'party-counts-shared': 'the player and enemy counts share one byte',
    'battle-mons-declaration': 'gBattleMons offset/size/hp are not declared together',
    'main-in-battle': 'the gMain.inBattle declaration is incomplete or not a bit of one byte',
    'save-block1-window': 'the SaveBlock1 pointer/base/window/size declaration is incomplete or misaligned',
    'save-block3-declaration': 'the SaveBlock3 pointer and base are not declared together',
}

SAVE_BLOCK1_MEMBER_WIDTHS = {
    'save_block1_pos_offset': 4,          # Coords16 (s16 x, s16 y)
    'save_block1_location_offset': 8,     # WarpData (8 bytes)
    'save_block1_escape_warp_offset': 8,  # WarpData (8 bytes)
    'save_block1_flags_offset': 1,        # start of flags[]
    'save_block1_badges_offset': 2,       # flags[0x10C..0x10D]
}


def check_consistency(where, config):
    get = config.get
    used = set()

    def problem(check, message):
        if check in config.waivers:
            used.add(check)
        else:
            fail(where, f'[{check}] {message}')

    def ewram_extent(name, size):
        start = get(name)
        if start is not None and start + size > EWRAM_SIZE:
            fail(where, f'[ewram-extent] {name} 0x{start:X} + {size} bytes runs past the end of EWRAM')

    # Party arrays and their count bytes must stay within EWRAM (non-waivable) and not overlap.
    storage = config.values.get('storage_layout')
    is_rowe_76 = storage is not None and storage.text == 'PKMN_STORAGE_ROWE_76'
    if is_rowe_76:
        if config.values['player_party_policy'].text != 'PARTY_DISCOVERY_AUTHORITATIVE_STATIC':
            fail(where, 'PKMN_STORAGE_ROWE_76 requires PARTY_DISCOVERY_AUTHORITATIVE_STATIC')
        for forbidden in ROWE_76_FORBIDDEN_FIELDS:
            if forbidden in config.values:
                fail(where, f'PKMN_STORAGE_ROWE_76 must leave {forbidden} undeclared (fail-closed)')
        ewram_extent('player_party_offset', ROWE_76_PARTY_BYTES)
        player = get('player_party_offset')
        count_off = get('player_party_count_offset')
        if player <= count_off < player + ROWE_76_PARTY_BYTES:
            problem('party-count-inside-party',
                    f'player_party_count_offset 0x{count_off:X} lies inside the party array at 0x{player:X}')
        enemy = get('enemy_party_offset')
        if enemy is not None:
            ewram_extent('enemy_party_offset', ROWE_76_PARTY_BYTES)
            if abs(player - enemy) < ROWE_76_PARTY_BYTES:
                problem('party-overlap', 'player_party_offset and enemy_party_offset overlap (6 x 76-byte parties)')
            if enemy <= count_off < enemy + ROWE_76_PARTY_BYTES:
                problem('party-count-inside-party',
                        f'player_party_count_offset 0x{count_off:X} lies inside the enemy party array at 0x{enemy:X}')
        if get('battle_mons_offset') is not None and get('battle_mons_size') != 96:
            fail(where, 'PKMN_STORAGE_ROWE_76 requires battle_mons_size == 96 when gBattleMons is declared')
        if get('pokemon_storage_ptr_gba_address') is not None and get('pc_box_mon_stride') != ROWE_76_BOX_MON_BYTES:
            fail(where, f'PKMN_STORAGE_ROWE_76 requires pc_box_mon_stride == {ROWE_76_BOX_MON_BYTES} when PC storage is declared')
    else:
        ewram_extent('player_party_offset', PARTY_BYTES)
        ewram_extent('enemy_party_offset', PARTY_BYTES)

        def party_gba(side, kind='party'):
            suffix = 'party' if kind == 'party' else 'party_count'
            off = get(f'{side}_{suffix}_offset')
            return EWRAM_BASE + off if off is not None else get(f'{side}_{suffix}_gba_address')

        player, enemy = party_gba('player', 'party'), party_gba('enemy', 'party')
        player_count, enemy_count = party_gba('player', 'count'), party_gba('enemy', 'count')
        if abs(player - enemy) < PARTY_BYTES:
            problem('party-overlap', 'player_party_offset and enemy_party_offset overlap (6 x 100-byte parties)')
        for label, count_addr in (('player_party_count', player_count), ('enemy_party_count', enemy_count)):
            for party_addr in (player, enemy):
                if party_addr <= count_addr < party_addr + PARTY_BYTES:
                    problem('party-count-inside-party',
                            f'{label} 0x{count_addr:X} lies inside the party array at 0x{party_addr:X}')
        if player_count == enemy_count:
            problem('party-counts-shared', 'player and enemy party counts share one byte')

    # Two-side EWRAM extent for gSideStatuses[] when stride is declared (non-waivable).
    if get('side_statuses_offset') is not None and get('side_statuses_stride') is not None:
        ewram_extent('side_statuses_offset', get('side_statuses_stride') + 4)

    # struct BattlePokemon members must fit inside the declared struct size (non-waivable).
    size = get('battle_mons_size')
    if (get('battle_mons_offset') is None) != (size is None) or size == 0:
        problem('battle-mons-declaration', 'battle_mons_offset and a non-zero battle_mons_size '
                                           'must be declared together')
    if size and get('battle_mons_offset') is not None:
        ewram_extent('battle_mons_offset', size * 4)
        if get('battle_mons_hp_offset') is None:
            problem('battle-mons-declaration', 'battle_mons_hp_offset is required when gBattleMons is declared')
    members = [('battle_mons_hp_offset', 2), ('battle_mons_stat_stages_offset', NUM_BATTLE_STATS),
               ('battle_mons_max_hp_offset', 2), ('battle_mons_status_offset', 4)]
    for member in ('ability', 'item', 'attack', 'defense', 'speed', 'spattack', 'spdefense', 'personality'):
        members.append((f'battle_mons_{member}_offset', get(f'battle_mons_{member}_size') or 1))
    if get('battle_mons_types_offset') is not None:
        members.append(('battle_mons_types_offset',
                        (get('battle_mons_type_count') or 1) * (get(f'battle_mons_type_width') or 1)))
    if get('battle_mons_volatiles_offset') is not None:
        members.append(('battle_mons_volatiles_offset', 1))
    for name, width in members:
        offset = get(name)
        if offset is not None and (not size or offset + width > size):
            fail(where, f'[battle-mons-member-extent] {name} 0x{offset:X} + {width} '
                        f'does not fit battle_mons_size {size}')
    volatiles = get('battle_mons_volatiles_offset')
    for name in config.values:
        if name.startswith('battle_mons_volatile_') and name.endswith('_bit'):
            width = get(name[:-4] + '_width') or 1
            if volatiles is None or not size or get(name) + width > (size - volatiles) * 8:
                fail(where, f'[struct-bit-extent] {name} {get(name)} + {width} bits '
                            'does not fit after battle_mons_volatiles_offset')
    battler_state = get('battler_state_size')
    for name in ('battler_state_switch_in_bit', 'battler_state_is_first_turn_bit'):
        if get(name) is not None:
            width = get(name[:-4] + '_width') or 1
            if battler_state is None or get(name) + width > battler_state * 8:
                fail(where, f'[struct-bit-extent] {name} does not fit inside battler_state_size')
    party_state = get('party_state_entry_size')
    if get('party_state_ate_berry_bit') is not None and (
            party_state is None or get('party_state_ate_berry_bit') >= party_state * 8):
        fail(where, '[struct-bit-extent] party_state_ate_berry_bit does not fit inside party_state_entry_size')

    # Composite reads at gMain + member offset must stay inside IWRAM (never waivable).
    main = get('main_struct_gba_address')
    if main is not None:
        iwram_end = IWRAM_BASE + IWRAM_SIZE
        for name, width in (('main_in_battle_byte_offset', 1), ('battle_main_cb1_offset', 4)):
            offset = get(name)
            if offset is not None and main + offset + width > iwram_end:
                fail(where, f'main_struct_gba_address 0x{main:08X} + {name} 0x{offset:X} + {width} '
                            f'bytes runs past the end of IWRAM (0x{iwram_end:08X})')

    # gMain.inBattle is one bit of one byte.
    if get('main_in_battle_bit') is not None and get('main_in_battle_bit') >= 8:
        fail(where, 'main_in_battle_bit must be 0..7')
    if get('main_in_battle_byte_offset') is not None and get('main_struct_gba_address') is None:
        problem('main-in-battle', 'main_in_battle_byte_offset requires main_struct_gba_address')

    # SaveBlock1 window and struct-relative members (physical bounds are never waivable).
    base, window, sb1 = (get('save_block1_base_gba_address'), get('save_block1_aslr_range'),
                         get('save_block1_size'))
    if base is not None and base + (window or 0) + (sb1 or 0) > EWRAM_BASE + EWRAM_SIZE:
        fail(where, 'SaveBlock1 base + ASLR window + size runs past the end of EWRAM')
    if get('save_block1_ptr_gba_address') is not None:
        if None in (base, window, sb1):
            problem('save-block1-window', 'save_block1_ptr_gba_address requires save_block1_base_gba_address, '
                                          'save_block1_aslr_range and save_block1_size')
        elif base % 4 or window == 0 or window % 4:
            problem('save-block1-window', 'save_block1_base_gba_address and save_block1_aslr_range '
                                          'must be 4-byte aligned and non-zero')
    elif base is not None:
        if sb1 is None or base % 4 or (window is not None and window != 0):
            problem('save-block1-window', 'static save_block1_base_gba_address requires 4-byte alignment, '
                                          'save_block1_size, and zero/omitted save_block1_aslr_range')
    for name, width in SAVE_BLOCK1_MEMBER_WIDTHS.items():
        offset = get(name)
        if offset is not None and (sb1 is None or offset + width > sb1):
            fail(where, f'[save-block1-member-extent] {name} 0x{offset:X} + {width} '
                        f'does not fit save_block1_size {sb1}')
    if (get('save_block3_ptr_gba_address') is None) != (get('save_block3_base_gba_address') is None):
        problem('save-block3-declaration',
                'save_block3_ptr_gba_address and save_block3_base_gba_address must be declared together')

    stale = sorted(set(config.waivers) - used)
    if stale:
        fail(where, 'waiver(s) for checks that pass; remove them: ' + ', '.join(stale))


def check_pc_storage(where, config, own_fields):
    if not any(name in config.values for name in (*PC_STORAGE_FIELDS, *PC_SPECIES_FIELDS,
                                                   *PC_BOX_SEGMENT_FIELDS, 'pc_box_rev1_rom_shift')):
        return
    if 'pokemon_storage_ptr_gba_address' not in own_fields:
        fail(where, 'PC storage must be explicitly declared for this build')
    pointer, base, window, size, current, mons, count, slots, stride = (
        config.get(name) for name in PC_STORAGE_FIELDS
    )
    if pointer is not None:
        if None in (base, window, size, current, mons, count, slots, stride):
            fail(where, 'PC storage fields must be declared together')
        if pointer % 4 or base % 4 or window < 4 or window % 4:
            fail(where, 'PC storage pointer, base and ASLR window must be 4-byte aligned')
    else:
        if None in (base, size, current, mons, count, slots, stride):
            fail(where, 'PC storage fields must be declared together')
        if base % 4 or (window is not None and window != 0):
            fail(where, 'static pokemon_storage_base_gba_address requires 4-byte alignment '
                        'and zero/omitted pokemon_storage_aslr_range')
    if stride not in (BOX_MON_BYTES, CFRU_COMPRESSED_BOX_MON_BYTES, ROWE_76_BOX_MON_BYTES):
        fail(where, f'pc_box_mon_stride must be {BOX_MON_BYTES}, {CFRU_COMPRESSED_BOX_MON_BYTES}, or {ROWE_76_BOX_MON_BYTES}')
    if not count or not 1 <= slots <= MAX_BOX_SLOTS:
        fail(where, f'PC box dimensions must be positive with at most {MAX_BOX_SLOTS} slots')
    if current >= mons or mons % 4:
        fail(where, 'PC box dimensions and offsets must fit inside pokemon_storage_size')
    window_slack = (window - 4) if pointer is not None else 0
    if base + window_slack + size > EWRAM_BASE + EWRAM_SIZE:
        fail(where, 'PC storage base + ASLR shift + size runs past the end of EWRAM')

    shift = config.get('pc_box_rev1_rom_shift') or 0
    layout = config.values.get('storage_layout')
    layout_name = layout.text if layout else 'PKMN_STORAGE_VANILLA_GEN3'
    if stride == BOX_MON_BYTES:
        if any(config.get(name) is not None for name in PC_BOX_SEGMENT_FIELDS):
            fail(where, '80-byte PC storage must be contiguous and cannot declare extra segments')
        if mons + count * slots * stride > size:
            fail(where, 'PC box dimensions and offsets must fit inside pokemon_storage_size')
        if shift and config.game_id != 'GAME_FIRERED':
            fail(where, 'pc_box_rev1_rom_shift is only supported for FireRed')
        if layout_name == 'PKMN_STORAGE_EXPANSION':
            if shift or any(config.get(name) is not None for name in PC_SPECIES_FIELDS):
                fail(where, 'Expansion 80-byte PC storage must omit vanilla Gen 3 ROM species tables and revision shift')
            return
        for name in PC_SPECIES_FIELDS:
            address = config.get(name)
            if address is None or address % 2 or not in_region(
                address + shift + GBA_ADDRESS_WIDTHS[name] - 1, 'rom'
            ):
                fail(where, f'{name} and its revision shift must fit inside ROM')
        return

    if stride == ROWE_76_BOX_MON_BYTES:
        layout = config.values.get('storage_layout')
        if not layout or layout.text != 'PKMN_STORAGE_ROWE_76':
            fail(where, '52-byte R.O.W.E. PC storage requires PKMN_STORAGE_ROWE_76')
        if any(config.get(name) is not None for name in PC_BOX_SEGMENT_FIELDS):
            fail(where, '52-byte R.O.W.E. PC storage must be contiguous and cannot declare extra segments')
        if mons + count * slots * stride > size:
            fail(where, 'PC box dimensions and offsets must fit inside pokemon_storage_size')
        if shift or any(config.get(name) is not None for name in PC_SPECIES_FIELDS):
            fail(where, '52-byte R.O.W.E. PC storage must omit vanilla Gen 3 ROM species tables and revision shift')
        return

    # CFRU 58-byte compressed PC storage (supports 1..4 non-contiguous EWRAM segments).
    if layout_name not in ('PKMN_STORAGE_CFRU', 'PKMN_STORAGE_CFRU_UNVERIFIED'):
        fail(where, '58-byte compressed PC storage requires PKMN_STORAGE_CFRU or PKMN_STORAGE_CFRU_UNVERIFIED')
    if window != 4:
        fail(where, '58-byte compressed PC storage requires a fixed EWRAM base (pokemon_storage_aslr_range == 4)')
    if shift or any(config.get(name) is not None for name in PC_SPECIES_FIELDS):
        fail(where, '58-byte compressed PC storage must omit vanilla Gen 3 ROM species tables and revision shift')

    extra_segments = []
    saw_empty = False
    prev_start = 0
    for idx, (start_field, addr_field) in enumerate(PC_BOX_SEGMENT_PAIRS, start=1):
        seg_start = config.get(start_field)
        seg_addr = config.get(addr_field)
        if (seg_start is None) != (seg_addr is None):
            fail(where, f'{start_field} and {addr_field} must be declared together')
        if seg_start is None:
            saw_empty = True
            continue
        if saw_empty:
            fail(where, f'PC box segment {idx} cannot be declared after an omitted segment')
        if seg_start <= prev_start or seg_start >= count:
            fail(where, f'{start_field} must be strictly increasing within 1..{count - 1}')
        if seg_addr % 4:
            fail(where, f'{addr_field} must be 4-byte aligned')
        extra_segments.append((idx, seg_start, seg_addr))
        prev_start = seg_start

    seg0_boxes = extra_segments[0][1] if extra_segments else count
    if mons + seg0_boxes * slots * stride > size:
        fail(where, 'PC box segment 0 dimensions and offsets must fit inside pokemon_storage_size')

    spans = [('segment 0', base, base + size)]
    box_bytes = slots * stride
    for pos, (idx, seg_start, seg_addr) in enumerate(extra_segments):
        next_start = extra_segments[pos + 1][1] if pos + 1 < len(extra_segments) else count
        seg_bytes = (next_start - seg_start) * box_bytes
        if seg_addr + seg_bytes > EWRAM_BASE + EWRAM_SIZE:
            fail(where, f'PC box segment {idx} (0x{seg_addr:08X} + {seg_bytes} bytes) runs past the end of EWRAM')
        spans.append((f'segment {idx}', seg_addr, seg_addr + seg_bytes))
    for i, (label_a, start_a, end_a) in enumerate(spans):
        for label_b, start_b, end_b in spans[i + 1:]:
            if start_a < end_b and start_b < end_a:
                fail(where, f'PC box {label_a} and {label_b} overlap in EWRAM')


def check_battle_ui(where, config):
    ui_shift = config.get('battle_ui_rev1_rom_shift') or 0
    if not ui_shift:
        return
    if config.game_id != 'GAME_FIRERED':
        fail(where, 'battle_ui_rev1_rom_shift is only supported for FireRed')
    if ui_shift % 2:
        fail(where, 'battle_ui_rev1_rom_shift must be even (Thumb alignment)')
    required = ('action_selection_func_ptr', 'handle_input_choose_action_func_ptr',
                'handle_input_choose_move_func_ptr')
    if any(config.get(name) is None for name in required):
        fail(where, 'battle_ui_rev1_rom_shift requires declared Battle UI callback pointers')
    for name in BATTLE_UI_ROM_PTR_FIELDS:
        ptr = config.get(name)
        if ptr is None:
            continue
        shifted = (ptr & ~1) + ui_shift
        if not in_region(shifted, 'rom') or not in_region(shifted + 1, 'rom'):
            fail(where, f'{name} and its revision shift must fit inside ROM')


def check_quirks(where, config):
    get = config.get
    text = {name: value.text for name, value in config.values.items() if name in QUIRK_FIELDS}
    captured = [name for name in text if name.startswith('battle_type_flags_')]
    if (text.get('battle_state_model') == 'BATTLE_STATE_CFRU_CAPTURED') != bool(captured):
        fail(where, 'BATTLE_STATE_CFRU_CAPTURED and battle_type_flags_* must be declared together')
    family = text.get('live_battler_family', 'LIVE_BATTLER_FAMILY_NONE')
    kinds = get('live_battler_wild_single') or get('live_battler_trainer_single')
    if (family != 'LIVE_BATTLER_FAMILY_NONE') != bool(kinds):
        fail(where, 'live_battler_family needs live_battler_wild_single and/or live_battler_trainer_single, '
                    'and the reverse')
    missing = [name for name in NEW_BS_QUIRKS if get(name) is None]
    if family == 'LIVE_BATTLER_FAMILY_CFRU':
        if missing or get('new_bs_ptr_offset') is None:
            fail(where, 'LIVE_BATTLER_FAMILY_CFRU needs pointers.cfruNewBattleStruct and quirks '
                        + ', '.join(NEW_BS_QUIRKS))
        if get('new_bs_gem_used_mask') > 0xFF:
            fail(where, 'new_bs_gem_used_mask must fit one byte')
    elif len(missing) != len(NEW_BS_QUIRKS):
        fail(where, 'new_bs_* quirks are only read by LIVE_BATTLER_FAMILY_CFRU')


BAG_POCKETS = {'items': 'BAG_POCKET_ITEMS', 'keyItems': 'BAG_POCKET_KEY_ITEMS',
               'pokeBalls': 'BAG_POCKET_POKE_BALLS', 'tmsHms': 'BAG_POCKET_TMS_HMS',
               'berries': 'BAG_POCKET_BERRIES'}
BAG_MAX_SLOTS_PER_POCKET = 64       # pokemon_structs.h
SAVE_BLOCK2_HEADER_BYTES = 0x12     # name, gender, trainer IDs and play time
POKEDEX_MAX_BYTES = 160             # DUALDEX_POKEDEX_MAX_BYTES
TRAINER_KEYS = ('encryptionKey', 'money', 'flags', 'firstBadgeFlag')
POKEDEX_KEYS = ('entries', 'bytes', 'owned', 'seen', 'seenMirror1', 'seenMirror2', 'nationalMagic',
                'nationalMagicValue', 'nationalFlag', 'vars', 'nationalVar', 'nationalVarValue')


def parse_save_data(where, raw, config):
    """`saveData` section -> {SaveDataLayout member: number}.

    `trainerCard` is required; `bag` and `pokedex` are optional and stay closed when absent.
    `encryptionKey`, `owned`, `seen` and `nationalMagic` are SaveBlock2-relative, every other offset
    is SaveBlock1-relative. Flags and vars are given as the game's own IDs (0x840, 0x404E).
    """
    sizes = {1: config.get('save_block1_size'), 2: config.get('save_block2_size')}
    if None in (config.get('save_block1_ptr_gba_address'), config.get('save_block2_ptr_gba_address'),
                *sizes.values()):
        fail(where, 'needs pointers.saveBlock1 and pointers.saveBlock2, each with at and size')
    if sizes[2] < SAVE_BLOCK2_HEADER_BYTES:
        fail(where, 'pointers.saveBlock2.size is smaller than its trainer header')
    check_keys(where, raw, ('trainerCard', 'bag', 'pokedex'), ('trainerCard',))

    def span(field, block, offset, width):
        if offset + width > sizes[block] or offset > 0xFFFF:
            fail(f'{where}.{field}', f'0x{offset:X} + {width} does not fit SaveBlock{block} (0x{sizes[block]:X} bytes)')
        return offset

    def offset(section, key, block, width):
        return span(f'{section}.{key}', block, parse_int(f'{where}.{section}.{key}', raw[section][key]), width)

    trainer = raw['trainerCard']
    check_keys(f'{where}.trainerCard', trainer, TRAINER_KEYS, TRAINER_KEYS)
    flags = offset('trainerCard', 'flags', 1, 1)
    badge = int_in(f'{where}.trainerCard.firstBadgeFlag', trainer['firstBadgeFlag'], 0, 0xFFFF)
    span('trainerCard.firstBadgeFlag', 1, flags + (badge + 7) // 8, 1)
    out = {'key_offset': offset('trainerCard', 'encryptionKey', 2, 4),
           'money_offset': offset('trainerCard', 'money', 1, 4),
           'flags_offset': flags, 'first_badge_flag': badge}
    if 'bag' in raw:
        check_keys(f'{where}.bag', raw['bag'], BAG_POCKETS, BAG_POCKETS)
        for pocket, member in BAG_POCKETS.items():
            entry, label = raw['bag'][pocket], f'bag.{pocket}'
            check_keys(f'{where}.{label}', entry, ('offset', 'capacity'), ('offset', 'capacity'))
            capacity = int_in(f'{where}.{label}.capacity', entry['capacity'], 1, BAG_MAX_SLOTS_PER_POCKET)
            start = span(label, 1, parse_int(f'{where}.{label}.offset', entry['offset']), capacity * 4)
            out[f'pockets[{member}].offset'], out[f'pockets[{member}].capacity'] = start, capacity
    if 'pokedex' in raw:
        dex = raw['pokedex']
        check_keys(f'{where}.pokedex', dex, POKEDEX_KEYS, POKEDEX_KEYS)
        size = int_in(f'{where}.pokedex.bytes', dex['bytes'], 1, POKEDEX_MAX_BYTES)
        entries = int_in(f'{where}.pokedex.entries', dex['entries'], 1, size * 8)
        flag = int_in(f'{where}.pokedex.nationalFlag', dex['nationalFlag'], 0, 0xFFFF)
        var = int_in(f'{where}.pokedex.nationalVar', dex['nationalVar'], 0x4000, 0x40FF)
        variables = parse_int(f'{where}.pokedex.vars', dex['vars'])
        out.update({
            'pokedex.sb1_seen1_off': offset('pokedex', 'seenMirror1', 1, size),
            'pokedex.sb1_seen2_off': offset('pokedex', 'seenMirror2', 1, size),
            'pokedex.sb1_nat_flag_byte_off': span('pokedex.nationalFlag', 1, flags + flag // 8, 1),
            'pokedex.sb1_nat_flag_mask': 1 << flag % 8,
            'pokedex.sb1_nat_var_off': span('pokedex.nationalVar', 1, variables + (var - 0x4000) * 2, 2),
            'pokedex.nat_var_val': int_in(f'{where}.pokedex.nationalVarValue', dex['nationalVarValue'], 1, 0xFFFF),
            'pokedex.sb2_owned_off': offset('pokedex', 'owned', 2, size),
            'pokedex.sb2_seen_off': offset('pokedex', 'seen', 2, size),
            'pokedex.sb2_nat_magic_off': offset('pokedex', 'nationalMagic', 2, 1),
            'pokedex.nat_magic_val': int_in(f'{where}.pokedex.nationalMagicValue', dex['nationalMagicValue'], 1, 0xFF),
            'pokedex.dex_bytes': size, 'pokedex.max_dex_entries': entries,
        })
    return out


def check_signatures_distinct(resolved):
    hashes, titles = {}, []
    for config in resolved:
        for digest in config.sha256:
            if digest in hashes:
                fail(f'{config.id}.json', f'signature.sha256 {digest} already identifies {hashes[digest]}.json')
            hashes[digest] = config.id
        for text in config.titles:
            for other, other_text in titles:
                if other != config.id and (text in other_text or other_text in text):
                    fail(f'{config.id}.json', f'signature.headerTitle {text!r} is ambiguous with '
                                              f'{other_text!r} in {other}.json')
            titles.append((config.id, text))


def resolve_all(facts, configs):
    resolved = [resolve(facts, configs, config_id) for config_id in sorted(configs)]
    for attribute, label in (('c_symbol', 'cSymbol'), ('game_id', 'gameId')):
        seen = {}
        for config in resolved:
            key = getattr(config, attribute)
            if key in seen:
                fail(f'{config.id}.json', f'{label} {key} is already used by {seen[key]}.json')
            seen[key] = config.id
    missing = [member for member in facts.enums['GbaGameId'][1:]
               if member not in {config.game_id for config in resolved}
               and member not in PREALLOCATED_OPTIONAL_GAME_IDS]
    if missing:
        raise GamedataError('GbaGameId member(s) without a gamedata config: ' + ', '.join(missing))
    check_signatures_distinct(resolved)
    order = facts.enums['GbaGameId']
    return sorted(resolved, key=lambda config: order.index(config.game_id))


# ---------------------------------------------------------------------------------------------
# Emission
# ---------------------------------------------------------------------------------------------

def c_string(text):
    return '"' + text.replace('\\', '\\\\').replace('"', '\\"') + '"'


def save_data_symbol(config):
    return config.c_symbol.replace('CONFIG_', 'SAVE_DATA_', 1)


def save_data_text(name, number):
    return str(number) if name.endswith(('capacity', 'dex_bytes', 'max_dex_entries')) else f'0x{number:X}'


def render(facts, resolved):
    used_headers = sorted({facts.symbols[value.text][1] for config in resolved
                           for value in config.values.values() if value.text in facts.symbols})
    out = [
        '/*',
        ' * GENERATED FILE - do not edit by hand.',
        ' *',
        f' * Source of truth: the gamedata/gen3/ JSON configs (schemaVersion {SCHEMA_VERSION})',
        ' * Generator:       tools/gamedata/generate_gamedata.py',
        ' * Regenerate:      python3 tools/gamedata/generate_gamedata.py --write',
        ' * Drift check:     python3 tools/gamedata/generate_gamedata.py --check',
        ' *',
        ' * Defines one `static const GameMemoryConfig` per supported game, GAME_CONFIGS[] (indexed by',
        ' * GbaGameId, NULL for GAME_UNKNOWN) and ROM_TITLE_RULES[]. Included exactly once, by',
        ' * native/src/pokemon_reader.c. Undeclared members stay zero, which every reader treats as',
        ' * "this layout does not declare the field" (fail closed).',
        ' */',
        '#ifndef DUALDEX_GAMEDATA_CONFIGS_GEN_H',
        '#define DUALDEX_GAMEDATA_CONFIGS_GEN_H',
        '',
        '#include "pokemon_reader.h"',
    ]
    out += [f'#include "{header}"' for header in used_headers]
    for config in resolved:
        out += ['', '/*', f' * {config.c_symbol} - gamedata/gen3/{config.id}.json']
        if len(config.chain) > 1:
            out.append(' * Inherits: ' + ' -> '.join(f'{link}.json' for link in config.chain[1:]))
        out += [' *', ' * Evidence:']
        out += [f' *   - {line}' for line in config.evidence]
        if config.waivers:
            out += [' *', ' * Validation waivers (gamedata/gen3 consistency checks deliberately waived):']
            out += [f' *   - {check}: {reason}' for check, reason in sorted(config.waivers.items())]
        if config.notes:
            out += [' *', ' * Notes:']
            out += [f' *   {line}'.rstrip() for line in config.notes]
        out.append(' */')
        if config.save_data:
            out += [f'static const SaveDataLayout {save_data_symbol(config)} = {{']
            out += [f'    .{name} = {save_data_text(name, number)},'
                    for name, number in config.save_data.items()]
            out += ['};', '']
        out += [f'static const GameMemoryConfig {config.c_symbol} = {{',
                f'    .game_id = {config.game_id},',
                f'    .game_name = {c_string(config.game_name)},']
        for name, _ in facts.fields:
            if name == 'save_data' and config.save_data:
                out.append(f'    .save_data = &{save_data_symbol(config)},')
            value = config.values.get(name)
            if value is None:
                continue
            if value.note:
                out.append(f'    // {value.note}')
            out.append(f'    .{name} = {value.text},')
        out.append('};')
    out += ['', '/* Indexed by GbaGameId; GAME_UNKNOWN stays NULL. */',
            'static const GameMemoryConfig* const GAME_CONFIGS[] = {']
    out += [f'    [{config.game_id}] = &{config.c_symbol},' for config in resolved]
    out += ['};', '', '/* First match wins: hack keywords, then retail title prefixes. */',
            'typedef struct {', '    GbaGameId game_id;', '    bool prefix;       // match only at the start of the title',
            '    const char* text;', '} RomTitleRule;', '', 'static const RomTitleRule ROM_TITLE_RULES[] = {']
    for match, prefix in (('contains', 'false'), ('prefix', 'true')):
        out += [f'    {{{config.game_id}, {prefix}, {c_string(text)}}},' for config in resolved
                if config.title_match == match for text in config.titles]
    out += ['};', '', '#endif /* DUALDEX_GAMEDATA_CONFIGS_GEN_H */', '']
    return '\n'.join(out)


def generate(config_dir=CONFIG_DIR, root=REPO_ROOT):
    facts = CFacts(root)
    return render(facts, resolve_all(facts, load_config_dir(config_dir)))


def generate_record_tables(root=REPO_ROOT):
    """[(output path, text)] for the layout and encoding headers."""
    members = CFacts(root).enums['PokemonStorageLayout']
    encodings = record_layouts.load_encodings()
    layouts = record_layouts.load_layouts(encodings=encodings)
    record_layouts.check_storage_enum(layouts, members)
    return [(record_layouts.LAYOUTS_OUTPUT, record_layouts.render_layouts(layouts, members)),
            (record_layouts.TEXT_OUTPUT, record_layouts.render_text(encodings))]


def read_or_none(path):
    # Byte-for-byte: no newline translation, so a CRLF-only edit is stale too.
    try:
        return path.read_bytes()
    except OSError:
        return None


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.split('\n\n')[0])
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument('--check', action='store_true', help='fail if a generated header is stale')
    mode.add_argument('--write', action='store_true', help='regenerate the headers')
    mode.add_argument('--resolve', metavar='ID', help='print one resolved config as JSON')
    parser.add_argument('--config-dir', type=Path, default=CONFIG_DIR)
    parser.add_argument('--output', type=Path, default=OUTPUT)
    args = parser.parse_args(argv)
    try:
        if args.resolve:
            facts = CFacts(REPO_ROOT)
            configs = load_config_dir(args.config_dir)
            if args.resolve not in configs:
                raise GamedataError(f'no config {args.resolve!r}')
            resolve_all(facts, configs)   # validate the whole set, not one file in isolation
            print(json.dumps(resolve(facts, configs, args.resolve).as_json(), indent=2))
            return 0
        outputs = [(args.output, generate(args.config_dir)), *generate_record_tables()]
    except (GamedataError, OSError) as error:
        print(f'error: {error}', file=sys.stderr)
        return 2
    stale = [(path, text.encode('utf-8')) for path, text in outputs if read_or_none(path) != text.encode('utf-8')]
    if args.write:
        for path, data in stale:
            path.write_bytes(data)
            print(f'wrote {path}')
        if not stale:
            print('generated headers are already up to date')
        return 0
    for path, _ in stale:
        print(f'error: {path} is stale or hand-edited; run '
              'python3 tools/gamedata/generate_gamedata.py --write', file=sys.stderr)
    if not stale:
        print(f'{len(outputs)} generated headers are up to date')
    return 1 if stale else 0


if __name__ == '__main__':
    sys.exit(main())
