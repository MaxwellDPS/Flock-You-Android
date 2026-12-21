package com.flockyou.service

import android.util.Log
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DetectionSource
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.model.rssiToSignalStrength
import com.flockyou.detection.ThreatScoring
import com.flockyou.detection.tpms.TpmsConfig
import com.flockyou.detection.tpms.TpmsFollowingScorer
import com.flockyou.detection.tpms.TpmsSensorRecord
import com.flockyou.detection.tpms.TpmsSighting
import com.flockyou.scanner.flipper.SubGhzIdentity
import com.flockyou.scanner.flipper.SubGhzIdentityFields

/**
 * Recurrence of decoded sub-GHz transmitters: where and how often the same remote, sensor or
 * meter (same identity hash, see firmware `subghz_identity.c`) was received.
 *
 * Two conclusions are drawn, both from places and separate encounters only:
 *  - AMBIENT: heard on several separate occasions, always at one place and never anywhere
 *    else. That is equipment of the place (a neighbour's weather station, a utility meter, a
 *    gate remote). Its "decoded signal" row is rated INFO instead of LOW.
 *  - FOLLOWING: the same transmitter at three or more of the user's places. Reported as its
 *    own detection (RF_SUBGHZ_FOLLOWING).
 *
 * The aggregation is the tyre-sensor one ([TpmsFollowingScorer]: places 500 m apart, a new
 * place at most every five minutes, encounters separated by 30 minutes of silence); tyre
 * sensors themselves are not handled here (TpmsMonitor).
 *
 * Everything is kept in memory of the scanning process and never written to disk: the ledger
 * holds positions. It is cleared with the history, by every purge path and when ephemeral mode
 * is left, and pruned to the retention period. A restart of the service therefore starts the
 * evidence afresh.
 */
internal enum class SubGhzRecurrenceKind { NONE, AMBIENT, FOLLOWING }

internal data class SubGhzRecurrence(
    val kind: SubGhzRecurrenceKind,
    val places: Int,
    val episodes: Int,
    val days: Int,
    val sightings: Int,
    /** Level and score of the following detection; INFO / 0 otherwise. */
    val followingLevel: ThreatLevel,
    val followingScore: Int,
    val reasons: List<String>
)

/** The rules, on an aggregated record. Pure, for tests. */
internal object SubGhzRecurrenceRule {
    /** Places that make "following" (as BLE / WiFi / TPMS following). */
    const val MIN_PLACES_FOLLOWING = 3
    /** Separate encounters at the one place that make a transmitter ambient ... */
    const val MIN_EPISODES_AMBIENT = 3
    /** ... or this many different days. */
    const val MIN_DAYS_AMBIENT = 2

    const val FOLLOWING_KEY_SUFFIX = "_subghz_follow"

    /**
     * @param weak the identity comes from a short field that many transmitters share (an 8-bit
     *   weather sensor ID): good enough to recognise a device at one place, not to conclude
     *   that the same device was met somewhere else.
     */
    fun classify(record: TpmsSensorRecord, weak: Boolean, config: TpmsConfig = TpmsConfig()): SubGhzRecurrence {
        val places = record.places.size
        val episodes = record.episodeStarts.size.coerceAtLeast(1)
        val days = record.days.size.coerceAtLeast(1)

        if (!weak && places >= MIN_PLACES_FOLLOWING) {
            val assessment = TpmsFollowingScorer.assess(record, config)
            // Held at MEDIUM at most. Nothing here can tell a transmitter that follows the user
            // from one the user carries: an own key fob or a sensor in the user's own vehicle
            // is received wherever the user goes. (The tyre-sensor detection reaches HIGH only
            // because it learns the user's own sensors first; there is no such baseline here.)
            val level = when {
                assessment.threatLevel.severity >= ThreatLevel.MEDIUM.severity -> ThreatLevel.MEDIUM
                else -> ThreatLevel.LOW
            }
            return SubGhzRecurrence(
                kind = SubGhzRecurrenceKind.FOLLOWING,
                places = places, episodes = episodes, days = days, sightings = record.sightingCount,
                followingLevel = level,
                followingScore = ThreatScoring.alignScore(assessment.score, level),
                reasons = assessment.reasons +
                    "A transmitter you carry yourself (your own remote, a sensor in your vehicle) gives the same pattern"
            )
        }

        val ambient = places == 1 && (episodes >= MIN_EPISODES_AMBIENT || days >= MIN_DAYS_AMBIENT)
        return SubGhzRecurrence(
            kind = if (ambient) SubGhzRecurrenceKind.AMBIENT else SubGhzRecurrenceKind.NONE,
            places = places, episodes = episodes, days = days, sightings = record.sightingCount,
            followingLevel = ThreatLevel.INFO,
            followingScore = 0,
            reasons = if (ambient) listOf(ambientReason(episodes, days)) else emptyList()
        )
    }

    fun ambientReason(episodes: Int, days: Int): String =
        "Ambient: received on $episodes separate occasions" +
            (if (days >= 2) " over $days days" else "") +
            ", always at this one place and nowhere else"

    /**
     * [detection] rated as ambient. Only a plain decoded-signal row at LOW is lowered, to INFO:
     * a repeated code, a jamming report and an unidentified signal keep their level.
     *
     * Why lowering is safe: the row is still stored and shown; the transmitter was heard on
     * at least three separate occasions (or two days) and at no second place, which is what
     * fixed equipment of a place looks like and not what something moving with the user looks
     * like; and the moment it is heard at a second place it is no longer ambient, the next
     * sighting arrives at LOW again and raises the row back. Following detection reads the
     * ledger, not this level, and is not affected.
     */
    fun asAmbient(detection: Detection, recurrence: SubGhzRecurrence): Detection {
        if (recurrence.kind != SubGhzRecurrenceKind.AMBIENT) return detection
        if (detection.detectionMethod != DetectionMethod.RF_SUBGHZ_SIGNAL) return detection
        if (detection.threatLevel != ThreatLevel.LOW) return detection
        val reason = ambientReason(recurrence.episodes, recurrence.days)
        // An earlier ambient note is replaced, not repeated. Stored as a JSON list; a row
        // written before that held "a; b; Ambient: ..." text, whose note is cut off the same way.
        val base = com.flockyou.data.model.MatchedPatterns.parse(detection.matchedPatterns)
            .map { it.substringBefore("Ambient: ").trimEnd(' ', ';') }
            .filter { it.isNotBlank() }
        return detection.copy(
            threatLevel = ThreatLevel.INFO,
            threatScore = ThreatScoring.alignScore(detection.threatScore, ThreatLevel.INFO),
            matchedPatterns = com.flockyou.data.model.MatchedPatterns.toJson(base + reason)
        )
    }

    /** The following detection of [identity], built from the sighting [source] that completed it. */
    fun followingDetection(
        source: Detection,
        identity: SubGhzIdentity,
        recurrence: SubGhzRecurrence
    ): Detection {
        val protocol = SubGhzIdentityFields.protocolNameOf(source.rawData) ?: "Sub-GHz"
        val frequency = SubGhzIdentityFields.frequencyOf(source.rawData)
        return Detection(
            timestamp = source.timestamp,
            protocol = DetectionProtocol.RF,
            detectionMethod = DetectionMethod.RF_SUBGHZ_FOLLOWING,
            deviceType = DeviceType.RF_ANOMALY,
            deviceName = "$protocol transmitter at ${recurrence.places} of your places",
            // Hash first, as the row of the transmitter itself (FlipperSubGhzClassifier.identityKey)
            macAddress = identity.hex + FOLLOWING_KEY_SUFFIX,
            rssi = source.rssi,
            signalStrength = rssiToSignalStrength(source.rssi),
            latitude = source.latitude,
            longitude = source.longitude,
            threatLevel = recurrence.followingLevel,
            threatScore = recurrence.followingScore,
            matchedPatterns = com.flockyou.data.model.MatchedPatterns.toJson(recurrence.reasons),
            rawData = buildString {
                append("${SubGhzIdentityFields.KEY_IDENTITY}:${identity.hex}")
                append(",${SubGhzIdentityFields.KEY_FLAGS}:${identity.flags}")
                append(",protocol_name:$protocol")
                frequency?.let { append(",frequency:$it") }
                append(",places:${recurrence.places},encounters:${recurrence.episodes}")
                append(",days:${recurrence.days},sightings:${recurrence.sightings}")
            },
            seenCount = 1,
            lastSeenTimestamp = source.lastSeenTimestamp,
            detectionSource = DetectionSource.FLIPPER_SUBGHZ
        )
    }

    /**
     * The sighting a stored-form detection stands for, or null when it is not a decoded
     * sub-GHz record with an identity (tyre sensors never carry one, see
     * FlipperSubGhzClassifier.rowIdentity).
     */
    fun sightingOf(detection: Detection): Pair<SubGhzIdentity, TpmsSighting>? {
        if (detection.protocol != DetectionProtocol.RF) return null
        if (detection.detectionMethod != DetectionMethod.RF_SUBGHZ_SIGNAL &&
            detection.detectionMethod != DetectionMethod.RF_SUBGHZ_REPLAY
        ) return null
        val identity = SubGhzIdentityFields.identityOf(detection.rawData) ?: return null
        return identity to TpmsSighting(
            sensorId = identity.hex,
            protocol = SubGhzIdentityFields.protocolNameOf(detection.rawData) ?: "Sub-GHz",
            pressureKpa = null,
            temperatureC = null,
            frequencyHz = SubGhzIdentityFields.frequencyOf(detection.rawData) ?: 0L,
            rssi = detection.rssi,
            timestamp = maxOf(detection.timestamp, detection.lastSeenTimestamp),
            latitude = detection.latitude,
            longitude = detection.longitude
        )
    }
}

/** Aggregated sightings per identity, in memory only. Thread-safe. */
internal class SubGhzIdentityLedger(
    private val config: TpmsConfig = TpmsConfig(),
    private val maxIdentities: Int = MAX_IDENTITIES
) {
    // Access order: the identity not heard for the longest time is dropped first
    private val records = LinkedHashMap<String, TpmsSensorRecord>(64, 0.75f, true)

    @Synchronized
    fun record(sighting: TpmsSighting, weak: Boolean): SubGhzRecurrence {
        val updated = TpmsFollowingScorer.record(records[sighting.sensorId], sighting, config)
        records[sighting.sensorId] = updated
        val eldest = records.entries.iterator()
        while (records.size > maxIdentities && eldest.hasNext()) {
            eldest.next()
            eldest.remove()
        }
        return SubGhzRecurrenceRule.classify(updated, weak, config)
    }

    @Synchronized
    fun clear() = records.clear()

    /** Retention: forget identities last heard before [cutoff]. */
    @Synchronized
    fun pruneOlderThan(cutoff: Long) {
        records.values.removeAll { it.lastSeen < cutoff }
    }

    @Synchronized
    fun size(): Int = records.size

    companion object {
        const val MAX_IDENTITIES = 500
    }
}

/** The ledger of this (scanning) process. */
internal object SubGhzIdentityMemory {
    val ledger = SubGhzIdentityLedger()
}

private const val TAG = "SubGhzIdentity"

/**
 * Record the sighting behind [located] (a Flipper detection already tagged with the service's
 * position). Returns null for anything but a decoded sub-GHz record with an identity.
 */
internal fun noteSubGhzIdentity(located: Detection): Pair<SubGhzIdentity, SubGhzRecurrence>? {
    val (identity, sighting) = SubGhzRecurrenceRule.sightingOf(located) ?: return null
    return identity to SubGhzIdentityMemory.ledger.record(sighting, identity.isWeak)
}

/**
 * After the sighting was stored: lower a row that was stored at LOW before the transmitter
 * turned out to be ambient (a re-sighting never lowers a stored row by itself), and report
 * following as its own detection, through the same processing as every detection (its pattern
 * toggle is checked there).
 */
internal suspend fun ScanningService.applySubGhzRecurrence(
    incoming: Detection,
    stored: Detection?,
    identity: SubGhzIdentity,
    recurrence: SubGhzRecurrence
) {
    when (recurrence.kind) {
        SubGhzRecurrenceKind.NONE -> Unit
        SubGhzRecurrenceKind.AMBIENT -> {
            if (stored == null) return
            val lowered = SubGhzRecurrenceRule.asAmbient(stored, recurrence)
            if (lowered == stored) return
            try {
                if (useEphemeralStorage) {
                    ephemeralRepository.updateDetection(lowered)
                    broadcastEphemeralDetections()
                } else {
                    repository.updateDetection(lowered)
                }
                broadcastDetectionRefresh(force = false)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Could not rate ${stored.id} as ambient: ${e.message}")
            }
        }
        SubGhzRecurrenceKind.FOLLOWING -> {
            val following = SubGhzRecurrenceRule.followingDetection(incoming, identity, recurrence)
            val before = findStoredDetection(following.macAddress, null)
            handleDetection(following)
            val after = findStoredDetection(following.macAddress, null) ?: return
            if (before == null || after.threatLevel.severity > before.threatLevel.severity) {
                sendFlipperRfBroadcast(after)
            }
        }
    }
}
