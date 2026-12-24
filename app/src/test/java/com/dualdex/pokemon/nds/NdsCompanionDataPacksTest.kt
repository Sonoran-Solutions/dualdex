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

    /** Two ways to the same evolution are fine; the same way listed twice is not. */
    private fun assertNoMethodTwice(label: String, table: List<NdsEvolution>) =
        assertEquals(label, emptyList<Any>(),
            table.groupBy { Triple(it.fromId, it.toId, it.trigger) }.values.filter { it.size > 1 })

    // --- evolutions ------------------------------------------------------------------------------

    @Test
    fun evolutionsStayInsideTheirGenerationWithoutDuplicates() {
        for (generation in listOf(4, 5)) {
            val table = NdsEvolutionTable.forGeneration(generation)
            table.forEach { assertValid("Gen $generation", it, retailPack(generation)) }
            assertNoMethodTwice("Gen $generation", table)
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
        // Feebas uses Beauty in Gen 4; Gen 5 adds a Prism Scale trade and still honors Beauty from Gen 4.
        assertEquals(NdsEvolutionTrigger.CONTEST_BEAUTY, only(4, 349).trigger)
        val gen5Feebas = NdsEvolutionTable.evolutionsFrom(5, 349)
        assertEquals(listOf(350, 350), gen5Feebas.map { it.toId })
        assertEquals(setOf(NdsEvolutionTrigger.CONTEST_BEAUTY, TRADE_HOLDING_ITEM), gen5Feebas.map { it.trigger }.toSet())
        assertEquals("Prism Scale", gen5Feebas.single { it.trigger == TRADE_HOLDING_ITEM }.detail)
        // A moved place replaces the old one instead of adding to it.
        assertEquals(7, NdsEvolutionTable.evolutionsFrom(5, 133).size)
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
        assertEquals("Earthquake", move(NdsMachineSet.PLATINUM, "TM26"))
        assertEquals("Defog", move(NdsMachineSet.DIAMOND_PEARL, "HM05"))
        assertEquals("Whirlpool", move(NdsMachineSet.HEARTGOLD_SOULSILVER, "HM05"))
        assertEquals("Hone Claws", move(NdsMachineSet.BLACK_WHITE, "TM01"))
        assertEquals("Snarl", move(NdsMachineSet.BLACK2_WHITE2, "TM95"))
        assertEquals("Dive", move(NdsMachineSet.BLACK_WHITE, "HM06"))
        assertNull(move(NdsMachineSet.BLACK_WHITE, "HM07"))
        assertNull(move(NdsMachineSet.HEARTGOLD_SOULSILVER, "TM93"))
    }

    @Test
    fun machineLocationsFollowTheVersion() {
        fun where(profileId: String, label: String) =
            NdsTmCatalog.machinesForProfile(profileId)!!.single { it.label == label }.locationHint
        for (id in listOf("nds_diamond", "nds_pearl")) {
            assertEquals(id, "Lost Tower", where(id, "HM04"))
            assertEquals(id, "Great Marsh", where(id, "HM05"))
            assertEquals(id, "Battle Park", where(id, "TM04"))
        }
        assertEquals("Iron Island, from Riley", where("nds_platinum", "HM04"))
        assertEquals("Solaceon Ruins", where("nds_platinum", "HM05"))
        assertEquals("Battle Frontier", where("nds_platinum", "TM04"))
        for (id in listOf("nds_diamond", "nds_pearl", "nds_platinum")) {
            assertEquals(id, "Route 223", where(id, "TM18"))
            assertEquals(id, "Survival Area", where(id, "TM42"))
            assertEquals(id, "Route 204", where(id, "TM78"))
        }
        for (id in listOf("nds_heartgold", "nds_soulsilver")) {
            assertEquals(id, "Goldenrod Department Store", where(id, "TM22"))
        }
        // Snarl's event item was never given out for Black and White.
        for (id in listOf("nds_black", "nds_white")) {
            assertTrue(id, "Unobtainable" in where(id, "TM95") && "never released" in where(id, "TM95"))
        }
        for (id in listOf("nds_black2", "nds_white2")) assertEquals(id, "Lostlorn Forest", where(id, "TM95"))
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
            assertNoMethodTwice(id, pack.evolutionChanges.values.flatten())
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

        // Each total is the one its document states.
        for ((species, stats, total) in listOf(
            Triple(83, NdsBaseStats(55, 110, 55, 60, 65, 105), 450), // Farfetch'd
            Triple(18, NdsBaseStats(103, 91, 75, 70, 70, 91), 500), // Pidgeot
            Triple(168, NdsBaseStats(70, 90, 70, 60, 60, 80), 430) // Ariados
        )) {
            assertEquals(stats, sacredGold.speciesOverride(species)?.baseStats)
            assertEquals(total, stats.total)
        }

        val redux = pack("nds_blaze_black2_volt_white2_redux")
        assertEquals(
            setOf(
                NdsEvolution(588, 589, USE_ITEM, "Metal Coat"),
                NdsEvolution(588, 589, NdsEvolutionTrigger.LEVEL_WITH_PARTY_MEMBER, "Shelmet in the party")
            ),
            redux.evolutionChange(588).toSet()
        )
        assertEquals(
            setOf(
                NdsEvolution(616, 617, USE_ITEM, "Reaper Cloth"),
                NdsEvolution(616, 617, NdsEvolutionTrigger.LEVEL_WITH_PARTY_MEMBER, "Karrablast in the party")
            ),
            redux.evolutionChange(616).toSet()
        )
        assertEquals("Link Cable", redux.evolutionChange(533).single().detail)
        assertEquals(listOf(PokemonType.ICE, PokemonType.FIGHTING), redux.speciesOverride(614)?.types)

        val kaizo = pack("nds_platinum_kaizo")
        assertTrue(kaizo.speciesOverrides.isEmpty() && kaizo.moveOverrides.isEmpty() && kaizo.evolutionChanges.isEmpty())
        assertTrue("Set mode" in kaizo.mechanicsSummary())
        assertNull(renegade.speciesOverride(25))
        assertTrue(renegade.evolutionChange(25).isEmpty())
    }
}
