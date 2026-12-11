package com.flockyou.baselineprofile

import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.uiautomator.UiObject2
import com.flockyou.baselineprofile.BenchmarkTargets.openMap
import com.flockyou.baselineprofile.BenchmarkTargets.panMap
import com.flockyou.baselineprofile.BenchmarkTargets.prepareApp
import com.flockyou.baselineprofile.BenchmarkTargets.waitForBottomBar
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Frame timing while dragging the Map tab's map view in several directions, with a few hundred
 * seeded markers around a fixed point (BenchmarkSeedActivity).
 *
 * Map tiles: osmdroid loads tiles from its configured tile source / on-disk cache; the
 * benchmark itself makes no network calls. For stable numbers run on a device whose tile cache
 * is warm (or offline: the pan then measures marker drawing over blank tiles).
 *
 * Target: under 5% janky frames on a physical device; emulator results are not representative.
 * Run with: make benchmark
 */
@LargeTest
@RunWith(AndroidJUnit4::class)
class MapPanBenchmark {

    @get:Rule
    val rule = MacrobenchmarkRule()

    @Test
    fun panCompilationNone() = pan(CompilationMode.None())

    @Test
    fun panCompilationBaselineProfile() =
        pan(CompilationMode.Partial(BaselineProfileMode.Require))

    private fun pan(compilationMode: CompilationMode) {
        var map: UiObject2? = null
        rule.measureRepeated(
            packageName = BenchmarkTargets.packageName,
            metrics = listOf(FrameTimingMetric()),
            compilationMode = compilationMode,
            startupMode = StartupMode.WARM,
            iterations = 5,
            setupBlock = {
                prepareApp()
                pressHome()
                startActivityAndWait()
                waitForBottomBar()
                map = openMap()
            }
        ) {
            panMap(checkNotNull(map), rounds = 2)
        }
    }
}
