package com.flockyou.detection.remoteid

import com.flockyou.detection.config.DetectionConstants.RemoteIdFlight
import java.util.UUID

/**
 * One recorded flight of one drone: the positions it broadcast while it was being received,
 * for the replay on the Drones map.
 *
 * Holds the drone's own positions only. The phone's position is never part of a recorded
 * flight (the same rule as for the stored track of a detection, see [RemoteIdTrackPoint]).
 */
data class DroneFlightRecord(
    val id: String,
    /** Row identity of the drone's detection (its canonical transmitter address). */
    val droneKey: String,
    /** Broadcast UAS ID, or null while the drone is unidentified. Untrusted text. */
    val uasId: String?,
    val startedAt: Long,
    val endedAt: Long,
    /** Oldest first. */
    val points: List<RemoteIdTrackPoint>,
    val operatorLatitude: Double?,
    val operatorLongitude: Double?
) {
    val durationMs: Long get() = (endedAt - startedAt).coerceAtLeast(0)

    /**
     * True when the drone sent no height (above ground / take-off) during the flight, only an
     * altitude: the vertical value of the flight is then that altitude, and is labelled as such.
     * Height and altitude are never mixed within one flight.
     */
    val verticalIsAltitude: Boolean
        get() = points.none { it.heightM != null } && points.any { it.altitudeM != null }

    /** The flight's vertical value of [point]: height, or altitude for a [verticalIsAltitude] flight. */
    fun verticalOf(point: RemoteIdTrackPoint): Double? = if (verticalIsAltitude) point.altitudeM else point.heightM

    /** Greatest vertical value of the flight (see [verticalIsAltitude]). */
    val maxHeightM: Double? get() = points.mapNotNull { verticalOf(it) }.maxOrNull()

    /** Length of the recorded path in metres. */
    val pathLengthM: Double
        get() = points.zipWithNext { a, b ->
            RemoteIdSnapshot.distanceMeters(a.latitude, a.longitude, b.latitude, b.longitude)
        }.sum()
}

/**
 * A flight that is due to be written. [firstWrite] is false when an earlier state of the same
 * flight was written before: if that row is gone, the history was cleared in between and the
 * flight must not be written back (see `saveDroneFlight` in RemoteIdFlightRecording.kt). A write
 * that fails is reported with [DroneFlightRecorder.onWriteFailed].
 */
data class DroneFlightWrite(val record: DroneFlightRecord, val firstWrite: Boolean)

/**
 * Collects the positions of every drone being received into flights and says when a flight
 * should be written to the database.
 *
 * A flight starts with the first position of a drone and ends when the drone has not sent a
 * position for [gapMs]; a position after that starts a new flight. The exception is a drone
 * with a broadcast ID that was lost in the air: it had not landed when reception stopped, so
 * when the same ID is received again within [resumeMs] the flight continues, with the gap in
 * it (the replay marks such gaps). A drone counts as landed when its last status was "on the
 * ground", or when it sends a height and speed near zero. A drone without an ID is followed
 * by its transmitter address, which says too little to join two receptions. Flights are
 * joined in memory only: after a restart of the scanning service a returning drone starts a
 * new flight. Positions closer together
 * than [minIntervalMs] are dropped. A flight longer than [maxPoints] is thinned to half (every
 * second point), and the spacing of new points doubles with it, so a flight of any length
 * fits the bound and keeps its whole path.
 *
 * Pure: no clock, no Android. Not thread safe by itself; all calls are synchronized here
 * because frames arrive on several coroutines.
 */
class DroneFlightRecorder(
    private val gapMs: Long = RemoteIdFlight.FLIGHT_GAP_MS,
    private val resumeMs: Long = RemoteIdFlight.FLIGHT_RESUME_MS,
    private val minIntervalMs: Long = RemoteIdFlight.TRACK_MIN_INTERVAL_MS,
    private val maxPoints: Int = RemoteIdFlight.FLIGHT_MAX_POINTS,
    private val persistIntervalMs: Long = RemoteIdFlight.FLIGHT_PERSIST_INTERVAL_MS,
    private val minPointsToStore: Int = RemoteIdFlight.FLIGHT_MIN_POINTS,
    private val maxDrones: Int = MAX_DRONES,
    private val newId: () -> String = { UUID.randomUUID().toString() }
) {
    private class Flight(val id: String, val startedAt: Long) {
        val points = ArrayList<RemoteIdTrackPoint>()
        var intervalMs = 0L
        /** Latest row identity of the drone. */
        var droneKey: String = ""
        var uasId: String? = null
        var operatorLatitude: Double? = null
        var operatorLongitude: Double? = null
        var persistedAt = 0L
        /** Written at least once. */
        var persisted = false
        /** Has positions that are not written yet. */
        var dirty = false
        /**
         * The newest position when it came too soon after the last stored one to be kept as a
         * point of its own (a thinned flight spaces its points out). It is still the end of the
         * flight so far, and is written as such.
         */
        var tail: RemoteIdTrackPoint? = null
        var lastUsedAt = startedAt
        /** The drone had landed at its last update: a later reception is another flight. */
        var landed = false
        /** Followed by its broadcast ID (not by a transmitter address). */
        var identified = false

        /** How long this flight may go without a position before the next one starts a new flight. */
        fun allowedGap(gapMs: Long, resumeMs: Long): Long = if (identified && !landed) maxOf(gapMs, resumeMs) else gapMs
    }

    private val flights = HashMap<String, Flight>()

    /** Positions at or before this time are not recorded: they were received before a wipe or in ephemeral mode. */
    private var notBeforeMs = Long.MIN_VALUE

    /** The same per drone, for a drone whose stored flight was deleted. */
    private val notBeforeByKey = HashMap<String, Long>()

    /** Number of drones with a flight in memory. */
    val size: Int get() = synchronized(this) { flights.size }

    /**
     * Take the newest state of one drone.
     *
     * @param droneKey the drone's row identity (canonical transmitter address). A drone that
     *   has a UAS ID is followed by that ID instead, so a row identity that changes (an
     *   unidentified drone that turns out to be a known one, two transmitter addresses merged
     *   into one drone) does not split its flight.
     * @param track the tracker's recent positions of the drone, oldest first (it keeps one a
     *   second; updates come less often). Empty: the position of [snapshot] is used.
     * @param now phone clock, ms
     * @return the flight to write (insert or replace by id) when a write is due, else null.
     *   Report the outcome of a failed write with [onWriteFailed].
     */
    fun onUpdate(
        droneKey: String,
        snapshot: RemoteIdSnapshot,
        now: Long,
        track: List<RemoteIdTrackPoint> = emptyList()
    ): DroneFlightWrite? = synchronized(this) {
        val key = keyFor(droneKey, snapshot.uasId, snapshot.addresses)
        val cutoff = maxOf(notBeforeMs, notBeforeByKey[key] ?: Long.MIN_VALUE)
        val incoming = track.ifEmpty { listOfNotNull(pointOf(snapshot)) }
            .filter { it.timeMs > cutoff && it.latitude in -90.0..90.0 && it.longitude in -180.0..180.0 }
        if (incoming.isEmpty()) return null

        var flight = flights[key]
        val last = flight?.let { it.tail ?: it.points.lastOrNull() }
        // Only what is newer than the recorded end counts; the tracker repeats its whole window
        var fresh = if (last == null) incoming else incoming.filter { it.timeMs > last.timeMs }
        if (fresh.isEmpty()) {
            flight?.lastUsedAt = now
            return null
        }
        val identified = key.startsWith(UAS_KEY)
        // A gap in reception inside what is new: what came before it belongs to an earlier
        // flight (already written, or over), the flight now being received starts after it.
        // An identified drone whose flight is still held and had not landed keeps that flight
        // across it. Without a held flight the split stays: the earlier part may already be a
        // stored flight, and must not be recorded a second time.
        val innerGap = if (identified && flight != null && !flight.landed) maxOf(gapMs, resumeMs) else gapMs
        val afterGap = (fresh.size - 1 downTo 1).firstOrNull { fresh[it].timeMs - fresh[it - 1].timeMs > innerGap }
        if (afterGap != null) {
            fresh = fresh.subList(afterGap, fresh.size)
            flight = null
        }
        if (flight == null ||
            (last != null && fresh.first().timeMs - last.timeMs > flight.allowedGap(gapMs, resumeMs))
        ) {
            if (key !in flights && flights.size >= maxDrones) evictOldest()
            flight = Flight(newId(), fresh.first().timeMs).also {
                it.intervalMs = minIntervalMs
                flights[key] = it
            }
        }
        flight.droneKey = droneKey
        flight.lastUsedAt = now
        flight.identified = identified
        flight.landed = hasLanded(snapshot)
        snapshot.uasId?.takeIf { it.isNotBlank() }?.let { flight.uasId = it }
        if (snapshot.hasOperatorPosition) {
            flight.operatorLatitude = snapshot.operatorLatitude
            flight.operatorLongitude = snapshot.operatorLongitude
        }

        for (point in fresh) {
            val newest = flight.points.lastOrNull()
            // The phone's own position at that moment is not recorded
            val own = point.copy(phoneLatitude = null, phoneLongitude = null)
            flight.dirty = true
            if (newest != null && point.timeMs - newest.timeMs < flight.intervalMs) {
                flight.tail = own
                continue
            }
            flight.points += own
            flight.tail = null
            if (flight.points.size > maxPoints) thin(flight)
        }

        if (flight.points.size + (if (flight.tail != null) 1 else 0) < minPointsToStore) return null
        val firstWrite = !flight.persisted
        if (!flight.dirty) return null
        if (!firstWrite && now - flight.persistedAt < persistIntervalMs) return null
        flight.persistedAt = now
        flight.persisted = true
        flight.dirty = false
        DroneFlightWrite(record(flight), firstWrite)
    }

    /**
     * The flight key of a drone: its UAS ID when it has one, else its row identity. A flight
     * begun while the drone was unidentified (under its row identity, or under another of its
     * transmitter [addresses]) moves to the UAS ID once the drone is identified.
     */
    private fun keyFor(droneKey: String, uasId: String?, addresses: List<String>): String {
        val id = uasId?.takeIf { it.isNotBlank() } ?: return ADDRESS_KEY + droneKey
        val key = UAS_KEY + id
        for (address in listOf(droneKey) + addresses) {
            val addressKey = ADDRESS_KEY + address
            val begun = flights.remove(addressKey)
            if (begun != null && key !in flights) flights[key] = begun
            notBeforeByKey.remove(addressKey)?.let { notBeforeByKey[key] = maxOf(it, notBeforeByKey[key] ?: it) }
        }
        return key
    }

    /**
     * The drone says it is on the ground, or (many drones never set that status) sends a
     * height and a speed of about zero.
     */
    private fun hasLanded(snapshot: RemoteIdSnapshot): Boolean {
        when (snapshot.statusEnum) {
            RemoteIdStatus.GROUND -> return true
            RemoteIdStatus.AIRBORNE -> return false
            else -> {}
        }
        val height = snapshot.heightM ?: return false
        val speed = snapshot.speedMps ?: return false
        return height <= RemoteIdFlight.FLIGHT_LANDED_MAX_HEIGHT_M && speed <= RemoteIdFlight.FLIGHT_LANDED_MAX_SPEED_MPS
    }

    private fun pointOf(snapshot: RemoteIdSnapshot): RemoteIdTrackPoint? {
        val latitude = snapshot.droneLatitude ?: return null
        val longitude = snapshot.droneLongitude ?: return null
        val fixAt = snapshot.positionUpdatedAt ?: return null
        return RemoteIdTrackPoint(
            timeMs = fixAt,
            latitude = latitude,
            longitude = longitude,
            altitudeM = snapshot.altitudeGeoM ?: snapshot.altitudeBaroM,
            heightM = snapshot.heightM,
            speedMps = snapshot.speedMps,
            directionDeg = snapshot.directionDeg
        )
    }

    /**
     * Flights with positions that have not been written yet (the end of a flight has no later
     * update to trigger its write; also wanted before the service stops).
     */
    fun unsaved(now: Long): List<DroneFlightWrite> = synchronized(this) {
        flights.values.filter { f -> f.points.size + (if (f.tail != null) 1 else 0) >= minPointsToStore && f.dirty }
            .map { f ->
                val firstWrite = !f.persisted
                f.persisted = true
                f.dirty = false
                f.persistedAt = now
                DroneFlightWrite(record(f), firstWrite)
            }
    }

    /**
     * The write returned for [write] did not reach the database: the flight keeps its unsaved
     * state (and, for a first write, is still unwritten) so the next write carries it.
     */
    fun onWriteFailed(write: DroneFlightWrite) {
        synchronized(this) {
            val flight = flights.values.firstOrNull { it.id == write.record.id } ?: return
            flight.dirty = true
            if (write.firstWrite) flight.persisted = false
        }
    }

    /**
     * Drop flights whose drone has sent no position for as long as its flight could still be
     * continued (the gap time; longer for an identified drone lost in the air): they are over,
     * and a later position starts a new flight anyway. Call after [unsaved] has been written.
     */
    fun dropEnded(now: Long) {
        synchronized(this) {
            flights.entries.removeAll { (_, f) ->
                now - ((f.tail ?: f.points.lastOrNull())?.timeMs ?: f.startedAt) > f.allowedGap(gapMs, resumeMs)
            }
            notBeforeByKey.entries.removeAll { (_, cutoff) -> now - cutoff > FORGET_CUTOFF_AFTER_MS }
        }
    }

    /**
     * The stored row of this flight was deleted (history cleared in the UI process): forget the
     * flight, and do not record what its drone sent up to [now] again from the tracker's window.
     */
    fun forget(flightId: String, now: Long) {
        synchronized(this) {
            val key = flights.entries.firstOrNull { it.value.id == flightId }?.key ?: return
            flights.remove(key)
            if (notBeforeByKey.size >= maxDrones) {
                // Bounded: fall back to one cutoff for every drone
                notBeforeByKey.clear()
                notBeforeMs = maxOf(notBeforeMs, now)
            } else {
                notBeforeByKey[key] = now
            }
        }
    }

    /**
     * Forget everything, and record nothing that was received up to [now] (history wiped,
     * ephemeral mode on): the tracker still holds those positions and repeats them.
     */
    fun clear(now: Long) {
        synchronized(this) {
            flights.clear()
            notBeforeByKey.clear()
            notBeforeMs = maxOf(notBeforeMs, now)
        }
    }

    private fun record(flight: Flight) = DroneFlightRecord(
        id = flight.id,
        droneKey = flight.droneKey,
        uasId = flight.uasId,
        startedAt = flight.startedAt,
        endedAt = (flight.tail ?: flight.points.last()).timeMs,
        points = flight.points + listOfNotNull(flight.tail),
        operatorLatitude = flight.operatorLatitude,
        operatorLongitude = flight.operatorLongitude
    )

    /** Keep every second point and both ends; later points are taken at twice the spacing. */
    private fun thin(flight: Flight) {
        val points = flight.points
        val lastIndex = points.size - 1
        val kept = points.filterIndexed { index, _ -> index % 2 == 0 || index == lastIndex }
        points.clear()
        points.addAll(kept)
        flight.intervalMs = (flight.intervalMs * 2).coerceAtMost(MAX_INTERVAL_MS)
    }

    private fun evictOldest() {
        flights.minByOrNull { it.value.lastUsedAt }?.let { flights.remove(it.key) }
    }

    companion object {
        private const val MAX_DRONES = 200
        private const val MAX_INTERVAL_MS = 60_000L
        private const val ADDRESS_KEY = "a:"
        private const val UAS_KEY = "u:"
        /** A per-drone cutoff is older than anything the tracker still holds after this long. */
        private const val FORGET_CUTOFF_AFTER_MS = 30 * 60_000L
    }
}
