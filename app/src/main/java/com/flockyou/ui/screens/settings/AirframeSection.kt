package com.flockyou.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import com.flockyou.adsb.airframe.AirframeText
import com.flockyou.adsb.airframe.FaaAirframe
import com.flockyou.adsb.airframe.FaaAirframeDb
import com.flockyou.adsb.airframe.FaaAirframeInfo
import com.flockyou.ui.components.headingSemantics
import com.flockyou.ui.theme.FlockTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * What the bundled US registry says about an aircraft address.
 *
 * @property loaded false until the lookup has run
 * @property info the registry file; `entries == 0` when it could not be read
 */
data class AirframeLookup(
    val loaded: Boolean = false,
    val airframe: FaaAirframe? = null,
    val info: FaaAirframeInfo = FaaAirframeInfo(),
)

/** Looks [icaoHex] up in the bundled registry, off the main thread. Nothing leaves the phone. */
@Composable
fun rememberAirframe(icaoHex: String): State<AirframeLookup> {
    val context = LocalContext.current.applicationContext
    return produceState(AirframeLookup(), icaoHex) {
        value = withContext(Dispatchers.IO) {
            val db = FaaAirframeDb.get(context)
            AirframeLookup(loaded = true, airframe = db.lookup(icaoHex), info = db.info)
        }
    }
}

/**
 * "Airframe": registration, make and model, engine, year, serial number and registrant of the
 * aircraft this address belongs to, from the bundled FAA registry. Shared by the live aircraft
 * sheet, the history sheet and the aircraft detection. Draws nothing until the lookup has run
 * or when the registry file is missing; an address that is not in it gets one line saying so.
 */
@Composable
fun AirframeSection(lookup: AirframeLookup, modifier: Modifier = Modifier) {
    if (!lookup.loaded || lookup.info.entries == 0) return
    val spacing = FlockTheme.spacing
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(spacing.xs)) {
        Text(AirframeText.TITLE, style = MaterialTheme.typography.titleSmall, modifier = Modifier.headingSemantics())
        val airframe = lookup.airframe
        if (airframe == null) {
            Text(AirframeText.NOT_LISTED, style = MaterialTheme.typography.bodySmall, color = muted)
        } else {
            SelectionContainer {
                Column { AirframeText.rows(airframe).forEach { AirframeRowView(it.label, it.value, it.second) } }
            }
            Text(AirframeText.CAVEAT, style = MaterialTheme.typography.bodySmall, color = muted)
        }
        Text(AirframeText.source(lookup.info), style = MaterialTheme.typography.bodySmall, color = muted)
    }
}

@Composable
private fun AirframeRowView(label: String, value: String, second: String?) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {}
            .padding(vertical = FlockTheme.spacing.xs),
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md),
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
        Column(modifier = Modifier.weight(1.4f), horizontalAlignment = Alignment.End) {
            Text(value, style = FlockTheme.typography.dataMedium, textAlign = TextAlign.End)
            second?.let {
                Text(
                    it, style = FlockTheme.typography.dataSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.End
                )
            }
        }
    }
}
