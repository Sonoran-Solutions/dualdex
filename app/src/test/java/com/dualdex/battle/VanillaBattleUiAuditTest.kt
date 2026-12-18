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
    fun shippedVanillaProfilesKeepBattleStateUiAndCursorFlagsClosed() {
        val emerald = loadBundledProfile("vanilla_emerald.json")
        val firered = loadBundledProfile("vanilla_firered.json")

        for (profile in listOf(emerald, firered)) {
            assertTrue("${profile.id} must remain verified", profile.isVerified)
            assertTrue("${profile.id} must remain memoryLayoutVerified", profile.memoryLayoutVerified)
            assertFalse("${profile.id} must keep battleStateReadVerified=false", profile.battleStateReadVerified)
            assertFalse("${profile.id} must keep battleUiVerified=false", profile.battleUiVerified)
            assertFalse("${profile.id} must keep interactiveControlsVerified=false", profile.interactiveControlsVerified)
            assertFalse("${profile.id} must keep commandCursorVerified=false", profile.commandCursorVerified)
            assertFalse("${profile.id} must keep moveCursorVerified=false", profile.moveCursorVerified)
            assertFalse("${profile.id} must keep partyCursorVerified=false", profile.partyCursorVerified)
            assertFalse("${profile.id} must keep moveSelectionVerified=false", profile.moveSelectionVerified)
            assertFalse("${profile.id} must keep partySwitchVerified=false", profile.partySwitchVerified)
            assertFalse("${profile.id} must keep partyActionMenuVerified=false", profile.partyActionMenuVerified)

            for (sha in profile.sha256Hashes) {
                val trust = RuntimeRomTrust.from(RomCompatibility.verified(profile, sha), sha)
                assertTrue("${profile.id} ($sha) allows party/location live reads", trust.mayReadLiveMemory)
                assertFalse("${profile.id} ($sha) must keep battle-state reads closed", trust.mayReadBattleState)
                assertFalse("${profile.id} ($sha) must keep interactive controls closed",
                    BattleInteractionPolicy.isInteractiveVerified(profile, trust))

                val evaluated = BattleInteractionPolicy.evaluate(
                    profile = profile,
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
        }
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
