/**
 * Zigbee Beacon Probe
 *
 * Sends an IEEE 802.15.4 beacon request on 2.4 GHz through an external radio
 * that reports EXT_RADIO_CAP_ZIGBEE. The Flipper has no 2.4 GHz 802.15.4 radio
 * of its own, so without such a radio the probe is refused.
 *
 * (An earlier version fell back to keying three OOK pulses at 868.3 MHz and
 * answered OK. That is not a Zigbee beacon request, cannot map a mesh, and
 * transmits on a band the probe's description never mentions, so it is gone.)
 */

#include "../probes.h"
#include "../../../helpers/external_radio.h"
#include <furi.h>

#define TAG "ProbeZigbee"

void handle_zigbee_beacon_tx(FlockBridgeApp* app, const uint8_t* buffer, size_t length) {
    // Authorisation gate: refuse before parsing unless armed on the Flipper
    if (!flock_probe_check_armed(app)) return;

    notification_message(app->notifications, &sequence_blink_magenta_10);
    notification_message(app->notifications, &sequence_blink_magenta_10);

    FlockZigbeeBeaconPayload zigbee_payload;
    if (!flock_protocol_parse_zigbee_beacon(buffer, length, &zigbee_payload)) {
        flock_probe_send_error(app, FLOCK_ERR_INVALID_PARAM, "Invalid Zigbee beacon parameters");
        return;
    }

    FURI_LOG_I(TAG, "Zigbee Beacon TX: channel %u", zigbee_payload.channel);

    // 2.4 GHz channels 11-26 (channel 11 = 2405 MHz, 5 MHz apart); 0 = hop
    if (app->external_radio && external_radio_is_connected(app->external_radio)) {
        uint32_t caps = external_radio_get_capabilities(app->external_radio);
        if (caps & EXT_RADIO_CAP_ZIGBEE) {
            uint8_t cmd_data[1] = { zigbee_payload.channel };
            // Report the radio's actual ACK/NACK rather than "bytes queued"
            if (flock_probe_ext_command(app, ExtRadioCmdZigbeeBeacon, cmd_data, 1,
                    FLOCK_PROBE_EXT_ACK_TIMEOUT_MS)) {
                FURI_LOG_I(TAG, "Zigbee Beacon TX: accepted by external radio (ch %u)",
                    zigbee_payload.channel);
                notification_message(app->notifications, &sequence_blink_green_100);
                flock_probe_send_ok(app);
            }
            return;
        }
    }

    FURI_LOG_W(TAG, "Zigbee Beacon: no external radio with 802.15.4 support");
    flock_probe_send_error(app, FLOCK_ERR_NOT_IMPLEMENTED,
        "Zigbee beacon needs an external 802.15.4 radio");
}
