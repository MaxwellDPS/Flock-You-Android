package com.flockyou.baselineprofile

import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.uiautomator.UiObject2
import com.flockyou.baselineprofile.BenchmarkTargets.flingDownAndUp
import com.flockyou.baselineprofile.BenchmarkTargets.openDetectionsList
import com.flockyou.baselineprofile.BenchmarkTargets.prepareApp
import com.flockyou.baselineprofile.BenchmarkTargets.waitForBottomBar
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Frame timing while flinging the Detections list (seeded with ~300 synthetic detections by
 * BenchmarkSeedActivity) down and up several times.
 *
 * Target: under 5% janky frames (frameOverrunMs > 0) on a physical mid-range device. Emulator
 * results are not representative. Run with: make benchmark
 */
@LargeTest
@RunWith(AndroidJUnit4::class)
class DetectionsScrollBenchmark {

    @get:Rule
    val rule = MacrobenchmarkRule()

    @Test
    fun scrollCompilationNone() = scroll(CompilationMode.None())

    @Test
    fun scrollCompilationBaselineProfile() =
        scroll(CompilationMode.Partial(BaselineProfileMode.Require))

    private fun scroll(compilationMode: CompilationMode) {
        var list: UiObject2? = null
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
                list = openDetectionsList()
            }
        ) {
            flingDownAndUp(checkNotNull(list), times = 3)
        }
    }
}
