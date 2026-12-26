package com.dualdex.calculator

import com.dualdex.battle.BattlePresence
import com.dualdex.companion.ui.CalcTabScreenView
import com.dualdex.pokemon.GameDataPackRegistry
import com.dualdex.pokemon.LiveBattlerSnapshot
import com.dualdex.pokemon.LiveBattlerStatus
import com.dualdex.pokemon.LiveBattlerTypeEncoding
import com.dualdex.pokemon.MoveCategory
import com.dualdex.pokemon.MoveInfo
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.pokemon.PokemonType
import com.dualdex.pokemon.RuntimeItemEntry
import com.dualdex.pokemon.RuntimeRomDataPack
import com.dualdex.pokemon.SpeciesInfo
import com.dualdex.romhack.ProfileLoader
import com.dualdex.romhack.RomCompatibility
import com.dualdex.romhack.RomHackProfile
import com.dualdex.romhack.RuntimeRomTrust
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LiveBattleCalcWiringTest {

    private fun bundledProfile(id: String): RomHackProfile {
        val file = generateSequence(File(System.getProperty("user.dir"))) { it.parentFile }
            .map { File(it, "app/src/main/assets/profiles/$id.json") }
            .first { it.isFile }
        return ProfileLoader.parseProfile(file.readText())
    }

    private fun exactTrust(profile: RomHackProfile): RuntimeRomTrust {
        val hash = profile.sha256Hashes.first()
        return RuntimeRomTrust.from(RomCompatibility.verified(profile, hash), hash)
    }

    private fun parsedMon(species: Int, level: Int = 50, heldItem: Int = 0): ParsedPokemon = ParsedPokemon(
        isValid = true,
        isEmpty = false,
        pid = 0x11223344L,
        tid = 12345,
        sid = 54321,
        nickname = "Mon",
        otName = "Red",
        species = species,
        heldItem = heldItem,
        level = level,
        nature = 0,
        natureName = "Hardy",
        isShiny = false,
        abilitySlot = 0,
        isEgg = false,
        friendship = 70,
        experience = 100000L,
        hpIv = 31, attackIv = 31, defenseIv = 31, speedIv = 31, spAttackIv = 31, spDefenseIv = 31,
        hpEv = 0, attackEv = 0, defenseEv = 0, speedEv = 0, spAttackEv = 0, spDefenseEv = 0,
        moves = intArrayOf(53, 0, 0, 0),
        pp = intArrayOf(15, 0, 0, 0),
        currentHp = 150,
        maxHp = 150,
        attack = 120,
        defense = 95,
        speed = 118,
        spAttack = 130,
        spDefense = 100,
        statusCondition = 0L
    )

    private fun liveSnap(
        encoding: LiveBattlerTypeEncoding,
        species: Int,
        type1: Int,
        type2: Int,
        type3: Int,
        ability: Int = 0,
        item: Int = 0,
        partySlot: Int = 0,
        battlerIndex: Int = 0,
        hp: Int = 140,
        maxHp: Int = 160,
        level: Int = 50,
        status1: Int = 0,
        atkStage: Int = 0,
        spaStage: Int = 0,
        defStage: Int = 0,
        spdStage: Int = 0,
        status: LiveBattlerStatus = LiveBattlerStatus.OBSERVED,
        battlersCount: Int = 2,
        moves: List<Int> = listOf(53, 163, 0, 0),
        fieldStateObserved: Boolean = true,
        battleWeather: Int = 0,
        fieldStatuses: Int = 0,
        sideStatus: Int = 0,
        statuses3: Int = 0,
        statuses4: Int = 0,
        extraBattleFlags: Int = 0
    ): LiveBattlerSnapshot {
        val raw = IntArray(LiveBattlerSnapshot.NATIVE_TUPLE_LEN)
        raw[0] = status.code
        raw[1] = battlerIndex
        raw[2] = partySlot
        raw[3] = battlersCount
        raw[4] = 0
        raw[5] = encoding.code
        raw[6] = species
        raw[7] = 120
        raw[8] = 95
        raw[9] = 118
        raw[10] = 130
        raw[11] = 100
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
        raw[37] = fieldStatuses
        raw[38] = sideStatus
        raw[39] = statuses3
        raw[40] = statuses4
        raw[41] = extraBattleFlags
        return LiveBattlerSnapshot.fromNativeArray(raw)
    }

    @Test
    fun `native tuple decoder maps all three family type tables and fails closed on third type or unmodelled types`() {
        val cfruFairy = liveSnap(LiveBattlerTypeEncoding.CFRU, 6, type1 = 10, type2 = 23, type3 = 20)
        assertEquals(listOf(PokemonType.FIRE, PokemonType.FAIRY), cfruFairy.resolveTypes())

        val cfruThirdType = liveSnap(LiveBattlerTypeEncoding.CFRU, 6, type1 = 10, type2 = 2, type3 = 7)
        assertNull("CFRU active 3rd type (Trick-or-Treat) must fail closed", cfruThirdType.resolveTypes())

        val cfruAether = liveSnap(LiveBattlerTypeEncoding.CFRU, 6, type1 = 9, type2 = 9, type3 = 20)
        assertNull("CFRU Mystery/Odyssey Aether type must fail closed", cfruAether.resolveTypes())

        val expMono = liveSnap(LiveBattlerTypeEncoding.EXPANSION_1BASED, 4, type1 = 11, type2 = 11, type3 = 10)
        assertEquals(listOf(PokemonType.FIRE), expMono.resolveTypes())

        val expStellar = liveSnap(LiveBattlerTypeEncoding.EXPANSION_1BASED, 4, type1 = 20, type2 = 20, type3 = 10)
        assertNull("Expansion Stellar type must fail closed", expStellar.resolveTypes())

        val expThirdType = liveSnap(LiveBattlerTypeEncoding.EXPANSION_1BASED, 4, type1 = 11, type2 = 11, type3 = 8)
        assertNull("Expansion active 3rd type must fail closed", expThirdType.resolveTypes())

        val roweGrass = liveSnap(LiveBattlerTypeEncoding.ROWE_0BASED, 6, type1 = 12, type2 = 18, type3 = 9)
        assertEquals(listOf(PokemonType.GRASS, PokemonType.FAIRY), roweGrass.resolveTypes())

        val roweThirdType = liveSnap(LiveBattlerTypeEncoding.ROWE_0BASED, 6, type1 = 12, type2 = 12, type3 = 7)
        assertNull("R.O.W.E. active 3rd type must fail closed", roweThirdType.resolveTypes())

        val ambiguous = liveSnap(
            LiveBattlerTypeEncoding.CFRU, 6, type1 = 10, type2 = 2, type3 = 20,
            status = LiveBattlerStatus.AMBIGUOUS, battlersCount = 4
        )
        assertEquals(LiveBattlerStatus.AMBIGUOUS, ambiguous.status)
        assertEquals(4, ambiguous.battlersCount)
        assertNull(ambiguous.resolveTypes())
        assertNull(ambiguous.toBoostStatBlock())
    }

    @Test
    fun `Unbound live Singles battle resolves Ready with live ability item boosts and burn`() {
        val profile = bundledProfile("unbound")
        val trust = exactTrust(profile)
        val playerSnap = liveSnap(
            encoding = LiveBattlerTypeEncoding.CFRU,
            species = 6, type1 = 10, type2 = 2, type3 = 20,
            ability = 66 /* Blaze */, item = 176 /* Choice Band */,
            partySlot = 1, battlerIndex = 0, hp = 40, maxHp = 160,
            status1 = 0x10 /* Burn */, atkStage = 2
        )
        val enemySnap = liveSnap(
            encoding = LiveBattlerTypeEncoding.CFRU,
            species = 9, type1 = 11, type2 = 11, type3 = 20,
            ability = 47 /* Thick Fat */, item = 494 /* Assault Vest */,
            partySlot = 0, battlerIndex = 1, hp = 155, maxHp = 155
        )
        val party = listOf(parsedMon(25), parsedMon(6))
        val attacker = CalcParticipantPresenter.attacker(
            party = party, selectedIndex = 1, speciesNameOf = { "Charizard" },
            activeBattle = true, livePlayerBattler = playerSnap
        )
        val defender = CalcParticipantPresenter.defender(
            observedOpponent = parsedMon(9), chosenSpecies = "Blastoise",
            activeEnemySlot = 0, activeBattle = true, liveEnemyBattler = enemySnap
        )
        val gameType = CalcTabScreenView.resolveFieldGameType(null, null, playerSnap, enemySnap)
        assertEquals(CalcGameTypes.SINGLES, gameType)

        val outcome = CalcRequestBoundary.build(
            profile = profile,
            trust = trust,
            attacker = attacker,
            defender = defender,
            move = CalcMoveInput("Flamethrower"),
            field = CalcFieldInput(gameType = gameType),
            activeBattle = true,
            battlePresence = BattlePresence.OBSERVED,
            livePlayerBattler = playerSnap,
            liveEnemyBattler = enemySnap
        )
        assertTrue("Expected Ready for Unbound live Singles, got $outcome", outcome is CalcRequestOutcome.Ready)
        val ready = outcome as CalcRequestOutcome.Ready
        assertEquals(CalcRuleset.UNBOUND_CFRU, ready.verdict.ruleset)
        assertEquals(CalcSupport.ESTIMATED, ready.verdict.support)
        val unboundJson = JSONObject(buildCalcRequestJson(ready.request)).getJSONObject("unbound")
        assertEquals(66, unboundJson.getInt("attacker_ability"))
        assertEquals(47, unboundJson.getInt("defender_ability"))
        assertEquals(29, unboundJson.getInt("attacker_hold_effect"))
        assertEquals(70, unboundJson.getInt("defender_hold_effect"))
        assertEquals(8, unboundJson.getInt("attack_stage"))
        assertEquals(16, unboundJson.getInt("attacker_status"))
        assertEquals(1, unboundJson.getInt("attacker_pinch_active"))
    }

    @Test
    fun `Unbound live status words must be exactly one condition`() {
        val profile = bundledProfile("unbound")
        fun snap(status1: Int, player: Boolean) = if (player) {
            liveSnap(LiveBattlerTypeEncoding.CFRU, 6, 10, 2, 20, partySlot = 1, status1 = status1)
        } else {
            liveSnap(LiveBattlerTypeEncoding.CFRU, 9, 11, 11, 20, battlerIndex = 1, status1 = status1)
        }
        fun build(
            player: LiveBattlerSnapshot,
            enemy: LiveBattlerSnapshot,
            change: (CalcParticipantState) -> CalcParticipantState = { it }
        ) = CalcRequestBoundary.build(
            profile = profile, trust = exactTrust(profile),
            attacker = change(CalcInputPreparation.fromLiveBattler(player, "Charizard")),
            defender = CalcInputPreparation.fromLiveBattler(enemy, "Blastoise"),
            move = CalcMoveInput("Flamethrower"), field = CalcFieldInput(gameType = CalcGameTypes.SINGLES),
            activeBattle = true, battlePresence = BattlePresence.OBSERVED,
            livePlayerBattler = player, liveEnemyBattler = enemy
        )
        fun assertRefused(word: Int, outcome: CalcRequestOutcome) {
            val label = "status1 0x${word.toString(16)}"
            assertTrue("$label must refuse, got $outcome", outcome is CalcRequestOutcome.Refused)
            assertTrue(
                label, CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN in
                    (outcome as CalcRequestOutcome.Refused).verdict.blockingLimitations
            )
        }

        for ((word, operand) in listOf(0 to 0, 0x08 to 8, 0x10 to 16, 0x20 to 32, 0x40 to 64, 0x80 to 128, 0x380 to 128)) {
            val outcome = build(snap(word, player = true), snap(0, player = false))
            assertTrue("status1 $word, got $outcome", outcome is CalcRequestOutcome.Ready)
            val json = JSONObject(buildCalcRequestJson((outcome as CalcRequestOutcome.Ready).request))
            assertEquals(operand, json.getJSONObject("unbound").getInt("attacker_status"))
        }
        // Poison+burn, poison+Frostbite, Toxic+burn, unknown bit with poison, stray Toxic counter, sign bit.
        for (word in listOf(0x18, 0x28, 0x90, 0x1008, 0x300, 0x0B, 0x80000008.toInt())) {
            val player = snap(word, player = true)
            assertRefused(word, build(player, snap(0, player = false)))
            assertRefused(word, build(snap(0, player = true), snap(word, player = false)))
            // Renaming the condition or hiding the unknown field cannot bypass the raw word.
            for (name in listOf("psn", "tox", null, CalcInputPreparation.UNKNOWN_STATUS)) {
                assertRefused(word, build(player, snap(0, player = false)) {
                    it.copy(status = name, unknownFields = emptyList())
                })
            }
        }
    }

    @Test
    fun `Radical Red and Odyssey live Singles battles resolve Ready and Odyssey Aether refuses`() {
        // Radical Red v4.10
        val rr = bundledProfile("radical_red")
        val rrPlayer = liveSnap(
            LiveBattlerTypeEncoding.CFRU, species = 6, type1 = 10, type2 = 2, type3 = 20,
            ability = 66 /* Blaze */, item = 186 /* Choice Band */, partySlot = 0, hp = 50, maxHp = 160
        )
        val rrEnemy = liveSnap(
            LiveBattlerTypeEncoding.CFRU, species = 9, type1 = 11, type2 = 11, type3 = 20,
            ability = 47 /* Thick Fat */, item = 711 /* Assault Vest */, partySlot = 0, battlerIndex = 1
        )
        val rrOutcome = CalcRequestBoundary.build(
            profile = rr,
            trust = exactTrust(rr),
            attacker = CalcInputPreparation.fromLiveBattler(rrPlayer, "Charizard"),
            defender = CalcInputPreparation.fromLiveBattler(rrEnemy, "Blastoise"),
            move = CalcMoveInput("Flamethrower"),
            field = CalcFieldInput(gameType = CalcGameTypes.SINGLES),
            activeBattle = true,
            battlePresence = BattlePresence.OBSERVED,
            livePlayerBattler = rrPlayer,
            liveEnemyBattler = rrEnemy
        )
        assertTrue("Expected Ready for Radical Red live Singles, got $rrOutcome", rrOutcome is CalcRequestOutcome.Ready)
        assertEquals(CalcRuleset.CFRU_TIER_B, (rrOutcome as CalcRequestOutcome.Ready).verdict.ruleset)
        assertEquals(CalcSupport.ESTIMATED, rrOutcome.verdict.support)

        // Pokémon Odyssey v4.1 (ordinary Fire vs Water succeeds; Aether type fails closed)
        val odyssey = bundledProfile("pokemon_odyssey")
        val odPlayer = liveSnap(
            LiveBattlerTypeEncoding.CFRU, species = 6, type1 = 10, type2 = 2, type3 = 20,
            ability = 66 /* Blaze */, item = 226 /* Choice Specs */, partySlot = 0, hp = 140, maxHp = 160
        )
        val odEnemy = liveSnap(
            LiveBattlerTypeEncoding.CFRU, species = 9, type1 = 11, type2 = 11, type3 = 20,
            ability = 47 /* Thick Fat */, item = 0, partySlot = 0, battlerIndex = 1
        )
        val odReady = CalcRequestBoundary.build(
            profile = odyssey,
            trust = exactTrust(odyssey),
            attacker = CalcInputPreparation.fromLiveBattler(odPlayer, "Charizard"),
            defender = CalcInputPreparation.fromLiveBattler(odEnemy, "Blastoise"),
            move = CalcMoveInput("Flamethrower"),
            field = CalcFieldInput(gameType = CalcGameTypes.SINGLES),
            activeBattle = true,
            battlePresence = BattlePresence.OBSERVED,
            livePlayerBattler = odPlayer,
            liveEnemyBattler = odEnemy
        )
        assertTrue("Expected Ready for Odyssey live Singles, got $odReady", odReady is CalcRequestOutcome.Ready)

        val odAetherEnemy = liveSnap(
            LiveBattlerTypeEncoding.CFRU, species = 9, type1 = 9 /* Aether/Mystery */, type2 = 9, type3 = 20,
            ability = 47, item = 0, partySlot = 0, battlerIndex = 1
        )
        val odAetherRefused = CalcRequestBoundary.build(
            profile = odyssey,
            trust = exactTrust(odyssey),
            attacker = CalcInputPreparation.fromLiveBattler(odPlayer, "Charizard"),
            defender = CalcInputPreparation.fromLiveBattler(odAetherEnemy, "Blastoise"),
            move = CalcMoveInput("Flamethrower"),
            field = CalcFieldInput(gameType = CalcGameTypes.SINGLES),
            activeBattle = true,
            battlePresence = BattlePresence.OBSERVED,
            livePlayerBattler = odPlayer,
            liveEnemyBattler = odAetherEnemy
        )
        assertTrue("Odyssey Aether type must fail closed", odAetherRefused is CalcRequestOutcome.Refused)
        assertTrue(
            CalcLimitation.UNREPRESENTABLE_TYPE_NOT_MODELLED in
                (odAetherRefused as CalcRequestOutcome.Refused).verdict.blockingLimitations
        )
    }

    @Test
    fun `GS Chronicles live Singles resolves Ready with CFRU field rebinding and fails closed on unmodelled state`() {
        val gsc = bundledProfile("gs_chronicles")
        val trust = exactTrust(gsc)
        val gscPlayer = liveSnap(
            LiveBattlerTypeEncoding.CFRU, species = 6, type1 = 10, type2 = 2, type3 = 20,
            ability = 66 /* Blaze */, item = 577 /* Muscle Band */, partySlot = 0, hp = 140, maxHp = 160,
            moves = listOf(53, 163, 0, 0),
            battleWeather = 0x0020 /* Sun */,
            statuses3 = 0x00080000 /* STATUS3_SWITCH_IN_ABILITY_DONE */
        )
        val gscEnemy = liveSnap(
            LiveBattlerTypeEncoding.CFRU, species = 9, type1 = 11, type2 = 11, type3 = 20,
            ability = 47 /* Thick Fat */, item = 231 /* Assault Vest */, partySlot = 0, battlerIndex = 1,
            moves = listOf(56, 0, 0, 0),
            battleWeather = 0x0020 /* Sun */,
            sideStatus = 0x0002 /* Light Screen */,
            statuses3 = 0x00080000
        )
        val gscReady = CalcRequestBoundary.build(
            profile = gsc,
            trust = trust,
            attacker = CalcInputPreparation.fromLiveBattler(gscPlayer, "Charizard"),
            defender = CalcInputPreparation.fromLiveBattler(gscEnemy, "Blastoise"),
            move = CalcMoveInput("Flamethrower"),
            field = CalcFieldInput(weather = "Rain", gameType = CalcGameTypes.SINGLES),
            activeBattle = true,
            battlePresence = BattlePresence.OBSERVED,
            livePlayerBattler = gscPlayer,
            liveEnemyBattler = gscEnemy
        )
        assertTrue("Expected Ready for GS Chronicles live Singles, got $gscReady", gscReady is CalcRequestOutcome.Ready)
        val ready = gscReady as CalcRequestOutcome.Ready
        assertEquals(CalcRuleset.CFRU_TIER_B, ready.verdict.ruleset)
        assertEquals(CalcSupport.ESTIMATED, ready.verdict.support)
        val gscJson = JSONObject(buildCalcRequestJson(ready.request)).getJSONObject("unbound")
        assertEquals(32 /* Sun */, gscJson.getInt("weather"))
        assertEquals(2 /* Light Screen */, gscJson.getInt("screens"))
        assertEquals(66, gscJson.getInt("attacker_ability"))
        assertEquals(47, gscJson.getInt("defender_ability"))
        assertEquals(112 /* Muscle Band */, gscJson.getInt("attacker_hold_effect"))
        assertEquals(70 /* Assault Vest */, gscJson.getInt("defender_hold_effect"))

        // Absent move in moves[4] fails closed.
        val missingMove = CalcRequestBoundary.build(
            profile = gsc,
            trust = trust,
            attacker = CalcInputPreparation.fromLiveBattler(gscPlayer, "Charizard"),
            defender = CalcInputPreparation.fromLiveBattler(gscEnemy, "Blastoise"),
            move = CalcMoveInput("Thunderbolt"),
            field = CalcFieldInput(gameType = CalcGameTypes.SINGLES),
            activeBattle = true,
            battlePresence = BattlePresence.OBSERVED,
            livePlayerBattler = gscPlayer,
            liveEnemyBattler = gscEnemy
        )
        assertTrue("GSC move absent from live moves[4] must fail closed", missingMove is CalcRequestOutcome.Refused)
        assertTrue(
            CalcLimitation.MOVE_NOT_IN_PINNED_DATA in
                (missingMove as CalcRequestOutcome.Refused).verdict.blockingLimitations
        )

        // Active CFRU Dynamax/gNewBS flag fails closed with FIELD_CONDITION_NOT_MODELLED.
        val gscDynamaxPlayer = liveSnap(
            LiveBattlerTypeEncoding.CFRU, species = 6, type1 = 10, type2 = 2, type3 = 20,
            ability = 66, item = 577, partySlot = 0, moves = listOf(53, 163, 0, 0),
            statuses3 = 0x00080000, extraBattleFlags = 0x02
        )
        val gscClearEnemy = liveSnap(
            LiveBattlerTypeEncoding.CFRU, species = 9, type1 = 11, type2 = 11, type3 = 20,
            ability = 47, item = 0, partySlot = 0, battlerIndex = 1, moves = listOf(56, 0, 0, 0),
            statuses3 = 0x00080000
        )
        val gscDmaxRefused = CalcRequestBoundary.build(
            profile = gsc,
            trust = trust,
            attacker = CalcInputPreparation.fromLiveBattler(gscDynamaxPlayer, "Charizard"),
            defender = CalcInputPreparation.fromLiveBattler(gscClearEnemy, "Blastoise"),
            move = CalcMoveInput("Flamethrower"),
            field = CalcFieldInput(gameType = CalcGameTypes.SINGLES),
            activeBattle = true,
            battlePresence = BattlePresence.OBSERVED,
            livePlayerBattler = gscDynamaxPlayer,
            liveEnemyBattler = gscClearEnemy
        )
        assertTrue("GSC Dynamax extraBattleFlags must fail closed", gscDmaxRefused is CalcRequestOutcome.Refused)
        assertTrue(
            CalcLimitation.FIELD_CONDITION_NOT_MODELLED in
                (gscDmaxRefused as CalcRequestOutcome.Refused).verdict.blockingLimitations
        )

        // Vanilla-holdEffect item Charcoal (215) fails closed on GSC.
        val gscCharcoalPlayer = liveSnap(
            LiveBattlerTypeEncoding.CFRU, species = 6, type1 = 10, type2 = 2, type3 = 20,
            ability = 66, item = 215 /* Charcoal */, partySlot = 0, moves = listOf(53, 163, 0, 0),
            statuses3 = 0x00080000
        )
        val gscCharcoalRefused = CalcRequestBoundary.build(
            profile = gsc,
            trust = trust,
            attacker = CalcInputPreparation.fromLiveBattler(gscCharcoalPlayer, "Charizard"),
            defender = CalcInputPreparation.fromLiveBattler(gscClearEnemy, "Blastoise"),
            move = CalcMoveInput("Flamethrower"),
            field = CalcFieldInput(gameType = CalcGameTypes.SINGLES),
            activeBattle = true,
            battlePresence = BattlePresence.OBSERVED,
            livePlayerBattler = gscCharcoalPlayer,
            liveEnemyBattler = gscClearEnemy
        )
        assertTrue("GSC vanilla holdEffect Charcoal (215) must fail closed", gscCharcoalRefused is CalcRequestOutcome.Refused)
        assertTrue(
            CalcLimitation.TIER_B_MODIFIER_NOT_MODELLED in
                (gscCharcoalRefused as CalcRequestOutcome.Refused).verdict.blockingLimitations
        )
    }

    @Test
    fun `Expansion Trio and ROWE live Singles resolve Ready and Lazarus ability 47 fails closed`() {
        for (id in listOf("emerald_imperium", "emerald_seaglass", "pokemon_lazarus")) {
            val profile = bundledProfile(id)
            val playerSnap = liveSnap(
                LiveBattlerTypeEncoding.EXPANSION_1BASED,
                species = 6, type1 = 11 /* Fire */, type2 = 3 /* Flying */, type3 = 10 /* Mystery */,
                ability = 66 /* Blaze */, item = 0, partySlot = 0, hp = 140, maxHp = 160, spaStage = 1
            )
            val enemySnap = liveSnap(
                LiveBattlerTypeEncoding.EXPANSION_1BASED,
                species = 9, type1 = 12 /* Water */, type2 = 12, type3 = 10,
                ability = 67 /* Torrent */, item = 0, partySlot = 0, battlerIndex = 1
            )
            val outcome = CalcRequestBoundary.build(
                profile = profile,
                trust = exactTrust(profile),
                attacker = CalcInputPreparation.fromLiveBattler(playerSnap, "Charizard"),
                defender = CalcInputPreparation.fromLiveBattler(enemySnap, "Blastoise"),
                move = CalcMoveInput("Flamethrower"),
                field = CalcFieldInput(gameType = CalcGameTypes.SINGLES),
                activeBattle = true,
                battlePresence = BattlePresence.OBSERVED,
                livePlayerBattler = playerSnap,
                liveEnemyBattler = enemySnap
            )
            assertTrue("Expected Ready for $id live Singles, got $outcome", outcome is CalcRequestOutcome.Ready)
            val ready = outcome as CalcRequestOutcome.Ready
            assertEquals(CalcRuleset.EXPANSION_TIER_B, ready.verdict.ruleset)
            val expJson = JSONObject(buildCalcRequestJson(ready.request)).getJSONObject("expansion")
            assertEquals("Blaze", expJson.getString("attackerAbility"))
            assertEquals("Torrent", expJson.getString("defenderAbility"))
            assertEquals(1, expJson.getInt("spAttackStage"))

            // Ability ID 47 = Thick Fat on Imperium/Seaglass, custom "Thick Layers" on Lazarus 2.0.
            val enemyAbility47 = liveSnap(
                LiveBattlerTypeEncoding.EXPANSION_1BASED,
                species = 9, type1 = 12, type2 = 12, type3 = 10,
                ability = 47, item = 0, partySlot = 0, battlerIndex = 1
            )
            val ab47Outcome = CalcRequestBoundary.build(
                profile = profile,
                trust = exactTrust(profile),
                attacker = CalcInputPreparation.fromLiveBattler(playerSnap, "Charizard"),
                defender = CalcInputPreparation.fromLiveBattler(enemyAbility47, "Blastoise"),
                move = CalcMoveInput("Flamethrower"),
                field = CalcFieldInput(gameType = CalcGameTypes.SINGLES),
                activeBattle = true,
                battlePresence = BattlePresence.OBSERVED,
                livePlayerBattler = playerSnap,
                liveEnemyBattler = enemyAbility47
            )
            if (id == "pokemon_lazarus") {
                assertTrue("Lazarus ability 47 (Thick Layers) must fail closed", ab47Outcome is CalcRequestOutcome.Refused)
                assertTrue(
                    CalcLimitation.TIER_B_MODIFIER_NOT_MODELLED in
                        (ab47Outcome as CalcRequestOutcome.Refused).verdict.blockingLimitations
                )
            } else {
                assertTrue("$id ability 47 (Thick Fat) must succeed", ab47Outcome is CalcRequestOutcome.Ready)
                val ab47Json = JSONObject(buildCalcRequestJson((ab47Outcome as CalcRequestOutcome.Ready).request))
                    .getJSONObject("expansion")
                assertEquals("Thick Fat", ab47Json.getString("defenderAbility"))
            }
        }

        // R.O.W.E. v2.1.9.1 (0-based types + Tough Claws + Thick Fat)
        val rowe = bundledProfile("rowe")
        val rowePlayer = liveSnap(
            LiveBattlerTypeEncoding.ROWE_0BASED,
            species = 6, type1 = 10 /* Fire */, type2 = 2 /* Flying */, type3 = 9 /* Mystery */,
            ability = 181 /* Tough Claws */, item = 0, partySlot = 0
        )
        val roweEnemy = liveSnap(
            LiveBattlerTypeEncoding.ROWE_0BASED,
            species = 9, type1 = 11 /* Water */, type2 = 11, type3 = 9,
            ability = 47 /* Thick Fat */, item = 0, partySlot = 0, battlerIndex = 1
        )
        val roweOutcome = CalcRequestBoundary.build(
            profile = rowe,
            trust = exactTrust(rowe),
            attacker = CalcInputPreparation.fromLiveBattler(rowePlayer, "Charizard"),
            defender = CalcInputPreparation.fromLiveBattler(roweEnemy, "Blastoise"),
            move = CalcMoveInput("Slash"),
            field = CalcFieldInput(gameType = CalcGameTypes.SINGLES),
            activeBattle = true,
            battlePresence = BattlePresence.OBSERVED,
            livePlayerBattler = rowePlayer,
            liveEnemyBattler = roweEnemy
        )
        assertTrue("Expected Ready for R.O.W.E. live Singles, got $roweOutcome", roweOutcome is CalcRequestOutcome.Ready)
        val roweJson = JSONObject(buildCalcRequestJson((roweOutcome as CalcRequestOutcome.Ready).request))
            .getJSONObject("expansion")
        assertEquals("Tough Claws", roweJson.getString("attackerAbility"))
        assertEquals("Thick Fat", roweJson.getString("defenderAbility"))
    }

    @Test
    fun `Expansion live item ID resolves through hydrated RuntimeRomDataPack and fails closed when unmodelled or unhydrated`() {
        val profile = bundledProfile("emerald_imperium")
        val sha = profile.sha256Hashes.first()
        val playerWithBand = liveSnap(
            LiveBattlerTypeEncoding.EXPANSION_1BASED,
            species = 6, type1 = 11, type2 = 3, type3 = 10,
            ability = 66, item = 179 /* hydrated Choice Band */, partySlot = 0
        )
        val enemyWithLeftovers = liveSnap(
            LiveBattlerTypeEncoding.EXPANSION_1BASED,
            species = 9, type1 = 12, type2 = 12, type3 = 10,
            ability = 67, item = 200 /* unmodelled Leftovers */, partySlot = 0, battlerIndex = 1
        )
        val enemyNoItem = liveSnap(
            LiveBattlerTypeEncoding.EXPANSION_1BASED,
            species = 9, type1 = 12, type2 = 12, type3 = 10,
            ability = 67, item = 0, partySlot = 0, battlerIndex = 1
        )

        // Without hydrated pack registered, nonzero numeric item ID must fail closed.
        val unhydrated = CalcRequestBoundary.build(
            profile = profile,
            trust = exactTrust(profile),
            attacker = CalcInputPreparation.fromLiveBattler(playerWithBand, "Charizard"),
            defender = CalcInputPreparation.fromLiveBattler(enemyNoItem, "Blastoise"),
            move = CalcMoveInput("Slash"),
            field = CalcFieldInput(gameType = CalcGameTypes.SINGLES),
            activeBattle = true,
            battlePresence = BattlePresence.OBSERVED,
            livePlayerBattler = playerWithBand,
            liveEnemyBattler = enemyNoItem
        )
        assertTrue("Unhydrated Expansion item ID must fail closed", unhydrated is CalcRequestOutcome.Refused)

        val hydratedPack = RuntimeRomDataPack(
            romSha256 = sha,
            id = "emerald_imperium_hydrated_test",
            generation = 9,
            hasFairyType = true,
            hasPhysicalSpecialSplit = true,
            speciesById = mapOf(
                6 to SpeciesInfo(6, "Charizard", PokemonType.FIRE, PokemonType.FLYING, 78, 84, 78, 109, 85, 100),
                9 to SpeciesInfo(9, "Blastoise", PokemonType.WATER, null, 79, 83, 100, 85, 105, 78)
            ),
            movesById = mapOf(
                163 to MoveInfo(163, "Slash", PokemonType.NORMAL, MoveCategory.PHYSICAL, 70, 100, 20)
            ),
            itemsById = mapOf(
                179 to RuntimeItemEntry(179, "Choice Band"),
                200 to RuntimeItemEntry(200, "Leftovers")
            ),
            typeChart = null
        )
        GameDataPackRegistry.registerRuntimePack(sha, hydratedPack)
        try {
            val readyBand = CalcRequestBoundary.build(
                profile = profile,
                trust = exactTrust(profile),
                attacker = CalcInputPreparation.fromLiveBattler(playerWithBand, "Charizard"),
                defender = CalcInputPreparation.fromLiveBattler(enemyNoItem, "Blastoise"),
                move = CalcMoveInput("Slash"),
                field = CalcFieldInput(gameType = CalcGameTypes.SINGLES),
                activeBattle = true,
                battlePresence = BattlePresence.OBSERVED,
                livePlayerBattler = playerWithBand,
                liveEnemyBattler = enemyNoItem
            )
            assertTrue("Hydrated Choice Band must succeed, got $readyBand", readyBand is CalcRequestOutcome.Ready)
            val expJson = JSONObject(buildCalcRequestJson((readyBand as CalcRequestOutcome.Ready).request))
                .getJSONObject("expansion")
            assertEquals("Choice Band", expJson.getString("attackerItem"))

            val refusedLeftovers = CalcRequestBoundary.build(
                profile = profile,
                trust = exactTrust(profile),
                attacker = CalcInputPreparation.fromLiveBattler(playerWithBand, "Charizard"),
                defender = CalcInputPreparation.fromLiveBattler(enemyWithLeftovers, "Blastoise"),
                move = CalcMoveInput("Slash"),
                field = CalcFieldInput(gameType = CalcGameTypes.SINGLES),
                activeBattle = true,
                battlePresence = BattlePresence.OBSERVED,
                livePlayerBattler = playerWithBand,
                liveEnemyBattler = enemyWithLeftovers
            )
            assertTrue("Unmodelled hydrated item (Leftovers) must fail closed", refusedLeftovers is CalcRequestOutcome.Refused)
            assertTrue(
                CalcLimitation.TIER_B_MODIFIER_NOT_MODELLED in
                    (refusedLeftovers as CalcRequestOutcome.Refused).verdict.blockingLimitations
            )

            // Out-of-battle party-storage read resolves hydrated item via partyHeldItemId (not itemId).
            val partyBandAtk = CalcInputPreparation.fromParsed(
                parsed = parsedMon(species = 6, heldItem = 179 /* Choice Band */),
                speciesName = "Charizard",
                boosts = StatBlock(),
                itemName = "Choice Band",
                effectiveAbility = EffectiveAbilityResolution.ObservedNone
            )
            val partyDef = CalcInputPreparation.fromParsed(
                parsed = parsedMon(species = 9, heldItem = 0),
                speciesName = "Blastoise",
                boosts = StatBlock(),
                effectiveAbility = EffectiveAbilityResolution.ObservedNone
            )
            val oobBand = CalcRequestBoundary.build(
                profile = profile,
                trust = exactTrust(profile),
                attacker = partyBandAtk,
                defender = partyDef,
                move = CalcMoveInput("Slash"),
                field = CalcFieldInput(gameType = CalcGameTypes.SINGLES),
                activeBattle = false,
                battlePresence = BattlePresence.NOT_OBSERVED
            )
            assertTrue("Out-of-battle hydrated partyHeldItemId Choice Band must succeed, got $oobBand", oobBand is CalcRequestOutcome.Ready)
            assertEquals(
                "Choice Band",
                JSONObject(buildCalcRequestJson((oobBand as CalcRequestOutcome.Ready).request))
                    .getJSONObject("expansion").getString("attackerItem")
            )

            val partyLeftoversDef = CalcInputPreparation.fromParsed(
                parsed = parsedMon(species = 9, heldItem = 200 /* Leftovers */),
                speciesName = "Blastoise",
                boosts = StatBlock(),
                itemName = "Leftovers",
                effectiveAbility = EffectiveAbilityResolution.ObservedNone
            )
            val oobLeftovers = CalcRequestBoundary.build(
                profile = profile,
                trust = exactTrust(profile),
                attacker = partyBandAtk,
                defender = partyLeftoversDef,
                move = CalcMoveInput("Slash"),
                field = CalcFieldInput(gameType = CalcGameTypes.SINGLES),
                activeBattle = false,
                battlePresence = BattlePresence.NOT_OBSERVED
            )
            assertTrue("Out-of-battle unmodelled partyHeldItemId Leftovers must fail closed", oobLeftovers is CalcRequestOutcome.Refused)
            assertTrue(
                CalcLimitation.TIER_B_MODIFIER_NOT_MODELLED in
                    (oobLeftovers as CalcRequestOutcome.Refused).verdict.blockingLimitations
            )
        } finally {
            GameDataPackRegistry.clearRuntimePack(sha)
        }
    }

    @Test
    fun `live moves4 and authoritative field side volatile globals rebind UI and fail closed when unmodelled`() {
        val unbound = bundledProfile("unbound")
        val unboundTrust = exactTrust(unbound)
        val uPlayer = liveSnap(
            LiveBattlerTypeEncoding.CFRU, species = 6, type1 = 10, type2 = 2, type3 = 20,
            ability = 66, item = 0, partySlot = 0,
            moves = listOf(53, 163, 0, 0),
            battleWeather = 0x0001 /* Rain */,
            statuses3 = 0x00080000 /* STATUS3_SWITCH_IN_ABILITY_DONE */
        )
        val uEnemy = liveSnap(
            LiveBattlerTypeEncoding.CFRU, species = 9, type1 = 11, type2 = 11, type3 = 20,
            ability = 47, item = 0, partySlot = 0, battlerIndex = 1,
            moves = listOf(56, 0, 0, 0),
            battleWeather = 0x0001 /* Rain */,
            sideStatus = 0x0002 /* Light Screen */,
            statuses3 = 0x00080000
        )

        // 1. Live Rain + Enemy Light Screen override manual UI clear/no-screens, and CFRU 0x80000 is allowed.
        val rebound = CalcRequestBoundary.build(
            profile = unbound,
            trust = unboundTrust,
            attacker = CalcInputPreparation.fromLiveBattler(uPlayer, "Charizard"),
            defender = CalcInputPreparation.fromLiveBattler(uEnemy, "Blastoise"),
            move = CalcMoveInput("Flamethrower"),
            field = CalcFieldInput(weather = "Sun", gameType = CalcGameTypes.SINGLES, defenderSide = null),
            activeBattle = true,
            battlePresence = BattlePresence.OBSERVED,
            livePlayerBattler = uPlayer,
            liveEnemyBattler = uEnemy
        )
        assertTrue("Unbound live Rain + Light Screen + 0x80000 should be Ready, got $rebound", rebound is CalcRequestOutcome.Ready)
        val reboundJson = JSONObject(buildCalcRequestJson((rebound as CalcRequestOutcome.Ready).request))
            .getJSONObject("unbound")
        assertEquals(1 /* Rain */, reboundJson.getInt("weather"))
        assertEquals(2 /* Light Screen */, reboundJson.getInt("screens"))

        // 2. Manual UI Sun + Reflect/LightScreen is overridden back to clear/no-screens when live globals are 0.
        val uPlayerClear = liveSnap(
            LiveBattlerTypeEncoding.CFRU, species = 6, type1 = 10, type2 = 2, type3 = 20,
            ability = 66, item = 0, partySlot = 0, statuses3 = 0x00080000
        )
        val uEnemyClear = liveSnap(
            LiveBattlerTypeEncoding.CFRU, species = 9, type1 = 11, type2 = 11, type3 = 20,
            ability = 47, item = 0, partySlot = 0, battlerIndex = 1, statuses3 = 0x00080000
        )
        val cleared = CalcRequestBoundary.build(
            profile = unbound,
            trust = unboundTrust,
            attacker = CalcInputPreparation.fromLiveBattler(uPlayerClear, "Charizard"),
            defender = CalcInputPreparation.fromLiveBattler(uEnemyClear, "Blastoise"),
            move = CalcMoveInput("Flamethrower"),
            field = CalcFieldInput(
                weather = "Sun",
                gameType = CalcGameTypes.SINGLES,
                defenderSide = SideConditions(isReflect = true, isLightScreen = true)
            ),
            activeBattle = true,
            battlePresence = BattlePresence.OBSERVED,
            livePlayerBattler = uPlayerClear,
            liveEnemyBattler = uEnemyClear
        )
        assertTrue("Expected Ready with live clear/no-screens overriding UI", cleared is CalcRequestOutcome.Ready)
        val clearedJson = JSONObject(buildCalcRequestJson((cleared as CalcRequestOutcome.Ready).request))
            .getJSONObject("unbound")
        assertEquals(0, clearedJson.getInt("weather"))
        assertEquals(0, clearedJson.getInt("screens"))

        // 3. Stale/Transform move NOT in live moves[4] fails closed with MOVE_NOT_IN_PINNED_DATA.
        val missingMove = CalcRequestBoundary.build(
            profile = unbound,
            trust = unboundTrust,
            attacker = CalcInputPreparation.fromLiveBattler(uPlayerClear, "Charizard"),
            defender = CalcInputPreparation.fromLiveBattler(uEnemyClear, "Blastoise"),
            move = CalcMoveInput("Thunderbolt"),
            field = CalcFieldInput(gameType = CalcGameTypes.SINGLES),
            activeBattle = true,
            battlePresence = BattlePresence.OBSERVED,
            livePlayerBattler = uPlayerClear,
            liveEnemyBattler = uEnemyClear
        )
        assertTrue("Move absent from live moves[4] must fail closed", missingMove is CalcRequestOutcome.Refused)
        assertTrue(
            CalcLimitation.MOVE_NOT_IN_PINNED_DATA in
                (missingMove as CalcRequestOutcome.Refused).verdict.blockingLimitations
        )

        // 4. Non-ordinary / multi-bit CFRU weather (0x02/0x04/0x10/0x40/0x80/0x21), terrain (fieldStatuses=1),
        //    Aurora Veil (sideStatus=0x1000), volatile statuses3 (0x08000000 Gastro Acid),
        //    CFRU Dynamax/Circus (extraBattleFlags=2), and unobserved field state all fail closed
        //    with explicit blocking limitations.
        val badCases = listOf(
            Triple(
                "CFRU Downpour bit 0x02",
                CalcLimitation.FIELD_CONDITION_NOT_MODELLED,
                liveSnap(LiveBattlerTypeEncoding.CFRU, 6, 10, 2, 20, battleWeather = 0x02) to
                    liveSnap(LiveBattlerTypeEncoding.CFRU, 9, 11, 11, 20, battlerIndex = 1, battleWeather = 0x02)
            ),
            Triple(
                "CFRU Permanent Rain bit 0x04",
                CalcLimitation.FIELD_CONDITION_NOT_MODELLED,
                liveSnap(LiveBattlerTypeEncoding.CFRU, 6, 10, 2, 20, battleWeather = 0x04) to
                    liveSnap(LiveBattlerTypeEncoding.CFRU, 9, 11, 11, 20, battlerIndex = 1, battleWeather = 0x04)
            ),
            Triple(
                "CFRU Permanent Sand bit 0x10",
                CalcLimitation.FIELD_CONDITION_NOT_MODELLED,
                liveSnap(LiveBattlerTypeEncoding.CFRU, 6, 10, 2, 20, battleWeather = 0x10) to
                    liveSnap(LiveBattlerTypeEncoding.CFRU, 9, 11, 11, 20, battlerIndex = 1, battleWeather = 0x10)
            ),
            Triple(
                "CFRU Permanent Sun bit 0x40",
                CalcLimitation.FIELD_CONDITION_NOT_MODELLED,
                liveSnap(LiveBattlerTypeEncoding.CFRU, 6, 10, 2, 20, battleWeather = 0x40) to
                    liveSnap(LiveBattlerTypeEncoding.CFRU, 9, 11, 11, 20, battlerIndex = 1, battleWeather = 0x40)
            ),
            Triple(
                "CFRU multi-bit weather 0x21",
                CalcLimitation.FIELD_CONDITION_NOT_MODELLED,
                liveSnap(LiveBattlerTypeEncoding.CFRU, 6, 10, 2, 20, battleWeather = 0x21) to
                    liveSnap(LiveBattlerTypeEncoding.CFRU, 9, 11, 11, 20, battlerIndex = 1, battleWeather = 0x21)
            ),
            Triple(
                "Hail weather",
                CalcLimitation.FIELD_CONDITION_NOT_MODELLED,
                liveSnap(LiveBattlerTypeEncoding.CFRU, 6, 10, 2, 20, battleWeather = 0x80) to
                    liveSnap(LiveBattlerTypeEncoding.CFRU, 9, 11, 11, 20, battlerIndex = 1, battleWeather = 0x80)
            ),
            Triple(
                "Terrain active",
                CalcLimitation.FIELD_CONDITION_NOT_MODELLED,
                liveSnap(LiveBattlerTypeEncoding.CFRU, 6, 10, 2, 20, fieldStatuses = 1) to
                    liveSnap(LiveBattlerTypeEncoding.CFRU, 9, 11, 11, 20, battlerIndex = 1, fieldStatuses = 1)
            ),
            Triple(
                "Aurora Veil",
                CalcLimitation.FIELD_CONDITION_NOT_MODELLED,
                liveSnap(LiveBattlerTypeEncoding.CFRU, 6, 10, 2, 20) to
                    liveSnap(LiveBattlerTypeEncoding.CFRU, 9, 11, 11, 20, battlerIndex = 1, sideStatus = 0x1000)
            ),
            Triple(
                "Gastro Acid volatile",
                CalcLimitation.FIELD_CONDITION_NOT_MODELLED,
                liveSnap(LiveBattlerTypeEncoding.CFRU, 6, 10, 2, 20, statuses3 = 0x08000000) to
                    liveSnap(LiveBattlerTypeEncoding.CFRU, 9, 11, 11, 20, battlerIndex = 1)
            ),
            Triple(
                "CFRU Dynamax/Circus",
                CalcLimitation.FIELD_CONDITION_NOT_MODELLED,
                liveSnap(LiveBattlerTypeEncoding.CFRU, 6, 10, 2, 20, extraBattleFlags = 2) to
                    liveSnap(LiveBattlerTypeEncoding.CFRU, 9, 11, 11, 20, battlerIndex = 1)
            ),
            Triple(
                "Unobserved field globals",
                CalcLimitation.UNBOUND_LIVE_BATTLE_STATE_UNAVAILABLE,
                liveSnap(LiveBattlerTypeEncoding.CFRU, 6, 10, 2, 20, fieldStateObserved = false) to
                    liveSnap(LiveBattlerTypeEncoding.CFRU, 9, 11, 11, 20, battlerIndex = 1, fieldStateObserved = false)
            )
        )
        for ((label, expectedBlocker, pair) in badCases) {
            val (pSnap, eSnap) = pair
            val res = CalcRequestBoundary.build(
                profile = unbound,
                trust = unboundTrust,
                attacker = CalcInputPreparation.fromLiveBattler(pSnap, "Charizard"),
                defender = CalcInputPreparation.fromLiveBattler(eSnap, "Blastoise"),
                move = CalcMoveInput("Flamethrower"),
                field = CalcFieldInput(gameType = CalcGameTypes.SINGLES),
                activeBattle = true,
                battlePresence = BattlePresence.OBSERVED,
                livePlayerBattler = pSnap,
                liveEnemyBattler = eSnap
            )
            assertTrue("$label must fail closed on Unbound, got $res", res is CalcRequestOutcome.Refused)
            val refused = res as CalcRequestOutcome.Refused
            assertTrue(
                "$label must block with $expectedBlocker, got ${refused.verdict.blockingLimitations}",
                expectedBlocker in refused.verdict.blockingLimitations
            )
        }

        // 5. Expansion Trio & R.O.W.E.: clear weather + Reflect rebinding works; ROM-proven
        //    single-bit ordinary Rain/Sand/Sun masks are accepted (EXPANSION_1BASED: 0x0001/0x0010/0x0040;
        //    ROWE_0BASED: 0x0001/0x0008/0x0020); all other non-zero masks (Downpour/Permanent/Primal/
        //    Hail/Strong Winds/Snow/Fog/multi-bit), stale moves, and non-zero statuses4 fail closed.
        val imperium = bundledProfile("emerald_imperium")
        val impPlayer = liveSnap(
            LiveBattlerTypeEncoding.EXPANSION_1BASED, 6, 11, 3, 10,
            ability = 66, moves = listOf(53, 0, 0, 0), battleWeather = 0
        )
        val impEnemy = liveSnap(
            LiveBattlerTypeEncoding.EXPANSION_1BASED, 9, 12, 12, 10,
            ability = 67, battlerIndex = 1, battleWeather = 0, sideStatus = 0x0001 /* Reflect */
        )
        val impReady = CalcRequestBoundary.build(
            profile = imperium,
            trust = exactTrust(imperium),
            attacker = CalcInputPreparation.fromLiveBattler(impPlayer, "Charizard"),
            defender = CalcInputPreparation.fromLiveBattler(impEnemy, "Blastoise"),
            move = CalcMoveInput("Flamethrower"),
            field = CalcFieldInput(weather = "Sun", gameType = CalcGameTypes.SINGLES),
            activeBattle = true,
            battlePresence = BattlePresence.OBSERVED,
            livePlayerBattler = impPlayer,
            liveEnemyBattler = impEnemy
        )
        assertTrue("Imperium clear weather + Reflect must succeed (overriding UI weather), got $impReady", impReady is CalcRequestOutcome.Ready)
        val impJson = JSONObject(buildCalcRequestJson((impReady as CalcRequestOutcome.Ready).request))
            .getJSONObject("expansion")
        assertEquals("None", impJson.getString("weather"))
        assertTrue(impJson.getBoolean("isReflect"))
        assertFalse(impJson.getBoolean("isLightScreen"))

        // Expansion Trio ROM-proven ordinary single-bit weather masks (0x0001 Rain, 0x0010 Sand, 0x0040 Sun)
        for ((weatherWord, expectedWeather) in listOf(0x0001 to "Rain", 0x0010 to "Sand", 0x0040 to "Sun")) {
            val impWPlayer = liveSnap(
                LiveBattlerTypeEncoding.EXPANSION_1BASED, 6, 11, 3, 10,
                ability = 66, moves = listOf(53, 0, 0, 0), battleWeather = weatherWord
            )
            val impWEnemy = liveSnap(
                LiveBattlerTypeEncoding.EXPANSION_1BASED, 9, 12, 12, 10,
                ability = 67, battlerIndex = 1, battleWeather = weatherWord
            )
            val impWReady = CalcRequestBoundary.build(
                profile = imperium,
                trust = exactTrust(imperium),
                attacker = CalcInputPreparation.fromLiveBattler(impWPlayer, "Charizard"),
                defender = CalcInputPreparation.fromLiveBattler(impWEnemy, "Blastoise"),
                move = CalcMoveInput("Flamethrower"),
                field = CalcFieldInput(weather = "Hail", gameType = CalcGameTypes.SINGLES),
                activeBattle = true,
                battlePresence = BattlePresence.OBSERVED,
                livePlayerBattler = impWPlayer,
                liveEnemyBattler = impWEnemy
            )
            assertTrue(
                "Expansion ordinary weather 0x${weatherWord.toString(16)} ($expectedWeather) must succeed, got $impWReady",
                impWReady is CalcRequestOutcome.Ready
            )
            assertEquals(expectedWeather, (impWReady as CalcRequestOutcome.Ready).request.field.weather)
            val wJson = JSONObject(buildCalcRequestJson(impWReady.request)).getJSONObject("expansion")
            assertEquals(expectedWeather, wJson.getString("weather"))
        }

        // Expansion Trio unmodelled weather masks must fail closed:
        // Downpour (0x0002), Permanent Rain (0x0004), Primal Rain (0x0008), Permanent Sand (0x0020),
        // Permanent Sun (0x0080), Primal Sun (0x0100), Hail (0x0200/0x0400), Strong Winds (0x0800),
        // Snow (0x1000/0x2000), Fog (0x4000/0x8000), overworld temp+perm pairs (0x0005/0x0030/0x00C0),
        // and multi-bit cross-weather masks (0x0011, 0x0041).
        for (weatherWord in listOf(
            0x0002, 0x0004, 0x0005, 0x0008, 0x0020, 0x0030, 0x0080, 0x00C0, 0x0100,
            0x0200, 0x0400, 0x0800, 0x1000, 0x2000, 0x4000, 0x8000, 0x0011, 0x0041
        )) {
            val impWPlayer = liveSnap(
                LiveBattlerTypeEncoding.EXPANSION_1BASED, 6, 11, 3, 10,
                ability = 66, moves = listOf(53, 0, 0, 0), battleWeather = weatherWord
            )
            val impWEnemy = liveSnap(
                LiveBattlerTypeEncoding.EXPANSION_1BASED, 9, 12, 12, 10,
                ability = 67, battlerIndex = 1, battleWeather = weatherWord
            )
            val impWRefused = CalcRequestBoundary.build(
                profile = imperium,
                trust = exactTrust(imperium),
                attacker = CalcInputPreparation.fromLiveBattler(impWPlayer, "Charizard"),
                defender = CalcInputPreparation.fromLiveBattler(impWEnemy, "Blastoise"),
                move = CalcMoveInput("Flamethrower"),
                field = CalcFieldInput(gameType = CalcGameTypes.SINGLES),
                activeBattle = true,
                battlePresence = BattlePresence.OBSERVED,
                livePlayerBattler = impWPlayer,
                liveEnemyBattler = impWEnemy
            )
            assertTrue("Expansion unmodelled weather 0x${weatherWord.toString(16)} must fail closed", impWRefused is CalcRequestOutcome.Refused)
            assertTrue(
                CalcLimitation.FIELD_CONDITION_NOT_MODELLED in
                    (impWRefused as CalcRequestOutcome.Refused).verdict.blockingLimitations
            )
        }

        val rowe = bundledProfile("rowe")
        // R.O.W.E. v2.1.9.1 ROM-proven ordinary single-bit weather masks (0x0001 Rain, 0x0008 Sand, 0x0020 Sun)
        for ((weatherWord, expectedWeather) in listOf(0x0001 to "Rain", 0x0008 to "Sand", 0x0020 to "Sun")) {
            val roweWPlayer = liveSnap(
                LiveBattlerTypeEncoding.ROWE_0BASED, 6, 10, 2, 9,
                ability = 181, moves = listOf(163, 0, 0, 0), battleWeather = weatherWord
            )
            val roweWEnemy = liveSnap(
                LiveBattlerTypeEncoding.ROWE_0BASED, 9, 11, 11, 9,
                ability = 47, battlerIndex = 1, battleWeather = weatherWord
            )
            val roweWReady = CalcRequestBoundary.build(
                profile = rowe,
                trust = exactTrust(rowe),
                attacker = CalcInputPreparation.fromLiveBattler(roweWPlayer, "Charizard"),
                defender = CalcInputPreparation.fromLiveBattler(roweWEnemy, "Blastoise"),
                move = CalcMoveInput("Slash"),
                field = CalcFieldInput(weather = "Hail", gameType = CalcGameTypes.SINGLES),
                activeBattle = true,
                battlePresence = BattlePresence.OBSERVED,
                livePlayerBattler = roweWPlayer,
                liveEnemyBattler = roweWEnemy
            )
            assertTrue(
                "R.O.W.E. ordinary weather 0x${weatherWord.toString(16)} ($expectedWeather) must succeed, got $roweWReady",
                roweWReady is CalcRequestOutcome.Ready
            )
            assertEquals(expectedWeather, (roweWReady as CalcRequestOutcome.Ready).request.field.weather)
            val rwJson = JSONObject(buildCalcRequestJson(roweWReady.request)).getJSONObject("expansion")
            assertEquals(expectedWeather, rwJson.getString("weather"))
        }

        // R.O.W.E. v2.1.9.1 unmodelled weather masks must fail closed:
        // Downpour (0x0002), Permanent Rain (0x0004), Permanent Sand (0x0010), Permanent Sun (0x0040),
        // Hail (0x0080/0x0100), high/source-assumed bits (0x0200/0x0400/0x0800/0x1000..0x8000),
        // overworld temp+perm pairs (0x0005/0x0018/0x0060), and multi-bit masks (0x0009, 0x0021).
        for (weatherWord in listOf(
            0x0002, 0x0004, 0x0005, 0x0010, 0x0018, 0x0040, 0x0060, 0x0080, 0x0100,
            0x0200, 0x0400, 0x0800, 0x1000, 0x2000, 0x4000, 0x8000, 0x0009, 0x0021
        )) {
            val roweWPlayer = liveSnap(
                LiveBattlerTypeEncoding.ROWE_0BASED, 6, 10, 2, 9,
                ability = 181, moves = listOf(163, 0, 0, 0), battleWeather = weatherWord
            )
            val roweWEnemy = liveSnap(
                LiveBattlerTypeEncoding.ROWE_0BASED, 9, 11, 11, 9,
                ability = 47, battlerIndex = 1, battleWeather = weatherWord
            )
            val roweWRefused = CalcRequestBoundary.build(
                profile = rowe,
                trust = exactTrust(rowe),
                attacker = CalcInputPreparation.fromLiveBattler(roweWPlayer, "Charizard"),
                defender = CalcInputPreparation.fromLiveBattler(roweWEnemy, "Blastoise"),
                move = CalcMoveInput("Slash"),
                field = CalcFieldInput(gameType = CalcGameTypes.SINGLES),
                activeBattle = true,
                battlePresence = BattlePresence.OBSERVED,
                livePlayerBattler = roweWPlayer,
                liveEnemyBattler = roweWEnemy
            )
            assertTrue("R.O.W.E. unmodelled weather 0x${weatherWord.toString(16)} must fail closed", roweWRefused is CalcRequestOutcome.Refused)
            assertTrue(
                CalcLimitation.FIELD_CONDITION_NOT_MODELLED in
                    (roweWRefused as CalcRequestOutcome.Refused).verdict.blockingLimitations
            )
        }

        val impMissingMove = CalcRequestBoundary.build(
            profile = imperium,
            trust = exactTrust(imperium),
            attacker = CalcInputPreparation.fromLiveBattler(impPlayer, "Charizard"),
            defender = CalcInputPreparation.fromLiveBattler(impEnemy, "Blastoise"),
            move = CalcMoveInput("Slash"),
            field = CalcFieldInput(gameType = CalcGameTypes.SINGLES),
            activeBattle = true,
            battlePresence = BattlePresence.OBSERVED,
            livePlayerBattler = impPlayer,
            liveEnemyBattler = impEnemy
        )
        assertTrue("Expansion move not in live moves[4] must fail closed", impMissingMove is CalcRequestOutcome.Refused)
        assertTrue(
            CalcLimitation.MOVE_NOT_IN_PINNED_DATA in
                (impMissingMove as CalcRequestOutcome.Refused).verdict.blockingLimitations
        )

        val impStatuses4 = liveSnap(
            LiveBattlerTypeEncoding.EXPANSION_1BASED, 6, 11, 3, 10,
            ability = 66, moves = listOf(53, 0, 0, 0), statuses4 = 1
        )
        val impStatuses4Refused = CalcRequestBoundary.build(
            profile = imperium,
            trust = exactTrust(imperium),
            attacker = CalcInputPreparation.fromLiveBattler(impStatuses4, "Charizard"),
            defender = CalcInputPreparation.fromLiveBattler(
                liveSnap(LiveBattlerTypeEncoding.EXPANSION_1BASED, 9, 12, 12, 10, ability = 67, battlerIndex = 1),
                "Blastoise"
            ),
            move = CalcMoveInput("Flamethrower"),
            field = CalcFieldInput(gameType = CalcGameTypes.SINGLES),
            activeBattle = true,
            battlePresence = BattlePresence.OBSERVED,
            livePlayerBattler = impStatuses4,
            liveEnemyBattler = liveSnap(LiveBattlerTypeEncoding.EXPANSION_1BASED, 9, 12, 12, 10, ability = 67, battlerIndex = 1)
        )
        assertTrue("Expansion non-zero statuses4 must fail closed", impStatuses4Refused is CalcRequestOutcome.Refused)
    }

    @Test
    fun `bench selection doubles ambiguity third type unverified battleRead and spoofing all fail closed`() {
        val profile = bundledProfile("radical_red")
        val trust = exactTrust(profile)
        val playerSnap = liveSnap(
            LiveBattlerTypeEncoding.CFRU, species = 6, type1 = 10, type2 = 2, type3 = 20,
            ability = 0, item = 0, partySlot = 0
        )
        val enemySnap = liveSnap(
            LiveBattlerTypeEncoding.CFRU, species = 9, type1 = 11, type2 = 11, type3 = 20,
            ability = 0, item = 0, partySlot = 0, battlerIndex = 1
        )
        val liveAtk = CalcInputPreparation.fromLiveBattler(playerSnap, "Charizard")
        val liveDef = CalcInputPreparation.fromLiveBattler(enemySnap, "Blastoise")

        // 1. Bench selection (selectedIndex=1 while live player is partySlot=0) -> LIVE_PARTICIPANT_STATE_UNKNOWN.
        val benchAtk = CalcParticipantPresenter.attacker(
            party = listOf(parsedMon(6), parsedMon(25)),
            selectedIndex = 1,
            speciesNameOf = { if (it.species == 6) "Charizard" else "Pikachu" },
            playerStages = com.dualdex.battle.StatStages(),
            activeBattle = true,
            livePlayerBattler = playerSnap
        )
        val benchOutcome = CalcRequestBoundary.build(
            profile = profile, trust = trust,
            attacker = benchAtk, defender = liveDef,
            move = CalcMoveInput("Flamethrower"),
            field = CalcFieldInput(gameType = CalcGameTypes.SINGLES),
            activeBattle = true, battlePresence = BattlePresence.OBSERVED,
            livePlayerBattler = playerSnap, liveEnemyBattler = enemySnap
        )
        assertTrue("Bench selection during active battle must fail closed", benchOutcome is CalcRequestOutcome.Refused)
        assertTrue(
            CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN in
                (benchOutcome as CalcRequestOutcome.Refused).verdict.blockingLimitations
        )

        // 2. Doubles AMBIGUOUS snapshot -> FIELD_CONDITION_NOT_MODELLED.
        val doublesSnap = liveSnap(
            LiveBattlerTypeEncoding.CFRU, species = 6, type1 = 10, type2 = 2, type3 = 20,
            status = LiveBattlerStatus.AMBIGUOUS, battlersCount = 4
        )
        assertEquals(CalcGameTypes.DOUBLES, CalcTabScreenView.resolveFieldGameType(null, null, doublesSnap, doublesSnap))
        val doublesOutcome = CalcRequestBoundary.build(
            profile = profile, trust = trust,
            attacker = liveAtk, defender = liveDef,
            move = CalcMoveInput("Flamethrower"),
            field = CalcFieldInput(gameType = CalcGameTypes.DOUBLES),
            activeBattle = true, battlePresence = BattlePresence.OBSERVED,
            livePlayerBattler = doublesSnap, liveEnemyBattler = doublesSnap
        )
        assertTrue("Doubles AMBIGUOUS must fail closed", doublesOutcome is CalcRequestOutcome.Refused)
        assertTrue(
            CalcLimitation.FIELD_CONDITION_NOT_MODELLED in
                (doublesOutcome as CalcRequestOutcome.Refused).verdict.blockingLimitations
        )

        // 3. Trick-or-Treat 3rd type -> UNREPRESENTABLE_TYPE_NOT_MODELLED.
        val thirdTypeDef = liveSnap(
            LiveBattlerTypeEncoding.CFRU, species = 9, type1 = 11, type2 = 11, type3 = 7 /* Ghost */,
            ability = 0, item = 0, partySlot = 0, battlerIndex = 1
        )
        val thirdTypeOutcome = CalcRequestBoundary.build(
            profile = profile, trust = trust,
            attacker = liveAtk, defender = CalcInputPreparation.fromLiveBattler(thirdTypeDef, "Blastoise"),
            move = CalcMoveInput("Flamethrower"),
            field = CalcFieldInput(gameType = CalcGameTypes.SINGLES),
            activeBattle = true, battlePresence = BattlePresence.OBSERVED,
            livePlayerBattler = playerSnap, liveEnemyBattler = thirdTypeDef
        )
        assertTrue("Active 3rd type must fail closed", thirdTypeOutcome is CalcRequestOutcome.Refused)
        assertTrue(
            CalcLimitation.UNREPRESENTABLE_TYPE_NOT_MODELLED in
                (thirdTypeOutcome as CalcRequestOutcome.Refused).verdict.blockingLimitations
        )

        // 4. battleStateReadVerified == false -> fails closed even with OBSERVED snapshots.
        val unverifiedBattleProfile = profile.copy(battleStateReadVerified = false)
        val unverifiedBattleOutcome = CalcRequestBoundary.build(
            profile = unverifiedBattleProfile,
            trust = exactTrust(unverifiedBattleProfile),
            attacker = liveAtk, defender = liveDef,
            move = CalcMoveInput("Flamethrower"),
            field = CalcFieldInput(gameType = CalcGameTypes.SINGLES),
            activeBattle = true, battlePresence = BattlePresence.OBSERVED,
            livePlayerBattler = playerSnap, liveEnemyBattler = enemySnap
        )
        assertTrue("Profile with battleStateReadVerified=false must fail closed", unverifiedBattleOutcome is CalcRequestOutcome.Refused)

        // 5. Anti-spoofing: crafted attacker with boosted attack stat different from native snapshot -> fails closed.
        val spoofedAtk = liveAtk.copy(
            unbound = liveAtk.unbound!!.copy(stats = CalcRawStats(999, 95, 118, 130, 100))
        )
        val spoofedOutcome = CalcRequestBoundary.build(
            profile = profile, trust = trust,
            attacker = spoofedAtk, defender = liveDef,
            move = CalcMoveInput("Flamethrower"),
            field = CalcFieldInput(gameType = CalcGameTypes.SINGLES),
            activeBattle = true, battlePresence = BattlePresence.OBSERVED,
            livePlayerBattler = playerSnap, liveEnemyBattler = enemySnap
        )
        assertTrue("Spoofed stats differing from native snapshot must fail closed", spoofedOutcome is CalcRequestOutcome.Refused)
        assertTrue(
            CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN in
                (spoofedOutcome as CalcRequestOutcome.Refused).verdict.blockingLimitations
        )
    }

    @Test
    fun `caller terrain and malformed status words are refused against matching live snapshots`() {
        fun outcome(id: String, field: CalcFieldInput = CalcFieldInput(), status1: Int = 0): CalcRequestOutcome {
            val profile = bundledProfile(id)
            val isCfru = id == "radical_red"
            val encoding = if (isCfru) LiveBattlerTypeEncoding.CFRU else LiveBattlerTypeEncoding.EXPANSION_1BASED
            val (fire, flying, water) = if (isCfru) Triple(10, 2, 11) else Triple(11, 3, 12)
            val none = if (isCfru) 20 else 10
            val player = liveSnap(encoding, 6, fire, flying, none, ability = 66 /* Blaze */, status1 = status1, fieldStatuses = 0)
            val enemy = liveSnap(encoding, 9, water, water, none, ability = if (isCfru) 0 else 67 /* Torrent */, battlerIndex = 1, fieldStatuses = 0)
            return CalcRequestBoundary.build(
                profile = profile, trust = exactTrust(profile),
                attacker = CalcInputPreparation.fromLiveBattler(player, "Charizard"),
                defender = CalcInputPreparation.fromLiveBattler(enemy, "Blastoise"),
                move = CalcMoveInput("Flamethrower"), field = field,
                activeBattle = true, battlePresence = BattlePresence.OBSERVED,
                livePlayerBattler = player, liveEnemyBattler = enemy
            )
        }
        fun assertRefused(reason: CalcLimitation, outcome: CalcRequestOutcome) {
            assertTrue("Expected refusal, got $outcome", outcome is CalcRequestOutcome.Refused)
            val reasons = (outcome as CalcRequestOutcome.Refused).verdict.blockingLimitations
            assertTrue("Expected $reason, got $reasons", reason in reasons)
        }
        for (id in listOf("emerald_imperium", "radical_red")) {
            assertTrue("$id without terrain", outcome(id) is CalcRequestOutcome.Ready)
            for (terrain in listOf("Electric", "Grassy", "Misty", "Psychic")) {
                assertRefused(CalcLimitation.FIELD_CONDITION_NOT_MODELLED, outcome(id, CalcFieldInput(terrain = terrain)))
            }
            assertTrue("$id burned", outcome(id, status1 = 0x10) is CalcRequestOutcome.Ready)
            for (word in listOf(0x11, 0x30, 0x10010)) {
                assertRefused(CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN, outcome(id, status1 = word))
            }
        }
    }
}
