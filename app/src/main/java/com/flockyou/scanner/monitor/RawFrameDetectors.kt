package com.flockyou.scanner.monitor

/** What the raw-frame detectors make of one batch. */
data class RawFrameFindings(
    val karmaResponders: List<KarmaResponder> = emptyList(),
    val beaconInconsistencies: List<BeaconInconsistency> = emptyList(),
    val reservationFloods: List<ChannelReservationFlood> = emptyList(),
    val probeMatches: List<ProbeRequestMatch> = emptyList()
) {
    val isEmpty: Boolean
        get() = karmaResponders.isEmpty() && beaconInconsistencies.isEmpty() &&
            reservationFloods.isEmpty() && probeMatches.isEmpty()
}

/**
 * The raw-frame detectors with the history each keeps between batches. One instance per
 * scanning service; [evaluate] is synchronized because a second frame source delivers its
 * batches from another coroutine.
 *
 * Two sources that hear the same channel both count its RTS / CTS frames, so with two
 * sources the flood floor is reached sooner. Names and channels are sets and are not
 * affected.
 */
class RawFrameDetectors(
    private val karma: KarmaResponderDetector = KarmaResponderDetector(),
    private val beacons: BeaconInconsistencyDetector = BeaconInconsistencyDetector(),
    private val reservations: ChannelReservationFloodDetector = ChannelReservationFloodDetector(),
    private val probes: ProbeRequestMatcher = ProbeRequestMatcher()
) {
    /**
     * @param matchProbes false leaves the stations of [batch] alone (the caller does not want
     *   client devices looked at, e.g. while a capture is being replayed)
     */
    @Synchronized
    fun evaluate(batch: MonitorBatch, nowMs: Long, matchProbes: Boolean = true): RawFrameFindings {
        val window = batch.rawFrames
        val karmaResponders = karma.onWindow(window.apClaims, nowMs)
        return RawFrameFindings(
            karmaResponders = karmaResponders,
            beaconInconsistencies = beacons.onWindow(
                window.apClaims, nowMs, skipSsidConflict = karmaResponders.mapTo(HashSet()) { it.bssid }
            ),
            reservationFloods = reservations.onWindow(window.reservations, nowMs),
            probeMatches = if (matchProbes) probes.onWindow(batch.stations, batch.accessPoints, nowMs) else emptyList()
        )
    }

    @Synchronized
    fun clear() {
        karma.clear()
        beacons.clear()
        reservations.clear()
        probes.clear()
    }
}
