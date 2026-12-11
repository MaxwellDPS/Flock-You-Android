package com.flockyou.detection.remoteid

/** What the live drone banner says. */
data class LiveDroneBannerText(
    /** "Drone nearby" / "3 drones nearby". */
    val title: String,
    /** The most pressing drone in one line; empty when nothing is known beyond its presence. */
    val detail: String,
    /** A drone is flying a pattern around or towards the user. */
    val alerting: Boolean,
    /** Drones being received right now. */
    val count: Int,
    /** Whole banner in one sentence, for screen readers. */
    val spoken: String
)

/** Text of the live drone banner from the live drone list. Pure; unit tested. */
object LiveDroneBanners {

    /** Drones that are being received now: the stale ones (not heard for a while) do not count. */
    fun receiving(drones: List<LiveDrone>): List<LiveDrone> = drones.filter { !it.stale }

    /**
     * Banner for [drones] (as ordered by [LiveDrones.from]: most pressing first), or null when
     * none is being received.
     */
    fun textFor(drones: List<LiveDrone>): LiveDroneBannerText? {
        val active = receiving(drones)
        val first = active.firstOrNull() ?: return null
        val alerting = active.any { it.flightPattern != null }
        val title = if (active.size == 1) "Drone nearby" else "${active.size} drones nearby"
        val detail = listOfNotNull(
            first.shortTitle.takeIf { first.uasId != null },
            first.flightSummary?.takeIf { first.flightPattern != null },
            first.distanceM?.let { "${RemoteIdSnapshot.formatDistance(it)} away" }
                .takeIf { first.flightPattern == null },
            first.heightM?.let { "${it.toInt()} m up" },
            "position not received".takeIf { !first.hasPosition }
        ).joinToString(" · ")
        val spoken = listOf(
            title,
            if (alerting) "flight pattern alert" else "",
            if (active.size == 1) first.accessibilityText else "Nearest: ${first.accessibilityText}"
        ).filter { it.isNotEmpty() }.joinToString(". ")
        return LiveDroneBannerText(title, detail, alerting, active.size, spoken)
    }

    /**
     * True when the banner should be shown: a drone is being received that the user has not
     * dismissed the banner for.
     */
    fun shouldShow(drones: List<LiveDrone>, dismissedIds: Collection<String>): Boolean =
        receiving(drones).any { it.detectionId !in dismissedIds }
}
