package com.dualdex.companion.ui

import com.dualdex.adaptive.AdaptivePresetPolicy
import com.dualdex.adaptive.ExternalMonitorRole
import com.dualdex.adaptive.UserLayoutOverride
import com.dualdex.emulator.TouchErgonomicsConfig
import com.dualdex.settings.CompanionToggleShortcut
import kotlin.math.roundToInt

object AdaptiveSettingsDisplayModel {
    const val CONTROLLER_SUBTITLE = "Physical controller mapping (gamepads & dual-screen handhelds)"

    val layouts = listOf(
        UserLayoutOverride.AUTO,
        UserLayoutOverride.DOCKED_SPLIT,
        UserLayoutOverride.CREASE_EQUAL_SPLIT,
        UserLayoutOverride.CLAMSHELL_TABLETOP,
        UserLayoutOverride.GAME_FULLSCREEN
    )

    fun layoutLabel(layout: UserLayoutOverride) = AdaptivePresetPolicy.labelFor(layout)

    fun monitorLabel(role: ExternalMonitorRole) = when (role) {
        ExternalMonitorRole.COMPANION -> "Companion"
        ExternalMonitorRole.GAME -> "Game"
    }

    fun shortcutLabel(shortcut: CompanionToggleShortcut) = when (shortcut) {
        CompanionToggleShortcut.L3 -> "L3"
        CompanionToggleShortcut.R3 -> "R3"
        CompanionToggleShortcut.OFF -> "Off"
    }

    val scaleSteps = listOf(0.80f, 0.90f, 1.00f, 1.12f, 1.25f)
    val opacitySteps = listOf(0.25f, 0.40f, 0.55f, 0.72f, 0.90f)

    fun percentLabel(value: Float) = "${(value * 100).roundToInt()}%"
    fun scaleIndex(value: Float) = nearestIndex(scaleSteps, if (value.isNaN()) 1f else value)
    fun opacityIndex(value: Float) = nearestIndex(opacitySteps, if (value.isNaN()) 0.55f else value)

    val deadzoneSteps = listOf(0.10f, 0.15f, 0.20f, 0.28f, 0.38f)
    fun deadzoneIndex(value: Float) = nearestIndex(deadzoneSteps, TouchErgonomicsConfig.clampDeadzone(value))

    /** Diagonal sector widths in degrees; [diagonalLabels] has the matching names. */
    val diagonalSteps = listOf(22.5f, 45f, 60f)
    val diagonalLabels = listOf("Cardinal", "Balanced", "Wide")
    fun diagonalIndex(value: Float) = nearestIndex(diagonalSteps, TouchErgonomicsConfig.clampDiagonalBias(value))

    val offsetSteps = listOf(-24f, -12f, 0f, 12f, 24f)
    fun offsetIndex(value: Float) = nearestIndex(offsetSteps, TouchErgonomicsConfig.clampOffset(value))

    /** Spells the direction out, since a bare sign says nothing about which way a control moves. */
    fun offsetLabel(value: Float, negative: String, positive: String) = when {
        value < 0f -> "$negative ${(-value).roundToInt()}"
        value > 0f -> "$positive ${value.roundToInt()}"
        else -> "0"
    }

    // Compute midpoints from whole percentages so float addition cannot shift a tie.
    private fun nearestIndex(steps: List<Float>, value: Float): Int {
        for (i in 0 until steps.lastIndex) {
            val midpoint = ((steps[i] * 100).roundToInt() + (steps[i + 1] * 100).roundToInt()) / 200f
            if (value < midpoint) return i
        }
        return steps.lastIndex
    }
}
