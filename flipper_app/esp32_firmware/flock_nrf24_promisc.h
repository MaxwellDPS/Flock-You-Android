/**
 * nRF24 promiscuous sniffer (multi-board firmware).
 *
 * Included by flock_multiboard.ino after the nRF24 SPI helpers. Started by
 * CMD_NRF24_SNIFF_START with payload [1], stopped by CMD_NRF24_SNIFF_STOP.
 * It sweeps the 2.4 GHz channels with the chip in the 2-byte-address
 * promiscuous configuration, recovers Enhanced ShockBurst frames from the
 * raw captures (flock_nrf24_esb.h, with the sources of the method) and
 * reports each transmitter address it has confirmed as one RESP_NRF24_DEVICE
 * record.
 *
 * RECEIVE ONLY. Nothing in this file transmits: it never writes a TX payload
 * and never clears PRIM_RX while it runs. While the sniffer is active the
 * command handler refuses CMD_NRF24_TX, CMD_NRF24_CONFIG, CMD_NRF24_SET_CHANNEL
 * and CMD_NRF24_SET_ADDRESS with NACK_BUSY, because the chip is in a
 * configuration (2-byte address, no CRC) in which a transmitted frame would be
 * malformed.
 *
 * Radio configuration (registers: nRF24L01+ Product Specification v1.0,
 * section 9.1 "Register map table"; values as in scan() of
 * insecurityofthings/uC_mousejack src/main.cpp):
 *   EN_AA      0x00  no auto-acknowledge (also means the chip never answers)
 *   EN_RXADDR  0x01  pipe 0 only
 *   SETUP_AW   0x00  "'00' - Illegal" in the register map; in practice a
 *                    2-byte address match (Goodspeed)
 *   RX_ADDR_P0 AA 00 the address 0x00AA: the tail of a preamble
 *   RF_SETUP   0x0F  2 Mbps (the rate of the Logitech / Microsoft dongles
 *                    the MouseJack research covers); the power bits only
 *                    matter for transmitting
 *   RX_PW_P0   32    fixed 32-byte captures
 *   DYNPD/FEATURE 0  no dynamic payload handling by the chip
 *   CONFIG     0x03  PWR_UP | PRIM_RX, EN_CRC off: the chip passes everything
 *                    and the CRC is checked here
 *
 * Limits, stated plainly:
 *  - Only 2 Mbps Enhanced ShockBurst with a 5-byte address and a 2-byte CRC is
 *    found. 1 Mbps / 250 kbps devices, 3- or 4-byte addresses and plain
 *    ShockBurst are not.
 *  - A capture holds 32 bytes, so frames with more than 23 payload bytes
 *    cannot be checked and are missed.
 *  - Goodspeed measured that roughly one real packet in twenty is captured
 *    this way, and the sweep spends NRF24_PROMISC_DWELL_MS on each of 82
 *    channels: a device has to transmit often (a mouse being moved, a
 *    keyboard being typed on) to be seen. Silence proves nothing.
 *  - The chip has no RSSI (only RPD, one bit: above / below -64 dBm,
 *    section 6.4): none is reported.
 *  - A 16-bit CRC over noise passes about once in 65536 tries, and noise
 *    captures arrive continuously, so an address is only reported after
 *    NRF24_PROMISC_MIN_FRAMES (2) CRC-valid frames carried it.
 *  - Not run against hardware.
 */

#ifndef FLOCK_NRF24_PROMISC_H
#define FLOCK_NRF24_PROMISC_H

#include "flock_nrf24_esb.h"

// Registers this file needs beyond the ones flock_multiboard.ino defines
// (nRF24L01+ Product Specification v1.0, section 9.1). Reset values: 0x03
// for both (pipes 0 and 1 enabled; 5-byte addresses).
#define NRF24_EN_RXADDR 0x02
#define NRF24_SETUP_AW  0x03

// Sweep 2402-2483 MHz. The scanner cited above sweeps channels 2-84; this
// firmware never tunes above NRF24_MAX_CHANNEL (83, the top of the ISM band).
#define NRF24_PROMISC_FIRST_CHANNEL 2
#define NRF24_PROMISC_LAST_CHANNEL  NRF24_MAX_CHANNEL
// Time on each channel (100 ms in the scanner cited above)
#define NRF24_PROMISC_DWELL_MS 100
// CRC-valid frames with the same address before a device is reported
#define NRF24_PROMISC_MIN_FRAMES 2
// A known device is reported again at most this often, and only when its
// frame count changed
#define NRF24_PROMISC_REPORT_INTERVAL_MS 1000
#define NRF24_PROMISC_MAX_DEVICES 16
// Captures handled per loop() pass, so the UART and the other radios stay
// serviced when noise fills the FIFO as fast as it is drained
#define NRF24_PROMISC_MAX_CAPTURES_PER_PASS 6

// RESP_NRF24_DEVICE payload. Same layout as the Flipper -> phone
// FlockNrf24Device (0x44) so the Flipper can pass it on unchanged.
struct __attribute__((packed)) Nrf24DeviceRecord {
    uint8_t address[5];     // on-air order: first byte received first. This is
                            // the REVERSE of the register order that
                            // CMD_NRF24_SET_ADDRESS / CMD_NRF24_CONFIG take.
    uint8_t address_len;    // always 5
    uint8_t channel;        // channel of the most recent frame (2400 + n MHz)
    uint16_t packet_count;  // CRC-valid frames seen since the sniffer started (saturates)
    uint8_t device_type;    // FLOCK_ESB_DEVICE_*: 0 unless a payload matched a published signature
    uint8_t flags;          // FLOCK_ESB_FLAG_*
};
static_assert(sizeof(Nrf24DeviceRecord) == 11, "Nrf24DeviceRecord is 11 bytes on the wire");

struct Nrf24PromiscDevice {
    bool used;
    uint8_t address[5];
    uint8_t channel;
    uint16_t count;
    uint16_t reported_count;
    uint8_t device_type;
    uint8_t flags;
    uint32_t last_seen_ms;
    uint32_t last_report_ms;
};

static bool nrf24_promisc_active = false;
static uint8_t nrf24_promisc_channel = NRF24_PROMISC_FIRST_CHANNEL;
static uint32_t nrf24_promisc_hop_ms = 0;
static Nrf24PromiscDevice nrf24_promisc_devices[NRF24_PROMISC_MAX_DEVICES];

static void nrf24_promisc_tune(uint8_t channel) {
    // W_REGISTER only in standby (see nrf24_resume_rx)
    nrf24_ce_low();
    nrf24_write_reg(NRF24_RF_CH, channel);
    nrf24_flush_rx();                     // captures of the previous channel
    nrf24_write_reg(NRF24_STATUS, 0x70);
    nrf24_ce_high();
    delayMicroseconds(130);               // RX settling (Tstby2a)
    nrf24_promisc_channel = channel;
    nrf24_promisc_hop_ms = millis();
}

static void nrf24_promisc_start() {
    static const uint8_t promisc_addr[2] = {0xAA, 0x00};  // LSByte first: 0x00AA

    nrf24_ce_low();
    nrf24_sniffing = false;               // the directed sniffer is off
    memset(nrf24_promisc_devices, 0, sizeof(nrf24_promisc_devices));

    nrf24_write_reg(NRF24_EN_AA, 0x00);
    nrf24_write_reg(NRF24_EN_RXADDR, 0x01);
    nrf24_write_reg(NRF24_SETUP_AW, 0x00);
    nrf24_write_reg_multi(NRF24_RX_ADDR_P0, promisc_addr, sizeof(promisc_addr));
    nrf24_write_reg(NRF24_RF_SETUP, 0x0F);
    nrf24_write_reg(NRF24_RX_PW_P0, 32);
    nrf24_write_reg(NRF24_DYNPD, 0x00);
    nrf24_write_reg(NRF24_FEATURE, 0x00);
    nrf24_write_reg(NRF24_CONFIG, 0x03);  // PWR_UP | PRIM_RX, CRC off
    delay(2);                             // power-down -> standby (Tpd2stby)

    nrf24_promisc_active = true;
    nrf24_promisc_tune(NRF24_PROMISC_FIRST_CHANNEL);
    DEBUG_SERIAL.println("nRF24 promiscuous sniff started");
}

// Back to the configuration nrf24_init() leaves: 5-byte addresses, CRC on,
// standby, the channel and address the directed commands last set.
static void nrf24_promisc_stop() {
    if (!nrf24_promisc_active) return;
    nrf24_promisc_active = false;

    nrf24_ce_low();
    nrf24_write_reg(NRF24_CONFIG, 0x0E);
    nrf24_write_reg(NRF24_SETUP_AW, 0x03);     // 5-byte addresses (reset value)
    nrf24_write_reg(NRF24_EN_RXADDR, 0x03);    // pipes 0 and 1 (reset value)
    nrf24_write_reg(NRF24_RF_CH, nrf24_channel);
    nrf24_write_reg_multi(NRF24_RX_ADDR_P0, nrf24_address, 5);
    nrf24_write_reg_multi(NRF24_TX_ADDR, nrf24_address, 5);
    nrf24_flush_rx();
    nrf24_write_reg(NRF24_STATUS, 0x70);
    DEBUG_SERIAL.println("nRF24 promiscuous sniff stopped");
}

static Nrf24PromiscDevice* nrf24_promisc_lookup(const uint8_t* address, uint32_t now) {
    Nrf24PromiscDevice* slot = NULL;
    for (int i = 0; i < NRF24_PROMISC_MAX_DEVICES; i++) {
        Nrf24PromiscDevice* d = &nrf24_promisc_devices[i];
        if (d->used && memcmp(d->address, address, 5) == 0) return d;
    }
    // New address: a free slot, else the one not seen for the longest time
    // (a noise "device" that never got its second frame ages out this way)
    for (int i = 0; i < NRF24_PROMISC_MAX_DEVICES; i++) {
        Nrf24PromiscDevice* d = &nrf24_promisc_devices[i];
        if (!d->used) {
            slot = d;
            break;
        }
        if (!slot || (now - d->last_seen_ms) > (now - slot->last_seen_ms)) slot = d;
    }
    memset(slot, 0, sizeof(*slot));
    slot->used = true;
    memcpy(slot->address, address, 5);
    return slot;
}

static void nrf24_promisc_handle_frame(const FlockEsbFrame* frame) {
    uint32_t now = millis();
    Nrf24PromiscDevice* d = nrf24_promisc_lookup(frame->address, now);
    if (d->count < 0xFFFF) d->count++;
    d->channel = nrf24_promisc_channel;
    d->last_seen_ms = now;

    uint8_t type, flags;
    flock_esb_fingerprint(frame->payload, frame->payload_len, &type, &flags);
    if (type != FLOCK_ESB_DEVICE_UNKNOWN) d->device_type = type;
    d->flags |= flags;
}

static void nrf24_promisc_report() {
    uint32_t now = millis();
    for (int i = 0; i < NRF24_PROMISC_MAX_DEVICES; i++) {
        Nrf24PromiscDevice* d = &nrf24_promisc_devices[i];
        if (!d->used || d->count < NRF24_PROMISC_MIN_FRAMES) continue;
        if (d->count == d->reported_count) continue;
        if (d->reported_count != 0 &&
            (now - d->last_report_ms) < NRF24_PROMISC_REPORT_INTERVAL_MS) continue;
        if (!flipper_tx_has_room(sizeof(Nrf24DeviceRecord))) return;  // try again next pass

        Nrf24DeviceRecord rec;
        memcpy(rec.address, d->address, 5);
        rec.address_len = 5;
        rec.channel = d->channel;
        rec.packet_count = d->count;
        rec.device_type = d->device_type;
        rec.flags = d->flags;
        send_packet(RESP_NRF24_DEVICE, (const uint8_t*)&rec, sizeof(rec));

        d->reported_count = d->count;
        d->last_report_ms = now;
    }
}

// Called from loop() while the sniffer is active.
static void nrf24_promisc_service() {
    if (!nrf24_available || !nrf24_promisc_active) return;

    for (int n = 0; n < NRF24_PROMISC_MAX_CAPTURES_PER_PASS; n++) {
        if (nrf24_read_reg(NRF24_FIFO_STATUS) & 0x01) break;  // RX_EMPTY

        uint8_t capture[FLOCK_ESB_CAPTURE_LEN];
        nrf24_read_payload(capture, sizeof(capture));
        nrf24_write_reg(NRF24_STATUS, 0x40);  // clear RX_DR

        FlockEsbFrame frame;
        if (flock_esb_find_frame(capture, &frame)) {
            nrf24_promisc_handle_frame(&frame);
        }
    }

    nrf24_promisc_report();

    if ((millis() - nrf24_promisc_hop_ms) >= NRF24_PROMISC_DWELL_MS) {
        uint8_t next = nrf24_promisc_channel + 1;
        if (next > NRF24_PROMISC_LAST_CHANNEL) next = NRF24_PROMISC_FIRST_CHANNEL;
        nrf24_promisc_tune(next);
    }
}

#endif  // FLOCK_NRF24_PROMISC_H
