package com.flockyou.scanner.monitor

import com.flockyou.data.model.DetectionPattern
import com.flockyou.data.model.DetectionPatterns
import com.flockyou.data.model.DeviceType
import com.flockyou.detection.config.DetectionConstants

/** Nearby devices asked for networks whose names match the signatures of one kind of equipment. */
data class ProbeRequestMatch(
    /** The kind of equipment the signatures belong to: the identity of the finding. */
    val deviceType: DeviceType,
    /** Signature matched by the newest of [ssids]. */
    val pattern: DetectionPattern,
    /** The newest matching names, at most [ProbeRequestMatcher.MAX_NAMES], cleaned for display. */
    val ssids: List<String>,
    /** Devices that asked for such a network in this window. */
    val devices: Int,
    /** Strongest of those devices; null when the radio reported none. */
    val signalDbm: Int?,
    val frequencyMhz: Int?
)

/**
 * Probe-request intelligence: a phone or laptop that has joined a network before keeps
 * asking for it by name. When that name matches one of the app's surveillance network
 * signatures (a police vehicle hotspot, a forensics tool's access point), a device that has
 * used such a network is nearby. Pure Kotlin, unit tested in `ProbeRequestMatcherTest`.
 *
 * What is kept about people: nothing. A probed name that matches no signature is dropped
 * here and never leaves this function; for one that does match, the result carries the name
 * and a device count only, never an address, so no row can be tied to or follow a device.
 * The network names every phone walking past asks for are not stored, logged or reported.
 *
 * Bounded against forgery. Anyone can transmit probe requests, with any name and any
 * address, so neither may multiply what is stored:
 *  - a finding is identified by the kind of equipment ([ProbeRequestMatch.deviceType]), not
 *    by the name: a transmitter cycling "flock-0001", "flock-0002", ... is one finding whose
 *    names are replaced. There can never be more findings than [DEVICE_TYPES] has entries;
 *  - a kind already reported is reported again at most once per `PROBE_MATCH_REPEAT_MS`;
 *  - at most `PROBE_MATCH_NEW_ROWS_MAX` kinds are reported for the first time within
 *    `PROBE_MATCH_NEW_ROWS_WINDOW_MS`; the rest wait their turn.
 *
 * Only signatures of dedicated surveillance and forensics equipment count ([DEVICE_TYPES]):
 * a phone asking for a consumer camera's setup network or a home router says nothing.
 * A name that is also being advertised by an access point in the same window is left out:
 * the network itself is here and has its own detection.
 */
class ProbeRequestMatcher(
    private val repeatMs: Long = DetectionConstants.Wifi.PROBE_MATCH_REPEAT_MS,
    private val newRowsMax: Int = DetectionConstants.Wifi.PROBE_MATCH_NEW_ROWS_MAX,
    private val newRowsWindowMs: Long = DetectionConstants.Wifi.PROBE_MATCH_NEW_ROWS_WINDOW_MS,
    private val match: (String) -> DetectionPattern? = DetectionPatterns::matchSsidPattern
) {
    companion object {
        /** Names carried by one finding. */
        const val MAX_NAMES = 2
        /** An SSID is at most 32 bytes; a decoded name is cut to as many characters. */
        const val MAX_NAME_CHARS = 32
        /** Distinct names judged per window; a forged stream beyond this is not looked at. */
        const val MAX_NAMES_JUDGED_PER_WINDOW = 512

        val DEVICE_TYPES: Set<DeviceType> = setOf(
            DeviceType.FLOCK_SAFETY_CAMERA, DeviceType.PENGUIN_SURVEILLANCE, DeviceType.PIGVISION_SYSTEM,
            DeviceType.RAVEN_GUNSHOT_DETECTOR, DeviceType.MOTOROLA_POLICE_TECH, DeviceType.AXON_POLICE_TECH,
            DeviceType.L3HARRIS_SURVEILLANCE, DeviceType.CELLEBRITE_FORENSICS, DeviceType.GRAYKEY_DEVICE,
            DeviceType.BODY_CAMERA, DeviceType.POLICE_RADIO, DeviceType.POLICE_VEHICLE,
            DeviceType.STINGRAY_IMSI, DeviceType.SURVEILLANCE_VAN, DeviceType.LICENSE_PLATE_READER
        )

        /** Control and format characters out, length capped: the name is attacker-chosen text. */
        fun cleanName(ssid: String): String =
            ssid.filterNot { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() }
                .trim().take(MAX_NAME_CHARS)
    }

    /** Kind of equipment -> when it was last reported. At most [DEVICE_TYPES] entries. */
    private val lastReported = HashMap<DeviceType, Long>()

    /** When kinds were reported for the first time, inside the pacing window. */
    private val firstReports = ArrayDeque<Long>()

    fun onWindow(
        stations: List<MonitorStation>, accessPoints: List<MonitorAccessPoint>, nowMs: Long
    ): List<ProbeRequestMatch> {
        if (stations.isEmpty()) return emptyList()
        val advertised = accessPoints.mapNotNullTo(HashSet()) { it.ssid.takeIf { name -> name.isNotEmpty() } }
        // Judged once per distinct name; a name that does not match is forgotten when this returns
        val verdicts = HashMap<String, DetectionPattern?>()
        class Tally(var pattern: DetectionPattern) {
            var devices = 0
            var signal: Int? = null
            var frequency: Int? = null
            val names = ArrayDeque<String>()
        }
        val tallies = LinkedHashMap<DeviceType, Tally>()
        for (station in stations) {
            val kinds = HashSet<DeviceType>()
            for (ssid in station.probedSsids) {
                if (ssid in advertised) continue
                if (ssid !in verdicts && verdicts.size >= MAX_NAMES_JUDGED_PER_WINDOW) continue
                val pattern = verdicts.getOrPut(ssid) {
                    match(ssid)?.takeIf { it.deviceType in DEVICE_TYPES }
                } ?: continue
                val tally = tallies.getOrPut(pattern.deviceType) { Tally(pattern) }
                val name = cleanName(ssid)
                if (name.isNotEmpty() && name !in tally.names) {
                    tally.names.addLast(name)
                    tally.pattern = pattern
                    while (tally.names.size > MAX_NAMES) tally.names.removeFirst()
                }
                kinds.add(pattern.deviceType)
            }
            for (kind in kinds) {
                val tally = tallies.getValue(kind)
                tally.devices++
                val signal = station.signalDbm
                val best = tally.signal
                if (signal != null && (best == null || signal > best)) {
                    tally.signal = signal
                    tally.frequency = station.frequencyMhz
                }
                if (tally.frequency == null) tally.frequency = station.frequencyMhz
            }
        }
        // A clock that went backwards does not hold a report back until it has caught up
        firstReports.removeAll { it > nowMs }
        while (firstReports.isNotEmpty() && nowMs - firstReports.first() >= newRowsWindowMs) firstReports.removeFirst()
        val out = ArrayList<ProbeRequestMatch>()
        for ((kind, tally) in tallies) {
            val last = lastReported[kind]
            if (last != null) {
                if (nowMs >= last && nowMs - last < repeatMs) continue
            } else {
                if (firstReports.size >= newRowsMax) continue
                firstReports.addLast(nowMs)
            }
            lastReported[kind] = nowMs
            out.add(ProbeRequestMatch(kind, tally.pattern, tally.names.toList(), tally.devices, tally.signal, tally.frequency))
        }
        return out
    }

    fun clear() {
        lastReported.clear()
        firstReports.clear()
    }
}
