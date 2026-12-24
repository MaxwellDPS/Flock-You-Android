package com.flockyou.detection.framework

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionProtocol

/**
 * When may a stored detection row absorb a sighting from a different address?
 *
 * Bluetooth LE: never, when the sighting carries an address. Found in the v0.0.5 test drive:
 * one AirTag row took updates from at least five other addresses within four minutes (RSSI
 * flipping between about -42 and -90 dBm, seen count 150, contradicting patterns) and a HIGH
 * "Following Pattern, 21 distinct locations" alert was built on the merged row. The store's
 * fallback levels did it:
 *  - service UUID level: the first advertised UUID alone (`serviceUuids LIKE '%uuid%'`), so
 *    every Tile (0xFEED) becomes one row;
 *  - composite level (data/repository/DetectionDeduplicator.calculateMatchScore): device type +
 *    display name + manufacturer + method + protocol score 0.70 / 0.85 = 0.82 for any two
 *    AirTags ("Apple AirTag", "Apple", AIRTAG_DETECTED, BLE), above the 0.70 threshold even
 *    with a 50 dB RSSI difference, for an hour.
 * Neither says anything about one device: those fields are the same for every unit of a model.
 * What could link two addresses (a proven rotation hand-over: the old address stops, the new
 * one starts seconds later with the same signal) is judged in [TrackerFollowingLedger], which
 * keeps per-device following history across such hand-overs. The stored rows stay one per
 * address: a row never mixes strangers, and the following pattern of one rotating tracker is
 * still raised from the ledger.
 *
 * Samsung SmartTag service data (0xFD5A) does not help either. Octets 4-11 (the privacy ID)
 * change together with the address, every 15 minutes. Octets 1-3 (the aging counter, one higher
 * after each change) are a clock: (time - 1593648000) / 900, "the same for all SmartTags in sync
 * with the server time" (Yu, Henderson, Tiu, Haines, "Privacy Analysis of Samsung's Crowd-Sourced
 * Bluetooth Location Tracking System", arXiv 2210.14702). "One higher than before" therefore fits
 * every SmartTag nearby and is no evidence of one device.
 *
 * The history list draws rows that read the same as one row that opens
 * (ui/screens/DetectionStacks.kt); the stored rows stay separate.
 *
 * Other protocols are unchanged (WiFi has its own rules; cellular / GNSS / RF rows have no
 * device address).
 */
object BleIdentityPolicy {

    /** The detection may only be merged into a row with the same address. */
    fun requiresExactAddressMatch(detection: Detection): Boolean =
        detection.protocol == DetectionProtocol.BLUETOOTH_LE && !detection.macAddress.isNullOrBlank()

    /** Whether [incoming] may be merged into [candidate] by a level other than the exact address. */
    fun mayMergeWithoutAddressMatch(incoming: Detection, candidate: Detection): Boolean {
        if (!requiresExactAddressMatch(incoming)) return true
        val a = incoming.macAddress?.trim()?.uppercase()
        val b = candidate.macAddress?.trim()?.uppercase()
        return a == b
    }
}
