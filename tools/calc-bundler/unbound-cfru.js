'use strict';

// SOURCE_APPROXIMATE: CFRU damage arithmetic for one attacking move.
//
// The 24 required fields keep exact compatibility with tools/unbound-damage-oracle/corpus.json.
// Everything else is an explicitly validated optional operand: an unknown field, an out-of-range
// value, or a mechanic whose deciding operand is missing throws instead of being guessed.
// Order of operations follows cfru/src/damage_calc.c; tools/unbound-damage-oracle/
// extended_corpus.json pins the optional operands against that compiled source.
const TYPES = [0, 1, 2, 3, 4, 5, 6, 7, 8, 10, 11, 12, 13, 14, 15, 16, 17, 23];

const WEATHER_NONE = 0;
const WEATHER_RAIN = 1;
const WEATHER_SAND = 8;
const WEATHER_SUN = 32;
const WEATHER_HAIL = 128;
// CFRU has no Snow. This value sits outside its 16-bit weather word so that a Gen 9 rules caller
// has to ask for it by name and no CFRU weather read can produce it.
const WEATHER_SNOW = 1 << 16;

const TERRAIN_ELECTRIC = 1;
const TERRAIN_GRASSY = 2;
const TERRAIN_MISTY = 3;
const TERRAIN_PSYCHIC = 4;

// gBattleMons[].status1 bits.
const STATUS_POISON = 8;
const STATUS_BURN = 16;
const STATUS_FROSTBITE = 32; // Unbound enables FROSTBITE: the freeze bit halves special damage.
const STATUS_PARALYSIS = 64;
const STATUS_TOXIC = 128;

const MOVE_FLAG_SHEER_FORCE = 1 << 0;
const MOVE_FLAG_CONTACT = 1 << 1;
const MOVE_FLAG_PUNCH = 1 << 2;
const MOVE_FLAG_BITE = 1 << 3;
const MOVE_FLAG_RECOIL = 1 << 4;
const MOVE_FLAG_PULSE = 1 << 5;
const MOVE_FLAG_SOUND = 1 << 6;
// A strike may move an Attack, Defense, Sp. Atk or Sp. Def stage of either side (Overheat, Crunch).
const MOVE_FLAG_CHANGES_STATS = 1 << 7;
const MOVE_FLAG_THAWS_USER = 1 << 8; // cfru gMovesCanUnfreezeAttacker: Scald, Flame Wheel, ...
const MOVE_FLAGS_MAX = (1 << 9) - 1;

// Damage-relevant move identity. Absent or ORDINARY means a plain fixed-power hit.
const MOVE_KIND = Object.freeze({
  ORDINARY: 0,
  FIXED_DAMAGE: 1,          // Sonic Boom, Dragon Rage
  LEVEL_DAMAGE: 2,          // Seismic Toss, Night Shade
  HALF_TARGET_HP: 3,        // Super Fang
  HITS_DEFENSE: 4,          // Psyshock, Psystrike, Secret Sword: SpA against Def
  BODY_PRESS: 5,            // own Def and Def stage
  FOUL_PLAY: 6,             // target's Atk and Atk stage
  PHOTON_GEYSER: 7,         // higher staged offense; also ignores abilities
  IGNORES_DEFENSE_STAGES: 8, // Chip Away, Sacred Sword, Darkest Lariat
  KNOCK_OFF: 9,
  ACROBATICS: 10,
  HP_SCALED: 11,            // Eruption, Water Spout, Dragon Energy
  LOW_HP: 12,               // Flail, Reversal
  FACADE: 13,
  BRINE: 14,
  VENOSHOCK: 15,
  HEX: 16,
  TARGET_WEIGHT: 17,        // Low Kick, Grass Knot
  WEIGHT_RATIO: 18,         // Heavy Slam, Heat Crash
  GYRO_BALL: 19,
  ELECTRO_BALL: 20,
  BOOST_COUNT: 21,          // Stored Power, Power Trip
  WEATHER_BALL: 22,
  FREEZE_DRY: 23,
  FLYING_PRESS: 24,
  BREAKS_SCREENS: 25,       // Brick Break
  SOLAR_BEAM: 26,           // Solar Beam, Solar Blade
  EARTHQUAKE: 27,           // Earthquake, Bulldoze, Magnitude: halved by Grassy Terrain
});

const SPEED_OPERANDS = [
  'attacker_speed', 'attacker_speed_stage', 'attacker_tailwind',
  'defender_speed', 'defender_speed_stage', 'defender_tailwind', 'defender_status',
];
const KIND_OPERANDS = {
  [MOVE_KIND.FIXED_DAMAGE]: ['fixed_damage'],
  [MOVE_KIND.HALF_TARGET_HP]: ['defender_hp'],
  [MOVE_KIND.BODY_PRESS]: ['attacker_defense', 'attacker_defense_stage'],
  [MOVE_KIND.FOUL_PLAY]: ['defender_attack', 'defender_attack_stage'],
  [MOVE_KIND.KNOCK_OFF]: ['defender_item_removable'],
  [MOVE_KIND.ACROBATICS]: ['attacker_itemless'],
  [MOVE_KIND.HP_SCALED]: ['attacker_hp', 'attacker_max_hp'],
  [MOVE_KIND.LOW_HP]: ['attacker_hp', 'attacker_max_hp'],
  [MOVE_KIND.BRINE]: ['defender_hp', 'defender_max_hp'],
  [MOVE_KIND.VENOSHOCK]: ['defender_status'],
  [MOVE_KIND.HEX]: ['defender_status'],
  [MOVE_KIND.TARGET_WEIGHT]: ['defender_weight'],
  [MOVE_KIND.WEIGHT_RATIO]: ['attacker_weight', 'defender_weight'],
  [MOVE_KIND.GYRO_BALL]: SPEED_OPERANDS,
  [MOVE_KIND.ELECTRO_BALL]: SPEED_OPERANDS,
  [MOVE_KIND.BOOST_COUNT]: ['attacker_positive_stages'],
};
const KIND_CATEGORY = {
  [MOVE_KIND.HITS_DEFENSE]: 1, [MOVE_KIND.BODY_PRESS]: 0, [MOVE_KIND.FOUL_PLAY]: 0,
  [MOVE_KIND.PHOTON_GEYSER]: 1,
};
const SET_DAMAGE_KINDS = [MOVE_KIND.FIXED_DAMAGE, MOVE_KIND.LEVEL_DAMAGE, MOVE_KIND.HALF_TARGET_HP];
// The first Parental Bond strike changes the state these moves read, or their damage is set
// outside the calculation that applies the second-strike cut.
const PARENTAL_BOND_UNMODELLED = [...SET_DAMAGE_KINDS, MOVE_KIND.BRINE, MOVE_KIND.KNOCK_OFF];

const HOLD_EFFECT_NONE = 0;
const HOLD_EFFECT_CHOICE = 29;      // param: 0 = Choice Band, 1 = Choice Specs (Unbound gItems[176/177].holdEffect)
const HOLD_EFFECT_SOUL_DEW = 34;        // species-gated: Latios, Latias
const HOLD_EFFECT_DEEP_SEA_TOOTH = 35;  // species-gated: Clamperl
const HOLD_EFFECT_DEEP_SEA_SCALE = 36;  // species-gated: Clamperl
const HOLD_EFFECT_LIGHT_BALL = 45;      // species-gated: Pikachu
const HOLD_EFFECT_THICK_CLUB = 65;      // species-gated: Cubone, Marowak
const HOLD_EFFECT_ASSAULT_VEST = 70;
const HOLD_EFFECT_EVIOLITE = 71;    // uses defender_can_evolve (0 or 1) (Unbound gItems[495].holdEffect)
const HOLD_EFFECT_PLATE = 72;       // param: CFRU type ID in TYPES (Unbound Plates gItems[496..512].holdEffect)
const HOLD_EFFECT_LIFE_ORB = 74;
const HOLD_EFFECT_EXPERT_BELT = 92;
const HOLD_EFFECT_GEM = 94;             // param: CFRU type ID in TYPES
const HOLD_EFFECT_RESIST_BERRY = 95;    // defender_item_param: CFRU type ID in TYPES
const HOLD_EFFECT_METRONOME = 111;      // uses attacker_metronome_percent
const HOLD_EFFECT_MUSCLE_BAND = 112;
const HOLD_EFFECT_WISE_GLASSES = 119;
const HOLD_EFFECT_TYPE_BOOST = 129; // param: CFRU type ID in TYPES (Unbound type-boost/Incense holdEffect)
const TYPE_PARAM_ITEMS = [HOLD_EFFECT_TYPE_BOOST, HOLD_EFFECT_PLATE, HOLD_EFFECT_GEM];
const ATTACKER_SPECIES_ITEMS = [
  HOLD_EFFECT_SOUL_DEW, HOLD_EFFECT_DEEP_SEA_TOOTH, HOLD_EFFECT_LIGHT_BALL, HOLD_EFFECT_THICK_CLUB,
];

const PINCH_ABILITIES = { 65: 12, 66: 10, 67: 11, 68: 6 }; // Overgrow, Blaze, Torrent, Swarm
const FULL_HP_HALVE_ABILITIES = [81, 169]; // Multiscale, Shadow Shield
const ATE_ABILITIES = { 135: 15, 136: 23, 137: 2, 237: 13 }; // Refrigerate, Pixilate, Aerilate, Galvanize
const MOLD_BREAKER_ABILITIES = [152, 262, 263]; // Mold Breaker, Turboblaze, Teravolt
// Modelled subset of CFRU gMoldBreakerIgnoredAbilities. Prism Armor (166), Shadow Shield (169),
// Grass Pelt (186) and Ripen (249) are not on that list.
const MOLD_BREAKER_IGNORED = [
  10, 11, 18, 25, 26, 31, 47, 63, 80, 81, 97, 98, 101, 113, 131, 141, 148, 161, 177, 208, 246, 248, 261,
];
const SPEED_ABILITY_WEATHER = {
  33: [WEATHER_RAIN], 34: [WEATHER_SUN], 124: [WEATHER_SAND], 171: [WEATHER_HAIL, WEATHER_SNOW],
}; // Swift Swim, Chlorophyll, Sand Rush, Slush Rush

const RANGES = {
  level: [1, 100], power: [1, 150], category: [0, 1],
  attack: [1, 999], sp_attack: [1, 999], defense: [1, 999], sp_defense: [1, 999],
  attack_stage: [0, 12], sp_attack_stage: [0, 12],
  defense_stage: [0, 12], sp_defense_stage: [0, 12], screens: [0, 3], critical: [0, 1],
};
// Eternabeam, V-create, Self-Destruct, Explosion. Any other power above 150 is refused.
const HIGH_POWERS = [160, 180, 200, 250];
const VALUES = {
  move_type: TYPES, attacker_type_1: TYPES, attacker_type_2: TYPES,
  defender_type_1: TYPES, defender_type_2: TYPES,
  attacker_status: [0, STATUS_POISON, STATUS_BURN, STATUS_FROSTBITE, STATUS_PARALYSIS, STATUS_TOXIC],
  weather: [WEATHER_NONE, WEATHER_RAIN, WEATHER_SAND, WEATHER_SUN, WEATHER_HAIL, WEATHER_SNOW],
  // Exact Unbound/CFRU internal ability IDs (verified in UnboundNameTables.ABILITY).
  attacker_ability: [
    0, 18, 33, 34, 37, 55, 62, 65, 66, 67, 68, 72, 73, 79, 82, 83, 85, 88, 91, 92, 93, 95, 96, 99,
    102, 124, 125, 127, 128, 129, 135, 136, 137, 138, 141, 144, 145, 146, 147, 151, 152, 162, 171,
    174, 177, 192, 215, 230, 236, 237, 246, 259, 262, 263,
  ],
  defender_ability: [
    0, 10, 11, 18, 25, 26, 31, 33, 34, 47, 63, 80, 81, 97, 98, 101, 113, 124, 131, 141, 148, 161,
    166, 169, 171, 177, 186, 208, 246, 248, 249, 261,
  ],
  attacker_hold_effect: [
    HOLD_EFFECT_NONE, HOLD_EFFECT_CHOICE, HOLD_EFFECT_PLATE, HOLD_EFFECT_LIFE_ORB,
    HOLD_EFFECT_EXPERT_BELT, HOLD_EFFECT_MUSCLE_BAND, HOLD_EFFECT_WISE_GLASSES,
    HOLD_EFFECT_TYPE_BOOST, HOLD_EFFECT_GEM, HOLD_EFFECT_METRONOME, ...ATTACKER_SPECIES_ITEMS,
  ],
  defender_hold_effect: [
    HOLD_EFFECT_NONE, HOLD_EFFECT_ASSAULT_VEST, HOLD_EFFECT_EVIOLITE, HOLD_EFFECT_RESIST_BERRY,
    HOLD_EFFECT_DEEP_SEA_SCALE,
  ],
};
const REQUIRED_FIELDS = [...Object.keys(RANGES), ...Object.keys(VALUES)];

const DOUBLES_FIELDS = {
  is_spread: [0, 1], target_count: [1, 3], defender_side_count: [1, 2],
  helping_hand: [0, 1], friend_guard: [0, 1],
  battery: [0, 1], power_spot: [0, 1], steely_spirit: [0, 1],
};
// Inclusive integer range of every optional operand; attacker/defender item params are
// validated against the held item instead.
const OPTIONAL_RANGES = {
  move_flags: [0, MOVE_FLAGS_MAX],
  // The move may give its target a primary status (Body Slam, Scald, Tri Attack), whatever the chance.
  move_inflicts_status: [0, 1],
  attacker_pinch_active: [0, 1],
  defender_full_hp: [0, 1],
  defender_can_evolve: [0, 1],
  move_kind: [0, MOVE_KIND.EARTHQUAKE],
  terrain: [TERRAIN_ELECTRIC, TERRAIN_PSYCHIC], attacker_grounded: [0, 1], defender_grounded: [0, 1],
  ...DOUBLES_FIELDS,
  hits_min: [1, 5], hits_max: [1, 5], parental_bond_active: [0, 1],
  fixed_damage: [1, 999],
  attacker_hp: [1, 999], attacker_max_hp: [1, 999], defender_hp: [1, 999], defender_max_hp: [1, 999],
  // Weights are effective hectograms (Heavy Metal, Light Metal and Autotomize already applied).
  attacker_weight: [1, 99999], defender_weight: [1, 99999],
  attacker_speed: [1, 999], attacker_speed_stage: [0, 12], attacker_tailwind: [0, 1],
  defender_speed: [1, 999], defender_speed_stage: [0, 12], defender_tailwind: [0, 1],
  attacker_defense: [1, 999], attacker_defense_stage: [0, 12],
  defender_attack: [1, 999], defender_attack_stage: [0, 12],
  attacker_positive_stages: [0, 42],
  defender_status: [0, STATUS_TOXIC],
  attacker_itemless: [0, 1], defender_item_removable: [0, 1],
  attacker_metronome_percent: [0, 100],
  attacker_species_item_active: [0, 1], defender_species_item_active: [0, 1],
  flash_fire_active: [0, 1], slow_start_active: [0, 1], stakeout_active: [0, 1],
  defender_already_moved: [0, 1],
  // Build switches: 0 = public CFRU default (x1.2 -ate, x1.3 Gem), 1 = OLD_ATE_BOOST (x1.3) and
  // OLD_GEM_BOOST (x1.5), which the Unbound 2.1.1.1 ROM enables.
  old_ate_boost: [0, 1], old_gem_boost: [0, 1],
};
const ITEM_PARAM_FIELDS = ['attacker_item_param', 'defender_item_param'];
const ALL_FIELDS = new Set([...REQUIRED_FIELDS, ...Object.keys(OPTIONAL_RANGES), ...ITEM_PARAM_FIELDS]);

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

// CFRU's integer (value * numerator) / denominator.
function scale(value, numerator, denominator) {
  return Math.floor(value * numerator / denominator);
}

function has(input, field) {
  return Object.prototype.hasOwnProperty.call(input, field);
}

function unsupported(field) {
  throw new RangeError(`Unsupported operand: ${field}`);
}

function need(input, ...fields) {
  for (const field of fields) {
    if (!has(input, field)) throw new RangeError(`Missing required operand: ${field}`);
  }
}

function validateItemParam(input, field, typed, choice) {
  if (typed || choice) {
    need(input, field);
    if (!(typed ? TYPES : [0, 1]).includes(input[field])) unsupported(field);
  } else if (has(input, field) && input[field] !== 0) {
    unsupported(field);
  }
}

// Every refusal happens here, before any immunity can short-circuit the calculation.
function validate(input, gameType) {
  if (input === null || typeof input !== 'object' || Array.isArray(input)) {
    throw new TypeError('Expected an Unbound CFRU operand object');
  }
  if (gameType !== 'Singles' && gameType !== 'Doubles') throw new RangeError('Unsupported gameType');
  if (Reflect.ownKeys(input).some(key => !ALL_FIELDS.has(key)) ||
      REQUIRED_FIELDS.some(field => !has(input, field))) {
    throw new TypeError('Expected the Unbound CFRU operand fields');
  }
  for (const [field, [low, high]] of Object.entries({ ...RANGES, ...OPTIONAL_RANGES })) {
    if (!has(input, field) || (field === 'power' && HIGH_POWERS.includes(input.power))) continue;
    if (!Number.isInteger(input[field]) || input[field] < low || input[field] > high) unsupported(field);
  }
  for (const [field, values] of Object.entries(VALUES)) {
    if (!values.includes(input[field])) unsupported(field);
  }

  const ability = input.attacker_ability;
  const defenderAbility = input.defender_ability;
  const item = input.attacker_hold_effect;
  const defenderItem = input.defender_hold_effect;
  const kind = has(input, 'move_kind') ? input.move_kind : MOVE_KIND.ORDINARY;

  // Held items.
  validateItemParam(input, 'attacker_item_param', TYPE_PARAM_ITEMS.includes(item), item === HOLD_EFFECT_CHOICE);
  validateItemParam(input, 'defender_item_param', defenderItem === HOLD_EFFECT_RESIST_BERRY, false);
  if (ATTACKER_SPECIES_ITEMS.includes(item)) need(input, 'attacker_species_item_active');
  if (defenderItem === HOLD_EFFECT_DEEP_SEA_SCALE) need(input, 'defender_species_item_active');
  if (defenderItem === HOLD_EFFECT_EVIOLITE) need(input, 'defender_can_evolve');
  if (item === HOLD_EFFECT_METRONOME) {
    need(input, 'attacker_metronome_percent');
    if (input.attacker_metronome_percent % 20 !== 0) unsupported('attacker_metronome_percent');
  }

  // Abilities whose effect depends on state outside the required fields.
  if (has(PINCH_ABILITIES, ability)) need(input, 'attacker_pinch_active');
  if (ability === 18) need(input, 'flash_fire_active');
  if (ability === 125) need(input, 'defender_already_moved');
  if (ability === 144) need(input, 'attacker_hp', 'attacker_max_hp');
  if (ability === 145) need(input, 'slow_start_active');
  if (ability === 151) need(input, 'parental_bond_active');
  if (ability === 230) need(input, 'stakeout_active');
  if (FULL_HP_HALVE_ABILITIES.includes(defenderAbility)) need(input, 'defender_full_hp');
  if (defenderAbility === 63) need(input, 'defender_status');
  if (defenderAbility === 208) need(input, 'move_flags');
  // Frostbite only counts if the move does not thaw its user first.
  if (input.attacker_status === STATUS_FROSTBITE) need(input, 'move_flags');

  // Observed HP must agree with itself and with the derived flags.
  for (const side of ['attacker', 'defender']) {
    if (has(input, `${side}_hp`) && has(input, `${side}_max_hp`) &&
        input[`${side}_hp`] > input[`${side}_max_hp`]) unsupported(`${side}_hp`);
  }
  if (has(input, 'attacker_pinch_active') && has(input, 'attacker_hp') && has(input, 'attacker_max_hp') &&
      (input.attacker_hp <= Math.floor(input.attacker_max_hp / 3)) !== (input.attacker_pinch_active === 1)) {
    unsupported('attacker_pinch_active');
  }
  if (has(input, 'defender_full_hp') && has(input, 'defender_hp') && has(input, 'defender_max_hp') &&
      (input.defender_hp === input.defender_max_hp) !== (input.defender_full_hp === 1)) {
    unsupported('defender_full_hp');
  }
  if (has(input, 'defender_status') && input.defender_status > 7 &&
      !VALUES.attacker_status.includes(input.defender_status)) unsupported('defender_status');

  // Move identity.
  need(input, ...(KIND_OPERANDS[kind] || []));
  if (has(KIND_CATEGORY, kind) && input.category !== KIND_CATEGORY[kind]) unsupported('category');
  if (kind === MOVE_KIND.WEATHER_BALL && input.move_type !== 0) unsupported('move_type');
  // A Gem of the move's final type is consumed before damage, so it is the only item an itemless
  // attacker may show; a Gem of another type is still held.
  if (input.attacker_itemless === 1 && item !== HOLD_EFFECT_NONE && item !== HOLD_EFFECT_GEM) {
    unsupported('attacker_itemless');
  }
  if (has(input, 'attacker_itemless') && item === HOLD_EFFECT_GEM &&
      (input.attacker_item_param === resolveType(input, kind)[0]) !== (input.attacker_itemless === 1)) {
    unsupported('attacker_itemless');
  }

  // Terrain.
  if (has(input, 'terrain')) {
    need(input, 'attacker_grounded', 'defender_grounded');
    // Only the move identity tells Earthquake apart from other Ground moves.
    if (input.terrain === TERRAIN_GRASSY && input.move_type === 4) need(input, 'move_kind');
  }

  // Battle format.
  if (gameType === 'Doubles') {
    const missing = Object.keys(DOUBLES_FIELDS).filter(field => !has(input, field));
    if (missing.length > 0) {
      throw new RangeError(`gameType Doubles is missing required operands: ${missing.join(', ')}`);
    }
    // A spread move hits every living foe and possibly the user's ally; anything else hits one target.
    const foes = input.defender_side_count;
    if (input.is_spread === 1 ? input.target_count < foes || input.target_count > foes + 1
      : input.target_count !== 1) unsupported('target_count');
    if (input.battery + input.power_spot + input.steely_spirit > 1) unsupported('partner ability');
    if (input.friend_guard === 1 && input.defender_side_count === 1) unsupported('friend_guard');
  } else {
    for (const field of Object.keys(DOUBLES_FIELDS)) {
      if (has(input, field) && input[field] !== (field.endsWith('_count') ? 1 : 0)) unsupported(field);
    }
  }

  // Multiple strikes.
  if (has(input, 'hits_min') || has(input, 'hits_max')) {
    need(input, 'hits_min', 'hits_max');
    // CFRU's multi-hit moves are all plain fixed-power hits; every other kind strikes once.
    if (kind !== MOVE_KIND.ORDINARY) unsupported('hits_max');
    if (input.hits_min > input.hits_max) unsupported('hits_min');
    if (ability === 79 && input.hits_min !== input.hits_max) unsupported('hits_min'); // Skill Link
  }
  // The first strike could switch on Marvel Scale's Physical Defense boost, which later strikes would then face.
  const healthyMarvelScale = defenderAbility === 63 && input.defender_status === 0;
  if (input.hits_max > 1 && input.category === 0 && healthyMarvelScale) {
    need(input, 'move_inflicts_status');
    if (input.move_inflicts_status === 1) unsupported('hits_max');
  }
  if (input.parental_bond_active === 1) {
    if (ability !== 151 || input.hits_max > 1 || PARENTAL_BOND_UNMODELLED.includes(kind) ||
        (input.is_spread === 1 && input.target_count >= 2)) unsupported('parental_bond_active');
    // CFRU applies the move's stat changes and status before the second strike, which this engine
    // derives from first-strike stats. The caller must therefore state whether the move has any.
    need(input, 'move_flags');
    if (input.move_flags & MOVE_FLAG_CHANGES_STATS) unsupported('parental_bond_active');
    if (healthyMarvelScale) {
      need(input, 'move_inflicts_status');
      if (input.move_inflicts_status === 1) unsupported('parental_bond_active');
    }
  }
  return kind;
}

// SpeedCalc: stage, weather ability, Slow Start, Tailwind, paralysis.
function effectiveSpeed(speed, stage, ability, weather, slowStart, tailwind, status) {
  let value = staged(speed, stage);
  if ((SPEED_ABILITY_WEATHER[ability] || []).includes(weather)) value *= 2;
  if (slowStart) value = Math.floor(value / 2);
  if (tailwind) value *= 2;
  if (status === STATUS_PARALYSIS) value = Math.floor(value / 2);
  return value;
}

// GetBasePower.
function basePower(input, kind) {
  const { power } = input;
  switch (kind) {
    case MOVE_KIND.ACROBATICS: return input.attacker_itemless === 1 ? power * 2 : power;
    case MOVE_KIND.FACADE: return input.attacker_status !== 0 ? power * 2 : power;
    case MOVE_KIND.BRINE:
      return input.defender_hp < Math.floor(input.defender_max_hp / 2) ? power * 2 : power;
    case MOVE_KIND.HEX: return input.defender_status !== 0 ? power * 2 : power;
    case MOVE_KIND.VENOSHOCK:
      return [STATUS_POISON, STATUS_TOXIC].includes(input.defender_status) ? power * 2 : power;
    case MOVE_KIND.WEATHER_BALL: return input.weather !== WEATHER_NONE ? power * 2 : power;
    case MOVE_KIND.BOOST_COUNT: return 20 * (1 + input.attacker_positive_stages);
    case MOVE_KIND.HP_SCALED:
      return Math.max(1, scale(150, input.attacker_hp, input.attacker_max_hp));
    case MOVE_KIND.LOW_HP: {
      const share = scale(48, input.attacker_hp, input.attacker_max_hp);
      return share <= 1 ? 200 : share <= 4 ? 150 : share <= 9 ? 100 : share <= 16 ? 80 : share <= 32 ? 40 : 20;
    }
    case MOVE_KIND.TARGET_WEIGHT: {
      const kilograms = Math.floor(input.defender_weight / 10);
      return kilograms >= 200 ? 120 : kilograms >= 100 ? 100 : kilograms >= 50 ? 80
        : kilograms >= 25 ? 60 : kilograms >= 10 ? 40 : 20;
    }
    case MOVE_KIND.WEIGHT_RATIO: {
      const ratio = Math.floor(input.attacker_weight / input.defender_weight);
      return ratio <= 1 ? 40 : ratio >= 5 ? 120 : 20 * (ratio + 1);
    }
    case MOVE_KIND.GYRO_BALL:
    case MOVE_KIND.ELECTRO_BALL: {
      const own = effectiveSpeed(input.attacker_speed, input.attacker_speed_stage, input.attacker_ability,
        input.weather, input.slow_start_active === 1, input.attacker_tailwind === 1, input.attacker_status);
      const target = effectiveSpeed(input.defender_speed, input.defender_speed_stage, input.defender_ability,
        input.weather, false, input.defender_tailwind === 1, input.defender_status);
      if (kind === MOVE_KIND.GYRO_BALL) return own === 0 ? 1 : Math.min(150, scale(target, 25, own) + 1);
      if (target === 0) unsupported('defender_speed'); // CFRU would divide by zero.
      const ratio = Math.floor(own / target);
      return ratio >= 4 ? 150 : ratio >= 3 ? 120 : ratio >= 2 ? 80 : 60;
    }
    default: return power;
  }
}

const WEATHER_BALL_TYPES = {
  [WEATHER_NONE]: 0, [WEATHER_RAIN]: 11, [WEATHER_SAND]: 5, [WEATHER_SUN]: 10, [WEATHER_HAIL]: 15,
  [WEATHER_SNOW]: 15,
};

// Final move type, and whether a type-changing ability also boosts the move.
function resolveType(input, kind) {
  const ability = input.attacker_ability;
  if (kind === MOVE_KIND.WEATHER_BALL) return [WEATHER_BALL_TYPES[input.weather], false];
  if (has(ATE_ABILITIES, ability) && input.move_type === 0) return [ATE_ABILITIES[ability], true];
  if (ability === 138) return [0, true]; // Normalize
  return [input.move_type, false];
}

// One x10 multiplier per attacking/defending type pair, in the order CFRU applies them.
function typeMultipliers(input, kind, type) {
  const defenderTypes = [...new Set([input.defender_type_1, input.defender_type_2])];
  const attackTypes = kind === MOVE_KIND.FLYING_PRESS && type !== 2 ? [type, 2] : [type];
  return attackTypes.flatMap(attack => defenderTypes.map(defend => {
    if (kind === MOVE_KIND.FREEZE_DRY && defend === 11) return 20;
    const [half, double, immune] = CHART[attack];
    if (immune.includes(defend)) {
      const bypassed = (input.attacker_ability === 83 && defend === 7) || // Scrappy
        (attack === 4 && input.defender_grounded === 1); // grounded Flying type
      return bypassed ? 10 : 0;
    }
    return half.includes(defend) ? 5 : double.includes(defend) ? 20 : 10;
  }));
}

/**
 * Resolves one move use. Returns the 16 damage values plus the effective move identity.
 *
 * `rolls` holds random factors 85..100 for a single strike, or for a fixed number of strikes their
 * total at one shared factor. When hits_min < hits_max the vector only spans the reachable minimum
 * and maximum: the strike count steps up with the index, so it is an envelope, not a distribution.
 */
function analyzeUnboundHit(input, gameType = 'Singles') {
  const kind = validate(input, gameType);
  // CANCELLER_THAW (cfru/src/attackcanceler.c:726-738) cures the user before any damage or Guts check.
  if (input.attacker_status === STATUS_FROSTBITE && (input.move_flags & MOVE_FLAG_THAWS_USER)) {
    input = { ...input, attacker_status: 0 };
  }
  const ability = input.attacker_ability;
  const item = input.attacker_hold_effect;
  const defenderItem = input.defender_hold_effect;
  const itemParam = input.attacker_item_param;
  const critical = input.critical === 1;
  const flags = input.move_flags || 0;
  const doubles = gameType === 'Doubles';
  const { weather, terrain } = input;

  const ignoresAbility = MOLD_BREAKER_ABILITIES.includes(ability) || kind === MOVE_KIND.PHOTON_GEYSER;
  const defenderAbility = ignoresAbility && MOLD_BREAKER_IGNORED.includes(input.defender_ability)
    ? 0 : input.defender_ability;
  // The attack canceller hides ignored abilities of every other battler, the target's ally included.
  const friendGuard = input.friend_guard === 1 && !ignoresAbility;

  let physical = input.category === 0;
  if (kind === MOVE_KIND.PHOTON_GEYSER) {
    physical = staged(input.sp_attack, input.sp_attack_stage) < staged(input.attack, input.attack_stage);
  }
  const [type, typeBoost] = resolveType(input, kind);
  const movePower = basePower(input, kind);
  const hits = [input.hits_min || 1, input.hits_max || 1];
  const result = rolls => ({ rolls, movePower, moveType: type, physical, hits });

  const multipliers = typeMultipliers(input, kind, type);
  // CFRU's result flags: a resistance and a weakness cancel instead of multiplying.
  let effectiveness = 0;
  for (const multiplier of multipliers) {
    if (multiplier === 20) effectiveness = effectiveness < 0 ? 0 : 1;
    if (multiplier === 5) effectiveness = effectiveness > 0 ? 0 : -1;
  }

  // Defensive type/hit immunities (cfru/src/ability_battle_effects.c & damage_calc.c).
  const airborne = has(input, 'defender_grounded') ? input.defender_grounded === 0 : defenderAbility === 26;
  if (multipliers.includes(0) || (airborne && type === 4) ||
      ((defenderAbility === 10 || defenderAbility === 31 || defenderAbility === 80) && type === 13) ||
      ((defenderAbility === 11 || defenderAbility === 98 || defenderAbility === 131) && type === 11) ||
      (defenderAbility === 18 && type === 10) ||
      (defenderAbility === 113 && type === 12) ||
      (defenderAbility === 25 && effectiveness <= 0)) {
    return result(Array(16).fill(0));
  }

  // Step 1: AdjustBasePower (cfru/src/damage_calc.c:3848-4209). Attacker ability, partner ability,
  // held item, then terrain. Technician reads the move's table power, not the computed one.
  let power = movePower;
  if (ability === 82 && input.power <= 60) power = scale(power, 15, 10);
  if (ability === 91 && (flags & MOVE_FLAG_RECOIL)) power = scale(power, 12, 10);
  if (ability === 93 && (flags & MOVE_FLAG_PUNCH)) power = scale(power, 12, 10);
  if (ability === 146 && physical && [STATUS_POISON, STATUS_TOXIC].includes(input.attacker_status)) {
    power = scale(power, 15, 10);
  }
  if (ability === 147 && !physical && input.attacker_status === STATUS_BURN) power = scale(power, 15, 10);
  if (ability === 95 && weather === WEATHER_SAND && (type === 4 || type === 5 || type === 8)) {
    power = scale(power, 13, 10);
  }
  if (ability === 92 && (flags & MOVE_FLAG_SHEER_FORCE)) power = scale(power, 13, 10);
  if (typeBoost) power = scale(power, input.old_ate_boost === 1 ? 13 : 12, 10);
  if (ability === 127 && (flags & MOVE_FLAG_PULSE)) power = scale(power, 15, 10);
  if (ability === 129 && (flags & MOVE_FLAG_BITE)) power = scale(power, 15, 10);
  if (ability === 128 && (flags & MOVE_FLAG_CONTACT)) power = scale(power, 13, 10);
  if (ability === 236 && effectiveness > 0) power = scale(power, 125, 100);
  if (ability === 230 && input.stakeout_active === 1) power *= 2;
  if ((ability === 174 || ability === 162) && type === 8) power = scale(power, 15, 10);
  if (ability === 177 && type === 11) power *= 2;
  if (ability === 125 && input.defender_already_moved === 1) power = scale(power, 13, 10);
  if (ability === 246 && (flags & MOVE_FLAG_SOUND)) power = scale(power, 13, 10);
  if (ability === 72 && type === 13) power = scale(power, 15, 10);
  if (ability === 73 && type === 16) power = scale(power, 15, 10);

  if (input.battery === 1 && !physical) power = scale(power, 13, 10);
  if (input.steely_spirit === 1 && type === 8) power = scale(power, 15, 10);
  if (input.power_spot === 1) power = scale(power, 13, 10);

  if ((item === HOLD_EFFECT_MUSCLE_BAND && physical) || (item === HOLD_EFFECT_WISE_GLASSES && !physical)) {
    power = scale(power, 11, 10);
  } else if ((item === HOLD_EFFECT_TYPE_BOOST || item === HOLD_EFFECT_PLATE) && type === itemParam) {
    power = scale(power, 12, 10);
  } else if (item === HOLD_EFFECT_SOUL_DEW && input.attacker_species_item_active === 1 &&
             (type === 14 || type === 16)) {
    power = scale(power, 12, 10);
  } else if (item === HOLD_EFFECT_GEM && type === itemParam) {
    power = scale(power, input.old_gem_boost === 1 ? 15 : 13, 10);
  } else if (item === HOLD_EFFECT_METRONOME) {
    power = scale(power, 100 + input.attacker_metronome_percent, 100);
  } else if (item === HOLD_EFFECT_LIFE_ORB) {
    power = scale(power, 13, 10);
  }

  if (input.attacker_grounded === 1 &&
      ((terrain === TERRAIN_ELECTRIC && type === 13) || (terrain === TERRAIN_GRASSY && type === 12) ||
       (terrain === TERRAIN_PSYCHIC && type === 14))) power = scale(power, 13, 10);
  if ((terrain === TERRAIN_GRASSY && kind === MOVE_KIND.EARTHQUAKE) ||
      (terrain === TERRAIN_MISTY && input.defender_grounded === 1 && type === 16)) {
    power = Math.floor(power / 2);
  }

  // Step 2: Stat pass (cfru/src/damage_calc.c:2644-2979).
  let attack = kind === MOVE_KIND.BODY_PRESS ? input.attacker_defense
    : kind === MOVE_KIND.FOUL_PLAY ? input.defender_attack : input.attack;
  let spAttack = input.sp_attack;
  let { defense, sp_defense: spDefense } = input;

  if (ability === 37 || ability === 259) attack *= 2;
  if (ability === 55 || (ability === 62 && input.attacker_status !== 0) || ability === 215) {
    attack = scale(attack, 15, 10);
  }
  if (ability === 96 && weather === WEATHER_SUN) spAttack = scale(spAttack, 15, 10);
  if (ability === 145 && input.slow_start_active === 1) attack = Math.floor(attack / 2);
  if (ability === 144 && input.attacker_hp <= Math.floor(input.attacker_max_hp / 2)) {
    attack = Math.floor(attack / 2);
    spAttack = Math.floor(spAttack / 2);
  }
  if (ability === 18 && input.flash_fire_active === 1 && type === 10) spAttack = scale(spAttack, 15, 10);
  if (input.attacker_pinch_active === 1 && PINCH_ABILITIES[ability] === type) {
    attack = scale(attack, 15, 10);
    spAttack = scale(spAttack, 15, 10);
  }

  if (defenderAbility === 63 && input.defender_status !== 0) defense = scale(defense, 15, 10);
  if (defenderAbility === 186 && terrain === TERRAIN_GRASSY) defense = scale(defense, 15, 10);
  if (defenderAbility === 47 && (type === 10 || type === 15)) {
    attack = Math.floor(attack / 2);
    spAttack = Math.floor(spAttack / 2);
  }
  if (defenderAbility === 148) defense *= 2;
  if (defenderAbility === 208 && !(flags & MOVE_FLAG_CONTACT)) {
    attack = scale(attack, 75, 100);
    spAttack = scale(spAttack, 75, 100);
  }

  if (item === HOLD_EFFECT_CHOICE && itemParam === 0) attack = scale(attack, 15, 10);
  if (item === HOLD_EFFECT_CHOICE && itemParam === 1) spAttack = scale(spAttack, 15, 10);
  if (input.attacker_species_item_active === 1) {
    if (item === HOLD_EFFECT_THICK_CLUB || item === HOLD_EFFECT_LIGHT_BALL) attack *= 2;
    if (item === HOLD_EFFECT_DEEP_SEA_TOOTH || item === HOLD_EFFECT_LIGHT_BALL) spAttack *= 2;
  }
  if (defenderItem === HOLD_EFFECT_DEEP_SEA_SCALE && input.defender_species_item_active === 1) spDefense *= 2;
  if (defenderItem === HOLD_EFFECT_EVIOLITE && input.defender_can_evolve === 1) {
    defense = scale(defense, 15, 10);
    spDefense = scale(spDefense, 15, 10);
  }
  if (defenderItem === HOLD_EFFECT_ASSAULT_VEST) spDefense = scale(spDefense, 15, 10);

  const defenderIs = wanted => input.defender_type_1 === wanted || input.defender_type_2 === wanted;
  if (weather === WEATHER_SAND && defenderIs(5)) spDefense = scale(spDefense, 15, 10);
  if (weather === WEATHER_SNOW && defenderIs(15)) defense = scale(defense, 15, 10);

  // Psyshock keeps its special category but aims at Defense.
  const targetsDefense = physical || kind === MOVE_KIND.HITS_DEFENSE;
  let offenseStage = !physical ? input.sp_attack_stage
    : kind === MOVE_KIND.BODY_PRESS ? input.attacker_defense_stage
      : kind === MOVE_KIND.FOUL_PLAY ? input.defender_attack_stage : input.attack_stage;
  let defenseStage = targetsDefense ? input.defense_stage : input.sp_defense_stage;
  if (critical) {
    offenseStage = Math.max(6, offenseStage);
    defenseStage = Math.min(6, defenseStage);
  }
  if (defenderAbility === 141) offenseStage = 6; // Unaware
  if (ability === 141 || kind === MOVE_KIND.IGNORES_DEFENSE_STAGES) defenseStage = 6;
  const offense = staged(physical ? attack : spAttack, offenseStage);
  const resistance = Math.max(1, staged(targetsDefense ? defense : spDefense, defenseStage));

  // Step 3: Core damage & post-base integer modifiers (cfru/src/damage_calc.c:2981-3255).
  // Every division below truncates at its own pipeline boundary.
  const product = (Math.floor(input.level * 2 / 5) + 2) * power * offense;
  if (product > 0xFFFFFFFF) throw new RangeError('Operands overflow the CFRU 32-bit damage product');

  function strikeRolls(firstStrike, parentalSecond) {
    if (SET_DAMAGE_KINDS.includes(kind)) {
      return Array(16).fill(kind === MOVE_KIND.FIXED_DAMAGE ? input.fixed_damage
        : kind === MOVE_KIND.LEVEL_DAMAGE ? input.level
          : Math.max(1, Math.floor(input.defender_hp / 2)));
    }
    let damage = Math.floor(Math.floor(product / resistance) / 50) + 2;
    if (kind === MOVE_KIND.KNOCK_OFF && input.defender_item_removable === 1) damage = scale(damage, 15, 10);
    if (kind === MOVE_KIND.SOLAR_BEAM && weather !== WEATHER_NONE && weather !== WEATHER_SUN) {
      damage = Math.floor(damage / 2);
    }
    if (input.helping_hand === 1) damage = scale(damage, 15, 10);
    if ((weather === WEATHER_RAIN && type === 11) || (weather === WEATHER_SUN && type === 10)) {
      damage = scale(damage, 15, 10);
    } else if ((weather === WEATHER_RAIN && type === 10) || (weather === WEATHER_SUN && type === 11)) {
      damage = Math.floor(damage / 2);
    }
    if (ability === 99 && effectiveness < 0) damage *= 2;
    if (ability === 85 && critical) damage = scale(damage, 15, 10);
    if (item === HOLD_EFFECT_EXPERT_BELT && effectiveness > 0) damage = scale(damage, 12, 10);

    if (defenderAbility === 98 && type === 10) damage = scale(damage, 125, 100);
    if ((defenderAbility === 101 || defenderAbility === 166 || defenderAbility === 261) && effectiveness > 0) {
      damage = scale(damage, 75, 100);
    }
    if ((defenderAbility === 97 || defenderAbility === 177) && type === 10) damage = Math.floor(damage / 2);
    if (firstStrike && FULL_HP_HALVE_ABILITIES.includes(defenderAbility) && input.defender_full_hp === 1) {
      damage = Math.floor(damage / 2);
    }
    if (defenderAbility === 161) {
      // CFRU damage_calc.c:3159-3167 doubles for Fire FIRST, then halves for contact.
      if (type === 10) damage *= 2;
      if (flags & MOVE_FLAG_CONTACT) damage = Math.floor(damage / 2);
    }
    if (defenderAbility === 246 && (flags & MOVE_FLAG_SOUND)) damage = Math.floor(damage / 2);
    if (defenderAbility === 248 && !physical) damage = Math.floor(damage / 2);

    if (friendGuard) damage = scale(damage, 75, 100);
    // The first strike eats the berry. Unnerve (192) prevents that; Ripen (249) doubles it.
    if (firstStrike && defenderItem === HOLD_EFFECT_RESIST_BERRY && ability !== 192 &&
        input.defender_item_param === type && (effectiveness > 0 || type === 0)) {
      damage = Math.floor(damage / (defenderAbility === 249 ? 3 : 2));
    }

    if (!critical && kind !== MOVE_KIND.BREAKS_SCREENS && ability !== 102 && // Infiltrator
        (input.screens & (physical ? 1 : 2))) {
      damage = doubles && input.defender_side_count === 2 ? scale(damage, 2, 3) : Math.floor(damage / 2);
    }
    if (physical && input.attacker_status === STATUS_BURN && ability !== 62 && kind !== MOVE_KIND.FACADE) {
      damage = Math.floor(damage / 2);
    } else if (!physical && input.attacker_status === STATUS_FROSTBITE) {
      damage = Math.floor(damage / 2);
    }
    if (parentalSecond) damage = Math.floor(damage / 4);
    if (doubles && input.is_spread === 1 && input.target_count >= 2) damage = scale(damage, 75, 100);
    damage = Math.max(1, damage);

    // Step 4: Crit, STAB, sequential type modulation, and 85..100 random rolls.
    if (critical) damage = scale(damage, 15, 10);
    if (input.attacker_type_1 === type || input.attacker_type_2 === type) {
      damage = ability === 88 ? damage * 2 : scale(damage, 15, 10);
    }
    for (const multiplier of multipliers) damage = Math.max(1, scale(damage, multiplier, 10));
    return Array.from({ length: 16 }, (_, index) => Math.max(1, scale(damage, 85 + index, 100)));
  }

  const first = strikeRolls(true, false);
  if (input.parental_bond_active === 1) {
    const second = strikeRolls(false, true);
    hits.fill(2);
    return result(first.map((roll, index) => roll + second[index]));
  }
  const later = hits[1] > 1 ? strikeRolls(false, false) : [];
  return result(first.map((roll, index) => {
    const extraStrikes = hits[0] + Math.floor((hits[1] - hits[0]) * index / 15) - 1;
    return extraStrikes === 0 ? roll : roll + extraStrikes * later[index];
  }));
}

function calculateUnboundDamage(input, gameType = 'Singles') {
  return analyzeUnboundHit(input, gameType).rolls;
}

module.exports = {
  calculateUnboundDamage,
  analyzeUnboundHit,
  MOVE_KIND,
  WEATHER_HAIL,
  WEATHER_SNOW,
  TERRAIN_ELECTRIC,
  TERRAIN_GRASSY,
  TERRAIN_MISTY,
  TERRAIN_PSYCHIC,
  STATUS_POISON,
  STATUS_BURN,
  STATUS_FROSTBITE,
  STATUS_PARALYSIS,
  STATUS_TOXIC,
  HOLD_EFFECT_SOUL_DEW,
  HOLD_EFFECT_DEEP_SEA_TOOTH,
  HOLD_EFFECT_DEEP_SEA_SCALE,
  HOLD_EFFECT_LIGHT_BALL,
  HOLD_EFFECT_THICK_CLUB,
  HOLD_EFFECT_GEM,
  HOLD_EFFECT_RESIST_BERRY,
  HOLD_EFFECT_METRONOME,
  MOVE_FLAG_SHEER_FORCE,
  MOVE_FLAG_CONTACT,
  MOVE_FLAG_PUNCH,
  MOVE_FLAG_BITE,
  MOVE_FLAG_RECOIL,
  MOVE_FLAG_PULSE,
  MOVE_FLAG_SOUND,
  MOVE_FLAG_CHANGES_STATS,
  MOVE_FLAG_THAWS_USER,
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
