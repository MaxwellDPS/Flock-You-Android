package com.flockyou.monitoring

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class EvaluationRequestsTest {

    private val requests = EvaluationRequests(spacingMs = 1_000L)

    @Test
    fun `a request made while the loop is busy is kept, and still spaced`() = runTest {
        repeat(3) { requests.request() } // during an evaluation
        requests.awaitNext(60_000L)
        assertEquals(1_000L, currentTime)
        // The three were one wake-up
        requests.awaitNext(60_000L)
        assertEquals(61_000L, currentTime)
    }

    @Test
    fun `a request made during the spacing delay is kept`() = runTest {
        val waiting = launch { requests.awaitNext(60_000L) }
        advanceTimeBy(500L)
        requests.request()
        waiting.join()
        assertEquals(1_000L, currentTime)
    }

    @Test
    fun `force is handed out once and forgotten on clear`() {
        requests.request(force = true)
        requests.request()
        assertTrue(requests.takeForce())
        assertFalse(requests.takeForce())
        requests.request(force = true)
        requests.clear()
        assertFalse(requests.takeForce())
    }
}
