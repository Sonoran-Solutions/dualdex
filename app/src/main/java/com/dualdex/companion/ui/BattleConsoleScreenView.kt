package com.dualdex.companion.ui

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.dualdex.adaptive.ChromeDensity
import com.dualdex.battle.*
import com.dualdex.companion.CompanionViewModel
import com.dualdex.calculator.CalcCapabilityPolicy
import com.dualdex.calculator.CalcSupport
import com.dualdex.pokemon.MoveCategory
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.pokemon.PokemonType
import com.dualdex.pokemon.gen12.Gen12LiveBattle
import com.dualdex.pokemon.resolveMove
import com.dualdex.romhack.RomHackProfile
import com.dualdex.romhack.RomCompatibilityMessages
import com.dualdex.tactics.KoPlannerAssumptions
import com.dualdex.tactics.KoPlannerAttack
import com.dualdex.tactics.PublicOpponentObservation
import com.dualdex.tactics.RevealedFoeMoveTracker
import com.dualdex.tactics.SwitchInDangerInput
import com.dualdex.tactics.SwitchInDangerPresenter
import com.dualdex.tactics.TacticsRules
import com.dualdex.tactics.TeamMatrixRequest
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest

enum class BattleMode(val title: String) {
    BATTLE("Battle"),
    TYPE_MATCHUPS("Type Matchups"),
    DETAILS("Details")
}

@Deprecated("Use BattleMode instead", ReplaceWith("BattleMode"))
typealias ConsoleSubtab = BattleMode

/**
 * Owns the attach-scoped [CoroutineScope] for [BattleConsoleScreenView].
 * Only [onAttach] may allocate a scope and [onDetach] cancels and clears it so detached
 * refreshes or click handlers never leak an orphaned [CoroutineScope].
 */
internal class AttachedScopeController(
    private val scopeFactory: () -> CoroutineScope = {
        CoroutineScope(Dispatchers.Main + SupervisorJob())
    }
) {
    var currentScope: CoroutineScope? = null
        private set

    fun onAttach(onAttached: (CoroutineScope) -> Unit): CoroutineScope {
        currentScope?.cancel()
        val scope = scopeFactory()
        currentScope = scope
        onAttached(scope)
        return scope
    }

    fun onDetach(beforeCancel: () -> Unit = {}) {
        beforeCancel()
        currentScope?.cancel()
        currentScope = null
    }
}

/**
 * Redesigned Battle Console. Built as a quiet handheld companion instrument panel.
 * View hierarchy is retained across 10 Hz polling updates to preserve touch, scroll,
 * and controller focus states without creating emulator fast-forward hitches.
 */
class BattleConsoleScreenView(
    context: Context,
    private val viewModel: CompanionViewModel,
    private val onOpenCalculatorRequested: (() -> Unit)? = null
) : LinearLayout(context), CompanionBackHandler {

    private var doublesTargetsKey = emptyList<Int>()
    private val doublesTargetSelector = ChipFlowLayout(
        context, hGap = context.dp(DualDexTheme.Spacing.compact), vGap = context.dp(DualDexTheme.Spacing.tight)
    )
    private var chromeDensity = ChromeDensity.STANDARD
    /** Responsive state applied in [onMeasure]; rebuilt only when one of the two flags flips. */
    private var compactMoveTiles = false
    private var narrowChips = false
    /** Narrow-rail party and Best Switch rows; applied in [onMeasure] and to rows created later. */
    private var stackedRowBadges = false

    // View Holders for incremental in-place updates
    private class CombatantHolder(
        val root: LinearLayout,
        val roleLabel: TextView,
        val nameView: TextView,
        val levelView: TextView,
        val typesRow: ViewGroup,
        val hpBar: ProgressBar,
        val hpTextView: TextView,
        val statusBadge: TextView,
        val statChipsRow: ViewGroup
    )

    private class MoveTileHolder(
        val root: LinearLayout,
        val content: LinearLayout,
        val placeholderView: TextView,
        val nameView: TextView,
        val typeBadgeContainer: LinearLayout,
        val ppView: TextView,
        val damageView: TextView,
        val effectivenessView: TextView
    ) {
        /** Type + PP state the background was last built for; avoids drawable churn at 10 Hz. */
        var styleKey: String? = null
        var badgeType: PokemonType? = null
    }

    private class PartyMemberRowHolder(
        val root: LinearLayout,
        val nameView: TextView,
        val levelView: TextView,
        val hpBar: ProgressBar,
        val hpTextView: TextView,
        val statusBadge: TextView,
        val actionWidget: TextView,
        val divider: View,
        val titleRow: LinearLayout,
        val infoCol: LinearLayout
    )

    private class SwitchAdvisorRowHolder(
        val root: LinearLayout,
        val rankView: TextView,
        val nameView: TextView,
        val reasonView: TextView,
        val confidenceBadge: TextView,
        val offenseView: TextView,
        val defenseBadge: TextView,
        val divider: View,
        val topRow: LinearLayout
    ) {
        var confidenceTier: SwitchConfidenceTier? = null
        var defenseTone: SwitchDefenseTone? = null
    }

    private class StatStageRowHolder(
        val statNameView: TextView,
        val playerValueView: TextView,
        val enemyValueView: TextView
    )

    private val modeSegmentedControl: DualDexSegmentedControl
    private var activeMode = BattleMode.BATTLE

    private val battleScrollView: ScrollView
    private val battleModeContainer: LinearLayout
    private val emptyStateContainer: LinearLayout
    private val liveBattleContainer: LinearLayout

    private val typeMatchupsView: TypeChartScreenView
    private val detailsScrollView: ScrollView
    private val detailsModeContainer: LinearLayout

    private val emptyStateTitleView: TextView
    private val emptyStateDetailView: TextView

    // Live Battle elements
    private lateinit var playerCombatantHolder: CombatantHolder
    private lateinit var enemyCombatantHolder: CombatantHolder
    private lateinit var speedBannerView: LinearLayout
    private lateinit var foeTeamRow: ChipFlowLayout
    private val foeTeamTracker = FoeTeamTracker()
    private lateinit var foeIntelRow: ChipFlowLayout
    private lateinit var speedBannerTitle: TextView
    private lateinit var speedBannerDetail: TextView
    private val readOnlyNoticeView: LinearLayout
    private val readOnlyNoticeText: TextView
    private val readOnlyNotice: LiveText
    private val actionFeedbackText: TextView
    private val actionFeedback: LiveText
    private val moveHolders = ArrayList<MoveTileHolder>(4)
    // Inline long-press details. The companion screen is a presentation window, which cannot
    // host a Dialog (Window type mismatch crash), so details render in the view hierarchy.
    private val moveDetailsPanel: TextView
    /** What the shown Gen 1/2 damage estimates leave out. */
    private val damageCaveatView: TextView
    private val moveDetails = MoveDetailsState()
    private val vanillaActionRow: LinearLayout
    private val bagActionButton: TextView
    private val runActionButton: TextView
    private val partyRowHolders = ArrayList<PartyMemberRowHolder>(6)
    private val partyRowsContainer: LinearLayout
    private val switchAdvisorSection: LinearLayout
    private val switchAdvisorHeaderRow: LinearLayout
    private val switchAdvisorHeaderBadge: TextView
    private val switchAdvisorToggleView: TextView
    private val switchAdvisorCard: LinearLayout
    private val switchAdvisorCaveatView: TextView
    private val switchAdvisorRowHolders = ArrayList<SwitchAdvisorRowHolder>(MAX_SWITCH_RECOMMENDATIONS)
    private var isSwitchAdvisorExpanded = true
    private val tacticsPanel: BattleTacticsPanelView
    private val revealedFoeMoves = RevealedFoeMoveTracker()
    /** The single active foe and its party slot, or null in doubles and while unresolved. */
    private var tacticsFoe: Pair<Int, ParsedPokemon>? = null
    private var lastHeaderConfidenceTier: SwitchConfidenceTier? = null

    // Details elements
    private val statStageRows = ArrayList<StatStageRowHolder>(7)
    private lateinit var trainingSection: LinearLayout
    private lateinit var trainingRows: LinearLayout
    private lateinit var fieldStatusContainer: LinearLayout
    private lateinit var moveDetailsContainer: LinearLayout

    private var actionFeedbackMessage: String? = null
    private var actionFeedbackResetJob: Job? = null

    private val scopeController = AttachedScopeController()
    private val viewScope: CoroutineScope?
        get() = scopeController.currentScope
    private val damageCalculator: BattleDamageCalculator = CachingBattleDamageCalculator()
    private val switchAdvisorPresenter = SwitchAdvisorPresenter(calculator = damageCalculator)
    private val switchInDangerPresenter = SwitchInDangerPresenter(damageCalculator)
    private var lastRenderedSwitchRecommendations: List<SwitchRecommendation>? = null
    private val movePresenter = BattleMovePresenter()
    /** Indexed by source move slot (null = empty slot); empty while a calculation is pending. */
    private val lastCachedMoves: List<MovePresentation?>
        get() = movePresenter.presentations

    init {
        orientation = VERTICAL
        setBackgroundColor(DualDexTheme.Color.background)

        // Fixed Top Chrome: Screen Title + Calculator Action + Mode Switch
        val topChrome = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(
                context.dp(DualDexTheme.Spacing.section),
                context.dp(DualDexTheme.Spacing.standard),
                context.dp(DualDexTheme.Spacing.section),
                context.dp(DualDexTheme.Spacing.tight)
            )
        }

        val titleRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleRow.addView(DualDexComponents.screenTitle(context, "Battle"), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        titleRow.addView(DualDexComponents.ghostControl(context, "Calculator") {
            viewModel.clearBattleCalcHandoff()
            onOpenCalculatorRequested?.invoke()
        })
        topChrome.addView(titleRow)

        modeSegmentedControl = DualDexComponents.segmentedControl(
            context = context,
            items = listOf("Battle", "Type Matchups", "Details"),
            initialIndex = 0
        ) { index ->
            val newMode = BattleMode.values()[index]
            if (activeMode != newMode) {
                selectMode(newMode)
            }
        }.apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = context.dp(DualDexTheme.Spacing.compact)
            }
        }
        topChrome.addView(modeSegmentedControl)
        addView(topChrome)

        // Main content switcher area
        val contentArea = FrameLayout(context).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f)
        }

        // 1. Mode: BATTLE
        battleScrollView = ScrollView(context).apply {
            isVerticalScrollBarEnabled = true
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        }
        battleModeContainer = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(
                context.dp(DualDexTheme.Spacing.section),
                context.dp(DualDexTheme.Spacing.compact),
                context.dp(DualDexTheme.Spacing.section),
                context.dp(DualDexTheme.Spacing.major)
            )
        }
        battleScrollView.addView(battleModeContainer)

        // Empty state inside battleModeContainer
        val emptyStateView = DualDexComponents.emptyState(
            context,
            "No battle in progress",
            "Matchup, moves, and damage predictions will appear when a battle starts."
        )
        emptyStateTitleView = emptyStateView.getChildAt(0) as TextView
        emptyStateDetailView = emptyStateView.getChildAt(1) as TextView
        emptyStateContainer = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            addView(emptyStateView)
            addView(DualDexComponents.secondaryButton(context, "Open Calculator") {
                onOpenCalculatorRequested?.invoke()
            }, LayoutParams(LayoutParams.WRAP_CONTENT, context.dp(DualDexTheme.Spacing.touchTarget)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            })
        }
        battleModeContainer.addView(emptyStateContainer)

        // Live battle hierarchy
        liveBattleContainer = LinearLayout(context).apply {
            orientation = VERTICAL
            visibility = View.GONE
        }
        battleModeContainer.addView(liveBattleContainer)
        liveBattleContainer.addView(doublesTargetSelector)

        // Build Matchup Card
        buildMatchupSection(liveBattleContainer)
        // Equal-width single row on normal panes; wraps to full names on sub-360 dp rails.
        foeTeamRow = ChipFlowLayout(context, hGap = 0, vGap = context.dp(DualDexTheme.Spacing.tight)).apply {
            equalWidthSingleRow = true
            visibility = View.GONE
        }
        liveBattleContainer.addView(foeTeamRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = context.dp(DualDexTheme.Spacing.section)
        })
        foeIntelRow = ChipFlowLayout(
            context, hGap = context.dp(DualDexTheme.Spacing.tight), vGap = context.dp(DualDexTheme.Spacing.tight)
        ).apply { visibility = View.GONE }
        liveBattleContainer.addView(foeIntelRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = context.dp(DualDexTheme.Spacing.compact)
        })
        liveBattleContainer.addView(DualDexComponents.secondaryButton(context, "What-If → Calc") {
            val problem = viewModel.sendBattleToCalc()
            if (problem != null) showFeedback(problem) else onOpenCalculatorRequested?.invoke()
        }.apply {
            contentDescription = "What-If, open this matchup in the calculator"
        }, LayoutParams(LayoutParams.WRAP_CONTENT, context.dp(DualDexTheme.Spacing.touchTarget)).apply {
            bottomMargin = context.dp(DualDexTheme.Spacing.section)
        })

        // Read-only notice
        readOnlyNoticeView = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = DualDexComponents.roundedDrawable(
                context,
                DualDexTheme.Color.surfaceDisabled,
                DualDexTheme.Radius.control,
                DualDexTheme.Color.border
            )
            setPadding(
                context.dp(DualDexTheme.Spacing.standard),
                context.dp(DualDexTheme.Spacing.compact),
                context.dp(DualDexTheme.Spacing.standard),
                context.dp(DualDexTheme.Spacing.compact)
            )
            visibility = View.GONE
        }
        readOnlyNoticeText = TextView(context).apply {
            setTextColor(DualDexTheme.Color.warning)
            textSize = DualDexTheme.Type.meta
            typeface = Typeface.DEFAULT_BOLD
        }
        readOnlyNotice = LiveText(readOnlyNoticeText)
        readOnlyNoticeView.addView(readOnlyNoticeText)
        liveBattleContainer.addView(readOnlyNoticeView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = context.dp(DualDexTheme.Spacing.standard)
        })

        // Action feedback pill
        actionFeedbackText = TextView(context).apply {
            setTextColor(DualDexTheme.Color.accent)
            textSize = DualDexTheme.Type.meta
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding(0, 0, 0, context.dp(DualDexTheme.Spacing.compact))
        }
        actionFeedback = LiveText(actionFeedbackText)
        liveBattleContainer.addView(actionFeedbackText)

        // Moves Section
        liveBattleContainer.addView(DualDexComponents.sectionTitle(context, "Moves"), LayoutParams(
            LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = context.dp(DualDexTheme.Spacing.compact) })

        // DS-style 2×2 grid in the game's move-menu order: 0 | 1 over 2 | 3.
        for (row in 0 until 2) {
            val rowLayout = LinearLayout(context).apply { orientation = HORIZONTAL }
            for (col in 0 until 2) {
                val holder = createMoveTileHolder()
                moveHolders += holder
                rowLayout.addView(holder.root, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply {
                    if (col == 0) marginEnd = context.dp(DualDexTheme.Spacing.compact)
                })
            }
            liveBattleContainer.addView(rowLayout, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = context.dp(DualDexTheme.Spacing.compact)
            })
        }

        damageCaveatView = createCaveatView()
        liveBattleContainer.addView(damageCaveatView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = context.dp(DualDexTheme.Spacing.compact)
        })

        moveDetailsPanel = TextView(context).apply {
            setTextColor(DualDexTheme.Color.textPrimary)
            textSize = DualDexTheme.Type.meta
            background = DualDexComponents.surface(context)
            setPadding(
                context.dp(DualDexTheme.Spacing.standard),
                context.dp(DualDexTheme.Spacing.compact),
                context.dp(DualDexTheme.Spacing.standard),
                context.dp(DualDexTheme.Spacing.compact)
            )
            visibility = View.GONE
            isClickable = true
            // Named by its own text, which is the content the user opened it for.
            isFocusable = true
            isFocusableInTouchMode = false
            AccessibilityHelpers.ensureMinTouchTarget(this)
            DualDexComponents.applyFocusRing(this)
            setOnClickListener { stepBack() }
        }
        liveBattleContainer.addView(moveDetailsPanel, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = context.dp(DualDexTheme.Spacing.compact)
        })

        // Vanilla Gen III Touch Battle quick action buttons (Bag / Run), shown only for verified vanilla singles
        bagActionButton = DualDexComponents.secondaryButton(context, "Bag") {
            val scope = viewScope ?: return@secondaryButton
            if (!viewModel.isVanillaTouchBattleActive()) {
                val reason = if (!viewModel.coreCoordinator.raHardcorePolicy.mayUseInteractiveBattleControls) {
                    "Blocked by RetroAchievements Hardcore mode"
                } else {
                    "Touch battle controls disabled in Settings"
                }
                showFeedback("Refused: $reason")
                return@secondaryButton
            }
            showFeedback("Opening Bag...", progress = true)
            scope.launch {
                showTouchBattleOutcome(viewModel.openVanillaBag(), "Opened Bag")
            }
        }
        runActionButton = DualDexComponents.secondaryButton(context, "Run") {
            val scope = viewScope ?: return@secondaryButton
            if (!viewModel.isVanillaTouchBattleActive()) {
                val reason = if (!viewModel.coreCoordinator.raHardcorePolicy.mayUseInteractiveBattleControls) {
                    "Blocked by RetroAchievements Hardcore mode"
                } else {
                    "Touch battle controls disabled in Settings"
                }
                showFeedback("Refused: $reason")
                return@secondaryButton
            }
            showFeedback("Attempting to run...", progress = true)
            scope.launch {
                val (outcome, acceptedMessage) = viewModel.executeVanillaRun()
                if (outcome == TouchBattleOutcome.Accepted && acceptedMessage != null) {
                    showFeedback(acceptedMessage)
                } else {
                    showTouchBattleOutcome(outcome, "Sent Run input")
                }
            }
        }
        vanillaActionRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            visibility = View.GONE
            addView(bagActionButton, LayoutParams(0, context.dp(DualDexTheme.Spacing.touchTarget), 1f).apply {
                marginEnd = context.dp(DualDexTheme.Spacing.compact)
            })
            addView(runActionButton, LayoutParams(0, context.dp(DualDexTheme.Spacing.touchTarget), 1f))
        }
        liveBattleContainer.addView(vanillaActionRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = context.dp(DualDexTheme.Spacing.compact)
        })

        // Inline collapsible Best Switch Advisor Section (pre-allocated rows for zero 10 Hz churn)
        switchAdvisorSection = LinearLayout(context).apply {
            orientation = VERTICAL
            visibility = View.GONE
        }
        switchAdvisorHeaderRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = context.dp(DualDexTheme.Spacing.touchTarget)
            setPadding(
                context.dp(DualDexTheme.Spacing.tight),
                context.dp(DualDexTheme.Spacing.tight),
                context.dp(DualDexTheme.Spacing.tight),
                context.dp(DualDexTheme.Spacing.tight)
            )
            background = DualDexComponents.controlBackground(context, DualDexButtonStyle.GHOST, selected = false)
            isClickable = true
            isFocusable = true
            isFocusableInTouchMode = false
        }
        switchAdvisorHeaderRow.addView(
            DualDexComponents.sectionTitle(context, "Best Switch"),
            LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        )
        switchAdvisorHeaderBadge = TextView(context).apply {
            textSize = DualDexTheme.Type.compact
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            isSingleLine = true
            setPadding(context.dp(6), context.dp(2), context.dp(6), context.dp(2))
            visibility = View.GONE
        }
        switchAdvisorHeaderRow.addView(
            switchAdvisorHeaderBadge,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginEnd = context.dp(DualDexTheme.Spacing.compact)
            }
        )
        switchAdvisorToggleView = TextView(context).apply {
            text = "Hide ▴"
            setTextColor(DualDexTheme.Color.textSecondary)
            textSize = DualDexTheme.Type.compact
            typeface = Typeface.DEFAULT_BOLD
            isSingleLine = true
        }
        switchAdvisorHeaderRow.addView(switchAdvisorToggleView)
        switchAdvisorHeaderRow.contentDescription = "Best Switch, expanded. Tap to collapse"
        switchAdvisorSection.addView(switchAdvisorHeaderRow)

        switchAdvisorCard = LinearLayout(context).apply {
            orientation = VERTICAL
            background = DualDexComponents.surface(context)
            setPadding(
                context.dp(DualDexTheme.Spacing.standard),
                context.dp(DualDexTheme.Spacing.tight),
                context.dp(DualDexTheme.Spacing.standard),
                context.dp(DualDexTheme.Spacing.tight)
            )
        }
        switchAdvisorHeaderRow.setOnClickListener {
            isSwitchAdvisorExpanded = !isSwitchAdvisorExpanded
            switchAdvisorToggleView.text = if (isSwitchAdvisorExpanded) "Hide ▴" else "Show ▾"
            switchAdvisorCard.visibility = if (isSwitchAdvisorExpanded) View.VISIBLE else View.GONE
            switchAdvisorHeaderRow.contentDescription = if (isSwitchAdvisorExpanded) {
                "Best Switch, expanded. Tap to collapse"
            } else {
                "Best Switch, collapsed. Tap to expand"
            }
        }
        for (i in 0 until MAX_SWITCH_RECOMMENDATIONS) {
            val holder = createSwitchAdvisorRowHolder()
            holder.root.visibility = View.GONE
            holder.divider.visibility = View.GONE
            switchAdvisorRowHolders += holder
            switchAdvisorCard.addView(holder.root)
            switchAdvisorCard.addView(holder.divider, LayoutParams(LayoutParams.MATCH_PARENT, context.dp(1)))
        }
        switchAdvisorCaveatView = createCaveatView()
        switchAdvisorCard.addView(switchAdvisorCaveatView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        switchAdvisorSection.addView(switchAdvisorCard, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dp(DualDexTheme.Spacing.tight)
        })
        liveBattleContainer.addView(switchAdvisorSection, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dp(DualDexTheme.Spacing.compact)
            bottomMargin = context.dp(DualDexTheme.Spacing.compact)
        })

        // Collapsed by default: KO plan, switch-in danger, and team types
        tacticsPanel = BattleTacticsPanelView(context, ::updateTactics)
        liveBattleContainer.addView(tacticsPanel, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = context.dp(DualDexTheme.Spacing.compact)
        })

        // Party Switching Section
        liveBattleContainer.addView(DualDexComponents.sectionTitle(context, "Party"), LayoutParams(
            LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = context.dp(DualDexTheme.Spacing.standard)
            bottomMargin = context.dp(DualDexTheme.Spacing.compact)
        })

        partyRowsContainer = LinearLayout(context).apply {
            orientation = VERTICAL
            background = DualDexComponents.surface(context)
            setPadding(
                context.dp(DualDexTheme.Spacing.standard),
                context.dp(DualDexTheme.Spacing.tight),
                context.dp(DualDexTheme.Spacing.standard),
                context.dp(DualDexTheme.Spacing.tight)
            )
        }
        liveBattleContainer.addView(partyRowsContainer)

        contentArea.addView(battleScrollView)

        // 2. Mode: TYPE_MATCHUPS
        typeMatchupsView = TypeChartScreenView(context, viewModel).apply {
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        }
        contentArea.addView(typeMatchupsView)

        // 3. Mode: DETAILS
        detailsScrollView = ScrollView(context).apply {
            isVerticalScrollBarEnabled = true
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        }
        detailsModeContainer = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(
                context.dp(DualDexTheme.Spacing.section),
                context.dp(DualDexTheme.Spacing.compact),
                context.dp(DualDexTheme.Spacing.section),
                context.dp(DualDexTheme.Spacing.major)
            )
        }
        detailsScrollView.addView(detailsModeContainer)

        buildDetailsSection(detailsModeContainer)
        contentArea.addView(detailsScrollView)

        addView(contentArea)
        refreshUI()
    }

    /** Density of the hosting shell; move tiles only shrink in COMPACT on a short viewport. */
    fun setChromeDensity(density: ChromeDensity) {
        if (density == chromeDensity) return
        chromeDensity = density
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val density = resources.displayMetrics.density
        val widthDp = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) 0f
        else MeasureSpec.getSize(widthMeasureSpec) / density
        val heightDp = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) 0f
        else MeasureSpec.getSize(heightMeasureSpec) / density

        val compactTiles = BattleConsoleResponsivePolicy.useCompactMoveTiles(chromeDensity, heightDp)
        if (compactTiles != compactMoveTiles) {
            compactMoveTiles = compactTiles
            val minHeight = context.dp(BattleConsoleResponsivePolicy.moveTileMinHeightDp(chromeDensity, heightDp))
            val vertical = context.dp(BattleConsoleResponsivePolicy.moveTileVerticalPaddingDp(chromeDensity, heightDp))
            moveHolders.forEach { holder ->
                holder.root.minimumHeight = minHeight
                holder.root.setPadding(holder.root.paddingLeft, vertical, holder.root.paddingRight, vertical)
            }
        }
        val narrow = BattleConsoleResponsivePolicy.shouldUseCompactChipLayout(widthDp)
        if (narrow != narrowChips) {
            narrowChips = narrow
            foeTeamRow.equalWidthSingleRow = !narrow
        }
        // An UNSPECIFIED (0 dp) probe keeps the stacked rows instead of rebuilding them twice.
        if (widthDp > 0f) {
            val stackBadges = SecondaryScreensPassBResponsivePolicy.shouldStackBattleRowBadges(
                widthDp, resources.configuration.fontScale
            )
            if (stackBadges != stackedRowBadges) {
                stackedRowBadges = stackBadges
                partyRowHolders.forEach { applyPartyRowStacking(it, stackBadges) }
                switchAdvisorRowHolders.forEach { applySwitchAdvisorRowStacking(it, stackBadges) }
            }
        }
        // Before the children are measured, so this pass already uses the adapted tiles and chips.
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    fun selectMode(mode: BattleMode) {
        activeMode = mode
        if (moveDetails.paneChanged(mode)) moveDetailsPanel.visibility = View.GONE
        modeSegmentedControl.setSelectedIndex(mode.ordinal)
        battleScrollView.visibility = if (mode == BattleMode.BATTLE) View.VISIBLE else View.GONE
        typeMatchupsView.visibility = if (mode == BattleMode.TYPE_MATCHUPS) View.VISIBLE else View.GONE
        detailsScrollView.visibility = if (mode == BattleMode.DETAILS) View.VISIBLE else View.GONE

        if (mode == BattleMode.TYPE_MATCHUPS) {
            val defender = viewModel.enemyParty.value.getOrNull(viewModel.activeEnemyMemberIndex.value)
            val profile = viewModel.activeProfile.value
            if (defender != null && !defender.isEmpty && defender.isValid) {
                val (t1, t2) = MoveEffectiveness.defenderTypesOf(defender, profile, viewModel.activeGameDataPack)
                if (t1 != null) {
                    typeMatchupsView.setTypes(t1, t2)
                }
            }
            typeMatchupsView.updateMatchupDisplay()
        } else if (mode == BattleMode.DETAILS) {
            updateDetailsMode()
        }
    }

    private fun buildMatchupSection(container: LinearLayout) {
        val matchupSurface = LinearLayout(context).apply {
            orientation = VERTICAL
            background = DualDexComponents.surface(context, elevated = true)
            setPadding(
                context.dp(DualDexTheme.Spacing.standard),
                context.dp(DualDexTheme.Spacing.standard),
                context.dp(DualDexTheme.Spacing.standard),
                context.dp(DualDexTheme.Spacing.standard)
            )
        }

        val combatantsRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.TOP
        }

        playerCombatantHolder = createCombatantHolder("Player")
        enemyCombatantHolder = createCombatantHolder("Opponent")

        combatantsRow.addView(playerCombatantHolder.root, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))

        // Center VS Divider
        val vsCol = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            setPadding(context.dp(DualDexTheme.Spacing.tight), context.dp(DualDexTheme.Spacing.section), context.dp(DualDexTheme.Spacing.tight), 0)
        }
        vsCol.addView(TextView(context).apply {
            text = "vs"
            setTextColor(DualDexTheme.Color.textSecondary)
            textSize = DualDexTheme.Type.compact
            typeface = Typeface.DEFAULT_BOLD
        })
        combatantsRow.addView(vsCol)

        combatantsRow.addView(enemyCombatantHolder.root, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        matchupSurface.addView(combatantsRow)

        // Divider
        matchupSurface.addView(DualDexComponents.divider(context), LayoutParams(LayoutParams.MATCH_PARENT, context.dp(1)).apply {
            topMargin = context.dp(DualDexTheme.Spacing.standard)
            bottomMargin = context.dp(DualDexTheme.Spacing.compact)
        })

        // Speed comparison row
        speedBannerView = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        speedBannerTitle = TextView(context).apply {
            setTextColor(DualDexTheme.Color.textPrimary)
            textSize = DualDexTheme.Type.meta
            typeface = Typeface.DEFAULT_BOLD
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        }
        speedBannerDetail = TextView(context).apply {
            setTextColor(DualDexTheme.Color.textSecondary)
            textSize = DualDexTheme.Type.compact
            gravity = Gravity.END
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        }
        speedBannerView.addView(speedBannerTitle, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        speedBannerView.addView(speedBannerDetail)
        matchupSurface.addView(speedBannerView)

        container.addView(matchupSurface, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = context.dp(DualDexTheme.Spacing.section)
        })
    }

    private fun createCombatantHolder(role: String): CombatantHolder {
        val root = LinearLayout(context).apply {
            orientation = VERTICAL
        }

        val roleLabel = TextView(context).apply {
            text = role
            setTextColor(DualDexTheme.Color.textSecondary)
            textSize = DualDexTheme.Type.compact
            typeface = Typeface.DEFAULT_BOLD
        }
        root.addView(roleLabel)

        val nameRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, context.dp(2), 0, context.dp(2))
        }
        val nameView = TextView(context).apply {
            setTextColor(DualDexTheme.Color.textPrimary)
            textSize = DualDexTheme.Type.body
            typeface = Typeface.DEFAULT_BOLD
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        }
        val levelView = TextView(context).apply {
            setTextColor(DualDexTheme.Color.accent)
            textSize = DualDexTheme.Type.compact
            typeface = Typeface.DEFAULT_BOLD
            setPadding(context.dp(DualDexTheme.Spacing.tight), 0, 0, 0)
        }
        nameRow.addView(nameView, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        nameRow.addView(levelView)
        root.addView(nameRow)

        // Each combatant column is under 150 dp on a 320 dp rail, so type and stage chips wrap.
        val chipGap = context.dp(DualDexTheme.Spacing.tight)
        val typesRow = ChipFlowLayout(context, hGap = chipGap, vGap = chipGap).apply {
            setPadding(0, 0, 0, context.dp(DualDexTheme.Spacing.tight))
        }
        root.addView(typesRow)

        val hpBar = DualDexComponents.createHpBar(context)
        root.addView(hpBar, LayoutParams(LayoutParams.MATCH_PARENT, context.dp(6)))

        val hpRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, context.dp(2), 0, 0)
        }
        val hpTextView = TextView(context).apply {
            // The bar beside it speaks the same value in full words.
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setTextColor(DualDexTheme.Color.textSecondary)
            textSize = DualDexTheme.Type.compact
        }
        val statusBadge = TextView(context).apply {
            textSize = DualDexTheme.Type.compact
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(context.dp(4), context.dp(1), context.dp(4), context.dp(1))
            visibility = View.GONE
        }
        hpRow.addView(hpTextView, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        hpRow.addView(statusBadge)
        root.addView(hpRow)

        val statChipsRow = ChipFlowLayout(context, hGap = chipGap, vGap = chipGap).apply {
            setPadding(0, context.dp(DualDexTheme.Spacing.tight), 0, 0)
        }
        root.addView(statChipsRow)

        return CombatantHolder(root, roleLabel, nameView, levelView, typesRow, hpBar, hpTextView, statusBadge, statChipsRow)
    }

    private fun createMoveTileHolder(): MoveTileHolder {
        val root = LinearLayout(context).apply {
            orientation = VERTICAL
            minimumHeight = context.dp(BattleConsoleResponsivePolicy.MOVE_TILE_MIN_HEIGHT_DP)
            setPadding(
                context.dp(DualDexTheme.Spacing.compact),
                context.dp(DualDexTheme.Spacing.compact),
                context.dp(DualDexTheme.Spacing.compact),
                context.dp(DualDexTheme.Spacing.compact)
            )
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        }

        val placeholderView = TextView(context).apply {
            text = "—"
            setTextColor(DualDexTheme.Color.textDisabled)
            textSize = DualDexTheme.Type.body
            gravity = Gravity.CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            visibility = View.GONE
        }
        root.addView(placeholderView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        val content = LinearLayout(context).apply {
            orientation = VERTICAL
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        root.addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        val nameView = TextView(context).apply {
            setTextColor(DualDexTheme.Color.textPrimary)
            textSize = DualDexTheme.Type.body
            typeface = Typeface.DEFAULT_BOLD
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        }
        content.addView(nameView)

        // Type badge | PP
        val typeRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, context.dp(DualDexTheme.Spacing.tight), 0, 0)
        }
        val typeBadgeContainer = LinearLayout(context).apply { orientation = HORIZONTAL }
        typeRow.addView(typeBadgeContainer, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        val ppView = TextView(context).apply {
            setTextColor(DualDexTheme.Color.textPrimary)
            textSize = DualDexTheme.Type.compact
            typeface = DualDexTheme.Type.device
        }
        typeRow.addView(ppView)
        content.addView(typeRow)

        // Damage % | Effectiveness
        val infoRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, context.dp(DualDexTheme.Spacing.tight), 0, 0)
        }
        val damageView = TextView(context).apply {
            setTextColor(DualDexTheme.Color.textPrimary)
            textSize = DualDexTheme.Type.compact
            typeface = Typeface.DEFAULT_BOLD
            isSingleLine = true
            setPadding(0, 0, context.dp(DualDexTheme.Spacing.tight), 0)
        }
        infoRow.addView(damageView)
        val effectivenessView = TextView(context).apply {
            textSize = DualDexTheme.Type.compact
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.END
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        }
        infoRow.addView(effectivenessView, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        content.addView(infoRow)

        DualDexComponents.applyFocusRing(root)
        return MoveTileHolder(root, content, placeholderView, nameView, typeBadgeContainer, ppView, damageView, effectivenessView)
    }

    /** Type-tinted tile like the DS move buttons; greyed when the move has no PP left. */
    private fun moveTileBackground(type: PokemonType?, outOfPp: Boolean): StateListDrawable {
        val radius = DualDexTheme.Radius.control
        if (outOfPp || type == null) {
            val fill = DualDexTheme.Color.surfaceDisabled
            return StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_pressed), DualDexComponents.roundedDrawable(context, DualDexTheme.Color.surfacePressed, radius, DualDexTheme.Color.border))
                addState(intArrayOf(), DualDexComponents.roundedDrawable(context, fill, radius, DualDexTheme.Color.border))
            }
        }
        val typeColor = type.colorHex.toInt()
        val surface = DualDexTheme.Color.elevatedSurface
        val normal = ColorUtils.blendARGB(surface, typeColor, 0.30f)
        val pressed = ColorUtils.blendARGB(surface, typeColor, 0.55f)
        val stroke = DualDexTheme.Control.focusStroke
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), DualDexComponents.roundedDrawable(context, pressed, radius, typeColor, stroke))
            addState(intArrayOf(android.R.attr.state_focused), DualDexComponents.roundedDrawable(context, normal, radius, DualDexTheme.Color.focusRing, stroke))
            addState(intArrayOf(), DualDexComponents.roundedDrawable(context, normal, radius, typeColor, stroke))
        }
    }

    private fun moveDetailsText(pres: MovePresentation, defender: ParsedPokemon?): String = listOf(
        pres.name,
        "Type: ${pres.typeName.ifBlank { "—" }} · ${pres.category?.displayName ?: "—"}",
        "Power: ${pres.powerDisplay} · Accuracy: ${pres.accuracyDisplay} · PP: ${pres.ppDisplay}",
        "Effectiveness: ${pres.effectiveness}",
        "Damage: ${MoveTileModels.fullDamageText(pres, defender?.maxHp)}",
        pres.damageCaveat.orEmpty(),
        pres.description,
        "Tap to close"
    ).filter { it.isNotBlank() }.joinToString("\n")

    private fun createCaveatView() = TextView(context).apply {
        setTextColor(DualDexTheme.Color.warning)
        textSize = DualDexTheme.Type.compact
        visibility = View.GONE
    }

    private fun showCaveat(view: TextView, caveat: String?) {
        view.text = caveat?.let { "Estimates: $it" }.orEmpty()
        view.visibility = if (caveat == null) View.GONE else View.VISIBLE
    }

    private fun createPartyRowHolder(): PartyMemberRowHolder {
        val root = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = context.dp(DualDexTheme.Spacing.touchTarget)
            setPadding(0, context.dp(DualDexTheme.Spacing.tight), 0, context.dp(DualDexTheme.Spacing.tight))
        }

        val infoCol = LinearLayout(context).apply {
            orientation = VERTICAL
        }

        val titleRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val nameView = TextView(context).apply {
            setTextColor(DualDexTheme.Color.textPrimary)
            textSize = DualDexTheme.Type.body
            typeface = Typeface.DEFAULT_BOLD
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        }
        val levelView = TextView(context).apply {
            setTextColor(DualDexTheme.Color.textSecondary)
            textSize = DualDexTheme.Type.compact
            isSingleLine = true
            setPadding(context.dp(DualDexTheme.Spacing.compact), 0, 0, 0)
        }
        val statusBadge = TextView(context).apply {
            textSize = DualDexTheme.Type.compact
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            isSingleLine = true
            setPadding(context.dp(4), context.dp(1), context.dp(4), context.dp(1))
            visibility = View.GONE
        }
        // The row wraps its content and only the name carries weight, so a long name gives up
        // exactly the overflow (and ellipsizes) while the level and status keep their full width.
        titleRow.addView(nameView, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, 1f))
        titleRow.addView(levelView)
        infoCol.addView(titleRow, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))

        val hpRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, context.dp(2), 0, 0)
        }
        val hpBar = DualDexComponents.createHpBar(context)
        hpRow.addView(hpBar, LayoutParams(context.dp(80), context.dp(4)))

        val hpTextView = TextView(context).apply {
            // The bar beside it speaks the same value in full words.
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setTextColor(DualDexTheme.Color.textSecondary)
            textSize = DualDexTheme.Type.compact
            setPadding(context.dp(DualDexTheme.Spacing.compact), 0, 0, 0)
        }
        hpRow.addView(hpTextView.apply { isSingleLine = true })
        infoCol.addView(hpRow)

        root.addView(infoCol, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))

        val actionWidget = TextView(context).apply {
            textSize = DualDexTheme.Type.compact
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            minWidth = context.dp(72)
            minimumHeight = context.dp(DualDexTheme.Spacing.touchTarget)
            setPadding(context.dp(DualDexTheme.Spacing.compact), context.dp(4), context.dp(DualDexTheme.Spacing.compact), context.dp(4))
            background = DualDexComponents.controlBackground(context, DualDexButtonStyle.SECONDARY, selected = false)
        }
        root.addView(actionWidget)

        val divider = DualDexComponents.divider(context)

        return PartyMemberRowHolder(
            root, nameView, levelView, hpBar, hpTextView, statusBadge, actionWidget, divider,
            titleRow = titleRow,
            infoCol = infoCol
        ).also { applyPartyRowStacking(it, stackedRowBadges) }
    }

    /** Status badge beside the level, or on its own line under the HP row on narrow rails. */
    private fun applyPartyRowStacking(holder: PartyMemberRowHolder, stacked: Boolean) {
        val badge = holder.statusBadge
        val target = if (stacked) holder.infoCol else holder.titleRow
        if (badge.parent === target) return
        (badge.parent as? ViewGroup)?.removeView(badge)
        target.addView(badge, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            if (stacked) {
                topMargin = context.dp(2)
            } else {
                marginStart = context.dp(DualDexTheme.Spacing.compact)
            }
        })
    }

    /** Reason tag beside the name, or on its own line under it on narrow rails. */
    private fun applySwitchAdvisorRowStacking(holder: SwitchAdvisorRowHolder, stacked: Boolean) {
        val reason = holder.reasonView
        val target = if (stacked) holder.root else holder.topRow
        if (reason.parent !== target) {
            val gap = context.dp(DualDexTheme.Spacing.compact)
            (reason.parent as? ViewGroup)?.removeView(reason)
            if (stacked) {
                reason.setPadding(0, context.dp(DualDexTheme.Spacing.tight), 0, 0)
                target.addView(reason, 1, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            } else {
                reason.setPadding(gap, 0, gap, 0)
                target.addView(reason, 2, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
            }
            // Stacked, the name sits directly beside the confidence badge and needs its own gap.
            holder.nameView.setPadding(0, 0, if (stacked) gap else 0, 0)
        }
        holder.offenseView.setSingleLine(!stacked)
        holder.offenseView.maxLines = SecondaryScreensPassBResponsivePolicy.switchOffenseMaxLines(stacked)
    }

    private fun createSwitchAdvisorRowHolder(): SwitchAdvisorRowHolder {
        val root = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(0, context.dp(DualDexTheme.Spacing.compact), 0, context.dp(DualDexTheme.Spacing.compact))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        }

        val topRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        val rankView = TextView(context).apply {
            textSize = DualDexTheme.Type.compact
            typeface = DualDexTheme.Type.device
            setPadding(0, 0, context.dp(DualDexTheme.Spacing.compact), 0)
        }
        val nameView = TextView(context).apply {
            setTextColor(DualDexTheme.Color.textPrimary)
            textSize = DualDexTheme.Type.body
            typeface = Typeface.DEFAULT_BOLD
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        }
        val reasonView = TextView(context).apply {
            textSize = DualDexTheme.Type.compact
            typeface = Typeface.DEFAULT_BOLD
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            // The row's own description already reads the reason out.
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val confidenceBadge = TextView(context).apply {
            textSize = DualDexTheme.Type.micro
            typeface = DualDexTheme.Type.device
            gravity = Gravity.CENTER
            isSingleLine = true
            setPadding(context.dp(5), context.dp(2), context.dp(5), context.dp(2))
        }
        topRow.addView(rankView)
        topRow.addView(nameView, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        topRow.addView(confidenceBadge)
        root.addView(topRow)

        val detailRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, context.dp(DualDexTheme.Spacing.tight), 0, 0)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        val offenseView = TextView(context).apply {
            setTextColor(DualDexTheme.Color.textSecondary)
            textSize = DualDexTheme.Type.compact
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        }
        val defenseBadge = TextView(context).apply {
            textSize = DualDexTheme.Type.compact
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            isSingleLine = true
            setPadding(context.dp(6), context.dp(1), context.dp(6), context.dp(1))
        }
        detailRow.addView(offenseView, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        detailRow.addView(defenseBadge, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            marginStart = context.dp(DualDexTheme.Spacing.compact)
        })
        root.addView(detailRow)

        val divider = DualDexComponents.divider(context)
        return SwitchAdvisorRowHolder(
            root = root,
            rankView = rankView,
            nameView = nameView,
            reasonView = reasonView,
            confidenceBadge = confidenceBadge,
            offenseView = offenseView,
            defenseBadge = defenseBadge,
            divider = divider,
            topRow = topRow
        ).also { applySwitchAdvisorRowStacking(it, stackedRowBadges) }
    }

    private fun buildDetailsSection(container: LinearLayout) {
        // Stat Stages Table
        container.addView(DualDexComponents.sectionTitle(context, "Stat Stages (-6 .. +6)"), LayoutParams(
            LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = context.dp(DualDexTheme.Spacing.compact) })

        val statTable = LinearLayout(context).apply {
            orientation = VERTICAL
            background = DualDexComponents.surface(context)
            setPadding(
                context.dp(DualDexTheme.Spacing.standard),
                context.dp(DualDexTheme.Spacing.compact),
                context.dp(DualDexTheme.Spacing.standard),
                context.dp(DualDexTheme.Spacing.compact)
            )
        }

        val tableHeader = LinearLayout(context).apply {
            orientation = HORIZONTAL
            setPadding(0, 0, 0, context.dp(DualDexTheme.Spacing.compact))
        }
        tableHeader.addView(createTableCell("Stat", isHeader = true), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        tableHeader.addView(createTableCell("Player", isHeader = true), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1.2f))
        tableHeader.addView(createTableCell("Opponent", isHeader = true), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1.2f))
        statTable.addView(tableHeader)

        statStageRows.clear()
        StatStages.rowNames(generation = 3).forEach { name ->
            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL
                setPadding(0, context.dp(2), 0, context.dp(2))
            }
            val nameCell = createTableCell(name.orEmpty())
            val playerCell = createTableCell("0 (1.00×)")
            val enemyCell = createTableCell("0 (1.00×)")
            row.addView(nameCell, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            row.addView(playerCell, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1.2f))
            row.addView(enemyCell, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1.2f))
            statTable.addView(row)
            statStageRows += StatStageRowHolder(nameCell, playerCell, enemyCell)
        }
        container.addView(statTable, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = context.dp(DualDexTheme.Spacing.section)
        })

        // Gen 1/2 training values; hidden for every other game
        trainingRows = LinearLayout(context).apply {
            orientation = VERTICAL
            background = DualDexComponents.surface(context)
            setPadding(
                context.dp(DualDexTheme.Spacing.standard),
                context.dp(DualDexTheme.Spacing.compact),
                context.dp(DualDexTheme.Spacing.standard),
                context.dp(DualDexTheme.Spacing.compact)
            )
        }
        trainingSection = LinearLayout(context).apply {
            orientation = VERTICAL
            visibility = View.GONE
            addView(DualDexComponents.sectionTitle(context, "DVs & Stat Exp"), LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = context.dp(DualDexTheme.Spacing.compact) })
            addView(trainingRows, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        container.addView(trainingSection, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = context.dp(DualDexTheme.Spacing.section)
        })

        // Field Conditions
        container.addView(DualDexComponents.sectionTitle(context, "Field & Diagnostics"), LayoutParams(
            LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = context.dp(DualDexTheme.Spacing.compact) })

        fieldStatusContainer = LinearLayout(context).apply {
            orientation = VERTICAL
            background = DualDexComponents.surface(context)
            setPadding(
                context.dp(DualDexTheme.Spacing.standard),
                context.dp(DualDexTheme.Spacing.standard),
                context.dp(DualDexTheme.Spacing.standard),
                context.dp(DualDexTheme.Spacing.standard)
            )
        }
        container.addView(fieldStatusContainer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = context.dp(DualDexTheme.Spacing.section)
        })

        // Detailed Move Calculation Formulas
        container.addView(DualDexComponents.sectionTitle(context, "Move Calculations"), LayoutParams(
            LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = context.dp(DualDexTheme.Spacing.compact) })

        moveDetailsContainer = LinearLayout(context).apply {
            orientation = VERTICAL
        }
        container.addView(moveDetailsContainer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = context.dp(DualDexTheme.Spacing.section)
        })

        // Manual Calculator route button
        container.addView(DualDexComponents.secondaryButton(context, "Open Manual Calculator") {
            onOpenCalculatorRequested?.invoke()
        }, LayoutParams(LayoutParams.MATCH_PARENT, context.dp(DualDexTheme.Spacing.touchTarget)))
    }

    private fun createTableCell(text: String, isHeader: Boolean = false): TextView {
        return TextView(context).apply {
            this.text = text
            setTextColor(if (isHeader) DualDexTheme.Color.accent else DualDexTheme.Color.textPrimary)
            textSize = if (isHeader) DualDexTheme.Type.compact else DualDexTheme.Type.meta
            if (isHeader) typeface = Typeface.DEFAULT_BOLD
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        scopeController.onAttach { scope ->
            scope.launch { viewModel.selectedMemberIndex.collectLatest { refreshUI() } }
            scope.launch { viewModel.hnsBattlers.collectLatest { refreshUI() } }
            scope.launch { viewModel.gen12Battle.collectLatest { refreshUI() } }
            scope.launch { viewModel.selectedHnsEnemyBattler.collectLatest { refreshUI() } }
            scope.launch { viewModel.playerParty.collectLatest { refreshUI() } }
            scope.launch { viewModel.enemyParty.collectLatest { refreshUI() } }
            scope.launch { viewModel.isInBattle.collectLatest { refreshUI() } }
            scope.launch { viewModel.activePlayerBattlerIndex.collectLatest { refreshUI() } }
            scope.launch { viewModel.activeEnemyMemberIndex.collectLatest { refreshUI() } }
            scope.launch { viewModel.activeProfile.collectLatest { refreshUI() } }
            scope.launch { viewModel.runtimeRomTrust.collectLatest { refreshUI() } }
            scope.launch { viewModel.playerStatStages.collectLatest { refreshUI() } }
            scope.launch { viewModel.enemyStatStages.collectLatest { refreshUI() } }
            scope.launch { viewModel.challengeSettings.collectLatest { refreshUI() } }
            scope.launch { viewModel.playerBattlerState.collectLatest { refreshUI() } }
            scope.launch { viewModel.enemyBattlerState.collectLatest { refreshUI() } }
            scope.launch { viewModel.livePlayerBattler.collectLatest { refreshUI() } }
            scope.launch { viewModel.battleUiSnapshot.collectLatest { refreshUI() } }
            scope.launch { viewModel.foeIntel.collectLatest { refreshUI() } }
            scope.launch { viewModel.isInteractiveBattleControlsEnabled.collectLatest { refreshUI() } }
            scope.launch { viewModel.coreCoordinator.raHardcoreChanges.collectLatest { refreshUI() } }
            scope.launch { viewModel.isMoveTileDamageShown.collectLatest { refreshUI() } }
            scope.launch { viewModel.isMoveTileEffectivenessShown.collectLatest { refreshUI() } }
        }
        refreshUI()
    }

    private fun showTouchBattleOutcome(outcome: TouchBattleOutcome, successMessage: String) {
        when (outcome) {
            TouchBattleOutcome.Accepted -> showFeedback(successMessage)
            is TouchBattleOutcome.Refused -> showFeedback("Refused: ${outcome.reason}")
            is TouchBattleOutcome.Aborted -> showFeedback("Aborted: ${outcome.reason}")
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        scopeController.onDetach {
            movePresenter.cancel()
            switchAdvisorPresenter.cancel()
            switchInDangerPresenter.cancel()
            revealedFoeMoves.invalidateActiveBaseline()
            actionFeedbackResetJob?.cancel()
            actionFeedbackResetJob = null
            hideFeedback() // Its timer is gone, so it would still be there on the next visit.
        }
    }

    /** isShown, not visibility: the panel stays VISIBLE inside a hidden pane or an ended battle. */
    override val hasBackStep: Boolean get() = moveDetails.hasBackStep(moveDetailsPanel.isShown)

    /** Closes the move details and returns to the tile they belong to. */
    override fun stepBack() {
        val origin = moveDetails.close()?.let(moveHolders::getOrNull)
        moveDetailsPanel.visibility = View.GONE
        origin?.root?.requestFocus()
    }

    /** [progress] marks text the outcome will replace; everything else must be heard in full. */
    private fun showFeedback(msg: String, progress: Boolean = false, durationMs: Long = 2500L) {
        actionFeedbackMessage = msg
        actionFeedbackText.visibility = View.VISIBLE
        actionFeedback.set(msg, important = !progress)

        actionFeedbackResetJob?.cancel()
        actionFeedbackResetJob = viewScope?.launch {
            delay(durationMs)
            hideFeedback()
        }
    }

    private fun showReadOnlyNotice(msg: String) {
        readOnlyNoticeView.visibility = View.VISIBLE
        readOnlyNotice.set(msg)
    }

    private fun hideReadOnlyNotice() {
        readOnlyNotice.clear()
        readOnlyNoticeView.visibility = View.GONE
    }

    private fun hideFeedback() {
        actionFeedbackMessage = null
        actionFeedback.clear()
        actionFeedbackText.visibility = View.GONE
    }

    fun refreshUI() {
        val party = viewModel.playerParty.value
        val enemies = viewModel.enemyParty.value
        val inBattle = viewModel.isInBattle.value
        val chosenDoublesEnemy = viewModel.selectedHnsEnemyObservation()
        val activePlayerIdx = if (viewModel.hnsBattlers.value.isNotEmpty())
            viewModel.selectedMemberIndex.value else viewModel.activePlayerBattlerIndex.value
        val activeEnemyIdx = chosenDoublesEnemy?.state?.partySlot ?: viewModel.activeEnemyMemberIndex.value
        val targetsKey = viewModel.hnsBattlers.value.flatMap { listOf(it.state.battlerIndex ?: -1,
            it.state.speciesId ?: -1,it.state.partySlot ?: -1) } +
            listOf(viewModel.selectedMemberIndex.value,viewModel.selectedHnsEnemyBattler.value ?: -1)
        if (targetsKey != doublesTargetsKey) {
            doublesTargetsKey = targetsKey
            doublesTargetSelector.removeAllViews()
            viewModel.hnsBattlers.value.forEach { o ->
                val index = o.state.battlerIndex ?: return@forEach
                val record = o.state.doubles?.battlers?.getOrNull(index) ?: return@forEach
                if (!o.state.doubles.alive(index)) return@forEach
                val player = record.position and 1 == 0
                doublesTargetSelector.addView(DualDexComponents.secondaryButton(context,
                    "${if (player) "Attacker" else "Target"}: ${com.dualdex.pokemon.SpeciesDatabase.get(record.species).name}") {
                    if (player) viewModel.selectMember(record.partySlot) else viewModel.selectHnsEnemyBattler(index)
                })
            }
        }
        doublesTargetSelector.visibility = if (doublesTargetSelector.childCount == 0) View.GONE else View.VISIBLE
        val enemyResolution = viewModel.activeEnemyResolution.value
        val profile = viewModel.activeProfile.value
        val runtimeTrust = viewModel.runtimeRomTrust.value
        val playerStages = viewModel.playerStatStages.value
        val enemyStages = viewModel.enemyStatStages.value
        val challengeSettings = viewModel.challengeSettings.value
        val playerBattlerState = viewModel.selectedHnsPlayerObservation(activePlayerIdx) ?: viewModel.playerBattlerState.value
        val enemyBattlerState = chosenDoublesEnemy ?: viewModel.enemyBattlerState.value
        val uiSnap = viewModel.battleUiSnapshot.value

        // A Game Boy party record holds unmodified stats; the battle struct holds the real ones.
        val gen12Battle = viewModel.gen12Battle.value
        val attacker: ParsedPokemon? = if (inBattle) {
            (gen12Battle?.player ?: party.getOrNull(activePlayerIdx))?.takeIf { !it.isEmpty && it.isValid }
        } else {
            null
        }
        val defender: ParsedPokemon? = if (inBattle &&
            (enemyResolution.hasResolvedSlot || chosenDoublesEnemy != null)
        ) {
            gen12Battle?.enemy ?: enemies.getOrNull(activeEnemyIdx)
        } else {
            null
        }

        val hnsCalculationContext = BattleHnsCalculationContext(
            playerParty = party.toList(),
            activePlayerSlot = activePlayerIdx,
            activeEnemySlot = activeEnemyIdx.takeIf { enemyResolution.hasResolvedSlot || chosenDoublesEnemy != null },
            challengeSettings = challengeSettings,
            playerBattlerState = playerBattlerState,
            enemyBattlerState = enemyBattlerState,
            activeBattle = inBattle,
            coverageSession = com.dualdex.coverage.HnsCoverage.sessionToken(),
            livePlayerMoves = PartyMovePp.observedMoves(viewModel.livePlayerBattler.value, activePlayerIdx)
        )

        // Cache-aware move presentation calculation
        ensureMovePresentations(
            attacker, defender, profile, runtimeTrust, playerStages, enemyStages, hnsCalculationContext, gen12Battle
        )

        // Observed even while the Tactics section is closed, or earlier reveals would be missed.
        if (inBattle) {
            // Only the one resolved active foe can visibly use a move; doubles are not tracked.
            val activeSlot = activeEnemyIdx.takeIf { enemyResolution.hasResolvedSlot && viewModel.hnsBattlers.value.isEmpty() }
            // A one-off refresh while detached is not continuous observation and must not set a baseline.
            if (viewScope != null) {
                revealedFoeMoves.observe(viewModel.battleSessionId, activeSlot, activeSlot?.let(enemies::getOrNull))
            }
        } else revealedFoeMoves.reset()
        if (!inBattle) foeTeamTracker.reset()
        if (moveDetails.battleChanged(inBattle)) moveDetailsPanel.visibility = View.GONE
        if (!inBattle || attacker == null) {
            tacticsFoe = null
            switchInDangerPresenter.cancel()
            switchAdvisorPresenter.clear()
            lastRenderedSwitchRecommendations = null
            switchAdvisorSection.visibility = View.GONE
            val (title, detail) = if (runtimeTrust.hasActiveRom && !runtimeTrust.mayReadLiveMemory) {
                RomCompatibilityMessages.badge(runtimeTrust.status) to RomCompatibilityMessages.detail(runtimeTrust.status)
            } else {
                "No battle in progress" to "Matchup, moves, and damage predictions will appear when a battle starts."
            }
            emptyStateTitleView.text = title
            emptyStateDetailView.text = detail
            emptyStateContainer.visibility = View.VISIBLE
            liveBattleContainer.visibility = View.GONE
        } else {
            emptyStateContainer.visibility = View.GONE
            liveBattleContainer.visibility = View.VISIBLE

            // Update Matchup
            val attackerSummary = ParticipantSummaryBuilder.build(attacker, activePlayerIdx, profile, playerStages, runtimeTrust, viewModel.activeGameDataPack)
            bindCombatant(playerCombatantHolder, attackerSummary, attacker)

            if (defender != null) {
                val opponentSummary = ParticipantSummaryBuilder.build(defender, activeEnemyIdx, profile, enemyStages, runtimeTrust, viewModel.activeGameDataPack)
                bindCombatant(enemyCombatantHolder, opponentSummary, defender)
            } else {
                val emptyOpponent = BattleParticipantSummary.UNVERIFIED
                bindCombatant(enemyCombatantHolder, emptyOpponent, null)
            }

            // Speed comparison
            if (defender != null) {
                val speedComp = SpeedComparison.ofBattlers(
                    attacker, playerStages, defender, enemyStages, viewModel.activeGameDataPack
                )
                speedBannerTitle.text = speedComp.orderLabel
                speedBannerTitle.setTextColor(when {
                    speedComp.playerMovesFirst == true -> DualDexTheme.Color.success
                    speedComp.playerMovesFirst == false -> DualDexTheme.Color.warning
                    else -> DualDexTheme.Color.accent
                })
                speedBannerDetail.text = "Eff Spe: ${speedComp.playerEffectiveSpeed ?: "?"} vs ${speedComp.enemyEffectiveSpeed ?: "?"}"
                speedBannerView.visibility = View.VISIBLE
            } else {
                speedBannerView.visibility = View.GONE
            }

            // Read-only warning, plus the honest degradation notice when no single opponent can
            // be named. The opponent slot is only honoured when the native resolution says SLOT,
            // so a doubles battle or an unresolved transition can never show the wrong enemy.
            val hardcoreBlocked = !viewModel.coreCoordinator.raHardcorePolicy.mayUseInteractiveBattleControls
            val vanillaSupported = viewModel.isVanillaTouchBattleSupported()

            val opponentNotice = when {
                enemyResolution.state == com.dualdex.battle.ActiveEnemyState.AMBIGUOUS ->
                    "${enemyResolution.state.displayName}: ${enemyResolution.state.detail}"
                defender == null -> "Opponent not identified: ${enemyResolution.state.detail}"
                else -> null
            }
            when {
                vanillaSupported -> when {
                    hardcoreBlocked -> {
                        showReadOnlyNotice("Read-only: touch battle controls are disabled in RetroAchievements Hardcore mode.")
                    }
                    !viewModel.isInteractiveBattleControlsEnabled.value -> {
                        showReadOnlyNotice("Read-only: touch battle controls are disabled in Settings.")
                    }
                    uiSnap.playerBattlerCount != 1 -> {
                        showReadOnlyNotice("Read-only: touch battle controls require a verified singles battle.")
                    }
                    uiSnap.state != BattleUiState.COMMAND_MENU && uiSnap.state != BattleUiState.MOVE_MENU -> {
                        showReadOnlyNotice("Read-only: waiting for battle command or move menu.")
                    }
                    opponentNotice != null -> {
                        showReadOnlyNotice(opponentNotice)
                    }
                    else -> hideReadOnlyNotice()
                }
                hardcoreBlocked && BattleInteractionPolicy.isInteractiveVerified(profile, runtimeTrust) -> {
                    showReadOnlyNotice("Read-only: interactive battle controls are disabled in RetroAchievements Hardcore mode.")
                }
                !uiSnap.inputSafe -> {
                    showReadOnlyNotice(uiSnap.readOnlyReason ?: "Read-only: interactive battle controls are unavailable.")
                }
                opponentNotice != null -> {
                    showReadOnlyNotice(opponentNotice)
                }
                else -> hideReadOnlyNotice()
            }

            if (vanillaSupported) {
                val availability = viewModel.currentVanillaTouchActionAvailability()
                vanillaActionRow.visibility = View.VISIBLE

                bagActionButton.isEnabled = availability.canOpenBag
                bagActionButton.isClickable = availability.canOpenBag
                bagActionButton.isFocusable = availability.canOpenBag
                bagActionButton.alpha = if (availability.canOpenBag) 1.0f else 0.55f
                bagActionButton.contentDescription = if (availability.canOpenBag) {
                    "Bag, open battle bag menu"
                } else {
                    "Bag, unavailable"
                }

                runActionButton.isEnabled = availability.canRun
                runActionButton.isClickable = availability.canRun
                runActionButton.isFocusable = availability.canRun
                runActionButton.alpha = if (availability.canRun) 1.0f else 0.55f
                runActionButton.contentDescription = if (availability.canRun) {
                    "Run, attempt to flee wild battle"
                } else {
                    "Run, unavailable"
                }
            } else {
                vanillaActionRow.visibility = View.GONE
                bagActionButton.isEnabled = false
                bagActionButton.isClickable = false
                bagActionButton.isFocusable = false
                runActionButton.isEnabled = false
                runActionButton.isClickable = false
                runActionButton.isFocusable = false
            }

            bindFoeTeam(
                enemies,
                activeEnemyIdx.takeIf { enemyResolution.hasResolvedSlot || chosenDoublesEnemy != null }
            )

            bindFoeIntel(viewModel.foeIntel.value[activeEnemyIdx]?.takeIf { defender != null }, profile)

            // Update Move Cards
            bindMoves(defender, uiSnap)

            // Update inline Best Switch Advisor (active single battle with resolved opponent)
            val isDoubles = viewModel.hnsBattlers.value.isNotEmpty() ||
                enemyResolution.state == ActiveEnemyState.AMBIGUOUS ||
                enemyResolution.opponentBattlers > 1 ||
                playerBattlerState?.state?.battlersCount == 4 ||
                enemyBattlerState?.state?.battlersCount == 4 ||
                uiSnap.playerBattlerCount == 2
            val singleBattleOpponent = defender?.takeIf { !isDoubles && enemyResolution.hasResolvedSlot }
            ensureSwitchRecommendations(
                party = party,
                activePlayerIdx = activePlayerIdx,
                opponent = singleBattleOpponent,
                activeEnemyIdx = activeEnemyIdx.takeIf { !isDoubles && enemyResolution.hasResolvedSlot },
                profile = profile,
                runtimeTrust = runtimeTrust,
                enemyStages = enemyStages,
                challengeSettings = challengeSettings,
                playerBattlerState = playerBattlerState,
                enemyBattlerState = enemyBattlerState,
                inBattle = inBattle,
                gen12Battle = gen12Battle
            )

            tacticsFoe = singleBattleOpponent?.let { activeEnemyIdx to it }
            updateTactics()

            // Update Party Rows
            bindParty(party, activePlayerIdx, inBattle, uiSnap)
        }

        if (activeMode == BattleMode.DETAILS) {
            updateDetailsMode()
        }
    }

    // ponytail: nextSlot is always null until a profile has a runtime-verified
    // gBattleStruct->monToSwitchIntoId address; pass it here once the native read exists.
    private fun bindFoeTeam(enemies: List<ParsedPokemon?>, activeSlot: Int?) {
        val slots = foeTeamTracker.build(enemies, activeSlot, nextSlot = null, battleSession = viewModel.battleSessionId)
        foeTeamRow.visibility = if (slots.isEmpty()) View.GONE else View.VISIBLE
        while (foeTeamRow.childCount < slots.size) {
            foeTeamRow.addView(TextView(context).apply {
                textSize = DualDexTheme.Type.compact
                gravity = Gravity.CENTER
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
                setPadding(context.dp(DualDexTheme.Spacing.tight), context.dp(DualDexTheme.Spacing.tight),
                    context.dp(DualDexTheme.Spacing.tight), context.dp(DualDexTheme.Spacing.tight))
            })
        }
        for (i in 0 until foeTeamRow.childCount) {
            val cell = foeTeamRow.getChildAt(i) as TextView
            val foe = slots.getOrNull(i)
            cell.visibility = if (foe == null) View.GONE else View.VISIBLE
            if (foe == null) continue
            val name = foe.name(viewModel.activeGameDataPack)
            cell.text = when {
                name == null -> "\u25D3" // Poke Ball: not yet seen
                foe.next -> "Next: $name"
                else -> name
            }
            cell.contentDescription = "Foe ${foe.slot + 1}: " + when {
                name == null -> "not yet seen"
                foe.fainted -> "$name, fainted"
                foe.active -> "$name, active"
                foe.next -> "$name, sent out next"
                else -> name
            }
            cell.setTextColor(when {
                foe.fainted -> DualDexTheme.Color.textSecondary
                foe.active -> DualDexTheme.Color.accent
                foe.next -> DualDexTheme.Color.warning
                else -> DualDexTheme.Color.textPrimary
            })
            cell.paintFlags = if (foe.fainted) cell.paintFlags or android.graphics.Paint.STRIKE_THRU_TEXT_FLAG
                else cell.paintFlags and android.graphics.Paint.STRIKE_THRU_TEXT_FLAG.inv()
            cell.background = if (foe.active) DualDexComponents.roundedDrawable(
                context, DualDexTheme.Color.surfaceSelected, DualDexTheme.Radius.control) else null
        }
    }

    /** Only what the foe has shown so far; [FoeIntel] never holds anything else. */
    private fun bindFoeIntel(intel: FoeIntel?, profile: RomHackProfile) {
        foeIntelRow.visibility = if (intel == null) View.GONE else View.VISIBLE
        if (intel == null) return
        val pack = viewModel.activeGameDataPack
        val item = intel.item?.let {
            val name = BattleCalcHandoff.itemName(profile, it.itemId) ?: "Item #${it.itemId}"
            if (it.held) "Item: $name" else "Item: $name (gone)"
        }
        val ability = intel.abilityId?.let {
            "Ability: ${BattleCalcHandoff.abilityName(profile, it) ?: "#$it"}"
        }
        val labels = listOfNotNull(intel.seenMovesLabel { pack.resolveMove(it).name }, item, ability)
        while (foeIntelRow.childCount < labels.size) {
            foeIntelRow.addView(TextView(context).apply {
                textSize = DualDexTheme.Type.compact
                setTextColor(DualDexTheme.Color.textPrimary)
                background = DualDexComponents.roundedDrawable(
                    context, DualDexTheme.Color.elevatedSurface, DualDexTheme.Radius.pill, DualDexTheme.Color.border
                )
                setPadding(context.dp(DualDexTheme.Spacing.compact), context.dp(DualDexTheme.Spacing.tight),
                    context.dp(DualDexTheme.Spacing.compact), context.dp(DualDexTheme.Spacing.tight))
            })
        }
        for (i in 0 until foeIntelRow.childCount) {
            val pill = foeIntelRow.getChildAt(i) as TextView
            val label = labels.getOrNull(i)
            pill.visibility = if (label == null) View.GONE else View.VISIBLE
            if (label == null || pill.text.toString() == label) continue
            pill.text = label
            pill.contentDescription = "Foe ${label.replace("?", "not seen")}"
        }
    }

    private fun bindCombatant(holder: CombatantHolder, summary: BattleParticipantSummary, mon: ParsedPokemon?) {
        holder.nameView.text = summary.displayName
        holder.levelView.text = if (summary.level > 0) "Lv. ${summary.level}" else ""

        // Types
        holder.typesRow.removeAllViews()
        summary.typeNames.forEach { typeName ->
            val type = PokemonType.fromString(typeName)
            if (type != null) {
                holder.typesRow.addView(DualDexComponents.typeBadge(context, type))
            }
        }

        DualDexComponents.updateHpBar(holder.hpBar, summary.currentHp, summary.maxHp)
        holder.hpTextView.text = SemanticBadges.hpText(summary.currentHp, summary.maxHp)

        // Status condition
        val statusCondition = StatusConditionDecoder.decode(mon?.statusCondition ?: 0L)
        if (statusCondition != StatusCondition.HEALTHY && statusCondition != StatusCondition.UNKNOWN) {
            holder.statusBadge.text = statusCondition.displayName
            holder.statusBadge.contentDescription = "Status: ${statusCondition.displayName}"
            val isSevere = statusCondition == StatusCondition.BAD_POISON || statusCondition == StatusCondition.FREEZE
            val color = if (isSevere) DualDexTheme.Color.danger else DualDexTheme.Color.warning
            holder.statusBadge.setTextColor(color)
            holder.statusBadge.background = DualDexComponents.roundedDrawable(context, DualDexTheme.Color.surfaceDisabled, DualDexTheme.Radius.pill, color)
            holder.statusBadge.visibility = View.VISIBLE
        } else {
            holder.statusBadge.visibility = View.GONE
        }

        // Active stat stages chips (e.g. +1 Atk, -1 Def)
        holder.statChipsRow.removeAllViews()
        // An absent participant has no stages to be unknown about; a present one with unread stages shows "?".
        val chips = summary.statStages?.activeStageChips(viewModel.activeGameDataPack.generation)
            ?: if (summary.isEmpty) emptyList() else listOf("Stages" to null)
        chips.forEach { (stat, stage) ->
            val sign = StatStages.formatStage(stage)
            val color = when {
                stage == null -> DualDexTheme.Color.textSecondary
                stage > 0 -> DualDexTheme.Color.success
                else -> DualDexTheme.Color.danger
            }
            holder.statChipsRow.addView(TextView(context).apply {
                text = "$sign $stat"
                setTextColor(color)
                textSize = DualDexTheme.Type.compact
                typeface = Typeface.DEFAULT_BOLD
                setPadding(context.dp(4), context.dp(1), context.dp(4), context.dp(1))
                background = DualDexComponents.roundedDrawable(context, DualDexTheme.Color.surfaceDisabled, DualDexTheme.Radius.control, color)
            })
        }
    }

    /** [lastCachedMoves] as the player may see them: hidden foe items and abilities are never named. */
    private fun shownMoves(): List<MovePresentation?> {
        val intel = targetFoeIntel()
        return lastCachedMoves.map { it?.spoilerSafe(intel) }
    }

    private fun targetFoeIntel(): FoeIntel? {
        val foeSlot = viewModel.selectedHnsEnemyObservation()?.state?.partySlot ?: viewModel.activeEnemyMemberIndex.value
        return viewModel.foeIntel.value[foeSlot]
    }

    private fun bindMoves(defender: ParsedPokemon?, uiSnap: BattleUiSnapshot) {
        val hnsSelectable = uiSnap.inputSafe && uiSnap.capabilities.selectMove
        val availability = viewModel.currentVanillaTouchActionAvailability()
        val showDamage = viewModel.isMoveTileDamageShown.value
        val showEffectiveness = viewModel.isMoveTileEffectivenessShown.value
        val defenderMaxHp = defender?.maxHp?.takeIf { it > 0 }
        val moves = shownMoves()

        for (i in 0 until 4) {
            val holder = moveHolders[i]
            val pres = moves.getOrNull(i)?.takeIf { it.moveId > 0 }
            val canSelectMove = hnsSelectable || availability.canSelectMove(i)

            if (pres == null) {
                // Keep the 2×2 shape for Pokémon that know fewer than four moves.
                holder.content.visibility = View.GONE
                holder.placeholderView.visibility = View.VISIBLE
                if (holder.styleKey != PLACEHOLDER_STYLE_KEY) {
                    holder.styleKey = PLACEHOLDER_STYLE_KEY
                    holder.root.background = DualDexComponents.roundedDrawable(
                        context, DualDexTheme.Color.surfaceDisabled, DualDexTheme.Radius.control, DualDexTheme.Color.border
                    )
                }
                holder.root.contentDescription = null
                holder.root.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                holder.root.setOnClickListener(null)
                holder.root.setOnLongClickListener(null)
                holder.root.isClickable = false
                holder.root.isLongClickable = false
                holder.root.isFocusable = false
                continue
            }

            val tile = MoveTileModels.from(pres, defenderMaxHp, showDamage, showEffectiveness, canSelectMove)
            val type = PokemonType.fromString(tile.typeName)

            holder.placeholderView.visibility = View.GONE
            holder.content.visibility = View.VISIBLE
            holder.root.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            holder.root.contentDescription = tile.contentDescription

            val styleKey = "${type?.name}:${tile.outOfPp}"
            if (holder.styleKey != styleKey) {
                holder.styleKey = styleKey
                holder.root.background = moveTileBackground(type, tile.outOfPp)
            }
            if (holder.badgeType != type) {
                holder.badgeType = type
                holder.typeBadgeContainer.removeAllViews()
                if (type != null) holder.typeBadgeContainer.addView(DualDexComponents.typeBadge(context, type))
            }

            val textColor = if (tile.outOfPp) DualDexTheme.Color.textDisabled else DualDexTheme.Color.textPrimary
            holder.nameView.text = tile.name
            holder.nameView.setTextColor(textColor)
            holder.ppView.text = tile.ppText
            holder.ppView.setTextColor(if (tile.outOfPp) DualDexTheme.Color.danger else textColor)

            holder.damageView.text = tile.damageText.orEmpty()
            holder.damageView.setTextColor(textColor)
            holder.damageView.visibility = if (tile.damageText != null) View.VISIBLE else View.GONE
            holder.effectivenessView.text = tile.effectivenessText.orEmpty()
            holder.effectivenessView.setTextColor(when (tile.effectivenessTone) {
                EffectivenessTone.STRONG -> DualDexTheme.Color.success
                EffectivenessTone.WEAK -> DualDexTheme.Color.warning
                EffectivenessTone.NONE -> DualDexTheme.Color.danger
                else -> DualDexTheme.Color.textSecondary
            })
            holder.effectivenessView.visibility = if (tile.effectivenessText != null) View.VISIBLE else View.GONE
            (holder.effectivenessView.parent as View).visibility =
                if (tile.damageText != null || tile.effectivenessText != null) View.VISIBLE else View.GONE

            holder.root.setOnLongClickListener {
                moveDetails.toggle(i)
                bindMoves(defender, viewModel.battleUiSnapshot.value)
                true
            }

            if (tile.selectable) {
                holder.root.isFocusable = true
                holder.root.setOnClickListener {
                    val scope = viewScope ?: return@setOnClickListener
                    if (hnsSelectable) {
                        val currentUi = viewModel.battleUiSnapshot.value
                        if (!currentUi.inputSafe) {
                            showFeedback("Selection unavailable: ${currentUi.readOnlyReason ?: "Read-only"}")
                            return@setOnClickListener
                        }
                        showFeedback("Selecting ${pres.name}...", progress = true)
                        scope.launch {
                            when (val result = viewModel.battleInputAdapter.executeSelectMove(i, currentUi)) {
                                com.dualdex.battle.BattleInputResult.Success -> Unit
                                com.dualdex.battle.BattleInputResult.MoveRefused -> showFeedback("The game refused that move — dismiss its message")
                                com.dualdex.battle.BattleInputResult.ConfirmNotRegistered -> showFeedback("The game didn't register the selection — tap again")
                                com.dualdex.battle.BattleInputResult.TargetSelectionRequired -> showFeedback("Choose a target in the game")
                                is com.dualdex.battle.BattleInputResult.Cancelled -> showFeedback(result.reason)
                                else -> showFeedback("Move selection aborted")
                            }
                        }
                    } else {
                        if (!viewModel.isVanillaTouchBattleActive()) {
                            showFeedback("Selection unavailable: touch controls disabled")
                            return@setOnClickListener
                        }
                        showFeedback("Selecting ${pres.name}...", progress = true)
                        scope.launch {
                            showTouchBattleOutcome(viewModel.selectVanillaMove(i), "Selected ${pres.name}")
                        }
                    }
                }
            } else {
                // setOnClickListener() re-enables clickable, so clear it afterwards.
                holder.root.setOnClickListener(null)
                holder.root.isClickable = false
                // Long-press details stay available, so the controller must still reach the tile.
                holder.root.isFocusable = true
            }
        }

        showCaveat(damageCaveatView, if (showDamage) moves.firstNotNullOfOrNull { it?.damageCaveat } else null)

        val detailsPres = moveDetails.slot?.let { slot -> moves.getOrNull(slot)?.takeIf { it.moveId > 0 } }
        if (detailsPres == null) {
            // Moves are briefly empty while a recalculation runs; keep the slot open through that.
            if (moves.isNotEmpty()) moveDetails.close()
            moveDetailsPanel.visibility = View.GONE
        } else {
            moveDetailsPanel.text = moveDetailsText(detailsPres, defender)
            moveDetailsPanel.visibility = View.VISIBLE
        }
    }

    private fun bindParty(party: List<ParsedPokemon>, activeSlot: Int, inBattle: Boolean, uiSnap: BattleUiSnapshot) {
        val validMembers = party.filter { !it.isEmpty && it.isValid }

        // Ensure we have enough row holders
        while (partyRowHolders.size < validMembers.size) {
            val newHolder = createPartyRowHolder()
            partyRowHolders += newHolder
            partyRowsContainer.addView(newHolder.root)
            partyRowsContainer.addView(newHolder.divider)
        }

        // Hide extra row holders
        for (i in validMembers.size until partyRowHolders.size) {
            partyRowHolders[i].root.visibility = View.GONE
            partyRowHolders[i].divider.visibility = View.GONE
        }

        validMembers.forEachIndexed { slot, mon ->
            val holder = partyRowHolders[slot]
            holder.root.visibility = View.VISIBLE
            holder.divider.visibility = if (slot < validMembers.lastIndex) View.VISIBLE else View.GONE

            holder.nameView.text = mon.nickname.trim().ifEmpty { "Mon #${slot + 1}" }
            holder.levelView.text = "Lv. ${mon.level}"
            DualDexComponents.updateHpBar(holder.hpBar, mon.currentHp, mon.maxHp)
            holder.hpTextView.text = SemanticBadges.hpText(mon.currentHp, mon.maxHp)

            val statusCondition = StatusConditionDecoder.decode(mon.statusCondition)
            if (statusCondition != StatusCondition.HEALTHY && statusCondition != StatusCondition.UNKNOWN) {
                holder.statusBadge.text = statusCondition.displayName
            holder.statusBadge.contentDescription = "Status: ${statusCondition.displayName}"
                holder.statusBadge.setTextColor(DualDexTheme.Color.warning)
                holder.statusBadge.visibility = View.VISIBLE
            } else {
                holder.statusBadge.visibility = View.GONE
            }

            val isActive = slot == activeSlot && inBattle
            val isFainted = mon.currentHp <= 0

            when {
                isActive -> {
                    holder.actionWidget.text = "Active"
                    holder.actionWidget.contentDescription = null
                    holder.actionWidget.setTextColor(DualDexTheme.Color.accent)
                    holder.actionWidget.background = DualDexComponents.roundedDrawable(context, DualDexTheme.Color.surfaceSelected, DualDexTheme.Radius.control)
                    holder.actionWidget.isClickable = false
                    holder.actionWidget.isFocusable = false
                }
                isFainted -> {
                    holder.actionWidget.text = "Fainted"
                    holder.actionWidget.contentDescription = null
                    holder.actionWidget.setTextColor(DualDexTheme.Color.danger)
                    holder.actionWidget.background = DualDexComponents.roundedDrawable(context, DualDexTheme.Color.surfaceDisabled, DualDexTheme.Radius.control)
                    holder.actionWidget.isClickable = false
                    holder.actionWidget.isFocusable = false
                }
                inBattle && uiSnap.inputSafe && uiSnap.capabilities.switchPokemon -> {
                    holder.actionWidget.text = "Switch In"
                    holder.actionWidget.contentDescription = "Switch in ${holder.nameView.text}"
                    holder.actionWidget.setTextColor(DualDexTheme.Color.textPrimary)
                    holder.actionWidget.background = DualDexComponents.controlBackground(context, DualDexButtonStyle.SECONDARY, selected = false)
                    holder.actionWidget.isClickable = true
                    holder.actionWidget.isFocusable = true
                    holder.actionWidget.setOnClickListener {
                        val scope = viewScope ?: return@setOnClickListener
                        val currentSnap = viewModel.battleUiSnapshot.value
                        if (!currentSnap.inputSafe) {
                            showFeedback("Switch unavailable: ${currentSnap.readOnlyReason ?: "Read-only"}")
                            return@setOnClickListener
                        }
                        showFeedback("Switching to ${mon.nickname}...", progress = true)
                        scope.launch {
                            val ok = viewModel.battleInputAdapter.switchPokemon(
                                targetSlot = slot,
                                currentUi = currentSnap,
                                party = viewModel.playerParty.value,
                                activeSlot = activeSlot
                            )
                            if (!ok) {
                                showFeedback("Switch aborted (illegal or blocked)")
                            }
                        }
                    }
                }
                inBattle && viewModel.isVanillaSwitchEligible(uiSnap) -> {
                    holder.actionWidget.text = "Switch In"
                    holder.actionWidget.contentDescription = "Switch in ${holder.nameView.text}"
                    holder.actionWidget.setTextColor(DualDexTheme.Color.textPrimary)
                    holder.actionWidget.background = DualDexComponents.controlBackground(context, DualDexButtonStyle.SECONDARY, selected = false)
                    holder.actionWidget.isClickable = true
                    holder.actionWidget.isFocusable = true
                    holder.actionWidget.setOnClickListener {
                        val scope = viewScope ?: return@setOnClickListener
                        showFeedback("Switching to ${mon.nickname}...", progress = true)
                        scope.launch {
                            showTouchBattleOutcome(
                                viewModel.switchVanillaPokemon(mon.pid),
                                "Switched to ${mon.nickname}"
                            )
                        }
                    }
                }
                else -> {
                    holder.actionWidget.text = "In Party"
                    holder.actionWidget.contentDescription = null
                    holder.actionWidget.setTextColor(DualDexTheme.Color.textSecondary)
                    holder.actionWidget.background = DualDexComponents.roundedDrawable(context, DualDexTheme.Color.surfaceDisabled, DualDexTheme.Radius.control)
                    holder.actionWidget.isClickable = false
                    holder.actionWidget.isFocusable = false
                }
            }
        }
    }

    private fun updateDetailsMode() {
        val playerStages = viewModel.playerStatStages.value
        val enemyStages = viewModel.enemyStatStages.value
        val inBattle = viewModel.isInBattle.value
        val gen12Battle = viewModel.gen12Battle.value
        val attacker = gen12Battle?.player
            ?: viewModel.playerParty.value.getOrNull(viewModel.activePlayerBattlerIndex.value)
        val defender = gen12Battle?.enemy
            ?: viewModel.enemyParty.value.getOrNull(viewModel.activeEnemyMemberIndex.value)
        val profile = viewModel.activeProfile.value
        val runtimeTrust = viewModel.runtimeRomTrust.value

        val generation = viewModel.activeGameDataPack.generation

        // Update Stat Stages Table
        val stageNames = StatStages.rowNames(generation)
        val stagesList = listOf(
            playerStages?.atk to enemyStages?.atk,
            playerStages?.def to enemyStages?.def,
            playerStages?.spe to enemyStages?.spe,
            playerStages?.spa to enemyStages?.spa,
            playerStages?.spd to enemyStages?.spd,
            playerStages?.acc to enemyStages?.acc,
            playerStages?.eva to enemyStages?.eva
        )

        stagesList.forEachIndexed { i, (pStage, eStage) ->
            val holder = statStageRows[i]
            holder.statNameView.text = stageNames[i].orEmpty()
            (holder.statNameView.parent as View).visibility = if (stageNames[i] == null) View.GONE else View.VISIBLE
            val isAccEva = i >= 5
            holder.playerValueView.text = StatStages.formatStageWithMultiplier(pStage, isAccEva)
            holder.playerValueView.setTextColor(when {
                pStage == null -> DualDexTheme.Color.textSecondary
                pStage > 0 -> DualDexTheme.Color.success
                pStage < 0 -> DualDexTheme.Color.danger
                else -> DualDexTheme.Color.textPrimary
            })

            holder.enemyValueView.text = StatStages.formatStageWithMultiplier(eStage, isAccEva)
            holder.enemyValueView.setTextColor(when {
                eStage == null -> DualDexTheme.Color.textSecondary
                eStage > 0 -> DualDexTheme.Color.success
                eStage < 0 -> DualDexTheme.Color.danger
                else -> DualDexTheme.Color.textPrimary
            })
        }

        // Update DVs & Stat Exp
        val training = if (inBattle) PartySlotModel.battleTrainingRows(attacker, defender, generation) else emptyList()
        trainingSection.visibility = if (training.isEmpty()) View.GONE else View.VISIBLE
        trainingRows.removeAllViews()
        if (training.isNotEmpty()) addTrainingRow("Stat", "Player", "Opponent", isHeader = true)
        training.forEach { (stat, player, opponent) -> addTrainingRow(stat, player, opponent) }

        // Update Field Status
        fieldStatusContainer.removeAllViews()
        val fieldData = FieldStatusBuilder.build(
            inBattle = inBattle,
            attacker = attacker,
            defender = defender,
            attackerSlot = viewModel.activePlayerBattlerIndex.value,
            profile = profile,
            runtimeTrust = runtimeTrust,
            playerStages = playerStages,
            enemyStages = enemyStages,
            dataPack = viewModel.activeGameDataPack
        )

        addDetailRow(fieldStatusContainer, "Battle Status", if (inBattle) "Active Battle" else "Outside Battle")
        val weatherDisplay = if (generation == 2) "Not read; estimates assume none"
            else if (fieldData.weather == WeatherType.UNKNOWN) "Clear / Normal" else fieldData.weather.displayName
        addDetailRow(fieldStatusContainer, "Weather", weatherDisplay)
        if (generation <= 2) {
            addDetailRow(fieldStatusContainer, "Reflect / Light Screen", "Not read; estimates assume none")
        }
        addDetailRow(fieldStatusContainer, "Condition", fieldData.condition.displayName)
        if (inBattle && CalcCapabilityPolicy.isExactRuntimeVerified(profile, runtimeTrust)) {
            val fieldState = HnsFieldDiagnostics.observedFieldState(
                profile, runtimeTrust, viewModel.playerBattlerState.value, viewModel.enemyBattlerState.value
            )
            HnsFieldDiagnostics.record(fieldState)
            addDetailRow(fieldStatusContainer, "Field", HnsFieldDiagnostics.statusRow(fieldState))
        }
        addDetailRow(fieldStatusContainer, "ROM Profile", "${profile.name} (${if (profile.isVerified) "Verified" else "Unverified"})")
        addDetailRow(fieldStatusContainer, "Engine", profile.engine)
        addDetailRow(fieldStatusContainer, "Phys/Spec Split", when {
            profile.hasPhysSpecSplit -> "Enabled"
            generation <= 2 -> "By move type (Gen $generation)"
            else -> "Standard Gen 3"
        })

        // Update Detailed Move Calculations
        moveDetailsContainer.removeAllViews()
        val knownMoves = shownMoves().filterNotNull()
        if (knownMoves.isEmpty()) {
            moveDetailsContainer.addView(TextView(context).apply {
                text = "No move calculations available."
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = DualDexTheme.Type.meta
            })
        } else {
            knownMoves.forEach { pres ->
                val card = LinearLayout(context).apply {
                    orientation = VERTICAL
                    background = DualDexComponents.surface(context)
                    setPadding(
                        context.dp(DualDexTheme.Spacing.standard),
                        context.dp(DualDexTheme.Spacing.compact),
                        context.dp(DualDexTheme.Spacing.standard),
                        context.dp(DualDexTheme.Spacing.compact)
                    )
                }
                val header = LinearLayout(context).apply {
                    orientation = HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val type = PokemonType.fromString(pres.typeName)
                if (type != null) {
                    header.addView(DualDexComponents.typeBadge(context, type))
                }
                header.addView(TextView(context).apply {
                    text = "  ${pres.name}"
                    setTextColor(DualDexTheme.Color.textPrimary)
                    textSize = DualDexTheme.Type.body
                    typeface = Typeface.DEFAULT_BOLD
                }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
                header.addView(TextView(context).apply {
                    text = pres.categoryDisplay
                    setTextColor(DualDexTheme.Color.textSecondary)
                    textSize = DualDexTheme.Type.compact
                })
                card.addView(header)

                addDetailRow(card, "Power", pres.powerDisplay)
                addDetailRow(card, "Accuracy", pres.accuracyDisplay)
                addDetailRow(card, "PP", pres.ppDisplay)
                addDetailRow(card, "Type Matchup", pres.effectiveness)
                addDetailRow(card, "Damage Formula", pres.damageDisplayText)
                pres.damageCaveat?.let { addDetailRow(card, "Estimate", it) }

                moveDetailsContainer.addView(card, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = context.dp(DualDexTheme.Spacing.compact)
                })
            }
        }
    }

    private fun addTrainingRow(stat: String, player: String, opponent: String, isHeader: Boolean = false) {
        trainingRows.addView(LinearLayout(context).apply {
            orientation = HORIZONTAL
            setPadding(0, context.dp(2), 0, context.dp(2))
            addView(createTableCell(stat, isHeader), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(createTableCell(player, isHeader), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1.2f))
            addView(createTableCell(opponent, isHeader), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1.2f))
        })
    }

    private fun addDetailRow(container: LinearLayout, label: String, value: String) {
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, context.dp(2), 0, context.dp(2))
        }
        // The label keeps its width and the value wraps, so a long field or weather status can
        // never squeeze the label away or run off a narrow rail.
        row.addView(TextView(context).apply {
            text = label
            setTextColor(DualDexTheme.Color.textSecondary)
            textSize = DualDexTheme.Type.meta
        }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            marginEnd = context.dp(DualDexTheme.Spacing.compact)
        })
        row.addView(TextView(context).apply {
            text = value
            setTextColor(DualDexTheme.Color.textPrimary)
            textSize = DualDexTheme.Type.meta
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.END
        }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        container.addView(row)
    }

    private fun ensureMovePresentations(
        attacker: ParsedPokemon?,
        defender: ParsedPokemon?,
        profile: RomHackProfile,
        runtimeTrust: com.dualdex.romhack.RuntimeRomTrust,
        playerStages: StatStages?,
        enemyStages: StatStages?,
        hnsCalculationContext: BattleHnsCalculationContext,
        gen12Battle: Gen12LiveBattle?
    ) {
        if (attacker == null || attacker.isEmpty) {
            movePresenter.clear()
            return
        }

        val foeItem = targetFoeIntel()?.item
        val key = BattleMovePresentationCacheKey.from(
            attacker = attacker,
            defender = defender,
            profile = profile,
            runtimeTrust = runtimeTrust,
            playerStages = playerStages,
            enemyStages = enemyStages,
            context = hnsCalculationContext,
            gen12Battle = gen12Battle,
            foeItem = foeItem
        )
        // A new key drops the previous frame's tiles at once; refreshUI binds the empty list until
        // the background job completes.
        val dataPack = viewModel.activeGameDataPack
        movePresenter.requestUpdate(viewScope, key, compute = {
            BattlePresentationBuilder.buildMoveSlots(
                attacker = attacker,
                defender = defender,
                profile = profile,
                runtimeTrust = runtimeTrust,
                calculator = damageCalculator,
                attackerStages = playerStages,
                defenderStages = enemyStages,
                context = hnsCalculationContext,
                dataPack = dataPack,
                gen12Battle = gen12Battle,
                foeItem = foeItem
            )
        }, onResult = {
            if (activeMode == BattleMode.BATTLE) {
                bindMoves(defender, viewModel.battleUiSnapshot.value)
                updateTactics()
            } else if (activeMode == BattleMode.DETAILS) {
                updateDetailsMode()
            }
        })
    }

    /** Binds only the Tactics tab that is on screen; a collapsed section costs nothing. */
    private fun updateTactics() {
        val pack = viewModel.activeGameDataPack
        val profile = viewModel.activeProfile.value
        val settings = viewModel.challengeSettings.value
        val foe = tacticsFoe
        if (tacticsPanel.isShowing(BattleTacticsPanelView.Tab.KO_PLAN)) {
            tacticsPanel.bindKoPlan(foe?.second?.let { koPlannerInput(it, TacticsRules.of(profile, pack, settings)) })
        }
        if (tacticsPanel.isShowing(BattleTacticsPanelView.Tab.TEAM_TYPES)) {
            tacticsPanel.bindTeamTypes(TeamMatrixRequest(viewModel.playerParty.value, profile, pack, settings, healthyOnly = true))
        }
        if (!tacticsPanel.isShowing(BattleTacticsPanelView.Tab.SWITCH_INS)) return
        val scope = viewScope
        val observation = foe?.let { (slot, mon) ->
            PublicOpponentObservation.of(mon, viewModel.enemyStatStages.value, revealedFoeMoves.revealedMoves(slot))
        }
        if (observation == null || scope == null) {
            switchInDangerPresenter.cancel()
            tacticsPanel.bindSwitchIns(null, pack.generation, "Available when one active foe is identified.")
            return
        }
        switchInDangerPresenter.request(scope, SwitchInDangerInput(
            party = viewModel.playerParty.value,
            activeSlot = viewModel.activePlayerBattlerIndex.value,
            foe = observation,
            profile = profile,
            pack = pack,
            trust = viewModel.runtimeRomTrust.value,
            challengeSettings = settings,
            hazards = tacticsPanel.hazards
        ), ::bindSwitchIns)
        bindSwitchIns()
    }

    private fun bindSwitchIns() = tacticsPanel.bindSwitchIns(
        switchInDangerPresenter.report,
        viewModel.activeGameDataPack.generation,
        if (switchInDangerPresenter.isPending) "Checking switch-ins…" else "This foe's typing is unknown or randomized, so switch-ins cannot be judged."
    )

    /** Uses the same authorized rolls as the move tiles; moves without exact rolls are left out. */
    private fun koPlannerInput(foe: ParsedPokemon, rules: TacticsRules?): KoPlannerInput? {
        val types = rules?.typesOf(foe)?.ifEmpty { null } ?: return null
        val moves = shownMoves().filterNotNull().mapNotNull { move -> KoPlannerAttack.of(move, rules.pack)?.let { move to it } }
        if (moves.isEmpty()) return null
        return KoPlannerInput(
            attacks = moves.map { it.second },
            currentHp = foe.currentHp,
            maxHp = foe.maxHp,
            defenderTypes = types,
            generation = rules.chart.generation,
            rockEffectiveness = rules.chart.effectiveness(PokemonType.ROCK, types),
            visibleStatus = KoPlannerAssumptions.visibleStatus(StatusConditionDecoder.decode(foe.statusCondition)),
            rollsAreEstimated = moves.any { it.first.damageConfidence != DamageConfidence.VERIFIED }
        )
    }

    private fun ensureSwitchRecommendations(
        party: List<ParsedPokemon>,
        activePlayerIdx: Int,
        opponent: ParsedPokemon?,
        activeEnemyIdx: Int?,
        profile: RomHackProfile,
        runtimeTrust: com.dualdex.romhack.RuntimeRomTrust,
        enemyStages: StatStages?,
        challengeSettings: com.dualdex.pokemon.hns.HnsChallengeSettingsSnapshot?,
        playerBattlerState: com.dualdex.pokemon.hns.BattlerRuntimeObservation?,
        enemyBattlerState: com.dualdex.pokemon.hns.BattlerRuntimeObservation?,
        inBattle: Boolean,
        gen12Battle: Gen12LiveBattle?
    ) {
        val input = SwitchAdvisorInput(
            playerParty = party.toList(),
            activePlayerSlot = activePlayerIdx,
            opponent = opponent,
            activeEnemySlot = activeEnemyIdx,
            profile = profile,
            dataPack = viewModel.activeGameDataPack,
            runtimeTrust = runtimeTrust,
            enemyStages = enemyStages,
            challengeSettings = challengeSettings,
            playerBattlerState = playerBattlerState,
            enemyBattlerState = enemyBattlerState,
            activeBattle = inBattle,
            gen12Battle = gen12Battle
        ).withRevealedOpponent(activeEnemyIdx?.let { viewModel.foeIntel.value[it] })
        if (!inBattle || opponent == null || !input.hasHealthyBench()) {
            switchAdvisorPresenter.clear()
            bindSwitchAdvisor(emptyList())
            return
        }
        val scope = viewScope ?: run {
            switchAdvisorPresenter.clear()
            bindSwitchAdvisor(emptyList())
            return
        }
        val current = switchAdvisorPresenter.requestUpdate(scope, input) { ranked ->
            if (activeMode == BattleMode.BATTLE) {
                bindSwitchAdvisor(ranked)
            }
        }
        bindSwitchAdvisor(current)
    }

    private fun bindSwitchAdvisor(recommendations: List<SwitchRecommendation>) {
        val top = recommendations.take(MAX_SWITCH_RECOMMENDATIONS)
        if (top.isEmpty()) {
            switchAdvisorSection.visibility = View.GONE
            lastRenderedSwitchRecommendations = emptyList()
            return
        }

        switchAdvisorSection.visibility = View.VISIBLE
        switchAdvisorCard.visibility = if (isSwitchAdvisorExpanded) View.VISIBLE else View.GONE
        if (lastRenderedSwitchRecommendations == top) {
            return
        }
        lastRenderedSwitchRecommendations = top
        showCaveat(switchAdvisorCaveatView, top.firstNotNullOfOrNull { it.caveat })

        val headerTier = when {
            top.all { it.confidenceTier == SwitchConfidenceTier.VERIFIED } -> SwitchConfidenceTier.VERIFIED
            top.any { it.source == SwitchRecommendationSource.CALCULATOR } -> SwitchConfidenceTier.ESTIMATED
            else -> SwitchConfidenceTier.TYPE_FALLBACK
        }
        switchAdvisorHeaderBadge.text = headerTier.badgeLabel
        switchAdvisorHeaderBadge.visibility = View.VISIBLE
        if (lastHeaderConfidenceTier != headerTier) {
            lastHeaderConfidenceTier = headerTier
            val badgeColor = confidenceBadgeColor(headerTier)
            switchAdvisorHeaderBadge.setTextColor(badgeColor)
            switchAdvisorHeaderBadge.background = DualDexComponents.roundedDrawable(
                context, DualDexTheme.Color.surfaceDisabled, DualDexTheme.Radius.pill, badgeColor
            )
        }

        for (i in 0 until MAX_SWITCH_RECOMMENDATIONS) {
            val holder = switchAdvisorRowHolders[i]
            val rec = top.getOrNull(i)
            if (rec == null) {
                holder.root.visibility = View.GONE
                holder.divider.visibility = View.GONE
                continue
            }

            holder.root.visibility = View.VISIBLE
            holder.divider.visibility = if (i < top.lastIndex) View.VISIBLE else View.GONE

            holder.rankView.text = "#${i + 1}"
            holder.rankView.setTextColor(if (i == 0) DualDexTheme.Color.accent else DualDexTheme.Color.textSecondary)
            holder.nameView.text = rec.displayName

            holder.reasonView.text = rec.reasonTag
            holder.reasonView.setTextColor(reasonColor(rec))

            holder.confidenceBadge.text = rec.confidenceTier.badgeLabel
            if (holder.confidenceTier != rec.confidenceTier) {
                holder.confidenceTier = rec.confidenceTier
                val tierColor = confidenceBadgeColor(rec.confidenceTier)
                holder.confidenceBadge.setTextColor(tierColor)
                holder.confidenceBadge.background = DualDexComponents.roundedDrawable(
                    context, DualDexTheme.Color.surfaceDisabled, DualDexTheme.Radius.pill, tierColor
                )
            }

            holder.offenseView.text = rec.offenseSummary
            holder.defenseBadge.text = rec.defenseBadge
            if (holder.defenseTone != rec.defenseTone) {
                holder.defenseTone = rec.defenseTone
                val defColor = defenseToneColor(rec.defenseTone)
                holder.defenseBadge.setTextColor(defColor)
                holder.defenseBadge.background = DualDexComponents.roundedDrawable(
                    context, DualDexTheme.Color.surfaceDisabled, DualDexTheme.Radius.control, defColor
                )
            }

            holder.root.contentDescription =
                "Switch rank ${i + 1}: ${rec.displayName}, ${rec.reasonTag}, " +
                "offense ${rec.offenseSummary}, defense ${rec.defenseBadge}, " +
                "confidence ${rec.confidenceTier.badgeLabel}"
        }
    }

    private fun confidenceBadgeColor(tier: SwitchConfidenceTier): Int = when (tier) {
        SwitchConfidenceTier.VERIFIED -> DualDexTheme.Color.success
        SwitchConfidenceTier.ESTIMATED -> DualDexTheme.Color.accent
        SwitchConfidenceTier.TYPE_FALLBACK -> DualDexTheme.Color.textSecondary
    }

    private fun defenseToneColor(tone: SwitchDefenseTone): Int = when (tone) {
        SwitchDefenseTone.STRONG -> DualDexTheme.Color.success
        SwitchDefenseTone.NEUTRAL -> DualDexTheme.Color.textSecondary
        SwitchDefenseTone.WEAK -> DualDexTheme.Color.warning
        SwitchDefenseTone.DANGER -> DualDexTheme.Color.danger
    }

    private fun reasonColor(rec: SwitchRecommendation): Int = when {
        rec.reasonTag.contains("Risky") -> DualDexTheme.Color.warning
        rec.reasonTag.contains("OHKO") || rec.reasonTag.contains("Immune") || rec.reasonTag.contains("Resists") ->
            DualDexTheme.Color.success
        rec.reasonTag.contains("2HKO") || rec.reasonTag.contains("Safe Pivot") || rec.reasonTag.contains("SE") ->
            DualDexTheme.Color.accent
        else -> DualDexTheme.Color.textSecondary
    }

    private companion object {
        const val PLACEHOLDER_STYLE_KEY = "placeholder"
        const val MAX_SWITCH_RECOMMENDATIONS = 3
    }
}

/**
 * Left-to-right chip row that wraps onto further lines instead of clipping. With
 * [equalWidthSingleRow] the visible children share one row equally, like weighted cells.
 */
internal class ChipFlowLayout(
    context: Context,
    private val hGap: Int,
    private val vGap: Int
) : ViewGroup(context) {

    var equalWidthSingleRow = false
        set(value) {
            if (field == value) return
            field = value
            requestLayout()
        }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val widthMode = MeasureSpec.getMode(widthMeasureSpec)
        val bounded = widthMode != MeasureSpec.UNSPECIFIED
        val available = (MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight).coerceAtLeast(0)
        val unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        var contentWidth = 0
        var contentHeight = 0

        if (equalWidthSingleRow && bounded) {
            val visible = (0 until childCount).count { getChildAt(it).visibility != GONE }
            if (visible > 0) {
                val cell = ((available - hGap * (visible - 1)) / visible).coerceAtLeast(0)
                val cellSpec = MeasureSpec.makeMeasureSpec(cell, MeasureSpec.EXACTLY)
                for (i in 0 until childCount) {
                    val child = getChildAt(i)
                    if (child.visibility == GONE) continue
                    child.measure(cellSpec, unspecified)
                    contentHeight = maxOf(contentHeight, child.measuredHeight)
                }
                contentWidth = available
            }
        } else {
            val childWidthSpec = if (bounded) MeasureSpec.makeMeasureSpec(available, MeasureSpec.AT_MOST) else unspecified
            var rowWidth = 0
            var rowHeight = 0
            for (i in 0 until childCount) {
                val child = getChildAt(i)
                if (child.visibility == GONE) continue
                child.measure(childWidthSpec, unspecified)
                val needed = if (rowWidth == 0) child.measuredWidth else rowWidth + hGap + child.measuredWidth
                if (bounded && rowWidth > 0 && needed > available) {
                    contentWidth = maxOf(contentWidth, rowWidth)
                    contentHeight += rowHeight + vGap
                    rowWidth = child.measuredWidth
                    rowHeight = child.measuredHeight
                } else {
                    rowWidth = needed
                    rowHeight = maxOf(rowHeight, child.measuredHeight)
                }
            }
            contentWidth = maxOf(contentWidth, rowWidth)
            contentHeight += rowHeight
        }
        setMeasuredDimension(
            resolveSize(contentWidth + paddingLeft + paddingRight, widthMeasureSpec),
            resolveSize(contentHeight + paddingTop + paddingBottom, heightMeasureSpec)
        )
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val available = r - l - paddingLeft - paddingRight
        var x = paddingLeft
        var y = paddingTop
        var rowHeight = 0
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility == GONE) continue
            val w = child.measuredWidth
            val h = child.measuredHeight
            if (!equalWidthSingleRow && x > paddingLeft && x - paddingLeft + w > available) {
                x = paddingLeft
                y += rowHeight + vGap
                rowHeight = 0
            }
            child.layout(x, y, x + w, y + h)
            x += w + hGap
            rowHeight = maxOf(rowHeight, h)
        }
    }
}
