package com.dualdex.pokemon

import com.dualdex.calculator.CalcLimitation
import com.dualdex.calculator.CalcMoveInput
import com.dualdex.calculator.CalcPokemonInput
import com.dualdex.calculator.CalcRequestBoundary
import com.dualdex.calculator.CalcRequestOutcome
import com.dualdex.calculator.CalcRuleset
import com.dualdex.calculator.CalcSupport
import com.dualdex.calculator.DamageCalculationRequest
import com.dualdex.pokemon.rowe.RoweBaseStatsTable
import com.dualdex.pokemon.rowe.RoweDataPack
import com.dualdex.pokemon.rowe.RoweMoveMetaTable
import com.dualdex.romhack.ProfileLoader
import com.dualdex.romhack.RomCompatibility
import com.dualdex.romhack.RomHackProfile
import com.dualdex.romhack.RuntimeRomTrust
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class RoweBattleDataUpgradeTest {

    private fun bundledRoweProfile(): RomHackProfile {
        val file = generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
            .map { File(it, "app/src/main/assets/profiles/rowe.json") }
            .first { it.isFile }
        return ProfileLoader.parseValidatedProfile(file.readText())
    }

    private fun exactRoweTrust(profile: RomHackProfile): RuntimeRomTrust =
        RuntimeRomTrust.from(RomCompatibility.verified(profile, RoweDataPack.ROM_SHA256), RoweDataPack.ROM_SHA256)

    @Test
    fun `RoweBaseStatsTable exposes verified u16 base stats and R O W E species buffs`() {
        RoweDataPack.clearHydratedRom()
        assertEquals(RoweDataPack.ROM_SHA256, RoweBaseStatsTable.ROM_SHA256)
        assertEquals(1960, RoweBaseStatsTable.SPECIES_COUNT)

        // Arbok (24) is buffed to Poison/Dark 75/95/75/65/79/80 in R.O.W.E. v2.1.9.1
        val arbok = RoweDataPack.getSpecies(24)
        assertNotNull(arbok)
        assertEquals(PokemonType.POISON, arbok!!.type1)
        assertEquals(PokemonType.DARK, arbok.type2)
        assertEquals(75, arbok.baseHP)
        assertEquals(95, arbok.baseAtk)
        assertEquals(75, arbok.baseDef)
        assertEquals(65, arbok.baseSpA)
        assertEquals(79, arbok.baseSpD)
        assertEquals(80, arbok.baseSpe)
        assertTrue(RoweDataPack.isSpeciesAuthoritative(24))

        // Raichu (26) is buffed to 70/100/55/100/80/110
        val raichu = RoweDataPack.getSpecies(26)
        assertNotNull(raichu)
        assertEquals(70, raichu!!.baseHP)
        assertEquals(100, raichu.baseAtk)
        assertEquals(100, raichu.baseSpA)
        assertEquals(110, raichu.baseSpe)

        // Alternate-form numeric slots (1551 Alolan Rattata, 1574 Galarian Farfetch'd) are verified in table
        assertTrue(RoweBaseStatsTable.hasNonZeroStats(1551))
        assertEquals(30, RoweBaseStatsTable.baseHp(1551))
        assertEquals(56, RoweBaseStatsTable.baseAtk(1551))
        assertEquals(72, RoweBaseStatsTable.baseSpe(1551))
        assertEquals(17, RoweBaseStatsTable.type1Id(1551))
        assertEquals(0, RoweBaseStatsTable.type2Id(1551))

        assertTrue(RoweBaseStatsTable.hasNonZeroStats(1574))
        assertEquals(52, RoweBaseStatsTable.baseHp(1574))
        assertEquals(95, RoweBaseStatsTable.baseAtk(1574))
        assertEquals(1, RoweBaseStatsTable.type1Id(1574))
        assertEquals(1, RoweBaseStatsTable.type2Id(1574))
    }

    @Test
    fun `RoweMoveMetaTable applies exact R O W E powers types splits and refuses adaptive split 3 moves`() {
        RoweDataPack.clearHydratedRom()
        assertEquals(RoweDataPack.ROM_SHA256, RoweMoveMetaTable.ROM_SHA256)
        assertEquals(943, RoweMoveMetaTable.MOVE_COUNT)

        // R.O.W.E. edited moves: Cut = 70 Steel Physical, Strength = 80 Fighting Physical, Fire Blast = 120 Fire Special
        val cut = RoweDataPack.getMove(15)!!
        assertEquals(70, cut.power)
        assertEquals(PokemonType.STEEL, cut.type)
        assertEquals(MoveCategory.PHYSICAL, cut.category)
        assertTrue(cut.categoryVerified)
        assertTrue(RoweDataPack.isMoveAuthoritative(15))

        val strength = RoweDataPack.getMove(70)!!
        assertEquals(80, strength.power)
        assertEquals(PokemonType.FIGHTING, strength.type)
        assertEquals(MoveCategory.PHYSICAL, strength.category)
        assertTrue(strength.categoryVerified)

        val fireBlast = RoweDataPack.getMove(126)!!
        assertEquals(120, fireBlast.power)
        assertEquals(PokemonType.FIRE, fireBlast.type)
        assertEquals(MoveCategory.SPECIAL, fireBlast.category)
        assertTrue(fireBlast.categoryVerified)

        // Adaptive split == 3 moves (344 Volt Tackle, 729 Shell Side Arm, 825 Seasonal Beam) stay fail-closed
        for (adaptiveId in listOf(344, 729, 825)) {
            assertTrue("Move $adaptiveId must be marked adaptive", RoweMoveMetaTable.isAdaptiveSplit(adaptiveId))
            assertFalse("Adaptive move $adaptiveId must not have verified split", RoweMoveMetaTable.isSplitVerified(adaptiveId))
        }
        val voltTackle = RoweDataPack.getMove(344)!!
        assertEquals(90, voltTackle.power)
        assertFalse("Adaptive Volt Tackle (split==3) must stay categoryVerified=false", voltTackle.categoryVerified)
        assertFalse("Adaptive Volt Tackle must not be move-authoritative", RoweDataPack.isMoveAuthoritative(344))

        // Post-Gen-6 shifted move IDs (>= 622) are withheld from static RoweDataPack (no MoveDatabase Z-move mismatch)
        assertNull("Shifted move ID 622 must not map to MoveDatabase Z-move statically", RoweDataPack.getMove(622))
        assertNull(RoweDataPack.getMove(729))
        assertNull(RoweDataPack.getMove(825))
    }

    @Test
    fun `R O W E Singles calculation unlocks with exact ROM powers and refuses adaptive split 3 moves`() {
        RoweDataPack.clearHydratedRom()
        val rowe = bundledRoweProfile()
        val trust = exactRoweTrust(rowe)

        // Cut (70 Steel Physical in R.O.W.E.) unlocks cleanly under EXPANSION_TIER_B with R.O.W.E. stats
        val cutOutcome = CalcRequestBoundary.build(
            profile = rowe,
            trust = trust,
            request = DamageCalculationRequest(
                attacker = CalcPokemonInput("Scizor"),
                defender = CalcPokemonInput("Sylveon"),
                move = CalcMoveInput("Cut")
            )
        )
        assertTrue("Expected Ready for R.O.W.E. Cut, got $cutOutcome", cutOutcome is CalcRequestOutcome.Ready)
        val cutReady = cutOutcome as CalcRequestOutcome.Ready
        assertEquals(CalcRuleset.EXPANSION_TIER_B, cutReady.verdict.ruleset)
        assertEquals(CalcSupport.ESTIMATED, cutReady.verdict.support)
        val cutOps = cutReady.request.expansionTierBOperands!!
        assertEquals(70, cutOps.power)
        assertEquals("Steel", cutOps.moveType)
        assertEquals("Physical", cutOps.category)

        // Strength (80 Fighting Physical in R.O.W.E.) unlocks cleanly with R.O.W.E. edited type
        val strengthOutcome = CalcRequestBoundary.build(
            profile = rowe,
            trust = trust,
            request = DamageCalculationRequest(
                attacker = CalcPokemonInput("Dragonite"),
                defender = CalcPokemonInput("Snorlax"),
                move = CalcMoveInput("Strength")
            )
        )
        assertTrue("Expected Ready for R.O.W.E. Strength, got $strengthOutcome", strengthOutcome is CalcRequestOutcome.Ready)
        val strengthOps = (strengthOutcome as CalcRequestOutcome.Ready).request.expansionTierBOperands!!
        assertEquals(80, strengthOps.power)
        assertEquals("Fighting", strengthOps.moveType)
        assertEquals("Physical", strengthOps.category)

        // Adaptive split == 3 move (Volt Tackle, id 344) is strictly refused
        val voltOutcome = CalcRequestBoundary.build(
            profile = rowe,
            trust = trust,
            request = DamageCalculationRequest(
                attacker = CalcPokemonInput("Pikachu"),
                defender = CalcPokemonInput("Dragonite"),
                move = CalcMoveInput("Volt Tackle")
            )
        )
        assertTrue("Adaptive split==3 move must be Refused, got $voltOutcome", voltOutcome is CalcRequestOutcome.Refused)
        assertTrue(
            CalcLimitation.TIER_B_MOVE_NOT_MODELLED in
                (voltOutcome as CalcRequestOutcome.Refused).verdict.blockingLimitations
        )

        // Hydrated adaptive split == 3 move (729 Shell Side Arm) also fails closed even when hydrated
        val hydratedAdaptivePack = RuntimeRomDataPack(
            romSha256 = RoweDataPack.ROM_SHA256,
            id = "rowe_2_1_9_1_runtime",
            generation = 9,
            hasFairyType = true,
            hasPhysicalSpecialSplit = true,
            speciesById = mapOf(
                149 to SpeciesInfo(149, "Dragonite", PokemonType.DRAGON, PokemonType.FLYING, 91, 134, 95, 100, 100, 80),
                700 to SpeciesInfo(700, "Sylveon", PokemonType.FAIRY, null, 95, 65, 65, 110, 130, 60)
            ),
            movesById = mapOf(
                729 to MoveInfo(729, "Shell Side Arm", PokemonType.POISON, MoveCategory.SPECIAL, 90, 100, 10, categoryVerified = false)
            ),
            itemsById = emptyMap(),
            typeChart = null
        )
        try {
            GameDataPackRegistry.registerRuntimePack(RoweDataPack.ROM_SHA256, hydratedAdaptivePack, rowe.id) { true }
            val shellOutcome = CalcRequestBoundary.build(
                profile = rowe,
                trust = trust,
                request = DamageCalculationRequest(
                    attacker = CalcPokemonInput("Dragonite"),
                    defender = CalcPokemonInput("Sylveon"),
                    move = CalcMoveInput("Shell Side Arm")
                )
            )
            assertTrue(shellOutcome is CalcRequestOutcome.Refused)
            assertTrue(
                CalcLimitation.TIER_B_MOVE_NOT_MODELLED in
                    (shellOutcome as CalcRequestOutcome.Refused).verdict.blockingLimitations
            )
        } finally {
            GameDataPackRegistry.clearRuntimePack(RoweDataPack.ROM_SHA256)
        }
    }
}
