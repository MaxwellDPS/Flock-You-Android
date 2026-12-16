package com.flockyou.ui.screens.cellhistory

import com.flockyou.service.CellularMonitor
import com.flockyou.ui.components.viz.entries
import org.junit.Assert.assertTrue
import org.junit.Test

/** The tower screen's advanced Technical details show every row of the former key/value list. */
class CellTowerTechnicalGroupsTest {

    private val full = CellularMonitor.SeenCellTower(
        cellId = "12345", lac = 1, tac = 2, mcc = "310", mnc = "260", operator = "T-Mobile", networkType = "LTE",
        networkGeneration = "4G", firstSeen = 1_700_000_000_000L, lastSeen = 1_700_000_360_000L, seenCount = 4,
        minSignal = -110, maxSignal = -80, lastSignal = -90, latitude = 1.0, longitude = 2.0, isTrusted = true,
        pci = 7, psc = 8, arfcn = 66486, arfcnKind = "EARFCN", bands = "B66", bandwidthKhz = 20000, simSlot = 1,
        subscriptionId = 3, lastRsrp = -101, lastRsrq = -14, lastSinr = 3, lastTimingAdvance = 12,
        encryption = "EEA0 (none)", rat = "LTE"
    )

    private val sparse = full.copy(
        lac = null, tac = null, mcc = null, mnc = null, pci = null, psc = null, arfcn = null, arfcnKind = null,
        bands = null, bandwidthKhz = null, simSlot = null, subscriptionId = null, lastRsrp = null, lastRsrq = null,
        lastSinr = null, lastTimingAdvance = null, encryption = null, rat = null, latitude = null
    )

    private val load = TowerLoadState(
        sightingsLoaded = 50, sightingCount = 120, sightingsLoading = true, sightingsEndReached = false,
        eventsLoaded = 3, eventCount = 3, eventsLoading = false, eventsEndReached = true, mapPoints = 40,
        selectedSightingId = "s-7", ephemeral = false
    )

    private fun norm(value: String?): String = value?.takeIf { it.isNotBlank() } ?: "—"

    @Test
    fun `advanced groups hold every simple row and every advanced row`() {
        for (tower in listOf(full, sparse)) {
            val shown = towerTechnicalGroups(tower, load).entries().map { it.first to norm(it.second) }
            val expected = towerTechnicalRows(tower) + listOf(
                "Subscription ID" to (tower.subscriptionId?.toString() ?: "Unknown"),
                "Last location (your phone)" to if (tower.latitude != null) "1.00000, 2.00000" else "Unknown",
                "Sightings loaded" to "50 of 120",
                "Events loaded" to "3 of 3",
                "Map points" to "40",
                "Selected sighting" to "s-7",
                // Booleans are flags now: the former "true" / "false" read "Yes" / "No".
                "Sightings loading" to "Yes",
                "All sightings loaded" to "No",
                "Events loading" to "No",
                "All events loaded" to "Yes",
                "Ephemeral mode (not saved)" to "No"
            )
            expected.forEach { (label, value) ->
                assertTrue("missing $label = $value in $shown", (label to norm(value)) in shown)
            }
        }
    }
}
