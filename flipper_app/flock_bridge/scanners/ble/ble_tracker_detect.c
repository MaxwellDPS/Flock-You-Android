#include "ble_scanner_internal.h"
#include <string.h>

// ============================================================================
// BLE Tracker Detection Module
// ============================================================================
// Handles tracker/spam identification and following detection:
// - AirTag, Tile, SmartTag, Chipolo identification
// - BLE spam detection (Flipper attacks)
// - Device history tracking for "following" detection
// - Advertisement data parsing from external hardware
//
// IMPORTANT: This module provides the analysis functions that work with
// advertisement data. The Flipper Zero cannot natively scan BLE, so the data
// must come from external hardware (ESP32/nRF) via
// ble_scanner_process_advertisement().

// ============================================================================
// Service UUIDs for Tracker Detection
// ============================================================================

// Tile tracker service UUID (16-bit: 0xFEED, 0xFEEC)
#define TILE_SERVICE_UUID_FEED      0xFEED
#define TILE_SERVICE_UUID_FEEC      0xFEEC

// Chipolo service UUID
#define CHIPOLO_SERVICE_UUID        0xFE50

// ============================================================================
// Tracker/Spam Name Lookup
// ============================================================================

const char* ble_scanner_get_tracker_name(BleTrackerType type) {
    switch (type) {
    case BleTrackerAirTag: return "AirTag";
    case BleTrackerFindMy: return "FindMy";
    case BleTrackerTile: return "Tile";
    case BleTrackerSmartTag: return "SmartTag";
    case BleTrackerChipolo: return "Chipolo";
    case BleTrackerUnknown: return "Unknown Tracker";
    default: return "None";
    }
}

const char* ble_scanner_get_spam_name(BleSpamType type) {
    switch (type) {
    case BleSpamApplePopup: return "Apple Popup Spam";
    case BleSpamAndroidPopup: return "Android Popup Spam";
    case BleSpamWindowsPopup: return "Windows Popup Spam";
    case BleSpamDenialOfService: return "BLE DoS";
    default: return "None";
    }
}

// ============================================================================
// Tracker Identification
// ============================================================================

BleTrackerType ble_scanner_identify_tracker(
    const uint8_t* manufacturer_data,
    size_t data_len,
    uint16_t manufacturer_id) {

    if (!manufacturer_data || data_len < 2) return BleTrackerNone;

    // Apple devices
    if (manufacturer_id == MANUFACTURER_APPLE && data_len >= 3) {
        uint8_t type = manufacturer_data[0];

        // AirTag / FindMy
        if (type == APPLE_TYPE_AIRTAG || type == APPLE_TYPE_FINDMY) {
            // AirTag has specific pattern
            if (data_len >= 25) {
                return BleTrackerAirTag;
            }
            return BleTrackerFindMy;
        }
    }

    // Samsung SmartTag is identified by its SmartThings Find service data
    // (0xFD5A) in ble_scanner_process_advertisement(); Samsung manufacturer
    // data alone is sent by every Galaxy phone/watch/earbud.

    // Tile is identified by its 0xFEED/0xFEEC service UUID / service data

    // Chipolo - uses specific manufacturer data pattern
    // Check for Chipolo signature

    // Generic tracker heuristic: small device, regular beacons, specific RSSI patterns
    // Could add ML-based detection here

    return BleTrackerNone;
}

// ============================================================================
// Spam Identification
// ============================================================================

BleSpamType ble_scanner_identify_spam(
    const uint8_t* manufacturer_data,
    size_t data_len,
    uint16_t manufacturer_id) {

    if (!manufacturer_data || data_len < 2) return BleSpamNone;

    // Apple popup payloads: proximity pairing (AirPods etc.) and nearby
    // action (setup popups). Nearby Info (0x10) is sent by every iPhone and
    // is not a popup.
    if (manufacturer_id == MANUFACTURER_APPLE) {
        uint8_t type = manufacturer_data[0];
        if (type == APPLE_TYPE_AIRPODS || type == APPLE_TYPE_NEARBY_ACTION) {
            return BleSpamApplePopup;
        }
    }

    // Microsoft Swift Pair (beacon ID 0x03). Other Microsoft beacons (CDP,
    // 0x01) come from ordinary Windows PCs.
    if (manufacturer_id == MANUFACTURER_MICROSOFT &&
        manufacturer_data[0] == MICROSOFT_BEACON_SWIFT_PAIR) {
        return BleSpamWindowsPopup;
    }

    // Google Fast Pair is carried in service data (0xFE2C), handled by the caller.
    return BleSpamNone;
}

// ============================================================================
// Popup Spam Rate Detection
// ============================================================================

// Returns true if `category` popups have come from at least
// BLE_SPAM_NEW_ADDR_THRESHOLD distinct addresses within BLE_SPAM_WINDOW_MS.
// Caller holds scanner->mutex.
static bool ble_scanner_spam_rate_exceeded(
    BleScanner* scanner,
    BleSpamType category,
    const uint8_t* mac) {

    if (category <= BleSpamNone || category > BleSpamDenialOfService) return false;

    BleSpamWindow* w = &scanner->spam_window[category];
    uint32_t now = furi_get_tick();

    if (w->new_addr_count == 0 || (now - w->window_start) > BLE_SPAM_WINDOW_MS) {
        w->window_start = now;
        w->new_addr_count = 0;
    }

    // Count an address only if not among the most recently seen ones, so one
    // real device advertising repeatedly does not add up.
    bool recent = false;
    for (int i = 0; i < BLE_SPAM_RECENT_ADDRS; i++) {
        if (memcmp(w->recent[i], mac, 6) == 0) {
            recent = true;
            break;
        }
    }
    if (!recent) {
        memcpy(w->recent[w->recent_head], mac, 6);
        w->recent_head = (w->recent_head + 1) % BLE_SPAM_RECENT_ADDRS;
        if (w->new_addr_count < UINT16_MAX) w->new_addr_count++;
    }

    return w->new_addr_count >= BLE_SPAM_NEW_ADDR_THRESHOLD;
}

// ============================================================================
// Following Detection
// ============================================================================

// Most recent sighting of a history entry (the slot written last).
static uint32_t following_last_seen(const DeviceHistoryEntry* entry) {
    uint8_t newest = (entry->timestamp_head + FOLLOWING_TIMESTAMPS - 1) % FOLLOWING_TIMESTAMPS;
    return entry->timestamps[newest];
}

// NOTE on what this rule means: FOLLOWING_THRESHOLD_COUNT sightings within
// FOLLOWING_TIME_WINDOW_MS. The Flipper has no position source, so a device
// that simply sits next to a stationary user also meets it. That is left as
// it is on purpose: telling "follows me" from "is near me" needs the user's
// movement, which only the phone has, and making the rule stricter here could
// only hide real followers.
bool ble_scanner_check_device_following(BleScanner* scanner, const uint8_t* mac) {
    if (!scanner->config.detect_following) return false;

    uint32_t now = furi_get_tick();
    uint32_t window = furi_ms_to_ticks(FOLLOWING_TIME_WINDOW_MS);

    // Find the entry for this MAC. While searching, expire entries not seen
    // within the window (their sightings can no longer count) and remember a
    // free slot and the least recently seen entry.
    DeviceHistoryEntry* entry = NULL;
    int free_slot = -1;
    int oldest_slot = -1;
    uint32_t oldest_age = 0;

    for (int i = 0; i < MAX_DEVICE_HISTORY; i++) {
        DeviceHistoryEntry* e = &scanner->device_history[i];
        if (e->valid) {
            if (memcmp(e->mac, mac, 6) == 0) {
                entry = e;
                break;
            }
            uint32_t age = now - following_last_seen(e);
            if (age > window) {
                e->valid = false;
                if (scanner->history_count > 0) scanner->history_count--;
                if (free_slot < 0) free_slot = i;
            } else if (oldest_slot < 0 || age > oldest_age) {
                oldest_slot = i;
                oldest_age = age;
            }
        } else if (free_slot < 0) {
            free_slot = i;
        }
    }

    if (!entry) {
        bool reuse = false;
        if (free_slot < 0) {
            // Table full of live entries: replace the least recently seen one
            free_slot = (oldest_slot >= 0) ? oldest_slot : 0;
            reuse = true;
        }
        entry = &scanner->device_history[free_slot];
        memcpy(entry->mac, mac, 6);
        entry->timestamp_count = 0;
        entry->timestamp_head = 0;
        entry->valid = true;
        if (!reuse && scanner->history_count < MAX_DEVICE_HISTORY) {
            scanner->history_count++;
        }
    }

    // Add timestamp
    entry->timestamps[entry->timestamp_head] = now;
    entry->timestamp_head = (entry->timestamp_head + 1) % FOLLOWING_TIMESTAMPS;
    if (entry->timestamp_count < FOLLOWING_TIMESTAMPS) {
        entry->timestamp_count++;
    }

    // Count the stored sightings that fall inside the window (not just the
    // oldest stored one: a stale sighting must not hide recent ones)
    uint8_t recent = 0;
    for (uint8_t i = 0; i < entry->timestamp_count; i++) {
        uint8_t idx = (entry->timestamp_head + FOLLOWING_TIMESTAMPS - 1 - i) % FOLLOWING_TIMESTAMPS;
        if ((now - entry->timestamps[idx]) <= window) recent++;
    }

    return recent >= FOLLOWING_THRESHOLD_COUNT;
}

// ============================================================================
// Advertisement Processing (for external hardware data)
// ============================================================================
// This function processes BLE advertisement data received from external hardware
// (ESP32, nRF, etc.) and performs tracker/spam identification.
//
// IMPORTANT: This is the primary entry point for BLE device analysis. Since
// the Flipper Zero cannot perform native BLE scanning, external hardware must
// call this function with parsed advertisement data.
//
// Expected data flow:
// 1. ESP32/nRF receives BLE advertisement
// 2. External module sends data to Flipper via UART (see external_radio.h)
// 3. ExternalRadioManager receives ExtRadioRespBleDevice response
// 4. Handler calls ble_scanner_process_advertisement() with parsed data
// 5. This function identifies trackers/spam and invokes the scanner callback
// 6. Callback reaches scheduler_ble_callback_impl() which notifies the app

void ble_scanner_process_advertisement(
    BleScanner* scanner,
    const uint8_t* address,
    uint8_t address_type,
    int8_t rssi,
    const uint8_t* adv_data,
    size_t adv_data_len) {

    if (!scanner || !address) return;

    // Filter by RSSI threshold
    if (rssi < scanner->config.rssi_threshold) return;

    // Parse advertisement data (no scanner state needed yet)
    BleDeviceExtended device = {0};
    memcpy(device.base.mac_address, address, 6);
    device.base.rssi = rssi;
    device.base.address_type = address_type;
    device.last_seen = furi_get_tick();

    // Parse AD structures
    size_t offset = 0;
    uint16_t manufacturer_id = 0;
    const uint8_t* manufacturer_data = NULL;
    size_t manufacturer_data_len = 0;
    bool has_tile_service = false;
    bool has_chipolo_service = false;
    bool has_smarttag_service = false;
    bool has_fastpair_service = false;

    while (adv_data && offset < adv_data_len) {
        uint8_t len = adv_data[offset];
        if (len == 0 || offset + len >= adv_data_len) break;

        uint8_t type = adv_data[offset + 1];
        const uint8_t* data = &adv_data[offset + 2];
        size_t data_len = len - 1;

        switch (type) {
        case 0x09:  // Complete Local Name
        case 0x08:  // Shortened Local Name
            if (data_len < sizeof(device.base.name)) {
                memcpy(device.base.name, data, data_len);
            }
            break;

        case 0xFF:  // Manufacturer Specific Data
            if (data_len >= 2) {
                manufacturer_id = data[0] | (data[1] << 8);
                manufacturer_data = data + 2;
                manufacturer_data_len = data_len - 2;

                device.base.manufacturer_id[0] = data[0];
                device.base.manufacturer_id[1] = data[1];
                device.base.manufacturer_data_len = (data_len - 2 < 32) ? data_len - 2 : 32;
                memcpy(device.base.manufacturer_data, data + 2, device.base.manufacturer_data_len);
            }
            break;

        case 0x02:  // Incomplete 16-bit UUIDs
        case 0x03:  // Complete 16-bit UUIDs
            // Parse 16-bit service UUIDs for tracker detection
            for (size_t i = 0; i + 1 < data_len; i += 2) {
                uint16_t uuid16 = data[i] | (data[i + 1] << 8);
                if (uuid16 == TILE_SERVICE_UUID_FEED || uuid16 == TILE_SERVICE_UUID_FEEC) {
                    has_tile_service = true;
                }
                if (uuid16 == CHIPOLO_SERVICE_UUID) {
                    has_chipolo_service = true;
                }
            }
            break;

        case 0x16:  // Service Data - 16-bit UUID
            if (data_len >= 2) {
                uint16_t uuid16 = data[0] | (data[1] << 8);
                if (uuid16 == SERVICE_DATA_SMARTTAG) {
                    has_smarttag_service = true;
                } else if (uuid16 == SERVICE_DATA_TILE || uuid16 == TILE_SERVICE_UUID_FEEC) {
                    has_tile_service = true;
                } else if (uuid16 == SERVICE_DATA_FASTPAIR) {
                    has_fastpair_service = true;
                }
            }
            break;

        case 0x06:  // Incomplete 128-bit UUIDs
        case 0x07:  // Complete 128-bit UUIDs
            if (data_len >= 16 && device.base.service_uuid_count < 4) {
                memcpy(device.base.service_uuids[device.base.service_uuid_count], data, 16);
                device.base.service_uuid_count++;
            }
            break;

        case 0x01:  // Flags
            if (data_len >= 1) {
                device.base.is_connectable = (data[0] & 0x02) != 0;
            }
            break;
        }

        offset += len + 1;
    }

    // Identify tracker (using manufacturer data)
    device.tracker_type = ble_scanner_identify_tracker(
        manufacturer_data, manufacturer_data_len, manufacturer_id);

    // Also check service UUIDs for trackers that don't use manufacturer data
    if (device.tracker_type == BleTrackerNone) {
        if (has_smarttag_service) {
            device.tracker_type = BleTrackerSmartTag;
            FURI_LOG_D(TAG, "SmartTag detected via SmartThings Find service data");
        } else if (has_tile_service) {
            device.tracker_type = BleTrackerTile;
            FURI_LOG_D(TAG, "Tile tracker detected via service UUID");
        } else if (has_chipolo_service) {
            device.tracker_type = BleTrackerChipolo;
            FURI_LOG_D(TAG, "Chipolo tracker detected via service UUID");
        }
    }

    // Popup category of this advertisement (not spam by itself)
    BleSpamType popup = ble_scanner_identify_spam(
        manufacturer_data, manufacturer_data_len, manufacturer_id);
    if (popup == BleSpamNone && has_fastpair_service) {
        popup = BleSpamAndroidPopup;
    }

    furi_mutex_acquire(scanner->mutex, FuriWaitForever);

    // Spam only when the popup category floods from many addresses
    device.spam_type = (popup != BleSpamNone &&
                        ble_scanner_spam_rate_exceeded(scanner, popup, address)) ?
                           popup :
                           BleSpamNone;

    // Check for following
    device.is_following = ble_scanner_check_device_following(scanner, address);

    // Update stats
    scanner->stats.total_devices_seen++;
    if (device.tracker_type != BleTrackerNone) {
        scanner->stats.trackers_detected++;
    }
    if (device.spam_type != BleSpamNone) {
        scanner->stats.spam_detected++;
    }

    BleScanCallback callback = scanner->config.callback;
    void* callback_context = scanner->config.callback_context;

    furi_mutex_release(scanner->mutex);

    // Invoke callback without holding scanner->mutex (it takes scheduler locks)
    if (callback) {
        callback(&device, callback_context);
    }

    if (device.tracker_type != BleTrackerNone) {
        FURI_LOG_I(TAG, "Tracker detected: %s (RSSI: %d)",
            ble_scanner_get_tracker_name(device.tracker_type), rssi);
    }
    if (device.spam_type != BleSpamNone) {
        FURI_LOG_W(TAG, "BLE Spam detected: %s",
            ble_scanner_get_spam_name(device.spam_type));
    }
}
