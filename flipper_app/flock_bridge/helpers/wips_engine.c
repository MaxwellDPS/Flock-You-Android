#include "wips_engine_internal.h"
#include <stdio.h>

// ============================================================================
// Alert Emission
// ============================================================================

// Emit an alert, deduplicated per (type, dedupe_key). dedupe_key is 6 bytes;
// NULL = the first BSSID of the alert.
static bool wips_emit_alert_keyed(
    FlockWipsEngine* engine,
    WipsAlertType type,
    WipsSeverity severity,
    const char* ssid,
    const uint8_t bssids[][6],
    uint8_t bssid_count,
    const char* description,
    const uint8_t* dedupe_key) {

    uint32_t now = furi_get_tick();
    static const uint8_t no_bssid[6] = {0};
    const uint8_t* key_bssid =
        dedupe_key ? dedupe_key : ((bssid_count > 0) ? bssids[0] : no_bssid);

    // Suppress repeats of the same alert within the dedupe window - unless
    // this one is more severe than what was reported (escalation gets through)
    for (uint8_t i = 0; i < MAX_ALERT_RECORDS; i++) {
        WipsAlertRecord* r = &engine->alert_records[i];
        if (r->valid && r->type == (uint8_t)type && mac_equals(r->bssid, key_bssid)) {
            // WipsSeverity counts down: Critical = 0 ... Info = 4, so "not
            // more severe than last time" is a numerically greater-or-equal value
            if ((now - r->last_emitted) < furi_ms_to_ticks(WIPS_ALERT_DEDUPE_MS) &&
                (uint8_t)severity >= r->severity) {
                return false;
            }
            r->valid = false;  // expired or escalated; re-recorded below
        }
    }
    WipsAlertRecord* rec = &engine->alert_records[engine->alert_record_head];
    rec->type = (uint8_t)type;
    rec->severity = (uint8_t)severity;
    memcpy(rec->bssid, key_bssid, 6);
    rec->last_emitted = now;
    rec->valid = true;
    engine->alert_record_head = (engine->alert_record_head + 1) % MAX_ALERT_RECORDS;

    FlockWipsAlert alert = {0};
    alert.timestamp = furi_get_tick() / 1000; // Seconds since boot
    alert.alert_type = type;
    alert.severity = severity;

    if (ssid) {
        strncpy(alert.ssid, ssid, sizeof(alert.ssid) - 1);
    }

    alert.bssid_count = bssid_count > 4 ? 4 : bssid_count;
    for (uint8_t i = 0; i < alert.bssid_count; i++) {
        memcpy(alert.bssids[i], bssids[i], 6);
    }

    if (description) {
        strncpy(alert.description, description, sizeof(alert.description) - 1);
    }

    engine->stats.total_alerts++;

    if (engine->config.alert_callback) {
        engine->config.alert_callback(&alert, engine->config.callback_context);
    }
    return true;
}

bool wips_emit_alert(
    FlockWipsEngine* engine,
    WipsAlertType type,
    WipsSeverity severity,
    const char* ssid,
    const uint8_t bssids[][6],
    uint8_t bssid_count,
    const char* description) {
    return wips_emit_alert_keyed(
        engine, type, severity, ssid, bssids, bssid_count, description, NULL);
}

// ============================================================================
// Engine Lifecycle
// ============================================================================

FlockWipsEngine* flock_wips_engine_alloc(void) {
    FlockWipsEngine* engine = malloc(sizeof(FlockWipsEngine));
    if (!engine) return NULL;

    memset(engine, 0, sizeof(FlockWipsEngine));

    // Default configuration
    engine->config.detect_evil_twin = true;
    engine->config.detect_deauth = true;
    engine->config.detect_karma = true;
    engine->config.detect_rogue_ap = true;
    engine->config.detect_hidden_strong = true;
    engine->config.detect_weak_encryption = true;
    engine->config.detect_suspicious_open = true;
    engine->config.hidden_strong_rssi_threshold = -55;
    engine->config.deauth_detection_window_ms = 5000;
    // Frames OBSERVED per window for the Critical "flood" alert. The ESP32
    // monitor hops 13 channels and pauses for scans, so it hears one channel
    // for well under a tenth of the window: 5 observed frames correspond to a
    // sustained flood of tens of frames on air. (10 was only reachable by
    // floods above ~35 frames/s.) Lowering this makes the detector more
    // sensitive, never less; sub-threshold deauths alert at High regardless.
    engine->config.deauth_threshold_count = 5;

    engine->mutex = furi_mutex_alloc(FuriMutexTypeNormal);

    return engine;
}

void flock_wips_engine_free(FlockWipsEngine* engine) {
    if (!engine) return;

    if (engine->mutex) {
        furi_mutex_free(engine->mutex);
    }

    free(engine);
}

// ============================================================================
// Configuration
// ============================================================================

void flock_wips_engine_configure(FlockWipsEngine* engine, const WipsConfig* config) {
    if (!engine || !config) return;

    furi_mutex_acquire(engine->mutex, FuriWaitForever);
    memcpy(&engine->config, config, sizeof(WipsConfig));
    furi_mutex_release(engine->mutex);
}

void flock_wips_engine_set_callback(
    FlockWipsEngine* engine,
    WipsAlertCallback callback,
    void* context) {

    if (!engine) return;

    furi_mutex_acquire(engine->mutex, FuriWaitForever);
    engine->config.alert_callback = callback;
    engine->config.callback_context = context;
    furi_mutex_release(engine->mutex);
}

// ============================================================================
// Analysis Entry Point
// ============================================================================

uint8_t flock_wips_engine_analyze(
    FlockWipsEngine* engine,
    const FlockWifiScanResult* scan_result) {

    if (!engine || !scan_result) return 0;

    furi_mutex_acquire(engine->mutex, FuriWaitForever);

    uint8_t alert_count = 0;

    // Clamp network_count to prevent buffer overflows
    uint8_t safe_network_count = scan_result->network_count;
    if (safe_network_count > MAX_WIFI_NETWORKS) {
        safe_network_count = MAX_WIFI_NETWORKS;
    }

    for (uint8_t i = 0; i < safe_network_count; i++) {
        const FlockWifiNetwork* net = &scan_result->networks[i];

        // Handle hidden networks (empty SSID)
        if (net->ssid[0] == '\0') {
            alert_count += wips_detect_hidden_strong(engine, net);
            continue;
        }

        // Run detection algorithms (evil twin compares against networks seen
        // so far, so it runs before this network is recorded)
        alert_count += wips_detect_evil_twin(engine, net);
        alert_count += wips_detect_weak_encryption(engine, net);
        alert_count += wips_detect_suspicious_open(engine, net);

        // Karma: one BSSID advertising / answering for several SSIDs
        wips_record_bssid_ssid(engine, net->bssid, net->ssid);

        // Update known networks database
        wips_update_known_networks(engine, net, furi_get_tick());
    }

    furi_mutex_release(engine->mutex);
    return alert_count;
}

uint8_t flock_wips_engine_analyze_network(
    FlockWipsEngine* engine,
    const FlockWifiNetwork* network) {

    if (!engine || !network) return 0;

    furi_mutex_acquire(engine->mutex, FuriWaitForever);

    uint8_t alert_count = 0;
    if (network->ssid[0] == '\0') {
        alert_count += wips_detect_hidden_strong(engine, network);
    } else {
        alert_count += wips_detect_evil_twin(engine, network);
        alert_count += wips_detect_weak_encryption(engine, network);
        alert_count += wips_detect_suspicious_open(engine, network);
        // Karma: one BSSID advertising / answering for several SSIDs. The
        // caller must deliver a known BSSID again when it shows a new SSID.
        wips_record_bssid_ssid(engine, network->bssid, network->ssid);
        wips_update_known_networks(engine, network, furi_get_tick());
    }

    furi_mutex_release(engine->mutex);
    return alert_count;
}

// ============================================================================
// Frame Recording
// ============================================================================

void flock_wips_engine_record_deauth(
    FlockWipsEngine* engine,
    const uint8_t* bssid,
    const uint8_t* client_mac,
    uint32_t frame_count) {

    if (!engine || !bssid) return;
    if (frame_count == 0) frame_count = 1;

    furi_mutex_acquire(engine->mutex, FuriWaitForever);

    // Add to circular buffer
    DeauthRecord* record = &engine->deauth_records[engine->deauth_record_head];
    memcpy(record->bssid, bssid, 6);
    if (client_mac) {
        memcpy(record->client_mac, client_mac, 6);
    } else {
        memset(record->client_mac, 0, 6);
    }
    record->timestamp = furi_get_tick();
    record->count = (frame_count > UINT16_MAX) ? UINT16_MAX : (uint16_t)frame_count;
    record->valid = true;

    engine->deauth_record_head = (engine->deauth_record_head + 1) % MAX_DEAUTH_RECORDS;

    // Flood? (Critical alert)
    bool flood = wips_check_deauth_attack(engine, bssid);

    // Below the flood threshold the deauth is still reported at High, as every
    // deauth report was before the flood detector existed: a handful of
    // targeted deauths is exactly what a handshake capture or a forced
    // reconnect to a rogue AP looks like, and the monitor only sits on a given
    // channel for a fraction of the time, so "few observed" does not mean "few
    // sent". Repeats are suppressed per (AP, victim) pair for the dedupe
    // window, so a second victim of the same AP still alerts.
    if (!flood && engine->config.detect_deauth) {
        static const uint8_t broadcast[6] = {0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF};
        bool is_broadcast = client_mac && mac_equals(client_mac, broadcast);

        uint8_t bssids[2][6];
        memcpy(bssids[0], bssid, 6);
        uint8_t n = 1;
        uint8_t pair_key[6];
        memcpy(pair_key, bssid, 6);
        if (client_mac) {
            memcpy(bssids[1], client_mac, 6);
            n = 2;
            for (uint8_t i = 0; i < 6; i++) pair_key[i] ^= client_mac[i];
        }

        char desc[64];
        snprintf(desc, sizeof(desc), "Deauth frames observed (%lu)%s",
            (unsigned long)frame_count, is_broadcast ? ", broadcast" : "");
        wips_emit_alert_keyed(engine, WipsAlertDeauthAttack, WipsSeverityHigh,
            NULL, bssids, n, desc, pair_key);
    }

    furi_mutex_release(engine->mutex);
}

void flock_wips_engine_record_probe_response(
    FlockWipsEngine* engine,
    const uint8_t* bssid,
    const char* ssid) {

    if (!engine || !bssid || !ssid) return;

    furi_mutex_acquire(engine->mutex, FuriWaitForever);
    wips_record_bssid_ssid(engine, bssid, ssid);
    furi_mutex_release(engine->mutex);
}

// ============================================================================
// State Management
// ============================================================================

void flock_wips_engine_reset(FlockWipsEngine* engine) {
    if (!engine) return;

    furi_mutex_acquire(engine->mutex, FuriWaitForever);

    engine->known_network_count = 0;
    engine->deauth_record_head = 0;
    engine->probe_response_head = 0;
    engine->alert_record_head = 0;

    memset(engine->known_networks, 0, sizeof(engine->known_networks));
    memset(engine->deauth_records, 0, sizeof(engine->deauth_records));
    memset(engine->probe_responses, 0, sizeof(engine->probe_responses));
    memset(engine->alert_records, 0, sizeof(engine->alert_records));
    memset(&engine->stats, 0, sizeof(engine->stats));

    furi_mutex_release(engine->mutex);
}

void flock_wips_engine_get_stats(FlockWipsEngine* engine, WipsStats* stats) {
    if (!engine || !stats) return;

    furi_mutex_acquire(engine->mutex, FuriWaitForever);
    memcpy(stats, &engine->stats, sizeof(WipsStats));
    furi_mutex_release(engine->mutex);
}
