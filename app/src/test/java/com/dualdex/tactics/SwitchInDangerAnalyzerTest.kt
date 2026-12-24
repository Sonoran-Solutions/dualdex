package com.dualdex.tactics

import com.dualdex.battle.BattleDamageCalculator
import com.dualdex.battle.StatStages
import com.dualdex.pokemon.Gen3VanillaDataPack
import com.dualdex.pokemon.MoveInfo
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.pokemon.PokemonType
import com.dualdex.romhack.ProfileMatchMethod
import com.dualdex.romhack.RomHackProfile
import com.dualdex.romhack.RuntimeRomTrust
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SwitchInDangerAnalyzerTest {

    private val pack = Gen3VanillaDataPack
    private val surf = pack.getMove(SURF)!!
    private val active = mon(PIKACHU)

    /** Blastoise: pure Water. */
    private fun waterFoe(vararg moves: Int, hp: Int = 150, speed: Int? = null) = KnownFoe(
        species = pack.getSpecies(BLASTOISE)!!, types = listOf(PokemonType.WATER), level = 50, currentHp = hp,
        revealedMoves = moves.map { pack.getMove(it)!! }, speed = speed, stages = StatStages()
    )

    /** Fixed damage per bench slot; everything the player throws back uses [back]. */
    private fun fixed(vararg taken: Pair<Int, Int>, back: SwitchInHit? = SwitchInHit(0, 0)) = object : SwitchInDamageEvaluator {
        override fun foeHitsBench(benchSlot: Int, move: MoveInfo) = taken.toMap()[benchSlot]?.let { SwitchInHit(it * 85 / 100, it) }
        override fun benchHitsFoe(benchSlot: Int, move: MoveInfo) = back
    }

    private fun analyze(
        bench: List<ParsedPokemon>, foe: KnownFoe, hazards: SwitchInHazards = SwitchInHazards(), evaluator: SwitchInDamageEvaluator? = null
    ) = SwitchInDangerAnalyzer.analyze(listOf(active) + bench, 0, foe, gen3Rules, hazards, evaluator)

    private fun tierFor(damage: Int, currentHp: Int, species: Int = VENUSAUR): SwitchInTier? =
        analyze(listOf(mon(species, currentHp = currentHp)), waterFoe(SURF), evaluator = fixed(1 to damage)).assessments.single().tier

    @Test
    fun `tiers split exactly at 30 50 and 100 percent`() {
        // Venusaur resists Water.
        assertEquals(SwitchInTier.SAFE_WALL, tierFor(59, 200))
        assertEquals(SwitchInTier.PIVOT_OK, tierFor(60, 200))
        assertEquals(SwitchInTier.PIVOT_OK, tierFor(99, 200))
        assertEquals(SwitchInTier.RISKY_2HKO, tierFor(100, 200))
        assertEquals(SwitchInTier.RISKY_2HKO, tierFor(199, 200))
        assertEquals(SwitchInTier.DANGER_OHKO, tierFor(200, 200))
    }

    @Test
    fun `a chipped resist is judged on current HP`() {
        // 45% of max HP is a pivot at full health and lethal at 40%.
        assertEquals(SwitchInTier.PIVOT_OK, tierFor(90, 200))
        assertEquals(SwitchInTier.DANGER_OHKO, tierFor(90, 80))
        assertEquals(SwitchInTier.SAFE_WALL, tierFor(50, 200))
        assertEquals(SwitchInTier.RISKY_2HKO, tierFor(50, 80))
    }

    @Test
    fun `a light neutral hit is a pivot rather than a wall`() {
        assertEquals(SwitchInTier.PIVOT_OK, tierFor(20, 200, species = SNORLAX))
    }

    @Test
    fun `active fainted egg and empty slots are excluded and results are ranked`() {
        val bench = listOf(
            mon(VENUSAUR, currentHp = 0), mon(VENUSAUR, isEgg = true), mon(0, isEmpty = true),
            mon(CHARIZARD), mon(VENUSAUR)
        )
        val report = analyze(bench, waterFoe(SURF), evaluator = fixed(4 to 220, 5 to 20))
        assertEquals(listOf(5, 4), report.assessments.map { it.slot })
        assertEquals(listOf(SwitchInTier.SAFE_WALL, SwitchInTier.DANGER_OHKO), report.assessments.map { it.tier })
    }

    @Test
    fun `no revealed moves uses a labelled STAB baseline`() {
        val report = analyze(listOf(mon(VENUSAUR), mon(CHARIZARD)), waterFoe())
        assertEquals("STAB estimate · no foe moves revealed", report.basis)
        assertTrue(report.assessments.all { it.worstThreat == "Water STAB" && !it.usedCalculator })
        // Same stats, 0.5x against 2x.
        assertTrue(report.assessments[0].worstPercentOfCurrentHp!! < report.assessments[1].worstPercentOfCurrentHp!!)
        assertEquals("Mon$VENUSAUR", report.assessments[0].name)
    }

    @Test
    fun `heuristic follows the standard damage formula`() {
        // Blastoise SpA 85: (2*85+31)*50/100+5 = 105. ((22*95*105/100)/50+2)*1.5*2 = 137.67 -> 137 of 200.
        val report = analyze(listOf(mon(CHARIZARD)), waterFoe(SURF))
        assertEquals(68, report.assessments.single().worstPercentOfCurrentHp)
        assertEquals(SwitchInTier.RISKY_2HKO, report.assessments.single().tier)
        assertEquals("1 foe move revealed · others unknown", report.basis)
    }

    @Test
    fun `status only reveals keep the STAB estimate`() {
        val report = analyze(listOf(mon(VENUSAUR)), waterFoe(TOXIC))
        assertEquals(SwitchInDangerAnalyzer.NO_ATTACKS_BASIS, report.basis)
        assertEquals("Water STAB", report.assessments.single().worstThreat)
    }

    @Test
    fun `an unseen STAB weakness blocks the wall label until the moveset is known`() {
        // Charizard resists Vine Whip but is weak to the foe's own Water typing.
        val hit = fixed(1 to 10)
        assertEquals(SwitchInTier.PIVOT_OK, analyze(listOf(mon(CHARIZARD)), waterFoe(VINE_WHIP), evaluator = hit).assessments.single().tier)
        val complete = waterFoe(VINE_WHIP, RAZOR_LEAF, TOXIC, TAIL_WHIP)
        assertEquals(SwitchInTier.SAFE_WALL, analyze(listOf(mon(CHARIZARD)), complete, evaluator = hit).assessments.single().tier)
    }

    @Test
    fun `damage that cannot be modelled abstains unless a known hit is already dangerous`() {
        val unclear = analyze(listOf(mon(VENUSAUR)), waterFoe(SEISMIC_TOSS)).assessments.single()
        assertNull(unclear.tier)
        assertNull(unclear.worstPercentOfCurrentHp)
        assertEquals("Damage unknown: Seismic Toss", unclear.note)
        val deadly = analyze(listOf(mon(CHARIZARD, currentHp = 40)), waterFoe(SEISMIC_TOSS, SURF)).assessments.single()
        assertEquals(SwitchInTier.DANGER_OHKO, deadly.tier)
        // Type immunity still applies to fixed damage.
        assertEquals(SwitchInTier.SAFE_WALL, analyze(listOf(mon(GENGAR)), waterFoe(SEISMIC_TOSS)).assessments.single().tier)
    }

    @Test
    fun `entry hazards count against current HP and spare airborne Pokemon`() {
        val spikes = SwitchInHazards(spikesLayers = 3)
        val report = analyze(listOf(mon(VENUSAUR), mon(CHARIZARD)), waterFoe(SURF), spikes, fixed(1 to 50, 2 to 50))
        assertEquals(50, report.assessments.single { it.slot == 1 }.worstPercentOfCurrentHp) // 50 + 200/4
        assertEquals(25, report.assessments.single { it.slot == 2 }.worstPercentOfCurrentHp)
        val fainting = analyze(listOf(mon(VENUSAUR, currentHp = 50)), waterFoe(SURF), spikes, fixed(1 to 0)).assessments.single()
        assertEquals(SwitchInTier.DANGER_OHKO, fainting.tier)
        assertEquals("Faints to entry hazards", fainting.note)
    }

    @Test
    fun `revenge badge needs known speed and a guaranteed KO range`() {
        fun badge(foeSpeed: Int?, low: Int, speed: Int = 120, status: Long = 0L, pp: Int = 10) = analyze(
            listOf(mon(VENUSAUR, moves = listOf(RAZOR_LEAF), pp = listOf(pp), speed = speed, statusCondition = status)),
            waterFoe(SURF, speed = foeSpeed), evaluator = fixed(1 to 50, back = SwitchInHit(low, low + 20))
        ).assessments.single().revengeKo?.hits

        assertEquals(1, badge(100, 150))
        assertEquals(2, badge(100, 75))
        assertNull(badge(100, 74))
        assertNull("unknown speed", badge(null, 150))
        assertNull("speed tie", badge(120, 150))
        assertNull("paralyzed", badge(100, 150, status = 1L shl 6))
        assertNull("no PP", badge(100, 150, pp = 0))
    }

    // ---- Spoiler safety -----------------------------------------------------------------------

    private val hash = "a".repeat(64)
    private val profile = RomHackProfile.DEFAULT_FIRERED.copy(
        sha256Hashes = listOf(hash), isVerified = true, memoryLayoutVerified = true
    )
    private val trust = RuntimeRomTrust(
        matchMethod = ProfileMatchMethod.EXACT_SHA256, detectedSha256 = hash, activeRomSha256 = hash,
        profileVerified = true, memoryLayoutVerified = true, profileSha256Hashes = listOf(hash)
    )

    private fun input(foe: ParsedPokemon, revealed: Set<Int> = emptySet()) = SwitchInDangerInput(
        party = listOf(active, mon(VENUSAUR, moves = listOf(RAZOR_LEAF)), mon(CHARIZARD)), activeSlot = 0, foe = foe,
        revealedMoveIds = revealed, foeStages = StatStages(), profile = profile, pack = pack, trust = trust, challengeSettings = null
    )

    private val refusingCalculator = BattleDamageCalculator { throw AssertionError("unauthorized calculation") }

    @Test
    fun `hidden moves item ability and IVs never change the report`() {
        val presenter = SwitchInDangerPresenter(refusingCalculator)
        val plain = mon(BLASTOISE, moves = listOf(SURF), iv = 0)
        val stacked = mon(BLASTOISE, moves = listOf(SURF, ICE_BEAM, EARTHQUAKE, TOXIC), iv = 31, heldItem = 186,
            abilitySlot = 1, attack = 300, spAttack = 300, pid = 77)
        for (revealed in listOf(emptySet(), setOf(SURF))) {
            val report = presenter.evaluate(input(plain, revealed))
            assertNotNull(report)
            assertEquals(report, presenter.evaluate(input(stacked, revealed)))
            assertFalse(report.toString().contains("Ice Beam") || report.toString().contains("Earthquake"))
        }
    }

    @Test
    fun `live report falls back to the labelled estimate when the calculator is not authorized`() {
        val report = SwitchInDangerPresenter(refusingCalculator).evaluate(input(mon(BLASTOISE, moves = listOf(SURF)), setOf(SURF)))!!
        assertEquals(2, report.assessments.size)
        assertTrue(report.assessments.none { it.usedCalculator })
        assertTrue(report.assumptions.startsWith("Assumes"))
    }

    @Test
    fun `presenter evaluates each distinct input once and drops stale reports`() {
        val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
        val presenter = SwitchInDangerPresenter(refusingCalculator, Dispatchers.Unconfined)
        val results = AtomicInteger()
        repeat(3) { presenter.request(scope, input(mon(BLASTOISE))) { results.incrementAndGet() } }
        assertEquals(1, results.get())
        assertEquals(SwitchInDangerAnalyzer.NO_MOVES_BASIS, presenter.report!!.basis)
        presenter.request(scope, input(mon(BLASTOISE), setOf(SURF))) { results.incrementAndGet() }
        assertEquals(2, results.get())
        presenter.request(scope, input(mon(9999))) {}
        assertNull(presenter.report)
        presenter.cancel()
        assertNull(presenter.report)
    }

    @Test
    fun `a foe move is revealed only by a PP drop in the same battle`() {
        val tracker = RevealedFoeMoveTracker()
        fun foe(vararg pp: Int, pid: Long = 1) = mon(BLASTOISE, moves = listOf(SURF, ICE_BEAM), pp = pp.toList(), pid = pid)
        tracker.observe(1, listOf(foe(15, 10)))
        assertEquals(emptySet<Int>(), tracker.revealedMoves(0))
        tracker.observe(1, listOf(foe(14, 10)))
        assertEquals(setOf(SURF), tracker.revealedMoves(0))
        tracker.observe(1, listOf(foe(15, 10))) // PP restored: still seen
        assertEquals(setOf(SURF), tracker.revealedMoves(0))
        assertEquals(emptySet<Int>(), tracker.revealedMoves(1))
        tracker.observe(1, listOf(foe(5, 5, pid = 2))) // different Pokémon in the slot
        assertEquals(emptySet<Int>(), tracker.revealedMoves(0))
        tracker.observe(1, listOf(foe(4, 5, pid = 2)))
        tracker.observe(2, listOf(foe(3, 5, pid = 2))) // a new battle starts hidden again
        assertEquals(emptySet<Int>(), tracker.revealedMoves(0))
    }

    @Test
    fun `surf fixture is the Gen 3 move`() = assertEquals(95, surf.power)

    private companion object {
        const val VENUSAUR = 3
        const val CHARIZARD = 6
        const val BLASTOISE = 9
        const val PIKACHU = 25
        const val GENGAR = 94
        const val SNORLAX = 143
        const val VINE_WHIP = 22
        const val TAIL_WHIP = 39
        const val SURF = 57
        const val ICE_BEAM = 58
        const val SEISMIC_TOSS = 69
        const val RAZOR_LEAF = 75
        const val EARTHQUAKE = 89
        const val TOXIC = 92
    }
}
