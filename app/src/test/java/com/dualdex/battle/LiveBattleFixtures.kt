package com.dualdex.battle

import com.dualdex.calculator.DamageCalculationRequest
import com.dualdex.calculator.DamageCalculationResponse
import com.dualdex.calculator.buildCalcRequestJson
import com.dualdex.calculator.parseCalcResponseJson
import com.dualdex.companion.CompanionViewModel
import com.dualdex.emulator.LibretroCoreCoordinator
import com.dualdex.emulator.RomIdentity
import com.dualdex.emulator.bindSyntheticRom
import com.dualdex.emulator.syntheticRomBridge
import com.dualdex.nuzlocke.NuzlockeStore
import com.dualdex.pokemon.Gen3VanillaDataPack
import com.dualdex.pokemon.LiveBattlerSnapshot
import com.dualdex.pokemon.LiveBattlerStatus
import com.dualdex.pokemon.LiveBattlerTypeEncoding
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.pokemon.PokemonType
import com.dualdex.pokemon.SpeciesInfo
import com.dualdex.pokemon.TrainerCardSnapshot
import com.dualdex.pokemon.hns.HnsBattlerRole
import com.dualdex.pokemon.hns.HnsBattlerRuntimeState
import com.dualdex.romhack.RomCompatibility
import com.dualdex.romhack.RomHackProfile
import com.dualdex.romhack.RuntimeRomTrust
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import java.io.File

internal val FIXTURE_SHA = "a".repeat(64)
internal val OTHER_SHA = "b".repeat(64)

internal fun fixtureMon(
    species: Int = 6,
    pid: Long = 1L,
    level: Int = 50,
    nickname: String = "",
    moves: List<Int> = listOf(53, 89, 0, 0),
    pp: List<Int> = listOf(15, 10, 0, 0),
    heldItem: Int = 0,
    hp: Int = 150,
    maxHp: Int = 150,
    isEgg: Boolean = false,
    iv: Int = 0,
    ev: Int = 0,
    natureName: String = "Hardy",
    status: Long = 0L,
    isValid: Boolean = true
) = ParsedPokemon(
    isValid = isValid, isEmpty = false, pid = pid, tid = 2, sid = 3, nickname = nickname, otName = "OT",
    species = species, heldItem = heldItem, level = level, nature = 0, natureName = natureName,
    isShiny = false, abilitySlot = 0, isEgg = isEgg, friendship = 0, experience = 0L,
    hpIv = iv, attackIv = iv, defenseIv = iv, speedIv = iv, spAttackIv = iv, spDefenseIv = iv,
    hpEv = ev, attackEv = ev, defenseEv = ev, speedEv = ev, spAttackEv = ev, spDefenseEv = ev,
    moves = moves.toIntArray(), pp = pp.toIntArray(), currentHp = hp, maxHp = maxHp,
    attack = 100, defense = 100, speed = 100, spAttack = 100, spDefense = 100, statusCondition = status
)

/** FireRed whose battle-state reads count as proven, so battle readers are allowed to run. */
internal fun fixtureProfile(sha: String = FIXTURE_SHA) = RomHackProfile.DEFAULT_FIRERED.copy(
    sha256Hashes = listOf(sha), battleStateReadVerified = true
)

internal fun fixtureTrust(profile: RomHackProfile = fixtureProfile(), sha: String = FIXTURE_SHA) =
    RuntimeRomTrust.from(RomCompatibility.verified(profile, sha), sha)

internal fun fixtureBattler(
    mon: ParsedPokemon,
    partySlot: Int = 0,
    battlerIndex: Int = 0,
    item: Int = mon.heldItem,
    ability: Int = 0,
    weather: Int = 0,
    sideStatus: Int = 0,
    fieldStatuses: Int = 0,
    battlersCount: Int = 2
) = LiveBattlerSnapshot(
    status = LiveBattlerStatus.OBSERVED, battlerIndex = battlerIndex, partySlot = partySlot,
    battlersCount = battlersCount, typeEncoding = LiveBattlerTypeEncoding.VANILLA_GEN3,
    species = mon.species, hp = mon.currentHp, maxHp = mon.maxHp, level = mon.level,
    attack = mon.attack, defense = mon.defense, speed = mon.speed,
    spAttack = mon.spAttack, spDefense = mon.spDefense, status1 = mon.statusCondition.toInt(),
    type1 = gen3TypeId(mon) { it.type1 }, type2 = gen3TypeId(mon) { it.type2 ?: it.type1 }, type3 = 0xFF,
    item = item, ability = ability, personality = mon.pid.toInt(), moves = mon.moves.toList(),
    fieldStateObserved = true, battleWeather = weather, sideStatus = sideStatus, fieldStatuses = fieldStatuses
)

private fun gen3TypeId(mon: ParsedPokemon, pick: (SpeciesInfo) -> PokemonType): Int {
    val type = pick(Gen3VanillaDataPack.getSpeciesByRomSpeciesId(mon.species)!!)
    return ((0..8) + (10..17)).first { PokemonType.fromGbaId(it) == type }
}

private val repoRoot = generateSequence(File(checkNotNull(System.getProperty("user.dir")))) { it.parentFile }
    .first { File(it, "ci.sh").isFile }

/** Runs [request] through the calculator bundle the app ships, exactly as production serializes it. */
internal fun runShippedCalculator(request: DamageCalculationRequest): DamageCalculationResponse {
    val process = ProcessBuilder(
        "node", File(repoRoot, "tools/calc-bundler/run_production_request.js").path,
        File(repoRoot, "app/src/main/assets/calc_bundle.js").path
    ).redirectErrorStream(true).start()
    process.outputStream.bufferedWriter().use { it.write(buildCalcRequestJson(request)) }
    val json = process.inputStream.bufferedReader().readText()
    assertEquals(json, 0, process.waitFor())
    return parseCalcResponseJson(request, json).also { assertTrue(json, it.success) }
}

/** A core whose memory reads are plain variables, driven through the view model's real poll. */
internal class FakeBattleCore : LibretroCoreCoordinator(bridge = syntheticRomBridge()) {
    var party = arrayOf(fixtureMon(species = 6, pid = 100L))
    var enemies = arrayOf(fixtureMon(species = 130, pid = 1L))
    var presence = 1
    var activeEnemy = 0
    var enemyBattler: LiveBattlerSnapshot? = null
    var playerState: HnsBattlerRuntimeState? = null
    var hnsBattlers: List<HnsBattlerRuntimeState> = emptyList()
    var card: TrainerCardSnapshot? = null
    var cardReads = 0

    override fun readPartyFromCore(gameId: Int): Array<ParsedPokemon>? = party
    override fun readEnemyPartyFromCore(gameId: Int): Array<ParsedPokemon>? = enemies
    override fun readBattlePresence(gameId: Int): Int = presence
    override fun getActiveBattlerSlot(gameId: Int): Int = 0
    override fun resolveActiveEnemy(gameId: Int) =
        ActiveEnemyResolution(ActiveEnemyState.SLOT, partySlot = activeEnemy, opponentBattlers = 1)

    override fun readBattleStatStages(gameId: Int, battlerIndex: Int): IntArray? = IntArray(7)
    override fun readLiveBattlerState(gameId: Int, role: Int): LiveBattlerSnapshot =
        enemyBattler?.takeIf { role == LiveBattlerSnapshot.ROLE_OPPONENT } ?: LiveBattlerSnapshot()

    override fun readBattlerRuntimeState(gameId: Int, role: Int): HnsBattlerRuntimeState =
        playerState?.takeIf { role == HnsBattlerRole.PLAYER } ?: HnsBattlerRuntimeState()

    override fun readHnsBattlers(gameId: Int): List<HnsBattlerRuntimeState> = hnsBattlers

    override fun readTrainerCard(gameId: Int, runtimeTrust: RuntimeRomTrust): TrainerCardSnapshot? {
        cardReads++
        return card
    }
}

internal fun badgeCard(badges: Int) = TrainerCardSnapshot(
    playerName = "RED", isFemale = false, trainerId = 1, secretId = 2, money = 0L,
    playHours = 0, playMinutes = 0, playSeconds = 0, badgeBits = (1 shl badges) - 1, badgeCount = badges
)

internal fun liveViewModel(
    core: FakeBattleCore,
    store: NuzlockeStore? = null,
    profile: RomHackProfile = fixtureProfile(),
    sha: String = FIXTURE_SHA
): CompanionViewModel {
    val vm = CompanionViewModel(coreCoordinator = core, nuzlockeStore = store)
    startSession(vm, core, profile, sha)
    return vm
}

internal fun startSession(vm: CompanionViewModel, core: FakeBattleCore, profile: RomHackProfile, sha: String) {
    val identity = RomIdentity(sha, profile.name)
    bindSyntheticRom(core, identity)
    vm.setRomSession(RomCompatibility.verified(profile, sha), identity)
}
