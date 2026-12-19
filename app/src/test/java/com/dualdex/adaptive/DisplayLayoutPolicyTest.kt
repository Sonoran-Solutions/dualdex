package com.dualdex.adaptive

import com.dualdex.adaptive.CompanionHostMode.*
import com.dualdex.adaptive.GlanceHudMode.*
import com.dualdex.adaptive.TouchControlsLayout.*
import com.dualdex.adaptive.UserLayoutOverride.*
import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Test

class DisplayLayoutPolicyTest {
    private val controller = TouchControlsState(TouchControlsPreference.CONTROLLER_ONLY)
    private val external = DisplayTopology.ExternalCompanionDisplay(1)
    private val vertical = FoldSnapshot(RectPx(466, 0, 467, 624), FoldOrientation.VERTICAL, FoldState.HALF_OPENED)
    private val horizontal = FoldSnapshot(RectPx(0, 438, 704, 438), FoldOrientation.HORIZONTAL, FoldState.HALF_OPENED)

    private fun input(
        w: Int, h: Int, bar: Boolean = false, fold: FoldSnapshot? = null,
        preset: UserLayoutOverride = AUTO, density: Float = 1f
    ) = AdaptiveLayoutInput(
        WindowGeometrySnapshot(rect((w * density).roundToInt(), (h * density).roundToInt()), density, fold = fold),
        core = CorePresentationSpec.GBA(bar), layoutOverride = preset
    )

    private fun rect(w: Int, h: Int) = RectPx(0, 0, w, h)
    private fun resolve(input: AdaptiveLayoutInput) = DisplayLayoutPolicy.resolve(input)

    private fun ResolvedAdaptiveLayout.video(w: Int, h: Int) {
        assertEquals(w, videoViewportRect!!.width)
        assertEquals(h, videoViewportRect.height)
        assertTrue(gamePaneRect!!.contains(videoViewportRect))
    }

    @Test fun geometryUsesExclusiveEdgesAndClampsOversizedInsets() {
        val a = rect(10, 20)
        assertFalse(a.intersects(RectPx(10, 0, 20, 20)))
        assertEquals(50L, a.intersectionArea(RectPx(5, 10, 20, 30)))
        assertEquals(10000000000L, rect(100000, 100000).area)
        assertEquals(RectPx(2, 3, 6, 15), InsetsPx(2, 3, 4, 5).inset(a))
        val empty = InsetsPx(7, 50, 7, 10).inset(a)
        assertTrue(a.contains(empty) && empty.isEmpty)
    }

    @Test fun bucketsChangeAtExactWindowThresholds() {
        val edges = listOf(600, 840, 1200, 1600)
        edges.forEachIndexed { i, edge ->
            val window = input(edge - 1, edge, density = 2.625f).geometry
            assertEquals(SizeBucketV2.values()[i], window.widthBucket)
            assertEquals(SizeBucketV2.values()[i + 1], window.heightBucket)
            assertEquals(edge.toFloat(), window.pxToDp(window.dpToPx(edge)), 0.2f)
        }
    }

    @Test fun thorLocksOnlyExternalAndKeepsDisplayZeroSafe() {
        val window = WindowGeometrySnapshot(RectPx(10, 20, 1220, 840), 1f, InsetsPx(5, 10, 5, 10))
        val route = AdaptiveLayoutInput(window, external, TouchControlsState(hasPhysicalGamepad = true))
        with(resolve(route)) {
            assertEquals(OrientationPolicy.LOCK_LANDSCAPE, orientationLock)
            assertEquals(RectPx(15, 30, 1215, 830), gamePaneRect)
            assertEquals(gamePaneRect, videoViewportRect)
            assertEquals(EXTERNAL_PRESENTATION, companionHostMode)
            assertNull(companionPaneRect)
            assertEquals(ChromeDensity.STANDARD, chromeDensity)
            assertEquals(NONE, glanceHudMode)
            assertEquals(HIDDEN, touchControlsLayout)
        }
        val always = TouchControlsState(TouchControlsPreference.ALWAYS, true, true)
        assertEquals(CORNER_ANCHORED_BOUNDED, resolve(route.copy(touch = always)).touchControlsLayout)
        assertEquals(OrientationPolicy.UNLOCKED_USER, resolve(route.copy(topology = DisplayTopology.SingleWindow)).orientationLock)
    }

    private fun checkStack(input: AdaptiveLayoutInput, gameHeight: Int, middle: Int, deck: Int, mode: GlanceHudMode) {
        val bounds = input.geometry.renderSafeRect
        val game = bounds.copy(bottom = gameHeight)
        val hud = bounds.copy(top = gameHeight, bottom = gameHeight + middle)
        val controls = bounds.copy(top = bounds.bottom - deck)
        with(resolve(input)) {
            assertEquals(game, gamePaneRect)
            assertEquals(mode, glanceHudMode)
            assertEquals(hud, glanceHudRect)
            assertEquals(controls, touchControlsRect)
            assertEquals(hud.bottom, controls.top)
            assertEquals(MODAL_FULL_SHEET, companionHostMode)
            assertEquals(bounds, companionPaneRect)
            assertEquals(if (bounds.width >= 600) CORNER_ANCHORED_BOUNDED else PORTRAIT_DECK, touchControlsLayout)
        }
    }

    @Test fun portraitPhoneAndShortCoverUseEveryPixel() {
        checkStack(input(412, 843), 275, 296, 272, TACTICAL_HUD_2ROW)
        checkStack(input(412, 843, true), 295, 276, 272, TACTICAL_HUD_2ROW)
        checkStack(input(460, 700), 307, 137, 256, COMPACT_STRIP_1ROW)
        checkStack(input(460, 700, true), 327, 117, 256, COMPACT_STRIP_1ROW)
        assertEquals(RectPx(0, 20, 412, 295), resolve(input(412, 843, true)).videoViewportRect)
    }

    @Test fun gbcUsesExtendedCompactBand() {
        // round(412 * 9/10) + 20 = 391. The 264 dp deck leaves 843 - 391 - 264 = 188.
        val gbc = input(412, 843).copy(core = CorePresentationSpec.GB_GBC(true))
        checkStack(gbc, 391, 188, 264, COMPACT_STRIP_1ROW)
        resolve(gbc).video(412, 371)
    }

    @Test fun hudThresholdsAndPillFallback() {
        // 360 wide -> 240 game, then a flexible deck and the remaining HUD band.
        for ((h, mode) in listOf(547 to FLOATING_PEEK_PILL, 548 to COMPACT_STRIP_1ROW,
            683 to COMPACT_STRIP_1ROW, 684 to TACTICAL_HUD_2ROW)) {
            assertEquals(mode, resolve(input(360, h)).glanceHudMode)
        }
    }

    @Test fun controllerReclaimsPhoneDeckAndExplicitDockCanOverlayControls() {
        for (bar in listOf(false, true)) {
            val phone = input(412, 843, bar)
            with(resolve(phone.copy(touch = controller))) {
                assertEquals(DOCKED_BOTTOM, companionHostMode)
                assertEquals(if (bar) 548 else 568, companionPaneRect!!.height)
                assertEquals(gamePaneRect!!.bottom, companionPaneRect.top)
                assertEquals(ChromeDensity.COMPACT, chromeDensity)
                assertEquals(HIDDEN, touchControlsLayout)
                assertNull(touchControlsRect)
                assertEquals(NONE, glanceHudMode)
            }
            assertEquals(DOCKED_BOTTOM, resolve(phone.copy(layoutOverride = DOCKED_SPLIT)).companionHostMode)
        }
    }

    @Test fun autoGamepadEventsChangeOnlyTouchVisibility() {
        for (fixture in listOf(input(412, 843), input(750, 832), input(704, 852, fold = horizontal),
            input(720, 1280), input(867, 396), input(933, 624, fold = vertical))) {
            val original = resolve(fixture)
            assertNotEquals(HIDDEN, original.touchControlsLayout)
            for (pad in listOf(TouchControlsState(lastInputWasGamepad = true), TouchControlsState(hasPhysicalGamepad = true))) {
                assertEquals(original.copy(touchControlsLayout = HIDDEN, touchControlsRect = null),
                    resolve(fixture.copy(touch = pad)))
            }
        }
    }

    @Test fun phoneLandscapePillarboxesAndOptInRail() {
        for (bar in listOf(false, true)) {
            with(resolve(input(867, 396, bar))) {
                assertEquals(rect(867, 396), gamePaneRect)
                assertEquals(MODAL_SIDE_SHEET, companionHostMode)
                assertEquals(RectPx(507, 0, 867, 396), companionPaneRect)
                assertEquals(FLOATING_PEEK_PILL, glanceHudMode)
                assertEquals(LANDSCAPE_PILLARBOX, touchControlsLayout)
                assertEquals(gamePaneRect, touchControlsRect)
                assertEquals(if (bar) RectPx(151, 20, 715, 396) else RectPx(136, 0, 730, 396), videoViewportRect)
            }
        }
        with(resolve(input(867, 396, preset = DOCKED_SPLIT))) {
            assertEquals(DOCKED_RIGHT, companionHostMode)
            assertEquals(rect(545, 396), gamePaneRect)
            assertEquals(RectPx(547, 0, 867, 396), companionPaneRect)
            assertEquals(ChromeDensity.COMPACT, chromeDensity)
            video(545, 363)
        }
    }

    @Test fun wideFlatFoldFavorsVideoUnlessOverridden() {
        val flat = input(933, 624, fold = vertical.copy(state = FoldState.FLAT))
        val auto = resolve(flat)
        auto.video(591, 394)
        assertEquals(340, auto.companionPaneRect!!.width)
        val equal = resolve(flat.copy(layoutOverride = CREASE_EQUAL_SPLIT))
        equal.video(466, 311)
        assertTrue(auto.videoViewportRect!!.area * 10 > equal.videoViewportRect!!.area * 16)
        with(resolve(flat.copy(layoutOverride = GAME_FULLSCREEN))) {
            video(933, 622)
            assertEquals(MODAL_SIDE_SHEET, companionHostMode)
            assertEquals(CORNER_ANCHORED_BOUNDED, touchControlsLayout)
        }
        assertEquals(rect(412, 843), resolve(input(412, 843, preset = GAME_FULLSCREEN)).gamePaneRect)
    }

    @Test fun bookSnapsToBothHingeEdgesEvenOnPortraitAxis() {
        for ((w, h, hinge) in listOf(Triple(933, 624, vertical.boundsInRoot), Triple(750, 832, RectPx(374, 0, 376, 832)))) {
            for (fold in listOf(vertical, vertical.copy(state = FoldState.FLAT, isOccluding = true),
                vertical.copy(state = FoldState.FLAT, isSeparating = true))) {
                with(resolve(input(w, h, fold = fold.copy(boundsInRoot = hinge)))) {
                    assertEquals(DOCKED_RIGHT, companionHostMode)
                    assertEquals(rect(hinge.left, h), gamePaneRect)
                    assertEquals(RectPx(hinge.right, 0, w, h), companionPaneRect)
                    assertFalse(hinge.intersects(videoViewportRect!!))
                    assertFalse(hinge.intersects(companionPaneRect!!))
                    assertEquals(CORNER_ANCHORED_BOUNDED, touchControlsLayout)
                    assertEquals(rect(w, h), touchControlsRect)
                }
            }
        }
    }

    @Test fun nearSquareWithoutHingeKeepsFullWidthVideo() {
        for (bar in listOf(false, true)) {
            val fixture = input(750, 832, bar)
            checkStack(fixture, if (bar) 520 else 500, if (bar) 72 else 92, 240, COMPACT_STRIP_1ROW)
            with(resolve(fixture.copy(touch = controller))) {
                assertEquals(DOCKED_BOTTOM, companionHostMode)
                assertEquals(if (bar) 312 else 332, companionPaneRect!!.height)
            }
        }
        resolve(input(750, 832, preset = DOCKED_SPLIT)).video(428, 285)
        resolve(input(750, 832, preset = CREASE_EQUAL_SPLIT)).video(374, 249)
    }

    @Test fun tabletopAndManualClamshellRespectHingeAndMinimum() {
        val flex = input(704, 852, fold = horizontal)
        with(resolve(flex)) {
            video(657, 438)
            assertEquals(rect(704, 438), gamePaneRect)
            assertEquals(MODAL_FULL_SHEET, companionHostMode)
            assertEquals(TABLETOP_SPLIT_DECK, touchControlsLayout)
            assertEquals(RectPx(0, 438, 704, 852), touchControlsRect)
            assertEquals(TACTICAL_HUD_2ROW, glanceHudMode)
            assertEquals(RectPx(180, 438, 524, 852), glanceHudRect)
        }
        resolve(flex.copy(core = CorePresentationSpec.GBA(true))).video(627, 418)
        with(resolve(flex.copy(touch = controller))) {
            assertEquals(DOCKED_BOTTOM, companionHostMode)
            assertEquals(RectPx(0, 438, 704, 852), companionPaneRect)
            assertEquals(HIDDEN, touchControlsLayout)
        }
        val flat = horizontal.copy(state = FoldState.FLAT)
        val manual = resolve(input(704, 852, fold = flat, preset = CLAMSHELL_TABLETOP))
        assertEquals(425, manual.gamePaneRect!!.bottom)
        assertEquals(427, manual.touchControlsRect!!.top)
        val narrow = resolve(input(400, 540, preset = CLAMSHELL_TABLETOP))
        assertEquals(RectPx(120, 271, 280, 540), narrow.glanceHudRect)
        assertEquals(resolve(input(400, 539)), resolve(input(400, 539, preset = CLAMSHELL_TABLETOP)))
    }

    @Test fun tabletsReserveRailBeforeFittingAndKeepPortraitBottomDock() {
        for ((w, h, rail, vw, vh) in listOf(
            listOf(1192, 676, 340, 850, 567), listOf(1280, 720, 380, 898, 599),
            listOf(1538, 880, 440, 1096, 731)
        )) {
            with(resolve(input(w, h))) {
                assertEquals(DOCKED_RIGHT, companionHostMode)
                assertEquals(rail, companionPaneRect!!.width)
                assertEquals(w, gamePaneRect!!.width + 2 + rail)
                video(vw, vh)
                assertEquals(if (rail > 420) ChromeDensity.STANDARD else ChromeDensity.COMPACT, chromeDensity)
                assertEquals(NONE, glanceHudMode)
                assertEquals(rect(w, h), touchControlsRect)
            }
        }
        with(resolve(input(720, 1280))) {
            assertEquals(DOCKED_BOTTOM, companionHostMode)
            assertEquals(RectPx(0, 480, 720, 1280), companionPaneRect)
            assertEquals(CORNER_ANCHORED_BOUNDED, touchControlsLayout)
            assertEquals(ChromeDensity.STANDARD, chromeDensity)
        }
    }

    @Test fun standaloneSkipsEmulatorEvenWithExternalRoute() {
        val fixture = input(720, 1280).copy(topology = external, core = CorePresentationSpec.STANDALONE_COMPANION)
        with(resolve(fixture)) {
            assertNull(gamePaneRect)
            assertNull(videoViewportRect)
            assertEquals(HIDDEN, touchControlsLayout)
            assertEquals(rect(720, 1280), companionPaneRect)
            assertEquals(OrientationPolicy.UNLOCKED_USER, orientationLock)
        }
    }

    @Test fun imeIsIsolatedAndTouchMarginsAreIndependent() {
        for (fixture in listOf(input(412, 843), input(867, 396), input(720, 1280), input(704, 852, fold = horizontal))) {
            assertEquals(resolve(fixture), resolve(fixture.copy(geometry = fixture.geometry.copy(imeInsets = InsetsPx(bottom = 300)))))
        }
        val window = WindowGeometrySnapshot(
            RectPx(10, 20, 910, 460), 1f, InsetsPx(10, 20, 23, 24), InsetsPx(60, 20, 23, 44)
        )
        with(resolve(AdaptiveLayoutInput(window))) {
            assertEquals(RectPx(20, 40, 887, 436), gamePaneRect)
            assertEquals(RectPx(70, 40, 887, 416), touchControlsRect)
            assertEquals(CORNER_ANCHORED_BOUNDED, touchControlsLayout)
        }
    }

    @Test fun pauseNeedsStrictMajorityOpenSheetAndPreference() {
        val phone = input(412, 843)
        assertTrue(resolve(phone).shouldPauseWhenSheetOpen)
        assertFalse(resolve(phone).shouldAutoPauseEmulation)
        val open = phone.copy(isModalSheetOpen = true)
        assertTrue(resolve(open).modalSheetObscuresOverHalfGame)
        assertTrue(resolve(open).shouldAutoPauseEmulation)
        assertFalse(resolve(open.copy(autoPauseOnModalFullSheet = false)).shouldAutoPauseEmulation)
        // A 340 dp side sheet clears exactly half at 680, covers more at 678.
        assertTrue(resolve(input(678, 396)).modalSheetObscuresOverHalfGame)
        for (fixture in listOf(input(680, 396), input(867, 396), input(933, 624),
            input(720, 1280), phone.copy(topology = external), input(0, 0))) {
            val result = resolve(fixture.copy(isModalSheetOpen = true))
            assertFalse(result.modalSheetObscuresOverHalfGame)
            assertFalse(result.shouldAutoPauseEmulation)
        }
    }

    @Test fun fractionalDensitiesKeepBandsAndRailsInsideSafeBounds() {
        for (d in listOf(1f, 2.625f, 3f, 3.5f)) {
            val phone = input(412, 843, true, density = d)
            val window = phone.geometry
            with(resolve(phone)) {
                assertEquals(TACTICAL_HUD_2ROW, glanceHudMode)
                assertEquals(window.dpToPx(272), touchControlsRect!!.height)
                assertEquals(window.renderSafeRect.height, gamePaneRect!!.height + glanceHudRect!!.height + touchControlsRect.height)
            }
            assertEquals(COMPACT_STRIP_1ROW, resolve(phone.copy(core = CorePresentationSpec.GB_GBC(true))).glanceHudMode)
            assertEquals(COMPACT_STRIP_1ROW, resolve(input(750, 832, true, density = d)).glanceHudMode)
            val tablet = resolve(input(1280, 720, density = d))
            assertEquals(window.dpToPx(380), tablet.companionPaneRect!!.width)
            assertEquals(window.dpToPx(2), tablet.companionPaneRect.left - tablet.gamePaneRect!!.right)
        }
    }

    @Test fun railAndBottomDockThresholdsUseSafeDimensions() {
        for ((width, rail) in listOf(840 to 320, 900 to 340, 1220 to 380, 1440 to 440)) {
            assertEquals(rail, resolve(input(width, 500)).companionPaneRect!!.width)
        }
        val short = input(900, 500)
        val inset = short.geometry.copy(renderSafeInsets = InsetsPx(bottom = 1))
        assertEquals(MODAL_SIDE_SHEET, resolve(short.copy(geometry = inset)).companionHostMode)
        assertEquals(MODAL_SIDE_SHEET, resolve(input(779, 396, preset = DOCKED_SPLIT)).companionHostMode)
        assertEquals(DOCKED_RIGHT, resolve(input(780, 396, preset = DOCKED_SPLIT)).companionHostMode)
        assertEquals(MODAL_FULL_SHEET, resolve(input(360, 579, preset = DOCKED_SPLIT)).companionHostMode)
        assertEquals(DOCKED_BOTTOM, resolve(input(360, 580, preset = DOCKED_SPLIT)).companionHostMode)
        assertEquals(MODAL_FULL_SHEET, resolve(input(600, 879)).companionHostMode)
        assertEquals(DOCKED_BOTTOM, resolve(input(600, 880)).companionHostMode)
    }

    @Test fun chromeRequiresBothSpaceAndNonModalHost() {
        fun standalone(w: Int, h: Int) =
            resolve(input(w, h).copy(core = CorePresentationSpec.STANDALONE_COMPANION)).chromeDensity
        assertEquals(ChromeDensity.COMPACT, standalone(420, 440))
        assertEquals(ChromeDensity.COMPACT, standalone(421, 439))
        assertEquals(ChromeDensity.STANDARD, standalone(421, 440))
        assertEquals(ChromeDensity.COMPACT, resolve(input(460, 700)).chromeDensity)
    }

    @Test fun freeformAndDegenerateWindowsKeepAllBoundsContained() {
        for ((w, h) in listOf(320 to 320, 360 to 500, 0 to 0, 1 to 2, 0 to 500, 600 to 0)) {
            for (preset in UserLayoutOverride.values()) {
                val fixture = input(w, h, true, preset = preset)
                with(resolve(fixture)) {
                    assertTrue(gamePaneRect!!.contains(videoViewportRect!!))
                    for (pane in listOfNotNull(gamePaneRect, companionPaneRect, glanceHudRect, touchControlsRect)) {
                        assertTrue(rect(w, h).contains(pane))
                        assertTrue(pane.left <= pane.right && pane.top <= pane.bottom)
                    }
                }
            }
        }
    }
}
