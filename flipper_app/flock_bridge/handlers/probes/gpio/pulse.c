/**
 * GPIO Pulse Probe
 *
 * GPIO pulse generation for inductive loop detection research.
 */

#include "../probes.h"
#include <furi.h>
#include <furi_hal_gpio.h>

#define TAG "ProbeGPIO"

void handle_gpio_pulse_tx(FlockBridgeApp* app, const uint8_t* buffer, size_t length) {
    // Authorisation gate: refuse before parsing unless armed on the Flipper
    if (!flock_probe_check_armed(app)) return;

    notification_message(app->notifications, &sequence_blink_magenta_10);
    notification_message(app->notifications, &sequence_blink_magenta_10);

    FlockGpioPulsePayload gpio_payload;
    if (!flock_protocol_parse_gpio_pulse(buffer, length, &gpio_payload)) {
        flock_probe_send_error(app, FLOCK_ERR_INVALID_PARAM, "Invalid GPIO pulse parameters");
        return;
    }

    FURI_LOG_I(TAG, "GPIO Pulse TX: %lu Hz, %u ms, %u pulses",
        gpio_payload.frequency_hz, gpio_payload.duration_ms, gpio_payload.pulse_count);

    // Validate parameters for safety. pulse_count: 0 = pulse for the whole
    // duration; 1-20 = at most that many pulses (a short burst).
    if (gpio_payload.frequency_hz < 1 || gpio_payload.frequency_hz > 500000 ||
        gpio_payload.duration_ms < 10 || gpio_payload.duration_ms > FLOCK_PROBE_MAX_AIRTIME_MS ||
        gpio_payload.pulse_count > 20) {
        flock_probe_send_error(app, FLOCK_ERR_INVALID_PARAM, "GPIO pulse params out of range");
        return;
    }

    // Calculate pulse timing (64-bit: 5000 ms x 500 kHz overflows 32 bits)
    uint32_t half_period_us = 500000 / gpio_payload.frequency_hz;
    uint32_t total_pulses =
        (uint32_t)(((uint64_t)gpio_payload.duration_ms * gpio_payload.frequency_hz) / 1000);
    if (gpio_payload.pulse_count > 0 && total_pulses > gpio_payload.pulse_count) {
        total_pulses = gpio_payload.pulse_count;
    }
    if (total_pulses == 0) {
        // e.g. 10 ms at 50 Hz: nothing would be emitted, so do not answer OK
        flock_probe_send_error(app, FLOCK_ERR_INVALID_PARAM,
            "GPIO pulse: duration shorter than one period");
        return;
    }

    // Configure GPIO pin C3 as output
    furi_hal_gpio_init(&gpio_ext_pc3, GpioModeOutputPushPull, GpioPullNo, GpioSpeedVeryHigh);

    FURI_LOG_I(TAG, "GPIO Pulse: generating %lu pulses at %lu Hz", total_pulses, gpio_payload.frequency_hz);

    // Generate pulse train
    // Slow trains sleep (other threads run); fast ones need the busy-wait's
    // microsecond timing.
    bool slow = half_period_us >= 2000;
    for (uint32_t i = 0; i < total_pulses; i++) {
        if ((i & 31) == 0 && probe_runtime_cancel_requested(app)) break;
        furi_hal_gpio_write(&gpio_ext_pc3, true);
        if (slow) {
            uint32_t delay_left = half_period_us / 1000;
            while (delay_left && !probe_runtime_cancel_requested(app)) {
                uint32_t slice = delay_left > 50 ? 50 : delay_left;
                furi_delay_ms(slice);
                delay_left -= slice;
            }
        } else furi_delay_us(half_period_us);
        furi_hal_gpio_write(&gpio_ext_pc3, false);
        if (slow) {
            uint32_t delay_left = half_period_us / 1000;
            while (delay_left && !probe_runtime_cancel_requested(app)) {
                uint32_t slice = delay_left > 50 ? 50 : delay_left;
                furi_delay_ms(slice);
                delay_left -= slice;
            }
        } else furi_delay_us(half_period_us);
    }

    // Reset GPIO to input (high-impedance)
    furi_hal_gpio_init(&gpio_ext_pc3, GpioModeAnalog, GpioPullNo, GpioSpeedLow);

    FURI_LOG_I(TAG, "GPIO Pulse TX complete");

    // Send success response
    flock_probe_send_ok(app);
}
