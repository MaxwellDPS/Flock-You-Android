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
    FlockBleActiveScanPayload ble_payload;
    if (!flock_protocol_parse_ble_active_scan(buffer, length, &ble_payload)) {
        flock_probe_send_error(app, FLOCK_ERR_INVALID_PARAM, "Invalid BLE scan parameters");
        return;
    }

    bool ext_ble = app->external_radio && external_radio_is_connected(app->external_radio) &&
                   (external_radio_get_capabilities(app->external_radio) & EXT_RADIO_CAP_BLE_SCAN);

    if (!ble_payload.active_mode) {
        // Back to passive. This only ever stops transmissions (scan requests),
        // so it is honoured without the arm switch: it must stay possible to
        // switch active scanning off after the arm window has run out.
        // Passive scanning itself keeps running; BleScanStart with [0] tells
        // the radio "scan, but passively" (a scan-stop would switch BLE
        // detection off in answer to a "passive" request).
        if (ext_ble) {
            uint8_t cmd_data[1] = {0};
            if (!flock_probe_ext_command(app, ExtRadioCmdBleScanStart,
                    cmd_data, 1, FLOCK_PROBE_EXT_ACK_TIMEOUT_MS)) {
                return;  // error reply already sent
            }
        }
        FURI_LOG_I(TAG, "BLE scan: passive");
        flock_probe_send_ok(app);
        return;
    }

    // Active scanning transmits SCAN_REQ: authorisation gate
    if (!flock_probe_check_armed(app)) return;

    notification_message(app->notifications, &sequence_blink_magenta_10);
    notification_message(app->notifications, &sequence_blink_magenta_10);

    if (!ext_ble) {
        // The internal radio cannot scan actively (the BT stack serves BT
        // Serial). Say so instead of answering OK.
        FURI_LOG_W(TAG, "BLE Active Scan: needs an external radio with BLE");
        flock_probe_send_error(app, FLOCK_ERR_NOT_IMPLEMENTED,
            "Active BLE scan needs an external radio with BLE");
        return;
    }

    // The radio reverts to passive by itself after a bounded time, so a lost
    // "passive" command cannot leave it sending scan requests.
    uint8_t cmd_data[1] = {1};
    if (flock_probe_ext_command(app, ExtRadioCmdBleScanStart,
            cmd_data, 1, FLOCK_PROBE_EXT_ACK_TIMEOUT_MS)) {
        FURI_LOG_I(TAG, "BLE Active Scan: enabled on external radio");
        notification_message(app->notifications, &sequence_blink_blue_100);
        flock_probe_send_ok(app);
    }
}
