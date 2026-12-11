package com.flockyou.ui.screens

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which UI-process in-memory detections are handed to the service's list in ephemeral mode. */
class EphemeralForwardPlanTest {

    private fun detection(id: String, seenCount: Int = 1) = Detection(
        id = id,
        timestamp = 1_000L,
        protocol = DetectionProtocol.RF,
        detectionMethod = DetectionMethod.BLE_DEVICE_NAME,
        deviceType = DeviceType.AIRTAG,
        rssi = -60,
        signalStrength = SignalStrength.GOOD,
        threatLevel = ThreatLevel.HIGH,
        seenCount = seenCount
    )

    @Test
    fun `a detection is sent once, and again when it changed`() {
        val plan = EphemeralForwardPlan()
        val a = detection("a")
        assertEquals(listOf(a), plan.pending(listOf(a)))
        plan.markSent(a)
        assertTrue(plan.pending(listOf(a)).isEmpty())
        val seenAgain = detection("a", seenCount = 2)
        assertEquals(listOf(seenAgain), plan.pending(listOf(seenAgain)))
    }

    @Test
    fun `a detection that could not be sent stays pending`() {
        val plan = EphemeralForwardPlan()
        val a = detection("a")
        val b = detection("b")
        plan.pending(listOf(a, b))
        plan.markSent(a)
        assertEquals(listOf(b), plan.pending(listOf(a, b)))
    }

    @Test
    fun `after a reset everything is sent again`() {
        val plan = EphemeralForwardPlan()
        val a = detection("a")
        plan.pending(listOf(a))
        plan.markSent(a)
        plan.reset()
        assertEquals(listOf(a), plan.pending(listOf(a)))
    }

    @Test
    fun `rows deleted locally are reported once for deletion at the service`() {
        val plan = EphemeralForwardPlan()
        val a = detection("a")
        val b = detection("b")
        plan.markSent(a)
        plan.markSent(b)
        assertTrue(plan.removed(listOf(a, b)).isEmpty())
        assertEquals(listOf("a"), plan.removed(listOf(b)))
        assertTrue(plan.removed(listOf(b)).isEmpty())
        // Back with the same content: it is new for the service again
        assertEquals(listOf(a), plan.pending(listOf(a, b)))
    }

    @Test
    fun `a row that was never sent is not reported as removed`() {
        val plan = EphemeralForwardPlan()
        plan.pending(listOf(detection("a")))
        assertTrue(plan.removed(emptyList()).isEmpty())
        assertTrue(!plan.hasSent)
    }
}
