package com.dualdex.settings

import com.dualdex.emulator.InputManager

/**
 * Pure JVM summary of physical controller bindings and app-level shortcuts for Settings UI.
 *
 * Kept strictly aligned with [InputManager] and `MainActivity` runtime handlers so the
 * Settings Controls card never advertises phantom shortcuts or omits implemented ones.
 */
object ControllerMappingSummary {

    data class MappingRow(
        val control: String,
        val action: String
    )

    const val CONTROL_DPAD = "D-Pad / Left Stick"
    const val CONTROL_AB = "Button A / B"
    const val CONTROL_XY = "Button X / Y"
    const val CONTROL_L1_R1 = "L1 / R1"
    const val CONTROL_L2_R2 = "L2 / R2"
    const val CONTROL_START_SELECT = "Start / Select"
    const val CONTROL_SELECT_R1 = "Select + R1"

    fun abMappingText(swapAB: Boolean): String = if (swapAB) {
        "Swapped (B: Confirm / A: Cancel or Run)"
    } else {
        "Standard (A: Confirm / B: Cancel or Run)"
    }

    fun triggerMappingText(mode: TriggerShortcutMode): String = when (mode) {
        TriggerShortcutMode.QUICK_SAVE_LOAD -> "Quick Save (L2) / Quick Load (R2)"
        TriggerShortcutMode.FAST_FORWARD -> "Speed Down (L2) / Speed Up (R2)"
        TriggerShortcutMode.HOLD_SPEED -> "Hold: Slow-mo 0.5x (L2) / Fast-forward 4x (R2)"
        TriggerShortcutMode.DISABLED -> "Disabled (no action)"
    }

    fun rows(
        triggerShortcutMode: TriggerShortcutMode,
        swapAB: Boolean = false
    ): List<MappingRow> = listOf(
        MappingRow(CONTROL_DPAD, "GBA Directional Movement"),
        MappingRow(CONTROL_AB, abMappingText(swapAB)),
        MappingRow(CONTROL_XY, "Turbo A (X) / Turbo B (Y) (mGBA core)"),
        MappingRow(CONTROL_L1_R1, "GBA Left / Right Triggers"),
        MappingRow(CONTROL_L2_R2, triggerMappingText(triggerShortcutMode)),
        MappingRow(CONTROL_START_SELECT, "GBA Start / Select Buttons"),
        MappingRow(CONTROL_SELECT_R1, fastForwardChordAction())
    )

    private fun fastForwardChordAction(): String {
        val ffChord = InputManager.DEFAULT_CHORDS.firstOrNull {
            it.id == InputManager.CHORD_TOGGLE_FAST_FORWARD
        }
        val expectedMask = InputManager.BTN_SELECT or InputManager.BTN_R
        return if (ffChord?.mask == expectedMask) {
            "Toggle Fast-forward (fixed chord, 1x / last step; completing button Select or R1 is withheld from game)"
        } else {
            "Unbound"
        }
    }
}
