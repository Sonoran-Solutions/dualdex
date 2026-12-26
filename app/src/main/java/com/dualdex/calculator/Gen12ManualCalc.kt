package com.dualdex.calculator

import com.dualdex.pokemon.gen12.RetailGbDataPack

/** The stats a Gen 1/2 manual calculation can take, with their field labels. */
enum class Gen12Stat(val label: String) {
    HP("HP"), ATK("Atk"), DEF("Def"), SPE("Spe"), SPC("Spc"), SPA("SpA"), SPD("SpD");

    companion object {
        /** The HP DV is derived from these four, in both generations. */
        val DVS = listOf(ATK, DEF, SPE, SPC)

        /** Special Stat Exp is one value even in Gen 2, where it feeds both Special stats. */
        val STAT_EXP = listOf(HP, ATK, DEF, SPE, SPC)

        /** Stats that can be typed in directly. Speed is left out: it never changes damage. */
        fun direct(ruleset: CalcRuleset): List<Gen12Stat> =
            if (ruleset == CalcRuleset.GEN1_RBY) listOf(HP, ATK, DEF, SPC) else listOf(HP, ATK, DEF, SPA, SPD)
    }
}

/** One side as typed. A blank or missing number means its default; see [Gen12ManualCalc.build]. */
data class Gen12ManualSide(
    val species: String,
    val level: String = "",
    val dvs: Map<Gen12Stat, String> = emptyMap(),
    val statExp: Map<Gen12Stat, String> = emptyMap(),
    /**
     * Stats read off the status screen; each one replaces the computed stat. That screen shows neither
     * stages nor badge boosts nor burn, so all of those (and critical hits) still apply to them.
     */
    val directStats: Map<Gen12Stat, String> = emptyMap(),
    val item: String? = null,
    val isBurned: Boolean = false,
    /** 0..255, needed by the attacker's Return and Frustration only; blank means unknown. */
    val happiness: String = ""
)

data class Gen12ManualInput(
    val ruleset: CalcRuleset,
    val attacker: Gen12ManualSide,
    val defender: Gen12ManualSide,
    val move: String,
    val isCrit: Boolean = false,
    val weather: String? = null,
    val reflect: Boolean = false,
    val lightScreen: Boolean = false
)

/**
 * The Calc tab's manual Gen 1/2 mode, without its views. Values are always the user's assertions: this
 * path uses [Gen12CalcInputs.manualProfile], never the running game, and so cannot stand in for a live
 * read that the trust gates refused.
 */
object Gen12ManualCalc {
    const val DEFAULT_LEVEL = 50
    val WEATHERS = listOf("Sun", "Rain", "Sand")

    sealed interface Built {
        data class Invalid(val message: String) : Built
        data class Request(val outcome: CalcRequestOutcome) : Built
    }

    /** The ruleset the tab uses: the user's pick, else that of a running Game Boy game, else null. */
    fun effectiveRuleset(
        picked: CalcRuleset?,
        activeProfile: com.dualdex.romhack.RomHackProfile
    ): CalcRuleset? = (picked ?: Gen12CalcInputs.rulesetFor(activeProfile))?.takeIf(Gen12CalcInputs::isGen12)

    fun speciesNames(ruleset: CalcRuleset): List<String> = names(ruleset) { getSpecies(it)?.name }

    /** Only moves the engine can answer for. */
    fun moveNames(ruleset: CalcRuleset): List<String> =
        names(ruleset) { getMove(it)?.name }.filter { Gen12CalcInputs.isModelledMove(ruleset, it) }

    private fun names(ruleset: CalcRuleset, nameOf: RetailGbDataPack.(Int) -> String?): List<String> {
        val pack = Gen12CalcInputs.packFor(ruleset)
        return generateSequence(1) { it + 1 }.map { pack.nameOf(it) }.takeWhile { it != null }.filterNotNull()
            .sorted().toList()
    }

    /** Blank DVs are perfect, blank Stat Exp is 0, a blank level is 50, a blank stat is computed. */
    fun build(input: Gen12ManualInput): Built {
        val pack = Gen12CalcInputs.packFor(input.ruleset)
        val attacker = side(input.ruleset, "Attacker", input.attacker).getOrElse { return invalid(it) }
        val defender = side(input.ruleset, "Defender", input.defender).getOrElse { return invalid(it) }
        if (pack.getMoveByName(input.move) == null) {
            return Built.Invalid("Choose a Gen ${pack.generation} move")
        }
        return Built.Request(
            CalcRequestBoundary.build(
                profile = Gen12CalcInputs.manualProfile(input.ruleset),
                trust = null,
                attacker = attacker,
                defender = defender,
                move = CalcMoveInput(name = input.move, isCrit = input.isCrit),
                field = CalcFieldInput(
                    weather = input.weather,
                    gameType = CalcGameTypes.SINGLES,
                    defenderSide = SideConditions(isReflect = input.reflect, isLightScreen = input.lightScreen)
                )
            )
        )
    }

    /** The result card's text. Evaluates the engine, so call it off the main thread. */
    fun evaluate(
        input: Gen12ManualInput,
        calculate: (DamageCalculationRequest) -> DamageCalculationResponse = DamageCalculator::calculate
    ): String {
        val outcome = when (val built = build(input)) {
            is Built.Invalid -> return built.message
            is Built.Request -> built.outcome
        }
        val ready = when (outcome) {
            is CalcRequestOutcome.Refused -> return CalcResultPresentation.forVerdict(outcome.verdict).headline
            is CalcRequestOutcome.Ready -> outcome
        }
        val result = CalcAuthorizedExecution.calculate(ready.verdict, calculate)
        if (!result.success) return "Damage unavailable · ${result.error ?: "unknown error"}"
        // Truncated to tenths like the engine's own description, so the two lines never disagree.
        val percent = { damage: Int -> (damage * 1000 / result.defenderMaxHP).let { "${it / 10}.${it % 10}" } }
        return buildString {
            append(CalcResultPresentation.forVerdict(ready.verdict, ready.request).headline)
            append("\n\n${result.desc}")
            append("\n\nDamage Range: ${result.minDamage} - ${result.maxDamage} HP ")
            append("(${percent(result.minDamage)} - ${percent(result.maxDamage)}%)")
            append("\nMove: ${result.moveName} (${result.moveType} ${result.moveCategory}, ${result.movePower} Power)")
            append("\nDefender Max HP: ${result.defenderMaxHP} HP")
            if (result.koChanceText.isNotBlank()) append("\nKO Chance: ${result.koChanceText}")
            append("\n\nDamage Rolls (${result.range.size}): ${result.range}")
        }
    }

    private fun invalid(error: Throwable) = Built.Invalid(error.message.orEmpty())

    private fun side(ruleset: CalcRuleset, name: String, side: Gen12ManualSide): Result<CalcParticipantState> =
        runCatching {
            val pack = Gen12CalcInputs.packFor(ruleset)
            val species = requireNotNull(pack.getSpeciesByName(side.species)) {
                "$name: choose a Gen ${pack.generation} Pokemon"
            }
            fun number(text: String?, label: String, range: IntRange, default: Int): Int {
                if (text.isNullOrBlank()) return default
                val value = text.trim().toIntOrNull()
                require(value != null && value in range) {
                    "$name $label must be ${range.first} to ${range.last}"
                }
                return value
            }
            fun block(values: Map<Gen12Stat, String>, kind: String, range: IntRange, default: Int): StatBlock {
                fun of(stat: Gen12Stat) = number(values[stat], "${stat.label} $kind", range, default)
                val special = of(Gen12Stat.SPC)
                return StatBlock(
                    hp = of(Gen12Stat.HP), atk = of(Gen12Stat.ATK), def = of(Gen12Stat.DEF),
                    spa = if (Gen12Stat.SPA in values) of(Gen12Stat.SPA) else special,
                    spd = if (Gen12Stat.SPD in values) of(Gen12Stat.SPD) else special,
                    spe = of(Gen12Stat.SPE)
                )
            }
            val dvs = block(side.dvs, "DV", 0..Gen12CalcInputs.MAX_DV, Gen12CalcInputs.MAX_DV)
            val direct = block(side.directStats.filterValues { it.isNotBlank() }, "stat", 1..Gen12CalcInputs.MAX_STAT, 0)
            CalcParticipantState(
                species = species.name,
                level = number(side.level, "level", 1..100, DEFAULT_LEVEL),
                ivs = dvs.copy(hp = Gen12CalcInputs.hpDv(dvs.atk, dvs.def, dvs.spe, dvs.spa)),
                evs = block(side.statExp, "Stat Exp", 0..Gen12CalcInputs.MAX_STAT_EXP, 0),
                item = side.item,
                status = if (side.isBurned) "brn" else null,
                gen12 = CalcGen12Participant(
                    rawStats = direct.takeIf { it != StatBlock() },
                    happiness = number(side.happiness, "happiness", 0..255, -1).takeIf { it >= 0 }
                )
            )
        }
}
