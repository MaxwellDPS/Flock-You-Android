#include "ble_scanner_internal.h"
#include <string.h>
#include <stdlib.h>

// ============================================================================
// BLE Scanner Core Module
// ============================================================================
// Analyses BLE advertisements (tracker / popup-spam / following detection).
//
// The Flipper's own radio cannot supply advertisements to a FAP:
//
// - The SDK exposes no observer/central (scan) API; the BLE stack is
//   peripheral-only for applications.
//
// - An earlier version listened with the HAL "RF test mode"
//   (furi_hal_bt_start_packet_rx / furi_hal_bt_stop_packet_test). That path
//   was removed because it cannot detect anything:
//     * furi_hal_bt_is_testing_supported() is true only for the "full" radio
//       stack. Official firmware ships the "light" stack, so the scan ended
//       immediately - after the phone's BT Serial link had already been
//       dropped for it.
//     * With a full stack, furi_hal_bt_start_packet_rx() is the HCI LE
//       Receiver Test and furi_hal_bt_stop_packet_test() is HCI LE Test End:
//       all it returns is a 16-bit count of Direct-Test-Mode packets. DTM
//       packets use their own sync word, not the advertising access address,
//       so advertisements are not counted, and no payload/address is ever
//       available. Reporting that count as a "device" with a made-up MAC
//       would be a fabricated detection.
//
// Advertisements therefore come only from external hardware (ESP32/nRF) via
// ExtRadioRespBleDevice -> ble_scanner_handle_external_device() ->
// ble_scanner_process_advertisement().

bool ble_scanner_internal_supported(void) {
    // See above: there is no internal source of BLE advertisements.
    return false;
}

// ============================================================================
// Allocation and Cleanup
// ============================================================================

BleScanner* ble_scanner_alloc(void) {
    BleScanner* scanner = malloc(sizeof(BleScanner));
    if (!scanner) return NULL;

    memset(scanner, 0, sizeof(BleScanner));

    scanner->mutex = furi_mutex_alloc(FuriMutexTypeNormal);

    // Default config
    scanner->config.detect_trackers = true;
    scanner->config.detect_spam = true;
    scanner->config.detect_following = true;
    scanner->config.rssi_threshold = -85;
    scanner->config.scan_duration_ms = 2000;

    FURI_LOG_I(TAG, "BLE advertisement analyser allocated (data source: external radio only)");
    return scanner;
}

void ble_scanner_free(BleScanner* scanner) {
    if (!scanner) return;

    if (scanner->mutex) {
        furi_mutex_free(scanner->mutex);
    }

    free(scanner);
    FURI_LOG_I(TAG, "BLE scanner freed");
}

// ============================================================================
// Configuration
// ============================================================================

void ble_scanner_configure(BleScanner* scanner, const BleScannerConfig* config) {
    if (!scanner || !config) return;

    furi_mutex_acquire(scanner->mutex, FuriWaitForever);
    memcpy(&scanner->config, config, sizeof(BleScannerConfig));
    furi_mutex_release(scanner->mutex);
}

// ============================================================================
// Start/Stop Scanning
// ============================================================================
// There is no internal scan to run (see the top of this file). start/stop are
// kept so callers have one place that says so; nothing is started, no thread
// is created and the BT link is never touched.

bool ble_scanner_start(BleScanner* scanner) {
    if (!scanner) return false;

    FURI_LOG_W(TAG, "Internal BLE scan unavailable - advertisements need an external radio");
    return false;
}

void ble_scanner_stop(BleScanner* scanner) {
    UNUSED(scanner);
}

// ============================================================================
// Status and Statistics
// ============================================================================

bool ble_scanner_is_running(BleScanner* scanner) {
    // No internal scan exists, so nothing is ever running
    UNUSED(scanner);
    return false;
}

void ble_scanner_get_stats(BleScanner* scanner, BleScannerStats* stats) {
    if (!scanner || !stats) return;

    furi_mutex_acquire(scanner->mutex, FuriWaitForever);
    memcpy(stats, &scanner->stats, sizeof(BleScannerStats));
    furi_mutex_release(scanner->mutex);
}

// ============================================================================
// External Radio BLE Data Handler
// ============================================================================
// This function is called when external hardware (ESP32/nRF) sends BLE device
// data via the ExtRadioRespBleDevice command.
//
// Expected packet format (after external radio protocol header):
// [0-5]   MAC address (6 bytes)
// [6]     Address type (0=public, 1=random)
// [7]     RSSI (signed int8)
// [8-9]   Advertisement data length (16-bit, big-endian)
// [10+]   Advertisement data (variable length)

void ble_scanner_handle_external_device(
    BleScanner* scanner,
    const uint8_t* data,
    size_t len) {

    if (!scanner || !data) return;

    // Minimum packet: 6 (mac) + 1 (type) + 1 (rssi) + 2 (adv_len) = 10 bytes
#define BLE_RSSI_UNKNOWN_SUBSTITUTE (-75)
    if (len < 10) {
        FURI_LOG_W(TAG, "External BLE device packet too short: %zu bytes", len);
        return;
    }

    // Parse packet
    const uint8_t* mac = data;
    uint8_t address_type = data[6];
    int8_t rssi = (int8_t)data[7];
    uint16_t adv_data_len = (data[8] << 8) | data[9];
    // 127 is the HCI "RSSI not available" value, not +127 dBm: read as the
    // strongest possible signal it raised proximity alerts. Substitute a
    // middling value that still passes the RSSI floor (-90) so the device is
    // not filtered out, but triggers no proximity alert (-50 / -40).
    if (rssi == 127) rssi = BLE_RSSI_UNKNOWN_SUBSTITUTE;

    // Validate advertisement data length
    if ((size_t)(10 + adv_data_len) > len) {
        FURI_LOG_W(TAG, "External BLE packet truncated: adv_len=%u, available=%zu",
            adv_data_len, len - 10);
        adv_data_len = len - 10;  // Use what we have
    }

    const uint8_t* adv_data = (adv_data_len > 0) ? &data[10] : NULL;

    FURI_LOG_D(TAG, "External BLE device: %02X:%02X:%02X:%02X:%02X:%02X RSSI=%d adv_len=%u",
        mac[0], mac[1], mac[2], mac[3], mac[4], mac[5], rssi, adv_data_len);

    // Process through the tracker detection pipeline
    ble_scanner_process_advertisement(
        scanner,
        mac,
        address_type,
        rssi,
        adv_data,
        adv_data_len);
}
