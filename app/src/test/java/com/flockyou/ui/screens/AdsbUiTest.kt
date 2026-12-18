package com.flockyou.ui.screens

import com.flockyou.adsb.live.AdsbLiveSnapshot
import com.flockyou.adsb.live.AdsbReceiverState
import com.flockyou.adsb.live.AdsbSourceKind
import com.flockyou.adsb.live.AdsbText
import com.flockyou.adsb.live.LiveAircraft
import com.flockyou.adsb.source.AdsbSources
import com.flockyou.config.OemFeatureFlags
import com.flockyou.data.AdsbSettings
import com.flockyou.detection.remoteid.GroundPosition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class AdsbUiTest {
    private val on = AdsbSettings(enabled = true, demoTraffic = true)
    private val near = LiveAircraft("000A01", callsign = "TEST123", latitude = 0.0, longitude = 0.1, positionAgeS = 28,
        onGround = false, heardAgeS = 1, firstSeenWallMs = 1_000)
    private val far = LiveAircraft("000A02", latitude = 0.0, longitude = 3.0, positionAgeS = 1, onGround = false, heardAgeS = 0)
    private val silent = LiveAircraft("000A03", heardAgeS = 57)
    private val snapshot = AdsbLiveSnapshot(
        state = AdsbReceiverState.RECEIVING, source = AdsbSourceKind.DEMO, aircraft = listOf(near, far, silent),
        heard = 3, withPosition = 2, lastMessageAgeS = 0, atWallMs = 100_000,
    )

    @Test
    fun `ages move on between snapshots and aircraft expire at sixty seconds`() {
        val ui = AdsbUi.of(on, snapshot, null, nowMs = 103_000)
        val a = ui.snapshot.aircraft.first { it.icaoHex == "000A01" }
        assertEquals(31L, a.positionAgeS)
        assertEquals(4L, a.heardAgeS)
        assertTrue(a.positionStale())
        assertEquals(3L, ui.snapshot.lastMessageAgeS)
        // 57 s + 3 s: gone, as the tracker would drop it
        assertEquals(listOf("000A01", "000A02"), ui.shown.map { it.icaoHex })
        // A clock that went backwards never makes ages negative
        assertEquals(28L, AdsbUi.of(on, snapshot, null, nowMs = 50_000).snapshot.aircraft[0].positionAgeS)
    }

    @Test
    fun `the range limit hides far aircraft from the map and the list, not the no-position ones`() {
        val limited = on.copy(rangeLimitEnabled = true, rangeLimitKm = 50)
        val ui = AdsbUi.of(limited, snapshot, GroundPosition(0.0, 0.0), nowMs = 100_000)
        assertEquals(listOf("000A01", "000A03"), ui.shown.map { it.icaoHex })
        assertEquals(listOf("000A01"), ui.onMap.map { it.icaoHex })
        assertEquals(1, ui.outOfRange)
        // No fix: nothing is hidden
        assertEquals(3, AdsbUi.of(limited, snapshot, null, nowMs = 100_000).shown.size)
    }

    @Test
    fun `pages exist only with a source`() {
        assumeTrue(OemFeatureFlags.ADSB_ENABLED)
        assertEquals(AdsbSources.USB_DRIVER_AVAILABLE, adsbFeatureVisible(AdsbSettings()))
        assertTrue(adsbFeatureVisible(AdsbSettings(demoTraffic = true)))
        if (!AdsbSources.USB_DRIVER_AVAILABLE) {
            assertNull(adsbHubSummary(AdsbSettings(enabled = true), snapshot))
            // Switched on earlier, demo since switched off: nothing is drawn
            assertTrue(!AdsbUi.of(AdsbSettings(enabled = true), snapshot, null, 0).layerOn)
        }
        assertEquals("Off", adsbHubSummary(AdsbSettings(demoTraffic = true), snapshot))
        assertEquals("On · waiting for scanning", adsbHubSummary(on, AdsbLiveSnapshot()))
        assertEquals("Demo traffic · 3 aircraft heard", adsbHubSummary(on, snapshot))
        assertTrue(!AdsbUi.of(on.copy(showOnMap = false), snapshot, null, 0).layerOn)
        assertTrue(AdsbUi.of(on, snapshot, null, 0).layerOn)
    }

    @Test
    fun `the chip says demo and counts what is on the map`() {
        assumeTrue(OemFeatureFlags.ADSB_ENABLED)
        assertEquals("Demo · 2 aircraft", adsbChipLabel(AdsbUi.of(on, snapshot, null, 100_000)))
        assertEquals("Starting", adsbChipLabel(AdsbUi.of(on, AdsbLiveSnapshot(), null, 0)))
        assertEquals(
            AdsbReceiverState.NO_RECEIVER.label,
            adsbChipLabel(AdsbUi.of(on, AdsbLiveSnapshot(state = AdsbReceiverState.NO_RECEIVER), null, 0))
        )
    }

    @Test
    fun `every row of the aircraft sheet is present and says what was not sent`() {
        val full = aircraftFields(
            near.copy(altitudeFt = 34_000, altitudeSource = "BAROMETRIC", groundSpeedKt = 450.0, trackDeg = 60.0, messageCount = 1200),
            GroundPosition(0.0, 0.0), nowMs = 61_000
        )
        val empty = aircraftFields(silent, null, nowMs = 61_000)
        assertEquals(full.map { it.label }, empty.map { it.label })
        assertEquals(16, full.size)
        fun List<AircraftField>.at(label: String) = first { it.label == label }
        assertEquals("TEST123", full.at("Callsign").value)
        assertEquals("11 km E", full.at("From you").value)
        assertEquals("34,000 ft · 10,360 m", full.at("Altitude").value)
        assertEquals("barometric", full.at("Altitude").second)
        assertEquals("in the air", full.at("Air or ground").value)
        assertEquals("1,200", full.at("Messages received").value)
        assertTrue(full.at("First heard").value!!.endsWith("1 min ago"))

        assertNull(empty.at("Callsign").value)
        assertEquals(AdsbText.NOT_SENT, empty.at("Callsign").missing)
        assertEquals("000A03", empty.at("Aircraft address (ICAO)").value)
        assertEquals(AdsbText.ALTITUDE_UNKNOWN, empty.at("Altitude").missing)
        assertEquals("unknown without a position", empty.at("From you").missing)
        assertEquals("unknown without your location", aircraftFields(near, null, 0).at("From you").missing)
        assertNull(empty.at("Air or ground").value)
        assertNull(empty.at("Track (direction of travel)").value)
        assertEquals("57 s ago", empty.at("Last heard").value)
        // Nothing is ever shown as 0 or a dash in place of a missing value
        assertTrue(empty.filter { it.value == null }.all { it.missing.isNotBlank() && it.missing != "0" && it.missing != "-" })
    }

    @Test
    fun `an aircraft on the built-in law-enforcement list shows its registrant on the sheet`() {
        val listed = aircraftFields(near.copy(leRegistrant = "NEW YORK STATE POLICE", leRegistration = "N1SP"), null, 0)
        val row = listed.first { it.label == "Registered to" }
        assertEquals("NEW YORK STATE POLICE", row.value)
        assertEquals("N1SP · law-enforcement agency · $LE_REGISTRY_SOURCE", row.second)
        // The basis and the source are said, and a government aircraft is not called law enforcement
        val city = aircraftFields(
            near.copy(leRegistrant = "CITY OF SAN DIEGO", leRegistration = "N881SD", leBasis = "SAME_ADDRESS", leSource = "FAA registry, 2026-12-17"),
            null, 0
        ).first { it.label == "Registered to" }
        assertEquals("N881SD · same address as its law-enforcement aircraft · FAA registry, 2026-12-17", city.second)
        val community = aircraftFields(
            near.copy(leRegistrant = "Obr Leasing (DOJ)", leBasis = "COMMUNITY", leSource = "plane-alert-db, 2026-12-17"), null, 0
        ).first { it.label == "Listed operator" }
        assertEquals("listed as law enforcement · plane-alert-db, 2026-12-17", community.second)
        val government = aircraftFields(near.copy(leRegistrant = "STATE OF OHIO DEPARTMENT OF TRANSPORTATION", leBasis = "GOVERNMENT"), null, 0)
            .first { it.label == "Registered to" }
        assertTrue(government.second!!.contains("agency not known"))
        assertEquals(listed.size - 1, aircraftFields(near, null, 0).size)
        assertTrue(aircraftFields(near, null, 0).none { it.label == "Registered to" })
    }

    @Test
    fun `the built-in list card says source, date, size and limits`() {
        val info = com.flockyou.adsb.detect.LeRegistryInfo("https://registry.faa.gov/database/ReleasableAircraft.zip", "2026-12-17", null, 1383)
        assertEquals("1,383 aircraft · FAA registry, 2026-12-17", com.flockyou.ui.screens.settings.leRegistryCountText(info))
        // The chip counts law-enforcement aircraft, not the government aircraft that are only shown
        assertEquals(
            "1,471 aircraft · FAA registry, 2026-12-17",
            com.flockyou.ui.screens.settings.leRegistryCountText(info.copy(entries = 5769, lawEnforcement = 1471))
        )
        assertTrue(com.flockyou.ui.screens.settings.LE_REGISTRY_LIMITS.contains("inference"))
        assertTrue(com.flockyou.ui.screens.settings.LE_REGISTRY_LIMITS.contains("front company"))
    }
}
