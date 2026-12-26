package com.dualdex.calculator

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** [VanillaGen3DoublesAuthority] against the source-exact Doubles references and the pinned move table. */
class VanillaGen3DoublesAuthorityTest {

    private fun golden(name: String): JSONObject {
        val file = generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
            .map { File(it, "tools/calc-goldens/$name") }
            .first { it.isFile }
        return JSONObject(file.readText())
    }

    private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }

    private val pinnedMoves by lazy { golden("gen3_move_targets.json").getJSONArray("moves").objects() }

    @Test
    fun everyGoldenReferenceMatchesTheAuthority() {
        val references = golden("vanilla_gen3_authority_goldens.json").getJSONArray("doublesAuthorityReferences").objects()
        assertEquals(28, references.size)
        references.forEach { ref ->
            val id = ref.getString("id")
            assertEquals(id, ref.getBoolean("isSpread"), Gen3DoublesSpreadMoves.isSpread(ref.getString("move")))
            assertEquals(
                id,
                ref.getInt("reducedPreRollDamage"),
                VanillaGen3DoublesAuthority.reduce(
                    preRollDamage = ref.getInt("preRollDamage"),
                    moveName = ref.getString("move"),
                    screenActive = ref.getBoolean("screenActive"),
                    isCritical = ref.getBoolean("isCritical"),
                    aliveDefenderSideCount = ref.getInt("aliveDefenderSideCount")
                )
            )
        }
    }

    @Test
    fun exactlyTheSeventeenPinnedBothMovesAreHalvedAndOnlyAgainstTwo() {
        assertEquals(354, pinnedMoves.size)
        val halved = pinnedMoves.filter { VanillaGen3DoublesAuthority.isSpreadHalved(it.getString("name"), 2) == true }
        val pinnedBoth = pinnedMoves.filter { it.getString("target") == "MOVE_TARGET_BOTH" && it.getInt("power") > 0 }
        assertEquals(pinnedBoth.map { it.getString("name") }, halved.map { it.getString("name") })
        assertEquals(17, halved.size)
        pinnedMoves.forEach { move ->
            assertEquals(false, VanillaGen3DoublesAuthority.isSpreadHalved(move.getString("name"), 1))
        }
    }

    @Test
    fun foesAndAllyMovesAreNeverHalved() {
        val foesAndAlly = pinnedMoves.filter { it.getString("target") == "MOVE_TARGET_FOES_AND_ALLY" }.map { it.getString("name") }
        assertTrue(foesAndAlly.containsAll(listOf("EARTHQUAKE", "EXPLOSION")))
        for (move in foesAndAlly + listOf("Earthquake", "Explosion")) {
            for (alive in 1..2) {
                assertEquals(false, VanillaGen3DoublesAuthority.isSpreadHalved(move, alive))
                assertEquals(77, VanillaGen3DoublesAuthority.reduce(77, move, screenActive = false, isCritical = false, aliveDefenderSideCount = alive))
            }
        }
    }

    @Test
    fun screenDividesByThreeBeforeDoubling() {
        for (damage in 0..2000) {
            val two = VanillaGen3DoublesAuthority.screened(damage, 2)!!
            assertEquals(damage - damage % 3 - (damage / 3), two)
            assertEquals(damage / 2, VanillaGen3DoublesAuthority.screened(damage, 1))
            // floor(damage * 2 / 3) is the calculator's form; it agrees except when damage % 3 == 2.
            assertEquals("damage=$damage", damage % 3 != 2, two == damage * 2 / 3)
        }
        assertEquals(40, VanillaGen3DoublesAuthority.screened(62, 2))
        assertNotEquals(62 * 2 / 3, VanillaGen3DoublesAuthority.screened(62, 2))
    }

    @Test
    fun screenAndSpreadCombineInCartridgeOrderAndCriticalSkipsOnlyTheScreen() {
        fun reduce(screen: Boolean, crit: Boolean, alive: Int) =
            VanillaGen3DoublesAuthority.reduce(58, "Rock Slide", screen, crit, alive)
        assertEquals(19, reduce(screen = true, crit = false, alive = 2)) // 2 * (58 / 3) = 38, / 2
        assertEquals(29, reduce(screen = true, crit = false, alive = 1))
        assertEquals(29, reduce(screen = false, crit = false, alive = 2))
        assertEquals(58, reduce(screen = false, crit = false, alive = 1))
        assertEquals(29, reduce(screen = true, crit = true, alive = 2))
        assertEquals(58, reduce(screen = true, crit = true, alive = 1))
    }

    @Test
    fun unknownOrImpossibleAliveCountsFailClosed() {
        for (alive in listOf(null, -1, 0, 3, 4)) {
            assertNull(VanillaGen3DoublesAuthority.isSpreadHalved("Rock Slide", alive))
            assertNull(VanillaGen3DoublesAuthority.isSpreadHalved("Strength", alive))
            assertNull(VanillaGen3DoublesAuthority.screened(62, alive))
            for (screen in listOf(false, true)) for (crit in listOf(false, true)) {
                assertNull(VanillaGen3DoublesAuthority.reduce(62, "Strength", screen, crit, alive))
            }
        }
    }
}
