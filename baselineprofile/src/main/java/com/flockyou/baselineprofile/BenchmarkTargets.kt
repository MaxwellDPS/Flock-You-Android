package com.flockyou.baselineprofile

import android.os.Build
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import java.util.regex.Pattern

/**
 * Shared target, setup and navigation helpers for the Baseline Profile generator and the
 * Macrobenchmarks.
 *
 * Target: the sideload flavor's nonMinifiedRelease / benchmarkRelease build. Release has no
 * applicationIdSuffix, so the package is "com.flockyou"; the real id is passed in by Gradle as
 * the "targetAppId" instrumentation argument (baselineprofile/build.gradle.kts). system / oem
 * builds need a privileged install and are not benchmarked.
 *
 * UI nodes are found by Compose test tags, exposed as resource ids by
 * `testTagsAsResourceId = true` at the app root. This module cannot depend on :app, so the tag
 * strings are copied here; keep them in sync with the app's UiTestTags.
 */
internal object BenchmarkTargets {

    private const val DEFAULT_PACKAGE = "com.flockyou"

    /** applicationId of the tested APK. */
    val packageName: String by lazy {
        InstrumentationRegistry.getArguments().getString("targetAppId")?.takeIf { it.isNotBlank() }
            ?: DEFAULT_PACKAGE
    }

    /** Benchmark-only seed activity (app/src/benchmark, nonMinifiedRelease / benchmarkRelease). */
    private const val SEED_ACTIVITY = "com.flockyou.benchmark.BenchmarkSeedActivity"

    // Compose test tags (copied from the app's UiTestTags)
    const val TAG_BOTTOM_BAR = "fy_bottom_bar"
    const val TAG_TAB_HOME = "fy_tab_home"
    const val TAG_TAB_DETECTIONS = "fy_tab_detections"
    const val TAG_TAB_NEARBY = "fy_tab_nearby"
    const val TAG_TAB_MAP = "fy_tab_map"
    const val TAG_HOME = "fy_home"
    const val TAG_DETECTIONS_LIST = "fy_detections_list"
    const val TAG_MAP_VIEW = "fy_map_view"
    /** Prefix of each detection row's tag (row tags are prefix + detection id). */
    const val TAG_DETECTION_ROW_PREFIX = "fy_detection_row"

    const val UI_TIMEOUT_MS = 10_000L

    /** Runtime permissions that keep MainActivity's onboarding gate closed (plus the optional ones it asks for). */
    private fun runtimePermissions(): List<String> = buildList {
        add("android.permission.ACCESS_FINE_LOCATION")
        add("android.permission.ACCESS_COARSE_LOCATION")
        add("android.permission.READ_PHONE_STATE")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            add("android.permission.BLUETOOTH_SCAN")
            add("android.permission.BLUETOOTH_CONNECT")
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            add("android.permission.NEARBY_WIFI_DEVICES")
            add("android.permission.POST_NOTIFICATIONS")
        }
    }

    /**
     * Prepares the installed app for measuring:
     *  - grants the runtime permissions (MainActivity skips the onboarding when location, and
     *    Bluetooth on Android 12+, are granted: hasEssentialPermissionsGranted),
     *  - whitelists the package from Doze so the battery-optimization step is skipped,
     *  - starts the benchmark seed activity, which inserts ~300 synthetic [TEST_MODE]
     *    detections once and marks the first-run dialogs as seen. `am start -W` returns after
     *    the activity finished, i.e. after the data is committed.
     * Idempotent; safe to call before every iteration.
     */
    fun MacrobenchmarkScope.prepareApp() {
        val pkg = packageName
        runtimePermissions().forEach { permission ->
            // Fails harmlessly for a permission the app does not declare
            device.executeShellCommand("pm grant $pkg $permission")
        }
        device.executeShellCommand("cmd deviceidle whitelist +$pkg")
        device.executeShellCommand("am start -W -n $pkg/$SEED_ACTIVITY")
    }

    fun res(tag: String): BySelector = By.res(tag)

    private fun resPrefix(prefix: String): BySelector = By.res(Pattern.compile(Pattern.quote(prefix) + ".*"))

    /** Waits for the app scaffold (bottom bar) after a start. */
    fun MacrobenchmarkScope.waitForBottomBar() {
        check(device.wait(Until.hasObject(res(TAG_BOTTOM_BAR)), UI_TIMEOUT_MS)) {
            "Bottom bar ($TAG_BOTTOM_BAR) not shown: onboarding, app lock or a dialog may be in the way"
        }
    }

    /** Taps a bottom-bar tab and waits until [contentTag] is on screen. */
    fun MacrobenchmarkScope.openTab(tabTag: String, contentTag: String): UiObject2 {
        val tab = device.wait(Until.findObject(res(tabTag)), UI_TIMEOUT_MS)
            ?: error("Tab $tabTag not found")
        tab.click()
        return device.wait(Until.findObject(res(contentTag)), UI_TIMEOUT_MS)
            ?: error("Content $contentTag not shown after tapping $tabTag")
    }

    fun MacrobenchmarkScope.openDetectionsList(): UiObject2 {
        val list = openTab(TAG_TAB_DETECTIONS, TAG_DETECTIONS_LIST)
        device.wait(Until.hasObject(resPrefix(TAG_DETECTION_ROW_PREFIX)), UI_TIMEOUT_MS)
        // Keep the gesture away from the system navigation area
        list.setGestureMargin(device.displayWidth / 5)
        return list
    }

    /** Flings the list down and back up [times] times, waiting for idle after each fling. */
    fun MacrobenchmarkScope.flingDownAndUp(list: UiObject2, times: Int) {
        repeat(times) {
            list.fling(Direction.DOWN)
            device.waitForIdle()
            list.fling(Direction.UP)
            device.waitForIdle()
        }
    }

    /** Opens the first detection's detail and returns to the list. */
    fun MacrobenchmarkScope.openFirstDetectionAndBack() {
        val row = device.wait(Until.findObject(resPrefix(TAG_DETECTION_ROW_PREFIX)), UI_TIMEOUT_MS)
            ?: return
        row.click()
        device.waitForIdle()
        device.pressBack()
        device.wait(Until.hasObject(res(TAG_DETECTIONS_LIST)), UI_TIMEOUT_MS)
    }

    fun MacrobenchmarkScope.openMap(): UiObject2 {
        val map = openTab(TAG_TAB_MAP, TAG_MAP_VIEW)
        map.setGestureMargin(device.displayWidth / 5)
        return map
    }

    /** Drags the map in several directions (a swipe on the content pans the map). */
    fun MacrobenchmarkScope.panMap(map: UiObject2, rounds: Int) {
        // Swiping LEFT moves the content left, i.e. pans the map east, and so on.
        val directions = listOf(Direction.LEFT, Direction.UP, Direction.RIGHT, Direction.DOWN)
        repeat(rounds) {
            directions.forEach { direction ->
                map.swipe(direction, 0.6f, SWIPE_SPEED_PX_PER_S)
                device.waitForIdle()
            }
        }
    }

    // Slow enough that osmdroid treats it as a drag (pan) rather than a fling.
    private const val SWIPE_SPEED_PX_PER_S = 1_500
}
