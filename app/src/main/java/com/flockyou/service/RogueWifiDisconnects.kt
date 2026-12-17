package com.flockyou.service

import com.flockyou.service.RogueWifiMonitor.AnomalyConfidence

/**
 * Rating of repeated drops of the phone's own WiFi link ([RogueWifiMonitor.WifiAnomalyType.FORCED_DISCONNECTS]).
 *
 * A deauthentication attack sends forged management frames that make clients drop their
 * access point, usually to move them to a rogue one. A phone that is not in monitor mode
 * never sees those frames. All it sees is its own link going CONNECTED -> DISCONNECTED, and
 * that also happens at the edge of coverage, when the router restarts or steers the client
 * to another band, and when the user switches WiFi off. So this is reported as "repeated
 * disconnects", rated by what else is known:
 *
 * - **Signal when the link dropped.** At [GOOD_SIGNAL_DBM] or better the access point was
 *   well in range: distance does not explain the drop. Weak or unknown signal does not rule
 *   an attack out, it only explains the drops another way.
 * - **Count in [WINDOW_MS].** A band steer or a roam is one drop, a router restart one or
 *   two. Three or more in a minute is not normal operation.
 * - **An evil twin of the same network name** seen in the last minutes: dropping clients is
 *   how they are moved to the twin, so the two together are rated HIGH.
 *
 * Frames counted by a monitor-mode receiver are reported separately as DEAUTH_ATTACK
 * (WifiMonitorSubsystem.kt); this rule never claims to have seen a frame.
 */
internal object WifiDisconnectRules {

    const val WINDOW_MS = 60_000L

    /** Fewest drops in the window that are reported at all. */
    const val MIN_DISCONNECTS = 3

    /** This many drops in the window are MEDIUM whatever the signal was (the earlier rule). */
    const val STORM_DISCONNECTS = 5

    /** Link RSSI at or above which coverage does not explain a drop. */
    const val GOOD_SIGNAL_DBM = -75

    /** One CONNECTED -> DISCONNECTED edge and the network it was on. */
    data class Disconnect(
        val timestamp: Long,
        /** RSSI of the link shortly before it dropped; null when it was never read. */
        val rssi: Int?,
        val bssid: String?,
        val ssid: String?
    )

    data class Verdict(
        val confidence: AnomalyConfidence,
        val threatScore: Int,
        val count: Int,
        /** Drops with a measured signal of [GOOD_SIGNAL_DBM] or better. */
        val atGoodSignal: Int,
        val evilTwinSeen: Boolean,
        val factors: List<String>
    )

    /**
     * @param disconnects drops, any order; only those within [WINDOW_MS] before [now] count
     * @param evilTwinSeen an evil twin of the connected network's name was reported recently
     * @return null below [MIN_DISCONNECTS]
     */
    fun verdict(disconnects: List<Disconnect>, now: Long, evilTwinSeen: Boolean): Verdict? {
        val recent = disconnects.filter { now - it.timestamp in 0..WINDOW_MS }
        if (recent.size < MIN_DISCONNECTS) return null
        val good = recent.count { d -> d.rssi != null && WifiRssi.isMeasured(d.rssi) && d.rssi >= GOOD_SIGNAL_DBM }
        val goodEnough = good >= MIN_DISCONNECTS

        val confidence = when {
            goodEnough && evilTwinSeen -> AnomalyConfidence.HIGH
            goodEnough || recent.size >= STORM_DISCONNECTS -> AnomalyConfidence.MEDIUM
            else -> AnomalyConfidence.LOW
        }
        val factors = mutableListOf("${recent.size} disconnects in ${WINDOW_MS / 1000} seconds")
        if (good > 0) {
            factors += "$good of them while the access point was received at $GOOD_SIGNAL_DBM dBm or better"
        } else {
            factors += "Signal was weak or not read when the link dropped: coverage can explain the drops"
        }
        if (evilTwinSeen) factors += "An evil twin of this network name was reported in the last minutes"
        factors += "Inferred from the phone's link state; no deauthentication frame was observed"

        return Verdict(
            confidence = confidence,
            threatScore = when (confidence) {
                AnomalyConfidence.CRITICAL, AnomalyConfidence.HIGH -> 75
                AnomalyConfidence.MEDIUM -> 55
                AnomalyConfidence.LOW -> 35
            },
            count = recent.size,
            atGoodSignal = good,
            evilTwinSeen = evilTwinSeen,
            factors = factors
        )
    }

    fun description(verdict: Verdict): String = when {
        verdict.evilTwinSeen && verdict.atGoodSignal >= MIN_DISCONNECTS ->
            "WiFi keeps disconnecting at good signal while a copy of this network is nearby"
        verdict.atGoodSignal >= MIN_DISCONNECTS -> "WiFi keeps disconnecting although the signal is good"
        else -> "WiFi disconnected repeatedly"
    }

    fun technicalDetails(verdict: Verdict): String = buildString {
        append("${verdict.count} WiFi disconnects in the last minute")
        if (verdict.atGoodSignal > 0) append(", ${verdict.atGoodSignal} of them at good signal")
        append(". Repeated drops are what a deauthentication attack looks like from the phone, ")
        append("and they are used to move devices onto a rogue access point. ")
        append("They also happen at the edge of coverage and when a router restarts. ")
        append("The phone cannot see deauthentication frames, so this is an inference from its own link.")
    }
}
