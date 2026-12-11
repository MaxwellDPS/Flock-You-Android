package com.flockyou.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.model.rssiToSignalStrength
import com.flockyou.util.CopyText

// Shared TalkBack helpers. Screens use these instead of hand-rolled semantics blocks so that every
// heading, toggle row, expandable section and swipe action is announced the same way.
// The text helpers at the bottom are pure Kotlin and covered by AccessibilityTextTest.

// ---- Modifiers -------------------------------------------------------------------------------

/**
 * Marks this node as a heading, so TalkBack users can jump between sections with the heading
 * navigation gesture.
 *
 * ```
 * Text("Technical details", style = MaterialTheme.typography.titleSmall, modifier = Modifier.headingSemantics())
 * ```
 */
fun Modifier.headingSemantics(): Modifier = semantics { heading() }

/**
 * [clickable] with a spoken action label and role. TalkBack reads "Double-tap to [onClickLabel]"
 * instead of the generic "Double-tap to activate".
 *
 * ```
 * Row(Modifier.accessibleClickable(onClickLabel = "open detection") { onOpen(id) }) { ... }
 * ```
 *
 * @param onClickLabel the action, as a verb phrase ("open detection"); null keeps the default wording
 * @param role what the node is; [Role.Button] by default
 * @param enabled false makes the node read as disabled and ignore taps
 */
fun Modifier.accessibleClickable(
    onClickLabel: String?,
    role: Role = Role.Button,
    enabled: Boolean = true,
    onClick: () -> Unit
): Modifier = clickable(enabled = enabled, onClickLabel = onClickLabel, role = role, onClick = onClick)

/**
 * [toggleable] for a whole settings row, so the row (label, description and control) is one
 * TalkBack node that reads its label and "On" / "Off" and toggles on double-tap.
 *
 * Put it on the row and pass `onCheckedChange = null` to the inner Switch / Checkbox; otherwise
 * TalkBack finds two focusable nodes and the control is announced without its label.
 *
 * ```
 * Row(Modifier.fillMaxWidth().accessibleToggleable(checked = enabled, onCheckedChange = onToggle)) {
 *     Text("Ultrasonic detection", Modifier.weight(1f))
 *     Switch(checked = enabled, onCheckedChange = null)
 * }
 * ```
 *
 * @param role [Role.Switch] by default; use [Role.Checkbox] for a checkbox row
 */
fun Modifier.accessibleToggleable(
    checked: Boolean,
    enabled: Boolean = true,
    role: Role = Role.Switch,
    onCheckedChange: (Boolean) -> Unit
): Modifier = toggleable(value = checked, enabled = enabled, role = role, onValueChange = onCheckedChange)

/**
 * Sets the spoken state of this node ("Paused", "Connected", "3 of 7 enabled"), read after its
 * label. Use it for state that is otherwise shown only by colour or an icon.
 *
 * ```
 * StatusChip(label = "Wi-Fi", modifier = Modifier.stateDescriptionSemantics("Paused in device idle"))
 * ```
 */
fun Modifier.stateDescriptionSemantics(text: String): Modifier = semantics { stateDescription = text }

/**
 * Speaks "Expanded" / "Collapsed" for the header of a section that opens and closes
 * (see [expandedStateDescription]). Put it on the clickable header, not on the content.
 *
 * ```
 * Row(
 *     Modifier
 *         .accessibleClickable(onClickLabel = if (expanded) "collapse" else "expand") { expanded = !expanded }
 *         .expandableSemantics(expanded)
 * ) { Text("Technical details") }
 * ```
 */
fun Modifier.expandableSemantics(expanded: Boolean): Modifier =
    semantics { stateDescription = expandedStateDescription(expanded) }

/**
 * Grows the touch target to at least 48dp (Material minimum) without changing the drawn size.
 * Thin wrapper over [minimumInteractiveComponentSize] so screens use one name for it.
 *
 * ```
 * Icon(Icons.Default.Close, "Dismiss", Modifier.minTouchTarget().clickable(onClick = onDismiss))
 * ```
 */
fun Modifier.minTouchTarget(): Modifier = minimumInteractiveComponentSize()

/**
 * Exposes swipe-only actions as TalkBack custom actions (the "Actions" menu), so an action that
 * is otherwise reachable only by swiping stays reachable. An empty list adds nothing.
 *
 * ```
 * Box(Modifier.swipeActionsSemantics(listOf("Mark reviewed" to onReviewed, "Mark false positive" to onFp)))
 * ```
 *
 * @param actions label and handler of each action, in menu order
 */
fun Modifier.swipeActionsSemantics(actions: List<Pair<String, () -> Unit>>): Modifier {
    if (actions.isEmpty()) return this
    val custom = actions.map { (label, action) -> CustomAccessibilityAction(label) { action(); true } }
    return semantics { customActions = custom }
}

// ---- Pure text helpers -----------------------------------------------------------------------

/** "Expanded" or "Collapsed": the spoken state of an expandable section. */
fun expandedStateDescription(expanded: Boolean): String = if (expanded) "Expanded" else "Collapsed"

/** "On" or "Off": the spoken state of a switch-like control. */
fun onOffStateDescription(on: Boolean): String = if (on) "On" else "Off"

/**
 * Spoken signal for a dBm level: "Signal -72 dBm, Weak", or "Signal unknown".
 *
 * - [rssi] is treated as a measurement only when it is a plausible received level (-150..-1 dBm);
 *   0 and positive values are the "no reading" filler used across the app (see [signalReading]).
 * - [label] is the category to speak; when null it is derived from the measured value with the
 *   Bluetooth / Wi-Fi thresholds of [rssiToSignalStrength]. Pass the label from [SignalReading]
 *   for cellular, where the thresholds differ. A blank label or "Unknown" is not spoken.
 * - The number is written with an ASCII hyphen-minus, as [SignalReading] writes it.
 */
fun signalContentDescription(rssi: Int?, label: String?): String {
    val measured = rssi?.takeIf { it in A11Y_MIN_PLAUSIBLE_DBM..-1 }
    val category = label?.trim()?.takeIf { it.isNotEmpty() && !it.equals(SignalStrength.UNKNOWN.displayName, ignoreCase = true) }
        ?: measured?.let { rssiToSignalStrength(it).displayName }
    return when {
        measured != null && category != null -> "Signal $measured dBm, $category"
        measured != null -> "Signal $measured dBm"
        category != null -> "Signal $category"
        else -> "Signal unknown"
    }
}

/**
 * Spoken form of a [SignalReading], so per-protocol rules (cellular thresholds, GNSS dB-Hz, audio
 * dB) are reused: "Signal -95 dBm, Good", "Signal 38 dB-Hz", "Signal Good", "Signal unknown".
 */
fun signalContentDescription(reading: SignalReading): String {
    val category = reading.strength.takeIf { it != SignalStrength.UNKNOWN }?.displayName
    val value = reading.valueText
    return when {
        value != null && category != null -> "Signal $value, $category"
        value != null -> "Signal $value"
        category != null -> "Signal $category"
        else -> "Signal unknown"
    }
}

/** "Threat level: High", from [ThreatLevel.displayName]. */
fun threatLevelContentDescription(level: ThreatLevel): String = "Threat level: ${level.displayName}"

/** "1 detection", "3 detections", "0 detections"; same wording as [CopyText.count]. */
fun countContentDescription(count: Int, singular: String, plural: String): String =
    CopyText.count(count, singular, plural)

/** Lowest received level read as a measurement; matches SignalReading. */
private const val A11Y_MIN_PLAUSIBLE_DBM = -150
