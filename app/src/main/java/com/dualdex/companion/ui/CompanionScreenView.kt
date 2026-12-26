package com.dualdex.companion.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Rect
import android.graphics.Typeface
import android.media.AudioManager
import android.media.ToneGenerator
import android.net.Uri
import android.text.TextUtils
import android.util.Log
import android.view.FocusFinder
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.TouchDelegate
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.webkit.WebView
import android.widget.AdapterView
import android.widget.Checkable
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.dualdex.R
import com.dualdex.adaptive.ChromeDensity
import com.dualdex.adaptive.DisplayLayoutPolicy
import com.dualdex.champions.ui.ChampionsCompanionScreenView
import com.dualdex.companion.CompanionNavigation
import com.dualdex.companion.SecondaryBack
import com.dualdex.companion.CompanionTab
import com.dualdex.companion.CompanionViewModel
import com.dualdex.emulator.ShaderFilter
import com.dualdex.retroachievements.RaSessionState
import com.dualdex.retroachievements.RetroAchievementsService
import com.dualdex.romhack.RomCompatibilityMessages
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Global companion shell. Feature screens retain their own layouts while this view owns the
 * compact context strip, five primary destinations, and routing for secondary utilities.
 */
class CompanionScreenView(
    context: Context,
    private val viewModel: CompanionViewModel,
    private val onOpenRomRequested: (() -> Unit)? = null,
    private val onShaderChanged: ((ShaderFilter) -> Unit)? = null,
    private val onSpeedChanged: ((Int) -> Unit)? = null,
    private val onImportSaveRequested: (() -> Unit)? = null,
    private val onExportSaveRequested: (() -> Unit)? = null,
    private val onChooseRomsFolderRequested: (() -> Unit)? = null,
    private val onRefreshRomsRequested: (() -> Unit)? = null,
    private val onPlayRomRequested: ((Uri, String) -> Unit)? = null,
    private val onStretchChanged: ((Boolean) -> Unit)? = null,
    private val onChooseSavesFolderRequested: (() -> Unit)? = null,
    private val onVisualStyleChanged: (() -> Unit)? = null,
    private val onRestoredSavesImported: (() -> Unit)? = null,
    private val onCloseOrCollapseRequested: (() -> Unit)? = null,
    /** Single-window host only: 1-tap Clamshell ↔ Auto. Null on the external presentation. */
    private val onQuickClamshellToggle: (() -> Unit)? = null,
    /** Single-window host only: opens the full layout-preset picker. */
    private val onLayoutPresetPickerRequested: (() -> Unit)? = null,
    /** STANDARD is the external-presentation shell; the single-window host passes its resolved density. */
    chromeDensity: ChromeDensity = ChromeDensity.STANDARD
) : LinearLayout(context) {

    private data class PrimaryDestination(val tab: CompanionTab, val iconRes: Int, val microLabel: String)

    // Micro-labels are Navigator presentation only (#133); visible labels and TalkBack keep
    // the full destination names.
    private val primaryDestinations = listOf(
        PrimaryDestination(CompanionTab.HOME, R.drawable.ic_dualdex_library, "CART"),
        PrimaryDestination(CompanionTab.PARTY, R.drawable.ic_dualdex_party, "TEAM"),
        PrimaryDestination(CompanionTab.BATTLE, R.drawable.ic_dualdex_battle, "BATTLE"),
        PrimaryDestination(CompanionTab.MAP, R.drawable.ic_dualdex_map, "NAV"),
        PrimaryDestination(CompanionTab.MORE, R.drawable.ic_dualdex_more, "SYS")
    )

    private val contentContainer: FrameLayout
    private val tabButtons = mutableMapOf<CompanionTab, DualDexNavigationItem>()
    private val contextBar: LinearLayout
    private val navBar: LinearLayout
    private var closeButton: View? = null
    private var chromeDensity: ChromeDensity = chromeDensity
    /** COMPACT only: each 32 dp header control with its 48 dp hit rect (in this view's coordinates). */
    private var headerTargets: List<Pair<View, Rect>> = emptyList()
    internal val sheetHeader: View get() = contextBar
    private val profileLabel: TextView
    /** Community disclosure: no weight and no ellipsis, unlike [profileLabel]. */
    private val trustBadge: TextView
    private val liveIndicator: TextView
    private val battleIndicator: TextView
    private var layoutPresetBtn: TextView? = null
    private var layoutPresetFullLabel = ""
    private var navBrandView: View? = null
    private val statusArea: LinearLayout
    /** Narrow-rail header adaptation, recomputed in [onMeasure] only when the width bucket changes. */
    private var headerCompact = false
    private var presetLabelCondensed = false
    private val timeView: TextView
    private val batteryView: TextView
    private var isReceiverRegistered = false

    private val statusReceiver = object : BroadcastReceiver() {
        override fun onReceive(receiverContext: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_TIME_TICK,
                Intent.ACTION_TIME_CHANGED,
                Intent.ACTION_TIMEZONE_CHANGED -> updateTime()
                Intent.ACTION_BATTERY_CHANGED -> updateBattery(intent)
            }
        }
    }

    private val homeView: HomeScreenView by lazy {
        HomeScreenView(
            context,
            viewModel,
            onChooseRomsFolderRequested,
            onRefreshRomsRequested,
            onPlayRomRequested,
            onOpenRomRequested
        )
    }
    // Classic keeps the original Party layout so the style toggle is a true old/new A/B (#133).
    private val partyView: View by lazy {
        if (DualDexTheme.isNavigator) PartyScreenView(context, viewModel) else ClassicPartyScreenView(context, viewModel)
    }
    private val mapView: MapScreenView by lazy { MapScreenView(context, viewModel) }
    private val pokedexView: PokedexScreenView by lazy { PokedexScreenView(context, viewModel) }
    private val bagTrainerView: BagTrainerScreenView by lazy { BagTrainerScreenView(context) }
    private val guideView: GuideScreenView by lazy { GuideScreenView(context) }
    private var lastGuideRender: CompanionViewModel.GuideRenderSnapshot? = null
    private val calcView: CalcTabScreenView by lazy { CalcTabScreenView(context, viewModel) }
    private val battleViewHolder = lazy {
        BattleConsoleScreenView(context, viewModel) { navigateTo(CompanionTab.CALC) }
            .also { it.setChromeDensity(this.chromeDensity) }
    }
    private val battleView: BattleConsoleScreenView get() = battleViewHolder.value
    private val docsViewHolder = lazy { DocsScreenView(context, viewModel) }
    private val docsView: DocsScreenView get() = docsViewHolder.value
    private val championsView by lazy { ChampionsCompanionScreenView(context, viewModel.championsSession) }
    private val cheatsView: CheatsScreenView by lazy { CheatsScreenView(context, viewModel) }
    private val savesView: SaveStateScreenView by lazy {
        SaveStateScreenView(context, viewModel, onImportSaveRequested, onExportSaveRequested, onChooseSavesFolderRequested)
    }
    private val settingsView: SettingsScreenView by lazy {
        SettingsScreenView(
            context,
            viewModel,
            onShaderChanged,
            onSpeedChanged,
            onStretchChanged,
            onTabSelected = ::switchTab,
            onChooseSavesFolderRequested = onChooseSavesFolderRequested,
            onVisualStyleChanged = onVisualStyleChanged,
            onRestoredSavesImported = onRestoredSavesImported,
            hostScope = { viewScope }
        )
    }
    private val retroAchievements = RetroAchievementsService.get(context)
    private val achievementsViewHolder = lazy {
        AchievementsScreenView(context, retroAchievements) { navigateTo(CompanionTab.MORE) }
    }
    private val moreViewHolder = lazy {
        MoreScreenView(
            context,
            { DiagnosticsSession.sample(viewModel, retroAchievements) },
            ::navigateTo,
            viewModel::openAchievements,
            viewModel::openNuzlocke
        )
    }
    private val moreView by moreViewHolder
    private val nuzlockeView by lazy { NuzlockeScreenView(context, viewModel) { navigateTo(CompanionTab.MORE) } }
    private val richPresenceView = TextView(context).apply {
        textSize = DualDexTheme.Type.meta
        setTextColor(DualDexTheme.Color.textSecondary)
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        visibility = View.GONE
        val inset = context.dp(DualDexTheme.Spacing.compact)
        setPadding(inset, 0, inset, inset)
    }
    private val unlockBanner = TextView(context).apply {
        textSize = DualDexTheme.Type.body
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        setTextColor(DualDexTheme.Color.success)
        setBackgroundColor(DualDexTheme.Color.elevatedSurface)
        val inset = context.dp(DualDexTheme.Spacing.compact)
        setPadding(inset, inset, inset, inset)
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        visibility = View.GONE
    }
    private var unlockTone: ToneGenerator? = null
    private var achievementsOpen = false
    private var nuzlockeOpen = false

    private var currentTab: CompanionTab = CompanionTab.HOME

    /** Last focused control per screen (Achievements and Nuzlocke share the More tab), kept across rebuilds. */
    private val focusMemory = FocusMemory<Triple<CompanionTab, Boolean, Boolean>>()
    private val destination get() = Triple(currentTab, achievementsOpen, nuzlockeOpen)
    private var contentFocus: View? = null
    private val focusTracker = ViewTreeObserver.OnGlobalFocusChangeListener { _, focused -> onFocusMoved(focused) }
    private var viewScope: CoroutineScope? = null

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS
        // A focus parking spot, not something for TalkBack to stop on; children stay visible to it.
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        orientation = VERTICAL
        val navigator = DualDexTheme.isNavigator
        // Shell rim, bezel and bar sizes depend on the chrome density: see applyChromeDensity().
        if (!navigator) setBackgroundColor(DualDexTheme.Color.background)

        contextBar = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            if (!navigator) setBackgroundColor(DualDexTheme.Color.surface)
        }
        onCloseOrCollapseRequested?.let { close ->
            val button = TextView(context).apply {
                text = "✕"
                textSize = 20f
                gravity = Gravity.CENTER
                contentDescription = "Close companion"
                setTextColor(DualDexTheme.Color.textPrimary)
                isFocusable = true
                isFocusableInTouchMode = false
                DualDexComponents.applyFocusRing(this)
                setOnClickListener { close() }
            }
            closeButton = button
            contextBar.addView(button, LayoutParams(context.dp(48), context.dp(48)))
        }
        if (navigator) {
            val brand = DualDexComponents.microLabel(context, "DUALDEX NAV")
            navBrandView = brand
            contextBar.addView(brand, LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = context.dp(DualDexTheme.Spacing.standard) })
        }
        profileLabel = TextView(context).apply {
            setTextColor(DualDexTheme.Color.textSecondary)
            textSize = DualDexTheme.Type.meta
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            maxLines = 1
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        trustBadge = DualDexComponents.microLabel(context, "", DualDexTheme.Color.warning).apply {
            textSize = DualDexTheme.Type.compact
            letterSpacing = 0f
            // Wraps to a second line instead of being cut on a very narrow rail or at large text sizes.
            isSingleLine = false
            maxLines = 2
            ellipsize = null
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            contentDescription = "Unverified community profile. ${RomCompatibilityMessages.COMMUNITY_UNVERIFIED_DETAIL}"
            visibility = View.GONE
        }
        // Text plus colour, so trust is never communicated by colour alone.
        liveIndicator = DualDexComponents.microLabel(context, "● LIVE", DualDexTheme.Color.success).apply {
            textSize = DualDexTheme.Type.compact
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            contentDescription = "Live data from a verified game"
            visibility = View.GONE
        }
        battleIndicator = DualDexComponents.ghostControl(context, "Battle") {
            navigateTo(CompanionTab.BATTLE)
        }.apply {
            setTextColor(DualDexTheme.Color.accent)
            textSize = DualDexTheme.Type.compact
            visibility = View.GONE
            contentDescription = "Open Battle Console"
        }
        statusArea = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        timeView = TextView(context).apply {
            setTextColor(DualDexTheme.Color.textSecondary)
            textSize = DualDexTheme.Type.meta
            typeface = DualDexTheme.Type.device
            isSingleLine = true
            maxLines = 1
        }
        batteryView = TextView(context).apply {
            setTextColor(DualDexTheme.Color.textSecondary)
            textSize = DualDexTheme.Type.meta
            typeface = DualDexTheme.Type.device
            isSingleLine = true
            maxLines = 1
        }
        statusArea.addView(timeView)
        statusArea.addView(
            batteryView,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginStart = context.dp(DualDexTheme.Spacing.standard)
            }
        )

        // Before the title and the optional actions, so it is measured, and read out, first.
        contextBar.addView(trustBadge, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            marginEnd = context.dp(DualDexTheme.Spacing.compact)
        })
        contextBar.addView(profileLabel)
        contextBar.addView(liveIndicator, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            marginStart = context.dp(DualDexTheme.Spacing.compact)
            marginEnd = context.dp(DualDexTheme.Spacing.standard)
        })
        contextBar.addView(
            battleIndicator,
            LayoutParams(LayoutParams.WRAP_CONTENT, context.dp(DualDexTheme.Spacing.touchTarget)).apply {
                marginStart = context.dp(DualDexTheme.Spacing.compact)
                marginEnd = context.dp(DualDexTheme.Spacing.standard)
            }
        )
        if (onQuickClamshellToggle != null || onLayoutPresetPickerRequested != null) {
            val presetBtn = DualDexComponents.ghostControl(context, "") {
                (onQuickClamshellToggle ?: onLayoutPresetPickerRequested)?.invoke()
            }.apply {
                textSize = DualDexTheme.Type.compact
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                maxWidth = context.dp(132)
                minWidth = context.dp(DualDexTheme.Spacing.touchTarget)
                visibility = View.GONE
                onLayoutPresetPickerRequested?.let { picker ->
                    setOnLongClickListener {
                        picker()
                        true
                    }
                }
            }
            layoutPresetBtn = presetBtn
            contextBar.addView(
                presetBtn,
                LayoutParams(LayoutParams.WRAP_CONTENT, context.dp(DualDexTheme.Spacing.touchTarget)).apply {
                    marginEnd = context.dp(DualDexTheme.Spacing.standard)
                }
            )
        }
        contextBar.addView(statusArea, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(contextBar)
        addView(unlockBanner)
        addView(richPresenceView)

        updateTime()
        updateBattery(null)

        contentContainer = FrameLayout(context).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f)
            if (navigator) {
                // LCD viewport: the frame is a foreground so it also cuts the corners of
                // whatever rectangular screen is hosted inside.
                setBackgroundColor(DualDexTheme.Color.background)
                foreground = DualDexComponents.lcdPanel(
                    context,
                    color = DualDexTheme.Color.transparent,
                    strokeColor = DualDexTheme.Color.border,
                    maskColor = DualDexTheme.Color.bezel
                )
                val pad = context.dp(1)
                setPadding(pad, pad, pad, pad)
            }
        }
        addView(contentContainer)

        navBar = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            if (!navigator) setBackgroundColor(DualDexTheme.Color.surface)
        }
        primaryDestinations.forEach { destination ->
            lateinit var navItem: DualDexNavigationItem
            navItem = DualDexComponents.navigationItem(
                context,
                destination.iconRes,
                destination.tab.title,
                destination.microLabel
            ) {
                if (currentTab != destination.tab) navItem.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                navigateTo(destination.tab)
            }
            tabButtons[destination.tab] = navItem
            navBar.addView(navItem, LayoutParams(0, context.dp(DualDexTheme.Control.primaryNavigationHeight), 1f))
        }
        addView(navBar, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        applyChromeDensity()
        updateContextBar()
        switchTab(viewModel.selectedTab.value)
    }

    fun switchTab(tab: CompanionTab) {
        val showAchievements = tab == CompanionTab.MORE && viewModel.achievementsOpen.value
        val showNuzlocke = tab == CompanionTab.MORE && viewModel.nuzlockeOpen.value
        if (currentTab == tab && contentContainer.childCount > 0 &&
            achievementsOpen == showAchievements && nuzlockeOpen == showNuzlocke
        ) {
            updateNavigationSelection(tab)
            return
        }
        val hadContentFocus = !isInTouchMode && contentContainer.hasFocus()
        contentFocus = null // Leaving on purpose: nothing for onFocusMoved to restore.
        currentTab = tab
        achievementsOpen = showAchievements
        nuzlockeOpen = showNuzlocke
        contentContainer.removeAllViews()
        val activeView: View = when (tab) {
            CompanionTab.HOME -> homeView.apply {
                updateResumeCard()
                updateFolderStatus()
            }
            CompanionTab.PARTY -> partyView.also { refreshParty() }
            CompanionTab.MAP -> mapView.apply { refreshUI() }
            CompanionTab.POKEDEX -> pokedexView.apply { refreshUI() }
            CompanionTab.BAG -> bagTrainerView.also { refreshBagTrainer() }
            CompanionTab.GUIDE -> guideView.also { refreshGuide(force = true) }
            CompanionTab.CALC -> calcView.apply { refreshUI() }
            CompanionTab.BATTLE -> battleView.apply {
                CompanionNavigation.battleModeForGlobalDestination(tab)?.let(::selectMode)
                refreshUI()
            }
            CompanionTab.TYPES -> battleView.apply {
                selectMode(BattleMode.TYPE_MATCHUPS)
                refreshUI()
            }
            CompanionTab.DOCS -> docsView.apply { refreshUI() }
            CompanionTab.CHEATS -> cheatsView.apply { refreshUI() }
            CompanionTab.SAVES -> savesView.apply { refreshUI() }
            CompanionTab.CHAMPIONS -> championsView
            CompanionTab.SETTINGS -> settingsView
            CompanionTab.MORE -> if (showAchievements) {
                achievementsViewHolder.value.apply { render(retroAchievements.state.value) }
            } else if (showNuzlocke) {
                nuzlockeView.apply { refreshUI() }
            } else moreView
        }
        contentContainer.addView(activeView)
        // Feature views must never leave the shared clock/battery context strip hidden.
        updateContextBar()
        updateNavigationSelection(tab)
        if (hadContentFocus) (contentTarget() ?: selectedTabButton())?.requestFocus()
    }

    // ---- Controller focus: CompanionFocusPolicy decides, this section resolves views ----

    private fun regionOf(view: View?): FocusRegion? {
        var current = view
        while (current != null) {
            when (current) {
                this -> return FocusRegion.SINK
                contentContainer -> return FocusRegion.CONTENT
                navBar -> return FocusRegion.NAV_BAR
                contextBar -> return FocusRegion.HEADER
            }
            current = current.parent as? View
        }
        return null
    }

    private fun selectedTabButton(): View? = tabButtons[CompanionNavigation.primaryTabFor(currentTab)]

    private fun canHoldFocus(view: View) = view.isShown && view.isFocusable && view.isEnabled

    /** The remembered control, else the first one that is not a text field (which opens a keyboard). */
    private fun contentTarget(): View? {
        val controls = contentContainer.focusables()
        return rememberedControl(controls)
            ?: controls.firstOrNull { !it.onCheckIsTextEditor() }
            ?: controls.firstOrNull()
    }

    private fun rememberedControl(controls: List<View>): View? =
        focusMemory.resolve(destination, controls.focusKeys())
            ?.let(controls::get)
            ?.takeIf(::canHoldFocus)

    private fun contentTargetFrom(region: FocusRegion): View? = contentTarget()
        ?: headerControls().firstOrNull { it.isShown }
            ?.takeIf { CompanionFocusPolicy.emptyPaneExit(region) == FocusRegion.HEADER }
        ?: selectedTabButton()

    private fun siblingTab(focused: View, step: Int): View? {
        val from = tabButtons.entries.firstOrNull { it.value === focused }?.key ?: currentTab
        return tabButtons[CompanionFocusPolicy.cycle(from, step)]
    }

    private fun focusDirection(androidDirection: Int): FocusDirection? = when (androidDirection) {
        View.FOCUS_UP -> FocusDirection.UP
        View.FOCUS_DOWN -> FocusDirection.DOWN
        View.FOCUS_LEFT -> FocusDirection.LEFT
        View.FOCUS_RIGHT -> FocusDirection.RIGHT
        else -> null
    }

    override fun focusSearch(direction: Int): View? =
        resolveFocusMove(this, direction) ?: super.focusSearch(direction)

    override fun focusSearch(focused: View?, direction: Int): View? =
        focused?.let { resolveFocusMove(it, direction) } ?: super.focusSearch(focused, direction)

    private fun resolveFocusMove(focused: View, androidDirection: Int): View? {
        val direction = focusDirection(androidDirection) ?: return null
        val region = regionOf(focused) ?: return null
        val neighbour = if (region == FocusRegion.SINK) null
            else FocusFinder.getInstance().findNextFocus(this, focused, androidDirection)
        return when (CompanionFocusPolicy.resolveMove(region, direction, regionOf(neighbour))) {
            FocusMove.NEIGHBOUR -> neighbour
            FocusMove.CONTENT_TARGET -> contentTargetFrom(region)
            FocusMove.SELECTED_TAB -> selectedTabButton()
            FocusMove.PREVIOUS_TAB -> siblingTab(focused, -1)
            FocusMove.NEXT_TAB -> siblingTab(focused, 1)
            FocusMove.STAY -> focused
        }
    }

    /** Enters or leaves a control nested in a clickable card; see [CompanionFocusPolicy.nestedDirection]. */
    private fun nestedFocusMove(focused: View, androidDirection: Int): View? {
        val direction = focusDirection(androidDirection) ?: return null
        fun directionTo(parent: ViewGroup, child: View): FocusDirection {
            val rect = Rect(0, 0, child.width, child.height)
            parent.offsetDescendantRectToMyCoords(child, rect)
            return CompanionFocusPolicy.nestedDirection(
                (rect.exactCenterX() - parent.width / 2f) / parent.width.coerceAtLeast(1),
                (rect.exactCenterY() - parent.height / 2f) / parent.height.coerceAtLeast(1)
            )
        }
        if (focused is ViewGroup && focused.isClickable && focused !== this) {
            focused.focusables().firstOrNull { it !== focused && directionTo(focused, it) == direction }
                ?.let { return it }
        }
        var card = focused.parent as? ViewGroup
        while (card != null && card !== contentContainer && card !== this) {
            if (card.isClickable && card.isFocusable) {
                val leaves = directionTo(card, focused).opposite == direction &&
                    FocusFinder.getInstance().findNextFocus(card, focused, androidDirection) == null
                return card.takeIf { leaves }
            }
            card = card.parent as? ViewGroup
        }
        return null
    }

    /** The host's router only forwards these keys while no game is receiving them. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val freshPress = event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0
        val androidDirection = when (event.keyCode) {
            KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_R1 -> {
                if (freshPress) cycleTab(if (event.keyCode == KeyEvent.KEYCODE_BUTTON_L1) -1 else 1)
                return true
            }
            KeyEvent.KEYCODE_DPAD_UP -> View.FOCUS_UP
            KeyEvent.KEYCODE_DPAD_DOWN -> View.FOCUS_DOWN
            KeyEvent.KEYCODE_DPAD_LEFT -> View.FOCUS_LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> View.FOCUS_RIGHT
            else -> return super.dispatchKeyEvent(event)
        }
        // Before the children: a ScrollView moves focus itself and would skip the nested control.
        if (event.action == KeyEvent.ACTION_DOWN &&
            findFocus()?.let { nestedFocusMove(it, androidDirection) }?.requestFocus() == true
        ) return true
        return super.dispatchKeyEvent(event)
    }

    private fun cycleTab(step: Int) {
        navigateTo(CompanionFocusPolicy.cycle(currentTab, step))
        (contentTarget() ?: selectedTabButton())?.requestFocusFromTouch()
    }

    /**
     * Screens rebuild rows in place. When that removes, hides or disables the focused control,
     * Android moves focus to an arbitrary view in the window; bring it back to the same spot.
     */
    private fun onFocusMoved(focused: View?) {
        val previous = contentFocus
        if (focused != null && regionOf(focused) == FocusRegion.CONTENT) {
            contentFocus = focused
            focusMemory.remember(destination, focusKeyOf(focused, contentContainer.focusables().indexOf(focused)))
        } else if (previous != null) {
            contentFocus = null
            if (!canHoldFocus(previous)) post(::restoreContentFocus)
        }
    }

    private fun restoreContentFocus() {
        if (isInTouchMode || !isShown || contentContainer.hasFocus()) return
        (rememberedControl(contentContainer.focusables()) ?: selectedTabButton())?.requestFocus()
    }

    private fun backStep(): CompanionBackStep = CompanionFocusPolicy.resolveBack(
        hasDocsHistory = canHandleDocsBackPress(),
        hasDetail = backHandler()?.hasBackStep == true,
        isSecondaryScreen = secondaryBack() != SecondaryBack.NONE,
        focus = regionOf(findFocus()) ?: FocusRegion.SINK
    )

    /** Controller B with no game running: one level up. False when there is nothing to leave. */
    fun handleControllerBack(): Boolean {
        when (backStep()) {
            CompanionBackStep.DOCS_HISTORY -> handleDocsBackPress()
            CompanionBackStep.CLOSE_DETAIL, CompanionBackStep.RETURN_TO_MORE -> handleBackFromSecondary()
            CompanionBackStep.FOCUS_NAVIGATION -> selectedTabButton()?.requestFocusFromTouch()
            CompanionBackStep.NONE -> return false
        }
        return true
    }

    private fun backHandler(): CompanionBackHandler? = contentContainer.getChildAt(0) as? CompanionBackHandler

    private fun refreshParty() = when (val view = partyView) {
        is PartyScreenView -> view.refreshUI()
        is ClassicPartyScreenView -> view.refreshUI()
        else -> Unit
    }

    private fun refreshBagTrainer() {
        val snap = viewModel.bagTrainerRenderSnapshot()
        bagTrainerView.render(
            trainerCard = snap.trainerCard,
            bag = snap.bag,
            pokedexCaught = snap.pokedexCaught,
            pokedexSeen = snap.pokedexSeen,
            gameId = snap.activeGameId,
            pack = snap.visual.pack,
            romLoaded = snap.romLoaded,
            layoutSupported = snap.layoutSupported,
            profileName = snap.profileName
        )
    }

    private fun refreshGuide(force: Boolean = false) {
        val snap = viewModel.guideRenderSnapshot()
        if (!force && snap == lastGuideRender) return
        lastGuideRender = snap
        guideView.render(snap.context, snap.romSha256, snap.profileName)
    }

    /** Shows or hides the header's layout-preset action. No-op where the host passed no callbacks. */
    fun updateLayoutPresetAction(visible: Boolean, label: String, contentDesc: String) {
        val button = layoutPresetBtn ?: return
        layoutPresetFullLabel = label
        applyLayoutPresetLabel()
        button.contentDescription = contentDesc
        button.visibility = if (visible) View.VISIBLE else View.GONE
    }

    /** A sub-360 dp rail shows only the glyph; TalkBack keeps the full content description. */
    private fun applyLayoutPresetLabel() {
        layoutPresetBtn?.text = if (presetLabelCondensed) "⇄" else layoutPresetFullLabel
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // Only the single-window host (which owns the preset action) docks into 320–420 dp rails;
        // the external presentation keeps its full header.
        if (layoutPresetBtn != null) {
            val available = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) 0
            else MeasureSpec.getSize(widthMeasureSpec)
            val compact = available > 0 && available < context.dp(DisplayLayoutPolicy.CHROME_COMPACT_MAX_WIDTH_DP)
            if (compact != headerCompact) {
                headerCompact = compact
                applyBrandAndClockVisibility()
            }
            val condensed = available > 0 && available < context.dp(NARROW_PRESET_LABEL_MAX_WIDTH_DP)
            if (condensed != presetLabelCondensed) {
                presetLabelCondensed = condensed
                applyLayoutPresetLabel()
            }
        }
        // Before the children are measured, so this pass already uses the adapted header.
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    /**
     * Re-sizes the shell chrome in place. No child is detached, so the cached Docs WebView and the
     * active screen survive a density change untouched.
     */
    fun setChromeDensity(density: ChromeDensity) {
        if (density == chromeDensity) return
        chromeDensity = density
        applyChromeDensity()
        if (battleViewHolder.isInitialized()) battleView.setChromeDensity(density)
    }

    private fun headerControls(): List<View> = listOfNotNull(closeButton, battleIndicator, layoutPresetBtn)

    private fun applyChromeDensity() {
        val navigator = DualDexTheme.isNavigator
        val compact = chromeDensity == ChromeDensity.COMPACT
        if (!compact) clearHeaderTouchTargets()
        val metrics = CompanionChromeMetrics.resolve(chromeDensity, navigator)
        val tight = context.dp(DualDexTheme.Spacing.tight)
        val side = context.dp(DualDexTheme.Spacing.compact)

        if (navigator) {
            // One virtual device: thin shell rim, dark bezel, LCD viewport (#133).
            val shell = context.dp(metrics.shellInsetDp)
            val inset = shell + context.dp(metrics.bezelInsetDp)
            background = NavigatorFrameDrawable(shell.toFloat(), context.dp(if (compact) 4 else 10).toFloat())
            setPadding(inset, inset, inset, inset)
        }

        when {
            compact -> {
                contextBar.minimumHeight = context.dp(metrics.contextBarHeightDp)
                contextBar.setPadding(side, 0, side, 0)
            }
            navigator -> {
                contextBar.minimumHeight = context.dp(metrics.contextBarHeightDp)
                contextBar.setPadding(side, 0, side, tight)
            }
            else -> {
                val section = context.dp(DualDexTheme.Spacing.section)
                contextBar.minimumHeight = 0
                contextBar.setPadding(section, side, section, side)
            }
        }
        // COMPACT draws the controls at bar height; updateHeaderTouchTargets() restores 48 dp hits.
        val controlHeight = context.dp(if (compact) metrics.contextBarHeightDp else DualDexTheme.Spacing.touchTarget)
        headerControls().forEach { control ->
            val params = control.layoutParams
            if (params.height != controlHeight) {
                params.height = controlHeight
                control.layoutParams = params
            }
        }
        applyBrandAndClockVisibility()

        val navSide = if (navigator) 0 else tight
        navBar.setPadding(
            navSide, context.dp(metrics.navBarTopPaddingDp), navSide, context.dp(metrics.navBarBottomPaddingDp)
        )
        val navHeight = context.dp(metrics.navBarHeightDp)
        val itemVerticalPadding = if (compact) 0 else tight
        tabButtons.values.forEach { item ->
            val params = item.layoutParams
            if (params.height != navHeight) {
                params.height = navHeight
                item.layoutParams = params
            }
            item.setPadding(tight, itemVerticalPadding, tight, itemVerticalPadding)
            // A 48 dp item fits icon + label only; the Navigator micro-label (first of three
            // children) is decorative and TalkBack reads the item's own content description.
            if (item.childCount == 3) item.getChildAt(0).visibility = if (compact) View.GONE else View.VISIBLE
        }
    }

    /** COMPACT never shows the brand or host clock/battery; STANDARD hides them on narrow rails. */
    private fun applyBrandAndClockVisibility() {
        val shown = if (headerCompact || chromeDensity == ChromeDensity.COMPACT) View.GONE else View.VISIBLE
        navBrandView?.visibility = shown
        statusArea.visibility = shown
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        updateHeaderTouchTargets()
    }

    /** Extends each 32 dp COMPACT header control to a 48 × 48 dp hit rect, clamped inside this view. */
    private fun updateHeaderTouchTargets() {
        if (chromeDensity != ChromeDensity.COMPACT) {
            clearHeaderTouchTargets()
            return
        }
        val minSize = context.dp(DualDexTheme.Spacing.touchTarget)
        val controls = headerControls().filter { it.visibility == View.VISIBLE && it.width > 0 && it.height > 0 }
        val targets = controls.map { control ->
            control to Rect().also { rect ->
                control.getHitRect(rect)
                rect.offset(contextBar.left, contextBar.top)
                val growX = (minSize - rect.width()).coerceAtLeast(0)
                val growY = (minSize - rect.height()).coerceAtLeast(0)
                rect.inset(-(growX + 1) / 2, -(growY + 1) / 2)
                if (rect.left < 0) rect.offset(-rect.left, 0)
                if (rect.top < 0) rect.offset(0, -rect.top)
                if (rect.right > width) rect.offset((width - rect.right).coerceAtLeast(-rect.left), 0)
                if (rect.bottom > height) rect.offset(0, (height - rect.bottom).coerceAtLeast(-rect.top))
            }
        }
        // A control swapped for a new View at the same bounds (e.g. layout preset button) must rebuild.
        if (targets.size == headerTargets.size &&
            targets.indices.all { targets[it].first === headerTargets[it].first && targets[it].second == headerTargets[it].second }
        ) return
        headerTargets = targets
        touchDelegate = if (targets.isEmpty()) null
        else CompositeTouchDelegate(this, targets.map { (control, rect) -> TouchDelegate(rect, control) })
    }

    private fun clearHeaderTouchTargets() {
        if (headerTargets.isEmpty() && touchDelegate == null) return
        headerTargets = emptyList()
        touchDelegate = null
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        // Claim only the slop outside the bar; touches on the bar reach the controls directly.
        // Without this a passive hosted screen (e.g. a ScrollView) would consume the press before
        // the delegate sees it. Interactive sub-screen controls under the slop keep their touch;
        // if nothing below handles it, it still falls through to onTouchEvent and the delegate.
        if (ev.actionMasked == MotionEvent.ACTION_DOWN && headerTargets.isNotEmpty()) {
            val x = ev.x.toInt()
            val y = ev.y.toInt()
            val insideBar = y >= contextBar.top && y < contextBar.bottom
            if (!insideBar && headerTargets.any { it.second.contains(x, y) } &&
                !contentHasInteractiveViewAt(ev.x, ev.y)
            ) return true
        }
        return super.onInterceptTouchEvent(ev)
    }

    /** [x], [y] are in this view's coordinates. */
    private fun contentHasInteractiveViewAt(x: Float, y: Float): Boolean {
        val container = contentContainer
        if (container.visibility != View.VISIBLE) return false
        val localX = x + scrollX - container.left - container.translationX
        val localY = y + scrollY - container.top - container.translationY
        if (localX < 0f || localY < 0f || localX >= container.width || localY >= container.height) return false
        return hasInteractiveDescendantAt(container, localX, localY)
    }

    /** Walks [parent]'s children top-most first; [xInParent], [yInParent] are in [parent]'s coordinates. */
    private fun hasInteractiveDescendantAt(parent: ViewGroup, xInParent: Float, yInParent: Float): Boolean {
        for (index in parent.childCount - 1 downTo 0) {
            val child = parent.getChildAt(index)
            if (child.visibility != View.VISIBLE) continue
            val childX = xInParent + parent.scrollX - child.left - child.translationX
            val childY = yInParent + parent.scrollY - child.top - child.translationY
            if (childX < 0f || childY < 0f || childX >= child.width || childY >= child.height) continue
            if (isInteractiveTouchTarget(child)) return true
            if (child is ViewGroup && hasInteractiveDescendantAt(child, childX, childY)) return true
        }
        return false
    }

    private fun isInteractiveTouchTarget(view: View): Boolean = when (view) {
        is WebView, is SeekBar, is RegionMapView, is Checkable -> true
        // Item clicks are handled by the list itself, not by its (non-clickable) rows.
        is AdapterView<*> -> view.onItemClickListener != null || view.onItemLongClickListener != null
        // Scroll containers are passive wrappers: recurse into their content instead.
        is ScrollView, is HorizontalScrollView -> false
        else -> view.isClickable || view.isLongClickable || view.onCheckIsTextEditor()
    }

    /** [TouchDelegate] holds one target; this routes a gesture to whichever control it started on. */
    private class CompositeTouchDelegate(
        host: View,
        private val delegates: List<TouchDelegate>
    ) : TouchDelegate(Rect(), host) {
        private var active: TouchDelegate? = null

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                active = delegates.firstOrNull { it.onTouchEvent(event) }
                return active != null
            }
            val target = active ?: return false
            val handled = target.onTouchEvent(event)
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                active = null
            }
            return handled
        }
    }

    fun refreshHomeScreen() {
        post {
            homeView.updateResumeCard()
            homeView.updateFolderStatus()
        }
    }

    fun notifyProfileChanged() {
        post {
            updateContextBar()
            when (viewModel.selectedTab.value) {
                CompanionTab.HOME -> homeView.updateResumeCard()
                CompanionTab.PARTY -> refreshParty()
                CompanionTab.MAP -> mapView.refreshUI()
                CompanionTab.POKEDEX -> pokedexView.refreshUI()
                CompanionTab.BAG -> refreshBagTrainer()
                CompanionTab.GUIDE -> refreshGuide()
                CompanionTab.CALC -> calcView.refreshUI()
                CompanionTab.BATTLE,
                CompanionTab.TYPES -> battleView.refreshUI()
                CompanionTab.DOCS -> docsView.refreshUI()
                CompanionTab.CHEATS -> cheatsView.refreshUI()
                CompanionTab.SAVES -> savesView.refreshUI()
                else -> Unit
            }
        }
    }

    fun notifyPartyUpdated() {
        post {
            updateContextBar()
            when (viewModel.selectedTab.value) {
                CompanionTab.PARTY -> refreshParty()
                CompanionTab.GUIDE -> refreshGuide()
                CompanionTab.CALC -> calcView.refreshUI()
                CompanionTab.BATTLE -> battleView.refreshUI()
                else -> Unit
            }
        }
    }

    fun refreshSavesTab() {
        post {
            if (viewModel.selectedTab.value == CompanionTab.SAVES) savesView.refreshUI()
        }
    }

    fun canHandleDocsBackPress() =
        currentTab == CompanionTab.DOCS && docsViewHolder.isInitialized() && docsView.canHandleBackPress()

    fun handleDocsBackPress() =
        currentTab == CompanionTab.DOCS && docsViewHolder.isInitialized() && docsView.handleBackPress()

    private fun secondaryBack() = CompanionNavigation.secondaryBack(
        tab = currentTab,
        achievementsOpen = viewModel.achievementsOpen.value,
        diagnosticsExpanded = moreViewHolder.isInitialized() && moreView.isDiagnosticsExpanded,
        nuzlockeOpen = viewModel.nuzlockeOpen.value
    )

    /** An open detail on any screen, or any secondary screen, has a parent to go back to. */
    fun canNavigateBackFromSecondaryScreen() = backHandler()?.hasBackStep == true || secondaryBack() != SecondaryBack.NONE

    fun handleBackFromSecondary(): Boolean {
        backHandler()?.takeIf { it.hasBackStep }?.let {
            it.stepBack()
            return true
        }
        when (secondaryBack()) {
            SecondaryBack.NONE -> return false
            SecondaryBack.COLLAPSE_DIAGNOSTICS -> moreView.collapseDiagnostics()
            SecondaryBack.RETURN_TO_MORE -> navigateTo(CompanionTab.MORE)
        }
        return true
    }

    private fun navigateTo(tab: CompanionTab) {
        if (tab == CompanionTab.BATTLE) {
            viewModel.selectTab(tab)
            CompanionNavigation.battleModeForGlobalDestination(tab)?.let(battleView::selectMode)
        }
        viewModel.selectTab(tab)
        switchTab(tab)
    }

    private fun updateNavigationSelection(tab: CompanionTab) {
        val primaryTab = CompanionNavigation.primaryTabFor(tab)
        tabButtons.forEach { (destination, button) ->
            button.setSelectedState(destination == primaryTab)
        }
    }

    private fun updateContextBar() {
        val identity = viewModel.activeRomIdentity.value
        val inBattle = viewModel.isInBattle.value
        val trust = viewModel.runtimeRomTrust.value
        if (identity != null) {
            val labels = ContextLabelFormatter.contextStrip(identity.displayName, viewModel.activeProfile.value, trust)
            profileLabel.text = labels.title
            trustBadge.text = labels.pinnedTrustBadge.orEmpty()
        } else {
            profileLabel.text = ""
            trustBadge.text = ""
        }
        profileLabel.visibility = View.VISIBLE
        trustBadge.visibility = if (trustBadge.text.isEmpty()) View.GONE else View.VISIBLE
        liveIndicator.visibility = if (identity != null && trust.hasActiveRom && trust.isVerified) View.VISIBLE else View.GONE
        battleIndicator.visibility = if (inBattle) View.VISIBLE else View.GONE
        contextBar.visibility = View.VISIBLE
    }

    private fun updateTime() {
        timeView.text = CompanionStatusFormatter.formatTime(context)
    }

    private fun updateBattery(intent: Intent?) {
        val display = CompanionStatusFormatter.formatBattery(intent)
        batteryView.text = display.text
        batteryView.setTextColor(display.color)
    }

    internal fun getDisplayedTime(): CharSequence = timeView.text
    internal fun getDisplayedBattery(): CharSequence = batteryView.text

    /** Called only when this shell is permanently discarded, not during tab navigation. */
    fun release() {
        if (docsViewHolder.isInitialized()) docsViewHolder.value.release()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnGlobalFocusChangeListener(focusTracker)
        viewScope?.cancel()
        val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
        viewScope = scope

        updateTime()
        val stickyBattery = try {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        } catch (_: Throwable) {
            null
        }
        updateBattery(stickyBattery)

        if (!isReceiverRegistered) {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_TIME_TICK)
                addAction(Intent.ACTION_TIME_CHANGED)
                addAction(Intent.ACTION_TIMEZONE_CHANGED)
                addAction(Intent.ACTION_BATTERY_CHANGED)
            }
            try {
                ContextCompat.registerReceiver(
                    context,
                    statusReceiver,
                    filter,
                    ContextCompat.RECEIVER_NOT_EXPORTED
                )
                isReceiverRegistered = true
            } catch (e: Throwable) {
                Log.w("DualDex", "Could not register status receiver: ${e.message}")
            }
        }

        scope.launch { viewModel.playerParty.collectLatest { notifyPartyUpdated() } }
        scope.launch { viewModel.activeProfile.collectLatest { notifyProfileChanged() } }
        scope.launch { viewModel.activeRomIdentity.collectLatest { notifyProfileChanged() } }
        scope.launch { viewModel.runtimeRomTrust.collectLatest { notifyProfileChanged() } }
        scope.launch { viewModel.achievementsOpen.collectLatest { switchTab(viewModel.selectedTab.value) } }
        scope.launch { viewModel.nuzlockeOpen.collectLatest { switchTab(viewModel.selectedTab.value) } }
        scope.launch {
            viewModel.trainerCardSnapshot.collectLatest {
                when (viewModel.selectedTab.value) {
                    CompanionTab.BAG -> refreshBagTrainer()
                    CompanionTab.GUIDE -> refreshGuide()
                    else -> Unit
                }
            }
        }
        scope.launch {
            viewModel.bagSnapshot.collectLatest {
                if (viewModel.selectedTab.value == CompanionTab.BAG) refreshBagTrainer()
            }
        }
        scope.launch {
            viewModel.resolvedLocation.collectLatest {
                if (viewModel.selectedTab.value == CompanionTab.GUIDE) refreshGuide()
            }
        }
        scope.launch {
            viewModel.pokedexSnapshot.collectLatest {
                when (viewModel.selectedTab.value) {
                    CompanionTab.BAG -> refreshBagTrainer()
                    CompanionTab.GUIDE -> refreshGuide()
                    else -> Unit
                }
            }
        }
        scope.launch { retroAchievements.state.collectLatest(::renderRetroAchievements) }
        scope.launch {
            retroAchievements.unlockBanner.collectLatest { event ->
                val state = retroAchievements.state.value
                unlockBanner.visibility = if (event != null && state.showBanners) View.VISIBLE else View.GONE
                if (event != null) {
                    unlockBanner.text = "Achievement unlocked · ${event.title} (${event.points} pts)"
                    if (state.playUnlockSound) {
                        runCatching {
                            val tone = unlockTone ?: ToneGenerator(AudioManager.STREAM_MUSIC, 50).also { unlockTone = it }
                            tone.startTone(ToneGenerator.TONE_PROP_ACK, 180)
                        }
                    }
                    delay(4000)
                    retroAchievements.dismissBanner(event)
                }
            }
        }
        // Battle auto-open is owned by the session's BattleAutoOpenCoordinator, not by this view.
        scope.launch { viewModel.isInBattle.collectLatest { notifyPartyUpdated() } }
        scope.launch {
            viewModel.selectedTab.collectLatest { tab ->
                if (currentTab != tab) switchTab(tab)
            }
        }
    }

    private fun renderRetroAchievements(state: RaSessionState) {
        richPresenceView.text = state.richPresence
        richPresenceView.visibility = if (state.richPresence.isBlank()) View.GONE else View.VISIBLE
        if (!state.showBanners) unlockBanner.visibility = View.GONE
        if (achievementsOpen) achievementsViewHolder.value.render(state)
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnGlobalFocusChangeListener(focusTracker)
        super.onDetachedFromWindow()
        if (isReceiverRegistered) {
            try {
                context.unregisterReceiver(statusReceiver)
            } catch (_: Throwable) {
            }
            isReceiverRegistered = false
        }
        viewScope?.cancel()
        viewScope = null
        unlockTone?.release()
        unlockTone = null
    }

    private companion object {
        const val NARROW_PRESET_LABEL_MAX_WIDTH_DP = 360
    }
}
