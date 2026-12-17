package com.flockyou.adsb.detect

import com.flockyou.data.DetectionSettings
import com.flockyou.data.ProtectionPreset
import com.flockyou.data.RfPattern
import com.flockyou.data.model.DetectionAddress
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.detection.ImpactFactors
import com.flockyou.export.ExportRedaction
import com.flockyou.export.LocationPrecision
import com.flockyou.service.DetectionSettingsGate
import com.flockyou.ui.components.LABEL_AIRCRAFT_ADDRESS
import com.flockyou.ui.components.detectionAddressLabel
import com.flockyou.ui.components.detectionRowSubtitle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The surveillance-aircraft detection in the shared plumbing: gate, presets, impact, labels, export. */
class AircraftDetectionPlumbingTest {

    private val orbit = OrbitFinding(laps = 2, radiusM = 1430.0, centreDistanceM = 312.0, spanMs = 300_000)
    private val live = com.flockyou.adsb.live.LiveAircraft(
        icaoHex = "ABC123", callsign = "TEST789", latitude = 47.01, longitude = 8.01, positionAgeS = 0,
        onGround = false, altitudeFt = 2400
    )

    private fun detection(signals: AircraftSignals, storeLocation: Boolean = true) =
        SurveillanceAircraftRules.toDetection(
            live, SurveillanceAircraftScoring.assess(signals)!!,
            PhoneFix(47.0, 8.0, 0L), storeLocation, 1_000L
        )

    @Test
    fun `impact factor matches a drone's`() {
        assertEquals(ImpactFactors.get(DeviceType.DRONE), ImpactFactors.get(DeviceType.SURVEILLANCE_AIRCRAFT), 0.0)
    }

    @Test
    fun `each method follows its own RF toggle`() {
        assertEquals(RfPattern.AIRCRAFT_WATCH_LIST, DetectionSettingsGate.rfPatternForMethod(DetectionMethod.ADSB_WATCH_LIST))
        assertEquals(RfPattern.AIRCRAFT_WATCH_LIST, DetectionSettingsGate.rfPatternForMethod(DetectionMethod.ADSB_WATCH_LIST_ORBIT))
        assertEquals(RfPattern.AIRCRAFT_ORBIT, DetectionSettingsGate.rfPatternForMethod(DetectionMethod.ADSB_ORBIT))
        assertEquals(RfPattern.AIRCRAFT_EMERGENCY_SQUAWK, DetectionSettingsGate.rfPatternForMethod(DetectionMethod.ADSB_EMERGENCY_SQUAWK))

        val defaults = DetectionSettings()
        assertTrue(DetectionSettingsGate.allows(detection(AircraftSignals(orbit = orbit)), defaults))
        // Squawk is off by default
        assertFalse(DetectionSettingsGate.allows(detection(AircraftSignals(emergency = EmergencySquawk.GENERAL_EMERGENCY)), defaults))
    }

    @Test
    fun `presets - a list you imported counts everywhere, squawk only in Paranoid`() {
        assertTrue(RfPattern.AIRCRAFT_WATCH_LIST in ProtectionPreset.ESSENTIAL.getEnabledRfPatterns())
        assertFalse(RfPattern.AIRCRAFT_ORBIT in ProtectionPreset.ESSENTIAL.getEnabledRfPatterns())
        assertTrue(RfPattern.AIRCRAFT_ORBIT in ProtectionPreset.BALANCED.getEnabledRfPatterns())
        assertFalse(RfPattern.AIRCRAFT_EMERGENCY_SQUAWK in ProtectionPreset.BALANCED.getEnabledRfPatterns())
        assertTrue(RfPattern.AIRCRAFT_EMERGENCY_SQUAWK in ProtectionPreset.PARANOID.getEnabledRfPatterns())
    }

    @Test
    fun `row key is a synthetic aircraft address, labelled as such`() {
        val d = detection(AircraftSignals(orbit = orbit))
        assertTrue(DetectionAddress.isSyntheticKey(d.macAddress))
        assertFalse(DetectionAddress.isDeviceAddress(d.macAddress))
        assertEquals("ABC123", DetectionAddress.aircraftIcaoOrNull(d.macAddress))
        assertEquals(LABEL_AIRCRAFT_ADDRESS, detectionAddressLabel(d.macAddress))
    }

    @Test
    fun `row subtitle says which signal and never claims confirmation`() {
        val hit = WatchListHit("l", "List", 1, surveillance = true, verified = true, entryName = null)
        assertEquals("On your watch list and circling over you",
            detectionRowSubtitle(detection(AircraftSignals(watchList = hit, orbit = orbit))))
        assertEquals("Circling over you", detectionRowSubtitle(detection(AircraftSignals(orbit = orbit))))
        val squawk = detection(AircraftSignals(emergency = EmergencySquawk.GENERAL_EMERGENCY)).copy(rawData =
            AircraftSnapshot(icaoHex = "ABC123", squawk = "7700").toRawData())
        assertEquals("Sending emergency code 7700", detectionRowSubtitle(squawk))
    }

    @Test
    fun `detail notes always say ADS-B can be faked, and an orbit was judged against your position`() {
        val orbitRow = detection(AircraftSignals(orbit = orbit))
        val notes = AircraftDetectionText.notes(orbitRow)
        assertTrue(AircraftDetectionText.CAN_BE_FAKED in notes)
        assertTrue(AircraftDetectionText.JUDGED_AGAINST_YOUR_POSITION in notes)
        val listRow = detection(AircraftSignals(watchList = WatchListHit("l", "L", 1, true, true, null)))
        assertTrue(AircraftDetectionText.CAN_BE_FAKED in AircraftDetectionText.notes(listRow))
        assertFalse(AircraftDetectionText.JUDGED_AGAINST_YOUR_POSITION in AircraftDetectionText.notes(listRow))
    }

    @Test
    fun `export without exact locations drops the orbit distances and rounds or drops the aircraft position`() {
        val d = detection(AircraftSignals(orbit = orbit))
        assertTrue(d.matchedPatterns!!.contains("from you"))

        val removed = ExportRedaction(LocationPrecision.REMOVED).apply(d)
        val removedSnapshot = AircraftSnapshot.fromRawData(removed.rawData)!!
        assertNull(removedSnapshot.aircraftLatitude)
        assertNull(removedSnapshot.orbitCentreDistanceM)
        assertNull(removedSnapshot.orbitRadiusM)
        assertEquals(2, removedSnapshot.orbitLaps)
        assertFalse(removed.matchedPatterns!!, removed.matchedPatterns!!.contains("from you"))
        assertTrue(removed.matchedPatterns!!.contains("2 laps"))

        val approx = AircraftSnapshot.fromRawData(ExportRedaction(LocationPrecision.APPROXIMATE).apply(d).rawData)!!
        assertNotNull(approx.aircraftLatitude)
        assertNull(approx.orbitCentreDistanceM)

        assertEquals(d, ExportRedaction().apply(d))
    }

    @Test
    fun `a combined verdict is never critical`() {
        val hit = WatchListHit("l", "List", 1, surveillance = true, verified = true, entryName = null)
        val d = detection(AircraftSignals(watchList = hit, orbit = orbit, emergency = EmergencySquawk.UNLAWFUL_INTERFERENCE))
        assertTrue(d.threatLevel.severity < ThreatLevel.CRITICAL.severity)
    }
}
