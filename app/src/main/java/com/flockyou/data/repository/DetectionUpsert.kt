package com.flockyou.data.repository

import com.flockyou.data.model.Detection
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.rssiToSignalStrength
import com.flockyou.detection.ThreatScoring

/**
 * Outcome of storing one detection.
 *
 * [detection] is the row as it is stored after the call: the inserted detection for
 * [Outcome.NEW], the existing row (with its raised level/method for [Outcome.ESCALATED],
 * refreshed seen count/location for [Outcome.SEEN_AGAIN]), and the incoming one when THROTTLED.
 */
data class UpsertResult(val outcome: Outcome, val detection: Detection) {
    enum class Outcome {
        /** No matching row existed; the detection was inserted. */
        NEW,
        /** A matching row existed and the new sighting is more serious; the row was raised. */
        ESCALATED,
        /** A matching row existed; only its seen count / location / RSSI were refreshed. */
        SEEN_AGAIN,
        /** Suppressed by the rapid-detection throttle; nothing was written. */
        THROTTLED
    }

    val isNew: Boolean get() = outcome == Outcome.NEW

    /** True when the user should be alerted: a new device or an escalation of a known one. */
    val shouldAlert: Boolean get() = outcome == Outcome.NEW || outcome == Outcome.ESCALATED
}

/**
 * Pure rules shared by [DetectionRepository] and [EphemeralDetectionRepository] for merging
 * a new sighting into an existing row.
 */
object DetectionUpsertPolicy {

    /** Prefix written into Detection.matchedPatterns by test mode ("[TEST_MODE]" or "[TEST_MODE,...]"). */
    const val TEST_MODE_MARKER = "[TEST_MODE"

    /**
     * True only when the marker is where the app itself writes it: at the very start of
     * matchedPatterns ("[TEST_MODE]...", "[TEST_MODE,...]") or as the first element of the JSON
     * list (replay: ["[TEST_MODE,REPLAY]", ...]). Test data never alerts, so the marker must not
     * be matched anywhere else in the field: text taken from a device (a name, an SSID, a rule
     * or pack label) that happened to contain it would otherwise silence a real detection.
     */
    fun isTestMode(detection: Detection): Boolean = isTestModePatterns(detection.matchedPatterns)

    fun isTestModePatterns(matchedPatterns: String?): Boolean =
        matchedPatterns != null &&
            (matchedPatterns.startsWith(TEST_MODE_MARKER) ||
                matchedPatterns.startsWith("[\"" + TEST_MODE_MARKER))

    /**
     * Test-mode rows and real rows must never be merged: a real tracker sighting merged into a
     * test row would be deleted by the test-mode purge, and test data must never overwrite a
     * real row.
     */
    fun canMerge(incoming: Detection, existing: Detection): Boolean =
        isTestMode(incoming) == isTestMode(existing)

    /**
     * Whether the fuzzy fallback (composite key, location proximity, SSID similarity) may
     * merge [incoming] into [existing]. Remote ID drones are told apart by their broadcast
     * ID and matched by exact address only: two drones heard from the same spot are the same
     * device type, protocol and phone location, and the fuzzy fallback would fold them into
     * one row.
     */
    fun canFuzzyMerge(incoming: Detection, existing: Detection): Boolean =
        canMerge(incoming, existing) &&
            !com.flockyou.detection.remoteid.DroneFlightPattern.isRemoteIdMethod(incoming.detectionMethod) &&
            !com.flockyou.detection.remoteid.DroneFlightPattern.isRemoteIdMethod(existing.detectionMethod) &&
            !haveDifferentAddresses(incoming, existing)

    /**
     * Both rows carry an address and the addresses differ: two devices. The fuzzy fallback
     * scores type, manufacturer and method, which every device of one product shares, so two
     * cameras of one make passed within the hour became one row holding the position of the
     * last one, and a drive past many of them left a single row. An address that was seen
     * before is matched by the exact-address step, so the fallback is only for rows that
     * cannot be told apart by address.
     */
    fun haveDifferentAddresses(incoming: Detection, existing: Detection): Boolean {
        val a = incoming.macAddress?.takeIf { it.isNotBlank() } ?: return false
        val b = existing.macAddress?.takeIf { it.isNotBlank() } ?: return false
        return !a.equals(b, ignoreCase = true)
    }

    /**
     * The SSID to match stored rows by, or null. A hidden network reports an empty SSID; that
     * is no name, and matching on it merged every hidden network into the first one stored.
     */
    fun ssidIdentity(detection: Detection): String? = detection.ssid?.takeIf { it.isNotBlank() }

    /**
     * How long after its last sighting a stored row may still absorb a sighting that matches
     * it only by service UUID: one hour, the same window as the composite-key fallback
     * (COMPOSITE_KEY_WINDOW_MS in the repositories), so the two address-less fallbacks agree.
     * A device not heard for longer gets a new row and a new alert, instead of silently moving
     * the location of a row that may be weeks old.
     */
    const val SERVICE_UUID_MATCH_WINDOW_MS = 60 * 60 * 1000L

    /**
     * Tail of a UUID built on the Bluetooth Base UUID (0000xxxx-0000-1000-8000-00805F9B34FB,
     * Bluetooth Core Specification, Vol 3 Part B, 2.5.1). Every 16/32-bit UUID the SIG assigns
     * has this form: standard services and the member UUIDs sold to vendors (e.g. the one all
     * Tile trackers advertise).
     */
    private const val BLUETOOTH_BASE_UUID_TAIL = "-0000-1000-8000-00805f9b34fb"

    /** The service UUID a sighting is matched by (the first one it advertises), or null. */
    fun serviceUuidIdentity(detection: Detection): String? =
        detection.serviceUuids?.split(",")?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }

    /**
     * A SIG-assigned UUID names a service or a vendor's product family, never one device:
     * every unit of the product advertises the same value.
     */
    fun isSharedFamilyUuid(uuid: String): Boolean =
        uuid.trim().lowercase().endsWith(BLUETOOTH_BASE_UUID_TAIL)

    /**
     * Identity other than the UUID that both rows agree on: the same address, or the same
     * advertised name. A name equal to the device type's display name is the app's own
     * placeholder for "no name advertised" and is shared by every device of the type.
     */
    private fun otherIdentityAgrees(incoming: Detection, existing: Detection): Boolean {
        val mac = incoming.macAddress?.trim()?.takeIf { it.isNotEmpty() }
        if (mac != null && mac.equals(existing.macAddress?.trim(), ignoreCase = true)) return true
        val name = incoming.deviceName?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        if (name.equals(incoming.deviceType.displayName, ignoreCase = true)) return false
        return name.equals(existing.deviceName?.trim(), ignoreCase = true)
    }

    /**
     * Whether [incoming] may be merged into [existing] on its service UUID. All of:
     *  - same side of the test-mode boundary and the same device type;
     *  - [existing] was last seen within [SERVICE_UUID_MATCH_WINDOW_MS] of this sighting;
     *  - [existing] advertises exactly that UUID (not merely a string containing it);
     *  - when the UUID is a SIG-assigned one ([isSharedFamilyUuid]), other identity agrees.
     */
    fun mayMergeByServiceUuid(incoming: Detection, existing: Detection): Boolean {
        val uuid = serviceUuidIdentity(incoming) ?: return false
        if (!canMerge(incoming, existing)) return false
        if (existing.deviceType != incoming.deviceType) return false
        if (lastSeenAt(existing) < sightingTime(incoming) - SERVICE_UUID_MATCH_WINDOW_MS) return false
        val advertised = existing.serviceUuids?.split(",")?.any { it.trim().equals(uuid, ignoreCase = true) } == true
        if (!advertised) return false
        return !isSharedFamilyUuid(uuid) || otherIdentityAgrees(incoming, existing)
    }

    /** The most recently seen of [candidates] that [incoming] may merge into by service UUID, or null. */
    fun serviceUuidMatch(incoming: Detection, candidates: List<Detection>): Detection? =
        candidates.filter { mayMergeByServiceUuid(incoming, it) }
            .maxByOrNull { lastSeenAt(it) }

    /**
     * Returns the existing row raised to the incoming sighting's severity, or null when the
     * incoming sighting is not more serious.
     *
     * Escalation happens when the incoming threat level is higher, or when the detection
     * method differs and the incoming threat score is higher (e.g. a tracker first stored by
     * name match that is later seen following the user). A lower or equal severity re-sighting
     * never changes the stored level/method/score, so rows are never downgraded and two
     * methods at the same severity cannot alternately re-alert.
     */
    fun escalate(existing: Detection, incoming: Detection): Detection? {
        val higherLevel = incoming.threatLevel.severity > existing.threatLevel.severity
        val moreSeriousMethod = incoming.detectionMethod != existing.detectionMethod &&
            incoming.threatScore > existing.threatScore &&
            incoming.threatLevel.severity >= existing.threatLevel.severity
        if (!higherLevel && !moreSeriousMethod) return null

        // Level and score move together: the raised level is authoritative and the score is
        // kept in its band (ThreatScoring.reconcile), so "max of both scores" cannot leave a
        // score from a higher band next to the new level.
        // An observation row (CELLULAR_ANOMALY / GNSS_ANOMALY) raised to HIGH, or to an
        // attack-evidence method, takes the attacker type (ObservationDeviceTypes.forLevel).
        return com.flockyou.detection.ObservationDeviceTypes.forLevel(
            com.flockyou.detection.ThreatScoring.reconcile(
                existing.copy(
                    threatLevel = incoming.threatLevel,
                    threatScore = maxOf(existing.threatScore, incoming.threatScore),
                    detectionMethod = incoming.detectionMethod,
                    matchedPatterns = mergeMatchedPatterns(existing.matchedPatterns, incoming.matchedPatterns)
                )
            )
        )
    }

    /**
     * [existing] (the stored row of a Remote ID drone) with the flight pattern of [incoming] on
     * it, or null when [existing] is not a Remote ID row. Same never-downgrade rule as
     * [escalate]: level, score and method only move up, so a drone that followed the user and
     * now merely approaches keeps "following"; the pattern text of [incoming] is merged either way.
     */
    fun raiseForFlightPattern(existing: Detection, incoming: Detection): Detection? {
        if (!com.flockyou.detection.remoteid.DroneFlightPattern.isRemoteIdMethod(existing.detectionMethod)) return null
        if (!canMerge(incoming, existing)) return null
        return escalate(existing, incoming)
            ?: existing.copy(matchedPatterns = mergeMatchedPatterns(existing.matchedPatterns, incoming.matchedPatterns))
    }

    /**
     * Merge the patterns of a new sighting into the stored ones (see [MatchedPatterns.merge]):
     * a newer line of the same kind replaces the older one, the test-mode marker stays first.
     */
    internal fun mergeMatchedPatterns(stored: String?, incoming: String?): String? =
        com.flockyou.data.model.MatchedPatterns.merge(stored, incoming)

    /**
     * Patterns to store for a re-sighting that is not an escalation, or null to leave them.
     * Only a sighting by the same detection method refreshes them: it is a newer assessment of
     * the same thing (e.g. a following tracker now seen at more places). A sighting by another,
     * less serious method must not mix its lines into the row that keeps the stored level.
     */
    fun refreshedPatterns(existing: Detection, incoming: Detection): String? {
        if (incoming.detectionMethod != existing.detectionMethod) return null
        val merged = mergeMatchedPatterns(existing.matchedPatterns, incoming.matchedPatterns)
        return merged.takeIf { it != existing.matchedPatterns }
    }

    /**
     * When this sighting happened. Handlers set `timestamp` to when a device was first seen
     * in some places (tracker / following analyses) and `lastSeenTimestamp` to now, so the
     * later of the two is the sighting time. Last seen must advance on every re-sighting.
     */
    fun sightingTime(incoming: Detection): Long = maxOf(incoming.timestamp, incoming.lastSeenTimestamp)

    /**
     * When a stored row was last seen. `timestamp` is first seen; anything asking "is it
     * recent / still there" (correlation window, retention, match windows) uses this.
     */
    fun lastSeenAt(detection: Detection): Long = maxOf(detection.timestamp, detection.lastSeenTimestamp)

    /**
     * The RSSI of [incoming] when it is a measurement, or null. Many subsystem detections
     * (cellular, GNSS, satellite, some WiFi anomalies) carry rssi 0 / SignalStrength.UNKNOWN;
     * writing that over the stored value turned a measured "-71 dBm" row into "0 dBm", which
     * the proximity rules read as "very close". Same shape as the WiFi branch's WifiRssi
     * check (non-zero, -120..-10 dBm); to be unified at merge.
     */
    fun measuredRssi(incoming: Detection): Int? = incoming.rssi.takeIf { isMeasuredRssi(it) }

    fun isMeasuredRssi(rssi: Int): Boolean = com.flockyou.data.model.isMeasuredRssi(rssi)

    /**
     * Signal strength to store with [measuredRssi] (null when the RSSI is not stored). The
     * two are always written together so the row never shows a new RSSI with an old bucket.
     */
    fun measuredSignalStrength(incoming: Detection): SignalStrength? {
        val rssi = measuredRssi(incoming) ?: return null
        return incoming.signalStrength.takeIf { it != SignalStrength.UNKNOWN } ?: rssiToSignalStrength(rssi)
    }

    /**
     * Score to keep on a re-sighting that is not an escalation: never lowered, and kept inside
     * the stored level's band (the level is authoritative, see ThreatScoring.reconcile).
     */
    fun resightingScore(existing: Detection, incoming: Detection): Int =
        ThreatScoring.alignScore(maxOf(existing.threatScore, incoming.threatScore), existing.threatLevel)

    /** [base] as stored after a re-sighting by [incoming] (in-memory mirror of the DAO updates). */
    fun applySighting(base: Detection, existing: Detection, incoming: Detection, seenAt: Long): Detection {
        val rssi = measuredRssi(incoming)
        // First location: set once. A row that never had a location takes this sighting's.
        val noLocationYet = existing.firstLatitude == null && existing.latitude == null
        return base.copy(
            lastSeenTimestamp = maxOf(existing.lastSeenTimestamp, seenAt),
            rssi = rssi ?: existing.rssi,
            signalStrength = measuredSignalStrength(incoming) ?: existing.signalStrength,
            latitude = incoming.latitude ?: existing.latitude,
            longitude = incoming.longitude ?: existing.longitude,
            firstLatitude = if (noLocationYet) incoming.latitude else existing.firstLatitude,
            firstLongitude = if (existing.firstLongitude == null && existing.longitude == null) incoming.longitude else existing.firstLongitude,
            seenCount = existing.seenCount + 1,
            isActive = true
        )
    }

    // ---------------------------------------------------------------------------------------
    // Schema 18: assessment time, FP reset, first location, deviceKey identity, spam isolation
    // ---------------------------------------------------------------------------------------

    /**
     * A new row as it is stored: assessment time (now = its sighting), first location (where it
     * is now), the RSSI its quick FP score was made at, and matched patterns as a JSON array.
     * Values the caller already set are kept (restores, imports, forwarded rows).
     */
    fun prepareNew(detection: Detection): Detection = com.flockyou.detection.ObservationDeviceTypes.forLevel(detection).copy(
        levelAssessedAt = detection.levelAssessedAt ?: sightingTime(detection),
        firstLatitude = detection.firstLatitude ?: detection.latitude,
        firstLongitude = detection.firstLongitude ?: detection.longitude,
        fpBasisRssi = detection.fpBasisRssi ?: if (detection.fpScore != null) measuredRssi(detection) else null,
        matchedPatterns = com.flockyou.data.model.MatchedPatterns.normalise(detection.matchedPatterns)
    )

    /**
     * Whether [incoming] re-asserts the stored assessment: the same behavioural method
     * (following, evil twin, a subsystem anomaly, ...; OwnDeviceMatcher.isBehavioural) at the
     * stored level or above. Such a row is live again and goes back into "Needs attention"
     * ([Detection.levelAssessedAt]). A mere re-sighting of a device (an identity match, or a
     * less serious method) is not: it does not re-alert either.
     */
    fun reassertsAssessment(existing: Detection, incoming: Detection): Boolean =
        incoming.detectionMethod == existing.detectionMethod &&
            OwnDeviceMatcher.isBehavioural(incoming) &&
            incoming.threatLevel.severity >= existing.threatLevel.severity

    /** RSSI rise (dB) over the RSSI an FP analysis was made at that makes it stale. */
    const val FP_RESET_RSSI_RISE_DB = 10

    /** Seen count at which an FP analysis made on fewer sightings is redone ("single brief detection" etc.). */
    const val FP_RESET_SEEN_COUNT = 10

    /** `fpCategory` values of the user's own verdicts all start with this (EnrichmentStatus.hasUserVerdict). */
    private const val USER_VERDICT_PREFIX = "USER_"

    private fun hasAutomaticAnalysis(d: Detection): Boolean =
        d.fpScore != null || d.analyzedAt != null || d.fpReason != null || d.analysisText != null || d.llmAnalyzed

    /**
     * Whether the stored automatic analysis (FP score, reasons, description) no longer describes
     * the row after this re-sighting and must be redone: the row was escalated, the signal is
     * [FP_RESET_RSSI_RISE_DB] dB stronger than when it was scored, or the seen count reaches
     * [FP_RESET_SEEN_COUNT]. A stale "very weak signal" score must never keep hiding a tracker
     * that is now strong and persistent. The user's own verdict is never touched.
     */
    fun shouldResetFpAnalysis(existing: Detection, incoming: Detection, escalated: Boolean): Boolean {
        if (existing.fpCategory?.startsWith(USER_VERDICT_PREFIX) == true) return false
        if (!hasAutomaticAnalysis(existing)) return false
        if (escalated) return true
        val rssi = measuredRssi(incoming)
        val basis = existing.fpBasisRssi ?: existing.rssi.takeIf { isMeasuredRssi(it) }
        if (rssi != null && basis != null && rssi - basis >= FP_RESET_RSSI_RISE_DB) return true
        return existing.seenCount < FP_RESET_SEEN_COUNT && existing.seenCount + 1 >= FP_RESET_SEEN_COUNT
    }

    /**
     * [raised], a stored row the caller itself has just raised (subsystem anomalies, which do not
     * go through [merge]), with what every escalation carries: it was assessed at [at], and the
     * automatic analysis made at the lower level is gone. Without the first, a row stored more
     * than a day ago alerted when it was raised and was still missing from "Needs attention";
     * without the second a stale "likely false positive" kept a raised row out of the list.
     */
    fun reassessed(raised: Detection, at: Long): Detection {
        val row = raised.copy(levelAssessedAt = maxOf(raised.levelAssessedAt ?: 0L, at))
        return if (row.fpCategory?.startsWith(USER_VERDICT_PREFIX) == true) row else clearAutomaticAnalysis(row)
    }

    /** [d] with no automatic analysis: unchecked, picked up again by the analysis worker. */
    fun clearAutomaticAnalysis(d: Detection): Detection = d.copy(
        fpScore = null, fpReason = null, fpCategory = null, analyzedAt = null,
        llmAnalyzed = false, fpBasisRssi = null, analysisText = null
    )

    /** Methods of BLE spam floods: one advertiser impersonating many device kinds. */
    private val spamMethods: Set<com.flockyou.data.model.DetectionMethod> = setOf(
        com.flockyou.data.model.DetectionMethod.FLIPPER_BLE_SPAM,
        com.flockyou.data.model.DetectionMethod.FLIPPER_FAST_PAIR_SPAM,
        com.flockyou.data.model.DetectionMethod.FLIPPER_APPLE_SPAM
    )

    fun isSpamDetection(d: Detection): Boolean =
        d.detectionMethod in spamMethods || d.deviceType == com.flockyou.data.model.DeviceType.FLIPPER_ZERO_SPAM

    /**
     * Whether [incoming] may be merged into [existing] that has the same address. A spam
     * detection is never merged into a row of another device type, nor another detection into a
     * spam row: spam reuses (or forges) addresses, and the merge would either raise an innocent
     * device's row to "spam" or bury the spam finding in a tracker / headphone row.
     */
    fun mayMergeByAddress(incoming: Detection, existing: Detection): Boolean {
        if (!canMerge(incoming, existing)) return false
        if ((isSpamDetection(incoming) || isSpamDetection(existing)) && incoming.deviceType != existing.deviceType) return false
        return true
    }

    /** The newest of [candidates] (same address, newest first) that [incoming] may merge into. */
    fun addressMatch(incoming: Detection, candidates: List<Detection>): Detection? =
        candidates.firstOrNull { mayMergeByAddress(incoming, it) }

    /**
     * The device's earlier row, when [byAddress] turns out to be a second row of the same device.
     *
     * A rotated address that could not be linked at once is stored in a row of its own. When the
     * producer links it later, [incoming] arrives with the earlier device's key: matching by
     * address alone re-keyed the second row and left two rows of one device (6 pairs on
     * 2026-12-21). The second row is folded into the earlier one, unless that would lose
     * something: a user's note or verdict, or a level the earlier row would not reach. Rows whose
     * times overlap are never folded: both addresses were present, so they are two devices.
     */
    fun earlierRowOfSameDevice(incoming: Detection, byAddress: Detection, sameKey: List<Detection>): Detection? {
        val key = deviceKeyIdentity(incoming) ?: return null
        if (key == deviceKeyIdentity(byAddress)) return null
        if (byAddress.userNote != null || byAddress.confirmedThreat ||
            byAddress.fpCategory?.startsWith("USER_") == true) return null
        val earlier = deviceKeyMatch(incoming, sameKey.filter {
            it.id != byAddress.id && lastSeenAt(it) <= byAddress.timestamp
        }) ?: return null
        val reached = maxOf(earlier.threatLevel.severity, incoming.threatLevel.severity)
        return earlier.takeIf { reached >= byAddress.threatLevel.severity }
    }

    /** Earlier addresses kept on a deviceKey row ([Detection.previousAddresses]). */
    const val MAX_PREVIOUS_ADDRESSES = 8

    /** The deviceKey [detection] is matched by, or null (blank or none). */
    fun deviceKeyIdentity(detection: Detection): String? = detection.deviceKey?.trim()?.takeIf { it.isNotEmpty() }

    /**
     * Whether [incoming] may be merged into [existing] by deviceKey. Opt-in is setting
     * [Detection.deviceKey] at all; then: same key, same side of the test-mode boundary, same
     * protocol, and the same device type (any two consumer tracker types count as one, as a
     * tracker can be classified more precisely later), and never across spam isolation.
     */
    fun mayMergeByDeviceKey(incoming: Detection, existing: Detection): Boolean {
        val key = deviceKeyIdentity(incoming) ?: return false
        if (key != deviceKeyIdentity(existing)) return false
        if (!mayMergeByAddress(incoming, existing)) return false
        if (incoming.protocol != existing.protocol) return false
        val trackers = OwnDeviceMatcher.trackerDeviceTypes
        return incoming.deviceType == existing.deviceType ||
            (incoming.deviceType in trackers && existing.deviceType in trackers)
    }

    /** The most recently seen of [candidates] that [incoming] may merge into by deviceKey, or null. */
    fun deviceKeyMatch(incoming: Detection, candidates: List<Detection>): Detection? =
        candidates.filter { mayMergeByDeviceKey(incoming, it) }.maxByOrNull { lastSeenAt(it) }

    /**
     * Identity columns after [incoming] was merged into [existing]: the current address replaces
     * the stored one when the match was by deviceKey (the old one goes to
     * [Detection.previousAddresses], newest first, at most
     * [MAX_PREVIOUS_ADDRESSES]); a deviceKey is adopted if the row had none, or when the same
     * address arrives under a new key. Null when nothing changes.
     */
    fun identityUpdate(existing: Detection, incoming: Detection, matchedByDeviceKey: Boolean): Triple<String?, String?, String?>? {
        val newMac = incoming.macAddress?.trim()?.takeIf { it.isNotEmpty() }
        val oldMac = existing.macAddress?.trim()?.takeIf { it.isNotEmpty() }
        // Only a deviceKey match moves the row to a new address: a row matched by SSID, service
        // UUID or composite key keeps its own address (another BSSID of one network is not it)
        val macChanged = matchedByDeviceKey && newMac != null && !newMac.equals(oldMac, ignoreCase = true)
        // The same address heard under a new key (the producer re-keyed the device, e.g. a link
        // chain rebuilt after a restart): the row follows the producer, so the next rotation
        // still finds it. Any other match keeps the row's own key.
        val incomingKey = deviceKeyIdentity(incoming)
        val sameAddress = newMac != null && newMac.equals(oldMac, ignoreCase = true)
        val key = if (sameAddress && incomingKey != null) incomingKey else existing.deviceKey ?: incomingKey
        if (!macChanged && key == existing.deviceKey) return null
        val previous = if (macChanged && oldMac != null) {
            val earlier = com.flockyou.data.model.MatchedPatterns.parse(existing.previousAddresses)
            com.flockyou.data.model.MatchedPatterns.toJson(
                (listOf(oldMac) + earlier).filterNot { it.equals(newMac, ignoreCase = true) }
                    .distinctBy { it.uppercase() }.take(MAX_PREVIOUS_ADDRESSES)
            )
        } else existing.previousAddresses
        return Triple(if (macChanged) newMac else existing.macAddress, previous, key)
    }

    /**
     * Everything one re-sighting does to a stored row, as the row is stored afterwards.
     * Shared by the database and the in-memory store so both behave the same.
     */
    data class Merge(
        val row: Detection,
        /** Non-null when the row was raised ([escalate]); then the caller alerts. */
        val escalated: Detection?,
        /** Patterns refreshed by a same-method sighting (no escalation), else null. */
        val refreshedPatterns: String?,
        /** The level was (re)assessed now: set levelAssessedAt to [seenAt]. */
        val reassessed: Boolean,
        /** The automatic FP analysis was cleared ([shouldResetFpAnalysis]). */
        val fpReset: Boolean,
        /** New (macAddress, previousAddresses, deviceKey), or null when unchanged ([identityUpdate]). */
        val identity: Triple<String?, String?, String?>?,
        val seenAt: Long,
        /** Newer advert text of a tracker row ([refreshedTagAdvert]), else null: rawData is kept. */
        val refreshedRawData: String? = null
    )

    fun merge(existing: Detection, incoming: Detection, matchedByDeviceKey: Boolean = false): Merge {
        val escalated = escalate(existing, incoming)
        val refreshed = if (escalated == null) refreshedPatterns(existing, incoming) else null
        val seenAt = sightingTime(incoming)
        val base = (escalated ?: existing).let { it.copy(matchedPatterns = refreshed ?: it.matchedPatterns) }
        var row = applySighting(base, existing, incoming, seenAt)
        val reassessed = escalated != null || reassertsAssessment(existing, incoming)
        if (reassessed) row = row.copy(levelAssessedAt = maxOf(existing.levelAssessedAt ?: 0L, seenAt))
        val fpReset = shouldResetFpAnalysis(existing, incoming, escalated != null)
        if (fpReset) row = clearAutomaticAnalysis(row)
        val identity = identityUpdate(existing, incoming, matchedByDeviceKey)
        if (identity != null) {
            row = row.copy(macAddress = identity.first, previousAddresses = identity.second, deviceKey = identity.third)
        }
        val rawData = refreshedTagAdvert(existing, incoming)
        if (rawData != null) row = row.copy(rawData = rawData)
        return Merge(row, escalated, refreshed, reassessed, fpReset, identity, seenAt, rawData)
    }

    /**
     * The advert text (rawData) of [incoming] when it replaces the one of [existing], or null.
     *
     * A tag's advert states things that change: its owner is near or gone, the battery, whether
     * it takes connections. The row kept the text of the first sighting, so its page would have
     * shown the first state for ever. Only for Bluetooth trackers, only advert text by advert
     * text, and never by a sighting older than the row's last one.
     */
    fun refreshedTagAdvert(existing: Detection, incoming: Detection): String? {
        val trackers = OwnDeviceMatcher.trackerDeviceTypes
        if (incoming.deviceType !in trackers || existing.deviceType !in trackers) return null
        if (sightingTime(incoming) < existing.lastSeenTimestamp) return null
        val rawData = incoming.rawData?.takeIf { com.flockyou.detection.handler.TagAdvert.isRawData(it) } ?: return null
        if (existing.rawData != null && !com.flockyou.detection.handler.TagAdvert.isRawData(existing.rawData)) return null
        return rawData.takeIf { it != existing.rawData }
    }
}
