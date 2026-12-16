package com.flockyou.adsb.track

import com.flockyou.adsb.decode.AdsbMessage
import com.flockyou.adsb.decode.CprFormat
import com.flockyou.adsb.decode.CprDecoder
import com.flockyou.adsb.decode.CprPosition
import com.flockyou.adsb.decode.GeoPoint
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Keeps the current state of every aircraft heard, in memory only.
 *
 * Positions are decoded globally from an even/odd CPR pair received within [Config.pairWindowMs]
 * (airborne) or the surface window (see [Config.surfacePairWindowMs]), and locally from the
 * aircraft's own last position while that is fresh. A decoded position that would mean flying
 * faster than [Config.maxPlausibleSpeedKt] is discarded and the CPR pair cleared, so one bad pair
 * cannot stick; when the rejected position came from a global pair, the last position and the
 * trail are cleared as well. Surface positions also need a reference ([receiverPosition] or a
 * last position) to resolve their 90° ambiguity.
 *
 * An address is confirmed after [Config.minMessagesToConfirm] messages: parity passes by chance
 * for about one random bit pattern in 150,000 once one-bit repair is allowed, so a single frame
 * can carry an address no aircraft has. Unconfirmed aircraft are tracked but left out of
 * [snapshot] by default, and a frame that needed a repair never starts a new aircraft.
 *
 * Not thread-safe: call it from one thread (the receiver's decode loop). Time is passed in and
 * should come from a clock that does not jump (elapsed time since boot). If it does go back by
 * more than [Config.clockStepToleranceMs], all stored times are moved back by the same amount,
 * so expiry and pairing keep working; a smaller step back is treated as no time passing.
 */
class AircraftTracker(private val config: Config = Config()) {

    data class Config(
        /** An aircraft not heard for this long is dropped. */
        val expiryMs: Long = 60_000,
        /** Even and odd airborne messages further apart than this are not paired. */
        val pairWindowMs: Long = 10_000,
        /**
         * Even and odd surface messages further apart than this are not paired, when both carry
         * a ground speed of at most [slowSurfaceMaxSpeedKt]. DO-260B A.1.7.8 / ICAO Doc 9871:
         * 50 s, unless the ground speed in either surface message is above 25 kt or unknown.
         */
        val surfacePairWindowMs: Long = 50_000,
        /**
         * Surface pairing window when either message's ground speed is above
         * [slowSurfaceMaxSpeedKt] or unknown (DO-260B A.1.7.8: 25 s).
         */
        val fastSurfacePairWindowMs: Long = 25_000,
        /** Highest surface ground speed for which [surfacePairWindowMs] applies. */
        val slowSurfaceMaxSpeedKt: Double = 25.0,
        /** A last position older than this is not used as a local decoding reference. */
        val localReferenceMaxAgeMs: Long = 30_000,
        /** Positions implying a faster ground speed than this are rejected. */
        val maxPlausibleSpeedKt: Double = 1_200.0,
        /**
         * Shortest interval assumed by the speed check. Reports with the same or a non-increasing
         * timestamp are judged as if this far apart (1 s at 1,200 kt is about 0.33 NM).
         */
        val minPlausibilityIntervalMs: Long = 1_000,
        /** Most aircraft kept at once; the least recently heard are dropped first. */
        val maxAircraft: Int = 1_000,
        /** Trail points kept per aircraft. */
        val trailLength: Int = 60,
        /**
         * Shortest time between two trail points. Aircraft send about two positions a second,
         * so without this [trailLength] points cover half a minute; 0 keeps every position.
         */
        val trailMinIntervalMs: Long = 0,
        /** Messages heard from an address before it counts as a real aircraft. */
        val minMessagesToConfirm: Int = 3,
        /** A step back of the passed-in time larger than this moves all stored times with it. */
        val clockStepToleranceMs: Long = 1_000,
    )

    private class Entry(var state: AircraftState) {
        var even: Pair<CprPosition, Long>? = null
        var odd: Pair<CprPosition, Long>? = null
        var evenSurface: Boolean = false
        var oddSurface: Boolean = false

        /** Ground speed carried by the stored surface message itself; null when unknown or airborne. */
        var evenSurfaceSpeedKt: Double? = null
        var oddSurfaceSpeedKt: Double? = null
    }

    private val entries = LinkedHashMap<Int, Entry>()

    /** The phone's own position, used only as a reference for surface positions. Never stored on aircraft. */
    var receiverPosition: GeoPoint? = null

    /** Number of aircraft currently tracked. */
    val size: Int get() = entries.size

    /** Aircraft heard but not yet confirmed (see [Config.minMessagesToConfirm]). */
    val unconfirmedCount: Int get() = entries.values.count { !it.state.confirmed }

    /** Latest time passed in, after correction for clock steps. */
    private var latestMs = Long.MIN_VALUE

    /**
     * Keeps time from running backwards. A small step back is ignored (no time passes); a larger
     * one is taken as a clock change and every stored time is moved back by the same amount.
     */
    private fun steady(nowMs: Long): Long {
        if (latestMs == Long.MIN_VALUE || nowMs >= latestMs) {
            latestMs = nowMs
            return nowMs
        }
        val back = latestMs - nowMs
        if (back <= config.clockStepToleranceMs) return latestMs
        for (entry in entries.values) {
            val st = entry.state
            entry.state = st.copy(
                firstSeenMs = st.firstSeenMs - back,
                lastSeenMs = st.lastSeenMs - back,
                positionAtMs = st.positionAtMs?.minus(back),
                trail = st.trail.map { it.copy(atMs = it.atMs - back) },
            )
            entry.even = entry.even?.let { it.first to it.second - back }
            entry.odd = entry.odd?.let { it.first to it.second - back }
        }
        latestMs = nowMs
        return nowMs
    }

    /**
     * Applies one decoded message received at [atMs]. [repaired] says the frame needed a one-bit
     * repair: such a frame updates an aircraft already heard but never starts a new one, since
     * the repaired bit may have been in the address.
     *
     * @return false when the message was not applied (a repaired frame from an unknown address).
     */
    fun update(message: AdsbMessage, atMs: Long, repaired: Boolean = false): Boolean {
        val nowMs = steady(atMs)
        if (repaired && message.icao !in entries) return false
        val entry = entries.getOrPut(message.icao) {
            evictIfFull()
            Entry(AircraftState(icao = message.icao, firstSeenMs = nowMs, lastSeenMs = nowMs))
        }
        val count = entry.state.messageCount + 1
        val base = entry.state.copy(
            lastSeenMs = nowMs,
            messageCount = count,
            confirmed = count >= config.minMessagesToConfirm,
        )
        entry.state = when (message) {
            is AdsbMessage.Identification -> base.copy(
                callsign = message.callsign.ifEmpty { base.callsign },
                category = message.category,
            )
            is AdsbMessage.AirbornePosition -> {
                val withAltitude = base.copy(
                    altitudeFt = message.altitudeFt ?: base.altitudeFt,
                    altitudeSource = if (message.altitudeFt != null) message.altitudeSource else base.altitudeSource,
                    onGround = false,
                )
                applyPosition(entry, withAltitude, message.cpr, surface = false, surfaceSpeedKt = null, nowMs)
            }
            is AdsbMessage.SurfacePosition -> {
                val onGround = base.copy(
                    onGround = true,
                    altitudeFt = null,
                    groundSpeedKt = message.groundSpeedKt ?: base.groundSpeedKt,
                    trackDeg = message.trackDeg ?: base.trackDeg,
                    verticalRateFpm = null,
                )
                applyPosition(entry, onGround, message.cpr, surface = true, surfaceSpeedKt = message.groundSpeedKt, nowMs)
            }
            is AdsbMessage.Velocity -> base.copy(
                groundSpeedKt = message.groundSpeedKt ?: base.groundSpeedKt,
                trackDeg = message.trackDeg ?: base.trackDeg,
                headingDeg = message.headingDeg ?: base.headingDeg,
                verticalRateFpm = message.verticalRateFpm,
                airspeedKt = message.airspeedKt ?: base.airspeedKt,
                airspeedType = if (message.airspeedKt != null) message.airspeedType else base.airspeedType,
            )
            is AdsbMessage.AircraftStatus -> base.copy(
                squawk = message.squawk,
                emergencyState = message.emergencyState,
            )
            is AdsbMessage.Other -> base
        }
        return true
    }

    private fun applyPosition(
        entry: Entry,
        state: AircraftState,
        cpr: CprPosition,
        surface: Boolean,
        surfaceSpeedKt: Double?,
        nowMs: Long,
    ): AircraftState {
        if (cpr.format == CprFormat.EVEN) {
            entry.even = cpr to nowMs
            entry.evenSurface = surface
            entry.evenSurfaceSpeedKt = surfaceSpeedKt
        } else {
            entry.odd = cpr to nowMs
            entry.oddSurface = surface
            entry.oddSurfaceSpeedKt = surfaceSpeedKt
        }
        val global = decodeGlobal(entry, cpr.format == CprFormat.ODD, surface, nowMs, state)
        val decoded = global ?: decodeLocal(state, cpr, surface, nowMs) ?: return state
        val previous = state.position
        val previousAt = state.positionAtMs
        if (previous != null && previousAt != null) {
            // Two reports with the same (or an out-of-order) timestamp are still checked: the
            // interval is floored, so only a jump the aircraft could make in that time passes.
            val elapsedMs = maxOf(nowMs - previousAt, config.minPlausibilityIntervalMs)
            val hours = elapsedMs / 3_600_000.0
            if (distanceNm(previous, decoded) / hours > config.maxPlausibleSpeedKt) {
                entry.even = null
                entry.odd = null
                // A global pair that disagrees with the last position means one of them is wrong:
                // trust neither, so the next clean pair starts again instead of being rejected forever.
                // The trail goes too: it ends at the position no longer trusted, and a new track
                // must not be drawn joined to it.
                return if (global != null) {
                    state.copy(position = null, positionAtMs = null, trail = emptyList())
                } else {
                    state
                }
            }
        }
        val lastTrailAt = state.trail.lastOrNull()?.atMs
        val addToTrail = lastTrailAt == null || nowMs - lastTrailAt >= config.trailMinIntervalMs
        return state.copy(
            position = decoded,
            positionAtMs = nowMs,
            trail = if (addToTrail) {
                (state.trail + TrackPoint(decoded, state.altitudeFt, nowMs)).takeLast(config.trailLength)
            } else state.trail,
        )
    }

    private fun decodeGlobal(entry: Entry, latestIsOdd: Boolean, surface: Boolean, nowMs: Long, state: AircraftState): GeoPoint? {
        val (even, evenAt) = entry.even ?: return null
        val (odd, oddAt) = entry.odd ?: return null
        if (entry.evenSurface != surface || entry.oddSurface != surface) return null
        val window = if (surface) surfacePairWindowMs(entry) else config.pairWindowMs
        if (kotlin.math.abs(evenAt - oddAt) > window || nowMs - minOf(evenAt, oddAt) > window) return null
        return if (surface) {
            val reference = freshPosition(state, nowMs) ?: receiverPosition ?: return null
            CprDecoder.globalSurface(even, odd, latestIsOdd, reference)
        } else {
            CprDecoder.globalAirborne(even, odd, latestIsOdd)
        }
    }

    /**
     * DO-260B A.1.7.8 / ICAO Doc 9871: 50 s, unless the ground speed in either surface message
     * is above 25 kt or unknown, in which case 25 s.
     */
    private fun surfacePairWindowMs(entry: Entry): Long {
        val slow = listOf(entry.evenSurfaceSpeedKt, entry.oddSurfaceSpeedKt)
            .all { it != null && it <= config.slowSurfaceMaxSpeedKt }
        return if (slow) config.surfacePairWindowMs else config.fastSurfacePairWindowMs
    }

    private fun decodeLocal(state: AircraftState, cpr: CprPosition, surface: Boolean, nowMs: Long): GeoPoint? {
        val reference = freshPosition(state, nowMs) ?: return null
        return CprDecoder.local(cpr, reference, surface)
    }

    private fun freshPosition(state: AircraftState, nowMs: Long): GeoPoint? {
        val at = state.positionAtMs ?: return null
        return state.position?.takeIf { nowMs - at <= config.localReferenceMaxAgeMs }
    }

    /** Drops aircraft not heard for [Config.expiryMs]. */
    fun expire(atMs: Long) {
        val nowMs = steady(atMs)
        entries.values.removeAll { nowMs - it.state.lastSeenMs > config.expiryMs }
    }

    private fun evictIfFull() {
        if (entries.size < config.maxAircraft) return
        val oldest = entries.values.minByOrNull { it.state.lastSeenMs } ?: return
        entries.remove(oldest.state.icao)
    }

    /**
     * Current state of the tracked aircraft, most recently heard first. Unconfirmed aircraft
     * (possible decoding errors) are included only when [includeUnconfirmed] is set.
     */
    fun snapshot(includeUnconfirmed: Boolean = false): List<AircraftState> = entries.values
        .map { it.state }
        .filter { includeUnconfirmed || it.confirmed }
        .sortedByDescending { it.lastSeenMs }

    /** State of one aircraft, or null. */
    operator fun get(icao: Int): AircraftState? = entries[icao]?.state

    /** Forgets everything (stop, wipe). */
    fun clear() {
        entries.clear()
        receiverPosition = null
        latestMs = Long.MIN_VALUE
    }

    companion object {
        private const val EARTH_RADIUS_NM = 3_440.065

        /** Great-circle distance in nautical miles (haversine). */
        fun distanceNm(a: GeoPoint, b: GeoPoint): Double {
            val dLat = Math.toRadians(b.lat - a.lat)
            val dLon = Math.toRadians(b.lon - a.lon)
            val h = sin(dLat / 2).pow(2) +
                cos(Math.toRadians(a.lat)) * cos(Math.toRadians(b.lat)) * sin(dLon / 2).pow(2)
            return 2 * EARTH_RADIUS_NM * asin(sqrt(h.coerceIn(0.0, 1.0)))
        }
    }
}
