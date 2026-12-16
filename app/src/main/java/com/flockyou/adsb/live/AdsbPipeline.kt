package com.flockyou.adsb.live

import com.flockyou.adsb.decode.AdsbMessage
import com.flockyou.adsb.decode.GeoPoint
import com.flockyou.adsb.track.AircraftState
import com.flockyou.adsb.track.AircraftTracker

/**
 * The tracker with its counters, and the snapshot the UI gets. Messages come in from one
 * source thread and snapshots are taken from another, so every entry point is synchronized.
 * Pure Kotlin: times are passed in ([steadyMs] from a clock that does not jump, wall-clock
 * time only to tell the UI when something was first heard).
 */
class AdsbPipeline(private val tracker: AircraftTracker = AircraftTracker()) {
    private var messages = 0L
    private val byKind = LinkedHashMap<String, Long>()
    private var lastMessageSteadyMs: Long? = null

    @Synchronized
    fun onMessage(message: AdsbMessage, repaired: Boolean, steadyMs: Long) {
        if (!tracker.update(message, steadyMs, repaired)) return
        messages++
        lastMessageSteadyMs = steadyMs
        val kind = kindOf(message)
        byKind[kind] = (byKind[kind] ?: 0L) + 1
    }

    /** The phone's position, used only to resolve surface positions; never stored on an aircraft. */
    @Synchronized
    fun setReceiverPosition(position: GeoPoint?) {
        tracker.receiverPosition = position
    }

    @Synchronized
    fun clear() {
        tracker.clear()
        messages = 0
        byKind.clear()
        lastMessageSteadyMs = null
    }

    /**
     * Snapshot for the UI. [maxAircraft] and [trailPoints] bound its size: aircraft are kept
     * in list order (those with a position first), and the counters still cover all of them.
     */
    @Synchronized
    fun snapshot(
        state: AdsbReceiverState,
        source: AdsbSourceKind?,
        steadyMs: Long,
        wallMs: Long,
        receivingSinceWallMs: Long?,
        errorText: String? = null,
        maxAircraft: Int = MAX_AIRCRAFT,
        trailPoints: Int = TRAIL_POINTS,
    ): AdsbLiveSnapshot {
        tracker.expire(steadyMs)
        val confirmed = tracker.snapshot()
        val live = AdsbLiveList.ordered(confirmed.map { toLive(it, steadyMs, wallMs, trailPoints) })
        return AdsbLiveSnapshot(
            state = state,
            source = source,
            errorText = errorText,
            aircraft = live.take(maxAircraft),
            heard = live.size,
            withPosition = live.count { it.hasPosition },
            heldBack = tracker.unconfirmedCount,
            messagesReceived = messages,
            messagesByKind = byKind.toMap(),
            lastMessageAgeS = lastMessageSteadyMs?.let { ((steadyMs - it) / 1000).coerceAtLeast(0) },
            receivingSinceWallMs = receivingSinceWallMs,
            atWallMs = wallMs,
        )
    }

    companion object {
        /** Most aircraft in one snapshot (docs/ADSB_RECEIVER.md: "capped, e.g. 300"). */
        const val MAX_AIRCRAFT = 300
        /** Trail points per aircraft sent to the UI; the tracker keeps up to 60. */
        const val TRAIL_POINTS = 20

        fun kindOf(message: AdsbMessage): String = when (message) {
            is AdsbMessage.Identification -> "identification"
            is AdsbMessage.AirbornePosition -> "airborne position"
            is AdsbMessage.SurfacePosition -> "surface position"
            is AdsbMessage.Velocity -> "velocity"
            is AdsbMessage.AircraftStatus -> "status"
            is AdsbMessage.Other -> "other"
        }

        fun toLive(state: AircraftState, steadyMs: Long, wallMs: Long, trailPoints: Int = TRAIL_POINTS): LiveAircraft {
            val position = state.position
            val positionAt = state.positionAtMs
            val hasPosition = position != null && positionAt != null
            return LiveAircraft(
                icaoHex = state.icaoHex,
                callsign = state.callsign?.trim()?.takeIf { it.isNotEmpty() },
                category = state.category,
                latitude = position?.takeIf { hasPosition }?.lat,
                longitude = position?.takeIf { hasPosition }?.lon,
                positionAgeS = positionAt?.takeIf { hasPosition }?.let { ((steadyMs - it) / 1000).coerceAtLeast(0) },
                onGround = if (hasPosition) state.onGround else null,
                altitudeFt = state.altitudeFt,
                altitudeSource = state.altitudeSource?.takeIf { state.altitudeFt != null }?.name,
                groundSpeedKt = state.groundSpeedKt,
                trackDeg = state.trackDeg,
                headingDeg = state.headingDeg,
                verticalRateFpm = state.verticalRateFpm,
                airspeedKt = state.airspeedKt,
                airspeedType = state.airspeedType?.name,
                squawk = state.squawk,
                emergencyState = state.emergencyState,
                firstSeenWallMs = wallMs - (steadyMs - state.firstSeenMs).coerceAtLeast(0),
                heardAgeS = ((steadyMs - state.lastSeenMs) / 1000).coerceAtLeast(0),
                messageCount = state.messageCount,
                trail = if (state.onGround) emptyList() else state.trail.takeLast(trailPoints).flatMap {
                    listOf(round5(it.position.lat), round5(it.position.lon))
                },
            )
        }

        /** About one metre; keeps the trail short in the IPC payload. */
        private fun round5(value: Double): Double = Math.round(value * 100_000.0) / 100_000.0
    }
}
