package com.dualdex.adaptive

/** Which manual layout presets (SD-2) a single window can honour, and how they are labelled. */
object AdaptivePresetPolicy {
    private const val QUICK_TOGGLE_MIN_SHORT_SIDE_DP = 600f

    fun labelFor(override: UserLayoutOverride): String = when (override) {
        UserLayoutOverride.AUTO -> "Auto"
        UserLayoutOverride.DOCKED_SPLIT -> "Docked Split"
        UserLayoutOverride.CREASE_EQUAL_SPLIT -> "50/50 Crease"
        UserLayoutOverride.CLAMSHELL_TABLETOP -> "Clamshell Tabletop"
        UserLayoutOverride.GAME_FULLSCREEN -> "Fullscreen"
    }

    /**
     * Presets [DisplayLayoutPolicy.resolve] honours here for the live [core] and [touch] state;
     * empty when the companion is on another display.
     */
    fun availablePresets(
        geometry: WindowGeometrySnapshot,
        topology: DisplayTopology,
        core: CorePresentationSpec = CorePresentationSpec.GBA(),
        touch: TouchControlsState = TouchControlsState()
    ): List<UserLayoutOverride> {
        if (topology is DisplayTopology.ExternalCompanionDisplay) return emptyList()
        return listOfNotNull(
            UserLayoutOverride.AUTO,
            UserLayoutOverride.DOCKED_SPLIT.takeIf { DisplayLayoutPolicy.isDockedSplitFeasible(geometry, core, touch) },
            UserLayoutOverride.CREASE_EQUAL_SPLIT.takeIf {
                DisplayLayoutPolicy.isCreaseEqualSplitFeasible(geometry, core, touch)
            },
            UserLayoutOverride.CLAMSHELL_TABLETOP.takeIf {
                DisplayLayoutPolicy.isClamshellTabletopFeasible(geometry, core, touch)
            },
            UserLayoutOverride.GAME_FULLSCREEN
        )
    }

    /** The header's 1-tap Clamshell ↔ Auto action: offered on unfolded foldables and tablets. */
    fun shouldShowQuickClamshellToggle(
        geometry: WindowGeometrySnapshot,
        topology: DisplayTopology,
        currentOverride: UserLayoutOverride
    ): Boolean {
        if (topology is DisplayTopology.ExternalCompanionDisplay) return false
        // A split preset must always offer the way back to Auto.
        if (currentOverride == UserLayoutOverride.CLAMSHELL_TABLETOP ||
            currentOverride == UserLayoutOverride.CREASE_EQUAL_SPLIT) return true
        val safe = geometry.renderSafeRect
        if (safe.height < geometry.dpToPx(DisplayLayoutPolicy.CLAMSHELL_MIN_SAFE_HEIGHT_DP)) return false
        val shortSideDp = minOf(geometry.pxToDp(safe.width), geometry.pxToDp(safe.height))
        return geometry.fold != null || shortSideDp >= QUICK_TOGGLE_MIN_SHORT_SIDE_DP
    }

    /**
     * Where the header's quick action leads: either split preset returns to Auto in one tap,
     * anything else enters Clamshell.
     */
    fun quickToggleTarget(currentOverride: UserLayoutOverride): UserLayoutOverride =
        if (currentOverride == UserLayoutOverride.CREASE_EQUAL_SPLIT) UserLayoutOverride.AUTO
        else toggleClamshellPreset(currentOverride)

    fun toggleClamshellPreset(currentOverride: UserLayoutOverride): UserLayoutOverride =
        if (currentOverride == UserLayoutOverride.CLAMSHELL_TABLETOP) UserLayoutOverride.AUTO
        else UserLayoutOverride.CLAMSHELL_TABLETOP
}
