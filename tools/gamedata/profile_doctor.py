#!/usr/bin/env python3
"""Check a RAM snapshot against a ROM profile and name the offset, pointer or layout that is wrong.

    # raw dumps: 0x40000 bytes of EWRAM (0x02000000) and 0x8000 bytes of IWRAM (0x03000000)
    python3 tools/gamedata/profile_doctor.py unbound --ewram ewram.bin --iwram iwram.bin --rom hack.gba

    # a JSON state dump (see state_dump.py); its `expected` section is compared as well
    python3 tools/gamedata/profile_doctor.py --dump gamedata/fixtures/unbound_wild_battle.json

    # live: boot the ROM in a headless core and check at every `observe` of an input movie
    python3 tools/gamedata/profile_doctor.py unbound --rom hack.gba --core mgba_libretro.so --movie in.movie

Add what you can see on screen to catch offsets that point at plausible but wrong data:
`--state battle|overworld`, `--expect facts.json` with e.g. {"playerParty": [{"species": 4, "level": 5}]}.

Every line names a profile member and its address. FAIL means the snapshot contradicts the profile;
the hint says where matching data was found instead, when it was. SKIP means nothing was checked.
Passing is not a support verdict: trust flags live in the app profile and need their own evidence.

Exit status: 0 no failures, 1 at least one FAIL, 2 bad usage or unreadable input.
"""
import argparse
import ctypes
import hashlib
import json
import os
from pathlib import Path
import struct
import sys
import tempfile

import generate_gamedata as g
import profile_decoder as d
import state_dump

EWRAM_BASE, EWRAM_SIZE = d.REGIONS['ewram']
MAX_HINTS = 3
# struct BattlePokemon by entry size: level, maxHP, personality, otId (0x58 Gen III/CFRU, 0x60 expansion/R.O.W.E.).
BATTLE_MON = {0x58: (0x2A, 0x2C, 0x48, 0x54), 0x60: (0x2C, 0x2E, 0x4C, 0x58)}


class Report:
    def __init__(self, profile):
        self.profile, self.rows = profile, []

    def add(self, status, member, address, message, hint=None):
        where = self.profile.label(member) if member in self.profile.config.values else member
        self.rows.append({'status': status, 'member': where, 'address': address, 'message': message,
                          **({'hint': hint} if hint else {})})

    def failed(self):
        return [row for row in self.rows if row['status'] == 'FAIL']

    def text(self):
        out, width = [], max((len(row['member']) for row in self.rows), default=0)
        for row in self.rows:
            address = f'0x{row["address"]:08X}' if row['address'] is not None else ''
            out.append(f'  {row["status"]:<4}  {row["member"]:<{width}} {address:<10}  {row["message"]}')
            if 'hint' in row:
                out.append(f'        hint: {row["hint"]}')
        return '\n'.join(out)


# ---------------------------------------------------------------------------------------------
# Hints: where is the data that the profile expected?
# ---------------------------------------------------------------------------------------------

def find_party_runs(layout, memory):
    """[(address, length)] of consecutive valid 100-byte party records anywhere in EWRAM."""
    ewram, runs, seen = memory.regions['ewram'], [], set()
    for offset in range(0, EWRAM_SIZE - d.PARTY_BYTES + 1, 4):
        # Cheap rejection first: level, then HP bounds.
        if offset in seen or not 1 <= ewram[offset + 0x54] <= d.MAX_LEVEL:
            continue
        length = 0
        while length < 6:
            raw = ewram[offset + length * d.PARTY_BYTES:offset + (length + 1) * d.PARTY_BYTES]
            if len(raw) < d.PARTY_BYTES or d.decode_record(layout, raw)[1]:
                break
            seen.add(offset + length * d.PARTY_BYTES)
            length += 1
        if length:
            runs.append((EWRAM_BASE + offset, length))
    return sorted(runs, key=lambda run: -run[1])


def party_hint(profile, memory, base):
    raw = memory.read(base, d.PARTY_BYTES)
    others = [other.id for other in profile.layouts.values() if raw and not d.decode_record(other, raw)[1]]
    if others and profile.layout.id not in others:
        return f'slot 0 decodes with record layout {" / ".join(others)}; check fields.storage_layout'
    runs = [run for run in find_party_runs(profile.layout, memory) if run[0] != base]
    if runs:
        found = '; '.join(f'{length} valid record(s) at 0x{address:08X} (offset {address - base:+#x})'
                          for address, length in runs[:MAX_HINTS])
        return f'found {found}'
    if raw and raw[0:8] != bytes(8) and 1 <= raw[0x54] <= d.MAX_LEVEL:
        return ('no valid record anywhere in EWRAM, but the level byte here is sane: the address may be right and '
                'the record layout (gamedata/layouts/) or its encryption wrong')
    return 'no valid record anywhere in EWRAM: is a save loaded, and is this the right record layout?'


def pointer_hint(profile, memory, chain, member):
    """(member to blame, hint). A bad target means a wrong `at` when another word fits the window."""
    slots = g.POINTER_CHAINS[chain]
    base, window = profile.get(slots.get('base')), profile.get(slots.get('window'))
    if base is None or not window:
        return member, None
    found = []
    for region in ('iwram', 'ewram'):
        start, words = d.REGIONS[region][0], struct.iter_unpack('<I', memory.regions[region])
        found += [f'0x{start + 4 * i:08X} (-> 0x{value:08X})' for i, (value,) in enumerate(words)
                  if base <= value < base + window and value % 4 == 0]
    if not found:
        return member, f'no word in IWRAM or EWRAM points into 0x{base:08X}..0x{base + window - 4:08X}; check base and window'
    return slots['at'], 'words that do point into the window: ' + ', '.join(found[:MAX_HINTS])


# ---------------------------------------------------------------------------------------------
# Checks
# ---------------------------------------------------------------------------------------------

def check_rom(report, profiles, rom):
    config = report.profile.config
    digest, title = hashlib.sha256(rom).hexdigest(), rom[0xA0:0xAC].decode('ascii', 'replace').rstrip('\0 ')
    if digest in config.sha256:
        report.add('PASS', 'signature.sha256', None, 'exact build match')
    else:
        owner = [p.id for p in profiles.values() if digest in p.config.sha256]
        report.add('FAIL', 'signature.sha256', None,
                   f'this ROM is {digest}, which the profile does not list',
                   f'it identifies profile {owner[0]}' if owner else 'another build of the hack can move every address')
    if config.titles:
        # The title is only a fallback; many hacks keep their base game's.
        status = 'PASS' if config.matches_title(title) else 'WARN' if digest in config.sha256 else 'FAIL'
        report.add(status, 'signature.headerTitle', 0x080000A0,
                   f'title {title!r}, the rule is {config.title_match} {" / ".join(map(repr, config.titles))}')


def check_pointers(report, memory):
    """{chain: target} of every chain that resolved."""
    profile, targets = report.profile, {}
    for chain, slots in g.POINTER_CHAINS.items():
        target, problems = d.resolve_pointer(profile, memory, chain)
        at = profile.address(slots['at'])
        if at is None:
            continue
        if chain in ('battleStruct', 'cfruNewBattleStruct') and memory.u32(at) == 0:
            report.add('SKIP', slots['at'], at, 'NULL; only allocated during a battle')
        elif problems:
            for member, problem in problems:
                member, hint = pointer_hint(profile, memory, chain, member)
                report.add('FAIL', member, at, f'expected {problem.expected}, got {problem.actual}', hint)
        else:
            targets[chain] = target
            report.add('PASS', slots['at'], at, f'-> 0x{target:08X}')
    if 'saveBlock1' not in targets and profile.address('save_block1_ptr_gba_address') is None:
        static, _ = d.resolve_pointer(profile, memory, 'saveBlock1')
        if static is not None:
            targets['saveBlock1'] = static
            report.add('PASS', 'save_block1_base_gba_address', static, 'static SaveBlock1 (no pointer to check)')
    return targets


def check_player_party(report, memory):
    profile = report.profile
    base = profile.address('player_party_offset') or profile.address('player_party_gba_address')
    count_at = profile.address('player_party_count_offset') or profile.address('player_party_count_gba_address')
    members, problems, count = d.decode_player_party(profile, memory)
    count_member = next(m for m in ('player_party_count_offset', 'player_party_count_gba_address')
                        if profile.get(m) is not None)
    party_member = next(m for m in ('player_party_offset', 'player_party_gba_address') if profile.get(m) is not None)
    if count is None or count > 6:
        report.add('FAIL', count_member, count_at, f'expected 0..6, got {count}',
                   party_hint(profile, memory, base) if profile.layout else None)
        return members
    if profile.layout is None:
        report.add('PASS' if count else 'SKIP', count_member, count_at, f'{count} Pokemon')
        report.add('SKIP', party_member, base, f'{profile.storage_layout} has a dedicated native decoder')
        return members
    if count == 0:
        # Zero is legitimate before the first Pokemon, but not when the records say otherwise.
        raw = memory.read(base, d.PARTY_BYTES)
        if not d.decode_record(profile.layout, raw)[1]:
            report.add('FAIL', count_member, count_at, 'count is 0, but slot 0 holds a valid Pokemon')
        else:
            report.add('SKIP', party_member, base, 'party is empty in this snapshot; capture one with a Pokemon')
        return members
    bad_slots = {slot for slot, _, _ in problems}
    if len(bad_slots) == count:
        report.add('SKIP', count_member, count_at, f'reads {count}; not confirmed, no record is valid')
    elif bad_slots and min(bad_slots) + len(bad_slots) == count and all(p.field == 'pid/otId' for _, _, p in problems):
        # Valid records followed only by empty slots: the count is a suspect too.
        report.add('FAIL', count_member, count_at, f'count is {count}, but only {min(bad_slots)} slot(s) are occupied')
    else:
        report.add('PASS', count_member, count_at, f'{count} Pokemon')
    for slot, address, problem in problems[:6]:
        report.add('FAIL', party_member, address, f'slot {slot}: {problem}')
    if problems:
        report.rows[-1]['hint'] = party_hint(profile, memory, base)
    else:
        report.add('PASS', party_member, base,
                   ', '.join(f'#{mon["species"]} L{mon["level"]} {mon["nickname"]!r}' for mon in members))
    for slot, mon in enumerate(members if not problems else []):
        for key in ('nickname', 'otName'):
            if not mon[key].strip() or '?' in mon[key]:
                report.add('WARN', f'gamedata/encodings/{profile.layout.encoding_id}.json', base + slot * d.PARTY_BYTES,
                           f'slot {slot} {key} decodes to {mon[key]!r}: blank or has unmapped characters')
        if sum(mon['evs']) > 510:
            report.add('WARN', 'gamedata/layouts evs', base + slot * d.PARTY_BYTES,
                       f'slot {slot} has {sum(mon["evs"])} EVs in total; the games allow 510')
        if mon['moves'][0] == 0 and not mon['isEgg']:
            report.add('WARN', 'gamedata/layouts move1', base + slot * d.PARTY_BYTES, f'slot {slot} has no first move')
    return members


def blame_binding(profile, memory, parties, stride, pid, side, message, at):
    """(member, address, message, hint) for a battler whose party record is not where the globals say."""
    for other, base in parties.items():
        for slot in range(6):
            if pid and memory.u32(base + slot * stride) == pid:
                member = 'battler_positions_offset' if other != side else 'battler_party_indexes_offset'
                return member, profile.address(member), message, f'it is {other} party slot {slot}'
    if profile.layout and pid:
        ewram, needle = memory.regions['ewram'], pid.to_bytes(4, 'little')
        offset = ewram.find(needle)
        while offset >= 0:
            if not d.decode_record(profile.layout, ewram[offset:offset + d.PARTY_BYTES].ljust(d.PARTY_BYTES, b'\0'))[1]:
                return (f'{side}_party_offset', parties[side], message,
                        f'its party record is at 0x{EWRAM_BASE + offset:08X}')
            offset = ewram.find(needle, offset + 1)
    return 'battle_mons_offset', at, message, 'no party record has this personality; check battle_mons_offset and its size'


def check_battle(report, memory, expected_state):
    profile, get = report.profile, report.profile.get
    main, byte_offset = profile.address('main_struct_gba_address'), get('main_in_battle_byte_offset')
    in_battle = None
    if main is not None and byte_offset is not None:
        value = memory.u8(main + byte_offset)
        in_battle = None if value is None else bool(value >> get('main_in_battle_bit') & 1)
        message = f'gMain.inBattle = {in_battle}'
        if expected_state and in_battle != (expected_state == 'battle'):
            report.add('FAIL', 'main_struct_gba_address', main + byte_offset, f'{message}, but the state is {expected_state}')
        else:
            report.add('PASS' if expected_state else 'SKIP', 'main_struct_gba_address', main + byte_offset,
                       message + ('' if expected_state else ' (pass --state to check it)'))
    if not (in_battle if expected_state is None else expected_state == 'battle'):
        report.add('SKIP', 'battle globals', None, 'not in a battle; capture one to check them')
        return
    count_at, mons, size = (profile.address('battlers_count_offset'), profile.address('battle_mons_offset'),
                            get('battle_mons_size'))
    if count_at is None or mons is None or not size:
        report.add('SKIP', 'battle globals', None, 'battlers_count_offset or battle_mons_* is not declared')
        return
    count = memory.u8(count_at)
    if count not in (2, 4):
        report.add('FAIL', 'battlers_count_offset', count_at, f'expected 2 or 4, got {count}')
        count = 2
    else:
        report.add('PASS', 'battlers_count_offset', count_at, f'{count} battlers')

    def table(member, width, valid, expected):
        at = profile.address(member)
        if at is None:
            report.add('SKIP', member, None, 'not declared')
            return None
        values = [memory._number(at + width * i, width) for i in range(count)]
        report.add('PASS' if valid(values) else 'FAIL', member, at,
                   f'{values}' if valid(values) else f'expected {expected}, got {values}')
        return values if valid(values) else None

    positions = table('battler_positions_offset', 1, lambda v: sorted(v) == list(range(count)),
                      f'a permutation of 0..{count - 1}')
    slots = table('battler_party_indexes_offset', 2, lambda v: all(slot is not None and slot < 6 for slot in v),
                  'party slots 0..5')
    outcome_at = profile.address('battle_outcome_offset')
    if outcome_at is not None:
        outcome = memory.u8(outcome_at)
        report.add('PASS' if outcome <= 0x8F else 'FAIL', 'battle_outcome_offset', outcome_at, f'gBattleOutcome = {outcome}')

    level_at, max_hp_at, pid_at, otid_at = BATTLE_MON.get(size, (0x2C, 0x2E, None, None))
    pid_at = get('battle_mons_personality_offset') or pid_at
    stages_at, mask = get('battle_mons_stat_stages_offset'), 0x7FF if profile.layout is None else 0xFFFF
    limit = profile.layout.species_count if profile.layout else 2000
    stride = d.PARTY_BYTES if profile.layout else 76
    parties = {side: profile.address(f'{side}_party_offset') or profile.address(f'{side}_party_gba_address')
               for side in ('player', 'enemy')}
    for battler in range(count):
        at = mons + battler * size
        raw = memory.read(at, size)
        if raw is None:
            report.add('FAIL', 'battle_mons_offset', at, f'battler {battler} is not readable')
            continue
        u16 = lambda offset: struct.unpack_from('<H', raw, offset)[0]
        problems, hp = [], u16(get('battle_mons_hp_offset') or 0x28)
        if not 0 < (u16(0) & mask) < limit:
            problems.append(f'species +0x00 is {u16(0) & mask}')
        if not 1 <= raw[level_at] <= d.MAX_LEVEL:
            problems.append(f'level +0x{level_at:02X} is {raw[level_at]}')
        if not 1 <= u16(max_hp_at) <= d.MAX_HP or hp > u16(max_hp_at):
            problems.append(f'hp/maxHp is {hp}/{u16(max_hp_at)}')
        # Byte 0 is a third type, not an HP stage, on some builds.
        if stages_at is not None and any(stage > 12 for stage in raw[stages_at + 1:stages_at + 8]):
            problems.append(f'stat stages +0x{stages_at:02X} are {list(raw[stages_at + 1:stages_at + 8])}')
        if not problems and positions and slots and pid_at is not None:
            pid, side, slot = memory.u32(at + pid_at), 'enemy' if positions[battler] & 1 else 'player', slots[battler]
            party = parties[side] + slot * stride
            if memory.u32(party) != pid:
                message = (f'battler {battler} is 0x{pid:08X} (personality +0x{pid_at:02X}), but {side} party slot '
                           f'{slot} at 0x{party:08X} holds 0x{memory.u32(party) or 0:08X}')
                report.add('FAIL', *blame_binding(profile, memory, parties, stride, pid, side, message, at))
                continue
            if memory.u16(party + stride - 14) != hp:      # hp is 14 bytes before the end of either party record
                report.add('WARN', 'battle_mons_hp_offset', at, f'battler {battler} reads {hp} HP, but its party record '
                           f'has {memory.u16(party + stride - 14)}: normal only while damage is being applied')
        report.add('FAIL' if problems else 'PASS', 'battle_mons_offset', at,
                   f'battler {battler}: ' + ('; '.join(problems) if problems else
                                             f'#{u16(0) & mask} L{raw[level_at]} {hp}/{u16(max_hp_at)} HP'))


def check_save(report, memory, targets):
    """Location and save data. Returns the decoded sections."""
    profile, decoded = report.profile, {}
    sb1, sb2 = targets.get('saveBlock1'), targets.get('saveBlock2')
    location = d.decode_location(profile, memory, sb1)
    if location is None:
        report.add('SKIP', 'save_block1_location_offset', None, 'no SaveBlock1 to read')
    else:
        problems = d.location_problems(profile, location)
        at = sb1 + profile.get('save_block1_location_offset')
        report.add('FAIL' if problems else 'PASS', 'save_block1_location_offset', at,
                   '; '.join(map(str, problems)) or 'map {mapGroup}.{mapNum} at ({x}, {y})'.format(**location))
        decoded['location'] = location
    save = profile.raw.get('saveData')
    if not save:
        report.add('SKIP', 'saveData', None, 'not declared; trainer card, bag and Pokedex stay closed')
    elif sb1 is None or sb2 is None:
        report.add('SKIP', 'saveData', None, 'SaveBlock1 or SaveBlock2 did not resolve')
    else:
        for section, decode in (('trainerCard', d.decode_trainer_card), ('bag', d.decode_bag),
                                ('pokedex', d.decode_pokedex)):
            if section not in save:
                report.add('SKIP', f'saveData.{section}', None, 'not declared')
                continue
            decoded[section], problems = decode(profile, memory, sb1, sb2)
            for member, problem in problems[:MAX_HINTS]:
                report.add('FAIL', member, None, str(problem))
            if not problems:
                report.add('PASS', f'saveData.{section}', None, 'all invariants hold')
    return decoded


def check_storage(report, memory, targets):
    profile, base = report.profile, targets.get('pokemonStorage')
    if base is None or profile.get('pc_box_count') is None:
        return
    current_at = base + profile.get('pc_box_current_offset')
    current, boxes = memory.u8(current_at), profile.get('pc_box_count')
    if current >= boxes:
        report.add('FAIL', 'pc_box_current_offset', current_at, f'expected a box 0..{boxes - 1}, got {current}')
        return
    report.add('PASS', 'pc_box_current_offset', current_at, f'current box {current}')
    mons_at, stride = base + profile.get('pc_box_mons_offset'), profile.get('pc_box_mon_stride')
    if profile.layout is None or stride != d.RECORD_BYTES:
        report.add('SKIP', 'pc_box_mons_offset', mons_at, f'{stride}-byte box records have a dedicated native decoder')
        return
    found, bad = 0, []
    for index in range(boxes * profile.get('pc_box_slots')):
        raw = memory.read(mons_at + index * stride, stride)
        problems = d.decode_record(profile.layout, raw, party=False)[1]
        if not problems:
            found += 1
        elif problems[0].field != 'pid/otId':
            bad.append((index, problems[0]))
    if bad:
        index, problem = bad[0]
        report.add('FAIL', 'pc_box_mons_offset', mons_at + index * stride,
                   f'{len(bad)} of {found + len(bad)} stored records are invalid; first: box '
                   f'{index // profile.get("pc_box_slots")} slot {index % profile.get("pc_box_slots")}: {problem}')
    else:
        report.add('PASS' if found else 'SKIP', 'pc_box_mons_offset', mons_at, f'{found} valid stored records')


def check_expected(report, expected, decoded):
    """Field-by-field comparison with known facts; only the keys that are given are compared."""
    profile = report.profile
    base = profile.address('player_party_offset') or profile.address('player_party_gba_address') or 0

    def walk(path, want, got, member, address):
        if isinstance(want, dict) and isinstance(got, dict):
            for key, value in want.items():
                where = member
                if path.startswith('playerParty[') and profile.layout:
                    where = d.mon_field_location(profile.layout, key)
                walk(f'{path}.{key}', value, got.get(key), where, address)
        elif path == 'playerParty' and isinstance(want, list) and isinstance(got, list):
            if len(want) != len(got):
                report.add('FAIL', 'player_party_count_offset', profile.address('player_party_count_offset'),
                           f'expected {len(want)} Pokemon, decoded {len(got)}')
            for slot, (one, other) in enumerate(zip(want, got)):
                walk(f'{path}[{slot}]', one, other, member, base + slot * d.PARTY_BYTES)
        elif want != got:
            if (isinstance(want, list) and isinstance(got, list) and len(want) == len(got) and
                    path.startswith('playerParty[') and profile.layout):
                index = next(i for i in range(len(want)) if want[i] != got[i])
                member = d.mon_field_location(profile.layout, path.rsplit('.', 1)[1], index)
            report.add('FAIL', member, address, f'{path}: expected {want}, got {got}')

    failures = len(report.failed())
    compared = [section for section in expected if section in decoded and expected[section] is not None]
    for section in compared:
        members = {'playerParty': 'player_party_offset', 'location': 'save_block1_location_offset'}
        walk(section, expected[section], decoded[section], members.get(section, f'saveData.{section}'), None)
    if compared and len(report.failed()) == failures:
        report.add('PASS', 'expected values', None, 'match: ' + ', '.join(compared))
    skipped = [section for section in expected if section not in compared and expected[section] is not None]
    if skipped:
        report.add('SKIP', 'expected values', None, 'not compared here: ' + ', '.join(skipped))


def diagnose(profiles, profile_id, memory, *, rom=None, state=None, expected=None):
    report = Report(profiles[profile_id])
    if rom is not None:
        check_rom(report, profiles, rom)
    targets = check_pointers(report, memory)
    failures = len(report.failed())
    decoded = {'playerParty': check_player_party(report, memory)}
    if report.profile.layout is None or len(report.failed()) > failures:
        del decoded['playerParty']      # nothing decoded, or already reported as broken
    check_battle(report, memory, state)
    decoded.update(check_save(report, memory, targets))
    check_storage(report, memory, targets)
    if expected:
        check_expected(report, expected, decoded)
    return report


# ---------------------------------------------------------------------------------------------
# Input
# ---------------------------------------------------------------------------------------------

def capture_live(args, rom):
    """[(label, Memory)] at every `observe` of the movie, using tools/rom-evidence/rom_observe.py."""
    sys.path.insert(0, str(g.REPO_ROOT / 'tools' / 'rom-evidence'))
    import rom_observe
    commands = rom_observe.parse_movie(args.movie.read_text(encoding='ascii'))
    with tempfile.TemporaryDirectory(prefix='dualdex-doctor-') as temp:
        staged = Path(temp) / 'local.gba'
        staged.write_bytes(rom)
        session = rom_observe.Session.open(args.library.resolve(), args.core.resolve(), staged)
        try:
            if args.battery_save:       # a copy: the core must never write to the original
                battery = Path(temp) / 'cartridge.sav'
                battery.write_bytes(args.battery_save.read_bytes())
                load = session.host.libretro_host_load_save_ram
                load.argtypes, load.restype = [ctypes.c_char_p], ctypes.c_bool
                if not load(os.fsencode(battery)):
                    raise ValueError('the core rejected --battery-save')
            dumps = rom_observe.capture_boot(session, commands, 0, Path(temp) / 'doctor.state')
        finally:
            session.close()
    return [(label, d.Memory(**dump)) for label, dump in dumps.items()]


def save_raw(directory, label, memory):
    """Raw RAM holds save data and must stay out of the repository."""
    directory = directory.resolve()
    if directory.is_relative_to(g.REPO_ROOT):
        raise ValueError('--save-raw must point outside the repository: raw captures are never committed')
    directory.mkdir(parents=True, exist_ok=True)
    for name, data in memory.regions.items():
        (directory / f'{label}.{name}.bin').write_bytes(data)


def parse_args(argv):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('profile', nargs='?', help='gamedata/gen3 config id (optional with --dump)')
    parser.add_argument('--ewram', type=Path)
    parser.add_argument('--iwram', type=Path)
    parser.add_argument('--dump', type=Path, help='JSON state dump')
    parser.add_argument('--rom', type=Path, help='also check the ROM signature')
    parser.add_argument('--core', type=Path, help='libretro core, for a live snapshot')
    parser.add_argument('--movie', type=Path, help='input movie, for a live snapshot')
    parser.add_argument('--battery-save', type=Path, help='.sav to start a live snapshot from (copied, never written)')
    parser.add_argument('--library', type=Path, help='probe host library (tools/vanilla-runtime-probe/build.sh)',
                        default=g.REPO_ROOT / 'tools/vanilla-runtime-probe/build/probe_host.so')
    parser.add_argument('--save-raw', type=Path, metavar='DIR', help='keep the live RAM as <label>.<region>.bin')
    parser.add_argument('--state', choices=('battle', 'overworld'), help='what the snapshot shows')
    parser.add_argument('--expect', type=Path, help='JSON with known values to compare')
    parser.add_argument('--json', action='store_true', help='machine-readable report')
    args = parser.parse_args(argv)
    raw, live = bool(args.ewram or args.iwram), bool(args.core or args.movie)
    if raw + live + bool(args.dump) != 1:
        parser.error('give exactly one input: --ewram with --iwram, --dump, or --rom with --core and --movie')
    if raw and not (args.ewram and args.iwram):
        parser.error('--ewram and --iwram go together')
    if live and not (args.core and args.movie and args.rom):
        parser.error('a live snapshot needs --rom, --core and --movie')
    if (args.save_raw or args.battery_save) and not live:
        parser.error('--save-raw and --battery-save only apply to a live snapshot')
    if not args.dump and not args.profile:
        parser.error('name the profile to check against')
    return args


def main(argv=None):
    args = parse_args(argv)
    try:
        profiles = d.load_profiles()
        rom = args.rom.read_bytes() if args.rom else None
        expected = json.loads(args.expect.read_text(encoding='utf-8')) if args.expect else {}
        profile_id = args.profile
        if args.dump:
            dump = state_dump.load(args.dump)
            profile_id = profile_id or dump['profile']
            snapshots = [(dump['id'], state_dump.memory_of(dump))]
            lifecycle = dump.get('expected', {}).get('battle', {}).get('lifecycle')
            args.state = args.state or {'active': 'battle', 'inactive': 'overworld'}.get(lifecycle)
            expected = {**dump.get('expected', {}), **expected}
        if profile_id not in profiles:
            raise ValueError(f'unknown profile {profile_id!r}; known: {", ".join(profiles)}')
        if args.ewram:
            snapshots = [(args.ewram.name, d.Memory(args.ewram.read_bytes(), args.iwram.read_bytes()))]
        elif args.core:
            snapshots = capture_live(args, rom)
            if args.save_raw:
                for label, memory in snapshots:
                    save_raw(args.save_raw, label, memory)
        reports = [(label, diagnose(profiles, profile_id, memory, rom=rom, state=args.state, expected=expected))
                   for label, memory in snapshots]
    except (OSError, ValueError, UnicodeError) as error:
        print(f'error: {error}', file=sys.stderr)
        return 2
    failures = sum(len(report.failed()) for _, report in reports)
    if args.json:
        print(json.dumps({'profile': profile_id, 'failures': failures,
                          'snapshots': [{'label': label, 'checks': report.rows} for label, report in reports]}, indent=2))
        return 1 if failures else 0
    config = profiles[profile_id].config
    for label, report in reports:
        print(f'{profile_id} ({config.game_name}, {" <- ".join(config.chain)}) against {label}')
        print(report.text())
    print(f'{failures} failure(s)')
    return 1 if failures else 0


if __name__ == '__main__':
    sys.exit(main())
