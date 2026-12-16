#pragma once

/**
 * wifi_scanner_internal.h - Internal definitions for WiFi scanner module
 *
 * This header is NOT part of the public API. It is used to share internal
 * definitions between wifi_scanner.c and wifi_deauth_detect.c.
 */

#include "wifi_scanner.h"
#include <string.h>
#include <stdlib.h>

// ============================================================================
// Internal Constants
// ============================================================================

#define WIFI_SCANNER_TAG "WifiScanner"

// A dual-band ESP32-C5 hears roughly twice the access points of a 2.4 GHz
// board. When the table is full a new network still goes to the phone; it
// replaces the entry not seen for longest if that one missed at least one
// scan, else the weakest entry if the new one is stronger, else it is only
// forwarded (wifi_deauth_detect.c). 96 entries x ~64 bytes.
#define MAX_NETWORKS 96
#define MAX_PROBES 32
// Remove networks not seen for this long. A dual-band C5 scan cycle (scan plus
// pause) takes ~16-18 s, so 30 s evicted an AP after one missed scan and it
// was then reported again as new. 60 s tolerates two missed scans.
#define NETWORK_TIMEOUT_MS 60000
// An entry older than this missed at least one C5 scan cycle (~20 s with the
// monitor on, flock_wifi_monitor.h) and may be replaced by a new network when
// the table is full.
#define NETWORK_STALE_MS 30000

// The ESP32 scans on its own once started and reports a scan-done every few
// seconds (firmware: a 2-8 s pause between scans plus the scan itself, which
// takes ~12 s on a dual-band ESP32-C5: a cycle of up to ~20 s). If nothing
// WiFi-related arrives for this long while the link is up, the ESP32 has most
// likely reset (it boots with scanning off but still answers heartbeats): send
// the start command again. 20 s was within one C5 cycle.
#define WIFI_REARM_TIMEOUT_MS 45000
// Retry interval while the start command has not been acknowledged
#define WIFI_START_RETRY_MS 2000

// Note: External radio protocol commands and structures are defined in
// ../../helpers/external_radio.h (included via wifi_scanner.h)

// ============================================================================
// Scanner Structure (Internal)
// ============================================================================

struct WifiScanner {
    WifiScannerConfig config;
    WifiScannerStats stats;

    // External radio
    ExternalRadioManager* radio;

    // State
    bool running;
    uint8_t current_channel;
    WifiScanMode current_scan_mode;
    // Tick of the last WiFi frame from the ESP32 (guarded by mutex)
    uint32_t last_result_tick;

    // Network list
    WifiNetworkExtended networks[MAX_NETWORKS];
    uint8_t network_count;

    // Recent probes (circular buffer)
    WifiProbeRequest probes[MAX_PROBES];
    uint8_t probe_head;

    // Thread and sync
    FuriThread* worker_thread;
    FuriMutex* mutex;
    volatile bool should_stop;
};

// ============================================================================
// Internal Functions - Frame Handlers (wifi_deauth_detect.c)
// ============================================================================

/**
 * Handle a WiFi network frame from ESP32.
 * Called with scanner mutex held.
 */
void wifi_scanner_handle_network(
    WifiScanner* scanner,
    const uint8_t* data,
    size_t len);

/**
 * Handle a probe request frame from ESP32.
 * Called with scanner mutex held.
 */
void wifi_scanner_handle_probe(
    WifiScanner* scanner,
    const uint8_t* data,
    size_t len);

/**
 * Handle a deauth frame from ESP32.
 * Called with scanner mutex held.
 */
void wifi_scanner_handle_deauth(
    WifiScanner* scanner,
    const uint8_t* data,
    size_t len);

/**
 * Handle scan complete notification from ESP32.
 * Called with scanner mutex held.
 */
void wifi_scanner_handle_scan_done(WifiScanner* scanner, const uint8_t* data, size_t len);
