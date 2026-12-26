package com.dualdex.emulator

import android.view.InputDevice
import android.view.KeyEvent.*
import android.view.MotionEvent
import com.dualdex.adaptive.BackAction
import com.dualdex.companion.CompanionNavigation
import com.dualdex.companion.CompanionTab
import com.dualdex.emulator.InputOwnershipState.*
import com.dualdex.settings.CompanionToggleShortcut
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DesktopShortcutPolicyTest {
    private val ctrl = META_CTRL_ON or META_CTRL_LEFT_ON
    private val shift = META_SHIFT_ON or META_SHIFT_LEFT_ON
    private val alt = META_ALT_ON or META_ALT_LEFT_ON

    @After fun reset() { ControllerInputRouter.reset() }

    private fun context(
        state: InputOwnershipState = GAME, rom: Boolean = true, mayLoad: Boolean = true,
        visible: Boolean = true, back: BackAction = BackAction.SHOW_EXIT_CONFIRM_DIALOG
    ) = DesktopShortcutPolicy.Context(state, rom, mayLoad, visible, back)

    private fun press(
        code: Int, meta: Int = 0, context: DesktopShortcutPolicy.Context = context(),
        action: Int = ACTION_DOWN, repeat: Int = 0, source: Int = InputDevice.SOURCE_KEYBOARD, flags: Int = 0
    ) = DesktopShortcutPolicy.resolve(code, action, repeat, meta, source, flags, context)

    private val bindings = listOf(
        Triple(KEYCODE_F1, 0, DesktopShortcut.TOGGLE_COMPANION),
        Triple(KEYCODE_M, ctrl, DesktopShortcut.TOGGLE_COMPANION),
        Triple(KEYCODE_F5, 0, DesktopShortcut.QUICK_SAVE),
        Triple(KEYCODE_S, ctrl, DesktopShortcut.QUICK_SAVE),
        Triple(KEYCODE_F8, 0, DesktopShortcut.QUICK_LOAD),
        Triple(KEYCODE_L, ctrl, DesktopShortcut.QUICK_LOAD),
        Triple(KEYCODE_TAB, ctrl, DesktopShortcut.NEXT_TAB),
        Triple(KEYCODE_TAB, ctrl or shift, DesktopShortcut.PREVIOUS_TAB),
        Triple(KEYCODE_F11, 0, DesktopShortcut.TOGGLE_FULLSCREEN),
        Triple(KEYCODE_ENTER, alt, DesktopShortcut.TOGGLE_FULLSCREEN)
    )

    @Test fun everyBindingFiresOncePerPhysicalPress() {
        for ((code, meta, expected) in bindings) {
            for (state in listOf(GAME, MODAL_OVERLAY, WEBVIEW)) {
                assertEquals("key $code in $state", expected, press(code, meta, context(state)))
            }
            assertNull("repeat $code", press(code, meta, repeat = 1))
            assertNull("up $code", press(code, meta, action = ACTION_UP))
            assertNull("gamepad $code", press(code, meta, source = InputDevice.SOURCE_GAMEPAD))
            assertNull("soft keyboard $code", press(code, meta, flags = FLAG_SOFT_KEYBOARD))
        }
        // Lock keys are not modifiers.
        assertEquals(DesktopShortcut.QUICK_SAVE, press(KEYCODE_F5, META_NUM_LOCK_ON or META_CAPS_LOCK_ON))
    }

    @Test fun textEntryAndDialogsKeepEveryKey() {
        for ((code, meta, _) in bindings + Triple(KEYCODE_ESCAPE, 0, DesktopShortcut.BACK)) {
            for (state in listOf(TEXT_ENTRY, DIALOG)) for (back in BackAction.values()) {
                assertNull("$state $code $back", press(code, meta, context(state, back = back)))
            }
        }
    }

    @Test fun gameplayKeysAreNeverTaken() {
        val gameplay = listOf(
            KEYCODE_DPAD_UP, KEYCODE_DPAD_DOWN, KEYCODE_DPAD_LEFT, KEYCODE_DPAD_RIGHT, KEYCODE_DPAD_CENTER,
            KEYCODE_Z, KEYCODE_X, KEYCODE_C, KEYCODE_V, KEYCODE_A, KEYCODE_S, KEYCODE_W, KEYCODE_D,
            KEYCODE_ENTER, KEYCODE_SPACE, KEYCODE_TAB, KEYCODE_M, KEYCODE_L,
            KEYCODE_SHIFT_LEFT, KEYCODE_SHIFT_RIGHT, KEYCODE_CTRL_LEFT, KEYCODE_ALT_LEFT
        )
        for (code in gameplay) {
            assertNull("key $code", press(code))
            assertNull("shift+$code", press(code, shift))
        }
    }

    @Test fun modifiersMustMatchExactly() {
        for ((code, meta) in listOf(
            KEYCODE_S to (ctrl or shift), KEYCODE_S to (ctrl or alt), KEYCODE_S to alt,
            KEYCODE_L to (ctrl or META_META_ON), KEYCODE_F8 to ctrl, KEYCODE_F5 to shift,
            KEYCODE_ENTER to ctrl, KEYCODE_ENTER to (ctrl or alt), KEYCODE_TAB to alt, KEYCODE_F11 to META_META_ON
        )) assertNull("key $code meta $meta", press(code, meta))
    }

    @Test fun quickStatesNeedARunningGame() {
        val home = context(rom = false)
        for ((code, meta) in listOf(KEYCODE_F5 to 0, KEYCODE_S to ctrl, KEYCODE_F8 to 0, KEYCODE_L to ctrl)) {
            assertNull(press(code, meta, home))
        }
    }

    @Test fun hardcoreRefusesQuickLoadButNotQuickSave() {
        for (state in listOf(GAME, MODAL_OVERLAY, WEBVIEW)) {
            val hardcore = context(state, mayLoad = false)
            assertEquals(DesktopShortcut.QUICK_LOAD_REFUSED, press(KEYCODE_F8, 0, hardcore))
            assertEquals(DesktopShortcut.QUICK_LOAD_REFUSED, press(KEYCODE_L, ctrl, hardcore))
            assertEquals(DesktopShortcut.QUICK_SAVE, press(KEYCODE_F5, 0, hardcore))
        }
    }

    @Test fun aRefusedQuickLoadStaysRefusedWhenHardcoreEndsBeforeItRuns() {
        val refused = press(KEYCODE_F8, 0, context(mayLoad = false))!!
        for (mayLoadNow in listOf(false, true)) {
            assertNotNull("mayLoadNow=$mayLoadNow", QuickStateShortcut.refusal(refused, mayLoadNow))
        }
        // Terminal refusal and quick save do not re-read live Hardcore policy.
        var policyReads = 0
        assertNotNull(QuickStateShortcut.refusal(refused) { policyReads++; true })
        assertNull(QuickStateShortcut.refusal(DesktopShortcut.QUICK_SAVE) { policyReads++; false })
        assertEquals(0, policyReads)
        // An accepted load still obeys a live policy check.
        assertNotNull(QuickStateShortcut.refusal(DesktopShortcut.QUICK_LOAD) { policyReads++; false })
        assertNull(QuickStateShortcut.refusal(DesktopShortcut.QUICK_LOAD) { policyReads++; true })
        assertEquals(2, policyReads)
    }

    @Test fun tabCyclingNeedsAVisibleCompanion() {
        assertNull(press(KEYCODE_TAB, ctrl, context(visible = false)))
        assertNull(press(KEYCODE_TAB, ctrl or shift, context(visible = false)))

        val tabs = CompanionNavigation.primaryTabs
        assertEquals(tabs, tabs.indices.runningFold(tabs.first()) { tab, _ ->
            CompanionNavigation.adjacentPrimaryTab(tab, 1)
        }.dropLast(1))
        assertEquals(tabs.first(), CompanionNavigation.adjacentPrimaryTab(tabs.last(), 1))
        assertEquals(tabs.last(), CompanionNavigation.adjacentPrimaryTab(tabs.first(), -1))
        // A secondary screen counts as its More parent.
        assertEquals(CompanionTab.MAP, CompanionNavigation.adjacentPrimaryTab(CompanionTab.CALC, -1))
    }

    @Test fun escapeNeverLeavesTheApp() {
        val layers = setOf(
            BackAction.DOCS_WEBVIEW_GO_BACK, BackAction.CLOSE_MODAL_SHEET, BackAction.COMPANION_SECONDARY_BACK
        )
        for (back in BackAction.values()) {
            val expected = DesktopShortcut.BACK.takeIf { back in layers || back == BackAction.DISMISS_TRANSIENT_POPUP }
            for (state in listOf(GAME, MODAL_OVERLAY, WEBVIEW)) {
                assertEquals("$back in $state", expected, press(KEYCODE_ESCAPE, 0, context(state, back = back)))
            }
            for (meta in listOf(ctrl, shift, alt, META_META_ON)) {
                assertNull("$back meta $meta", press(KEYCODE_ESCAPE, meta, context(back = back)))
            }
        }
    }

    private val input = InputManager()
    private val router = InputOwnershipRouter(
        input, { true }, { true }, { false }, { CompanionToggleShortcut.L3 }, {}, {}, {}
    )

    @Test fun aConsumedShortcutNeverReachesTheGame() {
        fun key(action: Int, repeat: Int = 0) =
            router.onKey(GAME, 1, KEYCODE_S, InputDevice.SOURCE_KEYBOARD, action, repeat)
        router.swallowUntilUp(1, KEYCODE_S)
        assertTrue(key(ACTION_DOWN, repeat = 1))
        assertEquals(0, input.getCurrentMask())
        assertTrue(key(ACTION_UP))
        // The next plain press plays normally.
        assertTrue(key(ACTION_DOWN))
        assertEquals(InputManager.BTN_R, input.getCurrentMask())
        assertTrue(key(ACTION_UP))
        assertEquals(0, input.getCurrentMask())
    }

    @Test fun pointerScrollAndHoverPassThroughToViews() {
        val pointers = listOf(
            InputDevice.SOURCE_MOUSE, InputDevice.SOURCE_CLASS_POINTER,
            InputDevice.SOURCE_MOUSE or InputDevice.SOURCE_JOYSTICK, InputDevice.SOURCE_MOUSE or InputDevice.SOURCE_GAMEPAD
        )
        val actions = listOf(
            MotionEvent.ACTION_SCROLL, MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE,
            MotionEvent.ACTION_HOVER_EXIT, MotionEvent.ACTION_MOVE
        )
        for (state in InputOwnershipState.values()) for (source in pointers) for (action in actions) {
            assertFalse("$state source $source action $action", router.onMotion(state, 1, action, source) {
                error("Pointer motion reached the game")
            })
        }
        assertTrue(router.onMotion(GAME, 1, MotionEvent.ACTION_MOVE, InputDevice.SOURCE_JOYSTICK) { true })
    }
}
