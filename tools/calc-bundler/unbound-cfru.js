'use strict';

// SOURCE_APPROXIMATE: isolated ordinary-hit Singles CFRU arithmetic.
// Preserves exact 24-field compatibility with tools/unbound-damage-oracle/corpus.json
// while admitting explicitly validated optional fields for move flags, parameterized
// items (Choice Band/Specs, Type-boost/Plates), pinch state, full-HP state, and Eviolite.
const TYPES = [0, 1, 2, 3, 4, 5, 6, 7, 8, 10, 11, 12, 13, 14, 15, 16, 17, 23];

const WEATHER_NONE = 0;
const WEATHER_RAIN = 1;
const WEATHER_SAND = 8;
const WEATHER_SUN = 32;

const MOVE_FLAG_SHEER_FORCE = 1 << 0;
const MOVE_FLAG_CONTACT = 1 << 1;
const MOVE_FLAG_PUNCH = 1 << 2;
const MOVE_FLAG_BITE = 1 << 3;
const MOVE_FLAG_RECOIL = 1 << 4;
const MOVE_FLAG_PULSE = 1 << 5;
const MOVE_FLAG_SOUND = 1 << 6;
const MOVE_FLAGS_MAX = (1 << 7) - 1;

const HOLD_EFFECT_NONE = 0;
const HOLD_EFFECT_CHOICE = 29;      // param: 0 = Choice Band, 1 = Choice Specs (Unbound gItems[176/177].holdEffect)
const HOLD_EFFECT_ASSAULT_VEST = 70;
const HOLD_EFFECT_EVIOLITE = 71;    // uses defender_can_evolve (0 or 1) (Unbound gItems[495].holdEffect)
const HOLD_EFFECT_PLATE = 72;       // param: CFRU type ID in TYPES (Unbound Plates gItems[496..512].holdEffect)
const HOLD_EFFECT_LIFE_ORB = 74;
const HOLD_EFFECT_EXPERT_BELT = 92;
const HOLD_EFFECT_MUSCLE_BAND = 112;
const HOLD_EFFECT_WISE_GLASSES = 119;
const HOLD_EFFECT_TYPE_BOOST = 129; // param: CFRU type ID in TYPES (Unbound type-boost/Incense holdEffect)

const PINCH_ABILITIES = { 65: 12, 66: 10, 67: 11, 68: 6 }; // Overgrow, Blaze, Torrent, Swarm
const FULL_HP_HALVE_ABILITIES = [81, 169]; // Multiscale, Shadow Shield

const RANGES = {
  level: [1, 100], power: [1, 150], category: [0, 1],
  attack: [1, 999], sp_attack: [1, 999], defense: [1, 999], sp_defense: [1, 999],
  attack_stage: [0, 12], sp_attack_stage: [0, 12],
  defense_stage: [0, 12], sp_defense_stage: [0, 12], screens: [0, 3], critical: [0, 1],
};
const VALUES = {
  move_type: TYPES, attacker_type_1: TYPES, attacker_type_2: TYPES,
  defender_type_1: TYPES, defender_type_2: TYPES,
  attacker_status: [0, 16], weather: [WEATHER_NONE, WEATHER_RAIN, WEATHER_SAND, WEATHER_SUN],
  // Exact Unbound/CFRU internal ability IDs (verified in UnboundNameTables.ABILITY).
  attacker_ability: [
    0, 37, 55, 62, 65, 66, 67, 68, 72, 73, 82, 85, 88, 91, 92, 93, 95, 96, 99,
    127, 128, 129, 147, 174, 177, 215, 236, 246, 259,
  ],
  defender_ability: [
    0, 10, 11, 18, 25, 26, 31, 47, 80, 81, 97, 98, 101, 113, 131, 148, 161,
    166, 169, 177, 246, 248, 261,
  ],
  attacker_hold_effect: [
    HOLD_EFFECT_NONE, HOLD_EFFECT_CHOICE, HOLD_EFFECT_PLATE, HOLD_EFFECT_LIFE_ORB,
    HOLD_EFFECT_EXPERT_BELT, HOLD_EFFECT_MUSCLE_BAND, HOLD_EFFECT_WISE_GLASSES,
    HOLD_EFFECT_TYPE_BOOST,
  ],
  defender_hold_effect: [HOLD_EFFECT_NONE, HOLD_EFFECT_ASSAULT_VEST, HOLD_EFFECT_EVIOLITE],
};
const REQUIRED_FIELDS = [...Object.keys(RANGES), ...Object.keys(VALUES)];
const OPTIONAL_FIELDS = [
  'move_flags',
  'attacker_item_param',
  'attacker_pinch_active',
  'defender_full_hp',
  'defender_can_evolve',
];
const ALL_FIELDS = new Set([...REQUIRED_FIELDS, ...OPTIONAL_FIELDS]);

// Source-derived numeric chart, ROM-unverified. Each row lists defender IDs
// for half, double, and zero effectiveness; all other admitted pairs are neutral.
// ponytail: only the corpus types are admitted; replace with a ROM-pinned table
// and extend oracle coverage before accepting any further type IDs.
const CHART = {
  0: [[5, 8], [], [7]],
  1: [[2, 3, 6, 14, 23], [0, 5, 8, 15, 17], [7]],
  2: [[5, 8, 13], [1, 6, 12], []],
  3: [[3, 4, 5, 7], [12, 23], [8]],
  4: [[6, 12], [3, 5, 8, 10, 13], [2]],
  5: [[1, 4, 8], [2, 6, 10, 15], []],
  6: [[1, 2, 3, 7, 8, 10, 23], [12, 14, 17], []],
  7: [[17], [7, 14], [0]],
  8: [[8, 10, 11, 13], [5, 15, 23], []],
  10: [[5, 10, 11, 16], [6, 8, 12, 15], []],
  11: [[11, 12, 16], [4, 5, 10], []],
  12: [[2, 3, 6, 8, 10, 12, 16], [4, 5, 11], []],
  13: [[12, 13, 16], [2, 11], [4]],
  14: [[8, 14], [1, 3], [17]],
  15: [[8, 10, 11, 15], [2, 4, 12, 16], []],
  16: [[8], [16], [23]],
  17: [[1, 17, 23], [7, 14], []],
  23: [[3, 8, 10], [1, 16, 17], []],
};

function staged(stat, stage) {
  return stage < 6 ? Math.floor(stat * 2 / (8 - stage))
    : Math.floor(stat * (stage - 4) / 2);
}

function readOptionalInt(input, field, low, high, required) {
  const has = Object.prototype.hasOwnProperty.call(input, field);
  if (!has) {
    if (required) throw new RangeError(`Missing required operand: ${field}`);
    return 0;
  }
  const value = input[field];
  if (!Number.isInteger(value) || value < low || value > high) {
    throw new RangeError(`Unsupported operand: ${field}`);
  }
  return value;
}

function calculateUnboundDamage(input) {
  if (input === null || typeof input !== 'object' || Array.isArray(input)) {
    throw new TypeError('Expected an Unbound CFRU operand object');
  }
  const keys = Reflect.ownKeys(input);
  if (keys.some(key => !ALL_FIELDS.has(key)) ||
      REQUIRED_FIELDS.some(field => !Object.prototype.hasOwnProperty.call(input, field))) {
    throw new TypeError('Expected the Unbound CFRU operand fields');
  }
  for (const [field, [low, high]] of Object.entries(RANGES)) {
    if (!Number.isInteger(input[field]) || input[field] < low || input[field] > high) {
      throw new RangeError(`Unsupported operand: ${field}`);
    }
  }
  for (const [field, values] of Object.entries(VALUES)) {
    if (!values.includes(input[field])) throw new RangeError(`Unsupported operand: ${field}`);
  }

  const physical = input.category === 0;
  const ability = input.attacker_ability;
  const defenderAbility = input.defender_ability;
  const item = input.attacker_hold_effect;
  const defenderItem = input.defender_hold_effect;
  const type = input.move_type;
  const critical = input.critical === 1;

  const moveFlags = readOptionalInt(input, 'move_flags', 0, MOVE_FLAGS_MAX, false);
  const attackerPinchActive = readOptionalInt(
    input, 'attacker_pinch_active', 0, 1, Object.prototype.hasOwnProperty.call(PINCH_ABILITIES, ability),
  );
  const defenderFullHp = readOptionalInt(
    input, 'defender_full_hp', 0, 1, FULL_HP_HALVE_ABILITIES.includes(defenderAbility),
  );
  const defenderCanEvolve = readOptionalInt(
    input, 'defender_can_evolve', 0, 1, defenderItem === HOLD_EFFECT_EVIOLITE,
  );

  const hasItemParam = Object.prototype.hasOwnProperty.call(input, 'attacker_item_param');
  let attackerItemParam = 0;
  if (item === HOLD_EFFECT_CHOICE) {
    attackerItemParam = readOptionalInt(input, 'attacker_item_param', 0, 1, true);
  } else if (item === HOLD_EFFECT_TYPE_BOOST || item === HOLD_EFFECT_PLATE) {
    if (!hasItemParam || !TYPES.includes(input.attacker_item_param)) {
      throw new RangeError('Unsupported operand: attacker_item_param');
    }
    attackerItemParam = input.attacker_item_param;
  } else if (hasItemParam && input.attacker_item_param !== 0) {
    throw new RangeError('Unsupported operand: attacker_item_param');
  }

  const defenderTypes = input.defender_type_1 === input.defender_type_2
    ? [input.defender_type_1] : [input.defender_type_1, input.defender_type_2];
  const [half, double, immune] = CHART[type];
  const multipliers = defenderTypes.map(t => immune.includes(t) ? 0
    : half.includes(t) ? 5 : double.includes(t) ? 20 : 10);
  if (multipliers.includes(0)) return Array(16).fill(0);
  const effectiveness = multipliers.reduce((product, multiplier) => product * multiplier / 10, 1);

  // Defensive type/hit immunities (cfru/src/ability_battle_effects.c & damage_calc.c).
  if ((defenderAbility === 26 && type === 4) ||
      ((defenderAbility === 10 || defenderAbility === 31 || defenderAbility === 80) && type === 13) ||
      ((defenderAbility === 11 || defenderAbility === 98 || defenderAbility === 131) && type === 11) ||
      (defenderAbility === 18 && type === 10) ||
      (defenderAbility === 113 && type === 12) ||
      (defenderAbility === 25 && effectiveness <= 1)) {
    return Array(16).fill(0);
  }

  // Step 1: AdjustBasePower (cfru/src/damage_calc.c:3862-4150).
  let power = input.power;
  if (ability === 82 && input.power <= 60) power = Math.floor(power * 15 / 10);
  if (ability === 91 && (moveFlags & MOVE_FLAG_RECOIL)) power = Math.floor(power * 12 / 10);
  if (ability === 93 && (moveFlags & MOVE_FLAG_PUNCH)) power = Math.floor(power * 12 / 10);
  if (ability === 147 && !physical && input.attacker_status === 16) power = Math.floor(power * 15 / 10);
  if (ability === 95 && input.weather === WEATHER_SAND && (type === 4 || type === 5 || type === 8)) {
    power = Math.floor(power * 13 / 10);
  }
  if (ability === 92 && (moveFlags & MOVE_FLAG_SHEER_FORCE)) power = Math.floor(power * 13 / 10);
  if (ability === 127 && (moveFlags & MOVE_FLAG_PULSE)) power = Math.floor(power * 15 / 10);
  if (ability === 129 && (moveFlags & MOVE_FLAG_BITE)) power = Math.floor(power * 15 / 10);
  if (ability === 128 && (moveFlags & MOVE_FLAG_CONTACT)) power = Math.floor(power * 13 / 10);
  if (ability === 236 && effectiveness > 1) power = Math.floor(power * 125 / 100);
  if (ability === 174 && type === 8) power = Math.floor(power * 15 / 10);
  if (ability === 177 && type === 11) power *= 2;
  if (ability === 246 && (moveFlags & MOVE_FLAG_SOUND)) power = Math.floor(power * 13 / 10);
  if (ability === 72 && type === 13) power = Math.floor(power * 15 / 10);
  if (ability === 73 && type === 16) power = Math.floor(power * 15 / 10);

  if ((item === HOLD_EFFECT_MUSCLE_BAND && physical) || (item === HOLD_EFFECT_WISE_GLASSES && !physical)) {
    power = Math.floor(power * 11 / 10);
  } else if ((item === HOLD_EFFECT_TYPE_BOOST || item === HOLD_EFFECT_PLATE) && type === attackerItemParam) {
    power = Math.floor(power * 12 / 10);
  } else if (item === HOLD_EFFECT_LIFE_ORB) {
    power = Math.floor(power * 13 / 10);
  }

  // Step 2: Stat pass (cfru/src/damage_calc.c:2644-2979).
  let offense = physical ? input.attack : input.sp_attack;
  let defense = physical ? input.defense : input.sp_defense;
  if (physical) {
    if (ability === 37 || ability === 259) offense *= 2;
    if (ability === 55 || (ability === 62 && input.attacker_status !== 0) || ability === 215) {
      offense = Math.floor(offense * 15 / 10);
    }
  } else if (ability === 96 && input.weather === WEATHER_SUN) {
    offense = Math.floor(offense * 15 / 10);
  }
  if (attackerPinchActive === 1 && PINCH_ABILITIES[ability] === type) {
    offense = Math.floor(offense * 15 / 10);
  }
  if (defenderAbility === 47 && (type === 10 || type === 15)) offense = Math.floor(offense / 2);
  if (physical && defenderAbility === 148) defense *= 2;

  if (item === HOLD_EFFECT_CHOICE && ((physical && attackerItemParam === 0) || (!physical && attackerItemParam === 1))) {
    offense = Math.floor(offense * 15 / 10);
  }
  if (defenderItem === HOLD_EFFECT_EVIOLITE && defenderCanEvolve === 1) {
    defense = Math.floor(defense * 15 / 10);
  } else if (!physical && defenderItem === HOLD_EFFECT_ASSAULT_VEST) {
    defense = Math.floor(defense * 15 / 10);
  }
  if (!physical && input.weather === WEATHER_SAND &&
      (input.defender_type_1 === 5 || input.defender_type_2 === 5)) {
    defense = Math.floor(defense * 15 / 10);
  }

  let offenseStage = physical ? input.attack_stage : input.sp_attack_stage;
  let defenseStage = physical ? input.defense_stage : input.sp_defense_stage;
  if (critical) {
    offenseStage = Math.max(6, offenseStage);
    defenseStage = Math.min(6, defenseStage);
  }
  offense = staged(offense, offenseStage);
  defense = Math.max(1, staged(defense, defenseStage));

  // Step 3: Core damage & post-base integer modifiers (cfru/src/damage_calc.c:2981-3255).
  // Every division below truncates at its own pipeline boundary.
  let damage = Math.floor((Math.floor(input.level * 2 / 5) + 2) * power * offense / defense);
  damage = Math.floor(damage / 50) + 2;
  if ((input.weather === WEATHER_RAIN && type === 11) || (input.weather === WEATHER_SUN && type === 10)) {
    damage = Math.floor(damage * 15 / 10);
  } else if ((input.weather === WEATHER_RAIN && type === 10) || (input.weather === WEATHER_SUN && type === 11)) {
    damage = Math.floor(damage / 2);
  }
  if (ability === 99 && effectiveness < 1) damage *= 2;
  if (ability === 85 && critical) damage = Math.floor(damage * 15 / 10);
  if (item === HOLD_EFFECT_EXPERT_BELT && effectiveness > 1) damage = Math.floor(damage * 12 / 10);

  if (defenderAbility === 98 && type === 10) damage = Math.floor(damage * 125 / 100);
  if ((defenderAbility === 101 || defenderAbility === 166 || defenderAbility === 261) && effectiveness > 1) {
    damage = Math.floor(damage * 75 / 100);
  }
  if ((defenderAbility === 97 || defenderAbility === 177) && type === 10) damage = Math.floor(damage / 2);
  if (FULL_HP_HALVE_ABILITIES.includes(defenderAbility) && defenderFullHp === 1) {
    damage = Math.floor(damage / 2);
  }
  if (defenderAbility === 161) {
    // CFRU damage_calc.c:3159-3167 doubles for Fire FIRST, then halves for contact.
    if (type === 10) damage *= 2;
    if (moveFlags & MOVE_FLAG_CONTACT) damage = Math.floor(damage / 2);
  }
  if (defenderAbility === 246 && (moveFlags & MOVE_FLAG_SOUND)) damage = Math.floor(damage / 2);
  if (defenderAbility === 248 && !physical) damage = Math.floor(damage / 2);

  if (!critical && (input.screens & (physical ? 1 : 2))) damage = Math.floor(damage / 2);
  if (physical && input.attacker_status === 16 && ability !== 62) damage = Math.floor(damage / 2);
  damage = Math.max(1, damage);

  // Step 4: Crit, STAB, sequential type modulation, and 85..100 random rolls.
  if (critical) damage = Math.floor(damage * 15 / 10);
  if (input.attacker_type_1 === type || input.attacker_type_2 === type) {
    damage = ability === 88 ? damage * 2 : Math.floor(damage * 15 / 10);
  }
  for (const multiplier of multipliers) damage = Math.max(1, Math.floor(damage * multiplier / 10));
  return Array.from({ length: 16 }, (_, index) => Math.max(1, Math.floor(damage * (85 + index) / 100)));
}

module.exports = {
  calculateUnboundDamage,
  MOVE_FLAG_SHEER_FORCE,
  MOVE_FLAG_CONTACT,
  MOVE_FLAG_PUNCH,
  MOVE_FLAG_BITE,
  MOVE_FLAG_RECOIL,
  MOVE_FLAG_PULSE,
  MOVE_FLAG_SOUND,
  HOLD_EFFECT_NONE,
  HOLD_EFFECT_CHOICE,
  HOLD_EFFECT_ASSAULT_VEST,
  HOLD_EFFECT_EVIOLITE,
  HOLD_EFFECT_PLATE,
  HOLD_EFFECT_LIFE_ORB,
  HOLD_EFFECT_EXPERT_BELT,
  HOLD_EFFECT_MUSCLE_BAND,
  HOLD_EFFECT_WISE_GLASSES,
  HOLD_EFFECT_TYPE_BOOST,
};
