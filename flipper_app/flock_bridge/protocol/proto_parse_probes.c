/**
 * Protocol Parsing - Hardware Active Probe Commands
 *
 * Parses hardware probe TX commands from wire format.
 * Includes: LF, IR, Zigbee, GPIO, SubGHz Replay, Wiegand, MagSpoof, iButton, NRF24
 *
 * Wireless probes (WiFi, BLE) are in proto_parse.c
 */

#include "flock_protocol.h"
#include <string.h>

#define HEADER_SIZE FLOCK_HEADER_SIZE

// ============================================================================
// Active Probe Parsing - LF, IR
// ============================================================================

bool flock_protocol_parse_lf_probe(
    const uint8_t* buffer,
    size_t length,
    FlockLfProbePayload* payload) {

    FlockMessageHeader header;
    if (!flock_protocol_parse_header(buffer, length, &header)) {
        return false;
    }
    // Never read past this frame: bound inner lengths by payload_length too
    length = flock_protocol_frame_length(&header, length);

    if (header.type != FlockMsgTypeLfProbeTx || header.payload_length < 2) {
        return false;
    }

    if (length < HEADER_SIZE + 2) {
        return false;
    }

    const uint8_t* p = buffer + HEADER_SIZE;
    payload->duration_ms = (uint16_t)p[0] | ((uint16_t)p[1] << 8);

    // Range (100-5000 ms) is checked by the handler, which rejects rather than
    // changing the value: a probe never runs longer than what was asked for.

    return true;
}

bool flock_protocol_parse_lf_probe_v2(
    const uint8_t* buffer,
    size_t length,
    FlockLfProbeV2Payload* payload) {
    if (!buffer || !payload) return false;
    FlockMessageHeader header;
    if (!flock_protocol_parse_header(buffer, length, &header)) return false;
    if (header.type != FlockMsgTypeLfProbeTx || header.payload_length != 8 ||
        length != HEADER_SIZE + 8 ||
        flock_protocol_frame_length(&header, length) != HEADER_SIZE + 8) return false;

    const uint8_t* p = buffer + HEADER_SIZE;
    payload->duration_ms = (uint16_t)p[0] | ((uint16_t)p[1] << 8);
    payload->pre_listen_ms_per_frequency = (uint16_t)p[2] | ((uint16_t)p[3] << 8);
    payload->post_listen_ms_per_frequency = (uint16_t)p[4] | ((uint16_t)p[5] << 8);
    payload->frequency_mask = p[6];
    payload->wake_profile = p[7];

    if (payload->duration_ms < 100 || payload->duration_ms > 5000 ||
        payload->pre_listen_ms_per_frequency > 1000 ||
        payload->post_listen_ms_per_frequency > 2000 ||
        (payload->frequency_mask & ~(FLOCK_TIRE_FREQUENCY_315 | FLOCK_TIRE_FREQUENCY_433_92)) != 0 ||
        payload->wake_profile != FLOCK_TIRE_WAKE_CONTINUOUS_UNMODULATED_125KHZ) return false;

    const uint8_t frequency_count =
        ((payload->frequency_mask & FLOCK_TIRE_FREQUENCY_315) ? 1U : 0U) +
        ((payload->frequency_mask & FLOCK_TIRE_FREQUENCY_433_92) ? 1U : 0U);
    const uint32_t schedule_ms = (uint32_t)payload->duration_ms +
        (uint32_t)frequency_count *
            ((uint32_t)payload->pre_listen_ms_per_frequency +
             (uint32_t)payload->post_listen_ms_per_frequency);
    return schedule_ms <= 8000;
}

bool flock_protocol_parse_ir_strobe(
    const uint8_t* buffer,
    size_t length,
    FlockIrStrobePayload* payload) {

    FlockMessageHeader header;
    if (!flock_protocol_parse_header(buffer, length, &header)) {
        return false;
    }
    // Never read past this frame: bound inner lengths by payload_length too
    length = flock_protocol_frame_length(&header, length);

    if (header.type != FlockMsgTypeIrStrobeTx || header.payload_length < 5) {
        return false;
    }

    if (length < HEADER_SIZE + 5) {
        return false;
    }

    const uint8_t* p = buffer + HEADER_SIZE;
    payload->frequency_hz = (uint16_t)p[0] | ((uint16_t)p[1] << 8);
    payload->duty_cycle = p[2];
    payload->duration_ms = (uint16_t)p[3] | ((uint16_t)p[4] << 8);

    // Ranges are checked by the handler, which rejects out-of-range values
    // instead of replacing them.

    return true;
}

// ============================================================================
// Active Probe Parsing - Zigbee
// ============================================================================

bool flock_protocol_parse_zigbee_beacon(
    const uint8_t* buffer,
    size_t length,
    FlockZigbeeBeaconPayload* payload) {

    FlockMessageHeader header;
    if (!flock_protocol_parse_header(buffer, length, &header)) {
        return false;
    }
    // Never read past this frame: bound inner lengths by payload_length too
    length = flock_protocol_frame_length(&header, length);

    if (header.type != FlockMsgTypeZigbeeBeaconTx || header.payload_length < 1) {
        return false;
    }

    if (length < HEADER_SIZE + 1) {
        return false;
    }

    payload->channel = buffer[HEADER_SIZE];

    // 0 = hop, or 11-26 for a specific channel. Anything else is refused: the
    // request must not be turned into a different one (it used to become 0).
    if (payload->channel != 0 && (payload->channel < 11 || payload->channel > 26)) {
        return false;
    }

    return true;
}

// ============================================================================
// Active Probe Parsing - GPIO, SubGHz, Wiegand
// ============================================================================

bool flock_protocol_parse_gpio_pulse(
    const uint8_t* buffer,
    size_t length,
    FlockGpioPulsePayload* payload) {

    FlockMessageHeader header;
    if (!flock_protocol_parse_header(buffer, length, &header)) {
        return false;
    }
    // Never read past this frame: bound inner lengths by payload_length too
    length = flock_protocol_frame_length(&header, length);

    if (header.type != FlockMsgTypeGpioPulseTx || header.payload_length < 8) {
        return false;
    }

    if (length < HEADER_SIZE + 8) {
        return false;
    }

    const uint8_t* p = buffer + HEADER_SIZE;
    payload->frequency_hz = (uint32_t)p[0] | ((uint32_t)p[1] << 8) |
                           ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24);
    payload->duration_ms = (uint16_t)p[4] | ((uint16_t)p[5] << 8);
    payload->pulse_count = (uint16_t)p[6] | ((uint16_t)p[7] << 8);

    // Ranges are checked by the handler, which rejects out-of-range values
    // instead of lowering them.

    return true;
}

bool flock_protocol_parse_subghz_replay(
    const uint8_t* buffer,
    size_t length,
    FlockSubGhzReplayPayload* payload) {

    FlockMessageHeader header;
    if (!flock_protocol_parse_header(buffer, length, &header)) {
        return false;
    }
    // Never read past this frame: bound inner lengths by payload_length too
    length = flock_protocol_frame_length(&header, length);

    if (header.type != FlockMsgTypeSubGhzReplayTx || header.payload_length < 7) {
        return false;
    }

    if (length < HEADER_SIZE + 7) {
        return false;
    }

    const uint8_t* p = buffer + HEADER_SIZE;
    payload->frequency = (uint32_t)p[0] | ((uint32_t)p[1] << 8) |
                        ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24);
    payload->data_len = (uint16_t)p[4] | ((uint16_t)p[5] << 8);
    payload->repeat_count = p[6];

    // Reject rather than cut: a truncated capture is a different signal.
    // repeat_count (1-10) is checked by the handler.
    if (payload->data_len > MAX_REPLAY_DATA_SIZE) {
        return false;
    }

    if (length < (size_t)(HEADER_SIZE + 7 + payload->data_len)) {
        return false;
    }

    memcpy(payload->data, p + 7, payload->data_len);
    return true;
}

bool flock_protocol_parse_wiegand_replay(
    const uint8_t* buffer,
    size_t length,
    FlockWiegandReplayPayload* payload) {

    FlockMessageHeader header;
    if (!flock_protocol_parse_header(buffer, length, &header)) {
        return false;
    }
    // Never read past this frame: bound inner lengths by payload_length too
    length = flock_protocol_frame_length(&header, length);

    if (header.type != FlockMsgTypeWiegandReplayTx || header.payload_length < 9) {
        return false;
    }

    if (length < HEADER_SIZE + 9) {
        return false;
    }

    const uint8_t* p = buffer + HEADER_SIZE;
    payload->facility_code = (uint32_t)p[0] | ((uint32_t)p[1] << 8) |
                            ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24);
    payload->card_number = (uint32_t)p[4] | ((uint32_t)p[5] << 8) |
                          ((uint32_t)p[6] << 16) | ((uint32_t)p[7] << 24);
    payload->bit_length = p[8];

    // bit_length is validated by the handler (unsupported lengths rejected,
    // not silently changed)

    return true;
}

// ============================================================================
// Active Probe Parsing - MagSpoof, iButton, NRF24
// ============================================================================

bool flock_protocol_parse_magspoof(
    const uint8_t* buffer,
    size_t length,
    FlockMagSpoofPayload* payload) {

    FlockMessageHeader header;
    if (!flock_protocol_parse_header(buffer, length, &header)) {
        return false;
    }
    // Never read past this frame: bound inner lengths by payload_length too
    length = flock_protocol_frame_length(&header, length);

    if (header.type != FlockMsgTypeMagSpoofTx || header.payload_length < 2) {
        return false;
    }

    if (length < HEADER_SIZE + 2) {
        return false;
    }

    const uint8_t* p = buffer + HEADER_SIZE;
    payload->track1_len = p[0];
    // Reject rather than clamp: clamping would misalign the track2 length byte
    if (payload->track1_len > 79) return false;

    size_t offset = 1;
    if (length < HEADER_SIZE + offset + payload->track1_len + 1) {
        return false;
    }

    memset(payload->track1, 0, sizeof(payload->track1));
    memcpy(payload->track1, p + offset, payload->track1_len);
    offset += payload->track1_len;

    payload->track2_len = p[offset];
    if (payload->track2_len > 40) return false;
    offset++;

    if (length < HEADER_SIZE + offset + payload->track2_len) {
        return false;
    }

    memset(payload->track2, 0, sizeof(payload->track2));
    memcpy(payload->track2, p + offset, payload->track2_len);

    return true;
}

bool flock_protocol_parse_ibutton(
    const uint8_t* buffer,
    size_t length,
    FlockIButtonPayload* payload) {

    FlockMessageHeader header;
    if (!flock_protocol_parse_header(buffer, length, &header)) {
        return false;
    }
    // Never read past this frame: bound inner lengths by payload_length too
    length = flock_protocol_frame_length(&header, length);

    if (header.type != FlockMsgTypeIButtonEmulate || header.payload_length < 8) {
        return false;
    }

    if (length < HEADER_SIZE + 8) {
        return false;
    }

    memcpy(payload->key_id, buffer + HEADER_SIZE, 8);
    return true;
}

bool flock_protocol_parse_nrf24_inject(
    const uint8_t* buffer,
    size_t length,
    FlockNrf24InjectPayload* payload) {

    FlockMessageHeader header;
    if (!flock_protocol_parse_header(buffer, length, &header)) {
        return false;
    }
    // Never read past this frame: bound inner lengths by payload_length too
    length = flock_protocol_frame_length(&header, length);

    if (header.type != FlockMsgTypeNrf24InjectTx || header.payload_length < 6) {
        return false;
    }

    if (length < HEADER_SIZE + 6) {
        return false;
    }

    const uint8_t* p = buffer + HEADER_SIZE;
    memcpy(payload->address, p, 5);
    payload->keystroke_len = p[5];

    // Over-long input is refused, not truncated: a cut keystroke sequence is a
    // different command from the one that was authorised.
    if (payload->keystroke_len > MAX_KEYSTROKE_SIZE) {
        return false;
    }

    if (length < (size_t)(HEADER_SIZE + 6 + payload->keystroke_len)) {
        return false;
    }

    memcpy(payload->keystrokes, p + 6, payload->keystroke_len);
    return true;
}
