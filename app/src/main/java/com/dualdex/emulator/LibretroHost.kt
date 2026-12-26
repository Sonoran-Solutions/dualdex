package com.dualdex.emulator

import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.pokemon.PlayerLocation
import com.dualdex.system.SystemId
import java.nio.ByteBuffer

/** `DualDexSystemId` value in `libretro_host.h`; null (not decided) lets the host use the file extension. */
internal val SystemId?.nativeId: Int
    get() = when (this) {
        null -> 0
        SystemId.GBA -> 1
        SystemId.GB -> 2
        SystemId.GBC -> 3
        SystemId.NDS -> 4
    }

/**
 * Never declare an `external fun` here `internal`: Kotlin mangles internal names on the JVM, so the
 * `Java_com_dualdex_emulator_LibretroHost_*` symbols in `dualdex_jni.c` would no longer resolve.
 */
object LibretroHost {
    init {
        try {
            System.loadLibrary("dualdex_native")
        } catch (_: UnsatisfiedLinkError) {
            // Expected in host JVM unit tests where dualdex_native is built for Android targets
        }
    }

    /** Replaces the loaded core when [coreLibPath] names another one; the same path keeps it. */
    external fun nativeLoadCore(coreLibPath: String): Boolean
    /** Drops the game and the core library, so a different core can be loaded. */
    external fun nativeUnloadCore()
    /**
     * Loads a game straight from its file, without a JVM copy. The host refuses relative or `..`
     * paths, symlinks, non-regular files, and images that are empty or over 512 MiB.
     */
    external fun nativeLoadGamePath(gamePath: String, systemId: Int): Boolean
    /** [systemId] is a [nativeId]; it becomes the active system before the core sees the ROM. */
    external fun nativeLoadRom(romPath: String, systemId: Int): Boolean
    /** Overrides a core option. Options the core reads at load time must be set before [nativeLoadRom]. */
    external fun nativeSetCoreOption(key: String, value: String): Boolean
    /** Directories the core may query; null reports none. */
    external fun nativeSetDirectories(systemDir: String?, saveDir: String?): Boolean
    external fun nativeUnloadRom(): Boolean
    /** Battery RAM alone; the `.sav` this cartridge writes is this followed by [nativeGetRtcSize]. */
    external fun nativeGetSaveRamSize(): Long
    /** RTC block of an MBC3 clock cartridge, else 0. */
    external fun nativeGetRtcSize(): Long
    /** True only when the loaded ROM is GBA by the core's own evidence as well as the frontend's. */
    external fun nativeIsGbaConfirmed(): Boolean
    external fun nativeGetSaveStateSize(): Long
    external fun nativeStepFrame()
    external fun nativeSetInputButtons(buttonMask: Int)
    /** `RETRO_DEVICE_POINTER` position in -0x7fff..0x7fff over the whole core frame. */
    external fun nativeSetPointer(x: Int, y: Int, pressed: Boolean)
    /** Blows into the NDS microphone while [active]. */
    external fun nativeSetMicActive(active: Boolean)
    external fun nativeSetLidClosed(closed: Boolean)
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
    /** Reads confirmed NDS main RAM; [address] is absolute, in `0x02000000 until 0x02400000`. */
    external fun nativeReadNdsMainRam(address: Int, out: ByteArray): Boolean
    external fun nativeGetMainStructAddress(gameId: Int): Int
    external fun nativeCleanup()

    external fun nativeSetRaHardcoreProtected(protectedSession: Boolean)
    external fun nativeRaLogin(username: ByteArray, secret: ByteArray, useToken: Boolean): Boolean
    external fun nativeRaLogout()
    external fun nativeRaHardcore(enabled: Boolean)
    external fun nativeRaLoadGame(md5: String, consoleId: Int)
    external fun nativeRaIdle()
    external fun nativeRaStatus(): IntArray
    external fun nativeRaUser(): Array<ByteArray>?
    external fun nativeRaNextRequest(): Array<ByteArray?>?
    external fun nativeRaComplete(id: Long, status: Int, body: ByteArray)
    external fun nativeRaGame(): Array<String?>?
    external fun nativeRaAchievements(): Array<String?>?
    external fun nativeRaNextUnlock(): Array<String?>?
}
