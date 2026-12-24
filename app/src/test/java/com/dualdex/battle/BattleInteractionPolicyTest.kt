package com.dualdex.battle

import com.dualdex.romhack.ProfileLoader
import com.dualdex.romhack.ProfileMatchMethod
import com.dualdex.romhack.RomCompatibility
import com.dualdex.romhack.RomHackProfile
import com.dualdex.romhack.RuntimeRomTrust
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class BattleInteractionPolicyTest {

    private val hash = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"

    private fun runtimeTrust(
        method: ProfileMatchMethod = ProfileMatchMethod.EXACT_SHA256,
        detectedSha: String = hash,
        activeSha: String = hash
    ) = RuntimeRomTrust(
        matchMethod = method,
        detectedSha256 = detectedSha,
        activeRomSha256 = activeSha,
        profileVerified = true,
        memoryLayoutVerified = true,
        profileSha256Hashes = listOf(hash)
    )

    private fun profile(
        sha256Hashes: List<String> = listOf(hash),
        interactiveControlsVerified: Boolean = true,
        battleUiVerified: Boolean = true,
        cursorAndActionReadersVerified: Boolean = true
    ) = RomHackProfile(
        id = "test_firered",
        name = "Test FireRed",
        baseGame = "FireRed",
        gameId = 2,
        sha256Hashes = sha256Hashes,
        isVerified = true,
        memoryLayoutVerified = true,
        battleUiVerified = battleUiVerified,
        interactiveControlsVerified = interactiveControlsVerified,
        commandCursorVerified = cursorAndActionReadersVerified,
        moveCursorVerified = cursorAndActionReadersVerified,
        partyCursorVerified = cursorAndActionReadersVerified,
        moveSelectionVerified = cursorAndActionReadersVerified,
        partySwitchVerified = cursorAndActionReadersVerified,
        partyActionMenuVerified = cursorAndActionReadersVerified
    )

    private fun evaluate(
        profile: RomHackProfile,
        runtimeTrust: RuntimeRomTrust? = runtimeTrust(),
        userEnabled: Boolean = true,
        state: BattleUiState = BattleUiState.COMMAND_MENU,
        commandCursor: Int? = 1,
        moveCursor: Int? = null,
        partyCursor: Int? = null,
        players: Int? = 1,
        hardcore: Boolean = false
    ) = BattleInteractionPolicy.evaluate(
        profile = profile,
        runtimeTrust = runtimeTrust,
        userEnabled = userEnabled,
        inBattle = true,
        uiState = state,
        selectedActionIndex = commandCursor,
        selectedMoveIndex = moveCursor,
        selectedPartySlot = partyCursor,
        playerBattlerCount = players,
        raHardcoreActive = hardcore
    )

    @Test
    fun userSettingCannotAuthorizeUnverifiedProfile() {
        val snapshot = evaluate(profile(battleUiVerified = false))

        assertFalse(snapshot.capabilities.isInteractiveSupported)
        assertFalse(snapshot.isInputAccepted)
        assertEquals(DataConfidence.UNAVAILABLE, snapshot.stateConfidence)
    }

    @Test
    fun shaMismatchCannotAuthorizeInteraction() {
        val snapshot = evaluate(profile(sha256Hashes = listOf("fedcba9876543210fedcba9876543210")))

        assertFalse(snapshot.capabilities.isInteractiveSupported)
        assertFalse(snapshot.isInputAccepted)
    }

    @Test
    fun granularCursorVerificationIsRequired() {
        val snapshot = evaluate(profile(interactiveControlsVerified = true, cursorAndActionReadersVerified = false))

        assertFalse(snapshot.capabilities.isInteractiveSupported)
        assertFalse(snapshot.isInputAccepted)
    }

    @Test
    fun userSettingOffDisablesFullyVerifiedCapability() {
        val snapshot = evaluate(profile(), userEnabled = false)

        assertFalse(snapshot.capabilities.isInteractiveSupported)
        assertFalse(snapshot.isInputAccepted)
        // Trust comes from verified ROM/profile state, never from the preference.
        assertEquals(DataConfidence.VERIFIED, snapshot.stateConfidence)
        assertEquals("Read-only: touch battle controls are disabled in Settings.", snapshot.readOnlyReason)
    }

    @Test
    fun structuralBlockersTakePriorityOverDisabledPreference() {
        assertEquals(
            "Read-only: verified battle UI readers are unavailable.",
            evaluate(profile(battleUiVerified = false), userEnabled = false).readOnlyReason
        )
        assertEquals(
            "Read-only: ROM/profile is not exact-verified.",
            evaluate(profile(), runtimeTrust = runtimeTrust(method = ProfileMatchMethod.FILENAME_KEYWORD), userEnabled = false).readOnlyReason
        )
    }

    @Test
    fun verifiedInteractiveProfileReportsUnknownUiBeforePreference() {
        assertEquals(
            "Read-only: battle UI state is unknown or transitioning.",
            evaluate(profile(), userEnabled = true, state = BattleUiState.UNKNOWN).readOnlyReason
        )
        assertEquals(
            "Read-only: battle menu cursor state is unavailable.",
            evaluate(profile(), userEnabled = true, commandCursor = null).readOnlyReason
        )
    }

    @Test
    fun fullyVerifiedProfileStillNeedsObservedCursorForInput() {
        val snapshot = evaluate(profile(), commandCursor = null)

        assertTrue(snapshot.capabilities.isInteractiveSupported)
        assertFalse(snapshot.isInputAccepted)
        assertFalse(snapshot.inputSafe)
        assertNull(snapshot.selectedActionIndex)
        assertEquals("Read-only: battle menu cursor state is unavailable.", snapshot.readOnlyReason)
    }

    @Test
    fun unknownNativeStateRemainsUnknownAndRejectsInput() {
        val snapshot = evaluate(profile(), state = BattleUiState.UNKNOWN)

        assertEquals(BattleUiState.UNKNOWN, snapshot.state)
        assertFalse(snapshot.isInputAccepted)
        assertFalse(snapshot.inputSafe)
    }

    @Test
    fun preferenceNeverUpgradesConfidence() {
        val snapshot = evaluate(
            profile(battleUiVerified = false, interactiveControlsVerified = false),
            userEnabled = true
        )

        assertEquals(DataConfidence.UNAVAILABLE, snapshot.stateConfidence)
        assertFalse(snapshot.capabilities.isInteractiveSupported)
    }

    @Test
    fun nativeCodeMappingHasNoCommandMenuFallback() {
        assertEquals(BattleUiState.UNKNOWN, BattleUiState.fromNativeCode(0))
        assertEquals(BattleUiState.UNKNOWN, BattleUiState.fromNativeCode(5))
        assertEquals(BattleUiState.UNKNOWN, BattleUiState.fromNativeCode(999))
        assertEquals(BattleUiState.TARGET_SELECT, BattleUiState.fromNativeCode(6))
        assertEquals(BattleUiState.TURN_RUNNING, BattleUiSnapshot.fromNativePacked(7).state)
        assertEquals(BattleUiState.SELECTION_MESSAGE, BattleUiSnapshot.fromNativePacked(8).state)
        val message = evaluate(profile(), state = BattleUiState.SELECTION_MESSAGE, moveCursor = 2, players = 1)
        assertFalse("a game message is never an input target", message.inputSafe)
    }

    @Test fun moveSelectionRequiresObservedSinglesEvenWithEveryFlagVerified() {
        val movesOnly = profile().copy(partySwitchVerified = false)
        for (count in listOf(null, 0, 2, 4)) {
            val ui = evaluate(movesOnly, state = BattleUiState.MOVE_MENU, moveCursor = 2, players = count)
            assertFalse(ui.capabilities.selectMove)
            assertFalse(ui.inputSafe)
            assertEquals("Read-only: move selection requires a verified singles battle.", ui.readOnlyReason)
        }
        assertTrue(evaluate(movesOnly, state = BattleUiState.MOVE_MENU, moveCursor = 2).inputSafe)
    }

    @Test fun doublesReasonPrecedesUnknownMenuStateEvenWithPartyVerification() {
        val ui = evaluate(profile(), state = BattleUiState.UNKNOWN, players = 2)
        assertFalse(ui.inputSafe)
        assertFalse(ui.capabilities.selectMove)
        assertEquals("Read-only: move selection requires a verified singles battle.", ui.readOnlyReason)
    }

    @Test fun packedCursorsFeedAuthorizationAndInvalidValuesStayUnavailable() {
        val raw = BattleUiSnapshot.fromNativePacked(2 or (2 shl 4) or (4 shl 8) or (3 shl 12) or (1 shl 16))
        assertEquals(1, raw.battlerIndex)
        assertEquals(3, raw.selectedActionIndex)
        assertEquals(2, raw.selectedMoveIndex)
        val authorized = evaluate(profile(), state = raw.state, commandCursor = raw.selectedActionIndex,
            moveCursor = raw.selectedMoveIndex, players = raw.playerBattlerCount)
        assertTrue(authorized.inputSafe)
        assertEquals(2, authorized.selectedMoveIndex)
        for (sentinel in listOf(0, 5, 7)) {
            val invalid = BattleUiSnapshot.fromNativePacked(2 or (sentinel shl 12))
            assertNull(invalid.selectedMoveIndex)
        }
        assertFalse(evaluate(profile(), state = BattleUiState.MOVE_MENU, moveCursor = 4).inputSafe)
        assertFalse(evaluate(profile(), commandCursor = -1).inputSafe)
    }

    @Test fun falseMoveVerificationFlagsKeepTilesReadOnlyWithValidCursors() {
        val disabled = profile(battleUiVerified = false, cursorAndActionReadersVerified = false)
        val ui = evaluate(disabled, state = BattleUiState.MOVE_MENU, moveCursor = 3)
        assertFalse(ui.capabilities.selectMove)
        assertFalse(ui.inputSafe)
    }

    @Test
    fun onlyExactShaMatchCanEstablishRuntimeTrust() {
        ProfileMatchMethod.entries.filterNot { it == ProfileMatchMethod.EXACT_SHA256 }.forEach { method ->
            assertFalse("$method must not establish runtime trust", runtimeTrust(method = method).exactRuntimeVerified)
        }
        assertTrue(runtimeTrust().exactRuntimeVerified)
        assertFalse(runtimeTrust(detectedSha = "different").exactRuntimeVerified)
    }

    @Test
    fun genericInteractiveFlagCannotEnableCapabilities() {
        val snapshot = evaluate(profile(cursorAndActionReadersVerified = false), runtimeTrust = runtimeTrust())
        assertFalse(snapshot.capabilities.selectMove)
        assertFalse(snapshot.capabilities.switchPokemon)
        assertFalse(snapshot.inputSafe)
    }

    @Test
    fun presenceStabilizerRejectsSingleFrameNoiseAndRetainsUnknownState() {
        val stabilizer = BattlePresenceStabilizer()
        assertFalse(stabilizer.update(BattlePresence.OBSERVED))
        assertTrue(stabilizer.update(BattlePresence.OBSERVED))
        assertTrue(stabilizer.update(BattlePresence.NOT_OBSERVED))
        assertTrue(stabilizer.update(BattlePresence.UNKNOWN))
        assertTrue(stabilizer.update(BattlePresence.NOT_OBSERVED))
        assertFalse(stabilizer.update(BattlePresence.NOT_OBSERVED))
    }

    // ---- the seven vanilla/in-place Gen III profiles and Heart & Soul, as shipped ----------------

    private val bundledGames = listOf(
        "vanilla_firered", "vanilla_leafgreen", "vanilla_emerald", "vanilla_ruby", "vanilla_sapphire",
        "emerald_legacy", "emerald_kaizo", "heart_and_soul"
    )

    private fun bundled(id: String): RomHackProfile {
        val file = generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
            .map { File(it, "app/src/main/assets/profiles/$id.json") }
            .first { it.isFile }
        return ProfileLoader.parseProfile(file.readText())
    }

    /** [base] as shipped, and with every reader and control flag promoted, so no flag hides a gap. */
    private fun postures(base: RomHackProfile) = listOf(
        base,
        base.copy(
            battleUiVerified = true, interactiveControlsVerified = true, commandCursorVerified = true,
            moveCursorVerified = true, partyCursorVerified = true, moveSelectionVerified = true,
            partySwitchVerified = true, partyActionMenuVerified = true
        )
    )

    private fun evaluateBundled(profile: RomHackProfile, state: BattleUiState, players: Int?, hardcore: Boolean) =
        profile.sha256Hashes.first().let { sha ->
            evaluate(
                profile, RuntimeRomTrust.from(RomCompatibility.verified(profile, sha), sha), state = state,
                commandCursor = 0, moveCursor = 0, partyCursor = 0, players = players, hardcore = hardcore
            )
        }

    @Test
    fun hardcoreBlocksAllInputForEveryBundledGameAndState() {
        for (id in bundledGames) for (profile in postures(bundled(id))) for (state in BattleUiState.values()) {
            for (players in listOf(null, 0, 1, 2, 4)) {
                val label = "$id $state players=$players"
                val snapshot = evaluateBundled(profile, state, players, hardcore = true)
                assertFalse(label, snapshot.capabilities.selectMove)
                assertFalse(label, snapshot.capabilities.switchPokemon)
                assertFalse(label, snapshot.capabilities.isInteractiveSupported)
                assertFalse(label, snapshot.isInputAccepted)
                assertFalse(label, snapshot.inputSafe)
                assertTrue("$label keeps read-only state", snapshot.capabilities.readBattleState)
                assertEquals(label, "Read-only: Blocked by RetroAchievements Hardcore mode.", snapshot.readOnlyReason)
            }
        }
    }

    @Test
    fun everyBundledGameAcceptsInputOnlyInASingleBattleInteractiveMenu() {
        val interactive = setOf(BattleUiState.COMMAND_MENU, BattleUiState.MOVE_MENU, BattleUiState.PARTY_MENU)
        for (id in bundledGames) {
            val (shipped, promoted) = postures(bundled(id))
            for (state in BattleUiState.values()) for (players in listOf(null, 0, 1, 2, 4)) {
                val label = "$id $state players=$players"
                val full = evaluateBundled(promoted, state, players, hardcore = false)
                assertEquals(label, state in interactive && players == 1, full.isInputAccepted)
                assertEquals(label, players == 1, full.capabilities.isInteractiveSupported)
                if (players != 1) assertNotNull(label, full.readOnlyReason)
                // As shipped, a game only gains what its own evidence flags already claim.
                val actual = evaluateBundled(shipped, state, players, hardcore = false)
                if (actual.isInputAccepted) assertTrue(label, shipped.moveSelectionVerified && full.isInputAccepted)
            }
        }
    }
}
