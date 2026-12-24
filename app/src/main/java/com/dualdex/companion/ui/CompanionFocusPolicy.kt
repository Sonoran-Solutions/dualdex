package com.dualdex.companion.ui

import com.dualdex.companion.CompanionNavigation
import com.dualdex.companion.CompanionTab

/** Where controller focus sits inside the companion. */
enum class FocusRegion {
    /** The shell itself: the parking spot while the game owns input or nothing is highlighted. */
    SINK,
    HEADER, CONTENT, NAV_BAR
}

enum class FocusDirection {
    UP, DOWN, LEFT, RIGHT;

    val opposite: FocusDirection
        get() = when (this) {
            UP -> DOWN
            DOWN -> UP
            LEFT -> RIGHT
            RIGHT -> LEFT
        }
}

/** What a D-pad press does. The view resolves each result to a concrete target. */
enum class FocusMove {
    /** Take the geometric neighbour the framework found. */
    NEIGHBOUR,
    /** The pane's remembered or first control; the selected tab when the pane has none. */
    CONTENT_TARGET,
    SELECTED_TAB, PREVIOUS_TAB, NEXT_TAB, STAY
}

enum class CompanionBackStep { DOCS_HISTORY, CLOSE_DETAIL, RETURN_TO_MORE, FOCUS_NAVIGATION, NONE }

/** A screen with an open detail, drawer or sub-mode that Back closes before leaving the screen. */
interface CompanionBackHandler {
    val hasBackStep: Boolean
    fun stepBack()
}

/**
 * Pure rules for driving the whole companion with a controller. Every region has a way out, so no
 * focus trap can exist: content edges reach the header or the tab bar, and the tab bar wraps.
 */
object CompanionFocusPolicy {
    /** L1/R1: the previous/next primary tab, wrapping. A secondary screen cycles from More. */
    fun cycle(current: CompanionTab, step: Int): CompanionTab {
        val tabs = CompanionNavigation.primaryTabs
        return tabs[Math.floorMod(tabs.indexOf(CompanionNavigation.primaryTabFor(current)) + step, tabs.size)]
    }

    /** [neighbour] is the region of the framework's geometric candidate, or null when it has none. */
    fun resolveMove(from: FocusRegion, direction: FocusDirection, neighbour: FocusRegion?): FocusMove =
        when (from) {
            FocusRegion.SINK -> FocusMove.CONTENT_TARGET
            FocusRegion.NAV_BAR -> when (direction) {
                FocusDirection.LEFT -> FocusMove.PREVIOUS_TAB
                FocusDirection.RIGHT -> FocusMove.NEXT_TAB
                FocusDirection.UP -> FocusMove.CONTENT_TARGET
                FocusDirection.DOWN -> FocusMove.STAY
            }
            FocusRegion.HEADER -> when (direction) {
                FocusDirection.DOWN -> FocusMove.CONTENT_TARGET
                FocusDirection.UP -> FocusMove.STAY
                else -> if (neighbour == FocusRegion.HEADER) FocusMove.NEIGHBOUR else FocusMove.STAY
            }
            FocusRegion.CONTENT -> when {
                neighbour == FocusRegion.CONTENT -> FocusMove.NEIGHBOUR
                // Land on the tab this pane belongs to, not on whichever tab is geometrically below.
                direction == FocusDirection.DOWN -> FocusMove.SELECTED_TAB
                direction == FocusDirection.UP && neighbour == FocusRegion.HEADER -> FocusMove.NEIGHBOUR
                else -> FocusMove.STAY
            }
        }

    /** B/Back unwinds one level at a time towards the tab bar. */
    fun resolveBack(
        hasDocsHistory: Boolean,
        hasDetail: Boolean,
        isSecondaryScreen: Boolean,
        focus: FocusRegion
    ): CompanionBackStep = when {
        hasDocsHistory -> CompanionBackStep.DOCS_HISTORY
        hasDetail -> CompanionBackStep.CLOSE_DETAIL
        isSecondaryScreen -> CompanionBackStep.RETURN_TO_MORE
        focus == FocusRegion.CONTENT || focus == FocusRegion.HEADER -> CompanionBackStep.FOCUS_NAVIGATION
        else -> CompanionBackStep.NONE
    }

    /** Where to go when CONTENT_TARGET meets a pane with nothing to focus, so it cannot dead-end. */
    fun emptyPaneExit(from: FocusRegion): FocusRegion =
        if (from == FocusRegion.NAV_BAR) FocusRegion.HEADER else FocusRegion.NAV_BAR

    /**
     * Which press moves from a clickable card or row to a control nested inside it. The framework
     * never proposes a view inside the focused one, so without this a slot tile hides its button.
     * Offsets are the control's centre relative to the parent's, as fractions of the parent size.
     */
    fun nestedDirection(offsetX: Float, offsetY: Float): FocusDirection =
        if (Math.abs(offsetX) > Math.abs(offsetY)) {
            if (offsetX < 0) FocusDirection.LEFT else FocusDirection.RIGHT
        } else {
            if (offsetY < 0) FocusDirection.UP else FocusDirection.DOWN
        }

    /**
     * After a pane rebuilt its rows: the control with the same label closest to the old position,
     * else whatever now sits there, else the last one left.
     */
    fun restoredIndex(previousIndex: Int, previousLabel: String?, labels: List<String?>): Int? {
        if (previousIndex < 0 || labels.isEmpty()) return null
        return labels.indices
            .filter { previousLabel != null && labels[it] == previousLabel }
            .minByOrNull { Math.abs(it - previousIndex) }
            ?: previousIndex.coerceAtMost(labels.lastIndex)
    }
}
