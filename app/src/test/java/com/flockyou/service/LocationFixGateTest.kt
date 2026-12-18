package com.flockyou.service

import com.flockyou.service.LocationFixGate.Decision
import org.junit.Assert.assertEquals
import org.junit.Test

class LocationFixGateTest {
    // About 1.11 m of latitude per 0.00001 degree
    private fun north(meters: Double) = 32.8 + meters / 111_195.0
    private fun decide(heldAcc: Float?, newMetersNorth: Double, newAcc: Float?) =
        LocationFixGate.decide(north(0.0), -117.25, heldAcc, north(newMetersNorth), -117.25, newAcc)

    @Test
    fun `coarse fix inside its error keeps the precise position`() {
        // Pixel 8 on a desk, 2026-12-18: GPS 4 m held, network fix 1509 m wide centred 767 m away
        assertEquals(Decision.KeepPosition, decide(4f, 767.0, 1509f))
    }

    @Test
    fun `coarse fix beyond both errors is a real move`() {
        assertEquals(Decision.Accept, decide(4f, 2_000.0, 1509f))
    }

    @Test
    fun `an equally or more precise fix is always taken`() {
        assertEquals(Decision.Accept, decide(10f, 30.0, 10f))
        assertEquals(Decision.Accept, decide(50f, 5.0, 4f))
    }

    @Test
    fun `fixes without accuracy or without a held position are taken as before`() {
        assertEquals(Decision.Accept, decide(null, 767.0, 1509f))
        assertEquals(Decision.Accept, decide(4f, 767.0, null))
        assertEquals(Decision.Accept, LocationFixGate.decide(null, null, null, 1.0, 2.0, 1509f))
    }
}
