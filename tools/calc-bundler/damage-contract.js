'use strict';

// Final invariant of every successful calculator response. DamageCalculator.kt (parseCalcResponseJson)
// and native/tests/test_native_fuzz_corpus.c (check_response) enforce the same shapes; change all three
// together. See "Response contract" in docs/QUICKJS_CALCULATOR_TESTS.md.

const MAX_INT32 = 0x7fffffff;

function isDamageInteger(value) {
  return typeof value === 'number' && Number.isInteger(value) && value >= 0 && value <= MAX_INT32;
}

function isRollArray(value) {
  return Array.isArray(value) && value.length > 0 && value.every(isDamageInteger);
}

function equalRolls(left, right) {
  return isRollArray(left) && left.length === right.length && left.every((roll, i) => roll === right[i]);
}

const sum = values => values.reduce((total, value) => total + value, 0);

function damageShapeOk({ damage, minDamage, maxDamage, range, repeatedStrike }) {
  if (repeatedStrike) {
    // H&S repeated strikes deliberately publish no flat rolls or range: their totals are not one
    // distribution. The first strike's rolls are checked instead.
    return isRollArray(repeatedStrike.firstStrikeRolls) && isDamageInteger(minDamage) &&
      isDamageInteger(maxDamage) && minDamage <= maxDamage &&
      Array.isArray(damage) && damage.length === 0 && Array.isArray(range) && range.length === 0;
  }
  if (!Array.isArray(damage) || damage.length === 0 || !isRollArray(range) || range.length !== 2) return false;
  const [low, high] = range;
  if (damage.some(Array.isArray)) {
    // @smogon/calc multi-hit: one roll array per hit. minDamage/maxDamage are the first and last hit's
    // rolls, never a total; only `range` sums the hits.
    return damage.every(isRollArray) &&
      equalRolls(minDamage, damage[0]) && equalRolls(maxDamage, damage[damage.length - 1]) &&
      low === sum(damage.map(hit => Math.min(...hit))) && high === sum(damage.map(hit => Math.max(...hit)));
  }
  if (!isRollArray(damage) || minDamage !== Math.min(...damage) || maxDamage !== Math.max(...damage)) return false;
  if (low === minDamage && high === maxDamage) return true;
  // @smogon/calc fixed-damage multi-hit (Parental Bond Seismic Toss): the same number once per hit, and
  // `range` is their total. A vector of 16 is always a roll vector, for the library too.
  return damage.length > 1 && damage.length < 16 && minDamage === maxDamage &&
    low === high && low === sum(damage);
}

function assertDamageContract(response) {
  if (!damageShapeOk(response)) throw new Error('Invalid non-finite or inconsistent damage calculation');
  return response;
}

module.exports = { assertDamageContract };
