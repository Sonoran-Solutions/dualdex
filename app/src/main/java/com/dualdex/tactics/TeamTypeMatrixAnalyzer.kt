package com.dualdex.tactics

import com.dualdex.calculator.CalcCapabilityPolicy
import com.dualdex.calculator.CalcRuleset
import com.dualdex.calculator.HnsMoveAuthority
import com.dualdex.battle.MoveEffectiveness
import com.dualdex.pokemon.DeclaredAbility
import com.dualdex.pokemon.GameDataPack
import com.dualdex.pokemon.MoveCategory
import com.dualdex.pokemon.MoveInfo
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.pokemon.PokemonType
import com.dualdex.pokemon.TypeChart
import com.dualdex.pokemon.declaredAbility
import com.dualdex.pokemon.hns.HnsChallengeSettingsSnapshot
import com.dualdex.pokemon.hns.HnsFairyTypeMappings
import com.dualdex.pokemon.hns.HnsOptionStyle
import com.dualdex.romhack.RomHackProfile

/** The attacking types that exist in one game, with its own effectiveness table. */
class TacticsTypeChart(
    val generation: Int,
    val types: List<PokemonType>,
    private val lookup: (PokemonType, PokemonType) -> Double
) {
    fun effectiveness(attack: PokemonType, defender: List<PokemonType>): Double =
        defender.distinct().fold(1.0) { product, type -> product * lookup(attack, type) }

    companion object {
        /** Gen 3-5: 17 types, Steel resists Ghost and Dark. Gen 6+: 18 types, Steel is neutral to both. */
        fun forGeneration(generation: Int): TacticsTypeChart {
            val modern = generation >= 6
            return TacticsTypeChart(generation, standardTypes(modern)) { attack, defend ->
                TypeChart.getEffectiveness(attack, defend, steelResistsGhostDark = !modern).toDouble()
            }
        }

        /** The active ROM's own chart; [fairyEnabled] drops Fairy when H&S has it switched off. */
        fun forPack(pack: GameDataPack, fairyEnabled: Boolean = pack.hasFairyType): TacticsTypeChart =
            TacticsTypeChart(pack.generation, standardTypes(fairyEnabled && pack.hasFairyType), pack::getEffectiveness)

        private fun standardTypes(withFairy: Boolean): List<PokemonType> = PokemonType.values().filter {
            it != PokemonType.STELLAR && (withFairy || it != PokemonType.FAIRY)
        }
    }
}

/**
 * Damage multipliers of defensive abilities. The ROM tables only declare an ability; randomization,
 * overrides, and suppression can replace it, so the result is a labelled what-if and never a count.
 */
object DefensiveAbilities {
    fun apply(ability: String?, attack: PokemonType, multiplier: Double, generation: Int): Double {
        // "Lightning Rod" / "Lightningrod" / "Well-Baked Body" differ only in punctuation between games.
        return when (ability?.filter(Char::isLetter)?.lowercase()) {
            "levitate", "eartheater" -> if (attack == PokemonType.GROUND) 0.0 else multiplier
            "flashfire", "wellbakedbody" -> if (attack == PokemonType.FIRE) 0.0 else multiplier
            "waterabsorb" -> if (attack == PokemonType.WATER) 0.0 else multiplier
            "voltabsorb", "motordrive" -> if (attack == PokemonType.ELECTRIC) 0.0 else multiplier
            // Before Gen 5 these two only redirect moves in doubles.
            "stormdrain" -> if (attack == PokemonType.WATER && generation >= 5) 0.0 else multiplier
            "lightningrod" -> if (attack == PokemonType.ELECTRIC && generation >= 5) 0.0 else multiplier
            "sapsipper" -> if (attack == PokemonType.GRASS) 0.0 else multiplier
            "dryskin" -> when (attack) {
                PokemonType.WATER -> 0.0
                PokemonType.FIRE -> multiplier * 1.25
                else -> multiplier
            }
            "thickfat" -> if (attack == PokemonType.FIRE || attack == PokemonType.ICE) multiplier * 0.5 else multiplier
            "heatproof" -> if (attack == PokemonType.FIRE) multiplier * 0.5 else multiplier
            "filter", "solidrock" -> if (multiplier > 1.0) multiplier * 0.75 else multiplier
            "wonderguard" -> if (multiplier > 1.0) multiplier else 0.0
            else -> multiplier
        }
    }
}

/** One of the player's own party members, reduced to what the matrix needs. */
data class TeamMember(
    val name: String,
    val types: List<PokemonType>,
    /** The ability this ROM's tables declare, or null when they declare none. Not a live read. */
    val declaredAbility: String? = null,
    val moves: List<MoveInfo> = emptyList()
)

/** What [member]'s multiplier would be if its declared [ability] is really in effect. */
data class AbilityAssumption(val member: String, val ability: String, val multiplier: Double)

/**
 * How the team takes one attacking type, from the type chart alone. The six counts always add up to
 * the team size.
 */
data class DefensiveTypeRow(
    val type: PokemonType,
    val weak4x: Int,
    val weak2x: Int,
    val neutral: Int,
    val resistHalf: Int,
    val resistQuarter: Int,
    val immune: Int,
    /** Each member's name and exact multiplier, in party order. */
    val taken: List<Pair<String, Double>> = emptyList(),
    /** Members whose declared ability would change this row. Never included in the counts. */
    val abilityAssumptions: List<AbilityAssumption> = emptyList()
) {
    val weak: Int get() = weak4x + weak2x
    val covered: Int get() = resistHalf + resistQuarter + immune
}

/** Members carrying a super-effective damaging move against one defending type. */
data class OffensiveTypeRow(val type: PokemonType, val superEffectiveMembers: List<String>)

data class TeamTypeMatrix(
    val teamSize: Int,
    val defense: List<DefensiveTypeRow>,
    val offense: List<OffensiveTypeRow>
) {
    /** Two or more members weak and nobody resisting or immune, worst first. */
    val defensiveGaps: List<DefensiveTypeRow>
        get() = defense.filter { it.weak >= 2 && it.covered == 0 }
            .sortedWith(compareByDescending<DefensiveTypeRow> { it.weak }.thenByDescending { it.weak4x })

    val offensiveGaps: List<PokemonType> get() = offense.filter { it.superEffectiveMembers.isEmpty() }.map { it.type }

    val gapMessages: List<String>
        get() = defensiveGaps.map { "Team gap: ${it.weak} weak to ${it.type.displayName}, 0 resists" }
}

object TeamTypeMatrixAnalyzer {
    const val MAX_TEAM_SIZE = 6
    const val ABILITY_DISCLAIMER = "Declared ability assumption (unverified live)"

    fun analyze(team: List<TeamMember>, chart: TacticsTypeChart): TeamTypeMatrix? {
        if (team.size !in 1..MAX_TEAM_SIZE || team.any { it.types.isEmpty() }) return null
        val defense = chart.types.map { attack ->
            val taken = team.map { chart.effectiveness(attack, it.types) }
            DefensiveTypeRow(
                type = attack,
                weak4x = taken.count { it >= 4.0 },
                weak2x = taken.count { it == 2.0 },
                neutral = taken.count { it == 1.0 },
                resistHalf = taken.count { it == 0.5 },
                resistQuarter = taken.count { it > 0.0 && it < 0.5 },
                immune = taken.count { it == 0.0 },
                taken = team.map { it.name }.zip(taken),
                abilityAssumptions = team.zip(taken).mapNotNull { (member, multiplier) ->
                    val ability = member.declaredAbility ?: return@mapNotNull null
                    val assumed = DefensiveAbilities.apply(ability, attack, multiplier, chart.generation)
                    if (assumed == multiplier) null else AbilityAssumption(member.name, ability, assumed)
                }
            )
        }
        val offense = chart.types.map { defend ->
            OffensiveTypeRow(defend, team.filter { member ->
                member.moves.any { move ->
                    move.category != MoveCategory.STATUS && !TacticsMoveTraits.lacksListedTypeCoverage(move) &&
                        chart.effectiveness(move.type, listOf(defend)) >= 2.0
                }
            }.map { it.name })
        }
        return TeamTypeMatrix(team.size, defense, offense)
    }
}

/**
 * Type rules in force for the running game. H&S challenge settings can switch Fairy off or randomize
 * types and abilities; an observed setting is honoured instead of showing the default chart.
 */
class TacticsRules private constructor(
    val profile: RomHackProfile,
    val pack: GameDataPack,
    private val fairyOff: Boolean,
    private val abilitiesRandomized: Boolean,
    /** H&S only: the challenge setting that picks the physical/special rule. Null for every other ROM. */
    private val optionStyle: HnsOptionStyle?
) {
    val chart: TacticsTypeChart = TacticsTypeChart.forPack(pack, fairyEnabled = pack.hasFairyType && !fairyOff)

    /** Empty when the species typing is not known for this ROM. */
    fun typesOf(mon: ParsedPokemon): List<PokemonType> =
        if (mon.isValid && !mon.isEmpty) typesOf(mon.species) else emptyList()

    fun typesOf(romSpeciesId: Int): List<PokemonType> {
        val (type1, type2) = MoveEffectiveness.speciesTypesOf(romSpeciesId, profile, pack)
        val types = listOfNotNull(type1, type2)
        if (!fairyOff || PokemonType.FAIRY !in types) return types
        val name = pack.getSpeciesByRomSpeciesId(romSpeciesId)?.name ?: return emptyList()
        return HnsFairyTypeMappings.getPreFairyTypes(name)?.mapNotNull(PokemonType::fromString) ?: types
    }

    /** The move under this game's rules: Fairy replacement first, then the category its type may decide. */
    fun move(id: Int): MoveInfo? {
        val listed = pack.getMove(id) ?: return null
        val alternate = if (!fairyOff) null
            else PokemonType.fromString(HnsFairyTypeMappings.getFairyMoveAltType(listed.name, listed.type == PokemonType.FAIRY))
        val move = alternate?.let { listed.copy(type = it) } ?: listed
        return move.copy(category = categoriesOf(move).singleOrNull() ?: move.category)
    }

    /** True when H&S may use either physical/special rule because its setting was not observed. */
    val categoryRuleUnread: Boolean get() = optionStyle == HnsOptionStyle.UNAVAILABLE

    /** The categories [move] can have: one, or both candidates while [categoryRuleUnread]. */
    fun categoriesOf(move: MoveInfo): List<MoveCategory> = when {
        move.category == MoveCategory.STATUS -> listOf(MoveCategory.STATUS)
        optionStyle == HnsOptionStyle.TYPE_BASED -> listOf(HnsMoveAuthority.categoryForType(move.type))
        categoryRuleUnread -> listOf(move.category, HnsMoveAuthority.categoryForType(move.type)).distinct()
        pack.hasPhysicalSpecialSplit -> listOf(move.category)
        else -> listOf(MoveEffectiveness.categoryForType(move.type))
    }

    /** The categories an unseen attack of [type] can have. */
    fun categoriesOf(type: PokemonType): List<MoveCategory> = when {
        optionStyle == HnsOptionStyle.TYPE_BASED -> listOf(HnsMoveAuthority.categoryForType(type))
        pack.hasPhysicalSpecialSplit -> listOf(MoveCategory.PHYSICAL, MoveCategory.SPECIAL)
        else -> listOf(MoveEffectiveness.categoryForType(type))
    }

    /** The ability this ROM's tables declare for the player's own Pokémon; never proof of the live one. */
    fun declaredAbilityOf(mon: ParsedPokemon): String? =
        if (abilitiesRandomized) null else (mon.declaredAbility(pack) as? DeclaredAbility.Declared)?.name

    fun nameOf(mon: ParsedPokemon): String = mon.nickname.trim().ifEmpty {
        profile.customSpecies[mon.species]?.name ?: pack.getSpeciesByRomSpeciesId(mon.species)?.name ?: "Pokémon"
    }

    /** Null when any hatched member's typing is unknown: a partial matrix would hide real gaps. */
    fun teamOf(party: List<ParsedPokemon>, healthyOnly: Boolean): List<TeamMember>? {
        val members = hatched(party).filter { !healthyOnly || it.currentHp > 0 }
        if (members.isEmpty()) return null
        return members.map { mon ->
            val types = typesOf(mon).ifEmpty { return null }
            TeamMember(nameOf(mon), types, declaredAbilityOf(mon), mon.moves.filter { it > 0 }.mapNotNull(::move))
        }
    }

    companion object {
        internal fun hatched(party: List<ParsedPokemon>): List<ParsedPokemon> =
            party.filter { it.isValid && !it.isEmpty && !it.isEgg }

        /** Null when the running game randomizes types, so no static chart describes it. */
        fun of(profile: RomHackProfile, pack: GameDataPack, settings: HnsChallengeSettingsSnapshot?): TacticsRules? {
            val isHns = CalcCapabilityPolicy.capabilityFor(profile)?.ruleset == CalcRuleset.HNS_2_0_5
            val hns = settings.takeIf { isHns }
            if (hns?.txRandomType?.observedFlag == true || hns?.txRandomTypeEffectiveness?.observedFlag == true) return null
            return TacticsRules(
                profile, pack,
                fairyOff = hns?.txModeFairyTypes?.observedFlag == false,
                abilitiesRandomized = hns?.txRandomAbilities?.observedFlag == true,
                optionStyle = if (isHns) hns?.optionStyleSemantics ?: HnsOptionStyle.UNAVAILABLE else null
            )
        }
    }
}

/** Everything a team matrix depends on. Equality is the cache key. */
data class TeamMatrixRequest(
    val party: List<ParsedPokemon>,
    val profile: RomHackProfile,
    val pack: GameDataPack,
    val settings: HnsChallengeSettingsSnapshot?,
    /** Leaves out fainted members, which cannot cover a weakness in the current battle. */
    val healthyOnly: Boolean
)

sealed class TeamMatrixOutcome {
    /** [scope] says whose coverage this is, e.g. `Live (healthy): 2 of 3 Pokémon`. */
    data class Ready(val matrix: TeamTypeMatrix, val scope: String) : TeamMatrixOutcome()
    data class Unavailable(val reason: String) : TeamMatrixOutcome()
}

/** Remembers the last matrix, so a 10 Hz poll that changes nothing computes nothing. */
class TeamMatrixCache {
    private var request: TeamMatrixRequest? = null
    private var outcome: TeamMatrixOutcome? = null

    fun get(next: TeamMatrixRequest): TeamMatrixOutcome {
        outcome?.let { if (next == request) return it }
        return compute(next).also {
            request = next
            outcome = it
        }
    }

    private fun compute(request: TeamMatrixRequest): TeamMatrixOutcome {
        val hatched = TacticsRules.hatched(request.party)
        val healthy = hatched.count { it.currentHp > 0 }
        if (request.healthyOnly && hatched.isNotEmpty() && healthy == 0) {
            return TeamMatrixOutcome.Unavailable("Every Pokémon has fainted, so there is no healthy type coverage.")
        }
        val rules = TacticsRules.of(request.profile, request.pack, request.settings)
        val matrix = rules?.teamOf(request.party, request.healthyOnly)?.let { TeamTypeMatrixAnalyzer.analyze(it, rules.chart) }
            ?: return TeamMatrixOutcome.Unavailable("Team types are not available for this party.")
        return TeamMatrixOutcome.Ready(
            matrix,
            if (request.healthyOnly) "Live (healthy): $healthy of ${hatched.size} Pokémon" else "Full roster: ${hatched.size} Pokémon"
        )
    }
}
