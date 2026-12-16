package com.flockyou.shannon

import com.flockyou.shannon.sdm.AuthType
import com.flockyou.shannon.sdm.IdentityType
import com.flockyou.shannon.sdm.IntegrityAlgorithm
import com.flockyou.shannon.sdm.NasSignalingEvent
import java.util.UUID

/**
 * Turns NAS signalling events from the modem into anomalies. Holds the little state the
 * rules need (when the network last asked for the IMSI), so a message can be judged by what
 * came before it.
 *
 * Rules, with the severity and confidence that [com.flockyou.detection.handler.CellularDetectionHandler]
 * multiplies into a score:
 *
 *  - Null cipher (EEA0 / NEA0 / A5/0) in a security mode command: CRITICAL, 1.0.
 *  - Null integrity (EIA0 / NIA0) with a real cipher: HIGH, 0.9. Without integrity the
 *    network's signalling can be forged, whatever the cipher.
 *  - Identity request for the IMSI: CRITICAL, 0.85 when sent plain, 0.95 when sent with a
 *    NAS security header. A network that has just authenticated the SIM already knows the
 *    IMSI, so asking again after authentication has no ordinary reason (EFF Rayhunter's
 *    `imsi_requested` analyzer rates this case highest too).
 *  - Identity request for the IMEI / IMEISV sent plain on LTE or 5G: LOW, 0.9. Real networks
 *    ask for the device identity after security is set up. Some ask before, which is why
 *    this stays low; the platform's own disclosure report rates it the same way
 *    ([com.flockyou.service.telephony.ModemSecurityEvents]). Not reported on GSM, where
 *    there is no security header to tell the two cases apart.
 *  - IMSI requested and, within [IDENTITY_THEN_DROP_WINDOW_MS], the connection refused or
 *    ended (attach / TAU / service / location updating reject, network detach): HIGH, 0.9.
 *    The pattern of a catcher that takes the identity and sends the phone away
 *    (Rayhunter: identity request followed by a disconnect). An attach reject with cause #8
 *    is left out: that is what a SIM without service gets.
 *  - A reject or detach with no IMSI request before it: no anomaly. The same causes reach
 *    the app through `onRegistrationFailed`, where they are rated with the home network and
 *    registration state known ([com.flockyou.service.telephony.TelephonyRejectCauses]).
 *  - Silent SMS: HIGH, 0.85. Malformed RAND / AUTN: MEDIUM, 0.6.
 *
 * A lone IMSI request is rated as before this class existed; nothing here lowers a severity.
 *
 * Pure Kotlin, unit tested in `ShannonAnomalyRulesTest`. Not thread safe: used from the
 * reader coroutine only.
 */
class ShannonAnomalyRules(
    private val newId: () -> String = { UUID.randomUUID().toString() }
) {

    private var lastImsiRequestMs: Long? = null
    private var lastImsiRequestRat: AuthType? = null

    /** Forget what came before. Call when the diagnostic session restarts. */
    fun reset() {
        lastImsiRequestMs = null
        lastImsiRequestRat = null
    }

    fun evaluate(event: NasSignalingEvent): ShannonAnomaly? = when (event) {
        is NasSignalingEvent.SecurityModeCommand -> securityMode(event)
        is NasSignalingEvent.IdentityRequest -> identityRequest(event)
        is NasSignalingEvent.RegistrationReject -> connectionRefused(event)
        is NasSignalingEvent.SilentSms -> anomaly(
            event, ShannonAnomalyType.SILENT_SMS, ShannonSeverity.HIGH, 0.85f,
            "Silent SMS (Type 0) received. This message is invisible to the user " +
                "and is used by law enforcement to confirm device location."
        )
        is NasSignalingEvent.Forced2gRedirect -> anomaly(
            event, ShannonAnomalyType.FORCED_2G, ShannonSeverity.HIGH, 0.85f,
            "Forced redirect from ${event.sourceRat} to 2G (GSM). " +
                "2G has weaker encryption and is easier to intercept.",
            mapOf("sourceRat" to event.sourceRat)
        )
        is NasSignalingEvent.AuthenticationRequest ->
            if (event.isRandValid && event.isAutnValid) null else anomaly(
                event, ShannonAnomalyType.AUTH_ANOMALY, ShannonSeverity.MEDIUM, 0.6f,
                "Authentication request with anomalous parameters via ${event.authType.displayName}. " +
                    "RAND valid: ${event.isRandValid}, AUTN valid: ${event.isAutnValid}.",
                mapOf(
                    "randValid" to event.isRandValid.toString(),
                    "autnValid" to event.isAutnValid.toString(),
                    "rat" to event.authType.displayName
                )
            )
    }

    private fun securityMode(event: NasSignalingEvent.SecurityModeCommand): ShannonAnomaly? {
        val details = mapOf(
            "cipher" to event.cipherAlgorithm.displayName,
            "integrity" to (event.integrityAlgorithm?.displayName ?: "N/A"),
            "rat" to event.authType.displayName
        )
        if (event.cipherAlgorithm.isNullCipher) {
            return anomaly(
                event, ShannonAnomalyType.NULL_CIPHER, ShannonSeverity.CRITICAL, 1.0f,
                "Null cipher ${event.cipherAlgorithm.displayName} negotiated via ${event.authType.displayName}. " +
                    "All traffic is unencrypted and can be intercepted.",
                details
            )
        }
        val integrity = event.integrityAlgorithm
        if (integrity == IntegrityAlgorithm.EIA0 || integrity == IntegrityAlgorithm.NIA0) {
            return anomaly(
                event, ShannonAnomalyType.NULL_INTEGRITY, ShannonSeverity.HIGH, 0.9f,
                "No integrity protection (${integrity.displayName}) negotiated via ${event.authType.displayName}, " +
                    "with cipher ${event.cipherAlgorithm.displayName}. Network signalling on this " +
                    "connection can be forged.",
                details
            )
        }
        return null
    }

    private fun identityRequest(event: NasSignalingEvent.IdentityRequest): ShannonAnomaly? {
        val details = mapOf(
            "identityType" to event.identityType.displayName,
            "rat" to event.authType.displayName,
            "securityHeader" to if (event.securityProtected) "protected" else "plain"
        )
        return when (event.identityType) {
            IdentityType.IMSI -> {
                lastImsiRequestMs = event.wallClockMs
                lastImsiRequestRat = event.authType
                if (event.securityProtected) {
                    anomaly(
                        event, ShannonAnomalyType.IMSI_PAGING, ShannonSeverity.CRITICAL, 0.95f,
                        "Network requested IMSI identity via ${event.authType.displayName} after " +
                            "authentication. A network that has authenticated the SIM already knows " +
                            "the IMSI. This is a strong IMSI catcher indicator.",
                        details
                    )
                } else {
                    anomaly(
                        event, ShannonAnomalyType.IMSI_PAGING, ShannonSeverity.CRITICAL, 0.85f,
                        "Network requested IMSI identity via ${event.authType.displayName}. " +
                            "Legitimate networks use TMSI/GUTI. This is a strong IMSI catcher indicator.",
                        details
                    )
                }
            }
            IdentityType.IMEI, IdentityType.IMEISV ->
                if (event.authType == AuthType.GSM || event.securityProtected) null else anomaly(
                    event, ShannonAnomalyType.DEVICE_IDENTITY_REQUEST, ShannonSeverity.LOW, 0.9f,
                    "Network requested the device identity (${event.identityType.displayName}) via " +
                        "${event.authType.displayName} before security was set up, so it was sent in the " +
                        "clear. Uncommon on real networks, and a way to collect device identities.",
                    details
                )
            else -> null
        }
    }

    private fun connectionRefused(event: NasSignalingEvent.RegistrationReject): ShannonAnomaly? {
        val requestedAt = lastImsiRequestMs ?: return null
        val rat = lastImsiRequestRat
        val elapsed = event.wallClockMs - requestedAt
        if (elapsed < 0 || elapsed > IDENTITY_THEN_DROP_WINDOW_MS) {
            reset()
            return null
        }
        // What a SIM without service gets; not a sign of anything (Rayhunter rates it low too).
        if (event.rejectType == NasSignalingEvent.REJECT_ATTACH && event.causeCode == CAUSE_EPS_AND_NON_EPS_NOT_ALLOWED) {
            return null
        }
        reset()
        val what = event.rejectType.replace('_', ' ').lowercase()
        val cause = if (event.causeCode != 0) " (cause #${event.causeCode})" else ""
        return anomaly(
            event, ShannonAnomalyType.IMSI_PAGING, ShannonSeverity.HIGH, 0.9f,
            "Network requested the IMSI and ${elapsed / 1000} s later refused or ended the connection: " +
                "$what$cause. Taking the identity and then sending the phone away is how an IMSI " +
                "catcher that does not carry traffic behaves.",
            mapOf(
                "followUp" to event.rejectType,
                "cause" to event.causeCode.toString(),
                "secondsAfterIdentityRequest" to (elapsed / 1000).toString(),
                "securityHeader" to if (event.securityProtected) "protected" else "plain",
                "rat" to (rat?.displayName ?: "unknown")
            )
        )
    }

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

        /** EMM cause #8, EPS services and non-EPS services not allowed (TS 24.301 9.9.3.9) */
        const val CAUSE_EPS_AND_NON_EPS_NOT_ALLOWED = 8
    }
}
