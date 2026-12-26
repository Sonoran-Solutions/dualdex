#!/usr/bin/env python3
"""Fixture and diagnostic tests that need no C build (state_dump.py --check replays the C decoder)."""
import contextlib
import copy
import io
import json
from pathlib import Path
import struct
import tempfile
import unittest

import generate_gamedata as g
import profile_decoder as d
import profile_doctor
import state_dump

PROFILES = d.load_profiles()
FIXTURES = {path.stem: state_dump.load(path) for path in sorted(state_dump.FIXTURE_DIR.glob('*.json'))}
# Scenario keys that decode to something else, checked separately or by the reference decoder.
RAW_ONLY = {'abilityNum', 'hiddenNatureModifier', 'shinyModifier', 'plaintext'}


def rejected(name):
    return name.startswith('reject_')


class FixtureTest(unittest.TestCase):
    def test_regions_are_what_the_scenario_builds(self):
        self.assertTrue(FIXTURES)
        for name, dump in FIXTURES.items():
            with self.subTest(fixture=name):
                self.assertEqual(dump['regions'], state_dump.build_regions(PROFILES[dump['profile']], dump['scenario']))

    def test_expected_output_repeats_the_scenario(self):
        # Keeps `--write` honest: a decoder bug cannot be frozen as the expected output.
        for name, dump in FIXTURES.items():
            if rejected(name):
                continue
            scenario, expected = dump['scenario'], dump['expected']
            for party in ('playerParty', 'enemyParty'):
                self.assertEqual(len(scenario.get(party, [])), len(expected[party]), name)
                for want, got in zip(scenario.get(party, []), expected[party]):
                    for key in want.keys() - RAW_ONLY:
                        with self.subTest(fixture=name, party=party, key=key):
                            self.assertEqual(want[key], got[key])
            for key, value in scenario.get('location', {}).items():
                self.assertEqual(value, expected['location'][key], f'{name} {key}')
            for section in ('trainerCard', 'bag', 'pokedex'):
                for key, value in scenario.get(section, {}).items():
                    if key != 'encryptionKey':
                        self.assertEqual(value, expected[section][key], f'{name} {section}.{key}')
            for slot, mon in scenario.get('pcBox', {}).items():
                self.assertEqual(mon['species'], expected['pcBox']['slots'][slot]['species'], name)
            if 'battle' in scenario:
                self.assertEqual('active', expected['battle']['lifecycle'], name)
                for side in ('player', 'opponent'):
                    self.assertIsNotNone(expected['liveBattlers'][side], f'{name} {side}')

    def test_reference_decoder_agrees_with_the_production_decoder(self):
        for name, dump in FIXTURES.items():
            profile, memory, expected = PROFILES[dump['profile']], state_dump.memory_of(dump), dump['expected']
            members, problems, _ = d.decode_player_party(profile, memory)
            self.assertEqual(expected['playerParty'], [] if problems else members, name)
            sb1, sb1_problems = d.resolve_pointer(profile, memory, 'saveBlock1')
            location = None if sb1_problems else d.decode_location(profile, memory, sb1)
            self.assertEqual(expected['location'], location, name)
            if expected['trainerCard']:
                sb2, _ = d.resolve_pointer(profile, memory, 'saveBlock2')
                for section, decode in (('trainerCard', d.decode_trainer_card), ('bag', d.decode_bag),
                                        ('pokedex', d.decode_pokedex)):
                    self.assertEqual((expected[section], []), decode(profile, memory, sb1, sb2), f'{name} {section}')

    def test_rejection_fixtures_publish_nothing(self):
        self.assertEqual([], FIXTURES['reject_bad_checksum']['expected']['playerParty'])
        self.assertEqual([], FIXTURES['reject_party_count']['expected']['playerParty'])
        self.assertIsNone(FIXTURES['reject_stale_save_pointer']['expected']['location'])

    def test_records_survive_every_substructure_order(self):
        for layout in PROFILES['emerald'].layouts.values():
            for pid in range(600, 625):
                mon = {'pid': pid, 'tid': 7, 'species': 25, 'experience': 1234567, 'moves': [1, 2, 3, 4], 'pp': [5, 6, 7, 8],
                       'ivs': [1, 2, 3, 4, 5, 31], 'evs': [6, 5, 4, 3, 2, 255], 'level': 50, 'hp': 1, 'maxHp': 2,
                       'stats': [3, 4, 5, 6, 7]}
                got, problems = d.decode_record(layout, state_dump.encode_record(layout, mon))
                self.assertEqual([], problems)
                self.assertEqual(mon, {key: got[key] for key in mon})


class CaptureTest(unittest.TestCase):
    def test_sanitized_capture_keeps_the_battle_but_not_the_player(self):
        for name in ('unbound_wild_battle', 'emerald_wild_battle', 'emerald_imperium_trainer_battle'):
            dump, profile = FIXTURES[name], PROFILES[FIXTURES[name]['profile']]
            scenario = copy.deepcopy(dump['scenario'])
            for index, mon in enumerate(scenario['playerParty'] + scenario['enemyParty']):
                mon.update(pid=mon['pid'] % 600 + 600 * (1000 + index), tid=4242, sid=777, otName='OWNER',
                           nickname=f'SECRET{index}')
            private = {'id': name, 'regions': state_dump.build_regions(profile, scenario)}
            memory = state_dump.memory_of(private)
            regions = state_dump.regions_from_capture(profile, memory)
            clean = state_dump.memory_of({'id': name, 'regions': regions})
            before, _, _ = d.decode_player_party(profile, memory)
            after, problems, _ = d.decode_player_party(profile, clean)
            self.assertEqual([], problems)
            for old, new in zip(before, after, strict=True):
                changed = {key for key in old if old[key] != new[key]}
                self.assertLessEqual(changed, {'pid', 'tid', 'sid', 'nickname', 'otName'}, name)
                self.assertIn('nickname', changed)
            report = profile_doctor.diagnose(PROFILES, profile.id, clean, state='battle')
            # SaveBlock2 (name, play time, money) is dropped on purpose.
            self.assertEqual([], [row for row in report.failed() if 'saveBlock2' not in row['member']], name)
            for old in before:      # no trace of the original identity
                self.assertNotIn(struct.pack('<IHH', old['pid'], old['tid'], old['sid']), clean.regions['ewram'])
                self.assertNotIn(d.encode_text(profile.layout.glyphs, old['nickname'], 10), clean.regions['ewram'])


class DoctorTest(unittest.TestCase):
    def diagnose(self, fixture, *, move=None, layout=None, **options):
        """Failures after moving profile members or layout fields away from where the fixture's data is."""
        dump = FIXTURES[fixture]
        profiles = dict(PROFILES)
        profile = profiles[dump['profile']] = copy.deepcopy(profiles[dump['profile']])
        for member, delta in (move or {}).items():
            profile.config.values[member].number += delta
        for name, delta in (layout or {}).items():
            profile.layout.fields[name].offset += delta
        state = 'battle' if 'battle' in dump['scenario'] else 'overworld'
        report = profile_doctor.diagnose(profiles, profile.id, state_dump.memory_of(dump), state=state,
                                         **{'expected': dump['expected'], **options})
        return report.failed()

    def test_correct_profiles_pass_on_every_fixture(self):
        for name in FIXTURES:
            if not rejected(name):
                with self.subTest(fixture=name):
                    self.assertEqual([], self.diagnose(name))

    def test_each_wrong_offset_is_named(self):
        for fixture, member, delta, label, hint in (
            ('firered_save_data', 'player_party_offset', 4, 'fields.player_party_offset', '0x02024284 (offset -0x4)'),
            ('firered_save_data', 'player_party_offset', 100, 'fields.player_party_offset', '0x02024284 (offset -0x64)'),
            ('firered_save_data', 'player_party_count_offset', -1, 'fields.player_party_count_offset', None),
            ('firered_save_data', 'save_block1_ptr_gba_address', 4, 'pointers.saveBlock1.at', '0x03005008'),
            ('firered_save_data', 'save_block1_base_gba_address', 0x1000, 'pointers.saveBlock1.base', 'check base and window'),
            ('firered_save_data', 'pokemon_storage_ptr_gba_address', 8, 'pointers.pokemonStorage.at', '0x03005010'),
            ('firered_save_data', 'pc_box_mons_offset', 4, 'fields.pc_box_mons_offset', None),
            ('emerald_wild_battle', 'main_struct_gba_address', 4, 'fields.main_struct_gba_address', None),
            ('emerald_wild_battle', 'battlers_count_offset', 1, 'fields.battlers_count_offset', None),
            ('emerald_wild_battle', 'battler_positions_offset', 1, 'fields.battler_positions_offset', None),
            ('emerald_wild_battle', 'battle_mons_offset', 2, 'fields.battle_mons_offset', None),
            ('emerald_wild_battle', 'enemy_party_offset', 100, 'fields.enemy_party_offset', '0x02024744'),
            ('firered_trainer_battle', 'battler_party_indexes_offset', 4, 'fields.battler_party_indexes_offset',
             'enemy party slot 1'),
            ('unbound_wild_battle', 'save_block1_location_offset', 1, 'fields.save_block1_location_offset', None),
        ):
            with self.subTest(member=member, delta=delta):
                failed = self.diagnose(fixture, move={member: delta})
                rows = [row for row in failed if row['member'].split(' ')[0] == label]
                self.assertTrue(rows, failed)
                if hint:
                    self.assertTrue(any(hint in row.get('hint', '') for row in rows), rows)

    def test_implausible_battle_hp_is_a_warning(self):
        dump, profiles = FIXTURES['unbound_wild_battle'], dict(PROFILES)
        profiles['unbound'] = copy.deepcopy(PROFILES['unbound'])
        profiles['unbound'].config.values['battle_mons_hp_offset'].number += 2
        report = profile_doctor.diagnose(profiles, 'unbound', state_dump.memory_of(dump), state='battle')
        self.assertIn(('WARN', 'fields.battle_mons_hp_offset'), [(r['status'], r['member']) for r in report.rows])

    def test_wrong_layout_field_is_located_by_expected_values(self):
        failed = self.diagnose('unbound_wild_battle', layout={'heldItem': 1})
        self.assertTrue(any('heldItem: growth+0x03' in row['member'] and 'expected 1500' in row['message']
                            for row in failed), failed)

    def test_wrong_storage_layout_is_suggested(self):
        dump = FIXTURES['unbound_wild_battle']
        profiles = dict(PROFILES)
        profile = profiles['unbound'] = copy.deepcopy(PROFILES['unbound'])
        profile.layout = profile.layouts['PKMN_STORAGE_VANILLA_GEN3']
        failed = profile_doctor.diagnose(profiles, 'unbound', state_dump.memory_of(dump)).failed()
        self.assertTrue(any('cfru' in row.get('hint', '') for row in failed), failed)

    def test_corrupt_snapshots_fail(self):
        self.assertIn('checksum', self.diagnose('reject_bad_checksum', expected=None)[-1]['message'])
        self.assertIn('expected 0..6, got 7', self.diagnose('reject_party_count', expected=None)[0]['message'])
        self.assertEqual('pointers.saveBlock1.base -> save_block1_base_gba_address',
                         self.diagnose('reject_stale_save_pointer', expected=None)[0]['member'])

    def test_save_data_invariants_name_the_section(self):
        dump = copy.deepcopy(FIXTURES['firered_save_data'])
        for section, key, value, label in (
            ('trainerCard', 'money', '0x294', 'saveData.trainerCard.money'),
            ('pokedex', 'seenMirror2', '0x3A20', 'saveData.pokedex.seenMirror2'),
            ('bag', 'items', {'offset': '0x312', 'capacity': 42}, 'saveData.bag.items'),
        ):
            profiles = dict(PROFILES)
            profile = profiles['firered_rev0'] = copy.deepcopy(PROFILES['firered_rev0'])
            profile.raw['saveData'][section][key] = value
            failed = profile_doctor.diagnose(profiles, 'firered_rev0', state_dump.memory_of(dump)).failed()
            self.assertTrue(failed and all(row['member'].startswith(label) for row in failed), failed)

    def test_rom_signature(self):
        rom = bytearray(0x200)
        rom[0xA0:0xAC] = b'POKEMON FIRE'
        failed = self.diagnose('unbound_wild_battle', rom=bytes(rom))
        self.assertEqual(['signature.sha256', 'signature.headerTitle'], [row['member'] for row in failed])


class CliTest(unittest.TestCase):
    def run_main(self, *argv):
        out, err = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            code = profile_doctor.main([str(arg) for arg in argv])
        return code, out.getvalue(), err.getvalue()

    def test_exit_status_and_json(self):
        good, bad = (state_dump.FIXTURE_DIR / f'{name}.json' for name in ('unbound_wild_battle', 'reject_bad_checksum'))
        self.assertEqual(0, self.run_main('--dump', good)[0])
        code, out, _ = self.run_main('--dump', bad, '--json')
        self.assertEqual(1, code)
        self.assertEqual(1, json.loads(out)['failures'])
        self.assertEqual(2, self.run_main('nosuch', '--dump', good)[0])

    def test_raw_dumps(self):
        with tempfile.TemporaryDirectory() as temp:
            memory = state_dump.memory_of(FIXTURES['emerald_wild_battle'])
            paths = {name: Path(temp) / f'{name}.bin' for name in memory.regions}
            for name, data in memory.regions.items():
                paths[name].write_bytes(data)
            args = ('emerald', '--ewram', paths['ewram'], '--iwram', paths['iwram'])
            self.assertEqual(0, self.run_main(*args, '--state', 'battle')[0])
            self.assertEqual(1, self.run_main(*args, '--state', 'overworld')[0])
            paths['iwram'].write_bytes(b'short')
            code, _, err = self.run_main(*args)
            self.assertEqual(2, code)
            self.assertIn('iwram must be exactly 0x8000 bytes', err)

    def test_raw_captures_are_refused_inside_the_repository(self):
        with self.assertRaisesRegex(ValueError, 'outside the repository'):
            profile_doctor.save_raw(g.REPO_ROOT / 'captures', 'x', None)


if __name__ == '__main__':
    unittest.main()
