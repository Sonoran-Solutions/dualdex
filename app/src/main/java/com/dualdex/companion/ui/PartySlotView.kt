package com.dualdex.companion.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import com.dualdex.pokemon.DecodedIcon

/**
 * Everything one slot keeps that is decoded or drawn from the player's ROM: the icon, its frame
 * bitmaps, and the rendered slot. It holds artwork only while the slot is attached, because a
 * detached Party view stays cached and nothing would tell it that the game was closed.
 * Generic over the bitmap type [B] so these lifetime rules are unit tested without Android.
 */
internal class PartySlotArtwork<B : Any>(
    private val toFrame: (DecodedIcon, Int) -> B,
    private val recycle: (B) -> Unit
) {
    private var attached = false
    private var frames: List<B> = emptyList()
    var icon: DecodedIcon? = null
        private set
    var rendered: B? = null
        private set

    fun attach() {
        attached = true
    }

    /** Drops and recycles everything; until the next [attach] nothing is accepted. */
    fun detach() {
        attached = false
        setIcon(null)
        recycleRendered()
    }

    /** Returns true when the slot must be redrawn. */
    fun setIcon(next: DecodedIcon?): Boolean {
        val accepted = next.takeIf { attached }
        if (accepted == icon) return false
        frames.forEach(recycle)
        frames = emptyList()
        icon = accepted
        return true
    }

    /** Replaces the rendered slot with [create]'s bitmap; null while detached. */
    fun newRendered(create: () -> B): B? {
        recycleRendered()
        if (attached) rendered = create()
        return rendered
    }

    fun frame(index: Int): B? {
        val current = icon ?: return null
        if (frames.isEmpty()) frames = current.frames.indices.map { toFrame(current, it) }
        return frames.getOrNull(index)
    }

    private fun recycleRendered() {
        rendered?.let(recycle)
        rendered = null
    }
}

/**
 * One in-game-style party slot (issue #151), drawn procedurally on the GBA pixel grid.
 *
 * The slot is rendered at one GBA pixel per bitmap pixel into a tiny bitmap, then blitted at an
 * integer scale with filtering off, so every element lands on the same pixel grid. All artwork
 * (frame, Poké Ball, font, palette) is original and drawn in code: no game graphics are bundled.
 * A mini-icon extracted at runtime from the player's own ROM (issue #151 phase 2) replaces the
 * large Poké Ball when one is supplied; without one this is the complete fallback renderer.
 */
class PartySlotView(context: Context) : View(context) {

    private data class SlotPalette(val outline: Int, val top: Int, val bottom: Int, val highlight: Int, val shadow: Int)

    private var state: PartySlotState? = null
    private var index = 0
    private var scale = 1
    private var windowWidth = PartySlotModel.MIN_WINDOW_WIDTH
    private val artwork = PartySlotArtwork(DecodedIcon::toBitmap, Bitmap::recycle)
    private var bitmapCanvas: Canvas? = null
    private var bobUp = false
    private val pixel = Paint().apply { isAntiAlias = false }
    private val blit = Paint().apply { isFilterBitmap = false; isAntiAlias = false; isDither = false }
    private val dest = Rect()
    private val iconDest = Rect()

    private val bobTick = object : Runnable {
        override fun run() {
            // Re-checked every tick so turning animations off mid-bob stops it at rest.
            if (!shouldBob()) {
                bobUp = false
                render()
                return
            }
            bobUp = !bobUp
            render()
            postDelayed(this, BOB_INTERVAL_MS)
        }
    }

    init {
        isFocusable = true
        isFocusableInTouchMode = false
        isClickable = true
        setPadding(0, 0, 0, 0)
    }

    fun setIndex(value: Int) {
        index = value
        contentDescription = PartySlotModel.accessibilityLabel(index, state)
    }

    fun setGrid(scale: Int, windowWidth: Int) {
        if (this.scale == scale && this.windowWidth == windowWidth && artwork.rendered != null) return
        this.scale = scale
        this.windowWidth = windowWidth
        createBitmap()
        render()
    }

    private fun createBitmap() {
        val w = windowWidth + PartySlotModel.PAD * 2
        val h = PartySlotModel.slotViewHeight
        bitmapCanvas = artwork.newRendered { Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888) }?.let { Canvas(it) }
    }

    /** Binds new data; an identical state is a no-op so a 10 Hz poll does not repaint. */
    fun bind(newState: PartySlotState?) {
        if (newState == state && artwork.rendered != null) return
        val previous = state
        state = newState
        val empty = newState == null
        isClickable = !empty
        isFocusable = !empty
        contentDescription = PartySlotModel.accessibilityLabel(index, newState)
        // Re-evaluate on selection, visual state, fallen, or active-lead changes.
        if (previous?.selected != newState?.selected ||
            previous?.visualState != newState?.visualState ||
            previous?.isFallenNuzlocke != newState?.isFallenNuzlocke ||
            previous?.isActiveLead != newState?.isActiveLead
        ) updateBob()
        render()
    }

    /**
     * Binds the species mini-icon extracted from the running ROM.
     * When null, the slot gracefully falls back to its built-in procedural Poké Ball artwork.
     * Ignored while detached: the host refreshes its slots again once they are attached.
     */
    fun setSpeciesIcon(icon: DecodedIcon?) {
        if (artwork.setIcon(icon)) render()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        artwork.attach()
        createBitmap()
        updateBob()
        render()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(bobTick)
        bitmapCanvas = null
        artwork.detach()
        super.onDetachedFromWindow()
    }

    private fun resolveIconBitmap(bobFrame: Boolean): Bitmap? {
        val icon = artwork.icon ?: return null
        return artwork.frame(
            PartySlotModel.iconFrame(animating = shouldBob(), secondBeat = bobFrame, frameCount = icon.frames.size)
        )
    }

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        render()
    }

    /** The selected slot's icon (or Poké Ball) idles like the game's, unless animations are off. */
    private fun updateBob() {
        removeCallbacks(bobTick)
        bobUp = false
        if (shouldBob()) postDelayed(bobTick, BOB_INTERVAL_MS)
    }

    private fun shouldBob(): Boolean {
        return isAttachedToWindow && PartySlotModel.shouldAnimate(state, ValueAnimator.areAnimatorsEnabled())
    }

    override fun onDraw(canvas: Canvas) {
        val bmp = artwork.rendered ?: return
        val w = bmp.width * scale
        val h = bmp.height * scale
        val left = (width - w) / 2
        val top = (height - h) / 2
        dest.set(left, top, left + w, top + h)
        canvas.drawBitmap(bmp, null, dest, blit)
    }

    // ---- 1× rendering -------------------------------------------------------------------------

    private fun render() {
        val c = bitmapCanvas ?: return
        c.drawColor(0, android.graphics.PorterDuff.Mode.CLEAR)
        val s = state
        val visualState = PartySlotModel.visualStateFor(s)
        val pal = paletteFor(visualState)
        val ox = PartySlotModel.PAD
        val oy = PartySlotModel.PAD
        val w = windowWidth
        val h = PartySlotModel.WINDOW_HEIGHT

        // Window: staircase corners, 1px outline, two bands, bevel highlight and shadow rows.
        shape(c, ox, oy, w, h, OUTER_CORNER, pal.outline, 0 until h)
        shape(c, ox + 1, oy + 1, w - 2, h - 2, INNER_CORNER, pal.bottom, 0 until h - 2)
        shape(c, ox + 1, oy + 1, w - 2, h - 2, INNER_CORNER, pal.top, 0 until BAND_SPLIT - 1)
        shape(c, ox + 1, oy + 1, w - 2, h - 2, INNER_CORNER, pal.highlight, 0 until 1)
        shape(c, ox + 1, oy + 1, w - 2, h - 2, INNER_CORNER, pal.shadow, h - 3 until h - 2)

        if (s != null) {
            if (s.isActiveLead) {
                drawLeadAccent(c, ox, oy, w, h)
            }
            val faintedOrFallen =
                visualState == PartySlotVisualState.FAINTED ||
                    visualState == PartySlotVisualState.SELECTED_FAINTED ||
                    s.isFallenNuzlocke
            val ballState = when {
                faintedOrFallen -> PixelBallState.MUTED
                s.selected || s.isActiveLead -> PixelBallState.OPEN
                else -> PixelBallState.CLOSED
            }
            val bob = if (bobUp) -1 else 0
            var hasSpeciesIcon = false
            if (s.isFallenNuzlocke && !s.isEgg) {
                shape(c, ox + 1, oy + 1, w - 2, h - 2, INNER_CORNER, FALLEN_SCRIM, 0 until h - 2)
                drawGravestone(c, ox + 3, oy + 4)
            } else {
                val iconBmp = if (PartySlotModel.mayShowIcon(s)) resolveIconBitmap(bobUp) else null
                if (iconBmp != null) {
                    val iconLeft = ox + PartySlotModel.ICON_X
                    val iconTop = oy + PartySlotModel.ICON_Y
                    iconDest.set(
                        iconLeft, iconTop, iconLeft + PartySlotModel.ICON_SIZE, iconTop + PartySlotModel.ICON_SIZE
                    )
                    c.drawBitmap(iconBmp, null, iconDest, blit)
                    hasSpeciesIcon = true
                } else {
                    drawBall(c, ox + 3, oy + 3 + bob, ballState, compact = false)
                }
            }
            if (s.isEgg) {
                text(c, "Egg", ox + 4, oy + 16, TEXT, TEXT_SHADOW, w - 8)
                if (s.isActiveLead) {
                    drawLeadBadge(c, ox + 18, oy + 4, (ox + w - 4) - (ox + 18))
                }
            } else {
                val layout = if (hasSpeciesIcon) PartySlotModel.ICON_LAYOUT else PartySlotModel.BALL_LAYOUT
                drawDetails(c, s, ox, oy, w, layout, ballState)
            }
        } else {
            drawBall(c, ox + 3, oy + 3, PixelBallState.MUTED, compact = false)
            text(c, "---", ox + 4, oy + 18, MUTED_TEXT, TEXT_SHADOW, w - 8, shadow = false)
        }

        if (isPressed && s != null) {
            pixel.color = PRESS_OVERLAY
            c.drawRect(ox.toFloat(), oy.toFloat(), (ox + w).toFloat(), (oy + h).toFloat(), pixel)
        }
        if (isFocused && s != null) drawFocusCursor(c, w + PartySlotModel.PAD * 2, h + PartySlotModel.PAD * 2)
        invalidate()
    }

    private fun drawDetails(
        c: Canvas,
        s: PartySlotState,
        ox: Int,
        oy: Int,
        w: Int,
        layout: PartySlotLayout,
        ballState: PixelBallState
    ) {
        val iconLayout = layout.compactBall
        val levelX = ox + if (iconLayout) layout.textX else 18
        val levelY = oy + layout.levelY
        val edge = ox + w - 4
        val levelText = "Lv${s.level}"
        text(c, levelText, levelX, levelY, TEXT, TEXT_SHADOW, edge - levelX)
        var right = edge
        s.gender?.let { g ->
            val gw = PixelFont.measure(g.toString())
            text(c, g.toString(), right - gw, levelY, if (g == '♀') FEMALE else MALE, TEXT_SHADOW, gw)
            right -= gw + 2
        }
        // Beside an icon the badges get their own row; otherwise they share the level's row.
        val status = s.status?.let { PixelStatusPalette.forLabel(it) }
        val statusWidth = status?.let { PixelFont.measure(it.code) + 4 } ?: 0
        val badgeY = oy + layout.badgeY
        var badgeX = levelX + PixelFont.measure(levelText) + 2
        if (iconLayout) {
            right = edge
            badgeX = ox + layout.statusX + if (status != null) statusWidth + 2 else 0
        }
        if (s.shiny && badgeX + 5 <= right) {
            text(c, "★", badgeX, badgeY, STAR, TEXT_SHADOW, 5)
            badgeX += 7
        }
        if (s.isActiveLead && right > badgeX) {
            drawLeadBadge(c, badgeX, badgeY - 1, right - badgeX)
        }

        val nameY = oy + layout.nameY
        val nameMaxWidth = if (layout.compactBall) {
            drawBall(c, edge - PixelPokeBallArt.COMPACT_SIZE, nameY, ballState, compact = true)
            w - 16
        } else {
            w - 8
        }
        text(c, s.name, ox + 4, nameY, TEXT, TEXT_SHADOW, nameMaxWidth)

        // HP label + bar (shared PixelHpBarMath thresholds and colors).
        val level = PixelHpBarMath.levelFor(s.currentHp, s.maxHp)
        val hpColors = PixelHpBarMath.colorsFor(level)
        val hpX = ox + layout.textX
        text(c, "HP", hpX, oy + layout.hpBarY, hpColors.labelColor, TEXT_SHADOW, 11)
        val barX = hpX + 13
        val barW = edge - barX
        val barY = oy + layout.hpBarY + 1
        rect(c, barX, barY, barW, 5, hpColors.outline)
        val inner = barW - 2
        rect(c, barX + 1, barY + 1, inner, 3, hpColors.emptyTrack)
        val filled = PixelHpBarMath.scaledFillPixels(s.currentHp, s.maxHp, inner)
        if (filled > 0) {
            rect(c, barX + 1, barY + 1, filled, 1, hpColors.highlight)
            rect(c, barX + 1, barY + 2, filled, 2, hpColors.main)
        }

        val hpText = "${s.currentHp}/${s.maxHp}"
        val hpW = PixelFont.measure(hpText)
        text(c, hpText, edge - hpW, oy + layout.hpTextY, TEXT, TEXT_SHADOW, hpW)

        if (status != null) {
            val bx = ox + layout.statusX
            val by = oy + layout.statusY
            if (iconLayout || bx + statusWidth < edge - hpW) {
                rect(c, bx, by, statusWidth, 9, status.borderColor)
                rect(c, bx + 1, by + 1, statusWidth - 2, 7, status.fillColor)
                // Badge text uses the cap rows only, so it fits the 7px plate.
                text(c, status.code, bx + 2, by + 1, status.textColor, TEXT_SHADOW, statusWidth - 4, shadow = false)
            }
        }
    }

    private fun drawLeadAccent(c: Canvas, ox: Int, oy: Int, w: Int, h: Int) {
        // Crisp 1px top lead bevel + 2px left lead tab inside the outer staircase border.
        rect(c, ox + 2, oy + 1, w - 4, 1, LEAD_ACCENT)
        rect(c, ox + 1, oy + 2, 1, h - 4, LEAD_ACCENT)
    }

    private fun drawLeadBadge(c: Canvas, x: Int, y: Int, availableWidth: Int) {
        val label = when {
            PixelFont.measure("LEAD") + 4 <= availableWidth -> "LEAD"
            PixelFont.measure("1ST") + 4 <= availableWidth -> "1ST"
            PixelFont.measure("L") + 4 <= availableWidth -> "L"
            else -> return
        }
        val bw = PixelFont.measure(label) + 4
        val bx = x + (availableWidth - bw).coerceAtLeast(0)
        rect(c, bx, y, bw, 9, LEAD_BADGE_OUTLINE)
        rect(c, bx + 1, y + 1, bw - 2, 7, LEAD_ACCENT)
        text(c, label, bx + 2, y + 1, LEAD_BADGE_TEXT, TEXT_SHADOW, bw - 4, shadow = false)
    }

    private fun drawFocusCursor(c: Canvas, w: Int, h: Int) {
        val len = 7
        pixel.color = DualDexTheme.Color.focusRing
        // Four corner brackets in the padding: a game-style cursor, distinct from the selected frame.
        rect(c, 0, 0, len, 2, pixel.color); rect(c, 0, 0, 2, len, pixel.color)
        rect(c, w - len, 0, len, 2, pixel.color); rect(c, w - 2, 0, 2, len, pixel.color)
        rect(c, 0, h - 2, len, 2, pixel.color); rect(c, 0, h - len, 2, len, pixel.color)
        rect(c, w - len, h - 2, len, 2, pixel.color); rect(c, w - 2, h - len, 2, len, pixel.color)
    }

    private fun drawBall(c: Canvas, x: Int, y: Int, ballState: PixelBallState, compact: Boolean) {
        PixelPokeBallArt.forEachPixel(ballState, compact) { col, row, color ->
            rect(c, x + col, y + row, 1, 1, color)
        }
    }

    private fun drawGravestone(c: Canvas, x: Int, y: Int) {
        GRAVESTONE.forEachIndexed { row, line ->
            line.forEachIndexed { col, ch ->
                val color = GRAVESTONE_COLORS[ch] ?: return@forEachIndexed
                rect(c, x + col, y + row, 1, 1, color)
            }
        }
    }

    private fun text(
        c: Canvas, value: String, x: Int, y: Int, color: Int, shadowColor: Int, maxWidth: Int,
        shadow: Boolean = true
    ) {
        val fitted = PixelFont.fit(value, maxWidth)
        if (shadow) {
            pixel.color = shadowColor
            PixelFont.forEachInk(fitted, x, y) { px, py ->
                c.drawRect(px + 1f, py.toFloat(), px + 2f, py + 2f, pixel)
                c.drawRect(px.toFloat(), py + 1f, px + 1f, py + 2f, pixel)
            }
        }
        pixel.color = color
        PixelFont.forEachInk(fitted, x, y) { px, py -> c.drawRect(px.toFloat(), py.toFloat(), px + 1f, py + 1f, pixel) }
    }

    private fun rect(c: Canvas, x: Int, y: Int, w: Int, h: Int, color: Int) {
        if (w <= 0 || h <= 0) return
        pixel.color = color
        c.drawRect(x.toFloat(), y.toFloat(), (x + w).toFloat(), (y + h).toFloat(), pixel)
    }

    /** Fills the rows [rows] of a w×h shape whose corners step in by [corner] per row. */
    private fun shape(c: Canvas, x: Int, y: Int, w: Int, h: Int, corner: IntArray, color: Int, rows: IntRange) {
        pixel.color = color
        for (r in rows) {
            if (r !in 0 until h) continue
            val inset = corner.getOrElse(minOf(r, h - 1 - r)) { 0 }
            c.drawRect((x + inset).toFloat(), (y + r).toFloat(), (x + w - inset).toFloat(), (y + r + 1).toFloat(), pixel)
        }
    }

    private fun paletteFor(visualState: PartySlotVisualState): SlotPalette = when (visualState) {
        PartySlotVisualState.NORMAL -> NORMAL
        PartySlotVisualState.SELECTED -> SELECTED
        PartySlotVisualState.FAINTED -> FAINTED
        PartySlotVisualState.SELECTED_FAINTED -> SELECTED_FAINTED
        PartySlotVisualState.NO_HP_NORMAL -> NO_HP
        PartySlotVisualState.NO_HP_SELECTED -> NO_HP_SELECTED
    }

    private companion object {
        const val BOB_INTERVAL_MS = 300L
        const val BAND_SPLIT = 26
        val OUTER_CORNER = PixelStaircaseFrame.DEFAULT_OUTER_CORNER
        val INNER_CORNER = PixelStaircaseFrame.DEFAULT_INNER_CORNER

        // Original palette, tuned to sit on the Navigator LCD without outshining the game.
        val NORMAL = SlotPalette(0xFF0E2A3C.toInt(), 0xFF3D7DB5.toInt(), 0xFF2F6898.toInt(), 0xFF86C4EE.toInt(), 0xFF22507A.toInt())
        val SELECTED = SlotPalette(0xFFF8F8F8.toInt(), 0xFF5AAAE2.toInt(), 0xFF4A93CB.toInt(), 0xFFC0E8FF.toInt(), 0xFF3473A8.toInt())
        val FAINTED = SlotPalette(0xFF3A121C.toInt(), 0xFFA84A5A.toInt(), 0xFF8E3A4A.toInt(), 0xFFE29098.toInt(), 0xFF6E2A38.toInt())
        val SELECTED_FAINTED = SlotPalette(0xFFF8F8F8.toInt(), 0xFFC8626F.toInt(), 0xFFB04F5D.toInt(), 0xFFF8B8C0.toInt(), 0xFF8A3846.toInt())
        val NO_HP = NORMAL.copy(bottom = NORMAL.top)
        val NO_HP_SELECTED = SELECTED.copy(bottom = SELECTED.top)

        val TEXT = 0xFFF8F8F8.toInt()
        val MUTED_TEXT = 0xFFD8EEFC.toInt()
        val TEXT_SHADOW = 0xFF1A2A3A.toInt()
        val MALE = 0xFF9CC4FF.toInt()
        val FEMALE = 0xFFFFA8B4.toInt()
        val STAR = 0xFFFFE178.toInt()
        val LEAD_ACCENT = DualDexTheme.Pixel.leadAccent
        val LEAD_BADGE_OUTLINE = 0xFF18202B.toInt()
        val LEAD_BADGE_TEXT = 0xFF141820.toInt()
        val PRESS_OVERLAY = 0x30FFFFFF
        val FALLEN_SCRIM = 0x340A1018

        /** Original 11×11 pixel-art gravestone icon for fallen Nuzlocke Pokémon. */
        val GRAVESTONE = listOf(
            "..kkkkkkk..",
            ".khhhhsssk.",
            "khhssssssdk",
            "khsssdsssdk",
            "khssdddssdk",
            "khsssdsssdk",
            "khsssdsssdk",
            "khsssssssdk",
            "kkkkkkkkkkk",
            "kbbbbbbdddk",
            "kkkkkkkkkkk",
        )
        val GRAVESTONE_COLORS = mapOf(
            'k' to 0xFF1A1E24.toInt(),
            'h' to 0xFFE4EAEF.toInt(),
            's' to 0xFFAAB4BE.toInt(),
            'd' to 0xFF5A6470.toInt(),
            'b' to 0xFF7D8792.toInt(),
        )
    }
}

/**
 * Lays out the six [PartySlotView]s at the largest integer scale that fits the width and
 * [maxHeightFraction] of the height it is offered (3×2 on the Thor's wide bottom screen).
 * Slots never go below the 48dp touch target; when six of them cannot fit the height budget,
 * the grid caps itself at that budget and scrolls instead of clipping.
 */
class PartySlotGrid(context: Context, onSlotClicked: (Int) -> Unit) : ScrollView(context) {
    private val gap = context.dp(DualDexTheme.Spacing.tight)
    private val minScale = PartySlotModel.minScaleFor(context.dp(DualDexTheme.Spacing.touchTarget))
    private var spec = PartySlotModel.chooseGrid(0, 0, gap, minScale)
    var maxHeightFraction = 0.55f

    /** Host content height used when this grid is measured without a height bound; 0 = unknown. */
    private var viewportHeightBudgetField: Int = 0
    var viewportHeightBudgetPx: Int
        get() = viewportHeightBudgetField
        set(value) {
            if (viewportHeightBudgetField != value) {
                viewportHeightBudgetField = value
                requestLayout()
            }
        }

    /**
     * Measure-pass variant used by the host's `onMeasure`: marks this grid and its parent for
     * re-measure via [forceLayout] instead of posting a mid-measure [requestLayout].
     */
    internal fun setViewportHeightBudgetFromMeasure(value: Int) {
        if (viewportHeightBudgetField != value) {
            viewportHeightBudgetField = value
            forceLayout()
            (parent as? View)?.forceLayout()
        }
    }

    val slots: List<PartySlotView> = List(PartySlotModel.SLOT_COUNT) { i ->
        PartySlotView(context).apply {
            setIndex(i)
            setOnClickListener { onSlotClicked(i) }
        }
    }

    private val slotLayout = object : ViewGroup(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            slots.forEach {
                it.setGrid(spec.scale, spec.windowWidth)
                it.measure(
                    MeasureSpec.makeMeasureSpec(spec.cellWidth, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(spec.slotPixelHeight, MeasureSpec.EXACTLY)
                )
            }
            setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), spec.totalHeight(gap))
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            slots.forEachIndexed { i, slot ->
                val x = (i % spec.columns) * (spec.cellWidth + gap)
                val y = (i / spec.columns) * (spec.slotPixelHeight + gap)
                slot.layout(x, y, x + slot.measuredWidth, y + slot.measuredHeight)
            }
        }
    }

    init {
        isVerticalScrollBarEnabled = true
        slots.forEach { slotLayout.addView(it) }
        addView(slotLayout)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val budget = PartySlotModel.resolveHeightBudget(
            offeredHeightPx = MeasureSpec.getSize(heightMeasureSpec),
            isUnspecified = MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED,
            maxHeightFraction = maxHeightFraction,
            viewportHeightBudgetPx = viewportHeightBudgetPx,
            fallbackDisplayHeightPx = resources.displayMetrics.heightPixels
        )
        spec = PartySlotModel.chooseGrid(width, budget, gap, minScale)
        val natural = spec.totalHeight(gap)
        slotLayout.measure(
            MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(natural, MeasureSpec.EXACTLY)
        )
        // At least one full row stays visible; the rest scrolls when the budget is smaller.
        setMeasuredDimension(width, minOf(natural, budget.coerceAtLeast(spec.slotPixelHeight)))
    }
}
