package com.flockyou.ui.components

import com.flockyou.ui.theme.DesignTokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * WCAG 2.x contrast of the foreground / background token pairs that the shared components in
 * `ui/components` actually draw, in both [DesignTokens.DarkColors] and [DesignTokens.LightColors].
 *
 * DesignTokensContrastTest checks the token matrix declared in tokens.json; this test checks the pairs each
 * component uses, read from its source. When a component changes which colour it draws on which surface,
 * update its entry here.
 *
 * Thresholds: 4.5:1 for text, 3:1 for icons, stripes and other non-text marks. Never lower a threshold to make
 * a case pass: fix the token or the component.
 *
 * Case names follow "Component: role fg on bg (mode)".
 */
@RunWith(Parameterized::class)
class ComponentContrastTest(
    private val name: String,
    private val fg: Long,
    private val bg: Long,
    private val min: Double
) {

    @Test
    fun meetsWcagMinimum() {
        val ratio = contrast(fg, bg)
        assertTrue(
            "$name = ${"%.2f".format(ratio)}:1, needs $min:1 " +
                "(fg #${hex(fg)}, bg #${hex(bg)}). Fix the token or the component, do not lower the threshold.",
            ratio >= min
        )
    }

    /** The colour roles the components read, for one theme. */
    private data class Palette(
        val mode: String,
        val background: Long,
        val onBackground: Long,
        val surface: Long,
        val onSurface: Long,
        val surfaceVariant: Long,
        val onSurfaceVariant: Long,
        val primary: Long,
        val onPrimary: Long,
        val primaryContainer: Long,
        val onPrimaryContainer: Long,
        val secondaryContainer: Long,
        val onSecondaryContainer: Long,
        val outline: Long,
        /** level name to (accent, text, container, onContainer). */
        val threat: Map<String, List<Long>>,
        /** protocol name to hue. */
        val protocol: Map<String, Long>,
        /** StatusTone name to colour (see StatusTone.color() in SeverityComponents.kt). */
        val status: Map<String, Long>,
        val signal: Map<String, Long>,
        /** Network generation colours (fy-network-*), e.g. the sensor history strip bars. */
        val network: Map<String, Long>
    )

    companion object {
        private const val TEXT = 4.5
        private const val NON_TEXT = 3.0

        private val dark = DesignTokens.DarkColors.run {
            Palette(
                mode = "dark",
                background = background,
                onBackground = onBackground,
                surface = surface,
                onSurface = onSurface,
                surfaceVariant = surfaceVariant,
                onSurfaceVariant = onSurfaceVariant,
                primary = primary,
                onPrimary = onPrimary,
                primaryContainer = primaryContainer,
                onPrimaryContainer = onPrimaryContainer,
                secondaryContainer = secondaryContainer,
                onSecondaryContainer = onSecondaryContainer,
                outline = outline,
                threat = mapOf(
                    "CRITICAL" to listOf(threatCriticalAccent, threatCriticalText, threatCriticalContainer, threatCriticalOnContainer),
                    "HIGH" to listOf(threatHighAccent, threatHighText, threatHighContainer, threatHighOnContainer),
                    "MEDIUM" to listOf(threatMediumAccent, threatMediumText, threatMediumContainer, threatMediumOnContainer),
                    "LOW" to listOf(threatLowAccent, threatLowText, threatLowContainer, threatLowOnContainer),
                    "INFO" to listOf(threatInfoAccent, threatInfoText, threatInfoContainer, threatInfoOnContainer)
                ),
                protocol = mapOf(
                    "WIFI" to protocolWifi, "BLUETOOTH_LE" to protocolBluetoothLe, "CELLULAR" to protocolCellular,
                    "SATELLITE" to protocolSatellite, "GNSS" to protocolGnss, "AUDIO" to protocolAudio, "RF" to protocolRf
                ),
                status = mapOf(
                    "ACTIVE" to statusActive, "WARNING" to statusWarning, "ERROR" to statusError,
                    "DISABLED" to statusDisabled, "INACTIVE" to statusInactive, "INFO" to threatInfoText,
                    "PAUSED" to statusWarning
                ),
                signal = mapOf(
                    "EXCELLENT" to signalExcellent, "GOOD" to signalGood, "MEDIUM" to signalMedium,
                    "WEAK" to signalWeak, "VERY_WEAK" to signalVeryWeak, "UNKNOWN" to signalUnknown
                ),
                network = mapOf("5G" to networkGen5, "4G" to networkGen4, "3G" to networkGen3, "2G" to networkGen2)
            )
        }

        private val light = DesignTokens.LightColors.run {
            Palette(
                mode = "light",
                background = background,
                onBackground = onBackground,
                surface = surface,
                onSurface = onSurface,
                surfaceVariant = surfaceVariant,
                onSurfaceVariant = onSurfaceVariant,
                primary = primary,
                onPrimary = onPrimary,
                primaryContainer = primaryContainer,
                onPrimaryContainer = onPrimaryContainer,
                secondaryContainer = secondaryContainer,
                onSecondaryContainer = onSecondaryContainer,
                outline = outline,
                threat = mapOf(
                    "CRITICAL" to listOf(threatCriticalAccent, threatCriticalText, threatCriticalContainer, threatCriticalOnContainer),
                    "HIGH" to listOf(threatHighAccent, threatHighText, threatHighContainer, threatHighOnContainer),
                    "MEDIUM" to listOf(threatMediumAccent, threatMediumText, threatMediumContainer, threatMediumOnContainer),
                    "LOW" to listOf(threatLowAccent, threatLowText, threatLowContainer, threatLowOnContainer),
                    "INFO" to listOf(threatInfoAccent, threatInfoText, threatInfoContainer, threatInfoOnContainer)
                ),
                protocol = mapOf(
                    "WIFI" to protocolWifi, "BLUETOOTH_LE" to protocolBluetoothLe, "CELLULAR" to protocolCellular,
                    "SATELLITE" to protocolSatellite, "GNSS" to protocolGnss, "AUDIO" to protocolAudio, "RF" to protocolRf
                ),
                status = mapOf(
                    "ACTIVE" to statusActive, "WARNING" to statusWarning, "ERROR" to statusError,
                    "DISABLED" to statusDisabled, "INACTIVE" to statusInactive, "INFO" to threatInfoText,
                    "PAUSED" to statusWarning
                ),
                signal = mapOf(
                    "EXCELLENT" to signalExcellent, "GOOD" to signalGood, "MEDIUM" to signalMedium,
                    "WEAK" to signalWeak, "VERY_WEAK" to signalVeryWeak, "UNKNOWN" to signalUnknown
                ),
                network = mapOf("5G" to networkGen5, "4G" to networkGen4, "3G" to networkGen3, "2G" to networkGen2)
            )
        }

        private fun channel(value: Long): Double {
            val c = value / 255.0
            return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        }

        internal fun luminance(argb: Long): Double =
            0.2126 * channel(argb shr 16 and 0xFF) + 0.7152 * channel(argb shr 8 and 0xFF) + 0.0722 * channel(argb and 0xFF)

        internal fun contrast(a: Long, b: Long): Double {
            val la = luminance(a)
            val lb = luminance(b)
            return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
        }

        /** [fg] at [alpha] composited over opaque [bg] (Color.tintedContainer() in FlockTokens.kt). */
        internal fun blend(fg: Long, bg: Long, alpha: Double): Long {
            fun mix(shift: Int): Long {
                val f = (fg shr shift and 0xFF).toDouble()
                val b = (bg shr shift and 0xFF).toDouble()
                return (f * alpha + b * (1 - alpha)).roundToInt().toLong()
            }
            return 0xFF000000L or (mix(16) shl 16) or (mix(8) shl 8) or mix(0)
        }

        private fun hex(argb: Long) = "%06X".format(argb and 0xFFFFFF)

        private fun tint(color: Long, p: Palette) = blend(color, p.surface, DesignTokens.Opacity.tint.toDouble())

        private fun cases(p: Palette): List<Array<Any>> = buildList {
            fun add(name: String, fg: Long, bg: Long, min: Double) {
                add(arrayOf<Any>("$name (${p.mode})", fg, bg, min))
            }

            // ThreatBadge.kt: glyph + labelSmall text in onContainer on the opaque container.
            p.threat.forEach { (level, c) ->
                add("ThreatBadge: $level label onContainer on container", c[3], c[2], TEXT)
            }

            // DetectionRow.kt
            add("DetectionRow: title onSurface on surface", p.onSurface, p.surface, TEXT)
            add("DetectionRow: subtitle/meta/time onSurfaceVariant on surface", p.onSurfaceVariant, p.surface, TEXT)
            add("DetectionRow: advanced mono line onSurfaceVariant on surface", p.onSurfaceVariant, p.surface, TEXT)
            p.threat.forEach { (level, c) ->
                add("DetectionRow: $level severity stripe accent on surface", c[0], p.surface, NON_TEXT)
            }
            p.protocol.forEach { (protocol, hue) ->
                add("DetectionRow: $protocol tile icon on surfaceVariant", hue, p.surfaceVariant, NON_TEXT)
                add("DetectionRow: $protocol advanced line icon on surface", hue, p.surface, NON_TEXT)
            }
            add("DetectionRow: note and AI icons primary on surface", p.primary, p.surface, NON_TEXT)
            p.signal.forEach { (strength, color) ->
                add("SignalIndicator: $strength label on surface", color, p.surface, TEXT)
            }

            // KeyValueRow.kt: label bodySmall onSurfaceVariant, value onSurface; used on both surfaces.
            for ((bgName, bg) in listOf("surface" to p.surface, "surfaceVariant" to p.surfaceVariant)) {
                add("KeyValueRow: label onSurfaceVariant on $bgName", p.onSurfaceVariant, bg, TEXT)
                add("KeyValueRow: value onSurface on $bgName", p.onSurface, bg, TEXT)
            }
            p.threat.forEach { (level, c) ->
                add("KeyValueRow: $level emphasis value threat text on surface", c[1], p.surface, TEXT)
            }

            // ExpandableSection.kt (and TechnicalDetailsSection / RawFieldsSection, which use it).
            add("ExpandableSection: header title onSurface on surface", p.onSurface, p.surface, TEXT)
            add("ExpandableSection: summary onSurfaceVariant on surface", p.onSurfaceVariant, p.surface, TEXT)
            add("ExpandableSection: leading/chevron icon onSurfaceVariant on surface", p.onSurfaceVariant, p.surface, NON_TEXT)
            add("ExpandableSection: count chip onSurfaceVariant on surfaceVariant", p.onSurfaceVariant, p.surfaceVariant, TEXT)

            // SeverityComponents.kt StatusChip: dot/icon and bold labelSmall in the tone colour on its tint.
            p.status.forEach { (tone, color) ->
                add("StatusChip: $tone label on tinted container", color, tint(color, p), TEXT)
            }
            // ProtocolChip shares SemanticChip.
            p.protocol.forEach { (protocol, hue) ->
                add("ProtocolChip: $protocol label on tinted container", hue, tint(hue, p), TEXT)
            }

            // SensorTile.kt
            add("SensorTile: name onSurface on surface", p.onSurface, p.surface, TEXT)
            add("SensorTile: default state onSurfaceVariant on surface", p.onSurfaceVariant, p.surface, TEXT)
            add("SensorTile: advanced detail onSurfaceVariant on surface", p.onSurfaceVariant, p.surface, TEXT)
            for (tone in listOf("WARNING", "ERROR", "PAUSED")) {
                add("SensorTile: $tone state on surface", p.status.getValue(tone), p.surface, TEXT)
            }
            p.threat.forEach { (level, c) ->
                add("SensorTile: $level state threat text on surface", c[1], p.surface, TEXT)
            }
            p.protocol.forEach { (protocol, hue) ->
                add("SensorTile: $protocol hue square on surface", hue, p.surface, NON_TEXT)
            }
            add("SensorTile: service health hue statusActive on surface", p.status.getValue("ACTIVE"), p.surface, NON_TEXT)

            // FlockTopBar.kt: container background; title and back icon onBackground, actions onSurfaceVariant.
            add("FlockTopBar: title onSurface on background", p.onSurface, p.background, TEXT)
            add("FlockTopBar: title onBackground on background", p.onBackground, p.background, TEXT)
            add("FlockTopBar: action icons onSurfaceVariant on background", p.onSurfaceVariant, p.background, NON_TEXT)
            add("FlockTopBar: scrolled title onBackground on surface", p.onBackground, p.surface, TEXT)
            p.protocol.forEach { (protocol, hue) ->
                add("FlockTopBar: $protocol hue square on background", hue, p.background, NON_TEXT)
            }

            // SliderRow.kt: title onSurface, subtitle onSurfaceVariant, value dataMedium in primary.
            add("SliderRow: title onSurface on surface", p.onSurface, p.surface, TEXT)
            add("SliderRow: subtitle onSurfaceVariant on surface", p.onSurfaceVariant, p.surface, TEXT)
            add("SliderRow: value primary on surface", p.primary, p.surface, TEXT)
            add("SliderRow: value onSurface on surface", p.onSurface, p.surface, TEXT)

            // SettingsRows.kt / CommonComponents.kt SectionHeader.
            add("SettingsRow: title onSurface on surface", p.onSurface, p.surface, TEXT)
            add("SettingsRow: subtitle onSurfaceVariant on surface", p.onSurfaceVariant, p.surface, TEXT)
            add("SettingsRow: leading icon primary on surface", p.primary, p.surface, NON_TEXT)
            add("SectionHeader: title primary on background", p.primary, p.background, TEXT)

            // SettingsRows.kt SettingsNavRow: chevron onSurfaceVariant; the flag is a StatusChip in the ERROR tone.
            add("SettingsNavRow: title onSurface on surface", p.onSurface, p.surface, TEXT)
            add("SettingsNavRow: subtitle onSurfaceVariant on surface", p.onSurfaceVariant, p.surface, TEXT)
            add("SettingsNavRow: chevron onSurfaceVariant on surface", p.onSurfaceVariant, p.surface, NON_TEXT)
            add("SettingsNavRow: flag chip label statusError on its tint", p.status.getValue("ERROR"), tint(p.status.getValue("ERROR"), p), TEXT)

            // settings/SettingsSelectionRows.kt PresetOptionCard: selected = surface with primary border, unselected =
            // transparent (screen background) with an outlineVariant hairline; the radio ring marks the boundary.
            for ((bgName, bg) in listOf("surface" to p.surface, "background" to p.background)) {
                add("PresetOptionCard: title onSurface on $bgName", p.onSurface, bg, TEXT)
                add("PresetOptionCard: description onSurfaceVariant on $bgName", p.onSurfaceVariant, bg, TEXT)
            }
            add("PresetOptionCard: selected border primary on background", p.primary, p.background, NON_TEXT)
            add("PresetOptionCard: selected border primary on surface", p.primary, p.surface, NON_TEXT)
            add("PresetOptionCard: selected radio primary on surface", p.primary, p.surface, NON_TEXT)
            add("PresetOptionCard: unselected radio ring onSurfaceVariant on background", p.onSurfaceVariant, p.background, NON_TEXT)

            // settings/SensorSettingsRows.kt: hue square, name, subtitle on the Sensors card surface.
            p.protocol.forEach { (protocol, hue) ->
                add("SensorSettingsRow: $protocol hue square on surface", hue, p.surface, NON_TEXT)
            }
            add("SensorSettingsRow: name onSurface on surface", p.onSurface, p.surface, TEXT)
            add("SensorSettingsRow: subtitle onSurfaceVariant on surface", p.onSurfaceVariant, p.surface, TEXT)
            add("SettingsLinkRow: link primary on surface", p.primary, p.surface, TEXT)
            add("SensitivitySlider: title onSurface on surface", p.onSurface, p.surface, TEXT)
            add("SensitivitySlider: under-labels onSurfaceVariant on surface", p.onSurfaceVariant, p.surface, TEXT)
            add("SensitivitySlider: advanced value primary on surface", p.primary, p.surface, TEXT)

            // settings/SettingsSearchField.kt: OutlinedTextField on the screen background; footer on background.
            add("SettingsSearchField: input onSurface on background", p.onSurface, p.background, TEXT)
            add("SettingsSearchField: placeholder onSurfaceVariant on background", p.onSurfaceVariant, p.background, TEXT)
            add("SettingsSearchField: search/clear icons onSurfaceVariant on background", p.onSurfaceVariant, p.background, NON_TEXT)
            add("SettingsSearchField: border outline on background", p.outline, p.background, NON_TEXT)
            add("SettingsSearchField: focused border primary on background", p.primary, p.background, NON_TEXT)
            add("SettingsFooter: text onSurfaceVariant on background", p.onSurfaceVariant, p.background, TEXT)

            // FlockBottomBar.kt (ui/navigation): container surface; selected icon onPrimaryContainer on the
            // primaryContainer indicator; selected label onSurface; unselected icon and label onSurfaceVariant.
            // The review badge is threat-high accent with background-coloured bold text, drawn over the bar.
            add("FlockBottomBar: selected icon onPrimaryContainer on primaryContainer", p.onPrimaryContainer, p.primaryContainer, NON_TEXT)
            add("FlockBottomBar: selected label onSurface on surface", p.onSurface, p.surface, TEXT)
            add("FlockBottomBar: unselected label onSurfaceVariant on surface", p.onSurfaceVariant, p.surface, TEXT)
            add("FlockBottomBar: unselected icon onSurfaceVariant on surface", p.onSurfaceVariant, p.surface, NON_TEXT)
            add("FlockBottomBar: badge count background on HIGH accent", p.background, p.threat.getValue("HIGH")[0], TEXT)
            add("FlockBottomBar: badge HIGH accent on surface", p.threat.getValue("HIGH")[0], p.surface, NON_TEXT)

            // SwipeableDetectionRow.kt: icon + word on the revealed swipe backgrounds.
            add("SwipeableDetectionRow: reviewed label onPrimaryContainer on primaryContainer", p.onPrimaryContainer, p.primaryContainer, TEXT)
            add("SwipeableDetectionRow: reviewed icon onPrimaryContainer on primaryContainer", p.onPrimaryContainer, p.primaryContainer, NON_TEXT)
            add("SwipeableDetectionRow: safe label onSurfaceVariant on surfaceVariant", p.onSurfaceVariant, p.surfaceVariant, TEXT)
            add("SwipeableDetectionRow: safe icon onSurfaceVariant on surfaceVariant", p.onSurfaceVariant, p.surfaceVariant, NON_TEXT)

            // FilterChipMenu.kt: chips sit on the screen background (and on surface in sheets).
            for ((bgName, bg) in listOf("background" to p.background, "surface" to p.surface)) {
                add("FilterChipMenu: unselected label onSurface on $bgName", p.onSurface, bg, TEXT)
                add("FilterChipMenu: unselected icon onSurfaceVariant on $bgName", p.onSurfaceVariant, bg, NON_TEXT)
                add("FilterChipMenu: unselected border outline on $bgName", p.outline, bg, NON_TEXT)
            }
            add("FilterChipMenu: selected label onSecondaryContainer on secondaryContainer", p.onSecondaryContainer, p.secondaryContainer, TEXT)
            add("FilterChipMenu: selected icon onSecondaryContainer on secondaryContainer", p.onSecondaryContainer, p.secondaryContainer, NON_TEXT)
            add("FilterChipMenu: menu item onSurface on surface", p.onSurface, p.surface, TEXT)
            add("FilterChipMenu: menu check primary on surface", p.primary, p.surface, NON_TEXT)
            add("FilterChipMenu: menu clear icon onSurfaceVariant on surface", p.onSurfaceVariant, p.surface, NON_TEXT)

            // CountSegmentedRow.kt: on the screen background; label and mono count share the content colour.
            add("CountSegmentedRow: selected label onSecondaryContainer on secondaryContainer", p.onSecondaryContainer, p.secondaryContainer, TEXT)
            add("CountSegmentedRow: selected icon onSecondaryContainer on secondaryContainer", p.onSecondaryContainer, p.secondaryContainer, NON_TEXT)
            add("CountSegmentedRow: unselected label onSurface on background", p.onSurface, p.background, TEXT)
            add("CountSegmentedRow: unselected icon onSurface on background", p.onSurface, p.background, NON_TEXT)
            add("CountSegmentedRow: border outline on background", p.outline, p.background, NON_TEXT)

            // sensor/SensorScreen.kt: status pill is a StatusChip (tone on its tint); tabs and the On/Off label sit on
            // the background.
            p.status.forEach { (tone, color) ->
                add("SensorScreen: $tone status pill on tinted container", color, tint(color, p), TEXT)
            }
            add("SensorScreen: selected tab primary on background", p.primary, p.background, TEXT)
            add("SensorScreen: unselected tab onSurfaceVariant on background", p.onSurfaceVariant, p.background, TEXT)
            add("SensorScreen: switch state label onSurfaceVariant on background", p.onSurfaceVariant, p.background, TEXT)
            add("SensorScreen: section header onBackground on background", p.onBackground, p.background, TEXT)

            // sensor/SensorHeroCard.kt SensorAlertBanner: glyph, title, body and action in onContainer on container.
            p.threat.forEach { (level, c) ->
                add("SensorAlertBanner: $level text onContainer on container", c[3], c[2], TEXT)
                add("SensorAlertBanner: $level icon onContainer on container", c[3], c[2], NON_TEXT)
            }
            // SensorHeroCard: badge in the tone colour on its tint (or onSurfaceVariant on surfaceVariant), text on surface.
            p.status.forEach { (tone, color) ->
                add("SensorHeroCard: $tone badge on tinted container", color, tint(color, p), TEXT)
            }
            add("SensorHeroCard: neutral badge onSurfaceVariant on surfaceVariant", p.onSurfaceVariant, p.surfaceVariant, TEXT)
            add("SensorHeroCard: headline onSurface on surface", p.onSurface, p.surface, TEXT)
            add("SensorHeroCard: title/supporting onSurfaceVariant on surface", p.onSurfaceVariant, p.surface, TEXT)

            // sensor/SensorHistoryStrip.kt: bars and legend dots on surface; no-data tick in outline.
            p.network.forEach { (gen, color) ->
                add("SensorHistoryStrip: $gen bar on surface", color, p.surface, NON_TEXT)
            }
            p.threat.forEach { (level, c) ->
                add("SensorHistoryStrip: $level severity bar accent on surface", c[0], p.surface, NON_TEXT)
            }
            add("SensorHistoryStrip: no-data tick outline on surface", p.outline, p.surface, NON_TEXT)
            add("SensorHistoryStrip: legend/summary onSurfaceVariant on surface", p.onSurfaceVariant, p.surface, TEXT)
            add("SensorHistoryStrip: see all link primary on surface", p.primary, p.surface, TEXT)

            // sensor/SensorExplainer.kt SensorStatGrid: values in a status tone (or onSurface) on surface.
            p.status.forEach { (tone, color) ->
                add("SensorStatGrid: $tone value on surface", color, p.surface, TEXT)
            }
            add("SensorStatGrid: label onSurfaceVariant on surface", p.onSurfaceVariant, p.surface, TEXT)
            add("SensorLinkRow: icon/chevron onSurfaceVariant on surface", p.onSurfaceVariant, p.surface, NON_TEXT)
            add("SensorEmptyState: title onBackground on background", p.onBackground, p.background, TEXT)
            add("SensorEmptyState: body onSurfaceVariant on background", p.onSurfaceVariant, p.background, TEXT)

            // sensor/SensorAnomalyCard.kt: recommendation check primary on surface; DiagnosticsSection error emphasis.
            add("SensorAnomalyCard: recommendation icon primary on surface", p.primary, p.surface, NON_TEXT)
            add("SensorDiagnostics: error emphasis on surface", p.status.getValue("ERROR"), p.surface, TEXT)
            add("SensorDiagnostics: paused emphasis on surface", p.status.getValue("PAUSED"), p.surface, TEXT)

            // sensor/SensorHardwareCard.kt: title/row titles onSurface, doing text and "Other boards" onSurfaceVariant,
            // row icons onSurfaceVariant, board / permission chips are StatusChips (tone on its tint), all on surface.
            add("SensorHardwareCard: title onSurface on surface", p.onSurface, p.surface, TEXT)
            add("SensorHardwareCard: row subtitle onSurfaceVariant on surface", p.onSurfaceVariant, p.surface, TEXT)
            add("SensorHardwareCard: row icon onSurfaceVariant on surface", p.onSurfaceVariant, p.surface, NON_TEXT)
            for (tone in listOf("ACTIVE", "WARNING", "INACTIVE")) {
                val color = p.status.getValue(tone)
                add("SensorHardwareCard: $tone chip on tinted container", color, tint(color, p), TEXT)
            }

            // sensor/ObservationMap.kt: placeholder notice on surfaceVariant.
            add("ObservationMap: notice onSurfaceVariant on surfaceVariant", p.onSurfaceVariant, p.surfaceVariant, TEXT)

            // ui/EmergencyAlertScreen.kt: overline and threat score in the level's text colour on the background /
            // the data card surface; the tile icon in the text colour on the opaque container; the "Open detection"
            // pill label onPrimary on primary; top row, message and device chip in onSurfaceVariant.
            p.threat.forEach { (level, c) ->
                add("EmergencyAlert: $level overline text on background", c[1], p.background, TEXT)
                add("EmergencyAlert: $level threat score text on surface", c[1], p.surface, TEXT)
                add("EmergencyAlert: $level tile icon text on container", c[1], c[2], NON_TEXT)
            }
            add("EmergencyAlert: open detection label onPrimary on primary", p.onPrimary, p.primary, TEXT)
            add("EmergencyAlert: headline onBackground on background", p.onBackground, p.background, TEXT)
            add("EmergencyAlert: message/top row onSurfaceVariant on background", p.onSurfaceVariant, p.background, TEXT)
            add("EmergencyAlert: device chip onSurfaceVariant on surfaceVariant", p.onSurfaceVariant, p.surfaceVariant, TEXT)
            add("EmergencyAlert: dismiss primary on background", p.primary, p.background, TEXT)
        }

        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun data(): List<Array<Any>> = cases(dark) + cases(light)
    }
}

/** Sanity checks of the maths, kept outside the parameterized runner. */
class ComponentContrastMathTest {
    @Test
    fun `contrast formula matches known values`() {
        assertEquals(21.0, ComponentContrastTest.contrast(0xFFFFFFFF, 0xFF000000), 0.001)
        assertEquals(4.54, ComponentContrastTest.contrast(0xFF767676, 0xFFFFFFFF), 0.01)
        assertEquals(0xFF808080, ComponentContrastTest.blend(0xFFFFFFFF, 0xFF000000, 0.5))
    }

    @Test
    fun `every component has cases in both themes`() {
        val names = ComponentContrastTest.data().map { it[0] as String }
        assertEquals("case names must be unique", names.size, names.toSet().size)
        for (component in listOf(
            "ThreatBadge", "DetectionRow", "KeyValueRow", "ExpandableSection", "StatusChip",
            "SensorTile", "FlockTopBar", "SliderRow", "FlockBottomBar", "SwipeableDetectionRow",
            "FilterChipMenu", "CountSegmentedRow", "SensorScreen", "SensorAlertBanner", "SensorHeroCard",
            "SensorHistoryStrip", "SensorStatGrid", "ObservationMap", "SettingsNavRow", "PresetOptionCard",
            "SensorSettingsRow", "SettingsLinkRow", "SensitivitySlider", "SettingsSearchField", "SettingsFooter",
            "SensorHardwareCard", "EmergencyAlert"
        )) {
            for (mode in listOf("dark", "light")) {
                assertTrue("no $component case in $mode", names.any { it.startsWith("$component:") && it.endsWith("($mode)") })
            }
        }
    }
}
