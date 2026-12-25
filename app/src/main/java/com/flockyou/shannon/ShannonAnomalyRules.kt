package com.flockyou.shannon

import com.flockyou.shannon.sdm.AuthType
import com.flockyou.shannon.sdm.IdentityType
import com.flockyou.shannon.sdm.IntegrityAlgorithm
import com.flockyou.shannon.sdm.LteRrcSysInfo
import com.flockyou.shannon.sdm.LteServingCell
import com.flockyou.shannon.sdm.NasSignalingEvent
import com.flockyou.shannon.sdm.SecurityLayer
import java.util.UUID

/**
 * Turns NAS signalling events from the modem into anomalies. Holds the little state the
 * rules need, so a message can be judged by what came before and after it.
 *
 * Rules, with the severity and confidence that [com.flockyou.detection.handler.CellularDetectionHandler]
 * multiplies into a score:
 *
 *  - Null cipher (EEA0 / NEA0 / A5/0) in a security mode command, NAS or LTE RRC: CRITICAL, 1.0.
 *  - LTE connection released with a redirect to 2G, or handed over to it: HIGH, 0.85; MEDIUM,
 *    0.85 when the phone itself asked for voice-call fallback at most [CS_FALLBACK_WINDOW_MS]
 *    before (its Extended Service Request), or when a handover carries the fallback indicator.
 *    The release cause `cs-FallbackHighPriority` lowers nothing: TS 36.331 defines it for a
 *    redirect to 3G only, and the network chooses it.
 *  - Null integrity (EIA0 / NIA0) with a real cipher: HIGH, 0.9. Without integrity the
 *    network's signalling can be forged, whatever the cipher.
 *  - Identity request for the IMSI sent with a NAS security header: CRITICAL, 0.95. A
 *    network that has just authenticated the SIM already knows the IMSI, so asking again
 *    has no ordinary reason (EFF Rayhunter's `imsi_requested` analyzer rates this highest too).
 *  - Identity request for the IMSI sent plain: CRITICAL, 0.85, except in the one case below.
 *  - Identity request for the IMEI / IMEISV sent plain on LTE or 5G: LOW, 0.9. Real networks
 *    ask for the device identity after security is set up. Some ask before, which is why
 *    this stays low; the platform's own disclosure report rates it the same way
 *    ([com.flockyou.service.telephony.ModemSecurityEvents]). Not reported on GSM, where
 *    there is no security header to tell the two cases apart.
 *  - IMSI requested and, within [IDENTITY_THEN_DROP_WINDOW_MS], the connection refused or
 *    ended (attach / TAU / service / location updating reject, network detach): HIGH, 0.9,
 *    in addition to the request itself. The pattern of a catcher that takes the identity and
 *    sends the phone away. An attach reject with cause #8 is left out: that is what a SIM
 *    without service gets. LOW, 0.9 on LTE when the tower is not of a SIM's home network; see
 *    the second lowered case below.
 *  - A reject or detach with no IMSI request before it: no anomaly. The same causes reach
 *    the app through `onRegistrationFailed`, where they are rated with the home network and
 *    registration state known ([com.flockyou.service.telephony.TelephonyRejectCauses]).
 *  - Silent SMS: HIGH, 0.85. Malformed RAND / AUTN: MEDIUM, 0.6.
 *
 * ## The one lowered case: plain LTE IMSI request that ends in a secured connection
 *
 * LOW, 0.9 instead of CRITICAL, 0.85 (score 40 instead of 80). Lowered on purpose
 * (maintainer's decision, 2026-12-15) because a real LTE network sends exactly this when it
 * cannot resolve the phone's temporary identity: after long flight mode, a SIM swap, a
 * change of network or a core-network fault. Alerting HIGH on each of those teaches the user
 * to ignore the alert that matters.
 *
 * Why this does not hide a catcher: the lower rating needs the phone's own SECURITY MODE
 * COMPLETE within [OUTCOME_HOLD_MS] of the request, on the connection that asked. The phone
 * sends that only after checking the network's integrity code with the key derived from its
 * SIM, which a fake base station does not have. Nothing the network sends can lower the rating, so a catcher cannot talk
 * the detector down. Everything else keeps the old rating: no outcome seen in time, a new
 * registration or another cell before the secured connection (next section), a reject or
 * detach, a second request, a null cipher or null integrity, the session ending. Not lowered on GSM, where the network never proves anything.
 *
 * ## The secured connection must belong to the request
 *
 * A catcher takes the IMSI and drops the phone; the phone then registers with the real network
 * and sets up security there, often within the same seconds. That connection explains nothing.
 * The rating is therefore kept when, between the request and the phone's SECURITY MODE COMPLETE,
 *  - the phone started a registration: LTE attach or tracking area update request, 5G
 *    registration request. In an ordinary re-identification this message comes BEFORE the
 *    identity request (TS 24.301 5.5.1.2: attach request, identity request, authentication,
 *    security mode, accept), and nothing in the procedure repeats it, or
 *  - the LTE cell changed: SIB1 with another cell identity or other networks, or a handover.
 * A secured connection on the other radio (SIM) never counted: [ShannonRuleSet].
 *
 * Not seen: a move with no new registration message, to a cell whose SIB1 the modem did not
 * deliver or could not be read, or that copies identity and networks of the first; and a cell
 * change when no SIB1 had been read before the first one after the request.
 *
 * ## A gap in the modem's stream
 *
 * The modem delivers in bursts and can be silent for longer than the wait. Silence says nothing
 * about the outcome, so a wait that ends in silence is decided when bytes arrive again: the
 * messages in the next [RESUME_SETTLE_MS] may still explain the request, after that, or
 * [MAX_HOLD_MS] after the request at the latest, it is reported at its full rating. While
 * bytes keep coming the wait is [OUTCOME_HOLD_MS] and not longer.
 *
 * Detection-lowering change, justification: a request on a real network whose secured
 * connection was delivered late was reported CRITICAL. After a gap the arrival times say
 * nothing about the time between the two messages, so the modem's own time stamps must ALSO
 * put them at most [OUTCOME_HOLD_MS] apart. They only ever add a condition. Their unit
 * (microseconds) has not been checked on a device: with a finer one the request keeps its full
 * rating, with a coarser one a secured connection up to [MAX_HOLD_MS] later, delivered right
 * after a gap, still explains it. Remaining gap: the alert for a real catcher comes later when the modem falls
 * silent right after the request, up to [MAX_HOLD_MS].
 *
 * What stays possible and is reported LOW, not hidden: a relay that passes the phone's
 * authentication through to the real network. No NAS-only observer can tell that case apart
 * (Rayhunter rates the same sequence informational).
 *
 * ## The second lowered case: the refusal after an IMSI request, away from home
 *
 * LOW, 0.9 instead of HIGH, 0.9 (score 40 instead of 76), lowered 2026-12-24. A foreign network
 * has no temporary identity for the phone, so it asks for the IMSI, and refuses the SIM when
 * there is no roaming agreement: the same two messages as a catcher's. EFF Rayhunter (GPL-3.0,
 * `imsi_requested.rs`) rates it high on the home network only, for this reason.
 *
 * Only the follow-up finding is lowered. The IMSI request itself keeps its CRITICAL, 0.85:
 * still nothing but the phone's SECURITY MODE COMPLETE lowers that. The follow-up is lowered
 * only when the cell's SIB1 was read and names no network that is home to any active SIM. Not
 * known, a request or refusal outside LTE, or a cell of the home network: HIGH as before. A
 * catcher that broadcasts a foreign network code gets the lower follow-up, next to the
 * unchanged alert for the request.
 *
 * Cost of the first case: the alert for a plain LTE IMSI request is held until its outcome is known,
 * [OUTCOME_HOLD_MS], or up to [MAX_HOLD_MS] while the modem sends nothing.
 *
 * Times: [evaluate], [flush] and [streamResumed] take arrival times on one clock. The monitor
 * passes elapsedRealtime, which a clock correction does not move. Findings are dated with the
 * message's wall clock time.
 *
 * Pure Kotlin, unit tested in `ShannonAnomalyRulesTest`. Not thread safe: used from the
 * reader coroutine only.
 */
class ShannonAnomalyRules(
    private val newId: () -> String = { UUID.randomUUID().toString() }
) {

    /** What the rules made of one event: the anomalies to report and, in words, why. */
    class Verdict(val anomalies: List<ShannonAnomaly>, val reason: String)

    private var lastImsiRequestMs: Long? = null
    private var lastImsiRequestRat: AuthType? = null
    /** [NasSignalingEvent.IdentityRequest.homeNetwork] of that request */
    private var lastImsiRequestHome: Boolean? = null

    private class Held(val request: NasSignalingEvent.IdentityRequest, val arrivedMs: Long, var cell: LteServingCell?) {
        /** Set when the stream resumed after a gap: until then the outcome may still arrive. */
        var decideByMs: Long? = null
        /** Why a secured connection from now on belongs to something else; null while it does not. */
        var movedOn: String? = null
    }

    /** Plain LTE IMSI request whose outcome is not known yet. */
    private var held: Held? = null

    private var servingCell: LteServingCell? = null

    /** When the phone last asked for voice-call fallback; used up by the move to 2G it explains. */
    private var csFallbackRequestMs: Long? = null

    /**
     * Forget what came before. Call when the diagnostic session restarts. Returns the held
     * IMSI request, at its full rating, if its outcome was still open.
     */
    fun reset(): ShannonAnomaly? {
        val pending = releaseHeld("the diagnostic session ended before the outcome was seen")
        lastImsiRequestMs = null
        lastImsiRequestRat = null
        csFallbackRequestMs = null
        servingCell = null
        return pending
    }

    /**
     * Call regularly. Returns the held IMSI request, at its full rating, once its outcome is
     * overdue. [lastDataMs]: when the modem last sent anything; null when that is not tracked,
     * and the stream then counts as flowing.
     */
    fun flush(nowMs: Long, lastDataMs: Long? = null): ShannonAnomaly? {
        val pending = held ?: return null
        val age = nowMs - pending.arrivedMs
        if (age in 0..OUTCOME_HOLD_MS) return null
        if (age in 0..MAX_HOLD_MS) {
            val decideBy = pending.decideByMs
            if (decideBy != null) {
                if (nowMs <= decideBy) return null
            } else if (lastDataMs != null && lastDataMs - pending.arrivedMs < OUTCOME_HOLD_MS) {
                return null // nothing arrived since the wait ended: decided when data flows again
            }
        }
        return releaseHeld(NOT_FOLLOWED)
    }

    /** Bytes arrived after a gap ([ShannonRuleSet.STREAM_GAP_MS]). Call before the messages in them. */
    fun streamResumed(nowMs: Long) {
        val pending = held ?: return
        val age = nowMs - pending.arrivedMs
        // Once per request, so that a stream that trickles cannot move the decision again and again
        if (pending.decideByMs == null && age > OUTCOME_HOLD_MS - RESUME_SETTLE_MS && age <= MAX_HOLD_MS) {
            pending.decideByMs = minOf(nowMs + RESUME_SETTLE_MS, pending.arrivedMs + MAX_HOLD_MS)
        }
    }

    /** The LTE cell the phone read system information from last. Repeats are fine. */
    fun servingCell(cell: LteServingCell) {
        servingCell = cell
        val pending = held ?: return
        val before = pending.cell
        if (before == null) pending.cell = cell else if (cell.differsFrom(before)) movedOn("the phone moved to another cell")
    }

    private fun movedOn(what: String) {
        val pending = held ?: return
        if (pending.movedOn == null) pending.movedOn = what
    }

    fun evaluate(event: NasSignalingEvent, nowMs: Long = event.wallClockMs): Verdict = when (event) {
        is NasSignalingEvent.SecurityModeCommand -> securityMode(event)
        is NasSignalingEvent.IdentityRequest -> identityRequest(event, nowMs)
        is NasSignalingEvent.RegistrationReject -> connectionRefused(event, nowMs)
        is NasSignalingEvent.SecurityEstablished -> securityEstablished(event, nowMs)
        is NasSignalingEvent.RegistrationStarted -> {
            movedOn("the phone started a new registration (${event.kind})")
            none("the phone starts a registration: routine")
        }
        is NasSignalingEvent.SilentSms -> one(
            anomaly(
                event, ShannonAnomalyType.SILENT_SMS, ShannonSeverity.HIGH, 0.85f,
                "Silent SMS (Type 0) received. This message is invisible to the user " +
                    "and is used by law enforcement to confirm device location."
            ),
            "Type 0 SMS is always reported"
        )
        is NasSignalingEvent.Forced2gRedirect -> redirectTo2g(event, nowMs)
        is NasSignalingEvent.CsFallbackRequested -> {
            csFallbackRequestMs = nowMs
            none("the phone asked to leave 4G for a voice call")
        }
        is NasSignalingEvent.LegacyReselectionPriority -> legacyPriority(event)
        is NasSignalingEvent.NoReselectionInfo -> one(
            anomaly(
                event, ShannonAnomalyType.NO_RESELECTION_INFO, ShannonSeverity.LOW, 0.7f,
                "The 4G cell's system information schedules no reselection settings (no SIB3). Real cells " +
                    "broadcast them; a transmitter set up only to attract phones may not. Weak on its own: " +
                    "look for it together with an identity request or a downgrade."
            ),
            "SIB1 schedules no SIB3"
        )
        is NasSignalingEvent.AuthenticationRequest ->
            if (event.isRandValid && event.isAutnValid) none("RAND and AUTN look normal") else one(
                anomaly(
                    event, ShannonAnomalyType.AUTH_ANOMALY, ShannonSeverity.MEDIUM, 0.6f,
                    "Authentication request with anomalous parameters via ${event.authType.displayName}. " +
                        "RAND valid: ${event.isRandValid}, AUTN valid: ${event.isAutnValid}.",
                    mapOf(
                        "randValid" to event.isRandValid.toString(),
                        "autnValid" to event.isAutnValid.toString(),
                        "rat" to event.authType.displayName
                    )
                ),
                "all-zero or repeating RAND / AUTN"
            )
    }

    /**
     * System information is broadcast to everyone, so this says something about the cell and
     * nothing about what was done to this phone: a held IMSI request is left alone.
     */
    private fun legacyPriority(event: NasSignalingEvent.LegacyReselectionPriority): Verdict {
        val to2g = event.targetRat == LteRrcSysInfo.RAT_2G
        return one(
            anomaly(
                event, ShannonAnomalyType.LEGACY_PRIORITY,
                if (to2g) ShannonSeverity.HIGH else ShannonSeverity.MEDIUM,
                if (to2g) 0.85f else 0.8f,
                "The 4G cell tells idle phones to prefer ${event.targetRat} over itself: reselection priority " +
                    "${event.legacyPriority} for ${event.targetRat}, ${event.servingPriority} for its own frequency" +
                    (event.otherLtePriority?.let { ", at most $it for other 4G frequencies" } ?: "") + " " +
                    "(higher wins). Real networks rank 4G above older technologies. " +
                    if (to2g) {
                        "This moves phones to 2G, which has weak or no encryption, without any message addressed to them."
                    } else {
                        "3G still authenticates the network, so this is less serious than a move to 2G, but it is not a normal setting."
                    },
                mapOf(
                    "targetRat" to event.targetRat,
                    "legacyPriority" to event.legacyPriority.toString(),
                    "servingPriority" to event.servingPriority.toString()
                ) + (event.otherLtePriority?.let { mapOf("otherLtePriority" to it.toString()) } ?: emptyMap())
            ),
            "${event.targetRat} priority ${event.legacyPriority} is not below the cell's own ${event.servingPriority}"
        )
    }

    private fun redirectTo2g(event: NasSignalingEvent.Forced2gRedirect, nowMs: Long): Verdict {
        // Being sent to 2G is no proof of a real network: a held IMSI request keeps its rating
        val pending = releaseHeld("the network then redirected the phone to 2G")
        val requestedAt = csFallbackRequestMs
        csFallbackRequestMs = null
        val phoneAsked = requestedAt != null && nowMs - requestedAt in 0..CS_FALLBACK_WINDOW_MS
        val callFallback = phoneAsked || event.csFallbackIndicated
        val details = mapOf(
            "sourceRat" to event.sourceRat,
            "releaseCause" to (event.releaseCause ?: "unknown"),
            "phoneAskedForCallFallback" to phoneAsked.toString()
        )
        val finding = if (callFallback) {
            anomaly(
                event, ShannonAnomalyType.FORCED_2G, ShannonSeverity.MEDIUM, 0.85f,
                "Network moved the phone from ${event.sourceRat} to 2G (GSM), " +
                    (if (phoneAsked) "after the phone asked for voice call fallback" else "marked as fallback for a voice call") +
                    ". Networks without voice over 4G do this when a call starts or " +
                    "comes in. If no call was being set up, treat it as a forced downgrade: 2G has weaker " +
                    "encryption and is easier to intercept.",
                details
            )
        } else {
            anomaly(
                event, ShannonAnomalyType.FORCED_2G, ShannonSeverity.HIGH, 0.85f,
                "Forced redirect from ${event.sourceRat} to 2G (GSM). " +
                    "On 2G the phone cannot verify the tower and encryption is weak or can be switched off.",
                details
            )
        }
        return Verdict(
            listOfNotNull(pending, finding),
            if (callFallback) "move to 2G for a voice call" else "redirect to 2G with no call fallback"
        )
    }

    private fun securityMode(event: NasSignalingEvent.SecurityModeCommand): Verdict {
        val radioLink = event.layer != SecurityLayer.NAS
        val where = when (event.layer) {
            SecurityLayer.RRC_HANDOVER -> "for the radio link after a handover (RRC)"
            SecurityLayer.RRC_SECONDARY -> "for the radio link to a second base station (RRC, dual connectivity)"
            else -> "for the radio link (RRC)"
        }
        val details = mapOf(
            "cipher" to event.cipherAlgorithm.displayName,
            "integrity" to (event.integrityAlgorithm?.displayName ?: "N/A"),
            "rat" to event.authType.displayName,
            "layer" to event.layer.displayName
        )
        val integrity = event.integrityAlgorithm
        val finding = when {
            event.cipherAlgorithm.isNullCipher -> anomaly(
                event, ShannonAnomalyType.NULL_CIPHER, ShannonSeverity.CRITICAL, 1.0f,
                "Null cipher ${event.cipherAlgorithm.displayName} negotiated via ${event.authType.displayName}" +
                    // Say which layer was measured. Severity is unchanged: a null cipher at
                    // either layer is not something a phone should be asked to accept.
                    (if (radioLink) {
                        " $where. Calls, data and signalling on this radio link are unencrypted and can be intercepted."
                    } else {
                        " at the NAS layer. Signalling between phone and core network (including SMS " +
                            "carried over signalling) is unencrypted. The radio-link cipher for calls and " +
                            "data is negotiated separately and is not shown by this message."
                    }),
                details
            )
            integrity == IntegrityAlgorithm.EIA0 || integrity == IntegrityAlgorithm.NIA0 -> anomaly(
                event, ShannonAnomalyType.NULL_INTEGRITY, ShannonSeverity.HIGH, 0.9f,
                "No integrity protection (${integrity.displayName}) negotiated via ${event.authType.displayName}" +
                    (if (radioLink) " $where, " else ", ") +
                    "with cipher ${event.cipherAlgorithm.displayName}. Network signalling on this " +
                    "connection can be forged.",
                details
            )
            else -> {
                if (event.layer == SecurityLayer.RRC_HANDOVER) movedOn("a handover")
                return none("cipher and integrity protection are both on")
            }
        }
        // A connection without protection is no proof of a real network: the held request keeps its rating
        val pending = releaseHeld("the network then switched protection off")
        return Verdict(listOfNotNull(pending, finding), "protection switched off by the network")
    }

    private fun identityRequest(event: NasSignalingEvent.IdentityRequest, nowMs: Long): Verdict {
        return when (event.identityType) {
            IdentityType.IMSI -> imsiRequest(event, nowMs)
            IdentityType.IMEI, IdentityType.IMEISV -> when {
                event.authType == AuthType.GSM -> none("on 2G/3G the device identity is routinely asked before ciphering")
                event.securityProtected -> none("asked after security was set up, as real networks do")
                else -> one(
                    anomaly(
                        event, ShannonAnomalyType.DEVICE_IDENTITY_REQUEST, ShannonSeverity.LOW, 0.9f,
                        "Network requested the device identity (${event.identityType.displayName}) via " +
                            "${event.authType.displayName} before security was set up, so it was sent in the " +
                            "clear. Uncommon on real networks, and a way to collect device identities.",
                        identityDetails(event)
                    ),
                    "device identity asked before security was set up"
                )
            }
            else -> none("temporary or concealed identity: routine")
        }
    }

    private fun imsiRequest(event: NasSignalingEvent.IdentityRequest, nowMs: Long): Verdict {
        val earlier = held
        lastImsiRequestMs = nowMs
        lastImsiRequestRat = event.authType
        lastImsiRequestHome = event.homeNetwork
        if (event.securityProtected) {
            val pending = releaseHeld("a second IMSI request followed")
            val finding = anomaly(
                event, ShannonAnomalyType.IMSI_PAGING, ShannonSeverity.CRITICAL, 0.95f,
                "Network requested IMSI identity via ${event.authType.displayName} after " +
                    "authentication. A network that has authenticated the SIM already knows " +
                    "the IMSI. This is a strong IMSI catcher indicator.",
                identityDetails(event)
            )
            return Verdict(listOfNotNull(pending, finding), "IMSI asked after authentication")
        }
        if (event.authType == AuthType.LTE && earlier == null) {
            held = Held(event, nowMs, servingCell)
            return none("held up to ${OUTCOME_HOLD_MS / 1000} s to see whether a secured connection follows")
        }
        // 2G/3G (the network never proves itself), or a repeat while the first is still open
        val pending = releaseHeld("a second IMSI request followed")
        val finding = plainImsiAnomaly(event, outcome = null)
        return Verdict(
            listOfNotNull(pending, finding),
            if (pending != null) "repeated IMSI request" else "IMSI asked on 2G/3G"
        )
    }

    private fun securityEstablished(event: NasSignalingEvent.SecurityEstablished, nowMs: Long): Verdict {
        val waiting = held ?: return none("the phone accepted the network's security mode command")
        val pending = waiting.request
        val arrivalAge = nowMs - waiting.arrivedMs
        val age = if (arrivalAge in 0..OUTCOME_HOLD_MS) arrivalAge else {
            // Late in arrival time: only a gap in the stream excuses that, and then the modem's
            // own time stamps have to put the two messages close together
            val afterGap = waiting.decideByMs?.let { nowMs <= it } ?: false
            modemAgeMs(pending.timestamp, event.timestamp).takeIf { afterGap && it <= OUTCOME_HOLD_MS }
        }
        if (age == null) {
            return Verdict(
                listOfNotNull(releaseHeld(NOT_FOLLOWED)),
                "secured connection came too late to explain the IMSI request"
            )
        }
        waiting.movedOn?.let { moved ->
            return Verdict(
                listOfNotNull(releaseHeld("a secured connection followed, but only after this: $moved")),
                "secured connection does not explain the IMSI request: $moved in between"
            )
        }
        held = null
        // The network is the real one (or a relay to it): a later reject is its own business
        lastImsiRequestMs = null
        lastImsiRequestRat = null
        val finding = anomaly(
            pending, ShannonAnomalyType.IMSI_PAGING, ShannonSeverity.LOW, 0.9f,
            "Network requested IMSI identity via ${pending.authType.displayName}, then set up a " +
                "secured connection ${age / 1000} s later, which only a network holding this SIM's key can do. " +
                "This is how a real network re-identifies a phone whose temporary identity it cannot " +
                "resolve (after flight mode, a SIM swap or a change of network).",
            identityDetails(pending) + mapOf(
                "outcome" to "secured connection established",
                "secondsToSecuredConnection" to (age / 1000).toString()
            )
        )
        return one(finding, "IMSI request explained: the phone verified the network and security was set up")
    }

    private fun connectionRefused(event: NasSignalingEvent.RegistrationReject, nowMs: Long): Verdict {
        val what = event.rejectType.replace('_', ' ').lowercase()
        val cause = if (event.causeCode != 0) " (cause #${event.causeCode})" else ""
        val requestedAt = lastImsiRequestMs ?: return none("no IMSI request before it; rejects are rated from the platform's report")
        val rat = lastImsiRequestRat
        val elapsed = nowMs - requestedAt
        if (elapsed !in 0..IDENTITY_THEN_DROP_WINDOW_MS) {
            val pending = releaseHeld(NOT_FOLLOWED)
            lastImsiRequestMs = null
            lastImsiRequestRat = null
            return Verdict(listOfNotNull(pending), "the IMSI request before it is too old to be tied to it")
        }
        val pending = releaseHeld("the connection was then refused: $what$cause")
        // What a SIM without service gets; not a sign of anything (Rayhunter rates it low too).
        if (event.rejectType == NasSignalingEvent.REJECT_ATTACH && event.causeCode == CAUSE_EPS_AND_NON_EPS_NOT_ALLOWED) {
            return Verdict(listOfNotNull(pending), "attach reject #8 is what a SIM without service gets")
        }
        lastImsiRequestMs = null
        lastImsiRequestRat = null
        val away = lastImsiRequestHome == false && rat == AuthType.LTE && event.rejectType in LTE_REFUSALS
        val finding = anomaly(
            event, ShannonAnomalyType.IMSI_PAGING, if (away) ShannonSeverity.LOW else ShannonSeverity.HIGH, 0.9f,
            "Network requested the IMSI and ${elapsed / 1000} s later refused or ended the connection: " +
                "$what$cause. " + if (away) {
                    "The tower does not belong to the home network of a SIM in this phone, and a network " +
                        "without a roaming agreement does the same, so this is rated low."
                } else {
                    "Taking the identity and then sending the phone away is how an IMSI " +
                        "catcher that does not carry traffic behaves."
                },
            mapOf(
                "followUp" to event.rejectType,
                "cause" to event.causeCode.toString(),
                "secondsAfterIdentityRequest" to (elapsed / 1000).toString(),
                "securityHeader" to if (event.securityProtected) "protected" else "plain",
                "rat" to (rat?.displayName ?: "unknown"),
                // Whether it matched, never the codes: the home network's is part of the IMSI
                "towerNetwork" to when (lastImsiRequestHome) {
                    true -> "home network"
                    false -> "not the home network"
                    null -> "not known"
                }
            )
        )
        return Verdict(
            listOfNotNull(pending, finding),
            if (away) "IMSI taken, then refused by a network that is not the SIM's own: likely roaming"
            else "IMSI taken, then the connection refused or ended"
        )
    }

    /** The held request at its full rating, if there is one. */
    private fun releaseHeld(outcome: String): ShannonAnomaly? {
        val pending = held ?: return null
        held = null
        return plainImsiAnomaly(pending.request, outcome)
    }

    private fun plainImsiAnomaly(event: NasSignalingEvent.IdentityRequest, outcome: String?) = anomaly(
        event, ShannonAnomalyType.IMSI_PAGING, ShannonSeverity.CRITICAL, 0.85f,
        "Network requested IMSI identity via ${event.authType.displayName}. " +
            "Legitimate networks use TMSI/GUTI. This is a strong IMSI catcher indicator.",
        identityDetails(event) + if (outcome != null) mapOf("outcome" to outcome) else emptyMap()
    )

    private fun identityDetails(event: NasSignalingEvent.IdentityRequest) = mapOf(
        "identityType" to event.identityType.displayName,
        "rat" to event.authType.displayName,
        "securityHeader" to if (event.securityProtected) "protected" else "plain"
    )

    private fun none(reason: String) = Verdict(emptyList(), reason)
    private fun one(anomaly: ShannonAnomaly, reason: String) = Verdict(listOf(anomaly), reason)

    private fun anomaly(
        event: NasSignalingEvent,
        type: ShannonAnomalyType,
        severity: ShannonSeverity,
        confidence: Float,
        description: String,
        details: Map<String, String> = emptyMap()
    ) = ShannonAnomaly(
        id = newId(),
        timestamp = event.wallClockMs,
        type = type,
        severity = severity,
        confidence = confidence,
        description = description,
        details = details
    )

    companion object {
        /** Longest gap between an IMSI request and the reject / detach that is tied to it. */
        const val IDENTITY_THEN_DROP_WINDOW_MS = 30_000L

        /**
         * How long a plain LTE IMSI request waits for its outcome. Identification,
         * authentication and security mode normally take under two seconds; the network's
         * retransmission timers for them (T3470, T3460: 6 s each, TS 24.301 table 10.2.2)
         * fit inside this.
         *
         * Measured in arrival time, not with the modem's own time stamps: nobody has checked on
         * a device that those count microseconds without a break, and a wrong unit would lower
         * the rating of a request whose secured connection came much later. Only after a gap in
         * the stream are the time stamps read as well, as one more condition ([modemAgeMs]).
         */
        const val OUTCOME_HOLD_MS = 15_000L

        /**
         * Longest wait when the modem sends nothing. Below the 70 s after which a silent session
         * is restarted ([ShannonStreamRefresh]), and long enough for several of its refreshes.
         */
        const val MAX_HOLD_MS = 60_000L

        /** After a gap: how long the messages that piled up may take to be read. */
        const val RESUME_SETTLE_MS = 2_000L

        private const val NOT_FOLLOWED = "no secured connection followed within ${OUTCOME_HOLD_MS / 1000} s"

        /** The modem's time stamp counts microseconds and wraps at 2^32, i.e. after 71 minutes. */
        private const val MODEM_CLOCK_MASK = 0xFFFF_FFFFL

        /** Milliseconds from one modem time stamp to a later one, over one wrap. */
        internal fun modemAgeMs(earlier: Long, later: Long): Long = ((later - earlier) and MODEM_CLOCK_MASK) / 1000

        /**
         * Longest gap between the phone's request for voice-call fallback and the move to 2G it
         * explains. The phone waits 10 s for the network's answer (T3417ext, TS 24.301 table
         * 10.2.1); the rest is delivery: times here are arrival times, and the modem hands
         * messages over in bursts up to 10 s apart ([ShannonStreamRefresh]).
         */
        const val CS_FALLBACK_WINDOW_MS = 20_000L

        /** The refusals that arrive in LTE signalling; the ones of 2G / 3G and 5G are other cells */
        private val LTE_REFUSALS = setOf(
            NasSignalingEvent.REJECT_ATTACH, NasSignalingEvent.REJECT_SERVICE, NasSignalingEvent.NETWORK_DETACH, "TAU_REJECT"
        )

        /** EMM cause #8, EPS services and non-EPS services not allowed (TS 24.301 9.9.3.9) */
        const val CAUSE_EPS_AND_NON_EPS_NOT_ALLOWED = 8

        /** One line for the advanced-mode signalling log: what the message was, no identifiers. */
        fun summary(event: NasSignalingEvent): String = when (event) {
            is NasSignalingEvent.IdentityRequest ->
                "Identity request: ${event.identityType.displayName}, " +
                    "${if (event.securityProtected) "protected" else "plain"}, ${event.authType.displayName}"
            is NasSignalingEvent.SecurityModeCommand ->
                "${event.layer.displayName} security mode command: ${event.cipherAlgorithm.displayName}" +
                    (event.integrityAlgorithm?.let { " / ${it.displayName}" } ?: "") + ", ${event.authType.displayName}"
            is NasSignalingEvent.SecurityEstablished -> "Security mode complete (phone), ${event.authType.displayName}"
            is NasSignalingEvent.RegistrationReject ->
                event.rejectType.replace('_', ' ').lowercase().replaceFirstChar { it.uppercase() } +
                    (if (event.causeCode != 0) " #${event.causeCode}" else "") +
                    ", ${if (event.securityProtected) "protected" else "plain"}"
            is NasSignalingEvent.RegistrationStarted -> "Registration started (phone): ${event.kind}"
            is NasSignalingEvent.SilentSms -> "Type 0 (silent) SMS"
            is NasSignalingEvent.CsFallbackRequested -> "Extended service request for a voice call (phone)"
            is NasSignalingEvent.Forced2gRedirect ->
                when (event.releaseCause) {
                    "handover", "cellChangeOrder" -> "Handover to 2G from ${event.sourceRat} (${event.releaseCause})"
                    else -> "Release with redirect to 2G from ${event.sourceRat}, cause ${event.releaseCause ?: "unknown"}"
                }
            is NasSignalingEvent.LegacyReselectionPriority ->
                "System information: ${event.targetRat} priority ${event.legacyPriority}, own frequency ${event.servingPriority}"
            is NasSignalingEvent.NoReselectionInfo -> "System information: SIB1 schedules no SIB3"
            is NasSignalingEvent.AuthenticationRequest ->
                "Authentication request with unusual parameters, ${event.authType.displayName}"
        }
    }
}

/**
 * One [ShannonAnomalyRules] per radio (SIM) index, so that one SIM's secured connection cannot
 * explain the other SIM's IMSI request, nor one SIM's reject complete the other's pattern. With
 * a modem that gives no index, or one SIM, everything is radio 0. Not thread safe, like the rules.
 */
class ShannonRuleSet(private val newId: () -> String = { UUID.randomUUID().toString() }) {
    private val byRadio = LinkedHashMap<Int, ShannonAnomalyRules>()

    /** When the modem last sent anything; one stream carries all radios. Null before the first. */
    private var lastDataMs: Long? = null

    private fun rules(radioId: Int) = byRadio.getOrPut(radioId) { ShannonAnomalyRules(newId) }

    fun evaluate(event: NasSignalingEvent, nowMs: Long = event.wallClockMs): ShannonAnomalyRules.Verdict =
        rules(event.radioId).evaluate(event, nowMs)

    /** Bytes arrived. Call before the messages in them are evaluated. */
    fun streamData(nowMs: Long) {
        val last = lastDataMs
        lastDataMs = nowMs
        if (last != null && nowMs - last > STREAM_GAP_MS) byRadio.values.forEach { it.streamResumed(nowMs) }
    }

    /** [ShannonAnomalyRules.servingCell] of one radio. */
    fun servingCell(radioId: Int, cell: LteServingCell) = rules(radioId).servingCell(cell)

    /** [ShannonAnomalyRules.flush] of every radio. */
    fun flush(nowMs: Long): List<ShannonAnomaly> = byRadio.values.mapNotNull { it.flush(nowMs, lastDataMs) }

    /** [ShannonAnomalyRules.reset] of every radio. */
    fun reset(): List<ShannonAnomaly> {
        lastDataMs = null
        return byRadio.values.mapNotNull { it.reset() }
    }

    companion object {
        /** Silence longer than this is a gap: two rounds of the reader's one-second poll. */
        const val STREAM_GAP_MS = 2_000L
    }
}
