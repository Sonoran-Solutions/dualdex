#!/usr/bin/env python3
"""Reference decoder for ROM profiles: reads a RAM snapshot through gamedata/ in plain Python.

Written against the profile schema, not against native/src/pokemon_reader.c, so that the diagnostic
CLI (profile_doctor.py) and the state-dump fixtures (state_dump.py) can check the production reader
instead of repeating it. Production behaviour is still defined by the C reader.

Covers the player party, player location, trainer card, bag and Pokedex. Battle resolution (enemy
party, active battlers) is build-specific and is only exercised through the C reader.
"""
import struct

import generate_gamedata as g
import record_layouts as rl

REGIONS = {'ewram': (0x02000000, 0x40000), 'iwram': (0x03000000, 0x8000)}
EWRAM, IWRAM = REGIONS['ewram'][0], REGIONS['iwram'][0]
RECORD_BYTES, PARTY_BYTES = 80, 100
SUBSTRUCTS = ('growth', 'attacks', 'evs', 'misc')
# Position of growth, attacks, evs, misc for each pid % 24 (pret GetSubstruct).
ORDERS = ('GAEM GAME GEAM GEMA GMAE GMEA AGEM AGME AEGM AEMG AMGE AMEG '
          'EGAM EGMA EAGM EAMG EMGA EMAG MGAE MGEA MAGE MAEG MEGA MEAG').split()
NATURES = ('Hardy Lonely Brave Adamant Naughty Bold Docile Relaxed Impish Lax Timid Hasty Serious '
           'Jolly Naive Modest Mild Quiet Bashful Rash Calm Gentle Sassy Careful Quirky').split()
NICKNAME, OT_NAME = slice(0x08, 0x12), slice(0x14, 0x1B)
CHECKSUM, SUBSTRUCT_START = 0x1C, 0x20
MAX_LEVEL, MAX_HP = 100, 2000
PARTY_STATS = '<IBBHHHHHHH'         # status, level, mail, hp, maxHp, atk, def, spe, spa, spd at 0x50


class Profile:
    """One gamedata/gen3 config with inheritance resolved, plus its record layout."""

    def __init__(self, config, layouts):
        self.config, self.id, self.layouts = config, config.id, layouts
        self.raw = config.raw
        storage = config.values.get('storage_layout')
        self.storage_layout = storage.text if storage else 'PKMN_STORAGE_VANILLA_GEN3'
        self.layout = layouts.get(self.storage_layout)      # None: dedicated native decoder

    def get(self, member):
        """The numeric value of a GameMemoryConfig member, or None when undeclared."""
        return self.config.get(member)

    def address(self, member):
        """Like get(), as an absolute address: `*_offset` globals are EWRAM-relative."""
        value = self.get(member)
        return None if value is None else value if value >= EWRAM else EWRAM + value

    def label(self, member):
        """Where to edit this member in gamedata/gen3/<id>.json (or a base)."""
        return g.member_label(member)


def load_profiles(config_dir=g.CONFIG_DIR):
    facts, layouts = g.CFacts(), rl.load_layouts()
    configs = g.load_config_dir(config_dir)
    return {config.id: Profile(config, layouts) for config in g.resolve_all(facts, configs)}


class Memory:
    """An EWRAM + IWRAM snapshot addressed like the GBA bus."""

    def __init__(self, ewram, iwram):
        self.regions = {'ewram': bytes(ewram), 'iwram': bytes(iwram)}
        for name, data in self.regions.items():
            if len(data) != REGIONS[name][1]:
                raise ValueError(f'{name} must be exactly 0x{REGIONS[name][1]:X} bytes, got 0x{len(data):X}')

    def read(self, address, size):
        """`size` bytes, or None when the range is not wholly inside one region."""
        for name, (base, length) in REGIONS.items():
            if base <= address and address + size <= base + length:
                return self.regions[name][address - base:address - base + size]
        return None

    def _number(self, address, size):
        data = self.read(address, size)
        return None if data is None else int.from_bytes(data, 'little')

    def u8(self, address):
        return self._number(address, 1)

    def u16(self, address):
        return self._number(address, 2)

    def u32(self, address):
        return self._number(address, 4)


# ---------------------------------------------------------------------------------------------
# Text and Pokemon records
# ---------------------------------------------------------------------------------------------

def decode_text(glyphs, raw):
    out = []
    for code in raw:
        if glyphs[code] is None:
            break
        out.append(glyphs[code])
    return ''.join(out)


def encode_text(glyphs, text, size):
    """Inverse of decode_text for single-character glyphs, padded with the terminator."""
    codes = {glyph: code for code, glyph in reversed(list(enumerate(glyphs)))}
    if len(text) > size or any(char not in codes for char in text):
        raise ValueError(f'{text!r} cannot be written in {size} bytes of this encoding')
    return bytes(codes[char] for char in text).ljust(size, bytes([glyphs.index(None)]))


class Problem:
    """One broken invariant of a record: where in the record, what was expected, what was read."""

    def __init__(self, field, where, expected, actual):
        self.field, self.where, self.expected, self.actual = field, where, expected, actual

    def __str__(self):
        return f'{self.field} ({self.where}): expected {self.expected}, got {self.actual}'


def checksum(plain):
    return sum(struct.unpack('<24H', plain)) & 0xFFFF


def crypt(data, key):
    return struct.pack('<12I', *(word ^ key for word in struct.unpack('<12I', data)))


def decode_record(layout, raw, party=True):
    """(decoded dict or None, [Problem]). Values are returned whenever the container is readable."""
    pid, otid = struct.unpack_from('<II', raw)
    if pid == 0 and otid == 0:
        return None, [Problem('pid/otId', 'record+0x00', 'a Pokemon', 'an empty slot')]
    problems = []
    stored = struct.unpack_from('<H', raw, CHECKSUM)[0]
    body = raw[SUBSTRUCT_START:RECORD_BYTES]
    if layout.plaintext_when_checksum_zero and stored == 0:
        plain, order = body, ORDERS[0]
    else:
        plain, order = crypt(body, pid ^ otid), ORDERS[pid % 24]
        if checksum(plain) != stored:
            problems.append(Problem('checksum', f'record+0x{CHECKSUM:02X}', f'0x{checksum(plain):04X} (calculated)',
                                    f'0x{stored:04X}'))
    mon = {}
    if party:
        status, level, _, hp, max_hp, *stats = struct.unpack_from(PARTY_STATS, raw, RECORD_BYTES)
        if not 1 <= level <= MAX_LEVEL:
            problems.append(Problem('level', 'record+0x54', f'1..{MAX_LEVEL}', level))
        if not 1 <= max_hp <= MAX_HP:
            problems.append(Problem('maxHp', 'record+0x58', f'1..{MAX_HP}', max_hp))
        elif hp > max_hp:
            problems.append(Problem('hp', 'record+0x56', f'at most maxHp {max_hp}', hp))
        mon = {'level': level, 'status': status, 'hp': hp, 'maxHp': max_hp, 'stats': stats}
    if any(p.field == 'checksum' for p in problems):
        return None, problems

    blocks = {'record': raw}
    for name in SUBSTRUCTS:
        start = order.index(name[0].upper()) * 12
        blocks[name] = plain[start:start + 12]
    field = {name: spec.read(blocks) for name, spec in layout.fields.items()}
    if not 0 < field['species'] < layout.species_count:
        problems.append(Problem('species', str(layout.fields['species']), f'1..{layout.species_count - 1}',
                                field['species']))
    tid, sid = otid & 0xFFFF, otid >> 16
    nature = pid % 25
    shiny_value = tid ^ sid ^ (pid >> 16) ^ (pid & 0xFFFF)
    shiny = 'unknown'
    if layout.shiny and shiny_value < layout.shiny[0]:
        shiny = 'yes'
    elif layout.shiny and shiny_value >= layout.shiny[1]:
        shiny = 'no'
    if field.get('shinyModifier') and shiny != 'unknown':
        shiny = 'no' if shiny == 'yes' else 'yes'
    ability = field.get('abilityNum')
    if layout.ability_rule == 'hiddenFlagOrPidParity':
        ability = 2 if ability else pid & 1
    return {
        'pid': pid, 'tid': tid, 'sid': sid,
        'nickname': decode_text(layout.glyphs, raw[NICKNAME]), 'otName': decode_text(layout.glyphs, raw[OT_NAME]),
        'species': field['species'], 'heldItem': field['heldItem'], 'experience': field['experience'],
        'friendship': field['friendship'], 'isEgg': bool(field['isEgg']),
        'nature': NATURES[nature],
        'effectiveNature': NATURES[mint] if (mint := nature ^ field.get('hiddenNatureModifier', 0)) < 25 else None,
        'abilitySlot': ability, 'gigantamaxFactor': bool(field.get('gigantamaxFactor', 0)), 'shiny': shiny,
        'moves': [field[f'move{i}'] for i in range(1, 5)], 'pp': [field[f'pp{i}'] for i in range(1, 5)],
        'ppBonuses': [field['ppBonuses'] >> 2 * i & 3 for i in range(4)],
        'ivs': [field[f'{stat}Iv'] for stat in rl.STATS], 'evs': [field[f'{stat}Ev'] for stat in rl.STATS],
        **mon,
    }, problems


def mon_field_location(layout, key, index=None):
    """The layout field(s) behind one key of a decoded record, for diffs."""
    names = {'moves': f'move{(index or 0) + 1}', 'pp': f'pp{(index or 0) + 1}', 'abilitySlot': 'abilityNum',
             'ivs': f'{rl.STATS[index or 0]}Iv', 'evs': f'{rl.STATS[index or 0]}Ev',
             'effectiveNature': 'hiddenNatureModifier'}
    spec = layout.fields.get(names.get(key, key))
    if spec:
        return f'gamedata/layouts {names.get(key, key)}: {spec}'
    fixed = {'pid': 0x00, 'nature': 0x00, 'shiny': 0x00, 'tid': 0x04, 'sid': 0x06, 'nickname': 0x08, 'otName': 0x14,
             'status': 0x50, 'level': 0x54, 'hp': 0x56, 'maxHp': 0x58, 'stats': 0x5A + 2 * (index or 0)}
    return f'record+0x{fixed[key]:02X}' if key in fixed else 'not declared by this layout'


# ---------------------------------------------------------------------------------------------
# Snapshot sections. Each returns the decoded value, or None when an invariant does not hold.
# ---------------------------------------------------------------------------------------------

def resolve_pointer(profile, memory, chain):
    """(target or None, [(member, Problem)]) for one `pointers` chain. No target, no problem: undeclared."""
    slots = g.POINTER_CHAINS[chain]
    at = profile.address(slots['at'])
    if at is None:      # a block at a fixed address (Ruby/Sapphire), or not declared at all
        return profile.get(slots.get('base')), []
    member = slots['at']
    where = f'0x{at:08X}'
    target = memory.u32(at)
    if target is None:
        return None, [(member, Problem(chain, where, 'a readable EWRAM/IWRAM address', 'unmapped'))]
    problem = lambda which, expected: (target, [(which, Problem(chain, where, expected, f'0x{target:08X}'))])
    base = profile.get(slots.get('base'))
    window = profile.get(slots.get('window'))
    size = profile.get(slots.get('size')) or 4
    if target == 0:
        return None, [(member, Problem(chain, where, 'a pointer', 'NULL (is a save loaded yet?)'))]
    if target % 4:
        return problem(member, 'a 4-byte aligned pointer')
    if not EWRAM <= target < EWRAM + REGIONS['ewram'][1]:
        return problem(member, 'a pointer into EWRAM')
    if base is not None and window and not base <= target < base + window:
        return problem(slots['base'], f'0x{base:08X}..0x{base + window - 4:08X}')
    if target + size > EWRAM + REGIONS['ewram'][1]:
        return problem(slots['size'], f'0x{size:X} bytes before the end of EWRAM')
    return target, []


def decode_player_party(profile, memory):
    """(members, [(slot, address, Problem)], count) from the declared static party."""
    base = profile.address('player_party_offset') or profile.address('player_party_gba_address')
    count_at = profile.address('player_party_count_offset') or profile.address('player_party_count_gba_address')
    count = memory.u8(count_at) if count_at is not None else None
    members, problems = [], []
    if base is None or count is None or count > 6 or profile.layout is None:
        return members, problems, count
    for slot in range(count):
        address = base + slot * PARTY_BYTES
        raw = memory.read(address, PARTY_BYTES)
        if raw is None:
            problems.append((slot, address, Problem('record', 'party', 'readable memory', 'unmapped')))
            continue
        mon, found = decode_record(profile.layout, raw)
        problems += [(slot, address, problem) for problem in found]
        if mon and not found:
            members.append(mon)
    return members, problems, count


def signed(value, bits):
    return value - (1 << bits) if value >> (bits - 1) else value


def decode_location(profile, memory, save_block1):
    offsets = [profile.get(f'save_block1_{name}_offset') for name in ('pos', 'location', 'escape_warp')]
    if save_block1 is None or None in offsets:
        return None
    pos, location, escape = (memory.read(save_block1 + offset, 8) for offset in offsets)
    if None in (pos, location, escape):
        return None
    group, number, warp, _, warp_x, warp_y = struct.unpack('<bbbbhh', location)
    x, y = struct.unpack_from('<hh', pos)
    # The CFRU map groups carry no indoor/outdoor meaning.
    outdoors_known = profile.layout is None or 'cfru' not in profile.layout.chain
    return {'mapGroup': group, 'mapNum': number, 'warpId': warp, 'warpX': warp_x, 'warpY': warp_y, 'x': x, 'y': y,
            'escapeMapGroup': signed(escape[0], 8), 'escapeMapNum': signed(escape[1], 8),
            'isIndoors': outdoors_known and group != 0}


def location_problems(profile, location):
    max_group = profile.get('location_max_map_group') or 35
    return [Problem(name, 'WarpData', f'0..{limit}', location[name])
            for name, limit in (('mapGroup', max_group), ('mapNum', 130)) if not 0 <= location[name] <= limit]


def decode_trainer_card(profile, memory, sb1, sb2):
    """(card, [(saveData path or member, Problem)])."""
    save = profile.raw['saveData']['trainerCard']
    offset = {key: g.parse_int(key, value) for key, value in save.items()}
    header = memory.read(sb2, 0x12)
    name = header[:8]
    glyphs = profile.layout.glyphs
    gender, tid, sid = header[8], *struct.unpack_from('<HH', header, 10)
    hours, minutes, seconds = struct.unpack_from('<HBB', header, 14)
    money = memory.u32(sb1 + offset['money']) ^ memory.u32(sb2 + offset['encryptionKey'])
    badges = []
    for index in range(8):
        flag = offset['firstBadgeFlag'] + index
        if memory.u8(sb1 + offset['flags'] + flag // 8) >> flag % 8 & 1:
            badges.append(index + 1)
    problems = []
    if glyphs.index(None) not in name:
        problems.append(('pointers.saveBlock2.at', Problem('playerName', 'saveBlock2+0x00',
                                                           'a 0xFF terminator within 8 bytes', name.hex())))
    elif not decode_text(glyphs, name).strip(' '):
        problems.append(('pointers.saveBlock2.at', Problem('playerName', 'saveBlock2+0x00', 'a name', 'blank')))
    for field, at, value, limit in (('gender', 0x08, gender, 1), ('playMinutes', 0x10, minutes, 59),
                                    ('playSeconds', 0x11, seconds, 59)):
        if value > limit:
            problems.append(('pointers.saveBlock2.at', Problem(field, f'saveBlock2+0x{at:02X}', f'0..{limit}', value)))
    if money > 999999:
        problems.append(('saveData.trainerCard.money / encryptionKey',
                         Problem('money', f'saveBlock1+0x{offset["money"]:X} ^ saveBlock2+0x{offset["encryptionKey"]:X}',
                                 '0..999999', money)))
    return {'playerName': decode_text(glyphs, name), 'gender': gender, 'trainerId': tid, 'secretId': sid,
            'money': money, 'playTime': [hours, minutes, seconds], 'badges': badges}, problems


def decode_bag(profile, memory, sb1, sb2):
    save = profile.raw['saveData']
    key = memory.u16(sb2 + g.parse_int('encryptionKey', save['trainerCard']['encryptionKey']))
    bag, problems = {}, []
    for pocket in g.BAG_POCKETS:
        start = g.parse_int(pocket, save['bag'][pocket]['offset'])
        bag[pocket] = []
        for index in range(g.parse_int(pocket, save['bag'][pocket]['capacity'])):
            item = memory.u16(sb1 + start + 4 * index)
            if item == 0:
                continue
            quantity = memory.u16(sb1 + start + 4 * index + 2) ^ key
            if item > 0x178 or not 1 <= quantity <= 999:
                problems.append((f'saveData.bag.{pocket}', Problem(
                    f'{pocket}[{index}]', f'saveBlock1+0x{start + 4 * index:X}', 'item 1..376, quantity 1..999',
                    f'item {item}, quantity {quantity}')))
            bag[pocket].append([item, quantity])
    return bag, problems


def dex_numbers(bits, entries):
    return [number + 1 for number in range(entries) if bits[number // 8] >> number % 8 & 1]


def decode_pokedex(profile, memory, sb1, sb2):
    raw = {key: g.parse_int(key, value) for key, value in profile.raw['saveData']['pokedex'].items()}
    flags = g.parse_int('flags', profile.raw['saveData']['trainerCard']['flags'])
    size, entries = raw['bytes'], raw['entries']
    owned, seen = memory.read(sb2 + raw['owned'], size), memory.read(sb2 + raw['seen'], size)
    problems = []
    for key in ('seenMirror1', 'seenMirror2'):
        mirror = memory.read(sb1 + raw[key], size)
        if mirror != seen:
            byte = next(i for i in range(size) if mirror[i] != seen[i])
            problems.append((f'saveData.pokedex.{key}', Problem(
                key, f'saveBlock1+0x{raw[key] + byte:X}', f'0x{seen[byte]:02X} (saveBlock2 seen byte {byte})',
                f'0x{mirror[byte]:02X}')))
    stray = [number for number in dex_numbers(owned, size * 8) if not seen[(number - 1) // 8] >> (number - 1) % 8 & 1]
    if stray:
        problems.append(('saveData.pokedex.owned', Problem('owned', f'saveBlock2+0x{raw["owned"]:X}',
                                                           'only species that are also seen', f'#{stray[0]} not seen')))
    flag = raw['nationalFlag']
    unlocked = (memory.u8(sb2 + raw['nationalMagic']) == raw['nationalMagicValue'] and
                memory.u8(sb1 + flags + flag // 8) >> flag % 8 & 1 == 1 and
                memory.u16(sb1 + raw['vars'] + 2 * (raw['nationalVar'] - 0x4000)) == raw['nationalVarValue'])
    return {'entries': entries, 'nationalDex': unlocked, 'seen': dex_numbers(seen, entries),
            'caught': dex_numbers(owned, entries)}, problems
