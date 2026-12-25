package com.flockyou.shannon

import com.flockyou.shannon.sdm.AuthType
import com.flockyou.shannon.sdm.IdentityType
import com.flockyou.shannon.sdm.NasSignalingEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class ShannonHistoryTest {

    private val history = ShannonHistory(ShannonRuleSet(newId = { "id" }))
    private fun sms(at: Long) = NasSignalingEvent.SilentSms(0L, at, isDownlink = true)
    private fun imsi(at: Long) =
        NasSignalingEvent.IdentityRequest(0L, at, IdentityType.IMSI, AuthType.LTE, isDownlink = true)

    private fun notes() = history.read { _, notes -> notes }

    @Test
    fun `messages and anomalies are kept newest first and bounded`() {
        repeat(250) { history.record(sms(it.toLong())) }
        assertEquals(200, history.anomalies.value.size)
        assertEquals(249L, history.anomalies.value.first().timestamp)
        assertEquals(40, notes().size)
        assertEquals(249L, notes().first().timestamp)
    }

    @Test
    fun `a held IMSI request is stored when overdue or when the session ends`() {
        history.record(imsi(1_000L))
        assertTrue(history.anomalies.value.isEmpty())
        assertTrue(history.flushOverdue(2_000L).isEmpty())
        assertEquals(1, history.flushOverdue(60_000L).size)
        history.record(imsi(70_000L))
        assertEquals(1, history.endSession(71_000L).size)
        assertEquals(2, history.anomalies.value.size)
        assertEquals("Outcome of the IMSI request", notes().first().message)
    }

    @Test
    fun `nothing from before a wipe comes back`() {
        history.record(sms(1_000L))
        history.record(imsi(2_000L)) // still held
        history.clear()
        assertTrue(history.anomalies.value.isEmpty())
        assertTrue(notes().isEmpty())
        assertTrue(history.flushOverdue(60_000L).isEmpty())
        assertTrue(history.endSession(60_000L).isEmpty())
        history.record(sms(70_000L))
        assertEquals(listOf(70_000L), history.anomalies.value.map { it.timestamp })
    }

    @Test
    fun `a wipe waits for a message being stored and removes it`() {
        val storing = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val wiped = CountDownLatch(1)
        val reader = thread {
            history.record(sms(1_000L)) { _, _ ->
                storing.countDown()
                finish.await(5, TimeUnit.SECONDS)
            }
        }
        assertTrue(storing.await(5, TimeUnit.SECONDS))
        val purge = thread { history.clear { wiped.countDown() } }
        assertFalse(wiped.await(100, TimeUnit.MILLISECONDS))
        finish.countDown()
        reader.join(5_000)
        purge.join(5_000)
        assertTrue(history.anomalies.value.isEmpty())
        assertTrue(notes().isEmpty())
    }

    @Test
    fun `a clock correction does not release a held request`() {
        // The wall clock jumps an hour ahead; the arrival clock does not
        history.record(imsi(1_000L), arrivedMs = 500L)
        assertTrue(history.flushOverdue(2_500L, wallClockMs = 3_601_000L).isEmpty())
        history.record(
            NasSignalingEvent.SecurityEstablished(0L, 3_601_500L, AuthType.LTE, isDownlink = false), arrivedMs = 3_000L
        )
        val anomaly = history.anomalies.value.single()
        assertEquals(ShannonSeverity.LOW, anomaly.severity)
        assertEquals(1_000L, anomaly.timestamp)
    }

    @Test
    fun `an overdue request is reported in full although the clock was set back`() {
        history.record(imsi(3_600_000L), arrivedMs = 500L)
        val released = history.flushOverdue(500L + ShannonAnomalyRules.OUTCOME_HOLD_MS + 1, wallClockMs = 16_000L)
        assertEquals(ShannonSeverity.CRITICAL, released.single().severity)
        assertEquals(16_000L, notes().first().timestamp)
    }
}
