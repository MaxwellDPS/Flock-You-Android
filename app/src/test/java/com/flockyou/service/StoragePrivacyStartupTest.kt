package com.flockyou.service

import com.flockyou.data.PrivacySettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the scanning service assumes about storage before the settings collector has emitted. */
class StoragePrivacyStartupTest {

    @Test
    fun `stored ephemeral mode and position setting apply before the first detection`() {
        val stored = PrivacySettings(ephemeralModeEnabled = true, storeLocationWithDetections = false)
        val atStart = storagePrivacyAtStart(PrivacySettings(), stored)
        assertTrue(atStart.ephemeralModeEnabled)
        assertFalse(atStart.storeLocationWithDetections)
    }

    @Test
    fun `stored non-ephemeral setting is taken over as it is`() {
        val stored = PrivacySettings(ephemeralModeEnabled = false, storeLocationWithDetections = true)
        val atStart = storagePrivacyAtStart(PrivacySettings(), stored)
        assertFalse(atStart.ephemeralModeEnabled)
        assertTrue(atStart.storeLocationWithDetections)
    }

    @Test
    fun `unreadable settings leave the ephemeral flag alone and attach no positions`() {
        // The service holds all writes in that state; assuming ephemeral mode would make the
        // monitors delete the stored baseline of a user who is not in ephemeral mode
        assertFalse(storagePrivacyAtStart(PrivacySettings(), null).ephemeralModeEnabled)
        val wasEphemeral = PrivacySettings(ephemeralModeEnabled = true, storeLocationWithDetections = true)
        val atStart = storagePrivacyAtStart(wasEphemeral, null)
        assertTrue(atStart.ephemeralModeEnabled)
        assertFalse(atStart.storeLocationWithDetections)
    }

    @Test
    fun `only the storage fields are taken over before the collector runs`() {
        val current = PrivacySettings()
        val stored = PrivacySettings(
            ephemeralModeEnabled = true,
            ultrasonicDetectionEnabled = true,
            ultrasonicConsentAcknowledged = true,
            autoPurgeOnScreenLock = true
        )
        val atStart = storagePrivacyAtStart(current, stored)
        assertEquals(current.ultrasonicDetectionEnabled, atStart.ultrasonicDetectionEnabled)
        assertEquals(current.ultrasonicConsentAcknowledged, atStart.ultrasonicConsentAcknowledged)
        assertEquals(current.autoPurgeOnScreenLock, atStart.autoPurgeOnScreenLock)
    }

    @Test
    fun `a forwarded detection sent again updates the sighting and keeps the user's edits`() {
        fun detection(seen: Int, note: String?, active: Boolean) = com.flockyou.data.model.Detection(
            id = "d",
            timestamp = 1_000L,
            protocol = com.flockyou.data.model.DetectionProtocol.RF,
            detectionMethod = com.flockyou.data.model.DetectionMethod.BLE_DEVICE_NAME,
            deviceType = com.flockyou.data.model.DeviceType.AIRTAG,
            rssi = -60 - seen,
            signalStrength = com.flockyou.data.model.SignalStrength.GOOD,
            threatLevel = com.flockyou.data.model.ThreatLevel.HIGH,
            seenCount = seen,
            lastSeenTimestamp = 1_000L * seen,
            isActive = active,
            userNote = note
        )
        val merged = mergeForwardedSighting(
            existing = detection(seen = 1, note = "mine", active = true),
            incoming = detection(seen = 4, note = null, active = false)
        )
        assertEquals(4, merged.seenCount)
        assertEquals(4_000L, merged.lastSeenTimestamp)
        assertEquals(-64, merged.rssi)
        assertFalse(merged.isActive)
        assertEquals("mine", merged.userNote)
    }
}
