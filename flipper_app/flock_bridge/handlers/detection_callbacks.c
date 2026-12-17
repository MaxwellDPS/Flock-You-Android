/**
 * Detection Callbacks
 *
 * Handles callbacks from the detection scheduler for various RF detections.
 * Each callback serializes the detection and sends it to the connected device.
 *
 * NOTE: Uses lightweight single-detection serializers to avoid stack overflow.
 * The full result structs (e.g., FlockSubGhzScanResult with 16 detections)
 * are too large for Flipper's limited stack (~4KB per thread).
 */

#include "handlers.h"
#include "../protocol/flock_protocol.h"
#include "../helpers/wips_engine.h"
#include <furi.h>

#define TAG "FlockDetection"

void on_subghz_detection(
    const FlockSubGhzDetection* detection,
    uint8_t signal_type,
    const FlockSubGhzIdentity* identity,
    void* context) {
    FlockBridgeApp* app = context;
    if (!app || !detection) return;

    furi_mutex_acquire(app->mutex, FuriWaitForever);
    app->subghz_detection_count++;

    // Use lightweight single-detection serializer (avoids ~500 byte stack alloc)
    uint32_t timestamp = furi_get_tick() / 1000;
    size_t len = flock_protocol_serialize_single_subghz(
        timestamp, detection, signal_type, identity, app->tx_buffer, sizeof(app->tx_buffer));
    if (len > 0) {
        flock_bridge_send_data(app, app->tx_buffer, len);
    }

    furi_mutex_release(app->mutex);
}

void on_subghz_scan_status(
    const FlockSubGhzScanStatus* status,
    const FlockSubGhzFloor* floor,
    void* context) {
    FlockBridgeApp* app = context;
    if (!app || !status) return;

    furi_mutex_acquire(app->mutex, FuriWaitForever);

    // FlockSubGhzScanStatus is small (~28 bytes), safe on stack. With a floor
    // the status carries the floor tail (flock_protocol.h).
    size_t len = flock_protocol_serialize_subghz_status_with_floor(
        status, floor, app->tx_buffer, sizeof(app->tx_buffer));
    if (len > 0) {
        flock_bridge_send_data(app, app->tx_buffer, len);
    }

    furi_mutex_release(app->mutex);
}

void on_subghz_decoded(const FlockSubGhzDetection* detection, const char* decoded_text, void* context) {
    FlockBridgeApp* app = context;
    if (!app || !detection || !decoded_text) return;

    furi_mutex_acquire(app->mutex, FuriWaitForever);

    // Serialized straight into the shared TX buffer (no stack copy of the text)
    uint32_t timestamp = furi_get_tick() / 1000;
    size_t len = flock_protocol_serialize_subghz_decoded(
        timestamp, detection, decoded_text, app->tx_buffer, sizeof(app->tx_buffer));
    if (len > 0) {
        flock_bridge_send_data(app, app->tx_buffer, len);
    }

    furi_mutex_release(app->mutex);
}

void on_subghz_activity(const FlockSubGhzActivity* activity, void* context) {
    FlockBridgeApp* app = context;
    if (!app || !activity) return;

    furi_mutex_acquire(app->mutex, FuriWaitForever);

    size_t len = flock_protocol_serialize_subghz_activity(
        activity, app->tx_buffer, sizeof(app->tx_buffer));
    if (len > 0) {
        flock_bridge_send_data(app, app->tx_buffer, len);
    }

    furi_mutex_release(app->mutex);
}

void on_ble_detection(const FlockBleDevice* device, void* context) {
    FlockBridgeApp* app = context;
    if (!app || !device) return;

    furi_mutex_acquire(app->mutex, FuriWaitForever);
    app->ble_scan_count++;

    // Use lightweight single-detection serializer (avoids ~1KB stack alloc)
    uint32_t timestamp = furi_get_tick() / 1000;
    size_t len = flock_protocol_serialize_single_ble(
        timestamp, device, app->tx_buffer, sizeof(app->tx_buffer));
    if (len > 0) {
        flock_bridge_send_data(app, app->tx_buffer, len);
    }

    furi_mutex_release(app->mutex);
}

bool on_wifi_detection(const FlockWifiNetwork* network, void* context) {
    FlockBridgeApp* app = context;
    if (!app || !network) return true;

    furi_mutex_acquire(app->mutex, FuriWaitForever);
    app->wifi_scan_count++;

    // Use lightweight single-detection serializer (avoids ~1.4KB stack alloc)
    uint32_t timestamp = furi_get_tick() / 1000;
    size_t len = flock_protocol_serialize_single_wifi(
        timestamp, network, app->tx_buffer, sizeof(app->tx_buffer));
    // A dropped frame (TX queue full, no link) is retried by the scanner on the
    // network's next sighting: WiFi networks are reported only when new or changed.
    bool delivered = len == 0 || flock_bridge_send_data(app, app->tx_buffer, len);

    furi_mutex_release(app->mutex);

    // WIPS analysis (alerts come back through on_wips_alert). Done after the
    // network was sent so tx_buffer is free; lock order is engine -> app.
    if (app->wips_engine) {
        flock_wips_engine_analyze_network(app->wips_engine, network);
    }
    return delivered;
}

void on_wips_alert(const FlockWipsAlert* alert, void* context) {
    FlockBridgeApp* app = context;
    if (!app || !alert) return;

    furi_mutex_acquire(app->mutex, FuriWaitForever);
    app->wips_alert_count++;
    size_t len = flock_protocol_serialize_wips_alert(alert, app->tx_buffer, sizeof(app->tx_buffer));
    if (len > 0) {
        flock_bridge_send_data(app, app->tx_buffer, len);
    }
    furi_mutex_release(app->mutex);

    FURI_LOG_W(TAG, "WIPS alert type=%u severity=%u: %s",
        alert->alert_type, alert->severity, alert->description);
    view_dispatcher_send_custom_event(app->view_dispatcher, FlockBridgeEventWipsAlert);
}

void on_wifi_deauth(const uint8_t* bssid, const uint8_t* target, uint8_t reason, uint32_t count, void* context) {
    UNUSED(reason);
    FlockBridgeApp* app = context;
    if (!app || !bssid || !target) return;

    // The WIPS engine decides what a deauth report means (flood -> Critical,
    // a few frames -> one lower-severity alert per BSSID per 5 minutes) and
    // raises the alert through on_wips_alert. Called without app->mutex: the
    // alert callback takes it (lock order: engine -> app).
    if (app->wips_engine) {
        flock_wips_engine_record_deauth(app->wips_engine, bssid, target, count);
        return;
    }

    // No engine: report every deauth record directly, as before.
    furi_mutex_acquire(app->mutex, FuriWaitForever);

    // FlockWipsAlert is ~150 bytes, acceptable on stack
    FlockWipsAlert alert = {0};
    alert.timestamp = furi_get_tick() / 1000;
    alert.alert_type = WipsAlertDeauthAttack;
    alert.severity = WipsSeverityHigh;
    alert.bssid_count = 2;
    memcpy(alert.bssids[0], bssid, 6);
    memcpy(alert.bssids[1], target, 6);
    snprintf(alert.description, sizeof(alert.description), "Deauth attack detected (%lu frames)", (unsigned long)count);
    app->wips_alert_count++;

    size_t len = flock_protocol_serialize_wips_alert(&alert, app->tx_buffer, sizeof(app->tx_buffer));
    if (len > 0) {
        flock_bridge_send_data(app, app->tx_buffer, len);
    }

    furi_mutex_release(app->mutex);
}

void on_ir_detection(const FlockIrDetection* detection, void* context) {
    FlockBridgeApp* app = context;
    if (!app || !detection) return;

    furi_mutex_acquire(app->mutex, FuriWaitForever);
    app->ir_detection_count++;

    // Use lightweight single-detection serializer
    uint32_t timestamp = furi_get_tick() / 1000;
    size_t len = flock_protocol_serialize_single_ir(
        timestamp, detection, app->tx_buffer, sizeof(app->tx_buffer));
    if (len > 0) {
        flock_bridge_send_data(app, app->tx_buffer, len);
    }

    furi_mutex_release(app->mutex);
}

void on_nfc_detection(const FlockNfcDetection* detection, void* context) {
    FlockBridgeApp* app = context;
    if (!app || !detection) return;

    furi_mutex_acquire(app->mutex, FuriWaitForever);
    app->nfc_detection_count++;

    // Use lightweight single-detection serializer
    uint32_t timestamp = furi_get_tick() / 1000;
    size_t len = flock_protocol_serialize_single_nfc(
        timestamp, detection, app->tx_buffer, sizeof(app->tx_buffer));
    if (len > 0) {
        flock_bridge_send_data(app, app->tx_buffer, len);
    }

    furi_mutex_release(app->mutex);
}
