/**
 * Host test of the Sub-GHz decoder logic in scanners/subghz/protocols/
 * (pocsag_codec.c, ert_scm_codec.c, weather_codec.c, honeywell5800_codec.c -
 * the parts without any Furi dependency).
 *
 * Build and run from flipper_app/flock_bridge:
 *
 *   P=scanners/subghz/protocols
 *   cc -std=c99 -Wall -Wextra -Werror -I$P -o /tmp/test_subghz_decoders \
 *      tests/unit/test_subghz_decoders.c $P/pocsag_codec.c $P/ert_scm_codec.c \
 *      $P/weather_codec.c $P/honeywell5800_codec.c
 *   /tmp/test_subghz_decoders tests/fixtures/subghz
 *
 * (tests/unit/test_subghz_decoders.py does exactly this under pytest.)
 *
 * The fixtures are pulse lists (level, microseconds) of real recordings and of
 * signals made by an independent encoder; every file says where it comes from
 * and what the reference decoder (rtl_433, rtlamr, multimon-ng) reads in it.
 * The OOK fixtures are also run through a model of the Flipper's pulse
 * capture, which reports high pulses 16 us short and low pulses 16 us long
 * (scanners/subghz/protocols/flock_ert_scm.c).
 */

#include "ert_scm_codec.h"
#include "honeywell5800_codec.h"
#include "pocsag_codec.h"
#include "weather_codec.h"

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
// Fixtures
// ---------------------------------------------------------------------------

typedef struct {
    uint8_t level;
    uint32_t duration;
} Pulse;

typedef struct {
    Pulse* pulses;
    size_t count;
} PulseList;

static const char* fixture_dir = "tests/fixtures/subghz";

static PulseList load_pulses(const char* name) {
    PulseList list = {NULL, 0};
    char path[512];
    snprintf(path, sizeof(path), "%s/%s", fixture_dir, name);
    FILE* file = fopen(path, "r");
    if(!file) {
        failures++;
        printf("FAIL cannot open %s\n", path);
        return list;
    }
    size_t capacity = 0;
    char line[512];
    while(fgets(line, sizeof(line), file)) {
        unsigned level;
        unsigned long duration;
        if(line[0] == '#' || sscanf(line, "%u %lu", &level, &duration) != 2) continue;
        if(list.count == capacity) {
            capacity = capacity ? capacity * 2 : 1024;
            list.pulses = realloc(list.pulses, capacity * sizeof(Pulse));
        }
        list.pulses[list.count].level = (uint8_t)level;
        list.pulses[list.count].duration = (uint32_t)duration;
        list.count++;
    }
    fclose(file);
    return list;
}

// What the Flipper's capture reports for a pulse (see the file comment)
static uint32_t capture_model(const Pulse* pulse, int bias) {
    if(pulse->level) return pulse->duration > (uint32_t)bias ? pulse->duration - bias : 1;
    return pulse->duration + bias;
}

// Deterministic pseudo-random numbers (noise tests)
static uint32_t lcg_state = UINT32_C(0x1234ABCD);
static uint32_t lcg_next(void) {
    lcg_state = lcg_state * UINT32_C(1664525) + UINT32_C(1013904223);
    return lcg_state >> 8;
}

#define MAX_OUTPUTS 16
typedef struct {
    char text[MAX_OUTPUTS][200];
    int count;
} Outputs;

static void outputs_add(Outputs* outputs, const char* text) {
    if(outputs->count < MAX_OUTPUTS) {
        snprintf(outputs->text[outputs->count], sizeof(outputs->text[0]), "%s", text);
    }
    outputs->count++;
}

static void expect_outputs(
    const char* what,
    const Outputs* outputs,
    const char* const* expected,
    int expected_count) {
    CHECK(
        outputs->count == expected_count,
        "%s: %d frames decoded, expected %d",
        what,
        outputs->count,
        expected_count);
    for(int i = 0; i < expected_count && i < outputs->count && i < MAX_OUTPUTS; i++) {
        CHECK(
            strcmp(outputs->text[i], expected[i]) == 0,
            "%s: frame %d is\n---\n%s\n--- expected\n%s\n---",
            what,
            i,
            outputs->text[i],
            expected[i]);
    }
}

// ---------------------------------------------------------------------------
// POCSAG
// ---------------------------------------------------------------------------

static void run_pocsag(const char* fixture, Outputs* outputs, bool invert) {
    memset(outputs, 0, sizeof(*outputs));
    PulseList list = load_pulses(fixture);
    PocsagReceiver rx;
    pocsag_receiver_reset(&rx);
    char text[200];
    for(size_t i = 0; i < list.count; i++) {
        bool level = list.pulses[i].level != 0;
        if(pocsag_receiver_feed(&rx, invert ? !level : level, list.pulses[i].duration)) {
            size_t length = pocsag_message_format(&rx.done, text, sizeof(text));
            CHECK(length == strlen(text), "%s: format length", fixture);
            // FLOCK_SUBGHZ_DECODED_TEXT_MAX
            CHECK(length <= 160, "%s: text is %u characters", fixture, (unsigned)length);
            outputs_add(outputs, text);
        }
    }
    // End of the recording: the carrier drops
    if(pocsag_receiver_feed(&rx, false, 1000000)) {
        pocsag_message_format(&rx.done, text, sizeof(text));
        outputs_add(outputs, text);
    }
    free(list.pulses);
}

static void test_pocsag_codewords(void) {
    // ITU-R M.584: the synchronisation and idle codewords are valid codewords
    CHECK(pocsag_codeword_valid(POCSAG_SYNC_CODEWORD), "sync codeword must be valid");
    CHECK(pocsag_codeword_valid(POCSAG_IDLE_CODEWORD), "idle codeword must be valid");
    CHECK(!pocsag_codeword_valid(POCSAG_SYNC_CODEWORD ^ 1), "parity error must be detected");

    // Every single bit error is corrected, every double bit error is refused
    int corrected = 0, refused = 0, pairs = 0;
    for(int a = 0; a < 32; a++) {
        uint32_t word = POCSAG_IDLE_CODEWORD ^ (UINT32_C(1) << a);
        if(pocsag_codeword_correct(&word) == 1 && word == POCSAG_IDLE_CODEWORD) corrected++;
        for(int b = a + 1; b < 32; b++) {
            word = POCSAG_IDLE_CODEWORD ^ (UINT32_C(1) << a) ^ (UINT32_C(1) << b);
            pairs++;
            if(pocsag_codeword_correct(&word) == -1) refused++;
        }
    }
    CHECK(corrected == 32, "single bit errors corrected: %d of 32", corrected);
    CHECK(refused == pairs, "double bit errors refused: %d of %d", refused, pairs);

    uint32_t word = POCSAG_SYNC_CODEWORD;
    CHECK(pocsag_codeword_correct(&word) == 0, "valid codeword needs no correction");
}

static void test_pocsag(void) {
    Outputs outputs;

    {
        static const char* const expected[] = {
            "POCSAG\nRIC:54321\nFunc:3\nBaud:1200\nType:ALPHA\nMsg:Hello World! This is a test."};
        run_pocsag("pocsag_1200_alpha.pulses", &outputs, false);
        expect_outputs("POCSAG 1200 alpha", &outputs, expected, 1);
        // The same signal from a receiver with the opposite polarity
        run_pocsag("pocsag_1200_alpha.pulses", &outputs, true);
        expect_outputs("POCSAG 1200 alpha, levels swapped", &outputs, expected, 1);
    }
    {
        static const char* const expected[] = {
            "POCSAG\nRIC:22222\nFunc:0\nBaud:1200\nType:NUM\nMsg:123-456.789"};
        run_pocsag("pocsag_1200_numeric.pulses", &outputs, false);
        expect_outputs("POCSAG 1200 numeric", &outputs, expected, 1);
    }
    {
        static const char* const expected[] = {
            "POCSAG\nRIC:11111\nFunc:3\nBaud:512\nType:ALPHA\nMsg:Test 512"};
        run_pocsag("pocsag_512_alpha.pulses", &outputs, false);
        expect_outputs("POCSAG 512 alpha", &outputs, expected, 1);
    }
    {
        static const char* const expected[] = {
            "POCSAG\nRIC:99999\nFunc:3\nBaud:2400\nType:ALPHA\nMsg:Test 2400"};
        run_pocsag("pocsag_2400_alpha.pulses", &outputs, false);
        expect_outputs("POCSAG 2400 alpha", &outputs, expected, 1);
    }
    {
        static const char* const expected[] = {
            "POCSAG\nRIC:44444\nFunc:3\nBaud:1200\nType:ALPHA\nMsg:InvertTest"};
        run_pocsag("pocsag_1200_inverted.pulses", &outputs, false);
        expect_outputs("POCSAG 1200 inverted", &outputs, expected, 1);
    }
    {
        static const char* const expected[] = {
            "POCSAG\nRIC:11111\nFunc:3\nBaud:1200\nType:ALPHA\nMsg:ErrTest1"};
        run_pocsag("pocsag_1200_1bit_errors.pulses", &outputs, false);
        expect_outputs("POCSAG 1200, 1 bit error per codeword", &outputs, expected, 1);
    }
    {
        // Two errors per codeword are beyond what is corrected: nothing, and
        // in particular nothing wrong, may come out
        run_pocsag("pocsag_1200_2bit_errors.pulses", &outputs, false);
        expect_outputs("POCSAG 1200, 2 bit errors per codeword", &outputs, NULL, 0);
    }
    {
        static const char* const expected[] = {
            "POCSAG\nRIC:2000000\nFunc:3\nBaud:1200\nType:TONE\nMsg:"};
        run_pocsag("pocsag_1200_tone.pulses", &outputs, false);
        expect_outputs("POCSAG 1200 tone only", &outputs, expected, 1);
    }
    {
        // 137 characters sent, POCSAG_TEXT_MAX kept
        static const char* const expected[] = {
            "POCSAG\nRIC:1234567\nFunc:3\nBaud:1200\nType:ALPHA\nMsg:"
            "Long message 0123456789 ABCDEFGHIJKLMNOPQRSTUVWXYZ abcdefghijklmnopqrstuvwxyz "
            "0123456789 ABCDEFGHIJK"};
        run_pocsag("pocsag_1200_long.pulses", &outputs, false);
        expect_outputs("POCSAG 1200 long message", &outputs, expected, 1);
    }

    // Recorded transmissions (multimon-ng's test samples)
    {
        static const char* const expected[] = {
            "POCSAG\nRIC:273040\nFunc:3\nBaud:512\nType:ALPHA\nMsg:512 B SIDE ZZZZZZ"};
        run_pocsag("pocsag_512_recorded.pulses", &outputs, false);
        expect_outputs("POCSAG 512 recorded", &outputs, expected, 1);
    }
    {
        static const char* const expected[] = {
            "POCSAG\nRIC:273040\nFunc:3\nBaud:1200\nType:ALPHA\n"
            "Msg:+++TIME=0008300324+++TIME=0008300324"};
        run_pocsag("pocsag_1200_recorded.pulses", &outputs, false);
        expect_outputs("POCSAG 1200 recorded", &outputs, expected, 1);
    }
    {
        static const char* const expected[] = {
            "POCSAG\nRIC:1022869\nFunc:1\nBaud:2400\nType:ALPHA\n"
            "Msg:+++TIME=0008300324+++TIME=0008300324"};
        run_pocsag("pocsag_2400_recorded.pulses", &outputs, false);
        expect_outputs("POCSAG 2400 recorded", &outputs, expected, 1);
    }
}

static void test_pocsag_noise(void) {
    PocsagReceiver rx;
    pocsag_receiver_reset(&rx);
    int messages = 0;

    // Random pulses, 20 us to 3 ms (what an FSK receiver puts out with no signal)
    for(int i = 0; i < 3000000; i++) {
        if(pocsag_receiver_feed(&rx, i & 1, 20 + lcg_next() % 3000)) messages++;
    }
    CHECK(messages == 0, "POCSAG decoded %d messages from random pulses", messages);

    // An unmodulated carrier after a valid sync codeword must not be read as
    // all-zero codewords (which are valid address codewords)
    pocsag_receiver_reset(&rx);
    for(int bit = 31; bit >= 0; bit--) {
        bool one = (POCSAG_SYNC_CODEWORD >> bit) & 1;
        if(pocsag_receiver_feed(&rx, !one, 833)) messages++;
    }
    CHECK(rx.owner == 1, "sync codeword at 1200 baud not found (owner %d)", rx.owner);
    for(int i = 0; i < 50; i++) {
        if(pocsag_receiver_feed(&rx, true, 500000)) messages++;
        if(pocsag_receiver_feed(&rx, false, 500000)) messages++;
    }
    CHECK(messages == 0, "POCSAG decoded %d messages from a dead carrier", messages);
    CHECK(rx.owner == -1, "synchronisation must be dropped on a dead carrier");
}

// ---------------------------------------------------------------------------
// ERT SCM
// ---------------------------------------------------------------------------

static void run_ert(const char* fixture, Outputs* outputs, int capture_bias, int decoder_bias) {
    memset(outputs, 0, sizeof(*outputs));
    PulseList list = load_pulses(fixture);
    ErtScmReceiver rx;
    ert_scm_receiver_reset(&rx);
    char text[200];
    for(size_t i = 0; i < list.count; i++) {
        uint32_t duration = capture_model(&list.pulses[i], capture_bias);
        if(ert_scm_receiver_feed(&rx, list.pulses[i].level != 0, duration, decoder_bias)) {
            size_t length = ert_scm_frame_format(&rx.frame, text, sizeof(text));
            CHECK(length == strlen(text) && length <= 70, "%s: text length", fixture);
            outputs_add(outputs, text);
        }
    }
    free(list.pulses);
}

// A frame built from the values rtlamr printed for the recording (values.txt
// in rtl_433_tests/tests/ert/scm/01), including its checksum
static void ert_build(
    uint8_t b[12],
    uint32_t id,
    uint8_t type,
    uint8_t tamper_phy,
    uint8_t tamper_enc,
    uint32_t consumption,
    uint16_t checksum) {
    b[0] = (uint8_t)(ERT_SCM_PREAMBLE >> 13);
    b[1] = (uint8_t)(ERT_SCM_PREAMBLE >> 5);
    b[2] = (uint8_t)((ERT_SCM_PREAMBLE << 3) | ((id >> 24) << 1)); // reserved bit 23 = 0
    b[3] = (uint8_t)((tamper_phy << 6) | (type << 2) | tamper_enc);
    b[4] = (uint8_t)(consumption >> 16);
    b[5] = (uint8_t)(consumption >> 8);
    b[6] = (uint8_t)consumption;
    b[7] = (uint8_t)(id >> 16);
    b[8] = (uint8_t)(id >> 8);
    b[9] = (uint8_t)id;
    b[10] = (uint8_t)(checksum >> 8);
    b[11] = (uint8_t)checksum;
}

static void test_ert_scm(void) {
    uint8_t bytes[12];
    ErtScmFrame frame;

    // {ID:54585868 Type:12 Tamper:{Phy:03 Enc:00} Consumption: 562456 CRC:0x101A}
    ert_build(bytes, UINT32_C(54585868), 12, 3, 0, UINT32_C(562456), 0x101A);
    CHECK(ert_scm_checksum(&bytes[2], 8) == 0x101A, "checksum of rtlamr's g001 frame");
    memset(&frame, 0, sizeof(frame));
    CHECK(ert_scm_parse(bytes, &frame), "rtlamr's g001 frame must parse");
    CHECK(
        frame.id == UINT32_C(54585868) && frame.type == 12 && frame.tamper_phy == 3 &&
            frame.tamper_enc == 0 && frame.consumption == UINT32_C(562456) && frame.checksum == 0x101A,
        "fields of rtlamr's g001 frame");

    // {ID:56355785 Type:12 Tamper:{Phy:02 Enc:00} Consumption: 727018 CRC:0xDBFC}
    ert_build(bytes, UINT32_C(56355785), 12, 2, 0, UINT32_C(727018), 0xDBFC);
    CHECK(ert_scm_checksum(&bytes[2], 8) == 0xDBFC, "checksum of rtlamr's g002 frame");
    CHECK(ert_scm_parse(bytes, &frame), "rtlamr's g002 frame must parse");
    CHECK(frame.id == UINT32_C(56355785) && frame.consumption == UINT32_C(727018), "fields of g002");

    // Any single bit error is refused
    int accepted = 0;
    for(int bit = 0; bit < 96; bit++) {
        bytes[bit / 8] ^= (uint8_t)(0x80 >> (bit % 8));
        if(ert_scm_parse(bytes, &frame)) accepted++;
        bytes[bit / 8] ^= (uint8_t)(0x80 >> (bit % 8));
    }
    CHECK(accepted == 0, "%d corrupted ERT frames accepted", accepted);

    static const char* const g001[] = {
        "ERT-SCM\nID:54585868\nType:12\nTamper:3/0\nConsumption:562456"};
    static const char* const g002[] = {
        "ERT-SCM\nID:56355785\nType:12\nTamper:2/0\nConsumption:727018"};
    Outputs outputs;

    // The recordings as they are
    run_ert("ert_scm_g001.pulses", &outputs, 0, 0);
    expect_outputs("ERT SCM g001", &outputs, g001, 1);
    run_ert("ert_scm_g002.pulses", &outputs, 0, 0);
    expect_outputs("ERT SCM g002", &outputs, g002, 1);

    // Through the Flipper capture model, with the decoder's correction
    run_ert("ert_scm_g001.pulses", &outputs, 16, 16);
    expect_outputs("ERT SCM g001, capture model", &outputs, g001, 1);
    run_ert("ert_scm_g002.pulses", &outputs, 16, 16);
    expect_outputs("ERT SCM g002, capture model", &outputs, g002, 1);

    // A correction that does not match the capture must not produce anything
    // (flock_ert_scm.c runs both variants side by side)
    run_ert("ert_scm_g001.pulses", &outputs, 16, 0);
    expect_outputs("ERT SCM g001, capture model without correction", &outputs, NULL, 0);
    run_ert("ert_scm_g001.pulses", &outputs, 0, 16);
    expect_outputs("ERT SCM g001, correction without capture model", &outputs, NULL, 0);

    // Random pulses of chip-like length
    ErtScmReceiver rx;
    ert_scm_receiver_reset(&rx);
    int frames = 0;
    for(int i = 0; i < 5000000; i++) {
        if(ert_scm_receiver_feed(&rx, i & 1, 16 + lcg_next() % 60, 0)) frames++;
    }
    CHECK(frames == 0, "ERT SCM decoded %d frames from random pulses", frames);
}

// ---------------------------------------------------------------------------
// Weather sensors
// ---------------------------------------------------------------------------

typedef bool (*WeatherFeed)(WeatherReceiver* rx, bool level, uint32_t duration);

static void run_weather(
    const char* fixture,
    const char* name,
    WeatherFeed feed,
    Outputs* outputs,
    int capture_bias) {
    memset(outputs, 0, sizeof(*outputs));
    PulseList list = load_pulses(fixture);
    WeatherReceiver rx;
    weather_receiver_reset(&rx);
    char text[200];
    for(size_t i = 0; i < list.count; i++) {
        uint32_t duration = capture_model(&list.pulses[i], capture_bias);
        if(feed(&rx, list.pulses[i].level != 0, duration)) {
            size_t length = weather_reading_format(name, &rx.reading, text, sizeof(text));
            CHECK(length == strlen(text) && length <= 70, "%s: text length", fixture);
            outputs_add(outputs, text);
        }
    }
    free(list.pulses);
}

static void test_weather_noise(const char* name, WeatherFeed feed) {
    WeatherReceiver rx;
    weather_receiver_reset(&rx);
    int frames = 0;
    for(int i = 0; i < 3000000; i++) {
        if(feed(&rx, i & 1, 100 + lcg_next() % 1000)) frames++;
    }
    // Pulse-position sensors: long gaps
    for(int i = 0; i < 3000000; i++) {
        if(feed(&rx, i & 1, (i & 1) ? 300 + lcg_next() % 400 : 1000 + lcg_next() % 9000)) frames++;
    }
    CHECK(frames == 0, "%s decoded %d frames from random pulses", name, frames);
}

static void test_weather(void) {
    Outputs outputs;

    // A 606TX frame as rtl_433 dumped it:
    // rtl_433_tests/tests/acurite/Acurite_606TX/acrutite-temp-model-00606TX.txt
    //   [01] {32} 74 01 20 3c : 01110100 00000001 00100000 00111100
    // id 0x74, temperature 0x120 = 28.8 C, last byte = the digest.
    {
        static const uint8_t frame[4] = {0x74, 0x01, 0x20, 0x3C};
        WeatherReading reading;
        memset(&reading, 0, sizeof(reading));
        CHECK(
            weather_lfsr_digest8(frame, 3, 0x98, 0xF1) == 0x3C,
            "lfsr_digest8 of the dumped 606TX frame is 0x%02X",
            weather_lfsr_digest8(frame, 3, 0x98, 0xF1));
        CHECK(acurite_606tx_parse(frame, &reading), "dumped 606TX frame must parse");
        CHECK(
            reading.id == 0x74 && reading.temperature_dc == 288 && reading.channel == 1 &&
                !reading.battery_ok && reading.humidity == WEATHER_NO_HUMIDITY,
            "fields of the dumped 606TX frame");
        // One wrong bit anywhere is refused
        int accepted = 0;
        for(int bit = 0; bit < 32; bit++) {
            uint8_t bad[4];
            memcpy(bad, frame, sizeof(bad));
            bad[bit / 8] ^= (uint8_t)(0x80 >> (bit % 8));
            if(acurite_606tx_parse(bad, &reading)) accepted++;
        }
        CHECK(accepted == 0, "%d corrupted 606TX frames accepted", accepted);
    }

    for(int bias = 0; bias <= 16; bias += 16) {
        {
            static const char* const expected[] = {
                "Acurite-592TXR\nId:2F15\nCh:3\nTemp:26.7C\nHum:74%\nBatt:1",
                "Acurite-592TXR\nId:2F15\nCh:3\nTemp:26.7C\nHum:74%\nBatt:1",
                "Acurite-592TXR\nId:2F15\nCh:3\nTemp:26.7C\nHum:74%\nBatt:1"};
            run_weather(
                "acurite_592txr_003.pulses", "Acurite-592TXR", acurite_592txr_feed, &outputs, bias);
            expect_outputs("Acurite 592TXR 003", &outputs, expected, 3);
        }
        {
            static const char* const expected[] = {
                "Acurite-592TXR\nId:269C\nCh:2\nTemp:22.8C\nHum:66%\nBatt:0",
                "Acurite-592TXR\nId:269C\nCh:2\nTemp:22.8C\nHum:66%\nBatt:0",
                "Acurite-592TXR\nId:2F15\nCh:3\nTemp:21.0C\nHum:73%\nBatt:1",
                "Acurite-592TXR\nId:2F15\nCh:3\nTemp:21.0C\nHum:73%\nBatt:1"};
            run_weather(
                "acurite_592txr_low_batt.pulses",
                "Acurite-592TXR",
                acurite_592txr_feed,
                &outputs,
                bias);
            expect_outputs("Acurite 592TXR low battery", &outputs, expected, 4);
        }
        {
            static const char* const line = "Acurite-606TX\nId:A3\nCh:1\nTemp:10.1C\nBatt:1";
            const char* expected[6] = {line, line, line, line, line, line};
            run_weather(
                "acurite_606tx_g001.pulses", "Acurite-606TX", acurite_606tx_feed, &outputs, bias);
            expect_outputs("Acurite 606TX g001", &outputs, expected, 6);
        }
        {
            static const char* const line = "Acurite-606TX\nId:A3\nCh:1\nTemp:-4.0C\nBatt:1";
            const char* expected[6] = {line, line, line, line, line, line};
            run_weather(
                "acurite_606tx_g006.pulses", "Acurite-606TX", acurite_606tx_feed, &outputs, bias);
            expect_outputs("Acurite 606TX g006", &outputs, expected, 6);
        }
        {
            static const char* const line =
                "LaCrosse-TX141THBv2\nId:43\nCh:0\nTemp:9.3C\nHum:73%\nBatt:1";
            const char* expected[12];
            for(int i = 0; i < 12; i++) expected[i] = line;
            run_weather(
                "lacrosse_tx141thbv2_g001.pulses",
                "LaCrosse-TX141THBv2",
                lacrosse_tx141thbv2_feed,
                &outputs,
                bias);
            expect_outputs("LaCrosse TX141TH-Bv2 g001", &outputs, expected, 12);
        }
    }

    // A decoder must not answer to another sensor's signal
    run_weather("acurite_592txr_003.pulses", "x", acurite_606tx_feed, &outputs, 0);
    expect_outputs("606TX decoder on a 592TXR signal", &outputs, NULL, 0);
    run_weather("acurite_592txr_003.pulses", "x", lacrosse_tx141thbv2_feed, &outputs, 0);
    expect_outputs("TX141TH decoder on a 592TXR signal", &outputs, NULL, 0);
    run_weather("lacrosse_tx141thbv2_g001.pulses", "x", acurite_592txr_feed, &outputs, 0);
    expect_outputs("592TXR decoder on a TX141TH signal", &outputs, NULL, 0);
    run_weather("acurite_606tx_g001.pulses", "x", acurite_592txr_feed, &outputs, 0);
    expect_outputs("592TXR decoder on a 606TX signal", &outputs, NULL, 0);

    // Text details: negative fraction, no humidity
    {
        WeatherReading reading = {
            .id = 0x1,
            .temperature_dc = -4,
            .channel = 2,
            .humidity = WEATHER_NO_HUMIDITY,
            .battery_ok = false};
        char text[80];
        weather_reading_format("Acurite-606TX", &reading, text, sizeof(text));
        CHECK(
            strcmp(text, "Acurite-606TX\nId:1\nCh:2\nTemp:-0.4C\nBatt:0") == 0,
            "text of -0.4 C is\n%s",
            text);
    }

    test_weather_noise("Acurite 592TXR", acurite_592txr_feed);
    test_weather_noise("Acurite 606TX", acurite_606tx_feed);
    test_weather_noise("LaCrosse TX141TH-Bv2", lacrosse_tx141thbv2_feed);
}

// ---------------------------------------------------------------------------
// Honeywell 5800 / 2GIG alarm sensors
// ---------------------------------------------------------------------------

static void run_honeywell(const char* fixture, Outputs* outputs, int capture_bias) {
    memset(outputs, 0, sizeof(*outputs));
    PulseList list = load_pulses(fixture);
    Honeywell5800Receiver rx;
    honeywell5800_receiver_reset(&rx);
    char text[200];
    for(size_t i = 0; i < list.count; i++) {
        uint32_t duration = capture_model(&list.pulses[i], capture_bias);
        if(honeywell5800_receiver_feed(&rx, list.pulses[i].level != 0, duration)) {
            size_t length = honeywell5800_frame_format(&rx.frame, text, sizeof(text));
            CHECK(length == strlen(text) && length <= 90, "%s: text length", fixture);
            outputs_add(outputs, text);
        }
    }
    free(list.pulses);
}

static void test_honeywell(void) {
    Outputs outputs;
    for(int bias = 0; bias <= 16; bias += 16) {
        {
            // Honeywell 5811, CRC polynomial 0x8005
            static const char* const line =
                "Honeywell-5800\nId:AA99B\nCh:8\nEvent:C0\nOpen:1\nTamper:1\nAlarm:0\nBatt:1\n"
                "Heartbeat:0";
            const char* expected[6] = {line, line, line, line, line, line};
            run_honeywell("honeywell5800_001.pulses", &outputs, bias);
            expect_outputs("Honeywell 5811", &outputs, expected, 6);
        }
        {
            // 2GIG DW10 (channel 0xA), CRC polynomial 0x8050
            static const char* const line =
                "Honeywell-5800\nId:120D6\nCh:10\nEvent:A0\nOpen:1\nTamper:0\nAlarm:0\nBatt:1\n"
                "Heartbeat:0";
            const char* expected[6] = {line, line, line, line, line, line};
            run_honeywell("honeywell5800_2gig_g001.pulses", &outputs, bias);
            expect_outputs("2GIG DW10", &outputs, expected, 6);
        }
    }

    // The packet of the first recording, bit by bit: any single error is refused
    {
        uint8_t packet[6] = {0x8A, 0xA9, 0x9B, 0xC0, 0, 0};
        uint16_t crc = honeywell5800_crc16(packet, 4, 0x8005);
        packet[4] = (uint8_t)(crc >> 8);
        packet[5] = (uint8_t)crc;
        Honeywell5800Frame frame;
        CHECK(honeywell5800_parse(packet, &frame), "rebuilt Honeywell packet must parse");
        CHECK(frame.id == 0xAA99B && frame.channel == 8 && frame.event == 0xC0, "its fields");
        int accepted = 0;
        for(int bit = 0; bit < 48; bit++) {
            packet[bit / 8] ^= (uint8_t)(0x80 >> (bit % 8));
            if(honeywell5800_parse(packet, &frame)) accepted++;
            packet[bit / 8] ^= (uint8_t)(0x80 >> (bit % 8));
        }
        CHECK(accepted == 0, "%d corrupted Honeywell packets accepted", accepted);
    }

    // Other signals and noise
    run_honeywell("acurite_592txr_003.pulses", &outputs, 0);
    expect_outputs("Honeywell decoder on a 592TXR signal", &outputs, NULL, 0);
    run_honeywell("lacrosse_tx141thbv2_g001.pulses", &outputs, 0);
    expect_outputs("Honeywell decoder on a TX141TH signal", &outputs, NULL, 0);

    Honeywell5800Receiver rx;
    honeywell5800_receiver_reset(&rx);
    int frames = 0;
    for(int i = 0; i < 5000000; i++) {
        if(honeywell5800_receiver_feed(&rx, i & 1, 70 + lcg_next() % 320)) frames++;
    }
    CHECK(frames == 0, "Honeywell decoded %d packets from random pulses", frames);
}

// ---------------------------------------------------------------------------

int main(int argc, char** argv) {
    if(argc > 1) fixture_dir = argv[1];

    test_pocsag_codewords();
    test_pocsag();
    test_pocsag_noise();
    test_ert_scm();
    test_weather();
    test_honeywell();

    printf(
        "sizeof: PocsagReceiver %u, ErtScmReceiver %u, WeatherReceiver %u, "
        "Honeywell5800Receiver %u bytes\n",
        (unsigned)sizeof(PocsagReceiver),
        (unsigned)sizeof(ErtScmReceiver),
        (unsigned)sizeof(WeatherReceiver),
        (unsigned)sizeof(Honeywell5800Receiver));
    printf("%d checks, %d failures\n", checks, failures);
    return failures ? 1 : 0;
}
