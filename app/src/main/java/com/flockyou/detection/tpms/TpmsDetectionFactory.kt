package com.flockyou.detection.tpms

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DetectionSource
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.model.rssiToSignalStrength

/**
 * Enriched data of a TPMS following detection for the LLM prompts and the detail sheet
 * ([com.flockyou.ai.EnrichedDetectorData.TpmsFollowing]).
 */
data class TpmsFollowingAnalysis(
    val sensorId: String,
    val protocol: String,
    val frequencyHz: Long,
    val firstSeen: Long,
    val lastSeen: Long,
    val sightings: Int,
    val distinctLocations: Int,
    val episodes: Int,
    val days: Int,
    val score: Int,
    val ownVehicleCandidate: Boolean,
    val lastRssi: Int,
    val lastPressureKpa: Double?,
    val lastTemperatureC: Double?,
    val reasons: List<String>
) {
    val observedMinutes: Long get() = (lastSeen - firstSeen).coerceAtLeast(0) / 60_000

    /** Section for the verbose prompts. Contains only numbers and app-generated text. */
    fun toPromptSection(): String = buildString {
        appendLine()
        appendLine("=== ENRICHED TPMS FOLLOWING DATA ===")
        appendLine("SOURCE: tyre pressure sensor frames (315/433 MHz) received by a Flipper Zero.")
        appendLine("A tyre sensor broadcasts a fixed, unencrypted ID. The same ID at several places means the same vehicle was near the user at each of them.")
        appendLine("Sensor ID: $sensorId (${TpmsFormat.frequency(frequencyHz)})")
        appendLine("Sightings: $sightings over $observedMinutes min")
        appendLine("Distinct places (at least 500 m apart): $distinctLocations")
        appendLine("Separate encounters: $episodes, on $days day(s)")
        appendLine("Following score: $score/100")
        lastPressureKpa?.let { appendLine("Tyre pressure: ${TpmsFormat.pressure(it)}") }
        if (ownVehicleCandidate) {
            appendLine("OWN VEHICLE POSSIBLE: the sensor was heard when the user set off and the user's own sensors are not yet known. It may belong to the vehicle the user is in.")
        }
        appendLine("LIMITS: reception range is roughly 10-40 m; sensors transmit only every 30-90 s while moving; a vehicle has four sensors with unrelated IDs; a commuter on the same route produces the same pattern.")
        appendLine("Evidence:")
        if (reasons.isEmpty()) appendLine("- None") else reasons.forEach { appendLine("- $it") }
    }

    fun toCompactSection(): String =
        "TPMS:id=$sensorId,seen=${sightings}x${distinctLocations}loc,enc=$episodes,days=$days,score=$score" +
            if (ownVehicleCandidate) ",own=possible" else ""
}

internal object TpmsFormat {
    fun frequency(hz: Long): String = "%.2f MHz".format(hz / 1_000_000.0)

    fun pressure(kpa: Double): String = "%.0f kPa (%.1f psi)".format(kpa, kpa / 6.894757)
}

/** Builds the Room rows and enriched data for TPMS events. No Android dependencies. */
object TpmsDetectionFactory {

    // Row keys (Detection.macAddress). The repository's fallback matching hashes the first
    // eight characters of this field together with type, protocol and manufacturer
    // (DetectionDeduplicator composite key), so the sensor ID comes first: two sensors must
    // never share a prefix, or the second one's detection would be merged into the first's.

    /** Row of a following sensor: one row per sensor. */
    fun followingKey(sensorId: String) = "${sensorId}_tpms"

    private const val DAY_MS = 24 * 60 * 60_000L

    /** One aggregate row per day for vehicles that merely passed. */
    fun passingKey(timestamp: Long) = "passing_tpms_${timestamp / DAY_MS}"

    fun learnedKey(sensorId: String) = "${sensorId}_tpms_learned"

    fun following(
        record: TpmsSensorRecord,
        assessment: TpmsFollowingAssessment,
        latitude: Double?,
        longitude: Double?,
        testMode: Boolean = false
    ): Detection = Detection(
        timestamp = record.lastSeen,
        protocol = DetectionProtocol.RF,
        detectionMethod = DetectionMethod.RF_TPMS_FOLLOWING,
        deviceType = DeviceType.VEHICLE_TPMS,
        deviceName = if (assessment.ownVehicleCandidate) {
            "Tyre sensor ${record.sensorId} travelling with you (your vehicle?)"
        } else {
            "Vehicle tyre sensor ${record.sensorId} following"
        },
        macAddress = followingKey(record.sensorId) + suffix(testMode),
        rssi = record.lastRssi,
        signalStrength = rssiToSignalStrength(record.lastRssi),
        latitude = latitude,
        longitude = longitude,
        threatLevel = assessment.threatLevel,
        threatScore = assessment.score,
        manufacturer = record.protocol,
        matchedPatterns = patterns(testMode, "TPMS_FOLLOWING", assessment.reasons),
        rawData = rawData(record) +
            ",places:${assessment.distinctLocations},encounters:${assessment.episodes},days:${assessment.days}",
        seenCount = record.sightingCount,
        lastSeenTimestamp = record.lastSeen,
        detectionSource = DetectionSource.FLIPPER_SUBGHZ
    )

    /**
     * The aggregate row for passing vehicles. Every new foreign sensor upserts the same
     * row (same key for the day), so history gets one INFO entry whose seen-count is the
     * number of vehicles' sensors heard, not one entry per car.
     */
    fun passing(record: TpmsSensorRecord, testMode: Boolean = false): Detection = Detection(
        timestamp = record.lastSeen,
        protocol = DetectionProtocol.RF,
        detectionMethod = DetectionMethod.RF_TPMS_SIGHTING,
        deviceType = DeviceType.VEHICLE_TPMS,
        deviceName = "Passing vehicles (tyre sensors)",
        macAddress = passingKey(record.lastSeen) + suffix(testMode),
        rssi = record.lastRssi,
        signalStrength = rssiToSignalStrength(record.lastRssi),
        // No position: the row stands for many vehicles at many places. It also keeps the
        // repository's same-type-within-10-m matching from merging a following sensor's
        // detection into this aggregate.
        threatLevel = ThreatLevel.INFO,
        threatScore = 5,
        matchedPatterns = patterns(testMode, "TPMS_SIGHTING", listOf("Tyre sensors of nearby vehicles, each seen at one place only")),
        rawData = "latest_" + rawData(record),
        lastSeenTimestamp = record.lastSeen,
        detectionSource = DetectionSource.FLIPPER_SUBGHZ
    )

    /** Audit row written when a sensor is learned as the user's own vehicle. */
    fun learned(sensorId: String, timestamp: Long): Detection = Detection(
        timestamp = timestamp,
        protocol = DetectionProtocol.RF,
        detectionMethod = DetectionMethod.RF_TPMS_SIGHTING,
        deviceType = DeviceType.VEHICLE_TPMS,
        deviceName = "Tyre sensor $sensorId learned as your vehicle",
        macAddress = learnedKey(sensorId),
        rssi = 0,
        signalStrength = rssiToSignalStrength(-100),
        threatLevel = ThreatLevel.INFO,
        threatScore = 0,
        matchedPatterns = "Heard at the start of several trips from different places. " +
            "It will no longer be reported. If it is not yours: Flipper tab > Tyre sensors > Not mine",
        rawData = "sensor_id:$sensorId",
        lastSeenTimestamp = timestamp,
        detectionSource = DetectionSource.FLIPPER_SUBGHZ
    )

    fun analysis(record: TpmsSensorRecord, assessment: TpmsFollowingAssessment) = TpmsFollowingAnalysis(
        sensorId = record.sensorId,
        protocol = record.protocol,
        frequencyHz = record.frequencyHz,
        firstSeen = record.firstSeen,
        lastSeen = record.lastSeen,
        sightings = record.sightingCount,
        distinctLocations = assessment.distinctLocations,
        episodes = assessment.episodes,
        days = assessment.days,
        score = assessment.score,
        ownVehicleCandidate = assessment.ownVehicleCandidate,
        lastRssi = record.lastRssi,
        lastPressureKpa = record.lastPressureKpa,
        lastTemperatureC = record.lastTemperatureC,
        reasons = assessment.reasons
    )

    private fun suffix(testMode: Boolean) = if (testMode) "_test" else ""

    private fun patterns(testMode: Boolean, tag: String, reasons: List<String>): String =
        if (testMode) "[TEST_MODE,$tag]" else reasons.joinToString(", ")

    private fun rawData(r: TpmsSensorRecord): String = buildString {
        append("sensor_id:${r.sensorId},protocol_name:${r.protocol},frequency:${r.frequencyHz}")
        r.lastPressureKpa?.let { append(",pressure_kpa:%.0f".format(it)) }
        r.lastTemperatureC?.let { append(",temperature_c:%.0f".format(it)) }
        append(",sightings:${r.sightingCount}")
    }
}
