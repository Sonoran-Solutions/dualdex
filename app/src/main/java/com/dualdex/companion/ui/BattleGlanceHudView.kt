package com.dualdex.companion.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import com.dualdex.battle.ActiveEnemyResolution
import com.dualdex.battle.ActiveEnemyState
import com.dualdex.battle.BattleHnsCalculationContext
import com.dualdex.battle.BattleMovePresentationCacheKey
import com.dualdex.battle.BattlePresentationBuilder
import com.dualdex.battle.CachingBattleDamageCalculator
import com.dualdex.battle.EffectivenessTone
import com.dualdex.battle.FoeTeamTracker
import com.dualdex.battle.MovePresentation
import com.dualdex.battle.MoveTileModels
import com.dualdex.battle.SwitchAdvisorCacheKey
import com.dualdex.battle.SwitchAdvisorInput
import com.dualdex.battle.SwitchAdvisorPresenter
import com.dualdex.battle.SwitchDefenseTone
import com.dualdex.battle.SwitchRecommendation
import com.dualdex.companion.CompanionViewModel
import com.dualdex.nuzlocke.areaKeyOf
import com.dualdex.pokemon.MoveDatabase
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.pokemon.PokemonType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * Purpose-built single-screen glance HUD (plan §5.1 #1): a peek pill, a 1-row strip or a 2-row
 * tactical HUD over the same [BattleGlanceSnapshot]. The host picks [displayMode] from the band
 * height it solved; this view only presents, and asks the host to open the companion sheet.
 *
 * In battle the bands page between moves, switch-ins and the foe's team ([GlanceHudPane]) by swipe
 * or the pager button, and a tapped move opens its breakdown in place.
 *
 * Children are retained across polling updates and re-bound in place; they are rebuilt only when
 * the mode changes or [rebuildChrome] is called for a density / night-mode / style change.
 */
class BattleGlanceHudView(
    context: Context,
    internal val viewModel: CompanionViewModel,
    private val onExpandRequested: (openBattleTab: Boolean) -> Unit
) : FrameLayout(context) {

    var displayMode: BattleGlanceDisplayMode = BattleGlanceDisplayMode.HIDDEN
        set(value) {
            if (field == value) return
            field = value
            rebuildChrome()
        }

    private class CombatantViews(val root: LinearLayout, val title: TextView, val hpText: TextView, val hpBar: ProgressBar, val types: LinearLayout) {
        var typeKey: List<String>? = null
    }

    private class PartyCell(val label: TextView, val hpBar: ProgressBar)

    private class MoveChipViews(val root: LinearLayout, val name: TextView, val detail: TextView) {
        var styleKey: String? = null
    }

    private class BreakdownViews(val root: LinearLayout, val title: TextView, val damage: TextView, val note: TextView)

    private class SwitchRowViews(val root: LinearLayout, val title: TextView, val detail: TextView)

    // Views of the current mode; null where the mode does not have that part.
    private var pillRoot: LinearLayout? = null
    private var pillDot: View? = null
    private var pillText: TextView? = null
    private var overworldPane: LinearLayout? = null
    private var battlePane: LinearLayout? = null
    private var matchupRow: LinearLayout? = null
    private var contextLabel: TextView? = null
    private var partyRow: LinearLayout? = null
    private var partyCells: List<PartyCell> = emptyList()
    private var playerViews: CombatantViews? = null
    private var enemyViews: CombatantViews? = null
    private var speedBadge: TextView? = null
    private var topMoveView: TextView? = null
    private var moveChips: List<MoveChipViews> = emptyList()
    private var expandButton: TextView? = null
    private var pagerButton: TextView? = null
    private var moveGrid: View? = null
    private var breakdown: BreakdownViews? = null
    private var switchPanel: LinearLayout? = null
    private var switchRows: List<SwitchRowViews> = emptyList()
    private var switchNote: TextView? = null
    private var foePanel: LinearLayout? = null
    private var foeCells: List<TextView> = emptyList()
    private var foeSummary: TextView? = null

    private var pager = GlanceHudPagerState.INITIAL
    private var swipeStartX = 0f
    private var swipeStartY = 0f

    private var snapshot: BattleGlanceSnapshot = BattleGlanceHudModel.EMPTY
    private var boundSnapshot: BattleGlanceSnapshot? = null
    private var battlePulse = false
    private var narrowBand = false
    private var released = false

    private var viewScope: CoroutineScope? = null
    private var renderQueued = false
    private val renderRunnable = Runnable {
        renderQueued = false
        render()
    }

    private val damageCalculator = CachingBattleDamageCalculator()
    private var calculationJob: Job? = null
    private var cachedMoves: List<MovePresentation?> = emptyList()
    private var cachedMovesKey: BattleMovePresentationCacheKey? = null
    private var pendingMovesKey: BattleMovePresentationCacheKey? = null
    private var wasInBattle = false

    private val switchPresenter = SwitchAdvisorPresenter(calculator = damageCalculator)
    private var switchKey: SwitchAdvisorCacheKey? = null
    private var switchStatus = SwitchAdviceStatus.UNAVAILABLE
    private var switchRecommendations: List<SwitchRecommendation> = emptyList()

    // Fed only while the HUD is showing, so a foe seen entirely behind an open sheet stays hidden here.
    private val foeTracker = FoeTeamTracker()

    init {
        clipChildren = false
        clipToPadding = false
        rebuildChrome()
    }

    /** Highlights the peek pill / Battle button. Shown only while a battle is in progress. */
    fun setBattlePulse(pulsing: Boolean) {
        if (battlePulse == pulsing) return
        battlePulse = pulsing
        applyPulse()
    }

    /**
     * Rebuilds the children with fresh `dp` values and theme tokens. Keeps [displayMode], the
     * pulse, the last snapshot and the ViewModel subscription.
     */
    fun rebuildChrome() {
        if (released) return
        removeCallbacks(renderRunnable)
        renderQueued = false
        if (displayMode == BattleGlanceDisplayMode.HIDDEN || displayMode == BattleGlanceDisplayMode.FLOATING_PEEK_PILL) {
            clearMoveCalculations()
        }
        removeAllViews()
        clearViewReferences()
        visibility = if (displayMode == BattleGlanceDisplayMode.HIDDEN) View.GONE else View.VISIBLE
        when (displayMode) {
            BattleGlanceDisplayMode.HIDDEN -> Unit
            BattleGlanceDisplayMode.FLOATING_PEEK_PILL -> buildPill()
            BattleGlanceDisplayMode.COMPACT_STRIP_1ROW -> buildBand(twoRows = false)
            BattleGlanceDisplayMode.TACTICAL_HUD_2ROW -> buildBand(twoRows = true)
        }
        boundSnapshot = null
        // A mode that was hidden did not track state; catch up before the first frame.
        if (isAttachedToWindow) render() else bind()
    }

    /** Permanently stops collection and background work; the view must not be reused afterwards. */
    fun release() {
        released = true
        stopCollecting()
        clearMoveCalculations()
        damageCalculator.clear()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (released) return
        viewScope?.cancel()
        val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
        viewScope = scope
        listOf<StateFlow<*>>(
            viewModel.playerParty,
            viewModel.enemyParty,
            viewModel.isInBattle,
            viewModel.selectedMemberIndex,
            viewModel.hnsBattlers,
            viewModel.selectedHnsEnemyBattler,
            viewModel.activePlayerBattlerIndex,
            viewModel.activeEnemyMemberIndex,
            viewModel.activeEnemyResolution,
            viewModel.playerStatStages,
            viewModel.enemyStatStages,
            viewModel.activeProfile,
            viewModel.runtimeRomTrust,
            viewModel.activeRomTitle,
            viewModel.challengeSettings,
            viewModel.playerBattlerState,
            viewModel.enemyBattlerState,
            viewModel.playerLocation,
            viewModel.resolvedLocation,
            viewModel.nuzlockeState,
            viewModel.isMoveTileDamageShown,
            viewModel.isMoveTileEffectivenessShown
        ).forEach { flow ->
            scope.launch { flow.collectLatest { scheduleRender() } }
        }
        render()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        stopCollecting()
    }

    private fun stopCollecting() {
        removeCallbacks(renderRunnable)
        renderQueued = false
        calculationJob?.cancel()
        calculationJob = null
        pendingMovesKey = null
        clearSwitchAdvice()
        viewScope?.cancel()
        viewScope = null
    }

    /** Coalesces a burst of flow emissions from one poll into a single re-bind. */
    private fun scheduleRender() {
        // Hidden draws nothing, so it must not churn the main-thread queue at the 10 Hz poll rate.
        if (renderQueued || released || displayMode == BattleGlanceDisplayMode.HIDDEN) return
        renderQueued = true
        post(renderRunnable)
    }

    private fun render() {
        // Hidden: nothing to draw, and no damage calculations to run behind the user's back.
        if (displayMode == BattleGlanceDisplayMode.HIDDEN) {
            clearMoveCalculations()
            clearSwitchAdvice()
            return
        }

        // Same participant resolution as the Battle tab, so both always name the same matchup.
        val party = viewModel.playerParty.value
        val inBattle = viewModel.isInBattle.value
        val chosenDoublesEnemy = viewModel.selectedHnsEnemyObservation()
        val activePlayerIdx = if (viewModel.hnsBattlers.value.isNotEmpty()) {
            viewModel.selectedMemberIndex.value
        } else {
            viewModel.activePlayerBattlerIndex.value
        }
        val activeEnemyIdx = chosenDoublesEnemy?.state?.partySlot ?: viewModel.activeEnemyMemberIndex.value
        val enemyResolution = viewModel.activeEnemyResolution.value
        val profile = viewModel.activeProfile.value
        val dataPack = viewModel.activeGameDataPack
        val playerStages = viewModel.playerStatStages.value
        val enemyStages = viewModel.enemyStatStages.value

        val attacker = if (inBattle) party.getOrNull(activePlayerIdx)?.takeIf { !it.isEmpty && it.isValid && !it.isEgg } else null
        val defender = BattleGlanceHudModel.resolveActiveEnemy(
            isInBattle = inBattle,
            enemyParty = viewModel.enemyParty.value,
            activeEnemyIndex = activeEnemyIdx,
            resolution = enemyResolution,
            doublesTargetChosen = chosenDoublesEnemy != null
        )

        pager = pager.forBattle(inBattle, activePlayerIdx)
        val foeSlots = if (inBattle) {
            foeTracker.build(
                enemies = viewModel.enemyParty.value,
                activeSlot = activeEnemyIdx.takeIf { enemyResolution.hasResolvedSlot || chosenDoublesEnemy != null },
                nextSlot = null,
                battleSession = viewModel.battleSessionId
            )
        } else {
            foeTracker.reset()
            emptyList()
        }

        // The pill shows no moves, so it never pays for the calculator.
        val wantsMoves = displayMode == BattleGlanceDisplayMode.COMPACT_STRIP_1ROW ||
            displayMode == BattleGlanceDisplayMode.TACTICAL_HUD_2ROW
        if (wantsMoves) {
            ensureMovePresentations(
                attacker = attacker,
                defender = defender,
                context = BattleHnsCalculationContext(
                    playerParty = party.toList(),
                    activePlayerSlot = activePlayerIdx,
                    activeEnemySlot = activeEnemyIdx.takeIf { enemyResolution.hasResolvedSlot || chosenDoublesEnemy != null },
                    challengeSettings = viewModel.challengeSettings.value,
                    playerBattlerState = viewModel.selectedHnsPlayerObservation(activePlayerIdx)
                        ?: viewModel.playerBattlerState.value,
                    enemyBattlerState = chosenDoublesEnemy ?: viewModel.enemyBattlerState.value,
                    activeBattle = inBattle
                    // coverageSession stays null: the Battle tab owns H&S coverage observations,
                    // and a second view must not count the same matchup twice.
                )
            )
        } else {
            clearMoveCalculations()
        }
        // Ranked only while its page is on screen.
        if (wantsMoves && attacker != null && pager.pane == GlanceHudPane.SWITCH_ADVISOR) {
            val foe = defender.takeIf { enemyResolution.hasResolvedSlot && !isDoubles(enemyResolution) }
            ensureSwitchAdvice(
                SwitchAdvisorInput(
                    playerParty = party.toList(),
                    activePlayerSlot = activePlayerIdx,
                    opponent = foe,
                    activeEnemySlot = activeEnemyIdx.takeIf { foe != null },
                    profile = profile,
                    dataPack = dataPack,
                    runtimeTrust = viewModel.runtimeRomTrust.value,
                    enemyStages = enemyStages,
                    challengeSettings = viewModel.challengeSettings.value,
                    playerBattlerState = viewModel.playerBattlerState.value,
                    enemyBattlerState = viewModel.enemyBattlerState.value,
                    activeBattle = true
                )
            )
        } else {
            clearSwitchAdvice()
        }
        if (!inBattle && wasInBattle) damageCalculator.clear()
        wasInBattle = inBattle

        val location = viewModel.playerLocation.value?.takeIf { it.isValid }
        snapshot = BattleGlanceHudModel.buildSnapshot(
            romTitle = viewModel.activeRomTitle.value,
            isInBattle = inBattle,
            party = party,
            activePlayerIndex = activePlayerIdx,
            enemy = defender,
            playerStages = playerStages,
            enemyStages = enemyStages,
            profile = profile,
            dataPack = dataPack,
            movePresentations = if (wantsMoves) cachedMoves else emptyList(),
            routeName = viewModel.resolvedLocation.value?.name,
            areaKey = location?.let { areaKeyOf(it) },
            nuzlocke = viewModel.nuzlockeState.value,
            showDamage = viewModel.isMoveTileDamageShown.value,
            showEffectiveness = viewModel.isMoveTileEffectivenessShown.value,
            pager = pager,
            switchStatus = switchStatus,
            switchRecommendations = switchRecommendations,
            foeSlots = foeSlots
        )
        bind()
    }

    /** The Battle tab's rule: the advisor models one opponent, so any sign of a double battle withholds it. */
    private fun isDoubles(resolution: ActiveEnemyResolution): Boolean =
        viewModel.hnsBattlers.value.isNotEmpty() ||
            resolution.state == ActiveEnemyState.AMBIGUOUS ||
            resolution.opponentBattlers > 1 ||
            viewModel.playerBattlerState.value?.state?.battlersCount == 4 ||
            viewModel.enemyBattlerState.value?.state?.battlersCount == 4 ||
            viewModel.battleUiSnapshot.value.playerBattlerCount == 2

    /** Same ranking pipeline as the Battle tab; an unchanged matchup does no work. */
    private fun ensureSwitchAdvice(input: SwitchAdvisorInput) {
        val scope = viewScope
        val opponent = input.opponent
        if (scope == null || opponent == null || opponent.currentHp <= 0 || !input.hasHealthyBench()) {
            clearSwitchAdvice()
            return
        }
        val key = SwitchAdvisorCacheKey.from(input)
        if (key == switchKey) return
        // Cleared first so the presenter always answers through the callback, never from its own cache.
        clearSwitchAdvice()
        switchKey = key
        switchStatus = SwitchAdviceStatus.PENDING
        switchPresenter.requestUpdate(scope, input) { ranked ->
            if (switchKey != key) return@requestUpdate
            switchRecommendations = ranked
            switchStatus = SwitchAdviceStatus.READY
            render()
        }
    }

    private fun clearSwitchAdvice() {
        if (switchKey != null) switchPresenter.clear()
        switchKey = null
        switchStatus = SwitchAdviceStatus.UNAVAILABLE
        switchRecommendations = emptyList()
    }

    private fun updatePager(next: GlanceHudPagerState) {
        if (next == pager) return
        pager = next
        render()
    }

    /** Opens the companion exactly as this HUD's own expand control does. */
    internal fun requestExpand() = onExpandRequested(viewModel.isInBattle.value)

    /**
     * Runs the Battle tab's own move pipeline ([BattlePresentationBuilder]) off the main thread,
     * keyed by the same cache key, so the HUD never shows a range the Battle tab would not.
     */
    private fun ensureMovePresentations(
        attacker: ParsedPokemon?,
        defender: ParsedPokemon?,
        context: BattleHnsCalculationContext
    ) {
        if (attacker == null) {
            clearMoveCalculations()
            return
        }
        val profile = viewModel.activeProfile.value
        val runtimeTrust = viewModel.runtimeRomTrust.value
        val playerStages = viewModel.playerStatStages.value
        val enemyStages = viewModel.enemyStatStages.value
        val key = BattleMovePresentationCacheKey.from(
            attacker = attacker,
            defender = defender,
            profile = profile,
            runtimeTrust = runtimeTrust,
            playerStages = playerStages,
            enemyStages = enemyStages,
            context = context
        )
        if (key == cachedMovesKey) return
        if (key == pendingMovesKey && calculationJob?.isActive == true) return

        // Never leave the previous matchup's ranges on screen while the new ones are prepared.
        cachedMoves = emptyList()
        cachedMovesKey = null
        calculationJob?.cancel()
        val scope = viewScope ?: return
        pendingMovesKey = key
        val dataPack = viewModel.activeGameDataPack
        calculationJob = scope.launch {
            val presentations = withContext(Dispatchers.Default) {
                MoveTileModels.bySourceSlot(attacker.moves.asList()) { slot, moveId ->
                    BattlePresentationBuilder.build(
                        moveInfo = MoveDatabase.get(moveId, dataPack),
                        currentPp = attacker.pp.getOrNull(slot)?.takeIf { it >= 0 },
                        attacker = attacker,
                        defender = defender,
                        profile = profile,
                        runtimeTrust = runtimeTrust,
                        calculator = damageCalculator,
                        attackerStages = playerStages,
                        defenderStages = enemyStages,
                        hnsCalculationContext = context,
                        dataPack = dataPack
                    )
                }
            }
            if (pendingMovesKey != key) return@launch
            cachedMovesKey = key
            cachedMoves = presentations
            render()
        }
    }

    /** Cancels any in-flight calculation and drops results so no stale matchup is ever shown. */
    private fun clearMoveCalculations() {
        calculationJob?.cancel()
        calculationJob = null
        pendingMovesKey = null
        cachedMoves = emptyList()
        cachedMovesKey = null
    }

    // ---------------------------------------------------------------------------------------
    // Chrome
    // ---------------------------------------------------------------------------------------

    private fun clearViewReferences() {
        pillRoot = null
        pillDot = null
        pillText = null
        overworldPane = null
        battlePane = null
        matchupRow = null
        contextLabel = null
        partyRow = null
        partyCells = emptyList()
        playerViews = null
        enemyViews = null
        speedBadge = null
        topMoveView = null
        moveChips = emptyList()
        expandButton = null
        pagerButton = null
        moveGrid = null
        breakdown = null
        switchPanel = null
        switchRows = emptyList()
        switchNote = null
        foePanel = null
        foeCells = emptyList()
        foeSummary = null
    }

    private fun buildPill() {
        val dot = View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(DualDexTheme.Color.accent)
            }
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val text = label(DualDexTheme.Type.meta, DualDexTheme.Color.textPrimary, bold = true)
        val pill = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dp(DualDexTheme.Spacing.standard), 0, context.dp(DualDexTheme.Spacing.standard), 0)
            minimumWidth = context.dp(DualDexTheme.Spacing.touchTarget)
            isClickable = true
            isFocusable = true
            setOnClickListener { onExpandRequested(snapshot.isInBattle) }
            addView(dot, LinearLayout.LayoutParams(context.dp(DualDexTheme.Spacing.compact), context.dp(DualDexTheme.Spacing.compact)).apply {
                marginEnd = context.dp(DualDexTheme.Spacing.compact)
            })
            addView(text, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }
        pillRoot = pill
        pillDot = dot
        pillText = text
        addView(pill, LayoutParams(WRAP_CONTENT, context.dp(PILL_HEIGHT_DP), Gravity.CENTER))
    }

    /** The 1-row strip and the 2-row HUD share one frame: content on the left, expand button on the right. */
    private fun buildBand(twoRows: Boolean) {
        val pad = context.dp(DualDexTheme.Spacing.compact)
        // 1 row: tighter vertical padding so a 72 dp band keeps 64 dp of content at 1.3× font scale.
        val vPad = context.dp(if (twoRows) DualDexTheme.Spacing.compact else DualDexTheme.Spacing.tight)
        val gap = context.dp(DualDexTheme.Spacing.tight)

        // Overworld: route / Nuzlocke line over six party mini-bars.
        val contextText = label(DualDexTheme.Type.meta, DualDexTheme.Color.textSecondary)
        val cells = List(BattleGlanceHudModel.PARTY_SLOTS) {
            PartyCell(
                label = label(if (twoRows) DualDexTheme.Type.compact else DualDexTheme.Type.micro, DualDexTheme.Color.textPrimary, bold = true).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                },
                hpBar = DualDexComponents.createHpBar(context)
            )
        }
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            cells.forEachIndexed { index, cell ->
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                    addView(cell.label, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                    addView(cell.hpBar, LinearLayout.LayoutParams(MATCH_PARENT, context.dp(HP_BAR_HEIGHT_DP)).apply {
                        topMargin = context.dp(2)
                    })
                }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                    if (index > 0) marginStart = gap
                })
            }
        }
        val overworld = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            addView(contextText, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                topMargin = if (twoRows) context.dp(DualDexTheme.Spacing.compact) else gap
            })
        }

        // Battle: matchup row, then the top-move line (1 row) or the 2×2 move grid (2 rows).
        val player = createCombatantViews()
        val enemy = createCombatantViews()
        val badge = label(DualDexTheme.Type.micro, DualDexTheme.Color.textPrimary, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(gap, context.dp(1), gap, context.dp(1))
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val matchup = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            // Spoken once as the snapshot summary instead of as three fragments.
            isScreenReaderFocusable = true
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
            addView(player.root, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(badge, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                marginStart = gap
                marginEnd = gap
            })
            addView(enemy.root, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        }
        val battle = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            addView(matchup, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        val breakdownViews = createBreakdown(if (twoRows) 3 else 2)
        val switchPane = createSwitchPanel()
        val foePane = createFoePanel(twoRows)
        if (twoRows) {
            val chips = List(MoveTileModels.MOVE_SLOTS) { createMoveChip(it) }
            val grid = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            for (gridRow in 0 until 2) {
                grid.addView(LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    for (column in 0 until 2) {
                        addView(chips[gridRow * 2 + column].root, LinearLayout.LayoutParams(0, context.dp(MOVE_CHIP_HEIGHT_DP), 1f).apply {
                            if (column > 0) marginStart = gap
                        })
                    }
                }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = gap })
            }
            // The pages take the grid's place at its height, so paging never moves the matchup above.
            battle.addView(FrameLayout(context).apply {
                minimumHeight = context.dp(2 * MOVE_CHIP_HEIGHT_DP) + 2 * gap
                addView(grid, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                listOf(breakdownViews.root, switchPane, foePane).forEach { page ->
                    addView(page, LayoutParams(MATCH_PARENT, MATCH_PARENT).apply { topMargin = gap })
                }
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            moveChips = chips
            moveGrid = grid
        } else {
            val top = label(DualDexTheme.Type.compact, DualDexTheme.Color.textPrimary, bold = true).apply {
                // Already part of the matchup summary.
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            battle.addView(top, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = context.dp(2) })
            topMoveView = top
            listOf(breakdownViews.root, switchPane, foePane).forEach { page ->
                battle.addView(page, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            }
            // The whole strip is the target: its one-line move summary is far below 48 dp.
            val stepMove = OnClickListener { updatePager(pager.cycleMove(snapshot.moves)) }
            battle.setOnClickListener(stepMove)
            battle.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            matchup.setOnClickListener(stepMove)
        }
        breakdownViews.root.setOnClickListener {
            updatePager(
                if (twoRows) snapshot.expandedMove?.let { pager.toggleMove(it.slot) } ?: pager
                else pager.cycleMove(snapshot.moves)
            )
        }

        val button = DualDexComponents.secondaryButton(context, "") { onExpandRequested(snapshot.isInBattle) }.apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            minWidth = context.dp(DualDexTheme.Spacing.touchTarget)
            // Never let a long label starve the matchup / move grid beside it.
            maxWidth = context.dp(EXPAND_BUTTON_MAX_WIDTH_DP)
        }
        val pages = DualDexComponents.secondaryButton(context, "") { updatePager(pager.cycled()) }.apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            minWidth = context.dp(DualDexTheme.Spacing.touchTarget)
            maxWidth = context.dp(EXPAND_BUTTON_MAX_WIDTH_DP)
        }
        // Two rows stack the buttons; one row has only the height for them side by side.
        val buttons = LinearLayout(context).apply {
            orientation = if (twoRows) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            val height = context.dp(DualDexTheme.Spacing.touchTarget)
            addView(pages, LinearLayout.LayoutParams(if (twoRows) MATCH_PARENT else WRAP_CONTENT, height).apply {
                if (twoRows) bottomMargin = gap else marginEnd = gap
            })
            addView(button, LinearLayout.LayoutParams(if (twoRows) MATCH_PARENT else WRAP_CONTENT, height))
        }
        val content = FrameLayout(context).apply {
            addView(overworld, LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(battle, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = DualDexComponents.surface(context)
            setPadding(pad, vPad, pad, vPad)
            addView(content, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
            addView(buttons, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                marginStart = pad
            })
        }, LayoutParams(MATCH_PARENT, MATCH_PARENT))

        overworldPane = overworld
        battlePane = battle
        matchupRow = matchup
        contextLabel = contextText
        partyRow = row
        partyCells = cells
        playerViews = player
        enemyViews = enemy
        speedBadge = badge
        expandButton = button
        pagerButton = pages
        breakdown = breakdownViews
        switchPanel = switchPane
        foePanel = foePane
    }

    /** A page speaks as one node; its lines would only repeat the description. */
    private fun createPage(): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_VERTICAL
        isScreenReaderFocusable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        visibility = View.GONE
    }

    private fun silentLabel(sizeSp: Float, color: Int, bold: Boolean = false) = label(sizeSp, color, bold).apply {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun createBreakdown(noteLines: Int): BreakdownViews {
        val title = silentLabel(DualDexTheme.Type.meta, DualDexTheme.Color.textPrimary, bold = true)
        val damage = silentLabel(DualDexTheme.Type.meta, DualDexTheme.Color.textPrimary)
        val note = silentLabel(DualDexTheme.Type.compact, DualDexTheme.Color.textSecondary).apply { maxLines = noteLines }
        val root = createPage().apply {
            isFocusable = true
            background = DualDexComponents.roundedDrawable(
                context, DualDexTheme.Color.elevatedSurface, DualDexTheme.Radius.control, DualDexTheme.Color.accent
            )
            setPadding(context.dp(DualDexTheme.Spacing.compact), 0, context.dp(DualDexTheme.Spacing.compact), 0)
            listOf(title, damage, note).forEach { addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)) }
        }
        return BreakdownViews(root, title, damage, note)
    }

    private fun createSwitchPanel(): LinearLayout {
        val rows = List(BattleGlanceHudModel.MAX_SWITCH_ROWS) {
            val title = silentLabel(DualDexTheme.Type.compact, DualDexTheme.Color.textPrimary, bold = true)
            val detail = silentLabel(DualDexTheme.Type.compact, DualDexTheme.Color.textSecondary)
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(title, LinearLayout.LayoutParams(0, WRAP_CONTENT, 2f))
                addView(detail, LinearLayout.LayoutParams(0, WRAP_CONTENT, 3f).apply {
                    marginStart = context.dp(DualDexTheme.Spacing.tight)
                })
            }
            SwitchRowViews(row, title, detail)
        }
        val note = silentLabel(DualDexTheme.Type.meta, DualDexTheme.Color.textSecondary).apply { maxLines = 2 }
        switchRows = rows
        switchNote = note
        return createPage().apply {
            rows.forEach { addView(it.root, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)) }
            addView(note, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
    }

    private fun createFoePanel(twoRows: Boolean): LinearLayout {
        val cells = List(BattleGlanceHudModel.PARTY_SLOTS) {
            silentLabel(if (twoRows) DualDexTheme.Type.compact else DualDexTheme.Type.micro, DualDexTheme.Color.textPrimary, bold = true)
                .apply { gravity = Gravity.CENTER }
        }
        val summary = silentLabel(DualDexTheme.Type.meta, DualDexTheme.Color.textSecondary)
        foeCells = cells
        foeSummary = summary
        return createPage().apply {
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                cells.forEach { addView(it, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)) }
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(summary, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                topMargin = context.dp(DualDexTheme.Spacing.tight)
            })
        }
    }

    private fun createCombatantViews(): CombatantViews {
        val title = label(DualDexTheme.Type.compact, DualDexTheme.Color.textPrimary, bold = true)
        // HP% sits outside the ellipsized name so narrow bands never truncate it away.
        val hp = label(DualDexTheme.Type.compact, DualDexTheme.Color.textPrimary, bold = true).apply {
            ellipsize = null
        }
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(title, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(hp, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                marginStart = context.dp(DualDexTheme.Spacing.tight)
            })
        }
        val bar = DualDexComponents.createHpBar(context)
        val types = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            addView(header, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, context.dp(HP_BAR_HEIGHT_DP)).apply { topMargin = context.dp(2) })
            addView(types, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = context.dp(2) })
        }
        return CombatantViews(root, title, hp, bar, types)
    }

    private fun createMoveChip(index: Int): MoveChipViews {
        // The chip speaks its own contentDescription; its labels would only repeat it.
        val name = label(DualDexTheme.Type.compact, DualDexTheme.Color.textPrimary, bold = true).apply {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val detail = label(DualDexTheme.Type.micro, DualDexTheme.Color.textSecondary).apply {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val root = LinearLayout(context).apply {
            isScreenReaderFocusable = true
            isFocusable = true
            setOnClickListener { snapshot.moves.getOrNull(index)?.let { updatePager(pager.toggleMove(it.slot)) } }
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dp(DualDexTheme.Spacing.compact), 0, context.dp(DualDexTheme.Spacing.compact), 0)
            addView(name, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(detail, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        return MoveChipViews(root, name, detail)
    }

    private fun label(sizeSp: Float, color: Int, bold: Boolean = false): TextView = TextView(context).apply {
        textSize = sizeSp
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        includeFontPadding = false
    }

    // ---------------------------------------------------------------------------------------
    // Binding
    // ---------------------------------------------------------------------------------------

    private fun bind() {
        val snap = snapshot
        if (snap == boundSnapshot) return
        boundSnapshot = snap

        pillText?.text = snap.peekLabel
        pillRoot?.contentDescription = "${snap.spokenSummary}. Open ${if (snap.isInBattle) "Battle" else "companion"}"

        overworldPane?.visibility = if (snap.isInBattle) View.GONE else View.VISIBLE
        battlePane?.visibility = if (snap.isInBattle) View.VISIBLE else View.GONE
        expandButton?.contentDescription = if (snap.isInBattle) "Open Battle tab" else "Open companion"
        pagerButton?.visibility = if (snap.isInBattle) View.VISIBLE else View.GONE
        applyExpandLabel()

        if (snap.isInBattle) bindBattle(snap) else bindOverworld(snap)
        applyPulse()
    }

    private fun bindOverworld(snap: BattleGlanceSnapshot) {
        contextLabel?.let { view ->
            val text = listOfNotNull(snap.routeLabel, snap.nuzlockeStatusLabel).joinToString(" · ")
            view.text = when {
                text.isNotEmpty() -> text
                snap.hasRom -> snap.romTitle
                else -> "No game loaded"
            }
        }
        partyRow?.contentDescription = snap.spokenSummary
        partyCells.forEachIndexed { index, cell ->
            val slot = snap.partySlots[index]
            cell.label.text = when {
                slot.isEmpty -> "—"
                slot.statusTag != null -> slot.statusTag
                else -> slot.label
            }
            cell.label.setTextColor(
                when {
                    slot.isEmpty -> DualDexTheme.Color.textDisabled
                    slot.isFainted -> DualDexTheme.Color.danger
                    slot.statusTag != null -> DualDexTheme.Color.warning
                    slot.isLead -> DualDexTheme.Color.accent
                    else -> DualDexTheme.Color.textPrimary
                }
            )
            DualDexComponents.updateHpBar(cell.hpBar, (slot.hpFraction * HP_BAR_SCALE).toInt(), HP_BAR_SCALE)
            // Eggs have no HP: dim the bar rather than drawing an empty (fainted-looking) one.
            cell.hpBar.alpha = if (slot.isEmpty || slot.isEgg) 0.35f else 1f
        }
    }

    private fun bindBattle(snap: BattleGlanceSnapshot) {
        playerViews?.let { bindCombatant(it, snap.playerName, snap.playerLevel, snap.playerHpPct, snap.playerTypes, "You") }
        enemyViews?.let { bindCombatant(it, snap.enemyName, snap.enemyLevel, snap.enemyHpPct, snap.enemyTypes, "Foe") }
        matchupRow?.contentDescription = snap.spokenSummary

        speedBadge?.let { badge ->
            val text = BattleGlanceHudModel.speedBadge(snap.speedComparison)
            badge.visibility = if (text == null) View.GONE else View.VISIBLE
            if (text != null) {
                val color = when (snap.speedComparison) {
                    GlanceSpeedComparison.FASTER -> DualDexTheme.Color.success
                    GlanceSpeedComparison.SLOWER -> DualDexTheme.Color.warning
                    else -> DualDexTheme.Color.accent
                }
                badge.text = text
                badge.setTextColor(color)
                badge.background = DualDexComponents.roundedDrawable(
                    context, DualDexTheme.Color.surfaceDisabled, DualDexTheme.Radius.pill, color
                )
            }
        }

        topMoveView?.let { view ->
            view.text = snap.topMoveSummary ?: ""
            view.visibility = if (snap.topMoveSummary == null) View.GONE else View.VISIBLE
        }
        bindPages(snap)

        moveChips.forEachIndexed { index, chip ->
            val move = snap.moves.getOrNull(index)
            if (move == null) {
                chip.root.visibility = View.INVISIBLE
                chip.root.contentDescription = null
                chip.root.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                return@forEachIndexed
            }
            chip.root.visibility = View.VISIBLE
            chip.root.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
            chip.name.text = move.moveName
            val detail = listOfNotNull(move.effectivenessLabel, move.damageSummary).joinToString(" · ")
            chip.detail.text = detail
            chip.detail.visibility = if (detail.isEmpty()) View.GONE else View.VISIBLE
            chip.detail.setTextColor(effectivenessColor(move.effectivenessTone))
            chip.root.contentDescription = listOfNotNull(
                move.moveName,
                move.typeName.takeIf { it.isNotBlank() },
                move.effectivenessLabel,
                move.damageSummary?.replace("–", " to ")?.replace("%", " percent"),
                "strongest".takeIf { move.isBest }
            ).joinToString(", ")
            val styleKey = "${move.typeName}:${move.isBest}"
            if (chip.styleKey != styleKey) {
                chip.styleKey = styleKey
                val typeColor = PokemonType.fromString(move.typeName)?.colorHex?.toInt()
                chip.root.background = DualDexComponents.roundedDrawable(
                    context,
                    DualDexTheme.Color.elevatedSurface,
                    DualDexTheme.Radius.control,
                    if (move.isBest) DualDexTheme.Color.accent else typeColor ?: DualDexTheme.Color.border,
                    if (move.isBest) DualDexTheme.Control.focusStroke else DualDexTheme.Control.defaultStroke
                )
            }
        }
    }

    private fun effectivenessColor(tone: EffectivenessTone): Int = when (tone) {
        EffectivenessTone.STRONG -> DualDexTheme.Color.success
        EffectivenessTone.WEAK -> DualDexTheme.Color.warning
        EffectivenessTone.NONE -> DualDexTheme.Color.danger
        EffectivenessTone.NEUTRAL, EffectivenessTone.UNKNOWN -> DualDexTheme.Color.textSecondary
    }

    /** Shows one page. The strip has no room beside a page, so there the matchup gives way to it. */
    private fun bindPages(snap: BattleGlanceSnapshot) {
        val move = snap.expandedMove
        val showsMoves = snap.pane == GlanceHudPane.MOVES && move == null
        moveGrid?.visibility = if (showsMoves) View.VISIBLE else View.GONE
        if (moveGrid == null) {
            matchupRow?.visibility = if (showsMoves) View.VISIBLE else View.GONE
            if (!showsMoves) topMoveView?.visibility = View.GONE
        }

        breakdown?.let { views ->
            views.root.visibility = if (move == null) View.GONE else View.VISIBLE
            if (move != null) {
                views.title.text = listOfNotNull(
                    move.moveName, move.typeName.ifBlank { null }, move.effectivenessLabel
                ).joinToString(" · ")
                views.title.setTextColor(
                    if (move.effectivenessTone == EffectivenessTone.UNKNOWN) DualDexTheme.Color.textPrimary
                    else effectivenessColor(move.effectivenessTone)
                )
                bindOptional(views.damage, move.damageLine)
                bindOptional(views.note, move.note)
                views.root.contentDescription = move.spoken
            }
        }

        switchPanel?.let { panel ->
            panel.visibility = if (snap.pane == GlanceHudPane.SWITCH_ADVISOR) View.VISIBLE else View.GONE
            switchRows.forEachIndexed { index, views ->
                val row = snap.switchRows.getOrNull(index)
                views.root.visibility = if (row == null) View.GONE else View.VISIBLE
                if (row != null) {
                    views.title.text = "${index + 1}. ${row.name}"
                    views.detail.text = "${row.defense} · ${row.offense} · ${row.confidence}"
                    views.detail.setTextColor(
                        when (row.defenseTone) {
                            SwitchDefenseTone.STRONG -> DualDexTheme.Color.success
                            SwitchDefenseTone.NEUTRAL -> DualDexTheme.Color.textSecondary
                            SwitchDefenseTone.WEAK -> DualDexTheme.Color.warning
                            SwitchDefenseTone.DANGER -> DualDexTheme.Color.danger
                        }
                    )
                }
            }
            switchNote?.let { bindOptional(it, snap.switchNote) }
            panel.contentDescription = snap.switchNote ?: snap.switchRows.withIndex().joinToString(". ") { (index, row) ->
                "Switch ${index + 1}: ${row.name}, ${row.reason}, ${row.defense}, ${row.offense}, ${row.confidence}"
            }
        }

        foePanel?.let { panel ->
            panel.visibility = if (snap.pane == GlanceHudPane.FOE_TEAM) View.VISIBLE else View.GONE
            foeCells.forEachIndexed { index, cell ->
                val foe = snap.foeTeam.getOrNull(index)
                cell.visibility = if (foe == null) View.GONE else View.VISIBLE
                if (foe != null) {
                    cell.text = foe.name ?: "?"
                    cell.setTextColor(
                        when {
                            foe.isFainted -> DualDexTheme.Color.textDisabled
                            foe.isActive -> DualDexTheme.Color.accent
                            else -> DualDexTheme.Color.textPrimary
                        }
                    )
                    cell.paintFlags = if (foe.isFainted) cell.paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
                        else cell.paintFlags and Paint.STRIKE_THRU_TEXT_FLAG.inv()
                }
            }
            foeSummary?.text = snap.foeTeamSummary
            panel.contentDescription = (listOf(snap.foeTeamSummary) + snap.foeTeam.map { foe ->
                "Foe ${foe.slot + 1}: " + listOfNotNull(
                    foe.name ?: "not yet seen", "fainted".takeIf { foe.isFainted }, "active".takeIf { foe.isActive }
                ).joinToString(", ")
            }).joinToString(". ")
        }
    }

    private fun bindOptional(view: TextView, text: String?) {
        view.text = text.orEmpty()
        view.visibility = if (text == null) View.GONE else View.VISIBLE
    }

    private fun bindCombatant(views: CombatantViews, name: String?, level: Int, hpPct: Int, types: List<String>, role: String) {
        views.title.text = name ?: "$role: ?"
        views.hpText.text = when {
            name == null -> ""
            level > 0 -> "Lv$level $hpPct%"
            else -> "$hpPct%"
        }
        views.hpText.visibility = if (name == null) View.GONE else View.VISIBLE
        DualDexComponents.updateHpBar(views.hpBar, if (name == null) 0 else hpPct, 100)
        if (views.typeKey != types) {
            views.typeKey = types
            views.types.removeAllViews()
            types.mapNotNull { PokemonType.fromString(it) }.forEach { type ->
                views.types.addView(
                    DualDexComponents.typeBadge(context, type, DualDexTheme.Type.micro).apply {
                        includeFontPadding = false
                        setPadding(context.dp(DualDexTheme.Spacing.tight), context.dp(1), context.dp(DualDexTheme.Spacing.tight), context.dp(1))
                    },
                    LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                        marginEnd = context.dp(DualDexTheme.Spacing.tight)
                    }
                )
            }
        }
    }

    /** A narrow band (the tabletop deck's centre) keeps only the arrow; TalkBack still gets the full action. */
    private fun applyExpandLabel() {
        val button = expandButton ?: return
        val label = when {
            narrowBand -> "↗"
            snapshot.isInBattle -> "Battle ↗"
            else -> "Companion ↗"
        }
        if (button.text?.toString() != label) button.text = label

        val pages = pagerButton ?: return
        val pane = snapshot.pane
        val position = "${pane.ordinal + 1}/${GlanceHudPane.entries.size}"
        // Only the 2-row HUD stacks its buttons and so has the width for the page's name.
        val pageLabel = if (narrowBand || moveGrid == null) position else "${pane.label} $position"
        if (pages.text?.toString() != pageLabel) {
            pages.text = pageLabel
            pages.contentDescription = "Page ${pane.ordinal + 1} of ${GlanceHudPane.entries.size}: ${pane.label}. Next page"
        }
    }

    private val pagerActive get() = pagerButton != null && snapshot.isInBattle

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        if (!pagerActive) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                swipeStartX = event.x
                swipeStartY = event.y
            }
            // Take the gesture from the chip under the finger once it is clearly a sideways drag.
            MotionEvent.ACTION_MOVE -> {
                val dx = abs(event.x - swipeStartX)
                return dx > ViewConfiguration.get(context).scaledTouchSlop && dx > abs(event.y - swipeStartY)
            }
        }
        return false
    }

    @SuppressLint("ClickableViewAccessibility") // Swipes only; the pager button is the accessible control.
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!pagerActive) return super.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP) {
            updatePager(
                pager.swiped(
                    event.x - swipeStartX, event.y - swipeStartY,
                    context.dp(DualDexTheme.Spacing.touchTarget).toFloat()
                )
            )
        }
        return true
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val narrow = MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED &&
            MeasureSpec.getSize(widthMeasureSpec) < context.dp(NARROW_BAND_MAX_WIDTH_DP)
        if (narrow != narrowBand) {
            narrowBand = narrow
            // Before the children are measured, so this pass already uses the new label.
            applyExpandLabel()
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun applyPulse() {
        val pulsing = battlePulse && snapshot.isInBattle
        pillDot?.visibility = if (pulsing) View.VISIBLE else View.GONE
        pillRoot?.background = DualDexComponents.roundedDrawable(
            context,
            DualDexTheme.Color.elevatedSurface,
            DualDexTheme.Radius.pill,
            if (pulsing) DualDexTheme.Color.accent else DualDexTheme.Color.border,
            if (pulsing) DualDexTheme.Control.focusStroke else DualDexTheme.Control.defaultStroke
        )
        // The button's own state list draws the accent outline for the selected state.
        expandButton?.isSelected = pulsing
    }

    private companion object {
        const val PILL_HEIGHT_DP = 48
        const val NARROW_BAND_MAX_WIDTH_DP = 280
        const val EXPAND_BUTTON_MAX_WIDTH_DP = 160
        const val MOVE_CHIP_HEIGHT_DP = 48
        const val HP_BAR_HEIGHT_DP = 6
        const val HP_BAR_SCALE = 1000
    }
}
