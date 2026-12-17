package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.flockyou.config.OemFeatureFlags
import com.flockyou.data.DetectionSettingsRepository
import com.flockyou.data.model.ThreatLevel
import com.flockyou.debug.HiltTestActivity
import com.flockyou.service.RfSignalAnalyzer.AnomalyConfidence
import com.flockyou.service.RfSignalAnalyzer.ChannelCongestion
import com.flockyou.service.RfSignalAnalyzer.DroneInfo
import com.flockyou.service.RfSignalAnalyzer.EnvironmentRisk
import com.flockyou.service.RfSignalAnalyzer.NoiseLevel
import com.flockyou.service.RfSignalAnalyzer.RfAnomaly
import com.flockyou.service.RfSignalAnalyzer.RfAnomalyType
import com.flockyou.service.RfSignalAnalyzer.RfEnvironmentStatus
import com.flockyou.service.RfSignalAnalyzer.RfEvent
import com.flockyou.service.RfSignalAnalyzer.RfEventType
import com.flockyou.ui.components.ProvideAdvancedMode
import com.flockyou.ui.navigation.Route
import com.flockyou.ui.theme.FlockYouTheme
import com.flockyou.utils.TestHelpers
import com.flockyou.utils.TestHelpers.waitForNode
import com.flockyou.utils.TestHelpers.waitForText
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import javax.inject.Inject

/**
 * Tests of the RF sensor screen ([RfDetectionScreen]).
 *
 * The old screen had Status / Anomalies / Drones tabs; the reworked screen is one list on the
 * shared SensorScreen template: banners, (Flipper sections), "Flagged signals" (anomalies, then
 * drones), "Radio environment", "RF events", the explainer, links and "Technical details".
 *
 * The screen takes a [MainViewModel], which is obtained with hiltViewModel() inside the debug-only
 * [HiltTestActivity]. No scanning service is running, so the screen shows its idle / empty states.
 * Rows with data are covered by [RfFlaggedSignalsTest] with fake anomalies and drones.
 */
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class RfDetectionScreenTest {

    @get:Rule(order = 0)
    var hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeTestRule = createAndroidComposeRule<HiltTestActivity>()

    @Inject
    lateinit var detectionSettingsRepository: DetectionSettingsRepository

    private val context = TestHelpers.getContext()

    private val expectedTitle = if (OemFeatureFlags.FLIPPER_ZERO_ENABLED) "RF (Flipper Zero)" else "RF"

    @Before
    fun setup() {
        hiltRule.inject()
        TestHelpers.clearAppData(context)
        runBlocking { detectionSettingsRepository.setAdvancedMode(false) }
    }

    @After
    fun cleanup() {
        runBlocking { detectionSettingsRepository.setAdvancedMode(false) }
    }

    private fun launch(
        onNavigateBack: () -> Unit = {},
        onNavigate: (Route) -> Unit = {}
    ) {
        composeTestRule.setContent {
            FlockYouTheme {
                ProvideAdvancedMode(repository = detectionSettingsRepository) {
                    RfDetectionScreen(
                        viewModel = hiltViewModel(),
                        onNavigateBack = onNavigateBack,
                        onNavigate = onNavigate
                    )
                }
            }
        }
        composeTestRule.waitForText(expectedTitle)
    }

    /** Scrolls the screen's LazyColumn (the outermost lazy list) until [matcher] is composed. */
    private fun scrollTo(matcher: SemanticsMatcher) {
        composeTestRule.waitForNode(hasScrollToIndexAction())
        composeTestRule.onAllNodes(hasScrollToIndexAction()).onFirst().performScrollToNode(matcher)
        composeTestRule.waitForIdle()
    }

    @Test
    fun rfScreen_showsTitle() {
        launch()

        composeTestRule.onNodeWithText(expectedTitle).assertIsDisplayed()
    }

    @Test
    fun rfScreen_backButtonNavigatesBack() {
        var back = false
        launch(onNavigateBack = { back = true })

        composeTestRule.onNodeWithContentDescription("Back").performClick()

        assertTrue("Back should navigate back", back)
    }

    @Test
    fun rfScreen_hasSensorSwitch() {
        launch()

        composeTestRule.onNode(hasContentDescription("$expectedTitle detection") and isToggleable()).assertExists()
    }

    @Test
    fun rfScreen_showsEmptyFlaggedSignals() {
        launch()

        scrollTo(hasText("Flagged signals", substring = true))
        composeTestRule.onNodeWithText("Flagged signals (0)").assertIsDisplayed()
        composeTestRule
            .onNodeWithText("No jammers, drones or unusual RF activity", substring = true)
            .assertExists()
    }

    @Test
    fun rfScreen_showsRadioEnvironmentSection() {
        launch()

        scrollTo(hasText("Radio environment"))
        composeTestRule.onNodeWithText("Radio environment").assertIsDisplayed()
        scrollTo(hasText("RF environment"))
        composeTestRule.onNodeWithText("RF environment").assertExists()
    }

    @Test
    fun rfScreen_simpleModeShowsLast24HoursEventHeader() {
        launch()

        scrollTo(hasText("RF events, last 24 hours", substring = true))
        composeTestRule.onNodeWithText("RF events, last 24 hours (0)").assertExists()
        scrollTo(hasText("No RF events"))
        composeTestRule.onNodeWithText("No RF events").assertExists()
    }

    @Test
    fun rfScreen_settingsLinkOpensDetectionSettings() {
        val routes = mutableListOf<Route>()
        launch(onNavigate = { routes += it })

        scrollTo(hasText("RF detection settings"))
        composeTestRule.onNodeWithText("RF detection settings").performClick()

        composeTestRule.waitForIdle()
        assertEquals(listOf<Route>(Route.DetectionSettings), routes)
    }

    @Test
    fun rfScreen_showsTechnicalDetailsSection() {
        launch()

        scrollTo(hasText("Technical details"))
        composeTestRule.onAllNodesWithText("Technical details").onFirst().assertExists()
    }

    @Test
    fun rfScreen_simpleModeHasNoOverflowMenu() {
        launch()

        composeTestRule.onNodeWithContentDescription("Show more options").assertDoesNotExist()
    }

    @Test
    fun rfScreen_advancedModeShowsOverflowWithDebugExport() {
        runBlocking { detectionSettingsRepository.setAdvancedMode(true) }
        launch()

        composeTestRule.waitForNode(hasContentDescription("Show more options"))
        composeTestRule.onNodeWithContentDescription("Show more options").performClick()
        composeTestRule.onNodeWithText("Export debug info").assertIsDisplayed()
    }

    @Test
    fun rfScreen_advancedModeShowsFullEventTimelineHeader() {
        runBlocking { detectionSettingsRepository.setAdvancedMode(true) }
        launch()

        scrollTo(hasText("RF events (", substring = true))
        composeTestRule.onNodeWithText("RF events (0)").assertExists()
        composeTestRule.onNodeWithText("RF events, last 24 hours", substring = true).assertDoesNotExist()
    }
}

/**
 * Stateless tests of the RF "Flagged signals" rows, banners and hero card, and of the pure
 * [rfAnalysisLists] derivation. No Hilt graph is needed.
 */
@RunWith(AndroidJUnit4::class)
class RfFlaggedSignalsTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val now = System.currentTimeMillis()

    private fun content(advanced: Boolean, body: @androidx.compose.runtime.Composable () -> Unit) {
        composeTestRule.setContent {
            FlockYouTheme {
                ProvideAdvancedMode(advancedMode = advanced) {
                    Column { body() }
                }
            }
        }
        composeTestRule.waitForIdle()
    }

    // ==================== Anomaly rows ====================

    @Test
    fun anomalyRow_simpleModeStartsCollapsedAndExpandsOnTap() {
        val anomaly = anomaly(description = "Wideband noise floor raised on 2.4 GHz")
        content(advanced = false) { RfFlaggedAnomalyRow(anomaly) }

        composeTestRule.onNodeWithText(anomaly.displayName).assertIsDisplayed()
        composeTestRule.onNodeWithText("High confidence", substring = true).assertIsDisplayed()
        composeTestRule.onNodeWithText("Wideband noise floor raised on 2.4 GHz").assertDoesNotExist()

        composeTestRule.onNodeWithText(anomaly.displayName).performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Wideband noise floor raised on 2.4 GHz").assertIsDisplayed()
        composeTestRule.onNodeWithText("Confidence: High").assertIsDisplayed()
    }

    @Test
    fun anomalyRow_advancedModeStartsCollapsedAndExpandsOnTap() {
        val anomaly = anomaly(description = "Jammer signature")
        content(advanced = true) { RfFlaggedAnomalyRow(anomaly) }

        composeTestRule.onNodeWithText("Jammer signature").assertDoesNotExist()

        composeTestRule.onNodeWithText(anomaly.displayName).performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Jammer signature").assertIsDisplayed()
    }

    @Test
    fun anomalyRow_advancedModeLabelsAdvancedOnlyAnomaly() {
        val anomaly = anomaly(type = RfAnomalyType.SIGNAL_INTERFERENCE, confidence = AnomalyConfidence.LOW)
        content(advanced = true) { RfFlaggedAnomalyRow(anomaly) }

        composeTestRule
            .onNodeWithText("Advanced only · ${RfAnomalyType.SIGNAL_INTERFERENCE.displayName}")
            .assertIsDisplayed()
    }

    @Test
    fun anomalyRow_simpleModeHasNoIdentifierLine() {
        val anomaly = anomaly(type = RfAnomalyType.SIGNAL_INTERFERENCE, confidence = AnomalyConfidence.LOW)
        content(advanced = false) { RfFlaggedAnomalyRow(anomaly) }

        composeTestRule.onNodeWithText("Advanced only", substring = true).assertDoesNotExist()
    }

    // ==================== Drone rows ====================

    @Test
    fun droneRow_showsManufacturerSsidDistanceAndSignal() {
        val drone = drone()
        content(advanced = false) { RfFlaggedDroneRow(drone) }

        composeTestRule.onNodeWithText("Drone · DJI").assertIsDisplayed()
        composeTestRule.onNodeWithText("DJI_Mavic_Pro_ABC123", substring = true).assertIsDisplayed()
        composeTestRule.onNodeWithText("-65 dBm", substring = true).assertIsDisplayed()
        composeTestRule.onNodeWithText("BSSID", substring = true).assertDoesNotExist()
    }

    @Test
    fun droneRow_advancedModeShowsBssidAndSeenCount() {
        val drone = drone()
        content(advanced = true) { RfFlaggedDroneRow(drone) }

        composeTestRule.onNodeWithText("BSSID 60:60:1F:AA:BB:CC · seen 5×").assertIsDisplayed()
    }

    @Test
    fun droneRows_displayMultipleDrones() {
        val drones = listOf(
            drone(ssid = "DJI_Mavic_1", bssid = "60:60:1F:AA:BB:01"),
            drone(ssid = "DJI_Phantom_2", bssid = "60:60:1F:AA:BB:02"),
            drone(ssid = "Parrot_Anafi_3", bssid = "A0:14:3D:AA:BB:03", manufacturer = "Parrot")
        )
        content(advanced = false) { drones.forEach { RfFlaggedDroneRow(it) } }

        composeTestRule.onNodeWithText("DJI_Mavic_1", substring = true).assertExists()
        composeTestRule.onNodeWithText("DJI_Phantom_2", substring = true).assertExists()
        composeTestRule.onNodeWithText("Parrot_Anafi_3", substring = true).assertExists()
        composeTestRule.onNodeWithText("Drone · Parrot").assertExists()
    }

    // ==================== Banners and hero ====================

    @Test
    fun jammerBanner_showsWarning() {
        content(advanced = false) { RfJammerBanner() }

        composeTestRule.onNodeWithText("Possible jammer detected", substring = true).assertExists()
    }

    @Test
    fun notScanningBanner_showsStatus() {
        content(advanced = false) { RfNotScanningBanner() }

        composeTestRule.onNodeWithText("Not scanning").assertIsDisplayed()
        composeTestRule.onNodeWithText("Start scanning to analyze the RF environment.").assertIsDisplayed()
    }

    @Test
    fun heroCard_withoutStatusShowsWaitingState() {
        content(advanced = false) { RfHeroCard(rfStatus = null, isScanning = true) }

        composeTestRule.onNodeWithText("RF environment").assertIsDisplayed()
        composeTestRule.onNodeWithText("Waiting for the first scan").assertIsDisplayed()
    }

    @Test
    fun heroCard_showsRiskAndNetworkCounts() {
        content(advanced = false) { RfHeroCard(rfStatus = rfStatus(), isScanning = true) }

        composeTestRule.onNodeWithText(EnvironmentRisk.ELEVATED.displayName).assertIsDisplayed()
        composeTestRule.onNodeWithText("Networks", substring = true).assertExists()
        composeTestRule.onNodeWithText("Avg signal", substring = true).assertExists()
    }

    @Test
    fun eventRow_showsTitle() {
        val event = RfEvent(type = RfEventType.DRONE_DETECTED, title = "Drone seen", description = "DJI drone nearby")
        content(advanced = false) { RfEventRow(event) }

        composeTestRule.onNodeWithText("Drone seen", substring = true).assertExists()
    }

    // ==================== rfAnalysisLists (pure) ====================

    @Test
    fun analysisLists_simpleModeUsesFilteredAnomalies() {
        val shown = anomaly()
        val hidden = anomaly(type = RfAnomalyType.SIGNAL_INTERFERENCE, confidence = AnomalyConfidence.LOW)
        val state = RfUiState(anomalies = listOf(shown), allAnomalies = listOf(shown, hidden))

        val lists = rfAnalysisLists(state, advanced = false, now = now)

        assertEquals(listOf(shown.id), lists.anomalies.map { it.id })
        assertEquals(0, lists.advancedOnlyCount)
    }

    @Test
    fun analysisLists_advancedModeIsSupersetAndCountsHidden() {
        val shown = anomaly(timestamp = now - 1_000)
        val hidden = anomaly(type = RfAnomalyType.SIGNAL_INTERFERENCE, confidence = AnomalyConfidence.LOW, timestamp = now)
        val state = RfUiState(anomalies = listOf(shown), allAnomalies = listOf(shown, hidden))

        val lists = rfAnalysisLists(state, advanced = true, now = now)

        assertEquals(listOf(hidden.id, shown.id), lists.anomalies.map { it.id })
        assertEquals(1, lists.advancedOnlyCount)
    }

    @Test
    fun analysisLists_dedupesDronesByBssidAndSortsBySeen() {
        val older = drone(ssid = "Older", bssid = "AA:AA:AA:AA:AA:01", lastSeen = now - 10_000)
        val newer = drone(ssid = "Newer", bssid = "AA:AA:AA:AA:AA:02", lastSeen = now)
        val duplicate = older.copy(ssid = "Duplicate")
        val state = RfUiState(detectedDrones = listOf(older, newer, duplicate))

        val lists = rfAnalysisLists(state, advanced = false, now = now)

        assertEquals(listOf("Newer", "Older"), lists.drones.map { it.ssid })
    }

    @Test
    fun analysisLists_simpleModeKeepsOnlyLast24HoursOfEvents() {
        val recent = RfEvent(timestamp = now - 60_000, type = RfEventType.SCAN_COMPLETED, title = "Recent", description = "")
        val old = RfEvent(
            timestamp = now - 2 * 24 * 60 * 60 * 1000L,
            type = RfEventType.SCAN_COMPLETED,
            title = "Old",
            description = ""
        )
        val state = RfUiState(events = listOf(old, recent))

        assertEquals(listOf("Recent"), rfAnalysisLists(state, advanced = false, now = now).events.map { it.title })
        assertEquals(
            listOf("Recent", "Old"),
            rfAnalysisLists(state, advanced = true, now = now).events.map { it.title }
        )
    }

    // ==================== Helpers ====================

    private fun anomaly(
        type: RfAnomalyType = RfAnomalyType.POSSIBLE_JAMMER,
        description: String = "Test anomaly description",
        severity: ThreatLevel = ThreatLevel.HIGH,
        confidence: AnomalyConfidence = AnomalyConfidence.HIGH,
        timestamp: Long = now
    ) = RfAnomaly(
        timestamp = timestamp,
        type = type,
        severity = severity,
        confidence = confidence,
        description = description,
        technicalDetails = "Technical details here",
        latitude = null,
        longitude = null,
        contributingFactors = listOf("Signal drop across all networks")
    )

    private fun drone(
        ssid: String = "DJI_Mavic_Pro_ABC123",
        bssid: String = "60:60:1F:AA:BB:CC",
        rssi: Int = -65,
        manufacturer: String = "DJI",
        lastSeen: Long = now
    ) = DroneInfo(
        bssid = bssid,
        ssid = ssid,
        manufacturer = manufacturer,
        firstSeen = now - 300_000,
        lastSeen = lastSeen,
        rssi = rssi,
        seenCount = 5,
        latitude = null,
        longitude = null,
        estimatedDistance = "50-100m"
    )

    private fun rfStatus() = RfEnvironmentStatus(
        totalNetworks = 20,
        band24GHz = 15,
        band5GHz = 5,
        band6GHz = 0,
        averageSignalStrength = -65,
        noiseLevel = NoiseLevel.MODERATE,
        jammerSuspected = false,
        dronesDetected = 1,
        surveillanceCameras = 2,
        channelCongestion = ChannelCongestion.MODERATE,
        lastScanTime = now,
        environmentRisk = EnvironmentRisk.ELEVATED
    )
}
