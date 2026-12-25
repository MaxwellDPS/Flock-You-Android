package com.flockyou.ui.screens

import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.ScanStatistics
import com.flockyou.service.SeenDevice
import com.flockyou.service.SubsystemStatus
import com.flockyou.ui.components.UiTimeFormat
import com.flockyou.ui.components.viz.TechGroup
import com.flockyou.ui.components.viz.entries
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Bluetooth advanced technical panel shows every row of the key/value list it replaced. */
class BluetoothTechGroupsTest {

    private val settings = BleScanSettingsUi(
        bleScanDurationSeconds = 25, enableBleScanning = true, continuousScan = false, baseWindowSeconds = 25,
        baseGapSeconds = 5, privilegeModeName = "Sideload", batteryModeName = "Balanced", autoBatteryAdaptive = false
    )

    private val strongestDevice = SeenDevice(id = "AA:BB", name = "Tag", type = "BLE", rssi = -41)

    private fun model(strongest: Boolean, stats: ScanStatistics) = BluetoothScreenModel(
        state = BluetoothSensorUiState(
            isScanning = true,
            bleStatus = SubsystemStatus.Active,
            scanStats = stats,
            seenBleDevices = listOf(strongestDevice),
            trackerCount24h = 2
        ),
        detections = emptyList(),
        trackerDetections = emptyList(),
        otherDetections = emptyList(),
        nearbyPreview = emptyList(),
        trackerNearby = emptyList(),
        nearbyTotal = 7,
        trackersNearby = 1,
        ownNearby = 2,
        latestTrackerDetectionId = null,
        bannerLevel = ThreatLevel.MEDIUM,
        bannerBody = "",
        radio = BleRadioSummary(
            advertsPerSecondLabel = "12.5",
            randomAddressCount = 5,
            connectableCount = 3,
            strongest = if (strongest) {
                NearbyDeviceRowModel(
                    key = "k", device = strongestDevice, isBle = true, tag = null, isRandomAddress = true,
                    idLine = "Tag", idLineFull = "Tag · AA:BB", signalBars = 4, locateTarget = null
                )
            } else {
                null
            },
            manufacturerIdSummary = if (strongest) "004C ×9 · 0075 ×3" else "",
            manufacturerIdAll = if (strongest) "004C ×9 · 0075 ×3 · 00E0 ×1" else "",
            addressTypeSummary = if (strongest) "random resolvable ×5 · public ×2" else ""
        )
    )

    private fun norm(value: String?): String = value?.takeIf { it.isNotBlank() } ?: "—"

    private fun assertShown(rows: List<Pair<String, String?>>, groups: List<TechGroup>) {
        val shown = groups.entries().map { it.first to norm(it.second) }
        rows.forEach { (label, value) ->
            assertTrue("missing $label = ${norm(value)} in $shown", (label to norm(value)) in shown)
        }
    }

    @Test
    fun `groups show every former row`() {
        for (full in listOf(true, false)) {
            val stats = ScanStatistics(
                totalBleScans = 30, bleDevicesSeen = 18,
                lastBleSuccessTime = if (full) 1_700_000_000_000L else null
            )
            val m = model(full, stats)
            assertShown(
                listOf(
                    "Scan mode" to bleScanModeLine(settings),
                    "Adverts / s" to "12.5",
                    "Address rotation" to "5 random of 7 devices",
                    "Strongest" to if (full) "Tag · AA:BB -41 dBm" else null,
                    "Mfr IDs" to m.radio.manufacturerIdSummary,
                    "Spam window" to bleSpamWindowLine(),
                    "Your devices" to "2",
                    "Total BLE scans" to "30",
                    "Last BLE success" to if (full) UiTimeFormat.format(1_700_000_000_000L, BLE_DATE_TIME_PATTERN) else "Never",
                    "BLE devices seen" to "18",
                    "BLE scan duration setting" to "25 s",
                    "Scan type" to "Duty-cycled (sideload)",
                    "Base scan window" to "25 s",
                    "Base gap between scans" to "5 s",
                    "BLE scanning enabled" to "Yes",
                    "Battery mode" to "Balanced",
                    "Auto battery mode" to "No",
                    "Privilege mode" to "Sideload",
                    "Connectable devices" to "3",
                    "Address types" to m.radio.addressTypeSummary,
                    "Scanning" to "Yes",
                    "Subsystem status" to "Active",
                    "Seen BLE devices (list)" to "1",
                    "Seen BLE devices (unique keys)" to "7",
                    "Detections, 24 h (shown, cap $BLE_DETECTIONS_24H_CAP + trackers)" to "0",
                    "Detections, 24 h (unique ids)" to "0",
                    "Tracker detections, 24 h" to "2",
                    "Trackers among seen devices" to "1",
                    "History buckets" to "0"
                ),
                bleTechnicalGroups(m, settings)
            )
        }
    }
}
