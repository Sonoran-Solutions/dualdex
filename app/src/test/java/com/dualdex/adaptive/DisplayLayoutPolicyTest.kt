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
        val video = requireNotNull(videoViewportRect)
        assertEquals(w, video.width)
        assertEquals(h, video.height)
        assertTrue(gamePaneRect!!.contains(video))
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
        val always = TouchControlsState(TouchControlsPreference.ALWAYS, LastInputSource.GAMEPAD, true)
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
                val companion = requireNotNull(companionPaneRect)
                assertEquals(if (bar) 548 else 568, companion.height)
                assertEquals(gamePaneRect!!.bottom, companion.top)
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
            val connected = TouchControlsState(hasPhysicalGamepad = true)
            val playing = connected.copy(lastInput = LastInputSource.GAMEPAD)
            assertEquals(original, resolve(fixture.copy(touch = playing.copy(lastInput = LastInputSource.TOUCH))))
            assertEquals(original, resolve(fixture.copy(touch = playing.copy(hasPhysicalGamepad = false))))
            for (pad in listOf(connected, playing)) {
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
        assertEquals(resolve(flex), resolve(input(704, 852, fold = flat, preset = CLAMSHELL_TABLETOP)))
        val manual = resolve(input(704, 852, preset = CLAMSHELL_TABLETOP))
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
                val controls = requireNotNull(touchControlsRect)
                assertEquals(window.dpToPx(272), controls.height)
                assertEquals(window.renderSafeRect.height, gamePaneRect!!.height + glanceHudRect!!.height + controls.height)
            }
            assertEquals(COMPACT_STRIP_1ROW, resolve(phone.copy(core = CorePresentationSpec.GB_GBC(true))).glanceHudMode)
            assertEquals(COMPACT_STRIP_1ROW, resolve(input(750, 832, true, density = d)).glanceHudMode)
            val tablet = resolve(input(1280, 720, density = d))
            val companion = requireNotNull(tablet.companionPaneRect)
            assertEquals(window.dpToPx(380), companion.width)
            assertEquals(window.dpToPx(2), companion.left - tablet.gamePaneRect!!.right)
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

    @Test fun invalidGeometryCollapsesAndExtremeDimensionsSaturate() {
        val inverted = RectPx(8, 7, 3, 2)
        val bounds = rect(10, 10)
        assertFalse(bounds.contains(inverted))
        assertFalse(inverted.contains(inverted))
        assertEquals(RectPx(8, 7, 8, 7), inverted.clippedTo(bounds))
        assertEquals(RectPx(8, 7, 8, 7), bounds.clippedTo(inverted))
        val extreme = RectPx(Int.MIN_VALUE, Int.MIN_VALUE, Int.MAX_VALUE, Int.MAX_VALUE)
        assertEquals(Int.MAX_VALUE, extreme.width)
        assertEquals(Int.MAX_VALUE, extreme.height)
        assertEquals(0L, rect(Int.MIN_VALUE, Int.MIN_VALUE).copy(left = 1, top = 1).area)
    }

    @Test fun densityFallbackAndFractionalBucketBoundary() {
        val base = input(412, 843)
        for (density in listOf(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY)) {
            val geometry = base.geometry.copy(density = density)
            assertEquals(412f, geometry.pxToDp(412), 0f)
            assertEquals(resolve(base), resolve(base.copy(geometry = geometry)))
        }
        val zoom = WindowGeometrySnapshot(rect(1541, 1542), 2.56875f)
        assertEquals(SizeBucketV2.COMPACT, zoom.widthBucket)
        assertEquals(SizeBucketV2.MEDIUM, zoom.heightBucket)
    }

    @Test fun monitorRoleOnlyAffectsRemovableDisplays() {
        for (role in ExternalMonitorRole.values()) {
            assertEquals(DisplayTopology.SingleWindow, DisplayLayoutPolicy.resolveTopology(null, true, role))
            assertEquals(DisplayTopology.ExternalCompanionDisplay(1, isBuiltInDisplay = true),
                DisplayLayoutPolicy.resolveTopology(1, true, role))
        }
        assertEquals(DisplayTopology.ExternalCompanionDisplay(7),
            DisplayLayoutPolicy.resolveTopology(7, false, ExternalMonitorRole.COMPANION))
        assertEquals(DisplayTopology.SingleWindow,
            DisplayLayoutPolicy.resolveTopology(7, false, ExternalMonitorRole.GAME))
    }

    @Test fun builtInHandheldPanelKeepsAutoTouchHiddenAfterTouch() {
        val window = WindowGeometrySnapshot(RectPx(0, 0, 1210, 820), 1f)
        val thor = DisplayTopology.ExternalCompanionDisplay(1, isBuiltInDisplay = true)
        val touched = TouchControlsState(TouchControlsPreference.AUTO_LAST_INPUT, LastInputSource.TOUCH, true)
        assertEquals(HIDDEN, resolve(AdaptiveLayoutInput(window, thor, touched)).touchControlsLayout)
        assertNull(resolve(AdaptiveLayoutInput(window, thor, touched)).touchControlsRect)
        // A removable monitor still follows the last input.
        assertEquals(CORNER_ANCHORED_BOUNDED, resolve(AdaptiveLayoutInput(window, external, touched)).touchControlsLayout)
        for (preference in listOf(TouchControlsPreference.ALWAYS, TouchControlsPreference.HYBRID_UTILITY_ONLY)) {
            val forced = TouchControlsState(preference, LastInputSource.GAMEPAD, true)
            assertEquals(CORNER_ANCHORED_BOUNDED, resolve(AdaptiveLayoutInput(window, thor, forced)).touchControlsLayout)
        }
    }

    @Test fun explicitPresetsOverrideContinuousFoldPosture() {
        for (preset in listOf(GAME_FULLSCREEN, DOCKED_SPLIT, CLAMSHELL_TABLETOP, CREASE_EQUAL_SPLIT)) {
            val fold = if (preset == CREASE_EQUAL_SPLIT) horizontal else vertical
            val plain = input(933, 740, preset = preset)
            for (posture in listOf(fold, fold.copy(state = FoldState.FLAT, isSeparating = true))) {
                assertEquals(resolve(plain), resolve(plain.copy(geometry = plain.geometry.copy(fold = posture))))
            }
        }
    }

    @Test fun unusableFoldsFallBackToNoFoldLayout() {
        for (hinge in listOf(RectPx(0, 12, 704, 12), RectPx(0, 700, 704, 701),
            RectPx(704, 438, 900, 438), RectPx(0, 439, 704, 438), RectPx(500, 438, 100, 438))) {
            for (preset in listOf(AUTO, CLAMSHELL_TABLETOP)) {
                assertEquals(resolve(input(704, 852, preset = preset)),
                    resolve(input(704, 852, fold = horizontal.copy(boundsInRoot = hinge), preset = preset)))
            }
        }
        for (hinge in listOf(RectPx(466, 624, 467, 800), RectPx(466, 600, 467, 20))) {
            assertEquals(resolve(input(933, 624)), resolve(input(933, 624, fold = vertical.copy(boundsInRoot = hinge))))
        }
        val short = input(704, 737, fold = horizontal)
        assertEquals(TABLETOP_SPLIT_DECK, resolve(short).touchControlsLayout)
        assertEquals(resolve(input(704, 737).copy(touch = controller)), resolve(short.copy(touch = controller)))
        assertEquals(438, resolve(input(704, 738, fold = horizontal).copy(touch = controller)).gamePaneRect!!.bottom)
    }

    @Test fun clamshellPresetUsesAFittingFoldBelowTheGenericHeight() {
        for (w in listOf(400, 704)) {
            val fold = FoldSnapshot(RectPx(0, 250, w, 250), FoldOrientation.HORIZONTAL, FoldState.FLAT)
            with(resolve(input(w, 500, fold = fold, preset = CLAMSHELL_TABLETOP))) {
                assertEquals(TABLETOP_SPLIT_DECK, touchControlsLayout)
                assertEquals(RectPx(0, 0, w, 250), gamePaneRect)
                assertEquals(RectPx(0, 250, w, 500), touchControlsRect)
            }
            // Without the fold the 500 dp window is too short for a synthetic tabletop.
            assertEquals(resolve(input(w, 500)), resolve(input(w, 500, preset = CLAMSHELL_TABLETOP)))
        }
        // Controller-only needs 300 dp below the hinge, so 250 dp falls back to the no-preset layout.
        val fold = FoldSnapshot(RectPx(0, 250, 400, 250), FoldOrientation.HORIZONTAL, FoldState.FLAT)
        assertEquals(
            resolve(input(400, 500, fold = fold).copy(touch = controller)),
            resolve(input(400, 500, fold = fold, preset = CLAMSHELL_TABLETOP).copy(touch = controller))
        )
    }

    @Test fun presetFeasibilityAgreesWithResolveEverywhere() {
        val touchStates = listOf(TouchControlsState(), TouchControlsState(TouchControlsPreference.ALWAYS), controller)
        for (density in listOf(1f, 1.33f, 2.625f)) for (touch in touchStates) for (bar in listOf(false, true)) {
            val core = CorePresentationSpec.GBA(bar)
            for (w in 300..1000 step 37) for (h in 300..1000 step 41) {
                val pw = (w * density).roundToInt()
                val ph = (h * density).roundToInt()
                val folds = listOf(
                    null,
                    FoldSnapshot(RectPx(0, ph / 2, pw, ph / 2), FoldOrientation.HORIZONTAL, FoldState.FLAT),
                    FoldSnapshot(RectPx(pw / 2, 0, pw / 2, ph), FoldOrientation.VERTICAL, FoldState.FLAT)
                )
                for (fold in folds) {
                    val geometry = WindowGeometrySnapshot(rect(pw, ph), density, fold = fold)
                    fun resolved(preset: UserLayoutOverride) = resolve(
                        AdaptiveLayoutInput(geometry, touch = touch, core = core, layoutOverride = preset)
                    )
                    val where = "${w}x$h @$density ${touch.preference} bar=$bar fold=${fold?.orientation}"

                    val docked = resolved(DOCKED_SPLIT).companionHostMode
                    assertEquals(where, docked == DOCKED_RIGHT || docked == DOCKED_BOTTOM,
                        DisplayLayoutPolicy.isDockedSplitFeasible(geometry, core, touch))
                    assertEquals(where, resolved(CREASE_EQUAL_SPLIT).companionHostMode == DOCKED_RIGHT,
                        DisplayLayoutPolicy.isCreaseEqualSplitFeasible(geometry, core, touch))
                    // A touch tabletop is the only layout that uses the split deck.
                    if (touch.isOverlayVisible) {
                        assertEquals(where, resolved(CLAMSHELL_TABLETOP).touchControlsLayout == TABLETOP_SPLIT_DECK,
                            DisplayLayoutPolicy.isClamshellTabletopFeasible(geometry, core, touch))
                    }
                }
            }
        }
    }

    @Test fun tabletopUsesRootHingeAndClipsPillToInsetDeck() {
        val window = WindowGeometrySnapshot(rect(704, 852), 1f,
            InsetsPx(10, 24, 10, 16), InsetsPx(32, 30, 32, 354), fold = horizontal)
        with(resolve(AdaptiveLayoutInput(window, core = CorePresentationSpec.GBA(true)))) {
            assertEquals(RectPx(10, 24, 694, 438), gamePaneRect)
            assertEquals(RectPx(32, 438, 672, 498), touchControlsRect)
            assertEquals(FLOATING_PEEK_PILL, glanceHudMode)
            assertEquals(RectPx(242, 438, 462, 486), glanceHudRect)
        }
    }

    @Test fun portraitDeckAndRailRequireUsableSpaceAndPillsClearStatusBar() {
        assertEquals(rect(360, 459), resolve(input(360, 459, true)).gamePaneRect)
        val deck = resolve(input(360, 460, true))
        assertEquals(PORTRAIT_DECK, deck.touchControlsLayout)
        assertEquals(200, deck.touchControlsRect!!.height)
        for (layout in listOf(deck, resolve(input(867, 396, true)), resolve(input(400, 800, true, preset = GAME_FULLSCREEN)))) {
            assertEquals(FLOATING_PEEK_PILL, layout.glanceHudMode)
            val hud = requireNotNull(layout.glanceHudRect)
            assertEquals(layout.videoViewportRect!!.top, hud.top)
            assertTrue(hud.top >= 20)
        }
        assertNotEquals(DOCKED_RIGHT, resolve(input(741, 832, preset = DOCKED_SPLIT)).companionHostMode)
        assertEquals(420, resolve(input(742, 832, preset = DOCKED_SPLIT)).gamePaneRect!!.width)
    }
}
