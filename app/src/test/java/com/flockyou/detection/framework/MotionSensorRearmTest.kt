package com.flockyou.detection.framework

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Re-arming the one-shot significant-motion trigger (DeviceMotionMonitor). A failed re-arm
 * used to be ignored: no further motion was reported and the sensor still counted as present,
 * so every later presence read as "the phone has not moved" and was capped.
 */
class MotionSensorRearmTest {

    @Test
    fun `a re-arm that works the first time is tried once`() {
        var calls = 0
        assertTrue(MotionSensorRearm.rearm(MotionSensorRearm.ATTEMPTS) { calls++; true })
        assertEquals(1, calls)
    }

    @Test
    fun `a failed re-arm is retried`() {
        var calls = 0
        assertTrue(MotionSensorRearm.rearm(MotionSensorRearm.ATTEMPTS) { calls++ > 0 })
        assertEquals(2, calls)
    }

    @Test
    fun `a re-arm that keeps failing reports failure`() {
        var calls = 0
        assertFalse(MotionSensorRearm.rearm(MotionSensorRearm.ATTEMPTS) { calls++; false })
        assertEquals(MotionSensorRearm.ATTEMPTS, calls)
    }

}
