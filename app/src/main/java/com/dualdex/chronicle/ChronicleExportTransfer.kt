package com.dualdex.chronicle

import java.io.OutputStream
import java.util.concurrent.atomic.AtomicReference

/**
 * Carries one finished export from the companion UI to the system "save as" picker and back.
 *
 * It lives on the retained session, so a rotation while the picker is open keeps the content. The
 * only activity-bound member is [launchPicker]; the activity binds it in `onCreate` and clears it
 * in `onDestroy`.
 *
 * One export at a time: it occupies the transfer from [request] until it is written, has failed or
 * was cancelled. After a successful [take] the caller must call [write] or [cancel]. Main thread
 * only, except [write].
 */
class ChronicleExportTransfer {
    enum class RequestResult {
        LAUNCHED,

        /** An earlier export is still waiting for its picker or being written; it is left untouched. */
        BUSY,
        UNAVAILABLE
    }

    class Pending(val format: ChronicleExportFormat, val content: String)

    /** Opens the picker for a format and suggested file name. */
    var launchPicker: ((ChronicleExportFormat, String) -> Unit)? = null

    /** The export occupying this transfer; released by the writing thread, hence atomic. */
    private val active = AtomicReference<Pending?>()

    /** Whether the picker for [active] has already answered. */
    private var taken = false

    /** Opens the picker for [content]. Keeps [content] only if the result is [RequestResult.LAUNCHED]. */
    fun request(format: ChronicleExportFormat, fileName: String, content: String): RequestResult {
        if (active.get() != null) return RequestResult.BUSY
        val launch = launchPicker ?: return RequestResult.UNAVAILABLE
        active.set(Pending(format, content))
        taken = false
        return try {
            launch(format, fileName)
            RequestResult.LAUNCHED
        } catch (_: RuntimeException) {
            // E.g. ActivityNotFoundException: no document provider on this device.
            active.set(null)
            RequestResult.UNAVAILABLE
        }
    }

    /**
     * Hands out the export awaiting a [format] result, exactly once. `null` if there is none, e.g.
     * because the process died while the picker was open. The transfer stays busy until the result
     * was passed to [write] or [cancel].
     */
    fun take(format: ChronicleExportFormat): Pending? =
        active.get()?.takeIf { !taken && it.format == format }?.also { taken = true }

    /** Drops [export] without writing it, because the user closed the picker. */
    fun cancel(export: Pending) = release(export)

    /**
     * Writes [export] to the document opened by [open]; `false` on any failure. Blocks, and frees the
     * transfer for the next export only once the document is closed.
     */
    fun write(export: Pending, open: () -> OutputStream?): Boolean = try {
        val stream = open()
        stream?.use { ChronicleFileWriter.writeToStream(it, export.content) }
        stream != null
    } catch (_: java.io.IOException) {
        false
    } catch (_: RuntimeException) {
        // Providers signal revoked grants and missing documents with unchecked exceptions.
        false
    } finally {
        release(export)
    }

    /** A late call for an earlier export must not free the one that is running now. */
    private fun release(export: Pending) {
        active.compareAndSet(export, null)
    }
}
