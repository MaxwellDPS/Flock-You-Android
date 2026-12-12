package com.flockyou.service

import android.net.wifi.ScanResult
import android.os.Build
import android.util.Log
import com.flockyou.data.model.*
import com.flockyou.service.RogueWifiMonitor.AnomalyConfidence
import com.flockyou.service.RogueWifiMonitor.Companion.COMMON_LEGITIMATE_SSIDS
import com.flockyou.service.RogueWifiMonitor.Companion.JOKE_SURVEILLANCE_SSID_PATTERNS
import com.flockyou.service.RogueWifiMonitor.FollowingNetworkAnalysis
import com.flockyou.service.RogueWifiMonitor.NetworkHistory
import com.flockyou.service.RogueWifiMonitor.NetworkSighting
import com.flockyou.service.RogueWifiMonitor.SuspiciousNetwork
import com.flockyou.service.RogueWifiMonitor.WifiAnomalyType

/**
 * Per-network analysis of [RogueWifiMonitor]: suspicious-network classification, following-network
 * detection with its enrichment text, and OUI manufacturer naming.
 * Extracted for file-size management.
 */

private const val TAG = "RogueWifiMonitor"

internal fun RogueWifiMonitor.analyzeNetwork(result: ScanResult, history: NetworkHistory): SuspiciousNetwork? {
    val bssid = result.BSSID?.uppercase() ?: return null
    @Suppress("DEPRECATION")
    val ssid = result.SSID ?: ""
    val oui = bssid.take(8)

    var suspicionReason: String? = null
    var threatLevel = ThreatLevel.INFO

    // Hidden camera: camera-maker OUI and / or camera-style SSID (rating: HiddenCameraWifiRules)
    val camera = HiddenCameraWifiRules.verdict(ssid, bssid)
    if (camera != null) {
        val manufacturer = getManufacturerFromOui(oui)
        suspicionReason = if (camera.ssidMatch) {
            "Hidden camera SSID pattern: $ssid"
        } else if (camera.genericNameOnly) {
            "Smart device setup-mode name (may be a camera): $ssid"
        } else {
            "Known hidden camera manufacturer ($manufacturer)"
        }
        threatLevel = camera.threatLevel

        // Networks the signature database matches are reported by WifiDetectionHandler.
        // The key carries the rating, so a network first seen by maker only is reported
        // again at once when its name shows it to be a camera.
        val cameraKey = "$bssid|${camera.threatScore}"
        if (!camera.coveredBySignature &&
            hiddenCameraCooldown.tryAcquire(cameraKey, System.currentTimeMillis())
        ) {
            reportAnomaly(
                type = WifiAnomalyType.HIDDEN_CAMERA,
                description = HiddenCameraWifiRules.description(camera),
                technicalDetails = HiddenCameraWifiRules.technicalDetails(camera, ssid, manufacturer),
                ssid = ssid.ifEmpty { null },
                bssid = bssid,
                rssi = WifiRssi.measuredOrNull(result.level),
                confidence = camera.confidence,
                contributingFactors = HiddenCameraWifiRules.factors(camera, manufacturer),
                cooldownKey = cameraKey,
                threatScore = camera.threatScore
            )
        }
    }

    if (ssid.isNotEmpty()) {
        // Check for surveillance van patterns
        // FIRST: Check if this is an obvious JOKE SSID (e.g., "FBI Van", "CIA Surveillance")
        // Real surveillance uses BLAND names, not movie references. Skip jokes entirely.
        val isJokeSsid = JOKE_SURVEILLANCE_SSID_PATTERNS.any { it.matches(ssid) }

        if (!isJokeSsid) {
            // A vendor default SSID is enough on its own; a generic numbered name ("Car-1234")
            // needs a fleet-router OUI or movement to keep the old level, otherwise it is
            // recorded at LOW. Reasoning: VehicleWifiRules.
            val verdict = VehicleWifiRules.surveillanceVanVerdict(ssid, bssid, observedSpreadMeters(bssid, history))
            if (verdict != null) {
                suspicionReason = "Possible surveillance van: $ssid"
                threatLevel = when {
                    verdict.supportedBeyondName -> ThreatLevel.HIGH
                    verdict.corroborated -> ThreatLevel.MEDIUM
                    else -> ThreatLevel.LOW
                }

                reportAnomaly(
                    type = WifiAnomalyType.SURVEILLANCE_VAN,
                    description = if (verdict.corroborated) {
                        "Network matches surveillance vehicle pattern"
                    } else {
                        "Network name resembles a vehicle router (name only)"
                    },
                    technicalDetails = "SSID '$ssid' matches known fleet/surveillance router naming patterns. " +
                        "Real surveillance uses bland names like this - not obvious 'FBI Van' jokes." +
                        if (verdict.corroborated) "" else " Nothing else supports it yet (no fleet router " +
                            "MAC, not seen moving), so it is recorded at low priority.",
                    ssid = ssid,
                    bssid = bssid,
                    rssi = WifiRssi.measuredOrNull(result.level),
                    // HIGH (stored HIGH and notified) needs more than a name: a fleet-router
                    // vendor MAC or movement with the user, the same evidence that makes the
                    // fleet-router OUI match in WifiDetectionHandler HIGH. A vendor default
                    // SSID alone stays MEDIUM, stored without a notification: those routers
                    // are also fitted in shops, buses and kiosks.
                    confidence = when {
                        verdict.supportedBeyondName -> AnomalyConfidence.HIGH
                        verdict.corroborated -> AnomalyConfidence.MEDIUM
                        else -> AnomalyConfidence.LOW
                    },
                    contributingFactors = verdict.factors + listOf(
                        "Manufacturer: ${getManufacturerFromOui(oui)}",
                        "Note: Joke SSIDs like 'FBI Van' are filtered out"
                    ),
                    threatScore = verdict.threatScore
                )
            }
        } else {
            // Log that we skipped a joke SSID (useful for debugging)
            Log.d(TAG, "Skipping joke SSID - not real surveillance")
        }
    }

    // Check for suspiciously strong signals from unknown networks
    if (result.level > effectiveThresholds.suspiciouslyStrongRssi && history.seenCount <= 2) {
        val isLegitimate = COMMON_LEGITIMATE_SSIDS.any {
            ssid.lowercase().contains(it)
        }
        if (!isLegitimate && history.isOpen) {
            suspicionReason = "Very strong signal from unknown open network"
            threatLevel = ThreatLevel.MEDIUM
        }
    }

    // Check for open networks that shouldn't be open
    if (history.isOpen && ssid.isNotEmpty()) {
        val isCommonOpen = COMMON_LEGITIMATE_SSIDS.any {
            ssid.lowercase().contains(it)
        }
        if (!isCommonOpen && !ssid.lowercase().contains("guest") &&
            !ssid.lowercase().contains("free") && !ssid.lowercase().contains("public")) {
            // Open network with non-public name
            if (suspicionReason == null) {
                suspicionReason = "Unexpected open network"
                threatLevel = ThreatLevel.LOW
            }
        }
    }

    if (suspicionReason != null) {
        return SuspiciousNetwork(
            bssid = bssid,
            ssid = ssid,
            rssi = result.level,
            reason = suspicionReason,
            threatLevel = threatLevel,
            firstSeen = history.firstSeen,
            lastSeen = history.lastSeen,
            seenCount = history.seenCount,
            isOpen = history.isOpen,
            frequency = result.frequency,
            latitude = currentLatitude,
            longitude = currentLongitude
        )
    }

    return null
}

/**
 * How far apart (metres) this network has been seen: the phone's positions at its sightings,
 * from the network history and the following-detection sightings.
 */
internal fun RogueWifiMonitor.observedSpreadMeters(bssid: String, history: NetworkHistory): Double {
    val points = ArrayList<Pair<Double, Double>>(history.locationHistory)
    followingNetworks[bssid]?.let { sightings ->
        synchronized(sightings) {
            sightings.mapNotNullTo(points) { s ->
                val lat = s.userLatitude ?: s.latitude
                val lon = s.userLongitude ?: s.longitude
                lat to lon
            }
        }
    }
    return VehicleWifiRules.spreadMeters(points)
}

internal fun RogueWifiMonitor.checkForFollowingNetworks() {
    val now = System.currentTimeMillis()

    // Take a defensive copy of entries to avoid concurrent modification
    // ConcurrentHashMap iteration is weakly consistent, but modifying values during
    // iteration can cause issues, so we collect BSSIDs to clear afterwards
    val bssidsToClear = mutableListOf<String>()

    for ((bssid, sightings) in followingNetworks) {
        // Take a defensive copy of sightings for analysis
        val sightingsSnapshot = synchronized(sightings) { sightings.toList() }
        if (sightingsSnapshot.size < effectiveThresholds.minSightingsForTracking) continue

        // Build enriched following analysis using the snapshot
        val analysis = buildFollowingAnalysis(sightingsSnapshot)

        // Reporting thresholds (distance, confidence, distinct locations, FP suppression)
        // live in WifiFollowingScorer.shouldReport so they can be unit tested.
        val shouldReport = WifiFollowingScorer.shouldReport(
            analysis, minTrackingDistanceMeters, networkHistory[bssid]?.ssid, sightingsSnapshot
        )

        if (shouldReport) {
            val history = networkHistory[bssid]

            // Determine confidence level based on enriched analysis
            // TUNED: Raised thresholds - CRITICAL should be rare
            val confidence = when {
                analysis.followingConfidence >= 85 -> AnomalyConfidence.CRITICAL  // Raised from 80
                analysis.followingConfidence >= 70 -> AnomalyConfidence.HIGH      // Raised from 60
                analysis.followingConfidence >= 55 -> AnomalyConfidence.MEDIUM    // Raised from 40
                else -> AnomalyConfidence.LOW
            }

            // Build enriched description including FP context if relevant
            val distanceMiles = analysis.totalDistanceTraveledMeters / 1609.0
            val description = buildString {
                append("Network appears to be following your movement")
                if (analysis.vehicleMounted) {
                    append(" (vehicle-mounted)")
                } else if (analysis.possibleFootSurveillance) {
                    append(" (possible foot surveillance)")
                }
                append(" for ${String.format("%.1f", distanceMiles)} mi")
                append(" - confidence: ${String.format("%.0f", analysis.followingConfidence)}%")

                // Add FP context for transparency
                if (analysis.falsePositiveLikelihood > 30f) {
                    append(" (FP likelihood: ${String.format("%.0f", analysis.falsePositiveLikelihood)}%)")
                }
            }

            val reported = reportAnomaly(
                type = WifiAnomalyType.FOLLOWING_NETWORK,
                description = description,
                technicalDetails = buildFollowingTechnicalDetails(analysis),
                ssid = history?.ssid,
                bssid = bssid,
                rssi = sightingsSnapshot.lastOrNull()?.rssi,
                confidence = confidence,
                contributingFactors = buildFollowingContributingFactors(analysis),
                followingAnalysis = analysis
            )

            // Clear the evidence only when a report actually went out. A report held back
            // by the cooldown must keep this network's sightings, or its evidence was
            // deleted and it was never alerted.
            if (reported) bssidsToClear.add(bssid)
        } else if (analysis.falsePositiveLikelihood > 50f) {
            // Log suppressed detection for debugging
            Log.d(TAG, "FOLLOWING_NETWORK suppressed: " +
                "confidence=${analysis.followingConfidence}%, " +
                "fpLikelihood=${analysis.falsePositiveLikelihood}%, " +
                "indicators=${analysis.fpIndicators.joinToString()}")
            // Keep the sightings: clearing them here reset every candidate after three
            // sightings, so nothing could ever build up enough evidence to be reported.
        }
    }

    // Clear sightings after iteration to avoid ConcurrentModificationException
    for (bssid in bssidsToClear) {
        followingNetworks[bssid]?.let { sightings ->
            synchronized(sightings) {
                sightings.clear()
            }
        }
    }
}

internal fun RogueWifiMonitor.getManufacturerFromOui(oui: String): String {
    return when (oui.uppercase()) {
        // === Hikvision (Chinese state-linked, world's largest) ===
        "B4:A3:82", "44:19:B6", "54:C4:15", "28:57:BE",
        "C0:56:E3", "4C:BD:8F", "18:68:CB", "C4:2F:90" -> "Hikvision"

        // === Dahua (Chinese state-linked, second largest) ===
        "E0:50:8B", "3C:EF:8C", "4C:11:BF", "A0:BD:1D",
        "90:02:A9" -> "Dahua"

        // Names below follow the IEEE registry (assets/oui.csv)
        "00:18:AE" -> "TVT (DVRs and Cameras)"
        "7C:DD:90" -> "Shenzhen Ogemray (Camera Modules)"
        "E8:AB:FA" -> "Shenzhen Reecam (Cameras)"
        "EC:71:DB" -> "Reolink"
        "48:02:2A" -> "B-Link Electronic (WiFi Modules)"

        // === Espressif (IoT chipsets: smart plugs, bulbs, some cheap cameras) ===
        "5C:CF:7F", "60:01:94", "A4:7B:9D", "24:0A:C4", "84:F3:EB", "B0:A7:32" -> "Espressif (IoT Chip)"

        // === Common consumer camera brands ===
        "2C:AA:8E", "D0:3F:27" -> "Wyze Labs"
        "78:8B:2A" -> "Zhen Shi Information Technology (YI Camera)"
        "64:09:80", "F8:A4:5F" -> "Xiaomi"
        "9C:8E:CD" -> "Amcrest"
        "C0:25:67" -> "Nexxt Solutions"

        // === Fleet/Surveillance vehicle equipment ===
        "00:14:3E", "00:A0:D5" -> "Sierra Wireless (Fleet Router)" // IEEE oui.csv; 00:0E:8E is SparkLAN, 00:11:75 Intel
        "00:30:44" -> "Cradlepoint (Fleet Router)" // IEEE oui.csv; EC:F4:51 is Arcadyan
        "00:40:9D" -> "Digi International (Fleet)"
        "00:0A:99" -> "CalAmp (Vehicle Tracking)" // IEEE oui.csv; 00:07:F9 is Sensaphone

        // === LTE/Cellular modems (common in surveillance) ===
        // 86:25:19 removed: locally-administered form of Samsung's 84:25:19, not Quectel
        "50:29:4D" -> "Nanjing IoT Sensor (LTE Module)" // IEEE oui.csv; not Quectel
        "B4:1E:52" -> "Flock Safety"
        // IEEE oui.csv: these are Telit; 00:14:2D is Toradex and D8:C7:71 Huawei
        "00:21:7E", "48:02:AF", "9C:BA:C9" -> "Telit (LTE Modem)"
        "00:14:2D" -> "Toradex (Embedded Module)"
        "D4:CA:6E" -> "u-blox (GPS/Cellular)"

        // === Nordic Semiconductor (used in body cameras, trackers) ===
        "F4:CE:36" -> "Nordic Semiconductor (BLE)" // IEEE oui.csv; C0:A5:3E and F0:5C:D5 are Apple

        // === Common consumer electronics ===
        "B0:B9:8A" -> "Netgear"
        "00:E0:64" -> "Samsung"
        "00:12:17" -> "Cisco-Linksys"
        "00:1C:B3" -> "Apple"

        // === Raspberry Pi (DIY surveillance) ===
        "B8:27:EB", "DC:A6:32", "E4:5F:01" -> "Raspberry Pi (DIY Device)"

        else -> "Unknown"
    }
}

/** Following-network scoring lives in [WifiFollowingScorer] so it can be unit tested. */
internal fun RogueWifiMonitor.buildFollowingAnalysis(sightings: List<NetworkSighting>): FollowingNetworkAnalysis =
    WifiFollowingScorer.analyze(sightings, effectiveThresholds.trackingDurationMs)

/**
 * Build enriched technical details from following analysis
 */
internal fun RogueWifiMonitor.buildFollowingTechnicalDetails(analysis: FollowingNetworkAnalysis): String {
    val parts = mutableListOf<String>()

    parts.add("Following Confidence: ${String.format("%.0f", analysis.followingConfidence)}%")
    parts.add("Sightings: ${analysis.sightingCount} at ${analysis.distinctLocations} distinct locations")
    parts.add("Tracking Duration: ${analysis.trackingDurationMs / 1000}s")
    parts.add("Distance Traveled: ${String.format("%.2f", analysis.totalDistanceTraveledMeters / 1609.0)} mi")

    // Movement classification
    val deviceType = when {
        analysis.vehicleMounted -> "Vehicle-mounted"
        analysis.possibleFootSurveillance -> "Foot surveillance"
        analysis.likelyMobile -> "Mobile device"
        else -> "Stationary/Unknown"
    }
    parts.add("Device Classification: $deviceType")

    // Path correlation
    parts.add("Path Correlation: ${String.format("%.0f", analysis.pathCorrelation * 100)}%")

    // Signal info
    parts.add("Avg Signal: ${analysis.avgSignalStrength} dBm (${analysis.signalTrend.displayName})")
    parts.add("Signal Consistency: ${String.format("%.0f", analysis.signalConsistency * 100)}%")

    // Time pattern
    parts.add("Time Pattern: ${analysis.timePattern.displayName}")

    // False positive analysis (for transparency)
    if (analysis.falsePositiveLikelihood > 0f) {
        parts.add("")
        parts.add("=== False Positive Analysis ===")
        parts.add("FP Likelihood: ${String.format("%.0f", analysis.falsePositiveLikelihood)}%")
        if (analysis.fpIndicators.isNotEmpty()) {
            parts.add("FP Indicators:")
            analysis.fpIndicators.forEach { indicator ->
                parts.add("  - $indicator")
            }
        }
        if (analysis.isLikelyNeighborNetwork) parts.add("Likely neighbor/local network: Yes")
        if (analysis.isLikelyMobileHotspot) parts.add("Likely mobile hotspot: Yes")
        if (analysis.isLikelyCommuterDevice) parts.add("Likely commuter pattern: Yes")
        if (analysis.isLikelyPublicTransit) parts.add("Likely public transit: Yes")
    }

    return parts.joinToString("\n")
}

/**
 * Build contributing factors from following analysis
 */
internal fun RogueWifiMonitor.buildFollowingContributingFactors(analysis: FollowingNetworkAnalysis): List<String> {
    return analysis.riskIndicators
}
