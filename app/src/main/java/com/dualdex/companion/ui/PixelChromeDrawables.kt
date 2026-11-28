package com.dualdex.companion.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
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
        layerSteps = Array(count) { IntArray(0) }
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
        if (b.isEmpty) return
        val p = pSize.toFloat()

        for (i in spec.layers.indices) {
            val layer = spec.layers[i]
            if (layer.borderPixels <= 0 || layer.color == Color.TRANSPARENT) continue
            val insetPx = layerInsets[i] * p
            drawStaircaseShape(
                canvas = canvas,
                left = b.left + insetPx,
                top = b.top + insetPx,
                right = b.right - insetPx,
                bottom = b.bottom - insetPx,
                pixelSize = p,
                cornerSteps = layerSteps[i],
                color = layer.color
            )
        }

        val intInsetPx = interiorInset * p
        val intLeft = b.left + intInsetPx
        val intTop = b.top + intInsetPx
        val intRight = b.right - intInsetPx
        val intBottom = b.bottom - intInsetPx
        if (intRight <= intLeft || intBottom <= intTop) return

        if (spec.fillColor != Color.TRANSPARENT) {
            drawStaircaseShape(
                canvas = canvas,
                left = intLeft,
                top = intTop,
                right = intRight,
                bottom = intBottom,
                pixelSize = p,
                cornerSteps = interiorSteps,
                color = spec.fillColor
            )
        }

        val topBand = spec.topBandColor
        val splitRows = spec.splitRowPixels
        if (topBand != null && topBand != Color.TRANSPARENT && splitRows != null && splitRows > 0) {
            val bandBottom = (intTop + splitRows * p).coerceAtMost(intBottom)
            paint.color = topBand
            val topCornerCount = interiorSteps.size
            for (r in 0 until topCornerCount) {
                val y0 = intTop + r * p
                val y1 = (y0 + p).coerceAtMost(bandBottom)
                if (y0 >= bandBottom) break
                val xIn = interiorSteps[r] * p
                if (intRight - xIn > intLeft + xIn) {
                    canvas.drawRect(intLeft + xIn, y0, intRight - xIn, y1, paint)
                }
            }
            val midTop = intTop + topCornerCount * p
            if (bandBottom > midTop) {
                canvas.drawRect(intLeft, midTop, intRight, bandBottom, paint)
            }
        }

        val topRowInset = (interiorSteps.firstOrNull() ?: 0) * p
        if (spec.highlightColor != Color.TRANSPARENT && intBottom - intTop >= p && intRight - intLeft > topRowInset * 2f) {
            paint.color = spec.highlightColor
            canvas.drawRect(intLeft + topRowInset, intTop, intRight - topRowInset, intTop + p, paint)
        }
        if (spec.shadowColor != Color.TRANSPARENT && intBottom - intTop >= p * 2f && intRight - intLeft > topRowInset * 2f) {
            paint.color = spec.shadowColor
            canvas.drawRect(intLeft + topRowInset, intBottom - p, intRight - topRowInset, intBottom, paint)
        }
    }

    override fun getPadding(padding: Rect): Boolean {
        val pad = interiorInset * pSize
        padding.set(pad, pad, pad, pad)
        return pad > 0
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    companion object {
        internal fun drawStaircaseShape(
            canvas: Canvas,
            left: Float,
            top: Float,
            right: Float,
            bottom: Float,
            pixelSize: Float,
            cornerSteps: IntArray,
            color: Int,
            paint: Paint? = null
        ) {
            if (right <= left || bottom <= top || color == Color.TRANSPARENT) return
            val activePaint = paint ?: sharedPaint
            activePaint.color = color
            val steps = cornerSteps.size
            for (r in 0 until steps) {
                val xIn = cornerSteps[r] * pixelSize
                val rowLeft = left + xIn
                val rowRight = right - xIn
                if (rowRight <= rowLeft) continue
                val topY0 = top + r * pixelSize
                val topY1 = (topY0 + pixelSize).coerceAtMost(bottom)
                if (topY1 > topY0) {
                    canvas.drawRect(rowLeft, topY0, rowRight, topY1, activePaint)
                }
                val botY1 = bottom - r * pixelSize
                val botY0 = (botY1 - pixelSize).coerceAtLeast(top)
                if (botY1 > botY0 && botY0 >= topY1) {
                    canvas.drawRect(rowLeft, botY0, rowRight, botY1, activePaint)
                }
            }
            val midTop = top + steps * pixelSize
            val midBottom = bottom - steps * pixelSize
            if (midBottom > midTop) {
                canvas.drawRect(left, midTop, right, midBottom, activePaint)
            }
        }

        private val sharedPaint = Paint().apply {
            isAntiAlias = false
            style = Paint.Style.FILL
        }
    }
}

/**
 * Procedural GBA-style pixel HP bar drawable with stepped bezel, optional `"HP"` tag in
 * [PixelFont], two-tone fill (`>50%` green, `>20%` yellow, `<=20%` red), and guaranteed `>= 1`
 * pixel while `currentHp > 0`.
 */
class PixelHpBarDrawable(
    pixelSize: Int = 2,
    private val showLabel: Boolean = true
) : Drawable() {

    private val pSize = pixelSize.coerceAtLeast(1)
    private var currentHp = 0
    private var maxHp = 0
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
        if (b.isEmpty) return
        val p = pSize.toFloat()
        val level = PixelHpBarMath.levelFor(currentHp, maxHp)
        val colors = PixelHpBarMath.colorsFor(level)

        val totalLogicalH = LOGICAL_HEIGHT
        val barTop = b.top + ((b.height() - totalLogicalH * p) / 2f).coerceAtLeast(0f)
        var barLeft = b.left.toFloat()

        if (showLabel) {
            // Crisp dark badge backing + "HP" label in PixelFont.
            val tagW = (HP_TAG_WIDTH + 2) * p
            val tagH = totalLogicalH * p
            paint.color = colors.outline
            canvas.drawRect(barLeft, barTop, barLeft + tagW, barTop + tagH, paint)
            val textOriginX = barLeft + p
            val textOriginY = barTop + p
            paint.color = colors.labelColor
            PixelFont.forEachInk("HP", 0, 0) { gx, gy ->
                canvas.drawRect(
                    textOriginX + gx * p,
                    textOriginY + gy * p,
                    textOriginX + (gx + 1) * p,
                    textOriginY + (gy + 1) * p,
                    paint
                )
            }
            barLeft += tagW
        }

        val bezelRight = b.right.toFloat()
        val bezelTop = barTop + p
        val bezelBottom = barTop + (totalLogicalH - 1) * p
        if (bezelRight - barLeft < p * 4f) return

        // Stepped bezel outline.
        paint.color = colors.outline
        canvas.drawRect(barLeft, bezelTop, bezelRight, bezelBottom, paint)

        val trackLeft = barLeft + p
        val trackRight = bezelRight - p
        val trackTop = bezelTop + p
        val trackBottom = bezelBottom - p
        val trackLogicalW = ((trackRight - trackLeft) / p).toInt().coerceAtLeast(0)
        if (trackLogicalW <= 0) return

        paint.color = colors.emptyTrack
        canvas.drawRect(trackLeft, trackTop, trackRight, trackBottom, paint)

        val filledLogical = PixelHpBarMath.scaledFillPixels(currentHp, maxHp, trackLogicalW)
        if (filledLogical > 0) {
            val fillRight = if (filledLogical >= trackLogicalW) {
                trackRight
            } else {
                trackLeft + filledLogical * p
            }
            paint.color = colors.highlight
            canvas.drawRect(trackLeft, trackTop, fillRight, trackTop + p, paint)
            paint.color = colors.main
            canvas.drawRect(trackLeft, trackTop + p, fillRight, trackBottom, paint)
        }
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    companion object {
        private val HP_TAG_WIDTH = PixelFont.measure("HP")
        const val LOGICAL_HEIGHT = 9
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
        if (b.isEmpty) return
        val p = pSize.toFloat()
        PixelFrameDrawable.drawStaircaseShape(
            canvas = canvas,
            left = b.left.toFloat(),
            top = b.top.toFloat(),
            right = b.right.toFloat(),
            bottom = b.bottom.toFloat(),
            pixelSize = p,
            cornerSteps = PixelStaircaseFrame.PILL_CORNER,
            color = style.borderColor,
            paint = paint
        )
        PixelFrameDrawable.drawStaircaseShape(
            canvas = canvas,
            left = b.left + p,
            top = b.top + p,
            right = b.right - p,
            bottom = b.bottom - p,
            pixelSize = p,
            cornerSteps = IntArray(0),
            color = style.fillColor,
            paint = paint
        )
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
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
        if (b.isEmpty) return
        val size = logicalSize()
        val p = minOf(b.width() / size, b.height() / size).coerceAtLeast(1).toFloat()
        val ox = b.left + (b.width() - size * p) / 2f
        val oy = b.top + (b.height() - size * p) / 2f
        PixelPokeBallArt.forEachPixel(ballState, compact) { col, row, color ->
            paint.color = color
            val x0 = ox + col * p
            val y0 = oy + row * p
            canvas.drawRect(x0, y0, x0 + p, y0 + p, paint)
        }
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
