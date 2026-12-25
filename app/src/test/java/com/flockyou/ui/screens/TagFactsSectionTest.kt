package com.flockyou.ui.screens

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.locate.TagIdentity
import com.flockyou.service.SeenDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The "What the tag says" rows of the detection page and the nearby list. Payloads are made up. */
class TagFactsSectionTest {

    private val mac = "C0:00:00:00:30:01"
    private val smartTagNear = "15" + "00".repeat(11) + "01"

    private fun raw(serviceData: String, extra: String = "") =
        "=== BLE Raw Data ===\nMAC: $mac\nName: (none)\nRSSI: -70 dBm\nAdvertising Rate: 1.0 pps\n$extra\n" +
            "Service UUIDs (0):\n\nManufacturer Data (0):\n\nService Data (1):\n  $serviceData\n"

    private fun detection(raw: String?, level: ThreatLevel = ThreatLevel.LOW, method: DetectionMethod = DetectionMethod.SMARTTAG_DETECTED) =
        Detection(
            protocol = DetectionProtocol.BLUETOOTH_LE, detectionMethod = method, deviceType = DeviceType.SAMSUNG_SMARTTAG,
            macAddress = mac, rssi = -70, signalStrength = SignalStrength.GOOD, threatLevel = level, threatScore = 40,
            rawData = raw, timestamp = 5L
        )

    private fun TagFactsModel.value(label: String) = rows.firstOrNull { it.label == label }?.value

    @Test
    fun `stored and live pages state the same fields`() {
        val stored = tagFactsModel(
            detection(raw("0xFD5A: $smartTagNear", "Connectable: false\nAdvertise flags: 0x06\nHeard at (ms): 77\n")), emptyMap()
        ) { "t$it" }!!
        val live = tagFactsModel(
            SeenDevice(id = mac, name = null, type = "BLE", rssi = -70, lastSeen = 77L, isConnectable = false,
                serviceData16 = mapOf(0xFD5A to smartTagNear), advertiseFlags = 0x06), emptyMap()
        ) { "t$it" }!!
        assertEquals(stored.rows, live.rows)
        assertEquals("Samsung SmartTag", live.value("What it is"))
        assertEquals("Owner's device is nearby", live.value("Owner"))
        assertEquals("Low", live.value("Battery"))
        assertEquals("No", live.value("Accepts connections"))
        assertEquals("No, only its owner can ring it", live.value("Can be made to ring"))
        assertTrue(live.value("Ranking")!!.startsWith("Ranked low while"))
        assertTrue(stored.freshness!!.contains("t77"))
        assertTrue(live.freshness!!.startsWith("Live"))
    }

    @Test
    fun `what the tag does not state is left out`() {
        val model = tagFactsModel(detection(raw("0xFE33: 00")), emptyMap()) { "t$it" }!!
        listOf("Owner", "Battery", "Finding network", "Accepts connections", "Can be made to ring", "Ranking",
            "Maker, by its own account", "Model, by its own account").forEach { assertNull(it, model.value(it)) }
        // A row from before the time was kept says so
        assertTrue(model.freshness!!.contains("first broadcast, t5"))
        assertNull(tagFactsModel(detection(null), emptyMap()) { "" })
        assertNull(tagFactsModel(SeenDevice(id = mac, name = "x", type = "BLE", rssi = -70), emptyMap()) { "" })
        assertNull(tagFactsModel(SeenDevice(id = mac, name = "x", type = "WiFi", rssi = -70), emptyMap()) { "" })
    }

    @Test
    fun `maker and model show once read, also under an earlier address`() {
        val row = detection(raw("0xFD5A: $smartTagNear")).copy(
            macAddress = "C0:00:00:00:30:02", previousAddresses = "[\"$mac\"]"
        )
        val model = tagFactsModel(row, mapOf(mac to TagIdentity("Maker", "Model 1", 1L))) { "" }!!
        assertEquals("Maker", model.value("Maker, by its own account"))
        assertEquals("Model 1", model.value("Model, by its own account"))
    }

    @Test
    fun `the ranking note fits the level of the row`() {
        val near = raw("0xFD5A: $smartTagNear")
        fun note(d: Detection) = tagFactsModel(d, emptyMap()) { "" }!!.value("Ranking")!!
        assertTrue(note(detection(near, ThreatLevel.MEDIUM)).contains("earlier sighting"))
        assertTrue(note(detection(near, ThreatLevel.HIGH, DetectionMethod.TRACKER_FOLLOWING)).contains("not held at low"))
    }

    @Test
    fun `a tag that takes no connections gets the hint and a phone does not`() {
        val frame = "0xFEAA: 40" + "11".repeat(20)
        val tag = tagFactsModel(detection(raw(frame, "Connectable: false\nAdvertise flags: 0x06\n")), emptyMap()) { "" }!!
        assertTrue(tag.value("Ranking")!!.contains("not proof"))
        assertEquals("Off", tag.value("Unwanted-tracking protection"))
        val phone = tagFactsModel(detection(raw(frame, "Connectable: false\nAdvertise flags: 0x02\n")), emptyMap()) { "" }!!
        assertNull(phone.value("Ranking"))
        assertEquals("Phone, not a tag", phone.value("Tag or phone"))
        val lost = tagFactsModel(detection(raw("0xFD69: 13" + "00".repeat(13))), emptyMap()) { "" }!!
        assertEquals("Samsung phone that lost its connection", lost.value("What it is"))
        assertFalse(lost.rows.any { it.label == "Owner" })
    }
}
