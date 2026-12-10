package com.flockyou.sweep

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DetectionSource
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.google.gson.Gson
import java.util.Locale

/**
 * Builds the [Detection] rows the user can save from the Bug Sweep tool.
 *
 * These are manual notes, not automatic detections: they use the existing table (no schema
 * change), are tagged [DetectionSource.MANUAL_SWEEP] and `[MANUAL_SWEEP]` in
 * `matchedPatterns`, and carry modest threat levels because the phone cannot tell what the
 * object is. There is no radio signal, so `rssi` is 0 / [SignalStrength.UNKNOWN]. The
 * protocol column has no "manual" value; RF is used as the closest existing bucket.
 */
object SweepFindings {

    const val MANUAL_TAG = "[MANUAL_SWEEP]"
    private const val MAX_NOTE_LENGTH = 500

    fun magnetic(
        peakUt: Float,
        baselineUt: Float,
        note: String?,
        latitude: Double?,
        longitude: Double?,
        now: Long = System.currentTimeMillis()
    ): Detection {
        // A mounting magnet reads tens of uT and more at contact; small readings are
        // usually ordinary ferrous mass.
        val strong = peakUt >= 40f
        return Detection(
            timestamp = now,
            lastSeenTimestamp = now,
            protocol = DetectionProtocol.RF,
            detectionMethod = DetectionMethod.MANUAL_MAGNETIC_SWEEP,
            deviceType = DeviceType.UNKNOWN_SURVEILLANCE,
            deviceName = "Magnetic anomaly (manual sweep)",
            rssi = 0,
            signalStrength = SignalStrength.UNKNOWN,
            latitude = latitude,
            longitude = longitude,
            threatLevel = if (strong) ThreatLevel.MEDIUM else ThreatLevel.LOW,
            threatScore = if (strong) 50 else 30,
            matchedPatterns = Gson().toJson(
                listOf(
                    MANUAL_TAG,
                    String.format(
                        Locale.US,
                        "Magnetometer sweep: peak deviation %.0f uT over a %.0f uT baseline",
                        peakUt, baselineUt
                    )
                )
            ),
            detectionSource = DetectionSource.MANUAL_SWEEP,
            userNote = cleanNote(note)
        )
    }

    fun infrared(
        spotCount: Int,
        frontCamera: Boolean,
        note: String?,
        latitude: Double?,
        longitude: Double?,
        now: Long = System.currentTimeMillis()
    ): Detection = Detection(
        timestamp = now,
        lastSeenTimestamp = now,
        protocol = DetectionProtocol.RF,
        detectionMethod = DetectionMethod.MANUAL_IR_SWEEP,
        deviceType = DeviceType.HIDDEN_CAMERA,
        deviceName = "Infrared source (manual sweep)",
        rssi = 0,
        signalStrength = SignalStrength.UNKNOWN,
        latitude = latitude,
        longitude = longitude,
        threatLevel = ThreatLevel.MEDIUM,
        threatScore = 50,
        matchedPatterns = Gson().toJson(
            listOf(
                MANUAL_TAG,
                "IR spotter: $spotCount point source(s) highlighted with the " +
                    (if (frontCamera) "front" else "back") + " camera when saved"
            )
        ),
        detectionSource = DetectionSource.MANUAL_SWEEP,
        userNote = cleanNote(note)
    )

    internal fun cleanNote(note: String?): String? =
        note?.trim()?.take(MAX_NOTE_LENGTH)?.takeIf { it.isNotEmpty() }
}
