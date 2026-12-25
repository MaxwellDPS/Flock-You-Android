package com.flockyou.detection.handler

import com.flockyou.data.model.ThreatLevel
import com.flockyou.detection.framework.TrackerFollowingLedger

/**
 * Which tracker sightings get a detection row of their own, and two pattern lines that depend
 * on the sighting history. Pure; used by [createTrackerDetection].
 *
 * ## Passers-by: stored on their second sighting ([holdsSingleWeakSighting])
 * A 500 km drive (Pixel 9 Pro XL, 2026-12-20) stored 4,046 Apple Find My rows in one day. 75 %
 * were heard exactly once and 84 % were weaker than -85 dBm: the phones, AirPods and tags of
 * cars passing on the freeway, each under an address it gives up within 15 minutes. Such a row
 * says nothing about the user. The same rule as for proximity beacons ([BeaconSightingGate]:
 * held until it recurs), with the sighting memory being the [TrackerFollowingLedger] the
 * following analysis already keeps, so no second store of sightings is needed:
 *  - a tracker heard once, weakly (every sighting weaker than [BleTrackerSignal.WEAK_SIGHTING_RSSI]),
 *    below MEDIUM and not in a tag's separated state gets no row yet;
 *  - it gets one as soon as it is heard again [SECOND_SIGHTING_MS] or more after its first
 *    sighting, at once when it is heard at -85 dBm or stronger, at MEDIUM or above, or when a
 *    tag's own frame says it is away from its owner.
 *
 * What still catches a planted tracker: the ledger records every sighting, held or not, and the
 * following analysis reads only the ledger, so places, presence and the TRACKER_FOLLOWING
 * verdict are exactly what they were. A tracker that is with the user is heard every scan
 * (about every 30 s), so it is stored at its second sighting, before any of those can count;
 * a separated tag is stored at its first. Only a tracker heard once, faintly, is not stored.
 * Name-matched trackers are not held (they must never be quieter than the name match was).
 * With the trackers history off the ledger records nothing and every sighting is stored as before.
 *
 * ## Rotation hand-over ([TrackerFollowingLedger.RowIdentity.awaitingHandover])
 * A new address that may be the successor of a device that went silent just before is held
 * until the ledger has decided (at most [TrackerFollowingLedger.DEFAULT_CONFIRM_SILENCE_MS],
 * 90 s, after that silence began). Stored earlier it would become a row of its own, and every
 * later sighting, matched by address first, would stay in it: one row per rotation again. Not
 * held at HIGH or above. Every sighting is in the ledger meanwhile.
 */
internal object TrackerRows {

    /** A second sighting at least this long after the first stores the row (the scan interval). */
    const val SECOND_SIGHTING_MS = 30_000L

    /**
     * True when this sighting gets no row yet (see the class doc).
     *
     * @param sightings the device's sightings in the ledger, this one included; null when the
     *   ledger keeps no history (trackers history off): then nothing is held
     * @param separatedTag the tracker's own frame says it is a tag away from its owner
     */
    fun holdsSingleWeakSighting(
        sightings: List<TrackerFollowingLedger.Sighting>?,
        level: ThreatLevel,
        separatedTag: Boolean
    ): Boolean {
        if (sightings.isNullOrEmpty()) return false
        if (level.severity >= ThreatLevel.MEDIUM.severity) return false
        if (separatedTag) return false
        if (sightings.any { it.rssi >= BleTrackerSignal.WEAK_SIGHTING_RSSI }) return false
        val span = sightings.maxOf { it.timestamp } - sightings.minOf { it.timestamp }
        return span < SECOND_SIGHTING_MS
    }

    /** Hold a new address while the ledger may still link it to a device that just went silent. */
    fun holdsForHandover(identity: TrackerFollowingLedger.RowIdentity?, level: ThreatLevel): Boolean =
        identity?.awaitingHandover == true && level.severity < ThreatLevel.HIGH.severity

    // ---------------------------------------------------------------- unassessed trackers

    /**
     * Stored score of a tracker heard at one place for under 15 minutes, with no other evidence
     * (no possession, no strong signal, not separated). LOW.
     *
     * The level of such a sighting used to depend on a single threshold: weaker than -75 dBm
     * on average it counted as "passing by" and was capped at 30 (LOW), from -75 dBm up it kept
     * the base score of its make (55 / 60, MEDIUM) with no analysis line at all. One dB decided
     * between LOW and MEDIUM for the same nothing-known-yet sighting. Now both are LOW until
     * something is known.
     *
     * Detection-lowering, justification and what still catches a planted tracker: only the
     * first 15 minutes at one place with nothing against the tracker. A tag whose frame says it
     * is separated from its owner (what a planted tag says) keeps its full score; so does every
     * tracker with a signal stronger than -60 dBm, one that stays close while the phone moves,
     * one seen at a second place, and every tracker after 15 minutes of presence. The row is
     * stored and listed meanwhile, and the following analysis is unchanged.
     */
    const val UNASSESSED_SCORE = 40

    /** Minutes of presence after which a tracker is no longer "unassessed". */
    const val UNASSESSED_MAX_MINUTES = 15L

    fun isUnassessed(analysis: TrackerAnalysis): Boolean =
        analysis.suspicionScore == 0 && !analysis.isPassingBy && !analysis.isFollowingUser &&
            analysis.distinctLocationsCount < 2 && analysis.durationMinutes < UNASSESSED_MAX_MINUTES &&
            analysis.ownerState != TrackerOwnerState.SEPARATED

    /** Suffix of the "Present for" line of an [isUnassessed] tracker whose score was held at [UNASSESSED_SCORE]. */
    const val UNASSESSED_NOTE =
        " at one place with nothing else known yet - held at low until it stays 15 minutes or turns up at a second place"

    // ---------------------------------------------------------------- owner nearby

    /** Suffix of the "Owner state" line of a tag held at LOW by [holdsNearOwner]. */
    const val NEAR_OWNER_NOTE = " - this sighting is held at low unless the tag follows you"

    /**
     * True while a tag whose own frame says its owner's device is nearby is held at LOW, with no
     * alert (asked for by the user, 2026-12-24).
     *
     * A tag next to its owner is a flatmate's keys, a colleague's bag or somebody in the same
     * traffic: it stays for hours, is strong, and can be heard at two places, and none of that
     * shows it is with the user. So presence, signal and a second place do not raise it.
     *
     * What still catches a planted tracker:
     *  - the owner may be the person following. As soon as [TrackerFollowingRule] says the tag
     *    follows the user, it scores exactly as any other tracker;
     *  - a tag that is left behind changes its frame to "separated", and is then no longer
     *    held. The sightings made while the owner was near are in the ledger and count;
     *  - the row and every sighting are stored meanwhile; a stored level is never lowered.
     *
     * Only for a tag that states it ([nearOwner]): never for an unknown state, "lost its owner a
     * short time ago" (SmartTag, Chipolo) or an Apple device (class 0), whose short frame means
     * "online". Name-matched trackers are not held (see [createNamedTrackerDetection]).
     */
    fun holdsNearOwner(analysis: TrackerAnalysis, nearOwner: Boolean): Boolean =
        nearOwner && analysis.ownerState != TrackerOwnerState.SEPARATED && !analysis.isFollowingUser

    // ---------------------------------------------------------------- online Apple device

    /** Suffix of the "Present for" line of a device held at LOW by [holdsOnlineAppleDevice]. */
    const val ONLINE_APPLE_DEVICE_NOTE =
        " - an online Apple device near this spot - held at low until this phone moves or it turns up at a second place"

    /**
     * True while an Apple device (Find My class 0: iPhone, iPad, Mac, Watch) that says it is
     * online stays at LOW after its first 15 minutes (approved by the owner, 2026-12-25).
     *
     * What was wrongly raised: a neighbour's or flatmate's laptop near a phone lying on a table.
     * It was LOW for 15 minutes ([isUnassessed]) and then went back to the MEDIUM base of its
     * make, although staying in range of a phone that does not move says nothing about the user.
     *
     * All of this must hold: one known place, the motion sensor watched and quiet for the whole
     * presence, an average signal weaker than [possessionRssi], not following, and a short frame
     * ([online]; the caller leaves it false for a long frame or a separated state from a standard
     * frame). Anything else, an unknown motion state included, gives the usual rating.
     *
     * Why it is safe: a device hidden to track the user comes along when the user moves, and the
     * first motion or second place ends the hold with the whole presence counted. The row and
     * every sighting are stored meanwhile, and a stored level is never lowered.
     *
     * Remaining gap: an online iPhone hidden in the user's home or parked car is LOW while the
     * phone lies still and hears it weakly.
     */
    fun holdsOnlineAppleDevice(analysis: TrackerAnalysis, online: Boolean, possessionRssi: Int): Boolean =
        online && analysis.ownerState == TrackerOwnerState.NEAR_OWNER &&
            analysis.durationMinutes >= UNASSESSED_MAX_MINUTES &&
            analysis.distinctLocationsCount == 1 && !analysis.isFollowingUser &&
            analysis.phoneMotion == TrackerMotionEvidence.PhoneMotion.STATIONARY &&
            !analysis.isPossessionSignal && analysis.averageRssi < possessionRssi

    // ---------------------------------------------------------------- at home, then along

    /** A still stretch at least this long before the following counts as "sat with the phone". */
    const val STILL_STRETCH_MIN_MS = 2 * 60 * 60_000L

    /**
     * Longest stretch of [sightings] during which the phone did not move (each sighting's
     * lastMotionAt at or before the start of the stretch) and the device was not silent for more
     * than [maxGapMs]; null when there is none (also when the motion sensor is not known).
     *
     * @return (start, end) of the stretch
     */
    fun longestStillStretch(
        sightings: List<TrackerFollowingLedger.Sighting>,
        maxGapMs: Long = TrackerFollowingLedger.DEFAULT_PRESENCE_GAP_MS
    ): Pair<Long, Long>? {
        val sorted = sightings.sortedBy { it.timestamp }
        var best: Pair<Long, Long>? = null
        var start: TrackerFollowingLedger.Sighting? = null
        var last: TrackerFollowingLedger.Sighting? = null
        for (s in sorted) {
            val begin = start
            val prev = last
            val continues = begin != null && prev != null &&
                s.timestamp - prev.timestamp <= maxGapMs &&
                s.lastMotionAt != null && s.lastMotionAt <= begin.timestamp
            if (!continues) start = if (s.lastMotionAt != null) s else null
            last = s
            val from = start ?: continue
            if (best == null || s.timestamp - from.timestamp > best.second - best.first) {
                best = from.timestamp to s.timestamp
            }
        }
        return best?.takeIf { it.second > it.first }
    }

    /**
     * The "sat with the phone, then came along" line, or null.
     *
     * A device that was next to the phone for hours while the phone lay still and then turns up
     * at the places of a trip is most often the user's own (earbuds, a watch, a laptop, their
     * own tag). It is also exactly what a tracker hidden in the user's home, bag or car does, so
     * the line changes nothing: no level, no suppression. It only says what was seen and points
     * to "This is mine" for a device the user recognises.
     *
     * @param places the device's counted places; the stretch must end before the newest one
     */
    fun satWithPhoneThenTravelledLine(
        sightings: List<TrackerFollowingLedger.Sighting>,
        places: List<TrackerFollowingLedger.Sighting>
    ): String? {
        val stretch = longestStillStretch(sightings) ?: return null
        if (stretch.second - stretch.first < STILL_STRETCH_MIN_MS) return null
        val newestPlace = places.maxOfOrNull { it.timestamp } ?: return null
        if (stretch.second >= newestPlace) return null
        val hours = (stretch.second - stretch.first) / (60 * 60_000L)
        // No commas: stored pattern lists are split on them
        return "Sat next to this phone for $hours hours while the phone lay still and then travelled with it - " +
            "if it is your own device (earbuds or a watch or a laptop or your own tag) mark it as yours; " +
            "a tracker hidden in your home or bag looks the same - check before you do"
    }

    // ---------------------------------------------------------------- Apple device class 0

    /**
     * Pattern line for the Find My frame of an Apple device (class 0: iPhone, iPad, Mac,
     * Watch) instead of "Owner state: ...".
     *
     * For tags (AirTag, accessories, AirPods) the short frame means "near its owner" and the
     * long frame "separated". An Apple device is its own owner's device: a MacBook with Find My
     * on, lid closed in a car, sent the short frame while it had a network connection and the
     * long frame whenever it had none (power log, 2026-12-20; a key-rotation wake one second
     * before each new address the phone heard, 9 of 9). So for class 0 the frame says online /
     * offline, and "owner nearby" / "separated" was wrong. Wording only: the score and the
     * suspicion term of the long frame are unchanged, because a hidden old iPhone sends the
     * same frames as a laptop.
     */
    fun appleDeviceFrameLine(ownerState: TrackerOwnerState): String? = when (ownerState) {
        TrackerOwnerState.NEAR_OWNER ->
            "Find My frame: short - what an Apple device sends while it has a network connection"
        TrackerOwnerState.SEPARATED ->
            "Find My frame: long - what an Apple device sends while it has no network connection"
        TrackerOwnerState.UNKNOWN -> null
    }
}
