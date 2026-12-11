package com.flockyou.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import com.flockyou.ui.theme.FlockTheme
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Settings row with a slider: title (and optional subtitle) with the current value at the end of the title
 * row, slider below.
 *
 * The slider keeps local state while it is dragged; [onValueChangeFinished] is called once, on release, with
 * the final (snapped) value. Callers persist there, so DataStore is never written per drag frame. When
 * [value] changes from outside (the persisted value arrives, a preset is applied) the local state resyncs.
 *
 * @param steps discrete stops between the range ends, as in [Slider]; 0 = continuous
 * @param valueLabel formats the value for the label and for accessibility (stateDescription)
 * @param spokenValueLabel optional spoken form of the value ("300 metres" for a visual "300 m"); null speaks
 *   [valueLabel]
 */
@Composable
fun SliderRow(
    title: String,
    value: Float,
    onValueChangeFinished: (Float) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    enabled: Boolean = true,
    valueLabel: (Float) -> String = { String.format(Locale.getDefault(), "%.1f", it) },
    spokenValueLabel: ((Float) -> String)? = null
) {
    var local by remember(value, valueRange, steps) {
        mutableFloatStateOf(snapSliderValue(value, valueRange, steps))
    }
    val label = valueLabel(local)
    val spokenLabel = spokenValueLabel?.invoke(local) ?: label
    val contentAlpha = if (enabled) 1f else FlockTheme.opacity.disabled

    Column(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = FlockTheme.sizes.rowMinHeight)
            .padding(horizontal = FlockTheme.spacing.lg, vertical = FlockTheme.spacing.md)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .alpha(contentAlpha),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.lg)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Text(
                text = label,
                style = FlockTheme.typography.dataMedium,
                color = MaterialTheme.colorScheme.primary
            )
        }
        Slider(
            value = local,
            onValueChange = { local = snapSliderValue(it, valueRange, steps) },
            onValueChangeFinished = { onValueChangeFinished(local) },
            valueRange = valueRange,
            steps = steps.coerceAtLeast(0),
            enabled = enabled,
            modifier = Modifier
                .fillMaxWidth()
                .semantics {
                    contentDescription = title
                    stateDescription = spokenLabel
                }
        )
    }
}

/**
 * Integer [SliderRow]. By default every integer in [valueRange] is a stop; pass [steps] to use fewer stops.
 * The callback receives the rounded value, once, on release.
 */
@Composable
fun SliderRow(
    title: String,
    value: Int,
    onValueChangeFinished: (Int) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    valueRange: IntRange = 0..10,
    steps: Int = integerSliderSteps(valueRange),
    enabled: Boolean = true,
    valueLabel: (Int) -> String = { it.toString() }
) {
    SliderRow(
        title = title,
        value = value.toFloat(),
        onValueChangeFinished = { onValueChangeFinished(sliderValueToInt(it, valueRange)) },
        modifier = modifier,
        subtitle = subtitle,
        valueRange = valueRange.first.toFloat()..valueRange.last.toFloat(),
        steps = steps,
        enabled = enabled,
        valueLabel = { valueLabel(sliderValueToInt(it, valueRange)) }
    )
}

/**
 * Clamps [value] to [range] and, when [steps] > 0, snaps it to the nearest of the `steps + 2` evenly spaced
 * stops (both ends included), matching [Slider]'s own stop placement. NaN maps to the range start.
 */
internal fun snapSliderValue(
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int
): Float {
    val start = range.start
    val end = range.endInclusive
    if (value.isNaN()) return start
    val clamped = value.coerceIn(start, end)
    if (steps <= 0 || end <= start) return clamped
    val interval = (end - start) / (steps + 1)
    val index = ((clamped - start) / interval).roundToInt().coerceIn(0, steps + 1)
    return (start + index * interval).coerceIn(start, end)
}

/** Rounds a slider position to the nearest integer inside [range] (half rounds up). */
internal fun sliderValueToInt(value: Float, range: IntRange): Int {
    if (value.isNaN()) return range.first
    return value.roundToInt().coerceIn(range.first, range.last)
}

/** Number of [Slider] steps that puts a stop on every integer of [range]. */
internal fun integerSliderSteps(range: IntRange): Int =
    (range.last - range.first - 1).coerceAtLeast(0)
