package com.flockyou.ui.screens

import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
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
import com.flockyou.ui.components.SWIPE_ACTION_MARK_FALSE_POSITIVE
import com.flockyou.ui.components.SWIPE_ACTION_MARK_REVIEWED
import com.flockyou.ui.components.UiTestTags
import com.flockyou.ui.components.buildDetectionRowModel
import com.flockyou.ui.theme.FlockYouTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Tests of the Detections tab list ([DetectionsList], the stateless body of [DetectionsScreen]),
 * which replaced the History page of the old pager and its expand-on-first-tap card.
 *
 * The list is driven with fake [DetectionListUiState] slices exactly as
 * the ViewModel builds them (rows from [buildDetectionRowModel], grouped), so no Hilt graph is needed.
 *
 * Covered:
 * - A row opens the detail on the FIRST tap, in simple and in advanced mode.
 * - Advanced rows also carry the identifier (MAC / SSID / cell id) and the RSSI, and a per-row
 *   "Technical details" section; simple rows do not.
 * - Day group headers, loading, no-detections and filtered-empty states, swipe actions (through
 *   their accessibility actions) and a long list.
 */
@RunWith(AndroidJUnit4::class)
class DetectionsScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val now = System.currentTimeMillis()

    private fun detection(
        id: String,
        deviceType: DeviceType = DeviceType.FLOCK_SAFETY_CAMERA,
        protocol: DetectionProtocol = DetectionProtocol.WIFI,
        threatLevel: ThreatLevel = ThreatLevel.HIGH,
        macAddress: String? = "AA:BB:CC:DD:EE:FF",
        ssid: String? = "Flock-ABC123",
        rssi: Int = -60
    ) = Detection(
        id = id,
        timestamp = now - 60_000L,
        lastSeenTimestamp = now - 60_000L,
        protocol = protocol,
        detectionMethod = DetectionMethod.SSID_PATTERN,
        deviceType = deviceType,
        macAddress = macAddress,
        ssid = ssid,
        rssi = rssi,
        signalStrength = SignalStrength.MEDIUM,
        threatLevel = threatLevel,
        threatScore = 75
    )

    private fun listStateOf(detections: List<Detection>): DetectionListUiState {
        val rows = detections.map { buildDetectionRowModel(it, now) }
        val group = DetectionTimeGroup(
            key = "group_today",
            label = "Today",
            items = detections,
            highestThreatScore = detections.maxOfOrNull { it.threatScore } ?: 0,
            rows = rows
        )
        return DetectionListUiState(
            isLoading = false,
            hasAnyDetections = detections.isNotEmpty(),
            items = detections,
            groups = if (detections.isEmpty()) emptyList() else listOf(group)
        )
    }

    /** Recorded callbacks of the list. */
    private class Calls {
        val opened = mutableListOf<String>()
        val reviewed = mutableListOf<String>()
        val falsePositives = mutableListOf<String>()
        var clearFilters = 0
    }

    private fun setList(
        listState: DetectionListUiState,
        advanced: Boolean
    ): Calls {
        val calls = Calls()
        composeTestRule.setContent {
            FlockYouTheme {
                ProvideAdvancedMode(advancedMode = advanced) {
                    DetectionsList(
                        listState = listState,
                        lazyListState = rememberLazyListState(),
                        onOpenDetection = { calls.opened += it },
                        onMarkReviewed = { calls.reviewed += it.id },
                        onMarkFalsePositive = { calls.falsePositives += it.id },
                        onClearFilters = { calls.clearFilters++ },
                        noDetectionsContent = { Text(NO_DETECTIONS_SLOT) }
                    )
                }
            }
        }
        composeTestRule.waitForIdle()
        return calls
    }

    /** The clickable row node; its single contentDescription carries the title (see detectionRowSpokenSummary). */
    private fun row(title: String): SemanticsMatcher =
        hasContentDescription(title, substring = true) and hasClickAction()

    // ==================== Linked patterns ====================

    @Test
    fun linkedPatternsAction_saysTheCount_andOpensThePage() {
        var opened = 0
        composeTestRule.setContent {
            FlockYouTheme { LinkedPatternsAction(count = 3, prominentCount = 1, onClick = { opened++ }) }
        }
        composeTestRule.onNode(hasContentDescription("Linked patterns, 3, 1 to look at first") and hasClickAction())
            .performClick()
        assertEquals(1, opened)
    }

    @Test
    fun linkedPatternsAction_isThereWithoutPatterns() {
        composeTestRule.setContent {
            FlockYouTheme { LinkedPatternsAction(count = 0, prominentCount = 0, onClick = {}) }
        }
        composeTestRule.onNodeWithTag(UiTestTags.LINKED_PATTERNS_ACTION).assertExists()
    }

    // ==================== Stacks ====================

    @Test
    fun stack_opensToItsRows_andClosesAgain() {
        val rows = (1..3).map { detection(id = "s$it", threatLevel = ThreatLevel.LOW) }
        val state = listStateOf(rows)
        val calls = setList(
            state.copy(groups = state.groups.map { it.copy(entries = stackEntries(rows, it.key, now)) }),
            advanced = false
        )
        composeTestRule.onAllNodes(hasTestTag(UiTestTags.detectionRow("s1"))).assertCountEquals(0)
        composeTestRule.onNode(row("3 detections")).performClick()
        composeTestRule.onNodeWithTag(UiTestTags.detectionRow("s1")).assertExists()
        composeTestRule.onNodeWithTag(UiTestTags.detectionRow("s3")).assertExists()
        assertTrue(calls.opened.isEmpty())
        composeTestRule.onNode(row("3 detections")).performClick()
        composeTestRule.onAllNodes(hasTestTag(UiTestTags.detectionRow("s1"))).assertCountEquals(0)
    }

    // ==================== First tap opens the detail ====================

    @Test
    fun simpleMode_firstTapOpensDetail() {
        val d = detection("det-simple")
        val calls = setList(listStateOf(listOf(d)), advanced = false)

        composeTestRule.onNode(row(d.deviceType.displayName)).performClick()
        composeTestRule.waitForIdle()

        assertEquals(listOf("det-simple"), calls.opened)
    }

    @Test
    fun advancedMode_firstTapOpensDetail() {
        val d = detection("det-advanced")
        val calls = setList(listStateOf(listOf(d)), advanced = true)

        composeTestRule.onNode(row(d.deviceType.displayName)).performClick()
        composeTestRule.waitForIdle()

        assertEquals(listOf("det-advanced"), calls.opened)
    }

    @Test
    fun tapOpensTheTappedRow() {
        val camera = detection("det-camera", deviceType = DeviceType.FLOCK_SAFETY_CAMERA)
        val stingray = detection(
            "det-stingray",
            deviceType = DeviceType.STINGRAY_IMSI,
            protocol = DetectionProtocol.CELLULAR,
            threatLevel = ThreatLevel.CRITICAL,
            macAddress = null,
            ssid = null
        )
        val calls = setList(listStateOf(listOf(camera, stingray)), advanced = false)

        composeTestRule.onNode(row(DeviceType.STINGRAY_IMSI.displayName)).performClick()
        composeTestRule.waitForIdle()

        assertEquals(listOf("det-stingray"), calls.opened)
    }

    @Test
    fun longList_lastRowOpensOnFirstTap() {
        val cameras = (0 until 59).map { i -> detection("det-$i", rssi = -40 - i) }
        val last = detection("det-last-drone", deviceType = DeviceType.DRONE)
        val calls = setList(listStateOf(cameras + last), advanced = false)

        composeTestRule.onAllNodes(hasScrollToIndexAction()).onFirst()
            .performScrollToNode(row(DeviceType.DRONE.displayName))
        composeTestRule.onNode(row(DeviceType.DRONE.displayName)).performClick()
        composeTestRule.waitForIdle()

        assertEquals(listOf("det-last-drone"), calls.opened)
    }

    // ==================== Advanced vs simple row content ====================

    @Test
    fun advancedMode_rowShowsIdentifierAndRssi() {
        val d = detection("det-ids", macAddress = "B4:A3:82:11:22:33", rssi = -61)
        setList(listStateOf(listOf(d)), advanced = true)

        composeTestRule.onNode(
            row(d.deviceType.displayName) and hasContentDescription("B4:A3:82:11:22:33", substring = true)
        ).assertExists()
        composeTestRule.onNode(
            row(d.deviceType.displayName) and hasContentDescription("-61 dBm", substring = true)
        ).assertExists()
    }

    @Test
    fun row_leadsWithSsidAndHidesRawTypeName() {
        val d = detection("det-raw")
        setList(listStateOf(listOf(d)), advanced = true)

        // The SSID is the headline, the friendly type is still said, the raw enum name is not
        // (it stays in the collapsed Technical details section).
        composeTestRule.onNode(row("Flock-ABC123") and row(d.deviceType.displayName)).assertExists()
        composeTestRule.onNode(
            row(d.deviceType.displayName) and hasContentDescription(d.deviceType.name, substring = true)
        ).assertDoesNotExist()
    }

    @Test
    fun simpleMode_rowHidesIdentifier() {
        val d = detection("det-plain", macAddress = "B4:A3:82:11:22:33")
        setList(listStateOf(listOf(d)), advanced = false)

        composeTestRule.onNode(row(d.deviceType.displayName)).assertExists()
        composeTestRule.onNode(
            row(d.deviceType.displayName) and hasContentDescription("B4:A3:82:11:22:33", substring = true)
        ).assertDoesNotExist()
    }

    @Test
    fun advancedMode_rowHasTechnicalDetailsSection() {
        setList(listStateOf(listOf(detection("det-td"))), advanced = true)

        composeTestRule.onAllNodes(hasText("Technical details") and hasClickAction()).onFirst().assertExists()
    }

    @Test
    fun simpleMode_rowHasNoTechnicalDetailsSection() {
        setList(listStateOf(listOf(detection("det-no-td"))), advanced = false)

        composeTestRule.onNode(hasText("Technical details")).assertDoesNotExist()
    }

    // ==================== Groups and states ====================

    @Test
    fun groupHeader_isUpperCase() {
        setList(listStateOf(listOf(detection("det-group"))), advanced = false)

        composeTestRule.onAllNodes(hasText("TODAY", substring = true)).onFirst().assertExists()
    }

    @Test
    fun loadingState_isShown() {
        setList(DetectionListUiState(isLoading = true), advanced = false)

        composeTestRule.onNodeWithText("Loading detections...").assertExists()
    }

    @Test
    fun noDetections_showsNoDetectionsContent() {
        setList(listStateOf(emptyList()), advanced = false)

        composeTestRule.onNodeWithText(NO_DETECTIONS_SLOT).assertExists()
    }

    @Test
    fun filtersHideEverything_showsClearFilters() {
        val calls = setList(
            DetectionListUiState(isLoading = false, hasAnyDetections = true),
            advanced = false
        )

        composeTestRule.onNodeWithText("No detections match your filters").assertExists()
        composeTestRule.onNodeWithText("Clear Filters").performClick()
        composeTestRule.waitForIdle()

        assertEquals(1, calls.clearFilters)
    }

    @Test
    fun advancedMode_nullIdentifiersDoNotCrash() {
        val d = detection("det-null", macAddress = null, ssid = null)
        val calls = setList(listStateOf(listOf(d)), advanced = true)

        composeTestRule.onNode(row(d.deviceType.displayName)).performClick()
        composeTestRule.waitForIdle()

        assertEquals(listOf("det-null"), calls.opened)
    }

    // ==================== Swipe actions ====================

    @Test
    fun swipeAction_markReviewed() {
        val d = detection("det-swipe-reviewed")
        val calls = setList(listStateOf(listOf(d)), advanced = false)

        invokeCustomAction(SWIPE_ACTION_MARK_REVIEWED)

        assertEquals(listOf("det-swipe-reviewed"), calls.reviewed)
        assertEquals(emptyList<String>(), calls.opened)
    }

    @Test
    fun swipeAction_markFalsePositive() {
        val d = detection("det-swipe-fp")
        val calls = setList(listStateOf(listOf(d)), advanced = true)

        invokeCustomAction(SWIPE_ACTION_MARK_FALSE_POSITIVE)

        assertEquals(listOf("det-swipe-fp"), calls.falsePositives)
    }

    /** Runs the row's accessibility action [label] (the same callback as the swipe gesture). */
    private fun invokeCustomAction(label: String) {
        val node = composeTestRule
            .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.CustomActions))
            .onFirst()
            .fetchSemanticsNode()
        val action = node.config[SemanticsActions.CustomActions].first { it.label == label }
        composeTestRule.runOnIdle { action.action() }
        composeTestRule.waitForIdle()
    }

    private companion object {
        const val NO_DETECTIONS_SLOT = "no-detections-slot"
    }
}
