package com.flockyou.ui.components.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.ProvideAdvancedMode
import com.flockyou.ui.components.SettingsDivider
import com.flockyou.ui.components.SettingsGroup
import com.flockyou.ui.components.accessibleToggleable
import com.flockyou.ui.components.expandedStateDescription
import com.flockyou.ui.components.onOffStateDescription
import com.flockyou.ui.components.integerSliderSteps
import com.flockyou.ui.components.sliderValueToInt
import com.flockyou.ui.components.snapSliderValue
import com.flockyou.ui.components.toColor
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme

/*
 * Rows of the Protection page's "Sensors" card (Protection.dc.html):
 *
 *   SettingsGroup(title = "Sensors") {
 *       SensorSettingsRow(name = "Bluetooth LE", hue = DetectionProtocol.BLUETOOTH_LE.toColor(), ...) {
 *           SensitivitySlider(...)
 *           SettingsLinkRow("Which devices to look for (24 of 31)", onClick = ...)
 *       }
 *       SettingsDivider()
 *       SensorSettingsRow(...)
 *   }
 */

/** Integer slider ranges wider than this are continuous (rounded on release) instead of one tick per value. */
private const val MAX_TICKED_STEPS = 20

/**
 * One sensor in the Protection page: a small rounded hue square, name, subtitle and a trailing switch, with
 * optional [expandedContent] (sensitivity slider, per-sensor options, links) drawn below the header.
 *
 * The switch is optimistic: it moves at once and resyncs when [checked] changes.
 *
 * - [onClick] null: the whole header toggles (role Switch), announced as one switch with name and subtitle.
 * - [onClick] set: a touch on the header opens the sensor and a touch on the switch toggles it. For TalkBack the
 *   header is still one switch node (double-tap toggles, "On" / "Off" state) and opening the sensor is its
 *   "Open <name>" custom action, so the header is never two competing focus targets.
 * - [expanded] set (with [onClick] opening / closing the row in place): the custom action is
 *   "Expand <name>" / "Collapse <name>" and the state reads "On, Expanded" / "Off, Collapsed", so expanding and
 *   toggling stay separate actions.
 *
 * @param hue protocol hue, e.g. `DetectionProtocol.BLUETOOTH_LE.toColor()`
 */
@Composable
fun SensorSettingsRow(
    name: String,
    subtitle: String,
    hue: Color,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    expanded: Boolean? = null,
    expandedContent: (@Composable ColumnScope.() -> Unit)? = null
) {
    var local by remember(checked) { mutableStateOf(checked) }
    val toggle: (Boolean) -> Unit = { newValue ->
        local = newValue
        onCheckedChange(newValue)
    }
    val contentAlpha = if (enabled) 1f else FlockTheme.opacity.disabled
    val headerModifier = if (onClick != null) {
        Modifier.clickable(
            enabled = enabled,
            role = Role.Button,
            onClickLabel = expanded?.let { if (it) "collapse" else "expand" },
            onClick = onClick
        )
    } else {
        Modifier.accessibleToggleable(checked = local, enabled = enabled, onCheckedChange = toggle)
    }
    // With onClick, the header's touch targets (row = open, switch = toggle) are replaced for accessibility
    // services by one switch node on this wrapper; see the KDoc.
    val a11yWrapper = if (onClick != null) {
        val description = sensorSettingsRowDescription(name, subtitle)
        val openLabel = when (expanded) {
            null -> "Open $name"
            true -> "Collapse $name"
            false -> "Expand $name"
        }
        val openAction: () -> Unit = onClick
        Modifier.clearAndSetSemantics {
            contentDescription = description
            role = Role.Switch
            toggleableState = ToggleableState(local)
            stateDescription = if (expanded == null) {
                onOffStateDescription(local)
            } else {
                "${onOffStateDescription(local)}, ${expandedStateDescription(expanded)}"
            }
            if (enabled) {
                this.onClick(label = if (local) "turn off" else "turn on") {
                    toggle(!local)
                    true
                }
            } else {
                disabled()
            }
            customActions = listOf(
                CustomAccessibilityAction(openLabel) {
                    openAction()
                    true
                }
            )
        }
    } else {
        Modifier
    }

    Column(modifier = modifier.fillMaxWidth()) {
        Box(modifier = a11yWrapper.fillMaxWidth()) {
            Row(
                modifier = headerModifier
                    .fillMaxWidth()
                    .heightIn(min = FlockTheme.sizes.rowMinHeight + FlockTheme.spacing.sm)
                    .padding(horizontal = FlockTheme.spacing.lg, vertical = FlockTheme.spacing.sm),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
            ) {
                Box(
                    modifier = Modifier
                        .alpha(contentAlpha)
                        .size(FlockTheme.spacing.md)
                        .clip(FlockTheme.shapes.xs)
                        .background(hue)
                )
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .alpha(contentAlpha)
                ) {
                    Text(
                        text = name,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (onClick != null) {
                    // Touch target of its own; its semantics are replaced by the wrapper's switch node.
                    Switch(
                        checked = local,
                        onCheckedChange = toggle,
                        enabled = enabled
                    )
                } else {
                    // The header owns the interaction, so there is one focus target.
                    Switch(checked = local, onCheckedChange = null, enabled = enabled)
                }
            }
        }
        if (expandedContent != null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        start = FlockTheme.spacing.lg,
                        end = FlockTheme.spacing.lg,
                        bottom = FlockTheme.spacing.md
                    ),
                verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm),
                content = expandedContent
            )
        }
    }
}

/** Spoken label of a [SensorSettingsRow] header: "Bluetooth LE, Trackers, body cams". Pure. */
internal fun sensorSettingsRowDescription(name: String, subtitle: String): String =
    if (subtitle.isBlank()) name else "$name, $subtitle"

/**
 * Primary-coloured text link inside a settings card, e.g. "Which devices to look for (24 of 31)".
 * At least one touch target tall; announced as a button.
 */
@Composable
fun SettingsLinkRow(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = FlockTheme.sizes.touchTarget)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.CenterStart
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary
        )
    }
}

/**
 * Sensitivity slider with "Fewer alerts" / "Default" / "More alerts" under-labels.
 *
 * Keeps local state while dragged and calls [onValueChangeFinished] once, on release, with the rounded value;
 * resyncs when [value] changes from outside. Ranges up to [MAX_TICKED_STEPS] stops are ticked; wider ranges
 * are continuous and rounded.
 *
 * In advanced mode the numeric value and the default are shown next to the title.
 *
 * @param moreAlertsAtStart flips the label ends, for thresholds where a lower value alerts more
 *   (e.g. a minimum RSSI or a minimum duration)
 */
@Composable
fun SensitivitySlider(
    value: Int,
    defaultValue: Int,
    valueRange: IntRange,
    onValueChangeFinished: (Int) -> Unit,
    modifier: Modifier = Modifier,
    moreAlertsAtStart: Boolean = false,
    enabled: Boolean = true,
    title: String = "Sensitivity"
) {
    val floatRange = valueRange.first.toFloat()..valueRange.last.toFloat()
    val steps = integerSliderSteps(valueRange).let { if (it > MAX_TICKED_STEPS) 0 else it }
    var local by remember(value, valueRange) {
        mutableFloatStateOf(snapSliderValue(value.toFloat(), floatRange, steps))
    }
    val current = sliderValueToInt(local, valueRange)
    val state = sensitivitySliderStateDescription(current, defaultValue, moreAlertsAtStart)
    val advanced = LocalAdvancedMode.current
    val contentAlpha = if (enabled) 1f else FlockTheme.opacity.disabled

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .alpha(contentAlpha),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
            if (advanced) {
                Text(
                    text = "$current (default $defaultValue)",
                    style = FlockTheme.typography.dataSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
        Slider(
            value = local,
            onValueChange = { local = snapSliderValue(it, floatRange, steps) },
            onValueChangeFinished = { onValueChangeFinished(sliderValueToInt(local, valueRange)) },
            valueRange = floatRange,
            steps = steps,
            enabled = enabled,
            modifier = Modifier
                .fillMaxWidth()
                .semantics {
                    contentDescription = title
                    stateDescription = state
                }
        )
        // Decorative: the slider's stateDescription carries the meaning.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .alpha(contentAlpha)
                .clearAndSetSemantics { },
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            val labelStyle = MaterialTheme.typography.bodySmall
            val labelColor = MaterialTheme.colorScheme.onSurfaceVariant
            Text(
                text = if (moreAlertsAtStart) MORE_ALERTS else FEWER_ALERTS,
                style = labelStyle,
                color = labelColor,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = DEFAULT_LABEL,
                style = labelStyle,
                color = labelColor,
                textAlign = TextAlign.Center,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = if (moreAlertsAtStart) FEWER_ALERTS else MORE_ALERTS,
                style = labelStyle,
                color = labelColor,
                textAlign = TextAlign.End,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

private const val FEWER_ALERTS = "Fewer alerts"
private const val MORE_ALERTS = "More alerts"
private const val DEFAULT_LABEL = "Default"

/**
 * Spoken state of a [SensitivitySlider]: the value, then its meaning, e.g. "55, More alerts than default" or
 * "-90, Default". Read on every step while dragging, so the user hears both the number and which way it goes.
 */
internal fun sensitivitySliderStateDescription(value: Int, defaultValue: Int, moreAlertsAtStart: Boolean): String =
    "$value, ${sensitivityStateDescription(value, defaultValue, moreAlertsAtStart)}"

/**
 * Meaning of a [SensitivitySlider] value: "Default", "More alerts than default" or "Fewer alerts than default".
 * With [moreAlertsAtStart] a value below the default alerts more.
 */
internal fun sensitivityStateDescription(value: Int, defaultValue: Int, moreAlertsAtStart: Boolean): String {
    if (value == defaultValue) return DEFAULT_LABEL
    val moreAlerts = if (moreAlertsAtStart) value < defaultValue else value > defaultValue
    return if (moreAlerts) "More alerts than default" else "Fewer alerts than default"
}

// ==================== PREVIEWS ====================

@Composable
private fun SensorSettingsGallery() {
    var ble by remember { mutableStateOf(true) }
    var wifi by remember { mutableStateOf(true) }
    var sensitivity by remember { mutableIntStateOf(55) }
    var rssi by remember { mutableIntStateOf(-90) }
    Column(
        modifier = Modifier
            .background(MaterialTheme.colorScheme.background)
            .padding(FlockTheme.spacing.lg)
    ) {
        SettingsGroup(title = "Sensors") {
            SensorSettingsRow(
                name = "Bluetooth LE",
                subtitle = "Trackers, body cams, hacking tools",
                hue = DetectionProtocol.BLUETOOTH_LE.toColor(),
                checked = ble,
                onCheckedChange = { ble = it }
            ) {
                SensitivitySlider(
                    value = sensitivity,
                    defaultValue = 50,
                    valueRange = 0..100,
                    onValueChangeFinished = { sensitivity = it }
                )
                SensitivitySlider(
                    title = "Minimum signal",
                    value = rssi,
                    defaultValue = -90,
                    valueRange = -100..-60,
                    moreAlertsAtStart = true,
                    onValueChangeFinished = { rssi = it }
                )
                SettingsLinkRow(text = "Which devices to look for (24 of 31)", onClick = {})
            }
            SettingsDivider()
            SensorSettingsRow(
                name = "Wi-Fi",
                subtitle = "Flock cameras, rogue access points",
                hue = DetectionProtocol.WIFI.toColor(),
                checked = wifi,
                onCheckedChange = { wifi = it },
                onClick = {}
            )
            SettingsDivider()
            SensorSettingsRow(
                name = "RF (Flipper Zero)",
                subtitle = "Connect a Flipper Zero to use",
                hue = DetectionProtocol.RF.toColor(),
                checked = false,
                onCheckedChange = {},
                enabled = false
            )
        }
    }
}

@Preview(name = "Sensor settings - dark")
@Composable
private fun SensorSettingsDarkPreview() {
    FlockYouTheme { SensorSettingsGallery() }
}

@Preview(name = "Sensor settings - light")
@Composable
private fun SensorSettingsLightPreview() {
    FlockYouTheme(darkTheme = false) { SensorSettingsGallery() }
}

@Preview(name = "Sensor settings - font scale 1.5", fontScale = 1.5f)
@Composable
private fun SensorSettingsLargeFontPreview() {
    FlockYouTheme { SensorSettingsGallery() }
}

@Preview(name = "Sensor settings - advanced mode")
@Composable
private fun SensorSettingsAdvancedPreview() {
    FlockYouTheme { ProvideAdvancedMode(advancedMode = true) { SensorSettingsGallery() } }
}
