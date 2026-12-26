package com.dualdex.battle

import com.dualdex.pokemon.MoveCategory
import com.dualdex.romhack.RomHackProfile
import com.dualdex.romhack.RuntimeRomTrust
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.coroutines.CoroutineContext

/** The move-tile cache shared by the Battle tab and the glance HUD. */
class MovePresentationPresenterTest {

    /** Runs tasks only when told to, so a calculation can be held in flight. */
    private class QueueDispatcher : CoroutineDispatcher() {
        private val tasks = ArrayDeque<Runnable>()
        override fun dispatch(context: CoroutineContext, block: Runnable) { tasks.addLast(block) }
        fun runAll() { while (tasks.isNotEmpty()) tasks.removeFirst().run() }
    }

    private val main = QueueDispatcher()
    private val worker = QueueDispatcher()
    private val scope = CoroutineScope(main + SupervisorJob())
    private val presenter = MovePresentationPresenter(worker)
    private val published = mutableListOf<List<Int?>>()
    private val built = mutableListOf<List<Int>>()

    private val movesetA = listOf(144, 157, 0, 0) // Transform, Rock Slide
    private val movesetB = listOf(33, 55, 0, 0) // Tackle, Water Gun

    private fun shown() = presenter.moves.map { it?.moveId }

    private fun request(moves: List<Int>, on: CoroutineScope? = scope, whileBuilding: () -> Unit = {}) = presenter.request(
        scope = on,
        key = BattleMovePresentationCacheKey.from(
            attacker = null, defender = null, profile = RomHackProfile.DEFAULT_FIRERED, runtimeTrust = RuntimeRomTrust(),
            playerStages = null, enemyStages = null,
            context = BattleHnsCalculationContext(
                playerParty = emptyList(), activePlayerSlot = 0, activeEnemySlot = 0, challengeSettings = null,
                playerBattlerState = null, enemyBattlerState = null, activeBattle = true, livePlayerMoves = moves
            )
        ),
        build = {
            built += moves
            whileBuilding()
            moves.map(::tile)
        },
        onResult = { published += shown() }
    )

    private fun tile(moveId: Int) = MovePresentation(
        moveId = moveId, name = "Move $moveId", typeName = "Normal", category = MoveCategory.PHYSICAL,
        basePower = 40, accuracy = 100, maxPp = 35, currentPp = null, description = "",
        effectiveness = "", effectivenessConfidence = DataConfidence.UNAVAILABLE,
        damageConfidence = DamageConfidence.UNAVAILABLE, minDamage = 0, maxDamage = 0,
        damageRange = emptyList(), koChanceText = ""
    )

    private fun settle() = repeat(4) { main.runAll(); worker.runAll() }

    @Test
    fun `returning to a moveset while another is in flight never publishes the other`() {
        request(movesetA)
        settle()
        assertEquals(movesetA, shown())

        // The battle returns to A while B is still being calculated.
        request(movesetB) { request(movesetA) }
        assertTrue("B must not show A's tiles", shown().isEmpty())
        settle()

        assertEquals(movesetA, shown())
        assertEquals(listOf(movesetA, movesetA), published)
        assertEquals("B really was in flight", listOf(movesetA, movesetB, movesetA), built)
    }

    @Test
    fun `returning after the other finished but before it published still discards it`() {
        request(movesetA)
        settle()
        request(movesetB)
        main.runAll()
        worker.runAll() // B's result now waits for the main thread.
        request(movesetA)
        settle()

        assertEquals(movesetA, shown())
        assertEquals(listOf(movesetA, movesetA), published)
    }

    @Test
    fun `an unchanged key is calculated once`() {
        repeat(3) { request(movesetA) }
        settle()
        request(movesetA)
        settle()
        assertEquals(listOf(movesetA), built)
        assertEquals(listOf(movesetA), published)
    }

    @Test
    fun `a calculation cancelled by detaching runs again on reattach`() {
        request(movesetA)
        main.runAll()
        scope.cancel()
        request(movesetA, on = null)
        settle()
        assertTrue(published.isEmpty())

        request(movesetA, on = CoroutineScope(main + SupervisorJob()))
        settle()
        assertEquals(listOf(movesetA), published)
    }
}
