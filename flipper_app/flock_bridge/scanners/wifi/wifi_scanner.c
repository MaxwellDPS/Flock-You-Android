/**
 * wifi_scanner.c - Core WiFi scanner lifecycle and ESP32 communication
 *
 * This module provides the public API for WiFi scanning through an external
 * ESP32 module. Frame parsing and detection logic is in wifi_deauth_detect.c.
 *
 * The public API in wifi_scanner.h remains unchanged.
 */

#include "wifi_scanner_internal.h"

#define TAG WIFI_SCANNER_TAG

// ============================================================================
// External Radio Data Callback
// ============================================================================

void wifi_scanner_handle_radio_data(
    WifiScanner* scanner,
    uint8_t cmd,
    const uint8_t* data,
    size_t len) {

    if (!scanner || !scanner->running) return;

    furi_mutex_acquire(scanner->mutex, FuriWaitForever);

    // Any WiFi frame shows the ESP32 is scanning (see WIFI_REARM_TIMEOUT_MS)
    scanner->last_result_tick = furi_get_tick();

    switch (cmd) {
    case ExtRadioRespWifiNetwork:
        wifi_scanner_handle_network(scanner, data, len);
        break;

    case ExtRadioRespWifiProbe:
        // Not requested (wifi_scanner_send_start) and nothing here uses them; a board
        // that sends them anyway only shows that it is alive
        break;

    case ExtRadioRespWifiDeauth:
        wifi_scanner_handle_deauth(scanner, data, len);
        break;

    case ExtRadioRespWifiScanDone:
        wifi_scanner_handle_scan_done(scanner, data, len);
        break;

    default:
        FURI_LOG_D(TAG, "Unknown WiFi response: 0x%02X", cmd);
        break;
    }

    furi_mutex_release(scanner->mutex);
}

// ============================================================================
// Worker Thread
// ============================================================================

// Send the scan-start command and wait for the ESP32 to acknowledge it.
static bool wifi_scanner_send_start(WifiScanner* scanner) {
    furi_mutex_acquire(scanner->mutex, FuriWaitForever);
    WifiScannerConfig config = scanner->config;
    furi_mutex_release(scanner->mutex);

    // Layout parsed by wifi_apply_scan_params() in the ESP32 firmware
    uint8_t scan_params[8];
    scan_params[0] = config.scan_mode;
    scan_params[1] = config.channel;  // 0 = hop
    scan_params[2] = (config.dwell_time_ms >> 8) & 0xFF;
    scan_params[3] = config.dwell_time_ms & 0xFF;
    scan_params[4] = config.detect_hidden ? 1 : 0;
    // Probe requests are not captured: the protocol to the phone has no message for them.
    // The deauth monitor has its own flag below and does not depend on this one.
    scan_params[5] = 0;
    scan_params[6] = config.detect_deauths ? 1 : 0;
    scan_params[7] = (uint8_t)config.rssi_threshold;

    ExtRadioAckResult result = external_radio_send_command_wait_ack(
        scanner->radio,
        ExtRadioCmdWifiScanStart,
        scan_params,
        sizeof(scan_params),
        EXT_RADIO_TIMEOUT_MS);

    if (result != ExtRadioAckOk) {
        FURI_LOG_W(TAG, "WiFi scan start not acknowledged (result %d)", result);
        return false;
    }

    // The channel is part of the start payload
    scanner->current_channel = config.channel;
    scanner->current_scan_mode = config.scan_mode;
    return true;
}

static int32_t wifi_scanner_worker(void* context) {
    WifiScanner* scanner = context;

    FURI_LOG_I(TAG, "WiFi scanner worker started");

    // Start scan on ESP32. `armed` = the ESP32 acknowledged the start command.
    scanner->current_channel = scanner->config.channel;
    uint32_t last_start_attempt = furi_get_tick();
    bool armed = wifi_scanner_send_start(scanner);

    furi_mutex_acquire(scanner->mutex, FuriWaitForever);
    scanner->last_result_tick = furi_get_tick();
    furi_mutex_release(scanner->mutex);

    while (!scanner->should_stop) {
        furi_mutex_acquire(scanner->mutex, FuriWaitForever);

        // Take the tick only after the mutex: last_seen / last_result_tick are
        // written by the radio worker under the same mutex, so they can never
        // be newer than `now` (an earlier `now` made the unsigned difference
        // wrap and a just-seen network was evicted).
        uint32_t now = furi_get_tick();

        // Clean up old networks (not seen recently)
        for (int i = scanner->network_count - 1; i >= 0; i--) {
            if ((now - scanner->networks[i].last_seen) > NETWORK_TIMEOUT_MS) {
                // Remove old network by shifting array
                if (i < scanner->network_count - 1) {
                    memmove(&scanner->networks[i],
                        &scanner->networks[i + 1],
                        (scanner->network_count - i - 1) * sizeof(WifiNetworkExtended));
                }
                scanner->network_count--;
            }
        }

        uint32_t since_result = now - scanner->last_result_tick;
        uint8_t wanted_channel = scanner->config.channel;
        WifiScanMode wanted_mode = scanner->config.scan_mode;
        WifiScanMode sent_mode = scanner->current_scan_mode;
        furi_mutex_release(scanner->mutex);

        // (Re)send the start command when it was never acknowledged, or when
        // the ESP32 has gone quiet although the link is up.
        bool retry_start = !armed && (now - last_start_attempt) >= WIFI_START_RETRY_MS;
        bool rearm = armed && since_result >= WIFI_REARM_TIMEOUT_MS;
        if ((retry_start || rearm) && external_radio_is_connected(scanner->radio)) {
            if (rearm) {
                FURI_LOG_W(TAG, "No WiFi results for %lu ms, restarting scan on ESP32",
                    (unsigned long)since_result);
            }
            last_start_attempt = now;
            armed = wifi_scanner_send_start(scanner);

            // Restart the watchdog window either way
            furi_mutex_acquire(scanner->mutex, FuriWaitForever);
            scanner->last_result_tick = furi_get_tick();
            furi_mutex_release(scanner->mutex);
        }

        // Policy or arm changed while running: re-send the full bounded scan-start,
        // including retries. In particular, arm expiry actively returns to passive RX.
        if (armed && sent_mode != wanted_mode) {
            FURI_LOG_I(TAG, "WiFi scan mode changing to %s", wanted_mode == WifiScanModeActive ? "active" : "passive");
            last_start_attempt = now;
            armed = wifi_scanner_send_start(scanner);
        }

        // Monitor channel change (0 = back to hopping)
        if (armed && scanner->current_channel != wanted_channel) {
            uint8_t ch_cmd[1] = { wanted_channel };
            if (external_radio_send_command(
                    scanner->radio,
                    ExtRadioCmdWifiSetChannel,
                    ch_cmd, 1)) {
                scanner->current_channel = wanted_channel;
            }
        }

        furi_delay_ms(100);
    }

    // Stop scan on ESP32
    if (!external_radio_send_command(scanner->radio, ExtRadioCmdWifiScanStop, NULL, 0)) {
        FURI_LOG_W(TAG, "Failed to send WiFi scan stop");
    }

    FURI_LOG_I(TAG, "WiFi scanner worker stopped");
    return 0;
}

// ============================================================================
// Public API - Lifecycle
// ============================================================================

WifiScanner* wifi_scanner_alloc(ExternalRadioManager* radio_manager) {
    if (!radio_manager) return NULL;

    WifiScanner* scanner = malloc(sizeof(WifiScanner));
    if (!scanner) return NULL;

    memset(scanner, 0, sizeof(WifiScanner));

    scanner->radio = radio_manager;
    scanner->mutex = furi_mutex_alloc(FuriMutexTypeNormal);

    // Default configuration
    scanner->config.scan_mode = WifiScanModeActive;
    scanner->config.detect_hidden = true;
    scanner->config.detect_deauths = true;
    scanner->config.channel = 0;  // Channel hop
    scanner->config.dwell_time_ms = 100;
    scanner->config.rssi_threshold = -90;

    FURI_LOG_I(TAG, "WiFi scanner allocated");
    return scanner;
}

void wifi_scanner_free(WifiScanner* scanner) {
    if (!scanner) return;

    wifi_scanner_stop(scanner);

    if (scanner->mutex) {
        furi_mutex_free(scanner->mutex);
    }

    free(scanner);
    FURI_LOG_I(TAG, "WiFi scanner freed");
}

void wifi_scanner_configure(
    WifiScanner* scanner,
    const WifiScannerConfig* config) {

    if (!scanner || !config) return;

    furi_mutex_acquire(scanner->mutex, FuriWaitForever);
    memcpy(&scanner->config, config, sizeof(WifiScannerConfig));
    furi_mutex_release(scanner->mutex);
}

void wifi_scanner_set_scan_mode(WifiScanner* scanner, WifiScanMode mode) {
    if (!scanner) return;
    furi_mutex_acquire(scanner->mutex, FuriWaitForever);
    scanner->config.scan_mode = mode;
    furi_mutex_release(scanner->mutex);
}

// ============================================================================
// Public API - Scanner Control
// ============================================================================

bool wifi_scanner_is_available(WifiScanner* scanner) {
    if (!scanner || !scanner->radio) return false;

    // Check if external radio is connected and supports WiFi
    if (!external_radio_is_connected(scanner->radio)) return false;

    uint32_t caps = external_radio_get_capabilities(scanner->radio);
    return (caps & EXT_RADIO_CAP_WIFI_SCAN) != 0;
}

bool wifi_scanner_start(WifiScanner* scanner) {
    if (!scanner || scanner->running) return false;

    if (!wifi_scanner_is_available(scanner)) {
        FURI_LOG_E(TAG, "WiFi scanner not available (no ESP32?)");
        return false;
    }

    FURI_LOG_I(TAG, "Starting WiFi scanner");

    furi_mutex_acquire(scanner->mutex, FuriWaitForever);

    scanner->running = true;
    scanner->should_stop = false;

    // Frames from the ESP32 reach wifi_scanner_handle_radio_data() through the
    // detection scheduler's external radio router (scheduler_external_radio_callback).

    furi_mutex_release(scanner->mutex);

    // Start worker thread
    scanner->worker_thread = furi_thread_alloc_ex(
        "WifiScanWorker", 1536, wifi_scanner_worker, scanner);  // waits for the start ACK
    furi_thread_start(scanner->worker_thread);

    return true;
}

void wifi_scanner_stop(WifiScanner* scanner) {
    if (!scanner || !scanner->running) return;

    FURI_LOG_I(TAG, "Stopping WiFi scanner");

    scanner->should_stop = true;

    if (scanner->worker_thread) {
        furi_thread_join(scanner->worker_thread);
        furi_thread_free(scanner->worker_thread);
        scanner->worker_thread = NULL;
    }

    furi_mutex_acquire(scanner->mutex, FuriWaitForever);
    scanner->running = false;
    furi_mutex_release(scanner->mutex);
}

bool wifi_scanner_is_running(WifiScanner* scanner) {
    if (!scanner) return false;
    return scanner->running;
}

// ============================================================================
// Public API - Channel Control
// ============================================================================

void wifi_scanner_set_channel(WifiScanner* scanner, uint8_t channel) {
    if (!scanner) return;

    furi_mutex_acquire(scanner->mutex, FuriWaitForever);
    scanner->config.channel = channel;
    furi_mutex_release(scanner->mutex);
}

uint8_t wifi_scanner_get_channel(WifiScanner* scanner) {
    if (!scanner) return 0;
    return scanner->current_channel;
}

// ============================================================================
// Public API - Statistics and Network Access
// ============================================================================

void wifi_scanner_get_stats(WifiScanner* scanner, WifiScannerStats* stats) {
    if (!scanner || !stats) return;

    furi_mutex_acquire(scanner->mutex, FuriWaitForever);
    memcpy(stats, &scanner->stats, sizeof(WifiScannerStats));
    furi_mutex_release(scanner->mutex);
}

uint8_t wifi_scanner_get_network_count(WifiScanner* scanner) {
    if (!scanner) return 0;
    return scanner->network_count;
}

bool wifi_scanner_get_network(
    WifiScanner* scanner,
    uint8_t index,
    WifiNetworkExtended* network) {

    if (!scanner || !network || index >= scanner->network_count) return false;

    furi_mutex_acquire(scanner->mutex, FuriWaitForever);
    memcpy(network, &scanner->networks[index], sizeof(WifiNetworkExtended));
    furi_mutex_release(scanner->mutex);

    return true;
}

void wifi_scanner_clear_networks(WifiScanner* scanner) {
    if (!scanner) return;

    furi_mutex_acquire(scanner->mutex, FuriWaitForever);
    scanner->network_count = 0;
    memset(scanner->networks, 0, sizeof(scanner->networks));
    furi_mutex_release(scanner->mutex);
}
