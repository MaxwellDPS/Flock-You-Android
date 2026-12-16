/**
 * Flock ESP32 firmware - UART protocol shared by both sketches
 *
 * Shared by flock_wifi_scanner.ino and flock_multiboard.ino (header-only: each
 * sketch is a single translation unit, so everything here is `static`).
 *
 * The including sketch must, before this header, define
 *   FLIPPER_SERIAL   HardwareSerial wired to the Flipper
 *   USB_SERIAL       the board's USB serial port (`Serial`)
 * and must implement
 *   void handle_command(uint8_t cmd, const uint8_t* payload, size_t len);
 *
 * This header provides DEBUG_SERIAL, the log output. It prints to USB_SERIAL
 * until a host speaks the protocol there (see "USB test link" below).
 *
 * Protocol (matches flock_bridge/helpers/external_radio.h on the Flipper):
 *   [0xAA][LEN_H][LEN_L][CMD][PAYLOAD...][XOR of LEN_H, LEN_L, CMD, PAYLOAD]
 */

#pragma once

#include <Arduino.h>

#if !defined(FLIPPER_SERIAL) || !defined(USB_SERIAL)
#error "Define FLIPPER_SERIAL and USB_SERIAL before including flock_esp32_common.h"
#endif

// ----------------------------------------------------------------------------
// USB test link
// ----------------------------------------------------------------------------
// The protocol is also accepted on USB_SERIAL, so a board can be tested from a
// computer without a Flipper (tools/esp32_radio_test.py). The first valid
// frame received over USB sets usb_host_active: from then until reset every
// response is mirrored to USB and the log text on that port is switched off,
// so text never lands between frames. The Flipper UART behaves the same either
// way. A valid frame needs 0xAA and a matching checksum, so line noise or
// typed text on the USB port does not switch the log off.
static bool usb_host_active = false;

// On the C5's native USB (HWCDC, "USB CDC On Boot") a write into a full TX
// buffer waits up to 100 ms per call when a host has the port open but does
// not read it (a serial monitor left paused, a phone that enumerated the
// port), which stalled the radios and the Flipper UART. There, log text is
// written only as far as the buffer has room and the rest is dropped. A UART
// (classic ESP32) drains on its own, so it keeps the plain blocking write.
class FlockDebugPort : public Print {
public:
    size_t write(uint8_t c) override {
        if (usb_host_active) return 1;
#if ARDUINO_USB_CDC_ON_BOOT
        if (USB_SERIAL.availableForWrite() <= 0) return 1;
#endif
        USB_SERIAL.write(c);
        return 1;
    }
    size_t write(const uint8_t* buffer, size_t size) override {
        if (usb_host_active) return size;
#if ARDUINO_USB_CDC_ON_BOOT
        int room = USB_SERIAL.availableForWrite();
        if (room <= 0) return size;
        if ((size_t)room < size) {
            USB_SERIAL.write(buffer, (size_t)room);
            return size;
        }
#endif
        USB_SERIAL.write(buffer, size);
        return size;
    }
};

static FlockDebugPort flock_debug_port;
#define DEBUG_SERIAL flock_debug_port

#define START_BYTE 0xAA
#define MAX_PAYLOAD 512
#define FRAME_OVERHEAD 5  // START + LEN(2) + CMD + XOR
// A partial frame is dropped when no further byte arrives for this long
#define RX_FRAME_TIMEOUT_MS 250
// UART TX ring buffer: scan / monitor records are only queued when they fit,
// so loop() never blocks on the UART for them
#define FLIPPER_TX_BUFFER 1024

// ----------------------------------------------------------------------------
// Protocol (feature) version
// ----------------------------------------------------------------------------
// Carried in bits 24..31 of RadioInfo.capabilities, so the 24-byte RadioInfo
// keeps its layout. Firmware that predates the field reports 0 there. The
// Flipper compares it with EXT_RADIO_PROTOCOL_VERSION_EXPECTED
// (external_radio.h) and warns when the board is older.
//
//   0  legacy: FlockESP32 <= 1.1.x, FlockMulti <= 2.1.x (no field). May lack
//      probe/deauth monitoring even when it claims CAP_WIFI_MONITOR, may send
//      ACK / NACK with an empty payload, has no BLE scan and no transmit bounds.
//   1  FlockESP32 1.2.0 / FlockMulti 2.2.0: ACK / NACK echo the command ID,
//      NACK carries a reason byte, probe + deauth monitoring (deauth counts
//      flushed on stop), BLE scan on the ESP32's own controller (0x30 / 0x31),
//      firmware-side bounds on every transmit command.
#define FLOCK_PROTOCOL_VERSION 1
#define CAP_PROTOCOL_VERSION_SHIFT 24

// ----------------------------------------------------------------------------
// Commands (Flipper -> ESP32)
// ----------------------------------------------------------------------------

enum Command {
    // System commands
    CMD_PING = 0x01,
    CMD_GET_INFO = 0x02,
    CMD_RESET = 0x03,

    // WiFi commands (0x10-0x1F)
    CMD_WIFI_SCAN_START = 0x10,
    CMD_WIFI_SCAN_STOP = 0x11,
    CMD_WIFI_SET_CHANNEL = 0x12,
    CMD_WIFI_SET_MODE = 0x13,   // not implemented (NACK)
    CMD_WIFI_DEAUTH = 0x14,     // not implemented (NACK): this firmware never transmits deauth frames
    CMD_WIFI_PROBE = 0x15,

    // Sub-GHz / CC1101 commands (0x20-0x2F), multi-board only
    CMD_SUBGHZ_SET_FREQ = 0x20,
    CMD_SUBGHZ_SET_MOD = 0x21,
    CMD_SUBGHZ_RX_START = 0x22,
    CMD_SUBGHZ_RX_STOP = 0x23,
    CMD_SUBGHZ_TX_START = 0x24,  // not implemented (NACK)
    CMD_SUBGHZ_TX_STOP = 0x25,   // not implemented (NACK)
    CMD_SUBGHZ_GET_RSSI = 0x26,
    CMD_SUBGHZ_SET_PRESET = 0x27,

    // BLE commands (0x30-0x3F): the ESP32's own BLE controller
    CMD_BLE_SCAN_START = 0x30,
    CMD_BLE_SCAN_STOP = 0x31,
    CMD_BLE_SET_CHANNEL = 0x32,  // not implemented (NACK)

    // nRF24 specific commands (0x40-0x4F), multi-board only
    CMD_NRF24_SNIFF_START = 0x40,  // no payload / [0]: directed (one address, one channel);
                                   // [1]: promiscuous sweep (CAP_NRF24_PROMISC), receive only
    CMD_NRF24_SNIFF_STOP = 0x41,
    CMD_NRF24_SET_CHANNEL = 0x42,
    CMD_NRF24_SET_ADDRESS = 0x43,
    CMD_NRF24_TX = 0x44,
    CMD_NRF24_CONFIG = 0x45,
    CMD_NRF24_MOUSEJACK = 0x46,  // removed in 2.2.0 (NACK): the Flipper sends CMD_NRF24_TX per frame

    // Zigbee commands (0x50-0x53): not implemented (NACK). The classic ESP32
    // has no IEEE 802.15.4 radio, and no Zigbee capability is advertised.
};

// ----------------------------------------------------------------------------
// Responses (ESP32 -> Flipper)
// ----------------------------------------------------------------------------

enum Response {
    RESP_ACK = 0x01,
    RESP_NACK = 0x02,
    RESP_INFO = 0x03,

    // WiFi responses
    RESP_WIFI_NETWORK = 0x10,
    RESP_WIFI_SCAN_DONE = 0x11,
    RESP_WIFI_PROBE = 0x12,
    RESP_WIFI_DEAUTH = 0x13,
    RESP_WIFI_RAW = 0x14,

    // Sub-GHz responses
    RESP_SUBGHZ_SIGNAL = 0x20,
    RESP_SUBGHZ_RSSI = 0x21,
    RESP_SUBGHZ_RAW = 0x22,

    // BLE responses
    RESP_BLE_DEVICE = 0x30,
    RESP_BLE_SCAN_DONE = 0x31,

    // nRF24 responses
    RESP_NRF24_PACKET = 0x40,
    RESP_NRF24_SNIFF_DONE = 0x41,
    RESP_NRF24_TX_DONE = 0x42,
    RESP_NRF24_DEVICE = 0x43,  // promiscuous sniffer: Nrf24DeviceRecord (flock_nrf24_promisc.h)
};

// Radio types (ExternalRadioType in external_radio.h)
enum RadioType {
    RADIO_NONE = 0,
    RADIO_ESP32 = 1,
    RADIO_ESP8266 = 2,
    RADIO_CC1101 = 3,
    RADIO_NRF24 = 4,
    RADIO_MULTIBOARD = 10,  // Multi-radio board
};

// Capability flags (EXT_RADIO_CAP_* in external_radio.h). Bit 11 is Zigbee on
// the Flipper side and is never set by this firmware.
#define CAP_WIFI_SCAN      (1 << 0)
#define CAP_WIFI_MONITOR   (1 << 1)
#define CAP_WIFI_DEAUTH    (1 << 2)   // never advertised
#define CAP_WIFI_INJECT    (1 << 3)   // never advertised
#define CAP_SUBGHZ_RX      (1 << 4)
#define CAP_SUBGHZ_TX      (1 << 5)   // never advertised
#define CAP_BLE_SCAN       (1 << 6)
#define CAP_BLE_ADV        (1 << 7)   // never advertised
#define CAP_NRF24_SNIFF    (1 << 8)
#define CAP_NRF24_INJECT   (1 << 9)
#define CAP_NRF24_MOUSEJACK (1 << 10) // never advertised since 2.2.0
// (1 << 11) is EXT_RADIO_CAP_ZIGBEE on the Flipper: not used by this firmware
#define CAP_WIFI_5GHZ      (1 << 12)  // dual-band chip: scan and monitor cover 5 GHz
// CMD_NRF24_SNIFF_START [1] really sweeps promiscuously and reports
// RESP_NRF24_DEVICE (FlockMulti >= 2.4.0). CAP_NRF24_SNIFF alone is also set
// by older firmware, whose sniffer only listens on one configured address.
#define CAP_NRF24_PROMISC  (1 << 13)

// Why a command was refused: second byte of the NACK payload
// (ExtRadioNackReason in external_radio.h). Legacy firmware sends no reason.
enum NackReason {
    NACK_UNSPECIFIED = 0x00,
    NACK_UNSUPPORTED = 0x01,   // command not implemented by this firmware
    NACK_INVALID_PARAM = 0x02, // malformed payload or value outside the firmware's bounds
    NACK_BUSY = 0x03,          // radio busy (e.g. WiFi scan in progress); retry later
    NACK_RATE_LIMITED = 0x04,  // firmware transmit rate cap reached; retry later
    NACK_NO_HARDWARE = 0x05,   // the radio this command needs is not present / failed to start
    NACK_FAILED = 0x06,        // radio accepted the request but the operation failed
};

// Matches ExtRadioInfo in external_radio.h. 24 bytes on the wire: do not resize.
struct __attribute__((packed)) RadioInfo {
    uint8_t type;
    uint8_t version_major;
    uint8_t version_minor;
    uint8_t version_patch;
    char name[16];
    uint32_t capabilities;  // CAP_* | FLOCK_PROTOCOL_VERSION << CAP_PROTOCOL_VERSION_SHIFT
};
static_assert(sizeof(RadioInfo) == 24, "RadioInfo is 24 bytes on the wire");

void handle_command(uint8_t cmd, const uint8_t* payload, size_t len);

// ============================================================================
// Packet Helpers
// ============================================================================

static void send_packet(uint8_t cmd, const uint8_t* payload, size_t payload_len) {
    uint8_t header[4];
    header[0] = START_BYTE;
    header[1] = (payload_len >> 8) & 0xFF;
    header[2] = payload_len & 0xFF;
    header[3] = cmd;

    uint8_t crc = header[1] ^ header[2] ^ header[3];
    for (size_t i = 0; i < payload_len; i++) {
        crc ^= payload[i];
    }

    FLIPPER_SERIAL.write(header, 4);
    if (payload && payload_len > 0) {
        FLIPPER_SERIAL.write(payload, payload_len);
    }
    FLIPPER_SERIAL.write(crc);

    if (usb_host_active) {
        USB_SERIAL.write(header, 4);
        if (payload && payload_len > 0) {
            USB_SERIAL.write(payload, payload_len);
        }
        USB_SERIAL.write(crc);
    }
}

// True when a frame with this payload fits the UART TX buffer right now, i.e.
// send_packet() will not block.
static bool flipper_tx_has_room(size_t payload_len) {
    return FLIPPER_SERIAL.availableForWrite() >= (int)(payload_len + FRAME_OVERHEAD);
}

// ACK / NACK / NRF24_TX_DONE carry the ID of the command they answer as the
// first payload byte, so the Flipper can tell which command a reply belongs
// to. NACK adds a NackReason byte. (Legacy firmware sent an empty payload; the
// Flipper accepts both and reads only the bytes that are present.)
static void send_ack(uint8_t cmd) {
    send_packet(RESP_ACK, &cmd, 1);
}

static void send_nack(uint8_t cmd, uint8_t reason) {
    uint8_t payload[2] = {cmd, reason};
    send_packet(RESP_NACK, payload, sizeof(payload));
}

static void send_radio_info(uint8_t type, const char* name, uint8_t major,
                            uint8_t minor, uint8_t patch, uint32_t caps) {
    RadioInfo info;
    memset(&info, 0, sizeof(info));
    info.type = type;
    info.version_major = major;
    info.version_minor = minor;
    info.version_patch = patch;
    strncpy(info.name, name, sizeof(info.name) - 1);
    info.capabilities = (caps & 0x00FFFFFFUL) |
                        ((uint32_t)FLOCK_PROTOCOL_VERSION << CAP_PROTOCOL_VERSION_SHIFT);
    DEBUG_SERIAL.printf("Reporting capabilities 0x%06lX, protocol version %d\n",
        (unsigned long)(caps & 0x00FFFFFFUL), FLOCK_PROTOCOL_VERSION);
    send_packet(RESP_INFO, (uint8_t*)&info, sizeof(info));
}

// ============================================================================
// Transmit rate limiting
// ============================================================================
// Fixed-window counter: at most `limit` events per window. (Across a window
// boundary up to 2 x limit events can fall into one sliding interval of the
// window's length; the limits below are chosen with that in mind.)

struct RateWindow {
    uint32_t window_ms;
    uint16_t limit;
    uint32_t start_ms;
    uint16_t used;
};

static bool rate_window_has_room(RateWindow* w, uint32_t now) {
    if ((now - w->start_ms) >= w->window_ms) {
        w->start_ms = now;
        w->used = 0;
    }
    return w->used < w->limit;
}

// Take one event from both windows, or from neither.
static bool rate_take(RateWindow* a, RateWindow* b) {
    uint32_t now = millis();
    bool ok_a = rate_window_has_room(a, now);
    bool ok_b = rate_window_has_room(b, now);
    if (!ok_a || !ok_b) return false;
    a->used++;
    b->used++;
    return true;
}

// ============================================================================
// Packet Receive State Machine
// ============================================================================

enum RxState {
    RX_WAIT_START,
    RX_LEN_HIGH,
    RX_LEN_LOW,
    RX_CMD,
    RX_PAYLOAD,
    RX_CRC
};

// One parser per link (Flipper UART, USB test link)
struct RxParser {
    RxState state;
    uint16_t payload_len;
    uint16_t payload_idx;
    uint8_t cmd;
    uint8_t crc;
    uint32_t last_byte_ms;
    uint8_t buffer[MAX_PAYLOAD];
};

static RxParser flipper_rx;
static RxParser usb_rx;

static void process_serial_byte(RxParser& rx, uint8_t byte, bool from_usb) {
    rx.last_byte_ms = millis();
    switch (rx.state) {
        case RX_WAIT_START:
            if (byte == START_BYTE) {
                rx.state = RX_LEN_HIGH;
                rx.crc = 0;
            }
            break;

        case RX_LEN_HIGH:
            rx.payload_len = (uint16_t)byte << 8;
            rx.crc ^= byte;
            rx.state = RX_LEN_LOW;
            break;

        case RX_LEN_LOW:
            rx.payload_len |= byte;
            rx.crc ^= byte;
            if (rx.payload_len > MAX_PAYLOAD) {
                DEBUG_SERIAL.printf("Payload too large: %d\n", rx.payload_len);
                rx.state = RX_WAIT_START;
            } else {
                rx.state = RX_CMD;
            }
            break;

        case RX_CMD:
            rx.cmd = byte;
            rx.crc ^= byte;
            rx.payload_idx = 0;
            if (rx.payload_len > 0) {
                rx.state = RX_PAYLOAD;
            } else {
                rx.state = RX_CRC;
            }
            break;

        case RX_PAYLOAD:
            rx.buffer[rx.payload_idx++] = byte;
            rx.crc ^= byte;
            if (rx.payload_idx >= rx.payload_len) {
                rx.state = RX_CRC;
            }
            break;

        case RX_CRC:
            rx.state = RX_WAIT_START;
            if (byte == rx.crc) {
                if (from_usb) usb_host_active = true;
                handle_command(rx.cmd, rx.buffer, rx.payload_len);
            } else {
                DEBUG_SERIAL.printf("CRC mismatch: got 0x%02X, expected 0x%02X\n",
                    byte, rx.crc);
            }
            break;
    }
}

// Nothing pending and the frame in progress has stalled: drop it, so a lost
// byte cannot make the parser swallow the next frame.
static void rx_drop_stalled(RxParser& rx) {
    if (rx.state != RX_WAIT_START && (millis() - rx.last_byte_ms) > RX_FRAME_TIMEOUT_MS) {
        DEBUG_SERIAL.println("Partial frame timed out");
        rx.state = RX_WAIT_START;
    }
}

// Called from every loop() pass: parse what the Flipper (or a USB test host)
// sent.
static void flipper_rx_service() {
    while (FLIPPER_SERIAL.available()) {
        process_serial_byte(flipper_rx, (uint8_t)FLIPPER_SERIAL.read(), false);
    }
    rx_drop_stalled(flipper_rx);

    while (USB_SERIAL.available()) {
        process_serial_byte(usb_rx, (uint8_t)USB_SERIAL.read(), true);
    }
    rx_drop_stalled(usb_rx);
}
