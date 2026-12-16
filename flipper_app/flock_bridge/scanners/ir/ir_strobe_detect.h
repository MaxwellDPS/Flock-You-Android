/**
 * Strobe-rate detector for optical traffic-signal preemption emitters
 * ("Opticom" style): recognises a train of short IR flashes repeating at
 * about 10 Hz (low priority) or about 14 Hz (high priority).
 *
 * Pure logic: no Flipper headers, no allocation, no clock. The caller feeds
 * the mark / space durations of the IR receiver in the order they occur; the
 * detector keeps its own time base by summing them. Host-tested in
 * tests/unit/test_passive_logic.c.
 *
 * Emitter rates relied on (looked up, not assumed):
 *  - GTT "Opticom 792 Emitter" data sheet (c) Global Traffic Technologies 2021:
 *    "pulses of high-intensity light in the infrared and visible wavelengths
 *    at the base flash rate of approximately 10, 12 or 14 Hz. It also
 *    interleaves programmed encoded pulses that carry the vehicle class and
 *    ID number"; "high-priority flash rate of 14 Hz", "low-priority flash
 *    rate of 10 Hz", "probe-frequency flash rate of 11 Hz".
 *    https://store.atstraffic.ca/img/product/description/Model-792-Emitter.pdf
 *  - TOMAR 1790-1014 Strobeswitch (a detector for these emitters):
 *    "F14 = 14.035 Hz +/- .25 Hz (high priority), F10 = 10.000 Hz +/- .25 Hz
 *    (low priority)".
 *    https://cdn.shopify.com/s/files/1/0826/0259/0529/files/1790-1014_sys.pdf
 *  - TOMAR SSLC-1014 Strobeswitch: "14.00 HZ to 14.10 HZ and 9.6 HZ to 9.70 HZ".
 *    https://tomar.com/wp-content/uploads/2020/05/SSLC-1014-Strobeswitch.pdf
 *
 * Acceptance windows: 9.5-10.5 Hz and 13.5-14.5 Hz, applied to every single
 * flash-to-flash interval of the train. That is +/-0.5 Hz, twice the +/-0.25 Hz
 * the detectors above allow: it takes in both published low-priority figures
 * (9.6-9.7 Hz and 10.0 Hz) and the edge jitter of a remote-control receiver
 * module answering an unmodulated flash, and it still excludes the 11 Hz
 * probe rate and the 12 Hz base rate of the same emitter family (periods
 * 90.9 ms and 83.3 ms against 95.2-105.3 ms and 69.0-74.1 ms accepted).
 *
 * Minimum train: IR_STROBE_MIN_PULSES (8) flashes whose seven intervals all
 * fall inside one window, i.e. 0.5 s (14 Hz) to 0.7 s (10 Hz) of signal, with
 * no flash missing. For unrelated flashes arriving at random about ten times
 * a second, one interval lands in a 5-10 ms wide window roughly one time in
 * ten; seven in a row is ~1e-7 per flash (the host test feeds 200,000 random
 * flashes without a hit). An emitter in view flashes for seconds, so
 * requiring 8 costs no real detection.
 *
 * What counts as a flash: a burst of marks no longer than
 * IR_STROBE_MAX_PULSE_US from first mark to last, marks closer together than
 * IR_STROBE_MERGE_GAP_US being one flash. Remote-control frames last tens of
 * milliseconds and are therefore never flashes, so a held remote button
 * (NEC repeats every 108 ms, 9.26 Hz) cannot form a train.
 *
 * One missed flash between two detected ones is bridged (an interval of two
 * periods counts as two periods): the receiver is not built for this signal
 * (see ir_scanner.c) and will drop flashes. Bridging doubles the chance that
 * a random interval fits (the host test got 12 false trains from 200,000
 * random flashes with 8 pulses and bridging), so a train that has a gap in it
 * and is not yet recognised needs IR_STROBE_MIN_PULSES_GAPPY (12) flashes.
 *
 * Extra pulses between the base flashes (the interleaved ID pulses of a coded
 * emitter, stray pulses) are skipped by the interval search. The layout of
 * the ID pulses is not taken from any source here, so nothing is decoded from
 * them. One consequence is handled explicitly: a uniform strobe at a multiple
 * of a priority rate (20, 28, 30 Hz ...) contains a train at that rate in
 * every second or third flash. When all flashes in the span are evenly spaced
 * (within IR_STROBE_EVEN_TOLERANCE_PCT) and there are more of them than the
 * train accounts for, it is a faster strobe and is not reported. An emitter
 * whose ID pulses happened to sit exactly midway in every period would be
 * rejected by the same rule.
 */

#pragma once

#include <stdbool.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

/** Flash onsets remembered. Holds >= 12 base flashes even with one interleaved pulse each. */
#define IR_STROBE_RING 24
/** Flashes (inside one rate window) needed before a train is reported. */
#define IR_STROBE_MIN_PULSES 8
/** Flashes needed to recognise a train that has missed flashes in it. */
#define IR_STROBE_MIN_PULSES_GAPPY 12
/** Marks closer than this belong to the same flash. */
#define IR_STROBE_MERGE_GAP_US 10000U
/** A flash is at most this long from its first mark to the end of its last. */
#define IR_STROBE_MAX_PULSE_US 10000U

/** Spacing tolerance (percent of the mean) for "evenly spaced", see above. */
#define IR_STROBE_EVEN_TOLERANCE_PCT 15U

/** Low priority: 9.5-10.5 Hz. */
#define IR_STROBE_LOW_PERIOD_MIN_US 95238U
#define IR_STROBE_LOW_PERIOD_MAX_US 105263U
/** High priority: 13.5-14.5 Hz. */
#define IR_STROBE_HIGH_PERIOD_MIN_US 68966U
#define IR_STROBE_HIGH_PERIOD_MAX_US 74074U

typedef enum {
    IrStrobeClassNone = 0,
    IrStrobeClassLow = 1, // ~10 Hz
    IrStrobeClassHigh = 2, // ~14 Hz
} IrStrobeClass;

typedef struct {
    uint8_t strobe_class; // IrStrobeClass
    uint16_t rate_hz_x10; // measured over the train, e.g. 140 = 14.0 Hz
    uint16_t pulse_count; // flashes of this train so far (saturates at 65535)
} IrStrobeHit;

typedef struct {
    uint32_t now_us; // running time: sum of all durations fed (wraps)

    // Flash being assembled
    bool in_pulse;
    uint32_t pulse_start_us;
    uint32_t pulse_end_us;

    // Onsets of accepted flashes, oldest first, `count` valid
    uint32_t onsets[IR_STROBE_RING];
    uint8_t count;

    // Train being reported
    uint8_t train_class;
    uint16_t train_pulses;
    uint32_t train_last_onset_us;
} IrStrobeDetector;

/** Forget everything. */
void ir_strobe_reset(IrStrobeDetector* d);

/**
 * Feed one timing.
 * @param mark         true = IR burst seen for duration_us, false = silence
 * @param duration_us  length of that state
 * @param hit          filled when true is returned
 * @return true when the flash completed by this timing extends a recognised train
 */
bool ir_strobe_feed(IrStrobeDetector* d, bool mark, uint32_t duration_us, IrStrobeHit* hit);

/**
 * The receiver reported silence (its timeout) after at least
 * IR_STROBE_MERGE_GAP_US: close the flash being assembled now instead of
 * waiting for the next mark. Does not advance time.
 * @return true when that flash extends a recognised train
 */
bool ir_strobe_flush(IrStrobeDetector* d, IrStrobeHit* hit);

/** Rate window of a train of the given mean rate (Hz x 10), or IrStrobeClassNone. */
IrStrobeClass ir_strobe_classify_rate(uint16_t rate_hz_x10);

#ifdef __cplusplus
}
#endif
