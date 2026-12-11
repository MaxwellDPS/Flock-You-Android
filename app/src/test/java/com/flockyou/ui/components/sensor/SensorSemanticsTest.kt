package com.flockyou.ui.components.sensor

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.History
import com.flockyou.data.model.ThreatLevel
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.settings.sensitivitySliderStateDescription
import com.flockyou.ui.components.settings.sensorSettingsRowDescription
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

/** Pure TalkBack text builders of the sensor template and the sensor settings rows. */
class SensorSemanticsTest {

    private val hourMs = 3_600_000L

    // ---- History strip ----------------------------------------------------------------------

    @Test
    fun `history summary names the total and the busiest hour`() {
        val buckets = List(24) { i ->
            when (i) {
                14 -> SensorHourBucket(i * hourMs, 6, ThreatLevel.INFO.severity, "5G")
                3 -> SensorHourBucket(i * hourMs, 2, ThreatLevel.HIGH.severity, "2G")
                else -> SensorHourBucket(i * hourMs, 0, null, null)
            }
        }
        val text = sensorHistoryDescription("Last 24 hours", buckets, null, ZoneOffset.UTC)
        assertTrue(text, text.startsWith("Last 24 hours: 8 events in 2 of 24 hours."))
        assertTrue(text, "Busiest hour: 6 (5G)." in text)
        assertTrue(text, "Most events at 14:00." in text)
        assertTrue(text, "Seen: 2G, 5G." in text)
    }

    @Test
    fun `history summary of no buckets says no data`() {
        val text = sensorHistoryDescription("Last 24 hours", emptyList(), null, ZoneOffset.UTC)
        assertEquals("Last 24 hours: no data.", text)
    }

    @Test
    fun `history summary of all-zero buckets says no events and names no busiest hour`() {
        val buckets = List(24) { SensorHourBucket(it * hourMs, 0, null, null) }
        val text = sensorHistoryDescription("Last 24 hours", buckets, "12 towers · 1 new", ZoneOffset.UTC)
        assertTrue(text, text.startsWith("Last 24 hours: no events in 24 hours."))
        assertFalse(text, "Busiest" in text)
        assertFalse(text, "Most events" in text)
        assertTrue(text, text.endsWith("12 towers · 1 new"))
    }

    @Test
    fun `history summary counts hours with data but no events`() {
        val buckets = listOf(
            SensorHourBucket(0, 0, ThreatLevel.INFO.severity, "4G"),
            SensorHourBucket(hourMs, 0, null, null)
        )
        val text = sensorHistoryDescription("Last 24 hours", buckets, null, ZoneOffset.UTC)
        assertTrue(text, text.startsWith("Last 24 hours: 0 events in 1 of 2 hours."))
        assertFalse(text, "Busiest" in text)
        assertTrue(text, "Seen: 4G." in text)
    }

    // ---- Header status ----------------------------------------------------------------------

    @Test
    fun `header status speaks the label`() {
        assertEquals("Status: Scanning", sensorHeaderStatusDescription(SensorHeaderStatus("Scanning", StatusTone.ACTIVE)))
    }

    @Test
    fun `header status speaks Paused with its reason`() {
        val status = SensorHeaderStatus("Paused", StatusTone.PAUSED, detail = "device idle")
        assertEquals("Status: Paused, device idle", sensorHeaderStatusDescription(status))
    }

    @Test
    fun `header status speaks Paused without a reason`() {
        assertEquals("Status: Paused", sensorHeaderStatusDescription(SensorHeaderStatus("Paused", StatusTone.PAUSED)))
        assertEquals(
            "Status: Paused",
            sensorHeaderStatusDescription(SensorHeaderStatus("Paused", StatusTone.PAUSED, detail = "  "))
        )
    }

    @Test
    fun `header status speaks the Shannon diag detail`() {
        val status = SensorHeaderStatus("Error", StatusTone.ERROR, detail = "Modem diagnostics: diag port busy")
        assertEquals("Status: Error, Modem diagnostics: diag port busy", sensorHeaderStatusDescription(status))
    }

    @Test
    fun `header status does not repeat a detail equal to the label`() {
        val status = SensorHeaderStatus("Idle", StatusTone.INACTIVE, detail = "idle")
        assertEquals("Status: Idle", sensorHeaderStatusDescription(status))
    }

    // ---- Tabs, tones, map -------------------------------------------------------------------

    @Test
    fun `tab description adds a positive badge only`() {
        assertEquals("Anomalies, 2", sensorTabDescription(SensorTab("a", "Anomalies", sensorTabIcon(), badge = 2)))
        assertEquals("Anomalies", sensorTabDescription(SensorTab("a", "Anomalies", sensorTabIcon(), badge = 0)))
        assertEquals("History", sensorTabDescription(SensorTab("h", "History", sensorTabIcon())))
    }

    @Test
    fun `every status tone has a spoken word`() {
        StatusTone.entries.forEach { tone -> assertTrue(tone.name, statusToneDescription(tone).isNotBlank()) }
        assertEquals("Paused", statusToneDescription(StatusTone.PAUSED))
    }

    @Test
    fun `map description counts locations and names the selected one`() {
        val points = listOf(
            MapPoint("1", 0.0, 0.0, StatusTone.ACTIVE, "Tower 48211"),
            MapPoint("2", 1.0, 1.0, StatusTone.WARNING, "Tower 48212")
        )
        assertEquals("Map with 2 locations", observationMapDescription(points, null))
        assertEquals("Map with 2 locations. Selected: Tower 48212", observationMapDescription(points, "2"))
        assertEquals("Map with 1 location", observationMapDescription(points.take(1), "missing"))
    }

    // ---- Sensor settings rows ---------------------------------------------------------------

    @Test
    fun `sensitivity slider speaks value and direction`() {
        assertEquals("50, Default", sensitivitySliderStateDescription(50, 50, moreAlertsAtStart = false))
        assertEquals("60, More alerts than default", sensitivitySliderStateDescription(60, 50, moreAlertsAtStart = false))
        assertEquals("-95, More alerts than default", sensitivitySliderStateDescription(-95, -90, moreAlertsAtStart = true))
        assertEquals("-80, Fewer alerts than default", sensitivitySliderStateDescription(-80, -90, moreAlertsAtStart = true))
    }

    @Test
    fun `sensor settings row description joins name and subtitle`() {
        assertEquals("Wi-Fi, Flock cameras", sensorSettingsRowDescription("Wi-Fi", "Flock cameras"))
        assertEquals("Wi-Fi", sensorSettingsRowDescription("Wi-Fi", " "))
    }

    private fun sensorTabIcon() = Icons.Filled.History
}
