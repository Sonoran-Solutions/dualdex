package com.dualdex.tactics

import com.dualdex.battle.BattleDamageCalculator
import com.dualdex.battle.BattlePresence
import com.dualdex.battle.SpeedComparison
import com.dualdex.battle.StatStages
import com.dualdex.battle.StatusCondition
import com.dualdex.battle.StatusConditionDecoder
import com.dualdex.calculator.CalcAuthorizedExecution
import com.dualdex.calculator.CalcCapabilityPolicy
import com.dualdex.calculator.CalcFieldInput
import com.dualdex.calculator.CalcGameTypes
import com.dualdex.calculator.CalcInputOrigin
import com.dualdex.calculator.CalcMoveInput
import com.dualdex.calculator.CalcParticipantPresenter
import com.dualdex.calculator.CalcParticipantState
import com.dualdex.calculator.CalcRequestBoundary
import com.dualdex.calculator.CalcRequestOutcome
import com.dualdex.calculator.CalcRuleset
import com.dualdex.calculator.StatBlock
import com.dualdex.pokemon.GameDataPack
import com.dualdex.pokemon.MoveInfo
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.pokemon.hns.HnsChallengeSettingsSnapshot
import com.dualdex.romhack.RomHackProfile
import com.dualdex.romhack.RuntimeRomTrust
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Everything the switch-in tools may know about the active foe, all of it visible on the battle
 * screen. Built once from the live read, which goes no further: a hidden item, ability, IV, EV, or
 * unrevealed move can therefore neither reach a report nor invalidate a cached one.
 */
data class PublicOpponentObservation(
    val pid: Long,
    /** ROM species id. Typing follows from it under the active [TacticsRules]. */
    val species: Int,
    val level: Int,
    /** HP left in [HP_BAR_STEPS] steps, rounded up. Exact HP would expose the hidden HP investment. */
    val hpBarSteps: Int,
    /** The status icon only, without the hidden sleep or Toxic counters. */
    val status: StatusCondition,
    val stages: StatStages?,
    val revealedMoveIds: Set<Int>
) {
    /** Null when types are randomized or the foe's species is not known for this ROM. */
    fun knownFoe(rules: TacticsRules): KnownFoe? {
        val info = rules.pack.getSpeciesByRomSpeciesId(species) ?: return null
        val types = rules.typesOf(species).ifEmpty { return null }
        val maxHp = SwitchInDangerAnalyzer.assumedMaxHp(info.baseHP, level) ?: return null
        val speed = SwitchInDangerAnalyzer.assumedStat(info.baseSpe, level)?.let {
            SpeedComparison.calculate(
                playerBaseSpeed = 1,
                enemyBaseSpeed = it,
                enemyStages = stages,
                enemyParalyzed = status == StatusCondition.PARALYSIS
            ).enemyEffectiveSpeed
        }
        return KnownFoe(
            species = info,
            types = types,
            level = level,
            currentHp = ceilDiv(maxHp * hpBarSteps, HP_BAR_STEPS),
            revealedMoves = revealedMoveIds.mapNotNull(rules::move),
            speed = speed,
            stages = stages
        )
    }

    companion object {
        /** Width of the in-game HP bar in pixels. */
        const val HP_BAR_STEPS = 48

        /** Null when there is no conscious, readable foe to observe. */
        fun of(foe: ParsedPokemon, stages: StatStages?, revealedMoveIds: Set<Int>): PublicOpponentObservation? {
            if (!foe.isValid || foe.isEmpty || foe.currentHp <= 0 || foe.maxHp <= 0) return null
            return PublicOpponentObservation(
                pid = foe.pid,
                species = foe.species,
                level = foe.level,
                hpBarSteps = ceilDiv(foe.currentHp.coerceAtMost(foe.maxHp) * HP_BAR_STEPS, foe.maxHp),
                status = StatusConditionDecoder.decode(foe.statusCondition),
                stages = stages,
                revealedMoveIds = revealedMoveIds
            )
        }

        private fun ceilDiv(numerator: Int, denominator: Int): Int = (numerator + denominator - 1) / denominator
    }
}

/** One frame of live single-battle state. Equality is the cache key. */
data class SwitchInDangerInput(
    val party: List<ParsedPokemon>,
    val activeSlot: Int,
    val foe: PublicOpponentObservation,
    val profile: RomHackProfile,
    val pack: GameDataPack,
    val trust: RuntimeRomTrust,
    val challengeSettings: HnsChallengeSettingsSnapshot?,
    val hazards: SwitchInHazards = SwitchInHazards()
)

/**
 * [SwitchInDamageEvaluator] over the authorized calculator boundary. The foe is sent as a declared
 * hypothetical built from [KnownFoe], never from its live read, so the number cannot encode a hidden
 * item, ability, or spread.
 *
 * The benched Pokémon keeps its live-read provenance. While a battle is running the boundary only
 * authorizes the battlers it can observe, so today it refuses benched matchups and the analyzer's
 * labelled estimate is used; a ruleset that starts authorizing them is picked up without changes.
 */
internal class CalculatorSwitchInEvaluator(
    private val input: SwitchInDangerInput,
    private val foe: KnownFoe,
    private val calculator: BattleDamageCalculator
) : SwitchInDamageEvaluator {
    private val foeState = CalcParticipantState(
        species = foe.species.name,
        level = foe.level,
        nature = "Hardy",
        boosts = foe.stages?.toBoostStatBlock() ?: CalcParticipantState.NONE,
        ivs = StatBlock(31, 31, 31, 31, 31, 31),
        evs = StatBlock(),
        origin = CalcInputOrigin.MANUAL
    )

    override fun foeHitsBench(benchSlot: Int, move: MoveInfo): SwitchInHit? =
        calculate(attacker = foeState, defender = bench(benchSlot), move = move)

    override fun benchHitsFoe(benchSlot: Int, move: MoveInfo): SwitchInHit? =
        calculate(attacker = bench(benchSlot), defender = foeState, move = move)

    private fun bench(slot: Int): CalcParticipantState = CalcParticipantPresenter.attacker(
        party = input.party,
        selectedIndex = slot,
        speciesNameOf = { input.pack.getSpeciesByRomSpeciesId(it.species)?.name.orEmpty() },
        playerStages = StatStages(),
        isExpansionItems = input.profile.hasPhysSpecSplit,
        isExactHns = CalcCapabilityPolicy.capabilityFor(input.profile)?.ruleset == CalcRuleset.HNS_2_0_5,
        activeBattle = true
    )

    private fun calculate(attacker: CalcParticipantState, defender: CalcParticipantState, move: MoveInfo): SwitchInHit? {
        val outcome = CalcRequestBoundary.build(
            profile = input.profile,
            trust = input.trust,
            attacker = attacker,
            defender = defender,
            move = CalcMoveInput(name = move.name),
            field = CalcFieldInput(gameType = CalcGameTypes.SINGLES),
            challengeSettings = input.challengeSettings,
            activeBattle = true,
            battlePresence = BattlePresence.OBSERVED
        ) as? CalcRequestOutcome.Ready ?: return null
        val response = CalcAuthorizedExecution.calculate(outcome.verdict, calculator::calculate)
        if (!response.success || response.minDamage < 0 || response.maxDamage < response.minDamage) return null
        return SwitchInHit(response.minDamage, response.maxDamage)
    }
}

/** Runs [SwitchInDangerAnalyzer] off the main thread, once per distinct [SwitchInDangerInput]. */
class SwitchInDangerPresenter(
    private val calculator: BattleDamageCalculator,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default
) {
    private var requested: SwitchInDangerInput? = null
    private var job: Job? = null

    /** The report for the most recent input, or null while it is pending or cannot be produced. */
    var report: SwitchInReport? = null
        private set

    val isPending: Boolean get() = job?.isActive == true && report == null

    fun request(scope: CoroutineScope, input: SwitchInDangerInput, onResult: () -> Unit) {
        if (input == requested) return
        cancel()
        requested = input
        job = scope.launch {
            val result = withContext(dispatcher) { evaluate(input) }
            if (requested !== input) return@launch
            report = result
            job = null
            onResult()
        }
    }

    fun evaluate(input: SwitchInDangerInput): SwitchInReport? {
        val rules = TacticsRules.of(input.profile, input.pack, input.challengeSettings) ?: return null
        val foe = input.foe.knownFoe(rules) ?: return null
        return SwitchInDangerAnalyzer.analyze(
            input.party, input.activeSlot, foe, rules, input.hazards, CalculatorSwitchInEvaluator(input, foe, calculator)
        )
    }

    fun cancel() {
        requested = null
        report = null
        job?.cancel()
        job = null
    }
}
