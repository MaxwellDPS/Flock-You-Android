/**
 * MagSpoof Probe
 *
 * Magnetic stripe emulation for magstripe reader research.
 */

#include "../probes.h"
#include <furi.h>
#include <furi_hal_gpio.h>

#define TAG "ProbeMagSpoof"

// Bit cell half-period (~450 bit/s), same for both tracks
#define MAGSPOOF_HALF_PERIOD_US 1111
#define MAGSPOOF_LEADING_ZEROS  25
#define MAGSPOOF_TRAILING_ZEROS 25

typedef struct {
    bool level;  // current coil drive level
    bool cancelled;
    FlockBridgeApp* app;
} MagSpoofCoil;

// F2F (Aiken biphase): a flux transition at the start of every bit cell, and
// an extra transition in the middle of the cell for a 1.
static void magspoof_bit(MagSpoofCoil* coil, uint8_t bit) {
    if (coil->cancelled) return;
    coil->cancelled = probe_runtime_cancel_requested(coil->app);
    if (coil->cancelled) return;
    coil->level = !coil->level;
    furi_hal_gpio_write(&gpio_ext_pc3, coil->level);
    furi_delay_us(MAGSPOOF_HALF_PERIOD_US);
    if (bit) {
        coil->level = !coil->level;
        furi_hal_gpio_write(&gpio_ext_pc3, coil->level);
    }
    furi_delay_us(MAGSPOOF_HALF_PERIOD_US);
}

// Send one character: `data_bits` bits LSB first, then odd parity
static void magspoof_char(MagSpoofCoil* coil, uint8_t value, uint8_t data_bits) {
    uint8_t parity = 1;
    for (uint8_t b = 0; b < data_bits; b++) {
        uint8_t bit = (value >> b) & 1;
        magspoof_bit(coil, bit);
        parity ^= bit;
    }
    magspoof_bit(coil, parity);
}

// Strip optional start/end sentinels the caller may have included.
static void magspoof_trim(const char** data, uint8_t* len, char start, char end) {
    if (*len > 0 && (*data)[0] == start) {
        (*data)++;
        (*len)--;
    }
    if (*len > 0 && (*data)[*len - 1] == end) {
        (*len)--;
    }
}

// Validate characters for a track: value = ch - base must fit in data_bits
static bool magspoof_valid(const char* data, uint8_t len, uint8_t base, uint8_t data_bits) {
    for (uint8_t i = 0; i < len; i++) {
        uint8_t ch = (uint8_t)data[i];
        if (ch < base || (uint8_t)(ch - base) >= (1U << data_bits)) return false;
    }
    return true;
}

// Send a complete track: zeros, start sentinel, data, end sentinel, LRC, zeros
static void magspoof_track(
    MagSpoofCoil* coil,
    const char* data,
    uint8_t len,
    uint8_t base,
    uint8_t data_bits,
    uint8_t start_sentinel,
    uint8_t end_sentinel) {

    uint8_t mask = (uint8_t)((1U << data_bits) - 1);
    uint8_t lrc = 0;

    for (int i = 0; i < MAGSPOOF_LEADING_ZEROS; i++) magspoof_bit(coil, 0);

    magspoof_char(coil, start_sentinel, data_bits);
    lrc ^= start_sentinel;

    for (uint8_t i = 0; i < len; i++) {
        uint8_t value = (uint8_t)((uint8_t)data[i] - base) & mask;
        magspoof_char(coil, value, data_bits);
        lrc ^= value;
    }

    magspoof_char(coil, end_sentinel, data_bits);
    lrc ^= end_sentinel;

    // Longitudinal redundancy check (XOR of data bits, own odd parity)
    magspoof_char(coil, lrc & mask, data_bits);

    for (int i = 0; i < MAGSPOOF_TRAILING_ZEROS; i++) magspoof_bit(coil, 0);
}

void handle_magspoof_tx(FlockBridgeApp* app, const uint8_t* buffer, size_t length) {
    // Authorisation gate: refuse before parsing unless armed on the Flipper
    if (!flock_probe_check_armed(app)) return;

    notification_message(app->notifications, &sequence_blink_magenta_10);
    notification_message(app->notifications, &sequence_blink_magenta_10);

    FlockMagSpoofPayload mag_payload;
    if (!flock_protocol_parse_magspoof(buffer, length, &mag_payload)) {
        flock_probe_send_error(app, FLOCK_ERR_INVALID_PARAM, "Invalid MagSpoof parameters");
        return;
    }

    FURI_LOG_I(TAG, "MagSpoof TX: T1=%u bytes, T2=%u bytes", mag_payload.track1_len, mag_payload.track2_len);

    if ((mag_payload.track1_len == 0 && mag_payload.track2_len == 0) ||
        mag_payload.track1_len > 79 || mag_payload.track2_len > 40) {
        flock_probe_send_error(app, FLOCK_ERR_INVALID_PARAM, "MagSpoof track data invalid");
        return;
    }

    // Track 1: 6-bit chars (0x20-0x5F), sentinels '%' / '?'
    // Track 2: 4-bit chars (0x30-0x3F), sentinels ';' / '?'
    const char* t1 = mag_payload.track1;
    uint8_t t1_len = mag_payload.track1_len;
    const char* t2 = mag_payload.track2;
    uint8_t t2_len = mag_payload.track2_len;
    magspoof_trim(&t1, &t1_len, '%', '?');
    magspoof_trim(&t2, &t2_len, ';', '?');

    if (!magspoof_valid(t1, t1_len, 0x20, 6) || !magspoof_valid(t2, t2_len, 0x30, 4)) {
        flock_probe_send_error(app, FLOCK_ERR_INVALID_PARAM, "MagSpoof track has invalid characters");
        return;
    }
    if (t1_len == 0 && t2_len == 0) {
        flock_probe_send_error(app, FLOCK_ERR_INVALID_PARAM, "MagSpoof track data empty");
        return;
    }

    // Configure coil driver GPIO
    furi_hal_gpio_init(&gpio_ext_pc3, GpioModeOutputPushPull, GpioPullNo, GpioSpeedVeryHigh);
    furi_hal_gpio_write(&gpio_ext_pc3, false);
    MagSpoofCoil coil = {.level = false, .cancelled = false, .app = app};
    FURI_LOG_I(TAG, "MagSpoof: starting transmission");

    if (t1_len > 0) {
        magspoof_track(&coil, t1, t1_len, 0x20, 6, '%' - 0x20, '?' - 0x20);
    }
    if (t2_len > 0) {
        magspoof_track(&coil, t2, t2_len, 0x30, 4, ';' - 0x30, '?' - 0x30);
    }

    // Reset GPIO
    furi_hal_gpio_write(&gpio_ext_pc3, false);
    furi_hal_gpio_init(&gpio_ext_pc3, GpioModeAnalog, GpioPullNo, GpioSpeedLow);
    FURI_LOG_I(TAG, "MagSpoof TX complete");

    flock_probe_send_ok(app);
}
