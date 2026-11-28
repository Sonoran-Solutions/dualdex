package com.dualdex.emulator

import android.view.KeyEvent
import com.dualdex.settings.ControllerMappingSummary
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

        // Settings summary matches real bindings and advertises no phantom Turbo/Menu shortcut on X/Y
        val rows = ControllerMappingSummary.rows(TriggerShortcutMode.QUICK_SAVE_LOAD, swapAB = false)
        val byControl = rows.associate { it.control to it.action }
        assertTrue(byControl[ControllerMappingSummary.CONTROL_XY]!!.contains("Unassigned", ignoreCase = true))
        assertFalse(byControl[ControllerMappingSummary.CONTROL_XY]!!.contains("Turbo", ignoreCase = true))
        assertFalse(byControl[ControllerMappingSummary.CONTROL_XY]!!.contains("Menu", ignoreCase = true))
        assertEquals("Quick Save (L2) / Quick Load (R2)", byControl[ControllerMappingSummary.CONTROL_L2_R2])
        assertTrue(byControl[ControllerMappingSummary.CONTROL_SELECT_R1]!!.contains("Fast-forward", ignoreCase = true))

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
}
