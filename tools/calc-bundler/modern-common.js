// Shared fail-closed request parsing and result shaping for the two bundles
// built on @smogon/calc 0.11.0's Gen 6-9 mechanics: champions_entry.js and
// gen69_entry.js. Anything a request does not spell correctly is an error;
// anything the engine would silently assume is reported in `assumptions`.

import { calculate, Pokemon, Move, Field } from '@smogon/calc';
import { getFinalSpeed, checkAirLock, checkItem, checkEmbody } from '@smogon/calc/dist/mechanics/util';

export const STATS6 = ['hp', 'atk', 'def', 'spa', 'spd', 'spe'];
const BOOST_KEYS = ['atk', 'def', 'spa', 'spd', 'spe'];
const STATUSES = ['', 'brn', 'par', 'psn', 'tox', 'slp', 'frz'];
const ROLLS = 16;

export const hasOwn = (obj, key) => Object.prototype.hasOwnProperty.call(obj, key);
export const toID = (text) => ('' + text).toLowerCase().replace(/[^a-z0-9]+/g, '');

export function fail(message) {
  throw new Error(message);
}

export function checkKeys(where, obj, allowed) {
  if (obj === null || typeof obj !== 'object' || Array.isArray(obj)) fail(where + ' must be an object');
  for (const key of Object.keys(obj)) {
    if (!allowed.includes(key)) fail('Unsupported ' + where + ' field: ' + JSON.stringify(key));
  }
}

export function intInRange(where, value, min, max) {
  if (!Number.isInteger(value) || value < min || value > max) {
    fail(where + ' must be an integer in ' + min + '..' + max + ', got ' + JSON.stringify(value));
  }
  return value;
}

export function optionalInt(where, raw, key, min, max, fallback) {
  return raw[key] === undefined ? fallback : intInRange(where + '.' + key, raw[key], min, max);
}

export function optionalBool(where, raw, key) {
  if (raw[key] === undefined) return false;
  if (typeof raw[key] !== 'boolean') fail(where + '.' + key + ' must be a boolean');
  return raw[key];
}

export function oneOf(where, value, allowed) {
  if (!allowed.includes(value)) fail(where + ' must be one of ' + allowed.join(', ') + '; got ' + JSON.stringify(value));
  return value;
}

/** Exact id lookup; the id check also rejects inherited names such as "constructor". */
export function lookup(table, kind, raw) {
  if (typeof raw !== 'string' || raw.trim() === '') fail(kind + ' must be a non-empty string');
  const id = toID(raw);
  const found = table.get(id);
  if (!found || found.id !== id) fail('Unknown ' + kind + ': ' + JSON.stringify(raw));
  return found;
}

/** A complete per-stat table; missing stats take `fallback`. */
export function parseStatTable(where, raw, min, max, fallback) {
  const out = {};
  for (const stat of STATS6) out[stat] = fallback;
  if (raw === undefined) return out;
  checkKeys(where, raw, STATS6);
  for (const stat of Object.keys(raw)) out[stat] = intInRange(where + '.' + stat, raw[stat], min, max);
  return out;
}

export const sumStats = (table) => STATS6.reduce((sum, stat) => sum + table[stat], 0);

/** Standard Gen 3+ spread: EVs 0..252 per stat and at most 510 in total, IVs 0..31. */
export function parseEvIvSpread(where, raw) {
  const evs = parseStatTable(where + '.evs', raw.evs, 0, 252, 0);
  const total = sumStats(evs);
  if (total > 510) fail(where + '.evs total ' + total + ' exceeds 510');
  return { evs, ivs: parseStatTable(where + '.ivs', raw.ivs, 0, 31, 31), level: optionalInt(where, raw, 'level', 1, 100, 50) };
}

const POKEMON_KEYS = ['species', 'megaForm', 'nature', 'ability', 'abilityOn', 'item', 'boosts', 'status', 'curHP', 'gender'];

/**
 * Builds one Pokemon.
 *   rules.gens        @smogon/calc Generation
 *   rules.extraKeys   additional accepted fields (spread / generation gimmicks)
 *   rules.spread      (where, raw) => { evs, ivs, level }
 *   rules.mega        (where, raw, species, item) => { name, item, ability, patch } | fails
 *   rules.gimmicks    (where, raw, species) => extra Pokemon options
 */
export function buildPokemon(rules, where, raw, assumptions) {
  const gens = rules.gens;
  checkKeys(where, raw, POKEMON_KEYS.concat(rules.extraKeys));
  const base = lookup(gens.species, where + '.species', raw.species);
  if (/-(Mega|Primal)\b/.test(base.name)) {
    fail(where + '.species must be the base species; select ' + base.name + ' through ' + where + '.megaForm');
  }
  let item = raw.item === undefined || raw.item === null || raw.item === ''
    ? undefined : lookup(gens.items, where + '.item', raw.item).name;

  let name = base.name;
  let ability;
  let patch;
  if (raw.megaForm !== undefined && raw.megaForm !== null) {
    const form = rules.mega(where, raw, base, item);
    name = form.name;
    item = form.item;
    ability = form.ability;
    patch = form.patch;
    if (raw.ability !== undefined && raw.ability !== ability) {
      fail(where + '.ability: ' + name + ' always has ' + ability + ', got ' + JSON.stringify(raw.ability));
    }
  } else if (raw.ability !== undefined) {
    ability = lookup(gens.abilities, where + '.ability', raw.ability).name;
  } else {
    ability = base.abilities && base.abilities[0];
    assumptions.push(where + '.ability not given; using ' + (ability || 'none'));
  }

  let nature = 'Serious';
  if (raw.nature === undefined) assumptions.push(where + '.nature not given; using a neutral nature');
  else nature = lookup(gens.natures, where + '.nature', raw.nature).name;

  const boosts = {};
  for (const stat of BOOST_KEYS) boosts[stat] = 0;
  if (raw.boosts !== undefined) {
    checkKeys(where + '.boosts', raw.boosts, BOOST_KEYS);
    for (const stat of Object.keys(raw.boosts)) boosts[stat] = intInRange(where + '.boosts.' + stat, raw.boosts[stat], -6, 6);
  }
  const status = raw.status === undefined ? '' : oneOf(where + '.status', raw.status, STATUSES);
  const gender = raw.gender === undefined ? undefined : oneOf(where + '.gender', raw.gender, ['M', 'F', 'N']);
  const spread = rules.spread(where, raw);

  const pokemon = new Pokemon(gens, name, Object.assign({
    level: spread.level,
    evs: spread.evs,
    ivs: spread.ivs,
    nature,
    ability,
    abilityOn: optionalBool(where, raw, 'abilityOn'),
    item,
    boosts,
    status,
    gender,
    overrides: patch,
  }, rules.gimmicks(where, raw, base, ability)));
  // The constructor reads curHP 0 as "full", so validate against the real maximum here.
  // For a Dynamaxed Pokemon this is the pre-Dynamax HP; the engine scales it.
  pokemon.originalCurHP = optionalInt(where, raw, 'curHP', 1, pokemon.rawStats.hp, pokemon.rawStats.hp);
  return pokemon;
}

/** Protosynthesis / Quark Drive boosted stat. `auto` lets weather/terrain/Booster Energy decide. */
export function parseBoostedStat(where, raw, ability) {
  const isParadox = ability === 'Protosynthesis' || ability === 'Quark Drive';
  if (raw.boostedStat === undefined) return isParadox ? 'auto' : undefined;
  if (!isParadox) fail(where + '.boostedStat requires Protosynthesis or Quark Drive');
  return oneOf(where + '.boostedStat', raw.boostedStat, ['auto'].concat(BOOST_KEYS));
}

export function parseTera(gens, where, raw) {
  if (raw.teraType === undefined || raw.teraType === null) return undefined;
  const type = lookup(gens.types, where + '.teraType', raw.teraType).name;
  if (type === '???') fail(where + '.teraType is not a Tera Type: ' + JSON.stringify(raw.teraType));
  return type;
}

/** Move.hits is ignored by @smogon/calc for single-hit moves, so an out-of-range count must be refused here. */
export function parseHits(raw, data) {
  if (raw.hits === undefined) return undefined;
  const range = Array.isArray(data.multihit) ? data.multihit : [data.multihit || 1, data.multihit || 1];
  const min = data.multiaccuracy ? 1 : range[0];
  return intInRange('move.hits', raw.hits, min, range[1]);
}

const DOUBLES_ONLY_SIDE = ['isHelpingHand', 'isFriendGuard', 'isBattery', 'isPowerSpot', 'isSteelySpirit'];
const SIDE_FLAGS = ['isReflect', 'isLightScreen', 'isProtected', 'isTailwind', 'isForesight', 'isFlowerGift', 'isSR', 'isHelpingHand', 'isFriendGuard'];
const FIELD_FLAGS = ['isMagicRoom', 'isWonderRoom', 'isGravity', 'isAuraBreak', 'isFairyAura', 'isDarkAura'];
export const RUIN_FLAGS = ['isBeadsOfRuin', 'isSwordOfRuin', 'isTabletsOfRuin', 'isVesselOfRuin'];

/** rules: { gameType (default), weathers, terrains, fieldFlags, sideFlags } */
export function buildField(rules, raw) {
  const input = raw === undefined ? {} : raw;
  const fieldFlags = FIELD_FLAGS.concat(rules.fieldFlags);
  checkKeys('field', input, ['gameType', 'weather', 'terrain', 'isTrickRoom', 'attackerSide', 'defenderSide'].concat(fieldFlags));
  const options = {
    gameType: input.gameType === undefined ? rules.gameType : oneOf('field.gameType', input.gameType, ['Singles', 'Doubles']),
  };
  if (input.weather !== undefined && input.weather !== null) options.weather = oneOf('field.weather', input.weather, rules.weathers);
  if (input.terrain !== undefined && input.terrain !== null) options.terrain = oneOf('field.terrain', input.terrain, rules.terrains);
  for (const flag of fieldFlags) options[flag] = optionalBool('field', input, flag);
  const sideFlags = SIDE_FLAGS.concat(rules.sideFlags);
  for (const name of ['attackerSide', 'defenderSide']) {
    const side = input[name] === undefined ? {} : input[name];
    const where = 'field.' + name;
    checkKeys(where, side, sideFlags.concat(['spikes', 'isSwitching']));
    const out = { spikes: optionalInt(where, side, 'spikes', 0, 3, 0) };
    if (side.isSwitching !== undefined) out.isSwitching = oneOf(where + '.isSwitching', side.isSwitching, ['in', 'out']);
    for (const flag of sideFlags) {
      out[flag] = optionalBool(where, side, flag);
      if (out[flag] && options.gameType === 'Singles' && DOUBLES_ONLY_SIDE.includes(flag)) fail(where + '.' + flag + ' requires Doubles');
    }
    options[name] = out;
  }
  return { field: new Field(options), isTrickRoom: optionalBool('field', input, 'isTrickRoom') };
}

// ---------------------------------------------------------------------------
// Speed
// ---------------------------------------------------------------------------

// Damaging moves that always lower the target's Speed, in stages.
const SPEED_DROPS = {
  'Icy Wind': 1, Electroweb: 1, Bulldoze: 1, 'Rock Tomb': 1, 'Mud Shot': 1, 'Low Sweep': 1, Glaciate: 1, 'Drum Beating': 1, Pounce: 1,
};

function speedDropStages(move, attacker, defender) {
  const stages = SPEED_DROPS[move.originalName];
  if (!stages || move.isZ || move.isMax || attacker.hasAbility('Sheer Force')) return 0;
  if (defender.hasItem('Covert Cloak', 'Clear Amulet')) return 0;
  const ignored = attacker.hasAbility('Mold Breaker', 'Teravolt', 'Turboblaze') && !defender.hasItem('Ability Shield');
  if (defender.hasAbility('Full Metal Body')) return 0;
  if (!ignored) {
    if (defender.hasAbility('Clear Body', 'White Smoke', 'Shield Dust', 'Mirror Armor')) return 0;
    if (defender.hasAbility('Contrary')) return stages;
    if (defender.hasAbility('Simple')) return -2 * stages;
  }
  return -stages;
}

/** Trick Room action value: 10000 - speed, truncated to 13 bits, so 1809+ Speed wraps around to "fastest". */
export const trickRoomValue = (speed) => (10000 - speed) & 0x1fff;

function firstMover(attacker, defender, isTrickRoom) {
  const a = isTrickRoom ? trickRoomValue(attacker) : attacker;
  const d = isTrickRoom ? trickRoomValue(defender) : defender;
  return a === d ? 'tie' : a > d ? 'attacker' : 'defender';
}

function speedReport(gens, attacker, defender, move, battle, dealtDamage) {
  const field = battle.field.clone();
  const a = attacker.clone();
  const d = defender.clone();
  for (const p of [a, d]) {
    checkAirLock(p, field);
    checkItem(p, field.isMagicRoom);
    checkEmbody(p, gens);
  }
  const attackerSpeed = getFinalSpeed(gens, a, field, field.attackerSide);
  const defenderSpeed = getFinalSpeed(gens, d, field, field.defenderSide);
  const report = {
    attacker: attackerSpeed,
    defender: defenderSpeed,
    isTrickRoom: battle.isTrickRoom,
    // Within one priority bracket; the move's own bracket is `movePriority`.
    first: firstMover(attackerSpeed, defenderSpeed, battle.isTrickRoom),
    movePriority: move.priority,
  };
  const stages = dealtDamage ? speedDropStages(move, a, d) : 0;
  if (stages !== 0) {
    d.boosts.spe = Math.max(-6, Math.min(6, d.boosts.spe + stages));
    const after = getFinalSpeed(gens, d, field, field.defenderSide);
    report.defenderAfterMove = after;
    report.firstAfterMove = firstMover(attackerSpeed, after, battle.isTrickRoom);
  }
  return report;
}

// ---------------------------------------------------------------------------
// Result
// ---------------------------------------------------------------------------

/** @smogon/calc returns a number, 16 rolls, one number per strike, or 16 rolls per strike. */
function strikes(damage) {
  const flat = (n) => new Array(ROLLS).fill(n);
  if (typeof damage === 'number') return [flat(damage)];
  if (Array.isArray(damage) && damage.length === ROLLS && damage.every((d) => typeof d === 'number')) return [damage.slice()];
  if (Array.isArray(damage) && damage.length > 0) {
    return damage.map((strike) => {
      if (typeof strike === 'number') return flat(strike);
      if (Array.isArray(strike) && strike.length === ROLLS && strike.every((d) => typeof d === 'number')) return strike.slice();
      return fail('Unexpected damage shape from the engine');
    });
  }
  return fail('Unexpected damage shape from the engine');
}

const percent = (damage, hp) => Math.floor((damage * 1000) / hp) / 10;

function describe(pokemon) {
  return {
    species: pokemon.name,
    types: pokemon.types.slice(),
    teraType: pokemon.teraType || null,
    ability: pokemon.ability || null,
    item: pokemon.item || null,
    level: pokemon.level,
    baseStats: Object.assign({}, pokemon.species.baseStats),
    stats: Object.assign({}, pokemon.rawStats),
    maxHP: pokemon.maxHP(),
    curHP: pokemon.curHP(),
  };
}

/**
 * Runs the engine. `spec` holds the Pokemon as requested; `spec.engine`, when
 * given, holds the substituted objects the engine must see instead (see
 * champions_entry.js) and `spec.relabel(rawDesc)` restores the real names.
 */
export function runCalculation(spec) {
  const { gens, attacker, defender, move, battle, assumptions } = spec;
  const engine = Object.assign({ attacker, defender, move, field: battle.field }, spec.engine);
  if ([attacker, defender].some((p) => p.ability === 'Rivalry') && !spec.gendersGiven) {
    fail('Rivalry needs attacker.gender and defender.gender');
  }
  const result = calculate(gens, engine.attacker, engine.defender, engine.move, engine.field);
  if (spec.verify) spec.verify(result);
  const damageByHit = strikes(result.damage);
  const minDamage = damageByHit.reduce((sum, rolls) => sum + Math.min.apply(null, rolls), 0);
  const maxDamage = damageByHit.reduce((sum, rolls) => sum + Math.max.apply(null, rolls), 0);
  if (spec.relabel) spec.relabel(result.rawDesc);
  let desc = '';
  let koChance = '';
  if (maxDamage > 0) {
    desc = result.desc();
    koChance = result.kochance(false).text;
  }
  const maxHP = defender.maxHP();
  return {
    damage: damageByHit.length === 1 ? damageByHit[0] : null,
    damageByHit,
    range: [minDamage, maxDamage],
    minDamage,
    maxDamage,
    percentOfMaxHP: [percent(minDamage, maxHP), percent(maxDamage, maxHP)],
    movePower: result.move.bp,
    moveName: result.move.name,
    moveType: result.move.type,
    moveCategory: result.move.category,
    isSpread: battle.field.gameType !== 'Singles' && ['allAdjacent', 'allAdjacentFoes'].includes(result.move.target),
    attacker: describe(attacker),
    defender: describe(defender),
    speed: speedReport(gens, attacker, defender, move, battle, maxDamage > 0),
    koChance,
    desc,
    assumptions,
  };
}

/** Wraps a request handler as the engine's calculateDamage(jsonString) => jsonString. */
export function jsonBoundary(handler) {
  return function calculateDamage(inputJsonStr) {
    try {
      if (typeof inputJsonStr !== 'string') fail('Input must be a JSON string');
      return JSON.stringify(Object.assign({ success: true }, handler(JSON.parse(inputJsonStr))));
    } catch (e) {
      return JSON.stringify({ success: false, error: e && e.message ? e.message : String(e) });
    }
  };
}

export function buildMove(gens, attacker, data, options) {
  return new Move(gens, data.name, Object.assign({ ability: attacker.ability, item: attacker.item, species: attacker.name }, options));
}
