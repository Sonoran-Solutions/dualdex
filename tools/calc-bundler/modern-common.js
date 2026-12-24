// Shared fail-closed request parsing and result shaping for the two bundles
// built on @smogon/calc 0.11.0's Gen 6-9 mechanics: champions_entry.js and
// gen69_entry.js. Anything a request does not spell correctly is an error;
// anything the engine would silently assume is reported in `assumptions`.

import { calculate, Pokemon, Move, Field } from '@smogon/calc';
import { getFinalSpeed, checkAirLock, checkItem, checkEmbody, checkTeraformZero, getQPBoostedStat, isGrounded, isQPActive } from '@smogon/calc/dist/mechanics/util';
import { getBerryResistType } from '@smogon/calc/dist/items';
import { Pokemon as EnginePokemon } from '@smogon/calc/dist/pokemon';

export const STATS6 = ['hp', 'atk', 'def', 'spa', 'spd', 'spe'];
const BOOST_KEYS = ['atk', 'def', 'spa', 'spd', 'spe'];
const STATUSES = ['', 'brn', 'par', 'psn', 'tox', 'slp', 'frz'];
const ROLLS = 16;

// The games floor both HP values when a Pokemon Dynamaxes. 0.11.0 floors maxHP but
// rounds curHP up, so a full-HP Pokemon with an odd product exceeded its own maximum
// and lost Multiscale. Corrected on the base class, which is what the engine clones into;
// the public Pokemon only inherits from it.
EnginePokemon.prototype.curHP = function curHP(original) {
  if (original || !this.isDynamaxed || this.species.baseStats.hp === 1) return this.originalCurHP;
  return Math.floor((this.originalCurHP * (150 + 5 * this.dynamaxLevel)) / 100);
};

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

// The engine applies these only when `abilityOn` is true.
const OFF_UNLESS_STATED = ['Flash Fire', 'Intimidate', 'Minus', 'Plus', 'Slow Start', 'Stakeout', 'Teraform Zero', 'Unburden'];

const NOICE_FACE = 'Eiscue-Noice';

/** The same Pokemon after its Ice Face broke: only the form, and so the stats and Speed, changes. */
function toNoiceFace(pokemon) {
  const copy = pokemon.clone();
  copy.name = NOICE_FACE;
  copy.species = copy.gen.species.get(toID(NOICE_FACE));
  // A clone derives its stats from the species again and keeps everything else.
  return copy.clone();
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
  if (/-Gmax$/.test(base.name) && gens.num !== 8) fail(where + '.species ' + base.name + ': Gigantamax exists only in Gen 8');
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

  // An Ice Face declared broken is Eiscue's Noice Face, which has other stats. (Mimikyu's forms differ in name only.)
  if (name === 'Eiscue' && ability === 'Ice Face' && raw.abilityOn === false) name = NOICE_FACE;

  if (raw.abilityOn === undefined && OFF_UNLESS_STATED.includes(ability)) {
    assumptions.push(where + '.abilityOn not given; ' + ability + ' is treated as not active');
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
  // Disguise / Ice Face only: an explicit `abilityOn: false` means already broken.
  pokemon.isFormBroken = raw.abilityOn === false;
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
function parseHits(raw, data) {
  if (raw.hits === undefined) return undefined;
  const range = Array.isArray(data.multihit) ? data.multihit : [data.multihit || 1, data.multihit || 1];
  const min = data.multiaccuracy ? 1 : range[0];
  return intInRange('move.hits', raw.hits, min, range[1]);
}

export const MOVE_KEYS = ['name', 'isCrit', 'hits', 'hitsSingleTarget', 'isPowerDoubled'];

// Power doubles on an event of the same turn that neither Speed nor Trick Room decides.
const DOUBLED_BY_EVENT = {
  Assurance: 'the target already lost HP this turn',
  Avalanche: 'the target already damaged the user this turn',
  Revenge: 'the target already damaged the user this turn',
};

/** Shared Move options. `isTransformed`: the move is used as a Z-Move or Max Move. */
export function parseMoveOptions(raw, data, attacker, gameType, isTransformed, dataOverrides, assumptions) {
  const overrides = Object.assign({}, dataOverrides);
  const hitsSingleTarget = optionalBool('move', raw, 'hitsSingleTarget');
  let hits;
  let strikesOnTarget;
  if (data.name === 'Dragon Darts' && !isTransformed) {
    // Two darts: one for each opponent in Doubles, both for a lone or redirecting target.
    const split = gameType !== 'Singles' && !hitsSingleTarget;
    // It stays a two-strike move for the engine either way (no Tera power floor, no Parental Bond).
    strikesOnTarget = optionalInt('move', raw, 'hits', 1, 2, split ? 1 : 2);
    if (split && raw.hits === undefined) assumptions.push('Dragon Darts strikes each of the two opponents once; set move.hitsSingleTarget when it strikes this target twice');
  } else {
    hits = parseHits(raw, data);
  }
  // A spread move with one remaining target is not reduced to 0.75x.
  if (hitsSingleTarget) {
    if (['Expanding Force', 'Tera Starstorm'].includes(data.name)) fail('move.hitsSingleTarget is not supported for ' + data.name);
    overrides.target = 'normal';
  }
  const isPowerDoubled = optionalBool('move', raw, 'isPowerDoubled');
  const event = !isTransformed && hasOwn(DOUBLED_BY_EVENT, data.name) ? DOUBLED_BY_EVENT[data.name] : undefined;
  if (isPowerDoubled) {
    if (!event) fail('move.isPowerDoubled is only for ' + Object.keys(DOUBLED_BY_EVENT).join(', '));
    if (attacker.hasAbility('Parental Bond')) fail('move.isPowerDoubled with Parental Bond is not modelled');
    overrides.basePower = 2 * (overrides.basePower || data.basePower);
  } else if (event && raw.isPowerDoubled === undefined) {
    assumptions.push(data.name + ' at normal power; set move.isPowerDoubled if ' + event);
  }
  const options = { isCrit: optionalBool('move', raw, 'isCrit'), hits, strikesOnTarget };
  if (Object.keys(overrides).length) options.overrides = overrides;
  return options;
}

const DOUBLES_ONLY_SIDE = ['isHelpingHand', 'isFriendGuard', 'isBattery', 'isPowerSpot', 'isSteelySpirit'];
const SIDE_FLAGS = ['isReflect', 'isLightScreen', 'isProtected', 'isTailwind', 'isForesight', 'isFlowerGift', 'isSR', 'isHelpingHand', 'isFriendGuard'];
const FIELD_FLAGS = ['isMagicRoom', 'isWonderRoom', 'isGravity', 'isAuraBreak', 'isFairyAura', 'isDarkAura'];
export const RUIN_FLAGS = ['isBeadsOfRuin', 'isSwordOfRuin', 'isTabletsOfRuin', 'isVesselOfRuin'];

/** rules: { gameType (default), weathers, terrains, fieldFlags, sideFlags, trickRoomWraps } */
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
  return { field: new Field(options), isTrickRoom: optionalBool('field', input, 'isTrickRoom'), trickRoomWraps: rules.trickRoomWraps };
}

// ---------------------------------------------------------------------------
// Speed
// ---------------------------------------------------------------------------

// Damaging moves that always lower the target's Speed, in stages.
const SPEED_DROPS = {
  'Icy Wind': 1, Electroweb: 1, Bulldoze: 1, 'Rock Tomb': 1, 'Mud Shot': 1, 'Low Sweep': 1, Glaciate: 1, 'Drum Beating': 1, Pounce: 1,
};

const ignoresAbility = (attacker, defender) => attacker.hasAbility('Mold Breaker', 'Teravolt', 'Turboblaze') && !defender.hasItem('Ability Shield');

/**
 * Speed stages one strike brings to the target's own drop-blocking Ability, in the games' order:
 * suppressed secondary effects, then Contrary / Simple, then Clear Amulet, which stops drops only.
 */
function incomingSpeedStages(move, attacker, defender) {
  const ignored = ignoresAbility(attacker, defender);
  let stages;
  if (move.named('Max Strike')) {
    stages = -1; // Not a secondary effect: Sheer Force, Shield Dust and Covert Cloak do not stop it.
  } else {
    if (move.isZ || move.isMax || !hasOwn(SPEED_DROPS, move.originalName)) return 0;
    if (attacker.hasAbility('Sheer Force') || defender.hasItem('Covert Cloak') || (defender.hasAbility('Shield Dust') && !ignored)) return 0;
    stages = -SPEED_DROPS[move.originalName];
  }
  if (defender.hasAbility('Contrary') && !ignored) stages = -stages;
  if (defender.hasAbility('Simple') && !ignored) stages *= 2;
  return stages < 0 && defender.hasItem('Clear Amulet') ? 0 : stages;
}

/** The part of a Speed stage change that fits in -6..+6. Nothing reacts to a change that does not happen. */
const cappedSpeedStages = (pokemon, stages) => Math.max(-6, Math.min(6, pokemon.boosts.spe + stages)) - pokemon.boosts.spe;

/** Mirror Armor has nothing to reflect when its holder's Speed cannot fall any further. */
const reflectsSpeedDrop = (move, attacker, defender) => defender.hasAbility('Mirror Armor') && !ignoresAbility(attacker, defender)
  && cappedSpeedStages(defender, incomingSpeedStages(move, attacker, defender)) < 0;

/** Speed stages one strike changes on the target. */
function targetSpeedStages(move, attacker, defender) {
  const stages = incomingSpeedStages(move, attacker, defender);
  if (stages >= 0) return stages;
  if (defender.hasAbility('Full Metal Body') || reflectsSpeedDrop(move, attacker, defender)) return 0;
  const blocks = defender.hasAbility('Clear Body', 'White Smoke') || (defender.hasAbility('Flower Veil') && defender.hasType('Grass'));
  return blocks && !ignoresAbility(attacker, defender) ? 0 : stages;
}

/** Max Airstream raises the user's Speed. */
function speedRaiseStages(move, attacker) {
  if (!move.named('Max Airstream')) return 0;
  if (attacker.hasAbility('Contrary')) return -1;
  return attacker.hasAbility('Simple') ? 2 : 1;
}

// Side effects on Speed that are not modelled, and forced switches. Only physical moves are listed: special ones neither
// break an Ice Face nor, apart from SPEED_DROPS, get a post-move Speed.
const CHANGES_USER_SPEED = [
  'Aqua Step', 'Aura Wheel', 'Flame Charge', 'Flip Turn', 'Hammer Arm', 'Ice Hammer', 'Order Up', 'Rapid Spin', 'Scale Shot', 'Spin Out', 'Trailblaze',
  'U-turn', 'V-create',
];
// Weather and terrain matter to the user's ability only: the target here is an Eiscue with Ice Face.
const CHANGES_FIELD = [
  'G-Max Wind Rage', 'Ice Spinner', 'Max Flare', 'Max Geyser', 'Max Lightning', 'Max Mindstorm', 'Max Overgrowth', 'Max Rockfall', 'Max Starfall',
  'Steel Roller',
];
// Speed stages; Max Hailstorm can restore the Ice Face it has just broken.
const CHANGES_TARGET_SPEED = ['Circle Throw', 'Constrict', 'Dragon Tail', 'G-Max Foam Burst', 'Max Hailstorm', 'Secret Power', 'Spectral Thief'];
const MAY_PARALYZE = [
  'Body Slam', 'Bolt Strike', 'Bounce', 'Combat Torque', 'Dire Claw', 'Force Palm', 'Freeze Shock', 'G-Max Befuddle', 'G-Max Stun Shock',
  'G-Max Volt Crash', 'Lick', 'Nuzzle', 'Spark', 'Thunder Fang', 'Thunder Punch', 'Volt Tackle',
];
const TAKES_TARGET_ITEM = ['Bug Bite', 'Covet', 'Knock Off', 'Pluck', 'Thief'];

const changesUserSpeed = (move) => move.named(...CHANGES_USER_SPEED, ...CHANGES_FIELD);

function changesTargetSpeed(move, attacker, defender) {
  return move.named(...CHANGES_TARGET_SPEED, 'Fling', 'G-Max Replenish') || (move.named(...MAY_PARALYZE) && !defender.status)
    || (move.named('Smelling Salts') && defender.hasStatus('par')) || (move.named(...TAKES_TARGET_ITEM) && !!defender.item);
}

/** The Mirror Herb or Opportunist that copies the other side's stat boosts, or undefined. */
function boostCopier(pokemon) {
  if (pokemon.hasItem('Mirror Herb')) return pokemon.item;
  return pokemon.hasAbility('Opportunist') ? pokemon.ability : undefined;
}

/**
 * What the Pokemon's own ability or item can do to its Speed, or to its place on the field, whichever side it is on.
 * `held` is its item even where Magic Room switches that off: losing it still activates Unburden. Which hits use
 * up or remove an item is not modelled, so any item counts.
 */
function ownReaction(pokemon, held, stages) {
  if (pokemon.hasAbility('Unburden') && !pokemon.abilityOn && held) return pokemon.ability;
  if (pokemon.hasAbility('Emergency Exit', 'Wimp Out')) return pokemon.ability;
  if (pokemon.hasItem('Salac Berry', 'Starf Berry', 'Eject Pack')) return pokemon.item;
  return pokemon.hasItem('White Herb') && (stages < 0 || pokemon.boosts.spe < 0) ? pokemon.item : undefined;
}

/** The ability or item that makes the user's Speed after this hit unpredictable, or undefined. */
function userReaction(move, attacker, defender, held, drop, raise) {
  const own = ownReaction(attacker, held, raise) || (drop > 0 ? boostCopier(attacker) : undefined);
  if (own) return own;
  if (defender.hasItem('Red Card')) return defender.item;
  const reacts = defender.hasAbility('Cotton Down', 'Gulp Missile', 'Sand Spit', 'Seed Sower')
    || reflectsSpeedDrop(move, attacker, defender)
    || (move.flags.contact && (defender.hasAbility('Effect Spore', 'Gooey', 'Lingering Aroma', 'Mummy', 'Pickpocket', 'Static', 'Tangling Hair', 'Wandering Spirit')
      || (defender.hasAbility('Flame Body', 'Poison Point') && attacker.hasAbility('Quick Feet') && !attacker.status)));
  return reacts ? defender.ability : undefined;
}

/** The same for the target. `hit` is the engine's move, with its final type and category. */
function targetReaction(move, hit, attacker, defender, held, drop) {
  const own = ownReaction(defender, held, drop);
  if (own) return own;
  if (defender.hasItem('Eject Button')) return defender.item;
  if (attacker.hasAbility('Magician') && !attacker.item && defender.item) return attacker.ability;
  const reacts = defender.hasAbility('Anger Shell') || (defender.hasAbility('Weak Armor') && hit.category === 'Physical')
    || (defender.hasAbility('Rattled') && hit.hasType('Bug', 'Dark', 'Ghost')) || (defender.hasAbility('Steam Engine') && hit.hasType('Fire', 'Water'))
    || (defender.hasAbility('Steadfast') && (attacker.hasItem("King's Rock", 'Razor Fang') || attacker.hasAbility('Stench')))
    || (defender.hasAbility('Quick Feet') && !defender.status && attacker.hasAbility('Poison Touch', 'Toxic Chain'))
    || (defender.hasAbility('Pickpocket', 'Wandering Spirit') && !!move.flags.contact);
  return reacts ? defender.ability : undefined;
}

/**
 * Main-series Trick Room action value: 10000 - speed, truncated to 13 bits, so 1809+
 * Speed wraps around to "fastest". Pokemon Champions removed the wrap-around.
 */
const trickRoomValue = (speed, wraps) => (wraps ? (10000 - speed) & 0x1fff : 10000 - speed);

function firstBySpeed(attacker, defender, battle) {
  const value = (speed) => (battle.isTrickRoom ? trickRoomValue(speed, battle.trickRoomWraps) : speed);
  const a = value(attacker);
  const d = value(defender);
  return a === d ? 'tie' : a > d ? 'attacker' : 'defender';
}

function battleSpeed(gens, pokemon, field, side) {
  const p = pokemon.clone();
  // Dynamax switches the Choice Scarf off; the item itself stays held.
  if (p.isDynamaxed && p.hasItem('Choice Scarf')) p.item = undefined;
  return getFinalSpeed(gens, p, field, side);
}

const movesLastInBracket = (pokemon, move) => pokemon.hasAbility('Stall') || pokemon.hasItem('Lagging Tail', 'Full Incense')
  || (!!move && pokemon.hasAbility('Mycelium Might') && move.category === 'Status');

// Everything below zero, which 0.11.0 leaves out of its move data. Same in Gen 6-9 but for Teleport.
const NEGATIVE_PRIORITY = {
  'Trick Room': -7, 'Circle Throw': -6, 'Dragon Tail': -6, Roar: -6, Whirlwind: -6, Counter: -5, 'Mirror Coat': -5, Avalanche: -4, Revenge: -4,
  'Beak Blast': -3, 'Focus Punch': -3, 'Shell Trap': -3, 'Vital Throw': -1,
};
const HEALING_STATUS_MOVES = [
  'Floral Healing', 'Heal Order', 'Heal Pulse', 'Healing Wish', 'Jungle Healing', 'Life Dew', 'Lunar Blessing', 'Lunar Dance', 'Milk Drink', 'Moonlight',
  'Morning Sun', 'Purify', 'Recover', 'Rest', 'Revival Blessing', 'Roost', 'Shore Up', 'Slack Off', 'Soft-Boiled', 'Strength Sap', 'Swallow', 'Synthesis', 'Wish',
];

/** The priority bracket the move is really used in. `attacker` has its effective ability and item. */
function effectivePriority(gens, attacker, move, field) {
  let priority = hasOwn(NEGATIVE_PRIORITY, move.name) ? NEGATIVE_PRIORITY[move.name] : move.priority;
  if (move.named('Teleport') && gens.num >= 8) priority = -6;
  if (move.named('Grassy Glide') && field.hasTerrain('Grassy') && isGrounded(attacker, field)) priority += 1;
  if (attacker.hasAbility('Prankster') && move.category === 'Status') priority += 1;
  if (attacker.hasAbility('Triage') && (move.drain || HEALING_STATUS_MOVES.includes(move.name))) priority += 3;
  if (attacker.hasAbility('Gale Wings') && (gens.num === 6 || attacker.curHP() === attacker.maxHP())) {
    if (move.named('Tera Blast') && attacker.teraType === 'Flying') fail('The priority of a Flying Tera Blast with Gale Wings is not modelled');
    if (move.hasType('Flying')) priority += 1;
  }
  return priority;
}

/** Speeds and turn order, from the Pokemon with their effective abilities. */
function resolveOrder(gens, attacker, defender, move, battle, assumptions) {
  const field = battle.field.clone();
  const a = attacker.clone();
  const d = defender.clone();
  for (const p of [a, d]) {
    checkAirLock(p, field);
    checkTeraformZero(p, field);
    checkItem(p, field.isMagicRoom);
    checkEmbody(p, gens);
  }
  const speeds = [battleSpeed(gens, a, field, field.attackerSide), battleSpeed(gens, d, field, field.defenderSide)];
  let first = firstBySpeed(speeds[0], speeds[1], battle);
  const late = [movesLastInBracket(a, move), movesLastInBracket(d)];
  if (late[0] && late[1]) {
    first = 'unknown';
    assumptions.push('Both Pokemon always move last in their priority bracket; their order is not modelled');
  } else if (late[0] || late[1]) {
    first = late[0] ? 'defender' : 'attacker';
  }
  for (const [where, p] of [['attacker', a], ['defender', d]]) {
    if (p.hasItem('Quick Claw', 'Custap Berry') || p.hasAbility('Quick Draw')) {
      assumptions.push(where + ': ' + (p.hasAbility('Quick Draw') ? p.ability : p.item) + ' is treated as not activated');
    }
  }
  const report = {
    attacker: speeds[0],
    defender: speeds[1],
    isTrickRoom: battle.isTrickRoom,
    // Within one priority bracket; the move's own bracket is `movePriority`.
    first,
    movePriority: effectivePriority(gens, a, move, field),
  };
  /**
   * Speeds after a hit that changes a Speed stage or breaks an Ice Face; left out where they are not predictable.
   * An ability or item that can change a Speed is disclosed for every hit. `hit` is the engine's move,
   * `strikeCount` how often it strikes this target, `blockedBy` the intact Disguise / Ice Face that took the first strike.
   */
  const afterHit = (hit, connects, strikeCount, blockedBy) => {
    const breaksIceFace = blockedBy === 'Ice Face';
    const disclose = (causes) => assumptions.push('The turn order after the move is not predicted: ' + causes.join(' and ') + ' can change a Speed or force a switch');
    if (!connects) {
      const isAbsorbed = d.hasAbility('Motor Drive') && hit.hasType('Electric') && hit.category !== 'Status' && !field.defenderSide.isProtected;
      if (isAbsorbed) disclose([d.ability]);
      return;
    }
    // Parental Bond repeats the effect. A target that faints to the first strike has no Speed left to report.
    const targetStages = strikeCount * targetSpeedStages(move, a, d);
    const userStages = speedRaiseStages(move, a);
    // A Speed already at its limit is still reported, but reactions only see the stages that really change.
    const isReported = targetStages !== 0 || userStages !== 0 || breaksIceFace;
    const drop = cappedSpeedStages(d, targetStages);
    const raise = cappedSpeedStages(a, userStages);
    const unknownUser = (isReported && changesUserSpeed(move) ? move.name : undefined) || userReaction(move, a, d, attacker.item, drop, raise);
    // Whether the strike that breaks the form also changes the Speed stage is not modelled when another follows.
    const unknownStrike = drop !== 0 && strikeCount > 1 && blockedBy ? 'a second strike after an intact ' + blockedBy : undefined;
    const unknownTarget = unknownStrike || (isReported && changesTargetSpeed(move, a, d) ? move.name : undefined) || targetReaction(move, hit, a, d, defender.item, drop)
      || (raise > 0 || unknownUser || changesUserSpeed(move) ? boostCopier(d) : undefined);
    const causes = [...new Set([unknownTarget, unknownUser])].filter(Boolean);
    if (causes.length) disclose(causes);
    if (!isReported) return;
    const shift = (pokemon, stages, side) => {
      // Protosynthesis / Quark Drive keep the stat they boosted first.
      if (isQPActive(pokemon, field)) pokemon.boostedStat = getQPBoostedStat(pokemon, gens);
      pokemon.boosts.spe += stages;
      return battleSpeed(gens, pokemon, field, side);
    };
    if (!unknownTarget) report.defenderAfterMove = shift(breaksIceFace ? toNoiceFace(d) : d, drop, field.defenderSide);
    // An unpredictable target can also change the user's Speed (Mirror Herb, a stolen item).
    if (causes.length) return;
    const attackerAfterMove = shift(a, raise, field.attackerSide);
    if (userStages !== 0) report.attackerAfterMove = attackerAfterMove;
    report.firstAfterMove = late[0] || late[1] ? first : firstBySpeed(attackerAfterMove, report.defenderAfterMove, battle);
  };
  return { report, afterHit };
}

/**
 * The Speeds to show the engine. It derives "who moves first" from Speed alone, so
 * for order-dependent power it gets a pair that encodes the resolved order.
 */
function engineSpeeds(attacker, defender, move, battle, report, assumptions) {
  const real = [report.attacker, report.defender];
  const isOrderMove = move.named('Bolt Beak', 'Fishious Rend', 'Payback');
  const isAnalytic = attacker.hasAbility('Analytic') && move.category !== 'Status';
  if (!isOrderMove && !isAnalytic) return real;
  const what = isOrderMove ? move.name : 'Analytic';
  let isFirst;
  if (battle.field.defenderSide.isSwitching === 'in') {
    // A target that just switched in counts as "yet to move" for the moves, but as done for Analytic.
    if (isOrderMove && isAnalytic) fail(move.name + ' with Analytic against a target switching in is not modelled');
    isFirst = isOrderMove;
  } else if (report.movePriority !== 0) {
    isFirst = report.movePriority > 0;
  } else if (report.first === 'attacker' || report.first === 'defender') {
    isFirst = report.first === 'attacker';
  } else {
    fail(what + ' depends on the turn order, which is ' + (report.first === 'tie' ? 'a Speed tie' : 'not known') + ' here');
  }
  assumptions.push(what + ': the target is assumed to use a priority 0 move' + (battle.field.gameType === 'Singles' ? '' : '; other Pokemon on the field are ignored'));
  if (move.named('Gyro Ball', 'Electro Ball')) {
    // Power needs the real Speeds, so they must already imply the right order.
    if ((real[0] > real[1]) !== isFirst) fail('Analytic with ' + move.name + ' in this turn order is not modelled');
    return real;
  }
  return isFirst ? [2, 1] : [1, 2];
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
 * calculate() works on clones, and a clone forgets anything that is not a constructor
 * option. `patch` is applied again to every clone.
 */
function pin(object, patch) {
  patch(object);
  const clone = object.clone;
  object.clone = function pinnedClone() {
    return pin(clone.call(this), patch);
  };
  return object;
}

const pinSpeed = (pokemon, speed) => pin(pokemon, (p) => {
  Object.defineProperty(p.stats, 'spe', { configurable: true, enumerable: true, get: () => speed, set: () => {} });
});

// Abilities immune to Neutralizing Gas in official Gen 8/9 cartridge rules, Pokemon Showdown,
// and @smogon/calc (including Disguise and Ice Face, which only Mold Breaker et al. bypass).
const NOT_SUPPRESSED_BY_GAS = [
  'As One (Glastrier)', 'As One (Spectrier)', 'Battle Bond', 'Comatose', 'Disguise', 'Gulp Missile', 'Ice Face', 'Multitype', 'Neutralizing Gas', 'Power Construct',
  'RKS System', 'Schooling', 'Shields Down', 'Stance Change', 'Tera Shift', 'Zen Mode', 'Zero to Hero',
];

/** True when `other`'s Neutralizing Gas switches off `pokemon`'s ability. */
export function isSuppressed(pokemon, other, field) {
  return other.hasAbility('Neutralizing Gas') && !!pokemon.ability && !NOT_SUPPRESSED_BY_GAS.includes(pokemon.ability)
    && !(pokemon.hasItem('Ability Shield') && !field.isMagicRoom);
}

/**
 * A copy whose ability is already gone when Neutralizing Gas suppresses it, so that entry and Speed
 * effects never happen. Moves are built from it too: the ability decides Max Move types and default hit counts.
 */
export function withEffectiveAbility(pokemon, other, field) {
  const copy = pokemon.clone();
  return isSuppressed(pokemon, other, field) ? pin(copy, (p) => { p.ability = ''; p.boostedStat = undefined; }) : copy;
}

const half = (hp) => Math.max(1, Math.floor(hp / 2));
// Damage that ignores power, stats and rolls, but not immunity. HP is the pre-Dynamax value, as in the games.
const FIXED_DAMAGE = {
  'Dragon Rage': () => 40,
  Endeavor: (attacker, hp) => Math.max(0, hp - attacker.curHP()),
  'Final Gambit': (attacker) => attacker.curHP(),
  "Nature's Madness": (attacker, hp) => half(hp),
  'Night Shade': (attacker) => attacker.level,
  Ruination: (attacker, hp) => half(hp),
  'Seismic Toss': (attacker) => attacker.level,
  'Sonic Boom': () => 20,
  'Super Fang': (attacker, hp) => half(hp),
};
const DEPENDS_ON_TARGET_HP = ['Endeavor', "Nature's Madness", 'Ruination', 'Super Fang'];
const NO_PARENTAL_BOND = ['Endeavor', 'Final Gambit'];

/** One strike per engine strike; Parental Bond's second one sees the HP the first one left. */
function fixedStrikes(name, attacker, defender, count) {
  const out = [];
  let hp = defender.curHP(true);
  for (let i = 0; i < (NO_PARENTAL_BOND.includes(name) ? 1 : count); i++) {
    const damage = FIXED_DAMAGE[name](attacker, hp);
    out.push(new Array(ROLLS).fill(damage));
    hp = Math.max(1, hp - damage);
  }
  return out;
}

// Protect and Max Guard do not stop these at all.
const IGNORES_PROTECTION = ['Doom Desire', 'Feint', 'Future Sight', 'G-Max One Blow', 'G-Max Rapid Flow'];
const EXPLOSIONS = ['Explosion', 'Mind Blown', 'Misty Explosion', 'Self-Destruct'];
const INTACT_FORMS = { Mimikyu: 'Disguise', 'Mimikyu-Totem': 'Disguise', Eiscue: 'Ice Face' };

/** The intact Disguise / Ice Face that takes the first strike of this hit, or undefined. */
function intactForm(spec, result, damageByHit) {
  const { defender, assumptions } = spec;
  const ability = hasOwn(INTACT_FORMS, defender.name) ? INTACT_FORMS[defender.name] : undefined;
  if (!ability || defender.ability !== ability || defender.isFormBroken) return undefined;
  if (ability === 'Ice Face' && result.move.category !== 'Physical') return undefined;
  // The engine blanks the ability on its own copy when the attacker, the move or Neutralizing Gas bypasses it.
  if (result.defender.ability !== ability) {
    assumptions.push('defender: ' + ability + ' is bypassed' + (spec.attacker.hasAbility('Neutralizing Gas') ? ' by Neutralizing Gas' : ''));
    return undefined;
  }
  const berry = defender.item;
  if (damageByHit.length > 1 && berry && (getBerryResistType(berry) === result.move.type || ['Kee Berry', 'Maranga Berry', 'Luminous Moss'].includes(berry))) {
    fail(berry + ' behind an intact ' + ability + ' is not modelled for a multi-strike move');
  }
  assumptions.push('defender: the intact ' + ability + ' takes the first strike; use the broken form or abilityOn false afterwards');
  if (ability === 'Ice Face' && damageByHit.length > 1) assumptions.push('defender: the remaining strikes hit ' + NOICE_FACE);
  return ability;
}

const sumOf = (damageByHit, pick) => damageByHit.reduce((sum, rolls) => sum + pick.apply(null, rolls), 0);

/**
 * Runs the engine. `spec` holds the Pokemon as requested; `spec.engine`, when
 * given, holds the substituted objects the engine must see instead (see
 * champions_entry.js) and `spec.relabel(rawDesc)` restores the real names.
 */
export function runCalculation(spec) {
  const { gens, attacker, defender, move, battle, assumptions } = spec;
  const engine = Object.assign({ attacker, defender, move, field: battle.field }, spec.engine);
  for (const [where, pokemon, other] of [['attacker', attacker, defender], ['defender', defender, attacker]]) {
    if (isSuppressed(pokemon, other, battle.field)) {
      assumptions.push(where + ': ' + pokemon.ability + ' is suppressed by Neutralizing Gas; give anything it did earlier as boosts');
    }
  }
  const effective = (pokemon, other) => withEffectiveAbility(pokemon, other, battle.field);
  // Rivalry only changes its user's own damage, and not while it is suppressed.
  if (effective(attacker, defender).hasAbility('Rivalry') && !spec.gendersGiven) {
    fail('Rivalry needs attacker.gender and defender.gender');
  }

  const order = resolveOrder(gens, effective(attacker, defender), effective(defender, attacker), move, battle, assumptions);
  const engineAttacker = effective(engine.attacker, engine.defender);
  const engineDefender = effective(engine.defender, engine.attacker);
  const speeds = engineSpeeds(engineAttacker, engineDefender, engine.move, battle, order.report, assumptions);
  // The Gen 6 code divides by Speed.
  pinSpeed(engineAttacker, Math.max(1, speeds[0]));
  pinSpeed(engineDefender, Math.max(1, speeds[1]));

  const field = engine.field.clone();
  const ignoresProtection = IGNORES_PROTECTION.includes(move.name);
  // The only protection a Dynamaxed Pokemon has is Max Guard, which also stops Max Moves.
  const isMaxGuarded = field.defenderSide.isProtected && defender.isDynamaxed && !ignoresProtection;
  if (ignoresProtection) field.defenderSide.isProtected = false;

  const run = (patch, target = engineDefender) => calculate(gens, engineAttacker, target,
    pin(engine.move.clone(), (m) => Object.assign(m, { priority: order.report.movePriority }, patch)), field);
  const isFixed = hasOwn(FIXED_DAMAGE, move.name);
  // A fixed-damage move runs as an ordinary one under a neutral name, only to learn whether and how often it connects.
  const result = run(isFixed ? { name: 'Fixed Damage', bp: 60 } : {});
  if (move.strikesOnTarget === 1 && Array.isArray(result.damage) && Array.isArray(result.damage[0])) {
    // The other dart is not aimed at this target.
    result.damage = result.damage[0];
    result.move.hits = 1;
    delete result.rawDesc.hits;
  }
  if (spec.verify) spec.verify(result);
  let damageByHit = strikes(result.damage);
  if (isMaxGuarded) {
    damageByHit = strikes(0);
    if (move.category !== 'Status') assumptions.push('defender: Max Guard blocks ' + move.name);
  } else if (EXPLOSIONS.includes(move.name) && [result.attacker, result.defender].some((p) => p.hasAbility('Damp'))) {
    damageByHit = strikes(0);
    assumptions.push('Damp prevents ' + move.name);
  }
  // Whether the move connects; an intact Disguise below still lets secondary effects through.
  const connects = sumOf(damageByHit, Math.max) > 0;
  if (!connects && !isMaxGuarded && move.category !== 'Status' && !move.bp && sumOf(strikes(run({ bp: 60 }).damage), Math.max) > 0) {
    fail('The damage of ' + move.name + ' is not modelled');
  }
  if (connects && isFixed) {
    damageByHit = fixedStrikes(move.name, attacker, defender, damageByHit.length);
    if (sumOf(damageByHit, Math.max) === 0) assumptions.push(move.name + ' fails: the user does not have less HP than the target');
  }
  const blockedBy = connects ? intactForm(spec, result, damageByHit) : undefined;
  const breaksIceFace = blockedBy === 'Ice Face';
  if (breaksIceFace && damageByHit.length > 1 && !isFixed) {
    // The turn order was settled before the form changed, so the pinned Speeds stay.
    const noice = run({}, toNoiceFace(engineDefender));
    if (BOOST_KEYS.some((stat) => noice.attacker.boosts[stat] !== result.attacker.boosts[stat])) {
      fail(attacker.ability + ' with a multi-strike move into an intact Ice Face is not modelled');
    }
    damageByHit = strikes(noice.damage);
  }
  if (blockedBy) damageByHit[0] = strikes(0)[0];
  if (isFixed) {
    const { attackerName, defenderName, HPEVs, defenderTera, isDefenderDynamaxed } = result.rawDesc;
    result.rawDesc = { attackerName, moveName: move.name, defenderName, HPEVs, defenderTera, isDefenderDynamaxed };
  }
  result.damage = damageByHit.length === 1 ? damageByHit[0] : damageByHit;

  const minDamage = sumOf(damageByHit, Math.min);
  const maxDamage = sumOf(damageByHit, Math.max);
  if (spec.relabel) spec.relabel(result.rawDesc);
  let desc = '';
  let koChance = '';
  if (maxDamage > 0) {
    desc = result.desc();
    koChance = result.kochance(false).text;
    // The engine assumes that every use repeats this damage; these do not.
    if (blockedBy || DEPENDS_ON_TARGET_HP.includes(move.name)) {
      desc = desc.split(' -- ')[0];
      koChance = '';
    }
  }
  order.afterHit(result.move, connects, damageByHit.length, blockedBy);
  const maxHP = defender.maxHP();
  return {
    damage: damageByHit.length === 1 ? damageByHit[0] : null,
    damageByHit,
    range: [minDamage, maxDamage],
    minDamage,
    maxDamage,
    percentOfMaxHP: [percent(minDamage, maxHP), percent(maxDamage, maxHP)],
    movePower: isFixed ? 0 : result.move.bp,
    moveName: isFixed ? move.name : result.move.name,
    moveType: result.move.type,
    moveCategory: result.move.category,
    isSpread: battle.field.gameType !== 'Singles' && ['allAdjacent', 'allAdjacentFoes'].includes(result.move.target),
    attacker: describe(attacker),
    defender: describe(defender),
    speed: order.report,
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

/** `attacker` must have its effective ability; see withEffectiveAbility(). */
export function buildMove(gens, attacker, data, options) {
  const move = new Move(gens, data.name, Object.assign({ ability: attacker.ability, item: attacker.item, species: attacker.name }, options));
  // How many strikes of a move that always strikes twice are aimed at this target; undefined means all.
  move.strikesOnTarget = options.strikesOnTarget;
  return move;
}
