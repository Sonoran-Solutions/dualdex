import { halfDown, halfUp, createHnsModifierAccumulator } from './hns-fixed-point';

const UQ4_12_ONE = 4096;
const UQ4_12_HALF = 2048;
const UQ4_12_THREE_QUARTERS = 3072;
const UQ4_12_MUSCLE_WISE = 4505;
const UQ4_12_ONE_POINT_TWO = 4915;
const UQ4_12_ONE_POINT_TWO_FIVE = 5120;
const UQ4_12_LIFE_ORB = 5324;
const UQ4_12_ONE_POINT_THREE = 5325;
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

const VALID_WEATHERS = ['None', 'Rain', 'Sun', 'Sand'];
const VALID_CATEGORIES = ['Physical', 'Special'];

const PINCH_ABILITY_TYPES = Object.freeze({
  Blaze: 'Fire',
  Torrent: 'Water',
  Overgrow: 'Grass',
  Swarm: 'Bug',
});

const DEFENDER_IMMUNITY_ABILITY_TYPES = Object.freeze({
  Levitate: 'Ground',
  'Flash Fire': 'Fire',
  'Water Absorb': 'Water',
  'Storm Drain': 'Water',
  'Dry Skin': 'Water',
  'Volt Absorb': 'Electric',
  'Lightning Rod': 'Electric',
  'Sap Sipper': 'Grass',
});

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
  'Pixie Plate': 'Fairy',
});

const VALID_ABILITIES = new Set([
  'None',
  'Huge Power', 'Pure Power', 'Hustle', 'Guts',
  'Blaze', 'Torrent', 'Overgrow', 'Swarm',
  'Technician', 'Adaptability', 'Tough Claws', 'Iron Fist', 'Strong Jaw',
  'Sheer Force', 'Reckless', 'Sniper', 'Tinted Lens',
  'Thick Fat', 'Filter', 'Solid Rock', 'Multiscale', 'Fur Coat',
  'Levitate', 'Flash Fire', 'Water Absorb', 'Volt Absorb', 'Sap Sipper',
  'Lightning Rod', 'Storm Drain', 'Dry Skin',
  'Sand Force', 'Solar Power',
]);

const VALID_ITEMS = new Set([
  'None',
  'Choice Band', 'Choice Specs', 'Life Orb', 'Muscle Band', 'Wise Glasses',
  'Expert Belt', 'Eviolite', 'Assault Vest',
  ...Object.keys(TYPE_BOOST_ITEMS),
]);

const EXPANSION_REQUIRED_FIELDS = [
  'level', 'power', 'category', 'moveType',
  'attack', 'spAttack', 'defense', 'spDefense',
  'attackStage', 'spAttackStage', 'defenseStage', 'spDefenseStage',
  'attackerTypes', 'defenderTypes',
  'attackerBurned', 'weather', 'isReflect', 'isLightScreen', 'isCrit',
];

const EXPANSION_OPTIONAL_FIELDS = [
  'attackerAbility', 'defenderAbility',
  'attackerItem', 'defenderItem',
  'attackerHp', 'attackerMaxHp', 'defenderHp',
  'defenderCanEvolve',
  'isContact', 'isPunch', 'isBite', 'isSheerForce', 'isRecoil',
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

/**
 * Upstream pokeemerald-expansion (modern Gen 8/9) ordinary-hit Singles UQ4.12 pipeline.
 * Tier-B ESTIMATED scope: Physical/Special split, modern 18-type chart, STAB, Sun/Rain/Sand,
 * Reflect/Light Screen (bypassed on crit), Burn (physical, bypassed by Guts), stat stages
 * (-6..+6, crit ignores negative offense / positive defense), crit (1.5x UQ4.12), core
 * offensive/defensive/immunity abilities, standard held items, and 16 rolls 85..100.
 */
function calculateExpansionTierBDamage(input, defenderMaxHP) {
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

  const attackerAbility = validateOptionalEnum(input.attackerAbility, VALID_ABILITIES, 'attackerAbility');
  const defenderAbility = validateOptionalEnum(input.defenderAbility, VALID_ABILITIES, 'defenderAbility');
  const attackerItem = validateOptionalEnum(input.attackerItem, VALID_ITEMS, 'attackerItem');
  const defenderItem = validateOptionalEnum(input.defenderItem, VALID_ITEMS, 'defenderItem');

  // Flash Fire on an attacker using a Fire move depends on whether Flash Fire was previously
  // activated in battle; fail closed instead of assuming unboosted.
  if (attackerAbility === 'Flash Fire' && input.moveType === 'Fire') {
    throw new RangeError('Unsupported operand: attackerAbility');
  }

  const isContact = validateOptionalBool(input.isContact, 'isContact');
  const isPunch = validateOptionalBool(input.isPunch, 'isPunch');
  const isBite = validateOptionalBool(input.isBite, 'isBite');
  const isSheerForce = validateOptionalBool(input.isSheerForce, 'isSheerForce');
  const isRecoil = validateOptionalBool(input.isRecoil, 'isRecoil');

  const hasAttackerHp = input.attackerHp !== undefined;
  const hasAttackerMaxHp = input.attackerMaxHp !== undefined;
  if (hasAttackerHp !== hasAttackerMaxHp) {
    throw new RangeError('Unsupported operand: attackerHp');
  }
  if (hasAttackerHp) {
    validateIntRange(input.attackerMaxHp, 1, 999, 'attackerMaxHp');
    validateIntRange(input.attackerHp, 1, input.attackerMaxHp, 'attackerHp');
  }
  const pinchType = PINCH_ABILITY_TYPES[attackerAbility];
  if (pinchType === input.moveType && !hasAttackerHp) {
    throw new RangeError('Unsupported operand: attackerHp');
  }

  const hasDefenderHp = input.defenderHp !== undefined;
  if (hasDefenderHp) {
    validateIntRange(input.defenderHp, 1, defenderMaxHP, 'defenderHp');
  }
  if (defenderAbility === 'Multiscale' && !hasDefenderHp) {
    throw new RangeError('Unsupported operand: defenderHp');
  }

  let defenderCanEvolve = false;
  if (input.defenderCanEvolve !== undefined) {
    validateBool(input.defenderCanEvolve, 'defenderCanEvolve');
    defenderCanEvolve = input.defenderCanEvolve;
  } else if (defenderItem === 'Eviolite') {
    throw new RangeError('Unsupported operand: defenderCanEvolve');
  }

  // Type effectiveness and defender ability immunities
  let effectiveness = 1;
  for (const defType of defenderTypes) {
    effectiveness *= typeMatchup(input.moveType, defType);
  }
  if (DEFENDER_IMMUNITY_ABILITY_TYPES[defenderAbility] === input.moveType) {
    effectiveness = 0;
  }
  if (effectiveness === 0) {
    return { damage: Array(16).fill(0), effectiveness: 0 };
  }

  const isPhysical = input.category === 'Physical';
  let offenseStage = isPhysical ? input.attackStage : input.spAttackStage;
  let defenseStage = isPhysical ? input.defenseStage : input.spDefenseStage;
  if (input.isCrit) {
    if (offenseStage < 0) offenseStage = 0;
    if (defenseStage > 0) defenseStage = 0;
  }

  const attackAfterStages = applyStatStage(isPhysical ? input.attack : input.spAttack, offenseStage);
  const defenseAfterStages = applyStatStage(isPhysical ? input.defense : input.spDefense, defenseStage);

  // CalcAttackStat (pokeemerald-expansion UQ4.12 half-down accumulator):
  // attacker abilities -> target ability (Thick Fat) -> attacker hold effect (Choice Band/Specs).
  const attackModifier = createHnsModifierAccumulator(halfDown);
  if (isPhysical && (attackerAbility === 'Huge Power' || attackerAbility === 'Pure Power')) {
    attackModifier.addHalfDown(UQ4_12_TWO);
  }
  if (attackerAbility === 'Guts' && isPhysical && input.attackerBurned) {
    attackModifier.addHalfDown(UQ4_12_ONE_POINT_FIVE);
  }
  if (attackerAbility === 'Hustle' && isPhysical) {
    attackModifier.addHalfDown(UQ4_12_ONE_POINT_FIVE);
  }
  if (attackerAbility === 'Solar Power' && !isPhysical && input.weather === 'Sun') {
    attackModifier.addHalfDown(UQ4_12_ONE_POINT_FIVE);
  }
  if (pinchType === input.moveType && input.attackerHp <= Math.floor(input.attackerMaxHp / 3)) {
    attackModifier.addHalfDown(UQ4_12_ONE_POINT_FIVE);
  }
  if (defenderAbility === 'Thick Fat' && (input.moveType === 'Fire' || input.moveType === 'Ice')) {
    attackModifier.addHalfDown(UQ4_12_HALF);
  }
  if (attackerItem === 'Choice Band' && isPhysical) {
    attackModifier.addHalfDown(UQ4_12_ONE_POINT_FIVE);
  }
  if (attackerItem === 'Choice Specs' && !isPhysical) {
    attackModifier.addHalfDown(UQ4_12_ONE_POINT_FIVE);
  }
  const offense = Math.max(1, attackModifier.apply(attackAfterStages));

  // CalcDefenseStat (pokeemerald-expansion):
  // Sandstorm Rock Sp.Def 1.5x -> defenseModifier accumulator (Fur Coat, Assault Vest, Eviolite).
  const defenseAfterWeather = (input.weather === 'Sand' && !isPhysical && defenderTypes.includes('Rock'))
    ? Math.max(1, halfDown(UQ4_12_ONE_POINT_FIVE, defenseAfterStages))
    : defenseAfterStages;
  const defenseModifier = createHnsModifierAccumulator(halfDown);
  if (defenderAbility === 'Fur Coat' && isPhysical) {
    defenseModifier.addHalfDown(UQ4_12_TWO);
  }
  if (defenderItem === 'Assault Vest' && !isPhysical) {
    defenseModifier.addHalfDown(UQ4_12_ONE_POINT_FIVE);
  }
  if (defenderItem === 'Eviolite' && defenderCanEvolve) {
    defenseModifier.addHalfDown(UQ4_12_ONE_POINT_FIVE);
  }
  const defense = Math.max(1, defenseModifier.apply(defenseAfterWeather));

  // CalcMoveBasePowerAfterModifiers (pokeemerald-expansion UQ4.12 half-up accumulator,
  // final integer conversion half-down):
  // attacker abilities -> defender ability (Dry Skin vs Fire) -> attacker hold effect.
  const basePowerModifier = createHnsModifierAccumulator(halfUp);
  switch (attackerAbility) {
    case 'Reckless':
      if (isRecoil) basePowerModifier.addHalfUp(UQ4_12_ONE_POINT_TWO);
      break;
    case 'Technician':
      if (input.power <= 60) basePowerModifier.addHalfUp(UQ4_12_ONE_POINT_FIVE);
      break;
    case 'Sheer Force':
      if (isSheerForce) basePowerModifier.addHalfUp(UQ4_12_ONE_POINT_THREE);
      break;
    case 'Sand Force':
      if (input.weather === 'Sand' && (input.moveType === 'Ground' || input.moveType === 'Rock' || input.moveType === 'Steel')) {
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
    default:
      break;
  }
  if (defenderAbility === 'Dry Skin' && input.moveType === 'Fire') {
    basePowerModifier.addHalfUp(UQ4_12_ONE_POINT_TWO_FIVE);
  }
  if (attackerItem === 'Muscle Band' && isPhysical) {
    basePowerModifier.addHalfUp(UQ4_12_MUSCLE_WISE);
  }
  if (attackerItem === 'Wise Glasses' && !isPhysical) {
    basePowerModifier.addHalfUp(UQ4_12_MUSCLE_WISE);
  }
  if (TYPE_BOOST_ITEMS[attackerItem] === input.moveType) {
    basePowerModifier.addHalfUp(UQ4_12_ONE_POINT_TWO);
  }
  const effectivePower = Math.max(1, basePowerModifier.apply(input.power));

  let dmg = Math.floor(Math.floor((Math.floor((2 * input.level) / 5) + 2) * effectivePower * offense / defense) / 50) + 2;

  // Weather damage modifier (UQ4.12 half-down)
  if (input.weather === 'Rain') {
    if (input.moveType === 'Water') dmg = halfDown(UQ4_12_ONE_POINT_FIVE, dmg);
    else if (input.moveType === 'Fire') dmg = halfDown(UQ4_12_HALF, dmg);
  } else if (input.weather === 'Sun') {
    if (input.moveType === 'Fire') dmg = halfDown(UQ4_12_ONE_POINT_FIVE, dmg);
    else if (input.moveType === 'Water') dmg = halfDown(UQ4_12_HALF, dmg);
  }

  // Modern Gen 8/9 critical hit modifier: 1.5x (UQ_4_12(1.5) = 6144)
  if (input.isCrit) {
    dmg = halfDown(UQ4_12_ONE_POINT_FIVE, dmg);
  }

  const hasStab = attackerTypes.includes(input.moveType);
  const stabMod = attackerAbility === 'Adaptability' ? UQ4_12_TWO : UQ4_12_ONE_POINT_FIVE;
  const isBurned = isPhysical && input.attackerBurned && attackerAbility !== 'Guts';

  // GetOtherModifiers (pokeemerald-expansion UQ4.12 half-down accumulator):
  // screens -> attacker ability -> defender ability -> attacker item.
  const otherFinalModifier = createHnsModifierAccumulator(halfDown);
  if (!input.isCrit) {
    if (isPhysical && input.isReflect) otherFinalModifier.addHalfDown(UQ4_12_HALF);
    if (!isPhysical && input.isLightScreen) otherFinalModifier.addHalfDown(UQ4_12_HALF);
  }
  if (attackerAbility === 'Sniper' && input.isCrit) {
    otherFinalModifier.addHalfDown(UQ4_12_ONE_POINT_FIVE);
  }
  if (attackerAbility === 'Tinted Lens' && effectiveness < 1) {
    otherFinalModifier.addHalfDown(UQ4_12_TWO);
  }
  if ((defenderAbility === 'Filter' || defenderAbility === 'Solid Rock') && effectiveness > 1) {
    otherFinalModifier.addHalfDown(UQ4_12_THREE_QUARTERS);
  }
  if (defenderAbility === 'Multiscale' && input.defenderHp === defenderMaxHP) {
    otherFinalModifier.addHalfDown(UQ4_12_HALF);
  }
  if (attackerItem === 'Life Orb') {
    otherFinalModifier.addHalfDown(UQ4_12_LIFE_ORB);
  } else if (attackerItem === 'Expert Belt' && effectiveness > 1) {
    otherFinalModifier.addHalfDown(UQ4_12_ONE_POINT_TWO);
  }
  const otherMod = otherFinalModifier.value();

  const postRollStages = [];
  if (hasStab) postRollStages.push(stabMod);
  if (effectiveness !== 1) postRollStages.push(Math.round(effectiveness * UQ4_12_ONE));
  if (isBurned) postRollStages.push(UQ4_12_HALF);
  if (otherMod !== UQ4_12_ONE) postRollStages.push(otherMod);

  const damage = [];
  for (let r = 85; r <= 100; r++) {
    let x = Math.floor((dmg * r) / 100);
    for (const modifier of postRollStages) {
      x = halfDown(modifier, x);
    }
    if (x < 1) x = 1;
    damage.push(x);
  }

  return { damage, effectiveness };
}

function calculateExpansionTierBRequest(input) {
  const { typeSystem, field, expansion, display } = input;
  if (!hasExactlyFields(input, 'typeSystem', 'field', 'expansion', 'display') ||
      !hasExactlyFields(field, 'gameType') || field.gameType !== 'Singles') {
    throw new TypeError('Expected an Expansion Tier-B Singles request');
  }
  if (!hasExactlyFields(display, 'attackerName', 'defenderName', 'moveName', 'defenderMaxHP') ||
      !['attackerName', 'defenderName', 'moveName'].every(key =>
        typeof display[key] === 'string' && display[key].trim().length > 0) ||
      !Number.isInteger(display.defenderMaxHP) || display.defenderMaxHP < 1 || display.defenderMaxHP > 999) {
    throw new TypeError('Invalid Expansion Tier-B result metadata');
  }
  const { damage, effectiveness } = calculateExpansionTierBDamage(expansion, display.defenderMaxHP);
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
    movePower: expansion.power,
    moveType: expansion.moveType,
    moveCategory: expansion.category,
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
