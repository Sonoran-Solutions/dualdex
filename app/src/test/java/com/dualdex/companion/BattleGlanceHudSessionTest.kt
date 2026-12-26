package com.dualdex.companion

import com.dualdex.battle.BattleUiSnapshot
import com.dualdex.companion.ui.glanceHudInputs
import com.dualdex.companion.ui.isDoublesBattle
import com.dualdex.pokemon.ParsedPokemon
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Battle state the glance HUD needs from the session because the HUD itself is often hidden. */
class BattleGlanceHudSessionTest {
    private val vm = CompanionViewModel()
    private val team = listOf(mon(16), mon(9), mon(3))
    private fun revealed() = vm.foeTeam.value.filter { it.revealed }.map { it.slot }

    @Test
    fun `a foe revealed while no hud is showing is still known when it reopens`() {
        vm.updateEnemyParty(team)
        vm.setActiveEnemyMemberIndex(0)
        assertEquals(listOf(0), revealed())

        // No view observes any of this: foe 1 comes in, is withdrawn alive, and foe 2 follows.
        vm.setActiveEnemyMemberIndex(1)
        vm.setActiveEnemyMemberIndex(-1)
        vm.setActiveEnemyMemberIndex(2)

        assertEquals(listOf(0, 1, 2), revealed())
        assertEquals(2, vm.foeTeam.value.single { it.active }.slot)
    }

    @Test
    fun `reveals end with the battle and never leak into a rematch`() {
        vm.updateEnemyParty(team)
        vm.setActiveEnemyMemberIndex(1)
        vm.setIsInBattle(false)
        assertTrue(vm.foeTeam.value.isEmpty())

        vm.updateEnemyParty(team)
        assertEquals(3, vm.foeTeam.value.size)
        assertTrue(revealed().isEmpty())
    }

    @Test
    fun `clearing live memory drops the foe team`() {
        vm.updateEnemyParty(team)
        vm.setActiveEnemyMemberIndex(1)
        vm.clearLiveMemoryObservations()
        assertTrue(vm.foeTeam.value.isEmpty())
    }

    @Test
    fun `a count-only change to doubles re-renders the hud and withholds singles advice`() {
        vm.updateEnemyParty(team)
        vm.setActiveEnemyMemberIndex(0)
        vm.updateBattleUiSnapshot(BattleUiSnapshot(playerBattlerCount = 1))
        var emissions = 0
        val scope = CoroutineScope(Dispatchers.Unconfined)
        try {
            glanceHudInputs(vm).forEach { flow -> scope.launch { flow.collect { emissions++ } } }
            val initial = emissions
            assertFalse(isDoublesBattle(vm))

            // The menu cursor alone is no reason to render.
            vm.updateBattleUiSnapshot(BattleUiSnapshot(playerBattlerCount = 1, selectedMoveIndex = 2))
            assertEquals(initial, emissions)

            vm.updateBattleUiSnapshot(BattleUiSnapshot(playerBattlerCount = 2, selectedMoveIndex = 2))
            assertEquals(initial + 1, emissions)
            assertTrue(isDoublesBattle(vm))
        } finally {
            scope.cancel()
        }
    }

    private fun mon(species: Int) = ParsedPokemon(
        isValid = true, isEmpty = false, pid = species.toLong(), tid = 1, sid = 2, nickname = "", otName = "Foe",
        species = species, heldItem = 0, level = 50, nature = 0, natureName = "Hardy", isShiny = false,
        abilitySlot = 0, isEgg = false, friendship = 0, experience = 0L,
        hpIv = 0, attackIv = 0, defenseIv = 0, speedIv = 0, spAttackIv = 0, spDefenseIv = 0,
        hpEv = 0, attackEv = 0, defenseEv = 0, speedEv = 0, spAttackEv = 0, spDefenseEv = 0,
        moves = intArrayOf(33, 0, 0, 0), pp = intArrayOf(35, 0, 0, 0), currentHp = 100, maxHp = 100,
        attack = 50, defense = 50, speed = 50, spAttack = 50, spDefense = 50, statusCondition = 0L
    )
}
