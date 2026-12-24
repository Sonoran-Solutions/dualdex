package com.dualdex.battle

import android.util.Log
import com.dualdex.emulator.ControllerInputRouter
import com.dualdex.emulator.InputManager
import com.dualdex.emulator.LibretroCoreCoordinator
import com.dualdex.pokemon.ParsedPokemon
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.CancellationException

/**
 * Interface for dispatching emulated controller button presses.
 * Decoupled to enable 100% deterministic testing without an Android device or emulator.
 */
fun interface BattleInputDispatcher {
    val stateGeneration: Long get() = 0L
    val isInteractiveAllowed: Boolean get() = true
    suspend fun sendButton(buttonMask: Int, durationMs: Long, delayMs: Long): Boolean
    suspend fun sendAuthorizedButton(
        buttonMask: Int,
        durationMs: Long,
        delayMs: Long,
        expectedGeneration: Long
    ): Boolean = sendButton(buttonMask, durationMs, delayMs)
    suspend fun sendAuthorizedButton(
        buttonMask: Int,
        durationMs: Long,
        delayMs: Long,
        expectedGeneration: Long,
        authorizeWrite: (() -> Boolean)?
    ): Boolean = sendAuthorizedButton(buttonMask, durationMs, delayMs, expectedGeneration)
    suspend fun sendFrameButton(buttonMask: Int, settleFrames: Int): Boolean = false
    suspend fun sendFrameButton(
        buttonMask: Int,
        settleFrames: Int,
        authorizeWrite: (() -> Boolean)?
    ): Boolean = sendFrameButton(buttonMask, settleFrames)
    suspend fun waitFrames(frames: Int): Boolean = false
    /** Lock-timeout retries of the most recent input session, for acceptance evidence (#175). */
    val writeStats: EdgeWriteStats? get() = null
    suspend fun <T> withExclusiveAutomation(block: suspend () -> T): T =
        ControllerInputRouter.withExclusiveAutomation(block = block)
}

/** Write attempts beyond the first, per edge kind; exhausted = every attempt timed out. Zero writes count as release. */
class EdgeWriteStats {
    var pressRetries = 0
    var releaseRetries = 0
    var pressExhausted = 0
    var releaseExhausted = 0

    override fun toString() = "pressRetries=$pressRetries releaseRetries=$releaseRetries " +
        "pressExhausted=$pressExhausted releaseExhausted=$releaseExhausted"
}

/**
 * Production dispatcher that writes button masks through ControllerInputRouter.
 * Move macros suppress physical edges until the session ends and held buttons are released.
 */
class DefaultBattleInputDispatcher(
    private val coordinator: () -> LibretroCoreCoordinator = { LibretroCoreCoordinator.defaultInstance }
) : BattleInputDispatcher {
    override val stateGeneration: Long get() = coordinator().stateGeneration
    override val isInteractiveAllowed: Boolean
        get() = coordinator().let {
            it.raHardcorePolicy.mayUseInteractiveBattleControls && it.interactiveBattleControlsAllowed
        }
    // Accessed only by the macro owning the router's automation mutex.
    private var inputSession: Pair<LibretroCoreCoordinator, Long>? = null
    private var sessionStats: EdgeWriteStats? = null
    override val writeStats: EdgeWriteStats? get() = sessionStats

    private class InputAuthorizationRejected : RuntimeException()

    private companion object {
        const val WRITE_ATTEMPTS = 3
        // No button is held until the press write succeeds: allow about one 1x frame per attempt.
        const val PRESS_WRITE_TIMEOUT_MS = 17L // Three attempts: at most 51 ms of lock waits.
        // Zero also initializes the session; keep release waits short to avoid stretching a held edge.
        const val RELEASE_WRITE_TIMEOUT_MS = 2L // Three attempts: at most 6 ms, then unlocked zero.
    }

    override suspend fun sendButton(buttonMask: Int, durationMs: Long, delayMs: Long): Boolean {
        return sendAuthorizedButton(buttonMask, durationMs, delayMs, coordinator().stateGeneration)
    }

    override suspend fun sendAuthorizedButton(
        buttonMask: Int,
        durationMs: Long,
        delayMs: Long,
        expectedGeneration: Long
    ): Boolean = sendAuthorizedButton(buttonMask, durationMs, delayMs, expectedGeneration, null)

    override suspend fun sendAuthorizedButton(
        buttonMask: Int,
        durationMs: Long,
        delayMs: Long,
        expectedGeneration: Long,
        authorizeWrite: (() -> Boolean)?
    ): Boolean {
        val core = coordinator()
        if (!core.raHardcorePolicy.mayUseInteractiveBattleControls ||
            !core.interactiveBattleControlsAllowed ||
            core.stateGeneration != expectedGeneration) {
            return false
        }
        var pressStage = true
        return try {
            ControllerInputRouter.sendAuthorizedAutomatedButton(
                buttonMask = buttonMask,
                durationMs = durationMs,
                delayMs = delayMs,
                expectedGeneration = expectedGeneration,
                coordinator = core,
                authorizeWrite = authorizeWrite
            ) { _, automatedMask ->
                if (pressStage) {
                    pressStage = false
                    if (automatedMask != 0) {
                        if (!writeAuthorizedCombinedMask(core, automatedMask, expectedGeneration, authorizeWrite)) {
                            throw InputAuthorizationRejected()
                        }
                    } else {
                        writeReleaseMask(core)
                    }
                } else {
                    // Always permit button release so keys never stick if Hardcore engages mid-press.
                    // automatedMask is 0 here; writeLiveMaskFor preserves the latest held physical input.
                    writeReleaseMask(core)
                }
            }
        } catch (_: InputAuthorizationRejected) {
            false
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    private fun writeAuthorizedCombinedMask(
        core: LibretroCoreCoordinator,
        automatedMask: Int,
        generation: Long,
        authorizeWrite: (() -> Boolean)? = null
    ): Boolean {
        repeat(WRITE_ATTEMPTS) { attempt ->
            try {
                return core.executeExclusive(PRESS_WRITE_TIMEOUT_MS) {
                    if (coordinator() !== core) false
                    else core.setRoutedCombinedInputLocked(automatedMask, generation, authorizeWrite)
                }
            } catch (e: LibretroCoreCoordinator.LockTimeoutException) {
                val last = attempt + 1 == WRITE_ATTEMPTS
                sessionStats?.apply {
                    if (last) pressExhausted++ else pressRetries++
                }
                if (last) throw e
            }
        }
        return false
    }

    private fun writeReleaseMask(core: LibretroCoreCoordinator) {
        try {
            repeat(WRITE_ATTEMPTS) { attempt ->
                try {
                    core.executeExclusive(RELEASE_WRITE_TIMEOUT_MS) {
                        ControllerInputRouter.writeLiveMaskFor(core)
                    }
                    return
                } catch (e: LibretroCoreCoordinator.LockTimeoutException) {
                    val last = attempt + 1 == WRITE_ATTEMPTS
                    sessionStats?.apply {
                        if (last) releaseExhausted++ else releaseRetries++
                    }
                    if (last) throw e
                }
            }
        } catch (_: Exception) {
            // A stalled core must never retain an automated press; writeLiveMaskFor has zero automated bits.
            ControllerInputRouter.writeLiveMaskFor(core)
        }
    }

    override suspend fun waitFrames(frames: Int): Boolean {
        require(frames >= 0)
        val core = inputSession?.first ?: coordinator()
        if (!core.emulationRunning || coordinator() !== core ||
            !core.raHardcorePolicy.mayUseInteractiveBattleControls) return false
        val generation = inputSession?.second ?: core.stateGeneration
        if (core.stateGeneration != generation) return false
        val target = core.completedFrames + frames
        return withTimeoutOrNull(2000L) {
            core.frameCompletions.first {
                it >= target || !core.emulationRunning || coordinator() !== core ||
                    core.stateGeneration != generation ||
                    !core.raHardcorePolicy.mayUseInteractiveBattleControls
            }
            core.emulationRunning && coordinator() === core &&
                core.stateGeneration == generation &&
                core.raHardcorePolicy.mayUseInteractiveBattleControls &&
                core.completedFrames >= target
        } ?: false
    }

    private fun writeMask(
        core: LibretroCoreCoordinator,
        mask: Int,
        generation: Long,
        authorizeWrite: (() -> Boolean)? = null
    ) {
        val timeoutMs = if (mask == 0) RELEASE_WRITE_TIMEOUT_MS else PRESS_WRITE_TIMEOUT_MS
        try {
            repeat(WRITE_ATTEMPTS) { attempt ->
                try {
                    core.executeExclusive(timeoutMs) {
                        if (mask == 0) {
                            ControllerInputRouter.writeLiveMaskFor(core)
                        } else {
                            // Check under the same lock as load/switch/Hardcore: a queued press cannot cross a boundary.
                            check(coordinator() === core &&
                                core.setAuthorizedAutomatedInputLocked(mask, generation, authorizeWrite)) {
                                "Core state or Hardcore policy changed during automated input"
                            }
                        }
                    }
                    return
                } catch (e: LibretroCoreCoordinator.LockTimeoutException) {
                    val last = attempt + 1 == WRITE_ATTEMPTS
                    sessionStats?.apply {
                        when {
                            mask == 0 && last -> releaseExhausted++
                            mask == 0 -> releaseRetries++
                            last -> pressExhausted++
                            else -> pressRetries++
                        }
                    }
                    if (last) throw e
                }
            }
        } catch (e: Exception) {
            // A stalled core must not retain automation, even if its lock cannot be acquired,
            // while preserving any live physical press under leaf router lock.
            if (mask == 0) ControllerInputRouter.writeLiveMaskFor(core)
            throw e
        }
    }

    override suspend fun <T> withExclusiveAutomation(block: suspend () -> T): T {
        val core = coordinator()
        val generation = core.stateGeneration
        sessionStats = EdgeWriteStats()
        return ControllerInputRouter.withExclusiveAutomation({ writeMask(core, it, generation) }) {
            inputSession = core to generation
            try { block() } finally { inputSession = null }
        }
    }

    override suspend fun sendFrameButton(buttonMask: Int, settleFrames: Int): Boolean =
        sendFrameButton(buttonMask, settleFrames, null)

    override suspend fun sendFrameButton(
        buttonMask: Int,
        settleFrames: Int,
        authorizeWrite: (() -> Boolean)?
    ): Boolean {
        val (core, generation) = inputSession ?: coordinator().let { it to it.stateGeneration }
        return try {
            ControllerInputRouter.sendAutomatedFrameButton(buttonMask, settleFrames, ::waitFrames) { mask ->
                // Router state is unlocked before waiting for a boundary between retro_run calls.
                writeMask(core, mask, generation, authorizeWrite)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }
}

/**
 * Rich result types for transactional battle input operations.
 */
sealed class BattleInputResult {
    data object Success : BattleInputResult()
    data class UnsupportedProfile(val reason: String) : BattleInputResult()
    data class UnknownUiState(val state: BattleUiState) : BattleInputResult()
    data class CursorUnavailable(val requiredCursor: String) : BattleInputResult()
    data class UnexpectedTransition(val expected: BattleUiState, val actual: BattleUiState) : BattleInputResult()
    data class IllegalTarget(val reason: String) : BattleInputResult()
    data object Busy : BattleInputResult()
    data object Paused : BattleInputResult()
    data object TargetSelectionRequired : BattleInputResult()
    data object MoveRefused : BattleInputResult()
    data object ConfirmNotRegistered : BattleInputResult()
    data class Timeout(val message: String) : BattleInputResult()
    data class Cancelled(val reason: String) : BattleInputResult()

    val isSuccess: Boolean get() = this is Success
}

/**
 * Controller-driven adapter for Enhanced Battle Console interactive actions.
 * Translates UI taps on moves and party members into standard emulated button sequences (D-pad, A, B).
 *
 * Enforces strict fail-closed safety:
 * - Unknown state => read-only / rejected
 * - Unverified profile => read-only / rejected
 * - Cursor null or unobserved => rejected (never defaults to 0)
 * - Transitions must be validated before confirming actions
 * - Physical state is recorded but suppressed during the move transaction
 */
class BattleInputAdapter(
    private val dispatcher: BattleInputDispatcher = DefaultBattleInputDispatcher(),
    private val isPaused: () -> Boolean = { !LibretroCoreCoordinator.defaultInstance.emulationRunning },
    private val frameReader: () -> Long = { LibretroCoreCoordinator.defaultInstance.completedFrames },
    private val macroDispatcher: CoroutineDispatcher = Dispatchers.Default,
    /** True while Transform has replaced the active battler's moves with ones that were not read. */
    private val areMovesUnread: () -> Boolean = { false },
    private val stateReader: (() -> BattleUiSnapshot?)? = null
) {
    private val actionMutex = Mutex()

    companion object {
        const val BTN_PRESS_DURATION_MS = 50L
        const val BTN_INTER_DELAY_MS = 60L
        const val MENU_TRANSITION_DELAY_MS = 100L
        const val TRANSITION_POLL_INTERVAL_MS = 25L
        const val TRANSITION_TIMEOUT_MS = 500L
        const val DIRECTION_SETTLE_FRAMES = 20
        const val WATCHDOG_FRAMES = 1200L
        const val OBSERVATION_FRAMES = 120
        const val READ_ATTEMPTS = 3
        const val CONFIRM_REGISTRATION_FRAMES = 6L
        const val LOG_TAG = "DualDex_MoveSelect"
        const val MOVES_UNREAD = "Selection unavailable: the moves copied by Transform were not read"
    }

    /**
     * One evidence line per tap (#175): presses as `BUTTON@startFrame-endFrame` and every change of
     * observed state after an A press as `STATE@frame`, all relative to the macro's first frame.
     */
    private class MoveMacroTrace(private val frames: () -> Long) {
        private val start = frames()
        private val timeline = StringBuilder()
        private var lastState: BattleUiState? = null
        private var pressStart = 0L

        private fun add(label: String) {
            if (timeline.isNotEmpty()) timeline.append(' ')
            timeline.append(label)
        }
        fun frame() = frames() - start
        fun pressStarted() { pressStart = frame() }
        fun pressed(button: Int) {
            val name = when (button) {
                InputManager.BTN_A -> "A"
                InputManager.BTN_LEFT -> "LEFT"
                InputManager.BTN_RIGHT -> "RIGHT"
                InputManager.BTN_UP -> "UP"
                InputManager.BTN_DOWN -> "DOWN"
                else -> "0x" + button.toString(16)
            }
            add("$name@$pressStart-${frame()}")
            lastState = null
        }
        fun observed(state: BattleUiState) {
            if (state != lastState) add("${state.name}@${frame()}")
            lastState = state
        }
        fun summary(slot: Int, ui: BattleUiSnapshot, result: BattleInputResult, writes: EdgeWriteStats?) =
            "slot=$slot start=${ui.state} actionCursor=${ui.selectedActionIndex} moveCursor=${ui.selectedMoveIndex} " +
                "battler=${ui.battlerIndex} players=${ui.playerBattlerCount} result=$result frames=${frame()} " +
                "timeline=[$timeline] ${writes ?: "writes=none"}"
    }

    suspend fun executeSelectMove(slot: Int, currentUi: BattleUiSnapshot): BattleInputResult {
        val generation = dispatcher.stateGeneration
        val trace = MoveMacroTrace(frameReader)
        // A second tap is rejected, never queued against a snapshot from the previous turn.
        if (!actionMutex.tryLock()) {
            Log.i(LOG_TAG, trace.summary(slot, currentUi, BattleInputResult.Busy, null))
            return BattleInputResult.Busy
        }
        try {
            val stats = dispatcher.writeStats
            return withContext(macroDispatcher) {
                withTimeoutOrNull(20_000L) {
                    try {
                        executeSelectMoveInternal(slot, currentUi, generation, trace)
                    } catch (abort: MoveMacroAbort) {
                        abort.result
                    } catch (_: ControllerInputRouter.PhysicalButtonHeld) {
                        BattleInputResult.Cancelled("Physical button held")
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        BattleInputResult.Timeout("Core input session unavailable")
                    }
                } ?: BattleInputResult.Timeout("Move-selection watchdog expired")
            }.also { result ->
                // A session that never started keeps the previous session's object: report none.
                val writes = dispatcher.writeStats?.takeIf { it !== stats }
                Log.i(LOG_TAG, trace.summary(slot, currentUi, result, writes))
            }
        } finally {
            actionMutex.unlock()
        }
    }

    private class MoveMacroAbort(val result: BattleInputResult) : RuntimeException()

    private suspend fun executeSelectMoveInternal(
        slot: Int, currentUi: BattleUiSnapshot, generation: Long, trace: MoveMacroTrace
    ): BattleInputResult {
        if (slot !in 0..3) return BattleInputResult.IllegalTarget("Move slot $slot out of bounds (0..3)")
        val movesUnread = BattleInputResult.Cancelled(MOVES_UNREAD)
        if (areMovesUnread()) return movesUnread
        if (currentUi.state == BattleUiState.ANIMATION_OR_TEXT) return BattleInputResult.Busy
        if (!currentUi.capabilities.selectMove) return BattleInputResult.UnsupportedProfile("Move selection is not verified")
        if (currentUi.state != BattleUiState.COMMAND_MENU && currentUi.state != BattleUiState.MOVE_MENU) {
            return BattleInputResult.UnknownUiState(currentUi.state)
        }
        fun cursor(ui: BattleUiSnapshot) = when (ui.state) {
            BattleUiState.COMMAND_MENU -> ui.selectedActionIndex
            BattleUiState.MOVE_MENU -> ui.selectedMoveIndex
            else -> null
        }
        if (cursor(currentUi) !in 0..3) return BattleInputResult.CursorUnavailable("Battle menu cursor is unknown")
        if (!currentUi.inputSafe) return BattleInputResult.UnknownUiState(currentUi.state)
        if (currentUi.playerBattlerCount != 1) return BattleInputResult.UnsupportedProfile("Move selection requires singles")
        if (currentUi.battlerIndex !in 0..3) return BattleInputResult.CursorUnavailable("Player battler is unknown")
        if (!dispatcher.isInteractiveAllowed) return BattleInputResult.Cancelled("Interactive battle controls disabled")
        if (isPaused()) return BattleInputResult.Paused
        val reader = stateReader ?: return BattleInputResult.CursorUnavailable("Direct core reader is unavailable")
        val startFrame = frameReader()
        fun abort(result: BattleInputResult): Nothing = throw MoveMacroAbort(result)
        fun running() {
            if (!dispatcher.isInteractiveAllowed) abort(BattleInputResult.Cancelled("Interactive battle controls disabled"))
            if (dispatcher.stateGeneration != generation) abort(BattleInputResult.Cancelled("Core state changed"))
            if (isPaused()) abort(BattleInputResult.Paused)
            if (frameReader() - startFrame >= WATCHDOG_FRAMES) {
                abort(BattleInputResult.Timeout("Move-selection frame watchdog expired"))
            }
        }
        suspend fun waitFrame() {
            running()
            val advanced = dispatcher.waitFrames(1)
            running()
            if (!advanced) abort(BattleInputResult.Timeout("Core frames unavailable"))
        }
        suspend fun read(): BattleUiSnapshot {
            repeat(READ_ATTEMPTS) { attempt ->
                running()
                reader()?.let { running(); return it }
                if (attempt + 1 < READ_ATTEMPTS) waitFrame()
            }
            abort(BattleInputResult.Timeout("Core battle UI read unavailable after $READ_ATTEMPTS attempts"))
        }
        fun authority(ui: BattleUiSnapshot) {
            if (ui.battlerIndex != currentUi.battlerIndex || ui.playerBattlerCount != 1 ||
                !ui.capabilities.selectMove) {
                abort(BattleInputResult.UnsupportedProfile("Battle input authority changed"))
            }
        }
        /** Every read before the move confirm is sent: unread moves stop the macro right there. */
        suspend fun readBeforeConfirm(): BattleUiSnapshot {
            val ui = read()
            if (areMovesUnread()) abort(movesUnread)
            return ui
        }
        suspend fun menu(expected: BattleUiState): BattleUiSnapshot {
            val ui = readBeforeConfirm()
            if (ui.state != expected) abort(BattleInputResult.UnexpectedTransition(expected, ui.state))
            authority(ui)
            if (!ui.inputSafe) abort(BattleInputResult.UnsupportedProfile("Battle input authority changed"))
            if (cursor(ui) !in 0..3) abort(BattleInputResult.CursorUnavailable("Battle menu cursor is unknown"))
            return ui
        }
        var writeRefusedForUnreadMoves = false
        fun isSelectMoveWriteAuthorized(
            expectedState: BattleUiState,
            expectedCursor: Int? = null
        ): Boolean {
            if (isPaused() ||
                !dispatcher.isInteractiveAllowed ||
                dispatcher.stateGeneration != generation ||
                frameReader() - startFrame >= WATCHDOG_FRAMES
            ) {
                return false
            }
            val live = reader() ?: return false
            if (areMovesUnread()) {
                writeRefusedForUnreadMoves = true
                return false
            }
            return live.state == expectedState &&
                live.inputSafe &&
                live.battlerIndex == currentUi.battlerIndex &&
                live.playerBattlerCount == 1 &&
                live.capabilities.selectMove &&
                (expectedCursor == null || cursor(live) == expectedCursor)
        }
        suspend fun press(
            button: Int,
            expectedState: BattleUiState,
            expectedCursor: Int? = null
        ) {
            running()
            val settle = if (button == InputManager.BTN_A) 0 else DIRECTION_SETTLE_FRAMES
            trace.pressStarted()
            val sent = dispatcher.sendFrameButton(button, settle) {
                isSelectMoveWriteAuthorized(expectedState, expectedCursor)
            }
            trace.pressed(button)
            if (!sent) {
                if (writeRefusedForUnreadMoves) abort(movesUnread)
                running()
                val live = reader()
                if (areMovesUnread()) abort(movesUnread)
                if (live != null) {
                    if (live.state != expectedState) {
                        abort(BattleInputResult.UnexpectedTransition(expectedState, live.state))
                    }
                    authority(live)
                    if (!live.inputSafe) {
                        abort(BattleInputResult.UnsupportedProfile("Battle input authority changed"))
                    }
                    if (expectedCursor != null && cursor(live) != expectedCursor) {
                        abort(BattleInputResult.CursorUnavailable("Target cursor changed before confirmation"))
                    }
                }
                abort(BattleInputResult.Timeout("Core frames or input dispatch unavailable"))
            }
            running()
        }
        suspend fun walk(state: BattleUiState, target: Int) {
            var ui = menu(state)
            // Use each observed cursor: only change the column/row that differs.
            for (bit in listOf(1, 2)) {
                val from = cursor(ui)!!
                if (from and bit == target and bit) continue
                val button = if (bit == 1) {
                    if (target and bit == 0) InputManager.BTN_LEFT else InputManager.BTN_RIGHT
                } else {
                    if (target and bit == 0) InputManager.BTN_UP else InputManager.BTN_DOWN
                }
                val expected = (from and bit.inv()) or (target and bit)
                press(button, state, expectedCursor = from)
                ui = menu(state)
                if (cursor(ui) != expected) {
                    abort(BattleInputResult.CursorUnavailable("Directional press did not reach the expected cursor"))
                }
            }
            // This last direct read (initial or post-direction) is the sole authorization before A.
            if (cursor(ui) != target) abort(BattleInputResult.CursorUnavailable("Target cursor was not observed"))
        }

        return dispatcher.withExclusiveAutomation {
            if (currentUi.state == BattleUiState.COMMAND_MENU) {
                walk(BattleUiState.COMMAND_MENU, 0)
                press(InputManager.BTN_A, BattleUiState.COMMAND_MENU, expectedCursor = 0)
                var observed = readBeforeConfirm()
                trace.observed(observed.state)
                var frames = 0
                // A refused FIGHT (e.g. no usable moves) shows a message the player must dismiss.
                while (observed.state != BattleUiState.MOVE_MENU &&
                    observed.state != BattleUiState.SELECTION_MESSAGE && frames < OBSERVATION_FRAMES) {
                    waitFrame()
                    frames++
                    observed = readBeforeConfirm()
                    trace.observed(observed.state)
                }
                if (observed.state != BattleUiState.MOVE_MENU) {
                    abort(BattleInputResult.UnexpectedTransition(BattleUiState.MOVE_MENU, observed.state))
                }
            }
            walk(BattleUiState.MOVE_MENU, slot)
            press(InputManager.BTN_A, BattleUiState.MOVE_MENU, expectedCursor = slot)
            val confirmStartFrame = frameReader()
            var nonMenuObserved = false
            for (frames in 0..OBSERVATION_FRAMES) {
                val observed = read()
                trace.observed(observed.state)
                when (observed.state) {
                    BattleUiState.TURN_RUNNING -> {
                        authority(observed)
                        return@withExclusiveAutomation BattleInputResult.Success
                    }
                    BattleUiState.TARGET_SELECT -> {
                        authority(observed)
                        return@withExclusiveAutomation BattleInputResult.TargetSelectionRequired
                    }
                    // H&S waits for the player's A/B on refusal text; release input so they can dismiss it.
                    BattleUiState.SELECTION_MESSAGE -> {
                        authority(observed)
                        return@withExclusiveAutomation BattleInputResult.MoveRefused
                    }
                    BattleUiState.MOVE_MENU, BattleUiState.COMMAND_MENU -> {
                        authority(observed)
                        if (nonMenuObserved) return@withExclusiveAutomation BattleInputResult.MoveRefused
                        if (frameReader() - confirmStartFrame >= CONFIRM_REGISTRATION_FRAMES) {
                            return@withExclusiveAutomation BattleInputResult.ConfirmNotRegistered
                        }
                    }
                    BattleUiState.ANIMATION_OR_TEXT -> nonMenuObserved = true
                    else -> Unit // Unknown/unexpected state does not prove that A registered.
                }
                if (frames < OBSERVATION_FRAMES) waitFrame()
            }
            BattleInputResult.Timeout("Move acceptance was not observed")
        }
    }

    suspend fun selectMove(slot: Int, currentUi: BattleUiSnapshot): Boolean {
        return executeSelectMove(slot, currentUi).isSuccess
    }

    suspend fun executeSwitchPokemon(
        targetSlot: Int,
        currentUi: BattleUiSnapshot,
        party: List<ParsedPokemon>,
        activeSlot: Int = 0
    ): BattleInputResult {
        // Capture core state generation before waiting on actionMutex so a queued switch using
        // a pre-switch party/menu snapshot cannot drive a replacement ROM or restored state.
        val expectedGeneration = dispatcher.stateGeneration
        return actionMutex.withLock {
            try {
                executeSwitchPokemonInternal(targetSlot, currentUi, party, activeSlot, expectedGeneration)
            } catch (abort: MoveMacroAbort) {
                abort.result
            }
        }
    }

    private suspend fun executeSwitchPokemonInternal(
        targetSlot: Int,
        currentUi: BattleUiSnapshot,
        party: List<ParsedPokemon>,
        activeSlot: Int,
        generation: Long
    ): BattleInputResult {
        fun abort(result: BattleInputResult): Nothing = throw MoveMacroAbort(result)
        fun ensureAuthorized() {
            if (!dispatcher.isInteractiveAllowed) {
                abort(BattleInputResult.Cancelled("Interactive battle controls disabled"))
            }
            if (dispatcher.stateGeneration != generation) {
                abort(BattleInputResult.Cancelled("Core state changed"))
            }
        }
        ensureAuthorized()
        suspend fun sendStep(buttonMask: Int, durationMs: Long, delayMs: Long) {
            ensureAuthorized()
            val sent = dispatcher.sendAuthorizedButton(buttonMask, durationMs, delayMs, generation) {
                val sr = stateReader
                dispatcher.isInteractiveAllowed &&
                    dispatcher.stateGeneration == generation &&
                    (sr == null || sr.invoke()?.let { it.inputSafe && it.capabilities.switchPokemon } == true)
            }
            if (!sent) {
                ensureAuthorized()
                abort(BattleInputResult.Cancelled("Automated input rejected"))
            }
            ensureAuthorized()
        }

        if (targetSlot !in 0..5) {
            return BattleInputResult.IllegalTarget("Party slot $targetSlot out of bounds (0..5)")
        }

        if (targetSlot == activeSlot) {
            return BattleInputResult.IllegalTarget("Cannot switch to active Pokémon")
        }

        val targetMon = party.getOrNull(targetSlot)
        if (targetMon == null || targetMon.isEmpty || !targetMon.isValid || targetMon.currentHp <= 0) {
            return BattleInputResult.IllegalTarget("Target Pokémon is fainted or unavailable")
        }

        if (currentUi.state == BattleUiState.ANIMATION_OR_TEXT) {
            return BattleInputResult.Busy
        }

        if (!currentUi.capabilities.switchPokemon) {
            return BattleInputResult.UnsupportedProfile(
                "Party switching is not verified or supported for this ROM/profile"
            )
        }

        if (!currentUi.inputSafe) {
            return BattleInputResult.UnknownUiState(currentUi.state)
        }

        if (currentUi.state != BattleUiState.COMMAND_MENU && currentUi.state != BattleUiState.PARTY_MENU) {
            return BattleInputResult.UnknownUiState(currentUi.state)
        }

        ensureAuthorized()

        if (currentUi.state == BattleUiState.COMMAND_MENU) {
            val commandCursor = currentUi.selectedActionIndex
                ?: return BattleInputResult.CursorUnavailable("Command menu cursor is unknown")

            // Navigate to POKEMON (slot 2 in 2x2 grid: x=0, y=1)
            navigateToCommandSlot(fromSlot = commandCursor, toSlot = 2, sendStep = ::sendStep)

            // Open Party Screen with A
            sendStep(InputManager.BTN_A, BTN_PRESS_DURATION_MS, MENU_TRANSITION_DELAY_MS)

            val observedPartyCursor: Int = if (stateReader != null) {
                val transitionedUi = waitForUiState(BattleUiState.PARTY_MENU, TRANSITION_TIMEOUT_MS, ::ensureAuthorized)
                if (transitionedUi == null) {
                    ensureAuthorized()
                    val actual = stateReader.invoke()?.state ?: BattleUiState.UNKNOWN
                    return BattleInputResult.UnexpectedTransition(BattleUiState.PARTY_MENU, actual)
                }
                transitionedUi.selectedPartySlot
                    ?: return BattleInputResult.CursorUnavailable("Party cursor is unknown after transition")
            } else {
                currentUi.selectedPartySlot
                    ?: return BattleInputResult.CursorUnavailable("Party cursor is unknown")
            }

            navigateToPartySlot(fromSlot = observedPartyCursor, toSlot = targetSlot, sendStep = ::sendStep)

            // Press A to open action menu
            sendStep(InputManager.BTN_A, BTN_PRESS_DURATION_MS, BTN_INTER_DELAY_MS)

            // Press A to select SHIFT (top option)
            sendStep(InputManager.BTN_A, BTN_PRESS_DURATION_MS, BTN_INTER_DELAY_MS)
            return BattleInputResult.Success
        }

        if (currentUi.state == BattleUiState.PARTY_MENU) {
            val startSlot = currentUi.selectedPartySlot
                ?: return BattleInputResult.CursorUnavailable("Party cursor is unknown")

            navigateToPartySlot(fromSlot = startSlot, toSlot = targetSlot, sendStep = ::sendStep)

            // Press A to open action menu
            sendStep(InputManager.BTN_A, BTN_PRESS_DURATION_MS, BTN_INTER_DELAY_MS)

            // Press A to confirm SHIFT
            sendStep(InputManager.BTN_A, BTN_PRESS_DURATION_MS, BTN_INTER_DELAY_MS)
            return BattleInputResult.Success
        }

        return BattleInputResult.UnknownUiState(currentUi.state)
    }

    suspend fun switchPokemon(
        targetSlot: Int,
        currentUi: BattleUiSnapshot,
        party: List<ParsedPokemon>,
        activeSlot: Int = 0
    ): Boolean {
        return executeSwitchPokemon(targetSlot, currentUi, party, activeSlot).isSuccess
    }

    suspend fun cancel(): Boolean {
        val generation = dispatcher.stateGeneration
        return actionMutex.withLock {
            if (!dispatcher.isInteractiveAllowed || dispatcher.stateGeneration != generation) {
                return@withLock false
            }
            dispatcher.sendAuthorizedButton(
                InputManager.BTN_B, BTN_PRESS_DURATION_MS, BTN_INTER_DELAY_MS, generation
            ) {
                val sr = stateReader
                dispatcher.isInteractiveAllowed &&
                    dispatcher.stateGeneration == generation &&
                    (sr == null || sr.invoke()?.inputSafe == true)
            }
        }
    }

    private suspend fun waitForUiState(
        expected: BattleUiState,
        timeoutMs: Long,
        onPoll: () -> Unit = {}
    ): BattleUiSnapshot? {
        val reader = stateReader ?: return null
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            onPoll()
            val snapshot = reader.invoke()
            onPoll()
            if (snapshot?.state == expected) {
                return snapshot
            }
            delay(TRANSITION_POLL_INTERVAL_MS)
        }
        return null
    }

    private suspend fun navigateToCommandSlot(
        fromSlot: Int,
        toSlot: Int,
        sendStep: suspend (Int, Long, Long) -> Unit
    ) {
        if (fromSlot == toSlot) return
        val fromX = fromSlot % 2
        val fromY = fromSlot / 2
        val toX = toSlot % 2
        val toY = toSlot / 2

        if (toX > fromX) sendStep(InputManager.BTN_RIGHT, BTN_PRESS_DURATION_MS, BTN_INTER_DELAY_MS)
        else if (toX < fromX) sendStep(InputManager.BTN_LEFT, BTN_PRESS_DURATION_MS, BTN_INTER_DELAY_MS)

        if (toY > fromY) sendStep(InputManager.BTN_DOWN, BTN_PRESS_DURATION_MS, BTN_INTER_DELAY_MS)
        else if (toY < fromY) sendStep(InputManager.BTN_UP, BTN_PRESS_DURATION_MS, BTN_INTER_DELAY_MS)
    }

    private suspend fun navigateToPartySlot(
        fromSlot: Int,
        toSlot: Int,
        sendStep: suspend (Int, Long, Long) -> Unit
    ) {
        if (toSlot > fromSlot) {
            repeat(toSlot - fromSlot) {
                sendStep(InputManager.BTN_DOWN, BTN_PRESS_DURATION_MS, BTN_INTER_DELAY_MS)
            }
        } else if (toSlot < fromSlot) {
            repeat(fromSlot - toSlot) {
                sendStep(InputManager.BTN_UP, BTN_PRESS_DURATION_MS, BTN_INTER_DELAY_MS)
            }
        }
    }
}
