/**
 * Sub-GHz Replay Probe
 *
 * Replays captured Sub-GHz signals for security research.
 */

#include "../probes.h"
#include <furi.h>
#include <furi_hal_subghz.h>

#define TAG "ProbeSubGhz"

#define REPLAY_MAX_PULSE_US 50000
#define REPLAY_GAP_US       50000  // Gap between repeats

// Replay stream state, consumed by the async TX ISR
typedef struct {
    const uint8_t* data;
    uint16_t data_len;
    uint8_t repeats_total;
    uint8_t repeat;
    uint16_t idx;
    bool level;
    bool gap_pending;
} ReplayTxState;

// Yields big-endian uint16 durations alternating high/low, starting high.
// Zero or over-long entries are skipped (as before). ISR context.
static LevelDuration replay_tx_yield(void* context) {
    ReplayTxState* st = context;
    while (true) {
        if (st->gap_pending) {
            st->gap_pending = false;
            return level_duration_make(false, REPLAY_GAP_US);
        }
        if ((uint32_t)st->idx + 1 >= st->data_len) {
            st->repeat++;
            if (st->repeat >= st->repeats_total) {
                return level_duration_reset();
            }
            st->idx = 0;
            st->level = true;
            st->gap_pending = true;
            continue;
        }
        uint32_t duration = ((uint32_t)st->data[st->idx] << 8) | st->data[st->idx + 1];
        st->idx += 2;
        if (duration == 0 || duration >= REPLAY_MAX_PULSE_US) continue;
        bool level = st->level;
        st->level = !st->level;
        return level_duration_make(level, duration);
    }
}

void handle_subghz_replay_tx(FlockBridgeApp* app, const uint8_t* buffer, size_t length) {
    // Authorisation gate: refuse before parsing unless armed on the Flipper
    if (!flock_probe_check_armed(app)) return;

    notification_message(app->notifications, &sequence_blink_magenta_10);
    notification_message(app->notifications, &sequence_blink_magenta_10);

    FlockSubGhzReplayPayload replay_payload;
    if (!flock_protocol_parse_subghz_replay(buffer, length, &replay_payload)) {
        flock_probe_send_error(app, FLOCK_ERR_INVALID_PARAM, "Invalid SubGHz replay parameters");
        return;
    }

    FURI_LOG_I(TAG, "SubGHz Replay TX: %lu Hz, %u bytes, %u repeats",
        replay_payload.frequency, replay_payload.data_len, replay_payload.repeat_count);

    if (replay_payload.data_len == 0 || replay_payload.data_len > 256 ||
        replay_payload.repeat_count < 1 || replay_payload.repeat_count > 10) {
        flock_probe_send_error(app, FLOCK_ERR_INVALID_PARAM, "SubGHz replay params invalid");
        return;
    }

    // Validate frequency is in allowed Sub-GHz bands
    bool freq_valid = false;
    if ((replay_payload.frequency >= 300000000 && replay_payload.frequency <= 348000000) ||
        (replay_payload.frequency >= 387000000 && replay_payload.frequency <= 464000000) ||
        (replay_payload.frequency >= 779000000 && replay_payload.frequency <= 928000000)) {
        freq_valid = true;
    }
    if (!freq_valid) {
        FURI_LOG_E(TAG, "SubGHz: frequency %lu not in allowed bands", replay_payload.frequency);
        flock_probe_send_error(app, FLOCK_ERR_INVALID_PARAM, "Frequency not in allowed bands");
        return;
    }

    // Cap total airtime per command (pulses + inter-repeat gaps)
    uint64_t one_pass_us = 0;
    bool any_pulse = false;
    for (uint16_t i = 0; i + 1 < replay_payload.data_len; i += 2) {
        uint32_t d = ((uint32_t)replay_payload.data[i] << 8) | replay_payload.data[i + 1];
        if (d > 0 && d < REPLAY_MAX_PULSE_US) {
            one_pass_us += d;
            any_pulse = true;
        }
    }
    uint64_t total_us = one_pass_us * replay_payload.repeat_count +
                        (uint64_t)REPLAY_GAP_US * (replay_payload.repeat_count - 1);
    if (!any_pulse) {
        flock_probe_send_error(app, FLOCK_ERR_INVALID_PARAM, "SubGHz replay has no valid pulses");
        return;
    }
    if (total_us > (uint64_t)FLOCK_PROBE_MAX_AIRTIME_MS * 1000) {
        flock_probe_send_error(app, FLOCK_ERR_INVALID_PARAM, "SubGHz replay exceeds max airtime");
        return;
    }

    FURI_LOG_I(TAG, "SubGHz: TX at %lu Hz, %lu us total",
        replay_payload.frequency, (uint32_t)total_us);

    // The scheduler's Sub-GHz scanner shares this CC1101 - park it for the TX
    bool scanner_parked = flock_probe_subghz_radio_acquire(app);

    ReplayTxState st = {
        .data = replay_payload.data,
        .data_len = replay_payload.data_len,
        .repeats_total = replay_payload.repeat_count,
        .repeat = 0,
        .idx = 0,
        .level = true,
        .gap_pending = false,
    };
    const char* err_msg = NULL;
    uint8_t err = flock_probe_subghz_tx_async(
        app, replay_payload.frequency, replay_tx_yield, &st,
        (uint32_t)(total_us / 1000) + 1000, &err_msg);

    flock_probe_subghz_radio_release(app, scanner_parked);

    if (err != FLOCK_ERR_NONE && probe_runtime_cancel_requested(app)) err = FLOCK_ERR_NONE;
    if (err != FLOCK_ERR_NONE) {
        flock_probe_send_error(app, err, err_msg ? err_msg : "SubGHz replay failed");
        return;
    }

    FURI_LOG_I(TAG, "SubGHz Replay TX complete");
    flock_probe_send_ok(app);
}
