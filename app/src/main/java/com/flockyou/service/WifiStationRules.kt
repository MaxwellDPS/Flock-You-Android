package com.flockyou.service

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.MatchedPatterns
import com.flockyou.data.model.scoreToThreatLevel

/**
 * Rating of a WiFi client (station) heard in monitor mode whose only match is its vendor
 * address prefix.
 *
 * Detection-lowering change (MEDIUM -> LOW), justification: a station is a client, not an
 * access point, and a vendor prefix names the radio module, not the product. On the drive
 * audit of 2026-12-20 u-blox (cellular / GPS modules: telematics, vending, meters) and
 * Raspberry Pi addresses were stored as MEDIUM "unknown surveillance" from the prefix alone.
 * They stay stored and visible, at LOW ([VENDOR_ONLY_SCORE]). What still catches the real
 * thing: makers that build only surveillance or attack equipment keep their score
 * ([SINGLE_PURPOSE_TYPES]); Flock cameras heard as stations have their own detector
 * (FlockStationDetector); the same module seen as an access point with a matching name or
 * travelling with the user is rated by the access point checks.
 */
internal object WifiStationRules {

    /** Vendor-prefix-only station (LOW band). */
    const val VENDOR_ONLY_SCORE = 40

    /** Types whose maker builds nothing else, so the prefix identifies the equipment. */
    private val SINGLE_PURPOSE_TYPES = setOf(
        DeviceType.FLOCK_SAFETY_CAMERA, DeviceType.WIFI_PINEAPPLE, DeviceType.BODY_CAMERA,
        DeviceType.CELLEBRITE_FORENSICS, DeviceType.GRAYKEY_DEVICE, DeviceType.STINGRAY_IMSI
    )

    /** [detection] as stored for a station: vendor-only matches capped at [VENDOR_ONLY_SCORE]. */
    fun rate(detection: Detection): Detection {
        if (detection.detectionMethod != DetectionMethod.MAC_PREFIX) return detection
        if (detection.deviceType in SINGLE_PURPOSE_TYPES) return detection
        if (detection.threatScore <= VENDOR_ONLY_SCORE) return detection
        return detection.copy(
            threatScore = VENDOR_ONLY_SCORE,
            threatLevel = scoreToThreatLevel(VENDOR_ONLY_SCORE),
            matchedPatterns = MatchedPatterns.merge(
                detection.matchedPatterns,
                MatchedPatterns.toJson(listOf("Vendor prefix only, on a client device: the same radio modules are in many products"))
            )
        )
    }
}
