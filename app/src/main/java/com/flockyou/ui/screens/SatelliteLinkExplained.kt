package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import com.flockyou.monitoring.SatelliteMonitor
import com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionEvent
import com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionState
import com.flockyou.monitoring.SatelliteMonitor.SatelliteModemState
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.UiTimeFormat
import com.flockyou.ui.components.viz.TechBands
import com.flockyou.ui.theme.FlockTheme
import kotlinx.coroutines.delay

/*
 * The satellite link in plain words: each value the screen shows about the link, with one line saying what
 * the value means. Used by the Overview link grid and by the Signal and Serving cell cards of the Satellite
 * link tab. The models are pure (no Compose, no clock but the one passed in) so they can be unit tested.
 */

private val NtnBands = SatelliteMonitor.Companion.NTNBands

/**
 * One value with its explanation.
 *
 * @property sinceMs when set, the value shown is the time elapsed since this wall time, counted on screen
 */
@Immutable
internal data class SatLinkField(
    val label: String,
    val value: String,
    val note: String? = null,
    val sinceMs: Long? = null
)

/** "310260" as "310 260" (country code, operator code); anything that is not a PLMN is returned as it is. */
internal fun satPlmnText(plmn: String): String =
    if (plmn.length in 5..6 && plmn.all { it.isDigit() }) "${plmn.take(3)} ${plmn.drop(3)}" else plmn

/** "-95 dBm · Medium" on the app's own cellular scale ([TechBands.cellularDbm]). */
internal fun satDbmText(dbm: Int): String {
    val word = TechBands.cellularDbm.firstOrNull { dbm >= it.from && dbm < it.to }?.label
        ?: if (dbm >= TechBands.cellularDbm.last().to) TechBands.cellularDbm.last().label else TechBands.cellularDbm.first().label
    return "$dbm dBm · $word"
}

internal fun satModemStateNote(state: SatelliteModemState): String? = when (state) {
    SatelliteModemState.UNKNOWN -> null
    SatelliteModemState.IDLE -> "The satellite radio is on and waiting. Nothing is being sent."
    SatelliteModemState.LISTENING -> "The satellite radio is listening for an incoming message."
    SatelliteModemState.NOT_CONNECTED -> "The satellite radio is on but has not reached a satellite."
    SatelliteModemState.CONNECTED -> "The satellite radio has reached a satellite."
    SatelliteModemState.DATAGRAM_TRANSFERRING -> "A message is being sent or received over satellite."
    SatelliteModemState.DATAGRAM_RETRYING -> "A satellite message failed and is being sent again."
    SatelliteModemState.DISABLED -> "The satellite radio is switched off."
}

/** The still-open history event of the current connection, if the monitor has it. */
private fun openEvent(state: SatelliteConnectionState, history: List<SatelliteConnectionEvent>): SatelliteConnectionEvent? {
    val since = state.connectedSince ?: return null
    return history.lastOrNull { it.timestamp == since }
}

/**
 * The fields of the Overview "Satellite link" card that describe the link right now: while connected, how
 * long and on which network code; between connections, the ground network the phone is on instead.
 * The card's own fields (Connection, Network, Satellite-capable, Unexpected handoffs) come before these.
 */
internal fun satLiveLinkFields(
    state: SatelliteConnectionState?,
    history: List<SatelliteConnectionEvent>
): List<SatLinkField> = buildList {
    if (state == null) return@buildList
    if (state.isConnected) {
        state.connectedSince?.let { since ->
            add(
                SatLinkField(
                    label = "Connected for",
                    value = "",
                    note = "Since ${UiTimeFormat.format(since, "HH:mm")}",
                    sinceMs = since
                )
            )
        }
        state.operatorName?.takeIf { it.isNotBlank() }?.let { operator ->
            val isCode = operator.all { it.isDigit() }
            add(
                SatLinkField(
                    label = if (isCode) "Network code" else "Operator",
                    value = satPlmnText(operator),
                    note = if (isCode) "Country code and operator code the network broadcasts (PLMN)." else null
                )
            )
        }
        openEvent(state, history)?.terrestrialSignalAtSwitch?.let { dbm ->
            add(
                SatLinkField(
                    label = "Tower signal before",
                    value = satDbmText(dbm),
                    note = "The last usable ground-tower signal seen before the switch to satellite."
                )
            )
        }
    } else {
        val ground = state.terrestrial
        ground?.plmn?.let { plmn ->
            add(
                SatLinkField(
                    label = "Network code",
                    value = satPlmnText(plmn),
                    note = "Country code and operator code of the ground network (PLMN)."
                )
            )
        }
        ground?.signalDbm?.let { dbm ->
            add(
                SatLinkField(
                    label = "Tower signal",
                    value = satDbmText(dbm),
                    note = "Strength of the ground network. Closer to zero is stronger."
                )
            )
        }
    }
    state.provisioned?.let { provisioned ->
        add(
            SatLinkField(
                label = "Set up for satellite",
                value = if (provisioned) "Yes" else "No",
                note = if (provisioned) {
                    "The carrier has enabled satellite service for this phone (provisioned)."
                } else {
                    "The carrier has not enabled satellite service for this phone (not provisioned)."
                }
            )
        )
    }
    satModemStateNote(state.modemState)?.let { note ->
        add(SatLinkField(label = "Satellite radio", value = satModemStateLabel(state.modemState), note = note))
    }
}

/** Signal of the satellite link, strongest summary first. Only what the phone reported. */
internal fun satLinkSignalFields(state: SatelliteConnectionState): List<SatLinkField> = buildList {
    val ci = state.cellInfo
    val level = state.signalStrength ?: state.ntnSignalStrength?.level
    level?.let {
        add(SatLinkField("Level", "$it of 4", "Android's own scale. 0 is no signal, 4 is strongest."))
    }
    (state.ntnSignalStrength?.dbm ?: ci?.signalStrength?.dbm)?.let {
        add(SatLinkField("Strength", "$it dBm", "Received power. Closer to zero is stronger."))
    }
    ci?.ssRsrp?.let {
        add(SatLinkField("Reference power (SS-RSRP)", "$it dBm", "Power of the cell's reference signal. Closer to zero is stronger."))
    }
    ci?.ssRsrq?.let {
        add(SatLinkField("Reference quality (SS-RSRQ)", "$it dB", "How clean that reference signal is. Closer to zero is better."))
    }
    ci?.ssSinr?.let {
        add(SatLinkField("Signal to noise (SS-SINR)", "$it dB", "The signal compared with noise and interference. Higher is better."))
    }
}

/** The cell the phone is registered on. Only what the phone reported (5G cells, location permission). */
internal fun satServingCellFields(state: SatelliteConnectionState): List<SatLinkField> = buildList {
    val ci = state.cellInfo
    ci?.plmn?.let {
        add(SatLinkField("Network code (PLMN)", satPlmnText(it), "Country code and operator code the cell broadcasts."))
    }
    val nrarfcn = ci?.nrarfcn ?: state.nrarfcn
    if (nrarfcn != null) {
        satFrequencyText(nrarfcn)?.let {
            add(SatLinkField("Frequency", it, "Radio frequency of the cell, worked out from its channel number."))
        }
        add(SatLinkField("Channel (NR-ARFCN)", nrarfcn.toString(), "The 5G channel number of the cell."))
        val band = NtnBands.getNtnBandFromArfcn(nrarfcn)
        add(
            if (band != null) {
                SatLinkField(
                    "Band",
                    band,
                    "A band set aside for satellite service. Ground networks use parts of it too, so it is " +
                        "consistent with a satellite but does not prove one."
                )
            } else {
                SatLinkField(
                    "Band",
                    "Not a satellite band",
                    "Usual for direct-to-cell services, which reuse the carrier's ground frequencies."
                )
            }
        )
    }
    ci?.tac?.let {
        add(SatLinkField("Tracking area (TAC)", it.toString(), "The group of cells the phone is registered in."))
    }
    ci?.nci?.let {
        add(SatLinkField("Cell ID (NCI)", it.toString(), "This cell's own ID on the network."))
    }
    ci?.pci?.let {
        add(SatLinkField("Physical cell ID (PCI)", it.toString(), "A short ID that tells neighbouring cells apart. Networks reuse it."))
    }
}

/** The value of [field]: its text, or the time since [SatLinkField.sinceMs], refreshed every second. */
@Composable
internal fun satLinkFieldValue(field: SatLinkField): String {
    val since = field.sinceMs ?: return field.value
    val now by produceState(initialValue = System.currentTimeMillis(), since) {
        while (true) {
            value = System.currentTimeMillis()
            delay(1_000)
        }
    }
    return satDurationText(now - since)
}

/** A card of explained rows: label and value on one line, the explanation under it. */
@Composable
internal fun SatelliteExplainedCard(title: String, fields: List<SatLinkField>, footer: String? = null) {
    SatelliteCard(title = title) {
        Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
            fields.forEach { field ->
                Column(modifier = Modifier.semantics(mergeDescendants = true) {}) {
                    KeyValueRow(label = field.label, value = satLinkFieldValue(field))
                    field.note?.let { note ->
                        Text(
                            text = note,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            footer?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = FlockTheme.spacing.xs)
                )
            }
        }
    }
}
