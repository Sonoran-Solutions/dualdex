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
    attack: 121, attackerBurned: false, attackerAbility: 'Guts', attackerTypes: ['Fighting'],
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

  expectFailure(runReq({ weather: 'Hail' }), /weather/, 'Hail rejected');
  expectFailure(runReq({ weather: 'rain' }), /weather/, 'lowercase rain rejected');
  expectFailure(runReq({ power: 0 }), /power/, 'zero power rejected');
  expectFailure(runReq({ power: 251 }), /power/, 'over-max power rejected');
  expectFailure(runReq({ category: 'Status' }), /category/, 'Status rejected');
  expectFailure(runReq({ isContact: 1 }), /isContact/, 'non-boolean flag rejected');
  expectFailure(runReq({}, {}, { gameType: 'Doubles' }), /Singles/, 'Doubles rejected');
});

console.log(`Expansion Tier-B UQ4.12 Node test suite passed (${passed} test groups)`);
