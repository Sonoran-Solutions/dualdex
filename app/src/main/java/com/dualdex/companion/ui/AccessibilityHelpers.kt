package com.dualdex.companion.ui

import android.os.SystemClock
import android.view.View
import android.widget.TextView

/** Spoken descriptions and the few view attributes every companion control must share. */
object AccessibilityHelpers {
    const val MIN_TOUCH_TARGET_DP = DualDexTheme.Spacing.touchTarget

    fun ensureMinTouchTarget(view: View, minDp: Int = MIN_TOUCH_TARGET_DP) {
        val min = view.context.dp(minDp)
        if (view.minimumHeight < min) view.minimumHeight = min
        if (view.minimumWidth < min) view.minimumWidth = min
        // TextView keeps its own minimums and ignores View's when they are smaller.
        if (view is TextView) {
            if (view.minHeight < min) view.minHeight = min
            if (view.minWidth < min) view.minWidth = min
        }
    }

    /**
     * Makes a hand-built clickable view equal to the [DualDexComponents] factories: named for
     * TalkBack, at least 48 dp, reachable by D-pad and visibly ringed when focused.
     */
    fun makeControl(view: View, description: CharSequence) {
        view.contentDescription = description
        view.isFocusable = true
        view.isFocusableInTouchMode = false
        ensureMinTouchTarget(view)
        DualDexComponents.applyFocusRing(view)
    }

    /** Whole percent, never 0 for a survivor and never 100 unless full. */
    fun hpPercent(current: Int, maximum: Int): Int = when {
        maximum <= 0 || current <= 0 -> 0
        else -> (current.toLong() * 100 / maximum).toInt().coerceIn(1, 100)
    }

    /** "HP 84 of 120, 70 percent". */
    fun hpDescription(current: Int, maximum: Int): String =
        if (maximum <= 0) "HP unavailable"
        else "HP ${current.coerceAtLeast(0)} of $maximum, ${hpPercent(current, maximum)} percent"

    /** "Status: Paralyzed" from a badge code (PAR) as used by [PixelStatusPalette]. */
    fun statusDescription(code: String): String = "Status: ${PixelStatusPalette.forLabel(code).fullName}"

    /** "4 times damage, Weak". Symbols such as "¼×" are read inconsistently by speech engines. */
    fun effectivenessDescription(multiplier: Double): String {
        val spoken = when (SemanticBadges.effectiveness(multiplier).symbol) {
            "0×" -> "No damage"
            "¼×" -> "One quarter damage"
            "½×" -> "Half damage"
            "1×" -> "Normal damage"
            "2×" -> "2 times damage"
            else -> "4 times damage"
        }
        return "$spoken, ${SemanticBadges.effectiveness(multiplier).label}"
    }
}

/**
 * Paces a polite live region: identical text is dropped, bursts are spaced by [minIntervalMs], and
 * only the latest text of a burst survives. Pure; [LiveText] supplies the clock and the view.
 */
class LiveTextGate(private val minIntervalMs: Long) {
    private var lastText: String? = null
    private var lastAt: Long? = null

    /** Null: nothing new to say. 0: publish now. Otherwise publish the latest text after that delay. */
    fun offer(text: String, nowMs: Long): Long? {
        if (text == lastText) return null
        val elapsed = lastAt?.let { nowMs - it } ?: return 0L
        return (minIntervalMs - elapsed).coerceAtLeast(0L)
    }

    fun published(text: String, nowMs: Long) {
        lastText = text
        lastAt = nowMs
    }

    fun reset() {
        lastText = null
        lastAt = null
    }
}

/** A TextView that TalkBack announces politely and never more often than [minIntervalMs]. */
class LiveText(private val view: TextView, minIntervalMs: Long = 500L) {
    private val gate = LiveTextGate(minIntervalMs)
    private var pending: String? = null
    private val publish = Runnable { pending?.let(::write) }

    init {
        view.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }

    fun set(text: String) {
        view.removeCallbacks(publish)
        pending = null
        val delay = gate.offer(text, SystemClock.uptimeMillis()) ?: return
        if (delay == 0L) {
            write(text)
        } else {
            pending = text
            view.postDelayed(publish, delay)
        }
    }

    /** The text left the screen; saying the same thing again later is news again. */
    fun clear() {
        view.removeCallbacks(publish)
        pending = null
        gate.reset()
    }

    private fun write(text: String) {
        pending = null
        gate.published(text, SystemClock.uptimeMillis())
        view.text = text
    }
}
