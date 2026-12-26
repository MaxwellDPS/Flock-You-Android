#pragma once

#include "../protocol/flock_protocol.h"
#include <furi.h>

// ============================================================================
// WIPS (Wireless Intrusion Prevention System) Engine
// ============================================================================

/**
 * WIPS Engine for detecting WiFi-based attacks and anomalies.
 * Analyzes WiFi scan results to detect:
 * - Evil Twin attacks (same SSID, different BSSID)
 * - Deauthentication flood attacks
 * - Karma attacks (responding to all probe requests)
 * - Rogue access points
 * - Hidden networks with strong signals
 * - Weak encryption (WEP)
 * - Suspicious open networks
 */

typedef struct FlockWipsEngine FlockWipsEngine;

// Callback for WIPS alerts
typedef void (*WipsAlertCallback)(const FlockWipsAlert* alert, void* context);

// ============================================================================
// Configuration
// ============================================================================

typedef struct {
    bool detect_evil_twin;
    bool detect_deauth;
    bool detect_karma;
    bool detect_rogue_ap;
    bool detect_hidden_strong;
    bool detect_weak_encryption;
    bool detect_suspicious_open;

    int8_t hidden_strong_rssi_threshold;  // Default: -55 dBm
    uint32_t deauth_detection_window_ms;  // Default: 5000 ms
    uint8_t deauth_threshold_count;       // Default: 10 deauths

    WipsAlertCallback alert_callback;
    void* callback_context;
} WipsConfig;

// ============================================================================
// API
// ============================================================================

/**
 * Allocate a new WIPS engine with default configuration.
 */
FlockWipsEngine* flock_wips_engine_alloc(void);

/**
 * Free the WIPS engine.
 */
void flock_wips_engine_free(FlockWipsEngine* engine);

/**
 * Configure the WIPS engine.
 */
void flock_wips_engine_configure(FlockWipsEngine* engine, const WipsConfig* config);

/**
 * Set the alert callback.
 */
void flock_wips_engine_set_callback(
    FlockWipsEngine* engine,
    WipsAlertCallback callback,
    void* context);

/**
 * Analyze a WiFi scan result for threats.
 * Returns the number of alerts generated.
 */
uint8_t flock_wips_engine_analyze(
    FlockWipsEngine* engine,
    const FlockWifiScanResult* scan_result);

/**
 * Analyze one WiFi network as it is reported (scanners deliver networks one
 * at a time). Compares it against networks seen earlier. Alerts are
 * delivered through the callback; returns the number emitted.
 */
uint8_t flock_wips_engine_analyze_network(
    FlockWipsEngine* engine,
    const FlockWifiNetwork* network);

/**
 * Record observed deauthentication / disassociation frames.
 *
 * @param bssid        AP the frames claim to come from (6 bytes)
 * @param client_mac   Target station (6 bytes, FF:FF:FF:FF:FF:FF = broadcast), or NULL
 * @param frame_count  Number of frames this report stands for (the ESP32
 *                     reports an aggregated count per (BSSID, target) about
 *                     once a second); 0 is treated as 1
 *
 * Alerts come through the alert callback (WipsAlertDeauthAttack):
 *  - Critical "Deauth flood" when deauth_threshold_count frames for one BSSID
 *    fall within deauth_detection_window_ms;
 *  - otherwise Medium (High for a broadcast target) "Deauth frames observed",
 *    at most once per BSSID per 5 minutes. A later flood is still reported.
 *
 * The alert callback runs inside this call with the engine lock held: do not
 * call while holding a lock the callback takes (lock order: engine -> app).
 */
void flock_wips_engine_record_deauth(
    FlockWipsEngine* engine,
    const uint8_t* bssid,
    const uint8_t* client_mac,
    uint32_t frame_count);

/**
 * Record that `bssid` answered a probe for / advertised `ssid` (Karma
 * detection: one BSSID answering for 3+ distinct SSIDs -> High alert).
 * flock_wips_engine_analyze_network() records its network the same way, so
 * this is only needed for frames that are not delivered as networks.
 * Same locking rule as flock_wips_engine_record_deauth().
 */
void flock_wips_engine_record_probe_response(
    FlockWipsEngine* engine,
    const uint8_t* bssid,
    const char* ssid);

/**
 * Clear all learned network state.
 */
void flock_wips_engine_reset(FlockWipsEngine* engine);

/**
 * Get statistics about WIPS detections.
 */
typedef struct {
    uint32_t evil_twin_count;
    uint32_t deauth_count;
    uint32_t karma_count;
    uint32_t rogue_ap_count;
    uint32_t total_alerts;
} WipsStats;

void flock_wips_engine_get_stats(FlockWipsEngine* engine, WipsStats* stats);
