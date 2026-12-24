#!/usr/bin/env node
// Fast Gen 1-2 calculator checks against the SHIPPED artifact
// (app/src/main/assets/gen12_calc_bundle.js), evaluated in a fresh `vm`
// context the way QuickJS evaluates it. No npm dependencies.
//
//   node tools/calc-bundler/test_gen12_calc.js
//
// Every expected value is hand-derived from the cartridge formulas (provenance
// next to each case; the same fixtures are asserted roll-by-roll in
// native/tests/test_js_calc_gen12.c):
//   stat    = floor(((2*(base+DV) + floor(min(255, ceil(sqrt(StatExp)))/4)) * L) / 100) + 5
//   HP      = same + L + 10, HP DV = Atk/Def/Spe/Spc DV low bits
//   base    = floor(floor(floor(2*L/5+2) * A * BP / D) / 50)   (L doubled on a Gen 1 crit)
//           -> Gen 2 crit x2 -> Gen 2 type item x1.1 -> min(997) + 2 -> STAB x1.5 -> type
//   rolls   = floor(base * r / 255) for r = 217..255 (Gen 2: minimum 1)
'use strict';

const fs = require('fs');
const path = require('path');
const vm = require('vm');

const BUNDLE = path.join(__dirname, '..', '..', 'app', 'src', 'main', 'assets', 'gen12_calc_bundle.js');

const sandbox = {};
vm.createContext(sandbox);
vm.runInContext(fs.readFileSync(BUNDLE, 'utf8'), sandbox, { filename: 'gen12_calc_bundle.js' });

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

function rolls(base, gen) {
  const out = [];
  for (let r = 217; r <= 255; r++) {
    let d = Math.floor((base * r) / 255);
    if (gen === 2) d = Math.max(1, d);
    else if (base === 1) d = 1;
    out.push(d);
  }
  return out;
}

const same = (a, b) => JSON.stringify(a) === JSON.stringify(b);
const tauros = (extra) => Object.assign({ species: 'Tauros', level: 50 }, extra || {});
const snorlax = (extra) => Object.assign({ species: 'Snorlax', level: 50 }, extra || {});
const BODY_SLAM = { name: 'Body Slam' };
const BODY_SLAM_CRIT = { name: 'Body Slam', isCrit: true };

// L50 Tauros (Gen 1 base 75/100/95/70/110), all DVs 15 (HP DV 15), Stat Exp 0:
//   HP 150, Atk floor(230*50/100)+5 = 120, Def 115, Spc 90, Spe 130.
// L50 Snorlax (Gen 1 base 160/110/65/65/30), DVs 15, Stat Exp 0:
//   HP floor(350*50/100)+60 = 235, Atk 130, Def floor(160*50/100)+5 = 85, Spc 85, Spe 50.
const TAUROS_RAW = { hp: 150, atk: 120, def: 115, spa: 90, spd: 90, spe: 130 };
const SNORLAX_G1_RAW = { hp: 235, atk: 130, def: 85, spa: 85, spd: 85, spe: 50 };

const CASES = [
  // 22*120*85/85 = 2640 -> 52 -> +2 = 54 -> STAB 81
  { name: 'gen1 Stat Exp 0 (no +63)', gen: 1, base: 81,
    req: { gen: 1, attacker: tauros(), defender: snorlax(), move: BODY_SLAM },
    attackerRaw: TAUROS_RAW, defenderRaw: SNORLAX_G1_RAW, attackerEff: TAUROS_RAW },
  // Atk = floor((230+63)*50/100)+5 = 151; 22*151*85/85 = 3322 -> 66 -> 68 -> STAB 102
  { name: 'gen1 Stat Exp 65535', gen: 1, base: 102,
    req: { gen: 1, attacker: tauros({ statExp: { atk: 65535 } }), defender: snorlax(), move: BODY_SLAM },
    attackerRaw: Object.assign({}, TAUROS_RAW, { atk: 151 }) },
  // +2 non-crit: A = 120*2 = 240; 22*240 = 5280 -> 105 -> 107 -> STAB 160
  { name: 'gen1 +2 Atk non-crit', gen: 1, base: 160,
    req: { gen: 1, attacker: tauros({ boosts: { atk: 2 } }), defender: snorlax(), move: BODY_SLAM },
    attackerRaw: TAUROS_RAW, attackerEff: Object.assign({}, TAUROS_RAW, { atk: 240 }) },
  // crit ignores +2 and uses raw A = 120 (not 151), L doubled: floor(200/5+2) = 42;
  // 42*120*85/85 = 5040 -> 100 -> 102 -> STAB 153
  { name: 'gen1 +2 Atk crit uses true rawStats, doubled level', gen: 1, base: 153,
    req: { gen: 1, attacker: tauros({ boosts: { atk: 2 } }), defender: snorlax(), move: BODY_SLAM_CRIT },
    attackerRaw: TAUROS_RAW },
  // badge: A = floor(120*9/8) = 135; 22*135 = 2970 -> 59 -> 61 -> STAB 91
  { name: 'gen1 Atk badge non-crit', gen: 1, base: 91,
    req: { gen: 1, attacker: tauros({ badges: { atk: true } }), defender: snorlax(), move: BODY_SLAM },
    attackerEff: Object.assign({}, TAUROS_RAW, { atk: 135 }) },
  // + defender Def badge: D = floor(85*9/8) = 95; floor(2970*85/95) = 2657 -> 53 -> 55 -> STAB 82
  { name: 'gen1 Atk + Def badges non-crit', gen: 1, base: 82,
    req: { gen: 1, attacker: tauros({ badges: { atk: true } }), defender: snorlax({ badges: { def: true } }), move: BODY_SLAM },
    defenderEff: Object.assign({}, SNORLAX_G1_RAW, { def: 95 }) },
  { name: 'gen1 badges ignored on crit', gen: 1, base: 153,
    req: { gen: 1, attacker: tauros({ badges: { atk: true } }), defender: snorlax({ badges: { def: true } }), move: BODY_SLAM_CRIT } },
  // Spc/Spe badges: spa = spd = floor(90*9/8) = 101, spe = floor(130*9/8) = 146
  { name: 'gen1 Spc + Spe badges (effective stats only)', gen: 1, base: 81,
    req: { gen: 1, attacker: tauros({ badges: { spc: true, spe: true } }), defender: snorlax(), move: BODY_SLAM },
    attackerEff: Object.assign({}, TAUROS_RAW, { spa: 101, spd: 101, spe: 146 }) },
  // live battle-struct Atk 200: 22*200 = 4400 -> 88 -> 90 -> STAB 135
  { name: 'gen1 liveStats Atk non-crit', gen: 1, base: 135,
    req: { gen: 1, attacker: tauros({ liveStats: { atk: 200 } }), defender: snorlax(), move: BODY_SLAM },
    attackerRaw: TAUROS_RAW, attackerEff: Object.assign({}, TAUROS_RAW, { atk: 200 }) },
  { name: 'gen1 liveStats ignored on crit (rawStats preserved)', gen: 1, base: 153,
    req: { gen: 1, attacker: tauros({ liveStats: { atk: 200 } }), defender: snorlax(), move: BODY_SLAM_CRIT },
    attackerRaw: TAUROS_RAW },
  // rawStats are status-screen stats: every modifier still applies to them.
  // Same raw A = 120 as computed, so burn gives the same 42 (35..42), not 81 (68..81).
  { name: 'gen1 rawStats Atk is still halved by burn', gen: 1, base: 42,
    req: { gen: 1, attacker: tauros({ status: 'brn', dvs: { atk: 0 }, rawStats: { atk: 120 } }), defender: snorlax(), move: BODY_SLAM },
    attackerRaw: Object.assign({}, TAUROS_RAW, { hp: 142, atk: 120 }) },
  // crit reads the raw stat: 42*20 = 840 -> 16 -> 18 -> STAB 27; 42*200 = 8400 -> 168 -> 170 -> STAB 255
  { name: 'gen1 rawStats Atk 20 crit', gen: 1, base: 27,
    req: { gen: 1, attacker: tauros({ rawStats: { atk: 20 } }), defender: snorlax(), move: BODY_SLAM_CRIT } },
  { name: 'gen1 rawStats Atk 200 crit', gen: 1, base: 255,
    req: { gen: 1, attacker: tauros({ rawStats: { atk: 200 } }), defender: snorlax(), move: BODY_SLAM_CRIT } },
  // stage then badge on raw 100: 200 -> 225; 22*225 = 4950 -> 99 -> 101 -> STAB 151
  { name: 'gen1 rawStats Atk takes stages and badges', gen: 1, base: 151,
    req: { gen: 1, attacker: tauros({ rawStats: { atk: 100 }, boosts: { atk: 2 }, badges: { atk: true } }), defender: snorlax(), move: BODY_SLAM },
    attackerEff: Object.assign({}, TAUROS_RAW, { atk: 225 }) },
  // Reflect doubles a raw D of 100: floor(22*120*85/200) = 1122 -> 22 -> 24 -> STAB 36
  { name: 'gen1 rawStats Def is doubled by Reflect', gen: 1, base: 36,
    req: { gen: 1, attacker: tauros(), defender: snorlax({ rawStats: { def: 100 } }), move: BODY_SLAM, field: { defenderSide: { isReflect: true } } } },
  // Raw and live together: the live value for a normal hit, the raw one for a crit.
  { name: 'gen1 liveStats win over rawStats on a normal hit', gen: 1, base: 135,
    req: { gen: 1, attacker: tauros({ rawStats: { atk: 20 }, liveStats: { atk: 200 } }), defender: snorlax(), move: BODY_SLAM } },
  { name: 'gen1 rawStats win over liveStats on a crit', gen: 1, base: 27,
    req: { gen: 1, attacker: tauros({ rawStats: { atk: 20 }, liveStats: { atk: 200 } }), defender: snorlax(), move: BODY_SLAM_CRIT } },
  // burn: A = floor(120/2) = 60; 22*60 = 1320 -> 26 -> 28 -> STAB 42
  { name: 'gen1 burn halves Atk non-crit', gen: 1, base: 42,
    req: { gen: 1, attacker: tauros({ status: 'brn' }), defender: snorlax(), move: BODY_SLAM } },
  { name: 'gen1 burn ignored on crit', gen: 1, base: 153,
    req: { gen: 1, attacker: tauros({ status: 'brn' }), defender: snorlax(), move: BODY_SLAM_CRIT } },
  // paralysis: Spe floor(130/4) = 32, damage unchanged
  { name: 'gen1 paralysis quarters Speed', gen: 1, base: 81,
    req: { gen: 1, attacker: tauros({ status: 'par' }), defender: snorlax(), move: BODY_SLAM },
    attackerEff: Object.assign({}, TAUROS_RAW, { spe: 32 }) },
  // L50 Alakazam Spc/SpA 135 -> 155. Gen 1 Snorlax Spc 65 -> 85:
  //   22*155*90 = 306900 / 85 = 3610 -> 72 -> 74 -> STAB 111
  { name: 'gen1 unified Special', gen: 1, base: 111,
    req: { gen: 1, attacker: { species: 'Alakazam', level: 50 }, defender: snorlax(), move: { name: 'Psychic' } },
    defenderRaw: SNORLAX_G1_RAW },
  // Gen 2 Snorlax SpD 110 -> floor(250*50/100)+5 = 130: 306900 / 130 = 2360 -> 47 -> 49 -> STAB 73
  { name: 'gen2 split Special', gen: 2, base: 73,
    req: { gen: 2, attacker: { species: 'Alakazam', level: 50 }, defender: snorlax(), move: { name: 'Psychic' } },
    defenderRaw: { hp: 235, atk: 130, def: 85, spa: 85, spd: 130, spe: 50 } },
  // HP DVs 15/13/15/15: type (3*4+1) = Ice, power floor((5*15+3)/2)+31 = 70.
  // Snorlax SpA 85 vs Dragonite SpD 120: 22*85*70 = 130900/120 = 1090 -> 21 -> 23 -> Ice x4 = 92
  { name: 'gen2 Hidden Power Ice 70', gen: 2, base: 92, movePower: 70, moveType: 'Ice',
    req: { gen: 2, attacker: snorlax({ dvs: { atk: 15, def: 13, spe: 15, spc: 15 } }), defender: { species: 'Dragonite', level: 50 }, move: { name: 'Hidden Power' } } },
  // HP DVs 14/10/3/9: type (2*4+2) = Grass, msb 1101b = 13, power floor((65+1)/2)+31 = 64.
  // Snorlax SpA floor(148*50/100)+5 = 79 vs Golem SpD 85: 22*79*64 = 111232/85 = 1308 -> 26 -> 28 -> x4 = 112
  { name: 'gen2 Hidden Power Grass 64', gen: 2, base: 112, movePower: 64, moveType: 'Grass',
    req: { gen: 2, attacker: snorlax({ dvs: { atk: 14, def: 10, spe: 3, spc: 9 } }), defender: { species: 'Golem', level: 50 }, move: { name: 'Hidden Power' } } },
  // Arcanine SpA 120 vs Snorlax SpD 130: 22*120*95 = 250800/130 = 1929 -> 38 -> 40 -> STAB 60
  { name: 'gen2 Flamethrower no item', gen: 2, base: 60,
    req: { gen: 2, attacker: { species: 'Arcanine', level: 50 }, defender: snorlax(), move: { name: 'Flamethrower' } } },
  // Charcoal: floor(38*1.1) = 41 -> 43 -> STAB 64
  { name: 'gen2 Charcoal x1.1', gen: 2, base: 64,
    req: { gen: 2, attacker: { species: 'Arcanine', level: 50, item: 'Charcoal' }, defender: snorlax(), move: { name: 'Flamethrower' } } },
];

for (const c of CASES) {
  const r = calc(c.req);
  check(c.name + ' success', r.success === true, r.error);
  if (!r.success) continue;
  const expected = rolls(c.base, c.gen);
  check(c.name + ' 39 rolls', same(r.damage, expected), JSON.stringify(r.damage));
  check(c.name + ' range', r.minDamage === expected[0] && r.maxDamage === expected[38] && same(r.range, [expected[0], expected[38]]));
  check(c.name + ' ruleset', r.gen === c.gen && r.ruleset === (c.gen === 1 ? 'gen1_rby' : 'gen2_gsc'));
  if (c.attackerRaw) check(c.name + ' attackerRawStats', same(r.attackerRawStats, c.attackerRaw), JSON.stringify(r.attackerRawStats));
  if (c.defenderRaw) check(c.name + ' defenderRawStats', same(r.defenderRawStats, c.defenderRaw), JSON.stringify(r.defenderRawStats));
  if (c.attackerEff) check(c.name + ' attackerEffectiveStats', same(r.attackerEffectiveStats, c.attackerEff), JSON.stringify(r.attackerEffectiveStats));
  if (c.defenderEff) check(c.name + ' defenderEffectiveStats', same(r.defenderEffectiveStats, c.defenderEff), JSON.stringify(r.defenderEffectiveStats));
  if (c.movePower !== undefined) check(c.name + ' movePower', r.movePower === c.movePower, String(r.movePower));
  if (c.moveType !== undefined) check(c.name + ' moveType', r.moveType === c.moveType, String(r.moveType));
}

// One authoritative defender HP. The damage is 68..81 throughout; percentages, the
// KO chance and the description must all follow rawStats.hp, never the derived 235.
for (const [maxHP, curHP, percent, ko] of [
  [undefined, undefined, '28.9 - 34.4%', '3HKO'],
  [100, undefined, '68 - 81%', 'guaranteed 2HKO'],
  [70, undefined, '97.1 - 115.7%', '% chance to OHKO'],
  // 10 of 39 rolls reach 78; Gen12CalcInputs.koChanceText has to word it the same way.
  [78, undefined, '87.1 - 103.8%', '-- 25.6% chance to OHKO'],
  [68, undefined, '100 - 119.1%', 'guaranteed OHKO'],
  [500, 68, '13.6 - 16.2%', 'guaranteed OHKO'],
]) {
  const defender = snorlax();
  if (maxHP !== undefined) defender.rawStats = { hp: maxHP };
  if (curHP !== undefined) defender.curHP = curHP;
  const r = calc({ gen: 1, attacker: tauros(), defender, move: BODY_SLAM });
  const label = 'defender HP ' + maxHP + ' at ' + curHP;
  check(label + ' damage', r.success && r.minDamage === 68 && r.maxDamage === 81, r.error);
  check(label + ' defenderRawStats.hp', r.success && r.defenderRawStats.hp === (maxHP || 235));
  check(label + ' description', r.success && r.desc.includes('(' + percent + ')') && r.desc.includes(ko), r.desc);
}

// Stat Exp term floor(min(255, ceil(sqrt(x)))/4) at L100, where every term
// point is exactly one stat point. Tauros L100, DVs 15:
//   HP 290+t, Atk 235+t, Def 225+t, Spe 255+t, Spc 175+t.
// 10 -> ceil(3.16) = 4 -> 1 (floor(sqrt) would give 0); 50 -> 8 -> 2; 49 -> 7 -> 1;
// 63001 = 251^2 -> 62; 63002 -> 252 -> 63; 65535 -> 256 capped 255 -> 63.
const STAT_EXP_ROWS = [
  [{ hp: 0, atk: 1, def: 9, spe: 10, spc: 16 }, { hp: 290, atk: 235, def: 225, spa: 176, spd: 176, spe: 256 }],
  [{ hp: 17, atk: 49, def: 50, spe: 10000, spc: 63001 }, { hp: 291, atk: 236, def: 227, spa: 237, spd: 237, spe: 280 }],
  [{ hp: 63002, atk: 65025, def: 65535, spe: 0, spc: 65535 }, { hp: 353, atk: 298, def: 288, spa: 238, spd: 238, spe: 255 }],
];
for (const [statExp, expected] of STAT_EXP_ROWS) {
  const r = calc({ gen: 1, attacker: { species: 'Tauros', level: 100, statExp }, defender: snorlax(), move: BODY_SLAM });
  check('Stat Exp rounding ' + JSON.stringify(statExp), r.success && same(r.attackerRawStats, expected), JSON.stringify(r.attackerRawStats || r.error));
}

// Fail-closed contract.
// Return / Frustration: happiness sets the power, down to 1.
for (const [name, power, min, max] of [['Return', 102, 82, 97], ['Frustration', 102, 82, 97], ['Return', 28, 23, 28], ['Return', 1, 2, 3]]) {
  const r = calc({ gen: 2, attacker: tauros(), defender: snorlax(), move: { name, overrides: { basePower: power } } });
  check(name + ' at power ' + power, r.success && r.movePower === power && r.minDamage === min && r.maxDamage === max, JSON.stringify(r));
}

const REJECTS = [
  ['gen 3', { gen: 3, attacker: tauros(), defender: snorlax(), move: BODY_SLAM }],
  ['gen missing', { attacker: tauros(), defender: snorlax(), move: BODY_SLAM }],
  ['gen "1"', { gen: '1', attacker: tauros(), defender: snorlax(), move: BODY_SLAM }],
  ['DV 16', { gen: 1, attacker: tauros({ dvs: { atk: 16 } }), defender: snorlax(), move: BODY_SLAM }],
  ['DV -1', { gen: 1, attacker: tauros({ dvs: { def: -1 } }), defender: snorlax(), move: BODY_SLAM }],
  ['DV 1.5', { gen: 1, attacker: tauros({ dvs: { spe: 1.5 } }), defender: snorlax(), move: BODY_SLAM }],
  ['HP DV mismatch', { gen: 1, attacker: tauros({ dvs: { atk: 14, hp: 15 } }), defender: snorlax(), move: BODY_SLAM }],
  ['Stat Exp 65536', { gen: 1, attacker: tauros({ statExp: { atk: 65536 } }), defender: snorlax(), move: BODY_SLAM }],
  ['Stat Exp -1', { gen: 1, attacker: tauros({ statExp: { hp: -1 } }), defender: snorlax(), move: BODY_SLAM }],
  ['level 0', { gen: 1, attacker: tauros({ level: 0 }), defender: snorlax(), move: BODY_SLAM }],
  ['boost 7', { gen: 1, attacker: tauros({ boosts: { atk: 7 } }), defender: snorlax(), move: BODY_SLAM }],
  ['unknown species', { gen: 1, attacker: tauros({ species: 'Missingno-X' }), defender: snorlax(), move: BODY_SLAM }],
  ['Gen 2 species in Gen 1', { gen: 1, attacker: tauros({ species: 'Chikorita' }), defender: snorlax(), move: BODY_SLAM }],
  ['unknown move', { gen: 1, attacker: tauros(), defender: snorlax(), move: { name: 'Not A Move' } }],
  ['Gen 1 item', { gen: 1, attacker: tauros({ item: 'Charcoal' }), defender: snorlax(), move: BODY_SLAM }],
  ['Gen 2 unknown item', { gen: 2, attacker: tauros({ item: 'Not An Item' }), defender: snorlax(), move: BODY_SLAM }],
  ['Gen 2 badges', { gen: 2, attacker: tauros({ badges: { atk: true } }), defender: snorlax(), move: BODY_SLAM }],
  ['curHP above max', { gen: 1, attacker: tauros({ curHP: 151 }), defender: snorlax(), move: BODY_SLAM }],
  ['liveStats.atk with burn', { gen: 1, attacker: tauros({ status: 'brn', liveStats: { atk: 60 } }), defender: snorlax(), move: BODY_SLAM }],
  ['basePower override 0', { gen: 2, attacker: tauros(), defender: snorlax(), move: { name: 'Return', overrides: { basePower: 0 } } }],
  ['rawStats 0', { gen: 1, attacker: tauros({ rawStats: { atk: 0 } }), defender: snorlax(), move: BODY_SLAM }],
  ['rawStats 1000', { gen: 1, attacker: tauros(), defender: snorlax({ rawStats: { hp: 1000 } }), move: BODY_SLAM }],
  ['rawStats split Special in Gen 1', { gen: 1, attacker: tauros({ rawStats: { spa: 90, spd: 91 } }), defender: snorlax(), move: BODY_SLAM }],
  ['curHP above rawStats.hp', { gen: 1, attacker: tauros(), defender: snorlax({ rawStats: { hp: 100 }, curHP: 101 }), move: BODY_SLAM }],
  ['liveStats.hp against rawStats.hp', { gen: 1, attacker: tauros(), defender: snorlax({ rawStats: { hp: 100 }, liveStats: { hp: 235 } }), move: BODY_SLAM }],
  ['Hidden Power name contradicts DVs', { gen: 2, attacker: snorlax({ dvs: { atk: 15, def: 13, spe: 15, spc: 15 } }), defender: snorlax(), move: { name: 'Hidden Power Fire' } }],
  ['unknown field', { gen: 1, attacker: tauros(), defender: snorlax(), move: BODY_SLAM, extra: true }],
];
for (const [name, req] of REJECTS) {
  const r = calc(req);
  check('rejects ' + name, r.success === false && typeof r.error === 'string' && r.error.length > 0, JSON.stringify(r));
}
for (const raw of ['{not json', 'null', '[]', '']) {
  const r = calc(raw);
  check('rejects malformed ' + JSON.stringify(raw), r.success === false, JSON.stringify(r));
}

console.log('gen12 calculator: ' + passed + ' passed, ' + failed + ' failed');
process.exit(failed === 0 && passed > 0 ? 0 : 1);
