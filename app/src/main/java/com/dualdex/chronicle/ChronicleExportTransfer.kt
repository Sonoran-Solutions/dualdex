package com.dualdex.chronicle

import java.io.OutputStream

/**
 * Carries one finished export from the companion UI to the system "save as" picker and back.
 *
 * It lives on the retained session, so a rotation while the picker is open keeps the content. The
 * only activity-bound member is [launchPicker]; the activity binds it in `onCreate` and clears it
 * in `onDestroy`. Main thread only, except [write].
 */
class ChronicleExportTransfer {
    enum class RequestResult {
        LAUNCHED,

        /** An earlier export is still waiting for its picker; that one is left untouched. */
        BUSY,
        UNAVAILABLE
    }

    data class Pending(val format: ChronicleExportFormat, val content: String)

    /** Opens the picker for a format and suggested file name. */
    var launchPicker: ((ChronicleExportFormat, String) -> Unit)? = null

    private var pending: Pending? = null

    /** Opens the picker for [content]. Keeps [content] only if the result is [RequestResult.LAUNCHED]. */
    fun request(format: ChronicleExportFormat, fileName: String, content: String): RequestResult {
        if (pending != null) return RequestResult.BUSY
        val launch = launchPicker ?: return RequestResult.UNAVAILABLE
        pending = Pending(format, content)
        return try {
            launch(format, fileName)
            RequestResult.LAUNCHED
        } catch (_: RuntimeException) {
            // E.g. ActivityNotFoundException: no document provider on this device.
            pending = null
            RequestResult.UNAVAILABLE
        }
    }

    /**
     * Consumes the export awaiting a [format] result, exactly once. `null` if there is none, e.g.
     * because the process died while the picker was open.
     */
    fun take(format: ChronicleExportFormat): Pending? =
        pending?.takeIf { it.format == format }?.also { pending = null }

    companion object {
        /** Writes [pending] to the document opened by [open]; `false` on any failure. */
        fun write(pending: Pending, open: () -> OutputStream?): Boolean = try {
            val stream = open()
            stream?.use { ChronicleFileWriter.writeToStream(it, pending.content) }
            stream != null
        } catch (_: java.io.IOException) {
            false
        } catch (_: RuntimeException) {
            // Providers signal revoked grants and missing documents with unchecked exceptions.
            false
        }
    }
}
