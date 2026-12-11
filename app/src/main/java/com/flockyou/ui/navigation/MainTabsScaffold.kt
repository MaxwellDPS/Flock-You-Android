package com.flockyou.ui.navigation

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.compose.currentBackStackEntryAsState
import com.flockyou.detection.remoteid.LiveDroneBanners
import com.flockyou.ui.components.LiveDroneBanner
import com.flockyou.ui.components.LocalAppSnackbarHostState
import com.flockyou.ui.screens.LiveDroneMapViewModel
import com.flockyou.ui.screens.MainViewModel

/**
 * The tab destination of [route], or null when [route] is not a bottom-bar tab or its tab is
 * compiled out by an OEM flag (Map without MAP_ENABLED). Pure.
 */
internal fun mainTabFor(route: Route?): MainTab? {
    val tab = when (route) {
        Route.Home -> MainTab.HOME
        Route.Detections -> MainTab.DETECTIONS
        Route.Nearby -> MainTab.NEARBY
        Route.Map -> MainTab.MAP
        else -> null
    }
    return tab?.takeIf { it.isEnabled }
}

/** The destination of this tab inside the [Route.Main] graph; the inverse of [mainTabFor]. */
internal val MainTab.route: Route
    get() = when (this) {
        MainTab.HOME -> Route.Home
        MainTab.DETECTIONS -> Route.Detections
        MainTab.NEARBY -> Route.Nearby
        MainTab.MAP -> Route.Map
    }

/** The enabled tab whose destination is [destination] (or one of its parents), else null. */
internal fun mainTabForDestination(destination: NavDestination?): MainTab? {
    if (destination == null) return null
    return enabledMainTabs().firstOrNull { tab ->
        destination.hierarchy.any { it.hasRoute(tab.route::class) }
    }
}

/**
 * The back stack entry of the [Route.Main] tab graph, or null while the graph is not set yet or the
 * graph is not on the back stack.
 */
internal fun NavController.mainGraphEntryOrNull(): NavBackStackEntry? =
    try {
        getBackStackEntry<Route.Main>()
    } catch (e: IllegalArgumentException) {
        null
    } catch (e: IllegalStateException) {
        null
    }

/**
 * App scaffold around the NavHost: the bottom bar (only while a tab destination is current), the
 * one app-wide snackbar host ([LocalAppSnackbarHostState]) and the [MainViewModel.userMessages]
 * relay.
 *
 * [content] receives the modifier for the NavHost: it pads for the bottom bar and consumes those
 * insets, so tab screens do not pad the navigation bar a second time; pushed screens (no bar) get
 * zero padding and handle their own insets. It also receives the tab graph's [MainViewModel]
 * (null until the graph is on the back stack), e.g. for deep link handling.
 *
 * @param onSelectTab called for a tap on a tab other than the current one
 * @param onOpenDrones called for a tap on the live drone banner
 */
@Composable
fun MainTabsScaffold(
    navController: NavController,
    onSelectTab: (MainTab) -> Unit,
    onOpenDrones: () -> Unit = {},
    content: @Composable (modifier: Modifier, mainViewModel: MainViewModel?) -> Unit
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val currentEntry by navController.currentBackStackEntryAsState()
    val selectedTab = mainTabForDestination(currentEntry?.destination)

    // The VM shared by the tab screens (scoped to the tab graph entry), once the graph is on the
    // back stack. Recomputed only when the current entry changes.
    val mainEntry = remember(currentEntry) {
        if (currentEntry == null) null else navController.mainGraphEntryOrNull()
    }
    val mainViewModel: MainViewModel? = mainEntry?.let { hiltViewModel<MainViewModel>(it) }

    if (mainViewModel != null) {
        LaunchedEffect(mainViewModel, snackbarHostState) {
            mainViewModel.userMessages.collect { snackbarHostState.showSnackbar(it) }
        }
    }

    CompositionLocalProvider(LocalAppSnackbarHostState provides snackbarHostState) {
        Scaffold(
            contentWindowInsets = WindowInsets(0),
            // Above the bottom bar when it is shown; otherwise kept off the gesture / nav bar.
            snackbarHost = {
                SnackbarHost(
                    hostState = snackbarHostState,
                    modifier = if (selectedTab == null) Modifier.navigationBarsPadding() else Modifier
                )
            },
            bottomBar = {
                if (selectedTab != null) {
                    MainTabsBottomBar(
                        selected = selectedTab,
                        viewModel = mainViewModel,
                        onSelect = { tab -> if (tab != selectedTab) onSelectTab(tab) }
                    )
                }
            }
        ) { innerPadding: PaddingValues ->
            // Live drone banner (Remote ID being received) above every screen but the Drones map
            val onDronesScreen = currentEntry?.destination?.hasRoute(Route.Drones::class) == true
            Column(
                modifier = Modifier
                    .padding(innerPadding)
                    .consumeWindowInsets(innerPadding)
            ) {
                val bannerShown = LiveDroneBannerHost(
                    hidden = onDronesScreen,
                    onOpen = if (Route.Drones.isEnabled()) onOpenDrones else null
                )
                content(
                    // The banner pads the status bar itself: the screen below must not pad it again
                    Modifier
                        .weight(1f)
                        .then(if (bannerShown) Modifier.consumeWindowInsets(WindowInsets.statusBars) else Modifier),
                    mainViewModel
                )
            }
        }
    }
}

/** The bottom bar; collects the Detections badge only while the bar is shown. */
@Composable
private fun MainTabsBottomBar(
    selected: MainTab,
    viewModel: MainViewModel?,
    onSelect: (MainTab) -> Unit
) {
    val badgeCount = if (viewModel != null) {
        val count by viewModel.detectionsBadgeCount.collectAsStateWithLifecycle()
        count
    } else {
        0
    }
    FlockBottomBar(
        selected = selected,
        onSelect = onSelect,
        detectionsBadgeCount = badgeCount
    )
}

/**
 * The live drone banner while a drone's Remote ID is being received and the user has not hidden
 * it for the drones in range. Hidden again by itself when no drone is received; a drone that
 * appears after the banner was hidden shows it again.
 *
 * Always in composition (also while [hidden], on the Drones map), so that the drones the user
 * hid the banner for are remembered across that screen.
 *
 * @param hidden the current screen shows the drones itself: no banner
 * @return true while the banner is shown (it then occupies the status bar area)
 */
@Composable
private fun LiveDroneBannerHost(hidden: Boolean, onOpen: (() -> Unit)?): Boolean {
    val viewModel: LiveDroneMapViewModel = hiltViewModel()
    val drones by viewModel.drones.collectAsStateWithLifecycle()
    var dismissedIds by rememberSaveable { mutableStateOf(listOf<String>()) }
    val receiving = LiveDroneBanners.receiving(drones)
    if (receiving.isEmpty() && dismissedIds.isNotEmpty()) {
        // Out of range: the next drone, or this one coming back, is announced again
        LaunchedEffect(Unit) { dismissedIds = emptyList() }
    }
    val text = LiveDroneBanners.textFor(drones)
    if (hidden || text == null || !LiveDroneBanners.shouldShow(drones, dismissedIds)) return false
    LiveDroneBanner(
        text = text,
        onOpen = onOpen,
        onDismiss = { dismissedIds = receiving.map { it.detectionId } }
    )
    return true
}
