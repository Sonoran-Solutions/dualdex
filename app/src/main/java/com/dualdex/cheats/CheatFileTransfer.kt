package com.dualdex.cheats

import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Text of a picked cheat file, waiting for the Cheats screen to preview it for [romSha256]. */
data class PendingCheatImport(val romSha256: String, val text: String)

/**
 * Cheat file imports and exports, retained with the emulation session: a picker can outlive the
 * activity that opened it, and a slow document provider can outlive both.
 *
 * The activity only lends its two pickers, and takes them back in `onDestroy`. The stream openers
 * passed to [onImportPicked] and [onExportPicked] run later on [io], so they must use the
 * application's resolver and never capture an activity. Results are held until something attached
 * collects them.
 */
class CheatFileTransfer(
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO
) {
    /** Null while no activity can show a picker. The export picker takes a suggested file name. */
    @Volatile var showImportPicker: (() -> Unit)? = null
    @Volatile var showExportPicker: ((String) -> Unit)? = null

    private val lock = Any()
    private var importRomSha: String? = null
    private var exportText: String? = null
    /** Increases with every picked import; only the newest may publish, however slow the others are. */
    private var importToken = 0L
    private var importJob: Job? = null

    private val _pendingImport = MutableStateFlow<PendingCheatImport?>(null)
    val pendingImport: StateFlow<PendingCheatImport?> = _pendingImport.asStateFlow()

    private val _messages = MutableStateFlow<List<String>>(emptyList())
    /** Outcomes the user has not seen yet; show what [takeMessages] returns. */
    val messages: StateFlow<List<String>> = _messages.asStateFlow()

    /** [romSha256] is the ROM the import is for, whatever is loaded when the file is ready. */
    fun requestImport(romSha256: String) {
        val show = showImportPicker ?: return
        synchronized(lock) { importRomSha = romSha256 }
        show()
    }

    fun requestExport(fileName: String, text: String) {
        val show = showExportPicker ?: return
        synchronized(lock) { exportText = text }
        show(fileName)
    }

    /** [open] is null when the picker was cancelled. */
    fun onImportPicked(open: (() -> InputStream?)?) {
        synchronized(lock) {
            val sha = importRomSha
            importRomSha = null
            if (open == null) return
            if (sha == null) return report("The import was interrupted. Try again.")
            val token = ++importToken
            importJob?.cancel()
            importJob = scope.launch(io) {
                val text = runCatching { open()?.use(CheatExchange::readBounded) }.getOrNull()
                synchronized(lock) {
                    if (token != importToken) return@launch
                    if (text != null) _pendingImport.value = PendingCheatImport(sha, text)
                    else report(
                        "Could not read that file as cheat text (maximum ${CheatExchange.MAX_FILE_BYTES / 1024} KiB)."
                    )
                }
            }
        }
    }

    /** [open] is null when the picker was cancelled. Each export owns its text and its own outcome, so
     * a newer one neither cancels an unfinished write nor is affected by it. */
    fun onExportPicked(open: (() -> OutputStream?)?) {
        val text = synchronized(lock) { exportText.also { exportText = null } }
        if (open == null) return
        if (text == null) return report("The export was interrupted, so the new file is empty. Try again.")
        scope.launch(io) {
            val written = runCatching { open()!!.use { it.write(text.encodeToByteArray()) } }.isSuccess
            report(if (written) "Cheats exported." else "Cheat export failed. Try again.")
        }
    }

    /** True for exactly one caller, and never discards an import newer than [pending]. */
    fun takeImport(pending: PendingCheatImport): Boolean = _pendingImport.compareAndSet(pending, null)

    /** Returns each outcome once. */
    fun takeMessages(): List<String> = _messages.getAndUpdate { emptyList() }

    private fun report(message: String) = _messages.update { it + message }
}
