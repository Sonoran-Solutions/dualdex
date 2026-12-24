package com.dualdex.battle

import com.dualdex.romhack.ProfileLoader
import com.dualdex.calculator.CalcGameTypes
import com.dualdex.calculator.CalcInputField
import com.dualdex.calculator.CalcInputOrigin
import com.dualdex.calculator.CalcInputPreparation
import com.dualdex.calculator.CalcMoveInput
import com.dualdex.calculator.CalcRequestBoundary
import com.dualdex.calculator.CalcRawStats
import com.dualdex.calculator.CalcRequestOutcome
import com.dualdex.calculator.DamageCalculationRequest
import com.dualdex.calculator.StatBlock
import com.dualdex.calculator.buildCalcRequestJson
import com.dualdex.companion.CompanionTab
import com.dualdex.companion.ui.CalcTabScreenView
import com.dualdex.pokemon.Gen3VanillaDataPack
import com.dualdex.pokemon.LiveBattlerTypeEncoding
import com.dualdex.pokemon.MoveCategory
import com.dualdex.pokemon.PokemonType
import com.dualdex.pokemon.hns.BattlerRuntimeObservation
import com.dualdex.pokemon.hns.HnsBattlerRuntimeState
import com.dualdex.pokemon.hns.HnsBattlerRuntimeStatus
import com.dualdex.pokemon.hns.HnsDoublesBattler
import com.dualdex.pokemon.hns.HnsDoublesRuntimeState
import com.dualdex.pokemon.unbound.UnboundDataPack
import com.dualdex.romhack.RuntimeRomTrust
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class BattleCalcHandoffTest {
    private val charizard = fixtureMon(
        species = 6, pid = 100L, nickname = "Blaze", moves = listOf(53, 337, 0, 0), heldItem = 215,
        hp = 120, iv = 31, ev = 85, natureName = "Modest", status = 1L shl 4
    )
    private val bench = fixtureMon(species = 9, pid = 101L, moves = listOf(57, 58, 0, 0), iv = 12, natureName = "Bold")
    private val gyarados = fixtureMon(
        species = 130, pid = 1L, level = 44, moves = listOf(127, 242, 349, 89), heldItem = 200,
        iv = 27, ev = 200, natureName = "Adamant"
    )

    private fun input() = BattleCalcHandoffInput(
        profile = fixtureProfile(), dataPack = Gen3VanillaDataPack, trust = fixtureTrust(),
        inBattle = true, battleSession = 7L,
        party = listOf(charizard, bench), activePlayerSlot = 0, playerStages = StatStages(spa = 2, atk = -1),
        foe = gyarados, foeSlot = 0, foeStages = StatStages(atk = 1, spe = 1),
        foeIntel = FoeIntel(0, moves = listOf(FoeMoveIntel(242, 1)), hpPercent = 63),
        livePlayerBattler = fixtureBattler(charizard, ability = 66, weather = 1),
        liveEnemyBattler = fixtureBattler(gyarados, battlerIndex = 1, ability = 22, weather = 1, sideStatus = 2)
    )

    private fun payload(input: BattleCalcHandoffInput = input()) =
        (BattleCalcHandoff.build(input) as BattleCalcHandoffResult.Ready).payload

    private fun reason(input: BattleCalcHandoffInput) =
        (BattleCalcHandoff.build(input) as BattleCalcHandoffResult.Unavailable).reason

    @Test
    fun playerSideCarriesEverythingThePlayerOwns() {
        val attacker = payload().attackers.first { it.partySlot == 0 }
        val state = attacker.participant
        assertEquals("Blaze", attacker.displayName)
        assertEquals("Charizard", state.species)
        assertEquals(50, state.level)
        assertEquals("Modest", state.nature)
        assertEquals("Charcoal", state.item)
        assertEquals("Blaze", state.ability)
        assertEquals("brn", state.status)
        assertEquals(120, state.curHP)
        assertEquals(StatBlock(31, 31, 31, 31, 31, 31), state.ivs)
        assertEquals(StatBlock(85, 85, 85, 85, 85, 85), state.evs)
        assertEquals(listOf(53, 337), attacker.moveIds)
        assertEquals(StatStages(spa = 2, atk = -1), attacker.stages)
        assertEquals(CalcInputOrigin.MANUAL, state.origin)
    }

    @Test
    fun observedFieldIsCarriedOver() {
        val field = payload().field
        assertEquals(CalcGameTypes.SINGLES, field.gameType)
        assertEquals("Rain", field.weather)
        assertTrue(field.isLightScreen)
        assertFalse(field.isReflect)
        assertTrue(field.notes.isEmpty())
    }

    @Test
    fun hiddenFoeFactsStayUnknown() {
        val foe = payload().foe
        assertEquals("Gyarados", foe.speciesName)
        assertEquals(44, foe.level)
        assertEquals(listOf("Water", "Flying"), foe.typeNames)
        assertEquals(listOf(242), foe.revealedMoveIds)
        assertEquals(63, foe.hpPercent)
        assertNull(foe.item)
        assertNull(foe.ability)
        assertEquals(
            setOf(
                CalcInputField.IVS, CalcInputField.EVS, CalcInputField.NATURE, CalcInputField.CURRENT_HP,
                CalcInputField.ITEM, CalcInputField.ABILITY
            ),
            foe.unknownFields
        )
        val text = foe.toString()
        listOf("127", "349", "Adamant", "Intimidate", "Leftovers", "200", "27").forEach {
            assertFalse("leaked $it in $text", text.contains(it))
        }
    }

    @Test
    fun noIntelMeansNoRevealedMoves() {
        val foe = payload(input().copy(foeIntel = null)).foe
        assertTrue(foe.revealedMoveIds.isEmpty())
        assertNull(foe.hpPercent)
    }

    @Test
    fun revealedItemAndAbilityAreUsed() {
        val held = payload(input().copy(foeIntel = FoeIntel(0, item = FoeItemIntel(200, held = true), abilityId = 26))).foe
        assertEquals("Leftovers", held.item)
        assertEquals("Levitate", held.ability)
        assertFalse(CalcInputField.ITEM in held.unknownFields)
        assertFalse(CalcInputField.ABILITY in held.unknownFields)

        val gone = payload(input().copy(foeIntel = FoeIntel(0, item = FoeItemIntel(200, held = false)))).foe
        assertEquals(CalcInputPreparation.NO_ITEM, gone.item)
        assertFalse(CalcInputField.ITEM in gone.unknownFields)
    }

    @Test
    fun intelForAnotherSlotIsIgnored() {
        assertTrue(payload(input().copy(foeIntel = FoeIntel(3, listOf(FoeMoveIntel(242, 1))))).foe.revealedMoveIds.isEmpty())
    }

    @Test
    fun foeSpreadIsABoundedRangeUnrelatedToItsRealSpread() {
        val scenario = BattleWhatIf(payload())
        val (frail, bulky) = scenario.foeBounds(MoveCategory.PHYSICAL).map { it.defender }
        assertEquals(StatBlock(), frail.ivs)
        assertEquals(StatBlock(), frail.evs)
        assertEquals("Lonely", frail.nature)
        assertEquals(31, bulky.ivs!!.def)
        assertEquals(252, bulky.evs!!.def)
        assertEquals("Bold", bulky.nature)
        assertEquals("Naughty" to "Calm", scenario.foeBounds(MoveCategory.SPECIAL).map { it.defender.nature }.let { it[0] to it[1] })
        listOf(frail, bulky).forEach {
            assertNull(it.item)
            assertEquals(BattleCalcHandoff.NEUTRAL_ABILITY, it.ability)
            assertEquals(CalcInputOrigin.MANUAL, it.origin)
        }
        assertTrue(scenario.assumptions().any { it.contains("IVs, EVs and nature are hidden") })
        assertTrue(scenario.assumptions().any { it.contains("item not revealed") })

        val realSpreadChanged = payload(input().copy(foe = fixtureMon(
            species = 130, pid = 1L, level = 44, moves = listOf(127, 242, 349, 89), iv = 3, ev = 4, natureName = "Timid"
        )))
        assertEquals(scenario.foeBounds(MoveCategory.PHYSICAL), BattleWhatIf(realSpreadChanged).foeBounds(MoveCategory.PHYSICAL))
    }

    @Test
    fun switchingToTheBenchDropsStagesAndReturningRestoresThem() {
        val start = BattleWhatIf(payload())
        assertEquals(2, start.attackerState().boosts!!.spa)
        val benched = start.withAttacker(1)
        assertEquals("Blastoise", benched.attackerState().species)
        assertEquals(StatStages(), benched.attackerStages)
        assertEquals(StatStages(spa = 2, atk = -1), benched.withAttacker(0).attackerStages)
        assertEquals("an unknown slot changes nothing", start, start.withAttacker(5))
    }

    @Test
    fun editsChangeTheRequestButNotTheSnapshot() {
        val start = BattleWhatIf(payload())
        val edited = start.copy(weather = "Sun", isReflect = true, defenderStages = StatStages(def = -2))
        assertEquals("Sun", edited.fieldInput().weather)
        assertTrue(edited.fieldInput().defenderSide!!.isReflect)
        assertEquals(-2, edited.foeBounds(MoveCategory.PHYSICAL).first().defender.boosts!!.def)
        assertEquals("Rain", edited.payload.field.weather)
    }

    @Test
    fun calculatorAcceptsTheHypotheticalForActiveAndBench() {
        val start = BattleWhatIf(payload(input().copy(party = listOf(charizard, bench))))
        listOf(start to "Flamethrower", start.withAttacker(1) to "Surf").forEach { (scenario, move) ->
            scenario.foeBounds(MoveCategory.SPECIAL).forEach { bound ->
                val outcome = CalcRequestBoundary.build(
                    profile = fixtureProfile(), trust = fixtureTrust(),
                    attacker = scenario.attackerState(), defender = bound.defender,
                    move = CalcMoveInput(name = move, isCrit = true), field = scenario.fieldInput()
                )
                assertTrue("$move refused: $outcome", outcome is CalcRequestOutcome.Ready)
            }
        }
    }

    @Test
    fun unmodelledAttackerItemIsDroppedAndDisclosed() {
        val attacker = payload(input().copy(
            party = listOf(charizard, fixtureMon(species = 9, pid = 101L, heldItem = 200))
        )).attackers.first { it.partySlot == 1 }
        assertNull(attacker.participant.item)
        assertTrue(attacker.notes.toString(), attacker.notes.any { it.contains("Leftovers isn't applied") })
    }

    @Test
    fun unreadFieldAndStagesAreDisclosedNotInvented() {
        val scenario = BattleWhatIf(payload(input().copy(
            livePlayerBattler = null, liveEnemyBattler = null, playerStages = null, foeStages = null
        )))
        assertNull(scenario.weather)
        assertTrue(CalcInputField.BOOSTS in scenario.payload.foe.unknownFields)
        val notes = scenario.assumptions().joinToString("\n")
        listOf("weather unknown", "screens unknown", "Foe stat stages not read", "Your stat stages not read").forEach {
            assertTrue("missing '$it' in\n$notes", notes.contains(it))
        }
    }

    @Test
    fun activeTerrainIsDisclosedAndDoublesIsFlagged() {
        val base = input()
        val terrain = payload(base.copy(liveEnemyBattler = base.liveEnemyBattler!!.copy(fieldStatuses = 4),
            livePlayerBattler = base.livePlayerBattler!!.copy(fieldStatuses = 4)))
        assertTrue(terrain.field.notes.any { it.contains("Terrain") })
        assertEquals(CalcGameTypes.DOUBLES, payload(base.copy(opponentBattlers = 2)).field.gameType)
    }

    @Test
    fun missingOrUnverifiedLiveStateFailsClosed() {
        val base = input()
        assertTrue(reason(base.copy(trust = RuntimeRomTrust())).contains("verified"))
        val partyOnly = fixtureProfile().copy(battleStateReadVerified = false)
        assertTrue(reason(base.copy(trust = fixtureTrust(partyOnly))).contains("verified"))
        assertEquals("No battle in progress", reason(base.copy(inBattle = false)))
        assertTrue(reason(base.copy(activePlayerSlot = -1)).contains("Your active"))
        assertTrue(reason(base.copy(foe = null)).contains("opponent"))
        assertTrue(reason(base.copy(foeSlot = null)).contains("opponent"))
        assertTrue(reason(base.copy(party = listOf(fixtureMon(hp = 0)))).contains("fainted"))
    }

    @Test
    fun faintedAndEggMembersAreNotOffered() {
        val party = listOf(charizard, fixtureMon(pid = 5L, hp = 0), fixtureMon(pid = 6L, isEgg = true), bench)
        assertEquals(listOf(0, 3), payload(input().copy(party = party)).attackers.map { it.partySlot })
    }

    @Test
    fun rangeLineReportsBothEndsAndSurvivesUnknownMaxHp() {
        assertEquals("Frailest: 80-95 HP (61-73%)", CalcTabScreenView.whatIfRangeLine("Frailest", 80, 95, 130))
        assertEquals("Frailest: 80-95 HP", CalcTabScreenView.whatIfRangeLine("Frailest", 80, 95, 0))
    }

    // --- Active battler -----------------------------------------------------------------------

    @Test
    fun selectedAttackerMustBeAHatchedPokemonOnTheField() {
        val egg = fixtureMon(pid = 6L, isEgg = true)
        val base = input().copy(livePlayerBattler = null)
        assertEquals(BattleCalcHandoff.NOT_ON_FIELD, reason(base.copy(party = listOf(charizard, egg), activePlayerSlot = 1)))
        assertEquals("the live battler is slot 0", BattleCalcHandoff.NOT_ON_FIELD, reason(input().copy(activePlayerSlot = 1)))
        val observed = BattlerRuntimeObservation(
            HnsBattlerRuntimeState(status = HnsBattlerRuntimeStatus.OBSERVED, partySlot = 0)
        )
        assertEquals(BattleCalcHandoff.NOT_ON_FIELD, reason(base.copy(activePlayerSlot = 1, playerBattlerState = observed)))
    }

    @Test
    fun effectiveBattleStateReplacesTheStoredPartyRecord() {
        val base = input()
        val live = base.livePlayerBattler!!.copy(
            attack = 111, defense = 112, speed = 113, spAttack = 114, spDefense = 115, hp = 77, maxHp = 160,
            status1 = 1 shl 6, type1 = 11, type2 = 11, moves = listOf(57, 0, 0, 0)
        )
        val attacker = payload(base.copy(livePlayerBattler = live)).attackers.first { it.partySlot == 0 }
        val state = attacker.participant
        assertEquals(CalcRawStats(111, 112, 113, 114, 115), state.unbound!!.stats)
        assertEquals(160, state.unbound!!.maxHp)
        assertEquals(listOf(PokemonType.WATER), state.unbound!!.types)
        assertEquals(77, state.curHP)
        assertEquals("par", state.status)
        assertEquals(listOf(57), attacker.moveIds)
        assertNull("the bench has no battle state", payload(base).attackers.first { it.partySlot == 1 }.participant.unbound)

        val unread = payload(base.copy(livePlayerBattler = live.copy(attack = 0))).attackers.first()
        assertNull(unread.participant.unbound)
        assertTrue(unread.notes.toString(), unread.notes.any { it.contains("battle stats not read") })
    }

    @Test
    fun transformedBattlersAreRefused() {
        val base = input()
        assertTrue(reason(base.copy(livePlayerBattler = base.livePlayerBattler!!.copy(species = 130))).startsWith("Your Pokémon has transformed"))
        assertTrue(reason(base.copy(liveEnemyBattler = base.liveEnemyBattler!!.copy(species = 6))).startsWith("The opponent has transformed"))
        val transformed = BattlerRuntimeObservation(HnsBattlerRuntimeState(
            status = HnsBattlerRuntimeStatus.OBSERVED, partySlot = 0, speciesId = 6, volatileTransformed = true
        ))
        assertTrue(reason(base.copy(playerBattlerState = transformed)).contains("transformed"))
    }

    // --- Through the shipped engine ----------------------------------------------------------

    private val root = generateSequence(File(checkNotNull(System.getProperty("user.dir")))) { it.parentFile }
        .first { File(it, "ci.sh").isFile }

    private fun requests(scenario: BattleWhatIf, move: String): List<DamageCalculationRequest> {
        val category = Gen3VanillaDataPack.getMoveByName(move)!!.category
        return scenario.foeBounds(category).map { bound ->
            val outcome = CalcRequestBoundary.build(
                profile = fixtureProfile(), trust = fixtureTrust(), attacker = scenario.attackerState(),
                defender = bound.defender, move = CalcMoveInput(name = move), field = scenario.fieldInput()
            ) as CalcRequestOutcome.Ready
            scenario.withEffectiveStats(outcome.verdict).request!!
        }
    }

    private fun maxDamage(scenario: BattleWhatIf, move: String): List<Int> =
        requests(scenario, move).map { runShippedCalculator(it).maxDamage }

    @Test
    fun unrevealedLanturnDoesNotGetVoltAbsorb() {
        // National 171 has the same internal ID in Gen III; its first listed ability is Volt Absorb.
        val lanturn = fixtureMon(species = 171, pid = 9L)
        fun scenario(intel: FoeIntel?) = BattleWhatIf(payload(input().copy(
            foe = lanturn, foeIntel = intel,
            liveEnemyBattler = fixtureBattler(lanturn, battlerIndex = 1, ability = 10)
        )))
        val hidden = scenario(null)
        assertEquals("Lanturn", hidden.payload.foe.speciesName)
        assertTrue(hidden.assumptions().any { it.contains("ability not revealed, no effect assumed") })
        maxDamage(hidden, "Thunderbolt").forEach { assertTrue("$it", it > 0) }
        assertEquals("once revealed it counts", listOf(0, 0), maxDamage(scenario(FoeIntel(0, abilityId = 10)), "Thunderbolt"))

        val illuminate = scenario(FoeIntel(0, abilityId = 35))
        assertTrue(illuminate.assumptions().any { it.contains("Illuminate isn't applied") })
        assertEquals("an ability with no effect isn't swapped for Volt Absorb",
            maxDamage(hidden, "Thunderbolt"), maxDamage(illuminate, "Thunderbolt"))
    }

    @Test
    fun effectiveStatsReachTheEngine() {
        val base = input()
        fun scenario(spAttack: Int) = BattleWhatIf(payload(base.copy(
            livePlayerBattler = base.livePlayerBattler!!.copy(spAttack = spAttack)
        )))
        // Lv50 Charizard, 31 IV, 85 EV, Modest: (2*109+31+21)*50/100+5 = 140, +10% = 154.
        val derived = BattleWhatIf(payload(base.copy(livePlayerBattler = null)))
        assertEquals("same stats, same damage as the engine's own", maxDamage(derived.copy(weather = "Rain", isLightScreen = true), "Flamethrower"),
            maxDamage(scenario(154), "Flamethrower"))
        maxDamage(scenario(308), "Flamethrower").zip(maxDamage(scenario(154), "Flamethrower")).forEach { (high, low) ->
            assertTrue("$high vs $low", high > low * 3 / 2)
        }
    }

    @Test
    fun hypotheticalFoeUsesGen3BaseStats() {
        // Pikachu's base Defense is 30 in Gen III and 40 in the later-generation species table.
        val attacker = fixtureMon(species = 6, pid = 100L, moves = listOf(163, 0, 0, 0), iv = 31)
        val pikachu = fixtureMon(species = 25, pid = 1L)
        val scenario = BattleWhatIf(payload(input().copy(
            party = listOf(attacker), playerStages = StatStages(), foe = pikachu, foeStages = StatStages(),
            foeIntel = null,
            // (2*84+31)*50/100+5 = 104 Attack.
            livePlayerBattler = fixtureBattler(attacker, ability = 66).copy(attack = 104),
            liveEnemyBattler = fixtureBattler(pikachu, battlerIndex = 1, ability = 9)
        )))
        val requests = requests(scenario, "Slash")
        requests.forEach {
            assertEquals("the attacker keeps its live stats", 104, it.vanillaLiveBattleState!!.attackerRawStats.attack)
            val defender = JSONObject(buildCalcRequestJson(it)).getJSONObject("defender")
            assertFalse("$defender", defender.has("rawStats") || defender.has("overrides"))
        }
        assertEquals(listOf(89 to 105, 31 to 37), requests.map(::runShippedCalculator).map { it.minDamage to it.maxDamage })
    }

    // --- Unbound's own numbering --------------------------------------------------------------

    private val unboundProfile = ProfileLoader.parseProfile(File(root, "app/src/main/assets/profiles/unbound.json").readText())

    @Test
    fun unboundItemsAndAbilitiesUseUnboundsOwnIds() {
        mapOf(215 to "Charcoal", 494 to "Assault Vest", 495 to "Eviolite", 496 to "Fist Plate").forEach { (id, name) ->
            assertEquals(name, BattleCalcHandoff.itemName(unboundProfile, id))
        }
        assertEquals("Volt Absorb", BattleCalcHandoff.abilityName(unboundProfile, 10))
        assertNull(BattleCalcHandoff.abilityName(unboundProfile, 0))
        assertNull(BattleCalcHandoff.itemName(unboundProfile, 60_000))

        val mine = fixtureMon(species = 6, pid = 100L, heldItem = 215)
        val ready = payload(input().copy(
            profile = unboundProfile, dataPack = UnboundDataPack,
            trust = fixtureTrust(unboundProfile, unboundProfile.sha256Hashes.single()),
            party = listOf(mine),
            livePlayerBattler = fixtureBattler(mine, ability = 66).copy(typeEncoding = LiveBattlerTypeEncoding.CFRU, type3 = 20),
            liveEnemyBattler = null,
            foeIntel = FoeIntel(0, item = FoeItemIntel(494, held = true), abilityId = 10)
        ))
        val attacker = ready.attackers.single().participant
        assertEquals("Charcoal", attacker.item)
        assertEquals("Blaze", attacker.ability)
        assertEquals("Assault Vest", ready.foe.item)
        assertEquals("Volt Absorb", ready.foe.ability)
        val defender = BattleWhatIf(ready).foeBounds(MoveCategory.SPECIAL).first().defender
        assertEquals("Assault Vest" to "Volt Absorb", defender.item to defender.ability)
    }

    // --- Through the view model --------------------------------------------------------------

    @Test
    fun handoffOpensCalcAndIsDroppedWhenTheBattleEnds() {
        val core = FakeBattleCore().apply { party = arrayOf(charizard, bench); enemies = arrayOf(gyarados) }
        val vm = liveViewModel(core)
        assertEquals("No battle in progress", vm.sendBattleToCalc())
        assertNull(vm.battleCalcHandoff.value)

        repeat(3) { vm.pollTick() }
        assertNull(vm.sendBattleToCalc())
        assertEquals(CompanionTab.CALC, vm.selectedTab.value)
        val snapshot = vm.battleCalcHandoff.value
        assertNotNull(snapshot)
        assertEquals("Gyarados", snapshot!!.foe.speciesName)
        assertEquals(vm.battleSessionId, snapshot.battleSession)

        core.presence = 0
        repeat(3) { vm.pollTick() }
        assertNull(vm.battleCalcHandoff.value)
    }

    @Test
    fun staleBattleIsRefusedBetweenACoreResetAndTheNextPoll() {
        val core = FakeBattleCore()
        val vm = liveViewModel(core)
        repeat(3) { vm.pollTick() }
        // The generation advances here; nothing has cleared the old battle's observations yet.
        core.resetCore()
        assertTrue(vm.isInBattle.value)
        assertTrue(vm.sendBattleToCalc()!!.contains("updating"))
        assertNull(vm.battleCalcHandoff.value)

        repeat(3) { vm.pollTick() }
        assertNull("the battle read after the reset is fine", vm.sendBattleToCalc())
    }

    @Test
    fun stabilizedPresenceIsNotEnoughForAHandoff() {
        val core = FakeBattleCore()
        val vm = liveViewModel(core)
        repeat(3) { vm.pollTick() }
        core.presence = -1
        vm.pollTick()
        assertTrue("an unreadable sample keeps the battle open", vm.isInBattle.value)
        assertTrue(vm.sendBattleToCalc()!!.contains("updating"))
        assertNull(vm.battleCalcHandoff.value)
    }

    @Test
    fun doublesSelectionOnTheBenchIsRefused() {
        val doubles = HnsDoublesRuntimeState(4, 0, listOf(0, 0), false, (0..3).map {
            HnsDoublesBattler(it, it, it / 2, 100, 6, 0, 0, false, false, false, 0, 0, 0)
        })
        val core = FakeBattleCore().apply {
            party = Array(3) { fixtureMon(pid = 100L + it, isEgg = it == 2) }
            enemies = Array(2) { fixtureMon(pid = 1L + it) }
            hnsBattlers = (0..3).map {
                HnsBattlerRuntimeState(
                    status = HnsBattlerRuntimeStatus.OBSERVED, battlerIndex = it, partySlot = it / 2,
                    speciesId = 6, doubles = doubles
                )
            }
        }
        val vm = liveViewModel(core)
        repeat(3) { vm.pollTick() }
        vm.selectHnsEnemyBattler(1)
        vm.selectMember(2)
        assertEquals(BattleCalcHandoff.NOT_ON_FIELD, vm.sendBattleToCalc())
        assertNull(vm.battleCalcHandoff.value)
        vm.selectMember(1)
        assertNull(vm.sendBattleToCalc())
        assertEquals(1, vm.battleCalcHandoff.value!!.activeSlot)
    }

    @Test
    fun handoffIsDroppedOnRomSwitchAndRefusedWithoutTrust() {
        val core = FakeBattleCore()
        val vm = liveViewModel(core)
        repeat(3) { vm.pollTick() }
        assertNull(vm.sendBattleToCalc())
        startSession(vm, core, fixtureProfile(OTHER_SHA), OTHER_SHA)
        assertNull(vm.battleCalcHandoff.value)
        vm.setProfile(fixtureProfile())
        assertTrue(vm.sendBattleToCalc()!!.contains("verified"))
    }
}
