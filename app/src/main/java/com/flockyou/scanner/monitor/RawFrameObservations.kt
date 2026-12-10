package com.flockyou.scanner.monitor

import com.flockyou.detection.config.DetectionConstants

/**
 * What one access point address said about itself in one aggregation window, beyond the
 * single name and security line [MonitorAccessPoint] keeps.
 */
data class MonitorApClaims(
    val bssid: String,
    /** Network names in its probe responses (hidden / empty names left out). */
    val probeResponseSsids: Set<String>,
    /** Network names in its beacons. */
    val beaconSsids: Set<String>,
    /** It advertised a network without encryption (privacy bit clear). */
    val openSeen: Boolean,
    /** It advertised a network with encryption (privacy bit set). */
    val protectedSeen: Boolean,
    /** 2.4 GHz channels it claimed in the DS Parameter Set, by network name. */
    val channelsBySsid: Map<String, Set<Int>>,
    val signalDbm: Int?
)

/** RTS / CTS frames heard on one channel in one window. */
data class MonitorReservations(
    /** Centre frequency in MHz; 0 when the source did not report one. */
    val frequencyMhz: Int,
    val rtsFrames: Int,
    val ctsFrames: Int,
    /** RTS / CTS frames reserving [DetectionConstants.Wifi.RESERVATION_LONG_DURATION_MICROS] or more. */
    val longFrames: Int,
    /** Sum of the reservations asked for by the long frames, in microseconds. */
    val longReservedMicros: Long,
    val signalDbm: Int?
)

/** Per-window input of the raw-frame detectors, carried by [MonitorBatch.rawFrames]. */
data class RawFrameWindow(
    val apClaims: List<MonitorApClaims> = emptyList(),
    val reservations: List<MonitorReservations> = emptyList(),
    /** Latest Remote ID broadcast per transmitter. */
    val remoteId: List<MonitorRemoteId> = emptyList()
) {
    companion object {
        val EMPTY = RawFrameWindow()
    }
}

/**
 * Collects, per aggregation window, the frame details the raw-frame detectors work on, and
 * remembers the names of hidden networks across windows. Owned by [MonitorFrameAggregator]
 * (same single thread). Pure Kotlin, unit tested in `RawFrameCollectorTest`.
 *
 * Kept: access point addresses with the network names, open / encrypted flag and channel
 * they advertised; RTS / CTS counts per channel; Remote ID broadcasts. Nothing about
 * stations is kept here, and no frame body other than the Remote ID element.
 *
 * Every table has a ceiling, so a flood of forged addresses or names cannot grow it.
 */
class RawFrameCollector {

    companion object {
        const val MAX_ACCESS_POINTS = 1024
        /** Names kept per access point and window; a karma responder is long past its threshold by then. */
        const val MAX_SSIDS_PER_AP = 16
        const val MAX_CHANNELS_PER_SSID = 4
        const val MAX_FREQUENCIES = 64
        const val MAX_REMOTE_ID_SENDERS = 64
        /** Hidden access points whose name is remembered across windows. */
        const val MAX_HIDDEN_NETWORKS = 1024
    }

    private class Claims {
        val probeResponseSsids = LinkedHashSet<String>()
        val beaconSsids = LinkedHashSet<String>()
        var open = false
        var protectedSeen = false
        val channels = LinkedHashMap<String, LinkedHashSet<Int>>()
        var signal: Int? = null
    }

    private class Reservations {
        var rts = 0
        var cts = 0
        var long = 0
        var longMicros = 0L
        var signal: Int? = null
    }

    private val claims = LinkedHashMap<String, Claims>()
    private val reservations = LinkedHashMap<Int, Reservations>()
    private val remoteId = LinkedHashMap<String, MonitorRemoteId>()

    /**
     * BSSID -> name of networks whose beacons hide it; "" until the name is learned. Access
     * order, oldest dropped. An entry is only created by a beacon with an empty name, so
     * names of ordinary networks never enter this table.
     */
    private val hiddenNames = object : LinkedHashMap<String, String>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) =
            size > MAX_HIDDEN_NETWORKS
    }

    fun onFrame(frame: Dot11Frame, frequencyMhz: Int?, signalDbm: Int?) {
        when (frame.kind) {
            Dot11Frame.Kind.BEACON, Dot11Frame.Kind.PROBE_RESPONSE -> {
                onAccessPointFrame(frame, frequencyMhz, signalDbm)
                onRemoteId(frame, signalDbm)
            }
            Dot11Frame.Kind.RTS, Dot11Frame.Kind.CTS -> onReservation(frame, frequencyMhz, signalDbm)
            Dot11Frame.Kind.OTHER_MANAGEMENT -> when (frame.managementSubtype) {
                Dot11Frame.SUBTYPE_ACTION -> onRemoteId(frame, signalDbm)
                // A station joining a hidden network names it in its (re)association request
                Dot11Frame.SUBTYPE_ASSOCIATION_REQUEST, Dot11Frame.SUBTYPE_REASSOCIATION_REQUEST ->
                    learnHiddenName(frame.bssid, frame.ssid)
                else -> Unit
            }
            else -> Unit
        }
    }

    private fun onAccessPointFrame(frame: Dot11Frame, frequencyMhz: Int?, signalDbm: Int?) {
        val bssid = frame.bssid ?: return
        if (Dot11Frame.isGroupAddress(bssid)) return
        val ssid = frame.ssid.orEmpty()
        val beacon = frame.kind == Dot11Frame.Kind.BEACON
        if (ssid.isEmpty()) {
            if (beacon && !hiddenNames.containsKey(bssid)) hiddenNames[bssid] = ""
        } else if (!beacon) {
            learnHiddenName(bssid, ssid)
        }

        var entry = claims[bssid]
        if (entry == null) {
            if (claims.size >= MAX_ACCESS_POINTS) return
            entry = Claims()
            claims[bssid] = entry
        }
        entry.signal = stronger(entry.signal, signalDbm)
        val capabilities = frame.capabilities.orEmpty()
        // The privacy bit sits in the fixed part of the frame, so the open / encrypted
        // distinction survives a frame cut short by the snap length; the finer security
        // details (which the cut can remove) are deliberately not compared.
        if (capabilities.contains("WEP") || capabilities.contains("WPA") || capabilities.contains("RSN")) {
            entry.protectedSeen = true
        } else {
            entry.open = true
        }
        if (ssid.isEmpty()) return
        val names = if (beacon) entry.beaconSsids else entry.probeResponseSsids
        if (names.size < MAX_SSIDS_PER_AP) names.add(ssid)
        // Only a 2.4 GHz DS Parameter Set names a channel unambiguously (the element is
        // usually absent on 5 GHz); a neighbouring-channel reception still carries the true one
        val channel = frame.dsChannel
        if (channel != null && channel in 1..14 && (frequencyMhz == null || frequencyMhz in 2400..2500)) {
            val channels = entry.channels[ssid]
                ?: if (entry.channels.size < MAX_SSIDS_PER_AP) LinkedHashSet<Int>().also { entry.channels[ssid] = it } else null
            if (channels != null && channels.size < MAX_CHANNELS_PER_SSID) channels.add(channel)
        }
    }

    private fun learnHiddenName(bssid: String?, ssid: String?) {
        if (bssid == null || ssid.isNullOrEmpty()) return
        // Only for an address already heard beaconing without a name
        if (hiddenNames.containsKey(bssid)) hiddenNames[bssid] = ssid
    }

    private fun onReservation(frame: Dot11Frame, frequencyMhz: Int?, signalDbm: Int?) {
        val key = frequencyMhz ?: 0
        var entry = reservations[key]
        if (entry == null) {
            if (reservations.size >= MAX_FREQUENCIES) return
            entry = Reservations()
            reservations[key] = entry
        }
        if (frame.kind == Dot11Frame.Kind.RTS) entry.rts++ else entry.cts++
        val duration = frame.durationMicros ?: return
        if (duration >= DetectionConstants.Wifi.RESERVATION_LONG_DURATION_MICROS) {
            entry.long++
            entry.longMicros += duration
            entry.signal = stronger(entry.signal, signalDbm)
        }
    }

    private fun onRemoteId(frame: Dot11Frame, signalDbm: Int?) {
        val found = RemoteIdFrameExtractor.extract(frame, signalDbm) ?: return
        if (found.address !in remoteId && remoteId.size >= MAX_REMOTE_ID_SENDERS) return
        remoteId[found.address] = found
    }

    /**
     * The name learned for a network whose beacons hide it (from a probe response or an
     * association request naming it), or null. Kept across windows.
     */
    fun revealedName(bssid: String): String? = hiddenNames[bssid]?.takeIf { it.isNotEmpty() }

    /** Hands out the window and starts a new one. The hidden-name memory is kept. */
    fun drain(): RawFrameWindow {
        if (claims.isEmpty() && reservations.isEmpty() && remoteId.isEmpty()) return RawFrameWindow.EMPTY
        val window = RawFrameWindow(
            apClaims = claims.map { (bssid, c) ->
                MonitorApClaims(
                    bssid, c.probeResponseSsids.toSet(), c.beaconSsids.toSet(), c.open, c.protectedSeen,
                    c.channels.mapValues { it.value.toSet() }, c.signal
                )
            },
            reservations = reservations.map { (frequency, r) ->
                MonitorReservations(frequency, r.rts, r.cts, r.long, r.longMicros, r.signal)
            },
            remoteId = remoteId.values.toList()
        )
        claims.clear()
        reservations.clear()
        remoteId.clear()
        return window
    }

    private fun stronger(a: Int?, b: Int?): Int? = when {
        a == null -> b
        b == null -> a
        else -> maxOf(a, b)
    }
}
