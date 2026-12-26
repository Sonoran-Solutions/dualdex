package com.dualdex.companion.ui

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import com.dualdex.battle.BattleHnsCalculationContext
import com.dualdex.battle.BattleMovePresentationCacheKey
import com.dualdex.battle.BattlePresentationBuilder
import com.dualdex.battle.CachingBattleDamageCalculator
import com.dualdex.battle.EffectivenessTone
import com.dualdex.battle.FoeItemIntel
import com.dualdex.battle.MovePresentation
import com.dualdex.battle.MoveTileModels
import com.dualdex.battle.spoilerSafe
import com.dualdex.companion.CompanionViewModel
import com.dualdex.nuzlocke.areaKeyOf
import com.dualdex.pokemon.MoveDatabase
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.pokemon.PokemonType
import com.dualdex.pokemon.gen12.Gen12LiveBattle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Purpose-built single-screen glance HUD (plan §5.1 #1): a peek pill, a 1-row strip or a 2-row
 * tactical HUD over the same [BattleGlanceSnapshot]. The host picks [displayMode] from the band
 * height it solved; this view only presents, and asks the host to open the companion sheet.
 *
 * Children are retained across polling updates and re-bound in place; they are rebuilt only when
 * the mode changes or [rebuildChrome] is called for a density / night-mode / style change.
 */
class BattleGlanceHudView(
    context: Context,
    private val viewModel: CompanionViewModel,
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
            viewModel.gen12Battle,
            viewModel.activeProfile,
            viewModel.runtimeRomTrust,
            viewModel.activeRomTitle,
            viewModel.challengeSettings,
            viewModel.playerBattlerState,
            viewModel.enemyBattlerState,
            viewModel.foeIntel,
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

        // A Game Boy party record holds unmodified stats; the battle struct holds the real ones.
        val gen12Battle = viewModel.gen12Battle.value
        val attacker = if (inBattle) {
            (gen12Battle?.player ?: party.getOrNull(activePlayerIdx))?.takeIf { !it.isEmpty && it.isValid && !it.isEgg }
        } else null
        val defender = BattleGlanceHudModel.resolveActiveEnemy(
            isInBattle = inBattle,
            enemyParty = viewModel.enemyParty.value,
            activeEnemyIndex = activeEnemyIdx,
            resolution = enemyResolution,
            doublesTargetChosen = chosenDoublesEnemy != null
        )
        val foeIntel = viewModel.foeIntel.value[activeEnemyIdx]

        // The pill shows no moves, so it never pays for the calculator.
        val wantsMoves = displayMode == BattleGlanceDisplayMode.COMPACT_STRIP_1ROW ||
            displayMode == BattleGlanceDisplayMode.TACTICAL_HUD_2ROW
        if (wantsMoves) {
            ensureMovePresentations(
                attacker = attacker,
                defender = defender,
                foeItem = foeIntel?.item,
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
                ),
                gen12Battle = gen12Battle
            )
        } else {
            clearMoveCalculations()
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
            movePresentations = if (wantsMoves) cachedMoves.map { it?.spoilerSafe(foeIntel) } else emptyList(),
            routeName = viewModel.resolvedLocation.value?.name,
            areaKey = location?.let { areaKeyOf(it) },
            nuzlocke = viewModel.nuzlockeState.value,
            showDamage = viewModel.isMoveTileDamageShown.value,
            showEffectiveness = viewModel.isMoveTileEffectivenessShown.value,
            activeBattler = gen12Battle?.player
        )
        bind()
    }

    /**
     * Runs the Battle tab's own move pipeline ([BattlePresentationBuilder]) off the main thread,
     * keyed by the same cache key, so the HUD never shows a range the Battle tab would not.
     */
    private fun ensureMovePresentations(
        attacker: ParsedPokemon?,
        defender: ParsedPokemon?,
        foeItem: FoeItemIntel?,
        context: BattleHnsCalculationContext,
        gen12Battle: Gen12LiveBattle?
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
            context = context,
            gen12Battle = gen12Battle,
            foeItem = foeItem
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
                        dataPack = dataPack,
                        gen12Battle = gen12Battle,
                        foeItem = foeItem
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
        if (twoRows) {
            val chips = List(MoveTileModels.MOVE_SLOTS) { createMoveChip() }
            for (gridRow in 0 until 2) {
                battle.addView(LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    for (column in 0 until 2) {
                        addView(chips[gridRow * 2 + column].root, LinearLayout.LayoutParams(0, context.dp(MOVE_CHIP_HEIGHT_DP), 1f).apply {
                            if (column > 0) marginStart = gap
                        })
                    }
                }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = gap })
            }
            moveChips = chips
        } else {
            val top = label(DualDexTheme.Type.compact, DualDexTheme.Color.textPrimary, bold = true).apply {
                // Already part of the matchup summary.
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            battle.addView(top, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = context.dp(2) })
            topMoveView = top
        }

        val button = DualDexComponents.secondaryButton(context, "") { onExpandRequested(snapshot.isInBattle) }.apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            minWidth = context.dp(DualDexTheme.Spacing.touchTarget)
            // Never let a long label starve the matchup / move grid beside it.
            maxWidth = context.dp(EXPAND_BUTTON_MAX_WIDTH_DP)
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
            addView(button, LinearLayout.LayoutParams(WRAP_CONTENT, context.dp(DualDexTheme.Spacing.touchTarget)).apply {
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

    private fun createMoveChip(): MoveChipViews {
        // The chip speaks its own contentDescription; its labels would only repeat it.
        val name = label(DualDexTheme.Type.compact, DualDexTheme.Color.textPrimary, bold = true).apply {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val detail = label(DualDexTheme.Type.micro, DualDexTheme.Color.textSecondary).apply {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val root = LinearLayout(context).apply {
            isScreenReaderFocusable = true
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
            chip.detail.setTextColor(
                when (move.effectivenessTone) {
                    EffectivenessTone.STRONG -> DualDexTheme.Color.success
                    EffectivenessTone.WEAK -> DualDexTheme.Color.warning
                    EffectivenessTone.NONE -> DualDexTheme.Color.danger
                    EffectivenessTone.NEUTRAL, EffectivenessTone.UNKNOWN -> DualDexTheme.Color.textSecondary
                }
            )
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
        const val MOVE_CHIP_HEIGHT_DP = 40
        const val HP_BAR_HEIGHT_DP = 6
        const val HP_BAR_SCALE = 1000
    }
}
