#!/usr/bin/env node
'use strict';

// Suite for the optional operands of unbound-cfru.js.
//
// Section 1 is the numeric authority: extended_corpus.json holds rolls produced by the compiled
// pinned CFRU source. Sections 2-9 state each rule as a readable, hand-derived expectation and
// cover what that host cannot reach (absorption abilities, Gen 9-only Snow, strike ranges).
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const cfru = require('./unbound-cfru');

const { calculateUnboundDamage: damage, analyzeUnboundHit: analyze, MOVE_KIND: K } = cfru;
const oracleDir = path.join(__dirname, '..', 'unbound-damage-oracle');
const read = name => JSON.parse(fs.readFileSync(path.join(oracleDir, name), 'utf8'));

let checks = 0;
const equal = (actual, expected, name) => { assert.deepEqual(actual, expected, name); ++checks; };
const refuses = (input, name, gameType) => {
  assert.throws(() => damage(input, gameType), undefined, `must refuse: ${name}`);
  ++checks;
};
const rolls = value => Array.from({ length: 16 }, (_, i) => Math.max(1, Math.floor(value * (85 + i) / 100)));
const flat = value => Array(16).fill(value);
const IMMUNE = flat(0);

// 1. Source-backed vectors.
const core = read('corpus.json').cases;
for (const { id, input, rolls: expected } of core) equal(damage(input), expected, `core corpus ${id}`);
const extended = read('extended_corpus.json').cases;
for (const { id, game_type: gameType, input, rolls: expected } of extended) {
  equal(damage(Object.freeze(input), gameType), expected, `extended corpus ${id}`);
}
assert.equal(core.length, 579);
const coveredKinds = new Set(extended.map(({ input }) => input.move_kind || 0));
equal([...coveredKinds].sort((a, b) => a - b), Object.values(K), 'every move kind has source-backed vectors');

// L50, Atk 123, SpA 137, Def 101, SpD 119, BP 80, everything Normal, neutral stages.
// Physical: floor(22*80*123/101)=2143 -> /50+2=44. Special: floor(22*80*137/119)=2026 -> 42.
const base = Object.freeze({ ...core[0].input });
const physical = (changes = {}) => ({ ...base, attacker_type_1: 2, attacker_type_2: 2, ...changes }); // no STAB
const special = (changes = {}) => physical({ category: 1, ...changes });
const before = (power, attack, defense) => Math.floor(Math.floor(22 * power * attack / defense) / 50) + 2;
const phys = (power, attack = 123, defense = 101) => before(power, attack, defense);
const spec = (power, attack = 137, defense = 119) => before(power, attack, defense);
equal(damage(physical()), rolls(44), 'physical baseline');
equal(damage(special()), rolls(42), 'special baseline');
equal(damage(base), rolls(66), 'STAB baseline');

// 2. Weather, Snow, Frostbite and other status.
equal(damage(special({ weather: cfru.WEATHER_HAIL })), rolls(42), 'Hail changes no plain hit');
equal(damage(physical({ weather: cfru.WEATHER_SNOW, defender_type_1: 15, defender_type_2: 15 })),
  rolls(phys(80, 123, 151)), 'Snow raises Ice Defense x1.5');
equal(damage(special({ weather: cfru.WEATHER_SNOW, defender_type_1: 15, defender_type_2: 15 })),
  rolls(42), 'Snow leaves Ice Special Defense');
equal(damage(physical({ weather: cfru.WEATHER_HAIL, defender_type_1: 15, defender_type_2: 15 })),
  rolls(44), 'Hail leaves Ice Defense');
const frostbitten = Object.freeze({ attacker_status: cfru.STATUS_FROSTBITE, move_flags: 0 });
const thawing = Object.freeze({ ...frostbitten, move_flags: cfru.MOVE_FLAG_THAWS_USER });
equal(damage(special(frostbitten)), rolls(21), 'Frostbite halves special');
equal(damage(physical(frostbitten)), rolls(44), 'Frostbite spares physical');
const ends = values => [values[0], values[15]];
const scald = special({ move_type: 11 });
equal(ends(damage({ ...scald, ...frostbitten })), [17, 21], 'Frostbite halves a Water move that does not thaw');
equal(ends(damage({ ...scald, ...thawing })), [35, 42], 'Scald thaws its user before damage');
const flameWheel = physical({ power: 60, move_type: 10, attacker_ability: 62 });
equal(ends(damage({ ...flameWheel, ...frostbitten })), [42, 50], 'Guts while frostbitten');
equal(ends(damage({ ...flameWheel, ...thawing })), [28, 34], 'Flame Wheel thaws its user before Guts');
equal(damage(physical({ power: 70, move_kind: K.FACADE, ...thawing })), rolls(phys(70)),
  'a cured user does not power up Facade');
equal(damage({ ...flameWheel, attacker_status: cfru.STATUS_BURN, move_flags: cfru.MOVE_FLAG_THAWS_USER }),
  damage({ ...flameWheel, attacker_status: cfru.STATUS_BURN }), 'thawing cures no other status');
equal(damage(physical({ attacker_status: cfru.STATUS_BURN })), rolls(22), 'burn halves physical');
equal(damage(physical({ attacker_status: cfru.STATUS_PARALYSIS })), rolls(44), 'paralysis changes no damage');
equal(damage(physical({ attacker_status: cfru.STATUS_POISON, attacker_ability: 62 })),
  rolls(phys(80, 184)), 'Guts while poisoned');
equal(damage(physical({ attacker_status: cfru.STATUS_TOXIC, attacker_ability: 146 })),
  rolls(phys(120)), 'Toxic Boost');
for (const [weather, type, name] of [[0, 'Normal', 'clear'], [1, 'Water', 'rain'], [8, 'Rock', 'sand'],
  [32, 'Fire', 'sun'], [cfru.WEATHER_HAIL, 'Ice', 'hail'], [cfru.WEATHER_SNOW, 'Ice', 'snow']]) {
  const hit = analyze(special({ power: 50, weather, move_kind: K.WEATHER_BALL }));
  equal([hit.moveType, hit.movePower], [{ Normal: 0, Water: 11, Rock: 5, Fire: 10, Ice: 15 }[type],
    weather ? 100 : 50], `Weather Ball in ${name}`);
}
equal(damage(special({ power: 120, move_type: 12, weather: 1, move_kind: K.SOLAR_BEAM })),
  rolls(Math.floor(spec(120) / 2)), 'Solar Beam halved in rain');
equal(damage(special({ power: 120, move_type: 12, weather: 32, move_kind: K.SOLAR_BEAM })),
  rolls(spec(120)), 'Solar Beam full in sun');

// 3. Terrain.
const terrain = (id, changes, attacker = 1, defender = 1) =>
  special({ terrain: id, attacker_grounded: attacker, defender_grounded: defender, ...changes });
for (const [id, type, name] of [[cfru.TERRAIN_ELECTRIC, 13, 'Electric'], [cfru.TERRAIN_GRASSY, 12, 'Grassy'],
  [cfru.TERRAIN_PSYCHIC, 14, 'Psychic']]) {
  equal(damage(terrain(id, { move_type: type })), rolls(spec(104)), `${name} Terrain x1.3`);
  equal(damage(terrain(id, { move_type: type }, 0)), rolls(42), `${name} Terrain, airborne attacker`);
  equal(damage(terrain(id, { move_type: 0 })), rolls(42), `${name} Terrain, other type`);
}
equal(damage(terrain(cfru.TERRAIN_MISTY, { move_type: 16 })), rolls(spec(40)), 'Misty halves Dragon');
equal(damage(terrain(cfru.TERRAIN_MISTY, { move_type: 16 }, 1, 0)), rolls(42), 'Misty, airborne defender');
const quake = kind => physical({ power: 100, move_type: 4, terrain: cfru.TERRAIN_GRASSY,
  attacker_grounded: 1, defender_grounded: 1, move_kind: kind });
equal(damage(quake(K.EARTHQUAKE)), rolls(phys(50)), 'Grassy halves Earthquake');
equal(damage(quake(K.ORDINARY)), rolls(phys(100)), 'Grassy leaves other Ground moves');
equal(damage(physical({ defender_ability: 186, terrain: cfru.TERRAIN_GRASSY, attacker_grounded: 1,
  defender_grounded: 1 })), rolls(phys(80, 123, 151)), 'Grass Pelt');
equal(damage(physical({ move_type: 4, defender_grounded: 0 })), IMMUNE, 'airborne defender avoids Ground');
equal(damage(physical({ move_type: 4, defender_type_1: 2, defender_type_2: 2, defender_grounded: 1 })),
  rolls(44), 'grounded Flying type is hit neutrally');

// 4. Doubles.
const alone = Object.freeze({ is_spread: 0, target_count: 1, defender_side_count: 2, helping_hand: 0,
  friend_guard: 0, battery: 0, power_spot: 0, steely_spirit: 0 });
const doubles = changes => damage({ ...physical(), ...alone, ...changes }, 'Doubles');
equal(doubles({}), rolls(44), 'Doubles single target');
equal(doubles({ is_spread: 1, target_count: 2 }), rolls(33), 'spread x0.75 with two targets');
equal(doubles({ is_spread: 1, target_count: 3 }), rolls(33), 'spread x0.75 with three targets');
equal(doubles({ is_spread: 1, target_count: 1, defender_side_count: 1 }), rolls(44), 'spread move with one target left');
equal(doubles({ screens: 1 }), rolls(29), 'Reflect 2/3 in Doubles');
equal(doubles({ screens: 1, defender_side_count: 1 }), rolls(22), 'Reflect 1/2 beside a fainted ally');
equal(doubles({ category: 1, screens: 2 }), rolls(28), 'Light Screen 2/3 in Doubles');
equal(doubles({ screens: 1, critical: 1 }), rolls(66), 'critical hits ignore screens');
equal(doubles({ helping_hand: 1 }), rolls(66), 'Helping Hand x1.5');
equal(doubles({ friend_guard: 1 }), rolls(33), 'Friend Guard x0.75');
for (const breaker of [152, 262, 263]) {
  equal(ends(doubles({ friend_guard: 1, attacker_ability: breaker })), [37, 44], `${breaker} suppresses Friend Guard`);
}
const guardedGeyser = { category: 1, move_type: 14, move_kind: K.PHOTON_GEYSER };
equal(doubles({ ...guardedGeyser, friend_guard: 1 }), doubles(guardedGeyser), 'Photon Geyser suppresses Friend Guard');
const case402 = extended.find(({ id }) => id === 402);
equal([case402.input.attacker_ability, case402.input.friend_guard, ends(damage(case402.input, 'Doubles'))],
  [152, 1, [148, 175]], 'corpus case 402: Mold Breaker against Friend Guard');
equal(doubles({ power_spot: 1 }), rolls(phys(104)), 'Power Spot x1.3');
equal(doubles({ battery: 1 }), rolls(44), 'Battery ignores physical moves');
equal(doubles({ battery: 1, category: 1 }), rolls(spec(104)), 'Battery x1.3 special');
equal(doubles({ steely_spirit: 1, move_type: 8 }), rolls(phys(120)), 'partner Steely Spirit x1.5');
equal(doubles({ helping_hand: 1, friend_guard: 1, screens: 1, is_spread: 1, target_count: 2 }),
  rolls(24), 'order: 44 -> 66 -> 49 -> 32 -> 24');

// 5. Move identities.
equal(damage(physical({ power: 1, move_kind: K.FIXED_DAMAGE, fixed_damage: 40 })), flat(40), 'Dragon Rage');
equal(damage(physical({ power: 1, move_kind: K.LEVEL_DAMAGE })), flat(50), 'Seismic Toss');
equal(damage(physical({ power: 1, move_kind: K.HALF_TARGET_HP, defender_hp: 101 })), flat(50), 'Super Fang');
equal(damage(physical({ power: 1, move_kind: K.HALF_TARGET_HP, defender_hp: 1 })), flat(1), 'Super Fang floor');
equal(damage(physical({ power: 1, move_kind: K.LEVEL_DAMAGE, screens: 1, attacker_ability: 37,
  attacker_status: 16 })), flat(50), 'set damage ignores modifiers');
equal(damage(physical({ power: 1, move_kind: K.LEVEL_DAMAGE, move_type: 1, defender_type_1: 7 })), IMMUNE,
  'set damage respects type immunity');

equal(damage(special({ move_kind: K.HITS_DEFENSE })), rolls(spec(80, 137, 101)), 'Psyshock: SpA vs Def');
equal(damage(special({ move_kind: K.HITS_DEFENSE, defender_hold_effect: cfru.HOLD_EFFECT_ASSAULT_VEST })),
  rolls(spec(80, 137, 101)), 'Psyshock bypasses Assault Vest');
equal(damage(special({ move_kind: K.HITS_DEFENSE, screens: 2 })), rolls(Math.floor(spec(80, 137, 101) / 2)),
  'Psyshock is still stopped by Light Screen');
equal(damage(physical({ move_kind: K.BODY_PRESS, attacker_defense: 200, attacker_defense_stage: 8,
  attack_stage: 12 })), rolls(phys(80, 400)), 'Body Press uses own Def and Def stage');
equal(damage(physical({ move_kind: K.FOUL_PLAY, defender_attack: 180, defender_attack_stage: 8,
  attack_stage: 0 })), rolls(phys(80, 360)), 'Foul Play uses target Atk and Atk stage');
const geyser = changes => analyze(special({ move_kind: K.PHOTON_GEYSER, ...changes }));
equal(geyser({}).physical, false, 'Photon Geyser stays special when SpA leads');
equal(geyser({ attack_stage: 8 }).rolls, rolls(phys(80, 246)), 'Photon Geyser turns physical');
equal(geyser({ defender_ability: 81, defender_full_hp: 1 }).rolls, rolls(42), 'Photon Geyser ignores Multiscale');
equal(damage(physical({ move_kind: K.IGNORES_DEFENSE_STAGES, defense_stage: 12 })), rolls(44), 'Chip Away');

equal(damage(physical({ move_kind: K.KNOCK_OFF, defender_item_removable: 1 })), rolls(66), 'Knock Off x1.5');
equal(damage(physical({ move_kind: K.KNOCK_OFF, defender_item_removable: 0 })), rolls(44), 'Knock Off, no item');
equal(damage(physical({ power: 55, move_kind: K.ACROBATICS, attacker_itemless: 1 })), rolls(phys(110)),
  'Acrobatics itemless');
equal(damage(physical({ power: 55, move_kind: K.ACROBATICS, attacker_itemless: 0 })), rolls(phys(55)),
  'Acrobatics with item');
equal(damage(physical({ power: 55, move_kind: K.ACROBATICS, attacker_itemless: 1, attacker_ability: 82 })),
  rolls(phys(165)), 'Technician reads the table power');

const powerOf = (kind, changes) => analyze(physical({ power: 1, move_kind: kind, ...changes })).movePower;
for (const [hp, expected] of [[300, 150], [150, 75], [1, 1]]) {
  equal(powerOf(K.HP_SCALED, { power: 150, attacker_hp: hp, attacker_max_hp: 300 }), expected, `Eruption ${hp}/300`);
}
for (const [hp, expected] of [[480, 20], [329, 40], [169, 80], [99, 100], [49, 150], [19, 200]]) {
  equal(powerOf(K.LOW_HP, { attacker_hp: hp, attacker_max_hp: 480 }), expected, `Flail ${hp}/480`);
}
for (const [weight, expected] of [[99, 20], [100, 40], [250, 60], [500, 80], [1000, 100], [2000, 120]]) {
  equal(powerOf(K.TARGET_WEIGHT, { defender_weight: weight }), expected, `Low Kick ${weight / 10} kg`);
}
for (const [weight, expected] of [[199, 40], [200, 60], [300, 80], [400, 100], [500, 120], [9000, 120]]) {
  equal(powerOf(K.WEIGHT_RATIO, { attacker_weight: weight, defender_weight: 100 }), expected, `Heavy Slam ${weight}:100`);
}
for (const [stages, expected] of [[0, 20], [6, 140], [42, 860]]) {
  equal(powerOf(K.BOOST_COUNT, { power: 20, attacker_positive_stages: stages }), expected, `Stored Power +${stages}`);
}
equal(powerOf(K.BRINE, { power: 65, defender_hp: 49, defender_max_hp: 100 }), 130, 'Brine below half');
equal(powerOf(K.BRINE, { power: 65, defender_hp: 50, defender_max_hp: 100 }), 65, 'Brine at half');
equal(powerOf(K.VENOSHOCK, { power: 65, defender_status: cfru.STATUS_TOXIC }), 130, 'Venoshock on toxic');
equal(powerOf(K.VENOSHOCK, { power: 65, defender_status: cfru.STATUS_BURN }), 65, 'Venoshock on burn');
equal(powerOf(K.HEX, { power: 65, defender_status: 2 }), 130, 'Hex on a sleeping target');
equal(powerOf(K.HEX, { power: 65, defender_status: 0 }), 65, 'Hex on a healthy target');
equal(damage(physical({ power: 70, move_kind: K.FACADE, attacker_status: cfru.STATUS_BURN })),
  rolls(phys(140)), 'Facade doubles and ignores burn');

const speeds = Object.freeze({ attacker_speed: 100, attacker_speed_stage: 6, attacker_tailwind: 0,
  defender_speed: 100, defender_speed_stage: 6, defender_tailwind: 0, defender_status: 0 });
for (const [changes, gyro, electro, name] of [
  [{}, 26, 60, 'even'],
  [{ attacker_speed: 20, defender_speed: 200 }, 150, 60, 'slow user, capped'],
  [{ attacker_speed: 400 }, 7, 150, 'fast user'],
  [{ attacker_speed_stage: 8 }, 13, 80, '+2 Speed'],
  [{ attacker_tailwind: 1 }, 13, 80, 'Tailwind'],
  [{ attacker_status: cfru.STATUS_PARALYSIS }, 51, 60, 'paralysed user'],
  [{ attacker_ability: 34, weather: 32 }, 13, 80, 'Chlorophyll in sun'],
  [{ attacker_ability: 34, weather: 1 }, 26, 60, 'Chlorophyll in rain'],
  [{ attacker_ability: 33, weather: 1 }, 13, 80, 'Swift Swim in rain'],
  [{ attacker_ability: 124, weather: 8 }, 13, 80, 'Sand Rush in sand'],
  [{ attacker_ability: 171, weather: cfru.WEATHER_HAIL }, 13, 80, 'Slush Rush in hail'],
  [{ defender_ability: 33, weather: 1 }, 51, 60, 'defending Swift Swim'],
  [{ attacker_ability: 145, slow_start_active: 1 }, 51, 60, 'Slow Start'],
]) {
  equal(powerOf(K.GYRO_BALL, { ...speeds, ...changes }), gyro, `Gyro Ball, ${name}`);
  equal(powerOf(K.ELECTRO_BALL, { ...speeds, ...changes }), electro, `Electro Ball, ${name}`);
}

equal(damage(special({ move_type: 15, move_kind: K.FREEZE_DRY, defender_type_1: 11, defender_type_2: 11 })),
  rolls(84), 'Freeze-Dry x2 on Water');
equal(damage(special({ move_type: 15, move_kind: K.FREEZE_DRY, defender_type_1: 11, defender_type_2: 4 })),
  rolls(168), 'Freeze-Dry x4 on Water/Ground');
const press = types => damage(physical({ move_type: 1, move_kind: K.FLYING_PRESS,
  defender_type_1: types[0], defender_type_2: types[1] }));
equal(press([0, 0]), rolls(88), 'Flying Press x2 on Normal');
equal(press([12, 12]), rolls(88), 'Flying Press x2 on Grass through Flying');
equal(press([1, 1]), rolls(88), 'Flying Press x2 on Fighting');
equal(press([13, 13]), rolls(22), 'Flying Press x0.5 on Electric');
equal(press([7, 7]), IMMUNE, 'Flying Press fails on Ghost');
equal(damage(physical({ move_kind: K.BREAKS_SCREENS, screens: 1 })), rolls(44), 'Brick Break ignores Reflect');
for (const power of [160, 180, 200, 250]) {
  equal(damage(physical({ power })), rolls(phys(power)), `legitimate power ${power}`);
}

// 6. Multiple strikes.
const strikes = (hits_min, hits_max, changes) => physical({ hits_min, hits_max, ...changes });
const one = rolls(44);
equal(damage(strikes(2, 2)), one.map(roll => 2 * roll), 'two strikes');
equal(damage(strikes(5, 5, { attacker_ability: 79 })), one.map(roll => 5 * roll), 'Skill Link');
const range = analyze(strikes(2, 5));
equal([range.rolls[0], range.rolls[15], range.hits], [2 * one[0], 5 * one[15], [2, 5]], '2-5 strikes span min to max');
equal(range.rolls, [...range.rolls].sort((a, b) => a - b), '2-5 strikes stay monotone');
const loaded = damage(strikes(4, 5)); // Loaded Dice does not exist in CFRU; it is a 4-5 range.
equal([loaded[0], loaded[15]], [4 * one[0], 5 * one[15]], 'Loaded Dice range');
equal(damage(strikes(3, 3, { defender_ability: 81, defender_full_hp: 1 })),
  one.map((roll, i) => rolls(22)[i] + 2 * roll), 'Multiscale covers the first strike only');
equal(damage(strikes(2, 2, { move_type: 1, defender_hold_effect: cfru.HOLD_EFFECT_RESIST_BERRY,
  defender_item_param: 1 })), rolls(44).map((roll, i) => roll + rolls(88)[i]), 'one resist berry per move');
const bond = Object.freeze({ attacker_ability: 151, parental_bond_active: 1, move_flags: 0 });
equal(damage(physical(bond)), one.map((roll, i) => roll + rolls(11)[i]), 'Parental Bond 1.0 + 0.25');
equal(ends(damage(special({ power: 140 }))), [61, 72], 'Overheat, first strike');
refuses(special({ ...bond, power: 140, move_flags: cfru.MOVE_FLAG_CHANGES_STATS }), 'Parental Bond Overheat');
equal(damage(physical({ attacker_ability: 151, parental_bond_active: 0 })), one, 'Parental Bond inactive');
// A first-strike status would switch on Marvel Scale before the second strike.
const bodySlam = (changes, bondChanges = bond) => physical({ power: 85, defender_ability: 63, defender_status: 0,
  ...bondChanges, move_inflicts_status: 1, ...changes });
refuses(bodySlam(), 'Parental Bond Body Slam into a healthy Marvel Scale');
equal(ends(damage(bodySlam({ defender_status: cfru.STATUS_PARALYSIS }))), [33, 40],
  'Parental Bond Body Slam into an already paralysed Marvel Scale');
equal(ends(damage(bodySlam({ defender_ability: 0 }))), [48, 58], 'Parental Bond Body Slam without Marvel Scale');
equal(ends(damage(bodySlam({ move_inflicts_status: 0 }))), [48, 58], 'Parental Bond Marvel Scale without a status chance');
equal(ends(damage(bodySlam({ parental_bond_active: 0 }))), [39, 47], 'a single Body Slam into a healthy Marvel Scale');
const { move_inflicts_status: _status, ...undeclared } = bodySlam();
refuses(undeclared, 'Parental Bond into a healthy Marvel Scale without the status chance');
refuses(bodySlam({ hits_min: 2, hits_max: 2 }, {}), 'Twineedle into a healthy Marvel Scale');
const { move_inflicts_status: _multiStatus, ...undeclaredMulti } = bodySlam({ hits_min: 2, hits_max: 2 }, {});
refuses(undeclaredMulti, 'multi-hit into a healthy Marvel Scale without the status chance');
equal(ends(damage(bodySlam({ hits_min: 2, hits_max: 2, move_inflicts_status: 0 }, {}))), [78, 94],
  'safe two-hit move into a healthy Marvel Scale');

// 7. Abilities.
for (const [ability, type] of [[135, 15], [136, 23], [137, 2], [237, 13]]) {
  const hit = changes => analyze(special({ attacker_type_1: 17, attacker_type_2: 17, attacker_ability: ability, ...changes }));
  equal([hit({}).moveType, hit({}).rolls], [type, rolls(spec(96))], `-ate ability ${ability}, public x1.2`);
  equal(hit({ old_ate_boost: 1 }).rolls, rolls(spec(104)), `-ate ability ${ability}, Unbound x1.3`);
  equal(hit({ move_type: 3 }).rolls, rolls(42), `-ate ability ${ability} leaves typed moves`);
}
equal(analyze(special({ attacker_ability: 138, move_type: 10 })).moveType, 0, 'Normalize');
equal(damage(physical({ move_type: 1, defender_type_1: 7, defender_type_2: 7 })), IMMUNE, 'Ghost avoids Fighting');
equal(damage(physical({ move_type: 1, defender_type_1: 7, defender_type_2: 7, attacker_ability: 83 })),
  one, 'Scrappy hits Ghost');
equal(damage(physical({ move_type: 1, defender_type_1: 7, defender_type_2: 0, attacker_ability: 83 })),
  rolls(88), 'Scrappy keeps the other type');

const absorbs = { 10: 13, 11: 11, 18: 10, 31: 13, 80: 13, 98: 11, 113: 12, 131: 11 };
for (const [ability, type] of Object.entries(absorbs)) {
  const input = special({ defender_ability: Number(ability), move_type: type });
  equal(damage(input), IMMUNE, `defender ability ${ability} absorbs its type`);
  for (const breaker of [152, 262, 263]) {
    equal(damage({ ...input, attacker_ability: breaker }), rolls(42), `${breaker} breaks ability ${ability}`);
  }
}
const breaker = changes => damage(physical({ attacker_ability: 152, ...changes }));
equal(breaker({ move_type: 4, defender_ability: 26 }), one, 'Mold Breaker hits Levitate');
equal(breaker({ defender_ability: 148 }), one, 'Mold Breaker ignores Fur Coat');
equal(breaker({ defender_ability: 81, defender_full_hp: 1 }), one, 'Mold Breaker ignores Multiscale');
equal(breaker({ defender_ability: 169, defender_full_hp: 1 }), rolls(22), 'Shadow Shield resists Mold Breaker');
equal(breaker({ move_type: 1, defender_ability: 101 }), rolls(88), 'Mold Breaker ignores Filter');
equal(breaker({ move_type: 1, defender_ability: 166 }), rolls(66), 'Prism Armor resists Mold Breaker');
equal(breaker({ defender_ability: 141, attack_stage: 12 }), rolls(phys(80, 492)), 'Mold Breaker ignores Unaware');

equal(damage(physical({ defender_ability: 141, attack_stage: 12 })), one, 'Unaware defender ignores Atk stages');
equal(damage(physical({ defender_ability: 141, defense_stage: 8 })), rolls(phys(80, 123, 202)),
  'Unaware defender keeps its own stages');
equal(damage(physical({ attacker_ability: 141, defense_stage: 12 })), one, 'Unaware attacker ignores Def stages');
equal(damage(physical({ attacker_ability: 141, attack_stage: 8 })), rolls(phys(80, 246)),
  'Unaware attacker keeps its own stages');

for (const [name, changes, expected] of [
  ['Analytic', { attacker_ability: 125, defender_already_moved: 1 }, phys(104)],
  ['Stakeout', { attacker_ability: 230, stakeout_active: 1 }, phys(160)],
  ['Slow Start', { attacker_ability: 145, slow_start_active: 1 }, phys(80, 61)],
  ['Defeatist at half HP', { attacker_ability: 144, attacker_hp: 50, attacker_max_hp: 100 }, phys(80, 61)],
  ['Defeatist above half', { attacker_ability: 144, attacker_hp: 51, attacker_max_hp: 100 }, 44],
  ['Steely Spirit', { attacker_ability: 162, move_type: 8 }, phys(120)],
  ['Infiltrator', { attacker_ability: 102, screens: 1 }, 44],
  ['Marvel Scale', { defender_ability: 63, defender_status: 8 }, phys(80, 123, 151)],
  ['Portal Power, no contact', { defender_ability: 208, move_flags: 0 }, phys(80, 92)],
  ['Portal Power, contact', { defender_ability: 208, move_flags: cfru.MOVE_FLAG_CONTACT }, 44],
]) equal(damage(physical(changes)), rolls(expected), name);
const flashFire = changes => damage(physical({ move_type: 10, attacker_ability: 18, flash_fire_active: 1, ...changes }));
equal(flashFire({ category: 1 }), rolls(spec(80, 205)), 'Flash Fire boosts special Fire');
equal(flashFire({}), one, 'CFRU Flash Fire skips physical Fire');

// 8. Held items.
const berry = changes => damage(physical({ move_type: 1, defender_hold_effect: cfru.HOLD_EFFECT_RESIST_BERRY,
  defender_item_param: 1, ...changes }));
equal(berry({}), rolls(44), 'resist berry halves a super-effective hit');
equal(berry({ defender_type_1: 14, defender_type_2: 0 }), one, 'resist berry idle on a neutral hit');
equal(berry({ defender_item_param: 10 }), rolls(88), 'resist berry of another type');
equal(berry({ attacker_ability: 192 }), rolls(88), 'Unnerve blocks the berry');
equal(berry({ defender_ability: 249 }), rolls(28), 'Ripen doubles the berry');
equal(berry({ move_type: 0, defender_item_param: 0 }), rolls(22), 'Chilan Berry works on neutral Normal');
const gem = changes => damage(physical({ attacker_hold_effect: cfru.HOLD_EFFECT_GEM, attacker_item_param: 0, ...changes }));
equal(gem({}), rolls(phys(104)), 'Gem, public x1.3');
equal(gem({ old_gem_boost: 1 }), rolls(phys(120)), 'Gem, Unbound x1.5');
equal(gem({ attacker_item_param: 10 }), one, 'Gem of another type');
for (const percent of [0, 20, 100]) {
  equal(damage(physical({ attacker_hold_effect: cfru.HOLD_EFFECT_METRONOME, attacker_metronome_percent: percent })),
    rolls(phys(80 * (100 + percent) / 100)), `Metronome +${percent}%`);
}
for (const [name, effect, input, boosted] of [
  ['Light Ball physical', cfru.HOLD_EFFECT_LIGHT_BALL, physical(), phys(80, 246)],
  ['Light Ball special', cfru.HOLD_EFFECT_LIGHT_BALL, special(), spec(80, 274)],
  ['Thick Club', cfru.HOLD_EFFECT_THICK_CLUB, physical(), phys(80, 246)],
  ['Deep Sea Tooth', cfru.HOLD_EFFECT_DEEP_SEA_TOOTH, special(), spec(80, 274)],
  ['Soul Dew Psychic', cfru.HOLD_EFFECT_SOUL_DEW, special({ move_type: 14 }), spec(96)],
  ['Soul Dew other type', cfru.HOLD_EFFECT_SOUL_DEW, special(), 42],
]) {
  equal(damage({ ...input, attacker_hold_effect: effect, attacker_species_item_active: 1 }), rolls(boosted), name);
  equal(damage({ ...input, attacker_hold_effect: effect, attacker_species_item_active: 0 }),
    damage(input), `${name}, wrong species`);
}
equal(damage(special({ defender_hold_effect: cfru.HOLD_EFFECT_DEEP_SEA_SCALE, defender_species_item_active: 1 })),
  rolls(spec(80, 137, 238)), 'Deep Sea Scale');

// 9. Refusals: unknown fields, out-of-domain values, and every missing deciding operand.
for (const [name, changes] of Object.entries({
  'unknown field': { snow: 1 }, 'terrain zero': { terrain: 0 }, 'terrain five': { terrain: 5, attacker_grounded: 1, defender_grounded: 1 },
  'terrain without grounding': { terrain: 1 }, 'terrain without defender grounding': { terrain: 1, attacker_grounded: 1 },
  'terrain without attacker grounding': { terrain: 1, defender_grounded: 1 },
  'Grassy Ground move without identity': { move_type: 4, terrain: 2, attacker_grounded: 1, defender_grounded: 1 },
  'Hail turn bits': { weather: 256 }, 'power 170': { power: 170 }, 'power 251': { power: 251 },
  'unknown kind': { move_kind: 28 }, 'fractional kind': { move_kind: 1.5 }, 'null optional': { move_flags: null },
  'undefined optional': { terrain: undefined }, 'boolean optional': { defender_grounded: true },
  'sleeping attacker': { attacker_status: 2 }, 'composite status': { defender_status: 24 },
  'spread in Singles': { is_spread: 1 }, 'two targets in Singles': { target_count: 2 },
  'Helping Hand in Singles': { helping_hand: 1 }, 'half a strike range': { hits_min: 2 },
  'reversed strikes': { hits_min: 5, hits_max: 2 }, 'six strikes': { hits_min: 6, hits_max: 6 },
  'Skill Link with a range': { attacker_ability: 79, hits_min: 2, hits_max: 5 },
  'Parental Bond unknown': { attacker_ability: 151 }, 'Parental Bond without the ability': { parental_bond_active: 1 },
  'Parental Bond without move flags': { attacker_ability: 151, parental_bond_active: 1 },
  'Frostbite without move flags': { attacker_status: 32 },
  'Parental Bond multi-hit': { ...bond, hits_min: 2, hits_max: 2 },
  'two-hit Brine': { power: 65, move_kind: K.BRINE, defender_hp: 101, defender_max_hp: 200, hits_min: 2, hits_max: 2 },
  'two-hit Knock Off': { power: 65, move_kind: K.KNOCK_OFF, defender_item_removable: 1,
    defender_hold_effect: 71, defender_can_evolve: 0, hits_min: 2, hits_max: 2 },
  'two-hit Super Fang': { power: 1, move_kind: K.HALF_TARGET_HP, defender_hp: 200, hits_min: 2, hits_max: 2 },
  'Parental Bond Knock Off': { ...bond, move_kind: K.KNOCK_OFF, defender_item_removable: 1 },
  'HP above maximum': { defender_hp: 2, defender_max_hp: 1 },
  'contradictory full HP': { defender_ability: 81, defender_full_hp: 1, defender_hp: 1, defender_max_hp: 2 },
  'contradictory pinch': { attacker_ability: 66, attacker_pinch_active: 1, attacker_hp: 2, attacker_max_hp: 2 },
  'itemless with an item': { move_kind: K.ACROBATICS, attacker_itemless: 1, attacker_hold_effect: 74 },
  'itemless with an unmatched Gem': { power: 55, move_type: 2, move_kind: K.ACROBATICS, attacker_itemless: 1,
    attacker_hold_effect: 94, attacker_item_param: 10 },
  'holding a Gem that was consumed': { power: 55, move_type: 2, move_kind: K.ACROBATICS, attacker_itemless: 0,
    attacker_hold_effect: 94, attacker_item_param: 2 },
  'berry without type': { defender_hold_effect: 95 }, 'berry with type 9': { defender_hold_effect: 95, defender_item_param: 9 },
  'stray defender param': { defender_item_param: 1 }, 'Gem without type': { attacker_hold_effect: 94 },
  'Metronome unknown': { attacker_hold_effect: 111 }, 'Metronome 30%': { attacker_hold_effect: 111, attacker_metronome_percent: 30 },
  'Light Ball species unknown': { attacker_hold_effect: 45 }, 'Deep Sea Scale species unknown': { defender_hold_effect: 36 },
  'Flash Fire unknown': { attacker_ability: 18 }, 'Analytic unknown': { attacker_ability: 125 },
  'Defeatist unknown': { attacker_ability: 144 }, 'Slow Start unknown': { attacker_ability: 145 },
  'Stakeout unknown': { attacker_ability: 230 }, 'Marvel Scale unknown': { defender_ability: 63 },
  'Portal Power unknown': { defender_ability: 208 }, 'physical Psyshock': { move_kind: K.HITS_DEFENSE },
  'typed Weather Ball': { move_kind: K.WEATHER_BALL, move_type: 10 },
  // Validation precedes immunity.
  'immune but invalid': { move_type: 1, defender_type_1: 7, attacker_ability: 144 },
})) refuses(physical(changes), name);
refuses(special({ move_kind: K.BODY_PRESS, attacker_defense: 1, attacker_defense_stage: 6 }), 'special Body Press');
refuses(physical(), 'Triples', 'Triples');

const kindOperands = {
  FIXED_DAMAGE: { fixed_damage: 20 }, HALF_TARGET_HP: { defender_hp: 1 },
  BODY_PRESS: { attacker_defense: 1, attacker_defense_stage: 6 },
  FOUL_PLAY: { defender_attack: 1, defender_attack_stage: 6 },
  KNOCK_OFF: { defender_item_removable: 0 }, ACROBATICS: { attacker_itemless: 0 },
  HP_SCALED: { attacker_hp: 1, attacker_max_hp: 1 }, LOW_HP: { attacker_hp: 1, attacker_max_hp: 1 },
  BRINE: { defender_hp: 1, defender_max_hp: 1 }, VENOSHOCK: { defender_status: 0 }, HEX: { defender_status: 0 },
  TARGET_WEIGHT: { defender_weight: 1 }, WEIGHT_RATIO: { attacker_weight: 1, defender_weight: 1 },
  GYRO_BALL: speeds, ELECTRO_BALL: speeds, BOOST_COUNT: { attacker_positive_stages: 0 },
};
for (const [name, operands] of Object.entries(kindOperands)) {
  const complete = physical({ move_kind: K[name], ...operands });
  assert.equal(damage(complete).length, 16);
  refuses({ ...complete, hits_min: 2, hits_max: 2 }, `two-hit ${name}`);
  for (const field of Object.keys(operands)) {
    const { [field]: _, ...missing } = complete;
    refuses(missing, `${name} without ${field}`);
  }
}
const pair = physical({ ...alone, screens: 1 });
for (const field of Object.keys(alone)) {
  const { [field]: _, ...missing } = pair;
  refuses(missing, `Doubles without ${field}`, 'Doubles');
}
refuses({ ...pair, battery: 1, power_spot: 1 }, 'two partner abilities', 'Doubles');
refuses({ ...pair, friend_guard: 1, defender_side_count: 1 }, 'Friend Guard without a partner', 'Doubles');
for (const [name, changes] of Object.entries({
  'single-target move with three targets': { target_count: 3 },
  'spread move that misses a living foe': { is_spread: 1, target_count: 1 },
  'more targets than battlers': { is_spread: 1, target_count: 3, defender_side_count: 1 },
})) refuses({ ...pair, ...changes }, name, 'Doubles');
refuses({ ...pair, ...bond, is_spread: 1, target_count: 2 },
  'Parental Bond on a spread hit', 'Doubles');

// 10. Shipped bundle.
const bundle = fs.readFileSync(
  path.join(__dirname, '..', '..', 'app', 'src', 'main', 'assets', 'unbound_calc_bundle.js'), 'utf8');
const sandbox = { DualDexCalc: { calculateDamage: () => '{}' } };
sandbox.globalThis = sandbox;
vm.runInNewContext(bundle, sandbox);
const ship = (gameType, unbound) => JSON.parse(sandbox.DualDexCalc.calculateDamage(JSON.stringify({
  typeSystem: 'unbound_cfru', field: { gameType }, unbound,
  display: { attackerName: 'A', defenderName: 'B', moveName: 'M', defenderMaxHP: 200 },
})));
for (const { id, game_type: gameType, input, rolls: expected } of extended) {
  const response = ship(gameType, input);
  equal([response.success, response.damage], [true, expected], `bundle, extended corpus ${id}`);
}
const ball = ship('Singles', special({ power: 50, weather: 1, move_kind: K.WEATHER_BALL }));
equal([ball.moveType, ball.movePower, ball.moveCategory], ['Water', 100, 'Special'], 'bundle reports the resolved move');
equal(/ over 2–5 hits$/.test(ship('Singles', strikes(2, 5)).desc), true, 'bundle labels strike ranges');
equal(ship('Doubles', physical()), { success: false, error: 'gameType Doubles is missing required operands: ' +
  Object.keys(alone).join(', ') }, 'bundle names the missing Doubles operands');
equal(ship('Triples', physical()).success, false, 'bundle refuses other formats');
equal(ship('Singles', bodySlam()), { success: false, error: 'Unsupported operand: parental_bond_active' },
  'bundle refuses Parental Bond Body Slam into a healthy Marvel Scale');
equal(ship('Singles', physical({ power: 1, move_kind: K.HALF_TARGET_HP, defender_hp: 200, hits_min: 2, hits_max: 2 })),
  { success: false, error: 'Unsupported operand: hits_max' }, 'bundle refuses a two-hit Super Fang');

console.log(`unbound cfru: ${core.length} core + ${extended.length} extended source-backed cases, ${checks} checks OK`);
