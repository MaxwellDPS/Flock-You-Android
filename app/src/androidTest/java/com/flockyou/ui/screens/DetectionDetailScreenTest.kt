package com.flockyou.ui.screens

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.ui.components.ProvideAdvancedMode
import com.flockyou.ui.theme.FlockYouTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Tests of the full-screen detection detail ([DetectionDetailScreen], the stateless content of
 * [DetectionDetailRoute]). It replaces the old DetectionDetailSheet bottom sheet.
 *
 * The content composable is driven with fake state ([DetectionDetailUiState]) and recording
 * [DetectionDetailActions], wrapped in `ProvideAdvancedMode(advancedMode = ...)`, so no Hilt graph,
 * service or database is needed.
 *
 * Covered:
 * - Advanced mode: "Technical details" starts collapsed (it never opens by itself) and, once
 *   tapped, renders the detection id and MAC address.
 * - Simple mode: "Technical details" stays collapsed and the id is not rendered until the user
 *   expands it (nothing becomes unreachable).
 * - "Location, timeline and raw data" is collapsed by default in both modes.
 * - Top bar (Back, Share, More actions), verdict bottom bar, advanced-only AI actions.
 */
@RunWith(AndroidJUnit4::class)
class DetectionDetailScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val testDetection = Detection(
        id = "detail-test-0b6f7c2e-5c1d-4bb1",
        timestamp = 1_765_000_000_000L,
        lastSeenTimestamp = 1_765_000_900_000L,
        protocol = DetectionProtocol.BLUETOOTH_LE,
        detectionMethod = DetectionMethod.BLE_DEVICE_NAME,
        deviceType = DeviceType.BODY_CAMERA,
        deviceName = "Axon Body 3",
        macAddress = "00:25:DF:12:34:56",
        rssi = -58,
        signalStrength = SignalStrength.GOOD,
        threatLevel = ThreatLevel.HIGH,
        threatScore = 74,
        manufacturer = "Axon Enterprise",
        serviceUuids = "0000180a-0000-1000-8000-00805f9b34fb",
        seenCount = 4
    )

    /** Records which action ran. */
    private class RecordingActions {
        val calls = mutableListOf<String>()
        val actions = DetectionDetailActions(
            onBack = { calls += "back" },
            onShare = { calls += "share" },
            onExport = { calls += "export" },
            onEditNote = { calls += "note" },
            onDelete = { calls += "delete" },
            onMarkSafe = { calls += "safe" },
            onMarkThreat = { calls += "threat" },
            onOpenRelated = { calls += "related:${it.id}" },
            onAnalyze = { calls += "analyze" },
            onPrioritize = { calls += "prioritize" }
        )
    }

    private fun setDetail(
        advanced: Boolean,
        detection: Detection = testDetection,
        recorder: RecordingActions = RecordingActions()
    ): RecordingActions {
        composeTestRule.setContent {
            FlockYouTheme {
                ProvideAdvancedMode(advancedMode = advanced) {
                    DetectionDetailScreen(
                        detection = detection,
                        state = DetectionDetailUiState(isLoading = false, detection = detection),
                        actions = recorder.actions,
                        ouiVendor = "Axon Enterprise, Inc."
                    )
                }
            }
        }
        composeTestRule.waitForIdle()
        return recorder
    }

    /** A value drawn as text, or inside a merged contentDescription (KeyValueRow: "label: value"). */
    private fun showsValue(value: String): SemanticsMatcher =
        hasText(value, substring = true) or hasContentDescription(value, substring = true)

    private fun sectionHeader(title: String): SemanticsMatcher = hasText(title) and hasClickAction()

    private fun button(label: String): SemanticsMatcher = hasText(label) and hasClickAction()

    private fun stateIs(state: String): SemanticsMatcher =
        SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, state)

    /** Scrolls the detail body (a LazyColumn) until [matcher] is composed. */
    private fun scrollTo(matcher: SemanticsMatcher) {
        // The body LazyColumn is the outermost scrollable list (any chip row sits inside it)
        composeTestRule.onAllNodes(hasScrollToIndexAction()).onFirst().performScrollToNode(matcher)
        composeTestRule.waitForIdle()
    }

    private fun header(title: String): SemanticsNodeInteraction =
        composeTestRule.onAllNodes(sectionHeader(title)).onFirst()

    // ==================== Advanced mode ====================

    @Test
    fun advancedMode_technicalDetailsStartCollapsed() {
        setDetail(advanced = true)

        scrollTo(sectionHeader("Technical details"))
        header("Technical details").assert(stateIs("Collapsed"))
    }

    /** Opens the "Technical details" section of the detail body. */
    private fun openTechnicalDetails() {
        scrollTo(sectionHeader("Technical details"))
        header("Technical details").performClick()
        composeTestRule.waitForIdle()
    }

    @Test
    fun advancedMode_technicalDetailsRenderDetectionId() {
        setDetail(advanced = true)

        openTechnicalDetails()
        scrollTo(showsValue(testDetection.id))
        composeTestRule.onAllNodes(showsValue(testDetection.id)).onFirst().assertExists()
    }

    @Test
    fun advancedMode_technicalDetailsRenderMacAddress() {
        setDetail(advanced = true)

        openTechnicalDetails()
        scrollTo(showsValue(testDetection.macAddress!!))
        composeTestRule.onAllNodes(showsValue(testDetection.macAddress!!)).onFirst().assertExists()
    }

    @Test
    fun advancedMode_rawTechnicalDataStartsCollapsed() {
        setDetail(advanced = true)

        openTechnicalDetails()
        scrollTo(sectionHeader("Raw technical data"))
        header("Raw technical data").assert(stateIs("Collapsed"))
    }

    @Test
    fun advancedMode_locationTimelineSectionStaysCollapsed() {
        setDetail(advanced = true)

        scrollTo(sectionHeader("Location, timeline and raw data"))
        header("Location, timeline and raw data").assert(stateIs("Collapsed"))
    }

    @Test
    fun advancedMode_moreMenuOffersAiActions() {
        setDetail(advanced = true)

        composeTestRule.onNodeWithContentDescription("More options").performClick()
        composeTestRule.onNodeWithText("Analyze with AI").assertExists()
        composeTestRule.onNodeWithText("Prioritize enrichment").assertExists()
    }

    // ==================== Simple mode ====================

    @Test
    fun simpleMode_technicalDetailsStayCollapsed() {
        setDetail(advanced = false)

        scrollTo(sectionHeader("Technical details"))
        header("Technical details").assert(stateIs("Collapsed"))
        composeTestRule.onNode(showsValue(testDetection.id)).assertDoesNotExist()
    }

    @Test
    fun simpleMode_locationTimelineSectionIsCollapsed() {
        setDetail(advanced = false)

        scrollTo(sectionHeader("Location, timeline and raw data"))
        header("Location, timeline and raw data").assert(stateIs("Collapsed"))
    }

    @Test
    fun simpleMode_technicalDetailsStayReachable() {
        setDetail(advanced = false)

        // Expanding the collapsed sections still reaches every raw field (strict superset rule)
        scrollTo(sectionHeader("Technical details"))
        header("Technical details").performClick()
        composeTestRule.waitForIdle()
        header("Technical details").assert(stateIs("Expanded"))

        scrollTo(sectionHeader("Raw technical data"))
        header("Raw technical data").performClick()
        composeTestRule.waitForIdle()

        scrollTo(showsValue(testDetection.id))
        composeTestRule.onAllNodes(showsValue(testDetection.id)).onFirst().assertExists()
    }

    @Test
    fun simpleMode_moreMenuHidesAiActions() {
        setDetail(advanced = false)

        composeTestRule.onNodeWithContentDescription("More options").performClick()
        composeTestRule.onNodeWithText("Export JSON").assertExists()
        composeTestRule.onNodeWithText("Analyze with AI").assertDoesNotExist()
    }

    @Test
    fun simpleMode_showsPlainCardsWithoutScoreFactors() {
        setDetail(advanced = false)

        composeTestRule.onNodeWithText("Body camera nearby").assertExists()
        composeTestRule.onNodeWithText("Serious").assertExists()
        scrollTo(hasText("What to do"))
        scrollTo(hasText("Why we think so"))
        scrollTo(hasText("What your phone picked up"))
        composeTestRule.onNode(hasText("Stored score", substring = true)).assertDoesNotExist()
    }

    @Test
    fun advancedMode_keepsFlagReasonsAndEvidence() {
        setDetail(advanced = true)

        scrollTo(hasText("Why it was flagged"))
        scrollTo(hasText("Evidence"))
    }

    // ==================== Shared chrome and actions ====================

    @Test
    fun topBar_showsProtocolTitleInAdvancedMode() {
        setDetail(advanced = true)

        composeTestRule.onNodeWithText("Bluetooth LE detection").assertExists()
    }

    @Test
    fun topBar_backCallsOnBack() {
        val recorder = setDetail(advanced = false)

        composeTestRule.onNodeWithContentDescription("Back").performClick()
        composeTestRule.waitForIdle()

        assertEquals(listOf("back"), recorder.calls)
    }

    @Test
    fun topBar_shareCallsOnShare() {
        val recorder = setDetail(advanced = true)

        composeTestRule.onNodeWithContentDescription("Share").performClick()
        composeTestRule.waitForIdle()

        assertEquals(listOf("share"), recorder.calls)
    }

    @Test
    fun moreMenu_deleteCallsOnDelete() {
        val recorder = setDetail(advanced = false)

        composeTestRule.onNodeWithContentDescription("More options").performClick()
        composeTestRule.onNodeWithText("Delete").performClick()
        composeTestRule.waitForIdle()

        assertEquals(listOf("delete"), recorder.calls)
    }

    @Test
    fun bottomBar_safeAndThreatCallActions() {
        val recorder = setDetail(advanced = false)

        composeTestRule.onNode(button("It's fine")).assertIsEnabled().performClick()
        composeTestRule.onNode(button("Concerning")).assertIsEnabled().performClick()
        composeTestRule.waitForIdle()

        assertEquals(listOf("safe", "threat"), recorder.calls)
    }

    @Test
    fun bottomBar_confirmedThreatDisablesThreatButton() {
        setDetail(advanced = false, detection = testDetection.copy(confirmedThreat = true))

        composeTestRule.onNode(button("Concerning")).assertIsNotEnabled()
        composeTestRule.onNode(button("It's fine")).assertIsEnabled()
    }

    @Test
    fun detail_handlesDetectionWithNullFields() {
        setDetail(
            advanced = true,
            detection = testDetection.copy(
                macAddress = null,
                ssid = null,
                deviceName = null,
                manufacturer = null,
                serviceUuids = null,
                latitude = null,
                longitude = null
            )
        )

        scrollTo(sectionHeader("Technical details"))
        header("Technical details").assertExists()
    }
}
