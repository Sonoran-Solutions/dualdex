package com.dualdex.battle

import com.dualdex.emulator.ControllerInputRouter
import com.dualdex.emulator.InputManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex

/**
 * Snapshot of verified vanilla Gen III single-battle state required by
 * [VanillaTouchBattleController] to authorize and drive bottom-screen touch macros.
 */
data class VanillaBattleControlContext(
    val exactRuntimeVerified: Boolean,
    val userEnabled: Boolean,
    val inBattle: Boolean,
    val isWildBattle: Boolean,
    val playerBattlerCount: Int?,
    val uiState: BattleUiState,
    val activePartySlot: Int,
    val partyPids: List<Long>,
    val partyAliveMask: List<Boolean>,
    val partyMenuCursorSlot: Int?,
    val moveSlotOccupied: List<Boolean> = emptyList()
)

/**
 * Outcome of a touch-battle macro request.
 */
sealed class TouchBattleOutcome {
    object Accepted : TouchBattleOutcome()
    data class Refused(val reason: String) : TouchBattleOutcome()
    data class Aborted(val reason: String) : TouchBattleOutcome()
}

/**
 * Deterministic, coroutine-safe touch battle controller for vanilla Gen III
 * (FireRed / Emerald) single battles.
 *
 * Uses normalize-then-walk (`UP`, `LEFT` to origin before stepping) for 2x2
 * action/move grids so action and move selection never rely on fragile cursor
 * reads, and uses a closed-loop PID-matched walk for the battle party menu.
 */
class VanillaTouchBattleController(
    private val dispatcher: BattleInputDispatcher,
    private val pressMs: Long = DEFAULT_PRESS_MS,
    private val delayMs: Long = DEFAULT_DELAY_MS,
    private val pollDelayMs: Long = DEFAULT_POLL_DELAY_MS,
    private val settleFrames: Int = DEFAULT_SETTLE_FRAMES
) {
    private val actionMutex = Mutex()

    init {
        require(pressMs >= 0L) { "pressMs must be non-negative" }
        require(delayMs >= 0L) { "delayMs must be non-negative" }
        require(pollDelayMs >= 0L) { "pollDelayMs must be non-negative" }
        require(settleFrames >= 0) { "settleFrames must be non-negative" }
    }

    companion object {
        const val DEFAULT_PRESS_MS = 45L
        const val DEFAULT_DELAY_MS = 45L
        const val DEFAULT_POLL_DELAY_MS = 30L
        const val DEFAULT_SETTLE_FRAMES = 1
        const val MAX_MOVE_MENU_POLL_STEPS = 10
        const val MAX_PARTY_WALK_STEPS = 8
        const val MAX_PARTY_MENU_POLL_STEPS = 10
        const val MAX_PARTY_STALL_PRESSES = 2
        const val MAX_RUN_DISMISS_PRESSES = 6
        private const val MAX_PARTY_SLOT_INDEX = 6
    }

    private class MacroAbortException(val outcome: TouchBattleOutcome.Aborted) : RuntimeException()

    /**
     * Selects move [moveIndex] (`0..3`) from either [BattleUiState.COMMAND_MENU]
     * or [BattleUiState.MOVE_MENU].
     */
    suspend fun selectMove(
        moveIndex: Int,
        contextProvider: () -> VanillaBattleControlContext
    ): TouchBattleOutcome = runExclusiveAction { expectedGen ->
        val ctx = contextProvider()
        checkPreflight(ctx)?.let { return@runExclusiveAction it }

        if (moveIndex !in 0..3) {
            return@runExclusiveAction TouchBattleOutcome.Refused("Move index $moveIndex out of bounds (0..3)")
        }
        if (ctx.moveSlotOccupied.getOrNull(moveIndex) != true) {
            return@runExclusiveAction TouchBattleOutcome.Refused("Move slot $moveIndex is empty or unavailable")
        }
        if (ctx.uiState != BattleUiState.COMMAND_MENU && ctx.uiState != BattleUiState.MOVE_MENU) {
            return@runExclusiveAction TouchBattleOutcome.Refused(
                "Battle UI state ${ctx.uiState} is not ready for move selection"
            )
        }

        runAutomation(expectedGen) {
            if (ctx.uiState == BattleUiState.COMMAND_MENU) {
                normalizeGrid(expectedGen)
                press(InputManager.BTN_A, expectedGen)
                waitForMoveMenu(expectedGen, contextProvider)
            }
            normalizeGrid(expectedGen)
            if ((moveIndex and 1) != 0) press(InputManager.BTN_RIGHT, expectedGen)
            if ((moveIndex and 2) != 0) press(InputManager.BTN_DOWN, expectedGen)
            press(InputManager.BTN_A, expectedGen)
            TouchBattleOutcome.Accepted
        }
    }

    /**
     * Opens the BAG menu from [BattleUiState.COMMAND_MENU].
     */
    suspend fun openBag(
        contextProvider: () -> VanillaBattleControlContext
    ): TouchBattleOutcome = runExclusiveAction { expectedGen ->
        val ctx = contextProvider()
        checkPreflight(ctx)?.let { return@runExclusiveAction it }

        if (ctx.uiState != BattleUiState.COMMAND_MENU) {
            return@runExclusiveAction TouchBattleOutcome.Refused(
                "Bag can only be opened from Command Menu (current: ${ctx.uiState})"
            )
        }

        runAutomation(expectedGen) {
            normalizeGrid(expectedGen)
            press(InputManager.BTN_RIGHT, expectedGen)
            press(InputManager.BTN_A, expectedGen)
            TouchBattleOutcome.Accepted
        }
    }

    /**
     * Selects RUN from [BattleUiState.COMMAND_MENU] in a wild battle and dismisses
     * the escape message with up to [MAX_RUN_DISMISS_PRESSES] `B` presses.
     */
    suspend fun runFromBattle(
        contextProvider: () -> VanillaBattleControlContext
    ): TouchBattleOutcome = runExclusiveAction { expectedGen ->
        val ctx = contextProvider()
        checkPreflight(ctx)?.let { return@runExclusiveAction it }

        if (ctx.uiState != BattleUiState.COMMAND_MENU) {
            return@runExclusiveAction TouchBattleOutcome.Refused(
                "Run can only be selected from Command Menu (current: ${ctx.uiState})"
            )
        }
        if (!ctx.isWildBattle) {
            return@runExclusiveAction TouchBattleOutcome.Refused("Cannot run from a trainer battle")
        }

        runAutomation(expectedGen) {
            normalizeGrid(expectedGen)
            press(InputManager.BTN_RIGHT, expectedGen)
            press(InputManager.BTN_DOWN, expectedGen)
            press(InputManager.BTN_A, expectedGen)

            for (attempt in 0 until MAX_RUN_DISMISS_PRESSES) {
                ensureAuthorized(expectedGen)
                val live = contextProvider()
                if (!live.inBattle || live.uiState == BattleUiState.COMMAND_MENU) {
                    break
                }
                press(InputManager.BTN_B, expectedGen)
            }
            TouchBattleOutcome.Accepted
        }
    }

    /**
     * Switches to the party member identified by [targetPid] from either
     * [BattleUiState.COMMAND_MENU] or [BattleUiState.PARTY_MENU] using a
     * closed-loop cursor walk matched by PID.
     */
    suspend fun switchToPokemon(
        targetPid: Long,
        contextProvider: () -> VanillaBattleControlContext
    ): TouchBattleOutcome = runExclusiveAction { expectedGen ->
        val ctx = contextProvider()
        checkPreflight(ctx)?.let { return@runExclusiveAction it }

        if (targetPid == 0L) {
            return@runExclusiveAction TouchBattleOutcome.Refused("Target Pokémon PID is invalid")
        }
        if (ctx.uiState != BattleUiState.COMMAND_MENU && ctx.uiState != BattleUiState.PARTY_MENU) {
            return@runExclusiveAction TouchBattleOutcome.Refused(
                "Cannot switch Pokémon from UI state ${ctx.uiState}"
            )
        }
        val initialIdx = ctx.partyPids.indexOf(targetPid)
        if (initialIdx < 0) {
            return@runExclusiveAction TouchBattleOutcome.Refused("Target Pokémon not found in party")
        }
        if (ctx.uiState == BattleUiState.COMMAND_MENU && initialIdx == ctx.activePartySlot) {
            return@runExclusiveAction TouchBattleOutcome.Refused("Cannot switch to already-active Pokémon")
        }
        if (ctx.partyAliveMask.getOrNull(initialIdx) != true) {
            return@runExclusiveAction TouchBattleOutcome.Refused("Target Pokémon is fainted")
        }

        runAutomation(expectedGen) {
            if (ctx.uiState == BattleUiState.COMMAND_MENU) {
                normalizeGrid(expectedGen)
                press(InputManager.BTN_DOWN, expectedGen)
                press(InputManager.BTN_A, expectedGen)
                waitForPartyMenu(expectedGen, contextProvider)
            }

            walkPartyMenuToPid(targetPid, expectedGen, contextProvider)

            press(InputManager.BTN_A, expectedGen) // Open party action submenu
            press(InputManager.BTN_A, expectedGen) // Confirm SHIFT
            TouchBattleOutcome.Accepted
        }
    }

    private suspend fun runExclusiveAction(
        block: suspend (expectedGen: Long) -> TouchBattleOutcome
    ): TouchBattleOutcome {
        if (!actionMutex.tryLock()) {
            return TouchBattleOutcome.Refused("Touch battle action already in progress")
        }
        return try {
            val expectedGen = dispatcher.stateGeneration
            block(expectedGen)
        } finally {
            actionMutex.unlock()
        }
    }

    private suspend fun runAutomation(
        expectedGen: Long,
        block: suspend () -> TouchBattleOutcome
    ): TouchBattleOutcome {
        return try {
            dispatcher.withExclusiveAutomation {
                ensureAuthorized(expectedGen)
                block()
            }
        } catch (abort: MacroAbortException) {
            abort.outcome
        } catch (_: ControllerInputRouter.PhysicalButtonHeld) {
            TouchBattleOutcome.Aborted("Physical button held")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            TouchBattleOutcome.Aborted(e.message ?: "Touch battle macro failed")
        }
    }

    private fun checkPreflight(ctx: VanillaBattleControlContext): TouchBattleOutcome.Refused? = when {
        !dispatcher.isInteractiveAllowed ->
            TouchBattleOutcome.Refused("Blocked by RetroAchievements Hardcore mode")
        !ctx.exactRuntimeVerified ->
            TouchBattleOutcome.Refused("ROM/profile is not exact-verified")
        !ctx.userEnabled ->
            TouchBattleOutcome.Refused("Touch battle controls disabled in Settings")
        !ctx.inBattle ->
            TouchBattleOutcome.Refused("No active battle")
        ctx.playerBattlerCount != 1 ->
            TouchBattleOutcome.Refused("Singles battle required (doubles disabled)")
        else -> null
    }

    private fun abort(reason: String): Nothing =
        throw MacroAbortException(TouchBattleOutcome.Aborted(reason))

    private fun ensureAuthorized(expectedGen: Long) {
        if (!dispatcher.isInteractiveAllowed) {
            abort("Interactive battle controls disabled")
        }
        if (dispatcher.stateGeneration != expectedGen) {
            abort("Core state generation changed mid-sequence")
        }
    }

    private suspend fun press(buttonMask: Int, expectedGen: Long) {
        ensureAuthorized(expectedGen)
        val accepted = dispatcher.sendFrameButton(buttonMask, settleFrames)
        if (!accepted || dispatcher.stateGeneration != expectedGen) {
            abort("Frame-acknowledged input dispatch failed or core stalled")
        }
        ensureAuthorized(expectedGen)
    }

    private suspend fun normalizeGrid(expectedGen: Long) {
        press(InputManager.BTN_UP, expectedGen)
        press(InputManager.BTN_LEFT, expectedGen)
    }

    private suspend fun waitForMoveMenu(
        expectedGen: Long,
        contextProvider: () -> VanillaBattleControlContext
    ) {
        for (step in 0 until MAX_MOVE_MENU_POLL_STEPS) {
            ensureAuthorized(expectedGen)
            val polled = contextProvider()
            if (!polled.inBattle) {
                abort("Battle ended before move menu opened")
            }
            if (polled.uiState == BattleUiState.MOVE_MENU) {
                return
            }
            if (step + 1 < MAX_MOVE_MENU_POLL_STEPS) {
                if (!dispatcher.waitFrames(1)) {
                    abort("Core stalled waiting for move menu")
                }
                if (pollDelayMs > 0L) delay(pollDelayMs)
            }
        }
        abort("Timed out waiting for move menu")
    }

    private suspend fun waitForPartyMenu(
        expectedGen: Long,
        contextProvider: () -> VanillaBattleControlContext
    ) {
        for (step in 0 until MAX_PARTY_MENU_POLL_STEPS) {
            ensureAuthorized(expectedGen)
            val polled = contextProvider()
            if (!polled.inBattle) {
                abort("Battle ended before party menu opened")
            }
            if (polled.uiState == BattleUiState.PARTY_MENU) {
                return
            }
            if (step + 1 < MAX_PARTY_MENU_POLL_STEPS) {
                if (!dispatcher.waitFrames(1)) {
                    abort("Core stalled waiting for party menu")
                }
                if (pollDelayMs > 0L) delay(pollDelayMs)
            }
        }
        abort("Timed out waiting for party menu")
    }

    private suspend fun walkPartyMenuToPid(
        targetPid: Long,
        expectedGen: Long,
        contextProvider: () -> VanillaBattleControlContext
    ) {
        var consecutiveStalls = 0
        var steps = 0

        while (true) {
            ensureAuthorized(expectedGen)
            val curCtx = contextProvider()
            if (!curCtx.inBattle || curCtx.uiState != BattleUiState.PARTY_MENU) {
                abort("Party menu closed unexpectedly during switch")
            }
            val targetSlot = curCtx.partyPids.indexOf(targetPid)
            if (targetSlot < 0) {
                abort("Target Pokémon not found in party")
            }
            if (curCtx.partyAliveMask.getOrNull(targetSlot) != true) {
                abort("Target Pokémon is fainted")
            }
            val cursorSlot = curCtx.partyMenuCursorSlot
                ?: abort("Party menu cursor slot unavailable")
            if (cursorSlot !in 0..MAX_PARTY_SLOT_INDEX) {
                abort("Party menu cursor slot out of range: $cursorSlot")
            }

            if (cursorSlot == targetSlot && curCtx.partyPids.getOrNull(targetSlot) == targetPid) {
                return
            }
            if (steps >= MAX_PARTY_WALK_STEPS) {
                abort("Exceeded max party walk steps ($MAX_PARTY_WALK_STEPS)")
            }

            val button = if (cursorSlot < targetSlot) InputManager.BTN_DOWN else InputManager.BTN_UP
            press(button, expectedGen)
            steps++

            ensureAuthorized(expectedGen)
            val afterCtx = contextProvider()
            if (!afterCtx.inBattle || afterCtx.uiState != BattleUiState.PARTY_MENU) {
                abort("Party menu closed unexpectedly during switch")
            }
            val afterCursor = afterCtx.partyMenuCursorSlot
                ?: abort("Party menu cursor slot became unavailable")
            if (afterCursor !in 0..MAX_PARTY_SLOT_INDEX) {
                abort("Party menu cursor slot out of range: $afterCursor")
            }

            if (afterCursor == cursorSlot) {
                consecutiveStalls++
                if (consecutiveStalls >= MAX_PARTY_STALL_PRESSES) {
                    abort("Party menu cursor stalled for $consecutiveStalls consecutive presses")
                }
            } else {
                consecutiveStalls = 0
            }
        }
    }
}
