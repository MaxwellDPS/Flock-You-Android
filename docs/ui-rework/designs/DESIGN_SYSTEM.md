> **Status:** copy of the claude.ai design-system page taken for the UI rework. `project/...` paths belong to that page, not to this repository. The maintained version is `design-system/README.md`.

Flock You is an Android app that detects nearby surveillance equipment, trackers and cell-site simulators, entirely on the device. Its line is "Watch the Watchers". The interface is tactical, calm and legible at a glance: near-black surfaces, one neon-green signal colour, one severity scale.

## Principles

- **Severity first.** The most dangerous thing on screen is the easiest to see. Use the one severity scale and the one badge (`ThreatBadge`) everywhere.
- **Never colour alone.** Pair every severity with its glyph and its word; pair every status with a word. The system has to work in greyscale.
- **Dark by default.** Build for the `dark` theme: it is the only theme the app ships. The `light` theme is complete and contrast-checked, and is used for previews.
- **Plain words, exact data.** Write sentences for people and set identifiers (MAC, SSID, cell ID, dBm) in the mono styles.

## Content

- Say what was seen and how sure the app is. No alarm, no exclamation marks, no emoji in running copy.
  - Do: "Possible cell-site simulator. Your phone was moved from 5G to 2G while you were not moving."
  - Don't: "DANGER!!! You are being tracked by the government!"
- Address the reader as "you" and "your phone".
- Severity words are upper case and fixed: CRITICAL, HIGH, MEDIUM, LOW, INFO. Do not invent others.
- Buttons and titles are sentence case. Detection action labels are short: "It's fine", "Concerning", "Share".
- Units stay attached to their value: `-67 dBm`, `5G`, `2G`.

## Colour

- Screens sit on `fy-background`; cards, sheets, dialogs and settings groups on `fy-surface`; insets and tracks on `fy-surface-variant`. Separate surfaces by these steps before reaching for a shadow.
- Body text is `fy-on-surface`; secondary text and metadata are `fy-on-surface-variant`. Both read on all three surfaces.
- `fy-primary` means scanning and the positive action. Use one filled `fy-primary` button per screen region, with `fy-on-primary` text.
- `fy-error` is for destructive actions and failures only. Severity never uses `fy-error`: it uses the threat scale.
- The threat scale has four roles per level (`critical`, `high`, `medium`, `low`, `info`):
  - `fy-threat-<level>-accent` for stripes, icons and chart marks (3:1 on the surfaces). Not for text.
  - `fy-threat-<level>-text` for coloured text such as the threat score (4.5:1 on the surfaces).
  - `fy-threat-<level>-container` with `fy-threat-<level>-on-container` for badges, icon tiles and banners.
- Each detection protocol has one hue, `fy-protocol-*`, always shown with the protocol's icon and name.
- `fy-status-*`, `fy-signal-*` and `fy-network-*` colour subsystem state, signal strength and network generation. Always add the word or the value.
- A chip background is its own colour at `fy-opacity-tint` over `fy-surface`. Do not pick a separate chip background colour.
- Use no colour that is not a token.

## Type

- One family, IBM Plex Sans, in the Material 3 scale: `t-display-*`, `t-headline-*`, `t-title-*`, `t-body-*`, `t-label-*`.
- Set identifiers and measurements in `t-data-medium` or `t-data-small`, which use IBM Plex Mono.
- Both fonts ship in the app as TTFs under `res/font` (SIL OFL 1.1). They are never downloaded at runtime.
- Card titles are `t-title-small` or `t-title-medium`; default copy is `t-body-medium`; supporting text is `t-body-small`; badges and metadata are `t-label-small`.
- Sizes follow the system font scale. Let titles wrap to two lines or ellipsize; never give a text container a fixed height.

## Spacing, shape and elevation

- Spacing is the `fy-space-*` scale. Screen edges, card padding and row padding are `fy-space-lg`; related elements sit `fy-space-sm` apart; sections `fy-space-xl` apart.
- Corners are the `fy-radius-*` scale: badges `fy-radius-xs`, chips `fy-radius-sm`, cards `fy-radius-md`, banners `fy-radius-lg`, sheets and dialogs `fy-radius-xl`, pills and dots `fy-radius-full`.
- Every interactive element is at least `fy-size-touch-target` in both directions; a settings row is at least `fy-size-row-min-height` tall.
- Shadows are `fy-elevation-level0` to `fy-elevation-level4` and are a secondary cue. Cards are flat or `fy-elevation-level1`; dialogs and the FAB are `fy-elevation-level3`.

## Motion

Animation is decorative. State is always readable without it, and every animation stops under reduced motion. Durations, in milliseconds:

| Duration | ms | Use |
|---|---|---|
| `motion.fast` | 150 | State layers, chip selection, icon swaps. |
| `motion.standard` | 300 | Expand / collapse, fades. |
| `motion.emphasized` | 500 | Sheets, screen transitions. |
| `motion.pulse` | 1000 | Active-threat pulse (half cycle). |
| `motion.sweep` | 2000 | Radar sweep (one revolution). |

## Iconography

- The app uses Material Icons, filled, from Compose `material-icons-extended`. No icon files ship with this system.
- The glyphs in the component previews are inline stand-ins drawn for the previews. The `Iconography` component lists each one with the Material icon name the app uses; take the real icon from Material Icons.
- Severity glyphs are fixed: CRITICAL `Dangerous`, HIGH `Warning`, MEDIUM `Error`, LOW `Info`, INFO `Info` (outlined).
- Icon sizes are `fy-size-icon-xs` to `fy-size-icon-xl`. Icons take the colour of the text beside them.
- There is no logo file. Set the name "Flock You" in plain type.

## Accessibility

- Text is 4.5:1 and meaningful graphics 3:1 on the surfaces their usage notes name, in both themes. The pairs are tested in the code.
- Severity is colour, glyph and word. Status is colour and word.
- Nothing is conveyed by motion alone.

## Building in Compose

The app is Jetpack Compose with Material 3. Read tokens through the theme, never as literals:

| Token | Compose |
|---|---|
| `fy-primary`, `fy-surface`, other scheme roles | `MaterialTheme.colorScheme.primary`, `.surface`, ... |
| `fy-threat-<level>-accent`, `-text`, `-container`, `-on-container` | `level.toColor()`, `level.toTextColor()`, `level.toContainerColor()`, `level.toOnContainerColor()` |
| `fy-protocol-*` | `protocol.toColor()` |
| `fy-status-*`, `fy-signal-*`, `fy-network-*` | `FlockTheme.colors` |
| `t-title-small` and the other Material styles | `MaterialTheme.typography.titleSmall` |
| `t-data-medium`, `t-data-small` | `FlockTheme.typography.dataMedium`, `.dataSmall` |
| `fy-space-lg` | `FlockTheme.spacing.lg` |
| `fy-radius-md` | `FlockTheme.shapes.md` |
| `fy-elevation-level1` | `FlockTheme.elevation.level1` |
| `fy-size-touch-target` | `FlockTheme.sizes.touchTarget` |
| `fy-opacity-tint` | `FlockTheme.opacity.tint`, `Color.tintedContainer()` |
| motion durations | `FlockTheme.motion.standard` |

Compare threat levels with `ThreatLevel.severity`, never with `ordinal`.

## Files

- `project/tokens.json` holds every token; `project/tokens.css` declares each as `--<name>` for the `dark` and `light` themes.
- `project/components/bundle.css` styles the component previews. They are static HTML renditions of the Compose components, not a runtime library: there is no script bundle.
- Each `project/components/<Name>/README.md` names the composable and the Kotlin file it mirrors.

## Not synced

- Motion durations are listed above only: the token format has no motion family.
- Elevation is a dp value in the app. The `fy-elevation-*` shadows are its CSS rendition.
- Fonts are not copied here: the app bundles IBM Plex Sans and IBM Plex Mono, and the previews name them first in the font stack with system fallbacks. There is no web-font import.
- Icons are Material Icons and are not copied here.
- Components are static previews; the Compose source stays in the app repository.
