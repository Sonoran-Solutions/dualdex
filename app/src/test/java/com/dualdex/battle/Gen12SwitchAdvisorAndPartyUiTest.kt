package com.dualdex.battle

import com.dualdex.calculator.CalcLimitation
import com.dualdex.calculator.CalcSupport
import com.dualdex.calculator.DamageCalculationRequest
import com.dualdex.calculator.DamageCalculationResponse
import com.dualdex.calculator.buildCalcRequestJson
import com.dualdex.companion.ui.PartyStatCell
import com.dualdex.companion.ui.PartySlotModel
import com.dualdex.pokemon.Gen3VanillaDataPack
import com.dualdex.pokemon.MoveCategory
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.pokemon.PokemonType
import com.dualdex.pokemon.gen12.Gen12JoinConflict
import com.dualdex.pokemon.gen12.Gen12LiveBattle
import com.dualdex.pokemon.gen12.Gen1DataPack
import com.dualdex.pokemon.gen12.Gen2DataPack
import com.dualdex.pokemon.gen12.Gen2MapNames
import com.dualdex.pokemon.gen12.RetailGbDataPack
import com.dualdex.romhack.ProfileMatchMethod
import com.dualdex.romhack.RomHackProfile
import com.dualdex.romhack.RuntimeRomTrust
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Gen12SwitchAdvisorAndPartyUiTest {
    private val paralysis = 1L shl 6

    private fun romId(pack: RetailGbDataPack, name: String) =
        (1..255).first { pack.getSpeciesByRomSpeciesId(it)?.name == name }

    private fun mon(
        pack: RetailGbDataPack,
        name: String,
        vararg moves: String,
        speed: Int = 100,
        status: Long = 0L,
        heldItem: Int = 0
    ): ParsedPokemon {
        val ids = IntArray(4) { i -> moves.getOrNull(i)?.let { pack.getMoveByName(it)!!.id } ?: 0 }
        val mon = record(romId(pack, name), ids, speed, status, heldItem)
        // Gen 1 has one Special stat, so its reader always reports the same value twice.
        return if (pack.generation == 1) mon.copy(spDefense = mon.spAttack) else mon
    }

    private fun record(
        species: Int, moves: IntArray, speed: Int = 100, status: Long = 0L, heldItem: Int = 0
    ) = ParsedPokemon(
        isValid = true, isEmpty = false, pid = species.toLong(), tid = 1, sid = 0, nickname = "", otName = "RED",
        species = species, heldItem = heldItem, level = 50, nature = 0, natureName = "", isShiny = false,
        abilitySlot = 0, isEgg = false, friendship = 0, experience = 0L,
        hpIv = 13, attackIv = 14, defenseIv = 13, speedIv = 12, spAttackIv = 15, spDefenseIv = 15,
        hpEv = 65535, attackEv = 1000, defenseEv = 2000, speedEv = 3000, spAttackEv = 40000, spDefenseEv = 40000,
        moves = moves, pp = IntArray(4) { if (moves[it] > 0) 10 else 0 }, currentHp = 150, maxHp = 150,
        attack = 101, defense = 102, speed = speed, spAttack = 104, spDefense = 105, statusCondition = status
    )

    private fun rank(
        pack: RetailGbDataPack,
        opponent: ParsedPokemon,
        vararg bench: ParsedPokemon,
        evaluator: SwitchDamageEvaluator = { _, _, _ -> null }
    ): List<SwitchRecommendation> = SwitchAdvisor.rankSwitches(
        playerParty = listOf(mon(pack, "Rattata", "Tackle")) + bench,
        activePlayerSlot = 0,
        opponent = opponent,
        profile = RomHackProfile(
            id = "synthetic-gb", name = "Synthetic", baseGame = "Red", gameId = 0,
            engine = "Gen ${pack.generation}", gameDataPackId = pack.id
        ),
        dataPack = pack,
        runtimeTrust = RuntimeRomTrust(),
        damageEvaluator = evaluator
    )

    // --- switch advisor ------------------------------------------------------------------------

    @Test
    fun gen1GhostDoesNothingToPsychic() {
        val rec = rank(Gen1DataPack, mon(Gen1DataPack, "Alakazam"), mon(Gen1DataPack, "Gengar", "Lick")).single()
        assertEquals(0.0, rec.offenseEffectiveness!!, 0.0)
        // The same matchup is super effective from Gen 2 on.
        val gen2 = rank(Gen2DataPack, mon(Gen2DataPack, "Alakazam"), mon(Gen2DataPack, "Gengar", "Lick")).single()
        assertEquals(2.0, gen2.offenseEffectiveness!!, 0.0)
    }

    @Test
    fun gen1BugAndPoisonAreSuperEffectiveAgainstEachOther() {
        val bug = rank(Gen1DataPack, mon(Gen1DataPack, "Arbok"), mon(Gen1DataPack, "Pinsir", "Leech Life")).single()
        assertEquals(2.0, bug.offenseEffectiveness!!, 0.0)
        assertEquals(2.0, bug.worstDefensiveMultiplier!!, 0.0)
        val gen2 = rank(Gen2DataPack, mon(Gen2DataPack, "Arbok"), mon(Gen2DataPack, "Pinsir", "Leech Life")).single()
        assertEquals(0.5, gen2.offenseEffectiveness!!, 0.0)
        assertEquals(1.0, gen2.worstDefensiveMultiplier!!, 0.0)
    }

    @Test
    fun gen2SteelResistsGhostAndDark() {
        fun intoSteel(attacker: String, move: String) =
            rank(Gen2DataPack, mon(Gen2DataPack, "Steelix"), mon(Gen2DataPack, attacker, move)).single()
        assertEquals(0.5, intoSteel("Gengar", "Shadow Ball").offenseEffectiveness!!, 0.0)
        assertEquals(0.5, intoSteel("Umbreon", "Crunch").offenseEffectiveness!!, 0.0)
        val steelixIn = rank(Gen2DataPack, mon(Gen2DataPack, "Umbreon"), mon(Gen2DataPack, "Steelix")).single()
        assertEquals(0.5, steelixIn.worstDefensiveMultiplier!!, 0.0)
        assertEquals(SwitchDefenseTone.STRONG, steelixIn.defenseTone)
    }

    @Test
    fun withoutACalculatorGen12RanksByTypeAndSaysSoButGen3StaysSilent() {
        val ranked = rank(
            Gen1DataPack, mon(Gen1DataPack, "Charizard"),
            mon(Gen1DataPack, "Venusaur", "Razor Leaf"), mon(Gen1DataPack, "Blastoise", "Surf")
        )
        assertEquals(listOf("Blastoise", "Venusaur"), ranked.map { it.speciesName })
        for (rec in ranked) {
            assertEquals(SwitchRecommendationSource.TYPE_FALLBACK, rec.source)
            assertEquals(SwitchConfidenceTier.TYPE_FALLBACK, rec.confidenceTier)
            assertNull(rec.offenseMinPercent)
        }
        val gen3 = SwitchAdvisor.rankSwitches(
            playerParty = listOf(record(25, intArrayOf(33, 0, 0, 0)), record(9, intArrayOf(57, 0, 0, 0))),
            activePlayerSlot = 0, opponent = record(6, intArrayOf(53, 0, 0, 0)),
            profile = RomHackProfile.DEFAULT_FIRERED, dataPack = Gen3VanillaDataPack,
            runtimeTrust = RuntimeRomTrust(), damageEvaluator = { _, _, _ -> null }
        )
        assertTrue(gen3.isEmpty())
    }

    @Test
    fun calculatorEvidenceStillWinsInGen12() {
        val rec = rank(
            Gen1DataPack, mon(Gen1DataPack, "Charizard"), mon(Gen1DataPack, "Blastoise", "Surf")
        ) { _, defender, _ -> SwitchDamageEstimate(90, 110, defender.maxHp, CalcSupport.ESTIMATED) }.single()
        assertEquals(SwitchRecommendationSource.CALCULATOR, rec.source)
        assertEquals(SwitchConfidenceTier.ESTIMATED, rec.confidenceTier)
        assertEquals(60.0, rec.offenseMinPercent!!, 0.0)
    }

    @Test
    fun paralysisIsAppliedToTheBenchRecordButNotTwiceToTheLiveOpponent() {
        // The opponent's live 80 is already quartered. Quartering it again would make a speed 50
        // bench member look faster and earn the bonus.
        fun score(opponentStatus: Long, benchSpeed: Int, benchStatus: Long = 0L) = rank(
            Gen1DataPack, mon(Gen1DataPack, "Charizard", speed = 80, status = opponentStatus),
            mon(Gen1DataPack, "Blastoise", "Surf", speed = benchSpeed, status = benchStatus)
        ).single().score
        assertEquals(score(0L, 50), score(paralysis, 50), 0.0)
        assertTrue(score(paralysis, 90) > score(paralysis, 50))
        assertEquals(score(0L, 50), score(0L, 200, paralysis), 0.0)
    }

    @Test
    fun liveGameBoySpeedIsComparedAsRead() {
        val player = mon(Gen1DataPack, "Pikachu", speed = 60, status = paralysis)
        val enemy = mon(Gen1DataPack, "Snorlax", speed = 50)
        val stages = StatStages(spe = 2)
        val gen1 = SpeedComparison.ofBattlers(player, stages, enemy, StatStages(), Gen1DataPack)
        assertEquals(60 to 50, gen1.playerEffectiveSpeed to gen1.enemyEffectiveSpeed)
        assertEquals(true, gen1.playerMovesFirst)
        assertNull(SpeedComparison.ofBattlers(player, null, enemy, stages, Gen1DataPack).playerMovesFirst)
        // Gen 3: 60 x2 for +2, then quartered.
        val gen3 = SpeedComparison.ofBattlers(player, stages, enemy, StatStages(), Gen3VanillaDataPack)
        assertEquals(30, gen3.playerEffectiveSpeed)
    }

    @Test
    fun categoryFollowsTheMoveTypeBeforeGen4() {
        assertEquals(MoveCategory.PHYSICAL, Gen1DataPack.getMoveByName("Bite")!!.category) // Normal in Gen 1
        assertEquals(PokemonType.NORMAL, Gen1DataPack.getMoveByName("Bite")!!.type)
        assertEquals(MoveCategory.SPECIAL, Gen2DataPack.getMoveByName("Bite")!!.category) // Dark
        assertEquals(MoveCategory.PHYSICAL, Gen2DataPack.getMoveByName("Shadow Ball")!!.category)
    }

    // --- live battle operands -------------------------------------------------------------------

    private val hash = "a".repeat(64)
    private val trust = RuntimeRomTrust(
        matchMethod = ProfileMatchMethod.EXACT_SHA256, detectedSha256 = hash, activeRomSha256 = hash,
        profileVerified = true, memoryLayoutVerified = true, battleStateReadVerified = true,
        profileSha256Hashes = listOf(hash)
    )
    private val red = RomHackProfile(
        id = "gb_red", name = "Red", baseGame = "Red", gameId = 0, engine = "Gen 1", gameDataPackId = Gen1DataPack.id,
        sha256Hashes = listOf(hash), isVerified = true, memoryLayoutVerified = true, battleStateReadVerified = true
    )
    private val crystal = red.copy(id = "gbc_crystal", engine = "Gen 2", gameDataPackId = Gen2DataPack.id)

    private fun battle(player: ParsedPokemon, enemy: ParsedPokemon) = Gen12LiveBattle(
        activePartySlot = 0, player = player, playerStages = StatStages(), enemy = enemy,
        enemyStages = StatStages(def = 2), badgesMask = 0x01,
        playerTypesAreSpeciesTypes = true, enemyTypesAreSpeciesTypes = true
    )

    private fun input(battle: Gen12LiveBattle, vararg bench: ParsedPokemon, gen2: Boolean = false) = SwitchAdvisorInput(
        playerParty = listOf(battle.player) + bench, activePlayerSlot = 0, opponent = battle.enemy, activeEnemySlot = 0,
        profile = if (gen2) crystal else red, dataPack = if (gen2) Gen2DataPack else Gen1DataPack, runtimeTrust = trust,
        enemyStages = battle.enemyStages, gen12Battle = battle
    )

    /** An engine answer of 40..60 damage: like every Gen 1/2 answer it lists all 39 rolls. */
    private val engineAnswer = DamageCalculationResponse(
        success = true, minDamage = 40, maxDamage = 60, range = List(39) { 40 + it * 20 / 38 }, defenderMaxHP = 150
    )

    private fun evaluate(input: SwitchAdvisorInput, seen: MutableList<DamageCalculationRequest> = mutableListOf()) =
        SwitchAdvisorPresenter(calculator = BattleDamageCalculator {
            seen += it
            engineAnswer
        }).evaluateSync(input)

    @Test
    fun theOpponentKeepsItsBattleStatsAndTheBenchItsRecord() {
        val battle = battle(mon(Gen1DataPack, "Rattata", "Tackle"), mon(Gen1DataPack, "Tauros", "Body Slam").copy(defense = 204))
        val bench = mon(Gen1DataPack, "Snorlax", "Body Slam", status = 1L shl 4).copy(attack = 77)
        val seen = mutableListOf<DamageCalculationRequest>()
        val rec = evaluate(input(battle, bench), seen).single()
        assertEquals(SwitchRecommendationSource.CALCULATOR, rec.source)

        val offense = JSONObject(buildCalcRequestJson(seen.single { it.attacker.species == "Snorlax" }))
        // Already doubled by the +2 in the battle struct, so it is sent as final.
        assertEquals(204, offense.getJSONObject("defender").getJSONObject("liveStats").getInt("def"))
        val attacker = offense.getJSONObject("attacker")
        assertEquals(77, attacker.getJSONObject("rawStats").getInt("atk"))
        assertEquals("brn", attacker.getString("status"))
        assertTrue(attacker.getJSONObject("badges").getBoolean("atk"))
        assertFalse(attacker.has("liveStats"))
        val defense = JSONObject(buildCalcRequestJson(seen.single { it.attacker.species == "Tauros" }))
        assertTrue(defense.getJSONObject("attacker").has("liveStats"))
        // What the estimate leaves out is shown with the recommendation.
        assertTrue("eather and screens" in checkNotNull(rec.caveat))
    }

    @Test
    fun hidingFoeIntelKeepsTheGameBoySwitchEstimate() {
        val player = mon(Gen2DataPack, "Rattata", "Tackle")
        val foe = mon(Gen2DataPack, "Typhlosion", "Flamethrower", heldItem = 0x8A).copy(defense = 204)
        val bench = mon(Gen2DataPack, "Blastoise", "Surf")
        val input = input(battle(player, foe), bench, gen2 = true)
        val seen = mutableListOf<DamageCalculationRequest>()

        val rec = evaluate(input.withRevealedOpponent(null), seen).single()
        assertEquals(SwitchRecommendationSource.CALCULATOR, rec.source)
        val offense = JSONObject(buildCalcRequestJson(seen.single()))
        assertEquals(204, offense.getJSONObject("defender").getJSONObject("liveStats").getInt("def"))
        assertFalse(offense.getJSONObject("defender").has("item"))

        seen.clear()
        val intel = FoeIntel(0, moves = listOf(FoeMoveIntel(foe.moves.first(), 1)), item = FoeItemIntel(0x8A, true))
        evaluate(input.withRevealedOpponent(intel), seen)
        val defense = JSONObject(buildCalcRequestJson(seen.single { it.attacker.species == "Typhlosion" }))
        assertEquals("Charcoal", defense.getJSONObject("attacker").getString("item"))
    }

    @Test
    fun aFaintedActivePokemonDoesNotSilenceTheAdvisorButAFaintedOpponentDoes() {
        val living = mon(Gen1DataPack, "Tauros", "Body Slam")
        val fainted = mon(Gen1DataPack, "Rattata", "Tackle").copy(currentHp = 0)
        val bench = mon(Gen1DataPack, "Snorlax", "Body Slam")
        val rec = evaluate(input(battle(fainted, living), bench)).single()
        assertEquals("Snorlax" to SwitchRecommendationSource.CALCULATOR, rec.speciesName to rec.source)
        assertTrue(evaluate(input(battle(bench, living.copy(currentHp = 0)), bench)).isEmpty())
    }

    @Test
    fun aConvertedOpponentIsWithheldByMovesAndSwitchesAlike() {
        val player = mon(Gen2DataPack, "Snorlax", "Body Slam")
        val normal = battle(player, mon(Gen2DataPack, "Porygon2", "Tri Attack"))
        val ghost = normal.copy(enemyTypesAreSpeciesTypes = false)
        val bench = mon(Gen2DataPack, "Tauros", "Body Slam")
        fun shown(battle: Gen12LiveBattle) = BattlePresentationBuilder.build(
            moveInfo = checkNotNull(Gen2DataPack.getMoveByName("Body Slam")), currentPp = 10, attacker = battle.player,
            defender = battle.enemy, profile = crystal, runtimeTrust = trust,
            calculator = BattleDamageCalculator { engineAnswer },
            attackerStages = battle.playerStages, defenderStages = battle.enemyStages, dataPack = Gen2DataPack,
            gen12Battle = battle
        )
        assertEquals(DamageConfidence.ESTIMATE, shown(normal).damageConfidence)
        assertEquals(1, evaluate(input(normal, bench, gen2 = true)).size)

        assertEquals(DamageConfidence.UNAVAILABLE, shown(ghost).damageConfidence)
        assertEquals(DataConfidence.UNAVAILABLE, shown(ghost).effectivenessConfidence)
        assertTrue(CalcLimitation.GEN12_TYPE_CHANGED in shown(ghost).damageLimitations)
        assertTrue(evaluate(input(ghost, bench, gen2 = true)).isEmpty())
        // The active Pokemon's own type change says nothing about the bench.
        assertEquals(1, evaluate(input(normal.copy(playerTypesAreSpeciesTypes = false), bench, gen2 = true)).size)
    }

    private class ManualQueueDispatcher : CoroutineDispatcher() {
        private val queue = ArrayDeque<Runnable>()
        override fun dispatch(context: CoroutineContext, block: Runnable) = queue.addLast(block)
        fun runAll() { while (queue.isNotEmpty()) queue.removeFirst().run() }
    }

    @Test
    fun aLateMoveCalculationNeverReplacesTheMatchupReturnedTo() {
        val player = mon(Gen1DataPack, "Tauros", "Body Slam")
        fun key(enemy: String) = battle(player, mon(Gen1DataPack, enemy)).let {
            BattleMovePresentationCacheKey.from(
                it.player, it.enemy, red, trust, it.playerStages, it.enemyStages,
                BattleHnsCalculationContext(emptyList(), 0, 0, null, null, null, true), it
            )
        }
        fun cards(enemy: String) = listOf(BattlePresentationBuilder.build(
            moveInfo = checkNotNull(Gen1DataPack.getMoveByName("Body Slam")), currentPp = 10, attacker = player,
            defender = mon(Gen1DataPack, enemy), profile = red, runtimeTrust = trust,
            calculator = BattleDamageCalculator { engineAnswer }, dataPack = Gen1DataPack
        ))
        val a = cards("Snorlax")
        val b = cards("Gengar")
        assertNotEquals(a, b)
        // B is overtaken before it starts, and again when it is done but not yet shown.
        for (backgroundFinished in listOf(false, true)) {
            val main = ManualQueueDispatcher()
            val background = ManualQueueDispatcher()
            val scope = CoroutineScope(main + SupervisorJob())
            val presenter = BattleMovePresenter(background)
            var shown = 0
            var calculated = 0
            fun request(enemy: String, cards: List<MovePresentation?>) =
                presenter.requestUpdate(scope, key(enemy), { calculated++; cards }) { shown++ }
            fun drain() = repeat(2) { main.runAll(); background.runAll() }

            request("Snorlax", a)
            drain()
            assertEquals(a, presenter.presentations)
            request("Gengar", b)
            assertTrue("A is not left on screen while B is pending", presenter.presentations.isEmpty())
            main.runAll()
            if (backgroundFinished) background.runAll()

            request("Snorlax", a)
            assertEquals("A is a cache hit", a, presenter.presentations)
            drain()
            assertEquals("late B must be ignored", a, presenter.presentations)
            assertEquals(1, shown)
            assertEquals(if (backgroundFinished) 2 else 1, calculated)

            // B was dropped, not remembered as done or pending.
            request("Gengar", b)
            drain()
            assertEquals(b, presenter.presentations)
            assertEquals(2, shown)
        }
    }

    @Test
    fun aPartyThatIsNotTheOneFightingGetsNoAdvice() {
        val battle = battle(mon(Gen1DataPack, "Rattata"), mon(Gen1DataPack, "Tauros", "Body Slam"))
            .copy(playerConflicts = setOf(Gen12JoinConflict.LEVEL))
        assertTrue(evaluate(input(battle, mon(Gen1DataPack, "Snorlax", "Body Slam"))).isEmpty())
    }

    @Test
    fun everyObservedOperandIsPartOfTheCacheKeys() {
        val player = mon(Gen2DataPack, "Snorlax", "Hidden Power")
        val base = battle(player, mon(Gen2DataPack, "Dragonite", "Outrage"))
        val bench = mon(Gen2DataPack, "Tauros", "Return")
        fun switchKey(battle: Gen12LiveBattle, benched: ParsedPokemon = bench) =
            SwitchAdvisorCacheKey.from(input(battle, benched, gen2 = true))
        fun moveKey(battle: Gen12LiveBattle) = BattleMovePresentationCacheKey.from(
            battle.player, battle.enemy, crystal, trust, battle.playerStages, battle.enemyStages,
            BattleHnsCalculationContext(emptyList(), 0, 0, null, null, null, true), battle
        )
        assertEquals(switchKey(base), switchKey(base.copy()))
        assertEquals(moveKey(base), moveKey(base.copy()))
        for (changed in listOf(
            base.copy(enemy = base.enemy.copy(defense = 1)), base.copy(enemy = base.enemy.copy(spDefense = 1)),
            base.copy(enemyTypesAreSpeciesTypes = false), base.copy(badgesMask = 0),
            base.copy(playerConflicts = setOf(Gen12JoinConflict.DVS))
        )) {
            assertNotEquals(switchKey(base), switchKey(changed))
            assertNotEquals(moveKey(base), moveKey(changed))
        }
        // Hidden Power follows the DVs and Return the happiness.
        assertNotEquals(moveKey(base), moveKey(base.copy(player = player.copy(attackIv = 1))))
        assertNotEquals(switchKey(base), switchKey(base, bench.copy(attackIv = 1)))
        assertNotEquals(switchKey(base), switchKey(base, bench.copy(friendship = 255)))
    }

    @Test
    fun hiddenPowerHasItsDvTypeEverywhere() {
        // 15/13/15/15 is Ice 70.
        val snorlax = mon(Gen2DataPack, "Snorlax", "Hidden Power")
            .copy(attackIv = 15, defenseIv = 13, speedIv = 15, spAttackIv = 15, spDefenseIv = 15)
        val dragonite = mon(Gen2DataPack, "Dragonite", "Outrage")
        val hiddenPower = checkNotNull(Gen2DataPack.getMoveByName("Hidden Power"))
        fun shown(attacker: ParsedPokemon): MovePresentation {
            val battle = battle(attacker, dragonite)
            return BattlePresentationBuilder.build(
                moveInfo = hiddenPower, currentPp = 10, attacker = attacker, defender = dragonite, profile = crystal,
                runtimeTrust = trust, calculator = BattleDamageCalculator { DamageCalculationResponse(success = false) },
                attackerStages = StatStages(), defenderStages = StatStages(), dataPack = Gen2DataPack, gen12Battle = battle
            )
        }
        val ice = shown(snorlax)
        assertEquals("Ice" to MoveCategory.SPECIAL, ice.typeName to ice.category)
        assertEquals("70", ice.powerDisplay)
        assertEquals(EffectivenessLabel.EXTREMELY_EFFECTIVE.displayName, ice.effectiveness)
        // Without the DVs there is no type to show, and Normal would be wrong.
        val unknown = shown(snorlax.copy(ivsEvsKnown = false))
        assertEquals(MoveEffectiveness.UNAVAILABLE to MoveEffectiveness.UNAVAILABLE, unknown.typeName to unknown.effectiveness)
        assertNull(unknown.category)

        val offense = rank(Gen2DataPack, dragonite, snorlax).single()
        assertEquals(PokemonType.ICE to 4.0, offense.bestMoveType to offense.offenseEffectiveness)
        // No STAB for Normal Snorlax, whose damage score then equals that of Psychic Alakazam. Both are
        // hit neutrally by Dragonite's Dragon and Flying, so nothing else separates them.
        val score = { name: String ->
            rank(Gen2DataPack, dragonite, snorlax.copy(species = romId(Gen2DataPack, name))).single().score
        }
        assertEquals(score("Alakazam"), score("Snorlax"), 0.0)
        assertTrue("an Ice type does get STAB", score("Articuno") > score("Snorlax"))

        val party = PartySlotModel.moveOf(snorlax, hiddenPower.id, Gen2DataPack)
        assertEquals(Triple(PokemonType.ICE, MoveCategory.SPECIAL, "70"), Triple(party.type, party.category, party.powerDisplay))
        val tackle = checkNotNull(Gen2DataPack.getMoveByName("Tackle"))
        assertEquals(tackle, PartySlotModel.moveOf(snorlax, tackle.id, Gen2DataPack))
    }

    // --- battle console -------------------------------------------------------------------------

    @Test
    fun gen1HasOneSpecialStageAndStat() {
        val stages = StatStages(spa = 2, spd = 2, spe = -1)
        assertEquals(listOf("Spc" to 2, "Spe" to -1), stages.activeStageChips(1))
        assertEquals(listOf("SpA" to 2, "SpD" to 2, "Spe" to -1), stages.activeStageChips(2))
        assertEquals(listOf("Attack", "Defense", "Speed", "Special", null, "Accuracy", "Evasion"), StatStages.rowNames(1))
        assertEquals("Sp. Def", StatStages.rowNames(2)[4])
        fun names(pack: RetailGbDataPack, profile: RomHackProfile) = ParticipantSummaryBuilder
            .build(mon(pack, "Alakazam"), 0, profile, dataPack = pack).statNames.map { it.first }
        assertEquals(listOf("HP", "Atk", "Def", "Spc", "Spe"), names(Gen1DataPack, red))
        assertEquals(listOf("HP", "Atk", "Def", "SpA", "SpD", "Spe"), names(Gen2DataPack, crystal))
    }

    @Test
    fun battleDetailsListDvsAndStatExp() {
        val player = mon(Gen1DataPack, "Alakazam")
        val rows = PartySlotModel.battleTrainingRows(player, player.copy(ivsEvsKnown = false), 1)
        assertEquals(listOf("HP", "ATK", "DEF", "SPC", "SPE"), rows.map { it.first })
        assertEquals(Triple("SPC", "DV 15\nStat Exp 40000", "DV —\nStat Exp —"), rows[3])
        assertEquals(6, PartySlotModel.battleTrainingRows(player, null, 2).size)
        assertEquals("—", PartySlotModel.battleTrainingRows(player, null, 2)[0].third)
        assertTrue(PartySlotModel.battleTrainingRows(player, player, 3).isEmpty())
        assertTrue(PartySlotModel.battleTrainingRows(null, null, 1).isEmpty())
    }

    // --- party page ----------------------------------------------------------------------------

    @Test
    fun gen1ShowsDvsStatExpAndOneSpecial() {
        val mon = mon(Gen1DataPack, "Alakazam", "Psychic", speed = 103)
        assertEquals(
            listOf(
                PartyStatCell("HP", "150", "DV 13\nStat Exp 65535"),
                PartyStatCell("ATK", "101", "DV 14\nStat Exp 1000"),
                PartyStatCell("DEF", "102", "DV 13\nStat Exp 2000"),
                PartyStatCell("SPC", "104", "DV 15\nStat Exp 40000"),
                null,
                PartyStatCell("SPE", "103", "DV 12\nStat Exp 3000")
            ),
            PartySlotModel.statCells(mon, 1)
        )
        assertNull(PartySlotModel.gbHeldItemLabel(mon, 1, null))
        assertNull(PartySlotModel.hiddenPowerLabel(mon, 1))
        assertTrue("510" !in PartySlotModel.statFooter(mon, 1))
    }

    @Test
    fun gen2ShowsSplitSpecialsHeldItemAndHiddenPower() {
        val mon = mon(Gen2DataPack, "Typhlosion", "Flamethrower", heldItem = 0x8A)
        val cells = PartySlotModel.statCells(mon, 2)
        assertEquals(listOf("HP", "ATK", "DEF", "SPA", "SPD", "SPE"), cells.map { it!!.label })
        assertEquals(listOf("104", "105"), listOf(cells[3]!!.value, cells[4]!!.value))
        assertEquals("DV 15\nStat Exp 40000", cells[4]!!.detail)
        val gold = Gen2MapNames.Variant.GOLD_SILVER
        val crystal = Gen2MapNames.Variant.CRYSTAL
        assertEquals("Held item  Charcoal", PartySlotModel.gbHeldItemLabel(mon, 2, gold))
        assertEquals("Held item  None", PartySlotModel.gbHeldItemLabel(mon.copy(heldItem = 0), 2, gold))
        val crystalOnly = mon.copy(heldItem = 0x73)
        assertEquals("Held item  Unknown (#115)", PartySlotModel.gbHeldItemLabel(crystalOnly, 2, gold))
        assertTrue("Unknown" !in checkNotNull(PartySlotModel.gbHeldItemLabel(crystalOnly, 2, crystal)))
        // Atk 14 and Def 13 select type 2 * 4 + 1; every high bit is set, so power is the maximum.
        assertEquals("Hidden Power  Water 70", PartySlotModel.hiddenPowerLabel(mon, 2))
        assertNull(PartySlotModel.hiddenPowerLabel(mon.copy(isEgg = true), 2))
    }

    @Test
    fun gen3PartyTextIsUnchanged() {
        val mon = record(25, intArrayOf(33, 0, 0, 0)).copy(
            hpEv = 4, attackEv = 252, defenseEv = 0, spAttackEv = 0, spDefenseEv = 0, speedEv = 252
        )
        val cells = PartySlotModel.statCells(mon, 3)
        assertEquals(listOf("HP", "ATK", "DEF", "SPA", "SPD", "SPE"), cells.map { it!!.label })
        assertEquals("IV 14 · EV 252", cells[1]!!.detail)
        assertEquals("EV total  508 / 510", PartySlotModel.statFooter(mon, 3))
        val unknown = mon.copy(ivsEvsKnown = false)
        assertEquals("IV — · EV —", PartySlotModel.statCells(unknown, 3)[0]!!.detail)
        assertEquals("EV total  Unavailable", PartySlotModel.statFooter(unknown, 3))
        assertNull(PartySlotModel.gbHeldItemLabel(mon, 3, null))
        assertNull(PartySlotModel.hiddenPowerLabel(mon, 3))
    }
}
