package com.dualdex.companion.ui

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class OwnerBoundActionTest {
    private val persistence = SupervisorJob()
    private val action = OwnerBoundAction(CoroutineScope(persistence + Dispatchers.IO))
    private fun owner() = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private fun awaitPersistence() = runBlocking { withTimeout(10_000) { persistence.children.forEach { it.join() } } }

    @Test fun detachedOwnerGetsNoCallbackButTheWorkFinishes() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        var persisted = false
        val callbacks = mutableListOf<String?>()
        val owner = owner()
        val delivery = action.run(owner, work = {
            started.countDown()
            check(release.await(10, TimeUnit.SECONDS))
            persisted = true
            "imported"
        }) { callbacks += it }
        assertTrue(started.await(10, TimeUnit.SECONDS))
        owner.cancel() // onDetachedFromWindow
        release.countDown()
        awaitPersistence()
        runBlocking { withTimeout(10_000) { delivery.join() } }
        assertTrue(persisted)
        assertEquals(emptyList<String?>(), callbacks)
    }

    @Test fun attachedOwnerGetsTheResultAndFailuresAsNull() {
        val callbacks = mutableListOf<String?>()
        val owner = owner()
        runBlocking {
            withTimeout(10_000) {
                action.run(owner, work = { "imported" }) { callbacks += it }.join()
                action.run<String>(owner, work = { throw IllegalStateException("disk") }) { callbacks += it }.join()
            }
        }
        assertEquals(listOf("imported", null), callbacks)
        assertFalse(persistence.isCancelled)
    }
}
