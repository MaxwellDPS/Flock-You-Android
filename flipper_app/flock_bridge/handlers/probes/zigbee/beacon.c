/**
 * Zigbee Beacon Probe
 *
 * Zigbee beacon transmission for mesh network mapping.
 * Uses external radio for 2.4GHz or Sub-GHz fallback for 868/915 MHz.
 */

#include "../probes.h"
#include "../../../helpers/external_radio.h"
#include <furi.h>
#include <furi_hal_subghz.h>

#define TAG "ProbeZigbee"

#define ZIGBEE_BURST_COUNT 3
#define ZIGBEE_BURST_US    500

typedef struct {
    uint8_t remaining;  // remaining half-periods
    bool level;
} ZigbeeBurstState;

// ISR context: alternating 500us on/off, then end of stream
static LevelDuration zigbee_burst_yield(void* context) {
    ZigbeeBurstState* st = context;
    if (st->remaining == 0) return level_duration_reset();
    st->remaining--;
    bool level = st->level;
    st->level = !st->level;
    return level_duration_make(level, ZIGBEE_BURST_US);
}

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

    // Zigbee uses 2.4GHz (channels 11-26) which maps to specific frequencies
    // Channel 11 = 2405 MHz, each channel is 5 MHz apart
    // We can use Sub-GHz for some Zigbee-like protocols at 868/915 MHz
    // or use external radio for true 2.4GHz Zigbee

    // Try external radio first (ESP32/CC2531 with Zigbee stack)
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

    // Fallback: Use Sub-GHz for 868/915 MHz Zigbee-like beacon
    // This won't work for standard 2.4GHz Zigbee but can probe some industrial sensors
    FURI_LOG_W(TAG, "Zigbee Beacon: No 2.4GHz radio, using Sub-GHz fallback");

    // 868.3 MHz is used by some Zigbee-like protocols in EU (IEEE 802.15.4g)
    // 915 MHz band is used in US
    uint32_t freq = 868300000; // EU frequency

    // The scheduler's Sub-GHz scanner shares this CC1101 - park it for the TX
    bool scanner_parked = flock_probe_subghz_radio_acquire(app);

    // Send a simple beacon-like OOK pulse pattern: 3 x (500us on, 500us off)
    // IEEE 802.15.4 uses O-QPSK at 2.4GHz; this only triggers simple listeners.
    ZigbeeBurstState st = {.remaining = ZIGBEE_BURST_COUNT * 2, .level = true};
    const char* err_msg = NULL;
    uint8_t err = flock_probe_subghz_tx_async(freq, zigbee_burst_yield, &st, 1000, &err_msg);

    flock_probe_subghz_radio_release(app, scanner_parked);

    if (err != FLOCK_ERR_NONE) {
        flock_probe_send_error(app, err, err_msg ? err_msg : "Sub-GHz beacon TX failed");
        return;
    }

    FURI_LOG_I(TAG, "Zigbee Beacon TX: Sub-GHz fallback complete at %lu Hz", freq);
    notification_message(app->notifications, &sequence_blink_yellow_100);

    flock_probe_send_ok(app);
}
