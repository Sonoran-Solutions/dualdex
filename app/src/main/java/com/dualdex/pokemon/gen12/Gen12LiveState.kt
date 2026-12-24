package com.dualdex.pokemon.gen12

import com.dualdex.battle.StatStages
import com.dualdex.pokemon.GbDvs
import com.dualdex.pokemon.GbMoveSlot
import com.dualdex.pokemon.GbStatExp
import com.dualdex.pokemon.Gen1BattleMon
import com.dualdex.pokemon.Gen1BattleSnapshot
import com.dualdex.pokemon.Gen1GameVariant
import com.dualdex.pokemon.Gen1PartyMon
import com.dualdex.pokemon.Gen2BattleMon
import com.dualdex.pokemon.Gen2BattleSnapshot
import com.dualdex.pokemon.Gen2GameVariant
import com.dualdex.pokemon.Gen2PartyMon
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.romhack.RomHackProfile

/** The retail Game Boy layouts the native readers support. */
enum class Gen12GameSystem(
    val pack: RetailGbDataPack,
    val gen1Variant: Gen1GameVariant? = null,
    val gen2Variant: Gen2GameVariant? = null
) {
    RED_BLUE(Gen1DataPack, gen1Variant = Gen1GameVariant.RED_BLUE),
    YELLOW(Gen1DataPack, gen1Variant = Gen1GameVariant.YELLOW),
    GOLD_SILVER(Gen2DataPack, gen2Variant = Gen2GameVariant.GOLD_SILVER),
    CRYSTAL(Gen2DataPack, gen2Variant = Gen2GameVariant.CRYSTAL);

    companion object {
        /** By retail profile id only: a hack sharing the data pack may have moved its WRAM. */
        fun forProfile(profile: RomHackProfile): Gen12GameSystem? = when (profile.id) {
            "gb_red", "gb_blue" -> RED_BLUE
            "gb_yellow" -> YELLOW
            "gbc_gold", "gbc_silver" -> GOLD_SILVER
            "gbc_crystal" -> CRYSTAL
            else -> null
        }?.takeIf { profile.gameDataPackId.equals(it.pack.id, ignoreCase = true) }
    }
}

/**
 * One observed Game Boy battle.
 *
 * [player] and [enemy] come from the battle structs, so their stats already include stages, badge
 * boosts, burn and paralysis. The enemy's Stat Exp is 0: wild and trainer Pokemon have none.
 *
 * @property badgesMask `wObtainedBadges`, or null where the reader does not expose it (Gen 2).
 * @property typesAreSpeciesTypes false after Conversion or a similar type change, which the engine
 *   cannot represent because it takes types from the species.
 */
data class Gen12LiveBattle(
    val activePartySlot: Int,
    val player: ParsedPokemon,
    val playerStages: StatStages,
    val enemy: ParsedPokemon,
    val enemyStages: StatStages,
    val badgesMask: Int?,
    val typesAreSpeciesTypes: Boolean
)

/**
 * Presents Game Boy records as [ParsedPokemon] so the existing screens can show them.
 *
 * DVs (0..15) occupy the IV fields and 16-bit Stat Exp the EV fields, with the single Special value in
 * both the Sp. Atk and Sp. Def slots. `species` is the ROM's own id, as everywhere else.
 */
object Gen12LiveState {

    fun fromParty(mon: Gen1PartyMon): ParsedPokemon = parsed(
        pack = Gen1DataPack, species = mon.internalSpecies, level = mon.level, status = mon.status,
        moves = mon.moves, dvs = mon.dvs, statExp = mon.statExp, hp = mon.hp, maxHp = mon.maxHp,
        stats = intArrayOf(mon.stats.attack, mon.stats.defense, mon.stats.special, mon.stats.special, mon.stats.speed),
        otId = mon.otId, experience = mon.experience, nickname = mon.nickname, otName = mon.otName
    )

    fun fromParty(mon: Gen2PartyMon): ParsedPokemon = parsed(
        pack = Gen2DataPack, species = mon.species, level = mon.level, status = mon.status,
        moves = mon.moves, dvs = mon.dvs, statExp = mon.statExp, hp = mon.hp, maxHp = mon.maxHp,
        stats = intArrayOf(
            mon.stats.attack, mon.stats.defense, mon.stats.spAttack, mon.stats.spDefense, mon.stats.speed
        ),
        otId = mon.otId, experience = mon.experience, nickname = mon.nickname, otName = mon.otName,
        heldItem = mon.heldItem, isEgg = mon.isEgg, isShiny = mon.isShiny, friendship = mon.happiness
    )

    /** Null outside battle, when the active party record is missing, or when a stage is impossible. */
    fun battle(snapshot: Gen1BattleSnapshot?, party: List<ParsedPokemon>): Gen12LiveBattle? {
        val battle = snapshot?.battle ?: return null
        val record = party.getOrNull(battle.activePartySlot) ?: return null
        fun mon(m: Gen1BattleMon, statExp: GbStatExp) = parsed(
            pack = Gen1DataPack, species = m.internalSpecies, level = m.level, status = m.status,
            moves = m.moves, dvs = m.dvs, statExp = statExp, hp = m.hp, maxHp = m.maxHp,
            stats = intArrayOf(m.stats.attack, m.stats.defense, m.stats.special, m.stats.special, m.stats.speed)
        )
        val playerStages = battle.playerStages.run {
            stages(attack, defense, speed, special, special, accuracy, evasion)
        } ?: return null
        val enemyStages = battle.enemyStages.run {
            stages(attack, defense, speed, special, special, accuracy, evasion)
        } ?: return null
        return Gen12LiveBattle(
            activePartySlot = battle.activePartySlot,
            player = mon(battle.player, statExpOf(record)).identifiedBy(record),
            playerStages = playerStages,
            enemy = mon(battle.enemy, NO_STAT_EXP),
            enemyStages = enemyStages,
            badgesMask = battle.badgesMask,
            typesAreSpeciesTypes = battle.player.run { hasSpeciesTypes(Gen1DataPack, internalSpecies, type1, type2) } &&
                battle.enemy.run { hasSpeciesTypes(Gen1DataPack, internalSpecies, type1, type2) }
        )
    }

    fun battle(snapshot: Gen2BattleSnapshot?, party: List<ParsedPokemon>): Gen12LiveBattle? {
        val battle = snapshot?.battle ?: return null
        val record = party.getOrNull(battle.activePartySlot) ?: return null
        fun mon(m: Gen2BattleMon, statExp: GbStatExp) = parsed(
            pack = Gen2DataPack, species = m.species, level = m.level, status = m.status,
            moves = m.moves, dvs = m.dvs, statExp = statExp, hp = m.hp, maxHp = m.maxHp,
            stats = intArrayOf(
                m.stats.attack, m.stats.defense, m.stats.spAttack, m.stats.spDefense, m.stats.speed
            ),
            heldItem = m.heldItem, isShiny = m.isShiny, friendship = m.happiness
        )
        val playerStages = battle.playerStages.run {
            stages(attack, defense, speed, spAttack, spDefense, accuracy, evasion)
        } ?: return null
        val enemyStages = battle.enemyStages.run {
            stages(attack, defense, speed, spAttack, spDefense, accuracy, evasion)
        } ?: return null
        return Gen12LiveBattle(
            activePartySlot = battle.activePartySlot,
            player = mon(battle.player, statExpOf(record)).identifiedBy(record),
            playerStages = playerStages,
            enemy = mon(battle.enemy, NO_STAT_EXP),
            enemyStages = enemyStages,
            badgesMask = null,
            typesAreSpeciesTypes = battle.player.run { hasSpeciesTypes(Gen2DataPack, species, type1, type2) } &&
                battle.enemy.run { hasSpeciesTypes(Gen2DataPack, species, type1, type2) }
        )
    }

    private val NO_STAT_EXP = GbStatExp(0, 0, 0, 0, 0)

    private fun statExpOf(mon: ParsedPokemon) =
        GbStatExp(mon.hpEv, mon.attackEv, mon.defenseEv, mon.speedEv, mon.spAttackEv)

    private fun ParsedPokemon.identifiedBy(record: ParsedPokemon) =
        copy(pid = record.pid, tid = record.tid, nickname = record.nickname, otName = record.otName)

    private fun stages(atk: Int, def: Int, spe: Int, spa: Int, spd: Int, acc: Int, eva: Int): StatStages? =
        if (listOf(atk, def, spe, spa, spd, acc, eva).all { it in -6..6 }) {
            StatStages(atk = atk, def = def, spe = spe, spa = spa, spd = spd, acc = acc, eva = eva)
        } else {
            null
        }

    private fun hasSpeciesTypes(pack: RetailGbDataPack, romSpecies: Int, type1: Int, type2: Int): Boolean {
        val info = pack.getSpeciesByRomSpeciesId(romSpecies) ?: return false
        val observed = setOf(pack.typeFromRomId(type1), pack.typeFromRomId(type2))
        return observed == setOf(info.type1, info.type2 ?: info.type1)
    }

    /** [stats] is Attack, Defense, Sp. Atk, Sp. Def, Speed. */
    private fun parsed(
        pack: RetailGbDataPack,
        species: Int,
        level: Int,
        status: Int,
        moves: List<GbMoveSlot>,
        dvs: GbDvs,
        statExp: GbStatExp,
        hp: Int,
        maxHp: Int,
        stats: IntArray,
        otId: Int = 0,
        experience: Long = 0L,
        nickname: String = "",
        otName: String = "",
        heldItem: Int = 0,
        isEgg: Boolean = false,
        isShiny: Boolean = false,
        friendship: Int = 0
    ) = ParsedPokemon(
        isValid = pack.getSpeciesByRomSpeciesId(species) != null,
        isEmpty = false,
        // Game Boy Pokemon have no personality value; trainer id and DVs identify one well enough
        // for the UI to notice that a different Pokemon is shown.
        pid = (otId.toLong() shl 16) or
            ((dvs.attack shl 12) or (dvs.defense shl 8) or (dvs.speed shl 4) or dvs.special).toLong(),
        tid = otId,
        sid = 0,
        nickname = nickname,
        otName = otName,
        species = species,
        heldItem = heldItem,
        level = level,
        nature = 0,
        natureName = "",
        isShiny = isShiny,
        abilitySlot = 0,
        isEgg = isEgg,
        friendship = friendship,
        experience = experience,
        hpIv = dvs.hp,
        attackIv = dvs.attack,
        defenseIv = dvs.defense,
        speedIv = dvs.speed,
        spAttackIv = dvs.special,
        spDefenseIv = dvs.special,
        hpEv = statExp.hp,
        attackEv = statExp.attack,
        defenseEv = statExp.defense,
        speedEv = statExp.speed,
        spAttackEv = statExp.special,
        spDefenseEv = statExp.special,
        moves = IntArray(4) { moves.getOrNull(it)?.moveId ?: 0 },
        pp = IntArray(4) { moves.getOrNull(it)?.pp ?: 0 },
        currentHp = hp,
        maxHp = maxHp,
        attack = stats[0],
        defense = stats[1],
        spAttack = stats[2],
        spDefense = stats[3],
        speed = stats[4],
        // Same bit layout as Gen 3: sleep 0..2, poison 3, burn 4, freeze 5, paralysis 6.
        statusCondition = status.toLong(),
        abilitySlotKnown = false
    )
}
