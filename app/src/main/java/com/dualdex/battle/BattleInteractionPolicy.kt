package com.dualdex.battle

import com.dualdex.romhack.RomHackProfile
import com.dualdex.romhack.RuntimeRomTrust

/**
 * Single, deterministic authorization point for battle input.
 *
 * A setting is only user permission. It cannot establish that the loaded ROM or its battle
 * UI is safe to control.
 */
object BattleInteractionPolicy {

    /** Reported by the policy and by [VanillaTouchBattleController] for the same condition. */
    const val RA_HARDCORE_BLOCK_REASON = "Blocked by RetroAchievements Hardcore mode"

    /** ROM/profile capability only. It says nothing about Hardcore: [evaluate] and the controller do. */
    fun isInteractiveVerified(
        profile: RomHackProfile,
        runtimeTrust: RuntimeRomTrust?
    ): Boolean {
        return runtimeTrust?.exactRuntimeVerified == true &&
                profile.sha256Hashes.any { it.equals(runtimeTrust.activeRomSha256, ignoreCase = true) } &&
                profile.battleUiVerified &&
                profile.commandCursorVerified &&
                profile.moveCursorVerified &&
                profile.moveSelectionVerified
    }

    /**
     * [raHardcoreActive] is the Hardcore kill switch: while true no capability is granted and no input
     * is accepted, whatever [userEnabled] or the profile says. Read-only battle state stays available.
     */
    fun evaluate(
        profile: RomHackProfile,
        runtimeTrust: RuntimeRomTrust?,
        userEnabled: Boolean,
        inBattle: Boolean,
        uiState: BattleUiState,
        selectedActionIndex: Int? = null,
        selectedMoveIndex: Int? = null,
        selectedPartySlot: Int? = null,
        battlerIndex: Int? = null,
        playerBattlerCount: Int? = null,
        raHardcoreActive: Boolean = false
    ): BattleUiSnapshot {
        val exactRuntimeVerified = runtimeTrust?.exactRuntimeVerified == true &&
            profile.sha256Hashes.any { it.equals(runtimeTrust.activeRomSha256, ignoreCase = true) }
        val baseUiVerified = exactRuntimeVerified && profile.battleUiVerified
        val selectMoveVerified = baseUiVerified && profile.commandCursorVerified &&
            profile.moveCursorVerified && profile.moveSelectionVerified
        // Party switching additionally requires an observed action submenu.  Do not infer that
        // SHIFT is the first party action until a ROM-specific reader proves it.
        val switchPokemonVerified = baseUiVerified && profile.commandCursorVerified &&
            profile.partyCursorVerified && profile.partySwitchVerified && profile.partyActionMenuVerified
        val permissionGranted = !raHardcoreActive && userEnabled &&
            (selectMoveVerified || switchPokemonVerified)
        val capabilities = BattleInteractionCapabilities(
            readBattleState = baseUiVerified,
            readCommandCursor = baseUiVerified && profile.commandCursorVerified,
            readMoveCursor = baseUiVerified && profile.moveCursorVerified,
            readPartyCursor = baseUiVerified && profile.partyCursorVerified,
            selectMove = permissionGranted && selectMoveVerified && playerBattlerCount == 1,
            switchPokemon = permissionGranted && switchPokemonVerified && playerBattlerCount == 1,
            confidence = if (baseUiVerified) DataConfidence.VERIFIED else DataConfidence.UNAVAILABLE
        )

        val stateIsInteractive = uiState == BattleUiState.COMMAND_MENU ||
                uiState == BattleUiState.MOVE_MENU ||
                uiState == BattleUiState.PARTY_MENU
        val cursorAvailable = when (uiState) {
            BattleUiState.COMMAND_MENU -> selectedActionIndex in 0..3
            BattleUiState.MOVE_MENU -> selectedMoveIndex in 0..3
            BattleUiState.PARTY_MENU -> selectedPartySlot in 0..5
            else -> false
        }
        val stateCapability = when (uiState) {
            BattleUiState.MOVE_MENU -> capabilities.selectMove
            BattleUiState.PARTY_MENU -> capabilities.switchPokemon
            BattleUiState.COMMAND_MENU -> capabilities.isInteractiveSupported
            else -> false
        }
        val isInputAccepted = stateCapability && inBattle && stateIsInteractive && cursorAvailable
        val stateConfidence = if (baseUiVerified && inBattle && stateIsInteractive) {
            DataConfidence.VERIFIED
        } else {
            DataConfidence.UNAVAILABLE
        }

        val readOnlyReason = when {
            !exactRuntimeVerified -> "Read-only: ROM/profile is not exact-verified."
            !baseUiVerified -> "Read-only: verified battle UI readers are unavailable."
            raHardcoreActive -> "Read-only: $RA_HARDCORE_BLOCK_REASON."
            !inBattle -> "Read-only: no active battle detected."
            (selectMoveVerified || switchPokemonVerified) && (playerBattlerCount ?: 0) > 1 -> "Read-only: move selection requires a verified singles battle."
            !stateIsInteractive -> "Read-only: battle UI state is unknown or transitioning."
            !cursorAvailable -> "Read-only: battle menu cursor state is unavailable."
            (selectMoveVerified || switchPokemonVerified) && playerBattlerCount != 1 -> "Read-only: move selection requires a verified singles battle."
            !userEnabled -> "Read-only: touch battle controls are disabled in Settings."
            else -> null
        }

        return BattleUiSnapshot(
            state = uiState,
            selectedActionIndex = selectedActionIndex,
            selectedMoveIndex = selectedMoveIndex,
            selectedPartySlot = selectedPartySlot,
            battlerIndex = battlerIndex,
            playerBattlerCount = playerBattlerCount,
            stateConfidence = stateConfidence,
            isInputAccepted = isInputAccepted,
            capabilities = capabilities,
            readOnlyReason = readOnlyReason
        )
    }
}
