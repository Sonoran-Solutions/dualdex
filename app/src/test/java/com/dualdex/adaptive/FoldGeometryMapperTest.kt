package com.dualdex.adaptive

import com.dualdex.adaptive.WindowManagerCompat.FoldSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FoldGeometryMapperTest {
    private fun fold(
        left: Int, top: Int, right: Int, bottom: Int, vertical: Boolean,
        halfOpened: Boolean = false, separating: Boolean = false, occluding: Boolean = false
    ) = FoldSummary(left, top, right, bottom, halfOpened, vertical, separating, occluding)

    private fun resolve(vararg folds: FoldSummary, x: Int = 0, y: Int = 0, w: Int = 1000, h: Int = 800) =
        FoldGeometryMapper.resolve(folds.toList(), x, y, w, h)

    @Test fun noFeatureOrDegenerateRootHasNoFold() {
        assertNull(resolve())
        val crease = fold(500, 0, 500, 800, vertical = true)
        assertNull(resolve(crease, w = 0))
        assertNull(resolve(crease, h = 0))
        assertNull(resolve(crease, w = -5, h = -5))
    }

    @Test fun zeroThicknessCreasesAreKept() {
        val vertical = requireNotNull(resolve(fold(500, 0, 500, 800, vertical = true)))
        assertEquals(RectPx(500, 0, 500, 800), vertical.boundsInRoot)
        assertTrue(vertical.boundsInRoot.isEmpty)
        assertEquals(FoldOrientation.VERTICAL, vertical.orientation)
        assertEquals(FoldState.FLAT, vertical.state)

        val horizontal = requireNotNull(resolve(fold(0, 400, 1000, 400, vertical = false)))
        assertEquals(RectPx(0, 400, 1000, 400), horizontal.boundsInRoot)
        assertEquals(FoldOrientation.HORIZONTAL, horizontal.orientation)
    }

    @Test fun windowBoundsBecomeRootRelativeAndCrossAxisIsClipped() {
        // Root sits 100 px right and 50 px below the window origin.
        val horizontal = requireNotNull(resolve(fold(0, 350, 1000, 360, vertical = false), x = 100, y = 50, w = 800, h = 600))
        assertEquals(RectPx(0, 300, 800, 310), horizontal.boundsInRoot)

        val vertical = requireNotNull(resolve(fold(500, 0, 520, 2000, vertical = true), x = 100, y = 50, w = 800, h = 600))
        assertEquals(RectPx(400, 0, 420, 600), vertical.boundsInRoot)

        // A partial-height hinge keeps its own extent inside the root.
        val partial = requireNotNull(resolve(fold(500, 100, 500, 300, vertical = true)))
        assertEquals(RectPx(500, 100, 500, 300), partial.boundsInRoot)
    }

    @Test fun verticalCreaseMustLieStrictlyInsideTheRootWidth() {
        assertNull(resolve(fold(0, 0, 0, 800, vertical = true)))
        assertNull(resolve(fold(0, 0, 20, 800, vertical = true)))
        assertNull(resolve(fold(1000, 0, 1000, 800, vertical = true)))
        assertNull(resolve(fold(990, 0, 1000, 800, vertical = true)))
        assertNull(resolve(fold(1200, 0, 1200, 800, vertical = true)))
        // The root's offset can push an in-window crease onto or past the root edge.
        assertNull(resolve(fold(500, 0, 500, 800, vertical = true), x = 500))
        assertNull(resolve(fold(500, 0, 500, 800, vertical = true), x = 600))
        // No vertical overlap with the root.
        assertNull(resolve(fold(500, 800, 500, 900, vertical = true)))
        assertNull(resolve(fold(500, -50, 500, 0, vertical = true)))
        assertEquals(RectPx(1, 0, 999, 800), requireNotNull(resolve(fold(1, 0, 999, 800, vertical = true))).boundsInRoot)
    }

    @Test fun horizontalCreaseMustLieStrictlyInsideTheRootHeight() {
        assertNull(resolve(fold(0, 0, 1000, 0, vertical = false)))
        assertNull(resolve(fold(0, 800, 1000, 800, vertical = false)))
        assertNull(resolve(fold(0, 790, 1000, 800, vertical = false)))
        assertNull(resolve(fold(0, 400, 1000, 400, vertical = false), y = 400))
        // No horizontal overlap with the root.
        assertNull(resolve(fold(1000, 400, 1100, 400, vertical = false)))
        assertNull(resolve(fold(-100, 400, 0, 400, vertical = false)))
        assertEquals(RectPx(0, 1, 1000, 799), requireNotNull(resolve(fold(0, 1, 1000, 799, vertical = false))).boundsInRoot)
    }

    @Test fun unorderedBoundsAreRejected() {
        assertNull(resolve(fold(510, 0, 500, 800, vertical = true)))
        assertNull(resolve(fold(0, 410, 1000, 400, vertical = false)))
    }

    @Test fun flagsMapOneToOne() {
        val snapshot = requireNotNull(
            resolve(fold(480, 0, 520, 800, vertical = true, halfOpened = true, separating = true, occluding = true))
        )
        assertEquals(FoldState.HALF_OPENED, snapshot.state)
        assertTrue(snapshot.isSeparating)
        assertTrue(snapshot.isOccluding)

        val flat = requireNotNull(resolve(fold(0, 400, 1000, 400, vertical = false)))
        assertEquals(FoldState.FLAT, flat.state)
        assertFalse(flat.isSeparating)
        assertFalse(flat.isOccluding)
    }

    @Test fun selectionPrefersOccludingThenHalfOpenedThenSeparatingThenFirst() {
        val flat = fold(100, 0, 100, 800, vertical = true)
        val separating = fold(200, 0, 200, 800, vertical = true, separating = true)
        val half = fold(300, 0, 300, 800, vertical = true, halfOpened = true)
        val occluding = fold(400, 0, 420, 800, vertical = true, occluding = true)

        assertEquals(400, requireNotNull(resolve(flat, separating, half, occluding)).boundsInRoot.left)
        assertEquals(300, requireNotNull(resolve(flat, separating, half)).boundsInRoot.left)
        assertEquals(200, requireNotNull(resolve(flat, separating)).boundsInRoot.left)
        assertEquals(100, requireNotNull(resolve(flat, fold(0, 400, 1000, 400, vertical = false))).boundsInRoot.left)
        // Order within a tier is the reported order.
        val secondHalf = fold(600, 0, 600, 800, vertical = true, halfOpened = true)
        assertEquals(300, requireNotNull(resolve(half, secondHalf)).boundsInRoot.left)
        assertEquals(600, requireNotNull(resolve(secondHalf, half)).boundsInRoot.left)
    }

    @Test fun invalidFeaturesNeverWinPriority() {
        val offRootOccluding = fold(1000, 0, 1040, 800, vertical = true, occluding = true)
        val flat = fold(500, 0, 500, 800, vertical = true)
        val chosen = requireNotNull(resolve(offRootOccluding, flat))
        assertEquals(RectPx(500, 0, 500, 800), chosen.boundsInRoot)
        assertFalse(chosen.isOccluding)
        assertNull(resolve(offRootOccluding))
    }

    @Test fun resolvedCreaseDrivesTheLayoutPolicy() {
        // A 0 px vertical crease of a half-opened book splits game and companion at the crease.
        val crease = resolve(fold(500, 0, 500, 800, vertical = true, halfOpened = true))
        val layout = DisplayLayoutPolicy.resolve(
            AdaptiveLayoutInput(WindowGeometrySnapshot(RectPx(0, 0, 1000, 800), 1f, fold = crease))
        )
        assertEquals(CompanionHostMode.DOCKED_RIGHT, layout.companionHostMode)
        assertEquals(RectPx(0, 0, 500, 800), layout.gamePaneRect)
        assertEquals(RectPx(500, 0, 1000, 800), layout.companionPaneRect)
    }
}
