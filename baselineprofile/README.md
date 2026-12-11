# :baselineprofile - Baseline Profile and Macrobenchmarks

A `com.android.test` module that instruments the installed app from its own process
(`android.experimental.self-instrumenting`). It generates the app's Baseline Profile and measures cold start and
frame timing. It is never part of the APK, and nothing in it runs during a normal build or in CI: every task here
needs a connected device or emulator.

## What it contains

All classes are in `src/main/java/com/flockyou/baselineprofile/`.

| Class | Rule | What it does |
|---|---|---|
| `BaselineProfileGenerator` | `BaselineProfileRule` (`includeInStartupProfile = true`) | One critical user journey: cold start to Home, the Detections tab with two flings down and up, opening the first detection's detail and back, the Nearby tab, the Map tab with one pan round |
| `StartupBenchmark` | `MacrobenchmarkRule`, `StartupTimingMetric` | Cold start to the bottom bar, 10 iterations, `CompilationMode.None()` and `CompilationMode.Partial(BaselineProfileMode.Require)` |
| `DetectionsScrollBenchmark` | `MacrobenchmarkRule`, `FrameTimingMetric` | Warm start, then fling the Detections list down and up 3 times, 5 iterations, both compilation modes |
| `MapPanBenchmark` | `MacrobenchmarkRule`, `FrameTimingMetric` | Warm start, then drag the Map tab's map left, up, right and down twice, 5 iterations, both compilation modes |
| `BenchmarkTargets` | (helper) | Target package, app preparation, test tags and navigation helpers shared by all of the above |

The `...BaselineProfile` variants use `BaselineProfileMode.Require`, so they fail if no profile is installed:
generate one first. The gap between the `None` and the `BaselineProfile` runs shows what the profile is worth.

**Target**: under 5% janky frames (`frameOverrunMs > 0`) for the Detections scroll and the Map pan, on a physical
mid-range device. Emulator frame timings are not representative; use them only to check that the tests run.

## Only the sideload flavor

The module has no flavors and always targets the app's sideload flavor (`missingDimensionStrategy("installMode",
"sideload")` in `build.gradle.kts`). The system and oem flavors need a privileged install (`/system/priv-app`,
platform key, privapp allowlist) that the test runner cannot do on a stock device. The generated profile still
applies to all three flavors (see "Where the profile goes").

The tested build types are the ones the `androidx.baselineprofile` plugin creates in `:app`: `nonMinifiedRelease`
(profile generation) and `benchmarkRelease` (benchmarks). Release has no application id suffix, so the package is
`com.flockyou` (or `OEM_PACKAGE_NAME` if set); Gradle passes the real id to the tests as the `targetAppId`
instrumentation argument and `BenchmarkTargets` falls back to `com.flockyou`. Release builds are unsigned unless the
`FLOCKYOU_RELEASE_*` signing variables are set, so these two build types fall back to the debug key (they are
local-only and never distributed).

## Device requirements

- A connected device or emulator, **API 28 or higher** (Macrobenchmark and `BaselineProfileRule` need it; the
  module's `minSdk` is 28). `useConnectedDevices = true`: no Gradle managed device is configured.
- Profile generation is simplest on a rooted device or an emulator image without Play services.
- For frame timing results, a physical device, screen on and unlocked, animations at their normal scale.
- The Map pan draws whatever tiles osmdroid has in its on-disk cache; the benchmark itself makes no network calls.
  For stable numbers use a device with a warm tile cache, or run offline (then it measures marker drawing over
  blank tiles).
- No app lock (the lock screen would cover the bottom bar and `waitForBottomBar()` fails).

## What the setup does on the device

`BenchmarkTargets.prepareApp()` runs before every journey and iteration. It is idempotent and uses only
`adb shell`-level commands through UiAutomator:

1. `pm grant <package> <permission>` for the runtime permissions that keep `MainActivity`'s onboarding closed:
   `ACCESS_FINE_LOCATION`, `ACCESS_COARSE_LOCATION`, `READ_PHONE_STATE`; `BLUETOOTH_SCAN`, `BLUETOOTH_CONNECT` on
   Android 12+; `NEARBY_WIFI_DEVICES`, `POST_NOTIFICATIONS` on Android 13+. A permission the app does not declare
   fails harmlessly.
2. `cmd deviceidle whitelist +<package>`, so the battery-optimisation step is skipped and Doze does not interfere.
3. `am start -W -n <package>/com.flockyou.benchmark.BenchmarkSeedActivity`, which seeds the database (below).
   `-W` returns only after the activity has finished, so the data is committed before measuring.

UI nodes are found by Compose test tags, which `MainActivity` exposes as resource ids
(`testTagsAsResourceId = true` on the root). The module cannot depend on `:app`, so `BenchmarkTargets` copies the
strings of `app/src/main/java/com/flockyou/ui/components/UiTestTags.kt` (`fy_bottom_bar`, `fy_tab_home`,
`fy_tab_detections`, `fy_tab_nearby`, `fy_tab_map`, `fy_home`, `fy_detections_list`, `fy_map_view`, the row prefix
`fy_detection_row`). Keep the two in sync; renaming a tag in the app breaks the benchmarks.

## The benchmark-only seed activity

A fresh install has no detections, so the scroll and map benchmarks would measure an empty list and an empty map.
`app/src/benchmark/java/com/flockyou/benchmark/BenchmarkSeedActivity.kt` (with `BenchmarkSeedData.kt`) fixes that:

- It inserts **300 synthetic detections** through `DetectionRepository`, into the normal SQLCipher-encrypted
  database: mixed protocols and threat levels, spread over about +/- 3 km around a fixed point so the map shows a few
  hundred markers. Every row is clearly synthetic: id prefix `benchmark-seed-`, device names starting with
  "Benchmark", locally administered MAC addresses (`02:...`), and `[TEST_MODE]` at the start of `matchedPatterns`,
  the marker the app uses to recognise test data.
- It marks the first-run "Getting started" dialog as shown and the battery-optimisation step as skipped
  (`flockyou_prefs`).
- It is idempotent: when the first and last seed rows already exist, nothing is inserted; the rows have fixed ids
  and the DAO replaces on conflict, so a partial earlier run is completed.
- It has `Theme.NoDisplay`, no intent filters and `android:permission="android.permission.DUMP"`, which only the
  adb shell and the system hold. It is exported only so `adb shell am start -n` can reach it on a non-rooted
  device.
- It exists **only in the `nonMinifiedRelease` and `benchmarkRelease` build types**: `app/build.gradle.kts`
  ("Benchmark-only sources") adds `src/benchmark/java` and `src/benchmark/AndroidManifest.xml` to those two source
  sets in `androidComponents.finalizeDsl`. Debug, release and every shipped flavor variant never contain it.

No network access and no telemetry: the seed data is generated on the device.

## Commands

```bash
# Generate the Baseline Profile (device needed)
./gradlew :app:generateBaselineProfile
# or: make baseline-profile

# Run the Macrobenchmarks only, not the generator (device needed)
./gradlew :baselineprofile:connectedBenchmarkReleaseAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.androidx.benchmark.enabledRules=Macrobenchmark
# or: make benchmark

# One benchmark class
./gradlew :baselineprofile:connectedBenchmarkReleaseAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.androidx.benchmark.enabledRules=Macrobenchmark \
  -Pandroid.testInstrumentationRunnerArguments.class=com.flockyou.baselineprofile.DetectionsScrollBenchmark

# Compose compiler stability reports (no device needed; related, but run on :app)
./gradlew :app:compileSideloadReleaseKotlin -PcomposeCompilerReports=true
# or: make compose-reports  -> app/build/compose_compiler/
```

Benchmark results (JSON and traces) land in
`baselineprofile/build/outputs/connected_android_test_additional_output/`.

## Where the profile goes

`:app` applies the `androidx.baselineprofile` plugin as the consumer with:

- `mergeIntoMain = true`: one profile in `app/src/main/generated/baselineProfiles/`, used by **all three flavors**
  (sideload, system, oem), although only sideload is measured.
- `saveInProjectDir = true`: the file is written into the source tree. Review it and commit it.
- `automaticGenerationDuringBuild = false`: `assemble` and CI never try to generate it, so they need no device.
  Until a profile has been generated and committed, builds ship without one.

`androidx.profileinstaller` (an `:app` dependency) installs the bundled profile on sideload installs; Play would
otherwise do it.
