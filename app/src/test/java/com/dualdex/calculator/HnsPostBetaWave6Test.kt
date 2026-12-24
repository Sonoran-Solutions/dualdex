package com.dualdex.calculator

import com.dualdex.calculator.census.HnsCalcCensusBaseline as Baseline
import com.dualdex.pokemon.hns.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/**
 * Wave 6 H&S 2.0.5: live move-power operands, random-power moves, growing strikes, item-typed and
 * no-item moves, and the hold effects that cannot act between strikes, through the production
 * boundary -> production serializer -> shipped QuickJS bundle.
 *
 * Attacker: Lv50 Machamp. Defender: Blastoise with a party record. Both hold Insomnia. The powers and
 * weights are pinned to executed upstream C in tools/hns-damage-oracle/move_power_evidence.py.
 */
class HnsPostBetaWave6Test {
    private val root = generateSequence(File(checkNotNull(System.getProperty("user.dir")))) { it.parentFile }
        .first { File(it, "ci.sh").isFile }
    private val harmless = listOf(33, 55, 0, 0) // Tackle, Water Gun

    private fun observation(
        attacker: Boolean, ability: String = "Insomnia", item: String? = null,
        types: List<String> = if (attacker) listOf("Fighting") else listOf("Water"),
        edit: (HnsBattlerRuntimeState) -> HnsBattlerRuntimeState = { it }
    ): BattlerRuntimeObservation {
        val itemId = item?.let { checkNotNull(HnsItemRegistry.resolveIdByName(it)) } ?: 0
        return Baseline.observation(
            if (attacker) Baseline.Participant.ATTACKER else Baseline.Participant.DEFENDER,
            if (attacker) 0 else 1, if (attacker) 68 else 9, if (attacker) "Machamp" else "Blastoise", types,
            checkNotNull(HnsAbilityRegistry.classify(ability).abilityId), itemId, ability, Hns205ItemCatalogue.get(itemId), 2
        ).let { o -> o.copy(state = edit(o.state.copy(rawAttack = 140, rawSpAttack = 140, rawDefense = 100,
            rawSpDefense = 100, rawSpeed = 100, hp = 200, maxHp = 200))) }
    }

    private fun build(
        move: String, a: BattlerRuntimeObservation = observation(true), d: BattlerRuntimeObservation = observation(false),
        attackerLevel: Int = 50, defenderLevel: Int = 50,
        record: CalcIvRecord? = Baseline.partyRecord(9, defenderLevel, 1, harmless)
    ): CalcRequestOutcome = CalcRequestBoundary.build(
        Baseline.profile, Baseline.trust,
        attacker = CalcParticipantState(species = "Machamp", level = attackerLevel,
            origin = CalcInputOrigin.LIVE_READ, partySlot = 0),
        defender = CalcParticipantState(species = "Blastoise", level = defenderLevel,
            origin = CalcInputOrigin.LIVE_READ, partySlot = 1, ivRecord = record),
        move = CalcMoveInput(move), field = CalcFieldInput(gameType = "Singles"),
        challengeSettings = Baseline.challengeSettings, playerBattlerState = a, enemyBattlerState = d, activeBattle = true)

    private fun ready(outcome: CalcRequestOutcome) = outcome as? CalcRequestOutcome.Ready
        ?: error("expected Ready: ${(outcome as CalcRequestOutcome.Refused).verdict.blockingLimitations}")

    private fun refused(label: String, outcome: CalcRequestOutcome, vararg expected: CalcLimitation) {
        val r = outcome as? CalcRequestOutcome.Refused ?: error("$label must refuse")
        for (limitation in expected)
            assertTrue("$label: $limitation not in ${r.verdict.blockingLimitations}", limitation in r.verdict.blockingLimitations)
    }

    private fun engine(requests: List<JSONObject>): List<JSONObject> {
        val answers = ArrayList<JSONObject>()
        ShippedBundleStream.run(root, requests.asSequence().map { it.toString() }) { _, answer -> answers += answer }
        assertEquals("one answer per request", requests.size, answers.size)
        return answers
    }

    /** The response the app's own parser and execution gate hand to the screen. */
    private fun shown(outcome: CalcRequestOutcome): DamageCalculationResponse =
        CalcAuthorizedExecution.calculate(ready(outcome).verdict) { request ->
            parseCalcResponseJson(request, engine(listOf(JSONObject(buildCalcRequestJson(request)))).single().toString())
        }.also { assertTrue(it.error, it.success) }

    private fun json(outcome: CalcRequestOutcome) = JSONObject(buildCalcRequestJson(ready(outcome).request))
    private fun result(outcome: CalcRequestOutcome) =
        engine(listOf(json(outcome))).single().also { assertTrue(it.toString(), it.getBoolean("success")) }
    private fun damage(outcome: CalcRequestOutcome): List<Int> =
        result(outcome).getJSONArray("damage").let { a -> List(a.length(), a::getInt) }

    /** Pinned damage arithmetic at Lv50 with 140 offence into 100 defence, no crit. */
    private fun oracle(power: Int, stab: Boolean = false, effectiveness: Double = 1.0): List<Int> {
        fun q12(modifier: Int, value: Int) = (modifier * value + 2047) / 4096
        val base = power * 140 * 22 / 100 / 50 + 2
        return (85..100).map { r ->
            var x = base * r / 100
            if (stab) x = q12(6144, x)
            if (effectiveness != 1.0) x = q12((effectiveness * 4096).toInt(), x)
            x
        }
    }

    private fun user(edit: (HnsBattlerRuntimeState) -> HnsBattlerRuntimeState) = observation(true, edit = edit)

    // ------------------------------------------------------------------ registry

    @Test
    fun `wave 6 registry is exact and unforecastable moves stay refused`() {
        fun category(id: Int) = HnsMoveMechanicsRegistry.classify(id).category
        for (id in listOf(210, 255, 497, 514, 661, 815, 843))
            assertEquals("$id", HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_LIVE_CONDITION, category(id))
        for (id in listOf(217, 222)) assertEquals("$id", HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_RANDOM_POWER, category(id))
        for (id in listOf(167, 741)) assertEquals("$id", HnsMoveMechanicsCategory.ESCALATING_THREE_HIT, category(id))
        for (id in listOf(168, 763)) assertEquals("$id", HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_POST_DAMAGE_EFFECT, category(id))
        assertEquals(HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_SITUATIONAL, category(736))
        for (move in listOf("Counter", "Mirror Coat", "Metal Burst", "Bide", "Beat Up", "Covet", "Surging Strikes",
            "Population Bomb", "Twineedle", "Struggle"))
            refused(move, build(move), CalcLimitation.HNS_MOVE_MECHANICS_NOT_MODELLED)
    }

    // ------------------------------------------------------------------ live counters

    @Test
    fun `counter moves use the observed counter and refuse an unread one`() {
        data class Case(val move: String, val powers: List<Int>, val stab: Boolean = false,
            val bothSides: Boolean = false, val set: (HnsBattlerRuntimeState, Int?) -> HnsBattlerRuntimeState)
        val cases = listOf(
            Case("Fury Cutter", listOf(40, 80, 160, 160, 160, 160)) { s, n -> s.copy(furyCutterCounter = n) },
            Case("Spit Up", listOf(0, 100, 200, 300)) { s, n -> s.copy(stockpileCounter = n) },
            Case("Echoed Voice", listOf(40, 80, 120, 160, 200), bothSides = true) { s, n -> s.copy(echoedVoiceCounter = n) },
            Case("Rage Fist", List(32) { minOf(350, 50 + 50 * it) }) { s, n -> s.copy(timesGotHit = n) })
        for (case in cases) {
            // A battle-global counter is read once per battler, and both reads must agree.
            fun foe(counter: Int?) = observation(false) { if (case.bothSides) case.set(it, counter) else it }
            case.powers.forEachIndexed { counter, power ->
                val answer = result(build(case.move, a = user { case.set(it, counter) }, d = foe(counter)))
                val rolls = answer.getJSONArray("damage").let { a -> List(a.length(), a::getInt) }
                assertEquals("${case.move} at $counter", if (power == 0) List(16) { 0 } else oracle(power), rolls)
                assertEquals("${case.move} at $counter", power, answer.getInt("movePower"))
            }
            refused("${case.move} unread", build(case.move, a = user { case.set(it, null) }, d = foe(null)), CalcLimitation.HNS_MOVE_MECHANICS_NOT_MODELLED)
            refused("${case.move} transformed", build(case.move, a = user { case.set(it, 0).copy(volatileTransformed = true) }))
        }
        assertEquals("Fails: the user has no Stockpile.", shown(build("Spit Up")).damageScope)
    }

    @Test
    fun `Echoed Voice needs both battlers to agree on the battle-global counter`() {
        fun voice(user: Int?, foe: Int?) = build("Echoed Voice", a = user { it.copy(echoedVoiceCounter = user) },
            d = observation(false) { it.copy(echoedVoiceCounter = foe) })
        for ((user, foe) in listOf(null to 4, 4 to null, 4 to 0, 0 to 4, null to null))
            refused("user $user, foe $foe", voice(user, foe), CalcLimitation.HNS_MOVE_MECHANICS_NOT_MODELLED)
        assertEquals(oracle(200), damage(voice(4, 4)))
    }

    @Test
    fun `Rage Fist states its cap from the observed hit count`() {
        val growing = "Counts the hits the user has taken so far; gains 50 BP, up to its 350 BP cap, if it is hit again before it moves."
        val capped = "Counts the hits the user has taken so far; already at its 350 BP cap."
        for ((hits, scope) in listOf(0 to growing, 3 to growing, 5 to growing, 6 to capped, 7 to capped, 31 to capped)) {
            assertEquals("$hits hits", scope, shown(build("Rage Fist", a = user { it.copy(timesGotHit = hits) })).damageScope)
            assertEquals("$hits hits", scope, HnsPostBetaMoveAuthority.damageScopeCaveat(815, hits))
        }
    }

    @Test
    fun `timer moves double only while the observed timer is one`() {
        val set = mapOf<String, (HnsBattlerRuntimeState, Int?) -> HnsBattlerRuntimeState>(
            "Retaliate" to { s, n -> s.copy(retaliateTimer = n) },
            "Stomping Tantrum" to { s, n -> s.copy(stompingTantrumTimer = n) },
            "Temper Flare" to { s, n -> s.copy(stompingTantrumTimer = n) })
        for ((move, edit) in set) {
            val (power, effectiveness) = if (move == "Retaliate") 70 to 1.0 else 75 to (if (move == "Temper Flare") 0.5 else 1.0)
            assertEquals(move, oracle(power, effectiveness = effectiveness), damage(build(move, a = user { edit(it, 0) })))
            assertEquals(move, oracle(power * 2, effectiveness = effectiveness), damage(build(move, a = user { edit(it, 1) })))
            // 2 exists only between the turn that sets it and the next menu, and an unread timer proves nothing.
            for (timer in listOf(2, null)) refused("$move at $timer", build(move, a = user { edit(it, timer) }), CalcLimitation.HNS_MOVE_MECHANICS_NOT_MODELLED)
        }
        // The foe's own timers never reach the user's move.
        assertEquals(oracle(70), damage(build("Retaliate", d = observation(false) { it.copy(retaliateTimer = 1) })))
    }

    @Test
    fun `the counters travel from the native tuple to the request`() {
        val raw = IntArray(208).apply {
            this[0] = 2; this[47] = 1
            this[182] = 1; this[183] = 70
            this[184] = 1; for (i in 0..3) { this[185 + i] = listOf(33, 376, 0, 0)[i]; this[189 + i] = listOf(35, 2, 0, 0)[i] }
            this[193] = 1; this[194] = 2; this[195] = 5
            this[196] = 1; this[197] = 31
            this[198] = 1; this[199] = 1; this[200] = 1; this[201] = 2; this[202] = 1; this[203] = 4
            this[204] = 1; this[205] = 2; this[206] = 1; this[207] = 1
        }
        val live = HnsBattlerRuntimeState.fromNativeArray(raw)
        assertEquals(70, live.friendship)
        assertEquals(listOf(33, 376, 0, 0) to listOf(35, 2, 0, 0), live.moves to live.pp)
        assertEquals(listOf(2, 5, 31, 1, 2, 4), listOf(live.stockpileCounter, live.furyCutterCounter, live.timesGotHit,
            live.stompingTantrumTimer, live.retaliateTimer, live.echoedVoiceCounter))
        fun fields(tuple: IntArray) = HnsBattlerRuntimeState.fromNativeArray(tuple).let { s ->
            listOf(s.friendship, s.moves, s.pp, s.stockpileCounter, s.furyCutterCounter, s.timesGotHit,
                s.stompingTantrumTimer, s.retaliateTimer, s.echoedVoiceCounter, s.battlerWithSureHit, s.usedMicleBerry) }
        assertEquals(listOf<Any?>(2, true), fields(raw).takeLast(2))
        assertEquals("a shorter tuple proves nothing", List(11) { null }, fields(raw.copyOf(182)))
        assertEquals("the 204-word tuple carries no accuracy operand", fields(raw).take(9) + listOf(null, null), fields(raw.copyOf(204)))
        for (flag in listOf(182, 184, 193, 196, 198, 200, 202, 204, 206)) {
            val before = fields(raw); val after = fields(raw.copyOf().also { it[flag] = 0 })
            val lost = before.indices.filter { after[it] == null }
            assertEquals("flag $flag", mapOf(182 to listOf(0), 184 to listOf(1, 2), 193 to listOf(3, 4), 196 to listOf(5),
                198 to listOf(6), 200 to listOf(7), 202 to listOf(8), 204 to listOf(9), 206 to listOf(10)).getValue(flag), lost)
        }
        for ((slot, bad, field) in listOf(Triple(183, 256, 0), Triple(185, HnsGroupDLayout.MOVES_COUNT, 1), Triple(189, 256, 2),
            Triple(194, 4, 3), Triple(195, 6, 4), Triple(197, 32, 5), Triple(199, 3, 6), Triple(201, 3, 7), Triple(203, 5, 8),
            Triple(205, 5, 9), Triple(207, 2, 10)))
            assertNull("slot $slot out of domain", fields(raw.copyOf().also { it[slot] = bad })[field])
        val request = ready(build("Fury Cutter", a = user { it.copy(furyCutterCounter = 1, stockpileCounter = 2, timesGotHit = 3,
            stompingTantrumTimer = 0, retaliateTimer = 1, echoedVoiceCounter = 4, battlerWithSureHit = 2, usedMicleBerry = true) },
            d = observation(false) { it.copy(echoedVoiceCounter = 4) })).request.hnsLiveBattleState!!
        assertEquals(listOf(2, 1, 3, 0, 1, 4), listOf(request.attackerStockpileCounter, request.attackerFuryCutterCounter,
            request.attackerTimesGotHit, request.attackerStompingTantrumTimer, request.attackerRetaliateTimer, request.echoedVoiceCounter))
        assertEquals("the foe is battler 1", true to true, request.attackerSureHitOnDefender to request.attackerUsedMicleBerry)
        for ((target, expected) in listOf(0 to false, 1 to false, 3 to false, null to null))
            assertEquals("$target", expected, ready(build("Tackle", a = user { it.copy(battlerWithSureHit = target) }))
                .request.hnsLiveBattleState!!.attackerSureHitOnDefender)
    }

    // ------------------------------------------------------------------ random power

    @Test
    fun `Magnitude and Present show the exact weighted distribution and say so`() {
        val tiers = mapOf(
            "Magnitude" to listOf(10 to 1, 30 to 2, 50 to 4, 70 to 6, 90 to 4, 110 to 2, 150 to 1),
            "Present" to listOf(40 to 51, 80 to 38, 120 to 13))
        for ((move, weights) in tiers) {
            val answer = shown(build(move))
            assertEquals(move, weights.flatMap { (power, weight) -> oracle(power).flatMap { roll -> List(weight) { roll } } }.sorted(),
                damage(build(move)))
            assertEquals(oracle(weights.first().first).first() to oracle(weights.last().first).last(), answer.minDamage to answer.maxDamage)
            assertEquals(HnsPostBetaMoveAuthority.damageScopeCaveat(checkNotNull(HeartAndSoul205DataPack.getMoveByName(move)).id), answer.damageScope)
            assertTrue(answer.damageScope!!, answer.damageScope!!.startsWith("Random power: "))
        }
        assertEquals("an immune target takes nothing", 0,
            result(build("Magnitude", d = observation(false, types = listOf("Flying")))).getInt("maxDamage"))
        // Digging doubles Magnitude and shields it from everything else, so a hidden target refuses.
        for (state in 1..6) refused("semi $state", build("Magnitude", d = observation(false) { it.copy(volatileSemiInvulnerable = state) }))
        val grassy: (HnsBattlerRuntimeState) -> HnsBattlerRuntimeState = { it.copy(fieldStatuses = 0x40) }
        for (value in listOf(null, JSONObject.NULL, "0", 64.5, -1, 0x1000, 0x140, 4294967296L)) {
            val request = json(build("Magnitude", a = observation(true, edit = grassy), d = observation(false, edit = grassy)))
            request.getJSONObject("field").put("hnsFieldStatuses", value) // null removes the member
            assertFalse("field word $value", engine(listOf(request)).single().getBoolean("success"))
        }
        assertEquals("Grassy Terrain halves it", oracle(5).first() to oracle(75).last(),
            result(build("Magnitude", a = observation(true, edit = grassy), d = observation(false, edit = grassy)))
                .let { it.getInt("minDamage") to it.getInt("maxDamage") })
    }

    // ------------------------------------------------------------------ growing strikes

    @Test
    fun `Triple Kick and Triple Axel show each strike's own power`() {
        for ((move, power, stab, effectiveness) in listOf(
            listOf("Triple Kick", 10, true, 1.0), listOf("Triple Axel", 20, false, 0.5))) {
            val strikes = (1..3).map { oracle(it * power as Int, stab as Boolean, effectiveness as Double) }
            val sequence = checkNotNull(shown(build(move as String)).repeatedStrike)
            assertEquals(strikes, listOf(sequence.firstStrikeRolls) + sequence.laterStrikeRolls)
            // Each strike rolls accuracy again, so the move can end after one, two or three.
            assertEquals(listOf(1, 2, 3), sequence.nominalCounts)
            for (total in sequence.totals) {
                val hits = strikes.take(total.nominalCount)
                assertEquals(minOf(200, hits.sumOf { it.first() }) to minOf(200, hits.sumOf { it.last() }), total.minHpLoss to total.maxHpLoss)
            }
            for (sure in listOf(observation(true, "Skill Link"), observation(true, item = "Loaded Dice")))
                assertEquals(listOf(3), checkNotNull(shown(build(move, a = sure)).repeatedStrike).nominalCounts)
            refused("$move into Rocky Helmet", build(move, d = observation(false, item = "Rocky Helmet")))
            refused("$move while Beak Blast charges", build(move, d = observation(false) { it.copy(chosenMove = 653) }))
        }
    }

    /** Lowest and highest HP loss of all three strikes, from the reference arithmetic. */
    private val growingTotals = listOf(Triple("Triple Kick", true, 1.0), Triple("Triple Axel", false, 0.5))
        .mapIndexed { index, (move, stab, effectiveness) ->
            val strikes = (1..3).map { oracle(it * 10 * (index + 1), stab, effectiveness) }
            move to (strikes.sumOf { it.first() } to strikes.sumOf { it.last() })
        }.toMap()

    private fun assertCounts(label: String, move: String, counts: List<Int>, a: BattlerRuntimeObservation, d: BattlerRuntimeObservation) {
        val answer = shown(build(move, a = a, d = d))
        val sequence = checkNotNull(answer.repeatedStrike) { label }
        assertEquals("$move $label", counts, sequence.nominalCounts)
        assertEquals("$move $label", counts, sequence.totals.map { it.nominalCount })
        if (counts == listOf(3))
            assertEquals("$move $label", growingTotals.getValue(move), answer.minDamage to answer.maxDamage)
    }

    @Test
    fun `strikes that cannot miss never show a one-hit or two-hit outcome`() {
        val three = listOf(3)
        val any = listOf(1, 2, 3)
        val gravity: (HnsBattlerRuntimeState) -> HnsBattlerRuntimeState = { it.copy(fieldStatuses = 0x20) }
        fun stages(accuracy: Int = 0, evasion: Int = 0) = listOf(0, 0, 0, 0, 0, 0, accuracy, evasion)
        for (move in growingTotals.keys) {
            assertCounts("No Guard", move, three, observation(true, "No Guard"), observation(false))
            assertCounts("Gravity", move, three, observation(true, edit = gravity), observation(false, edit = gravity))
            // Gravity multiplies by 5/3: 67 becomes 111, 54 becomes 90, and evasion +2 is 90 as well.
            for ((accuracy, evasion, counts) in listOf(Triple(-1, 0, three), Triple(-2, 0, any), Triple(0, 2, any), Triple(6, 6, three)))
                assertCounts("Gravity at $accuracy/$evasion", move, counts,
                    observation(true) { gravity(it).copy(statStages = stages(accuracy = accuracy)) },
                    observation(false) { gravity(it).copy(statStages = stages(evasion = evasion)) })
            assertCounts("accuracy +1", move, three, user { it.copy(statStages = stages(accuracy = 1)) }, observation(false))
            assertCounts("evasion -2 (Sweet Scent)", move, three, observation(true), observation(false) { it.copy(statStages = stages(evasion = -2)) })
            assertCounts("evasion +1", move, any, observation(true), observation(false) { it.copy(statStages = stages(evasion = 1)) })
            assertCounts("Wide Lens (99%)", move, any, observation(true, item = "Wide Lens"), observation(false))
            assertCounts("a used Micle Berry (108%)", move, three, user { it.copy(usedMicleBerry = true) }, observation(false))
            assertCounts("Lock-On", move, three, user { it.copy(battlerWithSureHit = 2, statStages = stages(accuracy = -6)) }, observation(false))
            assertCounts("Lock-On on another battler", move, any, user { it.copy(battlerWithSureHit = 1) }, observation(false))

            for ((label, outcome) in listOf(
                "unread Lock-On" to build(move, a = user { it.copy(battlerWithSureHit = null) }),
                "unread Micle Berry" to build(move, a = user { it.copy(usedMicleBerry = null) }),
                // 90% or 108%, depending on whether the target has already moved.
                "Zoom Lens" to build(move, a = observation(true, item = "Zoom Lens"))))
                refused("$move $label", outcome, CalcLimitation.HNS_REPEATED_STRIKE_STATE_UNKNOWN)
            // No reviewed proof that nothing changes between strikes, so these refuse rather than show 1-3 hits.
            for (ability in listOf("Compound Eyes", "Victory Star"))
                refused("$move with $ability", build(move, a = observation(true, ability)))
            refused("$move into No Guard", build(move, d = observation(false, "No Guard")))
            refused("$move into Bright Powder", build(move, d = observation(false, item = "Bright Powder")))
        }
        // The reviewed reproduction: 120 Attack, no STAB. It used to read 5-36 and 5-33.
        for ((move, range) in listOf("Triple Kick" to (29 to 36), "Triple Axel" to (28 to 33)))
            for ((ability, word) in listOf("No Guard" to 0, "Insomnia" to 0x20)) {
                val answer = shown(build(move,
                    a = observation(true, ability, types = listOf("Normal")) { it.copy(rawAttack = 120, fieldStatuses = word) },
                    d = observation(false) { it.copy(fieldStatuses = word) }))
                assertEquals("$move $ability", range, answer.minDamage to answer.maxDamage)
            }
        // A sure hit never excuses an unread operand, at the boundary or in the engine.
        for (move in growingTotals.keys) {
            fun noGuard(edit: (HnsBattlerRuntimeState) -> HnsBattlerRuntimeState) = observation(true, "No Guard", edit = edit)
            for ((label, outcome) in listOf(
                "unread Micle Berry" to build(move, a = noGuard { it.copy(usedMicleBerry = null) }),
                "unread Lock-On" to build(move, a = noGuard { it.copy(battlerWithSureHit = null) }),
                "unread stages" to build(move, a = noGuard { it.copy(statStages = emptyList()) }),
                "fog" to build(move, a = noGuard { it.copy(battleWeather = 1 shl 8) }, d = observation(false) { it.copy(battleWeather = 1 shl 8) })))
                refused("$move, No Guard, $label", outcome, CalcLimitation.HNS_REPEATED_STRIKE_STATE_UNKNOWN)
            for (ability in listOf("Insomnia", "No Guard", "Skill Link"))
                refused("$move, $ability, into Glaive Rush",
                    build(move, a = observation(true, ability), d = observation(false) { it.copy(volatileGlaiveRush = true) }),
                    CalcLimitation.HNS_REPEATED_STRIKE_STATE_UNKNOWN, CalcLimitation.HNS_GLAIVE_RUSH_ACTIVE_NOT_MODELLED)
        }
        fun boosted(edit: (JSONObject) -> Unit) = engine(listOf(json(build("Triple Kick",
            a = observation(true, "No Guard", types = listOf("Normal")) { it.copy(rawAttack = 120, statStages = listOf(0, 2, 0, 0, 0, 0, 0, 0)) }
        )).also(edit))).single()
        assertEquals("+2 Attack", 57 to 68, boosted { }.let { it.getInt("minDamage") to it.getInt("maxDamage") })
        for ((label, edit) in listOf<Pair<String, (JSONObject) -> Unit>>(
            "stages" to { it.getJSONObject("attacker").remove("statStages") },
            "Micle Berry" to { it.getJSONObject("attacker").remove("hnsUsedMicleBerry") },
            "fog" to { it.getJSONObject("field").put("hnsWeatherWord", 256) },
            "Glaive Rush" to { it.getJSONObject("defender").put("hnsGlaiveRush", true) }))
            assertFalse("engine, No Guard, $label", boosted(edit).getBoolean("success"))
        assertCounts("Zoom Lens in Gravity", "Triple Kick", three, observation(true, item = "Zoom Lens", edit = gravity), observation(false, edit = gravity))
    }

    @Test
    fun `the count authority treats No Guard on either side as three sure strikes`() {
        val request = ready(build("Triple Kick")).request
        val live = request.hnsLiveBattleState!!
        val noGuard = 99
        fun mode(edited: DamageCalculationRequest) = HnsRepeatedStrikeCountAuthority.forRequest(edited).let { it.mode to it.nominalCounts }
        val sure = HnsRepeatedStrikeCountAuthority.Mode.SURE_HIT to listOf(3)
        assertEquals(HnsRepeatedStrikeCountAuthority.Mode.ACCURACY_PER_STRIKE to listOf(1, 2, 3), mode(request))
        assertEquals(sure, mode(request.copy(attacker = request.attacker.copy(abilityId = noGuard))))
        val target = request.copy(defender = request.defender.copy(abilityId = noGuard))
        assertEquals(sure, mode(target))
        assertEquals("No Guard is not breakable", sure, mode(target.copy(attacker = request.attacker.copy(abilityId = 104))))
        // Neutralizing Gas removes an unshielded No Guard, so the strikes can miss again.
        val gas = target.copy(attacker = request.attacker.copy(abilityId = 256), hnsLiveBattleState = live.copy(attackerNeutralizingGas = true))
        assertEquals(HnsRepeatedStrikeCountAuthority.Mode.ACCURACY_PER_STRIKE to listOf(1, 2, 3), mode(gas))
        // Neither No Guard, Lock-On, Skill Link nor Loaded Dice excuses an unread operand, fog or Glaive Rush.
        val dice = ready(build("Triple Kick", a = observation(true, item = "Loaded Dice"))).request
        val lockOn = request.copy(hnsLiveBattleState = live.copy(attackerSureHitOnDefender = true))
        assertEquals(sure, mode(lockOn))
        for (context in listOf(request, target, lockOn, dice, request.copy(attacker = request.attacker.copy(abilityId = noGuard)),
            request.copy(attacker = request.attacker.copy(abilityId = 92)))) for ((label, state) in context.hnsLiveBattleState!!.let { live -> listOf(
            "Micle Berry" to live.copy(attackerUsedMicleBerry = null), "active Glaive Rush" to live.copy(defenderGlaiveRush = true),
            "weather" to live.copy(weatherObserved = false), "fog" to live.copy(weatherWord = 1 shl 8),
            "field" to live.copy(fieldStatuses = null), "Glaive Rush" to live.copy(defenderGlaiveRush = null),
            "user stages" to live.copy(attackerStatStages = null), "target stages" to live.copy(defenderStatStages = null)) })
            assertEquals(label, null to null, mode(context.copy(hnsLiveBattleState = state)))
        for (ability in listOf(14, 35, 109, 162, 247, 300))
            assertEquals("user $ability", null to null, mode(request.copy(attacker = request.attacker.copy(abilityId = ability))))
        for (ability in listOf(8, 77, 81, 109))
            assertEquals("target $ability", null to null, mode(request.copy(defender = request.defender.copy(abilityId = ability))))
    }

    @Test
    fun `an answer whose strikes do not add up is not shown`() {
        val verdict = ready(build("Triple Kick")).verdict
        fun tampered(edit: (JSONObject) -> Unit) = CalcAuthorizedExecution.calculate(verdict) { request ->
            parseCalcResponseJson(request, engine(listOf(JSONObject(buildCalcRequestJson(request)))).single().also(edit).toString())
        }
        assertTrue(tampered { }.success)
        val sequence: (JSONObject) -> JSONObject = { it.getJSONObject("repeatedStrike") }
        for ((label, edit) in listOf<Pair<String, (JSONObject) -> Unit>>(
            "missing later strikes" to { sequence(it).remove("laterStrikeRolls") },
            "one later strike" to { sequence(it).getJSONArray("laterStrikeRolls").remove(1) },
            "short strike" to { sequence(it).getJSONArray("laterStrikeRolls").getJSONArray(0).remove(3) },
            "raised strike" to { sequence(it).getJSONArray("laterStrikeRolls").getJSONArray(1).put(15, 190) }))
            assertFalse(label, tampered(edit).success)
    }

    // ------------------------------------------------------------------ item moves

    @Test
    fun `Poltergeist reads whether the foe holds anything`() {
        assertEquals(oracle(110), damage(build("Poltergeist", d = observation(false, item = "Leftovers"))))
        // The check reads the raw item, so Embargo does not save the target.
        assertEquals(oracle(110), damage(build("Poltergeist", d = observation(false, item = "Leftovers") { it.copy(volatileEmbargo = true) })))
        val empty = shown(build("Poltergeist"))
        assertEquals(0 to 0, empty.minDamage to empty.maxDamage)
        assertEquals("Fails: the target holds no item.", empty.damageScope)
        refused("unread foe item", build("Poltergeist", d = observation(false) { it.copy(itemId = null) }),
            CalcLimitation.HNS_ITEM_DEPENDENT_MOVE_NOT_MODELLED)
    }

    @Test
    fun `item-typed moves follow the held item and stay Normal without one`() {
        for ((move, power) in listOf("Judgment" to 100, "Techno Blast" to 120, "Multi-Attack" to 120)) {
            assertEquals(move, oracle(power), damage(build(move)))
            assertEquals("$move with another item", oracle(power), damage(build(move, a = observation(true, item = "Leftovers"))))
            refused("$move unread item", build(move, a = user { it.copy(itemId = null) }), CalcLimitation.HNS_ITEM_DEPENDENT_MOVE_NOT_MODELLED)
        }
        val fire = result(build("Judgment", a = observation(true, item = "Flame Plate")))
        assertEquals("Fire", fire.getString("moveType"))
        // The plate also boosts its own type by 20%.
        assertEquals(oracle(120, effectiveness = 0.5), fire.getJSONArray("damage").let { a -> List(a.length(), a::getInt) })
        assertEquals("Embargo removes the type and the boost", oracle(100),
            damage(build("Judgment", a = observation(true, item = "Flame Plate") { it.copy(volatileEmbargo = true) })))
        for ((label, edit) in listOf<Pair<String, (JSONObject) -> Unit>>(
            "missing item type" to { it.remove("hnsItemType") }, "other item type" to { it.put("hnsItemType", "Water") },
            "array item type" to { it.put("hnsItemType", org.json.JSONArray(listOf("Fire"))) },
            "missing boost" to { it.remove("hnsHoldEffectParam") }, "100% boost" to { it.put("hnsHoldEffectParam", 100) })) {
            // An immune target must not turn a malformed Plate into a calculated zero.
            for (ability in listOf("Insomnia", "Flash Fire")) {
                val request = json(build("Judgment", a = observation(true, item = "Flame Plate"), d = observation(false, ability)))
                edit(request.getJSONObject("attacker"))
                assertFalse("$label into $ability", engine(listOf(request)).single().getBoolean("success"))
            }
        }
        assertEquals("Flash Fire absorbs a valid Plate's Judgment", 0,
            result(build("Judgment", a = observation(true, item = "Flame Plate"), d = observation(false, "Flash Fire"))).getInt("maxDamage"))
        assertEquals("a plate means nothing to Techno Blast", oracle(120), damage(build("Techno Blast", a = observation(true, item = "Flame Plate"))))
    }

    @Test
    fun `Fling and Natural Gift without a usable item are exact failures`() {
        for (move in listOf("Fling", "Natural Gift")) {
            for ((scope, outcome) in listOf(
                "Fails: the user holds no item." to build(move),
                "Fails: the user cannot use its held item." to build(move, a = observation(true, "Klutz", "Cheri Berry")),
                "Fails: the user cannot use its held item." to build(move, a = observation(true, item = "Cheri Berry") { it.copy(volatileEmbargo = true) }))) {
                assertFalse("an exact zero is not an estimate", ready(outcome).verdict.isCaveatedEstimate)
                val answer = shown(outcome)
                assertEquals(move, 0 to 0, answer.minDamage to answer.maxDamage)
                assertEquals(scope, answer.damageScope)
                // GetDynamicMoveType reads the raw Cheri Berry whether or not it can be used.
                if (move == "Natural Gift") assertEquals(scope, if ("holds no" in scope) "Normal" else "Fire", answer.moveType)
            }
            refused("$move unread item", build(move, a = user { it.copy(itemId = null) }), CalcLimitation.HNS_ITEM_DEPENDENT_MOVE_NOT_MODELLED)
        }
    }

    @Test
    fun `ordinary-damage additions match their pinned power`() {
        assertEquals(oracle(60), damage(build("Thief")))
        assertEquals(oracle(150, effectiveness = 2.0), damage(build("Chloroblast")))
        val lashOut = shown(build("Lash Out"))
        assertEquals(oracle(75).first() to oracle(75).last(), lashOut.minDamage to lashOut.maxDamage)
        assertEquals("Base hit (75 BP). Doubles to 150 BP if the user's stats were lowered this turn.", lashOut.damageScope)
    }

    // ------------------------------------------------------------------ hold effects between strikes

    @Test
    fun `reactive items block a sequence only on the side they can act for`() {
        for (move in listOf("Bullet Seed", "Double Kick")) {
            for (item in listOf("Leftovers", "Focus Sash", "Quick Claw", "Weakness Policy", "Lucky Egg"))
                assertTrue("$move holding $item", shown(build(move, a = observation(true, item = item))).success)
            for (item in listOf("Leftovers", "Quick Claw", "Lucky Egg"))
                assertTrue("$move into $item", shown(build(move, d = observation(false, item = item))).success)
            for (item in listOf("King's Rock", "Razor Fang", "Oran Berry", "Lum Berry", "White Herb"))
                refused("$move holding $item", build(move, a = observation(true, item = item)))
            for (item in listOf("Focus Sash", "Focus Band", "Weakness Policy", "Rocky Helmet", "Oran Berry", "Lum Berry",
                "Occa Berry", "Air Balloon", "Sticky Barb"))
                refused("$move into $item", build(move, d = observation(false, item = item)))
        }
    }

    /** The policy and the engine keep separate copies of the rule, so every item must agree on both sides. */
    @Test
    fun `every item the policy admits for a sequence calculates in the shipped engine`() {
        val names = (1..Hns205ItemCatalogue.ITEM_ID_MAX).mapNotNull(Hns205ItemCatalogue::get)
        val outcomes = names.flatMap { item ->
            fun side(attacker: Boolean) = observation(attacker).let { o -> o.copy(state = o.state.copy(itemId = item.itemId), itemIdentity = item) }
            listOf("${item.sourceName} attacker" to build("Bullet Seed", a = side(true)), "${item.sourceName} target" to build("Bullet Seed", d = side(false)))
        }
        val admitted = outcomes.mapNotNull { (label, outcome) -> (outcome as? CalcRequestOutcome.Ready)?.let { label to json(it) } }
        assertTrue("${admitted.size} of ${outcomes.size}", admitted.size > 400 && admitted.size < outcomes.size)
        val failures = admitted.zip(engine(admitted.map { it.second })).filterNot { it.second.getBoolean("success") }
        assertEquals(failures.take(5).joinToString { "${it.first.first}: ${it.second.optString("error")}" }, 0, failures.size)
    }
}
