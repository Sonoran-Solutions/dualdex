package com.dualdex.companion.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.view.View

/**
 * Clean-room procedural Android Drawables and Views for GBA pixel chrome (issues #151, #154).
 *
 * All geometry uses `Paint.isAntiAlias = false` and integer-aligned pixel steps; `draw()` paths
 * perform zero heap allocations so 10 Hz live party updates stay smooth.
 */
class PixelFrameDrawable(
    private val spec: PixelFrameSpec,
    pixelSize: Int = 1
) : Drawable() {

    private val pSize = pixelSize.coerceAtLeast(1)
    private var drawableAlpha: Int = 255
    private val paint = Paint().apply {
        isAntiAlias = false
        style = Paint.Style.FILL
    }

    // Precompute inset step tables for every layer and the interior so draw() allocates nothing.
    private val layerInsets: IntArray
    private val layerSteps: Array<IntArray>
    private val interiorInset: Int
    private val interiorSteps: IntArray

    init {
        val count = spec.layers.size
        layerInsets = IntArray(count)
        layerSteps = Array(count) { PixelStaircaseFrame.NO_CORNER }
        var acc = 0
        for (i in 0 until count) {
            layerInsets[i] = acc
            layerSteps[i] = PixelStaircaseFrame.innerCornerSteps(spec.cornerSteps, acc)
            acc += spec.layers[i].borderPixels.coerceAtLeast(0)
        }
        interiorInset = acc
        interiorSteps = PixelStaircaseFrame.innerCornerSteps(spec.cornerSteps, interiorInset)
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty || drawableAlpha <= 0) return
        val save = canvas.save()
        canvas.clipRect(b)
        try {
            PixelStaircaseFrame.forEachFrameRect(
                boundsLeft = b.left,
                boundsTop = b.top,
                boundsRight = b.right,
                boundsBottom = b.bottom,
                pixelSize = pSize,
                spec = spec,
                layerInsets = layerInsets,
                layerSteps = layerSteps,
                interiorInset = interiorInset,
                interiorSteps = interiorSteps
            ) { l, t, r, bot, color ->
                val effective = PixelChromeMath.applyDrawableAlpha(color, drawableAlpha)
                if ((effective ushr 24) != 0) {
                    paint.color = effective
                    canvas.drawRect(l.toFloat(), t.toFloat(), r.toFloat(), bot.toFloat(), paint)
                }
            }
        } finally {
            canvas.restoreToCount(save)
        }
    }

    override fun getPadding(padding: Rect): Boolean {
        val pad = interiorInset * pSize
        padding.set(pad, pad, pad, pad)
        return pad > 0
    }

    override fun setAlpha(alpha: Int) {
        drawableAlpha = alpha.coerceIn(0, 255)
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/**
 * Procedural GBA-style pixel HP bar drawable with stepped bezel, optional `"HP"` tag in
 * [PixelFont], two-tone fill following Gen 3 48-px quantized thresholds (`>24/48` green,
 * `>9/48` yellow, `>0` red), and guaranteed `>= 1` pixel while `currentHp > 0`.
 */
class PixelHpBarDrawable(
    pixelSize: Int = 2,
    private val showLabel: Boolean = true
) : Drawable() {

    private val pSize = pixelSize.coerceAtLeast(1)
    private var currentHp = 0
    private var maxHp = 0
    private var drawableAlpha: Int = 255
    private val paint = Paint().apply {
        isAntiAlias = false
        style = Paint.Style.FILL
    }

    fun setHp(current: Int, max: Int) {
        if (current == currentHp && max == maxHp) return
        currentHp = current
        maxHp = max
        invalidateSelf()
    }

    override fun getIntrinsicHeight(): Int = LOGICAL_HEIGHT * pSize

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty || drawableAlpha <= 0) return
        val save = canvas.save()
        canvas.clipRect(b)
        try {
            PixelHpBarMath.forEachRect(
                boundsLeft = b.left,
                boundsTop = b.top,
                boundsRight = b.right,
                boundsBottom = b.bottom,
                pixelSize = pSize,
                showLabel = showLabel,
                currentHp = currentHp,
                maxHp = maxHp
            ) { l, t, r, bot, color ->
                val effective = PixelChromeMath.applyDrawableAlpha(color, drawableAlpha)
                if ((effective ushr 24) != 0) {
                    paint.color = effective
                    canvas.drawRect(l.toFloat(), t.toFloat(), r.toFloat(), bot.toFloat(), paint)
                }
            }
        } finally {
            canvas.restoreToCount(save)
        }
    }

    override fun setAlpha(alpha: Int) {
        drawableAlpha = alpha.coerceIn(0, 255)
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    companion object {
        const val LOGICAL_HEIGHT = PixelHpBarMath.LOGICAL_HEIGHT
    }
}

/** Lightweight [View] wrapper around [PixelHpBarDrawable] for inline detail cards. */
class PixelHpBarView(
    context: Context,
    pixelSize: Int = DualDexComponents.pixelSize(context, baseDp = 24),
    showLabel: Boolean = true
) : View(context) {
    private val drawable = PixelHpBarDrawable(pixelSize = pixelSize, showLabel = showLabel)

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        background = drawable
    }

    fun setHp(current: Int, max: Int) {
        drawable.setHp(current, max)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val desiredH = drawable.intrinsicHeight
        val h = resolveSize(desiredH, heightMeasureSpec)
        val w = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(w, h)
    }
}

/** Clean-room pixel status badge drawable with staircase border and high-contrast fill. */
class PixelStatusPillDrawable(
    private var style: PixelStatusStyle,
    pixelSize: Int = 2
) : Drawable() {

    private val pSize = pixelSize.coerceAtLeast(1)
    private var drawableAlpha: Int = 255
    private val paint = Paint().apply {
        isAntiAlias = false
        style = Paint.Style.FILL
    }

    fun setStatusStyle(newStyle: PixelStatusStyle) {
        if (newStyle == style) return
        style = newStyle
        invalidateSelf()
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty || drawableAlpha <= 0) return
        val save = canvas.save()
        canvas.clipRect(b)
        try {
            val borderColor = PixelChromeMath.applyDrawableAlpha(style.borderColor, drawableAlpha)
            if ((borderColor ushr 24) != 0) {
                paint.color = borderColor
                PixelStaircaseFrame.forEachStaircaseSpan(
                    left = b.left,
                    top = b.top,
                    right = b.right,
                    bottom = b.bottom,
                    pixelSize = pSize,
                    cornerSteps = PixelStaircaseFrame.PILL_CORNER
                ) { l, t, r, bot ->
                    canvas.drawRect(l.toFloat(), t.toFloat(), r.toFloat(), bot.toFloat(), paint)
                }
            }
            val fillColor = PixelChromeMath.applyDrawableAlpha(style.fillColor, drawableAlpha)
            val intLeft = b.left + pSize
            val intTop = b.top + pSize
            val intRight = b.right - pSize
            val intBottom = b.bottom - pSize
            if ((fillColor ushr 24) != 0 && intRight > intLeft && intBottom > intTop) {
                paint.color = fillColor
                PixelStaircaseFrame.forEachStaircaseSpan(
                    left = intLeft,
                    top = intTop,
                    right = intRight,
                    bottom = intBottom,
                    pixelSize = pSize,
                    cornerSteps = PixelStaircaseFrame.NO_CORNER
                ) { l, t, r, bot ->
                    canvas.drawRect(l.toFloat(), t.toFloat(), r.toFloat(), bot.toFloat(), paint)
                }
            }
        } finally {
            canvas.restoreToCount(save)
        }
    }

    override fun setAlpha(alpha: Int) {
        drawableAlpha = alpha.coerceIn(0, 255)
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/** Procedural pixel Poké Ball indicator (`CLOSED`, `OPEN`, `MUTED`). */
class PixelPokeBallDrawable(
    private var ballState: PixelBallState = PixelBallState.CLOSED,
    pixelSize: Int = 2,
    private val compact: Boolean = false
) : Drawable() {

    private val pSize = pixelSize.coerceAtLeast(1)
    private var drawableAlpha: Int = 255
    private val paint = Paint().apply {
        isAntiAlias = false
        style = Paint.Style.FILL
    }

    fun setBallState(newState: PixelBallState) {
        if (newState == ballState) return
        ballState = newState
        invalidateSelf()
    }

    private fun logicalSize(): Int =
        if (compact) PixelPokeBallArt.COMPACT_SIZE else PixelPokeBallArt.SIZE

    override fun getIntrinsicWidth(): Int = logicalSize() * pSize
    override fun getIntrinsicHeight(): Int = logicalSize() * pSize

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty || drawableAlpha <= 0) return
        val save = canvas.save()
        canvas.clipRect(b)
        try {
            PixelPokeBallArt.forEachScaledRect(
                boundsLeft = b.left,
                boundsTop = b.top,
                boundsRight = b.right,
                boundsBottom = b.bottom,
                state = ballState,
                compact = compact
            ) { l, t, r, bot, color ->
                val effective = PixelChromeMath.applyDrawableAlpha(color, drawableAlpha)
                if ((effective ushr 24) != 0) {
                    paint.color = effective
                    canvas.drawRect(l.toFloat(), t.toFloat(), r.toFloat(), bot.toFloat(), paint)
                }
            }
        } finally {
            canvas.restoreToCount(save)
        }
    }

    override fun setAlpha(alpha: Int) {
        drawableAlpha = alpha.coerceIn(0, 255)
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
