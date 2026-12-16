package com.flockyou.ui.screens

import com.flockyou.data.model.ThreatLevel
import com.flockyou.detection.tpms.TpmsFollowingAssessment
import com.flockyou.detection.tpms.TpmsOwnership
import com.flockyou.detection.tpms.TpmsSensorRecord
import com.flockyou.detection.tpms.TpmsSensorView
import com.flockyou.detection.tpms.TpmsUiState
import com.flockyou.ui.components.sensor.diagnosticsTime
import com.flockyou.ui.components.viz.TechGroup
import com.flockyou.ui.components.viz.entries
import org.junit.Assert.assertTrue
import org.junit.Test

/** The TPMS advanced technical panels show every row of the key/value lists they replaced. */
class TpmsTechGroupsTest {

    private fun norm(value: String?): String = value?.takeIf { it.isNotBlank() } ?: "—"

    private fun assertShown(rows: List<Pair<String, String?>>, groups: List<TechGroup>) {
        val shown = groups.entries().map { it.first to norm(it.second) }
        rows.forEach { (label, value) ->
            assertTrue("missing $label = ${norm(value)} in $shown", (label to norm(value)) in shown)
        }
    }

    private fun sensor(readings: Boolean, reasons: List<String>) = TpmsSensorView(
        record = TpmsSensorRecord(
            sensorId = "0x1A2B3C4D", protocol = "Schrader", frequencyHz = 315_000_000L,
            firstSeen = 1_700_000_000_000L, lastSeen = 1_700_003_600_000L, sightingCount = 6, lastRssi = -77,
            lastPressureKpa = if (readings) 230.4 else null, lastTemperatureC = if (readings) 21.6 else null,
            places = emptyList(), episodeStarts = emptyList(), days = emptyList()
        ),
        ownership = TpmsOwnership.FOREIGN,
        assessment = TpmsFollowingAssessment(
            distinctLocations = 3, episodes = 2, days = 1, sightings = 6, currentEpisodeMs = 60_000L, score = 72,
            isFollowing = true, threatLevel = ThreatLevel.HIGH, ownVehicleCandidate = false, reasons = reasons
        )
    )

    @Test
    fun `summary groups show every former row`() {
        val state = TpmsUiState(enabled = true, tripsObserved = 4, framesReceived = 120, hasLocation = false)
        assertShown(
            listOf(
                "Trips observed" to "4",
                "Frames received" to "120",
                "Has location" to "No",
                "Detection enabled" to "Yes"
            ),
            tpmsSummaryGroups(state)
        )
    }

    @Test
    fun `sensor groups show every former row`() {
        for (readings in listOf(true, false)) {
            val reasons = if (readings) listOf("Seen at 3 places", "2 encounters") else emptyList()
            val s = sensor(readings, reasons)
            val rows = tpmsSensorRows(s.record) + listOf(
                "Last RSSI" to "-77 dBm",
                "First seen" to diagnosticsTime(s.record.firstSeen),
                "Last seen" to diagnosticsTime(s.record.lastSeen),
                "Ownership" to "FOREIGN",
                "Score" to "72/100",
                "Threat level" to "HIGH",
                "Encounters" to "2",
                "Days heard" to "1"
            ) + if (reasons.isNotEmpty()) listOf("Reasons" to reasons.joinToString("\n")) else emptyList()
            assertShown(rows, tpmsSensorGroups(s))
            if (readings) {
                assertShown(listOf("Frequency" to "315.00 MHz", "Last pressure" to "230 kPa", "Last temperature" to "22 °C"), tpmsSensorGroups(s))
            }
        }
    }
}
