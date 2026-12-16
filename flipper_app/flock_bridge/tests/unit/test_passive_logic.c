/**
 * Host test of the passive listeners' pure logic:
 *   - Opticom strobe-rate detector     (scanners/ir/ir_strobe_detect.c)
 *   - inductive-loop arithmetic        (handlers/passive/loop_measure.c)
 *   - nRF24 ESB frame recovery         (esp32_firmware/flock_nrf24_esb.h)
 *   - probe / listener hardware arbiter (handlers/hw_arbiter.c)
 *
 * Built and run by tests/unit/test_passive_logic.py, or by hand from
 * flipper_app/flock_bridge:
 *   cc -std=c11 -Wall -Wextra -Werror -I. -I../esp32_firmware \
 *      tests/unit/test_passive_logic.c scanners/ir/ir_strobe_detect.c \
 *      handlers/passive/loop_measure.c -o /tmp/test_passive_logic && /tmp/test_passive_logic
 *
 * These tests check the logic against signals built here from the published
 * figures. They say nothing about what the hardware delivers.
 */

#include "scanners/ir/ir_strobe_detect.h"
#include "handlers/passive/loop_measure.h"
#include "handlers/hw_arbiter.h"
#include "flock_nrf24_esb.h"

#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static int failures = 0;
static int checks = 0;

#define CHECK(cond)                                                      \
    do {                                                                 \
        checks++;                                                        \
        if(!(cond)) {                                                    \
            failures++;                                                  \
            printf("FAIL %s:%d: %s\n", __FILE__, __LINE__, #cond);       \
        }                                                                \
    } while(0)

// Deterministic pseudo-random numbers (xorshift32)
static uint32_t rng_state = 0x12345678u;
static uint32_t rng(void) {
    rng_state ^= rng_state << 13;
    rng_state ^= rng_state >> 17;
    rng_state ^= rng_state << 5;
    return rng_state;
}

// ============================================================================
// Strobe detector
// ============================================================================

typedef struct {
    IrStrobeDetector d;
    bool any_hit;
    IrStrobeHit last;
    int hits;
    int first_hit_flash; // index of the flash being fed when the first hit came
    int flashes_fed;
} StrobeRig;

static void rig_init(StrobeRig* r) {
    memset(r, 0, sizeof(*r));
    ir_strobe_reset(&r->d);
    r->first_hit_flash = -1;
}

static void rig_note(StrobeRig* r, bool hit, const IrStrobeHit* h) {
    if(!hit) return;
    if(!r->any_hit) r->first_hit_flash = r->flashes_fed;
    r->any_hit = true;
    r->last = *h;
    r->hits++;
}

// One flash: `gap_us` of silence, then a mark of `mark_us` (as the receiver
// reports them: the space first, then the mark).
static void rig_flash(StrobeRig* r, uint32_t gap_us, uint32_t mark_us) {
    IrStrobeHit h;
    r->flashes_fed++;
    rig_note(r, ir_strobe_feed(&r->d, false, gap_us, &h), &h);
    rig_note(r, ir_strobe_feed(&r->d, true, mark_us, &h), &h);
}

static void rig_flush(StrobeRig* r) {
    IrStrobeHit h;
    rig_note(r, ir_strobe_flush(&r->d, &h), &h);
}

// `count` flashes, `period_us` from onset to onset, +/- jitter_us
static void rig_train(StrobeRig* r, int count, uint32_t period_us, uint32_t mark_us, uint32_t jitter_us) {
    for(int i = 0; i < count; i++) {
        int32_t j = jitter_us ? (int32_t)(rng() % (2 * jitter_us + 1)) - (int32_t)jitter_us : 0;
        rig_flash(r, (uint32_t)((int32_t)(period_us - mark_us) + j), mark_us);
    }
}

static void test_strobe_rates(void) {
    StrobeRig r;

    // 14.035 Hz (TOMAR F14): period 71250 us
    rig_init(&r);
    rig_train(&r, 30, 71250, 300, 0);
    rig_flush(&r);
    CHECK(r.any_hit);
    CHECK(r.last.strobe_class == IrStrobeClassHigh);
    CHECK(r.last.rate_hz_x10 == 140);
    CHECK(ir_strobe_classify_rate(r.last.rate_hz_x10) == IrStrobeClassHigh);
    CHECK(r.last.pulse_count == 30);

    // 10.000 Hz (TOMAR F10)
    rig_init(&r);
    rig_train(&r, 30, 100000, 300, 0);
    rig_flush(&r);
    CHECK(r.any_hit);
    CHECK(r.last.strobe_class == IrStrobeClassLow);
    CHECK(r.last.rate_hz_x10 == 100);
    CHECK(r.last.pulse_count == 30);

    // 9.65 Hz (TOMAR SSLC-1014 low-priority range 9.6-9.7 Hz)
    rig_init(&r);
    rig_train(&r, 20, 103627, 300, 0);
    rig_flush(&r);
    CHECK(r.any_hit);
    CHECK(r.last.strobe_class == IrStrobeClassLow);
    CHECK(r.last.rate_hz_x10 == 96 || r.last.rate_hz_x10 == 97);

    // With +/-1 ms of edge jitter on every flash
    rig_init(&r);
    rig_train(&r, 40, 71250, 300, 1000);
    rig_flush(&r);
    CHECK(r.any_hit);
    CHECK(r.last.strobe_class == IrStrobeClassHigh);
    CHECK(r.last.rate_hz_x10 >= 138 && r.last.rate_hz_x10 <= 142);

    rig_init(&r);
    rig_train(&r, 40, 100000, 300, 1000);
    rig_flush(&r);
    CHECK(r.any_hit);
    CHECK(r.last.strobe_class == IrStrobeClassLow);
    CHECK(r.last.rate_hz_x10 >= 98 && r.last.rate_hz_x10 <= 102);
}

static void test_strobe_minimum_train(void) {
    StrobeRig r;

    // 7 flashes are not enough...
    rig_init(&r);
    rig_train(&r, IR_STROBE_MIN_PULSES - 1, 71250, 300, 0);
    rig_flush(&r);
    CHECK(!r.any_hit);

    // ...8 are. A flash is only complete once the next one starts (or the
    // receiver reports silence), so the 8th is confirmed by the flush.
    rig_init(&r);
    rig_train(&r, IR_STROBE_MIN_PULSES, 71250, 300, 0);
    CHECK(!r.any_hit);
    rig_flush(&r);
    CHECK(r.any_hit);
    CHECK(r.last.pulse_count == IR_STROBE_MIN_PULSES);

    // A train with a missed flash in it needs 12 flashes: 7 + gap + 4 is
    // nothing, one more makes a train
    rig_init(&r);
    rig_train(&r, 7, 71250, 300, 0);
    rig_flash(&r, 2 * 71250 - 300, 300);
    rig_train(&r, 3, 71250, 300, 0);
    rig_flush(&r);
    CHECK(!r.any_hit);
    rig_train(&r, 1, 71250, 300, 0);
    rig_flush(&r);
    CHECK(r.any_hit);
    CHECK(r.last.rate_hz_x10 == 140);

    // In a running train the hit comes when the 9th flash begins
    rig_init(&r);
    rig_train(&r, 12, 100000, 300, 0);
    CHECK(r.first_hit_flash == IR_STROBE_MIN_PULSES + 1);
}

static void test_strobe_rejects_other_rates(void) {
    // Rates of the same emitter family that are NOT the two priority rates
    // (GTT 792: probe 11 Hz, base 12 Hz), a held NEC remote (108 ms repeat),
    // and assorted others
    static const uint32_t periods_us[] = {
        90909, // 11 Hz
        83333, // 12 Hz
        108000, // 9.26 Hz
        110000, // 9.09 Hz
        76923, // 13 Hz
        66667, // 15 Hz
        50000, // 20 Hz
        45000, // 22 Hz (Sony SIRC frame repeat)
        125000, // 8 Hz
        33333, // 30 Hz (every 3rd flash is a 10 Hz train)
        35625, // 28.07 Hz (every 2nd flash is a 14.035 Hz train)
        25000, // 40 Hz
        23750, // 42.1 Hz
    };
    for(size_t i = 0; i < sizeof(periods_us) / sizeof(periods_us[0]); i++) {
        StrobeRig r;
        rig_init(&r);
        rig_train(&r, 60, periods_us[i], 300, 0);
        rig_flush(&r);
        if(r.any_hit) printf("  period %u us classified as %u\n", (unsigned)periods_us[i], r.last.strobe_class);
        CHECK(!r.any_hit);
    }

    // Window edges: 9.4 Hz and 10.6 Hz out, 13.4 and 14.6 Hz out
    static const uint32_t outside_us[] = {106383, 94340, 74627, 68493};
    for(size_t i = 0; i < 4; i++) {
        StrobeRig r;
        rig_init(&r);
        rig_train(&r, 40, outside_us[i], 300, 0);
        rig_flush(&r);
        CHECK(!r.any_hit);
    }
    // ...and 9.6 / 10.4 / 13.6 / 14.4 Hz in
    static const uint32_t inside_us[] = {104167, 96154, 73529, 69444};
    for(size_t i = 0; i < 4; i++) {
        StrobeRig r;
        rig_init(&r);
        rig_train(&r, 40, inside_us[i], 300, 0);
        rig_flush(&r);
        CHECK(r.any_hit);
    }
}

static void test_strobe_rejects_remote_frames(void) {
    // A remote-control frame every 100 ms: 60 ms of 560 us marks and spaces.
    // Right rate, but each "flash" is far too long.
    StrobeRig r;
    rig_init(&r);
    IrStrobeHit h;
    for(int frame = 0; frame < 40; frame++) {
        rig_note(&r, ir_strobe_feed(&r.d, false, 40000, &h), &h);
        for(int i = 0; i < 53; i++) {
            rig_note(&r, ir_strobe_feed(&r.d, true, 560, &h), &h);
            rig_note(&r, ir_strobe_feed(&r.d, false, 560, &h), &h);
        }
        rig_note(&r, ir_strobe_feed(&r.d, true, 560, &h), &h);
    }
    rig_flush(&r);
    CHECK(!r.any_hit);
}

static void test_strobe_noise(void) {
    // Random short flashes, 20-200 ms apart, for a long time
    StrobeRig r;
    rig_init(&r);
    // The two draws are sequenced explicitly: as function arguments their order
    // is unspecified, and gcc and clang then test different sequences.
    for(int i = 0; i < 200000; i++) {
        uint32_t width_us = 100 + rng() % 400;
        uint32_t gap_us = 20000 + rng() % 180000;
        rig_flash(&r, gap_us, width_us);
    }
    rig_flush(&r);
    if(r.hits) printf("  random flashes: %d hits\n", r.hits);
    // About 6 hours of flashes at a random 5-50 Hz. Eight evenly spaced flashes
    // do occur by chance, so the false-train rate is low but not zero (2 in this
    // sequence); the bound catches a detector that became loose.
    CHECK(r.hits <= 4);
}

static void test_strobe_missed_and_extra_pulses(void) {
    StrobeRig r;

    // Every 5th flash missing: still a 14 Hz train, rate still right
    rig_init(&r);
    uint32_t gap = 0;
    for(int i = 0; i < 40; i++) {
        gap += 71250;
        if(i % 5 == 4) continue; // dropped by the receiver
        rig_flash(&r, gap - 300, 300);
        gap = 0;
    }
    rig_flush(&r);
    CHECK(r.any_hit);
    CHECK(r.last.strobe_class == IrStrobeClassHigh);
    CHECK(r.last.rate_hz_x10 == 140);

    // An interleaved pulse 30 ms after every base flash (coded emitter)
    rig_init(&r);
    for(int i = 0; i < 30; i++) {
        rig_flash(&r, 100000 - 30000 - 300 - 300, 300);
        rig_flash(&r, 30000 - 300, 300);
    }
    rig_flush(&r);
    CHECK(r.any_hit);
    CHECK(r.last.strobe_class == IrStrobeClassLow);
    CHECK(r.last.rate_hz_x10 == 100);

    // Two marks 2 ms apart are one flash (ringing), not two
    rig_init(&r);
    for(int i = 0; i < 20; i++) {
        rig_flash(&r, 71250 - 2000 - 200, 200);
        IrStrobeHit h;
        rig_note(&r, ir_strobe_feed(&r.d, false, 1800, &h), &h);
        rig_note(&r, ir_strobe_feed(&r.d, true, 200, &h), &h);
    }
    rig_flush(&r);
    CHECK(r.any_hit);
    CHECK(r.last.rate_hz_x10 == 140);
    CHECK(r.last.pulse_count == 20);
}

static void test_strobe_train_restart(void) {
    // A train, a 2 s pause, a second train: the flash count starts over
    StrobeRig r;
    rig_init(&r);
    rig_train(&r, 20, 71250, 300, 0);
    rig_flush(&r);
    CHECK(r.last.pulse_count == 20);
    rig_flash(&r, 2000000, 300);
    rig_train(&r, 11, 71250, 300, 0);
    rig_flush(&r);
    CHECK(r.last.pulse_count == 12);
    CHECK(r.last.strobe_class == IrStrobeClassHigh);

    // A switch from 14 Hz to 10 Hz is a new train of the other class
    rig_init(&r);
    rig_train(&r, 20, 71250, 300, 0);
    rig_train(&r, 20, 100000, 300, 0);
    rig_flush(&r);
    CHECK(r.last.strobe_class == IrStrobeClassLow);
    CHECK(r.last.rate_hz_x10 == 100);

    // The time base wraps (2^32 us = 71.6 min) without breaking a train
    rig_init(&r);
    r.d.now_us = 0xFFFFFFFFu - 500000u;
    rig_train(&r, 30, 100000, 300, 0);
    rig_flush(&r);
    CHECK(r.any_hit);
    CHECK(r.last.rate_hz_x10 == 100);
    CHECK(r.last.pulse_count == 30);
}

// ============================================================================
// Loop arithmetic
// ============================================================================

static void test_loop_basics(void) {
    CHECK(loop_subwindow_count(100) == 4);
    CHECK(loop_subwindow_count(400) == 4);
    CHECK(loop_subwindow_count(500) == 5);
    CHECK(loop_subwindow_count(501) == 6);
    CHECK(loop_subwindow_count(2000) == 20);
    CHECK(loop_subwindow_count(65535) == 20);
    for(uint32_t w = 100; w <= 2000; w++) {
        uint8_t n = loop_subwindow_count((uint16_t)w);
        CHECK(w / n <= LOOP_SUBWINDOW_MAX_MS && w / n >= 25);
    }

    CHECK(loop_counter_delta(100, 150) == 50);
    CHECK(loop_counter_delta(65530, 4) == 10); // wrapped
    CHECK(loop_counter_delta(7, 7) == 0);

    CHECK(loop_frequency_hz(50000, 500000) == 100000);
    CHECK(loop_frequency_hz(1, 0) == 0);
    CHECK(loop_frequency_hz(75000, 500000) == 150000);
    CHECK(loop_frequency_hz(10000, 500000) == 20000);
    CHECK(loop_frequency_hz(3, 2000000) == 2); // 1.5 rounds up
}

// Sub-windows of a steady tone, the way the firmware sees it: the counter is
// read at slightly irregular times and holds the whole edges up to then.
static uint8_t make_tone(LoopSubWindow* sub, uint32_t freq_hz, uint16_t window_ms, uint32_t jitter_us) {
    uint8_t n = loop_subwindow_count(window_ms);
    uint64_t t = 0;
    uint64_t edges_before = 0;
    for(uint8_t i = 0; i < n; i++) {
        uint32_t dur = (uint32_t)(window_ms / n) * 1000u;
        if(jitter_us) dur += rng() % (jitter_us + 1);
        t += dur;
        uint64_t edges_now = (t * freq_hz) / 1000000ULL;
        sub[i].edges = (uint32_t)(edges_now - edges_before);
        sub[i].duration_us = dur;
        edges_before = edges_now;
    }
    return n;
}

static void test_loop_steady(void) {
    static const uint32_t freqs[] = {20000, 20001, 33333, 50000, 87654, 100000, 149999, 150000};
    static const uint16_t windows[] = {100, 250, 500, 1000, 2000};
    LoopSubWindow sub[LOOP_SUBWINDOWS_MAX];
    LoopResult res;

    for(size_t f = 0; f < sizeof(freqs) / sizeof(freqs[0]); f++) {
        for(size_t w = 0; w < sizeof(windows) / sizeof(windows[0]); w++) {
            for(int rep = 0; rep < 50; rep++) {
                uint8_t n = make_tone(sub, freqs[f], windows[w], 1500);
                loop_compute(sub, n, &res);
                // +/-1 edge over the window, as documented in passive_gpio.c
                uint32_t tol_hz = 1000u / windows[w] + 1;
                uint32_t diff = res.frequency_hz > freqs[f] ? res.frequency_hz - freqs[f] :
                                                              freqs[f] - res.frequency_hz;
                if(diff > tol_hz)
                    printf("  %u Hz / %u ms -> %u Hz\n", (unsigned)freqs[f], windows[w], (unsigned)res.frequency_hz);
                CHECK(diff <= tol_hz);
                // The band edges themselves may round to either side
                if(freqs[f] > LOOP_FREQ_MIN_HZ + 20 && freqs[f] < LOOP_FREQ_MAX_HZ - 20) {
                    CHECK(res.stable);
                }
                // Sub-windows are whole milliseconds: up to n - 1 ms short
                CHECK(res.window_ms + n > windows[w] && res.window_ms <= windows[w] + 32);
            }
        }
    }
}

static void test_loop_unstable(void) {
    LoopSubWindow sub[LOOP_SUBWINDOWS_MAX];
    LoopResult res;

    // Nothing connected: no edges
    uint8_t n = make_tone(sub, 0, 500, 0);
    loop_compute(sub, n, &res);
    CHECK(res.frequency_hz == 0 && res.edge_count == 0 && !res.stable);

    // Out of band, however steady: reported, never stable
    n = make_tone(sub, 1000, 500, 0);
    loop_compute(sub, n, &res);
    CHECK(res.frequency_hz == 1000 && !res.stable);
    n = make_tone(sub, 60, 500, 0);
    loop_compute(sub, n, &res);
    CHECK(!res.stable);
    n = make_tone(sub, 200000, 500, 0);
    loop_compute(sub, n, &res);
    CHECK(res.frequency_hz == 200000 && !res.stable);

    // Frequency steps by 2 % in the middle of the window (a vehicle arrives)
    n = loop_subwindow_count(500);
    for(uint8_t i = 0; i < n; i++) {
        sub[i].duration_us = 100000;
        sub[i].edges = (i < n / 2) ? 5000 : 5100;
    }
    loop_compute(sub, n, &res);
    CHECK(res.frequency_hz > 50000 && res.frequency_hz < 51000);
    CHECK(!res.stable);

    // A 0.1 % wobble is inside the tolerance
    for(uint8_t i = 0; i < n; i++) {
        sub[i].duration_us = 100000;
        sub[i].edges = (i % 2) ? 5000 : 5005;
    }
    loop_compute(sub, n, &res);
    CHECK(res.stable);

    // Signal present in only one sub-window (a burst)
    for(uint8_t i = 0; i < n; i++) {
        sub[i].duration_us = 100000;
        sub[i].edges = (i == 2) ? 25000 : 0;
    }
    loop_compute(sub, n, &res);
    CHECK(res.frequency_hz == 50000);
    CHECK(!res.stable);

    // Random counts
    for(int rep = 0; rep < 1000; rep++) {
        for(uint8_t i = 0; i < n; i++) {
            sub[i].duration_us = 100000;
            sub[i].edges = 2000 + rng() % 13000;
        }
        loop_compute(sub, n, &res);
        CHECK(!res.stable);
    }

    // Degenerate input
    loop_compute(sub, 0, &res);
    CHECK(res.frequency_hz == 0 && !res.stable);
    loop_compute(NULL, 4, &res);
    CHECK(res.frequency_hz == 0 && !res.stable);
    sub[0].edges = 5000;
    sub[0].duration_us = 100000;
    loop_compute(sub, 1, &res);
    CHECK(res.frequency_hz == 50000 && !res.stable); // one estimate cannot be "stable"
    for(uint8_t i = 0; i < n; i++) {
        sub[i].duration_us = 0;
        sub[i].edges = 5;
    }
    loop_compute(sub, n, &res);
    CHECK(res.frequency_hz == 0 && !res.stable);
}

// ============================================================================
// ESB frame recovery
// ============================================================================
// The frames are built here bit by bit from the packet format (nRF24L01+
// Product Specification v1.0, section 7.3), with a CRC routine written
// separately from the one under test.

typedef struct {
    uint8_t bits[FLOCK_ESB_CAPTURE_LEN * 8 + 64];
    int count;
} BitStream;

static void bs_put(BitStream* bs, uint32_t value, int nbits) {
    for(int i = nbits - 1; i >= 0; i--) bs->bits[bs->count++] = (value >> i) & 1;
}

// Bitwise CRC-16, polynomial 0x1021, initial 0xFFFF, over `count` bits
static uint16_t ref_crc16(const uint8_t* bits, int count) {
    uint16_t crc = 0xFFFF;
    for(int i = 0; i < count; i++) {
        int top = ((crc >> 15) & 1) ^ bits[i];
        crc = (uint16_t)(crc << 1);
        if(top) crc ^= 0x1021;
    }
    return crc;
}

// Capture as the chip delivers it: the frame (address onwards), minus its
// first `drop_bits` bits, then noise up to 32 bytes
static void build_capture(
    uint8_t* capture,
    int drop_bits,
    const uint8_t* address,
    const uint8_t* payload,
    uint8_t len,
    uint8_t pid,
    uint8_t no_ack,
    int corrupt_bit) {
    BitStream bs;
    bs.count = 0;

    int frame_start = bs.count;
    for(int i = 0; i < 5; i++) bs_put(&bs, address[i], 8);
    bs_put(&bs, len, 6);
    bs_put(&bs, pid, 2);
    bs_put(&bs, no_ack, 1);
    for(int i = 0; i < len; i++) bs_put(&bs, payload[i], 8);
    uint16_t crc = ref_crc16(&bs.bits[frame_start], bs.count - frame_start);
    bs_put(&bs, crc, 16);
    int frame_end = bs.count;

    if(corrupt_bit >= 0) bs.bits[frame_start + corrupt_bit % (frame_end - frame_start)] ^= 1;

    while(bs.count < FLOCK_ESB_CAPTURE_LEN * 8 + drop_bits) bs.bits[bs.count++] = (uint8_t)(rng() & 1);

    memset(capture, 0, FLOCK_ESB_CAPTURE_LEN);
    for(int i = 0; i < FLOCK_ESB_CAPTURE_LEN * 8; i++) {
        if(bs.bits[i + drop_bits]) capture[i / 8] |= (uint8_t)(0x80 >> (i % 8));
    }
}

static void test_esb_frames(void) {
    // First address bit 1: preamble 0xAA, capture starts at the address.
    // First address bit 0: preamble 0x55, capture starts one bit into it.
    static const uint8_t addresses[2][5] = {
        {0xE4, 0x12, 0xA9, 0x5C, 0x07},
        {0x64, 0x12, 0xA9, 0x5C, 0x07},
    };
    const uint8_t* address = addresses[0];
    uint8_t capture[FLOCK_ESB_CAPTURE_LEN];
    uint8_t payload[FLOCK_ESB_MAX_PAYLOAD];
    FlockEsbFrame frame;

    for(int drop = 0; drop <= 1; drop++) {
        address = addresses[drop];
        for(uint8_t len = 0; len <= FLOCK_ESB_MAX_PAYLOAD; len++) {
            for(int rep = 0; rep < 20; rep++) {
                for(int i = 0; i < len; i++) payload[i] = (uint8_t)rng();
                uint8_t pid = (uint8_t)(rng() & 3);
                uint8_t no_ack = (uint8_t)(rng() & 1);
                build_capture(capture, drop, address, payload, len, pid, no_ack, -1);

                memset(&frame, 0xEE, sizeof(frame));
                bool found = flock_esb_find_frame(capture, &frame);
                CHECK(found);
                if(!found) continue;
                CHECK(memcmp(frame.address, address, 5) == 0);
                CHECK(frame.payload_len == len);
                CHECK(frame.pid == pid);
                CHECK(frame.no_ack == no_ack);
                CHECK(memcmp(frame.payload, payload, len) == 0);
            }
        }
    }

    // An address starting with 0 whose first bit was NOT swallowed (the chip
    // matched on noise instead of on its preamble) is found as it is, too
    payload[0] = 0x42;
    build_capture(capture, 0, addresses[1], payload, 1, 0, 0, -1);
    CHECK(flock_esb_find_frame(capture, &frame));
    CHECK(memcmp(frame.address, addresses[1], 5) == 0);

    // One flipped bit anywhere in the frame: rejected
    address = addresses[0];
    int accepted = 0;
    for(int rep = 0; rep < 5000; rep++) {
        uint8_t len = (uint8_t)(rng() % (FLOCK_ESB_MAX_PAYLOAD + 1));
        for(int i = 0; i < len; i++) payload[i] = (uint8_t)rng();
        build_capture(capture, 0, address, payload, len, 1, 0, (int)(rng() % 4096));
        if(flock_esb_find_frame(capture, &frame)) accepted++;
    }
    // A flip in the length field can make another (wrong) frame pass by
    // chance, at the CRC's 1-in-65536 rate
    if(accepted) printf("  corrupted frames accepted: %d of 5000\n", accepted);
    CHECK(accepted <= 2);

    // Noise: expected acceptance about 2 tries x 24/64 x 2^-16 = 1.1e-5 per
    // capture. This is why the firmware wants two frames per address.
    accepted = 0;
    const int noise_runs = 400000;
    for(int rep = 0; rep < noise_runs; rep++) {
        for(int i = 0; i < FLOCK_ESB_CAPTURE_LEN; i++) capture[i] = (uint8_t)rng();
        if(flock_esb_find_frame(capture, &frame)) accepted++;
    }
    printf("  noise captures accepted: %d of %d\n", accepted, noise_runs);
    CHECK(accepted < 25);

    // Constant captures (what an idle or saturated receiver delivers)
    static const uint8_t fill[] = {0x00, 0xFF, 0xAA, 0x55};
    for(size_t i = 0; i < sizeof(fill); i++) {
        memset(capture, fill[i], sizeof(capture));
        CHECK(!flock_esb_find_frame(capture, &frame));
    }

    // A valid frame from a noise-pattern address is not a device
    static const uint8_t noise_addr[5] = {0xAA, 0xAA, 0xAA, 0xAA, 0xAA};
    payload[0] = 1;
    build_capture(capture, 0, noise_addr, payload, 1, 0, 0, -1);
    CHECK(!flock_esb_find_frame(capture, &frame));
}

static void test_esb_fingerprint(void) {
    uint8_t p[FLOCK_ESB_MAX_PAYLOAD];
    uint8_t type, flags;

    // Logitech mouse movement: 10 bytes, 00 C2
    memset(p, 0, sizeof(p));
    p[1] = 0xC2;
    flock_esb_fingerprint(p, 10, &type, &flags);
    CHECK(type == FLOCK_ESB_DEVICE_LOGITECH && flags == 0);

    // Logitech keepalive: 5 bytes, 00 40; 10 bytes 00 4F; encrypted keys 22 bytes 00 D3
    p[1] = 0x40;
    flock_esb_fingerprint(p, 5, &type, &flags);
    CHECK(type == FLOCK_ESB_DEVICE_LOGITECH && flags == 0);
    p[1] = 0x4F;
    flock_esb_fingerprint(p, 10, &type, &flags);
    CHECK(type == FLOCK_ESB_DEVICE_LOGITECH && flags == 0);
    p[1] = 0xD3;
    flock_esb_fingerprint(p, 22, &type, &flags);
    CHECK(type == FLOCK_ESB_DEVICE_LOGITECH && flags == 0);

    // Logitech unencrypted keystroke: 00 C1 00 <key> ... checksum
    memset(p, 0, sizeof(p));
    p[1] = 0xC1;
    p[3] = 0x04;
    p[9] = (uint8_t)(0x100 - (0xC1 + 0x04));
    flock_esb_fingerprint(p, 10, &type, &flags);
    CHECK(type == FLOCK_ESB_DEVICE_LOGITECH && flags == FLOCK_ESB_FLAG_UNENCRYPTED_KEYS);
    // ...with a wrong checksum it is nothing
    p[9] ^= 0x01;
    flock_esb_fingerprint(p, 10, &type, &flags);
    CHECK(type == FLOCK_ESB_DEVICE_UNKNOWN && flags == 0);

    // Microsoft: 19 bytes, 08 .. [6]=40, or 0A
    memset(p, 0, sizeof(p));
    p[0] = 0x08;
    p[6] = 0x40;
    flock_esb_fingerprint(p, 19, &type, &flags);
    CHECK(type == FLOCK_ESB_DEVICE_MICROSOFT && flags == 0);
    memset(p, 0, sizeof(p));
    p[0] = 0x0A;
    flock_esb_fingerprint(p, 19, &type, &flags);
    CHECK(type == FLOCK_ESB_DEVICE_MICROSOFT && flags == 0);

    // Anything else: unknown, no flags
    memset(p, 0, sizeof(p));
    flock_esb_fingerprint(p, 0, &type, &flags);
    CHECK(type == FLOCK_ESB_DEVICE_UNKNOWN && flags == 0);
    p[0] = 0x08;
    flock_esb_fingerprint(p, 19, &type, &flags); // [6] != 0x40
    CHECK(type == FLOCK_ESB_DEVICE_UNKNOWN && flags == 0);
    p[0] = 0x00;
    p[1] = 0xC2;
    flock_esb_fingerprint(p, 11, &type, &flags); // wrong length
    CHECK(type == FLOCK_ESB_DEVICE_UNKNOWN && flags == 0);
    for(int rep = 0; rep < 2000; rep++) {
        for(size_t i = 0; i < sizeof(p); i++) p[i] = (uint8_t)rng();
        p[0] |= 0x10; // neither 0x00, 0x08 nor 0x0A
        flock_esb_fingerprint(p, (uint8_t)(rng() % (FLOCK_ESB_MAX_PAYLOAD + 1)), &type, &flags);
        CHECK(type == FLOCK_ESB_DEVICE_UNKNOWN && flags == 0);
    }
}

// ============================================================================
// Hardware arbiter: a probe and the listener of the same resource exclude
// each other, in whichever order they arrive
// ============================================================================

static void test_arbiter(void) {
    FlockHwArbiter a;
    for(int r = 0; r < FlockHwCount; r++) {
        FlockHwResource res = (FlockHwResource)r;
        FlockHwResource other = (FlockHwResource)((r + 1) % FlockHwCount);
        flock_hw_arbiter_init(&a);

        // Listener on -> its probe is refused, another resource's probe is not
        CHECK(flock_hw_arbiter_listener_begin(&a, res) == FlockHwGranted);
        // ...and while the config is still being handled, too
        CHECK(flock_hw_arbiter_probe_begin(&a, res) == FlockHwRefusedChanging);
        flock_hw_arbiter_listener_end(&a, res, 1);
        CHECK(flock_hw_arbiter_probe_begin(&a, res) == FlockHwRefusedListenerOn);
        CHECK(!a.probe_running);
        CHECK(flock_hw_arbiter_probe_begin(&a, other) == FlockHwGranted);
        // That probe does not block this listener's stop, but blocks its own listener
        CHECK(flock_hw_arbiter_listener_begin(&a, other) == FlockHwRefusedProbeRunning);
        CHECK(!a.listener_changing[other]);
        CHECK(flock_hw_arbiter_listener_begin(&a, res) == FlockHwGranted);
        flock_hw_arbiter_listener_end(&a, res, 0);
        flock_hw_arbiter_probe_end(&a);

        // Listener stopped -> the probe runs; while it runs the listener is refused
        CHECK(flock_hw_arbiter_probe_begin(&a, res) == FlockHwGranted);
        CHECK(flock_hw_arbiter_listener_begin(&a, res) == FlockHwRefusedProbeRunning);
        CHECK(!a.listener_on[res] && !a.listener_changing[res]);
        flock_hw_arbiter_probe_end(&a);
        CHECK(flock_hw_arbiter_listener_begin(&a, res) == FlockHwGranted);

        // A failed config (state < 0) leaves the listener as it was: off...
        flock_hw_arbiter_listener_end(&a, res, -1);
        CHECK(flock_hw_arbiter_probe_begin(&a, res) == FlockHwGranted);
        flock_hw_arbiter_probe_end(&a);
        // ...or on
        CHECK(flock_hw_arbiter_listener_begin(&a, res) == FlockHwGranted);
        flock_hw_arbiter_listener_end(&a, res, 1);
        CHECK(flock_hw_arbiter_listener_begin(&a, res) == FlockHwGranted);
        flock_hw_arbiter_listener_end(&a, res, -1);
        CHECK(flock_hw_arbiter_probe_begin(&a, res) == FlockHwRefusedListenerOn);
    }

    // A probe that shares nothing (LF, MagSpoof, ...) is never refused by a
    // listener and refuses none, but stop-all waits for it
    flock_hw_arbiter_init(&a);
    for(int r = 0; r < FlockHwCount; r++) {
        CHECK(flock_hw_arbiter_listener_begin(&a, (FlockHwResource)r) == FlockHwGranted);
        flock_hw_arbiter_listener_end(&a, (FlockHwResource)r, 1);
    }
    CHECK(flock_hw_arbiter_probe_begin(&a, FlockHwNone) == FlockHwGranted);
    for(int r = 0; r < FlockHwCount; r++) {
        CHECK(flock_hw_arbiter_listener_begin(&a, (FlockHwResource)r) == FlockHwGranted);
        flock_hw_arbiter_listener_end(&a, (FlockHwResource)r, 1);
    }
    CHECK(flock_hw_arbiter_stop_all_begin(&a) == FlockHwRefusedProbeRunning);
    for(int r = 0; r < FlockHwCount; r++) CHECK(a.listener_on[r] && !a.listener_changing[r]);
    flock_hw_arbiter_probe_end(&a);

    // Stop-all: no probe may start while it is in progress; afterwards all are off
    CHECK(flock_hw_arbiter_stop_all_begin(&a) == FlockHwGranted);
    for(int r = 0; r < FlockHwCount; r++) {
        CHECK(flock_hw_arbiter_probe_begin(&a, (FlockHwResource)r) == FlockHwRefusedChanging);
    }
    flock_hw_arbiter_stop_all_end(&a);
    for(int r = 0; r < FlockHwCount; r++) {
        CHECK(flock_hw_arbiter_probe_begin(&a, (FlockHwResource)r) == FlockHwGranted);
        flock_hw_arbiter_probe_end(&a);
    }

    // A listener without a shared resource (NFC-V) is never refused
    CHECK(flock_hw_arbiter_probe_begin(&a, FlockHwSubGhz) == FlockHwGranted);
    CHECK(flock_hw_arbiter_listener_begin(&a, FlockHwNone) == FlockHwGranted);
    flock_hw_arbiter_listener_end(&a, FlockHwNone, 1);
    flock_hw_arbiter_probe_end(&a);
}

int main(void) {
    test_strobe_rates();
    test_strobe_minimum_train();
    test_strobe_rejects_other_rates();
    test_strobe_rejects_remote_frames();
    test_strobe_noise();
    test_strobe_missed_and_extra_pulses();
    test_strobe_train_restart();
    test_loop_basics();
    test_loop_steady();
    test_loop_unstable();
    test_esb_frames();
    test_esb_fingerprint();
    test_arbiter();

    printf("%d checks, %d failures\n", checks, failures);
    return failures ? 1 : 0;
}
