package com.flockyou.ui.navigation

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.automirrored.outlined.FormatListBulleted
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material.icons.outlined.Radar
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import com.flockyou.config.OemFeatureFlags
import com.flockyou.ui.components.UiTestTags
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme

/**
 * The four top-level destinations of the bottom navigation bar (docs/ui-rework/designs/Main.dc.html).
 *
 * A tab whose OEM feature flag is off is removed from the bar entirely ([enabledMainTabs]); it never
 * leaves a gap or a disabled item.
 */
enum class MainTab(val label: String) {
    HOME("Home"),
    DETECTIONS("Detections"),
    NEARBY("Nearby"),
    MAP("Map");

    /** Icon drawn when this tab is the current one. */
    val selectedIcon: ImageVector
        get() = when (this) {
            HOME -> Icons.Filled.Home
            DETECTIONS -> Icons.AutoMirrored.Filled.FormatListBulleted
            NEARBY -> Icons.Filled.Radar
            MAP -> Icons.Filled.Map
        }

    /** Icon drawn when another tab is current. */
    val unselectedIcon: ImageVector
        get() = when (this) {
            HOME -> Icons.Outlined.Home
            DETECTIONS -> Icons.AutoMirrored.Outlined.FormatListBulleted
            NEARBY -> Icons.Outlined.Radar
            MAP -> Icons.Outlined.Map
        }
}

/** Whether the build includes this tab. MAP follows [OemFeatureFlags.MAP_ENABLED]; the others are always on. */
val MainTab.isEnabled: Boolean
    get() = when (this) {
        MainTab.MAP -> OemFeatureFlags.MAP_ENABLED
        MainTab.HOME, MainTab.DETECTIONS, MainTab.NEARBY -> true
    }

/** Test tag of this tab's bar item ([UiTestTags.TAB_HOME] ...). */
val MainTab.uiTestTag: String
    get() = when (this) {
        MainTab.HOME -> UiTestTags.TAB_HOME
        MainTab.DETECTIONS -> UiTestTags.TAB_DETECTIONS
        MainTab.NEARBY -> UiTestTags.TAB_NEARBY
        MainTab.MAP -> UiTestTags.TAB_MAP
    }

/** The tabs shown in the bar, in order, with OEM-disabled tabs removed. */
fun enabledMainTabs(): List<MainTab> = MainTab.entries.filter { it.isEnabled }

/** Badge text for [count]: null when there is nothing to show, "99+" above 99. */
internal fun mainTabBadgeLabel(count: Int): String? = when {
    count <= 0 -> null
    count > MAX_BADGE_COUNT -> "$MAX_BADGE_COUNT+"
    else -> count.toString()
}

/** Spoken description of a tab, e.g. "Detections, 2 need review". */
internal fun mainTabContentDescription(tab: MainTab, badgeCount: Int): String {
    if (tab != MainTab.DETECTIONS || badgeCount <= 0) return tab.label
    val label = mainTabBadgeLabel(badgeCount)
    val verb = if (badgeCount == 1) "needs" else "need"
    return "${tab.label}, $label $verb review"
}

private const val MAX_BADGE_COUNT = 99

/**
 * App bottom navigation bar on M3 [NavigationBar].
 *
 * @param selected the current tab, or null when a pushed screen (not a tab) is showing
 * @param onSelect called on every tap, including a tap on the current tab (the host decides whether that
 *   scrolls to top, pops to the tab root, or does nothing)
 * @param detectionsBadgeCount detections that need review; a numeric badge is drawn on DETECTIONS only
 *   when this is above zero. There is no "all clear" badge.
 */
@Composable
fun FlockBottomBar(
    selected: MainTab?,
    onSelect: (MainTab) -> Unit,
    modifier: Modifier = Modifier,
    detectionsBadgeCount: Int = 0
) {
    val scheme = MaterialTheme.colorScheme
    // Pairs checked in ComponentContrastTest ("FlockBottomBar: ...").
    val itemColors = NavigationBarItemDefaults.colors(
        selectedIconColor = scheme.onPrimaryContainer,
        selectedTextColor = scheme.onSurface,
        indicatorColor = scheme.primaryContainer,
        unselectedIconColor = scheme.onSurfaceVariant,
        unselectedTextColor = scheme.onSurfaceVariant
    )
    val tabs = remember { enabledMainTabs() }
    NavigationBar(
        modifier = modifier.testTag(UiTestTags.BOTTOM_BAR),
        containerColor = scheme.surface,
        contentColor = scheme.onSurfaceVariant,
        tonalElevation = FlockTheme.elevation.level0
    ) {
        tabs.forEach { tab ->
            val isSelected = tab == selected
            val badgeLabel = if (tab == MainTab.DETECTIONS) mainTabBadgeLabel(detectionsBadgeCount) else null
            val description = mainTabContentDescription(tab, if (tab == MainTab.DETECTIONS) detectionsBadgeCount else 0)
            NavigationBarItem(
                selected = isSelected,
                onClick = { onSelect(tab) },
                // The badge is drawn without its own semantics; this description speaks it
                // ("Detections, 2 need review").
                modifier = Modifier
                    .testTag(tab.uiTestTag)
                    .semantics { contentDescription = description },
                icon = {
                    val icon = if (isSelected) tab.selectedIcon else tab.unselectedIcon
                    if (badgeLabel != null) {
                        BadgedBox(
                            badge = {
                                Badge(
                                    containerColor = FlockTheme.colors.threatHigh.accent,
                                    contentColor = scheme.background
                                ) {
                                    Text(
                                        text = badgeLabel,
                                        fontWeight = FontWeight.Bold,
                                        // Spoken once, by the item's description; not again as "2".
                                        modifier = Modifier.clearAndSetSemantics { }
                                    )
                                }
                            }
                        ) {
                            Icon(imageVector = icon, contentDescription = null)
                        }
                    } else {
                        Icon(imageVector = icon, contentDescription = null)
                    }
                },
                label = {
                    Text(
                        text = tab.label,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        maxLines = 1
                    )
                },
                alwaysShowLabel = true,
                colors = itemColors
            )
        }
    }
}

// ---- Previews -------------------------------------------------------------------------------

@Composable
private fun FlockBottomBarPreviewContent(darkTheme: Boolean) {
    FlockYouTheme(darkTheme = darkTheme) {
        Surface(color = MaterialTheme.colorScheme.background) {
            Column {
                var selected by remember { mutableStateOf(MainTab.HOME) }
                FlockBottomBar(selected = selected, onSelect = { selected = it }, detectionsBadgeCount = 2)
                Spacer(Modifier.height(FlockTheme.spacing.lg))
                FlockBottomBar(selected = MainTab.DETECTIONS, onSelect = {}, detectionsBadgeCount = 0)
                Spacer(Modifier.height(FlockTheme.spacing.lg))
                FlockBottomBar(selected = null, onSelect = {}, detectionsBadgeCount = 250)
            }
        }
    }
}

@Preview(name = "FlockBottomBar dark", widthDp = 390)
@Composable
private fun FlockBottomBarDarkPreview() = FlockBottomBarPreviewContent(darkTheme = true)

@Preview(name = "FlockBottomBar light", widthDp = 390)
@Composable
private fun FlockBottomBarLightPreview() = FlockBottomBarPreviewContent(darkTheme = false)
