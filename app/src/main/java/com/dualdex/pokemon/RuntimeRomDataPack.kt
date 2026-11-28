package com.dualdex.pokemon

data class RuntimeItemEntry(val id: Int, val name: String)

/** ROM-derived data for a single cartridge image. Missing IDs have no ROM-backed identity. */
class RuntimeRomDataPack(
    val romSha256: String,
    override val id: String,
    override val generation: Int,
    override val hasFairyType: Boolean,
    override val hasPhysicalSpecialSplit: Boolean,
    speciesById: Map<Int, SpeciesInfo>,
    movesById: Map<Int, MoveInfo>,
    itemsById: Map<Int, RuntimeItemEntry>,
    typeChart: Map<Pair<PokemonType, PokemonType>, Double>?,
    fallbackPack: GameDataPack? = null,
    private val steelResistsGhostDark: Boolean = fallbackPack?.let {
        it.getEffectiveness(PokemonType.GHOST, PokemonType.STEEL) == 0.5 &&
            it.getEffectiveness(PokemonType.DARK, PokemonType.STEEL) == 0.5
    } ?: (generation in 2..5),
    override val hasStellarType: Boolean = fallbackPack?.hasStellarType ?: false
) : GameDataPack {
    override val allowGlobalFallback = false

    private val species = speciesById.toMap()
    private val moves = movesById.toMap()
    private val items = itemsById.toMap()
    private val chart = typeChart?.toMap()

    // Multiple forms can share the same display name. Prefer the lowest ROM ID.
    private val speciesByName = species.toSortedMap(reverseOrder()).values.associateBy { normalize(it.name) }
    private val movesByName = moves.toSortedMap(reverseOrder()).values.associateBy { normalize(it.name) }

    override fun getSpecies(id: Int): SpeciesInfo? = species[id]
    override fun getMove(id: Int): MoveInfo? = moves[id]
    override fun getSpeciesByName(name: String): SpeciesInfo? = speciesByName[normalize(name)]
    override fun getMoveByName(name: String): MoveInfo? = movesByName[normalize(name)]
    override fun isSpeciesAuthoritative(id: Int): Boolean = id in species
    override fun isMoveAuthoritative(id: Int): Boolean = id in moves
    fun getItem(id: Int): RuntimeItemEntry? = items[id]
    fun getItemName(id: Int): String? = getItem(id)?.name

    override fun getEffectiveness(attackType: PokemonType, defType: PokemonType): Double {
        if (!hasFairyType && (attackType == PokemonType.FAIRY || defType == PokemonType.FAIRY)) return 1.0
        if (chart != null) return chart[attackType to defType] ?: 1.0
        return TypeChart.getEffectiveness(attackType, defType, steelResistsGhostDark).toDouble()
    }

    private fun normalize(name: String): String = name.trim().lowercase()
}
