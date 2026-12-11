/**
 * BLE Active Scan Probe
 *
 * Configures BLE scanning mode (active/passive) for device discovery.
 */

#include "../probes.h"
#include "../../../helpers/external_radio.h"
#include <furi.h>

#define TAG "ProbeBLE"

void handle_ble_active_scan(FlockBridgeApp* app, const uint8_t* buffer, size_t length) {
    // Authorisation gate: refuse before parsing unless armed on the Flipper
    if (!flock_probe_check_armed(app)) return;

    notification_message(app->notifications, &sequence_blink_magenta_10);
    notification_message(app->notifications, &sequence_blink_magenta_10);

    FlockBleActiveScanPayload ble_payload;
    if (!flock_protocol_parse_ble_active_scan(buffer, length, &ble_payload)) {
        flock_probe_send_error(app, FLOCK_ERR_INVALID_PARAM, "Invalid BLE scan parameters");
        return;
    }

    FURI_LOG_I(TAG, "BLE Active Scan: %s",
        ble_payload.active_mode ? "enabled" : "disabled");

    // Try external radio first (ESP32/nRF with full BLE stack)
    if (app->external_radio && external_radio_is_connected(app->external_radio)) {
        uint32_t caps = external_radio_get_capabilities(app->external_radio);
        if (caps & EXT_RADIO_CAP_BLE_SCAN) {
            uint8_t cmd_data[1] = { ble_payload.active_mode };
            // Report the radio's actual ACK/NACK rather than "bytes queued"
            if (flock_probe_ext_command(app,
                    ble_payload.active_mode ? ExtRadioCmdBleScanStart : ExtRadioCmdBleScanStop,
                    cmd_data, 1, FLOCK_PROBE_EXT_ACK_TIMEOUT_MS)) {
                FURI_LOG_I(TAG, "BLE Active Scan: configured via external radio");
                notification_message(app->notifications, &sequence_blink_blue_100);
                flock_probe_send_ok(app);
            }
            return;
        }
    }

    // The internal radio cannot scan actively (the BT stack serves BT Serial),
    // so without an external radio nothing active can happen. Say so instead of
    // answering OK, and leave the passive scanner as the user configured it.
    if (ble_payload.active_mode) {
        FURI_LOG_W(TAG, "BLE Active Scan: needs an external radio");
        flock_probe_send_error(app, FLOCK_ERR_NOT_IMPLEMENTED,
            "Active BLE scan needs an external radio");
        return;
    }

    // Passive was asked for and nothing active is running: nothing to do
    flock_probe_send_ok(app);
}
