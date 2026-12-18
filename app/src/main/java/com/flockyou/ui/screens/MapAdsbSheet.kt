package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Flight
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import com.flockyou.adsb.live.AdsbText
import com.flockyou.adsb.live.LiveAircraft
import com.flockyou.detection.remoteid.GroundPosition
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.StatusChip
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.components.rawFieldsOf
import com.flockyou.ui.components.toIcon
import com.flockyou.ui.theme.FlockTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The aircraft sheet (design-system card "aircraft sheet"): every field the tracker holds,
 * one row per field, always present. A value that was not sent says so in words; a row is
 * never dropped and never shows 0 or a dash. Registration, owner and type come from the
 * registry bundled with the app (AirframeSection); nothing is looked up online unless the user
 * taps a link or "Load picture".
 */

/** Second line of the "Registered to" row: where the name comes from. */
internal const val LE_REGISTRY_SOURCE = "law-enforcement list, FAA registry"

private fun leBasisOf(name: String?): com.flockyou.adsb.detect.LeBasis =
    com.flockyou.adsb.detect.LeBasis.values().firstOrNull { it.name == name } ?: com.flockyou.adsb.detect.LeBasis.AGENCY

/** "Registered to" for registry data, "Listed operator" for the community list. */
internal fun leRegistrantLabel(basis: String?): String =
    if (leBasisOf(basis) == com.flockyou.adsb.detect.LeBasis.COMMUNITY) "Listed operator" else "Registered to"

/** "N881SD · same address as its law-enforcement aircraft · FAA registry, 2026-12-17". */
internal fun leRegistrantNote(a: LiveAircraft): String = listOfNotNull(
    a.leRegistration,
    com.flockyou.adsb.detect.LeRegistryHit.basisNote(leBasisOf(a.leBasis)),
    a.leSource ?: LE_REGISTRY_SOURCE,
).joinToString(" · ")

/** One row of the sheet: [value] with an optional second line, or [missing] when not sent. */
internal data class AircraftField(val label: String, val value: String?, val second: String? = null, val missing: String = AdsbText.NOT_SENT)

/** The rows of the sheet, in order. Pure, so the wording of every empty state is tested. */
internal fun aircraftFields(a: LiveAircraft, user: GroundPosition?, nowMs: Long): List<AircraftField> {
    val lat = a.latitude
    val lon = a.longitude
    val altitude = AdsbText.altitude(a)
    val positionAge = a.positionAgeS
    return listOfNotNull(
        AircraftField("Callsign", a.callsign),
        AircraftField("Aircraft address (ICAO)", a.icaoHex),
        // Only for an address on the built-in law-enforcement list (bundled FAA registry data)
        a.leRegistrant?.let { AircraftField(leRegistrantLabel(a.leBasis), it, leRegistrantNote(a)) },
        AircraftField("Category", AdsbText.category(a.category)),
        AircraftField(
            "Position", positionAge?.let { "received ${AdsbText.ago(it)}" },
            second = if (a.positionStale()) "leaves the map at ${LiveAircraft.EXPIRY_S} s without a message" else null
        ),
        AircraftField(
            "From you",
            if (lat != null && lon != null && user != null) AdsbText.fromYou(user.latitude, user.longitude, lat, lon) else null,
            missing = if (lat == null || lon == null) "unknown without a position" else "unknown without your location"
        ),
        AircraftField("Air or ground", when (a.onGround) { true -> "on the ground"; false -> "in the air"; null -> null }),
        AircraftField("Altitude", altitude?.first, altitude?.second, missing = AdsbText.ALTITUDE_UNKNOWN),
        AircraftField("Ground speed", AdsbText.speed(a.groundSpeedKt)),
        AircraftField("Track (direction of travel)", AdsbText.direction(a.trackDeg)),
        AircraftField("Heading (where the nose points)", AdsbText.direction(a.headingDeg)),
        AircraftField("Climb or descent", AdsbText.verticalRate(a.verticalRateFpm)),
        AircraftField("Airspeed", a.airspeedKt?.let { "$it kt" }, a.airspeedType?.lowercase(Locale.ROOT)),
        AircraftField("Transponder code (squawk)", a.squawk, AdsbText.emergency(a.emergencyState)),
        AircraftField(
            "First heard",
            a.firstSeenWallMs.takeIf { it > 0 }?.let {
                "${SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(it))} · " +
                    AdsbText.ago(((nowMs - it) / 1000).coerceAtLeast(0))
            }
        ),
        AircraftField("Last heard", AdsbText.ago(a.heardAgeS)),
        AircraftField("Messages received", AdsbText.grouped(a.messageCount)),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AdsbAircraftSheetContent(
    state: AdsbMapState,
    icaoHex: String,
    onDismiss: () -> Unit,
    onOpenDetection: (String) -> Unit = {}
) {
    val aircraft = state.ui.snapshot.aircraft.firstOrNull { it.icaoHex == icaoHex }
    val spacing = FlockTheme.spacing
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = spacing.lg)
            .padding(bottom = spacing.lg),
        verticalArrangement = Arrangement.spacedBy(spacing.md)
    ) {
        if (aircraft == null) {
            // Not heard for a minute: the tracker has dropped it
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(icaoHex, style = MaterialTheme.typography.titleLarge.copy(fontFamily = FlockTheme.typography.dataMedium.fontFamily))
                    Text("No longer heard. An aircraft is removed ${LiveAircraft.EXPIRY_S} s after its last message.",
                        style = MaterialTheme.typography.bodyMedium, color = muted)
                }
                IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, contentDescription = "Close") }
            }
            return@Column
        }
        Row(horizontalArrangement = Arrangement.spacedBy(spacing.md), verticalAlignment = Alignment.Top) {
            com.flockyou.ui.components.AircraftGlyph(
                shape = com.flockyou.adsb.live.AircraftShape.of(aircraft.category, aircraft.leAircraftType),
                color = when {
                    !aircraft.hasPosition -> muted
                    aircraft.onGround == true -> FlockTheme.colors.mapAdsbGround
                    else -> FlockTheme.colors.mapAdsbAircraft
                },
                modifier = Modifier.padding(top = spacing.xs).size(FlockTheme.sizes.iconMd)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = aircraft.title,
                    style = MaterialTheme.typography.titleLarge.copy(fontFamily = FlockTheme.typography.dataMedium.fontFamily),
                    modifier = Modifier.semantics { heading() }
                )
                Text(
                    text = if (aircraft.callsign != null) "Aircraft address (ICAO) ${aircraft.icaoHex}"
                    else "Aircraft address (ICAO). No callsign sent.",
                    style = MaterialTheme.typography.bodySmall,
                    color = muted
                )
            }
            IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, contentDescription = "Close") }
        }
        val flagged = aircraft.flaggedLevel
        FlowRow(horizontalArrangement = Arrangement.spacedBy(spacing.sm), verticalArrangement = Arrangement.spacedBy(spacing.xs)) {
            // Also a detection: the usual badge carries the severity
            if (flagged != null) com.flockyou.ui.components.ThreatBadge(flagged)
            val age = aircraft.positionAgeS
            if (age == null) {
                StatusChip("No position sent", StatusTone.INACTIVE)
                StatusChip("Not on the map", StatusTone.INACTIVE)
            } else {
                if (aircraft.onGround == true) StatusChip("On the ground", StatusTone.INACTIVE)
                else StatusChip("In the air", StatusTone.ACTIVE)
                StatusChip(
                    label = AdsbText.positionChip(age),
                    tone = if (aircraft.positionStale()) StatusTone.WARNING else StatusTone.INFO,
                    icon = Icons.Default.History
                )
            }
            if (state.ui.snapshot.isDemo) StatusChip("Demo traffic", StatusTone.WARNING)
        }
        val detectionId = aircraft.detectionId
        if (flagged != null && detectionId != null) {
            AircraftDetectionBanner(
                level = flagged,
                headline = aircraft.detectionHeadline ?: "Flagged as a surveillance aircraft",
                onOpen = {
                    onDismiss()
                    onOpenDetection(detectionId)
                }
            )
        }
        val fields = remember(aircraft, state.ui.user, state.ui.nowMs) {
            aircraftFields(aircraft, state.ui.user, state.ui.nowMs)
        }
        Column { fields.forEach { AircraftFieldRow(it) } }
        // Public pages about this aircraft; made-up demo traffic has none
        if (!state.ui.snapshot.isDemo) {
            // The airframe this address belongs to, from the bundled US registry
            val airframe by com.flockyou.ui.screens.settings.rememberAirframe(aircraft.icaoHex)
            com.flockyou.ui.screens.settings.AirframeSection(airframe)
            com.flockyou.ui.screens.settings.AircraftLookupSection(
                aircraft.icaoHex, aircraft.leRegistration ?: airframe.airframe?.registration
            )
        }
        if (!aircraft.hasPosition) {
            Text(AdsbText.NO_POSITION_NOTE, style = MaterialTheme.typography.bodySmall, color = muted)
        }
        if (state.ui.snapshot.isDemo) AdsbNote(AdsbText.DEMO_NOTE, emphasised = true)
        AdsbNote(AdsbText.NOT_AUTHENTICATED)
        if (aircraft.hasPosition) {
            Row(horizontalArrangement = Arrangement.spacedBy(spacing.sm)) {
                Icon(Icons.Default.Lock, contentDescription = null, tint = muted, modifier = Modifier.size(FlockTheme.sizes.iconSm))
                Text(AdsbText.PRIVACY, style = MaterialTheme.typography.bodySmall, color = muted, modifier = Modifier.weight(1f))
            }
        }
        TechnicalDetailsSection(visibleInSimpleMode = false) {
            val raw = remember(aircraft) { rawFieldsOf("aircraft" to aircraft.copy(trail = emptyList())) }
            com.flockyou.ui.components.KeyValueRow(
                label = "Coordinates",
                value = aircraft.latitude?.let { lat -> aircraft.longitude?.let { lon -> String.format(Locale.US, "%.5f, %.5f", lat, lon) } }
            )
            com.flockyou.ui.components.KeyValueRow(label = "Trail points", value = (aircraft.trail.size / 2).toString())
            RawFieldsSection(fields = raw)
        }
    }
}

@Composable
private fun AircraftFieldRow(field: AircraftField) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = FlockTheme.sizes.rowMinHeight)
            .semantics(mergeDescendants = true) {}
            .padding(vertical = FlockTheme.spacing.xs),
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = field.label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
        Column(modifier = Modifier.weight(1.2f), horizontalAlignment = Alignment.End) {
            if (field.value == null) {
                // Not a measurement: plain text, muted, so it does not read as one
                Text(field.missing, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.End)
            } else {
                Text(field.value, style = FlockTheme.typography.dataMedium, textAlign = TextAlign.End)
                field.second?.let {
                    Text(it, style = FlockTheme.typography.dataSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.End)
                }
            }
        }
    }
}

/**
 * Severity banner of an aircraft that is also a detection (design card "aircraft sheet"): what
 * it was flagged for, that ADS-B can be faked, and the way to the detection.
 */
@Composable
private fun AircraftDetectionBanner(level: com.flockyou.data.model.ThreatLevel, headline: String, onOpen: () -> Unit) {
    val colors = FlockTheme.colors.threat(level)
    androidx.compose.material3.Surface(
        color = colors.container,
        contentColor = colors.onContainer,
        shape = FlockTheme.shapes.sm,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(FlockTheme.spacing.md), verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)) {
            Row(horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm), verticalAlignment = Alignment.Top) {
                Icon(
                    imageVector = level.toIcon(),
                    contentDescription = null,
                    tint = colors.onContainer,
                    modifier = Modifier.size(FlockTheme.sizes.iconSm)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(headline, style = MaterialTheme.typography.titleSmall, color = colors.onContainer)
                    Text(
                        "An aircraft can send any address and any position, so this is an indication, not proof.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onContainer
                    )
                }
            }
            androidx.compose.material3.TextButton(onClick = onOpen, modifier = Modifier.align(Alignment.End)) {
                Text("Open detection")
            }
        }
    }
}
