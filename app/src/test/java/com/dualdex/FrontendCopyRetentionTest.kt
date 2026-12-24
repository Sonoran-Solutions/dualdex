package com.dualdex

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException

/**
 * The coordinator is what [FrontendCopyViewModel] retains across activity recreation, so "a
 * recreated activity" here is simply a second caller of the same coordinator.
 */
class FrontendCopyRetentionTest {

    private val uri = "content://frontend/roms/emerald.gba"
    private val otherUri = "content://frontend/roms/firered.gba"
    private val file = File("frontend_roms/emerald.gba")

    @Test
    fun startsIdleAndBeginsACopyForANewReference() {
        val copies = FrontendCopyCoordinator()
        assertSame(CopyState.Idle, copies.state.value)
        assertNotNull(copies.begin(uri))
        assertEquals(CopyState.InProgress(uri), copies.state.value)
    }

    @Test
    fun recreationMidCopyDoesNotStartADuplicateCopy() {
        val copies = FrontendCopyCoordinator()
        val ticket = copies.begin(uri)!!

        // The recreated activity resolves the same intent again.
        assertNull(copies.begin(uri))
        assertNull(copies.begin("  $uri "))
        assertEquals(CopyState.InProgress(uri), copies.state.value)

        // The original copy still delivers.
        assertTrue(copies.complete(ticket, file, "emerald"))
        assertEquals(CopyState.Ready(uri, file, "emerald"), copies.state.value)
    }

    @Test
    fun copyThatFinishedDuringRecreationIsStillReadyForTheNewActivity() {
        val copies = FrontendCopyCoordinator()
        val ticket = copies.begin(uri)!!
        // No activity is observing when the copy completes.
        copies.complete(ticket, file, "emerald")

        // The new activity observes the cached result and does not copy again.
        val observed = copies.state.value
        assertEquals(CopyState.Ready(uri, file, "emerald"), observed)
        assertNull(copies.begin(uri))
    }

    @Test
    fun readyResultIsDeliveredOnce() {
        val copies = FrontendCopyCoordinator()
        copies.complete(copies.begin(uri)!!, file, "emerald")
        val delivered = copies.state.value

        copies.consume(delivered)
        assertSame(CopyState.Idle, copies.state.value)
        // Consuming the same stale result again changes nothing, even with a new copy running.
        copies.begin(otherUri)
        copies.consume(delivered)
        assertEquals(CopyState.InProgress(otherUri), copies.state.value)
    }

    @Test
    fun failureIsPublishedAndTheSameReferenceCanBeRetried() {
        val copies = FrontendCopyCoordinator()
        val error = IOException("disk full")
        assertTrue(copies.fail(copies.begin(uri)!!, error))
        assertEquals(CopyState.Failed(uri, error), copies.state.value)

        val retry = copies.begin(uri)
        assertNotNull(retry)
        assertEquals(CopyState.InProgress(uri), copies.state.value)
        assertTrue(copies.complete(retry!!, file, "emerald"))
    }

    @Test
    fun newIntentWithADifferentReferenceSupersedesTheInFlightCopy() {
        val copies = FrontendCopyCoordinator()
        val first = copies.begin(uri)!!
        val second = copies.begin(otherUri)
        assertNotNull(second)
        assertEquals(CopyState.InProgress(otherUri), copies.state.value)

        // The superseded copy finishing late (either way) is ignored.
        assertFalse(copies.complete(first, file, "emerald"))
        assertFalse(copies.fail(first, IOException("late")))
        assertEquals(CopyState.InProgress(otherUri), copies.state.value)

        val fireRed = File("frontend_roms/firered.gba")
        assertTrue(copies.complete(second!!, fireRed, "firered"))
        assertEquals(CopyState.Ready(otherUri, fireRed, "firered"), copies.state.value)
    }

    @Test
    fun newIntentWithADifferentReferenceReplacesAReadyResult() {
        val copies = FrontendCopyCoordinator()
        copies.complete(copies.begin(uri)!!, file, "emerald")
        assertNotNull(copies.begin(otherUri))
        assertEquals(CopyState.InProgress(otherUri), copies.state.value)
    }

    /** Mirrors FrontendLaunchActivity.onCreate: snapshot, then a collector that consumes at once. */
    private fun recreateObserving(copies: FrontendCopyCoordinator): Pair<Boolean, Int> {
        val shouldLaunch = FrontendLaunchPolicy.shouldResolveLaunchIntent(
            hasSavedState = true,
            stateBeforeObserving = copies.state.value
        )
        var delivered = 0
        when (val state = copies.state.value) {
            is CopyState.Ready, is CopyState.Failed -> { copies.consume(state); delivered++ }
            else -> Unit
        }
        return shouldLaunch to delivered
    }

    @Test
    fun readyResultConsumedOnAttachDoesNotTriggerASecondLaunch() {
        val copies = FrontendCopyCoordinator()
        copies.complete(copies.begin(uri)!!, file, "emerald")

        val (shouldLaunch, delivered) = recreateObserving(copies)
        assertEquals(1, delivered)
        // Consumption left the state Idle; deciding after it would have relaunched the intent.
        assertSame(CopyState.Idle, copies.state.value)
        assertFalse(shouldLaunch)
    }

    @Test
    fun failedResultConsumedOnAttachDoesNotTriggerASecondLaunch() {
        val copies = FrontendCopyCoordinator()
        copies.fail(copies.begin(uri)!!, IOException("denied"))

        val (shouldLaunch, delivered) = recreateObserving(copies)
        assertEquals(1, delivered)
        assertSame(CopyState.Idle, copies.state.value)
        assertFalse(shouldLaunch)
    }

    @Test
    fun launchIntentIsResolvedOnFirstCreateAndOnAnIdleRecreation() {
        assertTrue(FrontendLaunchPolicy.shouldResolveLaunchIntent(false, CopyState.Idle))
        // Process death: nothing in flight, so the intent is resolved again.
        assertTrue(FrontendLaunchPolicy.shouldResolveLaunchIntent(true, CopyState.Idle))
        // Mid-copy recreation: the surviving copy delivers instead.
        assertFalse(FrontendLaunchPolicy.shouldResolveLaunchIntent(true, CopyState.InProgress(uri)))
    }

    @Test
    fun aResultCannotBePublishedTwice() {
        val copies = FrontendCopyCoordinator()
        val ticket = copies.begin(uri)!!
        assertTrue(copies.complete(ticket, file, "emerald"))
        assertFalse(copies.fail(ticket, IOException("late")))
        assertEquals(CopyState.Ready(uri, file, "emerald"), copies.state.value)
    }
}
