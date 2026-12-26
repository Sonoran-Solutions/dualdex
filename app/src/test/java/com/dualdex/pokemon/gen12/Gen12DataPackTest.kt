package com.dualdex.pokemon.gen12

import com.dualdex.pokemon.MoveCategory
import com.dualdex.pokemon.PokemonType
import com.dualdex.pokemon.PokemonType.*
import com.dualdex.pokemon.SpeciesInfo
import com.dualdex.pokemon.gen12DataPackOrNull
import com.dualdex.pokemon.hasMoveByName
import com.dualdex.pokemon.hasSpeciesByName
import com.dualdex.pokemon.resolveSpecies
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class Gen12DataPackTest {

    private val gen1Types = listOf(
        NORMAL, FIGHTING, FLYING, POISON, GROUND, ROCK, BUG, GHOST,
        FIRE, WATER, GRASS, ELECTRIC, PSYCHIC, ICE, DRAGON
    )
    private val gen2Types = gen1Types + STEEL + DARK
    /** Attacks the games store with power 0: Night Shade and Bide in Gen 1, Guillotine and Bide in Gen 2. */
    private val zeroPowerDamagingMoves = mapOf(1 to setOf(101, 117), 2 to setOf(12, 117))
    private val specialTypes = setOf(FIRE, WATER, GRASS, ELECTRIC, PSYCHIC, ICE, DRAGON, DARK)

    private fun nativeSource(name: String): String =
        generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
            .map { File(it, "native/src/$name") }
            .first { it.isFile }
            .readText()

    private fun ints(text: String): List<Int> =
        Regex("""\b\d+\b""").findAll(text.replace(Regex("""/\*[\s\S]*?\*/"""), "")).map { it.value.toInt() }.toList()

    private fun assertStats(species: SpeciesInfo?, hp: Int, atk: Int, def: Int, spa: Int, spd: Int, spe: Int) {
        assertNotNull(species)
        assertEquals(
            species!!.name,
            listOf(hp, atk, def, spa, spd, spe),
            species.run { listOf(baseHP, baseAtk, baseDef, baseSpA, baseSpD, baseSpe) }
        )
    }

    private fun assertMove(pack: RetailGbDataPack, id: Int, name: String, type: PokemonType, category: MoveCategory, power: Int) {
        val move = pack.getMove(id)!!
        assertEquals(name, move.name)
        assertEquals(name, type, move.type)
        assertEquals(name, category, move.category)
        assertEquals(name, power, move.power)
    }

    @Test
    fun tablesAreCompleteAndUseOnlyTheirGenerationsTypes() {
        for ((pack, speciesCount, moveCount) in listOf(
            Triple(Gen1DataPack, 151, 165), Triple(Gen2DataPack, 251, 251)
        )) {
            val types = if (pack.generation == 1) gen1Types else gen2Types
            val species = (1..speciesCount).map { pack.getSpecies(it)!! }
            assertEquals((1..speciesCount).toList(), species.map { it.id })
            assertEquals(speciesCount, species.map { it.name }.toSet().size)
            for (s in species) {
                assertTrue(s.name, s.type1 in types && (s.type2 == null || s.type2 in types && s.type2 != s.type1))
                assertTrue(s.name, listOf(s.baseHP, s.baseAtk, s.baseDef, s.baseSpA, s.baseSpD, s.baseSpe).all { it in 5..255 })
                assertTrue(pack.isSpeciesAuthoritative(s.id))
                assertSame(s, pack.getSpeciesByName(s.name.uppercase()))
            }
            val moves = (1..moveCount).map { pack.getMove(it)!! }
            assertEquals((1..moveCount).toList(), moves.map { it.id })
            assertEquals(moveCount, moves.map { it.name }.toSet().size)
            for (m in moves) {
                assertTrue(m.name, m.type in types && m.pp in 1..40 && m.accuracy in 30..100)
                val expected = when {
                    m.power == 0 && m.id !in zeroPowerDamagingMoves.getValue(pack.generation) -> MoveCategory.STATUS
                    m.type in specialTypes -> MoveCategory.SPECIAL
                    else -> MoveCategory.PHYSICAL
                }
                assertEquals(m.name, expected, m.category)
                assertSame(m, pack.getMoveByName(m.name))
            }
            for (outside in listOf(-1, 0, speciesCount + 1)) {
                assertNull(pack.getSpecies(outside))
                assertFalse(pack.isSpeciesAuthoritative(outside))
            }
            for (outside in listOf(-1, 0, moveCount + 1)) assertNull(pack.getMove(outside))
            assertFalse(pack.hasFairyType || pack.hasStellarType || pack.hasPhysicalSpecialSplit)
        }
    }

    @Test
    fun laterGenerationContentNeverLeaksIn() {
        assertFalse(Gen1DataPack.hasSpeciesByName("Chikorita"))
        assertFalse(Gen1DataPack.hasMoveByName("Crunch"))
        assertFalse(Gen2DataPack.hasSpeciesByName("Treecko"))
        assertFalse(Gen2DataPack.hasMoveByName("Fake Out"))
        assertEquals("Unknown Species #152", Gen1DataPack.resolveSpecies(152).name)
        assertEquals("Unknown Species #252", Gen2DataPack.resolveSpecies(252).name)
    }

    @Test
    fun gen1SpeciesUseUnifiedSpecialAndOriginalTypes() {
        for (id in 1..151) Gen1DataPack.getSpecies(id)!!.let { assertEquals(it.name, it.baseSpA, it.baseSpD) }
        assertStats(Gen1DataPack.getSpecies(3), 80, 82, 83, 100, 100, 80)
        assertStats(Gen1DataPack.getSpecies(65), 55, 50, 45, 135, 135, 120)
        assertStats(Gen1DataPack.getSpecies(94), 60, 65, 60, 130, 130, 110)
        assertStats(Gen1DataPack.getSpecies(113), 250, 5, 5, 105, 105, 50)
        assertStats(Gen1DataPack.getSpecies(150), 106, 110, 90, 154, 154, 130)
        assertStats(Gen1DataPack.getSpecies(151), 100, 100, 100, 100, 100, 100)
        for ((id, type) in listOf(81 to ELECTRIC, 82 to ELECTRIC, 35 to NORMAL, 36 to NORMAL, 39 to NORMAL, 122 to PSYCHIC)) {
            assertEquals(type, Gen1DataPack.getSpecies(id)!!.type1)
            assertNull(Gen1DataPack.getSpecies(id)!!.type2)
        }
    }

    @Test
    fun gen2SpeciesSplitSpecialAndAddSteelAndDark() {
        assertStats(Gen2DataPack.getSpecies(3), 80, 82, 83, 100, 100, 80)
        assertStats(Gen2DataPack.getSpecies(113), 250, 5, 5, 35, 105, 50)
        assertStats(Gen2DataPack.getSpecies(150), 106, 110, 90, 154, 90, 130)
        assertStats(Gen2DataPack.getSpecies(197), 95, 65, 110, 60, 130, 65)
        assertStats(Gen2DataPack.getSpecies(242), 255, 10, 10, 75, 135, 55)
        assertStats(Gen2DataPack.getSpecies(249), 106, 90, 130, 90, 154, 110)
        assertStats(Gen2DataPack.getSpecies(251), 100, 100, 100, 100, 100, 100)
        for ((id, types) in listOf(
            81 to (ELECTRIC to STEEL), 35 to (NORMAL to null), 122 to (PSYCHIC to null), 175 to (NORMAL to null),
            183 to (WATER to null), 197 to (DARK to null), 208 to (STEEL to GROUND), 209 to (NORMAL to null),
            248 to (ROCK to DARK)
        )) {
            assertEquals(types, Gen2DataPack.getSpecies(id)!!.run { type1 to type2 })
        }
    }

    @Test
    fun movesKeepTheirOriginalTypePowerAndTypeBasedCategory() {
        assertMove(Gen1DataPack, 2, "Karate Chop", NORMAL, MoveCategory.PHYSICAL, 50)
        assertMove(Gen1DataPack, 16, "Gust", NORMAL, MoveCategory.PHYSICAL, 40)
        assertMove(Gen1DataPack, 44, "Bite", NORMAL, MoveCategory.PHYSICAL, 60)
        assertMove(Gen1DataPack, 17, "Wing Attack", FLYING, MoveCategory.PHYSICAL, 35)
        assertMove(Gen1DataPack, 7, "Fire Punch", FIRE, MoveCategory.SPECIAL, 75)
        assertMove(Gen1DataPack, 59, "Blizzard", ICE, MoveCategory.SPECIAL, 120)
        assertEquals(90, Gen1DataPack.getMove(59)!!.accuracy)
        assertMove(Gen1DataPack, 75, "Razor Leaf", GRASS, MoveCategory.SPECIAL, 55)
        assertMove(Gen1DataPack, 91, "Dig", GROUND, MoveCategory.PHYSICAL, 100)
        assertMove(Gen1DataPack, 120, "Self-Destruct", NORMAL, MoveCategory.PHYSICAL, 130)
        assertMove(Gen1DataPack, 153, "Explosion", NORMAL, MoveCategory.PHYSICAL, 170)
        assertMove(Gen1DataPack, 165, "Struggle", NORMAL, MoveCategory.PHYSICAL, 50)
        assertEquals("Variable", Gen1DataPack.getMove(12)!!.powerDisplay)

        assertMove(Gen2DataPack, 2, "Karate Chop", FIGHTING, MoveCategory.PHYSICAL, 50)
        assertMove(Gen2DataPack, 16, "Gust", FLYING, MoveCategory.PHYSICAL, 40)
        assertMove(Gen2DataPack, 44, "Bite", DARK, MoveCategory.SPECIAL, 60)
        assertMove(Gen2DataPack, 59, "Blizzard", ICE, MoveCategory.SPECIAL, 120)
        assertEquals(70, Gen2DataPack.getMove(59)!!.accuracy)
        assertMove(Gen2DataPack, 91, "Dig", GROUND, MoveCategory.PHYSICAL, 60)
        assertMove(Gen2DataPack, 153, "Explosion", NORMAL, MoveCategory.PHYSICAL, 250)
        assertMove(Gen2DataPack, 231, "Iron Tail", STEEL, MoveCategory.PHYSICAL, 100)
        assertMove(Gen2DataPack, 247, "Shadow Ball", GHOST, MoveCategory.PHYSICAL, 80)
        assertMove(Gen2DataPack, 251, "Beat Up", DARK, MoveCategory.SPECIAL, 10)
        assertEquals("Variable", Gen2DataPack.getMove(237)!!.powerDisplay)
    }

    @Test
    fun effectDrivenAttacksAreNeverStatusMoves() {
        // Stored power 0 is preserved, but these four records deal damage.
        assertMove(Gen1DataPack, 101, "Night Shade", GHOST, MoveCategory.PHYSICAL, 0)
        assertMove(Gen1DataPack, 117, "Bide", NORMAL, MoveCategory.PHYSICAL, 0)
        assertMove(Gen2DataPack, 12, "Guillotine", NORMAL, MoveCategory.PHYSICAL, 0)
        assertMove(Gen2DataPack, 117, "Bide", NORMAL, MoveCategory.PHYSICAL, 0)

        // Every other fixed, OHKO, counter or variable damage move is stored with power 1.
        assertMove(Gen1DataPack, 12, "Guillotine", NORMAL, MoveCategory.PHYSICAL, 1)
        assertMove(Gen1DataPack, 82, "Dragon Rage", DRAGON, MoveCategory.SPECIAL, 1)
        assertMove(Gen2DataPack, 101, "Night Shade", GHOST, MoveCategory.PHYSICAL, 1)
        val gen1 = listOf(
            "Guillotine", "Horn Drill", "Sonic Boom", "Counter", "Seismic Toss", "Dragon Rage", "Fissure",
            "Night Shade", "Bide", "Psywave", "Super Fang"
        )
        val gen2 = gen1 + listOf(
            "Flail", "Reversal", "Return", "Present", "Frustration", "Magnitude", "Hidden Power", "Mirror Coat"
        )
        for ((pack, names) in listOf(Gen1DataPack to gen1, Gen2DataPack to gen2)) for (name in names) {
            val move = pack.getMoveByName(name)!!
            val expected = if (move.type in specialTypes) MoveCategory.SPECIAL else MoveCategory.PHYSICAL
            assertEquals("${pack.id} $name", expected, move.category)
        }
        // Low Kick has a normal base power before Gen 3.
        for (pack in listOf(Gen1DataPack, Gen2DataPack)) {
            assertMove(pack, 67, "Low Kick", FIGHTING, MoveCategory.PHYSICAL, 50)
        }

        // The complete set of damaging power-0 records, so a new one cannot slip in unnoticed.
        for ((pack, count) in listOf(Gen1DataPack to 165, Gen2DataPack to 251)) {
            val found = (1..count).map { pack.getMove(it)!! }.filter { it.power == 0 && it.category != MoveCategory.STATUS }
            assertEquals(zeroPowerDamagingMoves.getValue(pack.generation), found.map { it.id }.toSet())
            assertTrue(found.all { it.powerDisplay == "Variable" })
        }
        assertEquals(MoveCategory.STATUS, Gen2DataPack.getMoveByName("Nightmare")!!.category)
        assertEquals(MoveCategory.STATUS, Gen2DataPack.getMoveByName("Pain Split")!!.category)
    }

    @Test
    fun gen2CurseIsNotAuthoritativeBecauseItsTypeCannotBeRepresented() {
        assertEquals("Curse", Gen2DataPack.getMove(174)!!.name)
        assertEquals(MoveCategory.STATUS, Gen2DataPack.getMove(174)!!.category)
        assertEquals(listOf(174), (1..251).filterNot(Gen2DataPack::isMoveAuthoritative))
        assertTrue((1..165).all(Gen1DataPack::isMoveAuthoritative))
        for (outside in listOf(-1, 0, 252)) assertFalse(Gen2DataPack.isMoveAuthoritative(outside))
    }

    @Test
    fun gen1TypeChartHasItsOriginalQuirks() {
        fun eff(a: PokemonType, d: PokemonType) = Gen1DataPack.getEffectiveness(a, d)
        assertEquals(0.0, eff(GHOST, PSYCHIC), 0.0)
        assertEquals(2.0, eff(BUG, POISON), 0.0)
        assertEquals(2.0, eff(POISON, BUG), 0.0)
        assertEquals(1.0, eff(ICE, FIRE), 0.0)
        assertEquals(0.0, eff(GHOST, NORMAL), 0.0)
        assertEquals(2.0, eff(GHOST, GHOST), 0.0)
        assertEquals(2.0, eff(BUG, PSYCHIC), 0.0)
    }

    @Test
    fun gen2TypeChartFixesThemAndAddsSteelAndDark() {
        fun eff(a: PokemonType, d: PokemonType) = Gen2DataPack.getEffectiveness(a, d)
        assertEquals(2.0, eff(GHOST, PSYCHIC), 0.0)
        assertEquals(0.5, eff(BUG, POISON), 0.0)
        assertEquals(1.0, eff(POISON, BUG), 0.0)
        assertEquals(0.5, eff(ICE, FIRE), 0.0)
        assertEquals(0.5, eff(GHOST, STEEL), 0.0)
        assertEquals(0.5, eff(DARK, STEEL), 0.0)
        assertEquals(0.0, eff(PSYCHIC, DARK), 0.0)
        assertEquals(0.0, eff(POISON, STEEL), 0.0)
        assertEquals(2.0, eff(DARK, GHOST), 0.0)
    }

    @Test
    fun typeChartsMatchTheSharedChartExceptForTheKnownDifferences() {
        // The Gen 2 chart equals the shared Gen 2-5 chart in all 289 cells; Gen 1 differs in 4 of 225.
        for (a in gen2Types) for (d in gen2Types) {
            val shared = com.dualdex.pokemon.TypeChart.getEffectiveness(a, d, steelResistsGhostDark = true).toDouble()
            assertEquals("$a -> $d", shared, Gen2DataPack.getEffectiveness(a, d), 0.0)
        }
        val gen1Differences = gen1Types.flatMap { a -> gen1Types.map { a to it } }
            .filter { (a, d) -> Gen1DataPack.getEffectiveness(a, d) != Gen2DataPack.getEffectiveness(a, d) }
        assertEquals(setOf(GHOST to PSYCHIC, BUG to POISON, POISON to BUG, ICE to FIRE), gen1Differences.toSet())
        for (pack in listOf(Gen1DataPack, Gen2DataPack)) {
            assertEquals(1.0, pack.getEffectiveness(FAIRY, DRAGON), 0.0)
            assertEquals(1.0, pack.getEffectiveness(DRAGON, FAIRY), 0.0)
        }
        assertEquals(1.0, Gen1DataPack.getEffectiveness(DARK, PSYCHIC), 0.0)
    }

    @Test
    fun romTypeIdsDecodeToTheGamesTypes() {
        assertEquals(gen1Types.toSet(), (0..255).mapNotNull(Gen1DataPack::typeFromRomId).toSet())
        assertEquals(gen2Types.toSet(), (0..255).mapNotNull(Gen2DataPack::typeFromRomId).toSet())
        assertEquals(ELECTRIC, Gen1DataPack.typeFromRomId(23))
        assertEquals(GHOST, Gen1DataPack.typeFromRomId(8))
        assertNull(Gen1DataPack.typeFromRomId(6)) // unused "Bird" type
        assertNull(Gen1DataPack.typeFromRomId(9))
        assertEquals(STEEL, Gen2DataPack.typeFromRomId(9))
        assertEquals(DARK, Gen2DataPack.typeFromRomId(27))
        assertNull(Gen2DataPack.typeFromRomId(19)) // "???"
    }

    @Test
    fun gen1InternalSpeciesIdsMatchTheNativeReader() {
        val table = nativeSource("gb_gen1_reader.c")
            .substringAfter("k_internal_to_national[256] = {").substringBefore("};")
        val native = ints(table)
        assertEquals(192, native.size)
        for (id in 0..255) {
            val dex = native.getOrElse(id) { 0 }
            assertEquals("internal $id", dex, Gen1DataPack.getSpeciesByRomSpeciesId(id)?.id ?: 0)
            assertEquals(dex != 0, Gen1DataPack.hasVerifiedBaseStats(id))
            if (dex != 0) assertEquals(id, Gen1DataPack.romSpeciesIdForNationalDex(dex))
        }
        assertEquals("Rhydon", Gen1DataPack.getSpeciesByRomSpeciesId(1)!!.name)
        assertNull(Gen1DataPack.getSpeciesByRomSpeciesId(0x1F))
        assertNull(Gen1DataPack.romSpeciesIdForNationalDex(0))
        assertNull(Gen1DataPack.romSpeciesIdForNationalDex(152))
        assertEquals(251, Gen2DataPack.romSpeciesIdForNationalDex(251))
        assertNull(Gen2DataPack.romSpeciesIdForNationalDex(252))
    }

    @Test
    fun hiddenPowerFollowsTheGen2DvFormula() {
        assertEquals(Gen2HiddenPower(DARK, 70), Gen2HiddenPower.fromDvs(15, 15, 15, 15))
        assertEquals(Gen2HiddenPower(FIGHTING, 31), Gen2HiddenPower.fromDvs(0, 0, 0, 0))
        // Standard competitive spreads: HP Ice 15/13, HP Fire 14/12, HP Grass 14/14, HP Electric 14/15.
        assertEquals(Gen2HiddenPower(ICE, 70), Gen2HiddenPower.fromDvs(15, 13, 15, 15))
        assertEquals(Gen2HiddenPower(FIRE, 70), Gen2HiddenPower.fromDvs(14, 12, 15, 15))
        assertEquals(Gen2HiddenPower(GRASS, 70), Gen2HiddenPower.fromDvs(14, 14, 15, 15))
        assertEquals(Gen2HiddenPower(ELECTRIC, 70), Gen2HiddenPower.fromDvs(14, 15, 15, 15))
        // Each top bit is weighted Attack 8, Defense 4, Speed 2, Special 1 (times 5, halved).
        assertEquals(51, Gen2HiddenPower.fromDvs(8, 0, 0, 0).power)
        assertEquals(41, Gen2HiddenPower.fromDvs(0, 8, 0, 0).power)
        assertEquals(36, Gen2HiddenPower.fromDvs(0, 0, 8, 0).power)
        assertEquals(33, Gen2HiddenPower.fromDvs(0, 0, 0, 8).power)

        val all = (0..15).flatMap { a -> (0..15).map { d -> Gen2HiddenPower.fromDvs(a, d, 15, 15).type } }
        assertEquals((gen2Types - NORMAL).toSet(), all.toSet())
        assertThrows(IllegalArgumentException::class.java) { Gen2HiddenPower.fromDvs(16, 0, 0, 0) }
        assertThrows(IllegalArgumentException::class.java) { Gen2HiddenPower.fromDvs(0, 0, 0, -1) }
    }

    @Test
    fun gen2BadgesBoostOneTypeEach() {
        assertEquals(emptySet<PokemonType>(), Gen2DataPack.badgeBoostedTypes(0, 0))
        assertEquals(setOf(FLYING), Gen2DataPack.badgeBoostedTypes(0x01, 0))
        assertEquals(setOf(DRAGON), Gen2DataPack.badgeBoostedTypes(0x80, 0))
        assertEquals(setOf(ROCK), Gen2DataPack.badgeBoostedTypes(0, 0x01))
        assertEquals(setOf(GROUND), Gen2DataPack.badgeBoostedTypes(0, 0x80))
        assertEquals(gen2Types.toSet() - DARK, Gen2DataPack.badgeBoostedTypes(0xFF, 0xFF))
    }

    @Test
    fun gen2HeldItems() {
        val crystal = Gen2MapNames.Variant.CRYSTAL
        assertNull(Gen2Items.name(0, crystal))
        assertNull(Gen2Items.name(256, crystal))
        assertEquals("Master Ball", Gen2Items.name(0x01, crystal))
        assertEquals("Leftovers", Gen2Items.name(0x92, crystal))
        assertEquals("Thick Club", Gen2Items.name(0x76, crystal))
        assertEquals("Light Ball", Gen2Items.name(0xA3, crystal))
        assertEquals("HM07", Gen2Items.name(0xF9, crystal))
        val boosts = (0..255).filter { Gen2Items.boostedType(it) != null }
        assertEquals(18, boosts.size)
        assertEquals(gen2Types.toSet(), boosts.map { Gen2Items.boostedType(it) }.toSet())
        assertTrue(boosts.all { Gen2Items.name(it, crystal) != null })
        val byName = boosts.associate { Gen2Items.name(it, crystal) to Gen2Items.boostedType(it) }
        assertEquals(DRAGON, byName["Dragon Scale"])
        assertFalse("Dragon Fang" in byName)
        assertEquals(NORMAL, byName["Pink Bow"])
        assertEquals(NORMAL, byName["Polkadot Bow"])
        assertEquals(FIRE, byName["Charcoal"])
    }

    @Test
    fun crystalOnlyItemsAreUnusedInGoldAndSilver() {
        val gs = Gen2MapNames.Variant.GOLD_SILVER
        val crystal = Gen2MapNames.Variant.CRYSTAL
        val crystalOnly = mapOf(0x46 to "Clear Bell", 0x73 to "GS Ball", 0x74 to "Blue Card", 0x81 to "Egg Ticket")
        for (id in -1..256) {
            val name = Gen2Items.name(id, crystal)
            if (id in crystalOnly) {
                assertEquals(crystalOnly[id], name)
                assertNull("$name", Gen2Items.name(id, gs))
            } else {
                assertEquals(name, Gen2Items.name(id, gs))
            }
        }
    }

    @Test
    fun gen1MapNames() {
        assertEquals("Pallet Town", Gen1MapNames.name(0x00))
        assertEquals("Route 1", Gen1MapNames.name(0x0C))
        assertEquals("Route 25", Gen1MapNames.name(0x24))
        assertEquals("Viridian Forest", Gen1MapNames.name(0x33))
        assertEquals("Mt. Moon 1F", Gen1MapNames.name(0x3B))
        assertEquals("Agatha's Room", Gen1MapNames.name(0xF7))
        assertNull(Gen1MapNames.name(0x0B)) // unused
        assertNull(Gen1MapNames.name(-1))
        assertNull(Gen1MapNames.name(0xF8))
        assertNull(Gen1MapNames.name(0xFF))
        val yellow = Gen1MapNames.Variant.YELLOW
        assertEquals("Summer Beach House", Gen1MapNames.name(0xF8, yellow))
        assertNull(Gen1MapNames.name(0xF9, yellow))
        assertEquals("Cerulean Trade House", Gen1MapNames.name(0x3F))
        assertEquals("Melanie's House", Gen1MapNames.name(0x3F, yellow))
        assertEquals("Pallet Town", Gen1MapNames.name(0, yellow))
    }

    @Test
    fun gen2MapNamesFollowEachVersionsNumbering() {
        val gs = Gen2MapNames.Variant.GOLD_SILVER
        val crystal = Gen2MapNames.Variant.CRYSTAL
        for (variant in Gen2MapNames.Variant.values()) {
            assertEquals("New Bark Town", Gen2MapNames.name(24, 4, variant))
            assertEquals("Pallet Town", Gen2MapNames.name(13, 2, variant))
            assertEquals("Goldenrod City", Gen2MapNames.name(11, 2, variant))
            assertEquals("Route 31 Violet Gate", Gen2MapNames.name(26, 11, variant))
            for ((g, n) in listOf(0 to 1, 1 to 0, 27 to 1, 26 to 12, -1 to 1)) {
                assertNull(Gen2MapNames.name(g, n, variant))
            }
        }
        // Crystal inserted the Ruins of Alph item and word rooms ahead of Union Cave.
        assertEquals("Union Cave 1F", Gen2MapNames.name(3, 29, gs))
        assertEquals("Ruins of Alph Ho-Oh Item Room", Gen2MapNames.name(3, 29, crystal))
        assertEquals("Union Cave 1F", Gen2MapNames.name(3, 37, crystal))
        assertEquals("Battle Tower 1F", Gen2MapNames.name(22, 11, crystal))
        assertNull(Gen2MapNames.name(22, 11, gs))
    }

    @Test
    fun gen2MapTableSizesMatchTheNativeReader() {
        val counts = Regex("""\.map_counts = \{([^}]*)}""")
            .findAll(nativeSource("gbc_gen2_reader.c")).map { ints(it.groupValues[1]) }.toList()
        assertEquals(2, counts.size)
        for ((variant, groups) in Gen2MapNames.Variant.values().zip(counts)) {
            assertEquals(26, groups.size)
            groups.forEachIndexed { index, size ->
                assertTrue((1..size).all { Gen2MapNames.name(index + 1, it, variant) != null })
                assertNull("$variant group ${index + 1}", Gen2MapNames.name(index + 1, size + 1, variant))
            }
        }
    }

    @Test
    fun packsAreRegisteredById() {
        assertSame(Gen1DataPack, gen12DataPackOrNull("gen1_rby"))
        assertSame(Gen2DataPack, gen12DataPackOrNull("GEN2_GSC"))
        assertNull(gen12DataPackOrNull("gen3_vanilla"))
        assertNull(gen12DataPackOrNull(null))
    }
}
