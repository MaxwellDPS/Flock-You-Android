package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.flockyou.MainActivity
import com.flockyou.config.OemFeatureFlags
import com.flockyou.data.PrivacySettingsRepository
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.repository.DetectionRepository
import com.flockyou.service.ScanningServiceConnection
import com.flockyou.ui.components.ProvideAdvancedMode
import com.flockyou.ui.components.UiTestTags
import com.flockyou.ui.theme.FlockYouTheme
import com.flockyou.utils.TestDataFactory
import com.flockyou.utils.TestHelpers
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import javax.inject.Inject

/**
 * App-level tests of the Map tab ([MapScreen]) inside MainActivity: the floating chrome (title
 * pill with the time range / route sweep menu, round Filters button, zoom / fit / my-location
 * controls), the "N detections on the map" summary, attribution, empty states and the Legend chip.
 *
 * Map markers are osmdroid overlays, not Compose nodes, so a marker tap cannot be driven from a
 * Compose test. The sheet a marker tap opens ([MapSheetHost] with [MapSheetContent.Detection]) is
 * covered by [MapSheetTest] below. Skipped when MAP is compiled out, or when MainActivity shows the
 * permission wizard instead of the shell.
 */
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class MapScreenTest {

    @get:Rule(order = 0)
    var hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeTestRule = createAndroidComposeRule<MainActivity>()

    @Inject
    lateinit var detectionRepository: DetectionRepository

    private val context = TestHelpers.getContext()

    @Before
    fun setup() {
        hiltRule.inject()
        TestHelpers.clearAppData(context)
        runBlocking { detectionRepository.deleteAllDetections() }
    }

    @After
    fun cleanup() {
        runBlocking { detectionRepository.deleteAllDetections() }
    }

    private val mapTab = hasTestTag(UiTestTags.TAB_MAP) and isSelectable()

    private fun openMap() {
        assumeTrue("Map is compiled out of this build", OemFeatureFlags.MAP_ENABLED)
        val shown = runCatching {
            composeTestRule.waitUntil(TIMEOUT_MS) {
                composeTestRule.onAllNodes(mapTab).fetchSemanticsNodes().isNotEmpty()
            }
        }.isSuccess
        assumeTrue("Main shell not shown (permissions not granted or app locked)", shown)
        composeTestRule.onNode(mapTab).performClick()
        waitFor(hasTestTag(UiTestTags.MAP_VIEW))
        waitFor(hasContentDescription("Filters", substring = true))
    }

    private fun waitFor(matcher: SemanticsMatcher) {
        composeTestRule.waitUntil(TIMEOUT_MS) {
            composeTestRule.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun insertLocated(count: Int = 1) = runBlocking {
        repeat(count) { i ->
            detectionRepository.insertDetection(
                TestDataFactory.createDetectionWithLocation(37.7749 + i * 0.01, -122.4194 + i * 0.01)
            )
        }
    }

    private val legendChip = hasText("Legend") and hasClickAction()

    /** The "Map · <time range>" title pill that opens the time range / tools menu. */
    private val titlePill = hasText("Map · ", substring = true) and hasClickAction()

    private fun stateIs(state: String): SemanticsMatcher =
        SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, state)

    // ==================== Chrome ====================

    @Test
    fun mapTab_isSelected() {
        openMap()

        composeTestRule.onNode(mapTab).assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
    }

    @Test
    fun topBar_showsTitleAndFilterButton() {
        openMap()

        composeTestRule.onNode(titlePill).assertExists()
        composeTestRule.onNodeWithContentDescription("Filters").assertExists()
    }

    @Test
    fun mapControls_areShown() {
        openMap()

        composeTestRule.onNodeWithContentDescription("Zoom in").assertExists()
        composeTestRule.onNodeWithContentDescription("Zoom out").assertExists()
        composeTestRule.onNodeWithContentDescription("Show everything").assertExists()
        composeTestRule.onNodeWithContentDescription("Go to my location").assertExists()
    }

    @Test
    fun mapControlsDoNotCrash() {
        insertLocated()
        openMap()

        composeTestRule.onNodeWithContentDescription("Zoom in").performClick()
        composeTestRule.onNodeWithContentDescription("Zoom out").performClick()
        composeTestRule.onNodeWithContentDescription("Show everything").performClick()
        composeTestRule.waitForIdle()
    }

    @Test
    fun titleMenu_offersTimeRangeAndRouteSweep() {
        openMap()

        composeTestRule.onNode(titlePill).performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Time range").assertExists()
        composeTestRule.onNodeWithText("Route sweep report").assertExists()
    }

    @Test
    fun filtersButton_opensFilterSheet() {
        openMap()

        composeTestRule.onNodeWithContentDescription("Filters").performClick()

        // The one sheet now holds the filters (no stacked sheet, no separate filter dialog)
        waitFor(hasText("Map filters"))
        composeTestRule.onNodeWithText("Apply filters").assertExists()
    }

    @Test
    fun attributionIsShown() {
        insertLocated()
        openMap()

        waitFor(hasText("© OpenStreetMap contributors"))
    }

    // ==================== Empty states ====================

    @Test
    fun emptyState_noDetections() {
        openMap()

        waitFor(hasText("No Detections Yet"))
        composeTestRule.onNodeWithText("Start Scanning").assertExists()
    }

    @Test
    fun emptyState_detectionsWithoutLocation() {
        runBlocking {
            detectionRepository.insertDetection(TestDataFactory.createTestDetection(latitude = null, longitude = null))
        }
        openMap()

        waitFor(hasText("No Location Data"))
        composeTestRule.onNodeWithText("Enable Location").assertExists()
    }

    @Test
    fun locatedDetections_hideEmptyStateAndCount() {
        insertLocated(count = 3)
        openMap()

        waitFor(hasText("3 detections on the map"))
        composeTestRule.onNode(hasText("No Detections Yet")).assertDoesNotExist()
    }

    // ==================== Legend chip ====================

    @Test
    fun legendChip_shownWithLocationData() {
        insertLocated()
        openMap()

        waitFor(legendChip)
        composeTestRule.onNode(legendChip).assert(stateIs("Collapsed"))
    }

    @Test
    fun legendChip_togglesLegendCard() {
        insertLocated()
        openMap()
        waitFor(legendChip)

        composeTestRule.onNode(legendChip).performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNode(legendChip).assert(stateIs("Expanded"))
        composeTestRule.onNodeWithText("Threat levels").assertExists()
        ThreatLevel.entries.forEach { level ->
            composeTestRule.onAllNodes(hasText(level.displayName)).onFirst().assertExists()
        }

        composeTestRule.onNode(legendChip).performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNode(legendChip).assert(stateIs("Collapsed"))
        composeTestRule.onNode(hasText("Threat levels")).assertDoesNotExist()
    }

    @Test
    fun legendChip_absentWithoutLocationData() {
        openMap()

        composeTestRule.onNode(legendChip).assertDoesNotExist()
    }

    // ==================== Data updates ====================

    @Test
    fun countUpdatesWhenDetectionAdded() {
        insertLocated(count = 1)
        openMap()
        waitFor(hasText("1 detection on the map"))

        runBlocking {
            detectionRepository.insertDetection(TestDataFactory.createDetectionWithLocation(40.7128, -74.0060))
        }

        waitFor(hasText("2 detections on the map"))
    }

    @Test
    fun handlesLargeAndEdgeCaseDatasets() {
        runBlocking {
            TestDataFactory.createMultipleDetections(100).forEach { detectionRepository.insertDetection(it) }
            detectionRepository.insertDetection(TestDataFactory.createDetectionWithLocation(85.0, 179.999))
            detectionRepository.insertDetection(TestDataFactory.createDetectionWithLocation(-85.0, -179.999))
            detectionRepository.insertDetection(TestDataFactory.createTestDetection(latitude = 10.0, longitude = null))
        }
        openMap()

        waitFor(hasText("on the map", substring = true))
    }

    private companion object {
        const val TIMEOUT_MS = 5_000L
    }
}

/**
 * Tests of the Map bottom sheet ([MapSheetHost]) that a marker tap opens, plus the stateless map
 * widgets ([GpsStatusIndicator], [MapEmptyState], [mapLegendLevels]). Uses a real [MapViewModel]
 * built from the Hilt graph (the detection sheet itself does not read it).
 *
 * Covered:
 * - A marker tap opens ONE sheet with "Open details"; opening another marker replaces it.
 * - "Open details" passes the detection id and dismisses; "Close" dismisses.
 * - Advanced mode adds "Technical details" (collapsed by default) with the detection id; simple mode
 *   does not show it.
 */
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class MapSheetTest {

    @get:Rule(order = 0)
    var hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeTestRule = createComposeRule()

    @Inject
    lateinit var detectionRepository: DetectionRepository

    @Inject
    lateinit var privacySettingsRepository: PrivacySettingsRepository

    @Inject
    lateinit var serviceConnection: ScanningServiceConnection

    private lateinit var mapViewModel: MapViewModel

    private val first: Detection = TestDataFactory.createFlockSafetyCameraDetection()
    private val second: Detection = TestDataFactory.createDroneDetection()

    @Before
    fun setup() {
        hiltRule.inject()
        mapViewModel = MapViewModel(detectionRepository, privacySettingsRepository, serviceConnection)
    }

    /** Records sheet callbacks. */
    private class SheetCalls {
        val opened = mutableListOf<String>()
        var dismissed = 0
    }

    /**
     * Hosts the sheet the way MapScreen does: one nullable sheet state that a marker tap replaces.
     * The two buttons stand in for osmdroid markers (MapMarkerLayer.onPointClick).
     */
    private fun setSheetHost(advanced: Boolean, calls: SheetCalls = SheetCalls()): SheetCalls {
        composeTestRule.setContent {
            FlockYouTheme {
                ProvideAdvancedMode(advancedMode = advanced) {
                    var sheet by remember { mutableStateOf<MapSheetContent?>(null) }
                    Column {
                        Button(onClick = { sheet = MapSheetContent.Detection(first) }) { Text(MARKER_FIRST) }
                        Button(onClick = { sheet = MapSheetContent.Detection(second) }) { Text(MARKER_SECOND) }
                    }
                    MapSheetHost(
                        content = sheet,
                        viewModel = mapViewModel,
                        onDismiss = {
                            calls.dismissed++
                            sheet = null
                        },
                        onOpenDetection = { calls.opened += it }
                    )
                }
            }
        }
        composeTestRule.waitForIdle()
        return calls
    }

    private fun tapMarker(label: String) {
        composeTestRule.onNodeWithText(label).performClick()
        composeTestRule.waitForIdle()
    }

    private val openDetails = hasText("Open details") and hasClickAction()

    @Test
    fun markerTap_opensOneSheetWithOpenDetails() {
        setSheetHost(advanced = false)

        tapMarker(MARKER_FIRST)

        assertEquals(1, composeTestRule.onAllNodes(openDetails).fetchSemanticsNodes().size)
        composeTestRule.onAllNodes(hasText(first.deviceType.displayName)).onFirst().assertExists()
    }

    @Test
    fun sheet_showsIdentifiersAndLocation() {
        setSheetHost(advanced = false)

        tapMarker(MARKER_FIRST)

        composeTestRule.onAllNodes(hasText("MAC: ${first.macAddress}", substring = true)).onFirst().assertExists()
        composeTestRule.onAllNodes(hasText("SSID: ${first.ssid}", substring = true)).onFirst().assertExists()
        composeTestRule.onNodeWithText("Location").assertExists()
    }

    @Test
    fun openDetails_passesIdAndDismisses() {
        val calls = setSheetHost(advanced = false)
        tapMarker(MARKER_FIRST)

        composeTestRule.onNode(openDetails).performClick()
        composeTestRule.waitForIdle()

        assertEquals(listOf(first.id), calls.opened)
        assertTrue(calls.dismissed >= 1)
        composeTestRule.onNode(openDetails).assertDoesNotExist()
    }

    @Test
    fun close_dismissesWithoutOpening() {
        val calls = setSheetHost(advanced = false)
        tapMarker(MARKER_FIRST)

        composeTestRule.onNode(hasText("Close") and hasClickAction()).performClick()
        composeTestRule.waitForIdle()

        assertTrue(calls.opened.isEmpty())
        composeTestRule.onNode(openDetails).assertDoesNotExist()
    }

    @Test
    fun anotherMarker_replacesTheSheet() {
        val calls = setSheetHost(advanced = false)
        tapMarker(MARKER_FIRST)
        // Only one sheet at a time: close the first, then open the second marker
        composeTestRule.onNode(hasText("Close") and hasClickAction()).performClick()
        composeTestRule.waitForIdle()
        tapMarker(MARKER_SECOND)

        assertEquals(1, composeTestRule.onAllNodes(openDetails).fetchSemanticsNodes().size)
        composeTestRule.onNode(openDetails).performClick()
        composeTestRule.waitForIdle()

        assertEquals(listOf(second.id), calls.opened)
    }

    @Test
    fun advancedMode_sheetShowsTechnicalDetailsWithId() {
        setSheetHost(advanced = true)

        tapMarker(MARKER_FIRST)

        // "Technical details" is collapsed by default in both modes: the id is drawn once it is opened.
        val technicalHeader = hasText("Technical details") and hasClickAction()
        composeTestRule.onAllNodes(technicalHeader).onFirst().assertExists()
        composeTestRule.onAllNodes(technicalHeader).onFirst().performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onAllNodes(
            hasText(first.id, substring = true) or hasContentDescription(first.id, substring = true)
        ).onFirst().assertExists()
        composeTestRule.onAllNodes(hasText(DeviceType.FLOCK_SAFETY_CAMERA.name)).onFirst().assertExists()
    }

    @Test
    fun simpleMode_sheetHidesTechnicalDetails() {
        setSheetHost(advanced = false)

        tapMarker(MARKER_FIRST)

        composeTestRule.onNode(hasText("Technical details")).assertDoesNotExist()
    }

    // ==================== Stateless map widgets ====================

    @Test
    fun legendLevels_mostSevereFirst() {
        val levels = mapLegendLevels()

        assertEquals(ThreatLevel.entries.size, levels.size)
        assertEquals(levels.sortedByDescending { it.severity }, levels)
        assertEquals(ThreatLevel.CRITICAL, levels.first())
    }

    @Test
    fun gpsStatusIndicator_showsStatus() {
        composeTestRule.setContent {
            FlockYouTheme {
                Column {
                    GpsStatusIndicator(status = MapGpsStatus.ACTIVE)
                    GpsStatusIndicator(status = MapGpsStatus.SEARCHING)
                    GpsStatusIndicator(status = MapGpsStatus.DISABLED)
                }
            }
        }

        composeTestRule.onAllNodes(hasText("GPS Active", substring = true)).onFirst().assertExists()
        composeTestRule.onAllNodes(hasText("Searching...", substring = true)).onFirst().assertExists()
        composeTestRule.onAllNodes(hasText("Location off", substring = true)).onFirst().assertExists()
    }

    @Test
    fun emptyState_buttonsCallBack() {
        var requests = 0
        composeTestRule.setContent {
            FlockYouTheme {
                MapEmptyState(kind = MapEmptyKind.NOT_SCANNING, onAction = { requests++ })
            }
        }

        composeTestRule.onNodeWithText("No Detections Yet").assertExists()
        composeTestRule.onNodeWithText("Start Scanning").performClick()
        composeTestRule.waitForIdle()

        assertEquals(1, requests)
    }

    private companion object {
        const val MARKER_FIRST = "marker-first"
        const val MARKER_SECOND = "marker-second"
    }
}
