package com.dualdex.pokemon.gen12

import com.dualdex.pokemon.GameDataPack
import com.dualdex.pokemon.MoveCategory
import com.dualdex.pokemon.MoveInfo
import com.dualdex.pokemon.PokemonType
import com.dualdex.pokemon.SpeciesInfo

internal val SPECIAL_TYPES = setOf(
    PokemonType.FIRE, PokemonType.WATER, PokemonType.GRASS, PokemonType.ELECTRIC,
    PokemonType.PSYCHIC, PokemonType.ICE, PokemonType.DRAGON, PokemonType.DARK
)

/**
 * A Gen 1/2 move record. A damaging move's category follows its type. The games store power 1 for most
 * moves whose damage comes from their effect (OHKO, fixed, or variable damage) and 0 for status moves,
 * but a few effect-driven attacks are stored with power 0 too; those rows pass [damaging] = true.
 */
internal fun gbMove(
    id: Int,
    name: String,
    type: PokemonType,
    power: Int,
    accuracy: Int,
    pp: Int,
    damaging: Boolean = power > 0
) = MoveInfo(
    id = id,
    name = name,
    type = type,
    category = when {
        !damaging -> MoveCategory.STATUS
        type in SPECIAL_TYPES -> MoveCategory.SPECIAL
        else -> MoveCategory.PHYSICAL
    },
    power = power,
    accuracy = accuracy,
    pp = pp,
    variablePowerDescription = if (damaging && power <= 1) "Variable" else null
)

/**
 * Behaviour shared by the retail Game Boy packs: complete tables keyed by National Dex number and
 * move id, category by type, no Fairy, and no fallback to the later-generation databases.
 */
sealed class RetailGbDataPack(
    private val species: List<SpeciesInfo>,
    private val moves: List<MoveInfo>,
    private val typeChart: Map<PokemonType, Map<PokemonType, Double>>,
    private val typesByRomId: Map<Int, PokemonType>,
    /** Moves whose listed record is not exactly the game's, so it must not be presented as verified. */
    private val nonAuthoritativeMoveIds: Set<Int> = emptySet()
) : GameDataPack {
    private val speciesByName = species.associateBy { it.name.lowercase() }
    private val movesByName = moves.associateBy { it.name.lowercase() }

    final override val hasFairyType: Boolean = false
    final override val hasPhysicalSpecialSplit: Boolean = false
    final override val allowGlobalFallback: Boolean = false

    final override fun getSpecies(id: Int): SpeciesInfo? = species.getOrNull(id - 1)
    final override fun getMove(id: Int): MoveInfo? = moves.getOrNull(id - 1)
    final override fun getSpeciesByName(name: String): SpeciesInfo? = speciesByName[name.trim().lowercase()]
    final override fun getMoveByName(name: String): MoveInfo? = movesByName[name.trim().lowercase()]

    /** Types that do not exist in this generation are neutral. */
    final override fun getEffectiveness(attackType: PokemonType, defType: PokemonType): Double =
        typeChart[attackType]?.get(defType) ?: 1.0

    final override fun isSpeciesAuthoritative(id: Int): Boolean = getSpecies(id) != null
    final override fun isMoveAuthoritative(id: Int): Boolean =
        getMove(id) != null && id !in nonAuthoritativeMoveIds

    /** Decodes a type byte of a battle or party struct; null for ids this generation does not use. */
    fun typeFromRomId(romTypeId: Int): PokemonType? = typesByRomId[romTypeId]
}
