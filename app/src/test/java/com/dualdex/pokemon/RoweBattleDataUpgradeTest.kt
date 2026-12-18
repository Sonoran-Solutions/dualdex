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
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest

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

    private fun putU16Le(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = (value and 0xFF).toByte()
        buf[offset + 1] = ((value ushr 8) and 0xFF).toByte()
    }

    private fun putU32Le(buf: ByteArray, offset: Int, value: Long) {
        buf[offset] = (value and 0xFFL).toByte()
        buf[offset + 1] = ((value ushr 8) and 0xFFL).toByte()
        buf[offset + 2] = ((value ushr 16) and 0xFFL).toByte()
        buf[offset + 3] = ((value ushr 24) and 0xFFL).toByte()
    }

    private fun encodeGen3Ascii(text: String, width: Int): ByteArray {
        val out = ByteArray(width)
        var idx = 0
        for (ch in text) {
            if (idx >= width - 1) break
            out[idx++] = when (ch) {
                in 'A'..'Z' -> (0xBB + (ch - 'A')).toByte()
                in 'a'..'z' -> (0xD5 + (ch - 'a')).toByte()
                in '0'..'9' -> (0xA1 + (ch - '0')).toByte()
                ' ' -> 0x00.toByte()
                '-' -> 0xAE.toByte()
                else -> 0x00.toByte()
            }
        }
        out[idx] = 0xFF.toByte()
        return out
    }

    @Test
    fun `RoweDataPack runtimeTableConfig pins verified u16 base stats split 3 adaptive rule and live hydration`() {
        val cfg = RoweDataPack.runtimeTableConfig()
        val spSpec = cfg.tables.species
        assertTrue(spSpec.baseStatsVerified)
        assertTrue(spSpec.baseStatsAreU16)
        assertEquals(0, spSpec.hpOffset)
        assertEquals(2, spSpec.atkOffset)
        assertEquals(4, spSpec.defOffset)
        assertEquals(6, spSpec.speOffset)
        assertEquals(8, spSpec.spaOffset)
        assertEquals(10, spSpec.spdOffset)
        assertEquals(12, spSpec.type1Offset)
        assertEquals(13, spSpec.type2Offset)

        val mvSpec = cfg.tables.moves
        assertEquals(MoveCategoryRule.BYTE_FIELD, mvSpec.categoryRule)
        assertEquals(16, mvSpec.splitOffset)
        assertEquals(3, mvSpec.adaptiveSplitByte)
        assertEquals(4, mvSpec.accuracyOffset)
        assertEquals(5, mvSpec.ppOffset)
        assertTrue(mvSpec.accuracyPpVerified)
        assertEquals(false, cfg.tables.items?.descPtrTargetAligned)

        // Build a synthetic ROM matching R.O.W.E.'s exact u16 gBaseStats, +0x10 split gBattleMoves
        // (including split == 3 adaptive moves), and 1-byte-aligned item description pointers.
        val speciesCount = 20
        val moveCount = 20
        val itemCount = 20
        val rom = ByteArray(32 * 1024)
        val baseStatsOff = 0x100
        val speciesNamesOff = 0x1000
        val battleMovesOff = 0x1800
        val moveNamesOff = 0x2800
        val itemsOff = 0x3000
        val itemDescOff = 0x4001 // intentionally 1-byte-aligned (not 4-byte-aligned)

        encodeGen3Ascii("Restores HP", 16).copyInto(rom, itemDescOff)

        fun writeSpecies(id: Int, name: String, hp: Int, atk: Int, def: Int, spe: Int, spa: Int, spd: Int, t1: Int, t2: Int) {
            val row = baseStatsOff + id * 64
            putU16Le(rom, row + 0, hp)
            putU16Le(rom, row + 2, atk)
            putU16Le(rom, row + 4, def)
            putU16Le(rom, row + 6, spe)
            putU16Le(rom, row + 8, spa)
            putU16Le(rom, row + 10, spd)
            rom[row + 12] = t1.toByte()
            rom[row + 13] = t2.toByte()
            encodeGen3Ascii(name, 13).copyInto(rom, speciesNamesOff + id * 13)
        }

        // Species 1 = Arbok (R.O.W.E. Poison/Dark 75/95/75/80/65/79), 2 = Sylveon, 3 = Dragonite, 4..18 = fillers, 19 = empty zero slot
        writeSpecies(1, "Arbok", hp = 75, atk = 95, def = 75, spe = 80, spa = 65, spd = 79, t1 = 3, t2 = 17)
        writeSpecies(2, "Sylveon", hp = 95, atk = 65, def = 65, spe = 60, spa = 110, spd = 130, t1 = 18, t2 = 18)
        writeSpecies(3, "Dragonite", hp = 91, atk = 134, def = 95, spe = 80, spa = 100, spd = 100, t1 = 16, t2 = 2)
        for (id in 4..18) {
            writeSpecies(id, "Mon$id", hp = 60, atk = 65, def = 60, spe = 70, spa = 65, spd = 60, t1 = 0, t2 = 0)
        }

        fun writeMove(id: Int, name: String, power: Int, typeId: Int, acc: Int, pp: Int, split: Int) {
            val row = battleMovesOff + id * 56
            rom[row + 2] = power.toByte()
            rom[row + 3] = typeId.toByte()
            rom[row + 4] = acc.toByte()
            rom[row + 5] = pp.toByte()
            rom[row + 16] = split.toByte()
            encodeGen3Ascii(name, 17).copyInto(rom, moveNamesOff + id * 17)
        }

        writeMove(1, "Cut", power = 70, typeId = 8, acc = 100, pp = 30, split = 0)            // Physical (Steel)
        writeMove(2, "Moonblast", power = 95, typeId = 18, acc = 100, pp = 15, split = 1)     // Special (Fairy)
        writeMove(3, "Growl", power = 0, typeId = 0, acc = 100, pp = 40, split = 2)           // Status
        writeMove(4, "Volt Tackle", power = 90, typeId = 13, acc = 100, pp = 15, split = 3)   // Adaptive (split == 3)
        writeMove(5, "Shell Side Arm", power = 90, typeId = 3, acc = 100, pp = 10, split = 3) // Adaptive (split == 3)
        for (id in 6 until moveCount) {
            writeMove(id, "Move$id", power = 60, typeId = 0, acc = 100, pp = 20, split = 0)
        }

        // Items with 1-byte-aligned description string target pointer at +28 (4-byte-aligned field)
        for (id in 0 until itemCount) {
            val row = itemsOff + id * 56
            if (id > 0) {
                encodeGen3Ascii(if (id == 1) "Potion" else "Item$id", 18).copyInto(rom, row)
            }
            putU32Le(rom, row + 28, RuntimeRomTableReader.ROM_BASE + itemDescOff.toLong())
        }

        val syntheticSpec = RuntimeRomTableSpec(
            id = RoweDataPack.id,
            species = SpeciesTableSpec(
                baseStatsAddress = RuntimeRomTableReader.ROM_BASE + baseStatsOff,
                baseStatsStride = 64,
                count = speciesCount,
                hpOffset = 0,
                atkOffset = 2,
                defOffset = 4,
                speOffset = 6,
                spaOffset = 8,
                spdOffset = 10,
                type1Offset = 12,
                type2Offset = 13,
                namesAddress = RuntimeRomTableReader.ROM_BASE + speciesNamesOff,
                namesStride = 13,
                baseStatsVerified = true,
                baseStatsAreU16 = true
            ),
            moves = MoveTableSpec(
                movesAddress = RuntimeRomTableReader.ROM_BASE + battleMovesOff,
                movesStride = 56,
                count = moveCount,
                powerOffset = 2,
                typeOffset = 3,
                accuracyOffset = 4,
                ppOffset = 5,
                categoryRule = MoveCategoryRule.BYTE_FIELD,
                splitOffset = 16,
                namesAddress = RuntimeRomTableReader.ROM_BASE + moveNamesOff,
                namesStride = 17,
                accuracyPpVerified = true,
                adaptiveSplitByte = 3
            ),
            typeMapping = RoweDataPack.ROWE_TYPE_MAP,
            sanity = SanityProbeSpec(
                minSpeciesCount = 16,
                maxSpeciesCount = speciesCount,
                minMoveCount = 16,
                maxMoveCount = moveCount,
                minNonZeroStatSpeciesRatio = 0.5,
                minValidDecodedNameRatio = 0.7
            ),
            layoutVersion = TableLayoutVersion.GEN3_VANILLA_BYTE,
            items = ItemTableSpec(
                itemsAddress = RuntimeRomTableReader.ROM_BASE + itemsOff,
                itemsStride = 56,
                count = itemCount,
                nameOffset = 0,
                nameMaxLength = 18,
                nameIsPointer = false,
                descPtrOffset = 28,
                descPtrTargetAligned = false
            )
        )
        val syntheticConfig = RuntimeRomTableConfig(
            tables = syntheticSpec,
            generation = 9,
            hasFairyType = true,
            hasPhysicalSpecialSplit = true,
            steelResistsGhostDark = false
        )
        val sha256 = MessageDigest.getInstance("SHA-256").digest(rom).joinToString("") { "%02x".format(it) }

        val hydrator = RuntimeRomPackHydrator()
        val hydration = hydrator.hydrate(rom, syntheticConfig, expectedSha256 = sha256)
        assertTrue("Expected HydrationResult.Success, got $hydration", hydration is HydrationResult.Success)
        val hydrated = (hydration as HydrationResult.Success).pack

        assertTrue(hydrated.speciesBaseStatsVerified)
        assertTrue(hydrated.moveAccuracyPpVerified)
        assertTrue(hydrated.isSpeciesAuthoritative(1))
        val arbok = hydrated.getSpecies(1)!!
        assertEquals("Arbok", arbok.name)
        assertEquals(PokemonType.POISON, arbok.type1)
        assertEquals(PokemonType.DARK, arbok.type2)
        assertEquals(75, arbok.baseHP)
        assertEquals(95, arbok.baseAtk)
        assertEquals(75, arbok.baseDef)
        assertEquals(80, arbok.baseSpe)
        assertEquals(65, arbok.baseSpA)
        assertEquals(79, arbok.baseSpD)
        assertNull("All-zero species row must remain omitted", hydrated.getSpecies(19))

        val cut = hydrated.getMove(1)!!
        assertEquals("Cut", cut.name)
        assertEquals(70, cut.power)
        assertEquals(PokemonType.STEEL, cut.type)
        assertEquals(MoveCategory.PHYSICAL, cut.category)
        assertEquals(100, cut.accuracy)
        assertEquals(30, cut.pp)
        assertTrue(cut.categoryVerified)
        assertTrue(hydrated.isMoveAuthoritative(1))

        val moonblast = hydrated.getMove(2)!!
        assertEquals(MoveCategory.SPECIAL, moonblast.category)
        assertTrue(moonblast.categoryVerified)

        val growl = hydrated.getMove(3)!!
        assertEquals(MoveCategory.STATUS, growl.category)
        assertTrue(growl.categoryVerified)

        for (adaptiveId in listOf(4, 5)) {
            val mv = hydrated.getMove(adaptiveId)!!
            assertFalse("Adaptive split==3 move $adaptiveId must decode with categoryVerified=false", mv.categoryVerified)
            assertFalse("Adaptive split==3 move $adaptiveId must not be move-authoritative", hydrated.isMoveAuthoritative(adaptiveId))
        }
        assertEquals("Potion", hydrated.getItemName(1))

        // Register a live session RuntimeRomDataPack populated directly from the hydrated reader
        // snapshot under R.O.W.E.'s exact ROM SHA-256 and confirm GameDataPackRegistry.resolveForSession
        // serves it directly to CalcRequestBoundary without regressing to 0 base stats or refusing normal moves.
        val readResult = RuntimeRomTableReader.read(rom, syntheticSpec) as RuntimeRomTableResult.Success
        val roweSessionPack = RuntimeRomDataPack(
            romSha256 = RoweDataPack.ROM_SHA256,
            id = "${readResult.snapshot.specId}_runtime",
            generation = 9,
            hasFairyType = true,
            hasPhysicalSpecialSplit = true,
            speciesById = readResult.snapshot.species,
            movesById = readResult.snapshot.moves,
            itemsById = readResult.snapshot.items.mapValues { (id, name) -> RuntimeItemEntry(id, name) },
            typeChart = null,
            steelResistsGhostDark = false,
            speciesBaseStatsVerified = readResult.snapshot.speciesBaseStatsVerified,
            moveAccuracyPpVerified = readResult.snapshot.moveAccuracyPpVerified
        )
        val rowe = bundledRoweProfile()
        val trust = exactRoweTrust(rowe)
        try {
            GameDataPackRegistry.registerRuntimePack(RoweDataPack.ROM_SHA256, roweSessionPack, rowe.id) { true }
            assertSame(roweSessionPack, GameDataPackRegistry.resolveForSession(rowe, RoweDataPack.ROM_SHA256))

            val cutReady = CalcRequestBoundary.build(
                profile = rowe,
                trust = trust,
                request = DamageCalculationRequest(
                    attacker = CalcPokemonInput("Arbok"),
                    defender = CalcPokemonInput("Sylveon"),
                    move = CalcMoveInput("Cut")
                )
            )
            assertTrue("Live hydrated R.O.W.E. Cut must be Ready, got $cutReady", cutReady is CalcRequestOutcome.Ready)
            val cutOps = (cutReady as CalcRequestOutcome.Ready).request.expansionTierBOperands!!
            assertEquals(70, cutOps.power)
            assertEquals("Steel", cutOps.moveType)
            assertEquals("Physical", cutOps.category)
            assertEquals("Live hydrated u16 baseAtk=95 must compute Lv50 Atk=115", 115, cutOps.attack)
            assertEquals("Live hydrated u16 baseDef=65 must compute Lv50 Def=85", 85, cutOps.defense)
            assertEquals("Live hydrated u16 baseHP=95 must compute Lv50 HP=170", 170, cutOps.defenderMaxHp)

            val moonReady = CalcRequestBoundary.build(
                profile = rowe,
                trust = trust,
                request = DamageCalculationRequest(
                    attacker = CalcPokemonInput("Sylveon"),
                    defender = CalcPokemonInput("Dragonite"),
                    move = CalcMoveInput("Moonblast")
                )
            )
            assertTrue("Live hydrated R.O.W.E. Moonblast must be Ready, got $moonReady", moonReady is CalcRequestOutcome.Ready)

            for (adaptiveName in listOf("Volt Tackle", "Shell Side Arm")) {
                val refused = CalcRequestBoundary.build(
                    profile = rowe,
                    trust = trust,
                    request = DamageCalculationRequest(
                        attacker = CalcPokemonInput("Dragonite"),
                        defender = CalcPokemonInput("Sylveon"),
                        move = CalcMoveInput(adaptiveName)
                    )
                )
                assertTrue("Live hydrated adaptive move $adaptiveName must be Refused", refused is CalcRequestOutcome.Refused)
                assertTrue(
                    CalcLimitation.TIER_B_MOVE_NOT_MODELLED in
                        (refused as CalcRequestOutcome.Refused).verdict.blockingLimitations
                )
            }
        } finally {
            GameDataPackRegistry.clearRuntimePack(RoweDataPack.ROM_SHA256)
        }

        // Fail-closed negative checks for u16 base stats, adaptive split byte, and item desc alignment:
        // 1. u16 base stat > 255 fails closed
        val over255Rom = rom.copyOf()
        putU16Le(over255Rom, baseStatsOff + 1 * 64 + 2, 256)
        assertTrue(RuntimeRomTableReader.read(over255Rom, syntheticSpec) is RuntimeRomTableResult.Unavailable)

        // 2. u16 partial zero base stat fails closed
        val partialZeroRom = rom.copyOf()
        putU16Le(partialZeroRom, baseStatsOff + 1 * 64 + 4, 0)
        assertTrue(RuntimeRomTableReader.read(partialZeroRom, syntheticSpec) is RuntimeRomTableResult.Unavailable)

        // 3. Unknown split byte (4 != adaptiveSplitByte 3) still fails closed
        val badSplitRom = rom.copyOf()
        badSplitRom[battleMovesOff + 4 * 56 + 16] = 4
        assertTrue(RuntimeRomTableReader.read(badSplitRom, syntheticSpec) is RuntimeRomTableResult.Unavailable)

        // 4. Invalid adaptiveSplitByte colliding with 0/1/2 fails closed
        val badAdaptiveSpec = syntheticSpec.copy(moves = syntheticSpec.moves.copy(adaptiveSplitByte = 1))
        assertTrue(RuntimeRomTableReader.read(rom, badAdaptiveSpec) is RuntimeRomTableResult.Unavailable)

        // 5. Default descPtrTargetAligned = true still rejects 1-byte-aligned item desc pointers
        val strictItemSpec = syntheticSpec.copy(items = syntheticSpec.items!!.copy(descPtrTargetAligned = true))
        assertTrue(RuntimeRomTableReader.read(rom, strictItemSpec) is RuntimeRomTableResult.Unavailable)
    }
}
