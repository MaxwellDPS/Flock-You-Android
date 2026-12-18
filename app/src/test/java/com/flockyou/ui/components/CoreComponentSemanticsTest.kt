package com.flockyou.ui.components

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.SubsystemStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure description builders behind the TalkBack semantics of the shared components (DetectionRow, SensorTile,
 * SubsystemIndicator, KeyValueRow, CountSegmentedRow, swipe actions, filter badges).
 */
class CoreComponentSemanticsTest {

    private val now = 1_765_000_000_000L

    private fun detection(
        level: ThreatLevel = ThreatLevel.HIGH,
        mac: String? = "AA:BB:CC:11:22:33",
        rssi: Int = -61,
        note: String? = null
    ) = Detection(
        id = "det-1",
        timestamp = now - 40 * 60_000L,
        lastSeenTimestamp = now - 2 * 60_000L,
        protocol = DetectionProtocol.BLUETOOTH_LE,
        detectionMethod = DetectionMethod.BLE_DEVICE_NAME,
        deviceType = DeviceType.AIRTAG,
        macAddress = mac,
        rssi = rssi,
        signalStrength = SignalStrength.GOOD,
        threatLevel = level,
        seenCount = 4,
        fpScore = 0.25f,
        userNote = note
    )

    // ---- DetectionRow ------------------------------------------------------------------------

    @Test
    fun `row summary reads title, threat level, time and signal in simple mode`() {
        val model = buildDetectionRowModel(detection(), now)
        val spoken = detectionRowSpokenSummary(model, advanced = false)

        assertTrue(spoken.startsWith("${model.headline}. Threat level: High"))
        assertTrue(spoken.contains("Last seen "))
        assertTrue(spoken.contains(signalContentDescription(model.signal)))
        assertTrue(spoken.contains("Seen 4 times"))
    }

    @Test
    fun `simple summary leaves out identifiers and raw values`() {
        val model = buildDetectionRowModel(detection(), now)
        val spoken = detectionRowSpokenSummary(model, advanced = false)

        assertFalse(spoken.contains("AA:BB:CC:11:22:33"))
        assertFalse(spoken.contains(DeviceType.AIRTAG.name))
        assertFalse(spoken.contains("Score "))
    }

    @Test
    fun `advanced summary adds every fact of the grid`() {
        val model = buildDetectionRowModel(detection(), now)
        val spoken = detectionRowSpokenSummary(model, advanced = true)

        assertTrue(spoken.contains("AA:BB:CC:11:22:33"))
        assertTrue(spoken.contains("Signal -61 dBm"))
        assertTrue(spoken.contains("Score "))
        assertTrue(spoken.contains("False positive 25%"))
        assertTrue(spoken.contains(detectionRowFactsSpoken(detectionRowFacts(model))))
    }

    @Test
    fun `advanced summary is a superset of simple summary`() {
        val model = buildDetectionRowModel(detection(note = "Outside the office"), now)
        val simpleParts = detectionRowSpokenSummary(model, advanced = false).split(". ")
        val advanced = detectionRowSpokenSummary(model, advanced = true)

        simpleParts.forEach { part -> assertTrue("missing: $part", advanced.contains(part)) }
    }

    @Test
    fun `safe row says it is marked safe next to the threat level`() {
        val model = buildDetectionRowModel(detection(level = ThreatLevel.MEDIUM), now)

        assertTrue(detectionRowSpokenSummary(model, advanced = false, safe = true).contains("Threat level: Medium, marked safe"))
        assertFalse(detectionRowSpokenSummary(model, advanced = false).contains("marked safe"))
    }

    @Test
    fun `unmeasured signal is spoken as unknown, never as 0 dBm`() {
        val model = buildDetectionRowModel(detection(rssi = 0), now)
        val spoken = detectionRowSpokenSummary(model, advanced = true)

        assertTrue(spoken.contains("Signal unknown"))
        assertFalse(spoken.contains("0 dBm"))
    }

    @Test
    fun `user note is spoken`() {
        val model = buildDetectionRowModel(detection(note = "Parked outside"), now)

        assertTrue(detectionRowSpokenSummary(model, advanced = false).contains("Note: Parked outside"))
    }

    // ---- Swipe actions -----------------------------------------------------------------------

    @Test
    fun `swipe actions are offered in swipe order and run the same callbacks`() {
        val calls = mutableListOf<String>()
        val actions = swipeAccessibilityActions(
            swipeEnabled = true,
            onMarkReviewed = { calls += "reviewed" },
            onMarkFalsePositive = { calls += "fp" }
        )

        assertEquals(listOf(SWIPE_ACTION_MARK_REVIEWED, SWIPE_ACTION_MARK_FALSE_POSITIVE), actions.map { it.first })
        actions.forEach { it.second() }
        assertEquals(listOf("reviewed", "fp"), calls)
    }

    @Test
    fun `no swipe actions once the user has given a verdict`() {
        assertTrue(swipeAccessibilityActions(swipeEnabled = false, onMarkReviewed = {}, onMarkFalsePositive = {}).isEmpty())
    }

    // ---- SensorTile / SubsystemIndicator -----------------------------------------------------

    @Test
    fun `sensor tile reads paused state with its reason`() {
        val presentation = SubsystemStatus.Paused("Wi-Fi paused in device idle").presentation()

        assertEquals(
            "Wi-Fi, Paused, Wi-Fi paused in device idle",
            sensorTileDescription("Wi-Fi", presentation.spoken(), advancedDetail = null)
        )
    }

    @Test
    fun `sensor tile turns the drawn middle dot into a spoken pause`() {
        assertEquals(
            "Wi-Fi, Clear, 41 networks",
            sensorTileDescription("Wi-Fi", "Clear · 41 networks", advancedDetail = null)
        )
    }

    @Test
    fun `sensor tile includes the advanced detail only when given`() {
        assertEquals(
            "Cellular, 1 HIGH, LTE 310-260, cid 41022",
            sensorTileDescription("Cellular", "1 HIGH", advancedDetail = "LTE 310-260 · cid 41022")
        )
        assertEquals("GNSS, Off", sensorTileDescription("GNSS", "Off", advancedDetail = " "))
    }

    @Test
    fun `shannon diag error is spoken with message and code`() {
        val presentation = SubsystemStatus.Error(3, "diag port busy").presentation()

        assertEquals(
            "Modem diagnostics, Error, diag port busy (code 3)",
            sensorTileDescription("Modem diagnostics", presentation.spoken(), advancedDetail = null)
        )
    }

    @Test
    fun `spoken presentation is the label alone without a detail`() {
        assertEquals("Active", SubsystemStatus.Active.presentation().spoken())
        assertEquals("Paused, device idle", SubsystemStatus.Paused("device idle").presentation().spoken())
    }

    @Test
    fun `subsystem indicator names the subsystem and its state`() {
        assertEquals(
            "WiFi: Paused, device idle",
            subsystemIndicatorDescription("WiFi", SubsystemStatus.Paused("device idle").presentation())
        )
        assertEquals(
            "BLE: Permission needed, android.permission.BLUETOOTH_SCAN",
            subsystemIndicatorDescription(
                "BLE",
                SubsystemStatus.PermissionDenied("android.permission.BLUETOOTH_SCAN").presentation()
            )
        )
    }

    // ---- KeyValueRow -------------------------------------------------------------------------

    @Test
    fun `key value row reads label and value as one phrase`() {
        assertEquals("MAC address: AA:BB:CC:DD:EE:FF", keyValueRowDescription("MAC address", "AA:BB:CC:DD:EE:FF"))
    }

    @Test
    fun `missing value is read as not available`() {
        assertEquals("SSID: not available", keyValueRowDescription("SSID", null))
        assertEquals("SSID: not available", keyValueRowDescription("SSID", "  "))
    }

    // ---- CountSegmentedRow -------------------------------------------------------------------

    @Test
    fun `segment reads label and count with its noun`() {
        assertEquals(
            "Bluetooth, 12 devices",
            countSegmentDescription(CountSegment("ble", "Bluetooth", 12, countSingular = "device", countPlural = "devices"))
        )
        assertEquals(
            "Bluetooth, 1 device",
            countSegmentDescription(CountSegment("ble", "Bluetooth", 1, countSingular = "device", countPlural = "devices"))
        )
    }

    @Test
    fun `segment without a noun reads the bare number, and no count while loading`() {
        assertEquals("Wi-Fi, 41", countSegmentDescription(CountSegment("wifi", "Wi-Fi", 41)))
        assertEquals("Cell", countSegmentDescription(CountSegment("cell", "Cell", null)))
    }

    // ---- Filters -----------------------------------------------------------------------------

    @Test
    fun `filter badge and button speak the active count`() {
        assertEquals("1 active filter", activeFilterCountDescription(1))
        assertEquals("3 active filters", activeFilterCountDescription(3))
        assertEquals("Filters", filterButtonDescription(0))
        assertEquals("Filters, 2 active", filterButtonDescription(2))
    }
}
