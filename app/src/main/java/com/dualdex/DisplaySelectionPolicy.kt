package com.dualdex

import com.dualdex.adaptive.DisplayLayoutPolicy
import com.dualdex.adaptive.DisplayTopology
import com.dualdex.adaptive.ExternalMonitorRole

/**
 * Pure JVM snapshot of an Android logical display used for companion display routing
 * and privacy-safe diagnostics reporting.
 */
data class DisplayDescriptor(
    val displayId: Int,
    val isPresentationCategory: Boolean,
    val isDefaultDisplay: Boolean,
    val widthPx: Int,
    val heightPx: Int,
    val isBuiltInDisplay: Boolean = false
)

/**
 * Deterministic display-selection policy for attaching [com.dualdex.companion.CompanionPresentation]
 * across single-screen and multi-screen Android handhelds (e.g. AYN Thor, AYANEO Pocket DS).
 *
 * Invariant: this policy NEVER returns [hostDisplayId], preventing the companion Presentation
 * from covering the active game display on devices where Display 0 is also flagged with
 * `DISPLAY_CATEGORY_PRESENTATION`.
 */
object DisplaySelectionPolicy {
    private val externalName = Regex(
        "HDMI|Display[ -]?Port|DP-|USB|Wireless|Wi-Fi|WiFi|Cast|DeX|Virtual|Overlay|Screen ?Recorder|Miracast|External",
        RegexOption.IGNORE_CASE
    )

    private val builtInName = Regex("Built[- ]?in|Internal|\\bPanel\\b|\\bDSI\\b|\\beDP\\b", RegexOption.IGNORE_CASE)

    // A presentation flag alone also describes HDMI, and EDID names ("LG TV", "DELL U2723QE")
    // carry no transport. Reject private virtual displays and named external transports, then
    // require either a known dual-screen handheld or an explicitly built-in panel name.
    fun isLikelyBuiltInSecondaryDisplay(
        displayId: Int,
        isDefaultDisplay: Boolean,
        isPresentationCategory: Boolean,
        flags: Int,
        name: String?,
        isKnownDualScreenHandheld: Boolean = false
    ): Boolean = displayId == 1 && !isDefaultDisplay &&
        (isPresentationCategory || isKnownDualScreenHandheld) &&
        (flags and 0x4) == 0 && // Display.FLAG_PRIVATE
        !externalName.containsMatchIn(name.orEmpty()) &&
        (isKnownDualScreenHandheld || builtInName.containsMatchIn(name.orEmpty()))

    fun selectCompanionDisplay(
        hostDisplayId: Int,
        allDisplays: List<DisplayDescriptor>,
        externalMonitorRole: ExternalMonitorRole
    ): DisplayDescriptor? {
        val candidate = selectCompanionDisplay(hostDisplayId, allDisplays.filter { it.isBuiltInDisplay })
            ?: selectCompanionDisplay(hostDisplayId, allDisplays)
        val topology = DisplayLayoutPolicy.resolveTopology(
            candidate?.displayId, candidate?.isBuiltInDisplay == true, externalMonitorRole
        )
        return if (topology is DisplayTopology.ExternalCompanionDisplay) candidate else null
    }


    /**
     * Selects the best companion display for a given [hostDisplayId] from [allDisplays],
     * or returns `null` when DualDex should fall back to single-screen vertical split mode.
     *
     * Priority:
     * 1. Valid `DISPLAY_CATEGORY_PRESENTATION` display with `displayId != hostDisplayId`
     *    (preferring non-default displays, then lowest `displayId`).
     * 2. Valid non-default display, or built-in default display (Display 0) when no
     *    non-default display exists, with `displayId != hostDisplayId`
     *    (preferring non-default displays, then lowest `displayId`).
     * 3. `null` (single-screen split fallback).
     */
    fun selectCompanionDisplay(
        hostDisplayId: Int,
        allDisplays: List<DisplayDescriptor>
    ): DisplayDescriptor? {
        val candidates = allDisplays.filter { display ->
            display.displayId != hostDisplayId &&
                display.displayId >= 0 &&
                display.widthPx > 0 &&
                display.heightPx > 0
        }
        if (candidates.isEmpty()) return null

        val presentationCandidates = candidates
            .filter { it.isPresentationCategory }
            .sortedWith(compareBy<DisplayDescriptor> { it.isDefaultDisplay }.thenBy { it.displayId })
        if (presentationCandidates.isNotEmpty()) {
            return presentationCandidates.first()
        }

        return candidates
            .filter { !it.isDefaultDisplay || it.isBuiltInDisplay }
            .sortedWith(compareBy<DisplayDescriptor> { it.isDefaultDisplay }.thenBy { it.displayId })
            .firstOrNull()
    }
}
