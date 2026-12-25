package com.flockyou.detection.handler

import com.flockyou.ai.BleAnalysisData
import com.flockyou.ai.BleDeviceCategory
import com.flockyou.ai.DescriptionGenerator
import com.flockyou.ai.ThreatAdvice
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DeviceType

/**
 * The readings behind a Bluetooth detection, for the detail screen and the analysis.
 *
 * They only describe what was measured. The false-positive estimate is the one the detection
 * gets without readings, so attaching them never makes a detection look more harmless.
 *
 * @param tracker following / proximity analysis, when the device is a consumer tracker
 * @param sightingCount how often the tracker was recorded
 * @param reasons the tracker's reasons as worded on the row (with the notes on held levels)
 * @param spam the aggregate analysis, when the detection is a BLE spam attack
 */
internal fun bleReadings(
    context: BleDetectionContext,
    detection: Detection,
    tracker: TrackerAnalysis? = null,
    sightingCount: Int = 0,
    reasons: List<String> = tracker?.suspicionReasons.orEmpty(),
    spam: BleSpamAnalysis? = null
): BleAnalysisData {
    val category = if (spam != null) BleDeviceCategory.BLE_SPAM else bleCategoryOf(detection.deviceType)
    return BleAnalysisData(
        deviceName = context.deviceName,
        macAddress = detection.macAddress ?: context.macAddress,
        manufacturer = detection.manufacturer,
        deviceCategory = category,
        rssi = context.rssi,
        advertisingRate = context.advertisingRate,
        isConnectable = context.isConnectable == true,
        txPowerLevel = null,
        // Walls, pockets and bodies change RSSI by tens of dB: a distance in metres would be a guess
        estimatedDistanceMeters = null,
        serviceUuids = context.serviceUuids.map { it.toString() },
        manufacturerIds = context.manufacturerData.keys.toList(),
        isTrackerDevice = tracker != null,
        trackerSightingCount = sightingCount,
        distinctLocationCount = tracker?.distinctLocationsCount ?: 0,
        isFollowingUser = tracker?.isFollowingUser ?: false,
        durationMinutes = tracker?.durationMinutes ?: 0L,
        averageRssi = tracker?.averageRssi ?: context.rssi,
        rssiVariance = tracker?.rssiVariance ?: 0.0,
        isPossessionSignal = tracker?.isPossessionSignal ?: false,
        suspicionScore = tracker?.suspicionScore ?: spam?.threatScore ?: 0,
        suspicionReasons = if (spam != null) spam.suspicionReasons else reasons,
        isBleSpam = spam != null,
        spamType = spam?.spamType,
        spamEventsCount = spam?.totalEvents ?: 0,
        spamEventsPerSecond = spam?.eventsPerSecond ?: 0f,
        falsePositiveLikelihood = DescriptionGenerator.estimateFalsePositiveLikelihood(detection, null).toFloat(),
        fpIndicators = emptyList(),
        isLikelyConsumerDevice = category == BleDeviceCategory.SMART_HOME || category == BleDeviceCategory.BEACON,
        // Not known here: the user's own devices are matched when a detection is shown or alerted
        isLikelyOwnDevice = false,
        isPassingBy = tracker?.isPassingBy ?: false
    )
}

internal fun bleCategoryOf(deviceType: DeviceType): BleDeviceCategory = when (deviceType) {
    DeviceType.AXON_POLICE_TECH, DeviceType.BODY_CAMERA, DeviceType.MOTOROLA_POLICE_TECH,
    DeviceType.POLICE_RADIO, DeviceType.POLICE_VEHICLE -> BleDeviceCategory.LAW_ENFORCEMENT

    DeviceType.BLUETOOTH_BEACON, DeviceType.RETAIL_TRACKER -> BleDeviceCategory.BEACON

    DeviceType.RING_DOORBELL, DeviceType.NEST_CAMERA, DeviceType.WYZE_CAMERA, DeviceType.ARLO_CAMERA,
    DeviceType.EUFY_CAMERA, DeviceType.BLINK_CAMERA, DeviceType.AMAZON_SIDEWALK, DeviceType.SIMPLISAFE_DEVICE,
    DeviceType.ADT_DEVICE, DeviceType.VIVINT_DEVICE -> BleDeviceCategory.SMART_HOME

    else -> when (ThreatAdvice.categoryOf(deviceType)) {
        ThreatAdvice.Category.TRACKER -> BleDeviceCategory.CONSUMER_TRACKER
        ThreatAdvice.Category.RECORDING,
        ThreatAdvice.Category.COMMS_INTERCEPTION,
        ThreatAdvice.Category.SIGNAL_DENIAL_OR_SPOOFING -> BleDeviceCategory.SURVEILLANCE
        ThreatAdvice.Category.DEVICE_FORENSICS -> BleDeviceCategory.FORENSICS
        ThreatAdvice.Category.ATTACK_TOOL -> BleDeviceCategory.HACKING_TOOL
        ThreatAdvice.Category.AWARENESS,
        ThreatAdvice.Category.UNCLASSIFIED -> BleDeviceCategory.UNKNOWN
    }
}

/** The result with basic signal readings, unless the check that made it attached its own. */
internal fun BleDetectionResult.withReadings(context: BleDetectionContext): BleDetectionResult =
    if (readings != null) this else copy(readings = bleReadings(context, detection))
