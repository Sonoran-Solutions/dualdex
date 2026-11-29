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
    val moveSlotOccupied: List<Boolean> = emptyList(),
    val partyMenuCursorSupported: Boolean = true,
    val battlePresence: BattlePresence = if (inBattle) BattlePresence.OBSERVED else BattlePresence.UNKNOWN,
    val stateGeneration: Long = 0L
)

/**
 * Pure per-action eligibility flags derived from a [VanillaBattleControlContext] so UI controls
 * reflect the exact enablement and accessibility rules enforced by [VanillaTouchBattleController].
 */
data class BattleTouchActionAvailability(
    val context: VanillaBattleControlContext,
    val canOpenBag: Boolean,
    val canRun: Boolean,
    val canSwitch: Boolean,
    private val moveSelectableMask: List<Boolean>
) {
    fun canSelectMove(index: Int): Boolean = moveSelectableMask.getOrNull(index) == true

    companion object {
        fun from(ctx: VanillaBattleControlContext): BattleTouchActionAvailability {
            val baseEligible = ctx.exactRuntimeVerified &&
                ctx.userEnabled &&
                ctx.inBattle &&
                ctx.playerBattlerCount == 1
            val moveMenuReady = baseEligible &&
                (ctx.uiState == BattleUiState.COMMAND_MENU || ctx.uiState == BattleUiState.MOVE_MENU)
            val moves = (0 until 4).map { idx ->
                moveMenuReady && ctx.moveSlotOccupied.getOrNull(idx) == true
            }
            val canOpenBag = baseEligible && ctx.uiState == BattleUiState.COMMAND_MENU
            val canRun = baseEligible && ctx.isWildBattle && ctx.uiState == BattleUiState.COMMAND_MENU
            val canSwitch = baseEligible &&
                ctx.partyMenuCursorSupported &&
                (ctx.uiState == BattleUiState.COMMAND_MENU || ctx.uiState == BattleUiState.PARTY_MENU)
            return BattleTouchActionAvailability(
                context = ctx,
                canOpenBag = canOpenBag,
                canRun = canRun,
                canSwitch = canSwitch,
                moveSelectableMask = moves
            )
        }
    }
}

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
        private val COMMAND_ONLY = setOf(BattleUiState.COMMAND_MENU)
        private val MOVE_ONLY = setOf(BattleUiState.MOVE_MENU)
        private val PARTY_ONLY = setOf(BattleUiState.PARTY_MENU)
        private val RUN_DISMISS_STATES = setOf(
            BattleUiState.ANIMATION_OR_TEXT,
            BattleUiState.TURN_RUNNING,
            BattleUiState.SELECTION_MESSAGE
        )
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

        runAutomation(expectedGen, contextProvider) {
            if (ctx.uiState == BattleUiState.COMMAND_MENU) {
                normalizeGrid(expectedGen, contextProvider, COMMAND_ONLY)
                press(InputManager.BTN_A, expectedGen, contextProvider, COMMAND_ONLY)
                waitForMoveMenu(expectedGen, contextProvider)
            }
            normalizeGrid(expectedGen, contextProvider, MOVE_ONLY)
            if ((moveIndex and 1) != 0) press(InputManager.BTN_RIGHT, expectedGen, contextProvider, MOVE_ONLY)
            if ((moveIndex and 2) != 0) press(InputManager.BTN_DOWN, expectedGen, contextProvider, MOVE_ONLY)
            press(InputManager.BTN_A, expectedGen, contextProvider, MOVE_ONLY) { live ->
                if (live.moveSlotOccupied.getOrNull(moveIndex) != true) {
                    abort("Move slot $moveIndex is empty or unavailable")
                }
            }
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

        runAutomation(expectedGen, contextProvider) {
            normalizeGrid(expectedGen, contextProvider, COMMAND_ONLY)
            press(InputManager.BTN_RIGHT, expectedGen, contextProvider, COMMAND_ONLY)
            press(InputManager.BTN_A, expectedGen, contextProvider, COMMAND_ONLY)
            TouchBattleOutcome.Accepted
        }
    }

    /**
     * Selects RUN from [BattleUiState.COMMAND_MENU] in a wild battle and dismisses
     * the escape message with up to [MAX_RUN_DISMISS_PRESSES] `B` presses.
     */
    suspend fun runFromBattle(
        contextProvider: () -> VanillaBattleControlContext
    ): TouchBattleOutcome = runFromBattleWithGeneration(contextProvider).first

    internal suspend fun runFromBattleWithGeneration(
        contextProvider: () -> VanillaBattleControlContext
    ): Pair<TouchBattleOutcome, Long> {
        var capturedGen = 0L
        val outcome = runExclusiveAction { expectedGen ->
            capturedGen = expectedGen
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

            runAutomation(expectedGen, contextProvider) {
                val requireWild: (VanillaBattleControlContext) -> Unit = { live ->
                    if (!live.isWildBattle) abort("Cannot run from a trainer battle")
                }
                normalizeGrid(expectedGen, contextProvider, COMMAND_ONLY, requireWild)
                press(InputManager.BTN_RIGHT, expectedGen, contextProvider, COMMAND_ONLY, requireWild)
                press(InputManager.BTN_DOWN, expectedGen, contextProvider, COMMAND_ONLY, requireWild)
                press(InputManager.BTN_A, expectedGen, contextProvider, COMMAND_ONLY, requireWild)

                for (attempt in 0 until MAX_RUN_DISMISS_PRESSES) {
                    ensureCoreAuthorized(expectedGen)
                    val live = contextProvider()
                    ensureContextPolicyAuthorized(live)
                    if (!live.inBattle || live.uiState == BattleUiState.COMMAND_MENU) {
                        break
                    }
                    if (live.playerBattlerCount != 1) {
                        abort("Singles battle required (doubles disabled)")
                    }
                    if (live.uiState !in RUN_DISMISS_STATES) {
                        abort("Unexpected battle UI state during run dismissal: ${live.uiState}")
                    }
                    press(
                        InputManager.BTN_B,
                        expectedGen,
                        contextProvider,
                        expectedStates = RUN_DISMISS_STATES,
                        extraCheck = requireWild
                    )
                }
                TouchBattleOutcome.Accepted
            }
        }
        return outcome to capturedGen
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

        if (!ctx.partyMenuCursorSupported) {
            return@runExclusiveAction TouchBattleOutcome.Refused("Party menu cursor reading is not supported")
        }
        if (targetPid == 0L) {
            return@runExclusiveAction TouchBattleOutcome.Refused("Target Pokémon PID is invalid")
        }
        if (ctx.uiState != BattleUiState.COMMAND_MENU && ctx.uiState != BattleUiState.PARTY_MENU) {
            return@runExclusiveAction TouchBattleOutcome.Refused(
                "Cannot switch Pokémon from UI state ${ctx.uiState}"
            )
        }
        if (ctx.uiState == BattleUiState.PARTY_MENU && ctx.partyMenuCursorSlot == null) {
            return@runExclusiveAction TouchBattleOutcome.Refused("Party menu cursor slot unavailable")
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

        runAutomation(expectedGen, contextProvider) {
            val requirePartyCursorSupport: (VanillaBattleControlContext) -> Unit = { live ->
                if (!live.partyMenuCursorSupported) {
                    abort("Party menu cursor reading is not supported")
                }
            }
            if (ctx.uiState == BattleUiState.COMMAND_MENU) {
                normalizeGrid(expectedGen, contextProvider, COMMAND_ONLY, requirePartyCursorSupport)
                press(InputManager.BTN_DOWN, expectedGen, contextProvider, COMMAND_ONLY, requirePartyCursorSupport)
                press(InputManager.BTN_A, expectedGen, contextProvider, COMMAND_ONLY, requirePartyCursorSupport)
                waitForPartyMenu(expectedGen, contextProvider)
            }

            val targetSlot = walkPartyMenuToPid(targetPid, expectedGen, contextProvider)
            val verifySwitchTarget: (VanillaBattleControlContext) -> Unit = { live ->
                requirePartyCursorSupport(live)
                val slot = live.partyPids.indexOf(targetPid)
                if (slot < 0 || slot != targetSlot) {
                    abort("Target Pokémon slot changed before confirmation")
                }
                if (live.partyAliveMask.getOrNull(slot) != true) {
                    abort("Target Pokémon is fainted")
                }
                if (live.partyMenuCursorSlot != slot) {
                    abort("Party menu cursor moved off target slot")
                }
            }

            press(InputManager.BTN_A, expectedGen, contextProvider, PARTY_ONLY, verifySwitchTarget) // Open party action submenu
            press(InputManager.BTN_A, expectedGen, contextProvider, PARTY_ONLY, verifySwitchTarget) // Confirm SHIFT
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
        contextProvider: () -> VanillaBattleControlContext,
        block: suspend () -> TouchBattleOutcome
    ): TouchBattleOutcome {
        return try {
            dispatcher.withExclusiveAutomation {
                ensureAuthorized(expectedGen, contextProvider)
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

    private fun ensureCoreAuthorized(expectedGen: Long) {
        if (!dispatcher.isInteractiveAllowed) {
            abort("Interactive battle controls disabled")
        }
        if (dispatcher.stateGeneration != expectedGen) {
            abort("Core state generation changed mid-sequence")
        }
    }

    private fun ensureContextPolicyAuthorized(live: VanillaBattleControlContext) {
        if (!live.exactRuntimeVerified) {
            abort("ROM/profile verification lost mid-sequence")
        }
        if (!live.userEnabled) {
            abort("Touch battle controls disabled mid-sequence")
        }
    }

    private fun ensureAuthorized(
        expectedGen: Long,
        contextProvider: () -> VanillaBattleControlContext,
        expectedStates: Set<BattleUiState>? = null,
        extraCheck: ((VanillaBattleControlContext) -> Unit)? = null
    ): VanillaBattleControlContext {
        ensureCoreAuthorized(expectedGen)
        val live = contextProvider()
        ensureContextPolicyAuthorized(live)
        if (!live.inBattle) {
            abort("Battle ended mid-sequence")
        }
        if (live.playerBattlerCount != 1) {
            abort("Singles battle required (doubles disabled)")
        }
        if (expectedStates != null && live.uiState !in expectedStates) {
            abort("Battle UI state ${live.uiState} unexpected during touch action")
        }
        extraCheck?.invoke(live)
        return live
    }

    private fun isAuthorizedForWrite(
        expectedGen: Long,
        contextProvider: () -> VanillaBattleControlContext,
        expectedStates: Set<BattleUiState>? = null,
        extraCheck: ((VanillaBattleControlContext) -> Unit)? = null
    ): Boolean {
        if (!dispatcher.isInteractiveAllowed || dispatcher.stateGeneration != expectedGen) {
            return false
        }
        val live = contextProvider()
        if (!live.exactRuntimeVerified ||
            !live.userEnabled ||
            !live.inBattle ||
            live.playerBattlerCount != 1
        ) {
            return false
        }
        if (expectedStates != null && live.uiState !in expectedStates) {
            return false
        }
        if (extraCheck != null) {
            try {
                extraCheck(live)
            } catch (_: MacroAbortException) {
                return false
            }
        }
        return true
    }

    private suspend fun press(
        buttonMask: Int,
        expectedGen: Long,
        contextProvider: () -> VanillaBattleControlContext,
        expectedStates: Set<BattleUiState>? = null,
        extraCheck: ((VanillaBattleControlContext) -> Unit)? = null
    ) {
        ensureAuthorized(expectedGen, contextProvider, expectedStates, extraCheck)
        val accepted = dispatcher.sendFrameButton(buttonMask, settleFrames) {
            isAuthorizedForWrite(expectedGen, contextProvider, expectedStates, extraCheck)
        }
        if (!accepted || dispatcher.stateGeneration != expectedGen) {
            ensureAuthorized(expectedGen, contextProvider, expectedStates, extraCheck)
            abort("Frame-acknowledged input dispatch failed or core stalled")
        }
        ensureCoreAuthorized(expectedGen)
    }

    private suspend fun normalizeGrid(
        expectedGen: Long,
        contextProvider: () -> VanillaBattleControlContext,
        expectedStates: Set<BattleUiState>,
        extraCheck: ((VanillaBattleControlContext) -> Unit)? = null
    ) {
        press(InputManager.BTN_UP, expectedGen, contextProvider, expectedStates, extraCheck)
        press(InputManager.BTN_LEFT, expectedGen, contextProvider, expectedStates, extraCheck)
    }

    private suspend fun waitForMoveMenu(
        expectedGen: Long,
        contextProvider: () -> VanillaBattleControlContext
    ) {
        for (step in 0 until MAX_MOVE_MENU_POLL_STEPS) {
            val polled = ensureAuthorized(expectedGen, contextProvider)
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
            val polled = ensureAuthorized(expectedGen, contextProvider) { live ->
                if (!live.partyMenuCursorSupported) {
                    abort("Party menu cursor reading is not supported")
                }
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
    ): Int {
        var consecutiveStalls = 0
        var steps = 0

        while (true) {
            val curCtx = ensureAuthorized(expectedGen, contextProvider, PARTY_ONLY)
            if (!curCtx.partyMenuCursorSupported) {
                abort("Party menu cursor reading is not supported")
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
                return targetSlot
            }
            if (steps >= MAX_PARTY_WALK_STEPS) {
                abort("Exceeded max party walk steps ($MAX_PARTY_WALK_STEPS)")
            }

            val button = if (cursorSlot < targetSlot) InputManager.BTN_DOWN else InputManager.BTN_UP
            press(button, expectedGen, contextProvider, PARTY_ONLY)
            steps++

            val afterCtx = ensureAuthorized(expectedGen, contextProvider, PARTY_ONLY)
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
