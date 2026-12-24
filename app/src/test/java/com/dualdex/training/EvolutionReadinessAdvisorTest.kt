package com.dualdex.training

import com.dualdex.pokemon.EvolutionCondition
import com.dualdex.pokemon.EvolutionMethod
import com.dualdex.pokemon.GameDataPack
import com.dualdex.pokemon.Gen3Evolutions
import com.dualdex.pokemon.Gen3VanillaDataPack
import com.dualdex.pokemon.ItemDatabase
import com.dualdex.pokemon.ModernDataPack
import com.dualdex.pokemon.MoveInfo
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.pokemon.ProfileOverlayDataPack
import com.dualdex.pokemon.ReviewedVanillaInPlaceConfigs
import com.dualdex.pokemon.RuntimeRomDataPack
import com.dualdex.pokemon.RuntimeRomTableReader
import com.dualdex.pokemon.hns.HeartAndSoul205DataPack
import com.dualdex.pokemon.hns.Hns205ItemCatalogue
import com.dualdex.pokemon.hns.Hns205SpeciesMechanics
import com.dualdex.pokemon.rowe.RoweDataPack
import com.dualdex.pokemon.unbound.UnboundDataPack
import com.dualdex.romhack.SpeciesOverride
import com.dualdex.training.EvolutionReadiness.APPROACHING
import com.dualdex.training.EvolutionReadiness.FINAL_OR_UNKNOWN
import com.dualdex.training.EvolutionReadiness.FUTURE
import com.dualdex.training.EvolutionReadiness.READY_NOW
import com.dualdex.training.EvolutionReadiness.UNAVAILABLE_IN_GAME
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EvolutionReadinessAdvisorTest {
    private val hns = HeartAndSoul205DataPack
    private val vanilla = Gen3VanillaDataPack

    private fun vanillaAdvice(mon: ParsedPokemon, gameId: Int = EMERALD) = EvolutionReadinessAdvisor.advise(mon, vanilla, gameId, gen3Item)!!
    private fun hnsAdvice(mon: ParsedPokemon) = EvolutionReadinessAdvisor.advise(mon, hns, HNS, expansionItem)!!
    private fun EvolutionAdvice.option(target: String) = options.first { it.targetName == target }

    private fun item(symbol: String) = Hns205ItemCatalogue.getBySymbol(symbol)!!.itemId

    // ---- Level-up --------------------------------------------------------------------------

    @Test
    fun levelUpEvolutionMovesFromFutureToApproachingToReady() {
        // Vanilla Kirlia is internal row 393 (#281).
        assertEquals("Kirlia", vanilla.getSpeciesByRomSpeciesId(393)?.name)
        fun at(level: Int) = vanillaAdvice(playerMon(393, level))
        assertEquals(FUTURE, at(26).readiness)
        assertEquals(APPROACHING, at(27).readiness)
        assertEquals("2 levels to Gardevoir (Lv. 30)", at(28).headline)
        assertEquals("1 level to Gardevoir (Lv. 30)", at(29).headline)
        assertEquals(READY_NOW, at(30).readiness)
        assertEquals("Level up to evolve into Gardevoir", at(30).headline)
        assertNull(at(30).everstoneWarning)
    }

    @Test
    fun retailLevel100PokemonAreNotPromisedALevelUp() {
        val advice = vanillaAdvice(playerMon(393, 100))
        assertEquals(FUTURE, advice.readiness)
        assertTrue(advice.headline.contains("already Lv. 100"))
    }

    // ---- Everstone -------------------------------------------------------------------------

    @Test
    fun everstoneWarnsOnlyWhenAnEvolutionIsReady() {
        assertEquals("Everstone", gen3Item(195))
        val ready = vanillaAdvice(playerMon(393, 34, heldItem = 195))
        assertEquals(READY_NOW, ready.readiness)
        assertEquals("Holding an Everstone: take it off to evolve into Gardevoir", ready.everstoneWarning)
        assertNull(vanillaAdvice(playerMon(393, 28, heldItem = 195)).everstoneWarning)
        assertNull(vanillaAdvice(playerMon(393, 34, heldItem = 195).copy(heldItemKnown = false)).everstoneWarning)
    }

    @Test
    fun hnsEverstoneUsesTheExpansionItemIdAndSparesKadabra() {
        val everstone = item("ITEM_EVERSTONE")
        assertNotNull(hnsAdvice(playerMon(281, 34, heldItem = everstone)).everstoneWarning)
        assertNull("195 is another item in H&S", hnsAdvice(playerMon(281, 34, heldItem = 195)).everstoneWarning)
        val kadabra = hnsAdvice(playerMon(64, 42, heldItem = everstone))
        assertEquals(READY_NOW, kadabra.readiness)
        assertNull(kadabra.everstoneWarning)
    }

    // ---- Friendship ------------------------------------------------------------------------

    @Test
    fun friendshipThresholdIs220WithAThirtyPointApproachWindow() {
        fun golbat(friendship: Int) = vanillaAdvice(playerMon(42, 40, friendship = friendship))
        assertEquals(FUTURE, golbat(189).readiness)
        assertEquals(APPROACHING, golbat(190).readiness)
        assertEquals("Friendship 205/220 — 15 more for Crobat", golbat(205).headline)
        assertEquals(READY_NOW, golbat(220).readiness)
        assertTrue(golbat(220).headline.contains("FireRed/LeafGreen: needs the National Dex"))
    }

    @Test
    fun eeveeListsStonesAsReadyAndBothFriendshipPaths() {
        val advice = vanillaAdvice(playerMon(133, 20, friendship = 205))
        assertEquals(READY_NOW, advice.readiness)
        assertEquals("Can evolve into Jolteon/Vaporeon/Flareon", advice.headline)
        assertTrue(advice.option("Flareon").summary.contains("Fire Stone"))
        assertEquals(APPROACHING, advice.option("Espeon").readiness)
        assertTrue(advice.option("Umbreon").summary.startsWith("Friendship 205/220 — 15 more for Umbreon"))
    }

    @Test
    fun timedEvolutionsAreUnavailableWithoutAClock() {
        val eevee = playerMon(133, 20, friendship = 255)
        for (gameId in listOf(FIRERED, LEAFGREEN)) {
            val advice = vanillaAdvice(eevee, gameId)
            for (target in listOf("Espeon", "Umbreon")) {
                assertEquals(UNAVAILABLE_IN_GAME, advice.option(target).readiness)
                assertTrue(advice.option(target).summary.contains("no clock"))
            }
            assertEquals("Can evolve into Jolteon/Vaporeon/Flareon", advice.headline)
            assertEquals("untimed friendship still works", READY_NOW, vanillaAdvice(playerMon(42, friendship = 220), gameId).readiness)
        }
        for (gameId in listOf(EMERALD, RUBY, SAPPHIRE)) for (target in listOf("Espeon", "Umbreon")) {
            assertEquals(READY_NOW, vanillaAdvice(eevee, gameId).option(target).readiness)
            assertEquals(FUTURE, vanillaAdvice(eevee.copy(friendship = 100), gameId).option(target).readiness)
        }
        val timed = RuntimeRomTableReader.GEN3_INTERNAL_TO_NATIONAL_DEX.keys.flatMap(Gen3Evolutions::get).filter { it.requiresClock }
        assertEquals(listOf(196, 197), timed.map { it.targetSpeciesId })
    }

    @Test
    fun milcerysSpinEvolutionsKeepTheirRequirement() {
        val options = hnsAdvice(playerMon(868, 20)).options
        assertEquals("no path is merged away", hns.getEvolutions(868)!!.size, options.size)
        assertEquals(63, options.count { it.method == EvolutionMethod.OTHER }) // 7 sweets, 9 forms each.
        // The game keeps counting for 60 frames after the last turn, so 5 and 10 counted seconds are 4 and 9 of turning.
        val timeout = "including the 1 second after the last turn)"
        val possible = options.filter { it.readiness == FUTURE }.map { it.summary }
        for ((spin, count) in listOf(
            "by spinning clockwise for at least 4 but under 9 seconds (5 to under 10 counted, $timeout" to 14,
            "by spinning counterclockwise for less than 4 seconds (under 5 counted, $timeout" to 14,
            "by spinning counterclockwise for at least 4 but under 9 seconds (5 to under 10 counted, $timeout" to 14,
            "by spinning in either direction for at least 9 seconds (10 or more counted, $timeout" to 7
        )) assertEquals(spin, count, possible.count { it.contains(spin) })
        assertEquals(49, possible.size)
    }

    @Test
    fun milcerysShortClockwiseSpinIsUnavailable() {
        val rules = hns.getEvolutions(868)!!.filter { it.method == EvolutionMethod.OTHER }
        assertEquals(63, rules.distinct().size)
        assertEquals(14, rules.count { it.unavailableReason != null })
        val all = hnsAdvice(playerMon(868, 20)).options.filter { it.readiness == UNAVAILABLE_IN_GAME }
        assertEquals(14, all.size)
        for (option in all) {
            assertTrue(option.summary, option.summary.contains("is not possible by a short clockwise spin"))
            assertTrue(option.summary, option.summary.contains("H&S 2.0.5 bug"))
        }

        val sweet = item("ITEM_STRAWBERRY_SWEET")
        val strawberry = hnsAdvice(playerMon(868, 20, heldItem = sweet)).options.filter { it.summary.contains("holding ${expansionItem(sweet)}") }
        assertEquals(9, strawberry.size)
        val day = strawberry.filter { it.summary.contains("during the day") }
        assertEquals(4, day.size)
        assertTrue(day.single { it.readiness == UNAVAILABLE_IN_GAME }.summary.contains("short clockwise spin"))
        assertEquals(3, day.count { it.readiness == FUTURE && it.summary.contains("by spinning") })
        assertEquals(FUTURE, strawberry.single { it.summary.contains("in the evening") }.readiness)
    }

    @Test
    fun evolutionsSharingAGaugeAreReadTogether() {
        // Eevee without its stones isolates the shared Espeon/Umbreon headline.
        val friendshipOnly = object : GameDataPack by vanilla {
            override fun getEvolutions(romSpeciesId: Int) =
                vanilla.getEvolutions(romSpeciesId)?.filter { it.method == EvolutionMethod.LEVEL_UP }
        }
        val advice = EvolutionReadinessAdvisor.advise(playerMon(133, 20, friendship = 205), friendshipOnly, EMERALD, gen3Item)!!
        assertEquals("Friendship 205/220 — 15 more for Espeon/Umbreon", advice.headline)
    }

    // ---- Items, trades, moves and other conditions -----------------------------------------

    @Test
    fun itemAndTradeEvolutionsNameTheirRequirement() {
        val vulpix = vanillaAdvice(playerMon(37, 5))
        assertEquals(READY_NOW, vulpix.readiness)
        assertEquals("Use Fire Stone to evolve into Ninetales", vulpix.headline)
        val onix = vanillaAdvice(playerMon(95, 50, heldItem = 199))
        assertEquals(FUTURE, onix.readiness)
        assertTrue(onix.headline.startsWith("Trade to evolve into Steelix holding Metal Coat"))
        assertEquals("H&S adds a no-trade path", READY_NOW, hnsAdvice(playerMon(64, 42)).readiness)
        assertEquals(APPROACHING, hnsAdvice(playerMon(64, 40)).readiness)
    }

    @Test
    fun moveEvolutionsNeedTheMove() {
        for ((species, move, target) in listOf(
            Triple(221, "Ancient Power", "Mamoswine"), Triple(439, "Mimic", "Mr. Mime"), Triple(108, "Rollout", "Lickilicky")
        )) {
            val moveId = (1..934).mapNotNull(hns::getMove).first { it: MoveInfo -> it.name == move }.id
            val without = hnsAdvice(playerMon(species, 40)).option(target)
            assertEquals(target, FUTURE, without.readiness)
            assertTrue(without.summary, without.summary.contains("knowing $move"))
            assertEquals(target, READY_NOW, hnsAdvice(playerMon(species, 40, moves = intArrayOf(0, moveId, 0, 0))).option(target).readiness)
        }
    }

    @Test
    fun tyrogueFollowsItsAttackAndDefense() {
        fun ready(attack: Int, defense: Int) = vanillaAdvice(playerMon(236, 20, attack = attack, defense = defense))
            .options.filter { it.readiness == READY_NOW }.map { it.targetName }
        assertEquals(listOf("Hitmonlee"), ready(30, 20))
        assertEquals(listOf("Hitmonchan"), ready(20, 30))
        assertEquals(listOf("Hitmontop"), ready(25, 25))
    }

    @Test
    fun branchesThisIndividualCanNeverTakeAreHidden() {
        // Wurmple (row 290): (pid >> 16) % 10 of 4 is Silcoon, 5 is Cascoon.
        assertEquals("Wurmple", vanilla.getSpeciesByRomSpeciesId(290)?.name)
        assertEquals(listOf("Silcoon"), vanillaAdvice(playerMon(290, 7, pid = 4L shl 16)).options.map { it.targetName })
        assertEquals(listOf("Cascoon"), vanillaAdvice(playerMon(290, 7, pid = 5L shl 16)).options.map { it.targetName })
        // Kirlia is 50% female: low PID byte 0 is female, 255 male; Gallade is male only.
        assertEquals(listOf("Gardevoir"), hnsAdvice(playerMon(281, 30, pid = 0L)).options.map { it.targetName })
        assertEquals(setOf("Gardevoir", "Gallade"), hnsAdvice(playerMon(281, 30, pid = 255L)).options.map { it.targetName }.toSet())
        val maleCombee = hnsAdvice(playerMon(415, 30, pid = 255L))
        assertEquals(FINAL_OR_UNKNOWN, maleCombee.readiness)
        assertTrue(maleCombee.headline.contains("cannot evolve"))
    }

    @Test
    fun unreadableConditionsNeverReportReady() {
        val feebas = hns.getEvolutions(349)!!
        assertTrue(feebas.any { r -> r.conditions.any { it is EvolutionCondition.Circumstance && it.text.contains("Beauty") } })
        assertEquals(FUTURE, hnsAdvice(playerMon(349, 50)).options.first { it.summary.contains("Beauty") }.readiness)
        assertEquals(FUTURE, hnsAdvice(playerMon(133, 50)).options.first { it.summary.contains("Ilex Forest") }.readiness)
        // Time of day comes round by itself, so it is a reminder rather than a blocker.
        val umbreon = hnsAdvice(playerMon(133, 50, friendship = 220)).option("Umbreon")
        assertEquals(READY_NOW, umbreon.readiness)
        assertTrue(umbreon.summary.contains("at night"))
    }

    // ---- Slots and packs without data ------------------------------------------------------

    @Test
    fun eggsEmptyAndInvalidSlotsAreSkipped() {
        for (mon in listOf(playerMon(393, isEgg = true), playerMon(393, isEmpty = true), playerMon(393, isValid = false))) {
            assertNull(EvolutionReadinessAdvisor.advise(mon, vanilla, EMERALD, gen3Item))
        }
    }

    @Test
    fun finalFormsAndMissingTablesAreDistinguished() {
        val dragonite = vanillaAdvice(playerMon(149, 60))
        assertEquals(FINAL_OR_UNKNOWN, dragonite.readiness)
        assertEquals("Does not evolve", dragonite.headline)
        for (pack in listOf(ModernDataPack, RoweDataPack, UnboundDataPack)) {
            assertNull(pack.id, pack.getEvolutions(1))
            val advice = EvolutionReadinessAdvisor.advise(playerMon(1, 50), pack, 0, expansionItem)!!
            assertEquals(FINAL_OR_UNKNOWN, advice.readiness)
            assertTrue(advice.headline.startsWith("No evolution data"))
        }
    }

    @Test
    fun overlaysAndModifiedRomsNeverInheritRetailEvolutions() {
        val overlay = ProfileOverlayDataPack(
            vanilla, mapOf(4 to SpeciesOverride(name = "Custom", type1 = "Fire", type2 = null, hp = 1, atk = 1, def = 1, spa = 1, spd = 1, spe = 1))
        )
        assertNull(overlay.getEvolutions(4))
        assertEquals(vanilla.getEvolutions(1), overlay.getEvolutions(1))

        fun runtime(sha: String) = RuntimeRomDataPack(
            romSha256 = sha, id = "test", generation = 3, hasFairyType = false, hasPhysicalSpecialSplit = false,
            speciesById = mapOf(1 to vanilla.getSpecies(1)!!), movesById = emptyMap(), itemsById = emptyMap(), typeChart = null
        )
        assertEquals(vanilla.getEvolutions(1), runtime(ReviewedVanillaInPlaceConfigs.RUBY_V11_SHA256).getEvolutions(1))
        assertNull(runtime(ReviewedVanillaInPlaceConfigs.RUBY_V11_SHA256).getEvolutions(4))
        assertNull(runtime(ReviewedVanillaInPlaceConfigs.EMERALD_KAIZO_SHA256).getEvolutions(1))
        assertNull(runtime(ReviewedVanillaInPlaceConfigs.EMERALD_LEGACY_114_SHA256).getEvolutions(1))
    }

    // ---- Table integrity -------------------------------------------------------------------

    @Test
    fun vanillaTableIsCompleteAndResolvable() {
        val rows = RuntimeRomTableReader.GEN3_INTERNAL_TO_NATIONAL_DEX.keys.associateWith(Gen3Evolutions::get).filterValues { it.isNotEmpty() }
        assertEquals(172, rows.size)
        assertEquals(184, rows.values.sumOf { it.size })
        for (rule in rows.values.flatten()) {
            assertNotNull(vanilla.getSpeciesByRomSpeciesId(rule.targetSpeciesId))
            val items = listOf(rule.itemId) + rule.conditions.filterIsInstance<EvolutionCondition.HoldsItem>().map { it.itemId }
            items.filter { it != 0 }.forEach { assertFalse(gen3Item(it), gen3Item(it).startsWith("Item #")) }
        }
    }

    @Test
    fun hnsTableCoversCanEvolveAndResolvesEveryId() {
        val ids = (1 until Hns205SpeciesMechanics.SPECIES_COUNT).filter { hns.getSpecies(it) != null }
        val evolving = ids.filter { hns.getEvolutions(it)!!.isNotEmpty() }
        assertEquals(535, evolving.size)
        // canEvolve currently misses species whose evolutions all carry conditions (e.g. Chansey), so it
        // is a subset of this table rather than equal to it.
        assertEquals(emptyList<Int>(), ids.filter { Hns205SpeciesMechanics.canEvolve(it) == true } - evolving.toSet())
        for (id in evolving) for (rule in hns.getEvolutions(id)!!) {
            assertNotNull("$id", hns.getSpecies(rule.targetSpeciesId))
            val items = listOf(rule.itemId) + rule.conditions.filterIsInstance<EvolutionCondition.HoldsItem>().map { it.itemId }
            for (itemId in items.filter { it != 0 }) {
                fun key(name: String) = name.lowercase().filter(Char::isLetterOrDigit)
                assertEquals(key(Hns205ItemCatalogue.get(itemId)!!.sourceName!!), key(ItemDatabase.get(itemId, isExpansion = true).name))
            }
            rule.conditions.filterIsInstance<EvolutionCondition.KnowsMove>().forEach { assertNotNull(hns.getMove(it.moveId)) }
        }
    }
}
