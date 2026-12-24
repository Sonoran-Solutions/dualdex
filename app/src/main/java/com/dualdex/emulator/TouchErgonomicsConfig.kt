package com.dualdex.emulator

import android.view.HapticFeedbackConstants

/** Where the on-screen controls sit. A preset that cannot fit falls back; see [TouchControlsGeometry.effectivePreset]. */
enum class TouchLayoutPreset(val label: String) {
    STANDARD("Standard"),
    COMPACT("Compact"),
    LEFT_HANDED("Left-Handed"),
    ONE_HANDED_RIGHT("One-Handed Right"),
    ONE_HANDED_LEFT("One-Handed Left");

    /** Laid out in a horizontally reflected container, then reflected back. */
    val isMirrored get() = this == LEFT_HANDED || this == ONE_HANDED_LEFT

    val isOneHanded get() = this == ONE_HANDED_RIGHT || this == ONE_HANDED_LEFT
}

/** [feedbackConstant] is the `View.performHapticFeedback` effect, or null for silence. */
enum class TouchHapticStrength(val label: String, val feedbackConstant: Int?) {
    OFF("Off", null),
    SUBTLE("Subtle", HapticFeedbackConstants.CLOCK_TICK),
    NORMAL("Normal", HapticFeedbackConstants.VIRTUAL_KEY),
    STRONG("Strong", HapticFeedbackConstants.LONG_PRESS)
}

/**
 * User calibration for the touch controls. Consumers call [sanitized], so an out-of-range or
 * non-finite value can never reach the geometry or the D-pad.
 */
data class TouchErgonomicsConfig(
    val preset: TouchLayoutPreset = TouchLayoutPreset.STANDARD,
    /** Dead centre of the D-pad, as a fraction of its radius. */
    val dpadDeadzoneFraction: Float = DEFAULT_DEADZONE,
    /** Width of each diagonal sector: 45 splits the pad evenly, lower favours the cardinals. */
    val diagonalBiasDegrees: Float = DEFAULT_DIAGONAL_BIAS,
    /** Fine offsets in screen space for every preset: +x is right, +y is down. */
    val dpadOffsetXDp: Float = 0f,
    val dpadOffsetYDp: Float = 0f,
    val faceOffsetXDp: Float = 0f,
    val faceOffsetYDp: Float = 0f,
    val hapticStrength: TouchHapticStrength = TouchHapticStrength.NORMAL,
    /** Mirrored presets also swap L and R; false keeps L on the left and R on the right. */
    val swapShouldersWithMirror: Boolean = true
) {
    fun sanitized() = copy(
        dpadDeadzoneFraction = clampDeadzone(dpadDeadzoneFraction),
        diagonalBiasDegrees = clampDiagonalBias(diagonalBiasDegrees),
        dpadOffsetXDp = clampOffset(dpadOffsetXDp),
        dpadOffsetYDp = clampOffset(dpadOffsetYDp),
        faceOffsetXDp = clampOffset(faceOffsetXDp),
        faceOffsetYDp = clampOffset(faceOffsetYDp)
    )

    companion object {
        const val MIN_DEADZONE = 0.10f
        const val MAX_DEADZONE = 0.38f
        const val DEFAULT_DEADZONE = 0.20f
        const val MIN_DIAGONAL_BIAS = 22.5f
        const val MAX_DIAGONAL_BIAS = 60f
        const val DEFAULT_DIAGONAL_BIAS = 45f
        const val MAX_OFFSET_DP = 24f

        fun clampDeadzone(value: Float) =
            if (value.isFinite()) value.coerceIn(MIN_DEADZONE, MAX_DEADZONE) else DEFAULT_DEADZONE

        fun clampDiagonalBias(value: Float) =
            if (value.isFinite()) value.coerceIn(MIN_DIAGONAL_BIAS, MAX_DIAGONAL_BIAS) else DEFAULT_DIAGONAL_BIAS

        fun clampOffset(value: Float) =
            if (value.isFinite()) value.coerceIn(-MAX_OFFSET_DP, MAX_OFFSET_DP) else 0f
    }
}
