#include "tire_schedule.h"
#ifndef TIRE_SCHEDULE_HOST_TEST
#include "../probes.h"
#include "../../../scanners/subghz/protocols/flock_subghz_decoders.h"
#include "../../../scanners/subghz/protocols/flock_subghz_presets.h"
#include <furi_hal_rfid.h>
#endif
#include <string.h>

#define TIRE_PRESET_MASK_ALL 0x000f
#define TIRE_DELAY_SLICE_MS 50
#define TIRE_LF_FREQUENCY_HZ 125000
#define TIRE_MAX_FREQUENCIES 2
#define TIRE_MAX_RX_CONTEXTS (TIRE_MAX_FREQUENCIES * (1 + 4 + 4)) // prepare + PRE + POST

typedef struct TireSchedule TireSchedule;

typedef struct {
    TireSchedule* schedule;
    uint8_t phase;
    uint32_t generation;
    bool active;
    uint32_t emitted_frames;
} TireRxContext;

struct TireSchedule {
    void* context;
    const TireScheduleHooks* hooks;
    TireRxContext rx_contexts[TIRE_MAX_RX_CONTEXTS];
    TireRxContext* active_rx;
    uint32_t rx_context_count;
    uint32_t next_generation;
};

typedef struct {
    uint32_t frequency_hz;
    uint8_t coverage_status;
    uint16_t preset_mask;
} TireFrequencyPlan;

static void write_u16(uint8_t* p, uint16_t value) {
    p[0] = value & 0xff;
    p[1] = (value >> 8) & 0xff;
}

static void write_u32(uint8_t* p, uint32_t value) {
    p[0] = value & 0xff;
    p[1] = (value >> 8) & 0xff;
    p[2] = (value >> 16) & 0xff;
    p[3] = (value >> 24) & 0xff;
}

static uint8_t preset_for_bit(uint8_t bit) {
    return bit; // Same 0..3 ordering as SubGhzPresetType.
}

static uint8_t preset_count(uint16_t mask) {
    uint8_t count = 0;
    for (uint8_t bit = 0; bit < 4; bit++) {
        if (mask & (1U << bit)) count++;
    }
    return count;
}

static void emit_rf_output(
    TireSchedule* schedule, uint8_t event, uint16_t planned_ms, uint8_t stop_reason) {
    uint8_t data[8];
    data[0] = event;
    write_u32(data + 1, TIRE_LF_FREQUENCY_HZ);
    write_u16(data + 5, planned_ms);
    data[7] = stop_reason;
    schedule->hooks->emit_observation(
        schedule->context, FlockProbeObservationRfOutputEvent, data, sizeof(data));
}

static void tire_decoded_callback(
    const FlockSubGhzDetection* detection, const char* decoded_text, void* context) {
    TireRxContext* rx = context;
    if (!rx || !rx->schedule || !detection || !decoded_text || !rx->active) return;
    TireSchedule* schedule = rx->schedule;
    // A receiver is joined before each phase change. These captured values also
    // reject a callback queued just before that join/change.
    if (rx->generation != schedule->next_generation - 1 ||
        (rx->phase != FlockProbeTpmsPhasePre && rx->phase != FlockProbeTpmsPhasePost)) return;

    uint8_t data[23 + FLOCK_SUBGHZ_DECODED_TEXT_MAX] = {0};
    write_u32(data, detection->frequency);
    data[4] = (uint8_t)detection->rssi;
    data[5] = detection->protocol_id;
    size_t text_len = 0;
    while (text_len < FLOCK_SUBGHZ_DECODED_TEXT_MAX && decoded_text[text_len] != '\0') text_len++;
    data[6] = (uint8_t)text_len;
    memcpy(data + 7, detection->protocol_name, 16);
    if (text_len) memcpy(data + 23, decoded_text, text_len);
    const uint16_t data_len = (uint16_t)(23 + text_len);
    if (schedule->hooks->emit_observation(
            schedule->context, FlockProbeObservationSubGhzDecoderText, data, data_len) &&
        rx->emitted_frames < UINT32_MAX) {
        rx->emitted_frames++;
    }
}

static bool receiver_start(
    TireSchedule* schedule, SubGhzScanner* receiver, uint32_t frequency_hz,
    SubGhzPresetType preset, uint8_t phase, bool decode_enabled) {
    if (schedule->rx_context_count >= TIRE_MAX_RX_CONTEXTS) return false;
    TireRxContext* rx = &schedule->rx_contexts[schedule->rx_context_count++];
    memset(rx, 0, sizeof(*rx));
    rx->schedule = schedule;
    rx->phase = phase;
    rx->generation = schedule->next_generation++;
    schedule->active_rx = rx;
    bool started = schedule->hooks->receiver_start(
        schedule->context, receiver, frequency_hz, preset,
        decode_enabled ? tire_decoded_callback : NULL, rx);
    rx->active = started && decode_enabled;
    return started;
}

static void receiver_stop(TireSchedule* schedule, SubGhzScanner* receiver) {
    if (schedule->active_rx) {
        schedule->active_rx->active = false;
        schedule->active_rx->phase = 0;
    }
    schedule->hooks->receiver_stop(schedule->context, receiver);
}

static TireScheduleStopReason stop_reason(TireSchedule* schedule) {
    return schedule->hooks->stop_reason(schedule->context);
}

static void wait_bounded(TireSchedule* schedule, uint32_t duration_ms) {
    uint32_t remaining = duration_ms;
    while (remaining > 0 && stop_reason(schedule) == TireScheduleStopRunning) {
        uint32_t slice = remaining > TIRE_DELAY_SLICE_MS ? TIRE_DELAY_SLICE_MS : remaining;
        schedule->hooks->delay_ms(schedule->context, slice);
        remaining -= slice;
    }
}

static void emit_window(
    TireSchedule* schedule, uint8_t phase, uint32_t frequency_hz, uint8_t status,
    uint16_t actual_duration_ms, uint32_t emitted_frames, uint16_t actual_preset_mask) {
    uint8_t data[11];
    data[0] = phase;
    data[1] = status;
    write_u32(data + 2, frequency_hz);
    write_u16(data + 6, actual_duration_ms);
    data[8] = emitted_frames > UINT8_MAX ? UINT8_MAX : (uint8_t)emitted_frames;
    write_u16(data + 9, actual_preset_mask);
    schedule->hooks->emit_observation(
        schedule->context, FlockProbeObservationTpmsListenWindow, data, sizeof(data));
}

static void prepare_frequency(
    TireSchedule* schedule, SubGhzScanner* receiver, TireFrequencyPlan* plan) {
    plan->coverage_status = FlockProbeTpmsWindowRadioError;
    plan->preset_mask = 0;
    if (!receiver) return;

    // Environment/registry allocation happens in the real receiver start path.
    // Only after that succeeds can decoder coverage be reported honestly.
    if (!receiver_start(
            schedule, receiver, plan->frequency_hz, SubGhzPresetOok650,
            FlockProbeTpmsPhasePre, false)) {
        return;
    }
    uint16_t compatible_mask = 0;
    uint8_t coverage = schedule->hooks->decoder_coverage(
        schedule->context, receiver, plan->frequency_hz, &compatible_mask);
    receiver_stop(schedule, receiver);

    if (coverage == FlockProbeTpmsWindowComplete && compatible_mask == 0) {
        coverage = FlockProbeTpmsWindowCoverageUnknown;
    }
    if (coverage < FlockProbeTpmsWindowComplete ||
        coverage > FlockProbeTpmsWindowCoverageUnknown) {
        coverage = FlockProbeTpmsWindowCoverageUnknown;
    }
    plan->coverage_status = coverage;
    if (coverage == FlockProbeTpmsWindowNoDecoder) {
        plan->preset_mask = 1U << SubGhzPresetOok650;
    } else if (coverage == FlockProbeTpmsWindowCoverageUnknown) {
        plan->preset_mask = compatible_mask ? compatible_mask : TIRE_PRESET_MASK_ALL;
    } else {
        plan->preset_mask = compatible_mask & TIRE_PRESET_MASK_ALL;
    }
}

static void run_window(
    TireSchedule* schedule, SubGhzScanner* receiver, const TireFrequencyPlan* plan,
    uint8_t phase, uint16_t planned_ms) {
    uint8_t status = plan->coverage_status;
    uint16_t actual_mask = 0;
    uint32_t actual_total_ms = 0;
    uint32_t emitted_total = 0;
    const uint8_t total_presets = preset_count(plan->preset_mask);
    uint8_t preset_index = 0;

    if (!receiver || total_presets == 0) {
        emit_window(schedule, phase, plan->frequency_hz,
            stop_reason(schedule) == TireScheduleStopRunning ? status : FlockProbeTpmsWindowCancelled,
            0, 0, 0);
        return;
    }

    for (uint8_t bit = 0; bit < 4 && total_presets > 0; bit++) {
        const uint16_t preset_bit = 1U << bit;
        if (!(plan->preset_mask & preset_bit)) continue;
        if (stop_reason(schedule) != TireScheduleStopRunning) {
            status = FlockProbeTpmsWindowCancelled;
            break;
        }

        const uint16_t slice_ms = planned_ms / total_presets +
            (preset_index + 1 == total_presets ? planned_ms % total_presets : 0);
        if (!receiver_start(
                schedule, receiver, plan->frequency_hz,
                (SubGhzPresetType)preset_for_bit(bit), phase, true)) {
            status = FlockProbeTpmsWindowRadioError;
            preset_index++;
            continue;
        }
        actual_mask |= preset_bit;
        uint32_t started_ms = schedule->hooks->now_ms(schedule->context);
        wait_bounded(schedule, slice_ms);
        uint32_t elapsed_ms = schedule->hooks->now_ms(schedule->context) - started_ms;
        receiver_stop(schedule, receiver);

        actual_total_ms += elapsed_ms;
        emitted_total += schedule->active_rx ? schedule->active_rx->emitted_frames : 0;
        if (stop_reason(schedule) != TireScheduleStopRunning) {
            status = FlockProbeTpmsWindowCancelled;
        } else if (status != FlockProbeTpmsWindowRadioError) {
            status = plan->coverage_status;
        }
        preset_index++;
        if (status == FlockProbeTpmsWindowCancelled) break;
    }

    uint16_t bounded_actual = actual_total_ms > UINT16_MAX ? UINT16_MAX : (uint16_t)actual_total_ms;
    emit_window(schedule, phase, plan->frequency_hz, status,
        bounded_actual, emitted_total, actual_mask);
}

static bool schedule_lf(
    TireSchedule* schedule, const FlockLfProbeV2Payload* payload, TireScheduleStopReason* stop) {
    if (*stop != TireScheduleStopRunning) return true;
    if (!schedule->hooks->lf_start(schedule->context)) return false;

    // RF START is emitted only after the real hardware-start calls completed.
    emit_rf_output(schedule, FlockProbeRfOutputStart, payload->duration_ms, FlockProbeRfStopNormal);
    wait_bounded(schedule, payload->duration_ms);
    *stop = stop_reason(schedule);
    schedule->hooks->lf_stop(schedule->context);

    const bool completed_duration = *stop == TireScheduleStopRunning;
    uint8_t reason = FlockProbeRfStopNormal;
    if (*stop == TireScheduleStopCancelled) reason = FlockProbeRfStopCancelled;
    if (*stop == TireScheduleStopDisarmed) reason = FlockProbeRfStopDisarmed;
    if (*stop == TireScheduleStopDeadline) reason = FlockProbeRfStopDeadline;
    if (*stop == TireScheduleStopInterrupted) reason = FlockProbeRfStopHardwareError;
    if (!completed_duration && reason == FlockProbeRfStopNormal) reason = FlockProbeRfStopDeadline;
    emit_rf_output(schedule, FlockProbeRfOutputStop, payload->duration_ms, reason);
    return true;
}

bool tire_schedule_run_with_hooks(
    const FlockLfProbeV2Payload* payload, void* context, const TireScheduleHooks* hooks) {
    if (!payload || !hooks || !hooks->radio_acquire || !hooks->radio_release ||
        !hooks->receiver_alloc || !hooks->receiver_free || !hooks->receiver_start ||
        !hooks->receiver_stop || !hooks->decoder_coverage || !hooks->lf_start ||
        !hooks->lf_stop || !hooks->stop_reason || !hooks->delay_ms || !hooks->now_ms ||
        !hooks->emit_observation) return false;

    TireSchedule schedule;
    memset(&schedule, 0, sizeof(schedule));
    schedule.context = context;
    schedule.hooks = hooks;
    schedule.next_generation = 1;

    TireFrequencyPlan plans[TIRE_MAX_FREQUENCIES];
    uint8_t frequency_count = 0;
    if (payload->frequency_mask & FLOCK_TIRE_FREQUENCY_315) {
        plans[frequency_count++].frequency_hz = 315000000;
    }
    if (payload->frequency_mask & FLOCK_TIRE_FREQUENCY_433_92) {
        plans[frequency_count++].frequency_hz = 433920000;
    }

    bool parked = frequency_count > 0 ? hooks->radio_acquire(context) : false;
    SubGhzScanner* receiver = frequency_count > 0 && parked ? hooks->receiver_alloc(context) : NULL;
    for (uint8_t i = 0; i < frequency_count; i++) {
        prepare_frequency(&schedule, receiver, &plans[i]);
    }
    for (uint8_t i = 0; i < frequency_count; i++) {
        run_window(&schedule, receiver, &plans[i], FlockProbeTpmsPhasePre,
            payload->pre_listen_ms_per_frequency);
        if (stop_reason(&schedule) != TireScheduleStopRunning) break;
    }

    TireScheduleStopReason stop = stop_reason(&schedule);
    bool lf_ok = schedule_lf(&schedule, payload, &stop);
    if (lf_ok && stop == TireScheduleStopRunning) {
        for (uint8_t i = 0; i < frequency_count; i++) {
            run_window(&schedule, receiver, &plans[i], FlockProbeTpmsPhasePost,
                payload->post_listen_ms_per_frequency);
            if (stop_reason(&schedule) != TireScheduleStopRunning) break;
        }
    }

    if (receiver) schedule.hooks->receiver_free(context, receiver);
    hooks->radio_release(context, parked);
    return lf_ok;
}

// ---- Production hooks ------------------------------------------------------
#ifndef TIRE_SCHEDULE_HOST_TEST

static bool production_acquire(void* context) {
    return flock_probe_subghz_radio_acquire(context);
}

static void production_release(void* context, bool parked) {
    flock_probe_subghz_radio_release(context, parked);
}

static SubGhzScanner* production_receiver_alloc(void* context) {
    (void)context;
    return subghz_scanner_alloc();
}

static void production_receiver_free(void* context, SubGhzScanner* receiver) {
    (void)context;
    subghz_scanner_free(receiver);
}

static bool production_receiver_start(
    void* context, SubGhzScanner* receiver, uint32_t frequency_hz, SubGhzPresetType preset,
    SubGhzDecodedCallback decoded_callback, void* callback_context) {
    (void)context;
    // The tyre sensor decoders of this app need their own radio settings: at the stock data rate
    // the radio samples every 26 us, half a chip, and no frame can be decoded. That table also
    // toggles on noise far more often, so only those decoders are fed while it is loaded
    // (flock_subghz_presets.h, same settings as the TPMS listener profile). The other presets
    // stay stock, for a tyre sensor decoder the firmware may bring.
    const bool tpms_table = preset == SubGhzPreset2FSKDev476;
    subghz_scanner_set_listener(
        receiver, tpms_table, tpms_table ? FLOCK_SUBGHZ_FLAG_TPMS : 0, false);
    if (!subghz_scanner_set_preset_ex(
            receiver, preset, tpms_table ? flock_subghz_preset_tpms : NULL, false)) {
        return false;
    }
    SubGhzScannerConfig config = {
        .detect_replays = false,
        .detect_jamming = false,
        .rssi_threshold = -90,
        .min_signal_duration = 100,
        .callback = NULL,
        .decoded_callback = decoded_callback,
        .callback_context = callback_context,
    };
    subghz_scanner_configure(receiver, &config);
    return subghz_scanner_start(receiver, frequency_hz);
}

static void production_receiver_stop(void* context, SubGhzScanner* receiver) {
    (void)context;
    subghz_scanner_stop(receiver);
}

static uint8_t production_decoder_coverage(
    void* context, SubGhzScanner* receiver, uint32_t frequency_hz, uint16_t* preset_mask) {
    (void)context;
    SubGhzTpmsCoverage coverage = subghz_scanner_get_tpms_coverage(receiver, frequency_hz, preset_mask);
    if (coverage == SubGhzTpmsCoverageAvailable) return FlockProbeTpmsWindowComplete;
    if (coverage == SubGhzTpmsCoverageNone) return FlockProbeTpmsWindowNoDecoder;
    return FlockProbeTpmsWindowCoverageUnknown;
}

static bool production_lf_start(void* context) {
    FlockBridgeApp* app = context;
    if (!app) return false;
    furi_hal_rfid_pins_reset();
    furi_hal_rfid_tim_read_start(TIRE_LF_FREQUENCY_HZ, 0.5f);
    furi_hal_rfid_pin_pull_pulldown();
    return true;
}

static void production_lf_stop(void* context) {
    (void)context;
    furi_hal_rfid_tim_read_stop();
    furi_hal_rfid_pins_reset();
}

static TireScheduleStopReason production_stop_reason(void* context) {
    return (TireScheduleStopReason)probe_runtime_stop_reason(context);
}

static void production_delay(void* context, uint32_t duration_ms) {
    (void)context;
    furi_delay_ms(duration_ms);
}

static uint32_t production_now_ms(void* context) {
    (void)context;
    return (uint32_t)((uint64_t)furi_get_tick() * 1000ULL / furi_kernel_get_tick_frequency());
}

static bool production_emit(
    void* context, FlockProbeObservationType type, const uint8_t* data, uint16_t data_len) {
    return probe_runtime_emit_observation(
        context, type, FLOCK_PROBE_OBSERVATION_FLAG_OPERATION_TAGGED, data, data_len);
}

bool tire_schedule_execute(FlockBridgeApp* app, const FlockLfProbeV2Payload* payload) {
    static const TireScheduleHooks hooks = {
        .radio_acquire = production_acquire,
        .radio_release = production_release,
        .receiver_alloc = production_receiver_alloc,
        .receiver_free = production_receiver_free,
        .receiver_start = production_receiver_start,
        .receiver_stop = production_receiver_stop,
        .decoder_coverage = production_decoder_coverage,
        .lf_start = production_lf_start,
        .lf_stop = production_lf_stop,
        .stop_reason = production_stop_reason,
        .delay_ms = production_delay,
        .now_ms = production_now_ms,
        .emit_observation = production_emit,
    };
    return tire_schedule_run_with_hooks(payload, app, &hooks);
}
#endif
