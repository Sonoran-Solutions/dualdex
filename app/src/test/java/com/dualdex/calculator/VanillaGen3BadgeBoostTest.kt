package com.dualdex.calculator

import com.dualdex.calculator.VanillaBadgeBoosts.BattleKind
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** [VanillaBadgeBoosts] against the source-exact `badgeBoostReferences` and its fail-closed rules. */
class VanillaGen3BadgeBoostTest {

    private val stats = CalcRawStats(attack = 155, defense = 101, speed = 77, spAttack = 85, spDefense = 109)
    private val retailGames = 1..5

    private fun references(): List<JSONObject> {
        val file = generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
            .map { File(it, "tools/calc-goldens/vanilla_gen3_authority_goldens.json") }
            .first { it.isFile }
        val array = JSONObject(file.readText()).getJSONArray("badgeBoostReferences")
        return (0 until array.length()).map { array.getJSONObject(it) }
    }

    private fun JSONObject.rawStats(key: String) = getJSONObject(key).let {
        CalcRawStats(
            it.getInt("attack"), it.getInt("defense"), it.getInt("speed"),
            it.getInt("spAttack"), it.getInt("spDefense")
        )
    }

    @Test
    fun everyGoldenReferenceMatchesTheAuthority() {
        val references = references()
        assertEquals(22, references.size)
        assertEquals(retailGames.toSet(), references.map { it.getInt("gameId") }.toSet())
        var inexact = 0
        references.forEach { ref ->
            val resolved = VanillaBadgeBoosts.resolveForPlayer(
                rawStats = ref.rawStats("rawStats"),
                observedBadgeMask = ref.getInt("badgeMask"),
                gameId = ref.getInt("gameId"),
                battleKind = BattleKind.valueOf(ref.getString("battleKind")),
                attackDoubledByAbility = ref.getBoolean("attackDoubledByAbility")
            )
            if (ref.getBoolean("preBoostIsExact")) {
                assertEquals(ref.getString("id"), ref.rawStats("boostedRawStats"), resolved)
            } else {
                inexact++
                assertNull(ref.getString("id"), resolved)
            }
        }
        assertEquals("the Huge Power truncation case must stay covered", 1, inexact)
    }

    @Test
    fun badgeTablesMatchThePinnedFlagsAndNames() {
        val kanto = listOf("Boulder", "Thunder", "Soul", "Volcano")
        val hoenn = listOf("Stone", "Dynamo", "Balance", "Mind")
        val expected = mapOf(
            1 to Triple(0x867, hoenn, false),
            2 to Triple(0x820, kanto, false),
            3 to Triple(0x820, kanto, false),
            4 to Triple(0x807, hoenn, true),
            5 to Triple(0x807, hoenn, true)
        )
        expected.forEach { (gameId, row) ->
            val table = VanillaBadgeBoosts.tableFor(gameId)!!
            assertEquals(row.first, table.firstBadgeFlag)
            assertEquals(row.second, listOf(table.attackBadge, table.speedBadge, table.defenseBadge, table.specialBadge))
            assertEquals(row.third, table.damageBoostNeedsTrainerBattle)
        }
    }

    @Test
    fun eachBadgeRaisesOnlyItsOwnStatWithTruncation() {
        val boosted = CalcRawStats(attack = 170, defense = 111, speed = 84, spAttack = 93, spDefense = 119)
        for (gameId in retailGames) {
            for (mask in 0..0xFF) {
                val expected = CalcRawStats(
                    attack = if (mask and 0x01 != 0) boosted.attack else stats.attack,
                    defense = if (mask and 0x10 != 0) boosted.defense else stats.defense,
                    speed = if (mask and 0x04 != 0) boosted.speed else stats.speed,
                    spAttack = if (mask and 0x40 != 0) boosted.spAttack else stats.spAttack,
                    spDefense = if (mask and 0x40 != 0) boosted.spDefense else stats.spDefense
                )
                assertEquals("game=$gameId mask=$mask", expected, VanillaBadgeBoosts.applyGen3BadgeBoosts(stats, mask, gameId))
                assertEquals(
                    "game=$gameId mask=$mask trainer", expected,
                    VanillaBadgeBoosts.resolveForPlayer(stats, mask, gameId, BattleKind.TRAINER)
                )
            }
        }
    }

    @Test
    fun rubyAndSapphireBoostOnlySpeedAgainstWildPokemon() {
        for (gameId in retailGames) {
            val wild = VanillaBadgeBoosts.resolveForPlayer(stats, 0xFF, gameId, BattleKind.WILD)
            val expected = if (gameId in 4..5) stats.copy(speed = 84) else VanillaBadgeBoosts.applyGen3BadgeBoosts(stats, 0xFF, gameId)
            assertEquals("game=$gameId", expected, wild)
        }
    }

    @Test
    fun unreadBadgesFailClosedWhileAnObservedBadgelessSaveIsExact() {
        for (gameId in retailGames) {
            for (kind in BattleKind.values()) {
                assertNull(VanillaBadgeBoosts.resolveForPlayer(stats, null, gameId, kind))
            }
            assertEquals(stats, VanillaBadgeBoosts.resolveForPlayer(stats, 0, gameId, BattleKind.WILD))
            assertEquals(stats, VanillaBadgeBoosts.resolveForPlayer(stats, 0, gameId, BattleKind.TRAINER))
        }
    }

    @Test
    fun unknownBattlesInvalidMasksAndUnsupportedGamesFailClosed() {
        for (gameId in retailGames) {
            for (mask in listOf(0, 1, 0xFF)) {
                assertNull(VanillaBadgeBoosts.resolveForPlayer(stats, mask, gameId, BattleKind.OTHER))
            }
            for (mask in listOf(-1, 0x100, Int.MAX_VALUE, Int.MIN_VALUE)) {
                assertNull(VanillaBadgeBoosts.applyGen3BadgeBoosts(stats, mask, gameId))
                assertNull(VanillaBadgeBoosts.resolveForPlayer(stats, mask, gameId, BattleKind.WILD))
                assertNull(VanillaBadgeBoosts.resolveForPlayer(stats, mask, gameId, BattleKind.TRAINER))
            }
        }
        // Ghost Grey, Radical Red, H&S, Unbound, Legacy and Kaizo have no pinned badge evidence here.
        for (gameId in listOf(-1, 0, 6, 7, 8, 9, 10, 11, 12, 13)) {
            assertNull(VanillaBadgeBoosts.tableFor(gameId))
            assertNull(VanillaBadgeBoosts.applyGen3BadgeBoosts(stats, 0, gameId))
            assertNull(VanillaBadgeBoosts.resolveForPlayer(stats, 0, gameId, BattleKind.TRAINER))
        }
    }

    @Test
    fun hugePowerIsAcceptedOnlyWhenBothTruncationOrdersAgree() {
        var refused = 0
        for (attack in 1..999) {
            val raw = stats.copy(attack = attack)
            val resolved = VanillaBadgeBoosts.resolveForPlayer(raw, 1, 1, BattleKind.TRAINER, attackDoubledByAbility = true)
            val cartridge = (attack * 2 * 110) / 100
            if (resolved == null) {
                refused++
                assertTrue("attack=$attack refused needlessly", attack % 10 >= 5)
            } else {
                assertEquals("attack=$attack", cartridge, resolved.attack * 2)
            }
        }
        assertEquals(500, refused)
        // No Attack boost, no ordering problem.
        assertNotNull(VanillaBadgeBoosts.resolveForPlayer(stats, 0x10, 1, BattleKind.TRAINER, attackDoubledByAbility = true))
        assertNotNull(VanillaBadgeBoosts.resolveForPlayer(stats, 1, 4, BattleKind.WILD, attackDoubledByAbility = true))
        assertFalse(references().all { it.getBoolean("preBoostIsExact") })
    }
}
