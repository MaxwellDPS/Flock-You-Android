package com.flockyou.ai

import android.util.Log
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionAddress
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.RogueWifiMonitor.FollowingNetworkAnalysis
import com.flockyou.service.RogueWifiMonitor.SignalTrend
import com.flockyou.service.RogueWifiMonitor.TimePattern
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The `macAddress` column is only called a MAC in prompts and rule-based descriptions when it
 * holds a hardware address; a synthetic row key is labelled as a source key.
 */
class PromptAddressLabelTest {

    private val macLabelLine = Regex("\\bMAC(?: Address)?:")
    private val floodKey = DetectionAddress.FLOOD_ROW_PREFIX + "5180"

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any()) } returns 0
        every { Log.e(any(), any(), any()) } returns 0
    }

    @After
    fun tearDown() {
        unmockkStatic(Log::class)
    }

    private fun bleDetection(mac: String?) = Detection(
        id = "ble1",
        protocol = DetectionProtocol.BLUETOOTH_LE,
        detectionMethod = DetectionMethod.BLE_DEVICE_NAME,
        deviceType = DeviceType.AIRTAG,
        macAddress = mac,
        rssi = -70,
        signalStrength = SignalStrength.MEDIUM,
        threatLevel = ThreatLevel.MEDIUM,
        threatScore = 50
    )

    private fun floodDetection() = Detection(
        id = "flood1",
        protocol = DetectionProtocol.WIFI,
        detectionMethod = DetectionMethod.WIFI_CHANNEL_RESERVATION_FLOOD,
        deviceType = DeviceType.RF_JAMMER,
        deviceName = "Long channel reservations (channel 36)",
        macAddress = floodKey,
        rssi = -60,
        signalStrength = SignalStrength.MEDIUM,
        threatLevel = ThreatLevel.MEDIUM,
        threatScore = 55
    )

    private fun following() = FollowingNetworkAnalysis(
        sightingCount = 4,
        distinctLocations = 3,
        avgTimeBetweenSightingsMs = 600_000L,
        timePattern = TimePattern.RANDOM,
        trackingDurationMs = 3_600_000L,
        pathCorrelation = 0.5f,
        leadsUser = false,
        lagTimeMs = null,
        totalDistanceTraveledMeters = 1_000.0,
        signalConsistency = 0.5f,
        signalTrend = SignalTrend.STABLE,
        avgSignalStrength = -65,
        signalVariance = 2f,
        likelyMobile = true,
        vehicleMounted = false,
        possibleFootSurveillance = false,
        followingConfidence = 60f,
        followingDurationMs = 3_600_000L,
        riskIndicators = emptyList()
    )

    private fun allOutputs(d: Detection): List<String> = listOf(
        DescriptionGenerator.generateEnterpriseDescription(d).technicalDetails,
        EnrichedPromptTemplates.buildWifiFollowingEnrichedPrompt(d, following()),
        RuleBasedAnalyzer().analyzeQuick(d).technicalDetails.orEmpty(),
        BatchPromptTemplates.buildTrackerBatchPrompt(
            DetectionBatch(listOf(d), groupKey = "g", priority = 1, batchId = "b", createdAt = 0L)
        )
    )

    @Test
    fun `labels follow DetectionAddress`() {
        assertEquals("MAC", promptAddressLabel("AA:BB:CC:DD:EE:FF", "MAC"))
        assertEquals(SOURCE_KEY_LABEL, promptAddressLabel(floodKey, "MAC"))
        assertEquals(IDENTIFIER_LABEL, promptAddressLabel("0f8a2c1e-uuid", "MAC"))
        assertNull(promptAddressLabel(null, "MAC"))
        assertNull(promptAddressLine(null, "MAC"))
        assertEquals("Source key (not a device address): $floodKey", promptAddressLine(floodKey, "MAC") { it.take(3) })
    }

    @Test
    fun `real BLE MAC is still labelled MAC`() {
        allOutputs(bleDetection("AA:BB:CC:DD:EE:FF")).forEach { out ->
            assertTrue(out, macLabelLine.containsMatchIn(out))
            assertFalse(out, out.contains("Source key"))
        }
    }

    @Test
    fun `synthetic raw-frame key is a source key, never a MAC`() {
        allOutputs(floodDetection()).forEach { out ->
            assertTrue(out, out.contains("Source key (not a device address): $floodKey"))
            assertFalse(out, macLabelLine.containsMatchIn(out))
        }
    }

    @Test
    fun `null macAddress produces no address line`() {
        allOutputs(bleDetection(null)).forEach { out ->
            assertFalse(out, macLabelLine.containsMatchIn(out))
            assertFalse(out, out.contains("Source key"))
            assertFalse(out, out.contains("$IDENTIFIER_LABEL:"))
        }
    }
}
