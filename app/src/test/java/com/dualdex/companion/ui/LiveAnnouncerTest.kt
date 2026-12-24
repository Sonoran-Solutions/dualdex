package com.dualdex.companion.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Drives the production scheduling logic with a manual clock; the "view" is two recorded lists. */
class LiveAnnouncerTest {
    private var now = 0L
    private var task: Pair<Long, Runnable>? = null
    private var shown = true
    private var visible: String? = null
    private val spoken = mutableListOf<Pair<Long, String>>()

    private val announcer = LiveAnnouncer(
        minIntervalMs = 500,
        nowMs = { now },
        schedule = { runnable, delay -> task = now + delay to runnable },
        unschedule = { runnable -> if (task?.second === runnable) task = null },
        isShown = { shown },
        show = { visible = it },
        speak = { spoken += now to it }
    )

    /** Advances the clock, running a due task at its own deadline as a Handler would. */
    private fun at(time: Long, action: () -> Unit = {}) {
        task?.takeIf { it.first <= time }?.let { (due, runnable) ->
            task = null
            now = due
            runnable.run()
        }
        now = time
        action()
    }

    private fun progressAt(time: Long, text: String) = at(time) {
        announcer.set(text)
        if (shown) assertEquals("visible text never lags", text, visible)
    }

    private fun outcomeAt(time: Long, text: String) = at(time) {
        announcer.set(text, important = true)
        assertEquals("visible text never lags", text, visible)
    }

    @Test
    fun refusalSurvivesARepeatOfTheProgressTextBeforeIt() {
        progressAt(0, "Selecting Earthquake...")
        outcomeAt(100, "The game refused that move")
        progressAt(200, "Selecting Earthquake...")
        at(5_000)
        assertEquals(
            listOf(
                0L to "Selecting Earthquake...",
                100L to "The game refused that move",
                600L to "Selecting Earthquake..."
            ),
            spoken
        )
    }

    @Test
    fun everyOutcomeInABurstIsHeardOnceEach() {
        progressAt(0, "Selecting Surf...")
        outcomeAt(50, "Refused: no PP")
        outcomeAt(60, "Refused: no PP") // The same outcome rendered again.
        progressAt(100, "Selecting Surf...")
        outcomeAt(150, "Refused: no PP") // A second attempt with the same result.
        outcomeAt(160, "Aborted: battle ended")
        at(5_000)
        assertEquals(
            listOf(0L to "Selecting Surf...", 50L to "Refused: no PP", 150L to "Refused: no PP", 160L to "Aborted: battle ended"),
            spoken
        )
    }

    @Test
    fun anOutcomeReplacesPendingProgressWithTheSameText() {
        progressAt(0, "Reading")
        progressAt(100, "Unavailable")
        outcomeAt(150, "Unavailable")
        at(5_000)
        assertEquals(listOf(0L to "Reading", 150L to "Unavailable"), spoken)
    }

    @Test
    fun rapidPagingShowsEveryBoxAndSpeaksOnlyTheLast() {
        for (box in 1..5) progressAt((box - 1) * 100L, "Box $box / 14")
        assertEquals("Box 5 / 14", visible)
        assertEquals(listOf(0L to "Box 1 / 14"), spoken)
        at(5_000)
        assertEquals(listOf(0L to "Box 1 / 14", 500L to "Box 5 / 14"), spoken)
    }

    @Test
    fun pagingAwayAndBackLeavesNothingToSay() {
        progressAt(0, "Box 1 / 14")
        progressAt(100, "Box 2 / 14")
        progressAt(200, "Box 1 / 14")
        assertNull(task)
        at(5_000)
        assertEquals(listOf(0L to "Box 1 / 14"), spoken)
    }

    @Test
    fun identicalPollsAreSpokenOnceAndDoNotPostponePendingText() {
        progressAt(0, "Seen 9")
        for (time in 100L..490L step 10) progressAt(time, "Seen 10")
        at(5_000)
        for (time in 5_000L..9_000L step 100) progressAt(time, "Seen 10")
        assertEquals(listOf(0L to "Seen 9", 500L to "Seen 10"), spoken)
    }

    @Test
    fun hiddenTextIsUpdatedButNotSpoken() {
        progressAt(0, "Box 1")
        progressAt(100, "Box 2")
        shown = false // GONE or INVISIBLE before the paced announcement is due.
        at(600)
        assertEquals(listOf(0L to "Box 1"), spoken)
        progressAt(700, "Box 3")
        outcomeAt(800, "Couldn’t read PC Boxes")
        assertNull(task)
        shown = true
        at(5_000)
        assertEquals(listOf(0L to "Box 1"), spoken)
        progressAt(5_000, "Box 4")
        assertEquals(5_000L to "Box 4", spoken.last())
    }

    @Test
    fun detachingCancelsPendingSpeech() {
        progressAt(0, "Box 1")
        progressAt(100, "Box 2")
        at(200) { announcer.cancelPending() }
        assertNull(task)
        at(5_000)
        assertEquals(listOf(0L to "Box 1"), spoken)
        progressAt(6_000, "Box 2") // Re-attached and rendered again: nothing changed.
        assertEquals(1, spoken.size)
    }

    @Test
    fun clearingMakesTheSameTextNewsAgain() {
        outcomeAt(0, "Refused: no PP")
        at(2_500) { announcer.clear() }
        outcomeAt(3_000, "Refused: no PP")
        assertEquals(listOf(0L to "Refused: no PP", 3_000L to "Refused: no PP"), spoken)
    }
}
