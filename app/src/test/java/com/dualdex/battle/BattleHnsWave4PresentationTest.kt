package com.dualdex.battle

import com.dualdex.calculator.CalcLimitation
import com.dualdex.calculator.DamageCalculationRequest
import com.dualdex.calculator.DamageCalculationResponse
import com.dualdex.calculator.HnsPostBetaMoveAuthority
import com.dualdex.calculator.buildCalcRequestJson
import com.dualdex.calculator.parseCalcResponseJson
import com.dualdex.calculator.census.HnsCalcCensusBaseline as Baseline
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.pokemon.PokemonType
import com.dualdex.pokemon.hns.HeartAndSoul205DataPack
import com.dualdex.pokemon.hns.Hns205ItemCatalogue
import com.dualdex.pokemon.hns.HnsBattlerRuntimeState
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/**
 * The Battle tab's own friendship, PP, IV and scope wiring for the Wave 4 moves, from the presenter
 * through the production boundary and serializer to the shipped QuickJS bundle.
 */
class BattleHnsWave4PresentationTest {
    private fun mon(species: Int, moves: List<Int> = listOf(33, 0, 0, 0), pp: List<Int> = listOf(35, 0, 0, 0),
                    friendship: Int = 255, known: Boolean = true) = ParsedPokemon(
        isValid = true, isEmpty = false, pid = 255L, tid = 1, sid = 2, nickname = "", otName = "", species = species,
        heldItem = 0, level = 50, nature = 0, natureName = "Hardy", isShiny = false, abilitySlot = 0, isEgg = false,
        friendship = friendship, experience = 1L,
        hpIv = 31, attackIv = 31, defenseIv = 31, speedIv = 31, spAttackIv = 31, spDefenseIv = 31,
        hpEv = 0, attackEv = 0, defenseEv = 0, speedEv = 0, spAttackEv = 0, spDefenseEv = 0,
        moves = moves.toIntArray(), pp = pp.toIntArray(), currentHp = 100, maxHp = 100, attack = 100, defense = 100,
        speed = 100, spAttack = 100, spDefense = 100, statusCondition = 0L, ivsEvsKnown = known)

    private val root: File
        get() = generateSequence(File(checkNotNull(System.getProperty("user.dir")))) { it.parentFile }
            .first { File(it, "ci.sh").isFile }

    private fun engine(request: DamageCalculationRequest): DamageCalculationResponse {
        val p = ProcessBuilder("node", File(root, "tools/calc-bundler/run_production_request.js").path,
            File(root, "app/src/main/assets/calc_bundle.js").path).redirectErrorStream(true).start()
        p.outputStream.bufferedWriter().use { it.write(buildCalcRequestJson(request)) }
        val text = p.inputStream.bufferedReader().readText()
        assertEquals(text, 0, p.waitFor())
        return parseCalcResponseJson(request, text)
    }

    /** Lv50, no STAB or crit, equal offence and defence: floor(floor(22 * power / 50) + 2) then the roll. */
    private fun range(power: Int, effectiveness: Double = 1.0): Pair<Int, Int> {
        val base = 22 * power / 50 + 2
        fun roll(r: Int) = ((effectiveness * 4096).toInt() * (base * r / 100) + 2047) / 4096
        return roll(85) to roll(100)
    }

    private fun assertShown(range: Pair<Int, Int>, shown: BattleHnsDamagePresentation) {
        assertEquals("${shown.unavailableReason} ${shown.limitations}", DamageConfidence.ESTIMATE, shown.confidence)
        assertEquals(range, shown.minDamage to shown.maxDamage)
    }

    private fun assertRefused(result: Pair<BattleHnsDamagePresentation, DamageCalculationRequest?>) {
        assertNull(result.second)
        assertEquals(DamageConfidence.UNAVAILABLE, result.first.confidence)
        assertTrue(CalcLimitation.HNS_MOVE_MECHANICS_NOT_MODELLED in result.first.limitations)
    }

    private fun assertNoType(shown: BattleHnsDamagePresentation) {
        assertNull(shown.moveType)
        assertNull(shown.effectiveness)
        assertEquals(DataConfidence.UNAVAILABLE, shown.effectivenessConfidence)
    }

    private fun present(
        moveId: Int, user: ParsedPokemon, live: (HnsBattlerRuntimeState) -> HnsBattlerRuntimeState = { it }
    ): Pair<BattleHnsDamagePresentation, DamageCalculationRequest?> {
        var sent: DamageCalculationRequest? = null
        val shown = BattleHnsDamagePresenter.build(
            moveInfo = checkNotNull(HeartAndSoul205DataPack.getMove(moveId)), defender = mon(16),
            profile = Baseline.profile, runtimeTrust = Baseline.trust,
            context = liveContext(user, live),
            calculator = BattleDamageCalculator { request ->
                sent = request
                engine(request)
            },
            attackerStages = StatStages(), defenderStages = StatStages())
        return shown to sent
    }

    private fun liveContext(
        user: ParsedPokemon, live: (HnsBattlerRuntimeState) -> HnsBattlerRuntimeState = { it }
    ): BattleHnsCalculationContext {
        fun observation(attacker: Boolean) = Baseline.observation(
            if (attacker) Baseline.Participant.ATTACKER else Baseline.Participant.DEFENDER, 0,
            if (attacker) 152 else 16, if (attacker) "Chikorita" else "Pidgey",
            if (attacker) listOf("Grass") else listOf("Normal", "Flying"), 15, 0, "Insomnia",
            Hns205ItemCatalogue.get(0), 2).let { o -> o.copy(state = o.state.copy(
                rawAttack = 100, rawDefense = 100, rawSpAttack = 100, rawSpDefense = 100, rawSpeed = 100)
                .let { if (attacker) live(it) else it }) }
        return BattleHnsCalculationContext(
            playerParty = listOf(user), activePlayerSlot = 0, activeEnemySlot = 0,
            challengeSettings = Baseline.challengeSettings, playerBattlerState = observation(true),
            enemyBattlerState = observation(false), activeBattle = true)
    }

    @Test
    fun `Return uses the live battler's friendship and never the party record's`() {
        val party = mon(152, listOf(216, 0, 0, 0), friendship = 255)
        val (shown, sent) = present(216, party) { it.copy(friendship = 70) }
        assertEquals(shown.limitations.toString(), 28, sent?.moveOverride?.basePower)
        assertShown(range(28), shown)
        assertRefused(present(216, party))
    }

    @Test
    fun `Trump Card uses the live slot's PP and never the party record's`() {
        val party = mon(152, listOf(33, 376, 0, 0), listOf(35, 1, 0, 0))
        val (shown, sent) = present(376, party) { it.copy(moves = listOf(33, 376, 0, 0), pp = listOf(35, 2, 0, 0)) }
        assertEquals(80, sent?.moveOverride?.basePower)
        assertShown(range(80), shown)
        assertRefused(present(376, party) { it.copy(moves = listOf(376, 376, 0, 0), pp = listOf(5, 2, 0, 0)) })
        assertRefused(present(376, party) { it.copy(moves = listOf(33, 0, 0, 0), pp = listOf(35, 2, 0, 0)) })
        assertRefused(present(376, party))
    }

    @Test
    fun `Hidden Power follows the IV record and the cache key notices when it becomes incomplete`() {
        val complete = mon(152, listOf(237, 0, 0, 0))
        val incomplete = mon(152, listOf(237, 0, 0, 0), known = false)
        val (shown, sent) = present(237, complete)
        assertEquals("Dark", sent?.moveOverride?.type)
        assertShown(range(60), shown)
        assertEquals(PokemonType.DARK, shown.moveType)
        assertEquals(DataConfidence.VERIFIED, shown.effectivenessConfidence)
        val refused = present(237, incomplete)
        assertRefused(refused)
        assertNoType(refused.first)
        // Another Pokemon's IV record proves nothing about this battler.
        present(237, mon(152, listOf(237, 0, 0, 0)).copy(pid = 256L)).let { assertRefused(it); assertNoType(it.first) }
        // Every other field is identical, so only ivsEvsKnown can invalidate the cached result.
        assertNotEquals(BattlePokemonPresentationKey.from(complete), BattlePokemonPresentationKey.from(incomplete))
        assertEquals(BattlePokemonPresentationKey.from(complete),
            BattlePokemonPresentationKey.from(mon(152, listOf(237, 0, 0, 0))))
    }

    @Test
    fun `changing only the party PID never reuses a cached Hidden Power presentation`() {
        // Battle Console and Glance HUD both reuse a presentation exactly while this key is equal.
        val cache = mutableMapOf<BattleMovePresentationCacheKey, BattleHnsDamagePresentation>()
        var calculated = 0
        fun cached(user: ParsedPokemon) = cache.getOrPut(BattleMovePresentationCacheKey.from(
            user, mon(16), Baseline.profile, Baseline.trust, StatStages(), StatStages(), liveContext(user))) {
            calculated++
            present(237, user).first
        }
        val owner = mon(152, listOf(237, 0, 0, 0))
        assertShown(range(60), cached(owner))
        assertShown(range(60), cached(owner.copy()))
        assertEquals("an unchanged record is served from the cache", 1, calculated)

        val other = cached(owner.copy(pid = 256L))
        assertEquals(2, calculated)
        assertEquals(DamageConfidence.UNAVAILABLE, other.confidence)
        assertEquals(0 to 0, other.minDamage to other.maxDamage)
        assertNoType(other)
        // Only the high word differs.
        assertNoType(cached(owner.copy(pid = 0x100FFL)))
        assertEquals(3, calculated)
    }

    @Test
    fun `a refused dynamic-type move claims no type or effectiveness`() {
        // Clear weather: the Normal type is proven, so it is shown with its effectiveness.
        val clear = present(311, mon(152, listOf(311, 0, 0, 0))).first
        assertEquals(DamageConfidence.ESTIMATE, clear.confidence)
        assertEquals(PokemonType.NORMAL, clear.moveType)
        assertEquals(DataConfidence.VERIFIED, clear.effectivenessConfidence)
        val unread = present(311, mon(152, listOf(311, 0, 0, 0))) { it.copy(weatherReadable = false) }
        assertNull(unread.second)
        assertNoType(unread.first)
        // Natural Gift with an unread item.
        val unknown = present(363, mon(152, listOf(363, 0, 0, 0))) { it.copy(itemId = null) }
        assertNull(unknown.second)
        assertNoType(unknown.first)
        // A fixed type stays known when the same kind of refusal hides only the damage.
        val fixed = present(216, mon(152, listOf(216, 0, 0, 0))).first
        assertEquals(DamageConfidence.UNAVAILABLE, fixed.confidence)
        assertEquals(PokemonType.NORMAL, fixed.moveType)
        assertEquals(DataConfidence.VERIFIED, fixed.effectivenessConfidence)
    }

    @Test
    fun `scope caveats reach the Battle tab even when the engine omits them`() {
        val (shown, sent) = present(248, mon(152, listOf(248, 0, 0, 0)))
        assertNotNull(sent)
        assertShown(range(120), shown)
        assertEquals(HnsPostBetaMoveAuthority.damageScopeCaveat(248), shown.damageScope)
    }

    // ------------------------------------------------------------------ Wave 6

    @Test
    fun `live counters reach the Battle tab and an unread one refuses`() {
        val rage = present(815, mon(152, listOf(815, 0, 0, 0))) { it.copy(timesGotHit = 2) }
        assertEquals(150, rage.second?.moveOverride?.basePower)
        assertEquals(DamageConfidence.ESTIMATE, rage.first.confidence)
        assertEquals("Ghost cannot touch the Normal/Flying foe", 0 to 0, rage.first.minDamage to rage.first.maxDamage)
        val fury = present(210, mon(152, listOf(210, 0, 0, 0))) { it.copy(furyCutterCounter = 1) }
        assertShown(range(80, 0.5), fury.first)
        assertShown(range(140), present(514, mon(152, listOf(514, 0, 0, 0))) { it.copy(retaliateTimer = 1) }.first)
        for ((id, unread) in mapOf<Int, (HnsBattlerRuntimeState) -> HnsBattlerRuntimeState>(
            815 to { it.copy(timesGotHit = null) }, 210 to { it.copy(furyCutterCounter = null) },
            255 to { it.copy(stockpileCounter = null) }, 497 to { it.copy(echoedVoiceCounter = null) },
            514 to { it.copy(retaliateTimer = null) }, 661 to { it.copy(stompingTantrumTimer = null) }))
            assertRefused(present(id, mon(152, listOf(id, 0, 0, 0)), unread))
    }

    @Test
    fun `a move that fails in the observed state shows an exact zero and why`() {
        for ((id, reason) in mapOf(255 to "Fails: the user has no Stockpile.", 363 to "Fails: the user holds no item.",
            374 to "Fails: the user holds no item.", 737 to "Fails: the target holds no item.")) {
            val (shown, sent) = present(id, mon(152, listOf(id, 0, 0, 0)))
            assertNotNull("$id", sent)
            assertShown(0 to 0, shown)
            assertEquals(reason, shown.damageScope)
        }
    }

    @Test
    fun `random-power and growing moves explain themselves on the Battle tab`() {
        val present = present(217, mon(152, listOf(217, 0, 0, 0))).first
        assertShown(range(40).first to range(120).second, present)
        assertEquals(HnsPostBetaMoveAuthority.damageScopeCaveat(217), present.damageScope)
        val kick = present(167, mon(152, listOf(167, 0, 0, 0))).first
        val sequence = checkNotNull(kick.repeatedStrike)
        assertEquals(listOf(1, 2, 3), sequence.nominalCounts)
        assertTrue(sequence.presentation, "Strike 2: " in sequence.presentation && "Strike 3: " in sequence.presentation)
    }
}
