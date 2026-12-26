package com.dualdex.battle

import com.dualdex.calculator.CalcAuthorizedExecution
import com.dualdex.calculator.CalcCapabilityVerdict
import com.dualdex.calculator.CalcFieldInput
import com.dualdex.calculator.CalcCapabilityPolicy
import com.dualdex.calculator.CalcGameTypes
import com.dualdex.calculator.CalcLimitation
import com.dualdex.calculator.CalcMoveInput
import com.dualdex.calculator.CalcPokemonInput
import com.dualdex.calculator.CalcRequestBoundary
import com.dualdex.calculator.CalcRequestOutcome
import com.dualdex.calculator.CalcRuleset
import com.dualdex.calculator.CalcSupport
import com.dualdex.calculator.HnsAbilityRequestDecision
import com.dualdex.calculator.DamageCalculationRequest
import com.dualdex.calculator.DamageCalculationResponse
import com.dualdex.calculator.DamageCalculator
import com.dualdex.calculator.Gen12CalcInputs
import com.dualdex.calculator.Gen12LiveOperands
import com.dualdex.calculator.SideConditions
import com.dualdex.calculator.StatBlock
import com.dualdex.pokemon.GameDataPack
import com.dualdex.pokemon.GameDataPackRegistry
import com.dualdex.pokemon.ItemDatabase
import com.dualdex.pokemon.MoveCategory
import com.dualdex.pokemon.MoveDatabase
import com.dualdex.pokemon.MoveInfo
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.pokemon.PokemonType
import com.dualdex.pokemon.SpeciesDatabase
import com.dualdex.pokemon.TypeChart
import com.dualdex.pokemon.gen12.Gen12LiveBattle
import com.dualdex.pokemon.gen12.Gen2HiddenPower
import com.dualdex.romhack.RomHackProfile
import com.dualdex.romhack.RuntimeRomTrust
import com.dualdex.tactics.KoClaims
import java.util.concurrent.ConcurrentHashMap

/**
 * Explicit confidence states for game data and presentation attributes.
 */
enum class DataConfidence(val displayName: String) {
    VERIFIED("Verified"),
    ESTIMATE("Estimate"),
    UNAVAILABLE("Unavailable")
}

/**
 * Explicit confidence/availability model for damage calculations.
 */
enum class DamageConfidence(val displayName: String) {
    VERIFIED("Verified"),
    ESTIMATE("Estimate"),
    UNAVAILABLE("Damage unavailable for this ROM/profile")
}

/** Presence answers whether a plausible live battle participant is observed; it is not a menu state. */
enum class BattlePresence {
    NOT_OBSERVED,
    OBSERVED,
    UNKNOWN;

    companion object {
        fun fromNativeCode(code: Int): BattlePresence = when (code) {
            0 -> NOT_OBSERVED
            1 -> OBSERVED
            else -> UNKNOWN
        }
    }
}

/**
 * Whether an opponent can be named for the battle currently being fought.
 *
 * [AMBIGUOUS] and [UNKNOWN] are deliberately distinct: in a doubles battle the enemy side really
 * does have two active Pokémon and a single-opponent surface must say so, while [UNKNOWN] means
 * the authoritative state could not be read for this frame. Neither may be rendered as a specific
 * enemy, and neither is ever "slot 0".
 */
enum class ActiveEnemyState(val displayName: String, val detail: String) {
    UNKNOWN(
        "Opponent unknown",
        "The opponent could not be read authoritatively for this frame, so no enemy is shown."
    ),
    NONE_ACTIVE(
        "No active opponent",
        "No opponent battler is active (no battle, or the battle is starting or ending)."
    ),
    SLOT(
        "Active opponent",
        "The opponent is the party member the battle engine maps to the active opponent battler."
    ),
    AMBIGUOUS(
        "Multiple active enemies",
        "More than one opponent is on the field. DualDex does not guess which one to show."
    );

    /** True only when a party slot may be presented. */
    val isPresentable: Boolean get() = this == SLOT

    companion object {
        fun fromNativeCode(code: Int): ActiveEnemyState = when (code) {
            1 -> NONE_ACTIVE
            2 -> SLOT
            3 -> AMBIGUOUS
            else -> UNKNOWN
        }
    }
}

/**
 * Authoritative answer to "which enemy is active?".
 *
 * [partySlot] is non-null only for [ActiveEnemyState.SLOT], which makes the old
 * "0 could mean slot 0 or unknown" ambiguity unrepresentable.
 */
data class ActiveEnemyResolution(
    val state: ActiveEnemyState = ActiveEnemyState.UNKNOWN,
    val partySlot: Int? = null,
    val battlerIndex: Int? = null,
    val opponentBattlers: Int = 0,
    val isFainted: Boolean = false
) {
    /** True when the caller may present [partySlot] as the active opponent. */
    val hasResolvedSlot: Boolean get() = state == ActiveEnemyState.SLOT && partySlot != null

    companion object {
        /** Decode the native tuple. A malformed or missing tuple is UNKNOWN, never slot 0. */
        fun fromNativeArray(raw: IntArray?): ActiveEnemyResolution {
            if (raw == null || raw.size < 5) return ActiveEnemyResolution()
            val decoded = ActiveEnemyState.fromNativeCode(raw[0])
            val slot = if (decoded == ActiveEnemyState.SLOT && raw[2] in 0..5) raw[2] else null
            return ActiveEnemyResolution(
                state = if (decoded == ActiveEnemyState.SLOT && slot == null) ActiveEnemyState.UNKNOWN else decoded,
                partySlot = slot,
                battlerIndex = raw[1].takeIf { it >= 0 },
                opponentBattlers = raw[3].coerceAtLeast(0),
                isFainted = raw[4] != 0
            )
        }
    }
}

/** Two samples avoid opening/closing the battle UI from a single stale memory poll. */
class BattlePresenceStabilizer(private val requiredConsecutiveSamples: Int = 2) {
    private var stable = false
    private var observedSamples = 0
    private var absentSamples = 0

    /** What [update] would return for [presence], without recording the sample. */
    fun preview(presence: BattlePresence): Boolean = when (presence) {
        BattlePresence.OBSERVED -> stable || observedSamples + 1 >= requiredConsecutiveSamples
        BattlePresence.NOT_OBSERVED -> stable && absentSamples + 1 < requiredConsecutiveSamples
        BattlePresence.UNKNOWN -> stable
    }

    fun update(presence: BattlePresence): Boolean {
        stable = preview(presence)
        when (presence) {
            BattlePresence.OBSERVED -> {
                observedSamples++
                absentSamples = 0
            }
            BattlePresence.NOT_OBSERVED -> {
                absentSamples++
                observedSamples = 0
            }
            BattlePresence.UNKNOWN -> {
                observedSamples = 0
                absentSamples = 0
            }
        }
        return stable
    }

    fun reset() {
        stable = false
        observedSamples = 0
        absentSamples = 0
    }
}

/**
 * Stat stages (-6..+6) for Gen 3 battle mechanics.
 */
data class StatStages(
    val atk: Int = 0,
    val def: Int = 0,
    val spe: Int = 0,
    val spa: Int = 0,
    val spd: Int = 0,
    val acc: Int = 0,
    val eva: Int = 0
) {
    init {
        require(atk in -6..6) { "atk stage must be in -6..6, was $atk" }
        require(def in -6..6) { "def stage must be in -6..6, was $def" }
        require(spe in -6..6) { "spe stage must be in -6..6, was $spe" }
        require(spa in -6..6) { "spa stage must be in -6..6, was $spa" }
        require(spd in -6..6) { "spd stage must be in -6..6, was $spd" }
        require(acc in -6..6) { "acc stage must be in -6..6, was $acc" }
        require(eva in -6..6) { "eva stage must be in -6..6, was $eva" }
    }

    val isNeutral: Boolean
        get() = atk == 0 && def == 0 && spe == 0 && spa == 0 && spd == 0 && acc == 0 && eva == 0

    fun toBoostStatBlock(): StatBlock = StatBlock(
        hp = 0,
        atk = atk,
        def = def,
        spe = spe,
        spa = spa,
        spd = spd
    )

    /** Gen 1 has one Special stat, stored here in both Special fields, so it gets a single chip. */
    fun activeStageChips(generation: Int = 3): List<Pair<String, Int>> {
        val list = mutableListOf<Pair<String, Int>>()
        if (atk != 0) list += "Atk" to atk
        if (def != 0) list += "Def" to def
        if (generation == 1) {
            if (spa != 0) list += "Spc" to spa
        } else {
            if (spa != 0) list += "SpA" to spa
            if (spd != 0) list += "SpD" to spd
        }
        if (spe != 0) list += "Spe" to spe
        if (acc != 0) list += "Acc" to acc
        if (eva != 0) list += "Eva" to eva
        return list
    }

    companion object {
        /**
         * Names of the seven stage rows (attack, defense, speed, both specials, accuracy, evasion). The
         * fifth is null in Gen 1, whose one Special is already the fourth.
         */
        fun rowNames(generation: Int): List<String?> = listOf(
            "Attack", "Defense", "Speed",
            if (generation == 1) "Special" else "Sp. Atk",
            if (generation == 1) null else "Sp. Def",
            "Accuracy", "Evasion"
        )

        fun formatStage(stage: Int?): String = when {
            stage == null -> "?"
            stage > 0 -> "+$stage"
            else -> stage.toString()
        }

        fun formatStageWithMultiplier(stage: Int?, accuracy: Boolean = false): String {
            if (stage == null) return "?"
            val multiplier = if (accuracy) accuracyMultiplier(stage) else statMultiplier(stage)
            return "${formatStage(stage)} (${String.format("%.2f", multiplier)}×)"
        }

        fun statMultiplier(stage: Int): Double = when {
            stage >= 0 -> (2.0 + stage) / 2.0
            else -> 2.0 / (2.0 - stage)
        }

        fun accuracyMultiplier(stage: Int): Double = when {
            stage >= 0 -> (3.0 + stage) / 3.0
            else -> 3.0 / (3.0 - stage)
        }

        /** Missing or incomplete reads are unknown; only observed stages are clamped. */
        fun fromRawArray(raw: IntArray?): StatStages? {
            if (raw == null || raw.size < 7) return null
            return StatStages(
                atk = raw[0].coerceIn(-6, 6),
                def = raw[1].coerceIn(-6, 6),
                spe = raw[2].coerceIn(-6, 6),
                spa = raw[3].coerceIn(-6, 6),
                spd = raw[4].coerceIn(-6, 6),
                acc = raw[5].coerceIn(-6, 6),
                eva = raw[6].coerceIn(-6, 6)
            )
        }
    }
}

enum class WeatherType(val displayName: String, val calcName: String?) {
    UNKNOWN("Unknown / Not Observed", null),
    CLEAR("Clear", null),
    SUN("Sun", "Sun"),
    RAIN("Rain", "Rain"),
    SANDSTORM("Sandstorm", "Sand"),
    HAIL("Hail", "Hail");

    companion object {
        val NONE = UNKNOWN
    }
}

data class SideEffects(
    val reflect: Boolean = false,
    val reflectTurns: Int? = null,
    val lightScreen: Boolean = false,
    val lightScreenTurns: Int? = null,
    val tailwind: Boolean = false,
    val tailwindTurns: Int? = null,
    val spikesLayers: Int = 0,
    val safeguard: Boolean = false,
    val mist: Boolean = false,
    val isObserved: Boolean = false
)

data class SpeedComparison(
    val playerEffectiveSpeed: Int?,
    val enemyEffectiveSpeed: Int?,
    val playerMovesFirst: Boolean?,
    val isSpeedTie: Boolean,
    val explanation: String,
    val isDefinitive: Boolean = false
) {
    val orderLabel: String
        get() = when {
            isDefinitive && playerMovesFirst == true -> "Moves First"
            isDefinitive && playerMovesFirst == false -> "Moves Second"
            playerMovesFirst == true -> "Faster (known modifiers)"
            playerMovesFirst == false -> "Slower (known modifiers)"
            isSpeedTie -> "Speed Tie (known modifiers)"
            else -> "Speed unknown"
        }

    companion object {
        /**
         * Compares two active battlers. Gen 1/2 battle structs hold the speed the game compares,
         * with stages and paralysis already applied, so neither is applied to it again.
         */
        fun ofBattlers(
            player: ParsedPokemon,
            playerStages: StatStages?,
            enemy: ParsedPokemon,
            enemyStages: StatStages?,
            dataPack: GameDataPack,
            playerTailwind: Boolean = false,
            enemyTailwind: Boolean = false
        ): SpeedComparison {
            val isFinal = dataPack.generation <= 2
            fun stages(observed: StatStages?) = if (isFinal) observed?.let { StatStages() } else observed
            fun paralyzed(mon: ParsedPokemon) = !isFinal && (mon.statusCondition and (1L shl 6)) != 0L
            return calculate(
                playerBaseSpeed = player.speed,
                playerStages = stages(playerStages),
                playerParalyzed = paralyzed(player),
                playerTailwind = playerTailwind,
                enemyBaseSpeed = enemy.speed,
                enemyStages = stages(enemyStages),
                enemyParalyzed = paralyzed(enemy),
                enemyTailwind = enemyTailwind
            )
        }

        fun calculate(
            playerBaseSpeed: Int,
            playerStages: StatStages? = StatStages(),
            playerParalyzed: Boolean = false,
            playerTailwind: Boolean = false,
            enemyBaseSpeed: Int,
            enemyStages: StatStages? = StatStages(),
            enemyParalyzed: Boolean = false,
            enemyTailwind: Boolean = false,
            trickRoom: Boolean = false,
            playerMovePriority: Int = 0,
            enemyMovePriority: Int = 0
        ): SpeedComparison {
            val pSpeed = playerStages?.let {
                var speed = (playerBaseSpeed * StatStages.statMultiplier(it.spe)).toInt()
                if (playerParalyzed) speed = (speed * 0.25).toInt().coerceAtLeast(1)
                if (playerTailwind) speed *= 2
                speed
            }
            val eSpeed = enemyStages?.let {
                var speed = (enemyBaseSpeed * StatStages.statMultiplier(it.spe)).toInt()
                if (enemyParalyzed) speed = (speed * 0.25).toInt().coerceAtLeast(1)
                if (enemyTailwind) speed *= 2
                speed
            }

            if (playerMovePriority != enemyMovePriority) {
                val playerFirst = playerMovePriority > enemyMovePriority
                val diff = playerMovePriority - enemyMovePriority
                val sign = if (diff > 0) "+$diff" else "$diff"
                return SpeedComparison(
                    playerEffectiveSpeed = pSpeed,
                    enemyEffectiveSpeed = eSpeed,
                    playerMovesFirst = playerFirst,
                    isSpeedTie = false,
                    explanation = if (playerFirst) "Move priority ($sign) moves first"
                    else "Opponent priority ($sign) moves first",
                    isDefinitive = true
                )
            }

            if (pSpeed == null || eSpeed == null) {
                return SpeedComparison(
                    playerEffectiveSpeed = pSpeed,
                    enemyEffectiveSpeed = eSpeed,
                    playerMovesFirst = null,
                    isSpeedTie = false,
                    explanation = "Speed order unknown: stat stages not observed"
                )
            }

            if (pSpeed == eSpeed) {
                return SpeedComparison(
                    playerEffectiveSpeed = pSpeed,
                    enemyEffectiveSpeed = eSpeed,
                    playerMovesFirst = null,
                    isSpeedTie = true,
                    explanation = "Speed tie ($pSpeed vs $eSpeed): 50% chance based on known stats",
                    isDefinitive = false
                )
            }

            val playerFaster = if (trickRoom) pSpeed < eSpeed else pSpeed > eSpeed
            val exp = if (trickRoom) {
                if (playerFaster) "Trick Room active: lower speed moves first ($pSpeed vs $eSpeed)"
                else "Trick Room active: opponent moves first ($eSpeed vs $pSpeed)"
            } else {
                if (playerFaster) "Faster based on known stats and stages ($pSpeed vs $eSpeed)"
                else "Slower based on known stats and stages ($pSpeed vs $eSpeed)"
            }

            return SpeedComparison(
                playerEffectiveSpeed = pSpeed,
                enemyEffectiveSpeed = eSpeed,
                playerMovesFirst = playerFaster,
                isSpeedTie = false,
                explanation = exp,
                isDefinitive = false
            )
        }
    }
}

data class BattleInteractionCapabilities(
    val readBattleState: Boolean = true,
    val readCommandCursor: Boolean = false,
    val readMoveCursor: Boolean = false,
    val readPartyCursor: Boolean = false,
    val selectMove: Boolean = false,
    val switchPokemon: Boolean = false,
    val confidence: DataConfidence = DataConfidence.UNAVAILABLE
) {
    val isInteractiveSupported: Boolean
        get() = selectMove || switchPokemon

    companion object {
        val READ_ONLY = BattleInteractionCapabilities()
        val FULL_VERIFIED = BattleInteractionCapabilities(
            readBattleState = true,
            readCommandCursor = true,
            readMoveCursor = true,
            readPartyCursor = true,
            selectMove = true,
            switchPokemon = true,
            confidence = DataConfidence.VERIFIED
        )
    }
}

enum class BattleUiState(val displayName: String) {
    COMMAND_MENU("Command Menu"),
    MOVE_MENU("Move Menu"),
    PARTY_MENU("Party Menu"),
    TARGET_SELECT("Target Select"),
    BAG_MENU("Bag Menu"),
    ANIMATION_OR_TEXT("Waiting / Anim"),
    TURN_RUNNING("Turn Running"),
    /** A selection-time game message (move refusal) waiting for the player's A/B. */
    SELECTION_MESSAGE("Game Message"),
    UNKNOWN("Unknown / Inactive");

    companion object {
        fun fromNativeCode(code: Int): BattleUiState = when (code) {
            1 -> COMMAND_MENU
            2 -> MOVE_MENU
            3 -> PARTY_MENU
            4 -> ANIMATION_OR_TEXT
            6 -> TARGET_SELECT
            7 -> TURN_RUNNING
            8 -> SELECTION_MESSAGE
            else -> UNKNOWN
        }
    }
}

data class BattleUiSnapshot(
    val state: BattleUiState = BattleUiState.UNKNOWN,
    val selectedActionIndex: Int? = null,
    val selectedMoveIndex: Int? = null,
    val selectedPartySlot: Int? = null,
    val battlerIndex: Int? = null,
    val playerBattlerCount: Int? = null,
    val stateConfidence: DataConfidence = DataConfidence.UNAVAILABLE,
    val isInputAccepted: Boolean = false,
    val capabilities: BattleInteractionCapabilities = BattleInteractionCapabilities.READ_ONLY,
    val readOnlyReason: String? = null
) {
    companion object {
        /** Mirrors pokemon_read_battle_ui_gba; zero/invalid field values remain unavailable. */
        fun fromNativePacked(packed: Int): BattleUiSnapshot {
            fun index(shift: Int) = ((packed ushr shift) and 7).takeIf { it in 1..4 }?.minus(1)
            return BattleUiSnapshot(
                state = BattleUiState.fromNativeCode(packed and 15),
                battlerIndex = index(4),
                selectedActionIndex = index(8),
                selectedMoveIndex = index(12),
                playerBattlerCount = ((packed ushr 16) and 7).takeIf { it in 1..2 }
            )
        }
    }

    val inputSafe: Boolean
        get() = isInputAccepted &&
                stateConfidence == DataConfidence.VERIFIED &&
                capabilities.confidence == DataConfidence.VERIFIED &&
                capabilities.isInteractiveSupported
}

/**
 * Injected interface for damage calculations to decouple UI/presentation from JNI and enable
 * 100% deterministic unit tests on host JVMs.
 */
fun interface BattleDamageCalculator {
    fun calculate(request: DamageCalculationRequest): DamageCalculationResponse
}

object DefaultBattleDamageCalculator : BattleDamageCalculator {
    override fun calculate(request: DamageCalculationRequest): DamageCalculationResponse {
        return runCatching { DamageCalculator.calculate(request) }
            .getOrElse { DamageCalculationResponse(success = false, error = it.message) }
    }
}

class CachingBattleDamageCalculator(
    private val delegate: BattleDamageCalculator = DefaultBattleDamageCalculator
) : BattleDamageCalculator {
    private val cache = ConcurrentHashMap<DamageCalculationRequest, DamageCalculationResponse>()

    override fun calculate(request: DamageCalculationRequest): DamageCalculationResponse {
        return cache.computeIfAbsent(request) { delegate.calculate(it) }
    }

    fun clear() {
        cache.clear()
    }
}

enum class EffectivenessLabel(val displayName: String) {
    SUPER_EFFECTIVE("Super Effective (2x)"),
    EXTREMELY_EFFECTIVE("Extremely Effective (4x)"),
    NOT_VERY_EFFECTIVE("Not Very Effective (0.5x)"),
    EXTREMELY_NOT_EFFECTIVE("Extremely Not Effective (0.25x)"),
    NO_EFFECT("No Effect (0x)"),
    NEUTRAL("Neutral (1x)")
}

object MoveEffectiveness {

    const val UNAVAILABLE = "Unavailable"

    fun isStatMove(category: MoveCategory?): Boolean = category == MoveCategory.STATUS

    fun categoryForType(type: PokemonType): MoveCategory {
        return when (type) {
            PokemonType.NORMAL,
            PokemonType.FIGHTING,
            PokemonType.FLYING,
            PokemonType.POISON,
            PokemonType.GROUND,
            PokemonType.ROCK,
            PokemonType.BUG,
            PokemonType.GHOST,
            PokemonType.STEEL -> MoveCategory.PHYSICAL

            PokemonType.FIRE,
            PokemonType.WATER,
            PokemonType.GRASS,
            PokemonType.ELECTRIC,
            PokemonType.PSYCHIC,
            PokemonType.ICE,
            PokemonType.DRAGON,
            PokemonType.DARK,
            PokemonType.FAIRY,
            PokemonType.STELLAR -> MoveCategory.SPECIAL
        }
    }

    fun resolveMoveCategory(
        moveInfo: MoveInfo,
        profile: RomHackProfile
    ): MoveCategory? {
        if (!MoveDatabase.isKnown(moveInfo.id)) return null
        if (moveInfo.category == MoveCategory.STATUS) return MoveCategory.STATUS
        if (profile.hasPhysSpecSplit) return moveInfo.category
        return categoryForType(moveInfo.type)
    }

    fun confidence(
        moveType: PokemonType,
        defenderType1: PokemonType?,
        defenderType2: PokemonType? = null,
        steelResistsGhostDark: Boolean = false,
        dataPack: GameDataPack? = null
    ): EffectivenessLabel? {
        if (defenderType1 == null) return null
        val mult1 = if (dataPack != null) {
            dataPack.getEffectiveness(moveType, defenderType1)
        } else {
            TypeChart.getEffectiveness(moveType, defenderType1, steelResistsGhostDark).toDouble()
        }
        var mult = mult1
        if (defenderType2 != null) {
            val mult2 = if (dataPack != null) {
                dataPack.getEffectiveness(moveType, defenderType2)
            } else {
                TypeChart.getEffectiveness(moveType, defenderType2, steelResistsGhostDark).toDouble()
            }
            mult *= mult2
        }
        return labelFromMultiplier(mult)
    }

    fun evaluate(
        moveId: Int,
        category: MoveCategory?,
        defender: ParsedPokemon?,
        profile: RomHackProfile,
        runtimeTrust: com.dualdex.romhack.RuntimeRomTrust? = null,
        dataPack: GameDataPack = GameDataPackRegistry.getForProfile(profile.engine, profile.hasPhysSpecSplit, profile.gameDataPackId),
        /** The type [moveId] has for its user when that is not its listed type. */
        moveType: PokemonType? = null
    ): Pair<EffectivenessLabel?, DataConfidence> {
        if (moveId <= 0 || (if (profile.gameDataPackId.equals("unbound_exact", true))
                dataPack.getMove(moveId) == null else !MoveDatabase.isKnown(moveId))) {
            return null to DataConfidence.UNAVAILABLE
        }
        if (isStatMove(category)) {
            return null to DataConfidence.UNAVAILABLE
        }
        if (defender == null || defender.isEmpty || !defender.isValid) {
            return null to DataConfidence.UNAVAILABLE
        }
        val (defT1, defT2) = defenderTypesOf(defender, profile, dataPack)
        if (defT1 == null) {
            return null to DataConfidence.UNAVAILABLE
        }
        val pack = dataPack
        val label = confidence(moveType ?: MoveDatabase.get(moveId, pack).type, defT1, defT2, profile.steelResistsGhostDark, pack)
        val resolvedDefender = pack.getSpeciesByRomSpeciesId(defender.species)
        val defenderAuthorityId = resolvedDefender?.id ?: defender.species
        val defenderDataAuthoritative = profile.customSpecies.containsKey(defender.species) ||
                pack.isSpeciesAuthoritative(defenderAuthorityId)
        val confidence = if (label != null && runtimeTrust?.exactRuntimeVerified == true &&
            pack.isMoveAuthoritative(moveId) && defenderDataAuthoritative) {
            DataConfidence.VERIFIED
        } else if (label != null) {
            DataConfidence.ESTIMATE
        } else {
            DataConfidence.UNAVAILABLE
        }
        return label to confidence
    }

    fun labelFor(
        moveType: PokemonType,
        defenderType1: PokemonType?,
        defenderType2: PokemonType? = null,
        steelResistsGhostDark: Boolean = false
    ): String = confidence(moveType, defenderType1, defenderType2, steelResistsGhostDark)?.displayName ?: UNAVAILABLE

    private fun labelFromMultiplier(mult: Double): EffectivenessLabel = when {
        mult <= 0.0 -> EffectivenessLabel.NO_EFFECT
        mult >= 4.0 -> EffectivenessLabel.EXTREMELY_EFFECTIVE
        mult >= 2.0 -> EffectivenessLabel.SUPER_EFFECTIVE
        mult >= 1.0 -> EffectivenessLabel.NEUTRAL
        mult >= 0.5 -> EffectivenessLabel.NOT_VERY_EFFECTIVE
        else -> EffectivenessLabel.EXTREMELY_NOT_EFFECTIVE
    }

    fun defenderTypesOf(
        defender: ParsedPokemon?,
        profile: RomHackProfile,
        dataPack: GameDataPack = GameDataPackRegistry.getForProfile(profile.engine, profile.hasPhysSpecSplit, profile.gameDataPackId)
    ): Pair<PokemonType?, PokemonType?> {
        if (defender == null || defender.isEmpty || !defender.isValid) return null to null
        return speciesTypesOf(defender.species, profile, dataPack)
    }

    /** Listed typing of one ROM species id; both null when it is not known for this ROM. */
    fun speciesTypesOf(romSpeciesId: Int, profile: RomHackProfile, dataPack: GameDataPack): Pair<PokemonType?, PokemonType?> {
        val customOverride = profile.customSpecies[romSpeciesId]
        if (customOverride != null) {
            val t1 = PokemonType.fromString(customOverride.type1)
            val t2 = PokemonType.fromString(customOverride.type2)?.takeIf { it != t1 }
            return t1 to t2
        }
        val species = dataPack.getSpeciesByRomSpeciesId(romSpeciesId) ?: return null to null
        val t1 = species.type1
        val t2 = species.type2?.takeIf { it != t1 }
        return t1 to t2
    }

    @Deprecated("Use overload with profile")
    fun defenderTypesOf(defender: ParsedPokemon?): Pair<PokemonType?, PokemonType?> {
        return defenderTypesOf(defender, RomHackProfile.DEFAULT_FIRERED)
    }
}

data class MovePresentation(
    val moveId: Int,
    val name: String,
    val typeName: String,
    val category: MoveCategory?,
    val basePower: Int?,
    val accuracy: Int?,
    val maxPp: Int?,
    val currentPp: Int?,
    val description: String,
    val effectiveness: String,
    val effectivenessConfidence: DataConfidence,
    val damageConfidence: DamageConfidence,
    val repeatedStrike: com.dualdex.calculator.RepeatedStrikeResult? = null,
    val minDamage: Int,
    val maxDamage: Int,
    val damageRange: List<Int>,
    /** Every damage roll with its multiplicity; empty when no exact single-hit distribution exists. */
    val damageRolls: List<Int> = emptyList(),
    val koChanceText: String,
    val damageScope: String? = null,
    val isKnown: Boolean = true,
    /** Exact production-boundary refusal reasons, retained for inspection and regression tests. */
    val damageLimitations: List<CalcLimitation> = emptyList(),
    /** All ability-specific refusal details; these remain structured until the move card renders. */
    val damageAbilityBlockers: List<HnsAbilityRequestDecision> = emptyList(),
    /** All held-item refusal details (side + exact pinned item identity). */
    val damageItemBlockers: List<com.dualdex.calculator.HnsItemRequestDecision> = emptyList(),
    /** Every refusal blocker (state, ability, item, mechanic) in display order. */
    val damageBlockers: List<DamageBlockerPresentation> = emptyList(),
    /** Structured named mechanics neutralized for this estimate. */
    val damageIgnoredMechanics: List<DamageBlockerPresentation> = emptyList(),
    /** Short human-readable reason shown after the generic unavailable label when available. */
    val damageUnavailableReason: String? = null,
    val calculatorSupport: CalcSupport? = null,
    val variablePowerDescription: String? = null,
    /** A party move listed for a transformed battler whose copied moves were not read: never selectable. */
    val isCurrentMoveUnread: Boolean = false
) {
    val isStatMove: Boolean get() = category == MoveCategory.STATUS
    val hasDamage: Boolean get() = damageConfidence == DamageConfidence.VERIFIED && maxDamage > 0
    val effectivenessVerified: Boolean get() = effectivenessConfidence == DataConfidence.VERIFIED
    val damageVerified: Boolean get() = damageConfidence == DamageConfidence.VERIFIED

    /** What a Gen 1/2 estimate leaves out; null when nothing, or when there is no estimate. */
    val damageCaveat: String?
        get() = Gen12CalcInputs.caveatText(damageLimitations).takeIf { damageConfidence == DamageConfidence.ESTIMATE }

    /**
     * The compact unavailable text for the move card: one line for a single blocker (plus the observed
     * mask for a field condition), otherwise the typed count followed by one short line per blocker.
     * Never a concatenated single line.
     */
    val damageUnavailableText: String
        get() = DamageBlockerPresentation.unavailableText(damageBlockers, damageUnavailableReason)

    val ppDisplay: String get() = when {
        maxPp != null && currentPp != null -> "$currentPp/$maxPp"
        maxPp != null -> "??/$maxPp"
        currentPp != null -> "$currentPp/—"
        else -> "??/—"
    }

    val powerDisplay: String get() = variablePowerDescription ?: com.dualdex.pokemon.movePowerDisplay(moveId, basePower)
    val accuracyDisplay: String get() = accuracy?.takeIf { it > 0 }?.let { "$it%" } ?: "—"

    val categoryDisplay: String get() = when (category) {
        MoveCategory.PHYSICAL -> "Phys"
        MoveCategory.SPECIAL -> "Spec"
        MoveCategory.STATUS -> "Status"
        null -> "—"
    }

    val damageDisplayText: String get() = (damageScope?.let { "$it · " } ?: "") + when (damageConfidence) {
        DamageConfidence.VERIFIED -> {
            if (maxDamage > 0) {
                "$minDamage-$maxDamage" + if (koChanceText.isNotBlank()) " · $koChanceText" else ""
            } else {
                "0"
            }
        }
        DamageConfidence.ESTIMATE -> {
            if (repeatedStrike != null || maxDamage >= 0) {
                (repeatedStrike?.let { "${it.presentation} (Estimate)" } ?: "$minDamage-$maxDamage (Estimate)") +
                    (if (koChanceText.isNotBlank()) " · $koChanceText" else "") +
                    DamageBlockerPresentation.ignoredText(damageIgnoredMechanics)
            } else {
                "Estimate unavailable"
            }
        }
        DamageConfidence.UNAVAILABLE -> "Damage unavailable for this ROM/profile"
    }

    companion object {
        const val UNVERIFIED_LABEL = "Unverified"
        const val UNAVAILABLE_LABEL = "Damage unavailable for this ROM/profile"
    }
}

object MovePresentationFactory {

    fun descriptionFor(
        isKnown: Boolean,
        moveInfo: MoveInfo?,
        category: MoveCategory?,
        attackerLevel: Int,
        defenderLevel: Int
    ): String {
        if (!isKnown || moveInfo == null) {
            return "Move metadata unavailable for this ROM/profile"
        }
        val parts = mutableListOf<String>()
        parts += if (category == MoveCategory.STATUS) {
            "Status move (no direct damage)"
        } else if (category != null) {
            "Damage via ${category.displayName} stat"
        } else {
            "Category unavailable"
        }
        if (moveInfo.power > 0) parts += "BP ${moveInfo.power}"
        if (moveInfo.accuracy > 0) parts += "${moveInfo.accuracy}% acc"
        if (moveInfo.pp > 0) parts += "max ${moveInfo.pp} PP"
        if (attackerLevel > 0 && defenderLevel > 0 && attackerLevel != defenderLevel) {
            parts += "Lv $attackerLevel vs Lv $defenderLevel"
        }
        return parts.joinToString(" · ")
    }

    fun isAttackerVerified(attacker: ParsedPokemon, profile: RomHackProfile, runtimeTrust: com.dualdex.romhack.RuntimeRomTrust? = null): Boolean =
        ParticipantSummaryBuilder.isParticipantVerified(attacker, profile, runtimeTrust)
}

data class BattleParticipantSummary(
    val slot: Int,
    val displayName: String,
    val speciesName: String,
    val level: Int,
    val currentHp: Int,
    val maxHp: Int,
    val typeNames: List<String>,
    val statNames: List<Pair<String, Int>>,
    val moveNames: List<String>,
    val isVerified: Boolean,
    val isMissing: Boolean,
    val confidence: DataConfidence = if (isVerified) DataConfidence.VERIFIED else DataConfidence.UNAVAILABLE,
    val statStages: StatStages? = StatStages(),
    val effectiveSpeed: Int? = null
) {
    val hpDisplay: String get() = "$currentHp/$maxHp"
    val isEmpty: Boolean get() = isMissing && !isVerified

    companion object {
        val UNVERIFIED = BattleParticipantSummary(
            slot = -1,
            displayName = "?",
            speciesName = "?",
            level = 0,
            currentHp = 0,
            maxHp = 0,
            typeNames = emptyList(),
            statNames = emptyList(),
            moveNames = emptyList(),
            isVerified = false,
            isMissing = true,
            confidence = DataConfidence.UNAVAILABLE,
            statStages = null,
            effectiveSpeed = null
        )
    }
}

object ParticipantSummaryBuilder {

    fun isMemoryVerified(
        mon: ParsedPokemon,
        runtimeTrust: com.dualdex.romhack.RuntimeRomTrust? = null
    ): Boolean = !mon.isEmpty && mon.isValid && mon.level > 0 && runtimeTrust?.exactRuntimeVerified == true

    fun isParticipantVerified(
        mon: ParsedPokemon,
        profile: RomHackProfile,
        runtimeTrust: com.dualdex.romhack.RuntimeRomTrust? = null,
        dataPack: GameDataPack = GameDataPackRegistry.getForProfile(profile.engine, profile.hasPhysSpecSplit, profile.gameDataPackId)
    ): Boolean {
        if (!isMemoryVerified(mon, runtimeTrust)) return false
        val pack = dataPack
        val custom = profile.customSpecies[mon.species]
        val species = pack.getSpeciesByRomSpeciesId(mon.species)
        if (custom == null && species == null) return false
        val authorityId = species?.id ?: mon.species
        val metadataAuthoritative = profile.customSpecies.containsKey(mon.species) || pack.isSpeciesAuthoritative(authorityId)
        return metadataAuthoritative &&
            (custom?.name?.isNotBlank() == true || species?.name?.isNotBlank() == true)
    }

    fun build(
        mon: ParsedPokemon?,
        slot: Int,
        profile: RomHackProfile,
        statStages: StatStages? = StatStages(),
        runtimeTrust: com.dualdex.romhack.RuntimeRomTrust? = null,
        dataPack: GameDataPack = GameDataPackRegistry.getForProfile(profile.engine, profile.hasPhysSpecSplit, profile.gameDataPackId)
    ): BattleParticipantSummary {
        if (mon == null || mon.isEmpty || !mon.isValid) {
            return BattleParticipantSummary(
                slot = slot,
                displayName = if (mon == null) "?" else mon.nickname.trim().ifEmpty { "?" },
                speciesName = "?",
                level = 0,
                currentHp = 0,
                maxHp = 0,
                typeNames = emptyList(),
                statNames = emptyList(),
                moveNames = emptyList(),
                isVerified = false,
                isMissing = mon == null,
                confidence = DataConfidence.UNAVAILABLE,
                statStages = statStages,
                effectiveSpeed = null
            )
        }
        val custom = profile.customSpecies[mon.species]
        val pack = dataPack
        val packSpecies = pack.getSpeciesByRomSpeciesId(mon.species)
        val isKnown = custom != null || packSpecies != null
        val authorityId = packSpecies?.id ?: mon.species
        val metadataAuthoritative = custom != null || pack.isSpeciesAuthoritative(authorityId)
        val memoryVerified = isMemoryVerified(mon, runtimeTrust)
        val verified = memoryVerified && metadataAuthoritative

        val speciesName: String
        val displayName: String
        val types: List<String>

        if (custom != null) {
            speciesName = custom.name
            displayName = mon.nickname.trim().ifEmpty { custom.name }
            types = listOfNotNull(custom.type1, custom.type2)
        } else if (packSpecies != null) {
            val sp = packSpecies
            speciesName = sp.name
            displayName = mon.nickname.trim().ifEmpty { sp.name }
            types = listOfNotNull(sp.type1.displayName, sp.type2?.takeIf { it != sp.type1 }?.displayName)
        } else {
            // Unknown species: do NOT fabricate data or Normal typing!
            speciesName = "Unknown (#${mon.species})"
            displayName = mon.nickname.trim().ifEmpty { "Unknown (#${mon.species})" }
            types = emptyList()
        }

        val stats = listOf("HP" to mon.maxHp, "Atk" to mon.attack, "Def" to mon.defense) +
            (if (pack.generation == 1) listOf("Spc" to mon.spAttack)
            else listOf("SpA" to mon.spAttack, "SpD" to mon.spDefense)) +
            ("Spe" to mon.speed)
        val moves = mon.moves.toList().map { id ->
            if (id > 0) {
                if (profile.gameDataPackId.equals("unbound_exact", true) || pack.generation <= 2) {
                    pack.getMove(id)?.name ?: "Unknown Move (#$id)"
                } else if (MoveDatabase.isKnown(id)) MoveDatabase.get(id).name else "Unknown Move (#$id)"
            } else {
                "—"
            }
        }
        val confidence = when {
            verified -> DataConfidence.VERIFIED
            isKnown && (profile.isVerified || memoryVerified) -> DataConfidence.ESTIMATE
            else -> DataConfidence.UNAVAILABLE
        }

        val isParalyzed = (mon.statusCondition and (1L shl 6)) != 0L
        val effSpeed = if (pack.generation <= 2) mon.speed.takeIf { statStages != null } else statStages?.let {
            val speed = (mon.speed * StatStages.statMultiplier(it.spe)).toInt()
            if (isParalyzed) (speed * 0.25).toInt().coerceAtLeast(1) else speed
        }

        return BattleParticipantSummary(
            slot = slot,
            displayName = displayName,
            speciesName = speciesName,
            level = mon.level,
            currentHp = mon.currentHp,
            maxHp = mon.maxHp,
            typeNames = types,
            statNames = stats,
            moveNames = moves,
            isVerified = verified,
            isMissing = false,
            confidence = confidence,
            statStages = statStages,
            effectiveSpeed = effSpeed
        )
    }

    @Deprecated("Use overload with profile")
    fun build(mon: ParsedPokemon?, slot: Int): BattleParticipantSummary {
        return build(mon, slot, RomHackProfile.DEFAULT_FIRERED)
    }
}

object BattlePresentationBuilder {

    /**
     * Every current move slot of the active [attacker], as the Battle tab and the glance HUD both
     * show it. When Transform replaced moves that were not read, the party moves are only listed:
     * without a target they get no damage, effectiveness or KO claim, and they cannot be selected.
     */
    fun buildMoveSlots(
        attacker: ParsedPokemon,
        defender: ParsedPokemon?,
        profile: RomHackProfile,
        runtimeTrust: RuntimeRomTrust?,
        calculator: BattleDamageCalculator,
        attackerStages: StatStages?,
        defenderStages: StatStages?,
        context: BattleHnsCalculationContext,
        dataPack: GameDataPack,
        gen12Battle: Gen12LiveBattle? = null,
        foeItem: FoeItemIntel? = null
    ): List<MovePresentation?> {
        val remainingPp = PartyMovePp.ofActiveBattler(attacker, context)
        val unread = PartyMovePp.areCurrentMovesUnread(context)
        val target = defender.takeUnless { unread }
        return MoveTileModels.bySourceSlot(PartyMovePp.currentMoves(attacker, context.livePlayerMoves)) { slot, moveId ->
            build(
                moveInfo = MoveDatabase.get(moveId, dataPack),
                currentPp = remainingPp.getOrNull(slot),
                attacker = attacker,
                defender = target,
                profile = profile,
                runtimeTrust = runtimeTrust,
                calculator = calculator,
                attackerStages = attackerStages,
                defenderStages = defenderStages,
                hnsCalculationContext = context,
                dataPack = dataPack,
                gen12Battle = gen12Battle,
                foeItem = foeItem
            ).copy(isCurrentMoveUnread = unread)
        }
    }

    fun build(
        moveInfo: MoveInfo,
        currentPp: Int?,
        attacker: ParsedPokemon,
        defender: ParsedPokemon?,
        profile: RomHackProfile,
        runtimeTrust: com.dualdex.romhack.RuntimeRomTrust? = null,
        calculator: BattleDamageCalculator = DefaultBattleDamageCalculator,
        attackerStages: StatStages? = StatStages(),
        defenderStages: StatStages? = StatStages(),
        weather: WeatherType = WeatherType.NONE,
        defenderSide: SideEffects = SideEffects(),
        hnsCalculationContext: BattleHnsCalculationContext? = null,
        dataPack: GameDataPack = GameDataPackRegistry.getForProfile(profile.engine, profile.hasPhysSpecSplit, profile.gameDataPackId),
        gen12Battle: Gen12LiveBattle? = null,
        // Only a revealed foe item is assumed for estimates that use the party record.
        foeItem: FoeItemIntel? = null
    ): MovePresentation {
        val pack = dataPack
        val moveKnown = if (profile.gameDataPackId.equals("unbound_exact", true) || pack.generation <= 2) {
            pack.getMove(moveInfo.id) != null
        } else MoveDatabase.isKnown(moveInfo.id)
        val resolvedMoveInfo = if (moveKnown) {
            Gen2HiddenPower.resolve(MoveDatabase.get(moveInfo.id, pack), attacker, pack.generation)
        } else moveInfo
        val hiddenPowerUnresolved = moveKnown && Gen2HiddenPower.isUnresolved(resolvedMoveInfo, pack.generation)
        val attackerLevel = attacker.level.coerceAtLeast(1)
        val defenderLevel = defender?.level ?: attackerLevel

        val hnsDamage = if (moveKnown && CalcCapabilityPolicy.capabilityFor(profile)?.ruleset == CalcRuleset.HNS_2_0_5) {
            BattleHnsDamagePresenter.build(
                moveInfo = resolvedMoveInfo,
                defender = defender,
                profile = profile,
                runtimeTrust = runtimeTrust,
                context = hnsCalculationContext,
                calculator = calculator,
                attackerStages = attackerStages,
                defenderStages = defenderStages
            )
        } else {
            null
        }
        val category = if (moveKnown) {
            when {
                hnsDamage != null -> hnsDamage.category
                hiddenPowerUnresolved -> null
                else -> MoveEffectiveness.resolveMoveCategory(resolvedMoveInfo, profile)
            }
        } else null

        val description = MovePresentationFactory.descriptionFor(
            isKnown = moveKnown,
            moveInfo = resolvedMoveInfo.takeIf { moveKnown },
            category = category,
            attackerLevel = attackerLevel,
            defenderLevel = defenderLevel
        )

        // Evaluate effectiveness
        val (effLabel, effConfidence) = if (moveKnown && hnsDamage != null) {
            hnsDamage.effectiveness to hnsDamage.effectivenessConfidence
        } else if (moveKnown && !hiddenPowerUnresolved && gen12Battle?.enemyTypesAreSpeciesTypes != false) {
            MoveEffectiveness.evaluate(
                resolvedMoveInfo.id, category, defender, profile, runtimeTrust, pack, moveType = resolvedMoveInfo.type
            )
        } else {
            // A changed defender type or an unknown Hidden Power has no honest effectiveness.
            null to DataConfidence.UNAVAILABLE
        }

        // Evaluate damage
        var damageConfidence = DamageConfidence.UNAVAILABLE
        var repeatedStrike: com.dualdex.calculator.RepeatedStrikeResult? = null
        var minDamage = 0
        var maxDamage = 0
        var range: List<Int> = emptyList()
        var rolls: List<Int> = emptyList()
        var koChance = ""
        var damageScope: String? = null
        var gen12Verdict: CalcCapabilityVerdict? = null

        val defenderSpeciesKnown = defender != null && !defender.isEmpty && defender.isValid &&
                (profile.customSpecies.containsKey(defender.species) || SpeciesDatabase.isKnown(defender.species))
        val attackerSpeciesKnown = !attacker.isEmpty && attacker.isValid &&
                (profile.customSpecies.containsKey(attacker.species) || SpeciesDatabase.isKnown(attacker.species))

        val canCalculate = moveKnown &&
                category != MoveCategory.STATUS &&
                resolvedMoveInfo.power > 0 &&
                attackerSpeciesKnown &&
                defenderSpeciesKnown &&
                defender != null &&
                profile.isSupportedVanillaGen3()

        if (hnsDamage != null) {
            damageConfidence = hnsDamage.confidence
            repeatedStrike = hnsDamage.repeatedStrike
            minDamage = hnsDamage.minDamage
            maxDamage = hnsDamage.maxDamage
            range = hnsDamage.range
            rolls = hnsDamage.damageRolls
            koChance = hnsDamage.koChanceText
            damageScope = hnsDamage.damageScope
        } else if (gen12Battle != null && moveKnown && category != MoveCategory.STATUS) {
            val outcome = gen12Outcome(gen12Battle, resolvedMoveInfo, attacker, defender, profile, runtimeTrust, pack, foeItem)
            gen12Verdict = when (outcome) {
                is CalcRequestOutcome.Ready -> outcome.verdict
                is CalcRequestOutcome.Refused -> outcome.verdict
                null -> null
            }
            if (outcome is CalcRequestOutcome.Ready) {
                val response = CalcAuthorizedExecution.calculate(outcome.verdict) { calculator.calculate(it) }
                if (response.success) {
                    damageConfidence = DamageConfidence.ESTIMATE
                    minDamage = response.minDamage
                    maxDamage = response.maxDamage
                    range = response.range
                    rolls = response.exactRolls
                    koChance = response.koChanceText
                }
            }
        } else if (canCalculate && attackerStages != null && defenderStages != null) {
            val request = buildDamageRequest(
                attacker = attacker,
                defender = defender?.withRevealedItem(foeItem),
                moveName = resolvedMoveInfo.name,
                natureName = attacker.natureName,
                profile = profile,
                attackerStages = attackerStages,
                defenderStages = defenderStages,
                weather = weather,
                defenderSide = defenderSide,
                dataPack = pack
            )
            val response = calculator.calculate(request)
            if (response.success && response.maxDamage > 0 && !response.isPerHitOnly) {
                // Live battle context omits abilities, weather and side effects.  A useful range
                // is still an estimate, never an asserted final battle result.
                damageConfidence = DamageConfidence.ESTIMATE
                repeatedStrike = response.repeatedStrike
                minDamage = response.minDamage
                maxDamage = response.maxDamage
                range = response.range
                rolls = response.exactRolls
                koChance = response.koChanceText
                damageScope = response.damageScope
            }
        }

        return MovePresentation(
            moveId = resolvedMoveInfo.id,
            name = if (moveKnown) resolvedMoveInfo.name else "Unknown Move (#${resolvedMoveInfo.id})",
            typeName = when {
                !moveKnown || hiddenPowerUnresolved -> MoveEffectiveness.UNAVAILABLE
                hnsDamage != null -> hnsDamage.moveType?.displayName ?: MoveEffectiveness.UNAVAILABLE
                else -> resolvedMoveInfo.type.displayName
            },
            category = category,
            basePower = if (moveKnown) resolvedMoveInfo.power else null,
            variablePowerDescription = if (moveKnown) resolvedMoveInfo.variablePowerDescription else null,
            accuracy = if (moveKnown) resolvedMoveInfo.accuracy else null,
            maxPp = if (moveKnown) resolvedMoveInfo.pp else null,
            currentPp = currentPp,
            description = description,
            effectiveness = effLabel?.displayName ?: MoveEffectiveness.UNAVAILABLE,
            effectivenessConfidence = effConfidence,
            damageConfidence = damageConfidence,
            repeatedStrike = repeatedStrike,
            minDamage = minDamage,
            maxDamage = maxDamage,
            damageRange = range,
            damageRolls = rolls,
            koChanceText = if (damageConfidence == DamageConfidence.UNAVAILABLE) koChance else KoClaims.text(
                koChance, resolvedMoveInfo.name, resolvedMoveInfo.id, pack,
                singleTurnScope = damageScope != null || repeatedStrike != null,
                pp = currentPp
            ),
            damageScope = damageScope,
            isKnown = moveKnown,
            damageLimitations = hnsDamage?.limitations ?: gen12Verdict?.limitations.orEmpty(),
            damageAbilityBlockers = hnsDamage?.abilityBlockers.orEmpty(),
            damageItemBlockers = hnsDamage?.itemBlockers.orEmpty(),
            damageBlockers = hnsDamage?.blockers.orEmpty(),
            damageIgnoredMechanics = hnsDamage?.ignoredMechanics.orEmpty(),
            damageUnavailableReason = hnsDamage?.unavailableReason
                ?: gen12Verdict?.blockingLimitations?.firstOrNull()?.let(CalcCapabilityVerdict::describe),
            calculatorSupport = hnsDamage?.support ?: gen12Verdict?.support
        )
    }

    /**
     * Authorizes one move of an observed Game Boy battle. Null when the shown pair is not the pair in
     * the battle structs; a battler that cannot be calculated with is refused with its reason.
     */
    private fun gen12Outcome(
        battle: Gen12LiveBattle,
        move: MoveInfo,
        attacker: ParsedPokemon,
        defender: ParsedPokemon?,
        profile: RomHackProfile,
        runtimeTrust: RuntimeRomTrust?,
        pack: GameDataPack,
        foeItem: FoeItemIntel?
    ): CalcRequestOutcome? {
        if (attacker != battle.player || defender != battle.enemy) return null
        val visibleBattle = battle.copy(enemy = battle.enemy.withRevealedItem(foeItem))
        return CalcRequestBoundary.build(
            profile = profile,
            trust = runtimeTrust,
            attacker = Gen12LiveOperands.player(battle, pack) ?: return null,
            defender = Gen12LiveOperands.enemy(visibleBattle, pack) ?: return null,
            move = CalcMoveInput(name = move.name),
            field = CalcFieldInput(gameType = CalcGameTypes.SINGLES),
            activeBattle = true,
            battlePresence = BattlePresence.OBSERVED
        )
    }
}

enum class StatusCondition(val displayName: String) {
    UNKNOWN("Unknown / Unavailable"),
    HEALTHY("Healthy"),
    SLEEP("Sleep"),
    POISON("Poison"),
    BURN("Burn"),
    FREEZE("Freeze"),
    PARALYSIS("Paralysis"),
    BAD_POISON("Bad Poison")
}

object StatusConditionDecoder {
    private const val SLEEP_MASK = 0x7L
    private const val POISON_MASK = 1L shl 3
    private const val BURN_MASK = 1L shl 4
    private const val FREEZE_MASK = 1L shl 5
    private const val PARALYSIS_MASK = 1L shl 6
    private const val BAD_POISON_MASK = 1L shl 7

    fun decode(statusCondition: Long): StatusCondition {
        return when {
            statusCondition and BAD_POISON_MASK != 0L -> StatusCondition.BAD_POISON
            statusCondition and SLEEP_MASK != 0L -> StatusCondition.SLEEP
            statusCondition and POISON_MASK != 0L -> StatusCondition.POISON
            statusCondition and BURN_MASK != 0L -> StatusCondition.BURN
            statusCondition and FREEZE_MASK != 0L -> StatusCondition.FREEZE
            statusCondition and PARALYSIS_MASK != 0L -> StatusCondition.PARALYSIS
            else -> StatusCondition.HEALTHY
        }
    }
}

data class FieldStatusData(
    val inBattle: Boolean,
    val participant: BattleParticipantSummary,
    val opponent: BattleParticipantSummary,
    val condition: StatusCondition,
    val conditionVerified: Boolean,
    val effectivenessNotes: List<String>,
    val damageNotes: List<String>,
    val weather: WeatherType = WeatherType.NONE,
    val playerSide: SideEffects = SideEffects(),
    val enemySide: SideEffects = SideEffects(),
    val speedComparison: SpeedComparison? = null
) {
    val isMissingData: Boolean get() = participant.isEmpty || opponent.isEmpty
}

object FieldStatusBuilder {

    fun build(
        inBattle: Boolean,
        attacker: ParsedPokemon?,
        defender: ParsedPokemon?,
        attackerSlot: Int = 0,
        profile: RomHackProfile = RomHackProfile.DEFAULT_FIRERED,
        playerStages: StatStages? = StatStages(),
        enemyStages: StatStages? = StatStages(),
        weather: WeatherType = WeatherType.NONE,
        playerSide: SideEffects = SideEffects(),
        enemySide: SideEffects = SideEffects(),
        runtimeTrust: com.dualdex.romhack.RuntimeRomTrust? = null,
        dataPack: GameDataPack = GameDataPackRegistry.getForProfile(profile.engine, profile.hasPhysSpecSplit, profile.gameDataPackId)
    ): FieldStatusData {
        val participant = ParticipantSummaryBuilder.build(attacker, attackerSlot, profile, playerStages, runtimeTrust, dataPack)
        val opponent = ParticipantSummaryBuilder.build(defender, -1, profile, enemyStages, runtimeTrust, dataPack)
        val condition = if (attacker != null && attacker.isValid && !attacker.isEmpty) {
            StatusConditionDecoder.decode(attacker.statusCondition)
        } else {
            StatusCondition.UNKNOWN
        }
        val conditionVerified = attacker != null && ParticipantSummaryBuilder.isMemoryVerified(attacker, runtimeTrust)

        val speedComp = if (attacker != null && defender != null && !attacker.isEmpty && !defender.isEmpty && attacker.isValid && defender.isValid) {
            SpeedComparison.ofBattlers(
                player = attacker,
                playerStages = playerStages,
                enemy = defender,
                enemyStages = enemyStages,
                dataPack = dataPack,
                playerTailwind = playerSide.tailwind,
                enemyTailwind = enemySide.tailwind
            )
        } else null

        val notes = mutableListOf<String>()
        val moves = attacker?.moves
        if (moves != null) {
            for (id in moves) {
                if (id <= 0) continue
                val info = if (profile.gameDataPackId.equals("unbound_exact", true) || dataPack.generation <= 2) {
                    dataPack.getMove(id)
                } else MoveDatabase.get(id).takeIf { MoveDatabase.isKnown(id) }
                if (info == null) {
                    notes += "Move #$id: ${MoveEffectiveness.UNAVAILABLE}"
                    continue
                }
                val (effLabel, _) = MoveEffectiveness.evaluate(id, info.category, defender, profile, runtimeTrust, dataPack)
                if (effLabel == null && !MoveEffectiveness.isStatMove(info.category)) {
                    notes += "${info.name}: ${MoveEffectiveness.UNAVAILABLE}"
                }
            }
        }

        val damageNotes = mutableListOf<String>()
        if (participant.isEmpty) damageNotes += "Attacker data unavailable"
        if (opponent.isEmpty) damageNotes += "Opponent data unavailable"
        if (!profile.isSupportedVanillaGen3() && Gen12CalcInputs.rulesetFor(profile) == null) {
            damageNotes += "Damage calculations unavailable for ${profile.name} (custom/split mechanics)"
        }

        return FieldStatusData(
            inBattle = inBattle,
            participant = participant,
            opponent = opponent,
            condition = condition,
            conditionVerified = conditionVerified,
            effectivenessNotes = notes,
            damageNotes = damageNotes,
            weather = weather,
            playerSide = playerSide,
            enemySide = enemySide,
            speedComparison = speedComp
        )
    }

    @Deprecated("Use overload with inBattle and profile")
    fun build(
        attacker: ParsedPokemon?,
        defender: ParsedPokemon?,
        attackerSlot: Int,
        steelResistsGhostDark: Boolean
    ): FieldStatusData {
        return build(
            inBattle = attacker != null && !attacker.isEmpty,
            attacker = attacker,
            defender = defender,
            attackerSlot = attackerSlot,
            profile = RomHackProfile.DEFAULT_FIRERED.copy(steelResistsGhostDark = steelResistsGhostDark)
        )
    }
}

fun buildDamageRequest(
    attacker: ParsedPokemon,
    defender: ParsedPokemon?,
    moveName: String,
    natureName: String,
    profile: RomHackProfile = RomHackProfile.DEFAULT_FIRERED,
    attackerStages: StatStages = StatStages(),
    defenderStages: StatStages = StatStages(),
    weather: WeatherType = WeatherType.NONE,
    defenderSide: SideEffects = SideEffects(),
    dataPack: GameDataPack = GameDataPackRegistry.getForProfile(profile.engine, profile.hasPhysSpecSplit, profile.gameDataPackId)
): DamageCalculationRequest {
    val pack = dataPack
    val attackerSpecies = profile.customSpecies[attacker.species]?.name
        ?: pack.getSpeciesByRomSpeciesId(attacker.species)?.name
        ?: "Pokemon #${attacker.species}"
    val attackerStatusStr = when {
        (attacker.statusCondition and (1L shl 7)) != 0L -> "tox"
        (attacker.statusCondition and (1L shl 3)) != 0L -> "psn"
        (attacker.statusCondition and (1L shl 4)) != 0L -> "brn"
        (attacker.statusCondition and (1L shl 5)) != 0L -> "frz"
        (attacker.statusCondition and (1L shl 6)) != 0L -> "par"
        (attacker.statusCondition and 0x7L) != 0L -> "slp"
        else -> null
    }
    val attackerInput = CalcPokemonInput(
        species = attackerSpecies,
        level = attacker.level.takeIf { it > 0 } ?: 50,
        item = if (attacker.heldItemKnown && attacker.heldItem > 0) ItemDatabase.get(attacker.heldItem).name else null,
        nature = natureName,
        curHP = attacker.currentHp.takeIf { it > 0 } ?: attacker.maxHp.takeIf { it > 0 },
        status = attackerStatusStr,
        boosts = attackerStages.toBoostStatBlock(),
        ivs = StatBlock(
            hp = attacker.hpIv,
            atk = attacker.attackIv,
            def = attacker.defenseIv,
            spa = attacker.spAttackIv,
            spd = attacker.spDefenseIv,
            spe = attacker.speedIv
        ),
        evs = StatBlock(
            hp = attacker.hpEv,
            atk = attacker.attackEv,
            def = attacker.defenseEv,
            spa = attacker.spAttackEv,
            spd = attacker.spDefenseEv,
            spe = attacker.speedEv
        )
    )
    val defenderSpecies = defender?.let {
        profile.customSpecies[it.species]?.name
            ?: pack.getSpeciesByRomSpeciesId(it.species)?.name
            ?: "Pokemon #${it.species}"
    }
        ?: attackerSpecies
    val defenderInput = if (defender != null) {
        val defenderStatusStr = when {
            (defender.statusCondition and (1L shl 7)) != 0L -> "tox"
            (defender.statusCondition and (1L shl 3)) != 0L -> "psn"
            (defender.statusCondition and (1L shl 4)) != 0L -> "brn"
            (defender.statusCondition and (1L shl 5)) != 0L -> "frz"
            (defender.statusCondition and (1L shl 6)) != 0L -> "par"
            (defender.statusCondition and 0x7L) != 0L -> "slp"
            else -> null
        }
        CalcPokemonInput(
            species = defenderSpecies,
            level = defender.level.takeIf { it > 0 } ?: 50,
            item = if (defender.heldItemKnown && defender.heldItem > 0) ItemDatabase.get(defender.heldItem).name else null,
            nature = defender.natureName,
            curHP = defender.currentHp.takeIf { it > 0 } ?: defender.maxHp.takeIf { it > 0 },
            status = defenderStatusStr,
            boosts = defenderStages.toBoostStatBlock(),
            ivs = StatBlock(
                hp = defender.hpIv,
                atk = defender.attackIv,
                def = defender.defenseIv,
                spa = defender.spAttackIv,
                spd = defender.spDefenseIv,
                spe = defender.speedIv
            ),
            evs = StatBlock(
                hp = defender.hpEv,
                atk = defender.attackEv,
                def = defender.defenseEv,
                spa = defender.spAttackEv,
                spd = defender.spDefenseEv,
                spe = defender.speedEv
            )
        )
    } else {
        CalcPokemonInput(
            species = defenderSpecies,
            level = 50,
            boosts = defenderStages.toBoostStatBlock(),
            evs = StatBlock(hp = 252, def = 252, spd = 252)
        )
    }
    return DamageCalculationRequest(
        gen = 3,
        attacker = attackerInput,
        defender = defenderInput,
        move = CalcMoveInput(name = moveName, isCrit = false),
        field = CalcFieldInput(
            gameType = CalcGameTypes.SINGLES,
            weather = weather.calcName,
            terrain = null,
            defenderSide = SideConditions(isReflect = defenderSide.reflect, isLightScreen = defenderSide.lightScreen)
        )
    )
}
