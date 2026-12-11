package com.flockyou.baselineprofile

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import com.flockyou.baselineprofile.BenchmarkTargets.TAG_HOME
import com.flockyou.baselineprofile.BenchmarkTargets.TAG_TAB_HOME
import com.flockyou.baselineprofile.BenchmarkTargets.TAG_TAB_NEARBY
import com.flockyou.baselineprofile.BenchmarkTargets.flingDownAndUp
import com.flockyou.baselineprofile.BenchmarkTargets.openDetectionsList
import com.flockyou.baselineprofile.BenchmarkTargets.openFirstDetectionAndBack
import com.flockyou.baselineprofile.BenchmarkTargets.openMap
import com.flockyou.baselineprofile.BenchmarkTargets.panMap
import com.flockyou.baselineprofile.BenchmarkTargets.prepareApp
import com.flockyou.baselineprofile.BenchmarkTargets.res
import com.flockyou.baselineprofile.BenchmarkTargets.waitForBottomBar
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Generates the Baseline Profile for :app (sideload flavor, nonMinifiedRelease).
 *
 * Run with a connected device or emulator (API 28+; a rooted device or an emulator without
 * Play services is simplest):
 *   ./gradlew :app:generateBaselineProfile        (make baseline-profile)
 * The plugin copies the result to app/src/main/generated/baselineProfiles (mergeIntoMain), so
 * the one profile ships with all three flavors. Review and commit it.
 *
 * Critical user journey covered: cold start to Home, the Detections tab with a list fling,
 * opening the first detection's detail and back, the Nearby tab, and the Map tab with a pan.
 */
@LargeTest
@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {

    @get:Rule
    val rule = BaselineProfileRule()

    @Test
    fun generate() = rule.collect(
        packageName = BenchmarkTargets.packageName,
        includeInStartupProfile = true
    ) {
        prepareApp()
        pressHome()
        startActivityAndWait()
        waitForBottomBar()

        // Home
        openTabIfPresent(TAG_TAB_HOME)
        device.wait(Until.hasObject(res(TAG_HOME)), BenchmarkTargets.UI_TIMEOUT_MS)

        // Detections: scroll, open a detail, back
        val list = openDetectionsList()
        flingDownAndUp(list, times = 2)
        openFirstDetectionAndBack()

        // Nearby
        openTabIfPresent(TAG_TAB_NEARBY)
        device.waitForIdle()

        // Map (absent when the map feature is compiled out; sideload always has it)
        val map = openMap()
        panMap(map, rounds = 1)
    }

    private fun androidx.benchmark.macro.MacrobenchmarkScope.openTabIfPresent(tag: String) {
        device.wait(Until.findObject(res(tag)), BenchmarkTargets.UI_TIMEOUT_MS)?.click()
        device.waitForIdle()
    }
}
