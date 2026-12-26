package com.dualdex.emulator

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.hardware.input.InputManager as AndroidInputManager
import android.os.Bundle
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
import com.dualdex.settings.TouchOverlayMode
import kotlin.math.abs
import kotlin.math.roundToInt

/** Pure touch-control math (#153), unit-tested without Android. */
object TouchControlsMath {
    /** Balanced 8-way D-pad with no outer bound; see [TouchDpadInputResolver]. */
    fun dpadMask(dx: Float, dy: Float, radius: Float, deadzone: Float = 0.25f): Int =
        TouchDpadInputResolver.steer(dx, dy, radius, deadzone)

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

/**
 * Translucent GBA controls and utility pills. Geometry comes from [TouchControlsLayoutEngine] and
 * touch ownership from [TouchPointerTracker]: a touch that starts on empty space is not consumed,
 * so it reaches the views underneath. Held buttons are written through [onMask]; utility pills
 * report through [onUtilityAction] when released, except Rewind, which fires on press and then
 * repeats every [REWIND_REPEAT_MS] while held.
 *
 * Unless [managedVisibility] is set, the view shows itself per [mode] and re-evaluates when
 * gamepads are attached or removed.
 */
class TouchOverlayView(context: Context, private val onMask: (Int) -> Unit) : View(context),
    AndroidInputManager.InputDeviceListener {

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
            if (field != clamped) { field = clamped; applyOpacity(); invalidate() }
        }

    /** Preset, D-pad calibration, fine offsets and haptics. Applies immediately. */
    var ergonomics: TouchErgonomicsConfig = TouchErgonomicsConfig()
        set(value) {
            val clean = value.sanitized()
            if (field == clean) return
            field = clean
            releaseHeld()
            tracker.ergonomics = clean
            rebuildGeometry()
        }

    /** The Rewind pill exists only while this is true (off under RetroAchievements Hardcore). */
    var rewindAvailable: Boolean = false
        set(value) { if (field != value) { field = value; rebuildGeometry() } }

    var battlePulseActive: Boolean = false
        set(value) { if (field != value) { field = value; invalidate() } }

    var fastForwardActive: Boolean = false
        set(value) {
            if (field == value) return
            field = value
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
    /** Called after [geometry] is rebuilt, possibly during layout. */
    var onGeometryRebuilt: (() -> Unit)? = null

    private val im = context.getSystemService(AndroidInputManager::class.java)
    private val tracker = TouchPointerTracker()
    /** The controls as laid out, in this view's coordinates. */
    var geometry = TouchControlsGeometry.EMPTY
        private set
    private var lastMask = 0
    private var pressedUtilities = emptySet<TouchUtilityAction>()
    private val rewindRepeat = object : Runnable {
        override fun run() {
            if (TouchUtilityAction.REWIND !in pressedUtilities || !isShown) return
            onUtilityAction?.invoke(TouchUtilityAction.REWIND)
            postDelayed(this, REWIND_REPEAT_MS)
        }
    }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pressedFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val accentFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val pressedRim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val accentRing = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; isFakeBoldText = true }
    private val pressedText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER; isFakeBoldText = true
    }
    private val tmpRect = RectF()
    private val crossPath = Path()

    private val accessHelper = UtilityAccessHelper()

    init {
        contentDescription = "On-screen GBA controls"
        // ExploreByTouchHelper makes its host focusable. Input focus on this overlay would change
        // which pane owns key events, so only accessibility focus is offered.
        isFocusable = false
        ViewCompat.setAccessibilityDelegate(this, accessHelper)
        applyOpacity()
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
        onMask(0)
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
        if (lastMask != 0) { lastMask = 0; onMask(0) }
    }

    private fun rebuildGeometry() {
        geometry = TouchControlsLayoutEngine.compute(
            TouchControlsLayoutRequest(
                widthPx = width,
                heightPx = height,
                density = resources.displayMetrics.density,
                layout = controlsLayout,
                videoViewport = videoViewportInView,
                touchSafeInsets = touchSafeInsetsInView,
                scale = controlsScale,
                utilityOnly = utilityOnlyMode,
                rewindAvailable = rewindAvailable,
                ergonomics = ergonomics
            )
        )
        tracker.geometry = geometry
        accessHelper.invalidateRoot()
        invalidate()
        onGeometryRebuilt?.invoke()
    }

    private fun applyOpacity() {
        val o = controlsOpacity
        fun white(alpha: Float) = Color.argb((alpha.coerceIn(0f, 1f) * 255).roundToInt(), 255, 255, 255)
        fun accent(alpha: Float) =
            Color.argb((alpha.coerceIn(0f, 1f) * 255).roundToInt(), ACCENT_R, ACCENT_G, ACCENT_B)
        fill.color = white(o * 0.5f)
        pressedFill.color = white(o * 1.2f)
        accentFill.color = accent(o * 1.1f)
        rim.color = white(o)
        pressedRim.color = accent(o + 0.35f)
        accentRing.color = accent(o + 0.2f)
        text.color = white(o * 1.2f)
        pressedText.color = Color.argb((((o + 0.35f).coerceIn(0f, 1f)) * 255).roundToInt(), 16, 20, 28)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        releaseHeld()
        rebuildGeometry()
    }

    override fun onDraw(canvas: Canvas) {
        val g = geometry
        val d = resources.displayMetrics.density
        rim.strokeWidth = TouchControlsLayoutEngine.RIM_STROKE_DP * d
        pressedRim.strokeWidth = TouchControlsLayoutEngine.PRESSED_RIM_STROKE_DP * d
        accentRing.strokeWidth = TouchControlsLayoutEngine.PULSE_STROKE_DP * d
        val saved = canvas.save()
        // Beside or below the video, no outline or pulse ring may paint over it.
        g.videoObstacle?.let { canvas.clipOutRect(it.left, it.top, it.right, it.bottom) }
        g.dpad?.let { drawDpad(canvas, it) }
        for (b in g.buttons) drawButton(canvas, b)
        for (u in g.utilities) drawUtility(canvas, u, d)
        canvas.restoreToCount(saved)
    }

    private fun drawDpad(canvas: Canvas, pad: TouchDpadSpec) {
        val cx = pad.centerX
        val cy = pad.centerY
        val arm = pad.radius * 0.32f
        val reach = pad.radius * 0.85f
        canvas.drawCircle(cx, cy, pad.radius, fill)
        canvas.drawCircle(cx, cy, pad.radius, rim)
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
        canvas.drawPath(crossPath, fill)
        canvas.drawPath(crossPath, rim)
        if (lastMask and BTN_UP != 0) drawPressedArm(canvas, cx - arm, cy - reach, cx + arm, cy - arm)
        if (lastMask and BTN_DOWN != 0) drawPressedArm(canvas, cx - arm, cy + arm, cx + arm, cy + reach)
        if (lastMask and BTN_LEFT != 0) drawPressedArm(canvas, cx - reach, cy - arm, cx - arm, cy + arm)
        if (lastMask and BTN_RIGHT != 0) drawPressedArm(canvas, cx + arm, cy - arm, cx + reach, cy + arm)
    }

    private fun drawPressedArm(canvas: Canvas, left: Float, top: Float, right: Float, bottom: Float) {
        canvas.drawRect(left, top, right, bottom, pressedFill)
        canvas.drawRect(left, top, right, bottom, pressedRim)
    }

    private fun drawButton(canvas: Canvas, b: TouchButtonSpec) {
        val pressed = lastMask and b.bit != 0
        val r = b.rect
        tmpRect.set(r.left, r.top, r.right, r.bottom)
        val corner = if (b.round) r.width / 2f else r.height / 2f
        canvas.drawRoundRect(tmpRect, corner, corner, if (pressed) pressedFill else fill)
        canvas.drawRoundRect(tmpRect, corner, corner, if (pressed) pressedRim else rim)
        drawLabel(canvas, b.label, r, r.height * 0.4f, pressed)
    }

    private fun drawUtility(canvas: Canvas, u: TouchUtilitySpec, density: Float) {
        val pressed = u.action in pressedUtilities
        val active = u.action == TouchUtilityAction.FAST_FORWARD && fastForwardActive
        val r = u.rect
        val corner = r.height / 2f
        tmpRect.set(r.left, r.top, r.right, r.bottom)
        canvas.drawRoundRect(tmpRect, corner, corner, if (pressed) pressedFill else if (active) accentFill else fill)
        canvas.drawRoundRect(tmpRect, corner, corner, if (pressed || active) pressedRim else rim)
        if (u.action == TouchUtilityAction.COMPANION && battlePulseActive) {
            val out = TouchControlsLayoutEngine.PULSE_OUTSET_DP * density
            tmpRect.inset(-out, -out)
            canvas.drawRoundRect(tmpRect, corner + out, corner + out, accentRing)
        }
        drawLabel(canvas, utilityLabel(u.action), r, 12f * density, pressed)
    }

    private fun drawLabel(canvas: Canvas, label: String, r: FloatRect, size: Float, pressed: Boolean) {
        val paint = if (pressed) pressedText else text
        paint.textSize = size
        canvas.drawText(label, r.centerX, r.centerY - (paint.descent() + paint.ascent()) / 2f, paint)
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
            onMask(mask)
            if (newlyPressed != 0) pulse()
            invalidate()
        }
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
        pulse()
        onUtilityAction?.invoke(action)
    }

    private fun pulse() {
        ergonomics.hapticStrength.feedbackConstant?.let { performHapticFeedback(it) }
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

        // DualDexTheme's dark accent (0xFF5B9CFF).
        private const val ACCENT_R = 0x5B
        private const val ACCENT_G = 0x9C
        private const val ACCENT_B = 0xFF

        /** True for a physical gamepad per [TouchControlsLayoutEngine.isCapablePhysicalGamepad]. */
        fun isCapableDevice(d: InputDevice?): Boolean {
            if (d == null) return false
            val keys = d.hasKeys(KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BUTTON_START)
            return TouchControlsLayoutEngine.isCapablePhysicalGamepad(d.isVirtual, d.sources, keys[0], keys[1], keys[2])
        }

        private fun utilityLabel(action: TouchUtilityAction) = when (action) {
            TouchUtilityAction.COMPANION -> "Comp"
            TouchUtilityAction.FAST_FORWARD -> "FF"
            TouchUtilityAction.REWIND -> "Rwd"
            TouchUtilityAction.PAUSE_SAVE -> "Save"
        }

        private fun utilityDescription(action: TouchUtilityAction) = when (action) {
            TouchUtilityAction.COMPANION -> "Open Companion"
            TouchUtilityAction.FAST_FORWARD -> "Toggle Fast Forward"
            TouchUtilityAction.REWIND -> "Rewind"
            TouchUtilityAction.PAUSE_SAVE -> "Save and Load Menu"
        }
    }
}
