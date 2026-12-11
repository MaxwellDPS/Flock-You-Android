# Main navigation and core screen tests

Instrumented tests for the reworked main UI (`docs/ui-rework-plan.md`): the bottom bar (Home, Detections,
Nearby, Map), the Detections list, the full-screen detection detail, Nearby and Map. The old `MainScreen` pager,
History tab, detection detail sheet and `SwipeableDetectionCard` were deleted; their tests were rewritten against
the new screens or removed.

This file is the index. The details are in two documents, so they are not repeated here:

- `MAINSCREEN_TEST_COVERAGE.md`: the files, the number of tests in each class, the requirement-to-test map and
  the list of removed tests.
- `RUN_MAINSCREEN_TESTS.md`: prerequisites and commands.

Every UI test class of the app (settings, sensor and rules screens included) is listed in
`app/src/androidTest/README.md`, section "UI and screen tests".

## Patterns

- Prefer the stateless content composables with fake state and `createComposeRule()`. Wrap them in `FlockYouTheme`
  and `ProvideAdvancedMode(advancedMode = true/false)` to test both modes; there is one app-wide Advanced mode
  switch and composables read it from `LocalAdvancedMode`.
- `internal` content composables (`DetectionsList`, `DetectionDetailScreen`, `NearbyDeviceRow`, `MapSheetHost`)
  are visible to the androidTest source set of the same module.
- A screen that calls `hiltViewModel()` cannot run under `createComposeRule()` (its `ComponentActivity` is not a
  Hilt entry point). Render it alone with `HiltAndroidRule` (order 0) and
  `createAndroidComposeRule<HiltTestActivity>()` (order 1); `HiltTestActivity` is the debug-only empty
  `@AndroidEntryPoint` activity in `app/src/debug/java/com/flockyou/debug/`.
- App-level tests use `HiltAndroidRule` (order 0) and `createAndroidComposeRule<MainActivity>()` (order 1), inject
  repositories in `@Before`, and skip by assumption when the onboarding or the lock screen is shown instead of the
  shell.
- Bottom-bar items are matched by their stable test tag (`MainTab.uiTestTag`, from `ui/components/UiTestTags.kt`)
  and `isSelectable()`. The Detections item's description includes the review badge ("Detections, 2 need review").
  Do not rename a tag: the Macrobenchmarks in `baselineprofile/` use the same strings.
- `KeyValueRow` exposes `"label: value"` as its content description; match values with
  `hasText(v, substring = true) or hasContentDescription(v, substring = true)`.
- Lazy screens: scroll with `onAllNodes(hasScrollToIndexAction()).onFirst().performScrollToNode(...)` before
  asserting on content far down the list.
- Swipe-only actions are also TalkBack custom actions on the row; tests find the node with
  `SemanticsActions.CustomActions` and run the "Mark reviewed" / "Mark false positive" action instead of a swipe
  gesture.
- OEM feature flags are BuildConfig constants. Tests that need a flag off (or on) use
  `Assume.assumeFalse/assumeTrue(OemFeatureFlags.X)`.

## Test data

`com.flockyou.utils.TestDataFactory` builds detections for the app-level tests; the stateless tests build
`Detection` / `SeenDevice` values inline so every asserted value is visible in the test.
