package com.flockyou.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.flockyou.config.OemFeatureFlags
import com.flockyou.ui.navigation.FlockBottomBar
import com.flockyou.ui.navigation.MainTab
import com.flockyou.ui.navigation.uiTestTag
import com.flockyou.ui.components.UiTestTags
import com.flockyou.ui.navigation.enabledMainTabs
import com.flockyou.ui.theme.FlockYouTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Tests of the app bottom navigation ([FlockBottomBar] / [MainTab]), which replaced the old
 * MainScreen pager with its Home / History / Cellular / Flipper tabs.
 *
 * The bar is tested on its own (stateless, fake selection state), so no Hilt graph is needed. The
 * app-level navigation through MainActivity is covered by [com.flockyou.ui.screens.MainScreenTest].
 *
 * Covered:
 * - The bar shows Home, Detections, Nearby and Map, in that order.
 * - Map is absent when OEM_FEATURE_MAP_ENABLED is off (the flag is a BuildConfig constant, so the
 *   "absent" test runs only in a build with the flag off and is skipped otherwise).
 * - Selection, onSelect on every tap (including the current tab), and the Detections badge.
 * - The old Cellular and Flipper bottom tabs no longer exist.
 */
@RunWith(AndroidJUnit4::class)
class MainScreenE2ETest {

    @get:Rule
    val composeTestRule = createComposeRule()

    /** A bottom bar item: a selectable node whose description starts with the tab label. */
    private fun tab(label: String): SemanticsMatcher = hasContentDescription(label, substring = true) and isSelectable()

    private fun setBar(
        initial: MainTab? = MainTab.HOME,
        badgeCount: Int = 0,
        onSelect: (MainTab) -> Unit = {}
    ) {
        composeTestRule.setContent {
            FlockYouTheme {
                var selected by remember { mutableStateOf(initial) }
                FlockBottomBar(
                    selected = selected,
                    onSelect = { tab ->
                        selected = tab
                        onSelect(tab)
                    },
                    detectionsBadgeCount = badgeCount
                )
            }
        }
        composeTestRule.waitForIdle()
    }

    // ==================== Destinations ====================

    @Test
    fun bottomBar_showsHomeDetectionsNearby() {
        setBar()

        composeTestRule.onNode(tab("Home")).assertExists()
        composeTestRule.onNode(tab("Detections")).assertExists()
        composeTestRule.onNode(tab("Nearby")).assertExists()
    }

    @Test
    fun bottomBar_showsMapWhenMapEnabled() {
        assumeTrue("Map is compiled out of this build", OemFeatureFlags.MAP_ENABLED)
        setBar()

        composeTestRule.onNode(tab("Map")).assertExists()
    }

    @Test
    fun bottomBar_mapAbsentWhenMapDisabled() {
        // OEM_FEATURE_MAP_ENABLED is a BuildConfig constant and cannot be toggled at test time
        assumeFalse("Map is enabled in this build", OemFeatureFlags.MAP_ENABLED)
        setBar()

        composeTestRule.onNode(tab("Map")).assertDoesNotExist()
        composeTestRule.onNode(tab("Nearby")).assertExists()
    }

    @Test
    fun enabledTabs_followMapFlag() {
        val tabs = enabledMainTabs()

        assertEquals(listOf(MainTab.HOME, MainTab.DETECTIONS, MainTab.NEARBY), tabs.take(3))
        assertEquals(OemFeatureFlags.MAP_ENABLED, MainTab.MAP in tabs)
    }

    @Test
    fun bottomBar_exposesStableTestTags() {
        setBar()

        composeTestRule.onNode(hasTestTag(UiTestTags.BOTTOM_BAR)).assertExists()
        enabledMainTabs().forEach { tab ->
            composeTestRule.onNode(hasTestTag(tab.uiTestTag) and isSelectable()).assertExists()
        }
        composeTestRule.onNode(hasTestTag(UiTestTags.TAB_HOME)).assertIsSelected()
    }

    @Test
    fun bottomBar_oldPagerTabsAreGone() {
        setBar()

        composeTestRule.onNode(tab("History")).assertDoesNotExist()
        composeTestRule.onNode(tab("Cellular")).assertDoesNotExist()
        composeTestRule.onNode(tab("Flipper")).assertDoesNotExist()
    }

    @Test
    fun bottomBar_showsLabels() {
        setBar()

        enabledMainTabs().forEach { tab ->
            composeTestRule.onNodeWithText(tab.label, useUnmergedTree = true).assertExists()
        }
    }

    // ==================== Selection ====================

    @Test
    fun bottomBar_marksSelectedTab() {
        setBar(initial = MainTab.HOME)

        composeTestRule.onNode(tab("Home")).assertIsSelected()
        composeTestRule.onNode(tab("Detections")).assertIsNotSelected()
    }

    @Test
    fun bottomBar_tapSelectsTab() {
        val selections = mutableListOf<MainTab>()
        setBar(initial = MainTab.HOME, onSelect = { selections += it })

        composeTestRule.onNode(tab("Detections")).performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNode(tab("Nearby")).performClick()
        composeTestRule.waitForIdle()

        assertEquals(listOf(MainTab.DETECTIONS, MainTab.NEARBY), selections)
        composeTestRule.onNode(tab("Nearby")).assertIsSelected()
        composeTestRule.onNode(tab("Home")).assertIsNotSelected()
    }

    @Test
    fun bottomBar_tapOnCurrentTabStillCallsOnSelect() {
        val selections = mutableListOf<MainTab>()
        setBar(initial = MainTab.HOME, onSelect = { selections += it })

        composeTestRule.onNode(tab("Home")).performClick()
        composeTestRule.waitForIdle()

        assertEquals(listOf(MainTab.HOME), selections)
    }

    @Test
    fun bottomBar_noSelectionOnPushedScreen() {
        setBar(initial = null)

        enabledMainTabs().forEach { composeTestRule.onNode(tab(it.label)).assertIsNotSelected() }
    }

    @Test
    fun bottomBar_rapidSwitchingDoesNotCrash() {
        val selections = mutableListOf<MainTab>()
        setBar(onSelect = { selections += it })

        repeat(5) {
            enabledMainTabs().forEach { composeTestRule.onNode(tab(it.label)).performClick() }
        }
        composeTestRule.waitForIdle()

        assertEquals(5 * enabledMainTabs().size, selections.size)
    }

    // ==================== Detections badge ====================

    @Test
    fun badge_describesDetectionsThatNeedReview() {
        setBar(badgeCount = 2)

        composeTestRule.onNode(tab("Detections, 2 need review")).assertExists()
    }

    @Test
    fun badge_singularWording() {
        setBar(badgeCount = 1)

        composeTestRule.onNode(tab("Detections, 1 needs review")).assertExists()
    }

    @Test
    fun badge_capsAt99() {
        setBar(badgeCount = 250)

        composeTestRule.onNode(tab("Detections, 99+ need review")).assertExists()
        composeTestRule.onNodeWithText("99+", useUnmergedTree = true).assertExists()
    }

    @Test
    fun badge_absentWhenNothingToReview() {
        setBar(badgeCount = 0)

        composeTestRule.onNode(tab("need review")).assertDoesNotExist()
        composeTestRule.onNode(tab("needs review")).assertDoesNotExist()
    }

    @Test
    fun badge_onlyOnDetections() {
        setBar(badgeCount = 3)

        assertTrue(composeTestRule.onAllNodes(tab("need review")).fetchSemanticsNodes().size == 1)
        assertFalse(
            composeTestRule.onAllNodes(tab("Home, ")).fetchSemanticsNodes().isNotEmpty()
        )
    }
}
