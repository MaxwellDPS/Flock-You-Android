/**
 * Host test of the TPMS decoder logic in scanners/subghz/protocols/
 * tpms_codec.c (Ford and Toyota tyre pressure sensors; no Furi dependency).
 *
 * Build and run from flipper_app/flock_bridge:
 *
 *   P=scanners/subghz/protocols
 *   cc -std=c99 -Wall -Wextra -Werror -I$P -o /tmp/test_tpms_decoders \
 *      tests/unit/test_tpms_decoders.c $P/tpms_codec.c
 *   /tmp/test_tpms_decoders tests/fixtures/subghz
 *
 * (tests/unit/test_tpms_decoders.py does exactly this under pytest.)
 *
 * The tpms_*.pulses fixtures are FSK pulse lists (level, microseconds) of real
 * recordings from rtl_433_tests; every file says where it comes from and what
 * rtl_433 reads in it. The expected kPa values below are rtl_433's
 * pressure_PSI * 6.89475729 (its psi2kpa), rounded to one decimal.
 *
 * Besides the recordings as they are, each one is run through models of what
 * the Flipper would deliver. Both are derived from documentation, not measured:
 * - the pulse capture reports high pulses 16 us short and low pulses 16 us
 *   long (scanners/subghz/protocols/flock_ert_scm.c);
 * - the CC1101 puts out its data on a grid of 1/8 of the programmed bit
 *   period, 6.51 us with flock_subghz_preset_tpms (flock_subghz_presets.h).
 * Frames marked "synthetic" are made by the encoder in this file from the
 * frame description; they test paths no recording covers and prove nothing
 * about real sensors.
 */

#include "tpms_codec.h"

#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static int checks = 0;
static int failures = 0;

#define CHECK(condition, ...)                          \
    do {                                               \
        checks++;                                      \
        if(!(condition)) {                             \
            failures++;                                \
            printf("FAIL %s:%d: ", __FILE__, __LINE__); \
            printf(__VA_ARGS__);                       \
            printf("\n");                              \
        }                                              \
    } while(0)

// ---------------------------------------------------------------------------
// Fixtures and capture models
// ---------------------------------------------------------------------------

typedef struct {
    uint8_t level;
    uint32_t duration;
} Pulse;

typedef struct {
    Pulse* pulses;
    size_t count;
    size_t capacity;
} PulseList;

static const char* fixture_dir = "tests/fixtures/subghz";

static void pulses_add(PulseList* list, unsigned level, uint32_t duration) {
    if(list->count == list->capacity) {
        list->capacity = list->capacity ? list->capacity * 2 : 1024;
        list->pulses = realloc(list->pulses, list->capacity * sizeof(Pulse));
        if(!list->pulses) abort();
    }
    list->pulses[list->count].level = (uint8_t)level;
    list->pulses[list->count].duration = duration;
    list->count++;
}

static PulseList load_pulses(const char* name) {
    PulseList list = {NULL, 0, 0};
    char path[512];
    snprintf(path, sizeof(path), "%s/%s", fixture_dir, name);
    FILE* file = fopen(path, "r");
    if(!file) {
        failures++;
        printf("FAIL cannot open %s\n", path);
        return list;
    }
    char line[512];
    while(fgets(line, sizeof(line), file)) {
        unsigned level;
        unsigned long duration;
        if(line[0] == '#' || sscanf(line, "%u %lu", &level, &duration) != 2) continue;
        pulses_add(&list, level, (uint32_t)duration);
    }
    fclose(file);
    return list;
}

// The sampling period of the CC1101's asynchronous output with
// flock_subghz_preset_tpms, in hundredths of a microsecond:
// 1 / (8 * 19191.7 Baud) = 6.51 us
#define TPMS_PRESET_SAMPLE_CUS 651

/**
 * What the radio and the capture make of a pulse list.
 * @param sample_cus  0 = keep the edges; else move every edge to the next
 *                    point of a grid of this period (hundredths of a us)
 * @param phase_cus   where the grid starts
 * @param bias        us taken off every high and added to every low pulse
 * @param invert      swap the levels
 */
static PulseList
    model_pulses(const PulseList* in, uint32_t sample_cus, uint32_t phase_cus, int bias, bool invert) {
    PulseList out = {NULL, 0, 0};
    uint64_t time_cus = 0;     // True time of the end of the current pulse
    uint64_t last_edge = 0;    // Reported time of the previous edge, in us * 100
    for(size_t i = 0; i < in->count; i++) {
        time_cus += (uint64_t)in->pulses[i].duration * 100;
        uint64_t edge = time_cus;
        if(sample_cus) {
            // The output changes at the first sample after the true edge
            uint64_t steps = (edge + sample_cus - 1 + phase_cus) / sample_cus;
            edge = steps * sample_cus - phase_cus;
        }
        if(edge <= last_edge) continue; // Swallowed (cannot happen with these lengths)
        int64_t duration = (int64_t)((edge - last_edge + 50) / 100);
        last_edge = edge;
        unsigned level = in->pulses[i].level ? 1 : 0;
        if(invert) level ^= 1;
        duration += level ? -bias : bias;
        if(duration < 1) duration = 1;
        pulses_add(&out, level, (uint32_t)duration);
    }
    return out;
}

// Deterministic pseudo-random numbers (noise tests)
static uint32_t lcg_state = UINT32_C(0x1234ABCD);
static uint32_t lcg_next(void) {
    lcg_state = lcg_state * UINT32_C(1664525) + UINT32_C(1013904223);
    return lcg_state >> 8;
}

#define MAX_OUTPUTS 16
typedef struct {
    char text[MAX_OUTPUTS][120];
    int count;
} Outputs;

static const char* sensor_name(TpmsSensor sensor) {
    return sensor == TpmsSensorFord ? TPMS_FORD_NAME : TPMS_TOYOTA_NAME;
}

static void decode(const PulseList* list, TpmsSensor sensor, int decoder_bias, Outputs* outputs) {
    memset(outputs, 0, sizeof(*outputs));
    TpmsReceiver rx;
    tpms_receiver_reset(&rx);
    char text[120];
    for(size_t i = 0; i < list->count; i++) {
        if(tpms_receiver_feed(
               &rx, sensor, list->pulses[i].level != 0, list->pulses[i].duration, decoder_bias)) {
            size_t length = tpms_reading_format(sensor_name(sensor), &rx.reading, text, sizeof(text));
            CHECK(length == strlen(text), "format length");
            // The glue's buffer is 64 bytes
            CHECK(length < 64, "text is %u characters", (unsigned)length);
            if(outputs->count < MAX_OUTPUTS) {
                snprintf(outputs->text[outputs->count], sizeof(outputs->text[0]), "%s", text);
            }
            outputs->count++;
        }
    }
}

static void expect_all(
    const char* what,
    const Outputs* outputs,
    const char* expected,
    int expected_count) {
    CHECK(
        outputs->count == expected_count,
        "%s: %d frames decoded, expected %d",
        what,
        outputs->count,
        expected_count);
    for(int i = 0; i < outputs->count && i < MAX_OUTPUTS; i++) {
        CHECK(
            strcmp(outputs->text[i], expected) == 0,
            "%s: frame %d is\n---\n%s\n--- expected\n%s\n---",
            what,
            i,
            outputs->text[i],
            expected);
    }
}

// ---------------------------------------------------------------------------
// Recordings
// ---------------------------------------------------------------------------

typedef struct {
    const char* fixture;
    TpmsSensor sensor;
    int frames; // What rtl_433 decodes in the recording
    const char* text;
} Recording;

static const Recording recordings[] = {
    // gfile059.json: id 45bb320f, pressure_PSI 26.500 (182.71 kPa), code 6ad446, 3 frames
    {"tpms_ford_gfile059.pulses", TpmsSensorFord, 3, "TPMS-Ford\nId:45BB320F\nkPa:182.7\nFlags:46"},
    // gfile082.json: id 454103b0, pressure_PSI 33.750 (232.70 kPa), code 87cb46, 3 frames
    {"tpms_ford_gfile082.pulses", TpmsSensorFord, 3, "TPMS-Ford\nId:454103B0\nkPa:232.7\nFlags:46"},
    // gfile124.json: id 45d30b69, pressure_PSI 34.500 (237.87 kPa), code 8ac146, 1 frame
    {"tpms_ford_gfile124.pulses", TpmsSensorFord, 1, "TPMS-Ford\nId:45D30B69\nkPa:237.9\nFlags:46"},
    // gfile006.json: id fb0a43e7, status 128, pressure_PSI 36.750 (253.38 kPa), temperature_C 29
    {"tpms_toyota_gfile006.pulses",
     TpmsSensorToyota,
     1,
     "TPMS-Toyota\nId:FB0A43E7\nkPa:253.4\nTemp:29C\nFlags:80"},
    // 02/0d5aee3_g007: id f0d5aee3, status 128, pressure_PSI 34.250 (236.15 kPa), temperature_C 29
    {"tpms_toyota_0d5aee3_g007.pulses",
     TpmsSensorToyota,
     1,
     "TPMS-Toyota\nId:F0D5AEE3\nkPa:236.1\nTemp:29C\nFlags:80"},
    // 04/0b9f6d5-low-battery: id f0b9f6d5, status 176, pressure_PSI 0.250 (1.72 kPa), temperature_C 17
    {"tpms_toyota_0b9f6d5_low_battery.pulses",
     TpmsSensorToyota,
     1,
     "TPMS-Toyota\nId:F0B9F6D5\nkPa:1.7\nTemp:17C\nFlags:B0"},
    // 04/20AEF4A-wake: id f20aef4a, status 160, pressure_PSI 0.250, temperature_C 18, 3 frames
    {"tpms_toyota_20aef4a_wake.pulses",
     TpmsSensorToyota,
     3,
     "TPMS-Toyota\nId:F20AEF4A\nkPa:1.7\nTemp:18C\nFlags:A0"},
};
#define RECORDINGS (sizeof(recordings) / sizeof(recordings[0]))

static void test_recordings(void) {
    Outputs outputs;
    char what[160];
    for(size_t r = 0; r < RECORDINGS; r++) {
        const Recording* rec = &recordings[r];
        PulseList list = load_pulses(rec->fixture);
        CHECK(list.count > 100, "%s: %u pulses", rec->fixture, (unsigned)list.count);

        // As recorded
        decode(&list, rec->sensor, 0, &outputs);
        expect_all(rec->fixture, &outputs, rec->text, rec->frames);

        // The other sensor's decoder must not read anything in it
        decode(&list, rec->sensor == TpmsSensorFord ? TpmsSensorToyota : TpmsSensorFord, 0, &outputs);
        CHECK(outputs.count == 0, "%s: read by the wrong decoder", rec->fixture);

        // A radio that puts out the opposite level
        PulseList model = model_pulses(&list, 0, 0, 0, true);
        decode(&model, rec->sensor, 0, &outputs);
        snprintf(what, sizeof(what), "%s inverted", rec->fixture);
        expect_all(what, &outputs, rec->text, rec->frames);
        free(model.pulses);

        // The Flipper's capture skew, with the decoder correcting it
        for(int invert = 0; invert < 2; invert++) {
            model = model_pulses(&list, 0, 0, 16, invert != 0);
            decode(&model, rec->sensor, 16, &outputs);
            snprintf(what, sizeof(what), "%s skew 16%s", rec->fixture, invert ? " inverted" : "");
            expect_all(what, &outputs, rec->text, rec->frames);
            free(model.pulses);
        }

        // Edges on the CC1101's sampling grid (several grid phases), without
        // and with the capture skew
        for(uint32_t phase = 0; phase < TPMS_PRESET_SAMPLE_CUS; phase += 93) {
            for(int bias = 0; bias <= 16; bias += 16) {
                for(int invert = 0; invert < 2; invert++) {
                    model = model_pulses(&list, TPMS_PRESET_SAMPLE_CUS, phase, bias, invert != 0);
                    decode(&model, rec->sensor, bias, &outputs);
                    snprintf(
                        what,
                        sizeof(what),
                        "%s grid phase %u skew %d%s",
                        rec->fixture,
                        (unsigned)phase,
                        bias,
                        invert ? " inverted" : "");
                    expect_all(what, &outputs, rec->text, rec->frames);
                    free(model.pulses);
                }
            }
        }
        free(list.pulses);
    }
}

// How much skew each decoder variant stands, reported (not asserted, apart
// from the two variants flock_tpms.c runs covering 0 and 16 us between them)
static void report_skew_margin(void) {
    for(int decoder_bias = 0; decoder_bias <= 16; decoder_bias += 16) {
        int lowest = 1000, highest = -1000;
        for(int skew = -30; skew <= 50; skew++) {
            bool all = true;
            for(size_t r = 0; r < RECORDINGS && all; r++) {
                PulseList list = load_pulses(recordings[r].fixture);
                PulseList model = model_pulses(&list, TPMS_PRESET_SAMPLE_CUS, 0, skew, false);
                Outputs outputs;
                decode(&model, recordings[r].sensor, decoder_bias, &outputs);
                if(outputs.count != recordings[r].frames) all = false;
                free(model.pulses);
                free(list.pulses);
            }
            if(all) {
                if(skew < lowest) lowest = skew;
                if(skew > highest) highest = skew;
            }
        }
        printf(
            "info: decoder bias %2d reads every recorded frame (on the 6.51 us grid) with a "
            "capture skew of %d..%d us\n",
            decoder_bias,
            lowest,
            highest);
        CHECK(
            lowest <= decoder_bias - 4 && highest >= decoder_bias + 4,
            "decoder bias %d: skew margin %d..%d",
            decoder_bias,
            lowest,
            highest);
    }
}

// ---------------------------------------------------------------------------
// Frames
// ---------------------------------------------------------------------------

static void ford_bytes(uint8_t b[8], uint32_t id, uint8_t pressure, uint8_t temp, uint8_t flags) {
    b[0] = (uint8_t)(id >> 24);
    b[1] = (uint8_t)(id >> 16);
    b[2] = (uint8_t)(id >> 8);
    b[3] = (uint8_t)id;
    b[4] = pressure;
    b[5] = temp;
    b[6] = flags;
    uint8_t sum = 0;
    for(int i = 0; i < 7; i++) sum = (uint8_t)(sum + b[i]);
    b[7] = sum;
}

static void toyota_bytes(uint8_t b[9], uint32_t id, uint8_t pressure, uint8_t temp, uint8_t status) {
    b[0] = (uint8_t)(id >> 24);
    b[1] = (uint8_t)(id >> 16);
    b[2] = (uint8_t)(id >> 8);
    b[3] = (uint8_t)id;
    b[4] = (uint8_t)((status & 0x80) | (pressure >> 1));
    b[5] = (uint8_t)((pressure << 7) | (temp >> 1));
    b[6] = (uint8_t)((temp << 7) | (status & 0x7F));
    b[7] = (uint8_t)(pressure ^ 0xFF);
    b[8] = tpms_crc8(b, 8, TPMS_TOYOTA_CRC_POLY, TPMS_TOYOTA_CRC_INIT);
}

static void test_frames(void) {
    TpmsReading reading;
    uint8_t b[9];
    char text[120];

    // rtl_433's psi2kpa: 26.5 PSI = 182.711 kPa, 0.25 PSI = 1.724 kPa (the
    // value in rtl_433_tests/tests/Toyota_TPMS/04/readme.txt)
    CHECK(tpms_quarter_psi_to_dkpa(106) == 1827, "26.5 PSI in kPa");
    CHECK(tpms_quarter_psi_to_dkpa(1) == 17, "0.25 PSI in kPa");
    CHECK(tpms_quarter_psi_to_dkpa(0) == 0, "0 PSI in kPa");
    CHECK(tpms_quarter_psi_to_dkpa(-28) == -483, "-7 PSI in kPa"); // -48.263
    CHECK(tpms_quarter_psi_to_dkpa(511) == 8808, "127.75 PSI in kPa"); // 880.805

    // rtl_433_tests Ford_TPMS/gfile059.json: id 45bb320f, code 6ad446. The
    // checksum is not in the .json; ford_bytes computes it as documented.
    ford_bytes(b, UINT32_C(0x45BB320F), 0x6A, 0xD4, 0x46);
    CHECK(tpms_ford_parse(b, &reading), "Ford gfile059 frame must parse");
    CHECK(reading.id == UINT32_C(0x45BB320F), "Ford id");
    CHECK(reading.pressure_dkpa == 1827, "Ford pressure %d", reading.pressure_dkpa);
    CHECK(reading.temperature_c == TPMS_NO_TEMPERATURE, "Ford: 0xd4 is not a temperature");
    CHECK(reading.flags == 0x46, "Ford flags");

    // Every single bit error is refused (checksum)
    int accepted = 0;
    for(int bit = 0; bit < 64; bit++) {
        b[bit / 8] ^= (uint8_t)(0x80 >> (bit % 8));
        if(tpms_ford_parse(b, &reading)) accepted++;
        b[bit / 8] ^= (uint8_t)(0x80 >> (bit % 8));
    }
    CHECK(accepted == 0, "Ford: %d single bit errors accepted", accepted);

    // Synthetic: a valid temperature ("T = Temperature, as C + 56": 0x4B =
    // 19 C), at rest (0x04), and the exact text with a Temp line
    ford_bytes(b, UINT32_C(0x00ABCDEF), 0x80, 0x4B, 0x04);
    CHECK(tpms_ford_parse(b, &reading), "Ford synthetic frame must parse");
    CHECK(reading.temperature_c == 19, "Ford temperature %d", reading.temperature_c);
    tpms_reading_format(TPMS_FORD_NAME, &reading, text, sizeof(text));
    CHECK(
        strcmp(text, "TPMS-Ford\nId:00ABCDEF\nkPa:220.6\nTemp:19C\nFlags:04") == 0,
        "Ford text is\n%s",
        text);
    // Below zero: 0x10 = 16 - 56 = -40 C
    ford_bytes(b, UINT32_C(0x00ABCDEF), 0x80, 0x10, 0x04);
    CHECK(tpms_ford_parse(b, &reading) && reading.temperature_c == -40, "Ford -40 C");
    tpms_reading_format(TPMS_FORD_NAME, &reading, text, sizeof(text));
    CHECK(strstr(text, "\nTemp:-40C\n") != NULL, "Ford text is\n%s", text);
    // "0x20: 9th bit of pressure": 0x100 + 0x10 = 272 quarter PSI = 68 PSI = 468.8 kPa
    ford_bytes(b, UINT32_C(0x00ABCDEF), 0x10, 0x4B, 0x24);
    CHECK(tpms_ford_parse(b, &reading) && reading.pressure_dkpa == 4688, "Ford 9th pressure bit");
    // Flag combinations rtl_433 refuses: 0x80, 0x10, moving without 0x04, learn + rest
    static const uint8_t bad_flags[] = {0x80, 0x10, 0x40, 0x0C, 0x48, 0x4C, 0xC4, 0x14};
    for(size_t i = 0; i < sizeof(bad_flags); i++) {
        ford_bytes(b, UINT32_C(0x00ABCDEF), 0x80, 0x4B, bad_flags[i]);
        CHECK(!tpms_ford_parse(b, &reading), "Ford flags %02X must be refused", bad_flags[i]);
    }
    // ... and the ones it knows: learn, at rest, moving
    static const uint8_t good_flags[] = {0x08, 0x04, 0x44, 0x46, 0x05, 0x0A};
    for(size_t i = 0; i < sizeof(good_flags); i++) {
        ford_bytes(b, UINT32_C(0x00ABCDEF), 0x80, 0x4B, good_flags[i]);
        CHECK(tpms_ford_parse(b, &reading), "Ford flags %02X must be accepted", good_flags[i]);
    }

    // CRC-8 poly 0x07: the standard check value for init 0 is 0xF4
    CHECK(tpms_crc8((const uint8_t*)"123456789", 9, 0x07, 0x00) == 0xF4, "CRC-8 check value");

    // rtl_433_tests Toyota_TPMS/gfile006.json: id fb0a43e7, status 128,
    // 36.75 PSI (raw (36.75 + 7) * 4 = 175), 29 C (raw 69). The CRC is not in
    // the .json; the recording test covers the real one.
    toyota_bytes(b, UINT32_C(0xFB0A43E7), 175, 69, 128);
    CHECK(tpms_toyota_parse(b, &reading), "Toyota frame must parse");
    CHECK(reading.id == UINT32_C(0xFB0A43E7), "Toyota id");
    CHECK(reading.pressure_dkpa == 2534, "Toyota pressure %d", reading.pressure_dkpa);
    CHECK(reading.temperature_c == 29, "Toyota temperature %d", reading.temperature_c);
    CHECK(reading.flags == 0x80, "Toyota status");

    accepted = 0;
    for(int bit = 0; bit < 72; bit++) {
        b[bit / 8] ^= (uint8_t)(0x80 >> (bit % 8));
        if(tpms_toyota_parse(b, &reading)) accepted++;
        b[bit / 8] ^= (uint8_t)(0x80 >> (bit % 8));
    }
    CHECK(accepted == 0, "Toyota: %d single bit errors accepted", accepted);

    // A good CRC over a frame whose inverted pressure copy is wrong
    b[7] ^= 0x01;
    b[8] = tpms_crc8(b, 8, TPMS_TOYOTA_CRC_POLY, TPMS_TOYOTA_CRC_INIT);
    CHECK(!tpms_toyota_parse(b, &reading), "Toyota pressure copy mismatch must be refused");

    // Synthetic: raw pressure below 28 is below 0 PSI; freezing temperature
    toyota_bytes(b, UINT32_C(0x01234567), 20, 30, 0);
    CHECK(tpms_toyota_parse(b, &reading), "Toyota synthetic frame must parse");
    tpms_reading_format(TPMS_TOYOTA_NAME, &reading, text, sizeof(text));
    CHECK(
        strcmp(text, "TPMS-Toyota\nId:01234567\nkPa:-13.8\nTemp:-10C\nFlags:00") == 0,
        "Toyota text is\n%s",
        text);

    // The longest text fits the glue's buffer; a short buffer is not overrun
    toyota_bytes(b, UINT32_C(0xFFFFFFFF), 0, 0, 0xFF);
    CHECK(tpms_toyota_parse(b, &reading), "Toyota extreme frame must parse");
    size_t length = tpms_reading_format(TPMS_TOYOTA_NAME, &reading, text, sizeof(text));
    CHECK(length == strlen(text) && length < 64, "longest text is %u characters", (unsigned)length);
    char small[16];
    length = tpms_reading_format(TPMS_TOYOTA_NAME, &reading, small, sizeof(small));
    CHECK(length == 15 && strlen(small) == 15, "truncated text length %u", (unsigned)length);
}

// ---------------------------------------------------------------------------
// Synthetic transmissions (this file's own encoder)
// ---------------------------------------------------------------------------

typedef struct {
    uint8_t chip[400];
    size_t count;
} Chips;

static void chips_add(Chips* chips, unsigned chip) {
    if(chips->count < sizeof(chips->chip)) chips->chip[chips->count++] = (uint8_t)(chip & 1);
}

// "full preamble is 55 55 55 56", then Manchester: a bit is its first chip
static void ford_encode(Chips* chips, const uint8_t b[8]) {
    chips->count = 0;
    static const uint8_t preamble[4] = {0x55, 0x55, 0x55, 0x56};
    for(int i = 0; i < 32; i++) chips_add(chips, preamble[i / 8] >> (7 - i % 8));
    for(int i = 0; i < 64; i++) {
        unsigned bit = (b[i / 8] >> (7 - i % 8)) & 1;
        chips_add(chips, bit);
        chips_add(chips, bit ^ 1);
    }
}

// "01010101001111", then differential Manchester: a level change at every bit
// boundary, a second one in the middle of a 0
static void toyota_encode(Chips* chips, const uint8_t b[9]) {
    chips->count = 0;
    static const char sync[] = "01010101001111";
    for(size_t i = 0; i < sizeof(sync) - 1; i++) chips_add(chips, sync[i] == '1');
    unsigned level = 1;
    for(int i = 0; i < 72; i++) {
        unsigned bit = (b[i / 8] >> (7 - i % 8)) & 1;
        level ^= 1;
        chips_add(chips, level);
        if(!bit) level ^= 1;
        chips_add(chips, level);
    }
    // 3 chips trailer (content not specified beyond the example; a level change)
    level ^= 1;
    for(int i = 0; i < 3; i++) chips_add(chips, level);
}

static PulseList chips_to_pulses(const Chips* chips) {
    PulseList list = {NULL, 0, 0};
    pulses_add(&list, 0, 5000);
    size_t i = 0;
    if(chips->count && chips->chip[0] == 0) {
        // Joins the leading low pulse
        while(i < chips->count && chips->chip[i] == 0) i++;
        list.pulses[0].duration += (uint32_t)(i * TPMS_CHIP_US);
    }
    while(i < chips->count) {
        size_t start = i;
        while(i < chips->count && chips->chip[i] == chips->chip[start]) i++;
        pulses_add(&list, chips->chip[start], (uint32_t)((i - start) * TPMS_CHIP_US));
    }
    if(list.pulses[list.count - 1].level == 0) {
        list.pulses[list.count - 1].duration += 5000;
    } else {
        pulses_add(&list, 0, 5000);
    }
    return list;
}

static void test_synthetic(void) {
    Outputs outputs;
    Chips chips;
    uint8_t b[9];

    // Ford with a temperature, both line polarities, with and without skew
    ford_bytes(b, UINT32_C(0x00ABCDEF), 0x80, 0x4B, 0x04);
    ford_encode(&chips, b);
    PulseList list = chips_to_pulses(&chips);
    static const char ford_text[] = "TPMS-Ford\nId:00ABCDEF\nkPa:220.6\nTemp:19C\nFlags:04";
    for(int invert = 0; invert < 2; invert++) {
        for(int bias = 0; bias <= 16; bias += 16) {
            PulseList model = model_pulses(&list, TPMS_PRESET_SAMPLE_CUS, 300, bias, invert != 0);
            decode(&model, TpmsSensorFord, bias, &outputs);
            expect_all("synthetic Ford", &outputs, ford_text, 1);
            free(model.pulses);
        }
    }

    // A frame that ends on a high chip which runs on into a long high pulse
    ford_bytes(b, UINT32_C(0x00ABCDEF), 0x80, 0x4B, 0x04); // checksum 0x38: last chip is high
    CHECK((b[7] & 1) == 0, "test frame must end with a 0 bit (low-high)");
    ford_encode(&chips, b);
    PulseList merged = chips_to_pulses(&chips);
    CHECK(merged.pulses[merged.count - 2].level == 1, "last frame pulse must be high");
    merged.pulses[merged.count - 2].duration += 3000;
    decode(&merged, TpmsSensorFord, 0, &outputs);
    expect_all("synthetic Ford, merged last chip", &outputs, ford_text, 1);
    free(merged.pulses);

    // One data bit flipped on air (still valid Manchester): checksum refuses
    for(int bit = 0; bit < 64; bit++) {
        ford_bytes(b, UINT32_C(0x00ABCDEF), 0x80, 0x4B, 0x04);
        b[bit / 8] ^= (uint8_t)(0x80 >> (bit % 8));
        ford_encode(&chips, b);
        PulseList bad = chips_to_pulses(&chips);
        decode(&bad, TpmsSensorFord, 0, &outputs);
        CHECK(outputs.count == 0, "Ford: flipped bit %d decoded", bit);
        free(bad.pulses);
    }
    // One chip flipped (Manchester violation)
    ford_bytes(b, UINT32_C(0x00ABCDEF), 0x80, 0x4B, 0x04);
    ford_encode(&chips, b);
    chips.chip[32 + 41] ^= 1;
    PulseList bad = chips_to_pulses(&chips);
    decode(&bad, TpmsSensorFord, 0, &outputs);
    CHECK(outputs.count == 0, "Ford: Manchester violation decoded");
    free(bad.pulses);
    free(list.pulses);

    // Toyota: below 0 PSI and below 0 C, both polarities, with and without skew
    toyota_bytes(b, UINT32_C(0x01234567), 20, 30, 0);
    toyota_encode(&chips, b);
    list = chips_to_pulses(&chips);
    static const char toyota_text[] = "TPMS-Toyota\nId:01234567\nkPa:-13.8\nTemp:-10C\nFlags:00";
    for(int invert = 0; invert < 2; invert++) {
        for(int bias = 0; bias <= 16; bias += 16) {
            PulseList model = model_pulses(&list, TPMS_PRESET_SAMPLE_CUS, 300, bias, invert != 0);
            decode(&model, TpmsSensorToyota, bias, &outputs);
            expect_all("synthetic Toyota", &outputs, toyota_text, 1);
            free(model.pulses);
        }
    }
    free(list.pulses);
    for(int bit = 0; bit < 72; bit++) {
        toyota_bytes(b, UINT32_C(0x01234567), 20, 30, 0);
        b[bit / 8] ^= (uint8_t)(0x80 >> (bit % 8));
        toyota_encode(&chips, b);
        bad = chips_to_pulses(&chips);
        decode(&bad, TpmsSensorToyota, 0, &outputs);
        CHECK(outputs.count == 0, "Toyota: flipped bit %d decoded", bit);
        free(bad.pulses);
    }
}

// A recording with one chip of a good frame turned over: nothing may come out
// of that frame
static void test_corrupted_recording(void) {
    Outputs outputs;
    // Single-frame recordings; pulse 60 is in the data part of both
    static const size_t index[] = {2, 3};
    for(size_t k = 0; k < 2; k++) {
        const Recording* rec = &recordings[index[k]];
        CHECK(rec->frames == 1, "%s must hold one frame", rec->fixture);
        PulseList list = load_pulses(rec->fixture);
        int rejected = 0, tried = 0;
        for(size_t i = 40; i + 12 < list.count; i++) {
            // Lengthen one pulse by a chip and shorten the next: one chip changes level
            if(list.pulses[i + 1].duration < 90) continue;
            list.pulses[i].duration += TPMS_CHIP_US;
            list.pulses[i + 1].duration -= TPMS_CHIP_US;
            decode(&list, rec->sensor, 0, &outputs);
            tried++;
            if(outputs.count == 0) rejected++;
            list.pulses[i].duration -= TPMS_CHIP_US;
            list.pulses[i + 1].duration += TPMS_CHIP_US;
        }
        CHECK(tried >= 10, "%s: only %d corruptions tried", rec->fixture, tried);
        CHECK(rejected == tried, "%s: %d of %d corrupted frames refused", rec->fixture, rejected, tried);
        free(list.pulses);
    }
}

// ---------------------------------------------------------------------------
// Noise
// ---------------------------------------------------------------------------

static void test_noise(TpmsSensor sensor) {
    TpmsReceiver rx;
    int frames = 0;

    // Pulses of any length around the chip length
    tpms_receiver_reset(&rx);
    for(uint32_t i = 0; i < UINT32_C(2000000); i++) {
        if(tpms_receiver_feed(&rx, sensor, i & 1, 10 + lcg_next() % 250, 0)) frames++;
    }
    CHECK(frames == 0, "%s: %d frames decoded from random pulses", sensor_name(sensor), frames);

    // The hard case: pulses of exactly one or two chips, which never break the
    // bit clock
    frames = 0;
    tpms_receiver_reset(&rx);
    for(uint32_t i = 0; i < UINT32_C(4000000); i++) {
        uint32_t duration = (lcg_next() & 0x100) ? TPMS_CHIP_US : 2 * TPMS_CHIP_US;
        if(tpms_receiver_feed(&rx, sensor, i & 1, duration, 0)) frames++;
    }
    CHECK(frames == 0, "%s: %d frames decoded from random chips", sensor_name(sensor), frames);

    // An unmodulated line: one endless level, short glitches, zero lengths
    frames = 0;
    tpms_receiver_reset(&rx);
    for(uint32_t i = 0; i < 1000; i++) {
        if(tpms_receiver_feed(&rx, sensor, i & 1, (i % 7) ? UINT32_C(0xFFFFFFFF) : 0, 16)) frames++;
        if(tpms_receiver_feed(&rx, sensor, !(i & 1), i % 30, 16)) frames++;
    }
    CHECK(frames == 0, "%s: %d frames decoded from a dead line", sensor_name(sensor), frames);
}

int main(int argc, char** argv) {
    if(argc > 1) fixture_dir = argv[1];

    // The glue keeps two receivers and a reading per protocol: keep it small
    CHECK(sizeof(TpmsReceiver) <= 40, "TpmsReceiver is %u bytes", (unsigned)sizeof(TpmsReceiver));

    test_frames();
    test_recordings();
    report_skew_margin();
    test_synthetic();
    test_corrupted_recording();
    test_noise(TpmsSensorFord);
    test_noise(TpmsSensorToyota);

    printf("%d checks, %d failures\n", checks, failures);
    return failures ? 1 : 0;
}
