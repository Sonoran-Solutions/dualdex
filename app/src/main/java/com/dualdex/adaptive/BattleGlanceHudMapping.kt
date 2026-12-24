package com.dualdex.adaptive

import com.dualdex.companion.ui.BattleGlanceDisplayMode

/** An open modal sheet covers the HUD, so it is hidden (and stops rendering) underneath it. */
fun GlanceHudMode.toBattleGlanceDisplayMode(sheetOpen: Boolean): BattleGlanceDisplayMode = when {
    sheetOpen -> BattleGlanceDisplayMode.HIDDEN
    this == GlanceHudMode.NONE -> BattleGlanceDisplayMode.HIDDEN
    this == GlanceHudMode.FLOATING_PEEK_PILL -> BattleGlanceDisplayMode.FLOATING_PEEK_PILL
    this == GlanceHudMode.COMPACT_STRIP_1ROW -> BattleGlanceDisplayMode.COMPACT_STRIP_1ROW
    else -> BattleGlanceDisplayMode.TACTICAL_HUD_2ROW
}
