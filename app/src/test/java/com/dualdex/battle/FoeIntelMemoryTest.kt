package com.dualdex.battle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FoeIntelMemoryTest {
    private val secretMoves = listOf(89, 242, 349, 157)

    private fun foe(
        pp: List<Int> = listOf(10, 15, 20, 10),
        pid: Long = 1L,
        moves: List<Int> = secretMoves,
        item: Int = 0,
        hp: Int = 150,
        isValid: Boolean = true
    ) = fixtureMon(species = 130, pid = pid, moves = moves, pp = pp, heldItem = item, hp = hp, isValid = isValid)

    private fun name(id: Int) = mapOf(89 to "Earthquake", 242 to "Crunch").getOrDefault(id, "LEAK$id")

    @Test
    fun nothingIsRevealedUntilPpActuallyDrops() {
        val memory = FoeIntelMemory()
        repeat(3) {
            val intel = memory.observe(1L, mapOf(0 to foe())).getValue(0)
            assertTrue(intel.moves.isEmpty())
            assertEquals("Seen: ? · ? · ? · ?", intel.seenMovesLabel(::name))
        }
    }

    @Test
    fun ppDropsRevealMovesInTheOrderTheyWereSeen() {
        val memory = FoeIntelMemory()
        memory.observe(1L, mapOf(0 to foe()))
        memory.observe(1L, mapOf(0 to foe(pp = listOf(9, 15, 20, 10))))
        val intel = memory.observe(1L, mapOf(0 to foe(pp = listOf(7, 14, 20, 10)))).getValue(0)

        assertEquals(listOf(FoeMoveIntel(89, ppUsed = 3), FoeMoveIntel(242, ppUsed = 1)), intel.moves)
        assertEquals("Seen: Earthquake · Crunch · ? · ?", intel.seenMovesLabel(::name))
    }

    @Test
    fun publishedIntelNeverMentionsUnrevealedMoves() {
        val memory = FoeIntelMemory()
        memory.observe(1L, mapOf(0 to foe()))
        val intel = memory.observe(1L, mapOf(0 to foe(pp = listOf(9, 15, 20, 10)))).getValue(0)

        val published = intel.toString() + intel.seenMovesLabel(::name)
        listOf(242, 349, 157).forEach { assertFalse("leaked move $it: $published", published.contains("$it")) }
    }

    @Test
    fun restoredPpAndChangedMovesetsAreNotUse() {
        val memory = FoeIntelMemory()
        memory.observe(1L, mapOf(0 to foe(pp = listOf(1, 15, 20, 10))))
        memory.observe(1L, mapOf(0 to foe(pp = listOf(10, 15, 20, 10))))
        val changed = memory.observe(1L, mapOf(0 to foe(moves = listOf(1, 2, 3, 4), pp = listOf(1, 1, 1, 1))))
        assertTrue(changed.getValue(0).moves.isEmpty())
    }

    @Test
    fun intelSurvivesSwitchingOutAndBackInTheSameBattle() {
        val memory = FoeIntelMemory()
        val other = foe(pid = 2L, moves = listOf(5, 6, 7, 8))
        memory.observe(1L, mapOf(0 to foe()))
        memory.observe(1L, mapOf(0 to foe(pp = listOf(9, 15, 20, 10))))
        assertTrue(memory.observe(1L, mapOf(1 to other)).getValue(1).moves.isEmpty())
        val back = memory.observe(1L, mapOf(0 to foe(pp = listOf(9, 15, 20, 10)))).getValue(0)
        assertEquals(listOf(89), back.moves.map { it.moveId })
    }

    @Test
    fun aDifferentPokemonInTheSameSlotStartsUnknown() {
        val memory = FoeIntelMemory()
        memory.observe(1L, mapOf(0 to foe()))
        memory.observe(1L, mapOf(0 to foe(pp = listOf(9, 15, 20, 10))))
        assertTrue(memory.observe(1L, mapOf(0 to foe(pid = 9L, pp = listOf(1, 1, 1, 1)))).getValue(0).moves.isEmpty())
    }

    @Test
    fun aNewBattleSessionWipesEverythingEvenForAnIdenticalFoe() {
        val memory = FoeIntelMemory()
        memory.observe(1L, mapOf(0 to foe()))
        memory.observe(1L, mapOf(0 to foe(pp = listOf(9, 15, 20, 10))))
        assertTrue(memory.observe(2L, mapOf(0 to foe(pp = listOf(8, 15, 20, 10)))).getValue(0).moves.isEmpty())
    }

    @Test
    fun invalidReadsNeitherRevealNorDisturbTheBaseline() {
        val memory = FoeIntelMemory()
        memory.observe(1L, mapOf(0 to foe()))
        assertTrue(memory.observe(1L, mapOf(0 to foe(pp = listOf(0, 0, 0, 0), isValid = false))).isEmpty())
        val intel = memory.observe(1L, mapOf(0 to foe(pp = listOf(9, 15, 20, 10)))).getValue(0)
        assertEquals(listOf(FoeMoveIntel(89, 1)), intel.moves)
    }

    @Test
    fun heldItemStaysHiddenUntilTheBattleChangesIt() {
        val memory = FoeIntelMemory()
        val held = memory.observe(1L, mapOf(0 to foe(item = 200))).getValue(0)
        assertNull(held.item)
        assertFalse(held.toString().contains("200"))

        val consumed = memory.observe(1L, mapOf(0 to foe(item = 0))).getValue(0)
        assertEquals(FoeItemIntel(200, held = false), consumed.item)
    }

    @Test
    fun knockOffIsSeenThroughTheLiveBattlerEvenThoughThePartyItemStays() {
        val memory = FoeIntelMemory()
        fun poll(live: Int?) = memory.observe(1L, mapOf(0 to foe(item = 200))) { _, _ -> FoeBattlerWords(live, null) }
            .getValue(0)
        assertNull(poll(200).item)
        assertNull("an unread word is not a lost item", poll(null).item)
        assertEquals(FoeItemIntel(200, held = false), poll(0).item)
        assertEquals("a swapped-in item is known", FoeItemIntel(217, held = true), poll(217).item)
    }

    @Test
    fun abilityIsKnownOnlyAfterItChangesOnTheFieldAndForgottenOnSwitch() {
        val memory = FoeIntelMemory()
        fun poll(slot: Int, ability: Int) =
            memory.observe(1L, mapOf(slot to foe(pid = slot + 1L))) { _, _ -> FoeBattlerWords(null, ability) }
                .getValue(slot)
        assertNull(poll(0, 22).abilityId)
        assertEquals(15, poll(0, 15).abilityId)
        poll(1, 50)
        assertNull("returning restores an ability that was never shown", poll(0, 22).abilityId)
    }

    @Test
    fun hpIsPublishedAsAPercentageOnly() {
        val memory = FoeIntelMemory()
        assertEquals(100, memory.observe(1L, mapOf(0 to foe())).getValue(0).hpPercent)
        assertEquals(1, memory.observe(1L, mapOf(0 to foe(hp = 1))).getValue(0).hpPercent)
        assertEquals(0, memory.observe(1L, mapOf(0 to foe(hp = 0))).getValue(0).hpPercent)
    }

    // --- Through the real poll ---------------------------------------------------------------

    private fun revealed(): Pair<FakeBattleCore, com.dualdex.companion.CompanionViewModel> {
        val core = FakeBattleCore().apply { enemies = arrayOf(foe(), foe(pid = 2L)) }
        val vm = liveViewModel(core)
        repeat(3) { vm.pollTick() }
        assertTrue(vm.isInBattle.value)
        assertTrue(vm.foeIntel.value.getValue(0).moves.isEmpty())
        core.enemies = arrayOf(foe(pp = listOf(9, 15, 20, 10)), foe(pid = 2L))
        vm.pollTick()
        assertEquals(listOf(89), vm.foeIntel.value.getValue(0).moves.map { it.moveId })
        return core to vm
    }

    @Test
    fun pollPublishesOnlyTheActiveFoe() {
        val (_, vm) = revealed()
        assertEquals("benched foes must not be observed", setOf(0), vm.foeIntel.value.keys)
    }

    @Test
    fun battleEndAndRematchStartFromNothing() {
        val (core, vm) = revealed()
        core.presence = 0
        repeat(3) { vm.pollTick() }
        assertFalse(vm.isInBattle.value)
        assertTrue(vm.foeIntel.value.isEmpty())

        core.presence = 1
        repeat(3) { vm.pollTick() }
        assertTrue(vm.isInBattle.value)
        assertTrue(vm.foeIntel.value.getValue(0).moves.isEmpty())
    }

    @Test
    fun romSwitchWipesIntel() {
        val (core, vm) = revealed()
        startSession(vm, core, fixtureProfile(OTHER_SHA), OTHER_SHA)
        assertTrue(vm.foeIntel.value.isEmpty())
    }

    @Test
    fun droppedTrustWipesIntel() {
        val (_, vm) = revealed()
        vm.setProfile(fixtureProfile())
        assertFalse(vm.runtimeRomTrust.value.mayReadBattleState)
        assertTrue(vm.foeIntel.value.isEmpty())
    }

    @Test
    fun clearingLiveObservationsAsAStateLoadDoesWipesIntel() {
        val (_, vm) = revealed()
        vm.clearLiveMemoryObservations()
        assertTrue(vm.foeIntel.value.isEmpty())
    }

    @Test
    fun unprovenBattleLayoutNeverFeedsTheMemory() {
        val core = FakeBattleCore().apply { enemies = arrayOf(foe()) }
        val vm = liveViewModel(core, profile = fixtureProfile().copy(battleStateReadVerified = false))
        repeat(3) { vm.pollTick() }
        core.enemies = arrayOf(foe(pp = listOf(9, 15, 20, 10)))
        repeat(3) { vm.pollTick() }
        assertNotNull(vm.playerParty.value.firstOrNull())
        assertTrue(vm.foeIntel.value.isEmpty())
    }
}
