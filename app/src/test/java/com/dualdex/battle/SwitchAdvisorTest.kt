package com.dualdex.battle

import com.dualdex.calculator.CalcMoveInput
import com.dualdex.calculator.CalcPokemonInput
import com.dualdex.calculator.CalcSupport
import com.dualdex.calculator.DamageCalculationRequest
import com.dualdex.calculator.DamageCalculationResponse
import com.dualdex.calculator.StatBlock
import com.dualdex.pokemon.Gen3VanillaDataPack
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.romhack.ProfileMatchMethod
import com.dualdex.romhack.RomHackProfile
import com.dualdex.romhack.RuntimeRomTrust
import com.dualdex.romhack.SpeciesOverride
import com.dualdex.tactics.runShippedBundle
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext

class SwitchAdvisorTest {

    private val exactHash = "a".repeat(64)
    private val verifiedFireRed: RomHackProfile = RomHackProfile.DEFAULT_FIRERED.copy(
        sha256Hashes = listOf(exactHash),
        isVerified = true,
        memoryLayoutVerified = true
    )
    private val exactTrust: RuntimeRomTrust = RuntimeRomTrust(
        matchMethod = ProfileMatchMethod.EXACT_SHA256,
        detectedSha256 = exactHash,
        activeRomSha256 = exactHash,
        profileVerified = true,
        memoryLayoutVerified = true,
        profileSha256Hashes = listOf(exactHash)
    )

    private fun mon(
        species: Int,
        nickname: String,
        moves: IntArray = intArrayOf(33, 0, 0, 0), // Tackle
        pp: IntArray = intArrayOf(35, 0, 0, 0),
        currentHp: Int = 150,
        maxHp: Int = 150,
        attack: Int = 100,
        defense: Int = 100,
        spAttack: Int = 100,
        spDefense: Int = 100,
        speed: Int = 100,
        isEgg: Boolean = false,
        isValid: Boolean = true,
        isEmpty: Boolean = false,
        statusCondition: Long = 0L
    ): ParsedPokemon = ParsedPokemon(
        isValid = isValid,
        isEmpty = isEmpty,
        pid = species.toLong() * 1000L + currentHp,
        tid = 1000,
        sid = 2000,
        nickname = nickname,
        otName = "Red",
        species = species,
        heldItem = 0,
        level = 50,
        nature = 0,
        natureName = "Hardy",
        isShiny = false,
        abilitySlot = 0,
        isEgg = isEgg,
        friendship = 255,
        experience = 100000L,
        hpIv = 31, attackIv = 31, defenseIv = 31, speedIv = 31, spAttackIv = 31, spDefenseIv = 31,
        hpEv = 0, attackEv = 0, defenseEv = 0, speedEv = 0, spAttackEv = 0, spDefenseEv = 0,
        moves = moves,
        pp = pp,
        currentHp = currentHp,
        maxHp = maxHp,
        attack = attack,
        defense = defense,
        speed = speed,
        spAttack = spAttack,
        spDefense = spDefense,
        statusCondition = statusCondition
    )

    @Test
    fun `excludes active slot eggs fainted and invalid members`() {
        val active = mon(species = 25, nickname = "Pikachu", moves = intArrayOf(85, 0, 0, 0), pp = intArrayOf(15, 0, 0, 0))
        val egg = mon(species = 1, nickname = "Egg", isEgg = true)
        val fainted = mon(species = 9, nickname = "Blastoise", currentHp = 0, maxHp = 160, moves = intArrayOf(57, 0, 0, 0), pp = intArrayOf(15, 0, 0, 0))
        val healthy = mon(species = 134, nickname = "Vaporeon", moves = intArrayOf(57, 0, 0, 0), pp = intArrayOf(15, 0, 0, 0))
        val emptySlot = mon(species = 0, nickname = "", isEmpty = true, isValid = false)
        val opponent = mon(species = 6, nickname = "Charizard", moves = intArrayOf(53, 0, 0, 0), pp = intArrayOf(15, 0, 0, 0))

        val ranked = SwitchAdvisor.rankSwitches(
            playerParty = listOf(active, egg, fainted, healthy, emptySlot),
            activePlayerSlot = 0,
            opponent = opponent,
            profile = verifiedFireRed,
            dataPack = Gen3VanillaDataPack,
            runtimeTrust = exactTrust
        ) { attacker, defender, moveId ->
            when {
                attacker.species == 134 && moveId == 57 ->
                    SwitchDamageEstimate(140, 165, defender.maxHp, CalcSupport.VERIFIED)
                attacker.species == 6 && defender.species == 134 && moveId == 53 ->
                    SwitchDamageEstimate(30, 36, defender.maxHp, CalcSupport.VERIFIED)
                else -> null
            }
        }

        assertEquals(1, ranked.size)
        assertEquals(3, ranked.single().slot)
        assertEquals("Vaporeon", ranked.single().displayName)
    }

    @Test
    fun `an opponent with nothing revealed cannot influence the ranking through its moves`() {
        val active = mon(species = 25, nickname = "Pikachu")
        val bench = mon(species = 6, nickname = "Charizard", moves = intArrayOf(53, 0, 0, 0), pp = intArrayOf(15, 0, 0, 0))
        val asked = mutableListOf<Int>()
        val presenter = SwitchAdvisorPresenter(evaluatorOverride = {
            { attacker, defender, moveId ->
                if (attacker.species == 9) asked += moveId
                SwitchDamageEstimate(150, 170, defender.maxHp, CalcSupport.VERIFIED)
            }
        })
        fun rank(foe: ParsedPokemon, intel: FoeIntel?) = presenter.evaluateSync(SwitchAdvisorInput(
            playerParty = listOf(active, bench), activePlayerSlot = 0,
            opponent = SwitchAdvisor.spoilerSafeOpponent(foe, intel), activeEnemySlot = 0,
            profile = verifiedFireRed, dataPack = Gen3VanillaDataPack, runtimeTrust = exactTrust
        ))
        val surf = mon(species = 9, nickname = "", moves = intArrayOf(33, 57, 58, 89), pp = intArrayOf(35, 15, 10, 10))
        val harmless = mon(species = 9, nickname = "", moves = intArrayOf(45, 0, 0, 0), pp = intArrayOf(40, 0, 0, 0))

        val unseen = rank(surf, null)
        assertTrue("no hidden move was evaluated: $asked", asked.isEmpty())
        assertEquals("a very different moveset ranks the same", rank(harmless, null), unseen)
        assertEquals("Threat unknown", unseen.single().defenseBadge)
        assertFalse(unseen.single().reasonTag.contains("Risky"))
        assertNull(unseen.single().worstThreatMoveName)

        val seen = rank(surf, FoeIntel(0, moves = listOf(FoeMoveIntel(57, 1))))
        assertEquals(listOf(57), asked)
        assertTrue(seen.single().reasonTag, seen.single().reasonTag.contains("Risky"))
        assertEquals("the other three are still unknown", "Threat unknown", seen.single().defenseBadge)
    }

    @Test
    fun `empty bench returns empty list`() {
        val active = mon(species = 6, nickname = "Charizard", moves = intArrayOf(53, 0, 0, 0), pp = intArrayOf(15, 0, 0, 0))
        val fainted = mon(species = 9, nickname = "Blastoise", currentHp = 0, maxHp = 150)
        val egg = mon(species = 1, nickname = "Egg", isEgg = true)
        val opponent = mon(species = 3, nickname = "Venusaur", moves = intArrayOf(22, 0, 0, 0), pp = intArrayOf(10, 0, 0, 0))

        val ranked = SwitchAdvisor.rankSwitches(
            playerParty = listOf(active, fainted, egg),
            activePlayerSlot = 0,
            opponent = opponent,
            profile = verifiedFireRed,
            dataPack = Gen3VanillaDataPack,
            runtimeTrust = exactTrust
        ) { _, _, _ -> null }

        assertTrue(ranked.isEmpty())
    }

    @Test
    fun `ranks OHKO plus defensive resist above neutral matchup`() {
        val active = mon(species = 3, nickname = "Venusaur")
        // Blastoise: resists Fire (0.5x), OHKOs Charizard with Surf
        val blastoise = mon(
            species = 9,
            nickname = "Blastoise",
            moves = intArrayOf(57, 33, 0, 0), // Surf, Tackle
            pp = intArrayOf(15, 35, 0, 0),
            maxHp = 160,
            currentHp = 160
        )
        // Snorlax: neutral to Fire, neutral 3HKO back
        val snorlax = mon(
            species = 143,
            nickname = "Snorlax",
            moves = intArrayOf(33, 0, 0, 0), // Tackle
            pp = intArrayOf(35, 0, 0, 0),
            maxHp = 220,
            currentHp = 220
        )
        val opponent = mon(
            species = 6,
            nickname = "Charizard",
            moves = intArrayOf(53, 0, 0, 0), // Flamethrower
            pp = intArrayOf(15, 0, 0, 0),
            maxHp = 150,
            currentHp = 150
        )

        val ranked = SwitchAdvisor.rankSwitches(
            playerParty = listOf(active, snorlax, blastoise),
            activePlayerSlot = 0,
            opponent = opponent,
            profile = verifiedFireRed,
            dataPack = Gen3VanillaDataPack,
            runtimeTrust = exactTrust
        ) { attacker, defender, moveId ->
            when {
                attacker.species == 9 && moveId == 57 ->
                    SwitchDamageEstimate(160, 190, defender.maxHp, CalcSupport.VERIFIED, "guaranteed OHKO")
                attacker.species == 9 && moveId == 33 ->
                    SwitchDamageEstimate(20, 24, defender.maxHp, CalcSupport.VERIFIED)
                attacker.species == 143 && moveId == 33 ->
                    SwitchDamageEstimate(50, 60, defender.maxHp, CalcSupport.VERIFIED)
                attacker.species == 6 && defender.species == 9 && moveId == 53 ->
                    SwitchDamageEstimate(30, 36, defender.maxHp, CalcSupport.VERIFIED)
                attacker.species == 6 && defender.species == 143 && moveId == 53 ->
                    SwitchDamageEstimate(75, 90, defender.maxHp, CalcSupport.VERIFIED)
                else -> null
            }
        }

        assertEquals(2, ranked.size)
        assertEquals("Blastoise", ranked[0].displayName)
        assertEquals("Snorlax", ranked[1].displayName)
        assertEquals("Surf", ranked[0].bestMoveName)
        assertEquals(SwitchRecommendationSource.CALCULATOR, ranked[0].source)
        assertEquals(SwitchConfidenceTier.VERIFIED, ranked[0].confidenceTier)
        assertEquals("Calc", ranked[0].confidenceTier.badgeLabel)
        assertTrue("Expected OHKO reason tag, got: ${ranked[0].reasonTag}", ranked[0].reasonTag.contains("OHKO"))
        assertTrue("Expected Resists reason tag, got: ${ranked[0].reasonTag}", ranked[0].reasonTag.contains("Resists"))
        assertTrue(ranked[0].score > ranked[1].score)
    }

    @Test
    fun `KO tags respect non-lethal and one-time moves`() {
        fun tag(move: Int, damage: Int) = SwitchAdvisor.rankSwitches(
            playerParty = listOf(mon(species = 3, nickname = "Venusaur"), mon(species = 143, nickname = "Snorlax", moves = intArrayOf(move, 0, 0, 0), pp = intArrayOf(10, 0, 0, 0))),
            activePlayerSlot = 0,
            opponent = mon(species = 6, nickname = "Charizard", moves = intArrayOf(53, 0, 0, 0), pp = intArrayOf(15, 0, 0, 0), maxHp = 150, currentHp = 150),
            profile = verifiedFireRed, dataPack = Gen3VanillaDataPack, runtimeTrust = exactTrust
        ) { attacker, defender, _ ->
            SwitchDamageEstimate(if (attacker.species == 143) damage else 1, if (attacker.species == 143) damage else 1,
                defender.maxHp, CalcSupport.VERIFIED)
        }.single().reasonTag
        assertFalse(tag(206, 200).contains("HKO")) // False Swipe
        assertFalse(tag(206, 100).contains("HKO"))
        assertTrue(tag(252, 200).contains("OHKO")) // Fake Out
        assertFalse(tag(252, 100).contains("HKO"))
        assertTrue(tag(33, 100).contains("2HKO")) // Tackle
    }

    /**
     * Ranks one benched [species] against a Snorlax that hits back for 1. [moves] maps each move id,
     * in slot order, to its PP and damage range.
     */
    private fun rankAgainstSnorlax(
        vararg moves: Pair<Int, Pair<Int, IntRange>>, hp: Int, maxHp: Int = hp, speed: Int = 100, species: Int = 123
    ): SwitchRecommendation {
        val damage = moves.associate { (id, spec) -> id to spec.second }
        return SwitchAdvisor.rankSwitches(
            playerParty = listOf(
                mon(species = 3, nickname = "Venusaur"),
                mon(species = species, nickname = "Bench", speed = speed,
                    moves = IntArray(4) { moves.getOrNull(it)?.first ?: 0 },
                    pp = IntArray(4) { moves.getOrNull(it)?.second?.first ?: 0 })
            ),
            activePlayerSlot = 0,
            opponent = mon(species = 143, nickname = "Snorlax", currentHp = hp, maxHp = maxHp),
            profile = verifiedFireRed, dataPack = Gen3VanillaDataPack, runtimeTrust = exactTrust
        ) { attacker, defender, moveId ->
            val range = if (attacker.species == species) damage.getValue(moveId) else 1..1
            SwitchDamageEstimate(range.first, range.last, defender.maxHp, CalcSupport.VERIFIED)
        }.single()
    }

    @Test
    fun `a move that can KO is chosen and scored over an equal hit that cannot`() {
        val falseSwipe = FALSE_SWIPE to (40 to 23..28)
        val quickAttack = QUICK_ATTACK to (30 to 23..28)
        fun rank(vararg moves: Pair<Int, Pair<Int, IntRange>>, speed: Int = 100) =
            rankAgainstSnorlax(*moves, hp = 15, maxHp = 160, speed = speed)

        val quickOnly = rank(quickAttack)
        for (both in listOf(rank(falseSwipe, quickAttack), rank(quickAttack, falseSwipe))) {
            assertEquals(QUICK_ATTACK, both.bestMoveId)
            assertTrue(both.reasonTag, both.reasonTag.startsWith("OHKO"))
            assertEquals(quickOnly.score, both.score, 1e-9)
        }
        // Even a stronger False Swipe leaves the foe standing.
        assertEquals(QUICK_ATTACK, rank(FALSE_SWIPE to (40 to 60..70), quickAttack).bestMoveId)

        val swipeOnly = rank(falseSwipe)
        assertEquals(FALSE_SWIPE, swipeOnly.bestMoveId)
        assertFalse(swipeOnly.reasonTag, swipeOnly.reasonTag.contains("HKO"))
        // A non-lethal move adds 30 points at most, against the capped 150% * 0.6 + 35 of a guaranteed KO.
        assertEquals(125.0 - 30.0, quickOnly.score - swipeOnly.score, 1e-9)
        // Being faster is worth 6, and 8 more only with a real KO to land first.
        assertEquals(6.0, rank(falseSwipe, speed = 101).score - swipeOnly.score, 1e-9)
        assertEquals(14.0, rank(quickAttack, speed = 101).score - quickOnly.score, 1e-9)
    }

    @Test
    fun `a reachable two-hit KO beats a stronger False Swipe in either slot order`() {
        val falseSwipe = FALSE_SWIPE to (40 to 60..70)
        fun quickAttack(pp: Int) = QUICK_ATTACK to (pp to 23..28)
        fun rank(vararg moves: Pair<Int, Pair<Int, IntRange>>) = rankAgainstSnorlax(*moves, hp = 45, maxHp = 160)

        val swipeOnly = rank(falseSwipe)
        val quickOnly = rank(quickAttack(2))
        for (both in listOf(rank(falseSwipe, quickAttack(2)), rank(quickAttack(2), falseSwipe))) {
            assertEquals(QUICK_ATTACK, both.bestMoveId)
            assertTrue(both.reasonTag, both.reasonTag.startsWith("2HKO"))
            assertEquals(quickOnly.score, both.score, 1e-9)
            assertTrue(both.score > swipeOnly.score)
        }
        // One PP cannot finish, so the harder hit is the better one again.
        for (both in listOf(rank(falseSwipe, quickAttack(1)), rank(quickAttack(1), falseSwipe))) {
            assertEquals(FALSE_SWIPE, both.bestMoveId)
            assertFalse(both.reasonTag, both.reasonTag.contains("HKO"))
        }
    }

    /** Nicknames of two otherwise equal benched Scyther, best first, against a 45-HP Snorlax. */
    private fun rankedNames(vararg bench: Pair<String, IntArray>, quickAttack: IntRange = 23..28): List<String> =
        SwitchAdvisor.rankSwitches(
            playerParty = listOf(mon(species = 3, nickname = "Venusaur")) + bench.map { (name, moves) ->
                mon(species = 123, nickname = name, moves = moves.copyOf(4), pp = IntArray(4) { if (it < moves.size) 2 else 0 })
            },
            activePlayerSlot = 0,
            opponent = mon(species = 143, nickname = "Snorlax", currentHp = 45, maxHp = 160),
            profile = verifiedFireRed, dataPack = Gen3VanillaDataPack, runtimeTrust = exactTrust
        ) { _, defender, moveId ->
            val range = when (moveId) {
                FALSE_SWIPE -> 60..70
                QUICK_ATTACK -> quickAttack
                else -> 1..1
            }
            SwitchDamageEstimate(range.first, range.last, defender.maxHp, CalcSupport.VERIFIED)
        }.map { it.displayName }

    @Test
    fun `a teammate with a guaranteed two-hit KO outranks a False Swipe user in either party order`() {
        val swipe = "Swipe" to intArrayOf(FALSE_SWIPE)
        for (finisher in listOf(
            "Quick" to intArrayOf(QUICK_ATTACK),
            "Both" to intArrayOf(FALSE_SWIPE, QUICK_ATTACK),
            "Both" to intArrayOf(QUICK_ATTACK, FALSE_SWIPE)
        )) {
            // 23 of 45 HP twice is the weakest guaranteed two-hit KO there is.
            for (damage in listOf(23..28, 23..23)) {
                val expected = listOf(finisher.first, "Swipe")
                assertEquals(expected, rankedNames(swipe, finisher, quickAttack = damage))
                assertEquals(expected, rankedNames(finisher, swipe, quickAttack = damage))
            }
        }
    }

    @Test
    fun `equal average damage falls through to the higher maximum`() {
        val rockSlide = ROCK_SLIDE to (10 to 42..50)
        val seismicToss = SEISMIC_TOSS to (20 to 46..46)
        fun rank(vararg moves: Pair<Int, Pair<Int, IntRange>>) = rankAgainstSnorlax(*moves, hp = 110, maxHp = 235, species = 68)
        assertEquals(rank(rockSlide).score, rank(seismicToss).score, 0.0)
        assertEquals(ROCK_SLIDE, rank(rockSlide, seismicToss).bestMoveId)
        assertEquals(ROCK_SLIDE, rank(seismicToss, rockSlide).bestMoveId)
    }

    @Test
    fun `a total that assumes a hit count is never a guaranteed KO`() {
        val kicks = rankAgainstSnorlax(TRIPLE_KICK to (10 to 66..78), hp = 60)
        assertTrue(kicks.reasonTag, kicks.reasonTag.startsWith("Poss. OHKO"))
        assertTrue(rankAgainstSnorlax(DOUBLE_KICK to (10 to 66..78), hp = 60).reasonTag.startsWith("OHKO"))
    }

    /** The boundary refuses benched vanilla matchups, so the response is handed over as the presenter would. */
    @Test
    fun `the shipped bundle's Double Kick total ranks as a guaranteed KO`() {
        val spread = StatBlock(31, 31, 31, 31, 31, 31)
        val response = runShippedBundle(DamageCalculationRequest(
            attacker = CalcPokemonInput("Hitmonlee", nature = "Hardy", ivs = spread, evs = StatBlock()),
            defender = CalcPokemonInput("Snorlax", nature = "Hardy", ivs = spread, evs = StatBlock(), curHP = 60),
            move = CalcMoveInput("Double Kick")
        ))
        val kick = rankAgainstSnorlax(
            DOUBLE_KICK to (1 to response.minDamage..response.maxDamage), hp = 60, maxHp = response.defenderMaxHP, species = 106
        )
        assertEquals(DOUBLE_KICK, kick.bestMoveId)
        assertEquals(114 * 100.0 / 235, kick.offenseMinPercent!!, 1e-9)
        assertEquals(136 * 100.0 / 235, kick.offenseMaxPercent!!, 1e-9)
        assertTrue(kick.reasonTag, kick.reasonTag.startsWith("OHKO"))
    }

    @Test
    fun `KO tags and bonuses need the PP to finish the job`() {
        fun tackle(pp: Int, damage: IntRange) = rankAgainstSnorlax(TACKLE to (pp to damage), hp = 100)
        val twoUses = tackle(2, 60..75)
        val lastUse = tackle(1, 60..75)
        assertTrue(twoUses.reasonTag, twoUses.reasonTag.startsWith("2HKO"))
        assertFalse(lastUse.reasonTag, lastUse.reasonTag.contains("HKO"))
        assertEquals(12.0, twoUses.score - lastUse.score, 1e-9)

        assertTrue(tackle(2, 45..55).reasonTag.startsWith("Poss. 2HKO"))
        assertFalse(tackle(1, 45..55).reasonTag.contains("HKO"))
        assertEquals(6.0, tackle(2, 45..55).score - tackle(1, 45..55).score, 1e-9)

        // One use is enough for a one-hit KO.
        assertTrue(tackle(1, 100..120).reasonTag.startsWith("OHKO"))
        assertTrue(tackle(1, 90..110).reasonTag.startsWith("Poss. OHKO"))
        assertEquals(tackle(2, 100..120).score, tackle(1, 100..120).score, 1e-9)

        val empty = tackle(0, 100..120)
        assertNull(empty.bestMoveId)
        assertFalse(empty.reasonTag, empty.reasonTag.contains("HKO"))

        // Both hits of a Double Kick spend the same use.
        assertFalse(rankAgainstSnorlax(DOUBLE_KICK to (1 to 60..75), hp = 100).reasonTag.contains("HKO"))
        assertTrue(rankAgainstSnorlax(DOUBLE_KICK to (2 to 60..75), hp = 100).reasonTag.startsWith("2HKO"))

        // A last use that cannot finish loses to an equal hit that can be repeated.
        val choice = rankAgainstSnorlax(TACKLE to (1 to 60..75), QUICK_ATTACK to (2 to 60..75), hp = 100)
        assertEquals(QUICK_ATTACK, choice.bestMoveId)
        assertEquals(twoUses.score, choice.score, 1e-9)
    }

    @Test
    fun `Fake Out earns a KO bonus only for a one-hit KO`() {
        fun fakeOut(damage: IntRange) = rankAgainstSnorlax(FAKE_OUT to (10 to damage), hp = 100)
        fun tackle(damage: IntRange) = rankAgainstSnorlax(TACKLE to (10 to damage), hp = 100)
        assertFalse(fakeOut(60..75).reasonTag, fakeOut(60..75).reasonTag.contains("HKO"))
        assertEquals(12.0, tackle(60..75).score - fakeOut(60..75).score, 1e-9)
        assertEquals(TACKLE, rankAgainstSnorlax(FAKE_OUT to (10 to 60..75), TACKLE to (10 to 60..75), hp = 100).bestMoveId)
        assertTrue(fakeOut(100..120).reasonTag.startsWith("OHKO"))
        assertEquals(tackle(100..120).score, fakeOut(100..120).score, 1e-9)
    }

    @Test
    fun `ranks calc-backed high neutral STAB damage ahead of weak super-effective coverage`() {
        val active = mon(species = 25, nickname = "Pikachu")
        // Alakazam: Psychic (neutral 1x STAB against Snorlax) deals 85-95% via calc
        val alakazam = mon(
            species = 65,
            nickname = "Alakazam",
            moves = intArrayOf(94, 0, 0, 0), // Psychic
            pp = intArrayOf(10, 0, 0, 0),
            maxHp = 140,
            currentHp = 140,
            speed = 100
        )
        // Low-stat Fighting coverage mon (2x SE against Snorlax) deals only 30-35% via calc
        val weakCoverage = mon(
            species = 68,
            nickname = "Machamp",
            moves = intArrayOf(2, 0, 0, 0), // Karate Chop (Fighting, 2x vs Normal)
            pp = intArrayOf(25, 0, 0, 0),
            maxHp = 140,
            currentHp = 140,
            speed = 100
        )
        val opponent = mon(
            species = 143,
            nickname = "Snorlax",
            moves = intArrayOf(33, 0, 0, 0), // Tackle
            pp = intArrayOf(35, 0, 0, 0),
            maxHp = 200,
            currentHp = 200,
            speed = 100
        )

        val ranked = SwitchAdvisor.rankSwitches(
            playerParty = listOf(active, weakCoverage, alakazam),
            activePlayerSlot = 0,
            opponent = opponent,
            profile = verifiedFireRed,
            dataPack = Gen3VanillaDataPack,
            runtimeTrust = exactTrust
        ) { attacker, defender, moveId ->
            when {
                attacker.species == 65 && moveId == 94 ->
                    SwitchDamageEstimate(170, 190, defender.maxHp, CalcSupport.ESTIMATED)
                attacker.species == 68 && moveId == 2 ->
                    SwitchDamageEstimate(60, 70, defender.maxHp, CalcSupport.ESTIMATED)
                attacker.species == 143 && moveId == 33 ->
                    // Equal incoming damage so offensive calc decides
                    SwitchDamageEstimate(42, 50, defender.maxHp, CalcSupport.ESTIMATED)
                else -> null
            }
        }

        assertEquals(2, ranked.size)
        assertEquals("Alakazam", ranked[0].displayName)
        assertEquals("Machamp", ranked[1].displayName)
        assertEquals(SwitchRecommendationSource.CALCULATOR, ranked[0].source)
        assertEquals(SwitchConfidenceTier.ESTIMATED, ranked[0].confidenceTier)
        assertEquals("Est.", ranked[0].confidenceTier.badgeLabel)
        assertTrue(ranked[0].offenseMaxPercent!! > 90.0)
        assertTrue(ranked[1].offenseMaxPercent!! < 40.0)
    }

    @Test
    fun `completely refused matchup produces no ranked switch`() {
        val active = mon(species = 3, nickname = "Venusaur")
        val blastoise = mon(
            species = 9,
            nickname = "Blastoise",
            moves = intArrayOf(57, 0, 0, 0),
            pp = intArrayOf(15, 0, 0, 0)
        )
        val venusaurBench = mon(
            species = 3,
            nickname = "BulbaBench",
            moves = intArrayOf(33, 0, 0, 0),
            pp = intArrayOf(35, 0, 0, 0)
        )
        val opponent = mon(
            species = 6,
            nickname = "Charizard",
            moves = intArrayOf(53, 0, 0, 0),
            pp = intArrayOf(15, 0, 0, 0)
        )

        // Return UNSUPPORTED for one and null for others to test both refusal forms.
        val ranked = SwitchAdvisor.rankSwitches(
            playerParty = listOf(active, venusaurBench, blastoise),
            activePlayerSlot = 0,
            opponent = opponent,
            profile = verifiedFireRed,
            dataPack = Gen3VanillaDataPack,
            runtimeTrust = exactTrust
        ) { attacker, defender, _ ->
            if (attacker.species == 9) {
                SwitchDamageEstimate(999, 999, defender.maxHp, CalcSupport.UNSUPPORTED)
            } else {
                null
            }
        }

        assertTrue("Completely refused calculations must not produce ranked switches", ranked.isEmpty())
    }

    @Test
    fun `unknown species or typing is refused rather than defaulting to neutral effectiveness`() {
        val active = mon(species = 25, nickname = "Pikachu")
        val unknownBench = mon(
            species = 99999,
            nickname = "MissingNo",
            moves = intArrayOf(57, 0, 0, 0),
            pp = intArrayOf(15, 0, 0, 0)
        )
        val knownBench = mon(
            species = 9,
            nickname = "Blastoise",
            moves = intArrayOf(57, 0, 0, 0),
            pp = intArrayOf(15, 0, 0, 0)
        )
        val knownOpponent = mon(
            species = 6,
            nickname = "Charizard",
            moves = intArrayOf(53, 0, 0, 0),
            pp = intArrayOf(15, 0, 0, 0)
        )
        val unknownOpponent = mon(
            species = 99999,
            nickname = "UnknownFoe",
            moves = intArrayOf(53, 0, 0, 0),
            pp = intArrayOf(15, 0, 0, 0)
        )

        // Unknown bench candidate is omitted even if evaluator would return a number; known bench ranks.
        val rankedAgainstKnown = SwitchAdvisor.rankSwitches(
            playerParty = listOf(active, unknownBench, knownBench),
            activePlayerSlot = 0,
            opponent = knownOpponent,
            profile = verifiedFireRed,
            dataPack = Gen3VanillaDataPack,
            runtimeTrust = exactTrust
        ) { _, defender, _ ->
            SwitchDamageEstimate(80, 96, defender.maxHp, CalcSupport.VERIFIED)
        }
        assertEquals(1, rankedAgainstKnown.size)
        assertEquals("Blastoise", rankedAgainstKnown.single().displayName)

        // Unknown opponent species refuses the entire switch ranking.
        val rankedAgainstUnknown = SwitchAdvisor.rankSwitches(
            playerParty = listOf(active, knownBench),
            activePlayerSlot = 0,
            opponent = unknownOpponent,
            profile = verifiedFireRed,
            dataPack = Gen3VanillaDataPack,
            runtimeTrust = exactTrust
        ) { _, defender, _ ->
            SwitchDamageEstimate(80, 96, defender.maxHp, CalcSupport.VERIFIED)
        }
        assertTrue("Unknown opponent typing must refuse switch ranking", rankedAgainstUnknown.isEmpty())
    }

    @Test
    fun `partially refused enemy moveset withholds Safe Pivot and worst threat claims`() {
        val active = mon(species = 25, nickname = "Pikachu")
        val blastoise = mon(
            species = 9,
            nickname = "Blastoise",
            moves = intArrayOf(57, 0, 0, 0), // Surf
            pp = intArrayOf(15, 0, 0, 0),
            currentHp = 160,
            maxHp = 160
        )
        // Opponent has weak Tackle (33) AND Earthquake (89) whose calc is refused/unmodelled.
        val opponent = mon(
            species = 143,
            nickname = "Snorlax",
            moves = intArrayOf(33, 89, 0, 0),
            pp = intArrayOf(35, 10, 0, 0),
            currentHp = 200,
            maxHp = 200
        )

        val ranked = SwitchAdvisor.rankSwitches(
            playerParty = listOf(active, blastoise),
            activePlayerSlot = 0,
            opponent = opponent,
            profile = verifiedFireRed,
            dataPack = Gen3VanillaDataPack,
            runtimeTrust = exactTrust
        ) { attacker, defender, moveId ->
            when {
                attacker.species == 9 && moveId == 57 ->
                    SwitchDamageEstimate(70, 82, defender.maxHp, CalcSupport.VERIFIED)
                attacker.species == 143 && moveId == 33 ->
                    // 10-12% damage would normally earn "Safe Pivot" if Earthquake were ignored!
                    SwitchDamageEstimate(16, 19, defender.maxHp, CalcSupport.VERIFIED)
                attacker.species == 143 && moveId == 89 ->
                    null // Refused / unmodelled enemy move
                else -> null
            }
        }

        assertEquals(1, ranked.size)
        val rec = ranked.single()
        assertTrue(rec.hasUnmodelledEnemyThreats)
        assertFalse("Must not claim Safe Pivot when an enemy move is unmodelled: ${rec.reasonTag}", rec.reasonTag.contains("Safe Pivot"))
        assertFalse("Must not claim Resists when an enemy move is unmodelled: ${rec.reasonTag}", rec.reasonTag.contains("Resists"))
        assertFalse("Must not claim Immune when an enemy move is unmodelled: ${rec.reasonTag}", rec.reasonTag.contains("Immune"))
        assertNull("Must withhold worstThreatMoveName when enemy moveset is partial", rec.worstThreatMoveName)
        assertNull("Must withhold threatMinPercent when enemy moveset is partial", rec.threatMinPercent)
        assertNull("Must withhold threatMaxPercent when enemy moveset is partial", rec.threatMaxPercent)
        assertNull("Must withhold worstDefensiveMultiplier when enemy moveset is partial", rec.worstDefensiveMultiplier)
        assertEquals("Threat unknown", rec.defenseBadge)
        assertNotEquals(SwitchDefenseTone.STRONG, rec.defenseTone)
        assertEquals(SwitchConfidenceTier.ESTIMATED, rec.confidenceTier)

        // Also verify an unmapped enemy move ID withholds Safe Pivot / worst threat.
        val opponentWithUnmappedMove = opponent.copy(moves = intArrayOf(33, 99999, 0, 0))
        val rankedUnmapped = SwitchAdvisor.rankSwitches(
            playerParty = listOf(active, blastoise),
            activePlayerSlot = 0,
            opponent = opponentWithUnmappedMove,
            profile = verifiedFireRed,
            dataPack = Gen3VanillaDataPack,
            runtimeTrust = exactTrust
        ) { attacker, defender, moveId ->
            when {
                attacker.species == 9 && moveId == 57 ->
                    SwitchDamageEstimate(70, 82, defender.maxHp, CalcSupport.VERIFIED)
                attacker.species == 143 && moveId == 33 ->
                    SwitchDamageEstimate(16, 19, defender.maxHp, CalcSupport.VERIFIED)
                else -> null
            }
        }
        val recUnmapped = rankedUnmapped.single()
        assertTrue(recUnmapped.hasUnmodelledEnemyThreats)
        assertFalse(recUnmapped.reasonTag.contains("Safe Pivot"))
        assertNull(recUnmapped.worstThreatMoveName)
        assertNull(recUnmapped.threatMaxPercent)
        assertEquals("Threat unknown", recUnmapped.defenseBadge)
    }

    @Test
    fun `skips zero-PP moves and status moves when choosing best move`() {
        val active = mon(species = 25, nickname = "Pikachu")
        val blastoise = mon(
            species = 9,
            nickname = "Blastoise",
            moves = intArrayOf(57, 14, 33, 0), // Surf (0 PP!), Swords Dance (Status), Tackle (10 PP)
            pp = intArrayOf(0, 30, 10, 0)
        )
        val opponent = mon(species = 6, nickname = "Charizard", moves = intArrayOf(0, 0, 0, 0), pp = intArrayOf(0, 0, 0, 0))

        val ranked = SwitchAdvisor.rankSwitches(
            playerParty = listOf(active, blastoise),
            activePlayerSlot = 0,
            opponent = opponent,
            profile = verifiedFireRed,
            dataPack = Gen3VanillaDataPack,
            runtimeTrust = exactTrust
        ) { attacker, defender, moveId ->
            if (attacker.species == 9 && moveId == 33) {
                SwitchDamageEstimate(40, 48, defender.maxHp, CalcSupport.VERIFIED)
            } else {
                // Should never even be queried for Surf (0 PP) or Swords Dance (Status)
                throw AssertionError("Unexpected moveId evaluated: $moveId")
            }
        }

        assertEquals(1, ranked.size)
        assertEquals("Tackle", ranked[0].bestMoveName)
        assertEquals(33, ranked[0].bestMoveId)
    }

    @Test
    fun `tie breaks deterministically by party slot index`() {
        val active = mon(species = 25, nickname = "Pikachu")
        val twin1 = mon(species = 143, nickname = "SnorlaxA", moves = intArrayOf(33, 0, 0, 0), pp = intArrayOf(35, 0, 0, 0))
        val twin2 = mon(species = 143, nickname = "SnorlaxB", moves = intArrayOf(33, 0, 0, 0), pp = intArrayOf(35, 0, 0, 0))
        val opponent = mon(species = 6, nickname = "Charizard", moves = intArrayOf(53, 0, 0, 0), pp = intArrayOf(15, 0, 0, 0))

        val ranked = SwitchAdvisor.rankSwitches(
            playerParty = listOf(active, twin1, twin2),
            activePlayerSlot = 0,
            opponent = opponent,
            profile = verifiedFireRed,
            dataPack = Gen3VanillaDataPack,
            runtimeTrust = exactTrust
        ) { _, defender, _ ->
            SwitchDamageEstimate(50, 60, defender.maxHp, CalcSupport.VERIFIED)
        }

        assertEquals(2, ranked.size)
        assertEquals(1, ranked[0].slot)
        assertEquals("SnorlaxA", ranked[0].displayName)
        assertEquals(2, ranked[1].slot)
        assertEquals("SnorlaxB", ranked[1].displayName)
        assertEquals(ranked[0].score, ranked[1].score, 0.0001)
    }

    @Test
    fun `presenter deduplicates identical 10 Hz polls and invalidates on state change`() = runBlocking {
        val evaluations = AtomicInteger(0)
        val presenter = SwitchAdvisorPresenter(
            dispatcher = Dispatchers.Unconfined,
            evaluatorOverride = {
                evaluations.incrementAndGet()
                val evaluator: SwitchDamageEvaluator = { _, defender, _ ->
                    SwitchDamageEstimate(60, 72, defender.maxHp, CalcSupport.VERIFIED)
                }
                evaluator
            }
        )

        val active = mon(species = 25, nickname = "Pikachu")
        val bench = mon(species = 9, nickname = "Blastoise", moves = intArrayOf(57, 0, 0, 0), pp = intArrayOf(15, 0, 0, 0))
        val opponent = mon(species = 6, nickname = "Charizard", moves = intArrayOf(53, 0, 0, 0), pp = intArrayOf(15, 0, 0, 0))

        val input1 = SwitchAdvisorInput(
            playerParty = listOf(active, bench),
            activePlayerSlot = 0,
            opponent = opponent,
            activeEnemySlot = 0,
            profile = verifiedFireRed,
            dataPack = Gen3VanillaDataPack,
            runtimeTrust = exactTrust
        )

        var delivered: List<SwitchRecommendation> = emptyList()
        val scope = kotlinx.coroutines.CoroutineScope(Dispatchers.Unconfined)
        presenter.requestUpdate(scope, input1) { delivered = it }
        assertEquals(1, evaluations.get())
        assertEquals(1, delivered.size)

        // Repeat identical 10 Hz poll 5 times: must hit cache and NOT re-invoke evaluator!
        repeat(5) {
            val cached = presenter.requestUpdate(scope, input1.copy(playerParty = listOf(active, bench))) {
                throw AssertionError("Cache hit should not relaunch evaluation")
            }
            assertEquals(1, cached.size)
        }
        assertEquals(1, evaluations.get())

        // Opponent takes damage -> cache key changes -> exactly one recomputation.
        val damagedOpponent = opponent.copy(currentHp = 80)
        presenter.requestUpdate(scope, input1.copy(opponent = damagedOpponent)) { delivered = it }
        assertEquals(2, evaluations.get())
        assertNotNull(delivered.firstOrNull())
    }

    @Test
    fun `presenter fails closed through CalcRequestBoundary on unsupported ROM without calling calculator`() {
        val calcCalls = AtomicInteger(0)
        val stubCalc = BattleDamageCalculator {
            calcCalls.incrementAndGet()
            DamageCalculationResponse(success = true, minDamage = 100, maxDamage = 120, defenderMaxHP = 150)
        }
        val presenter = SwitchAdvisorPresenter(calculator = stubCalc)

        val unsupportedHack = RomHackProfile(
            id = "radical_red",
            name = "Pokemon Radical Red",
            baseGame = "FireRed",
            gameId = 7,
            engine = "CFRU",
            hasPhysSpecSplit = true,
            steelResistsGhostDark = false,
            isVerified = true
        )
        val active = mon(species = 25, nickname = "Pikachu")
        val blastoise = mon(species = 9, nickname = "Blastoise", moves = intArrayOf(57, 0, 0, 0), pp = intArrayOf(15, 0, 0, 0))
        val opponent = mon(species = 6, nickname = "Charizard", moves = intArrayOf(53, 0, 0, 0), pp = intArrayOf(15, 0, 0, 0))

        val ranked = presenter.evaluateSync(
            SwitchAdvisorInput(
                playerParty = listOf(active, blastoise),
                activePlayerSlot = 0,
                opponent = opponent,
                activeEnemySlot = 0,
                profile = unsupportedHack,
                dataPack = Gen3VanillaDataPack,
                runtimeTrust = exactTrust
            )
        )

        assertEquals("Unsupported ROM must never invoke calculator engine", 0, calcCalls.get())
        assertTrue("Unsupported ROM with refused calculations must produce no ranked switch", ranked.isEmpty())
    }

    private class ManualQueueDispatcher : CoroutineDispatcher() {
        private val queue = ArrayDeque<Runnable>()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            queue.addLast(block)
        }

        fun runAll() {
            while (queue.isNotEmpty()) {
                queue.removeFirst().run()
            }
        }
    }

    @Test
    fun `presenter returning to cached key A while slow B is in flight prevents B from overwriting A`() {
        val mainDispatcher = ManualQueueDispatcher()
        val bgDispatcher = ManualQueueDispatcher()
        val presenter = SwitchAdvisorPresenter(
            dispatcher = bgDispatcher,
            evaluatorOverride = { input ->
                val opp = input.opponent
                val evaluator: SwitchDamageEvaluator = { attacker, defender, _ ->
                    // Score Blastoise (9) highest against Charizard (6), Snorlax (143) highest against Alakazam (65)
                    when {
                        opp?.species == 6 && attacker.species == 9 ->
                            SwitchDamageEstimate(160, 180, defender.maxHp, CalcSupport.VERIFIED)
                        opp?.species == 6 && attacker.species == 143 ->
                            SwitchDamageEstimate(30, 36, defender.maxHp, CalcSupport.VERIFIED)
                        opp?.species == 65 && attacker.species == 143 ->
                            SwitchDamageEstimate(160, 180, defender.maxHp, CalcSupport.VERIFIED)
                        opp?.species == 65 && attacker.species == 9 ->
                            SwitchDamageEstimate(30, 36, defender.maxHp, CalcSupport.VERIFIED)
                        else ->
                            SwitchDamageEstimate(40, 48, defender.maxHp, CalcSupport.VERIFIED)
                    }
                }
                evaluator
            }
        )

        val active = mon(species = 25, nickname = "Pikachu")
        val blastoise = mon(species = 9, nickname = "Blastoise", moves = intArrayOf(57, 0, 0, 0), pp = intArrayOf(15, 0, 0, 0))
        val snorlax = mon(species = 143, nickname = "Snorlax", moves = intArrayOf(33, 0, 0, 0), pp = intArrayOf(35, 0, 0, 0))
        val oppA = mon(species = 6, nickname = "Charizard", moves = intArrayOf(53, 0, 0, 0), pp = intArrayOf(15, 0, 0, 0))
        val oppB = mon(species = 65, nickname = "Alakazam", moves = intArrayOf(94, 0, 0, 0), pp = intArrayOf(10, 0, 0, 0))

        val inputA = SwitchAdvisorInput(
            playerParty = listOf(active, blastoise, snorlax),
            activePlayerSlot = 0,
            opponent = oppA,
            activeEnemySlot = 0,
            profile = verifiedFireRed,
            dataPack = Gen3VanillaDataPack,
            runtimeTrust = exactTrust
        )
        val inputB = inputA.copy(opponent = oppB)

        val scope = CoroutineScope(mainDispatcher + SupervisorJob())
        val deliveries = mutableListOf<List<SwitchRecommendation>>()

        // 1. Key A runs and completes -> Blastoise is #1.
        presenter.requestUpdate(scope, inputA) { deliveries += it }
        mainDispatcher.runAll()
        bgDispatcher.runAll()
        mainDispatcher.runAll()
        assertEquals(1, deliveries.size)
        assertEquals("Blastoise", deliveries.last().first().displayName)
        assertEquals("Blastoise", presenter.cachedRecommendations.first().displayName)

        // 2. Key B starts and finishes background evaluation, waiting to resume on mainDispatcher.
        val whileBRunning = presenter.requestUpdate(scope, inputB) { deliveries += it }
        assertTrue("Matchup change should clear stale displayed rows while B runs", whileBRunning.isEmpty())
        mainDispatcher.runAll()
        bgDispatcher.runAll()

        // 3. Before B's result posts on mainDispatcher, caller returns to key A (cache hit).
        val returnedToA = presenter.requestUpdate(scope, inputA) { deliveries += it }
        assertEquals(2, returnedToA.size)
        assertEquals("Blastoise", returnedToA.first().displayName)

        // 4. Now drain mainDispatcher so obsolete B tries to finish: B must NOT overwrite A!
        mainDispatcher.runAll()
        bgDispatcher.runAll()
        mainDispatcher.runAll()

        assertEquals("Obsolete B must not publish after returning to A", 1, deliveries.size)
        assertEquals("Blastoise", presenter.cachedRecommendations.first().displayName)
    }

    @Test
    fun `presenter immediately invalidates displayed rows when a bench candidate faints`() {
        val mainDispatcher = ManualQueueDispatcher()
        val bgDispatcher = ManualQueueDispatcher()
        val presenter = SwitchAdvisorPresenter(
            dispatcher = bgDispatcher,
            evaluatorOverride = {
                val evaluator: SwitchDamageEvaluator = { _, defender, _ ->
                    SwitchDamageEstimate(75, 90, defender.maxHp, CalcSupport.VERIFIED)
                }
                evaluator
            }
        )

        val active = mon(species = 25, nickname = "Pikachu")
        val blastoise = mon(species = 9, nickname = "Blastoise", moves = intArrayOf(57, 0, 0, 0), pp = intArrayOf(15, 0, 0, 0))
        val snorlax = mon(species = 143, nickname = "Snorlax", moves = intArrayOf(33, 0, 0, 0), pp = intArrayOf(35, 0, 0, 0))
        val opponent = mon(species = 6, nickname = "Charizard", moves = intArrayOf(53, 0, 0, 0), pp = intArrayOf(15, 0, 0, 0))

        val initialInput = SwitchAdvisorInput(
            playerParty = listOf(active, blastoise, snorlax),
            activePlayerSlot = 0,
            opponent = opponent,
            activeEnemySlot = 0,
            profile = verifiedFireRed,
            dataPack = Gen3VanillaDataPack,
            runtimeTrust = exactTrust
        )

        val scope = CoroutineScope(mainDispatcher + SupervisorJob())
        var delivered: List<SwitchRecommendation> = emptyList()

        presenter.requestUpdate(scope, initialInput) { delivered = it }
        mainDispatcher.runAll()
        bgDispatcher.runAll()
        mainDispatcher.runAll()
        assertEquals(2, delivered.size)
        assertTrue(delivered.any { it.displayName == "Blastoise" })

        // Blastoise faints -> stale rows containing Blastoise must clear immediately while recalculating.
        val faintedBlastoise = blastoise.copy(currentHp = 0)
        val afterFaintInput = initialInput.copy(playerParty = listOf(active, faintedBlastoise, snorlax))
        val immediate = presenter.requestUpdate(scope, afterFaintInput) { delivered = it }
        assertTrue("Fainted candidate must not remain displayed while recalculating", immediate.isEmpty())
        assertTrue(presenter.cachedRecommendations.isEmpty())

        // Once background ranking finishes, only healthy Snorlax is delivered.
        mainDispatcher.runAll()
        bgDispatcher.runAll()
        mainDispatcher.runAll()
        assertEquals(1, delivered.size)
        assertEquals("Snorlax", delivered.single().displayName)
    }

    @Test
    fun `unrecognized custom primary or declared secondary type refuses ranking instead of degrading to single type`() {
        val customProfile = verifiedFireRed.copy(
            customSpecies = mapOf(
                9001 to SpeciesOverride(name = "BrokenDual", type1 = "Water", type2 = "Cosmic"),
                9002 to SpeciesOverride(name = "BrokenPrimary", type1 = "Mystery", type2 = "Fire"),
                9003 to SpeciesOverride(name = "ValidSingle", type1 = "Water", type2 = "  ")
            )
        )
        val active = mon(species = 25, nickname = "Pikachu")
        val brokenDualBench = mon(species = 9001, nickname = "BrokenDual", moves = intArrayOf(57, 0, 0, 0), pp = intArrayOf(15, 0, 0, 0))
        val brokenPrimaryBench = mon(species = 9002, nickname = "BrokenPrimary", moves = intArrayOf(53, 0, 0, 0), pp = intArrayOf(15, 0, 0, 0))
        val validSingleBench = mon(species = 9003, nickname = "ValidSingle", moves = intArrayOf(57, 0, 0, 0), pp = intArrayOf(15, 0, 0, 0))
        val charizard = mon(species = 6, nickname = "Charizard", moves = intArrayOf(53, 0, 0, 0), pp = intArrayOf(15, 0, 0, 0))

        // Unrecognized type2 or type1 on bench members refuses those members while keeping valid single-type.
        val rankedBench = SwitchAdvisor.rankSwitches(
            playerParty = listOf(active, brokenDualBench, brokenPrimaryBench, validSingleBench),
            activePlayerSlot = 0,
            opponent = charizard,
            profile = customProfile,
            dataPack = Gen3VanillaDataPack,
            runtimeTrust = exactTrust
        ) { _, defender, _ ->
            SwitchDamageEstimate(80, 96, defender.maxHp, CalcSupport.VERIFIED)
        }
        assertEquals(1, rankedBench.size)
        assertEquals("ValidSingle", rankedBench.single().displayName)

        // Unrecognized declared type2 on the opponent refuses ranking entirely.
        val rankedOpponent = SwitchAdvisor.rankSwitches(
            playerParty = listOf(active, validSingleBench),
            activePlayerSlot = 0,
            opponent = brokenDualBench,
            profile = customProfile,
            dataPack = Gen3VanillaDataPack,
            runtimeTrust = exactTrust
        ) { _, defender, _ ->
            SwitchDamageEstimate(80, 96, defender.maxHp, CalcSupport.VERIFIED)
        }
        assertTrue("Opponent with unrecognized secondary type must refuse ranking", rankedOpponent.isEmpty())
    }

    @Test
    fun `presenter clears displayed rows immediately when opponent moveset changes with same species and slot`() {
        val mainDispatcher = ManualQueueDispatcher()
        val bgDispatcher = ManualQueueDispatcher()
        val presenter = SwitchAdvisorPresenter(
            dispatcher = bgDispatcher,
            evaluatorOverride = { input ->
                val hasEarthquake = input.opponent?.moves?.contains(89) == true
                val evaluator: SwitchDamageEvaluator = { attacker, defender, moveId ->
                    when {
                        attacker.species == 9 && moveId == 57 ->
                            SwitchDamageEstimate(80, 96, defender.maxHp, CalcSupport.VERIFIED)
                        attacker.species == 143 && moveId == 33 ->
                            SwitchDamageEstimate(10, 14, defender.maxHp, CalcSupport.VERIFIED)
                        attacker.species == 143 && moveId == 89 && hasEarthquake ->
                            SwitchDamageEstimate(140, 165, defender.maxHp, CalcSupport.VERIFIED)
                        else -> null
                    }
                }
                evaluator
            }
        )

        val active = mon(species = 25, nickname = "Pikachu")
        val blastoise = mon(species = 9, nickname = "Blastoise", moves = intArrayOf(57, 0, 0, 0), pp = intArrayOf(15, 0, 0, 0))
        val oppTackleOnly = mon(species = 143, nickname = "Snorlax", moves = intArrayOf(33, 0, 0, 0), pp = intArrayOf(35, 0, 0, 0))
        val oppWithEarthquake = oppTackleOnly.copy(moves = intArrayOf(33, 89, 0, 0), pp = intArrayOf(35, 10, 0, 0))

        val input1 = SwitchAdvisorInput(
            playerParty = listOf(active, blastoise),
            activePlayerSlot = 0,
            opponent = oppTackleOnly,
            activeEnemySlot = 0,
            profile = verifiedFireRed,
            dataPack = Gen3VanillaDataPack,
            runtimeTrust = exactTrust
        )

        val scope = CoroutineScope(mainDispatcher + SupervisorJob())
        var delivered: List<SwitchRecommendation> = emptyList()

        presenter.requestUpdate(scope, input1) { delivered = it }
        mainDispatcher.runAll()
        bgDispatcher.runAll()
        mainDispatcher.runAll()
        assertEquals(1, delivered.size)
        assertTrue(delivered.single().reasonTag.contains("Safe Pivot"))

        // Exact cache hit retains completed rows.
        val exactHit = presenter.requestUpdate(scope, input1.copy()) {
            throw AssertionError("Exact cache hit should not relaunch")
        }
        assertEquals(1, exactHit.size)
        assertTrue(exactHit.single().reasonTag.contains("Safe Pivot"))

        // Opponent moveset changes (species and slot stay identical) -> stale Safe Pivot row must clear immediately!
        val changedMovesInput = input1.copy(opponent = oppWithEarthquake)
        val whileRecalculating = presenter.requestUpdate(scope, changedMovesInput) { delivered = it }
        assertTrue("Changed opponent moveset must clear stale Safe Pivot row immediately", whileRecalculating.isEmpty())
        assertTrue(presenter.cachedRecommendations.isEmpty())

        mainDispatcher.runAll()
        bgDispatcher.runAll()
        mainDispatcher.runAll()
        assertEquals(1, delivered.size)
        assertFalse(delivered.single().reasonTag.contains("Safe Pivot"))
    }

    private companion object {
        const val DOUBLE_KICK = 24
        const val TACKLE = 33
        const val TRIPLE_KICK = 167
        const val SEISMIC_TOSS = 69
        const val ROCK_SLIDE = 157
        const val QUICK_ATTACK = 98
        const val FALSE_SWIPE = 206
        const val FAKE_OUT = 252
    }
}
