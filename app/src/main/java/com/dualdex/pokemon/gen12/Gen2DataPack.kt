package com.dualdex.pokemon.gen12

import com.dualdex.pokemon.PokemonType

private val GEN2_TYPES_BY_ROM_ID = mapOf(
    0x00 to PokemonType.NORMAL,
    0x01 to PokemonType.FIGHTING,
    0x02 to PokemonType.FLYING,
    0x03 to PokemonType.POISON,
    0x04 to PokemonType.GROUND,
    0x05 to PokemonType.ROCK,
    0x07 to PokemonType.BUG,
    0x08 to PokemonType.GHOST,
    0x09 to PokemonType.STEEL,
    0x14 to PokemonType.FIRE,
    0x15 to PokemonType.WATER,
    0x16 to PokemonType.GRASS,
    0x17 to PokemonType.ELECTRIC,
    0x18 to PokemonType.PSYCHIC,
    0x19 to PokemonType.ICE,
    0x1A to PokemonType.DRAGON,
    0x1B to PokemonType.DARK
)

/** Gold / Silver / Crystal. ROM species ids are National Dex numbers. */
object Gen2DataPack : RetailGbDataPack(
    GEN2_SPECIES, GEN2_MOVES, GEN2_TYPE_CHART, GEN2_TYPES_BY_ROM_ID, GEN2_UNRESOLVED_TYPE_MOVES
) {
    override val id: String = "gen2_gsc"
    override val generation: Int = 2

    override fun romSpeciesIdForNationalDex(nationalDex: Int): Int? =
        nationalDex.takeIf { getSpecies(it) != null }

    /**
     * Nominal damage multiplier for a player's moves of each type in [badgeBoostedTypes].
     *
     * Not exact at low damage: the games add `max(1, damage / 8)` (integer division, result capped at
     * 65535), so the boost is always at least 1. It does not apply at all in link battles, nor in
     * Crystal's Battle Tower.
     */
    const val BADGE_TYPE_BOOST_MULTIPLIER = 1.125

    /**
     * Move types boosted by the player's badges (`wJohtoBadges`, `wKantoBadges`). Callers must skip the
     * boost where the games do; see [BADGE_TYPE_BOOST_MULTIPLIER].
     */
    fun badgeBoostedTypes(johtoBadges: Int, kantoBadges: Int): Set<PokemonType> {
        val mask = (johtoBadges and 0xFF) or ((kantoBadges and 0xFF) shl 8)
        return BADGE_TYPES.filterIndexedTo(mutableSetOf<PokemonType>()) { bit, _ -> mask and (1 shl bit) != 0 }
    }

    /** Zephyr..Rising (Johto bits 0..7), then Boulder..Earth (Kanto bits 0..7). */
    private val BADGE_TYPES = listOf(
        PokemonType.FLYING, PokemonType.BUG, PokemonType.NORMAL, PokemonType.GHOST,
        PokemonType.STEEL, PokemonType.FIGHTING, PokemonType.ICE, PokemonType.DRAGON,
        PokemonType.ROCK, PokemonType.WATER, PokemonType.ELECTRIC, PokemonType.GRASS,
        PokemonType.POISON, PokemonType.PSYCHIC, PokemonType.FIRE, PokemonType.GROUND
    )
}
