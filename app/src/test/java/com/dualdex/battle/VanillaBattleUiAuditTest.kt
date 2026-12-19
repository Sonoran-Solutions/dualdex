package com.dualdex.battle

import com.dualdex.emulator.InputManager
import com.dualdex.romhack.ProfileLoader
import com.dualdex.romhack.RomCompatibility
import com.dualdex.romhack.RuntimeRomTrust
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Audit tests locking down the fail-closed Vanilla Emerald / FireRed battle-state
 * and battle-UI posture and exercising [BattleTouchActionAvailability] /
 * [VanillaTouchBattleController] boundary guards.
 */
class VanillaBattleUiAuditTest {

    private fun repositoryRoot(): File =
        generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
            .firstOrNull {
                File(it, "app/src/main/assets/profiles").isDirectory &&
                    File(it, "native/include/pokemon_reader.h").isFile
            }
            ?: throw AssertionError("Unable to locate DualDex repository root")

    private fun loadBundledProfile(fileName: String) =
        ProfileLoader.parseProfile(
            File(repositoryRoot(), "app/src/main/assets/profiles/$fileName").readText()
        )

    @Test
    fun shippedVanillaProfilesEnforceVerifiedReadAndInteractiveBoundaries() {
        val emerald = loadBundledProfile("vanilla_emerald.json")
        val firered = loadBundledProfile("vanilla_firered.json")

        assertTrue("vanilla_emerald verified", emerald.isVerified && emerald.memoryLayoutVerified)
        assertTrue("vanilla_emerald battleStateReadVerified", emerald.battleStateReadVerified)
        assertTrue("vanilla_emerald battleUiVerified", emerald.battleUiVerified)
        assertTrue("vanilla_emerald commandCursorVerified", emerald.commandCursorVerified)
        assertTrue("vanilla_emerald moveCursorVerified", emerald.moveCursorVerified)
        assertFalse("vanilla_emerald keeps interactiveControlsVerified=false", emerald.interactiveControlsVerified)
        assertFalse("vanilla_emerald keeps moveSelectionVerified=false", emerald.moveSelectionVerified)
        assertFalse("vanilla_emerald keeps partyCursorVerified=false", emerald.partyCursorVerified)
        assertFalse("vanilla_emerald keeps partySwitchVerified=false", emerald.partySwitchVerified)
        assertFalse("vanilla_emerald keeps partyActionMenuVerified=false", emerald.partyActionMenuVerified)

        assertTrue("vanilla_firered verified", firered.isVerified && firered.memoryLayoutVerified)
        assertTrue("vanilla_firered battleStateReadVerified", firered.battleStateReadVerified)
        assertFalse("vanilla_firered keeps battleUiVerified=false", firered.battleUiVerified)
        assertFalse("vanilla_firered keeps interactiveControlsVerified=false", firered.interactiveControlsVerified)
        assertFalse("vanilla_firered keeps commandCursorVerified=false", firered.commandCursorVerified)
        assertFalse("vanilla_firered keeps moveCursorVerified=false", firered.moveCursorVerified)
        assertFalse("vanilla_firered keeps partyCursorVerified=false", firered.partyCursorVerified)
        assertFalse("vanilla_firered keeps moveSelectionVerified=false", firered.moveSelectionVerified)
        assertFalse("vanilla_firered keeps partySwitchVerified=false", firered.partySwitchVerified)
        assertFalse("vanilla_firered keeps partyActionMenuVerified=false", firered.partyActionMenuVerified)

        for (sha in firered.sha256Hashes) {
            val trust = RuntimeRomTrust.from(RomCompatibility.verified(firered, sha), sha)
            assertTrue("vanilla_firered ($sha) allows party/location live reads", trust.mayReadLiveMemory)
            assertTrue("vanilla_firered ($sha) allows battle-state reads", trust.mayReadBattleState)
            assertFalse("vanilla_firered ($sha) keeps interactive controls closed",
                BattleInteractionPolicy.isInteractiveVerified(firered, trust))

            val evaluated = BattleInteractionPolicy.evaluate(
                profile = firered,
                runtimeTrust = trust,
                userEnabled = true,
                inBattle = true,
                uiState = BattleUiState.COMMAND_MENU,
                selectedActionIndex = 0,
                selectedMoveIndex = 0,
                selectedPartySlot = 0,
                battlerIndex = 0,
                playerBattlerCount = 1
            )
            assertFalse(evaluated.capabilities.readBattleState)
            assertFalse(evaluated.capabilities.selectMove)
            assertFalse(evaluated.capabilities.switchPokemon)
            assertFalse(evaluated.isInputAccepted)
            assertEquals(DataConfidence.UNAVAILABLE, evaluated.stateConfidence)
            assertEquals(
                "Read-only: verified battle UI readers are unavailable.",
                evaluated.readOnlyReason
            )
        }

        for (fileName in listOf(
            "vanilla_emerald.json",
            "vanilla_leafgreen.json",
            "vanilla_ruby.json",
            "vanilla_sapphire.json",
            "emerald_legacy.json",
            "emerald_kaizo.json"
        )) {
            val profile = loadBundledProfile(fileName)
            assertTrue("$fileName verified", profile.isVerified && profile.memoryLayoutVerified)
            assertTrue("$fileName battleStateReadVerified", profile.battleStateReadVerified)
            assertTrue("$fileName battleUiVerified", profile.battleUiVerified)
            assertTrue("$fileName commandCursorVerified", profile.commandCursorVerified)
            assertTrue("$fileName moveCursorVerified", profile.moveCursorVerified)
            assertFalse("$fileName keeps interactiveControlsVerified=false", profile.interactiveControlsVerified)
            assertFalse("$fileName keeps moveSelectionVerified=false", profile.moveSelectionVerified)
            assertFalse("$fileName keeps partyCursorVerified=false", profile.partyCursorVerified)
            assertFalse("$fileName keeps partySwitchVerified=false", profile.partySwitchVerified)
            assertFalse("$fileName keeps partyActionMenuVerified=false", profile.partyActionMenuVerified)

            for (sha in profile.sha256Hashes) {
                val trust = RuntimeRomTrust.from(RomCompatibility.verified(profile, sha), sha)
                assertTrue("$fileName ($sha) allows party/location live reads", trust.mayReadLiveMemory)
                assertTrue("$fileName ($sha) allows battle-state reads", trust.mayReadBattleState)
                assertFalse("$fileName ($sha) keeps interactive controls closed without moveSelectionVerified",
                    BattleInteractionPolicy.isInteractiveVerified(profile, trust))

                val evaluated = BattleInteractionPolicy.evaluate(
                    profile = profile,
                    runtimeTrust = trust,
                    userEnabled = true,
                    inBattle = true,
                    uiState = BattleUiState.COMMAND_MENU,
                    selectedActionIndex = 2,
                    selectedMoveIndex = 1,
                    selectedPartySlot = 0,
                    battlerIndex = 0,
                    playerBattlerCount = 1
                )
                assertTrue(evaluated.capabilities.readBattleState)
                assertTrue(evaluated.capabilities.readCommandCursor)
                assertTrue(evaluated.capabilities.readMoveCursor)
                assertFalse(evaluated.capabilities.readPartyCursor)
                assertFalse(evaluated.capabilities.selectMove)
                assertFalse(evaluated.capabilities.switchPokemon)
                assertFalse(evaluated.isInputAccepted)
                assertEquals(DataConfidence.VERIFIED, evaluated.stateConfidence)
            }
        }

        val cmdSnap = BattleUiSnapshot.fromNativePacked(
            1 or (1 shl 4) or (3 shl 8) or (2 shl 12) or (1 shl 16)
        )
        assertEquals(BattleUiState.COMMAND_MENU, cmdSnap.state)
        assertEquals(0, cmdSnap.battlerIndex)
        assertEquals(2, cmdSnap.selectedActionIndex)
        assertEquals(1, cmdSnap.selectedMoveIndex)
        assertEquals(1, cmdSnap.playerBattlerCount)
    }

    @Test
    fun actionAvailabilityDisablesSwitchWhenPartyCursorUnsupported() {
        val ctx = VanillaBattleControlContext(
            exactRuntimeVerified = true,
            userEnabled = true,
            inBattle = true,
            isWildBattle = true,
            playerBattlerCount = 1,
            uiState = BattleUiState.COMMAND_MENU,
            activePartySlot = 0,
            partyPids = listOf(101L, 102L),
            partyAliveMask = listOf(true, true),
            partyMenuCursorSlot = null,
            moveSlotOccupied = listOf(true, false, true, false),
            partyMenuCursorSupported = false
        )

        val availability = BattleTouchActionAvailability.from(ctx)
        assertTrue(availability.canSelectMove(0))
        assertFalse(availability.canSelectMove(1))
        assertTrue(availability.canSelectMove(2))
        assertFalse(availability.canSelectMove(3))
        assertTrue(availability.canOpenBag)
        assertTrue(availability.canRun)
        assertFalse(availability.canSwitch)
    }

    @Test
    fun actionAvailabilityAndControllerRefuseDoublesAndTrainerRun() = runBlocking {
        val recorded = mutableListOf<Int>()
        val controller = VanillaTouchBattleController(
            dispatcher = object : BattleInputDispatcher {
                override suspend fun <T> withExclusiveAutomation(block: suspend () -> T): T = block()
                override suspend fun sendButton(buttonMask: Int, durationMs: Long, delayMs: Long): Boolean {
                    recorded += buttonMask
                    return true
                }
            },
            pressMs = 0L,
            delayMs = 0L,
            pollDelayMs = 0L
        )

        val doublesCtx = VanillaBattleControlContext(
            exactRuntimeVerified = true,
            userEnabled = true,
            inBattle = true,
            isWildBattle = true,
            playerBattlerCount = 2,
            uiState = BattleUiState.COMMAND_MENU,
            activePartySlot = 0,
            partyPids = listOf(101L, 102L),
            partyAliveMask = listOf(true, true),
            partyMenuCursorSlot = 0,
            moveSlotOccupied = listOf(true, true, true, true),
            partyMenuCursorSupported = true
        )
        val doublesAvail = BattleTouchActionAvailability.from(doublesCtx)
        assertFalse(doublesAvail.canSelectMove(0))
        assertFalse(doublesAvail.canOpenBag)
        assertFalse(doublesAvail.canRun)
        assertFalse(doublesAvail.canSwitch)

        assertTrue(controller.selectMove(0) { doublesCtx } is TouchBattleOutcome.Refused)
        assertTrue(controller.openBag { doublesCtx } is TouchBattleOutcome.Refused)
        assertTrue(controller.runFromBattle { doublesCtx } is TouchBattleOutcome.Refused)
        assertTrue(controller.switchToPokemon(102L) { doublesCtx } is TouchBattleOutcome.Refused)

        val trainerSinglesCtx = doublesCtx.copy(playerBattlerCount = 1, isWildBattle = false)
        val trainerAvail = BattleTouchActionAvailability.from(trainerSinglesCtx)
        assertFalse(trainerAvail.canRun)
        assertTrue(trainerAvail.canOpenBag)
        assertTrue(controller.runFromBattle { trainerSinglesCtx } is TouchBattleOutcome.Refused)

        assertTrue("Refused actions must never emit button presses", recorded.isEmpty())
        assertFalse(InputManager.BTN_A in recorded)
    }
}
