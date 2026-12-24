// DualDex Pokemon Champions calculator entrypoint.
//
// Bundled to app/src/main/assets/champions_calc_bundle.js by
// `npm run build:champions`; evaluated in its own QuickJS context.
//
// Request: { mode, attacker, defender, move, field? }
//
//   mode 'champions_sp'  Pokemon Champions: flat Level 50, no IVs, 66 Stat Points
//                        with at most 32 per stat (`sps`), Mega Evolution
//                        (`megaForm`), Champions move rebalance.
//   mode 'gen9_ev'       standard Gen 9: `evs` / `ivs` / `level`, vanilla moves,
//                        no Mega Evolution.
//
// The two are never mixed: `sps` in gen9_ev, or `evs`/`ivs` in champions_sp,
// is an error rather than a conversion.
//
// Stat formula (champions_sp, B = base stat, N = nature 1.1 / 1 / 0.9)
//   HP    = floor((2*B + 31) / 2) + 60 + SP           = B + SP + 75
//   other = floor((floor((2*B + 31) / 2) + 5 + SP) * N) = floor((B + SP + 20) * N)
//   (HP with base 1, i.e. Shedinja, is always 1.)
// This is the Level 50, 31 IV main-series formula with EV = 0 for SP 0 and
// EV = 8*SP - 4 otherwise, because floor((8*SP - 4) / 4) = 2*SP - 1 makes
// floor((2*B + 31 + 2*SP - 1) / 2) = B + 15 + SP. The engine is therefore fed
// those EVs and computes exact Champions stats itself. SP 32/32/2 maps to
// 252/252/12 = 516 EVs, so the 510 EV cap must NOT be applied here.
//
// Terastallization and the Ruin / Paradox abilities are supported because they
// are requested toggles, with main-series Gen 9 behaviour. As of Regulation M-D
// Champions battles are Mega-only, so a Tera request is flagged in
// `assumptions`. Tera STAB: 2x when the Tera Type is an original type, 1.5x
// otherwise. Stellar: 2x on original types and 1.2x (4915/4096), not 1.5x, on
// others, on the first use of each type (`move.isStellarFirstUse`).

import { Generations } from '@smogon/calc';
import { isGrounded } from '@smogon/calc/dist/mechanics/util';
import { CHAMPIONS_MEGAS, CHAMPIONS_MOVES, CHAMPIONS_ONLY_ABILITIES } from './champions-data.js';
import {
  MOVE_KEYS, RUIN_FLAGS, buildField, buildMove, buildPokemon, checkKeys, fail, hasOwn, isSuppressed, jsonBoundary, lookup, oneOf,
  optionalBool, optionalInt, parseBoostedStat, parseEvIvSpread, parseMoveOptions, parseStatTable, parseTera, runCalculation, sumStats,
  withEffectiveAbility,
} from './modern-common.js';

const MAX_PER_STAT = 32;
const MAX_TOTAL_SP = 66;
const LEVEL = 50;
const gens = Generations.get(9);

const spToEv = (sp) => (sp === 0 ? 0 : 8 * sp - 4);
const evToSp = (ev) => (ev === 0 ? 0 : (ev + 4) / 8);

function parseSpSpread(where, raw) {
  const sps = parseStatTable(where + '.sps', raw.sps, 0, MAX_PER_STAT, 0);
  const total = sumStats(sps);
  if (total > MAX_TOTAL_SP) fail(where + '.sps total ' + total + ' exceeds ' + MAX_TOTAL_SP);
  if (raw.level !== undefined && raw.level !== LEVEL) fail(where + '.level is always ' + LEVEL + ' in Champions');
  const evs = {};
  for (const stat of Object.keys(sps)) evs[stat] = spToEv(sps[stat]);
  return { evs, ivs: undefined, level: LEVEL };
}

function resolveMega(where, raw, species, item) {
  if (typeof raw.megaForm !== 'string' || !hasOwn(CHAMPIONS_MEGAS, raw.megaForm)) {
    fail(where + '.megaForm is not a Champions Mega form: ' + JSON.stringify(raw.megaForm));
  }
  const [base, stone, ability, patch] = CHAMPIONS_MEGAS[raw.megaForm];
  if (species.name !== base) fail(where + '.megaForm ' + raw.megaForm + ' needs species ' + base + ', got ' + species.name);
  if (item !== undefined && item !== stone) fail(where + '.megaForm ' + raw.megaForm + ' needs ' + stone + ', got ' + item);
  if (raw.teraType !== undefined && raw.teraType !== null) fail(where + ' cannot be both Mega Evolved and Terastallized');
  return { name: raw.megaForm, item: stone, ability, patch };
}

function rulesFor(mode) {
  const isChampions = mode === 'champions_sp';
  return {
    gens,
    extraKeys: ['level', 'teraType', 'boostedStat', 'alliesFainted'].concat(isChampions ? ['sps'] : ['evs', 'ivs']),
    spread: isChampions ? parseSpSpread : parseEvIvSpread,
    mega: isChampions ? resolveMega : (where) => fail(where + '.megaForm: Mega Evolution is not available in gen9_ev mode'),
    gimmicks: (where, raw, species, ability) => ({
      teraType: parseTera(gens, where, raw),
      boostedStat: parseBoostedStat(where, raw, ability),
      alliesFainted: optionalInt(where, raw, 'alliesFainted', 0, 5, 0),
    }),
  };
}

const FIELD_RULES = {
  gameType: 'Doubles',
  weathers: ['Sun', 'Rain', 'Sand', 'Snow'],
  terrains: ['Electric', 'Grassy', 'Misty', 'Psychic'],
  fieldFlags: RUIN_FLAGS,
  sideFlags: ['isAuroraVeil', 'isBattery', 'isPowerSpot', 'isSteelySpirit'],
};

function parseMove(mode, raw, attacker, gameType, assumptions) {
  checkKeys('move', raw, MOVE_KEYS.concat('isStellarFirstUse'));
  const data = lookup(gens.moves, 'move.name', raw.name);
  if (data.isZ || data.isMax) fail('move.name: Z-Moves and Max Moves do not exist here: ' + data.name);
  const isStellarFirstUse = optionalBool('move', raw, 'isStellarFirstUse');
  if (isStellarFirstUse && attacker.teraType !== 'Stellar') fail('move.isStellarFirstUse needs attacker.teraType Stellar');
  const overrides = mode === 'champions_sp' && hasOwn(CHAMPIONS_MOVES, data.name) ? CHAMPIONS_MOVES[data.name] : undefined;
  const options = parseMoveOptions(raw, data, attacker, gameType, false, overrides, assumptions);
  options.isStellarFirstUse = isStellarFirstUse;
  return { data, options };
}

// Moves whose type is not changed by Aerilate-style abilities.
const FIXED_TYPE_MOVES = [
  'Revelation Dance', 'Judgment', 'Nature Power', 'Techno Blast', 'Multi-Attack', 'Natural Gift', 'Weather Ball', 'Terrain Pulse', 'Struggle',
];
// Abilities that keep their owner from being burned.
const BURN_IMMUNE_ABILITIES = ['Comatose', 'Purifying Salt', 'Thermal Exchange', 'Water Bubble', 'Water Veil'];
const SUN_SENSITIVE_MOVES = ['Weather Ball', 'Solar Beam', 'Solar Blade', 'Hydro Steam'];

/** Both arguments as the engine left them: suppressed abilities, disabled items and removed terrain are gone. */
const canBeBurned = (pokemon, field) => !pokemon.status && !pokemon.hasType('Fire') && !pokemon.hasAbility(...BURN_IMMUNE_ABILITIES)
  && !(field.hasTerrain('Misty') && isGrounded(pokemon, field));

/**
 * @smogon/calc 0.11.0 does not know the Champions-only abilities. Each one that
 * can change this hit is replaced by an existing mechanic with the identical
 * modifier in the identical modifier slot; where no exact substitute exists the
 * request is refused. Substitutions only reach the engine, never the response.
 */
function adaptChampionsAbilities(attacker, defender, parsedMove, move, battle) {
  const field = battle.field;
  const engine = {};
  const labels = [];
  const data = parsedMove.data;
  const unsupported = (ability, why) => fail(ability + ' ' + why + ' is not modelled');
  const swapAbility = (role, pokemon, ability, extra) => {
    engine[role] = Object.assign(pokemon.clone(), { ability }, extra);
    labels.push([role + 'Ability', ability, pokemon.ability]);
  };
  let verify;

  const active = (pokemon, other) => (CHAMPIONS_ONLY_ABILITIES.includes(pokemon.ability) && !isSuppressed(pokemon, other, field) ? pokemon.ability : '');
  const attacking = active(attacker, defender);
  const user = withEffectiveAbility(attacker, defender, field);
  const defending = active(defender, attacker);

  if (field.defenderSide.isProtected && move.flags.contact && (attacking === 'Piercing Drill' || user.hasAbility('Unseen Fist'))) {
    unsupported(attacker.ability, 'quarter damage through Protect');
  }
  // Champions doubles instead of x1.5; 0.11.0 has no x2 base-power ability to stand in for it.
  if (user.hasAbility('Toxic Boost') && attacker.hasStatus('psn', 'tox') && move.category === 'Physical') {
    unsupported('Toxic Boost', 'at its Champions strength');
  }
  if (attacking === 'Fire Mane') {
    // x1.5 Attack modifier on Fire moves == activated Flash Fire.
    swapAbility('attacker', attacker, 'Flash Fire', { abilityOn: true });
  } else if (attacking === 'Eelevate') {
    swapAbility('attacker', attacker, 'Levitate');
  } else if (attacking === 'Dragonize' && move.type === 'Normal' && !FIXED_TYPE_MOVES.includes(data.name)) {
    // Normal -> Dragon at x1.2 base power == a Dragon move with Dragon Fang. The
    // real item is always the Mega Stone, which has no effect on the user's damage.
    if (field.isMagicRoom) unsupported('Dragonize', 'in Magic Room');
    engine.attacker = Object.assign(attacker.clone(), { ability: undefined, item: 'Dragon Fang' });
    const overrides = Object.assign({}, parsedMove.options.overrides, { type: 'Dragon' });
    engine.move = buildMove(gens, attacker, data, Object.assign({}, parsedMove.options, { overrides }));
    labels.push(['attackerItem', 'Dragon Fang', undefined], ['attackerAbility', undefined, 'Dragonize']);
  } else if (attacking === 'Mega Sol' && !field.hasWeather('Sun')
      && (field.weather || move.hasType('Fire', 'Water') || SUN_SENSITIVE_MOVES.includes(data.name))) {
    // The user's moves act as in sunlight whatever the real weather is, so the
    // Sandstorm SpD / Snow Def boosts do not apply either. Presenting real
    // sunlight is only equivalent when nothing on the target's side reacts to it.
    if (defender.hasAbility('Air Lock', 'Cloud Nine', 'Protosynthesis', 'Flower Gift') || field.defenderSide.isFlowerGift) {
      unsupported('Mega Sol', 'against this target');
    }
    engine.field = field.clone();
    engine.field.weather = 'Sun';
    labels.push(['weather', 'Sun', undefined], ['attackerAbility', undefined, 'Mega Sol']);
  }

  if (defending === 'Eelevate') {
    swapAbility('defender', defender, 'Levitate');
  } else if (defending === 'Aura Guard' && move.flags.contact) {
    // x0.5 on contact == Fluffy, except that Fluffy also doubles Fire moves.
    swapAbility('defender', defender, 'Fluffy');
    verify = (result) => {
      if (result.move.type === 'Fire') unsupported('Aura Guard', 'against a Fire contact move');
    };
  }
  if (defending === 'Spicy Spray') {
    // Every strike burns its user, so later physical strikes would be halved.
    verify = (result) => {
      if (result.move.category === 'Physical' && Array.isArray(result.damage) && Array.isArray(result.damage[0])
          && canBeBurned(result.attacker, result.field)) {
        unsupported('Spicy Spray', 'against a multi-strike physical move');
      }
    };
  }
  // Piercing Drill does not change an unprotected hit.
  return { engine, labels, verify };
}

function relabel(mode, labels, rawDesc) {
  for (const [key, from, to] of labels) {
    if (rawDesc[key] === from) rawDesc[key] = to;
  }
  if (mode !== 'champions_sp') return;
  for (const key of ['attackEVs', 'defenseEVs', 'HPEVs']) {
    if (rawDesc[key]) rawDesc[key] = rawDesc[key].replace(/^\d+/, (ev) => String(evToSp(Number(ev))));
  }
}

function handle(input) {
  checkKeys('input', input, ['mode', 'attacker', 'defender', 'move', 'field']);
  const mode = oneOf('mode', input.mode, ['champions_sp', 'gen9_ev']);
  const rules = rulesFor(mode);
  const assumptions = [];
  const attacker = buildPokemon(rules, 'attacker', input.attacker, assumptions);
  const defender = buildPokemon(rules, 'defender', input.defender, assumptions);
  if (mode === 'champions_sp' && (attacker.teraType || defender.teraType)) {
    assumptions.push('Terastallization is hypothetical: Champions battles are Mega-only as of Regulation M-D');
  }
  const battle = buildField(Object.assign({ trickRoomWraps: mode !== 'champions_sp' }, FIELD_RULES), input.field);
  // Special Order raises SpA one stage on entry. Applied for the caller, exactly
  // like the engine's own Intrepid Sword / Dauntless Shield / Download handling.
  for (const [where, pokemon, other] of [['attacker', attacker, defender], ['defender', defender, attacker]]) {
    if (pokemon.ability === 'Special Order' && !isSuppressed(pokemon, other, battle.field)) {
      pokemon.boosts.spa = Math.min(6, pokemon.boosts.spa + 1);
      assumptions.push(where + ': Special Order +1 SpA applied on top of the given boosts');
    }
  }
  const moveUser = withEffectiveAbility(attacker, defender, battle.field);
  const parsedMove = parseMove(mode, input.move, moveUser, battle.field.gameType, assumptions);
  const move = buildMove(gens, moveUser, parsedMove.data, parsedMove.options);
  const { engine, labels, verify } = mode === 'champions_sp'
    ? adaptChampionsAbilities(attacker, defender, parsedMove, move, battle)
    : { engine: {}, labels: [], verify: undefined };
  const result = runCalculation({
    gens,
    attacker,
    defender,
    move,
    battle,
    assumptions,
    engine,
    verify,
    gendersGiven: input.attacker.gender !== undefined && input.defender.gender !== undefined,
    relabel: (rawDesc) => relabel(mode, labels, rawDesc),
  });
  return Object.assign({ ruleset: mode, gen: 9 }, result);
}

globalThis.DualDexCalc = { calculateDamage: jsonBoundary(handle) };
