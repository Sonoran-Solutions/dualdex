import { calculate, Generations, Pokemon, Move, Field, Side } from '@smogon/calc';
import hnsStatusContract from '../hns-move-mechanics/hns_status_contract.json';
const hnsStatus = hnsStatusContract.statuses;
import hnsRepeatedStrikeContract from '../hns-move-mechanics/hns_repeated_strike_contract.json';
import hnsStrikeRoleStability from '../hns-move-mechanics/hns_strike_role_stability.json';
import hnsStrikeHoldEffectStability from '../hns-move-mechanics/hns_strike_hold_effect_stability.json';
import hnsMoveMetadata from '../hns-move-mechanics/hns_move_damage_metadata.json';
import hnsSpeedContract from '../hns-move-mechanics/hns_speed_contract.json';
import hnsGroupDDomains from '../hns-layout/group_d_domains.json';
import hnsSpeciesWeights from './hns_species_weights.json';
import hnsMoveNames from './hns_move_names.json';

// @smogon/calc compares field.gameType against the canonical capitalised
// strings ('Singles'/'Doubles'); its own Field default is 'Singles'. DualDex
// callers historically sent lowercase values ('singles'), which silently
// selected the doubles damage path: in Gen III a spread move such as Rock
// Slide then dealt half damage in a single battle (issue #29). Accept either
// spelling here and reject anything else instead of coercing it.
//
// A Map, not an object literal: object lookup also resolves inherited
// Object.prototype members, so `GAME_TYPES['__proto__']`, `['constructor']`,
// `['toString']`, ... returned objects/functions that passed a truthiness
// check and were handed to `new Field(...)` - silently selecting the doubles
// path instead of being rejected as unsupported.
const GAME_TYPES = new Map([
  ['singles', 'Singles'],
  ['Singles', 'Singles'],
  ['doubles', 'Doubles'],
  ['Doubles', 'Doubles']
]);

// Omitted / null / empty gameType means "not specified" and selects the
// singles default, matching the library. Any other value must name a
// supported battle format exactly; unknown values (including other casings
// such as 'SINGLES', inherited property names such as '__proto__', and
// non-strings) are an error, never a silent singles or doubles coercion.
function normalizeGameType(raw) {
  if (raw === undefined || raw === null) return 'Singles';
  if (typeof raw !== 'string') {
    throw new Error('field.gameType must be a string ("Singles" or "Doubles"), got ' + typeof raw);
  }
  if (raw.trim() === '') return 'Singles';
  const canonical = GAME_TYPES.get(raw);
  if (canonical === undefined) {
    throw new Error('Unsupported field.gameType ' + JSON.stringify(raw) + '; expected "Singles" or "Doubles"');
  }
  return canonical;
}

const VALID_TYPES = new Set([
  'Normal', 'Fighting', 'Flying', 'Poison', 'Ground', 'Rock', 'Bug', 'Ghost', 'Steel',
  'Fire', 'Water', 'Grass', 'Electric', 'Psychic', 'Ice', 'Dragon', 'Dark', 'Fairy',
  'Stellar', '???'
]);
const VALID_CATEGORIES = new Set(['Physical', 'Special', 'Status']);
const STAT_NAMES = ['hp', 'atk', 'def', 'spa', 'spd', 'spe'];

// Numeric trust boundary. The engine multiplies these operands together, so one absurd value
// (level 1e308) overflows to Infinity/NaN, which JSON.stringify then writes as null rolls inside
// a "successful" response. Bounds are the widest value the games can store for each operand.
const MAX_U8 = 0xff;
const MAX_U16 = 0xffff;
const MAX_U32 = 0xffffffff;

function requireInteger(value, min, max, label) {
  if (typeof value !== 'number' || !Number.isInteger(value) || value < min || value > max) {
    // String(): JSON.stringify would report NaN and Infinity as null.
    const got = typeof value === 'number' ? String(value) : JSON.stringify(value);
    throw new Error('Invalid ' + label + ': expected integer ' + min + '..' + max + ', got ' + got);
  }
  return value;
}

// Absent (undefined/null) means "use the documented default"; anything else must be in range.
function optionalInteger(value, min, max, label) {
  return value === undefined || value === null ? undefined : requireInteger(value, min, max, label);
}

function validateStatTable(raw, min, max, label) {
  if (raw === undefined || raw === null) return;
  if (typeof raw !== 'object' || Array.isArray(raw)) throw new Error(label + ' must be an object');
  for (const key of Object.keys(raw)) requireInteger(raw[key], min, max, label + '.' + key);
}

function validateBattlerNumbers(battler, label) {
  // An absent level must not select the library's default of 100.
  if (!Number.isInteger(battler?.level) || battler.level < 1 || battler.level > 100)
    throw new Error(label + ' level must be an integer from 1 to 100');
  optionalInteger(battler.curHP, 0, MAX_U16, label + ' curHP');
  validateStatTable(battler.ivs, 0, 31, label + ' ivs');
  validateStatTable(battler.evs, 0, MAX_U8, label + ' evs');
  validateStatTable(battler.boosts, -6, 6, label + ' boosts');
}

// Live H&S battle words. The vanilla path has its own complete-table rule in applyVanillaRawStats.
function validateHnsBattlerNumbers(battler, label) {
  validateStatTable(battler.rawStats, 1, MAX_U16, label + ' rawStats');
  const stages = battler.statStages;
  if (stages === undefined || stages === null) return;
  // Shorter than HP..SpDef would be ignored downstream in favour of neutral stages.
  if (!Array.isArray(stages) || stages.length < 6) throw new Error(label + ' statStages must list every stage');
  for (let i = 0; i < stages.length; i++) requireInteger(stages[i], -6, 6, label + ' statStages[' + i + ']');
}

// Backstop for every operand without a rule of its own (live H&S words, HP pairs, weights...): no
// stored game value exceeds 32 bits. Iterative, so request nesting cannot exhaust the JS stack.
function rejectUnrepresentableNumbers(root) {
  const pending = [root];
  while (pending.length > 0) {
    const value = pending.pop();
    if (typeof value === 'number') {
      if (!Number.isFinite(value) || Math.abs(value) > MAX_U32) {
        throw new Error('Numeric input out of range: ' + String(value));
      }
    } else if (value !== null && typeof value === 'object') {
      for (const key of Object.keys(value)) pending.push(value[key]);
    }
  }
}

function validateSpeciesOverrides(raw, label) {
  if (raw === undefined || raw === null) return undefined;
  if (typeof raw !== 'object' || Array.isArray(raw)) {
    throw new Error(label + ' overrides must be an object');
  }

  for (const key of Object.keys(raw)) {
    if (key !== 'baseStats' && key !== 'types') {
      throw new Error('Unknown field ' + JSON.stringify(key) + ' in ' + label + ' override');
    }
  }

  const result = {};

  if (raw.baseStats !== undefined) {
    if (typeof raw.baseStats !== 'object' || raw.baseStats === null || Array.isArray(raw.baseStats)) {
      throw new Error(label + ' overrides.baseStats must be an object');
    }
    for (const key of Object.keys(raw.baseStats)) {
      if (!STAT_NAMES.includes(key)) {
        throw new Error('Unknown stat ' + JSON.stringify(key) + ' in ' + label + ' baseStats');
      }
    }
    const baseStats = {};
    for (const stat of STAT_NAMES) {
      const val = raw.baseStats[stat];
      if (typeof val !== 'number' || !Number.isInteger(val) || val <= 0 || val > MAX_U16) {
        throw new Error('Invalid base stat ' + stat + ' in ' + label + ': expected positive integer, got ' + JSON.stringify(val));
      }
      baseStats[stat] = val;
    }
    result.baseStats = baseStats;
  }

  if (raw.types !== undefined) {
    if (!Array.isArray(raw.types) || raw.types.length === 0 || raw.types.length > 2) {
      throw new Error(label + ' overrides.types must be an array of 1 or 2 type names');
    }
    for (const t of raw.types) {
      if (typeof t !== 'string' || !VALID_TYPES.has(t)) {
        throw new Error('Invalid type ' + JSON.stringify(t) + ' in ' + label + ' overrides.types');
      }
    }
    result.types = raw.types.slice();
  }

  return result;
}

function validateMoveOverrides(raw) {
  if (raw === undefined || raw === null) return undefined;
  if (typeof raw !== 'object' || Array.isArray(raw)) {
    throw new Error('move overrides must be an object');
  }

  for (const key of Object.keys(raw)) {
    if (key !== 'basePower' && key !== 'type' && key !== 'category' && key !== 'ateBoost') {
      throw new Error('Unknown field ' + JSON.stringify(key) + ' in move override');
    }
  }

  const result = {};

  if (raw.basePower !== undefined) {
    const bp = raw.basePower;
    if (typeof bp !== 'number' || !Number.isInteger(bp) || bp < 0 || bp > MAX_U16) {
      throw new Error('Invalid move basePower: expected non-negative integer, got ' + JSON.stringify(bp));
    }
    result.basePower = bp;
  }

  if (raw.type !== undefined) {
    if (typeof raw.type !== 'string' || !VALID_TYPES.has(raw.type)) {
      throw new Error('Invalid move type: expected valid TypeName, got ' + JSON.stringify(raw.type));
    }
    result.type = raw.type;
  }

  if (raw.category !== undefined) {
    if (typeof raw.category !== 'string' || !VALID_CATEGORIES.has(raw.category)) {
      throw new Error('Unsupported move category ' + JSON.stringify(raw.category) + '; expected "Physical", "Special", or "Status"');
    }
    result.category = raw.category;
  }

  if (raw.ateBoost !== undefined) {
    if (typeof raw.ateBoost !== 'boolean') {
      throw new Error('Invalid move ateBoost: expected boolean, got ' + JSON.stringify(raw.ateBoost));
    }
    result.ateBoost = raw.ateBoost;
  }

  return result;
}

import HNS_TYPE_CHART from './hns_type_chart.json';

function toID(text) {
  return ('' + text).toLowerCase().replace(/[^a-z0-9]/g, '');
}

// The whole pinned H&S 2.0.5 move catalogue by name. toID drops case, spaces and punctuation, so
// "SolarBeam" is Solar Beam, and the pinned names stay distinct under it.
const HNS_MOVE_IDS_BY_NAME = new Map(Object.entries(hnsMoveNames).map(([id, name]) => [toID(name), Number(id)]));

class HnsType {
  constructor(name, effectiveness) {
    this.kind = 'Type';
    this.id = toID(name);
    this.name = name;
    this.effectiveness = effectiveness;
  }
}

const HNS_TYPES_BY_ID = {};
for (const typeName of Object.keys(HNS_TYPE_CHART)) {
  const t = new HnsType(typeName, HNS_TYPE_CHART[typeName]);
  HNS_TYPES_BY_ID[t.id] = t;
}

const HNS_TYPES_PROVIDER = {
  get(id) {
    return HNS_TYPES_BY_ID[id];
  },
  *[Symbol.iterator]() {
    for (const id in HNS_TYPES_BY_ID) {
      yield HNS_TYPES_BY_ID[id];
    }
  }
};

function createHnsGeneration(baseGen) {
  return {
    num: 3,
    abilities: baseGen.abilities,
    items: baseGen.items,
    moves: baseGen.moves,
    species: baseGen.species,
    natures: baseGen.natures,
    types: HNS_TYPES_PROVIDER,
  };
}

// Global API attached to globalThis for QuickJS / headless engine
globalThis.DualDexCalc = {
  calculateDamage: function(inputJsonStr) {
    try {
      const input = typeof inputJsonStr === 'string' ? JSON.parse(inputJsonStr) : inputJsonStr;
      rejectUnrepresentableNumbers(input);
      const genNum = optionalInteger(input.gen, 1, 9, 'gen') ?? 3;
      const baseGen = Generations.get(genNum);

      let gen = baseGen;
      if (input.typeSystem !== undefined && input.typeSystem !== null) {
        if (input.typeSystem === 'hns_2_0_5') {
          gen = createHnsGeneration(baseGen);
        } else {
          throw new Error('Unsupported typeSystem: ' + JSON.stringify(input.typeSystem));
        }
      }

      function resolveAbility(rawAbility, isHns) {
        if (isHns) {
          if (!rawAbility || rawAbility.trim() === '' || rawAbility.trim().toLowerCase() === 'none' || rawAbility.trim().toLowerCase() === '(other)') {
            return '(other)';
          }
          return rawAbility;
        }
        return rawAbility || undefined;
      }

      const isHns = input.typeSystem === 'hns_2_0_5';

      validateBattlerNumbers(input.attacker, 'attacker');
      validateBattlerNumbers(input.defender, 'defender');
      if (isHns) {
        validateHnsBattlerNumbers(input.attacker, 'attacker');
        validateHnsBattlerNumbers(input.defender, 'defender');
      }

      const attackerOptions = {
        level: input.attacker.level
      };
      if (input.attacker.item) attackerOptions.item = input.attacker.item;
      if (input.attacker.nature) attackerOptions.nature = input.attacker.nature;
      const resolvedAttackerAbility = resolveAbility(input.attacker.ability, isHns);
      if (resolvedAttackerAbility) attackerOptions.ability = resolvedAttackerAbility;
      if (input.attacker.ivs) attackerOptions.ivs = input.attacker.ivs;
      if (input.attacker.evs) attackerOptions.evs = input.attacker.evs;
      if (input.attacker.boosts) attackerOptions.boosts = input.attacker.boosts;
      if (input.attacker.status) attackerOptions.status = input.attacker.status;
      if (input.attacker.curHP !== undefined) attackerOptions.curHP = input.attacker.curHP;

      const rawAttackerOverrides = input.attacker?.overrides || input.attackerOverride;
      const attackerOverrides = validateSpeciesOverrides(rawAttackerOverrides, 'attacker');
      if (attackerOverrides) {
        attackerOptions.overrides = attackerOverrides;
      }

      function applyVanillaRawStats(mon, rawStats, curHP) {
        if (typeof rawStats !== 'object' || rawStats === null || Array.isArray(rawStats)) {
          throw new Error('rawStats must be an object');
        }
        const pairs = [
          ['hp', 'hp'],
          ['atk', 'attack'],
          ['def', 'defense'],
          ['spa', 'spAttack'],
          ['spd', 'spDefense'],
          ['spe', 'speed']
        ];
        const validated = {};
        for (const [shortKey, longKey] of pairs) {
          const val = rawStats[longKey] !== undefined ? rawStats[longKey] : rawStats[shortKey];
          if (typeof val !== 'number' || !Number.isInteger(val) || val <= 0 || val > MAX_U16) {
            throw new Error('Invalid rawStats.' + longKey + ': expected positive integer, got ' + JSON.stringify(val));
          }
          validated[shortKey] = val;
        }
        const applyToTarget = (target) => {
          for (const [shortKey] of pairs) {
            target.rawStats[shortKey] = validated[shortKey];
            target.stats[shortKey] = validated[shortKey];
          }
          if (curHP !== undefined && curHP !== null) {
            if (typeof curHP !== 'number' || !Number.isInteger(curHP) || curHP < 0) {
              throw new Error('Invalid curHP: expected non-negative integer, got ' + JSON.stringify(curHP));
            }
            target.originalCurHP = Math.min(curHP, target.rawStats.hp);
          } else {
            target.originalCurHP = target.rawStats.hp;
          }
        };
        applyToTarget(mon);
        const origClone = mon.clone.bind(mon);
        mon.clone = function() {
          const cloned = origClone();
          applyToTarget(cloned);
          return cloned;
        };
      }

      const attacker = new Pokemon(gen, input.attacker.species, attackerOptions);
      if (!isHns && input.attacker.rawStats !== undefined && input.attacker.rawStats !== null) {
        applyVanillaRawStats(attacker, input.attacker.rawStats, input.attacker.curHP);
      }

      const defenderOptions = {
        level: input.defender.level
      };
      if (input.defender.item) defenderOptions.item = input.defender.item;
      if (input.defender.nature) defenderOptions.nature = input.defender.nature;
      const resolvedDefenderAbility = resolveAbility(input.defender.ability, isHns);
      if (resolvedDefenderAbility) defenderOptions.ability = resolvedDefenderAbility;
      if (input.defender.ivs) defenderOptions.ivs = input.defender.ivs;
      if (input.defender.evs) defenderOptions.evs = input.defender.evs;
      if (input.defender.boosts) defenderOptions.boosts = input.defender.boosts;
      if (input.defender.status) defenderOptions.status = input.defender.status;
      if (input.defender.curHP !== undefined) defenderOptions.curHP = input.defender.curHP;

      const rawDefenderOverrides = input.defender?.overrides || input.defenderOverride;
      const defenderOverrides = validateSpeciesOverrides(rawDefenderOverrides, 'defender');
      if (defenderOverrides) {
        defenderOptions.overrides = defenderOverrides;
      }

      const defender = new Pokemon(gen, input.defender.species, defenderOptions);
      if (!isHns && input.defender.rawStats !== undefined && input.defender.rawStats !== null) {
        applyVanillaRawStats(defender, input.defender.rawStats, input.defender.curHP);
      }

      const moveOptions = {};
      if (input.move.isCrit) moveOptions.isCrit = input.move.isCrit;

      const rawMoveOverrides = input.move?.overrides || input.moveOverride;
      const moveOverrides = validateMoveOverrides(rawMoveOverrides);
      const baseMove = gen.moves.get(toID(input.move.name));
      const isBaseStatus = baseMove && baseMove.category === 'Status';
      if (input.typeSystem === 'hns_2_0_5' && moveOverrides && moveOverrides.category === undefined && moveOverrides.type === 'Fairy' && !isBaseStatus) {
        moveOverrides.category = 'Special';
      }
      if (moveOverrides) {
        moveOptions.overrides = moveOverrides;
      }

      const move = new Move(gen, input.move.name, moveOptions);
      // @smogon/calc makes these two typeless in Gen <= 4 whatever the override says; the pinned
      // engine uses their real type for STAB, effectiveness and immunities.
      if (isHns && [248, 353].includes(input.move.hnsMoveId) && moveOverrides?.type) move.type = moveOverrides.type;

      const fieldOptions = {
        gameType: normalizeGameType(input.field?.gameType)
      };
      if (input.field?.weather) fieldOptions.weather = input.field.weather;
      // Caller-owned terrain text is supported only for generic @smogon/calc. H&S terrain
      // damage abilities use the separate boundary-owned field.hnsFieldStatuses word below.
      if (input.field?.terrain && input.typeSystem !== 'hns_2_0_5') fieldOptions.terrain = input.field.terrain;
      if (input.field?.attackerSide) fieldOptions.attackerSide = new Side(input.field.attackerSide);
      if (input.field?.defenderSide) fieldOptions.defenderSide = new Side(input.field.defenderSide);

const { halfDown, halfUp, createHnsModifierAccumulator } = require('./hns-fixed-point');
const { assertDamageContract } = require('./damage-contract');

const HNS_UQ4_12_ONE = 4096;
const HNS_STATUS1_ANY_MASK = 0x10ff; // pinned include/constants/battle.h: STATUS1_ANY
const HNS_STATUS1_BURN_MASK = 0x10; // pinned include/constants/battle.h: STATUS1_BURN
const HNS_TYPE_POWER_ITEMS = {
  'charcoal': 'Fire', 'mystic water': 'Water', 'miracle seed': 'Grass', 'magnet': 'Electric',
  'silk scarf': 'Normal', 'black belt': 'Fighting', 'sharp beak': 'Flying', 'poison barb': 'Poison',
  'soft sand': 'Ground', 'hard stone': 'Rock', 'silver powder': 'Bug', 'spell tag': 'Ghost',
  'metal coat': 'Steel', 'twisted spoon': 'Psychic', 'never-melt ice': 'Ice', 'dragon fang': 'Dragon',
  'black glasses': 'Dark'
};

function applyHnsFinalDamageModifiers(damage, modifiers) {
  // These are intentionally applied in sequence: the pinned damage path rounds after each
  // DAMAGE_APPLY_MODIFIER call. Only GetOtherModifiers' own internal product is accumulated.
  for (const modifier of modifiers) damage = halfDown(modifier, damage);
  return damage;
}

function calculateHnsBaseDamage(power, attack, defense, level) {
  return Math.floor(Math.floor(Math.floor(power * attack * (Math.floor((2 * level) / 5) + 2)) / defense) / 50) + 2;
}

const HNS_STAT_STAGE_RATIOS = [
  [10, 40], // -6
  [10, 35], // -5
  [10, 30], // -4
  [10, 25], // -3
  [10, 20], // -2
  [10, 15], // -1
  [10, 10], //  0
  [15, 10], // +1
  [20, 10], // +2
  [25, 10], // +3
  [30, 10], // +4
  [35, 10], // +5
  [40, 10]  // +6
];

const HNS_MOLD_BREAKER_FAMILY = new Set(['Mold Breaker', 'Teravolt', 'Turboblaze']);
// Explicit modeled subset whose pinned gAbilitiesInfo entries have `.breakable = TRUE`.
// Prism Armor and Shadow Shield are intentionally absent: both remain active through
// Mold Breaker and literal move-level ignoresTargetAbility bypasses.
const HNS_BREAKABLE_DEFENDER_ABILITIES = new Set([
  'Levitate', 'Wonder Guard',
  'Volt Absorb', 'Motor Drive', 'Lightning Rod', 'Water Absorb', 'Storm Drain', 'Dry Skin',
  'Sap Sipper', 'Earth Eater', 'Well-Baked Body', 'Flash Fire',
  'Marvel Scale', 'Flower Gift', 'Aura Break',
  'Soundproof', 'Bulletproof', 'Wind Rider',
  'Queenly Majesty', 'Dazzling', 'Armor Tail',
  'Heatproof', 'Water Bubble',
  'Filter', 'Solid Rock', 'Multiscale', 'Ice Scales', 'Punk Rock', 'Fur Coat', 'Fluffy',
  'Unaware', 'Heavy Metal', 'Light Metal', 'Battle Armor', 'Shell Armor', 'Sturdy'
]);

// Post-beta H&S 2.0.5 fixed/level/HP-scaled/situational/Mortal Spin descriptor specs.
// Every move ID, effect, contact, Sheer Force, and base power matches pinned src/data/moves_info.h.
// Conditional on purpose: Focus Sash, Focus Band and similar are caveated separately and can still leave 1 HP.
const HNS_OHKO_SCOPE = 'If the hit succeeds and the target is not protected by a survival effect, deals its current HP.';
const HNS_FIXED_DAMAGE_SPECS = {
  49:  { name: 'sonic boom',   effect: 'EFFECT_FIXED_HP_DAMAGE',      makesContact: false, kind: 'fixed_hp',      amount: 20, scope: 'Fixed HP damage (20 HP).' },
  69:  { name: 'seismic toss', effect: 'EFFECT_LEVEL_DAMAGE',         makesContact: true,  kind: 'level',         amount: 0,  scope: 'Fixed level-based damage (equals attacker level).' },
  82:  { name: 'dragon rage',  effect: 'EFFECT_FIXED_HP_DAMAGE',      makesContact: false, kind: 'fixed_hp',      amount: 40, scope: 'Fixed HP damage (40 HP).' },
  101: { name: 'night shade',  effect: 'EFFECT_LEVEL_DAMAGE',         makesContact: false, kind: 'level',         amount: 0,  scope: 'Fixed level-based damage (equals attacker level).' },
  162: { name: 'super fang',   effect: 'EFFECT_FIXED_PERCENT_DAMAGE', makesContact: true,  kind: 'half_target_hp', amount: 0, scope: 'Fixed 50% current target HP damage (minimum 1).' },
  // Wave 5: Psywave's 101 equally likely values, and one-hit KO moves.
  149: { name: 'psywave',      effect: 'EFFECT_PSYWAVE',              makesContact: false, kind: 'psywave',       amount: 0,  scope: 'Random level-based damage (50% to 150% of attacker level).' },
  12:  { name: 'guillotine',   effect: 'EFFECT_OHKO',                 makesContact: true,  kind: 'ohko',          amount: 0,  scope: HNS_OHKO_SCOPE },
  32:  { name: 'horn drill',   effect: 'EFFECT_OHKO',                 makesContact: true,  kind: 'ohko',          amount: 0,  scope: HNS_OHKO_SCOPE },
  90:  { name: 'fissure',      effect: 'EFFECT_OHKO',                 makesContact: false, kind: 'ohko',          amount: 0,  scope: HNS_OHKO_SCOPE },
  329: { name: 'sheer cold',   effect: 'EFFECT_OHKO',                 makesContact: false, kind: 'ohko',          amount: 0,  scope: HNS_OHKO_SCOPE, immuneType: 'ice' }
};
const HNS_HP_SCALED_SPECS = {
  175: { name: 'flail',       effect: 'EFFECT_FLAIL',                 makesContact: true,  kind: 'flail' },
  179: { name: 'reversal',    effect: 'EFFECT_FLAIL',                 makesContact: true,  kind: 'flail' },
  284: { name: 'eruption',    effect: 'EFFECT_POWER_BASED_ON_USER_HP', makesContact: false, kind: 'user_hp', power: 150 },
  323: { name: 'water spout', effect: 'EFFECT_POWER_BASED_ON_USER_HP', makesContact: false, kind: 'user_hp', power: 150 }
};
const HNS_SITUATIONAL_SPECS = {
  206: { name: 'false swipe',      effect: 'EFFECT_FALSE_SWIPE',    makesContact: true, power: 40,  sheerForce: false },
  228: { name: 'pursuit',          effect: 'EFFECT_PURSUIT',        makesContact: true, power: 40,  sheerForce: false },
  252: { name: 'fake out',         effect: 'EFFECT_FIRST_TURN_ONLY', makesContact: true, power: 40, sheerForce: true, allowUnknownContact: true },
  279: { name: 'revenge',          effect: 'EFFECT_REVENGE',        makesContact: true, power: 60,  sheerForce: false },
  371: { name: 'payback',          effect: 'EFFECT_PAYBACK',        makesContact: true, power: 50,  sheerForce: false },
  372: { name: 'assurance',        effect: 'EFFECT_ASSURANCE',      makesContact: true, power: 60,  sheerForce: false },
  387: { name: 'last resort',      effect: 'EFFECT_LAST_RESORT',    makesContact: true, power: 140, sheerForce: false },
  389: { name: 'sucker punch',     effect: 'EFFECT_SUCKER_PUNCH',   makesContact: true, power: 70,  sheerForce: false },
  419: { name: 'avalanche',        effect: 'EFFECT_REVENGE',        makesContact: true, power: 60,  sheerForce: false },
  610: { name: 'hold back',        effect: 'EFFECT_FALSE_SWIPE',    makesContact: true, power: 40,  sheerForce: false },
  623: { name: 'first impression', effect: 'EFFECT_FIRST_TURN_ONLY', makesContact: true, power: 90, sheerForce: false },
  // Wave 4: the selected hit is an ordinary one; only its timing or failure condition is caveated.
  248: { name: 'future sight',     effect: 'EFFECT_FUTURE_SIGHT',   makesContact: false, power: 120, sheerForce: false },
  264: { name: 'focus punch',      effect: 'EFFECT_FOCUS_PUNCH',    makesContact: true, power: 150, sheerForce: false, abilityFlags: ['punchingMove'] },
  353: { name: 'doom desire',      effect: 'EFFECT_FUTURE_SIGHT',   makesContact: false, power: 140, sheerForce: false },
  // Wave 6: lashOutAffected is cleared every turn, so the menu state is always the undoubled hit.
  736: { name: 'lash out',         effect: 'EFFECT_LASH_OUT',       makesContact: true, power: 75,  sheerForce: false }
};
const HNS_MORTAL_SPIN_SPEC = { id: 794, name: 'mortal spin', effect: 'EFFECT_RAPID_SPIN', makesContact: true, power: 30 };
// Wave 2 post-beta move specs (pinned pokehns-expansion 1f42b74dff0e9fe942419845d040663dd829a973).
const HNS_WEIGHT_SCALED_SPECS = {
  67:  { name: 'low kick',   effect: 'EFFECT_LOW_KICK',   makesContact: true, kind: 'target_weight', allowNullEffect: true, scope: 'Weight-scaled base power (fails closed on active Autotomize).' },
  447: { name: 'grass knot', effect: 'EFFECT_LOW_KICK',   makesContact: true, kind: 'target_weight', allowNullEffect: false, scope: 'Weight-scaled base power (fails closed on active Autotomize).' },
  484: { name: 'heavy slam', effect: 'EFFECT_HEAT_CRASH', makesContact: true, kind: 'weight_ratio',  allowNullEffect: false, scope: 'Weight-ratio base power (Minimize x2 modelled; fails closed on active Autotomize).' },
  535: { name: 'heat crash', effect: 'EFFECT_HEAT_CRASH', makesContact: true, kind: 'weight_ratio',  allowNullEffect: false, scope: 'Weight-ratio base power (Minimize x2 modelled; fails closed on active Autotomize).' }
};
const HNS_PSYSHOCK_SPECS = {
  473: { name: 'psyshock',     effect: 'EFFECT_PSYSHOCK', makesContact: false, power: 80,  abilityFlags: [] },
  540: { name: 'psystrike',    effect: 'EFFECT_PSYSHOCK', makesContact: false, power: 100, abilityFlags: [] },
  548: { name: 'secret sword', effect: 'EFFECT_PSYSHOCK', makesContact: false, power: 85,  abilityFlags: ['slicingMove'] }
};
const HNS_CROSS_STAT_ATTACK_SPECS = {
  492: { name: 'foul play',  effect: 'EFFECT_FOUL_PLAY',  makesContact: true, power: 95, kind: 'foul_play' },
  704: { name: 'body press', effect: 'EFFECT_BODY_PRESS', makesContact: true, power: 80, kind: 'body_press' }
};
// The 7 admitted B_UPDATED_MOVE_FLAGS = GEN_LATEST minimizeDoubleDamage=TRUE move IDs (src/data/moves_info.h;
// Flying Press 560 and Z-move Malicious Moonsault are also flagged and remain unadmitted).
const HNS_MINIMIZE_DOUBLE_DAMAGE_MOVE_IDS = new Set([23, 34, 407, 484, 535, 537, 844]);
// Wave 3 post-beta move specs (pinned pokehns-expansion 1f42b74dff0e9fe942419845d040663dd829a973).
const HNS_POST_DAMAGE_EFFECT_SPECS = {
  26:  { name: 'jump kick',       effect: 'EFFECT_RECOIL_IF_MISS',    makesContact: true,  power: 100, sheerForce: false, flags: [],            abilityFlags: [] },
  136: { name: 'high jump kick',  effect: 'EFFECT_RECOIL_IF_MISS',    makesContact: true,  power: 130, sheerForce: false, flags: [],            abilityFlags: [] },
  168: { name: 'thief',           effect: 'EFFECT_STEAL_ITEM',        makesContact: true,  power: 60,  sheerForce: false, flags: [],            abilityFlags: [] },
  239: { name: 'twister',         effect: 'EFFECT_HIT',               makesContact: false, power: 40,  sheerForce: true,  flags: ['windMove'],  abilityFlags: [] },
  253: { name: 'uproar',          effect: 'EFFECT_UPROAR',            makesContact: false, power: 90,  sheerForce: false, flags: ['soundMove'], abilityFlags: [] },
  327: { name: 'sky uppercut',    effect: 'EFFECT_HIT',               makesContact: true,  power: 85,  sheerForce: false, flags: [],            abilityFlags: ['punchingMove'] },
  479: { name: 'smack down',      effect: 'EFFECT_SMACK_DOWN',        makesContact: false, power: 50,  sheerForce: false, flags: [],            abilityFlags: [] },
  509: { name: 'circle throw',    effect: 'EFFECT_HIT_SWITCH_TARGET', makesContact: true,  power: 60,  sheerForce: false, flags: [],            abilityFlags: [] },
  525: { name: 'dragon tail',     effect: 'EFFECT_HIT_SWITCH_TARGET', makesContact: true,  power: 60,  sheerForce: false, flags: [],            abilityFlags: [] },
  542: { name: 'hurricane',       effect: 'EFFECT_HIT',               makesContact: false, power: 110, sheerForce: true,  flags: ['windMove'],  abilityFlags: [] },
  565: { name: 'fell stinger',    effect: 'EFFECT_FELL_STINGER',      makesContact: true,  power: 50,  sheerForce: false, flags: [],            abilityFlags: [] },
  758: { name: 'stone axe',       effect: 'EFFECT_STONE_AXE',         makesContact: true,  power: 65,  sheerForce: true,  flags: [],            abilityFlags: ['slicingMove'] },
  763: { name: 'chloroblast',     effect: 'EFFECT_CHLOROBLAST',       makesContact: false, power: 150, sheerForce: false, flags: [],            abilityFlags: [] },
  773: { name: 'ceaseless edge',  effect: 'EFFECT_CEASELESS_EDGE',    makesContact: true,  power: 65,  sheerForce: true,  flags: [],            abilityFlags: ['slicingMove'] },
  844: { name: 'supercell slam',  effect: 'EFFECT_RECOIL_IF_MISS',    makesContact: true,  power: 100, sheerForce: false, flags: [],            abilityFlags: [] }
};
const HNS_IGNORE_DEF_STAGES_SPECS = {
  498: { name: 'chip away',      effect: 'EFFECT_HIT', makesContact: true, power: 70 },
  626: { name: 'darkest lariat', effect: 'EFFECT_HIT', makesContact: true, power: 85 }
};
const HNS_TARGET_HP_SCALED_SPECS = {
  378: { name: 'wring out',  effect: 'EFFECT_POWER_BASED_ON_TARGET_HP', makesContact: true, power: 120 },
  462: { name: 'crush grip', effect: 'EFFECT_POWER_BASED_ON_TARGET_HP', makesContact: true, power: 120 }
};
const HNS_FACADE_SPEC = { id: 263, name: 'facade', effect: 'EFFECT_FACADE', makesContact: true, power: 70 };
const HNS_SOLAR_SPECS = {
  76:  { name: 'solar beam',  effect: 'EFFECT_SOLAR_BEAM', makesContact: false, power: 120, abilityFlags: [] },
  632: { name: 'solar blade', effect: 'EFFECT_SOLAR_BEAM', makesContact: true,  power: 125, abilityFlags: ['slicingMove'] }
};
const HNS_CHARGE_PREVIEW_SPECS = {
  13:  { name: 'razor wind',  effect: 'EFFECT_TWO_TURNS_ATTACK', makesContact: false, power: 80,  sheerForce: false, allowUnknownSheerForce: false, flags: ['windMove'], allowUnknownFlags: true, abilityFlags: [] },
  130: { name: 'skull bash',  effect: 'EFFECT_TWO_TURNS_ATTACK', makesContact: true,  power: 130, sheerForce: false, allowUnknownSheerForce: true,  flags: [],           abilityFlags: [] },
  143: { name: 'sky attack',  effect: 'EFFECT_TWO_TURNS_ATTACK', makesContact: false, power: 140, sheerForce: true,  allowUnknownSheerForce: true,  flags: [],           abilityFlags: [] },
  728: { name: 'meteor beam', effect: 'EFFECT_TWO_TURNS_ATTACK', makesContact: false, power: 120, sheerForce: false, allowUnknownSheerForce: false, flags: [],           abilityFlags: [] }
};
const HNS_EXACT_FORMULA_SPECS = {
  283: { name: 'endeavor',     effect: 'EFFECT_ENDEAVOR',               makesContact: true,  power: 1,   sheerForce: false, kind: 'endeavor' },
  485: { name: 'synchronoise', effect: 'EFFECT_SYNCHRONOISE',           makesContact: false, power: 120, sheerForce: false, kind: 'synchronoise' },
  500: { name: 'stored power', effect: 'EFFECT_STORED_POWER',           makesContact: false, power: 20,  sheerForce: false, kind: 'stored_power' },
  573: { name: 'freeze-dry',   effect: 'EFFECT_SUPER_EFFECTIVE_ON_ARG', makesContact: false, power: 70,  sheerForce: true,  kind: 'freeze_dry' },
  644: { name: 'power trip',   effect: 'EFFECT_STORED_POWER',           makesContact: true,  power: 20,  sheerForce: false, kind: 'stored_power' }
};

// Wave 4 post-beta move specs (pinned pokehns-expansion 1f42b74dff0e9fe942419845d040663dd829a973).
// alwaysCriticalHit moves: CalcCritChanceStage is blocked only by effective Battle/Shell Armor.
const HNS_ALWAYS_CRIT_SPECS = {
  480: { name: 'storm throw',  effect: 'EFFECT_HIT', makesContact: true,  power: 60, abilityFlags: [] },
  524: { name: 'frost breath', effect: 'EFFECT_HIT', makesContact: false, power: 60, abilityFlags: [] },
  745: { name: 'wicked blow',  effect: 'EFFECT_HIT', makesContact: true,  power: 75, abilityFlags: ['punchingMove'] },
  798: { name: 'flower trick', effect: 'EFFECT_HIT', makesContact: false, power: 70, abilityFlags: [] }
};
// Moves whose power, type or success reads one observed live condition. `power` is the exact serialized
// source power, or the predicate a boundary-resolved friendship, PP or counter power must satisfy.
const HNS_LIVE_CONDITION_SPECS = {
  138: { name: 'dream eater',  effect: 'EFFECT_DREAM_EATER',  makesContact: false, power: 100 },
  173: { name: 'snore',        effect: 'EFFECT_SNORE',        makesContact: false, power: 50, sheerForce: true, flags: ['soundMove'] },
  210: { name: 'fury cutter',  effect: 'EFFECT_FURY_CUTTER',  makesContact: true,  power: (bp) => [40, 80, 160].includes(bp), abilityFlags: ['slicingMove'] },
  216: { name: 'return',       effect: 'EFFECT_RETURN',       makesContact: true,  power: (bp) => bp >= 1 && bp <= 102 },
  218: { name: 'frustration',  effect: 'EFFECT_FRUSTRATION',  makesContact: true,  power: (bp) => bp >= 1 && bp <= 102 },
  237: { name: 'hidden power', effect: 'EFFECT_HIDDEN_POWER', makesContact: false, power: 60 },
  // 0 is the resolved power of a user with no Stockpile, whose Spit Up fails.
  255: { name: 'spit up',      effect: 'EFFECT_SPIT_UP',      makesContact: false, power: (bp) => [0, 100, 200, 300].includes(bp) },
  311: { name: 'weather ball', effect: 'EFFECT_WEATHER_BALL', makesContact: false, power: 50, flags: ['ballisticMove'] },
  376: { name: 'trump card',   effect: 'EFFECT_TRUMP_CARD',   makesContact: true,  power: (bp) => [40, 50, 60, 80, 200].includes(bp) },
  386: { name: 'punishment',   effect: 'EFFECT_PUNISHMENT',   makesContact: true,  power: 60 },
  497: { name: 'echoed voice', effect: 'EFFECT_ECHOED_VOICE', makesContact: false, power: (bp) => [40, 80, 120, 160, 200].includes(bp), flags: ['soundMove'] },
  507: { name: 'sky drop',     effect: 'EFFECT_SKY_DROP',     makesContact: true,  power: 60 },
  514: { name: 'retaliate',    effect: 'EFFECT_RETALIATE',    makesContact: true,  power: 70, doublingTimer: 'hnsRetaliateTimer' },
  645: { name: 'burn up',      effect: 'EFFECT_FAIL_IF_NOT_ARG_TYPE', makesContact: false, power: 130, requiredType: 'fire' },
  661: { name: 'stomping tantrum', effect: 'EFFECT_STOMPING_TANTRUM', makesContact: true, power: 75, doublingTimer: 'hnsStompingTantrumTimer' },
  801: { name: 'raging bull',  effect: 'EFFECT_RAGING_BULL',  makesContact: true,  power: 90 },
  815: { name: 'rage fist',    effect: 'EFFECT_RAGE_FIST',    makesContact: true,  power: (bp) => bp >= 50 && bp <= 350 && bp % 50 === 0, abilityFlags: ['punchingMove'] },
  818: { name: 'double shock', effect: 'EFFECT_FAIL_IF_NOT_ARG_TYPE', makesContact: true, power: 120, requiredType: 'electric' },
  843: { name: 'temper flare', effect: 'EFFECT_STOMPING_TANTRUM', makesContact: true, power: 75, doublingTimer: 'hnsStompingTantrumTimer' }
};
// Moves whose power is rolled on use. Each tier is [power, weight]: Magnitude in 20ths
// (src/battle_move_resolution.c:4281), Present in 256ths over its damaging results (:1239), both reduced.
const HNS_RANDOM_POWER_SPECS = {
  217: { name: 'present',   effect: 'EFFECT_PRESENT',   makesContact: false, power: 1, tiers: [[40, 51], [80, 38], [120, 13]],
    scope: 'Random power: 40 (40%), 80 (30%) or 120 (10%). Otherwise (20%) it heals the target instead; these rolls leave that out.' },
  222: { name: 'magnitude', effect: 'EFFECT_MAGNITUDE', makesContact: false, power: 1,
    tiers: [[10, 1], [30, 2], [50, 4], [70, 6], [90, 4], [110, 2], [150, 1]],
    scope: 'Random power: 10 (5%), 30 (10%), 50 (20%), 70 (30%), 90 (20%), 110 (10%) or 150 (5%).' }
};
// EFFECT_TRIPLE_KICK strike n has n times the source power (src/battle_util.c:6377).
const HNS_ESCALATING_SPECS = {
  167: { name: 'Triple Kick', effect: 'EFFECT_TRIPLE_KICK', makesContact: true, power: 10, accuracy: 90, type: 'TYPE_FIGHTING', category: 'DAMAGE_CATEGORY_PHYSICAL',
    sheerForceAffected: false, abilityFlags: [], immunityFlags: [] },
  741: { name: 'Triple Axel', effect: 'EFFECT_TRIPLE_KICK', makesContact: true, power: 20, accuracy: 90, type: 'TYPE_ICE', category: 'DAMAGE_CATEGORY_PHYSICAL',
    sheerForceAffected: false, abilityFlags: [], immunityFlags: [] }
};
// Item-dependent moves arrive without a move family: only the battle-effective raw item proves them.
const HNS_ITEM_MOVE_SPECS = {
  282: { name: 'knock off',    effect: 'EFFECT_KNOCK_OFF',    makesContact: true,  power: 65 },
  363: { name: 'natural gift', effect: 'EFFECT_NATURAL_GIFT', makesContact: false, power: 1 },
  374: { name: 'fling',        effect: 'EFFECT_FLING',        makesContact: false, power: 1 },
  449: { name: 'judgment',     effect: 'EFFECT_CHANGE_TYPE_ON_ITEM', makesContact: false, power: 100, typeHoldEffect: 'HOLD_EFFECT_PLATE' },
  512: { name: 'acrobatics',   effect: 'EFFECT_ACROBATICS',   makesContact: true,  power: 55 },
  546: { name: 'techno blast', effect: 'EFFECT_CHANGE_TYPE_ON_ITEM', makesContact: false, power: 120, typeHoldEffect: 'HOLD_EFFECT_DRIVE' },
  672: { name: 'multi-attack', effect: 'EFFECT_CHANGE_TYPE_ON_ITEM', makesContact: true,  power: 120, typeHoldEffect: 'HOLD_EFFECT_MEMORY' },
  737: { name: 'poltergeist',  effect: 'EFFECT_POLTERGEIST',  makesContact: false, power: 110 }
};
const HNS_RAGING_BULL_TYPES = { 1402: 'Fighting', 1403: 'Fire', 1404: 'Water' };
const HNS_HIDDEN_POWER_TYPES = ['Fighting', 'Flying', 'Poison', 'Ground', 'Rock', 'Bug', 'Ghost', 'Steel',
  'Fire', 'Water', 'Grass', 'Electric', 'Psychic', 'Ice', 'Dragon', 'Dark'];

// Pinned EFFECT_HIDDEN_POWER: 15 * typeBits / 63, bits ordered HP, Atk, Def, Speed, SpAtk, SpDef.
function hnsHiddenPowerType(ivs) {
  const ordered = ['hp', 'atk', 'def', 'spe', 'spa', 'spd'].map(key => ivs?.[key]);
  if (ordered.some(iv => !Number.isInteger(iv) || iv < 0 || iv > 31))
    throw new Error('H&S Hidden Power requires observed attacker IVs');
  const bits = ordered.reduce((sum, iv, index) => sum | ((iv & 1) << index), 0);
  return HNS_HIDDEN_POWER_TYPES[Math.floor((15 * bits) / 63)];
}

// Every move whose damage this engine selects by numeric ID: these may never omit it.
const HNS_ID_READ_MOVE_IDS = new Set([
  ...[HNS_FIXED_DAMAGE_SPECS, HNS_HP_SCALED_SPECS, HNS_SITUATIONAL_SPECS, HNS_WEIGHT_SCALED_SPECS,
    HNS_PSYSHOCK_SPECS, HNS_CROSS_STAT_ATTACK_SPECS, HNS_POST_DAMAGE_EFFECT_SPECS, HNS_IGNORE_DEF_STAGES_SPECS,
    HNS_TARGET_HP_SCALED_SPECS, HNS_SOLAR_SPECS, HNS_CHARGE_PREVIEW_SPECS, HNS_EXACT_FORMULA_SPECS,
    HNS_ALWAYS_CRIT_SPECS, HNS_LIVE_CONDITION_SPECS, HNS_ITEM_MOVE_SPECS, HNS_RANDOM_POWER_SPECS, HNS_ESCALATING_SPECS
  ].flatMap(specs => Object.keys(specs).map(Number)),
  ...Object.entries(hnsMoveMetadata.moves).filter(([, move]) => move.name).map(([id]) => Number(id)),
  HNS_FACADE_SPEC.id, HNS_MORTAL_SPIN_SPEC.id,
  23, 34, 407, 537, // Minimize doublers without a spec: Stomp, Body Slam, Dragon Rush, Steamroller
  57, 250, 89, 523, 120, 153, // Surf, Whirlpool, Earthquake, Bulldoze, Self-Destruct, Explosion
  205, 301, 229, 360, 362, 486, // Rollout, Ice Ball, Rapid Spin, Gyro Ball, Brine, Electro Ball
  369, 521, 740, // U-turn, Volt Switch, Flip Turn
  265, 358, 474, 506, 767, 772 // Smelling Salts, Wake-Up Slap, Venoshock, Hex, Barb Barrage, Infernal Parade
]);
// The Wave 4 moves that share the situational family with earlier waves.
const HNS_WAVE4_SITUATIONAL_IDS = [248, 264, 353];
// Effects that belong to Wave 4 and Wave 6 moves alone, so they identify the family even under another name.
const HNS_WAVE4_EFFECTS = new Set([...Object.values(HNS_LIVE_CONDITION_SPECS), ...Object.values(HNS_ITEM_MOVE_SPECS),
  ...Object.values(HNS_RANDOM_POWER_SPECS), ...Object.values(HNS_ESCALATING_SPECS),
  ...HNS_WAVE4_SITUATIONAL_IDS.map(id => HNS_SITUATIONAL_SPECS[id])].map(spec => spec.effect));

function hnsWave4Spec(id) {
  return HNS_ALWAYS_CRIT_SPECS[id] || HNS_LIVE_CONDITION_SPECS[id] || HNS_ITEM_MOVE_SPECS[id] ||
    HNS_RANDOM_POWER_SPECS[id] || HNS_ESCALATING_SPECS[id] ||
    (HNS_WAVE4_SITUATIONAL_IDS.includes(id) ? HNS_SITUATIONAL_SPECS[id] : undefined);
}

// Object lookup accepts "138" where the strict comparisons below do not, and an omitted ID skips every
// family check. So before any dispatch or ID-specific modifier the ID must be a pinned move ID and the
// name must be that move's pinned name. Only a request with no pinned move descriptor at all may omit
// the ID, and never for a move this engine reads by ID.
function requireHnsMoveIdentity(input) {
  const m = input.move, id = m?.hnsMoveId, namedId = HNS_MOVE_IDS_BY_NAME.get(toID(m?.name));
  const valid = id === undefined
    ? m?.hnsMoveEffect === undefined && m?.hnsIsOrdinary !== true && !HNS_ID_READ_MOVE_IDS.has(namedId)
    : Number.isInteger(id) && id === namedId;
  if (!valid || HNS_WAVE4_EFFECTS.has(m?.hnsMoveEffect) && hnsWave4Spec(id)?.effect !== m.hnsMoveEffect)
    throw new Error('H&S move ID is missing or does not match the pinned move');
}

// Selected-target post-beta hits run in Singles, or in Doubles with the bound partner operands.
// Twister (spread), Uproar (random target), Thief and Chloroblast stay Singles-only.
// The packet itself is already validated by requireHnsDoublesPacket.
function hnsSelectedTargetFormat(gameType, input) {
  return gameType === 'Singles' || gameType === 'Doubles' && input.field?.hnsDoubles !== undefined &&
    input.field.targetCount === 1 && ![168, 239, 253, 763].includes(input.move?.hnsMoveId);
}

// Pinned enum Species size: HnsGroupDLayout.SPECIES_COUNT bounds the same packet in Kotlin.
const HNS_SPECIES_COUNT = 1573;

// Every consumer of field.hnsDoubles (weather, Ruin, partner abilities, Helping Hand) trusts this
// packet, so it is checked whole before any immunity or fixed-damage result can be returned.
function requireHnsDoublesPacket(gameType, input) {
  const packet = input.field?.hnsDoubles;
  if (packet === undefined) return;
  const inRange = (value, max) => Number.isInteger(value) && value >= 0 && value <= max;
  // The list names the effective ability of every living battler, whatever the move.
  const fieldRead = [13, 76, 186, 187, 188]; // Cloud Nine, Air Lock, Dark Aura, Fairy Aura, Aura Break
  const listed = Array.isArray(packet?.fieldAbilities) ? packet.fieldAbilities : [];
  // An absent partner is species 0 with ability 0.
  const partnerValid = (ability, species) => inRange(ability, 310) && inRange(species, HNS_SPECIES_COUNT - 1) &&
    (species === 0 ? ability === 0 : listed.includes(ability));
  // The selected battlers are living too, and Gastro Acid makes an effective ability 0. One whose ability
  // the boundary ignored carries no ID, so it accounts for at most one entry that has no other holder,
  // and never for an ability the engine would apply from this list.
  const battlers = [input.attacker, input.defender];
  const effective = battlers.map(b => b?.hnsGastroAcid === true ? 0 : b?.hnsEffectiveAbilityId);
  const selected = effective.filter(Number.isInteger);
  const holders = [...selected, packet?.attackerPartnerAbility, packet?.defenderPartnerAbility];
  const unheld = listed.filter(id => !holders.includes(id));
  const listValid = new Set(listed).size === listed.length && listed.length > 0 &&
    selected.every(id => listed.includes(id)) &&
    effective.every((id, i) => Number.isInteger(id) || resolveAbility(battlers[i]?.ability, true) === '(other)') &&
    unheld.length <= effective.length - selected.length && !unheld.some(id => fieldRead.includes(id));
  if (gameType !== 'Doubles' || packet === null || typeof packet !== 'object' || Array.isArray(packet) ||
      !inRange(packet.helpingHand, 7) || !inRange(packet.ruinFlags, 15) ||
      !Array.isArray(packet.fieldAbilities) || packet.fieldAbilities.length > 4 ||
      packet.fieldAbilities.some(id => !inRange(id, 310)) || !listValid ||
      !partnerValid(packet.attackerPartnerAbility, packet.attackerPartnerSpecies) ||
      !partnerValid(packet.defenderPartnerAbility, packet.defenderPartnerSpecies))
    throw new Error('Invalid authoritative H&S Doubles operands');
}

// Raw status1 word: only defined bits, a toxic counter only with toxic poison, one primary status.
function hnsStatusWordValid(raw) {
  if (!Number.isInteger(raw) || raw < 0 || raw > 0xffff) return false;
  const primary = raw & hnsStatus.ANY, sleep = primary & hnsStatus.SLEEP, other = primary & ~hnsStatus.SLEEP;
  return (raw & ~(hnsStatus.ANY | hnsStatus.TOXIC_COUNTER)) === 0 &&
    (!(raw & hnsStatus.TOXIC_COUNTER) || (raw & hnsStatus.TOXIC_POISON) !== 0) &&
    (sleep ? other === 0 : (other & (other - 1)) === 0);
}

// The numeric effective ability must be in the pinned domain and name the ability this engine reads.
function hnsAbilityIdentityValid(source, battler) {
  const id = source?.hnsEffectiveAbilityId;
  return Number.isInteger(id) && id >= 0 && id <= 310 &&
    resolveAbility(hnsSpeedContract.abilities[String(id)], true) === battler.ability;
}

// As above, or an ability the boundary neutralized, which arrives with neither an ID nor a name.
function hnsAbilityIdentityConsistent(source, battler) {
  return hnsAbilityIdentityValid(source, battler) ||
    source?.hnsEffectiveAbilityId === undefined && battler.ability === '(other)';
}

// Pinned GetBattlerHoldEffectIgnoreAbility: Ability Shield works through Klutz, but not under Magic
// Room or Embargo. The declared flag must be what the raw item and those operands produce, and an
// active Ability Shield hold effect must agree with both. Older request forms omit the raw item or
// Embargo and prove nothing either way, but a suppressor that is present always denies the flag. Wave 4
// moves need both.
function requireHnsAbilityShield(source, input) {
  const declared = source?.hnsAbilityShield, word = input.field?.hnsFieldStatuses, embargo = source?.hnsEmbargo;
  const claimed = hnsActiveHoldEffect(source, 'HOLD_EFFECT_ABILITY_SHIELD', 'ability shield');
  if (declared === undefined && !claimed) return;
  const held = hnsSpeedContract.holdEffects[String(source.hnsRawItemId)] === 'HOLD_EFFECT_ABILITY_SHIELD';
  const suppressed = Number.isInteger(word) && (word & 1) !== 0 || embargo === true;
  const operandsRead = Number.isInteger(word) && typeof embargo === 'boolean';
  const wave4 = Boolean(hnsWave4Spec(input.move?.hnsMoveId));
  const unproven = !wave4 && (source.hnsRawItemId === undefined || held && !suppressed && !operandsRead);
  if (claimed && (suppressed || declared === false || source.hnsRawItemId !== undefined && !held || wave4 && declared !== true) ||
      declared === true && suppressed ||
      declared !== undefined && !unproven && declared !== (held && !suppressed && operandsRead))
    throw new Error('H&S Ability Shield state does not match the held item and its suppressors');
}

// Pinned GetBattlerHoldEffectInternal over the raw item and its live suppressors, mirroring the
// boundary's HnsHoldEffectAuthority: the resolved state, or null when the raw item is unreadable or
// the declared state/effect is not what those operands produce. A declared UNKNOWN claims nothing
// about the hold effect, so it is accepted here and refused by the callers that need the effect.
function hnsHeldItemAuthority(source, input) {
  const item = source?.hnsRawItemId;
  const effect = Number.isInteger(item) && item >= 0 ? hnsSpeedContract.holdEffects[String(item)] : undefined;
  if (effect === undefined) return null;
  const word = input.field?.hnsFieldStatuses, embargo = source.hnsEmbargo, ability = source.hnsEffectiveAbilityId;
  const abilityRead = Number.isInteger(ability) && ability >= 0 && ability <= 310;
  let expected = 'ACTIVE_EXACT';
  if (item !== 0) {
    if (Number.isInteger(word) && (word & 1) !== 0 || embargo === true) expected = 'SUPPRESSED_NONE';
    else if (!Number.isInteger(word) || embargo !== false || !abilityRead) expected = 'UNKNOWN';
    else if (ability === 103 && source.hnsGastroAcid !== true) {
      const gas = [input.attacker?.hnsNeutralizingGas, input.defender?.hnsNeutralizingGas];
      if (source.hnsGastroAcid !== false) expected = 'UNKNOWN';
      else if (effect === 'HOLD_EFFECT_ABILITY_SHIELD' || gas.every(active => active === false)) expected = 'SUPPRESSED_NONE';
      else if (!gas.includes(true)) expected = 'UNKNOWN';
    }
  }
  const state = source.hnsHoldEffectState, declared = source.hnsEffectiveHoldEffect;
  if (state === 'UNKNOWN') return declared === undefined || declared === null ? 'UNKNOWN' : null;
  return state === expected && declared === (state === 'ACTIVE_EXACT' ? effect : 'HOLD_EFFECT_NONE') ? state : null;
}

// An active Plate's serialized type and boost percentage must be the pinned item's (src/data/items.h).
// The app sends the type in upper case; anything but a string is refused, never coerced. Older request
// forms omit the raw item; an item-typed move never can.
function requireHnsPlateOperands(source) {
  if (hnsItemHoldEffect(source) !== 'HOLD_EFFECT_PLATE' || source.hnsRawItemId === undefined) return;
  const pinned = HNS_ITEM_MOVE_OPERANDS.plates[String(source.hnsRawItemId)];
  if (!pinned || typeof source.hnsItemType !== 'string' || source.hnsItemType.toLowerCase() !== pinned[0].toLowerCase() ||
      source.hnsHoldEffectParam !== pinned[1])
    throw new Error('H&S Plate operands do not match the pinned item');
}

// An observed gFieldStatuses: only the pinned STATUS_FIELD_* bits, and at most one terrain.
function hnsFieldWordValid(word) {
  const terrain = word & 0x3c0;
  return Number.isInteger(word) && word >= 0 && word <= 0xfff && (terrain & (terrain - 1)) === 0;
}

// Operands every H&S move depends on. They are checked before any strike count, immunity or other zero
// can answer, so a malformed request never returns a number.
function requireHnsSharedOperands(input) {
  // GetGlaiveRushModifier (src/battle_util.c:7481) doubles every hit on the target; it is not modelled.
  if (input.defender?.hnsGlaiveRush)
    throw new Error('H&S Glaive Rush doubles damage to the target and is not modelled');
  const word = input.field?.hnsFieldStatuses;
  if (word !== undefined && word !== null && !hnsFieldWordValid(word))
    throw new Error('H&S field statuses are outside the pinned domain');
  requireHnsPlateOperands(input.attacker);
}

// The pinned type and boost percentage of an active Gem, or null when none is held. An active Gem
// whose serialized operands disagree with the pinned item table is refused, never ignored.
function hnsActiveGem(source) {
  if (hnsItemHoldEffect(source) !== 'HOLD_EFFECT_GEMS') return null;
  const type = source.hnsItemType, param = source.hnsHoldEffectParam;
  if (typeof type !== 'string' || !Number.isInteger(param) || param < 0)
    throw new Error('H&S Gem requires its pinned item type and hold-effect parameter');
  if (source.hnsRawItemId !== undefined) {
    const pinned = HNS_ITEM_MOVE_OPERANDS.gems[String(source.hnsRawItemId)];
    if (!pinned || pinned[0].toLowerCase() !== type.toLowerCase() || pinned[1] !== param)
      throw new Error('H&S Gem operands do not match the pinned item');
  }
  return { type: type.toLowerCase(), param };
}

function hnsIdInRanges(id, ranges) {
  return ranges.split(',').some(range => {
    const [low, high = low] = range.split('-').map(Number);
    return id >= low && id <= high;
  });
}

// Pinned `item != ITEM_NONE && CanBattlerGetOrLoseItem(holder, other, item)`.
function hnsItemRemovable(item, holder, other) {
  const operands = HNS_ITEM_MOVE_OPERANDS;
  if (item === 0 || hnsIdInRanges(item, operands.neverRemovable)) return false;
  const species = holder?.hnsSpeciesId, otherSpecies = other?.hnsSpeciesId;
  if (!Number.isInteger(species) || !Number.isInteger(otherSpecies) || !Number.isInteger(holder?.hnsBaseSpeciesId))
    throw new Error('H&S item removal requires authoritative live species');
  if (operands.formChange.some(([ids, items]) => hnsIdInRanges(species, ids) && hnsIdInRanges(item, items))) return false;
  if (hnsIdInRanges(item, operands.boosterEnergy) &&
      [species, otherSpecies].some(id => hnsIdInRanges(id, operands.paradoxSpecies))) return false;
  return !(hnsIdInRanges(item, operands.ogerponMasks) && holder.hnsBaseSpeciesId === 1416);
}

function hnsWave4DescriptorValid(input, move, spec, family) {
  const m = input.move;
  return m.name?.toLowerCase() === spec.name && m.hnsMoveEffect === spec.effect &&
    (m.hnsMoveFamily === undefined || m.hnsMoveFamily === family) &&
    m.hnsFixedSingleHit === (family !== undefined) && m.hnsIsOrdinary === false &&
    (typeof spec.power === 'function' ? Number.isInteger(move.bp) && spec.power(move.bp) : move.bp === spec.power) &&
    m.hnsMakesContact === spec.makesContact && m.hnsUnknownContact === false && m.hnsUnknownPunching === false &&
    m.hnsUnknownSheerForce === false && m.hnsSheerForceAffected === (spec.sheerForce ?? false) &&
    JSON.stringify(m.hnsMoveFlags) === JSON.stringify(spec.flags ?? []) &&
    JSON.stringify(m.hnsMoveAbilityFlags) === JSON.stringify(spec.abilityFlags ?? []) &&
    input.defender?.hnsSemiInvulnerableState === 0 && input.defender?.hnsSubstitute === false;
}

// Pinned src/battle_util.c:6053-6086 GetBattlerWeight + sWeightToDamageTable / sHeatCrashPowerTable.
function hnsBattlerWeight(battler, inputBattler, abilitySuppressed) {
  const autotomize = inputBattler?.hnsAutotomizeCount;
  if (!Number.isInteger(autotomize) || autotomize !== 0)
    throw new Error('H&S weight-scaled move requires explicit integer hnsAutotomizeCount === 0');
  const speciesId = inputBattler?.hnsSpeciesId;
  if (!Number.isInteger(speciesId) || speciesId <= 0)
    throw new Error('H&S weight-scaled move requires authoritative live species ID');
  let weight = hnsSpeciesWeights.weights[String(speciesId)];
  if (!Number.isInteger(weight) || weight <= 0)
    throw new Error('H&S weight-scaled move species weight missing or zero for species ' + speciesId);
  const ability = abilitySuppressed ? '' : (battler?.ability || '');
  if (ability === 'Heavy Metal') weight *= 2;
  else if (ability === 'Light Metal') weight = Math.floor(weight / 2);
  if (inputBattler?.hnsHoldEffectState === 'UNKNOWN' &&
      (String(inputBattler?.item || battler?.item || '').toLowerCase() === 'float stone' ||
       inputBattler?.hnsEffectiveItemId === 495))
    throw new Error('H&S weight-scaled move fails closed when Float Stone hold effect state is unknown');
  if (hnsActiveHoldEffect(inputBattler, 'HOLD_EFFECT_FLOAT_STONE', 'float stone'))
    weight = Math.floor(weight / 2);
  if (weight <= 0) weight = 1;
  return weight;
}

function hnsLowKickBasePower(targetWeight) {
  if (targetWeight < 100) return 20;
  if (targetWeight < 250) return 40;
  if (targetWeight < 500) return 60;
  if (targetWeight < 1000) return 80;
  if (targetWeight < 2000) return 100;
  return 120;
}

const HNS_HEAT_CRASH_POWER_TABLE = [40, 40, 60, 80, 100, 120];
function hnsHeatCrashBasePower(attackerWeight, defenderWeight) {
  const ratio = Math.floor(attackerWeight / defenderWeight);
  return HNS_HEAT_CRASH_POWER_TABLE[Math.min(ratio, HNS_HEAT_CRASH_POWER_TABLE.length - 1)];
}

function hnsFlailBasePower(hp, maxHp) {
  const hpFraction = Math.floor((48 * hp) / maxHp);
  if (hpFraction <= 1) return 200;
  if (hpFraction <= 4) return 150;
  if (hpFraction <= 9) return 100;
  if (hpFraction <= 16) return 80;
  if (hpFraction <= 32) return 40;
  return 20;
}

// BEGIN GENERATED H&S item-move operands (tools/hns-calc-census/generate_hns_item_move_operands.py)
const HNS_ITEM_MOVE_OPERANDS = {
  fling: [[10,"81-101,233,238-244,246-249,396-397,404-417,425,433,436,442-444,449,451-454,459-460,463-464,469,472,474-477,480-482,485-486,490-491,497-499,514-581,585-589,592-593,597-599,601-602,608,613-614,618,622,625-626,629-630,632,637,639,642,644,648,650,654-659,663-664,667-668,671,673-681,798-799"],[20,"73-78,156"],[25,"590"],[30,"28-72,102-135,137-153,157-164,180-187,196-198,211-218,221-222,225-228,234,245,392,398,400,426-431,435,438,440-441,445-446,455-458,461,465-468,470-471,473,478-479,483,487,493,495,500-501,505,507-508,758-765,768-769,773,795-797,800,806-812,816-819"],[40,"395,450,494,635"],[50,"195,232,271-287,434,509,638,647"],[60,"393,401-403,418,447-448,496,506,513,584,591,615,620-621,627,643,653,669,792-794"],[65,"636"],[70,"267-270,419-424,432,439,623-624,628,646,670"],[75,"600,612,641,661"],[80,"155,219-220,223-224,229-231,235-237,292-338,462,489,492,502-504,510-511,583,609,611,660,662,665,672,801-802,829-873"],[85,"640"],[90,"250-266,394,399,488,594,605,610,616-617,634,651"],[100,"154,165-179,437,512,604,607,652,666"],[110,"595,606,619"],[120,"603,633"],[130,"136,484,631"],[150,"582,596,649"],[250,"645"]],
  naturalGift: {"514":["Fire",80],"515":["Water",80],"516":["Electric",80],"517":["Grass",80],"518":["Ice",80],"519":["Fighting",80],"520":["Poison",80],"521":["Ground",80],"522":["Flying",80],"523":["Psychic",80],"524":["Bug",80],"525":["Rock",80],"526":["Ghost",80],"527":["Dragon",80],"528":["Dark",80],"529":["Steel",80],"530":["Fire",90],"531":["Water",90],"532":["Electric",90],"533":["Grass",90],"534":["Ice",90],"535":["Fighting",90],"536":["Poison",90],"537":["Ground",90],"538":["Flying",90],"539":["Psychic",90],"540":["Bug",90],"541":["Rock",90],"542":["Ghost",90],"543":["Dragon",90],"544":["Dark",90],"545":["Steel",90],"546":["Fire",100],"547":["Water",100],"548":["Electric",100],"549":["Normal",80],"550":["Fire",80],"551":["Water",80],"552":["Electric",80],"553":["Grass",80],"554":["Ice",80],"555":["Fighting",80],"556":["Poison",80],"557":["Ground",80],"558":["Flying",80],"559":["Psychic",80],"560":["Bug",80],"561":["Rock",80],"562":["Ghost",80],"563":["Dragon",80],"564":["Dark",80],"565":["Steel",80],"566":["Fairy",80],"567":["Grass",100],"568":["Ice",100],"569":["Fighting",100],"570":["Poison",100],"571":["Ground",100],"572":["Flying",100],"573":["Psychic",100],"574":["Bug",100],"575":["Rock",100],"576":["Ghost",100],"577":["Dragon",100],"578":["Dark",100],"579":["Fairy",100],"580":["Dark",100]},
  gems: {"339":["Normal",30],"340":["Fire",30],"341":["Water",30],"342":["Electric",30],"343":["Grass",30],"344":["Ice",30],"345":["Fighting",30],"346":["Poison",30],"347":["Ground",30],"348":["Flying",30],"349":["Psychic",30],"350":["Bug",30],"351":["Rock",30],"352":["Ghost",30],"353":["Dragon",30],"354":["Dark",30],"355":["Steel",30],"356":["Fairy",30]},
  plates: {"250":["Fire",20],"251":["Water",20],"252":["Electric",20],"253":["Grass",20],"254":["Ice",20],"255":["Fighting",20],"256":["Poison",20],"257":["Ground",20],"258":["Flying",20],"259":["Psychic",20],"260":["Bug",20],"261":["Rock",20],"262":["Ghost",20],"263":["Dragon",20],"264":["Dark",20],"265":["Steel",20],"266":["Fairy",20]},
  types: {"250":"Fire","251":"Water","252":"Electric","253":"Grass","254":"Ice","255":"Fighting","256":"Poison","257":"Ground","258":"Flying","259":"Psychic","260":"Bug","261":"Rock","262":"Ghost","263":"Dragon","264":"Dark","265":"Steel","266":"Fairy","267":"Water","268":"Electric","269":"Fire","270":"Ice","271":"Fire","272":"Water","273":"Electric","274":"Grass","275":"Ice","276":"Fighting","277":"Poison","278":"Ground","279":"Flying","280":"Psychic","281":"Bug","282":"Rock","283":"Ghost","284":"Dragon","285":"Dark","286":"Steel","287":"Fairy"},
  neverRemovable: "199-210,357-391,581",
  boosterEnergy: "764",
  ogerponMasks: "803-805",
  paradoxSpecies: "1376-1387,1398-1399,1406-1407,1427-1430",
  formChange: [["483,1069","792"],["484,1070","794"],["487,1071","793"],["493,1073-1089","250-266,358-374"],["649,1108-1111","267-270"],["773,1176-1192","271-287"],["888,1227","288"],["889,1228","289"],["1416","803-805"],["1417","803,805"],["1418","803-804"],["1419","804-805"]]
};
// END GENERATED H&S item-move operands

// One source-backed IsMoveMakingContact decision shared by Tough Claws and Fluffy.
// Shell Side Arm is EFFECT_SHELL_SIDE_ARM and remains outside the ordinary request gate.
function hnsContactAuthority(move, attacker, input) {
  const id = input.move?.hnsMoveId;
  if (!Number.isInteger(id) || !(Boolean(HNS_ESCALATING_SPECS[id]) && input.move?.hnsMoveFamily === 'ESCALATING_THREE_HIT' && input.move?.hnsMoveEffect === HNS_ESCALATING_SPECS[id].effect ||
      input.move?.hnsScaleShot === true && input.move?.hnsMoveFamily === 'VARIABLE_MULTI_HIT_SCALE_SHOT' && hnsMoveMetadata.moves[String(id)]?.scaleShot === true || input.move?.hnsVariableMultiHitPlain === true && input.move?.hnsMoveFamily === 'VARIABLE_MULTI_HIT_PLAIN' && hnsMoveMetadata.moves[String(id)]?.variableMultiHitPlain === true || input.move?.hnsFixedRepeatedStrike === true && input.move?.hnsMoveFamily === 'FIXED_TWO_HIT_PLAIN' && hnsMoveMetadata.moves[String(id)]?.fixedTwoHitPlain === true || input.move?.hnsIsOrdinary === true && input.move?.hnsMoveEffect === 'EFFECT_HIT' ||
      Boolean(HNS_ITEM_MOVE_SPECS[id]) && input.move?.hnsFixedSingleHit === false && input.move?.hnsMoveEffect === HNS_ITEM_MOVE_SPECS[id].effect ||
      input.move?.hnsFixedSingleHit === true && (input.move?.hnsMoveEffect === 'EFFECT_RECOIL' ||
        Boolean(HNS_ALWAYS_CRIT_SPECS[id]) && input.move?.hnsMoveEffect === HNS_ALWAYS_CRIT_SPECS[id].effect && (input.move?.hnsMoveFamily === undefined || input.move?.hnsMoveFamily === 'FIXED_SINGLE_HIT_ALWAYS_CRIT') ||
        Boolean(HNS_LIVE_CONDITION_SPECS[id]) && input.move?.hnsMoveEffect === HNS_LIVE_CONDITION_SPECS[id].effect && (input.move?.hnsMoveFamily === undefined || input.move?.hnsMoveFamily === 'FIXED_SINGLE_HIT_LIVE_CONDITION') ||
        Boolean(HNS_RANDOM_POWER_SPECS[id]) && input.move?.hnsMoveEffect === HNS_RANDOM_POWER_SPECS[id].effect && (input.move?.hnsMoveFamily === undefined || input.move?.hnsMoveFamily === 'FIXED_SINGLE_HIT_RANDOM_POWER') ||
        input.move?.hnsMoveEffect === 'EFFECT_SEMI_INVULNERABLE' && input.move?.hnsSemiInvulnerablePreview === true &&
          input.move?.hnsMoveFamily === 'FIXED_SINGLE_HIT_SEMI_INVULNERABLE_PREVIEW' &&
          hnsMoveMetadata.moves[String(id)]?.semiInvulnerablePreview === true ||
        input.move?.hnsMoveEffect === 'EFFECT_HIT_ESCAPE' && input.move?.hnsMoveFamily === 'FIXED_SINGLE_HIT_ESCAPE' && hnsMoveMetadata.moves[String(id)]?.fixedSingleHitEscape === true ||
        input.move?.hnsMoveEffect === 'EFFECT_RAPID_SPIN' && input.move?.hnsMoveFamily === 'FIXED_SINGLE_HIT_RAPID_SPIN' && hnsMoveMetadata.moves[String(id)]?.fixedSingleHitRapidSpin === true ||
        id === 794 && input.move?.hnsMoveEffect === 'EFFECT_RAPID_SPIN' && (input.move?.hnsMoveFamily === undefined || input.move?.hnsMoveFamily === 'FIXED_SINGLE_HIT_MORTAL_SPIN') ||
        Boolean(HNS_FIXED_DAMAGE_SPECS[id]) && input.move?.hnsMoveEffect === HNS_FIXED_DAMAGE_SPECS[id].effect && (input.move?.hnsMoveFamily === undefined || input.move?.hnsMoveFamily === 'FIXED_SINGLE_HIT_FIXED_DAMAGE') ||
        Boolean(HNS_HP_SCALED_SPECS[id]) && input.move?.hnsMoveEffect === HNS_HP_SCALED_SPECS[id].effect && (input.move?.hnsMoveFamily === undefined || input.move?.hnsMoveFamily === 'FIXED_SINGLE_HIT_HP_SCALED') ||
        Boolean(HNS_SITUATIONAL_SPECS[id]) && input.move?.hnsMoveEffect === HNS_SITUATIONAL_SPECS[id].effect && (input.move?.hnsMoveFamily === undefined || input.move?.hnsMoveFamily === 'FIXED_SINGLE_HIT_SITUATIONAL') ||
        Boolean(HNS_WEIGHT_SCALED_SPECS[id]) && (input.move?.hnsMoveEffect === HNS_WEIGHT_SCALED_SPECS[id].effect || (HNS_WEIGHT_SCALED_SPECS[id].allowNullEffect && input.move?.hnsMoveEffect === undefined)) && (input.move?.hnsMoveFamily === undefined || input.move?.hnsMoveFamily === 'FIXED_SINGLE_HIT_WEIGHT_SCALED') ||
        Boolean(HNS_PSYSHOCK_SPECS[id]) && input.move?.hnsMoveEffect === HNS_PSYSHOCK_SPECS[id].effect && (input.move?.hnsMoveFamily === undefined || input.move?.hnsMoveFamily === 'FIXED_SINGLE_HIT_PSYSHOCK') ||
        Boolean(HNS_CROSS_STAT_ATTACK_SPECS[id]) && input.move?.hnsMoveEffect === HNS_CROSS_STAT_ATTACK_SPECS[id].effect && (input.move?.hnsMoveFamily === undefined || input.move?.hnsMoveFamily === 'FIXED_SINGLE_HIT_CROSS_STAT_ATTACK') ||
        Boolean(HNS_POST_DAMAGE_EFFECT_SPECS[id]) && input.move?.hnsMoveEffect === HNS_POST_DAMAGE_EFFECT_SPECS[id].effect && (input.move?.hnsMoveFamily === undefined || input.move?.hnsMoveFamily === 'FIXED_SINGLE_HIT_POST_DAMAGE_EFFECT') ||
        Boolean(HNS_IGNORE_DEF_STAGES_SPECS[id]) && input.move?.hnsMoveEffect === HNS_IGNORE_DEF_STAGES_SPECS[id].effect && (input.move?.hnsMoveFamily === undefined || input.move?.hnsMoveFamily === 'FIXED_SINGLE_HIT_IGNORE_DEF_STAGES') ||
        Boolean(HNS_TARGET_HP_SCALED_SPECS[id]) && input.move?.hnsMoveEffect === HNS_TARGET_HP_SCALED_SPECS[id].effect && (input.move?.hnsMoveFamily === undefined || input.move?.hnsMoveFamily === 'FIXED_SINGLE_HIT_TARGET_HP_SCALED') ||
        id === HNS_FACADE_SPEC.id && input.move?.hnsMoveEffect === HNS_FACADE_SPEC.effect && (input.move?.hnsMoveFamily === undefined || input.move?.hnsMoveFamily === 'FIXED_SINGLE_HIT_FACADE') ||
        Boolean(HNS_SOLAR_SPECS[id]) && input.move?.hnsMoveEffect === HNS_SOLAR_SPECS[id].effect && (input.move?.hnsMoveFamily === undefined || input.move?.hnsMoveFamily === 'FIXED_SINGLE_HIT_SOLAR') ||
        Boolean(HNS_CHARGE_PREVIEW_SPECS[id]) && input.move?.hnsMoveEffect === HNS_CHARGE_PREVIEW_SPECS[id].effect && (input.move?.hnsMoveFamily === undefined || input.move?.hnsMoveFamily === 'FIXED_SINGLE_HIT_CHARGE_PREVIEW') ||
        Boolean(HNS_EXACT_FORMULA_SPECS[id]) && input.move?.hnsMoveEffect === HNS_EXACT_FORMULA_SPECS[id].effect && (input.move?.hnsMoveFamily === undefined || input.move?.hnsMoveFamily === 'FIXED_SINGLE_HIT_EXACT_FORMULA') ||
        input.move?.hnsMoveEffect === 'EFFECT_ROLLOUT' && input.move?.hnsMoveFamily === 'FIXED_SINGLE_HIT_ROLLOUT' && hnsMoveMetadata.moves[String(id)]?.fixedSingleHitRollout === true ||
        input.move?.hnsMoveEffect === 'EFFECT_ELECTRO_BALL' && input.move?.hnsMoveFamily === 'FIXED_SINGLE_HIT_ELECTRO_BALL' && hnsMoveMetadata.moves[String(id)]?.fixedSingleHitElectroBall === true ||
        input.move?.hnsMoveEffect === 'EFFECT_GYRO_BALL' && input.move?.hnsMoveFamily === 'FIXED_SINGLE_HIT_GYRO_BALL' && hnsMoveMetadata.moves[String(id)]?.fixedSingleHitGyroBall === true ||
        input.move?.hnsMoveEffect === 'EFFECT_BRINE' && input.move?.hnsMoveFamily === 'FIXED_SINGLE_HIT_BRINE' && hnsMoveMetadata.moves[String(id)]?.fixedSingleHitBrine === true ||
        input.move?.hnsMoveEffect === 'EFFECT_BELCH' && input.move?.hnsMoveFamily === 'FIXED_SINGLE_HIT_BELCH' && hnsMoveMetadata.moves[String(id)]?.belchEligibility === true ||
        input.move?.hnsMoveEffect === 'EFFECT_ABSORB' && input.move?.hnsIsDrain === true ||
        input.move?.hnsMoveEffect === 'EFFECT_EARTHQUAKE' && input.move?.hnsIsEarthquake === true ||
        input.move?.hnsMoveEffect === 'EFFECT_HIT' && input.move?.hnsIsUnderwater === true && [57,250].includes(id) ||
        input.move?.hnsMoveEffect === 'EFFECT_HIT' && input.move?.hnsIsExplosion === true && [120,153].includes(input.move?.hnsMoveId))) ||
      (id !== 252 && (input.move?.hnsUnknownContact === true || typeof input.move?.hnsMakesContact !== 'boolean'))) return null;
  const makesContact = id === 252 ? true : input.move.hnsMakesContact;
  if (!makesContact) return false;
  const flags = new Set(input.move?.hnsMoveAbilityFlags || []);
  if (input.move?.hnsUnknownPunching === true || typeof attacker.ability !== 'string' || !attacker.ability)
    return null;
  const itemId = input.attacker?.hnsEffectiveItemId;
  if (flags.has('punchingMove')) {
    if (input.attacker?.hnsHoldEffectState === 'UNKNOWN') return null;
    if (hnsActiveHoldEffect(input.attacker, 'HOLD_EFFECT_PUNCHING_GLOVE', 'punching glove')) return false;
    if (input.attacker?.hnsHoldEffectState === undefined) {
      const item = String(attacker.item || '').toLowerCase();
      if (itemId === undefined && !item) return null;
    }
  }
  if (attacker.ability === 'Long Reach') return false;
  return true;
}

// gChosenMoveByBattler is only written from the battler's own slots, which equal its party record
// unless it transformed or knows Mimic, Sketch or a move that calls one (Mirror Move). An uncommitted
// (MOVE_NONE) selection is harmless only when none of those moves can be Beak Blast.
function hnsSelectableMovesExcludeBeakBlast(defender) {
  const moves = defender?.hnsRecordMoves;
  const barred = [...hnsStrikeRoleStability.beakBlastMoveIds, ...hnsStrikeRoleStability.moveSlotRewritingMoveIds];
  return defender?.hnsTransformed === false && Array.isArray(moves) && moves.length === 4 &&
    moves.every(id => Number.isInteger(id) && id >= 0 && id < hnsRepeatedStrikeContract.movesCount && !barred.includes(id)) &&
    moves.some(id => id !== 0);
}

// gAccuracyStageRatios (src/battle_script_commands.c:848), stages -6..+6.
const HNS_ACCURACY_STAGE_RATIOS = [[33, 100], [36, 100], [43, 100], [50, 100], [60, 100], [75, 100], [1, 1],
  [133, 100], [166, 100], [2, 1], [233, 100], [133, 50], [3, 1]];
// Abilities whose accuracy effect is not modelled. Attacker: Compound Eyes, Illuminate, Unaware, Victory Star,
// Ripen, Mind's Eye. Defender: Sand Veil, Tangled Feet, Snow Cloak, Unaware. Both: Cloud Nine, Air Lock.
const HNS_UNMODELLED_ACCURACY_ABILITIES = [[14, 35, 109, 162, 247, 300, 13, 76], [8, 77, 81, 109, 13, 76]];

// Every operand a growing-strike move must have observed, however its strike count is decided. A sure hit
// never excuses an unread one: the stages also scale the damage, and Glaive Rush doubles it. Fog refuses.
function hnsGrowingStrikeOperandsRead(input) {
  const a = input.attacker, d = input.defender, weather = input.field?.hnsWeatherWord;
  return [a, d].every(s => Number.isInteger(s?.hnsEffectiveAbilityId) && typeof s.hnsGastroAcid === 'boolean' &&
      typeof s.hnsNeutralizingGas === 'boolean' && typeof s.hnsAbilityShield === 'boolean' &&
      typeof s.hnsEffectiveHoldEffect === 'string' && Array.isArray(s.statStages) && s.statStages.length >= 8 &&
      s.statStages.every(v => Number.isInteger(v) && v >= -6 && v <= 6)) &&
    [a.hnsSureHitOnDefender, a.hnsUsedMicleBerry, d.hnsTelekinesis, d.hnsForesight, d.hnsMiracleEye]
      .every(flag => typeof flag === 'boolean') && d.hnsGlaiveRush === false &&
    Number.isInteger(weather) && weather >= 0 && weather <= 0xffff && (weather & 0x100) === 0 &&
    hnsFieldWordValid(input.field?.hnsFieldStatuses);
}

// Pinned CanMoveSkipAccuracyCalc and GetTotalAccuracy (src/battle_util.c:10372,10441) for a move that rolls
// accuracy on every strike: true when no strike can miss, false when every strike can, null when an operand
// is not modelled. RandomPercentage always succeeds from 100 up. hnsGrowingStrikeOperandsRead must hold.
function hnsEveryStrikeConnects(input, move, baseAccuracy) {
  const a = input.attacker, d = input.defender, sources = [a, d], word = input.field.hnsFieldStatuses;
  const gasActive = sources.some(s => s.hnsNeutralizingGas && !s.hnsGastroAcid);
  const [attackerAbility, defenderAbility] = sources.map(s => gasActive && !s.hnsAbilityShield ? 0 : s.hnsEffectiveAbilityId);
  if (d.hnsEffectiveHoldEffect === 'HOLD_EFFECT_EVASION_UP' ||
      HNS_UNMODELLED_ACCURACY_ABILITIES[0].includes(attackerAbility) ||
      HNS_UNMODELLED_ACCURACY_ABILITIES[1].includes(defenderAbility)) return null;
  // No Guard is not breakable, so a Mold Breaker attacker does not remove the target's.
  if (a.hnsSureHitOnDefender || d.hnsTelekinesis || attackerAbility === 99 || defenderAbility === 99) return true;

  const evasion = attackerAbility === 51 || d.hnsForesight || d.hnsMiracleEye ? 0 : d.statStages[7];
  const [dividend, divisor] = HNS_ACCURACY_STAGE_RATIOS[Math.max(-6, Math.min(6, a.statStages[6] - evasion)) + 6];
  let accuracies = [Math.floor(dividend * baseAccuracy / divisor)];
  const scale = (numerator, denominator) => accuracies.map(v => Math.floor(v * numerator / denominator));
  if (attackerAbility === 55 && move.category === 'Physical') accuracies = scale(80, 100); // Hustle
  if (a.hnsEffectiveHoldEffect === 'HOLD_EFFECT_WIDE_LENS') accuracies = scale(110, 100);
  // Zoom Lens works only if the target has already acted, which is not known here: keep both.
  if (a.hnsEffectiveHoldEffect === 'HOLD_EFFECT_ZOOM_LENS') accuracies = [...accuracies, ...scale(120, 100)];
  if (a.hnsUsedMicleBerry) accuracies = scale(120, 100);
  if ((word & 0x20) !== 0) accuracies = scale(5, 3); // Gravity
  return accuracies.every(v => v >= 100) ? true : accuracies.every(v => v < 100) ? false : null;
}

// Recompute from boundary-owned operands; a caller's sequenceStable flag is never authority.
function hnsRepeatedStrikeAuthority(gen, input, attacker, defender, move, field) {
  if (input.typeSystem !== 'hns_2_0_5') return null;
  const m = input.move, escalating = HNS_ESCALATING_SPECS[m?.hnsMoveId];
  const metadata = escalating || hnsMoveMetadata.moves[String(m?.hnsMoveId)];
  const fixed = metadata?.fixedTwoHitPlain === true;
  const scaleShot = metadata?.scaleShot === true;
  const variable = metadata?.variableMultiHitPlain === true || scaleShot || Boolean(escalating);
  const familyHint = ['ESCALATING_THREE_HIT', 'FIXED_TWO_HIT_PLAIN', 'VARIABLE_MULTI_HIT_PLAIN', 'VARIABLE_MULTI_HIT_SCALE_SHOT'].includes(m?.hnsMoveFamily) ||
    m?.hnsFixedRepeatedStrike === true || m?.hnsVariableMultiHitPlain === true || m?.hnsScaleShot === true;
  const named = Object.values(hnsMoveMetadata.moves).find(v =>
    (v.fixedTwoHitPlain || v.variableMultiHitPlain || v.scaleShot) && v.name.toLowerCase() === m?.name?.toLowerCase());
  if (!fixed && !variable && !named && !familyHint) return null;
  if (Number(fixed) + Number(metadata?.variableMultiHitPlain === true) + Number(scaleShot) + Number(Boolean(escalating)) !== 1)
    throw new Error('H&S repeated-strike move family is not source-authorized');
  const family = escalating ? 'ESCALATING_THREE_HIT' : fixed ? 'FIXED_TWO_HIT_PLAIN' : scaleShot ? 'VARIABLE_MULTI_HIT_SCALE_SHOT' : 'VARIABLE_MULTI_HIT_PLAIN';
  const descriptorValid = escalating
    ? m.name === escalating.name && m.hnsMoveFamily === family && m.hnsMoveEffect === escalating.effect &&
      m.hnsFixedRepeatedStrike === undefined && m.hnsVariableMultiHitPlain === undefined && m.hnsScaleShot === undefined
    : fixed
    ? m.name?.toLowerCase() === metadata.name.toLowerCase() && m.hnsMoveFamily === family &&
      m.hnsMoveEffect === metadata.effect && m.hnsFixedRepeatedStrike === true &&
      m.hnsSourceType === metadata.type && m.hnsSourceCategory === metadata.category &&
      m.hnsSourceTarget === metadata.target && m.hnsSourcePriority === metadata.priority &&
      m.hnsSourceStrikeCount === 2 && m.hnsMultiHit === false
    : scaleShot
    ? m.name?.toLowerCase() === metadata.name.toLowerCase() && m.hnsMoveFamily === family && m.hnsScaleShot === true &&
      m.hnsDescriptorSha256 === metadata.descriptorSha256 && m.hnsSourceName === metadata.name &&
      m.hnsSourcePower === metadata.power && m.hnsSourceType === metadata.type &&
      m.hnsSourceCategory === metadata.category && m.hnsSourceAccuracy === metadata.accuracy &&
      m.hnsSourcePp === metadata.pp && m.hnsSourceTarget === metadata.target &&
      m.hnsSourcePriority === metadata.priority && m.hnsMoveEffect === metadata.effect && metadata.effect === 'EFFECT_HIT' &&
      metadata.postSequenceTimingSha256 === '2fb16df90c8ce3fcc8f441154bd00493485405db9668226ef639c483497c7f39' &&
      m.hnsSourceStrikeCount === null && m.hnsMultiHit === true && m.hnsFixedRepeatedStrike === false &&
      metadata.strikeCount === null && metadata.multiHit === true && metadata.makesContact === false &&
      metadata.punchingMove === false && metadata.ballisticMove === false && metadata.sheerForceAffected === false &&
      m.hnsMakesContact === metadata.makesContact && m.hnsUnknownContact === false && m.hnsUnknownPunching === false &&
      m.hnsSheerForceAffected === metadata.sheerForceAffected && m.hnsUnknownSheerForce === false &&
      JSON.stringify(m.hnsMoveAbilityFlags || []) === JSON.stringify(metadata.abilityFlags) &&
      JSON.stringify(m.hnsSourceAdditionalEffects) === JSON.stringify(metadata.additionalEffects) &&
      JSON.stringify(m.hnsSourcePreAttackEffects) === JSON.stringify(metadata.preAttackEffects) &&
      m.hnsVariableMultiHitPlain !== true
    : m.name?.toLowerCase() === metadata.name.toLowerCase() && m.hnsMoveFamily === family &&
      m.hnsVariableMultiHitPlain === true && m.hnsDescriptorSha256 === metadata.descriptorSha256 &&
      m.hnsSourceName === metadata.name && m.hnsSourcePower === metadata.power &&
      m.hnsSourceType === metadata.type && m.hnsSourceCategory === metadata.category &&
      m.hnsSourceAccuracy === metadata.accuracy && m.hnsSourcePp === metadata.pp &&
      m.hnsSourceTarget === metadata.target && m.hnsSourcePriority === metadata.priority &&
      m.hnsSourceStrikeCount === null && m.hnsMultiHit === true && m.hnsFixedRepeatedStrike === false &&
      JSON.stringify(m.hnsSourceAdditionalEffects) === JSON.stringify(metadata.additionalEffects) &&
      JSON.stringify(m.hnsSourcePreAttackEffects) === JSON.stringify(metadata.preAttackEffects);
  const counts = (() => {
    if (fixed) return {mode: 'FIXED_TWO', values: [2]};
    const abilityId = input.attacker?.hnsEffectiveAbilityId;
    const abilityName = hnsSpeedContract.abilities[String(abilityId)];
    const rules = hnsRepeatedStrikeContract.variableMultiHitCountRules;
    if (!rules || rules.configMacro !== 'B_MULTI_HIT_CHANCE' || rules.latestGeneration !== 9 ||
        JSON.stringify(rules.precedence) !== JSON.stringify(['SKILL_LINK', 'LOADED_DICE', 'ORDINARY_RANDOM'])) return null;
    if (!Number.isInteger(abilityId) || abilityName !== attacker.ability) return null;
    if (escalating && !hnsGrowingStrikeOperandsRead(input)) return null;
    if (abilityId === 92) {
      const a = input.attacker, d = input.defender;
      if (a.hnsGastroAcid === true || typeof a.hnsGastroAcid !== 'boolean' || typeof d?.hnsGastroAcid !== 'boolean' ||
          typeof a.hnsNeutralizingGas !== 'boolean' || typeof d.hnsNeutralizingGas !== 'boolean' ||
          typeof a.hnsAbilityShield !== 'boolean') return null;
      const gasActive = a.hnsNeutralizingGas && !a.hnsGastroAcid || d.hnsNeutralizingGas && !d.hnsGastroAcid;
      if (!gasActive || a.hnsAbilityShield) return {mode: 'SKILL_LINK', values: escalating ? [3] : rules.skillLink.nominalCounts};
    }
    const hold = input.attacker?.hnsEffectiveHoldEffect;
    if (typeof hold !== 'string') return null;
    if (hold === 'HOLD_EFFECT_LOADED_DICE') return {mode: 'LOADED_DICE', values: escalating ? [3] : rules.loadedDice.nominalCounts};
    // Every strike rolls accuracy again, so a miss can end the move after one or two strikes unless none can miss.
    if (escalating) {
      const connects = hnsEveryStrikeConnects(input, move, escalating.accuracy);
      return connects === null ? null : connects ? {mode: 'SURE_HIT', values: [3]} : {mode: 'ACCURACY_PER_STRIKE', values: [1, 2, 3]};
    }
    return {mode: 'ORDINARY_RANDOM', values: rules.ordinary.nominalCounts};
  })();
  const countClaimValid = fixed
    ? input.hnsRepeatedStrikeCountMode === undefined && input.hnsRepeatedStrikeNominalCounts === undefined ||
      input.hnsRepeatedStrikeCountMode === counts?.mode && JSON.stringify(input.hnsRepeatedStrikeNominalCounts) === JSON.stringify(counts?.values)
    : input.hnsRepeatedStrikeCountMode === counts?.mode && JSON.stringify(input.hnsRepeatedStrikeNominalCounts) === JSON.stringify(counts?.values);
  if (!descriptorValid || !counts || !countClaimValid ||
      m.hnsMoveEffect !== metadata.effect || m.hnsFixedSingleHit !== false || m.hnsIsOrdinary !== false ||
      typeof m.isCrit !== 'boolean' || m.overrides?.basePower !== metadata.power || move.bp !== metadata.power ||
      m.hnsMakesContact !== metadata.makesContact || m.hnsSheerForceAffected !== metadata.sheerForceAffected ||
      m.hnsUnknownContact !== false || m.hnsUnknownPunching !== false || m.hnsUnknownSheerForce !== false ||
      JSON.stringify(m.hnsMoveFlags) !== JSON.stringify(metadata.immunityFlags) ||
      JSON.stringify(m.hnsMoveAbilityFlags) !== JSON.stringify(metadata.abilityFlags) ||
      JSON.stringify(m.hnsUnknownMoveFlags || []) !== JSON.stringify([]) ||
      JSON.stringify(m.hnsUnknownMoveAbilityFlags || []) !== JSON.stringify([]) ||
      normalizeGameType(field.gameType) !== 'Singles' || input.hnsObservedBattlersCount !== 2 ||
      input.hnsRepeatedStrikePhaseSettled !== true || input.defender?.hnsSemiInvulnerableState !== 0 ||
      input.defender?.hnsSubstitute !== false || input.attacker?.hnsSubstitute !== false || input.attacker?.hnsEndured !== false || input.defender?.hnsEndured !== false ||
      input.repeatedStrike !== undefined || m.repeatedStrike !== undefined || input.sequenceStable !== undefined || m.sequenceStable !== undefined ||
      input.hnsScaleShotCompletion !== undefined || m.hnsScaleShotCompletion !== undefined ||
      input.hnsPostSequenceStages !== undefined || m.hnsPostSequenceStages !== undefined ||
      input.hnsRepeatedStrikeDistribution !== undefined || input.hnsRepeatedStrikeWeights !== undefined ||
      input.hnsRepeatedStrikeProbabilities !== undefined || input.hnsRepeatedStrikeStable !== undefined ||
      m.hnsRepeatedStrikeStable !== undefined || m.hnsSequenceStable !== undefined ||
      m.hnsRepeatedStrikeCountMode !== undefined || m.hnsRepeatedStrikeNominalCounts !== undefined)
    throw new Error('H&S repeated-strike descriptor, count, or execution authority invalid');
  const sourceType = metadata.type.replace('TYPE_', '').toLowerCase().replace(/^./, c => c.toUpperCase());
  let expectedType = sourceType;
  const id = input.attacker.hnsEffectiveAbilityId;
  const ateTypes = {174: 'Ice', 182: 'Fairy', 184: 'Flying', 206: 'Electric'};
  const ateBoost = id === 96 || sourceType === 'Normal' && ateTypes[id] !== undefined;
  if (id === 96) expectedType = 'Normal';
  else if (sourceType === 'Normal' && ateTypes[id]) expectedType = ateTypes[id];
  const fieldWord = input.field?.hnsFieldStatuses;
  if (input.gen !== 3 || !hnsFieldWordValid(fieldWord) ||
      typeof input.hnsRepeatedStrikeElectrified !== 'boolean' || input.attacker.hnsActiveGimmick !== 0 || input.defender.hnsActiveGimmick !== 0 ||
      !['PER_MOVE_SPLIT', 'TYPE_BASED'].includes(input.hnsRepeatedStrikeOptionStyle))
    throw new Error('H&S repeated-strike type/category operands unknown');
  if (input.hnsRepeatedStrikeElectrified || expectedType === 'Normal' && (fieldWord & 0x400) !== 0) expectedType = 'Electric';
  // The existing Gen III Move type-category table supplies the reviewed type-based mode.
  const expectedCategory = input.hnsRepeatedStrikeOptionStyle === 'TYPE_BASED'
    ? new Move(gen, 'Tackle', {overrides: {type: expectedType}}).category
    : metadata.category.replace('DAMAGE_CATEGORY_', '').toLowerCase().replace(/^./, c => c.toUpperCase());
  if (m.overrides.type !== expectedType || m.overrides.category !== expectedCategory || m.overrides.ateBoost !== ateBoost ||
      move.type !== expectedType || move.category !== expectedCategory)
    throw new Error('H&S repeated-strike effective type/category forged');
  const hp = input.defender.hpAtHit, max = input.defender.maxHpAtHit;
  if (!Number.isInteger(hp) || !Number.isInteger(max) || max < 1 || max > 65535 || hp < 1 || hp > max || input.defender.hp !== hp || input.defender.maxHP !== max ||
      !Number.isInteger(input.attacker.hp) || !Number.isInteger(input.attacker.maxHP) || input.attacker.maxHP > 65535 || input.attacker.hp < 1 || input.attacker.hp > input.attacker.maxHP || !Number.isInteger(input.attacker.status1) || (input.attacker.status1 & 0x27) !== 0)
    throw new Error('H&S fixed-two authoritative HP invalid');
  for (const [source, battler] of [[input.attacker, attacker], [input.defender, defender]]) {
    const status = source.status1, primary = status & 0x10ff, sleep = primary & 7, other = primary & ~7;
    if (!Number.isInteger(status) || status < 0 || status > 0x1fff ||
        (status & 0xf00) !== 0 && (status & 0x80) === 0 || (sleep ? other !== 0 : (other & (other - 1)) !== 0))
      throw new Error('H&S repeated-strike status word invalid');
    const id = source?.hnsEffectiveAbilityId;
    const rawItem = source.hnsRawItemId, rawEffect = hnsSpeedContract.holdEffects[String(rawItem)];
    const fieldWord = input.field?.hnsFieldStatuses;
    const magicRoom = Number.isInteger(fieldWord) && (fieldWord & 1) !== 0;
    const klutzSuppressesItem = id === 103 && source.hnsGastroAcid === false;
    const holdSuppressed = magicRoom || source.hnsEmbargo === true || klutzSuppressesItem;
    const abilityShield = rawEffect === 'HOLD_EFFECT_ABILITY_SHIELD' && !magicRoom && source.hnsEmbargo === false;
    if (!Number.isInteger(rawItem) || rawEffect === undefined || !Number.isInteger(fieldWord) ||
        typeof source.hnsEmbargo !== 'boolean' || typeof source.hnsGastroAcid !== 'boolean' ||
        typeof source.hnsNeutralizingGas !== 'boolean' || source.hnsAbilityShield !== abilityShield ||
        (source.hnsHoldEffectState === 'ACTIVE_EXACT'
          ? rawEffect !== source.hnsEffectiveHoldEffect || holdSuppressed
          : source.hnsHoldEffectState !== 'SUPPRESSED_NONE' || source.hnsEffectiveHoldEffect !== 'HOLD_EFFECT_NONE' || !holdSuppressed))
      throw new Error('H&S repeated-strike effective item authority forged or unread');
    const variableSuppressionAbility = !fixed && (id === 103 || id === 256);
    const attackerStable = source === input.attacker && hnsStrikeRoleStability.attackerStableAbilityIds.includes(id);
    if (!hnsRepeatedStrikeContract.stableAbilityIds.includes(id) && !variableSuppressionAbility && !attackerStable ||
        resolveAbility(hnsSpeedContract.abilities[String(id)], true) !== battler.ability ||
        !['ACTIVE_EXACT', 'SUPPRESSED_NONE'].includes(source.hnsHoldEffectState) ||
        !hnsRepeatedStrikeContract.stableHoldEffects.includes(source.hnsEffectiveHoldEffect) &&
        !hnsStrikeHoldEffectStability[source === input.attacker ? 'attackerStableHoldEffects' : 'targetStableHoldEffects']
          .includes(source.hnsEffectiveHoldEffect))
      throw new Error('H&S repeated-strike reaction unknown or unsupported');
  }
  const attackerAbilityId = input.attacker.hnsEffectiveAbilityId;
  if (variable) {
    const sources = [input.attacker, input.defender];
    if (sources.some(source => source.hnsGastroAcid === true && source.hnsEffectiveAbilityId !== 0))
      throw new Error('H&S Gastro Acid suppression contradicts effective ability');
    const gasActive = sources.some(source => source.hnsNeutralizingGas === true && source.hnsGastroAcid !== true);
    const gasSourceObserved = sources.some(source => source.hnsNeutralizingGas === true &&
      source.hnsGastroAcid !== true && source.hnsEffectiveAbilityId === 256);
    if (gasActive && !gasSourceObserved)
      throw new Error('H&S Neutralizing Gas source is inconsistent with effective ability authority');
  }
  const contact = hnsContactAuthority(move, attacker, input);
  if (contact === null) throw new Error('H&S repeated-strike contact unknown');
  if (contact && !hnsActiveHoldEffect(input.attacker, 'HOLD_EFFECT_PROTECTIVE_PADS', 'protective pads')) {
    const chosen = input.defender.hnsChosenMove, protect = input.defender.hnsProtectedMethod;
    if (!Number.isInteger(chosen) || chosen < 0 || chosen >= hnsRepeatedStrikeContract.movesCount || protect !== 0 ||
        chosen === hnsRepeatedStrikeContract.beakBlastMoveId || chosen === 0 && !hnsSelectableMovesExcludeBeakBlast(input.defender))
      throw new Error('H&S repeated-strike contact reaction state unknown or active');
  }
  return {hp, fixed, counts, family, escalatingPower: escalating?.power ?? null};
}

// `laterResponses` are strikes 2 and up when each has its own power; otherwise every strike repeats the first.
function hnsRepeatedStrikeResponse(response, authority, crit, maxHP, laterResponses = []) {
  const hp = authority.hp;
  const strikeRolls = [response, ...laterResponses].map(strike => {
    const rolls = strike.maxDamage === 0 ? Array(16).fill(0) : strike.damage;
    if (!Array.isArray(rolls) || rolls.length !== 16 || rolls.some(x => !Number.isInteger(x) || x < 0))
      throw new Error('H&S repeated-strike first rolls invalid');
    return rolls;
  });
  const rolls = strikeRolls[0], bounds = strikeRolls.map(list => [Math.min(...list), Math.max(...list)]);
  const damaging = response.maxDamage !== 0 && bounds[0][1] > 0;
  const totals = authority.counts.values.map(n => {
    const strikes = Array.from({length: n}, (_, i) => bounds[laterResponses.length ? i : 0]);
    const sum = side => strikes.reduce((total, strike) => total + strike[side], 0);
    const hits = side => {
      let total = 0;
      const index = strikes.findIndex(strike => (total += strike[side]) >= hp);
      return !damaging ? 0 : index < 0 ? n : index + 1;
    };
    return {nominalCount: n, minHpLoss: Math.min(hp, sum(0)), maxHpLoss: Math.min(hp, sum(1)),
      minExecutedHits: hits(1), maxExecutedHits: hits(0)};
  });
  const minimum = Math.min(...totals.map(total => total.minHpLoss));
  const maximum = Math.max(...totals.map(total => total.maxHpLoss));
  return {...response, defenderMaxHP: maxHP, damage: [], range: [], minDamage: minimum, maxDamage: maximum,
    desc: laterResponses.length ? 'Three-strike move with growing power; conditional on connecting from the observed state' :
      authority.fixed ? 'Fixed two-hit move; conditional on connecting from the observed state' :
      'Random-count multi-hit move; conditional on connecting from the observed state',
    repeatedStrike: {nominalCounts: authority.counts.values, firstStrikeRolls: rolls, totals,
      ...(laterResponses.length ? {laterStrikeRolls: strikeRolls.slice(1)} : {}),
      assumptions: [crit ? 'All executed strikes critical' : 'All executed strikes noncritical',
        'Conditional on successful connection from unchanged observed operands, including chosen move/protection; no intervening action before the selected move',
        'Independent damage rolls; interval endpoints do not imply every interior value is reachable'],
      totalUnavailableReasons: []}};
}

function validateSemiInvulnerablePreview(input, move, gameType, semiState) {
  const m = input.move, id = m?.hnsMoveId, metadata = hnsMoveMetadata.moves[String(id)];
  const claims = m?.hnsSemiInvulnerablePreview === true ||
    m?.hnsMoveFamily === 'FIXED_SINGLE_HIT_SEMI_INVULNERABLE_PREVIEW' ||
    m?.hnsMoveEffect === 'EFFECT_SEMI_INVULNERABLE';
  if (!claims && metadata?.semiInvulnerablePreview !== true) return false;
  const valid = metadata?.semiInvulnerablePreview === true &&
    metadata.family === 'FIXED_SINGLE_HIT_SEMI_INVULNERABLE_PREVIEW' &&
    [19, 91, 291, 340, 566].includes(id) &&
    m.name?.toLowerCase() === metadata.name.toLowerCase() &&
    m.hnsSemiInvulnerablePreview === true && m.hnsMoveFamily === metadata.family &&
    m.hnsMoveEffect === metadata.effect && m.hnsIsOrdinary === false && m.hnsFixedSingleHit === true &&
    m.hnsDescriptorSha256 === metadata.descriptorSha256 && m.hnsSourceName === metadata.name &&
    m.hnsSourcePower === metadata.power && m.hnsSourceType === metadata.type &&
    m.hnsSourceCategory === metadata.category && m.hnsSourceAccuracy === metadata.accuracy &&
    m.hnsSourcePp === metadata.pp && m.hnsSourceTarget === metadata.target &&
    m.hnsSourcePriority === metadata.priority && m.hnsSourceStrikeCount === 1 &&
    m.hnsMultiHit === false && m.hnsFixedRepeatedStrike === false &&
    m.hnsSourcePunchingMove === metadata.punchingMove && m.hnsSourceBallisticMove === metadata.ballisticMove &&
    m.overrides?.basePower === metadata.power && move.bp === metadata.power &&
    m.hnsMakesContact === metadata.makesContact && m.hnsUnknownContact === false &&
    m.hnsUnknownPunching === false && m.hnsUnknownSheerForce === false &&
    m.hnsSheerForceAffected === metadata.sheerForceAffected &&
    JSON.stringify(m.hnsMoveAbilityFlags) === JSON.stringify(metadata.abilityFlags) &&
    JSON.stringify(m.hnsMoveFlags) === JSON.stringify(metadata.immunityFlags) &&
    Array.isArray(m.hnsSourceAdditionalEffects) && m.hnsSourceAdditionalEffects.length === metadata.additionalEffects.length &&
    m.hnsSourceAdditionalEffects.every((effect, i) => {
      const expected = metadata.additionalEffects[i];
      return effect?.moveEffect === expected.moveEffect && effect?.chance === expected.chance &&
        effect?.sheerForceOverride === expected.sheerForceOverride && effect?.preAttackEffect === expected.preAttackEffect;
    }) &&
    JSON.stringify(m.hnsSourcePreAttackEffects) === JSON.stringify([]) &&
    m.hnsGravityBanned === metadata.gravityBanned &&
    m.hnsPreparationState === ({19: 3, 91: 1, 291: 2, 340: 3, 566: 4})[id] &&
    m.hnsIgnoresProtect === metadata.ignoresProtect && m.hnsMinimizeDoubleDamage === false &&
    !('hnsPowerHerbHarmless' in m) &&
    input.attacker?.hnsAttackerSemiInvulnerableState === 0 && input.attacker?.hnsMultipleTurns === false && semiState === 0 &&
    input.defender?.hnsSubstitute === false &&
    gameType === 'Singles' &&
    (!metadata.gravityBanned || Number.isInteger(input.field?.hnsFieldStatuses) &&
      (input.field.hnsFieldStatuses & 32) === 0) &&
    !hnsActiveHoldEffect(input.attacker, 'HOLD_EFFECT_POWER_HERB', 'power herb');
  if (!valid) throw new Error('H&S damaging-turn preview source or neutral phase authority invalid');
  return true;
}

// `strikePower` replaces the source power of one power tier or strike. Only hnsCalculate passes it, and
// only for the moves whose power is not a single number.
function calculateHnsDamage(gen, attacker, defender, move, field, input, strikePower = null) {
  requireHnsDoublesPacket(normalizeGameType(field.gameType || input.field?.gameType), input);
  requireHnsAbilityShield(input.attacker, input);
  requireHnsAbilityShield(input.defender, input);
  // Rapid Spin (ID 229) and Mortal Spin (ID 794): both are EFFECT_RAPID_SPIN selected hits where
  // Sheer Force applies (x1.3) and post-damage hazard/status cleanup happens after damage.
  const rapidSpinMetadata = hnsMoveMetadata.moves[String(input.move?.hnsMoveId)];
  const mortalSpinFamily = input.move?.hnsMoveId === HNS_MORTAL_SPIN_SPEC.id ||
    input.move?.hnsMoveFamily === 'FIXED_SINGLE_HIT_MORTAL_SPIN';
  if (mortalSpinFamily) {
    if (input.move?.hnsMoveId !== HNS_MORTAL_SPIN_SPEC.id ||
        input.move.name?.toLowerCase() !== HNS_MORTAL_SPIN_SPEC.name ||
        (input.move.hnsMoveFamily !== undefined && input.move.hnsMoveFamily !== 'FIXED_SINGLE_HIT_MORTAL_SPIN') ||
        input.move.hnsMoveEffect !== HNS_MORTAL_SPIN_SPEC.effect ||
        rapidSpinMetadata?.effect !== HNS_MORTAL_SPIN_SPEC.effect ||
        input.move.hnsFixedSingleHit !== true || input.move.hnsIsOrdinary !== false ||
        move.bp !== HNS_MORTAL_SPIN_SPEC.power ||
        input.move.hnsMakesContact !== true || input.move.hnsUnknownContact !== false ||
        input.move.hnsUnknownPunching !== false || input.move.hnsUnknownSheerForce !== false ||
        input.move.hnsSheerForceAffected !== true ||
        !Array.isArray(input.move.hnsMoveFlags) || input.move.hnsMoveFlags.length !== 0 ||
        !Array.isArray(input.move.hnsMoveAbilityFlags) || input.move.hnsMoveAbilityFlags.length !== 0 ||
        input.defender?.hnsSemiInvulnerableState !== 0 || input.defender?.hnsSubstitute !== false ||
        normalizeGameType(field.gameType || input.field?.gameType) !== 'Singles')
      throw new Error('H&S Mortal Spin requires pinned selected-hit metadata');
  }
  const rapidSpinFamily = !mortalSpinFamily && rapidSpinMetadata?.fixedSingleHitRapidSpin === true;
  if (!mortalSpinFamily && (rapidSpinFamily || input.move?.hnsMoveEffect === 'EFFECT_RAPID_SPIN' || input.move?.hnsMoveFamily === 'FIXED_SINGLE_HIT_RAPID_SPIN')) {
    if (!rapidSpinFamily || input.move.hnsMoveId !== 229 || input.move.name?.toLowerCase() !== 'rapid spin' ||
        input.move.hnsMoveFamily !== 'FIXED_SINGLE_HIT_RAPID_SPIN' ||
        input.move.hnsMoveEffect !== 'EFFECT_RAPID_SPIN' || rapidSpinMetadata.effect !== 'EFFECT_RAPID_SPIN' ||
        input.move.hnsFixedSingleHit !== true || input.move.hnsIsOrdinary !== false ||
        move.bp !== 50 || rapidSpinMetadata.power !== 50 ||
        input.move.hnsMakesContact !== true || input.move.hnsUnknownContact !== false ||
        input.move.hnsUnknownPunching !== false || input.move.hnsUnknownSheerForce !== false ||
        input.move.hnsSheerForceAffected !== true ||
        !Array.isArray(input.move.hnsMoveFlags) || input.move.hnsMoveFlags.length !== 0 ||
        !Array.isArray(input.move.hnsMoveAbilityFlags) || input.move.hnsMoveAbilityFlags.length !== 0 ||
        input.defender?.hnsSemiInvulnerableState !== 0 || input.defender?.hnsSubstitute !== false ||
        normalizeGameType(field.gameType || input.field?.gameType) !== 'Singles')
      throw new Error('H&S Rapid Spin requires pinned selected-hit metadata');
  }
  const escapeMetadata = hnsMoveMetadata.moves[String(input.move?.hnsMoveId)];
  const escapeFamily = escapeMetadata?.fixedSingleHitEscape === true;
  if (escapeFamily || input.move?.hnsMoveEffect === 'EFFECT_HIT_ESCAPE' || input.move?.hnsMoveFamily === 'FIXED_SINGLE_HIT_ESCAPE') {
    if (!escapeFamily || input.move.name?.toLowerCase() !== ({369: 'u-turn', 521: 'volt switch', 740: 'flip turn'})[input.move.hnsMoveId] ||
        input.move.hnsMoveFamily !== 'FIXED_SINGLE_HIT_ESCAPE' ||
        input.move.hnsMoveEffect !== escapeMetadata.effect || input.move.hnsFixedSingleHit !== true ||
        input.move.hnsIsOrdinary !== false || move.bp !== escapeMetadata.power ||
        input.move.hnsMakesContact !== escapeMetadata.makesContact || input.move.hnsUnknownContact !== false ||
        input.move.hnsUnknownPunching !== false || input.move.hnsUnknownSheerForce !== false ||
        input.move.hnsSheerForceAffected !== false ||
        !Array.isArray(input.move.hnsMoveFlags) || input.move.hnsMoveFlags.length !== 0 ||
        !Array.isArray(input.move.hnsMoveAbilityFlags) || input.move.hnsMoveAbilityFlags.length !== 0 ||
        input.defender?.hnsSemiInvulnerableState !== 0 || input.defender?.hnsSubstitute !== false ||
        normalizeGameType(field.gameType || input.field?.gameType) !== 'Singles')
      throw new Error('H&S hit-escape requires pinned selected-hit metadata');
  }
  const gameType = normalizeGameType(field.gameType || input.field?.gameType);
  const semiState = input.defender?.hnsSemiInvulnerableState;
  const semiInvulnerablePreview = validateSemiInvulnerablePreview(input, move, gameType, semiState);
  const underwaterFamily = input.move?.hnsIsUnderwater === true;
  if (underwaterFamily || input.move?.hnsMoveFamily === 'FIXED_SINGLE_HIT_UNDERWATER' || input.move?.hnsDamagesUnderwater === true ||
      gameType === 'Singles' && [57, 250].includes(input.move?.hnsMoveId)) {
    if (!underwaterFamily || input.move?.hnsMoveFamily !== 'FIXED_SINGLE_HIT_UNDERWATER' ||
        input.move?.hnsDamagesUnderwater !== true ||
        input.move?.hnsMoveEffect !== 'EFFECT_HIT' || ![57, 250].includes(input.move?.hnsMoveId) ||
        input.move?.hnsFixedSingleHit !== true || gameType !== 'Singles' || ![0, 2].includes(semiState))
      throw new Error('H&S Surf/Whirlpool execution authority missing or unsupported');
  }
  // Belch: the only authority is the attacker party member's observed PartyState.ateBerry. Held
  // items, empty slots and usedHeldItem never substitute, and every other gate stays strict.
  const belchMetadata = hnsMoveMetadata.moves[String(input.move?.hnsMoveId)];
  const belchFamily = belchMetadata?.belchEligibility === true;
  if (belchFamily || input.move?.hnsMoveEffect === 'EFFECT_BELCH' || input.move?.hnsMoveFamily === 'FIXED_SINGLE_HIT_BELCH') {
    if (!belchFamily || input.move.hnsMoveId !== 562 || input.move.name?.toLowerCase() !== 'belch' ||
        input.move.hnsMoveFamily !== 'FIXED_SINGLE_HIT_BELCH' || input.move.hnsMoveEffect !== belchMetadata.effect ||
        input.move.hnsDescriptorSha256 !== belchMetadata.descriptorSha256 ||
        input.move.hnsFixedSingleHit !== true || input.move.hnsIsOrdinary !== false ||
        input.move.hnsSourceStrikeCount !== 1 || input.move.hnsMultiHit !== false ||
        input.move.hnsFixedRepeatedStrike !== false || move.bp !== belchMetadata.power ||
        input.move.hnsMakesContact !== false || input.move.hnsUnknownContact !== false ||
        input.move.hnsUnknownPunching !== false || input.move.hnsUnknownSheerForce !== false ||
        input.move.hnsSheerForceAffected !== false ||
        input.attacker?.hnsAttackerAteBerry !== true ||
        input.attacker?.hnsActiveGimmick !== 0 || input.attacker?.hnsSelectedGimmick !== 0 ||
        input.defender?.hnsSemiInvulnerableState !== 0 ||
        gameType !== 'Singles')
      throw new Error('H&S Belch requires an observed party-member ateBerry=true and pinned descriptor');
  }
  const brineMetadata = hnsMoveMetadata.moves[String(input.move?.hnsMoveId)];
  const brineFamily = brineMetadata?.fixedSingleHitBrine === true;
  if (brineFamily || input.move?.hnsMoveEffect === 'EFFECT_BRINE' || input.move?.hnsMoveFamily === 'FIXED_SINGLE_HIT_BRINE') {
    const hp = input.defender?.hpAtHit, maxHp = input.defender?.maxHpAtHit;
    if (!brineFamily || input.move?.hnsMoveFamily !== 'FIXED_SINGLE_HIT_BRINE' ||
        input.move?.hnsMoveEffect !== brineMetadata.effect || input.move?.hnsFixedSingleHit !== true ||
        input.move?.hnsIsOrdinary !== false || gameType !== 'Singles' || semiState !== 0 ||
        input.defender?.hnsSubstitute !== false ||
        input.move?.hnsMakesContact !== brineMetadata.makesContact ||
        input.move?.hnsSheerForceAffected !== brineMetadata.sheerForceAffected ||
        !Array.isArray(input.move?.hnsMoveFlags) || input.move.hnsMoveFlags.length !== brineMetadata.immunityFlags.length ||
        !Array.isArray(input.move?.hnsMoveAbilityFlags) || input.move.hnsMoveAbilityFlags.length !== brineMetadata.abilityFlags.length ||
        input.move?.overrides?.basePower !== brineMetadata.power || move.bp !== brineMetadata.power ||
        !Number.isInteger(hp) || !Number.isInteger(maxHp) || maxHp <= 0 || maxHp > 65535 || hp <= 0 || hp > maxHp)
      throw new Error('H&S Brine live HP or move authority missing or invalid');
  }
  const statusMetadata = hnsStatusContract.moves[String(input.move?.hnsMoveId)];
  const statusFamily = statusMetadata?.fixedSingleHitStatusDouble === true;
  let moveBasePower = move.bp;
  let postBetaDamageScope = null;

  // Post-beta fixed/level/percent damage family: Seismic Toss, Night Shade, Dragon Rage, Sonic Boom, Super Fang.
  const fixedDamageSpec = HNS_FIXED_DAMAGE_SPECS[input.move?.hnsMoveId];
  const fixedDamageEffectMatch = ['EFFECT_LEVEL_DAMAGE', 'EFFECT_FIXED_HP_DAMAGE', 'EFFECT_FIXED_PERCENT_DAMAGE', 'EFFECT_PSYWAVE', 'EFFECT_OHKO']
    .includes(input.move?.hnsMoveEffect);
  const fixedDamageFamily = Boolean(fixedDamageSpec) ||
    fixedDamageEffectMatch ||
    input.move?.hnsMoveFamily === 'FIXED_SINGLE_HIT_FIXED_DAMAGE';
  let fixedDamageValue = null;
  let fixedDamageRolls = null; // Only Psywave's fixed damage is random.
  if (fixedDamageFamily) {
    if (!fixedDamageSpec ||
        input.move?.name?.toLowerCase() !== fixedDamageSpec.name ||
        (input.move.hnsMoveFamily !== undefined && input.move.hnsMoveFamily !== 'FIXED_SINGLE_HIT_FIXED_DAMAGE') ||
        input.move.hnsMoveEffect !== fixedDamageSpec.effect ||
        input.move.hnsFixedSingleHit !== true || input.move.hnsIsOrdinary !== false ||
        input.move.hnsMakesContact !== fixedDamageSpec.makesContact ||
        input.move.hnsUnknownContact !== false || input.move.hnsUnknownPunching !== false ||
        input.move.hnsUnknownSheerForce !== false || input.move.hnsSheerForceAffected !== false ||
        !Array.isArray(input.move.hnsMoveFlags) || input.move.hnsMoveFlags.length !== 0 ||
        !Array.isArray(input.move.hnsMoveAbilityFlags) || input.move.hnsMoveAbilityFlags.length !== 0 ||
        semiState !== 0 || input.defender?.hnsSubstitute !== false || !hnsSelectedTargetFormat(gameType, input))
      throw new Error('H&S fixed-damage move authority missing or invalid');
    if (fixedDamageSpec.kind === 'fixed_hp') {
      fixedDamageValue = fixedDamageSpec.amount;
    } else if (fixedDamageSpec.kind === 'level') {
      const lvl = attacker.level;
      if (!Number.isInteger(lvl) || lvl < 1 || lvl > 100)
        throw new Error('H&S level-based damage requires a valid attacker level (1..100)');
      fixedDamageValue = lvl;
    } else if (fixedDamageSpec.kind === 'psywave') {
      const lvl = attacker.level;
      if (!Number.isInteger(lvl) || lvl < 1 || lvl > 100)
        throw new Error('H&S level-based damage requires a valid attacker level (1..100)');
      // level * (Random() % 101 + 50) / 100, then the shared minimum of 1 (src/battle_util.c:7821).
      fixedDamageRolls = Array.from({ length: 101 }, (_, r) => Math.max(1, Math.floor(lvl * (r + 50) / 100)));
      fixedDamageValue = fixedDamageRolls[0];
    } else {
      const defHp = input.defender?.hpAtHit;
      const defMaxHp = input.defender?.maxHpAtHit;
      if (!Number.isInteger(defHp) || !Number.isInteger(defMaxHp) ||
          defMaxHp <= 0 || defMaxHp > 65535 || defHp <= 0 || defHp > defMaxHp)
        throw new Error('H&S target-HP damage requires authoritative live defender HP');
      if (fixedDamageSpec.kind === 'ohko') {
        if (![attacker.level, defender.level].every(l => Number.isInteger(l) && l >= 1 && l <= 100))
          throw new Error('H&S one-hit KO moves require valid battler levels (1..100)');
        if (!hnsAbilityIdentityConsistent(input.attacker, attacker) || !hnsAbilityIdentityValid(input.defender, defender))
          throw new Error('H&S one-hit KO moves require observed abilities');
        fixedDamageValue = defHp;
      } else {
        fixedDamageValue = Math.max(1, Math.floor(defHp / 2));
      }
    }
    postBetaDamageScope = fixedDamageSpec.scope;
    if (fixedDamageSpec.kind === 'ohko') {
      // No Guard on either side replaces the accuracy roll (src/battle_util.c:10605).
      postBetaDamageScope += [attacker.ability, defender.ability].includes('No Guard')
        ? ' No Guard skips the accuracy check.' : ' Accuracy is usually low and is not included.';
    }
  }

  // Post-beta HP-ratio scaled moves: Flail, Reversal, Eruption, Water Spout.
  const hpScaledSpec = HNS_HP_SCALED_SPECS[input.move?.hnsMoveId];
  const hpScaledEffectMatch = ['EFFECT_FLAIL', 'EFFECT_POWER_BASED_ON_USER_HP']
    .includes(input.move?.hnsMoveEffect);
  if (hpScaledSpec || hpScaledEffectMatch || input.move?.hnsMoveFamily === 'FIXED_SINGLE_HIT_HP_SCALED') {
    const atkHp = input.attacker?.hp;
    const atkMaxHp = input.attacker?.maxHP;
    if (!hpScaledSpec ||
        input.move?.name?.toLowerCase() !== hpScaledSpec.name ||
        (input.move.hnsMoveFamily !== undefined && input.move.hnsMoveFamily !== 'FIXED_SINGLE_HIT_HP_SCALED') ||
        input.move.hnsMoveEffect !== hpScaledSpec.effect ||
        input.move.hnsFixedSingleHit !== true || input.move.hnsIsOrdinary !== false ||
        input.move.hnsMakesContact !== hpScaledSpec.makesContact ||
        input.move.hnsUnknownContact !== false || input.move.hnsUnknownPunching !== false ||
        input.move.hnsUnknownSheerForce !== false || input.move.hnsSheerForceAffected !== false ||
        !Array.isArray(input.move.hnsMoveFlags) || input.move.hnsMoveFlags.length !== 0 ||
        !Array.isArray(input.move.hnsMoveAbilityFlags) || input.move.hnsMoveAbilityFlags.length !== 0 ||
        semiState !== 0 || input.defender?.hnsSubstitute !== false || gameType !== 'Singles' ||
        !Number.isInteger(atkHp) || !Number.isInteger(atkMaxHp) ||
        atkMaxHp <= 0 || atkMaxHp > 65535 || atkHp <= 0 || atkHp > atkMaxHp)
      throw new Error('H&S HP-scaled move live attacker HP or authority missing or invalid');
    if (hpScaledSpec.kind === 'flail') {
      moveBasePower = hnsFlailBasePower(atkHp, atkMaxHp);
    } else {
      if (move.bp !== hpScaledSpec.power)
        throw new Error('H&S user-HP scaled move source power invalid');
      moveBasePower = Math.max(1, Math.floor((atkHp * hpScaledSpec.power) / atkMaxHp));
    }
  }

  // Post-beta situational / conditional moves: Pursuit, Assurance, Last Resort, Sucker Punch,
  // Revenge, Avalanche, Payback, Fake Out, First Impression, False Swipe, Hold Back,
  // Future Sight, Focus Punch, Doom Desire.
  const situationalSpec = HNS_SITUATIONAL_SPECS[input.move?.hnsMoveId];
  const situationalEffectMatch = [
    'EFFECT_PURSUIT', 'EFFECT_ASSURANCE', 'EFFECT_LAST_RESORT', 'EFFECT_SUCKER_PUNCH',
    'EFFECT_REVENGE', 'EFFECT_PAYBACK', 'EFFECT_FIRST_TURN_ONLY', 'EFFECT_FALSE_SWIPE',
    'EFFECT_FUTURE_SIGHT', 'EFFECT_FOCUS_PUNCH', 'EFFECT_LASH_OUT'
  ].includes(input.move?.hnsMoveEffect);
  let falseSwipeCap = null;
  if (situationalSpec || situationalEffectMatch || input.move?.hnsMoveFamily === 'FIXED_SINGLE_HIT_SITUATIONAL') {
    // Fake Out's contact is a config expression in the pinned table, so the boundary reports it as unknown.
    const contactValid = situationalSpec?.allowUnknownContact
      ? (input.move?.hnsUnknownContact === true || input.move?.hnsMakesContact === true)
      : (input.move?.hnsMakesContact === situationalSpec?.makesContact && input.move?.hnsUnknownContact === false);
    if (!situationalSpec || !contactValid ||
        input.move?.name?.toLowerCase() !== situationalSpec.name ||
        (input.move.hnsMoveFamily !== undefined && input.move.hnsMoveFamily !== 'FIXED_SINGLE_HIT_SITUATIONAL') ||
        input.move.hnsMoveEffect !== situationalSpec.effect ||
        input.move.hnsFixedSingleHit !== true || input.move.hnsIsOrdinary !== false ||
        move.bp !== situationalSpec.power ||
        input.move.hnsUnknownPunching !== false ||
        input.move.hnsUnknownSheerForce !== false || input.move.hnsSheerForceAffected !== situationalSpec.sheerForce ||
        !Array.isArray(input.move.hnsMoveFlags) || input.move.hnsMoveFlags.length !== 0 ||
        JSON.stringify(input.move.hnsMoveAbilityFlags) !== JSON.stringify(situationalSpec.abilityFlags ?? []) ||
        semiState !== 0 || input.defender?.hnsSubstitute !== false || gameType !== 'Singles')
      throw new Error('H&S situational move authority missing or invalid');
    if (input.move.hnsMoveId === 228) {
      if (input.move.hnsPursuitSwitching !== undefined && typeof input.move.hnsPursuitSwitching !== 'boolean')
        throw new Error('H&S Pursuit hnsPursuitSwitching must be boolean');
      if (input.move.hnsPursuitSwitching === true) {
        moveBasePower = 80;
        postBetaDamageScope = 'Switching target hit (80 BP).';
      } else {
        moveBasePower = 40;
        postBetaDamageScope = 'Base non-switching hit (40 BP). Doubles to 80 BP if the target switches out.';
      }
    } else if (input.move.hnsMoveId === 372) {
      if (input.move.hnsAssuranceTargetDamaged !== undefined && typeof input.move.hnsAssuranceTargetDamaged !== 'boolean')
        throw new Error('H&S Assurance hnsAssuranceTargetDamaged must be boolean');
      if (input.move.hnsAssuranceTargetDamaged === true) {
        moveBasePower = 120;
        postBetaDamageScope = 'Target-damaged hit (120 BP).';
      } else {
        moveBasePower = 60;
        postBetaDamageScope = 'Base hit (60 BP; assumes target has not taken damage this turn). Doubles to 120 BP if target already took damage this turn.';
      }
    } else if (input.move.hnsMoveId === 279 || input.move.hnsMoveId === 419) {
      if (input.move.hnsRevengeDoubled !== undefined && typeof input.move.hnsRevengeDoubled !== 'boolean')
        throw new Error('H&S Revenge/Avalanche hnsRevengeDoubled must be boolean');
      if (input.move.hnsRevengeDoubled === true) {
        moveBasePower = 120;
        postBetaDamageScope = 'Retaliation hit (120 BP; user took damage from target this turn).';
      } else {
        moveBasePower = 60;
        postBetaDamageScope = 'Base hit (60 BP). Doubles to 120 BP if user took damage from target this turn.';
      }
    } else if (input.move.hnsMoveId === 371) {
      if (input.move.hnsPaybackDoubled !== undefined && typeof input.move.hnsPaybackDoubled !== 'boolean')
        throw new Error('H&S Payback hnsPaybackDoubled must be boolean');
      if (input.move.hnsPaybackDoubled === true) {
        moveBasePower = 100;
        postBetaDamageScope = 'After-target hit (100 BP; target already acted this turn).';
      } else {
        moveBasePower = 50;
        postBetaDamageScope = 'Base hit (50 BP). Doubles to 100 BP if target already acted this turn (not switching).';
      }
    } else if (input.move.hnsMoveId === 252 || input.move.hnsMoveId === 623) {
      postBetaDamageScope = 'Assumes user\'s first turn on the field; fails on subsequent turns.';
    } else if (input.move.hnsMoveId === 206 || input.move.hnsMoveId === 610) {
      const defHp = input.defender?.hpAtHit;
      const defMaxHp = input.defender?.maxHpAtHit;
      if (!Number.isInteger(defHp) || !Number.isInteger(defMaxHp) || defMaxHp <= 0 || defMaxHp > 65535 || defHp < 1 || defHp > defMaxHp)
        throw new Error('H&S False Swipe/Hold Back requires authoritative live defender HP');
      falseSwipeCap = Math.max(0, defHp - 1);
      postBetaDamageScope = 'Always leaves the target with at least 1 HP.';
    } else if (input.move.hnsMoveId === 387) {
      postBetaDamageScope = 'Assumes all other known moves have been used this battle; otherwise Last Resort fails.';
    } else if (input.move.hnsMoveId === 389) {
      postBetaDamageScope = 'Assumes target selects a damaging move this turn; fails if target uses a status move or acts first.';
    } else if (input.move.hnsMoveId === 248 || input.move.hnsMoveId === 353) {
      postBetaDamageScope = 'Lands two turns later. Assumes the user is still active and both battlers keep their current stats, types and field.';
    } else if (input.move.hnsMoveId === 264) {
      postBetaDamageScope = 'Assumes the user is not hit before it moves; Focus Punch fails if it loses focus.';
    } else if (input.move.hnsMoveId === 736) {
      postBetaDamageScope = 'Base hit (75 BP). Doubles to 150 BP if the user\'s stats were lowered this turn.';
    }
  }

  // Wave 2 weight-scaled moves: Low Kick (67), Grass Knot (447), Heavy Slam (484), Heat Crash (535).
  const weightScaledSpec = HNS_WEIGHT_SCALED_SPECS[input.move?.hnsMoveId];
  const weightScaledEffectMatch = ['EFFECT_LOW_KICK', 'EFFECT_HEAT_CRASH'].includes(input.move?.hnsMoveEffect);
  const weightScaledFamily = Boolean(weightScaledSpec) || weightScaledEffectMatch ||
    input.move?.hnsMoveFamily === 'FIXED_SINGLE_HIT_WEIGHT_SCALED';
  if (weightScaledFamily) {
    const effectValid = weightScaledSpec && (
      input.move?.hnsMoveEffect === weightScaledSpec.effect ||
      (weightScaledSpec.allowNullEffect && input.move?.hnsMoveEffect === undefined)
    );
    // Low Kick (67) has unknownSheerForce=true in hash-locked Hns205MoveEffects due to the GEN_3 macro,
    // while pinned B_UPDATED_MOVE_DATA=GEN_LATEST proves zero additional effects (sheerForceAffected=false).
    const sheerValid = weightScaledSpec?.allowNullEffect
      ? (input.move?.hnsSheerForceAffected !== true)
      : (input.move?.hnsUnknownSheerForce === false && input.move?.hnsSheerForceAffected === false);
    if (!weightScaledSpec || !effectValid || !sheerValid ||
        input.move?.name?.toLowerCase() !== weightScaledSpec.name ||
        (input.move.hnsMoveFamily !== undefined && input.move.hnsMoveFamily !== 'FIXED_SINGLE_HIT_WEIGHT_SCALED') ||
        input.move.hnsFixedSingleHit !== true || input.move.hnsIsOrdinary !== false ||
        input.move.hnsMakesContact !== weightScaledSpec.makesContact ||
        input.move.hnsUnknownContact !== false || input.move.hnsUnknownPunching !== false ||
        !Array.isArray(input.move.hnsMoveFlags) || input.move.hnsMoveFlags.length !== 0 ||
        !Array.isArray(input.move.hnsMoveAbilityFlags) || input.move.hnsMoveAbilityFlags.length !== 0 ||
        semiState !== 0 || input.defender?.hnsSubstitute !== false || gameType !== 'Singles')
      throw new Error('H&S weight-scaled move authority missing or invalid');
    postBetaDamageScope = weightScaledSpec.scope;
  }

  // Wave 2 defense-swap moves: Psyshock (473), Psystrike (540), Secret Sword (548).
  const psyshockSpec = HNS_PSYSHOCK_SPECS[input.move?.hnsMoveId];
  const psyshockFamily = Boolean(psyshockSpec) ||
    input.move?.hnsMoveEffect === 'EFFECT_PSYSHOCK' ||
    input.move?.hnsMoveFamily === 'FIXED_SINGLE_HIT_PSYSHOCK';
  if (psyshockFamily) {
    if (!psyshockSpec ||
        input.move?.name?.toLowerCase() !== psyshockSpec.name ||
        (input.move.hnsMoveFamily !== undefined && input.move.hnsMoveFamily !== 'FIXED_SINGLE_HIT_PSYSHOCK') ||
        input.move.hnsMoveEffect !== psyshockSpec.effect ||
        input.move.hnsFixedSingleHit !== true || input.move.hnsIsOrdinary !== false ||
        move.bp !== psyshockSpec.power ||
        input.move.hnsMakesContact !== psyshockSpec.makesContact ||
        input.move.hnsUnknownContact !== false || input.move.hnsUnknownPunching !== false ||
        input.move.hnsUnknownSheerForce !== false || input.move.hnsSheerForceAffected !== false ||
        !Array.isArray(input.move.hnsMoveFlags) || input.move.hnsMoveFlags.length !== 0 ||
        !Array.isArray(input.move.hnsMoveAbilityFlags) ||
        JSON.stringify(input.move.hnsMoveAbilityFlags) !== JSON.stringify(psyshockSpec.abilityFlags) ||
        semiState !== 0 || input.defender?.hnsSubstitute !== false || gameType !== 'Singles')
      throw new Error('H&S Psyshock-family move authority missing or invalid');
  }

  // Wave 2 attack-swap moves: Foul Play (492), Body Press (704).
  const crossStatAttackSpec = HNS_CROSS_STAT_ATTACK_SPECS[input.move?.hnsMoveId];
  const crossStatAttackEffectMatch = ['EFFECT_FOUL_PLAY', 'EFFECT_BODY_PRESS'].includes(input.move?.hnsMoveEffect);
  const crossStatAttackFamily = Boolean(crossStatAttackSpec) || crossStatAttackEffectMatch ||
    input.move?.hnsMoveFamily === 'FIXED_SINGLE_HIT_CROSS_STAT_ATTACK';
  if (crossStatAttackFamily) {
    if (!crossStatAttackSpec ||
        input.move?.name?.toLowerCase() !== crossStatAttackSpec.name ||
        (input.move.hnsMoveFamily !== undefined && input.move.hnsMoveFamily !== 'FIXED_SINGLE_HIT_CROSS_STAT_ATTACK') ||
        input.move.hnsMoveEffect !== crossStatAttackSpec.effect ||
        input.move.hnsFixedSingleHit !== true || input.move.hnsIsOrdinary !== false ||
        move.bp !== crossStatAttackSpec.power ||
        input.move.hnsMakesContact !== crossStatAttackSpec.makesContact ||
        input.move.hnsUnknownContact !== false || input.move.hnsUnknownPunching !== false ||
        input.move.hnsUnknownSheerForce !== false || input.move.hnsSheerForceAffected !== false ||
        !Array.isArray(input.move.hnsMoveFlags) || input.move.hnsMoveFlags.length !== 0 ||
        !Array.isArray(input.move.hnsMoveAbilityFlags) || input.move.hnsMoveAbilityFlags.length !== 0 ||
        semiState !== 0 || input.defender?.hnsSubstitute !== false || gameType !== 'Singles')
      throw new Error('H&S cross-stat attack move authority missing or invalid');
  }

  // Wave 3 post-damage-effect & airborne-neutral single-hit moves.
  const postDamageEffectSpec = HNS_POST_DAMAGE_EFFECT_SPECS[input.move?.hnsMoveId];
  const postDamageEffectMatch = [
    'EFFECT_RECOIL_IF_MISS', 'EFFECT_UPROAR', 'EFFECT_SMACK_DOWN',
    'EFFECT_HIT_SWITCH_TARGET', 'EFFECT_FELL_STINGER', 'EFFECT_STONE_AXE', 'EFFECT_CEASELESS_EDGE'
  ].includes(input.move?.hnsMoveEffect);
  const postDamageEffectFamily = Boolean(postDamageEffectSpec) || postDamageEffectMatch ||
    input.move?.hnsMoveFamily === 'FIXED_SINGLE_HIT_POST_DAMAGE_EFFECT';
  if (postDamageEffectFamily) {
    if (!postDamageEffectSpec ||
        input.move?.name?.toLowerCase() !== postDamageEffectSpec.name ||
        (input.move.hnsMoveFamily !== undefined && input.move.hnsMoveFamily !== 'FIXED_SINGLE_HIT_POST_DAMAGE_EFFECT') ||
        input.move.hnsMoveEffect !== postDamageEffectSpec.effect ||
        input.move.hnsFixedSingleHit !== true || input.move.hnsIsOrdinary !== false ||
        move.bp !== postDamageEffectSpec.power ||
        input.move.hnsMakesContact !== postDamageEffectSpec.makesContact ||
        input.move.hnsUnknownContact !== false || input.move.hnsUnknownPunching !== false ||
        input.move.hnsUnknownSheerForce !== false || input.move.hnsSheerForceAffected !== postDamageEffectSpec.sheerForce ||
        !Array.isArray(input.move.hnsMoveFlags) ||
        JSON.stringify(input.move.hnsMoveFlags) !== JSON.stringify(postDamageEffectSpec.flags) ||
        !Array.isArray(input.move.hnsMoveAbilityFlags) ||
        JSON.stringify(input.move.hnsMoveAbilityFlags) !== JSON.stringify(postDamageEffectSpec.abilityFlags) ||
        semiState !== 0 || input.defender?.hnsSubstitute !== false || !hnsSelectedTargetFormat(gameType, input))
      throw new Error('H&S post-damage-effect move authority missing or invalid');
  }

  // Wave 3 defense-stage-ignoring moves: Chip Away (498), Darkest Lariat (626).
  const ignoreDefStagesSpec = HNS_IGNORE_DEF_STAGES_SPECS[input.move?.hnsMoveId];
  const ignoreDefStagesFamily = Boolean(ignoreDefStagesSpec) ||
    input.move?.hnsMoveFamily === 'FIXED_SINGLE_HIT_IGNORE_DEF_STAGES';
  if (ignoreDefStagesFamily) {
    if (!ignoreDefStagesSpec ||
        input.move?.name?.toLowerCase() !== ignoreDefStagesSpec.name ||
        (input.move.hnsMoveFamily !== undefined && input.move.hnsMoveFamily !== 'FIXED_SINGLE_HIT_IGNORE_DEF_STAGES') ||
        input.move.hnsMoveEffect !== ignoreDefStagesSpec.effect ||
        input.move.hnsFixedSingleHit !== true || input.move.hnsIsOrdinary !== false ||
        move.bp !== ignoreDefStagesSpec.power ||
        input.move.hnsMakesContact !== ignoreDefStagesSpec.makesContact ||
        input.move.hnsUnknownContact !== false || input.move.hnsUnknownPunching !== false ||
        input.move.hnsUnknownSheerForce !== false || input.move.hnsSheerForceAffected !== false ||
        !Array.isArray(input.move.hnsMoveFlags) || input.move.hnsMoveFlags.length !== 0 ||
        !Array.isArray(input.move.hnsMoveAbilityFlags) || input.move.hnsMoveAbilityFlags.length !== 0 ||
        semiState !== 0 || input.defender?.hnsSubstitute !== false || gameType !== 'Singles')
      throw new Error('H&S defense-stage-ignoring move authority missing or invalid');
  }

  // Wave 3 target-HP-scaled moves: Wring Out (378), Crush Grip (462).
  const targetHpScaledSpec = HNS_TARGET_HP_SCALED_SPECS[input.move?.hnsMoveId];
  const targetHpScaledFamily = Boolean(targetHpScaledSpec) ||
    input.move?.hnsMoveEffect === 'EFFECT_POWER_BASED_ON_TARGET_HP' ||
    input.move?.hnsMoveFamily === 'FIXED_SINGLE_HIT_TARGET_HP_SCALED';
  if (targetHpScaledFamily) {
    const defHp = input.defender?.hpAtHit;
    const defMaxHp = input.defender?.maxHpAtHit;
    if (!targetHpScaledSpec ||
        input.move?.name?.toLowerCase() !== targetHpScaledSpec.name ||
        (input.move.hnsMoveFamily !== undefined && input.move.hnsMoveFamily !== 'FIXED_SINGLE_HIT_TARGET_HP_SCALED') ||
        input.move.hnsMoveEffect !== targetHpScaledSpec.effect ||
        input.move.hnsFixedSingleHit !== true || input.move.hnsIsOrdinary !== false ||
        move.bp !== targetHpScaledSpec.power ||
        input.move.hnsMakesContact !== targetHpScaledSpec.makesContact ||
        input.move.hnsUnknownContact !== false || input.move.hnsUnknownPunching !== false ||
        input.move.hnsUnknownSheerForce !== false || input.move.hnsSheerForceAffected !== false ||
        !Array.isArray(input.move.hnsMoveFlags) || input.move.hnsMoveFlags.length !== 0 ||
        !Array.isArray(input.move.hnsMoveAbilityFlags) || input.move.hnsMoveAbilityFlags.length !== 0 ||
        !Number.isInteger(defHp) || !Number.isInteger(defMaxHp) || defMaxHp <= 0 || defMaxHp > 65535 || defHp < 1 || defHp > defMaxHp ||
        semiState !== 0 || input.defender?.hnsSubstitute !== false || gameType !== 'Singles')
      throw new Error('H&S target-HP-scaled move authority missing or invalid');
    moveBasePower = Math.max(1, Math.floor((defHp * targetHpScaledSpec.power) / defMaxHp));
  }

  // Wave 3 Facade (263): x2.0 Q12 BP on Burn/Poison/Paralysis/Frostbite and ignores Burn halving.
  const facadeFamily = input.move?.hnsMoveId === HNS_FACADE_SPEC.id ||
    input.move?.hnsMoveEffect === HNS_FACADE_SPEC.effect ||
    input.move?.hnsMoveFamily === 'FIXED_SINGLE_HIT_FACADE';
  if (facadeFamily) {
    const atkStatus = input.attacker?.status1;
    const facadeAllowedToxic = Number.isInteger(atkStatus) && (atkStatus & 0x80) !== 0 ? 0x0f00 : 0;
    const facadeStatusValid = Number.isInteger(atkStatus) && atkStatus >= 0 && (
      atkStatus === 0 || (
        (atkStatus & ~0x1fff) === 0 &&
        (atkStatus & 0x10d8) !== 0 &&
        (atkStatus & ~0x10d8 & ~facadeAllowedToxic) === 0
      )
    );
    if (input.move?.hnsMoveId !== HNS_FACADE_SPEC.id ||
        input.move?.name?.toLowerCase() !== HNS_FACADE_SPEC.name ||
        (input.move.hnsMoveFamily !== undefined && input.move.hnsMoveFamily !== 'FIXED_SINGLE_HIT_FACADE') ||
        input.move.hnsMoveEffect !== HNS_FACADE_SPEC.effect ||
        input.move.hnsFixedSingleHit !== true || input.move.hnsIsOrdinary !== false ||
        move.bp !== HNS_FACADE_SPEC.power ||
        input.move.hnsMakesContact !== true || input.move.hnsUnknownContact !== false ||
        input.move.hnsUnknownPunching !== false || input.move.hnsUnknownSheerForce !== false ||
        input.move.hnsSheerForceAffected !== false ||
        !Array.isArray(input.move.hnsMoveFlags) || input.move.hnsMoveFlags.length !== 0 ||
        !Array.isArray(input.move.hnsMoveAbilityFlags) || input.move.hnsMoveAbilityFlags.length !== 0 ||
        !facadeStatusValid ||
        semiState !== 0 || input.defender?.hnsSubstitute !== false || gameType !== 'Singles')
      throw new Error('H&S Facade move authority missing or invalid');
  }

  // Wave 3 Solar Beam (76) / Solar Blade (632): damaging-turn preview with x0.5 BP in Rain/Sand/Hail/Snow/Fog.
  const solarSpec = HNS_SOLAR_SPECS[input.move?.hnsMoveId];
  const solarFamily = Boolean(solarSpec) ||
    input.move?.hnsMoveEffect === 'EFFECT_SOLAR_BEAM' ||
    input.move?.hnsMoveFamily === 'FIXED_SINGLE_HIT_SOLAR';
  if (solarFamily) {
    if (!solarSpec ||
        input.move?.name?.toLowerCase() !== solarSpec.name ||
        (input.move.hnsMoveFamily !== undefined && input.move.hnsMoveFamily !== 'FIXED_SINGLE_HIT_SOLAR') ||
        input.move.hnsMoveEffect !== solarSpec.effect ||
        input.move.hnsFixedSingleHit !== true || input.move.hnsIsOrdinary !== false ||
        move.bp !== solarSpec.power ||
        input.move.hnsMakesContact !== solarSpec.makesContact ||
        input.move.hnsUnknownContact !== false || input.move.hnsUnknownPunching !== false ||
        input.move.hnsUnknownSheerForce !== false || input.move.hnsSheerForceAffected !== false ||
        !Array.isArray(input.move.hnsMoveFlags) || input.move.hnsMoveFlags.length !== 0 ||
        !Array.isArray(input.move.hnsMoveAbilityFlags) ||
        JSON.stringify(input.move.hnsMoveAbilityFlags) !== JSON.stringify(solarSpec.abilityFlags) ||
        semiState !== 0 || input.defender?.hnsSubstitute !== false || gameType !== 'Singles')
      throw new Error('H&S Solar move authority missing or invalid');
    postBetaDamageScope = 'Damaging-turn hit preview (excludes charge turn; halves BP in Rain, Sandstorm, Hail, Snow, or Fog).';
  }

  // Wave 3 two-turn charge-preview moves: Razor Wind (13), Skull Bash (130), Sky Attack (143), Meteor Beam (728).
  const chargePreviewSpec = HNS_CHARGE_PREVIEW_SPECS[input.move?.hnsMoveId];
  const chargePreviewFamily = Boolean(chargePreviewSpec) ||
    input.move?.hnsMoveFamily === 'FIXED_SINGLE_HIT_CHARGE_PREVIEW';
  if (chargePreviewFamily) {
    const sheerValid = chargePreviewSpec?.allowUnknownSheerForce
      ? (input.move?.hnsSheerForceAffected === undefined || input.move?.hnsSheerForceAffected === chargePreviewSpec.sheerForce)
      : (input.move?.hnsUnknownSheerForce === false && input.move?.hnsSheerForceAffected === chargePreviewSpec?.sheerForce);
    // Razor Wind's wind flag is a config expression too; it matters only to Wind Rider, which must refuse.
    const sameFlags = (flags, expected) => Array.isArray(flags) && JSON.stringify(flags) === JSON.stringify(expected);
    const flagsValid = sameFlags(input.move?.hnsMoveFlags, chargePreviewSpec?.flags) ||
      chargePreviewSpec?.allowUnknownFlags === true && sameFlags(input.move?.hnsMoveFlags, []) &&
        sameFlags(input.move?.hnsUnknownMoveFlags, chargePreviewSpec.flags) && defender.ability !== 'Wind Rider';
    if (!chargePreviewSpec || !sheerValid || !flagsValid ||
        input.move?.name?.toLowerCase() !== chargePreviewSpec.name ||
        (input.move.hnsMoveFamily !== undefined && input.move.hnsMoveFamily !== 'FIXED_SINGLE_HIT_CHARGE_PREVIEW') ||
        input.move.hnsMoveEffect !== chargePreviewSpec.effect ||
        input.move.hnsFixedSingleHit !== true || input.move.hnsIsOrdinary !== false ||
        move.bp !== chargePreviewSpec.power ||
        input.move.hnsMakesContact !== chargePreviewSpec.makesContact ||
        input.move.hnsUnknownContact !== false || input.move.hnsUnknownPunching !== false ||
        !Array.isArray(input.move.hnsMoveAbilityFlags) ||
        JSON.stringify(input.move.hnsMoveAbilityFlags) !== JSON.stringify(chargePreviewSpec.abilityFlags) ||
        semiState !== 0 || input.defender?.hnsSubstitute !== false || gameType !== 'Singles')
      throw new Error('H&S charge-preview move authority missing or invalid');
    postBetaDamageScope = input.move.hnsMoveId === 728
      ? 'Damaging-turn preview at current stats; does not include the +1 Sp. Atk gained on the charge turn.'
      : 'Damaging-turn hit preview at current stats (excludes charge turn).';
  }

  // Wave 3 exact-formula moves: Endeavor (283), Synchronoise (485), Stored Power (500), Freeze-Dry (573), Power Trip (644).
  const exactFormulaSpec = HNS_EXACT_FORMULA_SPECS[input.move?.hnsMoveId];
  const exactFormulaEffectMatch = [
    'EFFECT_ENDEAVOR', 'EFFECT_SYNCHRONOISE', 'EFFECT_STORED_POWER', 'EFFECT_SUPER_EFFECTIVE_ON_ARG'
  ].includes(input.move?.hnsMoveEffect);
  const exactFormulaFamily = Boolean(exactFormulaSpec) || exactFormulaEffectMatch ||
    input.move?.hnsMoveFamily === 'FIXED_SINGLE_HIT_EXACT_FORMULA';
  let endeavorFamily = false;
  let freezeDryFamily = false;
  let synchronoiseFamily = false;
  if (exactFormulaFamily) {
    if (!exactFormulaSpec ||
        input.move?.name?.toLowerCase() !== exactFormulaSpec.name ||
        (input.move.hnsMoveFamily !== undefined && input.move.hnsMoveFamily !== 'FIXED_SINGLE_HIT_EXACT_FORMULA') ||
        input.move.hnsMoveEffect !== exactFormulaSpec.effect ||
        input.move.hnsFixedSingleHit !== true || input.move.hnsIsOrdinary !== false ||
        input.move.hnsMakesContact !== exactFormulaSpec.makesContact ||
        input.move.hnsUnknownContact !== false || input.move.hnsUnknownPunching !== false ||
        input.move.hnsUnknownSheerForce !== false || input.move.hnsSheerForceAffected !== exactFormulaSpec.sheerForce ||
        !Array.isArray(input.move.hnsMoveFlags) || input.move.hnsMoveFlags.length !== 0 ||
        !Array.isArray(input.move.hnsMoveAbilityFlags) || input.move.hnsMoveAbilityFlags.length !== 0 ||
        semiState !== 0 || input.defender?.hnsSubstitute !== false || gameType !== 'Singles')
      throw new Error('H&S exact-formula move authority missing or invalid');
    if (exactFormulaSpec.kind === 'endeavor') {
      const atkHp = input.attacker?.hp;
      const atkMaxHp = input.attacker?.maxHP;
      const defHp = input.defender?.hpAtHit;
      const defMaxHp = input.defender?.maxHpAtHit;
      if (!Number.isInteger(atkHp) || !Number.isInteger(atkMaxHp) || atkMaxHp <= 0 || atkMaxHp > 65535 || atkHp < 1 || atkHp > atkMaxHp ||
          !Number.isInteger(defHp) || !Number.isInteger(defMaxHp) || defMaxHp <= 0 || defMaxHp > 65535 || defHp < 1 || defHp > defMaxHp)
        throw new Error('H&S Endeavor requires authoritative live attacker and defender HP');
      endeavorFamily = true;
      fixedDamageValue = Math.max(0, defHp - atkHp);
      postBetaDamageScope = 'Fixed HP-equalizing damage (max(0, target HP - user HP)).';
    } else if (exactFormulaSpec.kind === 'stored_power') {
      const stages = input.attacker?.statStages;
      if (!Array.isArray(stages) || stages.length < 8 || stages.some(s => !Number.isInteger(s) || s < -6 || s > 6))
        throw new Error('H&S Stored Power/Power Trip requires authoritative attacker stat stages');
      let boostSum = 0;
      for (let i = 1; i < 8; i++) if (stages[i] > 0) boostSum += stages[i];
      moveBasePower = 20 + 20 * boostSum;
    } else if (exactFormulaSpec.kind === 'freeze_dry') {
      if (move.bp !== exactFormulaSpec.power)
        throw new Error('H&S Freeze-Dry base power mismatch');
      freezeDryFamily = true;
    } else if (exactFormulaSpec.kind === 'synchronoise') {
      if (move.bp !== exactFormulaSpec.power || !Array.isArray(attacker.types) || attacker.types.length === 0 ||
          !Array.isArray(defender.types) || defender.types.length === 0)
        throw new Error('H&S Synchronoise requires authoritative attacker and defender types');
      synchronoiseFamily = true;
    }
  }

  // Wave 4 always-critical moves, live-condition moves, and item-dependent moves.
  // Ability names drive the modifiers and numeric IDs drive suppression, so the two must agree. The
  // earlier situational moves may omit the ID, but one they send must agree too.
  if ([[input.attacker, attacker], [input.defender, defender]].some(([source, battler]) =>
      (hnsWave4Spec(input.move?.hnsMoveId) || situationalSpec && source?.hnsEffectiveAbilityId !== undefined) &&
      !hnsAbilityIdentityConsistent(source, battler)))
    throw new Error('H&S move requires matching ability names and IDs');
  const alwaysCritSpec = HNS_ALWAYS_CRIT_SPECS[input.move?.hnsMoveId];
  if ((alwaysCritSpec || input.move?.hnsMoveFamily === 'FIXED_SINGLE_HIT_ALWAYS_CRIT') &&
      (!alwaysCritSpec || gameType !== 'Singles' || !hnsAbilityIdentityValid(input.defender, defender) ||
       !hnsWave4DescriptorValid(input, move, alwaysCritSpec, 'FIXED_SINGLE_HIT_ALWAYS_CRIT')))
    throw new Error('H&S always-critical move authority missing or invalid');
  const liveConditionSpec = HNS_LIVE_CONDITION_SPECS[input.move?.hnsMoveId];
  if ((liveConditionSpec || input.move?.hnsMoveFamily === 'FIXED_SINGLE_HIT_LIVE_CONDITION') &&
      (!liveConditionSpec || gameType !== 'Singles' ||
       !hnsWave4DescriptorValid(input, move, liveConditionSpec, 'FIXED_SINGLE_HIT_LIVE_CONDITION')))
    throw new Error('H&S live-condition move authority missing or invalid');
  const randomPowerSpec = HNS_RANDOM_POWER_SPECS[input.move?.hnsMoveId];
  if ((randomPowerSpec || input.move?.hnsMoveFamily === 'FIXED_SINGLE_HIT_RANDOM_POWER') &&
      (!randomPowerSpec || gameType !== 'Singles' || !randomPowerSpec.tiers.some(([power]) => power === strikePower) ||
       !hnsWave4DescriptorValid(input, move, randomPowerSpec, 'FIXED_SINGLE_HIT_RANDOM_POWER')))
    throw new Error('H&S random-power move authority missing or invalid');
  // Magnitude reads the field word for its power and an item-dependent move for Ion Deluge and Magic Room,
  // so an unread word must not pass for a clear field.
  if ((input.move?.hnsMoveId === 222 || HNS_ITEM_MOVE_SPECS[input.move?.hnsMoveId]) &&
      !hnsFieldWordValid(input.field?.hnsFieldStatuses))
    throw new Error('H&S move requires the observed field statuses');
  if (randomPowerSpec) postBetaDamageScope = randomPowerSpec.scope;
  const escalatingSpec = HNS_ESCALATING_SPECS[input.move?.hnsMoveId];
  if (escalatingSpec && ![1, 2, 3].some(strike => strike * escalatingSpec.power === strikePower))
    throw new Error('H&S growing-strike power missing or invalid');
  if (strikePower !== null) {
    if (!randomPowerSpec && !escalatingSpec) throw new Error('H&S strike power does not belong to this move');
    moveBasePower = strikePower;
  }
  // An observed state in which the pinned engine runs BattleScript_ButItFailed: exactly no damage.
  let failureScope = null;
  const itemMoveSpec = HNS_ITEM_MOVE_SPECS[input.move?.hnsMoveId];
  let knockOffBoost = false;
  if (itemMoveSpec) {
    const holder = [282, 737].includes(input.move.hnsMoveId) ? input.defender : input.attacker;
    const item = holder?.hnsRawItemId, holdState = hnsHeldItemAuthority(holder, input);
    if (gameType !== 'Singles' || !hnsWave4DescriptorValid(input, move, itemMoveSpec, undefined) || holdState === null)
      throw new Error('H&S item-dependent move requires the battle-effective held item');
    if (input.move.hnsMoveId === 282) {
      knockOffBoost = hnsItemRemovable(item, input.defender, input.attacker);
    } else if (input.move.hnsMoveId === 512) {
      if (!['ACTIVE_EXACT', 'SUPPRESSED_NONE'].includes(holdState))
        throw new Error('H&S Acrobatics requires the effective hold state');
      // GemBoost is recorded before CalcMoveBasePower, so a matching Gem also doubles the power.
      const gemBoost = hnsActiveGem(holder)?.type === move.type.toLowerCase();
      if (item === 0 || gemBoost) moveBasePower *= 2;
    } else if (input.move.hnsMoveId === 737) {
      if (item === 0) failureScope = 'Fails: the target holds no item.';
    } else if (itemMoveSpec.typeHoldEffect) {
      if (!['ACTIVE_EXACT', 'SUPPRESSED_NONE'].includes(holdState))
        throw new Error('H&S item-typed move requires the effective hold state');
      const expected = holdState === 'ACTIVE_EXACT' && holder.hnsEffectiveHoldEffect === itemMoveSpec.typeHoldEffect
        ? HNS_ITEM_MOVE_OPERANDS.types[String(item)] : 'Normal';
      const electrified = expected === 'Normal' && move.type === 'Electric' &&
        (input.field.hnsFieldStatuses & 0x400) !== 0;
      if (!expected || move.type !== expected && !electrified || input.move.overrides?.ateBoost === true)
        throw new Error('H&S item-typed move does not match the held item');
    } else if (item === 0 || holdState === 'SUPPRESSED_NONE') {
      // Klutz, Embargo and Magic Room make Fling and Natural Gift fail, as does an empty item slot.
      failureScope = item === 0 ? 'Fails: the user holds no item.' : 'Fails: the user cannot use its held item.';
      moveBasePower = 0;
      // The type comes from the raw berry (src/battle_main.c:6327), whether or not it can be used.
      const giftType = HNS_ITEM_MOVE_OPERANDS.naturalGift[String(item)]?.[0] ?? 'Normal';
      if (input.move.hnsMoveId === 363 && move.type !== giftType &&
          !(giftType === 'Normal' && move.type === 'Electric' && (input.field.hnsFieldStatuses & 0x400) !== 0))
        throw new Error('H&S Natural Gift type does not match the held item');
    } else {
      if (holdState !== 'ACTIVE_EXACT')
        throw new Error('H&S Fling/Natural Gift requires an active held item');
      if (input.move.hnsMoveId === 363) {
        const gift = HNS_ITEM_MOVE_OPERANDS.naturalGift[String(item)];
        if (!gift || move.type !== gift[0]) throw new Error('H&S Natural Gift item or type is not in the pinned table');
        moveBasePower = gift[1];
      } else {
        const row = HNS_ITEM_MOVE_OPERANDS.fling.find(([, ids]) => hnsIdInRanges(item, ids));
        if (!row || !hnsItemRemovable(item, input.attacker, input.attacker))
          throw new Error('H&S Fling item is not flingable');
        moveBasePower = row[0];
      }
    }
  }
  if (liveConditionSpec) {
    const requireType = (expected) => {
      if (!expected || move.type !== expected || input.move.overrides?.ateBoost === true)
        throw new Error('H&S live-condition move type does not match its live operands');
    };
    switch (input.move.hnsMoveId) {
      case 237:
        if (input.attacker?.hnsTransformed !== false) throw new Error('H&S Hidden Power requires untransformed IVs');
        requireType(hnsHiddenPowerType(input.attacker?.ivs));
        break;
      case 311: {
        const raw = input.field?.hnsWeatherWord;
        const active = hnsGlobalWeatherEffect(attacker, defender, input);
        const holdState = hnsHeldItemAuthority(input.attacker, input);
        if (!Number.isInteger(raw) || raw < 0 || active === null || !['ACTIVE_EXACT', 'SUPPRESSED_NONE'].includes(holdState))
          throw new Error('H&S Weather Ball requires observed weather');
        const weather = active ? raw : 0;
        const umbrella = hnsActiveHoldEffect(input.attacker, 'HOLD_EFFECT_UTILITY_UMBRELLA', 'utility umbrella');
        requireType((weather & 0x07) !== 0 && !umbrella ? 'Water' : (weather & 0x20) !== 0 ? 'Rock'
          : (weather & 0x18) !== 0 && !umbrella ? 'Fire' : (weather & 0xc0) !== 0 ? 'Ice' : 'Normal');
        if (weather !== 0) moveBasePower *= 2;
        break;
      }
      case 386: {
        const stages = input.defender?.statStages;
        if (!Array.isArray(stages) || stages.length < 8 || stages.some(v => !Number.isInteger(v) || v < -6 || v > 6))
          throw new Error('H&S Punishment requires authoritative defender stat stages');
        // CountBattlerStatIncreases(battlerDef, FALSE) excludes accuracy and evasion.
        moveBasePower = Math.min(200, 60 + 20 * stages.slice(1, 6).reduce((sum, v) => sum + Math.max(0, v), 0));
        break;
      }
      case 210: case 216: case 218: case 255: case 376: case 497: case 815:
        if (input.attacker?.hnsTransformed !== false || input.move.overrides?.basePower !== move.bp)
          throw new Error('H&S friendship/PP/counter power must be resolved by the boundary');
        if (input.move.hnsMoveId === 255 && move.bp === 0) failureScope = 'Fails: the user has no Stockpile.';
        if (input.move.hnsMoveId === 815)
          postBetaDamageScope = move.bp >= 350
            ? 'Counts the hits the user has taken so far; already at its 350 BP cap.'
            : 'Counts the hits the user has taken so far; gains 50 BP, up to its 350 BP cap, if it is hit again before it moves.';
        break;
      case 514: case 661: case 843:
        if (![0, 1].includes(input.attacker?.[liveConditionSpec.doublingTimer]))
          throw new Error('H&S Retaliate/Stomping Tantrum/Temper Flare requires its observed timer');
        break;
      case 645: case 818:
        if (!attacker.types?.some(t => String(t).toLowerCase() === liveConditionSpec.requiredType))
          throw new Error('H&S move fails unless its user has the required type');
        break;
      case 801: {
        const species = input.attacker?.hnsSpeciesId;
        if (!Number.isInteger(species)) throw new Error('H&S Raging Bull requires the live attacker species');
        if (HNS_RAGING_BULL_TYPES[species]) requireType(HNS_RAGING_BULL_TYPES[species]);
        break;
      }
      case 507:
        if (input.attacker?.hnsAttackerSemiInvulnerableState !== 0 || input.attacker?.hnsMultipleTurns !== false ||
            !Number.isInteger(input.field?.hnsFieldStatuses) || (input.field.hnsFieldStatuses & 0x20) !== 0)
          throw new Error('H&S Sky Drop requires a neutral grounded-phase state');
        postBetaDamageScope = 'Damaging-turn preview. Assumes current conditions when the target is dropped.';
        break;
      case 138:
        postBetaDamageScope = 'Deals damage only while the target is asleep; an awake target takes none.';
        break;
      case 173:
        postBetaDamageScope = 'Works only while the user is asleep; assumes its sleep state does not change before it moves.';
        break;
    }
  }
  const rolloutMetadata = hnsMoveMetadata.moves[String(input.move?.hnsMoveId)];
  const rolloutFamily = rolloutMetadata?.fixedSingleHitRollout === true;
  if (rolloutFamily || input.move?.hnsMoveEffect === 'EFFECT_ROLLOUT' || input.move?.hnsMoveFamily === 'FIXED_SINGLE_HIT_ROLLOUT') {
    const a = input.attacker, timer = a?.hnsRolloutTimer;
    if (!rolloutFamily || input.move.name?.toLowerCase() !== (input.move.hnsMoveId === 205 ? 'rollout' : 'ice ball') ||
        input.move.hnsMoveFamily !== 'FIXED_SINGLE_HIT_ROLLOUT' ||
        input.move.hnsMoveEffect !== rolloutMetadata.effect || input.move.hnsFixedSingleHit !== true ||
        input.move.hnsSourceType !== rolloutMetadata.type || input.move.hnsSourceCategory !== rolloutMetadata.category ||
        input.move.hnsSourceTarget !== rolloutMetadata.target || input.move.hnsSourcePriority !== rolloutMetadata.priority ||
        input.move.hnsSourceStrikeCount !== rolloutMetadata.strikeCount ||
        input.move.hnsIsOrdinary !== false || gameType !== 'Singles' || semiState !== 0 ||
        input.defender?.hnsSubstitute !== false || input.move.overrides?.basePower !== rolloutMetadata.power ||
        move.bp !== rolloutMetadata.power || input.move.hnsMakesContact !== rolloutMetadata.makesContact ||
        input.move.hnsSheerForceAffected !== rolloutMetadata.sheerForceAffected ||
        JSON.stringify(input.move.hnsMoveFlags) !== JSON.stringify(rolloutMetadata.immunityFlags) ||
        JSON.stringify(input.move.hnsMoveAbilityFlags) !== JSON.stringify(rolloutMetadata.abilityFlags) ||
        a?.hnsRechargeTimer !== 0 || !Number.isInteger(timer) || timer < 0 || timer > 4 || typeof a.hnsDefenseCurl !== 'boolean' ||
        typeof a.hnsMultipleTurns !== 'boolean' || a.hnsMultipleTurns !== (timer > 0) ||
        !Number.isInteger(a.hnsLockedMove) || a.hnsLockedMove < 0 || a.hnsLockedMove > 65535 ||
        a.hnsMultipleTurns && a.hnsLockedMove !== input.move.hnsMoveId || a.hnsRolloutStablePhase !== true)
      throw new Error('H&S Rollout current state or move authority invalid');
    moveBasePower = rolloutMetadata.power * 2 ** timer * (a.hnsDefenseCurl ? 2 : 1);
  }
  const gyroMetadata = hnsMoveMetadata.moves[String(input.move?.hnsMoveId)];
  const gyroFamily = gyroMetadata?.fixedSingleHitGyroBall === true;
  if (gyroFamily || input.move?.hnsMoveEffect === 'EFFECT_GYRO_BALL' || input.move?.hnsMoveFamily === 'FIXED_SINGLE_HIT_GYRO_BALL') {
    if (!gyroFamily || input.move.hnsMoveFamily !== 'FIXED_SINGLE_HIT_GYRO_BALL' ||
        input.move.hnsMoveEffect !== gyroMetadata.effect || input.move.hnsFixedSingleHit !== true ||
        input.move.hnsIsOrdinary !== false || gameType !== 'Singles' || semiState !== 0 ||
        input.defender?.hnsSubstitute !== false || input.move.overrides?.basePower !== 1 || move.bp !== 1 ||
        input.move.hnsMakesContact !== true || input.move.hnsSheerForceAffected !== false ||
        JSON.stringify(input.move.hnsMoveFlags) !== JSON.stringify(gyroMetadata.immunityFlags) ||
        JSON.stringify(input.move.hnsMoveAbilityFlags) !== JSON.stringify(gyroMetadata.abilityFlags))
      throw new Error('H&S Gyro Ball move or execution authority invalid');
    const attackerSpeed = hnsEffectiveSpeedAuthority(input.attacker, input, attacker, defender);
    const defenderSpeed = hnsEffectiveSpeedAuthority(input.defender, input, attacker, defender);
    moveBasePower = attackerSpeed === 0 ? 1 : Math.min(Number(25n * BigInt(defenderSpeed) / BigInt(attackerSpeed)) + 1, 150);
  }
  const electroMetadata = hnsMoveMetadata.moves[String(input.move?.hnsMoveId)];
  const electroFamily = electroMetadata?.fixedSingleHitElectroBall === true;
  if (electroFamily || input.move?.hnsMoveEffect === 'EFFECT_ELECTRO_BALL' || input.move?.hnsMoveFamily === 'FIXED_SINGLE_HIT_ELECTRO_BALL') {
    if (!electroFamily || input.move.hnsMoveId !== 486 || input.move.hnsMoveFamily !== 'FIXED_SINGLE_HIT_ELECTRO_BALL' ||
        input.move.hnsMoveEffect !== electroMetadata.effect || input.move.hnsFixedSingleHit !== true ||
        input.move.hnsIsOrdinary !== false || gameType !== 'Singles' || semiState !== 0 ||
        input.defender?.hnsSubstitute !== false || input.move.overrides?.basePower !== 1 || move.bp !== 1 ||
        input.move.hnsMakesContact !== false || input.move.hnsSheerForceAffected !== false ||
        JSON.stringify(input.move.hnsMoveFlags) !== JSON.stringify(electroMetadata.immunityFlags) ||
        JSON.stringify(input.move.hnsMoveAbilityFlags) !== JSON.stringify(electroMetadata.abilityFlags))
      throw new Error('H&S Electro Ball move or execution authority invalid');
    const attackerSpeed = hnsEffectiveSpeedAuthority(input.attacker, input, attacker, defender);
    const defenderSpeed = hnsEffectiveSpeedAuthority(input.defender, input, attacker, defender);
    if (defenderSpeed === 0) throw new Error('HNS_ELECTRO_BALL_DEFENDER_SPEED_ZERO');
    const index = Number(BigInt(attackerSpeed) / BigInt(defenderSpeed));
    moveBasePower = hnsSpeedContract.electroBallPowerTable[Math.min(index, 4)];
  }
  if (statusFamily || input.move?.hnsIsStatusDouble === true || input.move?.hnsStatusDoubleMask !== undefined ||
      input.move?.hnsMoveFamily === 'FIXED_SINGLE_HIT_STATUS_DOUBLE') {
    const raw = input.defender?.status1;
    if (!statusFamily || input.move?.hnsIsStatusDouble !== true ||
        input.move?.hnsMoveFamily !== 'FIXED_SINGLE_HIT_STATUS_DOUBLE' ||
        input.move?.hnsMoveEffect !== 'EFFECT_DOUBLE_POWER_ON_ARG_STATUS' ||
        input.move?.hnsStatusDoubleMask !== statusMetadata.statusDoubleMask ||
        input.move?.hnsFixedSingleHit !== true || input.move?.hnsIsOrdinary !== false || gameType !== 'Singles' || !hnsStatusWordValid(raw) ||
        !Number.isInteger(input.defender?.hnsEffectiveAbilityId) ||
        input.defender.hnsEffectiveAbilityId < 0 || input.defender.hnsEffectiveAbilityId > 310 ||
        (input.defender.hnsEffectiveAbilityId === 213) !== (defender.ability === 'Comatose') ||
        input.move?.overrides?.basePower !== statusMetadata.power ||
        input.defender?.hnsSubstitute !== false)
      throw new Error('H&S status-double authority missing or invalid');
    // CalcMoveBasePower: integer doubling precedes every base-power modifier.
    if (((raw | (input.defender.hnsEffectiveAbilityId === 213 ? hnsStatus.SLEEP : 0)) & statusMetadata.statusDoubleMask) !== 0)
      moveBasePower *= 2;
  }
  // The H&S request adapter supplies the already-authorized effective type here. Keep the
  // stage operand named explicitly so every type-sensitive modifier reads the same value.
  const effectiveMoveType = move.type;
  let typeEffectiveness = 1.0;
  const moveTypeRecord = gen.types.get(toID(effectiveMoveType));
  const defenderItem = String(input.defender?.item || defender.item || '').toLowerCase();
  const ringTarget = hnsActiveHoldEffect(input.defender, 'HOLD_EFFECT_RING_TARGET', 'ring target');
  const defenderHasAbilityShield = input.defender?.hnsAbilityShield === true ||
    hnsActiveHoldEffect(input.defender, 'HOLD_EFFECT_ABILITY_SHIELD', 'ability shield');
  const scrappyBypass = (attacker.ability === 'Scrappy' || attacker.ability === "Mind's Eye") &&
    (effectiveMoveType === 'Normal' || effectiveMoveType === 'Fighting');
  if (moveTypeRecord && defender.types) {
    for (const defType of defender.types) {
      if (defType && moveTypeRecord.effectiveness[defType] !== undefined) {
        let cell = moveTypeRecord.effectiveness[defType];
        if (freezeDryFamily && String(defType).toLowerCase() === 'water') cell = 2.0;
        const bypass = cell === 0 && (ringTarget || (scrappyBypass && String(defType).toLowerCase() === 'ghost'));
        typeEffectiveness *= bypass ? 1.0 : cell;
      }
    }
  }

  // Group C immunity evaluation is intentionally separate from the ADV damage arithmetic.
  // Keep the cause with its source so a type-chart zero can be distinguished from an ability,
  // held item, move flag, priority block, or Wonder Guard result.
  const immunityCauses = [];
  const addImmunity = (kind, source, name) => {
    immunityCauses.push({ kind, source, name });
    typeEffectiveness = 0;
  };
  const defenderAbility = defender.ability || '';
  const moveFlags = new Set(input.move?.hnsMoveFlags || []);
  const ignoresTargetAbility = moveFlags.has('ignoresTargetAbility');
  // Resolve target ability suppression once for every source-backed target branch. The pinned
  // GetBattlerAbilityInternal() checks Ability Shield before either bypass. Mold Breaker-family
  // and literal move-level bypasses both set moldBreakerActive; suppression then additionally
  // requires the defender's pinned breakable flag.
  const defenderAbilitySuppressed = !defenderHasAbilityShield &&
    HNS_BREAKABLE_DEFENDER_ABILITIES.has(defenderAbility) &&
    (ignoresTargetAbility || HNS_MOLD_BREAKER_FAMILY.has(attacker.ability));
  const bypassTargetAbility = defenderAbilitySuppressed;
  if (alwaysCritSpec) {
    const lands = !['Battle Armor', 'Shell Armor'].includes(defenderAbility) || defenderAbilitySuppressed;
    if (move.isCrit !== lands) throw new Error('H&S always-critical outcome does not match the defender ability');
  }
  if (weightScaledFamily) {
    const defenderWeight = hnsBattlerWeight(defender, input.defender, defenderAbilitySuppressed);
    if (weightScaledSpec.kind === 'target_weight') {
      moveBasePower = hnsLowKickBasePower(defenderWeight);
    } else {
      const attackerWeight = hnsBattlerWeight(attacker, input.attacker, false);
      moveBasePower = hnsHeatCrashBasePower(attackerWeight, defenderWeight);
    }
  }
  const hnsDamagingMove = move.category !== 'Status' && move.bp > 0;
  if (hnsDamagingMove && synchronoiseFamily) {
    const isRealType = (t) => {
      const s = String(t || '').toLowerCase();
      return Boolean(s) && s !== '???' && s !== 'mystery' && s !== 'none';
    };
    const atkSet = new Set(attacker.types.filter(isRealType).map(t => String(t).toLowerCase()));
    const sharesType = defender.types.filter(isRealType).some(t => atkSet.has(String(t).toLowerCase()));
    if (!sharesType) addImmunity('move', 'src/battle_script_commands.c:Synchronoise', 'Synchronoise');
  }
  // DoesOHKOMoveMissTarget: the KO never happens, at any accuracy. This is not type effectiveness, so it is
  // kept apart and applied only after every type adjustment (Iron Ball grounding resets that value).
  const ohkoFailures = [];
  if (fixedDamageSpec?.kind === 'ohko') {
    if (defender.level > attacker.level)
      ohkoFailures.push(['move', 'src/battle_util.c:10591', 'higher-level target']);
    if (defenderAbility === 'Sturdy' && !defenderAbilitySuppressed)
      ohkoFailures.push(['ability', 'src/battle_util.c:10597', 'Sturdy']);
    // The pinned same-type immunity (Sheer Cold) IS part of type effectiveness.
    if (defender.types?.some(t => String(t).toLowerCase() === fixedDamageSpec.immuneType))
      addImmunity('move', 'src/battle_util.c:8397', 'same-type target');
  }
  // Execution checks that make the selected move do nothing before damage is calculated.
  if (liveConditionSpec) {
    const asleep = (battler) => {
      const source = battler === defender ? input.defender : input.attacker;
      if (!hnsStatusWordValid(source?.status1) || !hnsAbilityIdentityValid(source, battler))
        throw new Error('H&S sleep-conditional move requires observed status and ability');
      return (source.status1 & hnsStatus.SLEEP) !== 0 || source.hnsEffectiveAbilityId === 213;
    };
    if (input.move.hnsMoveId === 138 && !asleep(defender))
      addImmunity('move', 'data/battle_scripts_1.s:2373', 'Dream Eater');
    if (input.move.hnsMoveId === 173 && !asleep(attacker))
      addImmunity('move', 'src/battle_move_resolution.c:1207', 'Snore');
    if (input.move.hnsMoveId === 507 &&
        (hnsBattlerWeight(defender, input.defender, defenderAbilitySuppressed) >= 2000 ||
         defender.types?.some(t => String(t).toLowerCase() === 'flying')))
      addImmunity('move', 'src/battle_move_resolution.c:1782', 'Sky Drop');
  }
  if (hnsDamagingMove && typeEffectiveness === 0 && !synchronoiseFamily) {
    addImmunity('type', 'src/data/types_info.h', 'type-chart');
  } else if (hnsDamagingMove && typeEffectiveness === 0 && immunityCauses.length === 0) {
    addImmunity('type', 'src/data/types_info.h', 'type-chart');
  }

  if (hnsDamagingMove && effectiveMoveType === 'Ground') {
    const ironBall = hnsActiveHoldEffect(input.defender, 'HOLD_EFFECT_IRON_BALL', 'iron ball');
    if (ironBall && defender.types?.some(t => String(t).toLowerCase() === 'flying')) {
      // Pinned Iron Ball override sets the accumulated effectiveness to neutral when it is the
      // only grounding source (the source explicitly ignores Iron Ball for this check).
      typeEffectiveness = 1.0;
      immunityCauses.splice(0, immunityCauses.length,
        ...immunityCauses.filter(cause => cause.kind !== 'type'));
    } else if (defenderAbility === 'Levitate' && !ironBall && !bypassTargetAbility) {
      addImmunity('ability', 'src/battle_util.c:8385', 'Levitate');
    } else if (hnsActiveHoldEffect(input.defender, 'HOLD_EFFECT_AIR_BALLOON', 'air balloon')) {
      addImmunity('item', 'src/battle_util.c:8392', 'Air Balloon');
    }
  }

  if (hnsDamagingMove && !bypassTargetAbility && defenderAbility === 'Wonder Guard' && typeEffectiveness <= 1.0) {
    addImmunity('ability', 'src/battle_util.c:8421', 'Wonder Guard');
  }

  if (hnsDamagingMove) {
    const typeAbsorbers = {
      'Volt Absorb': ['Electric', 'src/battle_util.c:2444'],
      'Motor Drive': ['Electric', 'src/battle_util.c:2457'],
      'Lightning Rod': ['Electric', 'src/battle_util.c:2461'],
      'Water Absorb': ['Water', 'src/battle_util.c:2448'],
      'Storm Drain': ['Water', 'src/battle_util.c:2465'],
      'Dry Skin': ['Water', 'src/battle_util.c:2448'],
      'Sap Sipper': ['Grass', 'src/battle_util.c:2469'],
      'Earth Eater': ['Ground', 'src/battle_util.c:2453'],
      'Well-Baked Body': ['Fire', 'src/battle_util.c:2473'],
      'Flash Fire': ['Fire', 'src/battle_util.c:2481']
    };
    const absorber = typeAbsorbers[defenderAbility];
    if (!bypassTargetAbility && absorber && absorber[0] === effectiveMoveType) {
      addImmunity('ability', absorber[1], defenderAbility);
    }
    const flagImmunity = defenderAbility === 'Soundproof' && moveFlags.has('soundMove')
      ? 'src/battle_util.c:2485'
      : defenderAbility === 'Bulletproof' && moveFlags.has('ballisticMove')
        ? 'src/battle_util.c:2489'
        : defenderAbility === 'Wind Rider' && moveFlags.has('windMove')
          ? 'src/battle_util.c:2477'
          : null;
    if (!bypassTargetAbility && flagImmunity) {
      addImmunity('ability', flagImmunity, defenderAbility);
    }
    const priority = input.move?.effectivePriority;
    const targetClass = input.move?.hnsTargetClass;
    if (!bypassTargetAbility && Number.isInteger(priority) && priority > 0 &&
        targetClass !== 12 && targetClass !== 13 &&
        ['Queenly Majesty', 'Dazzling', 'Armor Tail'].includes(defenderAbility)) {
      addImmunity('ability', 'src/battle_move_resolution.c:1406', defenderAbility);
    }
  }

  for (const failure of ohkoFailures) addImmunity(...failure);

  // Exact fixed damage is only compared with the observed maximum HP. The reconstructed one ignores the
  // target's real IVs and EVs and can be below its current HP, so an unread maximum is reported as null.
  const exactDamageFamily = fixedDamageFamily || endeavorFamily;
  const liveMaxHP = input.defender?.maxHpAtHit ?? null;
  if (exactDamageFamily && liveMaxHP !== null && (!Number.isInteger(liveMaxHP) || liveMaxHP < 1 ||
      liveMaxHP > 65535 || input.defender.hpAtHit > liveMaxHP))
    throw new Error('H&S live defender maximum HP is invalid');
  const maxHP = exactDamageFamily ? liveMaxHP : defender.maxHP();

  if (failureScope !== null) postBetaDamageScope = failureScope;
  if (move.category === 'Status' || move.bp === 0 || typeEffectiveness === 0 || failureScope !== null) {
    const zeroRolls = Array(fixedDamageRolls ? fixedDamageRolls.length : 16).fill(0);
    const descStr = attacker.name + ' ' + move.name + ' vs. ' + defender.name + ': 0-0' +
      (maxHP === null ? '' : ' (0 - 0%)');
    return {
      success: true,
      damage: zeroRolls,
      minDamage: 0,
      maxDamage: 0,
      range: [0, 0],
      desc: descStr,
      moveName: move.name,
      moveCategory: move.category,
      moveType: effectiveMoveType,
      movePower: moveBasePower,
      attackerName: attacker.name,
      attackerTypes: attacker.types,
      defenderName: defender.name,
      defenderTypes: defender.types,
      defenderMaxHP: maxHP,
      koChanceText: "",
      effectiveness: typeEffectiveness,
      immunityCause: immunityCauses[0] || null,
      immunityCauses,
      // Echo the exact ability/item operands this H&S path read, so host tests can prove that
      // no constructor/default substitution happened and that stripped items stayed absent.
      attackerAbility: attacker.ability || null,
      defenderAbility: defender.ability || null,
      attackerItem: attacker.item || null,
      defenderItem: defender.item || null,
      ...(semiInvulnerablePreview ? {
        damageScope: 'Damaging-turn preview. Assumes current conditions when the strike occurs.'
      } : postBetaDamageScope ? {
        damageScope: postBetaDamageScope
      } : {})
    };
  }

  if (exactDamageFamily) {
    const fixedRolls = fixedDamageRolls || Array(16).fill(fixedDamageValue);
    const fixedMax = fixedRolls[fixedRolls.length - 1];
    const pct = value => ((value / maxHP) * 100).toFixed(1);
    const descStr = attacker.name + ' ' + move.name + ' vs. ' + defender.name + ': ' +
      fixedDamageValue + '-' + fixedMax +
      (maxHP === null ? '' : ' (' + pct(fixedDamageValue) + ' - ' + pct(fixedMax) + '%)');
    return {
      success: true,
      damage: fixedRolls,
      minDamage: fixedDamageValue,
      maxDamage: fixedMax,
      range: [fixedDamageValue, fixedMax],
      desc: descStr,
      moveName: move.name,
      moveCategory: move.category,
      moveType: effectiveMoveType,
      movePower: moveBasePower,
      attackerName: attacker.name,
      attackerTypes: attacker.types,
      defenderName: defender.name,
      defenderTypes: defender.types,
      defenderMaxHP: maxHP,
      koChanceText: "",
      effectiveness: typeEffectiveness,
      immunityCause: null,
      immunityCauses: [],
      attackerAbility: attacker.ability || null,
      defenderAbility: defender.ability || null,
      attackerItem: attacker.item || null,
      defenderItem: defender.item || null,
      ...(postBetaDamageScope ? { damageScope: postBetaDamageScope } : {})
    };
  }

  const doubles = input.field?.hnsDoubles;
  const isPhysical = (move.category === 'Physical');
  const isSpecial = (move.category === 'Special');

  const hnsFieldStatuses = Number.isInteger(input.field?.hnsFieldStatuses)
    ? input.field.hnsFieldStatuses
    : 0;
  const wonderRoomActive = (hnsFieldStatuses & 0x4) !== 0;

  let rawAtk;
  if (crossStatAttackFamily && crossStatAttackSpec.kind === 'foul_play') {
    if (isPhysical) {
      rawAtk = (input.defender?.rawStats?.attack !== undefined)
        ? input.defender.rawStats.attack
        : (defender.rawStats ? defender.rawStats.atk : defender.stats.atk);
    } else {
      rawAtk = (input.defender?.rawStats?.spAttack !== undefined)
        ? input.defender.rawStats.spAttack
        : (defender.rawStats ? defender.rawStats.spa : defender.stats.spa);
    }
  } else if (crossStatAttackFamily && crossStatAttackSpec.kind === 'body_press') {
    if (isPhysical) {
      rawAtk = (input.attacker?.rawStats?.defense !== undefined)
        ? input.attacker.rawStats.defense
        : (attacker.rawStats ? attacker.rawStats.def : attacker.stats.def);
    } else {
      rawAtk = (input.attacker?.rawStats?.spDefense !== undefined)
        ? input.attacker.rawStats.spDefense
        : (attacker.rawStats ? attacker.rawStats.spd : attacker.stats.spd);
    }
  } else if (isPhysical) {
    rawAtk = (input.attacker?.rawStats?.attack !== undefined)
      ? input.attacker.rawStats.attack
      : (attacker.rawStats ? attacker.rawStats.atk : attacker.stats.atk);
  } else {
    rawAtk = (input.attacker?.rawStats?.spAttack !== undefined)
      ? input.attacker.rawStats.spAttack
      : (attacker.rawStats ? attacker.rawStats.spa : attacker.stats.spa);
  }

  const targetsDefBeforeRoom = psyshockFamily || isPhysical;
  const usesDefStat = wonderRoomActive ? !targetsDefBeforeRoom : targetsDefBeforeRoom;
  let rawDef;
  if (usesDefStat) {
    rawDef = (input.defender?.rawStats?.defense !== undefined)
      ? input.defender.rawStats.defense
      : (defender.rawStats ? defender.rawStats.def : defender.stats.def);
  } else {
    rawDef = (input.defender?.rawStats?.spDefense !== undefined)
      ? input.defender.rawStats.spDefense
      : (defender.rawStats ? defender.rawStats.spd : defender.stats.spd);
  }

  let atkStage = 0;
  if (crossStatAttackFamily && crossStatAttackSpec.kind === 'foul_play') {
    if (Array.isArray(input.defender?.statStages) && input.defender.statStages.length >= 6) {
      atkStage = isPhysical ? input.defender.statStages[1] : input.defender.statStages[4];
    } else if (input.defender?.boosts) {
      atkStage = isPhysical ? (input.defender.boosts.atk || 0) : (input.defender.boosts.spa || 0);
    } else if (defender.boosts) {
      atkStage = isPhysical ? (defender.boosts.atk || 0) : (defender.boosts.spa || 0);
    }
  } else if (crossStatAttackFamily && crossStatAttackSpec.kind === 'body_press') {
    // Pinned src/battle_util.c:6944-6948: under Wonder Room, Body Press keeps raw Defense but reads Sp.Def stage.
    const useSpDefStage = !isPhysical || wonderRoomActive;
    if (Array.isArray(input.attacker?.statStages) && input.attacker.statStages.length >= 6) {
      atkStage = useSpDefStage ? input.attacker.statStages[5] : input.attacker.statStages[2];
    } else if (input.attacker?.boosts) {
      atkStage = useSpDefStage ? (input.attacker.boosts.spd || 0) : (input.attacker.boosts.def || 0);
    } else if (attacker.boosts) {
      atkStage = useSpDefStage ? (attacker.boosts.spd || 0) : (attacker.boosts.def || 0);
    }
  } else if (Array.isArray(input.attacker?.statStages) && input.attacker.statStages.length >= 6) {
    atkStage = isPhysical ? input.attacker.statStages[1] : input.attacker.statStages[4];
  } else if (input.attacker?.boosts) {
    atkStage = isPhysical ? (input.attacker.boosts.atk || 0) : (input.attacker.boosts.spa || 0);
  } else if (attacker.boosts) {
    atkStage = isPhysical ? (attacker.boosts.atk || 0) : (attacker.boosts.spa || 0);
  }

  let defStage = 0;
  if (Array.isArray(input.defender?.statStages) && input.defender.statStages.length >= 6) {
    defStage = targetsDefBeforeRoom ? input.defender.statStages[2] : input.defender.statStages[5];
  } else if (input.defender?.boosts) {
    defStage = targetsDefBeforeRoom ? (input.defender.boosts.def || 0) : (input.defender.boosts.spd || 0);
  } else if (defender.boosts) {
    defStage = targetsDefBeforeRoom ? (defender.boosts.def || 0) : (defender.boosts.spd || 0);
  }

  if (ignoreDefStagesFamily || attacker.ability === 'Unaware') {
    defStage = 0;
  }
  if (defender.ability === 'Unaware' && !defenderAbilitySuppressed) {
    atkStage = 0;
  }
  if (move.isCrit) {
    if (atkStage < 0) atkStage = 0;
    if (defStage > 0) defStage = 0;
  }
  atkStage = Math.max(-6, Math.min(6, atkStage));
  defStage = Math.max(-6, Math.min(6, defStage));

  const atkRatio = HNS_STAT_STAGE_RATIOS[atkStage + 6];
  const attackAfterStages = Math.floor((rawAtk * atkRatio[0]) / atkRatio[1]);
  const defRatio = HNS_STAT_STAGE_RATIOS[defStage + 6];
  const defenseAfterStages = Math.floor((rawDef * defRatio[0]) / defRatio[1]);

  const attackerStatus = (attacker.status || input.attacker?.status || '').toLowerCase();
  const rawStatus1 = input.attacker?.status1;
  const hasStatusForGuts = Number.isInteger(rawStatus1)
    ? (rawStatus1 & HNS_STATUS1_ANY_MASK) !== 0
    : attackerStatus !== '';

  // CalcAttackStat's order: attacker ability modifiers, target ability modifiers, ally ability,
  // Ruin field effects, attacker hold effect, then the offensive badge. Each source keeps its
  // own UQ4.12 composition operator; the completed product is applied once to the staged integer.
  const attackModifier = createHnsModifierAccumulator();
  if (isPhysical && (attacker.ability === 'Huge Power' || attacker.ability === 'Pure Power')) {
    attackModifier.addHalfDown(8192);
  }
  if (attacker.ability === 'Guts' && isPhysical && hasStatusForGuts) {
    attackModifier.addHalfDown(6144);
  }
  if (attacker.ability === 'Hustle' && isPhysical) {
    attackModifier.addHalfDown(6144);
  }
  if (attacker.ability === 'Solar Power' && isSpecial &&
      isBattlerWeatherAffected(attacker, 'Sun', field, attacker, defender, input)) {
    attackModifier.addHalfDown(6144);
  }
  const explosionFamily = input.move?.hnsIsExplosion === true && input.move?.hnsMoveEffect === 'EFFECT_HIT' && [120,153].includes(input.move?.hnsMoveId);
  if (explosionFamily && input.move?.hnsExplosionUserHpAtDamage !== 0) throw new Error('Explosion damage-time HP missing');
  const attackerHp = explosionFamily ? 0 : input.attacker?.hp;
  const attackerMaxHp = input.attacker?.maxHP;
  if (attacker.ability === 'Defeatist' && Number.isInteger(attackerHp) &&
      Number.isInteger(attackerMaxHp) && attackerMaxHp > 0 && attackerHp >= 0 &&
      attackerHp <= attackerMaxHp && attackerHp <= Math.floor(attackerMaxHp / 2)) {
    attackModifier.addHalfDown(2048);
  }

  // State-backed attacker modifiers from the pinned CalcAttackStat ability switch. The read
  // operands are supplied only by the live H&S boundary; absent values deliberately leave policy
  // to refuse the request instead of treating them as neutral here.
  if (attacker.ability === 'Slow Start' && isPhysical &&
      Number.isInteger(input.attacker?.hnsSlowStartTimer) && input.attacker.hnsSlowStartTimer > 0) {
    attackModifier.addHalfDown(2048);
  }
  if (attacker.ability === 'Flash Fire' && effectiveMoveType === 'Fire' &&
      input.attacker?.hnsFlashFireBoosted === true) {
    attackModifier.addHalfDown(6144);
  }
  if (attacker.ability === 'Stakeout' && input.defender?.hnsIsFirstTurn === 2) {
    attackModifier.addHalfDown(8192);
  }
  if (attacker.ability === 'Gorilla Tactics' && isPhysical &&
      Number.isInteger(input.attacker?.hnsSelectedGimmick) && input.attacker.hnsSelectedGimmick !== 4 &&
      Number.isInteger(input.attacker?.hnsActiveGimmick) && input.attacker.hnsActiveGimmick !== 4) {
    // The independent active-gimmick policy still refuses unsupported Dynamax move semantics.
    attackModifier.addHalfUp(6144);
  }

  const paradoxEnabled = (battler, abilityName, isAttacker) => {
    if (battler?.hnsTransformed === true) return false;
    if (battler?.hnsTransformed !== false) return null;
    if (battler.hnsBoosterEnergyActivated === true) return true;
    if (battler.hnsBoosterEnergyActivated !== false) return null;
    if (abilityName === 'Quark Drive') return (hnsFieldStatuses & 0x100) !== 0;
    const rawWeather = input.field?.hnsWeatherWord;
    const sun = Number.isInteger(rawWeather) && (rawWeather & 0x18) !== 0;
    if (!sun) return false;
    return hnsGlobalWeatherEffect(attacker, defender, input);
  };
  const paradoxAttackStat = (battler) => {
    const stored = battler?.hnsParadoxBoostedStat;
    if (!Number.isInteger(stored) || stored < 0 || stored >= hnsGroupDDomains.NUM_STATS) return null;
    if (stored !== 0) return ({ 1: 'atk', 2: 'def', 3: 'spe', 4: 'spa', 5: 'spd' })[stored] ?? null;
    return hnsParadoxHighestStat(battler, (hnsFieldStatuses & 0x4) !== 0);
  };
  if (attacker.ability === 'Protosynthesis' || attacker.ability === 'Quark Drive') {
    const active = paradoxEnabled(input.attacker, attacker.ability, true);
    if (active === true &&
        ((isPhysical && paradoxAttackStat(input.attacker) === 'atk') ||
         (isSpecial && paradoxAttackStat(input.attacker) === 'spa'))) {
      attackModifier.addHalfUp(5325);
    }
  }

  // H&S 2.0.5 pinch abilities (src/battle_util.c CalcAttackStat): the attacker's ability
  // modifier is x1.5 when the effective move type matches the boosted type AND the live HP is at
  // or below maxHP/3 (integer division). This is an ATTACK-STAT modifier, composed with
  // uq4_12_multiply_half_down. Its position before defender abilities and badges mirrors
  // CalcAttackStat's attacker -> target -> hold effect -> badge order.
  // The HP operands are boundary-owned live gBattleMons values; when they are absent the branch
  // does not fire, and the Kotlin capability policy refuses a matching-type pinch request instead
  // of letting it be computed as inactive.
  const HNS_PINCH_TYPES = { Overgrow: 'Grass', Blaze: 'Fire', Torrent: 'Water', Swarm: 'Bug' };
  const pinchType = HNS_PINCH_TYPES[attacker.ability];
  const pinchHp = explosionFamily ? 0 : input.attacker?.hp;
  const pinchMaxHp = input.attacker?.maxHP;
  if (pinchType && effectiveMoveType === pinchType && Number.isInteger(pinchHp) && Number.isInteger(pinchMaxHp) &&
      pinchMaxHp > 0 && pinchHp <= Math.floor(pinchMaxHp / 3)) {
    attackModifier.addHalfDown(6144);
  }

  // Pinned CalcAttackStat modern ability branches use uq4_12_multiply (half-up), while the
  // older Attack-stat branches above use uq4_12_multiply_half_down. moveType/category here are
  // already the HnsMoveAuthority-resolved final values. Transistor is ×1.3 because the pinned
  // B_TRANSISTOR_BOOST config is GEN_LATEST; UQ_4_12(1.3) expands to 5325.
  switch (attacker.ability) {
    case 'Transistor':
      if (effectiveMoveType === 'Electric') attackModifier.addHalfUp(5325);
      break;
    case "Dragon's Maw":
      if (effectiveMoveType === 'Dragon') attackModifier.addHalfUp(6144);
      break;
    case 'Rocky Payload':
      if (effectiveMoveType === 'Rock') attackModifier.addHalfUp(6144);
      break;
    case 'Orichalcum Pulse': {
      // CalcAttackStat checks ctx->weather directly, unlike Solar Power's per-battler predicate.
      // However CalculateAndSetMoveDamage initializes ctx.weather through GetWeather(), which
      // globally returns NONE when HasWeatherEffect() is false (live Cloud Nine / Air Lock).
      const weatherStr = (field.weather || input.field?.weather || '').toLowerCase();
      const hasUtilityUmbrella = hnsActiveHoldEffect(
        input.attacker, 'HOLD_EFFECT_UTILITY_UMBRELLA', 'utility umbrella'
      );
      // B_WEATHER_SUN includes both ordinary and primal Sun bits (pinned battle.h:448).
      // The fallback is for the independent oracle harness, whose scenarios express this raw
      // word using its exact weather case; production sends hnsWeatherWord from the live reader.
      const rawWeather = input.field?.hnsWeatherWord;
      const hasRawSun = Number.isInteger(rawWeather)
        ? (rawWeather & 0x18) !== 0
        : weatherStr.includes('sun');
      // CalculateAndSetMoveDamage supplies ctx.weather from GetWeather(); GetWeather returns
      // B_WEATHER_NONE when HasWeatherEffect() is false (Cloud Nine / Air Lock on any live battler).
      const weatherEffect = hnsGlobalWeatherEffect(attacker, defender, input);
      if (isPhysical && hasRawSun && weatherEffect === true && !hasUtilityUmbrella) {
        // UQ_4_12(1.3333) is 5461, not a rational 4/3 replacement.
        attackModifier.addHalfUp(5461);
      }
      break;
    }
    case 'Hadron Engine':
      if ((hnsFieldStatuses & 0x100) !== 0 && isSpecial) {
        // Pinned CalcAttackStat uses uq4_12_multiply with UQ_4_12(1.3333) = 5461.
        attackModifier.addHalfUp(5461);
      }
      break;
    default:
      break;
  }

  if (doubles && ['Plus', 'Minus'].includes(attacker.ability) && isSpecial &&
      [57, 58].includes(doubles.attackerPartnerAbility)) attackModifier.addHalfDown(6144);

  if (attacker.ability === 'Flower Gift' && input.attacker?.hnsSpeciesId === 1061 && isPhysical &&
      isBattlerWeatherAffected(attacker, 'Sun', field, attacker, defender, input)) {
    attackModifier.addHalfDown(6144);
  }

  if (defender.ability === 'Thick Fat' && (effectiveMoveType === 'Fire' || effectiveMoveType === 'Ice')) {
    attackModifier.addHalfDown(2048);
  }
  if (doubles?.attackerPartnerAbility === 122 && doubles.attackerPartnerSpecies === 1061 &&
      isPhysical && String(field.weather || '').toLowerCase().includes('sun') &&
      hnsGlobalWeatherEffect(attacker, defender, input) === true) attackModifier.addHalfDown(6144);
  if (isSpecial && input.attacker?.hnsVesselOfRuin !== true && hnsRuinActive(input, 'hnsVesselOfRuin')) {
    attackModifier.addHalfDown(3072);
  }
  if (isPhysical && input.attacker?.hnsTabletsOfRuin !== true && hnsRuinActive(input, 'hnsTabletsOfRuin')) {
    attackModifier.addHalfDown(3072);
  }

  // Source CalcAttackStat hold-effect slot (after Ruin and before the offensive badge).
  // These predicates use the source-generated current/base species and the one shared effective
  // hold-effect descriptor; caller item names never qualify an H&S production request.
  const attackerItemEffect = hnsItemHoldEffect(input.attacker);
  const attackerItemActive = input.attacker?.hnsHoldEffectState === 'ACTIVE_EXACT';
  const attackerBaseSpecies = input.attacker?.hnsBaseSpeciesId;
  const activeGimmickKnown = Number.isInteger(input.attacker?.hnsActiveGimmick);
  const isDynamaxActive = activeGimmickKnown && input.attacker.hnsActiveGimmick === 4;
  if (attackerItemActive) {
    if (attackerItemEffect === 'HOLD_EFFECT_THICK_CLUB' && isPhysical &&
        (attackerBaseSpecies === 104 || attackerBaseSpecies === 105 || attackerBaseSpecies === 973)) attackModifier.addHalfDown(8192);
    if (attackerItemEffect === 'HOLD_EFFECT_LIGHT_BALL' && attackerBaseSpecies === 25)
      attackModifier.addHalfDown(8192);
    if (attackerItemEffect === 'HOLD_EFFECT_DEEP_SEA_TOOTH' && isSpecial &&
        input.attacker?.hnsSpeciesId === 366) attackModifier.addHalfDown(8192);
    if (attackerItemEffect === 'HOLD_EFFECT_CHOICE_BAND' && isPhysical) {
      if (!activeGimmickKnown) throw new Error('Choice Band requires authoritative active gimmick state');
      if (!isDynamaxActive) attackModifier.addHalfDown(6144);
    }
    if (attackerItemEffect === 'HOLD_EFFECT_CHOICE_SPECS' && isSpecial) {
      if (!activeGimmickKnown) throw new Error('Choice Specs requires authoritative active gimmick state');
      if (!isDynamaxActive) attackModifier.addHalfDown(6144);
    }
  }

  const atkBadge = isPhysical ? !!input.attacker?.badgeBoosts?.atk : !!input.attacker?.badgeBoosts?.spa;
  if (atkBadge) attackModifier.addHalfDown(4506);
  const userFinalAttack = Math.max(1, attackModifier.apply(attackAfterStages));

  // Defense-stage modifiers have their own accumulator so future defense abilities/items can be
  // inserted at the pinned CalcDefenseStat stage without changing base or final damage ordering.
  const defenseModifier = createHnsModifierAccumulator();
  if (defender.ability === 'Fur Coat' && usesDefStat && !defenderAbilitySuppressed) {
    defenseModifier.add(8192);
  }
  const defenderStatus1 = input.defender?.status1;
  const defenderStatusKnown = Number.isInteger(defenderStatus1) && (defenderStatus1 & ~0x1fff) === 0;
  if (defender.ability === 'Marvel Scale' && !defenderAbilitySuppressed && usesDefStat &&
      defenderStatusKnown && (defenderStatus1 & HNS_STATUS1_ANY_MASK) !== 0) {
    defenseModifier.addHalfDown(6144);
  }
  if (defender.ability === 'Flower Gift' && !defenderAbilitySuppressed &&
      input.defender?.hnsSpeciesId === 1061 && !usesDefStat &&
      isBattlerWeatherAffected(defender, 'Sun', field, attacker, defender, input)) {
    defenseModifier.addHalfDown(6144);
  }
  if (!defenderAbilitySuppressed && (defender.ability === 'Protosynthesis' || defender.ability === 'Quark Drive')) {
    const active = paradoxEnabled(input.defender, defender.ability, false);
    if (active === true &&
        ((isPhysical && paradoxAttackStat(input.defender) === 'def') ||
         (isSpecial && paradoxAttackStat(input.defender) === 'spd'))) {
      defenseModifier.addHalfUp(5325);
    }
  }
  if (defender.ability === 'Grass Pelt' && !defenderAbilitySuppressed &&
      (hnsFieldStatuses & 0x40) !== 0 && usesDefStat) {
    // Pinned CalcDefenseStat applies Grass Pelt after Fur Coat with the half-down operator.
    defenseModifier.addHalfDown(6144);
  }
  if (doubles?.defenderPartnerAbility === 122 && doubles.defenderPartnerSpecies === 1061 &&
      !usesDefStat && String(field.weather || '').toLowerCase().includes('sun') &&
      hnsGlobalWeatherEffect(attacker, defender, input) === true) defenseModifier.addHalfDown(6144);
  if (usesDefStat && input.defender?.hnsSwordOfRuin !== true && hnsRuinActive(input, 'hnsSwordOfRuin')) {
    defenseModifier.addHalfDown(3072);
  }
  if (!usesDefStat && input.defender?.hnsBeadsOfRuin !== true && hnsRuinActive(input, 'hnsBeadsOfRuin')) {
    defenseModifier.addHalfDown(3072);
  }
  // Source CalcDefenseStat hold-effect slot uses the exact usesDefStat result, including
  // Wonder Room. Eviolite's selected species is generated from current/transformed live state.
  const defenderItemEffect = hnsItemHoldEffect(input.defender);
  if (input.defender?.hnsHoldEffectState === 'ACTIVE_EXACT') {
    if (defenderItemEffect === 'HOLD_EFFECT_ASSAULT_VEST' && !usesDefStat)
      defenseModifier.addHalfDown(6144);
    if (defenderItemEffect === 'HOLD_EFFECT_DEEP_SEA_SCALE' && !usesDefStat &&
        input.defender?.hnsSpeciesId === 366) defenseModifier.addHalfDown(8192);
    if (defenderItemEffect === 'HOLD_EFFECT_METAL_POWDER' && usesDefStat &&
        input.defender?.hnsSpeciesId === 132 && input.defender?.hnsTransformed === false)
      defenseModifier.addHalfDown(8192);
    if (defenderItemEffect === 'HOLD_EFFECT_EVIOLITE' && input.defender?.hnsEvioliteCanEvolve === true)
      defenseModifier.addHalfDown(6144);
  }
  const defBadge = isPhysical ? !!input.defender?.badgeBoosts?.def : !!input.defender?.badgeBoosts?.spd;
  if (defBadge) defenseModifier.add(4506);
  const targetFinalDefense = Math.max(1, defenseModifier.apply(defenseAfterStages));

  // CalcMoveBasePowerAfterModifiers has a separate fixed-point accumulator from the two stat
  // stages. Preserve the Group C Dry Skin × Wise Glasses composition correction.
  const basePowerModifier = createHnsModifierAccumulator(halfUp);
  // EFFECT_KNOCK_OFF: x1.5 when the target holds an item it can lose (Sticky Hold is not read).
  if (knockOffBoost) basePowerModifier.addHalfUp(6144);
  // EFFECT_RETALIATE / EFFECT_STOMPING_TANTRUM: doubled while the observed timer is 1.
  if (liveConditionSpec?.doublingTimer && input.attacker[liveConditionSpec.doublingTimer] === 1)
    basePowerModifier.addHalfUp(8192);
  // EFFECT_MAGNITUDE shares Earthquake's Grassy Terrain slot; this family is refused on a hidden target.
  if (input.move?.hnsMoveId === 222 && (hnsFieldStatuses & 0x40) !== 0) basePowerModifier.addHalfUp(2048);
  // EFFECT_BRINE: source hp <= maxHP / 2, before Helping Hand/Gems/abilities/items.
  if (brineFamily && input.defender.hpAtHit <= Math.floor(input.defender.maxHpAtHit / 2))
    basePowerModifier.addHalfUp(8192);
  // EFFECT_FACADE: source STATUS1_BURN | STATUS1_PSN_ANY | STATUS1_PARALYSIS | STATUS1_FROSTBITE.
  if (facadeFamily && Number.isInteger(input.attacker?.status1) &&
      (input.attacker.status1 & 0x10d8) !== 0)
    basePowerModifier.addHalfUp(8192);
  // EFFECT_SOLAR_BEAM: halves BP in Rain, Sandstorm, Hail/Snow, or Fog unless suppressed.
  // Utility Umbrella only suppresses Rain/Sun (B_WEATHER_RAIN = 0x07), not Sandstorm/Hail/Snow/Fog (0x1e0).
  if (solarFamily) {
    const rawWeather = input.field?.hnsWeatherWord;
    const weatherStr = String(field.weather || input.field?.weather || '').toLowerCase();
    const hasUmbrella = hnsActiveHoldEffect(input.attacker, 'HOLD_EFFECT_UTILITY_UMBRELLA', 'utility umbrella');
    const lowLightWeather = Number.isInteger(rawWeather)
      ? (((rawWeather & 0x07) !== 0 && !hasUmbrella) || (rawWeather & 0x1e0) !== 0)
      : ((weatherStr.includes('rain') && !hasUmbrella) ||
         weatherStr.includes('sand') || weatherStr.includes('hail') ||
         weatherStr.includes('snow') || weatherStr.includes('fog'));
    if (lowLightWeather && hnsGlobalWeatherEffect(attacker, defender, input) === true)
      basePowerModifier.addHalfUp(2048);
  }
  const earthquakeFamily = input.move?.hnsIsEarthquake === true && input.move?.hnsMoveEffect === 'EFFECT_EARTHQUAKE';
  if (earthquakeFamily) {
    if (gameType !== 'Singles' || ![89, 523].includes(input.move?.hnsMoveId) ||
        input.move?.hnsDamagesUnderground !== (input.move?.hnsMoveId === 89) ||
        !(semiState === 0 || semiState === 1 && input.move.hnsDamagesUnderground))
      throw new Error('H&S Earthquake execution authority missing or unsupported');
    // EFFECT_EARTHQUAKE precedes Gems/terrain/abilities. Raw field bit, never groundedness.
    if ((hnsFieldStatuses & 0x40) !== 0 && semiState === 0) basePowerModifier.addHalfUp(2048);
  }
  for (let i = 0; i < (doubles?.helpingHand || 0); i++) basePowerModifier.addHalfUp(6144);
  // The pinned Gem boost is recorded before terrain and ability modifiers in the early
  // CalcMoveBasePowerAfterModifiers "various effects" block (src/battle_util.c:6633-6634).
  // Its operand is the current matching Gem's generated item type/parameter under the shared
  // effective-hold-effect authority; after an earlier hit, the live current item is ITEM_NONE.
  const earlyGem = hnsActiveGem(input.attacker);
  const earlyGemType = earlyGem?.type;
  if (earlyGemType === effectiveMoveType.toLowerCase()) {
    basePowerModifier.addHalfUp(4096 + Math.floor((4096 * Math.min(earlyGem.param, 100) + 50) / 100));
  }
  // Move Charge and Wind Power/Electromorphosis write the same observed volatile.
  // Pinned battle_util.c:6635: after Gems, before terrain; never infer it from ability.
  const chargeTimer = input.attacker?.hnsChargeTimer;
  if (chargeTimer !== undefined && (!Number.isInteger(chargeTimer) || chargeTimer < 0 || chargeTimer > 2)) {
    throw new Error('Invalid H&S Charge timer');
  }
  if (effectiveMoveType === 'Electric' && chargeTimer > 0) basePowerModifier.addHalfUp(8192);
  // Technician reads CalcMoveBasePower's result, including the reviewed Gyro/Electro dynamic
  // powers above. It never reads their source placeholder power 1. Matching move flags are generated
  // from the pinned MoveInfo table and rebound by move ID; caller move data cannot set them.
  const abilityMoveFlags = new Set(input.move?.hnsMoveAbilityFlags || []);
  const contactAuthority = hnsContactAuthority(move, attacker, input);
  const ateBoost = input.move?.overrides?.ateBoost === true;
  const status1 = input.attacker?.status1;
  const statusKnown = Number.isInteger(status1) && (status1 & ~0x1fff) === 0;
  const statusHas = (mask) => statusKnown && (status1 & mask) !== 0;
  // Pinned CalcMoveBasePowerAfterModifiers terrain subgroup (src/battle_util.c:6639-6645).
  // The masks are from the boundary-owned gFieldStatuses word; applicability booleans come from
  // HnsTerrainAuthority, which shares IsBattlerTerrainAffected's live grounding contract with the
  // Kotlin field/ability/item policies. Caller `field.terrain` text never enters this path.
  if ((hnsFieldStatuses & 0x40) !== 0 &&
      input.field?.hnsTerrainAttackerAffected === true && effectiveMoveType === 'Grass') {
    basePowerModifier.addHalfUp(5325);
  }
  if ((hnsFieldStatuses & 0x80) !== 0 &&
      input.field?.hnsTerrainDefenderAffected === true && effectiveMoveType === 'Dragon') {
    basePowerModifier.addHalfUp(2048);
  }
  if ((hnsFieldStatuses & 0x100) !== 0 &&
      input.field?.hnsTerrainAttackerAffected === true && effectiveMoveType === 'Electric') {
    basePowerModifier.addHalfUp(5325);
  }
  if ((hnsFieldStatuses & 0x200) !== 0 &&
      input.field?.hnsTerrainAttackerAffected === true && effectiveMoveType === 'Psychic') {
    basePowerModifier.addHalfUp(5325);
  }
  switch (attacker.ability) {
    case 'Rivalry': {
      const atkGender = input.attacker?.hnsGender;
      const defGender = input.defender?.hnsGender;
      if (atkGender && defGender && atkGender !== 'UNKNOWN' && defGender !== 'UNKNOWN' &&
          atkGender !== 'GENDERLESS' && defGender !== 'GENDERLESS') {
        if (atkGender === defGender) basePowerModifier.addHalfUp(5120);
        else basePowerModifier.addHalfUp(3072);
      }
      break;
    }
    case 'Analytic':
      // Pinned src/battle_util.c Analytic excludes EFFECT_FUTURE_SIGHT, whatever the turn order.
      if (input.move?.hnsMoveEffect !== 'EFFECT_FUTURE_SIGHT' &&
          input.attacker?.hnsAnalyticTurnOrder === 'LAST_TO_MOVE') basePowerModifier.addHalfUp(5325);
      break;
    case 'Supreme Overlord': {
      const count = input.attacker?.hnsSupremeOverlordCounter;
      if (Number.isInteger(count) && count >= 0 && count <= 5) {
        // PercentToUQ4_12 rounds (4096 * percent + 50) / 100; the function then adds 1.0.
        const modifier = 4096 + Math.floor((4096 * count * 10 + 50) / 100);
        basePowerModifier.addHalfUp(modifier);
      }
      break;
    }
    case 'Reckless':
      if (input.move?.hnsMoveEffect === 'EFFECT_RECOIL' || input.move?.hnsMoveEffect === 'EFFECT_RECOIL_IF_MISS')
        basePowerModifier.add(4915);
      break;
    case 'Technician':
      if (moveBasePower <= 60) basePowerModifier.add(6144);
      break;
    case 'Sheer Force':
      if (input.move?.hnsMoveId === 143 ||
          (input.move?.hnsSheerForceAffected === true && input.move?.hnsUnknownSheerForce !== true))
        basePowerModifier.addHalfUp(5325);
      break;
    case 'Sand Force': {
      const rawWeather = input.field?.hnsWeatherWord;
      // Sand Force reads the effective global ctx.weather, not the raw weather flags and not
      // IsBattlerWeatherAffected. Cloud Nine / Air Lock therefore suppress it; Utility Umbrella
      // does not. Keep Sandstorm independently outside production weather support.
      if (Number.isInteger(rawWeather) && (rawWeather & 0x20) !== 0 &&
          hnsGlobalWeatherEffect(attacker, defender, input) === true &&
          ['Steel', 'Rock', 'Ground'].includes(effectiveMoveType)) basePowerModifier.addHalfUp(5325);
      break;
    }
    case 'Tough Claws':
      if (contactAuthority === true) basePowerModifier.addHalfUp(5325);
      break;
    case 'Iron Fist':
      if (abilityMoveFlags.has('punchingMove')) basePowerModifier.add(4915);
      break;
    case 'Strong Jaw':
      if (abilityMoveFlags.has('bitingMove')) basePowerModifier.add(6144);
      break;
    case 'Mega Launcher':
      if (abilityMoveFlags.has('pulseMove')) basePowerModifier.add(6144);
      break;
    case 'Sharpness':
      if (abilityMoveFlags.has('slicingMove')) basePowerModifier.add(6144);
      break;
    case 'Punk Rock':
      if (moveFlags.has('soundMove')) basePowerModifier.add(5325);
      break;
    case 'Water Bubble':
      if (effectiveMoveType === 'Water') basePowerModifier.add(8192);
      break;
    case 'Steelworker':
      if (effectiveMoveType === 'Steel') basePowerModifier.add(6144);
      break;
    case 'Steely Spirit':
      if (effectiveMoveType === 'Steel') basePowerModifier.add(6144);
      break;
    case 'Toxic Boost':
      if (isPhysical && statusHas(0x88)) basePowerModifier.add(6144);
      break;
    case 'Flare Boost':
      if (isSpecial && statusHas(0x10)) basePowerModifier.add(6144);
      break;
    case 'Refrigerate':
      if (effectiveMoveType === 'Ice' && ateBoost) basePowerModifier.add(4915);
      break;
    case 'Pixilate':
      if (effectiveMoveType === 'Fairy' && ateBoost) basePowerModifier.add(4915);
      break;
    case 'Aerilate':
      if (effectiveMoveType === 'Flying' && ateBoost) basePowerModifier.add(4915);
      break;
    case 'Galvanize':
      if (effectiveMoveType === 'Electric' && ateBoost) basePowerModifier.add(4915);
      break;
    case 'Normalize':
      if (effectiveMoveType === 'Normal' && ateBoost) basePowerModifier.add(4915);
      break;
    default:
      break;
  }
  const auraActive = (name) => doubles ? doubles.fieldAbilities.includes(
    {'Dark Aura': 186, 'Fairy Aura': 187, 'Aura Break': 188}[name]) : [
    [attacker, explosionFamily ? {...input.attacker, hpAtHit: 0, hp: 0} : input.attacker], [defender, input.defender],
  ].some(([b, source]) => {
    const hp = [source?.hpAtHit, source?.hp, source?.curHP].find(Number.isInteger);
    return b.ability === name && !(b === defender && bypassTargetAbility) &&
      Number.isInteger(hp) && hp > 0 &&
      source?.hnsGastroAcid !== true &&
      ![input.attacker, input.defender].some((p) => p?.hnsNeutralizingGas === true && p?.hnsGastroAcid !== true);
  });
  if ((effectiveMoveType === 'Dark' && auraActive('Dark Aura')) ||
      (effectiveMoveType === 'Fairy' && auraActive('Fairy Aura'))) {
    basePowerModifier.addHalfUp(auraActive('Aura Break') ? 3072 : 5448);
  }
  if (doubles?.attackerPartnerAbility === 249 || doubles?.attackerPartnerAbility === 217 && isSpecial)
    basePowerModifier.addHalfUp(5325);
  if (doubles?.attackerPartnerAbility === 252 && effectiveMoveType === 'Steel')
    basePowerModifier.addHalfUp(6144);
  // CalcMoveBasePowerAfterModifiers target-ability slot follows attacker, field, and partner
  // abilities and precedes held items. Compose it into the same half-up product before applying
  // the completed product once to integer base power.
  if (!bypassTargetAbility) {
    if ((defenderAbility === 'Heatproof' || defenderAbility === 'Water Bubble') &&
        effectiveMoveType === 'Fire') {
      basePowerModifier.add(2048);
    } else if (defenderAbility === 'Dry Skin' && effectiveMoveType === 'Fire') {
      basePowerModifier.add(5120);
    }
  }
  const item = (input.attacker?.item || attacker.item || '').toLowerCase();
  const attackerHoldEffect = hnsItemHoldEffect(input.attacker);
  const itemParam = input.attacker?.hnsHoldEffectParam;
  const itemType = input.attacker?.hnsItemType;
  const baseSpecies = input.attacker?.hnsBaseSpeciesId;
  const typeBoostType = HNS_TYPE_POWER_ITEMS[item];
  const matchesItemType = typeof itemType === 'string' &&
    itemType.toLowerCase() === effectiveMoveType.toLowerCase();
  // Keep the hold-effect branches in pinned source order. The accumulator uses uq4_12_multiply
  // (half-up), and therefore reordering these factors can change the final base power.
  if (attackerItemActive && attackerHoldEffect === 'HOLD_EFFECT_MUSCLE_BAND' &&
      isPhysical && Number.isInteger(itemParam)) {
    basePowerModifier.addHalfUp(4096 + Math.floor((4096 * Math.min(itemParam, 100)) / 100));
  }
  if ((attackerItemActive && attackerHoldEffect === 'HOLD_EFFECT_WISE_GLASSES') ||
      (!input.attacker?.hnsHoldEffectState && item === 'wise glasses')) {
    if (isSpecial) basePowerModifier.add(4505);
  }
  if (attackerItemActive && Number.isInteger(itemParam)) {
    const sigType = ({
      HOLD_EFFECT_LUSTROUS_ORB: ['Water', 'Dragon'],
      HOLD_EFFECT_ADAMANT_ORB: ['Steel', 'Dragon'],
      HOLD_EFFECT_GRISEOUS_ORB: ['Ghost', 'Dragon']
    })[attackerHoldEffect];
    const sigSpecies = ({ HOLD_EFFECT_LUSTROUS_ORB: 484, HOLD_EFFECT_ADAMANT_ORB: 483,
      HOLD_EFFECT_GRISEOUS_ORB: 487 })[attackerHoldEffect];
    const soulDew = attackerHoldEffect === 'HOLD_EFFECT_SOUL_DEW' &&
      (input.attacker?.hnsSpeciesId === 380 || input.attacker?.hnsSpeciesId === 381) &&
      ['Psychic', 'Dragon'].includes(effectiveMoveType);
    if ((sigType && baseSpecies === sigSpecies && sigType.includes(effectiveMoveType)) || soulDew) {
      basePowerModifier.addHalfUp(4096 + Math.floor((4096 * Math.min(itemParam, 100) + 50) / 100));
    }
  }
  if ((attackerItemActive && ['HOLD_EFFECT_TYPE_POWER', 'HOLD_EFFECT_PLATE'].includes(attackerHoldEffect) &&
       matchesItemType && Number.isInteger(itemParam)) ||
      (!input.attacker?.hnsHoldEffectState && typeBoostType === effectiveMoveType)) {
    if (attackerItemActive) {
      basePowerModifier.addHalfUp(4096 + Math.floor((4096 * Math.min(itemParam, 100) + 50) / 100));
    } else {
      // Legacy oracle vectors predate the generated item-operand descriptor.
      basePowerModifier.add(4915);
    }
  }
  if (attackerItemActive && attackerHoldEffect === 'HOLD_EFFECT_PUNCHING_GLOVE' &&
      abilityMoveFlags.has('punchingMove')) basePowerModifier.addHalfUp(4506);
  else if (!input.attacker?.hnsHoldEffectState && item === 'punching glove' &&
      abilityMoveFlags.has('punchingMove')) basePowerModifier.addHalfUp(4506);
  if (attackerItemActive && attackerHoldEffect === 'HOLD_EFFECT_OGERPON_MASK' && baseSpecies === 1416)
    basePowerModifier.addHalfUp(4915);
  const bp = basePowerModifier.apply(moveBasePower);

  const level = attacker.level || 50;
  let dmg = calculateHnsBaseDamage(bp, userFinalAttack, targetFinalDefense, level);

  // H&S applies the Gen-III spread reduction only when GetMoveTargetCount(ctx) == 2, i.e. when
  // the move actually hits both present opposing battlers. The move's static target class alone
  // is NOT sufficient: Rock Slide against a single remaining foe has target count 1 and is not
  // halved, while the same move with both foes present has count 2 and is halved. That count is
  // live battle state, so it must be supplied explicitly as `field.targetCount`; when it is
  // absent this fails closed instead of guessing from gameType + target class.
  if (gameType === 'Doubles') {
    const targetCount = input.field?.targetCount;
    if (targetCount === undefined || targetCount === null) {
      throw new Error(
        'H&S Doubles spread move requires field.targetCount (GetMoveTargetCount); refusing to guess the spread modifier'
      );
    }
    if (typeof targetCount !== 'number' || !Number.isInteger(targetCount) || targetCount < 1) {
      throw new Error('field.targetCount must be a positive integer, got ' + JSON.stringify(targetCount));
    }
    if (targetCount === 2) {
      dmg = applyHnsFinalDamageModifiers(dmg, [2048]);
    }
  }

  const weatherStr = (field.weather || input.field?.weather || '').toLowerCase();
  const defenderUmbrella = hnsActiveHoldEffect(
    input.defender, 'HOLD_EFFECT_UTILITY_UMBRELLA', 'utility umbrella'
  );
  if (hnsGlobalWeatherEffect(attacker, defender, input) === true && !defenderUmbrella && weatherStr.includes('rain')) {
    if (effectiveMoveType === 'Fire') dmg = applyHnsFinalDamageModifiers(dmg, [2048]);
    else if (effectiveMoveType === 'Water') dmg = applyHnsFinalDamageModifiers(dmg, [6144]);
  } else if (hnsGlobalWeatherEffect(attacker, defender, input) === true && !defenderUmbrella && weatherStr.includes('sun')) {
    if (effectiveMoveType === 'Water') dmg = applyHnsFinalDamageModifiers(dmg, [2048]);
    else if (effectiveMoveType === 'Fire') dmg = applyHnsFinalDamageModifiers(dmg, [6144]);
  }

  if (move.isCrit) {
    dmg = applyHnsFinalDamageModifiers(dmg, [8192]);
  }

  const hasStab = attacker.types && attacker.types.some(t => t.toLowerCase() === effectiveMoveType.toLowerCase());
  const stabMod = (attacker.ability === 'Adaptability') ? 8192 : 6144;

  const isBurnedStatus = Number.isInteger(rawStatus1)
    ? (rawStatus1 & HNS_STATUS1_BURN_MASK) !== 0
    : attackerStatus === 'brn';
  const isBurned = isPhysical && isBurnedStatus && !facadeFamily &&
    !(attacker.ability === 'Guts' && hasStatusForGuts);

  let screenModifier = HNS_UQ4_12_ONE;
  // Raging Bull removes screens before its damage is calculated.
  if (!move.isCrit && attacker.ability !== 'Infiltrator' && input.move?.hnsMoveId !== 801) {
    const defSide = field.defenderSide || input.field?.defenderSide;
    if (isPhysical && defSide?.isReflect) screenModifier = 2048;
    if (!isPhysical && defSide?.isLightScreen) screenModifier = 2048;
  }
  if (screenModifier !== HNS_UQ4_12_ONE && gameType === 'Doubles') screenModifier = 2732;

  // GetOtherModifiers is its own pinned UQ4.12 accumulation stage after STAB, effectiveness and
  // burn. Keep each named source slot in order, including neutral slots that this production
  // subset does not model: target state, screens, Collision Course/Electro Drift, ability slots,
  // defender partner, then item slots. The ability and item order depends on unmodified speeds.
  const otherFinalModifier = createHnsModifierAccumulator();
  const targetStateFinalModifier = HNS_UQ4_12_ONE; // Active Glaive Rush/Tar Shot contexts fail closed.
  const collisionCourseFinalModifier = HNS_UQ4_12_ONE; // Collision Course/Electro Drift are out of the ordinary move allow-list.
  const defenderPartnerAbilityFinalModifier = doubles?.defenderPartnerAbility === 132 ? 3072 : HNS_UQ4_12_ONE;
  let attackerItemFinalModifier = HNS_UQ4_12_ONE;
  let defenderItemFinalModifier = HNS_UQ4_12_ONE;
  if (input.attacker?.hnsHoldEffectState === 'ACTIVE_EXACT') {
    const effect = hnsItemHoldEffect(input.attacker);
    if (effect === 'HOLD_EFFECT_LIFE_ORB') attackerItemFinalModifier = 5324; // UQ_4_12_FLOORED(1.3)
    else if (effect === 'HOLD_EFFECT_EXPERT_BELT' && typeEffectiveness >= 2.0)
      attackerItemFinalModifier = 4915;
    else if (effect === 'HOLD_EFFECT_METRONOME' && Number.isInteger(input.attacker?.hnsMetronomeItemCounter) &&
        Number.isInteger(input.attacker?.hnsHoldEffectParam)) {
      const turns = Math.min(input.attacker.hnsMetronomeItemCounter, 5);
      const boostBase = Math.floor((4096 * input.attacker.hnsHoldEffectParam + 50) / 100);
      attackerItemFinalModifier = 4096 + boostBase * turns;
    }
  }
  if (input.defender?.hnsHoldEffectState === 'ACTIVE_EXACT' &&
      hnsItemHoldEffect(input.defender) === 'HOLD_EFFECT_RESIST_BERRY') {
    const berryState = input.defender?.hnsResistBerryState;
    const berryModifier = input.defender?.hnsResistBerryModifierQ12;
    if (berryState === 'APPLIES') {
      if (!Number.isInteger(berryModifier) || ![1024, 2048].includes(berryModifier) ||
          input.defender?.hnsResistBerryItemId !== input.defender?.hnsRawItemId) {
        throw new Error('H&S resist-berry authority is malformed or bound to a different live item');
      }
      defenderItemFinalModifier = berryModifier;
    } else if (berryState === 'NOT_APPLICABLE' || berryState === 'BLOCKED_BY_UNNERVE') {
      // The Kotlin authority is shared with request-local ability policy and is the sole source
      // for the exact berry predicate and Unnerve/Ripen decision.
    } else if (input.defender?.hnsHoldEffectState !== undefined) {
      throw new Error('H&S resist-berry activation requires the shared live-state authority');
    } else {
      // Fixture-only fallback for the independent differential oracle's legacy direct-JS vectors.
      const berryType = input.defender?.hnsItemType;
      const berryTypeMatches = typeof berryType === 'string' &&
        berryType.toLowerCase() === effectiveMoveType.toLowerCase();
      if (berryTypeMatches && (effectiveMoveType === 'Normal' || typeEffectiveness >= 2.0))
        defenderItemFinalModifier = defender.ability === 'Ripen' ? 1024 : 2048;
    }
  }
  otherFinalModifier.add(targetStateFinalModifier);
  // GetMinimizeModifier: first in GetOtherModifiers (battle_util.c:7501,7722), before Underground/Dive/screens.
  if (HNS_MINIMIZE_DOUBLE_DAMAGE_MOVE_IDS.has(input.move?.hnsMoveId)) {
    if (typeof input.defender?.hnsMinimize !== 'boolean') {
      throw new Error('H&S minimizeDoubleDamage move requires explicit boolean defender.hnsMinimize');
    }
    if (input.defender.hnsMinimize === true) otherFinalModifier.add(8192);
  }
  // GetUndergroundModifier: after Minimize, before Dive/Airborne/screens and ability/item slots.
  if (earthquakeFamily && input.move.hnsDamagesUnderground && semiState === 1) otherFinalModifier.add(8192);
  // GetOtherModifiers: Dive follows Underground and precedes Airborne/screens.
  if (underwaterFamily && semiState === 2) otherFinalModifier.add(8192);
  otherFinalModifier.add(screenModifier);
  otherFinalModifier.add(collisionCourseFinalModifier);
  const rawAttackerSpeed = input.attacker?.rawStats?.speed !== undefined
    ? input.attacker.rawStats.speed
    : (attacker.rawStats ? attacker.rawStats.spe : attacker.stats.spe);
  const rawDefenderSpeed = input.defender?.rawStats?.speed !== undefined
    ? input.defender.rawStats.speed
    : (defender.rawStats ? defender.rawStats.spe : defender.stats.spe);
  // These are named slots in the pinned GetOtherModifiers product. Tinted Lens/Neuroforce/Sniper
  // use the attacker slot; Filter/Solid Rock/Prism Armor/Multiscale/Shadow Shield/Ice Scales join
  // Punk Rock in the defender slot, preserving source speed order and half-down product arithmetic.
  let attackerAbilityFinalModifier = HNS_UQ4_12_ONE;
  switch (attacker.ability) {
    case 'Neuroforce':
      if (typeEffectiveness >= 2.0) attackerAbilityFinalModifier = 5120;
      break;
    case 'Sniper':
      if (move.isCrit) attackerAbilityFinalModifier = 6144;
      break;
    case 'Tinted Lens':
      if (typeEffectiveness <= 0.5) attackerAbilityFinalModifier = 8192;
      break;
  }

  const defenderFinalAbility = defenderAbilitySuppressed ? '' : defender.ability;
  let defenderAbilityFinalModifier = HNS_UQ4_12_ONE;
  switch (defenderFinalAbility) {
    case 'Punk Rock':
      if (moveFlags.has('soundMove')) defenderAbilityFinalModifier = 2048;
      break;
    case 'Filter':
    case 'Solid Rock':
    case 'Prism Armor':
      if (typeEffectiveness >= 2.0) defenderAbilityFinalModifier = 3072;
      break;
    case 'Multiscale':
    case 'Shadow Shield': {
      const hpAtHit = input.defender?.hpAtHit;
      const maxHpAtHit = input.defender?.maxHpAtHit;
      if (Number.isInteger(hpAtHit) && Number.isInteger(maxHpAtHit) && maxHpAtHit > 0 &&
          hpAtHit === maxHpAtHit) defenderAbilityFinalModifier = 2048;
      break;
    }
    case 'Ice Scales':
      if (move.category === 'Special') defenderAbilityFinalModifier = 2048;
      break;
    case 'Fluffy':
      if (effectiveMoveType === 'Fire' && contactAuthority === false) defenderAbilityFinalModifier = 8192;
      else if (effectiveMoveType !== 'Fire' && contactAuthority === true) defenderAbilityFinalModifier = 2048;
      break;
  }
  if (rawAttackerSpeed >= rawDefenderSpeed) {
    otherFinalModifier.add(attackerAbilityFinalModifier);
    otherFinalModifier.add(defenderAbilityFinalModifier);
    otherFinalModifier.add(defenderPartnerAbilityFinalModifier);
    otherFinalModifier.add(attackerItemFinalModifier);
    otherFinalModifier.add(defenderItemFinalModifier);
  } else {
    otherFinalModifier.add(defenderAbilityFinalModifier);
    otherFinalModifier.add(defenderPartnerAbilityFinalModifier);
    otherFinalModifier.add(attackerAbilityFinalModifier);
    otherFinalModifier.add(defenderItemFinalModifier);
    otherFinalModifier.add(attackerItemFinalModifier);
  }

  // ApplyModifiersAfterDmgRoll makes distinct sequential calls in pinned order: STAB, type
  // effectiveness, burn, and finally the accumulated GetOtherModifiers product.
  const postRollModifierStages = [];
  if (hasStab) postRollModifierStages.push(stabMod);
  if (typeEffectiveness !== 1.0) {
    postRollModifierStages.push(Math.round(typeEffectiveness * HNS_UQ4_12_ONE));
  }
  if (isBurned) postRollModifierStages.push(2048);
  postRollModifierStages.push(otherFinalModifier.value());

  const damageArray = [];
  for (let r = 85; r <= 100; r++) {
    let x = Math.floor((dmg * r) / 100);
    for (const modifier of postRollModifierStages) {
      x = applyHnsFinalDamageModifiers(x, [modifier]);
    }
    if (x === 0) x = 1;
    if (falseSwipeCap !== null && x > falseSwipeCap) x = falseSwipeCap;
    damageArray.push(x);
  }

  const minDmg = damageArray[0];
  const maxDmg = damageArray[15];
  const range = [minDmg, maxDmg];
  const minPct = ((minDmg / maxHP) * 100).toFixed(1);
  const maxPct = ((maxDmg / maxHP) * 100).toFixed(1);
  const descStr = attacker.name + ' ' + move.name + ' vs. ' + defender.name + ': ' + minDmg + '-' + maxDmg + ' (' + minPct + ' - ' + maxPct + '%)';

  const response = {
    success: true,
    damage: damageArray,
    minDamage: minDmg,
    maxDamage: maxDmg,
    range: range,
    desc: descStr,
    moveName: move.name,
    moveCategory: move.category,
    moveType: effectiveMoveType,
    // CalcMoveBasePower before its modifiers, so a dynamic move never reports its placeholder power.
    movePower: moveBasePower,
    attackerName: attacker.name,
    attackerTypes: attacker.types,
    defenderName: defender.name,
    defenderTypes: defender.types,
    defenderMaxHP: maxHP,
    koChanceText: "",
    effectiveness: typeEffectiveness,
    immunityCause: null,
    immunityCauses: [],
    attackerAbility: attacker.ability || null,
    defenderAbility: defender.ability || null,
    attackerItem: attacker.item || null,
    defenderItem: defender.item || null
  };
  if (semiInvulnerablePreview)
    response.damageScope = 'Damaging-turn preview. Assumes current conditions when the strike occurs.';
  else if (postBetaDamageScope)
    response.damageScope = postBetaDamageScope;
  return response;
}

// One response for a move whose power is rolled on use: every tier's 16 rolls, each repeated by its weight,
// so the sorted list is the exact distribution of the damaging results.
function hnsRandomPowerResponse(spec, strike) {
  const tiers = spec.tiers.map(([power, weight]) => ({ power, weight, response: strike(power) }));
  const first = tiers[0].response;
  if (first.maxDamage === 0) return { ...first, movePower: 0 };
  const damage = tiers.flatMap(({ weight, response }) =>
    response.damage.flatMap(roll => Array(weight).fill(roll))).sort((a, b) => a - b);
  const min = damage[0], max = damage[damage.length - 1];
  const pct = value => ((value / first.defenderMaxHP) * 100).toFixed(1);
  return { ...first, damage, minDamage: min, maxDamage: max, range: [min, max],
    // The likeliest tier; damageScope lists all of them.
    movePower: tiers.reduce((best, tier) => tier.weight > best.weight ? tier : best).power,
    desc: first.desc.replace(/: \d+-\d+ \(.*\)$/, ': ' + min + '-' + max + ' (' + pct(min) + ' - ' + pct(max) + '%)') };
}

// Source-equivalent subset of IsBattlerWeatherAffected for the request-local weather branch.
// The boundary has already rebound ordinary weather and effective abilities/items from live state.
function isBattlerWeatherAffected(battler, requestedWeather, field, attacker, defender, input) {
  if (field.weather !== requestedWeather) return false;
  if (hnsGlobalWeatherEffect(attacker, defender, input) !== true) return false;
  // Utility Umbrella is consumed here only to decide the holder's weather-affected predicate;
  // the separate item capability policy remains responsible for its independent limitation.
  const holder = battler === attacker ? input.attacker : input.defender;
  if (hnsActiveHoldEffect(holder, 'HOLD_EFFECT_UTILITY_UMBRELLA', 'utility umbrella')) return false;
  return true;
}

function hnsItemHoldEffect(source) {
  if (!source || source.hnsHoldEffectState !== 'ACTIVE_EXACT') return null;
  return typeof source.hnsEffectiveHoldEffect === 'string' ? source.hnsEffectiveHoldEffect : null;
}

/** Use the shared descriptor when present; legacy name fallback is test-fixture-only. */
function hnsActiveHoldEffect(source, effect, legacyName) {
  if (source?.hnsHoldEffectState !== undefined) return hnsItemHoldEffect(source) === effect;
  return String(source?.item || '').toLowerCase() === legacyName;
}

// Source-equivalent global HasWeatherEffect() result used by branches that inspect ctx.weather.
// This deliberately does not consider Utility Umbrella; only IsBattlerWeatherAffected does.
// null means a living-state operand needed to resolve a suppressor was not observed.
function hnsGlobalWeatherEffect(attacker, defender, input) {
  if (input.field?.hnsDoubles) return !input.field.hnsDoubles.fieldAbilities.some(id => id === 13 || id === 76);
  for (const [battler, source] of [[attacker, input.attacker], [defender, input.defender]]) {
    if (!['Cloud Nine', 'Air Lock'].includes(battler?.ability)) continue;
    const hp = battler === attacker && input.move?.hnsIsExplosion === true ? 0 : [source?.hpAtHit, source?.hp, source?.curHP].find(Number.isInteger);
    if (!Number.isInteger(hp)) return null;
    if (hp > 0 && source?.hnsGastroAcid !== true) return false;
  }
  return true;
}

function hnsRuinActive(input, volatileName) {
  if (input.field?.hnsDoubles) {
    const bits = {hnsVesselOfRuin: 1, hnsSwordOfRuin: 2, hnsTabletsOfRuin: 4, hnsBeadsOfRuin: 8};
    return (input.field.hnsDoubles.ruinFlags & bits[volatileName]) !== 0;
  }
  const battlers = [input.attacker || {}, input.defender || {}];
  // IsNeutralizingGasOnField and IsRuinStatusActive inspect the stored volatiles, not HP.
  const gas = battlers.some((b) => b.hnsNeutralizingGas === true && b.hnsGastroAcid !== true);
  return battlers.some((b) => {
    if (b.hnsGastroAcid === true || b[volatileName] !== true) return false;
    if (!gas || b.ability === 'Neutralizing Gas' || b.hnsAbilityShield === true) return true;
    return false;
  });
}


// Pinned GetBattlerTotalSpeedStat. Consumes boundary operands; action order is never read.
function hnsEffectiveSpeedAuthority(b, input, attacker, defender) {
  const fail = () => { throw new Error('H&S effective-Speed operands unread or unsupported'); };
  const raw = b?.rawStats?.speed, stage = b?.statStages?.[3];
  const side = b?.hnsSideStatuses, weather = input.field?.hnsWeatherWord, field = input.field?.hnsFieldStatuses;
  if (!Number.isInteger(raw) || raw < 1 || raw > 65535 || !Number.isInteger(stage) || stage < -6 || stage > 6 ||
      ![0, 64].includes(b.status1) || !Number.isInteger(side) || side < 0 || side > 0xffffffff ||
      !Number.isInteger(weather) || (weather & ~0x19) !== 0 || !Number.isInteger(field) ||
      typeof b.badgeBoosts?.spe !== 'boolean' || !Number.isInteger(b.hnsEffectiveAbilityId) ||
      !['ACTIVE_EXACT', 'SUPPRESSED_NONE'].includes(b.hnsHoldEffectState) ||
      typeof b.hnsEffectiveHoldEffect !== 'string' ||
      hnsSpeedContract.abilities[String(b.hnsEffectiveAbilityId)] !== b.ability ||
      !Number.isInteger(b.hnsRawItemId) || hnsSpeedContract.holdEffects[String(b.hnsRawItemId)] === undefined ||
      (b.hnsHoldEffectState === 'ACTIVE_EXACT' ? hnsSpeedContract.holdEffects[String(b.hnsRawItemId)] !== b.hnsEffectiveHoldEffect :
        b.hnsEffectiveHoldEffect !== 'HOLD_EFFECT_NONE')) fail();
  const activeWeather = hnsGlobalWeatherEffect(attacker, defender, input);
  if (typeof activeWeather !== 'boolean') fail();
  const ratio = HNS_STAT_STAGE_RATIOS[stage + 6];
  let speed = Math.floor(raw * ratio[0] / ratio[1]);
  const ability = b.hnsEffectiveAbilityId, hold = hnsItemHoldEffect(b);
  if (activeWeather && hold !== 'HOLD_EFFECT_UTILITY_UMBRELLA' &&
      (ability === 33 && (weather & 1) || ability === 34 && (weather & 0x18))) speed *= 2;
  if (ability === 95 && b.status1 !== 0) speed = Math.floor(speed * 150 / 100);
  else if (ability === 207 && (field & 0x100)) speed *= 2;
  else if (ability === 112) {
    if (!Number.isInteger(b.hnsSlowStartTimer) || b.hnsSlowStartTimer < 0 || b.hnsSlowStartTimer > 7) fail();
    if (b.hnsSlowStartTimer !== 0) speed = Math.floor(speed / 2);
  } else if (ability === 281 || ability === 282) {
    if (typeof b.hnsTransformed !== 'boolean' || typeof b.hnsBoosterEnergyActivated !== 'boolean') fail();
    if (!b.hnsTransformed && (b.hnsBoosterEnergyActivated || ability === 281 && activeWeather && (weather & 0x18) ||
        ability === 282 && (field & 0x100))) {
      if (!Number.isInteger(b.hnsParadoxBoostedStat) || b.hnsParadoxBoostedStat < 1 || b.hnsParadoxBoostedStat > 5) fail();
      if (b.hnsParadoxBoostedStat === 3) speed = Math.floor(speed * 150 / 100);
    }
  } else if (ability === 84) {
    // Oracle-only operand: production boundary never transports Unburden activation.
    if (typeof b.hnsUnburdenActive !== 'boolean') fail();
    if (b.hnsUnburdenActive) speed *= 2;
  }
  if (b.badgeBoosts.spe) speed = halfDown(4506, speed);
  if (['HOLD_EFFECT_MACHO_BRACE', 'HOLD_EFFECT_POWER_ITEM', 'HOLD_EFFECT_IRON_BALL'].includes(hold)) speed = Math.floor(speed / 2);
  else if (hold === 'HOLD_EFFECT_CHOICE_SCARF') {
    if (!Number.isInteger(b.hnsActiveGimmick)) fail();
    if (b.hnsActiveGimmick !== 4) speed = Math.floor(speed * 150 / 100);
  } else if (hold === 'HOLD_EFFECT_QUICK_POWDER') {
    if (!Number.isInteger(b.hnsSpeciesId)) fail();
    if (b.hnsSpeciesId === 132) {
      if (typeof b.hnsTransformed !== 'boolean') fail();
      if (!b.hnsTransformed) speed *= 2;
    }
  }
  if (side & 0x10) speed *= 2;
  if (b.status1 === 64 && ability !== 95) speed = Math.floor(speed / 4);
  if (side & 0x400) speed = Math.floor(speed / 4);
  return speed;
}

function hnsParadoxHighestStat(battler, wonderRoom) {
  const raw = battler?.rawStats;
  const stages = battler?.statStages;
  if (!raw || !Array.isArray(stages) || stages.length < 6) return null;
  // GetParadoxHighestStatId compares post-stage stat values, preserving the first stat on ties.
  // The pinned order is Attack, Defense, Sp. Atk, Sp. Def, then Speed. Wonder Room swaps the
  // base-stat source for Def/Sp. Def while keeping each stat's own stage ratio.
  const candidates = [
    ['atk', raw.attack, 1],
    ['def', wonderRoom ? raw.spDefense : raw.defense, 2],
    ['spa', raw.spAttack, 4],
    ['spd', wonderRoom ? raw.defense : raw.spDefense, 5],
    ['spe', raw.speed, 3],
  ];
  let best = null;
  for (const [name, stat, statIndex] of candidates) {
    if (!Number.isInteger(stat) || stat <= 0 || !Number.isInteger(stages[statIndex])) return null;
    const stage = Math.max(-6, Math.min(6, stages[statIndex]));
    const ratio = HNS_STAT_STAGE_RATIOS[stage + 6];
    const value = Math.floor((stat * ratio[0]) / ratio[1]);
    if (best === null || value > best.value) best = { name, value };
  }
  return best?.name ?? null;
}

      const field = new Field(fieldOptions);

      if (input.typeSystem === 'hns_2_0_5') {
        requireHnsMoveIdentity(input);
        requireHnsSharedOperands(input);
        const repeatedAuthority = hnsRepeatedStrikeAuthority(gen, input, attacker, defender, move, field);
        const strike = power => calculateHnsDamage(gen, attacker, defender, move, field, input, power);
        const randomPower = HNS_RANDOM_POWER_SPECS[input.move?.hnsMoveId];
        if (randomPower) return JSON.stringify(assertDamageContract(hnsRandomPowerResponse(randomPower, strike)));
        const growing = repeatedAuthority?.escalatingPower ?? null;
        const response = strike(growing);
        return JSON.stringify(assertDamageContract(repeatedAuthority === null ? response : hnsRepeatedStrikeResponse(response, repeatedAuthority,
          input.move.isCrit === true, input.defender.maxHpAtHit, growing === null ? [] : [strike(2 * growing), strike(3 * growing)])));
      }

      const result = calculate(gen, attacker, defender, move, field);

      // Multi-hit moves keep the library's per-hit shape: it assumes a hit count and repeats the first
      // hit's power, so a summed total would misstate Gen III Fury Attack or Triple Kick.
      const damageArray = Array.isArray(result.damage) ? result.damage : [result.damage];
      const minDmg = damageArray[0];
      const maxDmg = damageArray[damageArray.length - 1];
      const isImmune = maxDmg === 0;
      const range = result.range ? result.range() : [minDmg, maxDmg];
      const ko = (!isImmune && result.kochance) ? result.kochance(false) : null;
      let descStr = '';
      if (isImmune) {
        descStr = attacker.name + ' ' + move.name + ' vs. ' + defender.name + ': 0-0 (0 - 0%)';
      } else {
        try {
          descStr = result.fullDesc ? result.fullDesc('%', false) : (result.desc ? result.desc() : '');
        } catch (e) {
          descStr = '';
        }
      }

      let typeEffectiveness = 1;
      const moveTypeRecord = gen.types.get(toID(move.type));
      if (moveTypeRecord && defender.types) {
        for (const defType of defender.types) {
          if (defType && moveTypeRecord.effectiveness[defType] !== undefined) {
            typeEffectiveness *= moveTypeRecord.effectiveness[defType];
          }
        }
      }

      return JSON.stringify(assertDamageContract({
        success: true,
        damage: damageArray,
        minDamage: minDmg,
        maxDamage: maxDmg,
        range: range,
        desc: descStr,
        moveName: move.name,
        moveCategory: move.category,
        moveType: move.type,
        movePower: move.bp,
        attackerName: attacker.name,
        attackerTypes: attacker.types,
        defenderName: defender.name,
        defenderTypes: defender.types,
        defenderMaxHP: defender.maxHP(),
        koChanceText: ko ? ko.text : "",
        effectiveness: typeEffectiveness
      }));
    } catch (e) {
      return JSON.stringify({
        success: false,
        error: e.message || String(e)
      });
    }
  }
};
