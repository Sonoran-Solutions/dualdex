package com.dualdex.companion.ui

import android.content.Context
import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.dualdex.companion.CompanionViewModel
import com.dualdex.nuzlocke.AreaEncounter
import com.dualdex.nuzlocke.EncounterOutcome
import com.dualdex.nuzlocke.FallenMon
import com.dualdex.nuzlocke.NuzlockeRunState
import com.dualdex.nuzlocke.NuzlockeStore
import com.dualdex.nuzlocke.areaKeyOf
import com.dualdex.nuzlocke.monIdentityKey
import com.dualdex.pokemon.DeclaredAbility
import com.dualdex.pokemon.GameDataPack
import com.dualdex.pokemon.ItemDatabase
import com.dualdex.pokemon.gen12.Gen12GameSystem
import com.dualdex.pokemon.unbound.UnboundDataPack
import com.dualdex.romhack.RomCompatibilityMessages
import com.dualdex.romhack.RuntimeRomTrust
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.pokemon.PokemonType
import com.dualdex.pokemon.RuntimeRomDataPack
import com.dualdex.pokemon.TypeChart
import com.dualdex.pokemon.NatureTable
import com.dualdex.pokemon.resolveSpeciesByRomSpeciesId
import com.dualdex.sprites.GbaRomIconExtractor
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Live party presentation: six in-game-style slots on the GBA pixel grid (#151) above a
 * Navigator detail panel with STATUS / MOVES / DEFENSE pages (#133).
 *
 * The slot views, the detail hierarchy, and the selected page are retained between polling
 * updates so a 10 Hz data stream does not interrupt touch, scroll, or controller focus.
 */
class PartyScreenView(
    context: Context,
    private val viewModel: CompanionViewModel
) : LinearLayout(context), CompanionBackHandler {

    private data class StatHolder(val cell: View, val value: TextView, val detail: TextView)

    private data class MoveHolder(
        val row: LinearLayout,
        val name: TextView,
        val typeContainer: LinearLayout,
        val meta: TextView,
        var moveId: Int = -1,
        var type: PokemonType? = null
    )

    private data class DetailHolder(
        val pid: Long,
        val isEgg: Boolean,
        var species: Int,
        val title: TextView,
        val identitySuffix: TextView,
        val leadPill: TextView,
        val statusPill: TextView,
        val level: TextView,
        val speciesLabel: TextView,
        val typeRow: WrappingChipLayout,
        val badgesRow: WrappingChipLayout,
        val hpLabel: TextView,
        val hpMeter: PixelHpBarView,
        val expLabel: TextView,
        val metaCard: View,
        val nature: TextView,
        val heldItem: TextView,
        val ability: TextView,
        val stats: List<StatHolder>,
        val evTotal: TextView,
        val moves: List<MoveHolder>,
        val defenseContent: LinearLayout,
        val pack: com.dualdex.pokemon.GameDataPack,
        val iconBindingGeneration: Long
    )

    private data class NuzlockeStripKey(
        val state: NuzlockeRunState?,
        val areaKey: String?,
        val areaName: String?,
        val persistenceError: String?,
        val expanded: Boolean,
        val resetConfirmPending: Boolean
    )

    private val slotGrid: PartySlotGrid
    private val partyContent = LinearLayout(context).apply { orientation = VERTICAL }
    private val pcBoxes = PcBoxScreenView(context, viewModel).apply { visibility = View.GONE }
    private var showPcBoxes = false
    private val modeControl: DualDexSegmentedControl
    private val nuzlockeContainer: LinearLayout
    private val nuzlockeToggleBtn: TextView
    private val nuzlockeAreaPill: TextView
    private val nuzlockeFallenPill: TextView
    private val nuzlockeExpandBtn: TextView
    private val nuzlockeErrorText: TextView
    private val nuzlockePanel: LinearLayout
    private val nuzlockeDupesBtn: TextView
    private val nuzlockeLevelCapLabel: TextView
    private val nuzlockeCapDecBtn: TextView
    private val nuzlockeCapIncBtn: TextView
    private val nuzlockeResetBtn: TextView
    private val nuzlockeResetConfirmRow: LinearLayout
    private val nuzlockeEncountersHeader: TextView
    private val nuzlockeEncountersList: LinearLayout
    private val nuzlockeGraveyardHeader: TextView
    private val nuzlockeGraveyardList: LinearLayout
    private val teamSynergyCard = TeamSynergyCard(context)
    private val detailContainer: LinearLayout
    private var detailHolder: DetailHolder? = null
    private var lastDetailEmptyKey: String? = null
    private var lastSelectedIdx = -1
    private var nuzlockeExpanded = false
    private var nuzlockeResetConfirmPending = false
    private var lastNuzlockeRenderKey: NuzlockeStripKey? = null
    private var lastNuzlockeRomSha: String? = null
    /** Selected detail page; survives live updates and switching party members. */
    private var detailPage = 0
    private var viewScope: CoroutineScope? = null

    override val hasBackStep: Boolean get() = showPcBoxes

    /** PC box detail → box grid → party. */
    override fun stepBack() {
        if (pcBoxes.hasBackStep) {
            pcBoxes.stepBack()
        } else {
            modeControl.setSelectedIndex(0)
            showPcBoxes(false)
            modeControl.getChildAt(0).requestFocus()
        }
    }

    private fun showPcBoxes(show: Boolean) {
        if (show == showPcBoxes) return
        showPcBoxes = show
        partyContent.visibility = if (show) View.GONE else View.VISIBLE
        pcBoxes.visibility = if (show) View.VISIBLE else View.GONE
        if (show) pcBoxes.open()
    }

    init {
        orientation = VERTICAL
        setBackgroundColor(DualDexTheme.Color.background)
        val pad = context.dp(DualDexTheme.Spacing.compact)
        val tight = context.dp(DualDexTheme.Spacing.tight)

        runCatching { context.applicationContext?.filesDir ?: context.filesDir }
            .getOrNull()
            ?.let { dir -> viewModel.attachNuzlockeStore(NuzlockeStore(File(dir, "nuzlocke"))) }

        modeControl = DualDexComponents.segmentedControl(context, listOf("Party", "PC Boxes")) { index ->
            showPcBoxes(index == 1)
        }
        addView(
            modeControl,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                setMargins(pad, pad, pad, tight)
            }
        )
        addView(partyContent, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        addView(pcBoxes, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        slotGrid = PartySlotGrid(context, ::onMemberSelected)
        partyContent.addView(slotGrid, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            setMargins(pad, pad, pad, pad)
        })

        val verticalScroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = true
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f)
        }
        val scrollContent = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(pad, 0, pad, context.dp(DualDexTheme.Spacing.section))
        }

        // Inline Nuzlocke status bar & collapsible log/graveyard (zero AlertDialog/PopupWindow).
        nuzlockeContainer = LinearLayout(context).apply {
            orientation = VERTICAL
            background = DualDexComponents.pixelFrameBackground(context, fillColor = DualDexTheme.Color.surface)
            setPadding(pad, tight, pad, tight)
        }
        val stripRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        nuzlockeToggleBtn = buildNuzlockePill(context, "Nuzlocke: OFF") {
            val current = viewModel.nuzlockeState.value ?: return@buildNuzlockePill
            nuzlockeResetConfirmPending = false
            viewModel.setNuzlockeEnabled(!current.enabled)
            refreshUI()
        }
        nuzlockeAreaPill = TextView(context).apply {
            setTextColor(DualDexTheme.Color.textPrimary)
            textSize = DualDexTheme.Type.compact
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            setPadding(pad, tight, pad, tight)
        }
        nuzlockeFallenPill = TextView(context).apply {
            setTextColor(DualDexTheme.Color.textSecondary)
            textSize = DualDexTheme.Type.compact
            typeface = DualDexTheme.Type.device
            isSingleLine = true
            setPadding(pad, tight, pad, tight)
            background = DualDexComponents.roundedDrawable(
                context, DualDexTheme.Color.elevatedSurface, DualDexTheme.Radius.pill, DualDexTheme.Color.border
            )
        }
        nuzlockeExpandBtn = buildNuzlockePill(context, "Log ▾") {
            nuzlockeExpanded = !nuzlockeExpanded
            if (!nuzlockeExpanded) nuzlockeResetConfirmPending = false
            updateNuzlockeStrip()
        }
        stripRow.addView(nuzlockeToggleBtn, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        stripRow.addView(LinearLayout(context).apply {
            orientation = VERTICAL
            addView(nuzlockeAreaPill)
            addView(nuzlockeFallenPill, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = tight })
        stripRow.addView(nuzlockeExpandBtn, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            marginStart = tight
        })
        nuzlockeContainer.addView(stripRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        nuzlockeErrorText = TextView(context).apply {
            setTextColor(DualDexTheme.Color.danger)
            textSize = DualDexTheme.Type.compact
            visibility = View.GONE
            setPadding(0, tight, 0, 0)
        }
        nuzlockeContainer.addView(nuzlockeErrorText, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        nuzlockePanel = LinearLayout(context).apply {
            orientation = VERTICAL
            visibility = View.GONE
            setPadding(0, pad, 0, tight)
        }
        nuzlockePanel.addView(DualDexComponents.pixelDivider(context), LayoutParams(LayoutParams.MATCH_PARENT, DualDexComponents.pixelSize(context, 16) * 2).apply {
            bottomMargin = pad
        })

        val controlsRow = WrappingChipLayout(context, tight, tight)
        nuzlockeDupesBtn = buildNuzlockePill(context, "Dupes: ON") {
            val current = viewModel.nuzlockeState.value ?: return@buildNuzlockePill
            viewModel.setNuzlockeDupesClause(!current.dupesClause)
            updateNuzlockeStrip()
        }
        nuzlockeCapDecBtn = buildNuzlockePill(context, "−") {
            val current = viewModel.nuzlockeState.value ?: return@buildNuzlockePill
            val next = when (val cap = current.levelCap) {
                null -> null
                in 1..5 -> null
                else -> cap - 5
            }
            viewModel.setNuzlockeLevelCap(next)
            updateNuzlockeStrip()
        }.apply { contentDescription = "Decrease Nuzlocke level cap" }
        nuzlockeLevelCapLabel = TextView(context).apply {
            setTextColor(DualDexTheme.Color.textSecondary)
            textSize = DualDexTheme.Type.compact
            typeface = DualDexTheme.Type.device
            gravity = Gravity.CENTER
            isSingleLine = true
            setPadding(tight, 0, tight, 0)
        }
        nuzlockeCapIncBtn = buildNuzlockePill(context, "+") {
            val current = viewModel.nuzlockeState.value ?: return@buildNuzlockePill
            val next = ((current.levelCap ?: 0) + 5).coerceAtMost(100)
            viewModel.setNuzlockeLevelCap(next)
            updateNuzlockeStrip()
        }.apply { contentDescription = "Increase Nuzlocke level cap" }
        nuzlockeResetBtn = buildNuzlockePill(context, "Reset Run", DualDexButtonStyle.SECONDARY) {
            nuzlockeResetConfirmPending = true
            updateNuzlockeStrip()
        }
        controlsRow.addView(nuzlockeDupesBtn)
        // Wrap the level stepper as one control so its label stays between the buttons.
        controlsRow.addView(LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(nuzlockeCapDecBtn)
            addView(nuzlockeLevelCapLabel)
            addView(nuzlockeCapIncBtn)
        })
        controlsRow.addView(nuzlockeResetBtn)
        controlsRow.addView(
            buildNuzlockePill(context, "Export Run Summary") { ChronicleExportDialog.open(this, viewModel) }
        )
        nuzlockePanel.addView(controlsRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        nuzlockeResetConfirmRow = DualDexComponents.pixelCard(context, elevated = true).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(pad, tight, pad, tight)
        }
        nuzlockeResetConfirmRow.addView(TextView(context).apply {
            text = "Clear encounters and graveyard?"
            setTextColor(DualDexTheme.Color.warning)
            textSize = DualDexTheme.Type.compact
            typeface = Typeface.DEFAULT_BOLD
        }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        nuzlockeResetConfirmRow.addView(buildNuzlockePill(context, "Cancel", DualDexButtonStyle.SECONDARY) {
            nuzlockeResetConfirmPending = false
            updateNuzlockeStrip()
        }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            marginStart = tight
        })
        nuzlockeResetConfirmRow.addView(buildNuzlockePill(context, "Confirm Reset", DualDexButtonStyle.DESTRUCTIVE) {
            nuzlockeResetConfirmPending = false
            viewModel.resetNuzlockeRun()
            refreshUI()
        }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            marginStart = tight
        })
        nuzlockePanel.addView(nuzlockeResetConfirmRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = pad
        })

        nuzlockeEncountersHeader = DualDexComponents.microLabel(context, "ENCOUNTERS")
        nuzlockeEncountersList = LinearLayout(context).apply { orientation = VERTICAL }
        nuzlockeGraveyardHeader = DualDexComponents.microLabel(context, "GRAVEYARD", DualDexTheme.Color.danger)
        nuzlockeGraveyardList = LinearLayout(context).apply { orientation = VERTICAL }

        nuzlockePanel.addView(nuzlockeEncountersHeader, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = pad
            bottomMargin = tight
        })
        nuzlockePanel.addView(nuzlockeEncountersList, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        nuzlockePanel.addView(nuzlockeGraveyardHeader, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = pad
            bottomMargin = tight
        })
        nuzlockePanel.addView(nuzlockeGraveyardList, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        nuzlockeContainer.addView(nuzlockePanel, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        scrollContent.addView(nuzlockeContainer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = pad
        })

        scrollContent.addView(teamSynergyCard, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = pad
        })

        detailContainer = LinearLayout(context).apply {
            orientation = VERTICAL
        }
        scrollContent.addView(detailContainer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        verticalScroll.addView(scrollContent)
        partyContent.addView(verticalScroll)

        refreshUI()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // Give the slot grid this screen's real content height before children measure, so an
        // unbounded offer to the grid follows the host window instead of the physical display.
        val bounded = MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.UNSPECIFIED
        slotGrid.setViewportHeightBudgetFromMeasure(
            if (bounded) {
                (MeasureSpec.getSize(heightMeasureSpec) - paddingTop - paddingBottom).coerceAtLeast(0)
            } else {
                0
            }
        )
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewScope?.cancel()
        viewScope = CoroutineScope(Dispatchers.Main + SupervisorJob()).also { scope ->
            scope.launch { viewModel.playerParty.collectLatest { refreshUI() } }
            scope.launch { viewModel.selectedMemberIndex.collectLatest { refreshUI() } }
            scope.launch { viewModel.challengeSettings.collectLatest { refreshUI() } }
            scope.launch {
                viewModel.runtimeRomTrust.collectLatest {
                    refreshUI()
                    pcBoxes.render(viewModel.pcBoxSnapshot.value)
                }
            }
            scope.launch { viewModel.pcBoxSnapshot.collectLatest(pcBoxes::render) }
            scope.launch { viewModel.nuzlockeState.collectLatest { refreshUI() } }
            scope.launch { viewModel.nuzlockePersistenceError.collectLatest { updateNuzlockeStrip() } }
            scope.launch { viewModel.playerLocation.collectLatest { updateNuzlockeStrip() } }
            scope.launch { viewModel.resolvedLocation.collectLatest { updateNuzlockeStrip() } }
            scope.launch { viewModel.runtimeIconCache.revision.collectLatest { refreshUI() } }
            scope.launch { viewModel.isInBattle.collectLatest { refreshUI() } }
            scope.launch {
                viewModel.activePlayerBattlerIndex.collectLatest { activeIndex ->
                    if (viewModel.isInBattle.value && activeIndex in viewModel.playerParty.value.indices) {
                        viewModel.selectMember(activeIndex)
                    }
                    refreshUI()
                }
            }
        }
        if (showPcBoxes) pcBoxes.open()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        viewScope?.cancel()
        viewScope = null
    }

    fun refreshUI() {
        val render = viewModel.partyRenderSnapshot()
        val party = render.party
        val selected = render.selectedMemberIndex.coerceIn(0, (party.size - 1).coerceAtLeast(0))
        val activeLeadIdx = resolveActiveLeadIndex(party)
        updateSlots(render, party, selected, activeLeadIdx)
        updateNuzlockeStrip(render)
        teamSynergyCard.bind(party, render.visual, viewModel.challengeSettings.value)
        updateDetail(render, party, selected, activeLeadIdx)
    }

    private fun resolveActiveLeadIndex(party: List<ParsedPokemon>): Int =
        PartySlotModel.resolveActiveLeadIndex(
            isInBattle = viewModel.isInBattle.value,
            activePlayerBattlerIndex = viewModel.activePlayerBattlerIndex.value,
            partySize = party.size
        )

    private fun updateSlots(
        render: CompanionViewModel.PartyRenderSnapshot,
        party: List<ParsedPokemon>,
        selectedIdx: Int,
        activeLeadIdx: Int
    ) {
        val visual = render.visual
        val pack = visual.pack
        val romSha = visual.romSha256
        val nuzlocke = render.nuzlockeState
        val fallenKeys = if (nuzlocke?.enabled == true) nuzlocke.fallen.keys else emptySet()
        slotGrid.slots.forEachIndexed { index, slot ->
            val mon = party.getOrNull(index)
            if (mon != null) {
                val knownSpecies = if (mon.species > 0) pack.getSpeciesByRomSpeciesId(mon.species) else null
                val species = knownSpecies ?: pack.resolveSpeciesByRomSpeciesId(mon.species)
                val monKey = monIdentityKey(mon)
                val slotState = PartySlotState(
                    name = mon.nickname.ifBlank { species.name.ifBlank { "#${mon.species}" } },
                    level = mon.level,
                    currentHp = mon.currentHp,
                    maxHp = mon.maxHp,
                    status = PartySlotModel.statusLabel(mon),
                    gender = PartySlotModel.gender(mon.pid, species.genderRatio),
                    shiny = mon.isShiny,
                    isEgg = mon.isEgg,
                    selected = index == selectedIdx,
                    isFallenNuzlocke = monKey.isNotEmpty() && monKey in fallenKeys,
                    isActiveLead = index == activeLeadIdx,
                )
                slot.bind(slotState)
                // Null (egg, fainted, unverified ROM, no table, corrupt data, still loading) draws the Poké Ball.
                val icon = if (knownSpecies != null && PartySlotModel.mayShowIcon(slotState)) {
                    viewModel.runtimeIconCache.get(
                        romSha256 = romSha,
                        speciesId = mon.species,
                        formId = GbaRomIconExtractor.formFor(mon.species, mon.pid)
                    )
                } else {
                    null
                }
                slot.setSpeciesIcon(icon)
            } else {
                slot.bind(null)
                slot.setSpeciesIcon(null)
            }
        }
    }

    private fun updateNuzlockeStrip(render: CompanionViewModel.PartyRenderSnapshot = viewModel.partyRenderSnapshot()) {
        val state = render.nuzlockeState
        if (state?.romSha256 != lastNuzlockeRomSha) {
            lastNuzlockeRomSha = state?.romSha256
            nuzlockeResetConfirmPending = false
        }
        val loc = render.playerLocation?.takeIf { it.isValid }
        val areaKey = loc?.let { areaKeyOf(it) }
        val areaName = render.resolvedLocation?.name?.takeIf { it.isNotBlank() }
            ?: areaKey?.let { "Area $it" }
        val persistenceError = render.nuzlockePersistenceError

        val renderKey = NuzlockeStripKey(
            state = state,
            areaKey = areaKey,
            areaName = areaName,
            persistenceError = persistenceError,
            expanded = nuzlockeExpanded,
            resetConfirmPending = nuzlockeResetConfirmPending
        )
        if (renderKey == lastNuzlockeRenderKey) return
        lastNuzlockeRenderKey = renderKey

        if (persistenceError != null) {
            nuzlockeErrorText.text = "Save failed: $persistenceError"
            nuzlockeErrorText.visibility = View.VISIBLE
        } else {
            nuzlockeErrorText.visibility = View.GONE
        }

        if (state == null) {
            nuzlockeToggleBtn.text = "Nuzlocke: —"
            nuzlockeToggleBtn.isEnabled = false
            nuzlockeToggleBtn.isSelected = false
            nuzlockeAreaPill.visibility = View.GONE
            nuzlockeFallenPill.visibility = View.GONE
            nuzlockeExpandBtn.visibility = View.GONE
            nuzlockePanel.visibility = View.GONE
            return
        }

        nuzlockeToggleBtn.isEnabled = true
        nuzlockeToggleBtn.isSelected = state.enabled
        nuzlockeToggleBtn.text = if (state.enabled) "Nuzlocke: ON" else "Nuzlocke: OFF"
        nuzlockeToggleBtn.setTextColor(
            if (state.enabled) DualDexTheme.Color.accent else DualDexTheme.Color.textSecondary
        )

        if (!state.enabled) {
            nuzlockeAreaPill.visibility = View.GONE
            nuzlockeFallenPill.visibility = View.GONE
            nuzlockeExpandBtn.visibility = View.GONE
            nuzlockePanel.visibility = View.GONE
            return
        }

        nuzlockeAreaPill.visibility = View.VISIBLE
        nuzlockeFallenPill.visibility = View.VISIBLE
        nuzlockeExpandBtn.visibility = View.VISIBLE

        val areaEncounter = areaKey?.let { state.encounters[it] }
        nuzlockeAreaPill.text = if (areaName != null) {
            val statusLabel = areaEncounter?.outcome?.label ?: "Open"
            "$areaName: $statusLabel"
        } else {
            "Area: —"
        }
        nuzlockeAreaPill.setTextColor(
            when (areaEncounter?.outcome) {
                EncounterOutcome.CAUGHT -> DualDexTheme.Color.success
                EncounterOutcome.MISSED -> DualDexTheme.Color.danger
                EncounterOutcome.MET, EncounterOutcome.PENDING -> DualDexTheme.Color.warning
                EncounterOutcome.DUPES_SKIPPED, null -> DualDexTheme.Color.textPrimary
            }
        )

        val fallenCount = state.fallen.size
        nuzlockeFallenPill.text = "Fallen: $fallenCount"
        nuzlockeFallenPill.setTextColor(
            if (fallenCount > 0) DualDexTheme.Color.danger else DualDexTheme.Color.textSecondary
        )
        nuzlockeExpandBtn.text = if (nuzlockeExpanded) "Log ▴" else "Log ▾"
        nuzlockePanel.visibility = if (nuzlockeExpanded) View.VISIBLE else View.GONE

        if (!nuzlockeExpanded) return

        nuzlockeDupesBtn.text = if (state.dupesClause) "Dupes: ON" else "Dupes: OFF"
        nuzlockeDupesBtn.isSelected = state.dupesClause
        nuzlockeLevelCapLabel.text = state.levelCap?.let { "Cap Lv$it" } ?: "Cap: Off"
        nuzlockeCapDecBtn.isEnabled = state.levelCap != null
        nuzlockeResetBtn.visibility = if (nuzlockeResetConfirmPending) View.GONE else View.VISIBLE
        nuzlockeResetConfirmRow.visibility = if (nuzlockeResetConfirmPending) View.VISIBLE else View.GONE

        rebuildEncountersList(state.encounters.values.toList())
        rebuildGraveyardList(state.fallen.values.toList())
    }

    private fun rebuildEncountersList(encounters: List<AreaEncounter>) {
        nuzlockeEncountersHeader.text = "ENCOUNTERS (${encounters.size})"
        nuzlockeEncountersList.removeAllViews()
        if (encounters.isEmpty()) {
            nuzlockeEncountersList.addView(nuzlockeEmptyRow("No wild encounters recorded yet."))
            return
        }
        val tight = context.dp(DualDexTheme.Spacing.tight)
        for (enc in encounters.asReversed()) {
            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, tight, 0, tight)
            }
            val label = TextView(context).apply {
                val suffix = if (enc.outcome == EncounterOutcome.PENDING) " (Pending)" else ""
                text = "${enc.areaName} · ${enc.speciesName} Lv.${enc.level}$suffix"
                setTextColor(DualDexTheme.Color.textPrimary)
                textSize = DualDexTheme.Type.compact
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
            }
            row.addView(label, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            if (enc.outcome == EncounterOutcome.PENDING) {
                val caughtBtn = buildNuzlockePill(context, "Caught") {
                    viewModel.overrideNuzlockeEncounter(enc.areaKey, EncounterOutcome.CAUGHT)
                    updateNuzlockeStrip()
                }.apply { setTextColor(DualDexTheme.Color.success) }
                val missedBtn = buildNuzlockePill(context, "Missed") {
                    viewModel.overrideNuzlockeEncounter(enc.areaKey, EncounterOutcome.MISSED)
                    updateNuzlockeStrip()
                }.apply { setTextColor(DualDexTheme.Color.danger) }
                row.addView(caughtBtn, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    marginStart = tight
                })
                row.addView(missedBtn, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    marginStart = tight
                })
            } else {
                val outcomeBtn = buildNuzlockePill(context, enc.outcome.label) {
                    viewModel.overrideNuzlockeEncounter(enc.areaKey, nextEncounterOutcome(enc.outcome))
                    updateNuzlockeStrip()
                }.apply {
                    setTextColor(
                        when (enc.outcome) {
                            EncounterOutcome.CAUGHT -> DualDexTheme.Color.success
                            EncounterOutcome.MISSED -> DualDexTheme.Color.danger
                            EncounterOutcome.MET, EncounterOutcome.PENDING -> DualDexTheme.Color.warning
                            EncounterOutcome.DUPES_SKIPPED -> DualDexTheme.Color.textSecondary
                        }
                    )
                }
                row.addView(outcomeBtn, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    marginStart = tight
                })
            }
            nuzlockeEncountersList.addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
    }

    private fun rebuildGraveyardList(fallen: List<FallenMon>) {
        nuzlockeGraveyardHeader.text = "GRAVEYARD (${fallen.size})"
        nuzlockeGraveyardList.removeAllViews()
        if (fallen.isEmpty()) {
            nuzlockeGraveyardList.addView(nuzlockeEmptyRow("No fallen Pokémon yet."))
            return
        }
        val tight = context.dp(DualDexTheme.Spacing.tight)
        for (mon in fallen.asReversed()) {
            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, tight, 0, tight)
            }
            val displayTitle = if (mon.nickname.equals(mon.speciesName, ignoreCase = true)) {
                mon.speciesName
            } else {
                "${mon.nickname} (${mon.speciesName})"
            }
            val label = TextView(context).apply {
                text = "$displayTitle Lv.${mon.level} · ${mon.areaName}"
                setTextColor(DualDexTheme.Color.textPrimary)
                textSize = DualDexTheme.Type.compact
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
            }
            val reviveBtn = buildNuzlockePill(context, "Revive") {
                viewModel.reviveNuzlockeFallen(mon.monKey)
                refreshUI()
            }
            row.addView(label, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            row.addView(reviveBtn, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginStart = tight
            })
            nuzlockeGraveyardList.addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
    }

    private fun nuzlockeEmptyRow(message: String): TextView = TextView(context).apply {
        text = message
        setTextColor(DualDexTheme.Color.textSecondary)
        textSize = DualDexTheme.Type.compact
        setPadding(0, context.dp(DualDexTheme.Spacing.tight), 0, context.dp(DualDexTheme.Spacing.tight))
    }

    private fun buildNuzlockePill(
        context: Context,
        label: String,
        style: DualDexButtonStyle = DualDexButtonStyle.SECONDARY,
        onClick: () -> Unit
    ): TextView = TextView(context).apply {
        text = label
        gravity = Gravity.CENTER
        minimumHeight = context.dp(DualDexTheme.Spacing.touchTarget)
        minWidth = context.dp(DualDexTheme.Spacing.touchTarget)
        setPadding(
            context.dp(DualDexTheme.Spacing.compact),
            context.dp(DualDexTheme.Spacing.tight),
            context.dp(DualDexTheme.Spacing.compact),
            context.dp(DualDexTheme.Spacing.tight)
        )
        textSize = DualDexTheme.Type.compact
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(
            when (style) {
                DualDexButtonStyle.DESTRUCTIVE -> DualDexTheme.Color.onDanger
                DualDexButtonStyle.PRIMARY -> DualDexTheme.Color.onAccent
                DualDexButtonStyle.SECONDARY, DualDexButtonStyle.GHOST -> DualDexTheme.Color.textPrimary
            }
        )
        background = DualDexComponents.controlBackground(context, style, selected = false)
        isFocusable = true
        isFocusableInTouchMode = false
        isClickable = true
        setOnClickListener { onClick() }
    }

    private fun nextEncounterOutcome(current: EncounterOutcome): EncounterOutcome = when (current) {
        EncounterOutcome.MET, EncounterOutcome.PENDING -> EncounterOutcome.CAUGHT
        EncounterOutcome.CAUGHT -> EncounterOutcome.MISSED
        EncounterOutcome.MISSED -> EncounterOutcome.DUPES_SKIPPED
        EncounterOutcome.DUPES_SKIPPED -> EncounterOutcome.CAUGHT
    }

    private fun onMemberSelected(index: Int) {
        if (index == lastSelectedIdx && detailHolder != null) return
        lastSelectedIdx = index
        viewModel.selectMember(index)
        refreshUI()
    }

    private fun updateDetail(
        render: CompanionViewModel.PartyRenderSnapshot,
        party: List<ParsedPokemon>,
        selectedIdx: Int,
        activeLeadIdx: Int
    ) {
        val gameId = render.activeGameId
        val pack = render.visual.pack
        if (party.isEmpty()) {
            val (emptyTitle, emptyDetail) = resolveDetailEmptyState(render.runtimeRomTrust)
            val key = "$emptyTitle|$emptyDetail"
            if (detailHolder != null || lastDetailEmptyKey != key || detailContainer.childCount == 0) {
                detailHolder = null
                lastDetailEmptyKey = key
                detailContainer.removeAllViews()
                detailContainer.addView(DualDexComponents.emptyState(context, emptyTitle, emptyDetail))
            }
            return
        }
        lastDetailEmptyKey = null

        val mon = party[selectedIdx]
        val isActiveLead = selectedIdx == activeLeadIdx
        val holder = detailHolder
        val iconGen = render.visual.iconBindingGeneration
        if (holder == null || holder.pid != mon.pid || holder.isEgg != mon.isEgg || holder.pack !== pack || holder.iconBindingGeneration != iconGen) {
            detailHolder = createDetail(mon, gameId, pack, iconGen, isActiveLead)
        } else {
            bindDetail(holder, mon, gameId, pack, isActiveLead)
        }
    }

    /** Reads the selection at tap time; the detail panel outlives individual polling updates. */
    private fun openTrainingSheet() {
        val render = viewModel.partyRenderSnapshot()
        if (render.party.isEmpty()) return
        val mon = render.party[render.selectedMemberIndex.coerceIn(render.party.indices)]
        val pack = render.visual.pack
        TrainingSpeedDialog.open(this, mon, pack, render.activeGameId) { itemId -> trainingItemName(itemId, render.activeGameId, pack) }
    }

    private fun createDetail(
        mon: ParsedPokemon,
        gameId: Int,
        pack: com.dualdex.pokemon.GameDataPack,
        iconBindingGeneration: Long,
        isActiveLead: Boolean
    ): DetailHolder {
        detailContainer.removeAllViews()
        val gap = context.dp(DualDexTheme.Spacing.compact)
        val tight = context.dp(DualDexTheme.Spacing.tight)

        // Summary panel: clean-room pixel card with identity, lead/status badges, types, HP & EXP.
        val summary = DualDexComponents.pixelCard(context, elevated = true, accentHeader = true).apply {
            setPadding(context.dp(DualDexTheme.Spacing.standard), gap, context.dp(DualDexTheme.Spacing.standard), gap)
        }
        val titleRow = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        val title = DualDexComponents.pixelText(
            context = context,
            text = "",
            textSizeSp = DualDexTheme.Type.sectionTitle,
            color = DualDexTheme.Color.textPrimary
        ).apply {
            isSingleLine = true
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val identitySuffix = DualDexComponents.pixelText(
            context = context,
            text = "",
            textSizeSp = DualDexTheme.Type.sectionTitle,
            color = DualDexTheme.Color.textPrimary
        ).apply {
            isSingleLine = true
            setPadding(tight, 0, 0, 0)
            visibility = View.GONE
        }
        val speciesLabel = TextView(context).apply {
            setTextColor(DualDexTheme.Color.textSecondary)
            textSize = DualDexTheme.Type.meta
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        }
        val leadPill = TextView(context).apply {
            text = "LEAD"
            setTextColor(0xFF141820.toInt())
            textSize = DualDexTheme.Type.micro
            typeface = DualDexTheme.Type.device
            gravity = Gravity.CENTER
            includeFontPadding = false
            isSingleLine = true
            visibility = View.GONE
            background = PixelFrameDrawable(
                PixelFrameSpec(
                    layers = listOf(PixelFrameLayer(DualDexTheme.Pixel.borderOuter, 1)),
                    fillColor = DualDexTheme.Pixel.leadAccent,
                    cornerSteps = PixelStaircaseFrame.PILL_CORNER
                ),
                pixelSize = DualDexComponents.pixelSize(context, 16)
            )
            setPadding(gap, context.dp(2), gap, context.dp(2))
        }
        val statusPill = DualDexComponents.pixelStatusPill(context, "PSN").apply {
            visibility = View.GONE
        }
        val typeRow = WrappingChipLayout(context, hGap = tight, vGap = tight)
        val level = DualDexComponents.pixelText(
            context = context,
            text = "",
            textSizeSp = DualDexTheme.Type.body,
            color = DualDexTheme.Color.accent
        ).apply {
            isSingleLine = true
            gravity = Gravity.END
            setPadding(gap, 0, 0, 0)
        }
        titleRow.addView(title, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        titleRow.addView(identitySuffix, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        titleRow.addView(level, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        summary.addView(titleRow)

        val badgesRow = WrappingChipLayout(context, hGap = tight, vGap = tight).apply {
            addView(leadPill, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
            addView(statusPill, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
            addView(speciesLabel, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
            addView(typeRow, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        }
        summary.addView(badgesRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = tight
        })

        summary.addView(DualDexComponents.pixelDivider(context), LayoutParams(
            LayoutParams.MATCH_PARENT,
            DualDexComponents.pixelSize(context, 16) * 2
        ).apply {
            topMargin = tight
        })

        val hpRow = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, tight, 0, 0)
        }
        val hpLabel = DualDexComponents.pixelText(
            context = context,
            text = "",
            textSizeSp = DualDexTheme.Type.meta,
            color = DualDexTheme.Color.textPrimary
        ).apply {
            isSingleLine = true
        }
        val hpMeter = DualDexComponents.pixelHpBar(context, showLabel = true)
        val expLabel = TextView(context).apply {
            setTextColor(DualDexTheme.Color.textSecondary)
            textSize = DualDexTheme.Type.compact
            typeface = DualDexTheme.Type.device
            isSingleLine = true
            setPadding(gap, 0, 0, 0)
        }
        hpRow.addView(hpMeter, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = gap })
        hpRow.addView(hpLabel, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        hpRow.addView(expLabel, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        summary.addView(hpRow)

        detailContainer.addView(summary, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = gap
        })

        if (!mon.isEgg) {
            detailContainer.addView(
                DualDexComponents.secondaryButton(context, "Training & Speed", ::openTrainingSheet).apply {
                    contentDescription = "Training and Speed: EVs, evolution and Speed tiers for this Pokémon"
                },
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = gap }
            )
        }

        // Pages.
        val statusPage = LinearLayout(context).apply { orientation = VERTICAL }
        val movesPage = LinearLayout(context).apply { orientation = VERTICAL }
        val defensePage = DualDexComponents.pixelCard(context, elevated = false)
        defensePage.addView(
            DualDexComponents.pixelSectionBanner(context, "TYPE DEFENSES"),
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = tight }
        )
        val defenseContent = LinearLayout(context).apply { orientation = VERTICAL }
        defensePage.addView(defenseContent, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        val pages = listOf(statusPage, movesPage, defensePage)
        fun showPage(index: Int) = pages.forEachIndexed { i, page -> page.visibility = if (i == index) View.VISIBLE else View.GONE }
        detailContainer.addView(
            DualDexComponents.segmentedControl(context, listOf("Status", "Moves", "Defense"), detailPage) { index ->
                detailPage = index
                showPage(index)
            },
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = gap }
        )
        pages.forEach { detailContainer.addView(it, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)) }
        showPage(detailPage)

        val metaCard = DualDexComponents.pixelCard(context, elevated = false).apply {
            setPadding(context.dp(DualDexTheme.Spacing.standard), gap, context.dp(DualDexTheme.Spacing.standard), gap)
        }
        val infoRow = LinearLayout(context).apply { orientation = HORIZONTAL }
        val nature = TextView(context).apply {
            setTextColor(DualDexTheme.Color.textSecondary)
            textSize = DualDexTheme.Type.meta
        }
        val heldItem = TextView(context).apply {
            setTextColor(DualDexTheme.Color.textSecondary)
            textSize = DualDexTheme.Type.meta
            gravity = Gravity.END
        }
        infoRow.addView(nature, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        infoRow.addView(heldItem, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        val ability = TextView(context).apply {
            setTextColor(DualDexTheme.Color.textPrimary)
            textSize = DualDexTheme.Type.meta
            typeface = DualDexTheme.Type.device
            setPadding(0, tight, 0, 0)
        }
        metaCard.addView(infoRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        metaCard.addView(ability, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        statusPage.addView(metaCard, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = gap
        })

        val statHolders = ArrayList<StatHolder>(6)
        // A holder is rebuilt whenever the data pack changes, so the labels can be fixed here.
        val statLabels = PartySlotModel.statCells(mon, pack.generation).map { it?.label.orEmpty() }
        repeat(2) { rowIndex ->
            val row = LinearLayout(context).apply { orientation = HORIZONTAL }
            repeat(3) { columnIndex ->
                val cell = LinearLayout(context).apply {
                    orientation = VERTICAL
                    background = DualDexComponents.pixelFrameBackground(context, fillColor = DualDexTheme.Color.surface)
                    setPadding(gap, tight, gap, tight)
                }
                val labelRow = LinearLayout(context).apply { gravity = Gravity.BOTTOM }
                labelRow.addView(DualDexComponents.microLabel(context, statLabels[rowIndex * 3 + columnIndex]), LayoutParams(
                    0, LayoutParams.WRAP_CONTENT, 1f
                ))
                val value = DualDexComponents.pixelText(
                    context = context,
                    text = "",
                    textSizeSp = DualDexTheme.Type.sectionTitle,
                    color = DualDexTheme.Color.textPrimary
                )
                labelRow.addView(value)
                val detail = TextView(context).apply {
                    setTextColor(DualDexTheme.Color.textSecondary)
                    textSize = DualDexTheme.Type.compact
                }
                cell.addView(labelRow)
                cell.addView(detail)
                row.addView(cell, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (columnIndex < 2) marginEnd = tight
                })
                statHolders += StatHolder(cell, value, detail)
            }
            statusPage.addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = tight
            })
        }
        val evTotal = TextView(context).apply {
            setTextColor(DualDexTheme.Color.textSecondary)
            textSize = DualDexTheme.Type.compact
            setPadding(0, tight, 0, 0)
        }
        statusPage.addView(evTotal)

        val moveHolders = ArrayList<MoveHolder>(4)
        repeat(4) {
            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = context.dp(DualDexTheme.Spacing.touchTarget)
                background = DualDexComponents.pixelFrameBackground(context, fillColor = DualDexTheme.Color.surface)
                setPadding(context.dp(DualDexTheme.Spacing.standard), 0, gap, 0)
            }
            val name = DualDexComponents.pixelText(
                context = context,
                text = "",
                textSizeSp = DualDexTheme.Type.body,
                color = DualDexTheme.Color.textPrimary
            ).apply {
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
            }
            val typeContainer = LinearLayout(context).apply {
                orientation = HORIZONTAL
                setPadding(gap, 0, gap, 0)
            }
            val meta = TextView(context).apply {
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = DualDexTheme.Type.compact
                typeface = DualDexTheme.Type.device
                gravity = Gravity.END
                isSingleLine = true
            }
            row.addView(name, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            row.addView(typeContainer)
            row.addView(meta)
            movesPage.addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = tight
            })
            moveHolders += MoveHolder(row, name, typeContainer, meta)
        }

        return DetailHolder(
            mon.pid, mon.isEgg, mon.species, title, identitySuffix, leadPill, statusPill, level, speciesLabel,
            typeRow, badgesRow, hpLabel, hpMeter, expLabel, metaCard, nature, heldItem, ability,
            statHolders, evTotal, moveHolders, defenseContent, pack, iconBindingGeneration
        ).also { bindDetail(it, mon, gameId, pack, isActiveLead, forceTypes = true) }
    }

    private fun bindDetail(
        holder: DetailHolder,
        mon: ParsedPokemon,
        gameId: Int,
        pack: com.dualdex.pokemon.GameDataPack,
        isActiveLead: Boolean,
        forceTypes: Boolean = false
    ) {
        val knownSpecies = if (mon.species > 0) pack.getSpeciesByRomSpeciesId(mon.species) else null
        val species = knownSpecies ?: pack.resolveSpeciesByRomSpeciesId(mon.species)
        val speciesDisplayName = if (species.name.isNotBlank()) species.name else "Unknown Species #${mon.species}"
        val gender = if (mon.isEgg) null else PartySlotModel.gender(mon.pid, species.genderRatio)
        holder.title.text = if (mon.isEgg) "Egg" else mon.nickname.ifBlank { speciesDisplayName }
        val suffix = if (mon.isEgg) {
            ""
        } else {
            buildString {
                if (gender != null) append(gender)
                if (mon.isShiny) {
                    if (isNotEmpty()) append(' ')
                    append('★')
                }
            }
        }
        holder.identitySuffix.text = suffix
        holder.identitySuffix.visibility = if (suffix.isEmpty()) View.GONE else View.VISIBLE
        holder.level.text = if (mon.isEgg) "EGG" else "Lv. ${mon.level}"

        val showSpeciesChip = !mon.isEgg &&
            mon.nickname.isNotBlank() &&
            !mon.nickname.equals(speciesDisplayName, ignoreCase = true)
        holder.speciesLabel.text = if (showSpeciesChip) speciesDisplayName else ""
        holder.speciesLabel.visibility = if (showSpeciesChip) View.VISIBLE else View.GONE
        holder.leadPill.visibility = if (isActiveLead) View.VISIBLE else View.GONE

        val statusLabel = PartySlotModel.statusLabel(mon)
        if (statusLabel != null) {
            DualDexComponents.bindPixelStatusPill(holder.statusPill, statusLabel)
            holder.statusPill.visibility = View.VISIBLE
        } else {
            holder.statusPill.visibility = View.GONE
        }

        // Same band authority as the pixel slot (Gen 3 quantised), not the raw-ratio colour.
        val hpColor = PartySlotModel.hpColor(mon.currentHp, mon.maxHp)
        holder.hpLabel.text = SemanticBadges.hpText(
            mon.currentHp, mon.maxHp, PartySlotModel.hpSeverity(mon.currentHp, mon.maxHp)
        )
        holder.hpLabel.contentDescription =
            if (mon.isEgg) "No HP, Egg" else AccessibilityHelpers.hpDescription(mon.currentHp, mon.maxHp)
        holder.hpLabel.setTextColor(hpColor)
        holder.hpMeter.setHp(mon.currentHp, mon.maxHp)
        holder.expLabel.text = if (mon.isEgg) "" else "EXP ${formatExp(mon.experience)}"

        val nature = NatureTable.get(mon.nature)
        val item = resolveHeldItem(mon.heldItem, gameId, pack)
        val isHns = !pack.allowGlobalFallback || pack.id.startsWith("hns")
        holder.nature.text = "Nature  ${nature.formattedDescription}"
        holder.heldItem.text = if (!mon.heldItemKnown) {
            "Held item  Unavailable"
        } else if (mon.heldItem <= 0) {
            "Held item  None"
        } else if (isHns) {
            "Held item  ${item.name} (unverified)"
        } else {
            "Held item  ${item.name}"
        }
        holder.ability.text = "Declared ability  ${resolveAbilityLabel(mon, knownSpecies, pack)}"
        if (pack.generation <= 2) {
            // No natures or abilities in these games, and no held items in Gen 1.
            holder.nature.text = PartySlotModel.hiddenPowerLabel(mon, pack.generation).orEmpty()
            holder.heldItem.text = PartySlotModel.gbHeldItemLabel(
                mon, pack.generation, Gen12GameSystem.forProfile(viewModel.activeProfile.value)?.itemVariant
            ).orEmpty()
            holder.ability.visibility = View.GONE
            holder.metaCard.visibility = if (pack.generation == 1) View.GONE else View.VISIBLE
        }

        val statCells = PartySlotModel.statCells(mon, pack.generation)
        holder.stats.forEachIndexed { index, stat ->
            val cell = statCells[index]
            // INVISIBLE keeps the remaining cells aligned in the 3x2 grid.
            stat.cell.visibility = if (cell == null) View.INVISIBLE else View.VISIBLE
            stat.value.text = cell?.value.orEmpty()
            stat.detail.text = cell?.detail.orEmpty()
        }
        holder.evTotal.text = PartySlotModel.statFooter(mon, pack.generation)

        holder.moves.forEachIndexed { index, moveHolder ->
            val moveId = mon.moves.getOrNull(index) ?: 0
            if (moveId <= 0) {
                moveHolder.row.visibility = View.GONE
                moveHolder.moveId = moveId
                return@forEachIndexed
            }
            val move = PartySlotModel.moveOf(mon, moveId, pack)
            val pwrText = move.powerDisplay
            val accText = if (move.accuracy > 0) "${move.accuracy}%" else "—"
            val ppMax = if (move.pp > 0) move.pp.toString() else "—"
            moveHolder.row.visibility = View.VISIBLE
            moveHolder.name.text = move.name
            moveHolder.meta.text = "PP ${mon.pp.getOrNull(index) ?: 0}/$ppMax · Pwr $pwrText · Acc $accText"
            // Only rebuild the type badge when the move or its type changes, not on every poll.
            if (moveHolder.moveId != moveId || moveHolder.type != move.type) {
                moveHolder.moveId = moveId
                moveHolder.type = move.type
                moveHolder.typeContainer.removeAllViews()
                moveHolder.typeContainer.addView(DualDexComponents.typeBadge(context, move.type))
            }
        }

        val typeCacheKey = "${pack.id}:${mon.species}:${knownSpecies != null}:$gameId"
        if (forceTypes || holder.species != mon.species || holder.typeRow.tag != typeCacheKey) {
            holder.species = mon.species
            holder.typeRow.tag = typeCacheKey
            renderTypeRow(holder.typeRow, knownSpecies?.type1, knownSpecies?.type2)
            renderDefenseSummary(holder.defenseContent, knownSpecies?.type1, knownSpecies?.type2, gameId, pack)
        }
    }

    private fun resolveAbilityLabel(
        mon: ParsedPokemon,
        knownSpecies: com.dualdex.pokemon.SpeciesInfo?,
        pack: GameDataPack
    ): String {
        if (mon.isEgg) return "—"
        if (!mon.abilitySlotKnown || knownSpecies == null) return "Unavailable"
        return when (val declared = pack.getDeclaredAbilityForSlot(knownSpecies.id, mon.abilitySlot)) {
            is DeclaredAbility.Declared -> declared.name
            DeclaredAbility.EmptySlot -> "Slot ${mon.abilitySlot + 1} (Empty)"
            DeclaredAbility.Absent -> "Slot ${mon.abilitySlot + 1}"
        }
    }

    private fun formatExp(exp: Long): String =
        java.text.NumberFormat.getIntegerInstance(java.util.Locale.US).format(exp.coerceAtLeast(0L))

    private fun renderTypeRow(row: ViewGroup, type1: PokemonType?, type2: PokemonType?) {
        row.removeAllViews()
        if (type1 == null) {
            row.addView(TextView(context).apply {
                text = "Type unavailable"
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = DualDexTheme.Type.compact
            })
            return
        }
        row.addView(DualDexComponents.typeBadge(context, type1))
        type2?.let { row.addView(DualDexComponents.typeBadge(context, it)) }
    }

    private fun renderDefenseSummary(
        container: LinearLayout,
        type1: PokemonType?,
        type2: PokemonType?,
        gameId: Int,
        pack: com.dualdex.pokemon.GameDataPack
    ) {
        container.removeAllViews()
        if (type1 == null) {
            container.addView(TextView(context).apply {
                text = "Type defenses unavailable (unresolved species)"
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = DualDexTheme.Type.meta
            })
            return
        }
        val profile = TypeChart.getDefenseProfile(
            type1,
            type2,
            steelResistsGhostDark = gameId == 6,
            pack = pack
        )
        addDefenseRow(container, "Weak", profile.weaknesses4x + profile.weaknesses2x)
        addDefenseRow(container, "Resists", profile.resistancesHalf + profile.resistancesQuarter)
        addDefenseRow(container, "Immune", profile.immunities)
        if (container.childCount == 0) {
            container.addView(TextView(context).apply {
                text = "No special type modifiers"
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = DualDexTheme.Type.meta
            })
        }
    }

    private fun addDefenseRow(container: LinearLayout, label: String, types: List<PokemonType>) {
        if (types.isEmpty()) return
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, context.dp(DualDexTheme.Spacing.tight), 0, 0)
        }
        row.addView(TextView(context).apply {
            text = label
            setTextColor(DualDexTheme.Color.textSecondary)
            textSize = DualDexTheme.Type.meta
        }, LinearLayout.LayoutParams(context.dp(56), LinearLayout.LayoutParams.WRAP_CONTENT))
        // Up to 11 weaknesses/resistances: wrap onto extra rows instead of clipping narrow rails.
        val tight = context.dp(DualDexTheme.Spacing.tight)
        val badges = WrappingChipLayout(context, tight, tight)
        types.forEach { type -> badges.addView(DualDexComponents.typeBadge(context, type)) }
        row.addView(badges, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        container.addView(row)
    }

    /** Horizontal wrapping layout for badges/chips so items flow to extra rows on narrow screens. */
    private class WrappingChipLayout(
        context: Context,
        private val hGap: Int,
        private val vGap: Int
    ) : ViewGroup(context) {

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val widthMode = MeasureSpec.getMode(widthMeasureSpec)
            val availWidth = (MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight).coerceAtLeast(0)
            val hasWidthBound = widthMode != MeasureSpec.UNSPECIFIED
            val childWSpec = if (hasWidthBound) {
                MeasureSpec.makeMeasureSpec(availWidth, MeasureSpec.AT_MOST)
            } else {
                widthMeasureSpec
            }
            val childHSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)

            var totalWidth = 0
            var totalHeight = 0
            var lineWidth = 0
            var lineHeight = 0

            for (i in 0 until childCount) {
                val child = getChildAt(i)
                if (child.visibility == View.GONE) continue
                child.measure(childWSpec, childHSpec)
                val cw = child.measuredWidth
                val ch = child.measuredHeight
                if (hasWidthBound && lineWidth > 0 && lineWidth + hGap + cw > availWidth) {
                    totalWidth = maxOf(totalWidth, lineWidth)
                    totalHeight += lineHeight + vGap
                    lineWidth = cw
                    lineHeight = ch
                } else {
                    lineWidth = if (lineWidth == 0) cw else lineWidth + hGap + cw
                    lineHeight = maxOf(lineHeight, ch)
                }
            }
            if (lineWidth > 0 || lineHeight > 0) {
                totalWidth = maxOf(totalWidth, lineWidth)
                totalHeight += lineHeight
            }
            setMeasuredDimension(
                resolveSize(totalWidth + paddingLeft + paddingRight, widthMeasureSpec),
                resolveSize(totalHeight + paddingTop + paddingBottom, heightMeasureSpec)
            )
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val availWidth = (r - l) - paddingLeft - paddingRight
            var y = paddingTop
            var i = 0
            while (i < childCount) {
                var lineWidth = 0
                var lineHeight = 0
                var lineEnd = i
                while (lineEnd < childCount) {
                    val child = getChildAt(lineEnd)
                    if (child.visibility == View.GONE) {
                        lineEnd++
                        continue
                    }
                    val cw = child.measuredWidth
                    val ch = child.measuredHeight
                    if (lineWidth > 0 && lineWidth + hGap + cw > availWidth) break
                    lineWidth = if (lineWidth == 0) cw else lineWidth + hGap + cw
                    lineHeight = maxOf(lineHeight, ch)
                    lineEnd++
                }
                var x = paddingLeft
                for (j in i until lineEnd) {
                    val child = getChildAt(j)
                    if (child.visibility == View.GONE) continue
                    val cw = child.measuredWidth
                    val ch = child.measuredHeight
                    val childTop = y + (lineHeight - ch) / 2
                    child.layout(x, childTop, x + cw, childTop + ch)
                    x += cw + hGap
                }
                if (lineHeight > 0) y += lineHeight + vGap
                i = lineEnd
            }
        }
    }

    companion object {
        fun resolveSelectorEmptyLabel(trust: RuntimeRomTrust): String = when {
            trust.hasActiveRom && !trust.mayReadLiveMemory -> RomCompatibilityMessages.badge(trust.status)
            trust.hasActiveRom -> "Waiting for party data"
            else -> "No game loaded"
        }

        fun resolveDetailEmptyState(trust: RuntimeRomTrust): Pair<String, String> = when {
            trust.hasActiveRom && !trust.mayReadLiveMemory ->
                RomCompatibilityMessages.badge(trust.status) to RomCompatibilityMessages.detail(trust.status)
            trust.hasActiveRom ->
                "Waiting for party data" to "Party data will appear when it can be read from the running game."
            else ->
                "No game loaded" to "Party data will appear when a supported game is running."
        }
    }
}

/**
 * Vanilla Emerald (1), FireRed (2) and Ghost Grey (6) keep the Gen III item table. Unbound (9) is not
 * pokeemerald-expansion either; [resolveHeldItem] uses its exact identity mapping.
 */
internal fun usesExpansionItems(gameId: Int): Boolean = gameId !in setOf(1, 2, 6, UNBOUND_GAME_ID)

private const val UNBOUND_GAME_ID = 9

/**
 * Both party screens resolve CFRU held items through the exact Unbound pack, which the registry only
 * selects for the exact ROM hash; any other Unbound build keeps an ID placeholder.
 */
internal fun resolveHeldItem(itemId: Int, gameId: Int, pack: GameDataPack): ItemDatabase.ItemInfo = when {
    gameId != UNBOUND_GAME_ID -> ItemDatabase.get(itemId, isExpansion = usesExpansionItems(gameId))
    pack === UnboundDataPack || itemId <= 0 -> UnboundDataPack.getItem(itemId)
    else -> ItemDatabase.ItemInfo(itemId, "Item #$itemId")
}

/**
 * Item name for the training sheet's Everstone and evolution-item checks. Gen III packs always use the
 * Gen III item table, because [usesExpansionItems] does not list LeafGreen, Ruby or Sapphire.
 */
internal fun trainingItemName(itemId: Int, gameId: Int, pack: GameDataPack): String =
    (pack as? RuntimeRomDataPack)?.getItemName(itemId)
        ?: if (pack.generation == 3) ItemDatabase.get(itemId).name else resolveHeldItem(itemId, gameId, pack).name
