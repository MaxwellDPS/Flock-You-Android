/**
 * nRF24 promiscuous sniffing: finding Enhanced ShockBurst frames in raw bits.
 *
 * Pure logic (C / C++, no Arduino headers) so it can be host-tested
 * (flock_bridge/tests/unit/test_passive_logic.c).
 *
 * Background. The nRF24L01+ only hands over a payload when the configured
 * address was matched on air. Travis Goodspeed, "Promiscuity is the
 * nRF24L01+'s Duty" (2011,
 * http://travisgoodspeed.blogspot.com/2011/02/promiscuity-is-nrf24l01s-duty.html)
 * found that the address-width register accepts the undocumented value 0
 * ("gives a 2 byte match"), and that with the address 0x00AA or 0x0055 and
 * checksums disabled the chip matches on the preamble of any transmitter
 * (preceded by noise that reads as 0x00) and delivers what follows: the real
 * address, the header, the payload and the CRC, along with "a deluge of
 * false-positive packets". Real frames are told from noise "by manually
 * checksumming" - which is what this file does.
 *
 * The same method, with the one-bit realignment used here, is in the public
 * MouseJack scanner for Arduino: insecurityofthings/uC_mousejack, src/main.cpp,
 * scan() (https://github.com/insecurityofthings/uC_mousejack). The code below
 * is written from the frame layout, not copied.
 *
 * Enhanced ShockBurst frame after the preamble (nRF24L01+ Product
 * Specification v1.0, section 7.3 "Enhanced ShockBurst packet format"):
 *   address 5 bytes | packet control field 9 bits (payload length 6, PID 2,
 *   NO_ACK 1) | payload 0-32 bytes | CRC 2 bytes
 * CRC (section 7.3.5): "calculated over the address, Packet Control Field and
 * Payload. [...] The polynomial for 2 byte CRC is X16 + X12 + X5 + 1. Initial
 * value 0xFFFF." Bits go in MSB first, as in crc_update() of the scanner
 * cited above.
 *
 * Because the control field is 9 bits, the payload and CRC are not byte
 * aligned in the captured bytes. A capture holds 32 bytes, so only frames
 * with a payload of up to FLOCK_ESB_MAX_PAYLOAD (23) bytes fit with their CRC.
 *
 * Only 5-byte addresses are searched (what Logitech Unifying and the
 * Microsoft dongles covered by the MouseJack research use).
 */

#ifndef FLOCK_NRF24_ESB_H
#define FLOCK_NRF24_ESB_H

#include <stdbool.h>
#include <stdint.h>
#include <string.h>

#define FLOCK_ESB_CAPTURE_LEN 32
#define FLOCK_ESB_ADDR_LEN 5
// 5 address + 9 bits control + payload + 2 CRC must fit in 32 bytes
#define FLOCK_ESB_MAX_PAYLOAD 23

// Device type / flags of a sniffed device (FLOCK_NRF24_DEVICE_* and
// FLOCK_NRF24_FLAG_* in flock_bridge/protocol/flock_protocol.h)
#define FLOCK_ESB_DEVICE_UNKNOWN 0
#define FLOCK_ESB_DEVICE_LOGITECH 1
#define FLOCK_ESB_DEVICE_MICROSOFT 2
#define FLOCK_ESB_FLAG_UNENCRYPTED_KEYS 0x01

typedef struct {
    uint8_t address[FLOCK_ESB_ADDR_LEN]; // in on-air order (first byte received first)
    uint8_t payload_len;
    uint8_t pid;
    uint8_t no_ack;
    uint8_t payload[FLOCK_ESB_MAX_PAYLOAD];
} FlockEsbFrame;

// CRC-16 (0x1021), fed `bits` bits of `byte` starting at its MSB
static inline uint16_t flock_esb_crc_update(uint16_t crc, uint8_t byte, uint8_t bits) {
    // Only the bits that are fed may enter the register
    byte &= (uint8_t)(0xFF << (8 - bits));
    crc ^= (uint16_t)((uint16_t)byte << 8);
    while (bits--) {
        crc = (crc & 0x8000) ? (uint16_t)((crc << 1) ^ 0x1021) : (uint16_t)(crc << 1);
    }
    return crc;
}

// Addresses made of one repeated noise byte are not devices. Goodspeed (cited
// above): background noise "often includes 0x00, 0xFF, 0xAA, and 0x55".
static inline bool flock_esb_address_plausible(const uint8_t* addr) {
    bool same = true;
    for (int i = 1; i < FLOCK_ESB_ADDR_LEN; i++) {
        if (addr[i] != addr[0]) same = false;
    }
    if (same && (addr[0] == 0x00 || addr[0] == 0xFF || addr[0] == 0xAA || addr[0] == 0x55)) {
        return false;
    }
    return true;
}

// Try to read one frame that starts at bit 0 of buf (FLOCK_ESB_CAPTURE_LEN bytes).
static inline bool flock_esb_parse_aligned(const uint8_t* buf, FlockEsbFrame* out) {
    uint8_t len = buf[5] >> 2;  // top 6 bits of the control field
    if (len > FLOCK_ESB_MAX_PAYLOAD) return false;

    // CRC covers 5 + 1 + len whole bytes and the NO_ACK bit (MSB of the next)
    uint16_t crc = 0xFFFF;
    for (int i = 0; i < 6 + len; i++) crc = flock_esb_crc_update(crc, buf[i], 8);
    crc = flock_esb_crc_update(crc, buf[6 + len], 1);

    // The 16 CRC bits follow, starting at bit 6 of buf[6 + len]
    uint16_t given = (uint16_t)(((uint16_t)buf[6 + len] << 9) |
                                ((uint16_t)buf[7 + len] << 1) |
                                (buf[8 + len] >> 7));
    if (crc != given) return false;
    if (!flock_esb_address_plausible(buf)) return false;

    memcpy(out->address, buf, FLOCK_ESB_ADDR_LEN);
    out->payload_len = len;
    out->pid = buf[5] & 0x03;
    out->no_ack = buf[6] >> 7;
    for (int i = 0; i < len; i++) {
        out->payload[i] = (uint8_t)((buf[6 + i] << 1) | (buf[7 + i] >> 7));
    }
    return true;
}

// Look for a frame in a promiscuous capture.
//
// The chip matched "0x00 0xAA" and delivers what follows. A transmitter sends
// the preamble 10101010 when the first bit of its address is 1 and 01010101
// when it is 0 (Product Specification section 7.3.1):
//   - preamble 10101010: the match ends with the preamble, the capture starts
//     at the first address bit;
//   - preamble 01010101 followed by an address starting with 0: the chip
//     finds its 10101010 one bit later, in the last seven preamble bits plus
//     that first address bit. The capture then starts at the SECOND address
//     bit, and the bit it lacks is known to be 0.
// So the capture is tried as it is, and then shifted right by one bit with a
// 0 moved in (the same two tries as in the scanner cited above, which shifts
// instead of also listening on 0x0055).
static inline bool flock_esb_find_frame(const uint8_t* capture, FlockEsbFrame* out) {
    if (flock_esb_parse_aligned(capture, out)) return true;

    uint8_t shifted[FLOCK_ESB_CAPTURE_LEN];
    shifted[0] = capture[0] >> 1;
    for (int i = 1; i < FLOCK_ESB_CAPTURE_LEN; i++) {
        shifted[i] = (uint8_t)((capture[i - 1] << 7) | (capture[i] >> 1));
    }
    return flock_esb_parse_aligned(shifted, out);
}

// What a payload says about the device that sent it. Only these published
// signatures are used; anything else is FLOCK_ESB_DEVICE_UNKNOWN.
//
// Vendor: fingerprint() in insecurityofthings/uC_mousejack src/main.cpp:
//   Microsoft: 19 bytes, [0] = 0x08 and [6] = 0x40 (unencrypted), or 19 bytes
//              with [0] = 0x0A (encrypted)
//   Logitech:  [0] = 0x00 and (10 bytes with [1] = 0xC2 or 0x4F, 22 bytes
//              with [1] = 0xD3, or 5 bytes with [1] = 0x40)
// Unencrypted keystrokes: the Logitech Unifying unencrypted keyboard frame,
//   10 bytes, [0] = 0x00, [1] = 0xC1, last byte = two's complement of the sum
//   of the others (layout in flock_bridge/handlers/probes/nrf24/inject.c,
//   from the MouseJack research). The checksum is verified before the flag
//   is set.
static inline void flock_esb_fingerprint(const uint8_t* payload, uint8_t len,
                                         uint8_t* device_type, uint8_t* flags) {
    *device_type = FLOCK_ESB_DEVICE_UNKNOWN;
    *flags = 0;

    if (len == 19 && payload[0] == 0x08 && payload[6] == 0x40) {
        *device_type = FLOCK_ESB_DEVICE_MICROSOFT;
        return;
    }
    if (len == 19 && payload[0] == 0x0A) {
        *device_type = FLOCK_ESB_DEVICE_MICROSOFT;
        return;
    }
    if (len >= 2 && payload[0] == 0x00) {
        if ((len == 10 && (payload[1] == 0xC2 || payload[1] == 0x4F)) ||
            (len == 22 && payload[1] == 0xD3) ||
            (len == 5 && payload[1] == 0x40)) {
            *device_type = FLOCK_ESB_DEVICE_LOGITECH;
            return;
        }
        if (len == 10 && payload[1] == 0xC1) {
            uint8_t sum = 0;
            for (int i = 0; i < 10; i++) sum = (uint8_t)(sum + payload[i]);
            if (sum == 0) {
                *device_type = FLOCK_ESB_DEVICE_LOGITECH;
                *flags = FLOCK_ESB_FLAG_UNENCRYPTED_KEYS;
            }
        }
    }
}

#endif  // FLOCK_NRF24_ESB_H
