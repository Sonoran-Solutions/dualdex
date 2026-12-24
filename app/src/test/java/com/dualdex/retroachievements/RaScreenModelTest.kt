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
        val state = signedIn.copy(hardcoreRequested = true, hardcorePolicy = RaHardcorePolicy(true))
        assertEquals("HARDCORE ACTIVE", RaScreenModel.modeTitle(state.hardcorePolicy))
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
            assertEquals("SOFTCORE", RaScreenModel.modeTitle(state.hardcorePolicy))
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
}
