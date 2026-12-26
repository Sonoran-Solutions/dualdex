#!/usr/bin/env node
// Champions and Gen 6-9 calculator checks against the SHIPPED artifacts
// (app/src/main/assets/{champions,gen69}_calc_bundle.js), each evaluated in a
// fresh `vm` context the way QuickJS evaluates it. No npm dependencies.
//
//   node tools/calc-bundler/test_champions_and_gen69.js
//
// Expected values never come from the bundles. Every damage case states its
// hand-derived Attack, Defense, power and modifiers, and `rolls()` below is an
// independent implementation of the published Gen 6+ formula:
//   base = floor(floor(floor(2*L/5 + 2) * BP * A / D) / 50) + 2
//        -> spread 3072 -> Parental Bond child -> weather -> crit floor(x1.5)
//   roll = floor(base * r / 100), r = 85..100 -> STAB -> type -> burn -> final
// where "-> m" multiplies by m/4096 and rounds half down.
// Stats: Champions HP = B + SP + 75, other = floor((B + SP + 20) * nature);
//        main series = floor(floor((2*B + IV + floor(EV/4)) * L / 100 + 5) * nature).
'use strict';

const fs = require('fs');
const path = require('path');
const vm = require('vm');

const ASSETS = path.join(__dirname, '..', '..', 'app', 'src', 'main', 'assets');
function load(name) {
  const sandbox = {};
  vm.createContext(sandbox);
  vm.runInContext(fs.readFileSync(path.join(ASSETS, name), 'utf8'), sandbox, { filename: name });
  return (request) => {
    const text = sandbox.DualDexCalc.calculateDamage(typeof request === 'string' ? request : JSON.stringify(request));
    if (typeof text !== 'string') throw new Error('calculateDamage must return a JSON string');
    return JSON.parse(text);
  };
}
const champions = load('champions_calc_bundle.js');
const gen69 = load('gen69_calc_bundle.js');

let passed = 0;
let failed = 0;
function check(name, condition, detail) {
  if (condition) {
    passed++;
  } else {
    failed++;
    console.log('  [FAIL] ' + name + (detail === undefined ? '' : ': ' + detail));
  }
}
const same = (a, b) => JSON.stringify(a) === JSON.stringify(b);

const mul = (x, m) => Math.floor((x * m + 2047) / 4096);
const chain = (mods) => mods.reduce((acc, m) => Math.floor((acc * m + 2048) / 4096), 4096);
/** a / d / bp take their own modifier lists, already in application order. */
function rolls(c) {
  const bp = Math.max(1, mul(c.bp, chain(c.bpMods || [])));
  const a = Math.max(1, mul(c.a, chain(c.aMods || [])));
  const d = Math.max(1, mul(c.d, chain(c.dMods || [])));
  let base = Math.floor(Math.floor((Math.floor((2 * (c.level || 50)) / 5 + 2) * bp * a) / d) / 50) + 2;
  if (c.spread) base = mul(base, 3072);
  if (c.child) base = mul(base, c.child);
  if (c.weather) base = mul(base, c.weather);
  if (c.crit) base = Math.floor(base * 1.5);
  const out = [];
  for (let r = 85; r <= 100; r++) {
    let x = Math.floor((base * r) / 100);
    x = Math.floor(mul(x, c.stab || 4096) * (c.eff === undefined ? 1 : c.eff));
    if (c.burn) x = Math.floor(x / 2);
    out.push(mul(Math.max(1, x), chain(c.final || [])) || 1);
  }
  return out;
}
const STAB = 6144;
const DOUBLE = 8192;

/** expected: `rolls()` input, or an array of them for multi-strike moves, plus optional field checks. */
function damageCase(calc, name, request, expected, extra) {
  const r = calc(request);
  check(name + ' succeeds', r.success === true, r.error);
  if (!r.success) return r;
  const wanted = (Array.isArray(expected) ? expected : [expected]).map(rolls);
  check(name + ' 16 rolls', same(r.damageByHit, wanted), JSON.stringify(r.damageByHit) + ' expected ' + JSON.stringify(wanted));
  const min = wanted.reduce((s, w) => s + w[0], 0);
  const max = wanted.reduce((s, w) => s + w[15], 0);
  check(name + ' range', r.minDamage === min && r.maxDamage === max && same(r.range, [min, max]));
  for (const [key, value] of Object.entries(extra || {})) check(name + ' ' + key, same(r[key], value), JSON.stringify(r[key]));
  return r;
}
function rejects(calc, name, request, pattern) {
  const r = calc(request);
  check('rejects ' + name, r.success === false && pattern.test(r.error), JSON.stringify(r).slice(0, 200));
}

// ---------------------------------------------------------------------------
// Champions: stats
// ---------------------------------------------------------------------------
const NEUTRAL = { nature: 'Serious' };
const mon = (species, ability, extra) => Object.assign({ species, ability }, NEUTRAL, extra);
const sp = (attacker, defender, move, field) => ({
  mode: 'champions_sp', attacker, defender, move: typeof move === 'string' ? { name: move } : move, field: field || {},
});
const ev = (attacker, defender, move, field) => Object.assign(sp(attacker, defender, move, field), { mode: 'gen9_ev' });

// Garchomp 108/130/95/80/85/102, Jolly 2 HP / 32 Atk / 32 Spe (the classic 32/32/2):
//   HP 108+2+75 = 185, Atk 130+32+20 = 182, Def 115, SpA floor(100*0.9) = 90, SpD 105, Spe floor(154*1.1) = 169
const GARCHOMP = mon('Garchomp', 'Rough Skin', { nature: 'Jolly', sps: { hp: 2, atk: 32, spe: 32 } });
// Incineroar 95/115/90/80/90/60, 32 HP: HP 202, Atk 135, Def 110, SpA 100, SpD 110, Spe 80
const INCINEROAR = mon('Incineroar', 'Blaze', { sps: { hp: 32 } });
{
  const r = champions(sp(GARCHOMP, INCINEROAR, 'Protect'));
  check('SP 32/32/2 is legal (516 EV equivalent)', r.success === true, r.error);
  check('SP stats Garchomp', same(r.attacker.stats, { hp: 185, atk: 182, def: 115, spa: 90, spd: 105, spe: 169 }), JSON.stringify(r.attacker));
  check('SP stats Incineroar', same(r.defender.stats, { hp: 202, atk: 135, def: 110, spa: 100, spd: 110, spe: 80 }), JSON.stringify(r.defender));
  check('Champions is flat level 50', r.attacker.level === 50 && r.defender.level === 50);
  check('status move deals 0', r.maxDamage === 0 && r.desc === '');
}
{
  // Every SP value, every nature direction, on both a HP and a non-HP stat.
  let ok = true;
  for (let n = 0; n <= 32; n++) {
    for (const [nature, percent] of [['Adamant', 110], ['Serious', 100], ['Modest', 90]]) {
      const r = champions(sp(mon('Garchomp', 'Rough Skin', { nature, sps: { hp: n, atk: n } }), INCINEROAR, 'Protect'));
      ok = ok && r.success && r.attacker.stats.hp === 108 + n + 75 && r.attacker.stats.atk === Math.floor(((130 + n + 20) * percent) / 100);
    }
  }
  check('SP formula for every SP 0..32 x nature +/0/-', ok);
}
{
  const r = champions(sp(mon('Shedinja', 'Wonder Guard', { sps: { hp: 32 } }), INCINEROAR, 'Protect'));
  check('Shedinja HP is always 1', r.success && r.attacker.stats.hp === 1, JSON.stringify(r));
}

// ---------------------------------------------------------------------------
// Champions: Doubles
// ---------------------------------------------------------------------------
// Earthquake, 100 BP, STAB, Ground vs Fire/Dark x2: A 182, D 110
const EQ = { bp: 100, a: 182, d: 110, stab: STAB, eff: 2 };
const quake = (move, field, atk, def) => sp(Object.assign({}, GARCHOMP, atk), Object.assign({}, INCINEROAR, def), move || 'Earthquake', field);
damageCase(champions, 'Doubles spread x0.75', quake(), Object.assign({ spread: true }, EQ), { isSpread: true, ruleset: 'champions_sp' });
damageCase(champions, 'one remaining target is not reduced', quake({ name: 'Earthquake', hitsSingleTarget: true }), EQ, { isSpread: false });
damageCase(champions, 'Singles is not reduced', quake(null, { gameType: 'Singles' }), EQ, { isSpread: false });
damageCase(champions, 'single-target move in Doubles', quake('High Horsepower'), Object.assign({}, EQ, { bp: 95 }), { isSpread: false });
damageCase(champions, 'Helping Hand x1.5', quake(null, { attackerSide: { isHelpingHand: true } }), Object.assign({ spread: true, bpMods: [6144] }, EQ));
damageCase(champions, 'Friend Guard x0.75', quake(null, { defenderSide: { isFriendGuard: true } }), Object.assign({ spread: true, final: [3072] }, EQ));
damageCase(champions, 'Doubles Reflect 2732/4096', quake(null, { defenderSide: { isReflect: true } }), Object.assign({ spread: true, final: [2732] }, EQ));
damageCase(champions, 'Singles Reflect x0.5', quake(null, { gameType: 'Singles', defenderSide: { isReflect: true } }), Object.assign({ final: [2048] }, EQ));
damageCase(champions, 'Aurora Veil does not stack with Reflect', quake(null, { defenderSide: { isReflect: true, isAuroraVeil: true } }), Object.assign({ spread: true, final: [2732] }, EQ));
damageCase(champions, 'crit x1.5 ignores Reflect', quake({ name: 'Earthquake', isCrit: true }, { defenderSide: { isReflect: true } }), Object.assign({ spread: true, crit: true }, EQ));
damageCase(champions, 'burn halves', quake(null, {}, { status: 'brn' }), Object.assign({ spread: true, burn: true }, EQ));
damageCase(champions, '+1 Attack', quake(null, {}, { boosts: { atk: 1 } }), Object.assign({ spread: true }, EQ, { a: 273 }));
damageCase(champions, 'Grassy Terrain halves Earthquake', quake(null, { terrain: 'Grassy' }), Object.assign({ spread: true, bpMods: [2048] }, EQ));
damageCase(champions, 'Life Orb 5324/4096', quake(null, {}, { item: 'Life Orb' }), Object.assign({ spread: true, final: [5324] }, EQ));
// Ruin: Sword lowers Def, Tablets lowers Atk; both as an ally's field aura
damageCase(champions, 'Sword of Ruin', quake(null, { isSwordOfRuin: true }), Object.assign({ spread: true, dMods: [3072] }, EQ));
damageCase(champions, 'Tablets of Ruin', quake(null, { isTabletsOfRuin: true }), Object.assign({ spread: true, aMods: [3072] }, EQ));
check('Light Screen does not affect a physical hit', same(champions(quake(null, { defenderSide: { isLightScreen: true } })).damage, champions(quake()).damage));
check('Protect blocks', champions(quake(null, { defenderSide: { isProtected: true } })).maxDamage === 0);

// Chi-Yu 55/80/80/135/120/100, Modest 32 SpA: SpA floor(187*1.1) = 205. Heat Wave 95 BP vs Incineroar SpD 110: Fire resists x0.5
const CHI_YU = mon('Chi-Yu', 'Beads of Ruin', { nature: 'Modest', sps: { spa: 32 } });
const HEAT = { bp: 95, a: 205, d: 110, dMods: [3072], spread: true, stab: STAB, eff: 0.5 };
damageCase(champions, 'Beads of Ruin ability', sp(CHI_YU, INCINEROAR, 'Heat Wave'), HEAT);
damageCase(champions, 'Beads of Ruin + Vessel of Ruin', sp(CHI_YU, INCINEROAR, 'Heat Wave', { isVesselOfRuin: true }), Object.assign({ aMods: [3072] }, HEAT));
damageCase(champions, 'Sun x1.5 Fire', sp(CHI_YU, INCINEROAR, 'Heat Wave', { weather: 'Sun' }), Object.assign({ weather: 6144 }, HEAT));
damageCase(champions, 'Rain x0.5 Fire', sp(CHI_YU, INCINEROAR, 'Heat Wave', { weather: 'Rain' }), Object.assign({ weather: 2048 }, HEAT));
damageCase(champions, 'Light Screen in Doubles', sp(CHI_YU, INCINEROAR, 'Heat Wave', { defenderSide: { isLightScreen: true } }), Object.assign({ final: [2732] }, HEAT));
// Snow: Ice-type Def x1.5. Abomasnow Def 75+20 = 95 -> 142; Ground vs Grass/Ice = x0.5
damageCase(champions, 'Snow x1.5 Ice Def', sp(GARCHOMP, mon('Abomasnow', 'Soundproof'), 'Earthquake', { weather: 'Snow' }),
  { bp: 100, a: 182, d: 142, spread: true, stab: STAB, eff: 0.5 });

// ---------------------------------------------------------------------------
// Champions: Tera
// ---------------------------------------------------------------------------
const tera = (teraType, move, extra) => sp(Object.assign({ teraType }, GARCHOMP), INCINEROAR, Object.assign({ name: move }, extra));
{
  const r = damageCase(champions, 'Tera STAB on an original type x2', tera('Ground', 'Earthquake'), Object.assign({ spread: true }, EQ, { stab: DOUBLE }));
  check('Tera is flagged as hypothetical', r.assumptions.some((a) => /hypothetical/.test(a)), JSON.stringify(r.assumptions));
}
damageCase(champions, 'Tera into another type keeps original STAB x1.5', tera('Fire', 'Earthquake'), Object.assign({ spread: true }, EQ));
// Rock Slide 75 BP, Rock vs Fire/Dark x2
damageCase(champions, 'Tera STAB on a new type x1.5', tera('Rock', 'Rock Slide'), { bp: 75, a: 182, d: 110, spread: true, stab: STAB, eff: 2 });
damageCase(champions, 'Stellar first use, original type x2', tera('Stellar', 'Earthquake', { isStellarFirstUse: true }), Object.assign({ spread: true }, EQ, { stab: DOUBLE }));
damageCase(champions, 'Stellar first use, other type 4915/4096', tera('Stellar', 'Rock Slide', { isStellarFirstUse: true }), { bp: 75, a: 182, d: 110, spread: true, stab: 4915, eff: 2 });
damageCase(champions, 'Stellar already used', tera('Stellar', 'Rock Slide'), { bp: 75, a: 182, d: 110, spread: true, eff: 2 });
damageCase(champions, 'defensive Tera replaces the type chart', sp(GARCHOMP, Object.assign({ teraType: 'Grass' }, INCINEROAR), 'Earthquake'),
  Object.assign({ spread: true }, EQ, { eff: 0.5 }));

// ---------------------------------------------------------------------------
// Champions: Mega Evolution and Champions-only data
// ---------------------------------------------------------------------------
const mega = (species, megaForm, extra) => Object.assign({ species, megaForm }, NEUTRAL, extra);
{
  // Charizard-Mega-X 78/130/111/130/85/100 Fire/Dragon, Tough Claws. Atk 130+32+20 = 182. Flare Blitz 120 BP contact.
  const r = damageCase(champions, 'Mega Charizard X', sp(mega('Charizard', 'Charizard-Mega-X', { sps: { atk: 32 } }), INCINEROAR, 'Flare Blitz'),
    { bp: 120, bpMods: [5325], a: 182, d: 110, stab: STAB, eff: 0.5 });
  check('Mega swaps types, ability and stone', same([r.attacker.types, r.attacker.ability, r.attacker.item], [['Fire', 'Dragon'], 'Tough Claws', 'Charizardite X']), JSON.stringify(r.attacker));
  check('Mega swaps base stats', same(r.attacker.baseStats, { hp: 78, atk: 130, def: 111, spa: 130, spd: 85, spe: 100 }));
  check('Mega Y is a different form', same(champions(sp(mega('Charizard', 'Charizard-Mega-Y'), INCINEROAR, 'Protect')).attacker.types, ['Fire', 'Flying']));
}
{
  // Champions Mega Starmie has 100 base Attack (not 140) and Huge Power: 120 x2 = 240. Liquidation 85 BP, Water vs Fire/Dark x2.
  const r = damageCase(champions, 'Mega Starmie', sp(mega('Starmie', 'Starmie-Mega'), INCINEROAR, 'Liquidation'), { bp: 85, a: 120, aMods: [DOUBLE], d: 110, stab: STAB, eff: 2 });
  check('Mega Starmie Champions Attack', r.attacker.baseStats.atk === 100);
}
{
  // Dragonize: Mega Feraligatr 160 Atk -> 180, Body Slam 85 BP Normal -> Dragon x1.2, STAB (Water/Dragon) vs Fire/Dark x1
  const r = damageCase(champions, 'Dragonize', sp(mega('Feraligatr', 'Feraligatr-Mega'), INCINEROAR, 'Body Slam'),
    { bp: 85, bpMods: [4915], a: 180, d: 110, stab: STAB }, { moveType: 'Dragon' });
  check('Dragonize reports the real item and ability', r.attacker.item === 'Feraligite' && r.attacker.ability === 'Dragonize' && !/Dragon Fang/.test(r.desc), r.desc);
}
{
  // Fire Mane: Mega Pyroar SpA 129+20 = 149 x1.5. Flamethrower 90 BP vs Garchomp SpD 105: Fire vs Dragon/Ground x0.5
  const r = damageCase(champions, 'Fire Mane', sp(mega('Pyroar', 'Pyroar-Mega'), GARCHOMP, 'Flamethrower'), { bp: 90, a: 149, aMods: [6144], d: 105, stab: STAB, eff: 0.5 });
  check('Fire Mane is named in the description', /Fire Mane/.test(r.desc) && !/Flash Fire/.test(r.desc), r.desc);
}
// Mega Sol: Mega Meganium (Grass/Fairy) SpA 143+20 = 163. Solar Beam keeps its 120 BP in Sand; Weather Ball becomes a 100 BP Fire move with the sun boost and no STAB.
damageCase(champions, 'Mega Sol Weather Ball', sp(mega('Meganium', 'Meganium-Mega'), GARCHOMP, 'Weather Ball'), { bp: 100, a: 163, d: 105, weather: 6144, eff: 0.5 }, { moveType: 'Fire' });
damageCase(champions, 'Mega Sol Solar Beam in Sand', sp(mega('Meganium', 'Meganium-Mega'), GARCHOMP, 'Solar Beam', { weather: 'Sand' }), { bp: 120, a: 163, d: 105, stab: STAB });
check('Eelevate is immune to Ground', champions(sp(GARCHOMP, mega('Eelektross', 'Eelektross-Mega'), 'Earthquake')).maxDamage === 0);
// Aura Guard: Mega Lucario Z Def 70+20 = 90, Fighting/Steel: Dragon x0.5. Dragon Claw makes contact.
damageCase(champions, 'Aura Guard halves contact', sp(GARCHOMP, mega('Lucario', 'Lucario-Mega-Z'), 'Dragon Claw'), { bp: 80, a: 182, d: 90, stab: STAB, eff: 0.5, final: [2048] });
damageCase(champions, 'Champions move rebalance (Beak Blast 120)', sp(mon('Toucannon', 'Keen Eye'), INCINEROAR, 'Beak Blast'), { bp: 120, a: 140, d: 110, stab: STAB });
damageCase(champions, 'gen9_ev keeps Beak Blast at 100', ev(mon('Toucannon', 'Keen Eye'), mon('Incineroar', 'Blaze'), 'Beak Blast'), { bp: 100, a: 140, d: 110, stab: STAB }, { ruleset: 'gen9_ev' });

// ---------------------------------------------------------------------------
// Champions: speed
// ---------------------------------------------------------------------------
{
  // Garchomp 169. Rotom-Wash 86 Spe -> 106. Icy Wind: 169 -> floor(169*2/3) = 112.
  const rotom = mon('Rotom-Wash', 'Levitate');
  let s = champions(sp(rotom, GARCHOMP, 'Icy Wind')).speed;
  check('Icy Wind drops Speed one stage', s.attacker === 106 && s.defender === 169 && s.first === 'defender' && s.defenderAfterMove === 112 && s.firstAfterMove === 'defender', JSON.stringify(s));
  s = champions(sp(rotom, GARCHOMP, 'Electroweb')).speed;
  check('Electroweb into a Ground type has no effect', s.defenderAfterMove === undefined, JSON.stringify(s));
  s = champions(sp(rotom, INCINEROAR, 'Electroweb', { attackerSide: { isTailwind: true } })).speed;
  check('Electroweb + Tailwind', s.attacker === 212 && s.defender === 80 && s.defenderAfterMove === 53, JSON.stringify(s));
  s = champions(sp(rotom, Object.assign({}, INCINEROAR, { item: 'Clear Amulet' }), 'Icy Wind')).speed;
  check('Clear Amulet blocks the drop', s.defenderAfterMove === undefined);
  s = champions(sp(rotom, GARCHOMP, 'Protect', { isTrickRoom: true })).speed;
  check('Trick Room reverses the order', s.first === 'attacker' && s.isTrickRoom === true, JSON.stringify(s));
  s = champions(sp(rotom, rotom, 'Protect')).speed;
  check('equal Speed is a tie', s.first === 'tie');
  s = champions(sp(Object.assign({}, GARCHOMP, { item: 'Choice Scarf' }), Object.assign({}, GARCHOMP, { status: 'par' }), 'Protect')).speed;
  check('Choice Scarf x1.5 (half rounds down) and paralysis x0.5', s.attacker === 253 && s.defender === 84, JSON.stringify(s));
  // Regieleki 200+32+20 = 252, Timid 277; +6 = 1108; Scarf + Tailwind = 3324. Champions has no 1809 wrap-around: slower is always first in Trick Room.
  const fast = mon('Regieleki', 'Transistor', { nature: 'Timid', sps: { spe: 32 }, item: 'Choice Scarf', boosts: { spe: 6 } });
  s = champions(sp(fast, INCINEROAR, 'Protect', { isTrickRoom: true, attackerSide: { isTailwind: true } })).speed;
  check('Champions Trick Room does not wrap at 1809 Speed', s.attacker === 3324 && s.first === 'defender', JSON.stringify(s));
  // Main series: 10000 - 3324 = 6676 stays below 8192, so it does move first. 252 EVs give the same 277.
  const fastEv = mon('Regieleki', 'Transistor', { nature: 'Timid', evs: { spe: 252 }, item: 'Choice Scarf', boosts: { spe: 6 } });
  s = champions(ev(fastEv, mon('Incineroar', 'Blaze'), 'Protect', { isTrickRoom: true, attackerSide: { isTailwind: true } })).speed;
  check('gen9_ev Trick Room wraps at 1809 Speed', s.attacker === 3324 && s.first === 'attacker', JSON.stringify(s));
}
{
  // Flutter Mane 55/55/55/135/135/135, 32 Spe: Spe 187 is highest -> x1.5 = 280 (half rounds down) in sun or with Booster Energy
  const mane = mon('Flutter Mane', 'Protosynthesis', { sps: { spe: 32 } });
  check('Protosynthesis Speed in sun', champions(sp(mane, INCINEROAR, 'Protect', { weather: 'Sun' })).speed.attacker === 280);
  check('Protosynthesis inactive without a trigger', champions(sp(mane, INCINEROAR, 'Protect')).speed.attacker === 187);
  // 32 SpA instead: SpA 187 x5325/4096. Moonblast 95 BP, Fairy vs Fire/Dark: 0.5 * 2 = 1
  damageCase(champions, 'Protosynthesis SpA', sp(mon('Flutter Mane', 'Protosynthesis', { sps: { spa: 32 }, item: 'Booster Energy' }), INCINEROAR, 'Moonblast'),
    { bp: 95, a: 187, aMods: [5325], d: 110, stab: STAB });
  // Iron Hands 154/140/108/50/68/50, 32 Atk = 192 in Electric Terrain. Drain Punch 75 BP, Fighting vs Fire/Dark x2
  damageCase(champions, 'Quark Drive Atk', sp(mon('Iron Hands', 'Quark Drive', { sps: { atk: 32 } }), INCINEROAR, 'Drain Punch', { terrain: 'Electric' }),
    { bp: 75, a: 192, aMods: [5325], d: 110, stab: STAB, eff: 2 });
}

// gen9_ev: level 50 Garchomp 252 Atk Jolly = floor((260+31+63)/2)+5 = 182, same stat as 32 SP
damageCase(champions, 'gen9_ev mode', ev(mon('Garchomp', 'Rough Skin', { nature: 'Jolly', evs: { atk: 252, spe: 252, hp: 4 } }), mon('Incineroar', 'Blaze', { evs: { hp: 252 } }), 'Earthquake'),
  Object.assign({ spread: true }, EQ));

// ---------------------------------------------------------------------------
// Champions: fail closed
// ---------------------------------------------------------------------------
const badMon = (extra) => sp(Object.assign({}, GARCHOMP, extra), INCINEROAR, 'Earthquake');
rejects(champions, '33 SP', badMon({ sps: { atk: 33 } }), /0\.\.32/);
rejects(champions, 'negative SP', badMon({ sps: { atk: -1 } }), /0\.\.32/);
rejects(champions, 'fractional SP', badMon({ sps: { atk: 1.5 } }), /0\.\.32/);
rejects(champions, '67 SP total', badMon({ sps: { atk: 32, spe: 32, hp: 3 } }), /total 67 exceeds 66/);
rejects(champions, 'EVs in SP mode', badMon({ evs: { atk: 252 } }), /Unsupported attacker field: "evs"/);
rejects(champions, 'IVs in SP mode', badMon({ ivs: { atk: 0 } }), /Unsupported attacker field: "ivs"/);
rejects(champions, 'level 100 in SP mode', badMon({ level: 100 }), /always 50/);
rejects(champions, 'SPs in EV mode', ev(GARCHOMP, mon('Incineroar', 'Blaze'), 'Earthquake'), /Unsupported attacker field: "sps"/);
rejects(champions, 'EV total 511+', ev(mon('Garchomp', 'Rough Skin', { evs: { atk: 252, spe: 252, hp: 12 } }), mon('Incineroar', 'Blaze'), 'Earthquake'), /exceeds 510/);
rejects(champions, 'missing mode', { attacker: GARCHOMP, defender: INCINEROAR, move: { name: 'Earthquake' } }, /mode must be one of/);
rejects(champions, 'unlisted Mega', badMon({ megaForm: 'Garchomp-Mega-X' }), /not a Champions Mega/);
rejects(champions, 'inherited name as Mega', badMon({ megaForm: 'constructor' }), /not a Champions Mega/);
rejects(champions, 'Mega of another species', badMon({ megaForm: 'Lucario-Mega', ability: undefined }), /needs species Lucario/);
rejects(champions, 'Mega with the wrong stone', sp(mega('Charizard', 'Charizard-Mega-X', { item: 'Charizardite Y' }), INCINEROAR, 'Protect'), /needs Charizardite X/);
rejects(champions, 'Mega with the wrong ability', sp(mega('Charizard', 'Charizard-Mega-X', { ability: 'Blaze' }), INCINEROAR, 'Protect'), /always has Tough Claws/);
rejects(champions, 'Mega + Tera', sp(mega('Charizard', 'Charizard-Mega-X', { teraType: 'Fire' }), INCINEROAR, 'Protect'), /both Mega Evolved and Terastallized/);
rejects(champions, 'Mega form as species', sp(mon('Charizard-Mega-X', 'Tough Claws'), INCINEROAR, 'Protect'), /megaForm/);
rejects(champions, 'Mega in gen9_ev', ev(mega('Charizard', 'Charizard-Mega-X'), mon('Incineroar', 'Blaze'), 'Protect'), /not available in gen9_ev/);
rejects(champions, 'unknown Tera Type', badMon({ teraType: 'Shadow' }), /Unknown attacker\.teraType/);
rejects(champions, 'Stellar first use without Stellar', quake({ name: 'Earthquake', isStellarFirstUse: true }), /needs attacker\.teraType Stellar/);
rejects(champions, 'boostedStat without a Paradox ability', badMon({ boostedStat: 'atk' }), /requires Protosynthesis/);
rejects(champions, 'Hail', quake(null, { weather: 'Hail' }), /field\.weather must be one of/);
rejects(champions, 'Helping Hand in Singles', quake(null, { gameType: 'Singles', attackerSide: { isHelpingHand: true } }), /requires Doubles/);
rejects(champions, 'unknown field flag', quake(null, { isSunny: true }), /Unsupported field field/);
rejects(champions, 'non-boolean flag', quake(null, { isTrickRoom: 1 }), /must be a boolean/);
rejects(champions, 'boost +7', badMon({ boosts: { atk: 7 } }), /-6\.\.6/);
rejects(champions, 'curHP above max', badMon({ curHP: 186 }), /1\.\.185/);
rejects(champions, 'curHP 0', badMon({ curHP: 0 }), /1\.\.185/);
rejects(champions, 'unknown species', badMon({ species: 'Missingno-X' }), /Unknown attacker\.species/);
rejects(champions, 'inherited name as species', badMon({ species: 'constructor' }), /Unknown attacker\.species/);
rejects(champions, 'unknown item', badMon({ item: 'Not An Item' }), /Unknown attacker\.item/);
rejects(champions, 'unknown move', quake('Not A Move'), /Unknown move\.name/);
rejects(champions, 'hits on a single-hit move', quake({ name: 'Earthquake', hits: 3 }), /move\.hits/);
rejects(champions, 'Piercing Drill through Protect', sp(mega('Excadrill', 'Excadrill-Mega'), INCINEROAR, 'Drill Run', { defenderSide: { isProtected: true } }), /not modelled/);
for (const raw of ['{not json', 'null', '[]', '']) rejects(champions, 'malformed ' + JSON.stringify(raw), raw, /./);

// ---------------------------------------------------------------------------
// Gen 6-9 (level 50, 31 IVs, 0 EVs unless stated: other = B + 20, HP = B + 75)
// ---------------------------------------------------------------------------
const g = (gen, attacker, defender, move, field) => ({ gen, attacker, defender, move: typeof move === 'string' ? { name: move } : move, field: field || {} });
const PIXIE = mon('Sylveon', 'Pixilate'); // SpA 110+20 = 130
const CHOMP = mon('Garchomp', 'Rough Skin'); // Atk 150, Def 115, SpD 105, Dragon/Ground

for (const [gen, ruleset] of [[6, 'gen6_xy_oras'], [7, 'gen7_sm_usum'], [8, 'gen8_swsh_bdsp'], [9, 'gen9_sv']]) {
  damageCase(gen69, 'Gen ' + gen + ' Fairy hits Dragon x2', g(gen, PIXIE, CHOMP, 'Moonblast'), { bp: 95, a: 130, d: 105, stab: STAB, eff: 2 }, { ruleset, gen });
  check('Gen ' + gen + ' Dragon cannot hit Fairy', gen69(g(gen, CHOMP, PIXIE, 'Dragon Claw')).maxDamage === 0);
  // -ate: x1.3 (5325) in Gen 6, x1.2 (4915) from Gen 7. Swift 60 BP Normal -> Fairy
  damageCase(gen69, 'Gen ' + gen + ' Pixilate', g(gen, PIXIE, CHOMP, 'Swift'), { bp: 60, bpMods: [gen === 6 ? 5325 : 4915], a: 130, d: 105, stab: STAB, eff: 2 }, { moveType: 'Fairy' });
  damageCase(gen69, 'Gen ' + gen + ' crit x1.5', g(gen, PIXIE, CHOMP, { name: 'Moonblast', isCrit: true }), { bp: 95, a: 130, d: 105, crit: true, stab: STAB, eff: 2 });
  // Grounded terrain: x1.5 (6144) in Gen 6-7, x1.3 (5325) from Gen 8. Jolteon SpA 130 Thunderbolt 90 vs Sylveon SpD 150
  damageCase(gen69, 'Gen ' + gen + ' Electric Terrain', g(gen, mon('Jolteon', 'Volt Absorb'), PIXIE, 'Thunderbolt', { terrain: 'Electric' }),
    { bp: 90, bpMods: [gen <= 7 ? 6144 : 5325], a: 130, d: 150, stab: STAB });
  damageCase(gen69, 'Gen ' + gen + ' Doubles spread', g(gen, CHOMP, PIXIE, 'Earthquake', { gameType: 'Doubles' }), { bp: 100, a: 150, d: 85, spread: true, stab: STAB });
}
for (const [gen, child] of [[6, 2048], [7, 1024]]) {
  // Mega Kangaskhan Atk 125+20 = 145. Body Slam 85 BP; the child strike is x0.5 in Gen 6, x0.25 in Gen 7
  const hit = { bp: 85, a: 145, d: 115, stab: STAB };
  const r = damageCase(gen69, 'Gen ' + gen + ' Parental Bond', g(gen, mega('Kangaskhan', 'Kangaskhan-Mega'), CHOMP, 'Body Slam'), [hit, Object.assign({ child }, hit)]);
  check('Gen ' + gen + ' two strikes, no single roll table', r.damage === null && r.attacker.item === 'Kangaskhanite');
}
{
  const r = gen69(g(6, mon('Kyogre', 'Drizzle', { item: 'Blue Orb' }), CHOMP, 'Protect'));
  check('an orb alone does not transform', r.success && r.attacker.species === 'Kyogre');
  const p = gen69(g(6, { species: 'Kyogre', megaForm: 'Kyogre-Primal', nature: 'Serious' }, CHOMP, 'Protect'));
  check('Primal Reversion', p.success && p.attacker.ability === 'Primordial Sea' && p.attacker.baseStats.spa === 180, JSON.stringify(p));
}
// Gen 7: Z-Moves. Thunderbolt 90 -> Gigavolt Havoc 175. Raichu-Alola SpA 95+20 = 115, Electric/Psychic; Sylveon SpD 150
damageCase(gen69, 'Gen 7 Z-Move', g(7, mon('Raichu-Alola', 'Surge Surfer', { item: 'Electrium Z' }), PIXIE, { name: 'Thunderbolt', useZ: true }),
  { bp: 175, a: 115, d: 150, stab: STAB }, { moveName: 'Gigavolt Havoc', movePower: 175 });
damageCase(gen69, 'Gen 7 signature Z-Move', g(7, mon('Raichu-Alola', 'Surge Surfer', { item: 'Aloraichium Z' }), PIXIE, { name: 'Thunderbolt', useZ: true }),
  { bp: 175, a: 115, d: 150, stab: STAB }, { moveName: 'Stoked Sparksurfer' });
damageCase(gen69, 'Gen 7 Aurora Veil', g(7, CHOMP, PIXIE, 'Earthquake', { defenderSide: { isAuroraVeil: true } }), { bp: 100, a: 150, d: 85, stab: STAB, final: [2048] });
check('Gen 7 Beast Boost holder', gen69(g(7, mon('Kartana', 'Beast Boost', { boosts: { atk: 1 } }), PIXIE, 'Leaf Blade')).success);
check('Gen 7 Alolan form typing', same(gen69(g(7, mon('Marowak-Alola', 'Rock Head'), PIXIE, 'Protect')).attacker.types, ['Fire', 'Ghost']));
{
  // Gen 8: Dynamax doubles HP (Garchomp 183 -> 366). Earthquake 100 -> Max Quake 130
  const max = mon('Garchomp', 'Rough Skin', { isDynamaxed: true });
  const r = damageCase(gen69, 'Gen 8 Max Move', g(8, max, mon('Sylveon', 'Pixilate', { isDynamaxed: true }), 'Earthquake'), { bp: 130, a: 150, d: 85, stab: STAB }, { moveName: 'Max Quake' });
  check('Gen 8 Dynamax HP x2', r.attacker.maxHP === 366 && r.attacker.stats.hp === 183 && r.defender.maxHP === 340, JSON.stringify(r.defender));
  check('Gen 8 Dynamax Level 0 HP x1.5', gen69(g(8, CHOMP, mon('Sylveon', 'Pixilate', { isDynamaxed: true, dynamaxLevel: 0 }), 'Earthquake')).defender.maxHP === 255);
  check('Gen 8 G-Max Move', gen69(g(8, mon('Charizard-Gmax', 'Blaze', { isDynamaxed: true }), PIXIE, 'Flamethrower')).moveName === 'G-Max Wildfire');
}
// Heavy-Duty Boots keep Multiscale through Stealth Rock. Dragonite Def 115, Dragon Claw 80 BP x2
const nite = (item) => mon('Dragonite', 'Multiscale', { item });
damageCase(gen69, 'Gen 8 Heavy-Duty Boots', g(8, CHOMP, nite('Heavy-Duty Boots'), 'Dragon Claw', { defenderSide: { isSR: true } }), { bp: 80, a: 150, d: 115, stab: STAB, eff: 2, final: [2048] });
damageCase(gen69, 'Gen 8 Stealth Rock breaks Multiscale', g(8, CHOMP, nite('Leftovers'), 'Dragon Claw', { defenderSide: { isSR: true } }), { bp: 80, a: 150, d: 115, stab: STAB, eff: 2 });
check('Gen 8 Galarian form typing', same(gen69(g(8, mon('Slowbro-Galar', 'Regenerator'), PIXIE, 'Protect')).attacker.types, ['Poison', 'Psychic']));
// Gen 9
damageCase(gen69, 'Gen 9 Tera STAB x2', g(9, mon('Garchomp', 'Rough Skin', { teraType: 'Ground' }), PIXIE, 'Earthquake'), { bp: 100, a: 150, d: 85, stab: DOUBLE });
damageCase(gen69, 'Gen 9 Stellar', g(9, mon('Garchomp', 'Rough Skin', { teraType: 'Stellar' }), PIXIE, { name: 'Iron Head', isStellarFirstUse: true }), { bp: 80, a: 150, d: 85, stab: 4915, eff: 2 });
damageCase(gen69, 'Gen 9 Supreme Overlord 3 fainted', g(9, mon('Kingambit', 'Supreme Overlord', { alliesFainted: 3 }), PIXIE, 'Iron Head'), { bp: 80, bpMods: [5325], a: 155, d: 85, stab: STAB, eff: 2 });
damageCase(gen69, 'Gen 9 Sword of Ruin', g(9, mon('Chien-Pao', 'Sword of Ruin'), CHOMP, 'Icicle Crash'), { bp: 85, a: 140, d: 115, dMods: [3072], stab: STAB, eff: 4 });
damageCase(gen69, 'Gen 9 Snow Def x1.5', g(9, CHOMP, mon('Baxcalibur', 'Thermal Exchange'), 'Earthquake', { weather: 'Snow' }), { bp: 100, a: 150, d: 168, stab: STAB });
check('Gen 9 Paldean form typing', same(gen69(g(9, mon('Tauros-Paldea-Aqua', 'Intimidate'), PIXIE, 'Protect')).attacker.types, ['Fighting', 'Water']));
{
  const par = mon('Garchomp', 'Rough Skin', { status: 'par' }); // Spe 122
  check('paralysis quarters Speed in Gen 6, halves it from Gen 7', gen69(g(6, par, PIXIE, 'Protect')).speed.attacker === 30 && gen69(g(7, par, PIXIE, 'Protect')).speed.attacker === 61);
  const r = gen69(g(9, { species: 'Garchomp' }, PIXIE, 'Protect'));
  check('silent engine defaults are reported', r.assumptions.length === 2 && /ability/.test(r.assumptions[0]) && /nature/.test(r.assumptions[1]), JSON.stringify(r.assumptions));
}

const zap = (item, extra) => g(7, mon('Raichu-Alola', 'Surge Surfer', { item }), PIXIE, Object.assign({ name: 'Thunderbolt', useZ: true }, extra));
rejects(gen69, 'gen 5', g(5, CHOMP, PIXIE, 'Earthquake'), /gen must be/);
rejects(gen69, 'gen "9"', g('9', CHOMP, PIXIE, 'Earthquake'), /gen must be/);
rejects(gen69, 'Mega in Gen 8', g(8, mega('Charizard', 'Charizard-Mega-X'), PIXIE, 'Protect'), /not available in Gen 8/);
rejects(gen69, 'Mega in Gen 9', g(9, mega('Charizard', 'Charizard-Mega-X'), PIXIE, 'Protect'), /not available in Gen 9/);
rejects(gen69, 'later Mega in Gen 6', g(6, mega('Dragonite', 'Dragonite-Mega'), PIXIE, 'Protect'), /Unknown attacker\.megaForm/);
rejects(gen69, 'non-Mega form as megaForm', g(7, mega('Raichu', 'Raichu-Alola'), PIXIE, 'Protect'), /not a Mega form of/);
rejects(gen69, 'Primal with the wrong orb', g(6, mega('Kyogre', 'Kyogre-Primal', { item: 'Red Orb' }), PIXIE, 'Protect'), /needs Blue Orb/);
rejects(gen69, 'Tera in Gen 8', g(8, mon('Garchomp', 'Rough Skin', { teraType: 'Fire' }), PIXIE, 'Protect'), /Unsupported attacker field: "teraType"/);
rejects(gen69, 'Dynamax in Gen 9', g(9, mon('Garchomp', 'Rough Skin', { isDynamaxed: true }), PIXIE, 'Protect'), /Unsupported attacker field/);
rejects(gen69, 'Z-Move in Gen 6', g(6, CHOMP, PIXIE, { name: 'Earthquake', useZ: true }), /Unsupported move field/);
rejects(gen69, 'Z-Move without a crystal', zap('Leftovers'), /hold a damaging Z-Crystal/);
rejects(gen69, 'Z-Move with another type', zap('Firium Z'), /does not match/);
rejects(gen69, 'signature crystal on another species', zap('Pikanium Z'), /does not power up/);
rejects(gen69, 'Max Move without Dynamax', g(8, CHOMP, PIXIE, { name: 'Earthquake', useMax: true }), /must match attacker\.isDynamaxed/);
rejects(gen69, 'Gigantamax form without Dynamax', g(8, mon('Charizard-Gmax', 'Blaze'), PIXIE, 'Protect'), /needs isDynamaxed/);
rejects(gen69, 'Psychic Terrain in Gen 6', g(6, CHOMP, PIXIE, 'Earthquake', { terrain: 'Psychic' }), /field\.terrain/);
rejects(gen69, 'Aurora Veil in Gen 6', g(6, CHOMP, PIXIE, 'Earthquake', { defenderSide: { isAuroraVeil: true } }), /Unsupported field\.defenderSide/);
rejects(gen69, 'Snow in Gen 8', g(8, CHOMP, PIXIE, 'Earthquake', { weather: 'Snow' }), /field\.weather/);
rejects(gen69, 'Hail in Gen 9', g(9, CHOMP, PIXIE, 'Earthquake', { weather: 'Hail' }), /field\.weather/);
rejects(gen69, 'Heavy-Duty Boots in Gen 7', g(7, mon('Garchomp', 'Rough Skin', { item: 'Heavy-Duty Boots' }), PIXIE, 'Protect'), /Unknown attacker\.item/);
rejects(gen69, 'IV 32', g(9, mon('Garchomp', 'Rough Skin', { ivs: { atk: 32 } }), PIXIE, 'Protect'), /0\.\.31/);
rejects(gen69, 'EV 253', g(9, mon('Garchomp', 'Rough Skin', { evs: { atk: 253 } }), PIXIE, 'Protect'), /0\.\.252/);
rejects(gen69, 'SPs outside Champions', g(9, mon('Garchomp', 'Rough Skin', { sps: { atk: 32 } }), PIXIE, 'Protect'), /Unsupported attacker field: "sps"/);
for (const raw of ['{not json', 'null', '[]', '']) rejects(gen69, 'malformed ' + JSON.stringify(raw), raw, /./);

// ---------------------------------------------------------------------------
// Turn order (P1-01, P1-02): Trick Room drives order-dependent power
// ---------------------------------------------------------------------------
{
  // Neutral, 0 EV / 0 SP: other = B + 20, HP = B + 75 in both systems.
  // Snorlax 160/110/65/65/110/30: HP 235, Def 85, SpD 130, Spe 50 - slower than every attacker below.
  const snorlax = mon('Snorlax', 'Thick Fat');
  const systems = [['Gen 8', gen69, (a, d, m, f) => g(8, a, d, m, f)], ['Champions', champions, (a, d, m, f) => sp(a, d, m, Object.assign({ gameType: 'Singles' }, f))]];
  for (const [label, calc, request] of systems) {
    const champ = label === 'Champions';
    const rend = champ ? 80 : 85;
    const cases = [
      // Dracovish Atk 110, Spe 95; Strong Jaw x1.5
      ['Fishious Rend', mon('Dracovish', 'Strong Jaw'), { a: 110, d: 85, stab: STAB, bpMods: [6144] }, { bp: 2 * rend }, { bp: rend }],
      // Dracozolt Atk 120, Spe 95
      ['Bolt Beak', mon('Dracozolt', 'Volt Absorb'), { a: 120, d: 85, stab: STAB }, { bp: 2 * rend }, { bp: rend }],
      // Garchomp Atk 150, Spe 122
      ['Payback', mon('Garchomp', 'Rough Skin'), { a: 150, d: 85 }, { bp: 50 }, { bp: 100 }],
      // Magnezone SpA 150, Spe 80; Analytic 5325/4096 only when moving last
      ['Flash Cannon', mon('Magnezone', 'Analytic'), { bp: 80, a: 150, d: 130, stab: STAB }, {}, { bpMods: [5325] }],
    ];
    for (const [move, attacker, common, first, last] of cases) {
      let r = damageCase(calc, label + ' ' + move + ' moving first', request(attacker, snorlax, move), Object.assign({}, common, first));
      check(label + ' ' + move + ' order', r.speed.first === 'attacker' && r.assumptions.some((a) => /priority 0/.test(a)), JSON.stringify(r.speed));
      r = damageCase(calc, label + ' ' + move + ' in Trick Room', request(attacker, snorlax, move, { isTrickRoom: true }), Object.assign({}, common, last));
      check(label + ' ' + move + ' Trick Room order', r.speed.first === 'defender', JSON.stringify(r.speed));
      rejects(calc, label + ' ' + move + ' on a Speed tie', request(attacker, attacker, move), /Speed tie/);
    }
    check(label + ' a tie is fine when order does not matter', calc(request(CHOMP, CHOMP, 'Dragon Claw')).success);
    // Priority beats Speed: Analytic Quick Attack never moves last against a priority 0 move.
    damageCase(calc, label + ' Analytic with a priority move', request(mon('Porygon2', 'Analytic'), mon('Garchomp', 'Rough Skin'), 'Quick Attack'), { bp: 40, a: 100, d: 115, stab: STAB });
    rejects(calc, label + ' Payback against Lagging Tail on both sides', request(mon('Garchomp', 'Rough Skin', { item: 'Lagging Tail' }), mon('Snorlax', 'Thick Fat', { item: 'Lagging Tail' }), 'Payback'), /not known/);
    damageCase(calc, label + ' Lagging Tail moves last', request(mon('Garchomp', 'Rough Skin', { item: 'Lagging Tail' }), snorlax, 'Payback'), { bp: 100, a: 150, d: 85 });
    // Payback is not doubled against a target that switches in.
    damageCase(calc, label + ' Payback against a switch-in', request(CHOMP, snorlax, 'Payback', { isTrickRoom: true, defenderSide: { isSwitching: 'in' } }), { bp: 50, a: 150, d: 85 });
    // Assurance / Avalanche / Revenge depend on an event, not on Speed. Thick Fat halves Attack for Ice.
    for (const [move, bp, extra] of [['Assurance', 60, {}], ['Avalanche', 60, { aMods: [2048] }], ['Revenge', 60, { eff: 2 }]]) {
      for (const isTrickRoom of [false, true]) {
        const r = damageCase(calc, label + ' ' + move + ' undoubled', request(CHOMP, snorlax, move, { isTrickRoom }), Object.assign({ bp, a: 150, d: 85 }, extra));
        check(label + ' ' + move + ' discloses the doubling condition', r.assumptions.some((a) => /isPowerDoubled/.test(a)), JSON.stringify(r.assumptions));
        damageCase(calc, label + ' ' + move + ' doubled', request(CHOMP, snorlax, { name: move, isPowerDoubled: true }, { isTrickRoom }), Object.assign({ bp: 2 * bp, a: 150, d: 85 }, extra));
      }
    }
    rejects(calc, label + ' isPowerDoubled on another move', request(CHOMP, snorlax, { name: 'Dragon Claw', isPowerDoubled: true }), /only for/);
    // Gyro Ball power needs the real Speeds: floor(25 * 122 / 50) + 1 = 62, Trick Room or not.
    for (const isTrickRoom of [false, true]) {
      damageCase(calc, label + ' Gyro Ball', request(snorlax, CHOMP, 'Gyro Ball', { isTrickRoom }), { bp: 62, a: 130, d: 115 });
    }
    rejects(calc, label + ' Analytic Gyro Ball in Trick Room', request(mon('Magnezone', 'Analytic'), snorlax, 'Gyro Ball', { isTrickRoom: true }), /not modelled/);
  }
  const wraps = (gen) => gen69(g(gen, mon('Ninjask', 'Speed Boost', { evs: { spe: 252 }, nature: 'Jolly', item: 'Choice Scarf', boosts: { spe: 6 }, level: 100 }), CHOMP, 'Protect', { isTrickRoom: true, attackerSide: { isTailwind: true } })).speed;
  for (const gen of [6, 7, 8, 9]) check('Gen ' + gen + ' keeps the 1809 wrap', wraps(gen).attacker >= 1809 && wraps(gen).first === 'attacker', JSON.stringify(wraps(gen)));
}

// ---------------------------------------------------------------------------
// Intact Disguise / Ice Face, Damp, Spicy Spray (P1-03)
// ---------------------------------------------------------------------------
{
  // Mimikyu 55/90/80/50/105/96: Def 100. Earthquake, Ground vs Ghost/Fairy x1
  const mimikyu = mon('Mimikyu', 'Disguise');
  const hit = { bp: 100, a: 150, d: 100, stab: STAB };
  const note = (r, pattern) => r.assumptions.some((a) => pattern.test(a));
  for (const gen of [7, 8, 9]) {
    const r = gen69(g(gen, CHOMP, mimikyu, 'Earthquake'));
    check('Gen ' + gen + ' Disguise blocks the hit', r.success && r.maxDamage === 0 && note(r, /intact Disguise/), JSON.stringify(r));
    damageCase(gen69, 'Gen ' + gen + ' busted Disguise', g(gen, CHOMP, mon('Mimikyu-Busted', 'Disguise'), 'Earthquake'), hit);
    damageCase(gen69, 'Gen ' + gen + ' Disguise declared broken', g(gen, CHOMP, mon('Mimikyu', 'Disguise', { abilityOn: false }), 'Earthquake'), hit);
    damageCase(gen69, 'Gen ' + gen + ' Mold Breaker bypasses Disguise', g(gen, mon('Garchomp', 'Mold Breaker'), mimikyu, 'Earthquake'), hit);
  }
  check('Disguise blocks special hits too', gen69(g(9, PIXIE, mimikyu, 'Moonblast')).maxDamage === 0);
  check('Champions Disguise blocks', champions(sp(GARCHOMP, mimikyu, 'Earthquake')).maxDamage === 0);
  check('an immune target needs no Disguise', !note(gen69(g(9, CHOMP, mimikyu, 'Body Slam')), /Disguise/));
  check('Ability Shield keeps Disguise against Mold Breaker', gen69(g(9, mon('Garchomp', 'Mold Breaker'), mon('Mimikyu', 'Disguise', { item: 'Ability Shield' }), 'Earthquake')).maxDamage === 0);
  // Solgaleo Atk 157, Sunsteel Strike 100, Steel vs Ghost/Fairy x2; Lunala SpA 157 vs SpD 125, Moongeist Beam 100, Ghost x2
  damageCase(gen69, 'Sunsteel Strike bypasses Disguise', g(8, mon('Solgaleo', 'Full Metal Body'), mimikyu, 'Sunsteel Strike'), { bp: 100, a: 157, d: 100, stab: STAB, eff: 2 });
  damageCase(gen69, 'Moongeist Beam bypasses Disguise', g(8, mon('Lunala', 'Shadow Shield'), mimikyu, 'Moongeist Beam'), { bp: 100, a: 157, d: 125, stab: STAB, eff: 2 });
  {
    const r = gen69(g(9, mon('Garchomp', 'Neutralizing Gas'), mimikyu, 'Earthquake'));
    check('Neutralizing Gas does not suppress Disguise', r.success && r.maxDamage === 0 && note(r, /intact Disguise/), JSON.stringify(r));
  }
  {
    // Bullet Seed-style multi-strike: only the first strike is lost. Cinccino Atk 115; Rock Blast 25 BP x1
    const r = gen69(g(9, mon('Cinccino', 'Skill Link'), mimikyu, 'Rock Blast'));
    const one = rolls({ bp: 25, a: 115, d: 100 });
    check('Disguise takes only the first strike', same(r.damageByHit, [new Array(16).fill(0), one, one, one, one]) && r.koChance === '', JSON.stringify(r));
  }
  // Eiscue 75/80/110/65/90/50: Def 130, SpD 110. Earthquake x1; Moonblast x1
  const eiscue = mon('Eiscue', 'Ice Face');
  const iced = { bp: 100, a: 150, d: 130, stab: STAB };
  for (const gen of [8, 9]) {
    check('Gen ' + gen + ' Ice Face blocks a physical hit', gen69(g(gen, CHOMP, eiscue, 'Earthquake')).maxDamage === 0);
    damageCase(gen69, 'Gen ' + gen + ' Ice Face lets special hits through', g(gen, PIXIE, eiscue, 'Moonblast'), { bp: 95, a: 130, d: 110, stab: STAB });
    damageCase(gen69, 'Gen ' + gen + ' Mold Breaker bypasses Ice Face', g(gen, mon('Garchomp', 'Mold Breaker'), eiscue, 'Earthquake'), iced);
    check('Gen ' + gen + ' Neutralizing Gas does not suppress Ice Face', gen69(g(gen, mon('Garchomp', 'Neutralizing Gas'), eiscue, 'Earthquake')).maxDamage === 0);
  }
  // Noice Face 75/80/70/65/50/130: Def 90, SpD 70, Spe 150. Cinccino Atk 115; Rock Blast 25 BP, Rock vs Ice x2
  const ZERO = new Array(16).fill(0);
  const systems = [
    ['Gen 8', gen69, (a, d, m, f) => g(8, a, d, m, f)], ['Gen 9', gen69, (a, d, m, f) => g(9, a, d, m, f)], ['Champions', champions, sp], ['gen9_ev', champions, ev],
  ];
  const cinccino = mon('Cinccino', 'Skill Link');
  const noice = { bp: 25, a: 115, d: 90, eff: 2 };
  for (const [label, calc, request] of systems) {
    const strike = rolls(noice);
    let r = calc(request(cinccino, eiscue, 'Rock Blast'));
    check(label + ' Rock Blast breaks Ice Face', r.success && same(r.damageByHit, [ZERO, strike, strike, strike, strike]) && same(r.range, [104, 128]), JSON.stringify(r));
    check(label + ' Ice Face breaking is disclosed', note(r, /intact Ice Face/) && note(r, /remaining strikes hit Eiscue-Noice/) && r.koChance === '', JSON.stringify(r.assumptions));
    // The order is settled before the hit (135 vs 70); afterwards Noice Face has 150.
    check(label + ' Speed around the break', r.defender.stats.spe === 70 && r.speed.defender === 70 && r.speed.first === 'attacker'
      && r.speed.defenderAfterMove === 150 && r.speed.firstAfterMove === 'defender', JSON.stringify(r.speed));
    for (const [form, broken] of [['abilityOn false', mon('Eiscue', 'Ice Face', { abilityOn: false })], ['Eiscue-Noice', mon('Eiscue-Noice', 'Ice Face')]]) {
      r = damageCase(calc, label + ' Rock Blast into ' + form, request(cinccino, broken, 'Rock Blast'), [noice, noice, noice, noice, noice]);
      check(label + ' stats of ' + form, r.defender.stats.def === 90 && r.defender.stats.spd === 70 && r.defender.stats.spe === 150 && r.speed.defender === 150
        && r.speed.defenderAfterMove === undefined, JSON.stringify(r.defender));
      check(label + ' ' + form + ' as the attacker', calc(request(broken, cinccino, 'Protect')).speed.attacker === 150);
    }
    // Rock Tomb: 0 damage, but the form change and the Speed drop both happen. floor(150 * 2 / 3)
    check(label + ' Rock Tomb into Ice Face', calc(request(mon('Garchomp', 'Rough Skin'), eiscue, 'Rock Tomb')).speed.defenderAfterMove === 100);
    // Mold Breaker: no break, so every strike meets Def 130.
    const intact = { bp: 25, a: 115, d: 130, eff: 2 };
    damageCase(calc, label + ' Mold Breaker Rock Blast leaves Ice Face intact', request(mon('Cinccino', 'Mold Breaker'), eiscue, { name: 'Rock Blast', hits: 5 }), [intact, intact, intact, intact, intact]);
    // Everything but the form carries over: +1 Def (135), burn on the attacker, current HP.
    r = calc(request(mon('Cinccino', 'Skill Link', { status: 'brn' }), mon('Eiscue', 'Ice Face', { boosts: { def: 1 }, curHP: 50 }), { name: 'Rock Blast', hits: 2 }));
    check(label + ' the broken form keeps boosts and HP', r.success && same(r.damageByHit, [ZERO, rolls(Object.assign({}, noice, { d: 135, burn: true }))]) && r.defender.curHP === 50, JSON.stringify(r));
  }
  {
    // Spreads, nature and Tera carry over too. Bold 252 Def / 4 SpD: Noice Def floor((70+20+32)*1.1) = 134; Tera Rock vs Rock x1
    const bold = { nature: 'Bold', teraType: 'Rock' };
    const expected = [ZERO, rolls({ bp: 25, a: 115, d: 134 })];
    let r = gen69(g(9, cinccino, mon('Eiscue', 'Ice Face', Object.assign({ evs: { def: 252 } }, bold)), { name: 'Rock Blast', hits: 2 }));
    check('Gen 9 the broken form keeps EVs, nature and Tera', same(r.damageByHit, expected), JSON.stringify(r));
    r = champions(sp(cinccino, mon('Eiscue', 'Ice Face', Object.assign({ sps: { def: 32 } }, bold)), { name: 'Rock Blast', hits: 2 }));
    check('Champions the broken form keeps SPs, nature and Tera', same(r.damageByHit, expected), JSON.stringify(r));
    r = gen69(g(8, cinccino, mon('Eiscue', 'Ice Face', { isDynamaxed: true, dynamaxLevel: 0 }), { name: 'Rock Blast', hits: 2 }));
    check('Gen 8 the broken form keeps Dynamax', same(r.damageByHit, [ZERO, rolls(noice)]) && r.defender.maxHP === 225, JSON.stringify(r));
  }
  {
    // Speed after the hit (attempt-3 P2-01). Noice Face 150; Cinccino 115+20 = 135; Charizard 100+20 = 120.
    const after = (r) => [r.speed && r.speed.attackerAfterMove, r.speed && r.speed.defenderAfterMove, r.speed && r.speed.firstAfterMove];
    const speeds = (name, r, expected, moveName) => check(name, r.success && same(after(r), expected) && (!moveName || r.moveName === moveName),
      JSON.stringify([r.error, r.moveName, r.speed, r.assumptions]));
    const notPredicted = /turn order after the move is not predicted/;
    const max = (species, ability, extra) => mon(species, ability, Object.assign({ isDynamaxed: true }, extra));
    const vsEiscue = (attacker, move, extra, field) => gen69(g(8, attacker, Object.assign({}, eiscue, extra), move, field));
    let r = vsEiscue(max('Cinccino', 'Skill Link'), 'Tail Slap');
    speeds('Max Strike slows the broken Ice Face', r, [undefined, 100, 'attacker'], 'Max Strike'); // floor(150 * 2 / 3)
    check('Max Strike into Ice Face deals 0 and keeps the order before it', r.maxDamage === 0 && r.speed.defender === 70 && r.speed.first === 'attacker' && !note(r, notPredicted));
    speeds('Max Strike in Trick Room', vsEiscue(max('Cinccino', 'Skill Link'), 'Tail Slap', {}, { isTrickRoom: true }), [undefined, 100, 'defender']);
    speeds('Max Airstream raises the user', vsEiscue(max('Charizard', 'Blaze'), 'Fly'), [180, 150, 'attacker'], 'Max Airstream');
    speeds('Max Airstream with Contrary', vsEiscue(max('Charizard', 'Contrary'), 'Fly'), [80, 150, 'defender']);
    speeds('Max Airstream with Simple', vsEiscue(max('Charizard', 'Simple'), 'Fly'), [240, 150, 'attacker']);
    speeds('Max Airstream with suppressed Contrary', gen69(g(8, max('Charizard', 'Contrary'), mon('Weezing', 'Neutralizing Gas'), 'Fly')), [180, 80, 'attacker']);
    // Without an Ice Face: Snorlax 50.
    const strike = (attacker, defender) => gen69(g(8, attacker, defender, 'Tail Slap'));
    speeds('Max Strike into an ordinary target', strike(max('Cinccino', 'Skill Link'), mon('Snorlax', 'Thick Fat')), [undefined, 33, 'attacker']);
    for (const ability of ['Clear Body', 'White Smoke', 'Full Metal Body']) {
      speeds(ability + ' blocks Max Strike', strike(max('Cinccino', 'Skill Link'), mon('Snorlax', ability)), [undefined, undefined, undefined]);
    }
    speeds('Mold Breaker Max Strike ignores Clear Body', strike(max('Cinccino', 'Mold Breaker'), mon('Snorlax', 'Clear Body')), [undefined, 33, 'attacker']);
    speeds('Contrary flips Max Strike', strike(max('Cinccino', 'Skill Link'), mon('Snorlax', 'Contrary')), [undefined, 75, 'attacker']);
    speeds('Shield Dust and Sheer Force do not stop Max Strike', strike(max('Cinccino', 'Sheer Force'), mon('Snorlax', 'Shield Dust')), [undefined, 33, 'attacker']);
    speeds('Max Guard stops Max Strike', gen69(g(8, max('Cinccino', 'Skill Link'), max('Snorlax', 'Thick Fat'), 'Tail Slap', { defenderSide: { isProtected: true } })), [undefined, undefined, undefined]);

    // Moves without a Speed effect: only the form changes.
    for (const [label, calc, request] of systems) {
      speeds(label + ' Tackle breaks Ice Face', calc(request(cinccino, eiscue, 'Tackle')), [undefined, 150, 'defender']);
      speeds(label + ' Rock Tomb into Ice Face order', calc(request(mon('Garchomp', 'Rough Skin'), eiscue, 'Rock Tomb')), [undefined, 100, 'attacker']);
      // The user's Speed changes, so only the target's is known.
      for (const move of ['Flame Charge', 'Hammer Arm', 'Rapid Spin', 'Scale Shot']) {
        r = calc(request(cinccino, eiscue, move));
        speeds(label + ' ' + move + ' claims no order', r, [undefined, 150, undefined]);
        check(label + ' ' + move + ' says why', r.assumptions.some((a) => notPredicted.test(a) && a.includes(move)), JSON.stringify(r.assumptions));
      }
      speeds(label + ' Nuzzle claims nothing', calc(request(cinccino, eiscue, 'Nuzzle')), [undefined, undefined, undefined]);
      speeds(label + ' Nuzzle into a burned target', calc(request(cinccino, Object.assign({}, eiscue, { status: 'brn' }), 'Nuzzle')), [undefined, 150, 'defender']);
      speeds(label + ' Knock Off without an item', calc(request(cinccino, eiscue, 'Knock Off')), [undefined, 150, 'defender']);
      speeds(label + ' Knock Off into a Choice Scarf', calc(request(cinccino, Object.assign({}, eiscue, { item: 'Choice Scarf' }), 'Knock Off')), [undefined, undefined, undefined]);
      speeds(label + ' White Herb undoes Rock Tomb', calc(request(cinccino, Object.assign({}, eiscue, { item: 'White Herb' }), 'Rock Tomb')), [undefined, undefined, undefined]);
      // Low Sweep makes contact, Bulldoze does not. Goodra 80+20 = 100 -> 66
      const goodra = mon('Goodra', 'Gooey');
      speeds(label + ' Low Sweep into Gooey', calc(request(cinccino, goodra, 'Low Sweep')), [undefined, 66, undefined]);
      speeds(label + ' Bulldoze into Gooey', calc(request(cinccino, goodra, 'Bulldoze')), [undefined, 66, 'attacker']);
    }
    for (const [move, name, defenderSpeed] of [['Waterfall', 'Max Geyser', 150], ['Fire Punch', 'Max Flare', 150], ['Wild Charge', 'Max Lightning', 150], ['Ice Punch', 'Max Hailstorm', undefined]]) {
      r = vsEiscue(max('Cinccino', 'Skill Link'), move);
      speeds(name + ' claims no order', r, [undefined, defenderSpeed, undefined], name);
      check(name + ' says why', r.assumptions.some((a) => notPredicted.test(a) && a.includes(name)), JSON.stringify(r.assumptions));
    }
    speeds('G-Max Foam Burst claims nothing', vsEiscue(max('Kingler-Gmax', 'Shell Armor'), 'Crabhammer'), [undefined, undefined, undefined], 'G-Max Foam Burst');
    // Iron Bundle 136+20 = 156, x1.5 = 234. The boost stays on Speed: floor(156 * 2 / 3) = 104 -> 156, against Rotom-Wash 106.
    const bundle = mon('Iron Bundle', 'Quark Drive', { item: 'Booster Energy' });
    r = gen69(g(9, mon('Rotom-Wash', 'Levitate'), bundle, 'Electroweb'));
    speeds('Quark Drive keeps its stat after a Speed drop', r, [undefined, 156, 'defender']);

    // Reactive abilities and items (attempt-4 P2-01, P2-02). `because`: what the assumption must name; null: no such assumption.
    const reactive = (name, result, expected, because) => {
      speeds(name, result, expected);
      const said = (result.assumptions || []).filter((text) => notPredicted.test(text));
      check(name + (because ? ' says why' : ' needs no note'), because ? said.length === 1 && said[0].includes(because) : said.length === 0, JSON.stringify(result.assumptions));
    };
    const NONE = [undefined, undefined, undefined];
    // Hawlucha 118+20 = 138 -> 92, or 184 once the popped balloon activates Unburden.
    const hawlucha = (extra) => mon('Hawlucha', 'Unburden', Object.assign({ abilityOn: false }, extra));
    const balloon = hawlucha({ item: 'Air Balloon' });
    r = strike(max('Cinccino', 'Skill Link'), balloon);
    reactive('Max Strike pops an Unburden Air Balloon', r, NONE, 'Unburden');
    check('Max Strike into Hawlucha keeps damage and the order before it', same(r.range, [90, 106]) && r.speed.defender === 138 && r.speed.first === 'defender', JSON.stringify(r));
    // Hitmonlee 87+20 = 107, 214 once the Gem is used; Noice Face 150 is still known.
    const hitmonlee = (item) => mon('Hitmonlee', 'Unburden', { abilityOn: false, item });
    reactive('Normal Gem activates the user\'s Unburden', vsEiscue(hitmonlee('Normal Gem'), 'Fake Out'), [undefined, 150, undefined], 'Unburden');
    reactive('Unburden without an item is predictable', vsEiscue(hitmonlee(undefined), 'Fake Out'), [undefined, 150, 'defender'], null);

    const rotom = mon('Rotom-Wash', 'Levitate'); // 106
    const snorlax = (ability, extra) => mon('Snorlax', ability, extra); // 50 -> 33
    const everywhere = [['Gen 6', gen69, (a, d, m, f) => g(6, a, d, m, f)], ['Gen 7', gen69, (a, d, m, f) => g(7, a, d, m, f)]].concat(systems);
    for (const [label, calc, request] of everywhere) {
      const web = (attacker, defender, field) => calc(request(attacker, defender, 'Electroweb', field));
      reactive(label + ' Electroweb pops an Unburden Air Balloon', web(rotom, balloon), NONE, 'Unburden');
      reactive(label + ' Unburden with abilityOn not given', web(rotom, mon('Hawlucha', 'Unburden', { item: 'Air Balloon' })), NONE, 'Unburden');
      reactive(label + ' Magic Room does not keep the item from being lost', web(rotom, balloon, { isMagicRoom: true }), NONE, 'Unburden');
      reactive(label + ' Electroweb into Unburden without an item', web(rotom, hawlucha()), [undefined, 92, 'attacker'], null);
      reactive(label + ' Electroweb into active Unburden', web(rotom, hawlucha({ abilityOn: true })), [undefined, 184, 'defender'], null);
      reactive(label + ' ordinary Electroweb', web(rotom, snorlax('Thick Fat')), [undefined, 33, 'attacker'], null);
      reactive(label + ' Shield Dust blocks Electroweb', web(rotom, snorlax('Shield Dust')), NONE, null);
      reactive(label + ' Electroweb into Weak Armor', web(rotom, snorlax('Weak Armor')), [undefined, 33, 'attacker'], null);
      reactive(label + ' Rock Tomb into Weak Armor', calc(request(cinccino, snorlax('Weak Armor'), 'Rock Tomb')), NONE, 'Weak Armor');
      reactive(label + ' Motor Drive absorbs Electroweb', web(rotom, snorlax('Motor Drive')), NONE, 'Motor Drive');
      reactive(label + ' Protect keeps Motor Drive from activating', web(rotom, snorlax('Motor Drive'), { defenderSide: { isProtected: true } }), NONE, null);
      reactive(label + ' Mold Breaker ignores Motor Drive', web(mon('Rotom-Wash', 'Mold Breaker'), snorlax('Motor Drive')), [undefined, 33, 'attacker'], null);
      reactive(label + ' Rattled', calc(request(cinccino, snorlax('Rattled'), 'Knock Off')), NONE, 'Rattled');
      for (const move of ['Rock Tomb', 'Electroweb', 'Bulldoze', 'Icy Wind', 'Low Sweep']) {
        reactive(label + ' Sheer Force removes the drop of ' + move, calc(request(mon('Cinccino', 'Sheer Force'), snorlax('Thick Fat'), move)), NONE, null);
      }
      // Parental Bond applies the effect once per strike (attempt-5 P2-01). Mega Kangaskhan 100+20 = 120, or 152 fully trained.
      const kangaskhan = (extra) => mega('Kangaskhan', 'Kangaskhan-Mega', extra);
      const trained = kangaskhan(label === 'Champions' ? { sps: { spe: 32 } } : { evs: { spe: 252 } });
      if (['Gen 6', 'Gen 7', 'Champions'].includes(label)) {
        const malamar = mon('Malamar', 'Contrary'); // 73+20 = 93
        r = calc(request(trained, malamar, 'Rock Tomb'));
        reactive(label + ' Parental Bond Rock Tomb into Contrary', r, [undefined, 186, 'defender'], null);
        check(label + ' Speeds before Parental Bond Rock Tomb', r.speed.attacker === 152 && r.speed.defender === 93 && r.speed.first === 'attacker' && r.damageByHit.length === 2, JSON.stringify(r));
        if (label !== 'Gen 6') check(label + ' Parental Bond Rock Tomb damage', same(r.range, [38, 46]), JSON.stringify(r.range));
        // Garchomp 122 -> 61, x1.5 = 91; one stage would leave 81 -> 121 and the target first.
        const scarfed = (extra) => mon('Garchomp', 'Rough Skin', Object.assign({ item: 'Choice Scarf' }, extra));
        r = calc(request(kangaskhan(), scarfed(), 'Rock Tomb'));
        reactive(label + ' Parental Bond Rock Tomb into a Choice Scarf', r, [undefined, 91, 'attacker'], null);
        check(label + ' Choice Scarf before the move', r.speed.attacker === 120 && r.speed.defender === 183 && r.speed.first === 'defender', JSON.stringify(r.speed));
        // Stages stop at 6: 93 * 4 = 372; floor(122 / 4) = 30, x1.5 = 45.
        reactive(label + ' Parental Bond stops at +6', calc(request(trained, mon('Malamar', 'Contrary', { boosts: { spe: 5 } }), 'Rock Tomb')), [undefined, 372, 'defender'], null);
        reactive(label + ' Parental Bond stops at -6', calc(request(kangaskhan(), scarfed({ boosts: { spe: -5 } }), 'Rock Tomb')), [undefined, 45, 'attacker'], null);
        reactive(label + ' Parental Bond into Simple', calc(request(trained, snorlax('Simple'), 'Rock Tomb')), [undefined, 16, 'attacker'], null); // -4: floor(50 / 3)
        reactive(label + ' Parental Bond into Clear Body', calc(request(trained, snorlax('Clear Body'), 'Rock Tomb')), NONE, null);
        // A spread move strikes once in Doubles, unless one target is left. 93 * 3 / 2 = 139
        for (const [move, field, count, expected] of [
          ['Bulldoze', {}, 2, 186], ['Bulldoze', { gameType: 'Doubles' }, 1, 139], [{ name: 'Bulldoze', hitsSingleTarget: true }, { gameType: 'Doubles' }, 2, 186],
          ['Rock Tomb', { gameType: 'Doubles' }, 2, 186],
        ]) {
          r = calc(request(trained, malamar, move, Object.assign({ gameType: 'Singles' }, field)));
          reactive(label + ' Parental Bond ' + JSON.stringify([move, field]), r, [undefined, expected, count === 2 ? 'defender' : 'attacker'], null);
          check(label + ' Parental Bond strikes ' + JSON.stringify([move, field]), r.damageByHit.length === count, JSON.stringify(r.damageByHit));
        }
      }
    }
    // Kangaskhan 90+20 = 110; Snorlax 50 -> 25.
    for (const move of ['Icy Wind', 'Electroweb', 'Bulldoze', 'Rock Tomb', 'Mud Shot', 'Low Sweep', 'Drum Beating', 'Pounce', 'Glaciate']) {
      reactive('Parental Bond ' + move, gen69(g(9, mon('Kangaskhan', 'Parental Bond'), snorlax('Thick Fat'), move)), [undefined, 25, 'attacker'], null);
    }
    for (const [label, calc, request] of systems) {
      const bond = mon('Kangaskhan', 'Parental Bond');
      reactive(label + ' Parental Bond Tackle breaks Ice Face', calc(request(bond, eiscue, 'Tackle')), [undefined, 150, 'defender'], null);
      reactive(label + ' Parental Bond Rock Tomb into Ice Face', calc(request(bond, eiscue, 'Rock Tomb')), NONE, 'second strike after an intact Ice Face');
      reactive(label + ' Parental Bond Rock Tomb into Noice Face', calc(request(bond, mon('Eiscue-Noice', 'Ice Face'), 'Rock Tomb')), [undefined, 75, 'attacker'], null);
      reactive(label + ' Parental Bond Rock Tomb into Disguise', calc(request(bond, mon('Mimikyu', 'Disguise'), 'Rock Tomb')), NONE, 'second strike after an intact Disguise');
      reactive(label + ' Parental Bond Rock Tomb into a broken Disguise', calc(request(bond, mon('Mimikyu', 'Disguise', { abilityOn: false }), 'Rock Tomb')), [undefined, 58, 'attacker'], null); // 116
    }
    reactive('suppressed Unburden is predictable', gen69(g(9, mon('Weezing', 'Neutralizing Gas'), balloon, 'Electroweb')), [undefined, 92, 'defender'], null); // 80 < 92
    for (const [label, calc, request] of systems.slice(1)) {
      const web = (attacker, defender) => calc(request(attacker, defender, 'Electroweb'));
      // Rotom-Wash floor((86+20+32) * 1.1) = 151, or 226 with the copied boost; Enamorus 106+20 = 126 -> 189.
      const fast = (ability, item) => mon('Rotom-Wash', ability, Object.assign({ nature: 'Timid', item }, label === 'Champions' ? { sps: { spe: 32 } } : { evs: { spe: 252 } }));
      const enamorus = (item) => mon('Enamorus', 'Contrary', { item });
      r = web(fast('Levitate', 'Mirror Herb'), enamorus());
      reactive(label + ' Mirror Herb copies a Contrary boost', r, [undefined, 189, undefined], 'Mirror Herb');
      check(label + ' Speeds before the copied boost', r.speed.attacker === 151 && r.speed.defender === 126, JSON.stringify(r.speed));
      reactive(label + ' Opportunist copies a Contrary boost', web(fast('Opportunist'), enamorus()), [undefined, 189, undefined], 'Opportunist');
      reactive(label + ' Contrary boost without a copier', web(fast('Levitate'), enamorus()), [undefined, 189, 'defender'], null);
      reactive(label + ' Mirror Herb does not copy a drop', web(fast('Levitate', 'Mirror Herb'), mon('Enamorus', 'Healer')), [undefined, 84, 'attacker'], null);
      // Attempt-5 P2-02: Covert Cloak removes the effect before Contrary; Contrary turns the drop into a boost before Clear Amulet.
      reactive(label + ' Covert Cloak leaves Contrary nothing to flip', web(fast('Levitate', 'Mirror Herb'), enamorus('Covert Cloak')), NONE, null);
      reactive(label + ' Clear Amulet lets the Contrary boost through', web(fast('Levitate', 'Mirror Herb'), enamorus('Clear Amulet')), [undefined, 189, undefined], 'Mirror Herb');
      reactive(label + ' Clear Amulet and Contrary without a copier', web(fast('Levitate'), enamorus('Clear Amulet')), [undefined, 189, 'defender'], null);
      reactive(label + ' Mold Breaker ignores Contrary, so Clear Amulet blocks', web(fast('Mold Breaker', 'Mirror Herb'), enamorus('Clear Amulet')), NONE, null);
      reactive(label + ' Clear Amulet blocks an ordinary drop', web(rotom, snorlax('Thick Fat', { item: 'Clear Amulet' })), NONE, null);
      reactive(label + ' Clear Amulet blocks the Simple drop', web(rotom, snorlax('Simple', { item: 'Clear Amulet' })), NONE, null);
      // Corviknight 67+20 = 87 -> 58
      const corviknight = (item) => mon('Corviknight', 'Mirror Armor', { item });
      reactive(label + ' Corviknight reflects Electroweb', web(rotom, corviknight()), NONE, 'Mirror Armor');
      reactive(label + ' Clear Amulet leaves Mirror Armor nothing to reflect', web(rotom, corviknight('Clear Amulet')), NONE, null);
      // PR #296 P3-01: a stage already at its limit does not change, so nothing reacts. 126 * 4 = 504; floor(87 / 4) = 21.
      const maxed = (item, spe = 6) => mon('Enamorus', 'Contrary', { item, boosts: { spe } });
      for (const item of [undefined, 'Clear Amulet']) {
        r = web(fast('Levitate', 'Mirror Herb'), maxed(item));
        reactive(label + ' Mirror Herb has nothing to copy at +6 ' + item, r, [undefined, 504, 'defender'], null);
        check(label + ' Speed before the move at +6 ' + item, r.speed.defender === 504, JSON.stringify(r.speed));
        reactive(label + ' Opportunist has nothing to copy at +6 ' + item, web(fast('Opportunist'), maxed(item)), [undefined, 504, 'defender'], null);
        reactive(label + ' Mirror Herb copies the step from +5 to +6 ' + item, web(fast('Levitate', 'Mirror Herb'), maxed(item, 5)), [undefined, 504, undefined], 'Mirror Herb');
      }
      const lowered = (spe) => mon('Corviknight', 'Mirror Armor', { boosts: { spe } });
      reactive(label + ' Mirror Armor has nothing to reflect at -6', web(rotom, lowered(-6)), [undefined, 21, 'attacker'], null);
      reactive(label + ' Mirror Armor still reflects at -5', web(rotom, lowered(-5)), NONE, 'Mirror Armor');
      const breaker = mon('Rotom-Wash', 'Mold Breaker');
      reactive(label + ' Clear Amulet stops a Mold Breaker drop', web(breaker, corviknight('Clear Amulet')), NONE, null);
      reactive(label + ' Magic Room switches Clear Amulet off', calc(request(breaker, corviknight('Clear Amulet'), 'Electroweb', { isMagicRoom: true })), [undefined, 58, 'attacker'], null);
      reactive(label + ' Ability Shield keeps Mirror Armor against Mold Breaker', web(breaker, corviknight('Ability Shield')), NONE, 'Mirror Armor');
      reactive(label + ' Mold Breaker does not ignore Full Metal Body', web(breaker, snorlax('Full Metal Body')), NONE, null);
      reactive(label + ' Mirror Herb copies the user\'s Flame Charge', calc(request(cinccino, Object.assign({}, eiscue, { item: 'Mirror Herb' }), 'Flame Charge')), NONE, 'Mirror Herb');
      reactive(label + ' Mirror Armor reflects Electroweb', web(rotom, snorlax('Mirror Armor')), NONE, 'Mirror Armor');
      reactive(label + ' Covert Cloak leaves Mirror Armor nothing to reflect', web(rotom, snorlax('Mirror Armor', { item: 'Covert Cloak' })), NONE, null);
      reactive(label + ' Mold Breaker ignores Mirror Armor', web(mon('Rotom-Wash', 'Mold Breaker'), snorlax('Mirror Armor')), [undefined, 33, 'attacker'], null);
      reactive(label + ' Steam Engine', calc(request(rotom, snorlax('Steam Engine'), 'Hydro Pump')), NONE, 'Steam Engine');
      for (const ability of ['Anger Shell', 'Emergency Exit', 'Wimp Out']) reactive(label + ' ' + ability, web(rotom, snorlax(ability)), NONE, ability);
      for (const item of ['Salac Berry', 'Eject Button', 'Eject Pack', 'White Herb']) {
        reactive(label + ' ' + item, web(rotom, snorlax('Thick Fat', { item })), NONE, item);
      }
      reactive(label + ' Red Card removes the user', web(rotom, snorlax('Thick Fat', { item: 'Red Card' })), [undefined, 33, undefined], 'Red Card');
      reactive(label + ' U-turn removes the user', calc(request(cinccino, eiscue, 'U-turn')), [undefined, 150, undefined], 'U-turn');
    }
  }
  {
    // Rivalry genders (attempt-3 P2-02). Luxray Atk 140, Crunch 80 BP, no STAB, vs Weezing Def 140.
    const crunch = { bp: 80, a: 140, d: 140 };
    const luxray = (extra) => mon('Luxray', 'Rivalry', extra);
    const weezing = (extra) => mon('Weezing', 'Neutralizing Gas', extra);
    for (const [label, calc, request] of systems) {
      for (const [a, d] of [[{}, {}], [{ gender: 'M' }, { gender: 'M' }], [{ gender: 'M' }, { gender: 'F' }]]) {
        const r = damageCase(calc, label + ' suppressed Rivalry ' + JSON.stringify([a, d]), request(luxray(a), weezing(d), 'Crunch'), crunch);
        check(label + ' suppressed Rivalry range', same(r.range, [31, 37]), JSON.stringify(r.range));
      }
      rejects(calc, label + ' active Rivalry without genders', request(luxray(), mon('Weezing', 'Levitate'), 'Crunch'), /Rivalry needs/);
      damageCase(calc, label + ' active Rivalry, same gender', request(luxray({ gender: 'M' }), mon('Weezing', 'Levitate', { gender: 'M' }), 'Crunch'), Object.assign({ bpMods: [5120] }, crunch));
      check(label + ' the target having Rivalry needs no genders', calc(request(mon('Weezing', 'Levitate'), luxray(), 'Tackle')).success);
      if (label === 'Gen 8') continue;
      const shield = { item: 'Ability Shield' };
      rejects(calc, label + ' Ability Shield keeps Rivalry active', request(luxray(shield), weezing(), 'Crunch'), /Rivalry needs/);
      damageCase(calc, label + ' shielded Rivalry, opposite gender', request(luxray(Object.assign({ gender: 'M' }, shield)), weezing({ gender: 'F' }), 'Crunch'), Object.assign({ bpMods: [3072] }, crunch));
      damageCase(calc, label + ' Magic Room switches the shield off', request(luxray(shield), weezing(), 'Crunch', { isMagicRoom: true }), crunch);
    }
  }
  // Download reads Def 143 / SpD 142 on entry but would read 99 / 102 from the broken form.
  rejects(gen69, 'Download that the form change would flip', g(9, mon('Cinccino', 'Download'), mon('Eiscue', 'Ice Face', { nature: 'Bold', evs: { spd: 252 } }), 'Rock Blast'), /Download/);

  check('Damp prevents Explosion', gen69(g(9, mon('Snorlax', 'Thick Fat'), mon('Quagsire', 'Damp'), 'Explosion')).maxDamage === 0);

  const scovillain = mega('Scovillain', 'Scovillain-Mega');
  rejects(champions, 'multi-strike physical move into Spicy Spray', sp(mon('Cinccino', 'Skill Link'), scovillain, 'Tail Slap'), /Spicy Spray/);
  check('single strike into Spicy Spray', champions(sp(GARCHOMP, scovillain, 'Dragon Claw')).maxDamage > 0);
  check('an already burned user is not burned again', champions(sp(mon('Cinccino', 'Skill Link', { status: 'brn' }), scovillain, 'Tail Slap')).damageByHit.length === 5);
  // Burn-immune users: Baxcalibur 115/145/92/75/86/87 Atk 165, Icicle Spear 25 BP STAB; Mega Scovillain Def 105, Ice vs Grass/Fire x1
  const spear = { bp: 25, a: 165, d: 105, stab: STAB };
  const spears = (ability, extra, field) => sp(mon('Baxcalibur', ability, extra), scovillain, { name: 'Icicle Spear', hits: 3 }, field);
  for (const ability of ['Thermal Exchange', 'Water Veil', 'Water Bubble', 'Purifying Salt', 'Comatose']) {
    damageCase(champions, ability + ' multi-strike into Spicy Spray', spears(ability), [spear, spear, spear]);
  }
  rejects(champions, 'a burnable Baxcalibur into Spicy Spray', spears('Ice Body'), /Spicy Spray/);
  rejects(champions, 'Guts does not prevent the burn', spears('Guts'), /Spicy Spray/);
  damageCase(champions, 'Misty Terrain protects a grounded user from Spicy Spray', spears('Ice Body', {}, { terrain: 'Misty' }), [spear, spear, spear]);
  rejects(champions, 'Misty Terrain does not protect an airborne user', spears('Ice Body', { item: 'Air Balloon' }, { terrain: 'Misty' }), /Spicy Spray/);
  damageCase(champions, 'Magic Room grounds the Air Balloon holder', spears('Ice Body', { item: 'Air Balloon' }, { terrain: 'Misty', isMagicRoom: true }), [spear, spear, spear]);
  rejects(champions, 'other terrain does not prevent the burn', spears('Ice Body', {}, { terrain: 'Grassy' }), /Spicy Spray/);
  check('one dart into Spicy Spray', champions(sp(mon('Dragapult', 'Clear Body'), scovillain, 'Dragon Darts')).damageByHit.length === 1);
  rejects(champions, 'two darts into Spicy Spray', sp(mon('Dragapult', 'Clear Body'), scovillain, { name: 'Dragon Darts', hitsSingleTarget: true }), /Spicy Spray/);
  check('special multi-strike into Spicy Spray', champions(sp(mon('Greninja', 'Torrent'), scovillain, 'Water Shuriken')).success);
  check('Neutralizing Gas switches Spicy Spray off', champions(sp(mon('Cinccino', 'Neutralizing Gas'), scovillain, 'Tail Slap')).success);
}

// ---------------------------------------------------------------------------
// Dynamax (P1-04, P2-01, P2-04)
// ---------------------------------------------------------------------------
{
  // Lugia 106/90/130/90/154/110: HP 181 (odd), Def 150. Dragon Claw 80 x1; Garchomp HP 183 (odd)
  const claw = { bp: 80, a: 150, d: 150, stab: STAB };
  for (let level = 0; level <= 10; level++) {
    const max = { isDynamaxed: true, dynamaxLevel: level };
    const scaled = (hp) => Math.floor((hp * (15 + level / 2)) / 10);
    const r = damageCase(gen69, 'Dynamax Level ' + level + ' Multiscale at full HP', g(8, CHOMP, mon('Lugia', 'Multiscale', max), 'Dragon Claw'), Object.assign({ final: [2048] }, claw));
    check('Dynamax Level ' + level + ' full HP', r.defender.curHP === r.defender.maxHP && r.defender.maxHP === scaled(181), JSON.stringify(r.defender));
    let ok = true;
    for (let hp = 1; hp <= 183; hp++) {
      const a = gen69(g(8, mon('Garchomp', 'Rough Skin', Object.assign({ curHP: hp }, max)), PIXIE, 'Protect')).attacker;
      ok = ok && a.curHP === scaled(hp) && (hp === 183 ? a.curHP === a.maxHP : a.curHP < a.maxHP);
    }
    check('Dynamax Level ' + level + ' scales every current HP', ok);
    damageCase(gen69, 'Dynamax Level ' + level + ' damaged Multiscale', g(8, CHOMP, mon('Lugia', 'Multiscale', Object.assign({ curHP: 180 }, max)), 'Dragon Claw'), claw);
  }
  const lugia = gen69(g(8, CHOMP, mon('Lugia', 'Multiscale', { isDynamaxed: true, dynamaxLevel: 0 }), 'Dragon Claw'));
  check('Multiscale Lugia takes 23-27 at Dynamax Level 0', lugia.minDamage === 23 && lugia.maxDamage === 27, JSON.stringify(lugia.range));

  const scarf = (extra) => mon('Garchomp', 'Rough Skin', Object.assign({ item: 'Choice Scarf' }, extra));
  const jolteon = mon('Jolteon', 'Volt Absorb'); // Spe 150
  let s = gen69(g(8, scarf({ isDynamaxed: true }), jolteon, 'Earthquake')).speed;
  check('Dynamax switches Choice Scarf off', s.attacker === 122 && s.defender === 150 && s.first === 'defender', JSON.stringify(s));
  s = gen69(g(8, scarf(), jolteon, 'Earthquake')).speed;
  check('Choice Scarf without Dynamax', s.attacker === 183 && s.first === 'attacker', JSON.stringify(s));
  // The damage path agrees: Gyro Ball power uses 122, not 183. floor(25 * 122 / 50) + 1 = 62
  damageCase(gen69, 'Gyro Ball into a Dynamaxed Scarf holder', g(8, mon('Snorlax', 'Thick Fat'), scarf({ isDynamaxed: true }), 'Gyro Ball'), { bp: 62, a: 130, d: 115 });

  for (const gen of [6, 7, 9]) rejects(gen69, 'Gigantamax in Gen ' + gen, g(gen, mon('Charizard-Gmax', 'Blaze'), PIXIE, 'Protect'), gen === 9 ? /only in Gen 8/ : /Unknown attacker\.species|only in Gen 8/);
  rejects(champions, 'Gigantamax in champions_sp', sp(mon('Charizard-Gmax', 'Blaze'), INCINEROAR, 'Protect'), /only in Gen 8/);
  rejects(champions, 'Gigantamax defender in gen9_ev', ev(mon('Garchomp', 'Rough Skin'), mon('Charizard-Gmax', 'Blaze'), 'Protect'), /only in Gen 8/);

  const max = mon('Garchomp', 'Rough Skin', { isDynamaxed: true });
  const guarded = { defenderSide: { isProtected: true } };
  let r = gen69(g(8, max, PIXIE, 'Trick Room'));
  check('a Dynamaxed status move is Max Guard', r.moveName === 'Max Guard' && r.maxDamage === 0 && r.speed.movePriority === 4 && r.moveCategory === 'Status', JSON.stringify(r));
  r = gen69(g(8, max, mon('Sylveon', 'Pixilate', { isDynamaxed: true }), 'Earthquake', guarded));
  check('Max Guard blocks Max Quake', r.success && r.maxDamage === 0 && r.moveName === 'Max Quake' && r.assumptions.some((a) => /Max Guard/.test(a)), JSON.stringify(r));
  // Plain Protect only quarters a Max Move: Max Quake 130 BP, x1024/4096 applied last
  r = gen69(g(8, max, PIXIE, 'Earthquake', guarded));
  check('Max Quake through Protect is quartered', same(r.damage, rolls({ bp: 130, a: 150, d: 85, stab: STAB }).map((x) => mul(x, 1024))), JSON.stringify(r.damage));
  const urshifu = mon('Urshifu-Gmax', 'Unseen Fist', { isDynamaxed: true });
  check('G-Max One Blow ignores Max Guard', gen69(g(8, urshifu, mon('Snorlax', 'Thick Fat', { isDynamaxed: true }), 'Wicked Blow', guarded)).maxDamage
    === gen69(g(8, urshifu, mon('Snorlax', 'Thick Fat', { isDynamaxed: true }), 'Wicked Blow')).maxDamage);
}

// ---------------------------------------------------------------------------
// Dragon Darts (P1-05)
// ---------------------------------------------------------------------------
{
  // Dragapult 88/120/75/100/75/142: Atk 140 vs Snorlax Def 85, 50 BP STAB
  const dart = { bp: 50, a: 140, d: 85, stab: STAB };
  const pult = mon('Dragapult', 'Clear Body');
  const lax = mon('Snorlax', 'Thick Fat');
  const requests = [
    ['Champions', champions, (m, gameType) => sp(pult, lax, Object.assign({ name: 'Dragon Darts' }, m), { gameType })],
    ['Gen 8', gen69, (m, gameType) => g(8, pult, lax, Object.assign({ name: 'Dragon Darts' }, m), { gameType })],
    ['Gen 9', gen69, (m, gameType) => g(9, pult, lax, Object.assign({ name: 'Dragon Darts' }, m), { gameType })],
  ];
  for (const [label, calc, request] of requests) {
    for (const [m, gameType, expected] of [
      [{ hitsSingleTarget: false }, 'Doubles', [dart]], [{}, 'Doubles', [dart]], [{ hitsSingleTarget: true }, 'Doubles', [dart, dart]], [{}, 'Singles', [dart, dart]],
      [{ hits: 1 }, 'Doubles', [dart]], [{ hits: 2 }, 'Doubles', [dart, dart]], [{ hits: 1 }, 'Singles', [dart]],
    ]) {
      const r = damageCase(calc, label + ' Dragon Darts ' + JSON.stringify(m) + ' ' + gameType, request(m, gameType), expected);
      check(label + ' Dragon Darts range', same(r.range, expected.length === 1 ? [48, 57] : [96, 114]), JSON.stringify(r.range));
    }
    // Never a one-strike move for the engine: Parental Bond adds nothing, and the text agrees with the numbers.
    const bond = calc(label === 'Champions' ? sp(mon('Dragapult', 'Parental Bond'), lax, 'Dragon Darts') : g(label === 'Gen 8' ? 8 : 9, mon('Dragapult', 'Parental Bond'), lax, 'Dragon Darts', { gameType: 'Doubles' }));
    check(label + ' no Parental Bond on one dart', same(bond.range, [48, 57]) && /: 48-57 /.test(bond.desc) && !/hits\)/.test(bond.desc) && /guaranteed 5HKO/.test(bond.koChance), JSON.stringify(bond));
    rejects(calc, label + ' three darts', request({ hits: 3 }, 'Doubles'), /move\.hits/);
  }
}

{
  // Terastallized, the darts stay at 50 BP: the 60 BP floor is for moves that strike once. Tera Dragon STAB x2
  const pult = mon('Dragapult', 'Clear Body', { teraType: 'Dragon' });
  const lax = mon('Snorlax', 'Thick Fat');
  const dart = { bp: 50, a: 140, d: 85, stab: DOUBLE };
  for (const [label, calc, request] of [['Gen 9', gen69, (m, f) => g(9, pult, lax, m, f)], ['Champions', champions, (m, f) => sp(pult, lax, m, f)], ['gen9_ev', champions, (m, f) => ev(pult, lax, m, f)]]) {
    for (const [m, gameType, expected, range] of [
      [{}, 'Doubles', [dart], [64, 76]], [{ hitsSingleTarget: false }, 'Doubles', [dart], [64, 76]], [{ hits: 1 }, 'Singles', [dart], [64, 76]],
      [{ hitsSingleTarget: true }, 'Doubles', [dart, dart], [128, 152]], [{}, 'Singles', [dart, dart], [128, 152]],
    ]) {
      const r = damageCase(calc, label + ' Tera Dragon Darts ' + JSON.stringify(m) + ' ' + gameType, request(Object.assign({ name: 'Dragon Darts' }, m), { gameType }), expected, { range, movePower: 50 });
      check(label + ' Tera Dragon Darts text', !/60 BP/.test(r.desc) && r.desc.includes(': ' + range.join('-') + ' ') && /\(2 hits\)/.test(r.desc) === (expected.length === 2), r.desc);
    }
    // The floor itself still works: Twister (40 BP) becomes 60. SpA 120 vs SpD 130
    damageCase(calc, label + ' Tera floor for a one-strike move', request({ name: 'Twister' }, { gameType: 'Singles' }), { bp: 60, a: 120, d: 130, stab: DOUBLE });
  }
}

// ---------------------------------------------------------------------------
// Fixed and conditional damage (P1-06)
// ---------------------------------------------------------------------------
{
  const lax = (extra) => mon('Snorlax', 'Thick Fat', extra); // HP 235
  const systems = [6, 7, 8, 9].map((gen) => ['Gen ' + gen, gen69, (a, d, m, f) => g(gen, a, d, m, f), gen]);
  systems.push(['Champions', champions, sp, 9]);
  for (const [label, calc, request, gen] of systems) {
    const fixed = (name, attacker, defender, move, expected) => {
      const r = calc(request(attacker, defender, move));
      check(label + ' ' + name, r.success && same(r.damageByHit, [new Array(16).fill(expected)]) && r.moveName === move, JSON.stringify(r).slice(0, 300));
      return r;
    };
    const raticate = mon('Raticate', 'Guts');
    const r = fixed('Super Fang', raticate, lax(), 'Super Fang', 117);
    check(label + ' Super Fang promises no KO', r.koChance === '' && /Super Fang vs\. .*Snorlax/.test(r.desc) && !/KO/.test(r.desc), r.desc);
    fixed('Super Fang uses current HP', raticate, lax({ curHP: 101 }), 'Super Fang', 50);
    fixed('Super Fang deals at least 1', raticate, lax({ curHP: 1 }), 'Super Fang', 1);
    fixed('Super Fang cannot hit Ghost', raticate, mon('Gengar', 'Cursed Body'), 'Super Fang', 0);
    fixed('Scrappy Super Fang hits Ghost', mon('Raticate', 'Scrappy'), mon('Gengar', 'Cursed Body', { curHP: 100 }), 'Super Fang', 50);
    fixed('Endeavor', mon('Staraptor', 'Intimidate', { curHP: 1 }), lax(), 'Endeavor', 234);
    fixed('Endeavor fails with more HP', mon('Staraptor', 'Intimidate'), lax({ curHP: 10 }), 'Endeavor', 0);
    fixed('Endeavor cannot hit Ghost', mon('Staraptor', 'Intimidate', { curHP: 1 }), mon('Gengar', 'Cursed Body'), 'Endeavor', 0);
    fixed('Seismic Toss', mon('Blissey', 'Natural Cure'), lax(), 'Seismic Toss', 50);
    fixed('Seismic Toss cannot hit Ghost', mon('Blissey', 'Natural Cure'), mon('Gengar', 'Cursed Body'), 'Seismic Toss', 0);
    fixed('Night Shade', mon('Gengar', 'Cursed Body'), CHOMP, 'Night Shade', 50);
    fixed('Night Shade cannot hit Normal', mon('Gengar', 'Cursed Body'), lax(), 'Night Shade', 0);
    fixed('Sonic Boom', mon('Magnezone', 'Sturdy'), lax(), 'Sonic Boom', 20);
    fixed('Dragon Rage', CHOMP, lax(), 'Dragon Rage', 40);
    fixed('Dragon Rage cannot hit Fairy', CHOMP, mon('Sylveon', 'Pixilate'), 'Dragon Rage', 0);
    fixed('Final Gambit', mon('Staraptor', 'Intimidate', { curHP: 77 }), lax(), 'Final Gambit', 77);
    if (gen >= 7) {
      fixed("Nature's Madness", mon('Tapu Koko', 'Electric Surge'), lax(), "Nature's Madness", 117);
      fixed("Nature's Madness deals at least 1", mon('Tapu Koko', 'Electric Surge'), lax({ curHP: 1 }), "Nature's Madness", 1);
    }
    if (gen >= 9) {
      fixed('Ruination', mon('Chien-Pao', 'Sword of Ruin'), lax(), 'Ruination', 117);
      fixed("Mind's Eye Super Fang hits Ghost", mon('Raticate', "Mind's Eye"), mon('Gengar', 'Cursed Body', { curHP: 100 }), 'Super Fang', 50);
    }
    check(label + ' Protect stops Super Fang', calc(request(raticate, lax(), 'Super Fang', { defenderSide: { isProtected: true } })).maxDamage === 0);
    for (const move of ['Counter', 'Mirror Coat', 'Metal Burst', 'Guillotine', 'Fissure', 'Sheer Cold', 'Psywave', 'Present', 'Magnitude', 'Beat Up', 'Trump Card', 'Spit Up', 'Bide'].concat(gen >= 9 ? ['Comeuppance'] : [])) {
      rejects(calc, label + ' unmodelled ' + move, request(CHOMP, lax(), move), /not modelled/);
    }
    const immune = calc(request(CHOMP, mon('Gengar', 'Cursed Body'), 'Counter'));
    check(label + ' an immune target is a real 0', immune.success && immune.maxDamage === 0, JSON.stringify(immune));
  }
  // Parental Bond: two level-based strikes, but Endeavor strikes once.
  check('Parental Bond Seismic Toss', same(gen69(g(7, mega('Kangaskhan', 'Kangaskhan-Mega'), lax(), 'Seismic Toss')).range, [100, 100]));
  check('Parental Bond Endeavor', same(gen69(g(7, mega('Kangaskhan', 'Kangaskhan-Mega', { curHP: 1 }), lax(), 'Endeavor')).range, [234, 234]));
  // A Dynamaxed target loses half of its pre-Dynamax HP.
  check('Super Fang into Dynamax', same(gen69(g(8, mon('Raticate', 'Guts'), lax({ isDynamaxed: true }), 'Super Fang')).range, [117, 117]));
}

// ---------------------------------------------------------------------------
// Neutralizing Gas, priority, conditional abilities (P2-02, P2-03, P2-05)
// ---------------------------------------------------------------------------
{
  const gas = (extra) => mon('Weezing', 'Neutralizing Gas', extra);
  for (const gen of [8, 9]) {
    const speed = (attacker, defender, field) => gen69(g(gen, attacker, defender, 'Protect', field)).speed;
    const leafeon = (extra) => mon('Leafeon', 'Chlorophyll', extra); // Spe 115
    check('Gen ' + gen + ' Chlorophyll', speed(leafeon(), CHOMP, { weather: 'Sun' }).attacker === 230);
    check('Gen ' + gen + ' Neutralizing Gas stops Chlorophyll', speed(leafeon(), gas(), { weather: 'Sun' }).attacker === 115);
    check('Gen ' + gen + ' Neutralizing Gas stops Chlorophyll on defence', speed(gas(), leafeon(), { weather: 'Sun' }).defender === 115);
    check('Gen ' + gen + ' Neutralizing Gas stops Surge Surfer', speed(mon('Raichu-Alola', 'Surge Surfer'), gas(), { terrain: 'Electric' }).attacker === 130);
  }
  check('Ability Shield keeps Chlorophyll', gen69(g(9, mon('Leafeon', 'Chlorophyll', { item: 'Ability Shield' }), gas(), 'Protect', { weather: 'Sun' })).speed.attacker === 230);

  // Mega Tatsugiri SpA 135+20 = 155: Special Order +1 = 232. Weezing SpD 90; Dragon Pulse 85 x1
  const tatsugiri = mega('Tatsugiri', 'Tatsugiri-Curly-Mega');
  let r = damageCase(champions, 'Neutralizing Gas stops Special Order', sp(tatsugiri, gas(), 'Dragon Pulse'), { bp: 85, a: 155, d: 90, stab: STAB });
  check('no Special Order claim under Neutralizing Gas', !r.assumptions.some((a) => /\+1 SpA/.test(a)) && r.assumptions.some((a) => /suppressed/.test(a)), JSON.stringify(r.assumptions));
  damageCase(champions, 'Special Order without Neutralizing Gas', sp(tatsugiri, mon('Weezing', 'Levitate'), 'Dragon Pulse'), { bp: 85, a: 232, d: 90, stab: STAB });
  // Entry effects of the engine itself: Intimidate under Neutralizing Gas does not lower Attack. Weezing Atk 110, Gunk Shot 120 vs Incineroar Def 110
  damageCase(gen69, 'Neutralizing Gas stops Intimidate', g(9, gas(), mon('Incineroar', 'Intimidate', { abilityOn: true }), 'Gunk Shot'), { bp: 120, a: 110, d: 110, stab: STAB });

  // The suppressed ability is gone before the move is built. Weezing Def 140, SpD 90.
  // Sylveon SpA 130, Hyper Voice -> 130 BP Max Move: Normal without STAB, or Fairy with STAB, resisted by Poison.
  {
    const sylveon = mon('Sylveon', 'Pixilate', { isDynamaxed: true });
    r = damageCase(gen69, 'Neutralizing Gas keeps Hyper Voice a Max Strike', g(8, sylveon, gas(), 'Hyper Voice'), { bp: 130, a: 130, d: 90 }, { moveName: 'Max Strike', moveType: 'Normal', range: [71, 84] });
    check('the suppressed Pixilate is disclosed', r.assumptions.some((a) => /Pixilate is suppressed/.test(a)), JSON.stringify(r.assumptions));
    damageCase(gen69, 'active Pixilate makes a Max Starfall', g(8, sylveon, mon('Weezing', 'Levitate'), 'Hyper Voice'), { bp: 130, a: 130, d: 90, stab: STAB, eff: 0.5 }, { moveName: 'Max Starfall', moveType: 'Fairy', range: [53, 63] });
  }
  // Cinccino Atk 115, Tail Slap 25 BP STAB: 3 strikes by default, 5 with Skill Link.
  const slap = { bp: 25, a: 115, d: 140, stab: STAB };
  const cinccino = (extra) => mon('Cinccino', 'Skill Link', extra);
  for (const [label, calc, request] of [['Gen 8', gen69, (a, d, m, f) => g(8, a, d, m, f)], ['Gen 9', gen69, (a, d, m, f) => g(9, a, d, m, f)], ['Champions', champions, sp], ['gen9_ev', champions, ev]]) {
    const times = (n) => new Array(n).fill(slap);
    damageCase(calc, label + ' Neutralizing Gas stops Skill Link', request(cinccino(), gas(), 'Tail Slap'), times(3), { range: [39, 48] });
    damageCase(calc, label + ' an explicit hit count stays', request(cinccino(), gas(), { name: 'Tail Slap', hits: 5 }), times(5), { range: [65, 80] });
    damageCase(calc, label + ' Skill Link without gas', request(cinccino(), mon('Weezing', 'Levitate'), 'Tail Slap'), times(5), { range: [65, 80] });
    if (label === 'Gen 8') continue; // Ability Shield is a Gen 9 item
    damageCase(calc, label + ' Ability Shield keeps Skill Link', request(cinccino({ item: 'Ability Shield' }), gas(), 'Tail Slap'), times(5), { range: [65, 80] });
    damageCase(calc, label + ' Magic Room switches Ability Shield off', request(cinccino({ item: 'Ability Shield' }), gas(), 'Tail Slap', { isMagicRoom: true }), times(3), { range: [39, 48] });
  }
  // A suppressed ability that would be refused when active is no reason to refuse.
  check('Neutralizing Gas stops Toxic Boost', champions(sp(mon('Zangoose', 'Toxic Boost', { status: 'psn' }), gas(), 'Slash')).success);
  check('Neutralizing Gas stops Unseen Fist', champions(sp(mon('Urshifu', 'Unseen Fist'), gas(), 'Wicked Blow', { defenderSide: { isProtected: true } })).maxDamage === 0);

  const priority = (gen, attacker, move, field) => gen69(g(gen, attacker, PIXIE, move, field)).speed.movePriority;
  const plain = mon('Garchomp', 'Rough Skin');
  for (const [move, value] of [['Trick Room', -7], ['Roar', -6], ['Whirlwind', -6], ['Dragon Tail', -6], ['Circle Throw', -6], ['Counter', -5], ['Mirror Coat', -5],
    ['Avalanche', -4], ['Revenge', -4], ['Focus Punch', -3], ['Vital Throw', -1], ['Tackle', 0], ['Tailwind', 0], ['Quick Attack', 1], ['Extreme Speed', 2], ['Fake Out', 3], ['Protect', 4], ['Helping Hand', 5]]) {
    if (['Counter', 'Mirror Coat'].includes(move)) continue; // refused: no damage model
    for (const gen of [6, 7, 8, 9]) check('Gen ' + gen + ' ' + move + ' priority', priority(gen, plain, move) === value, priority(gen, plain, move));
  }
  check('Champions Trick Room priority', champions(sp(GARCHOMP, INCINEROAR, 'Trick Room')).speed.movePriority === -7);
  check('Teleport priority', priority(7, plain, 'Teleport') === 0 && priority(8, plain, 'Teleport') === -6);
  check('Ally Switch priority', priority(6, plain, 'Ally Switch') === 1 && priority(7, plain, 'Ally Switch') === 2);
  check('Prankster status moves', priority(9, mon('Whimsicott', 'Prankster'), 'Tailwind') === 1 && priority(9, mon('Whimsicott', 'Prankster'), 'Trick Room') === -6);
  check('Prankster leaves damaging moves alone', priority(9, mon('Whimsicott', 'Prankster'), 'Moonblast') === 0);
  check('Neutralizing Gas stops Prankster', gen69(g(9, mon('Whimsicott', 'Prankster'), gas(), 'Tailwind')).speed.movePriority === 0);
  const rilla = mon('Rillaboom', 'Overgrow');
  check('Grassy Glide', priority(9, rilla, 'Grassy Glide', { terrain: 'Grassy' }) === 1 && priority(9, rilla, 'Grassy Glide') === 0);
  check('airborne Grassy Glide', priority(9, mon('Rillaboom', 'Overgrow', { item: 'Air Balloon' }), 'Grassy Glide', { terrain: 'Grassy' }) === 0);
  const talon = (extra) => mon('Talonflame', 'Gale Wings', extra);
  check('Gale Wings at full HP', priority(9, talon(), 'Brave Bird') === 1 && priority(9, talon({ curHP: 100 }), 'Brave Bird') === 0 && priority(6, talon({ curHP: 100 }), 'Brave Bird') === 1);
  check('Triage', priority(9, mon('Comfey', 'Triage'), 'Draining Kiss') === 3 && priority(9, mon('Comfey', 'Triage'), 'Floral Healing') === 3 && priority(9, mon('Comfey', 'Triage'), 'Moonblast') === 0);
  // Effective priority reaches the damage path: Psychic Terrain and Queenly Majesty stop it.
  check('Psychic Terrain blocks Gale Wings', gen69(g(9, talon(), PIXIE, 'Brave Bird', { terrain: 'Psychic' })).maxDamage === 0);
  check('Queenly Majesty blocks Grassy Glide', gen69(g(9, rilla, mon('Tsareena', 'Queenly Majesty'), 'Grassy Glide', { terrain: 'Grassy' })).maxDamage === 0
    && gen69(g(9, rilla, mon('Tsareena', 'Queenly Majesty'), 'Grassy Glide')).maxDamage > 0);

  // Intimidate: Atk 182 at -1 = 121
  const intimidate = (extra) => sp(GARCHOMP, mon('Incineroar', 'Intimidate', Object.assign({ sps: { hp: 32 } }, extra)), 'Earthquake');
  r = damageCase(champions, 'active Intimidate', intimidate({ abilityOn: true }), Object.assign({ spread: true }, EQ, { a: 121 }));
  check('explicit abilityOn is not an assumption', r.assumptions.length === 0 && same(r.range, [92, 110]), JSON.stringify([r.range, r.assumptions]));
  r = damageCase(champions, 'Intimidate defaults to inactive', intimidate(), Object.assign({ spread: true }, EQ));
  check('the Intimidate default is disclosed', r.assumptions.some((a) => /Intimidate is treated as not active/.test(a)), JSON.stringify(r.assumptions));
}

console.log('champions + gen69 calculators: ' + passed + ' passed, ' + failed + ' failed');
process.exit(failed === 0 && passed >= 60 ? 0 : 1);
