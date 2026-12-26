package com.dualdex.calculator

import com.dualdex.calculator.census.HnsCalcCensusBaseline as Baseline
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.pokemon.hns.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/**
 * Wave 4 H&S 2.0.5 moves: production boundary -> production serializer -> shipped QuickJS bundle.
 *
 * Expected rolls come from [oracle], an independent transcription of the pinned
 * `CalculateBaseDamage` -> crit -> roll -> STAB -> effectiveness order, never from the bundle.
 * Attacker: Lv50 Machamp, 140 offences. Defender: Blastoise, 100 defences. Both hold Insomnia.
 */
class HnsPostBetaWave4Test {
    private val root: File
        get() = generateSequence(File(checkNotNull(System.getProperty("user.dir")))) { it.parentFile }
            .first { File(it, "ci.sh").isFile }

    private fun observation(
        attacker: Boolean,
        speciesId: Int = if (attacker) 68 else 9,
        speciesName: String = if (attacker) "Machamp" else "Blastoise",
        types: List<String> = if (attacker) listOf("Fighting") else listOf("Water"),
        ability: String = "Insomnia",
        itemId: Int = 0,
        battlersCount: Int = 2,
        edit: (HnsBattlerRuntimeState) -> HnsBattlerRuntimeState = { it }
    ): BattlerRuntimeObservation = Baseline.observation(
        if (attacker) Baseline.Participant.ATTACKER else Baseline.Participant.DEFENDER,
        if (attacker) 0 else 1, speciesId, speciesName, types,
        checkNotNull(HnsAbilityRegistry.classify(ability).abilityId), itemId, ability,
        Hns205ItemCatalogue.get(itemId), battlersCount
    ).let { o ->
        o.copy(state = edit(o.state.copy(
            rawAttack = 140, rawSpAttack = 140, rawDefense = 100, rawSpDefense = 100, rawSpeed = 100,
            hp = 200, maxHp = 200
        )))
    }

    private fun build(
        move: String,
        a: BattlerRuntimeObservation = observation(true),
        d: BattlerRuntimeObservation = observation(false),
        attackerSpecies: String = "Machamp",
        defenderSpecies: String = "Blastoise",
        ivs: StatBlock? = null,
        friendship: Int? = null,
        pp: Int? = null,
        isCrit: Boolean = false,
        gameType: String = "Singles",
        craft: (DamageCalculationRequest) -> DamageCalculationRequest = { it }
    ): CalcRequestOutcome = CalcRequestBoundary.build(
        Baseline.profile, Baseline.trust,
        craft(DamageCalculationRequest(
            attacker = CalcPokemonInput(species = attackerSpecies, level = 50, ivs = ivs,
                origin = CalcInputOrigin.LIVE_READ, partySlot = 0),
            defender = CalcPokemonInput(species = defenderSpecies, level = 50,
                origin = CalcInputOrigin.LIVE_READ, partySlot = 1),
            move = CalcMoveInput(move, isCrit),
            field = CalcFieldInput(gameType = gameType)
        )),
        Baseline.challengeSettings, a.copy(state = a.state.copy(
            friendship = friendship ?: a.state.friendship,
            moves = if (pp != null) listOf(33, 376, 0, 0) else a.state.moves,
            pp = if (pp != null) listOf(35, pp, 0, 0) else a.state.pp
        )), d, activeBattle = true
    )

    private fun ready(outcome: CalcRequestOutcome): CalcRequestOutcome.Ready =
        outcome as? CalcRequestOutcome.Ready
            ?: error("expected Ready: ${(outcome as CalcRequestOutcome.Refused).verdict.blockingLimitations}")

    private fun json(outcome: CalcRequestOutcome): JSONObject =
        engine(ready(outcome).request).also { assertTrue(it.toString(), it.getBoolean("success")) }

    /** A matching pair of observations and the parsed party record of the attacker, as the screens send them. */
    private fun buildFromRecord(
        move: String, ivs: Int?, pid: Long = 255L, partySlot: Int = 0, speed: Int? = ivs,
        a: BattlerRuntimeObservation = observation(true),
        tamper: (CalcParticipantState) -> CalcParticipantState = { it }
    ): CalcRequestOutcome = CalcRequestBoundary.build(
        Baseline.profile, Baseline.trust,
        attacker = tamper(participant(ivs, pid, partySlot, speed)),
        defender = CalcParticipantState(species = "Blastoise", level = 50,
            origin = CalcInputOrigin.LIVE_READ, partySlot = 1),
        move = CalcMoveInput(move), field = CalcFieldInput(gameType = "Singles"),
        challengeSettings = Baseline.challengeSettings, playerBattlerState = a,
        enemyBattlerState = observation(false), activeBattle = true)

    private fun participant(ivs: Int?, pid: Long = 255L, partySlot: Int = 0, speed: Int? = ivs): CalcParticipantState {
        val iv = ivs ?: 0
        val record = ParsedPokemon(
            isValid = true, isEmpty = false, pid = pid, tid = 1, sid = 2, nickname = "", otName = "", species = 68,
            heldItem = 0, level = 50, nature = 0, natureName = "Hardy", isShiny = false, abilitySlot = 0, isEgg = false,
            friendship = 0, experience = 1L, hpIv = speed ?: 0, attackIv = iv, defenseIv = iv, speedIv = speed ?: 0,
            spAttackIv = iv, spDefenseIv = iv, hpEv = 0, attackEv = 0, defenseEv = 0, speedEv = 0, spAttackEv = 0,
            spDefenseEv = 0, moves = intArrayOf(237, 0, 0, 0), pp = intArrayOf(15, 0, 0, 0), currentHp = 200,
            maxHp = 200, attack = 140, defense = 100, speed = 100, spAttack = 140, spDefense = 100,
            statusCondition = 0L, ivsEvsKnown = ivs != null)
        return CalcInputPreparation.fromParsed(record, "Machamp", boosts = CalcParticipantState.NONE,
            effectiveAbility = EffectiveAbilityResolution.ObservedAbility("Insomnia", 15), partySlot = partySlot,
            effectiveItem = EffectiveItemResolution.BattleEffective(0))
    }

    /** The production execution guard and response parser around the shipped bundle. */
    private fun execute(
        outcome: CalcRequestOutcome, verdict: CalcCapabilityVerdict = ready(outcome).verdict,
        tamper: (JSONObject) -> Unit = {}
    ): DamageCalculationResponse = CalcAuthorizedExecution.calculate(verdict) { request ->
        parseCalcResponseJson(request, engine(request).also(tamper).toString())
    }

    private fun engine(request: DamageCalculationRequest): JSONObject {
        val p = ProcessBuilder(
            "node", File(root, "tools/calc-bundler/run_production_request.js").path,
            File(root, "app/src/main/assets/calc_bundle.js").path
        ).redirectErrorStream(true).start()
        p.outputStream.bufferedWriter().use { it.write(buildCalcRequestJson(request)) }
        val text = p.inputStream.bufferedReader().readText()
        assertEquals(text, 0, p.waitFor())
        return JSONObject(text)
    }

    private fun rolls(outcome: CalcRequestOutcome): List<Int> =
        json(outcome).getJSONArray("damage").let { rolls -> (0..15).map(rolls::getInt) }

    private fun refused(label: String, outcome: CalcRequestOutcome, vararg expected: CalcLimitation) {
        val r = outcome as? CalcRequestOutcome.Refused ?: error("$label must refuse")
        assertNull(label, r.verdict.request)
        for (limitation in expected)
            assertTrue("$label: $limitation not in ${r.verdict.blockingLimitations}", limitation in r.verdict.blockingLimitations)
    }

    private fun q12(modifier: Int, value: Int) = (modifier * value + 2047) / 4096

    private fun oracle(power: Int, stab: Boolean = false, effectiveness: Double = 1.0, crit: Boolean = false,
                       weather: Int = 4096): List<Int> {
        val base = q12(weather, power * 140 * 22 / 100 / 50 + 2).let { if (crit) it * 2 else it }
        return (85..100).map { r ->
            var x = base * r / 100
            if (stab) x = q12(6144, x)
            if (effectiveness != 1.0) x = q12((effectiveness * 4096).toInt(), x)
            x
        }
    }

    private fun item(name: String) = checkNotNull(HnsItemRegistry.resolveIdByName(name)) { name }

    // ------------------------------------------------------------------ registry

    /** The engine refuses a move whose ID and name disagree, so its catalogue may not drift from the pack's. */
    @Test
    fun `the bundled move catalogue is exactly the pinned data pack's`() {
        val bundled = JSONObject(File(root, "tools/calc-bundler/hns_move_names.json").readText())
        val movesCount = JSONObject(File(root, "tools/hns-move-mechanics/hns_repeated_strike_contract.json").readText())
            .getInt("movesCount")
        for (id in 1 until movesCount) {
            assertEquals("move $id", checkNotNull(HeartAndSoul205DataPack.getMove(id)).name, bundled.getString(id.toString()))
        }
        assertEquals("no extra IDs", movesCount - 1, bundled.length())
        assertNull("the pack ends where the catalogue does", HeartAndSoul205DataPack.getMove(movesCount))
        // The engine compares names without case, spaces or punctuation, so that form must stay unique.
        assertEquals(movesCount - 1, (1 until movesCount)
            .map { bundled.getString(it.toString()).lowercase().replace(Regex("[^a-z0-9]"), "") }.toSet().size)
    }

    @Test
    fun `wave 4 registry is exact and unobservable or multi-hit relatives stay refused`() {
        for (id in setOf(480, 524, 745, 798))
            assertEquals(HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_ALWAYS_CRIT, HnsMoveMechanicsRegistry.classify(id).category)
        for (id in setOf(138, 173, 216, 218, 237, 311, 376, 386, 507, 645, 801, 818))
            assertEquals(HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_LIVE_CONDITION, HnsMoveMechanicsRegistry.classify(id).category)
        for (id in setOf(248, 264, 353))
            assertEquals(HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_SITUATIONAL, HnsMoveMechanicsRegistry.classify(id).category)
        // The static audit still blocks every item-dependent move; only a live request clears one.
        for (id in setOf(282, 363, 374, 512, 737, 449, 546, 672))
            assertTrue(HnsMoveItemInteractionRegistry.classify(id).requiresBlock)
        for (move in listOf("Surging Strikes", "Counter", "Mirror Coat", "Metal Burst"))
            refused(move, build(move))
    }

    // ------------------------------------------------------------------ item-dependent moves

    @Test
    fun `Knock Off boosts only a removable battle item`() {
        val plain = oracle(65)
        assertEquals(plain, rolls(build("Knock Off")))
        // CalcMoveBasePowerAfterModifiers: 65 * 1.5 rounds half-down to 97.
        assertEquals(oracle(97), rolls(build("Knock Off", d = observation(false, itemId = item("Leftovers")))))
        // A Z-Crystal can never be removed; an Arceus plate can, except from Arceus itself.
        assertEquals(plain, rolls(build("Knock Off", d = observation(false, itemId = 357))))
        // Sticky Hold blocks the removal, not the boost.
        assertEquals("Sticky Hold", oracle(97),
            rolls(build("Knock Off", d = observation(false, itemId = item("Leftovers"), ability = "Sticky Hold"))))
        // Exp. Share S is one of the last items of the pinned 0..900 domain.
        assertEquals("Exp. Share S", oracle(97), rolls(build("Knock Off", d = observation(false, itemId = 877))))
        refused("unread foe item", build("Knock Off",
            d = observation(false) { it.copy(itemId = null) }), CalcLimitation.HNS_ITEM_DEPENDENT_MOVE_NOT_MODELLED)
        refused("out-of-domain foe item", build("Knock Off",
            d = observation(false) { it.copy(itemId = 5000, itemOutOfDomain = true) }))
        // STAB and Dark effectiveness still follow the ordinary order.
        assertEquals(oracle(65, stab = true), rolls(build("Knock Off", a = observation(true, types = listOf("Dark")))))
    }

    @Test
    fun `Acrobatics doubles only without an item or with a matching gem`() {
        assertEquals(oracle(110), rolls(build("Acrobatics")))
        assertEquals(oracle(55), rolls(build("Acrobatics", a = observation(true, itemId = item("Leftovers")))))
        assertEquals("Exp. Share S", oracle(55), rolls(build("Acrobatics", a = observation(true, itemId = 877))))
        // Embargo suppresses the gem, so it is only a held item.
        assertEquals("suppressed gem", oracle(55), rolls(build("Acrobatics",
            a = observation(true, itemId = item("Flying Gem")) { it.copy(volatileEmbargo = true) })))
        // Flying Gem: doubled power (gemBoost), then the gem's own x1.3 -> 143.
        assertEquals(oracle(143), rolls(build("Acrobatics", a = observation(true, itemId = item("Flying Gem")))))
        assertEquals(oracle(55), rolls(build("Acrobatics", a = observation(true, itemId = item("Fire Gem")))))
        refused("unread own item", build("Acrobatics", a = observation(true) { it.copy(itemId = null) }),
            CalcLimitation.HNS_ITEM_DEPENDENT_MOVE_NOT_MODELLED)
        refused("unread Embargo", build("Acrobatics",
            a = observation(true, itemId = item("Flying Gem")) { it.copy(itemVolatilesObserved = false) }))
    }

    @Test
    fun `Natural Gift reads the pinned berry type and power and fails closed otherwise`() {
        val cheri = Hns205ItemMoveOperands.naturalGiftById.getValue(item("Cheri Berry"))
        assertEquals("Fire" to 80, cheri.type to cheri.power)
        val fire = json(build("Natural Gift", a = observation(true, itemId = item("Cheri Berry"))))
        assertEquals("Fire", fire.getString("moveType"))
        assertEquals(oracle(80, effectiveness = 0.5),
            (0..15).map(fire.getJSONArray("damage")::getInt))
        refused("not a berry", build("Natural Gift", a = observation(true, itemId = item("Leftovers"))),
            CalcLimitation.HNS_ITEM_DEPENDENT_MOVE_NOT_MODELLED)
        refused("unread item", build("Natural Gift", a = observation(true) { it.copy(itemId = null) }),
            CalcLimitation.HNS_ITEM_DEPENDENT_MOVE_NOT_MODELLED)
        // Without a usable berry the move fails, so it does exactly nothing.
        for ((label, outcome) in listOf(
            "no berry" to build("Natural Gift"),
            "Embargo" to build("Natural Gift", a = observation(true, itemId = item("Cheri Berry")) { it.copy(volatileEmbargo = true) }),
            "Klutz" to build("Natural Gift", a = observation(true, itemId = item("Cheri Berry"), ability = "Klutz"))))
            assertEquals(label, List(16) { 0 }, rolls(outcome))
    }

    @Test
    fun `Fling reads the pinned item power and refuses unusable items`() {
        // Literal .flingPower values of the pinned src/data/items.h.
        for ((name, power) in listOf("Leftovers" to 10, "Iron Ball" to 130, "Cheri Berry" to 10))
            assertEquals(name, oracle(power), rolls(build("Fling", a = observation(true, itemId = item(name)))))
        assertEquals("empty-handed", List(16) { 0 }, rolls(build("Fling")))
        refused("unread item", build("Fling", a = observation(true) { it.copy(itemId = null) }),
            CalcLimitation.HNS_ITEM_DEPENDENT_MOVE_NOT_MODELLED)
        refused("Z-Crystal", build("Fling", a = observation(true, itemId = 357)))
        assertEquals("Magic Room", List(16) { 0 }, rolls(build("Fling",
            a = observation(true, itemId = item("Leftovers")) { it.copy(fieldStatuses = HnsFieldStatus.MAGIC_ROOM.mask) },
            d = observation(false) { it.copy(fieldStatuses = HnsFieldStatus.MAGIC_ROOM.mask) })))
    }

    // ------------------------------------------------------------------ always-critical moves

    @Test
    fun `always-critical moves force the crit the boundary proves and only armor blocks it`() {
        for ((move, power) in listOf("Frost Breath" to 60, "Wicked Blow" to 75, "Flower Trick" to 70)) {
            val effectiveness = when (move) { "Frost Breath" -> 0.5; "Flower Trick" -> 2.0; else -> 1.0 }
            for (callerCrit in listOf(false, true))
                assertEquals(move, oracle(power, effectiveness = effectiveness, crit = true), rolls(build(move, isCrit = callerCrit)))
            for (armor in listOf("Battle Armor", "Shell Armor"))
                assertEquals("$move into $armor", oracle(power, effectiveness = effectiveness),
                    rolls(build(move, d = observation(false, ability = armor), isCrit = true)))
        }
        assertEquals(oracle(60, stab = true, crit = true), rolls(build("Storm Throw")))
        val shield = HnsItemRegistry.resolveIdByName("Ability Shield")!!
        for (breaker in listOf("Mold Breaker", "Teravolt", "Turboblaze")) for (armor in listOf("Battle Armor", "Shell Armor")) {
            val label = "$breaker into $armor"
            for (callerCrit in listOf(false, true)) {
                val broken = rolls(build("Storm Throw", a = observation(true, ability = breaker),
                    d = observation(false, ability = armor), isCrit = callerCrit))
                assertEquals(label, oracle(60, stab = true, crit = true), broken)
                assertEquals(label, 96 to 114, broken.first() to broken.last())
                assertEquals("$label behind Ability Shield", oracle(60, stab = true), rolls(build("Storm Throw",
                    a = observation(true, ability = breaker), d = observation(false, ability = armor, itemId = shield),
                    isCrit = callerCrit)))
            }
            // QuickJS re-derives the crit itself: the same authorized request with it flipped is refused.
            val authorized = ready(build("Storm Throw", a = observation(true, ability = breaker),
                d = observation(false, ability = armor))).request
            assertFalse("$label forged noncrit",
                engine(authorized.copy(move = authorized.move.copy(isCrit = false))).getBoolean("success"))
        }
        refused("unread foe ability", build("Storm Throw", d = observation(false) { it.copy(abilityId = null) }))
    }

    // ------------------------------------------------------------------ live-condition moves

    @Test
    fun `sleep-conditional moves need observed sleep`() {
        val asleep = observation(false) { it.copy(status1 = 2) }
        assertEquals(oracle(100), rolls(build("Dream Eater", d = asleep)))
        val awake = json(build("Dream Eater"))
        assertEquals(0, awake.getInt("maxDamage"))
        assertTrue(awake.getString("damageScope").contains("asleep"))
        assertEquals(oracle(100), rolls(build("Dream Eater", d = observation(false, ability = "Comatose"))))
        refused("unread foe status", build("Dream Eater", d = observation(false) { it.copy(statusObserved = false) }))
        refused("Heal Block", build("Dream Eater", a = observation(true) { it.copy(volatileHealBlock = true) }, d = asleep),
            CalcLimitation.HNS_HEAL_BLOCK_ACTIVE)

        assertEquals(oracle(50), rolls(build("Snore", a = observation(true) { it.copy(status1 = 3) })))
        assertEquals(oracle(50), rolls(build("Snore", a = observation(true, ability = "Comatose"))))
        assertEquals(0, json(build("Snore")).getInt("maxDamage"))
        refused("burned Snore", build("Snore", a = observation(true) { it.copy(status1 = 0x10) }),
            CalcLimitation.HNS_LIVE_STATUS_NOT_MODELLED)
        refused("unread own status", build("Snore", a = observation(true) { it.copy(statusObserved = false) }))
        refused("a sleeping user still refuses other moves", build("Tackle", a = observation(true) { it.copy(status1 = 3) }),
            CalcLimitation.HNS_LIVE_STATUS_NOT_MODELLED)
    }

    @Test
    fun `friendship and PP powers come only from the observed battler`() {
        assertEquals(oracle(102), rolls(build("Return", friendship = 255)))
        assertEquals(oracle(28), rolls(build("Return", friendship = 70)))
        assertEquals("zero friendship clamps to 1 BP", oracle(1), rolls(build("Return", friendship = 0)))
        assertEquals(oracle(102), rolls(build("Frustration", friendship = 0)))
        assertEquals(oracle(1), rolls(build("Frustration", friendship = 255)))
        // PP is deducted before damage: 5 -> 40, 2 -> 80, 1 -> 200, and Pressure costs one more.
        for ((pp, power) in listOf(8 to 40, 5 to 40, 4 to 50, 3 to 60, 2 to 80, 1 to 200))
            assertEquals("$pp PP", oracle(power), rolls(build("Trump Card", pp = pp)))
        assertEquals(oracle(80), rolls(build("Trump Card", pp = 3, d = observation(false, ability = "Pressure"))))

        val transformed = observation(true) { it.copy(volatileTransformed = true) }
        for (move in listOf("Return", "Frustration")) {
            refused("$move unread", build(move), CalcLimitation.HNS_MOVE_MECHANICS_NOT_MODELLED)
            refused("$move out of range", build(move, friendship = 256), CalcLimitation.HNS_MOVE_MECHANICS_NOT_MODELLED)
            refused("$move transformed", build(move, friendship = 255, a = transformed))
        }
        refused("Trump Card unread", build("Trump Card"), CalcLimitation.HNS_MOVE_MECHANICS_NOT_MODELLED)
        for (pp in listOf(-1, 0, 9, 64))
            refused("Trump Card at $pp PP", build("Trump Card", pp = pp), CalcLimitation.HNS_MOVE_MECHANICS_NOT_MODELLED)
        val twoSlots = observation(true) { it.copy(moves = listOf(376, 376, 0, 0), pp = listOf(5, 2, 0, 0)) }
        refused("Trump Card in two slots", build("Trump Card", a = twoSlots), CalcLimitation.HNS_MOVE_MECHANICS_NOT_MODELLED)
        val otherMoves = observation(true) { it.copy(moves = listOf(33, 0, 0, 0), pp = listOf(5, 0, 0, 0)) }
        refused("Trump Card not known", build("Trump Card", a = otherMoves), CalcLimitation.HNS_MOVE_MECHANICS_NOT_MODELLED)
    }

    @Test
    fun `a caller cannot supply or contradict friendship and PP`() {
        // Everything a caller can write on the request: a power, and a whole fabricated live state.
        fun crafted(power: Int) = { r: DamageCalculationRequest -> r.copy(
            moveOverride = CalcDataOverrides.buildMoveOverride(r.move.name, HeartAndSoul205DataPack, true)?.copy(basePower = power),
            hnsLiveBattleState = CalcHnsLiveBattleState(
                attackerFriendship = 255, attackerSelectedMovePp = 1, attackerTransformed = false)) }
        assertEquals("observed friendship wins", oracle(28), rolls(build("Return", friendship = 70, craft = crafted(102))))
        assertEquals("observed friendship wins", oracle(74), rolls(build("Frustration", friendship = 70, craft = crafted(1))))
        assertEquals("observed PP wins", oracle(40), rolls(build("Trump Card", pp = 5, craft = crafted(200))))
        for ((move, power) in listOf("Return" to 102, "Frustration" to 102, "Trump Card" to 200)) {
            refused("$move with only caller operands", build(move, craft = crafted(power)),
                CalcLimitation.HNS_MOVE_MECHANICS_NOT_MODELLED)
            // The operands of another party slot's battler prove nothing about this attacker.
            val otherSlot = observation(true) { it.copy(partySlot = 3, friendship = 255,
                moves = listOf(376, 0, 0, 0), pp = listOf(1, 0, 0, 0)) }
            refused("$move from another slot", build(move, a = otherSlot, craft = crafted(power)))
        }
    }

    @Test
    fun `the current native tuple carries no friendship or PP and never fabricates them`() {
        val decoded = HnsBattlerRuntimeState.fromNativeArray(IntArray(256) { 2 })
        assertNull(decoded.friendship)
        assertNull(decoded.moves)
        assertNull(decoded.pp)
    }

    @Test
    fun `survival caveats keep the identities the move itself reads`() {
        // Knock Off reads the foe's raw item; Focus Sash at full HP stays a named caveat.
        val sash = build("Knock Off", d = observation(false, itemId = item("Focus Sash")))
        assertEquals(oracle(97), rolls(sash))
        assertEquals(listOf(item("Focus Sash")),
            ready(sash).verdict.ignoredMechanics.map { (it as IgnoredCalcMechanic.Item).decision.itemId })
        assertEquals(oracle(97), rolls(build("Knock Off", d = observation(false, itemId = item("Focus Band")))))
        // The other survival items and moves still neutralize the identity.
        assertNull(ready(build("Tackle", d = observation(false, itemId = item("Focus Sash")))).request.defender.itemId)

        val sturdy = observation(false, ability = "Sturdy")
        for ((move, expected) in listOf("Storm Throw" to oracle(60, stab = true, crit = true),
            "Wicked Blow" to oracle(75, crit = true),
            "Dream Eater" to oracle(100))) {
            val outcome = build(move, d = sturdy.copy(state = sturdy.state.copy(status1 = if (move == "Dream Eater") 2 else 0)))
            assertEquals("$move into Sturdy", expected, rolls(outcome))
            assertEquals(move, listOf(5),
                ready(outcome).verdict.ignoredMechanics.map { (it as IgnoredCalcMechanic.Ability).decision.abilityId })
        }
        assertEquals("both caveats", oracle(97), rolls(build("Knock Off",
            d = observation(false, ability = "Sturdy", itemId = item("Focus Sash")))))
        assertNull(ready(build("Tackle", d = sturdy)).request.defender.abilityId)
        // QuickJS applies Thick Fat by name, so an "ignored" one cannot be sent and is refused up front.
        refused("Frost Breath into Thick Fat", build("Frost Breath", d = observation(false, ability = "Thick Fat")),
            CalcLimitation.HNS_MOVE_MECHANICS_NOT_MODELLED)
    }

    @Test
    fun `preserved survival identities pass the production execution guard`() {
        val sturdy = observation(false, ability = "Sturdy")
        val storm = build("Storm Throw", d = sturdy)
        val shown = execute(storm)
        assertTrue(shown.error, shown.success)
        assertEquals(96 to 114, shown.minDamage to shown.maxDamage)
        assertEquals("Sturdy", shown.engineEcho?.defenderAbility)
        val asleep = sturdy.copy(state = sturdy.state.copy(status1 = 2))
        assertTrue(execute(build("Dream Eater", d = asleep)).success)
        val sash = build("Knock Off", d = observation(false, itemId = item("Focus Sash")))
        val sashed = execute(sash)
        assertTrue(sashed.error, sashed.success)
        assertTrue(execute(build("Knock Off",
            d = observation(false, ability = "Sturdy", itemId = item("Focus Sash")))).success)
        val tackle = build("Tackle", d = sturdy)
        assertTrue(execute(tackle).success)

        // An echo that contradicts the request sent is still refused, in every direction.
        fun rejected(label: String, response: DamageCalculationResponse) {
            assertFalse(label, response.success)
            assertEquals(label, CalcAuthorizedExecution.ECHO_FAILURE, response.error)
        }
        for (echo in listOf("(other)", "Insomnia", "Shell Armor", JSONObject.NULL))
            rejected("Storm Throw echoing $echo", execute(storm) { it.put("defenderAbility", echo) })
        // The engine does not model the sash, so it is sent, and must come back, without a name.
        assertNull(sashed.engineEcho?.defenderItem)
        for (echo in listOf("Leftovers", "Focus Sash"))
            rejected("Knock Off echoing $echo", execute(sash) { it.put("defenderItem", echo) })
        rejected("incomplete echo", execute(storm) { it.remove("defenderAbility") })
        rejected("neutralized Sturdy echoed", execute(tackle) { it.put("defenderAbility", "Sturdy") })
        // Tackle does not read the foe's ability, so an unneutralized Sturdy is refused even when echoed.
        val verdict = ready(tackle).verdict
        val sent = checkNotNull(verdict.request)
        rejected("identity the move does not read", execute(tackle, verdict.copy(
            request = sent.copy(defender = sent.defender.copy(ability = "Sturdy", abilityId = 5)))))
    }

    @Test
    fun `conditional moves keep their scope and report the calculated power and crit`() {
        for (move in listOf("Future Sight", "Doom Desire", "Focus Punch", "Snore", "Dream Eater", "Sky Drop",
            "Pursuit", "Sucker Punch", "First Impression", "Solar Beam", "Meteor Beam")) {
            val outcome = build(move)
            val id = checkNotNull(HeartAndSoul205DataPack.getMoveByName(move)).id
            val scope = checkNotNull(HnsPostBetaMoveAuthority.damageScopeCaveat(id)) { move }
            val shown = execute(outcome)
            assertTrue("$move: ${shown.error}", shown.success)
            assertEquals(move, scope, shown.damageScope)
            assertEquals("$move without an engine scope", scope, execute(outcome) { it.remove("damageScope") }.damageScope)
        }
        assertNull(execute(build("Tackle")).damageScope)

        val rain = { s: HnsBattlerRuntimeState -> s.copy(battleWeather = 1, weatherReadable = true) }
        for ((label, power, outcome) in listOf(
            Triple("Iron Ball Fling", 130, build("Fling", a = observation(true, itemId = item("Iron Ball")))),
            Triple("Cheri Berry Natural Gift", 80, build("Natural Gift", a = observation(true, itemId = item("Cheri Berry")))),
            Triple("Flying Gem Acrobatics", 110, build("Acrobatics", a = observation(true, itemId = item("Flying Gem")))),
            Triple("Rain Weather Ball", 100, build("Weather Ball", a = observation(true, edit = rain), d = observation(false, edit = rain))),
            Triple("Tackle", 40, build("Tackle"))
        )) assertEquals(label, power, execute(outcome).movePower)

        val armor = observation(false, ability = "Shell Armor")
        for (checkbox in listOf(false, true)) {
            assertEquals("guaranteed", " [Critical Hit!]",
                CalcResultPresentation.criticalHitSuffix(ready(build("Storm Throw", isCrit = checkbox)).request))
            assertEquals("blocked by armor", "",
                CalcResultPresentation.criticalHitSuffix(ready(build("Storm Throw", d = armor, isCrit = checkbox)).request))
        }
        assertEquals(" [Critical Hit!]",
            CalcResultPresentation.criticalHitSuffix(ready(build("Tackle", isCrit = true)).request))
    }

    @Test
    fun `Analytic never boosts Future Sight or waits for its turn order`() {
        val special = mapOf("Future Sight" to (oracle(120) to (83 to 98)),
            "Doom Desire" to (oracle(140, effectiveness = 0.5) to (48 to 57)))
        for ((move, values) in special) for (order in 0..2) {
            val id = checkNotNull(HeartAndSoul205DataPack.getMoveByName(move)).id
            val user = observation(true, ability = "Analytic") { it.copy(
                analyticTurnOrderObserved = order != 0, analyticCurrentMove = id, analyticTurnOrder = order) }
            for (foe in listOf("Insomnia", "Surge Surfer", "Swift Swim")) {
                val actual = rolls(build(move, a = user, d = observation(false, ability = foe)))
                assertEquals("$move, turn order $order, $foe", values.first, actual)
                assertNotEquals("$move must not show the boosted range", values.second, actual.first() to actual.last())
            }
        }
        refused("ordinary moves still need the order", build("Tackle", a = observation(true, ability = "Analytic")))
    }

    @Test
    fun `Hidden Power derives its type from the IVs of the matching party record`() {
        val dark = json(buildFromRecord("Hidden Power", 31))
        assertEquals("Dark", dark.getString("moveType"))
        assertEquals(oracle(60), (0..15).map(dark.getJSONArray("damage")::getInt))
        assertEquals("Fighting", json(buildFromRecord("Hidden Power", 30)).getString("moveType"))
        // 31/30/30/30 Spe 31/30: bits 1 + 8 = 9 -> 15 * 9 / 63 = 2 -> Poison.
        assertEquals("Poison", json(buildFromRecord("Hidden Power", 30, speed = 31)).getString("moveType"))

        val unmodelled = CalcLimitation.HNS_MOVE_MECHANICS_NOT_MODELLED
        refused("unread IVs", buildFromRecord("Hidden Power", null), unmodelled)
        refused("another Pokemon's record", buildFromRecord("Hidden Power", 31, pid = 256L), unmodelled)
        // Only the high half of the personality differs.
        refused("another Pokemon's high word", buildFromRecord("Hidden Power", 31, pid = 0x100FFL), unmodelled)
        refused("another slot's record", buildFromRecord("Hidden Power", 31, partySlot = 2))
        refused("unread personality", buildFromRecord("Hidden Power", 31,
            a = observation(true) { it.copy(personalityObserved = false) }), unmodelled)
        refused("transformed IVs", buildFromRecord("Hidden Power", 31,
            a = observation(true) { it.copy(volatileTransformed = true) }), unmodelled)
        // A personality above Int.MAX_VALUE is a negative word in the runtime tuple.
        assertEquals("Dark", json(buildFromRecord("Hidden Power", 31, pid = 0xFFFFFFFFL,
            a = observation(true) { it.copy(personality = -1) })).getString("moveType"))
    }

    @Test
    fun `replacing a participant's IVs never replaces the party record's`() {
        val unmodelled = CalcLimitation.HNS_MOVE_MECHANICS_NOT_MODELLED
        val thirty = StatBlock(hp = 30, atk = 30, def = 30, spa = 30, spd = 30, spe = 30)
        // The slot and personality still match the live battler in every case but the last two.
        assertEquals("Dark", json(buildFromRecord("Hidden Power", 31) { it.copy() }).getString("moveType"))
        refused("replaced IVs", buildFromRecord("Hidden Power", 31) { it.copy(ivs = thirty) }, unmodelled)
        refused("one replaced IV", buildFromRecord("Hidden Power", 31) { it.copy(ivs = it.ivs?.copy(spe = 30)) }, unmodelled)
        refused("filled-in IVs", buildFromRecord("Hidden Power", null) {
            it.copy(ivs = thirty, unknownFields = emptyList()) }, unmodelled)
        refused("removed record", buildFromRecord("Hidden Power", 31) { it.copy(ivRecord = null) }, unmodelled)
        // A record keeps its own identity, so another Pokemon's or slot's cannot be borrowed.
        for (borrowed in listOf(participant(30, pid = 256L), participant(30, partySlot = 2)))
            refused("borrowed record", buildFromRecord("Hidden Power", 31) {
                it.copy(ivs = borrowed.ivs, ivRecord = borrowed.ivRecord) }, unmodelled)
    }

    @Test
    fun `a caller's IVs never choose the Hidden Power type`() {
        fun ivs(value: Int) = StatBlock(hp = value, atk = value, def = value, spa = value, spd = value, spe = value)
        for (value in listOf(30, 31)) {
            refused("assembled request with $value IVs", build("Hidden Power", ivs = ivs(value)),
                CalcLimitation.HNS_MOVE_MECHANICS_NOT_MODELLED)
            refused("fabricated live IVs", build("Hidden Power", ivs = ivs(value), craft = {
                it.copy(hnsLiveBattleState = CalcHnsLiveBattleState(attackerIvs = ivs(value), attackerTransformed = false)) }),
                CalcLimitation.HNS_MOVE_MECHANICS_NOT_MODELLED)
        }
        // Changing the IVs of an authorized request leaves the type unproven.
        val request = ready(buildFromRecord("Hidden Power", 31)).request
        val forged = request.copy(attacker = request.attacker.copy(ivs = ivs(30)))
        assertNull(checkNotNull(HnsPostBetaMoveAuthority.dynamicMoveType(forged, 237)).type)
        // No other move reads IVs, so an assembled request still works for those.
        assertEquals(rolls(build("Tackle")), rolls(build("Tackle", ivs = ivs(30))))
    }

    @Test
    fun `Weather Ball follows observed weather`() {
        fun weather(word: Int?, ability: String = "Insomnia"): CalcRequestOutcome {
            val edit = { s: HnsBattlerRuntimeState -> s.copy(battleWeather = word ?: 0, weatherReadable = word != null) }
            return build("Weather Ball", a = observation(true, ability = ability, edit = edit), d = observation(false, edit = edit))
        }
        assertEquals(oracle(50), rolls(weather(0)))
        // Water resists Water, Fire and Ice; rain and sun also boost their own type x1.5.
        assertEquals("Water" to oracle(100, effectiveness = 0.5, weather = 6144),
            json(weather(1)).getString("moveType") to rolls(weather(1)))
        assertEquals("Fire" to oracle(100, effectiveness = 0.5, weather = 6144),
            json(weather(8)).getString("moveType") to rolls(weather(8)))
        // Sandstorm and hail are outside the modelled weather set for every move, this one included.
        for (word in listOf(0x20, 0x40))
            refused("weather $word", weather(word), CalcLimitation.HNS_LIVE_WEATHER_NOT_MODELLED)
        assertEquals("Cloud Nine", oracle(50), rolls(weather(1, "Cloud Nine")))
        refused("unread weather", weather(null))
    }

    @Test
    fun `Punishment counts only the foe's non-accuracy boosts`() {
        fun boosted(stages: List<Int>) = build("Punishment", d = observation(false) { it.copy(statStages = stages) })
        assertEquals(oracle(60), rolls(boosted(List(8) { 0 })))
        assertEquals(oracle(120), rolls(boosted(listOf(0, 2, 0, 1, 0, -1, 0, 0))))
        assertEquals("accuracy and evasion are ignored", oracle(60), rolls(boosted(listOf(0, 0, 0, 0, 0, 0, 6, 6))))
        assertEquals("capped at 200", oracle(200), rolls(boosted(listOf(0, 6, 0, 6, 0, 0, 0, 0))))
        refused("unread stages", build("Punishment", d = observation(false) { it.copy(stagesObserved = false) }))
    }

    @Test
    fun `type-gated and form-gated moves`() {
        val fire = observation(true, types = listOf("Fire"))
        assertEquals(oracle(130, stab = true, effectiveness = 0.5), rolls(build("Burn Up", a = fire)))
        refused("non-Fire Burn Up", build("Burn Up"), CalcLimitation.HNS_MOVE_MECHANICS_NOT_MODELLED)
        assertEquals(oracle(120, stab = true, effectiveness = 2.0),
            rolls(build("Double Shock", a = observation(true, types = listOf("Electric")))))
        refused("non-Electric Double Shock", build("Double Shock"), CalcLimitation.HNS_MOVE_MECHANICS_NOT_MODELLED)

        assertEquals("Normal", json(build("Raging Bull")).getString("moveType"))
        // Raging Bull removes Reflect before its own damage.
        val reflect = observation(false) { it.copy(sideStatuses = 1) }
        assertEquals(oracle(90), rolls(build("Raging Bull", d = reflect)))
        for ((id, type) in mapOf(1402 to "Fighting", 1403 to "Fire", 1404 to "Water")) {
            val pack = checkNotNull(HeartAndSoul205DataPack.getSpecies(id))
            val request = ready(build("Raging Bull")).request
            val forged = request.copy(hnsLiveBattleState = request.hnsLiveBattleState!!.copy(attackerSpeciesId = id))
            assertEquals(pack.name, type, HnsPostBetaMoveAuthority.dynamicMoveType(forged, 801)!!.type!!.name.lowercase()
                .replaceFirstChar(Char::uppercase))
        }
    }

    @Test
    fun `Sky Drop checks weight type and Gravity`() {
        assertEquals(oracle(60), rolls(build("Sky Drop")))
        // Snorlax weighs 460 kg, above the 200 kg limit.
        assertEquals(0, json(build("Sky Drop", defenderSpecies = "Snorlax",
            d = observation(false, 143, "Snorlax", listOf("Normal")))).getInt("maxDamage"))
        assertEquals(0, json(build("Sky Drop", defenderSpecies = "Pidgeot",
            d = observation(false, 18, "Pidgeot", listOf("Normal", "Flying")))).getInt("maxDamage"))
        val gravity = { s: HnsBattlerRuntimeState -> s.copy(fieldStatuses = HnsFieldStatus.GRAVITY.mask) }
        refused("Gravity", build("Sky Drop", a = observation(true, edit = gravity), d = observation(false, edit = gravity)))
        refused("already airborne", build("Sky Drop", a = observation(true) { it.copy(volatileSemiInvulnerable = 1) }))
        refused("mid multi-turn", build("Sky Drop", a = observation(true) { it.copy(multipleTurns = true) }))
        refused("unread Autotomize", build("Sky Drop", d = observation(false) { it.copy(autotomizeCountObserved = false) }))
    }

    @Test
    fun `scope-caveated hits compute the ordinary strike and say what they assume`() {
        for ((move, expected) in mapOf(
            "Future Sight" to oracle(120), "Doom Desire" to oracle(140, effectiveness = 0.5),
            "Focus Punch" to oracle(150, stab = true)
        )) {
            val result = json(build(move))
            assertEquals(move, expected, (0..15).map(result.getJSONArray("damage")::getInt))
            val id = checkNotNull(HeartAndSoul205DataPack.getMoveByName(move)).id
            assertEquals(move, HnsPostBetaMoveAuthority.damageScopeCaveat(id), result.getString("damageScope"))
        }
        // The bundled Gen III data calls these two typeless; H&S gives them STAB and immunities.
        assertEquals("Steel", json(build("Doom Desire")).getString("moveType"))
        assertEquals(oracle(120, stab = true), rolls(build("Future Sight", a = observation(true, types = listOf("Psychic")))))
        assertEquals(0, json(build("Future Sight", d = observation(false, 197, "Umbreon", listOf("Dark")),
            defenderSpecies = "Umbreon")).getInt("maxDamage"))
    }

    // ------------------------------------------------------------------ items and abilities

    @Test
    fun `items and abilities compose with wave 4 strikes`() {
        // Life Orb is a final 5324/4096 modifier after the roll, STAB and type.
        assertEquals(oracle(60, stab = true, crit = true).map { q12(5324, it) },
            rolls(build("Storm Throw", a = observation(true, itemId = item("Life Orb")))))
        // Iron Fist x1.2 rounds half-up: 75 -> 90.
        assertEquals(oracle(90, crit = true), rolls(build("Wicked Blow", a = observation(true, ability = "Iron Fist"))))
        val ghost = observation(false, 94, "Gengar", listOf("Ghost", "Poison"))
        assertEquals(0, json(build("Return", friendship = 255, d = ghost, defenderSpecies = "Gengar")).getInt("maxDamage"))
        // The Ghost bypass is not a modelled ability effect, for Return as for any Normal hit.
        for (move in listOf("Return", "Tackle"))
            refused("Scrappy $move into Ghost", build(move, friendship = 255, d = ghost, defenderSpecies = "Gengar",
                a = observation(true, ability = "Scrappy")), CalcLimitation.HNS_ABILITY_EFFECT_NOT_MODELLED)
        assertEquals("Scrappy into Water", oracle(102), rolls(build("Return", friendship = 255,
            a = observation(true, ability = "Scrappy"))))
        assertEquals(oracle(110), rolls(build("Acrobatics", a = observation(true, ability = "Sturdy"))))
    }

    @Test
    fun `Surge Surfer changes speed and never an ordinary hit`() {
        val plain = rolls(build("Tackle"))
        for (outcome in listOf(
            build("Tackle", a = observation(true, ability = "Surge Surfer")),
            build("Tackle", d = observation(false, ability = "Surge Surfer"))
        )) {
            assertEquals(plain, rolls(outcome))
            assertEquals("speed_ability_without_analytic",
                ready(outcome).verdict.hnsAbilityDecisions.single { it.abilityId == 207 }.rule)
        }
        refused("Analytic reads turn order", build("Tackle", a = observation(true, ability = "Analytic"),
            d = observation(false, ability = "Surge Surfer")))
    }

    // ------------------------------------------------------------------ format

    @Test
    fun `only selected-target fixed and post-damage hits extend to Doubles`() {
        val a = observation(true, battlersCount = 4)
        val d = observation(false, battlersCount = 4)
        val packet = Baseline.doublesPacket(a.state, d.state)
        fun doubles(move: String, p: HnsDoublesRuntimeState? = packet) = build(move,
            a.copy(state = a.state.copy(doubles = p)), d.copy(state = d.state.copy(doubles = p)),
            friendship = 255, pp = 5, ivs = StatBlock(31, 31, 31, 31, 31, 31), gameType = "Doubles")
        for (move in listOf("Seismic Toss", "Dragon Rage", "Sonic Boom", "Night Shade", "Super Fang", "Dragon Tail",
            "Circle Throw", "Smack Down", "Sky Uppercut", "Hurricane", "Jump Kick", "Stone Axe")) {
            assertEquals(move, rolls(build(move)), rolls(doubles(move)))
            refused("$move without partner packet", doubles(move, null), CalcLimitation.HNS_DOUBLES_PARTNER_STATE_UNKNOWN)
            refused("$move redirected", doubles(move, packet.copy(followMeTimers = listOf(0, 1))),
                CalcLimitation.HNS_DOUBLES_SELECTED_TARGET_UNRESOLVED)
        }
        val helped = packet.copy(battlers = packet.battlers.map { if (it.index == 0) it.copy(helpingHand = 1) else it })
        // Helping Hand: 60 -> 90 BP for Dragon Tail, nothing for fixed damage.
        assertEquals(oracle(90), rolls(doubles("Dragon Tail", helped)))
        assertEquals(List(16) { 40 }, rolls(doubles("Dragon Rage", helped)))
        for (move in listOf("Twister", "Uproar", "Flail", "Psyshock", "Low Kick", "Storm Throw", "Weather Ball",
            "Return", "Hidden Power", "Knock Off", "Acrobatics", "Future Sight"))
            refused("$move in Doubles", doubles(move))
        // Both share Dragon Tail's family and target class but are Singles-only, and calculate there.
        for (move in listOf("Thief", "Chloroblast")) {
            assertEquals(move, 16, rolls(build(move)).size)
            refused("$move in Doubles", doubles(move), CalcLimitation.HNS_MOVE_MECHANICS_NOT_MODELLED)
        }
    }

    @Test
    fun `semi-invulnerable foes and substitutes refuse every wave 4 family`() {
        val hidden = observation(false) { it.copy(volatileSemiInvulnerable = 1) }
        val sub = observation(false) { it.copy(volatileSubstitute = true) }
        for (move in listOf("Knock Off", "Acrobatics", "Storm Throw", "Weather Ball", "Punishment", "Future Sight", "Raging Bull")) {
            refused("$move semi-invulnerable", build(move, d = hidden))
            refused("$move substitute", build(move, d = sub))
        }
    }
}
