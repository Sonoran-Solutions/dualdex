package com.dualdex.calculator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

class CalcEngineHostHolderTest {
    /** Tracks the one slot the host keeps resident. */
    private class NativeContext {
        val loaded = AtomicReference<String?>(null)
        val misuse: MutableList<String> = Collections.synchronizedList(mutableListOf())

        fun host(beforeInit: () -> Unit = {}) = CalcEngineHost(
            loadBundle = { it.name },
            init = { id, bundle ->
                if (CalcEngine.valueOf(bundle).nativeId != id) misuse += "init $bundle in $id"
                beforeInit()
                if (!loaded.compareAndSet(null, bundle)) misuse += "init $bundle over ${loaded.get()}"
                true
            },
            evaluate = { id, request ->
                if (loaded.get()?.let { CalcEngine.valueOf(it).nativeId } != id) misuse += "evaluate $id"
                "${loaded.get()}:$request"
            },
            cleanup = { id ->
                if (loaded.getAndSet(null)?.let { CalcEngine.valueOf(it).nativeId } != id) misuse += "cleanup $id"
            }
        )
    }

    @Test
    fun concurrentInitializationPublishesOneHostAndRequestsReachTheirEngine() {
        repeat(20) {
            val native = NativeContext()
            val holder = CalcEngineHostHolder()
            val created = AtomicInteger()
            val start = CountDownLatch(1)
            val hosts = Collections.synchronizedSet(mutableSetOf<CalcEngineHost?>())
            val wrong = Collections.synchronizedList(mutableListOf<String?>())
            val threads = List(8) { index ->
                thread {
                    start.await()
                    // The pause keeps the window between "none yet" and "published" open for the others.
                    val ready = holder.initialize { created.incrementAndGet(); native.host { Thread.sleep(2) } }
                    if (!ready) wrong += "not initialized"
                    hosts += holder.current
                    val engine = if (index % 2 == 0) CalcEngine.DEFAULT else CalcEngine.GEN12
                    repeat(25) { n ->
                        val answer = holder.current?.calculate(engine, "$index-$n")
                        if (answer != "$engine:$index-$n") wrong += answer
                    }
                }
            }
            start.countDown()
            threads.forEach { it.join() }
            assertEquals(1, created.get())
            assertSame(holder.current, hosts.single())
            assertEquals(emptyList<String?>(), wrong.toList())
            assertEquals(emptyList<String>(), native.misuse.toList())
        }
    }

    @Test
    fun aHostThatCannotLoadIsNotPublishedAndTheNextAttemptStartsOver() {
        val holder = CalcEngineHostHolder()
        val broken = CalcEngineHost(loadBundle = { "" }, init = { _, _ -> false }, evaluate = { _, request -> request }, cleanup = {})
        assertFalse(holder.initialize { broken })
        assertNull(holder.current)
        assertTrue(holder.initialize { NativeContext().host() })
        assertTrue("a second host is never created", holder.initialize { error("unexpected") })
    }
}
