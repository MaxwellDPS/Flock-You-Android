/**
 * Golden Sub-GHz frames: the bytes the real serializers (protocol/proto_serialize.c)
 * produce for fixed field values, compared byte for byte with the golden file the app's
 * Kotlin parser is tested against (app/src/test/resources/flipper/subghz_golden_frames.txt,
 * read by SubGhzGoldenFramesTest). So the firmware writer and the app reader are both tested
 * against the same bytes, not each against its own hand-built frames.
 *
 *   test_golden_frames <golden file>            compare (prints "0 failures" when equal)
 *   test_golden_frames --write <golden file>    rewrite the golden file from the serializers
 *
 * After a deliberate wire change: run with --write, then update SubGhzGoldenFramesTest if the
 * field values below changed. The values are chosen so that a byte-order, offset or sign
 * mistake on either side changes a field: non-zero multi-byte fields, negative RSSI.
 *
 * The packed structs are copied with memcpy, so the wire bytes are the host's byte order;
 * the Flipper (Cortex-M4) is little-endian, and the test refuses a big-endian host.
 */

#include "flock_protocol.h"

#include <stdio.h>
#include <string.h>

static int failures = 0;

#define CHECK(cond, what)                                        \
    do {                                                         \
        if (!(cond)) {                                           \
            printf("FAIL %s:%d %s\n", __FILE__, __LINE__, what); \
            failures++;                                          \
        }                                                        \
    } while (0)

// SubGhzSignalType (scanners/subghz/subghz_scanner.h), as sent in the signal-type tail
#define SIGNAL_REMOTE 1
#define SIGNAL_REPLAY 4
#define SIGNAL_JAMMING 5

// SUBGHZ_IDENTITY_FLAG_* (scanners/subghz/subghz_identity.h)
#define IDENTITY_FLAG_PRESENT 0x01
#define IDENTITY_FLAG_FIX 0x04
#define IDENTITY_FLAG_ROLLING 0x20

// SubGhzProtocolId (scanners/subghz/subghz_scanner.h)
#define PROTO_KEELOQ 1
#define PROTO_PRINCETON 2

static const char* const GOLDEN_HEADER =
    "# Golden Sub-GHz frames of the Flock Bridge firmware: one frame per line, \"<name> <hex bytes>\".\n"
    "# Written by the firmware's real serializers (flipper_app/flock_bridge/protocol/proto_serialize.c)\n"
    "# from the values set in flipper_app/flock_bridge/tests/unit/test_golden_frames.c.\n"
    "# Do not edit by hand. Regenerate from the repository root with\n"
    "#   cc -std=c11 -Iflipper_app/flock_bridge/protocol -o golden_frames \\\n"
    "#     flipper_app/flock_bridge/tests/unit/test_golden_frames.c \\\n"
    "#     flipper_app/flock_bridge/protocol/proto_serialize.c\n"
    "#   ./golden_frames --write app/src/test/resources/flipper/subghz_golden_frames.txt\n"
    "# Checked on both sides: tests/unit/test_golden_frames.py (firmware; the C serializers must\n"
    "# produce these bytes) and SubGhzGoldenFramesTest (app; the Kotlin parser must read back the\n"
    "# values the C test put in).\n";

#define FRAME_COUNT 7

typedef struct {
    const char* name;
    uint8_t bytes[FLOCK_MAX_MESSAGE_SIZE];
    size_t length;
    int seen;
} GoldenFrame;

static GoldenFrame frames[FRAME_COUNT];

static void set_name(char* dst, size_t size, const char* name) {
    size_t n = strlen(name);
    if (n > size - 1) n = size - 1;
    memset(dst, 0, size);
    memcpy(dst, name, n);
}

static FlockSubGhzDetection princeton_remote(void) {
    FlockSubGhzDetection d;
    memset(&d, 0, sizeof(d));
    d.frequency = 433920000;
    d.rssi = -67;
    d.modulation = ModulationOOK;
    d.duration_ms = 180;
    d.bandwidth = 650000; // never measured by the firmware; non-zero here to pin the offset
    d.protocol_id = PROTO_PRINCETON;
    set_name(d.protocol_name, sizeof(d.protocol_name), "Princeton");
    return d;
}

static FlockSubGhzDetection jamming_carrier(void) {
    // As subghz_decoder.c reports a held carrier
    FlockSubGhzDetection d;
    memset(&d, 0, sizeof(d));
    d.frequency = 315000000;
    d.rssi = -42;
    d.modulation = ModulationUnknown;
    d.duration_ms = 1500;
    d.bandwidth = 0;
    d.protocol_id = 0;
    set_name(d.protocol_name, sizeof(d.protocol_name), "JAMMING");
    return d;
}

static FlockSubGhzDetection keeloq_remote(void) {
    FlockSubGhzDetection d;
    memset(&d, 0, sizeof(d));
    d.frequency = 433920000;
    d.rssi = -58;
    d.modulation = ModulationOOK;
    d.duration_ms = 0;
    d.bandwidth = 0;
    d.protocol_id = PROTO_KEELOQ;
    set_name(d.protocol_name, sizeof(d.protocol_name), "KeeLoq");
    return d;
}

static FlockSubGhzScanStatus scan_status(void) {
    FlockSubGhzScanStatus s;
    memset(&s, 0, sizeof(s));
    s.timestamp = 3600;
    s.current_frequency = 868350000;
    s.current_preset = 2;
    s.frequency_index = 3;
    s.total_frequencies = 10;
    s.scan_active = 1;
    s.decode_in_progress = 0;
    s.jamming_detected = 1;
    s.current_rssi = -71;
    s.reserved = 0;
    s.hop_count = 74565;
    s.detection_count = 42;
    s.dwell_time_ms = 250;
    return s;
}

static void build_frames(void) {
    GoldenFrame* f = frames;

    // a. Batch result, two records. This serializer writes no signal-type tail.
    {
        static FlockSubGhzScanResult result; // ~480 bytes, off the stack
        memset(&result, 0, sizeof(result));
        result.timestamp = 74565;
        result.frequency_start = 315000000;
        result.frequency_end = 433920000;
        result.detection_count = 2;
        result.detections[0] = princeton_remote();
        result.detections[1] = jamming_carrier();
        f->name = "result_two_records";
        f->length = flock_protocol_serialize_subghz_result(&result, f->bytes, sizeof(f->bytes));
        f++;
    }

    // b. Single record, REPLAY, with identity tail (rolling code, from the fixed part)
    {
        FlockSubGhzDetection d = keeloq_remote();
        FlockSubGhzIdentity identity;
        memset(&identity, 0, sizeof(identity));
        identity.flags = IDENTITY_FLAG_PRESENT | IDENTITY_FLAG_FIX | IDENTITY_FLAG_ROLLING;
        identity.hash = UINT64_C(0xF1E2D3C4B5A69788);
        f->name = "single_identity";
        f->length = flock_protocol_serialize_single_subghz(
            123456, &d, SIGNAL_REPLAY, &identity, f->bytes, sizeof(f->bytes));
        f++;
    }

    // c. Same record without identity
    {
        FlockSubGhzDetection d = keeloq_remote();
        f->name = "single_no_identity";
        f->length = flock_protocol_serialize_single_subghz(
            123456, &d, SIGNAL_REPLAY, NULL, f->bytes, sizeof(f->bytes));
        f++;
    }

    // Rolling-code frame with nothing stable to hash: the tail carries only the
    // ROLLING flag (no PRESENT bit, hash 0)
    {
        FlockSubGhzDetection d;
        memset(&d, 0, sizeof(d));
        d.frequency = 433420000;
        d.rssi = -73;
        d.modulation = ModulationOOK;
        d.protocol_id = 0; // a dynamic decoder outside the numbered table
        set_name(d.protocol_name, sizeof(d.protocol_name), "Somfy Telis");
        FlockSubGhzIdentity identity;
        memset(&identity, 0, sizeof(identity));
        identity.flags = IDENTITY_FLAG_ROLLING;
        identity.hash = 0;
        f->name = "single_rolling_only";
        f->length = flock_protocol_serialize_single_subghz(
            4242, &d, SIGNAL_REMOTE, &identity, f->bytes, sizeof(f->bytes));
        f++;
    }

    // Single JAMMING record, as the scanner sends it (no identity)
    {
        FlockSubGhzDetection d = jamming_carrier();
        f->name = "single_jamming";
        f->length = flock_protocol_serialize_single_subghz(
            98765, &d, SIGNAL_JAMMING, NULL, f->bytes, sizeof(f->bytes));
        f++;
    }

    // d. Scan status with the floor tail
    {
        FlockSubGhzScanStatus s = scan_status();
        FlockSubGhzFloor floor;
        memset(&floor, 0, sizeof(floor));
        floor.frequency = 433920000;
        floor.floor_dbm = -97;
        floor.samples = 20;
        floor.decodes = 3;
        floor.preset = 1;
        f->name = "status_floor";
        f->length = flock_protocol_serialize_subghz_status_with_floor(
            &s, &floor, f->bytes, sizeof(f->bytes));
        f++;
    }

    // Scan status without a floor (heartbeat status)
    {
        FlockSubGhzScanStatus s = scan_status();
        f->name = "status_no_floor";
        f->length = flock_protocol_serialize_subghz_status_with_floor(
            &s, NULL, f->bytes, sizeof(f->bytes));
        f++;
    }

    CHECK(f == frames + FRAME_COUNT, "FRAME_COUNT matches the frames built");
    for (int i = 0; i < FRAME_COUNT; i++) {
        if (frames[i].length == 0) {
            printf("FAIL serializer returned 0 for %s\n", frames[i].name);
            failures++;
        }
    }
}

static int hex_value(char c) {
    if (c >= '0' && c <= '9') return c - '0';
    if (c >= 'a' && c <= 'f') return c - 'a' + 10;
    if (c >= 'A' && c <= 'F') return c - 'A' + 10;
    return -1;
}

static void print_hex(FILE* out, const uint8_t* bytes, size_t length) {
    for (size_t i = 0; i < length; i++) fprintf(out, "%02x", bytes[i]);
}

static int write_golden(const char* path) {
    FILE* out = fopen(path, "w");
    if (!out) {
        printf("FAIL cannot write %s\n", path);
        return 1;
    }
    fputs(GOLDEN_HEADER, out);
    for (int i = 0; i < FRAME_COUNT; i++) {
        fprintf(out, "%s ", frames[i].name);
        print_hex(out, frames[i].bytes, frames[i].length);
        fputc('\n', out);
    }
    fclose(out);
    printf("wrote %d frames to %s\n", FRAME_COUNT, path);
    return 0;
}

static void check_line(char* line, int line_number) {
    char* space = strchr(line, ' ');
    if (!space) {
        printf("FAIL line %d: no \"<name> <hex>\"\n", line_number);
        failures++;
        return;
    }
    *space = '\0';
    const char* name = line;
    const char* hex = space + 1;

    GoldenFrame* frame = NULL;
    for (int i = 0; i < FRAME_COUNT; i++) {
        if (strcmp(frames[i].name, name) == 0) frame = &frames[i];
    }
    if (!frame) {
        printf("FAIL line %d: unknown frame %s\n", line_number, name);
        failures++;
        return;
    }
    if (frame->seen) {
        printf("FAIL line %d: frame %s listed twice\n", line_number, name);
        failures++;
        return;
    }
    frame->seen = 1;

    size_t hex_length = strlen(hex);
    int equal = (hex_length == frame->length * 2);
    for (size_t i = 0; equal && i < frame->length; i++) {
        int hi = hex_value(hex[2 * i]);
        int lo = hex_value(hex[2 * i + 1]);
        if (hi < 0 || lo < 0 || (uint8_t)(hi * 16 + lo) != frame->bytes[i]) equal = 0;
    }
    if (!equal) {
        printf("FAIL %s differs from the golden file\n  golden:     %s\n  serializer: ", name, hex);
        print_hex(stdout, frame->bytes, frame->length);
        printf("\n");
        failures++;
    }
}

static void check_golden(const char* path) {
    FILE* in = fopen(path, "r");
    if (!in) {
        printf("FAIL cannot read %s\n", path);
        failures++;
        return;
    }
    char line[2048];
    int line_number = 0;
    while (fgets(line, sizeof(line), in)) {
        line_number++;
        size_t n = strlen(line);
        while (n > 0 && (line[n - 1] == '\n' || line[n - 1] == '\r' || line[n - 1] == ' ')) {
            line[--n] = '\0';
        }
        if (n == 0 || line[0] == '#') continue;
        check_line(line, line_number);
    }
    fclose(in);

    for (int i = 0; i < FRAME_COUNT; i++) {
        if (!frames[i].seen) {
            printf("FAIL frame %s missing from the golden file\n", frames[i].name);
            failures++;
        }
    }
}

int main(int argc, char** argv) {
    int write_mode = argc == 3 && strcmp(argv[1], "--write") == 0;
    if (!(argc == 2 || write_mode)) {
        printf("usage: %s [--write] <golden file>\n", argv[0]);
        return 2;
    }

    const uint16_t one = 1;
    if (*(const uint8_t*)&one != 1) {
        printf("FAIL big-endian host: the packed structs would not match the Flipper's bytes\n");
        return 1;
    }

    CHECK(sizeof(FlockSubGhzDetection) == 29, "FlockSubGhzDetection is 29 bytes");
    CHECK(sizeof(FlockSubGhzScanStatus) == 28, "FlockSubGhzScanStatus is 28 bytes");

    build_frames();

    if (write_mode) {
        if (failures) {
            printf("%d failures, golden file not written\n", failures);
            return 1;
        }
        return write_golden(argv[2]);
    }

    check_golden(argv[1]);
    printf("%d failures\n", failures);
    return failures ? 1 : 0;
}
