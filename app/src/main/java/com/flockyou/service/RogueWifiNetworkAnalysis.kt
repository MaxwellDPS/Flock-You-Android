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

/**
 * Whether the network [ssid] of the access point [bssid] is also on the air on another band from
 * the same maker's hardware, in this scan or earlier: a router or mesh, not a camera's hotspot.
 */
private fun RogueWifiMonitor.heardOnBothBands(ssid: String, bssid: String, frequency: Int, scan: List<ScanResult>): Boolean {
    if (ssid.isEmpty() || frequency <= 0) return false
    fun otherBand(otherBssid: String?, otherFrequency: Int) = otherBssid != null && otherFrequency > 0 &&
        (otherFrequency < 3000) != (frequency < 3000) &&
        WifiSameDevice.sameNetworkAndMaker(ssid, bssid, ssid, otherBssid)
    @Suppress("DEPRECATION")
    return scan.any { it.SSID == ssid && otherBand(it.BSSID, it.frequency) } ||
        ssidToBssids[ssid].orEmpty().any { otherBand(it, networkHistory[it]?.frequency ?: 0) }
}

/** @param scan the scan [result] is part of */
internal fun RogueWifiMonitor.analyzeNetwork(
    result: ScanResult,
    history: NetworkHistory,
    scan: List<ScanResult>
): SuspiciousNetwork? {
    val bssid = result.BSSID?.uppercase() ?: return null
    @Suppress("DEPRECATION")
    val ssid = result.SSID ?: ""
    val oui = bssid.take(8)

    var suspicionReason: String? = null
    var threatLevel = ThreatLevel.INFO

    // Hidden camera: camera-maker OUI and / or camera-style SSID (rating: HiddenCameraWifiRules)
    val camera = HiddenCameraWifiRules.verdict(ssid, bssid) {
        heardOnBothBands(ssid, bssid, result.frequency, scan)
    }
    // Android 11+: the access point describes itself as a camera in its information elements
    // (WifiIeCameraRules). New evidence next to the name and the address, so it is reported
    // unless the name already made this network a camera finding.
    val ieCamera = WifiIeCameraRules.evidence(ieProfiles[bssid])?.takeIf { camera?.ssidMatch != true }
    if (camera != null) {
        val manufacturer = getManufacturerFromOui(oui)
        suspicionReason = if (camera.ssidMatch) {
            "Hidden camera SSID pattern: $ssid"
        } else if (camera.genericNameOnly) {
            "Smart device setup-mode name (may be a camera): $ssid"
        } else if (camera.weakName != null) {
            "${HiddenCameraWifiRules.description(camera)}: $ssid"
        } else {
            "Known hidden camera manufacturer ($manufacturer)"
        }
        threatLevel = camera.threatLevel

        // Networks the signature database matches are reported by WifiDetectionHandler.
        // A device first seen by maker only is reported again at once when its name shows it
        // to be a camera; its other bands and nodes are not (WifiDeviceReports).
        val cameraKey = "$bssid|${camera.threatScore}"
        // A weak name or maker is left to the access point's own description when that says
        // more: one report, not a LOW and a MEDIUM one in the same scan.
        if (!camera.coveredBySignature && (ieCamera?.threatScore ?: 0) <= camera.threatScore &&
            hiddenCameraReports.tryReport(ssid, bssid, camera.threatScore, System.currentTimeMillis())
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
                threatScore = camera.threatScore,
                deviceType = if (camera.homeCameraBrand) HiddenCameraWifiRules.homeCameraType(ssid) else null
            )
        }
    }

    if (ieCamera != null) {
        if (suspicionReason == null || ieCamera.declared) {
            suspicionReason = if (ieCamera.declared) "Identifies itself as a camera" else "Carries a camera maker's identification"
        }
        if (ieCamera.declared) threatLevel = ThreatLevel.MEDIUM else if (camera == null) threatLevel = ThreatLevel.LOW
        val ieKey = "$bssid|ie${ieCamera.threatScore}"
        if (hiddenCameraReports.tryReport(ssid, bssid, ieCamera.threatScore, System.currentTimeMillis())) {
            reportAnomaly(
                type = WifiAnomalyType.HIDDEN_CAMERA,
                description = WifiIeCameraRules.description(ieCamera),
                technicalDetails = WifiIeCameraRules.technicalDetails(ieCamera),
                ssid = ssid.ifEmpty { null },
                bssid = bssid,
                rssi = WifiRssi.measuredOrNull(result.level),
                confidence = ieCamera.confidence,
                contributingFactors = ieCamera.factors,
                cooldownKey = ieKey,
                threatScore = ieCamera.threatScore,
                deviceType = if (camera?.homeCameraBrand == true) HiddenCameraWifiRules.homeCameraType(ssid) else null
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
            val verdict = VehicleWifiRules.surveillanceVanVerdict(
                ssid, bssid, observedSpreadMeters(bssid, history), vanMobility(bssid, history, result.level),
                outlastsSharedRoad = VehicleWifiRules.isVehicleSsid(ssid) && vehicleTravelsWithUser(bssid)
            )
            // Detection-lowering change, justification: a radio this phone has joined is the
            // user's own (their car's hotspot, a travel router) and moves with the user by
            // design; the following rule leaves it out for the same reason. What a joined
            // network does to the connection is watched by JoinedNetworkMonitor.
            if (verdict != null && !isJoinedBssid(bssid) && !isJoinedRadio(ssid, bssid)) {
                suspicionReason = "Possible surveillance van: $ssid"
                threatLevel = when {
                    verdict.supportedBeyondName -> ThreatLevel.HIGH
                    verdict.corroborated -> ThreatLevel.MEDIUM
                    else -> ThreatLevel.LOW
                }

                // HIGH (stored HIGH and notified) needs more than a name: a fleet-router
                // vendor MAC or movement with the user, the same evidence that makes the
                // fleet-router OUI match in WifiDetectionHandler HIGH. A vendor default
                // SSID alone stays MEDIUM, stored without a notification: those routers
                // are also fitted in shops, buses and kiosks.
                val confidence = when {
                    verdict.supportedBeyondName -> AnomalyConfidence.HIGH
                    verdict.corroborated -> AnomalyConfidence.MEDIUM
                    else -> AnomalyConfidence.LOW
                }
                if (vanReports.tryReport(ssid, bssid, confidence.ordinal, System.currentTimeMillis())) reportAnomaly(
                    type = WifiAnomalyType.SURVEILLANCE_VAN,
                    description = if (verdict.corroborated) {
                        "Network matches surveillance vehicle pattern"
                    } else {
                        "Network name resembles a vehicle router (name only)"
                    },
                    technicalDetails = "SSID '$ssid' matches known fleet/surveillance router naming patterns. " +
                        "Real surveillance uses bland names like this - not obvious 'FBI Van' jokes." +
                        if (verdict.corroborated) "" else " Nothing else shows yet that it is a vehicle that " +
                            "came with you or to you, so it is recorded at low priority.",
                    ssid = ssid,
                    bssid = bssid,
                    rssi = WifiRssi.measuredOrNull(result.level),
                    confidence = confidence,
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

    // An open network the monitor has not seen before, received at a level that puts it
    // within a few metres ("strong signal" slider, default -40 dBm). Stored as a LOW
    // detection: it used to exist only in the suspicious-network list of the WiFi screen.
    if (WifiRssi.isMeasured(result.level) && result.level > effectiveThresholds.suspiciouslyStrongRssi &&
        history.seenCount <= 2
    ) {
        val isLegitimate = COMMON_LEGITIMATE_SSIDS.any {
            ssid.lowercase().contains(it)
        }
        if (!isLegitimate && history.isOpen) {
            suspicionReason = "Very strong signal from unknown open network"
            threatLevel = ThreatLevel.MEDIUM
            // Cameras and vehicle routers are reported above under their own type
            if (camera == null && ssid.isNotEmpty() &&
                openNetworkCooldown.tryAcquire(bssid, System.currentTimeMillis())
            ) {
                reportAnomaly(
                    type = WifiAnomalyType.SUSPICIOUS_OPEN_NETWORK,
                    description = "Open network first seen at very strong signal",
                    technicalDetails = "Open (unencrypted) network '$ssid' appeared at ${result.level} dBm, " +
                        "stronger than ${effectiveThresholds.suspiciouslyStrongRssi} dBm, which means its " +
                        "transmitter is within a few metres. It was not seen before. A phone hotspot or a " +
                        "device in setup mode looks the same; so does a portable rogue access point.",
                    ssid = ssid,
                    bssid = bssid,
                    rssi = result.level,
                    confidence = AnomalyConfidence.LOW,
                    contributingFactors = listOf(
                        "Open network, no encryption",
                        "Signal ${result.level} dBm (very close)",
                        "First seen now",
                        "Manufacturer: ${getManufacturerFromOui(oui)}"
                    ),
                    threatScore = 35
                )
            }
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
 * from the following-detection sightings (last hour) and the remembered places (earlier, also
 * other days), counting only positions at least [VehicleWifiRules.MOBILE_MIN_SPAN_MS] apart in
 * time. The untimed location history is no longer used: a spread covered within a minute on a
 * freeway is traffic (justification at [VehicleWifiRules.MOBILE_MIN_SPAN_MS]).
 */
internal fun RogueWifiMonitor.observedSpreadMeters(bssid: String, @Suppress("UNUSED_PARAMETER") history: NetworkHistory): Double {
    val points = ArrayList<VehicleWifiRules.TimedPoint>()
    placeMemory.visits(bssid).mapTo(points) { VehicleWifiRules.TimedPoint(it.latitude, it.longitude, it.firstSeen, it.lastSeen) }
    followingNetworks[bssid]?.let { sightings ->
        synchronized(sightings) {
            sightings.mapTo(points) { s ->
                VehicleWifiRules.TimedPoint(s.userLatitude ?: s.latitude, s.userLongitude ?: s.longitude, s.timestamp)
            }
        }
    }
    return VehicleWifiRules.timedSpreadMeters(points)
}

/**
 * Whether the access point [bssid] travels with the user for longer than a shared road explains
 * ([WifiFollowingScorer.vehicleTravelsWithUser]), from the same evidence as the following rule:
 * the sightings of the last hour and the remembered places from before.
 */
internal fun RogueWifiMonitor.vehicleTravelsWithUser(bssid: String): Boolean {
    val recent = followingNetworks[bssid]?.let { sightings -> synchronized(sightings) { sightings.toList() } }.orEmpty()
    return WifiFollowingScorer.vehicleTravelsWithUser(followingEvidence(bssid, recent))
}

/**
 * The same for the vehicle rules of the WiFi signature handler: false for a radio this phone has
 * joined, true when it travels with the user, null when this monitor's sightings do not show it
 * (the handler then asks its own tracker, which also hears raw frames).
 */
internal fun RogueWifiMonitor.vehicleRouterTravels(ssid: String, bssid: String): Boolean? {
    val key = bssid.uppercase()
    if (isJoinedBssid(key) || isJoinedRadio(ssid, key)) return false
    return if (vehicleTravelsWithUser(key)) true else null
}

/** How far apart (metres) the remembered places of [bssid] are, on occasions at least [VehicleWifiRules.MOBILE_MIN_SPAN_MS] apart; 0 with fewer than two. */
internal fun RogueWifiMonitor.placeSpreadMeters(bssid: String): Double =
    VehicleWifiRules.timedSpreadMeters(
        placeMemory.visits(bssid.uppercase()).map { VehicleWifiRules.TimedPoint(it.latitude, it.longitude, it.firstSeen, it.lastSeen) }
    )

/** Behaviour of a vehicle-named access point: places on separate occasions, arrival next to a stationary user. */
internal fun RogueWifiMonitor.vanMobility(bssid: String, history: NetworkHistory, rssi: Int): VehicleWifiRules.VanMobility {
    val now = System.currentTimeMillis()
    val arrived = VehicleWifiRules.arrivalEvidence(
        stationaryBeforeFirstSeenMs = history.stationaryBeforeFirstSeenMs,
        firstSeen = history.firstSeen,
        seenCount = history.seenCount,
        stillStationarySince = stationary.stationarySince(now),
        rssi = WifiRssi.measuredOrNull(rssi),
        now = now
    )
    return VehicleWifiRules.VanMobility(
        recurringPlaces = VehicleWifiRules.recurringPlaces(placeMemory.visits(bssid)),
        arrivedAndStayed = arrived,
        stationaryBeforeMs = history.stationaryBeforeFirstSeenMs ?: 0L,
        stayedMs = now - history.firstSeen
    )
}

/**
 * The raw information elements of a scan result (API 30). Empty when the platform gives none:
 * results built for a replayed capture or by monitor mode carry no element array, and the
 * getter throws on those.
 */
@androidx.annotation.RequiresApi(Build.VERSION_CODES.R)
internal fun readInformationElements(result: ScanResult): List<RawInformationElement> = try {
    result.informationElements.orEmpty().mapNotNull { element ->
        val buffer = element?.bytes ?: return@mapNotNull null
        val copy = ByteArray(buffer.remaining())
        buffer.duplicate().get(copy)
        RawInformationElement(element.id, element.idExt, copy)
    }
} catch (e: Exception) {
    emptyList()
}

/**
 * The evidence for "this access point follows the user": its places from before the last
 * hour ([WifiPlaceMemory], which also holds what was stored on earlier days) followed by the
 * sightings of the last hour.
 */
internal fun RogueWifiMonitor.followingEvidence(bssid: String, recent: List<NetworkSighting>): List<NetworkSighting> {
    val before = recent.firstOrNull()?.timestamp ?: Long.MAX_VALUE
    val earlier = placeMemory.sightingsBefore(bssid, before)
    return if (earlier.isEmpty()) recent else earlier + recent
}

/**
 * @param currentBssids access points heard in the scan being processed. Only these are
 * analysed: a network that is no longer in range has no new evidence, and analysing every
 * remembered network on every scan re-reported networks long gone.
 */
internal fun RogueWifiMonitor.checkForFollowingNetworks(currentBssids: Set<String>) {
    val now = System.currentTimeMillis()

    for (bssid in currentBssids) {
        // Detection-lowering change, justification: a network this phone has joined is one
        // the user (or a saved configuration) chose: the phone's own tethering peer, the
        // car, a travel router. It travels with the user by design, so every one of them
        // was reported as "following". What a joined network does to the connection is
        // covered by JoinedNetworkMonitor (gateway, DNS, security changes).
        // The set used to be forgotten at every restart, so the user's own travel router or
        // car was reported again as "following" until the phone next connected to it. Joined
        // access points are now also remembered across restarts (hashed, JoinedNetworkStore);
        // same justification, same networks.
        if (isJoinedBssid(bssid)) continue
        // The other band of the same radio is the same device of the user's: a dual-band car or
        // travel router was joined on one band and reported on the other.
        if (isJoinedRadio(networkHistory[bssid]?.ssid.orEmpty(), bssid)) continue

        val sightings = followingNetworks[bssid] ?: continue
        // Take a defensive copy of sightings for analysis
        val recent = synchronized(sightings) { sightings.toList() }
        val evidence = followingEvidence(bssid, recent)
        if (evidence.size < effectiveThresholds.minSightingsForTracking) continue

        val analysis = buildFollowingAnalysis(evidence)

        // Reporting thresholds (distance, confidence, distinct locations, FP suppression)
        // live in WifiFollowingScorer.shouldReport so they can be unit tested.
        val shouldReport = WifiFollowingScorer.shouldReport(
            analysis, minTrackingDistanceMeters, networkHistory[bssid]?.ssid, evidence
        )

        if (shouldReport) {
            val history = networkHistory[bssid]

            // Determine confidence level based on enriched analysis
            // TUNED: Raised thresholds - CRITICAL should be rare
            val scored = when {
                analysis.followingConfidence >= 85 -> AnomalyConfidence.CRITICAL  // Raised from 80
                analysis.followingConfidence >= 70 -> AnomalyConfidence.HIGH      // Raised from 60
                analysis.followingConfidence >= 55 -> AnomalyConfidence.MEDIUM    // Raised from 40
                else -> AnomalyConfidence.LOW
            }
            // A network heard on one ride only, or a co-traveller on a fast road, stays at HIGH
            // (still an alert) until it does what the user's own vehicle or traffic does not;
            // justification at WifiFollowingScorer.oneRideCapApplies and fastRoadCapApplies. A car's
            // own hotspot in the same freeway traffic stays at MEDIUM (carInTrafficCapApplies).
            val (confidence, capFactor) = WifiFollowingScorer.cappedConfidence(scored, history?.ssid, analysis, evidence)
            // The evidence is kept after a report (it used to be cleared, so a network that
            // went on following started from nothing). Re-reported at most every
            // FOLLOWING_REPORT_COOLDOWN_MS, or at once when it is rated higher; the service
            // refreshes the stored detection. The bands of one radio are one report.
            if (!followingReports.tryReport(history?.ssid.orEmpty(), bssid, confidence.ordinal, now)) continue

            // Build enriched description including FP context if relevant
            val distanceMiles = analysis.totalDistanceTraveledMeters / 1609.0
            val description = buildString {
                if (analysis.reappearedElsewhere) {
                    append("Network heard again at a different place")
                } else {
                    append("Network appears to be following your movement")
                }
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

            reportAnomaly(
                type = WifiAnomalyType.FOLLOWING_NETWORK,
                description = description,
                technicalDetails = buildFollowingTechnicalDetails(analysis),
                ssid = history?.ssid,
                bssid = bssid,
                rssi = recent.lastOrNull()?.rssi,
                confidence = confidence,
                contributingFactors = buildFollowingContributingFactors(analysis) + listOfNotNull(capFactor),
                followingAnalysis = analysis
            )
        } else if (analysis.falsePositiveLikelihood > 50f) {
            // Log suppressed detection for debugging
            Log.d(TAG, "FOLLOWING_NETWORK suppressed: " +
                "confidence=${analysis.followingConfidence}%, " +
                "fpLikelihood=${analysis.falsePositiveLikelihood}%, " +
                "indicators=${analysis.fpIndicators.joinToString()}")
        }
    }
}

/**
 * [bssid] is another BSSID of an access point this phone has joined: derived from a joined
 * address, or (across restarts, where only hashes are kept) the joined network's name on the
 * same maker's hardware. Names that unrelated access points share by design do not count.
 */
private fun RogueWifiMonitor.isJoinedRadio(ssid: String, bssid: String): Boolean =
    joinedBssids.any { BssidSiblings.looksLikeSameRadio(it, bssid) && networkHistory[it]?.ssid.orEmpty() == ssid } ||
        (ssid.isNotEmpty() && !isSharedByDesignSsid(ssid) && joinedVendorBefore(ssid, bssid, Long.MAX_VALUE))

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
        // IEEE oui.csv: 00:14:3E is AirLink Communications (Sierra Wireless's AirLink gateways),
        // 00:A0:D5 Sierra Wireless; 00:0E:8E is SparkLAN and 00:11:75 Intel, not listed
        "00:14:3E", "00:A0:D5" -> "Sierra Wireless (Fleet Router)"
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

    // Share of the user's path on which the network stayed in range
    parts.add("In Range Along Your Path: ${String.format("%.0f", analysis.pathCorrelation * 100)}%")
    if (analysis.reappearedElsewhere) parts.add("Reappeared at a different place: Yes")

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
