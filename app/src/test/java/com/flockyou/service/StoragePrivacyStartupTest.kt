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

    // ---------------- When the list in memory is dropped ----------------

    @Test
    fun `a start of scanning keeps the list while the mode is unchanged`() {
        val on = PrivacySettings(ephemeralModeEnabled = true)
        val off = PrivacySettings(ephemeralModeEnabled = false)
        // Stop then Start, tile / widget start, watchdog loop recovery: same mode as before
        assertFalse(dropsMemoryAtStart(wasEphemeral = true, stored = on))
        assertFalse(dropsMemoryAtStart(wasEphemeral = false, stored = off))
        // Switched on while stopped: nothing in memory belongs to another mode
        assertFalse(dropsMemoryAtStart(wasEphemeral = false, stored = on))
        // Unreadable settings: nothing is deleted on a guess
        assertFalse(dropsMemoryAtStart(wasEphemeral = true, stored = null))
    }

    @Test
    fun `a start of scanning drops the list when the mode was switched off while stopped`() {
        assertTrue(dropsMemoryAtStart(wasEphemeral = true, stored = PrivacySettings(ephemeralModeEnabled = false)))
    }

    @Test
    fun `the first emission after a start or a watchdog restart drops nothing`() {
        // The collector's first emission repeats the value read before scanning started, and a
        // watchdog re-install repeats the value already applied: no switch, so no purge
        for (mode in listOf(true, false)) {
            val plan = planPrivacyEmission(previousEphemeral = mode, ephemeral = mode, heldBack = false)
            assertEquals(PrivacyEmissionPlan(dropMemory = false, storeHeldBack = false, purgeStored = false), plan)
        }
    }

    @Test
    fun `switching the mode on drops memory and deletes stored history`() {
        val plan = planPrivacyEmission(previousEphemeral = false, ephemeral = true, heldBack = false)
        assertTrue(plan.dropMemory)
        assertTrue(plan.purgeStored)
        assertFalse(plan.storeHeldBack)
    }

    @Test
    fun `switching the mode off drops memory and writes none of it`() {
        val plan = planPrivacyEmission(previousEphemeral = true, ephemeral = false, heldBack = false)
        assertTrue(plan.dropMemory)
        assertFalse(plan.purgeStored)
        assertFalse(plan.storeHeldBack)
    }

    @Test
    fun `rows held during an unreadable start are stored only if the mode was and is off`() {
        assertEquals(
            PrivacyEmissionPlan(dropMemory = false, storeHeldBack = true, purgeStored = false),
            planPrivacyEmission(previousEphemeral = false, ephemeral = false, heldBack = true)
        )
        // The mode turns out to be on: the held rows are this session's and stay in memory
        assertEquals(
            PrivacyEmissionPlan(dropMemory = false, storeHeldBack = false, purgeStored = true),
            planPrivacyEmission(previousEphemeral = false, ephemeral = true, heldBack = true)
        )
        assertEquals(
            PrivacyEmissionPlan(dropMemory = false, storeHeldBack = false, purgeStored = false),
            planPrivacyEmission(previousEphemeral = true, ephemeral = true, heldBack = true)
        )
        // Switched off while stopped and unreadable at start: memory also holds the ephemeral
        // session, so it is dropped and nothing is written
        assertEquals(
            PrivacyEmissionPlan(dropMemory = true, storeHeldBack = false, purgeStored = false),
            planPrivacyEmission(previousEphemeral = true, ephemeral = false, heldBack = true)
        )
    }
}
