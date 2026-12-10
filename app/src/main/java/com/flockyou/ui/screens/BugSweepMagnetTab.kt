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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.flockyou.sweep.CalibrationError
import com.flockyou.sweep.MagneticLevel
import com.flockyou.sweep.MagneticSweepState
import com.flockyou.sweep.SweepPhase
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sin

/** Deviation shown at the right-hand end of the gauge and the top of the sparkline. */
private const val GAUGE_FULL_SCALE_UT = 200f

private fun levelColor(level: MagneticLevel): Color = when (level) {
    MagneticLevel.QUIET -> Color(0xFF4CAF50)
    MagneticLevel.WEAK -> Color(0xFFFFC107)
    MagneticLevel.MODERATE -> Color(0xFFFF9800)
    MagneticLevel.STRONG -> Color(0xFFF44336)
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

@Composable
internal fun BugSweepMagnetTab(viewModel: BugSweepViewModel) {
    val state by viewModel.magnet.collectAsState()
    var showSave by remember { mutableStateOf(false) }

    WhileResumed(key = "magnet", onStart = viewModel::startMagnet, onStop = viewModel::stopMagnet)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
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

        val sweep = state.sweep
        when (sweep.phase) {
            SweepPhase.IDLE -> CalibrationPrompt(sweep.calibrationError, viewModel::calibrate)
            SweepPhase.CALIBRATING -> CalibratingCard(sweep.calibrationProgress)
            SweepPhase.SWEEPING -> SweepReadout(sweep)
        }

        if (sweep.phase == SweepPhase.SWEEPING) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = viewModel::calibrate, modifier = Modifier.weight(1f)) {
                    Text("Recalibrate")
                }
                OutlinedButton(onClick = viewModel::resetPeak, modifier = Modifier.weight(1f)) {
                    Text("Reset peak")
                }
            }
            Button(
                onClick = { showSave = true },
                enabled = sweep.peakUt >= sweep.weakThresholdUt && sweep.peakUt > 0f,
                modifier = Modifier.fillMaxWidth()
            ) { Text("Save finding") }
        }

        if (state.lowAccuracy) {
            WarningText("The compass reports low accuracy. Move the phone in a figure-8 a few times, then recalibrate.")
        }
        if (sweep.phase == SweepPhase.SWEEPING && !sweep.baselinePlausible) {
            WarningText(
                "The baseline (${ut(sweep.baselineUt)}) is outside the Earth's normal 25–65 µT. " +
                    "You may have calibrated next to metal or a magnet: move to open space and recalibrate."
            )
        }
        if (sweep.phase == SweepPhase.SWEEPING && sweep.rotatingFast) {
            WarningText("Turning the phone quickly: keep its orientation steady and move it sideways instead.")
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                ToggleRow(
                    "Vibrate",
                    if (state.canVibrate) "Ticks get faster and stronger near a source"
                    else "This device has no vibration motor",
                    state.hapticEnabled && state.canVibrate, state.canVibrate, viewModel::setHaptic
                )
                ToggleRow(
                    "Sound", "Geiger-style clicks (media volume)",
                    state.soundEnabled, true, viewModel::setSound
                )
            }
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
        SaveFindingDialog(
            summary = "Magnetic anomaly, peak ${ut(state.sweep.peakUt)} above baseline.",
            onSave = {
                showSave = false
                viewModel.saveMagneticFinding(it)
            },
            onDismiss = { showSave = false }
        )
    }
}

@Composable
private fun CalibrationPrompt(error: CalibrationError?, onCalibrate: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Calibrate the baseline", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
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
private fun CalibratingCard(progress: Float) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Calibrating… hold still", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            LinearProgressIndicator(progress = progress, modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun SweepReadout(sweep: MagneticSweepState) {
    val color = levelColor(sweep.level)
    val track = MaterialTheme.colorScheme.surfaceVariant
    val needle = MaterialTheme.colorScheme.onSurface
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val description = "Deviation ${ut(sweep.absDeviationUt)}, ${levelLabel(sweep.level)}"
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
                    strokeWidth = 3.dp.toPx()
                )
            }
            Text(
                text = String.format(Locale.US, "%+.1f µT", sweep.deviationUt),
                style = MaterialTheme.typography.displaySmall,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                color = color
            )
            Text(levelLabel(sweep.level), style = MaterialTheme.typography.titleMedium, color = color)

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
    val scaleTop = max(thresholdUt * 2.5f, (history.maxOrNull() ?: 0f) * 1.15f).coerceAtLeast(1f)
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(64.dp)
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
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace)
    }
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    onChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

@Composable
internal fun WarningText(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error,
        textAlign = TextAlign.Start,
        modifier = Modifier.fillMaxWidth()
    )
}
