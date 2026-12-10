/**
 * WiFi Probe
 *
 * WiFi probe request transmission via external ESP32 radio.
 */

#include "../probes.h"
#include "../../../helpers/external_radio.h"
#include <furi.h>
#include <string.h>

#define TAG "ProbeWiFi"

void handle_wifi_probe_tx(FlockBridgeApp* app, const uint8_t* buffer, size_t length) {
    // Authorisation gate: refuse before parsing unless armed on the Flipper
    if (!flock_probe_check_armed(app)) return;

    notification_message(app->notifications, &sequence_blink_magenta_10);
    notification_message(app->notifications, &sequence_blink_magenta_10);

    FlockWifiProbePayload wifi_payload;
    if (!flock_protocol_parse_wifi_probe(buffer, length, &wifi_payload)) {
        flock_probe_send_error(app, FLOCK_ERR_INVALID_PARAM, "Invalid WiFi probe parameters");
        return;
    }

    FURI_LOG_I(TAG, "WiFi Probe TX: SSID '%.*s'",
        wifi_payload.ssid_len, wifi_payload.ssid);

    // Check if external radio (ESP32) is available
    if (!app->external_radio || !external_radio_is_connected(app->external_radio)) {
        FURI_LOG_W(TAG, "WiFi Probe: External radio not available");
        flock_probe_send_error(app, FLOCK_ERR_HARDWARE_FAIL, "ESP32 radio not connected");
        return;
    }

    // Build command packet for ESP32: [ssid_len][ssid...]
    uint8_t cmd_data[34];
    cmd_data[0] = wifi_payload.ssid_len;
    memcpy(&cmd_data[1], wifi_payload.ssid, wifi_payload.ssid_len);

    // Send WiFi probe command to external radio and wait for its ACK/NACK
    if (!flock_probe_ext_command(app, ExtRadioCmdWifiProbe, cmd_data,
            1 + wifi_payload.ssid_len, FLOCK_PROBE_EXT_ACK_TIMEOUT_MS)) {
        FURI_LOG_E(TAG, "WiFi Probe TX: ESP32 did not accept the command");
        return;
    }

    FURI_LOG_I(TAG, "WiFi Probe TX: accepted by ESP32");
    notification_message(app->notifications, &sequence_blink_cyan_100);
    flock_probe_send_ok(app);
}
