import { halfDown, halfUp, createHnsModifierAccumulator } from './hns-fixed-point';

const UQ4_12_ONE = 4096;
const UQ4_12_QUARTER = 1024;
const UQ4_12_HALF = 2048;
const UQ4_12_DOUBLES_SCREEN = 2732; // UQ_4_12(0.667)
const UQ4_12_THREE_QUARTERS = 3072;
const UQ4_12_MUSCLE_WISE = 4505;
const UQ4_12_PUNCHING_GLOVE = 4506;
const UQ4_12_ONE_POINT_TWO = 4915;
const UQ4_12_ONE_POINT_TWO_FIVE = 5120;
const UQ4_12_LIFE_ORB = 5324;
const UQ4_12_ONE_POINT_THREE = 5325;
const UQ4_12_AURA = 5448; // UQ_4_12(1.33)
const UQ4_12_ONE_POINT_THREE_THREE = 5461; // UQ_4_12(1.3333)
const UQ4_12_ONE_POINT_FIVE = 6144;
const UQ4_12_TWO = 8192;

// Modern 18-type chart (Gen 6+, upstream pokeemerald-expansion default):
// Fairy present; Steel does NOT resist Ghost or Dark.
// Each row lists [half, double, immune] defender types; all other pairs are 1.0x.
const MODERN_TYPE_CHART = Object.freeze({
  Normal:   [['Rock', 'Steel'], [], ['Ghost']],
  Fighting: [['Flying', 'Poison', 'Bug', 'Psychic', 'Fairy'], ['Normal', 'Rock', 'Steel', 'Ice', 'Dark'], ['Ghost']],
  Flying:   [['Rock', 'Steel', 'Electric'], ['Fighting', 'Bug', 'Grass'], []],
  Poison:   [['Poison', 'Ground', 'Rock', 'Ghost'], ['Grass', 'Fairy'], ['Steel']],
  Ground:   [['Bug', 'Grass'], ['Poison', 'Rock', 'Steel', 'Fire', 'Electric'], ['Flying']],
  Rock:     [['Fighting', 'Ground', 'Steel'], ['Flying', 'Bug', 'Fire', 'Ice'], []],
  Bug:      [['Fighting', 'Flying', 'Poison', 'Ghost', 'Steel', 'Fire', 'Fairy'], ['Grass', 'Psychic', 'Dark'], []],
  Ghost:    [['Dark'], ['Ghost', 'Psychic'], ['Normal']],
  Steel:    [['Steel', 'Fire', 'Water', 'Electric'], ['Rock', 'Ice', 'Fairy'], []],
  Fire:     [['Rock', 'Fire', 'Water', 'Dragon'], ['Bug', 'Steel', 'Grass', 'Ice'], []],
  Water:    [['Water', 'Grass', 'Dragon'], ['Ground', 'Rock', 'Fire'], []],
  Grass:    [['Flying', 'Poison', 'Bug', 'Steel', 'Fire', 'Grass', 'Dragon'], ['Ground', 'Rock', 'Water'], []],
  Electric: [['Grass', 'Electric', 'Dragon'], ['Flying', 'Water'], ['Ground']],
  Psychic:  [['Steel', 'Psychic'], ['Fighting', 'Poison'], ['Dark']],
  Ice:      [['Steel', 'Fire', 'Water', 'Ice'], ['Flying', 'Ground', 'Grass', 'Dragon'], []],
  Dragon:   [['Steel'], ['Dragon'], ['Fairy']],
  Dark:     [['Fighting', 'Dark', 'Fairy'], ['Ghost', 'Psychic'], []],
  Fairy:    [['Poison', 'Steel', 'Fire'], ['Fighting', 'Dragon', 'Dark'], []],
});

const VALID_WEATHERS = [
  'None', 'Rain', 'Sun', 'Sand', 'Snow', 'Hail', 'Harsh Sunlight', 'Heavy Rain', 'Strong Winds',
];
const VALID_TERRAINS = new Set(['None', 'Electric', 'Grassy', 'Misty', 'Psychic']);
// 'Adaptive' is R.O.W.E.'s split==3: the higher staged attacking stat decides the category.
const VALID_CATEGORIES = ['Physical', 'Special', 'Adaptive'];
const VALID_STATUSES = new Set([
  'None', 'Burn', 'Poison', 'Toxic', 'Paralysis', 'Sleep', 'Freeze', 'Frostbite',
]);
const PARADOX_STATS = new Set(['None', 'Attack', 'Defense', 'SpAttack', 'SpDefense', 'Speed']);

// Move mechanics that replace or read something other than the listed power/category/type.
// Each mechanic refuses the request unless every operand it reads was supplied.
const VALID_MOVE_EFFECTS = new Set([
  'None',
  // stat / defense selection
  'TargetDefense',      // Psyshock, Psystrike, Secret Sword
  'BodyPress', 'FoulPlay',
  'IgnoreTargetStages', // Sacred Sword, Darkest Lariat, Chip Away
  // item moves
  'KnockOff', 'Acrobatics',
  // variable base power
  'UserHpPower',        // Eruption, Water Spout
  'Flail',              // Flail, Reversal
  'Facade', 'Brine', 'Venoshock', 'Hex',
  'TargetWeight',       // Low Kick, Grass Knot
  'WeightRatio',        // Heavy Slam, Heat Crash
  'GyroBall', 'ElectroBall',
  'StoredPower',        // Stored Power, Power Trip
  'WeatherBall',
  'GrassyTerrainHalved', // Earthquake, Bulldoze, Magnitude
  // type chart
  'FreezeDry', 'FlyingPress',
  // fixed damage
  'LevelDamage',        // Seismic Toss, Night Shade
  'HalfTargetHp',       // Super Fang
  'DragonRage', 'SonicBoom',
]);
const FIXED_DAMAGE_EFFECTS = new Set(['LevelDamage', 'HalfTargetHp', 'DragonRage', 'SonicBoom']);
// The second Parental Bond strike sees state the first strike changed (item, HP); not modelled.
const PARENTAL_BOND_REFUSED_EFFECTS = new Set([...FIXED_DAMAGE_EFFECTS, 'KnockOff', 'Brine']);
const VALID_MULTI_HITS = new Set(['None', 'Two', 'TwoToFive']);

const PINCH_ABILITY_TYPES = Object.freeze({
  Blaze: 'Fire',
  Torrent: 'Water',
  Overgrow: 'Grass',
  Swarm: 'Bug',
});

const ATE_ABILITY_TYPES = Object.freeze({
  Pixilate: 'Fairy',
  Refrigerate: 'Ice',
  Aerilate: 'Flying',
  Galvanize: 'Electric',
});

const DEFENDER_IMMUNITY_ABILITY_TYPES = Object.freeze({
  Levitate: 'Ground',
  'Flash Fire': 'Fire',
  'Water Absorb': 'Water',
  'Storm Drain': 'Water',
  'Dry Skin': 'Water',
  'Volt Absorb': 'Electric',
  'Lightning Rod': 'Electric',
  'Motor Drive': 'Electric',
  'Sap Sipper': 'Grass',
  'Earth Eater': 'Ground',
  'Well-Baked Body': 'Fire',
});

// Defender abilities that block a whole move class; the request must state the class flag.
const DEFENDER_IMMUNITY_ABILITY_FLAGS = Object.freeze({
  Soundproof: 'isSound',
  Bulletproof: 'isBallistic',
  'Wind Rider': 'isWind',
  'Queenly Majesty': 'isPriority',
  Dazzling: 'isPriority',
  'Armor Tail': 'isPriority',
});

const MOLD_BREAKER_ABILITIES = new Set(['Mold Breaker', 'Teravolt', 'Turboblaze']);

// Modelled defender abilities with `.breakable = TRUE` upstream. Prism Armor, Shadow Shield,
// Protosynthesis/Quark Drive, and the Ruin field statuses are deliberately absent.
const BREAKABLE_DEFENDER_ABILITIES = new Set([
  ...Object.keys(DEFENDER_IMMUNITY_ABILITY_TYPES),
  ...Object.keys(DEFENDER_IMMUNITY_ABILITY_FLAGS),
  'Battle Armor', 'Shell Armor',
  'Thick Fat', 'Marvel Scale', 'Heatproof', 'Unaware', 'Filter', 'Solid Rock', 'Flower Gift',
  'Multiscale', 'Fur Coat', 'Grass Pelt', 'Aura Break', 'Water Bubble', 'Fluffy', 'Punk Rock',
  'Ice Scales', 'Purifying Salt',
]);

const RUIN_ABILITIES = ['Vessel of Ruin', 'Sword of Ruin', 'Tablets of Ruin', 'Beads of Ruin'];
// Abilities whose holder can be any active battler; Doubles requests list the other two's here.
const FIELD_WIDE_ABILITIES = new Set([
  ...RUIN_ABILITIES, 'Dark Aura', 'Fairy Aura', 'Aura Break', 'Cloud Nine', 'Air Lock',
]);

// Audited upstream as never reading or writing an operand of the hit itself (their weather,
// terrain, stage, status, and speed consequences arrive through the explicit operands).
const NEUTRAL_ABILITIES = [
  'Stench', 'Limber', 'Sand Veil', 'Static', 'Oblivious', 'Compound Eyes', 'Insomnia', 'Immunity',
  'Shield Dust', 'Own Tempo', 'Suction Cups', 'Shadow Tag', 'Effect Spore', 'Synchronize',
  'Clear Body', 'Natural Cure', 'Serene Grace', 'Illuminate', 'Poison Point', 'Inner Focus',
  'Magma Armor', 'Water Veil', 'Magnet Pull', 'Rain Dish', 'Pressure', 'Early Bird', 'Flame Body',
  'Run Away', 'Keen Eye', 'Hyper Cutter', 'Pickup', 'Cute Charm', 'Sticky Hold', 'Shed Skin',
  'Rock Head', 'Arena Trap', 'Vital Spirit', 'White Smoke', 'Tangled Feet', 'Snow Cloak',
  'Poison Heal', 'Hydration', 'Magic Guard', 'No Guard', 'Leaf Guard', 'Anticipation', 'Forewarn',
  'Ice Body', 'Honey Gather', 'Frisk', 'Bad Dreams', 'Contrary', 'Cursed Body', 'Healer',
  'Overcoat', 'Poison Touch', 'Regenerator', 'Big Pecks', 'Wonder Skin', 'Magic Bounce',
  'Prankster', 'Victory Star', 'Aroma Veil', 'Flower Veil', 'Sweet Veil', 'Gooey', 'Corrosion',
  'Full Metal Body', 'Pastel Veil', 'Good as Gold', 'Mycelium Might', 'Toxic Chain',
  'Thermal Exchange',
  'Drizzle', 'Drought', 'Sand Stream', 'Snow Warning',
  'Electric Surge', 'Psychic Surge', 'Misty Surge', 'Grassy Surge',
  'Intimidate', 'Speed Boost', 'Swift Swim', 'Chlorophyll', 'Sand Rush', 'Slush Rush',
  'Surge Surfer', 'Moxie', 'Beast Boost',
];

const TYPE_BOOST_ITEMS = Object.freeze({
  'Silk Scarf': 'Normal',
  'Black Belt': 'Fighting',
  'Sharp Beak': 'Flying',
  'Poison Barb': 'Poison',
  'Soft Sand': 'Ground',
  'Hard Stone': 'Rock',
  'Silver Powder': 'Bug',
  'Spell Tag': 'Ghost',
  'Metal Coat': 'Steel',
  Charcoal: 'Fire',
  'Mystic Water': 'Water',
  'Miracle Seed': 'Grass',
  Magnet: 'Electric',
  'Twisted Spoon': 'Psychic',
  'Never-Melt Ice': 'Ice',
  'Dragon Fang': 'Dragon',
  'Black Glasses': 'Dark',
  'Fairy Feather': 'Fairy',
  'Fist Plate': 'Fighting',
  'Sky Plate': 'Flying',
  'Toxic Plate': 'Poison',
  'Earth Plate': 'Ground',
  'Stone Plate': 'Rock',
  'Insect Plate': 'Bug',
  'Spooky Plate': 'Ghost',
  'Iron Plate': 'Steel',
  'Flame Plate': 'Fire',
  'Splash Plate': 'Water',
  'Meadow Plate': 'Grass',
  'Zap Plate': 'Electric',
  'Mind Plate': 'Psychic',
  'Icicle Plate': 'Ice',
  'Draco Plate': 'Dragon',
  'Dread Plate': 'Dark',
  'Pixie Plate': 'Fairy',
});

const RESIST_BERRY_TYPES = Object.freeze({
  'Chilan Berry': 'Normal',
  'Chople Berry': 'Fighting',
  'Coba Berry': 'Flying',
  'Kebia Berry': 'Poison',
  'Shuca Berry': 'Ground',
  'Charti Berry': 'Rock',
  'Tanga Berry': 'Bug',
  'Kasib Berry': 'Ghost',
  'Babiri Berry': 'Steel',
  'Occa Berry': 'Fire',
  'Passho Berry': 'Water',
  'Rindo Berry': 'Grass',
  'Wacan Berry': 'Electric',
  'Payapa Berry': 'Psychic',
  'Yache Berry': 'Ice',
  'Haban Berry': 'Dragon',
  'Colbur Berry': 'Dark',
  'Roseli Berry': 'Fairy',
});

const GEM_TYPES = Object.freeze(Object.fromEntries(
  Object.keys(MODERN_TYPE_CHART).map(type => [`${type} Gem`, type])
));

// Species-locked 1.2x base-power items; `attackerItemSpeciesMatch` states whether the holder is
// one of the item's species.
const SPECIES_POWER_ITEMS = Object.freeze({
  'Soul Dew': ['Psychic', 'Dragon'],
  'Adamant Orb': ['Steel', 'Dragon'],
  'Lustrous Orb': ['Water', 'Dragon'],
  'Griseous Orb': ['Ghost', 'Dragon'],
});
const ATTACKER_SPECIES_ITEMS = new Set([
  ...Object.keys(SPECIES_POWER_ITEMS), 'Light Ball', 'Thick Club', 'Deep Sea Tooth',
]);
// Whether these can be knocked off depends on the holder's species.
const KNOCK_OFF_REFUSED_ITEMS = new Set(['Griseous Orb', 'Booster Energy']);

const VALID_ABILITIES = new Set([
  'None',
  'Huge Power', 'Pure Power', 'Hustle', 'Guts',
  'Blaze', 'Torrent', 'Overgrow', 'Swarm',
  'Technician', 'Adaptability', 'Tough Claws', 'Iron Fist', 'Strong Jaw',
  'Sheer Force', 'Reckless', 'Sniper', 'Tinted Lens',
  'Thick Fat', 'Filter', 'Solid Rock', 'Multiscale', 'Fur Coat',
  'Sand Force', 'Solar Power',
  ...Object.keys(DEFENDER_IMMUNITY_ABILITY_TYPES),
  ...Object.keys(DEFENDER_IMMUNITY_ABILITY_FLAGS),
  ...Object.keys(ATE_ABILITY_TYPES), 'Normalize', 'Liquid Voice',
  ...MOLD_BREAKER_ABILITIES,
  ...FIELD_WIDE_ABILITIES,
  'Unaware', 'Scrappy', "Mind's Eye", 'Infiltrator', 'Long Reach', 'Skill Link', 'Parental Bond',
  'Battle Armor', 'Shell Armor', 'Unnerve', 'Ripen', 'Comatose',
  'Ice Scales', 'Fluffy', 'Punk Rock', 'Heatproof', 'Purifying Salt', 'Prism Armor',
  'Shadow Shield', 'Marvel Scale', 'Grass Pelt', 'Flower Gift',
  'Gorilla Tactics', 'Analytic', 'Defeatist', 'Slow Start', 'Water Bubble', 'Steelworker',
  'Steely Spirit', 'Transistor', "Dragon's Maw", 'Rocky Payload', 'Sharpness', 'Mega Launcher',
  'Supreme Overlord', 'Protosynthesis', 'Quark Drive', 'Orichalcum Pulse', 'Hadron Engine',
  'Stakeout', 'Neuroforce', 'Toxic Boost', 'Flare Boost',
  // Partner-only effects: neutral for the holder's own hit.
  'Friend Guard', 'Battery', 'Power Spot',
  ...NEUTRAL_ABILITIES,
]);

const VALID_ITEMS = new Set([
  'None',
  'Choice Band', 'Choice Specs', 'Life Orb', 'Muscle Band', 'Wise Glasses',
  'Expert Belt', 'Eviolite', 'Assault Vest',
  'Punching Glove', 'Loaded Dice', 'Booster Energy', 'Deep Sea Scale', 'Air Balloon', 'Iron Ball',
  ...ATTACKER_SPECIES_ITEMS,
  ...Object.keys(TYPE_BOOST_ITEMS),
  ...Object.keys(RESIST_BERRY_TYPES),
  ...Object.keys(GEM_TYPES),
]);

const EXPANSION_REQUIRED_FIELDS = [
  'level', 'power', 'category', 'moveType',
  'attack', 'spAttack', 'defense', 'spDefense',
  'attackStage', 'spAttackStage', 'defenseStage', 'spDefenseStage',
  'attackerTypes', 'defenderTypes',
  'attackerBurned', 'weather', 'isReflect', 'isLightScreen', 'isCrit',
];

// Doubles requests must state every one of these; Singles requests must state none of them.
const DOUBLES_FIELDS = [
  'isSpread', 'targetCount',
  'helpingHand', 'friendGuard', 'battery', 'powerSpot', 'steelySpirit',
  'otherFieldAbilities',
];

const EXPANSION_OPTIONAL_FIELDS = [
  'attackerAbility', 'defenderAbility',
  'attackerItem', 'defenderItem',
  'attackerHp', 'attackerMaxHp', 'defenderHp',
  'defenderCanEvolve',
  'isContact', 'isPunch', 'isBite', 'isSheerForce', 'isRecoil',
  'isSound', 'isPulse', 'isSlicing', 'isBallistic', 'isWind', 'isPriority',
  'moveEffect', 'multiHit', 'ignoresTargetAbility',
  'terrain', 'attackerGrounded', 'defenderGrounded',
  'attackerStatus', 'defenderStatus',
  'attackerDefense', 'attackerDefenseStage',
  'defenderAttack', 'defenderAttackStage',
  // Effective speeds feed Gyro Ball / Electro Ball; unmodified gBattleMons speeds order the final modifiers.
  'attackerSpeed', 'defenderSpeed', 'attackerRawSpeed', 'defenderRawSpeed',
  'attackerWeight', 'defenderWeight',
  'attackerBoostCount',
  'attackerItemSpeciesMatch', 'defenderItemSpeciesMatch',
  'attackerParadoxStat', 'defenderParadoxStat',
  'flashFireActive', 'slowStartActive', 'attackerMovesLast', 'targetSwitchedIn', 'faintedAllies',
  'attackerIsCherrimSunshine', 'defenderIsCherrimSunshine',
  'thawsUser', 'isStateChanging',
  ...DOUBLES_FIELDS,
];

const EXPANSION_ALLOWED_FIELDS = new Set([
  ...EXPANSION_REQUIRED_FIELDS,
  ...EXPANSION_OPTIONAL_FIELDS,
]);

function isValidType(typeName) {
  return typeof typeName === 'string' && Object.prototype.hasOwnProperty.call(MODERN_TYPE_CHART, typeName);
}

function hasExactlyFields(value, ...fields) {
  if (!value || typeof value !== 'object' || Array.isArray(value)) return false;
  const keys = Reflect.ownKeys(value);
  return keys.length === fields.length && fields.every(field => keys.includes(field));
}

function hasValidExpansionFields(value) {
  if (!value || typeof value !== 'object' || Array.isArray(value)) return false;
  const keys = Reflect.ownKeys(value);
  for (const required of EXPANSION_REQUIRED_FIELDS) {
    if (!keys.includes(required)) return false;
  }
  for (const key of keys) {
    if (typeof key !== 'string' || !EXPANSION_ALLOWED_FIELDS.has(key)) return false;
  }
  return true;
}

function validateTypePair(types, fieldName) {
  if (!Array.isArray(types) || types.length < 1 || types.length > 2) {
    throw new RangeError(`Unsupported operand: ${fieldName}`);
  }
  for (const t of types) {
    if (!isValidType(t)) {
      throw new RangeError(`Unsupported operand: ${fieldName}`);
    }
  }
  return types.length === 2 && types[0] === types[1] ? [types[0]] : types;
}

function validateIntRange(value, low, high, fieldName) {
  if (!Number.isInteger(value) || value < low || value > high) {
    throw new RangeError(`Unsupported operand: ${fieldName}`);
  }
}

function validateBool(value, fieldName) {
  if (typeof value !== 'boolean') {
    throw new RangeError(`Unsupported operand: ${fieldName}`);
  }
}

function validateOptionalBool(value, fieldName) {
  if (value === undefined) return false;
  validateBool(value, fieldName);
  return value;
}

function validateOptionalEnum(value, allowedSet, fieldName) {
  if (value === undefined) return 'None';
  if (typeof value !== 'string' || !allowedSet.has(value)) {
    throw new RangeError(`Unsupported operand: ${fieldName}`);
  }
  return value;
}

function requireOperand(input, fieldName) {
  if (input[fieldName] === undefined) {
    throw new RangeError(`Unsupported operand: ${fieldName}`);
  }
  return input[fieldName];
}

function requireBool(input, fieldName) {
  const value = requireOperand(input, fieldName);
  validateBool(value, fieldName);
  return value;
}

/** A flag that defaults to false only while no active mechanic reads it. */
function readFlag(input, fieldName, isRead) {
  return isRead ? requireBool(input, fieldName) : validateOptionalBool(input[fieldName], fieldName);
}

function requireInt(input, low, high, fieldName) {
  const value = requireOperand(input, fieldName);
  validateIntRange(value, low, high, fieldName);
  return value;
}

function requireEnum(input, allowedSet, fieldName) {
  return validateOptionalEnum(requireOperand(input, fieldName), allowedSet, fieldName);
}

function applyStatStage(stat, stage) {
  const scaled = stage >= 0
    ? Math.floor((stat * (2 + stage)) / 2)
    : Math.floor((stat * 2) / (2 - stage));
  return Math.max(1, scaled);
}

function typeMatchup(moveType, defenderType) {
  const [half, double, immune] = MODERN_TYPE_CHART[moveType];
  if (immune.includes(defenderType)) return 0;
  if (half.includes(defenderType)) return 0.5;
  if (double.includes(defenderType)) return 2;
  return 1;
}

/** Doubles-only operands: all present in Doubles, all absent in Singles. */
function readDoublesOperands(input, isDoubles) {
  if (!isDoubles) {
    for (const field of DOUBLES_FIELDS) {
      if (input[field] !== undefined) throw new RangeError(`Unsupported operand: ${field}`);
    }
    return { spreadReduced: false, otherFieldAbilities: [] };
  }
  const missing = DOUBLES_FIELDS.filter(field => input[field] === undefined);
  if (missing.length > 0) {
    throw new RangeError(
      `Expansion Tier-B models Singles unless Doubles state is explicit; missing ${missing.join(', ')}`
    );
  }
  const isSpread = requireBool(input, 'isSpread');
  const targetCount = requireInt(input, 1, 3, 'targetCount');
  if (!isSpread && targetCount !== 1) throw new RangeError('Unsupported operand: targetCount');
  const { otherFieldAbilities } = input;
  if (!Array.isArray(otherFieldAbilities) || otherFieldAbilities.length > 2 ||
      !otherFieldAbilities.every(name => FIELD_WIDE_ABILITIES.has(name))) {
    throw new RangeError('Unsupported operand: otherFieldAbilities');
  }
  return {
    spreadReduced: isSpread && targetCount >= 2,
    helpingHand: requireBool(input, 'helpingHand'),
    friendGuard: requireBool(input, 'friendGuard'),
    battery: requireBool(input, 'battery'),
    powerSpot: requireBool(input, 'powerSpot'),
    steelySpirit: requireBool(input, 'steelySpirit'),
    otherFieldAbilities,
  };
}

/** GetDynamicMoveType, limited to the modelled type-changing mechanics. */
function resolveMoveType(input, moveEffect, attackerAbility, weather) {
  if (moveEffect === 'WeatherBall') {
    switch (weather) {
      case 'Rain': case 'Heavy Rain': return { moveType: 'Water', ateBoost: false };
      case 'Sun': case 'Harsh Sunlight': return { moveType: 'Fire', ateBoost: false };
      case 'Sand': return { moveType: 'Rock', ateBoost: false };
      case 'Snow': case 'Hail': return { moveType: 'Ice', ateBoost: false };
      default: return { moveType: input.moveType, ateBoost: false };
    }
  }
  if (attackerAbility === 'Liquid Voice' && requireBool(input, 'isSound')) {
    return { moveType: 'Water', ateBoost: false };
  }
  if (attackerAbility === 'Normalize') return { moveType: 'Normal', ateBoost: true };
  if (input.moveType === 'Normal' && ATE_ABILITY_TYPES[attackerAbility]) {
    return { moveType: ATE_ABILITY_TYPES[attackerAbility], ateBoost: true };
  }
  return { moveType: input.moveType, ateBoost: false };
}

/** CalcMoveBasePower: the integer power Technician and the modifier accumulator both read. */
function computeBasePower(input, moveEffect, ctx) {
  const { power } = input;
  switch (moveEffect) {
    case 'UserHpPower':
      requireOperand(input, 'attackerHp');
      return Math.max(1, Math.floor((input.attackerHp * power) / input.attackerMaxHp));
    case 'Flail': {
      requireOperand(input, 'attackerHp');
      const scaled = Math.max(1, Math.floor((input.attackerHp * 48) / input.attackerMaxHp));
      return [[1, 200], [4, 150], [9, 100], [16, 80], [32, 40], [48, 20]].find(([max]) => scaled <= max)[1];
    }
    case 'TargetWeight': {
      const weight = requireInt(input, 1, 65534, 'defenderWeight');
      const row = [[100, 20], [250, 40], [500, 60], [1000, 80], [2000, 100]].find(([max]) => weight < max);
      return row ? row[1] : 120;
    }
    case 'WeightRatio': {
      const ratio = Math.floor(requireInt(input, 1, 65534, 'attackerWeight') /
        requireInt(input, 1, 65534, 'defenderWeight'));
      return [40, 40, 60, 80, 100, 120][Math.min(ratio, 5)];
    }
    case 'GyroBall':
      return Math.min(150, Math.floor((25 * requireInt(input, 1, 65535, 'defenderSpeed')) /
        requireInt(input, 1, 65535, 'attackerSpeed')) + 1);
    case 'ElectroBall': {
      const ratio = Math.floor(requireInt(input, 1, 65535, 'attackerSpeed') /
        requireInt(input, 1, 65535, 'defenderSpeed'));
      return [40, 60, 80, 120, 150][Math.min(ratio, 4)];
    }
    case 'StoredPower':
      return power + 20 * requireInt(input, 0, 42, 'attackerBoostCount');
    case 'WeatherBall':
      return ctx.weather === 'None' ? power : power * 2;
    case 'Acrobatics': {
      requireOperand(input, 'attackerItem');
      const itemless = ctx.attackerItem === 'None' || GEM_TYPES[ctx.attackerItem] === ctx.moveType;
      return itemless ? power * 2 : power;
    }
    case 'Venoshock': {
      const status = requireEnum(input, VALID_STATUSES, 'defenderStatus');
      return status === 'Poison' || status === 'Toxic' ? power * 2 : power;
    }
    case 'Hex': {
      const status = requireEnum(input, VALID_STATUSES, 'defenderStatus');
      return status !== 'None' || ctx.defenderAbility === 'Comatose' ? power * 2 : power;
    }
    default:
      return power;
  }
}

/**
 * Every possible multi-strike total reduced to 16 ascending values: the endpoints are the exact
 * minimum and maximum totals and the interior values are the mid-sixteenth quantiles of the exact
 * distribution (independent rolls, upstream strike-count odds).
 */
function summarizeStrikeTotals(strikes, countWeights) {
  let totals = new Map([[0, 1]]);
  const combined = new Map();
  strikes.forEach((rolls, index) => {
    const next = new Map();
    for (const [sum, weight] of totals) {
      for (const roll of rolls) next.set(sum + roll, (next.get(sum + roll) || 0) + weight / 16);
    }
    totals = next;
    const countWeight = countWeights[index + 1] || 0;
    if (countWeight > 0) {
      for (const [sum, weight] of totals) {
        combined.set(sum, (combined.get(sum) || 0) + weight * countWeight);
      }
    }
  });
  const ordered = [...combined].sort((a, b) => a[0] - b[0]);
  const mass = ordered.reduce((total, [, weight]) => total + weight, 0);
  const result = [];
  let index = 0;
  let cumulative = ordered[0][1];
  for (let i = 0; i < 16; i++) {
    while (index < ordered.length - 1 && cumulative < (mass * (i + 0.5)) / 16) {
      cumulative += ordered[++index][1];
    }
    result.push(ordered[index][0]);
  }
  result[0] = ordered[0][0];
  result[15] = ordered[ordered.length - 1][0];
  return result;
}

/**
 * Upstream pokeemerald-expansion (modern Gen 8/9) UQ4.12 damage pipeline, Tier-B ESTIMATED.
 *
 * The 19 required operands describe an ordinary Singles hit. Every other mechanic is opt-in through
 * an explicit operand, and an ability, item, move effect, terrain, or Doubles request whose operands
 * are missing is refused rather than assumed neutral. The caller owns facts the engine cannot see
 * (for example a partner's Flower Gift): it must refuse those itself.
 */
function calculateExpansionTierBDamage(input, defenderMaxHP, isDoubles) {
  if (!hasValidExpansionFields(input)) {
    throw new TypeError('Expected valid Expansion Tier-B operand fields');
  }
  validateIntRange(input.level, 1, 100, 'level');
  validateIntRange(input.power, 1, 250, 'power');
  if (!VALID_CATEGORIES.includes(input.category)) {
    throw new RangeError('Unsupported operand: category');
  }
  if (!isValidType(input.moveType)) {
    throw new RangeError('Unsupported operand: moveType');
  }
  validateIntRange(input.attack, 1, 999, 'attack');
  validateIntRange(input.spAttack, 1, 999, 'spAttack');
  validateIntRange(input.defense, 1, 999, 'defense');
  validateIntRange(input.spDefense, 1, 999, 'spDefense');
  validateIntRange(input.attackStage, -6, 6, 'attackStage');
  validateIntRange(input.spAttackStage, -6, 6, 'spAttackStage');
  validateIntRange(input.defenseStage, -6, 6, 'defenseStage');
  validateIntRange(input.spDefenseStage, -6, 6, 'spDefenseStage');
  const attackerTypes = validateTypePair(input.attackerTypes, 'attackerTypes');
  const defenderTypes = validateTypePair(input.defenderTypes, 'defenderTypes');
  validateBool(input.attackerBurned, 'attackerBurned');
  if (!VALID_WEATHERS.includes(input.weather)) {
    throw new RangeError('Unsupported operand: weather');
  }
  validateBool(input.isReflect, 'isReflect');
  validateBool(input.isLightScreen, 'isLightScreen');
  validateBool(input.isCrit, 'isCrit');

  const doubles = readDoublesOperands(input, isDoubles);
  const attackerAbility = validateOptionalEnum(input.attackerAbility, VALID_ABILITIES, 'attackerAbility');
  const statedDefenderAbility = validateOptionalEnum(input.defenderAbility, VALID_ABILITIES, 'defenderAbility');
  const attackerItem = validateOptionalEnum(input.attackerItem, VALID_ITEMS, 'attackerItem');
  const defenderItem = validateOptionalEnum(input.defenderItem, VALID_ITEMS, 'defenderItem');
  const moveEffect = validateOptionalEnum(input.moveEffect, VALID_MOVE_EFFECTS, 'moveEffect');
  const multiHit = validateOptionalEnum(input.multiHit, VALID_MULTI_HITS, 'multiHit');
  const terrain = validateOptionalEnum(input.terrain, VALID_TERRAINS, 'terrain');

  const ignoresTargetAbility = validateOptionalBool(input.ignoresTargetAbility, 'ignoresTargetAbility');
  const abilityIgnored = (ignoresTargetAbility || MOLD_BREAKER_ABILITIES.has(attackerAbility)) &&
    BREAKABLE_DEFENDER_ABILITIES.has(statedDefenderAbility);
  const defenderAbility = abilityIgnored ? 'None' : statedDefenderAbility;

  const fieldAbilities = [attackerAbility, defenderAbility, ...doubles.otherFieldAbilities];
  const weather = fieldAbilities.includes('Cloud Nine') || fieldAbilities.includes('Air Lock')
    ? 'None' : input.weather;
  const isSun = weather === 'Sun' || weather === 'Harsh Sunlight';
  const isRain = weather === 'Rain' || weather === 'Heavy Rain';

  const isPunch = readFlag(input, 'isPunch', attackerAbility === 'Iron Fist' || attackerItem === 'Punching Glove');
  const isBite = readFlag(input, 'isBite', attackerAbility === 'Strong Jaw');
  const isSheerForce = readFlag(input, 'isSheerForce', attackerAbility === 'Sheer Force');
  const isRecoil = readFlag(input, 'isRecoil', attackerAbility === 'Reckless');
  const isContact = readFlag(input, 'isContact', attackerAbility === 'Tough Claws' || defenderAbility === 'Fluffy') &&
    attackerAbility !== 'Long Reach' && !(attackerItem === 'Punching Glove' && isPunch);
  for (const flag of ['isSound', 'isPulse', 'isSlicing', 'isBallistic', 'isWind', 'isPriority']) {
    validateOptionalBool(input[flag], flag);
  }

  // Non-volatile status. `attackerBurned` stays authoritative for the legacy operand set.
  if (attackerAbility === 'Guts' && !input.attackerBurned) requireOperand(input, 'attackerStatus');
  const statedAttackerStatus = input.attackerStatus === undefined
    ? (input.attackerBurned ? 'Burn' : 'None')
    : requireEnum(input, VALID_STATUSES, 'attackerStatus');
  if ((statedAttackerStatus === 'Burn') !== input.attackerBurned) {
    throw new RangeError('Unsupported operand: attackerStatus');
  }
  // CancelerThaw cures the user's Freeze or Frostbite before damage is calculated.
  const isIcy = statedAttackerStatus === 'Freeze' || statedAttackerStatus === 'Frostbite';
  const thawsUser = readFlag(input, 'thawsUser', isIcy);
  const attackerStatus = isIcy && thawsUser ? 'None' : statedAttackerStatus;
  if (input.defenderStatus !== undefined) requireEnum(input, VALID_STATUSES, 'defenderStatus');

  const hasAttackerHp = input.attackerHp !== undefined;
  const hasAttackerMaxHp = input.attackerMaxHp !== undefined;
  if (hasAttackerHp !== hasAttackerMaxHp) {
    throw new RangeError('Unsupported operand: attackerHp');
  }
  if (hasAttackerHp) {
    validateIntRange(input.attackerMaxHp, 1, 999, 'attackerMaxHp');
    validateIntRange(input.attackerHp, 1, input.attackerMaxHp, 'attackerHp');
  }
  if (input.defenderHp !== undefined) {
    validateIntRange(input.defenderHp, 1, defenderMaxHP, 'defenderHp');
  }
  const halvesAtFullHp = defenderAbility === 'Multiscale' || defenderAbility === 'Shadow Shield';
  if (halvesAtFullHp) requireOperand(input, 'defenderHp');

  let defenderCanEvolve = false;
  if (input.defenderCanEvolve !== undefined) {
    validateBool(input.defenderCanEvolve, 'defenderCanEvolve');
    defenderCanEvolve = input.defenderCanEvolve;
  } else if (defenderItem === 'Eviolite') {
    throw new RangeError('Unsupported operand: defenderCanEvolve');
  }

  for (const field of ['attackerSpeed', 'defenderSpeed', 'attackerRawSpeed', 'defenderRawSpeed']) {
    if (input[field] !== undefined) requireInt(input, 1, 65535, field);
  }
  const rawSpeedsStated = input.attackerRawSpeed !== undefined || input.defenderRawSpeed !== undefined;
  if (rawSpeedsStated) {
    requireOperand(input, 'attackerRawSpeed');
    requireOperand(input, 'defenderRawSpeed');
  }

  const { moveType, ateBoost } = resolveMoveType(input, moveEffect, attackerAbility, weather);
  // Flash Fire on an attacker using a Fire move depends on whether Flash Fire was previously
  // activated in battle; fail closed instead of assuming unboosted.
  const flashFireActive = validateOptionalBool(input.flashFireActive, 'flashFireActive');
  if (attackerAbility === 'Flash Fire' && moveType === 'Fire' && input.flashFireActive === undefined) {
    throw new RangeError('Unsupported operand: attackerAbility');
  }
  const pinchType = PINCH_ABILITY_TYPES[attackerAbility];
  if (pinchType === moveType || attackerAbility === 'Defeatist') requireOperand(input, 'attackerHp');

  // R.O.W.E. split==3 (GetCategoryBasedOnStats): staged raw Attack must beat staged raw Sp. Atk;
  // ability and item modifiers are not read, and a tie is Special.
  const isPhysical = input.category === 'Adaptive'
    ? applyStatStage(input.attack, input.attackStage) > applyStatStage(input.spAttack, input.spAttackStage)
    : input.category === 'Physical';

  const basePower = FIXED_DAMAGE_EFFECTS.has(moveEffect)
    ? input.power
    : computeBasePower(input, moveEffect, { weather, attackerItem, defenderAbility, moveType });
  const described = {
    movePower: basePower,
    moveType,
    moveCategory: isPhysical ? 'Physical' : 'Special',
  };
  const immune = { damage: Array(16).fill(0), effectiveness: 0, ...described };

  // Grounding. Terrain needs both operands stated; without terrain, Ground immunity still follows
  // from typing, ability, and item.
  let attackerGrounded;
  let defenderGrounded;
  if (terrain !== 'None') {
    attackerGrounded = requireBool(input, 'attackerGrounded');
    defenderGrounded = requireBool(input, 'defenderGrounded');
  } else {
    if (input.attackerGrounded !== undefined) requireBool(input, 'attackerGrounded');
    defenderGrounded = input.defenderGrounded === undefined
      ? defenderItem === 'Iron Ball' ||
        !(defenderTypes.includes('Flying') || defenderAbility === 'Levitate' || defenderItem === 'Air Balloon')
      : requireBool(input, 'defenderGrounded');
  }
  // An ignored Levitate no longer lifts the target, so a stated "ungrounded" would be ambiguous.
  if (abilityIgnored && statedDefenderAbility === 'Levitate' && input.defenderGrounded === false &&
      !defenderTypes.includes('Flying') && defenderItem !== 'Air Balloon') {
    throw new RangeError('Unsupported operand: defenderGrounded');
  }

  // Type effectiveness
  const matchupAgainst = (attackType, defType) => {
    if (moveEffect === 'FreezeDry' && attackType === moveType && defType === 'Water') return 2;
    const matchup = typeMatchup(attackType, defType);
    if (matchup === 0 && defType === 'Ghost' &&
        (attackerAbility === 'Scrappy' || attackerAbility === "Mind's Eye")) return 1;
    if (matchup === 0 && attackType === 'Ground' && defenderGrounded) return 1;
    if (matchup > 1 && defType === 'Flying' && weather === 'Strong Winds') return 1;
    return matchup;
  };
  let effectiveness = 1;
  for (const attackType of moveEffect === 'FlyingPress' ? [moveType, 'Flying'] : [moveType]) {
    for (const defType of defenderTypes) effectiveness *= matchupAgainst(attackType, defType);
  }
  if (moveType === 'Ground' && !defenderGrounded) effectiveness = 0;
  // Iron Ball as a Flying target's only grounding (no other source is modelled) neutralises the
  // whole matchup, not just the Flying half.
  if (moveType === 'Ground' && defenderItem === 'Iron Ball' && defenderTypes.includes('Flying')) {
    effectiveness = 1;
  }

  // Ability, weather, and terrain blocks
  if (defenderAbility !== 'Levitate' && DEFENDER_IMMUNITY_ABILITY_TYPES[defenderAbility] === moveType) {
    effectiveness = 0;
  }
  const blockingFlag = DEFENDER_IMMUNITY_ABILITY_FLAGS[defenderAbility];
  if (blockingFlag && requireBool(input, blockingFlag)) effectiveness = 0;
  if (terrain === 'Psychic' && defenderGrounded && requireBool(input, 'isPriority')) effectiveness = 0;
  if ((weather === 'Harsh Sunlight' && moveType === 'Water') ||
      (weather === 'Heavy Rain' && moveType === 'Fire')) {
    effectiveness = 0;
  }
  const isCrit = input.isCrit && defenderAbility !== 'Battle Armor' && defenderAbility !== 'Shell Armor';

  if (FIXED_DAMAGE_EFFECTS.has(moveEffect)) {
    if (multiHit !== 'None') throw new RangeError('Unsupported operand: multiHit');
    if (attackerAbility === 'Parental Bond') throw new RangeError('Unsupported operand: attackerAbility');
    const amount = {
      LevelDamage: () => input.level,
      HalfTargetHp: () => Math.max(1, Math.floor(requireOperand(input, 'defenderHp') / 2)),
      DragonRage: () => 40,
      SonicBoom: () => 20,
    }[moveEffect]();
    return effectiveness === 0
      ? immune
      : { damage: Array(16).fill(amount), effectiveness: 1, ...described };
  }

  // ---- CalcMoveBasePowerAfterModifiers: half-up accumulator, half-down integer conversion ----
  const basePowerModifier = createHnsModifierAccumulator(halfUp);
  switch (moveEffect) {
    case 'Facade': {
      requireOperand(input, 'attackerStatus');
      if (['Burn', 'Poison', 'Toxic', 'Paralysis', 'Frostbite'].includes(attackerStatus)) {
        basePowerModifier.addHalfUp(UQ4_12_TWO);
      }
      break;
    }
    case 'Brine':
      if (requireOperand(input, 'defenderHp') <= Math.floor(defenderMaxHP / 2)) {
        basePowerModifier.addHalfUp(UQ4_12_TWO);
      }
      break;
    case 'GrassyTerrainHalved':
      if (terrain === 'Grassy') basePowerModifier.addHalfUp(UQ4_12_HALF);
      break;
    case 'KnockOff':
      requireOperand(input, 'defenderItem');
      if (KNOCK_OFF_REFUSED_ITEMS.has(defenderItem)) {
        throw new RangeError('Unsupported operand: defenderItem');
      }
      if (defenderItem !== 'None') basePowerModifier.addHalfUp(UQ4_12_ONE_POINT_FIVE);
      break;
    default:
      break;
  }
  if (doubles.helpingHand) basePowerModifier.addHalfUp(UQ4_12_ONE_POINT_FIVE);
  if (GEM_TYPES[attackerItem] === moveType) basePowerModifier.addHalfUp(UQ4_12_ONE_POINT_THREE);
  if (terrain === 'Misty' && defenderGrounded && moveType === 'Dragon') {
    basePowerModifier.addHalfUp(UQ4_12_HALF);
  }
  if (attackerGrounded && ((terrain === 'Grassy' && moveType === 'Grass') ||
      (terrain === 'Electric' && moveType === 'Electric') ||
      (terrain === 'Psychic' && moveType === 'Psychic'))) {
    basePowerModifier.addHalfUp(UQ4_12_ONE_POINT_THREE);
  }
  switch (attackerAbility) {
    case 'Reckless':
      if (isRecoil) basePowerModifier.addHalfUp(UQ4_12_ONE_POINT_TWO);
      break;
    case 'Technician':
      if (basePower <= 60) basePowerModifier.addHalfUp(UQ4_12_ONE_POINT_FIVE);
      break;
    case 'Sheer Force':
      if (isSheerForce) basePowerModifier.addHalfUp(UQ4_12_ONE_POINT_THREE);
      break;
    case 'Sand Force':
      if (weather === 'Sand' && (moveType === 'Ground' || moveType === 'Rock' || moveType === 'Steel')) {
        basePowerModifier.addHalfUp(UQ4_12_ONE_POINT_THREE);
      }
      break;
    case 'Tough Claws':
      if (isContact) basePowerModifier.addHalfUp(UQ4_12_ONE_POINT_THREE);
      break;
    case 'Iron Fist':
      if (isPunch) basePowerModifier.addHalfUp(UQ4_12_ONE_POINT_TWO);
      break;
    case 'Strong Jaw':
      if (isBite) basePowerModifier.addHalfUp(UQ4_12_ONE_POINT_FIVE);
      break;
    case 'Mega Launcher':
      if (requireBool(input, 'isPulse')) basePowerModifier.addHalfUp(UQ4_12_ONE_POINT_FIVE);
      break;
    case 'Sharpness':
      if (requireBool(input, 'isSlicing')) basePowerModifier.addHalfUp(UQ4_12_ONE_POINT_FIVE);
      break;
    case 'Punk Rock':
      if (requireBool(input, 'isSound')) basePowerModifier.addHalfUp(UQ4_12_ONE_POINT_THREE);
      break;
    case 'Analytic':
      if (requireBool(input, 'attackerMovesLast')) basePowerModifier.addHalfUp(UQ4_12_ONE_POINT_THREE);
      break;
    case 'Flare Boost':
      if (attackerStatus === 'Burn' && !isPhysical) basePowerModifier.addHalfUp(UQ4_12_ONE_POINT_FIVE);
      break;
    case 'Toxic Boost':
      requireOperand(input, 'attackerStatus');
      if ((attackerStatus === 'Poison' || attackerStatus === 'Toxic') && isPhysical) {
        basePowerModifier.addHalfUp(UQ4_12_ONE_POINT_FIVE);
      }
      break;
    case 'Water Bubble':
      if (moveType === 'Water') basePowerModifier.addHalfUp(UQ4_12_TWO);
      break;
    case 'Steelworker':
    case 'Steely Spirit':
      if (moveType === 'Steel') basePowerModifier.addHalfUp(UQ4_12_ONE_POINT_FIVE);
      break;
    case 'Supreme Overlord': {
      const fainted = requireInt(input, 0, 5, 'faintedAllies');
      basePowerModifier.addHalfUp(UQ4_12_ONE + Math.floor((UQ4_12_ONE * 10 * fainted + 50) / 100));
      break;
    }
    default:
      if (ateBoost) basePowerModifier.addHalfUp(UQ4_12_ONE_POINT_TWO);
      break;
  }
  if ((moveType === 'Dark' && fieldAbilities.includes('Dark Aura')) ||
      (moveType === 'Fairy' && fieldAbilities.includes('Fairy Aura'))) {
    basePowerModifier.addHalfUp(fieldAbilities.includes('Aura Break') ? UQ4_12_THREE_QUARTERS : UQ4_12_AURA);
  }
  if (doubles.battery && !isPhysical) basePowerModifier.addHalfUp(UQ4_12_ONE_POINT_THREE);
  if (doubles.powerSpot) basePowerModifier.addHalfUp(UQ4_12_ONE_POINT_THREE);
  if (doubles.steelySpirit && moveType === 'Steel') basePowerModifier.addHalfUp(UQ4_12_ONE_POINT_FIVE);
  if (moveType === 'Fire') {
    if (defenderAbility === 'Heatproof' || defenderAbility === 'Water Bubble') {
      basePowerModifier.addHalfUp(UQ4_12_HALF);
    } else if (defenderAbility === 'Dry Skin') {
      basePowerModifier.addHalfUp(UQ4_12_ONE_POINT_TWO_FIVE);
    }
  }
  const attackerItemMatches = ATTACKER_SPECIES_ITEMS.has(attackerItem) &&
    requireBool(input, 'attackerItemSpeciesMatch');
  if (attackerItem === 'Muscle Band' && isPhysical) {
    basePowerModifier.addHalfUp(UQ4_12_MUSCLE_WISE);
  } else if (attackerItem === 'Wise Glasses' && !isPhysical) {
    basePowerModifier.addHalfUp(UQ4_12_MUSCLE_WISE);
  } else if (attackerItem === 'Punching Glove' && isPunch) {
    basePowerModifier.addHalfUp(UQ4_12_PUNCHING_GLOVE);
  } else if (TYPE_BOOST_ITEMS[attackerItem] === moveType) {
    basePowerModifier.addHalfUp(UQ4_12_ONE_POINT_TWO);
  } else if (attackerItemMatches && (SPECIES_POWER_ITEMS[attackerItem] || []).includes(moveType)) {
    basePowerModifier.addHalfUp(UQ4_12_ONE_POINT_TWO);
  }
  const effectivePower = Math.max(1, basePowerModifier.apply(basePower));

  // ---- CalcAttackStat: attacker ability -> target ability -> Ruin -> attacker item ----
  let attackStat = isPhysical ? input.attack : input.spAttack;
  let offenseStage = isPhysical ? input.attackStage : input.spAttackStage;
  if (moveEffect === 'BodyPress') {
    attackStat = requireInt(input, 1, 999, 'attackerDefense');
    offenseStage = requireInt(input, -6, 6, 'attackerDefenseStage');
  } else if (moveEffect === 'FoulPlay') {
    attackStat = requireInt(input, 1, 999, 'defenderAttack');
    offenseStage = requireInt(input, -6, 6, 'defenderAttackStage');
  }
  if (isCrit && offenseStage < 0) offenseStage = 0;
  if (defenderAbility === 'Unaware') offenseStage = 0;
  const attackAfterStages = applyStatStage(attackStat, offenseStage);

  const attackModifier = createHnsModifierAccumulator(halfDown);
  switch (attackerAbility) {
    case 'Huge Power':
    case 'Pure Power':
      if (isPhysical) attackModifier.addHalfDown(UQ4_12_TWO);
      break;
    case 'Slow Start':
      if (requireBool(input, 'slowStartActive') && isPhysical) attackModifier.addHalfDown(UQ4_12_HALF);
      break;
    case 'Solar Power':
      if (isSun && !isPhysical) attackModifier.addHalfDown(UQ4_12_ONE_POINT_FIVE);
      break;
    case 'Defeatist':
      if (input.attackerHp <= Math.floor(input.attackerMaxHp / 2)) attackModifier.addHalfDown(UQ4_12_HALF);
      break;
    case 'Flash Fire':
      if (moveType === 'Fire' && flashFireActive) attackModifier.addHalfDown(UQ4_12_ONE_POINT_FIVE);
      break;
    case 'Hustle':
      if (isPhysical) attackModifier.addHalfDown(UQ4_12_ONE_POINT_FIVE);
      break;
    case 'Stakeout':
      if (requireBool(input, 'targetSwitchedIn')) attackModifier.addHalfDown(UQ4_12_TWO);
      break;
    case 'Guts':
      if (attackerStatus !== 'None' && isPhysical) attackModifier.addHalfDown(UQ4_12_ONE_POINT_FIVE);
      break;
    case 'Flower Gift':
      if (isSun && isPhysical && requireBool(input, 'attackerIsCherrimSunshine')) {
        attackModifier.addHalfDown(UQ4_12_ONE_POINT_FIVE);
      }
      break;
    case 'Transistor':
      if (moveType === 'Electric') attackModifier.addHalfUp(UQ4_12_ONE_POINT_THREE);
      break;
    case "Dragon's Maw":
      if (moveType === 'Dragon') attackModifier.addHalfUp(UQ4_12_ONE_POINT_FIVE);
      break;
    case 'Rocky Payload':
      if (moveType === 'Rock') attackModifier.addHalfUp(UQ4_12_ONE_POINT_FIVE);
      break;
    case 'Gorilla Tactics':
      if (isPhysical) attackModifier.addHalfUp(UQ4_12_ONE_POINT_FIVE);
      break;
    case 'Protosynthesis':
    case 'Quark Drive':
      if (requireEnum(input, PARADOX_STATS, 'attackerParadoxStat') === (isPhysical ? 'Attack' : 'SpAttack')) {
        attackModifier.addHalfUp(UQ4_12_ONE_POINT_THREE);
      }
      break;
    case 'Orichalcum Pulse':
      if (isSun && isPhysical) attackModifier.addHalfUp(UQ4_12_ONE_POINT_THREE_THREE);
      break;
    case 'Hadron Engine':
      if (terrain === 'Electric' && !isPhysical) attackModifier.addHalfUp(UQ4_12_ONE_POINT_THREE_THREE);
      break;
    default:
      if (pinchType === moveType && input.attackerHp <= Math.floor(input.attackerMaxHp / 3)) {
        attackModifier.addHalfDown(UQ4_12_ONE_POINT_FIVE);
      }
      break;
  }
  if ((defenderAbility === 'Thick Fat' && (moveType === 'Fire' || moveType === 'Ice')) ||
      (defenderAbility === 'Purifying Salt' && moveType === 'Ghost')) {
    attackModifier.addHalfDown(UQ4_12_HALF);
  }
  // Ruin auras never affect a holder of the same aura.
  const ruinedBy = (aura, sufferer) => sufferer !== aura && fieldAbilities.includes(aura);
  if (ruinedBy(isPhysical ? 'Tablets of Ruin' : 'Vessel of Ruin', attackerAbility)) {
    attackModifier.addHalfDown(UQ4_12_THREE_QUARTERS);
  }
  if ((attackerItem === 'Choice Band' && isPhysical) || (attackerItem === 'Choice Specs' && !isPhysical)) {
    attackModifier.addHalfDown(UQ4_12_ONE_POINT_FIVE);
  } else if (attackerItemMatches && (attackerItem === 'Light Ball' ||
      (attackerItem === 'Thick Club' && isPhysical) || (attackerItem === 'Deep Sea Tooth' && !isPhysical))) {
    attackModifier.addHalfDown(UQ4_12_TWO);
  }
  const offense = Math.max(1, attackModifier.apply(attackAfterStages));

  // ---- CalcDefenseStat: ability -> Ruin -> item -> weather ----
  const usesDefense = isPhysical || moveEffect === 'TargetDefense';
  let defenseStage = usesDefense ? input.defenseStage : input.spDefenseStage;
  if (isCrit && defenseStage > 0) defenseStage = 0;
  if (attackerAbility === 'Unaware' || moveEffect === 'IgnoreTargetStages') defenseStage = 0;
  const defenseAfterStages = applyStatStage(usesDefense ? input.defense : input.spDefense, defenseStage);

  const defenseModifier = createHnsModifierAccumulator(halfDown);
  switch (defenderAbility) {
    case 'Marvel Scale':
      if (requireEnum(input, VALID_STATUSES, 'defenderStatus') !== 'None' && usesDefense) {
        defenseModifier.addHalfDown(UQ4_12_ONE_POINT_FIVE);
      }
      break;
    case 'Fur Coat':
      if (usesDefense) defenseModifier.addHalfDown(UQ4_12_TWO);
      break;
    case 'Grass Pelt':
      if (terrain === 'Grassy' && usesDefense) defenseModifier.addHalfDown(UQ4_12_ONE_POINT_FIVE);
      break;
    case 'Flower Gift':
      if (isSun && !usesDefense && requireBool(input, 'defenderIsCherrimSunshine')) {
        defenseModifier.addHalfDown(UQ4_12_ONE_POINT_FIVE);
      }
      break;
    case 'Protosynthesis':
    case 'Quark Drive':
      // Upstream matches the move's category here, not the defending stat (Psyshock is Special).
      if (requireEnum(input, PARADOX_STATS, 'defenderParadoxStat') === (isPhysical ? 'Defense' : 'SpDefense')) {
        defenseModifier.addHalfUp(UQ4_12_ONE_POINT_THREE);
      }
      break;
    default:
      break;
  }
  if (ruinedBy(usesDefense ? 'Sword of Ruin' : 'Beads of Ruin', defenderAbility)) {
    defenseModifier.addHalfDown(UQ4_12_THREE_QUARTERS);
  }
  if (defenderItem === 'Assault Vest' && !usesDefense) {
    defenseModifier.addHalfDown(UQ4_12_ONE_POINT_FIVE);
  } else if (defenderItem === 'Eviolite' && defenderCanEvolve) {
    defenseModifier.addHalfDown(UQ4_12_ONE_POINT_FIVE);
  } else if (defenderItem === 'Deep Sea Scale' &&
      requireBool(input, 'defenderItemSpeciesMatch') && !usesDefense) {
    defenseModifier.addHalfDown(UQ4_12_TWO);
  }
  if ((weather === 'Sand' && !usesDefense && defenderTypes.includes('Rock')) ||
      (weather === 'Snow' && usesDefense && defenderTypes.includes('Ice'))) {
    defenseModifier.addHalfDown(UQ4_12_ONE_POINT_FIVE);
  }
  const defense = Math.max(1, defenseModifier.apply(defenseAfterStages));

  // ---- Strike count ----
  const hasParentalBond = attackerAbility === 'Parental Bond' && multiHit === 'None' && !doubles.spreadReduced;
  // Both strikes share one set of operands, so nothing the first strike does may change them:
  // a stat stage, a suppressed ability, or a status that toggles Marvel Scale.
  if (hasParentalBond && (requireBool(input, 'isStateChanging') || defenderAbility === 'Marvel Scale' ||
      PARENTAL_BOND_REFUSED_EFFECTS.has(moveEffect))) {
    throw new RangeError('Unsupported operand: attackerAbility');
  }
  if (multiHit !== 'None' && moveEffect === 'KnockOff') throw new RangeError('Unsupported operand: multiHit');
  let countWeights = { 1: 1 };
  if (multiHit === 'Two' || hasParentalBond) {
    countWeights = { 2: 1 };
  } else if (multiHit === 'TwoToFive') {
    requireOperand(input, 'attackerAbility');
    if (attackerAbility === 'Skill Link') countWeights = { 5: 1 };
    else if (requireOperand(input, 'attackerItem') === 'Loaded Dice') countWeights = { 4: 0.5, 5: 0.5 };
    else countWeights = { 2: 0.35, 3: 0.35, 4: 0.15, 5: 0.15 };
  }

  if (effectiveness === 0) return immune;

  // Defender-side modifiers that only the first strike can meet: full HP and an uneaten berry.
  const fluffyModifier = () => {
    const modifier = createHnsModifierAccumulator(halfDown);
    if (moveType === 'Fire') modifier.addHalfDown(UQ4_12_TWO);
    if (isContact) modifier.addHalfDown(UQ4_12_HALF);
    return modifier.value();
  };
  const attackerAbilityModifier = () => {
    if (attackerAbility === 'Neuroforce' && effectiveness > 1) return UQ4_12_ONE_POINT_TWO_FIVE;
    if (attackerAbility === 'Sniper' && isCrit) return UQ4_12_ONE_POINT_FIVE;
    if (attackerAbility === 'Tinted Lens' && effectiveness < 1) return UQ4_12_TWO;
    return UQ4_12_ONE;
  };
  const defenderAbilityModifier = strikeIndex => {
    switch (defenderAbility) {
      case 'Multiscale':
      case 'Shadow Shield':
        return strikeIndex === 0 && input.defenderHp === defenderMaxHP ? UQ4_12_HALF : UQ4_12_ONE;
      case 'Filter':
      case 'Solid Rock':
      case 'Prism Armor':
        return effectiveness > 1 ? UQ4_12_THREE_QUARTERS : UQ4_12_ONE;
      case 'Fluffy':
        return fluffyModifier();
      case 'Punk Rock':
        return requireBool(input, 'isSound') ? UQ4_12_HALF : UQ4_12_ONE;
      case 'Ice Scales':
        return isPhysical ? UQ4_12_ONE : UQ4_12_HALF;
      default:
        return UQ4_12_ONE;
    }
  };
  const attackerItemModifier = () => {
    if (attackerItem === 'Life Orb') return UQ4_12_LIFE_ORB;
    if (attackerItem === 'Expert Belt' && effectiveness > 1) return UQ4_12_ONE_POINT_TWO;
    return UQ4_12_ONE;
  };
  const defenderItemModifier = strikeIndex => {
    if (strikeIndex === 0 && RESIST_BERRY_TYPES[defenderItem] === moveType &&
        attackerAbility !== 'Unnerve' && (moveType === 'Normal' || effectiveness > 1)) {
      return defenderAbility === 'Ripen' ? UQ4_12_QUARTER : UQ4_12_HALF;
    }
    return UQ4_12_ONE;
  };
  const isScreened = !isCrit && attackerAbility !== 'Infiltrator' &&
    (isPhysical ? input.isReflect : input.isLightScreen);
  // GetOtherModifiers: the slower battler's modifiers apply last, by unmodified speed.
  const orderedFinalModifier = (strikeIndex, defenderFirst) => {
    const accumulator = createHnsModifierAccumulator(halfDown);
    if (isScreened) accumulator.addHalfDown(isDoubles ? UQ4_12_DOUBLES_SCREEN : UQ4_12_HALF);
    const friendGuardModifier = doubles.friendGuard ? UQ4_12_THREE_QUARTERS : UQ4_12_ONE;
    const ordered = defenderFirst
      ? [defenderAbilityModifier(strikeIndex), friendGuardModifier, attackerAbilityModifier(),
        defenderItemModifier(strikeIndex), attackerItemModifier()]
      : [attackerAbilityModifier(), defenderAbilityModifier(strikeIndex), friendGuardModifier,
        attackerItemModifier(), defenderItemModifier(strikeIndex)];
    for (const modifier of ordered) accumulator.addHalfDown(modifier);
    return accumulator.value();
  };
  const finalModifier = strikeIndex => {
    if (rawSpeedsStated) {
      return orderedFinalModifier(strikeIndex, input.attackerRawSpeed < input.defenderRawSpeed);
    }
    // UQ4.12 products are not associative: without speeds, only an order-independent one is exact.
    const modifier = orderedFinalModifier(strikeIndex, false);
    if (modifier !== orderedFinalModifier(strikeIndex, true)) requireOperand(input, 'attackerRawSpeed');
    return modifier;
  };
  const isStatusHalved = moveEffect !== 'Facade' && (isPhysical
    ? attackerStatus === 'Burn' && attackerAbility !== 'Guts'
    : attackerStatus === 'Frostbite');

  // ---- DoMoveDamageCalcVars for one strike ----
  const strikeRolls = strikeIndex => {
    let dmg = Math.floor(Math.floor((Math.floor((2 * input.level) / 5) + 2) * effectivePower * offense / defense) / 50) + 2;
    if (doubles.spreadReduced) dmg = halfDown(UQ4_12_THREE_QUARTERS, dmg);
    if (hasParentalBond && strikeIndex === 1) dmg = halfDown(UQ4_12_QUARTER, dmg);
    if ((isRain && moveType === 'Water') || (isSun && moveType === 'Fire')) {
      dmg = halfDown(UQ4_12_ONE_POINT_FIVE, dmg);
    } else if ((isRain && moveType === 'Fire') || (isSun && moveType === 'Water')) {
      dmg = halfDown(UQ4_12_HALF, dmg);
    }
    if (isCrit) dmg = halfDown(UQ4_12_ONE_POINT_FIVE, dmg);

    const postRollStages = [];
    if (attackerTypes.includes(moveType)) {
      postRollStages.push(attackerAbility === 'Adaptability' ? UQ4_12_TWO : UQ4_12_ONE_POINT_FIVE);
    }
    postRollStages.push(Math.round(effectiveness * UQ4_12_ONE));
    if (isStatusHalved) postRollStages.push(UQ4_12_HALF);
    postRollStages.push(finalModifier(strikeIndex));

    const damage = [];
    for (let r = 85; r <= 100; r++) {
      let x = Math.floor((dmg * r) / 100);
      for (const modifier of postRollStages) {
        x = halfDown(modifier, x);
      }
      damage.push(Math.max(1, x));
    }
    return damage;
  };

  const maxStrikes = Math.max(...Object.keys(countWeights).map(Number));
  if (maxStrikes === 1) return { damage: strikeRolls(0), effectiveness, ...described };
  const strikes = Array.from({ length: maxStrikes }, (_, index) => strikeRolls(index));
  return { damage: summarizeStrikeTotals(strikes, countWeights), effectiveness, ...described };
}

function calculateExpansionTierBRequest(input) {
  const { typeSystem, field, expansion, display } = input;
  if (!hasExactlyFields(input, 'typeSystem', 'field', 'expansion', 'display') ||
      !hasExactlyFields(field, 'gameType') || !['Singles', 'Doubles'].includes(field.gameType)) {
    throw new TypeError('Expected an Expansion Tier-B Singles or Doubles request');
  }
  if (!hasExactlyFields(display, 'attackerName', 'defenderName', 'moveName', 'defenderMaxHP') ||
      !['attackerName', 'defenderName', 'moveName'].every(key =>
        typeof display[key] === 'string' && display[key].trim().length > 0) ||
      !Number.isInteger(display.defenderMaxHP) || display.defenderMaxHP < 1 || display.defenderMaxHP > 999) {
    throw new TypeError('Invalid Expansion Tier-B result metadata');
  }
  const { damage, effectiveness, movePower, moveType, moveCategory } =
    calculateExpansionTierBDamage(expansion, display.defenderMaxHP, field.gameType === 'Doubles');
  const minDamage = damage[0];
  const maxDamage = damage[15];
  return {
    ...display,
    success: true,
    typeSystem,
    damage,
    range: [minDamage, maxDamage],
    minDamage,
    maxDamage,
    effectiveness,
    movePower,
    moveType,
    moveCategory,
    desc: `${display.attackerName} ${display.moveName} vs. ${display.defenderName}: ` +
      `${minDamage}–${maxDamage} HP (${(100 * minDamage / display.defenderMaxHP).toFixed(1)}–` +
      `${(100 * maxDamage / display.defenderMaxHP).toFixed(1)}%)`,
  };
}

// Modular Expansion Tier-B addon layered on top of the frozen core calc_bundle.js.
// Delegates every non-expansion_tierb request untouched to the wrapped calculateDamage.
(function attachExpansionTierBAddon() {
  const host = globalThis.DualDexCalc;
  if (!host || typeof host.calculateDamage !== 'function') {
    throw new Error('DualDexCalc base bundle must be initialized before expansion_tierb_calc_bundle.js');
  }
  const baseCalculateDamage = host.calculateDamage;
  host.calculateDamage = function(inputJsonStr) {
    let parsed;
    try {
      parsed = typeof inputJsonStr === 'string' ? JSON.parse(inputJsonStr) : inputJsonStr;
    } catch (_) {
      return baseCalculateDamage.call(host, inputJsonStr);
    }
    if (parsed && parsed.typeSystem === 'expansion_tierb') {
      try {
        return JSON.stringify(calculateExpansionTierBRequest(parsed));
      } catch (e) {
        return JSON.stringify({ success: false, error: e && e.message ? e.message : String(e) });
      }
    }
    return baseCalculateDamage.call(host, inputJsonStr);
  };
})();
