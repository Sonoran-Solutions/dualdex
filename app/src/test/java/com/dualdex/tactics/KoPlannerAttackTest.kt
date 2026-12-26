package com.dualdex.tactics

import com.dualdex.battle.BattleDamageCalculator
import com.dualdex.battle.BattlePresentationBuilder
import com.dualdex.battle.MoveTileModels
import com.dualdex.battle.PartyMovePp
import com.dualdex.battle.StatStages
import com.dualdex.calculator.CalcMoveInput
import com.dualdex.calculator.CalcParticipantPresenter
import com.dualdex.calculator.CalcParticipantState
import com.dualdex.calculator.CalcPokemonInput
import com.dualdex.calculator.CalcResultPresentation
import com.dualdex.calculator.DamageCalculationRequest
import com.dualdex.calculator.DamageCalculationResponse
import com.dualdex.calculator.StatBlock
import com.dualdex.calculator.parseCalcResponseJson
import com.dualdex.companion.ui.CalcTabScreenView
import com.dualdex.companion.ui.KoPlannerInput
import com.dualdex.companion.ui.KoPlannerRenderState
import com.dualdex.pokemon.GameDataPack
import com.dualdex.pokemon.Gen3VanillaDataPack
import com.dualdex.pokemon.LiveBattlerSnapshot
import com.dualdex.pokemon.LiveBattlerStatus
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.pokemon.PcBoxSlot
import com.dualdex.pokemon.PokemonType
import com.dualdex.pokemon.hns.BattlerRuntimeObservation
import com.dualdex.pokemon.hns.HeartAndSoul205DataPack
import com.dualdex.pokemon.hns.HnsBattlerRuntimeState
import com.dualdex.pokemon.hns.HnsBattlerRuntimeStatus
import com.dualdex.romhack.RomHackProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Calculator JSON to KO odds, through the same parser and factories the Battle and Calc screens use. */
class KoPlannerAttackTest {

    private val pack = Gen3VanillaDataPack

    /** ROLLS_MACHAMP_ROCK_SLIDE_SINGLES in native/tests/test_js_calc.c. */
    private val rockSlide = listOf(51, 51, 52, 52, 53, 54, 54, 55, 55, 56, 57, 57, 58, 58, 59, 60)

    private fun request(move: String) =
        DamageCalculationRequest(attacker = CalcPokemonInput("Machamp"), defender = CalcPokemonInput("Snorlax"), move = CalcMoveInput(move))

    private fun json(move: String, damage: String?, min: Int, max: Int): String =
        """{"success":true,${damage?.let { "\"damage\":$it," }.orEmpty()}"minDamage":$min,"maxDamage":$max,"range":[$min,$max],""" +
            """"desc":"","moveName":"$move","moveCategory":"Physical","moveType":"Rock","movePower":75,"defenderMaxHP":235,"koChanceText":""}"""

    private fun response(move: String = "Rock Slide", damage: String? = rockSlide.toString(), min: Int = 51, max: Int = 60) =
        parseCalcResponseJson(request(move), json(move, damage, min, max))

    private fun plan(attack: KoPlannerAttack, hp: Int, crit: CritModel? = null) =
        (MultiTurnKoPlanner.plan(attack.rolls, hp, hp, crit = crit) as KoPlanOutcome.Planned).plan

    private fun assertRockSlideOdds(attack: KoPlannerAttack) {
        assertEquals(rockSlide, attack.rolls)
        assertEquals(0.0625, plan(attack, 60).ohko!!.toDouble(), 0.0)
        assertEquals(0.00390625, plan(attack, 120).twoHitKo!!.toDouble(), 0.0)
        assertEquals(0.004272, plan(attack, 235).fourHitKo!!.toDouble(), 0.000001)
    }

    @Test
    fun `calc screen plans with all sixteen engine rolls`() {
        val response = response()
        assertEquals(rockSlide, response.range)
        assertEquals(51 to 60, response.minDamage to response.maxDamage)
        assertRockSlideOdds(KoPlannerAttack.of(response, "Rock Slide", pack, null)!!)
        assertEquals("Rock Slide: 6.3% chance to OHKO (guaranteed 2HKO)\nKO by end of turn: T1 6.3% · T2 100.0% · T3 100.0% · T4 100.0%",
            KoPlannerAttack.of(response, "Rock Slide", pack, null)!!.describe(60, 60, TurnResidualConfig()))
    }

    /** Runs the shipped `calc_bundle.js` against a Snorlax. */
    private fun engine(
        attacker: String, move: String, critical: Boolean = false, attackStage: Int = 0, defenseStage: Int = 0, snorlaxHp: Int? = null
    ): DamageCalculationResponse {
        fun mon(species: String, boosts: StatBlock, hp: Int? = null) = CalcPokemonInput(species, nature = "Hardy", curHP = hp,
            ivs = StatBlock(31, 31, 31, 31, 31, 31), evs = StatBlock(), boosts = boosts)
        val request = DamageCalculationRequest(
            attacker = mon(attacker, StatBlock(atk = attackStage)), defender = mon("Snorlax", StatBlock(def = defenseStage), snorlaxHp),
            move = CalcMoveInput(move, isCrit = critical)
        )
        return runShippedBundle(request)
    }

    @Test
    fun `the shipped calculator bundle feeds the planner its full distribution`() {
        assertRockSlideOdds(KoPlannerAttack.of(engine("Machamp", "Rock Slide"), "Rock Slide", pack, null)!!)
        val crits = engine("Machamp", "Rock Slide", critical = true).exactRolls
        assertEquals(16, crits.size)
        assertTrue("$crits", crits.first() > rockSlide.last() && crits.distinct().size > 2)
    }

    @Test
    fun `stat stages that only change critical rolls still refresh the planner`() {
        fun state(stage: Int): KoPlannerRenderState {
            val normal = engine("Machamp", "Rock Slide", attackStage = stage, defenseStage = stage)
            val crits = engine("Machamp", "Rock Slide", critical = true, attackStage = stage, defenseStage = stage)
            val input = KoPlannerInput(
                attacks = listOf(KoPlannerAttack.of(normal, "Rock Slide", pack, null)!!), currentHp = 120, maxHp = 235,
                defenderTypes = listOf(PokemonType.NORMAL), generation = 3, rockEffectiveness = 1.0
            )
            return KoPlannerRenderState(input, KoPlannerAssumptions(), critDenominator = 16, critRolls = crits.exactRolls)
        }
        fun ohko(state: KoPlannerRenderState) =
            plan(state.input.attacks.single(), 120, CritModel(state.critRolls!!, 1, 16)).ohko!!.toDouble()

        val neutral = state(0)
        val boosted = state(2)
        // A critical hit ignores the defender's +2 but keeps the attacker's: only its rolls double.
        assertEquals(neutral.input, boosted.input)
        assertEquals(102 to 120, neutral.critRolls!!.let { it.first() to it.last() })
        assertEquals(200 to 236, boosted.critRolls!!.let { it.first() to it.last() })
        assertNotEquals("the render cache must miss", neutral, boosted)
        assertEquals("an unchanged matchup still hits", neutral, state(0))
        assertEquals(0.00390625, ohko(neutral), 0.0)
        assertEquals(0.0625, ohko(boosted), 0.0)
        assertTrue(neutral.lines(TurnResidualConfig()).single().startsWith("Rock Slide: 0.4% chance to OHKO"))
        assertTrue(boosted.lines(TurnResidualConfig()).single().startsWith("Rock Slide: 6.3% chance to OHKO"))
    }

    @Test
    fun `the calc screen drops engine KO claims the move cannot keep`() {
        fun shown(attacker: String, move: String, hp: Int): Pair<DamageCalculationResponse, DamageCalculationResponse> {
            val raw = engine(attacker, move, snorlaxHp = hp)
            return raw to KoClaims.correct(raw, move, pack, null)
        }
        for ((attacker, move, claim) in listOf(
            Triple("Scyther", "False Swipe", "Leaves at least 1 HP"), Triple("Kangaskhan", "Fake Out", "Single-turn preview only")
        )) {
            val (raw, fixed) = shown(attacker, move, 45)
            assertEquals("guaranteed 2HKO", raw.koChanceText)
            assertEquals(claim, fixed.koChanceText)
            assertFalse(fixed.desc, "HKO" in fixed.desc)
            assertTrue(fixed.desc, "${raw.minDamage}-${raw.maxDamage}" in fixed.desc)
            assertEquals(raw.exactRolls, fixed.exactRolls)
        }
        // Nothing lets False Swipe take the last HP, but a lethal first Fake Out is real.
        assertEquals("Leaves at least 1 HP", shown("Scyther", "False Swipe", 5).second.koChanceText)
        val (lethal, kept) = shown("Kangaskhan", "Fake Out", 5)
        assertEquals("guaranteed OHKO", lethal.koChanceText)
        assertEquals(lethal, kept)
        val (surf, unchanged) = shown("Kangaskhan", "Surf", 45)
        assertEquals("guaranteed 3HKO", surf.koChanceText)
        assertEquals(surf, unchanged)
    }

    /** The PP the Calc screen finds for Rock Slide, held in slot 2 behind an empty slot. */
    private fun calcPp(
        pp: Int, inBattle: Boolean = false, hns: Boolean = false, boxed: Boolean = false, live: LiveBattlerSnapshot? = null
    ): Int? = CalcTabScreenView.resolveDisplayedMoves(
        inBattle = inBattle, isExactHns = hns, isPcBoxHypothetical = boxed, selectedPartySlot = 0,
        attackerMoves = intArrayOf(33, 0, 157, 89), attackerPp = intArrayOf(35, 0, pp, 10), livePlayerBattler = live
    ).single { it.id == 157 }.pp

    private fun live(vararg moves: Int) =
        LiveBattlerSnapshot(status = LiveBattlerStatus.OBSERVED, partySlot = 0, battlersCount = 2, moves = moves.toList())

    @Test
    fun `the calc screen reads PP from the slot that holds the move`() {
        assertEquals(1, calcPp(1))
        assertEquals(0, calcPp(0))
        assertEquals(1, calcPp(1, inBattle = true))
        assertEquals(1, calcPp(1, inBattle = true, hns = true, live = live(33, 0, 157, 89)))
        assertEquals(1, calcPp(1, inBattle = true, live = live(33, 0, 157, 89)))
        // A boxed Pokémon is a hypothetical, and a transformed battler's PP is not the party's.
        assertNull(calcPp(1, boxed = true))
        assertNull(calcPp(1, inBattle = true, live = live(157, 0, 0, 0)))
        // Transform copied the same Rock Slide into the same slot: it has its own 5 PP.
        assertNull(calcPp(1, inBattle = true, live = live(53, 0, 157, 85)))
        // No attacker at all: the benchmark moves have no slot, so no PP.
        assertTrue(CalcTabScreenView.resolveDisplayedMoves(false, false, false, 0, null, null, null).isEmpty())
    }

    @Test
    fun `a transformed attacker keeps none of its party PP`() {
        fun pp(party: IntArray, live: LiveBattlerSnapshot?, hns: Boolean = false, transformed: Boolean = false, inBattle: Boolean = true) =
            CalcTabScreenView.resolveDisplayedMoves(
                inBattle = inBattle, isExactHns = hns, isPcBoxHypothetical = false, selectedPartySlot = 0,
                attackerMoves = party, attackerPp = intArrayOf(9, 1, 0, 0), livePlayerBattler = live, isTransformed = transformed
            ).map { it.id to it.pp }

        // [Transform, Rock Slide] became [Tackle, Rock Slide].
        val ditto = intArrayOf(144, 157, 0, 0)
        val copied = pp(ditto, live(33, 157, 0, 0))
        assertEquals(listOf(33 to null, 157 to null), copied)
        assertEquals(listOf(144 to 9, 157 to 1), pp(ditto, live(144, 157, 0, 0)))

        val raw = engine("Machamp", "Rock Slide", snorlaxHp = 80)
        val copiedPp = copied.last().second
        assertEquals("guaranteed 2HKO", KoClaims.correct(raw, "Rock Slide", pack, copiedPp).koChanceText)
        assertEquals(4, KoPlannerAttack.of(raw, "Rock Slide", pack, copiedPp)!!.turns)

        // Mimic replaces only itself, so the last Rock Slide is still the last one.
        assertEquals(listOf(33 to null, 157 to 1), pp(intArrayOf(102, 157, 0, 0), live(33, 157, 0, 0)))

        // H&S lists the party's moves and reports Transform itself.
        assertEquals(listOf(144 to null, 157 to null), pp(ditto, null, hns = true, transformed = true))
        assertEquals(listOf(144 to 9, 157 to 1), pp(ditto, null, hns = true))
        assertEquals(listOf(144 to 9, 157 to 1), pp(ditto, null, hns = true, transformed = true, inBattle = false))

        fun observed(slot: Int, transformed: Boolean, status: HnsBattlerRuntimeStatus = HnsBattlerRuntimeStatus.OBSERVED) =
            BattlerRuntimeObservation(HnsBattlerRuntimeState(status = status, partySlot = slot, volatileTransformed = transformed))
        assertTrue(PartyMovePp.isObservedTransformed(observed(0, true), 0))
        assertFalse(PartyMovePp.isObservedTransformed(observed(1, true), 0))
        assertFalse(PartyMovePp.isObservedTransformed(observed(0, false), 0))
        assertTrue(PartyMovePp.isObservedTransformed(observed(0, true, HnsBattlerRuntimeStatus.OBSERVED_INVALID), 0))
        assertFalse(PartyMovePp.isObservedTransformed(observed(1, true, HnsBattlerRuntimeStatus.OBSERVED_INVALID), 0))
        assertFalse(PartyMovePp.isObservedTransformed(observed(0, false, HnsBattlerRuntimeStatus.OBSERVED_INVALID), 0))
        assertFalse(PartyMovePp.isObservedTransformed(observed(0, true, HnsBattlerRuntimeStatus.UNAVAILABLE), 0))
        assertFalse(PartyMovePp.isObservedTransformed(null, 0))
    }

    private val ditto = ParsedPokemon(
        isValid = true, isEmpty = false, pid = 1L, tid = 1, sid = 1, nickname = "Ditto", otName = "Test", species = 132,
        heldItem = 0, level = 50, nature = 0, natureName = "Hardy", isShiny = false, abilitySlot = 0, isEgg = false,
        friendship = 70, experience = 125_000L, hpIv = 31, attackIv = 31, defenseIv = 31, speedIv = 31, spAttackIv = 31,
        spDefenseIv = 31, hpEv = 0, attackEv = 0, defenseEv = 0, speedEv = 0, spAttackEv = 0, spDefenseEv = 0,
        moves = intArrayOf(144, 157, 0, 0), pp = intArrayOf(9, 3, 0, 0), currentHp = 100, maxHp = 100, attack = 100,
        defense = 100, speed = 100, spAttack = 100, spDefense = 100, statusCondition = 0L
    )

    private val transformed = BattlerRuntimeObservation(
        HnsBattlerRuntimeState(status = HnsBattlerRuntimeStatus.OBSERVED, partySlot = 0, volatileTransformed = true)
    )

    /** The Calc screen's own attacker for the selected index, as it resolves one without a PC Box pick. */
    private fun calcAttacker(party: List<ParsedPokemon>, slot: Int, inBattle: Boolean, observation: BattlerRuntimeObservation?) =
        CalcParticipantPresenter.attacker(
            party = party, selectedIndex = slot, speciesNameOf = { "Ditto" }, playerBattlerState = observation,
            isExactHns = true, activeBattle = inBattle
        )

    @Test
    fun `the calc benchmark attacker is never the transformed live battler`() {
        val invalid = transformed.copy(state = transformed.state.copy(status = HnsBattlerRuntimeStatus.OBSERVED_INVALID))
        for (observation in listOf(transformed, invalid)) {
            fun unread(attacker: CalcParticipantState) = CalcTabScreenView.areAttackerMovesUnread(true, attacker, observation)
            // No party was read, so index 0 selects the manual benchmark and not live slot 0.
            val benchmark = calcAttacker(emptyList(), 0, true, observation)
            assertEquals(CalcParticipantPresenter.BENCHMARK_ATTACKER, benchmark.species)
            assertFalse(unread(benchmark))
            assertTrue(unread(calcAttacker(listOf(ditto), 0, true, observation)))
            assertFalse(unread(calcAttacker(listOf(ditto, ditto), 1, true, observation)))
        }
    }

    @Test
    fun `the calc screen withholds a live transformed attacker but keeps hypotheticals`() {
        val raw = engine("Machamp", "Rock Slide", snorlaxHp = 80)
        /** The Calc screen's KO plan for Rock Slide; null when it withholds the attacker's moves. */
        fun plan(
            slot: Int = 0, inBattle: Boolean = true, boxed: Boolean = false, observation: BattlerRuntimeObservation? = transformed
        ): KoPlannerAttack? {
            val attacker = if (boxed) {
                val box = PcBoxSlot(0, ditto, nationalDex = 132, abilityId = 7, growthRate = 0)
                CalcParticipantPresenter.pcBoxAttacker(box, "Ditto")!!
            } else {
                calcAttacker(listOf(ditto, ditto), slot, inBattle, observation)
            }
            if (CalcTabScreenView.areAttackerMovesUnread(inBattle, attacker, observation)) return null
            val pp = CalcTabScreenView.resolveDisplayedMoves(
                inBattle = inBattle, isExactHns = true, isPcBoxHypothetical = boxed, selectedPartySlot = slot,
                attackerMoves = ditto.moves, attackerPp = ditto.pp, livePlayerBattler = null,
                isTransformed = PartyMovePp.isObservedTransformed(observation, slot)
            ).single { it.id == 157 }.pp
            return KoPlannerAttack.of(raw, "Rock Slide", pack, pp)
        }

        // The active battler no longer has its party's Rock Slide, and what it copied was not read.
        assertNull(plan())
        // An invalid value in another field does not undo the Transform flag.
        assertNull(plan(observation = transformed.copy(state = transformed.state.copy(status = HnsBattlerRuntimeStatus.OBSERVED_INVALID))))
        // A benched member, a PC Box attacker and the same member after the battle are hypotheticals.
        assertEquals(3, plan(slot = 1)!!.turns)
        assertEquals(4, plan(boxed = true)!!.turns)
        assertEquals(3, plan(inBattle = false)!!.turns)
        // Without Transform the live attacker is planned as before.
        assertEquals(3, plan(observation = transformed.copy(state = transformed.state.copy(volatileTransformed = false)))!!.turns)
        assertEquals(3, plan(observation = null)!!.turns)
    }

    @Test
    fun `the calc screen caps claims and plans at the remaining PP`() {
        val raw = engine("Machamp", "Rock Slide", snorlaxHp = 80)
        assertEquals(51 to 60, raw.minDamage to raw.maxDamage)
        assertEquals("guaranteed 2HKO", raw.koChanceText)
        fun shown(pp: Int?) = KoClaims.correct(raw, "Rock Slide", pack, pp)
        fun attack(pp: Int?) = KoPlannerAttack.of(shown(pp), "Rock Slide", pack, pp)!!

        val lastUse = calcPp(1)
        assertEquals("Only 1 PP left", shown(lastUse).koChanceText)
        assertFalse(shown(lastUse).desc, "HKO" in shown(lastUse).desc)
        assertEquals(1, attack(lastUse).turns)
        assertEquals("Rock Slide: no KO within 1 hit · Only 1 PP left", attack(lastUse).describe(80, 235, TurnResidualConfig()))
        assertEquals("Rock Slide: No PP left", attack(calcPp(0)).describe(80, 235, TurnResidualConfig()))
        assertEquals(raw, shown(calcPp(2)))
        assertEquals(2, attack(calcPp(2)).turns)

        for (unlimited in listOf(calcPp(1, boxed = true), null, calcPp(10))) {
            assertEquals(raw, shown(unlimited))
            assertEquals(4, attack(unlimited).turns)
            assertEquals("Rock Slide: guaranteed 2HKO\nKO by end of turn: T1 0.0% · T2 100.0% · T3 100.0% · T4 100.0%",
                attack(unlimited).describe(80, 235, TurnResidualConfig()))
        }
    }

    @Test
    fun `the shipped bundle's multi-hit totals reach the battle tile`() {
        val raw = engine("Hitmonlee", "Double Kick", snorlaxHp = 60)
        assertTrue(raw.success)
        assertEquals(114 to 136, raw.minDamage to raw.maxDamage)
        assertEquals(listOf(114, 136), raw.range)
        assertEquals("guaranteed OHKO", raw.koChanceText)
        assertTrue("one hit's rolls are not the total's", raw.exactRolls.isEmpty())
        assertEquals(raw, KoClaims.correct(raw, "Double Kick", pack, 1))

        fun tile(attacker: Int, move: String) = BattlePresentationBuilder.build(
            moveInfo = pack.getMoveByName(move)!!, currentPp = 1, attacker = mon(attacker),
            defender = mon(143, currentHp = 60, maxHp = 235), profile = RomHackProfile.DEFAULT_FIRERED,
            attackerStages = StatStages(), defenderStages = StatStages(), calculator = BattleDamageCalculator(::runShippedBundle)
        )
        val doubleKick = tile(106, "Double Kick")
        assertEquals(114 to 136, doubleKick.minDamage to doubleKick.maxDamage)
        assertEquals("114–136 HP · 48–57% · guaranteed OHKO", MoveTileModels.fullDamageText(doubleKick, 235))

        // The engine assumes three hits of a move that may land only two, so its total proves no KO.
        val tripleKick = tile(106, "Triple Kick")
        val assumed = engine("Hitmonlee", "Triple Kick", snorlaxHp = 60)
        assertEquals(listOf(66, 78), assumed.range)
        assertTrue(assumed.isPerHitOnly)
        assertNull(KoPlannerAttack.of(assumed, "Triple Kick", pack, 1))
        assertEquals(com.dualdex.battle.DamageConfidence.UNAVAILABLE, tripleKick.damageConfidence)
        assertTrue(tripleKick.damageRange.isEmpty() && tripleKick.koChanceText.isNullOrBlank())
    }

    @Test
    fun `a malformed multi-hit response is refused`() {
        fun parse(damage: String = "[[57,68],[57,68]]", range: String = "[114,136]", min: String = "[57,68]", max: String = "[57,68]") = parseCalcResponseJson(
            request("Double Kick"),
            """{"success":true,"damage":$damage,"minDamage":$min,"maxDamage":$max,"range":$range,"moveName":"Double Kick"}"""
        )
        assertEquals(114 to 136, parse().let { it.minDamage to it.maxDamage })
        assertEquals(114 to 136, parse(min = "114").let { it.minDamage to it.maxDamage })
        assertEquals(114 to 136, parse(min = "114", max = "136").let { it.minDamage to it.maxDamage })
        val broken = listOf(
            parse(range = "[114]"), parse(range = "[114,137]"), parse(range = "[136,114]"), parse(range = "[114,136.5]"),
            parse(range = "[\"x\",136]"), parse(range = "null"), parse(damage = "[[57,68],[57,\"68\"]]"),
            parse(damage = "[[57,68],[]]"), parse(damage = "[[57,68],68]"), parse(damage = "[]", range = "[0,0]"),
            parse(damage = "null"), parse(damage = "[[-1,68],[58,68]]", range = "[57,136]"),
            // Plain endpoints are held to the same sums.
            parse(min = "114", max = "200", range = "[114,200]"), parse(min = "114", max = "200"), parse(min = "57"),
            parse(min = "100", max = "136"), parse(min = "114", max = "136", range = "[114,200]"), parse(min = "null"),
            parse(min = "[57,67]"), parse(max = "[57,200]"),
            parse(damage = "[68,[57,68]]", min = "114", max = "136")
        )
        for (response in broken) {
            assertFalse(response.success)
            assertEquals("Invalid multi-hit damage", response.error)
        }
    }

    @Test
    fun `battle details drop engine KO claims the move cannot keep`() {
        fun tile(move: String, claim: String) = BattlePresentationBuilder.build(
            moveInfo = pack.getMoveByName(move)!!, currentPp = 10, attacker = mon(68), defender = mon(143),
            profile = RomHackProfile.DEFAULT_FIRERED, attackerStages = StatStages(), defenderStages = StatStages(),
            calculator = BattleDamageCalculator {
                parseCalcResponseJson(it, json(move, "[120]", 120, 120)).copy(koChanceText = claim)
            }
        ).let { MoveTileModels.fullDamageText(it, 200) to it.damageDisplayText }

        for (claim in listOf("guaranteed OHKO", "guaranteed 2HKO")) {
            val (details, line) = tile("False Swipe", claim)
            assertEquals("120–120 HP · 60–60% · Leaves at least 1 HP", details)
            assertEquals("120-120 (Estimate) · Leaves at least 1 HP", line)
        }
        assertEquals("120–120 HP · 60–60% · Single-turn preview only", tile("Fake Out", "guaranteed 2HKO").first)
        assertEquals("120–120 HP · 60–60% · guaranteed OHKO", tile("Fake Out", "guaranteed OHKO").first)
        assertEquals("120–120 HP · 60–60% · guaranteed 2HKO", tile("Rock Slide", "guaranteed 2HKO").first)
    }

    private fun rockSlideTile(pp: Int?, claim: String = "", damage: List<Int> = rockSlide) = BattlePresentationBuilder.build(
        moveInfo = pack.getMoveByName("Rock Slide")!!, currentPp = pp, attacker = mon(68), defender = mon(143),
        profile = RomHackProfile.DEFAULT_FIRERED, attackerStages = StatStages(), defenderStages = StatStages(),
        calculator = BattleDamageCalculator {
            parseCalcResponseJson(it, json("Rock Slide", damage.toString(), damage.first(), damage.last())).copy(koChanceText = claim)
        }
    )

    @Test
    fun `battle details drop engine KO claims the remaining PP cannot reach`() {
        fun claim(pp: Int?, text: String) = rockSlideTile(pp, text).koChanceText
        for (text in listOf("guaranteed 2HKO", "41.4% chance to 2HKO", "guaranteed KO in 2 turns after toxic damage")) {
            assertEquals("No PP left", claim(0, text))
            assertEquals("Only 1 PP left", claim(1, text))
            assertEquals(text, claim(2, text))
            assertEquals("unknown PP sets no limit", text, claim(null, text))
        }
        assertEquals("Only 2 PP left", claim(2, "guaranteed 3HKO"))
        assertEquals("guaranteed OHKO", claim(1, "guaranteed OHKO"))
        assertEquals("No PP left", claim(0, "guaranteed OHKO"))
        assertEquals("", claim(0, ""))
    }

    @Test
    fun `battle plans stop when the PP runs out`() {
        fun plan(pp: Int?, hp: Int, damage: List<Int> = listOf(50)) =
            KoPlannerAttack.of(rockSlideTile(pp, damage = damage), pack)!!.describe(hp, hp, TurnResidualConfig())
        assertEquals("Rock Slide: No PP left", plan(0, 50))
        assertEquals("Rock Slide: guaranteed OHKO · Only 1 PP left", plan(1, 50))
        assertEquals("Rock Slide: 6.3% chance to OHKO · Only 1 PP left", plan(1, 60, rockSlide))
        assertEquals("Rock Slide: no KO within 1 hit · Only 1 PP left", plan(1, 100))
        assertEquals("Rock Slide: guaranteed 2HKO · Only 2 PP left\nKO by end of turn: T1 0.0% · T2 100.0%", plan(2, 100))
        assertEquals("Rock Slide: no KO within 2 hits · Only 2 PP left", plan(2, 101))
        val unlimited = "Rock Slide: guaranteed 2HKO\nKO by end of turn: T1 0.0% · T2 100.0% · T3 100.0% · T4 100.0%"
        for (pp in listOf(4, 10, null)) assertEquals(unlimited, plan(pp, 100))
    }

    @Test
    fun `battle tiles plan with all sixteen engine rolls`() {
        val tile = BattlePresentationBuilder.build(
            moveInfo = pack.getMoveByName("Rock Slide")!!, currentPp = 10, attacker = mon(68), defender = mon(143),
            profile = RomHackProfile.DEFAULT_FIRERED, attackerStages = StatStages(), defenderStages = StatStages(),
            calculator = BattleDamageCalculator { parseCalcResponseJson(it, json("Rock Slide", rockSlide.toString(), 51, 60)) }
        )
        assertRockSlideOdds(KoPlannerAttack.of(tile, pack)!!)
    }

    @Test
    fun `critical rolls keep their whole distribution`() {
        // Doubled rolls are 102..120, and only the 120 KOs from 120 HP: 1/16 * 1/16 on turn one.
        val crits = response(damage = rockSlide.map { it * 2 }.toString(), min = 102, max = 120).exactRolls
        assertEquals(16, crits.size)
        val attack = KoPlannerAttack.of(response(), "Rock Slide", pack, null)!!
        assertEquals(1.0 / 256, plan(attack, 120, CritModel(crits, 1, 16)).ohko!!.toDouble(), 0.0)
    }

    @Test
    fun `one sixteen and other roll counts are parsed and labelled`() {
        assertEquals(listOf(50), response(damage = "50", min = 50, max = 50).exactRolls)
        assertEquals("Damage Rolls (1): [50]", CalcResultPresentation.rollsLine(response(damage = "[50]", min = 50, max = 50)))
        assertTrue(CalcResultPresentation.rollsLine(response()).startsWith("Damage Rolls (16): [51, 51, 52,"))
        assertTrue(CalcResultPresentation.rollsLine(response(damage = (1..39).toList().toString(), min = 1, max = 39))
            .startsWith("Damage Rolls (39): "))
        // A per-hit matrix is not a single-hit distribution.
        val matrix = response("Double Kick", "[$rockSlide,$rockSlide]", 102, 120)
        assertTrue(matrix.success && matrix.damageRolls.isEmpty())
        assertEquals("Damage Rolls: only the total is known, 102 to 120", CalcResultPresentation.rollsLine(matrix))
    }

    @Test
    fun `bare endpoints are shown but never weighted as rolls`() {
        val endpoints = response(damage = null)
        assertEquals(listOf(51, 60), endpoints.damageRolls)
        assertTrue(endpoints.exactRolls.isEmpty())
        assertNull(KoPlannerAttack.of(endpoints, "Rock Slide", pack, null))
        // Equal endpoints leave no doubt about the roll.
        assertEquals(listOf(50, 50), response(damage = null, min = 50, max = 50).exactRolls)
    }

    private fun attack(move: String, pack: GameDataPack = this.pack) =
        KoPlannerAttack.of(response(move, "[50]", 50, 50), move, pack, null)!!

    @Test
    fun `moves whose next hit differs get no multi-turn plan`() {
        val withheld = "Single-turn preview only · move damage varies or is non-repeatable across turns"
        for (move in listOf("Super Fang", "False Swipe", "Fake Out", "Overheat", "Eruption", "Hyper Beam", "Solar Beam",
            "Explosion", "Self-Destruct", "Rollout", "Focus Punch", "Superpower", "Future Sight", "Fissure", "Beat Up")) {
            assertEquals("$move: $withheld", attack(move).describe(100, 100, TurnResidualConfig()))
        }
        for (move in listOf("Super Fang", "False Swipe", "Fake Out", "Overheat", "Eruption", "Draco Meteor", "Hammer Arm",
            "V-create", "Brine", "Phantom Force", "Knock Off", "Last Resort", "Hold Back", "Double Kick")) {
            assertFalse(move, attack(move, HeartAndSoul205DataPack).repeatable)
        }
    }

    @Test
    fun `ordinary attacks stay plannable`() {
        for (move in listOf("Rock Slide", "Surf", "Seismic Toss", "Earthquake", "Double-Edge", "Giga Drain")) {
            assertEquals(move, "guaranteed 2HKO", plan(attack(move), 100).summary)
        }
        for (move in listOf("Surf", "Close Combat", "Night Shade", "Flare Blitz", "Psyshock", "Low Kick", "Foul Play")) {
            assertTrue(move, attack(move, HeartAndSoul205DataPack).repeatable)
        }
    }

    @Test
    fun `a calculator scope or a repeated strike rules out a plan`() {
        val plain = response("Surf", "[50]", 50, 50)
        assertTrue(KoPlannerAttack.of(plain, "Surf", pack, null)!!.repeatable)
        assertFalse(KoPlannerAttack.of(plain.copy(damageScope = "Damaging-turn preview."), "Surf", pack, null)!!.repeatable)
        assertNull(KoPlannerAttack.of(DamageCalculationResponse(success = false), "Surf", pack, null))
        assertNull(KoPlannerAttack.of(response("Surf", "[0]", 0, 0), "Surf", pack, null))
        assertNotNull(KoPlannerAttack.of(plain, "Surf", pack, null))
    }
}
