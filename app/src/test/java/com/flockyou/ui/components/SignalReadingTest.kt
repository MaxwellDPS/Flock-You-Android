package com.flockyou.ui.components

import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DetectionSource
import com.flockyou.data.model.SignalStrength
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The signal label must belong to the value on screen (test drive: "-44 dBm (Very Weak)"). */
class SignalReadingTest {

    @Test
    fun `stale stored category does not label a fresh value`() {
        // Row created at -90 dBm (VERY_WEAK), re-sighted at -44 dBm: rssi updated, category not
        val reading = signalReading(DetectionProtocol.BLUETOOTH_LE, -44, SignalStrength.VERY_WEAK)
        assertEquals("-44 dBm (Excellent)", reading.label)
        assertEquals(SignalStrength.EXCELLENT, reading.strength)
    }

    @Test
    fun `wifi and ble thresholds`() {
        val expected = mapOf(
            -30 to SignalStrength.EXCELLENT,
            -49 to SignalStrength.EXCELLENT,
            -50 to SignalStrength.GOOD,
            -59 to SignalStrength.GOOD,
            -60 to SignalStrength.MEDIUM,
            -70 to SignalStrength.WEAK,
            -80 to SignalStrength.VERY_WEAK,
            -95 to SignalStrength.VERY_WEAK
        )
        for (protocol in listOf(DetectionProtocol.WIFI, DetectionProtocol.BLUETOOTH_LE)) {
            expected.forEach { (rssi, strength) ->
                assertEquals("$protocol $rssi", strength, signalReading(protocol, rssi).strength)
            }
        }
    }

    @Test
    fun `zero is a missing measurement, shown as Unknown without a number`() {
        // Rogue AP row in the test drive: "0 dBm (Excellent)"
        val reading = signalReading(DetectionProtocol.WIFI, 0, SignalStrength.EXCELLENT)
        assertEquals("Unknown", reading.label)
        assertEquals("Unknown", reading.shortLabel)
        assertNull(reading.valueText)
        assertTrue(reading.isUnknown)
        assertEquals("Unknown", signalReading(DetectionProtocol.BLUETOOTH_LE, 127).label)
        assertEquals("Unknown", signalReading(DetectionProtocol.CELLULAR, Int.MAX_VALUE).label)
        assertEquals("Unknown", signalReading(DetectionProtocol.WIFI, Int.MIN_VALUE).label)
    }

    @Test
    fun `wifi value is a measurement only between -120 and -10`() {
        assertEquals("Unknown", signalReading(DetectionProtocol.WIFI, -5).label)
        assertEquals("Unknown", signalReading(DetectionProtocol.WIFI, -121).label)
        assertEquals("-10 dBm (Excellent)", signalReading(DetectionProtocol.WIFI, -10).label)
        assertEquals("-120 dBm (Very Weak)", signalReading(DetectionProtocol.WIFI, -120).label)
    }

    @Test
    fun `an unmeasured signal is never close or strong`() {
        fun wifi(rssi: Int, stored: SignalStrength) = com.flockyou.data.model.Detection(
            protocol = DetectionProtocol.WIFI,
            detectionMethod = com.flockyou.data.model.DetectionMethod.SSID_PATTERN,
            deviceType = com.flockyou.data.model.DeviceType.ROGUE_AP,
            rssi = rssi,
            signalStrength = stored,
            threatLevel = com.flockyou.data.model.ThreatLevel.MEDIUM
        )
        // 0 > -50 would read as "very close"
        assertNull(wifi(0, SignalStrength.UNKNOWN).measuredDbm())
        assertNull(wifi(0, SignalStrength.EXCELLENT).measuredDbm())
        assertNull(wifi(-40, SignalStrength.UNKNOWN).measuredDbm())
        assertEquals(-40, wifi(-40, SignalStrength.VERY_WEAK).measuredDbm())
        // No dBm for satellite, GNSS or audio rows
        assertNull(wifi(-40, SignalStrength.GOOD).copy(protocol = DetectionProtocol.SATELLITE).measuredDbm())
        assertNull(wifi(38, SignalStrength.GOOD).copy(protocol = DetectionProtocol.GNSS).measuredDbm())
    }

    @Test
    fun `cellular uses cellular thresholds`() {
        // -95 dBm is a usable LTE signal; the WiFi scale would call it very weak
        assertEquals("-95 dBm (Medium)", signalReading(DetectionProtocol.CELLULAR, -95).label)
        assertEquals("-65 dBm (Excellent)", signalReading(DetectionProtocol.CELLULAR, -65).label)
        assertEquals("-80 dBm (Good)", signalReading(DetectionProtocol.CELLULAR, -80).label)
        assertEquals("-105 dBm (Weak)", signalReading(DetectionProtocol.CELLULAR, -105).label)
        assertEquals("-111 dBm (Very Weak)", signalReading(DetectionProtocol.CELLULAR, -111).label)
    }

    @Test
    fun `modem level findings have no signal`() {
        val reading = signalReading(
            DetectionProtocol.CELLULAR, -50, SignalStrength.EXCELLENT, DetectionSource.SHANNON_SDM
        )
        assertEquals("Unknown", reading.label)
    }

    @Test
    fun `satellite never shows a dBm number`() {
        // Test drive: "-80 dBm (Unknown)". -80 is the filler for a missing level.
        assertEquals("Unknown", signalReading(DetectionProtocol.SATELLITE, -80, SignalStrength.UNKNOWN).label)
        // A level-derived category is shown as the category alone
        val good = signalReading(DetectionProtocol.SATELLITE, -60, SignalStrength.GOOD)
        assertEquals("Good", good.label)
        assertFalse(good.isUnknown)
        assertNull(good.valueText)
    }

    @Test
    fun `a stored UNKNOWN category means the number is a filler, for every protocol`() {
        DetectionProtocol.values().forEach { protocol ->
            assertEquals("$protocol", "Unknown", signalReading(protocol, -100, SignalStrength.UNKNOWN).label)
        }
    }

    @Test
    fun `gnss shows carrier to noise in dB-Hz and audio shows dB, without a WiFi category`() {
        assertEquals("38 dB-Hz", signalReading(DetectionProtocol.GNSS, 38, SignalStrength.EXCELLENT).label)
        assertEquals("Unknown", signalReading(DetectionProtocol.GNSS, 0, SignalStrength.EXCELLENT).label)
        assertEquals("-35 dB", signalReading(DetectionProtocol.AUDIO, -35, SignalStrength.EXCELLENT).label)
    }

    @Test
    fun `no label ever pairs a number with Unknown`() {
        for (protocol in DetectionProtocol.values()) {
            for (stored in SignalStrength.values()) {
                for (rssi in listOf(-200, -120, -80, -44, -1, 0, 1, 38, 127)) {
                    val label = signalReading(protocol, rssi, stored).label
                    assertFalse("$protocol $stored $rssi -> $label", label.contains("(Unknown)"))
                    assertFalse("$protocol $stored $rssi -> $label", label.startsWith("0 "))
                }
            }
        }
    }
}
