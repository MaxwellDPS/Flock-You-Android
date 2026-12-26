package com.flockyou.ui.screens

import com.flockyou.service.SubsystemStatus
import org.junit.Assert.assertEquals
import org.junit.Test

/** The map's location chip follows the service's location status, never the stored rows. */
class MapGpsStatusTest {

    @Test
    fun `a fix while scanning is active`() {
        assertEquals(MapGpsStatus.ACTIVE, mapGpsStatus(SubsystemStatus.Active, scanning = true))
    }

    @Test
    fun `scanning without a fix is searching`() {
        assertEquals(MapGpsStatus.SEARCHING, mapGpsStatus(SubsystemStatus.Idle, scanning = true))
    }

    @Test
    fun `no permission and location off are disabled in any state`() {
        for (scanning in listOf(true, false)) {
            assertEquals(MapGpsStatus.DISABLED, mapGpsStatus(SubsystemStatus.PermissionDenied("ACCESS_FINE_LOCATION"), scanning))
            assertEquals(MapGpsStatus.DISABLED, mapGpsStatus(SubsystemStatus.Error(-1, "Location is turned off"), scanning))
        }
    }

    @Test
    fun `not scanning never reads as a live fix`() {
        assertEquals(MapGpsStatus.NOT_SCANNING, mapGpsStatus(SubsystemStatus.Active, scanning = false))
        assertEquals(MapGpsStatus.NOT_SCANNING, mapGpsStatus(SubsystemStatus.Idle, scanning = false))
    }
}
