/**
 * IR Strobe Probe
 *
 * Infrared strobe pattern generation for IR device testing and research.
 */

#include "../probes.h"
#include <furi.h>
#include <furi_hal_infrared.h>

#define TAG "ProbeIR"

// Strobe timing state consumed by the IR async TX data callback (ISR context)
typedef struct {
    uint32_t mark_us;
    uint32_t space_us;
    uint32_t cycles_left;
    bool next_is_mark;
    volatile bool cancel_requested;
    volatile bool done;
} IrStrobeTxState;

static FuriHalInfraredTxGetDataState
    ir_strobe_tx_callback(void* context, uint32_t* duration, bool* level) {
    IrStrobeTxState* st = context;
    if (st->cancel_requested) {
        st->done = true;
        *level = false;
        *duration = 1000;
        return FuriHalInfraredTxGetDataStateLastDone;
    }
    if (st->next_is_mark) {
        st->next_is_mark = false;
        *level = true;  // carrier on
        *duration = st->mark_us;
        return FuriHalInfraredTxGetDataStateOk;
    }
    st->next_is_mark = true;
    *level = false;  // carrier off
    *duration = st->space_us;
    if (st->cycles_left > 0) st->cycles_left--;
    bool last = st->cycles_left == 0;
    if (last) st->done = true;
    return last ? FuriHalInfraredTxGetDataStateLastDone : FuriHalInfraredTxGetDataStateOk;
}

void handle_ir_strobe_tx(FlockBridgeApp* app, const uint8_t* buffer, size_t length) {
    // Authorisation gate: refuse before parsing unless armed on the Flipper
    if (!flock_probe_check_armed(app)) return;

    notification_message(app->notifications, &sequence_blink_magenta_10);
    notification_message(app->notifications, &sequence_blink_magenta_10);

    FlockIrStrobePayload ir_payload;
    if (!flock_protocol_parse_ir_strobe(buffer, length, &ir_payload)) {
        flock_probe_send_error(app, FLOCK_ERR_INVALID_PARAM, "Invalid IR strobe parameters");
        return;
    }

    FURI_LOG_I(TAG, "IR Strobe TX: %u Hz, %u%% duty, %u ms",
        ir_payload.frequency_hz, ir_payload.duty_cycle, ir_payload.duration_ms);

    // Validate parameters
    if (ir_payload.frequency_hz < 1 || ir_payload.frequency_hz > 100 ||
        ir_payload.duty_cycle < 1 || ir_payload.duty_cycle > 100 ||
        ir_payload.duration_ms < 100 || ir_payload.duration_ms > FLOCK_PROBE_MAX_AIRTIME_MS) {
        flock_probe_send_error(app, FLOCK_ERR_INVALID_PARAM, "IR strobe params out of range");
        return;
    }

    // Calculate timing parameters
    uint32_t period_ms = 1000 / ir_payload.frequency_hz;
    uint32_t on_time_ms = (period_ms * ir_payload.duty_cycle) / 100;
    uint32_t off_time_ms = period_ms - on_time_ms;
    uint32_t total_cycles = ir_payload.duration_ms / period_ms;

    if (on_time_ms < 1) on_time_ms = 1;
    if (off_time_ms < 1) off_time_ms = 1;
    // The 1 ms floors above can make a cycle longer than period_ms (100 Hz at
    // 1% duty: 1 + 9 ms became 1 + 10), which let the run exceed its requested
    // duration and the airtime cap. Count cycles of the real length.
    total_cycles = ir_payload.duration_ms / (on_time_ms + off_time_ms);
    if (total_cycles < 1) total_cycles = 1;

    FURI_LOG_I(TAG, "IR Strobe: %lu cycles, %lu ms on, %lu ms off",
        total_cycles, on_time_ms, off_time_ms);

    // Flipper IR uses 38kHz carrier modulation
    // We strobe by sending bursts of 38kHz carrier
    const uint32_t IR_CARRIER_FREQ = 38000;
    const float IR_DUTY_CYCLE = 0.33f;

    // The IR receiver (scheduler's IR scanner) and the transmitter share the
    // IR timer: park RX first. Starting TX while RX is active furi_check-fails.
    bool ir_parked = flock_probe_ir_acquire(app);

    if (furi_hal_infrared_is_busy()) {
        flock_probe_ir_release(app, ir_parked);
        FURI_LOG_E(TAG, "IR hardware busy - cannot strobe");
        flock_probe_send_error(app, FLOCK_ERR_BUSY, "IR hardware busy");
        return;
    }

    notification_message(app->notifications, &sequence_blink_red_10);

    // Async TX needs a data callback before start; it yields the strobe
    // timings and ends with LastDone, after which TX stops by itself.
    IrStrobeTxState st = {
        .mark_us = on_time_ms * 1000,
        .space_us = off_time_ms * 1000,
        .cycles_left = total_cycles,
        .next_is_mark = true,
        .cancel_requested = false,
        .done = false,
    };
    furi_hal_infrared_async_tx_set_data_isr_callback(ir_strobe_tx_callback, &st);
    furi_hal_infrared_async_tx_start(IR_CARRIER_FREQ, IR_DUTY_CYCLE);
    while (!st.done) {
        if (probe_runtime_cancel_requested(app)) st.cancel_requested = true;
        furi_delay_ms(10);
    }
    furi_hal_infrared_async_tx_wait_termination();
    furi_hal_infrared_async_tx_set_data_isr_callback(NULL, NULL);

    flock_probe_ir_release(app, ir_parked);

    FURI_LOG_I(TAG, "IR Strobe TX complete: %lu cycles at %u Hz",
        total_cycles, ir_payload.frequency_hz);
    notification_message(app->notifications, &sequence_blink_red_100);

    // Send success response
    flock_probe_send_ok(app);
}
