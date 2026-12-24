'use strict';

const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const { halfDown, halfUp, createHnsModifierAccumulator } = require('./hns-fixed-point');

const BUNDLE_PATH = path.resolve(__dirname, '../../app/src/main/assets/expansion_tierb_calc_bundle.js');
const bundleSource = fs.readFileSync(BUNDLE_PATH, 'utf8');

function loadBundle(baseCalc) {
  const sandbox = {
    globalThis: null,
  };
  sandbox.globalThis = sandbox;
  if (baseCalc !== undefined) {
    sandbox.DualDexCalc = { calculateDamage: baseCalc };
  }
  vm.runInNewContext(bundleSource, sandbox, { filename: 'expansion_tierb_calc_bundle.js' });
  return sandbox.DualDexCalc;
}

// 1. Fail-fast when DualDexCalc base bundle is missing, and clean delegation otherwise.
assert.throws(() => loadBundle(undefined), /DualDexCalc base bundle must be initialized/);

let delegatedPayload = null;
const calc = loadBundle((raw) => {
  delegatedPayload = raw;
  return JSON.stringify({ success: true, delegated: true });
});

const delegatedResp = JSON.parse(calc.calculateDamage(JSON.stringify({ gen: 3, typeSystem: 'hns_2_0_5' })));
assert.equal(delegatedResp.delegated, true);
assert.equal(delegatedPayload, JSON.stringify({ gen: 3, typeSystem: 'hns_2_0_5' }));

const malformedDelegated = JSON.parse(calc.calculateDamage('{bad-json'));
assert.equal(malformedDelegated.delegated, true);

function runReq(expansionOverrides = {}, displayOverrides = {}, fieldOverrides = {}) {
  const req = {
    typeSystem: 'expansion_tierb',
    field: { gameType: 'Singles', ...fieldOverrides },
    display: {
      attackerName: 'Machamp',
      defenderName: 'Blastoise',
      moveName: 'Strength',
      defenderMaxHP: 160,
      ...displayOverrides,
    },
    expansion: {
      level: 50,
      power: 80,
      category: 'Physical',
      moveType: 'Normal',
      attack: 120,
      spAttack: 120,
      defense: 100,
      spDefense: 100,
      attackStage: 0,
      spAttackStage: 0,
      defenseStage: 0,
      spDefenseStage: 0,
      attackerTypes: ['Normal'],
      defenderTypes: ['Water'],
      attackerBurned: false,
      weather: 'None',
      isReflect: false,
      isLightScreen: false,
      isCrit: false,
      ...expansionOverrides,
    },
  };
  return JSON.parse(calc.calculateDamage(JSON.stringify(req)));
}

function expectSuccess(resp, label) {
  assert.equal(resp.success, true, `${label}: expected success, got ${JSON.stringify(resp)}`);
  assert.equal(resp.typeSystem, 'expansion_tierb', label);
  assert.equal(resp.damage.length, 16, label);
  assert.deepEqual(resp.range, [resp.minDamage, resp.maxDamage], label);
  assert.equal(resp.minDamage, resp.damage[0], label);
  assert.equal(resp.maxDamage, resp.damage[15], label);
  for (let i = 1; i < 16; i++) {
    assert.ok(resp.damage[i] >= resp.damage[i - 1], `${label}: rolls must be monotonic`);
  }
  return resp;
}

function expectFailure(resp, pattern, label) {
  assert.equal(resp.success, false, `${label}: expected failure, got ${JSON.stringify(resp)}`);
  assert.match(resp.error, pattern, label);
}

// Independent reference helper for asserting exact UQ4.12 rolls
function refRolls(baseDmg, postStages) {
  const out = [];
  for (let r = 85; r <= 100; r++) {
    let x = Math.floor((baseDmg * r) / 100);
    for (const m of postStages) x = halfDown(m, x);
    if (x < 1) x = 1;
    out.push(x);
  }
  return out;
}

function baseFormula(level, power, offense, defense) {
  return Math.floor(Math.floor((Math.floor((2 * level) / 5) + 2) * power * offense / defense) / 50) + 2;
}

let passed = 0;
function test(name, fn) {
  fn();
  passed++;
}

// 2. Backwards compatibility with legacy 19-field fixtures (matching native/tests/test_js_calc.c)
test('legacy 19-field neutral hit matches test_js_calc.c', () => {
  const resp = expectSuccess(runReq({
    attack: 123, spAttack: 85, defense: 101, spDefense: 110,
    attackerTypes: ['Fighting'], defenderTypes: ['Water'],
  }, { defenderMaxHP: 154 }), 'legacy neutral');
  assert.deepEqual(resp.damage, [37, 37, 38, 38, 39, 39, 40, 40, 40, 41, 41, 42, 42, 43, 43, 44]);
  assert.equal(resp.effectiveness, 1);
});

test('legacy 19-field Fairy STAB 2x matches test_js_calc.c', () => {
  const resp = expectSuccess(runReq({
    power: 95, category: 'Special', moveType: 'Fairy',
    attack: 85, spAttack: 162, defense: 115, spDefense: 120,
    attackerTypes: ['Fairy'], defenderTypes: ['Dragon', 'Flying'],
  }, { attackerName: 'Sylveon', defenderName: 'Dragonite', moveName: 'Moonblast', defenderMaxHP: 166 }), 'legacy fairy');
  assert.deepEqual(resp.damage, [146, 146, 150, 152, 152, 156, 156, 158, 158, 162, 164, 164, 168, 168, 170, 174]);
  assert.equal(resp.effectiveness, 2);
});

test('legacy 19-field Sun + Burn + Reflect + Crit matches test_js_calc.c', () => {
  const nonCrit = expectSuccess(runReq({
    power: 75, category: 'Physical', moveType: 'Fire',
    attack: 140, spAttack: 120, defense: 100, spDefense: 130,
    attackerTypes: ['Fire'], defenderTypes: ['Normal'],
    attackerBurned: true, weather: 'Sun', isReflect: true, isCrit: false,
  }, { attackerName: 'Arcanine', defenderName: 'Snorlax', moveName: 'Fire Punch', defenderMaxHP: 235 }), 'sun burn reflect');
  assert.deepEqual(nonCrit.damage, [22, 22, 23, 23, 24, 24, 24, 24, 24, 25, 25, 25, 25, 26, 26, 27]);

  const crit = expectSuccess(runReq({
    power: 75, category: 'Physical', moveType: 'Fire',
    attack: 140, spAttack: 120, defense: 100, spDefense: 130,
    attackStage: -2, defenseStage: 2,
    attackerTypes: ['Fire'], defenderTypes: ['Normal'],
    attackerBurned: true, weather: 'Sun', isReflect: true, isCrit: true,
  }, { attackerName: 'Arcanine', defenderName: 'Snorlax', moveName: 'Fire Punch', defenderMaxHP: 235 }), 'sun burn crit');
  assert.deepEqual(crit.damage, [68, 69, 69, 71, 72, 72, 73, 74, 75, 75, 76, 77, 78, 78, 79, 81]);
});

// 3. Attack stat abilities
test('Huge Power and Pure Power double Physical Attack only', () => {
  for (const ab of ['Huge Power', 'Pure Power']) {
    const phys = expectSuccess(runReq({ attackerAbility: ab, attackerTypes: ['Fighting'] }), ab + ' phys');
    const expBase = baseFormula(50, 80, halfDown(8192, 120), 100);
    assert.deepEqual(phys.damage, refRolls(expBase, []));

    const spec = expectSuccess(runReq({
      category: 'Special', attackerAbility: ab, attackerTypes: ['Fighting'],
    }), ab + ' spec');
    assert.deepEqual(spec.damage, refRolls(baseFormula(50, 80, 120, 100), []));
  }
});

test('Hustle boosts Physical Attack by 1.5x (6144) only', () => {
  const phys = expectSuccess(runReq({ attack: 121, attackerAbility: 'Hustle', attackerTypes: ['Fighting'] }), 'hustle phys');
  assert.deepEqual(phys.damage, refRolls(baseFormula(50, 80, halfDown(6144, 121), 100), []));
  const spec = expectSuccess(runReq({ category: 'Special', spAttack: 121, attackerAbility: 'Hustle', attackerTypes: ['Fighting'] }), 'hustle spec');
  assert.deepEqual(spec.damage, refRolls(baseFormula(50, 80, 121, 100), []));
});

test('Guts boosts Physical Attack 1.5x when burned and bypasses burn halving', () => {
  const burnedGuts = expectSuccess(runReq({
    attack: 121, attackerBurned: true, attackerAbility: 'Guts', attackerTypes: ['Fighting'],
  }), 'guts burned');
  // 121 * 1.5 halfDown = 181; burn 0.5x is bypassed
  assert.deepEqual(burnedGuts.damage, refRolls(baseFormula(50, 80, 181, 100), []));

  const healthyGuts = expectSuccess(runReq({
    attack: 121, attackerBurned: false, attackerStatus: 'None', attackerAbility: 'Guts', attackerTypes: ['Fighting'],
  }), 'guts healthy');
  assert.deepEqual(healthyGuts.damage, refRolls(baseFormula(50, 80, 121, 100), []));

  const specGuts = expectSuccess(runReq({
    category: 'Special', spAttack: 121, attackerBurned: true, attackerAbility: 'Guts', attackerTypes: ['Fighting'],
  }), 'guts special');
  assert.deepEqual(specGuts.damage, refRolls(baseFormula(50, 80, 121, 100), []));
});

test('Blaze, Torrent, Overgrow, and Swarm trigger at <= floor(maxHP / 3)', () => {
  const cases = [
    ['Blaze', 'Fire'],
    ['Torrent', 'Water'],
    ['Overgrow', 'Grass'],
    ['Swarm', 'Bug'],
  ];
  for (const [ability, moveType] of cases) {
    // maxHp = 100 -> floor(100/3) = 33
    const active = expectSuccess(runReq({
      moveType, attackerTypes: ['Normal'], defenderTypes: ['Normal'],
      attackerAbility: ability, attackerHp: 33, attackerMaxHp: 100,
    }), ability + ' active at 33/100');
    assert.deepEqual(active.damage, refRolls(baseFormula(50, 80, halfDown(6144, 120), 100), []));

    const inactive = expectSuccess(runReq({
      moveType, attackerTypes: ['Normal'], defenderTypes: ['Normal'],
      attackerAbility: ability, attackerHp: 34, attackerMaxHp: 100,
    }), ability + ' inactive at 34/100');
    assert.deepEqual(inactive.damage, refRolls(baseFormula(50, 80, 120, 100), []));

    // Wrong move type does not require attackerHp and does not boost
    const wrongType = expectSuccess(runReq({
      moveType: 'Normal', attackerTypes: ['Fighting'], defenderTypes: ['Normal'],
      attackerAbility: ability,
    }), ability + ' wrong type');
    assert.deepEqual(wrongType.damage, refRolls(baseFormula(50, 80, 120, 100), []));
  }
});

test('Solar Power boosts Special Attack 1.5x in Sun only', () => {
  const active = expectSuccess(runReq({
    category: 'Special', moveType: 'Normal', weather: 'Sun',
    attackerTypes: ['Fire'], defenderTypes: ['Normal'],
    attackerAbility: 'Solar Power', spAttack: 131,
  }), 'solar power sun');
  assert.deepEqual(active.damage, refRolls(baseFormula(50, 80, halfDown(6144, 131), 100), []));

  const noSun = expectSuccess(runReq({
    category: 'Special', moveType: 'Normal', weather: 'None',
    attackerTypes: ['Fire'], defenderTypes: ['Normal'],
    attackerAbility: 'Solar Power', spAttack: 131,
  }), 'solar power none');
  assert.deepEqual(noSun.damage, refRolls(baseFormula(50, 80, 131, 100), []));
});

test('Thick Fat halves offensive stat against Fire and Ice only', () => {
  for (const moveType of ['Fire', 'Ice']) {
    const resp = expectSuccess(runReq({
      category: 'Special', moveType, attackerTypes: ['Normal'], defenderTypes: ['Normal'],
      spAttack: 131, defenderAbility: 'Thick Fat',
    }), 'thick fat ' + moveType);
    // halfDown(2048, 131) = 65
    assert.deepEqual(resp.damage, refRolls(baseFormula(50, 80, 65, 100), []));
  }
  const water = expectSuccess(runReq({
    category: 'Special', moveType: 'Water', attackerTypes: ['Normal'], defenderTypes: ['Normal'],
    spAttack: 131, defenderAbility: 'Thick Fat',
  }), 'thick fat water');
  assert.deepEqual(water.damage, refRolls(baseFormula(50, 80, 131, 100), []));
});

// 4. Defense stat abilities & Sandstorm Rock Sp.Def
test('Fur Coat doubles Physical Defense only', () => {
  const phys = expectSuccess(runReq({
    attackerTypes: ['Fighting'], defenderTypes: ['Normal'], defenderAbility: 'Fur Coat',
  }), 'fur coat phys');
  assert.deepEqual(phys.damage, refRolls(baseFormula(50, 80, 120, 200), []));

  const spec = expectSuccess(runReq({
    category: 'Special', attackerTypes: ['Fighting'], defenderTypes: ['Normal'], defenderAbility: 'Fur Coat',
  }), 'fur coat spec');
  assert.deepEqual(spec.damage, refRolls(baseFormula(50, 80, 120, 100), []));
});

test('Sandstorm composes Rock defender SpDef 1.5x inside defenseModifier with Assault Vest / Eviolite', () => {
  const sandRockAv = expectSuccess(runReq({
    category: 'Special', moveType: 'Electric', weather: 'Sand',
    attackerTypes: ['Normal'], defenderTypes: ['Rock'],
    spAttack: 150, spDefense: 101, defenderItem: 'Assault Vest',
  }), 'sand rock AV 101');
  // UQ4.12 accumulator: 1.5 * 1.5 = 2.25 (9216); halfDown(9216, 101) = 227 (not sequential 226)
  assert.deepEqual(sandRockAv.damage, refRolls(baseFormula(50, 80, 150, 227), []));

  // Regression: Sandstorm + Rock + Assault Vest at Sp.Def 51 (halfDown(9216, 51) = 115, not sequential 114).
  // Lv50, 90 BP, 150 SpA, 2x SE: base(115) = floor(22*90*150/115/50)+2 = 53 -> 2x = 106 (vs 54 -> 108 at Def 114).
  const sandRockAv51 = expectSuccess(runReq({
    category: 'Special', moveType: 'Water', power: 90, weather: 'Sand',
    attackerTypes: ['Normal'], defenderTypes: ['Rock'],
    spAttack: 150, spDefense: 51, defenderItem: 'Assault Vest',
  }), 'sand rock AV 51 regression');
  assert.deepEqual(sandRockAv51.damage, refRolls(baseFormula(50, 90, 150, 115), [8192]));
  assert.equal(sandRockAv51.maxDamage, 106);

  const sandRockPhys = expectSuccess(runReq({
    category: 'Physical', moveType: 'Electric', weather: 'Sand',
    attackerTypes: ['Normal'], defenderTypes: ['Rock'],
    attack: 150, defense: 101,
  }), 'sand rock phys unaffected');
  assert.deepEqual(sandRockPhys.damage, refRolls(baseFormula(50, 80, 150, 101), []));
});

// 5. Base power abilities
test('Technician boosts power <= 60 by 1.5x and leaves 61 untouched', () => {
  const bp60 = expectSuccess(runReq({
    power: 60, attackerTypes: ['Fighting'], defenderTypes: ['Normal'], attackerAbility: 'Technician',
  }), 'technician 60');
  assert.deepEqual(bp60.damage, refRolls(baseFormula(50, 90, 120, 100), []));
  assert.equal(bp60.movePower, 60); // echoes base move power

  const bp61 = expectSuccess(runReq({
    power: 61, attackerTypes: ['Fighting'], defenderTypes: ['Normal'], attackerAbility: 'Technician',
  }), 'technician 61');
  assert.deepEqual(bp61.damage, refRolls(baseFormula(50, 61, 120, 100), []));
});

test('Tough Claws, Iron Fist, Strong Jaw, Sheer Force, Reckless, Sand Force, Dry Skin Fire BP modifiers', () => {
  // Tough Claws: 5325 on contact
  const tc = expectSuccess(runReq({
    power: 80, isContact: true, attackerTypes: ['Fighting'], defenderTypes: ['Normal'], attackerAbility: 'Tough Claws',
  }), 'tough claws');
  assert.deepEqual(tc.damage, refRolls(baseFormula(50, halfDown(5325, 80), 120, 100), []));

  // Iron Fist: 4915 on punch
  const ifist = expectSuccess(runReq({
    power: 75, isPunch: true, attackerTypes: ['Fighting'], defenderTypes: ['Normal'], attackerAbility: 'Iron Fist',
  }), 'iron fist');
  assert.deepEqual(ifist.damage, refRolls(baseFormula(50, halfDown(4915, 75), 120, 100), []));

  // Strong Jaw: 6144 on bite
  const sj = expectSuccess(runReq({
    power: 80, isBite: true, attackerTypes: ['Fighting'], defenderTypes: ['Normal'], attackerAbility: 'Strong Jaw',
  }), 'strong jaw');
  assert.deepEqual(sj.damage, refRolls(baseFormula(50, halfDown(6144, 80), 120, 100), []));

  // Sheer Force: 5325 on secondary
  const sf = expectSuccess(runReq({
    power: 90, isSheerForce: true, attackerTypes: ['Fighting'], defenderTypes: ['Normal'], attackerAbility: 'Sheer Force',
  }), 'sheer force');
  assert.deepEqual(sf.damage, refRolls(baseFormula(50, halfDown(5325, 90), 120, 100), []));

  // Reckless: 4915 on recoil
  const reck = expectSuccess(runReq({
    power: 120, isRecoil: true, attackerTypes: ['Fighting'], defenderTypes: ['Normal'], attackerAbility: 'Reckless',
  }), 'reckless');
  assert.deepEqual(reck.damage, refRolls(baseFormula(50, halfDown(4915, 120), 120, 100), []));

  // Sand Force: 5325 on Ground/Rock/Steel in Sand only
  for (const t of ['Ground', 'Rock', 'Steel']) {
    const sfSand = expectSuccess(runReq({
      power: 80, moveType: t, weather: 'Sand',
      attackerTypes: ['Normal'], defenderTypes: ['Normal'], attackerAbility: 'Sand Force',
    }), 'sand force ' + t);
    assert.deepEqual(sfSand.damage, refRolls(baseFormula(50, halfDown(5325, 80), 120, 100), []));
  }
  const sfNoSand = expectSuccess(runReq({
    power: 80, moveType: 'Ground', weather: 'None',
    attackerTypes: ['Normal'], defenderTypes: ['Normal'], attackerAbility: 'Sand Force',
  }), 'sand force no sand');
  assert.deepEqual(sfNoSand.damage, refRolls(baseFormula(50, 80, 120, 100), []));

  // Dry Skin vs Fire: 5120 BP modifier, composed half-up with Wise Glasses 4505!
  const drySkinWise = expectSuccess(runReq({
    power: 90, category: 'Special', moveType: 'Fire',
    attackerTypes: ['Normal'], defenderTypes: ['Normal'],
    defenderAbility: 'Dry Skin', attackerItem: 'Wise Glasses',
  }), 'dry skin + wise glasses');
  const bpAcc = createHnsModifierAccumulator(halfUp);
  bpAcc.addHalfUp(5120);
  bpAcc.addHalfUp(4505);
  assert.equal(bpAcc.value(), 5631);
  assert.deepEqual(drySkinWise.damage, refRolls(baseFormula(50, bpAcc.apply(90), 120, 100), []));
});

// 6. STAB & Post-roll abilities
test('Adaptability boosts STAB to 2.0x (8192) and leaves non-STAB at 1.0x', () => {
  const stab = expectSuccess(runReq({
    moveType: 'Normal', attackerTypes: ['Normal'], defenderTypes: ['Normal'], attackerAbility: 'Adaptability',
  }), 'adaptability stab');
  assert.deepEqual(stab.damage, refRolls(baseFormula(50, 80, 120, 100), [8192]));

  const nonStab = expectSuccess(runReq({
    moveType: 'Normal', attackerTypes: ['Fighting'], defenderTypes: ['Normal'], attackerAbility: 'Adaptability',
  }), 'adaptability non-stab');
  assert.deepEqual(nonStab.damage, refRolls(baseFormula(50, 80, 120, 100), []));
});

test('Sniper, Tinted Lens, Filter, Solid Rock, and Multiscale post-roll modifiers', () => {
  // Sniper on crit: 1.5x crit pre-roll + 1.5x (6144) in otherFinalModifier
  const sniperCrit = expectSuccess(runReq({
    attackerTypes: ['Fighting'], defenderTypes: ['Normal'],
    attackerAbility: 'Sniper', isCrit: true,
  }), 'sniper crit');
  const critBase = halfDown(6144, baseFormula(50, 80, 120, 100));
  assert.deepEqual(sniperCrit.damage, refRolls(critBase, [6144]));

  // Tinted Lens on resisted hit (Normal vs Rock = 0.5x): eff 2048 then otherMod 8192
  const tinted = expectSuccess(runReq({
    moveType: 'Normal', attackerTypes: ['Fighting'], defenderTypes: ['Rock'],
    attackerAbility: 'Tinted Lens',
  }), 'tinted lens');
  assert.equal(tinted.effectiveness, 0.5);
  assert.deepEqual(tinted.damage, refRolls(baseFormula(50, 80, 120, 100), [2048, 8192]));

  // Filter & Solid Rock on 2x SE hit: eff 8192 then otherMod 3072
  for (const ab of ['Filter', 'Solid Rock']) {
    const se = expectSuccess(runReq({
      moveType: 'Fighting', attackerTypes: ['Normal'], defenderTypes: ['Normal'],
      defenderAbility: ab,
    }), ab + ' SE');
    assert.equal(se.effectiveness, 2);
    assert.deepEqual(se.damage, refRolls(baseFormula(50, 80, 120, 100), [8192, 3072]));

    // Neutral hit is unaffected
    const neutral = expectSuccess(runReq({
      moveType: 'Normal', attackerTypes: ['Fighting'], defenderTypes: ['Normal'],
      defenderAbility: ab,
    }), ab + ' neutral');
    assert.deepEqual(neutral.damage, refRolls(baseFormula(50, 80, 120, 100), []));
  }

  // Multiscale at full HP vs chipped HP
  const fullHp = expectSuccess(runReq({
    attackerTypes: ['Fighting'], defenderTypes: ['Normal'],
    defenderAbility: 'Multiscale', defenderHp: 160,
  }, { defenderMaxHP: 160 }), 'multiscale full HP');
  assert.deepEqual(fullHp.damage, refRolls(baseFormula(50, 80, 120, 100), [2048]));

  const chipped = expectSuccess(runReq({
    attackerTypes: ['Fighting'], defenderTypes: ['Normal'],
    defenderAbility: 'Multiscale', defenderHp: 159,
  }, { defenderMaxHP: 160 }), 'multiscale chipped');
  assert.deepEqual(chipped.damage, refRolls(baseFormula(50, 80, 120, 100), []));
});

// 7. All 8 immunity abilities
test('All defender immunity abilities return effectiveness 0 and 16 zero rolls', () => {
  const immunities = [
    ['Levitate', 'Ground', 'Rock'],
    ['Flash Fire', 'Fire', 'Water'],
    ['Water Absorb', 'Water', 'Fire'],
    ['Storm Drain', 'Water', 'Fire'],
    ['Dry Skin', 'Water', 'Electric'],
    ['Volt Absorb', 'Electric', 'Water'],
    ['Lightning Rod', 'Electric', 'Water'],
    ['Sap Sipper', 'Grass', 'Fire'],
  ];
  for (const [ability, blockedType, allowedType] of immunities) {
    const blocked = expectSuccess(runReq({
      moveType: blockedType, attackerTypes: ['Normal'], defenderTypes: ['Normal'],
      defenderAbility: ability,
    }), `${ability} blocks ${blockedType}`);
    assert.equal(blocked.effectiveness, 0);
    assert.deepEqual(blocked.damage, Array(16).fill(0));

    const allowed = expectSuccess(runReq({
      moveType: allowedType, attackerTypes: ['Normal'], defenderTypes: ['Normal'],
      defenderAbility: ability,
    }), `${ability} allows ${allowedType}`);
    assert.equal(allowed.effectiveness, 1);
    assert.ok(allowed.minDamage >= 1);
  }
});

// 8. All held items (Choice Band/Specs, Life Orb, Muscle Band, Wise Glasses, Expert Belt, 18 type items + Pixie Plate, Eviolite, Assault Vest)
test('Choice Band, Choice Specs, Life Orb, Muscle Band, Wise Glasses, Expert Belt, Eviolite, Assault Vest', () => {
  const cb = expectSuccess(runReq({
    attack: 121, attackerTypes: ['Fighting'], defenderTypes: ['Normal'], attackerItem: 'Choice Band',
  }), 'Choice Band');
  assert.deepEqual(cb.damage, refRolls(baseFormula(50, 80, halfDown(6144, 121), 100), []));

  const cs = expectSuccess(runReq({
    category: 'Special', spAttack: 121, attackerTypes: ['Fighting'], defenderTypes: ['Normal'], attackerItem: 'Choice Specs',
  }), 'Choice Specs');
  assert.deepEqual(cs.damage, refRolls(baseFormula(50, 80, halfDown(6144, 121), 100), []));

  const lo = expectSuccess(runReq({
    attackerTypes: ['Fighting'], defenderTypes: ['Normal'], attackerItem: 'Life Orb',
  }), 'Life Orb');
  assert.deepEqual(lo.damage, refRolls(baseFormula(50, 80, 120, 100), [5324]));

  const mb = expectSuccess(runReq({
    power: 75, attackerTypes: ['Fighting'], defenderTypes: ['Normal'], attackerItem: 'Muscle Band',
  }), 'Muscle Band');
  assert.deepEqual(mb.damage, refRolls(baseFormula(50, halfDown(4505, 75), 120, 100), []));

  const wg = expectSuccess(runReq({
    power: 75, category: 'Special', attackerTypes: ['Fighting'], defenderTypes: ['Normal'], attackerItem: 'Wise Glasses',
  }), 'Wise Glasses');
  assert.deepEqual(wg.damage, refRolls(baseFormula(50, halfDown(4505, 75), 120, 100), []));

  const ebSe = expectSuccess(runReq({
    moveType: 'Fighting', attackerTypes: ['Normal'], defenderTypes: ['Normal'], attackerItem: 'Expert Belt',
  }), 'Expert Belt SE');
  assert.deepEqual(ebSe.damage, refRolls(baseFormula(50, 80, 120, 100), [8192, 4915]));

  const ebNeutral = expectSuccess(runReq({
    moveType: 'Normal', attackerTypes: ['Fighting'], defenderTypes: ['Normal'], attackerItem: 'Expert Belt',
  }), 'Expert Belt neutral');
  assert.deepEqual(ebNeutral.damage, refRolls(baseFormula(50, 80, 120, 100), []));

  // Eviolite: boosts both Physical & Special iff defenderCanEvolve === true
  for (const category of ['Physical', 'Special']) {
    const evioActive = expectSuccess(runReq({
      category, defense: 101, spDefense: 101,
      attackerTypes: ['Fighting'], defenderTypes: ['Normal'],
      defenderItem: 'Eviolite', defenderCanEvolve: true,
    }), 'Eviolite active ' + category);
    assert.deepEqual(evioActive.damage, refRolls(baseFormula(50, 80, 120, halfDown(6144, 101)), []));

    const evioInactive = expectSuccess(runReq({
      category, defense: 101, spDefense: 101,
      attackerTypes: ['Fighting'], defenderTypes: ['Normal'],
      defenderItem: 'Eviolite', defenderCanEvolve: false,
    }), 'Eviolite inactive ' + category);
    assert.deepEqual(evioInactive.damage, refRolls(baseFormula(50, 80, 120, 101), []));
  }

  // Assault Vest: Special only
  const avSpec = expectSuccess(runReq({
    category: 'Special', spDefense: 101, attackerTypes: ['Fighting'], defenderTypes: ['Normal'],
    defenderItem: 'Assault Vest',
  }), 'Assault Vest Special');
  assert.deepEqual(avSpec.damage, refRolls(baseFormula(50, 80, 120, halfDown(6144, 101)), []));

  const avPhys = expectSuccess(runReq({
    category: 'Physical', defense: 101, attackerTypes: ['Fighting'], defenderTypes: ['Normal'],
    defenderItem: 'Assault Vest',
  }), 'Assault Vest Physical');
  assert.deepEqual(avPhys.damage, refRolls(baseFormula(50, 80, 120, 101), []));
});

test('All 18 type-boosting items + Pixie Plate boost matching type by 4915 and ignore mismatched types', () => {
  const items = [
    ['Silk Scarf', 'Normal', 'Psychic'],
    ['Black Belt', 'Fighting', 'Normal'],
    ['Sharp Beak', 'Flying', 'Normal'],
    ['Poison Barb', 'Poison', 'Normal'],
    ['Soft Sand', 'Ground', 'Normal'],
    ['Hard Stone', 'Rock', 'Normal'],
    ['Silver Powder', 'Bug', 'Normal'],
    ['Spell Tag', 'Ghost', 'Psychic'],
    ['Metal Coat', 'Steel', 'Normal'],
    ['Charcoal', 'Fire', 'Normal'],
    ['Mystic Water', 'Water', 'Normal'],
    ['Miracle Seed', 'Grass', 'Normal'],
    ['Magnet', 'Electric', 'Normal'],
    ['Twisted Spoon', 'Psychic', 'Normal'],
    ['Never-Melt Ice', 'Ice', 'Normal'],
    ['Dragon Fang', 'Dragon', 'Normal'],
    ['Black Glasses', 'Dark', 'Normal'],
    ['Fairy Feather', 'Fairy', 'Normal'],
    ['Pixie Plate', 'Fairy', 'Normal'],
  ];
  for (const [item, matchType, otherType] of items) {
    // Use Neutral defender type for each moveType (Normal is immune to Ghost, Fighting is 2x vs Normal -> pick Water/Fire/Electric neutral defender)
    const defType = matchType === 'Water' || matchType === 'Fire' || matchType === 'Ground' || matchType === 'Rock' || matchType === 'Electric' || matchType === 'Grass' || matchType === 'Ice' || matchType === 'Steel'
      ? 'Psychic' : 'Water';
    const atkType = matchType === 'Fairy' ? 'Poison' : 'Fairy';
    const boosted = expectSuccess(runReq({
      power: 80, moveType: matchType, attackerTypes: [atkType], defenderTypes: [defType], attackerItem: item,
    }), item + ' match');
    assert.equal(boosted.effectiveness, 1, item + ' match effectiveness');
    assert.deepEqual(boosted.damage, refRolls(baseFormula(50, halfDown(4915, 80), 120, 100), []));

    const unboosted = expectSuccess(runReq({
      power: 80, moveType: otherType, attackerTypes: [atkType], defenderTypes: [defType], attackerItem: item,
    }), item + ' mismatch');
    assert.equal(unboosted.effectiveness, 1, item + ' mismatch effectiveness');
    assert.deepEqual(unboosted.damage, refRolls(baseFormula(50, 80, 120, 100), []));
  }
});

// 9. Multi-modifier UQ4.12 composition & clamping edge cases
test('Sheer Force + Life Orb + STAB + Reflect + Filter compose in exact UQ4.12 stages', () => {
  const resp = expectSuccess(runReq({
    power: 90, category: 'Physical', moveType: 'Ground',
    attack: 145, defense: 110,
    attackerTypes: ['Ground'], defenderTypes: ['Steel'],
    attackerAbility: 'Sheer Force', attackerItem: 'Life Orb',
    defenderAbility: 'Filter', isReflect: true, isSheerForce: true,
  }), 'sheer force + life orb + reflect + filter');
  const effBp = halfDown(5325, 90);
  const base = baseFormula(50, effBp, 145, 110);
  const otherAcc = createHnsModifierAccumulator(halfDown);
  otherAcc.addHalfDown(2048); // Reflect
  otherAcc.addHalfDown(3072); // Filter
  otherAcc.addHalfDown(5324); // Life Orb
  assert.deepEqual(resp.damage, refRolls(base, [6144, 8192, otherAcc.value()]));
});

test('Huge Power + Choice Band + Thick Fat compose in attackModifier accumulator', () => {
  const resp = expectSuccess(runReq({
    power: 75, category: 'Physical', moveType: 'Ice',
    attack: 97, defense: 100,
    attackerTypes: ['Water'], defenderTypes: ['Normal'],
    attackerAbility: 'Huge Power', attackerItem: 'Choice Band',
    defenderAbility: 'Thick Fat',
  }), 'huge power + choice band + thick fat');
  const atkAcc = createHnsModifierAccumulator(halfDown);
  atkAcc.addHalfDown(8192);
  atkAcc.addHalfDown(2048);
  atkAcc.addHalfDown(6144);
  assert.deepEqual(resp.damage, refRolls(baseFormula(50, 75, atkAcc.apply(97), 100), []));
});

test('Minimum damage clamp produces 1 on non-immune tiny hits', () => {
  const resp = expectSuccess(runReq({
    level: 1, power: 20, category: 'Physical', moveType: 'Grass',
    attack: 5, defense: 500,
    attackerTypes: ['Normal'], defenderTypes: ['Fire', 'Steel'],
    attackerBurned: true, isReflect: true,
    defenderAbility: 'Multiscale', defenderHp: 160,
  }, { defenderMaxHP: 160 }), 'min damage clamp');
  assert.equal(resp.effectiveness, 0.25);
  assert.deepEqual(resp.damage, Array(16).fill(1));
});

// 10. Strict fail-closed rejection tests
test('Rejects unknown keys, unmodelled abilities/items, missing conditional operands, and invalid fields', () => {
  expectFailure(runReq({ bogusField: true }), /valid Expansion Tier-B operand fields/, 'unknown key');
  expectFailure(runReq({ attackerAbility: 'Wonder Guard' }), /attackerAbility/, 'unmodelled attacker ability');
  expectFailure(runReq({ defenderAbility: 'Protean' }), /defenderAbility/, 'unmodelled defender ability');
  expectFailure(runReq({ attackerAbility: 'huge power' }), /attackerAbility/, 'wrong case ability');
  expectFailure(runReq({ attackerAbility: 'Flash Fire', moveType: 'Fire' }), /attackerAbility/, 'attacker Flash Fire on Fire');
  // Attacker Flash Fire on non-Fire move is safe (neutral)
  expectSuccess(runReq({ attackerAbility: 'Flash Fire', moveType: 'Normal' }), 'attacker Flash Fire on Normal');

  expectFailure(runReq({ attackerItem: 'Focus Sash' }), /attackerItem/, 'unmodelled attacker item');
  expectFailure(runReq({ defenderItem: 'Leftovers' }), /defenderItem/, 'unmodelled defender item');
  expectFailure(runReq({ attackerItem: 'life orb' }), /attackerItem/, 'wrong case item');

  expectFailure(runReq({ attackerAbility: 'Blaze', moveType: 'Fire' }), /attackerHp/, 'Blaze missing attackerHp');
  expectFailure(runReq({ attackerHp: 120, attackerMaxHp: 100 }), /attackerHp/, 'attackerHp > attackerMaxHp');
  expectFailure(runReq({ attackerHp: 50 }), /attackerHp/, 'attackerHp without attackerMaxHp');
  expectFailure(runReq({ defenderAbility: 'Multiscale' }), /defenderHp/, 'Multiscale missing defenderHp');
  expectFailure(runReq({ defenderAbility: 'Multiscale', defenderHp: 161 }, { defenderMaxHP: 160 }), /defenderHp/, 'defenderHp > defenderMaxHP');
  expectFailure(runReq({ defenderItem: 'Eviolite' }), /defenderCanEvolve/, 'Eviolite missing defenderCanEvolve');
  expectFailure(runReq({ defenderItem: 'Eviolite', defenderCanEvolve: 'yes' }), /defenderCanEvolve/, 'Eviolite non-boolean');

  expectFailure(runReq({ weather: 'Fog' }), /weather/, 'unmodelled weather rejected');
  expectFailure(runReq({ weather: 'rain' }), /weather/, 'lowercase rain rejected');
  expectFailure(runReq({ power: 0 }), /power/, 'zero power rejected');
  expectFailure(runReq({ power: 251 }), /power/, 'over-max power rejected');
  expectFailure(runReq({ category: 'Status' }), /category/, 'Status rejected');
  expectFailure(runReq({ isContact: 1 }), /isContact/, 'non-boolean flag rejected');
  expectFailure(runReq({}, {}, { gameType: 'Doubles' }), /Singles/, 'Doubles rejected');
});

// ---------------------------------------------------------------------------
// Modern Expansion mechanics. Every golden below is derived from the pinned pokeemerald-expansion
// 1.15.2 source order (CalcMoveBasePowerAfterModifiers / CalcAttackStat / CalcDefenseStat /
// DoMoveDamageCalcVars / GetOtherModifiers) through the independent helpers at the top of this file,
// never by copying bundle output.
// ---------------------------------------------------------------------------
const ONE = 4096, HALF = 2048, X0_75 = 3072, X1_1 = 4506, X1_2 = 4915, X1_25 = 5120;
const X1_3 = 5325, X1_33 = 5448, X1_3333 = 5461, X1_5 = 6144, X2 = 8192;

/**
 * Independent reference for one strike of runReq()'s default hit (level 50, 80 BP, 120 vs 100).
 * bp: half-up factors; atk/def: [op, factor] pairs or half-down factors; base: pre-roll half-down
 * factors; post: post-roll half-down factors.
 */
function reference({ power = 80, bp = [], attack = 120, atk = [], defense = 100, def = [], base = [], post = [X1_5] } = {}) {
  const chain = (factors, op) => factors.reduce((acc, f) => (Array.isArray(f) ? f[0](f[1], acc) : op(f, acc)), ONE);
  const effPower = Math.max(1, halfDown(chain(bp, halfUp), power));
  const effAttack = Math.max(1, halfDown(chain(atk, halfDown), attack));
  const effDefense = Math.max(1, halfDown(chain(def, halfDown), defense));
  const dmg = base.reduce((acc, f) => halfDown(f, acc), baseFormula(50, effPower, effAttack, effDefense));
  return refRolls(dmg, post);
}
function golden(label, overrides, ref, display = {}, field = {}) {
  const resp = expectSuccess(runReq(overrides, display, field), label);
  assert.deepEqual(resp.damage, reference(ref), label);
  return resp;
}
function immune(label, overrides, display = {}) {
  const resp = expectSuccess(runReq(overrides, display), label);
  assert.deepEqual(resp.damage, Array(16).fill(0), label);
  assert.equal(resp.effectiveness, 0, label);
}
const SPECIAL = { category: 'Special' };

test('hand-computed anchors keep the reference helper honest', () => {
  // floor(floor(22*80*120/100)/50)+2 = 44; STAB 1.5 half-down on floor(44*r/100).
  assert.deepEqual(expectSuccess(runReq({}), 'anchor').damage,
    [55, 55, 57, 57, 58, 58, 60, 60, 60, 61, 61, 63, 63, 64, 64, 66]);
  // Helping Hand: 80 -> 120 BP; floor(22*120*120/100/50)+2 = 65; roll 100 STAB = floor((6144*65+2047)/4096) = 97.
  assert.equal(reference({ bp: [X1_5] })[15], 97);
});

test('snow, hail, and primal weather', () => {
  golden('Snow Ice Def', { weather: 'Snow', defenderTypes: ['Ice'] }, { def: [X1_5] });
  golden('Snow leaves Ice SpD alone', { ...SPECIAL, weather: 'Snow', defenderTypes: ['Ice'] }, {});
  golden('Snow leaves non-Ice Def alone', { weather: 'Snow' }, {});
  golden('Hail has no Defense boost', { weather: 'Hail', defenderTypes: ['Ice'] }, {});
  golden('Harsh Sunlight Fire', { ...SPECIAL, moveType: 'Fire', weather: 'Harsh Sunlight', defenderTypes: ['Normal'] },
    { base: [X1_5], post: [] });
  golden('Heavy Rain Water', { ...SPECIAL, moveType: 'Water', weather: 'Heavy Rain', defenderTypes: ['Normal'] },
    { base: [X1_5], post: [] });
  immune('Harsh Sunlight evaporates Water', { ...SPECIAL, moveType: 'Water', weather: 'Harsh Sunlight' });
  immune('Heavy Rain douses Fire', { ...SPECIAL, moveType: 'Fire', weather: 'Heavy Rain' });
  const winds = golden('Strong Winds neutralise the Flying weakness',
    { ...SPECIAL, moveType: 'Electric', weather: 'Strong Winds', defenderTypes: ['Water', 'Flying'] },
    { post: [X2] });
  assert.equal(winds.effectiveness, 2);
  golden('Cloud Nine suppresses weather',
    { ...SPECIAL, moveType: 'Water', weather: 'Rain', defenderTypes: ['Normal'], defenderAbility: 'Cloud Nine' }, { post: [] });
});

test('burn and frostbite halve the matching category', () => {
  const frostbitten = { attackerStatus: 'Frostbite', thawsUser: false };
  golden('Frostbite special', { ...SPECIAL, ...frostbitten }, { post: [X1_5, HALF] });
  golden('Frostbite physical', frostbitten, {});
  golden('Guts does not exempt frostbite', { ...SPECIAL, ...frostbitten, attackerAbility: 'Guts' }, { post: [X1_5, HALF] });
  golden('Guts reads any status', { attackerStatus: 'Paralysis', attackerAbility: 'Guts' }, { atk: [X1_5] });
  // CancelerThaw runs before damage, so a thawing move is never halved and Guts sees no status.
  const scald = { ...SPECIAL, moveType: 'Water', attackerTypes: ['Water'], defenderTypes: ['Normal'], attackerStatus: 'Frostbite' };
  assert.deepEqual(golden('Frostbitten Scald', { ...scald, thawsUser: true }, {}).range, [55, 66]);
  assert.deepEqual(golden('Frostbitten Surf', { ...scald, thawsUser: false }, { post: [X1_5, HALF] }).range, [27, 33]);
  golden('frozen Guts user thaws first', { attackerStatus: 'Freeze', thawsUser: true, attackerAbility: 'Guts' }, {});
  golden('thawing does not cure burn', { attackerBurned: true, attackerStatus: 'Burn', thawsUser: true }, { post: [X1_5, HALF] });
  expectFailure(runReq(scald), /thawsUser/, 'Frostbite with an unknown thaw flag');
  expectFailure(runReq({ attackerStatus: 'Burn' }), /attackerStatus/, 'status contradicts attackerBurned');
  expectFailure(runReq({ attackerStatus: 'Confused' }), /attackerStatus/, 'unknown status');
});

test('terrains need explicit grounding and boost 1.3x', () => {
  const both = { attackerGrounded: true, defenderGrounded: true };
  for (const [terrain, moveType] of [['Electric', 'Electric'], ['Grassy', 'Grass'], ['Psychic', 'Psychic']]) {
    const request = { ...SPECIAL, terrain, moveType, defenderTypes: ['Normal'], isPriority: false };
    golden(`${terrain} grounded`, { ...request, ...both }, { bp: [X1_3], post: [] });
    golden(`${terrain} ungrounded attacker`, { ...request, attackerGrounded: false, defenderGrounded: true }, { post: [] });
    expectFailure(runReq(request), /attackerGrounded/, `${terrain} unknown grounding`);
    expectFailure(runReq({ ...request, attackerGrounded: true }), /defenderGrounded/, `${terrain} unknown target grounding`);
  }
  golden('Misty halves Dragon', { ...SPECIAL, terrain: 'Misty', moveType: 'Dragon', defenderTypes: ['Normal'], ...both },
    { bp: [HALF], post: [] });
  golden('Misty spares an ungrounded target',
    { ...SPECIAL, terrain: 'Misty', moveType: 'Dragon', defenderTypes: ['Normal'], attackerGrounded: true, defenderGrounded: false },
    { post: [] });
  golden('Grassy halves Earthquake', { terrain: 'Grassy', moveType: 'Ground', moveEffect: 'GrassyTerrainHalved', defenderTypes: ['Normal'], ...both },
    { bp: [HALF], post: [] });
  immune('Psychic Terrain blocks priority', { terrain: 'Psychic', isPriority: true, ...both });
  golden('Psychic Terrain ignores airborne targets',
    { terrain: 'Psychic', isPriority: true, attackerGrounded: true, defenderGrounded: false }, {});
  expectFailure(runReq({ terrain: 'Psychic', ...both }), /isPriority/, 'Psychic Terrain unknown priority');
  expectFailure(runReq({ terrain: 'electric', ...both }), /terrain/, 'wrong case terrain');
});

test('grounding drives Ground immunity', () => {
  const ground = { moveType: 'Ground' };
  immune('Air Balloon', { ...ground, defenderTypes: ['Normal'], defenderItem: 'Air Balloon' });
  golden('Iron Ball grounds Levitate', { ...ground, defenderTypes: ['Normal'], defenderAbility: 'Levitate', defenderItem: 'Iron Ball' }, { post: [] });
  // Sole grounding source on a Flying target: the whole matchup is neutral, whatever the other type.
  for (const defenderTypes of [['Flying'], ['Steel', 'Flying'], ['Flying', 'Electric'], ['Bug', 'Flying'], ['Grass', 'Flying']]) {
    const hit = golden(`Iron Ball grounds ${defenderTypes.join('/')}`,
      { ...ground, power: 100, defenderTypes, defenderItem: 'Iron Ball' }, { power: 100, post: [] });
    assert.deepEqual(hit.range, [45, 54]);
    assert.equal(hit.effectiveness, 1);
  }
  golden('Iron Ball leaves a grounded Steel weak', { ...ground, defenderTypes: ['Steel'], defenderItem: 'Iron Ball' }, { post: [X2] });
  golden('Mold Breaker through Levitate', { ...ground, defenderTypes: ['Normal'], defenderAbility: 'Levitate', attackerAbility: 'Mold Breaker' }, { post: [] });
  immune('Mold Breaker still misses Flying', { ...ground, defenderTypes: ['Flying'], attackerAbility: 'Mold Breaker' });
  expectFailure(runReq({ ...ground, defenderAbility: 'Levitate', attackerAbility: 'Teravolt', defenderGrounded: false }),
    /defenderGrounded/, 'ambiguous ignored Levitate');
});

const DOUBLES = {
  isSpread: false, targetCount: 1, helpingHand: false, friendGuard: false, battery: false,
  powerSpot: false, steelySpirit: false, otherFieldAbilities: [],
};
const inDoubles = { gameType: 'Doubles' };

test('Doubles spread, screens, and partner modifiers', () => {
  golden('Doubles single target', DOUBLES, {}, {}, inDoubles);
  golden('spread two targets', { ...DOUBLES, isSpread: true, targetCount: 2 }, { base: [X0_75] }, {}, inDoubles);
  golden('spread with one target left', { ...DOUBLES, isSpread: true, targetCount: 1 }, {}, {}, inDoubles);
  golden('spread before weather before crit',
    { ...DOUBLES, ...SPECIAL, isSpread: true, targetCount: 2, moveType: 'Water', defenderTypes: ['Normal'], weather: 'Rain', isCrit: true },
    { base: [X0_75, X1_5, X1_5], post: [] }, {}, inDoubles);
  golden('Doubles Reflect is 2732', { ...DOUBLES, isReflect: true }, { post: [X1_5, 2732] }, {}, inDoubles);
  golden('Singles Reflect stays 2048', { isReflect: true }, { post: [X1_5, HALF] });
  golden('Helping Hand', { ...DOUBLES, helpingHand: true }, { bp: [X1_5] }, {}, inDoubles);
  golden('Friend Guard', { ...DOUBLES, friendGuard: true }, { post: [X1_5, X0_75] }, {}, inDoubles);
  golden('Battery special', { ...DOUBLES, ...SPECIAL, battery: true }, { bp: [X1_3] }, {}, inDoubles);
  golden('Battery physical', { ...DOUBLES, battery: true }, {}, {}, inDoubles);
  golden('Power Spot', { ...DOUBLES, powerSpot: true }, { bp: [X1_3] }, {}, inDoubles);
  golden('partner Steely Spirit', { ...DOUBLES, moveType: 'Steel', defenderTypes: ['Normal'], steelySpirit: true },
    { bp: [X1_5], post: [] }, {}, inDoubles);
  golden('partner Tablets of Ruin', { ...DOUBLES, otherFieldAbilities: ['Tablets of Ruin'] }, { atk: [X0_75] }, {}, inDoubles);
});

test('Doubles state is all-or-nothing', () => {
  for (const field of Object.keys(DOUBLES)) {
    const partial = { ...DOUBLES };
    delete partial[field];
    expectFailure(runReq(partial, {}, inDoubles), new RegExp(`Singles.*${field}`), `Doubles missing ${field}`);
    expectFailure(runReq({ [field]: DOUBLES[field] }), new RegExp(field), `Singles carrying ${field}`);
  }
  expectFailure(runReq({ ...DOUBLES, targetCount: 2 }, {}, inDoubles), /targetCount/, 'two targets without spread');
  expectFailure(runReq({ ...DOUBLES, otherFieldAbilities: ['Flower Gift'] }, {}, inDoubles), /otherFieldAbilities/, 'unmodelled partner ability');
  expectFailure(runReq(DOUBLES, {}, { gameType: 'Triples' }), /Singles/, 'Triples');
});

test('Ruin quartet hits every other battler but not a holder of the same aura', () => {
  golden('Tablets', { defenderAbility: 'Tablets of Ruin' }, { atk: [X0_75] });
  golden('Vessel', { ...SPECIAL, defenderAbility: 'Vessel of Ruin' }, { atk: [X0_75] });
  golden('Sword', { attackerAbility: 'Sword of Ruin' }, { def: [X0_75] });
  golden('Beads', { ...SPECIAL, attackerAbility: 'Beads of Ruin' }, { def: [X0_75] });
  golden('Sword vs Sword', { attackerAbility: 'Sword of Ruin', defenderAbility: 'Sword of Ruin' }, {});
  golden('Sword ignores special', { ...SPECIAL, attackerAbility: 'Sword of Ruin' }, {});
  golden('Mold Breaker does not lift Tablets', { attackerAbility: 'Mold Breaker', defenderAbility: 'Tablets of Ruin' }, { atk: [X0_75] });
});

test('Adaptive category compares staged Attack with staged Sp. Atk; ties are Special', () => {
  const adaptive = { category: 'Adaptive', attack: 130, spAttack: 120, defense: 100, spDefense: 80 };
  const physical = golden('Attack higher', adaptive, { attack: 130 });
  assert.equal(physical.moveCategory, 'Physical');
  const tie = golden('tie', { ...adaptive, attack: 120 }, { defense: 80 });
  assert.equal(tie.moveCategory, 'Special');
  const staged = golden('stages decide', { ...adaptive, spAttackStage: 1 }, { attack: 180, defense: 80 });
  assert.equal(staged.moveCategory, 'Special');
  const itemBlind = golden('Choice Specs does not flip the category', { ...adaptive, attackerItem: 'Choice Specs' }, { attack: 130 });
  assert.equal(itemBlind.moveCategory, 'Physical');
  golden('burn follows the resolved category', { ...adaptive, attackerBurned: true }, { attack: 130, post: [X1_5, HALF] });
  golden('Light Screen follows the resolved category', { ...adaptive, attack: 1, isLightScreen: true }, { defense: 80, post: [X1_5, HALF] });
});

test('fixed and level damage ignore everything but immunity', () => {
  const flat = (label, overrides, amount, display) =>
    assert.deepEqual(expectSuccess(runReq(overrides, display), label).damage, Array(16).fill(amount), label);
  flat('Seismic Toss', { moveEffect: 'LevelDamage', moveType: 'Fighting', level: 73, isReflect: true, attackerItem: 'Life Orb' }, 73);
  flat('Super Fang', { moveEffect: 'HalfTargetHp', defenderHp: 101 }, 50);
  flat('Super Fang minimum', { moveEffect: 'HalfTargetHp', defenderHp: 1 }, 1);
  flat('Dragon Rage', { moveEffect: 'DragonRage', moveType: 'Dragon' }, 40);
  flat('Sonic Boom', { moveEffect: 'SonicBoom' }, 20);
  immune('Night Shade vs Normal', { moveEffect: 'LevelDamage', moveType: 'Ghost', defenderTypes: ['Normal'] });
  immune('Dragon Rage vs Fairy', { moveEffect: 'DragonRage', moveType: 'Dragon', defenderTypes: ['Fairy'] });
  expectFailure(runReq({ moveEffect: 'HalfTargetHp' }), /defenderHp/, 'Super Fang unknown HP');
  expectFailure(runReq({ moveEffect: 'LevelDamage', attackerAbility: 'Parental Bond' }), /attackerAbility/, 'Parental Bond fixed damage');
});

test('stat and defense selection moves', () => {
  golden('Psyshock', { ...SPECIAL, spDefense: 200, defenseStage: 1, moveEffect: 'TargetDefense' }, { defense: 150 });
  golden('Psyshock meets Fur Coat, not Assault Vest',
    { ...SPECIAL, moveEffect: 'TargetDefense', defenderAbility: 'Fur Coat', defenderItem: 'Assault Vest' }, { def: [X2] });
  golden('Body Press', { moveEffect: 'BodyPress', attack: 1, attackStage: 6, attackerDefense: 90, attackerDefenseStage: 2 }, { attack: 180 });
  golden('Foul Play', { moveEffect: 'FoulPlay', attack: 1, defenderAttack: 150, defenderAttackStage: -1 }, { attack: 100 });
  golden('Foul Play crit ignores the drop', { moveEffect: 'FoulPlay', isCrit: true, defenderAttack: 150, defenderAttackStage: -1 },
    { attack: 150, base: [X1_5] });
  golden('Sacred Sword', { moveEffect: 'IgnoreTargetStages', defenseStage: 6 }, {});
  expectFailure(runReq({ moveEffect: 'BodyPress' }), /attackerDefense/, 'Body Press unknown Defense');
  expectFailure(runReq({ moveEffect: 'BodyPress', attackerDefense: 90 }), /attackerDefenseStage/, 'Body Press unknown stage');
  expectFailure(runReq({ moveEffect: 'FoulPlay' }), /defenderAttack/, 'Foul Play unknown Attack');
  expectFailure(runReq({ moveEffect: 'Transform' }), /moveEffect/, 'unmodelled move effect');
});

test('item moves', () => {
  golden('Knock Off with item', { moveEffect: 'KnockOff', defenderItem: 'Assault Vest' }, { bp: [X1_5] });
  golden('Knock Off without item', { moveEffect: 'KnockOff', defenderItem: 'None' }, {});
  golden('Acrobatics itemless', { moveEffect: 'Acrobatics', attackerItem: 'None', power: 55 }, { power: 110 });
  golden('Acrobatics with item', { moveEffect: 'Acrobatics', attackerItem: 'Choice Band', power: 55 }, { power: 55, atk: [X1_5] });
  golden('Acrobatics spends its Gem', { moveEffect: 'Acrobatics', attackerItem: 'Flying Gem', moveType: 'Flying', power: 55, defenderTypes: ['Normal'] },
    { power: 110, bp: [X1_3], post: [] });
  expectFailure(runReq({ moveEffect: 'KnockOff' }), /defenderItem/, 'Knock Off unknown item');
  expectFailure(runReq({ moveEffect: 'KnockOff', defenderItem: 'Booster Energy' }), /defenderItem/, 'species-dependent removal');
  expectFailure(runReq({ moveEffect: 'Acrobatics' }), /attackerItem/, 'Acrobatics unknown item');
});

test('variable base power', () => {
  const power = (label, overrides, expected, ref = {}) => {
    const resp = golden(label, overrides, { power: expected, ...ref });
    assert.equal(resp.movePower, expected, label);
  };
  power('Eruption half HP', { ...SPECIAL, moveEffect: 'UserHpPower', power: 150, attackerHp: 101, attackerMaxHp: 200 }, 75);
  power('Eruption minimum', { ...SPECIAL, moveEffect: 'UserHpPower', power: 150, attackerHp: 1, attackerMaxHp: 999 }, 1);
  // Max HP 480 makes the source's 48-step scale floor(hp / 10), raised to 1 for a living attacker.
  for (const [hp, expected] of [
    [5, 200], [19, 200], [20, 150], [49, 150], [50, 100], [99, 100], [100, 80], [169, 80],
    [170, 40], [329, 40], [330, 20], [480, 20],
  ]) {
    power(`Flail ${hp}/480`, { moveEffect: 'Flail', power: 1, attackerHp: hp, attackerMaxHp: 480 }, expected);
  }
  for (const [weight, expected] of [[99, 20], [100, 40], [249, 40], [250, 60], [500, 80], [1000, 100], [1999, 100], [2000, 120]]) {
    power(`Grass Knot ${weight}`, { ...SPECIAL, moveEffect: 'TargetWeight', power: 1, defenderWeight: weight }, expected);
  }
  for (const [weight, expected] of [[199, 40], [200, 60], [300, 80], [400, 100], [500, 120], [5000, 120]]) {
    power(`Heavy Slam ${weight}/100`, { moveEffect: 'WeightRatio', power: 1, attackerWeight: weight, defenderWeight: 100 }, expected);
  }
  power('Gyro Ball', { moveEffect: 'GyroBall', power: 1, attackerSpeed: 50, defenderSpeed: 100 }, 51);
  power('Gyro Ball cap', { moveEffect: 'GyroBall', power: 1, attackerSpeed: 5, defenderSpeed: 200 }, 150);
  for (const [speed, expected] of [[99, 40], [100, 60], [200, 80], [300, 120], [400, 150], [900, 150]]) {
    power(`Electro Ball ${speed}/100`, { ...SPECIAL, moveEffect: 'ElectroBall', power: 1, attackerSpeed: speed, defenderSpeed: 100 }, expected);
  }
  power('Stored Power', { ...SPECIAL, moveEffect: 'StoredPower', power: 20, attackerBoostCount: 6 }, 140);
  power('Venoshock toxic', { ...SPECIAL, moveEffect: 'Venoshock', power: 65, defenderStatus: 'Toxic' }, 130);
  power('Venoshock burn', { ...SPECIAL, moveEffect: 'Venoshock', power: 65, defenderStatus: 'Burn' }, 65);
  power('Hex', { ...SPECIAL, moveEffect: 'Hex', power: 65, defenderStatus: 'Sleep' }, 130);
  power('Hex Comatose', { ...SPECIAL, moveEffect: 'Hex', power: 65, defenderStatus: 'None', defenderAbility: 'Comatose' }, 130);
  power('Technician reads the resolved power', { moveEffect: 'Acrobatics', attackerItem: 'None', attackerAbility: 'Technician', power: 55 }, 110);
  golden('Brine at half', { moveEffect: 'Brine', defenderHp: 80 }, { bp: [X2] });
  golden('Brine above half', { moveEffect: 'Brine', defenderHp: 81 }, {});
  golden('Facade burned ignores the drop', { moveEffect: 'Facade', attackerBurned: true, attackerStatus: 'Burn' }, { bp: [X2] });
  golden('Facade asleep', { moveEffect: 'Facade', attackerStatus: 'Sleep' }, {});
  for (const [moveEffect, missing] of [
    ['UserHpPower', /attackerHp/], ['Flail', /attackerHp/], ['TargetWeight', /defenderWeight/],
    ['WeightRatio', /attackerWeight/], ['GyroBall', /defenderSpeed/], ['ElectroBall', /attackerSpeed/],
    ['StoredPower', /attackerBoostCount/], ['Venoshock', /defenderStatus/], ['Hex', /defenderStatus/],
    ['Brine', /defenderHp/], ['Facade', /attackerStatus/],
  ]) expectFailure(runReq({ moveEffect }), missing, `${moveEffect} missing operand`);
});

test('Weather Ball changes type and doubles', () => {
  const ball = { ...SPECIAL, moveEffect: 'WeatherBall', power: 50, defenderTypes: ['Normal'], attackerTypes: ['Dragon'] };
  for (const [weather, type, base] of [
    ['Rain', 'Water', [X1_5]], ['Heavy Rain', 'Water', [X1_5]], ['Sun', 'Fire', [X1_5]],
    ['Harsh Sunlight', 'Fire', [X1_5]], ['Sand', 'Rock', []], ['Snow', 'Ice', []], ['Hail', 'Ice', []],
  ]) {
    const resp = golden(`Weather Ball ${weather}`, { ...ball, weather }, { power: 100, base, post: [] });
    assert.equal(resp.moveType, type);
  }
  golden('Weather Ball clear', ball, { power: 50, post: [] });
  golden('Weather Ball ignores -ate', { ...ball, attackerAbility: 'Pixilate' }, { power: 50, post: [] });
  expectFailure(runReq({ ...ball, weather: 'Sun', attackerAbility: 'Flash Fire' }), /attackerAbility/, 'Fire Weather Ball with unknown Flash Fire');
});

test('Freeze-Dry, Flying Press, Scrappy', () => {
  assert.equal(golden('Freeze-Dry', { ...SPECIAL, moveType: 'Ice', moveEffect: 'FreezeDry' }, { post: [X2] }).effectiveness, 2);
  assert.equal(golden('Freeze-Dry 4x', { ...SPECIAL, moveType: 'Ice', moveEffect: 'FreezeDry', defenderTypes: ['Water', 'Ground'] }, { post: [4 * ONE] }).effectiveness, 4);
  assert.equal(golden('Flying Press', { moveType: 'Fighting', moveEffect: 'FlyingPress', defenderTypes: ['Dark', 'Grass'] }, { post: [4 * ONE] }).effectiveness, 4);
  immune('Flying Press vs Ghost', { moveType: 'Fighting', moveEffect: 'FlyingPress', defenderTypes: ['Ghost'] });
  golden('Scrappy', { attackerAbility: 'Scrappy', defenderTypes: ['Ghost'] }, {});
  golden("Mind's Eye", { attackerAbility: "Mind's Eye", moveType: 'Fighting', defenderTypes: ['Ghost'] }, { post: [] });
});

test('multi-hit totals: exact endpoints and exact quantiles', () => {
  const strike = reference({ power: 25 });
  const holder = { attackerAbility: 'None', attackerItem: 'None' };
  const span = (label, overrides, low, high, single = strike) => {
    const resp = expectSuccess(runReq({ power: 25, ...holder, ...overrides }), label);
    assert.deepEqual(resp.range, [low * single[0], high * single[15]], label);
    return resp;
  };
  const two = span('fixed two', { multiHit: 'Two' }, 2, 2);
  const sums = strike.flatMap(a => strike.map(b => a + b)).sort((a, b) => a - b);
  // 256 equally likely totals: quantile (i+0.5)/16 is the (16i+8)th smallest.
  assert.deepEqual(two.damage.slice(1, 15), Array.from({ length: 14 }, (_, i) => sums[16 * (i + 1) + 7]));
  span('two to five', { multiHit: 'TwoToFive' }, 2, 5);
  span('Skill Link', { multiHit: 'TwoToFive', attackerAbility: 'Skill Link' }, 5, 5);
  span('Loaded Dice', { multiHit: 'TwoToFive', attackerItem: 'Loaded Dice' }, 4, 5);
  span('Loaded Dice leaves a fixed count alone', { multiHit: 'Two', attackerItem: 'Loaded Dice' }, 2, 2);
  const technician = reference({ power: 25, bp: [X1_5] });
  span('Technician per strike', { multiHit: 'Two', attackerAbility: 'Technician' }, 2, 2, technician);
  const full = expectSuccess(runReq({ power: 25, multiHit: 'Two', defenderAbility: 'Multiscale', defenderHp: 160 }), 'Multiscale once');
  const halved = reference({ power: 25, post: [X1_5, HALF] });
  assert.deepEqual(full.range, [halved[0] + strike[0], halved[15] + strike[15]]);
  const berry = expectSuccess(runReq({ power: 25, multiHit: 'Two', defenderItem: 'Chilan Berry' }), 'berry once');
  assert.deepEqual(berry.range, [halved[0] + strike[0], halved[15] + strike[15]]);
  // Loaded Dice raises the minimum count and Skill Link fixes it, so neither may be assumed absent.
  expectFailure(runReq({ multiHit: 'TwoToFive', attackerAbility: 'None' }), /attackerItem/, 'two to five with unknown item');
  expectFailure(runReq({ multiHit: 'TwoToFive', attackerItem: 'None' }), /attackerAbility/, 'two to five with unknown ability');
  const parentalBond = { attackerAbility: 'Parental Bond', isStateChanging: false };
  const bond = expectSuccess(runReq(parentalBond), 'Parental Bond');
  const first = reference(), second = reference({ base: [1024] });
  assert.deepEqual(bond.range, [first[0] + second[0], first[15] + second[15]]);
  golden('Parental Bond does not touch a spread hit',
    { ...DOUBLES, isSpread: true, targetCount: 2, attackerAbility: 'Parental Bond' }, { base: [X0_75] }, {}, inDoubles);
  expectFailure(runReq({ ...parentalBond, moveEffect: 'Brine', defenderHp: 80 }), /attackerAbility/, 'Parental Bond Brine');
  // Power-Up Punch: both strikes would need their own Attack stage.
  const punch = { power: 40, moveType: 'Fighting', defenderTypes: ['Water'] };
  expectFailure(runReq({ ...punch, ...parentalBond, isStateChanging: true }), /attackerAbility/, 'Parental Bond Power-Up Punch');
  expectFailure(runReq({ ...punch, attackerAbility: 'Parental Bond' }), /isStateChanging/, 'Parental Bond unknown move state');
  expectFailure(runReq({ ...parentalBond, defenderAbility: 'Marvel Scale', defenderStatus: 'None' }), /attackerAbility/, 'Parental Bond Marvel Scale');
  golden('one strike of a state-changing move', { ...punch, isStateChanging: true }, { power: 40, post: [] });
  expectFailure(runReq({ multiHit: 'Ten' }), /multiHit/, 'unmodelled strike count');
});

test('type-changing abilities', () => {
  for (const [ability, type] of [['Pixilate', 'Fairy'], ['Refrigerate', 'Ice'], ['Aerilate', 'Flying'], ['Galvanize', 'Electric']]) {
    const resp = golden(ability, { attackerAbility: ability, attackerTypes: [type], defenderTypes: ['Normal'] }, { bp: [X1_2] });
    assert.equal(resp.moveType, type);
    golden(`${ability} leaves other types`, { attackerAbility: ability, moveType: 'Dark', defenderTypes: ['Normal'] }, { post: [] });
  }
  golden('Normalize', { attackerAbility: 'Normalize', moveType: 'Dark' }, { bp: [X1_2] });
  golden('Liquid Voice', { ...SPECIAL, attackerAbility: 'Liquid Voice', isSound: true, defenderTypes: ['Normal'] }, { post: [] });
  expectFailure(runReq({ attackerAbility: 'Liquid Voice' }), /isSound/, 'Liquid Voice unknown sound flag');
});

test('attacker base-power abilities', () => {
  const flagged = (ability, flag, factor) => {
    golden(ability, { attackerAbility: ability, [flag]: true }, { bp: [factor] });
    golden(`${ability} off`, { attackerAbility: ability, [flag]: false }, {});
    expectFailure(runReq({ attackerAbility: ability }), new RegExp(flag), `${ability} unknown ${flag}`);
  };
  flagged('Mega Launcher', 'isPulse', X1_5);
  flagged('Sharpness', 'isSlicing', X1_5);
  flagged('Punk Rock', 'isSound', X1_3);
  flagged('Analytic', 'attackerMovesLast', X1_3);
  golden('Flare Boost', { ...SPECIAL, attackerAbility: 'Flare Boost', attackerBurned: true }, { bp: [X1_5] });
  golden('Toxic Boost', { attackerAbility: 'Toxic Boost', attackerStatus: 'Toxic' }, { bp: [X1_5] });
  expectFailure(runReq({ attackerAbility: 'Toxic Boost' }), /attackerStatus/, 'Toxic Boost unknown status');
  golden('Water Bubble', { attackerAbility: 'Water Bubble', moveType: 'Water', defenderTypes: ['Normal'] }, { bp: [X2], post: [] });
  golden('Steelworker', { attackerAbility: 'Steelworker', moveType: 'Steel', defenderTypes: ['Normal'] }, { bp: [X1_5], post: [] });
  golden('Steely Spirit', { attackerAbility: 'Steely Spirit', moveType: 'Steel', defenderTypes: ['Normal'] }, { bp: [X1_5], post: [] });
  [ONE, 4506, 4915, 5325, 5734, 6144].forEach((factor, faintedAllies) =>
    golden(`Supreme Overlord ${faintedAllies}`, { attackerAbility: 'Supreme Overlord', faintedAllies }, { bp: [factor] }));
  expectFailure(runReq({ attackerAbility: 'Supreme Overlord' }), /faintedAllies/, 'Supreme Overlord unknown count');
  golden('Dark Aura', { attackerAbility: 'Dark Aura', moveType: 'Dark', defenderTypes: ['Normal'] }, { bp: [X1_33], post: [] });
  golden('Aura Break', { attackerAbility: 'Fairy Aura', defenderAbility: 'Aura Break', moveType: 'Fairy', defenderTypes: ['Normal'] }, { bp: [X0_75], post: [] });
  golden('Long Reach drops contact', { attackerAbility: 'Long Reach', isContact: true, defenderAbility: 'Fluffy' }, {});
});

test('flags are required exactly when an active mechanic reads them', () => {
  for (const [label, overrides, flag] of [
    ['Iron Fist', { attackerAbility: 'Iron Fist' }, 'isPunch'],
    ['Punching Glove', { attackerItem: 'Punching Glove' }, 'isPunch'],
    ['Strong Jaw', { attackerAbility: 'Strong Jaw' }, 'isBite'],
    ['Sheer Force', { attackerAbility: 'Sheer Force' }, 'isSheerForce'],
    ['Reckless', { attackerAbility: 'Reckless' }, 'isRecoil'],
    ['Tough Claws', { attackerAbility: 'Tough Claws' }, 'isContact'],
  ]) {
    expectFailure(runReq(overrides), new RegExp(flag), `${label} unknown ${flag}`);
    golden(`${label} off`, { ...overrides, [flag]: false }, {});
  }
  expectFailure(runReq({ attackerAbility: 'Guts' }), /attackerStatus/, 'Guts unknown status');
  golden('the neutral 19-field contract needs none of them', {}, {});
});

test('attacker stat abilities', () => {
  const plain = { defenderTypes: ['Normal'] };
  golden('Gorilla Tactics', { attackerAbility: 'Gorilla Tactics' }, { atk: [[halfUp, X1_5]] });
  golden('Transistor', { ...plain, attackerAbility: 'Transistor', moveType: 'Electric' }, { atk: [[halfUp, X1_3]], post: [] });
  golden("Dragon's Maw", { ...plain, attackerAbility: "Dragon's Maw", moveType: 'Dragon' }, { atk: [[halfUp, X1_5]], post: [] });
  golden('Rocky Payload', { ...plain, attackerAbility: 'Rocky Payload', moveType: 'Rock' }, { atk: [[halfUp, X1_5]], post: [] });
  golden('Orichalcum Pulse', { attackerAbility: 'Orichalcum Pulse', weather: 'Sun' }, { atk: [[halfUp, X1_3333]] });
  golden('Hadron Engine', { ...SPECIAL, attackerAbility: 'Hadron Engine', terrain: 'Electric', attackerGrounded: true, defenderGrounded: true }, { atk: [[halfUp, X1_3333]] });
  const flowerGift = { attackerAbility: 'Flower Gift', weather: 'Sun' };
  golden('Flower Gift Sunshine Form', { ...flowerGift, attackerIsCherrimSunshine: true }, { atk: [X1_5] });
  assert.deepEqual(golden('Flower Gift other holder', { ...flowerGift, attackerIsCherrimSunshine: false }, {}).range, [55, 66]);
  expectFailure(runReq(flowerGift), /attackerIsCherrimSunshine/, 'Flower Gift unknown form');
  golden('Flower Gift without sun', { attackerAbility: 'Flower Gift' }, {});
  golden('Defeatist', { attackerAbility: 'Defeatist', attackerHp: 50, attackerMaxHp: 101 }, { atk: [HALF] });
  golden('Defeatist above half', { attackerAbility: 'Defeatist', attackerHp: 51, attackerMaxHp: 101 }, {});
  expectFailure(runReq({ attackerAbility: 'Defeatist' }), /attackerHp/, 'Defeatist unknown HP');
  golden('Slow Start', { attackerAbility: 'Slow Start', slowStartActive: true }, { atk: [HALF] });
  expectFailure(runReq({ attackerAbility: 'Slow Start' }), /slowStartActive/, 'Slow Start unknown timer');
  golden('Stakeout', { attackerAbility: 'Stakeout', targetSwitchedIn: true }, { atk: [X2] });
  expectFailure(runReq({ attackerAbility: 'Stakeout' }), /targetSwitchedIn/, 'Stakeout unknown switch');
  golden('active Flash Fire', { ...plain, attackerAbility: 'Flash Fire', moveType: 'Fire', flashFireActive: true }, { atk: [X1_5], post: [] });
  for (const ability of ['Protosynthesis', 'Quark Drive']) {
    golden(`${ability} Attack`, { attackerAbility: ability, attackerParadoxStat: 'Attack' }, { atk: [[halfUp, X1_3]] });
    golden(`${ability} Speed`, { attackerAbility: ability, attackerParadoxStat: 'Speed' }, {});
    golden(`${ability} Defense`, { defenderAbility: ability, defenderParadoxStat: 'Defense' }, { def: [[halfUp, X1_3]] });
    // The boosted stat is matched against the move's category, not the stat a Psyshock-style move targets.
    const psyshock = { ...SPECIAL, moveEffect: 'TargetDefense', defenderAbility: ability };
    golden(`${ability} SpDefense vs Psyshock`, { ...psyshock, defenderParadoxStat: 'SpDefense' }, { def: [[halfUp, X1_3]] });
    golden(`${ability} Defense vs Psyshock`, { ...psyshock, defenderParadoxStat: 'Defense' }, {});
    expectFailure(runReq({ attackerAbility: ability }), /attackerParadoxStat/, `${ability} unknown stat`);
    expectFailure(runReq({ defenderAbility: ability }), /defenderParadoxStat/, `${ability} unknown target stat`);
  }
});

test('Unaware and Mold Breaker', () => {
  golden('attacker Unaware', { attackerAbility: 'Unaware', defenseStage: 6 }, {});
  golden('defender Unaware', { defenderAbility: 'Unaware', attackStage: 6 }, {});
  for (const ability of ['Mold Breaker', 'Teravolt', 'Turboblaze']) {
    golden(`${ability} vs Unaware`, { attackerAbility: ability, defenderAbility: 'Unaware', attackStage: 2 }, { attack: 240 });
    golden(`${ability} vs Fur Coat`, { attackerAbility: ability, defenderAbility: 'Fur Coat' }, {});
    golden(`${ability} vs Shadow Shield`, { attackerAbility: ability, defenderAbility: 'Shadow Shield', defenderHp: 160 }, { post: [X1_5, HALF] });
  }
  golden('ignoresTargetAbility move', { ignoresTargetAbility: true, defenderAbility: 'Fur Coat' }, {});
  golden('Mycelium Might does not pierce damaging moves', { attackerAbility: 'Mycelium Might', defenderAbility: 'Fur Coat' }, { def: [X2] });
});

test('defender abilities', () => {
  const superEffective = { moveType: 'Fighting', defenderTypes: ['Normal'] };
  golden('Prism Armor', { ...superEffective, defenderAbility: 'Prism Armor' }, { post: [X2, X0_75] });
  golden('Mold Breaker vs Prism Armor', { ...superEffective, attackerAbility: 'Mold Breaker', defenderAbility: 'Prism Armor' }, { post: [X2, X0_75] });
  golden('Shadow Shield below full', { defenderAbility: 'Shadow Shield', defenderHp: 159 }, {});
  expectFailure(runReq({ defenderAbility: 'Shadow Shield' }), /defenderHp/, 'Shadow Shield unknown HP');
  golden('Ice Scales', { ...SPECIAL, defenderAbility: 'Ice Scales' }, { post: [X1_5, HALF] });
  golden('Ice Scales physical', { defenderAbility: 'Ice Scales' }, {});
  golden('Fluffy contact', { defenderAbility: 'Fluffy', isContact: true }, { post: [X1_5, HALF] });
  golden('Fluffy Fire', { defenderAbility: 'Fluffy', isContact: false, moveType: 'Fire', defenderTypes: ['Normal'] }, { post: [X2] });
  golden('Fluffy Fire contact cancels', { defenderAbility: 'Fluffy', isContact: true, moveType: 'Fire', defenderTypes: ['Normal'] }, { post: [] });
  expectFailure(runReq({ defenderAbility: 'Fluffy' }), /isContact/, 'Fluffy unknown contact');
  golden('Punk Rock target', { defenderAbility: 'Punk Rock', isSound: true }, { post: [X1_5, HALF] });
  golden('Heatproof', { moveType: 'Fire', defenderTypes: ['Normal'], defenderAbility: 'Heatproof' }, { bp: [HALF], post: [] });
  golden('Water Bubble target', { moveType: 'Fire', defenderTypes: ['Normal'], defenderAbility: 'Water Bubble' }, { bp: [HALF], post: [] });
  golden('Purifying Salt', { moveType: 'Ghost', defenderAbility: 'Purifying Salt' }, { atk: [HALF], post: [] });
  golden('Marvel Scale', { defenderAbility: 'Marvel Scale', defenderStatus: 'Sleep' }, { def: [X1_5] });
  golden('Marvel Scale healthy', { defenderAbility: 'Marvel Scale', defenderStatus: 'None' }, {});
  expectFailure(runReq({ defenderAbility: 'Marvel Scale' }), /defenderStatus/, 'Marvel Scale unknown status');
  golden('Grass Pelt', { defenderAbility: 'Grass Pelt', terrain: 'Grassy', attackerGrounded: true, defenderGrounded: true }, { def: [X1_5] });
  const flowerGift = { ...SPECIAL, defenderAbility: 'Flower Gift', weather: 'Sun' };
  golden('Flower Gift SpD', { ...flowerGift, defenderIsCherrimSunshine: true }, { def: [X1_5] });
  golden('Flower Gift SpD other holder', { ...flowerGift, defenderIsCherrimSunshine: false }, {});
  expectFailure(runReq(flowerGift), /defenderIsCherrimSunshine/, 'Flower Gift unknown target form');
  golden('Battle Armor refuses the crit', { defenderAbility: 'Battle Armor', isCrit: true }, {});
  golden('Infiltrator', { attackerAbility: 'Infiltrator', isReflect: true }, {});
  golden('Neuroforce', { ...superEffective, attackerAbility: 'Neuroforce' }, { post: [X2, X1_25] });
  for (const [ability, type] of [['Earth Eater', 'Ground'], ['Well-Baked Body', 'Fire'], ['Motor Drive', 'Electric']]) {
    immune(ability, { defenderAbility: ability, moveType: type, defenderTypes: ['Normal'] });
  }
  for (const [ability, flag] of [
    ['Soundproof', 'isSound'], ['Bulletproof', 'isBallistic'], ['Wind Rider', 'isWind'],
    ['Queenly Majesty', 'isPriority'], ['Dazzling', 'isPriority'], ['Armor Tail', 'isPriority'],
  ]) {
    immune(ability, { defenderAbility: ability, [flag]: true });
    golden(`${ability} off`, { defenderAbility: ability, [flag]: false }, {});
    expectFailure(runReq({ defenderAbility: ability }), new RegExp(flag), `${ability} unknown ${flag}`);
  }
  for (const ability of ['Good as Gold', 'Thermal Exchange', 'Compound Eyes']) golden(ability, { attackerAbility: ability, defenderAbility: ability }, {});
});

test('held items', () => {
  const berries = {
    Chople: 'Fighting', Coba: 'Flying', Kebia: 'Poison', Shuca: 'Ground', Charti: 'Rock', Tanga: 'Bug',
    Kasib: 'Ghost', Babiri: 'Steel', Occa: 'Fire', Passho: 'Water', Rindo: 'Grass', Wacan: 'Electric',
    Payapa: 'Psychic', Yache: 'Ice', Haban: 'Dragon', Colbur: 'Dark', Roseli: 'Fairy',
  };
  const weakTo = {
    Fighting: 'Normal', Flying: 'Grass', Poison: 'Grass', Ground: 'Fire', Rock: 'Fire', Bug: 'Grass', Ghost: 'Ghost',
    Steel: 'Rock', Fire: 'Grass', Water: 'Fire', Grass: 'Water', Electric: 'Water', Psychic: 'Poison', Ice: 'Grass',
    Dragon: 'Dragon', Dark: 'Ghost', Fairy: 'Dark',
  };
  for (const [berry, type] of Object.entries(berries)) {
    const hit = { moveType: type, defenderTypes: [weakTo[type]], defenderItem: `${berry} Berry` };
    golden(berry, hit, { post: [X2, HALF] });
    golden(`${berry} Unnerve`, { ...hit, attackerAbility: 'Unnerve' }, { post: [X2] });
    golden(`${berry} Ripen`, { ...hit, defenderAbility: 'Ripen' }, { post: [X2, 1024] });
  }
  golden('Occa on a neutral hit', { moveType: 'Fire', defenderTypes: ['Normal'], defenderItem: 'Occa Berry' }, { post: [] });
  golden('Chilan', { defenderItem: 'Chilan Berry' }, { post: [X1_5, HALF] });
  golden('Normal Gem', { attackerItem: 'Normal Gem' }, { bp: [X1_3] });
  golden('Fire Gem off type', { attackerItem: 'Fire Gem' }, {});
  for (const [item, type] of Object.entries({
    'Flame Plate': 'Fire', 'Splash Plate': 'Water', 'Zap Plate': 'Electric', 'Meadow Plate': 'Grass', 'Icicle Plate': 'Ice',
    'Fist Plate': 'Fighting', 'Toxic Plate': 'Poison', 'Earth Plate': 'Ground', 'Sky Plate': 'Flying', 'Mind Plate': 'Psychic',
    'Insect Plate': 'Bug', 'Stone Plate': 'Rock', 'Spooky Plate': 'Ghost', 'Draco Plate': 'Dragon', 'Dread Plate': 'Dark',
    'Iron Plate': 'Steel', 'Pixie Plate': 'Fairy',
  })) {
    const { effectiveness } = expectSuccess(runReq({ moveType: type }), item);
    if (effectiveness > 0) golden(item, { attackerItem: item, moveType: type, attackerTypes: [type] },
      { bp: [X1_2], post: effectiveness === 1 ? [X1_5] : [X1_5, effectiveness * ONE] });
  }
  golden('Punching Glove', { attackerItem: 'Punching Glove', isPunch: true, isContact: true, defenderAbility: 'Fluffy' }, { bp: [X1_1] });
  const glove = { attackerItem: 'Punching Glove', isContact: true, defenderAbility: 'Fluffy' };
  expectFailure(runReq(glove), /isPunch/, 'Punching Glove unknown punch flag');
  golden('Punching Glove on a non-punch', { ...glove, isPunch: false }, { post: [X1_5, HALF] });
  golden('Booster Energy alone', { attackerItem: 'Booster Energy' }, {});
  const matched = { attackerItemSpeciesMatch: true };
  golden('Light Ball', { ...SPECIAL, attackerItem: 'Light Ball', ...matched }, { atk: [X2] });
  golden('Thick Club', { attackerItem: 'Thick Club', ...matched }, { atk: [X2] });
  golden('Thick Club special', { ...SPECIAL, attackerItem: 'Thick Club', ...matched }, {});
  golden('Deep Sea Tooth', { ...SPECIAL, attackerItem: 'Deep Sea Tooth', ...matched }, { atk: [X2] });
  golden('Deep Sea Scale', { ...SPECIAL, defenderItem: 'Deep Sea Scale', defenderItemSpeciesMatch: true }, { def: [X2] });
  for (const [item, type] of [['Soul Dew', 'Psychic'], ['Adamant Orb', 'Steel'], ['Lustrous Orb', 'Dragon'], ['Griseous Orb', 'Dragon']]) {
    golden(item, { attackerItem: item, moveType: type, defenderTypes: ['Normal'], ...matched }, { bp: [X1_2], post: [] });
    golden(`${item} wrong holder`, { attackerItem: item, moveType: type, defenderTypes: ['Normal'], attackerItemSpeciesMatch: false }, { post: [] });
    expectFailure(runReq({ attackerItem: item }), /attackerItemSpeciesMatch/, `${item} unknown holder`);
  }
  expectFailure(runReq({ ...SPECIAL, defenderItem: 'Deep Sea Scale' }), /defenderItemSpeciesMatch/, 'Deep Sea Scale unknown holder');
});

test('combined order: base power half-up chain and speed-ordered final modifiers', () => {
  golden('Helping Hand -> Gem -> Tough Claws', { ...DOUBLES, helpingHand: true, attackerItem: 'Normal Gem', attackerAbility: 'Tough Claws', isContact: true },
    { bp: [X1_5, X1_3, X1_3] }, {}, inDoubles);
  const hit = {
    moveType: 'Fighting', defenderTypes: ['Normal'], attackerAbility: 'Neuroforce', defenderAbility: 'Solid Rock',
    attackerItem: 'Expert Belt', defenderItem: 'Chople Berry', attack: 700,
  };
  const rawSpeeds = (attackerRawSpeed, defenderRawSpeed) => ({ attackerRawSpeed, defenderRawSpeed });
  const chain = factors => factors.reduce((acc, f) => halfDown(f, acc), ONE);
  golden('attacker first', { ...hit, ...rawSpeeds(100, 100) }, { attack: 700, post: [X2, chain([X1_25, X0_75, X1_2, HALF])] });
  golden('defender first', { ...hit, ...rawSpeeds(99, 100) }, { attack: 700, post: [X2, chain([X0_75, X1_25, HALF, X1_2])] });

  // Rounding-sensitive, chained by hand. Attacker first: 2048 -> 1536 (Filter) -> 1843 (Expert Belt)
  // -> 921 (berry); defender first: 2048 -> 1536 -> 768 (berry) -> 922 (Expert Belt). The top roll is
  // 30 * 2 = 60, and floor((60 * 921 + 2047) / 4096) = 13 while floor((60 * 922 + 2047) / 4096) = 14.
  const sensitive = {
    moveType: 'Fighting', defenderTypes: ['Normal'], attack: 80, isReflect: true,
    attackerItem: 'Expert Belt', defenderAbility: 'Filter', defenderItem: 'Chople Berry',
  };
  const slower = golden('raw attacker first', { ...sensitive, ...rawSpeeds(100, 99) },
    { attack: 80, post: [X2, chain([HALF, X0_75, X1_2, HALF])] });
  const faster = golden('raw defender first', { ...sensitive, ...rawSpeeds(99, 100) },
    { attack: 80, post: [X2, chain([HALF, X0_75, HALF, X1_2])] });
  assert.deepEqual([slower.range, faster.range], [[11, 13], [11, 14]]);
  expectFailure(runReq(sensitive), /attackerRawSpeed/, 'order-sensitive product with unknown speeds');
  expectFailure(runReq({ ...sensitive, attackerSpeed: 99, defenderSpeed: 100 }), /attackerRawSpeed/, 'effective speeds do not order modifiers');
  expectFailure(runReq({ ...sensitive, attackerRawSpeed: 99 }), /defenderRawSpeed/, 'one raw speed');
});

console.log(`Expansion Tier-B UQ4.12 Node test suite passed (${passed} test groups)`);
