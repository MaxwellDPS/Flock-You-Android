package com.flockyou.benchmark

import android.content.Context
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import com.flockyou.data.repository.DetectionRepository
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import javax.inject.Inject

/**
 * BENCHMARK-ONLY activity that seeds the detection database for the Macrobenchmarks.
 *
 * A fresh install has no detections, so the Detections scroll and Map pan benchmarks would
 * measure an empty list and an empty map. This activity inserts [BenchmarkSeedData.COUNT]
 * synthetic detections (mixed protocols and threat levels, spread over a few km around a fixed
 * point, every row marked "[TEST_MODE]" in matchedPatterns) through [DetectionRepository], i.e.
 * into the normal SQLCipher-encrypted database. No network access, no telemetry.
 *
 * It also marks the first-run "Getting started" dialog as shown and the battery-optimization
 * step as skipped, so the benchmarks land directly on the app content. (The benchmark setup
 * additionally whitelists the package from Doze and grants the runtime permissions, which keeps
 * MainActivity's permission onboarding closed.)
 *
 * Idempotent: if the first seed row already exists nothing is inserted. The rows use fixed ids
 * and the DAO replaces on conflict, so a partial earlier run is simply completed.
 *
 * Exists only in the nonMinifiedRelease / benchmarkRelease build types (app/src/benchmark,
 * wired in app/build.gradle.kts). Started by the :baselineprofile module via:
 *   adb shell am start -W -n com.flockyou/com.flockyou.benchmark.BenchmarkSeedActivity
 *
 * Theme.NoDisplay requires finish() before onResume, so the insert runs blocking in onCreate;
 * `am start -W` therefore returns only after the data is committed. ~300 rows take well under
 * a second (most of it is opening the encrypted database).
 */
@AndroidEntryPoint
class BenchmarkSeedActivity : ComponentActivity() {

    @Inject
    lateinit var detectionRepository: DetectionRepository

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            skipFirstRunPrompts()
            val inserted = runBlocking(Dispatchers.IO) { seedIfNeeded() }
            Log.i(TAG, if (inserted > 0) "Seeded $inserted benchmark detections" else "Benchmark detections already present")
        } catch (e: Exception) {
            Log.e(TAG, "Seeding benchmark detections failed", e)
        } finally {
            finish()
        }
    }

    private suspend fun seedIfNeeded(): Int {
        if (detectionRepository.getDetectionById(BenchmarkSeedData.idFor(0)) != null &&
            detectionRepository.getDetectionById(BenchmarkSeedData.idFor(BenchmarkSeedData.COUNT - 1)) != null
        ) {
            return 0
        }
        val rows = BenchmarkSeedData.build(System.currentTimeMillis())
        detectionRepository.insertDetections(rows)
        return rows.size
    }

    /** Same keys as MainActivity (flockyou_prefs): getting-started dialog, battery step. */
    private fun skipFirstRunPrompts() {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putBoolean(PREF_GETTING_STARTED_SHOWN, true)
            .putBoolean(PREF_BATTERY_OPTIMIZATION_SKIPPED, true)
            .commit() // synchronous: the benchmark kills the process right after seeding
    }

    private companion object {
        const val TAG = "BenchmarkSeed"
        const val PREFS_NAME = "flockyou_prefs"
        const val PREF_GETTING_STARTED_SHOWN = "getting_started_shown"
        const val PREF_BATTERY_OPTIMIZATION_SKIPPED = "battery_optimization_skipped"
    }
}
