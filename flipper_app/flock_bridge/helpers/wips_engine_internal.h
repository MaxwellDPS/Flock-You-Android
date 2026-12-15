#pragma once

#include "wips_engine.h"
#include <string.h>
#include <stdlib.h>

// ============================================================================
// Internal Constants
// ============================================================================

#define TAG "FlockWips"

#define MAX_KNOWN_NETWORKS 64
#define MAX_DEAUTH_RECORDS 32
#define MAX_PROBE_RESPONSES 32
#define MAX_ALERT_RECORDS 32

// The same alert (type + primary BSSID) is not re-emitted within this window,
// so a condition seen on every scan does not flood the phone.
#define WIPS_ALERT_DEDUPE_MS (5 * 60 * 1000)

// Karma: one BSSID answering probes for this many distinct SSIDs
#define WIPS_KARMA_DISTINCT_SSIDS 3

// ============================================================================
// Internal Structures
// ============================================================================

typedef struct {
    char ssid[33];
    uint8_t bssid[6];
    int8_t rssi;
    uint8_t security;   // WifiSecurityType
    uint8_t channel;    // 1-14: 2.4 GHz, 36+: 5 GHz
    uint32_t last_seen;
    bool valid;
} KnownNetwork;

typedef struct {
    uint8_t type;       // WipsAlertType
    uint8_t severity;   // WipsSeverity of the alert last emitted
    uint8_t bssid[6];
    uint32_t last_emitted;
    bool valid;
} WipsAlertRecord;

typedef struct {
    uint8_t bssid[6];
    uint8_t client_mac[6];
    uint32_t timestamp;
    uint16_t count;     // Frames this record stands for (reports are aggregated by the radio)
    bool valid;
} DeauthRecord;

typedef struct {
    uint8_t bssid[6];
    char ssid[33];
    uint32_t timestamp;
    bool valid;
} ProbeResponseRecord;

struct FlockWipsEngine {
    WipsConfig config;
    WipsStats stats;

    KnownNetwork known_networks[MAX_KNOWN_NETWORKS];
    uint8_t known_network_count;

    DeauthRecord deauth_records[MAX_DEAUTH_RECORDS];
    uint8_t deauth_record_head;

    ProbeResponseRecord probe_responses[MAX_PROBE_RESPONSES];
    uint8_t probe_response_head;

    WipsAlertRecord alert_records[MAX_ALERT_RECORDS];
    uint8_t alert_record_head;

    FuriMutex* mutex;
};

// ============================================================================
// Internal Helper Functions
// ============================================================================

/**
 * Compare two MAC addresses for equality.
 */
static inline bool mac_equals(const uint8_t* mac1, const uint8_t* mac2) {
    return memcmp(mac1, mac2, 6) == 0;
}

/**
 * Emit a WIPS alert through the configured callback, unless the same alert
 * (type + first BSSID) was emitted within WIPS_ALERT_DEDUPE_MS at the same or
 * a higher severity. An alert of higher severity than the one last emitted is
 * never suppressed (a deauth flood must get through after a single-deauth
 * notice for the same AP).
 * Returns true if the alert was emitted.
 */
bool wips_emit_alert(
    FlockWipsEngine* engine,
    WipsAlertType type,
    WipsSeverity severity,
    const char* ssid,
    const uint8_t bssids[][6],
    uint8_t bssid_count,
    const char* description);

// ============================================================================
// Detector Functions (implemented in wips_detectors.c)
// ============================================================================

/**
 * Check if an SSID matches suspicious open network patterns.
 */
bool wips_is_suspicious_open_ssid(const char* ssid);

/**
 * Detect evil twin attacks: a network whose SSID matches a known network on a
 * different BSSID with different security (or, at low severity, a different
 * vendor OUI). Multiple APs with the same SSID and security are normal
 * (mesh, enterprise, multi-band) and are not reported.
 * Must be called before wips_update_known_networks() for this network.
 * Returns 1 if alert was generated, 0 otherwise.
 */
uint8_t wips_detect_evil_twin(
    FlockWipsEngine* engine,
    const FlockWifiNetwork* network);

/**
 * Detect weak encryption (WEP).
 * Returns 1 if alert was generated, 0 otherwise.
 */
uint8_t wips_detect_weak_encryption(
    FlockWipsEngine* engine,
    const FlockWifiNetwork* network);

/**
 * Detect suspicious open networks (honeypots).
 * Returns 1 if alert was generated, 0 otherwise.
 */
uint8_t wips_detect_suspicious_open(
    FlockWipsEngine* engine,
    const FlockWifiNetwork* network);

/**
 * Detect strong hidden networks.
 * Returns 1 if alert was generated, 0 otherwise.
 */
uint8_t wips_detect_hidden_strong(
    FlockWipsEngine* engine,
    const FlockWifiNetwork* network);

/**
 * Check for a deauth flood on `bssid` based on the recorded frames.
 * Called after recording a deauth report. Returns true if the flood threshold
 * was reached (whether or not the alert was suppressed as a repeat).
 */
bool wips_check_deauth_attack(
    FlockWipsEngine* engine,
    const uint8_t* bssid);

/**
 * Check for a karma attack: `bssid` answering for `ssid` in addition to the
 * SSIDs already recorded for it. Called BEFORE the (bssid, ssid) pair is
 * recorded.
 */
void wips_check_karma_attack(
    FlockWipsEngine* engine,
    const uint8_t* bssid,
    const char* ssid);

/**
 * Check for karma, then remember that `bssid` advertised / answered for
 * `ssid`. Empty SSIDs are ignored; a pair already known is refreshed, not
 * stored twice. Caller holds engine->mutex.
 */
void wips_record_bssid_ssid(
    FlockWipsEngine* engine,
    const uint8_t* bssid,
    const char* ssid);

/**
 * Update known networks database with a new observation.
 */
void wips_update_known_networks(
    FlockWipsEngine* engine,
    const FlockWifiNetwork* network,
    uint32_t timestamp);
