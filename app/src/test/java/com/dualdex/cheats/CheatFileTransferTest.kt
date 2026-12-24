package com.dualdex.cheats

import com.dualdex.EmulationSessionHolder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.lang.ref.WeakReference
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** ROM-free: a fake activity lends its pickers to the session's transfer exactly as MainActivity does. */
class CheatFileTransferTest {
    private val sha = "1".repeat(64)
    private val otherSha = "2".repeat(64)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val transfer = CheatFileTransfer(scope)

    @After fun tearDown() = scope.cancel()

    private class FakeActivity(private val transfer: CheatFileTransfer) {
        var importPickers = 0
        val exportNames = mutableListOf<String>()
        fun create() {
            transfer.showImportPicker = { importPickers++ }
            transfer.showExportPicker = { exportNames += it }
        }
        fun destroy() {
            transfer.showImportPicker = null
            transfer.showExportPicker = null
        }
    }

    /** A provider that delivers nothing until released, however long that takes. */
    private class SlowInput(text: String) : InputStream() {
        private val bytes = text.toByteArray().inputStream()
        val reading = CountDownLatch(1)
        val release = CountDownLatch(1)
        val closed = CountDownLatch(1)
        override fun read(): Int = error("bulk reads only")
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            reading.countDown()
            check(release.await(10, TimeUnit.SECONDS))
            return bytes.read(b, off, len)
        }
        override fun close() = closed.countDown()
    }

    private fun <T : Any> await(what: String, poll: () -> T?): T {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (System.nanoTime() < deadline) poll()?.let { return it } ?: Thread.sleep(2)
        throw AssertionError("timed out waiting for $what")
    }
    private fun awaitImport() = await("import") { transfer.pendingImport.value }
    private fun awaitMessage() = await("message") { transfer.takeMessages().takeIf { it.isNotEmpty() } }

    @Test fun pendingImportAndExportSurviveActivityRecreationWhileThePickerIsOpen() {
        // The holder is what AndroidX retains, so state kept anywhere else would be lost here.
        val holder = EmulationSessionHolder()
        val retained = holder.companionViewModel.cheatFileTransfer
        try {
            val first = FakeActivity(retained).apply { create() }
            retained.requestImport(sha)
            retained.requestExport("game.cht", "cheats = 0 \u3042")
            assertEquals(1, first.importPickers)
            assertEquals(listOf("game.cht"), first.exportNames)
            first.destroy()
            FakeActivity(holder.companionViewModel.cheatFileTransfer).create()

            retained.onImportPicked { "82025840 0044".byteInputStream() }
            val file = ByteArrayOutputStream()
            retained.onExportPicked { file }
            assertEquals(PendingCheatImport(sha, "82025840 0044"),
                await("import") { retained.pendingImport.value })
            assertEquals(listOf("Cheats exported."),
                await("message") { retained.takeMessages().takeIf { it.isNotEmpty() } })
            assertEquals("cheats = 0 \u3042", file.toByteArray().decodeToString())
        } finally { holder.companionViewModel.close() }
    }

    @Test fun slowProviderNeitherRetainsADestroyedActivityNorLosesItsResult() {
        val input = SlowInput("82025840 0044")
        fun startAndDestroy(): WeakReference<FakeActivity> {
            val activity = FakeActivity(transfer).apply { create() }
            transfer.requestImport(sha)
            transfer.onImportPicked { input }
            assertTrue(input.reading.await(10, TimeUnit.SECONDS))
            activity.destroy()
            return WeakReference(activity)
        }
        val destroyed = startAndDestroy()
        await("destroyed activity to be collected while the read is blocked") {
            System.gc()
            true.takeIf { destroyed.get() == null }
        }
        assertNull(transfer.pendingImport.value)
        input.release.countDown()
        // Nothing is attached: the result waits for the next screen, which gets it exactly once.
        val pending = awaitImport()
        assertEquals(sha, pending.romSha256)
        assertTrue(input.closed.await(10, TimeUnit.SECONDS))
        assertTrue(transfer.takeImport(pending))
        assertFalse(transfer.takeImport(pending))
        assertNull(transfer.pendingImport.value)
    }

    @Test fun slowExportFinishesAfterTheActivityIsGoneAndReportsOnce() {
        val writing = CountDownLatch(1)
        val release = CountDownLatch(1)
        val file = ByteArrayOutputStream()
        val slow = object : OutputStream() {
            override fun write(b: Int) = error("bulk writes only")
            override fun write(b: ByteArray, off: Int, len: Int) {
                writing.countDown()
                check(release.await(10, TimeUnit.SECONDS))
                file.write(b, off, len)
            }
        }
        val activity = FakeActivity(transfer).apply { create() }
        transfer.requestExport("a.cht", "first")
        transfer.onExportPicked { slow }
        assertTrue(writing.await(10, TimeUnit.SECONDS))
        activity.destroy()
        FakeActivity(transfer).create()

        // A newer export neither replaces the unfinished one's text nor hides its outcome.
        val second = ByteArrayOutputStream()
        transfer.requestExport("b.cht", "second")
        transfer.onExportPicked { second }
        assertEquals(listOf("Cheats exported."), awaitMessage())
        assertEquals("second", second.toString())
        release.countDown()
        assertEquals(listOf("Cheats exported."), awaitMessage())
        assertEquals("first", file.toString())
        assertTrue(transfer.takeMessages().isEmpty())
    }

    @Test fun staleImportNeverReplacesANewerOne() {
        FakeActivity(transfer).create()
        val slow = SlowInput("old")
        transfer.requestImport(sha)
        transfer.onImportPicked { slow }
        assertTrue(slow.reading.await(10, TimeUnit.SECONDS))
        transfer.requestImport(otherSha)
        transfer.onImportPicked { "new".byteInputStream() }
        val newer = awaitImport()
        assertEquals(PendingCheatImport(otherSha, "new"), newer)
        slow.release.countDown()
        assertTrue(slow.closed.await(10, TimeUnit.SECONDS))
        Thread.sleep(50) // Time for a wrong publication; a correct one never happens.
        assertEquals(newer, transfer.pendingImport.value)
        assertTrue(transfer.messages.value.isEmpty())
    }

    @Test fun cancelledInterruptedAndFailedTransfersAreReportedHonestly() {
        FakeActivity(transfer).create()
        transfer.requestImport(sha)
        transfer.onImportPicked(null)
        transfer.requestExport("a.cht", "text")
        transfer.onExportPicked(null)
        assertTrue(transfer.messages.value.isEmpty())

        // Cancelling cleared the pending state, so a result without a request has nothing to use.
        transfer.onImportPicked { throw AssertionError("must not open") }
        assertTrue(awaitMessage().single().contains("interrupted"))
        transfer.onExportPicked { throw AssertionError("must not open") }
        assertTrue(awaitMessage().single().contains("interrupted"))

        for (open in listOf<() -> InputStream?>(
            { null }, { throw IOException("gone") }, { throw SecurityException("revoked") },
            { ByteArray(CheatExchange.MAX_FILE_BYTES + 1).inputStream() }
        )) {
            transfer.requestImport(sha)
            transfer.onImportPicked(open)
            assertTrue(awaitMessage().single().contains("Could not read"))
        }
        transfer.requestExport("a.cht", "text")
        transfer.onExportPicked { null }
        assertTrue(awaitMessage().single().contains("failed"))
        assertNull(transfer.pendingImport.value)
    }

    @Test fun nothingIsPendingWhenNoActivityCanShowAPicker() {
        transfer.requestImport(sha)
        transfer.onImportPicked { throw AssertionError("must not open") }
        assertTrue(awaitMessage().single().contains("interrupted"))
    }
}
