package com.dualdex.emulator

import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.pokemon.PlayerLocation
import java.nio.ByteBuffer

object LibretroHost {
    init {
        try {
            System.loadLibrary("dualdex_native")
        } catch (_: UnsatisfiedLinkError) {
            // Expected in host JVM unit tests where dualdex_native is built for Android targets
        }
    }

    external fun nativeLoadCore(coreLibPath: String): Boolean
    external fun nativeLoadRom(romPath: String): Boolean
    /** Overrides a core option until the core is cleaned up. The core sees the change on its next frame. */
    external fun nativeSetCoreOption(key: String, value: String): Boolean
    external fun nativeUnloadRom(): Boolean
    /** Battery RAM alone; the `.sav` this cartridge writes is this followed by [nativeGetRtcSize]. */
    external fun nativeGetSaveRamSize(): Long
    /** RTC block of an MBC3 clock cartridge, else 0. */
    external fun nativeGetRtcSize(): Long
    external fun nativeGetSaveStateSize(): Long
    external fun nativeStepFrame()
    external fun nativeSetInputButtons(buttonMask: Int)
    external fun nativeGetVideoFrame(directBuffer: ByteBuffer, outMetadata: IntArray): Boolean
    external fun nativeGetAudioSamples(outBuffer: ShortArray): Int
    external fun nativeClearAudio()
    external fun nativeSetTargetAudioSampleRate(rate: Int)
    external fun nativeGetOutputAudioSampleRate(): Int
    external fun nativeReadPartyFromCore(gameId: Int): Array<ParsedPokemon>?
    external fun nativeReadPcBoxFromCore(
        gameId: Int, boxIndex: Int, metadata: IntArray
    ): Array<ParsedPokemon?>?
    external fun nativeReadEnemyPartyFromCore(gameId: Int): Array<ParsedPokemon>?
    external fun nativeGetActiveBattlerSlot(gameId: Int): Int
    external fun nativeGetActiveEnemyBattlerSlot(gameId: Int): Int

    /**
     * Active-opponent resolution as an explicit tuple:
     * `[ActiveEnemyState code, opponent battler index, enemy party slot, opponent battler count, fainted]`.
     *
     * The state travels with the slot so `0` can never be mistaken for "unknown": only
     * `state == ACTIVE_ENEMY_SLOT` authorises a party slot.
     */
    external fun nativeResolveActiveEnemy(gameId: Int): IntArray?

    external fun nativeReadBattleStatStages(gameId: Int, battlerIndex: Int): IntArray?
    /** Packed battle menu tuple; decode with BattleUiSnapshot.fromNativePacked. */
    external fun nativeReadBattleUiState(gameId: Int): Int
    external fun nativeReadBattlePresence(gameId: Int): Int
    external fun nativeReadPlayerLocation(gameId: Int): PlayerLocation?

    /**
     * H&S 2.0.5 SaveBlock3.challengeSettings as a flat typed tuple; see
     * [com.dualdex.pokemon.hns.HnsChallengeSettingsSnapshot.fromNativeArray] for the layout.
     * A null/failed read is UNAVAILABLE; no default is ever substituted.
     */
    external fun nativeReadChallengeSettings(gameId: Int): IntArray?

    /**
     * H&S 2.0.5 live battler ability + effective types as a flat typed tuple; see
     * [com.dualdex.pokemon.hns.HnsBattlerRuntimeState.fromNativeArray] for the layout.
     * A null/failed read is UNAVAILABLE; doubles degrade to AMBIGUOUS with no ability named.
     */
    external fun nativeReadBattlerRuntimeState(gameId: Int, role: Int): IntArray?
    external fun nativeSaveState(statePath: String): Boolean
    external fun nativeLoadState(statePath: String): Boolean
    external fun nativeSerializeState(): ByteArray?
    external fun nativeUnserializeState(data: ByteArray): Boolean
    external fun nativeLoadSaveRam(savePath: String): Boolean
    external fun nativeFlushSaveRam(savePath: String): Boolean
    external fun nativeResetCore()
    external fun nativeGetTargetFps(): Double
    external fun nativeGetAudioSampleRate(): Double
    external fun nativeCheatReset()
    external fun nativeCheatSet(index: Int, enabled: Boolean, code: String)
    external fun nativeReadGbaMemory(address: Int, out: ByteArray): Boolean
    external fun nativeGetMainStructAddress(gameId: Int): Int
    external fun nativeCleanup()

    internal external fun nativeSetRaHardcoreProtected(protectedSession: Boolean)
    internal external fun nativeRaLogin(username: ByteArray, secret: ByteArray, useToken: Boolean): Boolean
    internal external fun nativeRaLogout()
    internal external fun nativeRaHardcore(enabled: Boolean)
    internal external fun nativeRaLoadGame(md5: String)
    internal external fun nativeRaIdle()
    internal external fun nativeRaStatus(): IntArray
    internal external fun nativeRaUser(): Array<ByteArray>?
    internal external fun nativeRaNextRequest(): Array<ByteArray?>?
    internal external fun nativeRaComplete(id: Long, status: Int, body: ByteArray)
    internal external fun nativeRaGame(): Array<String?>?
    internal external fun nativeRaAchievements(): Array<String?>?
    internal external fun nativeRaNextUnlock(): Array<String?>?
}
