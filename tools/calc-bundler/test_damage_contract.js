'use strict';

const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const { assertDamageContract } = require('./damage-contract');

const response = (damage, minDamage, maxDamage, range) => ({ success: true, damage, minDamage, maxDamage, range });
const accepted = value => {
  try { return assertDamageContract(value) === value; } catch (error) { return false; }
};

const rolls = Array.from({ length: 16 }, (_, i) => 10 + i);
for (const valid of [
  response(rolls, 10, 25, [10, 25]),
  response([0], 0, 0, [0, 0]),
  response([50, 50], 50, 50, [100, 100]), // Fixed damage once per hit.
  response([[1, 2], [3, 4]], [1, 2], [3, 4], [4, 6]), // One roll list per hit.
  { ...response([], 4, 8, []), repeatedStrike: { firstStrikeRolls: [2, 4] } }
]) assert.ok(accepted(valid), JSON.stringify(valid));

for (const invalid of [
  response([999], 1, 2, [1, 2]),
  response([1, 2], 1, 3, [1, 3]),
  response([1, 5, 2], 1, 2, [1, 2]),
  response([2, 1], 2, 1, [2, 1]),
  response([1, 2], 1, 2, [1]),
  response([1, 2], 1, 2, [1, 3]),
  response([], 0, 0, [0, 0]),
  response(undefined, 0, 0, [0, 0]),
  ...[null, NaN, Infinity, -1, 1.5, '1', 2 ** 31].flatMap(bad => [
    response([bad], bad, bad, [bad, bad]),
    response([1, bad], 1, 1, [1, 1]),
    response([1], bad, 1, [1, 1]),
    response([1], 1, bad, [1, 1]),
    response([1], 1, 1, [1, bad]),
    response([[1, 2], [bad]], [1, 2], [bad], [1, 2]),
    response([[1, 2], bad], [1, 2], bad, [1, 2])
  ]),
  response([50, 50], 50, 50, [100, 101]),
  response([50, 50], 100, 100, [100, 100]),
  response([1, 2], 1, 2, [3, 3]),
  response(Array(16).fill(1), 1, 1, [16, 16]),
  response([[1, 2], [3, 4]], [1, 2], [3, 4], [4, 7]),
  response([[1, 2], [3, 4]], 4, 6, [4, 6]), // A fabricated total.
  response([[1, 2], [3, 4]], [1, 2], [1, 2], [4, 6]),
  response([[1, 2], []], [1, 2], [], [1, 2]),
  { ...response([4], 4, 8, [4, 8]), repeatedStrike: { firstStrikeRolls: [2, 4] } },
  { ...response([], 4, 8, []), repeatedStrike: { firstStrikeRolls: [null] } }
]) assert.ok(!accepted(invalid), JSON.stringify(invalid));

// The shipped bundle carries this contract.
const bundle = path.join(__dirname, '../../app/src/main/assets/calc_bundle.js');
vm.runInThisContext(fs.readFileSync(bundle, 'utf8'));
const calculate = (gen, attacker, defender, move, extra = {}) => JSON.parse(globalThis.DualDexCalc.calculateDamage(JSON.stringify({
  gen, attacker: { level: 50, ...attacker }, defender: { level: 50, ...defender }, move: typeof move === 'string' ? { name: move } : move,
  field: { gameType: 'Singles' }, ...extra
})));

const toss = calculate(6, { species: 'Kangaskhan-Mega', ability: 'Parental Bond' }, { species: 'Swampert' }, 'Seismic Toss');
assert.deepEqual([toss.success, toss.damage, toss.minDamage, toss.maxDamage, toss.range], [true, [50, 50], 50, 50, [100, 100]]);

// The library's own per-hit rolls, never a summed scalar: it assumes three Fury Attack hits and does not
// escalate Triple Kick, so neither total is the cartridge's.
for (const [species, move, hit, range] of [
  ['Fearow', 'Fury Attack', [10, 10, 10, 10, 10, 10, 10, 11, 11, 11, 11, 11, 11, 11, 11, 12], [30, 36]],
  ['Hitmontop', 'Triple Kick', [7, 7, 7, 7, 8, 8, 8, 8, 8, 8, 8, 8, 8, 8, 8, 9], [21, 27]]
]) {
  const multi = calculate(3, { species }, { species: 'Swampert' }, move);
  assert.deepEqual([multi.success, multi.damage, multi.minDamage, multi.maxDamage, multi.range],
    [true, [hit, hit, hit], hit, hit, range], move);
}

// H&S live operands are bounded before any arithmetic, on both sides.
const raw = { attack: 100, defense: 100, speed: 100, spAttack: 100, spDefense: 100 };
const neutral = [0, 0, 0, 0, 0, 0, 0, 0];
const earthquake = (attacker = {}, defender = {}) => calculate(3,
  { species: 'Swampert', ability: '(other)', rawStats: raw, statStages: neutral, ...attacker },
  { species: 'Snorlax', ability: '(other)', rawStats: raw, statStages: neutral, ...defender },
  { name: 'Earthquake', hnsMoveId: 89 }, { typeSystem: 'hns_2_0_5' });
const stage = (index, value) => neutral.map((old, i) => i === index ? value : old);
assert.equal(earthquake().success, true, 'honest H&S request');
assert.equal(earthquake({ rawStats: { ...raw, attack: 65535 } }).success, true, 'widest storable stat');
for (const value of [-6, 6]) assert.equal(earthquake({ statStages: stage(1, value) }).success, true, 'stage ' + value);
for (const value of [65536, 1000000, -1, 0, 1.5, null, '100']) {
  for (const stat of Object.keys(raw)) {
    const rawStats = { ...raw, [stat]: value };
    assert.equal(earthquake({ rawStats }).success, false, 'attacker ' + stat + ' ' + value);
    assert.equal(earthquake({}, { rawStats }).success, false, 'defender ' + stat + ' ' + value);
  }
}
for (const value of [255, 7, -7, 0.5, null, '1']) {
  for (let i = 0; i < neutral.length; i++) {
    assert.equal(earthquake({ statStages: stage(i, value) }).success, false, 'attacker stage ' + i + ' ' + value);
    assert.equal(earthquake({}, { statStages: stage(i, value) }).success, false, 'defender stage ' + i + ' ' + value);
  }
}
for (const statStages of [[], [0, 6], {}, 'x']) assert.equal(earthquake({ statStages }).success, false, JSON.stringify(statStages));

console.log('damage contract: response shapes, multi-hit fixtures and H&S operand bounds passed');
