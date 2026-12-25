package com.flockyou.service

/**
 * Jammer evidence from individual networks, for [RfSignalAnalyzer]. Free of Android types so
 * it can be unit tested.
 *
 * Why not the average RSSI: a jammer raises the noise floor, so the weak networks vanish
 * first and the strong ones are what is left. The average RSSI of the survivors therefore
 * goes UP under jamming, and a check that wanted it to fall by 25 dB could never fire.
 *
 * What does distinguish jamming from walking or driving away: when the user moves out of
 * range a network fades before it is lost, so its last reading is weak. A jammer also knocks
 * out networks that were strong and steady right up to the scan in which they vanished.
 * [update] counts those "abruptly lost strong" networks.
 */
class StrongBssidTracker(
    /** A network at or above this RSSI at its last sighting counts as strong. */
    private val strongRssi: Int = DEFAULT_STRONG_RSSI,
    /** Consecutive scans a network must have been seen in to count as stable. */
    private val minStreak: Int = DEFAULT_MIN_STREAK,
    /**
     * Scans a lost network stays counted, so the evidence lasts through the consecutive
     * readings the jammer check needs; it is also how long an absent network is remembered.
     */
    private val memoryScans: Int = DEFAULT_MEMORY_SCANS,
    /** Hard cap on remembered networks. */
    private val maxTracked: Int = DEFAULT_MAX_TRACKED
) {
    data class Evidence(
        /** Strong, stable networks that vanished abruptly within the memory window. */
        val lostStrong: Int,
        /** Strong, stable networks still present in this scan. */
        val strongPresent: Int,
        /** Access points [lostStrong] belongs to: all network names of one device count once. */
        val lostStrongRadios: Int = lostStrong
    ) {
        val strongTotal: Int get() = lostStrong + strongPresent
    }

    private class Entry(var lastSeenScan: Long, var streak: Int, var lastRssi: Int)

    private val entries = HashMap<String, Entry>()
    private var scanIndex = 0L

    /** Record one scan (BSSID -> RSSI) and return the evidence for it. */
    fun update(scan: Map<String, Int>): Evidence {
        scanIndex++
        for ((bssid, rssi) in scan) {
            val e = entries[bssid]
            if (e == null) {
                entries[bssid] = Entry(scanIndex, 1, rssi)
            } else {
                e.streak = if (e.lastSeenScan == scanIndex - 1) e.streak + 1 else 1
                e.lastSeenScan = scanIndex
                e.lastRssi = rssi
            }
        }

        var lost = 0
        val lostRadios = HashSet<String>()
        var present = 0
        val iterator = entries.entries.iterator()
        while (iterator.hasNext()) {
            val (bssid, e) = iterator.next()
            val absentFor = scanIndex - e.lastSeenScan
            if (absentFor > memoryScans) {
                iterator.remove()
                continue
            }
            if (e.streak < minStreak || e.lastRssi < strongRssi) continue
            if (absentFor == 0L) present++ else {
                lost++
                lostRadios += hiddenRadioKey(bssid)
            }
        }

        if (entries.size > maxTracked) {
            entries.entries
                .sortedBy { it.value.lastSeenScan }
                .take(entries.size - maxTracked)
                .map { it.key }
                .forEach { entries.remove(it) }
        }
        return Evidence(lost, present, lostRadios.size)
    }

    fun clear() {
        entries.clear()
        scanIndex = 0L
    }

    companion object {
        const val DEFAULT_STRONG_RSSI = -70
        const val DEFAULT_MIN_STREAK = 3
        const val DEFAULT_MEMORY_SCANS = 8
        const val DEFAULT_MAX_TRACKED = 1000

        /** Minimum abruptly lost strong networks for the per-network jammer evidence. */
        const val MIN_LOST_STRONG = 2

        /**
         * True when the scan shows networks knocked out rather than faded: at least
         * [MIN_LOST_STRONG] strong, stable networks vanished abruptly, and they are at least a
         * third of the strong, stable set (a jammer may leave the very strongest standing).
         */
        fun indicatesJamming(evidence: Evidence): Boolean =
            evidence.lostStrong >= MIN_LOST_STRONG &&
                evidence.lostStrong * 3 >= evidence.strongTotal
    }
}

/**
 * Whether one WiFi scan looks like jamming, for [RfSignalAnalyzer]. Pure, for tests.
 */
object JammerRule {
    /** Networks must fall to this share of the baseline or less. */
    const val NETWORK_DROP_RATIO = RfSignalAnalyzer.JAMMER_NETWORK_DROP_RATIO

    /**
     * The network count fell to a third of the baseline or less, and something shows the
     * networks were knocked out rather than left behind:
     * - strong, stable networks vanished abruptly ([StrongBssidTracker.indicatesJamming]), or
     * - the survivors' average RSSI fell by [signalDropDb] (the user's slider), or
     * - nothing at all is left ([currentNetworks] == 0). An empty scan only gets here when
     *   WiFi scanning and location are on (RfSignalAnalyzer.scanDataAvailable), so it is a
     *   real scan that found nothing.
     *
     * Jamming removes the weak networks first, so the average RSSI of the survivors rises: it
     * cannot be the main test.
     *
     * The networks must also belong to several access points ([baselineRadios], and the strong
     * ones lost abruptly to two or more). One router announces four to eight addresses (2.4, 5
     * and 6 GHz, guest, IoT). Where only its own router is heard, its restart after an update
     * took every network away for some minutes, and that was a HIGH jamming report.
     * Detection-lowering change, justification: one access point going silent is a device
     * failing, not interference with the band. Still caught: a loss across [MIN_RADIOS] or more
     * access points. Remaining gaps: jamming where only one or two access points are ever
     * heard; and a power cut, which silences several at once and still reads as jamming.
     */
    fun looksLikeJamming(
        baselineNetworks: Int,
        baselineSignalDbm: Int,
        currentNetworks: Int,
        currentAverageSignalDbm: Int,
        evidence: StrongBssidTracker.Evidence,
        signalDropDb: Int,
        baselineRadios: Int = baselineNetworks
    ): Boolean {
        if (baselineNetworks < RfSignalAnalyzer.NORMAL_NETWORK_FLOOR) return false
        if (baselineRadios < MIN_RADIOS) return false
        if (currentNetworks > (baselineNetworks * NETWORK_DROP_RATIO).toInt()) return false
        return currentNetworks == 0 ||
            (StrongBssidTracker.indicatesJamming(evidence) &&
                evidence.lostStrongRadios >= StrongBssidTracker.MIN_LOST_STRONG) ||
            currentAverageSignalDbm < baselineSignalDbm - signalDropDb
    }

    /** Different access points a baseline needs: more than one household's router and repeater. */
    const val MIN_RADIOS = 3

    /** Speed (m/s) from which an abrupt loss of strong networks says nothing: 18 km/h, 50-150 m per scan. */
    const val ABRUPT_LOSS_MAX_SPEED_MPS = 5.0

    /** False when the phone moves at [ABRUPT_LOSS_MAX_SPEED_MPS] or faster; unknown speed keeps the evidence. */
    fun abruptLossMeaningful(speedMps: Double?): Boolean = speedMps == null || speedMps < ABRUPT_LOSS_MAX_SPEED_MPS

    /**
     * [evidence] with its abruptly-lost strong networks dropped when the phone moves too fast
     * for "lost abruptly" to mean anything.
     *
     * Detection-lowering change, justification: a strong access point fades before it is lost
     * only while the phone covers little ground between scans. From a car, scans 10-30 s apart
     * are 50-1000 m apart, and the strong networks of the place just left are gone in one scan.
     * On 2026-12-18 that raised a HIGH "Possible RF Jammer" while driving (28 -> 5 networks,
     * 2 of 3 strong networks "lost abruptly", survivors 31 dB STRONGER). Still caught while
     * moving: a jammer that removes every network (empty scan), or one that drags the
     * survivors' signal down by the slider's drop; at walking pace or standing still nothing
     * changed, and unknown speed keeps the evidence.
     */
    fun evidenceAtSpeed(evidence: StrongBssidTracker.Evidence, speedMps: Double?): StrongBssidTracker.Evidence =
        if (abruptLossMeaningful(speedMps)) evidence else evidence.copy(lostStrong = 0)
}

/**
 * One run of consecutive jamming-like readings and what it has reported so far. Pure, for tests.
 *
 * The run reports twice at most: [Step.SUSPECTED] when it reaches [suspectAfter] readings
 * and [Step.CONFIRMED] when it reaches [confirmAfter]. The count is never reset by a report,
 * only by a normal reading (or [reset]); resetting it at the first report is what made the
 * second step unreachable.
 */
class JammerEpisode(private val suspectAfter: Int, private val confirmAfter: Int) {
    enum class Step { NONE, SUSPECTED, CONFIRMED }

    /** Jamming-like readings in a row. */
    var consecutive: Int = 0
        private set
    private var reported = Step.NONE

    /** Record one reading; returns the step reached by this reading, [Step.NONE] when nothing new. */
    fun onReading(looksLikeJamming: Boolean): Step {
        if (!looksLikeJamming) {
            reset()
            return Step.NONE
        }
        consecutive++
        return when {
            consecutive >= confirmAfter && reported != Step.CONFIRMED -> Step.CONFIRMED.also { reported = it }
            consecutive >= suspectAfter && reported == Step.NONE -> Step.SUSPECTED.also { reported = it }
            else -> Step.NONE
        }
    }

    fun reset() {
        consecutive = 0
        reported = Step.NONE
    }
}

/**
 * How far the phone travelled while a jamming-like run built up, and what that does to the
 * report. Pure, for tests.
 *
 * The jammer check reads WiFi scans only. From a moving vehicle, networks that were strong
 * and steady are also lost within one scan: at 50 km/h the phone covers 140 m between two
 * scans ten seconds apart, more than the range of an access point. Seen on a Pixel 9 Pro XL
 * on 2026-12-18: "Possible RF Jammer, HIGH 85" from two reports 20 s apart on a road, with
 * no Flipper connected, while the phone moved about 500 m a minute.
 *
 * So when the phone moved [MOVED_METERS] or more since the run began, the report is one step
 * lower (suspected LOW, persisting MEDIUM) and says why. Nothing is dropped. With no position
 * known, or a phone that stayed put, the levels are as before.
 *
 * Positions alone missed the commonest walk of all: into a lift, a cellar or an underground car
 * park, where every network is lost and no new position arrives, so the old one read as "did not
 * move" and the report was HIGH. [RfPhoneMovement] adds the significant-motion sensor for that.
 * Still HIGH: every network lost around a phone that is not being carried away, including one
 * carried about the house while positions are current. Remaining gap: a jammer switched on
 * while the user walks with no position known is MEDIUM, a stored row without an alert; together
 * with jamming evidence of another receiver it is a HIGH linked pattern (BroadbandJammingRule).
 */
object JammerTravel {
    /** Beyond the outdoor range of one access point, so the first scan's networks are out of reach. */
    const val MOVED_METERS = 150.0

    /** Metres between two positions, null when either is unknown. */
    fun metres(startLat: Double?, startLon: Double?, lat: Double?, lon: Double?): Double? {
        if (startLat == null || startLon == null || lat == null || lon == null) return null
        return com.flockyou.detection.framework.DistinctPlaces.haversineMeters(startLat, startLon, lat, lon)
    }

    fun leftBehind(travelledMeters: Double?): Boolean = travelledMeters != null && travelledMeters >= MOVED_METERS
}
