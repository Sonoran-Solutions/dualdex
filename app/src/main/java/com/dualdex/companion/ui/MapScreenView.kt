package com.dualdex.companion.ui

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.InsetDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.dualdex.companion.CompanionViewModel
import com.dualdex.pokemon.LocationStrategy
import com.dualdex.pokemon.LocationUnavailableReason
import com.dualdex.pokemon.MapNodeType
import com.dualdex.pokemon.PlayerLocation
import com.dualdex.pokemon.RegionId
import com.dualdex.pokemon.RegionMapDatabase
import com.dualdex.pokemon.RegionMapSection
import com.dualdex.romhack.RomCompatibilityMessages
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Map companion screen. Uses semantic DualDexTheme tokens, so it renders in either companion
 * style; in Navigator style the floating panels become an LCD title plate and info console.
 * Keeps the interactive canvas full-bleed while standardizing floating controls, location
 * hierarchy, and collapsible details with DualDexTheme tokens and zero emoji.
 */
class MapScreenView(
    context: Context,
    private val viewModel: CompanionViewModel
) : FrameLayout(context), CompanionBackHandler {

    private val locationTitleView: TextView
    private val locationSubtitleView: TextView
    private val envBadgeView: TextView

    private val regionMapView: RegionMapView = RegionMapView(context).apply {
        onSectionSelected = ::browseTo
    }

    // Detail card views
    private val detailNameView: TextView
    private val detailTypeBadgeView: TextView
    private val detailDescView: TextView
    private val gymInfoView: TextView
    private val poiContainer: LinearLayout
    private val connectionsView: TextView
    private val technicalCoordsView: TextView
    private val expandToggleView: TextView
    private val topPill: LinearLayout
    private val bottomCard: LinearLayout
    private val areaLabel = if (DualDexTheme.isNavigator) DualDexComponents.microLabel(context, "AREA INFO") else null
    private val headerRow: LinearLayout
    private val detailScroll: ScrollView
    private val regionPickerBtn: TextView
    private var compactArea = false
    private var isSheetExpanded: Boolean = false

    private val regionButtons = mutableMapOf<RegionId, TextView>()
    private var viewScope: CoroutineScope? = null

    /**
     * All screen state and event transitions.
     *
     * The view holds no location state of its own: it delegates every event here and
     * renders what comes back. This is what keeps the tests able to drive the real
     * transitions instead of a copy of them.
     */
    private val state = MapScreenState(
        strategy = LocationStrategy.UNVERIFIED,
        onEvent = { renderState() },
    )

    private fun browseTo(section: RegionMapSection) {
        // Deliberate browsing selection. The transition lives in the production
        // state machine so this handler and the tests cannot diverge.
        state.onTileTapped(
            section = section,
            liveSection = viewModel.resolvedLocation.value,
            hasLiveLocation = hasLiveLocation(),
        )
    }

    private fun browseStep(step: Int) {
        val sections = MapScreenPresenter.sectionsFor(state.strategy, state.canvas.region)
        MapScreenPresenter.adjacentSection(sections, state.highlight, step)?.let(::browseTo)
    }

    /** True only when a valid live read produced the resolved section. */
    private fun hasLiveLocation(): Boolean = viewModel.playerLocation.value?.isValid == true

    init {
        setBackgroundColor(DualDexTheme.Color.background)

        // 1. Full-bleed interactive map canvas
        regionMapView.layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        addView(regionMapView)

        // 2. Top Floating Control Pill
        topPill = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = consoleBackground()
            setPadding(
                context.dp(DualDexTheme.Spacing.standard),
                context.dp(DualDexTheme.Spacing.compact),
                context.dp(DualDexTheme.Spacing.standard),
                context.dp(DualDexTheme.Spacing.compact)
            )
            if (DualDexTheme.isNavigator) addView(DualDexComponents.microLabel(context, "NAVIGATOR · LOCATION"))
        }
        val topLp = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.TOP
            setMargins(
                context.dp(DualDexTheme.Spacing.compact),
                context.dp(DualDexTheme.Spacing.compact),
                context.dp(DualDexTheme.Spacing.compact),
                0
            )
        }
        addView(topPill, topLp)

        // Top Row: Location Title, Environment Badge, Action Buttons
        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        locationTitleView = TextView(context).apply {
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            text = "Loading Town Map..."
            setTextColor(DualDexTheme.Color.textPrimary)
            textSize = DualDexTheme.Type.body
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1.0f)
        }
        topRow.addView(locationTitleView)

        envBadgeView = TextView(context).apply {
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            text = "Overworld"
            setTextColor(DualDexTheme.Color.textSecondary)
            textSize = DualDexTheme.Type.compact
            typeface = Typeface.DEFAULT_BOLD
            setPadding(
                context.dp(DualDexTheme.Spacing.compact),
                context.dp(DualDexTheme.Spacing.tight / 2),
                context.dp(DualDexTheme.Spacing.compact),
                context.dp(DualDexTheme.Spacing.tight / 2)
            )
            background = DualDexComponents.roundedDrawable(
                context = context,
                color = DualDexTheme.Color.surfaceDisabled,
                radiusDp = DualDexTheme.Radius.pill,
                strokeColor = DualDexTheme.Color.border
            )
        }
        val envLp = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            setMargins(context.dp(DualDexTheme.Spacing.compact), 0, context.dp(DualDexTheme.Spacing.compact), 0)
        }
        topRow.addView(envBadgeView, envLp)

        val centerBtn = DualDexComponents.smallButton(context, "Center", DualDexButtonStyle.PRIMARY) {
            regionMapView.centerOnPlayer()
        }
        val centerLp = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, context.dp(DualDexTheme.Spacing.touchTarget)).apply {
            marginEnd = context.dp(DualDexTheme.Spacing.tight)
        }
        topRow.addView(centerBtn, centerLp)

        val resetZoomBtn = DualDexComponents.smallButton(context, "Reset", DualDexButtonStyle.SECONDARY) {
            regionMapView.resetZoom()
        }
        val resetLp = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, context.dp(DualDexTheme.Spacing.touchTarget))
        topRow.addView(resetZoomBtn, resetLp)
        val inset = context.dp(DualDexTheme.Spacing.tight)
        centerBtn.setPadding(inset, 0, inset, 0)
        resetZoomBtn.setPadding(inset, 0, inset, 0)

        topPill.addView(topRow)

        // Sub Row: Location subtitle & Region Selector Tabs
        val subRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, context.dp(DualDexTheme.Spacing.tight), 0, 0)
        }

        locationSubtitleView = TextView(context).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            text = "Reading live EWRAM player position..."
            setTextColor(DualDexTheme.Color.textSecondary)
            textSize = DualDexTheme.Type.compact
            layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1.0f)
        }
        subRow.addView(locationSubtitleView)

        for (region in listOf(RegionId.JOHTO, RegionId.KANTO, RegionId.HOENN)) {
            val button = createRegionTabButton(region)
            regionButtons[region] = button
            subRow.addView(button)
        }

        regionPickerBtn = DualDexComponents.smallButton(context, "", DualDexButtonStyle.PRIMARY) {
            DualDexComponents.showChoicePicker(
                this, "Select region", regionButtons.keys.toList(), state.canvas.region, RegionId::displayName, ::selectRegion
            )
        }
        subRow.addView(regionPickerBtn, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, context.dp(DualDexTheme.Spacing.touchTarget)))
        updateRegionTabStyles(state.canvas.region)
        topPill.addView(subRow)

        // 3. Bottom Floating Collapsible Detail Sheet
        bottomCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            areaLabel?.let { addView(it) }
        }
        val bottomLp = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.BOTTOM
            setMargins(
                context.dp(DualDexTheme.Spacing.compact),
                0,
                context.dp(DualDexTheme.Spacing.compact),
                context.dp(DualDexTheme.Spacing.compact)
            )
        }
        addView(bottomCard, bottomLp)

        // Header Row (tap to expand/collapse)
        headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = context.dp(DualDexTheme.Spacing.touchTarget)
            isClickable = true
            AccessibilityHelpers.makeControl(this, "Area info")
            setOnClickListener { toggleSheetExpansion() }
        }

        detailNameView = TextView(context).apply {
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            text = "New Bark Town"
            setTextColor(DualDexTheme.Color.textPrimary)
            textSize = DualDexTheme.Type.body
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1.0f)
        }
        headerRow.addView(detailNameView)

        detailTypeBadgeView = TextView(context).apply {
            text = "Town"
            setTextColor(DualDexTheme.Color.textSecondary)
            textSize = DualDexTheme.Type.compact
            typeface = Typeface.DEFAULT_BOLD
            setPadding(
                context.dp(DualDexTheme.Spacing.compact),
                context.dp(DualDexTheme.Spacing.tight / 2),
                context.dp(DualDexTheme.Spacing.compact),
                context.dp(DualDexTheme.Spacing.tight / 2)
            )
            background = DualDexComponents.roundedDrawable(
                context = context,
                color = DualDexTheme.Color.surfaceDisabled,
                radiusDp = DualDexTheme.Radius.pill,
                strokeColor = DualDexTheme.Color.border
            )
        }
        val badgeLp = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            setMargins(0, 0, context.dp(DualDexTheme.Spacing.compact), 0)
        }
        headerRow.addView(detailTypeBadgeView, badgeLp)

        expandToggleView = TextView(context).apply {
            text = "Details ▲"
            setTextColor(DualDexTheme.Color.accent)
            textSize = DualDexTheme.Type.compact
            typeface = Typeface.DEFAULT_BOLD
            setPadding(context.dp(DualDexTheme.Spacing.compact), context.dp(DualDexTheme.Spacing.tight / 2), 0, context.dp(DualDexTheme.Spacing.tight / 2))
        }
        headerRow.addView(expandToggleView)
        bottomCard.addView(headerRow)

        // Expandable Content Body
        val expandableContent = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, context.dp(DualDexTheme.Spacing.compact), 0, context.dp(DualDexTheme.Spacing.tight))
        }

        // The canvas itself answers only to touch; these browse it by controller or TalkBack.
        expandableContent.addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            for ((text, step) in listOf("Previous area" to -1, "Next area" to 1)) {
                addView(
                    DualDexComponents.smallButton(context, text, DualDexButtonStyle.SECONDARY) { browseStep(step) },
                    LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
                )
            }
        })

        detailDescView = TextView(context).apply {
            text = "The Town Where the Winds of a New Beginning Blow."
            setTextColor(DualDexTheme.Color.textSecondary)
            textSize = DualDexTheme.Type.meta
            setPadding(0, 0, 0, context.dp(DualDexTheme.Spacing.tight))
        }
        expandableContent.addView(detailDescView)

        gymInfoView = TextView(context).apply {
            visibility = View.GONE
            setTextColor(DualDexTheme.Color.warning)
            textSize = DualDexTheme.Type.meta
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, 0, context.dp(DualDexTheme.Spacing.tight))
        }
        expandableContent.addView(gymInfoView)

        poiContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, context.dp(DualDexTheme.Spacing.tight))
        }
        expandableContent.addView(poiContainer)

        connectionsView = TextView(context).apply {
            setTextColor(DualDexTheme.Color.textSecondary)
            textSize = DualDexTheme.Type.compact
            setPadding(0, 0, 0, context.dp(DualDexTheme.Spacing.tight))
        }
        expandableContent.addView(connectionsView)

        // Technical details demoted to the bottom of the expandable sheet
        technicalCoordsView = TextView(context).apply {
            setTextColor(DualDexTheme.Color.textDisabled)
            textSize = DualDexTheme.Type.compact
        }
        expandableContent.addView(technicalCoordsView)

        detailScroll = ScrollView(context).apply {
            visibility = View.GONE
            addView(expandableContent)
        }
        bottomCard.addView(detailScroll)
        updateSheet()

        // No live location is known yet, so show nothing that could be mistaken
        // for one.
        displayNoSelection()
    }

    /** Clean-room procedural GBA pixel frame; palette tokens keep it valid in either companion style. */
    private fun consoleBackground() = DualDexComponents.pixelFrameBackground(
        context = context,
        fillColor = DualDexTheme.Color.elevatedSurface,
        innerBorderColor = if (DualDexTheme.isNavigator) DualDexTheme.Color.accent else DualDexTheme.Pixel.borderInner
    )

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val margins = topPill.layoutParams as LayoutParams
        val available = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight -
            margins.leftMargin - margins.rightMargin - topPill.paddingLeft - topPill.paddingRight
        val badgeLimit = (available / 3).coerceAtLeast(0)
        if (envBadgeView.maxWidth != badgeLimit) envBadgeView.maxWidth = badgeLimit
        val tabsWidth = regionButtons.values.sumOf { button ->
            val lp = button.layoutParams as LinearLayout.LayoutParams
            val textWidth = kotlin.math.ceil(button.paint.measureText(button.text.toString())).toInt()
            maxOf(button.minWidth, textWidth + button.paddingLeft + button.paddingRight) + lp.marginStart + lp.marginEnd
        }
        val collapse = MapResponsivePolicy.shouldCollapseRegionButtons(available, tabsWidth, context.dp(96))
        regionButtons.values.forEach { it.visibility = if (collapse) View.GONE else View.VISIBLE }
        regionPickerBtn.visibility = if (collapse) View.VISIBLE else View.GONE

        val compact = MapResponsivePolicy.shouldUseCompactAreaPeek(
            MeasureSpec.getSize(heightMeasureSpec), resources.displayMetrics.density
        )
        if (compactArea != compact) {
            compactArea = compact
            if (compact) isSheetExpanded = false
            updateSheet()
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    // FrameLayout measures the top pill first. Reserve its actual footprint for both
    // themes and let the details scroll in the remaining height.
    override fun measureChildWithMargins(
        child: View,
        parentWidthMeasureSpec: Int,
        widthUsed: Int,
        parentHeightMeasureSpec: Int,
        heightUsed: Int
    ) {
        val reserved = if (child === bottomCard) {
            topPill.measuredHeight + (topPill.layoutParams as LayoutParams).topMargin + context.dp(DualDexTheme.Spacing.tight)
        } else 0
        super.measureChildWithMargins(child, parentWidthMeasureSpec, widthUsed, parentHeightMeasureSpec, heightUsed + reserved)
    }

    private fun toggleSheetExpansion() {
        isSheetExpanded = !isSheetExpanded
        updateSheet()
    }

    override val hasBackStep: Boolean get() = isSheetExpanded

    override fun stepBack() {
        toggleSheetExpansion()
        headerRow.requestFocus()
    }

    private fun updateSheet() {
        detailScroll.visibility = if (isSheetExpanded) View.VISIBLE else View.GONE
        describeHeader()
        expandToggleView.text = if (isSheetExpanded) "Hide ▼" else "Details ▲"
        areaLabel?.visibility = if (compactArea) View.GONE else View.VISIBLE
        // Inset only the paint, keeping the entire 48 dp header clickable.
        val inset = if (compactArea && !isSheetExpanded) {
            context.dp(DualDexTheme.Spacing.touchTarget) - context.dp(MapResponsivePolicy.COMPACT_AREA_PEEK_HEIGHT_DP)
        } else 0
        bottomCard.background = InsetDrawable(consoleBackground(), 0, inset, 0, 0)
        val vertical = if (compactArea) 0 else context.dp(DualDexTheme.Spacing.compact)
        val horizontal = context.dp(DualDexTheme.Spacing.standard)
        bottomCard.setPadding(horizontal, vertical, horizontal, vertical)
        headerRow.setPadding(0, inset, 0, 0)
    }

    private fun selectRegion(region: RegionId) {
        // Both controls set the same browsing override without changing the live location.
        state.onRegionSelected(region, viewModel.resolvedLocation.value, hasLiveLocation())
    }

    private fun createRegionTabButton(region: RegionId): TextView {
        return DualDexComponents.smallButton(
            context = context,
            text = region.displayName,
            style = if (region == RegionId.JOHTO) DualDexButtonStyle.PRIMARY else DualDexButtonStyle.GHOST
        ) {
            selectRegion(region)
        }.apply {
            val lp = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, context.dp(DualDexTheme.Spacing.touchTarget)).apply {
                marginStart = context.dp(DualDexTheme.Spacing.tight / 2)
            }
            layoutParams = lp
        }
    }

    private fun updateRegionTabStyles(activeRegion: RegionId) {
        regionPickerBtn.text = "${activeRegion.displayName} ▾"
        regionPickerBtn.contentDescription = "Select region, currently ${activeRegion.displayName}"
        regionButtons.forEach { (reg, btn) ->
            val isAct = (reg == activeRegion)
            btn.isSelected = isAct
            val style = if (isAct) DualDexButtonStyle.PRIMARY else DualDexButtonStyle.GHOST
            btn.background = DualDexComponents.controlBackground(context, style, selected = isAct)
            btn.setTextColor(if (isAct) DualDexTheme.Color.onAccent else DualDexTheme.Color.textSecondary)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        startObserving()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        viewScope?.cancel()
        viewScope = null
    }

    private fun startObserving() {
        viewScope?.cancel()
        viewScope = CoroutineScope(Dispatchers.Main + SupervisorJob()).also { scope ->
            // Every live input funnels through renderLiveState so the screen can
            // only ever show one consistent snapshot, never a mixture of a new
            // ROM with a location read from the previous one.
            scope.launch { viewModel.playerLocation.collectLatest { renderLiveState() } }
            scope.launch { viewModel.runtimeRomTrust.collectLatest { renderLiveState() } }
            scope.launch { viewModel.resolvedLocation.collectLatest { renderLiveState() } }
            // A strategy change is detected inside renderLiveState and routed to
            // the state machine, which drops the old game's browsing override.
            scope.launch { viewModel.locationStrategy.collectLatest { renderLiveState() } }
            // ROM switch/unload: the session-bound backdrop must be re-resolved (or dropped).
            scope.launch { viewModel.activeRomIdentity.collectLatest { renderLiveState() } }
        }
    }

    /**
     * Republish the whole screen from view-model state.
     *
     * Public so the host can force a refresh; the state itself lives in
     * [MapScreenState] so it is exercised by tests without an Android view.
     */
    fun refreshUI() {
        renderLiveState()
    }

    /**
     * Republish the whole screen from view-model state.
     *
     * The transition itself lives in [MapScreenState]; this only feeds it the live
     * inputs and renders the header, which is not part of the selection model.
     */
    private fun renderLiveState() {
        val strategy = viewModel.locationStrategy.value
        val loc = viewModel.playerLocation.value
        val section = viewModel.resolvedLocation.value

        val header = MapScreenPresenter.headerState(
            location = loc,
            section = section,
            trust = viewModel.runtimeRomTrust.value,
            reason = viewModel.locationUnavailableReason.value,
        )

        // The renderer must use the same table the resolver did.
        regionMapView.strategy = strategy
        refreshBackdrop()

        if (state.strategy != strategy) {
            // A different game's map table: the machine revalidates the retained
            // selection against the new canvas and re-derives the highlight.
            state.onStrategyChanged(strategy, section, hasLiveLocation())
        } else {
            state.render(section, hasLiveLocation())
        }

        when (header) {
            is MapHeaderState.Live -> renderLiveHeader(header)
            is MapHeaderState.Unavailable -> renderUnavailableHeader(header)
            is MapHeaderState.NoLiveLocation -> renderNoLiveHeader(header.trust)
        }
    }

    /**
     * Applies the state machine's current state to the view.
     *
     * Invoked by [MapScreenState] after every transition, so the canvas, the
     * highlight and the detail sheet are always repainted from one consistent state.
     */
    private fun renderState() {
        regionMapView.playerLocation = viewModel.playerLocation.value
        regionMapView.resolvedLocation = viewModel.resolvedLocation.value
        regionMapView.strategy = state.strategy

        if (regionMapView.currentRegion != state.canvas.region) {
            regionMapView.currentRegion = state.canvas.region
        }
        refreshBackdrop()
        updateRegionTabStyles(state.canvas.region)
        regionMapView.selectedSection = state.highlight

        when (val current = state.selection) {
            is MapSelection.Live -> displaySectionDetails(current.section)
            is MapSelection.Browsing -> displaySectionDetails(current.section)
            MapSelection.None -> displayNoSelection()
        }
    }

    /** Session-matched extracted backdrop for the browsed region, else `null` (procedural map). */
    private fun refreshBackdrop() {
        regionMapView.backdrop = viewModel.regionMapBackdrop(regionMapView.currentRegion)
    }

    private fun renderLiveHeader(header: MapHeaderState.Live) {
        val section = header.section
        locationTitleView.text = section.name
        val subtitle = if (section.region != null) {
            "${section.region.displayName} · ${section.name}"
        } else {
            section.name
        }
        // Named and region-known, but DualDex has no canvas that draws it, so no
        // marker is placed and the sheet must not claim it is current.
        locationSubtitleView.text = if (section.presentable) {
            subtitle
        } else {
            "$subtitle · No map for this area"
        }

        when {
            header.isIndoors -> {
                envBadgeView.text = "Indoors"
                envBadgeView.setTextColor(DualDexTheme.Color.warning)
            }
            section.nodeType == MapNodeType.DUNGEON -> {
                envBadgeView.text = "Cave / Dungeon"
                envBadgeView.setTextColor(DualDexTheme.Color.accent)
            }
            else -> {
                envBadgeView.text = "Overworld"
                envBadgeView.setTextColor(DualDexTheme.Color.success)
            }
        }

        val loc = header.location
        technicalCoordsView.text =
            "Tile (${loc.localX}, ${loc.localY}) · Group ${loc.mapGroup} · Map ${loc.mapNum}"
    }

    private fun renderNoLiveHeader(trust: com.dualdex.romhack.RuntimeRomTrust) {
        if (trust.hasActiveRom && !trust.mayReadLiveMemory) {
            locationTitleView.text = RomCompatibilityMessages.badge(trust.status)
            locationSubtitleView.text = RomCompatibilityMessages.detail(trust.status)
        } else {
            locationTitleView.text = "Waiting for player..."
            locationSubtitleView.text = "Location will appear when a supported game runs"
        }
        envBadgeView.text = "Unknown"
        envBadgeView.setTextColor(DualDexTheme.Color.textDisabled)
        technicalCoordsView.text = "Technical details: None"
    }

    /**
     * A raw location was read but cannot be turned into a trustworthy section.
     * The screen must say so instead of showing a plausible town.
     */
    private fun renderUnavailableHeader(header: MapHeaderState.Unavailable) {
        val loc = header.location
        locationTitleView.text = "Location unavailable"
        locationSubtitleView.text = when (header.reason) {
            LocationUnavailableReason.NO_STRATEGY ->
                "This profile does not expose a supported map table"
            LocationUnavailableReason.UNKNOWN_MAP_ID ->
                "Group ${loc.mapGroup} · Map ${loc.mapNum} is not in the verified map table"
            LocationUnavailableReason.INVALID_READ ->
                "The location could not be read"
            LocationUnavailableReason.NOT_PRESENTABLE ->
                "This area has no map presentation"
            null -> "This profile does not expose a supported map table"
        }
        envBadgeView.text = "Unknown"
        envBadgeView.setTextColor(DualDexTheme.Color.textDisabled)
        technicalCoordsView.text = if (header.mayReadLiveMemory) {
            "Tile (${loc.localX}, ${loc.localY}) · Group ${loc.mapGroup} · Map ${loc.mapNum}"
        } else {
            "Technical details: None"
        }
    }

    /** Clears the detail sheet so it cannot imply a current location. */
    private fun displayNoSelection() {
        detailNameView.text = "No location selected"
        detailTypeBadgeView.text = "Unknown"
        describeHeader()
        detailTypeBadgeView.setTextColor(DualDexTheme.Color.textDisabled)
        detailDescView.text = "Tap a map tile to browse it, or load a supported game to see your location."
        gymInfoView.visibility = View.GONE
        poiContainer.removeAllViews()
        connectionsView.visibility = View.GONE
    }

    /** The row is one control, so it speaks for the labels inside it. */
    private fun describeHeader() {
        headerRow.contentDescription = "${detailNameView.text}, ${detailTypeBadgeView.text}, area info " +
            if (isSheetExpanded) "expanded" else "collapsed"
    }

    private fun displaySectionDetails(sec: RegionMapSection) {
        detailNameView.text = sec.name
        val typeName = sec.nodeType.name.replace("_", " ").lowercase().replaceFirstChar { it.uppercase() }
        detailTypeBadgeView.text = typeName
        describeHeader()

        val badgeColor = when (sec.nodeType) {
            MapNodeType.CITY -> DualDexTheme.Color.accent
            MapNodeType.TOWN -> DualDexTheme.Color.success
            MapNodeType.DUNGEON -> DualDexTheme.Color.warning
            else -> DualDexTheme.Color.textSecondary
        }
        detailTypeBadgeView.setTextColor(badgeColor)

        detailDescView.text = when {
            sec.description.isNotEmpty() -> sec.description
            sec.region != null -> "A location in the ${sec.region.displayName} region."
            else -> "This area has no known region."
        }

        if (sec.gymLeader != null) {
            gymInfoView.visibility = View.VISIBLE
            gymInfoView.text = "Gym: ${sec.gymLeader} · ${sec.badge ?: "Badge"}"
        } else {
            gymInfoView.visibility = View.GONE
        }

        poiContainer.removeAllViews()
        if (sec.landmarks.isNotEmpty()) {
            val landmarksText = TextView(context).apply {
                text = "Points of interest: ${sec.landmarks.take(3).joinToString(", ")}"
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = DualDexTheme.Type.meta
            }
            poiContainer.addView(landmarksText)
        }

        if (sec.connections.isNotEmpty()) {
            connectionsView.visibility = View.VISIBLE
            connectionsView.text = "Connections: ${sec.connections.joinToString(", ")}"
        } else {
            connectionsView.visibility = View.GONE
        }
    }
}
