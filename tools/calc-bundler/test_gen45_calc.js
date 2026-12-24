#!/usr/bin/env node
// Gen 4-5 calculator checks against the SHIPPED artifact
// (app/src/main/assets/gen45_calc_bundle.js), evaluated in a fresh `vm`
// context the way QuickJS evaluates it. No npm dependencies.
//
//   node tools/calc-bundler/test_gen45_calc.js
//
// Expected rolls come from the two reference chains below, which are written from
// the documented Gen 4 and Gen 5 damage formulas and share no code or data with the
// bundle. Each case supplies its operands by hand (base stats, power, modifiers);
// native/tests/test_js_calc_gen45.c asserts the resulting vectors as literals.
'use strict';

const fs = require('fs');
const path = require('path');
const vm = require('vm');

const BUNDLE = path.join(__dirname, '..', '..', 'app', 'src', 'main', 'assets', 'gen45_calc_bundle.js');

const sandbox = {};
vm.createContext(sandbox);
vm.runInContext(fs.readFileSync(BUNDLE, 'utf8'), sandbox, { filename: 'gen45_calc_bundle.js' });

let passed = 0;
let failed = 0;
function check(name, condition, detail) {
  if (condition) {
    passed++;
  } else {
    failed++;
    console.log('  [FAIL] ' + name + (detail ? ': ' + detail : ''));
  }
}

function calc(request) {
  const text = sandbox.DualDexCalc.calculateDamage(typeof request === 'string' ? request : JSON.stringify(request));
  if (typeof text !== 'string') throw new Error('calculateDamage must return a JSON string');
  return JSON.parse(text);
}

// ---------------------------------------------------------------------------
// Reference formulas.

const floor = Math.floor;
const ROLLS = Array.from({ length: 16 }, (_, i) => 85 + i);
/** Gen 3+ stat; n is the nature multiplier in tenths. */
const stat = (base, ev = 0, n = 10, level = 100, iv = 31) =>
  floor((floor(((2 * base + iv + floor(ev / 4)) * level) / 100) + 5) * n / 10);
const hp = (base, ev = 0, level = 100, iv = 31) => floor(((2 * base + iv + floor(ev / 4)) * level) / 100) + level + 10;

/** Gen 4: integer truncation after every step; STAB and type follow the random roll. */
function gen4(o) {
  let d = floor(floor(floor(2 * (o.level || 100) / 5 + 2) * o.bp * o.a / o.d) / 50);
  if (o.burn) d = floor(d / 2);
  if (o.screen) d = floor(d * o.screen);
  if (o.spread) d = floor(d * 3 / 4);
  if (o.weather) d = floor(d * o.weather);
  d += 2;
  d *= o.crit || 1;
  if (o.lifeOrb) d = floor(d * 1.3);
  return ROLLS.map((r) => {
    let x = floor(d * r / 100);
    if (o.stab) x = floor(x * 1.5);
    for (const t of o.type || []) x = floor(x * t);
    return Math.max(1, x);
  });
}

/** Rounds to nearest, halves down: the 4096-based modifier step introduced in Gen 5. */
const q12 = (value, mod) => {
  const scaled = value * mod;
  return floor(scaled / 4096) + (scaled % 4096 > 2048 ? 1 : 0);
};

/** Gen 5: +2 first, then spread, weather, crit, roll, STAB, type, burn, final modifier. */
function gen5(o) {
  const bp = o.bpMod ? q12(o.bp, o.bpMod) : o.bp;
  let d = floor(floor(floor(2 * (o.level || 100) / 5 + 2) * bp * o.a / o.d) / 50) + 2;
  if (o.spread) d = q12(d, 0xC00);
  if (o.weather) d = q12(d, o.weather);
  if (o.crit) d *= 2;
  return ROLLS.map((r) => {
    let x = floor(d * r / 100);
    if (o.stab) x = q12(x, 0x1800);
    x = floor(x * (o.type || []).reduce((p, t) => p * t, 1));
    if (o.burn) x = floor(x / 2);
    return Math.max(1, q12(x, o.final || 0x1000));
  });
}

// ---------------------------------------------------------------------------
// Fixtures. Level 100, 31 IVs, 0 EVs and a neutral nature unless stated.

const mon = (species, extra) => Object.assign({ species, level: 100 }, extra);
const req = (gen, attacker, defender, move, field, extra) => Object.assign(
  { gen, attacker, defender, move: typeof move === 'string' ? { name: move } : move, field: field || {} }, extra);
const D = 'Doubles';

const chomp = (x) => mon('Garchomp', Object.assign({ nature: 'Jolly', evs: { atk: 252 } }, x));
const CHOMP_ATK = stat(130, 252);

const CASES = [
  // --- Gen 4 Singles -------------------------------------------------------
  ['g4 Garchomp Outrage vs Metagross (Steel resists)',
    req(4, chomp(), mon('Metagross'), 'Outrage'),
    gen4({ bp: 120, a: CHOMP_ATK, d: stat(130), stab: 1, type: [0.5] })],
  ['g4 Garchomp Earthquake vs Heatran (4x)',
    req(4, chomp(), mon('Heatran'), 'Earthquake'),
    gen4({ bp: 100, a: CHOMP_ATK, d: stat(106), stab: 1, type: [2, 2] })],
  ['g4 Choice Band Outrage vs Latios',
    req(4, chomp({ item: 'Choice Band' }), mon('Latios'), 'Outrage'),
    gen4({ bp: 120, a: floor(CHOMP_ATK * 1.5), d: stat(80), stab: 1, type: [2] })],
  ['g4 Life Orb Close Combat vs Blissey',
    req(4, mon('Infernape', { evs: { atk: 252 }, item: 'Life Orb' }), mon('Blissey', { nature: 'Bold', evs: { def: 252 } }), 'Close Combat'),
    gen4({ bp: 120, a: stat(104, 252), d: stat(10, 252, 11), lifeOrb: 1, stab: 1, type: [2] })],
  ['g4 Explosion halves Defense',
    req(4, mon('Metagross', { nature: 'Adamant', evs: { atk: 252 } }), mon('Swampert'), 'Explosion'),
    gen4({ bp: 250, a: stat(135, 252, 11), d: floor(stat(90) / 2) })],
  ['g4 Self-Destruct halves Defense',
    req(4, mon('Snorlax'), mon('Swampert'), 'Self-Destruct'),
    gen4({ bp: 200, a: stat(110), d: floor(stat(90) / 2), stab: 1 })],
  ['g4 Sandstorm Rock SpD 1.5x (Surf vs Tyranitar)',
    req(4, mon('Starmie', { evs: { spa: 252 } }), mon('Tyranitar'), 'Surf', { weather: 'Sand' }),
    gen4({ bp: 95, a: stat(100, 252), d: floor(stat(100) * 1.5), stab: 1, type: [2] })],
  ['g4 Rain Surf vs Tyranitar',
    req(4, mon('Starmie', { evs: { spa: 252 } }), mon('Tyranitar'), 'Surf', { weather: 'Rain' }),
    gen4({ bp: 95, a: stat(100, 252), d: stat(100), weather: 1.5, stab: 1, type: [2] })],
  ['g4 Sniper crit 3x',
    req(4, mon('Drapion', { ability: 'Sniper' }), mon('Swampert'), { name: 'Night Slash', isCrit: true }),
    gen4({ bp: 70, a: stat(90), d: stat(90), crit: 3, stab: 1 })],
  ['g4 ordinary crit 2x',
    req(4, mon('Drapion', { ability: 'Battle Armor' }), mon('Swampert'), { name: 'Night Slash', isCrit: true }),
    gen4({ bp: 70, a: stat(90), d: stat(90), crit: 2, stab: 1 })],
  ['g4 crit ignores Reflect and a positive Def stage',
    req(4, mon('Drapion'), mon('Swampert', { boosts: { def: 2 } }), { name: 'Night Slash', isCrit: true }, { defenderSide: { isReflect: true } }),
    gen4({ bp: 70, a: stat(90), d: stat(90), crit: 2, stab: 1 })],
  ['g4 Reflect in Singles',
    req(4, mon('Drapion'), mon('Swampert'), 'Night Slash', { defenderSide: { isReflect: true } }),
    gen4({ bp: 70, a: stat(90), d: stat(90), screen: 1 / 2, stab: 1 })],
  ['g4 Light Screen does not cover a physical move',
    req(4, mon('Drapion'), mon('Swampert'), 'Night Slash', { defenderSide: { isLightScreen: true } }),
    gen4({ bp: 70, a: stat(90), d: stat(90), stab: 1 })],
  ['g4 burn halves physical damage',
    req(4, chomp({ status: 'brn' }), mon('Swampert'), 'Outrage'),
    gen4({ bp: 120, a: CHOMP_ATK, d: stat(90), burn: 1, stab: 1 })],
  ['g4 +2 Atk vs +1 Def',
    req(4, chomp({ boosts: { atk: 2 } }), mon('Swampert', { boosts: { def: 1 } }), 'Outrage'),
    gen4({ bp: 120, a: CHOMP_ATK * 2, d: floor(stat(90) * 1.5), stab: 1 })],
  ['g4 Platinum: Cynthia Lv62 Garchomp Dragon Rush vs Lv60 Infernape',
    req(4, mon('Garchomp', { level: 62 }), mon('Infernape', { level: 60 }), 'Dragon Rush'),
    gen4({ level: 62, bp: 100, a: stat(130, 0, 10, 62), d: stat(71, 0, 10, 60), stab: 1 })],
  ['g4 HGSS: Lance Lv50 Dragonite Outrage vs Lv48 Typhlosion',
    req(4, mon('Dragonite', { level: 50 }), mon('Typhlosion', { level: 48 }), 'Outrage'),
    gen4({ level: 50, bp: 120, a: stat(134, 0, 10, 50), d: stat(78, 0, 10, 48), stab: 1 })],
  ['g4 Hidden Power with perfect IVs is Dark 70',
    // LSBs all 1 -> Dark; second bits all 1 -> 70.
    req(4, mon('Starmie', { ivs: { hp: 31, atk: 31, def: 31, spa: 31, spd: 31, spe: 31 } }), mon('Swampert'), 'Hidden Power'),
    gen4({ bp: 70, a: stat(100), d: stat(90) })],
  // --- Gen 4 Doubles -------------------------------------------------------
  ['g4 Doubles Earthquake spread 0.75x',
    req(4, chomp(), mon('Metagross'), 'Earthquake', { gameType: D }),
    gen4({ bp: 100, a: CHOMP_ATK, d: stat(130), spread: 1, stab: 1, type: [2] })],
  ['g4 Doubles Reflect 2/3',
    req(4, mon('Drapion'), mon('Swampert'), 'Night Slash', { gameType: D, defenderSide: { isReflect: true } }),
    gen4({ bp: 70, a: stat(90), d: stat(90), screen: 2 / 3, stab: 1 })],
  ['g4 Doubles Helping Hand + Earthquake',
    req(4, chomp(), mon('Metagross'), 'Earthquake', { gameType: D, attackerSide: { isHelpingHand: true } }),
    gen4({ bp: 150, a: CHOMP_ATK, d: stat(130), spread: 1, stab: 1, type: [2] })],
  ['g4 Doubles Explosion spread and halved Defense',
    req(4, mon('Metagross'), mon('Swampert'), 'Explosion', { gameType: D }),
    gen4({ bp: 250, a: stat(135), d: floor(stat(90) / 2), spread: 1 })],
  // --- Gen 5 Singles -------------------------------------------------------
  ['g5 Garchomp Outrage vs Hydreigon',
    req(5, chomp(), mon('Hydreigon'), 'Outrage'),
    gen5({ bp: 120, a: CHOMP_ATK, d: stat(90), stab: 1, type: [2] })],
  ['g5 Explosion does NOT halve Defense',
    req(5, mon('Metagross', { nature: 'Adamant', evs: { atk: 252 } }), mon('Swampert'), 'Explosion'),
    gen5({ bp: 250, a: stat(135, 252, 11), d: stat(90) })],
  ['g5 Flying Gem Acrobatics (110 BP, 1.5x)',
    req(5, mon('Gliscor', { item: 'Flying Gem' }), mon('Conkeldurr'), 'Acrobatics'),
    gen5({ bp: 110, bpMod: 0x1800, a: stat(95), d: stat(95), stab: 1, type: [2] })],
  ['g5 Fighting Gem Close Combat',
    req(5, mon('Terrakion', { item: 'Fighting Gem' }), mon('Swampert'), 'Close Combat'),
    gen5({ bp: 120, bpMod: 0x1800, a: stat(129), d: stat(90), stab: 1 })],
  ['g5 a Gem of another type does nothing',
    req(5, mon('Terrakion', { item: 'Fire Gem' }), mon('Swampert'), 'Close Combat'),
    gen5({ bp: 120, a: stat(129), d: stat(90), stab: 1 })],
  ['g5 Psyshock targets Defense',
    req(5, mon('Reuniclus'), mon('Blissey'), 'Psyshock'),
    gen5({ bp: 80, a: stat(125), d: stat(10), stab: 1 })],
  ['g5 Psystrike targets Defense',
    req(5, mon('Mewtwo'), mon('Blissey'), 'Psystrike'),
    gen5({ bp: 100, a: stat(154), d: stat(10), stab: 1 })],
  ['g5 Secret Sword targets Defense',
    req(5, mon('Keldeo'), mon('Blissey'), 'Secret Sword'),
    gen5({ bp: 85, a: stat(129), d: stat(10), stab: 1, type: [2] })],
  ['g5 Foul Play uses the defender Attack and its stages',
    req(5, mon('Sableye'), mon('Haxorus', { boosts: { atk: 2 } }), 'Foul Play'),
    gen5({ bp: 95, a: stat(147) * 2, d: stat(90), stab: 1 })],
  ['g5 Gyro Ball power from Speed',
    // floor(25 * 252 / 76) + 1 = 83
    req(5, mon('Ferrothorn'), mon('Terrakion'), 'Gyro Ball'),
    gen5({ bp: 83, a: stat(94), d: stat(90), stab: 1, type: [2] })],
  ['g5 Electro Ball power from Speed (ratio 3.x -> 120)',
    req(5, mon('Jolteon'), mon('Swampert', { boosts: { spe: -1 } }), { name: 'Electro Ball', overrides: { type: 'Normal' } }),
    // 296 / floor(156*2/3)=104 -> ratio 2.8 -> 80; Swampert is immune to Electric, hence the override.
    gen5({ bp: 80, a: stat(110), d: stat(90) })],
  ['g5 Heavy Slam power from weight',
    // Aggron 360 kg vs Garchomp 95 kg: ratio 3.8 -> 80
    req(5, mon('Aggron'), mon('Garchomp'), 'Heavy Slam'),
    gen5({ bp: 80, a: stat(110), d: stat(95), stab: 1 })],
  ['g5 Heat Crash power from weight',
    // Emboar 150 kg vs Serperior 63 kg: ratio 2.4 -> 60
    req(5, mon('Emboar'), mon('Serperior'), 'Heat Crash'),
    gen5({ bp: 60, a: stat(123), d: stat(95), stab: 1, type: [2] })],
  ['g5 Life Orb final modifier 5324/4096',
    req(5, chomp({ item: 'Life Orb' }), mon('Swampert'), 'Outrage'),
    gen5({ bp: 120, a: CHOMP_ATK, d: stat(90), stab: 1, final: 0x14CC })],
  ['g5 Sniper crit 3x',
    req(5, mon('Drapion', { ability: 'Sniper' }), mon('Swampert'), { name: 'Night Slash', isCrit: true }),
    gen5({ bp: 70, a: stat(90), d: stat(90), crit: 1, stab: 1, final: 0x1800 })],
  ['g5 Eviolite 1.5x Def and SpD',
    req(5, chomp(), mon('Dusclops', { item: 'Eviolite' }), 'Outrage'),
    gen5({ bp: 120, a: CHOMP_ATK, d: q12(stat(130), 0x1800), stab: 1 })],
  ['g5 Sandstorm Rock SpD 1.5x',
    req(5, mon('Starmie'), mon('Tyranitar'), 'Surf', { weather: 'Sand' }),
    gen5({ bp: 95, a: stat(100), d: q12(stat(100), 0x1800), stab: 1, type: [2] })],
  ['g5 burn',
    req(5, chomp({ status: 'brn' }), mon('Swampert'), 'Outrage'),
    gen5({ bp: 120, a: CHOMP_ATK, d: stat(90), stab: 1, burn: 1 })],
  // --- Gen 5 Doubles -------------------------------------------------------
  ['g5 Doubles Helping Hand + spread Earthquake',
    req(5, chomp(), mon('Metagross'), 'Earthquake', { gameType: D, attackerSide: { isHelpingHand: true } }),
    gen5({ bp: 100, bpMod: 0x1800, a: CHOMP_ATK, d: stat(130), spread: 1, stab: 1, type: [2] })],
  ['g5 Doubles Friend Guard 0.75x',
    req(5, chomp(), mon('Metagross'), 'Outrage', { gameType: D, defenderSide: { isFriendGuard: true } }),
    gen5({ bp: 120, a: CHOMP_ATK, d: stat(130), stab: 1, type: [0.5], final: 0xC00 })],
  ['g5 Doubles Reflect 0xA8F',
    req(5, mon('Drapion'), mon('Swampert'), 'Night Slash', { gameType: D, defenderSide: { isReflect: true } }),
    gen5({ bp: 70, a: stat(90), d: stat(90), stab: 1, final: 0xA8F })],
  ['g5 Payback: slower attacker, 100 BP',
    req(5, mon('Conkeldurr'), mon('Jellicent'), 'Payback'),
    gen5({ bp: 100, a: stat(140), d: stat(70), type: [2] })],
  ['g5 Payback under Trick Room: the slower attacker moves first, 50 BP',
    req(5, mon('Conkeldurr'), mon('Jellicent'), 'Payback', { isTrickRoom: true }),
    gen5({ bp: 50, a: stat(140), d: stat(70), type: [2] })],
  ['g5 Payback under Trick Room: the faster attacker moves last, 100 BP',
    req(5, mon('Weavile'), mon('Jellicent'), 'Payback', { isTrickRoom: true }),
    gen5({ bp: 100, a: stat(120), d: stat(70), stab: 1, type: [2] })],
  // --- Drayano overrides ---------------------------------------------------
  ['Renegade Platinum Fairy/Flying Togekiss: Dragon does nothing',
    req(4, chomp(), mon('Togekiss', { overrides: { types: ['Fairy', 'Flying'] } }), 'Outrage', {}, { allowFairyOverride: true }),
    new Array(16).fill(0)],
  ['Renegade Platinum Togekiss Moonblast vs Garchomp',
    req(4, mon('Togekiss', { overrides: { types: ['Fairy', 'Flying'] } }), mon('Garchomp'),
      { name: 'Moonblast', isCustom: true, overrides: { type: 'Fairy', basePower: 95, category: 'Special', target: 'normal' } },
      {}, { allowFairyOverride: true }),
    gen4({ bp: 95, a: stat(120), d: stat(85), stab: 1, type: [2] })],
  ['Fairy is hit super effectively by Poison and Steel',
    req(4, mon('Metagross'), mon('Clefable', { overrides: { types: ['Fairy'] } }), 'Meteor Mash', {}, { allowFairyOverride: true }),
    gen4({ bp: 100, a: stat(135), d: stat(73), stab: 1, type: [2] })],
  ['the Fairy flag alone changes nothing else (Steel still resists Dark)',
    req(4, mon('Drapion'), mon('Metagross'), 'Night Slash', {}, { allowFairyOverride: true }),
    gen4({ bp: 70, a: stat(90), d: stat(130), stab: 1, type: [2, 0.5] })],
  ['baseStats override',
    req(4, chomp({ overrides: { baseStats: { hp: 108, atk: 150, def: 95, spa: 80, spd: 85, spe: 102 } } }), mon('Swampert'), 'Outrage'),
    gen4({ bp: 120, a: stat(150, 252), d: stat(90), stab: 1 })],
  ['move basePower, type and category overrides',
    req(4, mon('Luxray'), mon('Swampert'), { name: 'Cut', overrides: { type: 'Bug', basePower: 80, category: 'Special' } }),
    gen4({ bp: 80, a: stat(95), d: stat(90) })],
  ['single-type override drops the second stock type',
    req(4, chomp(), mon('Metagross', { overrides: { types: ['Psychic'] } }), 'Outrage'),
    gen4({ bp: 120, a: CHOMP_ATK, d: stat(130), stab: 1 })],
  ['ability override (Levitate)',
    req(5, chomp(), mon('Metagross', { ability: 'Clear Body', overrides: { ability: 'Levitate' } }), 'Earthquake'),
    new Array(16).fill(0)],
  ['BB2 Redux Fairy in Gen 5 maths',
    req(5, mon('Gardevoir', { overrides: { types: ['Psychic', 'Fairy'] } }), mon('Hydreigon'),
      { name: 'Moonblast', isCustom: true, overrides: { type: 'Fairy', basePower: 95, category: 'Special', target: 'normal' } },
      {}, { allowFairyOverride: true }),
    gen5({ bp: 95, a: stat(125), d: stat(90), stab: 1, type: [4] })],
  // --- live stats ----------------------------------------------------------
  ['liveStats replace derived stats and stages still apply',
    req(4, mon('Garchomp', { liveStats: { atk: 300 }, boosts: { atk: 1 } }), mon('Swampert', { liveStats: { hp: 400, def: 200 }, curHP: 399 }), 'Outrage'),
    gen4({ bp: 120, a: 450, d: 200, stab: 1 })],
  // --- held items, critical hits and hits ----------------------------------
  ['g5 Acrobatics with nothing held is 110 BP',
    req(5, mon('Crobat', { level: 50 }), mon('Blissey', { level: 50 }), 'Acrobatics'),
    gen5({ level: 50, bp: 110, a: stat(90, 0, 10, 50), d: stat(10, 0, 10, 50), stab: 1 })],
  ['g5 Acrobatics with an inert held item is 55 BP',
    req(5, mon('Crobat', { level: 50, hasInertHeldItem: true }), mon('Blissey', { level: 50 }), 'Acrobatics'),
    gen5({ level: 50, bp: 55, a: stat(90, 0, 10, 50), d: stat(10, 0, 10, 50), stab: 1 })],
  ...[
    ['Klutz and nothing held is 110 BP', { ability: 'Klutz' }, 110],
    ['Klutz and an inert held item is 55 BP', { ability: 'Klutz', hasInertHeldItem: true }, 55],
    ['Klutz and Leftovers is 55 BP', { ability: 'Klutz', item: 'Leftovers' }, 55],
    ['Klutz and Macho Brace is 55 BP', { ability: 'Klutz', item: 'Macho Brace' }, 55],
    ['Klutz and an unused Flying Gem is 55 BP', { ability: 'Klutz', item: 'Flying Gem' }, 55],
    ['Unaware and an inert held item is 55 BP', { ability: 'Unaware', hasInertHeldItem: true }, 55],
    ['Unaware and a used Flying Gem is 110 BP x1.5', { ability: 'Unaware', item: 'Flying Gem' }, 165],
  ].map(([name, holder, bp]) => ['g5 Acrobatics with ' + name,
    req(5, mon('Swoobat', { level: 50, ...holder }), mon('Blissey', { level: 50 }), 'Acrobatics'),
    gen5({ level: 50, bp, a: stat(57, 0, 10, 50), d: stat(10, 0, 10, 50), stab: 1 })]),
  ['g5 Frost Breath crits unasked',
    req(5, mon('Cloyster', { level: 50 }), mon('Blissey', { level: 50 }), { name: 'Frost Breath', isCrit: false }),
    gen5({ level: 50, bp: 40, a: stat(85, 0, 10, 50), d: stat(135, 0, 10, 50), crit: 1, stab: 1 })],
  ['g5 Storm Throw crits unasked',
    req(5, mon('Cloyster', { level: 50 }), mon('Blissey', { level: 50 }), { name: 'Storm Throw', isCrit: false }),
    gen5({ level: 50, bp: 40, a: stat(95, 0, 10, 50), d: stat(10, 0, 10, 50), crit: 1, type: [2] })],
  ['g5 Battle Armor stops the Storm Throw crit',
    req(5, mon('Cloyster', { level: 50 }), mon('Blissey', { level: 50, ability: 'Battle Armor' }), { name: 'Storm Throw', isCrit: false }),
    gen5({ level: 50, bp: 40, a: stat(95, 0, 10, 50), d: stat(10, 0, 10, 50), type: [2] })],
];

const same = (a, b) => JSON.stringify(a) === JSON.stringify(b);
if (process.argv.includes('--dump')) {
  for (const [name, request, rolls] of CASES) console.log(JSON.stringify({ name, request, rolls }));
  process.exit(0);
}

for (const [name, request, expected] of CASES) {
  const out = calc(request);
  check(name, out.success && same(out.damage, expected),
    out.success ? 'expected ' + expected + ' got ' + out.damage : out.error);
  if (!out.success) continue;
  check(name + ' / envelope', out.gen === request.gen && same(out.range, [expected[0], expected[15]])
    && out.minDamage === expected[0] && out.maxDamage === expected[15]
    && out.gameType === (request.field.gameType || 'Singles')
    && out.ruleset === (request.gen === 4 ? 'gen4_dppt_hgss' : 'gen5_bw_b2w2'), JSON.stringify(out));
}

// ---------------------------------------------------------------------------
// Other contracts.

const base = (gen = 4) => req(gen, chomp(), mon('Metagross'), 'Outrage');
const patched = (gen, edit) => {
  const r = base(gen);
  edit(r);
  return r;
};
const damage = (r) => {
  const out = calc(r);
  return out.success ? out.damage : out.error;
};

{
  const out = calc(base());
  check('derived stats are echoed', out.attackerRawStats.atk === CHOMP_ATK && out.defenderRawStats.def === stat(130)
    && out.defenderMaxHP === hp(80));
  check('omitted ability is none, not the species default', out.attackerAbility === null && out.defenderAbility === null);
  const again = calc(base());
  check('results do not depend on earlier requests', same(out, again));
}
check('Fairy does not leak into later requests',
  same(damage(req(4, chomp(), mon('Togekiss'), 'Outrage')), gen4({ bp: 120, a: CHOMP_ATK, d: stat(95), stab: 1 })));
check('Fairy flag is not needed by stock types', calc(req(5, chomp(), mon('Togekiss'), 'Outrage')).success);
{
  // LSBs: hp0 atk1 def0 spe1 spa1 spd1 -> 2+8+16+32 = 58 -> floor(58*15/63) = 13 Ice; second bits all set -> 70.
  const out = calc(req(4, mon('Starmie', { ivs: { hp: 30, atk: 31, def: 30, spa: 31, spd: 31, spe: 31 } }), mon('Garchomp'), 'Hidden Power Ice'));
  check('Hidden Power Ice from IVs', out.moveType === 'Ice' && out.movePower === 70, JSON.stringify(out));
  // Every IV 0 -> Fighting 30.
  const low = calc(req(5, mon('Starmie', { ivs: { hp: 0, atk: 0, def: 0, spa: 0, spd: 0, spe: 0 } }), mon('Snorlax'), 'Hidden Power'));
  check('Hidden Power minimum is Fighting 30', low.moveType === 'Fighting' && low.movePower === 30, JSON.stringify(low));
}
check('Return at 255 friendship is 102 BP', calc(req(4, mon('Snorlax', { friendship: 255 }), mon('Swampert'), 'Return')).movePower === 102);
check('Frustration at 0 friendship is 102 BP', calc(req(4, mon('Snorlax', { friendship: 0 }), mon('Swampert'), 'Frustration')).movePower === 102);
check('Return at 100 friendship is 40 BP', calc(req(4, mon('Snorlax', { friendship: 100 }), mon('Swampert'), 'Return')).movePower === 40);
check('Seismic Toss deals the level', same(damage(req(4, mon('Machamp', { level: 57 }), mon('Swampert'), 'Seismic Toss')), new Array(16).fill(57)));
{
  const out = calc(req(5, mon('Cinccino', { ability: 'Skill Link' }), mon('Swampert'), 'Tail Slap'));
  check('Skill Link hits five times', out.hits === 5 && out.hitDamage.length === 5
    && out.maxDamage === out.hitDamage.reduce((s, h) => s + h[15], 0), JSON.stringify(out));
  const three = calc(req(5, mon('Cinccino'), mon('Swampert'), { name: 'Tail Slap', hits: 3 }));
  check('explicit hits', three.hits === 3, JSON.stringify(three));
}
{
  const plain = damage(req(4, mon('Porygon-Z', { ability: 'Download' }), mon('Swampert'), 'Ice Beam'));
  const on = damage(req(4, mon('Porygon-Z', { ability: 'Download', abilityOn: true }), mon('Swampert'), 'Ice Beam'));
  check('Download is applied only on request', same(plain, gen4({ bp: 95, a: stat(135), d: stat(90), type: [0.5, 2] })) && on[15] > plain[15], plain + ' / ' + on);
}
check('Trick Room leaves ordinary damage alone and says so', (() => {
  const out = calc(patched(5, (r) => { r.field = { isTrickRoom: true, defenderSide: { isSafeguard: true } }; }));
  return same(out.damage, damage(base(5))) && same(out.ignoredFieldEffects.slice().sort(), ['field.defenderSide.isSafeguard', 'field.isTrickRoom']);
})());
check('Gravity grounds a Flying defender',
  same(damage(req(4, chomp(), mon('Skarmory'), 'Earthquake', { isGravity: true })),
    gen4({ bp: 100, a: CHOMP_ATK, d: stat(140), stab: 1, type: [2] })));
{
  const clean = calc(req(4, chomp(), mon('Swampert'), 'Outrage'));
  const hazards = calc(req(4, chomp(), mon('Swampert'), 'Outrage', { defenderSide: { isSR: true, spikes: 3 } }));
  check('hazards change the KO chance, not the damage', same(clean.damage, hazards.damage)
    && clean.koChanceText !== hazards.koChanceText && /Stealth Rock/.test(hazards.koChanceText)
    && /Spikes/.test(hazards.koChanceText), hazards.koChanceText);
}
check('immunity is zero damage', same(damage(req(4, chomp(), mon('Gengar', { ability: 'Levitate' }), 'Earthquake')), new Array(16).fill(0)));

{
  const cloyster = mon('Cloyster', { level: 50 });
  const blissey = (x) => mon('Blissey', Object.assign({ level: 50 }, x));
  const flags = (out) => [out.requestedIsCrit, out.isCrit];
  for (const name of ['Frost Breath', 'Storm Throw']) {
    check(name + ' reports the crit it was not asked for', same(flags(calc(req(5, cloyster, blissey(), { name, isCrit: false }))), [false, true]));
    check(name + ' vs Battle Armor reports none', same(flags(calc(req(5, cloyster, blissey({ ability: 'Battle Armor' }), name))), [false, false]));
  }
  check('a requested crit that Shell Armor stops', same(flags(calc(req(5, cloyster, blissey({ ability: 'Shell Armor' }), { name: 'Surf', isCrit: true }))), [true, false]));
  check('an ordinary move does not crit unasked', same(flags(calc(req(5, cloyster, blissey(), 'Surf'))), [false, false]));

  // Two hits of 37 or 38 can total 75, which the sums at equal roll index skip.
  const blast = calc(req(5, cloyster, blissey(), { name: 'Rock Blast', hits: 2 }));
  const hit = gen5({ level: 50, bp: 25, a: stat(95, 0, 10, 50), d: stat(10, 0, 10, 50) });
  check('multi-hit answers carry each hit and mark the sums as synchronized', blast.synchronizedRolls === true
    && same(blast.hitDamage, [hit, hit]) && same(blast.range, [2 * hit[0], 2 * hit[15]])
    && hit.includes(37) && hit.includes(38) && !blast.damage.includes(75), JSON.stringify(blast));
  check('a single hit is not synchronized', calc(req(5, cloyster, blissey(), 'Surf')).synchronizedRolls === false);

  const held = calc(req(5, mon('Crobat', { hasInertHeldItem: true }), blissey({ hasInertHeldItem: true }), 'Knock Off'));
  check('inert held items are echoed as such, never as an item', held.success && held.attackerItem === null && held.defenderItem === null
    && held.attackerHasInertHeldItem === true && held.defenderHasInertHeldItem === true, JSON.stringify(held));
  const klutz = calc(req(5, mon('Swoobat', { ability: 'Klutz', item: 'Leftovers' }), blissey(), 'Acrobatics'));
  check('an item kept through Klutz is echoed under its own name', klutz.attackerItem === 'Leftovers' && klutz.movePower === 55,
    JSON.stringify(klutz));
  for (const gen of [4, 5]) {
    const plain = req(gen, chomp(), mon('Metagross'), 'Outrage');
    const inert = req(gen, chomp({ hasInertHeldItem: true }), mon('Metagross', { hasInertHeldItem: true }), 'Outrage');
    const [a, b] = [calc(plain), calc(inert)];
    check('an inert held item changes nothing else in Gen ' + gen, same(a.damage, b.damage) && a.koChanceText === b.koChanceText);
  }
}

// Gen 4 has no 16-bit limit, so the same extreme operands that Gen 5 refuses are exact there.
const extreme = (gen) => req(gen, mon('Garchomp', { ability: 'Huge Power', boosts: { atk: 6 }, liveStats: { atk: 999 } }),
  mon('Blissey', { liveStats: { def: 1 } }), { name: 'Earthquake', isCrit: true, overrides: { basePower: 255 } });
check('extreme Gen 4 values are exact', same(calc(extreme(4)).range, [4365313, 5135664]), JSON.stringify(calc(extreme(4))));
{
  // Every roll above 65535 and by less than one more wrap: wrapping would leave an ascending vector.
  const r = req(5, mon('Garchomp', { liveStats: { atk: 999 } }), mon('Blissey', { liveStats: { def: 1 } }),
    { name: 'Earthquake', overrides: { basePower: 90 } });
  const exact = gen5({ bp: 90, a: 999, d: 1, stab: 1 });
  const wrapped = exact.map((v) => v % 65536);
  check('a wrap that keeps the rolls ascending is refused too', exact[0] > 65535 && wrapped.every((v, i) => i === 0 || v >= wrapped[i - 1])
    && /exceed the damage range/.test(calc(r).error), exact + ' / ' + JSON.stringify(calc(r)));
}
check('Gen 5 Future Sight takes a type override', calc(req(5, chomp(), mon('Swampert'), { name: 'Future Sight', overrides: { type: 'Fire' } })).moveType === 'Fire');

const INHERITED = ['constructor', 'toString', '__proto__', 'valueOf', 'hasOwnProperty', 'Object'];
const inheritedCases = [4, 5].flatMap((gen) => INHERITED.flatMap((name) => [
  ['species ' + name, patched(gen, (r) => { r.defender.species = name; }), /Unknown Gen/],
  ['move ' + name, patched(gen, (r) => { r.move.name = name; }), /Unknown Gen/],
  ['ability ' + name, patched(gen, (r) => { r.attacker.ability = name; }), /Unknown Gen/],
  ['override ability ' + name, patched(gen, (r) => { r.attacker.overrides = { ability: name }; }), /Unknown Gen/],
  ['item ' + name, patched(gen, (r) => { r.attacker.item = name; }), /Unknown Gen/],
  ['nature ' + name, patched(gen, (r) => { r.attacker.nature = name; }), /Unknown Gen/],
  ['type ' + name, patched(gen, (r) => { r.allowFairyOverride = true; r.defender.overrides = { types: [name] }; }), /not a Gen/],
]));

const typeless = (gen, name) => ['type override on ' + name + ' in Gen ' + gen,
  patched(gen, (r) => { r.move = { name, overrides: { type: 'Normal' } }; }), /always typeless/];

const REJECTED = [
  ...inheritedCases,
  typeless(4, 'Future Sight'), typeless(4, 'Doom Desire'), typeless(4, 'Struggle'), typeless(5, 'Struggle'),
  ['extreme Gen 5 values', extreme(5), /exceed the damage range/],
  ['custom move named constructor', patched(4, (r) => {
    r.move = { name: 'constructor', isCustom: true, overrides: { type: 'Dragon', basePower: 1, category: 'Special', target: 'normal' } };
  }), /not a new move/],
  ['an item and an inert item', patched(5, (r) => { r.attacker.item = 'Leftovers'; r.attacker.hasInertHeldItem = true; }), /contradicts/],
  ['non-boolean hasInertHeldItem', patched(5, (r) => { r.attacker.hasInertHeldItem = 1; }), /boolean/],
  ['Fling with an unknown item', patched(5, (r) => { r.attacker.hasInertHeldItem = true; r.move.name = 'Fling'; }), /Fling needs/],
  ['Natural Gift with an unknown item', patched(5, (r) => { r.attacker.hasInertHeldItem = true; r.move.name = 'Natural Gift'; }), /held Berry/],
  ['invalid JSON', '{', /JSON/],
  ['null input', 'null', /object/],
  ['gen 3', patched(3, () => {}), /gen must be/],
  ['gen as string', patched('4', () => {}), /gen must be/],
  ['unknown top-level key', patched(4, (r) => { r.ruleset = 'x'; }), /Unsupported input/],
  ['unknown attacker key', patched(4, (r) => { r.attacker.teraType = 'Fire'; }), /Unsupported attacker/],
  ['unknown field key', patched(4, (r) => { r.field.terrain = 'Electric'; }), /Unsupported field/],
  ['lower-case gameType', patched(4, (r) => { r.field.gameType = 'doubles'; }), /gameType/],
  ['Triples', patched(5, (r) => { r.field.gameType = 'Triples'; }), /gameType/],
  ['null gameType', patched(5, (r) => { r.field.gameType = null; }), /gameType/],
  ['Gen 6 species', patched(5, (r) => { r.defender.species = 'Greninja'; }), /Unknown Gen 5 species/],
  ['Gen 5 species in Gen 4', patched(4, (r) => { r.defender.species = 'Haxorus'; }), /Unknown Gen 4 species/],
  ['CAP species', patched(4, (r) => { r.defender.species = 'Syclant'; }), /Unknown Gen 4 species/],
  ['Gen 5 move in Gen 4', patched(4, (r) => { r.move.name = 'Psyshock'; }), /Unknown Gen 4 move/],
  ['CAP move', patched(4, (r) => { r.move.name = 'Shadow Strike'; }), /Unknown Gen 4 move/],
  ['Gen 6 move', patched(5, (r) => { r.move.name = 'Moonblast'; }), /Unknown Gen 5 move/],
  ['Gen 5 ability in Gen 4', patched(4, (r) => { r.attacker.ability = 'Sheer Force'; }), /Unknown Gen 4 ability/],
  ['nonsense ability', patched(5, (r) => { r.attacker.ability = 'Not An Ability'; }), /Unknown Gen 5 ability/],
  ['Gem in Gen 4', patched(4, (r) => { r.attacker.item = 'Dragon Gem'; }), /Unknown Gen 4 item/],
  ['Assault Vest in Gen 5', patched(5, (r) => { r.attacker.item = 'Assault Vest'; }), /Unknown Gen 5 item/],
  ['unknown nature', patched(4, (r) => { r.attacker.nature = 'Brash'; }), /nature/],
  ['level 0', patched(4, (r) => { r.attacker.level = 0; }), /level/],
  ['level 101', patched(4, (r) => { r.attacker.level = 101; }), /level/],
  ['fractional level', patched(4, (r) => { r.attacker.level = 50.5; }), /level/],
  ['string level', patched(4, (r) => { r.attacker.level = '50'; }), /level/],
  ['NaN stat (not JSON)', '{"gen":4,"attacker":{"species":"Garchomp","level":NaN}}', /JSON|token/],
  ['IV 32', patched(4, (r) => { r.attacker.ivs = { atk: 32 }; }), /ivs\.atk/],
  ['negative EV', patched(4, (r) => { r.attacker.evs = { atk: -4 }; }), /evs\.atk/],
  ['EV total over 510', patched(4, (r) => { r.attacker.evs = { atk: 252, spe: 252, hp: 252 }; }), /exceeds 510/],
  ['boost +7', patched(4, (r) => { r.attacker.boosts = { atk: 7 }; }), /boosts\.atk/],
  ['HP boost', patched(4, (r) => { r.attacker.boosts = { hp: 1 }; }), /Unsupported attacker\.boosts/],
  ['liveStats 0', patched(4, (r) => { r.attacker.liveStats = { atk: 0 }; }), /liveStats\.atk/],
  ['liveStats 1000', patched(4, (r) => { r.attacker.liveStats = { atk: 1000 }; }), /liveStats\.atk/],
  ['curHP above max', patched(4, (r) => { r.defender.curHP = 999; }), /curHP/],
  ['curHP 0', patched(4, (r) => { r.defender.curHP = 0; }), /curHP/],
  ['unknown status', patched(4, (r) => { r.attacker.status = 'burn'; }), /status/],
  ['Fairy type without the flag', patched(4, (r) => { r.defender.overrides = { types: ['Fairy'] }; }), /allowFairyOverride/],
  ['Fairy move without the flag', patched(5, (r) => { r.move.overrides = { type: 'Fairy' }; }), /allowFairyOverride/],
  ['Fairy with the flag false', patched(4, (r) => { r.allowFairyOverride = false; r.defender.overrides = { types: ['Fairy'] }; }), /allowFairyOverride/],
  ['non-boolean Fairy flag', patched(4, (r) => { r.allowFairyOverride = 1; }), /boolean/],
  ['type override ???', patched(4, (r) => { r.defender.overrides = { types: ['???'] }; }), /not a Gen 4 type/],
  ['repeated type', patched(4, (r) => { r.defender.overrides = { types: ['Fire', 'Fire'] }; }), /repeat/],
  ['three types', patched(4, (r) => { r.defender.overrides = { types: ['Fire', 'Water', 'Ice'] }; }), /one or two/],
  ['partial baseStats', patched(4, (r) => { r.attacker.overrides = { baseStats: { atk: 150 } }; }), /required/],
  ['base stat 256', patched(4, (r) => { r.attacker.overrides = { baseStats: { hp: 1, atk: 256, def: 1, spa: 1, spd: 1, spe: 1 } }; }), /baseStats\.atk/],
  ['unknown override', patched(4, (r) => { r.attacker.overrides = { weightkg: 1 }; }), /Unsupported attacker\.overrides/],
  ['unknown override ability', patched(4, (r) => { r.attacker.overrides = { ability: 'Pixilate' }; }), /Unknown Gen 4 ability/],
  ['basePower 0', patched(4, (r) => { r.move.overrides = { basePower: 0 }; }), /basePower/],
  ['basePower 256', patched(4, (r) => { r.move.overrides = { basePower: 256 }; }), /basePower/],
  ['Status category override', patched(4, (r) => { r.move.overrides = { category: 'Status' }; }), /category/],
  ['computed power override', patched(4, (r) => { r.move = { name: 'Gyro Ball', overrides: { basePower: 80 } }; }), /computed/],
  ['status move', patched(4, (r) => { r.move.name = 'Swords Dance'; }), /status move/],
  ['unmodelled move', patched(4, (r) => { r.move.name = 'Counter'; }), /not modelled/],
  ['Present without power', patched(4, (r) => { r.move.name = 'Present'; }), /basePower is required/],
  ['Return without friendship', patched(4, (r) => { r.move.name = 'Return'; }), /friendship/],
  ['Hidden Power without IVs', patched(4, (r) => { r.move.name = 'Hidden Power'; }), /all six IVs/],
  ['Hidden Power type contradicting the IVs', patched(4, (r) => {
    r.move.name = 'Hidden Power Fire';
    r.attacker.ivs = { hp: 31, atk: 31, def: 31, spa: 31, spd: 31, spe: 31 };
  }), /contradicts/],
  ['multi-hit without hits', patched(4, (r) => { r.move.name = 'Rock Blast'; }), /move\.hits/],
  ['six hits', patched(4, (r) => { r.move = { name: 'Rock Blast', hits: 6 }; }), /move\.hits/],
  ['hits on a single-hit move', patched(4, (r) => { r.move.hits = 2; }), /hits once/],
  ['custom move named like a real one', patched(4, (r) => {
    r.move = { name: 'Outrage', isCustom: true, overrides: { type: 'Dragon', basePower: 1, category: 'Special', target: 'normal' } };
  }), /not a new move/],
  ['incomplete custom move', patched(4, (r) => { r.move = { name: 'Moonblast', isCustom: true, overrides: { type: 'Psychic', category: 'Special' } }; }), /required for a custom move/],
  ['Friend Guard in Gen 4', patched(4, (r) => { r.field = { gameType: D, defenderSide: { isFriendGuard: true } }; }), /isFriendGuard/],
  ['Helping Hand in Singles', patched(5, (r) => { r.field = { attackerSide: { isHelpingHand: true } }; }), /isHelpingHand/],
  ['Helping Hand on the defender', patched(5, (r) => { r.field = { gameType: D, defenderSide: { isHelpingHand: true } }; }), /isHelpingHand/],
  ['four Spikes layers', patched(4, (r) => { r.field = { defenderSide: { spikes: 4 } }; }), /spikes/],
  ['unknown weather', patched(4, (r) => { r.field = { weather: 'Snow' }; }), /weather/],
  ['Rivalry without genders', patched(4, (r) => { r.attacker.ability = 'Rivalry'; }), /Rivalry/],
  ['abilityOn without a toggled ability', patched(4, (r) => { r.attacker.abilityOn = true; }), /abilityOn/],
];
for (const [name, request, pattern] of REJECTED) {
  const out = calc(request);
  check('rejects ' + name, out.success === false && pattern.test(out.error) && !('damage' in out), JSON.stringify(out));
}

console.log('Gen 4-5 calculator: ' + passed + ' passed, ' + failed + ' failed');
process.exit(failed ? 1 : 0);
