package com.dualdex.companion

import com.dualdex.battle.BattlePresence
import com.dualdex.battle.BattleUiState
import com.dualdex.battle.TouchBattleOutcome
import com.dualdex.battle.VanillaTouchBattleController
import com.dualdex.emulator.ControllerInputRouter
import com.dualdex.emulator.InputManager
import com.dualdex.emulator.LibretroCoreBridge
import com.dualdex.emulator.LibretroCoreCoordinator
import com.dualdex.emulator.RomIdentity
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.romhack.ProfileLoader
import com.dualdex.romhack.ProfileMatchMethod
import com.dualdex.romhack.RomCompatibility
import com.dualdex.romhack.RomHackProfile
import java.io.File
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Wave4TouchBattleIntegrationTest {

    private val fireRedRev0Sha = "3d0c79f1627022e18765766f6cb5ea067f6b5bf7dca115552189ad65a5c3a8ac"
    private val emeraldSha = "a9dec84dfe7f62ab2220bafaef7479da0929d066ece16a6885f6226db19085af"
    private val hnsSha = "edf76ecf2a1c23a65c62ab63b1c0e775965978c81baeed20e249e96b3417679b"

    private fun vanillaFireRedProfile() = RomHackProfile(
        id = "vanilla_firered",
        name = "Pokemon FireRed",
        baseGame = "FireRed",
        gameId = 2,
        engine = "Vanilla",
        hasPhysSpecSplit = false,
        sha256Hashes = listOf(fireRedRev0Sha),
        isVerified = true,
        memoryLayoutVerified = true,
        battleStateReadVerified = true,
        battleUiVerified = true,
        interactiveControlsVerified = true,
        gameDataPackId = "gen3_vanilla"
    )

    private fun vanillaEmeraldProfile() = RomHackProfile(
        id = "vanilla_emerald",
        name = "Pokemon Emerald",
        baseGame = "Emerald",
        gameId = 1,
        engine = "Vanilla",
        hasPhysSpecSplit = false,
        sha256Hashes = listOf(emeraldSha),
        isVerified = true,
        memoryLayoutVerified = true,
        battleStateReadVerified = true,
        battleUiVerified = true,
        interactiveControlsVerified = true,
        gameDataPackId = "gen3_vanilla"
    )

    private fun repositoryRoot(): File =
        generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
            .firstOrNull {
                File(it, "app/src/main/assets/profiles").isDirectory &&
                    File(it, "native/include/pokemon_reader.h").isFile
            }
            ?: throw AssertionError("Unable to locate DualDex repository root")

    private fun testMon(
        species: Int = 6,
        pid: Long = 101L,
        moves: IntArray = intArrayOf(33, 55, 53, 0),
        hp: Int = 120
    ) = ParsedPokemon(
        isValid = true,
        isEmpty = false,
        pid = pid,
        tid = 1000,
        sid = 2000,
        nickname = "Charizard",
        otName = "Red",
        species = species,
        heldItem = 0,
        level = 50,
        nature = 0,
        natureName = "Hardy",
        isShiny = false,
        abilitySlot = 0,
        isEgg = false,
        friendship = 255,
        experience = 100000L,
        hpIv = 31, attackIv = 31, defenseIv = 31, speedIv = 31, spAttackIv = 31, spDefenseIv = 31,
        hpEv = 0, attackEv = 0, defenseEv = 0, speedEv = 0, spAttackEv = 0, spDefenseEv = 0,
        moves = moves,
        pp = intArrayOf(35, 25, 15, 0),
        currentHp = hp,
        maxHp = 120,
        attack = 100,
        defense = 100,
        speed = 100,
        spAttack = 100,
        spDefense = 100,
        statusCondition = 0L
    )

    private open class SyntheticBattleCoordinator : LibretroCoreCoordinator(
        bridge = object : LibretroCoreBridge {
            override fun loadRom(romPath: String) = true
            override fun unloadRom() = true
            override fun loadState(statePath: String) = true
            override fun stepFrame() = true
        }
    ) {
        var uiState: BattleUiState = BattleUiState.COMMAND_MENU
        var playerBattlerCount: Int? = 1
        var actionCursor = 0
        var moveCursor = 0
        var selectedMove: Int? = null
        var bagOpened = false
        var runDismissRemaining = 2
        var isWild = true
        var inBattle = true
        var battlePresenceCodeOverride: Int? = null
        var liveParty: Array<ParsedPokemon>? = null
        var liveActiveSlot: Int = 0
        var readBattleUiStateCalls = 0
        var battlePresenceCalls = 0
        var readPartyCalls = 0
        var lastMask = 0
        val recordedPresses = mutableListOf<Int>()

        override fun setInputButtons(buttonMask: Int) {
            val rising = buttonMask and lastMask.inv()
            lastMask = buttonMask
            if (rising != 0) {
                recordedPresses += rising
                applyButton(rising)
            }
        }

        override fun readBattlePresence(gameId: Int): Int {
            check(lock.isHeldByCurrentThread) { "readBattlePresence must run inside core lock" }
            battlePresenceCalls++
            return battlePresenceCodeOverride ?: if (inBattle) 1 else 0
        }

        override fun readPartyFromCore(gameId: Int): Array<ParsedPokemon>? {
            check(lock.isHeldByCurrentThread) { "readPartyFromCore must run inside core lock" }
            readPartyCalls++
            return liveParty
        }

        override fun getActiveBattlerSlot(gameId: Int): Int {
            check(lock.isHeldByCurrentThread) { "getActiveBattlerSlot must run inside core lock" }
            return liveActiveSlot
        }

        override fun readBattleUiState(gameId: Int): Int {
            check(lock.isHeldByCurrentThread) { "readBattleUiState must run inside core lock" }
            readBattleUiStateCalls++
            val code = when (uiState) {
                BattleUiState.COMMAND_MENU -> 1
                BattleUiState.MOVE_MENU -> 2
                BattleUiState.PARTY_MENU -> 3
                BattleUiState.ANIMATION_OR_TEXT -> 4
                BattleUiState.TARGET_SELECT -> 6
                BattleUiState.TURN_RUNNING -> 7
                BattleUiState.SELECTION_MESSAGE -> 8
                else -> 5
            }
            val players = playerBattlerCount ?: 0
            return code or (1 shl 4) or ((actionCursor + 1) shl 8) or ((moveCursor + 1) shl 12) or (players shl 16)
        }

        private fun applyButton(mask: Int) {
            when (uiState) {
                BattleUiState.COMMAND_MENU -> when (mask) {
                    InputManager.BTN_LEFT -> actionCursor = actionCursor and 2
                    InputManager.BTN_RIGHT -> actionCursor = actionCursor or 1
                    InputManager.BTN_UP -> actionCursor = actionCursor and 1
                    InputManager.BTN_DOWN -> actionCursor = actionCursor or 2
                    InputManager.BTN_A -> when (actionCursor) {
                        0 -> uiState = BattleUiState.MOVE_MENU
                        1 -> {
                            bagOpened = true
                            uiState = BattleUiState.BAG_MENU
                        }
                        3 -> if (isWild) {
                            uiState = BattleUiState.ANIMATION_OR_TEXT
                        }
                    }
                }
                BattleUiState.MOVE_MENU -> when (mask) {
                    InputManager.BTN_LEFT -> moveCursor = moveCursor and 2
                    InputManager.BTN_RIGHT -> moveCursor = moveCursor or 1
                    InputManager.BTN_UP -> moveCursor = moveCursor and 1
                    InputManager.BTN_DOWN -> moveCursor = moveCursor or 2
                    InputManager.BTN_A -> {
                        selectedMove = moveCursor
                        uiState = BattleUiState.TURN_RUNNING
                    }
                }
                BattleUiState.ANIMATION_OR_TEXT -> {
                    if (mask == InputManager.BTN_B && isWild) {
                        if (runDismissRemaining > 0) runDismissRemaining--
                        if (runDismissRemaining == 0) {
                            inBattle = false
                            uiState = BattleUiState.UNKNOWN
                        }
                    }
                }
                else -> Unit
            }
        }
    }

    private fun setupViewModel(
        coordinator: SyntheticBattleCoordinator,
        profile: RomHackProfile = vanillaFireRedProfile(),
        sha256: String = fireRedRev0Sha,
        matchMethod: ProfileMatchMethod = ProfileMatchMethod.EXACT_SHA256,
        moves: IntArray = intArrayOf(33, 55, 53, 0)
    ): CompanionViewModel {
        val identity = RomIdentity(sha256, profile.name)
        assertTrue(coordinator.loadVerifiedRom("rom.gba", identity))
        coordinator.emulationRunning = true

        val vm = CompanionViewModel(coreCoordinator = coordinator) { dispatcher ->
            VanillaTouchBattleController(
                dispatcher = dispatcher,
                pressMs = 0L,
                delayMs = 0L,
                pollDelayMs = 0L,
                settleFrames = 0
            )
        }
        val compat = if (matchMethod == ProfileMatchMethod.EXACT_SHA256) {
            RomCompatibility.verified(profile, sha256, matchMethod)
        } else {
            RomCompatibility.recognizedUnverified(profile, sha256, matchMethod, "Unverified match")
        }
        vm.setRomSession(compat, identity)
        vm.setInteractiveBattleControlsEnabled(true)
        val partyList = listOf(testMon(moves = moves), testMon(pid = 202L))
        coordinator.liveParty = partyList.toTypedArray()
        coordinator.liveActiveSlot = 0
        vm.updateManualParty(partyList)
        vm.setActivePlayerBattlerIndex(0)
        vm.setIsInBattle(true)
        return vm
    }

    @Test
    fun exactVerifiedVanillaSinglesDispatchesMoveBagAndWildRunEndToEnd() = runBlocking {
        val prevProvider = ControllerInputRouter.coordinatorProvider
        val coordinator = SyntheticBattleCoordinator()
        ControllerInputRouter.coordinatorProvider = { coordinator }
        ControllerInputRouter.reset()
        var vmRef: CompanionViewModel? = null
        val frameDriver = launch {
            while (isActive) {
                coordinator.stepFrame()
                if (!coordinator.inBattle) {
                    vmRef?.setIsInBattle(false)
                }
                kotlinx.coroutines.delay(1L)
            }
        }
        try {
            val vm = setupViewModel(coordinator, vanillaEmeraldProfile(), emeraldSha)
            vmRef = vm
            vm.vanillaWildBattleProvider = { _, _ -> coordinator.isWild }

            assertTrue(vm.isVanillaTouchBattleSupported())
            assertTrue(vm.isVanillaTouchBattleActive())

            // 1. Select move 2 (bottom-left) from COMMAND_MENU with non-zero starting cursors
            coordinator.actionCursor = 3
            coordinator.moveCursor = 1
            val moveOutcome = withTimeout(2_000L) { vm.selectVanillaMove(2) }
            assertEquals(TouchBattleOutcome.Accepted, moveOutcome)
            assertEquals(2, coordinator.selectedMove)
            assertEquals(
                listOf(
                    InputManager.BTN_UP, InputManager.BTN_LEFT, InputManager.BTN_A,
                    InputManager.BTN_UP, InputManager.BTN_LEFT, InputManager.BTN_DOWN, InputManager.BTN_A
                ),
                coordinator.recordedPresses
            )

            // 2. Open Bag from COMMAND_MENU
            coordinator.recordedPresses.clear()
            coordinator.uiState = BattleUiState.COMMAND_MENU
            coordinator.actionCursor = 2
            val bagOutcome = withTimeout(2_000L) { vm.openVanillaBag() }
            assertEquals(TouchBattleOutcome.Accepted, bagOutcome)
            assertTrue(coordinator.bagOpened)
            assertEquals(
                listOf(InputManager.BTN_UP, InputManager.BTN_LEFT, InputManager.BTN_RIGHT, InputManager.BTN_A),
                coordinator.recordedPresses
            )

            // 3. Run in wild battle (authoritatively wild -> Accepted)
            coordinator.recordedPresses.clear()
            coordinator.uiState = BattleUiState.COMMAND_MENU
            coordinator.actionCursor = 0
            coordinator.runDismissRemaining = 2
            val runOutcome = withTimeout(2_000L) {
                vm.runFromVanillaBattle()
            }
            assertEquals(TouchBattleOutcome.Accepted, runOutcome)
            assertFalse(coordinator.inBattle)
            assertTrue(coordinator.recordedPresses.take(5) == listOf(
                InputManager.BTN_UP, InputManager.BTN_LEFT,
                InputManager.BTN_RIGHT, InputManager.BTN_DOWN,
                InputManager.BTN_A
            ))
            assertTrue(coordinator.recordedPresses.count { it == InputManager.BTN_B } in 2..6)
        } finally {
            frameDriver.cancel()
            coordinator.emulationRunning = false
            ControllerInputRouter.reset()
            ControllerInputRouter.coordinatorProvider = prevProvider
            coordinator.cleanup()
        }
    }

    @Test
    fun failClosedGuardsRefuseWithZeroDispatchedInputs() = runBlocking {
        val prevProvider = ControllerInputRouter.coordinatorProvider
        val coordinator = SyntheticBattleCoordinator()
        ControllerInputRouter.coordinatorProvider = { coordinator }
        ControllerInputRouter.reset()
        try {
            val vm = setupViewModel(coordinator, vanillaFireRedProfile(), fireRedRev0Sha)
            vm.vanillaWildBattleProvider = { _, _ -> true }

            // 1. Empty move slot (slot 3 has moveId == 0)
            val emptySlotOutcome = vm.selectVanillaMove(3)
            assertTrue(emptySlotOutcome is TouchBattleOutcome.Refused)
            assertTrue(coordinator.recordedPresses.isEmpty())

            // 2. Doubles battle (playerBattlerCount == 2) and unknown battler count (null)
            coordinator.playerBattlerCount = 2
            assertTrue(vm.selectVanillaMove(0) is TouchBattleOutcome.Refused)
            assertTrue(vm.openVanillaBag() is TouchBattleOutcome.Refused)
            assertTrue(vm.runFromVanillaBattle() is TouchBattleOutcome.Refused)
            coordinator.playerBattlerCount = null
            assertTrue(vm.selectVanillaMove(0) is TouchBattleOutcome.Refused)
            assertTrue(coordinator.recordedPresses.isEmpty())
            coordinator.playerBattlerCount = 1

            // 3. Unknown wild-battle status (null provider) or trainer battle refuses Run
            vm.vanillaWildBattleProvider = null
            assertTrue(vm.runFromVanillaBattle() is TouchBattleOutcome.Refused)
            vm.vanillaWildBattleProvider = { _, _ -> false }
            assertTrue(vm.runFromVanillaBattle() is TouchBattleOutcome.Refused)
            assertTrue(coordinator.recordedPresses.isEmpty())
            vm.vanillaWildBattleProvider = { _, _ -> true }

            // 4. RetroAchievements Hardcore ON refuses all actions even when userEnabled = true
            coordinator.executeExclusive { coordinator.setRaHardcoreLocked(true) }
            assertFalse(vm.isVanillaTouchBattleActive())
            assertTrue(vm.selectVanillaMove(0) is TouchBattleOutcome.Refused)
            assertTrue(vm.openVanillaBag() is TouchBattleOutcome.Refused)
            assertTrue(vm.runFromVanillaBattle() is TouchBattleOutcome.Refused)
            assertTrue(vm.switchVanillaPokemon(202L) is TouchBattleOutcome.Refused)
            assertTrue(coordinator.recordedPresses.isEmpty())
            coordinator.executeExclusive { coordinator.setRaHardcoreLocked(false) }

            // 5. User setting OFF refuses all actions
            vm.setInteractiveBattleControlsEnabled(false)
            assertFalse(vm.isVanillaTouchBattleActive())
            assertTrue(vm.selectVanillaMove(0) is TouchBattleOutcome.Refused)
            assertTrue(vm.openVanillaBag() is TouchBattleOutcome.Refused)
            assertTrue(vm.runFromVanillaBattle() is TouchBattleOutcome.Refused)
            assertTrue(coordinator.recordedPresses.isEmpty())
            vm.setInteractiveBattleControlsEnabled(true)

            // 6. Unreadable party cursor keeps switch ineligible
            assertFalse(vm.hasVerifiedVanillaPartyCursor())
            assertFalse(vm.isVanillaSwitchEligible())

            // 7. Non-vanilla profile (H&S) and filename-matched unverified FireRed fail closed
            val hnsProfile = RomHackProfile(
                id = "heart_and_soul",
                name = "Pokemon Heart & Soul",
                baseGame = "Emerald",
                gameId = 8,
                engine = "pokeemerald-expansion",
                hasPhysSpecSplit = true,
                sha256Hashes = listOf(hnsSha),
                isVerified = true,
                memoryLayoutVerified = true,
                battleStateReadVerified = true,
                battleUiVerified = true
            )
            val hnsVm = setupViewModel(coordinator, hnsProfile, hnsSha)
            assertFalse(hnsVm.isVanillaTouchBattleSupported())
            assertTrue(hnsVm.selectVanillaMove(0) is TouchBattleOutcome.Refused)
            assertTrue(hnsVm.openVanillaBag() is TouchBattleOutcome.Refused)
            assertTrue(hnsVm.runFromVanillaBattle() is TouchBattleOutcome.Refused)
            assertTrue(coordinator.recordedPresses.isEmpty())

            val unverifiedVm = setupViewModel(
                coordinator,
                vanillaFireRedProfile(),
                fireRedRev0Sha,
                matchMethod = ProfileMatchMethod.FILENAME_KEYWORD
            )
            assertFalse(unverifiedVm.isVanillaTouchBattleSupported())
            assertTrue(unverifiedVm.selectVanillaMove(0) is TouchBattleOutcome.Refused)
            assertTrue(coordinator.recordedPresses.isEmpty())
        } finally {
            ControllerInputRouter.reset()
            ControllerInputRouter.coordinatorProvider = prevProvider
            coordinator.cleanup()
        }
    }

    @Test
    fun shippedVanillaProfilesNeverInvokeBattleJniAndFailClosed() = runBlocking {
        val prevProvider = ControllerInputRouter.coordinatorProvider
        val coordinator = SyntheticBattleCoordinator()
        ControllerInputRouter.coordinatorProvider = { coordinator }
        ControllerInputRouter.reset()
        try {
            val profilesDir = File(repositoryRoot(), "app/src/main/assets/profiles")
            val shippedFireRed = ProfileLoader.parseProfile(File(profilesDir, "vanilla_firered.json").readText())
            val shippedEmerald = ProfileLoader.parseProfile(File(profilesDir, "vanilla_emerald.json").readText())
            assertTrue(shippedFireRed.battleStateReadVerified)
            assertFalse(shippedFireRed.battleUiVerified)
            assertTrue(shippedEmerald.battleStateReadVerified)
            assertTrue(shippedEmerald.battleUiVerified)
            assertFalse(shippedFireRed.interactiveControlsVerified)
            assertFalse(shippedEmerald.interactiveControlsVerified)

            for ((profile, sha) in listOf(shippedFireRed to fireRedRev0Sha, shippedEmerald to emeraldSha)) {
                coordinator.readBattleUiStateCalls = 0
                coordinator.battlePresenceCalls = 0
                coordinator.readPartyCalls = 0
                coordinator.recordedPresses.clear()

                val vm = setupViewModel(coordinator, profile, sha)
                vm.vanillaWildBattleProvider = { _, _ -> true }

                assertFalse("${profile.id} must not report vanilla touch supported", vm.isVanillaTouchBattleSupported())
                assertFalse("${profile.id} must not report vanilla touch active", vm.isVanillaTouchBattleActive())

                val ctx = vm.buildVanillaBattleControlContext()
                assertFalse(ctx.exactRuntimeVerified)
                assertEquals(BattleUiState.UNKNOWN, ctx.uiState)
                assertEquals(null, ctx.playerBattlerCount)
                assertTrue(ctx.moveSlotOccupied.isEmpty())
                assertEquals("readBattleUiState must NEVER be called", 0, coordinator.readBattleUiStateCalls)
                assertEquals("readBattlePresence must NEVER be called", 0, coordinator.battlePresenceCalls)
                assertEquals("readPartyFromCore must NEVER be called", 0, coordinator.readPartyCalls)

                assertTrue(vm.selectVanillaMove(0) is TouchBattleOutcome.Refused)
                assertTrue(vm.openVanillaBag() is TouchBattleOutcome.Refused)
                assertTrue(vm.runFromVanillaBattle() is TouchBattleOutcome.Refused)
                assertTrue(vm.switchVanillaPokemon(202L) is TouchBattleOutcome.Refused)
                assertEquals(0, coordinator.readBattleUiStateCalls)
                assertTrue(coordinator.recordedPresses.isEmpty())
            }
        } finally {
            ControllerInputRouter.reset()
            ControllerInputRouter.coordinatorProvider = prevProvider
            coordinator.cleanup()
        }
    }

    @Test
    fun atomicContextReadsPostRewindMovesBeforePollingCatchesUp() = runBlocking {
        val prevProvider = ControllerInputRouter.coordinatorProvider
        val coordinator = SyntheticBattleCoordinator()
        ControllerInputRouter.coordinatorProvider = { coordinator }
        ControllerInputRouter.reset()
        val frameDriver = launch {
            while (isActive) {
                coordinator.stepFrame()
                kotlinx.coroutines.delay(1L)
            }
        }
        try {
            // Cached VM party has 4 moves (slots 0..3 occupied).
            val vm = setupViewModel(
                coordinator = coordinator,
                profile = vanillaEmeraldProfile(),
                sha256 = emeraldSha,
                moves = intArrayOf(33, 55, 53, 89)
            )
            assertEquals(listOf(true, true, true, true), vm.buildVanillaBattleControlContext().moveSlotOccupied)

            // Same-ROM rewind changes core live battler to a 2-move mon BEFORE polling runs.
            assertTrue(coordinator.loadState("post_rewind.state"))
            coordinator.liveParty = arrayOf(
                testMon(pid = 303L, moves = intArrayOf(33, 55, 0, 0)),
                testMon(pid = 404L, moves = intArrayOf(10, 0, 0, 0))
            )
            coordinator.liveActiveSlot = 0

            // Cached UI flow still holds stale 4-move mon, but atomic transaction must see live 2-move mon.
            assertTrue(vm.playerParty.value[0].moves.all { it > 0 })
            val atomicCtx = vm.buildVanillaBattleControlContext()
            assertEquals(listOf(true, true, false, false), atomicCtx.moveSlotOccupied)
            assertEquals(listOf(303L, 404L), atomicCtx.partyPids)

            // Empty post-rewind slot 2 and slot 3 must be refused with zero button presses.
            assertTrue(vm.selectVanillaMove(2) is TouchBattleOutcome.Refused)
            assertTrue(vm.selectVanillaMove(3) is TouchBattleOutcome.Refused)
            assertTrue(coordinator.recordedPresses.isEmpty())

            // Occupied post-rewind slot 1 succeeds.
            assertEquals(TouchBattleOutcome.Accepted, withTimeout(2_000L) { vm.selectVanillaMove(1) })
            assertEquals(1, coordinator.selectedMove)

            // Unavailable live party / invalid active slot fails closed without falling back to stale cache.
            coordinator.uiState = BattleUiState.COMMAND_MENU
            coordinator.recordedPresses.clear()
            coordinator.liveActiveSlot = -1
            val invalidSlotCtx = vm.buildVanillaBattleControlContext()
            assertEquals(BattleUiState.UNKNOWN, invalidSlotCtx.uiState)
            assertTrue(invalidSlotCtx.moveSlotOccupied.isEmpty())
            assertTrue(vm.selectVanillaMove(0) is TouchBattleOutcome.Refused)
            assertTrue(coordinator.recordedPresses.isEmpty())
        } finally {
            frameDriver.cancel()
            coordinator.emulationRunning = false
            ControllerInputRouter.reset()
            ControllerInputRouter.coordinatorProvider = prevProvider
            coordinator.cleanup()
        }
    }

    @Test
    fun vanillaRunFeedbackDistinguishesUnknownFromNotObservedOnSameGeneration() = runBlocking {
        val prevProvider = ControllerInputRouter.coordinatorProvider
        val coordinator = SyntheticBattleCoordinator()
        ControllerInputRouter.coordinatorProvider = { coordinator }
        ControllerInputRouter.reset()
        val frameDriver = launch {
            while (isActive) {
                coordinator.stepFrame()
                kotlinx.coroutines.delay(1L)
            }
        }
        try {
            val vm = setupViewModel(coordinator, vanillaEmeraldProfile(), emeraldSha)
            vm.vanillaWildBattleProvider = { _, _ -> true }

            // Direct tri-state preservation in buildVanillaBattleControlContext()
            val expectedGen = coordinator.stateGeneration
            coordinator.battlePresenceCodeOverride = 1
            val observedCtx = vm.buildVanillaBattleControlContext()
            assertEquals(BattlePresence.OBSERVED, observedCtx.battlePresence)
            assertTrue(observedCtx.inBattle)
            assertEquals(expectedGen, observedCtx.stateGeneration)

            coordinator.battlePresenceCodeOverride = 2
            val unknownCtx = vm.buildVanillaBattleControlContext()
            assertEquals(BattlePresence.UNKNOWN, unknownCtx.battlePresence)
            assertFalse(unknownCtx.inBattle)
            assertEquals(expectedGen, unknownCtx.stateGeneration)

            coordinator.battlePresenceCodeOverride = 0
            val notObservedCtx = vm.buildVanillaBattleControlContext()
            assertEquals(BattlePresence.NOT_OBSERVED, notObservedCtx.battlePresence)
            assertFalse(notObservedCtx.inBattle)
            assertEquals(expectedGen, notObservedCtx.stateGeneration)

            // 1. Run ends in unreadable presence (UNKNOWN) -> must NEVER report "Ran from battle".
            assertEquals(
                "Run input sent — battle state unconfirmed",
                CompanionViewModel.formatVanillaRunFeedback(expectedGen, unknownCtx)
            )

            // End-to-end Run where presence becomes UNKNOWN right as battle exits.
            // Use a deterministic post-exit override inside readBattlePresence once inBattle turns false.
            val exitCoord = object : SyntheticBattleCoordinator() {
                init {
                    uiState = BattleUiState.COMMAND_MENU
                    runDismissRemaining = 2
                }
                override fun readBattlePresence(gameId: Int): Int {
                    val code = super.readBattlePresence(gameId)
                    return if (!inBattle) 2 else code // UNKNOWN as soon as battle exits
                }
            }
            val exitDriver = launch {
                while (isActive) {
                    exitCoord.stepFrame()
                    kotlinx.coroutines.delay(1L)
                }
            }
            try {
                ControllerInputRouter.coordinatorProvider = { exitCoord }
                val exitSetupVm = setupViewModel(exitCoord, vanillaEmeraldProfile(), emeraldSha)
                exitSetupVm.vanillaWildBattleProvider = { _, _ -> true }
                val (unknownOutcome, unknownMsg) = withTimeout(2_000L) { exitSetupVm.executeVanillaRun() }
                assertEquals(TouchBattleOutcome.Accepted, unknownOutcome)
                assertEquals("Run input sent — battle state unconfirmed", unknownMsg)
            } finally {
                exitDriver.cancel()
                exitCoord.emulationRunning = false
                exitCoord.cleanup()
                ControllerInputRouter.coordinatorProvider = { coordinator }
            }

            // 2. NOT_OBSERVED on a DIFFERENT stateGeneration must NOT report "Ran from battle".
            assertEquals(
                "Run input sent — battle state unconfirmed",
                CompanionViewModel.formatVanillaRunFeedback(expectedGen - 1L, notObservedCtx)
            )

            // 3. OBSERVED still in battle on same generation -> "Sent Run input".
            assertEquals(
                "Sent Run input",
                CompanionViewModel.formatVanillaRunFeedback(expectedGen, observedCtx)
            )

            // 4. End-to-end Run ending in NOT_OBSERVED on the SAME stateGeneration -> "Ran from battle".
            coordinator.battlePresenceCodeOverride = null
            coordinator.inBattle = true
            coordinator.uiState = BattleUiState.COMMAND_MENU
            coordinator.runDismissRemaining = 2
            val (notObservedOutcome, notObservedMsg) = withTimeout(2_000L) { vm.executeVanillaRun() }
            assertEquals(TouchBattleOutcome.Accepted, notObservedOutcome)
            assertEquals("Ran from battle", notObservedMsg)
        } finally {
            frameDriver.cancel()
            coordinator.emulationRunning = false
            ControllerInputRouter.reset()
            ControllerInputRouter.coordinatorProvider = prevProvider
            coordinator.cleanup()
        }
    }
}
