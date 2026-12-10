#include "wips_engine_internal.h"
#include <stdio.h>

// Pattern matching for suspicious SSIDs
bool wips_is_suspicious_open_ssid(const char* ssid) {
    const char* suspicious_patterns[] = {
        "free", "FREE", "Free",
        "public", "PUBLIC", "Public",
        "guest", "GUEST", "Guest",
        "wifi", "WiFi", "WIFI",
        "open", "OPEN", "Open",
        "hotspot", "Hotspot", "HOTSPOT",
        "starbucks", "Starbucks",
        "mcdonalds", "McDonald",
        "airport", "Airport",
        "hotel", "Hotel",
        NULL
    };

    for (int i = 0; suspicious_patterns[i] != NULL; i++) {
        if (strstr(ssid, suspicious_patterns[i]) != NULL) {
            return true;
        }
    }
    return false;
}

// Evil Twin Detection: same SSID as a known network on another BSSID, with
// different security (High) or, same security but a different vendor OUI on
// globally-administered addresses (Low). Same SSID + same security from the
// same vendor is a normal multi-AP / mesh deployment.
uint8_t wips_detect_evil_twin(
    FlockWipsEngine* engine,
    const FlockWifiNetwork* network) {

    if (!engine->config.detect_evil_twin) {
        return 0;
    }

    for (uint8_t k = 0; k < engine->known_network_count; k++) {
        const KnownNetwork* kn = &engine->known_networks[k];
        if (!kn->valid || strcmp(kn->ssid, network->ssid) != 0 ||
            mac_equals(kn->bssid, network->bssid)) {
            continue;
        }

        uint8_t bssids[2][6];
        memcpy(bssids[0], network->bssid, 6);  // newcomer first (dedupe key)
        memcpy(bssids[1], kn->bssid, 6);
        char desc[64];

        bool security_known = network->security != WifiSecurityUnknown &&
                              kn->security != WifiSecurityUnknown;
        if (security_known && network->security != kn->security) {
            snprintf(desc, sizeof(desc), "Same SSID, different security (%u vs %u)",
                network->security, kn->security);
            if (wips_emit_alert(engine, WipsAlertEvilTwin, WipsSeverityHigh,
                    network->ssid, bssids, 2, desc)) {
                engine->stats.evil_twin_count++;
                return 1;
            }
            return 0;
        }

        bool both_global = !(network->bssid[0] & 0x02) && !(kn->bssid[0] & 0x02);
        if (both_global && memcmp(network->bssid, kn->bssid, 3) != 0) {
            snprintf(desc, sizeof(desc), "Same SSID from different vendor AP");
            if (wips_emit_alert(engine, WipsAlertEvilTwin, WipsSeverityLow,
                    network->ssid, bssids, 2, desc)) {
                engine->stats.evil_twin_count++;
                return 1;
            }
            return 0;
        }
    }

    return 0;
}

// Weak Encryption Detection (WEP)
uint8_t wips_detect_weak_encryption(
    FlockWipsEngine* engine,
    const FlockWifiNetwork* network) {

    if (!engine->config.detect_weak_encryption) {
        return 0;
    }

    if (network->security != WifiSecurityWEP) {
        return 0;
    }

    uint8_t bssid_array[1][6];
    memcpy(bssid_array[0], network->bssid, 6);

    char desc[64];
    snprintf(desc, sizeof(desc), "Using deprecated WEP encryption");
    return wips_emit_alert(engine, WipsAlertWeakEncryption, WipsSeverityLow,
               network->ssid, bssid_array, 1, desc) ? 1 : 0;
}

// Suspicious Open Network Detection (honeypots)
uint8_t wips_detect_suspicious_open(
    FlockWipsEngine* engine,
    const FlockWifiNetwork* network) {

    if (!engine->config.detect_suspicious_open) {
        return 0;
    }

    if (network->security != WifiSecurityOpen) {
        return 0;
    }

    if (!wips_is_suspicious_open_ssid(network->ssid)) {
        return 0;
    }

    uint8_t bssid_array[1][6];
    memcpy(bssid_array[0], network->bssid, 6);

    char desc[64];
    snprintf(desc, sizeof(desc), "Suspicious open network - possible honeypot");
    return wips_emit_alert(engine, WipsAlertSuspiciousOpenNetwork, WipsSeverityMedium,
               network->ssid, bssid_array, 1, desc) ? 1 : 0;
}

// Hidden Network Detection (strong signal)
uint8_t wips_detect_hidden_strong(
    FlockWipsEngine* engine,
    const FlockWifiNetwork* network) {

    if (!engine->config.detect_hidden_strong) {
        return 0;
    }

    // Only check networks with empty SSID (hidden)
    if (network->ssid[0] != '\0') {
        return 0;
    }

    if (network->rssi <= engine->config.hidden_strong_rssi_threshold) {
        return 0;
    }

    uint8_t bssid_array[1][6];
    memcpy(bssid_array[0], network->bssid, 6);

    char desc[64];
    snprintf(desc, sizeof(desc), "Strong hidden network (%d dBm)", network->rssi);
    return wips_emit_alert(engine, WipsAlertHiddenNetworkStrong, WipsSeverityMedium,
               "[Hidden]", bssid_array, 1, desc) ? 1 : 0;
}

// Deauth Attack Detection (flood detection)
void wips_check_deauth_attack(
    FlockWipsEngine* engine,
    const uint8_t* bssid) {

    if (!engine->config.detect_deauth) {
        return;
    }

    uint32_t now = furi_get_tick();
    uint32_t window = engine->config.deauth_detection_window_ms;
    uint8_t count = 0;

    // Count recent deauth frames for this BSSID within the detection window
    // (frames from unrelated APs must not add up to a flood on this one)
    for (uint8_t i = 0; i < MAX_DEAUTH_RECORDS; i++) {
        if (engine->deauth_records[i].valid &&
            mac_equals(engine->deauth_records[i].bssid, bssid) &&
            (now - engine->deauth_records[i].timestamp) < furi_ms_to_ticks(window)) {
            count++;
        }
    }

    if (count >= engine->config.deauth_threshold_count) {
        uint8_t bssid_array[1][6];
        memcpy(bssid_array[0], bssid, 6);

        char desc[64];
        snprintf(desc, sizeof(desc), "Deauth flood: %d frames in %dms", count, (int)window);
        if (wips_emit_alert(engine, WipsAlertDeauthAttack, WipsSeverityCritical,
                NULL, bssid_array, 1, desc)) {
            engine->stats.deauth_count++;
        }

        // Clear this BSSID's records so the count restarts for it
        for (uint8_t i = 0; i < MAX_DEAUTH_RECORDS; i++) {
            if (mac_equals(engine->deauth_records[i].bssid, bssid)) {
                engine->deauth_records[i].valid = false;
            }
        }
    }
}

// Karma Attack Detection (responding to all probes)
void wips_check_karma_attack(
    FlockWipsEngine* engine,
    const uint8_t* bssid,
    const char* ssid) {

    if (!engine->config.detect_karma) {
        return;
    }

    // Count DISTINCT SSIDs this BSSID has answered for, including this one.
    // (Repeated responses for the same SSID must not count more than once.)
    const char* distinct[WIPS_KARMA_DISTINCT_SSIDS];
    uint8_t different_ssids = 0;
    distinct[different_ssids++] = ssid;

    for (uint8_t i = 0; i < MAX_PROBE_RESPONSES &&
                        different_ssids < WIPS_KARMA_DISTINCT_SSIDS; i++) {
        const ProbeResponseRecord* r = &engine->probe_responses[i];
        if (!r->valid || !mac_equals(r->bssid, bssid)) continue;
        bool seen = false;
        for (uint8_t d = 0; d < different_ssids; d++) {
            if (strcmp(distinct[d], r->ssid) == 0) {
                seen = true;
                break;
            }
        }
        if (!seen) distinct[different_ssids++] = r->ssid;
    }

    // Threshold: one AP answering for 3+ distinct SSIDs indicates Karma
    if (different_ssids >= WIPS_KARMA_DISTINCT_SSIDS) {
        uint8_t bssid_array[1][6];
        memcpy(bssid_array[0], bssid, 6);

        char desc[64];
        snprintf(desc, sizeof(desc), "AP responding to %d+ different probe requests", different_ssids);
        if (wips_emit_alert(engine, WipsAlertKarmaAttack, WipsSeverityHigh,
                ssid, bssid_array, 1, desc)) {
            engine->stats.karma_count++;
        }
    }
}

// Known Networks Management
void wips_update_known_networks(
    FlockWipsEngine* engine,
    const FlockWifiNetwork* network,
    uint32_t timestamp) {

    // Search for existing entry
    for (uint8_t k = 0; k < engine->known_network_count; k++) {
        if (mac_equals(engine->known_networks[k].bssid, network->bssid)) {
            // Update existing entry
            engine->known_networks[k].rssi = network->rssi;
            engine->known_networks[k].last_seen = timestamp;
            return;
        }
    }

    // Add new entry; when full, replace the least recently seen one
    KnownNetwork* kn = NULL;
    if (engine->known_network_count < MAX_KNOWN_NETWORKS) {
        kn = &engine->known_networks[engine->known_network_count++];
    } else {
        uint8_t oldest = 0;
        for (uint8_t k = 1; k < MAX_KNOWN_NETWORKS; k++) {
            if ((timestamp - engine->known_networks[k].last_seen) >
                (timestamp - engine->known_networks[oldest].last_seen)) {
                oldest = k;
            }
        }
        kn = &engine->known_networks[oldest];
    }
    {
        strncpy(kn->ssid, network->ssid, sizeof(kn->ssid) - 1);
        kn->ssid[sizeof(kn->ssid) - 1] = '\0';
        memcpy(kn->bssid, network->bssid, 6);
        kn->rssi = network->rssi;
        kn->security = network->security;
        kn->last_seen = timestamp;
        kn->valid = true;
    }
}
