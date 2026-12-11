package com.flockyou.ui.screens

import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.flockyou.MainActivity
import com.flockyou.config.OemFeatureFlags
import com.flockyou.data.DetectionSettingsRepository
import com.flockyou.data.model.Detection
import com.flockyou.data.repository.DetectionRepository
import com.flockyou.ui.components.UiTestTags
import com.flockyou.ui.navigation.MainTab
import com.flockyou.ui.navigation.uiTestTag
import com.flockyou.utils.TestDataFactory
import com.flockyou.utils.TestHelpers
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import javax.inject.Inject

/**
 * App-level E2E tests of the main shell: the bottom bar destinations (Home, Detections, Nearby,
 * Map) that replaced the old MainScreen pager, and the Detections -> detail flow.
 *
 * These run in MainActivity with the real Hilt graph and database. When the device has not
 * granted the onboarding permissions, MainActivity shows the permission wizard instead of the
 * shell; the tests are then skipped (assumption) rather than failing.
 *
 * Covered:
 * - The bar shows Home / Detections / Nearby / Map; Map is absent when MAP is disabled.
 * - Home is the start destination; each tab opens its screen; rapid switching does not crash.
 * - A detection inserted into the repository appears on the Detections tab, and one tap opens the
 *   full-screen detail in simple and in advanced mode; Back returns to the list.
 * - Detections search field, the stable list / row test tags, and the filter sheet ("Filters")
 *   opened from the Detections overflow.
 * - Service health is reached from Settings > System (it is no longer a Home button).
 *
 * Removed with the old UI (see MAINSCREEN_TEST_COVERAGE.md): History / Cellular / Flipper pager
 * tabs, the History filter-button-in-top-bar test, the expand-on-first-tap card and the detail
 * bottom sheet. Their behaviour is covered by MainScreenE2ETest (bar), DetectionsScreenTest (list)
 * and DetectionDetailScreenTest (detail).
 */
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class MainScreenTest {

    @get:Rule(order = 0)
    var hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeTestRule = createAndroidComposeRule<MainActivity>()

    @Inject
    lateinit var detectionRepository: DetectionRepository

    @Inject
    lateinit var detectionSettingsRepository: DetectionSettingsRepository

    private val context = TestHelpers.getContext()

    @Before
    fun setup() {
        hiltRule.inject()
        TestHelpers.clearAppData(context)
        runBlocking {
            detectionRepository.deleteAllDetections()
            detectionSettingsRepository.setAdvancedMode(false)
        }
    }

    @After
    fun cleanup() {
        runBlocking {
            detectionRepository.deleteAllDetections()
            detectionSettingsRepository.setAdvancedMode(false)
        }
    }

    // ==================== Helpers ====================

    /**
     * A bottom bar item, found by its stable test tag (UiTestTags.TAB_*). Tabs that are not in the
     * bar (the removed pager tabs) fall back to a description match so absence can be asserted.
     */
    private fun tab(label: String): SemanticsMatcher {
        val tag = MainTab.entries.firstOrNull { it.label == label }?.uiTestTag
        return if (tag != null) {
            hasTestTag(tag) and isSelectable()
        } else {
            hasContentDescription(label, substring = true) and isSelectable()
        }
    }

    /** Skips the test when MainActivity is not showing the main shell (permission wizard, lock). */
    private fun assumeShellVisible() {
        val shown = runCatching {
            composeTestRule.waitUntil(SHELL_TIMEOUT_MS) {
                composeTestRule.onAllNodes(tab("Home")).fetchSemanticsNodes().isNotEmpty()
            }
        }.isSuccess
        assumeTrue("Main shell not shown (permissions not granted or app locked)", shown)
    }

    private fun openTab(label: String) {
        composeTestRule.onNode(tab(label)).performClick()
        composeTestRule.waitForIdle()
    }

    private fun waitForNode(matcher: SemanticsMatcher, timeoutMs: Long = DATA_TIMEOUT_MS) {
        composeTestRule.waitUntil(timeoutMs) {
            composeTestRule.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
        }
    }

    /** The clickable Detections row of [detection] (its contentDescription carries the title). */
    private fun row(detection: Detection): SemanticsMatcher =
        hasContentDescription(detection.deviceType.displayName, substring = true) and hasClickAction()

    private fun insert(detection: Detection) = runBlocking { detectionRepository.insertDetection(detection) }

    // ==================== Bottom bar ====================

    @Test
    fun bottomBar_showsHomeDetectionsNearby() {
        assumeShellVisible()

        composeTestRule.onNode(tab("Home")).assertExists()
        composeTestRule.onNode(tab("Detections")).assertExists()
        composeTestRule.onNode(tab("Nearby")).assertExists()
    }

    @Test
    fun bottomBar_showsMapWhenEnabled() {
        assumeTrue(OemFeatureFlags.MAP_ENABLED)
        assumeShellVisible()

        composeTestRule.onNode(tab("Map")).assertExists()
    }

    @Test
    fun bottomBar_mapAbsentWhenDisabled() {
        // BuildConfig flag: only a build with OEM_FEATURE_MAP_ENABLED=false runs this
        assumeFalse(OemFeatureFlags.MAP_ENABLED)
        assumeShellVisible()

        composeTestRule.onNode(tab("Map")).assertDoesNotExist()
    }

    @Test
    fun bottomBar_oldPagerTabsAreGone() {
        assumeShellVisible()

        composeTestRule.onNode(tab("History")).assertDoesNotExist()
        composeTestRule.onNode(tab("Cellular")).assertDoesNotExist()
        composeTestRule.onNode(tab("Flipper")).assertDoesNotExist()
    }

    @Test
    fun startsOnHome() {
        assumeShellVisible()

        composeTestRule.onNode(tab("Home")).assertIsSelected()
        composeTestRule.onNode(tab("Detections")).assertIsNotSelected()
    }

    @Test
    fun canNavigateToDetections() {
        assumeShellVisible()

        openTab("Detections")

        composeTestRule.onNode(tab("Detections")).assertIsSelected()
        composeTestRule.onNodeWithContentDescription("Search detections").assertExists()
    }

    @Test
    fun canNavigateToNearby() {
        assumeShellVisible()

        openTab("Nearby")

        composeTestRule.onNode(tab("Nearby")).assertIsSelected()
        composeTestRule.onNodeWithText("Hold list").assertExists()
    }

    @Test
    fun canNavigateToMap() {
        assumeTrue(OemFeatureFlags.MAP_ENABLED)
        assumeShellVisible()

        openTab("Map")

        composeTestRule.onNode(tab("Map")).assertIsSelected()
        waitForNode(hasTestTag(UiTestTags.MAP_VIEW))
    }

    @Test
    fun canNavigateToHome_showsHomeList() {
        assumeShellVisible()

        openTab("Detections")
        openTab("Home")

        waitForNode(hasTestTag(UiTestTags.HOME))
    }

    @Test
    fun canNavigateBackToHome() {
        assumeShellVisible()

        openTab("Detections")
        openTab("Nearby")
        openTab("Home")

        composeTestRule.onNode(tab("Home")).assertIsSelected()
    }

    @Test
    fun rapidTabSwitchingDoesNotCrash() {
        assumeShellVisible()

        repeat(3) {
            openTab("Detections")
            openTab("Nearby")
            if (OemFeatureFlags.MAP_ENABLED) openTab("Map")
            openTab("Home")
        }

        composeTestRule.onNode(tab("Home")).assertIsSelected()
    }

    // ==================== Detections -> detail ====================

    @Test
    fun detections_showInsertedDetection() {
        assumeShellVisible()
        val detection = TestDataFactory.createFlockSafetyCameraDetection()
        insert(detection)

        openTab("Detections")

        waitForNode(row(detection))
        composeTestRule.onAllNodes(row(detection)).onFirst().assertExists()
    }

    @Test
    fun detections_updateWhenDetectionAdded() {
        assumeShellVisible()
        openTab("Detections")

        val detection = TestDataFactory.createDroneDetection()
        insert(detection)

        waitForNode(row(detection))
    }

    @Test
    fun detections_firstTapOpensDetail_simpleMode() {
        assumeShellVisible()
        val detection = TestDataFactory.createFlockSafetyCameraDetection()
        insert(detection)
        openTab("Detections")
        waitForNode(row(detection))

        composeTestRule.onAllNodes(row(detection)).onFirst().performClick()

        waitForNode(hasText("${detection.protocol.displayName} detection"))
        composeTestRule.onNodeWithContentDescription("Back").assertExists()
    }

    @Test
    fun detections_firstTapOpensDetail_advancedMode() {
        assumeShellVisible()
        runBlocking { detectionSettingsRepository.setAdvancedMode(true) }
        val detection = TestDataFactory.createFlockSafetyCameraDetection()
        insert(detection)
        openTab("Detections")
        waitForNode(row(detection))

        composeTestRule.onAllNodes(row(detection)).onFirst().performClick()

        waitForNode(hasText("${detection.protocol.displayName} detection"))
        // Advanced mode: the detail carries the "Technical details" section (collapsed by default)
        composeTestRule.onAllNodes(hasScrollToIndexAction()).onFirst()
            .performScrollToNode(hasText("Technical details") and hasClickAction())
    }

    @Test
    fun detail_backReturnsToDetections() {
        assumeShellVisible()
        val detection = TestDataFactory.createFlockSafetyCameraDetection()
        insert(detection)
        openTab("Detections")
        waitForNode(row(detection))
        composeTestRule.onAllNodes(row(detection)).onFirst().performClick()
        waitForNode(hasText("${detection.protocol.displayName} detection"))

        composeTestRule.onNodeWithContentDescription("Back").performClick()

        waitForNode(tab("Detections"))
        composeTestRule.onNode(tab("Detections")).assertIsSelected()
    }

    @Test
    fun detections_listUsesStableRowTag() {
        assumeShellVisible()
        val detection = TestDataFactory.createFlockSafetyCameraDetection()
        insert(detection)

        openTab("Detections")

        waitForNode(hasTestTag(UiTestTags.DETECTIONS_LIST))
        waitForNode(hasTestTag(UiTestTags.detectionRow(detection.id)))
    }

    @Test
    fun detections_canOpenFilterSheet() {
        assumeShellVisible()
        openTab("Detections")

        // Filters live on the Detections tab: overflow "More options" > "All filters" opens the sheet
        composeTestRule.onNode(hasContentDescription("More options", substring = true)).performClick()
        composeTestRule.onNodeWithText("All filters", substring = true).performClick()

        waitForNode(hasText("Filters"))
        composeTestRule.onNodeWithText("Quick Filters").assertExists()
    }

    @Test
    fun settings_serviceHealthIsUnderSystem() {
        assumeShellVisible()

        // Home top bar > Settings hub > System > Service health
        composeTestRule.onNodeWithContentDescription("Settings").performClick()
        waitForNode(hasText("Settings"))
        composeTestRule.onAllNodes(hasScrollToIndexAction()).onFirst()
            .performScrollToNode(hasText("Service health"))
        composeTestRule.onAllNodes(hasText("System")).onFirst().assertExists()
        composeTestRule.onAllNodes(hasText("Service health") and hasClickAction()).onFirst().performClick()

        // The pushed Service health screen (its top bar title)
        waitForNode(hasText("Service health") and hasClickAction().not())
    }

    @Test
    fun detections_searchFieldAcceptsText() {
        assumeShellVisible()
        openTab("Detections")

        composeTestRule.onNodeWithContentDescription("Search detections").performClick()
        composeTestRule.onNode(hasSetTextAction()).performTextInput("Flock")
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithContentDescription("Close search").assertExists()
    }

    @Test
    fun detections_handleNullFieldsAndLongSsid() {
        assumeShellVisible()
        insert(TestDataFactory.createTestDetection(macAddress = null, ssid = null, latitude = null, longitude = null))
        insert(TestDataFactory.createTestDetection(ssid = "A".repeat(256)))

        openTab("Detections")

        composeTestRule.onNode(tab("Detections")).assertIsSelected()
    }

    @Test
    fun detections_handleLargeList() {
        assumeShellVisible()
        TestDataFactory.createMultipleDetections(100).forEach { insert(it) }

        openTab("Detections")
        composeTestRule.waitForIdle()

        composeTestRule.onNode(tab("Detections")).assertIsSelected()
    }

    private companion object {
        const val SHELL_TIMEOUT_MS = 5_000L
        const val DATA_TIMEOUT_MS = 5_000L
    }
}
