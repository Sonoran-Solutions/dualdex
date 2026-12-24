package com.dualdex.emulator

import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import kotlin.math.abs

class InputManager {

    enum class Trigger { L2, R2 }

    /** Invoked once per physical L2 / R2 press; those keys are consumed and never reach the core. */
    @Volatile
    var onShortcut: ((Trigger) -> Unit)? = null

    /** Invoked on every L2/R2 hold-state change (key or analog axis, merged), for hold-to-speed. */
    @Volatile
    var onTriggerHold: ((Trigger, Boolean) -> Unit)? = null

    /** Invoked when a hotkey chord completes (see [ChordMatcher]). */
    @Volatile
    var onChord: ((ChordMatcher.Chord) -> Unit)? = null

    /** Swap physical A/B keycodes (AYN / Retroid report Xbox positions for Nintendo labels). */
    @Volatile
    var swapAB = false

    /** Buttons held on the on-screen touch overlay; OR-ed with physical input. */
    @Volatile
    var touchMask = 0
        set(value) { field = value; publish() }

    /** Auto-fire for [touchMask] only. [ControllerInputRouter] times the pulses and enforces Hardcore. */
    @Volatile
    var touchTurbo = TurboConfig()
        set(value) {
            if (field == value) return
            field = value
            if (touchMask != 0) publish()
        }

    private val chords = ChordMatcher(DEFAULT_CHORDS)

    /** Enable or disable the `Select + L1` rewind chord without withholding L1 when disabled. */
    @Volatile
    var rewindChordEnabled: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                chords.updateChords(if (value) DEFAULT_CHORDS + REWIND_CHORD else DEFAULT_CHORDS)
            }
        }

    private var l2Held = false
    private var r2Held = false
    private val keyHeld = BooleanArray(Trigger.values().size)
    private val axisHeld = BooleanArray(Trigger.values().size)

    /** Test seam; one physical press can arrive as both a key event and an axis crossing. */
    internal var nanoClock: () -> Long = System::nanoTime
    private val lastFireNs = LongArray(Trigger.values().size) { Long.MIN_VALUE }

    companion object {
        const val CHORD_TOGGLE_FAST_FORWARD = "toggle_fast_forward"
        const val CHORD_REWIND = "rewind"
        val DEFAULT_CHORDS = listOf(ChordMatcher.Chord((1 shl 2) or (1 shl 11), CHORD_TOGGLE_FAST_FORWARD)) // SELECT+R
        val REWIND_CHORD = ChordMatcher.Chord((1 shl 2) or (1 shl 10), CHORD_REWIND) // SELECT+L

        private const val TRIGGER_PRESS = 0.75f
        private const val TRIGGER_RELEASE = 0.35f

        /** Minimum gap between two firings of the same trigger, across key and axis sources. */
        private const val TRIGGER_COOLDOWN_NS = 300_000_000L

        const val BTN_B: Int      = 1 shl 0
        const val BTN_Y: Int      = 1 shl 1
        const val BTN_SELECT: Int = 1 shl 2
        const val BTN_START: Int  = 1 shl 3
        const val BTN_UP: Int     = 1 shl 4
        const val BTN_DOWN: Int   = 1 shl 5
        const val BTN_LEFT: Int   = 1 shl 6
        const val BTN_RIGHT: Int  = 1 shl 7
        const val BTN_A: Int      = 1 shl 8
        const val BTN_X: Int      = 1 shl 9
        const val BTN_L: Int      = 1 shl 10
        const val BTN_R: Int      = 1 shl 11
        const val BTN_L2: Int     = 1 shl 12
        const val BTN_R2: Int     = 1 shl 13

        /** Mirrors `InputEvent.isFromSource`: every bit of [target] (class and device) must be set. */
        internal fun isExactSource(source: Int, target: Int): Boolean = target != 0 && (source and target) == target

        /**
         * Joystick/gamepad axis motion only. A loose `source and SOURCE_GAMEPAD != 0` test also
         * matched keyboards and D-pads through the shared SOURCE_CLASS_BUTTON bit.
         */
        internal fun isGamepadMotion(actionMasked: Int, source: Int): Boolean =
            actionMasked == MotionEvent.ACTION_MOVE &&
                (isExactSource(source, InputDevice.SOURCE_JOYSTICK) || isExactSource(source, InputDevice.SOURCE_GAMEPAD))
    }

    @Volatile
    private var currentMask: Int = 0

    fun getCurrentMask(): Int = currentMask

    private fun publish() {
        currentMask = chords.gameMask
        val turbo = touchTurbo
        // A button the gamepad also holds is a real hold and never pulses.
        ControllerInputRouter.setPhysicalMask(
            currentMask or touchMask, touchMask and turbo.buttons and currentMask.inv(), turbo.cadence
        )
    }

    internal fun handlesKey(keyCode: Int) = triggerFor(keyCode) != null || mapKeyCodeToMask(keyCode) != 0

    fun onKeyDown(keyCode: Int, repeatCount: Int = 0): Boolean {
        triggerFor(keyCode)?.let {
            // OS auto-repeat is consumed without touching state, so a repeat that arrives after
            // releaseAllInputs() cannot resurrect a hold.
            if (repeatCount > 0) return true
            // A second source on an already-held trigger must not re-fire.
            val wasHeld = keyHeld[it.ordinal] || axisHeld[it.ordinal]
            if (!wasHeld) fire(it)
            setHold(it, keyHeld, true)
            return true
        }
        val mask = mapKeyCodeToMask(keyCode)
        if (mask != 0) {
            if (repeatCount > 0) return true // consumed; repeats never re-press after a release
            chords.down(mask)?.let { onChord?.invoke(it) }
            publish()
            return true
        }
        return false
    }

    fun onKeyUp(keyCode: Int): Boolean {
        triggerFor(keyCode)?.let { setHold(it, keyHeld, false); return true }
        val mask = mapKeyCodeToMask(keyCode)
        if (mask != 0) {
            chords.up(mask)
            publish()
            return true
        }
        return false
    }

    private fun setHold(t: Trigger, source: BooleanArray, down: Boolean) {
        val before = keyHeld[t.ordinal] || axisHeld[t.ordinal]
        source[t.ordinal] = down
        val after = keyHeld[t.ordinal] || axisHeld[t.ordinal]
        if (before != after) onTriggerHold?.invoke(t, after)
    }

    /**
     * Releases every input this manager holds (pause, focus loss, ROM unload): buttons, stick/hat
     * directions, withheld chord keys, the touch overlay mask, and L2/R2 holds. Each held trigger
     * reports `onTriggerHold(t, false)` so hold-to-speed and rewind owners unwind; no shortcut
     * presses are synthesized. State is cleared and an empty mask published to
     * [ControllerInputRouter] before any callback runs, so callbacks observe a fully released state.
     */
    fun releaseAllInputs() {
        val wasHeld = Trigger.values().filter { keyHeld[it.ordinal] || axisHeld[it.ordinal] }
        chords.reset()
        l2Held = false
        r2Held = false
        keyHeld.fill(false)
        axisHeld.fill(false)
        touchMask = 0 // setter publishes the now-empty mask
        for (t in wasHeld) onTriggerHold?.invoke(t, false)
    }

    /** Clears only L2/R2 hold tracking (key and axis) silently; see [releaseAllInputs] for a full release. */
    fun resetTriggers() {
        l2Held = false
        r2Held = false
        keyHeld.fill(false)
        axisHeld.fill(false)
    }

    fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (isGamepadMotion(event.actionMasked, event.source)) {

            onTriggerAxes(
                maxOf(event.getAxisValue(MotionEvent.AXIS_LTRIGGER), event.getAxisValue(MotionEvent.AXIS_BRAKE)),
                maxOf(event.getAxisValue(MotionEvent.AXIS_RTRIGGER), event.getAxisValue(MotionEvent.AXIS_GAS))
            )
            val hatX = event.getAxisValue(MotionEvent.AXIS_HAT_X)
            val hatY = event.getAxisValue(MotionEvent.AXIS_HAT_Y)
            val stickX = event.getAxisValue(MotionEvent.AXIS_X)
            val stickY = event.getAxisValue(MotionEvent.AXIS_Y)

            val dx = if (abs(hatX) > 0.2f) hatX else stickX
            val dy = if (abs(hatY) > 0.2f) hatY else stickY

            var mask = 0

            if (dx < -0.4f) mask = mask or BTN_LEFT
            if (dx > 0.4f) mask = mask or BTN_RIGHT
            if (dy < -0.4f) mask = mask or BTN_UP
            if (dy > 0.4f) mask = mask or BTN_DOWN

            chords.setHeldBits(BTN_UP or BTN_DOWN or BTN_LEFT or BTN_RIGHT, mask)
            publish()
            return true
        }
        return false
    }

    /** Analog L2/R2: fire on the press edge (with hysteresis) so a held trigger fires once. */
    fun onTriggerAxes(l2: Float, r2: Float) {
        if (!l2Held && l2 > TRIGGER_PRESS) {
            val wasHeld = keyHeld[Trigger.L2.ordinal] || axisHeld[Trigger.L2.ordinal]
            l2Held = true
            if (!wasHeld) fire(Trigger.L2)
            setHold(Trigger.L2, axisHeld, true)
        } else if (l2Held && l2 < TRIGGER_RELEASE) {
            l2Held = false
            setHold(Trigger.L2, axisHeld, false)
        }
        if (!r2Held && r2 > TRIGGER_PRESS) {
            val wasHeld = keyHeld[Trigger.R2.ordinal] || axisHeld[Trigger.R2.ordinal]
            r2Held = true
            if (!wasHeld) fire(Trigger.R2)
            setHold(Trigger.R2, axisHeld, true)
        } else if (r2Held && r2 < TRIGGER_RELEASE) {
            r2Held = false
            setHold(Trigger.R2, axisHeld, false)
        }
    }

    private fun fire(s: Trigger) {
        val now = nanoClock()
        val last = lastFireNs[s.ordinal]
        if (last != Long.MIN_VALUE && now - last < TRIGGER_COOLDOWN_NS) return
        lastFireNs[s.ordinal] = now
        onShortcut?.invoke(s)
    }

    private fun triggerFor(keyCode: Int): Trigger? = when (keyCode) {
        KeyEvent.KEYCODE_BUTTON_L2 -> Trigger.L2
        KeyEvent.KEYCODE_BUTTON_R2 -> Trigger.R2
        else -> null
    }

    private fun mapKeyCodeToMask(keyCode: Int): Int {
        return when (keyCode) {
            KeyEvent.KEYCODE_BUTTON_A -> if (swapAB) BTN_B else BTN_A
            KeyEvent.KEYCODE_BUTTON_B -> if (swapAB) BTN_A else BTN_B
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_Z -> BTN_A
            KeyEvent.KEYCODE_X -> BTN_B
            KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_C -> BTN_X
            KeyEvent.KEYCODE_BUTTON_Y, KeyEvent.KEYCODE_V -> BTN_Y
            KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_A -> BTN_L
            KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_S -> BTN_R
            KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_ENTER -> BTN_START
            KeyEvent.KEYCODE_BUTTON_SELECT, KeyEvent.KEYCODE_SPACE -> BTN_SELECT
            KeyEvent.KEYCODE_DPAD_UP -> BTN_UP
            KeyEvent.KEYCODE_DPAD_DOWN -> BTN_DOWN
            KeyEvent.KEYCODE_DPAD_LEFT -> BTN_LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> BTN_RIGHT
            else -> 0
        }
    }
}
