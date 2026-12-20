package com.dualdex.companion.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Typeface
import android.media.AudioManager
import android.media.ToneGenerator
import android.net.Uri
import android.text.TextUtils
import android.util.Log
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.dualdex.R
import com.dualdex.adaptive.DisplayLayoutPolicy
import com.dualdex.companion.CompanionNavigation
import com.dualdex.companion.CompanionTab
import com.dualdex.companion.CompanionViewModel
import com.dualdex.emulator.ShaderFilter
import com.dualdex.retroachievements.RaSessionState
import com.dualdex.retroachievements.RetroAchievementsService
import com.dualdex.romhack.RomCompatibilityMessages
import com.dualdex.romhack.RomHackProfile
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
    private val onCloseOrCollapseRequested: (() -> Unit)? = null,
    /** Single-window host only: 1-tap Clamshell ↔ Auto. Null on the external presentation. */
    private val onQuickClamshellToggle: (() -> Unit)? = null,
    /** Single-window host only: opens the full layout-preset picker. */
    private val onLayoutPresetPickerRequested: (() -> Unit)? = null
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
    internal val sheetHeader: View get() = contextBar
    private val profileLabel: TextView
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
    private val battleView: BattleConsoleScreenView by lazy {
        BattleConsoleScreenView(context, viewModel) { navigateTo(CompanionTab.CALC) }
    }
    private val docsViewHolder = lazy { DocsScreenView(context, viewModel) }
    private val docsView: DocsScreenView get() = docsViewHolder.value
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
            onVisualStyleChanged = onVisualStyleChanged
        )
    }
    private val retroAchievements = RetroAchievementsService.get(context)
    private val achievementsViewHolder = lazy {
        AchievementsScreenView(context, retroAchievements) { navigateTo(CompanionTab.MORE) }
    }
    private val moreView by lazy { MoreScreenView(context, ::navigateTo, viewModel::openAchievements) }
    private val hardcoreCheatsNotice by lazy {
        TextView(context).apply {
            text = "Cheats are unavailable during Hardcore. Change the mode in More → Achievements."
            setTextColor(DualDexTheme.Color.textPrimary)
            textSize = DualDexTheme.Type.body
            val inset = context.dp(DualDexTheme.Spacing.section)
            setPadding(inset, inset, inset, inset)
        }
    }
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

    private var currentTab: CompanionTab = CompanionTab.HOME
    private var viewScope: CoroutineScope? = null

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS
        orientation = VERTICAL
        val navigator = DualDexTheme.isNavigator
        if (navigator) {
            // One virtual device: thin shell rim, dark bezel, LCD viewport (#133).
            val shell = context.dp(DualDexTheme.Control.shellInset)
            val inset = shell + context.dp(DualDexTheme.Control.bezelInset)
            background = NavigatorFrameDrawable(shell.toFloat(), context.dp(10).toFloat())
            setPadding(inset, inset, inset, inset)
        } else {
            setBackgroundColor(DualDexTheme.Color.background)
        }

        contextBar = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            if (navigator) {
                minimumHeight = context.dp(36)
                setPadding(context.dp(DualDexTheme.Spacing.compact), 0, context.dp(DualDexTheme.Spacing.compact), context.dp(DualDexTheme.Spacing.tight))
            } else {
                setPadding(
                    context.dp(DualDexTheme.Spacing.section),
                    context.dp(DualDexTheme.Spacing.compact),
                    context.dp(DualDexTheme.Spacing.section),
                    context.dp(DualDexTheme.Spacing.compact)
                )
                setBackgroundColor(DualDexTheme.Color.surface)
            }
        }
        onCloseOrCollapseRequested?.let { close ->
            contextBar.addView(TextView(context).apply {
                text = "✕"
                textSize = 20f
                gravity = Gravity.CENTER
                contentDescription = "Close companion"
                setTextColor(DualDexTheme.Color.textPrimary)
                isFocusable = true
                setOnClickListener { close() }
            }, LayoutParams(context.dp(48), context.dp(48)))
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

        val navBar = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            if (navigator) {
                setPadding(0, context.dp(DualDexTheme.Spacing.tight), 0, 0)
            } else {
                setPadding(
                    context.dp(DualDexTheme.Spacing.tight),
                    context.dp(DualDexTheme.Spacing.tight),
                    context.dp(DualDexTheme.Spacing.tight),
                    context.dp(DualDexTheme.Spacing.compact)
                )
                setBackgroundColor(DualDexTheme.Color.surface)
            }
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

        updateContextBar()
        switchTab(viewModel.selectedTab.value)
    }

    fun switchTab(tab: CompanionTab) {
        val showAchievements = tab == CompanionTab.MORE && viewModel.achievementsOpen.value
        val showCheatNotice = tab == CompanionTab.CHEATS && !viewModel.coreCoordinator.raHardcorePolicy.mayUseCheats
        val unchangedCheats = tab != CompanionTab.CHEATS ||
            (contentContainer.getChildAt(0) === hardcoreCheatsNotice) == showCheatNotice
        if (currentTab == tab && contentContainer.childCount > 0 &&
            achievementsOpen == showAchievements && unchangedCheats) {
            updateNavigationSelection(tab)
            return
        }
        currentTab = tab
        achievementsOpen = showAchievements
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
            CompanionTab.CHEATS -> if (showCheatNotice) hardcoreCheatsNotice else cheatsView.apply { refreshUI() }
            CompanionTab.SAVES -> savesView.apply { refreshUI() }
            CompanionTab.SETTINGS -> settingsView
            CompanionTab.MORE -> if (showAchievements) {
                achievementsViewHolder.value.apply { render(retroAchievements.state.value) }
            } else moreView
        }
        contentContainer.addView(activeView)
        // Feature views must never leave the shared clock/battery context strip hidden.
        updateContextBar()
        updateNavigationSelection(tab)
    }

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
                val shown = if (compact) View.GONE else View.VISIBLE
                navBrandView?.visibility = shown
                statusArea.visibility = shown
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
                CompanionTab.CHEATS -> if (viewModel.coreCoordinator.raHardcorePolicy.mayUseCheats) cheatsView.refreshUI()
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

    fun canNavigateBackFromSecondaryScreen() =
        currentTab !in CompanionNavigation.primaryTabs ||
            (currentTab == CompanionTab.MORE && viewModel.achievementsOpen.value)

    fun handleBackFromSecondary(): Boolean {
        if (!canNavigateBackFromSecondaryScreen()) return false
        navigateTo(CompanionTab.MORE) // selectTab also clears achievementsOpen.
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
            val displayName = identity.displayName.trim().ifBlank { "Game" }
            val profile = viewModel.activeProfile.value
            val profileName = RomCompatibilityMessages.profileLabel(profile, trust.status).trim()
            val baseLabel = if (
                profileName.isNotBlank() &&
                !ContextLabelFormatter.namesDescribeSameGame(displayName, profileName)
            ) {
                "$displayName · $profileName"
            } else {
                displayName
            }
            profileLabel.text = if (trust.hasActiveRom && !trust.isVerified && profile.id != RomHackProfile.UNSUPPORTED.id) {
                "$baseLabel [${RomCompatibilityMessages.badge(trust.status)}]"
            } else {
                baseLabel
            }
            profileLabel.visibility = View.VISIBLE
        } else {
            profileLabel.text = ""
            profileLabel.visibility = View.VISIBLE
        }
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
        scope.launch {
            viewModel.coreCoordinator.raHardcoreChanges.collectLatest {
                if (currentTab == CompanionTab.CHEATS) switchTab(currentTab)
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
