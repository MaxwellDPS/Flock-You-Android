package com.flockyou.scanner.flipper

import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.detection.framework.TrackerDatabase

/** What one Sub-GHz record of the Flipper is, as far as the firmware reported it. */
internal enum class SubGhzKind {
    /** Firmware verdict: a strong carrier held for over a second with no decodable frame. */
    JAMMING,
    /** Firmware verdict: the same decoded code in three or more separate transmissions within a minute. */
    REPLAY,
    /** A protocol decoder produced a frame (whether or not the firmware has a number for the protocol). */
    DECODED,
    /** Carrier-sense report of the external (ESP32) CC1101: no decoder ran. */
    EXTERNAL_RAW,
    /** Neither a verdict, a decoder name nor a protocol number. */
    UNIDENTIFIED
}

internal data class SubGhzAssessment(
    val kind: SubGhzKind,
    val method: DetectionMethod,
    val deviceType: DeviceType,
    val threatLevel: ThreatLevel,
    val deviceName: String,
    /** Stored as the row's address: one row per transmitter kind and frequency. */
    val rowKey: String,
    /** What the level rests on, for the correlator and the raw data. */
    val reasons: List<String>
)

/**
 * Classifies a Sub-GHz record from the Flock Bridge firmware. Pure, for tests.
 *
 * Only what the firmware measured is used: the frequency, the RSSI, the decoder that produced
 * the frame and the firmware's own verdict ([SubGhzSignalType]). No transmitter is identified
 * from its frequency alone: every ISM band is shared by remotes, sensors and trackers alike.
 */
internal object FlipperSubGhzClassifier {

    /** protocol_name of an undecoded capture from the external CC1101 (sched_callbacks.c). */
    const val EXTERNAL_RAW_PROTOCOL_NAME = "EXT RAW"

    /** protocol_name of a jamming report (subghz_decoder.c); firmware before the type tail sends only this. */
    const val JAMMING_PROTOCOL_NAME = "JAMMING"

    /** Row address of a held-carrier report without an episode (older stored rows). */
    const val JAMMING_ROW_PREFIX = "subghz_jam_"

    /** An unidentified signal stronger than this, in a short-range-device band, is noted as strong. */
    private const val STRONG_UNIDENTIFIED_RSSI_DBM = -50

    fun kindOf(d: FlipperSubGhzDetection): SubGhzKind = when {
        d.signalType == SubGhzSignalType.JAMMING ||
            (d.protocolId == SubGhzProtocols.UNKNOWN && d.protocolName == JAMMING_PROTOCOL_NAME) -> SubGhzKind.JAMMING
        d.protocolName == EXTERNAL_RAW_PROTOCOL_NAME -> SubGhzKind.EXTERNAL_RAW
        d.signalType == SubGhzSignalType.REPLAY -> SubGhzKind.REPLAY
        isDecoded(d) -> SubGhzKind.DECODED
        else -> SubGhzKind.UNIDENTIFIED
    }

    /**
     * A frame is decoded when the firmware numbered its protocol or sent the decoder's name.
     * The firmware's number table is short (subghz_scanner.h): a decoder outside it arrives
     * with protocol_id 0 and its real name, and is exactly as identified as a numbered one.
     */
    fun isDecoded(d: FlipperSubGhzDetection): Boolean =
        d.protocolId != SubGhzProtocols.UNKNOWN ||
            (d.protocolName.isNotBlank() && !d.protocolName.equals("Unknown", ignoreCase = true))

    /**
     * @param heldCarrier the episode a jamming report belongs to ([HeldCarrierEpisodeTracker]):
     *   its row and its level ([HeldCarrierLadder]). Without one (a caller with no episode
     *   state) the report is rated as the first of an episode and keyed by its frequency.
     */
    fun assess(d: FlipperSubGhzDetection, heldCarrier: HeldCarrierEpisode? = null): SubGhzAssessment {
        val freq = SubGhzFrequencies.formatFrequency(d.frequency)
        val protocol = d.protocolName.takeIf { isDecoded(d) && it.isNotBlank() } ?: SubGhzProtocols.getName(d.protocolId)
        return when (kindOf(d)) {
            SubGhzKind.JAMMING -> SubGhzAssessment(
                kind = SubGhzKind.JAMMING,
                method = DetectionMethod.RF_JAMMER,
                deviceType = DeviceType.RF_JAMMER,
                // The ladder of HeldCarrierLadder: MEDIUM for one carrier on one frequency,
                // HIGH when it holds across hop frequencies or keeps coming back for a minute
                threatLevel = heldCarrier?.let { HeldCarrierLadder.level(it) } ?: ThreatLevel.MEDIUM,
                deviceName = if (heldCarrier != null && heldCarrier.frequencies.size > 1)
                    "Held sub-GHz carrier on ${heldCarrier.frequencies.size} frequencies"
                else "Held sub-GHz carrier @ $freq",
                // Its own row: a jamming report must never merge into (or be throttled by)
                // the row of an ordinary signal on the same frequency. One row per episode:
                // re-sightings within it update the row, a later episode is a new row and alert.
                rowKey = heldCarrier?.rowKey ?: "$JAMMING_ROW_PREFIX${d.frequency}",
                reasons = (heldCarrier?.let { HeldCarrierLadder.reasons(it) }
                    ?: listOf("Strong carrier held with no decodable frame")) +
                    listOfNotNull(d.durationMs.takeIf { it > 0 }?.let { "Held for at least $it ms" })
            )
            SubGhzKind.EXTERNAL_RAW -> SubGhzAssessment(
                kind = SubGhzKind.EXTERNAL_RAW,
                method = DetectionMethod.RF_SUBGHZ_SIGNAL,
                deviceType = DeviceType.RF_ANOMALY,
                // Evidence of RF activity, not of a device: no decoder ran and the RSSI is read
                // after the external radio has left RX.
                threatLevel = ThreatLevel.LOW,
                deviceName = "Undecoded carrier @ $freq",
                rowKey = "subghz_${d.frequency}_ext_raw",
                reasons = listOf("Carrier sensed by the external radio, not decoded")
            )
            SubGhzKind.REPLAY -> {
                val rolling = isRollingCode(d)
                SubGhzAssessment(
                    kind = SubGhzKind.REPLAY,
                    method = DetectionMethod.RF_SUBGHZ_REPLAY,
                    deviceType = DeviceType.RF_ANOMALY,
                    // A rolling-code remote sends a new code with every press, so the same code
                    // in separate transmissions is not normal use. A fixed-code remote sends
                    // the same code every time by design, so for it this is only a note.
                    threatLevel = if (rolling) ThreatLevel.MEDIUM else ThreatLevel.LOW,
                    deviceName = "$protocol code repeated @ $freq",
                    rowKey = decodedKey(d),
                    reasons = listOf(
                        "Same decoded code in three or more separate transmissions within a minute",
                        if (rolling) "Rolling-code protocol: a code is not normally sent twice"
                        else "Fixed-code or unclassified protocol: repeats are normal use"
                    )
                )
            }
            SubGhzKind.DECODED -> {
                val identity = rowIdentity(d)
                SubGhzAssessment(
                    kind = SubGhzKind.DECODED,
                    method = DetectionMethod.RF_SUBGHZ_SIGNAL,
                    deviceType = DeviceType.RF_ANOMALY,
                    threatLevel = ThreatLevel.LOW,
                    // The short tag only tells two transmitters of one protocol apart in the list
                    deviceName = if (identity != null) "$protocol @ $freq (device ${identity.hex.take(6)})"
                    else "$protocol @ $freq",
                    rowKey = decodedKey(d),
                    reasons = listOfNotNull(
                        "Decoded as $protocol",
                        identity?.let { "Transmitter recognised by a hash of its ${it.basis}" }
                    )
                )
            }
            SubGhzKind.UNIDENTIFIED -> {
                // LOW, like the external radio's undecoded carrier: a record with neither a
                // verdict nor a decoder says that something transmitted, which is less than a
                // decoded remote (LOW) says. It was MEDIUM, and HIGH above -50 dBm, so the
                // user's own key fob or doorbell next to the Flipper was a HIGH alert.
                // Detection-lowering change, justification: strength is distance, not intent,
                // and every short-range band is full of remotes and sensors. Still caught: a
                // held carrier or a raised noise floor (RF_JAMMER), a repeated rolling code and
                // a transmitter met at several places keep their levels. Remaining gap: a strong
                // unknown transmitter is a stored row, without an alert at the default settings.
                val strong = d.rssi > STRONG_UNIDENTIFIED_RSSI_DBM && isShortRangeDeviceBand(d.frequency)
                SubGhzAssessment(
                    kind = SubGhzKind.UNIDENTIFIED,
                    method = DetectionMethod.RF_SUBGHZ_SIGNAL,
                    deviceType = DeviceType.RF_ANOMALY,
                    threatLevel = ThreatLevel.LOW,
                    deviceName = "Unidentified signal @ $freq",
                    rowKey = "subghz_${d.frequency}_0",
                    reasons = listOfNotNull(
                        "No protocol decoder matched",
                        "Strong signal (${d.rssi} dBm)".takeIf { strong }
                    )
                )
            }
        }
    }

    /**
     * Rolling-code frame: the firmware's flag (it knows every dynamic decoder, numbered or
     * not: StarLine, Somfy, ...), or failing that (older firmware) the app's table of numbered
     * rolling-code protocols. Either one is enough: a replay rated as a fixed-code repeat is
     * the miss that matters.
     */
    fun isRollingCode(d: FlipperSubGhzDetection): Boolean =
        d.firmwareRollingCode || d.identity?.isRollingCode == true || d.protocolId in SubGhzProtocols.ROLLING_CODE

    /** Tyre sensor frames: their IDs are tracked by the TPMS monitor (detection/tpms), not here. */
    fun isTpms(d: FlipperSubGhzDetection): Boolean =
        d.protocolId == SubGhzProtocols.TPMS || d.protocolName.startsWith("TPMS", ignoreCase = true)

    /**
     * The identity a record's row is keyed by, or null. Not for tyre sensors: every passing
     * car would get four rows, and the TPMS monitor already aggregates and scores them.
     */
    fun rowIdentity(d: FlipperSubGhzDetection): SubGhzIdentity? = d.identity?.takeIf { !isTpms(d) }

    /**
     * Row key of an identified transmitter. The hash comes first: the fallback matching looks
     * at the start of this field, so two transmitters must not share a prefix
     * (as TpmsDetectionFactory.followingKey).
     */
    fun identityKey(identity: SubGhzIdentity): String = "${identity.hex}$IDENTITY_KEY_SUFFIX"

    const val IDENTITY_KEY_SUFFIX = "_subghz_id"

    /**
     * One row per identified transmitter. Without an identity (older firmware, or a frame with
     * no stable part): numbered protocols keep the key their rows have always had; named ones
     * get the name.
     */
    private fun decodedKey(d: FlipperSubGhzDetection): String {
        rowIdentity(d)?.let { return identityKey(it) }
        return if (d.protocolId != SubGhzProtocols.UNKNOWN) "subghz_${d.frequency}_${d.protocolId}"
        else "subghz_${d.frequency}_" + d.protocolName.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_')
    }

    /** Inside one of the short-range-device bands the tracker table lists (315 / 433 / 868 / 915 MHz). */
    fun isShortRangeDeviceBand(frequencyHz: Long): Boolean =
        TrackerDatabase.getAllRfTrackerFrequencies().any { it.contains(frequencyHz) }
}
