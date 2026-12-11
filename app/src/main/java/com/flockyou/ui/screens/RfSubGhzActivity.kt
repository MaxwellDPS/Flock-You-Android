package com.flockyou.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import com.flockyou.data.model.ThreatLevel
import com.flockyou.scanner.flipper.FlipperSubGhzScanStatus
import com.flockyou.ui.theme.FlockTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.scan

/*
 * "Sub-GHz activity" of the RF sensor screen (Rf.dc.html): one bar per sub-GHz band (315 / 433 / 868 / 915 MHz)
 * built from the Flipper's live scanner status (MainViewModel.flipperSubGhzScanStatus). Readings are folded into
 * [SubGhzActivity] on Dispatchers.Default (never in composition); the card only draws the result.
 */

/** Centre frequencies of the bands shown, in MHz, in display order. */
internal val SUB_GHZ_BANDS_MHZ = listOf(315, 433, 868, 915)

/** RSSI mapped to an empty bar / a full bar. */
private const val BAR_FLOOR_DBM = -100
private const val BAR_CEILING_DBM = -40

/** Latest reading above this is "busy", above [NORMAL_DBM] "normal", else "quiet". */
private const val BUSY_DBM = -60
private const val NORMAL_DBM = -80

/** What the Flipper last reported on one band. Times are phone time (the status timestamp is Flipper uptime). */
@Immutable
internal data class SubGhzBandReading(
    val centerMhz: Int,
    val lastRssi: Int? = null,
    val lastFrequencyHz: Long? = null,
    val peakRssi: Int? = null,
    val peakFrequencyHz: Long? = null,
    val floorRssi: Int? = null,
    val samples: Long = 0,
    val jamming: Boolean = false,
    val lastSeenMs: Long? = null
)

/** Per-band readings plus the latest raw scanner status (for Technical details). */
@Immutable
internal data class SubGhzActivity(
    val bands: List<SubGhzBandReading> = SUB_GHZ_BANDS_MHZ.map { SubGhzBandReading(it) },
    val latest: FlipperSubGhzScanStatus? = null,
    val latestAtMs: Long? = null
) {
    val hasData: Boolean get() = latest != null

    /** Loudest reading seen on any band, or null. */
    val peak: SubGhzBandReading? get() = bands.filter { it.peakRssi != null }.maxByOrNull { it.peakRssi ?: Int.MIN_VALUE }

    /** Quietest reading seen on any band (the noise floor), or null. */
    val floor: SubGhzBandReading? get() = bands.filter { it.floorRssi != null }.minByOrNull { it.floorRssi ?: Int.MAX_VALUE }

    companion object {
        val EMPTY = SubGhzActivity()
    }
}

/** Band (centre MHz) a frequency belongs to; null outside the Flipper's sub-GHz ranges. Pure, for tests. */
internal fun subGhzBandFor(frequencyHz: Long): Int? {
    val mhz = frequencyHz / 1_000_000.0
    return when {
        mhz < 280.0 || mhz > 960.0 -> null
        mhz < 360.0 -> 315
        mhz < 600.0 -> 433
        mhz < 895.0 -> 868
        else -> 915
    }
}

/** [activity] with [status] folded in. Pure, for tests. */
internal fun SubGhzActivity.plus(status: FlipperSubGhzScanStatus, nowMs: Long): SubGhzActivity {
    val band = subGhzBandFor(status.currentFrequency)
    val rssi = status.currentRssi
    val updated = if (band == null) bands else bands.map { reading ->
        if (reading.centerMhz != band) return@map reading
        val newPeak = reading.peakRssi == null || rssi > reading.peakRssi
        reading.copy(
            lastRssi = rssi,
            lastFrequencyHz = status.currentFrequency,
            peakRssi = if (newPeak) rssi else reading.peakRssi,
            peakFrequencyHz = if (newPeak) status.currentFrequency else reading.peakFrequencyHz,
            floorRssi = reading.floorRssi?.let { minOf(it, rssi) } ?: rssi,
            samples = reading.samples + 1,
            jamming = status.jammingDetected,
            lastSeenMs = nowMs
        )
    }
    return copy(bands = updated, latest = status, latestAtMs = nowMs)
}

/** Readings of [statusFlow] folded on Dispatchers.Default. */
internal fun subGhzActivityFlow(statusFlow: StateFlow<FlipperSubGhzScanStatus?>): Flow<SubGhzActivity> =
    statusFlow.filterNotNull()
        .scan(SubGhzActivity.EMPTY) { acc, status -> acc.plus(status, System.currentTimeMillis()) }
        .flowOn(Dispatchers.Default)

/** Bar fill 0..1 for an RSSI. Pure, for tests. */
internal fun subGhzBarFraction(rssi: Int?): Float {
    if (rssi == null) return 0f
    return ((rssi - BAR_FLOOR_DBM).toFloat() / (BAR_CEILING_DBM - BAR_FLOOR_DBM)).coerceIn(0f, 1f)
}

/** One word for a band: "jamming", "busy", "normal", "quiet" or "no data". Pure, for tests. */
internal fun subGhzActivityWord(reading: SubGhzBandReading): String {
    val rssi = reading.lastRssi
    return when {
        reading.jamming -> "jamming"
        rssi == null -> "no data"
        rssi > BUSY_DBM -> "busy"
        rssi > NORMAL_DBM -> "normal"
        else -> "quiet"
    }
}

/**
 * The "Sub-GHz activity" card: one row per band (mono label, bar in the RF hue, one word). A jamming band is drawn
 * in the HIGH severity colour. Without readings it says why ([emptyText]).
 */
@Composable
internal fun RfSubGhzActivityCard(activity: SubGhzActivity, emptyText: String?) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = FlockTheme.shapes.md,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(FlockTheme.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
        ) {
            activity.bands.forEach { reading -> SubGhzBandRow(reading) }
            if (emptyText != null) {
                Text(
                    text = emptyText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun SubGhzBandRow(reading: SubGhzBandReading) {
    val word = subGhzActivityWord(reading)
    val fraction = subGhzBarFraction(reading.lastRssi)
    val fill = if (reading.jamming) FlockTheme.colors.threat(ThreatLevel.HIGH).accent else FlockTheme.colors.protocolRf
    val label = "${reading.centerMhz} MHz"
    val spoken = buildString {
        append("$label: $word")
        reading.lastRssi?.let { append(", $it dBm") }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            // One node per band; the bar colour (jamming) and length are in the spoken word and dBm.
            .clearAndSetSemantics { contentDescription = spoken },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
    ) {
        Text(
            text = label,
            style = FlockTheme.typography.dataSmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.width(FlockTheme.sizes.avatar + FlockTheme.spacing.lg)
        )
        Box(
            modifier = Modifier
                .weight(1f)
                .height(FlockTheme.spacing.sm)
                .clip(FlockTheme.shapes.full)
                .background(MaterialTheme.colorScheme.surfaceVariant)
        ) {
            if (fraction > 0f) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(fraction)
                        .height(FlockTheme.spacing.sm)
                        .clip(FlockTheme.shapes.full)
                        .background(fill)
                )
            }
        }
        Text(
            text = word,
            style = MaterialTheme.typography.bodySmall,
            color = if (reading.jamming) FlockTheme.colors.threat(ThreatLevel.HIGH).text
            else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
