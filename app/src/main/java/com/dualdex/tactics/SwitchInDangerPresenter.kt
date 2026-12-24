package com.dualdex.tactics

import com.dualdex.battle.BattleDamageCalculator
import com.dualdex.battle.BattlePresence
import com.dualdex.battle.MoveEffectiveness
import com.dualdex.battle.SpeedComparison
import com.dualdex.battle.StatStages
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

/** One frame of live single-battle state. Equality is the cache key. */
data class SwitchInDangerInput(
    val party: List<ParsedPokemon>,
    val activeSlot: Int,
    /** The raw live read. Only [knownFoe] may look at it. */
    val foe: ParsedPokemon,
    val revealedMoveIds: Set<Int>,
    val foeStages: StatStages?,
    val profile: RomHackProfile,
    val pack: GameDataPack,
    val trust: RuntimeRomTrust,
    val challengeSettings: HnsChallengeSettingsSnapshot?,
    val hazards: SwitchInHazards = SwitchInHazards()
) {
    /** Null when types are randomized or the foe's species is not known for this ROM. */
    fun knownFoe(rules: TacticsRules): KnownFoe? {
        if (!foe.isValid || foe.isEmpty || foe.currentHp <= 0) return null
        val species = pack.getSpeciesByRomSpeciesId(foe.species) ?: return null
        val types = rules.typesOf(foe).ifEmpty { return null }
        // Same effective Speed the battle screen's speed banner already shows.
        val speed = if (foe.speed <= 0) null else SpeedComparison.calculate(
            playerBaseSpeed = 1,
            enemyBaseSpeed = foe.speed,
            enemyStages = foeStages,
            enemyParalyzed = (foe.statusCondition and (1L shl 6)) != 0L
        ).enemyEffectiveSpeed
        return KnownFoe(
            species = species,
            types = types,
            level = foe.level,
            currentHp = foe.currentHp,
            revealedMoves = revealedMoveIds.mapNotNull(rules::move),
            speed = speed,
            stages = foeStages
        )
    }
}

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
        val foe = input.knownFoe(rules) ?: return null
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
