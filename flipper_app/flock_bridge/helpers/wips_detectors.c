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

// One access point's radios on two bands: a dual-band AP often offers WPA2 on
// 2.4 GHz and WPA2/WPA3 transition (reported as WPA3) on 5 GHz, and its BSSIDs
// differ only in the last two bytes (bit 1 of the first byte, "locally
// administered", is often set on the extra radio). Only that exact case is
// excused: both strong (WPA2/WPA3), different bands, same hardware prefix. A
// twin offering open, WEP or WPA, or one from other hardware, is still flagged.
static bool wips_same_ap_other_band(const FlockWifiNetwork* a, const KnownNetwork* b) {
    bool a_strong = a->security == WifiSecurityWPA2 || a->security == WifiSecurityWPA3;
    bool b_strong = b->security == WifiSecurityWPA2 || b->security == WifiSecurityWPA3;
    if (!a_strong || !b_strong) return false;
    bool a_5g = a->channel >= 36;
    bool b_5g = b->channel >= 36;
    if (a->channel == 0 || b->channel == 0 || a_5g == b_5g) return false;
    return ((a->bssid[0] | 0x02) == (b->bssid[0] | 0x02)) &&
           memcmp(a->bssid + 1, b->bssid + 1, 3) == 0;
}

// Evil Twin Detection: same SSID as a known network on another BSSID, with
// different security (High) or, same security but a different vendor OUI on
// globally-administered addresses (Low). Same SSID + same security from the
// same vendor is a normal multi-AP / mesh deployment, as is one dual-band AP
// with WPA2 on one band and WPA3 on the other (wips_same_ap_other_band).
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
        if (security_known && network->security != kn->security &&
            !wips_same_ap_other_band(network, kn)) {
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
bool wips_check_deauth_attack(
    FlockWipsEngine* engine,
    const uint8_t* bssid) {

    if (!engine->config.detect_deauth) {
        return false;
    }

    uint32_t now = furi_get_tick();
    uint32_t window = engine->config.deauth_detection_window_ms;
    uint32_t count = 0;

    // Count recent deauth frames for this BSSID within the detection window
    // (frames from unrelated APs must not add up to a flood on this one).
    // One record can stand for several frames: the radio reports aggregated
    // counts.
    for (uint8_t i = 0; i < MAX_DEAUTH_RECORDS; i++) {
        if (engine->deauth_records[i].valid &&
            mac_equals(engine->deauth_records[i].bssid, bssid) &&
            (now - engine->deauth_records[i].timestamp) < furi_ms_to_ticks(window)) {
            count += engine->deauth_records[i].count;
        }
    }

    if (count < engine->config.deauth_threshold_count) {
        return false;
    }

    uint8_t bssid_array[1][6];
    memcpy(bssid_array[0], bssid, 6);

    char desc[64];
    snprintf(desc, sizeof(desc), "Deauth flood: %lu frames in %lums",
        (unsigned long)count, (unsigned long)window);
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
    return true;
}

// Karma Attack Detection (one BSSID answering for many SSIDs)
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
        snprintf(desc, sizeof(desc), "One BSSID answering for %d+ different SSIDs", different_ssids);
        if (wips_emit_alert(engine, WipsAlertKarmaAttack, WipsSeverityHigh,
                ssid, bssid_array, 1, desc)) {
            engine->stats.karma_count++;
        }
    }
}

void wips_record_bssid_ssid(
    FlockWipsEngine* engine,
    const uint8_t* bssid,
    const char* ssid) {

    // An empty SSID (hidden network / wildcard) is not "an SSID answered for"
    if (ssid[0] == '\0') return;

    uint32_t now = furi_get_tick();

    // Compare at the stored length (records hold at most 32 characters)
    char key[33];
    strncpy(key, ssid, sizeof(key) - 1);
    key[sizeof(key) - 1] = '\0';

    // Check for karma before recording
    wips_check_karma_attack(engine, bssid, key);

    // Known pair: refresh it. Storing every repeat would push the other
    // SSIDs of a karma AP out of the buffer.
    ProbeResponseRecord* free_slot = NULL;
    ProbeResponseRecord* oldest = NULL;
    uint32_t oldest_age = 0;
    for (uint8_t i = 0; i < MAX_PROBE_RESPONSES; i++) {
        ProbeResponseRecord* r = &engine->probe_responses[i];
        if (!r->valid) {
            if (!free_slot) free_slot = r;
            continue;
        }
        if (mac_equals(r->bssid, bssid) && strcmp(r->ssid, key) == 0) {
            r->timestamp = now;
            return;
        }
        uint32_t age = now - r->timestamp;
        if (!oldest || age > oldest_age) {
            oldest = r;
            oldest_age = age;
        }
    }

    // New pair: free slot, else replace the least recently seen pair
    ProbeResponseRecord* slot = free_slot ? free_slot : oldest;
    memcpy(slot->bssid, bssid, 6);
    memcpy(slot->ssid, key, sizeof(slot->ssid));
    slot->timestamp = now;
    slot->valid = true;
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
        kn->channel = network->channel;
        kn->last_seen = timestamp;
        kn->valid = true;
    }
}
