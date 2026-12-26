package com.flockyou.ui.screens

import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/** Pure helpers of the Detections chip row and list (DetectionsFilterBar.kt, DetectionsList.kt). */
class DetectionsFilterBarTest {

    // ---- time range ----

    @Test
    fun `all time has no chip summary`() {
        assertNull(timeRangeChipLabel(TimeRange.ALL_TIME))
    }

    @Test
    fun `preset ranges use the design wording`() {
        assertEquals("Last hour", timeRangeChipLabel(TimeRange.LAST_HOUR))
        assertEquals("Last 24 h", timeRangeChipLabel(TimeRange.LAST_24H))
        assertEquals("Last 7 days", timeRangeChipLabel(TimeRange.LAST_7D))
        assertEquals("Last 30 days", timeRangeChipLabel(TimeRange.LAST_30D))
    }

    @Test
    fun `custom range without both ends reads Custom range`() {
        assertEquals("Custom range", timeRangeChipLabel(TimeRange.CUSTOM))
        assertEquals("Custom range", timeRangeChipLabel(TimeRange.CUSTOM, customStart = 0L))
    }

    @Test
    fun `custom range with both ends shows the dates`() {
        val start = millis(2026, Calendar.MARCH, 3)
        val end = millis(2026, Calendar.MARCH, 5)
        assertEquals("Mar 3 - Mar 5", timeRangeChipLabel(TimeRange.CUSTOM, start, end, Locale.US))
    }

    @Test
    fun `chip options cover every range except all time`() {
        assertEquals(TimeRange.entries.toSet() - TimeRange.ALL_TIME, TIME_RANGE_CHIP_OPTIONS.toSet())
        TimeRange.entries.forEach { assertTrue(timeRangeOptionLabel(it).isNotBlank()) }
    }

    // ---- sensors ----

    @Test
    fun `protocol summary is null with no selection`() {
        assertNull(protocolChipSummary(emptySet()))
    }

    @Test
    fun `protocol summary names a single sensor`() {
        assertEquals("Bluetooth LE", protocolChipSummary(setOf(DetectionProtocol.BLUETOOTH_LE)))
    }

    @Test
    fun `protocol summary counts several sensors`() {
        assertEquals(
            "2 sensors",
            protocolChipSummary(setOf(DetectionProtocol.WIFI, DetectionProtocol.CELLULAR))
        )
    }

    // ---- other chips ----

    @Test
    fun `min threat chip reads MEDIUM and up by default`() {
        assertEquals("MEDIUM and up", minThreatChipLabel(null))
        assertEquals("MEDIUM and up", minThreatChipLabel(ThreatLevel.MEDIUM))
        assertEquals("HIGH and up", minThreatChipLabel(ThreatLevel.HIGH))
    }

    @Test
    fun `false positive chip labels`() {
        assertEquals("Show FPs (4 hidden)", falsePositiveChipLabel(hideFalsePositives = true, hiddenCount = 4))
        assertEquals("FP filter on", falsePositiveChipLabel(hideFalsePositives = true, hiddenCount = 0))
        assertEquals("Hide FPs", falsePositiveChipLabel(hideFalsePositives = false, hiddenCount = 4))
    }

    @Test
    fun `baseline chip labels`() {
        assertEquals("Baseline hidden (3)", baselineChipLabel(hideBaseline = true, baselineCount = 3))
        assertEquals("Hide baseline (3)", baselineChipLabel(hideBaseline = false, baselineCount = 3))
    }

    @Test
    fun `advanced summary shows threshold and match mode`() {
        assertEquals("FP threshold 0.60 · Match ALL", advancedFilterSummary(0.6f, matchAll = true))
        assertEquals("FP threshold 0.75 · Match ANY", advancedFilterSummary(0.75f, matchAll = false))
    }

    @Test
    fun `threshold menu offers the default and labels the score`() {
        assertTrue(DetectionFilterUiState().fpFilterThreshold in FP_THRESHOLD_OPTIONS)
        assertTrue(FP_THRESHOLD_OPTIONS.all { it > 0f && it < 1f })
        assertEquals("Hide at 0.60 or more", fpThresholdOptionLabel(0.6f))
    }

    @Test
    fun `threat level summary names one or two levels, counts more`() {
        assertNull(threatLevelChipSummary(emptySet()))
        assertEquals("HIGH", threatLevelChipSummary(setOf(ThreatLevel.HIGH)))
        assertEquals("CRITICAL + HIGH", threatLevelChipSummary(setOf(ThreatLevel.HIGH, ThreatLevel.CRITICAL)))
        assertEquals("3 levels", threatLevelChipSummary(setOf(ThreatLevel.HIGH, ThreatLevel.LOW, ThreatLevel.INFO)))
    }

    @Test
    fun `threat level options run most severe first`() {
        assertEquals(ThreatLevel.CRITICAL, THREAT_LEVEL_CHIP_OPTIONS.first())
        assertEquals(ThreatLevel.INFO, THREAT_LEVEL_CHIP_OPTIONS.last())
        assertEquals(ThreatLevel.entries.size, THREAT_LEVEL_CHIP_OPTIONS.size)
    }

    @Test
    fun `device type summary names one type, counts more`() {
        assertNull(deviceTypeChipSummary(emptySet()))
        assertEquals("FLOCK SAFETY CAMERA", deviceTypeChipSummary(setOf(DeviceType.FLOCK_SAFETY_CAMERA)))
        assertEquals("2 types", deviceTypeChipSummary(setOf(DeviceType.FLOCK_SAFETY_CAMERA, DeviceType.AIRTAG)))
    }

    @Test
    fun `device type options list present types by count, then selected absent ones`() {
        fun det(type: DeviceType) = com.flockyou.data.model.Detection(
            protocol = com.flockyou.data.model.DetectionProtocol.BLUETOOTH_LE,
            detectionMethod = com.flockyou.data.model.DetectionMethod.BLE_DEVICE_NAME,
            deviceType = type,
            threatLevel = ThreatLevel.LOW,
            threatScore = 10,
            rssi = -70,
            signalStrength = com.flockyou.data.model.SignalStrength.MEDIUM
        )
        val detections = listOf(det(DeviceType.AIRTAG), det(DeviceType.FLOCK_SAFETY_CAMERA), det(DeviceType.AIRTAG))
        assertEquals(
            listOf(DeviceType.AIRTAG, DeviceType.FLOCK_SAFETY_CAMERA, DeviceType.TILE_TRACKER),
            deviceTypeFilterOptions(detections, setOf(DeviceType.TILE_TRACKER, DeviceType.AIRTAG))
        )
    }

    @Test
    fun `device type chip replaces underscores`() {
        assertEquals("FLOCK SAFETY CAMERA", deviceTypeChipLabel(DeviceType.FLOCK_SAFETY_CAMERA))
    }

    // ---- list helpers ----

    @Test
    fun `reviewed and user false positives are safe rows`() {
        assertTrue(isSafeRow("USER_REVIEWED"))
        assertTrue(isSafeRow("USER_MARKED_FP"))
    }

    @Test
    fun `other categories are not safe rows`() {
        assertFalse(isSafeRow(null))
        assertFalse(isSafeRow("USER_CONFIRMED_THREAT"))
        assertFalse(isSafeRow("USER_REPORTED"))
        assertFalse(isSafeRow("COMMON_CONSUMER_DEVICE"))
    }

    @Test
    fun `group header label is upper case`() {
        assertEquals("TODAY", detectionGroupHeaderLabel("Today"))
    }

    private fun millis(year: Int, month: Int, day: Int): Long =
        Calendar.getInstance(TimeZone.getDefault(), Locale.US).apply {
            clear()
            set(year, month, day, 12, 0)
        }.timeInMillis
}
