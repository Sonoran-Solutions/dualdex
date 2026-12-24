package com.dualdex.companion.ui

import android.content.Context
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.dualdex.pokemon.PokemonType
import com.dualdex.tactics.CritModel
import com.dualdex.tactics.KoPlannerAssumptions
import com.dualdex.tactics.KoPlannerAttack
import com.dualdex.tactics.ResidualStatus
import com.dualdex.tactics.ResidualWeather
import com.dualdex.tactics.SwitchInAssessment
import com.dualdex.tactics.SwitchInHazards
import com.dualdex.tactics.SwitchInReport
import com.dualdex.tactics.SwitchInTier
import com.dualdex.tactics.TeamMatrixRequest
import com.dualdex.tactics.TurnResidualConfig

/**
 * Collapsible inline section: one 48dp header row, and nothing else until it is opened. Rendered in
 * the view hierarchy, so it is safe on the Display 1 presentation (#178).
 */
internal class TacticsSectionView(
    context: Context,
    private val title: String,
    private val onExpandedChanged: (Boolean) -> Unit = {}
) : LinearLayout(context) {
    var isExpanded = false
        private set
    val body = LinearLayout(context).apply {
        orientation = VERTICAL
        visibility = View.GONE
        background = DualDexComponents.surface(context)
        val horizontal = context.dp(DualDexTheme.Spacing.standard)
        val vertical = context.dp(DualDexTheme.Spacing.compact)
        setPadding(horizontal, vertical, horizontal, vertical)
    }
    private val toggle = TextView(context).apply {
        setTextColor(DualDexTheme.Color.textSecondary)
        textSize = DualDexTheme.Type.compact
        typeface = Typeface.DEFAULT_BOLD
        isSingleLine = true
    }
    private val header = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = context.dp(DualDexTheme.Spacing.touchTarget)
        val tight = context.dp(DualDexTheme.Spacing.tight)
        setPadding(tight, tight, tight, tight)
        background = DualDexComponents.controlBackground(context, DualDexButtonStyle.GHOST, selected = false)
        isClickable = true
        isFocusable = true
        isFocusableInTouchMode = false
        addView(DualDexComponents.sectionTitle(context, title), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        addView(toggle)
        setOnClickListener {
            isExpanded = !isExpanded
            applyExpansion()
            onExpandedChanged(isExpanded)
        }
    }

    init {
        orientation = VERTICAL
        addView(header, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(body, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dp(DualDexTheme.Spacing.tight)
        })
        applyExpansion()
    }

    private fun applyExpansion() {
        body.visibility = if (isExpanded) View.VISIBLE else View.GONE
        toggle.text = if (isExpanded) "Hide ▴" else "Show ▾"
        header.contentDescription = if (isExpanded) "$title, expanded. Tap to collapse" else "$title, collapsed. Tap to expand"
    }
}

internal fun tacticsText(context: Context, color: Int = DualDexTheme.Color.textPrimary, size: Float = DualDexTheme.Type.meta): TextView =
    TextView(context).apply {
        setTextColor(color)
        textSize = size
        setPadding(0, context.dp(2), 0, context.dp(2))
    }

/** Avoids relayout and repeated TalkBack announcements when a 10 Hz poll changes nothing. */
internal fun TextView.setTextIfChanged(value: String) {
    if (text.toString() != value) text = value
}

private fun tacticsChips(context: Context): ChipFlowLayout =
    ChipFlowLayout(context, hGap = context.dp(DualDexTheme.Spacing.tight), vGap = context.dp(DualDexTheme.Spacing.tight))

private fun TextView.bindChip(label: String, active: Boolean, description: String) {
    setTextIfChanged(label)
    if (contentDescription?.toString() != description) contentDescription = description
    if (tag != active) {
        tag = active
        background = DualDexComponents.controlBackground(context, DualDexButtonStyle.SECONDARY, selected = active)
    }
}

data class KoPlannerInput(
    val attacks: List<KoPlannerAttack>,
    val currentHp: Int,
    val maxHp: Int,
    val defenderTypes: List<PokemonType>,
    val generation: Int,
    /** Rock effectiveness against the defender, for Stealth Rock. */
    val rockEffectiveness: Double,
    val visibleStatus: ResidualStatus = ResidualStatus.NONE,
    val rollsAreCritical: Boolean = false,
    /** True when the calculator only estimates these rolls, so the odds inherit that estimate. */
    val rollsAreEstimated: Boolean = false
)

/**
 * Everything the planner's text depends on; equality decides whether to render again. The critical
 * rolls belong here because stat stages can change them while the normal rolls stay the same.
 */
internal data class KoPlannerRenderState(
    val input: KoPlannerInput,
    val assumptions: KoPlannerAssumptions,
    /** Null while critical hits are ignored. */
    val critDenominator: Int?,
    /** Null when critical hits are ignored or their rolls are unavailable. */
    val critRolls: List<Int>?
) {
    fun lines(config: TurnResidualConfig): List<String> {
        val crit = if (critDenominator != null && critRolls != null) CritModel(critRolls, 1, critDenominator) else null
        return input.attacks.map { it.describe(input.currentHp, input.maxHp, config, crit) }
            .ifEmpty { listOf("No exact damage rolls are available for this matchup.") }
    }
}

/** What-if controls plus one exact KO line per attack. */
internal class KoPlannerView(
    context: Context,
    /** Off for a foe that is already on the field and past its entry damage. */
    private val entryHazards: Boolean,
    /** Critical rolls for the only bound attack; null hides the crit control. */
    private val critRolls: (() -> List<Int>?)? = null
) : LinearLayout(context) {
    private var assumptions = KoPlannerAssumptions()
    private var critDenominatorIndex = 0
    private var input: KoPlannerInput? = null
    private var rendered: KoPlannerRenderState? = null

    private val results = LinearLayout(context).apply { orientation = VERTICAL }
    private val footnote = tacticsText(context, DualDexTheme.Color.textSecondary, DualDexTheme.Type.compact)
    private val itemChip = chip { assumptions = assumptions.nextItem(it.generation) }
    private val weatherChip = chip { assumptions = assumptions.nextWeather() }
    private val statusChip = chip { assumptions = assumptions.nextStatus(assumptions.status ?: it.visibleStatus) }
    private val rockChip = chip { assumptions = assumptions.copy(stealthRock = !assumptions.stealthRock) }
    private val spikesChip = chip { assumptions = assumptions.nextSpikes() }
    private val sturdyChip = chip { assumptions = assumptions.copy(sturdy = !assumptions.sturdy) }
    private val critChip = chip { critDenominatorIndex = (critDenominatorIndex + 1) % CRIT_DENOMINATORS.size }

    init {
        orientation = VERTICAL
        addView(results)
        addView(tacticsText(context, DualDexTheme.Color.textSecondary, DualDexTheme.Type.compact).apply {
            text = "What-if conditions (your assumptions, not read from the target)"
        })
        addView(tacticsChips(context).apply {
            listOf(itemChip, weatherChip, statusChip, rockChip, spikesChip, sturdyChip, critChip).forEach(::addView)
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(footnote)
    }

    private fun chip(change: (KoPlannerInput) -> Unit): TextView = DualDexComponents.smallButton(context, "") {
        input?.let {
            change(it)
            render(it)
        }
    }

    fun bind(next: KoPlannerInput?) {
        input = next
        if (next == null) {
            rendered = null
            showLines(listOf("No exact damage rolls are available for this matchup."))
            footnote.visibility = View.GONE
        } else {
            render(next)
        }
    }

    private fun render(input: KoPlannerInput) {
        val critDenominator = CRIT_DENOMINATORS[critDenominatorIndex].takeIf { critRolls != null && !input.rollsAreCritical }
        val crits = critDenominator?.let { critRolls?.invoke() }?.takeIf { it.isNotEmpty() }
        val state = KoPlannerRenderState(input, assumptions, critDenominator, crits)
        if (state == rendered) return
        rendered = state

        val config = assumptions.toConfig(
            input.generation, input.defenderTypes, input.rockEffectiveness, input.visibleStatus, entryHazards
        )
        bindChips(input, config.status, critDenominator)
        showLines(state.lines(config))
        // The odds text would describe nothing if every attack is single-turn only.
        footnote.visibility = if (input.attacks.any { it.repeatable }) View.VISIBLE else View.GONE
        footnote.setTextIfChanged(buildString {
            if (input.rollsAreEstimated) append("The damage rolls are calculator estimates. ")
            append("Exact odds from ${input.currentHp}/${input.maxHp} HP if the same move hits every turn, residual effects included. ")
            append(when {
                input.rollsAreCritical -> "Every hit is critical."
                critDenominator == null -> "Critical hits are ignored."
                crits == null -> "Critical rolls are unavailable, so critical hits are ignored."
                else -> "Includes a 1/$critDenominator critical-hit chance."
            })
            append(" Side effects of the move are not applied.")
            val rules = config.assumptionLabels()
            if (rules.isNotEmpty()) append("\nAssumes: ${rules.joinToString("; ")}.")
        })
    }

    private fun bindChips(input: KoPlannerInput, status: ResidualStatus, critDenominator: Int?) {
        val item = assumptions.item
        itemChip.bindChip("Item: ${item.label}", item.ordinal != 0, "Assumed held item: ${item.label}. Tap to change")
        val weather = when (assumptions.weather) {
            ResidualWeather.NONE -> "none"
            ResidualWeather.SANDSTORM -> "Sandstorm"
            ResidualWeather.HAIL -> "Hail"
        }
        weatherChip.bindChip("Chip weather: $weather", weather != "none", "Assumed damaging weather: $weather. Tap to change")
        val statusName = status.name.lowercase()
        val source = if (assumptions.status == null) "Visible" else "Assumed"
        statusChip.bindChip("Status: $statusName", status != ResidualStatus.NONE, "$source damaging status: $statusName. Tap to change")
        rockChip.visibility = if (entryHazards && input.generation >= 4) View.VISIBLE else View.GONE
        rockChip.bindChip("Stealth Rock", assumptions.stealthRock, "Stealth Rock, ${onOff(assumptions.stealthRock)}. Tap to toggle")
        spikesChip.visibility = if (entryHazards) View.VISIBLE else View.GONE
        spikesChip.bindChip("Spikes: ${assumptions.spikesLayers}", assumptions.spikesLayers > 0,
            "Spikes layers: ${assumptions.spikesLayers}. Tap to change")
        sturdyChip.visibility = if (input.generation >= 5) View.VISIBLE else View.GONE
        sturdyChip.bindChip("Sturdy", assumptions.sturdy, "Assumed Sturdy ability, ${onOff(assumptions.sturdy)}. Tap to toggle")
        critChip.visibility = if (critRolls != null && !input.rollsAreCritical) View.VISIBLE else View.GONE
        val critText = critDenominator?.let { "1/$it" } ?: "ignored"
        critChip.bindChip("Crits: $critText", critDenominator != null, "Critical-hit chance: $critText. Tap to change")
    }

    private fun showLines(lines: List<String>) {
        while (results.childCount < lines.size) {
            results.addView(tacticsText(context).apply { typeface = Typeface.DEFAULT_BOLD })
        }
        for (i in 0 until results.childCount) {
            val view = results.getChildAt(i) as TextView
            view.visibility = if (i < lines.size) View.VISIBLE else View.GONE
            lines.getOrNull(i)?.let(view::setTextIfChanged)
        }
    }

    private companion object {
        val CRIT_DENOMINATORS: List<Int?> = listOf(null, 24, 16, 8, 2)
    }
}

private fun onOff(value: Boolean) = if (value) "on" else "off"

/** Ranked switch-in danger list with the player's own hazard toggles. */
internal class SwitchInDangerView(context: Context, private val onHazardsChanged: () -> Unit) : LinearLayout(context) {
    var hazards = SwitchInHazards()
        private set
    private val basis = tacticsText(context, DualDexTheme.Color.accent, DualDexTheme.Type.compact).apply {
        typeface = Typeface.DEFAULT_BOLD
    }
    private val rows = LinearLayout(context).apply { orientation = VERTICAL }
    private val assumptions = tacticsText(context, DualDexTheme.Color.textSecondary, DualDexTheme.Type.compact)
    private val rockChip = DualDexComponents.smallButton(context, "") {
        hazards = hazards.copy(stealthRock = !hazards.stealthRock)
        bindHazards()
        onHazardsChanged()
    }
    private val spikesChip = DualDexComponents.smallButton(context, "") {
        hazards = hazards.copy(spikesLayers = (hazards.spikesLayers + 1) % 4)
        bindHazards()
        onHazardsChanged()
    }

    init {
        orientation = VERTICAL
        addView(basis)
        addView(rows)
        addView(tacticsChips(context).apply {
            addView(rockChip)
            addView(spikesChip)
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(assumptions)
        bindHazards()
    }

    fun setGeneration(generation: Int) {
        rockChip.visibility = if (generation >= 4) View.VISIBLE else View.GONE
        if (generation < 4 && hazards.stealthRock) {
            hazards = hazards.copy(stealthRock = false)
            bindHazards()
        }
    }

    private fun bindHazards() {
        rockChip.bindChip("Rocks on your side", hazards.stealthRock,
            "Stealth Rock on your side, ${onOff(hazards.stealthRock)}. Tap to toggle")
        spikesChip.bindChip("Spikes on your side: ${hazards.spikesLayers}", hazards.spikesLayers > 0,
            "Spikes layers on your side: ${hazards.spikesLayers}. Tap to change")
    }

    /** A null [report] shows [emptyText] instead of any earlier matchup's rows. */
    fun bind(report: SwitchInReport?, emptyText: String) {
        basis.setTextIfChanged(when {
            report == null -> emptyText
            report.assessments.isEmpty() -> "No healthy benched Pokémon to switch in."
            else -> report.basis
        })
        val list = report?.assessments.orEmpty()
        assumptions.visibility = if (list.isEmpty()) View.GONE else View.VISIBLE
        report?.let { assumptions.setTextIfChanged(it.assumptions) }
        while (rows.childCount < list.size) rows.addView(tacticsText(context).apply {
            setPadding(0, context.dp(DualDexTheme.Spacing.tight), 0, context.dp(DualDexTheme.Spacing.tight))
        })
        for (i in 0 until rows.childCount) {
            val row = rows.getChildAt(i) as TextView
            val item = list.getOrNull(i)
            row.visibility = if (item == null) View.GONE else View.VISIBLE
            if (item == null) continue
            row.setTextIfChanged(describe(item))
            row.setTextColor(tierColor(item.tier))
        }
    }

    private fun describe(item: SwitchInAssessment): String = buildString {
        append(item.name).append(" · ").append(item.tier?.label ?: "Unclear")
        item.revengeKo?.let { append(" · ${it.label} (${it.moveName})") }
        val threat = item.worstThreat
        if (item.worstPercentOfCurrentHp != null && threat != null) {
            append("\nUp to ${if (item.usedCalculator) "" else "~"}${item.worstPercentOfCurrentHp}% of current HP from $threat")
        }
        item.note?.let { append("\n").append(it) }
    }

    private fun tierColor(tier: SwitchInTier?): Int = when (tier) {
        SwitchInTier.SAFE_WALL -> DualDexTheme.Color.success
        SwitchInTier.PIVOT_OK -> DualDexTheme.Color.textPrimary
        SwitchInTier.RISKY_2HKO -> DualDexTheme.Color.warning
        SwitchInTier.DANGER_OHKO -> DualDexTheme.Color.danger
        null -> DualDexTheme.Color.textSecondary
    }
}

/** Battle tab "Tactics" section: KO plan, switch-in danger, and team types behind one header. */
internal class BattleTacticsPanelView(context: Context, private val onRefreshRequested: () -> Unit) : LinearLayout(context) {
    enum class Tab(val title: String) { KO_PLAN("KO Plan"), SWITCH_INS("Switch-ins"), TEAM_TYPES("Team Types") }

    private var tab = Tab.KO_PLAN
    private val section = TacticsSectionView(context, "Tactics") { onRefreshRequested() }
    private val koPlanner = KoPlannerView(context, entryHazards = false)
    private val switchIns = SwitchInDangerView(context, onRefreshRequested)
    private val teamTypes = TeamTypeMatrixView(context)

    val hazards: SwitchInHazards get() = switchIns.hazards

    init {
        orientation = VERTICAL
        section.body.addView(DualDexComponents.segmentedControl(context, Tab.values().map { it.title }) { index ->
            tab = Tab.values()[index]
            applyTab()
            onRefreshRequested()
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = context.dp(DualDexTheme.Spacing.compact)
        })
        listOf(koPlanner, switchIns, teamTypes).forEach {
            section.body.addView(it, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        addView(section, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        applyTab()
    }

    /** True when [candidate] is on screen; the host skips all work for hidden tabs. */
    fun isShowing(candidate: Tab): Boolean = section.isExpanded && tab == candidate

    private fun applyTab() {
        koPlanner.visibility = if (tab == Tab.KO_PLAN) View.VISIBLE else View.GONE
        switchIns.visibility = if (tab == Tab.SWITCH_INS) View.VISIBLE else View.GONE
        teamTypes.visibility = if (tab == Tab.TEAM_TYPES) View.VISIBLE else View.GONE
    }

    fun bindKoPlan(input: KoPlannerInput?) = koPlanner.bind(input)

    fun bindSwitchIns(report: SwitchInReport?, generation: Int, emptyText: String) {
        switchIns.setGeneration(generation)
        switchIns.bind(report, emptyText)
    }

    fun bindTeamTypes(request: TeamMatrixRequest) = teamTypes.bind(request)
}
