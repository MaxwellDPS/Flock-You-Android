package com.flockyou.scanner.monitor

/**
 * Which cameras-by-address ask for networks without pause. Pure Kotlin, unit tested in
 * `ProbeRunsTest`.
 *
 * A camera on a pole runs on mains or solar power and looks for a network all the time; a phone
 * or laptop does so in bursts. After RFSentinel (GPL-3.0), `ProbeBehaviour.kt`, which credits
 * FlipDeFlock: probes heard in at least half of the time slots over at least two minutes, a run
 * ending after 45 s of silence. Slots are 10 s here, not 8 s, because that is how often a batch
 * arrives; half of them leaves room for the ones missed while the receiver hops channels.
 *
 * A supporting sign only. A phone left on its WiFi settings page does the same, so the caller
 * ([FlockStationDetector]) passes in nothing but stations that already have a camera prefix,
 * uses the answer only to raise, and never drops or lowers a station for lack of it (a camera
 * that is connected, or passed in a car within two minutes, has no run). Private (random)
 * addresses are left out: they change.
 *
 * The addresses of those stations are held here, in memory only, for as long as the run lasts:
 * at most [BREAK_MS] after the last probe. They are not logged, stored or handed out.
 */
internal class ProbeRuns {

    companion object {
        const val SLOT_MS = 10_000L
        const val BREAK_MS = 45_000L
        const val MIN_SPAN_MS = 120_000L
        const val MIN_COVERAGE = 0.5
        /** A flood of made-up addresses must not grow the table; real sites have a few cameras. */
        const val MAX_RUNS = 64
    }

    private class Run(val firstMs: Long) {
        var lastMs = firstMs
        var slots = 1
    }

    private val runs = HashMap<String, Run>()

    /** Feeds the matching stations of one batch; returns the addresses probing without pause now. */
    fun onWindow(stations: List<MonitorStation>, nowMs: Long): Set<String> {
        // Also after a clock change backwards: a run then starts again
        runs.values.removeAll { nowMs < it.lastMs || nowMs - it.lastMs > BREAK_MS }
        val steady = HashSet<String>()
        for (station in stations) {
            if (!station.wildcardProbe || station.randomized) continue
            val run = runs[station.mac]
            if (run == null) {
                if (runs.size < MAX_RUNS) runs[station.mac] = Run(nowMs)
                continue
            }
            // Two receivers can deliver the same slot: it counts once
            if (nowMs / SLOT_MS != run.lastMs / SLOT_MS) run.slots++
            run.lastMs = nowMs
            val slots = nowMs / SLOT_MS - run.firstMs / SLOT_MS + 1
            if (nowMs - run.firstMs >= MIN_SPAN_MS && run.slots >= slots * MIN_COVERAGE) steady.add(station.mac)
        }
        return steady
    }

    fun clear() = runs.clear()
}
