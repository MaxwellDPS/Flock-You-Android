package com.flockyou.service.telephony

import com.flockyou.data.model.ThreatLevel

/**
 * Interpretation of the modem-reported security events delivered by the platform's
 * cellular transparency APIs (see [OemSecurityCallback] for how they are received).
 *
 * The platform objects (`android.telephony.SecurityAlgorithmUpdate`,
 * `android.telephony.CellularIdentifierDisclosure`) are not in the SDK this app compiles
 * against, so they are read reflectively into the plain data classes below and all the
 * judgement happens here, in pure Kotlin that is unit tested.
 *
 * Integer values follow the radio HAL enums (`android.hardware.radio.network.SecurityAlgorithm`,
 * `CellularIdentifier`, `NasProtocolMessage`, IRadioNetwork AIDL v3). They are used only as a
 * FALLBACK: at runtime the constant names are read from the platform classes first, so a
 * renumbering in a later release does not silently mislabel events. The fallback tables were
 * written from memory of the HAL definitions and could not be checked against stubs here.
 */
object ModemSecurityEvents {

    // ---------------------------------------------------------------------------------
    // Security algorithm updates
    // ---------------------------------------------------------------------------------

    data class AlgorithmUpdate(
        val connectionEvent: String,
        val encryption: String,
        val integrity: String,
        val isUnprotectedEmergency: Boolean
    )

    enum class CipherStrength { NULL, BROKEN, WEAK, OK, UNKNOWN }

    data class AlgorithmAssessment(
        val strength: CipherStrength,
        /** Null when the update is not worth an anomaly. */
        val severity: ThreatLevel?,
        val summary: String,
        val factors: List<String>
    )

    /** HAL `SecurityAlgorithm` fallback names by value. */
    val FALLBACK_ALGORITHM_NAMES: Map<Int, String> = mapOf(
        0 to "A50", 1 to "A51", 2 to "A52", 3 to "A53", 4 to "A54",
        14 to "GEA0", 15 to "GEA1", 16 to "GEA2", 17 to "GEA3", 18 to "GEA4", 19 to "GEA5",
        29 to "UEA0", 30 to "UEA1", 31 to "UEA2",
        41 to "EEA0", 42 to "EEA1", 43 to "EEA2", 44 to "EEA3",
        55 to "NEA0", 56 to "NEA1", 57 to "NEA2", 58 to "NEA3",
        66 to "SIP_NO_IPSEC_CONFIG", 67 to "IMS_NULL", 68 to "SIP_NULL",
        69 to "AES_GCM", 70 to "AES_GMAC", 71 to "AES_CBC", 72 to "DES_EDE3_CBC",
        73 to "AES_EDE3_CBC", 74 to "HMAC_SHA1_96", 75 to "HMAC_MD5_96",
        85 to "RTP", 86 to "SRTP_NULL", 87 to "SRTP_AES_COUNTER", 88 to "SRTP_AES_F8",
        89 to "SRTP_HMAC_SHA1",
        99 to "ENCR_AES_GCM_16", 100 to "ENCR_AES_CBC", 101 to "AUTH_HMAC_SHA2_256_128",
        113 to "UNKNOWN", 114 to "OTHER", 124 to "ORYX"
    )

    /** Radio-layer null ciphers: traffic on the air interface is not encrypted at all. */
    private val RADIO_NULL = setOf("A50", "GEA0", "UEA0", "EEA0", "NEA0")
    /** IMS/SIP/media-layer "null": the call signalling or media is unprotected above the radio layer. */
    private val IMS_NULL = setOf("IMS_NULL", "SIP_NULL", "SRTP_NULL", "SIP_NO_IPSEC_CONFIG", "RTP")
    /** Null integrity on 3G/LTE/NR; the HAL may report it with either enum family. */
    private val INTEGRITY_NULL_3G_PLUS = setOf("UIA0", "EIA0", "NIA0", "UEA0", "EEA0", "NEA0")
    /** Export-grade ciphers that are broken in real time (A5/2, GEA1). */
    private val BROKEN = setOf("A52", "GEA1")
    /** Ciphers with practical attacks but still the norm on 2G networks (A5/1, GEA2). */
    private val WEAK = setOf("A51", "GEA2", "ORYX")
    /**
     * Legacy algorithms of the IMS IPsec security association (3GPP TS 33.203): 3DES and
     * HMAC-MD5-96 protect SIP between the phone and the operator's P-CSCF. They are chosen
     * by the IMS core, not by the radio cell, so a fake base station cannot select them;
     * several operators simply configure them. They were in [WEAK] with the 2G ciphers, read
     * "the norm on 2G networks", and a nearby false stationary-cell-change report lifted one
     * to MEDIUM "fake cell tower" (VONR_SIP, 2026-12-18).
     */
    private val IMS_WEAK = setOf("DES_EDE3_CBC", "HMAC_MD5_96")

    fun strengthOf(algorithm: String): CipherStrength {
        val name = normalise(algorithm)
        return when {
            name in RADIO_NULL || name in IMS_NULL -> CipherStrength.NULL
            name in BROKEN -> CipherStrength.BROKEN
            name in WEAK || name in IMS_WEAK -> CipherStrength.WEAK
            name.isEmpty() || name == "UNKNOWN" || name == "OTHER" || name.all { it.isDigit() } -> CipherStrength.UNKNOWN
            else -> CipherStrength.OK
        }
    }

    /** Strip the platform constant prefix so "SECURITY_ALGORITHM_EEA0" and "EEA0" compare equal. */
    fun normalise(name: String): String =
        name.trim().uppercase()
            .removePrefix("SECURITY_ALGORITHM_")
            .removePrefix("CONNECTION_EVENT_")
            .removePrefix("CELLULAR_IDENTIFIER_")
            .removePrefix("NAS_PROTOCOL_MESSAGE_")

    /**
     * @param corroborated another cellular anomaly was seen in the last few minutes
     */
    fun assess(update: AlgorithmUpdate, corroborated: Boolean): AlgorithmAssessment {
        val enc = normalise(update.encryption)
        val integ = normalise(update.integrity)
        val event = normalise(update.connectionEvent)
        val strength = strengthOf(enc)
        val factors = mutableListOf<String>()
        factors += "Modem reported cipher $enc (${event.ifEmpty { "connection" }})"
        if (integ.isNotEmpty()) factors += "Integrity algorithm ${integrityLabel(integ)}"

        if (update.isUnprotectedEmergency) {
            // Emergency calls are legitimately allowed without a SIM and therefore without keys.
            return AlgorithmAssessment(strength, null,
                "Unencrypted emergency connection ($enc). Expected: emergency calls may run without ciphering.",
                factors + "Emergency connection")
        }

        val severity: ThreatLevel?
        val summary: String
        when {
            enc in RADIO_NULL -> {
                // The modem itself says the air interface is unencrypted on a normal connection.
                // A minority of carriers do run null ciphers, so this is HIGH, not CRITICAL,
                // unless something else agrees with it.
                severity = if (corroborated) ThreatLevel.CRITICAL else ThreatLevel.HIGH
                summary = "The modem reports this connection is NOT encrypted ($enc). " +
                    "Calls, texts and data on it can be read off the air."
                factors += "Null cipher on a non-emergency connection"
            }
            enc in BROKEN -> {
                severity = if (corroborated) ThreatLevel.HIGH else ThreatLevel.MEDIUM
                summary = "The modem reports an export-grade cipher ($enc) that can be broken in real time."
                factors += "Broken cipher selected by the network"
            }
            enc in IMS_NULL -> {
                // Commonly a carrier configuration choice (IPsec carries the protection instead).
                severity = if (corroborated) ThreatLevel.MEDIUM else ThreatLevel.LOW
                summary = "Voice/IMS signalling or media is running without its own encryption ($enc). " +
                    "Often a carrier configuration choice."
                factors += "IMS-layer null protection"
            }
            enc in IMS_WEAK -> {
                // Detection-lowering, justification in IMS_WEAK. Always LOW, also when another
                // anomaly is recent: a LOW record is never counted as corroboration
                // (CorroborationTracker.record keeps MEDIUM and above), so it cannot lift a
                // fake-cell finding either. Still caught: a fake cell shows at the radio layer,
                // as a null or broken cipher (RADIO_NULL / BROKEN), null integrity, a 2G
                // downgrade or an identifier disclosure, all assessed as before.
                severity = ThreatLevel.LOW
                summary = "The IMS (voice/SIP) security association uses a legacy algorithm ($enc). " +
                    "It is configured by the operator's IMS core, not by the cell, and is not a sign of a fake base station."
                factors += "Legacy IMS IPsec algorithm (operator configuration)"
            }
            enc in WEAK -> {
                // A5/1 and GEA2 are simply what 2G uses. The 2G downgrade itself is what matters
                // and is reported separately, so on its own this stays below the alert threshold.
                severity = if (corroborated) ThreatLevel.MEDIUM else ThreatLevel.LOW
                summary = "The modem reports a weak legacy cipher ($enc), the norm on 2G networks."
                factors += "Weak legacy cipher"
            }
            else -> {
                severity = null
                summary = "Cipher $enc in use."
            }
        }

        // Missing integrity protection matters independently of the cipher on 3G+.
        // (the HAL reports integrity with the same enum, so a null shows up as e.g. EEA0/NEA0)
        val integrityNull = integ in RADIO_NULL || integ in setOf("EIA0", "NIA0", "UIA0")
        if (integrityNull) {
            factors += "No integrity protection"
            // 2G has no integrity protection at all, so only 3G+ algorithms count here
            if (severity == null && integ in INTEGRITY_NULL_3G_PLUS) {
                // Null integrity on a normal (non-emergency) connection is its own finding:
                // without it the network's signalling, including the security mode command,
                // can be forged, which is how a fake base station switches ciphering off.
                return AlgorithmAssessment(strength,
                    if (corroborated) ThreatLevel.HIGH else ThreatLevel.MEDIUM,
                    "The modem reports this connection has NO integrity protection ($integ) " +
                        "although it is not an emergency connection. Network signalling on it can be forged.",
                    factors + "Null integrity on a non-emergency connection")
            }
        }

        return AlgorithmAssessment(strength, severity, summary, factors)
    }

    /**
     * Name of an integrity algorithm for display. The HAL has one enum for ciphers and
     * integrity, so "no integrity" on LTE arrives as EEA0, which is the name of the null
     * CIPHER; a detection then read "Integrity algorithm EEA0". The 3GPP names of the null
     * integrity algorithms are UIA0 / EIA0 / NIA0.
     */
    fun integrityLabel(integrity: String): String = when (val name = normalise(integrity)) {
        "UEA0", "UIA0" -> "UIA0 (none)"
        "EEA0", "EIA0" -> "EIA0 (none)"
        "NEA0", "NIA0" -> "NIA0 (none)"
        else -> name
    }

    /** A radio-layer null cipher on a connection that is not an emergency connection. */
    fun isRadioNullCipher(update: AlgorithmUpdate): Boolean =
        !update.isUnprotectedEmergency && normalise(update.encryption) in RADIO_NULL

    /**
     * A null cipher that the modem replaced with a real one within [NullCipherSettle.settleMs].
     *
     * Detection-lowering change, justification: every connection starts unciphered. Ciphering
     * and integrity begin with the security mode command, after authentication, and until then
     * the algorithms in use are the null ones. A modem that reports its algorithms at that
     * moment reports "null cipher, no integrity" for a connection that is protected a second
     * later. On a drive (2026-12-17, Pixel 9 Pro XL, T-Mobile LTE at -112 dBm) exactly that
     * report, once, with nothing else unusual, was stored as "Cell Site Simulator, HIGH 80".
     * A connection that STAYS on a null cipher is still reported exactly as before (HIGH, or
     * CRITICAL when corroborated), a few seconds later than it used to be. One that the modem
     * moved to a real cipher is kept as a LOW record, so it is still visible and counts as
     * corroboration material, and it says what replaced it.
     */
    fun assessSettledNull(nullUpdate: AlgorithmUpdate, replacement: AlgorithmUpdate, afterMs: Long): AlgorithmAssessment {
        val enc = normalise(nullUpdate.encryption)
        val next = normalise(replacement.encryption)
        val event = normalise(nullUpdate.connectionEvent)
        val seconds = String.format(java.util.Locale.US, "%.1f", afterMs / 1000.0)
        return AlgorithmAssessment(
            strength = CipherStrength.NULL,
            severity = ThreatLevel.LOW,
            summary = "The modem reported no encryption ($enc) for $seconds s and then switched to $next. " +
                "A new connection is unencrypted until its security is set up, so this is normally not an attack.",
            factors = listOf(
                "Modem reported cipher $enc (${event.ifEmpty { "connection" }})",
                "Replaced by $next after $seconds s",
                "Null cipher only while the connection was being set up"
            )
        )
    }

    /**
     * Holds a radio-layer null-cipher report for [settleMs] so that the state every connection
     * has before its security is set up is not reported as an unencrypted connection (see
     * [assessSettledNull]). One held report per connection event (CS / PS / NAS / AS, per
     * technology). Thread-safe.
     */
    class NullCipherSettle(val settleMs: Long = DEFAULT_SETTLE_MS) {
        data class Held(val update: AlgorithmUpdate, val atMs: Long)

        private val held = HashMap<String, Held>()

        /** Hold [update] (a radio null cipher). Returns the token to pass to [release]. */
        @Synchronized
        fun hold(update: AlgorithmUpdate, nowMs: Long): Held {
            val key = normalise(update.connectionEvent)
            // A second null report for the same event keeps the first one's time
            held[key]?.let { return it }
            return Held(update, nowMs).also { held[key] = it }
        }

        /**
         * A later [update] for a connection event. Returns the held null report it replaces when
         * it names a real cipher and arrived within [settleMs]; null otherwise. A null report
         * older than that stays held for [release]: the timer that reports it pauses while the
         * phone sleeps, so the real cipher can arrive first, and dropping the report here lost
         * a null cipher that had lasted longer than the settle time.
         */
        @Synchronized
        fun supersededBy(update: AlgorithmUpdate, nowMs: Long): Held? {
            val strength = strengthOf(update.encryption)
            if (strength == CipherStrength.NULL || strength == CipherStrength.UNKNOWN) return null
            val key = normalise(update.connectionEvent)
            val prior = held[key] ?: return null
            if (nowMs - prior.atMs > settleMs) return null
            held.remove(key)
            return prior
        }

        /** The settle time of [token] is over: true when it is still held (report it now). */
        @Synchronized
        fun release(token: Held): Boolean {
            val key = normalise(token.update.connectionEvent)
            if (held[key] !== token) return false
            held.remove(key)
            return true
        }

        @Synchronized
        fun clear() = held.clear()

        companion object {
            /**
             * Authentication and the security mode procedure take well under a second on a
             * working link; several seconds leaves room for retransmissions at the cell edge.
             * Chosen from the procedure, not from a measurement series.
             */
            const val DEFAULT_SETTLE_MS = 8_000L
        }
    }

    // ---------------------------------------------------------------------------------
    // Identifier disclosures
    // ---------------------------------------------------------------------------------

    data class IdentifierDisclosure(
        val identifier: String,
        val nasMessage: String,
        val plmn: String?,
        val isEmergency: Boolean
    )

    data class DisclosureAssessment(
        val severity: ThreatLevel?,
        val summary: String,
        val factors: List<String>
    )

    /**
     * HAL `CellularIdentifier` fallback names by value. Checked against AOSP
     * hardware/interfaces radio/aidl/android/hardware/radio/network/CellularIdentifier.aidl
     * (main): UNKNOWN = 0, IMSI = 1, IMEI = 2, SUCI = 3. There is no IMEISV value.
     */
    val FALLBACK_IDENTIFIER_NAMES: Map<Int, String> = mapOf(
        0 to "UNKNOWN", 1 to "IMSI", 2 to "IMEI", 3 to "SUCI"
    )

    /** HAL `NasProtocolMessage` fallback names by value. */
    val FALLBACK_NAS_MESSAGE_NAMES: Map<Int, String> = mapOf(
        0 to "UNKNOWN", 1 to "ATTACH_REQUEST", 2 to "IDENTITY_RESPONSE", 3 to "DETACH_REQUEST",
        4 to "TRACKING_AREA_UPDATE_REQUEST", 5 to "LOCATION_UPDATE_REQUEST",
        6 to "AUTHENTICATION_AND_CIPHERING_RESPONSE", 7 to "REGISTRATION_REQUEST",
        8 to "DEREGISTRATION_REQUEST", 9 to "CM_REESTABLISHMENT_REQUEST",
        10 to "CM_SERVICE_REQUEST", 11 to "IMSI_DETACH_INDICATION",
        12 to "THREAT_IDENTIFIER_FALSE", 13 to "THREAT_IDENTIFIER_TRUE"
    )

    /**
     * @param repeatCount disclosures of this identifier inside the caller's window, including this one
     * @param corroborated another cellular anomaly was seen in the last few minutes
     */
    /**
     * Registration state around an identifier disclosure. See [explainsUnsolicitedImsi].
     *
     * @param registeredRecently the phone had normal (non-emergency) cellular registration
     *   within the disclosure window before this event; null when not known (no service-state
     *   information yet), which keeps the assessment exactly as without this context
     * @param lastRejectCause NAS cause of the most recent registration reject in that window
     * @param corroboratedBesidesReject another anomaly (not a registration reject and not a
     *   disclosure) of MEDIUM or above was seen in the last few minutes
     */
    data class RegistrationContext(
        val registeredRecently: Boolean?,
        val lastRejectCause: Int?,
        val corroboratedBesidesReject: Boolean
    ) {
        companion object {
            val UNKNOWN = RegistrationContext(registeredRecently = null, lastRejectCause = null, corroboratedBesidesReject = false)
        }
    }

    /** NAS messages in which the phone itself, unasked, puts an identity (first attach / registration). */
    private val UNSOLICITED_ATTACH_MESSAGES = setOf(
        "ATTACH_REQUEST", "REGISTRATION_REQUEST", "TRACKING_AREA_UPDATE_REQUEST", "LOCATION_UPDATE_REQUEST"
    )

    /**
     * Reject causes that refuse the SUBSCRIPTION or the AREA (3GPP TS 24.301 §5.5.1.2.5 /
     * TS 24.501): #2 IMSI unknown, #3 illegal UE, #6 illegal ME, #7 EPS services not allowed,
     * #8 EPS and non-EPS services not allowed, #11 PLMN not allowed, #12 TA not allowed,
     * #13 roaming not allowed in TA, #14 EPS services not allowed in PLMN, #15 no suitable
     * cells in TA. After these the phone has no valid registration (and for most of them
     * deletes its GUTI), so every further attach attempt carries the IMSI. A SIM without
     * service, as in the v0.0.5 test drive (#8 and #15, emergency calls only), produces
     * exactly this.
     *
     * Deliberately NOT here: #9 "UE identity cannot be derived" and #10 "implicitly detached".
     * They tell a registered phone to drop its temporary identity and re-attach, which makes it
     * send its IMSI: the standard way a fake base station provokes identification.
     */
    val SUBSCRIPTION_OR_AREA_REJECT_CAUSES: Set<Int> = setOf(2, 3, 6, 7, 8, 11, 12, 13, 14, 15)

    /**
     * True when an IMSI sent unasked in an attach / registration request is explained by the
     * phone's own registration state, not by the network:
     *  - the phone had NO normal registration in the window (emergency-only / no service), and
     *  - either no reject was seen (the SIM simply has not registered) or the last reject is a
     *    subscription / area refusal ([SUBSCRIPTION_OR_AREA_REJECT_CAUSES]).
     *
     * Not explained, assessed as before (what an IMSI catcher produces):
     *  - the phone had normal service moments before (a registered phone has a GUTI/TMSI and
     *    should not keep attaching with its IMSI), whatever the reject cause
     *  - the last reject is #9 / #10 or any other cause that forces re-identification
     *  - unknown registration state
     * Identity RESPONSES (the network asked for the IMSI) are never explained by this.
     */
    fun explainsUnsolicitedImsi(nasMessage: String, registration: RegistrationContext): Boolean {
        if (normalise(nasMessage) !in UNSOLICITED_ATTACH_MESSAGES) return false
        if (registration.registeredRecently != false) return false
        val cause = registration.lastRejectCause ?: return true
        return cause in SUBSCRIPTION_OR_AREA_REJECT_CAUSES
    }

    fun assess(
        disclosure: IdentifierDisclosure,
        repeatCount: Int,
        corroborated: Boolean,
        registration: RegistrationContext = RegistrationContext.UNKNOWN
    ): DisclosureAssessment {
        val id = normalise(disclosure.identifier)
        val msg = normalise(disclosure.nasMessage)
        val factors = mutableListOf("Modem reported $id sent unencrypted in $msg")
        disclosure.plmn?.takeIf { it.isNotBlank() }?.let { factors += "Network $it" }

        if (disclosure.isEmergency) {
            return DisclosureAssessment(null,
                "$id sent during an emergency call. Expected.", factors + "Emergency")
        }

        if (msg == "THREAT_IDENTIFIER_TRUE") {
            // The modem's own detector flagged the exchange.
            return DisclosureAssessment(
                if (corroborated) ThreatLevel.CRITICAL else ThreatLevel.HIGH,
                "The modem flagged an identifier request as a likely tracking attempt.",
                factors + "Modem threat flag set")
        }
        if (msg == "THREAT_IDENTIFIER_FALSE") {
            return DisclosureAssessment(null, "The modem judged an identifier exchange benign.", factors)
        }

        return when (id) {
            "SUCI" -> DisclosureAssessment(null,
                // The SUCI is the *concealed* 5G identifier; sending it is how 5G registration works.
                "Concealed 5G identifier (SUCI) sent. Routine.", factors)

            "IMSI" -> {
                val solicited = msg == "IDENTITY_RESPONSE"
                if (!solicited && explainsUnsolicitedImsi(msg, registration)) {
                    // Precision rule (v0.0.5 test drive: HIGH "3 IMSI disclosures" on a SIM
                    // that was emergency-only throughout). A phone with no valid registration
                    // attaches by IMSI on every retry, so repeats and the reject that caused
                    // them are expected and are not counted as evidence. Real corroboration
                    // (cipher, downgrade, unknown cell, ...) still raises it to HIGH, and the
                    // catcher patterns (identity request, #9/#10, registered phone pushed to
                    // re-attach) never take this branch.
                    factors += if (registration.lastRejectCause != null) {
                        "Followed network reject #${registration.lastRejectCause} " +
                            "(${TelephonyRejectCauses.causeName(registration.lastRejectCause)}) with no registration"
                    } else {
                        "Phone had no network registration (emergency calls only / no service)"
                    }
                    if (repeatCount >= 2) factors += "$repeatCount IMSI disclosures in a short period"
                    val severity = when {
                        registration.corroboratedBesidesReject -> ThreatLevel.HIGH
                        repeatCount >= 3 -> ThreatLevel.LOW
                        else -> null
                    }
                    return DisclosureAssessment(severity,
                        "Your SIM's permanent identity (IMSI) was sent while the phone had no valid " +
                            "registration. Expected: a phone without service identifies with its IMSI on " +
                            "every attach attempt.",
                        factors)
                }
                val severity = when {
                    corroborated -> ThreatLevel.HIGH
                    repeatCount >= 3 -> ThreatLevel.HIGH
                    solicited && repeatCount >= 2 -> ThreatLevel.MEDIUM
                    // One identity request happens on legitimate networks (lost temporary
                    // identity, first attach after a SIM swap or long flight-mode).
                    solicited -> ThreatLevel.LOW
                    // IMSI inside an attach/registration request is the phone's own first attach.
                    else -> null
                }
                if (repeatCount >= 2) factors += "$repeatCount IMSI disclosures in a short period"
                if (solicited) factors += "Network asked for the permanent identity"
                DisclosureAssessment(severity,
                    "Your SIM's permanent identity (IMSI) was sent to the network in the clear" +
                        (if (solicited) " because the network asked for it." else "."),
                    factors)
            }

            "IMEI", "IMEISV" -> {
                val solicited = msg == "IDENTITY_RESPONSE"
                val severity = when {
                    corroborated -> ThreatLevel.HIGH
                    // Real networks ask for the IMEI after security is set up, i.e. encrypted.
                    // An unencrypted IMEI request is uncommon but is seen on some networks.
                    solicited && repeatCount >= 2 -> ThreatLevel.MEDIUM
                    solicited -> ThreatLevel.LOW
                    else -> null
                }
                if (solicited) factors += "Network asked for the device identity before encryption"
                DisclosureAssessment(severity,
                    "Your phone's hardware identity ($id) was sent to the network in the clear.",
                    factors)
            }

            else -> DisclosureAssessment(null, "Identifier $id disclosed in $msg.", factors)
        }
    }
}
