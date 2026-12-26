package com.dualdex.champions.ui

import com.dualdex.calculator.StatBlock
import com.dualdex.champions.BattleStat
import com.dualdex.champions.ChampionsSpSpread
import com.dualdex.champions.ChampionsSpeedLadder
import com.dualdex.champions.ChampionsTeamPreviewMatrix
import com.dualdex.champions.PreviewMove
import com.dualdex.champions.PreviewMoveCategory
import com.dualdex.champions.PreviewPokemon
import com.dualdex.champions.SpeedEntry
import com.dualdex.champions.SpeedModifiers
import com.dualdex.champions.SpeedTier
import com.dualdex.pokemon.PokemonType

/** A slot with the facts its names stand for. [species] is null when the calculator does not know it. */
data class ResolvedMember(
    val index: Int,
    val slot: ChampionsTeamSlot,
    val species: DexSpecies?,
    val moves: List<DexMove>,
    /** Mega forms the species has, whether or not one is selected. */
    val megaForms: List<DexSpecies>,
    val problems: List<String>
) {
    val name: String get() = species?.name ?: slot.set.species

    fun stats(spread: ChampionsSpSpread = slot.spread, nature: String = slot.natureName): StatBlock? =
        species?.let { spread.stats(it.baseStats, checkNotNull(BattleStat.natureOrNull(nature))) }

    fun synergy(): SynergyMember? = species?.let { known ->
        SynergyMember(known.name, known.types, known.ability, moves.map { CoverageMove(it.name, it.type, it.scalesWithType) })
    }
}

/** Both teams resolved against the dex. Building it can be slow; see [ChampionsDex]. */
data class ChampionsBoard(val mine: List<ResolvedMember>, val theirs: List<ResolvedMember>) {
    fun side(side: ChampionsSideId): List<ResolvedMember> = if (side == ChampionsSideId.MINE) mine else theirs

    companion object {
        fun resolve(state: ChampionsCompanionState, dex: ChampionsDex) =
            ChampionsBoard(resolve(state.mine, dex), resolve(state.theirs, dex))

        private fun resolve(team: ChampionsTeam, dex: ChampionsDex): List<ResolvedMember> =
            team.slots.mapIndexedNotNull { index, slot -> slot?.let { resolve(index, it, dex) } }

        private fun resolve(index: Int, slot: ChampionsTeamSlot, dex: ChampionsDex): ResolvedMember {
            val set = slot.set
            val problems = mutableListOf<String>()
            val exact = dex.species(set.species, slot.megaForm, set.ability, set.item)
            // A misspelled item must not hide the species; say what is wrong and go on without it.
            val species = when (exact) {
                is DexResult.Found -> exact.value
                is DexResult.Missing -> {
                    problems += exact.message.removePrefix("Unknown attacker.").replaceFirstChar(Char::uppercase)
                    (dex.species(set.species) as? DexResult.Found)?.value
                }
            }
            val user = species?.takeIf { exact is DexResult.Found }
                ?.let { ChampionsDex.combatant(set.species, slot.megaForm, set.ability.takeIf { slot.megaForm == null }, set.item) }
            val moves = set.moves.mapNotNull { name ->
                when (val move = dex.move(name, user)) {
                    is DexResult.Found -> move.value
                    is DexResult.Missing -> null.also { problems += "Unknown move: $name" }
                }
            }
            return ResolvedMember(index, slot, species, moves, dex.megaForms(set.species).orEmpty(), problems.distinct())
        }
    }
}

// ---------------------------------------------------------------------------
// Speed
// ---------------------------------------------------------------------------

data class SideSpeedConditions(
    val tailwind: Boolean = false,
    val paralyzed: Boolean = false,
    /** "What if everyone held a Choice Scarf"; a Scarf that is on the set always counts. */
    val choiceScarf: Boolean = false,
    /** "What if Booster Energy is used"; one that is on the set always counts. */
    val boosterEnergy: Boolean = false
)

data class SpeedConditions(
    val mine: SideSpeedConditions = SideSpeedConditions(),
    val theirs: SideSpeedConditions = SideSpeedConditions(),
    val trickRoom: Boolean = false,
    /** `Sun`, `Rain`, `Sand` or `Snow`, as in the calculator request. */
    val weather: String? = null,
    /** `Electric`, `Grassy`, `Misty` or `Psychic`. */
    val terrain: String? = null
) {
    fun side(side: ChampionsSideId) = if (side == ChampionsSideId.MINE) mine else theirs
}

object ChampionsSpeedBoard {
    val WEATHERS = listOf("Sun", "Rain", "Sand", "Snow")
    val TERRAINS = listOf("Electric", "Grassy", "Misty", "Psychic")

    private val WEATHER_ABILITIES = mapOf("Chlorophyll" to "Sun", "Swift Swim" to "Rain", "Sand Rush" to "Sand", "Slush Rush" to "Snow")
    private val PARADOX = setOf("Protosynthesis", "Quark Drive")
    private val PARALYSIS_IMMUNE = setOf("Limber", "Comatose", "Purifying Salt")
    /** These slow their holder even through Klutz. */
    private val TRAINING_ITEMS = setOf("Macho Brace", "Power Weight", "Power Bracer", "Power Belt", "Power Lens", "Power Band", "Power Anklet")
    private val NOT_INCLUDED = setOf("Quick Feet", "Unburden", "Slow Start", "Iron Ball", "Quick Powder") + TRAINING_ITEMS

    /** Held items that would change Speed without Klutz. */
    private val KLUTZ_DISABLED = setOf("Choice Scarf", "Iron Ball")

    private fun hasKlutz(species: DexSpecies) = species.ability.equals("Klutz", ignoreCase = true)

    /** The held item as far as Speed is concerned: none when Klutz switches it off. */
    private fun activeItem(species: DexSpecies): String? = species.item?.takeUnless { hasKlutz(species) && it !in TRAINING_ITEMS }

    private fun isEnergised(species: DexSpecies, side: SideSpeedConditions) =
        species.ability in PARADOX && (side.boosterEnergy || species.item == "Booster Energy")

    fun modifiers(species: DexSpecies, stats: StatBlock, isMega: Boolean, side: SideSpeedConditions, field: SpeedConditions): SpeedModifiers {
        val energised = isEnergised(species, side)
        val fieldActive = (species.ability == "Protosynthesis" && field.weather == "Sun") || (species.ability == "Quark Drive" && field.terrain == "Electric")
        // The boost goes to the highest stat; on a tie Speed comes last.
        val speedIsHighest = listOf(stats.atk, stats.def, stats.spa, stats.spd).all { it < stats.spe }
        return SpeedModifiers(
            tailwind = side.tailwind,
            // One held item: a Mega Stone or Booster Energy leaves no room for a Scarf.
            choiceScarf = !isMega && !energised && !hasKlutz(species) && (side.choiceScarf || activeItem(species) == "Choice Scarf"),
            paradoxSpeedBoost = speedIsHighest && (energised || fieldActive),
            fieldAbilityBoost = (field.weather != null && WEATHER_ABILITIES[species.ability] == field.weather) ||
                (species.ability == "Surge Surfer" && field.terrain == "Electric"),
            paralyzed = side.paralyzed && canBeParalyzed(species)
        )
    }

    /** What [modifiers] took for granted: the ladder does not know which opponent is on the field. */
    fun assumption(species: DexSpecies, side: SideSpeedConditions, modifiers: SpeedModifiers): String? = when {
        modifiers.fieldAbilityBoost || modifiers.paradoxSpeedBoost -> {
            val needsWeather = species.ability in WEATHER_ABILITIES || (species.ability == "Protosynthesis" && !isEnergised(species, side))
            "${species.ability} boost assumes no Neutralizing Gas" + if (needsWeather) ", Cloud Nine or Air Lock" else ""
        }
        hasKlutz(species) -> setOfNotNull(species.item.takeIf { it in KLUTZ_DISABLED }, "Choice Scarf".takeIf { side.choiceScarf })
            .takeIf { it.isNotEmpty() }?.let { "Klutz disables ${it.joinToString(" and ")} unless Neutralizing Gas is active" }
        else -> null
    }

    fun canBeParalyzed(species: DexSpecies): Boolean = PokemonType.ELECTRIC !in species.types && species.ability !in PARALYSIS_IMMUNE

    /**
     * The ladder of both teams, first to act first. An opponent whose Stat Points are unknown appears
     * twice, at the two ends of its range, instead of at a guessed Speed.
     */
    fun ladder(board: ChampionsBoard, conditions: SpeedConditions): List<SpeedTier> =
        ChampionsSpeedLadder.ladder(ChampionsSideId.values().flatMap { side -> board.side(side).flatMap { entries(it, side, conditions) } }, conditions.trickRoom)

    private fun entries(member: ResolvedMember, side: ChampionsSideId, conditions: SpeedConditions): List<SpeedEntry> {
        val species = member.species ?: return emptyList()
        val prefix = if (side == ChampionsSideId.MINE) "You" else "Foe"
        fun entry(note: String, spread: ChampionsSpSpread, nature: String): SpeedEntry {
            val stats = checkNotNull(member.stats(spread, nature))
            val modifiers = modifiers(species, stats, member.slot.megaForm != null, conditions.side(side), conditions)
            val gaps = listOfNotNull(species.ability, activeItem(species)).filter { it in NOT_INCLUDED }
            val remarks = listOfNotNull(if (gaps.isEmpty()) null else "${gaps.joinToString()} not included", assumption(species, conditions.side(side), modifiers))
            val suffix = if (remarks.isEmpty()) "" else remarks.joinToString("; ", " (", ")")
            return SpeedEntry("$prefix: ${member.name}$note$suffix", stats.spe, modifiers)
        }
        val slot = member.slot
        if (side == ChampionsSideId.MINE || slot.set.sps != null) return listOf(entry("", slot.spread, slot.natureName))
        return listOf(
            entry(", slowest: 0 SP, -Speed", ChampionsSpSpread(), "Brave"),
            entry(", fastest: 32 SP, +Speed", ChampionsSpSpread(spe = ChampionsSpSpread.MAX_PER_STAT), "Timid")
        )
    }
}

// ---------------------------------------------------------------------------
// Team Preview
// ---------------------------------------------------------------------------

/** [matrix] is null when [problem] says why. [notes] list every value that was assumed. */
data class PreviewBoard(val matrix: ChampionsTeamPreviewMatrix?, val problem: String?, val notes: List<String>)

object ChampionsPreviewBoard {
    /** Stands in for an unrevealed move, and for power that depends on the battle. */
    private const val ASSUMED_POWER = 80

    fun build(board: ChampionsBoard, conditions: SpeedConditions): PreviewBoard {
        val notes = mutableListOf<String>()
        val teams = ChampionsSideId.values().map { side -> board.side(side).mapNotNull { pokemon(it, side, conditions, notes) } }
        val short = ChampionsSideId.values().firstOrNull { teams[it.ordinal].size < ChampionsTeamPreviewMatrix.BRING }
        if (short != null) {
            return PreviewBoard(null, "${short.label}: add at least ${ChampionsTeamPreviewMatrix.BRING} known Pokémon", notes)
        }
        return try {
            PreviewBoard(ChampionsTeamPreviewMatrix(teams[0], teams[1], conditions.trickRoom), null, notes)
        } catch (e: IllegalArgumentException) {
            PreviewBoard(null, e.message, notes)
        }
    }

    private fun pokemon(member: ResolvedMember, side: ChampionsSideId, conditions: SpeedConditions, notes: MutableList<String>): PreviewPokemon? {
        val species = member.species ?: return null
        val stats = checkNotNull(member.stats())
        val who = "${side.label}: ${member.name}"
        if (member.slot.set.sps == null) notes += "$who has no Stat Points stated; 0 SP is assumed"
        val stated = member.moves.map { move ->
            val varies = move.scalesWithType && move.power == 0
            if (varies) notes += "$who: ${move.name} is rated at $ASSUMED_POWER power"
            PreviewMove(move.name, move.type, move.category, if (varies) ASSUMED_POWER else if (move.scalesWithType) move.power else 0, move.isSpread)
        }
        val moves = stated.distinctBy { it.name.lowercase() }.ifEmpty {
            notes += "$who has no moves stated; one $ASSUMED_POWER-power move per own type is assumed"
            val category = if (stats.atk > stats.spa) PreviewMoveCategory.PHYSICAL else PreviewMoveCategory.SPECIAL
            species.types.map { PreviewMove("Assumed ${it.displayName} move", it, category, ASSUMED_POWER) }
        }
        val speedModifiers = ChampionsSpeedBoard.modifiers(species, stats, member.slot.megaForm != null, conditions.side(side), conditions)
        ChampionsSpeedBoard.assumption(species, conditions.side(side), speedModifiers)?.let { notes += "$who: $it" }
        return PreviewPokemon(
            name = species.name,
            types = species.types,
            stats = stats,
            moves = moves,
            speedModifiers = speedModifiers,
            immunities = ChampionsTypeCoverageAnalyzer.abilityImmunities(species.ability)
        )
    }
}
