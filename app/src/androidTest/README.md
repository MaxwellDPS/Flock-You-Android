# Flock You Android - Comprehensive E2E Test Suite

This directory contains comprehensive end-to-end (E2E) tests for the Flock You Android application, with a focus on OEM readiness, security features, privacy controls, and detection capabilities.

## Overview

The test suite validates all critical functionality required for production deployment and OEM partnerships:

- **OEM Readiness**: Build variants, branding, configuration, white-labeling
- **Security Features**: Nuke/wipe, duress PIN, failed auth, secure memory
- **Privacy Features**: Ephemeral mode, data retention, location controls
- **Detection System**: Storage, queries and enum coverage for WiFi, Cellular, BLE, Ultrasonic, Satellite and RF (GNSS is not covered here)
- **Data Management**: Encryption, export, repositories, integrity
- **UI Journeys**: Navigation, authentication, user flows
- **Service Lifecycle**: Background operation, receivers, workers

## Test Structure

```
androidTest/
├── java/com/flockyou/
│   ├── HiltTestRunner.kt                  # Instrumentation runner (HiltTestApplication)
│   ├── ai/LlmE2ETest.kt                   # LLM engines and analysis
│   ├── data/DataManagementE2ETest.kt      # Database, repositories
│   ├── data/repository/                   # Room on device: ProbeRunDaoTest, ProbeRunMigrationTest, TrackerAndWifiPlaceMigrationTest
│   ├── detection/DetectionSystemE2ETest.kt # All detection protocols & methods
│   ├── edge/ErrorHandlingE2ETest.kt       # Error handling and edge cases
│   ├── integration/
│   │   ├── DetectionFlowE2ETest.kt        # Detection flow end to end
│   │   └── SecurityFlowE2ETest.kt         # Security flow end to end
│   ├── nuke/NukeTriggersE2ETest.kt        # Nuke triggers
│   ├── oem/                               # OEM readiness, see oem/README.md
│   │   ├── OemBrandingE2ETest.kt
│   │   ├── OemBuildVariantsE2ETest.kt
│   │   ├── OemConfigurationE2ETest.kt
│   │   ├── OemFeatureTogglesE2ETest.kt
│   │   ├── OemReadinessE2ETest.kt
│   │   └── OemResourceIsolationE2ETest.kt
│   ├── privacy/PrivacyFeaturesE2ETest.kt  # Ephemeral mode, retention, consent
│   ├── security/
│   │   ├── AppLockE2ETest.kt
│   │   ├── FailedAuthE2ETest.kt
│   │   └── SecurityFeaturesE2ETest.kt     # Nuke, duress PIN, secure memory
│   ├── service/
│   │   ├── QuickWipeE2ETest.kt
│   │   └── ScanningServiceE2ETest.kt
│   ├── ui/                                # UI tests, see "UI and screen tests" below
│   │   ├── LockScreenE2ETest.kt
│   │   ├── MainScreenE2ETest.kt
│   │   ├── NavigationE2ETest.kt
│   │   ├── SettingsScreenE2ETest.kt
│   │   ├── StateUpdateIntegrationTest.kt  # see ui/STATE_UPDATE_TESTS_README.md
│   │   └── screens/                       # screen tests
│   ├── worker/
│   │   ├── DataRetentionWorkerE2ETest.kt
│   │   └── DeadManSwitchWorkerE2ETest.kt
│   └── utils/
│       ├── MockNukeRule.kt                # Rule that replaces the nuke with a mock
│       ├── TestDataFactory.kt             # Test data generation
│       └── TestHelpers.kt                 # Common test utilities (incl. Compose navigation helpers)
└── README.md (this file)
```

The instrumentation runner is `com.flockyou.HiltTestRunner` (set in `app/build.gradle.kts`).

## Running Tests

### Run All E2E Tests
```bash
./gradlew connectedAndroidTest
```

### Run Specific Test Suite
```bash
# OEM readiness tests
./gradlew connectedAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.flockyou.oem.OemReadinessE2ETest

# Security tests
./gradlew connectedAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.flockyou.security.SecurityFeaturesE2ETest

# Privacy tests
./gradlew connectedAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.flockyou.privacy.PrivacyFeaturesE2ETest

# Detection system tests
./gradlew connectedAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.flockyou.detection.DetectionSystemE2ETest

# Data management tests
./gradlew connectedAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.flockyou.data.DataManagementE2ETest
```

### Run Tests for Specific Build Flavor
```bash
# Test sideload build
./gradlew connectedSideloadDebugAndroidTest

# Test system build
./gradlew connectedSystemDebugAndroidTest

# Test OEM build
./gradlew connectedOemDebugAndroidTest
```

## UI and screen tests

The UI was reworked (`docs/ui-rework-plan.md`): bottom-bar tabs Home / Detections / Nearby / Map, a full-screen
detection detail, sensor screens on one template, and a Settings hub. The old `MainScreen` pager, History tab,
detail bottom sheet, tabbed Detection settings screen and heuristic rules tab are gone, and so are their tests.

### How a screen test is hosted

| Host | When | Rules |
|---|---|---|
| `createComposeRule()` | Stateless content composables fed fake state (no `hiltViewModel()` inside) | Compose rule only; wrap content in `FlockYouTheme` and `ProvideAdvancedMode(advancedMode = true/false)` |
| `createAndroidComposeRule<HiltTestActivity>()` | A screen that calls `hiltViewModel()`, rendered on its own | `HiltAndroidRule` at order 0, compose rule at order 1, `hiltRule.inject()` in `@Before`, then `composeTestRule.setContent { ... }` |
| `createAndroidComposeRule<MainActivity>()` | App-level tests that drive the real shell and navigation | `HiltAndroidRule` at order 0, compose rule at order 1; skipped by assumption when the onboarding or the lock screen is shown instead of the shell |

`HiltTestActivity` (`app/src/debug/java/com/flockyou/debug/HiltTestActivity.kt`) is an empty `@AndroidEntryPoint`
`ComponentActivity`, registered only in the debug manifest with `exported="false"` and no intent filters. The plain
`ComponentActivity` behind `createComposeRule()` is not a Hilt entry point, so a screen that calls `hiltViewModel()`
crashes there. The runner is `com.flockyou.HiltTestRunner` (set in `app/build.gradle.kts`).

```kotlin
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class MyScreenTest {
    @get:Rule(order = 0)
    var hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeTestRule = createAndroidComposeRule<HiltTestActivity>()

    @Before
    fun setup() = hiltRule.inject()

    @Test
    fun showsTitle() {
        composeTestRule.setContent { FlockYouTheme { MyScreen(onNavigateBack = {}) } }
        composeTestRule.onNodeWithText("My screen").assertIsDisplayed()
    }
}
```

Advanced mode is the single persisted switch: app-level and Hilt-hosted tests set it with
`DetectionSettingsRepository.setAdvancedMode(...)` and reset it in `@After`; stateless tests use
`ProvideAdvancedMode(advancedMode = ...)`. Bottom-bar tabs, the Home list, the Detections list and rows and the map
view carry the stable tags in `ui/components/UiTestTags.kt` (`TestHelpers.openMainTab(tag)`); the Macrobenchmarks
use the same tags, so do not rename them.

### UI test classes

| Class (file under `java/com/flockyou/`) | Host | Subject |
|---|---|---|
| `ui.MainScreenE2ETest` (`ui/MainScreenE2ETest.kt`) | `createComposeRule` | `FlockBottomBar` / `MainTab`: destinations, Map flag, test tags, selection, Detections badge |
| `ui.NavigationE2ETest` (`ui/NavigationE2ETest.kt`) | `MainActivity` | Bottom-bar tabs and the Settings hub rows, Back |
| `ui.SettingsScreenE2ETest` (`ui/SettingsScreenE2ETest.kt`) | `MainActivity` | Settings hub > Privacy and security: App lock, Data and retention, Emergency wipe |
| `ui.LockScreenE2ETest` (`ui/LockScreenE2ETest.kt`) | `createComposeRule` (+ Hilt) | Lock screen: PIN dots, pad, errors, lockout, biometrics |
| `ui.StateUpdateIntegrationTest` (`ui/StateUpdateIntegrationTest.kt`) | Hilt, no compose rule | `MainViewModel` state flows, IPC, detection and Flipper flows |
| `ui.screens.MainScreenTest` | `MainActivity` | App shell: tabs, Detections -> detail, filter sheet, search, Service health under Settings > System |
| `ui.screens.DetectionsScreenTest` | `createComposeRule` | `DetectionsList`: first tap opens the detail, stacks, advanced row fields, swipe actions as accessibility actions; the Linked patterns button |
| `ui.screens.DetectionDetailScreenTest` | `createComposeRule` | `DetectionDetailScreen`: Technical details in simple and advanced mode, menus, "It's fine" / "Concerning" bar |
| `ui.screens.NearbyDevicesScreenTest` (`NearbyDevicesScreenTest.kt`) | `MainActivity` | Nearby segments, Hold list, clear confirmation. The three tests of advanced GNSS / Audio / Sat segments are stale: those segments moved to the sensor screens |
| `ui.screens.NearbyDeviceRowTest` (`NearbyDevicesScreenTest.kt`) | `createComposeRule` | `NearbyDeviceRow` raw fields |
| `ui.screens.MapScreenTest` (`MapScreenTest.kt`) | `MainActivity` | Map chrome, filter sheet, empty states, Legend chip |
| `ui.screens.MapSheetTest` (`MapScreenTest.kt`) | `createComposeRule` (+ Hilt) | The one marker sheet with "Open details" |
| `ui.screens.AllDetectionsScreenTest` | `HiltTestActivity` | Detection rules: patterns, categories, custom rules, advanced Technical details (stored heuristic rules) |
| `ui.screens.DetectionSettingsScreenTest` | `HiltTestActivity` | Settings > Protection and a sensor page (patterns, thresholds) |
| `ui.screens.RfDetectionScreenTest` (`RfDetectionScreenTest.kt`) | `HiltTestActivity` | RF sensor screen, idle / empty states |
| `ui.screens.RfFlaggedSignalsTest` (`RfDetectionScreenTest.kt`) | `createComposeRule` | RF "Flagged signals" rows, banners, hero, `rfAnalysisLists` |
| `ui.screens.FlipperSettingsScreenTest` | `HiltTestActivity` | Flipper Zero settings |
| `ui.screens.AiSettingsScreenTest` | `MainActivity` | AI settings |
| `ui.screens.NotificationSettingsScreenTest` | `MainActivity` | Notification settings |
| `ui.screens.LinkedPatternsScreenTest` | `createComposeRule` | Linked patterns page: open, dismiss, restore, empty state |
| `ui.screens.PeriodSummaryScreenTest` | `createComposeRule` | Summary page: figures, AI overview only on request |
| `ui.screens.ActiveProbeRunNavigationTest` | `createComposeRule` | Active-probe run history and run detail navigation |

More detail: `ui/screens/MAINSCREEN_TEST_COVERAGE.md` (requirement-to-test map for the tabs, list, detail, Nearby and
Map), `ui/screens/RUN_MAINSCREEN_TESTS.md` (commands), `ui/screens/AllDetectionsScreenTest_README.md`,
`ui/STATE_UPDATE_TESTS_README.md`.

### Running UI tests

Gradle's `--tests` filter does not apply to `connected*AndroidTest` tasks; select classes with instrumentation
runner arguments. The debug app under test is `com.flockyou.debug`.

```bash
# Every UI test (package filter)
./gradlew connectedSideloadDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.package=com.flockyou.ui

# One class
./gradlew connectedSideloadDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.flockyou.ui.screens.AllDetectionsScreenTest

# One test
./gradlew connectedSideloadDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.flockyou.ui.screens.DetectionsScreenTest#advancedMode_firstTapOpensDetail
```

App-level (`MainActivity`) tests need the main shell: grant the onboarding permissions (for example
`adb shell pm grant com.flockyou.debug android.permission.ACCESS_FINE_LOCATION`, plus Bluetooth on Android 12+) and
leave app lock off; otherwise they are reported as skipped. Turn animations off for stable waits.

## Test Coverage

The sections below cover five of the suites (`OemReadinessE2ETest`, `SecurityFeaturesE2ETest`, `PrivacyFeaturesE2ETest`, `DetectionSystemE2ETest`, `DataManagementE2ETest`). The other test classes listed under Test Structure are not described here.

### 1. OEM Readiness Tests (OemReadinessE2ETest)

**Build Variant Configuration**
- ✓ Build flavors are correctly configured (sideload, system, OEM)
- ✓ BuildConfig flags are consistent with build mode
- ✓ OEM builds have enhanced capabilities

**Branding Customization**
- ✓ All app name variants exist (standard, system, OEM)
- ✓ Build mode description strings are defined
- ✓ Theme colors and resources are configurable
- ✓ Package name is `com.flockyou`, or the configured `OEM_PACKAGE_NAME` in an OEM build

**Configuration Externalization**
- ✗ Location storage default per build: the test still expects OFF in system / OEM builds, but the default is ON in every build (`PrivacySettings.kt`)
- ✓ Retention periods are flexible
- ✓ Notification settings are customizable
- ✓ All strings are externalizable

**White-Label Completeness**
- No hardcoded API keys (documents the requirement; the assertion cannot fail)
- ✓ Manifest uses placeholders
- ✓ Icon resources are customizable
- ✓ No shared external storage

**Multi-Tenant Support**
- ✓ Database encryption ensures data isolation
- ✓ Settings use DataStore (app-private)
- ✓ All data stored in app-private directories

**Deployment Flexibility**
- ✓ Supports Android API 26-34
- ✗ Direct boot aware receiver: the main receivers are deliberately not direct boot aware, and the OEM `DirectBootReceiver` is disabled by default (`OEM_FEATURE_DIRECT_BOOT_SCAN_ENABLED`)
- ✓ Proper permission declarations

### 2. Security Features Tests (SecurityFeaturesE2ETest)

**Nuke Manager**
- ✓ Defaults to disabled
- ✓ Executes database wipe
- ✓ Performs secure multi-pass wipe
- ✓ Wipes all data types (database, settings, cache)
- ✓ Supports multiple trigger sources

**Duress PIN**
- ✓ Not set by default
- ✓ Can be set and verified
- ✓ Cannot be same as normal PIN
- ✓ Returns correct authentication result
- ✓ Can be removed
- ✓ Requires valid length (4-8 digits)

**Nuke Settings**
- ✓ Correct defaults (disabled, secure wipe enabled)
- ✓ USB trigger configurable
- ✓ Failed auth threshold configurable
- ✓ Dead man switch configurable
- ✓ Danger zones can be managed
- ✓ Master enable switch works
- ✓ Wipe options are configurable

**Secure Memory**
- ✓ Clears byte arrays
- ✓ Clears char arrays
- ✓ Handles null arrays
- ✓ Handles empty arrays

**Secure Key Manager**
- ✓ Generates encryption keys
- ✓ Keys are persistent
- ✓ Keys can be deleted

**Integration**
- ✓ Full nuke with duress PIN works
- ✓ Nuke is armed when configured

### 3. Privacy Features Tests (PrivacyFeaturesE2ETest)

**Ephemeral Mode**
- ✓ Defaults to disabled
- ✓ Can be enabled
- ✓ Stores detections in RAM only
- ✓ Detections cleared on clearAll
- ✓ Detections lost on service restart (simulated with `clearAll`)

**Data Retention**
- ✓ Multiple retention periods available
- ✓ Defaults to 3 days
- ✓ Retention period can be changed
- ✓ Converts from hours correctly
- ✓ Deletes old detections

**Location Storage**
- ✓ Setting exists (the default is ON in every build)
- ✓ Can be disabled
- ✓ Creates detections without location when disabled
- ✓ Stores location when enabled
- ✓ Detections with location can be queried

**Auto-Purge on Screen Lock**
- ✓ Defaults to disabled
- ✓ Can be enabled
- ✓ Deletes all detections when triggered

**Quick Wipe**
- ✓ Confirmation required by default
- ✓ Confirmation can be disabled
- ✓ Deletes all detections

**Ultrasonic Detection Consent**
- ✓ Disabled by default
- ✓ Requires explicit acknowledgment
- ✓ Consent can be revoked
- ✓ Can disable without revoking consent

**Integration**
- ✓ Privacy mode enables all features
- ✓ Ephemeral mode isolates repositories
- ✓ Data retention works with queries

### 4. Detection System Tests (DetectionSystemE2ETest)

**Protocol Coverage**
- ✓ Protocols exist (WiFi, BLE, Cellular, Audio, RF, Satellite; GNSS is not asserted)
- ✓ Valid display names and icons

**WiFi Detection**
- ✓ Flock Safety cameras detected
- ✓ SSID patterns match correctly
- ✓ Drones detected

**Cellular Detection**
- ✓ StingRay/IMSI catchers detected
- ✓ All cellular methods available
- ✓ Encryption downgrade detection

**Ultrasonic Detection**
- ✓ Tracking beacons detected
- ✓ All ultrasonic methods available
- ✓ No location for audio detections

**Satellite Detection**
- ✓ NTN connections detected
- ✓ All satellite methods available
- ✓ Unexpected connections flagged

**Device Types**
- ✓ All surveillance categories covered
- ✓ Display names and emojis defined

**Threat Levels**
- ✓ Ordered by severity
- ✓ Score conversion works
- ✓ Can query by level

**Signal Strength**
- ✓ RSSI conversion works
- ✓ Display names defined

**Deduplication**
- ✓ Same MAC reuses detection
- ✓ Same SSID reuses detection
- ✓ Seen count increments

**Queries**
- ✓ Get by device type
- ✓ Get recent detections
- ✓ Get active detections
- ✓ High threat count

**Integration**
- ✓ All protocols can be stored
- ✓ Mark inactive works

### 5. Data Management Tests (DataManagementE2ETest)

**Database Encryption**
- ✓ Database file has the encrypted name
- ✓ Database is not plain text
- ✓ Can store and retrieve encrypted data

**Repository Operations**
- ✓ Insert works
- ✓ Update works
- ✓ Delete works
- ✓ Delete all works
- ✓ Bulk insert works
- ✓ Upsert creates or updates

**Data Integrity**
- ✓ All fields are stored
- ✓ Timestamps are preserved
- ✓ Null fields are handled

**Performance**
- ✓ Insert many detections quickly (<2s for 100)
- ✓ Query is efficient (<1s for 10 queries on 500 records)

**Database Operations**
- ✓ Can be closed and reopened
- ✓ File path is correct

## Test Data Factory

The `TestDataFactory` provides consistent test data:

```kotlin
// Create specific detections
TestDataFactory.createFlockSafetyCameraDetection()
TestDataFactory.createStingrayDetection()
TestDataFactory.createDroneDetection()
TestDataFactory.createUltrasonicBeaconDetection()
TestDataFactory.createSatelliteDetection()

// Create multiple detections
TestDataFactory.createMultipleDetections(count = 100)
TestDataFactory.createMixedProtocolDetections()

// Create settings
TestDataFactory.createDefaultPrivacySettings()
TestDataFactory.createFullyArmedNukeSettings()
TestDataFactory.createSecuritySettings()
```

## Test Helpers

Common utilities in `TestHelpers`:

```kotlin
// Get context
TestHelpers.getContext()

// Wait for condition
TestHelpers.waitForCondition(timeoutMs = 5000) {
    // condition
}

// Clear app data
TestHelpers.clearAppData(context)

// Check encryption
TestHelpers.isDatabaseEncrypted(dbFile)

// Geographic calculations
TestHelpers.calculateDistance(lat1, lon1, lat2, lon2)

// Test data generation
TestHelpers.generateRandomMacAddress()
TestHelpers.generateRandomSsid()
```

## Dependencies

The test suite uses:

- **AndroidX Test** - Core instrumentation testing (runner, rules, Espresso)
- **JUnit 4** - Test framework
- **Hilt** - Dependency injection for tests (`HiltTestRunner`)
- **Compose UI Test** (`ui-test-junit4`) - Screen tests
- **Kotlinx Coroutines Test** - Coroutine testing utilities
- **MockK** (`mockk-android`) - Mocking framework
- **Turbine** - Flow testing

## Best Practices

1. **Isolation**: Start each test with clean state (`TestHelpers.clearAppData`)
2. **Cleanup**: Tests clean up after themselves in `@After` methods
3. **Deterministic**: Tests don't rely on timing or external state
4. **Documented**: Each test has clear name indicating what it validates
5. **Fast**: Performance tests ensure operations complete quickly
6. **Comprehensive**: Edge cases and error conditions are tested

## OEM Partner Testing Checklist

When validating for OEM deployment, ensure:

- [ ] All build flavors compile and install correctly
- [ ] Branding can be customized via resources
- [ ] App name changes correctly per flavor
- [ ] No hardcoded brand references
- [ ] Database encryption works
- [ ] Privacy defaults match OEM requirements
- [ ] All detection protocols function
- [ ] Export functionality works
- [ ] Security features (nuke, duress) function correctly
- [ ] No analytics or telemetry endpoints hardcoded

## Continuous Integration

The GitHub Actions workflow (`.github/workflows/android-ci.yml`) runs unit tests only; these instrumented tests need a device or emulator and are not run in CI. They should be run:

- On every pull request
- Before releases
- For each build flavor
- On multiple Android versions (API 26-34)

Example CI configuration:

```yaml
test:
  script:
    - ./gradlew connectedSideloadDebugAndroidTest
    - ./gradlew connectedSystemDebugAndroidTest
    - ./gradlew connectedOemDebugAndroidTest
  artifacts:
    reports:
      junit: app/build/outputs/androidTest-results/connected/**/TEST-*.xml
```

## Contributing

When adding new features:

1. Write tests first (TDD approach)
2. Follow existing test patterns
3. Add test data to `TestDataFactory` if needed
4. Document what your tests validate
5. Ensure tests are deterministic
6. Keep tests fast (<2s each)

## Troubleshooting

**Tests fail with "Database locked"**
- Ensure proper cleanup in `@After`
- Close database connections explicitly

**Tests timeout**
- Check for infinite loops in wait conditions
- Increase timeout for slow operations

**Tests fail on CI but pass locally**
- Ensure tests don't depend on specific device state
- Check for timing issues

**Hilt injection fails**
- Ensure `@HiltAndroidTest` annotation is present
- Call `hiltRule.inject()` in `@Before`

## Contact

For questions about the test suite or OEM deployment, contact the development team.
