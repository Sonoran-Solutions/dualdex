package com.dualdex.companion.ui

import com.dualdex.adaptive.CompanionHostMode
import com.dualdex.adaptive.RectPx
import com.dualdex.adaptive.ResolvedAdaptiveLayout
import kotlin.math.abs
import kotlin.math.roundToInt

enum class QuickPillAction { EXPAND_COMPANION, FAST_FORWARD, QUICK_SAVE, QUICK_LOAD, REWIND, PAUSE_MENU }

enum class PillEdge { LEFT, RIGHT }

/** Where the user parked the pill. The height is a fraction, so it survives rotation and resizing. */
data class QuickPillAnchor(val edge: PillEdge = PillEdge.RIGHT, val verticalFraction: Float = 0.4f)

data class QuickPillButton(
    val action: QuickPillAction,
    val label: String,
    val contentDescription: String,
    val enabled: Boolean
)

/** Everything the pill draws. Times are uptime milliseconds supplied by the caller. */
data class FullscreenQuickPillState(
    val expanded: Boolean = false,
    /** Idle: drawn at low opacity until the next touch or battle. */
    val faded: Boolean = false,
    val dragging: Boolean = false,
    val battleAlert: Boolean = false,
    val hasRom: Boolean = false,
    val speed: Int = 1,
    val raHardcoreActive: Boolean = false,
    /** The user's Rewind setting; when off the pill offers no Rewind button. */
    val rewindEnabled: Boolean = false,
    val anchor: QuickPillAnchor = QuickPillAnchor(),
    val lastInteractionMs: Long = 0L
) {
    val alpha: Float get() = if (faded) FullscreenQuickPillModel.IDLE_ALPHA else FullscreenQuickPillModel.ACTIVE_ALPHA
}

/** Pure rules for [FullscreenQuickPillView]: visibility, idle fade, buttons, Hardcore gating and placement. */
object FullscreenQuickPillModel {
    const val IDLE_TIMEOUT_MS = 3_000L
    const val ACTIVE_ALPHA = 0.95f
    const val IDLE_ALPHA = 0.35f

    /**
     * Only while the game fills this window with the companion collapsed. A companion on another
     * display is not collapsed, so dual-screen handhelds never show the pill.
     */
    fun isVisible(layout: ResolvedAdaptiveLayout, renderSafe: RectPx, sheetOpen: Boolean): Boolean {
        val modal = layout.companionHostMode == CompanionHostMode.MODAL_SIDE_SHEET ||
            layout.companionHostMode == CompanionHostMode.MODAL_FULL_SHEET
        return modal && !sheetOpen && layout.gamePaneRect == renderSafe
    }

    // -- State machine ------------------------------------------------------------------------

    fun touched(state: FullscreenQuickPillState, nowMs: Long) = state.copy(faded = false, lastInteractionMs = nowMs)

    fun toggled(state: FullscreenQuickPillState, nowMs: Long) =
        touched(state, nowMs).copy(expanded = !state.expanded)

    fun dragStarted(state: FullscreenQuickPillState, nowMs: Long) = touched(state, nowMs).copy(dragging = true)

    fun dragEnded(state: FullscreenQuickPillState, anchor: QuickPillAnchor, nowMs: Long) =
        touched(state, nowMs).copy(dragging = false, anchor = anchor)

    /** A battle starting wakes the pill once; the dot itself stays until the alert is answered. */
    fun battleAlert(state: FullscreenQuickPillState, active: Boolean, nowMs: Long) = when {
        active == state.battleAlert -> state
        active -> touched(state, nowMs).copy(battleAlert = true)
        else -> state.copy(battleAlert = false)
    }

    /** Collapses and fades once idle; never in the middle of a drag. */
    fun idleTick(state: FullscreenQuickPillState, nowMs: Long) =
        if (state.faded || state.dragging || nowMs - state.lastInteractionMs < IDLE_TIMEOUT_MS) state
        else state.copy(expanded = false, faded = true)

    // -- Buttons ------------------------------------------------------------------------------

    /** 1x, 2x, 4x and back. A speed set elsewhere (3x, 8x) joins at the next step. */
    fun nextSpeed(speed: Int): Int = when {
        speed < 2 -> 2
        speed < 4 -> 4
        else -> 1
    }

    fun isAllowed(state: FullscreenQuickPillState, action: QuickPillAction): Boolean = when (action) {
        QuickPillAction.EXPAND_COMPANION, QuickPillAction.PAUSE_MENU -> true
        QuickPillAction.FAST_FORWARD, QuickPillAction.QUICK_SAVE -> state.hasRom
        QuickPillAction.QUICK_LOAD -> state.hasRom && !state.raHardcoreActive
        QuickPillAction.REWIND -> state.hasRom && state.rewindEnabled && !state.raHardcoreActive
    }

    fun buttons(state: FullscreenQuickPillState): List<QuickPillButton> =
        QuickPillAction.entries.filter { it != QuickPillAction.REWIND || state.rewindEnabled }.map { action ->
            val hardcore = state.raHardcoreActive &&
                (action == QuickPillAction.QUICK_LOAD || action == QuickPillAction.REWIND)
            val (label, spoken) = when (action) {
                QuickPillAction.EXPAND_COMPANION ->
                    "↗" to if (state.battleAlert) "Open Battle companion" else "Open companion"
                QuickPillAction.FAST_FORWARD ->
                    "${state.speed}x" to "Speed ${state.speed}x. Change to ${nextSpeed(state.speed)}x"
                QuickPillAction.QUICK_SAVE -> "Save" to "Quick save"
                QuickPillAction.QUICK_LOAD -> "Load" to "Quick load"
                QuickPillAction.REWIND -> "⏪" to "Rewind"
                QuickPillAction.PAUSE_MENU -> "☰" to "Pause menu"
            }
            QuickPillButton(
                action = action,
                label = label,
                contentDescription = if (hardcore) "$spoken, disabled in RetroAchievements Hardcore mode" else spoken,
                enabled = isAllowed(state, action)
            )
        }

    // -- Placement ----------------------------------------------------------------------------

    /** The anchor for a pill released at [pill]: the nearer side of [safe], at the same height. */
    fun snap(pill: RectPx, safe: RectPx): QuickPillAnchor {
        val pillCenter = pill.left + pill.width / 2
        val safeCenter = safe.left + safe.width / 2
        val travel = safe.height - pill.height
        return QuickPillAnchor(
            edge = if (pillCenter < safeCenter) PillEdge.LEFT else PillEdge.RIGHT,
            verticalFraction = if (travel <= 0) 0f else ((pill.top - safe.top).toFloat() / travel).coerceIn(0f, 1f)
        )
    }

    /** Keeps a [width] x [height] pill inside [safe]; one that cannot fit is pinned to the top-left. */
    fun clamp(left: Int, top: Int, width: Int, height: Int, safe: RectPx): RectPx {
        val x = left.coerceIn(safe.left, maxOf(safe.left, safe.right - width))
        val y = top.coerceIn(safe.top, maxOf(safe.top, safe.bottom - height))
        return RectPx(x, y, x + width, y + height)
    }

    /**
     * The free spot closest to [anchor]: flush with its edge where possible, otherwise moved along
     * or in from the edge just far enough to clear every zone in [avoid]. [safe] already excludes
     * cutouts and gesture margins. When the zones leave no room at all, the spot covering the least
     * of them is used.
     */
    fun place(anchor: QuickPillAnchor, width: Int, height: Int, safe: RectPx, avoid: List<RectPx>): RectPx {
        val edgeLeft = if (anchor.edge == PillEdge.LEFT) safe.left else safe.right - width
        val travel = (safe.height - height).coerceAtLeast(0)
        val home = clamp(
            edgeLeft, safe.top + (travel * anchor.verticalFraction.coerceIn(0f, 1f)).roundToInt(), width, height, safe
        )
        if (avoid.none(home::intersects)) return home
        // The closest free spot always touches the edge line, the home line or the side of a zone.
        val xs = avoid.flatMap { listOf(it.right, it.left - width) } + home.left
        val ys = avoid.flatMap { listOf(it.bottom, it.top - height) } + home.top
        return xs.flatMap { x -> ys.map { y -> RectPx(x, y, x + width, y + height) } }
            .filter(safe::contains)
            .minWithOrNull(compareBy<RectPx>({ overlap(it, avoid) }, { abs(it.left - home.left) + abs(it.top - home.top) }))
            ?: home
    }

    /**
     * How many columns to lay [cells] equal cells out in: one row where it has a free spot, otherwise
     * the fewest wrapped rows that do. In a window with no free spot for any shape, the shape that
     * covers the least of [avoid].
     */
    fun columns(
        anchor: QuickPillAnchor, cells: Int, cellWidth: Int, cellHeight: Int, safe: RectPx, avoid: List<RectPx>
    ): Int {
        if (cells <= 1) return 1
        // Widest first, and minByOrNull keeps the first of equals: the fewest rows win.
        val shapes = (1..cells).map { rowCount -> (cells + rowCount - 1) / rowCount }.distinct()
        val fitting = shapes.filter { it * cellWidth <= safe.width && rows(cells, it) * cellHeight <= safe.height }
        return fitting.minByOrNull { columns ->
            overlap(place(anchor, columns * cellWidth, rows(cells, columns) * cellHeight, safe, avoid), avoid)
        } ?: shapes.first()
    }

    fun rows(cells: Int, columns: Int): Int = (cells + columns - 1) / columns

    private fun overlap(spot: RectPx, avoid: List<RectPx>): Long = avoid.sumOf { spot.intersectionArea(it) }
}
