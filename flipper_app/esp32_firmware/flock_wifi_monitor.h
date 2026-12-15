/**
 * Flock ESP32 firmware - WiFi scan, probe/deauth monitor and probe-request TX
 *
 * Shared by flock_wifi_scanner.ino and flock_multiboard.ino (header-only: each
 * sketch is a single translation unit, so everything here is `static`).
 *
 * The including sketch must, before this header:
 *   - include <WiFi.h>, <esp_wifi.h> and "flock_esp32_common.h"
 *   - define WIFI_SCAN_INTERVAL_MS (pause between two network scans; may be an
 *     expression using scan_params)
 * and must call wifi_setup() from setup() and wifi_service() from loop().
 */

#pragma once

#include <WiFi.h>
#include <esp_wifi.h>
#include <freertos/FreeRTOS.h>
#include <freertos/queue.h>
#include <soc/soc_caps.h>

#ifndef WIFI_SCAN_INTERVAL_MS
#error "Define WIFI_SCAN_INTERVAL_MS before including flock_wifi_monitor.h"
#endif

// ============================================================================
// Wire records (must match external_radio.h on the Flipper)
// ============================================================================

// Matches ExtWifiNetwork in external_radio.h
struct __attribute__((packed)) WifiNetwork {
    char ssid[33];
    uint8_t bssid[6];
    int8_t rssi;
    uint8_t channel;
    uint8_t security;
    uint8_t hidden;
    uint16_t frame_count;
};

// Matches ExtWifiProbe in external_radio.h
struct __attribute__((packed)) WifiProbe {
    uint8_t sta_mac[6];
    char ssid[33];
    int8_t rssi;
    uint8_t channel;
    uint32_t timestamp;
};

// Matches ExtWifiDeauth in external_radio.h
struct __attribute__((packed)) WifiDeauth {
    uint8_t bssid[6];
    uint8_t target_mac[6];
    uint8_t reason;
    int8_t rssi;
    uint32_t count;
};

// Scan parameters from Flipper (CMD_WIFI_SCAN_START)
struct ScanParams {
    uint8_t mode;           // 0=passive, 1=active, 2=monitor
    uint8_t channel;        // monitor channel: 0=hop, 1-13=fixed (dual-band chips: also 36-177)
    uint16_t dwell_time_ms; // monitor dwell per channel when hopping
    bool detect_hidden;
    bool monitor_probes;
    bool detect_deauths;
    int8_t rssi_threshold;
};

static bool wifi_scanning = false;
// Parameters from the last CMD_WIFI_SCAN_START; scans repeat until
// CMD_WIFI_SCAN_STOP
static ScanParams scan_params;

static uint8_t convert_auth_mode(wifi_auth_mode_t auth) {
    switch (auth) {
        case WIFI_AUTH_OPEN: return 0;
        case WIFI_AUTH_WEP: return 1;
        case WIFI_AUTH_WPA_PSK: return 2;
        case WIFI_AUTH_WPA2_PSK: return 3;
        case WIFI_AUTH_WPA_WPA2_PSK: return 3;
        // Values must match WifiSecurityType in flock_bridge/protocol/flock_protocol.h
        // (0=Open 1=WEP 2=WPA 3=WPA2 4=WPA3 5=WPA2-Enterprise 6=WPA3-Enterprise)
        case WIFI_AUTH_WPA2_ENTERPRISE: return 5;
        case WIFI_AUTH_WPA3_PSK: return 4;
        case WIFI_AUTH_WPA2_WPA3_PSK: return 4;  // WPA2/WPA3 transition mode
        case WIFI_AUTH_WPA3_ENTERPRISE: return 6;
        case WIFI_AUTH_WPA2_WPA3_ENTERPRISE: return 6;
        case WIFI_AUTH_WPA3_ENT_192: return 6;
        default: return 255;
    }
}

// ----------------------------------------------------------------------------
// WiFi scan + monitor state machine
// ----------------------------------------------------------------------------
// Network scans use the asynchronous scan API so loop() keeps servicing the
// UART (and the other radios) while a scan runs. Between scans the radio is
// put in promiscuous mode (management frames only) to watch for probe
// requests and deauthentication / disassociation frames. Promiscuous mode is
// switched off for the duration of a scan and the monitor never changes
// channel while the driver is scanning (esp_wifi_set_channel must not be
// called during a STA scan).

// Give up on a scan that never completes. A dual-band scan (ESP32-C5) covers
// about three times as many channels and takes 10-11 s.
#if SOC_WIFI_SUPPORT_5G
#define WIFI_SCAN_TIMEOUT_MS      30000
#else
#define WIFI_SCAN_TIMEOUT_MS      15000
#endif
#define WIFI_SCAN_MAX_MS_PER_CHAN 300    // Arduino core default
#define WIFI_REPORT_BURST         6      // network records queued per loop() pass
#define WIFI_MON_FIRST_CHANNEL    1
#define WIFI_MON_LAST_CHANNEL     13     // 14 is Japan-only 802.11b; not hopped
// Dual-band chips can also be parked on one 5 GHz channel (fixed monitor
// channel), and their hop adds the 5 GHz channels in WIFI_MON_5G_HOP: the
// non-DFS UNII-1 and UNII-3 channels most access points use. Hopping all ~25
// 5 GHz channels would leave each 2.4 GHz channel a third of its time.
#define WIFI_MON_5G_FIRST_CHANNEL 36
#define WIFI_MON_5G_LAST_CHANNEL  177
#if SOC_WIFI_SUPPORT_5G
static const uint8_t WIFI_MON_5G_HOP[] = {36, 40, 44, 48, 149, 153, 157, 161, 165};
// While the monitor is wanted, a dual-band chip pauses at least this long
// between two network scans. A dual-band scan takes ~12 s; with the sketches'
// own 2-5 s pause the monitor got 15-30 % of the airtime, now ~40 %. The scan
// cycle (~20 s) stays inside the Flipper's NETWORK_TIMEOUT_MS (60 s) and
// WIFI_REARM_TIMEOUT_MS (45 s), wifi_scanner_internal.h.
#define WIFI_MON_5G_MIN_PAUSE_MS  8000
#endif
// A fixed monitor channel the driver refuses is retried this often (and logged
// once), not on every loop() pass.
#define WIFI_MON_SET_RETRY_MS     5000
#define WIFI_MON_MIN_DWELL_MS     50
#define PROBE_QUEUE_LEN           16
#define PROBE_MAX_PER_SEC         10     // probe-request records sent per second
#define DEAUTH_SLOTS              8
#define DEAUTH_REPORT_INTERVAL_MS 1000   // per (BSSID, target) pair
#define DEAUTH_SLOT_IDLE_MS       10000

enum WifiPhase {
    WIFI_PHASE_IDLE,       // no scan running (monitoring if requested)
    WIFI_PHASE_SCANNING,   // asynchronous scan in progress
    WIFI_PHASE_ABORTING,   // scan stopped for a probe request, driver finishing
    WIFI_PHASE_REPORTING,  // scan finished, records being sent
};

static WifiPhase wifi_phase = WIFI_PHASE_IDLE;
static bool wifi_scanned_once = false;
static uint32_t wifi_scan_started_ms = 0;
static uint32_t wifi_last_scan_end_ms = 0;
static int wifi_report_idx = 0;
static int wifi_report_count = 0;
// A scan was aborted for a probe request since the last scan that completed:
// the next one is not aborted, so probes cannot starve network scans.
static bool wifi_scan_aborted_for_probe = false;
static uint32_t wifi_abort_started_ms = 0;
#define WIFI_ABORT_SETTLE_MAX_MS  500

// Status byte of RESP_WIFI_SCAN_DONE (absent in firmware before this field;
// receivers treat a missing byte as OK).
#define WIFI_SCAN_STATUS_OK          0
#define WIFI_SCAN_STATUS_START_FAIL  1   // the driver refused to start the scan
#define WIFI_SCAN_STATUS_FAILED      2   // the driver reported the scan failed
#define WIFI_SCAN_STATUS_TIMEOUT     3   // no result within WIFI_SCAN_TIMEOUT_MS

// The driver is busy with a scan: no channel change, no transmit, no monitor.
static bool wifi_driver_scanning() {
    return wifi_phase == WIFI_PHASE_SCANNING || wifi_phase == WIFI_PHASE_ABORTING;
}

// Monitor state
static bool wifi_promisc_on = false;
static uint8_t wifi_mon_channel = WIFI_MON_FIRST_CHANNEL;
static uint32_t wifi_last_hop_ms = 0;
static uint8_t wifi_mon_hop_idx = 0;        // position in the hop list
static uint32_t wifi_mon_set_fail_ms = 0;   // last refused fixed channel (0 = none)
static volatile bool mon_probes_enabled = false;
static volatile bool mon_deauths_enabled = false;
static volatile uint32_t mon_dropped = 0;

// Probe requests: fixed-size records pushed by the promiscuous callback,
// drained (rate limited) in loop().
static QueueHandle_t probe_queue = nullptr;
static uint32_t probe_window_start_ms = 0;
static uint8_t probe_sent_in_window = 0;

// Deauth / disassoc frames are counted per (BSSID, target) pair inside the
// callback, so a flood costs one small record per pair per second on the UART
// instead of one per frame.
struct DeauthSlot {
    bool used;
    bool reported;          // at least one record sent for this pair
    uint8_t bssid[6];
    uint8_t target[6];
    uint8_t reason;
    int8_t rssi;
    uint32_t pending;       // frames seen since the last record
    uint32_t last_seen_ms;
    uint32_t last_report_ms;
};

static DeauthSlot deauth_slots[DEAUTH_SLOTS];
static portMUX_TYPE deauth_mux = portMUX_INITIALIZER_UNLOCKED;

// Called from the promiscuous callback (WiFi task).
static void deauth_note(const uint8_t* bssid, const uint8_t* target,
                        uint8_t reason, int8_t rssi) {
    uint32_t now = millis();
    portENTER_CRITICAL(&deauth_mux);
    DeauthSlot* slot = nullptr;
    DeauthSlot* free_slot = nullptr;
    DeauthSlot* stale = nullptr;  // oldest slot with nothing left to report
    for (int i = 0; i < DEAUTH_SLOTS; i++) {
        DeauthSlot* s = &deauth_slots[i];
        if (!s->used) {
            if (!free_slot) free_slot = s;
            continue;
        }
        if (memcmp(s->bssid, bssid, 6) == 0 && memcmp(s->target, target, 6) == 0) {
            slot = s;
            break;
        }
        if (s->pending == 0 && (!stale || s->last_seen_ms < stale->last_seen_ms)) {
            stale = s;
        }
    }
    if (!slot) {
        slot = free_slot ? free_slot : stale;
        if (slot) {
            memset(slot, 0, sizeof(*slot));
            slot->used = true;
            memcpy(slot->bssid, bssid, 6);
            memcpy(slot->target, target, 6);
        }
    }
    if (slot) {
        slot->pending++;
        slot->reason = reason;
        slot->rssi = rssi;
        slot->last_seen_ms = now;
    } else {
        mon_dropped = mon_dropped + 1;
    }
    portEXIT_CRITICAL(&deauth_mux);
}

// Promiscuous RX callback. Runs in the WiFi task: no Serial output, no heap
// allocation, no blocking calls.
static void wifi_promisc_cb(void* buf, wifi_promiscuous_pkt_type_t type) {
    if (type != WIFI_PKT_MGMT) return;

    const wifi_promiscuous_pkt_t* pkt = (const wifi_promiscuous_pkt_t*)buf;
    if (pkt->rx_ctrl.rx_state != 0) return;     // receive error
    uint32_t sig_len = pkt->rx_ctrl.sig_len;    // includes the 4-byte FCS
    if (sig_len < 24 + 4) return;               // shorter than a management header
    size_t len = sig_len - 4;

    // 802.11 management header:
    //   [0..1] frame control  [2..3] duration  [4..9] addr1 (destination)
    //   [10..15] addr2 (transmitter)  [16..21] addr3 (BSSID)  [22..23] seq
    const uint8_t* f = pkt->payload;
    if ((f[0] & 0x0F) != 0x00) return;          // protocol version 0, type 0 (management)
    uint8_t subtype = f[0] >> 4;

    if (subtype == 0x0C || subtype == 0x0A) {
        // Deauthentication (12) / disassociation (10). Body: 2-byte reason
        // code, little-endian. With management frame protection (Protected
        // bit, frame control byte 1 bit 6) the body is encrypted: reason 0.
        if (!mon_deauths_enabled) return;
        uint8_t reason = 0;
        if (len >= 26 && !(f[1] & 0x40)) reason = f[24];
        deauth_note(f + 16, f + 4, reason, (int8_t)pkt->rx_ctrl.rssi);
    } else if (subtype == 0x04) {
        // Probe request. Body: information elements; element 0 is the SSID
        // (length 0 = wildcard).
        if (!mon_probes_enabled || !probe_queue) return;
        WifiProbe rec;
        memset(&rec, 0, sizeof(rec));
        memcpy(rec.sta_mac, f + 10, 6);
        size_t pos = 24;
        while (pos + 2 <= len) {
            uint8_t id = f[pos];
            uint8_t ie_len = f[pos + 1];
            if (pos + 2 + ie_len > len) break;
            if (id == 0) {
                size_t n = ie_len > 32 ? 32 : ie_len;
                memcpy(rec.ssid, f + pos + 2, n);
                break;
            }
            pos += 2 + (size_t)ie_len;
        }
        rec.rssi = (int8_t)pkt->rx_ctrl.rssi;
        rec.channel = (uint8_t)pkt->rx_ctrl.channel;
        rec.timestamp = millis();
        if (xQueueSend(probe_queue, &rec, 0) != pdTRUE) {
            mon_dropped = mon_dropped + 1;
        }
    }
}

#if SOC_WIFI_SUPPORT_5G
// A 20 MHz 5 GHz channel number: 36-64 and 100-144 in steps of 4 (36, 40,
// ...), 149-177 in steps of 4 (149, 153, ...).
static bool wifi_is_5g_channel_number(uint8_t channel) {
    if (channel >= 36 && channel <= 64) return (channel % 4) == 0;
    if (channel >= 100 && channel <= 144) return (channel % 4) == 0;
    if (channel >= 149 && channel <= 177) return (channel % 4) == 1;
    return false;
}
#endif

// A channel the monitor may be fixed on (0 = hop is handled by the callers):
// a real channel number of a band this chip has, and for 2.4 GHz one the
// current regulatory domain allows (default country "01": 1-11). The driver
// can still refuse a 5 GHz channel its country does not allow; the monitor
// then retries every WIFI_MON_SET_RETRY_MS.
static bool wifi_monitor_channel_valid(uint8_t channel) {
    if (channel >= WIFI_MON_FIRST_CHANNEL && channel <= WIFI_MON_LAST_CHANNEL) {
        wifi_country_t country;
        if (esp_wifi_get_country(&country) == ESP_OK && country.nchan > 0) {
            return channel >= country.schan && channel < country.schan + country.nchan;
        }
        return true;
    }
#if SOC_WIFI_SUPPORT_5G
    if (wifi_is_5g_channel_number(channel)) return true;
#endif
    return false;
}

// Returns false if the driver refused the channel.
static bool wifi_monitor_set_channel(uint8_t channel) {
    if (channel == 0 || channel > WIFI_MON_5G_LAST_CHANNEL) return false;
    if (esp_wifi_set_channel(channel, WIFI_SECOND_CHAN_NONE) != ESP_OK) return false;
    wifi_mon_channel = channel;
    return true;
}

// Number of entries in the hop list: 2.4 GHz 1-13, then (dual-band) WIFI_MON_5G_HOP.
static uint8_t wifi_mon_hop_len() {
#if SOC_WIFI_SUPPORT_5G
    return (WIFI_MON_LAST_CHANNEL - WIFI_MON_FIRST_CHANNEL + 1) + sizeof(WIFI_MON_5G_HOP);
#else
    return WIFI_MON_LAST_CHANNEL - WIFI_MON_FIRST_CHANNEL + 1;
#endif
}

static uint8_t wifi_mon_hop_channel(uint8_t idx) {
    uint8_t n24 = WIFI_MON_LAST_CHANNEL - WIFI_MON_FIRST_CHANNEL + 1;
    if (idx < n24) return WIFI_MON_FIRST_CHANNEL + idx;
#if SOC_WIFI_SUPPORT_5G
    return WIFI_MON_5G_HOP[idx - n24];
#else
    return WIFI_MON_FIRST_CHANNEL;
#endif
}

static void wifi_monitor_start() {
    if (wifi_promisc_on) return;
    wifi_promiscuous_filter_t filter;
    memset(&filter, 0, sizeof(filter));
    filter.filter_mask = WIFI_PROMIS_FILTER_MASK_MGMT;
    esp_wifi_set_promiscuous_filter(&filter);
    esp_wifi_set_promiscuous_rx_cb(wifi_promisc_cb);
    if (esp_wifi_set_promiscuous(true) != ESP_OK) {
        DEBUG_SERIAL.println("Failed to enable promiscuous mode");
        return;
    }
    wifi_promisc_on = true;
    uint8_t channel = scan_params.channel ? scan_params.channel : wifi_mon_channel;
    if (!wifi_monitor_set_channel(channel) && scan_params.channel) {
        wifi_mon_set_fail_ms = millis() | 1;
    }
    wifi_last_hop_ms = millis();
}

static void wifi_monitor_stop() {
    if (!wifi_promisc_on) return;
    esp_wifi_set_promiscuous(false);
    wifi_promisc_on = false;
}

// Channel hopping for the monitor. Only called while no scan is running.
static void wifi_monitor_hop() {
    if (!wifi_promisc_on) return;
    uint32_t now = millis();
    if (scan_params.channel != 0) {
        if (wifi_mon_channel == scan_params.channel) return;
        // A refused channel is retried every WIFI_MON_SET_RETRY_MS, not on every pass
        if (wifi_mon_set_fail_ms && (now - wifi_mon_set_fail_ms) < WIFI_MON_SET_RETRY_MS) return;
        if (wifi_monitor_set_channel(scan_params.channel)) {
            wifi_mon_set_fail_ms = 0;
        } else {
            if (!wifi_mon_set_fail_ms) {
                DEBUG_SERIAL.printf("Monitor channel %d refused by the driver\n", scan_params.channel);
            }
            wifi_mon_set_fail_ms = now | 1;
        }
        return;
    }
    uint32_t dwell = scan_params.dwell_time_ms;
    if (dwell < WIFI_MON_MIN_DWELL_MS) dwell = WIFI_MON_MIN_DWELL_MS;
    if (now - wifi_last_hop_ms < dwell) return;
    wifi_last_hop_ms = now;
    // Next channel in the hop list; a refused one (regulatory domain) is skipped
    uint8_t len = wifi_mon_hop_len();
    for (uint8_t tries = 0; tries < len; tries++) {
        wifi_mon_hop_idx = (uint8_t)((wifi_mon_hop_idx + 1) % len);
        if (wifi_monitor_set_channel(wifi_mon_hop_channel(wifi_mon_hop_idx))) break;
    }
}

// Report counted deauth / disassoc frames. Normally one record per (BSSID,
// target) pair per DEAUTH_REPORT_INTERVAL_MS, and only when the record fits the
// UART TX buffer. With `flush` every pair with frames still uncounted is
// reported now, whatever the interval (used before the slots are cleared; the
// records total at most DEAUTH_SLOTS * 23 bytes, so a full TX buffer delays
// loop() by a few tens of milliseconds at worst).
static void wifi_deauth_report(bool flush) {
    uint32_t now = millis();
    for (int i = 0; i < DEAUTH_SLOTS; i++) {
        if (!flush && !flipper_tx_has_room(sizeof(WifiDeauth))) break;
        WifiDeauth out;
        bool send = false;
        portENTER_CRITICAL(&deauth_mux);
        DeauthSlot* s = &deauth_slots[i];
        if (s->used) {
            if (s->pending > 0 &&
                (flush || !s->reported ||
                 (now - s->last_report_ms) >= DEAUTH_REPORT_INTERVAL_MS)) {
                memcpy(out.bssid, s->bssid, 6);
                memcpy(out.target_mac, s->target, 6);
                out.reason = s->reason;
                out.rssi = s->rssi;
                out.count = s->pending;   // frames since the previous record
                s->pending = 0;
                s->reported = true;
                s->last_report_ms = now;
                send = true;
            } else if (s->pending == 0 && (now - s->last_seen_ms) > DEAUTH_SLOT_IDLE_MS) {
                s->used = false;
            }
        }
        portEXIT_CRITICAL(&deauth_mux);
        if (send) {
            send_packet(RESP_WIFI_DEAUTH, (uint8_t*)&out, sizeof(out));
        }
    }
}

// Send queued monitor records. Never blocks: a record is only written when the
// UART TX buffer has room for all of it.
static void wifi_monitor_drain() {
    uint32_t now = millis();

    wifi_deauth_report(false);

    if (probe_queue) {
        if (now - probe_window_start_ms >= 1000) {
            probe_window_start_ms = now;
            probe_sent_in_window = 0;
        }
        WifiProbe rec;
        while (probe_sent_in_window < PROBE_MAX_PER_SEC &&
               flipper_tx_has_room(sizeof(WifiProbe)) &&
               xQueueReceive(probe_queue, &rec, 0) == pdTRUE) {
            send_packet(RESP_WIFI_PROBE, (uint8_t*)&rec, sizeof(rec));
            probe_sent_in_window++;
        }
    }
}

// Forget what the monitor captured (monitoring switched off). Deauth counts
// must have been reported first: see wifi_stop_scanning().
static void wifi_monitor_clear() {
    portENTER_CRITICAL(&deauth_mux);
    memset(deauth_slots, 0, sizeof(deauth_slots));
    portEXIT_CRITICAL(&deauth_mux);
    if (probe_queue) xQueueReset(probe_queue);
}

static void wifi_apply_scan_params(const uint8_t* payload, size_t len) {
    // Payload layout sent by the Flipper (wifi_scanner.c):
    //   [0] mode (0 passive, 1 active, 2 monitor)
    //   [1] monitor channel (0 = hop)   [2..3] dwell ms (big-endian)
    //   [4] detect_hidden  [5] monitor_probes  [6] detect_deauths
    //   [7] rssi threshold (int8)
    if (len >= 8) {
        scan_params.mode = payload[0];
        scan_params.channel = payload[1];
        scan_params.dwell_time_ms = ((uint16_t)payload[2] << 8) | payload[3];
        scan_params.detect_hidden = payload[4] != 0;
        scan_params.monitor_probes = payload[5] != 0;
        scan_params.detect_deauths = payload[6] != 0;
        scan_params.rssi_threshold = (int8_t)payload[7];
    } else {
        scan_params.mode = 1;  // Active
        scan_params.channel = 0;
        scan_params.dwell_time_ms = 100;
        scan_params.detect_hidden = true;
        scan_params.monitor_probes = false;
        scan_params.detect_deauths = false;
        scan_params.rssi_threshold = -90;
    }
    if (!wifi_monitor_channel_valid(scan_params.channel)) scan_params.channel = 0;
    wifi_mon_set_fail_ms = 0;
    if (scan_params.mode == 2) {
        // Monitor mode: watch both frame classes
        scan_params.monitor_probes = true;
        scan_params.detect_deauths = true;
    }
    mon_probes_enabled = scan_params.monitor_probes;
    mon_deauths_enabled = scan_params.detect_deauths;
}

// CMD_WIFI_SCAN_START. Idempotent: the Flipper re-sends it when it has not
// seen results for a while; a scan already in progress is left alone.
static void wifi_start_scanning(const uint8_t* payload, size_t len) {
    wifi_apply_scan_params(payload, len);
    if (!wifi_scanning) {
        wifi_scanning = true;
        wifi_scanned_once = false;  // first scan starts on the next loop() pass
    }
    DEBUG_SERIAL.printf("WiFi scanning on (mode=%d, ch=%d, hidden=%d, probes=%d, deauths=%d)\n",
        scan_params.mode, scan_params.channel, scan_params.detect_hidden,
        scan_params.monitor_probes, scan_params.detect_deauths);
}

static void wifi_stop_scanning() {
    wifi_scanning = false;
    mon_probes_enabled = false;
    mon_deauths_enabled = false;
    // Promiscuous mode off first: after this the callback counts nothing more
    wifi_monitor_stop();
    // Deauth frames counted since the last per-second record would be lost
    // with the slots (any pause or toggle on the Flipper ends up here): send
    // them now. Queued probe-request records are not flushed (up to
    // PROBE_QUEUE_LEN individual sightings; they carry no running count).
    wifi_deauth_report(true);
    if (wifi_driver_scanning()) {
        esp_wifi_scan_stop();
    }
    WiFi.scanDelete();
    wifi_phase = WIFI_PHASE_IDLE;
    wifi_monitor_clear();
    DEBUG_SERIAL.println("WiFi scanning off");
}

// Queue scan results for the Flipper, a few per pass.
static void wifi_report_step() {
    int sent = 0;
    while (wifi_report_idx < wifi_report_count && sent < WIFI_REPORT_BURST) {
        int i = wifi_report_idx;
        if (WiFi.RSSI(i) < scan_params.rssi_threshold) {
            wifi_report_idx++;
            continue;
        }
        if (!flipper_tx_has_room(sizeof(WifiNetwork))) return;

        WifiNetwork network;
        memset(&network, 0, sizeof(network));

        String ssid = WiFi.SSID(i);
        strncpy(network.ssid, ssid.c_str(), 32);
        network.ssid[32] = '\0';

        uint8_t* bssid = WiFi.BSSID(i);
        if (bssid) memcpy(network.bssid, bssid, 6);

        network.rssi = WiFi.RSSI(i);
        network.channel = WiFi.channel(i);
        network.security = convert_auth_mode(WiFi.encryptionType(i));
        network.hidden = (ssid.length() == 0) ? 1 : 0;
        network.frame_count = 1;

        send_packet(RESP_WIFI_NETWORK, (uint8_t*)&network, sizeof(network));
        wifi_report_idx++;
        sent++;
    }

    if (wifi_report_idx >= wifi_report_count) {
        if (!flipper_tx_has_room(1)) return;
        uint8_t status = WIFI_SCAN_STATUS_OK;
        send_packet(RESP_WIFI_SCAN_DONE, &status, 1);
        DEBUG_SERIAL.printf("Scan complete: %d networks\n", wifi_report_count);
        WiFi.scanDelete();
        wifi_last_scan_end_ms = millis();
        wifi_phase = WIFI_PHASE_IDLE;
    }
}

static void wifi_probe_service();

// A failed scan is reported to the host (SCAN_DONE with a status byte), so a
// bench or the Flipper can tell "scan failed" from "nothing arrives". Sent
// only if it fits: the next scan reports again.
static void wifi_report_scan_failure(uint8_t status) {
    DEBUG_SERIAL.printf("WiFi scan failed (status %d)\n", status);
    if (flipper_tx_has_room(1)) send_packet(RESP_WIFI_SCAN_DONE, &status, 1);
}

// Pause between two network scans: the sketch's WIFI_SCAN_INTERVAL_MS, at
// least WIFI_MON_5G_MIN_PAUSE_MS on a dual-band chip while the monitor is wanted.
static uint32_t wifi_scan_pause_ms() {
    uint32_t pause = WIFI_SCAN_INTERVAL_MS;
#if SOC_WIFI_SUPPORT_5G
    if ((mon_probes_enabled || mon_deauths_enabled) && pause < WIFI_MON_5G_MIN_PAUSE_MS) {
        pause = WIFI_MON_5G_MIN_PAUSE_MS;
    }
#endif
    return pause;
}

// Called from every loop() pass. Never blocks.
static void wifi_service() {
    uint32_t now = millis();

    switch (wifi_phase) {
        case WIFI_PHASE_IDLE:
            if (wifi_scanning &&
                (!wifi_scanned_once || (now - wifi_last_scan_end_ms) >= wifi_scan_pause_ms())) {
                wifi_monitor_stop();
                WiFi.scanDelete();
                wifi_scanned_once = true;
                int16_t r = WiFi.scanNetworks(
                    true,                       // asynchronous
                    scan_params.detect_hidden,
                    scan_params.mode == 0,      // passive scan
                    WIFI_SCAN_MAX_MS_PER_CHAN);
                if (r == WIFI_SCAN_FAILED) {
                    wifi_report_scan_failure(WIFI_SCAN_STATUS_START_FAIL);
                    wifi_last_scan_end_ms = now;  // retry after the interval
                } else {
                    wifi_scan_started_ms = now;
                    wifi_phase = WIFI_PHASE_SCANNING;
                }
            }
            break;

        case WIFI_PHASE_SCANNING: {
            int16_t n = WiFi.scanComplete();
            if (n >= 0) {
                wifi_report_count = n;
                wifi_report_idx = 0;
                wifi_scan_aborted_for_probe = false;
                wifi_phase = WIFI_PHASE_REPORTING;
            } else if (n == WIFI_SCAN_FAILED ||
                       (now - wifi_scan_started_ms) > WIFI_SCAN_TIMEOUT_MS) {
                wifi_report_scan_failure(n == WIFI_SCAN_FAILED ? WIFI_SCAN_STATUS_FAILED
                                                               : WIFI_SCAN_STATUS_TIMEOUT);
                if (n != WIFI_SCAN_FAILED) esp_wifi_scan_stop();
                WiFi.scanDelete();
                wifi_last_scan_end_ms = now;
                wifi_phase = WIFI_PHASE_IDLE;
            }
            break;
        }

        case WIFI_PHASE_ABORTING:
            // esp_wifi_scan_stop() completes asynchronously: wait until the
            // core no longer reports a running scan, then drop the partial
            // results. The next scan starts after the usual pause.
            if (WiFi.scanComplete() != WIFI_SCAN_RUNNING ||
                (now - wifi_abort_started_ms) >= WIFI_ABORT_SETTLE_MAX_MS) {
                WiFi.scanDelete();
                wifi_last_scan_end_ms = now;
                wifi_phase = WIFI_PHASE_IDLE;
            }
            break;

        case WIFI_PHASE_REPORTING:
            wifi_report_step();
            break;
    }

    // Monitor whenever the driver is not scanning
    bool want_monitor = wifi_scanning && (mon_probes_enabled || mon_deauths_enabled);
    if (want_monitor && !wifi_driver_scanning()) {
        wifi_monitor_start();
        wifi_monitor_hop();
    } else if (!want_monitor) {
        wifi_monitor_stop();
    }
    wifi_monitor_drain();
    wifi_probe_service();

    static uint32_t last_drop_log_ms = 0;
    if (mon_dropped && (now - last_drop_log_ms) >= 5000) {
        last_drop_log_ms = now;
        DEBUG_SERIAL.printf("WiFi monitor: %lu frames not recorded (rate limit)\n",
            (unsigned long)mon_dropped);
        mon_dropped = 0;
    }
}

// ----------------------------------------------------------------------------
// CMD_WIFI_PROBE: transmit one probe request
// ----------------------------------------------------------------------------
// Payload: [ssid_len][ssid...] (ssid_len 0 = wildcard). The Flipper only sends
// this after its own authorisation / arming checks; the limits here hold
// whatever it sends:
//   - one frame per command, on the monitor's current channel, never repeated
//   - SSID length <= WIFI_PROBE_MAX_SSID (32, the 802.11 maximum); the payload
//     must contain the whole SSID                      -> NACK_INVALID_PARAM
//   - at most WIFI_PROBE_MAX_PER_SEC (2) per second and
//     WIFI_PROBE_MAX_PER_MIN (20) per minute           -> NACK_RATE_LIMITED
//   - the driver cannot transmit while it is scanning. A dual-band scan takes
//     ~12 s, longer than the Flipper waits for the ACK (1000 ms), so the scan
//     is stopped and the probe sent as soon as the driver has stopped; the
//     partial results are dropped and the next scan starts after the usual
//     pause. Only one scan is stopped per completed scan, so probes cannot
//     starve network scans: otherwise the probe is held and sent when the
//     scan ends. If that takes longer than WIFI_PROBE_DEFER_MAX_MS (700 ms)
//     or another probe is already held                 -> NACK_BUSY
//   - driver refused the frame                         -> NACK_FAILED
// Exactly one ACK or NACK is sent per command, when the outcome is known.

#define WIFI_PROBE_MAX_SSID     32
#define WIFI_PROBE_MAX_PER_SEC  2
#define WIFI_PROBE_MAX_PER_MIN  20
#define WIFI_PROBE_DEFER_MAX_MS 700

static RateWindow wifi_probe_rate_sec = {1000, WIFI_PROBE_MAX_PER_SEC, 0, 0};
static RateWindow wifi_probe_rate_min = {60000, WIFI_PROBE_MAX_PER_MIN, 0, 0};

static struct {
    bool pending;
    uint8_t ssid_len;
    uint8_t ssid[WIFI_PROBE_MAX_SSID];
    uint32_t since_ms;
} wifi_probe_held;

// Build and transmit the frame. Returns false if the driver refused it.
static bool wifi_send_probe_request(const uint8_t* ssid, uint8_t ssid_len) {
    if (ssid_len > WIFI_PROBE_MAX_SSID) return false;
    if (wifi_driver_scanning()) return false;  // driver is busy scanning

    uint8_t mac[6];
    if (esp_wifi_get_mac(WIFI_IF_STA, mac) != ESP_OK) return false;

    uint8_t frame[24 + 2 + WIFI_PROBE_MAX_SSID + 2 + 8];
    size_t n = 0;
    frame[n++] = 0x40;  // frame control: management, subtype 4 (probe request)
    frame[n++] = 0x00;
    frame[n++] = 0x00;  // duration
    frame[n++] = 0x00;
    memset(frame + n, 0xFF, 6); n += 6;  // addr1: broadcast
    memcpy(frame + n, mac, 6);  n += 6;  // addr2: this station
    memset(frame + n, 0xFF, 6); n += 6;  // addr3: wildcard BSSID
    frame[n++] = 0x00;  // sequence control (filled in by the driver)
    frame[n++] = 0x00;
    frame[n++] = 0x00;  // element 0: SSID
    frame[n++] = ssid_len;
    if (ssid_len) { memcpy(frame + n, ssid, ssid_len); n += ssid_len; }
    // element 1: supported rates 1, 2, 5.5, 11 (basic), 6, 9, 12, 18 Mbit/s
    static const uint8_t rates[] = {0x01, 0x08, 0x82, 0x84, 0x8B, 0x96, 0x0C, 0x12, 0x18, 0x24};
    memcpy(frame + n, rates, sizeof(rates)); n += sizeof(rates);

    return esp_wifi_80211_tx(WIFI_IF_STA, frame, (int)n, true) == ESP_OK;
}

// Rate-check, transmit and answer. Only called while no scan is running.
static void wifi_probe_tx_now(const uint8_t* ssid, uint8_t ssid_len) {
    if (!rate_take(&wifi_probe_rate_sec, &wifi_probe_rate_min)) {
        send_nack(CMD_WIFI_PROBE, NACK_RATE_LIMITED);
    } else if (wifi_send_probe_request(ssid, ssid_len)) {
        send_ack(CMD_WIFI_PROBE);
    } else {
        send_nack(CMD_WIFI_PROBE, NACK_FAILED);
    }
}

// Answer a held probe without sending it.
static void wifi_probe_tx_cancel(uint8_t reason) {
    if (!wifi_probe_held.pending) return;
    wifi_probe_held.pending = false;
    send_nack(CMD_WIFI_PROBE, reason);
}

// Command handler for CMD_WIFI_PROBE (limits: see the block comment above).
static void wifi_handle_probe_command(const uint8_t* payload, size_t len) {
    if (len < 1 || payload[0] > WIFI_PROBE_MAX_SSID || len < (size_t)1 + payload[0]) {
        send_nack(CMD_WIFI_PROBE, NACK_INVALID_PARAM);
        return;
    }
    if (!wifi_driver_scanning()) {
        wifi_probe_tx_now(payload + 1, payload[0]);
        return;
    }
    if (wifi_probe_held.pending) {
        // The earlier probe keeps its place; this one is refused
        send_nack(CMD_WIFI_PROBE, NACK_BUSY);
        return;
    }
    wifi_probe_held.pending = true;
    wifi_probe_held.ssid_len = payload[0];
    memcpy(wifi_probe_held.ssid, payload + 1, payload[0]);
    wifi_probe_held.since_ms = millis();
    if (wifi_phase == WIFI_PHASE_SCANNING && !wifi_scan_aborted_for_probe) {
        esp_wifi_scan_stop();
        wifi_scan_aborted_for_probe = true;
        wifi_abort_started_ms = millis();
        wifi_phase = WIFI_PHASE_ABORTING;
        DEBUG_SERIAL.println("WiFi scan stopped for a probe request");
    }
}

// Called from wifi_service(): resolve a held probe.
static void wifi_probe_service() {
    if (!wifi_probe_held.pending) return;
    if (!wifi_driver_scanning()) {
        wifi_probe_held.pending = false;
        wifi_probe_tx_now(wifi_probe_held.ssid, wifi_probe_held.ssid_len);
    } else if ((millis() - wifi_probe_held.since_ms) >= WIFI_PROBE_DEFER_MAX_MS) {
        wifi_probe_tx_cancel(NACK_BUSY);
    }
}

// Call once from setup(), after FLIPPER_SERIAL is up.
static void wifi_setup() {
    WiFi.mode(WIFI_STA);
    WiFi.disconnect();
    probe_queue = xQueueCreate(PROBE_QUEUE_LEN, sizeof(WifiProbe));
    // Default scan parameters (scanning stays off until CMD_WIFI_SCAN_START)
    wifi_apply_scan_params(nullptr, 0);
}
