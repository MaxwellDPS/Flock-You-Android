package com.flockyou.ui.screens

import com.flockyou.ui.navigation.Route
import org.junit.Assert.assertEquals
import org.junit.Test

class NearbyCellularSensorRouteTest {

    /** "Open Cellular sensor" opens the sensor's screen, not its settings page. */
    @Test
    fun `cellular sensor link opens the sensor screen`() {
        assertEquals(Route.Cellular, NearbyCellularSensorRoute)
    }
}
