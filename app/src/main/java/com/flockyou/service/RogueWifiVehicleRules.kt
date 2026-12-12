package com.flockyou.service

import com.flockyou.baseline.PlaceBaselinePolicy
import com.flockyou.data.model.DetectionPattern
import com.flockyou.data.model.DetectionPatterns
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.PatternType

/**
 * What separates a fleet / surveillance vehicle's WiFi from a consumer router, car hotspot or
 * phone hotspot. Shared by the surveillance-van check in [RogueWifiMonitor] and the fleet OUI
 * match in [com.flockyou.detection.handler.WifiDetectionHandler].
 *
 * ## Strong and weak indicators
 * - **Strong, on its own**: a fleet-router vendor default SSID (Sierra Wireless MP70 / RV50 /
 *   AirLink, Cradlepoint IBR / ES450). Those names come from the router's factory config and
 *   consumer devices do not use them.
 * - **Weak, on its own**: a bland numbered vehicle name ("unit12", "Car-1234", "tech0042").
 *   Bland names are what a real operation would choose, which is why the patterns exist, but
 *   they are also what car makers and people give their in-car hotspots. A real drive got
 *   "SURVEILLANCE VAN 85" from one such name on a randomized MAC seen once.
 * - **Weak, on its own**: a fleet-router vendor OUI (Sierra Wireless, Cradlepoint, Digi,
 *   CalAmp...). The same routers run point-of-sale, kiosks, ATMs, signage, buses and food
 *   trucks, so a vendor alone does not identify a police or surveillance vehicle. A real drive
 *   got "FLEET VEHICLE HIGH/85" from a Cradlepoint OUI with a hidden SSID.
 *
 * ## Corroboration
 * A weak indicator keeps its old high score when one of these is also present:
 * - the other weak indicator (fleet-router OUI together with a vehicle-style SSID);
 * - the access point moved: it was seen at points at least [MOBILE_MIN_SPREAD_M] apart. The
 *   phone places a network at its own position, and no fixed access point is heard over that
 *   distance, so the router is travelling with the user (a vehicle).
 * Without corroboration the match is still recorded, at LOW, with the reason in its patterns,
 * so the user can see it and a later corroborated sighting escalates the stored row.
 */
object VehicleWifiRules {

    /** Fleet-router vendor default SSIDs: strong on their own. */
    val FLEET_ROUTER_DEFAULT_SSID_PATTERNS = listOf(
        Regex("(?i)^mp70[-_]?[0-9a-f]+$"),              // Sierra Wireless MP70 fleet router
        Regex("(?i)^ibr[-_]?[0-9]+.*"),                  // Cradlepoint IBR series
        // Cradlepoint AER series, same factory format as IBR names seen on a drive
        // (like "IBR1100-1a2-5g"): model, three hex digits of the MAC, band
        Regex("(?i)^aer[0-9]{4}[a-z]?-[0-9a-f]{3}(-5g)?$"),
        Regex("(?i)^airlink[-_]?[0-9a-f]+$"),           // Sierra Wireless AirLink
        Regex("(?i)^cradlepoint[-_]?[0-9a-f]+$"),       // Cradlepoint default SSID
        Regex("(?i)^rv50[-_]?[0-9a-f]+$"),              // Sierra Wireless RV50 LTE gateway
        Regex("(?i)^es450[-_]?[0-9a-f]+$")              // Cradlepoint ES450
    )

    /** Bland numbered vehicle / unit names: weak on their own (also consumer car hotspots). */
    val GENERIC_VEHICLE_SSID_PATTERNS = listOf(
        // Format: "unit123", "vehicle-42", "van001" - boring names used in real ops
        Regex("(?i)^(van|unit|car|truck)[-_]?[0-9]{2,4}$"),
        Regex("(?i)^(vehicle|veh)[-_]?[0-9]{2,4}$"),
        Regex("(?i)^fleet[-_]?[0-9]{1,4}$"),
        // Mobile command center patterns (events, not random suburbs)
        Regex("(?i)^mobile[-_]?(command|unit)[-_]?[0-9]+$"),
        Regex("(?i)^field[-_]?unit[-_]?[0-9]+$"),
        // Contractor/utility cover patterns (vans disguised as utilities)
        Regex("(?i)^(service|utility|maint)[-_]?[0-9]{3,5}$"),
        Regex("(?i)^tech[-_]?[0-9]{3,5}$")
    )

    /** Seen at points this far apart: the access point travelled (see class doc). */
    const val MOBILE_MIN_SPREAD_M = 1000.0

    /** Score of a fleet-router OUI with nothing else (LOW band). */
    const val FLEET_OUI_ONLY_SCORE = 40

    /** Score of a generic vehicle SSID with nothing else (LOW band). */
    const val GENERIC_VEHICLE_SSID_ONLY_SCORE = 35

    /** Same, on a randomized (locally administered) MAC: phone hotspots, not fleet routers. */
    const val GENERIC_VEHICLE_SSID_RANDOMIZED_MAC_SCORE = 30

    fun isFleetRouterDefaultSsid(ssid: String): Boolean =
        FLEET_ROUTER_DEFAULT_SSID_PATTERNS.any { it.matches(ssid) }

    fun isGenericVehicleSsid(ssid: String): Boolean =
        GENERIC_VEHICLE_SSID_PATTERNS.any { it.matches(ssid) }

    fun isVehicleSsid(ssid: String): Boolean = isFleetRouterDefaultSsid(ssid) || isGenericVehicleSsid(ssid)

    /** True when the BSSID's OUI is a fleet-router vendor in the identity tables. */
    fun isFleetRouterOui(bssid: String): Boolean =
        DetectionPatterns.matchMacPrefix(bssid)?.deviceType == DeviceType.FLEET_VEHICLE

    /** Locally administered (randomized) address: phones and hotspots, not burned-in router MACs. */
    fun isRandomizedMac(bssid: String): Boolean =
        BssidSiblings.octets(bssid)?.let { BssidSiblings.isLocallyAdministered(it[0]) } ?: false

    /**
     * Approximate diameter (metres) of a set of points: farthest point from the first, then
     * farthest from that one. At least half the true diameter, linear in the number of points.
     */
    fun spreadMeters(points: List<Pair<Double, Double>>): Double {
        if (points.size < 2) return 0.0
        fun farthestFrom(p: Pair<Double, Double>): Pair<Pair<Double, Double>, Double> {
            var best = p
            var bestD = 0.0
            for (q in points) {
                val d = PlaceBaselinePolicy.distanceMeters(p.first, p.second, q.first, q.second)
                if (d > bestD) { bestD = d; best = q }
            }
            return best to bestD
        }
        val (far, _) = farthestFrom(points.first())
        return farthestFrom(far).second
    }

    /** Result of the surveillance-van SSID check. */
    data class VanVerdict(
        /** True: more than a bland name (vendor default SSID, or a name plus MAC / movement). */
        val corroborated: Boolean,
        /** Explicit score for an uncorroborated match; null uses the anomaly type's base score. */
        val threatScore: Int?,
        val factors: List<String>,
        /**
         * True when something besides the network name supports it: a fleet-router vendor MAC
         * or movement with the user. Only then is the report HIGH and notified. A vendor
         * default SSID alone is MEDIUM: the same routers sit in shops, buses and kiosks.
         */
        val supportedBeyondName: Boolean = false
    )

    /**
     * Surveillance-van verdict for an SSID that matched a vehicle pattern, or null when it did
     * not match. [spreadMeters] is how far apart the network has been seen ([spreadMeters]).
     */
    fun surveillanceVanVerdict(ssid: String, bssid: String, spreadMeters: Double): VanVerdict? {
        // Reported as a police / emergency vehicle instead (emergencyVehicleVerdict)
        if (isVehicleRouterOnVendorMac(ssid, bssid)) return null
        val strong = isFleetRouterDefaultSsid(ssid)
        if (!strong && !isGenericVehicleSsid(ssid)) return null

        val factors = mutableListOf<String>()
        val fleetOui = isFleetRouterOui(bssid)
        val mobile = spreadMeters >= MOBILE_MIN_SPREAD_M
        factors += if (strong) "SSID matches fleet router default name" else "SSID matches generic vehicle naming"
        if (fleetOui) factors += "Fleet router vendor MAC (${DetectionPatterns.matchMacPrefix(bssid)?.manufacturer})"
        if (mobile) factors += "Seen over ${spreadMeters.toInt()} m - travelling with you"
        if (strong || fleetOui || mobile) {
            return VanVerdict(
                corroborated = true, threatScore = null, factors = factors,
                supportedBeyondName = fleetOui || mobile
            )
        }

        val randomized = isRandomizedMac(bssid)
        factors += "Name only: car and phone hotspots use names like this too"
        if (randomized) factors += "Randomized MAC - typical of phone or car hotspots, not fleet routers"
        return VanVerdict(
            corroborated = false,
            threatScore = if (randomized) GENERIC_VEHICLE_SSID_RANDOMIZED_MAC_SCORE else GENERIC_VEHICLE_SSID_ONLY_SCORE,
            factors = factors
        )
    }

    /**
     * Police / fire / EMS agency names and in-vehicle system names (AVL = automatic vehicle
     * location, MDT / MDC = mobile data terminal / computer). Agencies name their vehicle
     * routers this way; a drive past fire and EMS vehicles recorded names of this kind (such as
     * "CALFIRE_AVL") on Cradlepoint routers, which the vendor-only rule stored at LOW with no
     * alert.
     * Tokens are matched whole (delimited by `_`, `-` or a space) so "SYSTEMS" is not "EMS".
     */
    val EMERGENCY_AGENCY_SSID_PATTERNS = listOf(
        Regex("(?i)^cal[-_ ]?fire([-_ ].*)?$"),
        Regex("(?i)(^|.*[-_ ])(ems|avl|mdt|mdc)([-_ ].*|[0-9]{1,4})?$"),
        Regex("(?i)(^|.*[-_ ])(police|sheriff|trooper|ambulance|paramedic|medic[-_ ]?[0-9]{1,4})([-_ ].*)?$"),
        Regex("(?i)(^|.*[-_ ])(fire|rescue)[-_ ]?(dept|department|rescue|engine|truck|ladder|medic|chief|battalion)([-_ ]?[0-9]{1,4})?$"),
        Regex("(?i)(^|.*[-_ ])(pd|fd|chp)[-_ ]?(unit|car|veh|patrol|k9)?[-_ ]?[0-9]{1,4}$")
    )

    /**
     * Factory SSIDs of the fleet routers their makers sell for vehicles: Cradlepoint IBR900,
     * IBR1100 / IBR1150, IBR1700 and R1900 (the "mobile" / in-vehicle line; IBR200 / IBR600 are
     * the fixed IoT line and are not listed) and the Sierra Wireless AirLink MP70 (vehicle
     * router; the RV50 is the industrial gateway). Police, fire, EMS and transit fleets are
     * the main users. Format on Cradlepoint: model, three hex digits of the MAC, optional band.
     */
    val VEHICLE_GRADE_ROUTER_SSID_PATTERNS = listOf(
        Regex("(?i)^ibr(9|11|17)[0-9]{2}[a-z]?-[0-9a-f]{3}(-5g)?$"),
        Regex("(?i)^r19[0-9]{2}-[0-9a-f]{3}(-5g)?$"),
        Regex("(?i)^mp70[-_]?[0-9a-f]+$")
    )

    /** Vehicle-grade router default SSID on its maker's MAC, no agency name (HIGH band). */
    const val VEHICLE_ROUTER_SCORE = 70

    fun isVehicleGradeRouterSsid(ssid: String): Boolean =
        VEHICLE_GRADE_ROUTER_SSID_PATTERNS.any { it.matches(ssid) }

    /** A vehicle-grade router's factory SSID on a fleet-router vendor MAC: a vehicle is here. */
    fun isVehicleRouterOnVendorMac(ssid: String, bssid: String): Boolean =
        isVehicleGradeRouterSsid(ssid) && isFleetRouterOui(bssid)

    /** Agency SSID backed by a fleet-router vendor MAC or by movement (HIGH band: alerts). */
    const val EMERGENCY_VEHICLE_CORROBORATED_SCORE = 75

    /** Agency SSID alone on a burned-in MAC (MEDIUM band): could be a station or a joke name. */
    const val EMERGENCY_VEHICLE_NAME_ONLY_SCORE = 50

    /** Agency SSID alone on a randomized MAC (LOW band): a phone hotspot, not a vehicle router. */
    const val EMERGENCY_VEHICLE_RANDOMIZED_MAC_SCORE = 35

    fun isEmergencyAgencySsid(ssid: String): Boolean =
        ssid.isNotEmpty() && EMERGENCY_AGENCY_SSID_PATTERNS.any { it.matches(ssid) }

    /** Result of the police / emergency vehicle SSID check. */
    data class EmergencyVehicleVerdict(
        val corroborated: Boolean,
        val threatScore: Int,
        val factors: List<String>,
        /** True when an agency name was seen; false for a vehicle router without one. */
        val agencyNamed: Boolean = true
    ) {
        /** The verdict in the shape the SSID pattern table uses, for the shared detection path. */
        fun toPattern(): DetectionPattern = DetectionPattern(
            type = PatternType.SSID_REGEX,
            pattern = "",
            deviceType = DeviceType.POLICE_VEHICLE,
            manufacturer = null,
            threatScore = threatScore,
            description = if (!agencyNamed) {
                "Fleet vehicle router nearby - the kind police, fire, EMS and transit vehicles carry"
            } else if (corroborated) {
                "Police / emergency vehicle nearby (agency-named vehicle router)"
            } else {
                "Possible police / emergency vehicle network (name only)"
            }
        )
    }

    /**
     * Police / emergency vehicle verdict for an SSID carrying an agency or in-vehicle system
     * name, or null when it carries none. Same corroboration rule as the rest of this file:
     * the name plus a fleet-router vendor MAC, or plus movement with the user, is reported in
     * the HIGH band; the name alone is recorded lower with the reason.
     */
    fun emergencyVehicleVerdict(ssid: String, bssid: String, spreadMeters: Double): EmergencyVehicleVerdict? {
        if (!isEmergencyAgencySsid(ssid)) {
            // No agency name, but a vehicle-grade router on its maker's MAC is a vehicle. Who
            // operates it is not known, and the description says so.
            if (!isVehicleRouterOnVendorMac(ssid, bssid)) return null
            return EmergencyVehicleVerdict(
                corroborated = true,
                threatScore = VEHICLE_ROUTER_SCORE,
                factors = listOf(
                    "Factory SSID of a vehicle-grade fleet router",
                    "Fleet router vendor MAC (${DetectionPatterns.matchMacPrefix(bssid)?.manufacturer})",
                    "Operator unknown: these routers are fitted to police, fire, EMS and transit vehicles"
                ),
                agencyNamed = false
            )
        }
        val factors = mutableListOf("SSID carries a police / fire / EMS agency or vehicle-system name")
        val fleetOui = isFleetRouterOui(bssid)
        val mobile = spreadMeters >= MOBILE_MIN_SPREAD_M
        if (fleetOui) factors += "Fleet router vendor MAC (${DetectionPatterns.matchMacPrefix(bssid)?.manufacturer})"
        if (mobile) factors += "Seen over ${spreadMeters.toInt()} m - travelling with you"
        if (fleetOui || mobile) return EmergencyVehicleVerdict(true, EMERGENCY_VEHICLE_CORROBORATED_SCORE, factors)

        val randomized = isRandomizedMac(bssid)
        factors += if (randomized) {
            "Name only, on a randomized MAC - typical of a phone hotspot, not a vehicle router"
        } else {
            "Name only: no fleet-router vendor MAC and not seen moving (could be a station or a joke name)"
        }
        return EmergencyVehicleVerdict(
            corroborated = false,
            threatScore = if (randomized) EMERGENCY_VEHICLE_RANDOMIZED_MAC_SCORE else EMERGENCY_VEHICLE_NAME_ONLY_SCORE,
            factors = factors
        )
    }

    /** Result of a fleet-router OUI match. */
    data class FleetOuiVerdict(val corroborated: Boolean, val threatScore: Int, val factors: List<String>)

    /**
     * Score for a fleet-router OUI match whose identity table score is [tableScore]: the table
     * score when corroborated by a vehicle SSID or by movement, otherwise [FLEET_OUI_ONLY_SCORE].
     */
    fun fleetOuiVerdict(tableScore: Int, ssid: String, spreadMeters: Double): FleetOuiVerdict {
        val factors = mutableListOf<String>()
        if (ssid.isNotEmpty() && isVehicleSsid(ssid)) factors += "Vehicle router SSID: $ssid"
        if (spreadMeters >= MOBILE_MIN_SPREAD_M) factors += "Seen over ${spreadMeters.toInt()} m - travelling with you"
        if (factors.isNotEmpty()) return FleetOuiVerdict(true, tableScore, factors)
        return FleetOuiVerdict(
            corroborated = false,
            threatScore = minOf(tableScore, FLEET_OUI_ONLY_SCORE),
            factors = listOf(
                "Vendor only: these routers also run shops, kiosks, buses and signage " +
                    "(no vehicle SSID, not seen moving)"
            )
        )
    }
}
