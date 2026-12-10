# Main navigation and core screen tests

Instrumented tests for the Phase 2 UI (`docs/ui-rework-plan.md`): the bottom bar (Home, Detections,
Nearby, Map), the Detections list, the full-screen detection detail, Nearby and Map. The old
`MainScreen` pager, History tab, detection detail sheet and `SwipeableDetectionCard` were deleted;
their tests were rewritten against the new screens or removed. See `MAINSCREEN_TEST_COVERAGE.md` for
the requirement-to-test map and the list of removed tests, and `RUN_MAINSCREEN_TESTS.md` for commands.

## Files

- `../MainScreenE2ETest.kt`: `FlockBottomBar` / `MainTab` (stateless).
- `MainScreenTest.kt`: app shell in `MainActivity` (Hilt): tabs, Detections -> detail, search.
- `DetectionsScreenTest.kt`: `DetectionsList` with fake list / filter slices (stateless).
- `DetectionDetailScreenTest.kt`: `DetectionDetailScreen` with fake `DetectionDetailUiState` and
  recording `DetectionDetailActions` (stateless).
- `NearbyDevicesScreenTest.kt`: `NearbyDevicesScreenTest` (app shell: segments, Hold list) and
  `NearbyDeviceRowTest` (stateless: raw fields of one device).
- `MapScreenTest.kt`: `MapScreenTest` (app shell: chrome, empty states, Legend chip) and `MapSheetTest`
  (stateless sheet host with a real `MapViewModel` from the Hilt graph).

## Patterns

- Prefer the stateless content composables with fake state. Wrap them in `FlockYouTheme` and
  `ProvideAdvancedMode(advancedMode = true/false)` to test both modes; there is one app-wide Advanced
  mode switch and composables read it from `LocalAdvancedMode`.
- `internal` content composables (`DetectionsList`, `DetectionDetailScreen`, `NearbyDeviceRow`,
  `MapSheetHost`) are visible to the androidTest source set of the same module.
- App-level tests use `HiltAndroidRule` (order 0) and `createAndroidComposeRule<MainActivity>()`
  (order 1), inject repositories in `@Before`, and skip by assumption when the permission wizard or
  lock screen is shown instead of the shell.
- Bottom bar items are matched as `hasContentDescription(label, substring = true) and isSelectable()`.
  The Detections item's description includes the review badge ("Detections, 2 need review").
- `KeyValueRow` exposes `"label: value"` as its content description; match values with
  `hasText(v, substring = true) or hasContentDescription(v, substring = true)`.
- Lazy screens: scroll with `onAllNodes(hasScrollToIndexAction()).onFirst().performScrollToNode(...)`
  before asserting on content far down the list.
- OEM feature flags are BuildConfig constants. Tests that need a flag off (or on) use
  `Assume.assumeFalse/assumeTrue(OemFeatureFlags.X)`.

## Test data

`com.flockyou.utils.TestDataFactory` builds detections for the app-level tests; the stateless tests build
`Detection` / `SeenDevice` values inline so every asserted value is visible in the test.
