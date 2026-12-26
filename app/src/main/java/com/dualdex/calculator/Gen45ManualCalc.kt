package com.dualdex.calculator

import com.dualdex.battle.BattlePresence
import com.dualdex.pokemon.MoveCategory
import com.dualdex.pokemon.NatureTable
import com.dualdex.pokemon.PokemonType
import com.dualdex.pokemon.nds.NdsDrayanoOverrides
import com.dualdex.pokemon.nds.NdsFormes
import com.dualdex.pokemon.nds.NdsHackRules
import com.dualdex.romhack.RomHackProfile
import com.dualdex.romhack.RuntimeRomTrust

enum class Gen45Stat(val label: String) { HP("HP"), ATK("Atk"), DEF("Def"), SPA("SpA"), SPD("SpD"), SPE("Spe") }

/** One side as typed. A blank or missing value means its default; see [Gen45ManualCalc.build]. */
data class Gen45ManualSide(
    val species: String,
    val level: String = "",
    val nature: String? = null,
    val ability: String = "",
    val isAbilityActive: Boolean = false,
    val item: String = "",
    val status: String? = null,
    /** "M", "F" or "N". */
    val gender: String? = null,
    val friendship: String = "",
    val currentHp: String = "",
    val ivs: Map<Gen45Stat, String> = emptyMap(),
    val evs: Map<Gen45Stat, String> = emptyMap(),
    val stages: Map<Gen45Stat, String> = emptyMap(),
    /** Stats read off the summary screen; each one replaces the computed stat. */
    val directStats: Map<Gen45Stat, String> = emptyMap(),
    /** A hack's typing; empty keeps the species' own. */
    val types: List<String> = emptyList()
)

data class Gen45ManualInput(
    val ruleset: CalcRuleset,
    val attacker: Gen45ManualSide,
    val defender: Gen45ManualSide,
    val move: String,
    val isCrit: Boolean = false,
    val hits: String = "",
    /** A hack's values for the move; blank or null keeps the retail ones. */
    val movePower: String = "",
    val moveType: String? = null,
    val moveCategory: MoveCategory? = null,
    val isDoubles: Boolean = false,
    val weather: String? = null,
    val reflect: Boolean = false,
    val lightScreen: Boolean = false,
    val field: CalcGen45Field = CalcGen45Field(),
    /** The hack being played, whose own data the result has to say is missing; null for a retail game. */
    val hack: NdsHackRules? = null
)

/** A party member read from the running game, used as the attacker instead of the typed one. */
data class Gen45LiveAttacker(
    val profile: RomHackProfile,
    val trust: RuntimeRomTrust?,
    val presence: BattlePresence,
    val state: CalcParticipantState
)

/**
 * The Calc tab's manual Gen 4/5 mode, without its views. Typed values are the user's assertions and use
 * [Gen45CalcInputs.manualProfile], never the running game, so they cannot stand in for a live read that
 * the trust gates refused. A [Gen45LiveAttacker] goes through those gates.
 */
object Gen45ManualCalc {
    const val DEFAULT_LEVEL = 50
    val STATUSES = linkedMapOf(
        "Burned" to "brn", "Paralyzed" to "par", "Poisoned" to "psn", "Badly poisoned" to "tox",
        "Asleep" to "slp", "Frozen" to "frz"
    )
    val NATURES: List<String> get() = NatureTable.getAll().map { it.name }

    sealed interface Built {
        data class Invalid(val message: String) : Built
        data class Request(val outcome: CalcRequestOutcome) : Built
    }

    /** The ruleset the tab uses: the user's pick, else that of a running DS game, else null. */
    fun effectiveRuleset(picked: CalcRuleset?, activeProfile: RomHackProfile): CalcRuleset? =
        (picked ?: Gen45CalcInputs.rulesetFor(activeProfile))?.takeIf(Gen45CalcInputs::isGen45)

    fun speciesNames(ruleset: CalcRuleset): List<String> {
        val pack = Gen45CalcInputs.packFor(ruleset)
        return generateSequence(1) { it + 1 }.map(pack::getSpecies).takeWhile { it != null }.filterNotNull()
            .flatMap { listOf(it.name) + NdsFormes.formes(it.id) }.sorted().toList()
    }

    /** Only moves the engine can answer for. */
    fun moveNames(ruleset: CalcRuleset, hasFairyType: Boolean): List<String> {
        val pack = Gen45CalcInputs.packFor(ruleset)
        val own = generateSequence(1) { it + 1 }.map(pack::getMove).takeWhile { it != null }.filterNotNull()
        return (own + if (hasFairyType) NdsDrayanoOverrides.fairyMoves else emptyList())
            .filter(Gen45CalcInputs::isModelledMove).map { it.name }.sorted().toList()
    }

    fun typeNames(hasFairyType: Boolean): List<String> = PokemonType.entries
        .filter { it != PokemonType.STELLAR && (hasFairyType || it != PokemonType.FAIRY) }.map { it.displayName }

    /**
     * Blank IVs are 31, blank EVs and stages 0, a blank level is 50 and a blank stat is computed. A blank
     * ability means none, and blank HP means full.
     */
    fun build(input: Gen45ManualInput, live: Gen45LiveAttacker? = null): Built {
        val pack = Gen45CalcInputs.packFor(input.ruleset)
        val hasFairy = input.field.hasFairyType
        val attacker = live?.state ?: side(input.ruleset, "Attacker", input.attacker).getOrElse { return invalid(it) }
        val defender = side(input.ruleset, "Defender", input.defender).getOrElse { return invalid(it) }
        if (Gen45CalcInputs.move(input.ruleset, input.move, hasFairy) == null) {
            return Built.Invalid("Choose a Gen ${pack.generation} move")
        }
        val move = runCatching {
            CalcGen45Move(
                hits = number(input.hits, "Hits", 1..5),
                type = input.moveType,
                basePower = number(input.movePower, "Move power", 1..255),
                category = input.moveCategory
            )
        }.getOrElse { return invalid(it) }
        return Built.Request(
            CalcRequestBoundary.build(
                profile = live?.profile ?: Gen45CalcInputs.manualProfile(input.ruleset, hasFairy, input.hack),
                trust = live?.trust,
                battlePresence = live?.presence,
                attacker = attacker,
                defender = defender,
                move = CalcMoveInput(name = input.move, isCrit = input.isCrit, gen45 = move),
                field = CalcFieldInput(
                    weather = input.weather,
                    gameType = if (input.isDoubles) CalcGameTypes.DOUBLES else CalcGameTypes.SINGLES,
                    defenderSide = SideConditions(isReflect = input.reflect, isLightScreen = input.lightScreen),
                    gen45 = input.field
                )
            )
        )
    }

    /** The result card's text. Evaluates the engine, so call it off the main thread. */
    fun evaluate(
        input: Gen45ManualInput,
        live: Gen45LiveAttacker? = null,
        calculate: (DamageCalculationRequest) -> DamageCalculationResponse = DamageCalculator::calculate
    ): String {
        val outcome = when (val built = build(input, live)) {
            is Built.Invalid -> return built.message
            is Built.Request -> built.outcome
        }
        val ready = when (outcome) {
            is CalcRequestOutcome.Refused -> return CalcResultPresentation.forVerdict(outcome.verdict).headline
            is CalcRequestOutcome.Ready -> outcome
        }
        val result = CalcAuthorizedExecution.calculate(ready.verdict, calculate)
        if (!result.success) return damageText(result)
        return buildString {
            append(CalcResultPresentation.forVerdict(ready.verdict, ready.request).headline)
            append("\n\n${result.desc}")
            append("\n\nDamage: ${damageText(result)}")
            append("\nMove: ${result.moveName} (${result.moveType} ${result.moveCategory}, ${result.movePower} Power)")
            if (result.isCrit != input.isCrit) {
                append(if (result.isCrit) "\nCritical Hit: always, for this move" else "\nCritical Hit: not possible here")
            }
            append("\nDefender Max HP: ${result.defenderMaxHP} HP")
            if (result.koChanceText.isNotBlank()) append("\nKO Chance: ${result.koChanceText}")
            append("\n\n${rollsText(result)}")
        }
    }

    /** Hits roll independently, so sums at equal roll index are never shown as the possible totals. */
    private fun rollsText(result: DamageCalculationResponse): String {
        val hits = result.hitRolls
        if (hits.size <= 1) return "Damage Rolls (${result.range.size}): ${result.range}"
        val perHit = if (hits.distinct().size == 1) {
            "Rolls of each of the ${hits.size} hits: ${hits.first()}"
        } else {
            hits.mapIndexed { index, rolls -> "Rolls of hit ${index + 1}: $rolls" }.joinToString("\n")
        }
        return "$perHit\nTotal of ${hits.size} hits: ${result.minDamage} to ${result.maxDamage}. " +
            "Each hit rolls separately, so totals in between depend on the combination."
    }

    internal fun damageText(result: DamageCalculationResponse): String {
        if (!result.success) return "Damage unavailable · ${result.error ?: "unknown error"}"
        // Truncated to tenths like the engine's own description, so the two lines never disagree.
        val percent = { damage: Int -> (damage.toLong() * 1000 / result.defenderMaxHP).let { "${it / 10}.${it % 10}" } }
        return "${result.minDamage} - ${result.maxDamage} HP " +
            "(${percent(result.minDamage)} - ${percent(result.maxDamage)}%)"
    }

    private fun invalid(error: Throwable) = Built.Invalid(error.message.orEmpty())

    private fun number(text: String?, label: String, range: IntRange): Int? {
        if (text.isNullOrBlank()) return null
        val value = text.trim().toIntOrNull()
        require(value != null && value in range) { "$label must be ${range.first} to ${range.last}" }
        return value
    }

    private fun side(ruleset: CalcRuleset, name: String, side: Gen45ManualSide): Result<CalcParticipantState> =
        runCatching {
            val pack = Gen45CalcInputs.packFor(ruleset)
            requireNotNull(NdsFormes.speciesId(pack, side.species)) { "$name: choose a Gen ${pack.generation} Pokemon" }
            fun block(values: Map<Gen45Stat, String>, kind: String, range: IntRange, default: Int): StatBlock {
                fun of(stat: Gen45Stat) = number(values[stat], "$name ${stat.label} $kind", range) ?: default
                return StatBlock(
                    hp = of(Gen45Stat.HP), atk = of(Gen45Stat.ATK), def = of(Gen45Stat.DEF),
                    spa = of(Gen45Stat.SPA), spd = of(Gen45Stat.SPD), spe = of(Gen45Stat.SPE)
                )
            }
            val evs = block(side.evs, "EV", 0..255, 0)
            require(evs.run { hp + atk + def + spa + spd + spe } <= Gen45CalcInputs.MAX_EV_TOTAL) {
                "$name EVs add up to more than ${Gen45CalcInputs.MAX_EV_TOTAL}"
            }
            CalcParticipantState(
                species = side.species,
                level = number(side.level, "$name level", 1..100) ?: DEFAULT_LEVEL,
                nature = side.nature,
                ability = side.ability,
                item = side.item,
                status = side.status,
                curHP = number(side.currentHp, "$name current HP", 1..Gen45CalcInputs.MAX_STAT),
                boosts = block(side.stages - Gen45Stat.HP, "stage", -6..6, 0),
                ivs = block(side.ivs, "IV", 0..31, 31),
                evs = evs,
                gen45 = CalcGen45Participant(
                    stats = block(side.directStats, "stat", 1..Gen45CalcInputs.MAX_STAT, 0).takeIf { it != StatBlock() },
                    gender = side.gender,
                    friendship = number(side.friendship, "$name happiness", 0..255),
                    isAbilityActive = side.isAbilityActive,
                    types = side.types.takeIf { it.isNotEmpty() }
                )
            )
        }
}
