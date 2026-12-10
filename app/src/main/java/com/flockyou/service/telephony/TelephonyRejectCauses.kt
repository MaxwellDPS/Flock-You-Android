package com.flockyou.service.telephony

import com.flockyou.data.model.ThreatLevel

/**
 * Classification of NAS registration reject causes reported by
 * `TelephonyCallback.RegistrationFailedListener.onRegistrationFailed`.
 *
 * Cause values are the 3GPP mobility-management causes (TS 24.008 Annex G for GSM/UMTS,
 * TS 24.301 §9.9.3.9 for LTE EMM, TS 24.501 §9.11.3.2 for 5GMM). The numbering of the
 * causes used here is shared across the three specs.
 *
 * Why this matters: several reject causes are accepted by a phone *before* NAS security is
 * established, so a fake base station can send them without knowing any key. Published
 * attacks (Shaik et al., "Practical Attacks Against Privacy and Availability in 4G/LTE",
 * NDSS 2016) use #7 / #8 to push a phone off LTE onto 2G/3G and #3 / #6 to deny service
 * until the SIM is re-inserted. The same causes are also what a real network sends to a
 * deactivated SIM, so a single reject is never proof: severity stays modest unless the
 * reject comes from the subscriber's home network or lines up with another anomaly.
 *
 * Pure Kotlin, no Android dependencies: unit tested in `TelephonyRejectCausesTest`.
 */
object TelephonyRejectCauses {

    enum class Category {
        /** Routine network behaviour (congestion, roaming search, transient failure). Never alerts. */
        ORDINARY,
        /** Worth recording; only alerts when corroborated by another recent anomaly. */
        NOTABLE,
        /** A cause used by published downgrade / denial-of-service attacks. */
        SUSPICIOUS
    }

    data class Assessment(
        val causeCode: Int,
        val causeName: String,
        val category: Category,
        /** Null when the event must not raise an anomaly at all. */
        val severity: ThreatLevel?,
        val rationale: String
    )

    private data class CauseInfo(val name: String, val category: Category, val rationale: String)

    private val CAUSES: Map<Int, CauseInfo> = mapOf(
        2 to CauseInfo("IMSI unknown in HLR/HSS", Category.NOTABLE,
            "The network claims not to know this SIM. Normal for an unprovisioned SIM, unusual for one that was working."),
        3 to CauseInfo("Illegal MS/UE", Category.SUSPICIOUS,
            "Accepted without authentication; puts the phone out of service until reboot or SIM re-insert. Used for denial of service by fake base stations."),
        6 to CauseInfo("Illegal ME", Category.SUSPICIOUS,
            "Accepted without authentication; marks the handset itself as barred. Used for denial of service by fake base stations."),
        7 to CauseInfo("EPS/GPRS/5GS services not allowed", Category.SUSPICIOUS,
            "Accepted without authentication; makes the phone give up on LTE/5G and fall back to 2G/3G. The classic downgrade step before interception."),
        8 to CauseInfo("EPS and non-EPS services not allowed", Category.SUSPICIOUS,
            "Accepted without authentication; denies all service on this network until reboot or SIM re-insert."),
        9 to CauseInfo("UE identity cannot be derived by the network", Category.NOTABLE,
            "Makes the phone drop its temporary identity and re-attach with its permanent one. Normal after long idle periods; also how an identity request is provoked."),
        10 to CauseInfo("Implicitly detached", Category.ORDINARY,
            "The network timed out the registration. Routine."),
        11 to CauseInfo("PLMN not allowed", Category.ORDINARY,
            "The phone tried a network it has no agreement with. Routine during roaming search."),
        12 to CauseInfo("Tracking/location area not allowed", Category.NOTABLE,
            "Forbids the current area and sends the phone looking for another cell or technology."),
        13 to CauseInfo("Roaming not allowed in this tracking area", Category.ORDINARY,
            "Routine roaming restriction."),
        14 to CauseInfo("EPS/GPRS services not allowed in this PLMN", Category.ORDINARY,
            "Routine roaming restriction."),
        15 to CauseInfo("No suitable cells in tracking area", Category.NOTABLE,
            "Tells the phone to leave this area and look on another technology. Legitimate at coverage edges; also usable to steer a phone to 2G."),
        16 to CauseInfo("MSC temporarily not reachable", Category.ORDINARY, "Transient core-network fault."),
        17 to CauseInfo("Network failure", Category.ORDINARY, "Transient core-network fault."),
        18 to CauseInfo("CS domain not available", Category.ORDINARY, "Routine on data-only registrations."),
        19 to CauseInfo("ESM failure", Category.ORDINARY, "Session setup failed; usually an APN or provisioning issue."),
        20 to CauseInfo("MAC failure", Category.NOTABLE,
            "The phone rejected the network's authentication token. Expected when a network cannot prove it holds the SIM key."),
        21 to CauseInfo("Synch failure", Category.ORDINARY,
            "Authentication sequence number out of step; resynchronises automatically."),
        22 to CauseInfo("Congestion", Category.ORDINARY, "The network is busy."),
        23 to CauseInfo("UE security capabilities mismatch", Category.NOTABLE,
            "The security capabilities echoed back by the network differ from what the phone sent: the signature of a bidding-down attempt, or a network fault."),
        24 to CauseInfo("Security mode rejected, unspecified", Category.NOTABLE,
            "The phone refused the security algorithms the network selected."),
        25 to CauseInfo("Not authorized for this CSG", Category.ORDINARY, "Closed subscriber group (femtocell) restriction."),
        26 to CauseInfo("Non-EPS/non-5G authentication unacceptable", Category.NOTABLE,
            "The phone refused a weaker (2G-style) authentication offered by the network."),
        27 to CauseInfo("N1 mode not allowed", Category.NOTABLE,
            "Makes the phone give up on 5G and fall back to LTE or older."),
        31 to CauseInfo("Redirection to 5GCN/EPC required", Category.ORDINARY, "Core-network steering."),
        35 to CauseInfo("Requested service option not authorized in this PLMN", Category.ORDINARY, "Subscription restriction."),
        39 to CauseInfo("CS service temporarily not available", Category.ORDINARY, "Transient."),
        40 to CauseInfo("No EPS bearer context activated", Category.ORDINARY, "Routine session state."),
        42 to CauseInfo("Severe network failure", Category.ORDINARY, "Core-network fault."),
        62 to CauseInfo("No network slices available", Category.ORDINARY, "5G slice subscription issue."),
        65 to CauseInfo("Maximum number of PDU sessions reached", Category.ORDINARY, "Routine session limit."),
        71 to CauseInfo("ngKSI already in use", Category.ORDINARY, "Key-set bookkeeping; resolves automatically."),
        72 to CauseInfo("Non-3GPP access to 5GCN not allowed", Category.ORDINARY, "Subscription restriction."),
        73 to CauseInfo("Serving network not authorized", Category.NOTABLE,
            "The home network refused to authorise the network the phone is talking to."),
        74 to CauseInfo("Temporarily not authorized for this SNPN", Category.ORDINARY, "Private-network restriction."),
        75 to CauseInfo("Permanently not authorized for this SNPN", Category.ORDINARY, "Private-network restriction.")
    )

    /** Causes that carry different meaning when the *home* network sends them. */
    private val ROAMING_ONLY_CAUSES = setOf(11, 13, 14)

    fun causeName(causeCode: Int): String = CAUSES[causeCode]?.name ?: when (causeCode) {
        in 95..111 -> "Protocol error (#$causeCode)"
        else -> "Cause #$causeCode"
    }

    /**
     * @param causeCode NAS cause from `onRegistrationFailed` (may be 0 / negative / Int.MAX_VALUE when unknown)
     * @param isHomePlmn the rejecting PLMN is the SIM's own network
     * @param corroborated another cellular anomaly (downgrade, unknown cell, modem security event)
     *        was seen in the last few minutes
     * @param repeatCount how many times this same cause was seen inside the caller's repeat window (>= 1)
     * @param registration the phone's own registration state around the reject; see
     *        [explainedByNoRegistration]. The default (unknown) changes nothing.
     */
    fun classify(
        causeCode: Int,
        isHomePlmn: Boolean,
        corroborated: Boolean,
        repeatCount: Int = 1,
        registration: ModemSecurityEvents.RegistrationContext = ModemSecurityEvents.RegistrationContext.UNKNOWN
    ): Assessment {
        val info = CAUSES[causeCode]
        val name = causeName(causeCode)

        if (info == null) {
            // Unknown, protocol-error and vendor causes: record nothing rather than guess.
            return Assessment(causeCode, name, Category.ORDINARY, null,
                "Unclassified or transient cause; not treated as an indicator.")
        }

        var category = info.category
        var rationale = info.rationale

        // "PLMN not allowed" style causes are routine from a foreign network, but the
        // subscriber's own network telling its own SIM it is not allowed is not.
        if (causeCode in ROAMING_ONLY_CAUSES && isHomePlmn) {
            category = Category.NOTABLE
            rationale = "The SIM's own network reported a roaming-style restriction, which a home network should not do for a working SIM."
        }

        val severity: ThreatLevel? = when (category) {
            Category.ORDINARY -> null
            Category.NOTABLE -> when {
                corroborated -> ThreatLevel.MEDIUM
                else -> ThreatLevel.LOW
            }
            Category.SUSPICIOUS -> when {
                corroborated -> ThreatLevel.HIGH
                // A working SIM being told it is illegal by its own network, or the same
                // denial arriving again, is rare enough to surface on its own.
                isHomePlmn || repeatCount >= 2 -> ThreatLevel.MEDIUM
                // From a foreign network this is most often an ordinary roaming refusal.
                else -> ThreatLevel.LOW
            }
        }

        // Precision rule (v0.0.5/v0.0.6 test drives: a SIM the carrier refuses on cellular,
        // emergency-only on every tower while registered over WiFi calling, raised
        // "Suspicious Network Reject" MEDIUM again and again, armed the 2G lockout and
        // corroborated other findings). The severities above are written for the published
        // attack: a phone WITH service is told its subscription is not allowed and falls off
        // LTE/5G. A phone that has had no cellular registration for the whole window cannot
        // be pushed off anything, and a subscription / area refusal is exactly what a real
        // network answers to such a SIM on every attempt, so home network and repeats are no
        // evidence there. The reject is still recorded, at LOW.
        // Unchanged (see TelephonyRejectCausesTest): any reject to a phone that had normal
        // cellular service inside the window, unknown registration state, causes outside the
        // subscription / area set (#9, #20, #23, #26, ...), and any reject that lines up with
        // an anomaly that is neither a reject nor an identifier disclosure (cipher, downgrade,
        // unknown cell: what a catcher adds on top of the reject).
        if (severity != null && severity.severity > ThreatLevel.LOW.severity &&
            !registration.corroboratedBesidesReject && explainedByNoRegistration(causeCode, registration)
        ) {
            return Assessment(causeCode, name, category, ThreatLevel.LOW,
                "$rationale The phone had no cellular registration before this reject " +
                    "(emergency calls only / no service), which is what a network answers to a SIM it does not serve.")
        }

        return Assessment(causeCode, name, category, severity, rationale)
    }

    /**
     * True when a reject is explained by the phone's own state rather than by an attack on a
     * working registration: the phone had NO normal cellular registration in the window
     * (emergency only, out of service, or registered over WiFi calling / IWLAN only) and the
     * cause refuses the subscription or the area
     * ([ModemSecurityEvents.SUBSCRIPTION_OR_AREA_REJECT_CAUSES]). Unknown registration state
     * (null) never explains anything.
     */
    fun explainedByNoRegistration(causeCode: Int, registration: ModemSecurityEvents.RegistrationContext): Boolean =
        registration.registeredRecently == false &&
            causeCode in ModemSecurityEvents.SUBSCRIPTION_OR_AREA_REJECT_CAUSES

    /** NAS domain bitmask from `NetworkRegistrationInfo.DOMAIN_*` to text. */
    fun domainName(domain: Int): String = when (domain) {
        1 -> "CS"
        2 -> "PS"
        3 -> "CS+PS"
        else -> "unknown"
    }
}
