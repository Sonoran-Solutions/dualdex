package com.dualdex.companion.ui

import android.content.Context
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.dualdex.pokemon.GameDataPack
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.pokemon.PokemonType
import com.dualdex.pokemon.hns.HnsChallengeSettingsSnapshot
import com.dualdex.romhack.RomHackProfile
import com.dualdex.tactics.DefensiveTypeRow
import com.dualdex.tactics.OffensiveTypeRow
import com.dualdex.tactics.TeamMatrixCache
import com.dualdex.tactics.TeamMatrixOutcome
import com.dualdex.tactics.TeamMatrixRequest
import com.dualdex.tactics.TeamTypeMatrix
import com.dualdex.tactics.TeamTypeMatrixAnalyzer

/** One focusable row per type of the active chart; activating a row names the members behind it. */
internal class TeamTypeMatrixView(context: Context) : LinearLayout(context) {
    private class RowHolder(val type: PokemonType, val root: LinearLayout, val cells: List<TextView>, val detail: TextView) {
        var open = false
    }

    private val summary = tacticsText(context).apply { typeface = Typeface.DEFAULT_BOLD }
    private val header = cellRow().apply {
        // The rows spell every column out, so TalkBack does not need the abbreviations.
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        addView(cell("Type", DualDexTheme.Color.textSecondary), weighted(TYPE_WEIGHT))
        COLUMNS.forEach { addView(cell(it, DualDexTheme.Color.textSecondary), weighted(1f)) }
    }
    private val table = LinearLayout(context).apply { orientation = VERTICAL }
    private val rows = ArrayList<RowHolder>()
    private val cache = TeamMatrixCache()
    private var shown: TeamMatrixOutcome? = null
    private var rendered: TeamTypeMatrix? = null

    init {
        orientation = VERTICAL
        addView(summary)
        addView(header, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(table)
        header.visibility = View.GONE
    }

    fun bind(request: TeamMatrixRequest) {
        val outcome = cache.get(request)
        if (outcome == shown) return
        shown = outcome
        val matrix = (outcome as? TeamMatrixOutcome.Ready)?.matrix
        rendered = matrix
        header.visibility = if (matrix == null) View.GONE else View.VISIBLE
        table.visibility = header.visibility
        when (outcome) {
            is TeamMatrixOutcome.Unavailable -> summary.setTextIfChanged(outcome.reason)
            is TeamMatrixOutcome.Ready -> render(outcome.matrix, outcome.scope)
        }
    }

    private fun render(matrix: TeamTypeMatrix, scope: String) {
        val uncovered = matrix.offensiveGaps
        summary.setTextIfChanged((listOf(scope) + matrix.gapMessages.ifEmpty { listOf("No shared unresisted weakness") } +
            if (uncovered.isEmpty()) "Super-effective moves cover every type"
            else "No super-effective move against: ${uncovered.joinToString(", ") { it.displayName }}").joinToString("\n"))

        // Rebuilt only when the chart itself changes, so focus and open rows survive HP polling.
        if (rows.map { it.type } != matrix.defense.map { it.type }) {
            table.removeAllViews()
            rows.clear()
            matrix.defense.forEach { rows += createRow(it.type) }
        }
        rows.forEachIndexed { i, holder -> bindRow(holder, matrix.defense[i], matrix.offense[i]) }
    }

    private fun createRow(type: PokemonType): RowHolder {
        val cells = COLUMNS.map { cell("", DualDexTheme.Color.textPrimary) }
        val row = cellRow().apply {
            minimumHeight = context.dp(DualDexTheme.Spacing.touchTarget)
            background = DualDexComponents.controlBackground(context, DualDexButtonStyle.GHOST, selected = false)
            isClickable = true
            isFocusable = true
            isFocusableInTouchMode = false
            addView(LinearLayout(context).apply {
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                addView(DualDexComponents.typeBadge(context, type))
            }, weighted(TYPE_WEIGHT))
            cells.forEach { addView(it, weighted(1f)) }
        }
        val detail = tacticsText(context, DualDexTheme.Color.textSecondary, DualDexTheme.Type.compact).apply {
            visibility = View.GONE
        }
        table.addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        table.addView(detail)
        val holder = RowHolder(type, row, cells, detail)
        row.setOnClickListener {
            holder.open = !holder.open
            detail.visibility = if (holder.open) View.VISIBLE else View.GONE
            rendered?.let { matrix ->
                val index = rows.indexOf(holder)
                if (index in matrix.defense.indices) bindRow(holder, matrix.defense[index], matrix.offense[index])
            }
        }
        return holder
    }

    private fun bindRow(holder: RowHolder, defense: DefensiveTypeRow, offense: OffensiveTypeRow) {
        val hitters = offense.superEffectiveMembers
        val counts = listOf(
            defense.weak4x, defense.weak2x, defense.neutral, defense.resistHalf, defense.resistQuarter, defense.immune, hitters.size
        )
        holder.cells.forEachIndexed { i, view ->
            view.setTextIfChanged(if (counts[i] == 0) "·" else counts[i].toString())
            view.setTextColor(when {
                counts[i] == 0 -> DualDexTheme.Color.textDisabled
                i <= 1 -> DualDexTheme.Color.danger
                i == 2 -> DualDexTheme.Color.textPrimary
                else -> DualDexTheme.Color.success
            })
        }
        val name = holder.type.displayName
        holder.root.contentDescription = "$name attacks: ${defense.weak4x} four times weak, ${defense.weak2x} weak, " +
            "${defense.neutral} neutral, ${defense.resistHalf} resist, ${defense.resistQuarter} double resist, " +
            "${defense.immune} immune. ${hitters.size} of your team hit $name super effectively. " +
            if (holder.open) "Expanded. Tap to collapse" else "Collapsed. Tap for members"
        holder.detail.setTextIfChanged(
            "Takes: " + defense.taken.joinToString(", ") { (member, multiplier) -> "$member ${formatMultiplier(multiplier)}" } +
                (if (defense.abilityAssumptions.isEmpty()) "" else "\n${TeamTypeMatrixAnalyzer.ABILITY_DISCLAIMER}: " +
                    defense.abilityAssumptions.joinToString(", ") {
                        "${it.member} ${formatMultiplier(it.multiplier)} with ${it.ability}"
                    }) +
                "\nHits it hard: " + hitters.ifEmpty { listOf("nobody") }.joinToString(", ")
        )
    }

    private fun formatMultiplier(value: Double): String =
        (if (value == value.toLong().toDouble()) value.toLong().toString() else value.toString()) + "×"

    private fun cellRow() = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    private fun cell(text: String, color: Int) = tacticsText(context, color).apply {
        this.text = text
        gravity = Gravity.CENTER
        isSingleLine = true
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun weighted(weight: Float) = LayoutParams(0, LayoutParams.WRAP_CONTENT, weight)

    private companion object {
        const val TYPE_WEIGHT = 2.6f
        val COLUMNS = listOf("4×", "2×", "1×", "½×", "¼×", "0×", "Hits")
    }
}

/** Party tab "Team synergy" section; computes nothing while collapsed. */
internal class TeamSynergyView(context: Context) : LinearLayout(context) {
    private val matrixView = TeamTypeMatrixView(context)
    private val section = TacticsSectionView(context, "Team Synergy") { render() }
    private var request: TeamMatrixRequest? = null
    private var healthyOnly = true

    init {
        orientation = VERTICAL
        section.body.addView(DualDexComponents.segmentedControl(context, listOf("Live (healthy)", "Full roster")) { index ->
            healthyOnly = index == 0
            render()
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = context.dp(DualDexTheme.Spacing.compact)
        })
        section.body.addView(matrixView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(section, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    fun bind(party: List<ParsedPokemon>, profile: RomHackProfile, pack: GameDataPack, settings: HnsChallengeSettingsSnapshot?) {
        request = TeamMatrixRequest(party, profile, pack, settings, healthyOnly)
        visibility = if (party.any { it.isValid && !it.isEmpty && !it.isEgg }) View.VISIBLE else View.GONE
        render()
    }

    private fun render() {
        if (section.isExpanded) request?.let { matrixView.bind(it.copy(healthyOnly = healthyOnly)) }
    }
}
