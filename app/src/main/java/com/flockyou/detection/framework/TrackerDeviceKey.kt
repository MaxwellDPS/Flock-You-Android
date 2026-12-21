package com.flockyou.detection.framework

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.repository.OwnDeviceMatcher

/**
 * [Detection.deviceKey] of a Bluetooth tracker, produced by the [TrackerFollowingLedger].
 *
 * Background: a tracker that rotates its address (Apple Find My every 15 minutes, Google's Find
 * My Device network about every 17 minutes) was one detection row per address, because rows are
 * matched by address. On a 500 km drive one pair of earbuds made about 70 rows in a day and a
 * laptop in the car 17, and every new row raised its own alert, 11 of them CRITICAL. The ledger
 * already knew that the addresses were one device (places and presence carried over).
 *
 * The key is the device's first address in the ledger, namespaced. Every address the ledger
 * links to the device carries the same key, so the stored row follows the device
 * ([com.flockyou.data.repository.DetectionUpsertPolicy.mayMergeByDeviceKey]): one row, one
 * alert, and an alert again only when its level rises. When the ledger undoes a link (both
 * addresses heard at once, or a second address that fits the same hand-over) the split-off
 * device gets the key of its own first address: it is never stored under, or silenced by a mark
 * on, the other device's key.
 *
 * Limit: the ledger keeps 24 hours. After a restart of the scanning process a device that has
 * been around longer is replayed from its oldest address of the last 24 hours, so it gets a new
 * key, a new row, and a "This is mine" mark made under the old key no longer applies (it then
 * alerts again: the safe side).
 */
object TrackerDeviceKey {
    const val PREFIX = "ble-tracker:"

    fun of(rootAddress: String): String = PREFIX + rootAddress.trim().uppercase()

    fun isTrackerKey(key: String?): Boolean = key?.startsWith(PREFIX) == true

    /**
     * "This is mine" through the tracker key: [detection] is a Bluetooth tracker / following
     * detection whose key ([Detection.deviceKey], as the ledger states it for THIS sighting) the
     * user marked as theirs. Pass the detection the handler produced, not a stored row: the
     * handler's key reflects the ledger link as it is now, so a mark ends with the link.
     *
     * The other own-device rules ([OwnDeviceMatcher.suppressesTrackingAlert]) match the exact
     * address only and so lose a rotating device at its first rotation; this is the opt-in of
     * the key's producer that [OwnDeviceMatcher.matchesDeviceKey] asks for.
     */
    fun isOwnByKey(detection: Detection, ownKeys: Set<String>): Boolean =
        ownKeys.isNotEmpty() &&
            detection.protocol == DetectionProtocol.BLUETOOTH_LE &&
            isTrackerKey(detection.deviceKey) &&
            OwnDeviceMatcher.isTrackingDetection(detection) &&
            OwnDeviceMatcher.matchesDeviceKey(detection, ownKeys)
}
