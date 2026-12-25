package com.flockyou.service

import com.flockyou.data.model.ThreatLevel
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
 * - **An evil twin of the same network name** seen in the last minutes, itself rated MEDIUM or
 *   higher ([corroborates]): dropping clients is how they are moved to the twin, so the two
 *   together are rated HIGH.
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

    /**
     * Whether an earlier report may back a finding about the phone's own link (drops, a forced
     * reconnection, a change on the joined network). An evil twin counts from MEDIUM up; every
     * other type counts at any level, deauthentication frames that were seen included.
     *
     * Detection-lowering change, justification: a LOW evil twin is what a router with another
     * vendor's extender looks like (all access points first heard together, nothing else wrong).
     * At such a home three ordinary drops of the link became a HIGH alert, because a finding too
     * weak to alert by itself was taken as proof for the next one. The drops are still reported
     * at the level they have on their own (MEDIUM at good signal). Remaining gap: a real twin
     * that is still rated LOW while it drops the phone gives MEDIUM, not HIGH, until the twin
     * is rated MEDIUM (arrival order, weaker security, copied address).
     */
    fun corroborates(report: RogueWifiMonitor.WifiAnomaly): Boolean =
        report.type != RogueWifiMonitor.WifiAnomalyType.EVIL_TWIN ||
            report.severity.severity >= ThreatLevel.MEDIUM.severity

    data class Verdict(
        val confidence: AnomalyConfidence,
        val threatScore: Int,
        val count: Int,
        /** Drops with a measured signal of [GOOD_SIGNAL_DBM] or better. */
        val atGoodSignal: Int,
        val evilTwinSeen: Boolean,
        val factors: List<String>,
        /** A raw-frame receiver counted deauthentication frames for this network meanwhile. */
        val deauthFramesSeen: Boolean = false
    )

    /**
     * @param disconnects drops, any order; only those within [WINDOW_MS] before [now] count
     * @param evilTwinSeen an evil twin of the connected network's name was reported recently ([corroborates])
     * @param deauthFramesSeen a deauthentication flood against this network was reported by a
     *   raw-frame receiver (USB sniffer board next to the phone's own WiFi) in the last minutes.
     *   Frames in the air plus this phone's own link dropping is the attack reaching this phone.
     * @return null below [MIN_DISCONNECTS]
     */
    fun verdict(
        disconnects: List<Disconnect>, now: Long, evilTwinSeen: Boolean, deauthFramesSeen: Boolean = false
    ): Verdict? {
        val recent = disconnects.filter { now - it.timestamp in 0..WINDOW_MS }
        if (recent.size < MIN_DISCONNECTS) return null
        val good = recent.count { d -> d.rssi != null && WifiRssi.isMeasured(d.rssi) && d.rssi >= GOOD_SIGNAL_DBM }
        val goodEnough = good >= MIN_DISCONNECTS

        val confidence = when {
            deauthFramesSeen -> AnomalyConfidence.HIGH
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
        factors += if (deauthFramesSeen) {
            "A raw-frame receiver counted deauthentication frames for this network in the same minutes"
        } else {
            "Inferred from the phone's link state; no deauthentication frame was observed"
        }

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
            factors = factors,
            deauthFramesSeen = deauthFramesSeen
        )
    }

    fun description(verdict: Verdict): String = when {
        verdict.deauthFramesSeen -> "WiFi keeps disconnecting while deauthentication frames for this network are in the air"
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
        if (verdict.deauthFramesSeen) {
            append("A raw-frame receiver attached to the phone counted deauthentication frames for this network in the same minutes.")
        } else {
            append("The phone cannot see deauthentication frames, so this is an inference from its own link.")
        }
    }
}

/**
 * Rating of one drop of the phone's WiFi link followed by a reconnection to the same network
 * name ([RogueWifiMonitor.WifiAnomalyType.FORCED_RECONNECT]).
 *
 * This is the whole evil-twin attack as the victim's phone experiences it: the link to the
 * real access point is broken (forged deauthentication), and the phone, looking for its
 * network again, joins the attacker's access point because it is stronger or the only one
 * answering. No monitor mode is needed to see it; the phone's own link state says which
 * access point it was on before and after. It is the strongest evil-twin evidence an
 * unprivileged phone has, and still an inference: every multi-access-point network moves
 * clients around, some by kicking them.
 *
 * Reported only when the access point after the drop is a different device (not another
 * radio of the same router) or the security after the drop is weaker. Then rated by points:
 *
 * | Evidence                                                                  | Points |
 * |---------------------------------------------------------------------------|--------|
 * | Same name is now open or WEP                                              | 50     |
 * | Same name with weaker (still encrypted) security                          | 20     |
 * | New access point is new here: not heard before the last [NEW_AP_AGE_MS] while the old one has been known longer, and never joined before | 25 |
 * | New access point's vendor prefix differs                                  | 10     |
 * | New access point's hardware profile differs (information elements)        | 10     |
 * | The link dropped at [WifiDisconnectRules.GOOD_SIGNAL_DBM] or better       | 15     |
 * | Evil twin of this name reported in the last minutes                       | 25     |
 * | Deauthentication frames for this network counted by a raw-frame receiver  | 30     |
 * | Three or more drops in the last minute                                    | 10     |
 *
 * [LOW_POINTS] and above is LOW, [MEDIUM_POINTS] MEDIUM, [HIGH_POINTS] HIGH, [CRITICAL_POINTS]
 * CRITICAL. CRITICAL also needs evidence that does not come from the phone's own link (an
 * evil-twin report or captured frames). A move to an access point that has been part of the
 * network all along, with the same security and nothing else, scores 0 to 15 and is not
 * reported: that is roaming.
 */
internal object WifiReconnectRules {

    /** A reconnection this soon after the drop belongs to it. */
    const val WINDOW_MS = 2 * 60_000L

    /** Same meaning as the evil-twin rule's "appeared later" age. */
    const val NEW_AP_AGE_MS = RogueWifiMonitor.EVIL_TWIN_NEW_AP_AGE_MS

    const val LOW_POINTS = 20
    const val MEDIUM_POINTS = 40
    const val HIGH_POINTS = 65
    const val CRITICAL_POINTS = 90

    /** The link as it was when it dropped. */
    data class Drop(
        val timestamp: Long,
        val rssi: Int?,
        val bssid: String?,
        val ssid: String?,
        val security: WifiSecurity = WifiSecurity.UNKNOWN
    )

    /** The link after the phone reconnected. */
    data class Reconnect(
        val timestamp: Long,
        val bssid: String,
        val ssid: String,
        val security: WifiSecurity = WifiSecurity.UNKNOWN,
        val rssi: Int? = null
    )

    /** What else is known; collected by [RogueWifiMonitor]. */
    data class Evidence(
        /** Old and new address fit one radio's virtual-BSSID scheme ([BssidSiblings]). */
        val sameRadio: Boolean = false,
        /** How long before the drop the old access point was first heard in a scan; null = never. */
        val oldApKnownForMs: Long? = null,
        /** The same for the new access point. */
        val newApKnownForMs: Long? = null,
        /** The phone has been connected to the new access point before this drop. */
        val newApJoinedBefore: Boolean = false,
        val evilTwinSeen: Boolean = false,
        val deauthFramesSeen: Boolean = false,
        /** Drops of the link within [WifiDisconnectRules.WINDOW_MS], this one included. */
        val dropsInWindow: Int = 1,
        /** Differences between the two access points' information elements (same band only). */
        val hardwareDifferences: List<String> = emptyList()
    )

    data class Verdict(
        val confidence: AnomalyConfidence,
        val threatScore: Int,
        val points: Int,
        val changedAccessPoint: Boolean,
        val weakerSecurity: Boolean,
        val nowInsecure: Boolean,
        val newApRecent: Boolean,
        val factors: List<String>
    )

    /** Null when the reconnection is not to the same name in time, or is ordinary roaming. */
    fun verdict(drop: Drop, reconnect: Reconnect, evidence: Evidence): Verdict? {
        if (drop.ssid == null || drop.ssid != reconnect.ssid) return null
        if (reconnect.timestamp - drop.timestamp !in 0..WINDOW_MS) return null

        val changed = drop.bssid != null && !drop.bssid.equals(reconnect.bssid, ignoreCase = true) &&
            !evidence.sameRadio
        val before = drop.security
        val after = reconnect.security
        val weaker = before != WifiSecurity.UNKNOWN && after != WifiSecurity.UNKNOWN && after.rank < before.rank
        val insecure = weaker && after.isInsecure
        if (!changed && !weaker) return null

        // "New here" can only be said when the monitor has watched this place long enough to
        // have heard the new access point, i.e. it has known the old one for that long
        val watchedLongEnough = evidence.oldApKnownForMs != null && evidence.oldApKnownForMs >= NEW_AP_AGE_MS
        val newApRecent = changed && !evidence.newApJoinedBefore && watchedLongEnough &&
            (evidence.newApKnownForMs == null || evidence.newApKnownForMs < NEW_AP_AGE_MS)
        val oldVendor = JoinedNetworkAddresses.vendorPrefix(drop.bssid)
        val newVendor = JoinedNetworkAddresses.vendorPrefix(reconnect.bssid)
        val otherVendor = changed && oldVendor != null && newVendor != null && oldVendor != newVendor
        val otherHardware = changed && evidence.hardwareDifferences.isNotEmpty()
        val goodSignal = drop.rssi != null && WifiRssi.isMeasured(drop.rssi) &&
            drop.rssi >= WifiDisconnectRules.GOOD_SIGNAL_DBM
        val storm = evidence.dropsInWindow >= WifiDisconnectRules.MIN_DISCONNECTS

        var points = 0
        val factors = mutableListOf<String>()
        val seconds = (reconnect.timestamp - drop.timestamp) / 1000
        if (changed) {
            factors += "Link dropped and the phone rejoined the same network name on another access point " +
                "$seconds s later (${drop.bssid} -> ${reconnect.bssid})"
        } else {
            factors += "Link dropped and the phone rejoined the same network name $seconds s later"
        }
        if (insecure) {
            points += 50
            factors += "Security after the reconnection: ${after.label} (was ${before.label})"
        } else if (weaker) {
            points += 20
            factors += "Weaker security after the reconnection: ${after.label} (was ${before.label})"
        }
        if (newApRecent) {
            points += 25
            factors += if (evidence.newApKnownForMs == null) {
                "The new access point was never heard in a scan before"
            } else {
                "The new access point first appeared ${evidence.newApKnownForMs / 60_000} min before the drop"
            }
        }
        if (otherVendor) {
            points += 10
            factors += "The new access point has another vendor prefix"
        }
        if (otherHardware) {
            points += 10
            factors += "Hardware profile differs: ${evidence.hardwareDifferences.first()}"
        }
        if (goodSignal) {
            points += 15
            factors += "The link dropped at ${drop.rssi} dBm: coverage does not explain it"
        }
        if (evidence.evilTwinSeen) {
            points += 25
            factors += "An evil twin of this network name was reported in the last minutes"
        }
        if (evidence.deauthFramesSeen) {
            points += 30
            factors += "A raw-frame receiver counted deauthentication frames for this network in the same minutes"
        }
        if (storm) {
            points += 10
            factors += "${evidence.dropsInWindow} drops of the link within a minute"
        }
        if (changed && evidence.newApJoinedBefore) factors += "The phone has been connected to the new access point before"
        if (!evidence.deauthFramesSeen) {
            factors += "Inferred from the phone's link state; no deauthentication frame was observed"
        }

        val independent = evidence.evilTwinSeen || evidence.deauthFramesSeen
        val confidence = when {
            points >= CRITICAL_POINTS && independent -> AnomalyConfidence.CRITICAL
            points >= HIGH_POINTS -> AnomalyConfidence.HIGH
            points >= MEDIUM_POINTS -> AnomalyConfidence.MEDIUM
            points >= LOW_POINTS -> AnomalyConfidence.LOW
            else -> return null
        }
        return Verdict(
            confidence = confidence,
            threatScore = when (confidence) {
                AnomalyConfidence.CRITICAL -> 92
                AnomalyConfidence.HIGH -> 78
                AnomalyConfidence.MEDIUM -> 58
                AnomalyConfidence.LOW -> 35
            },
            points = points,
            changedAccessPoint = changed,
            weakerSecurity = weaker,
            nowInsecure = insecure,
            newApRecent = newApRecent,
            factors = factors
        )
    }

    fun description(verdict: Verdict): String = when {
        verdict.nowInsecure && verdict.changedAccessPoint ->
            "WiFi dropped and reconnected to an unprotected access point with the same name"
        verdict.nowInsecure -> "WiFi dropped and reconnected to the same name without protection"
        verdict.changedAccessPoint && verdict.newApRecent ->
            "WiFi dropped and reconnected to an access point that is new for this network"
        verdict.changedAccessPoint && verdict.weakerSecurity ->
            "WiFi dropped and reconnected to another access point with weaker security"
        verdict.changedAccessPoint -> "WiFi dropped and reconnected to a different access point of the same name"
        else -> "WiFi dropped and reconnected with weaker security"
    }

    fun technicalDetails(verdict: Verdict): String = buildString {
        append("Breaking a phone's link and letting it rejoin a copy of its network is how an evil twin ")
        append("takes over a connection. The phone saw its link drop and then came back on the same ")
        append("network name")
        append(
            when {
                verdict.changedAccessPoint && verdict.weakerSecurity -> " through a different access point with weaker security. "
                verdict.changedAccessPoint -> " through a different access point. "
                else -> " with weaker security. "
            }
        )
        append("Networks with several access points also move devices between them, and a router that ")
        append("restarts can come back differently, so the rating follows what else was seen ")
        append("(${verdict.points} points). ")
        append("If this was not expected, forget the network and rejoin it where you trust it, and treat ")
        append("what was sent since the reconnection as readable by others unless it was encrypted by the app or a VPN.")
    }
}

/**
 * The phone's link came back after [drop]. Collect what [WifiReconnectRules] needs and report.
 * Called from the connection receiver, at most once per drop.
 */
internal fun RogueWifiMonitor.checkForcedReconnect(
    drop: WifiReconnectRules.Drop,
    reconnect: WifiReconnectRules.Reconnect
) {
    val oldBssid = drop.bssid?.uppercase()
    val newBssid = reconnect.bssid.uppercase()
    val oldHistory = oldBssid?.let { networkHistory[it] }
    val newHistory = networkHistory[newBssid]
    val sameBand = oldHistory != null && newHistory != null &&
        getFrequencyBand(oldHistory.frequency) == getFrequencyBand(newHistory.frequency)
    val hardware = if (sameBand && oldBssid != null) {
        WifiIeTwinRules.compare(ieProfiles[oldBssid], ieProfiles[newBssid]).differences
    } else {
        emptyList()
    }
    val evidence = WifiReconnectRules.Evidence(
        sameRadio = oldBssid != null && BssidSiblings.looksLikeSameRadio(oldBssid, newBssid),
        oldApKnownForMs = oldHistory?.let { drop.timestamp - it.firstSeen },
        newApKnownForMs = newHistory?.let { (drop.timestamp - it.firstSeen).coerceAtLeast(0L) },
        newApJoinedBefore = hasJoinedBefore(newBssid, drop.timestamp),
        evilTwinSeen = anomalySeen(
            RogueWifiMonitor.WifiAnomalyType.EVIL_TWIN, reconnect.ssid, null, reconnect.timestamp,
            RogueWifiMonitor.DISCONNECT_TWIN_WINDOW_MS
        ),
        deauthFramesSeen = anomalySeen(
            RogueWifiMonitor.WifiAnomalyType.DEAUTH_ATTACK, reconnect.ssid, oldBssid, reconnect.timestamp,
            RogueWifiMonitor.DISCONNECT_TWIN_WINDOW_MS
        ),
        dropsInWindow = recentDropCount(reconnect.timestamp),
        hardwareDifferences = hardware
    )
    val verdict = WifiReconnectRules.verdict(drop, reconnect, evidence) ?: return
    reportAnomaly(
        type = RogueWifiMonitor.WifiAnomalyType.FORCED_RECONNECT,
        description = WifiReconnectRules.description(verdict),
        technicalDetails = WifiReconnectRules.technicalDetails(verdict),
        ssid = reconnect.ssid,
        // The access point the phone is on now: the one to look at
        bssid = newBssid,
        rssi = reconnect.rssi,
        confidence = verdict.confidence,
        contributingFactors = verdict.factors,
        relatedNetworks = listOfNotNull(oldBssid, newBssid),
        // Per access point and level: more evidence is reported at once at the higher level
        cooldownKey = "$newBssid|${verdict.confidence.name}",
        threatScore = verdict.threatScore
    )
}
