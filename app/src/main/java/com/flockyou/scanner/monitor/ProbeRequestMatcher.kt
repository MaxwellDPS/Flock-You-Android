package com.flockyou.scanner.monitor

import com.flockyou.data.model.DetectionPattern
import com.flockyou.data.model.DetectionPatterns
import com.flockyou.data.model.DeviceType
import com.flockyou.detection.config.DetectionConstants

/** Nearby devices asked for a network whose name matches a surveillance signature. */
data class ProbeRequestMatch(
    val ssid: String,
    val pattern: DetectionPattern,
    /** Devices that asked for it in this window. */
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
 * and a device count only, never an address, so no row can be tied to or follow a device
 * (and randomised addresses cannot multiply rows). The network names every phone walking
 * past asks for are not stored, logged or reported.
 *
 * Only signatures of dedicated surveillance and forensics equipment count ([DEVICE_TYPES]):
 * a phone asking for a consumer camera's setup network or a home router says nothing.
 * A name that is also being advertised by an access point in the same window is left out:
 * the network itself is here and has its own detection.
 */
class ProbeRequestMatcher(
    private val repeatMs: Long = DetectionConstants.Wifi.PROBE_MATCH_REPEAT_MS,
    private val match: (String) -> DetectionPattern? = DetectionPatterns::matchSsidPattern
) {
    companion object {
        const val MAX_TRACKED_SSIDS = 128
        /** Matches handed out per window. */
        const val MAX_MATCHES_PER_WINDOW = 16

        val DEVICE_TYPES: Set<DeviceType> = setOf(
            DeviceType.FLOCK_SAFETY_CAMERA, DeviceType.PENGUIN_SURVEILLANCE, DeviceType.PIGVISION_SYSTEM,
            DeviceType.RAVEN_GUNSHOT_DETECTOR, DeviceType.MOTOROLA_POLICE_TECH, DeviceType.AXON_POLICE_TECH,
            DeviceType.L3HARRIS_SURVEILLANCE, DeviceType.CELLEBRITE_FORENSICS, DeviceType.GRAYKEY_DEVICE,
            DeviceType.BODY_CAMERA, DeviceType.POLICE_RADIO, DeviceType.POLICE_VEHICLE,
            DeviceType.STINGRAY_IMSI, DeviceType.SURVEILLANCE_VAN, DeviceType.LICENSE_PLATE_READER
        )
    }

    /** Matched name -> when it was last reported. Only names that matched a signature. */
    private val lastReported = object : LinkedHashMap<String, Long>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?) =
            size > MAX_TRACKED_SSIDS
    }

    fun onWindow(
        stations: List<MonitorStation>, accessPoints: List<MonitorAccessPoint>, nowMs: Long
    ): List<ProbeRequestMatch> {
        if (stations.isEmpty()) return emptyList()
        val advertised = accessPoints.mapNotNullTo(HashSet()) { it.ssid.takeIf { name -> name.isNotEmpty() } }
        // Judged once per distinct name; a name that does not match is forgotten when this returns
        val verdicts = HashMap<String, DetectionPattern?>()
        class Tally(val pattern: DetectionPattern) { var devices = 0; var signal: Int? = null; var frequency: Int? = null }
        val tallies = LinkedHashMap<String, Tally>()
        for (station in stations) {
            for (ssid in station.probedSsids) {
                if (ssid in advertised) continue
                val pattern = verdicts.getOrPut(ssid) {
                    match(ssid)?.takeIf { it.deviceType in DEVICE_TYPES }
                } ?: continue
                val tally = tallies.getOrPut(ssid) { Tally(pattern) }
                tally.devices++
                val signal = station.signalDbm
                if (signal != null && (tally.signal == null || signal > tally.signal!!)) {
                    tally.signal = signal
                    tally.frequency = station.frequencyMhz
                }
                if (tally.frequency == null) tally.frequency = station.frequencyMhz
            }
        }
        val out = ArrayList<ProbeRequestMatch>()
        for ((ssid, tally) in tallies) {
            if (out.size >= MAX_MATCHES_PER_WINDOW) break
            val last = lastReported[ssid]
            if (last != null && nowMs - last < repeatMs) continue
            lastReported[ssid] = nowMs
            out.add(ProbeRequestMatch(ssid, tally.pattern, tally.devices, tally.signal, tally.frequency))
        }
        return out
    }

    fun clear() = lastReported.clear()
}
