package com.flockyou.ui.components

import androidx.compose.runtime.Immutable
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DetectionSource
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.cellularDbmToSignalStrength
import com.flockyou.data.model.rssiToSignalStrength

/**
 * What the UI says about a detection's signal: the number (if there is a real one) and the
 * category that belongs to that number.
 *
 * The category is always derived here from the value on screen. The stored
 * `Detection.signalStrength` is written when the row is created and is not refreshed when a
 * re-sighting updates `rssi`, which is how a card came to read "-44 dBm (Very Weak)".
 *
 * @property valueText the measurement with its unit ("-44 dBm", "38 dB-Hz"), or null when there is none
 * @property strength category for colour and icon; [SignalStrength.UNKNOWN] when there is no category
 */
@Immutable
data class SignalReading(
    val valueText: String?,
    val strength: SignalStrength
) {
    /** True when neither a value nor a category is known. */
    val isUnknown: Boolean get() = valueText == null && strength == SignalStrength.UNKNOWN

    /** "-44 dBm (Excellent)", "38 dB-Hz", "Good", or "Unknown". Never a number next to "Unknown". */
    val label: String
        get() = when {
            valueText != null && strength != SignalStrength.UNKNOWN -> "$valueText (${strength.displayName})"
            valueText != null -> valueText
            else -> strength.displayName
        }

    /** The value alone for dense rows, "Unknown" when there is none. */
    val shortLabel: String get() = valueText ?: strength.displayName

    companion object {
        val UNKNOWN = SignalReading(valueText = null, strength = SignalStrength.UNKNOWN)
    }
}

/** The signal reading of this detection; see [signalReading]. */
fun Detection.signalReading(): SignalReading =
    signalReading(protocol, rssi, signalStrength, detectionSource)

/**
 * Maps a stored signal value to what can honestly be shown, per protocol.
 *
 * - A missing measurement is stored as 0 by several producers (and positive values are not
 *   possible for a received dBm level), so 0 and above is unknown for the dBm protocols.
 * - WiFi / Bluetooth LE: dBm, categories from [rssiToSignalStrength].
 * - Cellular: dBm, categories from [cellularDbmToSignalStrength] (cellular levels are far
 *   lower than WiFi ones: -95 dBm is a usable LTE signal, not a "very weak" one). Modem-level
 *   findings ([DetectionSource.SHANNON_SDM]) carry a filler value and no measurement.
 * - Satellite (NTN): Android reports a 0-4 level, not dBm. The stored number is derived from
 *   that level, or a filler when the level is missing, so only the category is shown.
 * - GNSS: the stored value is the average C/N0 in dB-Hz, a positive number.
 * - Audio: the stored value is the beacon amplitude in dB.
 *
 * A producer that stored [SignalStrength.UNKNOWN] is saying the number is a filler; that is
 * respected for every protocol.
 */
fun signalReading(
    protocol: DetectionProtocol,
    rssi: Int,
    storedStrength: SignalStrength? = null,
    source: DetectionSource = DetectionSource.UNKNOWN
): SignalReading {
    if (storedStrength == SignalStrength.UNKNOWN) return SignalReading.UNKNOWN
    return when (protocol) {
        DetectionProtocol.SATELLITE ->
            SignalReading(valueText = null, strength = storedStrength ?: SignalStrength.UNKNOWN)

        DetectionProtocol.GNSS ->
            if (rssi in 1..MAX_PLAUSIBLE_CN0_DBHZ) SignalReading("$rssi dB-Hz", SignalStrength.UNKNOWN)
            else SignalReading.UNKNOWN

        DetectionProtocol.AUDIO ->
            if (rssi in MIN_PLAUSIBLE_DBM..-1) SignalReading("$rssi dB", SignalStrength.UNKNOWN)
            else SignalReading.UNKNOWN

        DetectionProtocol.CELLULAR -> when {
            source == DetectionSource.SHANNON_SDM -> SignalReading.UNKNOWN
            !isMeasuredDbm(rssi) -> SignalReading.UNKNOWN
            else -> SignalReading("$rssi dBm", cellularDbmToSignalStrength(rssi))
        }

        DetectionProtocol.WIFI ->
            if (rssi in WIFI_MEASURED_DBM) SignalReading("$rssi dBm", rssiToSignalStrength(rssi))
            else SignalReading.UNKNOWN

        else ->
            if (isMeasuredDbm(rssi)) SignalReading("$rssi dBm", rssiToSignalStrength(rssi))
            else SignalReading.UNKNOWN
    }
}

/**
 * The received level in dBm when this detection has a real one, else null. Use this, never
 * the bare `rssi`, for anything that reads the value as "close" or "strong": a missing
 * reading is stored as 0, and 0 > -50 would make an unmeasured device the closest one.
 */
fun Detection.measuredDbm(): Int? {
    val reading = signalReading()
    return if (reading.valueText != null && reading.strength != SignalStrength.UNKNOWN) rssi else null
}

/**
 * Convention shared with the WiFi detectors: a WiFi RSSI is a measurement only when it is
 * non-zero and between -120 and -10 dBm; a missing reading is stored as 0 with
 * [SignalStrength.UNKNOWN].
 */
private val WIFI_MEASURED_DBM = -120..-10

/** A received power level is negative; 0, positive values and absurdly low ones are fillers. */
private fun isMeasuredDbm(rssi: Int): Boolean = rssi in MIN_PLAUSIBLE_DBM..-1

private const val MIN_PLAUSIBLE_DBM = -150
private const val MAX_PLAUSIBLE_CN0_DBHZ = 70
