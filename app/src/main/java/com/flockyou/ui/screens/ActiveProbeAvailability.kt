package com.flockyou.ui.screens

import com.flockyou.config.OemFeatureFlags
import com.flockyou.scanner.flipper.FlipperProbeProtocol
import com.flockyou.scanner.flipper.FlipperStatusResponse
import com.flockyou.scanner.probes.ProbeCatalog
import com.flockyou.scanner.probes.ProbeDefinition
import com.flockyou.scanner.probes.ProbeType
import com.flockyou.scanner.probes.passive.PassiveProbeRegistry
import com.flockyou.scanner.probes.passive.PassiveProbeSpec

/** UI availability is evidence-based: absent status is unknown, not a missing radio. */
data class ProbeUiAvailability(val enabled: Boolean, val reason: String?)

internal fun probeImplementedBit(status: FlipperStatusResponse, probeType: Int): Boolean {
    val bit = probeType - 0x0e
    return bit in 0..63 && status.implementedProbes and (1UL shl bit) != 0UL
}

internal fun supportsCorrelatedProbe(status: FlipperStatusResponse?, probeType: Int): Boolean =
    status != null && status.hasProbeStatusTail &&
        status.probeSchemaVersion >= FlipperProbeProtocol.SCHEMA && probeImplementedBit(status, probeType)

/**
 * What a row of the probe list shows. A transmitting probe: [probeAvailability]. A passive
 * probe is a listener, not a transmission: its row stays enabled and opens the listener
 * sheet, with or without a Flipper, the master toggle or the Flipper's arm; what it cannot
 * do is said by its [PassiveProbeSpec] (the sheet shows the same reason in full).
 */
internal fun probeRowAvailability(
    probe: ProbeDefinition,
    flipperConnected: Boolean,
    status: FlipperStatusResponse?,
    passiveSpec: PassiveProbeSpec? = PassiveProbeRegistry.get(probe.id)
): ProbeUiAvailability {
    if (probe.type != ProbeType.PASSIVE) return probeAvailability(probe, flipperConnected, status)
    if (passiveSpec == null) return ProbeUiAvailability(false, "No listener for this probe in this release")
    return ProbeUiAvailability(true, passiveSpec.unavailableReason?.let { "Unavailable: $it" })
}

/**
 * A row can be tapped. Passive: its category toggle only (never the active-probe master
 * toggle or its authorization). Transmitting: category, master toggle and availability.
 */
internal fun probeRowEnabled(
    probe: ProbeDefinition,
    categoryEnabled: Boolean,
    transmitEnabled: Boolean,
    availability: ProbeUiAvailability
): Boolean = categoryEnabled && availability.enabled &&
    (probe.type == ProbeType.PASSIVE || transmitEnabled)

private const val EXT_RADIO_CAP_ZIGBEE_BIT = 11 // external_radio.h EXT_RADIO_CAP_ZIGBEE

/**
 * Why a probe can run on no supported setup, or null. No ESP32 firmware for the Flipper sets the
 * Zigbee capability; a board that does report it is believed.
 */
private fun neverRunnableReason(probeId: String, status: FlipperStatusResponse?): String? = when (probeId) {
    "zigbee_knocker" -> {
        val reported = status != null && status.hasProbeStatusTail && status.wifiBoardConnected &&
            status.externalCapabilities and (1U shl EXT_RADIO_CAP_ZIGBEE_BIT) != 0U
        if (reported) null else "no supported ESP32 board has a Zigbee (802.15.4) radio"
    }
    "master_key" -> "Flock Bridge does not implement iButton emulation"
    else -> null
}

internal fun probeAvailability(
    probe: ProbeDefinition,
    flipperConnected: Boolean,
    status: FlipperStatusResponse?
): ProbeUiAvailability {
    // Never runnable as a transmission. Its row is a listener: see probeRowAvailability
    if (probe.type == ProbeType.PASSIVE) return ProbeUiAvailability(false, "Passive listener; nothing to transmit")
    if (probe.id == ProbeCatalog.WIFI_PRESENCE_CHECK.id) {
        val enabled = OemFeatureFlags.WIFI_MONITOR_ENABLED
        return ProbeUiAvailability(
            enabled,
            if (enabled) "Run from a WiFi detection on an OEM monitor-daemon image"
            else "WiFi Presence Check requires an OEM monitor-daemon build"
        )
    }
    // Cannot run whatever is connected, so this comes before "disconnected"
    neverRunnableReason(probe.id, status)?.let { return ProbeUiAvailability(false, "Unavailable: $it") }
    if (!flipperConnected) return ProbeUiAvailability(false, "Flipper Zero disconnected")
    val probeType = probeMessageType(probe.id)
    if (probeType == null) {
        val catalogOnly = probe.id == "optical_bridge" || probe.id == "wire_tap"
        return ProbeUiAvailability(
            false,
            if (catalogOnly) "Catalog only; app execution not yet implemented"
            else "App input required; no runnable input in this release"
        )
    }
    if (status == null) return ProbeUiAvailability(true, "Capability/arm status not yet reported")
    if (!status.hasProbeStatusTail) {
        return ProbeUiAvailability(true, "Older firmware; capabilities unknown, using legacy replies when sent")
    }
    if (!probeImplementedBit(status, probeType)) {
        return ProbeUiAvailability(false, "Firmware does not route this probe through the probe worker")
    }
    val capability = when (probe.id) {
        "honey_potter" -> 0 // bundled external_radio.h EXT_RADIO_CAP_WIFI_SCAN
        "blueforce_handshake" -> 6 // EXT_RADIO_CAP_BLE_SCAN
        "zigbee_knocker" -> EXT_RADIO_CAP_ZIGBEE_BIT
        else -> null
    }
    if (capability != null && status.wifiBoardConnected && status.externalProtocolVersion > 0 &&
        status.externalCapabilities and (1U shl capability) == 0U
    ) {
        return ProbeUiAvailability(false, "Connected external radio does not report the required capability")
    }
    // wifiBoardConnected is the Flipper's live answer (it is in every status response, old
    // or new), so "false" is known, not unknown: no external radio is attached. The radio's
    // protocol version is 0 exactly then, so it must not be a condition here.
    if (capability != null && !status.wifiBoardConnected) {
        return ProbeUiAvailability(false, "Required external radio is not connected")
    }
    if (status.probeSchemaVersion == 0) {
        return ProbeUiAvailability(true, "Reduced envelope support; using legacy replies")
    }
    return ProbeUiAvailability(true, if (!status.probesArmed) "Probes are disarmed on the Flipper" else null)
}
