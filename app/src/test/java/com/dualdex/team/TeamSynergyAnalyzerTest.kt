package com.dualdex.team

import com.dualdex.pokemon.DeclaredAbility
import com.dualdex.pokemon.GameDataPack
import com.dualdex.pokemon.Gen3VanillaDataPack
import com.dualdex.pokemon.ModernDataPack
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.pokemon.PokemonType
import com.dualdex.pokemon.PokemonType.*
import com.dualdex.pokemon.hns.HeartAndSoul205DataPack
import com.dualdex.pokemon.rowe.RoweDataPack
import com.dualdex.pokemon.unbound.UnboundDataPack
import com.dualdex.pokemon.unbound.UnboundSpeciesTable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TeamSynergyAnalyzerTest {

    /** [base] with a declared ability for slot 0 of the listed species. */
    private class AbilityPack(
        private val base: GameDataPack,
        private val abilities: Map<Int, String>,
        override val generation: Int = base.generation
    ) : GameDataPack by base {
        override fun getDeclaredAbilityForSlot(id: Int, slot: Int): DeclaredAbility =
            abilities[id]?.takeIf { slot == 0 }?.let { DeclaredAbility.Declared(1, it) } ?: DeclaredAbility.Absent
    }

    private fun mon(
        species: Int,
        vararg moves: Int,
        name: String = "",
        egg: Boolean = false,
        empty: Boolean = false,
        valid: Boolean = true,
        slot: Int = 0,
        slotKnown: Boolean = true
    ) = ParsedPokemon(
        isValid = valid, isEmpty = empty, pid = species.toLong(), tid = 1, sid = 2,
        nickname = name, otName = "", species = species, heldItem = 0,
        level = 50, nature = 0, natureName = "Hardy", isShiny = false, abilitySlot = slot,
        isEgg = egg, friendship = 70, experience = 0, hpIv = 0, attackIv = 0,
        defenseIv = 0, speedIv = 0, spAttackIv = 0, spDefenseIv = 0, hpEv = 0,
        attackEv = 0, defenseEv = 0, speedEv = 0, spAttackEv = 0, spDefenseEv = 0,
        moves = moves.copyOf(4), pp = intArrayOf(0, 0, 0, 0), currentHp = 1,
        maxHp = 1, attack = 1, defense = 1, speed = 1, spAttack = 1, spDefense = 1,
        statusCondition = 0L, abilitySlotKnown = slotKnown
    )

    private fun TeamSynergyReport.defense(type: PokemonType) = defense.first { it.attackType == type }
    private fun TeamSynergyReport.offense(type: PokemonType) = offense.first { it.defendType == type }
    private fun TeamSynergyReport.has(kind: SynergyAlertKind, type: PokemonType) =
        alerts.any { it.kind == kind && it.attackType == type }

    private fun incoming(attack: PokemonType, species: Int, ability: String?, base: GameDataPack = HNS): Double {
        val pack = if (ability == null) AbilityPack(base, emptyMap()) else AbilityPack(base, mapOf(species to ability))
        return TeamSynergyAnalyzer.analyze(listOf(mon(species)), pack).members.single().incoming.getValue(attack)
    }

    // ---- Party shape -----------------------------------------------------------------------

    @Test
    fun emptyEggOnlyAndInvalidPartiesProduceAnEmptyReport() {
        val parties = listOf(
            emptyList(),
            listOf(mon(METAGROSS, egg = true)),
            listOf(mon(METAGROSS, empty = true), mon(METAGROSS, valid = false))
        )
        for (party in parties) {
            val report = TeamSynergyAnalyzer.analyze(party, HNS)
            assertTrue(report.isEmpty)
            assertEquals(0, report.unresolvedCount)
            assertTrue(report.alerts.isEmpty() && report.recommendations.isEmpty() && report.unaddressedTypes.isEmpty())
        }
    }

    @Test
    fun singleMemberPartyCountsOnlyThatMember() {
        val report = TeamSynergyAnalyzer.analyze(listOf(mon(GARCHOMP, EARTHQUAKE), mon(CHARIZARD, egg = true)), HNS)
        assertEquals(listOf("Garchomp"), report.members.map { it.name })
        assertTrue(report.defense.all {
            it.immuneCount + it.doubleResistCount + it.resistCount + it.neutralCount + it.weakCount + it.quadWeakCount == 1
        })
        assertEquals(1, report.defense(ICE).quadWeakCount)
        assertEquals(1, report.defense(ELECTRIC).immuneCount)
    }

    @Test
    fun fullPartyAggregatesEveryBucketAndBalance() {
        val party = listOf(GARCHOMP, CHARIZARD, METAGROSS, SNORLAX, VAPOREON, JOLTEON).map { mon(it) }
        val report = TeamSynergyAnalyzer.analyze(party, AbilityPack(HNS, emptyMap()))
        assertEquals(6, report.members.size)
        // Ice: Garchomp 4x; Charizard neutral (0.5 * 2); Metagross and Vaporeon resist; two neutral.
        val ice = report.defense(ICE)
        assertEquals(DefensiveSynergy(ICE, 0, 0, 2, 3, 0, 1), ice)
        assertEquals(0, ice.netBalance)
        // Ground: Charizard immune (+2); Metagross and Jolteon weak (-2).
        val ground = report.defense(GROUND)
        assertEquals(DefensiveSynergy(GROUND, 1, 0, 0, 3, 2, 0), ground)
        assertEquals(0, ground.netBalance)
    }

    @Test
    fun unresolvableSpeciesAreReportedNotGuessed() {
        val report = TeamSynergyAnalyzer.analyze(listOf(mon(60_000), mon(0), mon(METAGROSS)), HNS)
        assertEquals(1, report.members.size)
        assertEquals(2, report.unresolvedCount)

        val unverifiedForm = (1 until UnboundSpeciesTable.SPECIES_COUNT).first {
            UnboundDataPack.getSpecies(it)?.name?.endsWith(UnboundDataPack.FORM_UNVERIFIED_SUFFIX) == true
        }
        val unbound = TeamSynergyAnalyzer.analyze(listOf(mon(unverifiedForm)), UnboundDataPack)
        assertTrue(unbound.isEmpty)
        assertEquals(1, unbound.unresolvedCount)
    }

    // ---- Type chart ------------------------------------------------------------------------

    @Test
    fun chartFollowsTheActivePack() {
        assertFalse(FAIRY in TeamSynergyAnalyzer.chartTypes(Gen3VanillaDataPack))
        assertEquals(17, TeamSynergyAnalyzer.chartTypes(Gen3VanillaDataPack).size)
        for (pack in listOf(ModernDataPack, HNS, RoweDataPack)) {
            assertEquals(pack.id, 18, TeamSynergyAnalyzer.chartTypes(pack).size)
        }
    }

    @Test
    fun metagrossGhostAndDarkMatchupDependsOnThePack() {
        // Gen III stores Metagross in internal ROM row 400.
        val gen3Row = requireNotNull(Gen3VanillaDataPack.romSpeciesIdForNationalDex(METAGROSS))
        val gen3 = TeamSynergyAnalyzer.analyze(listOf(mon(gen3Row)), Gen3VanillaDataPack)
        assertEquals("Metagross", gen3.members.single().name)
        assertEquals(1, gen3.defense(GHOST).neutralCount)
        assertEquals(1, gen3.defense(DARK).neutralCount)
        assertTrue(gen3.defense.none { it.attackType == FAIRY })

        for (pack in listOf(HNS, ModernDataPack, RoweDataPack)) {
            val report = TeamSynergyAnalyzer.analyze(listOf(mon(METAGROSS)), pack)
            assertEquals(pack.id, 1, report.defense(GHOST).weakCount)
            assertEquals(pack.id, 1, report.defense(DARK).weakCount)
            assertEquals(pack.id, 1, report.defense(FAIRY).resistCount)
        }
    }

    // ---- Abilities -------------------------------------------------------------------------

    @Test
    fun heartAndSoulDeclaredAbilitiesAreApplied() {
        val report = TeamSynergyAnalyzer.analyze(listOf(mon(BRONZONG), mon(SHEDINJA)), HNS)
        assertEquals(listOf("LEVITATE", "WONDER GUARD"), report.members.map { it.ability })
        assertEquals(0.0, report.members[0].incoming.getValue(GROUND), 0.0)
        assertEquals(0.0, report.members[1].incoming.getValue(WATER), 0.0)
        assertEquals(2.0, report.members[1].incoming.getValue(FIRE), 0.0)
    }

    @Test
    fun immunityAbilitiesZeroTheirType() {
        val cases = listOf(
            Triple(BRONZONG, "Levitate", GROUND), Triple(GENGAR, "Levitate", GROUND),
            Triple(BRONZONG, "Earth Eater", GROUND), Triple(HEATRAN, "Flash Fire", FIRE),
            Triple(ARCANINE, "Flash Fire", FIRE), Triple(SNORLAX, "Well-Baked Body", FIRE),
            Triple(VAPOREON, "Water Absorb", WATER), Triple(SNORLAX, "Storm Drain", WATER),
            Triple(PARASECT, "Dry Skin", WATER), Triple(JOLTEON, "Volt Absorb", ELECTRIC),
            Triple(SNORLAX, "LIGHTNING ROD", ELECTRIC), Triple(SNORLAX, "Motor Drive", ELECTRIC),
            Triple(AZUMARILL, "Sap Sipper", GRASS)
        )
        for ((species, ability, type) in cases) {
            assertEquals("$ability vs $type", 0.0, incoming(type, species, ability), 0.0)
            assertTrue("$ability needs a non-immune base", incoming(type, species, null) > 0.0)
        }
    }

    @Test
    fun modifierAbilitiesScaleTheirType() {
        assertEquals(0.5, incoming(FIRE, SNORLAX, "Thick Fat"), 0.0)
        assertEquals(0.5, incoming(ICE, SNORLAX, "Thick Fat"), 0.0)
        assertEquals(1.0, incoming(FIRE, BRONZONG, "Heatproof"), 0.0)
        assertEquals(0.25, incoming(FIRE, VAPOREON, "Water Bubble"), 0.0)
        assertEquals(1.0, incoming(GHOST, METAGROSS, "Purifying Salt"), 0.0)
        assertEquals(1.25, incoming(FIRE, TOXICROAK, "Dry Skin"), 0.0)
        assertEquals(2.0, incoming(FIRE, SNORLAX, "Fluffy"), 0.0)
        assertEquals(1.5, incoming(FIRE, METAGROSS, "Filter"), 0.0)
        assertEquals(3.0, incoming(ICE, GARCHOMP, "Solid Rock"), 0.0)
        assertEquals("only super-effective hits shrink", 0.5, incoming(FIRE, GARCHOMP, "Prism Armor"), 0.0)

        assertEquals(DefenseBucket.WEAK, DefenseBucket.of(1.25))
        assertEquals(DefenseBucket.WEAK, DefenseBucket.of(3.0))
        assertEquals(DefenseBucket.RESIST, DefenseBucket.of(0.625))
        assertEquals(DefenseBucket.QUAD_WEAK, DefenseBucket.of(5.0))
    }

    @Test
    fun wonderGuardLetsOnlySuperEffectiveTypesLand() {
        val member = TeamSynergyAnalyzer.analyze(listOf(mon(SHEDINJA)), AbilityPack(HNS, mapOf(SHEDINJA to "Wonder Guard")))
            .members.single()
        assertEquals(setOf(FIRE, FLYING, ROCK, GHOST, DARK), member.incoming.filterValues { it > 0.0 }.keys)
    }

    @Test
    fun redirectAbilitiesGrantNoImmunityBeforeGenerationFive() {
        val gen4 = AbilityPack(HNS, mapOf(SNORLAX to "Lightning Rod", GARCHOMP to "Storm Drain"), generation = 4)
        val report = TeamSynergyAnalyzer.analyze(listOf(mon(SNORLAX), mon(GARCHOMP)), gen4)
        assertEquals(1.0, report.members[0].incoming.getValue(ELECTRIC), 0.0)
        assertEquals(1.0, report.members[1].incoming.getValue(WATER), 0.0)
    }

    @Test
    fun unresolvedAbilitiesAreNeverApplied() {
        val unknownSlot = TeamSynergyAnalyzer.analyze(listOf(mon(BRONZONG, slotKnown = false)), HNS).members.single()
        assertNull(unknownSlot.ability)
        assertEquals(2.0, unknownSlot.incoming.getValue(GROUND), 0.0)

        val randomized = TeamSynergyAnalyzer.analyze(listOf(mon(BRONZONG)), HNS, abilitiesTrusted = false).members.single()
        assertNull(randomized.ability)
        assertEquals(2.0, randomized.incoming.getValue(GROUND), 0.0)

        // Vanilla Gen III declares no slots, so Gengar's Levitate is not assumed.
        val gen3 = TeamSynergyAnalyzer.analyze(listOf(mon(GENGAR)), Gen3VanillaDataPack).members.single()
        assertNull(gen3.ability)
        assertEquals(2.0, gen3.incoming.getValue(GROUND), 0.0)
    }

    // ---- Alerts ----------------------------------------------------------------------------

    @Test
    fun sharedWeaknessNeedsThreeOrTwoWithoutCover() {
        val pack = AbilityPack(HNS, emptyMap())
        val two = TeamSynergyAnalyzer.analyze(listOf(mon(METAGROSS), mon(JOLTEON)), pack)
        assertTrue(two.has(SynergyAlertKind.SHARED_WEAKNESS, GROUND))
        assertTrue(two.has(SynergyAlertKind.UNRESISTED_THREAT, GROUND))
        assertEquals(1, two.displayAlerts.count { it.attackType == GROUND })

        val twoCovered = TeamSynergyAnalyzer.analyze(listOf(mon(METAGROSS), mon(JOLTEON), mon(CHARIZARD)), pack)
        assertFalse(twoCovered.has(SynergyAlertKind.SHARED_WEAKNESS, GROUND))
        assertFalse(twoCovered.has(SynergyAlertKind.UNRESISTED_THREAT, GROUND))

        val threeCovered = TeamSynergyAnalyzer.analyze(
            listOf(mon(METAGROSS), mon(JOLTEON), mon(HEATRAN), mon(CHARIZARD)), pack
        )
        val alert = threeCovered.alerts.first { it.kind == SynergyAlertKind.SHARED_WEAKNESS && it.attackType == GROUND }
        assertEquals(listOf("Metagross", "Jolteon", "Heatran"), alert.members)
        assertFalse(threeCovered.has(SynergyAlertKind.UNRESISTED_THREAT, GROUND))
    }

    @Test
    fun unresistedThreatFiresForOneExposedMember() {
        val report = TeamSynergyAnalyzer.analyze(listOf(mon(JOLTEON)), AbilityPack(HNS, emptyMap()))
        assertEquals(listOf(GROUND), report.alerts.map { it.attackType })
        assertEquals(SynergyAlertKind.UNRESISTED_THREAT, report.alerts.single().kind)
    }

    @Test
    fun quadWeaknessAlertClearsOnceATeammateCoversIt() {
        val pack = AbilityPack(HNS, emptyMap())
        val exposed = TeamSynergyAnalyzer.analyze(listOf(mon(GARCHOMP, name = "Chompy"), mon(SNORLAX)), pack)
        val alert = exposed.alerts.first { it.kind == SynergyAlertKind.QUAD_WEAKNESS }
        assertEquals(ICE, alert.attackType)
        assertEquals(listOf("Chompy"), alert.members)

        val covered = TeamSynergyAnalyzer.analyze(listOf(mon(GARCHOMP), mon(VAPOREON)), pack)
        assertFalse(covered.has(SynergyAlertKind.QUAD_WEAKNESS, ICE))

        // Thick Fat turns Snorlax into the resisting teammate.
        val thickFat = TeamSynergyAnalyzer.analyze(
            listOf(mon(GARCHOMP), mon(SNORLAX)), AbilityPack(HNS, mapOf(SNORLAX to "Thick Fat"))
        )
        assertFalse(thickFat.has(SynergyAlertKind.QUAD_WEAKNESS, ICE))
    }

    // ---- Offense ---------------------------------------------------------------------------

    @Test
    fun offenseSeparatesStabFromCoverageAndSkipsNonDamagingMoves() {
        val report = TeamSynergyAnalyzer.analyze(
            listOf(mon(GARCHOMP, EARTHQUAKE, FLAMETHROWER, SWORDS_DANCE, SEISMIC_TOSS)), HNS
        )
        assertEquals(2, report.damagingMoveCount)
        assertEquals(OffensiveCoverage(STEEL, bestStab = 2.0, bestMove = 2.0, superEffectiveCount = 2), report.offense(STEEL))
        assertEquals(OffensiveCoverage(GRASS, bestStab = 0.5, bestMove = 2.0, superEffectiveCount = 1), report.offense(GRASS))
        assertEquals(0.0, report.offense(FLYING).bestStab!!, 0.0)
        assertTrue(FLYING in report.unaddressedTypes && WATER in report.unaddressedTypes)
        assertFalse(STEEL in report.unaddressedTypes)
        assertTrue(WATER to GROUND in report.unaddressedWalls)
        assertFalse("Fire hits Steel/Flying", STEEL to FLYING in report.unaddressedWalls)
    }

    @Test
    fun variablePowerMovesCountButStatusOnlyPartiesHaveNoOffense() {
        val lowKick = TeamSynergyAnalyzer.analyze(listOf(mon(SNORLAX, LOW_KICK)), ModernDataPack)
        assertEquals(1, lowKick.damagingMoveCount)
        assertEquals(2.0, lowKick.offense(STEEL).bestMove!!, 0.0)

        val status = TeamSynergyAnalyzer.analyze(listOf(mon(SNORLAX, SWORDS_DANCE)), HNS)
        assertEquals(0, status.damagingMoveCount)
        assertNull(status.offense(NORMAL).bestMove)
        assertTrue(status.unaddressedWalls.isEmpty())
    }

    @Test
    fun freezeDryFlyingPressAndThousandArrowsUseTheirOwnRules() {
        fun offense(move: Int) = TeamSynergyAnalyzer.analyze(listOf(mon(SNORLAX, move)), HNS)
        val freezeDry = offense(FREEZE_DRY)
        assertEquals(2.0, freezeDry.offense(WATER).bestMove!!, 0.0)
        assertFalse(WATER to GROUND in freezeDry.unaddressedWalls)
        val press = offense(FLYING_PRESS)
        assertEquals(2.0, press.offense(FIGHTING).bestMove!!, 0.0)
        assertEquals(1.0, press.offense(ROCK).bestMove!!, 0.0)
        assertEquals(0.0, press.offense(GHOST).bestMove!!, 0.0)
        assertEquals(1.0, offense(THOUSAND_ARROWS).offense(FLYING).bestMove!!, 0.0)
        assertTrue(STEEL to FLYING in offense(THOUSAND_ARROWS).unaddressedWalls)
    }

    @Test
    fun attackerAbilitiesChangeCoverage() {
        fun offense(species: Int, move: Int, ability: String?) = TeamSynergyAnalyzer.analyze(
            listOf(mon(species, move)), AbilityPack(HNS, ability?.let { mapOf(species to it) }.orEmpty())
        )
        assertEquals(0.0, offense(SNORLAX, TACKLE, null).offense(GHOST).bestMove!!, 0.0)
        assertEquals(1.0, offense(SNORLAX, TACKLE, "Scrappy").offense(GHOST).bestMove!!, 0.0)
        assertEquals(1.0, offense(SNORLAX, CLOSE_COMBAT, "MIND'S EYE").offense(GHOST).bestMove!!, 0.0)

        val pixilate = offense(AZUMARILL, TACKLE, "Pixilate")
        assertEquals("converted type gets STAB", 2.0, pixilate.offense(DRAGON).bestStab!!, 0.0)
        assertEquals(2.0, offense(SNORLAX, TACKLE, "Aerilate").offense(BUG).bestMove!!, 0.0)
        assertEquals(2.0, offense(SNORLAX, TACKLE, "Refrigerate").offense(DRAGON).bestMove!!, 0.0)
        assertEquals(2.0, offense(SNORLAX, TACKLE, "Galvanize").offense(WATER).bestMove!!, 0.0)
        assertEquals(2.0, offense(SNORLAX, HYPER_VOICE, "Liquid Voice").offense(FIRE).bestMove!!, 0.0)
        assertEquals(1.0, offense(SNORLAX, TACKLE, "Liquid Voice").offense(FIRE).bestMove!!, 0.0)
        val normalize = offense(SNORLAX, EARTHQUAKE, "Normalize")
        assertEquals(1.0, normalize.offense(FIRE).bestStab!!, 0.0)
        assertEquals(0.0, normalize.offense(GHOST).bestMove!!, 0.0)
    }

    // ---- Recommendations -------------------------------------------------------------------

    @Test
    fun recommendationsAreDeterministicAndAddressTheTeam() {
        val party = listOf(mon(CHARIZARD, FLAMETHROWER), mon(GYARADOS), mon(JOLTEON, THUNDERBOLT))
        val pack = AbilityPack(HNS, emptyMap())
        val first = TeamSynergyAnalyzer.analyze(party, pack).recommendations
        assertEquals(3, first.size)
        assertEquals(first, TeamSynergyAnalyzer.analyze(party, pack).recommendations)
        assertEquals(first.map { it.score }.sortedDescending(), first.map { it.score })
        assertEquals("order of party members does not matter", first,
            TeamSynergyAnalyzer.analyze(party.reversed(), pack).recommendations)
        // Rock is the stacked weakness (4x, 2x, neutral), so every suggestion must handle it.
        assertTrue(first.all { ROCK in it.covers })
        assertTrue(first.all { it.summary.startsWith(it.typeLabel + " — resists ") })
    }

    @Test
    fun recommendationsNeverDeepenAStackedWeakness() {
        val party = listOf(mon(METAGROSS), mon(JOLTEON), mon(HEATRAN))
        val pack = AbilityPack(HNS, emptyMap())
        val report = TeamSynergyAnalyzer.analyze(party, pack)
        assertEquals(3, report.defense(GROUND).exposedCount)
        assertEquals(3, report.recommendations.size)
        for (rec in report.recommendations) {
            val ground = TeamSynergyAnalyzer.incomingMultiplier(GROUND, rec.type1, rec.type2, null, pack)
            assertTrue("${rec.typeLabel} is weak to Ground", ground <= 1.0)
        }
    }

    @Test
    fun gen3RecommendationsNeverMentionFairy() {
        val report = TeamSynergyAnalyzer.analyze(listOf(mon(GYARADOS), mon(CHARIZARD)), Gen3VanillaDataPack)
        assertNotNull(report.recommendations.firstOrNull())
        assertTrue(report.recommendations.none { it.type1 == FAIRY || it.type2 == FAIRY })
        assertTrue(report.offense.none { it.defendType == FAIRY })
    }

    private companion object {
        val HNS: GameDataPack = HeartAndSoul205DataPack

        const val CHARIZARD = 6
        const val PARASECT = 47
        const val ARCANINE = 59
        const val GENGAR = 94
        const val GYARADOS = 130
        const val VAPOREON = 134
        const val JOLTEON = 135
        const val SNORLAX = 143
        const val AZUMARILL = 184
        const val SHEDINJA = 292
        const val METAGROSS = 376
        const val BRONZONG = 437
        const val GARCHOMP = 445
        const val TOXICROAK = 454
        const val HEATRAN = 485

        const val SWORDS_DANCE = 14
        const val TACKLE = 33
        const val FLAMETHROWER = 53
        const val LOW_KICK = 67
        const val SEISMIC_TOSS = 69
        const val THUNDERBOLT = 85
        const val EARTHQUAKE = 89
        const val HYPER_VOICE = 304
        const val CLOSE_COMBAT = 370
        const val FLYING_PRESS = 560
        const val FREEZE_DRY = 573
        const val THOUSAND_ARROWS = 614
    }
}
