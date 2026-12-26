package com.dualdex.calculator

import com.dualdex.calculator.census.HnsCalcCensusBaseline as Baseline
import com.dualdex.pokemon.hns.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/**
 * Wave 5 H&S 2.0.5: one-hit KO moves, Psywave and multi-strike sequence stability, through the
 * production boundary -> production serializer -> shipped QuickJS bundle.
 *
 * Attacker: Lv50 Machamp. Defender: Blastoise with a party record. Both hold Insomnia. The numbers of the
 * KO moves and Psywave are pinned to executed upstream C in tools/hns-damage-oracle/fixed_damage_evidence.py.
 */
class HnsPostBetaWave5Test {
    private val root = generateSequence(File(checkNotNull(System.getProperty("user.dir")))) { it.parentFile }
        .first { File(it, "ci.sh").isFile }
    private val ohkoMoves = listOf("Guillotine", "Horn Drill", "Fissure", "Sheer Cold")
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

    // ------------------------------------------------------------------ policy and engine agree

    /** The two gates are written separately; a move only one of them admits shows an error instead of a number. */
    @Test
    fun `every move the policy admits on a neutral matchup calculates in the shipped engine`() {
        val catalogue = JSONObject(File(root, "tools/calc-bundler/hns_move_names.json").readText())
        val admitted = catalogue.keys().asSequence().map(catalogue::getString).toList()
            .mapNotNull { name -> (build(name) as? CalcRequestOutcome.Ready)?.let { name to json(it) } }
        assertTrue("${admitted.size}", admitted.size > 450)
        val failures = admitted.zip(engine(admitted.map { it.second })).filterNot { it.second.getBoolean("success") }
        assertEquals(failures.joinToString { "${it.first.first}: ${it.second.optString("error")}" }, 0, failures.size)
    }

    @Test
    fun `Fake Out and Razor Wind calculate with a flag the generated table cannot resolve`() {
        assertTrue(damage(build("Fake Out")).first() > 0)
        assertTrue(damage(build("Razor Wind")).first() > 0)
        // B_UPDATED_MOVE_DATA = GEN_LATEST makes Fake Out a contact move, so Fluffy halves it (UQ4.12, half-down).
        assertEquals(damage(build("Fake Out")).map { (2048 * it + 2047) / 4096 },
            damage(build("Fake Out", d = observation(false, "Fluffy"))))
        refused("Razor Wind into Wind Rider", build("Razor Wind", d = observation(false, "Wind Rider")))
        val forged = json(build("Razor Wind")).apply { getJSONObject("defender").put("ability", "Wind Rider") }
        val known = json(build("Fake Out")).apply { getJSONObject("move").put("hnsUnknownContact", false) }
        for (answer in engine(listOf(forged, known))) assertFalse(answer.toString(), answer.getBoolean("success"))
    }

    // ------------------------------------------------------------------ one-hit KO moves

    @Test
    fun `one-hit KO moves deal exactly the current HP and say what the number is conditional on`() {
        for (move in ohkoMoves) {
            assertEquals(HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_FIXED_DAMAGE,
                HnsMoveMechanicsRegistry.classify(checkNotNull(HeartAndSoul205DataPack.getMoveByName(move)).id).category)
            for (hp in listOf(1, 137, 200)) {
                val answer = result(build(move, d = observation(false) { it.copy(hp = hp) }))
                assertEquals(move, hp to hp, answer.getInt("minDamage") to answer.getInt("maxDamage"))
                val scope = answer.getString("damageScope")
                assertTrue(scope, scope.startsWith("If the hit succeeds") && scope.contains("not protected by a survival effect"))
                assertTrue(scope, scope.contains("Accuracy is usually low and is not included"))
                // The denominator is the observed maximum, never the one rebuilt from assumed IVs and EVs.
                assertEquals(move, 200, answer.getInt("defenderMaxHP"))
                val percent = String.format(java.util.Locale.ROOT, "%.1f", hp / 2.0)
                assertTrue(answer.getString("desc"), answer.getString("desc").endsWith("$hp-$hp ($percent - $percent%)"))
            }
            for (noGuard in listOf(build(move, a = observation(true, "No Guard")), build(move, d = observation(false, "No Guard")))) {
                val answer = result(noGuard)
                assertEquals(200, answer.getInt("minDamage"))
                assertFalse(answer.getString("damageScope"), answer.getString("damageScope").contains("Accuracy is"))
            }
            // No stat, item or power modifier reaches the fixed value.
            assertEquals(move, List(16) { 200 }, damage(build(move, a = observation(true, "Technician", "Life Orb"))))
        }
    }

    @Test
    fun `one-hit KO moves fail exactly against level, Sturdy and type immunity`() {
        for (move in ohkoMoves) {
            assertEquals(move, List(16) { 0 }, damage(build(move, defenderLevel = 51)))
            assertEquals(move, List(16) { 200 }, damage(build(move, attackerLevel = 51)))
            for (hp in listOf(100, 200)) {
                val sturdy = build(move, d = observation(false, "Sturdy") { it.copy(hp = hp) })
                assertFalse("an exact zero is not an estimate", ready(sturdy).verdict.isCaveatedEstimate)
                val answer = result(sturdy)
                assertEquals(0, answer.getInt("maxDamage"))
                assertEquals("Sturdy", answer.getJSONArray("immunityCauses").getJSONObject(0).getString("name"))
            }
            assertEquals("$move Mold Breaker", List(16) { 200 },
                damage(build(move, a = observation(true, "Mold Breaker"), d = observation(false, "Sturdy"))))
            assertEquals("$move Ability Shield", List(16) { 0 }, damage(build(move,
                a = observation(true, "Mold Breaker"), d = observation(false, "Sturdy", "Ability Shield"))))
        }
        for ((move, type) in listOf("Guillotine" to "Ghost", "Horn Drill" to "Ghost", "Fissure" to "Flying", "Sheer Cold" to "Ice"))
            assertEquals("$move into $type", 0, damage(build(move, d = observation(false, types = listOf(type)))).last())
    }

    /** Iron Ball removes only the Flying immunity (src/battle_util.c:8410); level and Sturdy still decide the KO. */
    @Test
    fun `Fissure into a grounded Flying target still obeys level and Sturdy`() {
        fun fissure(level: Int, ability: String, item: String? = "Iron Ball") =
            build("Fissure", d = observation(false, ability, item, listOf("Flying")), defenderLevel = level)
        assertEquals(List(16) { 0 }, damage(fissure(51, "Insomnia")))
        assertEquals(List(16) { 0 }, damage(fissure(50, "Sturdy")))
        assertEquals(List(16) { 0 }, damage(fissure(51, "Sturdy")))
        assertEquals(List(16) { 200 }, damage(fissure(50, "Insomnia")))
        assertEquals("without the item", List(16) { 0 }, damage(fissure(50, "Insomnia", null)))
        assertEquals(listOf("higher-level target", "Sturdy"), shown(fissure(51, "Sturdy")).immunityCauses.map { it.name })
    }

    @Test
    fun `an absent or impossible level is refused instead of becoming level 50`() {
        val requests = listOf("Guillotine", "Psywave", "Tackle").flatMap { move ->
            listOf("attacker", "defender").flatMap { side ->
                listOf(null, JSONObject.NULL, 0, -1, 101, 50.5, "50").map { level ->
                    json(build(move)).apply { getJSONObject(side).put("level", level) }
                }
            }
        }
        for (answer in engine(requests)) {
            assertFalse(answer.toString(), answer.getBoolean("success"))
            assertTrue(answer.toString(), answer.getString("error").contains("level must be an integer from 1 to 100"))
        }
    }

    @Test
    fun `one-hit KO moves refuse unread operands`() {
        for (move in ohkoMoves) {
            refused("$move HP", build(move, d = observation(false) { it.copy(hpObserved = false) }))
            refused("$move foe ability", build(move, d = observation(false) { it.copy(abilityId = null) }))
        }
        val base = json(build("Fissure"))
        fun forged(edit: JSONObject.() -> Unit) = JSONObject(base.toString()).apply(edit)
        for (answer in engine(listOf(
            forged { getJSONObject("defender").remove("hpAtHit") },
            forged { getJSONObject("defender").remove("hnsEffectiveAbilityId") },
            forged { getJSONObject("defender").put("level", 101) },
            forged { getJSONObject("move").put("hnsMoveId", 89) }
        ))) assertFalse(answer.toString(), answer.getBoolean("success"))
    }

    // ------------------------------------------------------------------ Psywave

    @Test
    fun `Psywave lists its 101 rolls`() {
        for (level in listOf(1, 50, 77, 100))
            assertEquals("L$level", (50..150).map { maxOf(1, level * it / 100) }, damage(build("Psywave", attackerLevel = level)))
        val response = shown(build("Psywave"))
        assertEquals("the app keeps every roll", (50..150).map { 50 * it / 100 }, response.range)
        assertEquals(25 to 75, response.minDamage to response.maxDamage)
        assertEquals(200, response.defenderMaxHP)
        assertEquals("Damage Rolls (101): 25–75 (every 10th: 25, 30, 35, 40, 45, 50, 55, 60, 65, 70, 75)",
            CalcResultPresentation.rollSummary(response))
        val immune = shown(build("Psywave", d = observation(false, types = listOf("Dark"))))
        assertEquals("immunity keeps the roll count", List(101) { 0 }, immune.range)
        assertEquals("Damage Rolls (101): 0 (immune)", CalcResultPresentation.rollSummary(immune))
    }

    /** The rebuilt maximum here is 154, below the 200 HP the target really has. */
    @Test
    fun `fixed damage without an observed maximum HP shows no percentage`() {
        for ((move, type, damage, percent) in listOf(
            listOf("Psywave", "Water", "25-75", "12.5 - 37.5%"), listOf("Seismic Toss", "Water", "50-50", "25.0 - 25.0%"),
            listOf("Psywave", "Dark", "0-0", "0 - 0%"), listOf("Seismic Toss", "Ghost", "0-0", "0 - 0%")
        )) {
            val label = "$move into $type"
            val read = build(move, d = observation(false, types = listOf(type)))
            val known = shown(read)
            assertEquals("Defender Max HP: 200 HP", CalcResultPresentation.defenderMaxHpLine(known))
            assertTrue(known.desc, known.desc.endsWith(": $damage ($percent)"))
            assertEquals(label, if (damage == "0-0") 0.0 else 1.0, known.effectiveness)
            // The boundary drops both HP values when the maximum is unread; the engine must also cope with one.
            val unread = build(move, d = observation(false, types = listOf(type)) { it.copy(maxHp = 0) })
            for (key in listOf("hpAtHit", "maxHpAtHit")) assertFalse(json(unread).getJSONObject("defender").has(key))
            val currentOnly = json(read).apply { getJSONObject("defender").remove("maxHpAtHit") }
            assertEquals(200, currentOnly.getJSONObject("defender").getInt("hpAtHit"))
            val request = ready(unread).request
            for (response in listOf(shown(unread), parseCalcResponseJson(request, engine(listOf(currentOnly)).single().toString()))) {
                assertTrue(response.error, response.success)
                assertEquals(label, known.range, response.range)
                assertTrue(response.desc, response.desc.endsWith(": $damage"))
                assertEquals("Defender Max HP: not read", CalcResultPresentation.defenderMaxHpLine(response))
            }
        }
    }

    @Test
    fun `the roll summary counts the rolls it was given`() {
        val tackle = shown(build("Tackle"))
        assertEquals(damage(build("Tackle")), tackle.range)
        assertEquals("Damage Rolls (16): [${tackle.range.joinToString(", ")}]", CalcResultPresentation.rollSummary(tackle))
        val kick = shown(build("Double Kick"))
        assertTrue(kick.range.isEmpty())
        assertTrue(CalcResultPresentation.rollSummary(kick).startsWith("First-strike rolls (16): ["))
        val zeroes = DamageCalculationResponse(success = true, range = List(16) { 0 })
        assertEquals("a zero is not always an immunity", "Damage Rolls (16): 0", CalcResultPresentation.rollSummary(zeroes))
        assertEquals("Damage Rolls (16): 0 (immune)", CalcResultPresentation.rollSummary(zeroes.copy(effectiveness = 0.0)))
        // The generic engine answers a fixed-damage move with one value, and may nest one list per hit.
        val vanilla = DamageCalculationRequest(attacker = CalcPokemonInput("Gengar"), defender = CalcPokemonInput("Snorlax"),
            move = CalcMoveInput("Night Shade"))
        fun parsed(damage: String, min: String = "50", max: String = "50", range: String = "[50,50]") =
            parseCalcResponseJson(vanilla,
                """{"success":true,"damage":$damage,"range":$range,"minDamage":$min,"maxDamage":$max}""")
        assertEquals(listOf(50), parsed("[50]").range)
        assertEquals("a scalar falls back to the endpoints", listOf(50, 50), parsed("50").range)
        assertFalse(parsed("[50]", "40", "50", "[40,50]").success)
        val nested = parsed("[[20,25],[20,25]]", "[20,25]", "[20,25]", "[40,50]")
        assertEquals("nested hits fall back to the endpoints", listOf(40, 50), nested.range)
        assertTrue(nested.isPerHitOnly && nested.exactRolls.isEmpty())
        assertEquals("Damage Rolls (1): [50]",
            CalcResultPresentation.rollSummary(DamageCalculationResponse(success = true, range = listOf(50))))
    }

    // ------------------------------------------------------------------ multi-strike stability

    private fun total(outcome: CalcRequestOutcome) = result(outcome).let { it.getInt("minDamage") to it.getInt("maxDamage") }

    @Test
    fun `an ability that is inert only for the attacker keeps a multi-strike move modelled`() {
        // Each of these changes nothing about Double Kick's own damage here, so the total must equal Insomnia's.
        val neutral = total(build("Double Kick"))
        for (ability in listOf("Sturdy", "Poison Point", "Flame Body", "Intimidate", "Pickup", "Shell Armor", "Moxie"))
            assertEquals(ability, neutral, total(build("Double Kick", a = observation(true, ability))))
        // On the defender the same abilities can react between strikes.
        for (ability in listOf("Poison Point", "Flame Body"))
            refused("$ability defender", build("Double Kick", d = observation(false, ability)),
                CalcLimitation.HNS_REPEATED_STRIKE_TRANSITION_NOT_MODELLED)
        // The abilities the pinned attacker dispatch names are never in the contract.
        for (ability in listOf("Poison Touch", "Toxic Chain", "Stench", "Poison Puppeteer")) {
            assertFalse(checkNotNull(HnsAbilityRegistry.classify(ability).abilityId) in Hns205StrikeRoleStability.attackerStableAbilityIds)
            refused("$ability attacker", build("Double Kick", a = observation(true, ability)))
        }
        // The engine re-derives the role: moving an attacker-only ability to the target is refused.
        val forged = json(build("Double Kick")).apply {
            getJSONObject("defender").put("ability", "Poison Point").put("hnsEffectiveAbilityId", 38)
        }
        assertFalse(engine(listOf(forged)).single().getBoolean("success"))
    }

    @Test
    fun `an uncommitted foe selection is safe only when its own record rules out Beak Blast`() {
        val unknown = CalcLimitation.HNS_REPEATED_STRIKE_STATE_UNKNOWN
        fun record(vararg moves: Int) = Baseline.partyRecord(9, 50, 1, moves.toList())
        for (move in listOf("Double Kick", "Fury Attack")) {
            assertTrue(total(build(move)).first > 0)
            refused("$move no record", build(move, record = null), unknown)
            refused("$move foreign slot", build(move, record = Baseline.partyRecord(9, 50, 2, harmless)), unknown)
            refused("$move foreign personality",
                build(move, d = observation(false) { it.copy(personality = 1234) }), unknown)
            refused("$move transformed", build(move, d = observation(false) { it.copy(volatileTransformed = true) }))
            for ((label, moves) in listOf("Beak Blast" to record(33, 653, 0, 0), "Mimic" to record(33, 102, 0, 0),
                // Mirror Move can call a failed Mimic and copy Beak Blast over its own battle slot.
                "Mirror Move" to record(119, 33, 0, 0),
                "Sketch" to record(166, 0, 0, 0), "empty" to record(0, 0, 0, 0), "out of domain" to record(33, 5000, 0, 0)))
                refused("$move $label", build(move, record = moves), unknown)
            // A committed selection still decides on its own, and protection is still required to be absent.
            assertTrue(build(move, d = observation(false) { it.copy(chosenMove = 33) }, record = null) is CalcRequestOutcome.Ready)
            refused("$move protected", build(move, d = observation(false) { it.copy(protectedMethod = 1) }))
            refused("$move committed Beak Blast", build(move, d = observation(false) { it.copy(chosenMove = 653) }))
        }
        val base = json(build("Double Kick"))
        val forgeries = listOf<(JSONObject) -> Unit>({ it.remove("hnsRecordMoves") },
            { it.put("hnsRecordMoves", JSONArray(listOf(33, 653, 0, 0))) },
            { it.put("hnsRecordMoves", JSONArray(listOf(33, 102, 0, 0))) },
            { it.put("hnsRecordMoves", JSONArray(listOf(119, 33, 0, 0))).put("hnsChosenMove", 0).put("hnsTransformed", false) },
            { it.put("hnsRecordMoves", JSONArray(listOf(33))) }, { it.put("hnsTransformed", true) })
        for (answer in engine(forgeries.map { edit -> JSONObject(base.toString()).apply { edit(getJSONObject("defender")) } }))
            assertFalse(answer.toString(), answer.getBoolean("success"))
    }
}
