package com.dualdex.cheats

/** Text of a picked cheat file, waiting for the Cheats screen to preview it for [romSha256]. */
data class PendingCheatImport(val romSha256: String, val text: String)

/** Set by MainActivity, which owns the system file pickers; null while no activity can show one. */
object CheatFileTransfer {
    /** Argument: SHA-256 of the ROM the import is for. */
    @Volatile var requestImport: ((String) -> Unit)? = null

    /** Arguments: suggested file name and the exported text. */
    @Volatile var requestExport: ((String, String) -> Unit)? = null
}
