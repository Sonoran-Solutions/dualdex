package com.dualdex.battle

import com.dualdex.calculator.CalcSupport
import com.dualdex.companion.ui.PartyStatCell
import com.dualdex.companion.ui.PartySlotModel
import com.dualdex.pokemon.Gen3VanillaDataPack
import com.dualdex.pokemon.MoveCategory
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.pokemon.PokemonType
import com.dualdex.pokemon.gen12.Gen1DataPack
import com.dualdex.pokemon.gen12.Gen2DataPack
import com.dualdex.pokemon.gen12.RetailGbDataPack
import com.dualdex.romhack.RomHackProfile
import com.dualdex.romhack.RuntimeRomTrust
import org.junit.Assert.assertEquals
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
        return record(romId(pack, name), ids, speed, status, heldItem)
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
        assertNull(PartySlotModel.gbHeldItemLabel(mon, 1))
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
        assertEquals("Held item  Charcoal", PartySlotModel.gbHeldItemLabel(mon, 2))
        assertEquals("Held item  None", PartySlotModel.gbHeldItemLabel(mon.copy(heldItem = 0), 2))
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
        assertNull(PartySlotModel.gbHeldItemLabel(mon, 3))
        assertNull(PartySlotModel.hiddenPowerLabel(mon, 3))
    }
}
