package com.flockyou.baselineprofile

import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import com.flockyou.baselineprofile.BenchmarkTargets.prepareApp
import com.flockyou.baselineprofile.BenchmarkTargets.waitForBottomBar
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Cold start of the sideload benchmarkRelease build, without precompilation versus with the
 * Baseline Profile required. The gap between the two shows what the profile is worth; the
 * profile run fails if no profile is installed (generate one first: make baseline-profile).
 *
 * Run (device needed; numbers are only meaningful on a physical device):
 *   make benchmark
 */
@LargeTest
@RunWith(AndroidJUnit4::class)
class StartupBenchmark {

    @get:Rule
    val rule = MacrobenchmarkRule()

    @Test
    fun startupCompilationNone() = startup(CompilationMode.None())

    @Test
    fun startupCompilationBaselineProfile() =
        startup(CompilationMode.Partial(BaselineProfileMode.Require))

    private fun startup(compilationMode: CompilationMode) = rule.measureRepeated(
        packageName = BenchmarkTargets.packageName,
        metrics = listOf(StartupTimingMetric()),
        compilationMode = compilationMode,
        startupMode = StartupMode.COLD,
        iterations = 10,
        setupBlock = {
            prepareApp()
            pressHome()
        }
    ) {
        startActivityAndWait()
        waitForBottomBar()
    }
}
