package com.dualdex.companion.ui

import com.dualdex.companion.CompanionViewModel
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.pokemon.PokemonType
import com.dualdex.pokemon.hns.HeartAndSoul205DataPack
import com.dualdex.pokemon.hns.HnsChallengeField
import com.dualdex.pokemon.hns.HnsChallengeSettingsSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TeamSynergyBindKeyTest {
    private val visual = CompanionViewModel.SessionVisualSnapshot(null, HeartAndSoul205DataPack, 1L)

    private fun zapdos(heldItem: Int = 0, currentHp: Int = 1) = ParsedPokemon(
        isValid = true, isEmpty = false, pid = 1L, tid = 1, sid = 2, nickname = "", otName = "",
        species = 145, heldItem = heldItem, level = 50, nature = 0, natureName = "Hardy", isShiny = false,
        abilitySlot = 0, isEgg = false, friendship = 70, experience = 0, hpIv = 0, attackIv = 0,
        defenseIv = 0, speedIv = 0, spAttackIv = 0, spDefenseIv = 0, hpEv = 0, attackEv = 0,
        defenseEv = 0, speedEv = 0, spAttackEv = 0, spDefenseEv = 0, moves = IntArray(4),
        pp = IntArray(4), currentHp = currentHp, maxHp = 1, attack = 1, defense = 1, speed = 1,
        spAttack = 1, spDefense = 1, statusCondition = 0L
    )

    private fun key(legendary: Boolean?, mon: ParsedPokemon = zapdos()) = TeamSynergyBindKey.of(
        listOf(mon),
        visual,
        HnsChallengeSettingsSnapshot(
            txModeLegendaryAbilities = HnsChallengeField(observed = legendary != null, raw = if (legendary == true) 1 else 0)
        )
    )

    @Test
    fun legendaryAbilitiesSettingInvalidatesTheAnalysis() {
        val keys = listOf(key(null), key(true), key(false))
        assertEquals("each observed state is its own key", 3, keys.toSet().size)
        assertEquals(key(true), key(true))

        val members = keys.map { it.analyze(listOf(zapdos())).members.single() }
        assertEquals(listOf(null, "LIGHTNING ROD", "PRESSURE"), members.map { it.ability })
        assertEquals(listOf(1.0, 0.0, 1.0), members.map { it.incoming.getValue(PokemonType.ELECTRIC) })
        assertNull("no snapshot is the same as unobserved", TeamSynergyBindKey.of(listOf(zapdos()), visual, null).legendaryAbilities)
    }

    @Test
    fun heldItemInvalidatesButHpDoesNot() {
        assertNotEquals(key(true), key(true, zapdos(heldItem = 250)))
        assertEquals(key(true), key(true, zapdos(currentHp = 0)))
    }
}
