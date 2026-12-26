#!/usr/bin/env node
'use strict';

const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const {
  calculateUnboundDamage,
  MOVE_FLAG_SHEER_FORCE,
  MOVE_FLAG_CONTACT,
  MOVE_FLAG_PUNCH,
  MOVE_FLAG_BITE,
  MOVE_FLAG_RECOIL,
  MOVE_FLAG_PULSE,
  MOVE_FLAG_SOUND,
  HOLD_EFFECT_CHOICE,
  HOLD_EFFECT_ASSAULT_VEST,
  HOLD_EFFECT_EVIOLITE,
  HOLD_EFFECT_PLATE,
  HOLD_EFFECT_LIFE_ORB,
  HOLD_EFFECT_EXPERT_BELT,
  HOLD_EFFECT_TYPE_BOOST,
} = require('../calc-bundler/unbound-cfru');

// 1. The committed host oracle is the only expected-damage authority for the 579-case core corpus.
const corpus = JSON.parse(fs.readFileSync(path.join(__dirname, 'corpus.json'), 'utf8'));
assert.ok(Array.isArray(corpus.cases) && corpus.cases.length > 0, 'Empty corpus');
let rolls = 0;
let mismatches = 0;
let errors = 0;
for (const entry of corpus.cases) {
  assert.equal(entry.rolls.length, 16, `Invalid oracle roll count: ${entry.id}`);
  try {
    const actual = calculateUnboundDamage(Object.freeze({ ...entry.input }));
    assert.ok(Array.isArray(actual) && actual.length === 16, 'Expected 16 rolls');
    for (let index = 0; index < 16; ++index) {
      ++rolls;
      if (!Number.isInteger(actual[index]) || actual[index] !== entry.rolls[index]) {
        if (mismatches < 10) {
          console.error(`case ${entry.id}, roll ${85 + index}: expected ${entry.rolls[index]}, got ${actual[index]}`);
        }
        ++mismatches;
      }
    }
  } catch (error) {
    if (errors < 10) console.error(`case ${entry.id}: ${error.message}`);
    ++errors;
  }
}

// 2. Hand-derived CFRU integer-truncation checks for extended abilities, items, weather, and flags.
const base = corpus.cases[0].input;
function rollsFrom(dmg) {
  return Array.from({ length: 16 }, (_, i) => Math.max(1, Math.floor(dmg * (85 + i) / 100)));
}
const extendedCases = [
  // Pure Power (259) == Huge Power (37) on Physical: L50, BP80, Atk 123*2=246, Def 101 -> floor(22*80*246/101)=4286 -> /50+2=87; STAB 130.
  { name: 'Pure Power physical', input: { ...base, attacker_ability: 259 }, expected: rollsFrom(130) },
  // Pure Power neutral on Special: L50, BP80, SpA 137, SpD 119 -> floor(22*80*137/119)=2026 -> /50+2=42; STAB 63.
  { name: 'Pure Power special neutral', input: { ...base, category: 1, attacker_ability: 259 }, expected: rollsFrom(63) },
  // Sheer Force (92) + Life Orb (74) sequential BP truncation: 80 -> floor(80*13/10)=104 -> floor(104*13/10)=135;
  // floor(22*135*123/101)=3616 -> /50+2=74; STAB floor(74*15/10)=111.
  {
    name: 'Sheer Force + Life Orb BP stack',
    input: { ...base, attacker_ability: 92, attacker_hold_effect: HOLD_EFFECT_LIFE_ORB, move_flags: MOVE_FLAG_SHEER_FORCE },
    expected: rollsFrom(111),
  },
  // Sheer Force without flag stays neutral (BP 80 -> STAB 66).
  { name: 'Sheer Force no flag', input: { ...base, attacker_ability: 92, move_flags: 0 }, expected: rollsFrom(66) },
  // Tough Claws (128) on contact BP 79 -> floor(79*13/10)=102; floor(22*102*123/101)=2732 -> /50+2=56; STAB 84.
  { name: 'Tough Claws contact', input: { ...base, power: 79, attacker_ability: 128, move_flags: MOVE_FLAG_CONTACT }, expected: rollsFrom(84) },
  // Iron Fist (93) on punch BP 75 -> floor(75*12/10)=90; floor(22*90*123/101)=2411 -> /50+2=50; STAB 75.
  { name: 'Iron Fist punch', input: { ...base, power: 75, attacker_ability: 93, move_flags: MOVE_FLAG_PUNCH }, expected: rollsFrom(75) },
  // Strong Jaw (129) on bite BP 80 -> 120; floor(22*120*123/101)=3215 -> /50+2=66; STAB 99.
  { name: 'Strong Jaw bite', input: { ...base, attacker_ability: 129, move_flags: MOVE_FLAG_BITE }, expected: rollsFrom(99) },
  // Mega Launcher (127) on pulse BP 80 special -> 120; floor(22*120*137/119)=3039 -> /50+2=62; STAB 93.
  { name: 'Mega Launcher pulse', input: { ...base, category: 1, attacker_ability: 127, move_flags: MOVE_FLAG_PULSE }, expected: rollsFrom(93) },
  // Reckless (91) on recoil BP 120 -> 144; floor(22*144*123/101)=3858 -> /50+2=79; STAB 118.
  { name: 'Reckless recoil', input: { ...base, power: 120, attacker_ability: 91, move_flags: MOVE_FLAG_RECOIL }, expected: rollsFrom(118) },
  // Sand Force (95) in Sand (8) with Ground (4) BP 80 -> 104, vs Normal (0) neutral, no STAB: floor(22*104*123/101)=2786 -> /50+2=57.
  { name: 'Sand Force in Sand', input: { ...base, move_type: 4, weather: 8, attacker_ability: 95 }, expected: rollsFrom(57) },
  // Sandstorm (8) Rock (5) defender SpD x1.5: SpD 119 -> floor(119*15/10)=178; Special Fire (10) BP 80 vs Rock (5) 0.5x, no STAB:
  // floor(22*80*137/178)=1354 -> /50+2=29 -> 0.5x = floor(29*5/10)=14.
  { name: 'Sandstorm Rock SpD boost', input: { ...base, category: 1, move_type: 10, weather: 8, defender_type_1: 5, defender_type_2: 5 }, expected: rollsFrom(14) },
  // Solar Power (96) in Sun (32) Special Normal (0) STAB: SpA 137 -> floor(137*15/10)=205; floor(22*80*205/119)=3031 -> /50+2=62; STAB 93.
  { name: 'Solar Power in Sun', input: { ...base, category: 1, weather: 32, attacker_ability: 96 }, expected: rollsFrom(93) },
  // Blaze (66) active pinch Fire (10) Special STAB: SpA 137 -> 205 -> 62 -> STAB 93.
  { name: 'Blaze pinch active', input: { ...base, category: 1, move_type: 10, attacker_type_1: 10, attacker_type_2: 10, attacker_ability: 66, attacker_pinch_active: 1 }, expected: rollsFrom(93) },
  // Blaze inactive pinch -> SpA 137 -> 42 -> STAB 63.
  { name: 'Blaze pinch inactive', input: { ...base, category: 1, move_type: 10, attacker_type_1: 10, attacker_type_2: 10, attacker_ability: 66, attacker_pinch_active: 0 }, expected: rollsFrom(63) },
  // Filter (101) / Solid Rock (261) / Prism Armor (166) on 2x super-effective (Fighting 1 vs Normal 0, no STAB):
  // base 44 -> floor(44*75/100)=33 -> 2x = 66.
  { name: 'Filter SE reduction', input: { ...base, move_type: 1, defender_ability: 101 }, expected: rollsFrom(66) },
  { name: 'Solid Rock SE reduction', input: { ...base, move_type: 1, defender_ability: 261 }, expected: rollsFrom(66) },
  { name: 'Prism Armor SE reduction', input: { ...base, move_type: 1, defender_ability: 166 }, expected: rollsFrom(66) },
  // Multiscale (81) full HP: base 44 -> floor(44/2)=22 -> STAB 33.
  { name: 'Multiscale full HP', input: { ...base, defender_ability: 81, defender_full_hp: 1 }, expected: rollsFrom(33) },
  // Multiscale damaged: base 44 -> STAB 66.
  { name: 'Multiscale damaged', input: { ...base, defender_ability: 81, defender_full_hp: 0 }, expected: rollsFrom(66) },
  // Fluffy (161) on Fire (10) contact move with odd pre-Fluffy damage (BP 75, Iron Fist -> 90, Charcoal -> 108 -> base 59):
  // CFRU damage_calc.c:3159-3167 doubles for Fire FIRST (59*2=118), then halves for contact (floor(118/2)=59, NOT 58).
  { name: 'Fluffy Fire contact odd damage order', input: { ...base, power: 75, move_type: 10, attacker_ability: 93, defender_ability: 161, attacker_hold_effect: HOLD_EFFECT_TYPE_BOOST, attacker_item_param: 10, move_flags: MOVE_FLAG_CONTACT | MOVE_FLAG_PUNCH }, expected: rollsFrom(59) },
  // Fluffy (161) on Fire (10) contact move vs Normal (0), no STAB: base 44 -> Fire *2=88 -> contact floor(88/2)=44.
  { name: 'Fluffy Fire contact', input: { ...base, move_type: 10, defender_ability: 161, move_flags: MOVE_FLAG_CONTACT }, expected: rollsFrom(44) },
  // Fluffy (161) on Fire (10) non-contact: base 44 -> *2 = 88.
  { name: 'Fluffy Fire non-contact', input: { ...base, move_type: 10, defender_ability: 161, move_flags: 0 }, expected: rollsFrom(88) },
  // Fluffy (161) on Normal contact STAB: base 44 -> /2 = 22 -> STAB 33.
  { name: 'Fluffy Normal contact', input: { ...base, defender_ability: 161, move_flags: MOVE_FLAG_CONTACT }, expected: rollsFrom(33) },
  // Dry Skin (98) vs Water = immune; vs Fire = floor(44*125/100)=55.
  { name: 'Dry Skin Water immune', input: { ...base, move_type: 11, defender_ability: 98 }, expected: Array(16).fill(0) },
  { name: 'Dry Skin Fire weakness', input: { ...base, move_type: 10, defender_ability: 98 }, expected: rollsFrom(55) },
  // Water Bubble (177) attacker Water (11) BP 80->160 (no STAB): floor(22*160*123/101)=4286 -> /50+2=87.
  { name: 'Water Bubble attacker', input: { ...base, move_type: 11, attacker_ability: 177 }, expected: rollsFrom(87) },
  // Water Bubble (177) defender Fire (10): base 44 -> /2 = 22.
  { name: 'Water Bubble defender', input: { ...base, move_type: 10, defender_ability: 177 }, expected: rollsFrom(22) },
  // Punk Rock (246) attacker + defender sound: BP 80->104 -> floor(22*104*137/119)=2634 -> /50+2=54 -> /2=27 -> STAB 40.
  { name: 'Punk Rock attacker+defender sound', input: { ...base, category: 1, attacker_ability: 246, defender_ability: 246, move_flags: MOVE_FLAG_SOUND }, expected: rollsFrom(40) },
  // Immunities: Levitate (26), Volt Absorb (10), Water Absorb (11), Flash Fire (18), Sap Sipper (113), Wonder Guard (25).
  { name: 'Levitate Ground immune', input: { ...base, move_type: 4, defender_ability: 26 }, expected: Array(16).fill(0) },
  { name: 'Volt Absorb Electric immune', input: { ...base, move_type: 13, defender_ability: 10 }, expected: Array(16).fill(0) },
  { name: 'Water Absorb Water immune', input: { ...base, move_type: 11, defender_ability: 11 }, expected: Array(16).fill(0) },
  { name: 'Flash Fire Fire immune', input: { ...base, move_type: 10, defender_ability: 18 }, expected: Array(16).fill(0) },
  { name: 'Sap Sipper Grass immune', input: { ...base, move_type: 12, defender_ability: 113 }, expected: Array(16).fill(0) },
  { name: 'Wonder Guard neutral immune', input: { ...base, move_type: 0, defender_ability: 25 }, expected: Array(16).fill(0) },
  { name: 'Wonder Guard SE hits', input: { ...base, move_type: 1, defender_ability: 25 }, expected: rollsFrom(88) },
  // Held Items: Choice Band (29, 0) Atk 123->184 -> floor(22*80*184/101)=3206 -> /50+2=66 -> STAB 99.
  { name: 'Choice Band physical', input: { ...base, attacker_hold_effect: HOLD_EFFECT_CHOICE, attacker_item_param: 0 }, expected: rollsFrom(99) },
  // Choice Specs (29, 1) SpA 137->205 -> floor(22*80*205/119)=3031 -> /50+2=62 -> STAB 93.
  { name: 'Choice Specs special', input: { ...base, category: 1, attacker_hold_effect: HOLD_EFFECT_CHOICE, attacker_item_param: 1 }, expected: rollsFrom(93) },
  // Pixie Plate (72, 23) Fairy (23) BP 80->96 vs Dragon (16) 2x, Fairy STAB:
  // floor(22*96*137/119)=2431 -> /50+2=50 -> STAB 75 -> 2x = 150.
  { name: 'Pixie Plate Fairy boost', input: { ...base, category: 1, move_type: 23, attacker_type_1: 23, attacker_type_2: 23, defender_type_1: 16, defender_type_2: 16, attacker_hold_effect: HOLD_EFFECT_PLATE, attacker_item_param: 23 }, expected: rollsFrom(150) },
  // Charcoal (129, 10) Fire (10) BP 80->96 vs Grass (12) 2x, Fire STAB:
  // floor(22*96*137/119)=2431 -> /50+2=50 -> STAB 75 -> 2x = 150.
  { name: 'Charcoal Fire boost', input: { ...base, category: 1, move_type: 10, attacker_type_1: 10, attacker_type_2: 10, defender_type_1: 12, defender_type_2: 12, attacker_hold_effect: HOLD_EFFECT_TYPE_BOOST, attacker_item_param: 10 }, expected: rollsFrom(150) },
  // Eviolite (71) NFE Physical Def 101->151: floor(22*80*123/151)=1433 -> /50+2=30 -> STAB 45.
  { name: 'Eviolite NFE physical', input: { ...base, defender_hold_effect: HOLD_EFFECT_EVIOLITE, defender_can_evolve: 1 }, expected: rollsFrom(45) },
  // Eviolite (71) NFE Special SpD 119->178: floor(22*80*137/178)=1354 -> /50+2=29 -> STAB 43.
  { name: 'Eviolite NFE special', input: { ...base, category: 1, defender_hold_effect: HOLD_EFFECT_EVIOLITE, defender_can_evolve: 1 }, expected: rollsFrom(43) },
  // Eviolite (71) fully evolved (defender_can_evolve=0): neutral -> STAB 66.
  { name: 'Eviolite fully evolved neutral', input: { ...base, defender_hold_effect: HOLD_EFFECT_EVIOLITE, defender_can_evolve: 0 }, expected: rollsFrom(66) },
];

for (const tc of extendedCases) {
  const actual = calculateUnboundDamage(Object.freeze({ ...tc.input }));
  assert.deepEqual(actual, tc.expected, `Extended CFRU case failed: ${tc.name}`);
}

// 3. Fail-closed invalid input checks.
const invalid = [
  null, undefined, [], {}, { ...base, terrain: 0 }, { ...base, extra_key: 0 },
  ...['attacker_ability', 'defender_ability', 'attacker_hold_effect', 'defender_hold_effect']
    .map(field => ({ ...base, [field]: 255 })),
  ...['move_type', 'attacker_type_1', 'attacker_type_2', 'defender_type_1', 'defender_type_2']
    .flatMap(field => [9, 18, 20, 24, -1, '0'].map(value => ({ ...base, [field]: value }))),
  ...[2, 4, 33, -1, '0'].map(weather => ({ ...base, weather })),
  { ...base, attacker_ability: 47 }, { ...base, defender_ability: 37 },
  { ...base, attacker_hold_effect: 70 }, { ...base, defender_hold_effect: 74 },
  { ...base, attacker_status: 1 }, { ...base, category: 2 },
  { ...base, screens: 4 }, { ...base, critical: true },
  // Extended fail-closed checks: missing conditional flags or out-of-range params.
  { ...base, move_flags: -1 }, { ...base, move_flags: 512 }, { ...base, move_flags: 1.5 },
  { ...base, attacker_ability: 66 }, // Blaze without attacker_pinch_active
  { ...base, attacker_ability: 66, attacker_pinch_active: 2 },
  { ...base, defender_ability: 81 }, // Multiscale without defender_full_hp
  { ...base, defender_ability: 169, defender_full_hp: 2 },
  { ...base, defender_hold_effect: HOLD_EFFECT_EVIOLITE }, // Eviolite without defender_can_evolve
  { ...base, defender_hold_effect: HOLD_EFFECT_EVIOLITE, defender_can_evolve: 2 },
  { ...base, attacker_hold_effect: HOLD_EFFECT_CHOICE }, // Choice without param
  { ...base, attacker_hold_effect: HOLD_EFFECT_CHOICE, attacker_item_param: 2 },
  { ...base, attacker_hold_effect: HOLD_EFFECT_TYPE_BOOST }, // Type boost without type param
  { ...base, attacker_hold_effect: HOLD_EFFECT_TYPE_BOOST, attacker_item_param: 9 },
  { ...base, attacker_hold_effect: HOLD_EFFECT_PLATE }, // Plate without type param
  { ...base, attacker_hold_effect: HOLD_EFFECT_PLATE, attacker_item_param: 9 },
  { ...base, attacker_hold_effect: 47, attacker_item_param: 0 }, // Legacy invented Choice ID refused
  { ...base, defender_hold_effect: 82, defender_can_evolve: 1 }, // Legacy invented Eviolite ID refused
  { ...base, attacker_hold_effect: 130, attacker_item_param: 10 }, // Legacy invented Type-boost ID refused
  { ...base, attacker_hold_effect: HOLD_EFFECT_LIFE_ORB, attacker_item_param: 1 },
  { ...base, attacker_hold_effect: HOLD_EFFECT_EXPERT_BELT, attacker_item_param: 1 },
  { ...base, defender_hold_effect: HOLD_EFFECT_ASSAULT_VEST, attacker_item_param: 1 },
];
for (const [field, low, high] of [
  ['level', 1, 100], ['power', 1, 150],
  ...['attack', 'sp_attack', 'defense', 'sp_defense'].map(field => [field, 1, 999]),
  ...['attack_stage', 'sp_attack_stage', 'defense_stage', 'sp_defense_stage'].map(field => [field, 0, 12]),
]) {
  for (const value of [low - 1, high + 1, 1.5, NaN, Infinity, '1']) {
    invalid.push({ ...base, [field]: value });
  }
}
for (const field of Object.keys(base)) {
  const missing = { ...base };
  delete missing[field];
  invalid.push(missing);
}
// Refuse unsupported state even when a type immunity would otherwise short-circuit.
invalid.push({ ...base, move_type: 16, defender_type_1: 23, attacker_ability: 255 });
invalid.push({ ...base, move_type: 4, defender_ability: 26, attacker_ability: 66 }); // missing pinch even vs Levitate
for (const input of invalid) assert.throws(() => calculateUnboundDamage(input));

// 4. End-to-end check on shipped app/src/main/assets/unbound_calc_bundle.js addon wrapper.
const bundlePath = path.join(__dirname, '..', '..', 'app', 'src', 'main', 'assets', 'unbound_calc_bundle.js');
const bundleSrc = fs.readFileSync(bundlePath, 'utf8');
let delegated = false;
const sandbox = {
  globalThis: null,
  DualDexCalc: {
    calculateDamage(str) {
      delegated = true;
      return JSON.stringify({ delegated: true, raw: str });
    },
  },
};
sandbox.globalThis = sandbox;
vm.runInNewContext(bundleSrc, sandbox);
const bundleRes = JSON.parse(sandbox.DualDexCalc.calculateDamage(JSON.stringify({
  typeSystem: 'unbound_cfru',
  field: { gameType: 'Singles' },
  unbound: { ...base, attacker_hold_effect: HOLD_EFFECT_CHOICE, attacker_item_param: 0 },
  display: { attackerName: 'Garchomp', defenderName: 'Snorlax', moveName: 'Strength', defenderMaxHP: 200 },
})));
assert.equal(bundleRes.success, true);
assert.equal(bundleRes.typeSystem, 'unbound_cfru');
assert.deepEqual(bundleRes.damage, rollsFrom(99));
assert.equal(bundleRes.minDamage, 84);
assert.equal(bundleRes.maxDamage, 99);
// Doubles request must fail closed inside bundle.
const doublesRes = JSON.parse(sandbox.DualDexCalc.calculateDamage(JSON.stringify({
  typeSystem: 'unbound_cfru',
  field: { gameType: 'Doubles' },
  unbound: base,
  display: { attackerName: 'A', defenderName: 'B', moveName: 'Tackle', defenderMaxHP: 100 },
})));
assert.equal(doublesRes.success, false);
// Non-Unbound request delegates untouched to frozen core bundle.
const nonUnbound = JSON.parse(sandbox.DualDexCalc.calculateDamage(JSON.stringify({ gen: 3 })));
assert.equal(delegated, true);
assert.equal(nonUnbound.delegated, true);

console.log(
  `unbound js parity: ${corpus.cases.length} oracle cases (${rolls} rolls, ${mismatches} mismatches) ` +
  `+ ${extendedCases.length} extended CFRU cases + bundle wrapper OK`
);
if (mismatches || errors) process.exitCode = 1;
