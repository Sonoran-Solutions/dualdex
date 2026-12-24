package com.dualdex.adaptive

import com.dualdex.adaptive.OverlayAutoPauseController.Action
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayAutoPauseTest {
    private val pause = OverlayAutoPauseController()

    @Test fun closedDockedNarrowDisabledAndManuallyPausedNeverAcquirePause() {
        for (open in listOf(true, false)) for (covered in listOf(true, false)) {
            for (enabled in listOf(true, false)) for (running in listOf(true, false)) {
                if (open && covered && enabled && running) continue
                assertEquals(Action.NONE, pause.onOverlayStateChanged(open, covered, enabled, running))
                assertFalse(pause.isPausedByOverlay)
                assertEquals(Action.NONE, pause.onOverlayStateChanged(false, false, enabled, false))
            }
        }
    }

    @Test fun closeResizeAndPreferenceChangeResumeExactlyOnce() {
        for (reason in 0..2) {
            assertEquals(Action.PAUSE_EMULATION, pause.onOverlayStateChanged(true, true, true, true))
            assertTrue(pause.isPausedByOverlay)
            assertEquals(Action.NONE, pause.onOverlayStateChanged(true, true, true, false))
            assertEquals(Action.RESUME_EMULATION, pause.onOverlayStateChanged(
                sheetOpen = reason != 0, obscuresOverHalfGame = reason != 1,
                autoPauseEnabled = reason != 2, isGameRunning = false
            ))
            assertFalse(pause.isPausedByOverlay)
            assertEquals(Action.NONE, pause.onOverlayStateChanged(false, false, false, true))
        }
    }

    @Test fun keyboardOverlapOnlyAffectsTheCompanion() {
        val safe = EdgeInsetsPx(10, 20, 30, 40)
        fun panes(ime: Int) = AdaptivePaneBounds.resolve(
            HostArrangement.SINGLE_SCREEN_SPLIT, 800, 500, safe, imeBottom = ime
        )
        assertEquals(panes(0), panes(30))
        assertEquals(panes(0).game, panes(290).game)
        assertEquals(250, panes(290).imePadding)
        assertEquals(AdaptivePaneBounds.PaneRect(10, 20, 770, 460), panes(290).companion)
    }

    @Test fun expandingSheetKeepsGameInsideSameSafeBounds() {
        val safe = EdgeInsetsPx(10, 20, 30, 40)
        val split = AdaptivePaneBounds.resolve(HostArrangement.SINGLE_SCREEN_SPLIT, 800, 501, safe)
        val expanded = AdaptivePaneBounds.resolve(HostArrangement.SINGLE_SCREEN_SPLIT, 800, 501, safe, true)
        assertEquals(AdaptivePaneBounds.PaneRect(10, 20, 770, 240), split.game)
        assertEquals(split.game, expanded.game)
        assertEquals(AdaptivePaneBounds.PaneRect(10, 20, 770, 461), expanded.companion)
        assertEquals(expanded.companion, AdaptivePaneBounds.resolve(
            HostArrangement.EXTERNAL_PRESENTATION, 800, 501, safe
        ).game)
    }
}
