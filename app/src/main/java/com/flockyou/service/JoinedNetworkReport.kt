package com.flockyou.service

import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.RogueWifiMonitor.AnomalyConfidence
import com.flockyou.service.RogueWifiMonitor.WifiAnomalyType

/**
 * Turns a [LinkAssessment] into the texts and types of a [RogueWifiMonitor.WifiAnomaly], which
 * is how joined-network findings reach storage, alerts, the automation broadcast and the
 * WiFi security screen. Pure Kotlin.
 */
internal object JoinedNetworkReport {

    /** Anomaly types produced by the joined-network monitor (settings gate, detection mapping). */
    val ANOMALY_TYPES: Set<WifiAnomalyType> = setOf(
        WifiAnomalyType.NETWORK_MITM,
        WifiAnomalyType.GATEWAY_CHANGE,
        WifiAnomalyType.DNS_TAMPERING,
        WifiAnomalyType.SECURITY_DOWNGRADE,
        WifiAnomalyType.ACCESS_POINT_CHANGE,
        WifiAnomalyType.LINK_STATE_ANOMALY
    )

    private val SECURITY_INDICATORS = setOf(LinkIndicatorType.SECURITY_DOWNGRADE, LinkIndicatorType.SECURITY_WEAKENED)

    /** Independent kinds of evidence make it an interception finding; one kind keeps its own name. */
    fun anomalyType(a: LinkAssessment): WifiAnomalyType {
        val categories = a.categories
        if (categories.size >= 2) return WifiAnomalyType.NETWORK_MITM
        return when (categories.firstOrNull()) {
            LinkIndicatorCategory.GATEWAY -> WifiAnomalyType.GATEWAY_CHANGE
            LinkIndicatorCategory.DNS -> WifiAnomalyType.DNS_TAMPERING
            // "Security downgrade" only when the security was measured as weaker; a move to
            // unfamiliar hardware with the same security is named for what it is
            LinkIndicatorCategory.ACCESS_POINT ->
                if (a.indicators.any { it.type in SECURITY_INDICATORS }) WifiAnomalyType.SECURITY_DOWNGRADE
                else WifiAnomalyType.ACCESS_POINT_CHANGE
            else -> WifiAnomalyType.LINK_STATE_ANOMALY
        }
    }

    fun detectionMethod(type: WifiAnomalyType): DetectionMethod? = when (type) {
        WifiAnomalyType.NETWORK_MITM -> DetectionMethod.WIFI_NETWORK_MITM
        WifiAnomalyType.GATEWAY_CHANGE -> DetectionMethod.WIFI_GATEWAY_CHANGE
        WifiAnomalyType.DNS_TAMPERING -> DetectionMethod.WIFI_DNS_TAMPERING
        WifiAnomalyType.SECURITY_DOWNGRADE -> DetectionMethod.WIFI_SECURITY_DOWNGRADE
        // No method of its own: an unfamiliar access point under a known name is a rogue-AP suspect
        WifiAnomalyType.ACCESS_POINT_CHANGE -> DetectionMethod.WIFI_ROGUE_AP
        WifiAnomalyType.LINK_STATE_ANOMALY -> DetectionMethod.WIFI_LINK_STATE_ANOMALY
        else -> null
    }

    /**
     * A weaker access point under a known name is a rogue AP; everything else is evidence of
     * something on the path between the phone and the internet.
     */
    fun deviceType(type: WifiAnomalyType): DeviceType? = when (type) {
        WifiAnomalyType.SECURITY_DOWNGRADE, WifiAnomalyType.ACCESS_POINT_CHANGE -> DeviceType.ROGUE_AP
        in ANOMALY_TYPES -> DeviceType.MAN_IN_MIDDLE
        else -> null
    }

    fun confidence(level: ThreatLevel): AnomalyConfidence = when (level) {
        ThreatLevel.CRITICAL -> AnomalyConfidence.CRITICAL
        ThreatLevel.HIGH -> AnomalyConfidence.HIGH
        ThreatLevel.MEDIUM -> AnomalyConfidence.MEDIUM
        ThreatLevel.LOW, ThreatLevel.INFO -> AnomalyConfidence.LOW
    }

    fun description(a: LinkAssessment): String {
        val network = a.snapshot.ssid?.let { "\"$it\"" } ?: "the connected WiFi network"
        val strongest = a.indicators.maxByOrNull { it.type.weight }?.type?.title.orEmpty()
        val count = a.indicators.map { it.type }.distinct().size
        return when (a.level) {
            ThreatLevel.CRITICAL, ThreatLevel.HIGH ->
                "$count independent signs that traffic on $network is being intercepted or redirected. " +
                    "Strongest: $strongest."
            ThreatLevel.MEDIUM ->
                "$network changed in a way that an on-path attacker would cause. $strongest."
            else -> if (anomalyType(a) == WifiAnomalyType.ACCESS_POINT_CHANGE) {
                "$network is now served by access point hardware not seen on it before. $strongest. " +
                    "An added extender or a replaced router looks the same; it matters if more changes follow."
            } else {
                "$network changed while in use. $strongest. On its own this is usually routine " +
                    "(DHCP renewal, router restart); it matters if more changes follow."
            }
        }
    }

    fun technicalDetails(a: LinkAssessment, gatewayMacReadable: Boolean): String {
        val s = a.snapshot
        return buildString {
            appendLine("Score ${a.score} from ${a.indicators.map { it.type }.distinct().size} indicator(s) in " +
                "${a.categories.size} categor${if (a.categories.size == 1) "y" else "ies"}: " +
                a.categories.joinToString { it.label })
            appendLine("Gateway: ${s.gateways.joinToString().ifEmpty { "none" }}")
            val macs = s.gateways.mapNotNull { gw -> s.gatewayMac(gw)?.let { "$gw at $it" } }
            appendLine(
                when {
                    macs.isNotEmpty() -> "Gateway hardware address: ${macs.joinToString()}"
                    gatewayMacReadable -> "Gateway hardware address: not in the neighbour table"
                    else -> "Gateway hardware address: not readable on this install (needs Android 9 or lower, or a system/OEM build)"
                }
            )
            appendLine("DNS: ${s.dnsServers.joinToString().ifEmpty { "none" }}")
            appendLine(
                "Private DNS: " + when {
                    s.privateDnsActive == null -> "unknown"
                    s.privateDnsServerName != null -> "strict (${s.privateDnsServerName})" + if (s.validated) "" else ", not validated"
                    s.privateDnsActive == true -> "active (opportunistic)"
                    else -> "not in use"
                }
            )
            appendLine("Security: ${s.security.label}")
            appendLine(
                "Validation: " + listOfNotNull(
                    if (s.validated) "validated" else "not validated",
                    "captive portal".takeIf { s.captivePortal },
                    "partial connectivity".takeIf { s.partialConnectivity }
                ).joinToString()
            )
            appendLine("HTTP proxy: ${s.httpProxy ?: "none"}")
            append("VPN: ${if (s.vpnActive) "up" else "not up"}")
        }
    }

    /** Strongest evidence first; one line per indicator. */
    fun factors(a: LinkAssessment): List<String> =
        a.indicators.sortedByDescending { it.type.weight }.map { it.text }
}
