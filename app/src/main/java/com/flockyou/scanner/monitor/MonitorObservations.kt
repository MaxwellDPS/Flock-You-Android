package com.flockyou.scanner.monitor

/** An access point heard in one aggregation window (beacon or probe response). */
data class MonitorAccessPoint(
    val bssid: String,
    /** "" while only hidden beacons were heard. */
    val ssid: String,
    val frequencyMhz: Int,
    /** Strongest reading in the window; null when the radio reported none. */
    val signalDbm: Int?,
    val capabilities: String,
    val hidden: Boolean,
    /**
     * The beacons of this network hide its name; [ssid] was learned from a probe response or
     * an association request (possibly in an earlier window, see [RawFrameCollector]).
     */
    val nameRevealed: Boolean = false
)

/** A station (anything that is not an access point) heard transmitting in one window. */
data class MonitorStation(
    val mac: String,
    val signalDbm: Int?,
    /** Network it exchanged data frames with, when one was seen. */
    val bssid: String?,
    /** Network names it asked for in directed probe requests. */
    val probedSsids: Set<String>,
    val frames: Int,
    /** Locally administered address: a private (rotating) address, not a vendor's. */
    val randomized: Boolean,
    val frequencyMhz: Int?,
    /** It sent the exact probe request known from Flock cameras ([FlockProbeSignature]). */
    val flockProbe: Boolean = false,
    /** It sent a probe request without a network name in this window. */
    val wildcardProbe: Boolean = false
)

/** Deauthentication / disassociation frames for one network in one window. */
data class MonitorDeauthBurst(
    val bssid: String,
    /** Frames counted, retransmissions excluded. */
    val frames: Int,
    /** How many of them were addressed to everyone. */
    val broadcastFrames: Int,
    /** Distinct unicast receivers. */
    val targets: Set<String>,
    val reasonCodes: Set<Int>,
    val signalDbm: Int?
)

data class MonitorBatch(
    val windowStartMs: Long,
    val windowEndMs: Long,
    val framesParsed: Int,
    val framesDropped: Int,
    val accessPoints: List<MonitorAccessPoint>,
    val stations: List<MonitorStation>,
    val deauthBursts: List<MonitorDeauthBurst>,
    /** Frequencies frames were received on, for the "channels covered" status line. */
    val frequenciesMhz: Set<Int>,
    /** Input of the raw-frame detectors (karma, beacon conflicts, RTS/CTS flood, Remote ID). */
    val rawFrames: RawFrameWindow = RawFrameWindow.EMPTY
)

/**
 * Turns captured frames into per-window observations. Pure Kotlin, single-threaded (the
 * capture loop owns it), unit tested in `MonitorFrameAggregatorTest`.
 *
 * Nothing but addresses, network names, security flags, channel and signal is kept. Frame
 * bodies of data frames are not looked at.
 */
class MonitorFrameAggregator(private val startMs: Long = 0L) {

    companion object {
        /**
         * Per-window ceilings. A flood of frames with made-up addresses must not grow the
         * tables without bound; real surroundings stay far below these.
         */
        const val MAX_ACCESS_POINTS = 1024
        const val MAX_STATIONS = 2048
        const val MAX_DEAUTH_NETWORKS = 2048
        const val MAX_PROBED_SSIDS = 8
        /** BSSIDs remembered across windows so an access point is not listed as a station. */
        const val MAX_KNOWN_BSSIDS = 4096
    }

    private class ApEntry(
        var ssid: String, var frequency: Int, var signal: Int?, var capabilities: String
    )

    private class StationEntry(
        var signal: Int?, var bssid: String?, val probed: LinkedHashSet<String>,
        var frames: Int, var frequency: Int?, var flockProbe: Boolean = false,
        var wildcardProbe: Boolean = false
    )

    private class DeauthEntry(
        var frames: Int, var broadcast: Int, val targets: LinkedHashSet<String>,
        val reasons: LinkedHashSet<Int>, var signal: Int?
    )

    private val accessPoints = LinkedHashMap<String, ApEntry>()
    private val stations = LinkedHashMap<String, StationEntry>()
    private val deauths = LinkedHashMap<String, DeauthEntry>()
    private val frequencies = LinkedHashSet<Int>()
    private val knownBssids = object : LinkedHashMap<String, Boolean>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?) =
            size > MAX_KNOWN_BSSIDS
    }
    private val rawFrames = RawFrameCollector()
    private var windowStart = startMs
    private var parsed = 0
    private var dropped = 0

    /** Feeds one pcap record (radiotap header + 802.11 frame). */
    fun onRecord(record: PcapRecord) {
        val radiotap = RadiotapHeader.parse(record.data)
        if (radiotap == null || radiotap.badFcs) { dropped++; return }
        // The FCS is only at the end of the bytes we hold when the frame was not truncated
        val whole = record.data.size >= record.originalLength
        val end = if (radiotap.hasFcs && whole) record.data.size - 4 else record.data.size
        val frame = Dot11Frame.parse(record.data, radiotap.length, end)
        if (frame == null) { dropped++; return }
        parsed++
        radiotap.frequencyMhz?.let { frequencies.add(it) }
        onFrame(frame, radiotap.frequencyMhz, radiotap.signalDbm)
    }

    /**
     * Feeds one 802.11 frame that arrives without a radiotap header (ESP32 USB sniffer):
     * [data] from [offset] up to [end], which excludes the FCS.
     */
    fun onRawFrame(data: ByteArray, offset: Int, end: Int, frequencyMhz: Int?, signalDbm: Int?) {
        val frame = Dot11Frame.parse(data, offset, end)
        if (frame == null) { dropped++; return }
        parsed++
        frequencyMhz?.let { frequencies.add(it) }
        onFrame(frame, frequencyMhz, signalDbm?.takeIf { it in -120..-10 })
    }

    internal fun onFrame(frame: Dot11Frame, frequencyMhz: Int?, signalDbm: Int?) {
        rawFrames.onFrame(frame, frequencyMhz, signalDbm)
        when (frame.kind) {
            Dot11Frame.Kind.BEACON, Dot11Frame.Kind.PROBE_RESPONSE -> {
                val bssid = frame.bssid ?: return
                if (Dot11Frame.isGroupAddress(bssid)) return
                knownBssids[bssid] = true
                stations.remove(bssid)
                // A 2.4 GHz beacon is also heard on the neighbouring channels; the DS
                // Parameter Set says which channel the network is really on.
                val frequency = dsFrequency(frame.dsChannel, frequencyMhz) ?: frequencyMhz ?: return
                val entry = accessPoints[bssid]
                if (entry == null) {
                    if (accessPoints.size >= MAX_ACCESS_POINTS) return
                    accessPoints[bssid] = ApEntry(
                        frame.ssid.orEmpty(), frequency, signalDbm, frame.capabilities.orEmpty()
                    )
                } else {
                    // A probe response names a network whose beacons hide the name
                    if (entry.ssid.isEmpty() && !frame.ssid.isNullOrEmpty()) entry.ssid = frame.ssid
                    if (entry.capabilities.isEmpty()) entry.capabilities = frame.capabilities.orEmpty()
                    entry.signal = stronger(entry.signal, signalDbm)
                    entry.frequency = frequency
                }
            }
            Dot11Frame.Kind.PROBE_REQUEST -> {
                val station = station(frame.transmitter, signalDbm, frequencyMhz) ?: return
                val ssid = frame.ssid
                if (ssid.isNullOrEmpty()) station.wildcardProbe = true
                if (!station.flockProbe && frame.body?.let(FlockProbeSignature::matches) == true) station.flockProbe = true
                if (!ssid.isNullOrEmpty() && station.probed.size < MAX_PROBED_SSIDS) station.probed.add(ssid)
            }
            Dot11Frame.Kind.DATA -> {
                // Only the station side of a data frame is a station sighting; the access
                // point side is already covered by its beacons
                if (frame.toAp) {
                    val station = station(frame.transmitter, signalDbm, frequencyMhz) ?: return
                    frame.bssid?.let { station.bssid = it }
                }
            }
            Dot11Frame.Kind.DEAUTH, Dot11Frame.Kind.DISASSOC -> {
                // A retransmission is the same frame again, not one more deauthentication
                if (frame.retry) return
                val bssid = frame.bssid ?: return
                if (bssid !in deauths && deauths.size >= MAX_DEAUTH_NETWORKS) return
                val entry = deauths.getOrPut(bssid) {
                    DeauthEntry(0, 0, LinkedHashSet(), LinkedHashSet(), null)
                }
                entry.frames++
                if (frame.receiver == Dot11Frame.BROADCAST) entry.broadcast++
                else if (entry.targets.size < 64) entry.targets.add(frame.receiver)
                frame.reasonCode?.let { if (entry.reasons.size < 8) entry.reasons.add(it) }
                entry.signal = stronger(entry.signal, signalDbm)
            }
            Dot11Frame.Kind.RTS -> station(frame.transmitter, signalDbm, frequencyMhz)
            else -> Unit
        }
    }

    private fun station(mac: String?, signalDbm: Int?, frequencyMhz: Int?): StationEntry? {
        if (mac == null || Dot11Frame.isGroupAddress(mac) || knownBssids.containsKey(mac)) return null
        var entry = stations[mac]
        if (entry == null) {
            if (stations.size >= MAX_STATIONS) return null
            entry = StationEntry(null, null, LinkedHashSet(), 0, null)
            stations[mac] = entry
        }
        entry.frames++
        entry.signal = stronger(entry.signal, signalDbm)
        if (frequencyMhz != null) entry.frequency = frequencyMhz
        return entry
    }

    /** Hands out what was collected since the last call and starts a new window. */
    fun drain(nowMs: Long): MonitorBatch {
        val batch = MonitorBatch(
            windowStartMs = windowStart,
            windowEndMs = nowMs,
            framesParsed = parsed,
            framesDropped = dropped,
            accessPoints = accessPoints.map { (bssid, e) ->
                // A hidden network keeps the name it was once heard answering with
                val revealed = rawFrames.revealedName(bssid)
                val ssid = e.ssid.ifEmpty { revealed.orEmpty() }
                MonitorAccessPoint(
                    bssid, ssid, e.frequency, e.signal, e.capabilities, ssid.isEmpty(),
                    nameRevealed = revealed != null && revealed == ssid
                )
            },
            stations = stations.map { (mac, e) ->
                MonitorStation(
                    mac, e.signal, e.bssid, e.probed.toSet(), e.frames,
                    Dot11Frame.isLocallyAdministered(mac), e.frequency, e.flockProbe, e.wildcardProbe
                )
            },
            deauthBursts = deauths.map { (bssid, e) ->
                MonitorDeauthBurst(bssid, e.frames, e.broadcast, e.targets.toSet(), e.reasons.toSet(), e.signal)
            },
            frequenciesMhz = frequencies.toSet(),
            rawFrames = rawFrames.drain()
        )
        accessPoints.clear()
        stations.clear()
        deauths.clear()
        frequencies.clear()
        parsed = 0
        dropped = 0
        windowStart = nowMs
        return batch
    }

    private fun stronger(a: Int?, b: Int?): Int? = when {
        a == null -> b
        b == null -> a
        else -> maxOf(a, b)
    }

    /** 2.4 GHz centre frequency for a DS channel, when the frame was received on 2.4 GHz. */
    private fun dsFrequency(dsChannel: Int?, receivedOnMhz: Int?): Int? {
        if (dsChannel == null) return null
        if (receivedOnMhz != null && receivedOnMhz !in 2400..2500) return null
        return when (dsChannel) {
            in 1..13 -> 2407 + 5 * dsChannel
            14 -> 2484
            else -> null
        }
    }
}

/** A deauthentication flood against one network. */
data class DeauthFlood(
    val bssid: String,
    /** Frames inside the sliding window, retransmissions excluded. */
    val frames: Int,
    val broadcastFrames: Int,
    val targets: Int,
    val reasonCodes: Set<Int>,
    val signalDbm: Int?,
    /** [DeauthFloodDetector.HIGH_FRAMES] or more: the volume of an attack tool's burst. */
    val high: Boolean
)

/**
 * Decides when deauthentication / disassociation frames amount to an attack. Pure Kotlin,
 * unit tested in `DeauthFloodDetectorTest`.
 *
 * Why these numbers: a real disconnect is one frame (its MAC-layer retransmissions carry the
 * retry bit and are not counted by [MonitorFrameAggregator]). An access point dropping a few
 * clients, or announcing a restart with a couple of broadcast frames, stays in single
 * digits. Attack tools send new frames continuously: aireplay-ng sends 64 to the client and
 * 64 to the access point per requested deauth (aircrack-ng documentation, "Deauthentication"),
 * mdk4 sends until stopped. Ten new frames for one network inside ten seconds is therefore
 * the reporting floor, and one tool burst (64) is high confidence.
 *
 * Bursts arrive in batches (every 10 s from both the monitor daemon and the ESP32 sniffer)
 * and are stamped with the batch time, not the frame time: frames counted in one batch
 * happened anywhere in the preceding batch period. A strict 10 s window dropped the previous
 * batch as soon as the next arrived (10 s plus processing delay later), so a flood split
 * across two batches was never added up. A sample therefore stays for [WINDOW_MS] plus
 * [BATCH_SLACK_MS]: the previous batch always counts with the current one. This can only
 * add frames to a window, never remove them, so no flood is reported less often than before.
 */
class DeauthFloodDetector(
    private val windowMs: Long = WINDOW_MS,
    private val minFrames: Int = MIN_FRAMES,
    private val highFrames: Int = HIGH_FRAMES
) {
    companion object {
        const val WINDOW_MS = 10_000L
        /** Covers the delay between two batches beyond the window (see the class comment). */
        const val BATCH_SLACK_MS = 3_000L
        const val MIN_FRAMES = 10
        const val HIGH_FRAMES = 64
        private const val MAX_TRACKED_NETWORKS = 256
    }

    private class Sample(val atMs: Long, val burst: MonitorDeauthBurst)

    private val history = LinkedHashMap<String, ArrayDeque<Sample>>()

    /** Feeds the bursts of one batch; returns the networks that are over the floor now. */
    fun onBursts(bursts: List<MonitorDeauthBurst>, nowMs: Long): List<DeauthFlood> {
        for (burst in bursts) {
            if (burst.frames <= 0) continue
            if (burst.bssid !in history && history.size >= MAX_TRACKED_NETWORKS) continue
            history.getOrPut(burst.bssid) { ArrayDeque() }.addLast(Sample(nowMs, burst))
        }
        val floods = ArrayList<DeauthFlood>()
        val it = history.entries.iterator()
        while (it.hasNext()) {
            val (bssid, samples) = it.next()
            while (samples.isNotEmpty() && nowMs - samples.first().atMs > windowMs + BATCH_SLACK_MS) samples.removeFirst()
            if (samples.isEmpty()) { it.remove(); continue }
            val frames = samples.sumOf { it.burst.frames }
            if (frames < minFrames) continue
            floods.add(
                DeauthFlood(
                    bssid = bssid,
                    frames = frames,
                    broadcastFrames = samples.sumOf { it.burst.broadcastFrames },
                    targets = samples.flatMapTo(HashSet()) { it.burst.targets }.size,
                    reasonCodes = samples.flatMapTo(LinkedHashSet()) { it.burst.reasonCodes },
                    signalDbm = samples.mapNotNull { it.burst.signalDbm }.maxOrNull(),
                    high = frames >= highFrames
                )
            )
        }
        return floods
    }

    fun clear() = history.clear()
}
