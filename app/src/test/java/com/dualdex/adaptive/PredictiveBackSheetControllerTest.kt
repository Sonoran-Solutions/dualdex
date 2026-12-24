package com.dualdex.adaptive

import com.dualdex.adaptive.PredictiveBackSheetController.SheetPreview
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PredictiveBackSheetControllerTest {
    private val controller = PredictiveBackSheetController()

    private fun back(
        popup: Boolean = false, docs: Boolean = false, sheet: Boolean = true, secondary: Boolean = false,
        frontend: Boolean = false, rom: Boolean = true
    ) = BackNavigationPolicy.resolve(popup, docs, sheet, secondary, frontend, rom)

    @Test fun onlyClosingTheSheetPreviews() {
        assertEquals(0.3f, controller.start(back(), 0.3f)!!, 0f)
        assertTrue(controller.isPreviewing)
        // Sheet open over a secondary screen still closes the sheet first.
        assertEquals(0.3f, controller.start(back(secondary = true, frontend = true), 0.3f)!!, 0f)

        val refused = mapOf(
            "exit dialog" to back(popup = true),
            "docs history" to back(docs = true),
            "sheet closed or docked, secondary screen" to back(sheet = false, secondary = true),
            "game only" to back(sheet = false),
            "frontend" to back(sheet = false, frontend = true),
            "home" to back(sheet = false, rom = false)
        )
        for ((name, action) in refused) {
            assertNull(name, controller.start(action, 0.3f))
            assertFalse(name, controller.isPreviewing)
            // The sheet becoming closable mid-gesture must not make it jump.
            assertNull(name, controller.update(BackAction.CLOSE_MODAL_SHEET, 0.5f))
        }
    }

    @Test fun losingTheSheetMidGestureStopsThePreviewForGood() {
        controller.start(BackAction.CLOSE_MODAL_SHEET, 0f)
        assertEquals(0.5f, controller.update(BackAction.CLOSE_MODAL_SHEET, 0.5f)!!, 0f)
        assertNull(controller.update(BackAction.DISMISS_TRANSIENT_POPUP, 0.6f))
        assertNull(controller.update(BackAction.CLOSE_MODAL_SHEET, 0.7f))
        assertFalse(controller.isPreviewing)
    }

    @Test fun endResetsAndTheNextGestureStartsClean() {
        controller.start(BackAction.CLOSE_MODAL_SHEET, 0.8f)
        controller.end()
        assertFalse(controller.isPreviewing)
        assertNull(controller.update(BackAction.CLOSE_MODAL_SHEET, 0.9f))
        assertEquals(0f, controller.start(BackAction.CLOSE_MODAL_SHEET, 0f)!!, 0f)
    }

    @Test fun aSheetClosedMidGestureConsumesTheCommit() {
        val afterClose = mapOf(
            "exit confirmation" to back(sheet = false),
            "secondary screen" to back(sheet = false, secondary = true),
            "frontend" to back(sheet = false, frontend = true),
            "home" to back(sheet = false, rom = false),
            "dialog on top" to back(popup = true)
        )
        for ((name, action) in afterClose) for (sawProgress in listOf(false, true)) {
            controller.start(back(), 0f)
            if (sawProgress) assertNull(name, controller.update(action, 0.5f))
            assertFalse("$name progress=$sawProgress", controller.commit(action))
            // Only that gesture is consumed; the next plain Back acts.
            assertTrue(name, controller.commit(action))
        }
        // Closed and reopened with an intervening progress callback: the gesture stays spent.
        controller.start(back(), 0f)
        controller.update(back(sheet = false), 0.4f)
        assertFalse(controller.commit(back()))

        // Closed and reopened WITHOUT an intervening progress callback: onSheetClosed invalidates
        // the preview while preserving targetedSheet until commit so the reopened sheet stays open.
        controller.start(back(), 0.2f)
        assertTrue(controller.isPreviewing)
        assertTrue(controller.onSheetClosed())
        assertFalse(controller.isPreviewing)
        assertFalse(controller.onSheetClosed())
        assertNull(controller.update(back(), 0.6f))
        assertFalse(controller.commit(back()))
        // Next plain Back or fresh gesture works normally once the stale gesture has completed.
        assertTrue(controller.commit(back()))
        assertEquals(0.25f, controller.start(back(), 0.25f)!!, 0f)
        assertTrue(controller.commit(back()))
        // Closing after an already-committed gesture reports no active preview to cancel.
        assertFalse(controller.onSheetClosed())
    }

    @Test fun ordinaryBackAndIntactGesturesCommit() {
        for (action in BackAction.values()) {
            assertTrue("no gesture: $action", controller.commit(action))
            controller.start(action, 0f)
            controller.update(action, 0.5f)
            assertTrue("gesture: $action", controller.commit(action))
            assertFalse(controller.isPreviewing)
        }
        // A cancelled sheet gesture leaves nothing behind for the next Back.
        controller.start(back(), 0.5f)
        controller.end()
        assertTrue(controller.commit(back(sheet = false)))
    }

    private fun assertPreview(mode: CompanionHostMode, progress: Float, expected: SheetPreview) {
        val actual = requireNotNull(PredictiveBackSheetController.preview(mode, progress, 400, 800))
        assertEquals("$mode x @ $progress", expected.translationX, actual.translationX, 1e-3f)
        assertEquals("$mode y @ $progress", expected.translationY, actual.translationY, 1e-3f)
        assertEquals("$mode scrim @ $progress", expected.scrimAlpha, actual.scrimAlpha, 1e-4f)
    }

    @Test fun sideSheetSlidesRight() {
        val mode = CompanionHostMode.MODAL_SIDE_SHEET
        assertPreview(mode, 0f, SheetPreview(0f, 0f, 1f))
        assertPreview(mode, 0.25f, SheetPreview(40f, 0f, 0.875f))
        assertPreview(mode, 0.5f, SheetPreview(80f, 0f, 0.75f))
        assertPreview(mode, 1f, SheetPreview(160f, 0f, 0.5f))
    }

    @Test fun fullSheetSlidesDown() {
        val mode = CompanionHostMode.MODAL_FULL_SHEET
        assertPreview(mode, 0f, SheetPreview(0f, 0f, 1f))
        assertPreview(mode, 0.25f, SheetPreview(0f, 80f, 0.875f))
        assertPreview(mode, 0.5f, SheetPreview(0f, 160f, 0.75f))
        assertPreview(mode, 1f, SheetPreview(0f, 320f, 0.5f))
    }

    @Test fun invalidProgressAndGeometryAreClamped() {
        for (mode in listOf(CompanionHostMode.MODAL_SIDE_SHEET, CompanionHostMode.MODAL_FULL_SHEET)) {
            val rest = PredictiveBackSheetController.preview(mode, 0f, 400, 800)
            val end = PredictiveBackSheetController.preview(mode, 1f, 400, 800)
            for (low in listOf(Float.NaN, -1f, Float.NEGATIVE_INFINITY)) {
                assertEquals(rest, PredictiveBackSheetController.preview(mode, low, 400, 800))
                assertEquals(0f, controller.start(BackAction.CLOSE_MODAL_SHEET, low)!!, 0f)
            }
            for (high in listOf(1.5f, Float.POSITIVE_INFINITY)) {
                assertEquals(end, PredictiveBackSheetController.preview(mode, high, 400, 800))
                assertEquals(1f, controller.start(BackAction.CLOSE_MODAL_SHEET, high)!!, 0f)
            }
            assertEquals(SheetPreview(0f, 0f, 0.5f), PredictiveBackSheetController.preview(mode, 1f, -5, -5))
        }
    }

    @Test fun modesWithoutASheetHaveNoPreview() {
        for (mode in CompanionHostMode.values().filterNot { it.isModal }) {
            assertNull(mode.name, PredictiveBackSheetController.preview(mode, 0.5f, 400, 800))
        }
    }
}
