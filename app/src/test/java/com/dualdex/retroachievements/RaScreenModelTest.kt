package com.dualdex.retroachievements

import com.dualdex.system.SystemDescriptor
import com.dualdex.system.SystemId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RaScreenModelTest {
    private fun achievement(id: Long, points: Int, unlocked: Boolean, missable: Boolean = false) =
        RaAchievement(id, "A$id", "", points, unlocked, missable, null, 0)

    private val set = listOf(
        achievement(1, 5, unlocked = true),
        achievement(2, 10, unlocked = false, missable = true),
        achievement(3, 25, unlocked = true, missable = true),
        achievement(4, 50, unlocked = false)
    )
    private val signedIn = RaSessionState(account = RaAccountStatus.SIGNED_IN)

    @Test
    fun progressCountsUnlocksAndPoints() {
        assertEquals("2 / 4 unlocked · 30 / 90 pts", RaScreenModel.progress(set).label)
        assertEquals(RaProgress(0, 0, 0, 0), RaScreenModel.progress(emptyList()))
    }

    @Test
    fun filtersSelectTheExpectedAchievements() {
        fun ids(filter: RaAchievementFilter) = set.filter(filter::accepts).map { it.id }
        assertEquals(listOf(1L, 2L, 3L, 4L), ids(RaAchievementFilter.ALL))
        assertEquals(listOf(2L, 4L), ids(RaAchievementFilter.LOCKED))
        assertEquals(listOf(1L, 3L), ids(RaAchievementFilter.UNLOCKED))
        assertEquals(listOf(2L, 3L), ids(RaAchievementFilter.MISSABLE))
    }

    @Test
    fun hardcoreBannerNamesLockedAssistsAndDoesNotClaimTurboIsLocked() {
        val state = signedIn.copy(
            game = RaGameStatus.ACTIVE, hardcoreRequested = true, hardcorePolicy = RaHardcorePolicy(true)
        )
        assertEquals("HARDCORE ACTIVE", RaScreenModel.modeTitle(state))
        val detail = RaScreenModel.modeDetail(state)
        val locked = detail.substringBefore('.')
        for (assist in listOf("Cheats", "Load State", "Rewind", "Touch Battle Controls")) assertTrue(assist in locked)
        assertFalse(locked.contains("turbo", ignoreCase = true))
        assertTrue(detail.contains("turbo buttons stay available"))
    }

    @Test
    fun requestedButInactiveHardcoreIsShownAsSoftcore() {
        for (account in RaAccountStatus.values()) {
            val state = RaSessionState(account = account, hardcoreRequested = true)
            assertEquals("SOFTCORE", RaScreenModel.modeTitle(state))
            assertFalse(RaScreenModel.modeDetail(state).startsWith("Locked"))
        }
    }

    @Test
    fun missingSetBlamesTheConsoleOnlyWhenTheClientCannotLoadIt() {
        val noSet = signedIn.copy(game = RaGameStatus.NO_SET)
        val gba = RaScreenModel.gameStatus(noSet, SystemDescriptor.forSystem(SystemId.GBA))
        assertTrue("exact ROM file" in gba)
        assertEquals(gba, RaScreenModel.gameStatus(noSet, null))
        for (id in listOf(SystemId.GB, SystemId.GBC, SystemId.NDS)) {
            val system = SystemDescriptor.forSystem(id)
            assertTrue("${system.displayName} games" in RaScreenModel.gameStatus(noSet, system))
        }
        assertEquals("", RaScreenModel.gameStatus(RaSessionState(), null))
    }

    @Test
    fun pendingHardcoreShowsItsLocksButClaimsNoTracking() {
        val locked = RaSessionState(hardcoreRequested = true, hardcorePolicy = RaHardcorePolicy(true))
        val pending = RaAccountStatus.values().map { locked.copy(account = it) } +
            signedIn.copy(game = RaGameStatus.LOADING, hardcorePolicy = RaHardcorePolicy(true))
        for (state in pending) {
            assertEquals("HARDCORE LOCKS ON", RaScreenModel.modeTitle(state))
            val detail = RaScreenModel.modeDetail(state)
            assertTrue(detail, detail.startsWith("Locked: Cheats") && "Nothing is tracked until" in detail)
        }
        val active = signedIn.copy(game = RaGameStatus.ACTIVE, hardcorePolicy = RaHardcorePolicy(true))
        assertFalse("Nothing is tracked" in RaScreenModel.modeDetail(active))
    }

    @Test
    fun pointTotalsIgnoreNegativesAndDoNotOverflow() {
        val huge = listOf(
            achievement(1, Int.MAX_VALUE, unlocked = true),
            achievement(2, 1, unlocked = true),
            achievement(3, -50, unlocked = true)
        )
        val progress = RaScreenModel.progress(huge)
        assertEquals(Int.MAX_VALUE + 1L, progress.points)
        assertEquals(Int.MAX_VALUE + 1L, progress.totalPoints)
        assertEquals("3 / 3 unlocked · 2147483648 / 2147483648 pts", progress.label)
    }

    @Test
    fun ingestedPointsAreBounded() {
        assertEquals(10, raPoints("10"))
        for (bad in listOf(null, "", "x", "-5", "-2147483648")) assertEquals(0, raPoints(bad))
        for (big in listOf("2147483648", "4294967295")) assertEquals(Int.MAX_VALUE, raPoints(big))
    }

    @Test
    fun onlyALoadedSetWithoutAchievementsIsCalledEmpty() {
        val leaderboardOnly = signedIn.copy(game = RaGameStatus.ACTIVE, gameTitle = "Game")
        for (filter in RaAchievementFilter.values()) {
            assertEquals("This set has no achievements.", RaScreenModel.emptyListText(leaderboardOnly, filter))
        }
        for (status in RaGameStatus.values().filter { it != RaGameStatus.ACTIVE }) {
            assertEquals("", RaScreenModel.emptyListText(signedIn.copy(game = status), RaAchievementFilter.ALL))
        }
        assertEquals("", RaScreenModel.emptyListText(leaderboardOnly.copy(gameTitle = null), RaAchievementFilter.ALL))

        val loaded = leaderboardOnly.copy(achievements = set.filterNot { it.unlocked })
        assertEquals("", RaScreenModel.emptyListText(loaded, RaAchievementFilter.LOCKED))
        assertEquals("Nothing unlocked yet.", RaScreenModel.emptyListText(loaded, RaAchievementFilter.UNLOCKED))
    }
}
