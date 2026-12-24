// DualDex Gen 6-9 (3DS / Switch) calculator entrypoint.
//
// Bundled to app/src/main/assets/gen69_calc_bundle.js by `npm run build:gen69`;
// evaluated in its own QuickJS context.
//
// Request: { gen: 6 | 7 | 8 | 9, attacker, defender, move, field? }
//
// The damage formulas are @smogon/calc 0.11.0's (mechanics/gen56.js and
// gen789.js). This file makes the generation boundary fail closed: the library
// carries later gimmicks and forms in several generations' tables (Mega forms in
// Gen 8-9, Dynamax flags anywhere) and silently ignores or misapplies them.
//
//   Gen 6 XY / ORAS    Mega Evolution, Primal Reversion
//   Gen 7 SM / USUM    the above + Z-Moves (`move.useZ` with the right Z-Crystal)
//   Gen 8 SwSh         Dynamax / Gigantamax (`isDynamaxed`, `dynamaxLevel`)
//   Gen 9 SV           Terastallization (`teraType`)
//
// Brilliant Diamond / Shining Pearl use Gen 8 without Dynamax. Legends: Arceus
// has its own battle formula and is NOT modelled. Champions (including the
// newer Mega forms) is champions_entry.js.

import { Generations } from '@smogon/calc';
import {
  MOVE_KEYS, RUIN_FLAGS, buildField, buildMove, buildPokemon, checkKeys, fail, hasOwn, jsonBoundary, lookup, optionalBool, optionalInt,
  parseBoostedStat, parseEvIvSpread, parseMoveOptions, parseTera, runCalculation, withEffectiveAbility,
} from './modern-common.js';

const RULESETS = { 6: 'gen6_xy_oras', 7: 'gen7_sm_usum', 8: 'gen8_swsh_bdsp', 9: 'gen9_sv' };

const PRIMAL_WEATHERS = ['Harsh Sunshine', 'Heavy Rain', 'Strong Winds'];
const WEATHERS = {
  6: ['Sun', 'Rain', 'Sand', 'Hail'].concat(PRIMAL_WEATHERS),
  7: ['Sun', 'Rain', 'Sand', 'Hail'].concat(PRIMAL_WEATHERS),
  8: ['Sun', 'Rain', 'Sand', 'Hail'],
  9: ['Sun', 'Rain', 'Sand', 'Snow'],
};

// Forms that need no Mega Stone, or an orb instead.
const SPECIAL_FORMS = {
  'Groudon-Primal': ['Groudon', 'Red Orb'],
  'Kyogre-Primal': ['Kyogre', 'Blue Orb'],
  'Rayquaza-Mega': ['Rayquaza', null],
};

function megaResolver(gen, gens) {
  return (where, raw, species, item) => {
    if (gen > 7) fail(where + '.megaForm: Mega Evolution is not available in Gen ' + gen);
    const data = lookup(gens.species, where + '.megaForm', raw.megaForm);
    const form = data.name;
    const ability = data.abilities[0];
    if (hasOwn(SPECIAL_FORMS, form)) {
      const [base, orb] = SPECIAL_FORMS[form];
      if (species.name !== base) fail(where + '.megaForm ' + form + ' needs species ' + base + ', got ' + species.name);
      if (orb !== null && item !== undefined && item !== orb) fail(where + '.megaForm ' + form + ' needs ' + orb + ', got ' + item);
      return { name: form, item: orb === null ? item : orb, ability };
    }
    let stone;
    for (const candidate of gens.items) {
      if (candidate.megaStone && candidate.megaStone[species.name] === form) stone = candidate.name;
    }
    if (!stone) fail(where + '.megaForm ' + form + ' is not a Mega form of ' + species.name);
    if (item !== undefined && item !== stone) fail(where + '.megaForm ' + form + ' needs ' + stone + ', got ' + item);
    return { name: form, item: stone, ability };
  };
}

function rulesFor(gen, gens) {
  const extraKeys = ['level', 'evs', 'ivs'];
  if (gen === 8) extraKeys.push('isDynamaxed', 'dynamaxLevel');
  if (gen === 9) extraKeys.push('teraType', 'boostedStat', 'alliesFainted');
  return {
    gens,
    extraKeys,
    spread: parseEvIvSpread,
    mega: megaResolver(gen, gens),
    gimmicks: (where, raw, species, ability) => {
      if (gen === 9) {
        return {
          teraType: parseTera(gens, where, raw),
          boostedStat: parseBoostedStat(where, raw, ability),
          alliesFainted: optionalInt(where, raw, 'alliesFainted', 0, 5, 0),
        };
      }
      if (gen === 8) {
        const isDynamaxed = optionalBool(where, raw, 'isDynamaxed');
        if (raw.dynamaxLevel !== undefined && !isDynamaxed) fail(where + '.dynamaxLevel needs isDynamaxed');
        if (/-Gmax$/.test(species.name) && !isDynamaxed) fail(where + '.species ' + species.name + ' needs isDynamaxed');
        return { isDynamaxed, dynamaxLevel: optionalInt(where, raw, 'dynamaxLevel', 0, 10, 10) };
      }
      return {};
    },
  };
}

function fieldRules(gen) {
  return {
    gameType: 'Singles',
    trickRoomWraps: true,
    weathers: WEATHERS[gen],
    terrains: ['Electric', 'Grassy', 'Misty'].concat(gen >= 7 ? ['Psychic'] : []),
    fieldFlags: gen === 9 ? RUIN_FLAGS : [],
    sideFlags: [].concat(gen >= 7 ? ['isAuroraVeil', 'isBattery'] : [], gen >= 8 ? ['isPowerSpot', 'isSteelySpirit'] : []),
  };
}

const Z_CRYSTAL_TYPES = {
  'Normalium Z': 'Normal', 'Firium Z': 'Fire', 'Waterium Z': 'Water', 'Electrium Z': 'Electric', 'Grassium Z': 'Grass', 'Icium Z': 'Ice',
  'Fightinium Z': 'Fighting', 'Poisonium Z': 'Poison', 'Groundium Z': 'Ground', 'Flyinium Z': 'Flying', 'Psychium Z': 'Psychic',
  'Buginium Z': 'Bug', 'Rockium Z': 'Rock', 'Ghostium Z': 'Ghost', 'Dragonium Z': 'Dragon', 'Darkinium Z': 'Dark', 'Steelium Z': 'Steel',
  'Fairium Z': 'Fairy',
};
// crystal: [base move, species name prefix]
const SIGNATURE_Z = {
  'Aloraichium Z': ['Thunderbolt', 'Raichu-Alola'],
  'Decidium Z': ['Spirit Shackle', 'Decidueye'],
  'Incinium Z': ['Darkest Lariat', 'Incineroar'],
  'Kommonium Z': ['Clanging Scales', 'Kommo-o'],
  'Lunalium Z': ['Moongeist Beam', '(Lunala|Necrozma-Dawn-Wings)'],
  'Lycanium Z': ['Stone Edge', 'Lycanroc'],
  'Marshadium Z': ['Spectral Thief', 'Marshadow'],
  'Mewnium Z': ['Psychic', 'Mew$'],
  'Mimikium Z': ['Play Rough', 'Mimikyu'],
  'Pikanium Z': ['Volt Tackle', 'Pikachu'],
  'Pikashunium Z': ['Thunderbolt', 'Pikachu-'],
  'Primarium Z': ['Sparkling Aria', 'Primarina'],
  'Snorlium Z': ['Giga Impact', 'Snorlax'],
  'Solganium Z': ['Sunsteel Strike', '(Solgaleo|Necrozma-Dusk-Mane)'],
  'Tapunium Z': ["Nature's Madness", 'Tapu '],
  'Ultranecrozium Z': ['Photon Geyser', 'Necrozma-Ultra'],
};

function checkZMove(attacker, data) {
  const crystal = attacker.item;
  if (hasOwn(SIGNATURE_Z, crystal || '')) {
    const [move, species] = SIGNATURE_Z[crystal];
    if (data.name !== move || !new RegExp('^' + species).test(attacker.name)) fail('move.useZ: ' + crystal + ' does not power up ' + attacker.name + "'s " + data.name);
    return;
  }
  if (!hasOwn(Z_CRYSTAL_TYPES, crystal || '')) fail('move.useZ needs the attacker to hold a damaging Z-Crystal');
  // Hidden Power always becomes the Normal-type Breakneck Blitz.
  const type = /^Hidden Power/.test(data.name) ? 'Normal' : data.type;
  if (Z_CRYSTAL_TYPES[crystal] !== type) fail('move.useZ: ' + crystal + ' does not match the ' + type + '-type ' + data.name);
  if (!data.zMove || !data.zMove.basePower) fail('move.useZ: ' + data.name + ' has no damaging Z-Move');
}

function parseMove(gen, gens, raw, attacker, gameType, assumptions) {
  checkKeys('move', raw, MOVE_KEYS.concat(gen === 7 ? ['useZ'] : [], gen === 8 ? ['useMax'] : [], gen === 9 ? ['isStellarFirstUse'] : []));
  let data = lookup(gens.moves, 'move.name', raw.name);
  if (data.isZ || data.isMax) fail('move.name must be the base move, not ' + data.name);
  const useZ = gen === 7 && optionalBool('move', raw, 'useZ');
  if (useZ) checkZMove(attacker, data);
  // A Dynamaxed Pokemon can only use Max Moves, and nobody else can.
  const useMax = !!attacker.isDynamaxed;
  if (raw.useMax !== undefined && optionalBool('move', raw, 'useMax') !== useMax) fail('move.useMax must match attacker.isDynamaxed');
  const options = parseMoveOptions(raw, data, attacker, gameType, useZ || useMax, undefined, assumptions);
  options.useZ = useZ;
  options.useMax = useMax;
  // Status moves carry no category in the engine's tables, and it does not turn them into Max Guard.
  if (useMax && (data.category || 'Status') === 'Status') {
    assumptions.push('Dynamaxed: ' + data.name + ' becomes Max Guard');
    data = gens.moves.get('maxguard');
    delete options.overrides;
  }
  if (gen === 9) {
    options.isStellarFirstUse = optionalBool('move', raw, 'isStellarFirstUse');
    if (options.isStellarFirstUse && attacker.teraType !== 'Stellar') fail('move.isStellarFirstUse needs attacker.teraType Stellar');
  }
  return buildMove(gens, attacker, data, options);
}

function handle(input) {
  checkKeys('input', input, ['gen', 'attacker', 'defender', 'move', 'field']);
  if (!hasOwn(RULESETS, input.gen) || typeof input.gen !== 'number') fail('gen must be the integer 6, 7, 8 or 9, got ' + JSON.stringify(input.gen));
  const gen = input.gen;
  const gens = Generations.get(gen);
  const rules = rulesFor(gen, gens);
  const assumptions = [];
  const attacker = buildPokemon(rules, 'attacker', input.attacker, assumptions);
  const defender = buildPokemon(rules, 'defender', input.defender, assumptions);
  const battle = buildField(fieldRules(gen), input.field);
  const result = runCalculation({
    gens,
    attacker,
    defender,
    move: parseMove(gen, gens, input.move, withEffectiveAbility(attacker, defender, battle.field), battle.field.gameType, assumptions),
    battle,
    assumptions,
    gendersGiven: input.attacker.gender !== undefined && input.defender.gender !== undefined,
  });
  return Object.assign({ ruleset: RULESETS[gen], gen }, result);
}

globalThis.DualDexCalc = { calculateDamage: jsonBoundary(handle) };
