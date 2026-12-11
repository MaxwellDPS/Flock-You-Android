#pragma once

#include "ble_scanner.h"

// ============================================================================
// BLE Scanner Internal Header
// ============================================================================
// Shared definitions between ble_scanner.c and ble_tracker_detect.c
// This header is NOT part of the public API.
//
// The Flipper's own radio cannot supply BLE advertisements to a FAP (see the
// top of ble_scanner.c), so this module only analyses advertisements that an
// external radio delivers through ble_scanner_process_advertisement().

#define TAG "BleScanner"

// ============================================================================
// Manufacturer IDs
// ============================================================================

#define MANUFACTURER_APPLE      0x004C
#define MANUFACTURER_SAMSUNG    0x0075
#define MANUFACTURER_MICROSOFT  0x0006
#define MANUFACTURER_GOOGLE     0x00E0

// Apple continuity message types
#define APPLE_TYPE_AIRDROP      0x05
#define APPLE_TYPE_AIRPODS      0x07
#define APPLE_TYPE_AIRPLAY      0x09
#define APPLE_TYPE_AIRTAG       0x12
#define APPLE_TYPE_NEARBY       0x10
#define APPLE_TYPE_NEARBY_ACTION 0x0F  // Setup / pairing popups (used by popup spam)
#define APPLE_TYPE_FINDMY       0x12

// Microsoft Beacon ID for Swift Pair (CDP beacons from every Windows PC use 0x01)
#define MICROSOFT_BEACON_SWIFT_PAIR 0x03

// 16-bit service data UUIDs
#define SERVICE_DATA_SMARTTAG   0xFD5A  // Samsung SmartThings Find (SmartTag)
#define SERVICE_DATA_TILE       0xFEED  // Tile
#define SERVICE_DATA_FASTPAIR   0xFE2C  // Google Fast Pair

// ============================================================================
// Popup Spam Rate Detection
// ============================================================================
// A single popup advertisement is normal (real AirPods, Fast Pair headsets,
// Swift Pair mice). Popup spam (e.g. Flipper "BLE spam") sends them from a new
// random address every few tens of ms. Flag spam only when many distinct
// addresses send the same popup category within a short window.

#define BLE_SPAM_WINDOW_MS      10000
#define BLE_SPAM_NEW_ADDR_THRESHOLD 20
#define BLE_SPAM_RECENT_ADDRS   8

typedef struct {
    uint32_t window_start;
    uint16_t new_addr_count;
    uint8_t recent[BLE_SPAM_RECENT_ADDRS][6];
    uint8_t recent_head;
} BleSpamWindow;

// ============================================================================
// Device History for Following Detection
// ============================================================================

#define MAX_DEVICE_HISTORY 64
#define FOLLOWING_THRESHOLD_COUNT 5
#define FOLLOWING_TIME_WINDOW_MS 300000  // 5 minutes

#define FOLLOWING_TIMESTAMPS 8

typedef struct {
    uint8_t mac[6];
    uint32_t timestamps[FOLLOWING_TIMESTAMPS];  // Rolling buffer of detection times
    uint8_t timestamp_count;
    uint8_t timestamp_head;
    bool valid;
} DeviceHistoryEntry;

// ============================================================================
// Scanner Structure
// ============================================================================

struct BleScanner {
    BleScannerConfig config;
    BleScannerStats stats;

    // Device history for following detection
    DeviceHistoryEntry device_history[MAX_DEVICE_HISTORY];
    uint8_t history_count;

    // Popup spam rate windows, indexed by BleSpamType
    BleSpamWindow spam_window[BleSpamDenialOfService + 1];

    FuriMutex* mutex;
};

// ============================================================================
// Internal Functions (implemented in ble_tracker_detect.c)
// ============================================================================

/**
 * Check if a device appears to be following the user.
 * Updates device history and returns true if following pattern detected.
 */
bool ble_scanner_check_device_following(BleScanner* scanner, const uint8_t* mac);
