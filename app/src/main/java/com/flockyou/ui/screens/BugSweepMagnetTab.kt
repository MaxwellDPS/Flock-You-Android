package com.flockyou.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.flockyou.sweep.CalibrationError
import com.flockyou.sweep.MagneticLevel
import com.flockyou.sweep.MagneticSweepState
import com.flockyou.sweep.SweepPhase
import com.flockyou.ui.components.SettingsDivider
import com.flockyou.ui.components.SettingsGroup
import com.flockyou.ui.components.SettingsSwitchRow
import com.flockyou.ui.theme.FlockTheme
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sin

/** Deviation shown at the right-hand end of the gauge and the top of the sparkline. */
private const val GAUGE_FULL_SCALE_UT = 200f

/** Status colour of a level. Always shown together with [levelLabel], never on its own. */
@Composable
private fun levelColor(level: MagneticLevel): Color = when (level) {
    MagneticLevel.QUIET -> FlockTheme.colors.statusActive
    MagneticLevel.WEAK -> FlockTheme.colors.statusDisabled
    MagneticLevel.MODERATE -> FlockTheme.colors.statusWarning
    MagneticLevel.STRONG -> FlockTheme.colors.statusError
}

private fun levelLabel(level: MagneticLevel): String = when (level) {
    MagneticLevel.QUIET -> "Quiet"
    MagneticLevel.WEAK -> "Weak anomaly"
    MagneticLevel.MODERATE -> "Anomaly"
    MagneticLevel.STRONG -> "Strong anomaly"
}

/** Logarithmic gauge position (0..1) so both 5 uT and 150 uT are readable. */
internal fun gaugeFraction(absDeviationUt: Float): Float =
    (ln(1f + max(0f, absDeviationUt)) / ln(1f + GAUGE_FULL_SCALE_UT)).coerceIn(0f, 1f)

private fun ut(value: Float): String = String.format(Locale.US, "%.1f µT", value)

/**
 * Everything of [MagnetUiState] the tab's controls and notes use. It changes only on phase, setting or
 * warning changes, not on each sensor sample, so the tab around the live readout does not recompose per tick.
 */
private data class MagnetChrome(
    val sensorAvailable: Boolean,
    val phase: SweepPhase,
    val calibrationError: CalibrationError?,
    val canSave: Boolean,
    val weakThresholdUt: Float,
    val lowAccuracy: Boolean,
    /** Baseline when it is implausible while sweeping, else null. */
    val implausibleBaselineUt: Float?,
    val rotatingFast: Boolean,
    val canVibrate: Boolean,
    val hapticEnabled: Boolean,
    val soundEnabled: Boolean,
    val usingUncalibrated: Boolean
)

private fun MagnetUiState.chrome(): MagnetChrome {
    val sweeping = sweep.phase == SweepPhase.SWEEPING
    return MagnetChrome(
        sensorAvailable = sensorAvailable,
        phase = sweep.phase,
        calibrationError = sweep.calibrationError,
        canSave = sweep.peakUt >= sweep.weakThresholdUt && sweep.peakUt > 0f,
        weakThresholdUt = sweep.weakThresholdUt,
        lowAccuracy = lowAccuracy,
        implausibleBaselineUt = if (sweeping && !sweep.baselinePlausible) sweep.baselineUt else null,
        rotatingFast = sweeping && sweep.rotatingFast,
        canVibrate = canVibrate,
        hapticEnabled = hapticEnabled,
        soundEnabled = soundEnabled,
        usingUncalibrated = usingUncalibrated
    )
}

@Composable
internal fun BugSweepMagnetTab(viewModel: BugSweepViewModel) {
    // The State object, not its value: live values are read only by the readout composables below.
    val magnetState = viewModel.magnet.collectAsStateWithLifecycle()
    val state by remember(magnetState) { derivedStateOf { magnetState.value.chrome() } }
    val sweep: () -> MagneticSweepState = remember(magnetState) { { magnetState.value.sweep } }
    var showSave by remember { mutableStateOf(false) }

    WhileResumed(key = "magnet", onStart = viewModel::startMagnet, onStop = viewModel::stopMagnet)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(FlockTheme.spacing.lg),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
    ) {
        if (!state.sensorAvailable) {
            SweepInfoCard(
                title = "No magnetometer",
                points = listOf(
                    "This device has no magnetic field sensor (compass), so the magnet sweep cannot run.",
                    "The IR spotter tab still works if the device has a camera."
                )
            )
            return@Column
        }

        when (state.phase) {
            SweepPhase.IDLE -> CalibrationPrompt(state.calibrationError, viewModel::calibrate)
            SweepPhase.CALIBRATING -> CalibratingCard(progress = { sweep().calibrationProgress })
            SweepPhase.SWEEPING -> SweepReadout(sweep)
        }

        if (state.phase == SweepPhase.SWEEPING) {
            Row(horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
                OutlinedButton(onClick = viewModel::calibrate, modifier = Modifier.weight(1f)) {
                    Text("Recalibrate")
                }
                OutlinedButton(onClick = viewModel::resetPeak, modifier = Modifier.weight(1f)) {
                    Text("Reset peak")
                }
            }
            val canSave = state.canSave
            Button(
                onClick = { showSave = true },
                enabled = canSave,
                modifier = Modifier.fillMaxWidth()
            ) { Text("Save finding") }
            if (!canSave) {
                Text(
                    "Saving becomes available once the peak passes the anomaly threshold " +
                        "(${ut(state.weakThresholdUt)}).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        if (state.lowAccuracy) {
            WarningText("The compass reports low accuracy. Move the phone in a figure-8 a few times, then recalibrate.")
        }
        state.implausibleBaselineUt?.let { baselineUt ->
            WarningText(
                "The baseline (${ut(baselineUt)}) is outside the Earth's normal 25–65 µT. " +
                    "You may have calibrated next to metal or a magnet: move to open space and recalibrate."
            )
        }
        if (state.rotatingFast) {
            WarningText("Turning the phone quickly: keep its orientation steady and move it sideways instead.")
        }

        SettingsGroup {
            SettingsSwitchRow(
                title = "Vibrate",
                subtitle = if (state.canVibrate) "Ticks get faster and stronger near a source"
                else "This device has no vibration motor",
                checked = state.hapticEnabled && state.canVibrate,
                onCheckedChange = viewModel::setHaptic,
                enabled = state.canVibrate
            )
            SettingsDivider()
            SettingsSwitchRow(
                title = "Sound",
                subtitle = "Geiger-style clicks (media volume)",
                checked = state.soundEnabled,
                onCheckedChange = viewModel::setSound
            )
        }

        SweepInfoCard(
            title = "How to sweep",
            points = listOf(
                "Calibrate in open space, at least 30 cm from metal, electronics and the thing you want to check.",
                "Move the top of the phone slowly (a hand-width per second) within 1–3 cm of surfaces: " +
                    "wheel arches, bumpers, under seats, bag linings, furniture undersides.",
                "Keep the phone's orientation steady and slide it; do not twist it.",
                "Recalibrate when you move to a different area or the reading settles away from zero."
            )
        )
        SweepInfoCard(
            title = "What this can and cannot tell you",
            points = listOf(
                "It detects magnets and iron/steel mass only, and only within a few centimetres: " +
                    "the field of a small magnet is gone at a hand's distance.",
                "A strong reading is not proof of a tracker. Speakers, phone and tablet cases, laptops, " +
                    "motors, door catches, steel brackets, screws and rebar all trigger it.",
                "A quiet reading is not proof of absence. Trackers held by tape, zip ties or adhesive, " +
                    "and most hidden cameras and microphones, have little or no magnetic signature.",
                "Steel car bodies distort the field everywhere: look for a sharp local peak, not the general level.",
                if (state.usingUncalibrated) {
                    "Using the uncalibrated sensor with the phone's offset frozen at calibration, " +
                        "so the reading does not drift while you sweep."
                } else {
                    "This device only offers the auto-calibrated sensor; it may slowly cancel out a magnet " +
                        "held nearby for a long time. Recalibrate if readings look wrong."
                },
                "Readings are processed on the device and never leave it."
            )
        )
    }

    if (showSave) {
        MagnetSaveDialog(
            peakUt = { sweep().peakUt },
            onSave = {
                showSave = false
                viewModel.saveMagneticFinding(it)
            },
            onDismiss = { showSave = false }
        )
    }
}

/** Save dialog; reads the live peak in its own scope. */
@Composable
private fun MagnetSaveDialog(peakUt: () -> Float, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    SaveFindingDialog(
        summary = "Magnetic anomaly, peak ${ut(peakUt())} above baseline.",
        onSave = onSave,
        onDismiss = onDismiss
    )
}

@Composable
private fun CalibrationPrompt(error: CalibrationError?, onCalibrate: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth(), shape = FlockTheme.shapes.md) {
        Column(
            modifier = Modifier.padding(FlockTheme.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
        ) {
            Text(
                "Calibrate the baseline",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.semantics { heading() }
            )
            Text(
                "Hold the phone still in open space, away from metal and electronics, and tap Calibrate. " +
                    "It takes about three seconds to learn the ambient magnetic field.",
                style = MaterialTheme.typography.bodyMedium
            )
            if (error == CalibrationError.UNSTABLE) {
                WarningText("The field kept changing during calibration. Hold the phone still, further from metal, and try again.")
            }
            Button(onClick = onCalibrate, modifier = Modifier.fillMaxWidth()) { Text("Calibrate") }
        }
    }
}

@Composable
private fun CalibratingCard(progress: () -> Float) {
    val fraction = progress()
    val percent = (fraction.coerceIn(0f, 1f) * 100).toInt()
    Card(modifier = Modifier.fillMaxWidth(), shape = FlockTheme.shapes.md) {
        Column(
            modifier = Modifier.padding(FlockTheme.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
        ) {
            Text(
                "Calibrating… hold still",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.semantics { heading() }
            )
            LinearProgressIndicator(
                progress = fraction,
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { contentDescription = "Calibration $percent percent complete" }
            )
        }
    }
}

/** Live readout. [sweepState] is read here, so only this card recomposes per sensor sample. */
@Composable
private fun SweepReadout(sweepState: () -> MagneticSweepState) {
    val sweep = sweepState()
    val color = levelColor(sweep.level)
    val track = MaterialTheme.colorScheme.surfaceVariant
    val needle = MaterialTheme.colorScheme.onSurface
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = FlockTheme.shapes.md,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.padding(FlockTheme.spacing.lg),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
        ) {
            val description = "Gauge: deviation ${ut(sweep.absDeviationUt)} from baseline, " +
                "${levelLabel(sweep.level)}, peak ${ut(sweep.peakUt)}"
            Canvas(
                modifier = Modifier
                    .fillMaxWidth(0.85f)
                    .aspectRatio(2f)
                    .semantics { contentDescription = description }
            ) {
                val stroke = size.height * 0.14f
                val radius = size.height - stroke
                val center = Offset(size.width / 2f, size.height - stroke / 2f)
                val arcTopLeft = Offset(center.x - radius, center.y - radius)
                val arcSize = Size(radius * 2, radius * 2)
                drawArc(track, 180f, 180f, false, arcTopLeft, arcSize, style = Stroke(stroke, cap = StrokeCap.Round))
                val fraction = gaugeFraction(sweep.absDeviationUt)
                if (fraction > 0f) {
                    drawArc(color, 180f, 180f * fraction, false, arcTopLeft, arcSize, style = Stroke(stroke, cap = StrokeCap.Round))
                }
                // Peak-hold marker.
                val peakAngle = PI * (1.0 - gaugeFraction(sweep.peakUt))
                val inner = radius - stroke * 0.7f
                val outer = radius + stroke * 0.7f
                drawLine(
                    needle,
                    Offset(center.x + (inner * cos(peakAngle)).toFloat(), center.y - (inner * sin(peakAngle)).toFloat()),
                    Offset(center.x + (outer * cos(peakAngle)).toFloat(), center.y - (outer * sin(peakAngle)).toFloat()),
                    strokeWidth = 3.dp.toPx() // canvas stroke, not layout spacing
                )
            }
            Text(
                text = String.format(Locale.US, "%+.1f µT", sweep.deviationUt),
                // Hero readout: display size with the data (monospace) family so digits do not jitter.
                style = MaterialTheme.typography.displaySmall,
                fontFamily = FlockTheme.typography.dataMedium.fontFamily,
                fontWeight = FontWeight.Bold,
                color = color
            )
            // Colour is paired with the level word; the word is announced when the level band changes.
            Text(
                levelLabel(sweep.level),
                style = MaterialTheme.typography.titleMedium,
                color = color,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            )

            Sparkline(sweep.history, sweep.weakThresholdUt, color)
            Text(
                "Last 15 seconds (dashed line: anomaly threshold ${ut(sweep.weakThresholdUt)})",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                Stat("Field", ut(sweep.magnitudeUt))
                Stat("Baseline", ut(sweep.baselineUt))
                Stat("Peak", ut(sweep.peakUt))
            }
        }
    }
}

@Composable
private fun Sparkline(history: List<Float>, thresholdUt: Float, color: Color) {
    val axis = MaterialTheme.colorScheme.outlineVariant
    // O(n) scan of the history only when the history or threshold changes
    val highest = remember(history) { history.maxOrNull() ?: 0f }
    val scaleTop = max(thresholdUt * 2.5f, highest * 1.15f).coerceAtLeast(1f)
    val description = "Chart of the deviation over the last 15 seconds, highest " +
        "${ut(highest)}, anomaly threshold ${ut(thresholdUt)}"
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(64.dp) // chart plot height; holds no text, so it does not need to follow font scale
            .semantics { contentDescription = description }
    ) {
        drawLine(axis, Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx())
        val thresholdY = size.height * (1f - (thresholdUt / scaleTop).coerceIn(0f, 1f))
        var dashX = 0f
        val dash = 6.dp.toPx()
        while (dashX < size.width) {
            drawLine(axis, Offset(dashX, thresholdY), Offset(dashX + dash, thresholdY), 1.dp.toPx())
            dashX += dash * 2
        }
        if (history.size >= 2) {
            val step = size.width / (history.size - 1)
            val path = Path()
            history.forEachIndexed { i, value ->
                val x = i * step
                val y = size.height * (1f - (value / scaleTop).coerceIn(0f, 1f))
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            drawPath(path, color, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round))
        }
    }
}

@Composable
private fun Stat(label: String, value: String) {
    Column(
        modifier = Modifier.semantics(mergeDescendants = true) {},
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = FlockTheme.typography.dataMedium, color = MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
internal fun WarningText(text: String) {
    // Icon + words: the warning is not carried by the error colour alone.
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
    ) {
        Icon(
            imageVector = Icons.Filled.Warning,
            contentDescription = "Warning",
            tint = MaterialTheme.colorScheme.error,
            modifier = Modifier.size(FlockTheme.sizes.iconSm)
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.weight(1f)
        )
    }
}
