package com.dualdex.tactics

import com.dualdex.pokemon.Gen3VanillaDataPack
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.pokemon.hns.HeartAndSoul205DataPack
import com.dualdex.pokemon.hns.HnsChallengeField
import com.dualdex.pokemon.hns.HnsChallengeSettingsSnapshot
import com.dualdex.romhack.RomHackProfile

internal val gen3Rules: TacticsRules = TacticsRules.of(RomHackProfile.DEFAULT_FIRERED, Gen3VanillaDataPack, null)!!

internal val hnsProfile: RomHackProfile = RomHackProfile.DEFAULT_FIRERED.copy(
    id = "pokemon_heart_and_soul", engine = "pokeemerald-expansion", gameDataPackId = "hns_2_0_5", hasPhysSpecSplit = true
)

internal fun hnsRules(settings: HnsChallengeSettingsSnapshot?): TacticsRules? =
    TacticsRules.of(hnsProfile, HeartAndSoul205DataPack, settings)

/** An observed H&S challenge setting. */
internal fun setting(raw: Int) = HnsChallengeField(observed = true, raw = raw)

/** Level 50 party member with 100 in every stat. [species] is the ROM species id (= dex number up to 251). */
internal fun mon(
    species: Int,
    moves: List<Int> = emptyList(),
    pp: List<Int> = moves.map { 10 },
    currentHp: Int = 200,
    maxHp: Int = 200,
    attack: Int = 100,
    defense: Int = 100,
    spAttack: Int = 100,
    spDefense: Int = 100,
    speed: Int = 100,
    heldItem: Int = 0,
    abilitySlot: Int = 0,
    iv: Int = 31,
    isEgg: Boolean = false,
    isEmpty: Boolean = false,
    statusCondition: Long = 0L,
    pid: Long = species * 1000L,
    nickname: String = "Mon$species"
) = ParsedPokemon(
    isValid = !isEmpty, isEmpty = isEmpty, pid = pid, tid = 1, sid = 2, nickname = nickname, otName = "Red",
    species = species, heldItem = heldItem, level = 50, nature = 0, natureName = "Hardy", isShiny = false,
    abilitySlot = abilitySlot, isEgg = isEgg, friendship = 70, experience = 0L,
    hpIv = iv, attackIv = iv, defenseIv = iv, speedIv = iv, spAttackIv = iv, spDefenseIv = iv,
    hpEv = 0, attackEv = 0, defenseEv = 0, speedEv = 0, spAttackEv = 0, spDefenseEv = 0,
    moves = IntArray(4) { moves.getOrElse(it) { 0 } }, pp = IntArray(4) { pp.getOrElse(it) { 0 } },
    currentHp = currentHp, maxHp = maxHp, attack = attack, defense = defense, speed = speed,
    spAttack = spAttack, spDefense = spDefense, statusCondition = statusCondition
)
