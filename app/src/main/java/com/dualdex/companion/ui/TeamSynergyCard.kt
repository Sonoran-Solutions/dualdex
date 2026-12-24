package com.dualdex.companion.ui

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.dualdex.companion.CompanionViewModel
import com.dualdex.pokemon.GameDataPack
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.pokemon.PokemonType
import com.dualdex.pokemon.hns.HnsChallengeSettingsSnapshot
import com.dualdex.team.TeamSynergyAnalyzer
import com.dualdex.team.TeamSynergyReport

/**
 * Collapsible inline Team Synergy card for the Party screen (no dialog, so #178 does not apply).
 * [bind] is safe to call on every party poll: it only re-analyzes when an input changed.
 */
internal class TeamSynergyCard(context: Context) : LinearLayout(context) {

    /** The parts of a party member the audit reads; HP, PP and EXP changes must not rebuild it. */
    private data class MemberKey(
        val counted: Boolean,
        val species: Int,
        val abilitySlot: Int?,
        val nickname: String,
        val moves: List<Int>
    )

    private data class BindKey(
        val members: List<MemberKey>,
        val pack: GameDataPack,
        /** Some packs hydrate in place when a ROM is bound, so pack identity alone is not enough. */
        val bindingGeneration: Long,
        val abilitiesTrusted: Boolean,
        val typesAltered: Boolean
    )

    private val tight = context.dp(DualDexTheme.Spacing.tight)
    private val compact = context.dp(DualDexTheme.Spacing.compact)
    private val toggle: TextView
    private val content = LinearLayout(context).apply {
        orientation = VERTICAL
        visibility = View.GONE
        setPadding(0, compact, 0, tight)
    }
    private var expanded = false
    private var lastKey: BindKey? = null
    private var report: TeamSynergyReport = TeamSynergyReport.empty()

    init {
        orientation = VERTICAL
        background = DualDexComponents.pixelFrameBackground(context, fillColor = DualDexTheme.Color.surface)
        setPadding(compact, tight, compact, tight)
        toggle = DualDexComponents.smallButton(context, "Team Synergy") {
            expanded = !expanded
            content.visibility = if (expanded) View.VISIBLE else View.GONE
            updateToggle()
        }
        addView(toggle, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        updateToggle()
    }

    fun bind(
        party: List<ParsedPokemon>,
        visual: CompanionViewModel.SessionVisualSnapshot,
        challenge: HnsChallengeSettingsSnapshot?
    ) {
        val key = BindKey(
            members = party.map {
                MemberKey(
                    counted = it.isValid && !it.isEmpty && !it.isEgg,
                    species = it.species,
                    abilitySlot = it.abilitySlot.takeIf { _ -> it.abilitySlotKnown },
                    nickname = it.nickname,
                    moves = it.moves.toList()
                )
            },
            pack = visual.pack,
            bindingGeneration = visual.iconBindingGeneration,
            abilitiesTrusted = challenge?.txRandomAbilities?.observedFlag != true,
            typesAltered = challenge?.txRandomType?.observedFlag == true ||
                challenge?.txRandomTypeEffectiveness?.observedFlag == true ||
                challenge?.txModeFairyTypes?.observedFlag == false
        )
        if (key == lastKey) return
        lastKey = key
        report = TeamSynergyAnalyzer.analyze(party, visual.pack, key.abilitiesTrusted)
        renderContent(key)
        updateToggle()
    }

    private fun updateToggle() {
        val count = report.displayAlerts.size
        val status = when {
            report.isEmpty -> "no party data"
            count == 0 -> "no alerts"
            count == 1 -> "1 alert"
            else -> "$count alerts"
        }
        toggle.text = "Team Synergy · $status ${if (expanded) "▴" else "▾"}"
        toggle.contentDescription = "Team Synergy, $status, ${if (expanded) "expanded" else "collapsed"}"
    }

    private fun renderContent(key: BindKey) {
        content.removeAllViews()
        if (report.isEmpty) {
            addLine(
                if (report.unresolvedCount > 0) {
                    "Team audit unavailable: the active data pack cannot identify these party members."
                } else {
                    "No party members to audit yet. Eggs and empty slots are skipped."
                }
            )
            return
        }
        if (key.typesAltered) {
            addLine("This run changes type rules. The audit uses the game's standard types.", DualDexTheme.Color.warning)
        }
        if (report.unresolvedCount > 0) {
            addLine("${report.unresolvedCount} party member(s) skipped: typing not known.", DualDexTheme.Color.warning)
        }

        addHeading("DEFENSE ALERTS")
        val alerts = report.displayAlerts
        if (alerts.isEmpty()) addLine("No shared, 4x or unresisted weaknesses.")
        alerts.forEach { alert ->
            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, tight, 0, 0)
            }
            row.addView(DualDexComponents.typeBadge(context, alert.attackType))
            row.addView(
                line("${alert.kind.label}: ${alert.message}"),
                LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = compact }
            )
            content.addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }

        addHeading("OFFENSIVE GAPS")
        val gaps = report.unaddressedTypes
        when {
            report.damagingMoveCount == 0 -> addLine("No damaging moves to evaluate.")
            gaps.isEmpty() -> addLine("The party hits every single type super effectively.")
            else -> {
                addLine("Not hit super effectively:")
                addBadges(gaps)
            }
        }
        if (report.unaddressedWalls.isNotEmpty()) {
            addLine("Dual-type walls: " + report.unaddressedWalls.joinToString(", ") { (a, b) ->
                "${a.displayName}/${b.displayName}"
            })
        }

        addHeading("SUGGESTED TYPES")
        if (report.recommendations.isEmpty()) addLine("No typing clearly improves this party.")
        report.recommendations.forEach { addLine(it.summary) }

        val unknownAbilities = report.members.count { it.ability == null }
        addLine(
            if (unknownAbilities == 0) "Includes declared abilities."
            else "Ability not known for $unknownAbilities of ${report.members.size}; those use typing only."
        )
    }

    private fun addHeading(text: String) {
        content.addView(
            DualDexComponents.microLabel(context, text).apply { isAccessibilityHeading = true },
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = compact }
        )
    }

    private fun addBadges(types: List<PokemonType>) {
        val flow = ChipFlowLayout(context, hGap = tight, vGap = tight)
        types.forEach { flow.addView(DualDexComponents.typeBadge(context, it)) }
        content.addView(flow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = tight
        })
    }

    private fun addLine(text: String, color: Int = DualDexTheme.Color.textSecondary) {
        content.addView(line(text, color), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = tight
        })
    }

    private fun line(text: String, color: Int = DualDexTheme.Color.textSecondary): TextView = TextView(context).apply {
        this.text = text
        setTextColor(color)
        textSize = DualDexTheme.Type.compact
    }
}
