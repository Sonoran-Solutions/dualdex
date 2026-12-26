// DualDex Gen 4-5 (DPPt / HGSS / BW / B2W2) calculator entrypoint.
//
// Bundled to app/src/main/assets/gen45_calc_bundle.js by `npm run build:gen45`
// and evaluated in its own QuickJS context (JS_CALC_RULESET_GEN45), so it never
// shares globals with the Gen III / H&S or Gen 1-2 bundles.
//
// The damage formula is @smogon/calc@0.11.0's calculateDPP (gen4.js) and
// calculateBWXY (gen56.js). The library is permissive: it drops what it does not
// recognise and invents defaults. This file is the strict contract in front of
// it. It rejects anything it cannot represent, and works around these defaults:
//
//  1. An omitted ability becomes the species' first ability. Here it means "no
//     ability", and is echoed as null.
//  2. Pokemon.prototype.clone() rebuilds stats from IVs/EVs/nature and merges
//     type arrays by index (a one-type override of a dual type keeps the second
//     type). installSpec() reinstalls the real stats, HP and types on each clone.
//  3. Hidden Power has base power 0 (or a fixed 70), and Return / Frustration a
//     fixed 102. They are computed from the attacker's IVs and friendship.
//  4. Download is always applied as if the Pokemon had just switched in. Here it
//     needs abilityOn, so supplied stages can be the current ones.
//  5. Trick Room is not known. It has no effect on speed stats, but it reverses
//     the turn order that Payback and Analytic depend on.
//  6. Moves whose damage the library does not compute would report 0. They fail.
//  7. Fan-made (CAP) species, moves and abilities are listed. They are unknown here.
//  8. Its tables are plain objects, so "constructor" finds Object.prototype's. record() refuses it.
//  9. The Gen 5 path wraps at 16 and 32 bits like the cartridge, which turns extreme operands into
//     plausible small numbers. guardOverflow() refuses the request instead.
// 10. Moves that are always typeless ignore a type override. That override fails here.
// 11. Held items it does not list cannot be passed on. hasInertHeldItem says that one is held.
// 12. Klutz deletes the held item, so Acrobatics would count it as gone. KLUTZ_PROOF_ITEM keeps it held.
//
// Drayano-style hacks change data, not formulas. `overrides` on a Pokemon or move
// carries that data for one request. "Fairy" additionally needs the top-level
// allowFairyOverride flag, which adds the Gen 6 Fairy matchups to this
// generation's chart and leaves every other matchup alone (Steel still resists
// Ghost and Dark).

import { calculate, Generations, Pokemon, Move, Field } from '@smogon/calc';

// The exports object the mechanics read at every call. An ES import would be a read-only copy.
const mechanics = require('@smogon/calc/dist/mechanics/util');

const STATS = ['hp', 'atk', 'def', 'spa', 'spd', 'spe'];
const BOOST_STATS = ['atk', 'def', 'spa', 'spd', 'spe'];
const STATUSES = ['', 'brn', 'par', 'psn', 'tox', 'slp', 'frz'];
const WEATHERS = ['Sun', 'Rain', 'Sand', 'Hail'];
const GAME_TYPES = ['Singles', 'Doubles'];
const TARGETS = ['normal', 'allAdjacent', 'allAdjacentFoes'];
const INPUT_KEYS = ['gen', 'attacker', 'defender', 'move', 'field', 'allowFairyOverride'];
const POKEMON_KEYS = [
  'species', 'level', 'nature', 'ability', 'abilityOn', 'item', 'hasInertHeldItem', 'gender', 'friendship',
  'ivs', 'evs', 'boosts', 'status', 'curHP', 'liveStats', 'overrides',
];
const FIELD_FLAGS = ['isGravity', 'isTrickRoom'];
const SIDE_FLAGS = [
  'isReflect', 'isLightScreen', 'isSafeguard', 'isProtected', 'isForesight', 'isTailwind',
  'isHelpingHand', 'isFriendGuard', 'isSR',
];
// Effects that are accepted because they can be active, but never change damage.
const NO_DAMAGE_EFFECT = ['isSafeguard'];

const CAP_SPECIES = new Set([
  'arghonaut', 'breezi', 'colossoil', 'cyclohm', 'dorsoil', 'duohm', 'embirch', 'fidgit', 'flarelm',
  'kitsunoh', 'krilowatt', 'monohm', 'nohface', 'privatyke', 'protowatt', 'pyroak', 'rebble',
  'revenankh', 'stratagem', 'syclant', 'syclar', 'tactite', 'voodoll', 'voodoom', 'argalis',
  'aurumoth', 'brattler', 'cawdet', 'cawmodore', 'cupra', 'malaconda', 'mollux', 'necturine',
  'necturna', 'scratchet', 'tomohawk',
]);
const NON_GAME_MOVES = new Set(['nomove', 'paleowave', 'polarflare', 'shadowstrike']);
const CAP_ABILITIES = new Set(['mountaineer', 'persistent', 'rebound']);

// Abilities whose effect the library gates behind abilityOn (Download through item 4 above).
const TOGGLED_ABILITIES = [
  'Flash Fire', 'Plus', 'Minus', 'Slow Start', 'Unburden', 'Intimidate', 'Download',
];
// No ordinary damage roll describes these.
const UNMODELLED_MOVES = new Set([
  'Bide', 'Counter', 'Mirror Coat', 'Metal Burst', 'Endeavor', 'Psywave', 'Super Fang', 'Beat Up',
  'Triple Kick', 'Fissure', 'Guillotine', 'Horn Drill', 'Sheer Cold',
]);
// The library replaces the listed power of these, so a basePower override would be ignored.
const COMPUTED_POWER_MOVES = new Set([
  'Seismic Toss', 'Night Shade', 'Dragon Rage', 'Sonic Boom', 'Final Gambit', 'Low Kick', 'Grass Knot',
  'Flail', 'Reversal', 'Gyro Ball', 'Electro Ball', 'Punishment', 'Crush Grip', 'Wring Out', 'Fling',
  'Natural Gift', 'Heavy Slam', 'Heat Crash', 'Stored Power', 'Eruption', 'Water Spout',
]);
// The library may replace the type of these, so a type override would be ignored.
const COMPUTED_TYPE_MOVES = new Set(['Weather Ball', 'Judgment', 'Techno Blast', 'Natural Gift']);

// Stands in for a held item the library does not list. Neither generation's mechanics nor the KO
// chance ever reads it, but "is anything held?" (Acrobatics) is answered correctly.
const INERT_ITEM = 'Quick Claw';
// An item the library leaves in place under Klutz. It only halves the holder's Speed, which Acrobatics ignores.
const KLUTZ_PROOF_ITEM = 'Macho Brace';

const PLATE_TYPES = {
  'Flame Plate': 'Fire', 'Splash Plate': 'Water', 'Zap Plate': 'Electric', 'Meadow Plate': 'Grass',
  'Icicle Plate': 'Ice', 'Fist Plate': 'Fighting', 'Toxic Plate': 'Poison', 'Earth Plate': 'Ground',
  'Sky Plate': 'Flying', 'Mind Plate': 'Psychic', 'Insect Plate': 'Bug', 'Stone Plate': 'Rock',
  'Spooky Plate': 'Ghost', 'Draco Plate': 'Dragon', 'Dread Plate': 'Dark', 'Iron Plate': 'Steel',
};

const HIDDEN_POWER_TYPES = [
  'Fighting', 'Flying', 'Poison', 'Ground', 'Rock', 'Bug', 'Ghost', 'Steel',
  'Fire', 'Water', 'Grass', 'Electric', 'Psychic', 'Ice', 'Dragon', 'Dark',
];

const hasOwn = (obj, key) => Object.prototype.hasOwnProperty.call(obj, key);
const given = (obj, key) => hasOwn(obj, key) && obj[key] !== null;
const toID = (text) => ('' + text).toLowerCase().replace(/[^a-z0-9]+/g, '');

function fail(message) {
  throw new Error(message);
}

function checkKeys(where, obj, allowed) {
  if (obj === null || typeof obj !== 'object' || Array.isArray(obj)) fail(where + ' must be an object');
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

function bool(where, value) {
  if (typeof value !== 'boolean') fail(where + ' must be a boolean, got ' + JSON.stringify(value));
  return value;
}

function oneOf(where, value, allowed) {
  if (!allowed.includes(value)) fail(where + ' must be one of ' + allowed.join(', ') + ', got ' + JSON.stringify(value));
  return value;
}

/** The genuine record behind `id`, never a property inherited from Object.prototype. */
function record(table, id) {
  const found = table.get(id);
  return found && found.id === id && typeof found.name === 'string' ? found : undefined;
}

function lookup(where, table, kind, gen, value, excluded) {
  if (typeof value !== 'string' || value.trim() === '') fail(where + ' must be a non-empty string');
  const id = toID(value);
  const found = excluded && excluded.has(id) ? undefined : record(table, id);
  if (!found) fail('Unknown Gen ' + gen + ' ' + kind + ': ' + JSON.stringify(value));
  return found;
}

/** Integers for `keys`, each defaulting to `fallback`; `requireAll` rejects a partial object. */
function statBlock(where, raw, keys, fallback, min, max, requireAll) {
  const out = {};
  for (const key of keys) out[key] = fallback;
  if (raw === undefined || raw === null) return out;
  checkKeys(where, raw, keys);
  for (const key of keys) {
    if (hasOwn(raw, key)) out[key] = intInRange(where + '.' + key, raw[key], min, max);
    else if (requireAll) fail(where + '.' + key + ' is required');
  }
  return out;
}

function parseType(where, value, ctx) {
  if (value === 'Fairy') {
    if (!ctx.allowFairy) fail(where + ': "Fairy" does not exist in Gen ' + ctx.gen + ' unless allowFairyOverride is true');
    return value;
  }
  const found = typeof value === 'string' && record(ctx.gens.types, toID(value));
  if (!found || found.name === '???' || found.name !== value) {
    fail(where + ' is not a Gen ' + ctx.gen + ' type: ' + JSON.stringify(value));
  }
  return found.name;
}

function parseTypes(where, raw, ctx) {
  if (!Array.isArray(raw) || raw.length < 1 || raw.length > 2) fail(where + ' must list one or two types');
  const types = raw.map((type, i) => parseType(where + '[' + i + ']', type, ctx));
  if (types.length === 2 && types[0] === types[1]) fail(where + ' must not repeat a type');
  return types;
}

/** The generation with the Gen 6 Fairy row and column added; every other matchup is untouched. */
function withFairy(gens) {
  const modern = Generations.get(6).types;
  const own = {};
  for (const type of gens.types) {
    const fairy = modern.get(toID(type.name));
    own[toID(type.name)] = Object.assign({}, type, {
      effectiveness: Object.assign({}, type.effectiveness, { Fairy: fairy ? fairy.effectiveness.Fairy : 1 }),
    });
  }
  own.fairy = modern.get('fairy');
  const types = { get: (id) => (hasOwn(own, id) ? own[id] : undefined), [Symbol.iterator]: () => Object.values(own)[Symbol.iterator]() };
  return Object.create(gens, { types: { value: types, enumerable: true } });
}

/** Makes every step of the Gen 5 chain that would wrap around fail instead; other values are untouched. */
function guardOverflow() {
  const within = (max) => (value) => {
    if (!(value <= max)) fail('These values exceed the damage range the Gen 5 calculation can represent');
    return value;
  };
  const u16 = within(0xFFFF);
  const u32 = within(0xFFFFFFFF);
  const { getBaseDamage, getFinalDamage, pokeRound } = mechanics;
  mechanics.OF16 = u16;
  mechanics.OF32 = u32;
  mechanics.getBaseDamage = (level, basePower, attack, defense) => {
    u32(Math.floor((2 * level) / 5 + 2) * basePower * attack);
    return getBaseDamage(level, basePower, attack, defense);
  };
  mechanics.getFinalDamage = (base, roll, effectiveness, isBurned, stab, final, protect) => {
    let damage = Math.floor(u32(base * (85 + roll)) / 100);
    damage = Math.floor(u32(pokeRound(u32(damage * stab) / 4096) * effectiveness));
    if (isBurned) damage = Math.floor(damage / 2);
    u16(pokeRound(u32(damage * final) / 4096));
    return getFinalDamage(base, roll, effectiveness, isBurned, stab, final, protect);
  };
}
guardOverflow();

const libraryClone = Pokemon.prototype.clone;

function installSpec(pokemon, spec) {
  pokemon.rawStats = Object.assign({}, spec.rawStats);
  pokemon.stats = Object.assign({}, spec.rawStats);
  if (spec.lockedSpeed !== undefined) {
    // The mechanics assign the final speed here; the lock keeps the reversed turn order.
    Object.defineProperty(pokemon.stats, 'spe', { enumerable: true, get: () => spec.lockedSpeed, set: () => {} });
  }
  pokemon.originalCurHP = spec.curHP;
  pokemon.types = spec.types.slice();
  pokemon.species.types = spec.types.slice();
  pokemon.ability = spec.ability;
  pokemon.clone = function () {
    return installSpec(libraryClone.call(this), spec);
  };
  return pokemon;
}

function buildPokemon(where, raw, ctx) {
  checkKeys(where, raw, POKEMON_KEYS);
  const gen = ctx.gen;
  const species = lookup(where + '.species', ctx.gens.species, 'species', gen, raw.species, CAP_SPECIES);

  const overrides = given(raw, 'overrides') ? raw.overrides : {};
  checkKeys(where + '.overrides', overrides, ['types', 'baseStats', 'ability']);

  const level = given(raw, 'level') ? intInRange(where + '.level', raw.level, 1, 100) : 50;
  const nature = given(raw, 'nature')
    ? lookup(where + '.nature', ctx.gens.natures, 'nature', gen, raw.nature).name : 'Serious';
  const ivs = statBlock(where + '.ivs', raw.ivs, STATS, 31, 0, 31);
  const evs = statBlock(where + '.evs', raw.evs, STATS, 0, 0, 255);
  const evTotal = STATS.reduce((sum, stat) => sum + evs[stat], 0);
  if (evTotal > 510) fail(where + '.evs total ' + evTotal + ' exceeds 510');
  const boosts = statBlock(where + '.boosts', raw.boosts, BOOST_STATS, 0, -6, 6);
  const status = given(raw, 'status') ? oneOf(where + '.status', raw.status, STATUSES) : '';
  const gender = given(raw, 'gender') ? oneOf(where + '.gender', raw.gender, ['M', 'F', 'N']) : undefined;
  const friendship = given(raw, 'friendship')
    ? intInRange(where + '.friendship', raw.friendship, 0, 255) : undefined;

  const item = given(raw, 'item') && raw.item !== ''
    ? lookup(where + '.item', ctx.gens.items, 'item', gen, raw.item).name : undefined;
  const hasInertHeldItem = given(raw, 'hasInertHeldItem')
    ? bool(where + '.hasInertHeldItem', raw.hasInertHeldItem) : false;
  if (hasInertHeldItem && item) fail(where + '.hasInertHeldItem contradicts ' + where + '.item');
  if (species.name === 'Giratina' && item === 'Griseous Orb') {
    fail(where + ': Giratina holding a Griseous Orb is in its Origin Forme; use species "Giratina-Origin"');
  }

  let ability = given(raw, 'ability')
    ? lookup(where + '.ability', ctx.gens.abilities, 'ability', gen, raw.ability, CAP_ABILITIES).name : '';
  if (given(overrides, 'ability')) {
    ability = lookup(where + '.overrides.ability', ctx.gens.abilities, 'ability', gen, overrides.ability, CAP_ABILITIES).name;
  }
  const abilityOn = given(raw, 'abilityOn') ? bool(where + '.abilityOn', raw.abilityOn) : false;
  if (abilityOn && !TOGGLED_ABILITIES.includes(ability)) {
    fail(where + '.abilityOn has no meaning for ability ' + JSON.stringify(ability));
  }

  const baseStats = given(overrides, 'baseStats')
    ? statBlock(where + '.overrides.baseStats', overrides.baseStats, STATS, 0, 1, 255, true) : species.baseStats;
  let types = species.types.slice();
  if (given(overrides, 'types')) types = parseTypes(where + '.overrides.types', overrides.types, ctx);
  else if (species.name === 'Arceus' && ability === 'Multitype' && PLATE_TYPES[item]) types = [PLATE_TYPES[item]];

  const pokemon = new Pokemon(ctx.gens, species.name, {
    level, nature, ivs, evs, boosts, status, abilityOn,
    item: hasInertHeldItem ? INERT_ITEM : item,
    ability: ability || undefined,
    gender: gender || 'N',
    overrides: { baseStats },
  });
  const live = given(raw, 'liveStats') ? raw.liveStats : {};
  checkKeys(where + '.liveStats', live, STATS);
  const rawStats = Object.assign({}, pokemon.rawStats);
  for (const stat of Object.keys(live)) {
    rawStats[stat] = intInRange(where + '.liveStats.' + stat, live[stat], 1, 999);
  }
  const curHP = given(raw, 'curHP') ? intInRange(where + '.curHP', raw.curHP, 1, rawStats.hp) : rawStats.hp;

  const spec = { rawStats, curHP, types, ability: ability === 'Download' && !abilityOn ? '' : ability };
  return {
    pokemon: installSpec(pokemon, spec),
    spec, ability, item, hasInertHeldItem, gender, friendship,
    ivs: STATS.every((stat) => given(raw, 'ivs') && hasOwn(raw.ivs, stat)) ? ivs : undefined,
    isLive: Object.keys(live).length > 0,
  };
}

/** Gen 3-5 Hidden Power: type from the low IV bits, power 30-70 from the second bits. */
function hiddenPower(ivs) {
  const order = [ivs.hp, ivs.atk, ivs.def, ivs.spe, ivs.spa, ivs.spd];
  const bits = (shift) => order.reduce((sum, iv, i) => sum + (((iv >> shift) & 1) << i), 0);
  return {
    type: HIDDEN_POWER_TYPES[Math.floor((bits(0) * 15) / 63)],
    basePower: Math.floor((bits(1) * 40) / 63) + 30,
  };
}

function resolveHits(data, raw, attacker) {
  const allowed = data && data.multihit;
  if (!allowed) {
    if (given(raw, 'hits') && raw.hits !== 1) fail('move.hits: ' + JSON.stringify(raw.name) + ' always hits once');
    return 1;
  }
  if (typeof allowed === 'number') {
    if (given(raw, 'hits') && raw.hits !== allowed) fail('move.hits must be ' + allowed + ' for ' + JSON.stringify(raw.name));
    return allowed;
  }
  const skillLink = attacker.ability === 'Skill Link';
  if (!given(raw, 'hits')) {
    if (skillLink) return allowed[1];
    fail('move.hits (' + allowed[0] + '..' + allowed[1] + ') is required for ' + JSON.stringify(raw.name));
  }
  return intInRange('move.hits', raw.hits, skillLink ? allowed[1] : allowed[0], allowed[1]);
}

function buildMove(raw, ctx, attacker, defender) {
  checkKeys('move', raw, ['name', 'isCrit', 'hits', 'isCustom', 'overrides']);
  if (typeof raw.name !== 'string' || raw.name.trim() === '') fail('move.name must be a non-empty string');
  const gen = ctx.gen;
  const isCrit = given(raw, 'isCrit') ? bool('move.isCrit', raw.isCrit) : false;
  const isCustom = given(raw, 'isCustom') ? bool('move.isCustom', raw.isCustom) : false;
  const requested = given(raw, 'overrides') ? raw.overrides : {};
  checkKeys('move.overrides', requested, isCustom
    ? ['type', 'basePower', 'category', 'target'] : ['type', 'basePower', 'category']);

  const id = toID(raw.name);
  const known = NON_GAME_MOVES.has(id) ? undefined : record(ctx.gens.moves, id);
  const overrides = {};
  if (given(requested, 'type')) overrides.type = parseType('move.overrides.type', requested.type, ctx);
  if (given(requested, 'basePower')) {
    overrides.basePower = intInRange('move.overrides.basePower', requested.basePower, 1, 255);
  }
  if (given(requested, 'category')) {
    overrides.category = oneOf('move.overrides.category', requested.category, ['Physical', 'Special']);
  }

  if (isCustom) {
    // A move the hack added. The library has no record of it, so nothing may be left to a default.
    if (id === '' || ctx.gens.moves.get(id) || NON_GAME_MOVES.has(id)) fail('move.isCustom: ' + JSON.stringify(raw.name) + ' is not a new move name');
    for (const key of ['type', 'basePower', 'category', 'target']) {
      if (!given(requested, key)) fail('move.overrides.' + key + ' is required for a custom move');
    }
    overrides.target = oneOf('move.overrides.target', requested.target, TARGETS);
    overrides.id = id;
    overrides.flags = {};
    resolveHits(undefined, raw, attacker);
    return new Move(ctx.gens, raw.name.trim(), { isCrit, overrides });
  }

  if (!known) fail('Unknown Gen ' + gen + ' move: ' + JSON.stringify(raw.name));
  const name = known.name;
  if (known.category === 'Status') fail(JSON.stringify(name) + ' is a status move and deals no direct damage');
  if (UNMODELLED_MOVES.has(name)) fail(JSON.stringify(name) + ' damage is not modelled');
  if (hasOwn(overrides, 'basePower') && COMPUTED_POWER_MOVES.has(name)) {
    fail('move.overrides.basePower: the power of ' + JSON.stringify(name) + ' is computed from battle state');
  }
  if (hasOwn(overrides, 'type') && COMPUTED_TYPE_MOVES.has(name)) {
    fail('move.overrides.type: the type of ' + JSON.stringify(name) + ' is computed from battle state');
  }

  if (name.startsWith('Hidden Power')) {
    if (!hasOwn(overrides, 'type') || !hasOwn(overrides, 'basePower')) {
      if (!attacker.ivs) fail('attacker.ivs must list all six IVs for Hidden Power');
      const fromIvs = hiddenPower(attacker.ivs);
      if (name !== 'Hidden Power' && !hasOwn(overrides, 'type') && known.type !== fromIvs.type) {
        fail('move.name ' + JSON.stringify(name) + ' contradicts the attacker IVs, which give Hidden Power ' + fromIvs.type);
      }
      if (!hasOwn(overrides, 'type')) overrides.type = fromIvs.type;
      if (!hasOwn(overrides, 'basePower')) overrides.basePower = fromIvs.basePower;
    }
  } else if ((name === 'Return' || name === 'Frustration') && !hasOwn(overrides, 'basePower')) {
    if (attacker.friendship === undefined) fail('attacker.friendship is required for ' + name);
    const points = name === 'Return' ? attacker.friendship : 255 - attacker.friendship;
    overrides.basePower = Math.max(1, Math.floor((points * 10) / 25));
  } else if (name === 'Smelling Salts' && gen === 4 && defender.pokemon.hasStatus('par')) {
    // gen4.js has no case for it; the Gen 5 path doubles it itself.
    overrides.basePower = (overrides.basePower || known.basePower) * 2;
  } else if (name === 'Natural Gift' && !(attacker.item && attacker.item.endsWith('Berry'))) {
    fail('Natural Gift needs a held Berry');
  } else if (name === 'Fling' && !attacker.item) {
    fail('Fling needs a held item whose power is known');
  } else if (known.basePower === 0 && !COMPUTED_POWER_MOVES.has(name) && !hasOwn(overrides, 'basePower')) {
    fail('move.overrides.basePower is required for ' + JSON.stringify(name));
  }

  const options = { isCrit, hits: resolveHits(known, raw, attacker), ability: attacker.ability, item: attacker.item };
  if (Object.keys(overrides).length) options.overrides = overrides;
  const move = new Move(ctx.gens, name, options);
  if (hasOwn(overrides, 'type') && move.type !== overrides.type) {
    fail('move.overrides.type: ' + JSON.stringify(name) + ' is always typeless in Gen ' + gen);
  }
  return move;
}

function buildField(raw, ctx) {
  if (raw === undefined || raw === null) raw = {};
  checkKeys('field', raw, ['gameType', 'weather', 'attackerSide', 'defenderSide'].concat(FIELD_FLAGS));
  const options = { gameType: hasOwn(raw, 'gameType') ? oneOf('field.gameType', raw.gameType, GAME_TYPES) : 'Singles' };
  if (given(raw, 'weather') && raw.weather !== '') options.weather = oneOf('field.weather', raw.weather, WEATHERS);
  const flags = {};
  for (const key of FIELD_FLAGS) flags[key] = given(raw, key) ? bool('field.' + key, raw[key]) : false;
  options.isGravity = flags.isGravity;

  const unused = [];
  for (const name of ['attackerSide', 'defenderSide']) {
    const side = {};
    if (given(raw, name)) {
      const where = 'field.' + name;
      checkKeys(where, raw[name], SIDE_FLAGS.concat(['spikes']));
      for (const key of SIDE_FLAGS) {
        if (!given(raw[name], key) || !bool(where + '.' + key, raw[name][key])) continue;
        if (key === 'isHelpingHand' && (name !== 'attackerSide' || options.gameType !== 'Doubles')) {
          fail(where + '.isHelpingHand only applies to attackerSide in Doubles');
        }
        if (key === 'isFriendGuard' && (name !== 'defenderSide' || options.gameType !== 'Doubles' || ctx.gen < 5)) {
          fail(where + '.isFriendGuard only applies to defenderSide in Gen 5 Doubles');
        }
        if (NO_DAMAGE_EFFECT.includes(key)) unused.push(where + '.' + key);
        else side[key] = true;
      }
      if (given(raw[name], 'spikes')) side.spikes = intInRange(where + '.spikes', raw[name].spikes, 0, 3);
    }
    options[name] = side;
  }
  return { field: new Field(options), isTrickRoom: flags.isTrickRoom, unused };
}

const sum = (values) => values.reduce((total, value) => total + value, 0);

/**
 * One 16-roll vector per hit. The combined vector adds the hits at equal roll index: its ends are
 * the true minimum and maximum, but every hit rolls on its own, so it is not the list of possible
 * totals. The answer says so in synchronizedRolls.
 */
function normaliseDamage(damage) {
  const isRolls = (d) => Array.isArray(d) && d.length === 16 && d.every((v) => Number.isInteger(v) && v >= 0);
  if (Number.isInteger(damage) && damage >= 0) damage = new Array(16).fill(damage);
  const hits = isRolls(damage) ? [damage] : damage;
  if (!Array.isArray(hits) || !hits.length || !hits.every(isRolls)) fail('Unexpected damage result');
  if (hits.some((rolls) => rolls.some((roll, i) => i > 0 && roll < rolls[i - 1]))) fail('Damage rolls are not ascending');
  return { hits, rolls: hits[0].map((_, i) => sum(hits.map((rolls) => rolls[i]))) };
}

function calculateRequest(input) {
  checkKeys('input', input, INPUT_KEYS);
  const gen = oneOf('gen', input.gen, [4, 5]);
  const allowFairy = given(input, 'allowFairyOverride') ? bool('allowFairyOverride', input.allowFairyOverride) : false;
  const stock = Generations.get(gen);
  const ctx = { gen, gens: allowFairy ? withFairy(stock) : stock, allowFairy };

  const attacker = buildPokemon('attacker', input.attacker, ctx);
  const defender = buildPokemon('defender', input.defender, ctx);
  if (attacker.ability === 'Rivalry' && (!attacker.gender || !defender.gender)) {
    fail('Rivalry needs attacker.gender and defender.gender');
  }
  const move = buildMove(input.move, ctx, attacker, defender);
  if (move.name === 'Acrobatics' && attacker.ability === 'Klutz' && attacker.pokemon.item) {
    // Klutz stops the item's effect, not its possession. A Flying Gem is not used up either.
    attacker.pokemon.item = KLUTZ_PROOF_ITEM;
  }
  const { field, isTrickRoom, unused } = buildField(input.field, ctx);

  const run = () => calculate(ctx.gens, attacker.pokemon, defender.pokemon, move, field);
  let result = run();
  if (isTrickRoom && (move.name === 'Payback' || attacker.ability === 'Analytic')) {
    if (move.name === 'Gyro Ball' || move.name === 'Electro Ball') {
      fail('Analytic with ' + move.name + ' under Trick Room is not modelled');
    }
    // Only the order comparison reads these speeds for this move, so exchanging them reverses it.
    const attackerSpeed = result.attacker.stats.spe;
    attacker.spec.lockedSpeed = result.defender.stats.spe;
    defender.spec.lockedSpeed = attackerSpeed;
    result = run();
  } else if (isTrickRoom) {
    unused.push('field.isTrickRoom');
  }

  const sleeper = move.name !== 'Dream Eater' || defender.pokemon.hasStatus('slp');
  const { hits, rolls } = normaliseDamage(sleeper ? result.damage : 0);
  const minDamage = rolls[0];
  const maxDamage = rolls[15];
  const maxHP = defender.spec.rawStats.hp;
  let koChanceText = '';
  if (maxDamage > 0) {
    try {
      koChanceText = result.kochance().text || '';
    } catch (e) {
      koChanceText = '';
    }
  }
  const percent = (value) => Math.floor((value * 1000) / maxHP) / 10;
  const attackerName = attacker.pokemon.name;
  const defenderName = defender.pokemon.name;
  return {
    success: true,
    gen,
    ruleset: gen === 4 ? 'gen4_dppt_hgss' : 'gen5_bw_b2w2',
    gameType: field.gameType,
    damage: rolls,
    range: [minDamage, maxDamage],
    minDamage,
    maxDamage,
    hits: hits.length,
    hitDamage: hits,
    synchronizedRolls: hits.length > 1,
    attackerName,
    defenderName,
    moveName: move.name,
    moveType: result.move.type,
    moveCategory: result.move.category,
    movePower: result.rawDesc.moveBP || result.move.bp,
    // What was asked for, and what the calculation applied: Frost Breath and Storm Throw always crit,
    // and Battle Armor, an immunity or fixed damage leaves no critical hit.
    requestedIsCrit: input.move.isCrit === true,
    isCrit: maxDamage > 0 && result.rawDesc.isCritical === true,
    defenderMaxHP: maxHP,
    attackerRawStats: attacker.spec.rawStats,
    defenderRawStats: defender.spec.rawStats,
    attackerTypes: attacker.spec.types,
    defenderTypes: defender.spec.types,
    attackerAbility: attacker.ability || null,
    defenderAbility: defender.ability || null,
    attackerItem: attacker.item || null,
    defenderItem: defender.item || null,
    attackerHasInertHeldItem: attacker.hasInertHeldItem,
    defenderHasInertHeldItem: defender.hasInertHeldItem,
    usedLiveStats: attacker.isLive || defender.isLive,
    fairyOverride: allowFairy,
    ignoredFieldEffects: unused,
    koChanceText,
    desc: attackerName + ' ' + move.name + ' vs. ' + defenderName + ': ' + minDamage + '-' + maxDamage
      + ' (' + percent(minDamage) + ' - ' + percent(maxDamage) + '%)' + (koChanceText ? ' -- ' + koChanceText : ''),
  };
}

function calculateDamage(inputJsonStr) {
  try {
    if (typeof inputJsonStr !== 'string') fail('Input must be a JSON string');
    return JSON.stringify(calculateRequest(JSON.parse(inputJsonStr)));
  } catch (e) {
    return JSON.stringify({ success: false, error: e && e.message ? e.message : String(e) });
  }
}

globalThis.DualDexCalc = { calculateDamage };
