package com.dualdex.emulator

import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import com.dualdex.settings.ControllerMappingSummary
import com.dualdex.settings.HoldSpeedState
import com.dualdex.settings.SettingsManager
import com.dualdex.settings.TriggerShortcutMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InputManagerShortcutTest {
    private fun manager(log: MutableList<InputManager.Trigger>) =
        InputManager().apply { onShortcut = { log += it }; nanoClock = { t += 1_000_000_000L; t } }
    private var t = 0L

    @Test
    fun l2R2KeysFireOnceAndAreConsumed() {
        val log = mutableListOf<InputManager.Trigger>()
        val m = manager(log)
        assertTrue(m.onKeyDown(KeyEvent.KEYCODE_BUTTON_L2))
        assertTrue(m.onKeyDown(KeyEvent.KEYCODE_BUTTON_L2, repeatCount = 3))
        assertTrue(m.onKeyUp(KeyEvent.KEYCODE_BUTTON_L2))
        assertTrue(m.onKeyDown(KeyEvent.KEYCODE_BUTTON_R2))
        assertEquals(listOf(InputManager.Trigger.L2, InputManager.Trigger.R2), log)
        assertEquals(0, m.getCurrentMask())
    }

    @Test
    fun analogTriggersFireOncePerPress() {
        val log = mutableListOf<InputManager.Trigger>()
        val m = manager(log)
        m.onTriggerAxes(0.8f, 0f); m.onTriggerAxes(1f, 0f); m.onTriggerAxes(0.5f, 0f)
        m.onTriggerAxes(0f, 0f); m.onTriggerAxes(0.9f, 0f)
        m.onTriggerAxes(0f, 0.9f)
        assertEquals(
            listOf(InputManager.Trigger.L2, InputManager.Trigger.L2, InputManager.Trigger.R2),
            log
        )
    }

    @Test
    fun keyAndAxisFromOnePressFireOnce() {
        val log = mutableListOf<InputManager.Trigger>()
        var now = 0L
        val m = InputManager().apply { onShortcut = { log += it }; nanoClock = { now } }
        m.onKeyDown(KeyEvent.KEYCODE_BUTTON_R2)
        now += 20_000_000L          // axis crosses ~20 ms later for the same press
        m.onTriggerAxes(0f, 0.9f)
        assertEquals(listOf(InputManager.Trigger.R2), log)
        now += 400_000_000L         // a genuinely new press after the cooldown
        m.onTriggerAxes(0f, 0f); m.onKeyUp(KeyEvent.KEYCODE_BUTTON_R2)
        m.onKeyDown(KeyEvent.KEYCODE_BUTTON_R2)
        assertEquals(2, log.size)
    }

    @Test
    fun lightPressBelowThresholdDoesNotFire() {
        val log = mutableListOf<InputManager.Trigger>()
        val m = manager(log)
        m.onTriggerAxes(0.5f, 0.6f)
        assertEquals(emptyList<InputManager.Trigger>(), log)
    }

    @Test
    fun releaseAllInputsClearsButtonsChordsTouchAndTriggerHolds() {
        val shortcuts = mutableListOf<InputManager.Trigger>()
        val holds = mutableListOf<Pair<InputManager.Trigger, Boolean>>()
        val chords = mutableListOf<String>()
        var inReleaseCallback = false
        val m = manager(shortcuts)
        m.onTriggerHold = { tr, held ->
            holds += tr to held
            if (inReleaseCallback) {
                // State-first: everything is already released when external callbacks run.
                assertEquals(0, m.getCurrentMask())
                assertEquals(0, m.touchMask)
                assertEquals(0, ControllerInputRouter.getPhysicalMask())
            }
        }
        m.onChord = { chords += it.id }
        try {
            m.onKeyDown(KeyEvent.KEYCODE_BUTTON_A)
            m.onKeyDown(KeyEvent.KEYCODE_DPAD_LEFT)
            m.onKeyDown(KeyEvent.KEYCODE_BUTTON_SELECT)
            m.onKeyDown(KeyEvent.KEYCODE_BUTTON_R1) // completes SELECT+R1; R1 withheld
            assertEquals(listOf(InputManager.CHORD_TOGGLE_FAST_FORWARD), chords)
            m.touchMask = InputManager.BTN_B
            m.onTriggerAxes(0.9f, 0f)                   // analog L2 held
            m.onKeyDown(KeyEvent.KEYCODE_BUTTON_R2)     // digital R2 held
            assertEquals(listOf(InputManager.Trigger.L2, InputManager.Trigger.R2), shortcuts)
            assertTrue(ControllerInputRouter.getPhysicalMask() != 0)
            holds.clear()

            inReleaseCallback = true
            m.releaseAllInputs()
            inReleaseCallback = false

            assertEquals(0, m.getCurrentMask())
            assertEquals(0, m.touchMask)
            assertEquals(0, ControllerInputRouter.getPhysicalMask())
            assertEquals(
                listOf(InputManager.Trigger.L2 to false, InputManager.Trigger.R2 to false),
                holds
            )
            assertEquals("release must not synthesize presses", 2, shortcuts.size)

            // Stale releases after the reset are no-ops; nothing re-fires or re-holds.
            holds.clear()
            m.onKeyUp(KeyEvent.KEYCODE_BUTTON_R2)
            m.onKeyUp(KeyEvent.KEYCODE_BUTTON_R1)
            m.onTriggerAxes(0f, 0f)
            assertTrue(holds.isEmpty())
            assertEquals(0, m.getCurrentMask())

            // A second release with nothing held fires no callbacks and stays at 0.
            m.releaseAllInputs()
            assertTrue(holds.isEmpty())
            assertEquals(0, ControllerInputRouter.getPhysicalMask())

            // Fresh input works normally afterwards.
            m.onKeyDown(KeyEvent.KEYCODE_BUTTON_START)
            assertEquals(InputManager.BTN_START, m.getCurrentMask())
        } finally {
            ControllerInputRouter.reset()
        }
    }

    @Test
    fun keyRepeatsAfterReleaseAreConsumedWithoutRepressing() {
        val shortcuts = mutableListOf<InputManager.Trigger>()
        val holds = mutableListOf<Pair<InputManager.Trigger, Boolean>>()
        val chords = mutableListOf<String>()
        val m = manager(shortcuts).apply {
            onTriggerHold = { tr, held -> holds += tr to held }
            onChord = { chords += it.id }
        }
        try {
            m.onKeyDown(KeyEvent.KEYCODE_BUTTON_A)
            m.onKeyDown(KeyEvent.KEYCODE_BUTTON_SELECT)
            m.onKeyDown(KeyEvent.KEYCODE_BUTTON_L2)
            m.releaseAllInputs()
            shortcuts.clear(); holds.clear(); chords.clear()

            for (key in intArrayOf(
                KeyEvent.KEYCODE_BUTTON_A,
                KeyEvent.KEYCODE_BUTTON_B,
                KeyEvent.KEYCODE_DPAD_LEFT,
                KeyEvent.KEYCODE_BUTTON_SELECT,
                KeyEvent.KEYCODE_BUTTON_R1,
                KeyEvent.KEYCODE_BUTTON_L2,
                KeyEvent.KEYCODE_BUTTON_R2
            )) {
                assertTrue("repeat of $key consumed", m.onKeyDown(key, repeatCount = 1))
            }
            assertEquals(0, m.getCurrentMask())
            assertEquals(0, ControllerInputRouter.getPhysicalMask())
            assertTrue(chords.isEmpty())
            assertTrue(shortcuts.isEmpty())
            assertFalse(holds.any { it.second })
        } finally {
            ControllerInputRouter.reset()
        }
    }

    @Test
    fun genericMotionAcceptsOnlyJoystickOrGamepadMoves() {
        val move = MotionEvent.ACTION_MOVE
        assertTrue(InputManager.isGamepadMotion(move, InputDevice.SOURCE_JOYSTICK))
        assertTrue(InputManager.isGamepadMotion(move, InputDevice.SOURCE_GAMEPAD))
        assertTrue(InputManager.isGamepadMotion(move, InputDevice.SOURCE_JOYSTICK or InputDevice.SOURCE_GAMEPAD))

        // Pointer and button-class sources share class bits with joystick/gamepad but are not them.
        for (source in intArrayOf(
            InputDevice.SOURCE_MOUSE,
            InputDevice.SOURCE_STYLUS,
            InputDevice.SOURCE_TOUCHSCREEN,
            InputDevice.SOURCE_TOUCHPAD,
            InputDevice.SOURCE_KEYBOARD,
            InputDevice.SOURCE_DPAD,
            0
        )) {
            assertFalse("source 0x${source.toString(16)}", InputManager.isGamepadMotion(move, source))
        }

        for (action in intArrayOf(
            MotionEvent.ACTION_DOWN,
            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_HOVER_MOVE,
            MotionEvent.ACTION_SCROLL
        )) {
            assertFalse("action $action", InputManager.isGamepadMotion(action, InputDevice.SOURCE_JOYSTICK))
            assertFalse("action $action", InputManager.isGamepadMotion(action, InputDevice.SOURCE_GAMEPAD))
        }

        assertTrue(InputManager.isExactSource(InputDevice.SOURCE_GAMEPAD, InputDevice.SOURCE_GAMEPAD))
        assertFalse(InputManager.isExactSource(InputDevice.SOURCE_KEYBOARD, InputDevice.SOURCE_GAMEPAD))
        assertFalse(InputManager.isExactSource(InputDevice.SOURCE_GAMEPAD, 0))
    }

    @Test
    fun controllerMappingSummaryMatchesActualInputManagerBindingsAndChords() {
        try {
            val m = InputManager()
            val firedChords = mutableListOf<String>()
            m.onChord = { firedChords += it.id }

            // X and Y map strictly to BTN_X / BTN_Y with no shortcut or chord side-effects
            assertTrue(m.onKeyDown(KeyEvent.KEYCODE_BUTTON_X))
            assertEquals(InputManager.BTN_X, m.getCurrentMask())
            assertTrue(m.onKeyUp(KeyEvent.KEYCODE_BUTTON_X))
            assertTrue(m.onKeyDown(KeyEvent.KEYCODE_BUTTON_Y))
            assertEquals(InputManager.BTN_Y, m.getCurrentMask())
            assertTrue(m.onKeyUp(KeyEvent.KEYCODE_BUTTON_Y))
            assertTrue(firedChords.isEmpty())

            // Select + R1 triggers CHORD_TOGGLE_FAST_FORWARD and withholds completing R1 from GBA
            assertTrue(m.onKeyDown(KeyEvent.KEYCODE_BUTTON_SELECT))
            assertEquals(InputManager.BTN_SELECT, m.getCurrentMask())
            assertTrue(m.onKeyDown(KeyEvent.KEYCODE_BUTTON_R1))
            assertEquals(listOf(InputManager.CHORD_TOGGLE_FAST_FORWARD), firedChords)
            assertEquals(InputManager.BTN_SELECT, m.getCurrentMask())
            assertTrue(m.onKeyUp(KeyEvent.KEYCODE_BUTTON_R1))
            assertTrue(m.onKeyUp(KeyEvent.KEYCODE_BUTTON_SELECT))
        } finally {
            ControllerInputRouter.reset()
        }

        // Settings summary matches real bindings: X/Y are Turbo A / Turbo B in mGBA core (not Unassigned or Menu)
        val rows = ControllerMappingSummary.rows(TriggerShortcutMode.QUICK_SAVE_LOAD, swapAB = false)
        val byControl = rows.associate { it.control to it.action }
        val xyDesc = byControl[ControllerMappingSummary.CONTROL_XY]!!
        assertTrue(xyDesc.contains("Turbo A", ignoreCase = true))
        assertTrue(xyDesc.contains("Turbo B", ignoreCase = true))
        assertTrue(xyDesc.contains("mGBA", ignoreCase = true))
        assertFalse(xyDesc.contains("Unassigned", ignoreCase = true))
        assertFalse(xyDesc.contains("Menu", ignoreCase = true))
        assertEquals("Quick Save (L2) / Quick Load (R2)", byControl[ControllerMappingSummary.CONTROL_L2_R2])
        val selectR1Desc = byControl[ControllerMappingSummary.CONTROL_SELECT_R1]!!
        assertTrue(selectR1Desc.contains("Fast-forward", ignoreCase = true))
        assertTrue(selectR1Desc.contains("fixed chord", ignoreCase = true))
        assertTrue(selectR1Desc.contains("withheld", ignoreCase = true))
        assertTrue(selectR1Desc.contains("Select", ignoreCase = false))
        assertTrue(selectR1Desc.contains("R1", ignoreCase = false))

        // Every TriggerShortcutMode produces an accurate description
        for (mode in TriggerShortcutMode.values()) {
            val modeRows = ControllerMappingSummary.rows(mode, swapAB = true).associate { it.control to it.action }
            assertTrue(modeRows[ControllerMappingSummary.CONTROL_AB]!!.contains("Swapped"))
            when (mode) {
                TriggerShortcutMode.QUICK_SAVE_LOAD -> assertTrue(modeRows[ControllerMappingSummary.CONTROL_L2_R2]!!.contains("Quick Save"))
                TriggerShortcutMode.FAST_FORWARD -> assertTrue(modeRows[ControllerMappingSummary.CONTROL_L2_R2]!!.contains("Speed Down"))
                TriggerShortcutMode.HOLD_SPEED -> {
                    val desc = modeRows[ControllerMappingSummary.CONTROL_L2_R2]!!
                    assertTrue(desc.contains("0.5x") && desc.contains("4x"))
                }
                TriggerShortcutMode.DISABLED -> assertTrue(modeRows[ControllerMappingSummary.CONTROL_L2_R2]!!.contains("Disabled"))
            }
        }
    }

    @Test
    fun holdSpeedState_handlesDualL2R2PressAndReleaseDeterministically() {
        val state = HoldSpeedState()
        assertEquals(0f, state.effectiveSpeed())

        // Hold L2 -> slow-mo, release L2 -> 1x (0f)
        assertEquals(SettingsManager.HOLD_SLOW_SPEED, state.onTriggerHold(InputManager.Trigger.L2, true))
        assertEquals(0f, state.onTriggerHold(InputManager.Trigger.L2, false))

        // Hold L2, then hold R2 (most recent wins -> fast), release R2 while L2 still held -> restores slow-mo
        assertEquals(SettingsManager.HOLD_SLOW_SPEED, state.onTriggerHold(InputManager.Trigger.L2, true))
        assertEquals(SettingsManager.HOLD_FAST_SPEED, state.onTriggerHold(InputManager.Trigger.R2, true))
        assertEquals(SettingsManager.HOLD_SLOW_SPEED, state.onTriggerHold(InputManager.Trigger.R2, false))
        assertEquals(0f, state.onTriggerHold(InputManager.Trigger.L2, false))

        // Hold R2, then hold L2 (most recent wins -> slow), release L2 while R2 still held -> restores fast
        assertEquals(SettingsManager.HOLD_FAST_SPEED, state.onTriggerHold(InputManager.Trigger.R2, true))
        assertEquals(SettingsManager.HOLD_SLOW_SPEED, state.onTriggerHold(InputManager.Trigger.L2, true))
        assertEquals(SettingsManager.HOLD_FAST_SPEED, state.onTriggerHold(InputManager.Trigger.L2, false))
        assertEquals(0f, state.onTriggerHold(InputManager.Trigger.R2, false))

        // Hold L2, then hold R2, release L2 first -> stays fast until R2 released
        assertEquals(SettingsManager.HOLD_SLOW_SPEED, state.onTriggerHold(InputManager.Trigger.L2, true))
        assertEquals(SettingsManager.HOLD_FAST_SPEED, state.onTriggerHold(InputManager.Trigger.R2, true))
        assertEquals(SettingsManager.HOLD_FAST_SPEED, state.onTriggerHold(InputManager.Trigger.L2, false))
        assertEquals(0f, state.onTriggerHold(InputManager.Trigger.R2, false))
    }
}
