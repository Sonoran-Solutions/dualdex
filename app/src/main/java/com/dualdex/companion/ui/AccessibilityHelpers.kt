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
 * Paces spoken progress: identical text is dropped, bursts are spaced by [minIntervalMs], and only
 * the latest text of a burst survives. Pure; [LiveAnnouncer] supplies the clock.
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

/**
 * Decides what a changing label shows and what TalkBack says about it. The visible text always
 * follows at once; only speech is paced. An important outcome (refusal, error, result) is spoken
 * immediately, so nothing that arrives later can cancel it; progress text is coalesced.
 *
 * Free of Android types: [LiveText] supplies the clock, the scheduler and the view.
 */
class LiveAnnouncer(
    minIntervalMs: Long,
    private val nowMs: () -> Long,
    private val schedule: (Runnable, Long) -> Unit,
    private val unschedule: (Runnable) -> Unit,
    private val isShown: () -> Boolean,
    private val show: (String) -> Unit,
    private val speak: (String) -> Unit
) {
    private val gate = LiveTextGate(minIntervalMs)
    private var displayed: String? = null
    private var pending: String? = null
    private val publish = Runnable {
        val text = pending
        pending = null
        if (text != null && isShown()) say(text)
    }

    fun set(text: String, important: Boolean = false) {
        val repeated = text == displayed
        if (!repeated) {
            displayed = text
            show(text)
        }
        if (!isShown()) return cancelPending() // Nobody is looking at it, so nobody hears about it.
        if (repeated && !(important && pending != null)) return
        cancelPending()
        val delay = if (important) 0L else gate.offer(text, nowMs()) ?: return
        if (delay == 0L) {
            say(text)
        } else {
            pending = text
            schedule(publish, delay)
        }
    }

    /** The text left the screen; saying the same thing again later is news again. */
    fun clear() {
        cancelPending()
        displayed = null
        gate.reset()
    }

    /** The view is gone: drop unspoken progress. */
    fun cancelPending() {
        if (pending == null) return
        pending = null
        unschedule(publish)
    }

    private fun say(text: String) {
        gate.published(text, nowMs())
        speak(text)
    }
}

/**
 * A TextView whose changes TalkBack hears through a [LiveAnnouncer]. It is deliberately not a live
 * region: that would speak every visible change and undo the pacing. Show the view before [set].
 */
class LiveText(view: TextView, minIntervalMs: Long = 500L) {
    private val announcer = LiveAnnouncer(
        minIntervalMs,
        nowMs = SystemClock::uptimeMillis,
        schedule = { task, delay -> view.postDelayed(task, delay) },
        unschedule = { task -> view.removeCallbacks(task) },
        isShown = view::isShown,
        show = { text -> view.text = text },
        speak = view::announceForAccessibility
    )

    init {
        view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) = announcer.cancelPending()
        })
    }

    /** [important]: an outcome the user must hear, as opposed to progress the next update replaces. */
    fun set(text: String, important: Boolean = false) = announcer.set(text, important)

    fun clear() = announcer.clear()
}
