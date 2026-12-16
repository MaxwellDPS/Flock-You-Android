package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.flockyou.scanner.flipper.FlipperStatusResponse
import com.flockyou.scanner.probes.execution.TireKickerInputs
import com.flockyou.scanner.probes.execution.TireWakeProfile
import com.flockyou.scanner.probes.execution.TpmsFrequency

/** Frequency selection is explicit: an empty set means LF only, never an accidental missing listen. */
enum class TireKickerFrequencyChoice(
    val label: String,
    val frequencies: Set<TpmsFrequency>
) {
    BOTH("315 + 433.92 MHz", setOf(TpmsFrequency.MHZ_315, TpmsFrequency.MHZ_433_92)),
    MHZ_315("315 MHz only", setOf(TpmsFrequency.MHZ_315)),
    MHZ_433_92("433.92 MHz only", setOf(TpmsFrequency.MHZ_433_92)),
    LF_ONLY("LF only / no TPMS listen", emptySet())
}

/** UI values remain separate from validated domain inputs until Send; invalid values are never silently coerced. */
data class TireKickerInputUiState(
    val durationMs: Int = TireKickerInputs.DEFAULT_DURATION_MS,
    val preListenMs: Int = TireKickerInputs.DEFAULT_PRE_LISTEN_MS,
    val postListenMs: Int = TireKickerInputs.DEFAULT_POST_LISTEN_MS,
    val frequencyChoice: TireKickerFrequencyChoice = TireKickerFrequencyChoice.BOTH,
    val wakeProfile: TireWakeProfile = TireWakeProfile.CONTINUOUS_UNMODULATED_125KHZ
) {
    val totalScheduledMs: Int
        get() = durationMs + frequencyChoice.frequencies.size * (preListenMs + postListenMs)

    fun validationMessage(maxLfDurationMs: Int): String? = when {
        maxLfDurationMs !in TireKickerInputs.MIN_LF_DURATION_MS..TireKickerInputs.MAX_LF_DURATION_MS ->
            "The configured LF maximum is invalid."
        durationMs !in TireKickerInputs.MIN_LF_DURATION_MS..maxLfDurationMs ->
            "LF duration must be ${TireKickerInputs.MIN_LF_DURATION_MS}–$maxLfDurationMs ms."
        preListenMs !in 0..TireKickerInputs.MAX_PRE_LISTEN_MS ->
            "Pre-listen must be 0–${TireKickerInputs.MAX_PRE_LISTEN_MS} ms per frequency."
        postListenMs !in 0..TireKickerInputs.MAX_POST_LISTEN_MS ->
            "Post-listen must be 0–${TireKickerInputs.MAX_POST_LISTEN_MS} ms per frequency."
        totalScheduledMs > TireKickerInputs.MAX_SCHEDULE_MS ->
            "Total schedule ${totalScheduledMs} ms exceeds ${TireKickerInputs.MAX_SCHEDULE_MS} ms; reduce LF or listen windows."
        else -> null
    }

    fun toInputs(maxLfDurationMs: Int): Result<TireKickerInputs> = runCatching {
        TireKickerInputs(
            durationMs = durationMs,
            preListenMsPerFrequency = preListenMs,
            postListenMsPerFrequency = postListenMs,
            frequencies = frequencyChoice.frequencies,
            wakeProfile = wakeProfile
        ).validateAgainst(maxLfDurationMs)
    }
}

fun tireKickerScheduleSummary(state: TireKickerInputUiState): String {
    val count = state.frequencyChoice.frequencies.size
    val listenDescription = if (count == 0) {
        "no TPMS listen windows"
    } else {
        "$count × (${state.preListenMs} ms pre + ${state.postListenMs} ms post)"
    }
    return "${state.durationMs} ms LF + $listenDescription = ${state.totalScheduledMs} ms total"
}

fun tireKickerPeerEvidence(status: FlipperStatusResponse?): String = when {
    status == null ->
        "Firmware capabilities not yet reported. Decoder coverage is unknown; a socket write is not RF transmission."
    !status.hasProbeStatusTail || status.probeSchemaVersion == 0 ->
        "Older firmware: only the two-byte LF duration is sent. App pre/post windows are best-effort " +
            "time-window evidence; pinned frequency, TX start and decoder coverage are not guaranteed."
    status.probeSchemaVersion == 1 ->
        "Schema 1 firmware: only the two-byte LF duration is sent. Pre/post readings are weaker " +
            "time-window evidence, not operation-tagged proof of a wake."
    else ->
        "Schema 2: firmware receives this pre/output/post schedule. Each window still reports whether " +
            "a compatible TPMS decoder actually exists; completion does not prove a sensor woke."
}

@Composable
fun TireKickerInputCard(
    state: TireKickerInputUiState,
    maxLfDurationMs: Int,
    peerStatus: FlipperStatusResponse?,
    onChange: (TireKickerInputUiState) -> Unit,
    modifier: Modifier = Modifier
) {
    val problem = state.validationMessage(maxLfDurationMs)
    Card(modifier = modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("Tire Kicker schedule", style = MaterialTheme.typography.titleSmall)
            Text(
                "Continuous, unmodulated 125 kHz carrier (50% duty). This is the only implemented " +
                    "wake profile; sensor-specific modulation compatibility is not claimed.",
                style = MaterialTheme.typography.bodySmall
            )
            FilterChip(
                selected = state.wakeProfile == TireWakeProfile.CONTINUOUS_UNMODULATED_125KHZ,
                onClick = {
                    onChange(state.copy(wakeProfile = TireWakeProfile.CONTINUOUS_UNMODULATED_125KHZ))
                },
                label = { Text("Continuous unmodulated 125 kHz") },
                modifier = Modifier.fillMaxWidth()
            )
            TireSlider(
                label = "LF duration",
                value = state.durationMs,
                range = TireKickerInputs.MIN_LF_DURATION_MS..maxLfDurationMs,
                onChange = { onChange(state.copy(durationMs = it)) }
            )
            Text("TPMS receive frequencies", style = MaterialTheme.typography.labelLarge)
            TireKickerFrequencyChoice.values().forEach { choice ->
                FilterChip(
                    selected = state.frequencyChoice == choice,
                    onClick = { onChange(state.copy(frequencyChoice = choice)) },
                    label = { Text(choice.label) },
                    modifier = Modifier.fillMaxWidth()
                )
            }
            if (state.frequencyChoice != TireKickerFrequencyChoice.LF_ONLY) {
                TireSlider(
                    label = "Pre-listen per frequency",
                    value = state.preListenMs,
                    range = 0..TireKickerInputs.MAX_PRE_LISTEN_MS,
                    onChange = { onChange(state.copy(preListenMs = it)) }
                )
                TireSlider(
                    label = "Post-listen per frequency",
                    value = state.postListenMs,
                    range = 0..TireKickerInputs.MAX_POST_LISTEN_MS,
                    onChange = { onChange(state.copy(postListenMs = it)) }
                )
            }
            Text(
                tireKickerScheduleSummary(state),
                style = MaterialTheme.typography.bodyMedium
            )
            Text(
                "Schedule budget: ${state.totalScheduledMs}/${TireKickerInputs.MAX_SCHEDULE_MS} ms. " +
                    "NO_RESPONSE means no decoded response evidence in a covered window, not sensor absence.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                tireKickerPeerEvidence(peerStatus),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.tertiary
            )
            problem?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
private fun TireSlider(
    label: String,
    value: Int,
    range: IntRange,
    onChange: (Int) -> Unit
) {
    Column {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            Text("$value ms", style = MaterialTheme.typography.bodyMedium)
        }
        Slider(
            value = value.toFloat().coerceIn(range.first.toFloat(), range.last.toFloat()),
            onValueChange = { onChange(it.toInt()) },
            valueRange = range.first.toFloat()..range.last.toFloat(),
            modifier = Modifier.semantics {
                contentDescription = label
                stateDescription = "$value milliseconds"
            }
        )
    }
}
