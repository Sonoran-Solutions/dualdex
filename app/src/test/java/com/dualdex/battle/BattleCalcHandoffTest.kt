package com.dualdex.battle

import com.dualdex.calculator.CalcGameTypes
import com.dualdex.calculator.CalcInputField
import com.dualdex.calculator.CalcInputOrigin
import com.dualdex.calculator.CalcInputPreparation
import com.dualdex.calculator.CalcMoveInput
import com.dualdex.calculator.CalcRequestBoundary
import com.dualdex.calculator.CalcRequestOutcome
import com.dualdex.calculator.StatBlock
import com.dualdex.companion.CompanionTab
import com.dualdex.companion.ui.CalcTabScreenView
import com.dualdex.pokemon.Gen3VanillaDataPack
import com.dualdex.pokemon.MoveCategory
import com.dualdex.romhack.RuntimeRomTrust
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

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
            assertNull(it.ability)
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
