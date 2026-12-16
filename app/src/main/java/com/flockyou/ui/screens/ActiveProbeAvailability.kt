package com.flockyou.ui.screens

import com.flockyou.config.OemFeatureFlags
import com.flockyou.scanner.flipper.FlipperProbeProtocol
import com.flockyou.scanner.flipper.FlipperStatusResponse
import com.flockyou.scanner.probes.ProbeCatalog
import com.flockyou.scanner.probes.ProbeDefinition
import com.flockyou.scanner.probes.ProbeType

/** UI availability is evidence-based: absent status is unknown, not a missing radio. */
data class ProbeUiAvailability(val enabled: Boolean, val reason: String?)

internal fun probeImplementedBit(status: FlipperStatusResponse, probeType: Int): Boolean {
    val bit = probeType - 0x0e
    return bit in 0..63 && status.implementedProbes and (1UL shl bit) != 0UL
}

internal fun supportsCorrelatedProbe(status: FlipperStatusResponse?, probeType: Int): Boolean =
    status != null && status.hasProbeStatusTail &&
        status.probeSchemaVersion >= FlipperProbeProtocol.SCHEMA && probeImplementedBit(status, probeType)

internal fun probeAvailability(
    probe: ProbeDefinition,
    flipperConnected: Boolean,
    status: FlipperStatusResponse?
): ProbeUiAvailability {
    if (probe.type == ProbeType.PASSIVE) return ProbeUiAvailability(false, "Passive catalog entry; run its linked detector")
    if (probe.id == ProbeCatalog.WIFI_PRESENCE_CHECK.id) {
        val enabled = OemFeatureFlags.WIFI_MONITOR_ENABLED
        return ProbeUiAvailability(
            enabled,
            if (enabled) "Run from a WiFi detection on an OEM monitor-daemon image"
            else "WiFi Presence Check requires an OEM monitor-daemon build"
        )
    }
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
        "zigbee_knocker" -> 11 // EXT_RADIO_CAP_ZIGBEE
        else -> null
    }
    if (capability != null && status.wifiBoardConnected && status.externalProtocolVersion > 0 &&
        status.externalCapabilities and (1U shl capability) == 0U
    ) {
        return ProbeUiAvailability(false, "Connected external radio does not report the required capability")
    }
    if (capability != null && !status.wifiBoardConnected && status.externalProtocolVersion > 0) {
        return ProbeUiAvailability(false, "Required external radio is not connected")
    }
    if (status.probeSchemaVersion == 0) {
        return ProbeUiAvailability(true, "Reduced envelope support; using legacy replies")
    }
    return ProbeUiAvailability(true, if (!status.probesArmed) "Probes are disarmed on the Flipper" else null)
}
