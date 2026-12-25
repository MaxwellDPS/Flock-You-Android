package com.flockyou.scanner.monitor

import com.flockyou.detection.config.DetectionConstants

/** Stations with a Flock camera address prefix heard in one capture window. */
data class FlockStationMatch(
    val strength: FlockStationDetector.Strength,
    /** Stations with a matching prefix in this window. Their addresses are not kept. */
    val devices: Int,
    val signalDbm: Int?,
    val frequencyMhz: Int?,
    /** One of them has been probing without pause for two minutes or more ([ProbeRuns]). */
    val probesNonStop: Boolean = false
)

/**
 * Flock Safety cameras as WiFi stations. A camera is a client, not an access point: it sends
 * probe requests and uploads, so only a monitor-mode receiver (ChaOS wifimon, an ESP32 sniffer
 * board) hears it. The phone's own WiFi scan sees access points only, which is why a drive
 * past twelve mapped cameras recorded none over WiFi.
 *
 * Prefixes and their source: github.com/colonelpanichacks/flock-you, main.cpp `target_ouis`
 * and datasets/ (commit 1e814bc, read 2026-12-12):
 *  - [FLOCK_REGISTERED]: Flock Safety's own IEEE MA-L (also in the bundled assets/oui.csv).
 *  - [FIRMWARE_DEFAULT]: Qualcomm Atheros prefix of the default MACs in the camera firmware's
 *    QCA9377 radio blobs (firmware_derived_signatures.md).
 *  - [COMMUNITY]: field research by @NitekryDPaul (nite-oui-collection, my_tested_flock.md,
 *    2026-07-16) plus one prefix from DeFlockJoplin. The bundled IEEE list assigns nearly all
 *    of them to Liteon, the rest to Silicon Laboratories and USI: module
 *    makers whose radios are also in laptops and IoT devices. B8:35:32 is not in the bundled
 *    list. On their own these are a weak indicator, so they are reported LOW; the registered
 *    prefix is reported HIGH.
 *
 * Removed on 2026-12-24: 48:27:EA (Samsung Electronics) and A4:CF:12, 3C:71:BF (Espressif).
 * They match TVs and every ESP32 gadget in those blocks, the first and second were marked low
 * confidence by the list's own author, and none of the three is among the 803 "Flock-XXXXXX"
 * networks of the published drive data. The other prefixes still catch cameras.
 *
 * Kept: 82:6B:F2. It is a locally administered address, so no registry can confirm it and one
 * maintainer once removed it as a possible error. But DeFlockJoplin's field test found it on one
 * of twelve cameras, the only one the rest of the list missed, and a random phone address falls
 * in it about once in four million. It stays LOW like the rest.
 *
 * A community or firmware prefix together with the exact camera probe request
 * ([FlockProbeSignature]) is [Strength.CAMERA_PROBE], reported MEDIUM (65): two signs that do
 * not depend on each other instead of one shared by laptops. Not HIGH: the probe request rests
 * on one source, and anyone can send one like it. The prefix alone stays LOW, since some
 * cameras send other probe requests.
 *
 * A matching station that probes without pause ([ProbeRuns]) is rated a little higher within
 * its level. That never makes a finding by itself, and its absence never takes one away.
 *
 * Like [ProbeRequestMatcher], the result is a count and a signal level, never an address. The
 * addresses of matching stations are held in memory while [ProbeRuns] follows them and nowhere
 * else. A strength is reported at most once per repeat period, and once more within it when
 * the probing turns out to be non-stop.
 */
class FlockStationDetector(private val repeatMs: Long = DetectionConstants.Wifi.PROBE_MATCH_REPEAT_MS) {

    /** Strongest first. */
    enum class Strength { REGISTERED_OUI, CAMERA_PROBE, FIRMWARE_DEFAULT_MAC, COMMUNITY_OUI }

    companion object {
        val FLOCK_REGISTERED: Set<String> = setOf("B4:1E:52")
        val FIRMWARE_DEFAULT: Set<String> = setOf("00:03:7F")
        val COMMUNITY: Set<String> = setOf(
            "70:C9:4E", "3C:91:80", "D8:F3:BC", "80:30:49", "B8:35:32",
            "14:5A:FC", "74:4C:A1", "08:3A:88", "9C:2F:9D", "C0:35:32",
            "94:08:53", "E4:AA:EA", "F4:6A:DD", "E0:0A:F6", "24:B2:B9",
            "00:F4:8D", "D0:39:57", "E8:D0:FC", "E0:4F:43", "B8:1E:A4",
            "70:08:94", "58:8E:81", "EC:1B:BD", "58:00:E3",
            "90:35:EA", "5C:93:A2", "64:6E:69",
            "14:B5:CD", "82:6B:F2"
        )

        /** The prefix, raised by the camera's own probe request; never that request alone. */
        fun strengthOf(station: MonitorStation): Strength? = strengthOf(station.mac)?.let {
            if (station.flockProbe && it != Strength.REGISTERED_OUI) Strength.CAMERA_PROBE else it
        }

        fun strengthOf(mac: String): Strength? {
            val prefix = mac.trim().uppercase().replace('-', ':').take(8)
            return when (prefix) {
                in FLOCK_REGISTERED -> Strength.REGISTERED_OUI
                in FIRMWARE_DEFAULT -> Strength.FIRMWARE_DEFAULT_MAC
                in COMMUNITY -> Strength.COMMUNITY_OUI
                else -> null
            }
        }
    }

    private class Report(val atMs: Long, val nonStop: Boolean)

    private val lastReported = HashMap<Strength, Report>()
    private val probeRuns = ProbeRuns()

    /** One match per strength present in the window, strongest first, paced by [repeatMs]. */
    fun onWindow(stations: List<MonitorStation>, nowMs: Long): List<FlockStationMatch> {
        if (stations.isEmpty()) return emptyList()
        val steady = probeRuns.onWindow(stations.filter { strengthOf(it) != null }, nowMs)
        class Tally { var nonStop = false; var devices = 0; var signal: Int? = null; var frequency: Int? = null }
        val tallies = HashMap<Strength, Tally>()
        for (station in stations) {
            val strength = strengthOf(station) ?: continue
            val tally = tallies.getOrPut(strength) { Tally() }
            tally.devices++
            if (station.mac in steady) tally.nonStop = true
            val signal = station.signalDbm
            val best = tally.signal
            if (signal != null && (best == null || signal > best)) {
                tally.signal = signal
                tally.frequency = station.frequencyMhz
            }
            if (tally.frequency == null) tally.frequency = station.frequencyMhz
        }
        val out = ArrayList<FlockStationMatch>()
        for (strength in Strength.values()) {
            val tally = tallies[strength] ?: continue
            val last = lastReported[strength]
            // A clock that went backwards does not hold the report forever
            val paced = last != null && nowMs >= last.atMs && nowMs - last.atMs < repeatMs
            if (paced && (last!!.nonStop || !tally.nonStop)) continue
            lastReported[strength] = Report(nowMs, tally.nonStop)
            out.add(FlockStationMatch(strength, tally.devices, tally.signal, tally.frequency, tally.nonStop))
        }
        return out
    }

    fun clear() {
        lastReported.clear()
        probeRuns.clear()
    }
}
