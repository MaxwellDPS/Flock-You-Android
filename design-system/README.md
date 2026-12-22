# Flock-You design system

The local component library for the Flock-You Android app, in the shape `/design-sync` expects: design tokens,
and one self-contained HTML preview card per token family, shared component and screen pattern.

It is a **mirror of the Compose code, generated from one token file**. Nothing in this directory is shipped in
the APK (it lives outside `app/`), and nothing here loads anything from the network.

```
design-system/
  README.md            this file
  ADOPTION.md          checklist for bringing a screen onto the design system
  tokens/
    tokens.json        SINGLE SOURCE OF TRUTH - edit this
    tokens.css         generated: CSS custom properties, dark + light
  src/                 hand-written inputs for the cards
    base.css           component CSS; may only use --fy-* tokens
    icons.json         inline SVG stand-ins for the Material icons the app uses
    cards/*.html       card bodies (component and pattern cards)
    artifact/          brand book (README.md) and cover (cover.html) of the page on claude.ai
  preview/*.html       generated: the cards /design-sync indexes and uploads
```

## Syncing to claude.ai

Run `/design-sync` in Claude Code from the repo root (it is a user-started skill; it cannot be run for you).
Point it at this directory. What it needs from here:

- `preview/*.html` - every file starts with `<!-- @dsCard group="..." -->` on its first line. That comment is
  what the Design System pane builds its card index from. Groups in use: `Brand`, `Colors`, `Type`, `Spacing`,
  `Shapes`, `Elevation`, `Motion`, `Iconography`, `Components`, `Patterns`.
- `tokens/tokens.json` and `tokens/tokens.css` - the machine-readable tokens.
- `README.md` and `ADOPTION.md` - usage guidance.

`src/` is the input to the generator and does not need to be uploaded.

Before syncing, make sure the library is current:

```bash
python3 scripts/design_tokens.py --check     # or: make design-check
```

The sync is incremental, so only cards whose content changed are uploaded again.

## Publishing to Claude

The same library is published as a Design System page on claude.ai, so other agents and people can read it.
The page is **synced from code**: its index carries `"editing": "code"`, which makes the page read-only.
To change anything on it, change the code here and publish again. An edit made on the page would be replaced
by the next publish and would no longer match the app.

`scripts/design_system_artifact.py` (standard library only, uploads nothing) writes the page's file tree:

```bash
python3 scripts/design_system_artifact.py --out build/design-system-artifact \
    --by "<your name>" --ref "$(git rev-parse --abbrev-ref HEAD)@$(git rev-parse --short HEAD)"
# or: make design-artifact
```

| Written to `<out>/project/` | From |
|---|---|
| `tokens.json` | `tokens/tokens.json`, turned into the page's list shape (`{"tokens": [{"name", "value", "usage"}]}`), `dark` theme first. Token names are the CSS names without `--` (`fy-primary`, `fy-space-lg`); type styles are `t-title-small` etc. Every token has a usage note; the script fails when one is missing. |
| `tokens.css` | the same tokens as `--<name>` custom properties, a block per theme |
| `README.md` | `src/artifact/README.md` (the brand book) plus the motion table |
| `ADOPTION.md` | `ADOPTION.md`, shown as a further section |
| `components/bundle.css` | `src/base.css`; loaded into every preview after `tokens.css` |
| `components/<Name>/preview.html`, `README.md` | one per card in `src/cards/` (body rendered once; the page supplies the theme), plus `Iconography` from `src/icons.json`. `height:` in a card's front matter is the preview's row height. |
| `components/Cover/preview.html` | `src/artifact/cover.html` |
| `design-system.json` | the index, with `lastChange` |

Then publish every file as `project/<path>` to the Design System artifact with Claude's artifact tools, the
index `project/design-system.json` **last**. When the artifact already has an index, pass its
`createdOnFiles.at` as `--created-at` so the marker is kept. `/design-sync` may publish the same tree.

Not carried over, because the page's token format has no place for them: motion durations (listed in the
brand book, declared in `bundle.css`), and the token cards under `preview/` (the page draws colours, type,
spacing and radii from `tokens.json` itself). Elevation is published as CSS shadows.

## How tokens map to Kotlin

`tokens.json` is the only place a colour, size, radius, duration or type size is written down.
`scripts/design_tokens.py` generates everything else from it:

| tokens.json | Generated Kotlin (`ui/theme/DesignTokens.kt`) | Use in Compose | CSS |
|---|---|---|---|
| `color.<mode>.scheme.primary` | `DesignTokens.DarkColors.primary` / `LightColors.primary` | `MaterialTheme.colorScheme.primary` | `--fy-primary` |
| `color.<mode>.threat.critical.accent` | `...threatCriticalAccent` | `FlockTheme.colors.threat(level).accent`, `level.toColor()` | `--fy-threat-critical-accent` |
| `color.<mode>.threat.critical.text` | `...threatCriticalText` | `FlockTheme.colors.threat(level).text`, `level.toTextColor()` | `--fy-threat-critical-text` |
| `color.<mode>.threat.critical.container` / `onContainer` | `...threatCriticalContainer` / `OnContainer` | `level.toContainerColor()` / `level.toOnContainerColor()` | `--fy-threat-critical-container` / `-on-container` |
| `color.<mode>.protocol.wifi` | `...protocolWifi` | `FlockTheme.colors.protocol(protocol)`, `protocol.toColor()` | `--fy-protocol-wifi` |
| `color.<mode>.status.active` | `...statusActive` | `FlockTheme.colors.statusActive` | `--fy-status-active` |
| `color.<mode>.signal.good` | `...signalGood` | `FlockTheme.colors.signal(strength)` | `--fy-signal-good` |
| `color.<mode>.network.gen5` | `...networkGen5` | `FlockTheme.colors.network5G` | `--fy-network-gen5` |
| `typography.titleSmall` | `DesignTokens.Type.titleSmallSize` ... | `MaterialTheme.typography.titleSmall` | `.t-title-small` |
| `typography.dataSmall` | `DesignTokens.Type.dataSmallSize` ... | `FlockTheme.typography.dataSmall` | `.t-data-small` |
| `fonts.default` (IBM Plex Sans) | - | `FlockFonts.Sans` (`ui/theme/Fonts.kt`) | `--fy-font-default` |
| `fonts.mono` (IBM Plex Mono) | - | `FlockFonts.Mono` (`ui/theme/Fonts.kt`) | `--fy-font-mono` |
| `spacing.lg` | `DesignTokens.Spacing.lg` | `FlockTheme.spacing.lg` | `--fy-space-lg` |
| `radius.md` | `DesignTokens.Radius.md` | `FlockTheme.shapes.md`, `MaterialTheme.shapes.medium` | `--fy-radius-md` |
| `elevation.level1` | `DesignTokens.Elevation.level1` | `FlockTheme.elevation.level1` | `--fy-elevation-level1` |
| `size.touchTarget` | `DesignTokens.Size.touchTarget` | `FlockTheme.sizes.touchTarget` | `--fy-size-touch-target` |
| `motion.standard` | `DesignTokens.Motion.standard` | `FlockTheme.motion.standard` | `--fy-motion-standard` |
| `opacity.tint` | `DesignTokens.Opacity.tint` | `FlockTheme.opacity.tint`, `Color.tintedContainer()` | `--fy-opacity-tint` |

Kotlin files:

- `ui/theme/DesignTokens.kt` - **generated** raw constants. Never edited, never read directly by UI code.
- `ui/theme/FlockTokens.kt` - typed tokens (`FlockColors`, `FlockSpacing`, `FlockShapes`, `FlockElevation`,
  `FlockSizes`, `FlockMotion`, `FlockOpacity`, `FlockTypography`) and the `FlockTheme` accessor object.
- `ui/theme/Theme.kt` - `FlockYouTheme` provides `MaterialTheme` and the `FlockTheme` locals.
- `ui/theme/Type.kt` - `Typography`, built from the type tokens.
- `ui/theme/Fonts.kt` - `FlockFonts.Sans` (IBM Plex Sans, every Material 3 style) and `FlockFonts.Mono`
  (IBM Plex Mono, `dataMedium` / `dataSmall`), loaded from the bundled `res/font` TTFs (SIL OFL 1.1). The CSS
  stacks `--fy-font-default` / `--fy-font-mono` name the same families first; the family names live in
  `fonts` in `tokens.json`. No font is downloaded at runtime.
- `ui/components/ThemeExtensions.kt` - `ThreatLevel.toColor()/toTextColor()/toContainerColor()/toOnContainerColor()/toIcon()`,
  `DetectionProtocol.toColor()/toIcon()`, `SignalStrength.toColor()`, `DeviceType.toIcon()`.

The old `AppColors` object and its deprecated top-level colour aliases (`ThreatCritical`, `StatusActive`, ...)
are gone; `ThemeAliasRemovalTest` keeps them from coming back. Read colours only through `MaterialTheme.colorScheme`
and `FlockTheme.colors`.

## Shared components

All in `app/src/main/java/com/flockyou/ui/components/`. Each has dark, light and font-scale 1.5 `@Preview`s and
its colour pairs are checked in both themes by `ComponentContrastTest` (4.5:1 text, 3:1 icons and stripes).

| Component | Kotlin file | Card |
|---|---|---|
| `ThreatBadge(level, compact, showIcon)` | `ThreatBadge.kt` | `component-threat-badge.html` |
| `SignalIndicator(signal)` | `SignalIndicator.kt` (+ `SignalReading.kt`) | `component-status-indicators.html` |
| `DetectionRow(model, onClick)`, `buildDetectionRowModel(...)` | `DetectionRow.kt`, `DetectionRowModel.kt` | `component-detection-row.html` |
| `KeyValueRow(label, value, mono, copyable, emphasis)` | `KeyValueRow.kt` | `component-key-value-row.html` |
| `ExpandableSection(title, expanded, onExpandedChange)` | `ExpandableSection.kt` | `component-expandable-section.html` |
| `TechnicalDetailsSection { advanced -> ... }` | `TechnicalDetailsSection.kt` | `component-expandable-section.html` |
| `RawFieldsSection(fields / map / obj, excludeKeys)`, `flattenRawFields` | `RawFieldsSection.kt`, `RawFields.kt` | `component-raw-fields.html` |
| `RawDataHexView(bytes)` | `RawDataHexView.kt` | - |
| `DetectionInsights` | `DetectionInsights.kt` | - |
| `StatusChip(label, tone)` with `StatusTone` (incl. `PAUSED`), `ProtocolChip`, `FindingCard`, `Modifier.severityStripe` | `SeverityComponents.kt` | `component-status-indicators.html`, `component-chips.html`, `component-finding-card.html` |
| `SubsystemStatus.presentation()` (label, detail, tone) | `SubsystemStatusPresentation.kt` | `component-status-indicators.html` |
| `SensorTile(name, hue, stateText / status, onClick)` | `SensorTile.kt` | `component-sensor-tile.html` |
| `FlockTopBar(title, onBack, hue, actions)` | `FlockTopBar.kt` | `component-top-bar.html` |
| `SettingsGroup(title)`, `SettingsRow`, `SwitchRow`, `SettingsDivider` | `SettingsRows.kt` | `component-settings-rows.html` |
| `SettingsNavRow(title, onClick, subtitle, icon, flag, enabled)` | `SettingsRows.kt` | `component-settings-rows-v2.html` |
| `PresetOptionGroup { PresetOptionCard(title, description, selected, onSelect) }` | `settings/SettingsSelectionRows.kt` | `component-settings-rows-v2.html`, `pattern-protection.html` |
| `SensorSettingsRow(name, hue, subtitle, checked, onCheckedChange, onClick) { ... }`, `SettingsLinkRow(text, onClick)`, `SensitivitySlider(value, defaultValue, valueRange, onValueChangeFinished, moreAlertsAtStart)` | `settings/SensorSettingsRows.kt` | `component-settings-rows-v2.html`, `pattern-protection.html` |
| `SettingsSearchField(query, onQueryChange)`, `SettingsFooter(text)` | `settings/SettingsSearchField.kt` | `component-settings-rows-v2.html`, `pattern-settings.html` |
| `SensorHardwareCard(status, radio)`, `LazyListScope.sensorHardwareSection(...)`, `rememberSensorHardwareVisible(hardware)` | `sensor/SensorHardwareCard.kt` | `component-settings-rows-v2.html` |
| `SliderRow(title, value, onValueChangeFinished)` | `SliderRow.kt` | `component-sliders-toggles.html` |
| `SectionHeader(title, icon, action)` | `CommonComponents.kt` | `component-section-header.html` |
| `ConfirmDialog(...)` | `ConfirmDialog.kt` | `component-dialogs.html` |
| `LocalAdvancedMode`, `ProvideAdvancedMode` | `AdvancedMode.kt` | - |
| `rememberMicrophonePermissionRequest(onResult)`, `MicPermissionState`, `openAppPermissionSettings`, `rememberUltrasonicConsentAcknowledged()` | `MicrophonePermission.kt` | `pattern-onboarding.html` (rules) |
| `FlockBottomBar(selected, onSelect, detectionsBadgeCount)`, `MainTab`, `enabledMainTabs()` | `ui/navigation/FlockBottomBar.kt` | `component-bottom-bar.html` |
| `SwipeableDetectionRow(model, detection, onClick, onMarkReviewed, onMarkFalsePositive)` | `SwipeableDetectionRow.kt` | `component-swipeable-detection-row.html` |
| `ToggleFilterChip(label, selected, onToggle)`, `DropdownFilterChip(label, selectedSummary, options, ...)` | `FilterChipMenu.kt` | `component-filter-chips.html` |
| `CountSegmentedRow(segments, selectedKey, onSelect)`, `CountSegment(key, label, count, icon)` | `CountSegmentedRow.kt` | `component-segmented-row.html` |
| `LocalAppSnackbarHostState`, `rememberAppSnackbarHostState()` | `AppSnackbar.kt` | - |
| `SensorScreen(title, onNavigateBack, status, enabled, hue, tabs, ...) { sensorSection(...) }`, `SensorTab`, `SensorHeaderStatus` | `sensor/SensorScreen.kt` | `pattern-sensor.html` |
| `SensorHeroCard(badge, badgeTone, headline, supporting, fields)`, `SensorAlertBanner(level, title, body, actionLabel)` | `sensor/SensorHeroCard.kt` | `pattern-sensor.html` |
| `SensorHistoryStrip(buckets, legend, summary, colorFor, onSeeAll)`, `SensorHourBucket` | `sensor/SensorHistoryStrip.kt` (buckets from `ui/screens/SensorHistory.kt`) | `pattern-sensor.html` |
| `SensorAnomalyCard(icon, title, severity, ..., technicalDetails, rawObject)` | `sensor/SensorAnomalyCard.kt` | `component-sensor-anomaly-card.html` |
| `SensorExplainerCard`, `SensorLinkRow`, `SensorEmptyState`, `SensorStatGrid` / `SensorStat` | `sensor/SensorExplainer.kt` | `pattern-sensor.html` |
| `SensorDiagnosticsSection` (advanced only: detector health, thread metrics) | `sensor/SensorDiagnosticsSection.kt` | `pattern-sensor.html` |
| `ObservationMap(points, selectedId)`, `MapPoint` (user positions only, private tile gate) | `sensor/ObservationMap.kt` | `pattern-cell-timeline.html` |
| Event / anomaly type -> Material icon (`CellularEventType.icon()`, `WifiAnomalyType.icon()`, ...) | `sensor/SensorIcons.kt` | `iconography.html` |

- `FlockBottomBar`: M3 `NavigationBar` on `surface`; selected item `primaryContainer` indicator with `onPrimaryContainer`
  icon, label always shown. Tabs whose OEM flag is off are removed, never disabled. Only Detections carries a badge (count of
  detections that need review, "99+" above 99); there is no "all clear" badge. Spoken as "Detections, 2 need review".
- `SwipeableDetectionRow`: a `DetectionRow` with swipe start-to-end = Mark reviewed, end-to-start = Mark false positive
  ("Safe"). The row snaps back, the list updates from data, the screen shows an Undo snackbar. Swipes have matching
  accessibility actions and are off once the user gave a verdict. A tap opens the detail.
- `ToggleFilterChip` shows a check mark when on; `DropdownFilterChip` reads "label ▾" with no choice and the choice summary
  (selected style) with one, single or multi select, optional "Clear". State is never colour alone.
- `CountSegmentedRow`: M3 single-choice segmented buttons, label + count in `dataSmall`; up to 4 segments share the width,
  more scroll on one line so no label is cut.
- `LocalAppSnackbarHostState`: the one snackbar host, provided by the tab scaffold and drawn above the bottom bar. Screens post
  to it instead of owning a `SnackbarHost`; a message survives a tab switch.
- `SettingsNavRow`: a navigating settings row, the whole row one button (`Role.Button`) with a trailing chevron. `flag` draws a
  `StatusChip` in the error tone before the chevron (the hub's "ARMED" on Emergency wipe), read as "Status: ARMED" after the
  title and subtitle, so the flag is never colour alone. Disabled rows fade to `opacity.disabled` and say why in the subtitle.
- `PresetOptionCard`: a radio card in a `PresetOptionGroup` (`selectableGroup`, spoken "Balanced, radio button, selected, 2 of
  4"). Selected: `surface` with a `primary` border; unselected: transparent with an `outlineVariant` hairline; the radio ring
  (3:1) carries the state.
- `SensorSettingsRow`: protocol hue square, name, subtitle, optimistic switch, optional expanded content. Without `onClick` the
  header toggles (role Switch); with it the header opens the sensor and the switch is its own focus target.
- `SettingsLinkRow`: a primary text link inside a settings card, at least a touch target tall, announced as a button.
- `SensitivitySlider`: "Fewer alerts / Default / More alerts" under-labels (`moreAlertsAtStart` flips the ends for a minimum
  threshold), local state while dragging, one `onValueChangeFinished` on release, spoken "Default" / "More alerts than
  default" / "Fewer alerts than default"; advanced mode shows "value (default n)" in `dataSmall`.
- `SettingsSearchField` / `SettingsFooter`: single-line search with clear button and IME action Search (the caller filters
  outside composition); centred `bodySmall` footer from BuildConfig.
- `SensorHardwareCard`: "Hardware" on the Wi-Fi, Bluetooth LE and RF sensor screens: the phone's radio, "Waiting for USB
  permission", every ESP32 board whose doing text names the radio (and boards that failed to open) with Capturing / Not
  capturing / Not working. Draws nothing without `ESP32_SNIFFER_ENABLED` or with no board; the screen collects only
  `rememberSensorHardwareVisible`, the card collects `MainViewModel.hardwareState` inside its item. Advanced adds port,
  firmware, record counts, the other boards and `RawFieldsSection` of the sniffer status.

### Screen patterns

| Pattern | Kotlin | Card | Design |
|---|---|---|---|
| Home | `ui/screens/HomeScreen.kt` (+ `HomeStatusHero`, `HomeSensorGrid`, `HomeTechnicalDetails`) | `pattern-home.html` | `docs/ui-rework/designs/Main.dc.html` |
| Detections | `DetectionsScreen.kt`, `DetectionsFilterBar.kt`, `DetectionsList.kt` | `component-swipeable-detection-row.html`, `component-filter-chips.html` | `Detections.dc.html` |
| Detection detail (full screen) | `DetectionDetailRoute.kt`, `DetectionDetailScreen.kt` + section files | `pattern-detection-detail.html` | `Detail.dc.html` |
| Nearby | `NearbyDevicesScreen.kt`, `NearbyDeviceRow.kt` | `pattern-nearby.html` | `Nearby.dc.html` |
| Drones map | `drones/DronesScreen.kt`, `DronesPanels.kt`, `DroneReplayPanel.kt` | `pattern-drones-map.html` | `Map.dc.html` (same chrome and sheet) |
| Aircraft on the map (`docs/ADSB_RECEIVER.md` phases 3 and 4) | `ui/components/AdsbLiveMapLayer.kt`, `ui/screens/MapAdsbLayer.kt`, `ui/screens/MapAdsbSheet.kt` | `pattern-aircraft-map.html`, `pattern-aircraft-sheet.html` | - (the cards are the design) |
| Surveillance aircraft detection (phase 4) | `adsb/detect/AircraftDetectionText.kt`, `ui/screens/DetectionAircraftSection.kt`, `ui/components/DetectionRowModel.kt` | `pattern-aircraft-detection.html` | - (the card is the design) |
| Aircraft watch lists and the built-in law-enforcement list (phase 4) | `ui/screens/settings/AdsbWatchListScreen.kt`, `ui/screens/settings/AdsbLeRegistryCard.kt` | `pattern-aircraft-watch-list.html` | - (the card is the design) |
| Aircraft receiver settings and status (design target, not built; phase 2) | planned `data/AdsbSettings.kt`, a page under `ui/screens/settings/` | `pattern-aircraft-receiver.html` | - (the cards are the design) |
| Sensor screens (Cellular, Wi-Fi, Bluetooth LE, Satellite + GNSS, Ultrasonic, RF + Flipper) | `ui/components/sensor/SensorScreen.kt` + each sensor's `*Sensor*.kt` / `*DetectionScreen.kt` files | `pattern-sensor.html`, `component-sensor-anomaly-card.html` | `Sensor.dc.html`, `Wifi.dc.html`, `Bluetooth.dc.html`, `Satellite.dc.html`, `Ultrasonic.dc.html`, `Rf.dc.html` |
| Cell info | `CellInfoScreen.kt`, `CellInfoSections.kt`, `CellInfoFormat.kt` | `pattern-sensor.html` (same scaffold) | `Sensor.dc.html` |
| Cell tower timeline, Tower detail | `ui/screens/cellhistory/` | `pattern-cell-timeline.html` | `CellTimeline.dc.html` |
| Settings hub and search | `ui/screens/settings/SettingsHubScreen.kt`, `SettingsHubSummary.kt`, `SettingsSearchIndex.kt`, `SettingsSearchResults.kt` | `pattern-settings.html` | `Settings.dc.html` |
| Protection and the per-sensor pages | `ui/screens/settings/ProtectionScreen.kt`, `ProtectionSections.kt`, `ProtectionSensorScreen.kt` | `pattern-protection.html` | `Protection.dc.html` |
| Onboarding (permission steps, essentials check, battery step) | `ui/screens/onboarding/OnboardingScreen.kt`, `OnboardingStepContent.kt`, `OnboardingPermissionCatalog.kt`, `OnboardingTechnicalDetails.kt`; step model `ui/screens/PermissionWizardLogic.kt`; battery step `ui/screens/OnboardingGateScreens.kt` | `pattern-onboarding.html` | `Onboarding.dc.html` |
| Emergency alert | `ui/EmergencyAlertActivity.kt` (window, sound, intent), `ui/EmergencyAlertScreen.kt` (UI), `ui/EmergencyAlertContent.kt` (extras) | `pattern-alert.html` | `Alert.dc.html` |
| Lock screen | `ui/screens/LockScreen.kt`, `ui/screens/LockScreenLayout.kt` | `pattern-lock.html` | - (no drawing) |

The aircraft cards are drawn ahead of the code. Their marker colours are the tokens `map.adsbAircraft` and
`map.adsbGround` (`--fy-map-adsb-aircraft`, `--fy-map-adsb-ground`, `R.color.map_adsb_aircraft`, `R.color.map_adsb_ground`,
`DesignTokens.*Colors.mapAdsbAircraft` / `mapAdsbGround`); the `FlockColors` fields and the `Theme.kt` lines are added
with the map layer (step 3 under "Changing something").

`pattern-detail-sheet.html` and `pattern-history-list.html` describe the retired bottom sheet and History tab, and
`pattern-settings-category.html` the retired tabbed Detection settings screen; they are kept only for reference (marked
superseded).

**Plain words come first on the detail.** Title, meaning, steps and severity word come from `PlainWords` and
`ThreatAdvice.plainSteps`, never from enum display names. The severity word always stands beside the `ThreatBadge`, never
instead of it: CRITICAL "Very serious", HIGH "Serious", MEDIUM "Worth checking", LOW "Probably nothing", INFO "For
information". The two verdict buttons are both outlined: neither answer is recommended, and green reads as "safe". From
font scale 1.3 they are stacked.

**The detail opens on the first tap**, in simple and advanced mode, from every list (Detections, Home "Needs attention",
related detections, map sheet) and from notifications. No row expands in place first, and swipes are shortcuts, never the
only path to an action ("It's fine" / "Concerning" are also on the detail's bottom bar).

### Sensor screens

Every sensor screen is one `SensorScreen` (`ui/components/sensor/SensorScreen.kt`). Rules:

- **One scaffold.** A sensor screen never builds its own `Scaffold`, top bar or tab row. The header is `FlockTopBar` with
  back, title, protocol hue, a `SensorHeaderStatus` chip (word + tone; `SubsystemStatus.Paused` keeps its reason) and the
  On/Off switch when the sensor can be toggled. Screens with several views pass `SensorTab`s; each tab keeps its own scroll.
- **One lazy list.** Content is a `LazyListScope` built with `sensorSection(key, contentType)` / `sensorSectionHeader`, so
  every item has a stable key and a content type. Lists are sorted and de-duplicated off the main thread, never in composition.
- **Order.** Alert banner (`SensorAlertBanner`), "Connected now" (`SensorHeroCard`), "Last 24 hours" (`SensorHistoryStrip`),
  links (`SensorLinkRow`), lists and anomalies (`SensorAnomalyCard`), explainer (`SensorExplainerCard`), Technical details,
  Sensor diagnostics.
- **Technical details collapsed by default.** Each screen's and each card's Technical details use
  `TechnicalDetailsSection` (collapsed or absent in simple mode, collapsed by default in advanced mode too) and end with a
  `RawFieldsSection` of the source object, so a field without a bespoke row is still shown. `SensorDiagnosticsSection`
  is advanced only and collects the 1 Hz health flow only while composed.
- **Icons, not emojis.** Event and anomaly types map to Material icons in `SensorIcons.kt`; no emoji in any sensor UI.
- **Data in IBM Plex Mono.** Identifiers and measurements (cell id, MCC-MNC, ARFCN, PCI, MAC, BSSID, dBm, Hz, C/N0) use
  `FlockTheme.typography.dataMedium` / `dataSmall` (IBM Plex Mono); everything else is IBM Plex Sans.
- **Maps** are `ObservationMap`: the user's own positions at observation time, never an online tower lookup; absent
  without `MAP_ENABLED`.
- **OEM flags** drop whole screens or tabs (Ultrasonic, the RF screen's Flipper tab), never leave an empty section.

### Settings pages

The Settings hub (`Route.Settings`) leads to one page per row (`ui/screens/settings/` and the restyled older pages). Rules:

- **Rows from the shared set.** `SettingsGroup(title)` with `SettingsNavRow` (navigation, optional flag), `SwitchRow`,
  `SliderRow` / `SensitivitySlider`, `SensorSettingsRow`, `PresetOptionCard`, `SettingsLinkRow`; no local row composables.
  Hub subtitles are built off composition (`buildSettingsHubState`) and never contain secrets: PINs, hashes, salts and
  tokens show as "set" / "not set".
- **Switches move at once, sliders save on release.** Switches are optimistic and resync from the stored value; sliders keep
  local state while dragged and persist in `onValueChangeFinished`.
- **Destructive means `ConfirmDialog`.** Anything that deletes, wipes, replaces settings or stops the service asks first: the
  title is the question, the message the consequence, the confirm label the verb, `destructive = true`. Turning protection
  on does not ask.
- **One Technical details section per page**, advanced only, collapsed by default, built from `KeyValueRow`s and ending in
  `RawFieldsSection`. The only Advanced mode switch is on Settings > System > Developer.
- **Every setting is searchable.** A new setting or page needs a `SettingsSearchEntry` in `SettingsSearchIndex.kt` (title,
  breadcrumb, keywords, route, `advancedOnly`); compiled-out routes drop out of the results automatically.
- **OEM flags hide whole rows and pages.** A hub row whose route is compiled out is left out, an empty group is dropped.
- **Thresholds live on the sensor pages.** Protection carries the preset, the per-sensor switch and one sensitivity slider;
  every other threshold slider is on `Route.ProtectionSensor(sensor)`.

### Onboarding, alert and lock

These three screens sit outside the navigation host: MainActivity shows the onboarding (and the battery step) before
`AppNavHost`, draws the lock screen in a full-screen dialog above it, and the alert is its own activity. Rules:

- **Onboarding: one request per step.** Each `OnboardingStep` asks for one permission group with the in-context system
  dialog, only from the step's primary button; nothing is requested at composition time. Granted steps and steps that do
  not exist on the running SDK are left out of the plan, and "n of m" counts the plan.
- **Background after foreground.** `ACCESS_BACKGROUND_LOCATION` is always its own request, placed last, and skipped while
  neither fine nor coarse location is granted (`isStepApplicable`).
- **Microphone in context only.** The onboarding has a microphone step only when Ultrasonic is compiled in and switched on.
  Everywhere else the microphone is asked where Ultrasonic is switched on (Protection, the Ultrasonic sensor screen) with
  `rememberMicrophonePermissionRequest`; a permanent denial offers `openAppPermissionSettings`.
- **Pinned actions.** `OnboardingStepLayout`: the progress row at the top, a scrolling middle, and the actions (56dp filled
  pill, 48dp "Not now" text button) pinned at the bottom inside the safe-drawing insets. A permanent denial turns the
  primary button into "Open settings". The essentials check (location, plus Bluetooth on Android 12+) has one action and no
  way past it except granting; MainActivity closes the onboarding only through `onFinished`.
- **Alert: themed and static.** `EmergencyAlertScreen` uses `FlockYouTheme` and the severity tokens; nothing animates (the
  halo is drawn once, a new alert replaces the content in place). Silence is in the top row, "Open detection" / "Dismiss"
  are pinned under the scrolling middle.
- **Alert: no keyguard dismissal.** The alert shows over the lock screen and turns the screen on, but never dismisses the
  keyguard itself; only "Open detection" asks to unlock (`requestDismissKeyguard`) and then opens
  `Route.DetectionDetail(id)` through MainActivity, where the app lock still applies.
- **Alert: Technical details.** Advanced mode adds a Technical details section with every alert value raw and a
  `RawFieldsSection` of every intent extra (manifest section 14).
- **Lock: dots = max(4, entered).** `pinDotCount` grows with the digits typed from four placeholders; it never shows the
  configured PIN length (the duress PIN may have another length). The row is one semantics node, "n digits entered".
- **Lock: wrong PIN.** `HapticFeedbackConstants.REJECT` (`LONG_PRESS` below API 30) every time, the entry clears, a polite
  live-region error line, and a short shake read only in `graphicsLayer` (skipped with reduced motion).
- **Lock: two panes in landscape.** `lockScreenLayout`: wider than tall and under 600dp tall splits into header | pad, each
  pane scrolling; key size follows the free height (64-80dp portrait, 48-80dp two-pane, never under the touch target).
- **Lock: no advanced content.** The lock screen is pre-authentication and shows nothing technical in either mode; App lock
  settings carry the Technical details.

### Advanced mode

There is one app-wide Advanced mode switch, persisted in a multi-process DataStore
(`DetectionSettingsRepository.advancedMode`) and provided once near the root by `ProvideAdvancedMode`. Any
composable reads it with `LocalAdvancedMode.current`; no ViewModel is needed.

- Simple mode (default) shows the designs as drawn: plain language, curated fields.
- Advanced mode is a strict superset: everything simple mode shows, plus identifiers, raw values and diagnostics.
- Advanced-only content goes in a `TechnicalDetailsSection` on the screen it belongs to (collapsed by default in
  both modes), built from `KeyValueRow`s.
- `TechnicalDetailsSection` and `RawFieldsSection` **never filter unknown keys**. End a technical section with a
  `RawFieldsSection` whose `excludeKeys` lists only the keys that already have a bespoke row on the same screen;
  every other key, including nulls and empty collections, is rendered.
- In list rows (`DetectionRow`), advanced mode adds the identifier (MAC / SSID / cell id), measured signal and
  analysis state.

## Navigation

Destinations are the sealed `Route` in `ui/navigation/Route.kt` (navigation-compose 2.8 type-safe routes,
`@Serializable` objects and data classes). `ui/navigation/AppNavHost.kt` declares the graph and
`NavTransitions.kt` the shared-axis transitions (`DesignTokens.Motion.standard`). Navigate with
`navController.navigate(Route.Settings)`, never a string. Each route keeps its old string as `legacyName`, used
only by the debug screenshot automation (`pending_route`), `OemFeatureFlags.isRouteEnabled` and logs. OEM feature
flags remove whole destinations.

- Tab graph `Route.Main`: `Home` (start), `Detections`, `Nearby`, `Map`, inside the tab scaffold with `FlockBottomBar`.
- Pushed full screen (no bottom bar): `Route.DetectionDetail(id)` and every settings or sensor screen. Notification deep
  links pass the detection id to `DetectionDetail`; details stack.
- Sensor screens (all `SensorScreen`): `Route.Cellular`, `Route.WifiSecurity`, `Route.Bluetooth`, `Route.SatelliteDetection`
  (`Route.Gnss` opens it on the GNSS tab), `Route.UltrasonicDetection`, `Route.RfDetection`; `Route.Flipper` opens the RF
  screen on its Flipper tab. Cellular pushes `Route.CellInfo`, `Route.CellTimeline` and `Route.CellTower(cellId)`.
- Settings: hub `Route.Settings`; pages `Route.Protection` (the legacy `Route.DetectionSettings` opens the same page) ->
  `Route.ProtectionSensor(sensor)`, `Route.Automation`, `Route.AlertCustomization`, `Route.BackgroundScanning`,
  `Route.Developer`, `Route.EspSniffer` (`ESP32_SNIFFER_ENABLED`), plus the existing settings routes.
- `MainViewModel` is scoped to the `Route.Main` entry and shared; never build one per destination or per list item.

Dark and light:

- The app ships **dark only**. `FlockYouTheme(darkTheme = true)` is the default and what every screen uses.
- Dark colours are also written to Android colour resources (`res/values/colors.xml` for the names that were
  already there, `res/values/design_tokens_colors.xml` for the rest) and the dark theme reads them through
  `colorResource`, so an OEM build can still override a colour in its own `colors.xml`.
- The light set is complete and contrast-checked. It is used by `@Preview`s and by the cards; passing
  `darkTheme = false` to `FlockYouTheme` selects it. There is no user-facing switch yet.

## Changing something

1. Edit `tokens/tokens.json` (a value, a new token, a new contrast pair), or a card in `src/cards/`, or `src/base.css`.
2. Run `python3 scripts/design_tokens.py` (or `make design-tokens`).
3. A new token also needs a field in `ui/theme/FlockTokens.kt` (and, for a dark colour, a `colorResource` line
   in `Theme.kt`) so Compose can reach it.
4. Commit `tokens.json` together with everything the script rewrote.

Adding a card: create `src/cards/<name>.html` starting with

```html
<!-- card
group: Components
title: My component
description: MyComponent(...) in ui/components/MyComponent.kt. One sentence on when to use it.
-->
```

followed by the card body. The body is rendered twice, inside a dark and a light panel, so it must take every
colour from `--fy-*` variables (the `sev-*`, `proto-*`, `tone-*` and `sig-*` helper classes set them up).
Icons are written `{{icon:name}}` or `{{icon:name sm}}` and come from `src/icons.json`.

## What keeps code and library from drifting

| Check | Where | Catches |
|---|---|---|
| `python3 scripts/design_tokens.py --check` | `.github/workflows/design-tokens.yml`, `make design-check` | any generated file (Kotlin, colour XML, CSS, cards) not matching `tokens.json`; orphaned cards; literal colours in `src/`; failed contrast pairs |
| `DesignTokensParityTest` | `./gradlew testSideloadDebugUnitTest` (already in CI) | Kotlin constants, Android colour resources, `tokens.css` and the cards' embedded CSS differing from `tokens.json`; cards missing the `@dsCard` line or loading anything external. Written independently of the Python script. |
| `DesignTokensContrastTest` | same | WCAG AA for every pair under `contrast.pairs`, light and dark, computed from the Kotlin constants |
| `ComponentContrastTest` | same | WCAG AA for the foreground/background pairs each shared component actually draws (ThreatBadge, DetectionRow, KeyValueRow, ExpandableSection, StatusChip, SensorTile, FlockTopBar, SliderRow ...), light and dark |
| `ThemeAliasRemovalTest` | same | `AppColors` and the deprecated colour aliases reappearing under `ui/` |
| `SeverityPresentationTest` | same | every threat level has its own glyph and label (severity is never colour alone) |

Limits worth knowing: the token values cannot drift, but the cards' *structure* (padding, which type style a
title uses) is hand-written in `src/base.css` and the fragments to mirror the composables. When a shared
composable's layout changes, update its card in the same change; `ADOPTION.md` lists the pairs.

## Accessibility baseline

The baseline every screen meets (Phase 6 TalkBack pass). The helpers are in `ui/components/Accessibility.kt`; the
spoken text they build is unit-tested (`AccessibilityTextTest`, `CoreComponentSemanticsTest`, `SensorSemanticsTest`,
`MainTabsSemanticsTest`, `MapSemanticsTest`).

- **Contrast**: text 4.5:1, non-text 3:1, in both themes, enforced by test.
- **Colour is never the only signal.** Severity = colour + glyph + word (`ThreatBadge`, `FindingCard`); status =
  colour + word (`StatusChip`); a severity stripe or a coloured dot always has its level or state in the spoken
  description (`threatLevelContentDescription`, "Threat level: High"). Signal is spoken as value and category
  (`signalContentDescription`: "Signal -72 dBm, Weak", "Signal unknown").
- **Roles and action labels**: everything clickable that is not a Material button says what it is and what a
  double-tap does: `Modifier.accessibleClickable(onClickLabel = "open details", role = Role.Button)`. Tabs are
  selectable with `Role.Tab`, segments are single-choice selectables (`Role.RadioButton`) inside a
  `selectableGroup`; a row with a switch or checkbox is one node,
  `Modifier.accessibleToggleable(checked, role = Role.Switch)` on the row and `onCheckedChange = null` on the control.
- **State descriptions**: state shown by colour, icon or position is spoken: `stateDescriptionSemantics("Paused in
  device idle")`, `expandableSemantics(expanded)` ("Expanded" / "Collapsed") on the header of an
  `ExpandableSection` / Technical details, `onOffStateDescription`.
- **Touch targets** at least 48dp (`FlockTheme.sizes.touchTarget`, `Modifier.minTouchTarget()` around small icons);
  settings rows at least 56dp.
- **Headings**: section titles are headings (`SectionHeader`, `Modifier.headingSemantics()`), so TalkBack users
  can jump between sections, including to "Technical details" in advanced mode.
- **One node per row**: a list row (`DetectionRow`, sensor rows, `KeyValueRow` "label: value") merges its children
  and speaks one description containing everything it draws, in reading order; in advanced mode that includes the
  identifiers it shows.
- **Swipe is never the only path**: swipe actions are also TalkBack custom actions
  (`Modifier.swipeActionsSemantics(listOf("Mark reviewed" to ..., "Mark false positive" to ...))`) on the focused
  row node; the row also opens the detail on a tap, where the "It's fine" / "Concerning" bar gives the verdict as buttons.
- **Live regions** for things that change by themselves and matter (an error appearing, an alert banner, scan
  state).
- Type is sp and follows the system font scale; titles wrap or ellipsize, they do not push other content off.
- Animation is decorative; nothing is conveyed by motion alone, and loops stop with reduced motion.

## Performance

Targets and tools of the Phase 6 performance work. Details in `baselineprofile/README.md`.

- **Baseline Profile**: generated by `:baselineprofile` (`BaselineProfileGenerator`: cold start, Detections fling and
  detail, Nearby, Map pan) into `app/src/main/generated/baselineProfiles`, one profile for all three flavors,
  installed on sideload installs by `androidx.profileinstaller`. `make baseline-profile` (device needed).
- **Macrobenchmarks**: `StartupBenchmark` (cold start), `DetectionsScrollBenchmark` (fling the Detections list, 300
  seeded detections) and `MapPanBenchmark` (drag the map). Target: **under 5% janky frames** for the scroll and the
  pan on a physical mid-range device; emulator numbers are not representative. `make benchmark`. Only the sideload
  flavor is benchmarked. The benchmarks find nodes by the tags in `ui/components/UiTestTags.kt`; do not rename one.
- **Stability**: `app/compose_stability.conf` marks `kotlin.collections.*` and `java.time.*` stable (every UI state
  flow emits new collection instances; never mutate one after emitting it). UI models passed to composables are
  `@Immutable` data classes; `StateFlow` is never passed into a composable. Check skippability with
  `make compose-reports` (`app/build/compose_compiler/`).
- **Jank rules** (also in `ADOPTION.md`):
  - `collectAsStateWithLifecycle` only; a screen collects only the flows it shows.
  - No filtering, sorting or grouping in composition: build lists in the ViewModel off the main thread.
  - Every lazy list item has a stable `key` and a `contentType`; no `hiltViewModel()` per item.
  - Infinite animations run only while active and are read only in `graphicsLayer {}` / `drawBehind {}`
    (`rememberPulse`, `rememberSweepDegrees` in `ui/components/Motion.kt`).
  - Sliders keep local state while dragging and persist in `onValueChangeFinished`.
  - Expensive text (spoken summaries, formatted dates) is built in `remember(keys)` or in the row model, not on
    every recomposition.
