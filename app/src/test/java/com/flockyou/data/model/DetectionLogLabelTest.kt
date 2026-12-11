package com.flockyou.data.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** What a system-log line says about a detection: never an observed identifier. Invented data. */
class DetectionLogLabelTest {

    private val detection = Detection(
        id = "11111111-2222-3333-4444-555555555555",
        protocol = DetectionProtocol.BLUETOOTH_LE,
        detectionMethod = DetectionMethod.AIRTAG_DETECTED,
        deviceType = DeviceType.AIRTAG,
        deviceName = "Example Tag Name",
        macAddress = "02:AB:CD:00:00:01",
        ssid = "Example-Net-0001",
        rssi = -70,
        signalStrength = SignalStrength.MEDIUM,
        latitude = 12.345678,
        longitude = -98.765432,
        threatLevel = ThreatLevel.MEDIUM,
        manufacturer = "Example Maker",
        serviceUuids = "0000abcd-0000-1000-8000-00805f9b34fb",
        matchedPatterns = "[\"Example pattern 02:AB:CD\"]",
        rawData = "cell 424242 lac 4242",
        fpReason = "Part of the normal environment at \"Example Place\"",
        userNote = "example note"
    )

    @Test
    fun `the label is type, protocol, level and the row id`() {
        assertEquals(
            "AIRTAG BLUETOOTH_LE MEDIUM id=11111111-2222-3333-4444-555555555555",
            detection.logLabel()
        )
    }

    @Test
    fun `the label carries no observed identifier or free text`() {
        val label = detection.logLabel()
        for (secret in listOf(
            "02:AB:CD", "Example", "0001", "12.345", "98.765", "abcd-0000", "424242", "4242", "note"
        )) {
            assertFalse(secret, label.contains(secret, ignoreCase = true))
        }
    }
}
