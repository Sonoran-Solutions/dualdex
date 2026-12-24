package com.dualdex.pokemon.nds

import com.dualdex.pokemon.MoveDatabase
import com.dualdex.pokemon.MoveInfo
import com.dualdex.pokemon.PokemonType
import com.dualdex.pokemon.SpeciesDatabase

/** What a data-changing hack means for a calculation made from the retail tables. */
data class NdsHackRules(
    val profileId: String,
    val generation: Int,
    /** The hack adds the Fairy type to a generation that does not have it. */
    val hasFairyType: Boolean
)

/**
 * Drayano's DS hacks (and Platinum Kaizo) keep the retail damage formula but change species, move and
 * type data. The calculator uses none of their own tables. It only knows whether the Fairy type exists;
 * for that, the main-series Fairy typings and Fairy moves stand in. Every other changed value has to be
 * typed in, so a result for one of these games is always an estimate.
 *
 * [overridePackFor] is a separate, partial reference of documented changes for showing to the player.
 */
object NdsDrayanoOverrides {
    val RENEGADE_PLATINUM = NdsHackRules("nds_renegade_platinum", 4, hasFairyType = true)
    val BLAZE_BLACK2_VOLT_WHITE2_REDUX =
        NdsHackRules("nds_blaze_black2_volt_white2_redux", 5, hasFairyType = true)

    val SACRED_GOLD_STORM_SILVER = NdsHackRules("nds_sacred_gold_storm_silver", 4, hasFairyType = false)
    val PLATINUM_KAIZO = NdsHackRules("nds_platinum_kaizo", 4, hasFairyType = false)

    private val RULES = listOf(
        RENEGADE_PLATINUM,
        SACRED_GOLD_STORM_SILVER,
        PLATINUM_KAIZO,
        BLAZE_BLACK2_VOLT_WHITE2_REDUX
    ).associateBy { it.profileId }

    /** Null for a retail game. */
    fun forProfile(profileId: String): NdsHackRules? = RULES[profileId]

    /** Documented changes of one hack. Null for a retail game. Always an estimate; see [NdsHackOverridePack]. */
    fun overridePackFor(profileId: String): NdsHackOverridePack? = NdsHackOverrideTables.packs[profileId]

    /** The hack behind the Calc tab's Fairy toggle for [generation]. */
    fun fairyHack(generation: Int): NdsHackRules =
        RULES.values.first { it.generation == generation && it.hasFairyType }

    /** Fairy moves by their main-series ID, which is not the hack's own move ID. */
    private val FAIRY_MOVE_IDS = listOf(574, 577, 583, 584, 585, 605)
    private val SPREAD_MOVE_IDS = setOf(574, 605)

    val fairyMoves: List<MoveInfo> by lazy {
        FAIRY_MOVE_IDS.mapNotNull(MoveDatabase::getRaw).filter { it.type == PokemonType.FAIRY }
    }

    /** Disarming Voice and Dazzling Gleam hit both opponents. */
    fun hitsBothFoes(move: MoveInfo): Boolean = move.id in SPREAD_MOVE_IDS

    /** The main-series typing of a species that became part Fairy in Gen 6, or null. */
    fun fairyTyping(speciesId: Int): List<PokemonType>? =
        SpeciesDatabase.getRaw(speciesId)?.let { listOfNotNull(it.type1, it.type2) }
            ?.takeIf { PokemonType.FAIRY in it }
}
