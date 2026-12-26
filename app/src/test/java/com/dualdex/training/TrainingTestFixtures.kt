package com.dualdex.training

import com.dualdex.pokemon.GameDataPack
import com.dualdex.pokemon.ItemDatabase
import com.dualdex.pokemon.NatureTable
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.pokemon.PokemonType
import com.dualdex.pokemon.SpeciesInfo

internal fun natureId(name: String): Int = NatureTable.getAll().first { it.name == name }.id

/** Player Pokémon with [evs]/[ivs] in HP, Atk, Def, SpA, SpD, Spe order. */
internal fun playerMon(
    species: Int,
    level: Int = 50,
    nature: String = "Hardy",
    evs: List<Int> = List(6) { 0 },
    ivs: List<Int> = List(6) { 31 },
    heldItem: Int = 0,
    friendship: Int = 0,
    moves: IntArray = IntArray(4),
    pid: Long = 0L,
    attack: Int = 0,
    defense: Int = 0,
    speed: Int = 0,
    isValid: Boolean = true,
    isEmpty: Boolean = false,
    isEgg: Boolean = false
) = ParsedPokemon(
    isValid = isValid, isEmpty = isEmpty, pid = pid, tid = 0, sid = 0, nickname = "", otName = "",
    species = species, heldItem = heldItem, level = level, nature = natureId(nature), natureName = nature,
    isShiny = false, abilitySlot = 0, isEgg = isEgg, friendship = friendship, experience = 0L,
    hpIv = ivs[0], attackIv = ivs[1], defenseIv = ivs[2], spAttackIv = ivs[3], spDefenseIv = ivs[4], speedIv = ivs[5],
    hpEv = evs[0], attackEv = evs[1], defenseEv = evs[2], spAttackEv = evs[3], spDefenseEv = evs[4], speedEv = evs[5],
    moves = moves, pp = IntArray(4), currentHp = 1, maxHp = 1, attack = attack, defense = defense, speed = speed,
    spAttack = 0, spDefense = 0, statusCondition = 0L
)

internal fun readyReport(mon: ParsedPokemon, pack: GameDataPack): EvTrainingReport =
    (EvTrainingPlanner.analyze(mon, pack) as EvTrainingResult.Ready).report

internal const val EMERALD = 1
internal const val FIRERED = 2
internal const val LEAFGREEN = 3
internal const val RUBY = 4
internal const val SAPPHIRE = 5
internal const val HNS = 8

internal val gen3Item: (Int) -> String = { ItemDatabase.get(it, isExpansion = false).name }
internal val expansionItem: (Int) -> String = { ItemDatabase.get(it, isExpansion = true).name }

/** [delegate] as if its base stats were verified, to exercise projections under its rules. */
internal class VerifiedStatsPack(
    private val delegate: GameDataPack,
    override val generation: Int = delegate.generation
) : GameDataPack by delegate {
    override fun hasVerifiedBaseStats(romSpeciesId: Int) = true
}

/** [delegate] with one species replaced by verified base stats that no bundled species has. */
internal class SingleSpeciesPack(
    private val delegate: GameDataPack,
    private val species: SpeciesInfo
) : GameDataPack by delegate {
    override fun getSpecies(id: Int): SpeciesInfo? = species.takeIf { it.id == id }
    override fun getSpeciesByRomSpeciesId(romSpeciesId: Int): SpeciesInfo? = getSpecies(romSpeciesId)
    override fun hasVerifiedBaseStats(romSpeciesId: Int) = true
}

internal fun speciesOf(id: Int, name: String, hp: Int, atk: Int, def: Int, spa: Int, spd: Int, spe: Int) =
    SpeciesInfo(id, name, PokemonType.NORMAL, null, hp, atk, def, spa, spd, spe)
