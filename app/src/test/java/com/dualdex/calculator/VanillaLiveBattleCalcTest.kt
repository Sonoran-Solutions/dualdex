package com.dualdex.calculator

import com.dualdex.battle.BattlePresence
import com.dualdex.battle.StatStages
import com.dualdex.companion.ui.CalcTabScreenView
import com.dualdex.pokemon.Gen3VanillaDataPack
import com.dualdex.pokemon.LiveBattlerSnapshot
import com.dualdex.pokemon.LiveBattlerStatus
import com.dualdex.pokemon.LiveBattlerTypeEncoding
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.pokemon.PokemonType
import com.dualdex.romhack.ProfileLoader
import com.dualdex.romhack.RomCompatibility
import com.dualdex.romhack.RomHackProfile
import com.dualdex.romhack.RuntimeRomTrust
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class VanillaLiveBattleCalcTest {

    private fun bundledProfile(id: String): RomHackProfile {
        val file = generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
            .map { File(it, "app/src/main/assets/profiles/$id.json") }
            .first { it.isFile }
        return ProfileLoader.parseProfile(file.readText())
    }

    private fun exactTrust(profile: RomHackProfile): RuntimeRomTrust {
        val hash = profile.sha256Hashes.firstOrNull() ?: "0".repeat(64)
        return RuntimeRomTrust.from(RomCompatibility.verified(profile, hash), hash)
    }

    private fun parsedMon(species: Int, level: Int = 25): ParsedPokemon = ParsedPokemon(
        isValid = true,
        isEmpty = false,
        pid = 0x11223344L,
        tid = 12345,
        sid = 54321,
        nickname = "Mon",
        otName = "Brendan",
        species = species,
        heldItem = 0,
        level = level,
        nature = 0,
        natureName = "Hardy",
        isShiny = false,
        abilitySlot = 0,
        isEgg = false,
        friendship = 70,
        experience = 15625L,
        hpIv = 31, attackIv = 31, defenseIv = 31, speedIv = 31, spAttackIv = 31, spDefenseIv = 31,
        hpEv = 0, attackEv = 0, defenseEv = 0, speedEv = 0, spAttackEv = 0, spDefenseEv = 0,
        moves = intArrayOf(53, 0, 0, 0),
        pp = intArrayOf(15, 0, 0, 0),
        currentHp = 82,
        maxHp = 82,
        attack = 64,
        defense = 50,
        speed = 58,
        spAttack = 76,
        spDefense = 55,
        statusCondition = 0L
    )

    private fun vanillaSnap(
        species: Int,
        type1: Int,
        type2: Int,
        type3: Int = 0xFF,
        ability: Int = 66,
        item: Int = 0,
        partySlot: Int = 0,
        battlerIndex: Int = 0,
        hp: Int = 82,
        maxHp: Int = 82,
        level: Int = 25,
        status1: Int = 0,
        atkStage: Int = 0,
        spaStage: Int = 0,
        defStage: Int = 0,
        spdStage: Int = 0,
        status: LiveBattlerStatus = LiveBattlerStatus.OBSERVED,
        encoding: LiveBattlerTypeEncoding = LiveBattlerTypeEncoding.VANILLA_GEN3,
        battlersCount: Int = 2,
        moves: List<Int> = listOf(53, 163, 0, 0),
        fieldStateObserved: Boolean = true,
        battleWeather: Int = 0,
        sideStatus: Int = 0,
        statuses3: Int = 0,
        attack: Int = 64,
        defense: Int = 50,
        speed: Int = 58,
        spAttack: Int = 76,
        spDefense: Int = 55
    ): LiveBattlerSnapshot {
        val raw = IntArray(LiveBattlerSnapshot.NATIVE_TUPLE_LEN)
        raw[0] = status.code
        raw[1] = battlerIndex
        raw[2] = partySlot
        raw[3] = battlersCount
        raw[4] = 0
        raw[5] = encoding.code
        raw[6] = species
        raw[7] = attack
        raw[8] = defense
        raw[9] = speed
        raw[10] = spAttack
        raw[11] = spDefense
        raw[12] = hp
        raw[13] = maxHp
        raw[14] = level
        raw[15] = item
        raw[16] = ability
        raw[17] = type1
        raw[18] = type2
        raw[19] = type3
        raw[20] = status1
        raw[21] = 0
        raw[22] = atkStage
        raw[23] = defStage
        raw[24] = 0
        raw[25] = spaStage
        raw[26] = spdStage
        raw[27] = 0
        raw[28] = 0
        raw[29] = 0x11223344
        raw[30] = 0x55667788
        raw[31] = moves.getOrElse(0) { 0 }
        raw[32] = moves.getOrElse(1) { 0 }
        raw[33] = moves.getOrElse(2) { 0 }
        raw[34] = moves.getOrElse(3) { 0 }
        raw[35] = if (fieldStateObserved) 1 else 0
        raw[36] = battleWeather
        raw[37] = 0
        raw[38] = sideStatus
        raw[39] = statuses3
        raw[40] = 0
        raw[41] = 0
        return LiveBattlerSnapshot.fromNativeArray(raw)
    }

    @Test
    fun `VANILLA_GEN3 type decoder decodes Gen III 0-based types and rejects Mystery Fairy and type3`() {
        val monoFire = vanillaSnap(species = 280, type1 = 10, type2 = 10)
        assertEquals(listOf(PokemonType.FIRE), monoFire.resolveTypes())

        val dualGrassPoison = vanillaSnap(species = 1, type1 = 12, type2 = 3)
        assertEquals(listOf(PokemonType.GRASS, PokemonType.POISON), dualGrassPoison.resolveTypes())

        val mystery = vanillaSnap(species = 280, type1 = 9, type2 = 9)
        assertNull("Mystery type (9) must fail closed", mystery.resolveTypes())

        val fairy = vanillaSnap(species = 35, type1 = 18, type2 = 18)
        assertNull("Gen VI+ Fairy/unmapped type (>= 18) must fail closed", fairy.resolveTypes())

        val unexpectedType3 = vanillaSnap(species = 280, type1 = 10, type2 = 10, type3 = 7)
        assertNull("Non-0xFF type3 sentinel must fail closed for VANILLA_GEN3", unexpectedType3.resolveTypes())
    }

    @Test
    fun `VanillaGen3CalcInputs maps 0 to 77 abilities and vanilla items while refusing Enigma Berry and OOB IDs`() {
        assertEquals("(other)", VanillaGen3CalcInputs.resolveAbilityName(0))
        assertEquals("Blaze", VanillaGen3CalcInputs.resolveAbilityName(66))
        assertEquals("Air Lock", VanillaGen3CalcInputs.resolveAbilityName(77))
        assertNull(VanillaGen3CalcInputs.resolveAbilityName(-1))
        assertNull(VanillaGen3CalcInputs.resolveAbilityName(78))

        assertTrue(VanillaGen3CalcInputs.isKnownItemId(0))
        assertNull(VanillaGen3CalcInputs.resolveItemName(0))
        assertEquals("Never-Melt Ice", VanillaGen3CalcInputs.resolveItemName(212))
        assertEquals("Charcoal", VanillaGen3CalcInputs.resolveItemName(215))
        assertFalse(VanillaGen3CalcInputs.isKnownItemId(175))
        assertNull(VanillaGen3CalcInputs.resolveItemName(175))
        assertFalse("Expansion-range ID 442 must fail closed", VanillaGen3CalcInputs.isKnownItemId(442))
        assertNull(VanillaGen3CalcInputs.resolveItemName(442))
        assertFalse(VanillaGen3CalcInputs.isKnownItemId(999))
        assertNull(VanillaGen3CalcInputs.resolveItemName(999))
    }

    @Test
    fun `all 5 retail Vanilla Gen III profiles resolve VERIFIED live Singles with weather screens rawStats and moves`() {
        val playerSnap = vanillaSnap(
            species = 280 /* Torchic internal (#255) */,
            type1 = 10 /* Fire */, type2 = 10,
            ability = 66 /* Blaze */, item = 215 /* Charcoal */,
            partySlot = 0, battlerIndex = 0,
            hp = 20, maxHp = 82, level = 25,
            spaStage = 2,
            moves = listOf(53 /* Flamethrower */, 163 /* Slash */, 0, 0),
            battleWeather = 0x0020 /* Sun */
        )
        val enemySnap = vanillaSnap(
            species = 143 /* Snorlax */,
            type1 = 0 /* Normal */, type2 = 0,
            ability = 47 /* Thick Fat */, item = 0,
            partySlot = 0, battlerIndex = 1,
            hp = 120, maxHp = 120, level = 30,
            battleWeather = 0x0020 /* Sun */,
            sideStatus = 0x0002 /* Light Screen */,
            attack = 85, defense = 55, speed = 28, spAttack = 55, spDefense = 92
        )

        val atkName = Gen3VanillaDataPack.getSpeciesByRomSpeciesId(playerSnap.species)!!.name
        val defName = Gen3VanillaDataPack.getSpeciesByRomSpeciesId(enemySnap.species)!!.name
        assertEquals("Torchic", atkName)
        assertEquals("Snorlax", defName)

        // Wild-battle defender resolution: observedOpponent=null, activeEnemySlot=null, liveEnemyBattler=OBSERVED
        val wildDefState = CalcParticipantPresenter.defender(
            observedOpponent = null,
            chosenSpecies = "Bulbasaur",
            enemyStages = StatStages(),
            activeEnemySlot = null,
            activeBattle = true,
            liveEnemyBattler = enemySnap,
            liveSpeciesNameOf = { Gen3VanillaDataPack.getSpeciesByRomSpeciesId(it)!!.name }
        )
        assertEquals(CalcInputOrigin.LIVE_READ, wildDefState.origin)
        assertEquals("Snorlax", wildDefState.species)

        val atkState = CalcParticipantPresenter.attacker(
            party = listOf(parsedMon(280)),
            selectedIndex = 0,
            speciesNameOf = { Gen3VanillaDataPack.getSpeciesByRomSpeciesId(it.species)!!.name },
            activeBattle = true,
            livePlayerBattler = playerSnap,
            liveSpeciesNameOf = { Gen3VanillaDataPack.getSpeciesByRomSpeciesId(it)!!.name }
        )
        assertEquals(CalcGameTypes.SINGLES, CalcTabScreenView.resolveFieldGameType(null, null, playerSnap, enemySnap))

        for (id in listOf("vanilla_emerald", "vanilla_firered", "vanilla_leafgreen", "vanilla_ruby", "vanilla_sapphire")) {
            val profile = bundledProfile(id)
            val outcome = CalcRequestBoundary.build(
                profile = profile,
                trust = exactTrust(profile),
                attacker = atkState,
                defender = wildDefState,
                move = CalcMoveInput("Flamethrower"),
                // Manual UI says Rain + Reflect, which live globals (Sun + Light Screen) must override.
                field = CalcFieldInput(
                    weather = "Rain",
                    gameType = CalcGameTypes.SINGLES,
                    defenderSide = SideConditions(isReflect = true)
                ),
                activeBattle = true,
                battlePresence = BattlePresence.OBSERVED,
                livePlayerBattler = playerSnap,
                liveEnemyBattler = enemySnap
            )
            assertTrue("$id live Singles should be Ready, got $outcome", outcome is CalcRequestOutcome.Ready)
            val ready = outcome as CalcRequestOutcome.Ready
            assertEquals(CalcRuleset.VANILLA_GEN3, ready.verdict.ruleset)
            assertEquals(
                "$id live Singles caps at ESTIMATED because player badge boosts are unread",
                CalcSupport.ESTIMATED,
                ready.verdict.support
            )
            assertTrue(CalcLimitation.VANILLA_LIVE_BADGE_BOOST_UNREAD in ready.verdict.limitations)
            assertEquals("Sun", ready.request.field.weather)
            assertEquals(SideConditions(isReflect = false, isLightScreen = true), ready.request.field.defenderSide)
            assertEquals("Blaze", ready.request.attacker.ability)
            assertEquals("Charcoal", ready.request.attacker.item)
            assertEquals("Thick Fat", ready.request.defender.ability)

            val json = JSONObject(buildCalcRequestJson(ready.request))
            assertFalse(json.has("typeSystem"))
            val atkJson = json.getJSONObject("attacker")
            assertEquals(82, atkJson.getJSONObject("rawStats").getInt("hp"))
            assertEquals(76, atkJson.getJSONObject("rawStats").getInt("spAttack"))
            assertEquals(listOf("Fire"), (0 until atkJson.getJSONObject("overrides").getJSONArray("types").length()).map {
                atkJson.getJSONObject("overrides").getJSONArray("types").getString(it)
            })
            val defJson = json.getJSONObject("defender")
            assertEquals(120, defJson.getJSONObject("rawStats").getInt("hp"))
            assertEquals(92, defJson.getJSONObject("rawStats").getInt("spDefense"))
            assertTrue(json.getJSONObject("field").getJSONObject("defenderSide").getBoolean("isLightScreen"))
            assertFalse(json.getJSONObject("field").getJSONObject("defenderSide").optBoolean("isReflect", false))
        }
    }

    @Test
    fun `Kaizo Legacy resolve ESTIMATED and unmodelled Vanilla ability downgrades to ESTIMATED`() {
        val playerSnap = vanillaSnap(
            species = 280, type1 = 10, type2 = 10, ability = 66 /* Blaze */,
            moves = listOf(53, 0, 0, 0)
        )
        val enemyPickup = vanillaSnap(
            species = 288 /* Zigzagoon */, type1 = 0, type2 = 0, ability = 53 /* Pickup */,
            battlerIndex = 1
        )
        val em = bundledProfile("vanilla_emerald")
        val emPickup = CalcRequestBoundary.build(
            profile = em, trust = exactTrust(em),
            attacker = CalcInputPreparation.fromLiveBattler(playerSnap, "Torchic"),
            defender = CalcInputPreparation.fromLiveBattler(enemyPickup, "Zigzagoon"),
            move = CalcMoveInput("Flamethrower"),
            field = CalcFieldInput(gameType = CalcGameTypes.SINGLES),
            activeBattle = true, battlePresence = BattlePresence.OBSERVED,
            livePlayerBattler = playerSnap, liveEnemyBattler = enemyPickup
        )
        assertTrue(emPickup is CalcRequestOutcome.Ready)
        val emReady = emPickup as CalcRequestOutcome.Ready
        assertEquals(CalcSupport.ESTIMATED, emReady.verdict.support)
        assertTrue(CalcLimitation.ABILITY_NOT_MODELLED in emReady.verdict.limitations)

        val enemyThickFat = vanillaSnap(species = 143, type1 = 0, type2 = 0, ability = 47, battlerIndex = 1)
        for (hackId in listOf("emerald_kaizo", "emerald_legacy")) {
            val hack = bundledProfile(hackId)
            val outcome = CalcRequestBoundary.build(
                profile = hack, trust = exactTrust(hack),
                attacker = CalcInputPreparation.fromLiveBattler(playerSnap, "Torchic"),
                defender = CalcInputPreparation.fromLiveBattler(enemyThickFat, "Snorlax"),
                move = CalcMoveInput("Flamethrower"),
                field = CalcFieldInput(gameType = CalcGameTypes.SINGLES),
                activeBattle = true, battlePresence = BattlePresence.OBSERVED,
                livePlayerBattler = playerSnap, liveEnemyBattler = enemyThickFat
            )
            assertTrue("$hackId live Singles should resolve Ready", outcome is CalcRequestOutcome.Ready)
            val ready = outcome as CalcRequestOutcome.Ready
            assertEquals(CalcSupport.ESTIMATED, ready.verdict.support)
            assertTrue(CalcLimitation.VANILLA_GEN3_HACK_ESTIMATED in ready.verdict.limitations)
        }
    }

    @Test
    fun `Vanilla Gen3 live Singles fails closed on Hail permanent weather volatiles missing move spoofing and ghost_grey`() {
        val em = bundledProfile("vanilla_emerald")
        val trust = exactTrust(em)
        val okP = vanillaSnap(species = 280, type1 = 10, type2 = 10, ability = 66, moves = listOf(53, 0, 0, 0))
        val okE = vanillaSnap(species = 143, type1 = 0, type2 = 0, ability = 47, battlerIndex = 1)

        fun buildWith(p: LiveBattlerSnapshot = okP, e: LiveBattlerSnapshot = okE, move: String = "Flamethrower") =
            CalcRequestBoundary.build(
                profile = em, trust = trust,
                attacker = CalcInputPreparation.fromLiveBattler(p, "Torchic"),
                defender = CalcInputPreparation.fromLiveBattler(e, "Snorlax"),
                move = CalcMoveInput(move),
                field = CalcFieldInput(gameType = CalcGameTypes.SINGLES),
                activeBattle = true, battlePresence = BattlePresence.OBSERVED,
                livePlayerBattler = p, liveEnemyBattler = e
            )

        // 1. Ordinary Rain (0x0001) & Sand (0x0008) work; Hail (0x0080), permanent (0x0004/0x0010/0x0040), downpour (0x0002), multi-bit (0x0021) refuse
        for (okWeather in listOf(0x0001, 0x0008, 0x0020)) {
            assertTrue("0x${okWeather.toString(16)} should authorize", buildWith(p = okP.copy(battleWeather = okWeather), e = okE.copy(battleWeather = okWeather)) is CalcRequestOutcome.Ready)
        }
        for (badWeather in listOf(0x0002, 0x0004, 0x0010, 0x0040, 0x0080, 0x0021)) {
            val res = buildWith(p = okP.copy(battleWeather = badWeather), e = okE.copy(battleWeather = badWeather))
            assertTrue("Weather 0x${badWeather.toString(16)} must refuse", res is CalcRequestOutcome.Refused)
            assertTrue(CalcLimitation.FIELD_CONDITION_NOT_MODELLED in (res as CalcRequestOutcome.Refused).verdict.blockingLimitations)
        }

        // 2. Non-screen gSideStatuses (Spikes 0x0010, Safeguard 0x0020) and non-zero gStatuses3 refuse
        val spikes = buildWith(e = okE.copy(sideStatus = 0x0010))
        assertTrue(spikes is CalcRequestOutcome.Refused)
        assertTrue(CalcLimitation.FIELD_CONDITION_NOT_MODELLED in (spikes as CalcRequestOutcome.Refused).verdict.blockingLimitations)

        val charged = buildWith(p = okP.copy(statuses3 = 0x0200))
        assertTrue(charged is CalcRequestOutcome.Refused)
        assertTrue(CalcLimitation.FIELD_CONDITION_NOT_MODELLED in (charged as CalcRequestOutcome.Refused).verdict.blockingLimitations)

        // 3. Move not in live moves[4] -> MOVE_NOT_IN_PINNED_DATA
        val missingMove = buildWith(move = "Tackle")
        assertTrue(missingMove is CalcRequestOutcome.Refused)
        assertTrue(CalcLimitation.MOVE_NOT_IN_PINNED_DATA in (missingMove as CalcRequestOutcome.Refused).verdict.blockingLimitations)

        // 4. Doubles AMBIGUOUS -> FIELD_CONDITION_NOT_MODELLED
        val doubles = buildWith(p = vanillaSnap(280, 10, 10, status = LiveBattlerStatus.AMBIGUOUS, battlersCount = 4))
        assertTrue(doubles is CalcRequestOutcome.Refused)
        assertTrue(CalcLimitation.FIELD_CONDITION_NOT_MODELLED in (doubles as CalcRequestOutcome.Refused).verdict.blockingLimitations)

        // 5. Spoofed rawStats & Enigma Berry & cross-family encoding -> fail closed
        val atkState = CalcInputPreparation.fromLiveBattler(okP, "Torchic")
        val spoofed = atkState.copy(unbound = atkState.unbound!!.copy(stats = CalcRawStats(999, 50, 58, 76, 55)))
        val spoofRes = CalcRequestBoundary.build(
            profile = em, trust = trust, attacker = spoofed,
            defender = CalcInputPreparation.fromLiveBattler(okE, "Snorlax"),
            move = CalcMoveInput("Flamethrower"), field = CalcFieldInput(gameType = CalcGameTypes.SINGLES),
            activeBattle = true, battlePresence = BattlePresence.OBSERVED,
            livePlayerBattler = okP, liveEnemyBattler = okE
        )
        assertTrue(spoofRes is CalcRequestOutcome.Refused)
        assertTrue(CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN in (spoofRes as CalcRequestOutcome.Refused).verdict.blockingLimitations)

        val enigma = buildWith(p = okP.copy(item = 175))
        assertTrue(enigma is CalcRequestOutcome.Refused)

        val expansionItem = buildWith(p = okP.copy(item = 442))
        assertTrue("Expansion-domain item ID 442 must refuse", expansionItem is CalcRequestOutcome.Refused)
        assertTrue(CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN in (expansionItem as CalcRequestOutcome.Refused).verdict.blockingLimitations)

        val upperLegacy = CalcRequestBoundary.build(
            profile = bundledProfile("emerald_legacy"),
            trust = exactTrust(bundledProfile("emerald_legacy")),
            attacker = CalcInputPreparation.fromLiveBattler(okP, "TORCHIC"),
            defender = CalcInputPreparation.fromLiveBattler(okE.copy(species = 288), "ZIGZAGOON"),
            move = CalcMoveInput("Flamethrower"),
            field = CalcFieldInput(gameType = CalcGameTypes.SINGLES),
            activeBattle = true, battlePresence = BattlePresence.OBSERVED,
            livePlayerBattler = okP, liveEnemyBattler = okE.copy(species = 288)
        )
        assertTrue("Uppercase ROM species names should canonicalize cleanly", upperLegacy is CalcRequestOutcome.Ready)
        val upperReady = upperLegacy as CalcRequestOutcome.Ready
        assertEquals("Torchic", upperReady.request.attacker.species)
        assertEquals("Zigzagoon", upperReady.request.defender.species)

        val spoofSpecies = CalcRequestBoundary.build(
            profile = em, trust = trust,
            attacker = CalcInputPreparation.fromLiveBattler(okP, "Mewtwo"),
            defender = CalcInputPreparation.fromLiveBattler(okE, "Snorlax"),
            move = CalcMoveInput("Flamethrower"), field = CalcFieldInput(gameType = CalcGameTypes.SINGLES),
            activeBattle = true, battlePresence = BattlePresence.OBSERVED,
            livePlayerBattler = okP, liveEnemyBattler = okE
        )
        assertTrue("Species name mismatch must refuse", spoofSpecies is CalcRequestOutcome.Refused)
        assertTrue(CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN in (spoofSpecies as CalcRequestOutcome.Refused).verdict.blockingLimitations)

        // 5b. Unread status2 / stateful chain-counter moves refuse
        for ((moveId, moveName) in listOf(205 to "Rollout", 210 to "Fury Cutter", 255 to "Spit Up", 301 to "Ice Ball")) {
            val stateful = buildWith(p = okP.copy(moves = listOf(moveId, 0, 0, 0)), move = moveName)
            assertTrue("Stateful unread-status2 move $moveName must refuse", stateful is CalcRequestOutcome.Refused)
            assertTrue(
                CalcLimitation.FIELD_CONDITION_NOT_MODELLED in
                    (stateful as CalcRequestOutcome.Refused).verdict.blockingLimitations
            )
        }

        val wrongFamily = buildWith(p = okP.copy(typeEncoding = LiveBattlerTypeEncoding.CFRU))
        assertTrue(wrongFamily is CalcRequestOutcome.Refused)

        // 6. ghost_grey remains UNSUPPORTED
        val ghost = bundledProfile("ghost_grey")
        val ghostRes = CalcRequestBoundary.build(
            profile = ghost, trust = exactTrust(ghost),
            attacker = CalcInputPreparation.fromLiveBattler(okP, "Torchic"),
            defender = CalcInputPreparation.fromLiveBattler(okE, "Snorlax"),
            move = CalcMoveInput("Flamethrower"), field = CalcFieldInput(gameType = CalcGameTypes.SINGLES),
            activeBattle = true, battlePresence = BattlePresence.OBSERVED,
            livePlayerBattler = okP, liveEnemyBattler = okE
        )
        assertTrue(ghostRes is CalcRequestOutcome.Refused)
    }

    @Test
    fun `vanilla live reads without live snapshots fall through to legacy path cleanly`() {
        val em = bundledProfile("vanilla_emerald")
        val prepared = CalcInputPreparation.prepare(
            attacker = CalcParticipantState(
                species = "Torchic",
                level = 25,
                nature = "Hardy",
                ability = "Blaze",
                boosts = CalcParticipantState.NONE,
                ivs = StatBlock(31, 31, 31, 31, 31, 31),
                evs = StatBlock(),
                curHP = 82,
                origin = CalcInputOrigin.LIVE_READ,
                unknownFields = emptyList()
            ),
            defender = CalcParticipantState(
                species = "Snorlax",
                level = 30,
                nature = "Hardy",
                ability = "Thick Fat",
                boosts = CalcParticipantState.NONE,
                ivs = StatBlock(31, 31, 31, 31, 31, 31),
                evs = StatBlock(),
                curHP = 120
            ),
            move = CalcMoveInput("Flamethrower"),
            field = CalcFieldInput(gameType = CalcGameTypes.SINGLES)
        )

        val trusted = CalcRequestBoundary.build(
            profile = em,
            trust = exactTrust(em),
            request = prepared.request,
            inputsFromLiveRead = true
        )
        assertTrue("Trusted live read without snapshots should pass legacy path", trusted is CalcRequestOutcome.Ready)
        assertEquals(CalcSupport.VERIFIED, (trusted as CalcRequestOutcome.Ready).verdict.support)

        val untrusted = CalcRequestBoundary.build(
            profile = em,
            trust = null,
            request = prepared.request,
            inputsFromLiveRead = true
        )
        assertTrue("Untrusted live read without snapshots must refuse", untrusted is CalcRequestOutcome.Refused)
        assertTrue(
            CalcLimitation.LIVE_INPUTS_NOT_VERIFIED in
                (untrusted as CalcRequestOutcome.Refused).verdict.blockingLimitations
        )

        val outOfBattleUntrusted = CalcRequestBoundary.build(
            profile = em,
            trust = null,
            request = prepared.request,
            inputsFromLiveRead = true,
            activeBattle = false,
            battlePresence = BattlePresence.NOT_OBSERVED
        )
        assertTrue("NOT_OBSERVED untrusted live read must NOT fail open", outOfBattleUntrusted is CalcRequestOutcome.Refused)
        assertTrue(
            CalcLimitation.LIVE_INPUTS_NOT_VERIFIED in
                (outOfBattleUntrusted as CalcRequestOutcome.Refused).verdict.blockingLimitations
        )
    }
}
