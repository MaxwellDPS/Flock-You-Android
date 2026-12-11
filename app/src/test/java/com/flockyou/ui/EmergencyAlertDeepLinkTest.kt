package com.flockyou.ui

import com.flockyou.DeepLink
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.scanner.flipper.FlipperAlertManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EmergencyAlertDeepLinkTest {

    @Test
    fun `valid id maps to the deep link detection id extra`() {
        val id = "3f2b9c1e-7a4d-4e2b-9c11-0d5e6f7a8b9c"
        val extras = buildViewDetailsExtras(id)
        assertEquals(mapOf(FlipperAlertManager.EXTRA_DETECTION_ID to id), extras)
    }

    @Test
    fun `null id adds nothing`() {
        assertTrue(buildViewDetailsExtras(null).isEmpty())
    }

    @Test
    fun `blank and empty ids add nothing`() {
        assertTrue(buildViewDetailsExtras("").isEmpty())
        assertTrue(buildViewDetailsExtras("   ").isEmpty())
    }

    @Test
    fun `invalid ids add nothing`() {
        assertTrue(buildViewDetailsExtras("../../etc/passwd").isEmpty())
        assertTrue(buildViewDetailsExtras("id with spaces").isEmpty())
        assertTrue(buildViewDetailsExtras("a".repeat(129)).isEmpty())
    }

    @Test
    fun `produced extras parse to a detection deep link`() {
        val id = "detection_42"
        val extras = buildViewDetailsExtras(id)
        assertEquals(DeepLink.Detection(id), DeepLink.parse { key -> extras[key] })
    }

    @Test
    fun `no extras parse to no deep link`() {
        val extras = buildViewDetailsExtras(null)
        assertNull(DeepLink.parse { key -> extras[key] })
    }

    @Test
    fun `detection id survives the alert extras into the view details extras`() {
        val detection = Detection(
            id = "3f2b9c1e-7a4d-4e2b-9c11-0d5e6f7a8b9c",
            protocol = DetectionProtocol.WIFI,
            detectionMethod = DetectionMethod.SSID_PATTERN,
            deviceType = DeviceType.CELLEBRITE_FORENSICS,
            ssid = "UFED-4PC-0192",
            rssi = -42,
            signalStrength = SignalStrength.EXCELLENT,
            threatLevel = ThreatLevel.CRITICAL,
            threatScore = 96
        )
        val alertExtras = buildEmergencyAlertExtras(detection, playSound = true, vibrate = true, now = 0L)
        val content = readEmergencyAlertContent(
            getString = { alertExtras[it] as? String },
            getLong = { alertExtras[it] as? Long },
            getInt = { alertExtras[it] as? Int },
            getBoolean = { alertExtras[it] as? Boolean },
            getStringArray = { key -> (alertExtras[key] as? Array<*>)?.map { it.toString() }?.toTypedArray() }
        )
        val extras = buildViewDetailsExtras(content.detectionId)
        assertEquals(mapOf(FlipperAlertManager.EXTRA_DETECTION_ID to detection.id), extras)
        assertEquals(DeepLink.Detection(detection.id), DeepLink.parse { key -> extras[key] })
    }
}
