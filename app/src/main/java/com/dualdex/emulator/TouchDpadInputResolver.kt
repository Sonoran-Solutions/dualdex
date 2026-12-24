package com.dualdex.emulator

import com.dualdex.emulator.InputManager.Companion.BTN_DOWN
import com.dualdex.emulator.InputManager.Companion.BTN_LEFT
import com.dualdex.emulator.InputManager.Companion.BTN_RIGHT
import com.dualdex.emulator.InputManager.Companion.BTN_UP
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Pure touch-to-D-pad mapping. (dx, dy) is the touch relative to the pad centre in screen
 * coordinates, so +dy is down. Opposite directions are never pressed together.
 */
object TouchDpadInputResolver {
    /** The held directions, or 0 inside the dead zone and beyond [TouchControlsLayoutEngine.DPAD_SLOP]. */
    fun resolve(
        dx: Float,
        dy: Float,
        radius: Float,
        deadzoneFraction: Float = TouchErgonomicsConfig.DEFAULT_DEADZONE,
        diagonalBiasDegrees: Float = TouchErgonomicsConfig.DEFAULT_DIAGONAL_BIAS
    ): Int = if (hypot(dx, dy) > radius * TouchControlsLayoutEngine.DPAD_SLOP) 0
        else steer(dx, dy, radius, deadzoneFraction, diagonalBiasDegrees)

    /**
     * [resolve] without the outer bound, for a pointer that went down on the pad and still owns it:
     * a thumb that drifts past the slop ring keeps steering.
     */
    fun steer(
        dx: Float,
        dy: Float,
        radius: Float,
        deadzoneFraction: Float = TouchErgonomicsConfig.DEFAULT_DEADZONE,
        diagonalBiasDegrees: Float = TouchErgonomicsConfig.DEFAULT_DIAGONAL_BIAS
    ): Int {
        if (!dx.isFinite() || !dy.isFinite() || !radius.isFinite() || radius <= 0f) return 0
        if (hypot(dx, dy) < radius * TouchErgonomicsConfig.clampDeadzone(deadzoneFraction)) return 0

        val horizontal = if (dx > 0f) BTN_RIGHT else BTN_LEFT
        val vertical = if (dy > 0f) BTN_DOWN else BTN_UP
        // Folding the angle into one 0..45 degree octant makes all eight exactly symmetric.
        val x = abs(dx).toDouble()
        val y = abs(dy).toDouble()
        val fromCardinal = Math.toDegrees(atan2(min(x, y), max(x, y)))
        val diagonalStart = 45.0 - TouchErgonomicsConfig.clampDiagonalBias(diagonalBiasDegrees) / 2.0
        return when {
            fromCardinal >= diagonalStart -> horizontal or vertical
            x > y -> horizontal
            else -> vertical
        }
    }

    /** [mask] with any pair of opposite directions released; every other bit is kept. */
    fun withoutOpposites(mask: Int): Int {
        var bits = mask
        for (pair in intArrayOf(BTN_UP or BTN_DOWN, BTN_LEFT or BTN_RIGHT)) {
            if (bits and pair == pair) bits = bits and pair.inv()
        }
        return bits
    }
}
