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

    /** Which Gen 2 item table this game uses; null in Gen 1, which has no held items. */
    val itemVariant: Gen2MapNames.Variant?
        get() = when (gen2Variant) {
            Gen2GameVariant.GOLD_SILVER -> Gen2MapNames.Variant.GOLD_SILVER
            Gen2GameVariant.CRYSTAL -> Gen2MapNames.Variant.CRYSTAL
            null -> null
        }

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

/** How the active battler in the battle struct contradicts the party record its slot points at. */
enum class Gen12JoinConflict { PARTY_COUNT, EGG, SPECIES, LEVEL, DVS }

/**
 * One observed Game Boy battle.
 *
 * [player] and [enemy] come from the battle structs, so their stats already include stages, badge
 * boosts, burn and paralysis. The enemy's Stat Exp is 0: wild and trainer Pokemon have none.
 *
 * @property badgesMask `wObtainedBadges`, or null where the reader does not expose it (Gen 2).
 * @property playerTypesAreSpeciesTypes false after Conversion or a similar type change, which the
 *   engine cannot represent because it takes types from the species.
 * @property enemyTypesAreSpeciesTypes the same for the opponent.
 * @property playerConflicts why [player] is not the party's Pokemon in [activePartySlot]; empty when
 *   the two agree. On a conflict nothing from the party record is mixed into [player], and nothing may
 *   be calculated with it. The readers do not report Transform, so a transformed player is a conflict.
 */
data class Gen12LiveBattle(
    val activePartySlot: Int,
    val player: ParsedPokemon,
    val playerStages: StatStages,
    val enemy: ParsedPokemon,
    val enemyStages: StatStages,
    val badgesMask: Int?,
    val playerTypesAreSpeciesTypes: Boolean,
    val enemyTypesAreSpeciesTypes: Boolean,
    val playerConflicts: Set<Gen12JoinConflict> = emptySet()
) {
    val typesAreSpeciesTypes: Boolean get() = playerTypesAreSpeciesTypes && enemyTypesAreSpeciesTypes
}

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
        fun mon(m: Gen1BattleMon) = parsed(
            pack = Gen1DataPack, species = m.internalSpecies, level = m.level, status = m.status,
            moves = m.moves, dvs = m.dvs, statExp = NO_STAT_EXP, hp = m.hp, maxHp = m.maxHp,
            stats = intArrayOf(m.stats.attack, m.stats.defense, m.stats.special, m.stats.special, m.stats.speed)
        )
        val observed = mon(battle.player)
        val conflicts = joinConflicts(battle.partyCount, party, observed, record)
        val playerStages = battle.playerStages.run {
            stages(attack, defense, speed, special, special, accuracy, evasion)
        } ?: return null
        val enemyStages = battle.enemyStages.run {
            stages(attack, defense, speed, special, special, accuracy, evasion)
        } ?: return null
        return Gen12LiveBattle(
            activePartySlot = battle.activePartySlot,
            player = if (conflicts.isEmpty()) observed.joinedTo(record) else observed.copy(ivsEvsKnown = false),
            playerStages = playerStages,
            enemy = mon(battle.enemy),
            enemyStages = enemyStages,
            badgesMask = battle.badgesMask,
            playerTypesAreSpeciesTypes = battle.player.run { hasSpeciesTypes(Gen1DataPack, internalSpecies, type1, type2) },
            enemyTypesAreSpeciesTypes = battle.enemy.run { hasSpeciesTypes(Gen1DataPack, internalSpecies, type1, type2) },
            playerConflicts = conflicts
        )
    }

    fun battle(snapshot: Gen2BattleSnapshot?, party: List<ParsedPokemon>): Gen12LiveBattle? {
        val battle = snapshot?.battle ?: return null
        val record = party.getOrNull(battle.activePartySlot) ?: return null
        fun mon(m: Gen2BattleMon) = parsed(
            pack = Gen2DataPack, species = m.species, level = m.level, status = m.status,
            moves = m.moves, dvs = m.dvs, statExp = NO_STAT_EXP, hp = m.hp, maxHp = m.maxHp,
            stats = intArrayOf(
                m.stats.attack, m.stats.defense, m.stats.spAttack, m.stats.spDefense, m.stats.speed
            ),
            heldItem = m.heldItem, isShiny = m.isShiny, friendship = m.happiness
        )
        val observed = mon(battle.player)
        val conflicts = joinConflicts(battle.partyCount, party, observed, record)
        val playerStages = battle.playerStages.run {
            stages(attack, defense, speed, spAttack, spDefense, accuracy, evasion)
        } ?: return null
        val enemyStages = battle.enemyStages.run {
            stages(attack, defense, speed, spAttack, spDefense, accuracy, evasion)
        } ?: return null
        return Gen12LiveBattle(
            activePartySlot = battle.activePartySlot,
            player = if (conflicts.isEmpty()) observed.joinedTo(record) else observed.copy(ivsEvsKnown = false),
            playerStages = playerStages,
            enemy = mon(battle.enemy),
            enemyStages = enemyStages,
            badgesMask = null,
            playerTypesAreSpeciesTypes = battle.player.run { hasSpeciesTypes(Gen2DataPack, species, type1, type2) },
            enemyTypesAreSpeciesTypes = battle.enemy.run { hasSpeciesTypes(Gen2DataPack, species, type1, type2) },
            playerConflicts = conflicts
        )
    }

    private val NO_STAT_EXP = GbStatExp(0, 0, 0, 0, 0)

    private fun joinConflicts(
        partyCount: Int,
        party: List<ParsedPokemon>,
        observed: ParsedPokemon,
        record: ParsedPokemon
    ): Set<Gen12JoinConflict> = buildSet {
        fun dvs(mon: ParsedPokemon) = listOf(mon.attackIv, mon.defenseIv, mon.speedIv, mon.spAttackIv)
        if (partyCount != party.size) add(Gen12JoinConflict.PARTY_COUNT)
        if (record.isEgg) add(Gen12JoinConflict.EGG)
        if (observed.species != record.species) add(Gen12JoinConflict.SPECIES)
        if (observed.level != record.level) add(Gen12JoinConflict.LEVEL)
        if (dvs(observed) != dvs(record)) add(Gen12JoinConflict.DVS)
    }

    /** Adds what only the party record knows: who the Pokemon is and its Stat Exp. */
    private fun ParsedPokemon.joinedTo(record: ParsedPokemon) = copy(
        pid = record.pid, tid = record.tid, nickname = record.nickname, otName = record.otName,
        hpEv = record.hpEv, attackEv = record.attackEv, defenseEv = record.defenseEv,
        speedEv = record.speedEv, spAttackEv = record.spAttackEv, spDefenseEv = record.spDefenseEv
    )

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
