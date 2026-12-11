package com.flockyou.ui

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.flockyou.MainActivity
import com.flockyou.config.OemFeatureFlags
import com.flockyou.ui.components.UiTestTags
import com.flockyou.utils.TestHelpers
import com.flockyou.utils.TestHelpers.assumeMainShell
import com.flockyou.utils.TestHelpers.openMainTab
import com.flockyou.utils.TestHelpers.openSettingsHub
import com.flockyou.utils.TestHelpers.openSettingsRow
import com.flockyou.utils.TestHelpers.waitForNode
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * E2E tests for app navigation in MainActivity.
 *
 * Hierarchy after the UI rework:
 * - Bottom bar: Home / Detections / Nearby / Map (Map only with OEM_FEATURE_MAP_ENABLED), found by
 *   their stable test tags (UiTestTags.TAB_*).
 * - Settings is pushed from the Home top bar ("Settings") and is a hub of groups: Protection,
 *   Alerts, Privacy and security, Devices and AI, System. Each row pushes its screen; Back returns
 *   to the hub.
 *
 * Tests are skipped (assumption) when MainActivity shows the permission wizard or the lock screen
 * instead of the main shell.
 */
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class NavigationE2ETest {

    @get:Rule(order = 0)
    var hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeTestRule = createAndroidComposeRule<MainActivity>()

    private val context = TestHelpers.getContext()

    @Before
    fun setup() {
        hiltRule.inject()
        TestHelpers.clearAppData(context)
    }

    private fun tab(tag: String): SemanticsMatcher = hasTestTag(tag) and isSelectable()

    // ==================== Bottom Navigation Tests ====================

    @Test
    fun navigation_bottomNavIsDisplayed() {
        composeTestRule.assumeMainShell()

        composeTestRule.onNode(hasTestTag(UiTestTags.BOTTOM_BAR)).assertIsDisplayed()
        composeTestRule.onNode(tab(UiTestTags.TAB_HOME)).assertIsDisplayed()
        composeTestRule.onNode(tab(UiTestTags.TAB_DETECTIONS)).assertIsDisplayed()
        composeTestRule.onNode(tab(UiTestTags.TAB_NEARBY)).assertIsDisplayed()
    }

    @Test
    fun navigation_homeTabIsSelectedByDefault() {
        composeTestRule.assumeMainShell()

        composeTestRule.onNode(tab(UiTestTags.TAB_HOME)).assertIsSelected()
        composeTestRule.waitForNode(hasTestTag(UiTestTags.HOME))
    }

    @Test
    fun navigation_canNavigateToDetections() {
        composeTestRule.assumeMainShell()

        composeTestRule.openMainTab(UiTestTags.TAB_DETECTIONS)

        composeTestRule.onNode(tab(UiTestTags.TAB_DETECTIONS)).assertIsSelected()
    }

    @Test
    fun navigation_canNavigateToMap() {
        assumeTrue("Map is compiled out of this build", OemFeatureFlags.MAP_ENABLED)
        composeTestRule.assumeMainShell()

        composeTestRule.openMainTab(UiTestTags.TAB_MAP)

        composeTestRule.onNode(tab(UiTestTags.TAB_MAP)).assertIsSelected()
        composeTestRule.waitForNode(hasTestTag(UiTestTags.MAP_VIEW))
    }

    @Test
    fun navigation_canNavigateToSettings() {
        composeTestRule.assumeMainShell()

        composeTestRule.openSettingsHub()

        composeTestRule.onNodeWithText("Settings").assertIsDisplayed()
        // Settings is a pushed screen: no bottom bar
        composeTestRule.onNode(hasTestTag(UiTestTags.BOTTOM_BAR)).assertDoesNotExist()
    }

    @Test
    fun navigation_backFromSettingsReturnsToHome() {
        composeTestRule.assumeMainShell()

        composeTestRule.openSettingsHub()
        composeTestRule.onNodeWithContentDescription("Back").performClick()

        composeTestRule.waitForNode(tab(UiTestTags.TAB_HOME))
        composeTestRule.onNode(tab(UiTestTags.TAB_HOME)).assertIsSelected()
    }

    // ==================== Settings Navigation Tests ====================

    @Test
    fun navigation_settingsShowsGroups() {
        composeTestRule.assumeMainShell()

        composeTestRule.openSettingsHub()

        listOf("Protection", "Alerts", "Privacy and security", "Devices and AI", "System").forEach { group ->
            composeTestRule.onAllNodes(hasScrollToIndexAction()).onFirst().performScrollToNode(hasText(group))
            composeTestRule.onAllNodesWithText(group).onFirst().assertExists()
        }
    }

    @Test
    fun navigation_canNavigateToAppLock() {
        composeTestRule.assumeMainShell()

        composeTestRule.openSettingsHub()
        composeTestRule.openSettingsRow("App lock")

        composeTestRule.waitForNode(hasText("App lock") and !hasClickAction())
    }

    @Test
    fun navigation_canNavigateToDataAndRetention() {
        composeTestRule.assumeMainShell()

        composeTestRule.openSettingsHub()
        composeTestRule.openSettingsRow("Data and retention")

        composeTestRule.waitForNode(hasText("Data and retention") and !hasClickAction())
    }

    @Test
    fun navigation_canNavigateToEmergencyWipe() {
        assumeTrue("Emergency wipe is compiled out of this build", OemFeatureFlags.NUKE_ENABLED)
        composeTestRule.assumeMainShell()

        composeTestRule.openSettingsHub()
        composeTestRule.openSettingsRow("Emergency wipe")

        composeTestRule.waitForNode(hasText("Emergency wipe") and !hasClickAction())
    }

    @Test
    fun navigation_canNavigateToServiceHealthUnderSystem() {
        composeTestRule.assumeMainShell()

        composeTestRule.openSettingsHub()
        composeTestRule.openSettingsRow("Service health")

        composeTestRule.waitForNode(hasText("Service health") and !hasClickAction())
    }

    // ==================== Back Navigation Tests ====================

    @Test
    fun navigation_backFromSettingsSubscreen() {
        composeTestRule.assumeMainShell()

        composeTestRule.openSettingsHub()
        composeTestRule.openSettingsRow("App lock")
        composeTestRule.waitForNode(hasText("App lock") and !hasClickAction())

        composeTestRule.onNodeWithContentDescription("Back").performClick()

        // Back at the hub
        composeTestRule.waitForNode(hasText("Protection"))
        composeTestRule.onNodeWithText("Settings").assertIsDisplayed()
    }

    // ==================== Edge Cases ====================

    @Test
    fun navigation_rapidTabSwitchingDoesNotCrash() {
        composeTestRule.assumeMainShell()

        repeat(10) {
            composeTestRule.openMainTab(UiTestTags.TAB_DETECTIONS)
            composeTestRule.openMainTab(UiTestTags.TAB_NEARBY)
            if (OemFeatureFlags.MAP_ENABLED) composeTestRule.openMainTab(UiTestTags.TAB_MAP)
            composeTestRule.openMainTab(UiTestTags.TAB_HOME)
        }

        composeTestRule.onNode(tab(UiTestTags.TAB_HOME)).assertIsSelected()
    }

    @Test
    fun navigation_doubleClickOnSameTabDoesNotCrash() {
        composeTestRule.assumeMainShell()

        repeat(5) { composeTestRule.openMainTab(UiTestTags.TAB_DETECTIONS) }

        composeTestRule.onNode(tab(UiTestTags.TAB_DETECTIONS)).assertIsSelected()
    }
}
