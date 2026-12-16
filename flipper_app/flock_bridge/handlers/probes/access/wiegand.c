/**
 * Wiegand Replay Probe
 *
 * Wiegand protocol transmission for access control research.
 */

#include "../probes.h"
#include "../../passive/passive.h"
#include <furi.h>
#include <furi_hal_gpio.h>

#define TAG "ProbeWiegand"

void handle_wiegand_replay_tx(FlockBridgeApp* app, const uint8_t* buffer, size_t length) {
    // Authorisation gate: refuse before parsing unless armed on the Flipper
    if (!flock_probe_check_armed(app)) return;

    notification_message(app->notifications, &sequence_blink_magenta_10);
    notification_message(app->notifications, &sequence_blink_magenta_10);

    FlockWiegandReplayPayload wiegand_payload;
    if (!flock_protocol_parse_wiegand_replay(buffer, length, &wiegand_payload)) {
        flock_probe_send_error(app, FLOCK_ERR_INVALID_PARAM, "Invalid Wiegand parameters");
        return;
    }

    FURI_LOG_I(TAG, "Wiegand Replay TX: FC=%lu, CN=%lu, %u-bit",
        wiegand_payload.facility_code, wiegand_payload.card_number, wiegand_payload.bit_length);

    // Supported formats: "even parity + FC + CN + odd parity", parity over
    // each half of the data bits.
    //   26-bit (H10301): 8-bit facility, 16-bit card
    //   34-bit:         16-bit facility, 16-bit card
    // Anything else would be clocked out wrong, so it is rejected.
    uint8_t fc_bits, cn_bits;
    if (wiegand_payload.bit_length == 26) {
        fc_bits = 8;
        cn_bits = 16;
    } else if (wiegand_payload.bit_length == 34) {
        fc_bits = 16;
        cn_bits = 16;
    } else {
        flock_probe_send_error(app, FLOCK_ERR_INVALID_PARAM,
            "Unsupported Wiegand length (26 or 34 bits)");
        return;
    }

    if (wiegand_payload.facility_code >= (1UL << fc_bits) ||
        wiegand_payload.card_number >= (1UL << cn_bits)) {
        flock_probe_send_error(app, FLOCK_ERR_INVALID_PARAM,
            "Wiegand facility/card value out of range for format");
        return;
    }

    // D0 is PC0, the pin the inductive-loop listener counts edges on
    // (handlers/passive/passive_gpio.c). Driving it while that listener runs
    // would push current into whatever feeds the pin and corrupt its
    // measurement: refuse until the listener is stopped.
    if (flock_passive_gpio_is_listening()) {
        FURI_LOG_W(TAG, "Wiegand refused: loop listener holds PC0");
        flock_probe_send_error(app, FLOCK_ERR_BUSY,
            "PC0 in use by the loop listener - stop it first");
        return;
    }

    const uint8_t total_bits = wiegand_payload.bit_length;
    const uint8_t data_bits = fc_bits + cn_bits;  // total_bits - 2
    const uint8_t half = data_bits / 2;

    uint64_t data = ((uint64_t)wiegand_payload.facility_code << cn_bits) |
                    (uint64_t)wiegand_payload.card_number;

    // Even parity over the first (most significant) half of the data bits
    uint8_t ones_first = 0, ones_second = 0;
    for (uint8_t i = 0; i < data_bits; i++) {
        if (data & (1ULL << i)) {
            if (i >= data_bits - half) {
                ones_first++;
            } else {
                ones_second++;
            }
        }
    }
    uint64_t parity_even = (ones_first % 2) ? 1 : 0;   // make first half + P even
    uint64_t parity_odd = (ones_second % 2) ? 0 : 1;   // make second half + P odd

    uint64_t wiegand_data = (parity_even << (total_bits - 1)) | (data << 1) | parity_odd;

    const uint32_t PULSE_WIDTH_US = 50, PULSE_INTERVAL_US = 2000;

    // Configure Wiegand data lines (D0 = PC0, D1 = PC1)
    furi_hal_gpio_init(&gpio_ext_pc0, GpioModeOutputPushPull, GpioPullUp, GpioSpeedVeryHigh);
    furi_hal_gpio_init(&gpio_ext_pc1, GpioModeOutputPushPull, GpioPullUp, GpioSpeedVeryHigh);
    furi_hal_gpio_write(&gpio_ext_pc0, true);
    furi_hal_gpio_write(&gpio_ext_pc1, true);

    FURI_LOG_I(TAG, "Wiegand: sending %u bits, data=0x%llX", total_bits, wiegand_data);

    // Transmit Wiegand data, MSB first
    for (int bit = total_bits - 1; bit >= 0; bit--) {
        if (probe_runtime_cancel_requested(app)) break;
        const GpioPin* pin = (wiegand_data & (1ULL << bit)) ? &gpio_ext_pc1 : &gpio_ext_pc0;
        furi_hal_gpio_write(pin, false);
        furi_delay_us(PULSE_WIDTH_US);
        furi_hal_gpio_write(pin, true);
        furi_delay_us(PULSE_INTERVAL_US);
    }

    // Reset GPIO to high-impedance
    furi_hal_gpio_init(&gpio_ext_pc0, GpioModeAnalog, GpioPullNo, GpioSpeedLow);
    furi_hal_gpio_init(&gpio_ext_pc1, GpioModeAnalog, GpioPullNo, GpioSpeedLow);

    FURI_LOG_I(TAG, "Wiegand Replay TX complete");

    flock_probe_send_ok(app);
}
