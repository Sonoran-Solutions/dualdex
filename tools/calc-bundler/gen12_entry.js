// DualDex Gen 1-2 (RBY / GSC) cartridge-accurate calculator entrypoint.
//
// Bundled to app/src/main/assets/gen12_calc_bundle.js by `npm run build:gen12`
// and evaluated in its own QuickJS context (JS_CALC_RULESET_GEN12), so it never
// shares globals with the Gen III / H&S calc_bundle.js.
//
// The damage formula itself is @smogon/calc@0.11.0's calculateRBYGSC
// (dist/mechanics/gen12.js). What this file fixes is the stats it is fed:
//
//  1. Stats.calcStatRBYFromDV (dist/stats.js) ignores `evs` and always adds the
//     maximum Stat Exp term (+63). We compute the real cartridge stats from DVs
//     and 16-bit Stat Exp in gen12-math.js instead.
//  2. calculate() (dist/calc.js) runs on attacker.clone() / defender.clone(),
//     and Pokemon.prototype.clone (dist/pokemon.js) rebuilds the object with
//     `new Pokemon(...)`, which recomputes rawStats/stats/originalCurHP from the
//     +63 formula. Our Pokemon instances therefore carry their own clone() that
//     re-installs the true stats on every copy.
//  3. calculateRBYGSC starts with computeFinalStats (dist/mechanics/util.js),
//     which overwrites `stats` from `rawStats` + boosts and knows nothing about
//     Gen 1 badge boosts or live battle-struct stats. The installed `stats`
//     object exposes read-only accessors holding our effective stats (stage ->
//     Gen 1 badge -> paralysis for Speed, or the injected liveStats), so those
//     writes are ignored. Critical hits that ignore modifiers (`ignoreMods`)
//     read `rawStats`, which stay the true unboosted, un-badged party stats.
//
// A caller that knows actual stats has two ways to supply them, and they are not
// interchangeable:
//   rawStats   unmodified stats as the status screen shows them. They replace the
//              DV/Stat Exp result, so stages, badges, burn, screens and critical
//              hits all apply to them. rawStats.hp is the maximum HP every
//              percentage, KO chance and description is computed from.
//   liveStats  battle-struct values that already include every modifier. They
//              replace the effective stat only; critical hits ignore them.

import { calculate, Generations, Pokemon, Move, Field } from '@smogon/calc';
import {
  MAX_DV, MAX_STAT_EXP, calcRawStats, hpDV, applyStage, badgeBoost, gen2HiddenPower,
} from './gen12-math.js';

const STATS6 = ['hp', 'atk', 'def', 'spa', 'spd', 'spe'];
const DV_KEYS = ['atk', 'def', 'spe', 'spc'];
const STAT_EXP_KEYS = ['hp', 'atk', 'def', 'spe', 'spc'];
const STATUSES = ['', 'brn', 'par', 'psn', 'tox', 'slp', 'frz'];
const POKEMON_KEYS = ['species', 'level', 'dvs', 'statExp', 'boosts', 'status', 'curHP', 'item', 'badges', 'rawStats', 'liveStats'];
const SIDE_KEYS = ['isReflect', 'isLightScreen', 'isProtected', 'isForesight'];
const GEN2_WEATHERS = ['Sun', 'Rain', 'Sand'];

const hasOwn = (obj, key) => Object.prototype.hasOwnProperty.call(obj, key);
const toID = (text) => ('' + text).toLowerCase().replace(/[^a-z0-9]+/g, '');

function fail(message) {
  throw new Error(message);
}

function isPlainObject(value) {
  return value !== null && typeof value === 'object' && !Array.isArray(value);
}

function checkKeys(where, obj, allowed) {
  if (!isPlainObject(obj)) fail(where + ' must be an object');
  for (const key of Object.keys(obj)) {
    if (!allowed.includes(key)) fail('Unsupported ' + where + ' field: ' + JSON.stringify(key));
  }
}

function intInRange(where, value, min, max) {
  if (!Number.isInteger(value) || value < min || value > max) {
    fail(where + ' must be an integer in ' + min + '..' + max + ', got ' + JSON.stringify(value));
  }
  return value;
}

function parseDVs(where, raw) {
  const dvs = { atk: MAX_DV, def: MAX_DV, spe: MAX_DV, spc: MAX_DV };
  if (raw === undefined) return dvs;
  checkKeys(where, raw, DV_KEYS.concat(['hp']));
  for (const key of DV_KEYS) {
    if (hasOwn(raw, key)) dvs[key] = intInRange(where + '.' + key, raw[key], 0, MAX_DV);
  }
  if (hasOwn(raw, 'hp')) {
    const supplied = intInRange(where + '.hp', raw.hp, 0, MAX_DV);
    if (supplied !== hpDV(dvs)) {
      fail(where + '.hp (' + supplied + ') does not match the HP DV derived from the Atk/Def/Spe/Spc DVs (' + hpDV(dvs) + ')');
    }
  }
  return dvs;
}

function parseStatExp(where, raw) {
  const out = { hp: 0, atk: 0, def: 0, spe: 0, spc: 0 };
  if (raw === undefined) return out;
  checkKeys(where, raw, STAT_EXP_KEYS);
  for (const key of STAT_EXP_KEYS) {
    if (hasOwn(raw, key)) out[key] = intInRange(where + '.' + key, raw[key], 0, MAX_STAT_EXP);
  }
  return out;
}

// Gen 1 has one Special stat: `spc` is accepted as an alias for spa+spd, and
// spa/spd must agree. Gen 2 has split Special stages and no `spc` alias.
function parseSpecialSplit(where, raw, gen, validate) {
  const out = {};
  for (const key of ['atk', 'def', 'spa', 'spd', 'spe']) {
    if (hasOwn(raw, key)) out[key] = validate(where + '.' + key, raw[key]);
  }
  if (hasOwn(raw, 'spc')) {
    if (gen !== 1) fail(where + '.spc is only valid in Gen 1 (Gen 2 splits Special into spa/spd)');
    const spc = validate(where + '.spc', raw.spc);
    for (const key of ['spa', 'spd']) {
      if (hasOwn(out, key) && out[key] !== spc) fail(where + '.' + key + ' must equal ' + where + '.spc in Gen 1');
      out[key] = spc;
    }
  }
  if (gen === 1 && hasOwn(out, 'spa') !== hasOwn(out, 'spd')) {
    const value = hasOwn(out, 'spa') ? out.spa : out.spd;
    out.spa = value;
    out.spd = value;
  }
  if (gen === 1 && out.spa !== out.spd) fail(where + '.spa and ' + where + '.spd must match in Gen 1 (unified Special)');
  return out;
}

function parseBoosts(where, raw, gen) {
  const boosts = { atk: 0, def: 0, spa: 0, spd: 0, spe: 0 };
  if (raw === undefined) return boosts;
  checkKeys(where, raw, ['atk', 'def', 'spa', 'spd', 'spe', 'spc']);
  return Object.assign(boosts, parseSpecialSplit(where, raw, gen, (w, v) => intInRange(w, v, -6, 6)));
}

// Shared by rawStats and liveStats; see the header for how the two differ.
function parseStats(where, raw, gen) {
  if (raw === undefined) return {};
  checkKeys(where, raw, STATS6.concat(['spc']));
  const out = parseSpecialSplit(where, raw, gen, (w, v) => intInRange(w, v, 1, 999));
  if (hasOwn(raw, 'hp')) out.hp = intInRange(where + '.hp', raw.hp, 1, 999);
  return out;
}

function parseBadges(where, raw, gen) {
  const out = { atk: false, def: false, spe: false, spc: false };
  if (raw === undefined) return out;
  checkKeys(where, raw, ['atk', 'def', 'spe', 'spc']);
  for (const key of Object.keys(raw)) {
    if (typeof raw[key] !== 'boolean') fail(where + '.' + key + ' must be a boolean');
    out[key] = raw[key];
  }
  if (gen !== 1 && (out.atk || out.def || out.spe || out.spc)) {
    fail(where + ' badge boosts are only modelled for Gen 1');
  }
  return out;
}

// Effective (non-critical) battle stats. Atk/Def/SpA/SpD: stage multiplier,
// then the Gen 1 badge boost floor(x * 9 / 8). Speed additionally has
// paralysis floor(x / 4) (minimum 1); Speed is reported only, damage never
// reads it. liveStats, when supplied, are the live battle-struct values and
// replace the computed value for that stat verbatim.
function effectiveStats(gen, raw, boosts, badges, status, live) {
  const badgeFor = { atk: badges.atk, def: badges.def, spa: badges.spc, spd: badges.spc, spe: badges.spe };
  const eff = { hp: raw.hp };
  for (const stat of ['atk', 'def', 'spa', 'spd', 'spe']) {
    let value = applyStage(raw[stat], boosts[stat]);
    if (gen === 1 && badgeFor[stat]) value = badgeBoost(value);
    if (stat === 'spe' && status === 'par') value = Math.max(1, Math.floor(value / 4));
    eff[stat] = value;
  }
  for (const stat of Object.keys(live)) eff[stat] = live[stat];
  return eff;
}

function lockedStats(values) {
  const stats = {};
  for (const stat of STATS6) {
    Object.defineProperty(stats, stat, {
      enumerable: true,
      get: () => values[stat],
      // computeFinalStats() assigns here; the effective stat is already final.
      set: () => {},
    });
  }
  return stats;
}

const libraryClone = Pokemon.prototype.clone;

function installStats(pokemon, spec) {
  pokemon.rawStats = Object.assign({}, spec.rawStats);
  pokemon.stats = lockedStats(spec.effectiveStats);
  pokemon.originalCurHP = spec.curHP;
  pokemon.clone = function () {
    const copy = libraryClone.call(this);
    installStats(copy, spec);
    return copy;
  };
  return pokemon;
}

function buildPokemon(gen, gens, where, raw) {
  checkKeys(where, raw, POKEMON_KEYS);
  if (typeof raw.species !== 'string' || raw.species.trim() === '') fail(where + '.species must be a non-empty string');
  const species = gens.species.get(toID(raw.species));
  if (!species) fail('Unknown Gen ' + gen + ' species: ' + JSON.stringify(raw.species));

  const level = raw.level === undefined ? 50 : intInRange(where + '.level', raw.level, 1, 100);
  const dvs = parseDVs(where + '.dvs', raw.dvs);
  const statExp = parseStatExp(where + '.statExp', raw.statExp);
  const boosts = parseBoosts(where + '.boosts', raw.boosts, gen);
  const badges = parseBadges(where + '.badges', raw.badges, gen);
  const live = parseStats(where + '.liveStats', raw.liveStats, gen);

  const status = raw.status === undefined || raw.status === null ? '' : raw.status;
  if (!STATUSES.includes(status)) fail(where + '.status is not a supported status: ' + JSON.stringify(raw.status));

  let item;
  if (raw.item !== undefined && raw.item !== null && raw.item !== '') {
    if (gen === 1) fail(where + '.item: Gen 1 has no held items');
    if (typeof raw.item !== 'string') fail(where + '.item must be a string');
    const found = gens.items.get(toID(raw.item));
    if (!found) fail('Unknown Gen 2 item: ' + JSON.stringify(raw.item));
    item = found.name;
  }

  const rawStats = Object.assign(
    calcRawStats(species.baseStats, dvs, statExp, level),
    parseStats(where + '.rawStats', raw.rawStats, gen),
  );
  if (hasOwn(live, 'hp') && live.hp !== rawStats.hp) {
    fail(where + '.liveStats.hp (' + live.hp + ') does not match the max HP (' + rawStats.hp + ')');
  }
  // Both games store the burn-halved Attack in the battle struct, while the
  // damage routine below halves Attack for burn again: a live Atk with burn
  // would be halved twice, so refuse it instead of guessing.
  if (hasOwn(live, 'atk') && status === 'brn') {
    fail(where + '.liveStats.atk cannot be combined with status "brn" (the burn halving would apply twice)');
  }
  const curHP = raw.curHP === undefined ? rawStats.hp : intInRange(where + '.curHP', raw.curHP, 0, rawStats.hp);

  const pokemon = new Pokemon(gens, species.name, {
    level,
    // @smogon/calc stores Gen 1-2 DVs as IVs and reads them back with
    // floor(iv / 2) (Stats.IVToDV), so iv = 2 * dv round-trips exactly.
    ivs: { atk: dvs.atk * 2, def: dvs.def * 2, spe: dvs.spe * 2, spa: dvs.spc * 2, spd: dvs.spc * 2 },
    boosts,
    status,
    item,
  });
  const spec = {
    rawStats,
    effectiveStats: effectiveStats(gen, rawStats, boosts, badges, status, live),
    curHP,
  };
  return { pokemon: installStats(pokemon, spec), dvs, spec };
}

function buildMove(gen, gens, raw, attackerDVs) {
  checkKeys('move', raw, ['name', 'isCrit', 'overrides']);
  if (typeof raw.name !== 'string' || raw.name.trim() === '') fail('move.name must be a non-empty string');
  const data = gens.moves.get(toID(raw.name));
  if (!data) fail('Unknown Gen ' + gen + ' move: ' + JSON.stringify(raw.name));
  if (raw.isCrit !== undefined && typeof raw.isCrit !== 'boolean') fail('move.isCrit must be a boolean');
  const isCrit = raw.isCrit === true;

  const overrides = {};
  if (raw.overrides !== undefined) {
    checkKeys('move.overrides', raw.overrides, ['type', 'basePower']);
    if (hasOwn(raw.overrides, 'type')) {
      const type = gens.types.get(toID(raw.overrides.type));
      if (!type || type.name === '???') fail('Unknown Gen ' + gen + ' type: ' + JSON.stringify(raw.overrides.type));
      overrides.type = type.name;
    }
    if (hasOwn(raw.overrides, 'basePower')) {
      // Not 0: the library reads it as "no override" and would silently use the listed power.
      overrides.basePower = intInRange('move.overrides.basePower', raw.overrides.basePower, 1, 255);
    }
  }

  if (gen === 2 && data.name.startsWith('Hidden Power')
      && !hasOwn(overrides, 'type') && !hasOwn(overrides, 'basePower')) {
    const hp = gen2HiddenPower(attackerDVs);
    if (data.name !== 'Hidden Power' && data.type !== hp.type) {
      fail('move.name ' + JSON.stringify(data.name) + ' contradicts the attacker DVs, which give Hidden Power ' + hp.type);
    }
    overrides.type = hp.type;
    overrides.basePower = hp.power;
  }

  const options = Object.keys(overrides).length ? { overrides, isCrit } : { isCrit };
  const move = new Move(gens, data.name, options);
  // Move() forces Gen 1 high-critical-ratio moves (Slash, Razor Leaf,
  // Crabhammer) to crit; the caller's isCrit decides here, on every clone too.
  const libraryMoveClone = move.clone;
  const pin = (m) => {
    m.isCrit = isCrit;
    m.clone = function () { return pin(libraryMoveClone.call(this)); };
    return m;
  };
  return pin(move);
}

function buildField(gen, raw) {
  if (raw === undefined || raw === null) return new Field();
  checkKeys('field', raw, ['weather', 'attackerSide', 'defenderSide']);
  let weather;
  if (raw.weather !== undefined && raw.weather !== null && raw.weather !== '') {
    if (gen === 1) fail('field.weather: Gen 1 has no weather');
    if (!GEN2_WEATHERS.includes(raw.weather)) fail('field.weather must be one of ' + GEN2_WEATHERS.join(', '));
    weather = raw.weather;
  }
  const sides = {};
  for (const name of ['attackerSide', 'defenderSide']) {
    const side = {};
    if (raw[name] !== undefined) {
      checkKeys('field.' + name, raw[name], SIDE_KEYS);
      for (const key of Object.keys(raw[name])) {
        if (typeof raw[name][key] !== 'boolean') fail('field.' + name + '.' + key + ' must be a boolean');
        if (key === 'isForesight' && gen === 1) fail('field.' + name + '.isForesight: Foresight does not exist in Gen 1');
        side[key] = raw[name][key];
      }
    }
    sides[name] = side;
  }
  return new Field({ gameType: 'Singles', weather, attackerSide: sides.attackerSide, defenderSide: sides.defenderSide });
}

const ROLL_COUNT = 39; // random factor 217..255

function normaliseDamage(damage) {
  if (typeof damage === 'number') return new Array(ROLL_COUNT).fill(damage);
  if (Array.isArray(damage) && damage.length === ROLL_COUNT && damage.every((d) => typeof d === 'number')) {
    return damage.slice();
  }
  fail('Multi-hit damage matrices are not supported by the Gen 1-2 calculator');
}

function calculateDamage(inputJsonStr) {
  try {
    if (typeof inputJsonStr !== 'string') fail('Input must be a JSON string');
    const input = JSON.parse(inputJsonStr);
    checkKeys('input', input, ['gen', 'attacker', 'defender', 'move', 'field']);
    if (input.gen !== 1 && input.gen !== 2) fail('gen must be the integer 1 or 2, got ' + JSON.stringify(input.gen));
    const gen = input.gen;
    const gens = Generations.get(gen);

    const attacker = buildPokemon(gen, gens, 'attacker', input.attacker);
    const defender = buildPokemon(gen, gens, 'defender', input.defender);
    const move = buildMove(gen, gens, input.move, attacker.dvs);
    const field = buildField(gen, input.field);

    const result = calculate(gens, attacker.pokemon, defender.pokemon, move, field);
    const damage = normaliseDamage(result.damage);
    const minDamage = Math.min.apply(null, damage);
    const maxDamage = Math.max.apply(null, damage);
    let desc = '';
    try {
      desc = result.desc();
    } catch (e) {
      desc = '';
    }
    return JSON.stringify({
      success: true,
      gen,
      ruleset: gen === 1 ? 'gen1_rby' : 'gen2_gsc',
      damage,
      range: [minDamage, maxDamage],
      minDamage,
      maxDamage,
      movePower: result.move.bp,
      moveType: result.move.type,
      moveCategory: result.move.category,
      attackerRawStats: attacker.spec.rawStats,
      defenderRawStats: defender.spec.rawStats,
      attackerEffectiveStats: attacker.spec.effectiveStats,
      defenderEffectiveStats: defender.spec.effectiveStats,
      desc,
    });
  } catch (e) {
    return JSON.stringify({ success: false, error: e && e.message ? e.message : String(e) });
  }
}

globalThis.DualDexCalc = { calculateDamage };
