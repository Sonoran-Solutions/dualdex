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
    override val hasStellarType: Boolean = fallbackPack?.hasStellarType ?: false,
    speciesToNationalDex: Map<Int, Int>? = null,
    formResolutions: Map<Pair<Int, Int>, Int> = emptyMap(),
    val speciesBaseStatsVerified: Boolean = true,
    val moveAccuracyPpVerified: Boolean = true
) : GameDataPack {
    override val allowGlobalFallback = false

    private val species = speciesById.toMap()
    private val moves = movesById.toMap()
    private val items = itemsById.toMap()
    private val chart = typeChart?.toMap()
    private val romIdToNationalDex = speciesToNationalDex?.toMap()
    private val nationalDexToRomId: Map<Int, Int>? = romIdToNationalDex?.let { mapping ->
        buildMap {
            for ((romId, dex) in mapping.toSortedMap()) {
                if (dex > 0 && romId in species) {
                    putIfAbsent(dex, romId)
                }
            }
        }
    }
    private val verifiedFormResolutions = formResolutions.filterValues { it in species }

    // Multiple forms can share the same display name. Prefer the lowest ROM ID.
    private val speciesByName = species.toSortedMap(reverseOrder()).values.associateBy { normalize(it.name) }
    private val movesByName = moves.toSortedMap(reverseOrder()).values.associateBy { normalize(it.name) }

    override fun getSpecies(id: Int): SpeciesInfo? = species[id]
    override fun getSpeciesByNationalDex(nationalDex: Int): SpeciesInfo? =
        if (nationalDexToRomId != null) nationalDexToRomId[nationalDex]?.let { species[it] }
        else species[nationalDex]
    fun nationalDexForSpecies(romSpeciesId: Int): Int? =
        if (romIdToNationalDex != null) romIdToNationalDex[romSpeciesId]
        else romSpeciesId.takeIf { it in species }
    override fun romSpeciesIdForNationalDex(nationalDex: Int): Int? =
        if (nationalDexToRomId != null) nationalDexToRomId[nationalDex]
        else nationalDex.takeIf { it in species }
    override fun resolveFormSpecies(rawSpeciesId: Int, rawFormId: Int): Int? =
        verifiedFormResolutions[rawSpeciesId to rawFormId]
    override fun getMove(id: Int): MoveInfo? = moves[id]
    override fun getSpeciesByName(name: String): SpeciesInfo? = speciesByName[normalize(name)]
    override fun getMoveByName(name: String): MoveInfo? = movesByName[normalize(name)]
    override fun isSpeciesAuthoritative(id: Int): Boolean = speciesBaseStatsVerified && id in species
    override fun isMoveAuthoritative(id: Int): Boolean = moveAccuracyPpVerified && moves[id]?.categoryVerified == true

    /** Evolutions are not read from the ROM, so only the exact retail images may use the retail table. */
    override fun getEvolutions(romSpeciesId: Int): List<EvolutionRule>? =
        if (romSha256 in ReviewedVanillaInPlaceConfigs.RETAIL_SHA256S && romSpeciesId in species) {
            Gen3VanillaDataPack.getEvolutions(romSpeciesId)
        } else {
            null
        }

    fun getItem(id: Int): RuntimeItemEntry? = items[id]
    fun getItemName(id: Int): String? = getItem(id)?.name

    override fun getEffectiveness(attackType: PokemonType, defType: PokemonType): Double {
        if (!hasFairyType && (attackType == PokemonType.FAIRY || defType == PokemonType.FAIRY)) return 1.0
        if (chart != null) return chart[attackType to defType] ?: 1.0
        return TypeChart.getEffectiveness(attackType, defType, steelResistsGhostDark).toDouble()
    }

    private fun normalize(name: String): String = name.trim().lowercase()
}
