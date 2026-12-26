package com.dualdex.chronicle

import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.state.BattleCombatantSnapshot
import com.dualdex.state.BattleFieldSnapshot
import com.dualdex.state.BattleStatStages
import com.dualdex.state.ObservationSourceKind
import com.dualdex.state.ProvenancedValue
import com.dualdex.state.VersionedBattleSnapshot

internal fun <T : Any> sure(value: T?): ProvenancedValue<T> =
    if (value == null) ProvenancedValue.unknown() else ProvenancedValue.confirmed(value)

internal fun battler(
    species: String,
    level: Int = 10,
    hp: Int = 40,
    maxHp: Int = 40,
    status: String? = "Healthy",
    stages: BattleStatStages? = BattleStatStages(),
    slot: Int = 0
) = BattleCombatantSnapshot(
    slotIndex = slot,
    species = sure(species),
    level = sure(level),
    currentHp = sure(hp),
    maxHp = sure(maxHp),
    status = sure(status),
    statStages = sure(stages)
)

internal fun battleSnapshot(
    sequence: Long,
    player: List<BattleCombatantSnapshot> = listOf(battler("Pikachu")),
    foe: List<BattleCombatantSnapshot> = listOf(battler("Zubat")),
    weather: String? = "Clear",
    terrain: String? = "None",
    trickRoom: Boolean? = false,
    format: String = "Singles",
    session: String = "s1"
) = VersionedBattleSnapshot(
    sessionId = session,
    sourceKind = ObservationSourceKind.EMBEDDED_LIBRETRO,
    sequenceOrFrame = sequence,
    timestampMs = 1_000L * sequence,
    rulesetId = "gen3_vanilla",
    packVersion = "1",
    playerCombatants = player,
    opponentCombatants = foe,
    fieldState = BattleFieldSnapshot(sure(format), sure(weather), sure(terrain), sure(trickRoom))
)

internal fun partyMon(
    species: Int,
    pid: Long = species * 1_000L,
    nickname: String = "",
    level: Int = 5,
    hp: Int = 20,
    maxHp: Int = 20,
    status: Long = 0L,
    isEgg: Boolean = false,
    isValid: Boolean = true,
    isEmpty: Boolean = false
) = ParsedPokemon(
    isValid = isValid, isEmpty = isEmpty, pid = pid, tid = 47_113, sid = 51_729,
    nickname = nickname, otName = "SECRETOT", species = species, heldItem = 197, level = level,
    nature = 3, natureName = "Adamant", isShiny = false, abilitySlot = 1, isEgg = isEgg,
    friendship = 70, experience = 100L,
    hpIv = 31, attackIv = 30, defenseIv = 29, speedIv = 28, spAttackIv = 27, spDefenseIv = 26,
    hpEv = 252, attackEv = 251, defenseEv = 0, speedEv = 0, spAttackEv = 0, spDefenseEv = 0,
    moves = intArrayOf(89, 0, 0, 0), pp = intArrayOf(10, 0, 0, 0),
    currentHp = hp, maxHp = maxHp, attack = 10, defense = 10, speed = 10, spAttack = 10, spDefense = 10,
    statusCondition = status
)
