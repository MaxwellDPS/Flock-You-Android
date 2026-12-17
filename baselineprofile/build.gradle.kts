/*
 * Baseline Profile generator and Macrobenchmarks for :app.
 *
 * Only the sideload flavor is benchmarked (missingDimensionStrategy below). The system and oem
 * flavors need a privileged install (/system/priv-app, platform key, privapp allowlist) and
 * cannot be installed on a stock device by the test runner. The generated profile is merged into
 * app/src/main/generated/baselineProfiles and therefore applies to all three flavors.
 *
 * Everything here needs a physical device or emulator, API 28+:
 *   ./gradlew :app:generateBaselineProfile                       (make baseline-profile)
 *   ./gradlew :baselineprofile:connectedBenchmarkReleaseAndroidTest \
 *       -Pandroid.testInstrumentationRunnerArguments.androidx.benchmark.enabledRules=Macrobenchmark
 *                                                                 (make benchmark)
 * Frame timing results (target: under 5% janky frames for the Detections scroll and Map pan)
 * are only meaningful on a physical device; emulator numbers are not representative.
 *
 * No network access: the tests drive the installed app through UiAutomator and adb shell only.
 */
plugins {
    id("com.android.test")
    id("org.jetbrains.kotlin.android")
    id("androidx.baselineprofile")
}

android {
    namespace = "com.flockyou.baselineprofile"
    compileSdk = 34

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    defaultConfig {
        // Macrobenchmark / BaselineProfileRule need API 28+
        minSdk = 28
        targetSdk = 34
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // :app has the flavor dimension 'installMode'; this module has no flavors and always
        // targets the sideload one (see the KDoc at the top of this file).
        missingDimensionStrategy("installMode", "sideload")
    }

    targetProjectPath = ":app"

    // The test APK instruments the target app from its own process.
    experimentalProperties["android.experimental.self-instrumenting"] = true
}

baselineProfile {
    // Use the connected device / emulator (no Gradle managed device: CI has no emulator job).
    useConnectedDevices = true
}

dependencies {
    implementation("androidx.test.ext:junit:1.1.5")
    // androidx.test.filters.LargeTest, used directly by the tests here
    implementation("androidx.test:runner:1.5.2")
    implementation("androidx.test.uiautomator:uiautomator:2.3.0")
    implementation("androidx.benchmark:benchmark-macro-junit4:1.3.3")
}

androidComponents {
    // Pass the real applicationId of the tested APK (benchmarkRelease / nonMinifiedRelease of
    // the sideload flavor: "com.flockyou", release has no suffix) to the tests as "targetAppId".
    // BenchmarkTargets falls back to "com.flockyou" when it is missing.
    onVariants { v ->
        val artifactsLoader = v.artifacts.getBuiltArtifactsLoader()
        v.instrumentationRunnerArguments.put(
            "targetAppId",
            v.testedApks.map { artifactsLoader.load(it)?.applicationId ?: "com.flockyou" }
        )
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}
