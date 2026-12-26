package com.dualdex.companion.ui

import android.content.Context
import android.graphics.Typeface
import android.text.TextUtils
import android.util.Log
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import com.dualdex.DisplayDescriptor
import com.dualdex.DisplaySelectionPolicy
import com.dualdex.adaptive.ExternalMonitorRole

/** What the external-monitor banner says. [canSwap] is false when the role cannot move anything. */
data class ExternalDisplayBannerState(
    val displayId: Int,
    val displayLabel: String,
    /** The display the companion's own window is on, or null while everything shares one window. */
    val companionDisplayLabel: String?,
    /** The configured role. A request, not a fact: only [companionDisplayLabel] says what happened. */
    val role: ExternalMonitorRole,
    val canSwap: Boolean
) {
    /** The game never leaves DualDex's own window, so only the companion's place is ever stated. */
    val roleLabel: String
        get() = companionDisplayLabel?.let { "Companion on $it" } ?: "Single Window (Mirror / Local)"

    val swapDescription: String
        get() = if (companionDisplayLabel != null) "Swap Displays: return the companion to the game window"
        else "Swap Displays: show the companion on $displayLabel"
}

/**
 * What [read] returns, or null (unknown) when any part of it throws. One unreadable display makes the
 * whole list unknown: left out or without a size, it would look unplugged and end a dismissal.
 */
internal fun readDisplaysOrNull(read: () -> List<DisplayDescriptor>?): List<DisplayDescriptor>? = runCatching(read)
    .onFailure { Log.w("DualDex", "Could not read displays; hiding the monitor banner", it) }
    .getOrNull()

/**
 * Decides when the banner shows: from connecting a removable display until it is dismissed or
 * unplugged. Built-in dual-screen handhelds never get one.
 */
class ExternalDisplayBannerController {
    private var dismissedDisplayId: Int? = null

    /**
     * @param displays null when they could not be read: no banner, but a dismissal survives.
     * @param labels display names by id; kept out of [DisplayDescriptor], which diagnostics export.
     * @param companionDisplayId the display the companion window is attached to right now, or null.
     */
    fun resolve(
        hostDisplayId: Int,
        displays: List<DisplayDescriptor>?,
        labels: Map<Int, String>,
        companionDisplayId: Int?,
        role: ExternalMonitorRole,
        isDualScreenHandheld: Boolean = false
    ): ExternalDisplayBannerState? {
        if (displays == null) return null
        val link = if (isDualScreenHandheld) null else DisplaySelectionPolicy.findExternalMonitor(hostDisplayId, displays)
        val id = link?.display?.displayId
        // Unplugging, or another monitor taking over, ends the dismissal.
        if (id != dismissedDisplayId) dismissedDisplayId = null
        if (link == null || id == null || id == dismissedDisplayId) return null
        fun label(displayId: Int) = labels[displayId]?.trim()?.ifEmpty { null }
        return ExternalDisplayBannerState(
            displayId = id,
            displayLabel = label(id) ?: "External display",
            companionDisplayLabel = companionDisplayId?.let {
                label(it) ?: if (it == id) "External display" else "device screen"
            },
            role = role,
            // When the companion could not be shown where the role puts it, flipping the role moves nothing.
            canSwap = !link.hostsDualDex && (role == ExternalMonitorRole.COMPANION) == (companionDisplayId != null)
        )
    }

    fun dismiss(state: ExternalDisplayBannerState) {
        dismissedDisplayId = state.displayId
    }
}

/** The banner itself: display name, where the companion is, Swap Displays and Dismiss. Hidden without a state. */
class ExternalDisplayRoleBanner(
    context: Context,
    private val onSwap: (ExternalDisplayBannerState) -> Unit,
    private val onDismiss: (ExternalDisplayBannerState) -> Unit
) : LinearLayout(context) {
    private var state: ExternalDisplayBannerState? = null
    private var title: TextView? = null
    private var role: TextView? = null
    private var swap: TextView? = null

    init {
        orientation = VERTICAL
        rebuildChrome()
    }

    fun bind(next: ExternalDisplayBannerState?) {
        if (next == state) return
        state = next
        render()
    }

    /** Rebuilds children with fresh `dp` values and theme tokens, keeping the bound state. */
    fun rebuildChrome() {
        removeAllViews()
        background = DualDexComponents.surface(context, elevated = true)
        val pad = context.dp(DualDexTheme.Spacing.standard)
        setPadding(pad, context.dp(DualDexTheme.Spacing.compact), pad, context.dp(DualDexTheme.Spacing.tight))
        title = line(DualDexTheme.Type.body, DualDexTheme.Color.textPrimary, lines = 1, bold = true)
        role = line(DualDexTheme.Type.meta, DualDexTheme.Color.textSecondary, lines = 2)
        // Announced when it appears and again when a swap changes the role.
        role?.accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        addView(LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.END
            swap = DualDexComponents.smallButton(context, "Swap Displays") { state?.let(onSwap) }.also { addView(it) }
            addView(DualDexComponents.smallButton(context, "Dismiss", DualDexButtonStyle.GHOST) { state?.let(onDismiss) })
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        render()
    }

    private fun line(sizeSp: Float, color: Int, lines: Int, bold: Boolean = false) = TextView(context).apply {
        textSize = sizeSp
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        maxLines = lines
        ellipsize = TextUtils.TruncateAt.END
    }.also { addView(it, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)) }

    private fun render() {
        val current = state
        visibility = if (current == null) GONE else VISIBLE
        if (current == null) return
        title?.text = current.displayLabel
        role?.text = current.roleLabel
        swap?.visibility = if (current.canSwap) VISIBLE else GONE
        swap?.contentDescription = current.swapDescription
    }
}
