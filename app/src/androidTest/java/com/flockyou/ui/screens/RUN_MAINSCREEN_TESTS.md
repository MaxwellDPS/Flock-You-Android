# Running the main navigation and core screen tests

## Compile only (no device)

```bash
./gradlew compileSideloadDebugAndroidTestKotlin
# or build the test APK
./gradlew assembleSideloadDebugAndroidTest
```

## Prerequisites for running

- A device or emulator on API 26+ with animations off:
  ```bash
  adb shell settings put global window_animation_scale 0
  adb shell settings put global transition_animation_scale 0
  adb shell settings put global animator_duration_scale 0
  ```
- The stateless tests (`MainScreenE2ETest`, `DetectionsScreenTest`, `DetectionDetailScreenTest`,
  `NearbyDeviceRowTest`, `MapSheetTest`) need nothing else.
- The app-level tests (`MainScreenTest`, `NearbyDevicesScreenTest`, `MapScreenTest`) need the main shell:
  grant the onboarding permissions and leave app lock off. Otherwise they are reported as skipped. The debug
  app under test is `com.flockyou.debug`:
  ```bash
  adb shell pm grant com.flockyou.debug android.permission.ACCESS_FINE_LOCATION
  adb shell pm grant com.flockyou.debug android.permission.ACCESS_COARSE_LOCATION
  # Android 12+
  adb shell pm grant com.flockyou.debug android.permission.BLUETOOTH_SCAN
  adb shell pm grant com.flockyou.debug android.permission.BLUETOOTH_CONNECT
  ```

## Run

Gradle's `--tests` filter does not apply to `connected*AndroidTest` tasks; the commands use instrumentation
runner arguments.

```bash
# These classes
./gradlew connectedSideloadDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.flockyou.ui.MainScreenE2ETest,com.flockyou.ui.screens.MainScreenTest,com.flockyou.ui.screens.DetectionsScreenTest,com.flockyou.ui.screens.DetectionDetailScreenTest,com.flockyou.ui.screens.NearbyDevicesScreenTest,com.flockyou.ui.screens.NearbyDeviceRowTest,com.flockyou.ui.screens.MapScreenTest,com.flockyou.ui.screens.MapSheetTest

# Every UI test of the app (also the settings, sensor and rules screen tests)
./gradlew connectedSideloadDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.package=com.flockyou.ui

# One class
./gradlew connectedSideloadDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.flockyou.ui.screens.DetectionDetailScreenTest

# One test
./gradlew connectedSideloadDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.flockyou.ui.screens.DetectionsScreenTest#advancedMode_firstTapOpensDetail

# Stateless classes only (fast, no permissions needed)
./gradlew connectedSideloadDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.flockyou.ui.MainScreenE2ETest,com.flockyou.ui.screens.DetectionsScreenTest,com.flockyou.ui.screens.DetectionDetailScreenTest,com.flockyou.ui.screens.NearbyDeviceRowTest,com.flockyou.ui.screens.MapSheetTest
```

Other flavors: replace `Sideload` with `System` or `Oem`.

### Map disabled

`bottomBar_mapAbsentWhenMapDisabled` (and the MainScreenTest twin) only run in a build with the Map
compiled out; the Map-specific tests are skipped there:

```bash
./gradlew connectedOemDebugAndroidTest -POEM_FEATURE_MAP_ENABLED=false \
  -Pandroid.testInstrumentationRunnerArguments.class=com.flockyou.ui.MainScreenE2ETest
```

## Results

- HTML report: `app/build/reports/androidTests/connected/index.html`
- XML: `app/build/outputs/androidTest-results/connected/`

## Troubleshooting

- **App-level tests all skipped**: the onboarding, the battery-optimisation step or the lock screen is
  showing. Grant permissions (or run the app once and finish onboarding), then rerun.
- **Flaky waits**: disable animations (above). App-level tests wait up to 5 s for data to reach the UI.
- **State leaking between tests**: each app-level test clears app data and resets Advanced mode to off
  in `@Before` / `@After`.
