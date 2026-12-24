package com.dualdex.search

import com.dualdex.pokemon.Gen3VanillaDataPack
import com.dualdex.pokemon.ItemDatabase
import com.dualdex.pokemon.ModernDataPack
import com.dualdex.pokemon.MoveCategory
import com.dualdex.pokemon.PokedexFilter
import com.dualdex.pokemon.PokedexLogic
import com.dualdex.pokemon.PokedexSnapshot
import com.dualdex.pokemon.PokemonType
import com.dualdex.pokemon.hns.HeartAndSoul205DataPack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class FuzzyMatcherAndSearchTest {
    private val hns = HeartAndSoul205DataPack

    private fun tier(query: String, target: String) = FuzzyMatcher.match(query, target)?.tier

    private fun species(query: String) =
        CompanionSearchEngine.searchSpecies(ModernDataPack, SpeciesSearchFilter(query = query))

    private fun moves(query: String) = CompanionSearchEngine.searchMoves(hns, MoveSearchFilter(query = query))

    // ---- Matcher ---------------------------------------------------------------------------

    @Test
    fun tiersAreAssignedAndStrictlyOrdered() {
        val ranked = listOf(
            tier("thunder", "Thunder") to MatchTier.EXACT,
            tier("thun", "Thunder") to MatchTier.PREFIX,
            tier("punch", "Fire Punch") to MatchTier.WORD_BOUNDARY,
            tier("sd", "Swords Dance") to MatchTier.WORD_BOUNDARY,
            tier("eq", "Earthquake") to MatchTier.WORD_BOUNDARY,
            tier("quake", "Earthquake") to MatchTier.SUBSTRING,
            tier("flamthrw", "Flamethrower") to MatchTier.SUBSEQUENCE,
            tier("garchmp", "Garchomp") to MatchTier.SUBSEQUENCE,
            tier("pikuchu", "Pikachu") to MatchTier.TYPO
        )
        ranked.forEach { (actual, expected) -> assertEquals(expected, actual) }

        // The worst score of a tier still beats the best score of the next one.
        val longTarget = "x" + "a".repeat(63)
        val worstSubstring = FuzzyMatcher.match("aaa", longTarget)!!
        assertEquals(MatchTier.SUBSTRING, worstSubstring.tier)
        assertTrue(worstSubstring.score > MatchTier.SUBSEQUENCE.ceiling)
        assertTrue(MatchTier.values().toList().zipWithNext().all { (a, b) -> a.ceiling - b.ceiling == MatchTier.TIER_SPAN })
    }

    @Test
    fun typoBudgetDependsOnQueryLength() {
        assertNull("3 letters: no typos", tier("mwe", "Mew"))
        assertEquals("transposition is one edit", MatchTier.TYPO, tier("onxi", "Onix"))
        assertNull("4-6 letters: one typo only", tier("genagx", "Gengar"))
        assertEquals("7+ letters: two typos", MatchTier.TYPO, tier("charozord", "Charizard"))
        assertNull(tier("cherozord", "Charizard"))
        val one = FuzzyMatcher.match("charizerd", "Charizard")!!
        val two = FuzzyMatcher.match("cherizerd", "Charizard")!!
        assertTrue(one.score > two.score)

        assertEquals(1, FuzzyMatcher.editDistance("ca", "ac", 2))
        assertEquals(3, FuzzyMatcher.editDistance("ca", "abc", 3)) // OSA, not unrestricted Damerau
        assertEquals(3, FuzzyMatcher.editDistance("kitten", "sitting", 3))
        assertEquals(3, FuzzyMatcher.editDistance("kitten", "sitting", 2))
    }

    @Test
    fun namesIgnoreCaseAccentsAndPunctuation() {
        assertEquals(MatchTier.EXACT, tier("farfetchd", "Farfetch'd"))
        assertEquals(MatchTier.EXACT, tier("FARFETCH’D", "Farfetch'd"))
        assertEquals(MatchTier.EXACT, tier("mrmime", "Mr. Mime"))
        assertEquals(MatchTier.EXACT, tier("mr mime", "Mr. Mime"))
        assertEquals(MatchTier.EXACT, tier("hooh", "Ho-Oh"))
        assertEquals(MatchTier.EXACT, tier("flabebe", "Flabébé"))
        assertEquals("decomposed accents", MatchTier.EXACT, tier("Flabe\u0301be\u0301", "Flabébé"))
        assertEquals("full-width letters", MatchTier.EXACT, tier("ＭＥＷ", "Mew"))
        assertEquals(MatchTier.EXACT, tier("nidoran f", "Nidoran♀"))
        assertEquals(MatchTier.EXACT, tier("nidoran♂", "Nidoran♂"))
        assertFalse(tier("nidoran♂", "Nidoran♀") == MatchTier.EXACT)
    }

    @Test
    fun hostileQueriesAreBoundedAndNeverThrow() {
        assertEquals(FuzzyMatcher.MAX_LENGTH, FuzzyMatcher.normalize("a".repeat(10_000)).compact.length)
        assertTrue(FuzzyMatcher.normalize("\uFDFA".repeat(10_000)).compact.length <= FuzzyMatcher.MAX_LENGTH)
        val hostile = listOf(
            "a".repeat(10_000), "ab".repeat(5_000), "\u0000\u0007\u001B", "[.*+?()\\]", "((((", "\\",
            "\uD83D", "🔥🔥🔥", "#", "##25", "#99999999999999", "9".repeat(10_000)
        )
        for (query in hostile) {
            assertTrue(query.take(20), species(query).isEmpty())
            assertTrue(query.take(20), moves(query).isEmpty())
        }
        assertEquals("regex characters are only separators", 25, species("(pikachu)").first().dexNum)
        assertEquals(898, species("").size)
        assertEquals(898, species(" \t\n ").size)
    }

    // ---- Species ---------------------------------------------------------------------------

    @Test
    fun misspelledAndUnpunctuatedSpeciesRankFirst() {
        val expected = mapOf(
            "garchmp" to "Garchomp", "charzard" to "Charizard", "pikchu" to "Pikachu",
            "farfetchd" to "Farfetch'd", "mrmime" to "Mr. Mime", "hooh" to "Ho-Oh",
            "#25" to "Pikachu", "025" to "Pikachu", "25" to "Pikachu", "mew" to "Mew"
        )
        for ((query, name) in expected) {
            assertEquals(query, FuzzyMatcher.normalize(name).compact,
                FuzzyMatcher.normalize(species(query).first().species.name).compact)
        }
        assertEquals(listOf(25), species("#25").map { it.dexNum })
        assertEquals(listOf(25), species("025").map { it.dexNum })
        assertTrue(species("25").map { it.dexNum }.containsAll(listOf(25, 125, 250, 251, 259)))
        assertEquals("name hits precede type hits", listOf("Mew", "Mewtwo"), species("mew").take(2).map { it.species.name }.sorted())
    }

    @Test
    fun exactDexNumbersDoNotMatchDigitsInNames() {
        for (query in listOf("#2", " #2 ", "#002", "002")) {
            assertEquals(query, listOf("Ivysaur"), species(query).map { it.species.name })
            val inHns = CompanionSearchEngine.searchSpecies(hns, SpeciesSearchFilter(query = query))
            assertEquals(query, listOf("Ivysaur"), inHns.map { it.species.name })
        }
        assertEquals(listOf("Porygon2"), species("#233").map { it.species.name })
        assertEquals("Porygon2", species("porygon2").first().species.name)
        assertEquals("Porygon2", species("pory2").first().species.name)
        assertEquals("a bare number still lists partial matches", 2, species("2").first().dexNum)
        assertTrue(species("2").any { it.species.name == "Porygon2" })

        // A masked entry is found by its number but stays masked.
        val snapshot = PokedexSnapshot.fromDexSets(seen = setOf(1), caught = emptySet(), maxDexEntries = 251)
        val masked = CompanionSearchEngine.searchSpecies(hns, SpeciesSearchFilter(query = "#2"), snapshot).single()
        assertEquals("???", masked.displayName)
    }

    @Test
    fun referenceSearchCoversThePacksOwnNationalDex() {
        fun find(pack: com.dualdex.pokemon.GameDataPack, query: String) =
            CompanionSearchEngine.searchSpecies(pack, SpeciesSearchFilter(query = query))

        val hisui = mapOf(
            899 to "Wyrdeer", 900 to "Kleavor", 901 to "Ursaluna", 902 to "Basculegion", 903 to "Sneasler",
            904 to "Overqwil", 905 to "Enamorus"
        )
        // Later numbers differ from the species ID, and regional forms follow Pecharunt (#1025).
        val later = mapOf(906 to "Sprigatito", 956 to "Espathra", 1017 to "Ogerpon", 1025 to "Pecharunt", 1026 to "Rattata-A", 1080 to "Wooper-P")
        for ((dex, name) in hisui + later) {
            assertEquals(name, find(hns, "#$dex").single().species.name)
            assertEquals(name, find(hns, name).first().species.name)
            assertTrue(find(ModernDataPack, "#$dex").isEmpty())
            assertTrue(find(Gen3VanillaDataPack, "#$dex").isEmpty())
            assertFalse(find(Gen3VanillaDataPack, name).any { it.species.name == name })
        }
        val all = CompanionSearchEngine.searchSpecies(hns)
        assertEquals((1..1080).toList(), all.map { it.dexNum })
        assertEquals("no species row is listed twice", 1080, all.map { it.species.id }.toSet().size)
        assertTrue(all.all { PokedexLogic.hasVerifiedBaseStats(it.dexNum, hns) })
        assertNull(hns.romSpeciesIdForNationalDex(0))
        assertNull(hns.romSpeciesIdForNationalDex(1081))
        assertEquals(386, CompanionSearchEngine.searchSpecies(Gen3VanillaDataPack).size)
    }

    @Test
    fun explicitDexNumbersStayInsideThePacksNationalDex() {
        fun find(pack: com.dualdex.pokemon.GameDataPack, query: String, vararg dex: Int) =
            CompanionSearchEngine.searchSpecies(pack, SpeciesSearchFilter(query = query), dexNumbers = dex.toList())
                .map { it.dexNum to it.species.name }

        val deoxys = listOf(386 to "Deoxys")
        assertEquals(deoxys, find(Gen3VanillaDataPack, "#386", 386))
        assertTrue(find(Gen3VanillaDataPack, "#387", 387).isEmpty())
        assertTrue(find(Gen3VanillaDataPack, "Turtwig", 387).isEmpty())
        assertEquals(deoxys, find(Gen3VanillaDataPack, "", 386, 387))
        assertTrue(find(Gen3VanillaDataPack, "", -1, 0, 387, 898, 1081).isEmpty())

        assertEquals(listOf(387 to "Turtwig"), find(ModernDataPack, "#387", 387))
        assertEquals(listOf(898), find(ModernDataPack, "", 0, 898, 899).map { it.first })
        assertEquals(
            (899..905).toList() + 1080,
            find(hns, "", -1, 0, 899, 900, 901, 902, 903, 904, 905, 1080, 1081).map { it.first }
        )

        // The shared builder and a live Pokédex larger than the pack obey the same limit.
        assertEquals(listOf(386), PokedexLogic.buildEntries(380..400, Gen3VanillaDataPack, null).map { it.dexNum }.takeLast(1))
        val snapshot = PokedexSnapshot.fromDexSets(seen = setOf(386, 387), caught = emptySet(), maxDexEntries = 400)
        assertEquals(386, CompanionSearchEngine.searchSpecies(Gen3VanillaDataPack, snapshot = snapshot).last().dexNum)

        // A profile's own species stay available outside the base range.
        val custom = com.dualdex.romhack.SpeciesOverride(name = "Lichtoise", type1 = "Water", type2 = "Ghost")
        val overlay = com.dualdex.pokemon.ProfileOverlayDataPack(Gen3VanillaDataPack, mapOf(500 to custom))
        assertEquals(listOf(386 to "Deoxys", 500 to "Lichtoise"), find(overlay, "", 386, 387, 500))
    }

    @Test
    fun typeNameQueriesStillListThatType() {
        val fire = species("fire")
        assertTrue(fire.any { it.species.name == "Charizard" })
        assertTrue(fire.any { it.species.name == "Vulpix" })
    }

    @Test
    fun speciesFacetsCombine() {
        fun names(filter: SpeciesSearchFilter) = CompanionSearchEngine.searchSpecies(hns, filter).map { it.species.name }

        val fireFlying = CompanionSearchEngine.searchSpecies(
            hns, SpeciesSearchFilter(types = setOf(PokemonType.FIRE, PokemonType.FLYING))
        )
        assertTrue(fireFlying.map { it.species.name }.containsAll(listOf("Charizard", "Moltres")))
        assertTrue(fireFlying.all { setOf(it.species.type1, it.species.type2) == setOf(PokemonType.FIRE, PokemonType.FLYING) })

        val fast = CompanionSearchEngine.searchSpecies(hns, SpeciesSearchFilter(minSpeed = 130, minBst = 500))
        assertTrue(fast.any { it.species.name == "Jolteon" })
        assertTrue(fast.all { it.species.baseSpe >= 130 && it.baseStatTotal >= 500 })

        assertEquals(listOf("Shuckle"), names(SpeciesSearchFilter(minDefense = 230, minSpDef = 230)))
        assertTrue("Blissey" in names(SpeciesSearchFilter(minHp = 250)))
        assertTrue(CompanionSearchEngine.searchSpecies(hns, SpeciesSearchFilter(minAttack = 130, minSpAtk = 100))
            .all { it.species.baseAtk >= 130 && it.species.baseSpA >= 100 })
        assertEquals(listOf("Charizard"), names(SpeciesSearchFilter(query = "charzard", types = setOf(PokemonType.FLYING))))
        assertThrows(IllegalArgumentException::class.java) { SpeciesSearchFilter(minSpeed = -1) }
    }

    @Test
    fun defensiveFacetsUseTheActiveChart() {
        val metagross = 376
        fun matches(pack: com.dualdex.pokemon.GameDataPack, filter: SpeciesSearchFilter) =
            CompanionSearchEngine.searchSpecies(pack, filter).any { it.dexNum == metagross }
        // Steel/Psychic takes neutral Ghost in Gen III and 2x later; pure-Steel Registeel resists only in Gen III.
        assertFalse(matches(hns, SpeciesSearchFilter(resistsType = PokemonType.GHOST)))
        fun registeelResistsGhost(pack: com.dualdex.pokemon.GameDataPack) =
            CompanionSearchEngine.searchSpecies(pack, SpeciesSearchFilter(resistsType = PokemonType.GHOST)).any { it.dexNum == 379 }
        assertTrue(registeelResistsGhost(Gen3VanillaDataPack))
        assertFalse(registeelResistsGhost(hns))

        assertTrue(matches(hns, SpeciesSearchFilter(immuneToType = PokemonType.POISON)))
        assertTrue("an immunity counts as resisting", matches(hns, SpeciesSearchFilter(resistsType = PokemonType.POISON)))
        assertFalse(matches(hns, SpeciesSearchFilter(immuneToType = PokemonType.NORMAL)))
    }

    @Test
    fun statFiltersIgnoreUnverifiedBaseStats() {
        assertFalse(PokedexLogic.hasVerifiedBaseStats(150, Gen3VanillaDataPack))
        assertTrue(CompanionSearchEngine.searchSpecies(Gen3VanillaDataPack, SpeciesSearchFilter(minBst = 100)).isEmpty())
    }

    @Test
    fun pokedexStatusAndSpoilersAreHonoured() {
        val snapshot = PokedexSnapshot.fromDexSets(seen = setOf(4, 6, 25), caught = setOf(25), maxDexEntries = 251)
        fun dex(filter: SpeciesSearchFilter, spoilerSafe: Boolean = true) =
            CompanionSearchEngine.searchSpecies(hns, filter, snapshot, spoilerSafe = spoilerSafe).map { it.dexNum }

        assertEquals(251, dex(SpeciesSearchFilter()).size)
        assertEquals(listOf(4, 6, 25), dex(SpeciesSearchFilter(status = PokedexFilter.SEEN)))
        assertEquals(listOf(25), dex(SpeciesSearchFilter(status = PokedexFilter.CAUGHT)))
        assertEquals(250, dex(SpeciesSearchFilter(status = PokedexFilter.MISSING)).size)
        assertEquals(listOf(6), dex(SpeciesSearchFilter(query = "charzard", status = PokedexFilter.MISSING)))

        // Unseen Moltres (#146) must not leak through a name, type, chart or stat search.
        assertTrue(dex(SpeciesSearchFilter(query = "moltres")).isEmpty())
        val fire = setOf(PokemonType.FIRE)
        assertEquals(listOf(4, 6), dex(SpeciesSearchFilter(types = fire)))
        assertEquals(listOf(6), dex(SpeciesSearchFilter(immuneToType = PokemonType.GROUND)))
        assertEquals(listOf(6), dex(SpeciesSearchFilter(minBst = 500)))
        assertEquals(listOf(146), dex(SpeciesSearchFilter(query = "#146")))
        assertTrue(dex(SpeciesSearchFilter(query = "#146", types = fire)).isEmpty())
        assertTrue(146 in dex(SpeciesSearchFilter(types = fire), spoilerSafe = false))
    }

    // ---- Moves and other catalogues --------------------------------------------------------

    @Test
    fun moveShorthandAndTyposRankFirst() {
        val expected = mapOf(
            "eq" to "Earthquake", "cc" to "Close Combat", "sd" to "Swords Dance",
            "flamthrw" to "Flamethrower", "flamethrowre" to "Flamethrower", "freeze dry" to "Freeze-Dry"
        )
        for ((query, name) in expected) assertEquals(query, name, moves(query).first().name)
        // Shorthand for a move the game lacks falls back to plain initials.
        val gen3 = CompanionSearchEngine.searchMoves(Gen3VanillaDataPack, MoveSearchFilter(query = "cc"))
        assertEquals("Cross Chop", gen3.first().name)
    }

    @Test
    fun moveFacetsCombine() {
        val strongFire = CompanionSearchEngine.searchMoves(
            hns, MoveSearchFilter(type = PokemonType.FIRE, category = MoveCategory.SPECIAL, minPower = 90)
        )
        assertTrue(strongFire.any { it.name == "Flamethrower" })
        assertTrue(strongFire.all { it.type == PokemonType.FIRE && it.category == MoveCategory.SPECIAL && it.power >= 90 })
        val status = CompanionSearchEngine.searchMoves(hns, MoveSearchFilter(category = MoveCategory.STATUS))
        assertTrue(status.any { it.name == "Swords Dance" })
        assertEquals("blank query keeps ID order", status.map { it.id }.sorted(), status.map { it.id })
        assertTrue(CompanionSearchEngine.searchMoves(Gen3VanillaDataPack).all { it.id <= 354 })
        assertThrows(IllegalArgumentException::class.java) { MoveSearchFilter(minPower = -5) }
    }

    @Test
    fun rankingIsDeterministicAndWorksForItemsAndAbilities() {
        val tied = listOf(3 to "Red Orb", 1 to "Red Orb", 2 to "Red Orb")
        assertEquals(listOf(1, 2, 3), FuzzyMatcher.rank("red orb", tied, { it.first }, { it.second }).map { it.first })

        val items = (1..700).map { ItemDatabase.get(it, isExpansion = true) }
        assertEquals("Leftovers", FuzzyMatcher.rank("leftvers", items, { it.id }, { it.name }).first().name)
        val abilities = (1..310).mapNotNull { id ->
            (hns.getAbility(id) as? com.dualdex.pokemon.DeclaredAbility.Declared)
        }
        assertEquals("LEVITATE", FuzzyMatcher.rank("levitaet", abilities, { it.abilityId }, { it.name }).first().name)
        assertNotNull(abilities.firstOrNull())
    }
}
