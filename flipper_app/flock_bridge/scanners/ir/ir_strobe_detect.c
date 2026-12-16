/**
 * Strobe-rate detector. See ir_strobe_detect.h for the method and sources.
 */

#include "ir_strobe_detect.h"
#include <string.h>

typedef struct {
    uint32_t period_min_us;
    uint32_t period_max_us;
} StrobeWindow;

static const StrobeWindow strobe_windows[] = {
    [IrStrobeClassLow] = {IR_STROBE_LOW_PERIOD_MIN_US, IR_STROBE_LOW_PERIOD_MAX_US},
    [IrStrobeClassHigh] = {IR_STROBE_HIGH_PERIOD_MIN_US, IR_STROBE_HIGH_PERIOD_MAX_US},
};

void ir_strobe_reset(IrStrobeDetector* d) {
    if(!d) return;
    memset(d, 0, sizeof(*d));
}

IrStrobeClass ir_strobe_classify_rate(uint16_t rate_hz_x10) {
    if(rate_hz_x10 >= 95 && rate_hz_x10 <= 105) return IrStrobeClassLow;
    if(rate_hz_x10 >= 135 && rate_hz_x10 <= 145) return IrStrobeClassHigh;
    return IrStrobeClassNone;
}

/**
 * Walk back from the newest flash along intervals of one period. With
 * `allow_missed` an interval of two periods (one flash not seen) is followed
 * too. Returns the number of flashes on the chain; `oldest_out` is the ring
 * index of its first flash.
 */
static uint8_t strobe_chain(
    const IrStrobeDetector* d,
    const StrobeWindow* w,
    bool allow_missed,
    uint8_t* missed_out,
    uint32_t* periods_out,
    int* oldest_out) {
    uint8_t pulses = 1;
    uint8_t missed = 0;
    uint32_t periods = 0;
    int cur = (int)d->count - 1;

    while(cur > 0) {
        int single = -1;
        int skipped = -1;
        for(int j = cur - 1; j >= 0; j--) {
            uint32_t dt = d->onsets[cur] - d->onsets[j];
            if(dt > 2 * w->period_max_us) break;
            if(dt >= w->period_min_us && dt <= w->period_max_us) {
                single = j;
                break;
            }
            if(dt >= 2 * w->period_min_us && dt <= 2 * w->period_max_us) {
                // Two periods back. Onsets are in time order, so a flash one
                // period back would have been met before this one.
                skipped = j;
                break;
            }
        }
        if(single >= 0) {
            periods += 1;
            cur = single;
        } else if(skipped >= 0 && allow_missed) {
            periods += 2;
            missed++;
            cur = skipped;
        } else {
            break;
        }
        pulses++;
    }

    *missed_out = missed;
    *periods_out = periods;
    *oldest_out = cur;
    return pulses;
}

/**
 * True when the flashes from ring index `oldest` to the newest are evenly
 * spaced. Used when there are more flashes in that span than on the chain:
 * evenly spaced extras mean a strobe at a multiple of the rate (20 Hz holds a
 * 10 Hz chain in every second flash), which is not an Opticom train.
 */
static bool strobe_evenly_spaced(const IrStrobeDetector* d, int oldest) {
    int newest = (int)d->count - 1;
    int intervals = newest - oldest;
    if(intervals < 2) return false;
    uint32_t mean = (d->onsets[newest] - d->onsets[oldest]) / (uint32_t)intervals;
    uint32_t tolerance = (mean * IR_STROBE_EVEN_TOLERANCE_PCT) / 100;
    for(int i = oldest; i < newest; i++) {
        uint32_t dt = d->onsets[i + 1] - d->onsets[i];
        uint32_t diff = dt > mean ? dt - mean : mean - dt;
        if(diff > tolerance) return false;
    }
    return true;
}

/** A flash was accepted: store it and see whether it continues a train. */
static bool strobe_commit(IrStrobeDetector* d, uint32_t onset_us, IrStrobeHit* hit) {
    // A train ends when no flash followed within two periods (plus the window)
    if(d->train_class != IrStrobeClassNone) {
        const StrobeWindow* tw = &strobe_windows[d->train_class];
        if((onset_us - d->train_last_onset_us) > 2 * tw->period_max_us) {
            d->train_class = IrStrobeClassNone;
            d->train_pulses = 0;
        }
    }

    if(d->count == IR_STROBE_RING) {
        memmove(&d->onsets[0], &d->onsets[1], sizeof(d->onsets[0]) * (IR_STROBE_RING - 1));
        d->count--;
    }
    d->onsets[d->count++] = onset_us;

    for(uint8_t cls = IrStrobeClassLow; cls <= IrStrobeClassHigh; cls++) {
        uint32_t periods = 0;
        int oldest = 0;
        // Missed flashes are bridged, but a train that is not yet recognised
        // and has gaps in it must be longer before it counts (see header).
        uint8_t missed = 0;
        uint8_t pulses = strobe_chain(d, &strobe_windows[cls], true, &missed, &periods, &oldest);
        uint8_t needed = (missed == 0 || d->train_class == cls) ?
            IR_STROBE_MIN_PULSES : IR_STROBE_MIN_PULSES_GAPPY;
        if(pulses < needed) continue;

        int newest = (int)d->count - 1;
        uint32_t span_us = d->onsets[newest] - d->onsets[oldest];
        if(span_us == 0) continue;

        // More flashes in the span than on the chain: fine when they sit
        // irregularly between the base flashes (interleaved ID pulses,
        // stray pulses), not when the whole thing is one faster strobe.
        if((newest - oldest + 1) > pulses && strobe_evenly_spaced(d, oldest)) continue;

        // periods / span, in Hz x 10, rounded
        uint32_t rate_x10 =
            (uint32_t)(((uint64_t)periods * 10000000ULL + span_us / 2) / span_us);

        if(d->train_class == cls) {
            if(d->train_pulses < UINT16_MAX) d->train_pulses++;
        } else {
            d->train_class = cls;
            d->train_pulses = pulses;
        }
        d->train_last_onset_us = onset_us;

        if(hit) {
            hit->strobe_class = cls;
            hit->rate_hz_x10 = (uint16_t)rate_x10;
            hit->pulse_count = d->train_pulses;
        }
        return true;
    }
    return false;
}

/** Close the flash being assembled. */
static bool strobe_close_pulse(IrStrobeDetector* d, IrStrobeHit* hit) {
    if(!d->in_pulse) return false;
    d->in_pulse = false;
    if((d->pulse_end_us - d->pulse_start_us) > IR_STROBE_MAX_PULSE_US) {
        // Too long for a flash (a remote-control frame, a lamp): not a pulse
        return false;
    }
    return strobe_commit(d, d->pulse_start_us, hit);
}

bool ir_strobe_feed(IrStrobeDetector* d, bool mark, uint32_t duration_us, IrStrobeHit* hit) {
    if(!d) return false;
    bool found = false;

    if(mark) {
        uint32_t mark_start = d->now_us;
        if(d->in_pulse && (mark_start - d->pulse_end_us) >= IR_STROBE_MERGE_GAP_US) {
            found = strobe_close_pulse(d, hit);
        }
        if(!d->in_pulse) {
            d->in_pulse = true;
            d->pulse_start_us = mark_start;
        }
        d->pulse_end_us = mark_start + duration_us;
    }

    d->now_us += duration_us;
    return found;
}

bool ir_strobe_flush(IrStrobeDetector* d, IrStrobeHit* hit) {
    if(!d) return false;
    return strobe_close_pulse(d, hit);
}
