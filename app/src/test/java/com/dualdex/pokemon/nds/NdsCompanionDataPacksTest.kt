package com.dualdex.pokemon.nds

import com.dualdex.pokemon.MoveCategory
import com.dualdex.pokemon.PokemonType
import com.dualdex.pokemon.nds.NdsEvolutionTrigger.LEVEL
import com.dualdex.pokemon.nds.NdsEvolutionTrigger.LEVEL_AT_LOCATION
import com.dualdex.pokemon.nds.NdsEvolutionTrigger.TRADE_HOLDING_ITEM
import com.dualdex.pokemon.nds.NdsEvolutionTrigger.USE_ITEM
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Evolution, TM/HM and hack reference tables. The guide catalogs are covered by NdsGuideCatalogTest. */
class NdsCompanionDataPacksTest {
    private val retailIds = listOf(
        "nds_diamond", "nds_pearl", "nds_platinum", "nds_heartgold", "nds_soulsilver",
        "nds_black", "nds_white", "nds_black2", "nds_white2"
    )
    private val hackIds = listOf(
        "nds_renegade_platinum", "nds_sacred_gold_storm_silver",
        "nds_blaze_black2_volt_white2_redux", "nds_platinum_kaizo"
    )

    private fun pack(id: String) = NdsDrayanoOverrides.overridePackFor(id)!!
    private fun retailPack(generation: Int) = if (generation == 4) Gen4DataPack else Gen5DataPack

    private fun assertValid(label: String, evolution: NdsEvolution, retail: NdsDataPack) {
        assertNotNull("$label $evolution", retail.getSpecies(evolution.fromId))
        assertNotNull("$label $evolution", retail.getSpecies(evolution.toId))
        assertTrue("$label $evolution", evolution.fromId != evolution.toId && evolution.detail.isNotBlank())
        assertEquals("$label $evolution", evolution.trigger == LEVEL, evolution.minLevel != null)
        evolution.minLevel?.let { assertTrue("$label $evolution", it in 2..100) }
    }

    // --- evolutions ------------------------------------------------------------------------------

    @Test
    fun evolutionsStayInsideTheirGenerationWithoutDuplicates() {
        for (generation in listOf(4, 5)) {
            val table = NdsEvolutionTable.forGeneration(generation)
            table.forEach { assertValid("Gen $generation", it, retailPack(generation)) }
            assertEquals(table.size, table.map { it.fromId to it.toId }.toSet().size)
        }
        assertTrue(NdsEvolutionTable.gen4.none { it.toId > 493 })
        assertTrue(NdsEvolutionTable.gen5.any { it.toId > 493 })
        for (generation in listOf(3, 6)) assertTrue(NdsEvolutionTable.forGeneration(generation).isEmpty())
    }

    @Test
    fun evolutionMethodsMatchTheGames() {
        fun only(generation: Int, from: Int) = NdsEvolutionTable.evolutionsFrom(generation, from).single()
        // Electabuzz, Gible, Pawniard
        assertEquals(NdsEvolution(125, 466, TRADE_HOLDING_ITEM, "Electirizer"), only(4, 125))
        assertEquals(24, only(4, 443).minLevel)
        assertEquals(52, only(5, 624).minLevel)
        assertTrue("Karrablast needs a trade", only(5, 588).trigger.needsTrade)
        // Eevee has all seven, and the special places move between generations.
        assertEquals(
            setOf(134, 135, 136, 196, 197, 470, 471),
            NdsEvolutionTable.evolutionsFrom(5, 133).map { it.toId }.toSet()
        )
        assertEquals(LEVEL_AT_LOCATION, only(4, 82).trigger)
        assertTrue("Mt. Coronet" in only(4, 82).detail)
        assertTrue("Chargestone Cave" in only(5, 82).detail)
        // Feebas uses Beauty in Gen 4 and a Prism Scale trade in Gen 5.
        assertEquals(NdsEvolutionTrigger.CONTEST_BEAUTY, only(4, 349).trigger)
        assertTrue(NdsEvolutionTable.evolutionsFrom(5, 349).any { it.trigger == TRADE_HOLDING_ITEM })
        assertTrue("fully evolved", NdsEvolutionTable.evolutionsFrom(5, 445).isEmpty())
    }

    // --- TMs and HMs -----------------------------------------------------------------------------

    @Test
    fun machineListsAreCompleteAndUseTheirGenerationsMoves() {
        for (set in NdsMachineSet.values()) {
            val gen4 = set.pack == Gen4DataPack
            val machines = NdsTmCatalog.machines(set)
            val expected = (1..if (gen4) 92 else 95).map { "TM%02d".format(it) } +
                (1..if (gen4) 8 else 6).map { "HM%02d".format(it) }
            assertEquals("$set", expected, machines.map { it.label })
            assertEquals("$set", machines.size, machines.map { it.moveId }.toSet().size)
            for (machine in machines) {
                val move = set.pack.getMove(machine.moveId)!!
                assertEquals("$set ${machine.label}", move.name, machine.moveName)
                assertEquals("$set ${machine.label}", move.type to move.category, machine.type to machine.category)
                assertTrue("$set ${machine.label}", machine.locationHint.isNotBlank())
                assertEquals("$set ${machine.label}", machine.isHm || !gen4, machine.isReusable)
            }
        }
    }

    @Test
    fun machinesThatDifferBetweenGames() {
        fun move(set: NdsMachineSet, label: String) = NdsTmCatalog.find(set, label)?.moveName
        assertEquals("Earthquake", move(NdsMachineSet.DIAMOND_PEARL_PLATINUM, "TM26"))
        assertEquals("Defog", move(NdsMachineSet.DIAMOND_PEARL_PLATINUM, "HM05"))
        assertEquals("Whirlpool", move(NdsMachineSet.HEARTGOLD_SOULSILVER, "HM05"))
        assertEquals("Hone Claws", move(NdsMachineSet.BLACK_WHITE, "TM01"))
        assertEquals("Snarl", move(NdsMachineSet.BLACK2_WHITE2, "TM95"))
        assertEquals("Dive", move(NdsMachineSet.BLACK_WHITE, "HM06"))
        assertNull(move(NdsMachineSet.BLACK_WHITE, "HM07"))
        assertNull(move(NdsMachineSet.HEARTGOLD_SOULSILVER, "TM93"))
    }

    @Test
    fun everyRetailProfileHasOneMachineListAndHacksHaveNone() {
        assertEquals(retailIds.toSet(), NdsMachineSet.values().flatMap { it.profileIds }.toSet())
        assertEquals(retailIds.size, NdsMachineSet.values().sumOf { it.profileIds.size })
        for (id in retailIds) assertNotNull(id, NdsTmCatalog.machinesForProfile(id))
        for (id in hackIds + "vanilla_emerald") assertNull(id, NdsTmCatalog.machinesForProfile(id))
    }

    // --- hack overrides --------------------------------------------------------------------------

    @Test
    fun onlyHacksHaveAnOverridePackAndItIsAlwaysAnEstimate() {
        for (id in retailIds + listOf("", "vanilla_platinum", "NDS_RENEGADE_PLATINUM")) {
            assertNull(id, NdsDrayanoOverrides.overridePackFor(id))
        }
        for (id in hackIds) {
            val pack = pack(id)
            assertEquals(id, pack.profileId)
            assertEquals(id, NdsDrayanoOverrides.forProfile(id), pack.rules)
            assertTrue(id, pack.isEstimate)
            assertEquals(id, NdsOverrideProvenance.DOCUMENTED_HACK_REFERENCE, pack.provenance)
            assertTrue(id, "not from your ROM" in pack.estimateDisclaimer)
            assertTrue(id, pack.mechanicsSummary().endsWith(pack.estimateDisclaimer))
            assertFalse(id, pack.mechanicsSummary().contains("verified", ignoreCase = true))
        }
    }

    @Test
    fun fairyExistsOnlyInRenegadePlatinumAndRedux() {
        assertEquals(listOf(true, false, true, false), hackIds.map { pack(it).hasFairyType })
        for (id in hackIds.filter { !pack(it).hasFairyType }) {
            val pack = pack(id)
            assertTrue(id, pack.speciesOverrides.values.none { PokemonType.FAIRY in it.types.orEmpty() })
            assertTrue(id, pack.moveOverrides.values.none { it.type == PokemonType.FAIRY })
            assertNull("$id leaves Clefable alone", pack.speciesOverride(36))
        }
        for (id in hackIds.filter { pack(it).hasFairyType }) {
            assertEquals(id, listOf(PokemonType.FAIRY), pack(id).speciesOverride(36)?.types)
        }
        // Sylveon and Cottonee: outside Gen 4, and only Cottonee is inside Gen 5.
        assertNull(pack("nds_blaze_black2_volt_white2_redux").speciesOverride(700))
        assertNull(pack("nds_renegade_platinum").speciesOverride(546))
        assertNotNull(pack("nds_blaze_black2_volt_white2_redux").speciesOverride(546))
    }

    @Test
    fun overridesStayInsideTheGenerationAndHoldPlausibleValues() {
        for (id in hackIds) {
            val pack = pack(id)
            val retail = retailPack(pack.generation)
            for ((speciesId, change) in pack.speciesOverrides) {
                assertNotNull("$id $speciesId", retail.getSpecies(speciesId))
                assertTrue("$id $speciesId says something", change.types != null || change.baseStats != null || change.note != null)
                change.types?.let { assertTrue("$id $speciesId", it.size in 1..2 && it.toSet().size == it.size) }
                change.baseStats?.let {
                    assertTrue("$id $speciesId", listOf(it.hp, it.atk, it.def, it.spa, it.spd, it.spe).all { s -> s in 1..255 })
                    assertTrue("$id $speciesId ${it.total}", it.total in 200..720)
                }
            }
            for ((moveId, change) in pack.moveOverrides) {
                val original = retail.getMove(moveId)
                assertNotNull("$id $moveId", original)
                assertEquals("$id $moveId", original!!.name, change.replaces ?: change.name)
                assertTrue("$id $moveId", change.power in 0..250)
                assertEquals("$id $moveId", change.category == MoveCategory.STATUS, change.power == 0)
            }
            for (evolution in pack.evolutionChanges.values.flatten()) {
                assertValid(id, evolution, retail)
                assertFalse("$id $evolution", evolution.trigger.needsTrade)
            }
        }
    }

    @Test
    fun documentedChangesOfEachHack() {
        val renegade = pack("nds_renegade_platinum")
        assertEquals(36, renegade.evolutionChange(64).single().minLevel)
        assertEquals(listOf(PokemonType.ELECTRIC, PokemonType.FIGHTING), renegade.speciesOverride(466)?.types)
        assertEquals("Moonblast", renegade.moveOverride(461)?.name)
        assertEquals("Lunar Dance", renegade.moveOverride(461)?.replaces)

        val sacredGold = pack("nds_sacred_gold_storm_silver")
        assertEquals(NdsEvolution(64, 65, USE_ITEM, "Covenant Orb"), sacredGold.evolutionChange(64).single())
        assertEquals(setOf(196, 197, 470, 471), sacredGold.evolutionChange(133).map { it.toId }.toSet())
        assertEquals(listOf(60, 60, 60), listOf(15, 70, 249).map { sacredGold.moveOverride(it)?.power })

        val redux = pack("nds_blaze_black2_volt_white2_redux")
        assertEquals("Link Cable", redux.evolutionChange(533).single().detail)
        assertEquals(listOf(PokemonType.ICE, PokemonType.FIGHTING), redux.speciesOverride(614)?.types)

        val kaizo = pack("nds_platinum_kaizo")
        assertTrue(kaizo.speciesOverrides.isEmpty() && kaizo.moveOverrides.isEmpty() && kaizo.evolutionChanges.isEmpty())
        assertTrue("Set mode" in kaizo.mechanicsSummary())
        assertNull(renegade.speciesOverride(25))
        assertTrue(renegade.evolutionChange(25).isEmpty())
    }
}
