package com.flockyou.ui.components.sensor

import androidx.compose.ui.graphics.vector.ImageVector
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.ThreatLevel
import com.flockyou.monitoring.GnssSatelliteMonitor
import com.flockyou.monitoring.SatelliteMonitor
import com.flockyou.service.CellularMonitor
import com.flockyou.service.RfSignalAnalyzer
import com.flockyou.service.RogueWifiMonitor
import com.flockyou.service.UltrasonicDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every value of every enum the sensor screens used to draw as an emoji resolves to a Material icon. The mappings are
 * exhaustive `when`s, so this mainly pins that none of them throws and that each returns a named vector.
 */
class SensorIconsTest {

    private fun <E : Enum<E>> assertAllMapped(name: String, values: List<E>, icon: (E) -> ImageVector) {
        assertTrue("$name has no values", values.isNotEmpty())
        for (value in values) {
            val vector = icon(value)
            assertNotNull("$name.${value.name} has no icon", vector)
            assertTrue("$name.${value.name} icon has no name", vector.name.isNotBlank())
        }
    }

    @Test
    fun `cellular event types`() =
        assertAllMapped("CellularEventType", CellularMonitor.CellularEventType.entries) { it.icon() }

    @Test
    fun `cellular event types include the new upgrade and LAC TAC values`() {
        val names = CellularMonitor.CellularEventType.entries.map { it.name }
        assertTrue("NETWORK_UPGRADE" in names)
        assertTrue("LAC_TAC_CHANGE" in names)
    }

    @Test
    fun `cellular anomaly types`() =
        assertAllMapped("CellularMonitor.AnomalyType", CellularMonitor.AnomalyType.entries) { it.icon() }

    @Test
    fun `wifi anomaly types`() =
        assertAllMapped("WifiAnomalyType", RogueWifiMonitor.WifiAnomalyType.entries) { it.icon() }

    @Test
    fun `wifi event types`() =
        assertAllMapped("WifiEventType", RogueWifiMonitor.WifiEventType.entries) { it.icon() }

    @Test
    fun `rf anomaly types`() =
        assertAllMapped("RfAnomalyType", RfSignalAnalyzer.RfAnomalyType.entries) { it.icon() }

    @Test
    fun `rf event types`() =
        assertAllMapped("RfEventType", RfSignalAnalyzer.RfEventType.entries) { it.icon() }

    @Test
    fun `rf noise levels`() =
        assertAllMapped("NoiseLevel", RfSignalAnalyzer.NoiseLevel.entries) { it.icon() }

    @Test
    fun `rf environment risks`() =
        assertAllMapped("EnvironmentRisk", RfSignalAnalyzer.EnvironmentRisk.entries) { it.icon() }

    @Test
    fun `rf noise levels and environment risks use a distinct glyph per level`() {
        val noise = RfSignalAnalyzer.NoiseLevel.entries.map { it.icon().name }
        assertEquals(noise.size, noise.toSet().size)
        val risk = RfSignalAnalyzer.EnvironmentRisk.entries.map { it.icon().name }
        assertEquals(risk.size, risk.toSet().size)
    }

    @Test
    fun `ultrasonic anomaly types`() =
        assertAllMapped("UltrasonicAnomalyType", UltrasonicDetector.UltrasonicAnomalyType.entries) { it.icon() }

    @Test
    fun `ultrasonic event types`() =
        assertAllMapped("UltrasonicEventType", UltrasonicDetector.UltrasonicEventType.entries) { it.icon() }

    @Test
    fun `gnss anomaly types`() =
        assertAllMapped("GnssAnomalyType", GnssSatelliteMonitor.GnssAnomalyType.entries) { it.icon() }

    @Test
    fun `satellite anomaly types`() =
        assertAllMapped("SatelliteAnomalyType", SatelliteMonitor.SatelliteAnomalyType.entries) { it.icon() }

    @Test
    fun `satellite anomaly severities`() =
        assertAllMapped("AnomalySeverity", SatelliteMonitor.AnomalySeverity.entries) { it.icon() }

    @Test
    fun `detection protocols`() =
        assertAllMapped("DetectionProtocol", DetectionProtocol.entries) { it.icon() }
}

/** Pure helpers of the sensor components. */
class SensorComponentLogicTest {

    @Test
    fun `bar fractions scale with count and keep a tick for empty hours`() {
        val buckets = listOf(
            SensorHourBucket(0, 0, null, null),
            SensorHourBucket(1, 2, ThreatLevel.INFO.severity, "4G"),
            SensorHourBucket(2, 4, ThreatLevel.HIGH.severity, "2G"),
            SensorHourBucket(3, 0, ThreatLevel.INFO.severity, "5G")
        )
        val f = sensorBarFractions(buckets)
        assertEquals(4, f.size)
        assertTrue("empty hour is a small tick", f[0] > 0f && f[0] < f[3])
        assertEquals(1f, f[2], 0.0001f)
        assertTrue("half the busiest hour is between min and max", f[1] > f[3] && f[1] < f[2])
        assertTrue("an hour with data but no count is still visible", f[3] >= 0.25f - 0.0001f)
    }

    @Test
    fun `bar fractions handle no data at all`() {
        val f = sensorBarFractions(List(24) { SensorHourBucket(it.toLong(), 0, null, null) })
        assertEquals(24, f.size)
        assertTrue(f.all { it > 0f && it < 0.25f })
        assertTrue(sensorBarFractions(emptyList()).isEmpty())
    }

    @Test
    fun `history description summarises totals busiest hour and labels`() {
        val text = sensorHistoryDescription(
            "Last 24 hours",
            listOf(
                SensorHourBucket(0, 3, 0, "5G"),
                SensorHourBucket(1, 6, 3, "2G"),
                SensorHourBucket(2, 0, null, null)
            ),
            "12 towers · 1 new"
        )
        assertTrue(text, text.startsWith("Last 24 hours: 9 events in 2 of 3 hours."))
        assertTrue(text, "Busiest hour: 6 (2G)." in text)
        assertTrue(text, "Seen: 5G, 2G." in text)
        assertTrue(text, text.endsWith("12 towers · 1 new"))
    }

    @Test
    fun `relative time labels`() {
        val now = 10L * 24 * 3_600_000
        assertEquals("Just now", sensorRelativeTime(now - 5_000, now))
        assertEquals("4 min ago", sensorRelativeTime(now - 4 * 60_000, now))
        assertEquals("3 h ago", sensorRelativeTime(now - 3 * 3_600_000, now))
        assertEquals("2 d ago", sensorRelativeTime(now - 2 * 24 * 3_600_000, now))
        assertTrue(sensorRelativeTime(now - 9L * 24 * 3_600_000, now).isNotBlank())
    }

    @Test
    fun `diagnostics formatting`() {
        assertEquals(null, diagnosticsTime(null))
        assertEquals(null, diagnosticsTime(0))
        assertNotNull(diagnosticsTime(1_700_000_000_000))
        assertEquals("97.5%", diagnosticsPercent(0.975))
        assertEquals("12.3 ms", diagnosticsMillis(12.34))
    }
}
