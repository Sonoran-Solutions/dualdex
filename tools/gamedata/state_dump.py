#!/usr/bin/env python3
"""JSON state dumps: RAM snapshots replayed through the production decoder with exact expected output.

    python3 tools/gamedata/state_dump.py --check                     # CI: every gamedata/fixtures/*.json
    python3 tools/gamedata/state_dump.py --write [fixture.json ...]  # rebuild regions and expected
    python3 tools/gamedata/state_dump.py --from-capture unbound --ewram e.bin --iwram i.bin --id unbound_doubles

--check and --write need the replay tool that `./ci.sh fixture-test` builds from
native/tests/state_dump_replay.c (it runs native/src/pokemon_reader.c and prints JSON).

Fixture file (gamedata/fixtures/<id>.json)::

    {
      "schemaVersion": 1, "id": "...", "profile": "<gamedata/gen3 id>",
      "description": "what this snapshot proves",
      "scenario": {...},       # synthetic input, see build_regions(); absent for sanitized captures
      "regions": {"ewram": {"0x24284": "<hex>"}, "iwram": {...}},     # every other byte is zero
      "expected": {...}        # exact output of the production decoder
    }

`regions` is derived from `scenario`. `expected` is frozen from the production decoder by --write, so
review its diff like code. test_state_dumps.py separately checks it against the scenario's own values
and against the Python reference decoder.

Never commit a raw capture. --from-capture keeps only the ranges the profile reads, replaces names
and trainer IDs, and re-derives personalities; look at the result before committing it anyway.
"""
import argparse
import json
from pathlib import Path
import re
import struct
import subprocess
import sys
import tempfile

import generate_gamedata as g
import profile_decoder as d
import record_layouts as rl

FIXTURE_DIR = g.REPO_ROOT / 'gamedata' / 'fixtures'
REPLAY = g.REPO_ROOT / 'native' / 'build' / 'state_dump_replay'
KEYS = {'schemaVersion', 'id', 'profile', 'description', 'scenario', 'regions', 'expected'}
SCENARIO_KEYS = {'saveBlock1', 'saveBlock2', 'pokemonStorage', 'playerParty', 'playerPartyCount', 'enemyParty',
                 'enemyPartyCount', 'battle', 'location', 'trainerCard', 'bag', 'pokedex', 'pcBox', 'patches'}
MON_KEYS = {'pid', 'tid', 'sid', 'nickname', 'otName', 'species', 'heldItem', 'experience', 'friendship', 'isEgg',
            'abilityNum', 'gigantamaxFactor', 'hiddenNatureModifier', 'shinyModifier', 'moves', 'pp', 'ppBonuses',
            'ivs', 'evs', 'level', 'status', 'hp', 'maxHp', 'stats', 'plaintext'}
ROW = 16


def load(path):
    where = path.name
    dump = rl.load_json(path)
    g.check_keys(where, dump, KEYS, ('schemaVersion', 'id', 'profile', 'description', 'regions'))
    if dump['schemaVersion'] != 1:
        g.fail(where, 'schemaVersion must be 1')
    if dump['id'] != path.stem:
        g.fail(where, f'id must equal the file stem {path.stem!r}')
    return dump


def memory_of(dump):
    data = {name: bytearray(size) for name, (_, size) in d.REGIONS.items()}
    g.check_keys(f'{dump["id"]}: regions', dump['regions'], data)
    for name, rows in dump['regions'].items():
        for key, text in rows.items():
            offset = g.parse_int(f'{dump["id"]}: regions.{name}', key)
            if not isinstance(text, str) or not re.fullmatch(r'([0-9a-f]{2})+', text):
                g.fail(f'{dump["id"]}: regions.{name}.{key}', 'must be lowercase hex bytes')
            row = bytes.fromhex(text)
            if offset + len(row) > len(data[name]):
                g.fail(f'{dump["id"]}: regions.{name}.{key}', 'runs past the end of the region')
            data[name][offset:offset + len(row)] = row
    return d.Memory(**data)


def regions_of(memory):
    """Sparse form of a snapshot: 16-byte rows that hold anything but zero."""
    return {name: {f'0x{offset:05X}': data[offset:offset + ROW].hex()
                   for offset in range(0, len(data), ROW) if any(data[offset:offset + ROW])}
            for name, data in memory.regions.items()}


# ---------------------------------------------------------------------------------------------
# Synthetic scenarios
# ---------------------------------------------------------------------------------------------

def encode_record(layout, mon, party=True):
    """Inverse of profile_decoder.decode_record. Unset fields are zero."""
    g.check_keys('Pokemon', mon, MON_KEYS, ('pid', 'species'))
    plaintext = mon.get('plaintext', False)
    if plaintext and not layout.plaintext_when_checksum_zero:
        raise ValueError(f'layout {layout.id} has no plaintext records')
    raw = bytearray(d.RECORD_BYTES)
    otid = mon.get('tid', 0) | mon.get('sid', 0) << 16
    struct.pack_into('<II', raw, 0, mon['pid'], otid)
    raw[d.NICKNAME] = d.encode_text(layout.glyphs, mon.get('nickname', ''), 10)
    raw[d.OT_NAME] = d.encode_text(layout.glyphs, mon.get('otName', ''), 7)
    raw[0x12:0x14] = 2, 2       # English, hasSpecies
    values = {name: mon.get(name, 0) for name in ('species', 'heldItem', 'experience', 'friendship', 'isEgg',
                                                 'abilityNum', 'gigantamaxFactor', 'hiddenNatureModifier',
                                                 'shinyModifier')}
    values['ppBonuses'] = sum(bonus << 2 * i for i, bonus in enumerate(mon.get('ppBonuses', [])))
    for prefix in ('moves', 'pp'):
        values.update({f'{prefix.rstrip("s")}{i + 1}': value for i, value in enumerate(mon.get(prefix, []))})
    for suffix, key in (('Iv', 'ivs'), ('Ev', 'evs')):
        values.update(zip((stat + suffix for stat in rl.STATS), mon.get(key, [])))
    blocks = {'record': raw, **{name: bytearray(12) for name in d.SUBSTRUCTS}}
    for name, value in values.items():
        if name in layout.fields:
            layout.fields[name].write(blocks, int(value))
        elif value:
            raise ValueError(f'layout {layout.id} has no {name}')
    order = d.ORDERS[0] if plaintext else d.ORDERS[mon['pid'] % 24]
    plain = b''.join(bytes(next(blocks[s] for s in d.SUBSTRUCTS if s[0].upper() == letter)) for letter in order)
    if not plaintext:
        struct.pack_into('<H', raw, d.CHECKSUM, d.checksum(plain))
    raw[d.SUBSTRUCT_START:] = plain if plaintext else d.crypt(plain, mon['pid'] ^ otid)
    if not party:
        return bytes(raw)
    return bytes(raw) + struct.pack(d.PARTY_STATS, mon.get('status', 0), mon['level'], 0xFF, mon['hp'], mon['maxHp'],
                                    *mon['stats'])


def build_regions(profile, scenario):
    """Write a scenario at the addresses the profile declares.

    playerParty/enemyParty/pcBox take records (MON_KEYS); battle takes {typeFlags, outcome, absentFlags,
    battlers: [{position, partySlot}]}; saveBlock1/saveBlock2/pokemonStorage choose where the pointers
    lead; `patches` ({"ewram:0x24284": "ff"}) breaks things on purpose, last.
    """
    g.check_keys(profile.id, scenario, SCENARIO_KEYS)
    data = {name: bytearray(size) for name, (_, size) in d.REGIONS.items()}

    def write(address, raw):
        for name, (base, length) in d.REGIONS.items():
            if base <= address and address + len(raw) <= base + length:
                data[name][address - base:address - base + len(raw)] = raw
                return
        raise ValueError(f'0x{address:08X} is outside EWRAM/IWRAM')

    def number(address, value, width):
        write(address, value.to_bytes(width, 'little'))

    blocks = {}
    for chain in ('saveBlock1', 'saveBlock2', 'saveBlock3', 'pokemonStorage'):
        slots = g.POINTER_CHAINS[chain]
        at, base = profile.address(slots['at']), profile.get(slots.get('base'))
        blocks[chain] = g.parse_int(chain, scenario[chain]) if chain in scenario else base
        if at is not None and blocks[chain] is not None:
            number(at, blocks[chain], 4)

    records = {}
    for side in ('player', 'enemy'):
        party = scenario.get(f'{side}Party', [])
        base = profile.address(f'{side}_party_offset') or profile.address(f'{side}_party_gba_address')
        count_at = (profile.address(f'{side}_party_count_offset')
                    or profile.address(f'{side}_party_count_gba_address'))
        records[side] = [encode_record(profile.layout, mon) for mon in party]
        for slot, raw in enumerate(records[side]):
            write(base + slot * d.PARTY_BYTES, raw)
        if count_at is not None:
            number(count_at, scenario.get(f'{side}PartyCount', len(party)), 1)

    if 'battle' in scenario:
        build_battle(profile, scenario, records, write, number)
    if 'location' in scenario:
        location = scenario['location']
        sb1 = blocks['saveBlock1']
        write(sb1 + profile.get('save_block1_pos_offset'), struct.pack('<hh', location['x'], location['y']))
        write(sb1 + profile.get('save_block1_location_offset'),
              struct.pack('<bbbbhh', location['mapGroup'], location['mapNum'], location['warpId'], 0,
                          location['warpX'], location['warpY']))
        write(sb1 + profile.get('save_block1_escape_warp_offset'),
              struct.pack('<bb', location['escapeMapGroup'], location['escapeMapNum']))
    if 'trainerCard' in scenario:
        build_save_data(profile, scenario, blocks, write, number)
    for slot, mon in scenario.get('pcBox', {}).items():
        write(blocks['pokemonStorage'] + profile.get('pc_box_mons_offset') + int(slot) * d.RECORD_BYTES,
              encode_record(profile.layout, mon, party=False))
    for where, text in scenario.get('patches', {}).items():
        region, offset = where.split(':')
        write(d.REGIONS[region][0] + int(offset, 16), bytes.fromhex(text))
    return regions_of(d.Memory(**data))


def build_battle(profile, scenario, records, write, number):
    battle, get = scenario['battle'], profile.get
    g.check_keys('battle', battle, ('typeFlags', 'outcome', 'absentFlags', 'battlers'), ('typeFlags', 'battlers'))
    size = get('battle_mons_size')
    number(profile.address('main_struct_gba_address') + get('main_in_battle_byte_offset'),
           1 << get('main_in_battle_bit'), 1)
    number(profile.address('battlers_count_offset'), len(battle['battlers']), 1)
    number(profile.address('battle_type_flags_offset'), g.parse_int('typeFlags', battle['typeFlags']), 4)
    number(profile.address('battle_outcome_offset'), battle.get('outcome', 0), 1)
    if profile.address('absent_battler_flags_offset') is not None:
        number(profile.address('absent_battler_flags_offset'), battle.get('absentFlags', 0), 1)
    wide = size != 0x58
    level_at, max_hp_at, pid_at, otid_at = (0x2C, 0x2E, 0x4C, 0x58) if wide else (0x2A, 0x2C, 0x48, 0x54)
    for index, battler in enumerate(battle['battlers']):
        side = 'enemy' if battler['position'] & 1 else 'player'
        mon, raw = scenario[f'{side}Party'][battler['partySlot']], records[side][battler['partySlot']]
        number(profile.address('battler_positions_offset') + index, battler['position'], 1)
        number(profile.address('battler_party_indexes_offset') + 2 * index, battler['partySlot'], 2)
        entry = bytearray(size)
        struct.pack_into('<10H', entry, 0, mon['species'], *mon['stats'], *(mon['moves'] + [0] * 4)[:4])
        entry[0x18:0x20] = [6] * 8
        struct.pack_into('<H', entry, get('battle_mons_hp_offset'), mon['hp'])
        entry[level_at] = mon['level']
        struct.pack_into('<HH', entry, max_hp_at, mon['maxHp'], mon.get('heldItem', 0))
        entry[pid_at:pid_at + 4], entry[otid_at:otid_at + 4] = raw[0:4], raw[4:8]
        write(profile.address('battle_mons_offset') + index * size, entry)


def build_save_data(profile, scenario, blocks, write, number):
    save, card = profile.raw['saveData'], scenario['trainerCard']
    sb1, sb2, glyphs = blocks['saveBlock1'], blocks['saveBlock2'], profile.layout.glyphs
    offset = {key: g.parse_int(key, value) for key, value in save['trainerCard'].items()}
    key = g.parse_int('encryptionKey', card['encryptionKey'])
    write(sb2, d.encode_text(glyphs, card['playerName'], 8) + bytes([card['gender'], 0]) +
          struct.pack('<HHHBB', card['trainerId'], card['secretId'], *card['playTime']))
    number(sb2 + offset['encryptionKey'], key, 4)
    number(sb1 + offset['money'], card['money'] ^ key, 4)
    flags = {offset['firstBadgeFlag'] + badge - 1 for badge in card['badges']}
    if 'bag' in scenario:
        for pocket, spec in save['bag'].items():
            # Empty slots are encrypted too: item 0, quantity 0 ^ key.
            slots = scenario['bag'].get(pocket, []) + [[0, 0]] * spec['capacity']
            for index, (item, quantity) in enumerate(slots[:spec['capacity']]):
                write(sb1 + g.parse_int(pocket, spec['offset']) + 4 * index,
                      struct.pack('<HH', item, quantity ^ key & 0xFFFF))
    if 'pokedex' in scenario:
        dex, spec = scenario['pokedex'], {k: g.parse_int(k, v) for k, v in save['pokedex'].items()}
        bits = lambda numbers: sum(1 << n - 1 for n in set(numbers)).to_bytes(spec['bytes'], 'little')
        write(sb2 + spec['owned'], bits(dex['caught']))
        for address in (sb2 + spec['seen'], sb1 + spec['seenMirror1'], sb1 + spec['seenMirror2']):
            write(address, bits(dex['seen']))
        if dex['nationalDex']:
            number(sb2 + spec['nationalMagic'], spec['nationalMagicValue'], 1)
            number(sb1 + spec['vars'] + 2 * (spec['nationalVar'] - 0x4000), spec['nationalVarValue'], 2)
            flags.add(spec['nationalFlag'])
    for byte in {flag // 8 for flag in flags}:
        number(sb1 + offset['flags'] + byte, sum(1 << flag % 8 for flag in flags if flag // 8 == byte), 1)


# ---------------------------------------------------------------------------------------------
# Sanitized captures
# ---------------------------------------------------------------------------------------------

def sanitize_record(layout, raw, index):
    """The same Pokemon owned by nobody: new names, OT 12345/54321, and a personality that keeps every
    property the decoder derives from it (substructure order, nature, parity, shiny verdict)."""
    mon, problems = d.decode_record(layout, raw, party=len(raw) == d.PARTY_BYTES)
    if problems:
        return None
    pid, otid = struct.unpack_from('<II', raw)
    order_and_nature, new_otid = pid % 600, 12345 | 54321 << 16        # 600 = lcm(24, 25, 2)
    shiny = lambda p, o: (p >> 16) ^ (p & 0xFFFF) ^ (o >> 16) ^ (o & 0xFFFF)
    limit = max(layout.shiny) if layout.shiny else 0
    want = min(shiny(pid, otid), limit)
    new_pid = next((p for p in range(order_and_nature or 600, 1 << 32, 600)
                    if min(shiny(p, new_otid), limit) == want))
    plain_record = layout.plaintext_when_checksum_zero and raw[d.CHECKSUM:d.CHECKSUM + 2] == b'\0\0'
    out = bytearray(raw)
    struct.pack_into('<II', out, 0, new_pid, new_otid)
    out[d.NICKNAME] = d.encode_text(layout.glyphs, f'MON{index}', 10)
    out[d.OT_NAME] = d.encode_text(layout.glyphs, 'TESTER', 7)
    if not plain_record:
        body = slice(d.SUBSTRUCT_START, d.RECORD_BYTES)
        out[body] = d.crypt(d.crypt(raw[body], pid ^ otid), new_pid ^ new_otid)
    return bytes(out)


def regions_from_capture(profile, memory):
    """Only what the party, battle and location readers use, without the player's identity."""
    if profile.layout is None:
        raise ValueError(f'{profile.storage_layout} records have no sanitizer; build a synthetic fixture instead')
    get, address = profile.get, profile.address
    data = {name: bytearray(size) for name, (_, size) in d.REGIONS.items()}

    def write(at, raw):
        name = 'ewram' if at < d.IWRAM else 'iwram'
        data[name][at - d.REGIONS[name][0]:at - d.REGIONS[name][0] + len(raw)] = raw

    def keep(at, size):
        raw = None if at is None else memory.read(at, size)
        if raw is not None:
            write(at, raw)

    identity = {}
    for side in ('player', 'enemy'):
        base = address(f'{side}_party_offset') or address(f'{side}_party_gba_address')
        keep(address(f'{side}_party_count_offset') or address(f'{side}_party_count_gba_address'), 1)
        for slot in range(6):
            raw = memory.read(base + slot * d.PARTY_BYTES, d.PARTY_BYTES)
            clean = raw and sanitize_record(profile.layout, raw, slot + 1)
            if clean:
                write(base + slot * d.PARTY_BYTES, clean)
                identity[raw[:8]] = clean[:8]
    if address('main_struct_gba_address') is not None:
        keep(address('main_struct_gba_address') + get('main_in_battle_byte_offset'), 1)
    for member, size in (('battlers_count_offset', 1), ('battle_type_flags_offset', 4), ('battle_outcome_offset', 1),
                         ('battler_positions_offset', 4), ('battler_party_indexes_offset', 8),
                         ('absent_battler_flags_offset', 1)):
        keep(address(member), size)
    size, mons = get('battle_mons_size'), address('battle_mons_offset')
    if mons is not None and size in (0x58, 0x60):
        pid_at, otid_at = (0x48, 0x54) if size == 0x58 else (0x4C, 0x58)
        for battler in range(4):
            raw = bytearray(memory.read(mons + battler * size, size))
            new = identity.get(bytes(raw[pid_at:pid_at + 4] + raw[otid_at:otid_at + 4]))
            if new is None:
                continue        # stale entry, or a Pokemon this fixture does not contain
            raw[0x30:0x43] = bytes(0x13)      # nickname, otName
            raw[pid_at:pid_at + 4], raw[otid_at:otid_at + 4] = new[:4], new[4:]
            write(mons + battler * size, raw)
    keep(address('pokemon_storage_ptr_gba_address'), 4)
    sb1, problems = d.resolve_pointer(profile, memory, 'saveBlock1')
    if sb1 is not None and not problems and get('save_block1_location_offset') is not None:
        keep(address('save_block1_ptr_gba_address'), 4)
        for member, length in (('pos', 4), ('location', 8), ('escape_warp', 8)):
            keep(sb1 + get(f'save_block1_{member}_offset'), length)
    return regions_of(d.Memory(**data))


# ---------------------------------------------------------------------------------------------
# Replay and files
# ---------------------------------------------------------------------------------------------

def game_ids():
    return {name: index for index, name in enumerate(g.CFacts().enums['GbaGameId'])}


def replay(profile, memory, tool=REPLAY):
    """Output of the production C decoder for one snapshot."""
    if not tool.is_file():
        raise ValueError(f'{tool} is missing; build it with ./ci.sh fixture-test')
    with tempfile.TemporaryDirectory(prefix='dualdex-replay-') as temp:
        for name, data in memory.regions.items():
            (Path(temp) / f'{name}.bin').write_bytes(data)
        result = subprocess.run([str(tool), str(game_ids()[profile.config.game_id]), f'{temp}/ewram.bin',
                                 f'{temp}/iwram.bin'], capture_output=True, text=True, timeout=30)
    if result.returncode:
        raise ValueError(f'{tool.name} failed ({result.returncode}): {result.stderr.strip()}')
    return json.loads(result.stdout)


def differences(want, got, path='expected'):
    if isinstance(want, dict) and isinstance(got, dict):
        for key in [*want, *(key for key in got if key not in want)]:
            yield from differences(want.get(key, '<absent>'), got.get(key, '<absent>'), f'{path}.{key}')
    elif isinstance(want, list) and isinstance(got, list) and len(want) == len(got):
        for index, pair in enumerate(zip(want, got)):
            yield from differences(*pair, f'{path}[{index}]')
    elif want != got:
        yield f'{path}: fixture has {json.dumps(want)}, decoder returned {json.dumps(got)}'


def render(value, indent=0):
    """JSON with short containers on one line, so records stay reviewable."""
    flat = json.dumps(value, ensure_ascii=False)
    if not isinstance(value, (dict, list)) or len(flat) + indent <= 116:
        return flat
    pad, brackets = ' ' * (indent + 2), '{}' if isinstance(value, dict) else '[]'
    items = ([f'{json.dumps(key)}: {render(item, indent + 2)}' for key, item in value.items()]
             if isinstance(value, dict) else [render(item, indent + 2) for item in value])
    return brackets[0] + '\n' + ',\n'.join(pad + item for item in items) + '\n' + ' ' * indent + brackets[1]


def check(path, profiles, tool=REPLAY):
    """[message] for one fixture; empty when it replays exactly."""
    dump = load(path)
    profile = profiles[dump['profile']]
    messages = []
    if 'scenario' in dump and build_regions(profile, dump['scenario']) != dump['regions']:
        messages.append('regions differ from what scenario builds; run --write and review the diff')
    if 'expected' not in dump:
        return messages + ['has no expected output; run --write']
    return messages + list(differences(dump['expected'], replay(profile, memory_of(dump), tool)))


def write(path, dump, profiles, tool=REPLAY):
    profile = profiles[dump['profile']]
    if 'scenario' in dump:
        dump['regions'] = build_regions(profile, dump['scenario'])
    dump['expected'] = replay(profile, memory_of(dump), tool)
    order = ('schemaVersion', 'id', 'profile', 'description', 'scenario', 'regions', 'expected')
    path.write_text(render({key: dump[key] for key in order if key in dump}) + '\n', encoding='utf-8')


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument('--check', action='store_true')
    mode.add_argument('--write', action='store_true')
    mode.add_argument('--from-capture', metavar='PROFILE')
    parser.add_argument('fixtures', nargs='*', type=Path, help='default: gamedata/fixtures/*.json')
    parser.add_argument('--ewram', type=Path)
    parser.add_argument('--iwram', type=Path)
    parser.add_argument('--id', help='file stem of the new fixture')
    parser.add_argument('--description', default='Sanitized capture; describe the on-screen state here.')
    parser.add_argument('--replay', type=Path, default=REPLAY, help='replay tool (default: %(default)s)')
    args = parser.parse_args(argv)
    try:
        profiles = d.load_profiles()
        if args.from_capture:
            if not (args.ewram and args.iwram and args.id and args.from_capture in profiles):
                parser.error('--from-capture PROFILE needs a known profile, --ewram, --iwram and --id')
            path = FIXTURE_DIR / f'{args.id}.json'
            if path.exists():
                parser.error(f'{path} already exists')
            memory = d.Memory(args.ewram.read_bytes(), args.iwram.read_bytes())
            write(path, {'schemaVersion': 1, 'id': args.id, 'profile': args.from_capture,
                         'description': args.description,
                         'regions': regions_from_capture(profiles[args.from_capture], memory)}, profiles, args.replay)
            print(f'wrote {path}')
            return 0
        paths = args.fixtures or sorted(FIXTURE_DIR.glob('*.json'))
        if not paths:
            raise ValueError(f'no fixtures in {FIXTURE_DIR}')
        failed = 0
        for path in paths:
            if args.write:
                dump = rl.load_json(path)
                dump.setdefault('regions', {})
                write(path, dump, profiles, args.replay)
                print(f'wrote {path}')
                continue
            messages = check(path, profiles, args.replay)
            failed += bool(messages)
            for message in messages:
                print(f'FAIL {path.stem}: {message}', file=sys.stderr)
    except (OSError, ValueError, KeyError) as error:
        print(f'error: {type(error).__name__}: {error}', file=sys.stderr)
        return 2
    if args.check:
        print(f'{len(paths) - failed} of {len(paths)} state dumps replay exactly')
    return 1 if failed else 0


if __name__ == '__main__':
    sys.exit(main())
