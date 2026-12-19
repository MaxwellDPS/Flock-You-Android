package com.flockyou.ui.screens

import com.flockyou.monitoring.SatelliteMonitor.SatelliteCellInfo
import com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionEvent
import com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionState
import com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionType
import com.flockyou.monitoring.SatelliteMonitor.SatelliteModemState
import com.flockyou.monitoring.SatelliteMonitor.TerrestrialLink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SatelliteLinkExplainedTest {

    private val since = 1_700_000_000_000L

    private fun List<SatLinkField>.value(label: String) = firstOrNull { it.label == label }?.value

    @Test
    fun `a PLMN is split into country and operator code, other text is left alone`() {
        assertEquals("310 260", satPlmnText("310260"))
        assertEquals("262 02", satPlmnText("26202"))
        assertEquals("T-Mobile", satPlmnText("T-Mobile"))
        assertEquals("1234", satPlmnText("1234"))
    }

    @Test
    fun `a dBm value carries the word of the app's cellular scale`() {
        assertEquals("-95 dBm · Medium", satDbmText(-95))
        assertEquals("-85 dBm · Good", satDbmText(-85))
        assertEquals("-140 dBm · Very weak", satDbmText(-140))
        assertEquals("-40 dBm · Excellent", satDbmText(-40))
    }

    @Test
    fun `between connections the ground network is shown`() {
        val state = SatelliteConnectionState(terrestrial = TerrestrialLink("T-Mobile", "310260", -95))
        val fields = satLiveLinkFields(state, emptyList())
        assertEquals("310 260", fields.value("Network code"))
        assertEquals("-95 dBm · Medium", fields.value("Tower signal"))
        assertNull(fields.value("Connected for"))
        assertNull(fields.value("Satellite radio"))
    }

    @Test
    fun `nothing is invented when nothing was read`() {
        assertTrue(satLiveLinkFields(null, emptyList()).isEmpty())
        assertTrue(satLiveLinkFields(SatelliteConnectionState(), emptyList()).isEmpty())
        assertTrue(satLinkSignalFields(SatelliteConnectionState(isConnected = true)).isEmpty())
        assertTrue(satServingCellFields(SatelliteConnectionState(isConnected = true)).isEmpty())
    }

    @Test
    fun `a connection shows how long, the network code and the tower signal before the switch`() {
        val state = SatelliteConnectionState(
            isConnected = true,
            connectionType = SatelliteConnectionType.T_MOBILE_STARLINK,
            operatorName = "310260",
            connectedSince = since,
            modemState = SatelliteModemState.CONNECTED
        )
        val history = listOf(
            SatelliteConnectionEvent(since - 60_000, SatelliteConnectionType.T_MOBILE_STARLINK, "old", true, -70, 5_000),
            SatelliteConnectionEvent(since, SatelliteConnectionType.T_MOBILE_STARLINK, "T-Mobile SpaceX", false, -101)
        )
        val fields = satLiveLinkFields(state, history)
        assertEquals(since, fields.first { it.label == "Connected for" }.sinceMs)
        assertEquals("310 260", fields.value("Network code"))
        assertEquals("-101 dBm · Weak", fields.value("Tower signal before"))
        assertEquals("Connected", fields.value("Satellite radio"))
        assertTrue(fields.all { it.label == "Connected for" || it.value.isNotBlank() })
    }

    @Test
    fun `an operator name that is not a code is labelled operator`() {
        val state = SatelliteConnectionState(isConnected = true, operatorName = "T-Mobile", connectedSince = since)
        assertEquals("T-Mobile", satLiveLinkFields(state, emptyList()).value("Operator"))
    }

    @Test
    fun `signal and serving cell list only what the phone reported, each with an explanation`() {
        val state = SatelliteConnectionState(
            isConnected = true,
            signalStrength = 2,
            // 436000 * 5 kHz = 2180 MHz, inside the n256 downlink
            cellInfo = SatelliteCellInfo(plmn = "310260", nrarfcn = 436_000, tac = 12, ssRsrp = -110)
        )
        val signal = satLinkSignalFields(state)
        assertEquals(listOf("Level", "Reference power (SS-RSRP)"), signal.map { it.label })
        assertEquals("2 of 4", signal.value("Level"))

        val cell = satServingCellFields(state)
        assertEquals("310 260", cell.value("Network code (PLMN)"))
        assertEquals("2180 MHz", cell.value("Frequency"))
        assertEquals("436000", cell.value("Channel (NR-ARFCN)"))
        assertNotNull(cell.value("Band"))
        assertEquals("12", cell.value("Tracking area (TAC)"))
        assertNull(cell.value("Cell ID (NCI)"))
        (signal + cell).forEach { assertTrue(it.label, !it.note.isNullOrBlank()) }
    }

    @Test
    fun `a channel outside the satellite bands says so`() {
        val state = SatelliteConnectionState(isConnected = true, nrarfcn = 520_000)
        assertEquals("Not a satellite band", satServingCellFields(state).value("Band"))
    }

    @Test
    fun `provisioning is shown only when the platform has said`() {
        assertNull(satLiveLinkFields(SatelliteConnectionState(), emptyList()).value("Set up for satellite"))
        assertEquals("Yes", satLiveLinkFields(SatelliteConnectionState(provisioned = true), emptyList()).value("Set up for satellite"))
        assertEquals("No", satLiveLinkFields(SatelliteConnectionState(provisioned = false), emptyList()).value("Set up for satellite"))
    }

    @Test
    fun `a history row says how long it lasted and the tower signal it left`() {
        val closed = SatelliteConnectionEvent(since, SatelliteConnectionType.SKYLO_NTN, "Skylo", false, -95, 725_000)
        assertEquals("Lasted 12 min 5 s · tower signal before: -95 dBm · Medium", satHistoryDetailText(closed))
        val open = SatelliteConnectionEvent(since, SatelliteConnectionType.SKYLO_NTN, "Skylo", true, null)
        assertEquals("Ongoing", satHistoryDetailText(open))

        val rows = satelliteHistoryRows(listOf(closed, open.copy(timestamp = since + 1)), advanced = true, nowMs = since + 10)
        assertEquals(listOf(null, SAT_UNEXPECTED_NOTE), rows.map { it.unexpectedNote })
    }
}
