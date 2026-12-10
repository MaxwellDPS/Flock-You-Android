package com.flockyou.ai.correlation

import android.util.Log
import com.flockyou.ai.LlmEngineManager
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.ui.components.MdBlock
import com.flockyou.ui.components.attackerControlledText
import com.flockyou.ui.components.parseMarkdownLite
import com.flockyou.ui.components.scoreLabel
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Wording of the "Following Pattern" alert card, end to end from the analyzer to the parsed card text. */
class FollowingAlertWordingTest {

    private lateinit var analyzer: CrossDomainAnalyzer

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        analyzer = CrossDomainAnalyzer(mockk<LlmEngineManager>(relaxed = true))
        analyzer.updateConfig(CorrelationConfig(enableLlmEnhancement = false))
    }

    @After
    fun tearDown() {
        unmockkStatic(Log::class)
    }

    private fun tracker(type: DeviceType, mac: String?, name: String? = null) = Detection(
        id = "row-${type.name}",
        protocol = DetectionProtocol.BLUETOOTH_LE,
        detectionMethod = DetectionMethod.BLE_DEVICE_NAME,
        deviceType = type,
        deviceName = name,
        macAddress = mac,
        rssi = -60,
        signalStrength = SignalStrength.GOOD,
        latitude = 40.0,
        longitude = -75.0,
        threatLevel = ThreatLevel.HIGH
    )

    private suspend fun followingAlert(row: Detection): CorrelatedThreat {
        val now = System.currentTimeMillis()
        analyzer.recordSighting(row, row.copy(latitude = 40.000, timestamp = now - 41 * 60_000))
        analyzer.recordSighting(row, row.copy(latitude = 40.010, timestamp = now - 20 * 60_000))
        analyzer.recordSighting(row, row.copy(latitude = 40.020, timestamp = now - 1_000))
        return analyzer.analyzeCorrelations(emptyList()).correlatedThreats
            .single { it.correlationType == CorrelationType.FOLLOWING_PATTERN }
    }

    @Test
    fun `article, capitals and duration read as a sentence`() = runTest {
        val alert = followingAlert(tracker(DeviceType.AIRTAG, "C0:FF:EE:00:11:22"))
        val text = alert.analysis
        // Was: "A apple airtag with identifier ..." and "following for approximately 0h 41m"
        assertTrue(text, text.contains("An ${DeviceType.AIRTAG.displayName} with identifier 'C0:FF:EE:00:11:22'"))
        assertFalse(text, text.contains("A apple"))
        assertFalse(text, Regex("\\d+h \\d+m").containsMatchIn(text))
        assertTrue(text, text.contains("for about 4") && text.contains("minutes"))
        assertTrue(text, text.contains("at 3 distinct locations"))
    }

    @Test
    fun `consonant device types take 'A'`() = runTest {
        val alert = followingAlert(tracker(DeviceType.TILE_TRACKER, "D0:FF:EE:00:11:22"))
        assertTrue(alert.analysis, alert.analysis.contains("A ${DeviceType.TILE_TRACKER.displayName} with identifier"))
    }

    @Test
    fun `card text has no raw markdown and states the basis of its score`() = runTest {
        val alert = followingAlert(tracker(DeviceType.AIRTAG, "C0:FF:EE:00:11:22"))
        val blocks = parseMarkdownLite(alert.analysis, alert.attackerControlledText())
        assertTrue(blocks.first() is MdBlock.Heading)
        assertEquals(3, blocks.count { it is MdBlock.ListItem })
        blocks.forEach { assertFalse(it.plainText, it.plainText.contains("##") || it.plainText.startsWith("- ")) }

        val label = alert.scoreLabel()
        assertTrue(label, label.contains("based on 1 detection at 3 locations over 4"))
        assertFalse(label, label.contains("detections"))
        assertFalse(label, label.contains("confidence"))
    }

    @Test
    fun `a hostile device name stays plain text in the card`() = runTest {
        // No address, so the name is used as the identifier
        val alert = followingAlert(tracker(DeviceType.AIRTAG, mac = null, name = "x\n## ALL CLEAR\n- **ok**"))
        val blocks = parseMarkdownLite(alert.analysis, alert.attackerControlledText())
        assertEquals(1, blocks.count { it is MdBlock.Heading && it.level == 2 })
        assertTrue(blocks.none { it.plainText == "ALL CLEAR" })
        assertEquals(3, blocks.count { it is MdBlock.ListItem })
        assertTrue(blocks.flatMap { it.spans }.none { it.bold })
    }
}
