package com.flockyou.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DetectorHealthInitTest {

    private val cellular = DetectorHealthStatus.DETECTOR_CELLULAR
    private val satellite = DetectorHealthStatus.DETECTOR_SATELLITE
    private val rogueWifi = DetectorHealthStatus.DETECTOR_ROGUE_WIFI

    @Test
    fun `empty map gets one idle healthy entry per detector`() {
        val health = DetectorHealthInit.reset(emptyMap())
        assertEquals(DetectorHealthInit.ALL_DETECTORS.toSet(), health.keys)
        assertEquals(8, health.size)
        health.forEach { (name, status) ->
            assertEquals(DetectorHealthStatus(name = name), status)
        }
    }

    @Test
    fun `detectors that already started stay marked running`() {
        // The order that hid them from the watchdog: started, then the map was initialised
        val started = listOf(cellular, satellite, rogueWifi).associateWith {
            DetectorHealthStatus(name = it, isRunning = true)
        }
        val health = DetectorHealthInit.reset(started)
        for (name in listOf(cellular, satellite, rogueWifi)) {
            assertTrue("$name must stay running", health.getValue(name).isRunning)
        }
        assertFalse(health.getValue(DetectorHealthStatus.DETECTOR_GNSS).isRunning)
        assertEquals(8, health.size)
    }

    @Test
    fun `a running detector is stall-checked again after its next result`() {
        val health = DetectorHealthInit.reset(mapOf(cellular to DetectorHealthStatus(name = cellular, isRunning = true)))
        val afterScan = DetectorRestartPolicy.onSuccess(health.getValue(cellular), now = 1_000L)
        // What performHealthCheck() requires before it looks at staleness
        assertTrue(afterScan.isRunning)
        assertEquals(1_000L, afterScan.lastSuccessfulScan)
    }

    @Test
    fun `failure and restart bookkeeping is cleared`() {
        val worn = DetectorHealthStatus(
            name = cellular, isRunning = true, lastSuccessfulScan = 5L, consecutiveFailures = 3,
            lastError = "boom", lastErrorTime = 6L, restartCount = 5, isHealthy = false,
            lastRestartTime = 7L, restartBudgetExhaustedReported = true
        )
        val stopped = worn.copy(name = satellite, isRunning = false)
        val health = DetectorHealthInit.reset(mapOf(cellular to worn, satellite to stopped))
        assertEquals(DetectorHealthStatus(name = cellular, isRunning = true), health.getValue(cellular))
        assertEquals(DetectorHealthStatus(name = satellite), health.getValue(satellite))
        assertNull(health.getValue(cellular).lastSuccessfulScan)
    }

    @Test
    fun `an unlisted detector is kept only while it is running`() {
        val health = DetectorHealthInit.reset(
            mapOf(
                "Extra" to DetectorHealthStatus(name = "Extra", isRunning = true),
                "Gone" to DetectorHealthStatus(name = "Gone", isRunning = false)
            )
        )
        assertTrue(health.getValue("Extra").isRunning)
        assertFalse(health.containsKey("Gone"))
    }
}
