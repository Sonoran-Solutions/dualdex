package com.dualdex.pokemon.nds

import com.dualdex.pokemon.GameDataPack
import com.dualdex.pokemon.MoveCategory
import com.dualdex.pokemon.MoveDatabase
import com.dualdex.pokemon.MoveInfo
import com.dualdex.pokemon.PokemonType
import com.dualdex.pokemon.SpeciesDatabase
import com.dualdex.pokemon.SpeciesInfo
import com.dualdex.pokemon.TypeChart

/** The parts of a move that later generations changed. */
internal data class NdsMoveFix(val type: PokemonType, val category: MoveCategory, val power: Int)

/**
 * Shared shape of the retail Gen 4 and Gen 5 packs: the shared databases, cut at the generation's
 * last ID, with every type, base stat and move value that a later generation changed put back.
 *
 * Species are keyed by National Dex number, which is also what the DS save structures store.
 * IDs outside the generation resolve to nothing rather than to a later game's entry. Move accuracy
 * and PP are the shared presentation values and are not generation-corrected.
 *
 * No entry is reported as authoritative: the values describe the retail games, but no ROM was read.
 */
abstract class NdsDataPack internal constructor(
    override val id: String,
    override val generation: Int,
    private val speciesCount: Int,
    private val moveCount: Int,
    private val abilityCount: Int,
    private val typeFixes: Map<Int, Pair<PokemonType, PokemonType?>>,
    /** hp, atk, def, spa, spd, spe. */
    private val statFixes: Map<Int, IntArray>,
    private val moveFixes: Map<Int, NdsMoveFix>,
    /** Held items by in-game item ID. */
    val heldItems: Map<Int, String>
) : GameDataPack {
    final override val hasFairyType: Boolean = false
    final override val hasPhysicalSpecialSplit: Boolean = true
    final override val allowGlobalFallback: Boolean = false

    override fun getSpecies(id: Int): SpeciesInfo? {
        if (id !in 1..speciesCount) return null
        var species = SpeciesDatabase.getRaw(id) ?: return null
        typeFixes[id]?.let { species = species.copy(type1 = it.first, type2 = it.second) }
        statFixes[id]?.let {
            species = species.copy(
                baseHP = it[0], baseAtk = it[1], baseDef = it[2], baseSpA = it[3], baseSpD = it[4], baseSpe = it[5]
            )
        }
        return species
    }

    override fun getMove(id: Int): MoveInfo? {
        if (id !in 1..moveCount) return null
        val move = MoveDatabase.getRaw(id) ?: return null
        val fix = moveFixes[id] ?: return move
        return move.copy(type = fix.type, category = fix.category, power = fix.power)
    }

    // The shared lookup substitutes the later-generation entry when the pack has none.
    override fun getSpeciesByName(name: String): SpeciesInfo? =
        SpeciesDatabase.getByName(name)?.let { getSpecies(it.id) }

    override fun getMoveByName(name: String): MoveInfo? =
        MoveDatabase.getByName(name)?.let { getMove(it.id) }

    /** The 17-type chart: no Fairy, and Steel still resists Ghost and Dark. */
    override fun getEffectiveness(attackType: PokemonType, defType: PokemonType): Double {
        if (attackType == PokemonType.FAIRY || defType == PokemonType.FAIRY) return 1.0
        return TypeChart.getEffectiveness(attackType, defType, steelResistsGhostDark = true).toDouble()
    }

    fun abilityName(id: Int): String? = if (id in 1..abilityCount) ABILITIES[id - 1] else null

    fun heldItemName(id: Int): String? = heldItems[id]

    val abilityNames: List<String> get() = ABILITIES.take(abilityCount)

    internal companion object {
        /** In-game ability IDs 1..164; Gen 4 ends at Bad Dreams (123). */
        private val ABILITIES = listOf(
            "Stench", "Drizzle", "Speed Boost", "Battle Armor", "Sturdy", "Damp", "Limber", "Sand Veil",
            "Static", "Volt Absorb", "Water Absorb", "Oblivious", "Cloud Nine", "Compound Eyes",
            "Insomnia", "Color Change", "Immunity", "Flash Fire", "Shield Dust", "Own Tempo",
            "Suction Cups", "Intimidate", "Shadow Tag", "Rough Skin", "Wonder Guard", "Levitate",
            "Effect Spore", "Synchronize", "Clear Body", "Natural Cure", "Lightning Rod", "Serene Grace",
            "Swift Swim", "Chlorophyll", "Illuminate", "Trace", "Huge Power", "Poison Point",
            "Inner Focus", "Magma Armor", "Water Veil", "Magnet Pull", "Soundproof", "Rain Dish",
            "Sand Stream", "Pressure", "Thick Fat", "Early Bird", "Flame Body", "Run Away", "Keen Eye",
            "Hyper Cutter", "Pickup", "Truant", "Hustle", "Cute Charm", "Plus", "Minus", "Forecast",
            "Sticky Hold", "Shed Skin", "Guts", "Marvel Scale", "Liquid Ooze", "Overgrow", "Blaze",
            "Torrent", "Swarm", "Rock Head", "Drought", "Arena Trap", "Vital Spirit", "White Smoke",
            "Pure Power", "Shell Armor", "Air Lock", "Tangled Feet", "Motor Drive", "Rivalry", "Steadfast",
            "Snow Cloak", "Gluttony", "Anger Point", "Unburden", "Heatproof", "Simple", "Dry Skin",
            "Download", "Iron Fist", "Poison Heal", "Adaptability", "Skill Link", "Hydration",
            "Solar Power", "Quick Feet", "Normalize", "Sniper", "Magic Guard", "No Guard", "Stall",
            "Technician", "Leaf Guard", "Klutz", "Mold Breaker", "Super Luck", "Aftermath", "Anticipation",
            "Forewarn", "Unaware", "Tinted Lens", "Filter", "Slow Start", "Scrappy", "Storm Drain",
            "Ice Body", "Solid Rock", "Snow Warning", "Honey Gather", "Frisk", "Reckless", "Multitype",
            "Flower Gift", "Bad Dreams", "Pickpocket", "Sheer Force", "Contrary", "Unnerve", "Defiant",
            "Defeatist", "Cursed Body", "Healer", "Friend Guard", "Weak Armor", "Heavy Metal",
            "Light Metal", "Multiscale", "Toxic Boost", "Flare Boost", "Harvest", "Telepathy", "Moody",
            "Overcoat", "Poison Touch", "Regenerator", "Big Pecks", "Sand Rush", "Wonder Skin", "Analytic",
            "Illusion", "Imposter", "Infiltrator", "Mummy", "Moxie", "Justified", "Rattled",
            "Magic Bounce", "Sap Sipper", "Prankster", "Sand Force", "Iron Barbs", "Zen Mode",
            "Victory Star", "Turboblaze", "Teravolt"
        )
    }
}
