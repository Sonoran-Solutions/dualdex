package com.dualdex.training

import com.dualdex.pokemon.DeclaredAbility
import com.dualdex.pokemon.GameDataPack
import com.dualdex.pokemon.ParsedPokemon

enum class SheetTone { NORMAL, MUTED, GOOD, WARNING }

data class SheetLine(val text: String, val tone: SheetTone = SheetTone.NORMAL)

data class SheetSection(val title: String, val lines: List<SheetLine>)

/** Android-free text of the "Training & Speed" sheet, built once from the player's own Pokémon. */
class TrainingSheetModel(
    private val mon: ParsedPokemon,
    private val pack: GameDataPack,
    private val itemName: (Int) -> String
) {
    private val training = EvTrainingPlanner.analyze(mon, pack)
    private val report = (training as? EvTrainingResult.Ready)?.report

    val sections: List<SheetSection> = listOf(evSection(), evolutionSection(), speedSection())

    /** False when EVs are unreadable, in which case there is nothing to plan a spread from. */
    val canPlanSpread: Boolean get() = report != null

    private fun evSection(): SheetSection {
        val report = report ?: return SheetSection(
            "EV BUDGET", listOf(SheetLine((training as EvTrainingResult.Unavailable).reason, SheetTone.MUTED))
        )
        val lines = mutableListOf(
            SheetLine("${report.totalEvsUsed} / ${EvCapRuleset.TOTAL_MAX} used · ${report.remainingTotalEvs} remaining")
        )
        report.stats.forEach { stat ->
            val next = stat.current.evsToNextPoint?.let { "+$it for next point" } ?: "no further points"
            val wasted = if (stat.current.wastedEvs > 0) " · ${stat.current.wastedEvs} wasted" else ""
            lines += SheetLine("${stat.stat.label} ${stat.current.value}: ${stat.ev} EVs$wasted · $next")
        }
        val wasted50 = report.stats.sumOf { it.atLevel50.wastedEvs }
        val wasted100 = report.stats.sumOf { it.atLevel100.wastedEvs }
        lines += SheetLine(
            "Wasted counts EVs adding nothing at Lv. ${report.level}. At Lv. 50: $wasted50 · at Lv. 100: $wasted100",
            SheetTone.MUTED
        )
        if (!report.matchesLiveStats) lines += SheetLine(
            "The game currently shows different stats. New EVs may not be applied until the next level-up, " +
                "or this game changes its stats.",
            SheetTone.WARNING
        )
        return SheetSection("EV BUDGET", lines)
    }

    private fun evolutionSection(): SheetSection {
        val advice = EvolutionReadinessAdvisor.advise(mon, pack, itemName)
            ?: return SheetSection("EVOLUTION", listOf(SheetLine("Not available for this slot", SheetTone.MUTED)))
        val lines = mutableListOf<SheetLine>()
        advice.everstoneWarning?.let { lines += SheetLine(it, SheetTone.WARNING) }
        if (advice.options.isEmpty()) lines += SheetLine(advice.headline, SheetTone.MUTED)
        advice.options.forEach { option ->
            lines += when (option.readiness) {
                EvolutionReadiness.READY_NOW -> SheetLine("Ready: ${option.summary}", SheetTone.GOOD)
                EvolutionReadiness.APPROACHING -> SheetLine("Soon: ${option.summary}")
                else -> SheetLine("Later: ${option.summary}", SheetTone.MUTED)
            }
        }
        return SheetSection("EVOLUTION", lines)
    }

    private fun speedSection(): SheetSection {
        val rules = SpeedRuleset.forPack(pack)
        val species = pack.getSpeciesByRomSpeciesId(mon.species)
        val paralyzed = mon.statusCondition and PARALYSIS_BIT != 0L
        val own = SpeedContext(
            item = if (mon.heldItemKnown && mon.heldItem > 0) SpeedItem.fromName(itemName(mon.heldItem)) else SpeedItem.NONE,
            paralyzed = paralyzed,
            otherStatus = mon.statusCondition != 0L && !paralyzed,
            ability = SpeedAbility.fromName((mon.declaredAbility(pack) as? DeclaredAbility.Declared)?.name),
            isDitto = species?.name.equals("Ditto", ignoreCase = true)
        )
        fun live(context: SpeedContext) = SpeedTierComparator.effectiveSpeed(mon.speed.coerceAtLeast(0), context, rules)

        val lines = mutableListOf(SheetLine("Speed now: ${live(own)}" + if (live(own) != mon.speed) " (stat ${mon.speed})" else ""))
        lines += SheetLine(
            "+1 stage: ${live(own.copy(stage = 1))} · Choice Scarf: ${live(own.copy(item = SpeedItem.CHOICE_SCARF))} · " +
                "Tailwind: ${live(own.copy(tailwind = true))} · Paralyzed: ${live(own.copy(paralyzed = true, otherStatus = false))}"
        )
        if (rules == SpeedRuleset.GEN_3) {
            lines += SheetLine("Choice Scarf and Tailwind first appear in Gen IV; shown for reference", SheetTone.MUTED)
        }
        if (own.ability != SpeedAbility.NONE && own.ability != SpeedAbility.QUICK_FEET) {
            lines += SheetLine("${own.ability.displayName} active: ${live(own.copy(abilityActive = true))}")
        }
        val report = report ?: return SheetSection("SPEED", lines)

        lines += nextTier(report, report.level, rules)
        if (report.level != 50) lines += nextTier(report, 50, rules)
        lines += SheetLine("Tiers at Lv. ${report.level}, both sides without items or boosts:", SheetTone.MUTED)
        SpeedTierComparator.benchmarks(pack, report.level).forEach { tier ->
            val examples = if (tier.examples.isEmpty()) "" else " (e.g. ${tier.examples.joinToString(", ")})"
            val result = outspeed(report, tier, report.level, rules)
            lines += SheetLine(
                "${tier.label}$examples · ${tier.speed}: ${describe(result)}",
                if (result is OutspeedResult.AlreadyFaster) SheetTone.GOOD else SheetTone.NORMAL
            )
        }
        return SheetSection("SPEED", lines)
    }

    private fun outspeed(report: EvTrainingReport, tier: SpeedBenchmark, level: Int, rules: SpeedRuleset) =
        SpeedTierComparator.evsToOutspeedBase(report, tier.baseSpeed, tier.maxInvestment, level, rules)

    private fun nextTier(report: EvTrainingReport, level: Int, rules: SpeedRuleset): SheetLine {
        val next = SpeedTierComparator.benchmarks(pack, level)
            .map { it to outspeed(report, it, level, rules) }
            .firstOrNull { it.second !is OutspeedResult.AlreadyFaster }
            ?: return SheetLine("Next tier at Lv. $level: already faster than every tier", SheetTone.GOOD)
        return SheetLine("Next tier at Lv. $level: ${next.first.label} · ${next.first.speed}: ${describe(next.second)}")
    }

    private fun describe(result: OutspeedResult): String = when (result) {
        is OutspeedResult.AlreadyFaster -> "already faster"
        is OutspeedResult.Achievable ->
            "+${result.evsNeeded} Speed EVs" + if (result.fitsBudget) "" else " (over budget; lower another stat first)"
        is OutspeedResult.UnreachableAtCurrentNatureIv -> "out of reach with this nature and IV"
    }

    /** What it takes to reach [preset], one line per stat that changes. */
    fun spreadLines(preset: EvPreset): List<SheetLine> {
        val report = report ?: return emptyList()
        val changes = EvTrainingPlanner.planSpread(report, preset.spread).deltas.filter { it.currentEv != it.targetEv }
        val lines = mutableListOf(
            SheetLine(TrainingStat.entries.filter { preset.spread[it] > 0 }.joinToString(" / ") { "${preset.spread[it]} ${it.label}" })
        )
        if (changes.isEmpty()) return lines + SheetLine("This Pokémon already has this spread", SheetTone.GOOD)
        for (delta in changes) {
            val steps = mutableListOf<String>()
            if (delta.berries > 0) steps += "-${delta.evsToReduce} EVs with ${delta.berries}× ${delta.stat.reducingBerry}"
            if (delta.evsNeeded > 0) steps += "+${delta.evsNeeded} EVs, ${battles(delta, report.rules.bestItem)}"
            lines += SheetLine(
                "${delta.stat.label}: ${steps.joinToString(", then ")} · " +
                    "stat ${signed(delta.gainAtCurrentLevel)} now, ${signed(delta.gainAtLevel50)} at Lv. 50, " +
                    "${signed(delta.gainAtLevel100)} at Lv. 100"
            )
        }
        if (pack.generation == 3 && changes.any { it.berries > 0 }) {
            lines += SheetLine("In Gen III only Emerald's berries lower EVs", SheetTone.MUTED)
        }
        return lines
    }

    private fun battles(delta: StatSpreadDelta, item: TrainingItem): String {
        val itemLabel = if (item == TrainingItem.MACHO_BRACE) "Macho Brace" else delta.stat.powerItem
        val plain = (1..3).joinToString("/") { "${EvTrainingPlanner.battlesNeeded(delta.evsNeeded, it)}" }
        val boosted = (1..3).joinToString("/") { "${EvTrainingPlanner.battlesNeeded(delta.evsNeeded, it, item, pokerus = true)}" }
        return "$plain battles at +1/+2/+3 yield ($boosted with $itemLabel and Pokérus)"
    }

    private fun signed(value: Int) = if (value >= 0) "+$value" else "$value"

    private companion object {
        const val PARALYSIS_BIT = 1L shl 6
    }
}
