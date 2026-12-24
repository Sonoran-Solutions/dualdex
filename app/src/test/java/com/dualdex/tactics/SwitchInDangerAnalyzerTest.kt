package com.dualdex.tactics

import com.dualdex.battle.BattleDamageCalculator
import com.dualdex.battle.StatStages
import com.dualdex.pokemon.Gen3VanillaDataPack
import com.dualdex.pokemon.ModernDataPack
import com.dualdex.pokemon.MoveInfo
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.pokemon.PokemonType
import com.dualdex.pokemon.hns.HeartAndSoul205DataPack
import com.dualdex.pokemon.hns.HnsChallengeSettingsSnapshot
import com.dualdex.pokemon.unbound.UnboundDataPack
import com.dualdex.romhack.ProfileMatchMethod
import com.dualdex.romhack.RomHackProfile
import com.dualdex.romhack.RuntimeRomTrust
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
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
        // The listed type is not trusted for an unmodelled move, not even for an immunity.
        assertNull(analyze(listOf(mon(GENGAR)), waterFoe(SEISMIC_TOSS)).assessments.single().tier)
    }

    @Test
    fun `Hidden Power is never walled through its listed Normal type`() {
        val gengar = analyze(listOf(mon(GENGAR)), waterFoe(HIDDEN_POWER)).assessments.single()
        assertNull(gengar.tier)
        assertEquals("Damage unknown: Hidden Power", gengar.note)
        // Nor may a calculator answer for it: the type would come from assumed IVs.
        assertNull(analyze(listOf(mon(GENGAR)), waterFoe(HIDDEN_POWER), evaluator = fixed(1 to 1)).assessments.single().tier)
    }

    @Test
    fun `variable and special moves stay unclear while ordinary ones are modelled`() {
        for (name in listOf("Weather Ball", "Return", "Low Kick", "Magnitude", "Super Fang", "Counter", "Fissure", "Facade",
            "Fury Swipes", "Triple Kick", "Beat Up", "Rollout", "Explosion")) {
            assertFalse(name, TacticsMoveTraits.isBounded(pack.getMoveByName(name)!!, pack))
        }
        val hns = HeartAndSoul205DataPack
        for (name in listOf("Foul Play", "Body Press", "Psyshock", "Gyro Ball", "Stored Power", "Tera Blast", "Acrobatics", "Bullet Seed")) {
            assertFalse(name, TacticsMoveTraits.isBounded(hns.getMoveByName(name)!!, hns))
        }
        for (name in listOf("Surf", "Earthquake", "Thunder Punch", "Double Kick", "Flare Blitz", "Giga Drain", "Surging Strikes")) {
            assertTrue(name, TacticsMoveTraits.isBounded(hns.getMoveByName(name)!!, hns))
        }
    }

    @Test
    fun `fixed multi-hit moves count every hit`() {
        // Blastoise Atk 83: (2*83+31)*50/100+5 = 103. (22*30*103/100)/50+2 = 15.596, x2 against Normal = 31 per hit.
        val twoHits = analyze(listOf(mon(SNORLAX)), waterFoe(DOUBLE_KICK)).assessments.single()
        assertEquals(62 * 100 / 200, twoHits.worstPercentOfCurrentHp)
    }

    @Test
    fun `an incoming hit that cannot be repeated is never doubled into a 2HKO`() {
        fun assess(damage: Int, vararg moves: Int) =
            analyze(listOf(mon(SNORLAX)), waterFoe(*moves), evaluator = fixed(1 to damage)).assessments.single()
        val fakeOut = assess(120, FAKE_OUT)
        assertNull(fakeOut.tier)
        assertEquals(60, fakeOut.worstPercentOfCurrentHp)
        assertEquals("Fake Out counted for one hit only; follow-up unclear", fakeOut.note)
        assertEquals(SwitchInTier.DANGER_OHKO, assess(200, FAKE_OUT).tier)
        assertEquals(SwitchInTier.PIVOT_OK, assess(99, FAKE_OUT).tier)
        // A repeatable move is a known second hit.
        assertEquals(SwitchInTier.RISKY_2HKO, assess(120, FAKE_OUT, SURF).tier)
        assertEquals(SwitchInTier.RISKY_2HKO, assess(120, SURF).tier)
    }

    @Test
    fun `a follow-up adds its own damage to a one-time hit`() {
        fun tier(surfDamage: Int) = analyze(listOf(mon(SNORLAX)), waterFoe(FAKE_OUT, SURF), evaluator = object : SwitchInDamageEvaluator {
            override fun foeHitsBench(benchSlot: Int, move: MoveInfo) = (if (move.id == FAKE_OUT) 120 else surfDamage).let { SwitchInHit(it, it) }
            override fun benchHitsFoe(benchSlot: Int, move: MoveInfo) = null
        }).assessments.single().tier
        assertEquals(SwitchInTier.RISKY_2HKO, tier(80))
        assertNull(tier(79))
    }

    @Test
    fun `an incoming False Swipe never KOs by itself`() {
        fun assess(damage: Int, vararg moves: Int) =
            analyze(listOf(mon(SNORLAX)), waterFoe(*moves), evaluator = fixed(1 to damage)).assessments.single()
        for (damage in listOf(120, 200, 500)) {
            val hit = assess(damage, FALSE_SWIPE)
            assertNull("$damage", hit.tier)
            assertTrue(hit.worstPercentOfCurrentHp!! < 100)
            assertEquals("False Swipe leaves at least 1 HP; follow-up unclear", hit.note)
        }
        val frail = analyze(listOf(mon(SNORLAX, currentHp = 1)), waterFoe(FALSE_SWIPE), evaluator = fixed(1 to 50)).assessments.single()
        assertNotEquals(SwitchInTier.DANGER_OHKO, frail.tier)
        assertNotEquals(SwitchInTier.RISKY_2HKO, frail.tier)
        // Anything lethal after it finishes the job.
        assertEquals(SwitchInTier.RISKY_2HKO, assess(120, FALSE_SWIPE, SURF).tier)
    }

    @Test
    fun `revenge badges respect non-lethal and one-time moves`() {
        fun badge(move: Int, low: Int) = analyze(
            listOf(mon(VENUSAUR, moves = listOf(move), speed = 120)), waterFoe(SURF, speed = 100),
            evaluator = fixed(1 to 50, back = SwitchInHit(low, low + 20))
        ).assessments.single().revengeKo?.hits
        assertNull(badge(FALSE_SWIPE, 500))
        assertNull(badge(FALSE_SWIPE, 100))
        assertEquals(1, badge(FAKE_OUT, 150))
        assertNull(badge(FAKE_OUT, 100))
        assertEquals(2, badge(RAZOR_LEAF, 100))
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
    fun `entry hazards are paid once across a two hit KO`() {
        fun tier(damage: Int) = analyze(listOf(mon(VENUSAUR)), waterFoe(SURF), SwitchInHazards(spikesLayers = 3), fixed(1 to damage))
            .assessments.single().tier
        // 200 HP, 50 from Spikes: 50 + 50 + 50 leaves 50 HP, a 3HKO.
        assertEquals(SwitchInTier.PIVOT_OK, tier(50))
        assertEquals(SwitchInTier.PIVOT_OK, tier(74))
        assertEquals(SwitchInTier.RISKY_2HKO, tier(75))
        assertEquals(SwitchInTier.RISKY_2HKO, tier(149))
        assertEquals(SwitchInTier.DANGER_OHKO, tier(150))
    }

    // ---- H&S rules ----------------------------------------------------------------------------

    private val hns = HeartAndSoul205DataPack

    private fun hnsFoe(species: Int, vararg moves: Int) = hns.getSpecies(species)!!.let {
        KnownFoe(it, listOfNotNull(it.type1, it.type2), 50, 150, moves.map { id -> hns.getMove(id)!! }, stages = StatStages())
    }

    @Test
    fun `H and S guaranteed critical hits double damage`() {
        // Urshifu Atk 130: 150 at level 50. ((22*25*150/100)/50+2)*2*1.5 = 55.5 -> 55 a hit, 165 in all.
        fun tier(hp: Int) = SwitchInDangerAnalyzer.analyze(
            listOf(active, mon(SNORLAX, currentHp = hp, maxHp = hp)), 0,
            hnsFoe(RAPID_STRIKE_URSHIFU, SURGING_STRIKES), hnsRules(null)!!
        ).assessments.single().tier
        assertEquals(SwitchInTier.DANGER_OHKO, tier(150))
        assertEquals(SwitchInTier.DANGER_OHKO, tier(165))
        assertEquals("three critical hits land again next turn", SwitchInTier.RISKY_2HKO, tier(166))
        assertEquals(SwitchInTier.RISKY_2HKO, tier(330))
        assertEquals(SwitchInTier.PIVOT_OK, tier(331))
    }

    @Test
    fun `the critical multiplier follows the ruleset rather than the data generation`() {
        assertEquals(2.0, TacticsMoveTraits.criticalMultiplier(hns), 0.0)
        assertEquals(2.0, TacticsMoveTraits.criticalMultiplier(pack), 0.0)
        assertEquals(1.5, TacticsMoveTraits.criticalMultiplier(ModernDataPack), 0.0)
        assertEquals(1.5, TacticsMoveTraits.criticalMultiplier(UnboundDataPack), 0.0)
    }

    @Test
    fun `an unverified Levitate neither blocks Earthquake nor Spikes`() {
        val gastly = mon(GASTLY)
        val rules = hnsRules(null)!!
        assertEquals("LEVITATE", rules.declaredAbilityOf(gastly))
        fun assess(hazards: SwitchInHazards) =
            SwitchInDangerAnalyzer.analyze(listOf(active, gastly), 0, hnsFoe(BLASTOISE, EARTHQUAKE), rules, hazards)
        val dry = assess(SwitchInHazards()).assessments.single()
        assertEquals("Earthquake", dry.worstThreat)
        assertTrue(dry.worstPercentOfCurrentHp!! > 0)
        assertEquals("LEVITATE not assumed (unverified live)", dry.note)
        val spikes = assess(SwitchInHazards(spikesLayers = 3)).assessments.single()
        assertEquals(dry.worstPercentOfCurrentHp!! + 25, spikes.worstPercentOfCurrentHp)
        assertTrue("abilities are not assumed" in assess(SwitchInHazards()).assumptions)
        // A calculator that applied the ability cannot bring the immunity back either.
        val zero = SwitchInDangerAnalyzer.analyze(listOf(active, gastly), 0, hnsFoe(BLASTOISE, EARTHQUAKE), rules, evaluator = fixed(1 to 0))
        assertEquals(dry.worstPercentOfCurrentHp, zero.assessments.single().worstPercentOfCurrentHp)
    }

    @Test
    fun `H and S option style decides which defense Thunder Punch hits`() {
        // Physically frail, specially bulky: the category decides the danger.
        val bench = mon(SNORLAX, defense = 50, spDefense = 400)
        fun percent(settings: HnsChallengeSettingsSnapshot?) = SwitchInDangerAnalyzer.analyze(
            listOf(active, bench), 0, hnsFoe(ELECTABUZZ, THUNDER_PUNCH), hnsRules(settings)!!
        ).let { it.assessments.single().worstPercentOfCurrentHp!! to it.assumptions }
        val split = percent(HnsChallengeSettingsSnapshot(optionStyle = setting(0)))
        val typeBased = percent(HnsChallengeSettingsSnapshot(optionStyle = setting(1)))
        assertTrue("$split against $typeBased", split.first > 3 * typeBased.first)
        // An unread setting counts the worse side and says so.
        val unread = percent(null)
        assertEquals(split.first, unread.first)
        assertTrue("was not read" in unread.second && "was not read" !in split.second)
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
        assertNull("no PP", badge(100, 75, pp = 0))
        assertEquals("one use is enough for an OHKO", 1, badge(100, 150, pp = 1))
        assertNull("one use cannot hit twice", badge(100, 75, pp = 1))
        assertEquals(2, badge(100, 75, pp = 2))
    }

    @Test
    fun `every hit of a multi-hit move shares one use`() {
        fun badge(low: Int, pp: Int) = analyze(
            listOf(mon(VENUSAUR, moves = listOf(DOUBLE_KICK), pp = listOf(pp), speed = 120)),
            waterFoe(SURF, speed = 100), evaluator = fixed(1 to 50, back = SwitchInHit(low, low + 20))
        ).assessments.single().revengeKo?.hits
        assertEquals(1, badge(150, pp = 1))
        assertNull(badge(75, pp = 1))
        assertEquals(2, badge(75, pp = 2))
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
        party = listOf(active, mon(VENUSAUR, moves = listOf(RAZOR_LEAF)), mon(CHARIZARD)), activeSlot = 0,
        foe = PublicOpponentObservation.of(foe, StatStages(), revealed)!!,
        profile = profile, pack = pack, trust = trust, challengeSettings = null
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
    fun `hidden foe data neither changes the cache key nor triggers a new evaluation`() {
        val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
        val presenter = SwitchInDangerPresenter(refusingCalculator, Dispatchers.Unconfined)
        val results = AtomicInteger()
        val seen = mon(BLASTOISE, moves = listOf(SURF, ICE_BEAM), iv = 0, statusCondition = 2)
        val hiddenChanges = listOf(
            seen.copy(heldItem = 186), seen.copy(abilitySlot = 1), seen.copy(nature = 3, natureName = "Adamant"),
            seen.copy(speedIv = 31, attackIv = 31, defenseIv = 31, speed = 180, attack = 300, defense = 300),
            seen.copy(hpEv = 252, currentHp = 230, maxHp = 230), seen.copy(speedEv = 252),
            seen.copy(moves = intArrayOf(SURF, EARTHQUAKE, TOXIC, 0)), seen.copy(pp = intArrayOf(1, 1, 0, 0)),
            seen.copy(statusCondition = 1), // sleep turns left
            seen.copy(pid = seen.pid + 1), // encodes the nature
            seen.copy(pid = 77, nature = 3, natureName = "Adamant", heldItem = 186, abilitySlot = 1, attackIv = 0, speedEv = 252,
                moves = intArrayOf(SURF, EARTHQUAKE, TOXIC, 0), pp = intArrayOf(1, 1, 0, 0))
        )
        presenter.request(scope, input(seen, setOf(SURF))) { results.incrementAndGet() }
        val report = presenter.report
        for (changed in hiddenChanges) {
            assertEquals(input(seen, setOf(SURF)).foe, input(changed, setOf(SURF)).foe)
            assertEquals(input(seen, setOf(SURF)), input(changed, setOf(SURF)))
            presenter.request(scope, input(changed, setOf(SURF))) { results.incrementAndGet() }
        }
        assertEquals(1, results.get())
        assertSame(report, presenter.report)
        // Visible changes still refresh it.
        for (visible in listOf(seen.copy(currentHp = 100), seen.copy(statusCondition = 1L shl 6), seen.copy(level = 51))) {
            assertNotEquals(input(seen, setOf(SURF)), input(visible, setOf(SURF)))
        }
    }

    @Test
    fun `revenge badges ignore the foe's real Speed`() {
        // Blastoise at level 50: 83 Speed with 0 IVs, 98 with 31. The declared spread is always 98.
        fun badge(foeIv: Int, foeSpeed: Int, benchSpeed: Int, status: Long = 0L): RevengeKo? {
            val foe = mon(BLASTOISE, iv = foeIv, speed = foeSpeed, currentHp = 20, statusCondition = status)
            val live = input(foe).copy(party = listOf(active, mon(VENUSAUR, moves = listOf(RAZOR_LEAF), speed = benchSpeed)))
            return SwitchInDangerPresenter(refusingCalculator).evaluate(live)!!.assessments.single().revengeKo
        }
        for (speed in listOf(90, 98, 99)) assertEquals("bench speed $speed", badge(0, 83, speed), badge(31, 98, speed))
        assertNull(badge(0, 83, 90))
        assertNull("tie with the assumed Speed", badge(0, 83, 98))
        assertEquals(1, badge(31, 98, 99)?.hits)
        assertEquals("visible paralysis counts", 1, badge(31, 98, 90, status = 1L shl 6)?.hits)
    }

    @Test
    fun `an observation needs a conscious foe and rounds HP to the visible bar`() {
        fun steps(current: Int, max: Int) =
            PublicOpponentObservation.of(mon(BLASTOISE, currentHp = current, maxHp = max), null, emptySet())?.hpBarSteps
        assertEquals(48, steps(153, 153))
        assertEquals(1, steps(1, 153))
        assertEquals(24, steps(76, 153))
        assertNull(steps(0, 153))
        // Blastoise HP 79: (2*79+31)*50/100+60 = 154 under the declared spread.
        assertEquals(77, PublicOpponentObservation.of(mon(BLASTOISE, currentHp = 100, maxHp = 200), StatStages(), emptySet())!!
            .knownFoe(gen3Rules)!!.currentHp)
    }

    private fun foe(vararg pp: Int, pid: Long = 1, moves: List<Int> = listOf(SURF, ICE_BEAM)) =
        mon(BLASTOISE, moves = moves, pp = pp.toList(), pid = pid)

    @Test
    fun `a foe move is revealed only by a PP drop in the same battle`() {
        val tracker = RevealedFoeMoveTracker()
        tracker.observe(1, 0, foe(15, 10))
        assertEquals(emptySet<Int>(), tracker.revealedMoves(0))
        tracker.observe(1, 0, foe(14, 10))
        assertEquals(setOf(SURF), tracker.revealedMoves(0))
        tracker.observe(1, 0, foe(15, 10)) // PP restored: still seen
        assertEquals(setOf(SURF), tracker.revealedMoves(0))
        assertEquals(emptySet<Int>(), tracker.revealedMoves(1))
        tracker.observe(1, 0, foe(5, 5, pid = 2)) // different Pokémon in the slot
        assertEquals(emptySet<Int>(), tracker.revealedMoves(0))
        tracker.observe(1, 0, foe(4, 5, pid = 2))
        tracker.observe(2, 0, foe(3, 5, pid = 2)) // a new battle starts hidden again
        assertEquals(emptySet<Int>(), tracker.revealedMoves(0))
    }

    @Test
    fun `changing an unrevealed move keeps earlier reveals and reveals nothing`() {
        val tracker = RevealedFoeMoveTracker()
        tracker.observe(1, 0, foe(15, 10))
        tracker.observe(1, 0, foe(14, 10))
        tracker.observe(1, 0, foe(14, 5, moves = listOf(SURF, EARTHQUAKE))) // new move with fewer PP
        assertEquals(setOf(SURF), tracker.revealedMoves(0))
        tracker.observe(1, 0, foe(14, 4, moves = listOf(SURF, EARTHQUAKE)))
        assertEquals(setOf(SURF, EARTHQUAKE), tracker.revealedMoves(0))
    }

    @Test
    fun `PP lost on the bench is never a reveal`() {
        val tracker = RevealedFoeMoveTracker()
        val lead = foe(15, 10)
        tracker.observe(1, 0, lead)
        tracker.observe(1, 0, foe(14, 10))
        tracker.observe(1, 1, foe(15, 10, pid = 2)) // slot 0 is benched and loses Ice Beam PP meanwhile
        tracker.observe(1, 0, foe(14, 3))
        assertEquals(setOf(SURF), tracker.revealedMoves(0))
        assertEquals(emptySet<Int>(), tracker.revealedMoves(1))
        // The same holds while no single active foe is resolved.
        tracker.observe(1, null, null)
        tracker.observe(1, 0, foe(14, 1))
        assertEquals(setOf(SURF), tracker.revealedMoves(0))
        tracker.observe(1, 0, foe(14, 0))
        assertEquals(setOf(SURF, ICE_BEAM), tracker.revealedMoves(0))
    }

    @Test
    fun `PP lost while the Battle view was detached is never a reveal`() {
        val tracker = RevealedFoeMoveTracker()
        tracker.observe(1, 0, foe(15, 10))
        tracker.observe(1, 0, foe(14, 10))
        tracker.invalidateActiveBaseline() // detached: the foe leaves, loses Ice Beam PP, and returns unseen
        tracker.observe(1, 0, foe(14, 9))
        assertEquals("earlier reveals stay", setOf(SURF), tracker.revealedMoves(0))
        tracker.observe(1, 0, foe(14, 9))
        assertEquals(setOf(SURF), tracker.revealedMoves(0))
        tracker.observe(1, 0, foe(14, 8)) // a drop seen after reattaching counts again
        assertEquals(setOf(SURF, ICE_BEAM), tracker.revealedMoves(0))
    }

    @Test
    fun `surf fixture is the Gen 3 move`() = assertEquals(95, surf.power)

    private companion object {
        const val VENUSAUR = 3
        const val CHARIZARD = 6
        const val BLASTOISE = 9
        const val PIKACHU = 25
        const val GASTLY = 92
        const val ELECTABUZZ = 125
        const val GENGAR = 94
        const val SNORLAX = 143
        const val RAPID_STRIKE_URSHIFU = 1230
        const val THUNDER_PUNCH = 9
        const val VINE_WHIP = 22
        const val DOUBLE_KICK = 24
        const val TAIL_WHIP = 39
        const val SURF = 57
        const val ICE_BEAM = 58
        const val SEISMIC_TOSS = 69
        const val RAZOR_LEAF = 75
        const val EARTHQUAKE = 89
        const val TOXIC = 92
        const val FALSE_SWIPE = 206
        const val HIDDEN_POWER = 237
        const val FAKE_OUT = 252
        const val SURGING_STRIKES = 746
    }
}
