package com.dualdex.emulator

import android.view.InputDevice
import android.view.KeyEvent.*
import android.view.MotionEvent
import com.dualdex.adaptive.BackAction
import com.dualdex.emulator.InputOwnershipState.*
import com.dualdex.settings.CompanionToggleShortcut
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InputOwnershipRouterTest {
    private val input = InputManager()
    private var interactive = true
    private var activeRom = true
    private var sheetOpen = false
    private var shortcut = CompanionToggleShortcut.L3
    private var toggles = 0
    private var dismissals = 0
    private var releases = 0
    private var companionBacks = 0
    private val router = InputOwnershipRouter(
        input, { interactive }, { activeRom }, { sheetOpen }, { shortcut },
        { toggles++ }, { dismissals++ }, ::release, { companionBacks++ }
    )

    private fun release() {
        releases++
        router.clearTrackedKeys()
        input.releaseAllInputs()
    }

    @After fun reset() { ControllerInputRouter.reset() }

    private fun key(
        state: InputOwnershipState, code: Int, action: Int = ACTION_DOWN,
        device: Int = 1, source: Int = InputDevice.SOURCE_KEYBOARD, repeat: Int = 0
    ) = router.onKey(state, device, code, source, action, repeat)

    @Test fun keyboardPlaysOnlyInGame() {
        val mappings = mapOf(
            KEYCODE_Z to InputManager.BTN_A, KEYCODE_X to InputManager.BTN_B,
            KEYCODE_C to InputManager.BTN_X, KEYCODE_V to InputManager.BTN_Y,
            KEYCODE_A to InputManager.BTN_L, KEYCODE_S to InputManager.BTN_R,
            KEYCODE_ENTER to InputManager.BTN_START, KEYCODE_SPACE to InputManager.BTN_SELECT,
            KEYCODE_DPAD_LEFT to InputManager.BTN_LEFT, KEYCODE_DPAD_RIGHT to InputManager.BTN_RIGHT,
            KEYCODE_DPAD_UP to InputManager.BTN_UP, KEYCODE_DPAD_DOWN to InputManager.BTN_DOWN
        )
        for ((code, mask) in mappings) {
            for (state in listOf(TEXT_ENTRY, WEBVIEW, DIALOG, MODAL_OVERLAY)) {
                assertFalse(key(state, code))
                assertEquals(0, input.getCurrentMask())
                assertFalse(key(state, code, ACTION_UP))
            }
            assertTrue(key(GAME, code))
            assertEquals(mask, input.getCurrentMask())
            assertTrue(key(GAME, code, ACTION_UP))
            assertEquals(0, input.getCurrentMask())
        }
    }

    @Test fun gamepadBIsNeverBackOutsideDialogs() {
        assertFalse(key(DIALOG, KEYCODE_BUTTON_B))
        for (state in listOf(GAME, TEXT_ENTRY, WEBVIEW)) {
            assertTrue(key(state, KEYCODE_BUTTON_B))
            assertEquals(InputManager.BTN_B, input.getCurrentMask())
            assertTrue(key(state, KEYCODE_BUTTON_B, ACTION_UP))
        }
        interactive = false
        for (state in listOf(TEXT_ENTRY, WEBVIEW)) {
            assertTrue(key(state, KEYCODE_BUTTON_B))
            assertEquals(0, input.getCurrentMask())
            assertTrue(key(GAME, KEYCODE_BUTTON_B, ACTION_UP))
        }
        assertEquals(0, dismissals)
    }

    @Test fun modalDismissesOnceAndLeavesTraversalToAndroid() {
        for (code in listOf(KEYCODE_BUTTON_B, KEYCODE_ESCAPE, KEYCODE_BUTTON_THUMBL)) {
            assertTrue(key(MODAL_OVERLAY, code, source = InputDevice.SOURCE_GAMEPAD))
            assertTrue(key(GAME, code, repeat = 1))
            assertTrue(key(GAME, code, ACTION_UP))
        }
        assertEquals(3, dismissals)
        assertEquals(0, toggles)
        assertFalse(key(MODAL_OVERLAY, KEYCODE_BUTTON_A))
        assertFalse(key(MODAL_OVERLAY, KEYCODE_TAB))
        assertEquals(0, input.getCurrentMask())
    }

    @Test fun shortcutsConsumeBothEdgesAndRespectOff() {
        for ((binding, code) in listOf(
            CompanionToggleShortcut.L3 to KEYCODE_BUTTON_THUMBL,
            CompanionToggleShortcut.R3 to KEYCODE_BUTTON_THUMBR
        )) {
            shortcut = binding
            assertTrue(key(GAME, code))
            assertTrue(key(GAME, code, repeat = 1))
            assertTrue(key(TEXT_ENTRY, code, ACTION_UP))
            shortcut = CompanionToggleShortcut.OFF
            assertFalse(key(GAME, code))
            assertFalse(key(GAME, code, ACTION_UP))
        }
        assertEquals(2, toggles)
        assertEquals(0, input.getCurrentMask())
    }

    @Test fun editorFocusNeverHidesTheSheetShortcuts() {
        for (state in listOf(TEXT_ENTRY, WEBVIEW)) {
            for ((binding, code) in listOf(
                CompanionToggleShortcut.L3 to KEYCODE_BUTTON_THUMBL,
                CompanionToggleShortcut.R3 to KEYCODE_BUTTON_THUMBR
            )) {
                shortcut = binding
                interactive = true
                sheetOpen = false
                assertFalse(key(DIALOG, code))
                assertTrue(key(state, code))
                assertTrue(key(state, code, repeat = 1))
                assertTrue(key(DIALOG, code, ACTION_UP))
                interactive = false
                sheetOpen = true
                for (dismiss in listOf(code, KEYCODE_BUTTON_B, KEYCODE_ESCAPE)) {
                    assertTrue(key(state, dismiss, source = InputDevice.SOURCE_GAMEPAD))
                    assertTrue(key(GAME, dismiss, repeat = 1))
                    assertTrue(key(GAME, dismiss, ACTION_UP))
                }
                assertEquals(0, input.getCurrentMask())
            }
        }
        router.onInputDeviceRemoved(1)
        assertEquals(0, releases)
        assertEquals(4, toggles)
        assertEquals(12, dismissals)
    }

    private var viewKeys = 0
    private var windowKeys = 0
    private var backs = 0

    /** One edge through a window's whole key path: the desktop policy, then the router and views. */
    private fun windowKey(
        state: InputOwnershipState, code: Int, action: Int, meta: Int = 0,
        back: BackAction = BackAction.CLOSE_MODAL_SHEET, source: Int = InputDevice.SOURCE_KEYBOARD
    ): Boolean {
        val shortcut = DesktopShortcutPolicy.resolve(
            code, action, 0, meta, source, 0,
            DesktopShortcutPolicy.Context(state, activeRom, true, isCompanionVisible = true, backAction = back)
        )
        if (shortcut != null) {
            assertEquals(DesktopShortcut.BACK, shortcut)
            router.swallowUntilUp(1, code)
            backs++
            return true
        }
        return router.dispatchKey(
            state, 1, code, source, action, toViews = { viewKeys++; false }, toWindow = { windowKeys++; false }
        )
    }

    private fun windowPress(
        state: InputOwnershipState, meta: Int = 0, back: BackAction = BackAction.CLOSE_MODAL_SHEET
    ) {
        for (action in listOf(ACTION_DOWN, ACTION_UP)) {
            assertTrue("$state meta $meta action $action", windowKey(state, KEYCODE_ESCAPE, action, meta, back))
        }
    }

    private val escapeModifiers = listOf(META_CTRL_ON, META_SHIFT_ON, META_ALT_ON, META_META_ON)

    @Test fun escapeWhileTypingInTheSheetReachesOnlyTheEditor() {
        interactive = false
        sheetOpen = true
        for (meta in escapeModifiers + 0) windowPress(TEXT_ENTRY, meta)
        assertEquals(10, viewKeys)
        assertEquals(0, windowKeys + backs + dismissals)
        // The controller still leaves the sheet from inside the editor.
        assertTrue(windowKey(TEXT_ENTRY, KEYCODE_BUTTON_B, ACTION_DOWN, source = InputDevice.SOURCE_GAMEPAD))
        assertEquals(1, dismissals)
    }

    @Test fun onlyPlainEscapeClosesTheSheet() {
        interactive = false
        sheetOpen = true
        for (state in listOf(MODAL_OVERLAY, WEBVIEW)) for (meta in escapeModifiers) windowPress(state, meta)
        assertEquals(0, windowKeys + backs + dismissals)
        windowPress(MODAL_OVERLAY)
        assertEquals(1, backs)
        assertEquals(0, dismissals)
    }

    @Test fun escapeFromAnotherDisplayCannotReachPastADialog() {
        interactive = false
        for (sheet in listOf(false, true)) {
            sheetOpen = sheet
            for (meta in escapeModifiers + 0) windowPress(DIALOG, meta, BackAction.DISMISS_TRANSIENT_POPUP)
        }
        assertEquals(0, viewKeys + windowKeys + backs + dismissals)
        // The dialog's own window uses onKeyEvent and still handles Escape itself.
        assertFalse(key(DIALOG, KEYCODE_ESCAPE))
        assertFalse(key(DIALOG, KEYCODE_ESCAPE, ACTION_UP))
    }

    @Test fun otherUnclaimedKeysStillReachTheWindowExceptBehindADialog() {
        assertFalse(windowKey(TEXT_ENTRY, KEYCODE_Z, ACTION_DOWN))
        assertEquals(1, windowKeys)
        assertFalse(windowKey(DIALOG, KEYCODE_Z, ACTION_DOWN))
        assertEquals(1, windowKeys)
        assertEquals(0, viewKeys)
    }

    @Test fun inactiveEditorsLeaveHandheldSystemKeysToAndroid() {
        interactive = false
        for (state in listOf(TEXT_ENTRY, WEBVIEW)) {
            for (code in listOf(KEYCODE_BACK, KEYCODE_VOLUME_UP, KEYCODE_MEDIA_PLAY_PAUSE)) {
                assertFalse(key(state, code, source = InputDevice.SOURCE_GAMEPAD))
                assertFalse(key(state, code, ACTION_UP, source = InputDevice.SOURCE_GAMEPAD))
            }
        }
    }

    @Test fun homeOwnsNavigationWithoutFiringGameShortcuts() {
        interactive = false
        activeRom = false
        input.onShortcut = { error("Unexpected shortcut: $it") }
        input.onTriggerHold = { _, _ -> error("Unexpected trigger hold") }
        for (code in listOf(KEYCODE_DPAD_DOWN, KEYCODE_BUTTON_A, KEYCODE_ENTER, KEYCODE_SPACE, KEYCODE_BUTTON_R2)) {
            assertFalse(key(GAME, code))
            assertEquals(0, input.getCurrentMask())
            assertFalse(key(GAME, code, ACTION_UP))
        }
        assertFalse(router.onMotion(GAME, 1, MotionEvent.ACTION_MOVE, InputDevice.SOURCE_JOYSTICK) {
            error("Home motion reached the game")
        })
        assertTrue(key(GAME, KEYCODE_BUTTON_B))
        activeRom = true
        assertTrue(key(GAME, KEYCODE_BUTTON_R2))
        assertTrue(key(GAME, KEYCODE_BUTTON_R2, ACTION_UP))
        interactive = true
        assertTrue(key(DIALOG, KEYCODE_BUTTON_B, ACTION_UP))
        assertEquals(0, input.getCurrentMask())
    }

    @Test fun companionBackFiresOncePerPressAndOnlyWithoutAGame() {
        interactive = false
        activeRom = false
        for ((count, state) in listOf(GAME, TEXT_ENTRY, WEBVIEW).withIndex()) {
            assertTrue(key(state, KEYCODE_BUTTON_B))
            assertTrue(key(state, KEYCODE_BUTTON_B, repeat = 1))
            assertTrue(key(state, KEYCODE_BUTTON_B, ACTION_UP))
            assertEquals(count + 1, companionBacks)
        }
        // A paused game and a running game both keep B away from the companion.
        activeRom = true
        assertTrue(key(GAME, KEYCODE_BUTTON_B))
        assertTrue(key(GAME, KEYCODE_BUTTON_B, ACTION_UP))
        interactive = true
        assertTrue(key(GAME, KEYCODE_BUTTON_B))
        assertEquals(InputManager.BTN_B, input.getCurrentMask())
        assertTrue(key(GAME, KEYCODE_BUTTON_B, ACTION_UP))
        assertEquals(3, companionBacks)
        assertEquals(0, dismissals)
    }

    @Test fun editorsNeverTrapTheControllerInsideTheCompanion() {
        val keys = listOf(
            KEYCODE_DPAD_UP, KEYCODE_DPAD_DOWN, KEYCODE_DPAD_LEFT, KEYCODE_DPAD_RIGHT,
            KEYCODE_BUTTON_A, KEYCODE_BUTTON_L1, KEYCODE_BUTTON_R1
        )
        fun motionConsumed(state: InputOwnershipState) =
            router.onMotion(state, 1, MotionEvent.ACTION_MOVE, InputDevice.SOURCE_JOYSTICK) {
                error("Companion motion reached the game")
            }
        interactive = false
        for ((rom, sheet, traverses) in listOf(
            Triple(false, false, true), Triple(true, true, true), Triple(true, false, false)
        )) {
            activeRom = rom
            sheetOpen = sheet
            for (state in listOf(TEXT_ENTRY, WEBVIEW)) {
                for (code in keys) {
                    assertEquals("$state $code rom=$rom sheet=$sheet", !traverses,
                        key(state, code, source = InputDevice.SOURCE_GAMEPAD))
                    key(state, code, ACTION_UP, source = InputDevice.SOURCE_GAMEPAD)
                }
                assertEquals(!traverses, motionConsumed(state))
            }
        }
        assertEquals(0, input.getCurrentMask())
    }

    @Test fun lateUpIsScopedToOriginalDeviceEvenAfterRelease() {
        assertTrue(key(GAME, KEYCODE_Z))
        assertFalse(key(TEXT_ENTRY, KEYCODE_Z, ACTION_UP, device = 2))
        assertEquals(InputManager.BTN_A, input.getCurrentMask())
        assertTrue(key(WEBVIEW, KEYCODE_Z, ACTION_UP))
        assertEquals(0, input.getCurrentMask())
        assertTrue(key(GAME, KEYCODE_Z))
        release()
        assertTrue(key(GAME, KEYCODE_Z, repeat = 1))
        assertEquals(0, input.getCurrentMask())
        assertTrue(key(GAME, KEYCODE_Z, device = 2))
        assertTrue(key(DIALOG, KEYCODE_Z, ACTION_UP))
        assertEquals(InputManager.BTN_A, input.getCurrentMask())
        assertTrue(key(MODAL_OVERLAY, KEYCODE_Z, ACTION_UP, device = 2))
        assertEquals(0, input.getCurrentMask())
    }

    @Test fun unplugClearsDirectionalButtonAndTriggerImmediately() {
        val holds = mutableListOf<Boolean>()
        input.onTriggerHold = { _, held -> holds.add(held) }
        assertTrue(key(TEXT_ENTRY, KEYCODE_DPAD_RIGHT, source = InputDevice.SOURCE_GAMEPAD))
        assertTrue(key(GAME, KEYCODE_BUTTON_A))
        assertTrue(key(GAME, KEYCODE_BUTTON_R2))
        router.onInputDeviceRemoved(2)
        assertEquals(0, releases)
        router.onInputDeviceRemoved(1)
        assertEquals(1, releases)
        assertEquals(0, ControllerInputRouter.getPhysicalMask())
        assertEquals(listOf(true, false), holds)
        assertTrue(key(DIALOG, KEYCODE_BUTTON_R2, ACTION_UP))
    }

    @Test fun axisOnlyDeviceAndMouseFiltering() {
        var forwarded = 0
        fun move(state: InputOwnershipState, source: Int = InputDevice.SOURCE_JOYSTICK) =
            router.onMotion(state, 9, MotionEvent.ACTION_MOVE, source) { forwarded++; true }
        assertFalse(move(GAME, InputDevice.SOURCE_MOUSE))
        assertFalse(move(DIALOG))
        assertFalse(move(MODAL_OVERLAY))
        assertTrue(move(GAME))
        assertTrue(move(TEXT_ENTRY))
        assertTrue(move(WEBVIEW))
        interactive = false
        assertTrue(move(WEBVIEW))
        assertTrue(move(GAME))
        assertEquals(3, forwarded)
        router.onInputDeviceRemoved(9)
        assertEquals(1, releases)
    }

    @Test fun delayedFocusCheckPreservesBothHandoffDirections() {
        val focus = DualWindowFocusTracker()
        fun checkFocus() { if (focus.bothUnfocused) release() }
        focus.update(false, true)
        assertTrue(key(GAME, KEYCODE_BUTTON_A))
        for (fromPresentation in listOf(false, true)) {
            focus.update(fromPresentation, false)
            focus.update(!fromPresentation, true)
            checkFocus()
            assertEquals(InputManager.BTN_A, input.getCurrentMask())
        }
        focus.update(false, false)
        checkFocus()
        assertEquals(1, releases)
        assertEquals(0, input.getCurrentMask())
    }
}
