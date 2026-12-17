package com.flockyou.detection.remoteid

import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Checks of a Remote ID broadcast against itself and against this phone's clock. Remote ID
 * is unauthenticated: anyone with a small radio can send it, and a recording of a real
 * drone can be sent again later. These checks catch the careless cases of that. They also
 * fire for innocent reasons (each note says which), so they are shown as notes and change
 * no threat level or score.
 *
 * Pure: everything comes from the stored snapshot.
 */
object RemoteIdConsistency {

    /**
     * The drone's clock may differ from the phone's by this much before it is noted. The
     * broadcast states its own timestamp accuracy as at most 1.5 s and the timestamp is taken
     * at the position fix, so tens of seconds are neither latency nor rounding.
     */
    const val MAX_CLOCK_OFFSET_S = 30

    /** The System message carries a full date: more than this off is a wrong clock, not a delay. */
    const val MAX_DATE_OFFSET_S = 3600L

    /**
     * Speed between two consecutive track points above which the position "jumped". 150 m/s
     * is 540 km/h, beyond the aircraft that carry broadcast Remote ID.
     */
    const val MAX_PLAUSIBLE_SPEED_MPS = 150.0
    private const val MIN_JUMP_INTERVAL_MS = 500L
    private const val MAX_JUMP_INTERVAL_MS = 60_000L

    fun notes(s: RemoteIdSnapshot): List<String> = buildList {
        clockOffsetSeconds(s)?.let { offset ->
            if (abs(offset) > MAX_CLOCK_OFFSET_S) {
                add(
                    "The drone's clock is ${formatOffset(abs(offset).toLong())} ${if (offset > 0) "ahead of" else "behind"} " +
                        "this phone's (within the hour). A drone without satellite time shows this; so does a replayed recording."
                )
            }
        }
        val systemTime = s.systemTimestampEpochSeconds
        if (systemTime != null && s.updatedAt > 0) {
            val offset = systemTime - s.updatedAt / 1000L
            if (abs(offset) > MAX_DATE_OFFSET_S) {
                add(
                    "The drone's date and time are ${formatOffset(abs(offset))} ${if (offset > 0) "ahead of" else "behind"} " +
                        "this phone's. A drone that never set its clock shows this; so does a replayed recording."
                )
            }
        }
        largestJump(s.trackPoints())?.let { (meters, seconds) ->
            add(
                "The reported position moved ${RemoteIdSnapshot.formatDistance(meters)} in " +
                    "${"%.0f".format(Locale.US, seconds)} s, faster than an aircraft of this kind flies. " +
                    "A position fix going wrong shows this; so do two transmitters using one ID, or invented positions."
            )
        }
        if (s.idTypeEnum == RemoteIdIdType.SERIAL_NUMBER && s.uasId != null && RemoteIdSerialNumber.parse(s.uasId) == null) {
            add(
                "The serial number is not laid out as the standard requires (manufacturer code, length, serial). " +
                    "Home-built and test transmitters often show this."
            )
        }
    }

    /**
     * Drone clock minus phone clock at the latest position, in seconds within the hour
     * (-1800..1800); null when either is unknown. The drone sends only the time since the
     * last full UTC hour, so a difference of whole hours is invisible here.
     */
    fun clockOffsetSeconds(s: RemoteIdSnapshot): Int? {
        val droneTenths = s.droneTimestampTenths ?: return null
        val receivedAt = s.positionUpdatedAt ?: return null
        if (droneTenths !in 0..36000 || receivedAt <= 0) return null
        val phoneTenths = ((receivedAt % 3_600_000L) / 100L).toInt()
        val diff = ((droneTenths - phoneTenths + 18000) % 36000 + 36000) % 36000 - 18000
        return (diff / 10.0).roundToInt()
    }

    /** The fastest step between consecutive track points when it is over the limit: (metres, seconds). */
    private fun largestJump(points: List<RemoteIdTrackPoint>): Pair<Double, Double>? {
        var worst: Pair<Double, Double>? = null
        var worstSpeed = MAX_PLAUSIBLE_SPEED_MPS
        for (i in 1 until points.size) {
            val a = points[i - 1]
            val b = points[i]
            val dtMs = b.timeMs - a.timeMs
            if (dtMs < MIN_JUMP_INTERVAL_MS || dtMs > MAX_JUMP_INTERVAL_MS) continue
            val meters = RemoteIdSnapshot.distanceMeters(a.latitude, a.longitude, b.latitude, b.longitude)
            val speed = meters / (dtMs / 1000.0)
            if (speed > worstSpeed) {
                worstSpeed = speed
                worst = meters to dtMs / 1000.0
            }
        }
        return worst
    }

    private fun formatOffset(seconds: Long): String = when {
        seconds >= 2 * 86_400L -> "${seconds / 86_400L} days"
        seconds >= 2 * 3600L -> "${seconds / 3600L} hours"
        seconds >= 120L -> "${seconds / 60L} minutes"
        else -> "$seconds seconds"
    }
}
