package com.dualdex.battle

import com.dualdex.pokemon.hns.HnsAbilityCategory
import com.dualdex.calculator.HnsAbilityRequestRelevance
import com.dualdex.calculator.HnsAbilityRequestDecision
import com.dualdex.calculator.DamageCalculationRequest
import com.dualdex.calculator.DamageCalculationResponse
import com.dualdex.calculator.CalcLimitation
import com.dualdex.calculator.CalcParticipantPresenter
import com.dualdex.calculator.CalcSupport
import com.dualdex.calculator.CalcEngineOperandEcho
import com.dualdex.calculator.HnsAbilitySide
import com.dualdex.companion.CompanionViewModel
import com.dualdex.companion.ui.CalcTabScreenView
import com.dualdex.companion.ui.BattleGlanceHudModel
import com.dualdex.pokemon.DeclaredAbility
import com.dualdex.pokemon.MoveCategory
import com.dualdex.pokemon.LiveBattlerSnapshot
import com.dualdex.pokemon.LiveBattlerStatus
import com.dualdex.pokemon.MoveDatabase
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.pokemon.PokemonType
import com.dualdex.pokemon.SpeciesDatabase
import com.dualdex.pokemon.GameDataPackRegistry
import com.dualdex.pokemon.hns.BattlerRuntimeObservation
import com.dualdex.pokemon.hns.HnsBattlerRuntimeState
import com.dualdex.pokemon.hns.HnsBattlerRuntimeStatus
import com.dualdex.pokemon.hns.HnsBattlerTypeObservation
import com.dualdex.pokemon.hns.HnsChallengeField
import com.dualdex.pokemon.hns.HnsChallengeSettingsSnapshot
import com.dualdex.pokemon.hns.HnsChallengeSettingsStatus
import com.dualdex.pokemon.hns.HnsDoublesBattler
import com.dualdex.pokemon.hns.HnsDoublesRuntimeState
import com.dualdex.pokemon.hns.HnsGroupDLayout
import com.dualdex.emulator.InputManager
import com.dualdex.emulator.LibretroCoreCoordinator
import com.dualdex.emulator.RomIdentity
import com.dualdex.emulator.bindSyntheticRom
import com.dualdex.emulator.syntheticRomBridge
import com.dualdex.romhack.RomCompatibility
import com.dualdex.romhack.RomHackProfile
import com.dualdex.romhack.ProfileMatchMethod
import com.dualdex.romhack.RuntimeRomTrust
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import com.dualdex.tactics.KoPlannerAttack
import com.dualdex.tactics.TurnResidualConfig
import org.junit.Assert.*
import org.junit.Test
import kotlin.concurrent.thread

class BattleConsoleTest {

    private fun createTestPokemon(
        species: Int = 6, // Charizard
        level: Int = 50,
        nickname: String = "Charizard",
        natureName: String = "Hardy",
        moves: IntArray = intArrayOf(7, 247, 14, 0), // Fire Punch, Shadow Ball, Swords Dance, None
        pp: IntArray = intArrayOf(15, 15, 30, 0),
        currentHp: Int = 150,
        maxHp: Int = 150,
        statusCondition: Long = 0L,
        isValid: Boolean = true,
        isEmpty: Boolean = false
    ): ParsedPokemon {
        return ParsedPokemon(
            isValid = isValid,
            isEmpty = isEmpty,
            pid = 123456L,
            tid = 1000,
            sid = 2000,
            nickname = nickname,
            otName = "Red",
            species = species,
            heldItem = 0,
            level = level,
            nature = 0,
            natureName = natureName,
            isShiny = false,
            abilitySlot = 0,
            isEgg = false,
            friendship = 255,
            experience = 100000L,
            hpIv = 31, attackIv = 31, defenseIv = 31, speedIv = 31, spAttackIv = 31, spDefenseIv = 31,
            hpEv = 0, attackEv = 0, defenseEv = 0, speedEv = 0, spAttackEv = 0, spDefenseEv = 0,
            moves = moves,
            pp = pp,
            currentHp = currentHp,
            maxHp = maxHp,
            attack = 100,
            defense = 100,
            speed = 100,
            spAttack = 100,
            spDefense = 100,
            statusCondition = statusCondition
        )
    }

    private val stubCalculator = BattleDamageCalculator { _ ->
        DamageCalculationResponse(
            success = true,
            minDamage = 40,
            maxDamage = 48,
            range = listOf(40, 42, 44, 46, 48),
            koChanceText = "guaranteed 3HKO"
        )
    }

    private val radicalRedProfile = RomHackProfile(
        id = "radical_red",
        name = "Pokemon Radical Red",
        baseGame = "FireRed",
        gameId = 7,
        engine = "CFRU",
        hasPhysSpecSplit = true,
        steelResistsGhostDark = false,
        isVerified = true
    )

    private val unverifiedProfile = RomHackProfile(
        id = "custom_unknown",
        name = "Custom Unknown",
        baseGame = "FireRed",
        gameId = 0,
        engine = "Custom",
        hasPhysSpecSplit = false,
        isVerified = false
    )

    private val exactHash = "c".repeat(64)
    private val bundledHnsHash = "edf76ecf2a1c23a65c62ab63b1c0e775965978c81baeed20e249e96b3417679b"

    private fun exactProfile(profile: RomHackProfile = RomHackProfile.DEFAULT_FIRERED): RomHackProfile =
        profile.copy(sha256Hashes = listOf(exactHash))

    private fun exactTrust(
        profile: RomHackProfile,
        method: ProfileMatchMethod = ProfileMatchMethod.EXACT_SHA256,
        romHash: String = exactHash
    ): RuntimeRomTrust =
        RuntimeRomTrust(
            matchMethod = method,
            detectedSha256 = romHash,
            activeRomSha256 = romHash,
            profileVerified = profile.isVerified,
            memoryLayoutVerified = profile.memoryLayoutVerified,
            profileSha256Hashes = profile.sha256Hashes
        )

    private val hnsProfile by lazy {
        RomHackProfile(
            id = "heart_and_soul",
            name = "Pokemon Heart & Soul",
            baseGame = "Emerald",
            gameId = 8,
            developer = "Lil Dill / PokemonHnS-Development",
            engine = "pokeemerald-expansion",
            hasEvs = true,
            hasIvs = true,
            hasPhysSpecSplit = true,
            steelResistsGhostDark = false,
            cfruOffsets = false,
            playerPartyOffset = 33769316,
            enemyPartyOffset = 33768116,
            docsUrl = "https://pokemonhns-development.github.io/pokehns-expansion-documentation/",
            headerTitles = listOf("HEARTSOUL", "HNS", "POKEHNS", "HEART", "SOUL"),
            sha256Hashes = listOf(bundledHnsHash),
            isVerified = true,
            interactiveControlsVerified = false,
            memoryLayoutVerified = true,
            battleStateReadVerified = true,
            battleUiVerified = false,
            gameDataPackId = "hns_2_0_5",
        )
    }

    private val hnsTrust by lazy { exactTrust(hnsProfile, romHash = bundledHnsHash) }

    private fun hnsSettings(optionStyle: Int = 0, fairyTypesEnabled: Boolean = true,
                            randomAbilities: Boolean = false) = HnsChallengeSettingsSnapshot(
        status = HnsChallengeSettingsStatus.OBSERVED,
        optionStyle = HnsChallengeField(true, optionStyle, false),
        txModeFairyTypes = HnsChallengeField(true, if (fairyTypesEnabled) 1 else 0, false),
        txRandomType = HnsChallengeField(true, 0, false),
        txRandomTypeEffectiveness = HnsChallengeField(true, 0, false),
        txRandomAbilities = HnsChallengeField(true, if (randomAbilities) 1 else 0, false),
        txRandomMoves = HnsChallengeField(true, 0, false),
        txChallengesNoEvs = HnsChallengeField(true, 0, false),
        txChallengesBaseStatEqualizer = HnsChallengeField(true, 0, false),
        txChallengesMirror = HnsChallengeField(true, 0, false),
        txChallengesMirrorThief = HnsChallengeField(true, 0, false),
        txChallengesTrainerScalingIvs = HnsChallengeField(true, 0, false),
        txChallengesTrainerScalingEvs = HnsChallengeField(true, 0, false),
        txChallengesMaxPartyIvs = HnsChallengeField(true, 0, false),
        txModeSturdy = HnsChallengeField(true, 1, false),
        txChallengesLevelCap = HnsChallengeField(true, 0, false),
        txChallengesExpMultiplier = HnsChallengeField(true, 0, false),
        txModeLegendaryAbilities = HnsChallengeField(true, 1, false)
    )

    private fun hnsBattler(
        partySlot: Int,
        battlerIndex: Int,
        typeIds: List<Int>,
        abilityId: Int = 0,
        abilityName: String = "None",
        itemId: Int = 0,
        battlersCount: Int = 2,
        hp: Int = 20,
        maxHp: Int = 20,
        speciesId: Int? = if (battlerIndex == 0) 152 else 16,
        status1: Int = 0,
        fieldStatuses: Int = 0,
        battleWeather: Int = 0,
        sideStatuses: Int = 0,
        switchInPhaseObserved: Boolean = true,
        switchInEventsSettled: Boolean = true
    ) = BattlerRuntimeObservation(
        state = HnsBattlerRuntimeState(
            status = HnsBattlerRuntimeStatus.OBSERVED,
            battlerIndex = battlerIndex,
            partySlot = partySlot,
            speciesId = speciesId,
            abilityId = abilityId,
            abilityOutOfDomain = false,
            types = typeIds.map { HnsBattlerTypeObservation(observed = true, raw = it, outOfDomain = false) },
            itemId = itemId,
            itemOutOfDomain = false,
            statsObserved = true,
            rawAttack = 45,
            rawDefense = 35,
            rawSpeed = 30,
            rawSpAttack = 40,
            rawSpDefense = 40,
            stagesObserved = true,
            statStages = List(8) { 0 },
            badgesObserved = true,
            badgeBoostAtk = false,
            badgeBoostDef = false,
            badgeBoostSpe = false,
            badgeBoostSpa = false,
            badgeBoostSpd = false,
            rawBadgesByte = 0,
            absentBattlerFlags = 0,
            absentFlagsReadable = true,
            battlersCount = battlersCount,
            battlersCountReadable = true,
            hpObserved = true,
            hp = hp,
            maxHp = maxHp,
            statusObserved = true,
            status1 = status1,
            volatilesObserved = true,
            transientVolatilesObserved = true,
            groupDVolatilesObserved = true,
            selectedGimmickObserved = true,
            persistentVolatilesObserved = true,
            gimmickObserved = true,
            activeGimmick = 0,
            fieldStatusesReadable = true,
            fieldStatuses = fieldStatuses,
            weatherReadable = true,
            battleWeather = battleWeather,
            sideStatusesReadable = true,
            sideStatuses = sideStatuses,
            switchInPhaseObserved = switchInPhaseObserved,
            switchInEventsSettled = switchInEventsSettled,
            itemVolatilesObserved = true,
            volatileEmbargo = false,
            volatileMetronomeItemCounter = 0,
            volatileTransformedMonSpecies = 0
        ),
        abilityIdentity = if (abilityId == 0) DeclaredAbility.EmptySlot else DeclaredAbility.Declared(abilityId, abilityName)
    )

    private fun hnsContext(
        optionStyle: Int = 0,
        playerAbilityId: Int = 0,
        playerAbilityName: String = "None",
        playerItemId: Int = 0,
        fairyTypesEnabled: Boolean = true,
        randomAbilities: Boolean = false,
        battlersCount: Int = 2,
        playerObservation: BattlerRuntimeObservation? = null,
        enemyObservation: BattlerRuntimeObservation? = null
    ): BattleHnsCalculationContext {
        val party = listOf(createTestPokemon(species = 152, moves = intArrayOf(33, 129, 0, 0), pp = intArrayOf(35, 25, 0, 0)))
        return BattleHnsCalculationContext(
            playerParty = party,
            activePlayerSlot = 0,
            activeEnemySlot = 0,
            challengeSettings = hnsSettings(optionStyle, fairyTypesEnabled, randomAbilities),
            playerBattlerState = playerObservation ?: hnsBattler(
                partySlot = 0,
                battlerIndex = 0,
                typeIds = listOf(13), // Grass
                abilityId = playerAbilityId,
                abilityName = playerAbilityName,
                itemId = playerItemId,
                battlersCount = battlersCount
            ),
            enemyBattlerState = enemyObservation ?: hnsBattler(
                partySlot = 0,
                battlerIndex = 1,
                typeIds = listOf(1, 3), // Normal / Flying
                battlersCount = battlersCount
            ),
            activeBattle = true
        )
    }

    private fun buildHnsPresentation(
        moveId: Int,
        context: BattleHnsCalculationContext,
        calculator: BattleDamageCalculator = BattleDamageCalculator { request ->
            DamageCalculationResponse(
                success = true,
                minDamage = 8,
                maxDamage = 12,
                range = listOf(8, 10, 12),
                moveCategory = request.moveOverride?.category ?: "Physical"
            )
        },
        defender: ParsedPokemon = createTestPokemon(species = 16, nickname = "Pidgey")
    ): MovePresentation {
        val attacker = context.playerParty[context.activePlayerSlot]
        val pack = GameDataPackRegistry.getForProfile(
            hnsProfile.engine,
            hnsProfile.hasPhysSpecSplit,
            hnsProfile.gameDataPackId
        )
        return BattlePresentationBuilder.build(
            moveInfo = MoveDatabase.get(moveId, pack),
            currentPp = attacker.pp.firstOrNull(),
            attacker = attacker,
            defender = defender,
            profile = hnsProfile,
            runtimeTrust = hnsTrust,
            calculator = calculator,
            attackerStages = StatStages(),
            defenderStages = StatStages(),
            hnsCalculationContext = context
        )
    }

    // 1. Move metadata unavailable / fallback behavior
    @Test
    fun testMoveMetadataUnavailable_fallbackBehavior() {
        val unknownMoveId = 9999
        assertFalse("Move 9999 must not be known", MoveDatabase.isKnown(unknownMoveId))

        val attacker = createTestPokemon(moves = intArrayOf(unknownMoveId, 0, 0, 0), pp = intArrayOf(10, 0, 0, 0))
        val defender = createTestPokemon(species = 9) // Blastoise

        val pres = BattlePresentationBuilder.build(
            moveInfo = MoveDatabase.get(unknownMoveId),
            currentPp = 10,
            attacker = attacker,
            defender = defender,
            profile = RomHackProfile.DEFAULT_FIRERED,
            calculator = stubCalculator
        )

        assertFalse(pres.isKnown)
        assertNull("Unknown move base power must be null instead of fabricating 50", pres.basePower)
        assertEquals("—", pres.powerDisplay)
        assertNull("Unknown move accuracy must be null instead of fabricating 100", pres.accuracy)
        assertEquals("—", pres.accuracyDisplay)
        assertNull("Unknown move max PP must be null instead of fabricating 20", pres.maxPp)
        assertEquals("10/—", pres.ppDisplay)
        assertNull("Unknown move category must be null", pres.category)
        assertEquals("—", pres.categoryDisplay)
        assertEquals(MoveEffectiveness.UNAVAILABLE, pres.effectiveness)
        assertEquals(DataConfidence.UNAVAILABLE, pres.effectivenessConfidence)
        assertEquals(DamageConfidence.UNAVAILABLE, pres.damageConfidence)
        assertEquals("Damage unavailable for this ROM/profile", pres.damageDisplayText)
        assertEquals("Move metadata unavailable for this ROM/profile", pres.description)
    }

    // 2. Unknown species: does not fabricate data or Normal typing
    @Test
    fun testUnknownSpecies_doesNotFabricateDataOrNormalTyping() {
        val unknownSpeciesId = 8888
        assertFalse("Species 8888 must not be known", SpeciesDatabase.isKnown(unknownSpeciesId))

        val unknownMon = createTestPokemon(species = unknownSpeciesId, nickname = "")
        val summary = ParticipantSummaryBuilder.build(unknownMon, 0, RomHackProfile.DEFAULT_FIRERED)

        assertFalse("Unknown species must not be marked verified", summary.isVerified)
        assertEquals(DataConfidence.UNAVAILABLE, summary.confidence)
        assertTrue("Species name should reflect unknown status", summary.speciesName.contains("Unknown"))
        assertTrue("Type names must be empty rather than fabricating Normal typing", summary.typeNames.isEmpty())

        val (defT1, defT2) = MoveEffectiveness.defenderTypesOf(unknownMon, RomHackProfile.DEFAULT_FIRERED)
        assertNull("Defender type 1 must be null for unknown species", defT1)
        assertNull("Defender type 2 must be null for unknown species", defT2)

        val attacker = createTestPokemon(species = 6)
        val pres = BattlePresentationBuilder.build(
            moveInfo = MoveDatabase.get(7), // Fire Punch
            currentPp = 15,
            attacker = attacker,
            defender = unknownMon,
            profile = RomHackProfile.DEFAULT_FIRERED,
            calculator = stubCalculator
        )
        assertEquals(DataConfidence.UNAVAILABLE, pres.effectivenessConfidence)
        assertEquals(DamageConfidence.UNAVAILABLE, pres.damageConfidence)
        assertEquals("Damage unavailable for this ROM/profile", pres.damageDisplayText)
    }

    @Test
    fun participantSpeciesUsesProfileAwareGen3AndModernMetadata() {
        val fireRed = exactProfile()
        val fireRedTrust = exactTrust(fireRed)
        val clefairy = ParticipantSummaryBuilder.build(
            createTestPokemon(species = 35, nickname = ""), 0, fireRed, runtimeTrust = fireRedTrust
        )
        val jigglypuff = ParticipantSummaryBuilder.build(
            createTestPokemon(species = 39, nickname = ""), 0, fireRed, runtimeTrust = fireRedTrust
        )

        assertEquals(listOf("Normal"), clefairy.typeNames)
        assertEquals(DataConfidence.VERIFIED, clefairy.confidence)
        assertEquals(listOf("Normal"), jigglypuff.typeNames)
        assertEquals(DataConfidence.VERIFIED, jigglypuff.confidence)

        val modern = exactProfile(
            RomHackProfile(
                id = "modern",
                name = "Modern Hack",
                baseGame = "FireRed",
                gameId = 7,
                engine = "CFRU",
                hasPhysSpecSplit = true,
                isVerified = true,
                memoryLayoutVerified = true,
                gameDataPackId = "modern"
            )
        )
        val modernClefairy = ParticipantSummaryBuilder.build(
            createTestPokemon(species = 35, nickname = ""), 0, modern, runtimeTrust = exactTrust(modern)
        )
        assertEquals(listOf("Fairy"), modernClefairy.typeNames)
    }

    @Test
    fun participantConfidenceRequiresAuthoritativeMetadataAndExactRuntime() {
        val fireRed = exactProfile()
        val fallbackSpecies = ParticipantSummaryBuilder.build(
            createTestPokemon(species = 6), 0, fireRed, runtimeTrust = exactTrust(fireRed)
        )
        assertEquals(DataConfidence.ESTIMATE, fallbackSpecies.confidence)
        assertFalse(fallbackSpecies.isVerified)

        val filenameDetected = ParticipantSummaryBuilder.build(
            createTestPokemon(species = 35), 0, fireRed,
            runtimeTrust = exactTrust(fireRed, ProfileMatchMethod.FILENAME_KEYWORD)
        )
        assertEquals(DataConfidence.ESTIMATE, filenameDetected.confidence)
        assertFalse(filenameDetected.isVerified)

        val unknown = ParticipantSummaryBuilder.build(
            createTestPokemon(species = 8888), 0, fireRed, runtimeTrust = exactTrust(fireRed)
        )
        assertEquals(DataConfidence.UNAVAILABLE, unknown.confidence)
        assertTrue(unknown.typeNames.isEmpty())

        val customProfile = fireRed.copy(
            customSpecies = mapOf(35 to com.dualdex.romhack.SpeciesOverride("Clefairy", "Normal"))
        )
        val custom = ParticipantSummaryBuilder.build(
            createTestPokemon(species = 35), 0, customProfile, runtimeTrust = exactTrust(customProfile)
        )
        assertEquals(DataConfidence.VERIFIED, custom.confidence)

        val statusData = FieldStatusBuilder.build(
            inBattle = true,
            attacker = createTestPokemon(species = 6, statusCondition = 1L shl 4),
            defender = createTestPokemon(species = 9),
            profile = fireRed,
            runtimeTrust = exactTrust(fireRed)
        )
        assertTrue("Directly observed status bytes retain memory confidence", statusData.conditionVerified)
    }

    // 3. Profile physical/special split behavior
    @Test
    fun testProfilePhysicalSpecialSplitBehavior() {
        val firePunch = MoveDatabase.get(7) // Fire type
        val shadowBall = MoveDatabase.get(247) // Ghost type
        val swordsDance = MoveDatabase.get(14) // Normal status move

        // Vanilla Gen 3: type-based category
        val vanilla = RomHackProfile.DEFAULT_FIRERED
        assertFalse(vanilla.hasPhysSpecSplit)
        assertEquals(MoveCategory.SPECIAL, MoveEffectiveness.resolveMoveCategory(firePunch, vanilla))
        assertEquals(MoveCategory.PHYSICAL, MoveEffectiveness.resolveMoveCategory(shadowBall, vanilla))
        assertEquals(MoveCategory.STATUS, MoveEffectiveness.resolveMoveCategory(swordsDance, vanilla))

        // Split enabled (e.g. Radical Red)
        val splitProfile = radicalRedProfile
        assertTrue(splitProfile.hasPhysSpecSplit)
        assertEquals(MoveCategory.PHYSICAL, MoveEffectiveness.resolveMoveCategory(firePunch, splitProfile))
        assertEquals(MoveCategory.SPECIAL, MoveEffectiveness.resolveMoveCategory(shadowBall, splitProfile))
        assertEquals(MoveCategory.STATUS, MoveEffectiveness.resolveMoveCategory(swordsDance, splitProfile))
    }

    // 4. Effectiveness confidence
    @Test
    fun testEffectivenessConfidence() {
        val defender = createTestPokemon(species = 6) // Charizard (Fire/Flying)
        val waterGun = MoveDatabase.get(55) // Water Gun (Water)
        val swordsDance = MoveDatabase.get(14) // Status move

        // Known type matchup: Water vs Fire/Flying = 2x, with conservative data confidence.
        val (effLabel, confidence) = MoveEffectiveness.evaluate(waterGun.id, waterGun.category, defender, RomHackProfile.DEFAULT_FIRERED)
        assertEquals(EffectivenessLabel.SUPER_EFFECTIVE, effLabel)
        // Water Gun falls through the shared database; the Gen 3 pack exposes the value for
        // presentation but does not claim it is an explicitly verified Gen 3 entry.
        assertEquals(DataConfidence.ESTIMATE, confidence)

        // Status move has unavailable effectiveness
        val (statusLabel, statusConfidence) = MoveEffectiveness.evaluate(swordsDance.id, MoveCategory.STATUS, defender, RomHackProfile.DEFAULT_FIRERED)
        assertNull(statusLabel)
        assertEquals(DataConfidence.UNAVAILABLE, statusConfidence)

        // Null defender has unavailable effectiveness
        val (nullDefLabel, nullDefConfidence) = MoveEffectiveness.evaluate(waterGun.id, waterGun.category, null, RomHackProfile.DEFAULT_FIRERED)
        assertNull(nullDefLabel)
        assertEquals(DataConfidence.UNAVAILABLE, nullDefConfidence)

        // Steel resists Ghost in Gen 3 vanilla, but neutral when steelResistsGhostDark = false
        val magnemite = createTestPokemon(species = 81) // Electric/Steel
        val shadowBall = MoveDatabase.get(247) // Ghost
        val (steelGen3Label, _) = MoveEffectiveness.evaluate(shadowBall.id, MoveCategory.PHYSICAL, magnemite, RomHackProfile.DEFAULT_FIRERED)
        assertEquals(EffectivenessLabel.NOT_VERY_EFFECTIVE, steelGen3Label)

        val (steelGen6Label, _) = MoveEffectiveness.evaluate(shadowBall.id, MoveCategory.SPECIAL, magnemite, radicalRedProfile)
        assertEquals(EffectivenessLabel.NEUTRAL, steelGen6Label)
    }

    @Test
    fun effectivenessUsesNaturalPokemonLanguageAtTwoAndFourTimes() {
        val twoTimes = MoveEffectiveness.confidence(
            moveType = PokemonType.WATER,
            defenderType1 = PokemonType.FIRE
        )
        val fourTimes = MoveEffectiveness.confidence(
            moveType = PokemonType.WATER,
            defenderType1 = PokemonType.FIRE,
            defenderType2 = PokemonType.GROUND
        )

        assertEquals("Super Effective (2x)", twoTimes?.displayName)
        assertEquals("Extremely Effective (4x)", fourTimes?.displayName)
    }

    @Test
    fun perHitMultiHitResponsesPublishNoDamageRange() {
        fun forecast(min: Int, max: Int, range: List<Int>) = BattlePresentationBuilder.build(
            moveInfo = MoveDatabase.get(31), // Fury Attack
            currentPp = 20,
            attacker = createTestPokemon(species = 22),
            defender = createTestPokemon(species = 9),
            profile = RomHackProfile.DEFAULT_FIRERED,
            calculator = { DamageCalculationResponse(success = true, minDamage = min, maxDamage = max, range = range) }
        )
        assertEquals(DamageConfidence.ESTIMATE, forecast(10, 12, listOf(10, 12)).damageConfidence)
        // Neither the engine's three-hit total nor one hit's damage stands in for the move's.
        for (perHit in listOf(forecast(0, 0, listOf(30, 36)), forecast(50, 50, listOf(100, 100)))) {
            assertEquals(DamageConfidence.UNAVAILABLE, perHit.damageConfidence)
            assertEquals(0 to 0, perHit.minDamage to perHit.maxDamage)
            assertTrue(perHit.damageRange.isEmpty())
        }
    }

    // 5. Damage confidence
    @Test
    fun testDamageConfidence() {
        val attacker = createTestPokemon(species = 6) // Charizard
        val defender = createTestPokemon(species = 9) // Blastoise
        val firePunch = MoveDatabase.get(7)
        val swordsDance = MoveDatabase.get(14)

        // The calculator can still produce a range, but Fire Punch is not an explicitly
        // verified Gen 3 pack entry, so the range is conservative.
        val verifiedPres = BattlePresentationBuilder.build(
            moveInfo = firePunch,
            currentPp = 15,
            attacker = attacker,
            defender = defender,
            profile = RomHackProfile.DEFAULT_FIRERED,
            calculator = stubCalculator
        )
        assertEquals(DamageConfidence.ESTIMATE, verifiedPres.damageConfidence)
        assertFalse(verifiedPres.hasDamage)
        assertEquals(40, verifiedPres.minDamage)
        assertEquals(48, verifiedPres.maxDamage)

        val context = hnsContext()
        val fireRedWithLiveSnapshots = BattlePresentationBuilder.build(
            moveInfo = firePunch,
            currentPp = 15,
            attacker = attacker,
            defender = defender,
            profile = RomHackProfile.DEFAULT_FIRERED,
            calculator = stubCalculator,
            hnsCalculationContext = context
        )
        assertEquals(verifiedPres, fireRedWithLiveSnapshots)

        val emerald = RomHackProfile.DEFAULT_FIRERED.copy(
            id = "vanilla_emerald_test",
            name = "Pokemon Emerald",
            baseGame = "Emerald",
            gameId = 1
        )
        val emeraldPres = BattlePresentationBuilder.build(
            moveInfo = firePunch,
            currentPp = 15,
            attacker = attacker,
            defender = defender,
            profile = emerald,
            calculator = stubCalculator,
            hnsCalculationContext = context
        )
        assertEquals(DamageConfidence.ESTIMATE, emeraldPres.damageConfidence)
        assertEquals(verifiedPres.minDamage, emeraldPres.minDamage)
        assertEquals(verifiedPres.maxDamage, emeraldPres.maxDamage)

        // Split/CFRU profile: Gen 3 calc cannot produce verified range
        val hackPres = BattlePresentationBuilder.build(
            moveInfo = firePunch,
            currentPp = 15,
            attacker = attacker,
            defender = defender,
            profile = radicalRedProfile,
            calculator = stubCalculator
        )
        assertEquals(DamageConfidence.UNAVAILABLE, hackPres.damageConfidence)
        assertEquals("Damage unavailable for this ROM/profile", hackPres.damageDisplayText)

        // Status move: damage unavailable
        val statusPres = BattlePresentationBuilder.build(
            moveInfo = swordsDance,
            currentPp = 30,
            attacker = attacker,
            defender = defender,
            profile = RomHackProfile.DEFAULT_FIRERED,
            calculator = stubCalculator
        )
        assertEquals(DamageConfidence.UNAVAILABLE, statusPres.damageConfidence)

        // Missing defender: damage unavailable
        val noDefPres = BattlePresentationBuilder.build(
            moveInfo = firePunch,
            currentPp = 15,
            attacker = attacker,
            defender = null,
            profile = RomHackProfile.DEFAULT_FIRERED,
            calculator = stubCalculator
        )
        assertEquals(DamageConfidence.UNAVAILABLE, noDefPres.damageConfidence)
    }

    @Test
    fun exactHnsBattlePresentationExecutesOnlyBoundaryAuthorizedEstimatedRequests() {
        val sentRequests = mutableListOf<DamageCalculationRequest>()
        val calculator = BattleDamageCalculator { request ->
            sentRequests += request
            DamageCalculationResponse(
                success = true,
                minDamage = 10,
                maxDamage = 14,
                range = listOf(10, 12, 14),
                moveCategory = request.moveOverride?.category ?: "Physical"
            )
        }
        val supportedContext = hnsContext()
        val attacker = supportedContext.playerParty[0]
        val defender = createTestPokemon(species = 16, nickname = "Pidgey")
        val supported = buildHnsPresentation(33, supportedContext, calculator)

        assertEquals(DamageConfidence.ESTIMATE, supported.damageConfidence)
        assertEquals(CalcSupport.ESTIMATED, supported.calculatorSupport)
        assertTrue(supported.minDamage > 0)
        assertTrue(supported.maxDamage >= supported.minDamage)
        assertEquals(MoveCategory.PHYSICAL, supported.category)
        assertEquals(1, sentRequests.size)
        assertEquals("hns_2_0_5", sentRequests.single().typeSystem)
        assertEquals("Tackle", sentRequests.single().move.name)
        assertEquals(CalcSupport.ESTIMATED, supported.calculatorSupport)
        assertFalse(supported.damageConfidence == DamageConfidence.VERIFIED)

        // A runtime ability change invalidates the presentation key. Physical Guts with the
        // observed burn word is now an exact modelled Attack-stage request.
        val changedContext = hnsContext(
            playerAbilityId = 62,
            playerAbilityName = "Guts",
            playerObservation = hnsBattler(0, 0, listOf(13), 62, "Guts", status1 = 0x10)
        )
        val oldKey = BattleMovePresentationCacheKey.from(
            attacker, defender, hnsProfile, hnsTrust, StatStages(), StatStages(), supportedContext
        )
        val changedKey = BattleMovePresentationCacheKey.from(
            attacker, defender, hnsProfile, hnsTrust, StatStages(), StatStages(), changedContext
        )
        assertNotEquals(oldKey, changedKey)

        val guts = buildHnsPresentation(33, changedContext, calculator)
        assertEquals(DamageConfidence.ESTIMATE, guts.damageConfidence)
        assertTrue(guts.damageLimitations.isEmpty())
        assertTrue(guts.damageAbilityBlockers.isEmpty())
        assertEquals("the boundary-authorized Guts request reaches the calculator", 2, sentRequests.size)
    }

    @Test
    fun randomAbilityUsesObservedEffectiveIdAndNamesTheBlockingSide() {
        val sent = mutableListOf<DamageCalculationRequest>()
        val calculator = BattleDamageCalculator { request ->
            sent += request
            DamageCalculationResponse(success = true, minDamage = 8, maxDamage = 12,
                range = listOf(8, 10, 12), moveCategory = "Physical")
        }
        // Chikorita normally has Overgrow. The observed randomized Static ID wins.
        val safe = hnsContext(playerAbilityId = 9, playerAbilityName = "Static", randomAbilities = true)
        val estimated = buildHnsPresentation(33, safe, calculator)
        assertEquals(DamageConfidence.ESTIMATE, estimated.damageConfidence)
        assertEquals(1, sent.size)
        assertEquals(9, sent.single().attacker.abilityId)

        val guts = hnsContext(
            playerAbilityId = 62,
            playerAbilityName = "Guts",
            randomAbilities = true,
            playerObservation = hnsBattler(0, 0, listOf(13), 62, "Guts", status1 = 0x10)
        )
        val gutsEstimate = buildHnsPresentation(33, guts, calculator)
        assertEquals(DamageConfidence.ESTIMATE, gutsEstimate.damageConfidence)
        assertTrue(gutsEstimate.damageAbilityBlockers.isEmpty())
        assertEquals(2, sent.size)

        val defenderIrrelevant = hnsContext(playerAbilityId = 9, playerAbilityName = "Static", randomAbilities = true,
            enemyObservation = hnsBattler(0, 1, listOf(1, 3), 26, "Levitate"))
        val opponentEstimated = buildHnsPresentation(33, defenderIrrelevant, calculator)
        assertEquals(DamageConfidence.ESTIMATE, opponentEstimated.damageConfidence)
        assertEquals(3, sent.size)

        val defenderHarmful = hnsContext(playerAbilityId = 9, playerAbilityName = "Static", randomAbilities = true,
            enemyObservation = hnsBattler(0, 1, listOf(1, 3), 26, "Levitate"))
        val opponentRefused = buildHnsPresentation(251, defenderHarmful, calculator) // Beat Up
        assertEquals(DamageConfidence.UNAVAILABLE, opponentRefused.damageConfidence)
        // Beat Up is outside the supported move subset; Levitate does not add a second blocker.
        assertEquals("Move effect not modelled", opponentRefused.damageUnavailableReason)
        assertEquals(listOf("Move effect not modelled"), opponentRefused.damageBlockers.map { it.detail })
        assertEquals(3, sent.size)

        val resolvedStageWriter = buildHnsPresentation(33,
            hnsContext(playerAbilityId = 80, playerAbilityName = "Steadfast", randomAbilities = true), calculator)
        assertEquals(DamageConfidence.ESTIMATE, resolvedStageWriter.damageConfidence)
        assertEquals(4, sent.size)
        assertEquals(80, sent.last().attacker.abilityId)
    }

    @Test
    fun `random Tera Shell attacker and Truant defender reach an estimated battle card`() {
        val sent = mutableListOf<DamageCalculationRequest>()
        val calculator = BattleDamageCalculator { request ->
            sent += request
            DamageCalculationResponse(success = true, minDamage = 8, maxDamage = 12,
                range = listOf(8, 10, 12), moveCategory = "Physical")
        }
        val context = hnsContext(
            playerAbilityId = 308,
            playerAbilityName = "Tera Shell",
            randomAbilities = true,
            enemyObservation = hnsBattler(0, 1, listOf(1, 3), 54, "Truant")
        )
        val result = buildHnsPresentation(33, context, calculator)
        assertEquals(DamageConfidence.ESTIMATE, result.damageConfidence)
        assertTrue(result.damageLimitations.none {
            it == CalcLimitation.HNS_ABILITY_EFFECT_NOT_MODELLED
        })
        assertTrue(result.damageAbilityBlockers.isEmpty())
        assertEquals(1, sent.size)
        assertEquals(308, sent.single().attacker.abilityId)
        assertEquals(54, sent.single().defender.abilityId)
    }

    @Test
    fun `named hard ability refusal retains a neighboring caveat and never calls calculator`() {
        val sent = mutableListOf<DamageCalculationRequest>()
        val calculator = BattleDamageCalculator { request ->
            sent += request
            DamageCalculationResponse(success = true, minDamage = 8, maxDamage = 12,
                range = listOf(8, 10, 12), moveCategory = "Physical")
        }
        val context = hnsContext(
            playerAbilityId = 37,
            playerAbilityName = "Huge Power",
            randomAbilities = true,
            enemyObservation = hnsBattler(
                0, 1, listOf(1), 209, "Disguise", hp = 20, maxHp = 20, speciesId = 1432
            )
        )
        val defender = createTestPokemon(species = 1432, nickname = "Terapagos")
        val result = buildHnsPresentation(33, context, calculator, defender)
        assertEquals(DamageConfidence.UNAVAILABLE, result.damageConfidence)
        assertTrue(result.damageUnavailableReason.orEmpty().contains("Disguise"))
        assertTrue(result.damageUnavailableText.contains("Hit interception"))
        assertTrue(result.damageBlockers.any { it is DamageBlockerPresentation.Ability })
        assertFalse(result.damageUnavailableText.contains("Huge Power"))
        assertEquals(0, sent.size)
    }

    @Test
    fun hnsThirdSlotMysteryIsIgnoredForLiveDamageAndEffectiveness() {
        val sentRequests = mutableListOf<DamageCalculationRequest>()
        val calculator = BattleDamageCalculator { request ->
            sentRequests += request
            DamageCalculationResponse(
                success = true,
                minDamage = 10,
                maxDamage = 14,
                range = listOf(10, 12, 14),
                moveCategory = request.moveOverride?.category ?: "Physical"
            )
        }
        // These are the raw H&S engine tuples observed for Chikorita and Hoothoot. Slot 2's
        // Mystery is the engine's ordinary no-added-third-type state.
        val realRuntimeTuples = hnsContext().copy(
            playerBattlerState = hnsBattler(0, 0, listOf(13, 13, 10)), // Chikorita: Grass/Grass/Mystery
            enemyBattlerState = hnsBattler(0, 1, listOf(1, 3, 10)) // Hoothoot: Normal/Flying/Mystery
        )

        val supported = buildHnsPresentation(33, realRuntimeTuples, calculator)
        assertEquals(DamageConfidence.ESTIMATE, supported.damageConfidence)
        assertEquals("Normal", supported.typeName)
        assertEquals("Neutral (1x)", supported.effectiveness)
        assertEquals(1, sentRequests.size)

        // A real third type remains unrepresentable. Neither the calculator nor effectiveness
        // presentation may silently truncate it to the first two slots.
        val thirdType = buildHnsPresentation(
            33,
            hnsContext().copy(
                playerBattlerState = hnsBattler(0, 0, listOf(13, 13, 10)),
                enemyBattlerState = hnsBattler(0, 1, listOf(1, 3, 12)) // Normal/Flying/Water
            ),
            calculator
        )
        assertEquals(DamageConfidence.UNAVAILABLE, thirdType.damageConfidence)
        assertTrue(thirdType.damageLimitations.contains(CalcLimitation.HNS_LIVE_BATTLE_STATE_NOT_MODELLED))
        assertEquals(MoveEffectiveness.UNAVAILABLE, thirdType.effectiveness)
        assertEquals("a refused third type must never reach the calculator", 1, sentRequests.size)
    }

    @Test
    fun hnsBattlePresentationKeepsRepresentativeBoundaryRefusalsClosed() {
        val calculatorCalls = mutableListOf<DamageCalculationRequest>()
        val calculator = BattleDamageCalculator { request ->
            calculatorCalls += request
            DamageCalculationResponse(
                success = true,
                minDamage = 5,
                maxDamage = 7,
                range = listOf(5, 7),
                engineEcho = CalcEngineOperandEcho("(other)", "(other)", null, null, true)
            )
        }

        val doubles = buildHnsPresentation(33, hnsContext(battlersCount = 4), calculator)
        assertEquals(DamageConfidence.UNAVAILABLE, doubles.damageConfidence)
        assertTrue(doubles.damageLimitations.contains(CalcLimitation.HNS_DOUBLES_PARTNER_STATE_UNKNOWN))
        assertEquals("Doubles partner state incomplete", doubles.damageUnavailableReason)

        // A full-HP foe's Focus Sash remains a request-local item caveat.
        val unsupportedItem = buildHnsPresentation(33,
            hnsContext(enemyObservation = hnsBattler(0, 1, listOf(1, 3), itemId = 481)), calculator)
        assertEquals(DamageConfidence.ESTIMATE, unsupportedItem.damageConfidence)
        assertTrue(unsupportedItem.damageLimitations.contains(CalcLimitation.HNS_ITEM_EFFECT_NOT_MODELLED))
        assertEquals(listOf("Foe: Focus Sash"), unsupportedItem.damageIgnoredMechanics.map { it.detail })
        assertNull(calculatorCalls.single().defender.item)
        assertNull(calculatorCalls.single().defender.itemId)

        val missingPlayerState = hnsBattler(0, 0, listOf(13)).copy(
            state = hnsBattler(0, 0, listOf(13)).state.copy(status = HnsBattlerRuntimeStatus.UNAVAILABLE)
        )
        val incomplete = buildHnsPresentation(
            33,
            hnsContext(playerObservation = missingPlayerState),
            calculator
        )
        assertEquals(DamageConfidence.UNAVAILABLE, incomplete.damageConfidence)
        assertTrue(incomplete.damageLimitations.isNotEmpty())
        assertEquals("Live battle state incomplete", incomplete.damageUnavailableReason)
        assertEquals(listOf("Live battle state incomplete"), incomplete.damageBlockers.map { it.detail })
        assertEquals("only the sanitized estimate may execute", 1, calculatorCalls.size)
    }

    @Test
    fun hnsBattleCardCategoryMatchesTheAuthorizedRequestInBothOptionStyles() {
        val requests = mutableListOf<DamageCalculationRequest>()
        val calculator = BattleDamageCalculator { request ->
            requests += request
            val category = request.moveOverride?.category ?: "Physical" // Swift is Normal under TYPE_BASED.
            DamageCalculationResponse(
                success = true,
                minDamage = 7,
                maxDamage = 11,
                range = listOf(7, 11),
                moveCategory = category
            )
        }

        val perMove = buildHnsPresentation(129, hnsContext(optionStyle = 0), calculator) // Swift: per-move Special.
        assertEquals(MoveCategory.SPECIAL, perMove.category)
        assertEquals("Special", requests[0].moveOverride?.category)
        assertEquals(CalcSupport.ESTIMATED, perMove.calculatorSupport)

        val typeBased = buildHnsPresentation(129, hnsContext(optionStyle = 1), calculator)
        assertEquals(MoveCategory.PHYSICAL, typeBased.category)
        assertEquals("Physical", requests[1].moveOverride?.category)
        assertEquals("Normal", requests[1].moveOverride?.type)
        assertEquals(CalcSupport.ESTIMATED, typeBased.calculatorSupport)

        val electrifiedObservation = hnsBattler(0, 0, listOf(13)).copy(
            state = hnsBattler(0, 0, listOf(13)).state.copy(volatileElectrified = true)
        )
        val electrified = buildHnsPresentation(
            129,
            hnsContext(optionStyle = 1, playerObservation = electrifiedObservation),
            calculator
        )
        assertEquals("Electrify changes the type-based category to Electric/Special", MoveCategory.SPECIAL, electrified.category)
        assertEquals(DamageConfidence.UNAVAILABLE, electrified.damageConfidence)

        val unreadVolatileObservation = hnsBattler(0, 0, listOf(13)).copy(
            state = hnsBattler(0, 0, listOf(13)).state.copy(volatilesObserved = false)
        )
        val categoryUnknown = buildHnsPresentation(
            129,
            hnsContext(optionStyle = 1, playerObservation = unreadVolatileObservation),
            calculator
        )
        assertNull("an unreadable dynamic type must not fall back to the static category", categoryUnknown.category)

        val statusMove = buildHnsPresentation(14, hnsContext(optionStyle = 1), calculator)
        assertEquals(MoveCategory.STATUS, statusMove.category)
        assertEquals(DamageConfidence.UNAVAILABLE, statusMove.damageConfidence)
    }

    @Test
    fun fairyOffHnsBattleCardUsesTheEffectiveMoveAndDefenderTypes() {
        val pack = GameDataPackRegistry.getForProfile(
            hnsProfile.engine,
            hnsProfile.hasPhysSpecSplit,
            hnsProfile.gameDataPackId
        )
        val dazzlingGleam = requireNotNull(pack.getMoveByName("Dazzling Gleam"))
        val gengar = requireNotNull(pack.getSpeciesByName("Gengar"))
        val dazzlingRequests = mutableListOf<DamageCalculationRequest>()
        val fairyOffMoveContext = hnsContext(optionStyle = 1, fairyTypesEnabled = false).copy(
            playerParty = listOf(createTestPokemon(
                species = 152,
                moves = intArrayOf(dazzlingGleam.id, 0, 0, 0),
                pp = intArrayOf(10, 0, 0, 0)
            )),
            enemyBattlerState = hnsBattler(partySlot = 0, battlerIndex = 1, typeIds = listOf(8, 4))
        )
        val dazzlingPresentation = buildHnsPresentation(
            moveId = dazzlingGleam.id,
            context = fairyOffMoveContext,
            calculator = BattleDamageCalculator { request ->
                dazzlingRequests += request
                DamageCalculationResponse(success = false, error = "fixture response")
            },
            defender = createTestPokemon(species = gengar.id, nickname = "Gengar")
        )

        assertEquals("Normal", dazzlingPresentation.typeName)
        assertEquals("No Effect (0x)", dazzlingPresentation.effectiveness)
        assertEquals(MoveCategory.PHYSICAL, dazzlingPresentation.category)
        assertEquals(1, dazzlingRequests.size)
        assertEquals("Normal", dazzlingRequests.single().moveOverride?.type)
        assertEquals("Physical", dazzlingRequests.single().moveOverride?.category)
        assertEquals(listOf("Ghost", "Poison"), dazzlingRequests.single().defenderOverride?.types)

        val darkPulse = requireNotNull(pack.getMoveByName("Dark Pulse"))
        val clefable = requireNotNull(pack.getSpeciesByName("Clefable"))
        val defenderRequests = mutableListOf<DamageCalculationRequest>()
        val fairyOffDefenderContext = hnsContext(optionStyle = 0, fairyTypesEnabled = false).copy(
            playerParty = listOf(createTestPokemon(
                species = 152,
                moves = intArrayOf(darkPulse.id, 0, 0, 0),
                pp = intArrayOf(15, 0, 0, 0)
            )),
            enemyBattlerState = hnsBattler(partySlot = 0, battlerIndex = 1, typeIds = listOf(1))
        )
        val defenderPresentation = buildHnsPresentation(
            moveId = darkPulse.id,
            context = fairyOffDefenderContext,
            calculator = BattleDamageCalculator { request ->
                defenderRequests += request
                DamageCalculationResponse(success = false, error = "fixture response")
            },
            defender = createTestPokemon(species = clefable.id, nickname = "Clefable")
        )

        assertEquals("Dark", defenderPresentation.typeName)
        assertEquals("Neutral (1x)", defenderPresentation.effectiveness)
        assertEquals(listOf("Normal"), defenderRequests.single().defenderOverride?.types)
    }

    // 6. Battle false while party remains populated
    @Test
    fun testBattleFalseWhilePartyPopulated() {
        val playerMon = createTestPokemon(species = 6)
        val fieldData = FieldStatusBuilder.build(
            inBattle = false,
            attacker = playerMon,
            defender = null,
            attackerSlot = 0,
            profile = RomHackProfile.DEFAULT_FIRERED
        )

        assertFalse("inBattle must be false despite populated player party", fieldData.inBattle)
        assertFalse("Opponent should be missing when not in battle", fieldData.opponent.isVerified)

        val battleActiveData = FieldStatusBuilder.build(
            inBattle = true,
            attacker = playerMon,
            defender = createTestPokemon(species = 9),
            attackerSlot = 0,
            profile = RomHackProfile.DEFAULT_FIRERED
        )
        assertTrue("inBattle must be true when authoritative flag is true", battleActiveData.inBattle)
    }

    // 7. Active enemy switching
    @Test
    fun testActiveEnemySwitching() {
        val viewModel = CompanionViewModel()
        val enemy0 = createTestPokemon(species = 16, nickname = "Pidgey")
        val enemy1 = createTestPokemon(species = 19, nickname = "Rattata")
        val enemies = listOf(enemy0, enemy1)

        viewModel.updateEnemyParty(enemies)
        viewModel.setIsInBattle(true)

        // No synthetic active opponent is allowed until native observation supplies a slot.
        assertEquals(-1, viewModel.activeEnemyMemberIndex.value)

        // Switch to slot 1
        viewModel.setActiveEnemyMemberIndex(1)
        assertEquals(1, viewModel.activeEnemyMemberIndex.value)
        val active1 = enemies.getOrNull(viewModel.activeEnemyMemberIndex.value)
        assertEquals("Rattata", active1?.nickname)
    }

    // 8. Enemy disappearance / battle end
    @Test
    fun testEnemyDisappearanceAndBattleEnd() {
        val viewModel = CompanionViewModel()
        val enemy0 = createTestPokemon(species = 16, nickname = "Pidgey")
        viewModel.updateEnemyParty(listOf(enemy0))
        viewModel.setIsInBattle(true)

        assertTrue(viewModel.isInBattle.value)
        assertEquals(-1, viewModel.activeEnemyMemberIndex.value)

        // Battle ends: enemies disappear
        viewModel.updateEnemyParty(emptyList())

        assertFalse("isInBattle must be false when enemies disappear", viewModel.isInBattle.value)
        assertEquals(-1, viewModel.activeEnemyMemberIndex.value)

        // Opponent summary when battle has ended
        val summary = ParticipantSummaryBuilder.build(null, -1, RomHackProfile.DEFAULT_FIRERED)
        assertTrue(summary.isMissing)
        assertFalse(summary.isVerified)
        assertEquals("?", summary.displayName)
    }

    // 9. Toxic status decoding
    @Test
    fun testToxicStatusDecoding() {
        // Bit 7: Bad Poison (Toxic)
        val toxicVal = 1L shl 7
        assertEquals(StatusCondition.BAD_POISON, StatusConditionDecoder.decode(toxicVal))

        // Both bit 7 and bit 3 set: Toxic should take precedence
        val toxicWithPoisonBit = (1L shl 7) or (1L shl 3)
        assertEquals(StatusCondition.BAD_POISON, StatusConditionDecoder.decode(toxicWithPoisonBit))

        // Bit 3 only: regular Poison
        val poisonVal = 1L shl 3
        assertEquals(StatusCondition.POISON, StatusConditionDecoder.decode(poisonVal))

        // Other bits
        assertEquals(StatusCondition.SLEEP, StatusConditionDecoder.decode(3L))
        assertEquals(StatusCondition.BURN, StatusConditionDecoder.decode(1L shl 4))
        assertEquals(StatusCondition.FREEZE, StatusConditionDecoder.decode(1L shl 5))
        assertEquals(StatusCondition.PARALYSIS, StatusConditionDecoder.decode(1L shl 6))
        assertEquals(StatusCondition.HEALTHY, StatusConditionDecoder.decode(0L))
    }

    // 10. Unsupported / unverified profile behavior
    @Test
    fun testUnsupportedUnverifiedProfileBehavior() {
        val attacker = createTestPokemon(species = 6)
        val defender = createTestPokemon(species = 9)

        // Unverified profile summary
        val summary = ParticipantSummaryBuilder.build(attacker, 0, unverifiedProfile)
        assertFalse("Unverified profile participant must not be marked verified", summary.isVerified)
        assertEquals(DataConfidence.UNAVAILABLE, summary.confidence)

        // Unverified profile damage presentation
        val pres = BattlePresentationBuilder.build(
            moveInfo = MoveDatabase.get(7),
            currentPp = 15,
            attacker = attacker,
            defender = defender,
            profile = unverifiedProfile,
            calculator = stubCalculator
        )
        assertFalse(pres.damageVerified)
        assertEquals(DamageConfidence.UNAVAILABLE, pres.damageConfidence)
        assertEquals("Damage unavailable for this ROM/profile", pres.damageDisplayText)
    }

    private class RecordingInputDispatcher : BattleInputDispatcher {
        val recordedButtons = mutableListOf<Int>()
        override suspend fun sendButton(buttonMask: Int, durationMs: Long, delayMs: Long): Boolean {
            recordedButtons.add(buttonMask)
            return true
        }
    }

    // 11. Stat stages: clamping, multipliers, accuracy
    @Test
    fun testStatStages_multipliersAndClamping() {
        val defaultStages = StatStages()
        assertTrue(defaultStages.isNeutral)
        assertEquals(0, defaultStages.atk)

        // Test clamping via fromRawArray
        val clamped = requireNotNull(StatStages.fromRawArray(intArrayOf(-10, 10, 0, -4, 3, 7, -8)))
        assertEquals(-6, clamped.atk)
        assertEquals(6, clamped.def)
        assertEquals(0, clamped.spe)
        assertEquals(-4, clamped.spa)
        assertEquals(3, clamped.spd)
        assertEquals(6, clamped.acc)
        assertEquals(-6, clamped.eva)

        // Stat multipliers
        assertEquals(1.0, StatStages.statMultiplier(0), 0.001)
        assertEquals(1.5, StatStages.statMultiplier(1), 0.001)
        assertEquals(2.0, StatStages.statMultiplier(2), 0.001)
        assertEquals(4.0, StatStages.statMultiplier(6), 0.001)
        assertEquals(2.0 / 3.0, StatStages.statMultiplier(-1), 0.001)
        assertEquals(0.5, StatStages.statMultiplier(-2), 0.001)
        assertEquals(0.25, StatStages.statMultiplier(-6), 0.001)

        // Accuracy multipliers
        assertEquals(1.0, StatStages.accuracyMultiplier(0), 0.001)
        assertEquals(4.0 / 3.0, StatStages.accuracyMultiplier(1), 0.001)
        assertEquals(0.75, StatStages.accuracyMultiplier(-1), 0.001)
    }

    @Test
    fun testUnobservedStagesAndMultipliersDisplayUnknown() {
        assertNull(StatStages.fromRawArray(null))
        assertNull(StatStages.fromRawArray(IntArray(6)))
        assertEquals(StatStages(), StatStages.fromRawArray(IntArray(7)))
        assertEquals("?", StatStages.formatStage(null))
        assertEquals("?", StatStages.formatStageWithMultiplier(null))
        assertEquals("?", StatStages.formatStageWithMultiplier(null, accuracy = true))
        assertEquals(
            "+1 (${String.format("%.2f", 1.5)}×)",
            StatStages.formatStageWithMultiplier(1)
        )
        assertEquals(
            "+1 (${String.format("%.2f", 4.0 / 3.0)}×)",
            StatStages.formatStageWithMultiplier(1, accuracy = true)
        )
    }

    @Test
    fun testSpeedComparisonWithUnobservedStagesIsUnknownNotTie() {
        for ((playerStages, enemyStages) in listOf(
            null to StatStages(), StatStages() to null, null to null
        )) {
            val comparison = SpeedComparison.calculate(
                playerBaseSpeed = 100, playerStages = playerStages,
                enemyBaseSpeed = 100, enemyStages = enemyStages
            )
            assertNull(comparison.playerMovesFirst)
            assertFalse(comparison.isSpeedTie)
            assertFalse(comparison.isDefinitive)
            assertEquals("Speed unknown", comparison.orderLabel)
            if (playerStages == null) assertNull(comparison.playerEffectiveSpeed)
            else assertEquals(100, comparison.playerEffectiveSpeed)
            if (enemyStages == null) assertNull(comparison.enemyEffectiveSpeed)
            else assertEquals(100, comparison.enemyEffectiveSpeed)
        }
        val priority = SpeedComparison.calculate(
            playerBaseSpeed = 100, playerStages = null,
            enemyBaseSpeed = 100, enemyStages = null, playerMovePriority = 1
        )
        assertEquals(true, priority.playerMovesFirst)
        assertTrue(priority.isDefinitive)
        assertNull(priority.playerEffectiveSpeed)
        assertNull(priority.enemyEffectiveSpeed)
    }

    @Test
    fun testUnknownStagesPropagateThroughSummariesAndFieldStatus() {
        val attacker = createTestPokemon()
        val defender = createTestPokemon(species = 9)
        val summary = ParticipantSummaryBuilder.build(
            attacker, 0, RomHackProfile.DEFAULT_FIRERED, statStages = null
        )
        assertNull(summary.statStages)
        assertNull(summary.effectiveSpeed)
        val field = FieldStatusBuilder.build(
            inBattle = true, attacker = attacker, defender = defender,
            playerStages = StatStages(), enemyStages = null
        )
        assertNull(field.opponent.statStages)
        assertNull(field.opponent.effectiveSpeed)
        val comparison = requireNotNull(field.speedComparison)
        assertNull(comparison.playerMovesFirst)
        assertFalse(comparison.isSpeedTie)
    }

    @Test
    fun testVanillaDamageWithUnobservedStagesIsUnavailable() {
        val attacker = createTestPokemon(species = 6) // Charizard
        val defender = createTestPokemon(species = 9) // Blastoise
        val firePunch = MoveDatabase.get(7)
        // Positive control: the same inputs with observed stages do produce an estimate.
        val observed = BattlePresentationBuilder.build(
            moveInfo = firePunch,
            currentPp = 15,
            attacker = attacker,
            defender = defender,
            profile = RomHackProfile.DEFAULT_FIRERED,
            attackerStages = StatStages(),
            defenderStages = StatStages(),
            calculator = stubCalculator
        )
        assertEquals(DamageConfidence.ESTIMATE, observed.damageConfidence)
        for ((playerStages, enemyStages) in listOf(
            null to StatStages(), StatStages() to null
        )) {
            val presentation = BattlePresentationBuilder.build(
                moveInfo = firePunch,
                currentPp = 15,
                attacker = attacker,
                defender = defender,
                profile = RomHackProfile.DEFAULT_FIRERED,
                attackerStages = playerStages,
                defenderStages = enemyStages,
                calculator = BattleDamageCalculator { error("Unread stages must not become neutral damage boosts") }
            )
            assertEquals(DamageConfidence.UNAVAILABLE, presentation.damageConfidence)
            assertTrue(presentation.damageRange.isEmpty())
        }
    }

    // 12. Speed comparison: stages, paralysis, tailwind, trick room, priority
    @Test
    fun testSpeedComparison_calculations() {
        // Player faster
        val normal = SpeedComparison.calculate(
            playerBaseSpeed = 100,
            enemyBaseSpeed = 80
        )
        assertEquals(100, normal.playerEffectiveSpeed)
        assertEquals(80, normal.enemyEffectiveSpeed)
        assertEquals(true, normal.playerMovesFirst)
        assertFalse(normal.isSpeedTie)

        // Enemy faster
        val enemyFaster = SpeedComparison.calculate(
            playerBaseSpeed = 80,
            enemyBaseSpeed = 100
        )
        assertEquals(false, enemyFaster.playerMovesFirst)

        // Speed tie
        val tie = SpeedComparison.calculate(
            playerBaseSpeed = 100,
            enemyBaseSpeed = 100
        )
        assertTrue(tie.isSpeedTie)
        assertNull(tie.playerMovesFirst)

        // Gen 3 Paralysis reduces speed by 75% (0.25x)
        val paralyzed = SpeedComparison.calculate(
            playerBaseSpeed = 120,
            playerParalyzed = true,
            enemyBaseSpeed = 50
        )
        assertEquals(30, paralyzed.playerEffectiveSpeed)
        assertEquals(50, paralyzed.enemyEffectiveSpeed)
        assertEquals(false, paralyzed.playerMovesFirst)

        // Tailwind doubles speed (2x)
        val tailwind = SpeedComparison.calculate(
            playerBaseSpeed = 60,
            playerTailwind = true,
            enemyBaseSpeed = 100
        )
        assertEquals(120, tailwind.playerEffectiveSpeed)
        assertEquals(100, tailwind.enemyEffectiveSpeed)
        assertEquals(true, tailwind.playerMovesFirst)

        // Trick Room inverts speed order (lower speed moves first)
        val trickRoom = SpeedComparison.calculate(
            playerBaseSpeed = 100,
            enemyBaseSpeed = 60,
            trickRoom = true
        )
        assertEquals(false, trickRoom.playerMovesFirst)
        assertTrue(trickRoom.explanation.contains("Trick Room"))

        // Move Priority overrides speed order
        val priority = SpeedComparison.calculate(
            playerBaseSpeed = 50,
            enemyBaseSpeed = 150,
            playerMovePriority = 1,
            enemyMovePriority = 0
        )
        assertEquals(true, priority.playerMovesFirst)
        assertTrue(priority.explanation.contains("priority"))
    }

    // 13. buildDamageRequest incorporates boosts, weather, status, and side conditions
    @Test
    fun testBuildDamageRequest_boostsWeatherAndStatus() {
        val attacker = createTestPokemon(species = 6, statusCondition = 1L shl 4) // Burned
        val defender = createTestPokemon(species = 9, statusCondition = 1L shl 6) // Paralyzed

        val playerStages = StatStages(atk = 2, spa = 1)
        val enemyStages = StatStages(def = -1)
        val weather = WeatherType.RAIN
        val defenderSide = SideEffects(reflect = true)

        val req = buildDamageRequest(
            attacker = attacker,
            defender = defender,
            moveName = "Surf",
            natureName = "Hardy",
            attackerStages = playerStages,
            defenderStages = enemyStages,
            weather = weather,
            defenderSide = defenderSide
        )

        assertEquals("brn", req.attacker.status)
        assertEquals(2, req.attacker.boosts?.atk)
        assertEquals(1, req.attacker.boosts?.spa)

        assertEquals("par", req.defender.status)
        assertEquals(-1, req.defender.boosts?.def)

        assertEquals("Rain", req.field.weather)
        assertEquals(true, req.field.defenderSide?.isReflect)
        assertEquals(false, req.field.defenderSide?.isLightScreen)
    }

    // 14. BattleUiSnapshot state and confidence
    @Test
    fun testBattleUiSnapshot_stateAndConfidence() {
        val cmdSnapshot = BattleUiSnapshot(state = BattleUiState.COMMAND_MENU, isInputAccepted = true)
        assertTrue(cmdSnapshot.isInputAccepted)
        assertEquals(BattleUiState.COMMAND_MENU, cmdSnapshot.state)

        val moveSnapshot = BattleUiSnapshot(state = BattleUiState.MOVE_MENU, isInputAccepted = true)
        assertTrue(moveSnapshot.isInputAccepted)

        val partySnapshot = BattleUiSnapshot(state = BattleUiState.PARTY_MENU, isInputAccepted = true)
        assertTrue(partySnapshot.isInputAccepted)

        val animSnapshot = BattleUiSnapshot(state = BattleUiState.ANIMATION_OR_TEXT, isInputAccepted = false)
        assertFalse(animSnapshot.isInputAccepted)
    }

    // 17. BattleInputAdapter.selectMove fails closed when input is not accepted
    @Test
    fun testBattleInputAdapter_selectMove_safetyAbort() = runBlocking {
        val dispatcher = RecordingInputDispatcher()
        val adapter = BattleInputAdapter(dispatcher)

        val busyUi = BattleUiSnapshot(state = BattleUiState.ANIMATION_OR_TEXT, isInputAccepted = false)
        assertFalse(adapter.selectMove(0, busyUi))
        assertTrue(dispatcher.recordedButtons.isEmpty())

        val unknownUi = BattleUiSnapshot(state = BattleUiState.UNKNOWN, isInputAccepted = false)
        assertFalse(adapter.selectMove(1, unknownUi))
        assertTrue(dispatcher.recordedButtons.isEmpty())

        // Invalid slot bounds
        val readyUi = BattleUiSnapshot(
            state = BattleUiState.COMMAND_MENU,
            selectedActionIndex = 0,
            selectedMoveIndex = 0,
            stateConfidence = DataConfidence.VERIFIED,
            isInputAccepted = true,
            capabilities = BattleInteractionCapabilities.FULL_VERIFIED
        )
        assertFalse(adapter.selectMove(4, readyUi))
        assertFalse(adapter.selectMove(-1, readyUi))
        assertTrue(dispatcher.recordedButtons.isEmpty())
    }

    // 18. BattleInputAdapter.switchPokemon validates legality and emits correct macros
    @Test
    fun testBattleInputAdapter_switchPokemon_legalityAndMacro() = runBlocking {
        val dispatcher = RecordingInputDispatcher()
        val adapter = BattleInputAdapter(dispatcher)
        val ui = BattleUiSnapshot(
            state = BattleUiState.COMMAND_MENU,
            selectedActionIndex = 0,
            selectedPartySlot = 0,
            stateConfidence = DataConfidence.VERIFIED,
            isInputAccepted = true,
            capabilities = BattleInteractionCapabilities.FULL_VERIFIED
        )

        val mon0 = createTestPokemon(nickname = "LeadMon", currentHp = 100)
        val mon1 = createTestPokemon(nickname = "Candidate1", currentHp = 100)
        val mon2 = createTestPokemon(nickname = "FaintedMon", currentHp = 0)
        val mon3 = createTestPokemon(nickname = "Candidate3", currentHp = 50)
        val party = listOf(mon0, mon1, mon2, mon3)

        // Cannot switch to active Pokémon (slot 0)
        assertFalse("Cannot switch to active Pokémon", adapter.switchPokemon(0, ui, party, activeSlot = 0))
        assertTrue(dispatcher.recordedButtons.isEmpty())

        // Cannot switch to fainted Pokémon (slot 2)
        assertFalse("Cannot switch to fainted Pokémon", adapter.switchPokemon(2, ui, party, activeSlot = 0))
        assertTrue(dispatcher.recordedButtons.isEmpty())

        // Cannot switch during animation/text
        val busyUi = BattleUiSnapshot(state = BattleUiState.ANIMATION_OR_TEXT, isInputAccepted = false)
        assertFalse("Cannot switch when UI is busy", adapter.switchPokemon(1, busyUi, party, activeSlot = 0))
        assertTrue(dispatcher.recordedButtons.isEmpty())

        // Valid switch to slot 1 from COMMAND_MENU:
        // Down (to Pokemon) -> A (open party) -> Down (to slot 1) -> A (action menu) -> A (SHIFT)
        dispatcher.recordedButtons.clear()
        assertTrue(adapter.switchPokemon(1, ui, party, activeSlot = 0))
        assertEquals(
            listOf(InputManager.BTN_DOWN, InputManager.BTN_A, InputManager.BTN_DOWN, InputManager.BTN_A, InputManager.BTN_A),
            dispatcher.recordedButtons
        )

        // Valid switch to slot 3 from COMMAND_MENU:
        // Down (to Pokemon) -> A (open party) -> Down x3 -> A -> A
        dispatcher.recordedButtons.clear()
        assertTrue(adapter.switchPokemon(3, ui, party, activeSlot = 0))
        assertEquals(
            listOf(
                InputManager.BTN_DOWN, InputManager.BTN_A,
                InputManager.BTN_DOWN, InputManager.BTN_DOWN, InputManager.BTN_DOWN,
                InputManager.BTN_A, InputManager.BTN_A
            ),
            dispatcher.recordedButtons
        )

        // Valid switch from forced faint PARTY_MENU state:
        // Starts in party screen at slot 0: Down -> A -> A
        val partyUi = BattleUiSnapshot(
            state = BattleUiState.PARTY_MENU,
            selectedPartySlot = 0,
            stateConfidence = DataConfidence.VERIFIED,
            isInputAccepted = true,
            capabilities = BattleInteractionCapabilities.FULL_VERIFIED
        )
        dispatcher.recordedButtons.clear()
        assertTrue(adapter.switchPokemon(1, partyUi, party, activeSlot = 0))
        assertEquals(
            listOf(InputManager.BTN_DOWN, InputManager.BTN_A, InputManager.BTN_A),
            dispatcher.recordedButtons
        )
    }

    // 19. BattleInputAdapter.cancel emits BTN_B
    @Test
    fun testBattleInputAdapter_cancel() = runBlocking {
        val dispatcher = RecordingInputDispatcher()
        val adapter = BattleInputAdapter(dispatcher)
        assertTrue(adapter.cancel())
        assertEquals(listOf(InputManager.BTN_B), dispatcher.recordedButtons)
    }

    // 20. ParticipantSummaryBuilder computes effectiveSpeed factoring stages & paralysis
    @Test
    fun testParticipantSummary_effectiveSpeedAndStages() {
        val mon = createTestPokemon(species = 6) // Speed = 100
        val summaryNeutral = ParticipantSummaryBuilder.build(mon, 0, RomHackProfile.DEFAULT_FIRERED)
        assertEquals(100, summaryNeutral.effectiveSpeed)
        assertTrue(requireNotNull(summaryNeutral.statStages).isNeutral)

        // With +2 speed stage: 100 * 2.0 = 200
        val summaryBoosted = ParticipantSummaryBuilder.build(
            mon, 0, RomHackProfile.DEFAULT_FIRERED,
            statStages = StatStages(spe = 2, spa = 1)
        )
        assertEquals(200, summaryBoosted.effectiveSpeed)
        assertEquals(2, requireNotNull(summaryBoosted.statStages).spe)
        assertEquals(1, requireNotNull(summaryBoosted.statStages).spa)

        // Paralyzed with -1 speed stage: 100 * (2/3) * 0.25 = 16
        val monParalyzed = createTestPokemon(species = 6, statusCondition = 1L shl 6)
        val summaryParalyzed = ParticipantSummaryBuilder.build(
            monParalyzed, 0, RomHackProfile.DEFAULT_FIRERED,
            statStages = StatStages(spe = -1)
        )
        assertEquals(16, summaryParalyzed.effectiveSpeed)
    }

    // 21. Battle auto-open defaults on while verified touch controls default safely off.
    @Test
    fun testCompanionViewModel_battleAutoOpenAndInteractiveDefaults() {
        val vm = CompanionViewModel()
        assertTrue("Battle Console should auto-open by default", vm.isBattleAutoOpenEnabled.value)
        assertFalse("Verified touch-control permission defaults to disabled", vm.isInteractiveBattleControlsEnabled.value)
    }

    @Test
    fun testCompanionViewModel_battleAutoOpenCanBeDisabledWithoutRemovingBattle() {
        val vm = CompanionViewModel()
        vm.setBattleAutoOpenEnabled(false)
        assertFalse(vm.isBattleAutoOpenEnabled.value)
        vm.setBattleAutoOpenEnabled(true)
        assertTrue(vm.isBattleAutoOpenEnabled.value)
    }

    // 22. CompanionViewModel allows toggling interactive battle controls
    @Test
    fun testCompanionViewModel_interactiveBattleControlsToggle() {
        val vm = CompanionViewModel()
        vm.setInteractiveBattleControlsEnabled(false)
        assertFalse("Interactive controls should be disabled when set to false", vm.isInteractiveBattleControlsEnabled.value)

        vm.setInteractiveBattleControlsEnabled(true)
        assertTrue("Interactive controls should be enabled when set to true", vm.isInteractiveBattleControlsEnabled.value)
    }

    // ------------------------------------------------------------------
    // H&S held items: request-local relevance and structured item blockers
    // ------------------------------------------------------------------

    private fun recordingCalculator(sent: MutableList<DamageCalculationRequest>) = BattleDamageCalculator { request ->
        sent += request
        DamageCalculationResponse(success = true, minDamage = 8, maxDamage = 12,
            range = listOf(8, 10, 12), moveCategory = request.moveOverride?.category ?: "Physical",
            engineEcho = CalcEngineOperandEcho("(other)", "(other)", null, null, true))
    }

    @Test
    fun `known relevant live ability reaches Battle estimate after neutralization`() {
        val sent = mutableListOf<DamageCalculationRequest>()
        val context = hnsContext(
            playerAbilityId = 37,
            playerAbilityName = "Huge Power",
            randomAbilities = true
        )
        val result = buildHnsPresentation(33, context, recordingCalculator(sent))
        assertEquals(DamageConfidence.ESTIMATE, result.damageConfidence)
        assertEquals(listOf("You: Huge Power"), result.damageIgnoredMechanics.map { it.detail })
        assertTrue(result.damageDisplayText.contains("(Estimate)"))
        assertTrue(result.damageDisplayText.contains("Ignores:\nYou: Huge Power"))
        assertEquals(1, sent.size)
        assertEquals("(other)", sent.single().attacker.ability)
        assertNull(sent.single().attacker.abilityId)
    }

    @Test
    fun `live items proven irrelevant to this request reach an estimate and are stripped before the engine`() {
        // Real-device shape: exact H&S Singles, otherwise supported, where live items used to
        // refuse with HNS_ITEM_EFFECT_NOT_MODELLED. Your Charcoal cannot boost Normal Tackle and the
        // foe's Choice Band is read only when the foe attacks.
        val sent = mutableListOf<DamageCalculationRequest>()
        val context = hnsContext(
            playerItemId = 426,
            enemyObservation = hnsBattler(0, 1, listOf(1, 3), itemId = 442)
        )
        val result = buildHnsPresentation(33, context, recordingCalculator(sent))
        assertEquals(DamageConfidence.ESTIMATE, result.damageConfidence)
        assertEquals(CalcSupport.ESTIMATED, result.calculatorSupport)
        assertTrue(result.damageLimitations.none { it == CalcLimitation.HNS_ITEM_EFFECT_NOT_MODELLED })
        assertTrue(result.damageItemBlockers.isEmpty())
        assertTrue(result.damageBlockers.isEmpty())
        assertEquals(1, sent.size)
        // The engine never receives an H&S item name: a proven-irrelevant item is forwarded as none.
        assertNull(sent.single().attacker.item)
        assertNull(sent.single().defender.item)
        assertEquals(426, sent.single().attacker.itemId)
        assertEquals(442, sent.single().defender.itemId)
    }

    @Test
    fun `Choice Band is modeled on the matching category and neutral on the other`() {
        val sent = mutableListOf<DamageCalculationRequest>()
        val special = buildHnsPresentation(52, hnsContext(playerItemId = 442), recordingCalculator(sent)) // Ember
        assertEquals(MoveCategory.SPECIAL, special.category)
        assertEquals(DamageConfidence.ESTIMATE, special.damageConfidence)
        assertEquals(1, sent.size)

        val physical = buildHnsPresentation(33, hnsContext(playerItemId = 442), recordingCalculator(sent)) // Tackle
        assertEquals(DamageConfidence.ESTIMATE, physical.damageConfidence)
        assertTrue(physical.damageIgnoredMechanics.isEmpty())
        assertEquals(2, sent.size)
        assertNull(sent.last().attacker.item)
        assertEquals(442, sent.last().attacker.itemId)
    }

    @Test
    fun `relevant and unaudited live items name the side and exact pinned identity`() {
        val sent = mutableListOf<DamageCalculationRequest>()
        val calculator = recordingCalculator(sent)

        val foeSash = buildHnsPresentation(33,
            hnsContext(enemyObservation = hnsBattler(0, 1, listOf(1, 3), itemId = 481)), calculator)
        assertEquals(DamageConfidence.ESTIMATE, foeSash.damageConfidence)
        val itemBlocker = foeSash.damageIgnoredMechanics.single() as DamageBlockerPresentation.Item
        assertEquals(481, itemBlocker.decision.itemId)
        assertEquals(com.dualdex.calculator.HnsItemSide.DEFENDER, itemBlocker.decision.side)
        assertEquals(com.dualdex.calculator.HnsItemRequestRelevance.RELEVANT, itemBlocker.decision.relevance)
        assertTrue(itemBlocker.ignored)
        assertNull(sent.last().defender.item)
        assertNull(sent.last().defender.itemId)

        val primalOrb = buildHnsPresentation(33, hnsContext(playerItemId = 290), calculator) // Red Orb
        assertEquals(DamageConfidence.ESTIMATE, primalOrb.damageConfidence)
        assertTrue(primalOrb.damageIgnoredMechanics.isEmpty())
        assertEquals(2, sent.size)

        // The same Focus Sash on a damaged foe cannot activate (it requires hp == maxHP).
        val damagedFoe = buildHnsPresentation(33,
            hnsContext(enemyObservation = hnsBattler(0, 1, listOf(1, 3), itemId = 481, hp = 12, maxHp = 20)),
            calculator)
        assertEquals(DamageConfidence.ESTIMATE, damagedFoe.damageConfidence)
        assertTrue(damagedFoe.damageIgnoredMechanics.isEmpty())
        assertEquals(3, sent.size)
    }

    @Test
    fun `modeled attacker item composes with a foe item caveat`() {
        val sent = mutableListOf<DamageCalculationRequest>()
        val result = buildHnsPresentation(33,
            hnsContext(playerItemId = 442, enemyObservation = hnsBattler(0, 1, listOf(1, 3), itemId = 481)),
            recordingCalculator(sent))
        assertEquals(DamageConfidence.ESTIMATE, result.damageConfidence)
        assertEquals(listOf("Foe: Focus Sash"), result.damageIgnoredMechanics.map { it.detail })
        assertEquals(
            "Ignores:\nFoe: Focus Sash",
            result.damageDisplayText.substringAfter("(Estimate)").trim()
        )
        assertEquals(1, sent.size)
        assertNull(sent.single().attacker.item)
        assertEquals(442, sent.single().attacker.itemId)
        assertNull(sent.single().defender.item)
        assertNull(sent.single().defender.itemId)
    }

    @Test
    fun `an unrevealed foe is never described beyond what the battle has shown`() {
        val calculator = recordingCalculator(mutableListOf())
        fun shown(moveId: Int, context: BattleHnsCalculationContext, intel: FoeIntel?): MovePresentation =
            buildHnsPresentation(moveId, context, calculator).spoilerSafe(intel)
        fun allText(pres: MovePresentation) = listOf(
            pres.damageDisplayText, pres.damageUnavailableText, pres.damageUnavailableReason.orEmpty(),
            MoveTileModels.fullDamageText(pres, 20),
            MoveTileModels.from(pres, 20, showDamage = true, showEffectiveness = true, selectionAllowed = true).contentDescription
        ).joinToString("\n")

        val sash = hnsContext(playerItemId = 442, enemyObservation = hnsBattler(0, 1, listOf(1, 3), itemId = 481))
        val nothingSeen = shown(33, sash, null)
        assertFalse(allText(nothingSeen), allText(nothingSeen).contains("Focus Sash"))
        assertTrue(nothingSeen.damageDisplayText.contains("Foe item and ability not revealed"))
        assertEquals("a foe holding nothing reads exactly the same",
            allText(shown(33, hnsContext(playerItemId = 442), null)), allText(nothingSeen))

        val sashSeen = shown(33, sash, FoeIntel(0, item = FoeItemIntel(481, held = true)))
        assertTrue(sashSeen.damageDisplayText.contains("Ignores:\nFoe: Focus Sash"))
        assertTrue(sashSeen.damageDisplayText.contains("Foe ability not revealed"))
        assertFalse("a used-up item says nothing about a new one",
            allText(shown(33, sash, FoeIntel(0, item = FoeItemIntel(481, held = false)))).contains("Focus Sash"))

        // The player's own caveats are theirs to see.
        val own = shown(33, hnsContext(playerAbilityId = 37, playerAbilityName = "Huge Power", randomAbilities = true), null)
        assertTrue(own.damageDisplayText.contains("You: Huge Power"))
    }

    @Test
    fun `an unrevealed vanilla foe item never reaches the calculator or its KO text`() {
        val leftovers = 200
        val raichu = createTestPokemon(species = 26, nickname = "Raichu", moves = intArrayOf(85, 0, 0, 0))
        val sent = mutableListOf<DamageCalculationRequest>()
        fun shown(foeItemId: Int, intel: FoeIntel?): MovePresentation = BattlePresentationBuilder.build(
            moveInfo = MoveDatabase.get(85), // Thunderbolt
            currentPp = 15,
            attacker = raichu,
            defender = createTestPokemon(species = 9, nickname = "Blastoise").copy(heldItem = foeItemId),
            profile = RomHackProfile.DEFAULT_FIRERED,
            calculator = { request -> sent += request; runShippedCalculator(request) },
            foeItem = intel?.item
        ).spoilerSafe(intel)

        val hidden = shown(leftovers, null)
        assertNull(hidden.calculatorSupport)
        assertNull(sent.single().defender.item)
        assertEquals("guaranteed 2HKO", hidden.koChanceText)
        assertFalse(hidden.damageDisplayText, hidden.damageDisplayText.contains("Leftovers"))
        assertTrue(hidden.damageDisplayText, hidden.damageDisplayText.contains("Foe item and ability not revealed"))
        assertEquals("a foe holding nothing reads exactly the same", shown(0, null), hidden)

        val seen = shown(leftovers, FoeIntel(0, item = FoeItemIntel(leftovers, held = true)))
        assertEquals("Leftovers", sent.last().defender.item)
        assertEquals("guaranteed 2HKO after Leftovers recovery", seen.koChanceText)
        assertFalse(seen.damageDisplayText, seen.damageDisplayText.contains("Foe item"))

        val used = shown(leftovers, FoeIntel(0, item = FoeItemIntel(leftovers, held = false)))
        assertNull(sent.last().defender.item)
        assertEquals("guaranteed 2HKO", used.koChanceText)
    }

    @Test
    fun `revealing the foe item recalculates the move cards`() {
        fun key(item: FoeItemIntel?) = BattleMovePresentationCacheKey.from(
            createTestPokemon(), createTestPokemon(species = 9), RomHackProfile.DEFAULT_FIRERED, RuntimeRomTrust(),
            StatStages(), StatStages(), hnsContext(), foeItem = item)
        assertEquals(key(null), key(null))
        assertNotEquals(key(null), key(FoeItemIntel(200, held = true)))
    }

    @Test
    fun `refusal reasons do not name an unrevealed foe ability or item`() {
        val foeAbility = DamageBlockerPresentation.Ability(HnsAbilityRequestDecision(
            5, "Sturdy", HnsAbilitySide.DEFENDER, HnsAbilityCategory.UNSUPPORTED_DAMAGE_RELEVANT,
            HnsAbilityRequestRelevance.UNKNOWN, rationale = "Sturdy may apply"))
        val damp = DamageBlockerPresentation.Mechanic(
            "Damp prevents this move from executing", listOf(CalcLimitation.HNS_DAMP_BLOCKS_EXPLOSION))
        listOf(foeAbility, damp).forEach { blocker ->
            val refused = buildHnsPresentation(216, hnsContext()).copy(
                damageBlockers = listOf(blocker), damageUnavailableReason = blocker.headline,
                damageAbilityBlockers = listOf(foeAbility.decision)
            )
            val hidden = refused.spoilerSafe(null)
            assertEquals("Damage unavailable · Damage interaction not modelled", hidden.damageUnavailableText)
            assertEquals("Damage interaction not modelled", hidden.damageUnavailableReason)
            assertTrue(hidden.damageAbilityBlockers.isEmpty())
            assertEquals(refused, refused.spoilerSafe(FoeIntel(0, abilityId = 5)))
        }
    }

    @Test
    fun `unsupported move remains refused while ability and item limitations are retained`() {
        val sent = mutableListOf<DamageCalculationRequest>()
        val context = hnsContext(
            playerAbilityId = 37,
            playerAbilityName = "Huge Power",
            enemyObservation = hnsBattler(0, 1, listOf(1, 3), itemId = 481),
            randomAbilities = true
        )
        val result = buildHnsPresentation(68, context, recordingCalculator(sent)) // Counter: damage taken this turn
        assertEquals(DamageConfidence.UNAVAILABLE, result.damageConfidence)
        assertEquals("Move effect not modelled", result.damageUnavailableReason)
        assertEquals(
            listOf("Move effect not modelled"),
            result.damageBlockers.map { it.detail }
        )
        assertTrue(result.damageBlockers[0] is DamageBlockerPresentation.Mechanic)
        assertTrue(result.damageLimitations.containsAll(listOf(
            CalcLimitation.HNS_ABILITY_EFFECT_NOT_MODELLED,
            CalcLimitation.HNS_ITEM_EFFECT_NOT_MODELLED,
            CalcLimitation.HNS_MOVE_MECHANICS_NOT_MODELLED
        )))
        assertEquals(0, sent.size)
    }

    @Test
    fun `an item-dependent move stays refused even when the live item is proven irrelevant`() {
        val sent = mutableListOf<DamageCalculationRequest>()
        val calculator = recordingCalculator(sent)
        val heldBand = hnsBattler(0, 1, listOf(1, 3), itemId = 442)
        // Natural Gift needs a berry: the user's Zoom Lens and the foe's Choice Band do not block it as hold
        // effects, but the move-item interaction is an independent gate.
        val naturalGift = buildHnsPresentation(363, hnsContext(enemyObservation = heldBand,
            playerObservation = hnsBattler(0, 0, listOf(13), itemId = 482)), calculator)
        // Knock Off is modelled only from the observed item: an unread one keeps the same gate closed.
        val unreadItem = buildHnsPresentation(282,
            hnsContext(enemyObservation = heldBand.copy(state = heldBand.state.copy(itemId = null))), calculator)
        for (result in listOf(naturalGift, unreadItem)) {
            assertEquals(DamageConfidence.UNAVAILABLE, result.damageConfidence)
            assertTrue(result.damageLimitations.contains(CalcLimitation.HNS_ITEM_DEPENDENT_MOVE_NOT_MODELLED))
            assertEquals(0, sent.size)
        }
        assertFalse(naturalGift.damageLimitations.contains(CalcLimitation.HNS_ITEM_EFFECT_NOT_MODELLED))
        assertEquals("Move effect not modelled", naturalGift.damageUnavailableReason)
        // The observed Choice Band does authorize Knock Off, so the refusals above are about provenance.
        assertEquals(DamageConfidence.ESTIMATE,
            buildHnsPresentation(282, hnsContext(enemyObservation = heldBand), calculator).damageConfidence)
        assertEquals(442, sent.single().defender.itemId)
    }

    // ------------------------------------------------ live field state on the Battle tab

    private fun fieldContext(
        field: Int,
        playerItemId: Int = 0,
        foeItemId: Int = 0,
        weather: Int = 0,
        foeSide: Int = 0
    ) = hnsContext(
        playerObservation = hnsBattler(0, 0, listOf(13), itemId = playerItemId, fieldStatuses = field,
            battleWeather = weather),
        enemyObservation = hnsBattler(0, 1, listOf(1, 3), itemId = foeItemId, fieldStatuses = field, battleWeather = weather,
            sideStatuses = foeSide)
    )

    @Test
    fun `device regression - Wise Glasses on a Physical move is not a second blocker beside the field`() {
        val sent = mutableListOf<DamageCalculationRequest>()
        val tackle = buildHnsPresentation(33, fieldContext(field = 0x4, playerItemId = 476), recordingCalculator(sent))
        assertEquals(DamageConfidence.ESTIMATE, tackle.damageConfidence)
        assertTrue(tackle.damageDisplayText.contains("Ignores:\nField: Wonder Room"))
        assertTrue(tackle.damageBlockers.isEmpty())
        assertTrue(tackle.damageItemBlockers.isEmpty())

        // Special Water Gun with Wise Glasses keeps its modeled item and names Wonder Room.
        val waterGun = buildHnsPresentation(55, fieldContext(field = 0x4, playerItemId = 476), recordingCalculator(sent))
        assertEquals(DamageConfidence.ESTIMATE, waterGun.damageConfidence)
        assertTrue(waterGun.damageDisplayText.contains("Ignores:\nField: Wonder Room"))
        assertTrue(waterGun.damageItemBlockers.isEmpty())
        assertEquals(2, sent.size)

        // Focus Sash and Wonder Room remain separate, independently displayed caveats.
        val foeSash = buildHnsPresentation(55, fieldContext(field = 0x4, foeItemId = 481), recordingCalculator(sent))
        assertEquals(DamageConfidence.ESTIMATE, foeSash.damageConfidence)
        assertEquals(listOf("Foe: Focus Sash", "Field: Wonder Room"),
            foeSash.damageIgnoredMechanics.map { it.detail })
        assertTrue(foeSash.damageDisplayText.contains("Ignores:\nFoe: Focus Sash\nField: Wonder Room"))
        assertEquals(listOf(481), foeSash.damageIgnoredMechanics.filterIsInstance<DamageBlockerPresentation.Item>().map { it.decision.itemId })
        assertEquals(3, sent.size)
    }

    @Test
    fun `an irrelevant live terrain lets the ordinary move reach an estimate`() {
        val sent = mutableListOf<DamageCalculationRequest>()
        val result = buildHnsPresentation(33, fieldContext(field = 0x100, playerItemId = 476), recordingCalculator(sent))
        assertEquals(DamageConfidence.ESTIMATE, result.damageConfidence)
        assertEquals(1, sent.size)
        assertEquals(0x100, sent.single().hnsLiveBattleState?.fieldStatuses)

        // Special Water Gun with Wise Glasses also reaches an estimate
        val specialResult = buildHnsPresentation(55, fieldContext(field = 0x100, playerItemId = 476), recordingCalculator(sent))
        assertEquals(DamageConfidence.ESTIMATE, specialResult.damageConfidence)
        assertEquals(2, sent.size)
        assertEquals("Wise Glasses", sent.last().attacker.item)
    }

    @Test
    fun `field, weather and foe side status are distinct Battle-tab blockers`() {
        // Wonder Room is a complete field caveat. Weather and foe side status are the two blockers.
        val result = buildHnsPresentation(33, fieldContext(field = 0x4, weather = 0x20, foeSide = 0x100))
        assertEquals("2 blockers", result.damageUnavailableReason)
        assertEquals(
            listOf("Weather: not modelled (0x0020)", "Foe side: not modelled (0x00000100)"),
            result.damageBlockers.map { it.detail }
        )
        assertTrue(result.damageBlockers[0] is DamageBlockerPresentation.Weather)
        assertTrue(result.damageBlockers[1] is DamageBlockerPresentation.SideStatus)
        assertFalse(result.damageUnavailableText.contains("Field condition not modelled"))
    }

    @Test
    fun `the Battle status row shows the raw decoded field word`() {
        val context = fieldContext(field = 0x102)
        val state = HnsFieldDiagnostics.observedFieldState(hnsProfile, hnsTrust, context.playerBattlerState,
            context.enemyBattlerState)
        assertEquals("Trick Room + Electric Terrain (0x00000102)", HnsFieldDiagnostics.statusRow(state))
        val clear = fieldContext(field = 0)
        assertEquals("clear (0x00000000)", HnsFieldDiagnostics.statusRow(HnsFieldDiagnostics.observedFieldState(
            hnsProfile, hnsTrust, clear.playerBattlerState, clear.enemyBattlerState)))
        // A torn read (the two observations disagree) is shown as unread, never as clear.
        val torn = HnsFieldDiagnostics.observedFieldState(hnsProfile, hnsTrust,
            hnsBattler(0, 0, listOf(13), fieldStatuses = 0x100), hnsBattler(0, 1, listOf(1, 3), fieldStatuses = 0))
        assertEquals("Unread", HnsFieldDiagnostics.statusRow(torn))
    }
    @Test
    fun battleCoverageObservesCanonicalOutcomeWithoutChangingCalculator() {
        val contexts = listOf(hnsContext(),
            hnsContext(enemyObservation = hnsBattler(0, 1, listOf(1, 3), itemId = 481)),
            hnsContext().copy(challengeSettings = null))
        for (context in contexts) {
            val sent = mutableListOf<DamageCalculationRequest>()
            var captured: com.dualdex.calculator.CalcRequestOutcome? = null
            val observer = object : com.dualdex.coverage.HnsCalcCoverageLogger {
                override fun battle(active: Boolean) = Unit
                override fun record(move: com.dualdex.pokemon.MoveInfo, defender: ParsedPokemon,
                    profile: RomHackProfile, context: BattleHnsCalculationContext,
                    outcome: com.dualdex.calculator.CalcRequestOutcome) {
                    captured = outcome
                    throw IllegalStateException("Injected logger failure")
                }
            }
            fun build(logger: com.dualdex.coverage.HnsCalcCoverageLogger) = BattleHnsDamagePresenter.build(
                MoveDatabase.get(33, GameDataPackRegistry.getForProfile(hnsProfile)),
                createTestPokemon(species = 16), hnsProfile, hnsTrust, context,
                recordingCalculator(sent), StatStages(), StatStages(), logger)
            val baseline = build(com.dualdex.coverage.NoOpHnsCalcCoverageLogger)
            sent.clear()
            val observed = build(observer)
            assertEquals(baseline, observed)
            when (val outcome = captured) {
                is com.dualdex.calculator.CalcRequestOutcome.Ready -> {
                    assertSame(outcome.request, outcome.verdict.request)
                    assertEquals(listOf(outcome.request), sent)
                    assertTrue(outcome.verdict.mayRunEngine)
                }
                is com.dualdex.calculator.CalcRequestOutcome.Refused -> {
                    assertTrue(sent.isEmpty()); assertFalse(outcome.verdict.mayRunEngine)
                }
                null -> fail("Battle must observe its structured outcome")
            }
        }
    }

    @Test
    fun battleCoverageSessionInvalidatesPresentationCache() {
        val old = hnsContext().copy(coverageSession = 1)
        val new = old.copy(coverageSession = 2)
        fun key(c: BattleHnsCalculationContext) = BattleMovePresentationCacheKey.from(
            c.playerParty[0], createTestPokemon(species = 16), hnsProfile, hnsTrust, StatStages(), StatStages(), c)
        assertNotEquals(key(old), key(new))
    }

    private fun transformTestAttacker(moves: IntArray) =
        createTestPokemon(species = 152, moves = moves, pp = intArrayOf(9, 1, 0, 0))

    /** The move tiles as the Battle tab and the glance HUD build them; every damaging move rolls 50. */
    private fun battleTiles(
        moves: IntArray, context: BattleHnsCalculationContext, profile: RomHackProfile, trust: RuntimeRomTrust? = null
    ): List<MovePresentation?> = BattlePresentationBuilder.buildMoveSlots(
        attacker = transformTestAttacker(moves),
        defender = createTestPokemon(species = 16, nickname = "Pidgey"),
        profile = profile,
        runtimeTrust = trust,
        calculator = BattleDamageCalculator {
            DamageCalculationResponse(success = true, damageRolls = List(16) { 50 }, minDamage = 50, maxDamage = 50,
                range = listOf(50, 50), moveCategory = "Physical", koChanceText = "guaranteed 2HKO")
        },
        attackerStages = StatStages(),
        defenderStages = StatStages(),
        context = context,
        dataPack = GameDataPackRegistry.getForProfile(profile)
    )

    /** Rock Slide's battle tile with its KO plan at 80 HP. */
    private fun rockSlidePlan(
        moves: IntArray, context: BattleHnsCalculationContext, profile: RomHackProfile, trust: RuntimeRomTrust? = null
    ): Triple<MovePresentation, KoPlannerAttack, String> {
        val pack = GameDataPackRegistry.getForProfile(profile)
        val tile = battleTiles(moves, context, profile, trust)[1]!!
        val attack = KoPlannerAttack.of(tile, pack)!!
        return Triple(tile, attack, attack.describe(80, 80, TurnResidualConfig()))
    }

    private fun assertLastRockSlide(shown: Triple<MovePresentation, KoPlannerAttack, String>) {
        val (tile, attack, plan) = shown
        assertEquals(1, tile.currentPp)
        assertEquals("Only 1 PP left", tile.koChanceText)
        assertEquals(1, attack.turns)
        assertEquals("Rock Slide: no KO within 1 hit · Only 1 PP left", plan)
    }

    private fun assertUnknownRockSlidePp(shown: Triple<MovePresentation, KoPlannerAttack, String>) {
        val (tile, attack, plan) = shown
        assertNull(tile.currentPp)
        assertEquals("guaranteed 2HKO", tile.koChanceText)
        assertEquals(4, attack.turns)
        assertTrue(plan, plan.startsWith("Rock Slide: guaranteed 2HKO\n"))
    }

    @Test
    fun transformedHnsAttackerGetsNoKoPlanForItsUnreadMoves() {
        val moves = intArrayOf(144, 157, 0, 0) // Transform, Rock Slide
        val own = hnsContext()
        fun observed(partySlot: Int) = hnsBattler(partySlot, 0, listOf(13)).let {
            own.copy(playerBattlerState = it.copy(state = it.state.copy(volatileTransformed = true)))
        }
        assertLastRockSlide(rockSlidePlan(moves, own, hnsProfile, hnsTrust))
        // H&S does not read the copied moves, so the party's Rock Slide gets no PP, damage or KO plan.
        val stale = battleTiles(moves, observed(0), hnsProfile, hnsTrust)[1]!!
        assertNull(stale.currentPp)
        assertEquals(DamageConfidence.UNAVAILABLE, stale.damageConfidence)
        assertEquals(0, stale.maxDamage)
        assertEquals("", stale.koChanceText)
        assertNull(KoPlannerAttack.of(stale, GameDataPackRegistry.getForProfile(hnsProfile)))
        // The flag of another party member says nothing about this one.
        assertEquals(1, PartyMovePp.ofActiveBattler(transformTestAttacker(moves), observed(1))[1])
        assertFalse(PartyMovePp.areCurrentMovesUnread(observed(1)))
    }

    @Test
    fun unreadTransformMovesCannotBeSelected() {
        fun selectable(tiles: List<MovePresentation?>) = tiles.map { pres ->
            pres?.let { MoveTileModels.from(it, 100, true, true, selectionAllowed = true).selectable }
        }
        val moves = intArrayOf(144, 157, 33, 0) // Transform 9 PP, Rock Slide 1 PP, Tackle 0 PP
        val own = hnsContext()
        fun transformed(status: HnsBattlerRuntimeStatus) = own.copy(playerBattlerState = own.playerBattlerState!!.let {
            it.copy(state = it.state.copy(status = status, volatileTransformed = true))
        })
        assertEquals(listOf(true, true, false, null), selectable(battleTiles(moves, own, hnsProfile, hnsTrust)))
        // An invalid value in another field does not undo the Transform flag.
        for (status in listOf(HnsBattlerRuntimeStatus.OBSERVED, HnsBattlerRuntimeStatus.OBSERVED_INVALID)) {
            val unread = battleTiles(moves, transformed(status), hnsProfile, hnsTrust)
            // The spent Tackle slot has unknown PP now, which must not make it selectable.
            assertNull(unread[2]!!.currentPp)
            assertEquals("$status", listOf(false, false, false, null), selectable(unread))
            assertTrue(MoveTileModels.from(unread[2]!!, 100, true, true, true).contentDescription.endsWith("current move not read"))
        }
        // Copied moves that were read stay selectable.
        assertEquals(listOf(true, true, null, null),
            selectable(battleTiles(moves, liveMovesContext(33, 55, 0, 0), RomHackProfile.DEFAULT_FIRERED)))
    }

    /** A non-H&S Singles battle whose active battler was read with the moves [live]. */
    private fun liveMovesContext(vararg live: Int) = BattleHnsCalculationContext(
        playerParty = emptyList(), activePlayerSlot = 0, activeEnemySlot = 0, challengeSettings = null,
        playerBattlerState = null, enemyBattlerState = null, activeBattle = true,
        livePlayerMoves = PartyMovePp.observedMoves(
            LiveBattlerSnapshot(status = LiveBattlerStatus.OBSERVED, partySlot = 0, battlersCount = 2, moves = live.toList()), 0
        )
    )

    @Test
    fun transformShowsAndPlansOnlyTheLiveMoves() {
        val profile = RomHackProfile.DEFAULT_FIRERED
        val pack = GameDataPackRegistry.getForProfile(profile)
        val partyMoves = intArrayOf(144, 157, 0, 0) // Transform, Rock Slide

        fun assertShown(names: List<String?>, live: BattleHnsCalculationContext) {
            val tiles = battleTiles(partyMoves, live, profile)
            assertEquals(names, tiles.map { it?.name })
            // Unknown PP sets no limit, and each plan names the move the battler has now.
            assertTrue(tiles.filterNotNull().all { it.currentPp == null })
            assertEquals(names.filterNotNull(), tiles.filterNotNull().map { KoPlannerAttack.of(it, pack)!!.name })

            fun hudNames(presentations: List<MovePresentation?>) = BattleGlanceHudModel.buildSnapshot(
                romTitle = "FireRed", isInBattle = true, party = listOf(transformTestAttacker(partyMoves)),
                activePlayerIndex = 0, enemy = createTestPokemon(species = 16), playerStages = StatStages(),
                enemyStages = StatStages(), profile = profile, dataPack = pack,
                movePresentations = presentations, livePlayerMoves = live.livePlayerMoves
            ).moves.map { it.moveName }
            assertEquals(names.filterNotNull(), hudNames(tiles))
            assertEquals("pending names", names.filterNotNull(), hudNames(emptyList()))
        }
        assertShown(listOf("Tackle", "Water Gun", null, null), liveMovesContext(33, 55, 0, 0))
        // Source slots are kept, including one the party has empty and one the copied moveset leaves empty.
        assertShown(listOf("Tackle", null, "Water Gun", null), liveMovesContext(33, 0, 55, 0))
    }

    @Test
    fun replacedLiveMovesetPlansWithoutItsPartyPp() {
        fun shown(first: Int, live: BattleHnsCalculationContext) =
            rockSlidePlan(intArrayOf(first, 157, 0, 0), live, RomHackProfile.DEFAULT_FIRERED)

        val own = liveMovesContext(144, 157, 0, 0)
        val transformed = liveMovesContext(33, 157, 0, 0)
        assertLastRockSlide(shown(144, own))
        assertUnknownRockSlidePp(shown(144, transformed))
        // Mimic replaces only itself, and an unread moveset replaces nothing.
        assertLastRockSlide(shown(102, transformed))
        assertEquals("Tackle", battleTiles(intArrayOf(102, 157, 0, 0), transformed, RomHackProfile.DEFAULT_FIRERED)[0]!!.name)
        assertLastRockSlide(shown(144, liveMovesContext(0, 0, 0, 0)))

        fun key(c: BattleHnsCalculationContext) = BattleMovePresentationCacheKey.from(
            createTestPokemon(), null, RomHackProfile.DEFAULT_FIRERED, exactTrust(exactProfile()), StatStages(), StatStages(), c)
        assertNotEquals("cached tiles must not outlive Transform", key(own), key(transformed))
    }

    /** A running H&S core at the open move menu, cursor on slot 0. [battlers] is its live battler memory. */
    private inner class HnsMoveMenuCore(
        private val party: List<ParsedPokemon>, @Volatile var battlers: List<HnsBattlerRuntimeState>
    ) : LibretroCoreCoordinator(bridge = syntheticRomBridge()) {
        val presses = java.util.concurrent.CopyOnWriteArrayList<Int>()
        @Volatile var uiState = 2 // Move menu
        @Volatile var uiReads = 0
        @Volatile var onUiRead: () -> Unit = {}
        @Volatile var onPress: () -> Unit = {}

        override fun readBattleUiState(gameId: Int): Int {
            uiReads++
            onUiRead()
            return uiState or (1 shl 4) or (1 shl 8) or (1 shl 12) or (1 shl 16)
        }
        override fun readBattlePresence(gameId: Int) = 1
        override fun readPartyFromCore(gameId: Int) = party.toTypedArray()
        override fun getActiveBattlerSlot(gameId: Int) = if (battlers.size == 4) -1 else 0
        /** Role reads name nobody in Doubles, as in the native reader. */
        override fun readBattlerRuntimeState(gameId: Int, role: Int) =
            if (battlers.size == 4) HnsBattlerRuntimeState(status = HnsBattlerRuntimeStatus.AMBIGUOUS)
            else battlers[role]
        override fun readHnsBattlers(gameId: Int) = battlers
        override fun setInputButtons(buttonMask: Int) {
            if (buttonMask != 0) { presses += buttonMask; onPress() }
        }
    }

    /** A view model with the production adapter and dispatcher, after the polls that detect the battle. */
    private fun polledHnsSession(core: HnsMoveMenuCore): CompanionViewModel {
        val profile = hnsProfile.copy(battleUiVerified = true, commandCursorVerified = true,
            moveCursorVerified = true, moveSelectionVerified = true)
        val identity = RomIdentity(bundledHnsHash, "H&S test")
        return CompanionViewModel(coreCoordinator = core).also { vm ->
            vm.setRomSession(RomCompatibility.verified(profile, bundledHnsHash), identity)
            bindSyntheticRom(core, identity)
            vm.setInteractiveBattleControlsEnabled(true)
            repeat(2) { vm.pollTick() }
            assertTrue(vm.battleUiSnapshot.value.inputSafe)
        }
    }

    /** Taps move slot 0 through the production dispatcher while frames advance, without another poll. */
    private fun tapWhileRunning(vm: CompanionViewModel, core: HnsMoveMenuCore): BattleInputResult {
        core.emulationRunning = true
        val frames = thread { while (core.emulationRunning) { core.stepFrame(); Thread.sleep(1) } }
        return try {
            runBlocking { vm.battleInputAdapter.executeSelectMove(0, vm.battleUiSnapshot.value) }
        } finally {
            core.emulationRunning = false
            frames.join(5000)
        }
    }

    @Test
    fun productionWriteReadsTheTransformFlagFromTheLiveCore() {
        val refused = BattleInputResult.Cancelled(BattleInputAdapter.MOVES_UNREAD)
        val own = listOf(hnsBattler(0, 0, listOf(13)).state, hnsBattler(0, 1, listOf(1, 3)).state)
        val party = listOf(transformTestAttacker(intArrayOf(144, 157, 0, 0)))
        val changed = mapOf(
            "transformed" to own[0].copy(volatileTransformed = true),
            "transformed, invalid" to own[0].copy(
                status = HnsBattlerRuntimeStatus.OBSERVED_INVALID, volatileTransformed = true),
            "transformed after a switch" to own[0].copy(partySlot = 1, volatileTransformed = true),
            "volatiles unread" to own[0].copy(groupDVolatilesObserved = false),
            "unavailable" to HnsBattlerRuntimeState()
        )
        // During the tap, UI read 1 is the live menu read and UI read 2 is made inside the locked write
        // authorization. The UI state and cursor stay the same throughout.
        for ((name, state) in changed) for (changeOnRead in 1..2) {
            val case = "$name on UI read $changeOnRead"
            val core = HnsMoveMenuCore(party, own)
            val vm = polledHnsSession(core)
            val polled = core.uiReads
            core.onUiRead = {
                if (core.uiReads == polled + changeOnRead) {
                    // The read itself takes the lock once; a second hold is the dispatcher's own.
                    assertEquals(case, changeOnRead == 2, core.lock.holdCount > 1)
                    core.battlers = listOf(state, own[1])
                }
            }
            assertEquals(case, refused, tapWhileRunning(vm, core))
            assertEquals(case, polled + changeOnRead, core.uiReads)
            assertFalse("the poll never saw it", vm.playerBattlerState.value!!.state.volatileTransformed)
            assertEquals(case, emptyList<Int>(), core.presses)
        }
        // Unchanged, the same tap confirms, and the player's own Transform afterwards is still a success.
        val core = HnsMoveMenuCore(party, own)
        val vm = polledHnsSession(core)
        core.onPress = {
            core.uiState = 7 // Turn running
            core.battlers = listOf(changed.getValue("transformed"), own[1])
        }
        assertEquals(BattleInputResult.Success, tapWhileRunning(vm, core))
        assertEquals(listOf(InputManager.BTN_A), core.presses)
    }

    /**
     * Four live Doubles battlers, each side in party slots 0 and 1. [positions] holds each battler's
     * gBattlerPositions value: even is the player's side. [edit] changes one battler's own record.
     */
    private fun doublesBattlers(
        packetRead: Boolean = true, positions: List<Int> = listOf(0, 1, 2, 3),
        edit: (HnsBattlerRuntimeState) -> HnsBattlerRuntimeState = { it }
    ): List<HnsBattlerRuntimeState> {
        val states = positions.mapIndexed { index, position ->
            val player = position % 2 == 0
            edit(hnsBattler(position / 2, index, if (player) listOf(13) else listOf(1, 3), battlersCount = 4,
                speciesId = if (player) 152 else 16).state.copy(battlerPosition = position))
        }
        val packet = HnsDoublesRuntimeState(4, 0, listOf(0, 0), false, states.map {
            HnsDoublesBattler(it.battlerIndex!!, positions[it.battlerIndex!!], it.partySlot!!, it.hp, it.speciesId!!, 0, 0,
                false, false, it.volatileTransformed, 0, 0, 0)
        })
        assertTrue(packet.valid())
        return states.map { it.copy(doubles = packet.takeIf { packetRead }) }
    }

    /** The Battle tab's context for the player in party [slot] against the foe battler 1. */
    private fun doublesContext(vm: CompanionViewModel, slot: Int) = hnsContext().copy(
        playerParty = vm.playerParty.value, activePlayerSlot = slot,
        playerBattlerState = vm.selectedHnsPlayerObservation(slot) ?: vm.playerBattlerState.value,
        enemyBattlerState = vm.selectedHnsEnemyObservation()
    )

    @Test
    fun invalidTransformedDoublesAttackerStaysRefusedAndIsNoCalculatorOperand() {
        val moves = intArrayOf(33, 157, 0, 0) // Tackle, Rock Slide
        val party = listOf(transformTestAttacker(moves), transformTestAttacker(moves))
        fun polled(battlers: List<HnsBattlerRuntimeState>) = HnsMoveMenuCore(party, battlers).let { core ->
            polledHnsSession(core).also { it.selectHnsEnemyBattler(1) } to core
        }
        fun invalid(state: HnsBattlerRuntimeState) = state.copy(
            status = HnsBattlerRuntimeStatus.OBSERVED_INVALID, statStages = listOf(9) + List(7) { 0 })
        fun calculatorRequests(context: BattleHnsCalculationContext): Int {
            val sent = mutableListOf<DamageCalculationRequest>()
            buildHnsPresentation(33, context, recordingCalculator(sent))
            return sent.size
        }

        // Control: with every battler observed, Tackle is calculated and keeps its party PP.
        val (clean, _) = polled(doublesBattlers())
        assertEquals(1, calculatorRequests(doublesContext(clean, 0)))
        assertEquals(9, PartyMovePp.ofActiveBattler(party[0], doublesContext(clean, 0))[0])

        // An invalid field in one record can also leave the shared Doubles packet unread.
        for (packetRead in listOf(true, false)) {
            val case = "packet read $packetRead"
            val (vm, core) = polled(doublesBattlers(packetRead) {
                if (it.battlerIndex == 0) invalid(it).copy(volatileTransformed = true) else it
            })
            val context = doublesContext(vm, 0)
            assertNull(case, vm.playerBattlerState.value)
            assertTrue(case, PartyMovePp.areCurrentMovesUnread(context))
            assertEquals(case, listOf(null, null, null, null), PartyMovePp.ofActiveBattler(party[0], context))
            for (tile in battleTiles(moves, context, hnsProfile, hnsTrust).filterNotNull()) {
                assertNull(case, tile.currentPp)
                assertEquals(case, DamageConfidence.UNAVAILABLE, tile.damageConfidence)
                assertFalse(case, MoveTileModels.from(tile, 100, true, true, selectionAllowed = true).selectable)
            }
            val calcAttacker = CalcParticipantPresenter.attacker(
                party = vm.playerParty.value, selectedIndex = 0, speciesNameOf = { "Chikorita" },
                playerBattlerState = context.playerBattlerState, isExactHns = true, activeBattle = true)
            assertTrue(case, CalcTabScreenView.areAttackerMovesUnread(true, calcAttacker, context.playerBattlerState))
            assertEquals(case, BattleInputResult.Cancelled(BattleInputAdapter.MOVES_UNREAD), tapWhileRunning(vm, core))
            assertEquals(case, emptyList<Int>(), core.presses)

            // The refusal evidence authorizes no calculation, even for a caller that ignores it.
            assertEquals(HnsBattlerRuntimeStatus.OBSERVED_INVALID, context.playerBattlerState!!.state.status)
            assertEquals(case, 0, calculatorRequests(context))
            // The untransformed partner keeps its own moves and PP.
            val partner = doublesContext(vm, 1)
            assertFalse(case, PartyMovePp.areCurrentMovesUnread(partner))
            assertEquals(case, 9, PartyMovePp.ofActiveBattler(party[1], partner)[0])
        }

        // No other invalid battler is published: neither an untransformed player nor a transformed foe.
        for (index in 0..1) {
            val (vm, _) = polled(doublesBattlers {
                if (it.battlerIndex == index) invalid(it).copy(volatileTransformed = index == 1) else it
            })
            assertEquals((0..3) - index, vm.hnsBattlers.value.map { it.state.battlerIndex })
        }
    }

    private val swappedMoves = intArrayOf(33, 157, 0, 0) // Tackle, Rock Slide

    /** Polls a Doubles battle with players at battler indexes 1 and 3 and no shared packet. */
    private fun swappedDoublesSession(
        edit: (HnsBattlerRuntimeState) -> HnsBattlerRuntimeState
    ): Pair<CompanionViewModel, HnsMoveMenuCore> {
        val party = List(2) { transformTestAttacker(swappedMoves) }
        val core = HnsMoveMenuCore(party, doublesBattlers(packetRead = false, positions = listOf(1, 0, 3, 2), edit = edit))
        return polledHnsSession(core) to core
    }

    private fun invalidTransformed(state: HnsBattlerRuntimeState) = state.copy(
        status = HnsBattlerRuntimeStatus.OBSERVED_INVALID, statStages = listOf(9) + List(7) { 0 },
        volatileTransformed = true)

    /** Every surface refuses the party moves of player [slot], and nothing is sent to the calculator. */
    private fun assertPlayerMovesRefused(vm: CompanionViewModel, core: HnsMoveMenuCore, slot: Int) {
        val context = doublesContext(vm, slot)
        val attacker = vm.playerParty.value[slot]
        assertTrue(PartyMovePp.areCurrentMovesUnread(context))
        assertEquals(listOf(null, null, null, null), PartyMovePp.ofActiveBattler(attacker, context))
        for (tile in battleTiles(swappedMoves, context, hnsProfile, hnsTrust).filterNotNull()) {
            assertNull(tile.currentPp)
            assertEquals(DamageConfidence.UNAVAILABLE, tile.damageConfidence)
            assertFalse(MoveTileModels.from(tile, 100, true, true, selectionAllowed = true).selectable)
        }
        val calcAttacker = CalcParticipantPresenter.attacker(
            party = vm.playerParty.value, selectedIndex = slot, speciesNameOf = { "Chikorita" },
            playerBattlerState = context.playerBattlerState, isExactHns = true, activeBattle = true)
        assertTrue(CalcTabScreenView.areAttackerMovesUnread(true, calcAttacker, context.playerBattlerState))
        val sent = mutableListOf<DamageCalculationRequest>()
        buildHnsPresentation(33, context, recordingCalculator(sent))
        assertEquals(emptyList<DamageCalculationRequest>(), sent)
        assertEquals(BattleInputResult.Cancelled(BattleInputAdapter.MOVES_UNREAD), tapWhileRunning(vm, core))
        assertEquals(emptyList<Int>(), core.presses)
    }

    /** Player [slot] keeps its own party moves and PP on every surface. */
    private fun assertPlayerMovesIntact(vm: CompanionViewModel, slot: Int) {
        val context = doublesContext(vm, slot)
        assertNull(context.playerBattlerState)
        assertFalse(PartyMovePp.areCurrentMovesUnread(context))
        assertEquals(listOf(9, 1), PartyMovePp.ofActiveBattler(vm.playerParty.value[slot], context).take(2))
        val tiles = battleTiles(swappedMoves, context, hnsProfile, hnsTrust).take(2)
        assertEquals(listOf(9, 1), tiles.map { it!!.currentPp })
        assertTrue(tiles.all { MoveTileModels.from(it!!, 100, true, true, selectionAllowed = true).selectable })
    }

    @Test
    fun swappedPositionsKeepAnInvalidTransformedPlayerRefusedWithoutThePacket() {
        val (vm, core) = swappedDoublesSession { if (it.battlerIndex == 1) invalidTransformed(it) else it }
        assertEquals(listOf(1), vm.hnsBattlers.value.map { it.state.battlerIndex })
        assertEquals(1, vm.selectedHnsPlayerObservation(0)!!.state.battlerIndex)
        assertPlayerMovesRefused(vm, core, slot = 0)
        assertPlayerMovesIntact(vm, slot = 1)
    }

    @Test
    fun swappedPositionsNeverMistakeAnInvalidTransformedFoeForThePlayer() {
        val (vm, core) = swappedDoublesSession { if (it.battlerIndex == 0) invalidTransformed(it) else it }
        assertEquals(emptyList<Int>(), vm.hnsBattlers.value.map { it.state.battlerIndex })
        assertPlayerMovesIntact(vm, slot = 0)
        assertPlayerMovesIntact(vm, slot = 1)
        // Write authorization reads the player's own untransformed record, so the foe refuses nothing.
        assertEquals(BattleInputResult.Success, tapWhileRunning(vm, core.also { it.onPress = { it.uiState = 7 } }))
        assertEquals(listOf(InputManager.BTN_A), core.presses)

        // The player's own Transform since that poll still refuses, at its swapped index.
        val (stale, live) = swappedDoublesSession { it }
        live.battlers = live.battlers.map { if (it.battlerIndex == 1) invalidTransformed(it) else it }
        assertEquals(BattleInputResult.Cancelled(BattleInputAdapter.MOVES_UNREAD), tapWhileRunning(stale, live))
        assertEquals(emptyList<Int>(), live.presses)
    }

    @Test
    fun transformedBattlerWithAnUnreadSideRefusesOnlyItsOwnPartySlot() {
        for (index in 0..1) { // Either battler may be the player's.
            val (vm, core) = swappedDoublesSession {
                (if (it.battlerIndex == index) invalidTransformed(it) else it).copy(battlerPosition = null)
            }
            assertEquals(listOf(index), vm.hnsBattlers.value.map { it.state.battlerIndex })
            assertNull(vm.hnsBattlers.value.single().state.isPlayerSide)
            assertPlayerMovesRefused(vm, core, slot = 0)
            assertPlayerMovesIntact(vm, slot = 1)
            vm.selectHnsEnemyBattler(index)
            assertNull("an unread side is no target either", vm.selectedHnsEnemyBattler.value)
        }
    }

    /**
     * The native tuple of a transformed Doubles battler in party slot 0 whose shared packet was not read.
     * Without a [position] it is the legacy 208-word tuple, which says nothing about the side.
     */
    private fun transformedTuple(index: Int, position: Int?): IntArray {
        val raw = IntArray(if (position == null) 208 else 210)
        raw[0] = 2 // OBSERVED
        raw[1] = index
        raw[3] = 1 // party slot 0 known
        raw[4] = 1; raw[7] = 1; raw[9] = 1; raw[10] = 13; raw[13] = 1 // ability, one type, item
        raw[39] = 1; raw[40] = 4; raw[41] = 1 // four battlers
        raw[42] = 1; raw[43] = 20; raw[44] = 20
        raw[47] = 1 // volatile window read
        raw[72] = 1; raw[73] = 152
        raw[80] = 1 // transformed
        raw[100] = HnsGroupDLayout.SPECIES_COUNT
        raw[101] = HnsGroupDLayout.METRONOME_ITEM_COUNTER_WIDTH
        raw[102] = HnsGroupDLayout.TRANSFORMED_MON_SPECIES_WIDTH
        if (position != null) { raw[208] = 1; raw[209] = position }
        return raw
    }

    @Test
    fun invalidParadoxStatDoesNotEraseTheObservedTransformOfASwappedPlayer() {
        val raw = transformedTuple(index = 1, position = 0)
        raw[0] = 3 // OBSERVED_INVALID
        raw[82] = 6 // outside NUM_STATS
        val decoded = HnsBattlerRuntimeState.fromNativeArray(raw)
        assertFalse("no Group D operand is authorized", decoded.groupDVolatilesObserved)

        val (vm, core) = swappedDoublesSession { if (it.battlerIndex == 1) decoded else it }
        assertEquals(listOf(1), vm.hnsBattlers.value.map { it.state.battlerIndex })
        assertNull(vm.hnsBattlers.value.single().state.doubles)
        assertPlayerMovesRefused(vm, core, slot = 0)
        assertPlayerMovesIntact(vm, slot = 1)
    }

    @Test
    fun selectedFoeIsDroppedWhenItsSideBecomesUnread() {
        val positions = listOf(1, 0, 3, 2)
        val party = List(2) { transformTestAttacker(swappedMoves) }
        val core = HnsMoveMenuCore(party, doublesBattlers(positions = positions))
        val vm = polledHnsSession(core)
        vm.selectHnsEnemyBattler(0)
        vm.pollTick()
        assertEquals("a foe that is still read stays selected", 0, vm.selectedHnsEnemyBattler.value)
        assertEquals(false, vm.selectedHnsEnemyObservation()!!.state.isPlayerSide)

        // A view can refresh as soon as the new battlers are published, before the selection is cleared.
        val targetsOnPublish = mutableListOf<BattlerRuntimeObservation?>()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        try {
            scope.launch { vm.hnsBattlers.drop(1).collect { targetsOnPublish += vm.selectedHnsEnemyObservation() } }
            val legacy = HnsBattlerRuntimeState.fromNativeArray(transformedTuple(index = 0, position = null))
            core.battlers = doublesBattlers(packetRead = false, positions = positions) {
                if (it.battlerIndex == 0) legacy else it.copy(battlerPosition = null)
            }
            vm.pollTick()
        } finally {
            scope.cancel()
        }

        val evidence = vm.hnsBattlers.value.single().state
        assertEquals(0, evidence.battlerIndex)
        assertNull(evidence.isPlayerSide)
        assertNull("not retained", vm.selectedHnsEnemyBattler.value)
        assertNull("not retrieved", vm.selectedHnsEnemyObservation())
        assertEquals("not retrieved while publishing", listOf(null), targetsOnPublish)
        assertPlayerMovesRefused(vm, core, slot = 0)
        assertPlayerMovesIntact(vm, slot = 1)
    }
}
