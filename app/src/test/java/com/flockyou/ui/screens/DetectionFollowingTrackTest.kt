package com.flockyou.ui.screens

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The "Where it was with you" section of the detail screen: when it shows and where its map is centred. */
class DetectionFollowingTrackTest {

    private fun detection(method: DetectionMethod, lat: Double? = null, lon: Double? = null) = Detection(
        protocol = DetectionProtocol.BLUETOOTH_LE,
        detectionMethod = method,
        deviceType = DeviceType.TILE_TRACKER,
        rssi = -60,
        signalStrength = SignalStrength.MEDIUM,
        threatLevel = ThreatLevel.HIGH,
        latitude = lat,
        longitude = lon
    )

    @Test
    fun `tracker and WiFi following detections show the section, other detections do not`() {
        assertTrue(showsFollowingTrack(detection(DetectionMethod.TRACKER_FOLLOWING)))
        assertTrue(showsFollowingTrack(detection(DetectionMethod.WIFI_FOLLOWING)))
        assertFalse(showsFollowingTrack(detection(DetectionMethod.TILE_DETECTED)))
        assertFalse(showsFollowingTrack(detection(DetectionMethod.WIFI_EVIL_TWIN)))
    }

    @Test
    fun `map is centred on the stored position, else on the newest place of the track`() {
        val track = listOf(TrackPoint(10.0, 20.0, 1_000L), TrackPoint(10.5, 20.5, 2_000L))
        assertEquals(1.0 to 2.0, followingMapCentre(detection(DetectionMethod.TRACKER_FOLLOWING, 1.0, 2.0), track))
        assertEquals(10.5 to 20.5, followingMapCentre(detection(DetectionMethod.TRACKER_FOLLOWING), track))
        assertNull(followingMapCentre(detection(DetectionMethod.TRACKER_FOLLOWING), emptyList()))
    }
}
