package com.dualdex.team

import com.dualdex.pokemon.DeclaredAbility
import com.dualdex.pokemon.GameDataPack
import com.dualdex.pokemon.Gen3VanillaDataPack
import com.dualdex.pokemon.ModernDataPack
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.pokemon.PokemonType
import com.dualdex.pokemon.PokemonType.*
import com.dualdex.pokemon.hns.HeartAndSoul205DataPack
import com.dualdex.pokemon.hns.Hns205ItemCatalogue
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
        slotKnown: Boolean = true,
        item: Int = 0,
        itemKnown: Boolean = true
    ) = ParsedPokemon(
        isValid = valid, isEmpty = empty, pid = species.toLong(), tid = 1, sid = 2,
        nickname = name, otName = "", species = species, heldItem = item,
        level = 50, nature = 0, natureName = "Hardy", isShiny = false, abilitySlot = slot,
        isEgg = egg, friendship = 70, experience = 0, hpIv = 0, attackIv = 0,
        defenseIv = 0, speedIv = 0, spAttackIv = 0, spDefenseIv = 0, hpEv = 0,
        attackEv = 0, defenseEv = 0, speedEv = 0, spAttackEv = 0, spDefenseEv = 0,
        moves = moves.copyOf(4), pp = intArrayOf(0, 0, 0, 0), currentHp = 1,
        maxHp = 1, attack = 1, defense = 1, speed = 1, spAttack = 1, spDefense = 1,
        statusCondition = 0L, abilitySlotKnown = slotKnown, heldItemKnown = itemKnown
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

    @Test
    fun legendaryAbilitiesSettingReplacesSlotZero() {
        fun member(species: Int, setting: Boolean?, slot: Int = 0, trusted: Boolean = true) = TeamSynergyAnalyzer
            .analyze(listOf(mon(species, slot = slot)), HNS, trusted, setting).members.single()

        // sLegendaryCustomAbilities, src/pokemon.c:5535 at the pinned commit.
        val overrides = mapOf(
            144 to "WATER VEIL", ZAPDOS to "LIGHTNING ROD", 146 to "FLAME BODY", 150 to "SYNCHRONIZE",
            243 to "VOLT ABSORB", ENTEI to "FLASH FIRE", 245 to "WATER ABSORB", 249 to "MARVEL SCALE",
            250 to "SERENE GRACE"
        )
        for ((species, ability) in overrides) {
            assertEquals(ability, member(species, true).ability)
            assertEquals("PRESSURE", member(species, false).ability)
            val unknown = member(species, null)
            assertNull(unknown.ability)
            assertTrue(unknown.needsLegendarySetting)
        }
        assertEquals(0.0, member(ZAPDOS, true).incoming.getValue(ELECTRIC), 0.0)
        assertEquals(1.0, member(ZAPDOS, false).incoming.getValue(ELECTRIC), 0.0)
        assertEquals(1.0, member(ZAPDOS, null).incoming.getValue(ELECTRIC), 0.0)
        assertEquals(0.0, member(ENTEI, true).incoming.getValue(FIRE), 0.0)
        assertEquals(0.5, member(ENTEI, false).incoming.getValue(FIRE), 0.0)

        for (setting in listOf(true, false, null)) {
            // Only slot 0 is replaced; other species, including Galarian Zapdos, keep their declaration.
            assertEquals("STATIC", member(ZAPDOS, setting, slot = 2).ability)
            assertEquals("LEVITATE", member(BRONZONG, setting).ability)
            assertEquals("DEFIANT", member(ZAPDOS_GALAR, setting).ability)
            assertFalse(member(BRONZONG, setting).needsLegendarySetting)
            // Randomized abilities win over the override, so nothing is claimed.
            assertNull(member(ZAPDOS, setting, trusted = false).ability)
            assertFalse(member(ZAPDOS, setting, trusted = false).needsLegendarySetting)
        }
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

    @Test
    fun severeWeaknessStatesTheRealMultiplier() {
        fun message(species: Int, ability: String?): String {
            val pack = AbilityPack(HNS, ability?.let { mapOf(species to it) }.orEmpty())
            val alert = TeamSynergyAnalyzer.analyze(listOf(mon(species)), pack).alerts
                .single { it.kind == SynergyAlertKind.QUAD_WEAKNESS && it.attackType == FIRE }
            return "${alert.kind.label}: ${alert.message}"
        }
        assertEquals("Severe weakness: Parasect takes 5× from Fire with no resistant teammate", message(PARASECT, "Dry Skin"))
        assertEquals("Severe weakness: Parasect takes 4× from Fire with no resistant teammate", message(PARASECT, null))
        assertEquals("Severe weakness: Parasect takes 8× from Fire with no resistant teammate", message(PARASECT, "Fluffy"))

        val mixed = TeamSynergyAnalyzer.analyze(
            listOf(mon(PARASECT), mon(FERROTHORN)), AbilityPack(HNS, mapOf(PARASECT to "Dry Skin"))
        ).alerts.single { it.kind == SynergyAlertKind.QUAD_WEAKNESS && it.attackType == FIRE }
        assertEquals("Parasect takes 5×, Ferrothorn takes 4× from Fire with no resistant teammate", mixed.message)

        // The pack's own slot declarations reach 5x too.
        val declared = (0..2).map { slot -> TeamSynergyAnalyzer.analyze(listOf(mon(PARASECT, slot = slot)), HNS) }
            .single { it.members.single().ability == "DRY SKIN" }
        assertEquals(5.0, declared.members.single().incoming.getValue(FIRE), 0.0)

        assertEquals(listOf("5×", "2.5×", "1.25×", "8×", "10×"), listOf(5.0, 2.5, 1.25, 8.0, 10.0).map(::formatMultiplier))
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

    private fun assertMoveType(expected: PokemonType, stab: Boolean, mon: ParsedPokemon, pack: GameDataPack = HNS) {
        val report = TeamSynergyAnalyzer.analyze(listOf(mon), pack)
        val label = "species ${mon.species} item ${mon.heldItem}"
        assertEquals(label, 1, report.damagingMoveCount)
        for (row in report.offense) {
            val multiplier = pack.getEffectiveness(expected, row.defendType)
            assertEquals("$label vs ${row.defendType}", multiplier, row.bestMove!!, 0.0)
            assertEquals("$label STAB vs ${row.defendType}", multiplier.takeIf { stab }, row.bestStab)
        }
    }

    @Test
    fun formDependentMovesUseTheirUsersType() {
        assertMoveType(NORMAL, true, mon(TAUROS, RAGING_BULL))
        assertMoveType(FIGHTING, true, mon(TAUROS_COMBAT, RAGING_BULL))
        assertMoveType(FIRE, true, mon(TAUROS_BLAZE, RAGING_BULL))
        assertMoveType(WATER, true, mon(TAUROS_AQUA, RAGING_BULL))
        assertMoveType(NORMAL, true, mon(SNORLAX, RAGING_BULL))

        assertMoveType(GRASS, true, mon(OGERPON_TEAL, IVY_CUDGEL))
        assertMoveType(WATER, true, mon(OGERPON_WELLSPRING, IVY_CUDGEL))
        assertMoveType(FIRE, true, mon(OGERPON_HEARTHFLAME, IVY_CUDGEL))
        assertMoveType(ROCK, true, mon(OGERPON_CORNERSTONE, IVY_CUDGEL))
        assertMoveType(GRASS, false, mon(SNORLAX, IVY_CUDGEL))

        for ((oricorio, type) in mapOf(741 to FIRE, 1169 to ELECTRIC, 1170 to PSYCHIC, 1171 to GHOST)) {
            assertMoveType(type, true, mon(oricorio, REVELATION_DANCE))
        }
        assertMoveType(ELECTRIC, true, mon(MORPEKO, AURA_WHEEL))
        assertMoveType(DARK, true, mon(MORPEKO_HANGRY, AURA_WHEEL))
        assertMoveType(NORMAL, false, mon(MORPEKO_HANGRY, AURA_WHEEL), AbilityPack(HNS, mapOf(MORPEKO_HANGRY to "Normalize")))
        assertMoveType(NORMAL, true, mon(TERAPAGOS, TERA_STARSTORM))
        assertMoveType(STELLAR, false, mon(TERAPAGOS_STELLAR, TERA_STARSTORM))
    }

    @Test
    fun heldItemsSetTheTypeOfJudgmentTechnoBlastAndMultiAttack() {
        fun item(symbol: String) = requireNotNull(Hns205ItemCatalogue.getBySymbol(symbol)).itemId
        val plates = mapOf(
            "FLAME" to FIRE, "SPLASH" to WATER, "ZAP" to ELECTRIC, "MEADOW" to GRASS, "ICICLE" to ICE,
            "FIST" to FIGHTING, "TOXIC" to POISON, "EARTH" to GROUND, "SKY" to FLYING, "MIND" to PSYCHIC,
            "INSECT" to BUG, "STONE" to ROCK, "SPOOKY" to GHOST, "DRACO" to DRAGON, "DREAD" to DARK,
            "IRON" to STEEL, "PIXIE" to FAIRY
        )
        for ((plate, type) in plates) {
            assertMoveType(type, false, mon(ARCEUS, JUDGMENT, item = item("ITEM_${plate}_PLATE")))
            assertMoveType(type, false, mon(SILVALLY, MULTI_ATTACK, item = item("ITEM_${type}_MEMORY")))
        }
        assertMoveType(FIRE, true, mon(ARCEUS_FIRE, JUDGMENT, item = item("ITEM_FLAME_PLATE")))
        for ((drive, type) in mapOf("DOUSE" to WATER, "SHOCK" to ELECTRIC, "BURN" to FIRE, "CHILL" to ICE)) {
            assertMoveType(type, false, mon(GENESECT, TECHNO_BLAST, item = item("ITEM_${drive}_DRIVE")))
        }
        // No item, or one with another hold effect, leaves the move Normal.
        assertMoveType(NORMAL, true, mon(ARCEUS, JUDGMENT))
        assertMoveType(NORMAL, true, mon(ARCEUS, JUDGMENT, item = item("ITEM_FIRE_MEMORY")))
        assertMoveType(NORMAL, true, mon(ARCEUS, JUDGMENT, item = item("ITEM_CHARCOAL")))

        // An unread item, or an item ID this pack has no verified table for, is not guessed.
        fun count(mon: ParsedPokemon, pack: GameDataPack) = TeamSynergyAnalyzer.analyze(listOf(mon), pack).damagingMoveCount
        assertEquals(0, count(mon(ARCEUS, JUDGMENT, itemKnown = false), HNS))
        assertEquals(0, count(mon(ARCEUS, JUDGMENT, item = 250), ModernDataPack))
        assertEquals(1, count(mon(ARCEUS, JUDGMENT), ModernDataPack))
    }

    @Test
    fun naturalGiftTakesItsTypeFromTheHeldBerry() {
        fun item(symbol: String) = requireNotNull(Hns205ItemCatalogue.getBySymbol(symbol)).itemId
        assertEquals(514, item("ITEM_CHERI_BERRY"))
        val pansear = mon(PANSEAR, NATURAL_GIFT, item = 514)
        assertMoveType(FIRE, true, pansear)
        assertEquals(2.0, TeamSynergyAnalyzer.analyze(listOf(pansear), HNS).offense(GRASS).bestStab!!, 0.0)

        // One berry from each power tier of gNaturalGiftTable, plus its last row.
        val berries = mapOf(
            "PECHA" to ELECTRIC, "PASSHO" to WATER, "WACAN" to ELECTRIC, "ROSELI" to FAIRY,
            "NANAB" to WATER, "LIECHI" to GRASS, "MARANGA" to DARK
        )
        for ((berry, type) in berries) {
            assertMoveType(type, false, mon(PANSEAR, NATURAL_GIFT, item = item("ITEM_${berry}_BERRY")))
        }
        assertMoveType(FIRE, true, mon(PANSEAR, NATURAL_GIFT, item = item("ITEM_OCCA_BERRY")))
        assertMoveType(NORMAL, true, mon(SNORLAX, NATURAL_GIFT, item = item("ITEM_CHILAN_BERRY")))
        // The berry decides even for abilities that rewrite Normal or every move.
        for (ability in listOf("Pixilate", "Normalize")) {
            assertMoveType(FIRE, true, pansear, AbilityPack(HNS, mapOf(PANSEAR to ability)))
        }
    }

    @Test
    fun naturalGiftWithoutAUsableBerryIsNotAnAttack() {
        fun item(symbol: String) = requireNotNull(Hns205ItemCatalogue.getBySymbol(symbol)).itemId
        fun assertSkipped(label: String, mon: ParsedPokemon, pack: GameDataPack = HNS) {
            val report = TeamSynergyAnalyzer.analyze(listOf(mon), pack)
            assertEquals(label, 0, report.damagingMoveCount)
            assertTrue(label, report.offense.all { it.bestMove == null && it.bestStab == null })
        }
        assertSkipped("no item", mon(PANSEAR, NATURAL_GIFT))
        assertSkipped("item not read", mon(PANSEAR, NATURAL_GIFT, item = 514, itemKnown = false))
        assertSkipped("unknown item ID", mon(PANSEAR, NATURAL_GIFT, item = 60_000))
        // The e-Reader berry is in the berry pocket but has no gNaturalGiftTable row.
        for (symbol in listOf("ITEM_LEFTOVERS", "ITEM_BERRY_JUICE", "ITEM_FLAME_PLATE", "ITEM_ENIGMA_BERRY_E_READER")) {
            assertSkipped(symbol, mon(PANSEAR, NATURAL_GIFT, item = item(symbol)))
        }
        assertSkipped("Klutz", mon(PANSEAR, NATURAL_GIFT, item = 514), AbilityPack(HNS, mapOf(PANSEAR to "Klutz")))
        for (item in listOf(0, 514)) {
            assertSkipped("no verified table", mon(PANSEAR, NATURAL_GIFT, item = item), ModernDataPack)
        }
        // Klutz also stops a Plate from changing Judgment, which still works as a Normal move.
        assertMoveType(
            NORMAL, true, mon(ARCEUS, JUDGMENT, item = item("ITEM_FLAME_PLATE")), AbilityPack(HNS, mapOf(ARCEUS to "Klutz"))
        )
    }

    @Test
    fun teraBlastIsConvertedByAteAbilities() {
        // TrySetAteType exempts Tera Blast only while Terastallized.
        assertMoveType(FAIRY, false, mon(SNORLAX, TERA_BLAST), AbilityPack(HNS, mapOf(SNORLAX to "Pixilate")))
    }

    @Test
    fun vanillaGen3IgnoresMovesItDoesNotHave() {
        // Dex numbers up to #251 equal the Gen III internal species row.
        val gen3 = TeamSynergyAnalyzer.analyze(listOf(mon(SNORLAX, FREEZE_DRY)), Gen3VanillaDataPack)
        assertEquals(0, gen3.damagingMoveCount)
        assertNull(gen3.offense(WATER).bestMove)
        assertEquals(1, TeamSynergyAnalyzer.analyze(listOf(mon(SNORLAX, TACKLE)), Gen3VanillaDataPack).damagingMoveCount)
        for (pack in listOf(HNS, ModernDataPack)) {
            val report = TeamSynergyAnalyzer.analyze(listOf(mon(SNORLAX, FREEZE_DRY)), pack)
            assertEquals(pack.id, 2.0, report.offense(WATER).bestMove!!, 0.0)
        }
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
        const val TAUROS = 128
        const val ZAPDOS = 145
        const val ENTEI = 244
        const val ARCEUS = 493
        const val PANSEAR = 513
        const val FERROTHORN = 598
        const val GENESECT = 649
        const val SILVALLY = 773
        const val MORPEKO = 877

        // H&S form rows (include/constants/species.h).
        const val ZAPDOS_GALAR = 983
        const val ARCEUS_FIRE = 1081
        const val MORPEKO_HANGRY = 1226
        const val TAUROS_COMBAT = 1402
        const val TAUROS_BLAZE = 1403
        const val TAUROS_AQUA = 1404
        const val OGERPON_TEAL = 1416
        const val OGERPON_WELLSPRING = 1417
        const val OGERPON_HEARTHFLAME = 1418
        const val OGERPON_CORNERSTONE = 1419
        const val TERAPAGOS = 1431
        const val TERAPAGOS_STELLAR = 1433

        const val SWORDS_DANCE = 14
        const val TACKLE = 33
        const val FLAMETHROWER = 53
        const val LOW_KICK = 67
        const val SEISMIC_TOSS = 69
        const val THUNDERBOLT = 85
        const val EARTHQUAKE = 89
        const val HYPER_VOICE = 304
        const val NATURAL_GIFT = 363
        const val CLOSE_COMBAT = 370
        const val FLYING_PRESS = 560
        const val FREEZE_DRY = 573
        const val THOUSAND_ARROWS = 614
        const val JUDGMENT = 449
        const val TECHNO_BLAST = 546
        const val REVELATION_DANCE = 649
        const val MULTI_ATTACK = 672
        const val AURA_WHEEL = 711
        const val TERA_BLAST = 779
        const val RAGING_BULL = 801
        const val IVY_CUDGEL = 832
        const val TERA_STARSTORM = 834
    }
}
