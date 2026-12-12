package com.flockyou.scanner.monitor

/** What the raw-frame detectors make of one batch. */
data class RawFrameFindings(
    val karmaResponders: List<KarmaResponder> = emptyList(),
    val beaconInconsistencies: List<BeaconInconsistency> = emptyList(),
    val reservationFloods: List<ChannelReservationFlood> = emptyList(),
    val probeMatches: List<ProbeRequestMatch> = emptyList(),
    val flockStations: List<FlockStationMatch> = emptyList()
) {
    val isEmpty: Boolean
        get() = karmaResponders.isEmpty() && beaconInconsistencies.isEmpty() &&
            reservationFloods.isEmpty() && probeMatches.isEmpty() && flockStations.isEmpty()
}

/**
 * The raw-frame detectors with the history each keeps between batches. One instance per
 * scanning service; [evaluate] is synchronized because a second frame source delivers its
 * batches from another coroutine.
 *
 * Karma, beacon inconsistency and probe matching keep one history for all sources: they
 * work on sets of names and channels, which a second source cannot inflate, and the pace
 * of probe rows has to be one for the whole app. The RTS / CTS flood counts frames, so it
 * keeps one history per source: two receivers on one channel hear the same frames, and
 * adding their counts would reach the floor with half the traffic.
 */
class RawFrameDetectors(
    private val karma: KarmaResponderDetector = KarmaResponderDetector(),
    private val beacons: BeaconInconsistencyDetector = BeaconInconsistencyDetector(),
    private val newReservations: () -> ChannelReservationFloodDetector = { ChannelReservationFloodDetector() },
    private val probes: ProbeRequestMatcher = ProbeRequestMatcher(),
    private val flockStations: FlockStationDetector = FlockStationDetector()
) {
    /**
     * @param matchProbes false leaves the stations of [batch] alone (the caller does not want
     *   client devices looked at, e.g. while a capture is being replayed)
     */
    private val reservationsBySource = HashMap<String, ChannelReservationFloodDetector>()

    /** @param source which receiver the batch came from; only the flood count is kept apart by it */
    @Synchronized
    fun evaluate(
        batch: MonitorBatch, nowMs: Long, matchProbes: Boolean = true, source: String = ""
    ): RawFrameFindings {
        val reservations = reservationsBySource[source]
            ?: if (reservationsBySource.size < MAX_SOURCES) newReservations().also { reservationsBySource[source] = it }
            else reservationsBySource.getValue(reservationsBySource.keys.first())
        val window = batch.rawFrames
        val karmaResponders = karma.onWindow(window.apClaims, nowMs)
        return RawFrameFindings(
            karmaResponders = karmaResponders,
            beaconInconsistencies = beacons.onWindow(
                window.apClaims, nowMs, skipSsidConflict = karmaResponders.mapTo(HashSet()) { it.bssid }
            ),
            reservationFloods = reservations.onWindow(window.reservations, nowMs),
            probeMatches = if (matchProbes) probes.onWindow(batch.stations, batch.accessPoints, nowMs) else emptyList(),
            flockStations = if (matchProbes) flockStations.onWindow(batch.stations, nowMs) else emptyList()
        )
    }

    @Synchronized
    fun clear() {
        karma.clear()
        beacons.clear()
        reservationsBySource.clear()
        probes.clear()
        flockStations.clear()
    }

    companion object {
        /** Receivers told apart for the flood count: monitor mode and a few boards. */
        const val MAX_SOURCES = 4
    }
}
