# Bringing a screen onto the design system

A checklist for making a Compose screen conform. Work top to bottom; most screens need 20 to 40 small edits and
no restructuring.

## 1. Colour

- [ ] No `Color(0x...)` literals and no `Color.Red/Green/Gray/...`. Find them: `grep -n "Color(0x\|Color\.\(Red\|Green\|Blue\|Yellow\|Gray\|White\|Black\)" <file>`.
- [ ] Scheme roles come from `MaterialTheme.colorScheme` (surface, onSurface, onSurfaceVariant, primary, error, outlineVariant ...).
- [ ] Severity comes from the threat level, never from a local `when`:
  - stripe, icon, chart mark: `level.toColor()` (accent, 3:1)
  - coloured text: `level.toTextColor()` (4.5:1)
  - badge / banner background and its content: `level.toContainerColor()` / `level.toOnContainerColor()`
  - a score: `scoreToThreatLevel(score)` first, then the above
- [ ] Protocol colour: `protocol.toColor()`. Status: `FlockTheme.colors.statusActive / statusWarning / statusError / statusDisabled / statusInactive`. Signal: `strength.toColor()`. Network generation: `FlockTheme.colors.network5G ...`.
- [ ] Tinted backgrounds use `color.tintedContainer()` (opaque, contrast-checked), not `color.copy(alpha = 0.15f)` with the same colour as text on top.
- [ ] No `.copy(alpha = ...)` on text colours to "mute" them. Use `onSurfaceVariant`.

Common literal to token map:

| Literal | Token |
|---|---|
| `0xFF4CAF50`, `0xFF2E7D32`, `0xFF66BB6A` (green "ok") | `FlockTheme.colors.statusActive` |
| `0xFFF44336`, `0xFFD32F2F` (red "bad") | `FlockTheme.colors.statusError`, or `MaterialTheme.colorScheme.error` for destructive actions |
| `0xFFFF9800`, `0xFFF57C00`, `0xFFFFA726` (orange) | `FlockTheme.colors.statusWarning` |
| `0xFFFFC107`, `0xFFFBC02D` (amber) | `FlockTheme.colors.statusDisabled` (caution) |
| `0xFF9E9E9E`, `Color.Gray` | `FlockTheme.colors.statusInactive` |
| `0xFF2196F3`, `0xFF42A5F5` (blue "info") | `FlockTheme.colors.threatInfo.text` or `MaterialTheme.colorScheme.tertiary` |
| a `when (threatLevel)` returning colours | `level.toColor()` / `toTextColor()` |

## 2. Spacing, size, shape, elevation, motion

- [ ] Padding and gaps use `FlockTheme.spacing` (`xxs 2, xs 4, sm 8, md 12, lg 16, xl 24, xxl 32, xxxl 48`). Screen edge and card padding: `lg`. Between cards in a list: `sm`. Between sections: `xl`.
- [ ] Off-grid values (6, 10, 14, 18, 20dp) are rounded to the nearest token unless there is a reason written next to them.
- [ ] Corners use `FlockTheme.shapes` (`xs` badges, `sm` chips and insets, `md` cards and tiles, `lg` hero cards, `xl` sheets and dialogs, `full` pills) or `MaterialTheme.shapes`. No `RoundedCornerShape(n.dp)`.
- [ ] Icon sizes use `FlockTheme.sizes.iconXs/iconSm/iconMd/iconLg/iconXl` (14/18/24/32/64).
- [ ] Elevation uses `FlockTheme.elevation.level0..level4`.
- [ ] `tween(...)` durations use `FlockTheme.motion.fast/standard/emphasized/pulse/sweep`.

## 3. Type

- [ ] Text uses a `MaterialTheme.typography` style. No `fontSize = n.sp`.
- [ ] No `fontFamily = ...` override: the styles already carry IBM Plex Sans (`FlockFonts.Sans`) or IBM Plex Mono (`FlockFonts.Mono`), bundled in `res/font`. Never add a downloadable or platform font.
- [ ] Identifiers and measurements (MAC, SSID, cell ID, UUID, dBm, Hz) use `FlockTheme.typography.dataMedium` / `dataSmall`, not `fontFamily = FontFamily.Monospace` on a body style.
- [ ] Screen title `titleLarge`; card title `titleMedium`; row title `titleSmall`; body `bodyMedium`; supporting text `bodySmall` in `onSurfaceVariant`; section header via `SectionHeader`.
- [ ] No fixed `height` on anything that contains text. Check the screen at font scale 1.5 (add a `@Preview(fontScale = 1.5f)`).
- [ ] In a `Row`, the text that may grow has `Modifier.weight(1f)` (or `weight(1f, fill = false)`) and `maxLines` + `TextOverflow.Ellipsis`, so badges and buttons keep their place.

## 4. Use the shared components

| Need | Use | Not |
|---|---|---|
| Section title | `SectionHeader(title, icon, action)` | a local `Text(... uppercase ...)` |
| Settings row | `SettingsGroup(title) { SettingsRow(...) / SwitchRow(...) ; SettingsDivider() }` | a local `*ToggleRow` / `Row { Text; Switch }` |
| Settings row that opens a page | `SettingsNavRow(title, subtitle, flag)` (flag = `StatusChip` error tone, e.g. ARMED) | `SettingsRow(showChevron = true)` on new pages; a coloured `Text` as the flag |
| Single choice of a level / preset | `PresetOptionGroup { PresetOptionCard(title, description, selected, onSelect) }` | a column of `RadioButton` rows; state shown by border colour only |
| Sensor in a settings list | `SensorSettingsRow(name, hue, subtitle, checked, ...) { SensitivitySlider(...); SettingsLinkRow(...) }` | a local hue dot + `Switch` row |
| Sensitivity of a threshold | `SensitivitySlider(value, defaultValue, valueRange, onValueChangeFinished, moreAlertsAtStart)` | raw numbers in simple mode; a slider that saves while dragging |
| Settings search / page footer | `SettingsSearchField(query, onQueryChange)` + an entry in `SettingsSearchIndex.kt`; `SettingsFooter(text)` | filtering in composition; a setting with no search entry |
| External hardware on a sensor screen | `sensorHardwareSection(...)` / `SensorHardwareCard(status, radio)` with `rememberSensorHardwareVisible` | collecting `hardwareState` at screen level; an empty card in builds without the sniffer |
| Threshold slider | `SliderRow(title, value, onValueChangeFinished)`: local state while dragging, persist on release | a `Slider` that writes DataStore in `onValueChange` |
| Detection in a list | `DetectionRow(model)` with `buildDetectionRowModel` off the main thread; key by `model.id`, `contentType = DETECTION_ROW_CONTENT_TYPE` | a per-screen card, a `hiltViewModel()` per item |
| Detection in a list with swipe marks | `SwipeableDetectionRow(...)`; Undo through the app snackbar | `SwipeableDetectionCard` (retired), a row that dismisses itself |
| Filter chip row | `ToggleFilterChip` (on/off) and `DropdownFilterChip` (menu) from `FilterChipMenu.kt` | a private `*Chip`, a raw `FilterChip` without the check mark |
| Category switch with counts | `CountSegmentedRow(segments, selectedKey, onSelect)` | a `TabRow` or a row of buttons with counts in the label |
| Top-level navigation | `FlockBottomBar` in the tab scaffold (OEM flags remove tabs) | a per-screen bottom bar, a pager |
| Snackbar | `LocalAppSnackbarHostState.current` (or `rememberAppSnackbarHostState()`) | a screen-local `SnackbarHost` under the bottom bar |
| Labelled value | `KeyValueRow(label, value)` (mono by default, copyable, em dash when missing) | `Row { Text(label); Text(value) }` |
| Advanced-only data | `TechnicalDetailsSection { advanced -> ... }` ending in `RawFieldsSection(obj, excludeKeys = <keys with a bespoke row>)` | `if (showAdvanced)` blocks scattered through the screen; dropping keys that have no row |
| Expand / collapse | `ExpandableSection(title, expanded, onExpandedChange)` | a local expand state + chevron |
| Home sensor summary | `SensorTile(name, hue, status, onClick)` | a local tile; hiding `SubsystemStatus.Paused` or its reason |
| App bar | `FlockTopBar(title, onBack, hue, actions)` | a raw `TopAppBar` with its own colours |
| Sensor screen | `SensorScreen(title, onNavigateBack, status, enabled, hue, tabs) { sensorSection(key, contentType) { ... } }` | a screen-local `Scaffold` / top bar / `TabRow`; items without a key |
| Sensor "Connected now" / alert | `SensorHeroCard(...)`, `SensorAlertBanner(level, title, body, actionLabel, onAction)` | a local hero card or coloured `Surface` |
| Sensor 24 h history | `SensorHistoryStrip(buckets, ...)` with buckets from `SensorHistory.kt` (built off the main thread) | a `Canvas` per screen; bucketing in composition |
| Sensor anomaly | `SensorAnomalyCard(icon, title, severity, ..., technicalDetails, rawObject)` | a per-sensor anomaly card; dropping `technicalDetails` keys |
| Sensor explainer / link / empty / stats | `SensorExplainerCard`, `SensorLinkRow`, `SensorEmptyState`, `SensorStatGrid` | local copies |
| Sensor diagnostics (advanced) | `SensorDiagnosticsSection(...)`, collecting the health flow inside the item | collecting 1 Hz health at screen level |
| Where something was seen | `ObservationMap(points, selectedId)` (user positions only) | a raw `MapView`; an online tower lookup |
| Event / anomaly type icon | `SensorIcons.kt` (`CellularEventType.icon()`, `WifiAnomalyType.icon()`, ...) | an emoji string |
| Severity label | `ThreatBadge(level)` / `ThreatBadge(level, compact = true)` | a local `*Badge` |
| A result with a severity | `FindingCard(level, title, subtitle, icon, meta) { ... }` | a `Card` with its own stripe / colours |
| Status pill | `StatusChip(label, tone)` | a `Surface` + dot + text |
| Protocol pill | `ProtocolChip(protocol)` | emoji from `DetectionProtocol.icon` |
| Nothing to show | `EmptyStateView(icon, title, message, actionLabel, onAction)` | a centred `Text` |
| Something failed | `ErrorState(title, message, onRetry)` | a red `Text`, a toast only |
| Waiting | `LoadingState(message)` | a bare `CircularProgressIndicator` |
| Confirm an action | `ConfirmDialog(title, message, confirmLabel, onConfirm, onDismiss, destructive)` | a hand-built `AlertDialog` with "OK" |
| Threat score text | `ThreatScoreText(score, level)` | `Text("$score/100", color = ...)` |
| Collapsible block (older screens) | `CollapsibleSection` / `CollapsibleCard`; new screens use `ExpandableSection` | a local expand state + chevron |

Every list or data screen handles **empty, loading and error** explicitly.

Sensor screens: one `SensorScreen` scaffold per sensor; Technical details collapsed by default in both modes and
ending in `RawFieldsSection` (the fallback for every field without a bespoke row); Material icons, never emojis;
identifiers and measurements in the IBM Plex Mono data styles. See README "Sensor screens" and `pattern-sensor.html`.

Settings pages: rows from the shared set; switches move at once and sliders save on release; every destructive action asks with
`ConfirmDialog` (title the question, message the consequence, confirm label the verb, `destructive = true`); one Technical
details section per page; every new setting gets a `SettingsSearchEntry`; secrets show only as set / not set. See README
"Settings pages", `pattern-settings.html` and `pattern-protection.html`.

Onboarding: one permission group per step with the in-context system dialog, requested only from a button; background
location alone, last, and only after foreground location; the microphone only in context (an onboarding step only when
Ultrasonic is on, otherwise `rememberMicrophonePermissionRequest` where Ultrasonic is switched on); actions pinned in
`OnboardingStepLayout`. See README "Onboarding, alert and lock" and `pattern-onboarding.html`.

Alert: `FlockYouTheme` and severity tokens, no infinite or relayout animation, actions pinned, never dismiss the keyguard
(only "Open detection" asks to unlock), Technical details with every intent extra in advanced mode. See `pattern-alert.html`.

Lock: PIN dots are `pinDotCount(entered)` = max(4, entered), never the configured length; a wrong PIN gives REJECT haptics;
two panes in short landscape windows (`lockScreenLayout`); no advanced content before authentication. See `pattern-lock.html`.

Advanced mode: read `LocalAdvancedMode.current` (one app-wide switch, `AdvancedMode.kt`). Simple mode shows the
design; advanced mode must show everything simple mode shows plus the technical fields. Technical details sections
and `RawFieldsSection` never filter unknown keys.

Navigation: navigate with the typed `Route` (`ui/navigation/Route.kt`), e.g. `navController.navigate(Route.Settings)`.
A detection opens `Route.DetectionDetail(id)` on the **first tap**, in every mode and from every list; nothing expands in
place first and a swipe is never the only path to an action.
String routes (`Route.legacyName`) exist only for the debug screenshot automation and `OemFeatureFlags.isRouteEnabled`.

Colours: `AppColors` and the deprecated aliases (`ThreatCritical`, `StatusActive`, ...) are gone; use the tokens.

## 5. Accessibility

- [ ] Every `IconButton` / clickable icon has a `contentDescription` that names the action ("Dismiss alert", not "Close icon").
- [ ] Decorative icons next to text that says the same thing have `contentDescription = null`. A row made of icon + value gets one description on the row (`Modifier.clearAndSetSemantics { contentDescription = ... }`).
- [ ] Touch targets are at least `FlockTheme.sizes.touchTarget` (48dp). No `IconButton(modifier = Modifier.size(24.dp))`; a `clickable` on small content gets padding or `minimumInteractiveComponentSize()`.
- [ ] A row with a switch or checkbox is one control: `Modifier.toggleable(value, role = Role.Switch, onValueChange = ...)` on the row and `onCheckedChange = null` on the `Switch`. `SwitchRow` does this.
- [ ] Section titles are headings (`SectionHeader` does it).
- [ ] Meaning is never colour alone: severity has a glyph and a word, status has a word, chart series have labels.
- [ ] Things that change by themselves and matter (an error appearing, scan state) are live regions.
- [ ] Clickable rows and cards that are not Material buttons use `Modifier.accessibleClickable(onClickLabel = "<verb>", role = ...)` from `ui/components/Accessibility.kt`, so TalkBack says what a double-tap does. Tabs are selectable with `Role.Tab`; single-choice segments are selectables (`Role.RadioButton`) in a `selectableGroup` (`CountSegmentedRow` does it).
- [ ] A settings row with a switch uses `Modifier.accessibleToggleable(...)` (or `SwitchRow`, which does it).
- [ ] State shown only by colour, an icon or a position has a spoken state: `stateDescriptionSemantics(...)`; an expandable header uses `expandableSemantics(expanded)` ("Expanded" / "Collapsed").
- [ ] Section titles that are not a `SectionHeader` use `Modifier.headingSemantics()`; "Technical details" is a heading too.
- [ ] Small icons that are clickable get `Modifier.minTouchTarget()` (48dp).
- [ ] An action reachable by swiping is also a TalkBack custom action (`Modifier.swipeActionsSemantics(...)` on the focused row node), and reachable from the detail screen.
- [ ] Signal, threat level and counts are spoken with `signalContentDescription`, `threatLevelContentDescription` and `countContentDescription`, not rebuilt per screen.
- [ ] A merged row's description says everything the row draws (and nothing it does not draw), in reading order; in advanced mode that includes the identifiers.

## 5b. Performance

- [ ] Flows are collected with `collectAsStateWithLifecycle`; the screen collects only the slices it shows.
- [ ] No filtering, sorting or grouping in composition; lists come ready from the ViewModel (built off the main thread).
- [ ] Every `items(...)` / `item(...)` in a lazy list has a stable `key` and a `contentType`; no `hiltViewModel()` inside an item.
- [ ] UI models passed to composables are `@Immutable` (or `@Stable`) classes with `val` properties; no `StateFlow` or mutable collection is passed into a composable. External types that are stable by contract go in `app/compose_stability.conf`, nowhere else.
- [ ] Lambdas passed to list rows are remembered by the caller; spoken descriptions and formatted text are built in `remember(keys)` or in the model.
- [ ] Infinite animations run only while active and only through `graphicsLayer {}` / `drawBehind {}` (`ui/components/Motion.kt`), and stop with reduced motion.
- [ ] Sliders keep local state and persist in `onValueChangeFinished`.
- [ ] A new screen on the Macrobenchmark path (Home, Detections, detail, Nearby, Map) keeps its `UiTestTags`; renaming a tag means changing `baselineprofile/.../BenchmarkTargets.kt` too.
- [ ] `make compose-reports` shows the screen's main composables as skippable; on a device, `make benchmark` stays under 5% janky frames for the Detections scroll and the Map pan.

## 6. ThreatLevel pitfalls

- Compare and sort with `.severity` (INFO = 0 ... CRITICAL = 4). `ordinal`, `compareTo`, `maxOf`, `sortedBy { it }` run backwards.
- LOW is green and MEDIUM is amber on the one scale. Several screens had LOW = amber, MEDIUM = orange; do not copy that.
- Show `threatLevel.name` (or `displayName`) in full. Do not abbreviate ("MEDI").

## 7. When you change a shared component

Update its preview card in the same change, then run `python3 scripts/design_tokens.py`:

| Composable | Card source |
|---|---|
| `ThreatBadge` | `src/cards/component-threat-badge.html` |
| `DetectionRow` | `component-detection-row.html` |
| `SwipeableDetectionRow` | `component-swipeable-detection-row.html` |
| `FlockBottomBar` | `component-bottom-bar.html` |
| `ToggleFilterChip`, `DropdownFilterChip` | `component-filter-chips.html` |
| `CountSegmentedRow` | `component-segmented-row.html` |
| `HomeScreen`, `HomeStatusHero`, `HomeSensorGrid` | `pattern-home.html` |
| `DetectionDetailScreen`, `DetectionDetailHeader`, `DetectionDetailBottomBar` | `pattern-detection-detail.html` |
| `NearbyDevicesScreen`, `NearbyDeviceRow` | `pattern-nearby.html` |
| `DronesScreen`, `DronesPanels`, `DroneReplayPanel` | `pattern-drones-map.html` |
| Aircraft map layer and sheet (planned `AdsbLiveMapLayer`, `MapAdsbLayer`; the cards are the design target) | `pattern-aircraft-map.html`, `pattern-aircraft-sheet.html` |
| Aircraft receiver settings page and status (planned) | `pattern-aircraft-receiver.html` |
| `FindingCard` | `component-finding-card.html` |
| `StatusChip` / `StatusTone`, `SubsystemIndicator`, `StatusCard`, `SignalIndicator`, `SubsystemStatus.presentation()` | `component-status-indicators.html` |
| `KeyValueRow` | `component-key-value-row.html` |
| `ExpandableSection`, `TechnicalDetailsSection` | `component-expandable-section.html` |
| `RawFieldsSection` | `component-raw-fields.html` |
| `SensorTile` | `component-sensor-tile.html` |
| `FlockTopBar` | `component-top-bar.html` |
| `ProtocolChip`, filter chips | `component-chips.html` |
| `SectionHeader` | `component-section-header.html` |
| `SettingsRow`, `SwitchRow`, `SettingsGroup` | `component-settings-rows.html` |
| `SettingsNavRow`, `PresetOptionCard`, `SensorSettingsRow`, `SettingsLinkRow`, `SensitivitySlider`, `SettingsSearchField`, `SettingsFooter`, `SensorHardwareCard` | `component-settings-rows-v2.html` |
| `SettingsHubScreen`, `SettingsHubSummary`, `SettingsSearchResults` | `pattern-settings.html` |
| `ProtectionScreen`, `ProtectionSections`, `ProtectionSensorScreen`, `DetectionCategoryCard` | `pattern-protection.html` |
| `OnboardingScreen`, `OnboardingStepLayout`, `OnboardingTechnicalDetails`, `BatteryOptimizationScreen` | `pattern-onboarding.html` |
| `EmergencyAlertScreen` | `pattern-alert.html` |
| `LockScreenContent`, `PinDots`, `NumberPad` | `pattern-lock.html` |
| `EmptyStateView`, `ErrorState`, `LoadingState` | `component-feedback-states.html` |
| `ConfirmDialog` | `component-dialogs.html` |
| `ThreatHeader` | `component-threat-header.html` |
| `PatternAlertBanner`, `FalsePositiveBanner` | `component-banners.html` |
| `SliderRow` | `component-sliders-toggles.html` |

## 8. Before you finish

```bash
python3 scripts/design_tokens.py --check
./gradlew :app:testSideloadDebugUnitTest --tests 'com.flockyou.ui.theme.*' --tests 'com.flockyou.ui.components.*'
grep -c "Color(0x" <your file>      # should be 0
./gradlew :app:testSideloadDebugUnitTest --tests 'com.flockyou.ui.theme.NoColorLiteralsInUiTest'
```

`NoColorLiteralsInUiTest` fails on any `Color(0x...)`, `Color.White` / `Black` / `Gray` / ..., `Color.rgb` / `argb`
or `parseColor` under `ui/` (only the generated `DesignTokens.kt` is excluded; `Color.Transparent` and
`Color.Unspecified` are allowed).
