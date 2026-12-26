package com.dualdex.emulator

import com.dualdex.system.SystemId

interface LibretroCoreBridge {
    fun loadCore(coreLibPath: String): Boolean = true
    fun loadRom(romPath: String): Boolean = true
    fun loadRom(romPath: String, system: SystemId?): Boolean = loadRom(romPath)
    /** Streaming load used for systems whose images are too large to copy; see [LibretroHost.nativeLoadGamePath]. */
    fun loadGamePath(gamePath: String, system: SystemId): Boolean = loadRom(gamePath, system)
    fun setCoreOption(key: String, value: String): Boolean = true
    fun setDirectories(systemDir: String?, saveDir: String?): Boolean = true
    fun unloadRom(): Boolean = true
    fun getSaveRamSize(): Long = 131072L
    fun getRtcSize(): Long = 0L
    /** Whether the core itself, not the ROM's file name, shows that it is emulating a GBA. */
    fun isGbaConfirmed(): Boolean = false
    fun getSaveStateSize(): Long = 262144L
    fun saveState(statePath: String): Boolean = true
    fun loadState(statePath: String): Boolean = true
    fun serializeStateBytes(): ByteArray? = null
    fun unserializeStateBytes(data: ByteArray): Boolean = false
    fun loadSaveRam(savePath: String): Boolean = true
    fun flushSaveRam(savePath: String): Boolean = true
    fun resetCore() {}
    fun setPointer(x: Int, y: Int, pressed: Boolean) {}
    fun setMicActive(active: Boolean) {}
    fun setLidClosed(closed: Boolean) {}
    fun readNdsMainRam(address: Int, out: ByteArray): Boolean = false
    fun stepFrame(): Boolean = true
    fun cheatReset() {}
    fun cheatSet(index: Int, enabled: Boolean, code: String) {}
}
