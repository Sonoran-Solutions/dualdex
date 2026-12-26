package com.dualdex.companion.ui

import com.dualdex.pokemon.BagItemSlot
import com.dualdex.pokemon.BagPocketType
import com.dualdex.pokemon.BagSnapshot
import com.dualdex.pokemon.Gen3VanillaDataPack
import com.dualdex.pokemon.PokedexFilter
import com.dualdex.pokemon.PokedexSnapshot
import com.dualdex.pokemon.PokemonType
import com.dualdex.search.CompanionSearchEngine
import com.dualdex.search.SpeciesSearchFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PokedexAndBagFilterTest {
    private val pack = Gen3VanillaDataPack
    private val fireRed = 2
    private val kanto = (1..151).toList()

    private fun live(vararg seen: Int, caught: Set<Int> = emptySet()) =
        PokedexSnapshot.fromDexSets(seen = seen.toSet(), caught = caught, maxDexEntries = 151)

    private fun types(snapshot: PokedexSnapshot?, spoilerSafe: Boolean = true) =
        PokedexScreenFilter.typeChoices(kanto, pack, snapshot, spoilerSafe).toSet()

    @Test
    fun typePillsNeverRevealTypesOfUnseenSpecies() {
        // Bulbasaur alone offers its primary and secondary type, and nothing from the hidden roster.
        assertEquals(setOf(PokemonType.GRASS, PokemonType.POISON), types(live(1)))
        assertEquals(emptySet<PokemonType>(), types(live()))
    }

    @Test
    fun newlySeenSpeciesUnlockTheirTypes() {
        val before = types(live(1))
        assertFalse(PokemonType.DRAGON in before || PokemonType.STEEL in before)
        assertEquals(before + PokemonType.DRAGON, types(live(1, 147))) // Dratini
        assertEquals(before + PokemonType.ELECTRIC + PokemonType.STEEL, types(live(1, 81))) // Magnemite
    }

    @Test
    fun showingSpoilersOrBrowsingReferenceDataOffersEveryType() {
        val all = types(live(1), spoilerSafe = false)
        assertTrue(PokemonType.DRAGON in all && PokemonType.STEEL in all)
        assertEquals(all, types(snapshot = null))
    }

    @Test
    fun fuzzySearchRespectsStatusAndSpoilerSafeTypeFilters() {
        val snapshot = live(1, 4, caught = setOf(1))
        fun ids(
            status: PokedexFilter = PokedexFilter.ALL,
            types: Set<PokemonType> = emptySet(),
            query: String = "",
            live: PokedexSnapshot? = snapshot
        ) = CompanionSearchEngine.searchSpecies(
            pack, SpeciesSearchFilter(query = query, types = types, status = status), live, kanto
        ).map { it.dexNum }

        val fire = setOf(PokemonType.FIRE)
        val grassPoison = setOf(PokemonType.GRASS, PokemonType.POISON)
        assertEquals(listOf(1), ids(PokedexFilter.CAUGHT))
        assertEquals(listOf(1, 4), ids(PokedexFilter.SEEN))
        assertEquals(149, ids(PokedexFilter.UNSEEN).size)
        assertEquals(listOf(4), ids(types = fire))
        assertEquals(listOf(1), ids(PokedexFilter.CAUGHT, grassPoison, query = "bulbasuar"))
        assertTrue(ids(PokedexFilter.UNSEEN, fire, query = "#6").isEmpty())
        assertTrue(ids(PokedexFilter.SEEN, live = null).isEmpty())
        assertTrue(ids(PokedexFilter.UNSEEN, live = null).isEmpty())
        assertEquals(listOf(6), ids(types = fire, query = "charzard", live = null))
    }

    private val bag = BagSnapshot(
        mapOf(
            BagPocketType.ITEMS to listOf(BagItemSlot(13, 4), BagItemSlot(14, 1)), // Potion, Antidote
            BagPocketType.POKE_BALLS to listOf(BagItemSlot(4, 12)) // Poke Ball
        )
    )

    private fun matches(query: String) = BagTrainerScreenModel.matchCounts(bag, query, fireRed, pack)

    @Test
    fun bagCountsMatchesInEveryPocket() {
        val blank = matches("")
        assertEquals(BagPocketType.values().toSet(), blank.keys)
        assertEquals(2, blank[BagPocketType.ITEMS])
        assertEquals(1, blank[BagPocketType.POKE_BALLS])
        assertEquals(0, blank[BagPocketType.BERRIES])
        assertEquals(1, matches("potion")[BagPocketType.ITEMS])
        assertEquals(0, matches("potion")[BagPocketType.POKE_BALLS])
        assertEquals(1, matches("#14")[BagPocketType.ITEMS])
    }

    @Test
    fun bagStatusPointsToThePocketWithTheMatch() {
        fun status(pocket: BagPocketType, query: String) =
            BagTrainerScreenModel.itemStatus(pocket, bag.itemsIn(pocket).size, query, matches(query))
        assertEquals("", status(BagPocketType.ITEMS, ""))
        assertEquals("This pocket is empty.", status(BagPocketType.BERRIES, " "))
        assertEquals("1 of 2 in Items.", status(BagPocketType.ITEMS, "potion"))
        assertEquals("No matches in Items. Also in: Balls (1).", status(BagPocketType.ITEMS, "ball"))
        assertEquals("No matches in Items.", status(BagPocketType.ITEMS, "zzz"))
    }

    @Test
    fun badgeSummaryCoversNoneSomeAndAll() {
        assertEquals("Badges: not available for this game", BagTrainerScreenModel.badgeSummary(0, 0))
        assertEquals("Badges  3 / 8", BagTrainerScreenModel.badgeSummary(3, 8))
        assertEquals("Badges  8 / 8 · All earned", BagTrainerScreenModel.badgeSummary(8, 8))
    }
}
