package com.flockyou.service

import com.flockyou.capture.CaptureContexts
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionAddress
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.MatchedPatterns
import com.flockyou.data.model.ThreatLevel
import com.flockyou.detection.config.DetectionConstants
import com.flockyou.scanner.monitor.BeaconInconsistency
import com.flockyou.scanner.monitor.ChannelReservationFlood
import com.flockyou.scanner.monitor.KarmaResponder
import com.flockyou.scanner.monitor.ProbeRequestMatch
import com.flockyou.util.CopyText

/**
 * Wording and scoring of the raw-frame findings (`scanner/monitor/RawFrameDetectors`), kept
 * apart from [processRawFrameFindings] so it is unit tested without a service
 * (`WifiRawFrameReportsTest`).
 *
 * Karma responders and beacon inconsistencies become WiFi anomalies and take the path every
 * other rogue-AP finding takes. The channel flood and the probe-request match are not about
 * one access point, so they are built as detections here and stored by `handleDetection`.
 *
 * Lines carry no commas: the anomaly path joins contributing factors with ", ".
 */
internal object WifiRawFrameReports {

    /** Last pattern line of every raw-frame finding. */
    const val RAW_FRAME_SOURCE_LINE = "Seen directly in raw WiFi frames"

    /**
     * Row identity of a channel flood ("rts-cts-flood:2437") and of probe requests for one
     * kind of equipment ("probe-for:CELLEBRITE_FORENSICS"). Neither has a device address of
     * its own: the flood's addresses are forged, and the asking device's address is
     * deliberately not stored. A stable key lets a re-sighting refresh the row instead of
     * adding one, and keying on the kind (not the name) means forged names cannot add rows.
     * The probed name is not put in the SSID column, where it would merge with the row of a
     * real network of that name. Not addresses: see [DetectionAddress].
     */
    const val FLOOD_ROW_PREFIX = DetectionAddress.FLOOD_ROW_PREFIX
    const val PROBE_ROW_PREFIX = DetectionAddress.PROBE_ROW_PREFIX

    /** Names listed in a karma report; the rest are counted. */
    private const val MAX_LISTED_SSIDS = 5

    /** A signature this strong (police, forensics equipment) makes the client worth a LOW row instead of INFO. */
    private const val PROBE_LOW_PATTERN_SCORE = 85
    private const val PROBE_LOW_SCORE = 35
    private const val PROBE_INFO_SCORE = 20
    private const val FLOOD_MEDIUM_SCORE = 60
    private const val FLOOD_HIGH_SCORE = 80

    /** An anomaly ready for `RogueWifiMonitor.reportAnomaly`. */
    data class Anomaly(
        val type: RogueWifiMonitor.WifiAnomalyType,
        val description: String,
        val technicalDetails: String,
        val ssid: String?,
        val bssid: String,
        val rssi: Int?,
        val confidence: RogueWifiMonitor.AnomalyConfidence,
        val factors: List<String>,
        val cooldownKey: String
    )

    /**
     * A network name as it may be written into a stored line. Names in probe requests,
     * probe responses and beacons are whatever a transmitter chose to send: control and
     * format characters (bidi overrides among them) and prompt markers are removed, and the
     * length is capped. Empty when nothing printable is left.
     */
    internal fun shownName(name: String?): String = com.flockyou.ai.PromptSanitizer.clean(
        com.flockyou.scanner.monitor.ProbeRequestMatcher.cleanName(name.orEmpty()),
        com.flockyou.scanner.monitor.ProbeRequestMatcher.MAX_NAME_CHARS
    )

    fun karma(responder: KarmaResponder): Anomaly {
        val names = CopyText.count(responder.ssids.size, "different network name")
        val listed = responder.ssids.take(MAX_LISTED_SSIDS).map { shownName(it) }.filter { it.isNotEmpty() }
            .joinToString(" / ") { "\"$it\"" }
        val more = responder.ssids.size - MAX_LISTED_SSIDS
        val seconds = DetectionConstants.Wifi.KARMA_WINDOW_MS / 1000
        return Anomaly(
            type = RogueWifiMonitor.WifiAnomalyType.KARMA_ATTACK,
            description = "One access point is answering for $names",
            technicalDetails = "BSSID ${responder.bssid} sent probe responses for $names within $seconds " +
                "seconds. An access point answers only for its own network. One that answers for whatever " +
                "a phone asks for (a WiFi Pineapple or similar) is trying to get phones to join it as a " +
                "network they already trust.",
            // No SSID: none of the names is this device's own network
            ssid = null,
            bssid = responder.bssid,
            rssi = responder.signalDbm,
            confidence = if (responder.high) RogueWifiMonitor.AnomalyConfidence.HIGH else RogueWifiMonitor.AnomalyConfidence.MEDIUM,
            factors = buildList {
                add("Probe responses for $names from one address within $seconds seconds")
                add("Names answered for: $listed" + if (more > 0) " and $more more" else "")
                add(RAW_FRAME_SOURCE_LINE)
            },
            // With the rating: three names and then thirty is a stronger finding, not a repeat
            cooldownKey = "${responder.bssid}|${if (responder.high) "HIGH" else "MEDIUM"}"
        )
    }

    fun inconsistency(finding: BeaconInconsistency): Anomaly {
        val seconds = DetectionConstants.Wifi.BEACON_CONFLICT_WINDOW_MS / 1000
        val network = shownName(finding.ssid).takeIf { it.isNotEmpty() }?.let { "\"$it\"" } ?: "a nearby network"
        val description: String
        val details: String
        val factor: String
        val confidence: RogueWifiMonitor.AnomalyConfidence
        when (finding.kind) {
            BeaconInconsistency.Kind.SECURITY -> {
                description = "Access point for $network is advertised both with and without encryption"
                details = "BSSID ${finding.bssid} was heard announcing an encrypted network and an open one, " +
                    "each more than once within $seconds seconds. One radio has one security setting: a " +
                    "second transmitter is using this access point's address, which is how an open copy " +
                    "of a protected network is offered to its clients."
                factor = "Same address advertised as open and as encrypted at overlapping times"
                confidence = RogueWifiMonitor.AnomalyConfidence.HIGH
            }
            BeaconInconsistency.Kind.SSID -> {
                val other = shownName(finding.otherSsid).takeIf { it.isNotEmpty() }?.let { "\"$it\"" } ?: "another name"
                description = "One access point address is advertising $network and $other"
                details = "BSSID ${finding.bssid} was heard under both names, each more than once within " +
                    "$seconds seconds. An access point with several networks gives each its own address, " +
                    "and a renamed network stops using the old name."
                factor = "Same address advertising two network names at overlapping times"
                confidence = RogueWifiMonitor.AnomalyConfidence.MEDIUM
            }
            BeaconInconsistency.Kind.CHANNEL -> {
                val channels = finding.channels.joinToString(" and ")
                description = "Access point for $network is on two channels at once"
                details = "BSSID ${finding.bssid} announced $network on 2.4 GHz channels $channels, each more " +
                    "than once within $seconds seconds. A channel switch leaves the old channel; two " +
                    "channels at the same time means two transmitters share the address. A repeater set " +
                    "to copy its access point's address looks the same."
                factor = "Same address and name on channels $channels at overlapping times"
                confidence = RogueWifiMonitor.AnomalyConfidence.MEDIUM
            }
        }
        return Anomaly(
            type = RogueWifiMonitor.WifiAnomalyType.EVIL_TWIN,
            description = description,
            technicalDetails = details,
            ssid = finding.ssid,
            bssid = finding.bssid,
            rssi = finding.signalDbm,
            confidence = confidence,
            factors = listOf(factor, RAW_FRAME_SOURCE_LINE),
            // Per address and kind (the default evil-twin key is the SSID): one finding must
            // not silence another access point's, or another kind for the same one
            cooldownKey = "${finding.bssid}/${finding.kind.name}"
        )
    }

    fun floodDetection(flood: ChannelReservationFlood, latitude: Double?, longitude: Double?, now: Long): Detection {
        val channel = flood.frequencyMhz.takeIf { it > 0 }?.let { CaptureContexts.frequencyToChannel(it) }?.takeIf { it > 0 }
        val where = if (channel != null) "WiFi channel $channel" else "a WiFi channel"
        val windowSeconds = DetectionConstants.Wifi.RESERVATION_WINDOW_MS / 1000
        val longMs = DetectionConstants.Wifi.RESERVATION_LONG_DURATION_MICROS / 1000
        val silence = if (flood.reservedMs >= 1000) {
            "about ${CopyText.count(flood.reservedMs / 1000, "second")}"
        } else "${flood.reservedMs} ms"
        // The floor says what was measured. How much of the channel's time it covers is not
        // known (a batch does not say how long capture sat there), so only the high tier,
        // which is heavy even for a source parked on the channel, is called jamming.
        val lines = buildList {
            add("${CopyText.count(flood.frames, "RTS/CTS frame")} each reserving the channel for $longMs ms or more within $windowSeconds seconds")
            add("Together they asked every device in range to stay silent for $silence")
            if (flood.high) {
                add("Effect: at this rate other devices on $where are kept from transmitting and WiFi stops working without any radio noise")
            } else {
                add("Effect: not measured. An ordinary exchange reserves a few milliseconds but how much of the time on $where these cover is not known")
            }
            add(RAW_FRAME_SOURCE_LINE)
        }
        val level = if (flood.high) ThreatLevel.HIGH else ThreatLevel.MEDIUM
        val title = if (flood.high) "WiFi channel jamming" else "Long channel reservations"
        return Detection(
            timestamp = now,
            protocol = DetectionProtocol.WIFI,
            detectionMethod = DetectionMethod.WIFI_CHANNEL_RESERVATION_FLOOD,
            deviceType = DeviceType.RF_JAMMER,
            deviceName = title + if (channel != null) " (channel $channel)" else "",
            macAddress = FLOOD_ROW_PREFIX + flood.frequencyMhz,
            ssid = null,
            rssi = WifiRssi.storedValue(flood.signalDbm),
            signalStrength = WifiRssi.signalStrength(flood.signalDbm),
            latitude = latitude,
            longitude = longitude,
            threatLevel = level,
            threatScore = if (flood.high) FLOOD_HIGH_SCORE else FLOOD_MEDIUM_SCORE,
            matchedPatterns = MatchedPatterns.toJson(lines),
            lastSeenTimestamp = now
        )
    }

    /**
     * Row-key suffix of the area (0.01 degree cells, about 1.1 km north-south) a Flock station
     * was heard in; empty without a position.
     */
    internal fun flockStationArea(latitude: Double?, longitude: Double?): String {
        if (latitude == null || longitude == null) return ""
        return "_${Math.round(latitude * 100.0)}_${Math.round(longitude * 100.0)}"
    }

    /**
     * Added for a station that probes without pause. Small on purpose, and capped below the
     * next level by [flockStationDetection]: 35 to 45 stays LOW, 65 to 69 stays MEDIUM. Phones
     * and laptops can probe without pause too, so this alone must not decide a level.
     */
    private const val NON_STOP_PROBE_BONUS = 10
    private const val NON_STOP_PROBE_LINE =
        "It has been looking for a network without pause for two minutes or more, as fixed equipment does. Phones and laptops usually pause"

    /** A Flock camera heard as a WiFi station ([com.flockyou.scanner.monitor.FlockStationDetector]). */
    fun flockStationDetection(
        match: com.flockyou.scanner.monitor.FlockStationMatch, latitude: Double?, longitude: Double?, now: Long
    ): Detection {
        val strength = match.strength
        val (base, reason) = when (strength) {
            com.flockyou.scanner.monitor.FlockStationDetector.Strength.REGISTERED_OUI ->
                85 to "The transmitter's address is in Flock Safety's own registered range (B4:1E:52)"
            com.flockyou.scanner.monitor.FlockStationDetector.Strength.CAMERA_PROBE ->
                65 to "The transmitter's address prefix is one seen on Flock cameras, and its probe request has the exact layout recorded from them. One project recorded that layout; a probe request can be imitated"
            com.flockyou.scanner.monitor.FlockStationDetector.Strength.FIRMWARE_DEFAULT_MAC ->
                55 to "The transmitter uses the default address range of the radio in Flock camera firmware (00:03:7F, Qualcomm Atheros). Other devices with unprogrammed Atheros radios use it too"
            com.flockyou.scanner.monitor.FlockStationDetector.Strength.COMMUNITY_OUI ->
                35 to "The transmitter's address prefix is on the community list of prefixes seen on Flock cameras. The same radio modules are in laptops and IoT devices, so this alone is a weak sign"
        }
        val boosted = base + NON_STOP_PROBE_BONUS
        val score = when {
            !match.probesNonStop || strength == com.flockyou.scanner.monitor.FlockStationDetector.Strength.REGISTERED_OUI -> base
            com.flockyou.data.model.scoreToThreatLevel(boosted) == com.flockyou.data.model.scoreToThreatLevel(base) -> boosted
            else -> 69 // top of MEDIUM
        }
        val lines = listOfNotNull(
            "A WiFi client with a Flock Safety camera address prefix was heard transmitting nearby. Cameras are clients, not access points",
            reason,
            NON_STOP_PROBE_LINE.takeIf { match.probesNonStop },
            "Devices heard in the last capture window: ${match.devices}",
            "The address of the device is not stored",
            RAW_FRAME_SOURCE_LINE
        )
        return Detection(
            timestamp = now,
            protocol = DetectionProtocol.WIFI,
            detectionMethod = DetectionMethod.PROBE_REQUEST,
            deviceType = DeviceType.FLOCK_SAFETY_CAMERA,
            deviceName = if (score >= 70) "Flock Safety camera (WiFi client)" else "Possible Flock Safety camera (WiFi client)",
            // One row per strength and area (about 1 km), never a device address. One row per
            // strength for the whole history merged every camera passed into one row, keeping
            // only the last position (drive audit 2026-12-20); each site keeps its own now.
            macAddress = PROBE_ROW_PREFIX + "FLOCK_STATION_" + strength.name + flockStationArea(latitude, longitude),
            ssid = null,
            rssi = WifiRssi.storedValue(match.signalDbm),
            signalStrength = WifiRssi.signalStrength(match.signalDbm),
            latitude = latitude,
            longitude = longitude,
            threatLevel = com.flockyou.data.model.scoreToThreatLevel(score),
            threatScore = score,
            manufacturer = "Flock Safety",
            matchedPatterns = MatchedPatterns.toJson(lines),
            lastSeenTimestamp = now
        )
    }

    fun probeDetection(match: ProbeRequestMatch, latitude: Double?, longitude: Double?, now: Long): Detection {
        val kind = match.deviceType.displayName
        // The names are whatever a transmitter chose to send: stripped of prompt markers here,
        // at the source, on top of the control-character cleaning of the matcher
        val names = match.ssids.map { shownName(it) }
            .filter { it.isNotEmpty() }.joinToString(" / ") { "\"$it\"" }
        val lines = buildList {
            add("A nearby device asked by name for a network that matches a $kind signature. It is a client that has joined such a network before - not the network itself")
            // Same label whatever the count, so a newer line replaces the stored one
            if (names.isNotEmpty()) add("Network names asked for: $names")
            add("Signature: ${match.pattern.description}")
            add("Devices asking in the last capture window: ${match.devices}")
            add("The address of the asking device is not stored")
            add(RAW_FRAME_SOURCE_LINE)
        }
        val low = match.pattern.threatScore >= PROBE_LOW_PATTERN_SCORE
        return Detection(
            timestamp = now,
            protocol = DetectionProtocol.WIFI,
            detectionMethod = DetectionMethod.WIFI_PROBE_REQUEST_MATCH,
            // Not the matched signature's type: this row is a client, not that equipment
            deviceType = DeviceType.UNKNOWN_SURVEILLANCE,
            deviceName = "Device looking for ${CopyText.withIndefiniteArticle("$kind network")}",
            macAddress = PROBE_ROW_PREFIX + match.deviceType.name,
            ssid = null,
            rssi = WifiRssi.storedValue(match.signalDbm),
            signalStrength = WifiRssi.signalStrength(match.signalDbm),
            latitude = latitude,
            longitude = longitude,
            threatLevel = if (low) ThreatLevel.LOW else ThreatLevel.INFO,
            threatScore = if (low) PROBE_LOW_SCORE else PROBE_INFO_SCORE,
            manufacturer = null,
            matchedPatterns = MatchedPatterns.toJson(lines),
            lastSeenTimestamp = now
        )
    }
}
