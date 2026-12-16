/**
 * LF Probe (125 kHz)
 *
 * Low-frequency carrier generation for TPMS wake signals and RFID research.
 */

#include "../probes.h"
#include "tire_schedule.h"
#include <furi.h>
#include <furi_hal_rfid.h>

#define TAG "ProbeLF"

void handle_lf_probe_tx(FlockBridgeApp* app, const uint8_t* buffer, size_t length) {
    // Authorisation gate: refuse before parsing unless armed on the Flipper
    if (!flock_probe_check_armed(app)) return;

    notification_message(app->notifications, &sequence_blink_magenta_10);
    notification_message(app->notifications, &sequence_blink_magenta_10);

    const uint8_t schema = probe_runtime_current_schema(app);
    if (schema == 2) {
        FlockLfProbeV2Payload payload;
        if (!flock_protocol_parse_lf_probe_v2(buffer, length, &payload)) {
            flock_probe_send_error(app, FLOCK_ERR_INVALID_PARAM, "Invalid schema 2 LF parameters");
            return;
        }
        FURI_LOG_I(TAG, "LF schema 2: %u ms, mask %u", payload.duration_ms, payload.frequency_mask);
        notification_message(app->notifications, &sequence_blink_cyan_10);
        if (tire_schedule_execute(app, &payload)) {
            notification_message(app->notifications, &sequence_blink_cyan_100);
            flock_probe_send_ok(app);
        } else {
            furi_hal_rfid_pins_reset();
            flock_probe_send_error(app, FLOCK_ERR_HARDWARE_FAIL, "LF output failed to start");
        }
        return;
    }

    // Direct legacy payloads historically accepted a two-byte prefix. Schema 1
    // is deliberately exact; schema dispatch never reinterprets trailing bytes.
    if (schema == 1 && (length != FLOCK_HEADER_SIZE + 2 ||
                        buffer[2] != 2 || buffer[3] != 0)) {
        flock_probe_send_error(app, FLOCK_ERR_INVALID_PARAM, "Schema 1 LF body must be two bytes");
        return;
    }
    FlockLfProbePayload lf_payload;
    if (!flock_protocol_parse_lf_probe(buffer, length, &lf_payload)) {
        flock_probe_send_error(app, FLOCK_ERR_INVALID_PARAM, "Invalid LF probe parameters");
        return;
    }

    FURI_LOG_I(TAG, "LF Probe TX: %u ms", lf_payload.duration_ms);

    // Validate duration (capped at the per-command airtime limit)
    if (lf_payload.duration_ms < 100 || lf_payload.duration_ms > FLOCK_PROBE_MAX_AIRTIME_MS) {
        flock_probe_send_error(app, FLOCK_ERR_INVALID_PARAM, "Duration must be 100-5000ms");
        return;
    }

    // Initialize RFID hardware for 125kHz transmission
    // TPMS sensors typically wake on 125kHz LF carrier for ~5ms
    FURI_LOG_I(TAG, "LF Probe: Initializing 125kHz carrier");

    // Configure RFID for carrier-only mode (no modulation)
    furi_hal_rfid_pins_reset();
    furi_hal_rfid_tim_read_start(125000, 0.5f);  // 125kHz, 50% duty cycle

    // Enable the carrier
    furi_hal_rfid_pin_pull_pulldown();

    // Hold carrier in bounded slices so cancel/disarm/deadline always reaches pin cleanup.
    notification_message(app->notifications, &sequence_blink_cyan_10);
    uint32_t remaining_ms = lf_payload.duration_ms;
    while (remaining_ms > 0 && !probe_runtime_cancel_requested(app)) {
        uint32_t slice_ms = remaining_ms > 50 ? 50 : remaining_ms;
        furi_delay_ms(slice_ms);
        remaining_ms -= slice_ms;
    }

    // Stop carrier and reset pins
    furi_hal_rfid_tim_read_stop();
    furi_hal_rfid_pins_reset();

    FURI_LOG_I(TAG, "LF Probe TX complete: %u ms carrier", lf_payload.duration_ms);
    notification_message(app->notifications, &sequence_blink_cyan_100);

    // Send success response
    flock_probe_send_ok(app);
}
