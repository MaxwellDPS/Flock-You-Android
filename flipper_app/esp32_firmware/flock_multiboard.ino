/**
 * Flock Multi-Board Firmware - ESP32 + CC1101 + nRF24L01+
 *
 * Comprehensive firmware for GINTBN-style multi-radio expansion boards
 * containing ESP32 (WiFi), CC1101 (Sub-GHz), and nRF24L01+ (2.4GHz).
 *
 * Compatible Boards:
 *   - GINTBN Flipper Zero Expansion Module
 *   - Similar ESP32+CC1101+nRF24 combo boards
 *   - Marauder-compatible boards (WiFi portion)
 *
 * Connections (GINTBN Standard):
 *   ESP32 TX (GPIO 17) -> Flipper RX (Pin 14)
 *   ESP32 RX (GPIO 16) -> Flipper TX (Pin 13)
 *   ESP32 GND -> Flipper GND
 *   ESP32 3.3V -> Flipper 3.3V (or USB power)
 *
 *   CC1101 (SPI):
 *     MOSI -> GPIO 23
 *     MISO -> GPIO 19
 *     SCK  -> GPIO 18
 *     CS   -> GPIO 5
 *     GDO0 -> GPIO 4
 *     GDO2 -> GPIO 2
 *
 *   nRF24L01+ (SPI - shared bus):
 *     MOSI -> GPIO 23 (shared)
 *     MISO -> GPIO 19 (shared)
 *     SCK  -> GPIO 18 (shared)
 *     CS   -> GPIO 15
 *     CE   -> GPIO 22
 *     IRQ  -> GPIO 21 (optional)
 *
 * ESP32-C5 (dual-band, scans 2.4 and 5 GHz) has different GPIO numbers; its
 * pin map is in the board configuration below.
 *
 * The ESP32's own radio does WiFi scanning / monitoring and BLE advertisement
 * scanning (the nRF24 cannot receive BLE).
 *
 * Protocol: Binary protocol matching external_radio.h
 *   [0xAA][LEN_H][LEN_L][CMD][PAYLOAD...][CRC8]
 *
 * Files (keep them together; the Arduino build needs the sketch in a folder
 * named flock_multiboard with the three headers beside it):
 *   flock_esp32_common.h   UART protocol, command / response IDs, rate limiter
 *   flock_wifi_monitor.h   WiFi scan, probe/deauth monitor, probe-request TX
 *   flock_ble_scan.h       BLE scanning on the ESP32's own controller
 *
 * Build: arduino-esp32 core 3.3.7, board "ESP32 Dev Module", default partition
 * scheme (fits the 1.2 MB app slot). ESP32-C5: board "ESP32C5 Dev Module" with
 * "USB CDC On Boot: Enabled" and partition scheme "Minimal SPIFFS" (the C5
 * build links the NimBLE host and is ~1.36 MB, over the default 1.2 MB slot):
 *   --fqbn esp32:esp32:esp32c5:CDCOnBoot=cdc,PartitionScheme=min_spiffs
 *
 * Bench test without a Flipper: tools/esp32_radio_test.py speaks the same
 * protocol over the USB serial port (see flock_esp32_common.h).
 */

#include <WiFi.h>
#include <esp_wifi.h>
#include <SPI.h>

// ============================================================================
// Board Configuration - Adjust for your specific board variant
// ============================================================================

#if defined(CONFIG_IDF_TARGET_ESP32C5)
// ESP32-C5 (DevKitC-1 style boards). GPIO 16-22 do not exist on the C5,
// 13/14 are USB, 11/12 are UART0 (boot log) and 2/3/7/25-28 are strapping
// pins, so everything sits on the remaining free pins. This radio wiring has
// not been run with a CC1101 / nRF24 attached.
//
// Not the same map as the USB sniffer firmware (esp32_sniffer/main/board_pins.h),
// which has no Flipper UART and uses SCK 6, CC1101 CS 10, nRF24 CS 4 / CE 5.
// Here GPIO 4/5 are the Flipper UART and GPIO 6/10 are CC1101 CS / SCK. A C5
// wired for one firmware needs rewiring (or a pin override) for the other.
#define PIN_CC1101_CS     6
#define PIN_CC1101_GDO0   0
#define PIN_CC1101_GDO2   1

#define PIN_NRF24_CS      23
#define PIN_NRF24_CE      24
#define PIN_NRF24_IRQ     (-1)  // not connected: IRQ is unused, status is polled

// SPI Pins (shared between CC1101 and nRF24): the C5 core's defaults
#define PIN_SPI_MOSI      8
#define PIN_SPI_MISO      9
#define PIN_SPI_SCK       10

// UART to Flipper (UART1: the C5 has no Serial2)
#define PIN_FLIPPER_RX    4
#define PIN_FLIPPER_TX    5
#define FLIPPER_SERIAL    Serial1

#define BOARD_NAME        "ESP32-C5"
#else
// GINTBN Standard Pin Configuration (classic ESP32)
#define PIN_CC1101_CS     5
#define PIN_CC1101_GDO0   4
#define PIN_CC1101_GDO2   2

#define PIN_NRF24_CS      15
#define PIN_NRF24_CE      22
#define PIN_NRF24_IRQ     21

// SPI Pins (shared between CC1101 and nRF24)
#define PIN_SPI_MOSI      23
#define PIN_SPI_MISO      19
#define PIN_SPI_SCK       18

// UART to Flipper
#define PIN_FLIPPER_RX    16
#define PIN_FLIPPER_TX    17
#define FLIPPER_SERIAL    Serial2

#define BOARD_NAME        "ESP32"
#endif

// ============================================================================
// Firmware Configuration
// ============================================================================

#define SERIAL_BAUD 115200
#define USB_SERIAL Serial  // log output and USB test link

// 2.2.0: protocol version 1 (see flock_esp32_common.h)
// 2.3.0: SCAN_DONE status byte, CAP_WIFI_5GHZ, probe sent during a scan,
//        dual-band monitor hop, refused monitor channels NACKed
// 2.4.0: nRF24 promiscuous sniffer (CMD_NRF24_SNIFF_START [1],
//        RESP_NRF24_DEVICE, CAP_NRF24_PROMISC)
#define FIRMWARE_VERSION_MAJOR 2
#define FIRMWARE_VERSION_MINOR 4
#define FIRMWARE_VERSION_PATCH 0
#define FIRMWARE_NAME "FlockMulti"

// Pause between the end of one network scan and the start of the next.
// Probe/deauth monitoring runs in this gap.
#define WIFI_SCAN_INTERVAL_MS 5000

#include "flock_esp32_common.h"
#include "flock_wifi_monitor.h"
#include "flock_ble_scan.h"

// ============================================================================
// Multi-board wire records (must match external_radio.h on the Flipper)
// ============================================================================

// SubGhzModulation in flock_bridge/protocol/flock_protocol.h
// (0 = AM, 1 = FM, 2 = ASK, 3 = FSK, 4 = PSK, 5 = OOK, 6 = GFSK)
#define SUBGHZ_MOD_OOK 5

struct __attribute__((packed)) SubGhzSignal {
    uint32_t frequency;
    int8_t rssi;
    uint8_t modulation;
    uint16_t duration_ms;
    uint16_t data_len;
    // Raw data follows
};

struct __attribute__((packed)) Nrf24Packet {
    uint8_t address[5];
    uint8_t channel;
    int8_t rssi;
    uint8_t payload_len;
    // Payload follows
};

// ============================================================================
// Global State
// ============================================================================

// Radio availability
bool cc1101_available = false;
bool nrf24_available = false;

// CC1101 state
bool subghz_rx_active = false;
uint32_t subghz_frequency = 433920000;

// nRF24 state
bool nrf24_sniffing = false;
uint8_t nrf24_channel = 0;
uint8_t nrf24_address[5] = {0xAA, 0x55, 0xAA, 0x55, 0xAA};

// ============================================================================
// CC1101 Register Definitions
// ============================================================================

// CC1101 SPI Commands
#define CC1101_SRES     0x30  // Reset
#define CC1101_SRX      0x34  // RX mode
#define CC1101_STX      0x35  // TX mode
#define CC1101_SIDLE    0x36  // Idle mode
#define CC1101_SFRX     0x3A  // Flush RX FIFO
#define CC1101_SFTX     0x3B  // Flush TX FIFO
#define CC1101_SNOP     0x3D  // No operation

// CC1101 Registers (addresses: TI CC1101 datasheet SWRS061I, section 29)
#define CC1101_IOCFG0   0x02  // GDO0 output pin configuration
#define CC1101_FIFOTHR  0x03  // RX/TX FIFO thresholds
#define CC1101_PKTLEN   0x06  // Packet length
#define CC1101_PKTCTRL1 0x07  // Packet automation control
#define CC1101_PKTCTRL0 0x08  // Packet automation control
#define CC1101_FSCTRL1  0x0B  // Frequency synthesizer control (IF)
#define CC1101_FREQ2    0x0D
#define CC1101_FREQ1    0x0E
#define CC1101_FREQ0    0x0F
#define CC1101_MDMCFG4  0x10  // Modem configuration
#define CC1101_MDMCFG3  0x11
#define CC1101_MDMCFG2  0x12
#define CC1101_MCSM0    0x18  // Main radio control state machine
#define CC1101_FOCCFG   0x19  // Frequency offset compensation
#define CC1101_AGCCTRL2 0x1B  // AGC control
#define CC1101_AGCCTRL1 0x1C
#define CC1101_AGCCTRL0 0x1D
#define CC1101_FREND1   0x21  // Front end RX configuration
#define CC1101_RSSI     0x34  // Status register
#define CC1101_RXBYTES  0x3B  // RX FIFO count (bit 7 = overflow)
#define CC1101_MARCSTATE 0x35 // Status register: main radio state
#define CC1101_MARC_IDLE 0x01 // MARCSTATE values (SWRS061I, 0x35 MARCSTATE)
#define CC1101_MARC_RX  0x0D
#define CC1101_MARC_RXFIFO_OVERFLOW 0x11

// Each capture is CC1101_CAPTURE_BYTES of demodulated OOK at this symbol rate
#define CC1101_CAPTURE_BYTES 32
#define CC1101_SYMBOL_RATE_BAUD 3794  // MDMCFG4/3 = 0x17/0x32
#define CC1101_TXFIFO   0x3F  // TX FIFO
#define CC1101_RXFIFO   0x3F  // RX FIFO (burst read)

// ============================================================================
// nRF24L01+ Register Definitions
// ============================================================================

// nRF24 Commands
#define NRF24_R_REGISTER    0x00
#define NRF24_W_REGISTER    0x20
#define NRF24_R_RX_PAYLOAD  0x61
#define NRF24_W_TX_PAYLOAD  0xA0
#define NRF24_FLUSH_TX      0xE1
#define NRF24_FLUSH_RX      0xE2
#define NRF24_NOP           0xFF

// nRF24 Registers
#define NRF24_CONFIG        0x00
#define NRF24_EN_AA         0x01
#define NRF24_RF_CH         0x05
#define NRF24_RF_SETUP      0x06
#define NRF24_STATUS        0x07
#define NRF24_RX_ADDR_P0    0x0A
#define NRF24_TX_ADDR       0x10
#define NRF24_RX_PW_P0      0x11
#define NRF24_FIFO_STATUS   0x17  // bit 0 = RX_EMPTY
#define NRF24_RX_FIFO_DEPTH 3
#define NRF24_DYNPD         0x1C
#define NRF24_FEATURE       0x1D

// ============================================================================
// CC1101 SPI Functions
// ============================================================================

void cc1101_select() {
    digitalWrite(PIN_CC1101_CS, LOW);
}

void cc1101_deselect() {
    digitalWrite(PIN_CC1101_CS, HIGH);
}

uint8_t cc1101_strobe(uint8_t strobe) {
    cc1101_select();
    uint8_t status = SPI.transfer(strobe);
    cc1101_deselect();
    return status;
}

void cc1101_write_reg(uint8_t addr, uint8_t value) {
    cc1101_select();
    SPI.transfer(addr);
    SPI.transfer(value);
    cc1101_deselect();
}

uint8_t cc1101_read_reg(uint8_t addr) {
    cc1101_select();
    SPI.transfer(addr | 0x80);  // Read bit
    uint8_t value = SPI.transfer(0);
    cc1101_deselect();
    return value;
}

uint8_t cc1101_read_status(uint8_t addr) {
    cc1101_select();
    SPI.transfer(addr | 0xC0);  // Status read
    uint8_t value = SPI.transfer(0);
    cc1101_deselect();
    return value;
}

bool cc1101_init() {
    pinMode(PIN_CC1101_CS, OUTPUT);
    pinMode(PIN_CC1101_GDO0, INPUT);
    pinMode(PIN_CC1101_GDO2, INPUT);
    cc1101_deselect();

    // Reset
    cc1101_strobe(CC1101_SRES);
    delay(10);

    // Check if CC1101 responds
    cc1101_strobe(CC1101_SIDLE);
    delay(1);

    uint8_t version = cc1101_read_status(0x31);  // VERSION register
    if (version == 0x14 || version == 0x04) {
        DEBUG_SERIAL.printf("CC1101 detected (version 0x%02X)\n", version);

        // After reset the modem is 2-FSK at 115 kBaud with a sync word,
        // whitening and CRC, and the synthesizer is never calibrated
        // (MCSM0.FS_AUTOCAL = 0): it cannot hear OOK remotes. Configure an
        // OOK receiver that captures a fixed-length burst of demodulated bits
        // into the RX FIFO whenever a carrier appears.
        //
        // Modem, AGC and front-end values are the Flipper Zero firmware's
        // OOK 650 kHz preset (subghz_device_cc1101_preset_ook_650khz_async_regs
        // in lib/subghz/devices/cc1101_configs.c). That preset streams the
        // demodulator output on GDO0 (asynchronous serial); this firmware
        // reads the FIFO instead, so the packet-handling fields below are set
        // from the TI CC1101 datasheet (SWRS061I) register descriptions.

        // IOCFG0 = 0x01 (SWRS061I Table 41): asserts when the RX FIFO is at
        // or above the threshold or the end of the packet is reached,
        // de-asserts when the FIFO is empty. (Reset value is a clock output.)
        cc1101_write_reg(CC1101_IOCFG0, 0x01);
        // FIFOTHR = 0x07: RX FIFO threshold 32 bytes (same value as the preset)
        cc1101_write_reg(CC1101_FIFOTHR, 0x07);
        // PKTLEN: fixed capture length
        cc1101_write_reg(CC1101_PKTLEN, CC1101_CAPTURE_BYTES);
        // PKTCTRL1 = 0x00: no status bytes appended, no address check
        cc1101_write_reg(CC1101_PKTCTRL1, 0x00);
        // PKTCTRL0 = 0x00: whitening off, normal FIFO mode, CRC off, fixed
        // packet length (LENGTH_CONFIG = 0)
        cc1101_write_reg(CC1101_PKTCTRL0, 0x00);
        // FSCTRL1 = 0x06: IF 152 kHz (preset)
        cc1101_write_reg(CC1101_FSCTRL1, 0x06);
        // MDMCFG4 = 0x17: RX filter bandwidth 650 kHz; MDMCFG3 = 0x32: symbol
        // rate 3.79 kBaud (preset)
        cc1101_write_reg(CC1101_MDMCFG4, 0x17);
        cc1101_write_reg(CC1101_MDMCFG3, 0x32);
        // MDMCFG2 = 0x34: MOD_FORMAT = 3 (ASK/OOK), SYNC_MODE = 4 "No
        // preamble/sync, carrier-sense above threshold" (SWRS061I 0x12
        // MDMCFG2). The preset uses 0x30 (same modulation, SYNC_MODE = 0)
        // because it does not use the FIFO.
        cc1101_write_reg(CC1101_MDMCFG2, 0x34);
        // MCSM0 = 0x18: FS_AUTOCAL = 1 "When going from IDLE to RX or TX",
        // PO_TIMEOUT = 2 (SWRS061I 0x18 MCSM0; same value as the preset)
        cc1101_write_reg(CC1101_MCSM0, 0x18);
        // FOCCFG = 0x18: no frequency offset compensation (not supported for
        // ASK/OOK) (preset)
        cc1101_write_reg(CC1101_FOCCFG, 0x18);
        // AGC (preset): MAGN_TARGET 42 dB, all gain settings allowed,
        // absolute carrier-sense threshold at MAGN_TARGET, relative threshold
        // off, 8 dB OOK decision boundary
        cc1101_write_reg(CC1101_AGCCTRL2, 0x07);
        cc1101_write_reg(CC1101_AGCCTRL1, 0x00);
        cc1101_write_reg(CC1101_AGCCTRL0, 0x91);
        // FREND1 = 0xB6 (preset)
        cc1101_write_reg(CC1101_FREND1, 0xB6);
        return true;
    }

    DEBUG_SERIAL.println("CC1101 not detected");
    return false;
}

// (Re)start reception from IDLE. With MCSM0.FS_AUTOCAL = 1 the SRX strobe
// calibrates the synthesizer first. SFRX is only allowed in IDLE or
// RXFIFO_OVERFLOW (SWRS061I, command strobes), hence the SIDLE.
static void cc1101_enter_rx() {
    cc1101_strobe(CC1101_SIDLE);
    cc1101_strobe(CC1101_SFRX);
    cc1101_strobe(CC1101_SRX);
}

void cc1101_set_frequency(uint32_t freq_hz) {
    // CC1101 frequency formula: f = (FREQ * 26MHz) / 2^16
    // FREQ = (f * 2^16) / 26MHz
    uint32_t freq_reg = (uint32_t)(((uint64_t)freq_hz << 16) / 26000000ULL);

    cc1101_strobe(CC1101_SIDLE);
    cc1101_write_reg(CC1101_FREQ2, (freq_reg >> 16) & 0xFF);
    cc1101_write_reg(CC1101_FREQ1, (freq_reg >> 8) & 0xFF);
    cc1101_write_reg(CC1101_FREQ0, freq_reg & 0xFF);

    subghz_frequency = freq_hz;

    // Retuning leaves the radio in IDLE: go back to RX (recalibrating for
    // the new frequency) if reception is on.
    if (subghz_rx_active) {
        cc1101_enter_rx();
    }
    DEBUG_SERIAL.printf("CC1101 frequency set to %lu Hz\n", (unsigned long)freq_hz);
}

int8_t cc1101_get_rssi() {
    // SWRS061I section 17.3: RSSI_dec >= 128: (RSSI_dec - 256) / 2 - offset,
    // else RSSI_dec / 2 - offset; RSSI_offset = 74 dB (Table 31). The result
    // spans -138..-10.5 dBm, so clamp it to what an int8 can carry.
    uint8_t rssi_raw = cc1101_read_status(CC1101_RSSI);
    int rssi_dbm = (rssi_raw >= 128) ? ((int)rssi_raw - 256) / 2 - 74
                                     : (int)rssi_raw / 2 - 74;
    if (rssi_dbm < -128) rssi_dbm = -128;
    return (int8_t)rssi_dbm;
}

void cc1101_start_rx() {
    cc1101_enter_rx();
    subghz_rx_active = true;
    DEBUG_SERIAL.println("CC1101 RX started");
}

void cc1101_stop_rx() {
    cc1101_strobe(CC1101_SIDLE);
    subghz_rx_active = false;
    DEBUG_SERIAL.println("CC1101 RX stopped");
}

// ============================================================================
// nRF24L01+ SPI Functions
// ============================================================================

void nrf24_select() {
    digitalWrite(PIN_NRF24_CS, LOW);
}

void nrf24_deselect() {
    digitalWrite(PIN_NRF24_CS, HIGH);
}

void nrf24_ce_high() {
    digitalWrite(PIN_NRF24_CE, HIGH);
}

void nrf24_ce_low() {
    digitalWrite(PIN_NRF24_CE, LOW);
}

uint8_t nrf24_read_reg(uint8_t reg) {
    nrf24_select();
    SPI.transfer(NRF24_R_REGISTER | reg);
    uint8_t value = SPI.transfer(0xFF);
    nrf24_deselect();
    return value;
}

void nrf24_write_reg(uint8_t reg, uint8_t value) {
    nrf24_select();
    SPI.transfer(NRF24_W_REGISTER | reg);
    SPI.transfer(value);
    nrf24_deselect();
}

void nrf24_write_reg_multi(uint8_t reg, const uint8_t* data, size_t len) {
    nrf24_select();
    SPI.transfer(NRF24_W_REGISTER | reg);
    for (size_t i = 0; i < len; i++) {
        SPI.transfer(data[i]);
    }
    nrf24_deselect();
}

void nrf24_read_payload(uint8_t* data, size_t len) {
    nrf24_select();
    SPI.transfer(NRF24_R_RX_PAYLOAD);
    for (size_t i = 0; i < len; i++) {
        data[i] = SPI.transfer(0xFF);
    }
    nrf24_deselect();
}

void nrf24_write_payload(const uint8_t* data, size_t len) {
    nrf24_select();
    SPI.transfer(NRF24_W_TX_PAYLOAD);
    for (size_t i = 0; i < len; i++) {
        SPI.transfer(data[i]);
    }
    nrf24_deselect();
}

void nrf24_flush_rx() {
    nrf24_select();
    SPI.transfer(NRF24_FLUSH_RX);
    nrf24_deselect();
}

void nrf24_flush_tx() {
    nrf24_select();
    SPI.transfer(NRF24_FLUSH_TX);
    nrf24_deselect();
}

bool nrf24_init() {
    pinMode(PIN_NRF24_CS, OUTPUT);
    pinMode(PIN_NRF24_CE, OUTPUT);
    if (PIN_NRF24_IRQ >= 0) pinMode(PIN_NRF24_IRQ, INPUT);
    nrf24_deselect();
    nrf24_ce_low();

    delay(5);  // Power on reset

    // Check if nRF24 responds: CONFIG = EN_CRC | CRCO | PWR_UP (0x0E),
    // standby-I. (0x0C, written before, left PWR_UP clear.) Power-down to
    // standby takes up to 1.5 ms (Tpd2stby).
    nrf24_write_reg(NRF24_CONFIG, 0x0E);
    delay(2);

    uint8_t config = nrf24_read_reg(NRF24_CONFIG);
    if (config == 0x0E) {
        DEBUG_SERIAL.printf("nRF24L01+ detected (config 0x%02X)\n", config);

        // Configure for promiscuous sniffing
        nrf24_write_reg(NRF24_EN_AA, 0x00);       // Disable auto-ack
        nrf24_write_reg(NRF24_DYNPD, 0x00);       // Disable dynamic payload
        nrf24_write_reg(NRF24_RF_SETUP, 0x0F);    // 2Mbps, max power
        nrf24_write_reg(NRF24_RX_PW_P0, 32);      // 32 byte payload
        // The address the firmware reports must be the one the chip filters on
        nrf24_write_reg_multi(NRF24_RX_ADDR_P0, nrf24_address, 5);
        nrf24_write_reg_multi(NRF24_TX_ADDR, nrf24_address, 5);
        nrf24_flush_rx();
        nrf24_flush_tx();

        return true;
    }

    DEBUG_SERIAL.println("nRF24L01+ not detected");
    return false;
}

// Raise CE again after a register write if the receiver is meant to be on.
// W_REGISTER is "executable in power down or standby modes only" (nRF24L01+
// Product Specification v1.0, Table 20), so writes are done with CE low.
static void nrf24_resume_rx() {
    if (nrf24_sniffing) {
        nrf24_ce_high();
        delayMicroseconds(130);  // RX settling (Tstby2a)
    }
}

// The chip tunes to 2400 + channel MHz and accepts channels up to 125
// (2525 MHz). Everything above channel 83 (2483 MHz) lies outside the
// 2400-2483.5 MHz ISM band, so this firmware refuses to go there: the nRF24 is
// also a transmitter (CMD_NRF24_TX).
#define NRF24_MAX_CHANNEL 83

// Returns false (and leaves the radio alone) for a channel outside the band.
bool nrf24_set_channel(uint8_t channel) {
    if (channel > NRF24_MAX_CHANNEL) return false;
    // Report what was received on the old channel before leaving it
    check_nrf24_rx();
    nrf24_ce_low();
    nrf24_write_reg(NRF24_RF_CH, channel);
    nrf24_channel = channel;
    nrf24_resume_rx();
    DEBUG_SERIAL.printf("nRF24 channel set to %d\n", nrf24_channel);
    return true;
}

void nrf24_set_address(const uint8_t* addr) {
    // Packets still queued were matched against the old address
    check_nrf24_rx();
    nrf24_ce_low();
    memcpy(nrf24_address, addr, 5);
    nrf24_write_reg_multi(NRF24_RX_ADDR_P0, addr, 5);
    nrf24_write_reg_multi(NRF24_TX_ADDR, addr, 5);
    nrf24_resume_rx();
    DEBUG_SERIAL.printf("nRF24 address set to %02X:%02X:%02X:%02X:%02X\n",
        addr[0], addr[1], addr[2], addr[3], addr[4]);
}

void nrf24_start_rx() {
    nrf24_ce_low();
    nrf24_write_reg(NRF24_CONFIG, 0x0F);  // Power up, RX mode, enable CRC
    nrf24_flush_rx();                     // drop stale payloads
    nrf24_write_reg(NRF24_STATUS, 0x70);  // clear RX_DR / TX_DS / MAX_RT
    nrf24_sniffing = true;
    nrf24_resume_rx();
    DEBUG_SERIAL.println("nRF24 RX started");
}

void nrf24_stop_rx() {
    nrf24_ce_low();
    nrf24_sniffing = false;
    DEBUG_SERIAL.println("nRF24 RX stopped");
}

// Return to RX if sniffing was active, else standby-I (never stay in TX)
static void nrf24_after_tx() {
    nrf24_ce_low();
    if (nrf24_sniffing) {
        nrf24_write_reg(NRF24_CONFIG, 0x0F);
        nrf24_ce_high();
        delayMicroseconds(130);
    } else {
        nrf24_write_reg(NRF24_CONFIG, 0x0E);
    }
}

// Transmit one payload. Returns true once the chip reports it sent (TX_DS).
// Sends no reply itself: the command handler answers once per command.
bool nrf24_tx_packet(const uint8_t* data, size_t len) {
    if (len == 0 || len > 32) {  // nRF24 payloads are 1-32 bytes
        return false;
    }
    nrf24_ce_low();
    nrf24_write_reg(NRF24_CONFIG, 0x0E);  // Power up, PRIM_RX = 0 (TX)
    nrf24_flush_tx();
    nrf24_write_payload(data, len);
    nrf24_ce_high();
    delayMicroseconds(20);
    nrf24_ce_low();

    // Wait for TX complete or timeout
    uint32_t start = millis();
    while (millis() - start < 50) {
        uint8_t status = nrf24_read_reg(NRF24_STATUS);
        if (status & 0x20) {  // TX_DS
            nrf24_write_reg(NRF24_STATUS, 0x20);  // Clear flag
            nrf24_after_tx();
            DEBUG_SERIAL.println("nRF24 TX complete");
            return true;
        }
        if (status & 0x10) {  // MAX_RT
            nrf24_write_reg(NRF24_STATUS, 0x10);  // Clear flag
            nrf24_flush_tx();
            nrf24_after_tx();
            DEBUG_SERIAL.println("nRF24 TX max retries");
            return false;
        }
    }
    nrf24_flush_tx();
    nrf24_after_tx();
    return false;
}

// Promiscuous sniffer (receive only). Needs the helpers above.
#include "flock_nrf24_promisc.h"

// ============================================================================
// Info Response
// ============================================================================

void send_info() {
    // Build capabilities based on detected hardware.
    // CAP_WIFI_MONITOR: probe-request and deauth/disassoc monitoring between
    // scans (see wifi_service()).
    uint32_t caps = CAP_WIFI_SCAN | CAP_WIFI_MONITOR;
#if SOC_WIFI_SUPPORT_5G
    caps |= CAP_WIFI_5GHZ;
#endif

    // BLE scanning uses the ESP32's own controller (the nRF24 cannot receive
    // BLE advertisements): claimed only when that controller started.
    if (ble_available) {
        caps |= CAP_BLE_SCAN;
    }

    if (cc1101_available) {
        // No Sub-GHz TX command is implemented: do not advertise CAP_SUBGHZ_TX
        caps |= CAP_SUBGHZ_RX;
    }

    if (nrf24_available) {
        // CAP_NRF24_MOUSEJACK is no longer claimed: CMD_NRF24_MOUSEJACK was
        // removed (the Flipper builds the frames and sends CMD_NRF24_TX).
        caps |= CAP_NRF24_SNIFF | CAP_NRF24_INJECT | CAP_NRF24_PROMISC;
    }

    // No Zigbee capability (bit 11): the ESP32 has no IEEE 802.15.4 radio.
    send_radio_info(RADIO_MULTIBOARD, FIRMWARE_NAME, FIRMWARE_VERSION_MAJOR,
        FIRMWARE_VERSION_MINOR, FIRMWARE_VERSION_PATCH, caps);
}

// ============================================================================
// Command Handler
// ============================================================================
// Every command gets exactly one reply: RESP_INFO for CMD_GET_INFO,
// RESP_SUBGHZ_RSSI for CMD_SUBGHZ_GET_RSSI, otherwise ACK / NACK (or
// NRF24_TX_DONE for CMD_NRF24_TX) carrying the command ID. NACK adds a
// NackReason byte.
//
// Commands that make the board transmit, and the bounds this firmware
// enforces on them regardless of what the Flipper sends (the Flipper applies
// its own authorisation and arming checks first; nothing here relies on them):
//
//   CMD_WIFI_SCAN_START    mode 1 (active) lets the WiFi driver send its
//                          normal probe requests during network scans, one
//                          scan per WIFI_SCAN_INTERVAL_MS at most. Modes 0 / 2
//                          scan passively.
//   CMD_WIFI_PROBE         one probe request per command; SSID <= 32 bytes;
//                          <= 2 per second and <= 20 per minute; held for at
//                          most 700 ms while a scan is in progress, then
//                          NACK_BUSY (flock_wifi_monitor.h).
//   CMD_BLE_SCAN_START     scan requests only with payload [1], for at most
//                          30 s after the last such command; an empty payload
//                          is always passive; each scan burst ends after 8 s
//                          (flock_ble_scan.h).
//   CMD_NRF24_SET_CHANNEL  channel <= NRF24_MAX_CHANNEL (83 = 2483 MHz, the
//   CMD_NRF24_CONFIG       top of the 2400-2483.5 MHz ISM band); anything
//                          higher is NACK_INVALID_PARAM and the radio keeps
//                          its channel. CONFIG is all-or-nothing: the address
//                          is not changed when the channel is refused.
//   CMD_NRF24_TX           one frame of 1-32 bytes per command, at most 50 ms
//                          on air waiting for the chip. <= NRF24_TX_MAX_PER_SEC
//                          (40) frames per second and <= NRF24_TX_MAX_PER_5S
//                          (128) frames per 5 s: the Flipper's own injection
//                          limit is 64 keys (128 key-down / key-up frames) and
//                          5 s of airtime. Over the cap: NACK_RATE_LIMITED.
//                          All four nRF24 commands above are NACK_BUSY while
//                          the promiscuous sniffer runs (flock_nrf24_promisc.h):
//                          the sniffer itself never transmits.
//   CMD_NRF24_MOUSEJACK    removed. The Flipper never sent it (it sends
//                          CMD_NRF24_TX per frame), and it transmitted a whole
//                          keystroke sequence from one command while blocking
//                          loop(). NACK_UNSUPPORTED.
//
// Nothing else transmits: there is no Sub-GHz TX, no WiFi deauth / raw
// injection (CMD_WIFI_DEAUTH is NACK_UNSUPPORTED), no BLE advertising and no
// Zigbee (0x50-0x53 are NACK_UNSUPPORTED; no Zigbee capability is advertised).

#define NRF24_TX_MAX_PER_SEC 40
#define NRF24_TX_MAX_PER_5S  128

static RateWindow nrf24_tx_rate_sec = {1000, NRF24_TX_MAX_PER_SEC, 0, 0};
static RateWindow nrf24_tx_rate_5s = {5000, NRF24_TX_MAX_PER_5S, 0, 0};

void handle_command(uint8_t cmd, const uint8_t* payload, size_t len) {
    DEBUG_SERIAL.printf("Received cmd: 0x%02X, len: %d\n", cmd, (int)len);

    switch (cmd) {
        // System commands
        case CMD_PING:
            send_ack(cmd);
            break;

        case CMD_GET_INFO:
            send_info();
            break;

        case CMD_RESET:
            send_ack(cmd);
            FLIPPER_SERIAL.flush();
            delay(100);
            ESP.restart();
            break;

        // WiFi commands
        case CMD_WIFI_SCAN_START:
            // The scan itself runs from loop() (wifi_service()), so the UART
            // and the other radios stay serviced while it is in progress.
            wifi_start_scanning(payload, len);
            send_ack(cmd);
            break;

        case CMD_WIFI_SCAN_STOP:
            wifi_stop_scanning();
            send_ack(cmd);
            break;

        case CMD_WIFI_SET_CHANNEL:
            // Monitor channel: a 2.4 GHz channel the regulatory domain allows
            // (dual-band chips: also a 5 GHz channel number, 36-177) = stay
            // on that channel, 0 = hop; anything else is refused here, not
            // ACKed and then retried forever (wifi_monitor_channel_valid).
            // Network scans always cover all channels.
            if (len >= 1 && (payload[0] == 0 || wifi_monitor_channel_valid(payload[0]))) {
                scan_params.channel = payload[0];
                wifi_mon_set_fail_ms = 0;  // a new channel is tried right away
                send_ack(cmd);
            } else {
                send_nack(cmd, NACK_INVALID_PARAM);
            }
            break;

        case CMD_WIFI_PROBE:
            wifi_handle_probe_command(payload, len);
            break;

        // BLE scanning (ESP32 controller)
        case CMD_BLE_SCAN_START:
            ble_handle_scan_start(payload, len);
            break;

        case CMD_BLE_SCAN_STOP:
            ble_handle_scan_stop();
            break;

        // Sub-GHz commands (CC1101, receive only)
        case CMD_SUBGHZ_SET_FREQ:
            if (!cc1101_available) {
                send_nack(cmd, NACK_NO_HARDWARE);
            } else if (len >= 4) {
                uint32_t freq = ((uint32_t)payload[0] << 24) |
                               ((uint32_t)payload[1] << 16) |
                               ((uint32_t)payload[2] << 8) |
                               payload[3];
                cc1101_set_frequency(freq);
                send_ack(cmd);
            } else {
                send_nack(cmd, NACK_INVALID_PARAM);
            }
            break;

        case CMD_SUBGHZ_RX_START:
            if (cc1101_available) {
                cc1101_start_rx();
                send_ack(cmd);
            } else {
                send_nack(cmd, NACK_NO_HARDWARE);
            }
            break;

        case CMD_SUBGHZ_RX_STOP:
            if (cc1101_available) {
                cc1101_stop_rx();
                send_ack(cmd);
            } else {
                send_nack(cmd, NACK_NO_HARDWARE);
            }
            break;

        case CMD_SUBGHZ_GET_RSSI:
            if (cc1101_available) {
                int8_t rssi = cc1101_get_rssi();
                send_packet(RESP_SUBGHZ_RSSI, (uint8_t*)&rssi, 1);
            } else {
                send_nack(cmd, NACK_NO_HARDWARE);
            }
            break;

        // nRF24 commands
        case CMD_NRF24_SNIFF_START:
            // No payload or [0]: directed sniff on the configured address and
            // channel. [1]: promiscuous sweep (flock_nrf24_promisc.h).
            if (!nrf24_available) {
                send_nack(cmd, NACK_NO_HARDWARE);
            } else if (len >= 1 && payload[0] > 1) {
                send_nack(cmd, NACK_INVALID_PARAM);
            } else if (len >= 1 && payload[0] == 1) {
                nrf24_promisc_start();  // restarting clears the device table
                send_ack(cmd);
            } else {
                nrf24_promisc_stop();
                nrf24_start_rx();
                send_ack(cmd);
            }
            break;

        case CMD_NRF24_SNIFF_STOP:
            // Stops whichever sniffer runs
            if (nrf24_available) {
                nrf24_promisc_stop();
                nrf24_stop_rx();
                send_ack(cmd);
            } else {
                send_nack(cmd, NACK_NO_HARDWARE);
            }
            break;

        case CMD_NRF24_SET_CHANNEL:
            // [channel], 0..NRF24_MAX_CHANNEL
            if (!nrf24_available) {
                send_nack(cmd, NACK_NO_HARDWARE);
            } else if (nrf24_promisc_active) {
                send_nack(cmd, NACK_BUSY);
            } else if (len >= 1 && nrf24_set_channel(payload[0])) {
                send_ack(cmd);
            } else {
                send_nack(cmd, NACK_INVALID_PARAM);
            }
            break;

        case CMD_NRF24_SET_ADDRESS:
            if (!nrf24_available) {
                send_nack(cmd, NACK_NO_HARDWARE);
            } else if (nrf24_promisc_active) {
                send_nack(cmd, NACK_BUSY);
            } else if (len >= 5) {
                nrf24_set_address(payload);
                send_ack(cmd);
            } else {
                send_nack(cmd, NACK_INVALID_PARAM);
            }
            break;

        case CMD_NRF24_TX:
            // [frame 1..32 bytes]; rate capped (see the bounds above)
            if (!nrf24_available) {
                send_nack(cmd, NACK_NO_HARDWARE);
            } else if (nrf24_promisc_active) {
                // 2-byte address, CRC off: a frame sent now would be malformed
                send_nack(cmd, NACK_BUSY);
            } else if (len < 1 || len > 32) {
                send_nack(cmd, NACK_INVALID_PARAM);
            } else if (!rate_take(&nrf24_tx_rate_sec, &nrf24_tx_rate_5s)) {
                send_nack(cmd, NACK_RATE_LIMITED);
            } else if (nrf24_tx_packet(payload, len)) {
                send_packet(RESP_NRF24_TX_DONE, &cmd, 1);
            } else {
                send_nack(cmd, NACK_FAILED);
            }
            break;

        case CMD_NRF24_CONFIG:
            // [channel][addr0][addr1][addr2][addr3][addr4]
            if (!nrf24_available) {
                send_nack(cmd, NACK_NO_HARDWARE);
            } else if (nrf24_promisc_active) {
                send_nack(cmd, NACK_BUSY);
            } else if (len >= 6 && nrf24_set_channel(payload[0])) {
                nrf24_set_address(&payload[1]);
                send_ack(cmd);
            } else {
                send_nack(cmd, NACK_INVALID_PARAM);
            }
            break;

        // CMD_NRF24_MOUSEJACK, CMD_WIFI_DEAUTH, Sub-GHz TX, Zigbee and
        // anything unknown: not implemented
        default:
            DEBUG_SERIAL.printf("Unsupported command: 0x%02X\n", cmd);
            send_nack(cmd, NACK_UNSUPPORTED);
            break;
    }
}

// ============================================================================
// Background Tasks
// ============================================================================

void check_nrf24_rx() {
    if (!nrf24_available || !nrf24_sniffing) return;

    // Drain the RX FIFO. The chip queues up to three payloads; reading one
    // per RX_DR would strand the others until the FIFO filled and reception
    // stopped. Procedure from the nRF24L01+ Product Specification v1.0
    // (register map note c): read the payload, clear RX_DR, read FIFO_STATUS,
    // repeat while RX_EMPTY (bit 0) is clear.
    for (int n = 0; n < NRF24_RX_FIFO_DEPTH; n++) {
        if (nrf24_read_reg(NRF24_FIFO_STATUS) & 0x01) break;  // RX_EMPTY

        Nrf24Packet pkt;
        memcpy(pkt.address, nrf24_address, 5);
        pkt.channel = nrf24_channel;
        pkt.rssi = 0;  // not measured: the nRF24 has no RSSI
        pkt.payload_len = 32;

        uint8_t payload[32];
        nrf24_read_payload(payload, 32);

        // Clear RX flag
        nrf24_write_reg(NRF24_STATUS, 0x40);

        // Send packet to Flipper
        uint8_t buffer[sizeof(Nrf24Packet) + 32];
        memcpy(buffer, &pkt, sizeof(Nrf24Packet));
        memcpy(buffer + sizeof(Nrf24Packet), payload, 32);
        send_packet(RESP_NRF24_PACKET, buffer, sizeof(buffer));

        DEBUG_SERIAL.println("nRF24 packet received");
    }
}

void check_cc1101_rx() {
    if (!cc1101_available || !subghz_rx_active) return;

    // GDO0 (IOCFG0 = 0x01) is high only when the RX FIFO holds data
    if (!digitalRead(PIN_CC1101_GDO0)) {
        // Nothing to read. Make sure the radio is still receiving: if it
        // dropped to IDLE (or overflowed) with an empty FIFO, GDO0 never
        // rises again and reception would stay dead.
        static uint32_t last_state_check_ms = 0;
        uint32_t now = millis();
        if (now - last_state_check_ms >= 100) {
            last_state_check_ms = now;
            uint8_t state = cc1101_read_status(CC1101_MARCSTATE) & 0x1F;
            if (state == CC1101_MARC_IDLE || state == CC1101_MARC_RXFIFO_OVERFLOW) {
                cc1101_enter_rx();
            }
        }
        return;
    }

    uint8_t rx_status = cc1101_read_status(CC1101_RXBYTES);
    bool overflow = (rx_status & 0x80) != 0;
    uint8_t rx_bytes = rx_status & 0x7F;

    if (overflow) {
        // FIFO overflowed: data is unusable, flush and restart RX
        cc1101_enter_rx();
        return;
    }

    if (rx_bytes > 0) {
        if (rx_bytes > 64) rx_bytes = 64;

        SubGhzSignal sig;
        sig.frequency = subghz_frequency;
        sig.rssi = cc1101_get_rssi();
        sig.modulation = SUBGHZ_MOD_OOK;
        // Airtime covered by the captured bits
        sig.duration_ms = (uint16_t)(((uint32_t)rx_bytes * 8 * 1000) / CC1101_SYMBOL_RATE_BAUD);
        sig.data_len = rx_bytes;

        uint8_t buffer[sizeof(SubGhzSignal) + 64];
        memcpy(buffer, &sig, sizeof(SubGhzSignal));

        cc1101_select();
        SPI.transfer(CC1101_RXFIFO | 0xC0);  // Burst read
        for (int i = 0; i < rx_bytes; i++) {
            buffer[sizeof(SubGhzSignal) + i] = SPI.transfer(0);
        }
        cc1101_deselect();

        send_packet(RESP_SUBGHZ_SIGNAL, buffer, sizeof(SubGhzSignal) + rx_bytes);
        DEBUG_SERIAL.printf("CC1101 signal received (RSSI: %d)\n", sig.rssi);
    }

    // Re-enter RX only if the radio left it (end of packet -> IDLE by
    // default). Strobing SFRX+SRX unconditionally would abort reception.
    if ((cc1101_read_status(CC1101_MARCSTATE) & 0x1F) != CC1101_MARC_RX) {
        cc1101_enter_rx();
    }
}

// ============================================================================
// Arduino Setup and Loop
// ============================================================================

void setup() {
    // Debug serial (USB)
    USB_SERIAL.begin(115200);
    delay(100);
    DEBUG_SERIAL.println();
    DEBUG_SERIAL.println("===========================================");
    DEBUG_SERIAL.println("  Flock Multi-Board Firmware");
    DEBUG_SERIAL.println("  " BOARD_NAME " + CC1101 + nRF24L01+");
    DEBUG_SERIAL.printf("  Version %d.%d.%d, protocol version %d\n",
        FIRMWARE_VERSION_MAJOR, FIRMWARE_VERSION_MINOR, FIRMWARE_VERSION_PATCH,
        FLOCK_PROTOCOL_VERSION);
    DEBUG_SERIAL.println("===========================================");

    // Both radios share the SPI bus: drive both chip selects inactive (and
    // nRF24 CE low) before any SPI traffic, or the chip that is not being
    // addressed may see the other one's transfer with a floating CSN.
    pinMode(PIN_CC1101_CS, OUTPUT);
    digitalWrite(PIN_CC1101_CS, HIGH);
    pinMode(PIN_NRF24_CS, OUTPUT);
    digitalWrite(PIN_NRF24_CS, HIGH);
    pinMode(PIN_NRF24_CE, OUTPUT);
    digitalWrite(PIN_NRF24_CE, LOW);

    // Initialize SPI
    SPI.begin(PIN_SPI_SCK, PIN_SPI_MISO, PIN_SPI_MOSI);
    SPI.setFrequency(4000000);  // 4 MHz
    DEBUG_SERIAL.println("SPI initialized");

    // Flipper serial
    FLIPPER_SERIAL.setTxBufferSize(FLIPPER_TX_BUFFER);
    FLIPPER_SERIAL.begin(SERIAL_BAUD, SERIAL_8N1, PIN_FLIPPER_RX, PIN_FLIPPER_TX);
    DEBUG_SERIAL.printf("UART initialized (RX GPIO %d, TX GPIO %d)\n",
        PIN_FLIPPER_RX, PIN_FLIPPER_TX);

    // Initialize WiFi (scanning stays off until CMD_WIFI_SCAN_START)
    wifi_setup();
    DEBUG_SERIAL.println("WiFi initialized");

    // BLE after WiFi, so the coexistence layer sees both
    bool ble_ok = ble_setup();

    // Detect and initialize CC1101
    cc1101_available = cc1101_init();
    if (cc1101_available) {
        cc1101_set_frequency(433920000);  // Default to 433.92 MHz
    }

    // Detect and initialize nRF24L01+
    nrf24_available = nrf24_init();
    if (nrf24_available) {
        nrf24_set_channel(76);  // Default channel
    }

    // Summary
    DEBUG_SERIAL.println("-------------------------------------------");
    DEBUG_SERIAL.printf("WiFi:   READY\n");
    DEBUG_SERIAL.printf("BLE:    %s\n", ble_ok ? "READY" : "NOT AVAILABLE");
    DEBUG_SERIAL.printf("CC1101: %s\n", cc1101_available ? "READY" : "NOT FOUND");
    DEBUG_SERIAL.printf("nRF24:  %s\n", nrf24_available ? "READY" : "NOT FOUND");
    DEBUG_SERIAL.println("-------------------------------------------");
    DEBUG_SERIAL.println("Ready for Flipper connection...");
}

void loop() {
    // Commands from the Flipper
    flipper_rx_service();

    // Network scans and probe/deauth monitoring (non-blocking)
    wifi_service();

    // BLE scan bursts and queued advertising reports
    ble_service();

    // Check for incoming RF data
    check_nrf24_rx();          // directed sniffer
    nrf24_promisc_service();   // promiscuous sniffer (only one of the two runs)
    check_cc1101_rx();

    // Small delay to prevent tight loop
    delay(1);
}
