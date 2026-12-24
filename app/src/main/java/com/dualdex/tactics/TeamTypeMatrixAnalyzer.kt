package com.dualdex.tactics

import com.dualdex.calculator.CalcCapabilityPolicy
import com.dualdex.calculator.CalcRuleset
import com.dualdex.battle.MoveEffectiveness
import com.dualdex.pokemon.DeclaredAbility
import com.dualdex.pokemon.GameDataPack
import com.dualdex.pokemon.MoveCategory
import com.dualdex.pokemon.MoveInfo
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.pokemon.PokemonType
import com.dualdex.pokemon.TypeChart
import com.dualdex.pokemon.hns.HnsChallengeSettingsSnapshot
import com.dualdex.pokemon.hns.HnsFairyTypeMappings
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

/** Damage multipliers of defensive abilities. A null (unknown) ability never changes anything. */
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
    /** Null when the ability is not known; it is then ignored rather than guessed. */
    val ability: String? = null,
    val moves: List<MoveInfo> = emptyList()
)

/** How the team takes one attacking type. The six counts always add up to the team size. */
data class DefensiveTypeRow(
    val type: PokemonType,
    val weak4x: Int,
    val weak2x: Int,
    val neutral: Int,
    val resistHalf: Int,
    val resistQuarter: Int,
    val immune: Int,
    /** Each member's name and exact multiplier, in party order. */
    val taken: List<Pair<String, Double>> = emptyList()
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

    /** These ignore type effectiveness, so they never provide super-effective coverage. */
    private val TYPELESS_DAMAGE_MOVES = setOf(
        "seismic toss", "night shade", "sonic boom", "sonicboom", "dragon rage", "psywave", "super fang",
        "nature's madness", "endeavor", "final gambit", "counter", "mirror coat", "metal burst", "bide",
        "fissure", "horn drill", "guillotine", "sheer cold"
    )

    internal fun isTypelessDamage(move: MoveInfo): Boolean = move.name.trim().lowercase() in TYPELESS_DAMAGE_MOVES

    fun analyze(team: List<TeamMember>, chart: TacticsTypeChart): TeamTypeMatrix? {
        if (team.size !in 1..MAX_TEAM_SIZE || team.any { it.types.isEmpty() }) return null
        val defense = chart.types.map { attack ->
            val taken = team.map {
                DefensiveAbilities.apply(it.ability, attack, chart.effectiveness(attack, it.types), chart.generation)
            }
            // Filter (1.5x, 3x) and Dry Skin (1.25x) fall between columns: anything above neutral and
            // below 4x counts as a 2x weakness, anything below 0.5x as a quarter resistance.
            DefensiveTypeRow(
                type = attack,
                weak4x = taken.count { it >= 4.0 },
                weak2x = taken.count { it > 1.0 && it < 4.0 },
                neutral = taken.count { it > 0.5 && it <= 1.0 },
                resistHalf = taken.count { it == 0.5 },
                resistQuarter = taken.count { it > 0.0 && it < 0.5 },
                immune = taken.count { it == 0.0 },
                taken = team.map { it.name }.zip(taken)
            )
        }
        val offense = chart.types.map { defend ->
            OffensiveTypeRow(defend, team.filter { member ->
                member.moves.any { move ->
                    move.category != MoveCategory.STATUS && !isTypelessDamage(move) &&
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
    private val abilitiesRandomized: Boolean
) {
    val chart: TacticsTypeChart = TacticsTypeChart.forPack(pack, fairyEnabled = pack.hasFairyType && !fairyOff)

    /** Empty when the species typing is not known for this ROM. */
    fun typesOf(mon: ParsedPokemon): List<PokemonType> {
        val (type1, type2) = MoveEffectiveness.defenderTypesOf(mon, profile, pack)
        val types = listOfNotNull(type1, type2)
        if (!fairyOff || PokemonType.FAIRY !in types) return types
        val name = pack.getSpeciesByRomSpeciesId(mon.species)?.name ?: return emptyList()
        return HnsFairyTypeMappings.getPreFairyTypes(name)?.mapNotNull(PokemonType::fromString) ?: types
    }

    fun move(id: Int): MoveInfo? {
        val move = pack.getMove(id) ?: return null
        if (!fairyOff) return move
        val alternate = HnsFairyTypeMappings.getFairyMoveAltType(move.name, move.type == PokemonType.FAIRY)
        return PokemonType.fromString(alternate)?.let { move.copy(type = it) } ?: move
    }

    /** The player's own declared ability, or null when this ROM's tables do not prove one. */
    fun abilityOf(mon: ParsedPokemon): String? =
        if (abilitiesRandomized) null else (mon.declaredAbility(pack) as? DeclaredAbility.Declared)?.name

    fun nameOf(mon: ParsedPokemon): String = mon.nickname.trim().ifEmpty {
        profile.customSpecies[mon.species]?.name ?: pack.getSpeciesByRomSpeciesId(mon.species)?.name ?: "Pokémon"
    }

    /** Null when any hatched member's typing is unknown: a partial matrix would hide real gaps. */
    fun teamOf(party: List<ParsedPokemon>): List<TeamMember>? {
        val members = party.filter { it.isValid && !it.isEmpty && !it.isEgg }
        if (members.isEmpty()) return null
        return members.map { mon ->
            val types = typesOf(mon).ifEmpty { return null }
            TeamMember(nameOf(mon), types, abilityOf(mon), mon.moves.filter { it > 0 }.mapNotNull(::move))
        }
    }

    companion object {
        /** Null when the running game randomizes types, so no static chart describes it. */
        fun of(profile: RomHackProfile, pack: GameDataPack, settings: HnsChallengeSettingsSnapshot?): TacticsRules? {
            val hns = settings?.takeIf {
                CalcCapabilityPolicy.capabilityFor(profile)?.ruleset == CalcRuleset.HNS_2_0_5
            }
            if (hns?.txRandomType?.observedFlag == true || hns?.txRandomTypeEffectiveness?.observedFlag == true) return null
            return TacticsRules(
                profile, pack,
                fairyOff = hns?.txModeFairyTypes?.observedFlag == false,
                abilitiesRandomized = hns?.txRandomAbilities?.observedFlag == true
            )
        }
    }
}
