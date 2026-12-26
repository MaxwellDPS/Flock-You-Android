package com.flockyou.service

import com.flockyou.data.model.ThreatLevel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/** A detector switched off while scanning goes on must not keep showing its last live reading. */
class StoppedDetectorStateTest {

    private val listening = UltrasonicDetector.UltrasonicStatus(
        isScanning = true,
        lastScanTime = 1L,
        noiseFloorDb = -80.0,
        ultrasonicActivityDetected = false,
        activeBeaconCount = 0,
        peakFrequency = null,
        peakAmplitudeDb = null,
        threatLevel = ThreatLevel.INFO
    )
    private val stopped = UltrasonicDetector.UltrasonicEvent(
        type = UltrasonicDetector.UltrasonicEventType.MONITORING_STOPPED,
        title = "Ultrasonic Detection Stopped",
        description = "Listening paused"
    )

    @Before
    @After
    fun reset() {
        ScanningServiceState.ultrasonicStatus.value = null
        ScanningServiceState.ultrasonicEvents.value = emptyList()
        ScanningServiceState.cellularStatus.value = SubsystemStatus.Idle
        ScanningServiceState.gnssMonitorStatus.value = SubsystemStatus.Idle
    }

    @Test
    fun `ultrasonic stops reading as scanning and keeps its stopped entry`() {
        ScanningServiceState.ultrasonicStatus.value = listening

        StoppedDetectorState.ultrasonic(listOf(stopped))

        assertNull(ScanningServiceState.ultrasonicStatus.value)
        assertEquals(listOf(stopped), ScanningServiceState.ultrasonicEvents.value)
    }

    @Test
    fun `cellular and GNSS read idle`() {
        ScanningServiceState.cellularStatus.value = SubsystemStatus.Active
        ScanningServiceState.gnssMonitorStatus.value = SubsystemStatus.Active

        StoppedDetectorState.cellular(null)
        StoppedDetectorState.gnss(null)

        assertEquals(SubsystemStatus.Idle, ScanningServiceState.cellularStatus.value)
        assertEquals(SubsystemStatus.Idle, ScanningServiceState.gnssMonitorStatus.value)
        assertNull(ScanningServiceState.cellStatus.value)
        assertNull(ScanningServiceState.gnssStatus.value)
    }

    @Test
    fun `a cleared status reaches the UI process as a cleared status`() {
        val json = SensorIpcPayloads.snapshotJson(null)

        assertEquals("null", json)
        assertNull(ScanningServiceIpc.gson.fromJson(json, UltrasonicDetector.UltrasonicStatus::class.java))
    }
}
