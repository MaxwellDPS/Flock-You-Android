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
    private val WEAK = setOf("A51", "GEA2", "ORYX", "DES_EDE3_CBC", "HMAC_MD5_96")

    fun strengthOf(algorithm: String): CipherStrength {
        val name = normalise(algorithm)
        return when {
            name in RADIO_NULL || name in IMS_NULL -> CipherStrength.NULL
            name in BROKEN -> CipherStrength.BROKEN
            name in WEAK -> CipherStrength.WEAK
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
        if (integ.isNotEmpty()) factors += "Integrity algorithm $integ"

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
    fun assess(
        disclosure: IdentifierDisclosure,
        repeatCount: Int,
        corroborated: Boolean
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
