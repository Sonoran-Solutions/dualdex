package com.dualdex.team

import com.dualdex.pokemon.PokemonType

/** Aggregation bucket for one effective incoming multiplier (abilities already applied). */
enum class DefenseBucket {
    IMMUNE, DOUBLE_RESIST, RESIST, NEUTRAL, WEAK, QUAD_WEAK;

    companion object {
        /**
         * Ability-modified values that are not exact powers of two keep their direction: Dry Skin's
         * 1.25x Fire and Filter's 1.5x/3x hits are [WEAK]; only 4x and above is [QUAD_WEAK].
         */
        fun of(multiplier: Double): DefenseBucket = when {
            multiplier <= 0.0 -> IMMUNE
            multiplier <= 0.25 -> DOUBLE_RESIST
            multiplier < 1.0 -> RESIST
            multiplier == 1.0 -> NEUTRAL
            multiplier < 4.0 -> WEAK
            else -> QUAD_WEAK
        }
    }
}

/** One of the player's own party members whose species is resolved by the active pack. */
data class SynergyMember(
    val partyIndex: Int,
    val name: String,
    val type1: PokemonType,
    val type2: PokemonType?,
    /** Ability the active pack declares for the known slot; `null` when unresolved, never guessed. */
    val ability: String?,
    val incoming: Map<PokemonType, Double>,
    /** [ability] is unresolved only because H&S's Legendary Abilities setting was not observed. */
    val needsLegendarySetting: Boolean = false
)

data class DefensiveSynergy(
    val attackType: PokemonType,
    val immuneCount: Int,
    val doubleResistCount: Int,
    val resistCount: Int,
    val neutralCount: Int,
    val weakCount: Int,
    val quadWeakCount: Int
) {
    /** Members that take reduced or no damage. */
    val coveredCount: Int get() = immuneCount + doubleResistCount + resistCount

    /** Members that take 2x or 4x damage. */
    val exposedCount: Int get() = weakCount + quadWeakCount

    /** `immune*2 + resist - weak - quadWeak*2`; a 0.25x resist counts as one resist. */
    val netBalance: Int
        get() = immuneCount * 2 + resistCount + doubleResistCount - weakCount - quadWeakCount * 2
}

/** Declaration order is display priority. */
enum class SynergyAlertKind(val label: String) {
    SHARED_WEAKNESS("Shared weakness"),
    /** 4x or more; Dry Skin and Fluffy can push it to 5x or 8x, so the message states the value. */
    QUAD_WEAKNESS("Severe weakness"),
    UNRESISTED_THREAT("No resist")
}

data class SynergyAlert(
    val kind: SynergyAlertKind,
    val attackType: PokemonType,
    /** Exposed members, in party order. For [SynergyAlertKind.QUAD_WEAKNESS], only those taking 4x or more. */
    val members: List<String>,
    val message: String
)

data class OffensiveCoverage(
    val defendType: PokemonType,
    /** Best multiplier among damaging moves that get STAB; `null` when no member has one. */
    val bestStab: Double?,
    /** Best multiplier among all damaging moves; `null` when the party has none. */
    val bestMove: Double?,
    /** Number of damaging moves in the party that hit [defendType] super effectively. */
    val superEffectiveCount: Int
) {
    val isUnaddressed: Boolean get() = (bestMove ?: 0.0) <= 1.0
}

data class TypeRecommendation(
    val type1: PokemonType,
    val type2: PokemonType?,
    val score: Int,
    /** Current team problem types this typing resists or is immune to. */
    val covers: List<PokemonType>,
    /** Its STAB types that hit at least one unaddressed defending type super effectively. */
    val addsStab: List<PokemonType>
) {
    val typeLabel: String
        get() = listOfNotNull(type1, type2).joinToString(" / ") { it.displayName }

    val summary: String
        get() = typeLabel + " — " + listOfNotNull(
            covers.takeIf { it.isNotEmpty() }?.let { "resists ${it.names()}" },
            addsStab.takeIf { it.isNotEmpty() }?.let { "adds ${it.names()} STAB" }
        ).joinToString("; ")
}

data class TeamSynergyReport(
    val members: List<SynergyMember>,
    /** Occupied, non-egg slots skipped because the active pack cannot resolve their typing. */
    val unresolvedCount: Int,
    val defense: List<DefensiveSynergy>,
    val alerts: List<SynergyAlert>,
    /** Damaging moves that were evaluated; zero means offensive gaps are not meaningful. */
    val damagingMoveCount: Int,
    val offense: List<OffensiveCoverage>,
    /** Well-known dual-type walls no evaluated move hits super effectively. */
    val unaddressedWalls: List<Pair<PokemonType, PokemonType>>,
    val recommendations: List<TypeRecommendation>
) {
    val isEmpty: Boolean get() = members.isEmpty()

    /** [alerts] without the unresisted-threat rows a shared-weakness alert for the same type already states. */
    val displayAlerts: List<SynergyAlert>
        get() {
            val shared = alerts.filter { it.kind == SynergyAlertKind.SHARED_WEAKNESS }.map { it.attackType }.toSet()
            return alerts.filterNot { it.kind == SynergyAlertKind.UNRESISTED_THREAT && it.attackType in shared }
        }

    val unaddressedTypes: List<PokemonType> get() = offense.filter { it.isUnaddressed }.map { it.defendType }

    companion object {
        fun empty(unresolvedCount: Int = 0) = TeamSynergyReport(
            emptyList(), unresolvedCount, emptyList(), emptyList(), 0, emptyList(), emptyList(), emptyList()
        )
    }
}

/** `5.0` -> `5×`, `2.5` -> `2.5×`. */
internal fun formatMultiplier(multiplier: Double): String =
    multiplier.toBigDecimal().stripTrailingZeros().toPlainString() + "×"

internal fun List<PokemonType>.names(): String = joinToString(", ") { it.displayName }
