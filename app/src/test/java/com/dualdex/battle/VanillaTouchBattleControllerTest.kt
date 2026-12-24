package com.dualdex.battle

import com.dualdex.emulator.ControllerInputRouter
import com.dualdex.emulator.InputManager
import com.dualdex.emulator.LibretroCoreBridge
import com.dualdex.emulator.LibretroCoreCoordinator
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Deterministic ROM-free simulation of Gen III battle menus (2x2 action/move grids,
 * reordered party menu with cursor walk, and wild-run text dismissal).
 */
internal class FakeGbaBattleMachine(
    var exactRuntimeVerified: Boolean = true,
    var userEnabled: Boolean = true,
    var inBattle: Boolean = true,
    var isWildBattle: Boolean = true,
    var playerBattlerCount: Int? = 1,
    var uiState: BattleUiState = BattleUiState.COMMAND_MENU,
    var actionCursor: Int = 0,
    var moveCursor: Int = 0,
    var activePartySlot: Int = 0,
    var partyPids: List<Long> = listOf(101L, 102L, 103L, 104L),
    var partyAliveMask: List<Boolean> = listOf(true, true, true, true),
    var partyMenuCursorSlot: Int? = null,
    var moveSlotOccupied: List<Boolean> = listOf(true, true, true, true)
) : BattleInputDispatcher {

    override var stateGeneration: Long = 1L
    override var isInteractiveAllowed: Boolean = true
    var raHardcoreActive = false

    val recordedButtons = mutableListOf<Int>()
    var inExclusiveAutomation = false
        private set
    var exclusiveAutomationEntries = 0
        private set

    var selectedMove: Int? = null
    var switchedToPid: Long? = null
    var partyActionConfirmed = false
    var partyActionMenuOpen = false
    var partyActionOpenCount = 0

    var initialPartyCursorOnOpen: Int? = 0
    var reorderOnPartyMenuOpen: ((List<Long>, List<Boolean>) -> Pair<List<Long>, List<Boolean>>)? = null
    var moveMenuDelayPolls = 0
    var partyMenuDelayPolls = 0
    var partyCursorStallRemaining = 0
    var menuStateOnCommand: BattleUiState? = null

    // `gPartyMenu.slotId` in the single-battle layout: CANCEL is 7 and sits between last and first.
    private val lastPartySlot get() = partyPids.indexOfLast { it != 0L }
    private fun cursorDown(slot: Int) = when (slot) {
        7 -> 0
        lastPartySlot -> 7
        else -> slot + 1
    }
    private fun cursorUp(slot: Int) = when (slot) {
        7 -> lastPartySlot
        0 -> 7
        else -> slot - 1
    }
    var partyCursorMove: ((buttonMask: Int, slot: Int) -> Int)? = null

    var runDismissRemaining = 2
    var runEscapeFailsToCommandMenu = false
    var failNextButton = false
    var onBeforeButton: (suspend (buttonMask: Int, sentCount: Int) -> Unit)? = null

    fun controller() = VanillaTouchBattleController(
        dispatcher = this,
        pressMs = 0L,
        delayMs = 0L,
        pollDelayMs = 0L
    )

    fun context(): VanillaBattleControlContext {
        if (uiState == BattleUiState.ANIMATION_OR_TEXT && moveMenuDelayPolls > 0) {
            moveMenuDelayPolls--
            if (moveMenuDelayPolls == 0) {
                uiState = BattleUiState.MOVE_MENU
            }
        } else if (uiState == BattleUiState.ANIMATION_OR_TEXT && partyMenuDelayPolls > 0) {
            partyMenuDelayPolls--
            if (partyMenuDelayPolls == 0) {
                enterPartyMenu()
            }
        }
        return VanillaBattleControlContext(
            exactRuntimeVerified = exactRuntimeVerified,
            userEnabled = userEnabled,
            inBattle = inBattle,
            isWildBattle = isWildBattle,
            playerBattlerCount = playerBattlerCount,
            uiState = uiState,
            activePartySlot = activePartySlot,
            partyPids = partyPids,
            partyAliveMask = partyAliveMask,
            partyMenuCursorSlot = partyMenuCursorSlot,
            moveSlotOccupied = moveSlotOccupied,
            raHardcoreActive = raHardcoreActive
        )
    }

    override suspend fun <T> withExclusiveAutomation(block: suspend () -> T): T {
        check(!inExclusiveAutomation) { "Nested exclusive automation is invalid" }
        exclusiveAutomationEntries++
        inExclusiveAutomation = true
        return try {
            block()
        } finally {
            inExclusiveAutomation = false
        }
    }

    override suspend fun sendButton(buttonMask: Int, durationMs: Long, delayMs: Long): Boolean {
        return sendAuthorizedButton(buttonMask, durationMs, delayMs, stateGeneration, null)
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
        check(inExclusiveAutomation) { "Button dispatched outside withExclusiveAutomation" }
        onBeforeButton?.invoke(buttonMask, recordedButtons.size)
        if (!isInteractiveAllowed ||
            expectedGeneration != stateGeneration ||
            failNextButton ||
            (buttonMask != 0 && authorizeWrite != null && !authorizeWrite())
        ) {
            failNextButton = false
            return false
        }
        recordedButtons += buttonMask
        applyButton(buttonMask)
        return true
    }

    override suspend fun sendFrameButton(buttonMask: Int, settleFrames: Int): Boolean {
        return sendAuthorizedButton(buttonMask, 0L, 0L, stateGeneration, null)
    }

    override suspend fun sendFrameButton(
        buttonMask: Int,
        settleFrames: Int,
        authorizeWrite: (() -> Boolean)?
    ): Boolean {
        return sendAuthorizedButton(buttonMask, 0L, 0L, stateGeneration, authorizeWrite)
    }

    override suspend fun waitFrames(frames: Int): Boolean {
        return isInteractiveAllowed && !failNextButton
    }

    private fun applyButton(buttonMask: Int) {
        when (uiState) {
            BattleUiState.COMMAND_MENU -> when (buttonMask) {
                InputManager.BTN_LEFT -> actionCursor = actionCursor and 2
                InputManager.BTN_RIGHT -> actionCursor = actionCursor or 1
                InputManager.BTN_UP -> actionCursor = actionCursor and 1
                InputManager.BTN_DOWN -> actionCursor = actionCursor or 2
                InputManager.BTN_A -> if (menuStateOnCommand != null) uiState = menuStateOnCommand!! else when (actionCursor) {
                    0 -> if (moveMenuDelayPolls > 0) {
                        uiState = BattleUiState.ANIMATION_OR_TEXT
                    } else {
                        uiState = BattleUiState.MOVE_MENU
                    }
                    1 -> uiState = BattleUiState.BAG_MENU
                    2 -> if (partyMenuDelayPolls > 0) {
                        uiState = BattleUiState.ANIMATION_OR_TEXT
                    } else {
                        enterPartyMenu()
                    }
                    3 -> if (isWildBattle) {
                        uiState = BattleUiState.ANIMATION_OR_TEXT
                    }
                }
            }
            BattleUiState.MOVE_MENU -> when (buttonMask) {
                InputManager.BTN_LEFT -> moveCursor = moveCursor and 2
                InputManager.BTN_RIGHT -> moveCursor = moveCursor or 1
                InputManager.BTN_UP -> moveCursor = moveCursor and 1
                InputManager.BTN_DOWN -> moveCursor = moveCursor or 2
                InputManager.BTN_A -> {
                    selectedMove = moveCursor
                    uiState = BattleUiState.TURN_RUNNING
                }
            }
            BattleUiState.PARTY_MENU -> {
                if (partyActionMenuOpen) {
                    when (buttonMask) {
                        InputManager.BTN_A -> {
                            switchedToPid = partyMenuCursorSlot?.let { partyPids.getOrNull(it) }
                            partyActionConfirmed = true
                            uiState = BattleUiState.TURN_RUNNING
                        }
                        InputManager.BTN_B -> partyActionMenuOpen = false
                    }
                } else {
                    when (buttonMask) {
                        InputManager.BTN_DOWN -> {
                            if (partyCursorStallRemaining > 0) {
                                partyCursorStallRemaining--
                            } else {
                                partyMenuCursorSlot = partyMenuCursorSlot?.let {
                                    partyCursorMove?.invoke(buttonMask, it) ?: cursorDown(it)
                                }
                            }
                        }
                        InputManager.BTN_UP -> {
                            if (partyCursorStallRemaining > 0) {
                                partyCursorStallRemaining--
                            } else {
                                partyMenuCursorSlot = partyMenuCursorSlot?.let {
                                    partyCursorMove?.invoke(buttonMask, it) ?: cursorUp(it)
                                }
                            }
                        }
                        InputManager.BTN_A -> {
                            partyActionMenuOpen = true
                            partyActionOpenCount++
                        }
                    }
                }
            }
            BattleUiState.ANIMATION_OR_TEXT -> {
                if (buttonMask == InputManager.BTN_B && isWildBattle) {
                    if (runDismissRemaining > 0) {
                        runDismissRemaining--
                    }
                    if (runDismissRemaining == 0) {
                        if (runEscapeFailsToCommandMenu) {
                            uiState = BattleUiState.COMMAND_MENU
                        } else {
                            inBattle = false
                            uiState = BattleUiState.UNKNOWN
                        }
                    }
                }
            }
            else -> Unit
        }
    }

    private fun enterPartyMenu() {
        uiState = BattleUiState.PARTY_MENU
        reorderOnPartyMenuOpen?.let { reorder ->
            val (newPids, newMask) = reorder(partyPids, partyAliveMask)
            partyPids = newPids
            partyAliveMask = newMask
        }
        partyMenuCursorSlot = initialPartyCursorOnOpen
    }
}

class VanillaTouchBattleControllerTest {

    @Test
    fun selectMoveFromCommandMenuHitsExactMoveAcrossAllStartingCursors() = runBlocking {
        for (startAction in 0..3) {
            for (startMove in 0..3) {
                for (targetMove in 0..3) {
                    val machine = FakeGbaBattleMachine(
                        uiState = BattleUiState.COMMAND_MENU,
                        actionCursor = startAction,
                        moveCursor = startMove
                    )
                    val outcome = machine.controller().selectMove(targetMove) { machine.context() }
                    assertEquals(
                        "Expected Accepted for action=$startAction move=$startMove target=$targetMove",
                        TouchBattleOutcome.Accepted,
                        outcome
                    )
                    assertEquals(targetMove, machine.selectedMove)
                    assertEquals(BattleUiState.TURN_RUNNING, machine.uiState)
                    assertEquals(1, machine.exclusiveAutomationEntries)
                }
            }
        }
    }

    @Test
    fun selectMoveFromMoveMenuSkipsCommandMenuNavigation() = runBlocking {
        for (startMove in 0..3) {
            for (targetMove in 0..3) {
                val machine = FakeGbaBattleMachine(
                    uiState = BattleUiState.MOVE_MENU,
                    actionCursor = 3,
                    moveCursor = startMove
                )
                val outcome = machine.controller().selectMove(targetMove) { machine.context() }
                assertEquals(TouchBattleOutcome.Accepted, outcome)
                assertEquals(targetMove, machine.selectedMove)
                assertEquals(
                    "Should press A exactly once when already in MOVE_MENU",
                    1,
                    machine.recordedButtons.count { it == InputManager.BTN_A }
                )
                assertEquals(InputManager.BTN_UP, machine.recordedButtons[0])
                assertEquals(InputManager.BTN_LEFT, machine.recordedButtons[1])
                assertEquals(InputManager.BTN_A, machine.recordedButtons.last())
            }
        }
    }

    @Test
    fun selectMoveRefusesOutOfRangeAndInvalidStates() = runBlocking {
        val outOfBounds = FakeGbaBattleMachine(uiState = BattleUiState.COMMAND_MENU)
        assertTrue(outOfBounds.controller().selectMove(4) { outOfBounds.context() } is TouchBattleOutcome.Refused)
        assertTrue(outOfBounds.controller().selectMove(-1) { outOfBounds.context() } is TouchBattleOutcome.Refused)
        assertTrue(outOfBounds.recordedButtons.isEmpty())

        val wrongState = FakeGbaBattleMachine(uiState = BattleUiState.PARTY_MENU)
        assertTrue(wrongState.controller().selectMove(0) { wrongState.context() } is TouchBattleOutcome.Refused)
        assertTrue(wrongState.recordedButtons.isEmpty())

        // Empty or unknown move slots must fail closed with zero buttons dispatched.
        val twoMoveMon = FakeGbaBattleMachine(
            uiState = BattleUiState.COMMAND_MENU,
            moveSlotOccupied = listOf(true, true, false, false)
        )
        assertTrue(twoMoveMon.controller().selectMove(2) { twoMoveMon.context() } is TouchBattleOutcome.Refused)
        assertTrue(twoMoveMon.controller().selectMove(3) { twoMoveMon.context() } is TouchBattleOutcome.Refused)
        assertTrue(twoMoveMon.recordedButtons.isEmpty())
        assertEquals(TouchBattleOutcome.Accepted, twoMoveMon.controller().selectMove(1) { twoMoveMon.context() })
        assertEquals(1, twoMoveMon.selectedMove)

        val unknownMoves = FakeGbaBattleMachine(
            uiState = BattleUiState.COMMAND_MENU,
            moveSlotOccupied = emptyList()
        )
        assertTrue(unknownMoves.controller().selectMove(0) { unknownMoves.context() } is TouchBattleOutcome.Refused)
        assertTrue(unknownMoves.recordedButtons.isEmpty())

        // Delayed transition into MOVE_MENU waits for entry; failed transition aborts without confirming a move.
        val delayedMoveMenu = FakeGbaBattleMachine(uiState = BattleUiState.COMMAND_MENU).apply {
            moveMenuDelayPolls = 2
        }
        assertEquals(TouchBattleOutcome.Accepted, delayedMoveMenu.controller().selectMove(3) { delayedMoveMenu.context() })
        assertEquals(3, delayedMoveMenu.selectedMove)

        val stuckBeforeMoveMenu = FakeGbaBattleMachine(uiState = BattleUiState.COMMAND_MENU).apply {
            moveMenuDelayPolls = VanillaTouchBattleController.MAX_MOVE_MENU_POLL_STEPS + 5
        }
        assertTrue(stuckBeforeMoveMenu.controller().selectMove(3) { stuckBeforeMoveMenu.context() } is TouchBattleOutcome.Aborted)
        assertNull(stuckBeforeMoveMenu.selectedMove)
        assertEquals(1, stuckBeforeMoveMenu.recordedButtons.count { it == InputManager.BTN_A })
    }

    @Test
    fun openBagNavigatesToBagFromAnyCommandCursor() = runBlocking {
        for (startAction in 0..3) {
            val machine = FakeGbaBattleMachine(
                uiState = BattleUiState.COMMAND_MENU,
                actionCursor = startAction
            )
            val outcome = machine.controller().openBag { machine.context() }
            assertEquals(TouchBattleOutcome.Accepted, outcome)
            assertEquals(BattleUiState.BAG_MENU, machine.uiState)
            assertEquals(
                listOf(InputManager.BTN_UP, InputManager.BTN_LEFT, InputManager.BTN_RIGHT, InputManager.BTN_A),
                machine.recordedButtons
            )
        }
    }

    @Test
    fun runFromBattleSucceedsInWildAndStopsEarlyOnExit() = runBlocking {
        for (startAction in 0..3) {
            val machine = FakeGbaBattleMachine(
                uiState = BattleUiState.COMMAND_MENU,
                isWildBattle = true,
                actionCursor = startAction
            ).apply {
                runDismissRemaining = 2
            }
            val outcome = machine.controller().runFromBattle { machine.context() }
            assertEquals(TouchBattleOutcome.Accepted, outcome)
            assertFalse(machine.inBattle)
            assertEquals(2, machine.recordedButtons.count { it == InputManager.BTN_B })
            assertEquals(
                listOf(
                    InputManager.BTN_UP,
                    InputManager.BTN_LEFT,
                    InputManager.BTN_RIGHT,
                    InputManager.BTN_DOWN,
                    InputManager.BTN_A,
                    InputManager.BTN_B,
                    InputManager.BTN_B
                ),
                machine.recordedButtons
            )
        }
    }

    @Test
    fun runFromBattleStopsDismissLoopWhenReturnedToCommandMenu() = runBlocking {
        val machine = FakeGbaBattleMachine(
            uiState = BattleUiState.COMMAND_MENU,
            isWildBattle = true,
            actionCursor = 0
        ).apply {
            runDismissRemaining = 1
            runEscapeFailsToCommandMenu = true
        }
        val outcome = machine.controller().runFromBattle { machine.context() }
        assertEquals(TouchBattleOutcome.Accepted, outcome)
        assertTrue(machine.inBattle)
        assertEquals(BattleUiState.COMMAND_MENU, machine.uiState)
        assertEquals(1, machine.recordedButtons.count { it == InputManager.BTN_B })
    }

    @Test
    fun runFromBattleRefusesTrainerBattleWithZeroButtons() = runBlocking {
        val machine = FakeGbaBattleMachine(
            uiState = BattleUiState.COMMAND_MENU,
            isWildBattle = false
        )
        val outcome = machine.controller().runFromBattle { machine.context() }
        assertTrue(outcome is TouchBattleOutcome.Refused)
        assertTrue(machine.recordedButtons.isEmpty())
        assertTrue(machine.inBattle)
    }

    @Test
    fun switchToPokemonSucceedsWithReorderedPartyPidsFromArbitraryCursors() = runBlocking {
        val pids = listOf(1001L, 1002L, 1003L, 1004L, 1005L)
        for (startAction in 0..3) {
            for (initialPartyCursor in 0..4) {
                val targetPid = 1004L
                val machine = FakeGbaBattleMachine(
                    uiState = BattleUiState.COMMAND_MENU,
                    actionCursor = startAction,
                    activePartySlot = 0,
                    partyPids = pids,
                    partyAliveMask = listOf(true, true, true, true, true)
                ).apply {
                    initialPartyCursorOnOpen = initialPartyCursor
                    partyMenuDelayPolls = 2
                    // Reorder gPlayerParty on open: target 1004L moves from slot 3 -> slot 1
                    reorderOnPartyMenuOpen = { curPids, curMask ->
                        listOf(curPids[0], curPids[3], curPids[4], curPids[1], curPids[2]) to
                            listOf(curMask[0], curMask[3], curMask[4], curMask[1], curMask[2])
                    }
                }

                val outcome = machine.controller().switchToPokemon(targetPid) { machine.context() }
                assertEquals(
                    "Failed for action=$startAction partyCursor=$initialPartyCursor",
                    TouchBattleOutcome.Accepted,
                    outcome
                )
                assertEquals(targetPid, machine.switchedToPid)
                assertTrue(machine.partyActionConfirmed)
            }
        }
    }

    @Test
    fun switchToPokemonFromPartyMenuWalksBothDirectionsAndRecoversSingleStall() = runBlocking {
        val pids = listOf(11L, 22L, 33L, 44L, 55L, 66L)
        for (startCursor in 0..5) {
            for (targetIdx in 0..5) {
                val machine = FakeGbaBattleMachine(
                    uiState = BattleUiState.PARTY_MENU,
                    activePartySlot = 0,
                    partyPids = pids,
                    partyAliveMask = List(6) { true },
                    partyMenuCursorSlot = startCursor
                ).apply {
                    if (startCursor != targetIdx) {
                        partyCursorStallRemaining = 1
                    }
                }
                val outcome = machine.controller().switchToPokemon(pids[targetIdx]) { machine.context() }
                assertEquals(TouchBattleOutcome.Accepted, outcome)
                assertEquals(pids[targetIdx], machine.switchedToPid)
                assertTrue(machine.partyActionConfirmed)
            }
        }
    }

    @Test
    fun switchToPokemonRefusesFaintedOrActiveTarget() = runBlocking {
        val faintedMachine = FakeGbaBattleMachine(
            uiState = BattleUiState.COMMAND_MENU,
            activePartySlot = 0,
            partyPids = listOf(101L, 102L, 103L),
            partyAliveMask = listOf(true, false, true)
        )
        val faintedOutcome = faintedMachine.controller().switchToPokemon(102L) { faintedMachine.context() }
        assertTrue(faintedOutcome is TouchBattleOutcome.Refused)
        assertTrue(faintedMachine.recordedButtons.isEmpty())

        val activeMachine = FakeGbaBattleMachine(
            uiState = BattleUiState.COMMAND_MENU,
            activePartySlot = 1,
            partyPids = listOf(101L, 102L, 103L),
            partyAliveMask = listOf(true, true, true)
        )
        val activeOutcome = activeMachine.controller().switchToPokemon(102L) { activeMachine.context() }
        assertTrue(activeOutcome is TouchBattleOutcome.Refused)
        assertTrue(activeMachine.recordedButtons.isEmpty())
    }

    @Test
    fun switchToPokemonAbortsWithoutPressingAOnStalledOrNullCursor() = runBlocking {
        val stalledMachine = FakeGbaBattleMachine(
            uiState = BattleUiState.PARTY_MENU,
            partyPids = listOf(101L, 102L, 103L),
            partyAliveMask = listOf(true, true, true),
            partyMenuCursorSlot = 0
        ).apply {
            partyCursorStallRemaining = 2
        }
        val stalledOutcome = stalledMachine.controller().switchToPokemon(103L) { stalledMachine.context() }
        assertTrue(stalledOutcome is TouchBattleOutcome.Aborted)
        assertEquals(0, stalledMachine.partyActionOpenCount)
        assertFalse(stalledMachine.partyActionConfirmed)
        assertFalse(InputManager.BTN_A in stalledMachine.recordedButtons)

        val nullCursorMachine = FakeGbaBattleMachine(
            uiState = BattleUiState.COMMAND_MENU,
            partyPids = listOf(101L, 102L, 103L),
            partyAliveMask = listOf(true, true, true)
        ).apply {
            initialPartyCursorOnOpen = null
        }
        val nullOutcome = nullCursorMachine.controller().switchToPokemon(103L) { nullCursorMachine.context() }
        assertTrue(nullOutcome is TouchBattleOutcome.Aborted)
        assertEquals(0, nullCursorMachine.partyActionOpenCount)
        assertFalse(nullCursorMachine.partyActionConfirmed)
        // Only the 1 A press used to open PARTY_MENU from COMMAND_MENU; never A inside PARTY_MENU.
        assertEquals(1, nullCursorMachine.recordedButtons.count { it == InputManager.BTN_A })
    }

    @Test
    fun switchToPokemonAbortsWhenCursorIsNotOnAnOccupiedSlot() = runBlocking {
        val sparse = listOf(101L, 0L, 103L)
        // Cursor on the hole, past the last member, past the list, and on a non-slot value.
        for ((pids, cursor) in listOf(sparse to 1, sparse + 0L to 3, sparse to 5, sparse to 6, sparse to -1)) {
            val machine = FakeGbaBattleMachine(
                uiState = BattleUiState.PARTY_MENU,
                partyPids = pids,
                partyAliveMask = pids.map { it != 0L },
                partyMenuCursorSlot = cursor
            )
            val outcome = machine.controller().switchToPokemon(103L) { machine.context() }
            assertTrue("$pids cursor=$cursor: $outcome", outcome is TouchBattleOutcome.Aborted)
            assertTrue("$pids cursor=$cursor", machine.recordedButtons.isEmpty())
        }

        // Walking onto the hole stops there, before any A press.
        val walking = FakeGbaBattleMachine(
            uiState = BattleUiState.PARTY_MENU,
            partyPids = sparse,
            partyAliveMask = listOf(true, false, true),
            partyMenuCursorSlot = 0
        )
        val walkOutcome = walking.controller().switchToPokemon(103L) { walking.context() }
        assertTrue(walkOutcome is TouchBattleOutcome.Aborted)
        assertEquals(listOf(InputManager.BTN_DOWN), walking.recordedButtons)

        // CANCEL is still a valid cursor position.
        val cancel = FakeGbaBattleMachine(
            uiState = BattleUiState.PARTY_MENU,
            partyPids = listOf(101L, 102L, 103L),
            partyAliveMask = listOf(true, true, true),
            partyMenuCursorSlot = 7
        )
        assertEquals(TouchBattleOutcome.Accepted, cancel.controller().switchToPokemon(103L) { cancel.context() })
    }

    @Test
    fun switchToPokemonAbortsWhenPartyMenuTransitionTimesOut() = runBlocking {
        val timeoutMachine = FakeGbaBattleMachine(
            uiState = BattleUiState.COMMAND_MENU,
            partyPids = listOf(101L, 102L, 103L),
            partyAliveMask = listOf(true, true, true)
        ).apply {
            partyMenuDelayPolls = VanillaTouchBattleController.MAX_PARTY_MENU_POLL_STEPS + 5
        }
        val outcome = timeoutMachine.controller().switchToPokemon(102L) { timeoutMachine.context() }
        assertTrue(outcome is TouchBattleOutcome.Aborted)
        assertEquals(0, timeoutMachine.partyActionOpenCount)
        assertFalse(timeoutMachine.partyActionConfirmed)
    }

    @Test
    fun preflightGatesFailClosedWithZeroButtons() = runBlocking {
        val cases: List<Triple<String, String, (FakeGbaBattleMachine) -> Unit>> = listOf(
            Triple("RA Hardcore", "Blocked by RetroAchievements Hardcore mode") { it.isInteractiveAllowed = false },
            Triple("Not exact verified", "ROM/profile is not exact-verified") { it.exactRuntimeVerified = false },
            Triple("User disabled", "Touch battle controls disabled in Settings") { it.userEnabled = false },
            Triple("Not in battle", "No active battle") { it.inBattle = false },
            Triple("Doubles battle", "Singles battle required (doubles disabled)") { it.playerBattlerCount = 2 },
            Triple("Unknown battler count", "Singles battle required (doubles disabled)") { it.playerBattlerCount = null }
        )

        for ((label, expectedReason, mutate) in cases) {
            val m1 = FakeGbaBattleMachine(uiState = BattleUiState.COMMAND_MENU).also(mutate)
            assertEquals("$label selectMove", TouchBattleOutcome.Refused(expectedReason), m1.controller().selectMove(0) { m1.context() })
            assertTrue("$label selectMove buttons", m1.recordedButtons.isEmpty())

            val m2 = FakeGbaBattleMachine(uiState = BattleUiState.COMMAND_MENU).also(mutate)
            assertEquals("$label openBag", TouchBattleOutcome.Refused(expectedReason), m2.controller().openBag { m2.context() })
            assertTrue("$label openBag buttons", m2.recordedButtons.isEmpty())

            val m3 = FakeGbaBattleMachine(uiState = BattleUiState.COMMAND_MENU).also(mutate)
            assertEquals("$label runFromBattle", TouchBattleOutcome.Refused(expectedReason), m3.controller().runFromBattle { m3.context() })
            assertTrue("$label runFromBattle buttons", m3.recordedButtons.isEmpty())

            val m4 = FakeGbaBattleMachine(uiState = BattleUiState.COMMAND_MENU).also(mutate)
            assertEquals("$label switchToPokemon", TouchBattleOutcome.Refused(expectedReason), m4.controller().switchToPokemon(102L) { m4.context() })
            assertTrue("$label switchToPokemon buttons", m4.recordedButtons.isEmpty())
        }
    }

    @Test
    fun abortsImmediatelyWhenStateGenerationAdvancesMidSequence() = runBlocking {
        val moveMachine = FakeGbaBattleMachine(uiState = BattleUiState.COMMAND_MENU).apply {
            onBeforeButton = { _, sentCount ->
                if (sentCount == 2) stateGeneration++
            }
        }
        val moveOutcome = moveMachine.controller().selectMove(2) { moveMachine.context() }
        assertTrue(moveOutcome is TouchBattleOutcome.Aborted)
        assertNull(moveMachine.selectedMove)
        assertEquals(2, moveMachine.recordedButtons.size)

        val runMachine = FakeGbaBattleMachine(uiState = BattleUiState.COMMAND_MENU).apply {
            runDismissRemaining = 4
            onBeforeButton = { buttonMask, _ ->
                if (buttonMask == InputManager.BTN_B) stateGeneration++
            }
        }
        val runOutcome = runMachine.controller().runFromBattle { runMachine.context() }
        assertTrue(runOutcome is TouchBattleOutcome.Aborted)
        assertFalse(InputManager.BTN_B in runMachine.recordedButtons)

        val switchMachine = FakeGbaBattleMachine(
            uiState = BattleUiState.PARTY_MENU,
            partyPids = listOf(101L, 102L, 103L, 104L),
            partyAliveMask = listOf(true, true, true, true),
            partyMenuCursorSlot = 0
        ).apply {
            onBeforeButton = { _, sentCount ->
                if (sentCount == 1) stateGeneration++
            }
        }
        val switchOutcome = switchMachine.controller().switchToPokemon(104L) { switchMachine.context() }
        assertTrue(switchOutcome is TouchBattleOutcome.Aborted)
        assertFalse(switchMachine.partyActionConfirmed)
        assertEquals(1, switchMachine.recordedButtons.size)
    }

    @Test
    fun concurrentTapIsRefusedWithoutQueuing() = runBlocking {
        val machine = FakeGbaBattleMachine(uiState = BattleUiState.COMMAND_MENU)
        val controller = machine.controller()
        val firstStarted = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()

        machine.onBeforeButton = { _, sentCount ->
            if (sentCount == 0) {
                firstStarted.complete(Unit)
                releaseFirst.await()
            }
        }

        val firstJob = async(start = CoroutineStart.UNDISPATCHED) {
            controller.selectMove(0) { machine.context() }
        }
        firstStarted.await()

        val secondOutcome = controller.openBag { machine.context() }
        assertTrue(secondOutcome is TouchBattleOutcome.Refused)

        releaseFirst.complete(Unit)
        assertEquals(TouchBattleOutcome.Accepted, firstJob.await())
        assertEquals(0, machine.selectedMove)
        assertEquals(BattleUiState.TURN_RUNNING, machine.uiState)
    }

    @Test
    fun realDefaultDispatcherExecutesExclusivelyWithoutDeadlockAndBlocksPhysicalInput() = runBlocking {
        val bridge = object : LibretroCoreBridge {
            override fun loadRom(romPath: String) = true
            override fun loadState(statePath: String) = true
            override fun loadSaveRam(savePath: String) = true
            override fun stepFrame() = true
        }
        var lastNativeMask = 0
        val core = object : LibretroCoreCoordinator(bridge) {
            override fun setInputButtons(buttonMask: Int) {
                lastNativeMask = buttonMask
            }
        }
        assertTrue(core.loadRom("synthetic.gba"))
        val dispatcher = DefaultBattleInputDispatcher { core }
        val controller = VanillaTouchBattleController(
            dispatcher = dispatcher,
            pressMs = 1L,
            delayMs = 0L,
            pollDelayMs = 0L,
            settleFrames = 0
        )
        var currentUiState = BattleUiState.COMMAND_MENU
        fun liveCtx() = VanillaBattleControlContext(
            exactRuntimeVerified = true,
            userEnabled = true,
            inBattle = true,
            isWildBattle = true,
            playerBattlerCount = 1,
            uiState = currentUiState,
            activePartySlot = 0,
            partyPids = listOf(101L),
            partyAliveMask = listOf(true),
            partyMenuCursorSlot = null,
            moveSlotOccupied = listOf(true, true, true, true)
        )

        val prevProvider = ControllerInputRouter.coordinatorProvider
        ControllerInputRouter.coordinatorProvider = { core }
        ControllerInputRouter.reset()
        try {
            // 1. Holding a physical button before the macro aborts cleanly with zero deadlock.
            ControllerInputRouter.setPhysicalMask(InputManager.BTN_RIGHT)
            val heldOutcome = withTimeout(2_000L) {
                controller.selectMove(1) { liveCtx() }
            }
            assertEquals(TouchBattleOutcome.Aborted("Physical button held"), heldOutcome)

            // 2. Paused / zero-frame core must abort fail-closed and never report Accepted.
            ControllerInputRouter.setPhysicalMask(0)
            core.emulationRunning = false
            val stalledOutcome = withTimeout(2_000L) {
                controller.selectMove(1) { liveCtx() }
            }
            assertTrue("Zero-frame stalled core must abort, not accept", stalledOutcome is TouchBattleOutcome.Aborted)
            assertEquals(0L, core.completedFrames)

            // 3. Exclusive automation suppresses mid-macro physical D-pad presses, rejects a
            //    structured child coroutine inheriting the session token immediately (no deadlock),
            //    and blocks an independent concurrent coroutine until teardown.
            ControllerInputRouter.setPhysicalMask(0)
            val macroEntered = CompletableDeferred<Unit>()
            val releaseMacro = CompletableDeferred<Unit>()
            var concurrentEnteredDuringExclusive = false
            var structuredChildResult: Boolean? = null
            val exclusiveOwnerJob = async(start = CoroutineStart.UNDISPATCHED) {
                dispatcher.withExclusiveAutomation {
                    // Inject physical input mid-session: effective mask must suppress it.
                    ControllerInputRouter.setPhysicalMask(InputManager.BTN_RIGHT)
                    assertEquals(0, ControllerInputRouter.getEffectiveMask() and InputManager.BTN_RIGHT)
                    // Owning coroutine can send timed authorized buttons without deadlocking.
                    assertTrue(dispatcher.sendAuthorizedButton(InputManager.BTN_UP, 1L, 0L, core.stateGeneration))
                    assertEquals(0, ControllerInputRouter.getEffectiveMask() and InputManager.BTN_RIGHT)
                    // A real structured child launched inside withExclusiveAutomation inherits the
                    // token with a distinct Job and must be rejected immediately (never deadlock).
                    structuredChildResult = coroutineScope {
                        async {
                            dispatcher.sendAuthorizedButton(InputManager.BTN_B, 0L, 0L, core.stateGeneration)
                        }.await()
                    }
                    // Signal after the owner's press finishes so inputMutex is free and only
                    // automationMutex guards the session when external contenders start.
                    macroEntered.complete(Unit)
                    releaseMacro.await()
                }
            }
            macroEntered.await()
            assertEquals(false, structuredChildResult)

            val intruderJob = async(start = CoroutineStart.UNDISPATCHED) {
                val ok = dispatcher.sendAuthorizedButton(InputManager.BTN_B, 0L, 0L, core.stateGeneration)
                if (!releaseMacro.isCompleted) {
                    concurrentEnteredDuringExclusive = true
                }
                ok
            }
            kotlinx.coroutines.yield()
            assertFalse("Concurrent timed press must not interleave with exclusive session", intruderJob.isCompleted)
            assertFalse(concurrentEnteredDuringExclusive)

            releaseMacro.complete(Unit)
            withTimeout(2_000L) {
                exclusiveOwnerJob.await()
                assertTrue(intruderJob.await())
            }
            assertFalse(concurrentEnteredDuringExclusive)

            // 4. End-to-end frame-acknowledged selectMove through real DefaultBattleInputDispatcher
            //    verifies entry from COMMAND_MENU into MOVE_MENU as real core frames advance.
            ControllerInputRouter.setPhysicalMask(0)
            currentUiState = BattleUiState.COMMAND_MENU
            core.emulationRunning = true
            val frameDriver = launch {
                var sawFirstA = false
                while (isActive) {
                    if (!sawFirstA && (lastNativeMask and InputManager.BTN_A) != 0) {
                        sawFirstA = true
                        currentUiState = BattleUiState.MOVE_MENU
                    }
                    core.stepFrame()
                    kotlinx.coroutines.delay(1L)
                }
            }
            try {
                val acceptedOutcome = withTimeout(2_000L) {
                    controller.selectMove(1) { liveCtx() }
                }
                assertEquals(TouchBattleOutcome.Accepted, acceptedOutcome)
                assertTrue("Expected real core frames to advance", core.completedFrames > 0L)
                assertEquals(BattleUiState.MOVE_MENU, currentUiState)
                assertEquals(0, ControllerInputRouter.getEffectiveMask())
            } finally {
                frameDriver.cancel()
                core.emulationRunning = false
            }
        } finally {
            ControllerInputRouter.reset()
            ControllerInputRouter.coordinatorProvider = prevProvider
        }
    }

    @Test
    fun midMacroUserDisabledOrBattleEndedAbortsWithZeroUnauthorizedPress() = runBlocking {
        // 1. User disables touch battle controls right before the first nonzero write (stateGeneration unchanged).
        // Zero unauthorized presses may reach the core.
        val disabledBeforeFirst = FakeGbaBattleMachine(uiState = BattleUiState.COMMAND_MENU).apply {
            onBeforeButton = { _, sentCount ->
                if (sentCount == 0) userEnabled = false
            }
        }
        val disabledFirstOutcome = disabledBeforeFirst.controller().selectMove(1) { disabledBeforeFirst.context() }
        assertTrue("Disabling controls before write must abort", disabledFirstOutcome is TouchBattleOutcome.Aborted)
        assertNull(disabledBeforeFirst.selectedMove)
        assertTrue("Zero unauthorized buttons may reach the core", disabledBeforeFirst.recordedButtons.isEmpty())

        // 2. Battle ends right before the first nonzero write (stateGeneration unchanged).
        // Zero unauthorized presses may reach the core.
        val endedBeforeFirst = FakeGbaBattleMachine(uiState = BattleUiState.COMMAND_MENU).apply {
            onBeforeButton = { _, sentCount ->
                if (sentCount == 0) inBattle = false
            }
        }
        val endedFirstOutcome = endedBeforeFirst.controller().openBag { endedBeforeFirst.context() }
        assertTrue("Ending battle before write must abort", endedFirstOutcome is TouchBattleOutcome.Aborted)
        assertEquals(BattleUiState.COMMAND_MENU, endedBeforeFirst.uiState)
        assertTrue("Zero unauthorized buttons may reach the core", endedBeforeFirst.recordedButtons.isEmpty())

        // 3. Disabling userEnabled or ending battle right before button 1 aborts without leaking button 1.
        val disabledBeforeSecond = FakeGbaBattleMachine(uiState = BattleUiState.COMMAND_MENU).apply {
            onBeforeButton = { _, sentCount ->
                if (sentCount == 1) userEnabled = false
            }
        }
        assertTrue(disabledBeforeSecond.controller().selectMove(1) { disabledBeforeSecond.context() } is TouchBattleOutcome.Aborted)
        assertEquals(1, disabledBeforeSecond.recordedButtons.size)

        val endedBeforeSecond = FakeGbaBattleMachine(uiState = BattleUiState.COMMAND_MENU).apply {
            onBeforeButton = { _, sentCount ->
                if (sentCount == 1) inBattle = false
            }
        }
        assertTrue(endedBeforeSecond.controller().openBag { endedBeforeSecond.context() } is TouchBattleOutcome.Aborted)
        assertEquals(1, endedBeforeSecond.recordedButtons.size)
    }

    @Test
    fun realDispatcherRevalidatesLiveContextInsideCoreLockAndAlwaysAllowsRelease() = runBlocking {
        val bridge = object : LibretroCoreBridge {
            override fun loadRom(romPath: String) = true
            override fun stepFrame() = true
        }
        val writtenMasks = java.util.Collections.synchronizedList(mutableListOf<Int>())
        val nonzeroCount = java.util.concurrent.atomic.AtomicInteger(0)
        val writtenUnderLock = java.util.Collections.synchronizedList(mutableListOf<Boolean>())
        var inBattle = true
        var userEnabled = true
        var expireOnAttempt = false

        lateinit var core: LibretroCoreCoordinator
        core = object : LibretroCoreCoordinator(bridge) {
            override fun <T> executeExclusive(timeoutMs: Long, block: () -> T): T {
                if (expireOnAttempt && timeoutMs == 17L) {
                    // Simulate battle ending / user toggling off right before the nonzero write
                    // acquires the core transaction (without changing stateGeneration).
                    expireOnAttempt = false
                    inBattle = false
                }
                return super.executeExclusive(timeoutMs, block)
            }

            override fun setInputButtons(buttonMask: Int) {
                writtenMasks += buttonMask
                if (buttonMask != 0) nonzeroCount.incrementAndGet()
                writtenUnderLock += lock.isHeldByCurrentThread
            }
        }
        assertTrue(core.loadRom("synthetic.gba"))
        core.emulationRunning = true
        val prevProvider = ControllerInputRouter.coordinatorProvider
        ControllerInputRouter.coordinatorProvider = { core }
        ControllerInputRouter.reset()
        writtenMasks.clear()
        writtenUnderLock.clear()

        val controller = VanillaTouchBattleController(
            dispatcher = DefaultBattleInputDispatcher { core },
            pressMs = 0L,
            delayMs = 0L,
            pollDelayMs = 0L,
            settleFrames = 0
        )
        fun liveCtx() = VanillaBattleControlContext(
            exactRuntimeVerified = true,
            userEnabled = userEnabled,
            inBattle = inBattle,
            isWildBattle = true,
            playerBattlerCount = 1,
            uiState = BattleUiState.COMMAND_MENU,
            activePartySlot = 0,
            partyPids = listOf(101L),
            partyAliveMask = listOf(true),
            partyMenuCursorSlot = null,
            moveSlotOccupied = listOf(true, true, true, true)
        )

        val frameDriver = launch {
            while (isActive) {
                if (nonzeroCount.get() >= 1) {
                    expireOnAttempt = true
                }
                core.stepFrame()
                kotlinx.coroutines.delay(1L)
            }
        }
        try {
            val outcome = withTimeout(2_000L) {
                controller.openBag { liveCtx() }
            }
            assertTrue("Expired inBattle inside write lock must abort", outcome is TouchBattleOutcome.Aborted)
            // First button (BTN_UP) was written and released with 0; second nonzero press (BTN_LEFT) never leaked.
            val nonzeroPresses = writtenMasks.filter { it != 0 }
            assertEquals(listOf(InputManager.BTN_UP), nonzeroPresses)
            assertEquals("Release 0 must clean up after earlier press", 0, writtenMasks.last())
            assertTrue("All mask writes ran under core lock", writtenUnderLock.all { it })

            // Also verify toggling interactive battle controls OFF AFTER context authorization
            // has already read userEnabled == true still prevents any nonzero write from reaching
            // the native core (serialized via LibretroCoreCoordinator.interactivePolicyLock).
            writtenMasks.clear()
            inBattle = true
            userEnabled = true
            var dropAllowedInsideContextRead = true
            val core2 = object : LibretroCoreCoordinator(bridge) {
                override fun setInputButtons(buttonMask: Int) {
                    writtenMasks += buttonMask
                }
            }
            assertTrue(core2.loadRom("synthetic.gba"))
            core2.emulationRunning = true
            ControllerInputRouter.coordinatorProvider = { core2 }
            ControllerInputRouter.reset()
            writtenMasks.clear()
            val controller2 = VanillaTouchBattleController(
                dispatcher = DefaultBattleInputDispatcher { core2 },
                pressMs = 0L,
                delayMs = 0L,
                pollDelayMs = 0L,
                settleFrames = 0
            )
            var disabledInsideLockedAuthorize = false
            val outcome2 = withTimeout(2_000L) {
                controller2.openBag {
                    val snap = liveCtx()
                    // Trigger ONLY inside the core-locked authorizeWrite() callback AFTER snap
                    // already observed userEnabled == true, right before the native write runs.
                    if (dropAllowedInsideContextRead && core2.lock.isHeldByCurrentThread) {
                        dropAllowedInsideContextRead = false
                        disabledInsideLockedAuthorize = true
                        core2.setInteractiveBattleControlsAllowed(false)
                    }
                    snap
                }
            }
            assertTrue("Disable hook must have executed inside core-locked authorizeWrite", disabledInsideLockedAuthorize)
            assertTrue("Disabling controls after context read must abort", outcome2 is TouchBattleOutcome.Aborted)
            assertTrue("Zero nonzero button presses may reach core", writtenMasks.none { it != 0 })
            assertEquals(0, ControllerInputRouter.getEffectiveMask())
            core2.cleanup()
        } finally {
            frameDriver.cancel()
            core.emulationRunning = false
            ControllerInputRouter.reset()
            ControllerInputRouter.coordinatorProvider = prevProvider
            core.cleanup()
        }
    }

    @Test
    fun unsupportedPartyCursorRefusesSwitchAtPreflightWithZeroButtons() = runBlocking {
        val base = FakeGbaBattleMachine(
            uiState = BattleUiState.COMMAND_MENU,
            activePartySlot = 0,
            partyPids = listOf(101L, 102L, 103L),
            partyAliveMask = listOf(true, true, true),
            partyMenuCursorSlot = 0
        )
        val unsupportedCtx = base.context().copy(partyMenuCursorSupported = false)
        val outcome = base.controller().switchToPokemon(102L) { unsupportedCtx }
        assertTrue(outcome is TouchBattleOutcome.Refused)
        assertTrue("Must refuse with zero buttons dispatched", base.recordedButtons.isEmpty())
    }

    @Test
    fun actionAvailabilityReflectsMenuWildDoublesVerificationAndHardcore() {
        val baseWildCommand = VanillaBattleControlContext(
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
            moveSlotOccupied = listOf(true, true, false, false),
            partyMenuCursorSupported = false
        )
        val wildCmd = BattleTouchActionAvailability.from(baseWildCommand)
        assertTrue(wildCmd.canOpenBag)
        assertTrue(wildCmd.canRun)
        assertFalse(wildCmd.canSwitch)
        assertTrue(wildCmd.canSelectMove(0))
        assertTrue(wildCmd.canSelectMove(1))
        assertFalse(wildCmd.canSelectMove(2))
        assertFalse(wildCmd.canSelectMove(3))

        val moveMenu = BattleTouchActionAvailability.from(
            baseWildCommand.copy(uiState = BattleUiState.MOVE_MENU, partyMenuCursorSupported = true)
        )
        assertFalse(moveMenu.canOpenBag)
        assertFalse(moveMenu.canRun)
        assertFalse(moveMenu.canSwitch)
        assertTrue(moveMenu.canSelectMove(0))

        val trainerCmd = BattleTouchActionAvailability.from(baseWildCommand.copy(isWildBattle = false))
        assertTrue(trainerCmd.canOpenBag)
        assertFalse(trainerCmd.canRun)
        assertTrue(trainerCmd.canSelectMove(0))

        val doublesCmd = BattleTouchActionAvailability.from(baseWildCommand.copy(playerBattlerCount = 2))
        assertFalse(doublesCmd.canOpenBag)
        assertFalse(doublesCmd.canRun)
        assertFalse(doublesCmd.canSelectMove(0))

        val unknownMenu = BattleTouchActionAvailability.from(baseWildCommand.copy(uiState = BattleUiState.UNKNOWN))
        assertFalse(unknownMenu.canOpenBag)
        assertFalse(unknownMenu.canRun)
        assertFalse(unknownMenu.canSelectMove(0))

        val unverified = BattleTouchActionAvailability.from(baseWildCommand.copy(exactRuntimeVerified = false))
        assertFalse(unverified.canOpenBag)
        assertFalse(unverified.canRun)
        assertFalse(unverified.canSelectMove(0))

        val hardcoreOrDisabled = BattleTouchActionAvailability.from(baseWildCommand.copy(userEnabled = false))
        assertFalse(hardcoreOrDisabled.canOpenBag)
        assertFalse(hardcoreOrDisabled.canRun)
        assertFalse(hardcoreOrDisabled.canSelectMove(0))

        val supportedSwitch = BattleTouchActionAvailability.from(
            baseWildCommand.copy(partyMenuCursorSupported = true)
        )
        assertTrue(supportedSwitch.canSwitch)
    }

    // ---- RA Hardcore kill switch -----------------------------------------------------------------

    private val actions: List<Pair<String, suspend (FakeGbaBattleMachine) -> TouchBattleOutcome>> = listOf(
        "move" to { m -> m.controller().selectMove(3) { m.context() } },
        "bag" to { m -> m.controller().openBag { m.context() } },
        "run" to { m -> m.controller().runFromBattle { m.context() } },
        "switch" to { m -> m.controller().switchToPokemon(104L) { m.context() } }
    )

    @Test
    fun hardcoreRefusesEveryActionInEveryStateFromEitherSource() = runBlocking {
        val blocked = TouchBattleOutcome.Refused("Blocked by RetroAchievements Hardcore mode")
        for (state in BattleUiState.values()) {
            for (contextBlocks in listOf(true, false)) {
                for ((name, action) in actions) {
                    val machine = FakeGbaBattleMachine(uiState = state, partyMenuCursorSlot = 0).apply {
                        if (contextBlocks) raHardcoreActive = true else isInteractiveAllowed = false
                    }
                    assertEquals("$name in $state", blocked, action(machine))
                    assertTrue("$name in $state", machine.recordedButtons.isEmpty())
                    assertEquals("$name in $state", 0, machine.exclusiveAutomationEntries)
                }
            }
            // Hardcore outranks every other refusal, so the user is always told the real reason.
            val everythingWrong = FakeGbaBattleMachine(
                exactRuntimeVerified = false, userEnabled = false, inBattle = false,
                playerBattlerCount = 2, uiState = state
            ).apply { raHardcoreActive = true }
            assertEquals(blocked, everythingWrong.controller().selectMove(0) { everythingWrong.context() })

            val availability = BattleTouchActionAvailability.from(
                FakeGbaBattleMachine(uiState = state).apply { raHardcoreActive = true }.context()
            )
            assertFalse(availability.canOpenBag || availability.canRun || availability.canSwitch)
            assertTrue((0..3).none { availability.canSelectMove(it) })
        }
    }

    @Test
    fun hardcoreActivatedBeforeAnyWriteStopsThatWriteAndEveryLaterOne() = runBlocking {
        for ((name, action) in actions) {
            val reference = FakeGbaBattleMachine(uiState = BattleUiState.COMMAND_MENU)
            assertEquals(name, TouchBattleOutcome.Accepted, action(reference))
            for (cut in reference.recordedButtons.indices) {
                for (contextBlocks in listOf(true, false)) {
                    val machine = FakeGbaBattleMachine(uiState = BattleUiState.COMMAND_MENU).apply {
                        onBeforeButton = { _, sent ->
                            if (sent == cut) if (contextBlocks) raHardcoreActive = true else isInteractiveAllowed = false
                        }
                    }
                    assertTrue("$name cut=$cut", action(machine) is TouchBattleOutcome.Aborted)
                    assertEquals("$name cut=$cut", reference.recordedButtons.take(cut), machine.recordedButtons)
                }
            }
        }
    }

    // ---- Doubles ---------------------------------------------------------------------------------

    @Test
    fun onlyExactlyOnePlayerBattlerIsSingleTargetSafe() = runBlocking {
        for (count in listOf(null, 0, 2, 3, 4)) {
            for (state in BattleUiState.values()) {
                for ((name, action) in actions) {
                    val machine = FakeGbaBattleMachine(playerBattlerCount = count, uiState = state, partyMenuCursorSlot = 0)
                    assertEquals(
                        "$name count=$count state=$state",
                        TouchBattleOutcome.Refused("Singles battle required (doubles disabled)"),
                        action(machine)
                    )
                    assertTrue(machine.recordedButtons.isEmpty())
                }
            }
        }
        for ((name, action) in actions) {
            val buttons = FakeGbaBattleMachine().also { action(it) }.recordedButtons.size
            for (cut in 0 until buttons) {
                val machine = FakeGbaBattleMachine().apply {
                    onBeforeButton = { _, sent -> if (sent == cut) playerBattlerCount = 2 }
                }
                assertTrue("$name cut=$cut", action(machine) is TouchBattleOutcome.Aborted)
                assertEquals("$name cut=$cut", cut, machine.recordedButtons.size)
            }
        }
    }

    // ---- gBattlerControllerFuncs transitions -----------------------------------------------------

    @Test
    fun openingAMenuAbortsAtOnceOnAnyStateThatIsNotOnTheWayThere() = runBlocking {
        val opening = setOf(BattleUiState.COMMAND_MENU, BattleUiState.ANIMATION_OR_TEXT, BattleUiState.UNKNOWN)
        val menus = listOf(actions[0] to BattleUiState.MOVE_MENU, actions[3] to BattleUiState.PARTY_MENU)
        for ((named, menu) in menus) {
            val (name, action) = named
            for (observed in BattleUiState.values().filter { it != menu }) {
                var polls = 0
                val machine = FakeGbaBattleMachine().apply { menuStateOnCommand = observed }
                val counting = object : BattleInputDispatcher by machine {
                    override suspend fun waitFrames(frames: Int): Boolean = true.also { polls++ }
                }
                val controller = VanillaTouchBattleController(counting, 0L, 0L, 0L)
                val outcome = if (menu == BattleUiState.MOVE_MENU) {
                    controller.selectMove(0) { machine.context() }
                } else {
                    controller.switchToPokemon(104L) { machine.context() }
                }
                assertTrue("$name -> $observed", outcome is TouchBattleOutcome.Aborted)
                assertEquals("$name -> $observed", if (observed in opening) 9 else 0, polls)
                assertEquals("$name -> $observed: no confirm outside the menu", 1,
                    machine.recordedButtons.count { it == InputManager.BTN_A })
                assertNull(machine.selectedMove)
                assertNull(machine.switchedToPid)
            }
            assertEquals(TouchBattleOutcome.Accepted, action(FakeGbaBattleMachine()))
        }
    }

    // ---- gPartyMenu.slotId -----------------------------------------------------------------------

    @Test
    fun partyWalkReachesEverySlotFromEveryCursorIncludingCancel() = runBlocking {
        for (size in 2..6) {
            val pids = List(6) { if (it < size) 100L + it else 0L }
            for (start in (0 until size) + 7) {
                for (target in 0 until size) {
                    val machine = FakeGbaBattleMachine(
                        uiState = BattleUiState.PARTY_MENU, activePartySlot = 0, partyPids = pids,
                        partyAliveMask = pids.map { it != 0L }, partyMenuCursorSlot = start
                    )
                    val outcome = machine.controller().switchToPokemon(pids[target]) { machine.context() }
                    assertEquals("size=$size start=$start target=$target", TouchBattleOutcome.Accepted, outcome)
                    assertEquals(pids[target], machine.switchedToPid)
                }
            }
        }
    }

    @Test
    fun slotIdsThisMenuNeverShowsAbortWithoutAnyInput() = runBlocking {
        val pids = listOf(101L, 102L, 103L, 0L, 0L, 0L)
        // 3..5 are empty here, 6 is CONFIRM (never in a battle switch menu), 0xFF is s8 -1.
        for (slot in listOf(-1, 3, 4, 5, 6, 8, 0xFF)) {
            val machine = FakeGbaBattleMachine(
                uiState = BattleUiState.PARTY_MENU, partyPids = pids,
                partyAliveMask = pids.map { it != 0L }, partyMenuCursorSlot = slot
            )
            val outcome = machine.controller().switchToPokemon(102L) { machine.context() }
            assertEquals(TouchBattleOutcome.Aborted("Party menu cursor slot out of range: $slot"), outcome)
            assertTrue("slot=$slot", machine.recordedButtons.isEmpty())
        }
    }

    @Test
    fun partyCursorJumpOrOutsideMoveAbortsBeforeConfirming() = runBlocking {
        val pids = List(6) { 100L + it }
        fun machine() = FakeGbaBattleMachine(
            uiState = BattleUiState.PARTY_MENU, partyPids = pids,
            partyAliveMask = List(6) { true }, partyMenuCursorSlot = 1
        )
        for (landing in listOf(0, 3, 4, 5, 7)) {
            val jumped = machine().apply { partyCursorMove = { _, _ -> landing } }
            val outcome = jumped.controller().switchToPokemon(103L) { jumped.context() }
            assertEquals(TouchBattleOutcome.Aborted("Party menu cursor moved from 1 to $landing instead of 2"), outcome)
            assertEquals(listOf(InputManager.BTN_DOWN), jumped.recordedButtons)
        }
        val nudged = machine().apply { onBeforeButton = { _, sent -> if (sent == 0) partyMenuCursorSlot = 4 } }
        assertEquals(
            TouchBattleOutcome.Aborted("Party menu cursor moved before the next step"),
            nudged.controller().switchToPokemon(103L) { nudged.context() }
        )
        assertTrue(nudged.recordedButtons.isEmpty())

        val emptiedBeforeDispatch = FakeGbaBattleMachine(
            uiState = BattleUiState.PARTY_MENU,
            partyPids = listOf(101L, 102L, 103L, 0L, 0L, 0L),
            partyAliveMask = listOf(true, true, true, false, false, false),
            partyMenuCursorSlot = 1
        ).apply {
            onBeforeButton = { _, sent ->
                if (sent == 0) partyPids = listOf(101L, 0L, 103L, 0L, 0L, 0L)
            }
        }
        assertEquals(
            TouchBattleOutcome.Aborted("Party menu cursor is on an empty slot: 1"),
            emptiedBeforeDispatch.controller().switchToPokemon(103L) { emptiedBeforeDispatch.context() }
        )
        assertTrue(emptiedBeforeDispatch.recordedButtons.isEmpty())
    }
}
