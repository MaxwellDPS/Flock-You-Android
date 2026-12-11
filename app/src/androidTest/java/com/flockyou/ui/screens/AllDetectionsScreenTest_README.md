# AllDetectionsScreenTest - Test Suite Documentation

## Overview

Instrumented tests for `AllDetectionsScreen`, the "Detection rules" page (`Route.AllDetections`, Settings >
Protection > Detection rules). The screen lists the built-in detection patterns, the built-in rule categories and
the user's custom rules, and has a "Packs" action that opens Signature packs.

Tabs: **Patterns**, **Categories**, **Custom rules**, and in advanced mode only **Technical details** (pattern
counts, Raven service UUIDs, stored heuristic rules). There is no heuristic rules tab any more: heuristic rules were
stored but never evaluated, so the editor was replaced by a notice and the stored rules are listed (and can be
deleted) in Technical details.

The class has **47** `@Test` methods (counted in the source).

## Setup

The screen gets `RuleSettingsViewModel` from `hiltViewModel()`, so it is hosted in the debug-only
`HiltTestActivity` (`app/src/debug/java/com/flockyou/debug/HiltTestActivity.kt`) rather than the plain
`ComponentActivity` of `createComposeRule()`, which is not a Hilt entry point:

```kotlin
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class AllDetectionsScreenTest {
    @get:Rule(order = 0)
    var hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeTestRule = createAndroidComposeRule<HiltTestActivity>()

    @Inject lateinit var ruleSettingsRepository: RuleSettingsRepository
    @Inject lateinit var detectionSettingsRepository: DetectionSettingsRepository
}
```

- `@Before`: `hiltRule.inject()`, `TestHelpers.clearAppData`, delete every custom and heuristic rule, re-enable
  every built-in category, Advanced mode off.
- `@After`: the same clean-up, Advanced mode off.
- The screen is rendered with `composeTestRule.setContent { ... }` inside `ProvideAdvancedMode(repository =
  detectionSettingsRepository)`, so the tests switch Advanced mode through the one persisted switch
  (`DetectionSettingsRepository.setAdvancedMode`).
- Test data comes from `TestDataFactory.createCustomRule`, `createMultipleCustomRules` and
  `createHeuristicRule`.

## Test Coverage

### 1. Screen rendering (7 tests)
- `allDetectionsScreen_displaysTopBarWithTitle` - "Detection rules" with the "n built-in · m of yours" subtitle
- `allDetectionsScreen_displaysBackButton` - Back is shown and calls `onNavigateBack`
- `allDetectionsScreen_displaysSignaturePacksAction` - "Packs" opens Signature packs
- `allDetectionsScreen_displaysSearchBar` - Search field
- `allDetectionsScreen_displaysScannerTypeFilters` - Scanner type chips
- `allDetectionsScreen_displaysTabsInSimpleMode` - Patterns, Categories, Custom rules; no Technical details
- `allDetectionsScreen_advancedModeAddsTechnicalDetailsTab` - Technical details tab in advanced mode

### 2. Patterns tab (4 tests)
- `patternsTab_displaysCategoryFilterChips`
- `patternsTab_filtersByCategoryWhenClicked`
- `patternsTab_displaysEmptyStateWhenNoMatches`
- `patternsTab_showsCustomRulesWithCustomTag`

### 3. Search (3 tests)
- `allDetectionsScreen_searchClearButtonWorks`
- `allDetectionsScreen_searchIsKeptWhenSwitchingTabs`
- `allDetectionsScreen_searchAndFiltersHiddenOnCategoriesTab`

### 4. Scanner type filter (3 tests)
- `allDetectionsScreen_scannerTypeFilterSelects`
- `allDetectionsScreen_scannerTypeFilterToggles`
- `allDetectionsScreen_scannerTypeFilterIsSingleSelect`

### 5. Custom rules tab (14 tests)
- `customRulesTab_displaysEmptyStateWhenNoRules`
- `customRulesTab_showsAddButtonInTopBar`
- `customRulesTab_displaysCustomRules`
- `customRulesTab_displaysMultipleRules`
- `customRulesTab_ruleCardShowsThreatScore`
- `customRulesTab_ruleCardShowsRuleType`
- `customRulesTab_toggleSwitchDisablesRule`
- `customRulesTab_disabledRuleShowsDisabledBadge`
- `customRulesTab_ruleCardExpandsToShowActions`
- `customRulesTab_deleteRuleAfterConfirmation`
- `customRulesTab_advancedModeShowsDetectedDeviceType`
- `customRulesTab_filtersBySearchQuery`
- `customRulesTab_filtersByScannerType`
- `customRulesTab_showsEmptyStateAfterFiltering`

### 6. Technical details tab, advanced mode (4 tests)
- `technicalDetails_listsStoredHeuristicRules`
- `technicalDetails_deletesHeuristicRuleAfterConfirmation`
- `technicalDetails_showsPatternCounts`
- `technicalDetails_notReachableInSimpleMode`

### 7. Categories tab (2 tests)
- `categoriesTab_displaysBuiltInCategories`
- `categoriesTab_toggleDisablesCategory`

### 8. Tab switching (2 tests)
- `allDetectionsScreen_tabSwitchingWorks`
- `allDetectionsScreen_customRulesTabBadgeShowsCount`

### 9. Large lists (2 tests)
- `patternsTab_handlesLargeRuleList` - 50 custom rules
- `customRulesTab_scrollsLargeRuleList` - 30 custom rules, scrolled

### 10. Edge cases (6 tests)
- `allDetectionsScreen_handlesVeryLongRuleName`
- `allDetectionsScreen_handlesVeryLongPattern`
- `allDetectionsScreen_handlesSpecialCharactersInSearch`
- `allDetectionsScreen_searchIsCaseInsensitive`
- `allDetectionsScreen_handlesEmptyPatternString`
- `allDetectionsScreen_subtitleUpdatesWithRuleChanges`

## Running the Tests

Gradle's `--tests` filter does not apply to `connected*AndroidTest` tasks; use instrumentation runner arguments.
The debug app under test is `com.flockyou.debug`.

```bash
# The whole class
./gradlew connectedSideloadDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.flockyou.ui.screens.AllDetectionsScreenTest

# One test
./gradlew connectedSideloadDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.flockyou.ui.screens.AllDetectionsScreenTest#customRulesTab_displaysCustomRules
```

## Known Limitations

1. Built-in patterns cannot be changed by the tests; only their display is checked.
2. The add / edit rule sheets are opened but not filled in field by field.
3. OUI lookups from MAC addresses are not tested here.
4. Regex validation of patterns is not tested comprehensively.

## Related Files

- Screen: `app/src/main/java/com/flockyou/ui/screens/AllDetectionsScreen.kt` (tabs in `AllDetectionsPatternsTab.kt`,
  `AllDetectionsRulesTabs.kt`, `AllDetectionsRuleSheets.kt`, `AllDetectionsTechnical.kt`)
- View model: `app/src/main/java/com/flockyou/ui/screens/RuleSettingsViewModel.kt`
- Heuristic rule notice: `app/src/main/java/com/flockyou/ui/components/settings/RuleSupportNotices.kt`
- Data models: `app/src/main/java/com/flockyou/data/RuleAndNotificationSettings.kt`
- Test data and helpers: `app/src/androidTest/java/com/flockyou/utils/TestDataFactory.kt`, `TestHelpers.kt`
