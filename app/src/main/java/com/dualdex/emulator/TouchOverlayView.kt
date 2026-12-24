package com.dualdex.emulator

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.hardware.input.InputManager as AndroidInputManager
import android.os.Bundle
import android.os.SystemClock
import android.view.Choreographer
import android.view.HapticFeedbackConstants
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.widget.Button
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.customview.widget.ExploreByTouchHelper
import com.dualdex.adaptive.InsetsPx
import com.dualdex.adaptive.RectPx
import com.dualdex.adaptive.TouchControlsLayout
import com.dualdex.emulator.InputManager.Companion.BTN_DOWN
import com.dualdex.emulator.InputManager.Companion.BTN_LEFT
import com.dualdex.emulator.InputManager.Companion.BTN_RIGHT
import com.dualdex.emulator.InputManager.Companion.BTN_UP
import com.dualdex.settings.TouchHapticMode
import com.dualdex.settings.TouchOverlayMode
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Pure touch-control math (#153), unit-tested without Android. */
object TouchControlsMath {
    /**
     * 8-way D-pad: nothing inside [deadzone] (fraction of [radius]); otherwise the 45-degree
     * sector around the touch angle, diagonals pressing both neighbouring directions.
     * Screen coordinates: +dy is down.
     */
    fun dpadMask(dx: Float, dy: Float, radius: Float, deadzone: Float = 0.25f): Int {
        if (radius <= 0f || hypot(dx, dy) < radius * deadzone) return 0
        val deg = Math.toDegrees(atan2(-dy.toDouble(), dx.toDouble())).let { if (it < 0) it + 360 else it }
        return when (((deg + 22.5) / 45).toInt() % 8) {
            0 -> BTN_RIGHT
            1 -> BTN_RIGHT or BTN_UP
            2 -> BTN_UP
            3 -> BTN_UP or BTN_LEFT
            4 -> BTN_LEFT
            5 -> BTN_LEFT or BTN_DOWN
            6 -> BTN_DOWN
            else -> BTN_DOWN or BTN_RIGHT
        }
    }

    /**
     * A motion event that actually moved a control past [InputManager]'s D-pad deadzone (or a
     * trigger past half travel). Resting-axis noise and centring events must not count as
     * gamepad use, or AUTO would hide the touch overlay under a player's thumbs.
     */
    fun isActiveGamepadMotion(
        hatX: Float, hatY: Float, stickX: Float, stickY: Float, lTrigger: Float, rTrigger: Float
    ): Boolean = abs(hatX) > 0.4f || abs(hatY) > 0.4f || abs(stickX) > 0.4f || abs(stickY) > 0.4f ||
        lTrigger > 0.5f || rTrigger > 0.5f

    fun shouldShow(mode: TouchOverlayMode, hasPhysicalGamepad: Boolean): Boolean = when (mode) {
        TouchOverlayMode.ALWAYS -> true
        TouchOverlayMode.NEVER -> false
        TouchOverlayMode.AUTO -> !hasPhysicalGamepad
        TouchOverlayMode.HYBRID -> true // Utility pills only, alongside the gamepad.
    }
}

/** Auto-fire speed in console frames per press-release cycle (about 60 frames a second). */
enum class TurboCadence(val label: String, val periodFrames: Int) {
    HZ_30("30 Hz", 2),
    HZ_20("20 Hz", 3),
    HZ_15("15 Hz", 4);

    val pressedFrames: Int get() = (periodFrames + 1) / 2
}

/** [buttons] is a mask of the buttons that auto-fire while held. */
data class TurboConfig(val buttons: Int = 0, val cadence: TurboCadence = TurboCadence.HZ_15) {
    /**
     * RetroAchievements Hardcore turns auto-fire off, in line with how `RaHardcorePolicy` treats
     * other input assistance. The buttons still work as normal holds.
     */
    fun effective(hardcoreActive: Boolean): TurboConfig = if (hardcoreActive) copy(buttons = 0) else this

    companion object {
        /** The buttons that may auto-fire, in display order. */
        val ELIGIBLE: List<Pair<String, Int>> = listOf(
            "A" to InputManager.BTN_A, "B" to InputManager.BTN_B, "X" to InputManager.BTN_X,
            "Y" to InputManager.BTN_Y, "L" to InputManager.BTN_L, "R" to InputManager.BTN_R
        )
        val ELIGIBLE_MASK: Int = ELIGIBLE.fold(0) { mask, (_, bit) -> mask or bit }
    }
}

/**
 * Turns held turbo buttons into a pulse train. The output depends only on the held mask and the
 * frame number. Each button starts pressed the moment it goes down and stays so through the next whole
 * frame, so the core always sees the first press; buttons without turbo pass through, and a release
 * takes effect at once.
 */
class TurboInputScheduler {
    var config: TurboConfig = TurboConfig()
        set(value) {
            if (field == value) return
            field = value
            reset()
        }

    private val startFrame = LongArray(Int.SIZE_BITS)
    private var held = 0

    /** True while [heldMask] needs a fresh [output] every frame. */
    fun isPulsing(heldMask: Int): Boolean = heldMask and config.buttons != 0

    fun output(heldMask: Int, frame: Long): Int {
        val turbo = heldMask and config.buttons
        val started = turbo and held.inv()
        held = turbo
        var out = heldMask and config.buttons.inv()
        var rest = turbo
        while (rest != 0) {
            val index = Integer.numberOfTrailingZeros(rest)
            val bit = 1 shl index
            rest = rest and bit.inv()
            if (started and bit != 0) startFrame[index] = frame + 1
            val phase = (frame - startFrame[index]).coerceAtLeast(0L) % config.cadence.periodFrames
            if (phase < config.cadence.pressedFrames) out = out or bit
        }
        return out
    }

    fun reset() { held = 0 }

    companion object {
        /** One GBA/GB frame: 280896 cycles at 16.78 MHz. */
        const val FRAME_NANOS = 16_742_706L
        fun frameAt(nanos: Long): Long = nanos / FRAME_NANOS
    }
}

/**
 * Fades the controls out once a gamepad is used and brings them back the instant the screen is
 * touched. Time is passed in, so the machine is deterministic; it only advances through [alphaAt].
 */
class TouchAutoHideController(private val fadeMs: Long = FADE_MS) {
    enum class Phase { SHOWN, FADING, HIDDEN }

    var phase: Phase = Phase.SHOWN
        private set
    private var fadeStartMs = 0L

    var enabled: Boolean = true
        set(value) {
            field = value
            if (!value) phase = Phase.SHOWN
        }

    /** Returns true when this input starts a fade. Further gamepad input does not restart it. */
    fun onGamepadInput(nowMs: Long): Boolean {
        if (!enabled || phase != Phase.SHOWN) return false
        phase = Phase.FADING
        fadeStartMs = nowMs
        return true
    }

    /** Screen touched, or gamepad gone. Returns true when the controls had been fading or hidden. */
    fun restore(): Boolean {
        val changed = phase != Phase.SHOWN
        phase = Phase.SHOWN
        return changed
    }

    fun alphaAt(nowMs: Long): Float = when (phase) {
        Phase.SHOWN -> 1f
        Phase.HIDDEN -> 0f
        Phase.FADING -> {
            val progress = (nowMs - fadeStartMs).coerceAtLeast(0L).toFloat() / fadeMs
            if (progress >= 1f) phase = Phase.HIDDEN
            1f - progress.coerceAtMost(1f)
        }
    }

    companion object { const val FADE_MS = 220L }
}

/** Draws a [TouchControlsGeometry]; shared by the live overlay and the layout editor. */
internal class TouchControlsRenderer {
    var skin: TouchVisualSkin = TouchVisualSkin.MODERN_TRANSLUCENT
        set(value) { field = value; styles.clear() }
    var opacity: Float = TouchControlsLayoutEngine.DEFAULT_OPACITY
        set(value) { field = value; styles.clear() }
    var console: TouchConsoleProfile = TouchConsoleProfile.GBA
        set(value) { field = value; styles.clear() }
    var geometry: TouchControlsGeometry = TouchControlsGeometry.EMPTY
        set(value) { field = value; styles.clear() }

    var heldMask = 0
    var pressedUtilities: Set<TouchUtilityAction> = emptySet()
    var fastForwardActive = false
    var battlePulseActive = false
    var stick: FloatingStickState? = null

    private val styles = HashMap<TouchControlId, TouchSkinStyle>()
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; isFakeBoldText = true }
    private val tmpRect = RectF()
    private val crossPath = Path()

    private fun styleOf(id: TouchControlId) =
        styles.getOrPut(id) { TouchSkins.style(skin, console, id, geometry.opacities[id] ?: opacity) }

    private fun fill(color: Int) = fillPaint.also { it.color = color }
    private fun stroke(color: Int, width: Float) = strokePaint.also { it.color = color; it.strokeWidth = width }

    fun draw(canvas: Canvas, density: Float) {
        geometry.dpad?.let { if (geometry.stickZone != null) drawStick(canvas, it, density) else drawDpad(canvas, it, density) }
        for (b in geometry.buttons) drawButton(canvas, b, density)
        for (u in geometry.utilities) drawUtility(canvas, u, density)
    }

    /** At rest the stick shows at the D-pad's position as a hint; the anchor follows the thumb. */
    private fun drawStick(canvas: Canvas, pad: TouchDpadSpec, density: Float) {
        val style = styleOf(TouchControlId.DPAD)
        val live = stick
        val travel = pad.radius * FloatingStickMath.TRAVEL
        val cx = live?.anchorX ?: pad.centerX
        val cy = live?.anchorY ?: pad.centerY
        canvas.drawCircle(cx, cy, travel, fill(style.fill))
        canvas.drawCircle(cx, cy, travel, stroke(style.rim, style.rimDp * density))
        val vector = if (live == null) StickVector.ZERO
            else FloatingStickMath.vector(live.thumbX - cx, live.thumbY - cy, travel)
        val kx = cx + vector.x * travel
        val ky = cy + vector.y * travel
        val knob = travel * 0.45f
        canvas.drawCircle(kx, ky, knob, fill(if (live == null) style.fill else style.pressedFill))
        canvas.drawCircle(
            kx, ky, knob,
            if (live == null) stroke(style.rim, style.rimDp * density)
            else stroke(style.pressedRim, style.pressedRimDp * density)
        )
    }

    private fun drawDpad(canvas: Canvas, pad: TouchDpadSpec, density: Float) {
        val style = styleOf(TouchControlId.DPAD)
        val rimWidth = style.rimDp * density
        val cx = pad.centerX
        val cy = pad.centerY
        val arm = pad.radius * 0.32f
        val reach = pad.radius * 0.85f
        canvas.drawCircle(cx, cy, pad.radius, fill(style.fill))
        canvas.drawCircle(cx, cy, pad.radius, stroke(style.rim, rimWidth))
        crossPath.rewind()
        crossPath.moveTo(cx - arm, cy - reach)
        crossPath.lineTo(cx + arm, cy - reach)
        crossPath.lineTo(cx + arm, cy - arm)
        crossPath.lineTo(cx + reach, cy - arm)
        crossPath.lineTo(cx + reach, cy + arm)
        crossPath.lineTo(cx + arm, cy + arm)
        crossPath.lineTo(cx + arm, cy + reach)
        crossPath.lineTo(cx - arm, cy + reach)
        crossPath.lineTo(cx - arm, cy + arm)
        crossPath.lineTo(cx - reach, cy + arm)
        crossPath.lineTo(cx - reach, cy - arm)
        crossPath.lineTo(cx - arm, cy - arm)
        crossPath.close()
        canvas.drawPath(crossPath, fill(style.fill))
        canvas.drawPath(crossPath, stroke(style.rim, rimWidth))
        if (heldMask and BTN_UP != 0) drawPressedArm(canvas, style, density, cx - arm, cy - reach, cx + arm, cy - arm)
        if (heldMask and BTN_DOWN != 0) drawPressedArm(canvas, style, density, cx - arm, cy + arm, cx + arm, cy + reach)
        if (heldMask and BTN_LEFT != 0) drawPressedArm(canvas, style, density, cx - reach, cy - arm, cx - arm, cy + arm)
        if (heldMask and BTN_RIGHT != 0) drawPressedArm(canvas, style, density, cx + arm, cy - arm, cx + reach, cy + arm)
    }

    private fun drawPressedArm(
        canvas: Canvas, style: TouchSkinStyle, density: Float, left: Float, top: Float, right: Float, bottom: Float
    ) {
        canvas.drawRect(left, top, right, bottom, fill(style.pressedFill))
        canvas.drawRect(left, top, right, bottom, stroke(style.pressedRim, style.pressedRimDp * density))
    }

    private fun drawButton(canvas: Canvas, b: TouchButtonSpec, density: Float) {
        val style = styleOf(TouchControlId.forBit(b.bit))
        val pressed = heldMask and b.bit != 0
        val r = b.rect
        tmpRect.set(r.left, r.top, r.right, r.bottom)
        val corner = if (b.round) r.width / 2f else r.height / 2f
        canvas.drawRoundRect(tmpRect, corner, corner, fill(if (pressed) style.pressedFill else style.fill))
        canvas.drawRoundRect(tmpRect, corner, corner, rimPaint(style, pressed, density))
        drawLabel(canvas, b.label, r, r.height * 0.4f, if (pressed) style.pressedText else style.text)
    }

    private fun drawUtility(canvas: Canvas, u: TouchUtilitySpec, density: Float) {
        val style = styleOf(TouchControlId.forUtility(u.action))
        val pressed = u.action in pressedUtilities
        val active = u.action == TouchUtilityAction.FAST_FORWARD && fastForwardActive
        val r = u.rect
        val corner = r.height / 2f
        tmpRect.set(r.left, r.top, r.right, r.bottom)
        canvas.drawRoundRect(tmpRect, corner, corner, fill(if (pressed) style.pressedFill else if (active) style.activeFill else style.fill))
        canvas.drawRoundRect(tmpRect, corner, corner, rimPaint(style, pressed || active, density))
        if (u.action == TouchUtilityAction.COMPANION && battlePulseActive) {
            val out = 3f * density
            tmpRect.inset(-out, -out)
            canvas.drawRoundRect(tmpRect, corner + out, corner + out, stroke(style.ring, 2f * density))
        }
        drawLabel(canvas, utilityLabel(u.action), r, r.height / 3f, if (pressed) style.pressedText else style.text)
    }

    private fun rimPaint(style: TouchSkinStyle, highlighted: Boolean, density: Float) =
        if (highlighted) stroke(style.pressedRim, style.pressedRimDp * density) else stroke(style.rim, style.rimDp * density)

    private fun drawLabel(canvas: Canvas, label: String, r: FloatRect, size: Float, color: Int) {
        textPaint.color = color
        textPaint.textSize = size
        canvas.drawText(label, r.centerX, r.centerY - (textPaint.descent() + textPaint.ascent()) / 2f, textPaint)
    }

    private fun utilityLabel(action: TouchUtilityAction) = when (action) {
        TouchUtilityAction.COMPANION -> "Comp"
        TouchUtilityAction.FAST_FORWARD -> "FF"
        TouchUtilityAction.REWIND -> "Rwd"
        TouchUtilityAction.PAUSE_SAVE -> "Save"
    }
}

/**
 * On-screen console controls and utility pills. Geometry comes from [TouchControlsLayoutEngine] and
 * touch ownership from [TouchPointerTracker]: a touch that starts on empty space is not consumed,
 * so it reaches the views underneath. Held buttons are written through [onMask]; utility pills
 * report through [onUtilityAction] when released, except Rewind, which fires on press and then
 * repeats every [REWIND_REPEAT_MS] while held.
 *
 * Turbo buttons are pulsed by [TurboInputScheduler] on display frames, so what [onMask] reports can
 * differ from what is held; drawing and haptics follow the held state.
 *
 * Unless [managedVisibility] is set, the view shows itself per [mode] and re-evaluates when
 * gamepads are attached or removed.
 */
class TouchOverlayView(context: Context, private val onMask: (Int) -> Unit) : View(context),
    AndroidInputManager.InputDeviceListener {

    private val renderer = TouchControlsRenderer()
    private val turboScheduler = TurboInputScheduler()
    private val autoHide = TouchAutoHideController()

    var mode: TouchOverlayMode = TouchOverlayMode.AUTO
        set(value) { field = value; refreshVisibility() }

    var controlsLayout: TouchControlsLayout = TouchControlsLayout.LANDSCAPE_PILLARBOX
        set(value) {
            if (field == value) return
            field = value
            releaseHeld()
            rebuildGeometry()
        }

    /** The game video's rect in this view's coordinates; the pillarbox layout keeps clear of it. */
    var videoViewportInView: RectPx? = null
        set(value) { if (field != value) { field = value; rebuildGeometry() } }

    var touchSafeInsetsInView: InsetsPx = InsetsPx.ZERO
        set(value) { if (field != value) { field = value; rebuildGeometry() } }

    /** Shows only the utility pills (the hybrid controller + touch-utilities preference). */
    var utilityOnlyMode: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            releaseHeld()
            rebuildGeometry()
        }

    var controlsScale: Float = TouchControlsLayoutEngine.DEFAULT_SCALE
        set(value) {
            val clamped = TouchControlsLayoutEngine.clampScale(value)
            if (field != clamped) { field = clamped; rebuildGeometry() }
        }

    var controlsOpacity: Float = TouchControlsLayoutEngine.DEFAULT_OPACITY
        set(value) {
            val clamped = TouchControlsLayoutEngine.clampOpacity(value)
            if (field != clamped) { field = clamped; renderer.opacity = clamped; invalidate() }
        }

    var consoleProfile: TouchConsoleProfile = TouchConsoleProfile.GBA
        set(value) {
            if (field == value) return
            field = value
            contentDescription = descriptionFor(value)
            releaseHeld()
            rebuildGeometry()
        }

    var customLayout: TouchCustomLayout = TouchCustomLayout.DEFAULT
        set(value) {
            if (field == value) return
            field = value
            releaseHeld()
            rebuildGeometry()
        }

    var skin: TouchVisualSkin = TouchVisualSkin.MODERN_TRANSLUCENT
        set(value) { if (field != value) { field = value; renderer.skin = value; invalidate() } }

    /** Non-null replaces the fixed D-pad with a stick that spawns under the left thumb. */
    var floatingStick: FloatingStickConfig? = null
        set(value) {
            if (field == value) return
            field = value
            releaseHeld()
            tracker.floatingStick = value
            rebuildGeometry()
        }

    /** Areas, in this view's coordinates, where a floating stick must not spawn. */
    var stickPassThroughInView: List<RectPx> = emptyList()
        set(value) { if (field != value) { field = value; rebuildGeometry() } }

    var turbo: TurboConfig = TurboConfig()
        set(value) {
            if (field == value) return
            field = value
            releaseHeld()
            turboScheduler.config = value
        }

    var hapticMode: TouchHapticMode = TouchHapticMode.CRISP

    /** Set while the layout editor draws its own copy of the controls over this view. */
    var suppressDrawing: Boolean = false
        set(value) { if (field != value) { field = value; invalidate() } }

    /** Fade out on gamepad input instead of cutting; see [fadeOutForGamepad]. */
    var autoHideOnGamepad: Boolean
        get() = autoHide.enabled
        set(value) {
            autoHide.enabled = value
            if (autoHide.phase == TouchAutoHideController.Phase.SHOWN) endFade()
        }

    val isFadingOut: Boolean get() = autoHide.phase == TouchAutoHideController.Phase.FADING

    /** The Rewind pill exists only while this is true (off under RetroAchievements Hardcore). */
    var rewindAvailable: Boolean = false
        set(value) { if (field != value) { field = value; rebuildGeometry() } }

    var battlePulseActive: Boolean = false
        set(value) { if (field != value) { field = value; renderer.battlePulseActive = value; invalidate() } }

    var fastForwardActive: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            renderer.fastForwardActive = value
            accessHelper.invalidateVirtualView(TouchUtilityAction.FAST_FORWARD.ordinal)
            invalidate()
        }

    /** When true the host owns VISIBLE/GONE and [mode] no longer hides or shows the view. */
    var managedVisibility: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            if (!value) refreshVisibility()
        }

    var onUtilityAction: ((TouchUtilityAction) -> Unit)? = null
    var onGamepadCapabilityChanged: ((Boolean) -> Unit)? = null

    private val im = context.getSystemService(AndroidInputManager::class.java)
    private val tracker = TouchPointerTracker()
    private var geometry = TouchControlsGeometry.EMPTY
    private var lastMask = 0
    private var pressedUtilities = emptySet<TouchUtilityAction>()
    private val rewindRepeat = object : Runnable {
        override fun run() {
            if (TouchUtilityAction.REWIND !in pressedUtilities || !isShown) return
            onUtilityAction?.invoke(TouchUtilityAction.REWIND)
            postDelayed(this, REWIND_REPEAT_MS)
        }
    }

    private var emittedMask = 0
    private var turboFramePosted = false
    private val turboFrame = Choreographer.FrameCallback { nanos ->
        turboFramePosted = false
        emit(nanos)
    }
    private var onFadedOut: (() -> Unit)? = null
    private val fadeFrame = object : Runnable {
        override fun run() {
            alpha = autoHide.alphaAt(SystemClock.uptimeMillis())
            when (autoHide.phase) {
                TouchAutoHideController.Phase.FADING -> postOnAnimation(this)
                TouchAutoHideController.Phase.HIDDEN -> onFadedOut?.also { onFadedOut = null }?.invoke()
                TouchAutoHideController.Phase.SHOWN -> Unit
            }
        }
    }

    private val accessHelper = UtilityAccessHelper()

    init {
        contentDescription = descriptionFor(consoleProfile)
        // ExploreByTouchHelper makes its host focusable. Input focus on this overlay would change
        // which pane owns key events, so only accessibility focus is offered.
        isFocusable = false
        ViewCompat.setAccessibilityDelegate(this, accessHelper)
    }

    /** Re-lays-out and redraws the controls after an in-place density or UI-mode change. */
    fun invalidateGeometry() {
        rebuildGeometry()
        requestLayout()
    }

    /** Drops every tracked pointer and reports an empty mask. */
    fun clearHeldState() {
        resetPointers()
        lastMask = 0
        emittedMask = 0
        turboScheduler.reset()
        onMask(0)
    }

    /**
     * Starts the auto-hide fade and calls [onHidden] when it completes, unless the controls are
     * restored first. Returns false when auto-hide is off or already under way.
     */
    fun fadeOutForGamepad(onHidden: () -> Unit): Boolean {
        if (!autoHide.onGamepadInput(SystemClock.uptimeMillis())) return false
        onFadedOut = onHidden
        postOnAnimation(fadeFrame)
        return true
    }

    /** Cancels or undoes an auto-hide fade at once. */
    fun restoreFromAutoHide() {
        autoHide.restore()
        endFade()
    }

    private fun endFade() {
        removeCallbacks(fadeFrame)
        onFadedOut = null
        alpha = 1f
    }

    fun hasCapableGamepad(): Boolean = InputDevice.getDeviceIds().any { id -> isCapableDevice(InputDevice.getDevice(id)) }

    private fun resetPointers() {
        tracker.reset()
        pressedUtilities = emptySet()
        removeCallbacks(rewindRepeat)
        invalidate()
    }

    // Lifecycle and layout changes only report a release the host has not already seen.
    private fun releaseHeld() {
        resetPointers()
        lastMask = 0
        turboScheduler.reset()
        if (emittedMask != 0) { emittedMask = 0; onMask(0) }
    }

    /** Reports the held buttons with turbo applied, and keeps pulsing while a turbo button is down. */
    private fun emit(nanos: Long) {
        val out = turboScheduler.output(lastMask, TurboInputScheduler.frameAt(nanos))
        if (out != emittedMask) { emittedMask = out; onMask(out) }
        if (turboScheduler.isPulsing(lastMask) && !turboFramePosted) {
            turboFramePosted = true
            Choreographer.getInstance().postFrameCallback(turboFrame)
        }
    }

    /** The layout this view would draw at [widthPx] x [heightPx]; also the layout editor's starting point. */
    fun layoutRequest(widthPx: Int = width, heightPx: Int = height) = TouchControlsLayoutRequest(
        widthPx = widthPx,
        heightPx = heightPx,
        density = resources.displayMetrics.density,
        layout = controlsLayout,
        videoViewport = videoViewportInView,
        touchSafeInsets = touchSafeInsetsInView,
        scale = controlsScale,
        utilityOnly = utilityOnlyMode,
        rewindAvailable = rewindAvailable,
        console = consoleProfile,
        customLayout = customLayout,
        floatingStick = floatingStick != null,
        passThroughRects = stickPassThroughInView
    )

    private fun rebuildGeometry() {
        geometry = TouchControlsLayoutEngine.compute(layoutRequest())
        renderer.console = consoleProfile
        renderer.geometry = geometry
        tracker.geometry = geometry
        accessHelper.invalidateRoot()
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        releaseHeld()
        rebuildGeometry()
    }

    override fun onDraw(canvas: Canvas) {
        if (suppressDrawing) return
        renderer.heldMask = lastMask
        renderer.pressedUtilities = pressedUtilities
        renderer.stick = tracker.stickState
        renderer.draw(canvas, resources.displayMetrics.density)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val i = event.actionIndex
        val result = when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> tracker.onDown(event.getPointerId(i), event.getX(i), event.getY(i))
            MotionEvent.ACTION_POINTER_DOWN ->
                tracker.onPointerDown(event.getPointerId(i), event.getX(i), event.getY(i))
            MotionEvent.ACTION_MOVE -> {
                for (p in 0 until event.pointerCount) tracker.onMove(event.getPointerId(p), event.getX(p), event.getY(p))
                TouchPointerResult(tracker.isSequenceClaimed, tracker.mask)
            }
            MotionEvent.ACTION_POINTER_UP -> tracker.onPointerUp(event.getPointerId(i), event.getX(i), event.getY(i))
            MotionEvent.ACTION_UP -> tracker.onUp(event.getPointerId(i), event.getX(i), event.getY(i))
            MotionEvent.ACTION_CANCEL -> tracker.onCancel()
            else -> return tracker.isSequenceClaimed
        }
        val mask = result.mask
        if (mask != lastMask) {
            val newlyPressed = mask and lastMask.inv()
            lastMask = mask
            emit(System.nanoTime())
            if (newlyPressed != 0) performTouchHaptic()
            invalidate()
        }
        if (floatingStick != null) invalidate() // The anchor and thumb move without changing the mask.
        val held = tracker.pressedUtilities
        if (held != pressedUtilities) {
            val wasRewinding = TouchUtilityAction.REWIND in pressedUtilities
            pressedUtilities = held
            val rewinding = TouchUtilityAction.REWIND in held
            if (rewinding && !wasRewinding) {
                fireUtility(TouchUtilityAction.REWIND)
                postDelayed(rewindRepeat, REWIND_REPEAT_MS)
            } else if (!rewinding && wasRewinding) {
                removeCallbacks(rewindRepeat)
            }
            invalidate()
        }
        // Rewind already fired on press; its release must not add a step.
        result.utilityAction?.takeIf { it != TouchUtilityAction.REWIND }?.let { fireUtility(it) }
        return result.claimSequence
    }

    private fun fireUtility(action: TouchUtilityAction) {
        performTouchHaptic()
        onUtilityAction?.invoke(action)
    }

    private fun performTouchHaptic() {
        when (hapticMode) {
            TouchHapticMode.OFF -> Unit
            TouchHapticMode.LIGHT -> performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            TouchHapticMode.CRISP -> performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        }
    }

    private fun refreshVisibility() {
        if (managedVisibility) return
        val show = TouchControlsMath.shouldShow(mode, hasCapableGamepad())
        visibility = if (show) VISIBLE else GONE
        if (!show) releaseHeld()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != VISIBLE) releaseHeld()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        im?.registerInputDeviceListener(this, handler)
        refreshVisibility()
    }

    override fun onDetachedFromWindow() {
        im?.unregisterInputDeviceListener(this)
        releaseHeld()
        restoreFromAutoHide()
        Choreographer.getInstance().removeFrameCallback(turboFrame)
        turboFramePosted = false
        super.onDetachedFromWindow()
    }

    private fun onInputDevicesChanged() {
        refreshVisibility()
        onGamepadCapabilityChanged?.invoke(hasCapableGamepad())
    }

    override fun onInputDeviceAdded(deviceId: Int) = onInputDevicesChanged()
    override fun onInputDeviceRemoved(deviceId: Int) = onInputDevicesChanged()
    override fun onInputDeviceChanged(deviceId: Int) = onInputDevicesChanged()

    override fun dispatchHoverEvent(event: MotionEvent): Boolean =
        accessHelper.dispatchHoverEvent(event) || super.dispatchHoverEvent(event)

    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        accessHelper.dispatchKeyEvent(event) || super.dispatchKeyEvent(event)

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        accessHelper.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
    }

    /** Exposes each visible utility pill to TalkBack and Switch Access; ids are action ordinals. */
    private inner class UtilityAccessHelper : ExploreByTouchHelper(this@TouchOverlayView) {
        private fun specFor(virtualViewId: Int) =
            TouchUtilityAction.values().getOrNull(virtualViewId)?.let { geometry.utility(it) }

        override fun getVirtualViewAt(x: Float, y: Float): Int =
            geometry.utilities.firstOrNull { it.hitRect.contains(x, y) }?.action?.ordinal ?: INVALID_ID

        override fun getVisibleVirtualViews(virtualViewIds: MutableList<Int>) {
            for (u in geometry.utilities) virtualViewIds.add(u.action.ordinal)
        }

        @Suppress("DEPRECATION") // ExploreByTouchHelper requires parent-relative bounds.
        override fun onPopulateNodeForVirtualView(virtualViewId: Int, node: AccessibilityNodeInfoCompat) {
            val spec = specFor(virtualViewId)
            if (spec == null) {
                // A stale id still needs a description and non-empty bounds.
                node.contentDescription = ""
                node.setBoundsInParent(Rect(0, 0, 1, 1))
                return
            }
            val hit = spec.hitRect
            node.contentDescription = utilityDescription(spec.action)
            node.className = Button::class.java.name
            node.setBoundsInParent(
                Rect(hit.left.roundToInt(), hit.top.roundToInt(), hit.right.roundToInt(), hit.bottom.roundToInt())
            )
            node.isClickable = true
            node.addAction(AccessibilityNodeInfoCompat.ACTION_CLICK)
            if (spec.action == TouchUtilityAction.FAST_FORWARD) {
                node.isCheckable = true
                node.isChecked = fastForwardActive
            }
        }

        override fun onPerformActionForVirtualView(virtualViewId: Int, action: Int, arguments: Bundle?): Boolean {
            val spec = specFor(virtualViewId)
            if (action != AccessibilityNodeInfoCompat.ACTION_CLICK || spec == null) return false
            fireUtility(spec.action)
            sendEventForVirtualView(virtualViewId, AccessibilityEvent.TYPE_VIEW_CLICKED)
            return true
        }
    }

    companion object {
        /** Matches the rewind shortcut's 200 ms debounce. */
        const val REWIND_REPEAT_MS = 200L

        private fun descriptionFor(console: TouchConsoleProfile) = "On-screen ${console.label} controls"

        /** True for a physical gamepad per [TouchControlsLayoutEngine.isCapablePhysicalGamepad]. */
        fun isCapableDevice(d: InputDevice?): Boolean {
            if (d == null) return false
            val keys = d.hasKeys(KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BUTTON_START)
            return TouchControlsLayoutEngine.isCapablePhysicalGamepad(d.isVirtual, d.sources, keys[0], keys[1], keys[2])
        }

        private fun utilityDescription(action: TouchUtilityAction) = when (action) {
            TouchUtilityAction.COMPANION -> "Open Companion"
            TouchUtilityAction.FAST_FORWARD -> "Toggle Fast Forward"
            TouchUtilityAction.REWIND -> "Rewind"
            TouchUtilityAction.PAUSE_SAVE -> "Save and Load Menu"
        }
    }
}
