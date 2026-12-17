package com.flockyou.scanner.flipper

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Flipper detection stores off the reader: in order, bounded, nothing dropped. */
class FlipperStoreQueueTest {

    @Test
    fun `stores run in order without holding up the reader`() = runTest {
        val logs = mutableListOf<String>()
        val queue = FlipperStoreQueue(backgroundScope, capacity = 10) { logs += it }
        val gate = CompletableDeferred<Unit>()
        val done = mutableListOf<Int>()
        // The first store waits for the service; enqueueing the rest returns at once
        queue.enqueue { gate.await(); done += 0 }
        (1..5).forEach { i -> queue.enqueue { done += i } }
        assertTrue(done.isEmpty())
        gate.complete(Unit)
        testScheduler.runCurrent() // advanceUntilIdle skips backgroundScope work (coroutines-test 1.7)
        assertEquals((0..5).toList(), done)
        assertTrue(logs.isEmpty())
    }

    @Test
    fun `a full queue makes the reader wait instead of dropping`() = runTest {
        val logs = mutableListOf<String>()
        val queue = FlipperStoreQueue(backgroundScope, capacity = 2) { logs += it }
        val gate = CompletableDeferred<Unit>()
        val done = mutableListOf<Int>()
        queue.enqueue { gate.await(); done += 0 }
        testScheduler.runCurrent() // the worker holds item 0
        queue.enqueue { done += 1 }
        queue.enqueue { done += 2 }
        var readerPassed = false
        val reader = launch { queue.enqueue { done += 3 }; readerPassed = true }
        testScheduler.runCurrent()
        assertFalse(readerPassed)
        assertTrue(logs.single().contains("queue full"))
        gate.complete(Unit)
        reader.join()
        testScheduler.runCurrent() // advanceUntilIdle skips backgroundScope work (coroutines-test 1.7)
        assertTrue(readerPassed)
        assertEquals(listOf(0, 1, 2, 3), done)
    }

    @Test
    fun `a failing store is logged and the next one still runs`() = runTest {
        val logs = mutableListOf<String>()
        val queue = FlipperStoreQueue(backgroundScope) { logs += it }
        val done = mutableListOf<Int>()
        queue.enqueue { error("database closed") }
        queue.enqueue { done += 1 }
        testScheduler.runCurrent() // advanceUntilIdle skips backgroundScope work (coroutines-test 1.7)
        assertEquals(listOf(1), done)
        assertTrue(logs.single().contains("database closed"))
    }
}
