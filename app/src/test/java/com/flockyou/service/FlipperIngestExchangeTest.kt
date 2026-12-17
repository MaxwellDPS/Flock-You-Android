package com.flockyou.service

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Flipper ingest handover between the main process and the scanning service: the sender's
 * [FlipperIngestExchange] against the service's [FlipperIngestLedger], with a simulated IPC.
 * Whatever the timing, a detection is processed by the service at most once, and when the
 * service does not process it the sender is told to store it itself (null or an EXPIRED reply).
 */
class FlipperIngestExchangeTest {

    /** The service side of the IPC, as handleFlipperIngestMessage runs it. */
    private class FakeService(
        private val scope: CoroutineScope,
        private val clock: () -> Long,
        /** Time for the request to reach the service. */
        var arrivalMs: Long = 10,
        /** Processing time; null: never finishes (the service process died). */
        var processMs: Long? = 50,
        /** Results to lose on the way back. */
        var resultsToLose: Int = 0
    ) {
        val ledger = FlipperIngestLedger()
        lateinit var exchange: FlipperIngestExchange
        var processed = 0
        var received = 0

        fun send(requestId: String, deadline: Long): Boolean {
            scope.launch {
                delay(arrivalMs)
                received++
                when (val a = ledger.admit(requestId, deadline, clock())) {
                    FlipperIngestLedger.Admission.New -> {
                        exchange.deliver(requestId, reply(FlipperIngestWire.STATUS_ACCEPTED))
                        val process = processMs ?: awaitCancellation()
                        delay(process)
                        processed++
                        val result = FlipperIngestReply(FlipperIngestWire.STATUS_STORED, "row-1", true)
                        ledger.complete(requestId, result)
                        if (resultsToLose > 0) resultsToLose-- else exchange.deliver(requestId, result)
                    }
                    FlipperIngestLedger.Admission.InProgress ->
                        exchange.deliver(requestId, reply(FlipperIngestWire.STATUS_ACCEPTED))
                    is FlipperIngestLedger.Admission.Done -> exchange.deliver(requestId, a.reply)
                    FlipperIngestLedger.Admission.Expired ->
                        exchange.deliver(requestId, reply(FlipperIngestWire.STATUS_EXPIRED))
                }
            }
            return true
        }

        private fun reply(status: Int) = FlipperIngestReply(status, null, false)
    }

    private fun TestScope.setUp(configure: FakeService.() -> Unit = {}): Pair<FlipperIngestExchange, FakeService> {
        val clock = { testScheduler.currentTime }
        val service = FakeService(backgroundScope, clock).apply(configure)
        val exchange = FlipperIngestExchange(clock)
        service.exchange = exchange
        return exchange to service
    }

    @Test
    fun `normal handover returns the service's result`() = runTest {
        val (exchange, service) = setUp()
        val reply = exchange.exchange(service::send)
        assertEquals(FlipperIngestWire.STATUS_STORED, reply!!.status)
        assertEquals("row-1", reply.storedId)
        assertEquals(1, service.processed)
    }

    @Test
    fun `slow processing after acceptance is waited for, not stored twice`() = runTest {
        // Longer than the old 5 s timeout that made the sender store it as well
        val (exchange, service) = setUp { processMs = 12_000 }
        val reply = exchange.exchange(service::send)
        assertEquals(FlipperIngestWire.STATUS_STORED, reply!!.status)
        assertEquals(1, service.processed)
    }

    @Test
    fun `a request reaching the service after its deadline is refused`() = runTest {
        val (exchange, service) = setUp { arrivalMs = FlipperIngestExchange.ACK_TIMEOUT_MS + 500 }
        val reply = exchange.exchange(service::send)
        assertEquals(FlipperIngestWire.STATUS_EXPIRED, reply!!.status)
        assertEquals(0, service.processed)
    }

    @Test
    fun `no answer at all, the sender stores it and the late request is never processed`() = runTest {
        val (exchange, service) = setUp { arrivalMs = 20_000 }
        val reply = exchange.exchange(service::send)
        assertNull(reply)
        // The request arrives long after the sender gave up: refused, not processed
        testScheduler.advanceTimeBy(30_000)
        testScheduler.runCurrent()
        assertEquals(1, service.received)
        assertEquals(0, service.processed)
    }

    @Test
    fun `a lost result is fetched again under the same id without processing twice`() = runTest {
        val (exchange, service) = setUp { resultsToLose = 1 }
        val reply = exchange.exchange(service::send)
        assertEquals(FlipperIngestWire.STATUS_STORED, reply!!.status)
        assertEquals(2, service.received)
        assertEquals(1, service.processed)
    }

    @Test
    fun `accepted but never answered is reported before the sender stores it`() = runTest {
        val (exchange, service) = setUp { processMs = null }
        var unanswered: String? = null
        val reply = exchange.exchange(service::send) { unanswered = it }
        assertNull(reply)
        assertTrue(unanswered != null)
        assertEquals(0, service.processed)
    }

    @Test
    fun `not sent at all is stored by the sender`() = runTest {
        val exchange = FlipperIngestExchange({ testScheduler.currentTime })
        assertNull(exchange.exchange({ _, _ -> false }))
    }

    @Test
    fun `ledger keeps a request being processed when trimming`() {
        val ledger = FlipperIngestLedger(capacity = 2)
        assertEquals(FlipperIngestLedger.Admission.New, ledger.admit("busy", null, 0))
        repeat(5) { i ->
            assertEquals(FlipperIngestLedger.Admission.New, ledger.admit("done$i", null, 0))
            ledger.complete("done$i", FlipperIngestReply(FlipperIngestWire.STATUS_STORED, null, false))
        }
        assertEquals(FlipperIngestLedger.Admission.InProgress, ledger.admit("busy", null, 0))
        // An old finished entry is gone; a repeat of it with a past deadline is refused
        assertEquals(FlipperIngestLedger.Admission.Expired, ledger.admit("done0", 5, 10))
    }
}
