package com.dualdex.pokemon

import com.dualdex.battle.BattlePresence
import com.dualdex.calculator.CalcCapabilityPolicy
import com.dualdex.calculator.CalcInputField
import com.dualdex.calculator.CalcInputOrigin
import com.dualdex.calculator.CalcLimitation
import com.dualdex.calculator.CalcMoveInput
import com.dualdex.calculator.CalcPokemonInput
import com.dualdex.calculator.CalcRawStats
import com.dualdex.calculator.CalcRequestBoundary
import com.dualdex.calculator.CalcRequestOutcome
import com.dualdex.calculator.CalcRuleset
import com.dualdex.calculator.CalcSupport
import com.dualdex.calculator.CalcUnboundParticipant
import com.dualdex.calculator.DamageCalculationRequest
import com.dualdex.calculator.StatBlock
import com.dualdex.romhack.ProfileLoader
import com.dualdex.romhack.ProfileMatchMethod
import com.dualdex.romhack.RomCompatibility
import com.dualdex.romhack.RomCompatibilityStatus
import com.dualdex.romhack.RomHackDetector
import com.dualdex.romhack.RomHackProfile
import com.dualdex.romhack.RuntimeRomTrust
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class Wave2ExpansionPackTest {

    private data class ExpectedHack(
        val id: String,
        val gameId: Int,
        val sha256: String,
        val romLength: Long,
        val playerPartyOffset: Long,
        val enemyPartyOffset: Long,
        val isPartyVerified: Boolean,
        val configProvider: () -> RuntimeRomTableConfig
    )

    private val wave2Hacks = listOf(
        ExpectedHack(
            id = ReviewedExpansionConfigs.EMERALD_IMPERIUM_ID,
            gameId = 13,
            sha256 = ReviewedExpansionConfigs.EMERALD_IMPERIUM_SHA256,
            romLength = 33_554_432L,
            playerPartyOffset = 0x020375F8L,
            enemyPartyOffset = 0x02037850L,
            isPartyVerified = true,
            configProvider = ReviewedExpansionConfigs::emeraldImperiumConfig
        ),
        ExpectedHack(
            id = ReviewedExpansionConfigs.EMERALD_SEAGLASS_ID,
            gameId = 14,
            sha256 = ReviewedExpansionConfigs.EMERALD_SEAGLASS_SHA256,
            romLength = 16_777_216L,
            playerPartyOffset = 0x02019C20L,
            enemyPartyOffset = 0x02019E78L,
            isPartyVerified = true,
            configProvider = ReviewedExpansionConfigs::emeraldSeaglassConfig
        ),
        ExpectedHack(
            id = ReviewedExpansionConfigs.POKEMON_LAZARUS_ID,
            gameId = 15,
            sha256 = ReviewedExpansionConfigs.POKEMON_LAZARUS_SHA256,
            romLength = 33_554_432L,
            playerPartyOffset = 0x0201B960L,
            enemyPartyOffset = 0x0201BBB8L,
            isPartyVerified = true,
            configProvider = ReviewedExpansionConfigs::pokemonLazarusConfig
        )
    )

    private fun repositoryRoot(): File =
        generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
            .firstOrNull { File(it, "app/src/main/assets/profiles/emerald_imperium.json").isFile }
            ?: throw AssertionError("Unable to locate DualDex repository root")

    private fun loadBundledProfiles(): List<RomHackProfile> {
        val dir = File(repositoryRoot(), "app/src/main/assets/profiles")
        return dir.listFiles { file -> file.extension == "json" }
            ?.sortedBy { it.name }
            ?.map { ProfileLoader.parseValidatedProfile(it.readText()) }
            ?: throw AssertionError("No bundled profiles found")
    }

    private fun gbaHeader(title: String, code: String): ByteArray = ByteArray(192).also {
        title.toByteArray(Charsets.US_ASCII).copyInto(it, 160)
        code.toByteArray(Charsets.US_ASCII).copyInto(it, 172)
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

    private fun packExpansionCombatWord(typeId: Int, category: Int, power: Int): Int =
        (typeId and 0x1F) or ((category and 0x03) shl 5) or ((power and 0x1FF) shl 7)

    private fun packExpansionAccuracyWord(accuracy: Int, target: Int = 0): Int =
        (accuracy and 0x7F) or ((target and 0x1FF) shl 7)

    private fun encodeGen3(text: String): ByteArray {
        val out = ByteArray(text.length + 1)
        for (i in text.indices) {
            out[i] = when (val ch = text[i]) {
                ' ' -> 0x00
                '\n' -> 0xFE
                'é' -> 0x1B
                '&' -> 0x2D
                ';' -> 0x36
                '%' -> 0x5B
                '(' -> 0x5C
                ')' -> 0x5D
                '!' -> 0xAB
                '?' -> 0xAC
                '.' -> 0xAD
                '-' -> 0xAE
                ',' -> 0xB8
                '/' -> 0xBA
                ':' -> 0xF0
                in '0'..'9' -> 0xA1 + (ch - '0')
                in 'A'..'Z' -> 0xBB + (ch - 'A')
                in 'a'..'z' -> 0xD5 + (ch - 'a')
                else -> error("Unsupported synthetic test glyph: $ch")
            }.toByte()
        }
        out[text.length] = 0xFF.toByte()
        return out
    }

    @Test
    fun `Wave 2 Expansion profiles enforce exact SHA-256 verification and fail-closed gates`() {
        val profiles = loadBundledProfiles()
        val byId = profiles.associateBy { it.id }

        for (hack in wave2Hacks) {
            val profile = byId.getValue(hack.id)
            assertEquals("Emerald", profile.baseGame)
            assertEquals("pokeemerald-expansion", profile.engine)
            assertEquals(hack.gameId, profile.gameId)
            assertEquals(hack.playerPartyOffset, profile.playerPartyOffset)
            assertEquals(hack.enemyPartyOffset, profile.enemyPartyOffset)
            assertEquals(listOf(hack.sha256), profile.sha256Hashes)
            assertTrue(profile.hasEvs)
            assertTrue(profile.hasIvs)
            assertTrue(profile.hasPhysSpecSplit)
            assertFalse(profile.steelResistsGhostDark)
            assertEquals("${hack.id} isVerified", hack.isPartyVerified, profile.isVerified)
            assertEquals("${hack.id} memoryLayoutVerified", hack.isPartyVerified, profile.memoryLayoutVerified)
            // Wave 4-5: 2-boot wild-Single lifecycle + read-only battle UI/cursor evidence
            // (docs/EXPANSION_TRIO_LIVE_EVIDENCE.md) unlocks battleStateReadVerified, battleUiVerified,
            // commandCursorVerified, and moveCursorVerified; moveSelectionVerified, party cursors, and
            // interactiveControlsVerified stay fail-closed.
            assertTrue("${hack.id} battleStateReadVerified is 2-boot verified", profile.battleStateReadVerified)
            assertTrue("${hack.id} battleUiVerified is 2-boot verified", profile.battleUiVerified)
            assertTrue("${hack.id} commandCursorVerified is 2-boot verified", profile.commandCursorVerified)
            assertTrue("${hack.id} moveCursorVerified is 2-boot verified", profile.moveCursorVerified)
            assertFalse("${hack.id} moveSelectionVerified must stay false", profile.moveSelectionVerified)
            assertFalse("${hack.id} partyCursorVerified must stay false", profile.partyCursorVerified)
            assertFalse("${hack.id} interactiveControlsVerified must stay false", profile.interactiveControlsVerified)
            assertTrue(
                "${hack.id} must never list bare BPEE/BPRE in headerTitles",
                profile.headerTitles.none { it.equals("BPEE", ignoreCase = true) || it.equals("BPRE", ignoreCase = true) }
            )

            for (sha in listOf(hack.sha256, hack.sha256.uppercase())) {
                for (name in listOf("rom.gba", "Pokemon Emerald.gba", "")) {
                    val result = RomHackDetector.detectCompatibilityFromBytes(
                        headerBytes = gbaHeader("POKEMON EMER", "BPEE"),
                        sha256 = sha,
                        profiles = profiles,
                        fileName = name,
                        romLength = hack.romLength
                    )
                    assertEquals(hack.id, result.profile.id)
                    assertEquals(ProfileMatchMethod.EXACT_SHA256, result.matchMethod)
                    val trust = RuntimeRomTrust.from(result, sha)
                    if (hack.isPartyVerified) {
                        assertEquals(RomCompatibilityStatus.VERIFIED, result.status)
                        assertTrue(result.mayReadLiveMemory)
                        assertTrue(trust.mayReadLiveMemory)
                    } else {
                        assertEquals(RomCompatibilityStatus.RECOGNIZED_UNVERIFIED, result.status)
                        assertFalse(result.mayReadLiveMemory)
                        assertFalse(trust.mayReadLiveMemory)
                    }
                    assertEquals(
                        "${hack.id} live battle reads follow exact-SHA verification",
                        hack.isPartyVerified,
                        trust.mayReadBattleState
                    )
                }
            }

            // Altered hash with bare Emerald header never matches or verifies as this hack.
            val alteredSha = hack.sha256.dropLast(1) + if (hack.sha256.endsWith("0")) "1" else "0"
            val nonMatching = RomHackDetector.detectCompatibilityFromBytes(
                headerBytes = gbaHeader("POKEMON EMER", "BPEE"),
                sha256 = alteredSha,
                profiles = profiles,
                fileName = "rom.gba",
                romLength = hack.romLength
            )
            assertNotEquals(hack.id, nonMatching.profile.id)
            assertFalse(nonMatching.mayReadLiveMemory)
            assertFalse(RuntimeRomTrust.from(nonMatching, alteredSha).mayReadLiveMemory)
        }
    }

    @Test
    fun `ReviewedRomConfigs and defaultReviewedConfigs register all three Wave 2 Expansion configs`() {
        val configs = RuntimeRomPackHydrator.defaultReviewedConfigs()
        assertEquals(configs, ReviewedRomConfigs.all())

        for (hack in wave2Hacks) {
            val config = configs[hack.sha256]
            assertNotNull("defaultReviewedConfigs must contain ${hack.id}", config)
            assertEquals(hack.configProvider(), config)
            assertEquals(TableLayoutVersion.EXPANSION_V1_9_BITFIELD, config!!.tables.layoutVersion)
            assertEquals(MoveCategoryRule.PACKED_BITFIELD, config.tables.moves.categoryRule)
            assertEquals(RuntimeTypeChartEncoding.EXPANSION_UQ4_12_U32_MATRIX, config.typeChart?.encoding)
            assertEquals(21, config.typeChart?.count)
            assertTrue(config.hasFairyType)
            assertTrue(config.hasStellarType)
            assertTrue(config.hasPhysicalSpecialSplit)
            assertFalse(config.steelResistsGhostDark)
        }
    }

    @Test
    fun `hydrator decodes wide Expansion species, sparse disabled families, all-zero items, extended glyphs, and u32 UQ4_12 type chart`() {
        val speciesStrides = listOf(260, 208, 212)
        for (speciesStride in speciesStrides) {
            val rom = ByteArray(1024 * 1024)
            val speciesOff = 0x10000
            val speciesCount = 40
            val movesOff = 0x30000
            val movesStride = 52
            val moveCount = 40
            val itemsOff = 0x40000
            val itemsStride = 80
            val itemCount = 24
            val chartOff = 0x50000
            var stringPool = 0x60000

            fun allocAlignedString(text: String): Long {
                val enc = encodeGen3(text)
                enc.copyInto(rom, stringPool)
                val addr = RuntimeRomTableReader.ROM_BASE + stringPool.toLong()
                stringPool = (stringPool + enc.size + 3) and 3.inv()
                return addr
            }

            // Populate 14/39 (~35.9%) species slots to mirror disabled-family tables in Seaglass/Lazarus;
            // leave the rest strictly all-zero.
            val enabledSpecies = setOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 25, 30)
            for (id in enabledSpecies) {
                val r = speciesOff + id * speciesStride
                rom[r + 0] = 35
                rom[r + 1] = 55
                rom[r + 2] = 40
                rom[r + 3] = 90
                rom[r + 4] = 50
                rom[r + 5] = 50
                when (id) {
                    25 -> {
                        rom[r + 6] = 14 // Expansion TYPE_ELECTRIC
                        rom[r + 7] = 14
                    }
                    30 -> {
                        rom[r + 6] = 19 // Expansion TYPE_FAIRY
                        rom[r + 7] = 0  // TYPE_NONE (monotype)
                    }
                    else -> {
                        rom[r + 6] = 13 // Expansion TYPE_GRASS
                        rom[r + 7] = 4  // Expansion TYPE_POISON
                    }
                }
                val name = when (id) {
                    25 -> "Pikachu"
                    30 -> "Sylveon"
                    else -> "Mon$id"
                }
                encodeGen3(name).copyInto(rom, r + 0x2C)
            }

            // Moves table (EXPANSION_V1_9_BITFIELD packed combat word at +0x0A, acc at +0x0C, pp at +0x0E)
            putU32Le(rom, movesOff, allocAlignedString("-"))
            putU16Le(rom, movesOff + 0x0A, packExpansionCombatWord(0, 2, 0))
            for (id in 1 until moveCount) {
                val r = movesOff + id * movesStride
                val name = when (id) {
                    33 -> "Tackle"
                    35 -> "Moonblast"
                    else -> "Move$id"
                }
                putU32Le(rom, r, allocAlignedString(name))
                val (typeId, cat, power) = when (id) {
                    33 -> Triple(1, 0, 40)   // Normal, Physical, 40
                    35 -> Triple(19, 1, 95)  // Fairy, Special, 95
                    else -> Triple(11, 1, 80)
                }
                putU16Le(rom, r + 0x0A, packExpansionCombatWord(typeId, cat, power))
                putU16Le(rom, r + 0x0C, packExpansionAccuracyWord(100, target = 0))
                rom[r + 0x0E] = 15
            }

            // Items table: leave slots 18 and 19 strictly all-zero (like Imperium unused item slots),
            // and exercise extended Gen 3 punctuation glyphs (&, ;, %, (, )) in descriptions.
            putU32Le(rom, itemsOff + 0x0C, allocAlignedString(""))
            encodeGen3("????????").copyInto(rom, itemsOff + 0x14)
            for (id in 1 until itemCount) {
                if (id == 18 || id == 19) continue
                val r = itemsOff + id * itemsStride
                putU32Le(rom, r + 0x0C, allocAlignedString("Restores 50% HP & stat(s); item $id."))
                val itemName = if (id == 1) "Master Ball" else "Item$id"
                encodeGen3(itemName).copyInto(rom, r + 0x14)
            }

            // 21x21 u32 UQ4.12 type chart (all cells default to 0x1000 = 1.0x)
            val dim = 21
            for (a in 0 until dim) {
                for (d in 0 until dim) {
                    putU32Le(rom, chartOff + (a * dim + d) * 4, 0x1000L)
                }
            }
            // Fairy (19) -> Dragon (17) = 2.0x; Dragon (17) -> Fairy (19) = 0.0x; Fire (11) -> Water (12) = 0.5x
            putU32Le(rom, chartOff + (19 * dim + 17) * 4, 0x2000L)
            putU32Le(rom, chartOff + (17 * dim + 19) * 4, 0x0000L)
            putU32Le(rom, chartOff + (11 * dim + 12) * 4, 0x0800L)

            val config = RuntimeRomTableConfig(
                tables = RuntimeRomTableSpec(
                    id = "synthetic_exp_stride_$speciesStride",
                    species = SpeciesTableSpec(
                        baseStatsAddress = RuntimeRomTableReader.ROM_BASE + speciesOff,
                        baseStatsStride = speciesStride,
                        count = speciesCount,
                        inlineNameOffset = 0x2C,
                        inlineNameMaxLength = 13,
                        inlineNameIsPointer = false,
                        baseStatsVerified = true
                    ),
                    moves = MoveTableSpec(
                        movesAddress = RuntimeRomTableReader.ROM_BASE + movesOff,
                        movesStride = movesStride,
                        count = moveCount,
                        categoryRule = MoveCategoryRule.PACKED_BITFIELD,
                        inlineNameOffset = 0,
                        inlineNameIsPointer = true,
                        packedCombatWordOffset = 0x0A,
                        packedAccuracyWordOffset = 0x0C,
                        ppOffset = 0x0E,
                        accuracyPpVerified = true
                    ),
                    typeMapping = RuntimeRomTableReader.EXPANSION_TYPE_MAP,
                    sanity = SanityProbeSpec(
                        minSpeciesCount = 16,
                        maxSpeciesCount = 100,
                        minMoveCount = 16,
                        maxMoveCount = 100,
                        minNonZeroStatSpeciesRatio = 0.25,
                        minValidDecodedNameRatio = 0.8,
                        expectedMoveAnchors = mapOf(33 to 40),
                        expectedSpeciesAnchors = mapOf(25 to (PokemonType.ELECTRIC to null))
                    ),
                    layoutVersion = TableLayoutVersion.EXPANSION_V1_9_BITFIELD,
                    layoutRevisionId = "EXPANSION_V1_9_BITFIELD",
                    items = ItemTableSpec(
                        itemsAddress = RuntimeRomTableReader.ROM_BASE + itemsOff,
                        itemsStride = itemsStride,
                        count = itemCount,
                        nameOffset = 0x14,
                        nameMaxLength = 20,
                        nameIsPointer = false,
                        descPtrOffset = 0x0C
                    )
                ),
                generation = 9,
                hasFairyType = true,
                hasPhysicalSpecialSplit = true,
                steelResistsGhostDark = false,
                typeChart = RuntimeTypeChartSpec(
                    address = RuntimeRomTableReader.ROM_BASE + chartOff,
                    count = dim,
                    encoding = RuntimeTypeChartEncoding.EXPANSION_UQ4_12_U32_MATRIX
                ),
                hasStellarType = true
            )

            val hydrator = RuntimeRomPackHydrator()
            val result = hydrator.hydrate(rom, config)
            assertTrue("Expected hydration success for stride $speciesStride, got $result", result is HydrationResult.Success)
            val pack = (result as HydrationResult.Success).pack

            assertEquals("Pikachu", pack.getSpecies(25)?.name)
            assertEquals("Sylveon", pack.getSpecies(30)?.name)
            assertEquals(PokemonType.FAIRY, pack.getSpecies(30)?.type1)
            assertNull(pack.getSpecies(30)?.type2)
            assertNull("Disabled all-zero species slot 15 must stay absent", pack.getSpecies(15))
            assertEquals("Tackle", pack.getMove(33)?.name)
            assertEquals(40, pack.getMove(33)?.power)
            assertEquals(MoveCategory.PHYSICAL, pack.getMove(33)?.category)
            assertEquals("Moonblast", pack.getMove(35)?.name)
            assertEquals(MoveCategory.SPECIAL, pack.getMove(35)?.category)
            assertEquals("Master Ball", pack.getItemName(1))
            assertNull("All-zero unused item slot 18 must stay absent", pack.getItem(18))
            assertEquals(2.0, pack.getEffectiveness(PokemonType.FAIRY, PokemonType.DRAGON), 0.0)
            assertEquals(0.0, pack.getEffectiveness(PokemonType.DRAGON, PokemonType.FAIRY), 0.0)
            assertEquals(0.5, pack.getEffectiveness(PokemonType.FIRE, PokemonType.WATER), 0.0)
            assertEquals(1.0, pack.getEffectiveness(PokemonType.GHOST, PokemonType.STEEL), 0.0)

            // Fail closed: non-zero upper 16 bits in u32 UQ4.12 type chart cell must be rejected.
            val badChartRom = rom.copyOf().apply {
                this[chartOff + (19 * dim + 17) * 4 + 2] = 0x01
            }
            assertTrue(hydrator.hydrate(badChartRom, config) is HydrationResult.Unavailable)

            // Fail closed: non-zero item row with null description pointer must still be rejected.
            val badItemRom = rom.copyOf().apply {
                this[itemsOff + 18 * itemsStride + 0x14] = 0xBB.toByte()
            }
            assertTrue(hydrator.hydrate(badItemRom, config) is HydrationResult.Unavailable)
        }
    }

    @Test
    fun `verified Wave 2 Expansion profiles route to EXPANSION_TIER_B and unverified profiles stay fail-closed`() {
        val profilesById = loadBundledProfiles().associateBy { it.id }

        for (hack in wave2Hacks) {
            val profile = profilesById.getValue(hack.id)
            val request = DamageCalculationRequest(
                attacker = CalcPokemonInput("Sylveon"),
                defender = CalcPokemonInput("Dragonite"),
                move = CalcMoveInput("Moonblast")
            )
            if (!hack.isPartyVerified) {
                assertNull("${hack.id} must stay fail-closed until party-loaded verified", CalcCapabilityPolicy.capabilityFor(profile))
                val unverifiedTrust = RuntimeRomTrust.from(
                    RomCompatibility.recognizedUnverified(
                        profile = profile,
                        sha256 = hack.sha256,
                        matchMethod = ProfileMatchMethod.EXACT_SHA256,
                        reason = "Pending party-loaded runtime verification"
                    ),
                    hack.sha256
                )
                val refused = CalcRequestBoundary.build(profile, unverifiedTrust, request)
                assertTrue("${hack.id} unverified profile must be Refused", refused is CalcRequestOutcome.Refused)
                val verdict = (refused as CalcRequestOutcome.Refused).verdict
                assertEquals(CalcSupport.UNSUPPORTED, verdict.support)
                assertFalse(verdict.mayRunEngine)
                assertNull(verdict.request)
                continue
            }
            val trust = RuntimeRomTrust.from(RomCompatibility.verified(profile, hack.sha256), hack.sha256)

            val capability = CalcCapabilityPolicy.capabilityFor(profile)
            assertNotNull("${hack.id} must have a calculator capability", capability)
            assertEquals(CalcRuleset.EXPANSION_TIER_B, capability!!.ruleset)
            assertEquals(CalcSupport.ESTIMATED, capability.ceiling)
            assertTrue(CalcLimitation.TIER_B_ESTIMATED_ENGINE in capability.alwaysLimitations)

            val readyOutcome = CalcRequestBoundary.build(profile, trust, request)
            assertTrue("${hack.id} manual ordinary hit should be Ready", readyOutcome is CalcRequestOutcome.Ready)
            val ready = readyOutcome as CalcRequestOutcome.Ready
            assertEquals(CalcRuleset.EXPANSION_TIER_B, ready.verdict.ruleset)
            assertEquals(CalcSupport.ESTIMATED, ready.verdict.support)
            assertTrue(CalcLimitation.TIER_B_ESTIMATED_ENGINE in ready.verdict.limitations)

            // Unmodeled move (Surf) fails closed.
            val surfOutcome = CalcRequestBoundary.build(profile, trust, request.copy(move = CalcMoveInput("Surf")))
            assertTrue(surfOutcome is CalcRequestOutcome.Refused)
            assertTrue(
                CalcLimitation.TIER_B_MOVE_NOT_MODELLED in
                    (surfOutcome as CalcRequestOutcome.Refused).verdict.blockingLimitations
            )

            // Active battle still fails closed: Tier B does not model live field conditions,
            // independent of battleStateReadVerified.
            val activeBattleOutcome = CalcRequestBoundary.build(
                profile = profile,
                trust = trust,
                request = request,
                activeBattle = true
            )
            assertTrue(activeBattleOutcome is CalcRequestOutcome.Refused)
            assertTrue(
                CalcLimitation.FIELD_CONDITION_NOT_MODELLED in
                    (activeBattleOutcome as CalcRequestOutcome.Refused).verdict.blockingLimitations
            )

            // Live read with UNKNOWN battle presence fails closed; confirmed NOT_OBSERVED succeeds as ESTIMATED.
            val liveRequest = DamageCalculationRequest(
                attacker = CalcPokemonInput(
                    species = "Sylveon",
                    level = 50,
                    boosts = StatBlock(),
                    origin = CalcInputOrigin.LIVE_READ,
                    unknownFields = listOf(CalcInputField.ABILITY),
                    unbound = CalcUnboundParticipant(
                        speciesId = 700,
                        stats = CalcRawStats(90, 90, 80, 145, 150),
                        maxHp = 180,
                        types = listOf(PokemonType.FAIRY)
                    )
                ),
                defender = CalcPokemonInput("Dragonite"),
                move = CalcMoveInput("Moonblast")
            )
            val unknownPresence = CalcRequestBoundary.build(
                profile = profile,
                trust = trust,
                request = liveRequest,
                activeBattle = false,
                battlePresence = BattlePresence.UNKNOWN
            )
            assertTrue(unknownPresence is CalcRequestOutcome.Refused)

            val outOfBattle = CalcRequestBoundary.build(
                profile = profile,
                trust = trust,
                request = liveRequest,
                activeBattle = false,
                battlePresence = BattlePresence.NOT_OBSERVED
            )
            assertTrue(outOfBattle is CalcRequestOutcome.Ready)
            assertEquals(CalcSupport.ESTIMATED, (outOfBattle as CalcRequestOutcome.Ready).verdict.support)

            // An unverified Expansion copy must still fail closed.
            val unverifiedCopy = profile.copy(isVerified = false, memoryLayoutVerified = false)
            assertNull("${hack.id} unverified copy must stay fail-closed", CalcCapabilityPolicy.capabilityFor(unverifiedCopy))
            val unverifiedTrust = RuntimeRomTrust.from(
                RomCompatibility.recognizedUnverified(
                    profile = unverifiedCopy,
                    sha256 = hack.sha256,
                    matchMethod = ProfileMatchMethod.EXACT_SHA256,
                    reason = "Synthetic unverified expansion guard"
                ),
                hack.sha256
            )
            val refused = CalcRequestBoundary.build(unverifiedCopy, unverifiedTrust, request)
            assertTrue("${hack.id} unverified copy must be Refused", refused is CalcRequestOutcome.Refused)
            val refusedVerdict = (refused as CalcRequestOutcome.Refused).verdict
            assertEquals(CalcSupport.UNSUPPORTED, refusedVerdict.support)
            assertFalse(refusedVerdict.mayRunEngine)
            assertNull(refusedVerdict.request)
        }
    }
}
