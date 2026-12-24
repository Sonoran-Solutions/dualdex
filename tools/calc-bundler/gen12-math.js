// Gen 1-2 (RBY / GSC) cartridge stat arithmetic, kept free of @smogon/calc so
// every step is plain integer math that can be read against the disassemblies.
//
// Why this exists: @smogon/calc@0.11.0 `Stats.calcStatRBYFromDV` (dist/stats.js)
// ignores `evs` and hard-codes the maximum Stat Exp term (+63), so any Pokemon
// below 65535 Stat Exp gets the wrong stat. gen12_entry.js computes the true
// stats here and installs them on the library's Pokemon objects.

// The Gen 1-2 stage multipliers, identical to @smogon/calc's
// getModifiedStat() table for gen < 3 (pokered/pokecrystal StatModifierRatios:
// 25/100, 28/100, 33/100, 40/100, 50/100, 66/100, 1/1, 15/10, 2/1, 25/10, 3/1,
// 35/10, 4/1), clamped to 1..999.
const POSITIVE_STAGE = [1, 1.5, 2, 2.5, 3, 3.5, 4];
const NEGATIVE_STAGE_NUMERATORS = [100, 66, 50, 40, 33, 28, 25];

export const MAX_STAT_EXP = 65535;
export const MAX_DV = 15;

// Exact integer ceil(sqrt(n)) for 0 <= n <= 65535. Math.sqrt is exact for
// perfect squares in this range, and the correction step below makes the
// result exact for every other value regardless of float rounding.
export function ceilSqrt(n) {
  let r = Math.floor(Math.sqrt(n));
  while (r * r > n) r -= 1;
  if (r * r < n) r += 1;
  return r;
}

// The Stat Exp term of the cartridge stat formula: floor(min(255, ceil(sqrt(statExp))) / 4).
// 0 -> 0, 1 -> 0, 16 -> 1, 17 -> 1, 10000 -> 25, 65025 -> 63, 65535 -> 63.
export function statExpTerm(statExp) {
  return Math.floor(Math.min(255, ceilSqrt(statExp)) / 4);
}

export function calcHP(base, dv, statExp, level) {
  return Math.floor(((2 * (base + dv) + statExpTerm(statExp)) * level) / 100) + level + 10;
}

export function calcOther(base, dv, statExp, level) {
  return Math.floor(((2 * (base + dv) + statExpTerm(statExp)) * level) / 100) + 5;
}

// HP DV = the low bit of each of the Atk, Def, Spe, Spc DVs, in that order.
export function hpDV(dvs) {
  return ((dvs.atk & 1) << 3) | ((dvs.def & 1) << 2) | ((dvs.spe & 1) << 1) | (dvs.spc & 1);
}

// All six battle stats from the party data. Gen 1 has one Special base stat
// (the library stores it as spa === spd); Gen 2 splits SpA/SpD base stats but
// both still use the single Special DV and the single Special Stat Exp.
export function calcRawStats(baseStats, dvs, statExp, level) {
  return {
    hp: calcHP(baseStats.hp, hpDV(dvs), statExp.hp, level),
    atk: calcOther(baseStats.atk, dvs.atk, statExp.atk, level),
    def: calcOther(baseStats.def, dvs.def, statExp.def, level),
    spa: calcOther(baseStats.spa, dvs.spc, statExp.spc, level),
    spd: calcOther(baseStats.spd, dvs.spc, statExp.spc, level),
    spe: calcOther(baseStats.spe, dvs.spe, statExp.spe, level),
  };
}

export function applyStage(stat, stage) {
  let out;
  if (stage >= 0) {
    out = Math.floor(stat * POSITIVE_STAGE[stage]);
  } else {
    out = Math.floor((stat * NEGATIVE_STAGE_NUMERATORS[-stage]) / 100);
  }
  return Math.min(999, Math.max(1, out));
}

// Gen 1 badge boost: stat + floor(stat / 8) == floor(stat * 9 / 8), capped at 999.
export function badgeBoost(stat) {
  return Math.min(999, Math.floor((stat * 9) / 8));
}

// Gen 2 DV-derived Hidden Power (pokecrystal HiddenPowerDamage).
export const GEN2_HIDDEN_POWER_TYPES = [
  'Fighting', 'Flying', 'Poison', 'Ground', 'Rock', 'Bug', 'Ghost', 'Steel',
  'Fire', 'Water', 'Grass', 'Electric', 'Psychic', 'Ice', 'Dragon', 'Dark',
];

export function gen2HiddenPower(dvs) {
  const type = GEN2_HIDDEN_POWER_TYPES[(dvs.atk & 3) * 4 + (dvs.def & 3)];
  const msb = ((dvs.atk >> 3) << 3) | ((dvs.def >> 3) << 2) | ((dvs.spe >> 3) << 1) | (dvs.spc >> 3);
  const power = Math.floor((5 * msb + (dvs.spc & 3)) / 2) + 31;
  return { type, power };
}
