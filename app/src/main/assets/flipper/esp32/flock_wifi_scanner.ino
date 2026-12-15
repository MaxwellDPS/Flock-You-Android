/**
 * Flock WiFi Scanner - ESP32 Firmware
 *
 * This firmware runs on an ESP32 connected to a Flipper Zero via UART.
 * It provides the WiFi scanning / monitoring and BLE advertisement scanning
 * that the Flipper Zero lacks.
 *
 * Connections:
 *   ESP32 TX (GPIO 17) -> Flipper RX (Pin 14)
 *   ESP32 RX (GPIO 16) -> Flipper TX (Pin 13)
 *   ESP32 GND -> Flipper GND
 *   ESP32 3.3V -> Flipper 3.3V (or external power)
 *
 * ESP32-C5 (dual-band, scans 2.4 and 5 GHz): GPIO 5 is TX, GPIO 4 is RX.
 *
 * Protocol: Binary protocol matching external_radio.h
 *   [0xAA][LEN_H][LEN_L][CMD][PAYLOAD...][CRC8]
 *
 * Files (keep them together; the Arduino build needs the sketch in a folder
 * named flock_wifi_scanner with the three headers beside it):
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

// ============================================================================
// Configuration
// ============================================================================

#define SERIAL_BAUD 115200
#if defined(CONFIG_IDF_TARGET_ESP32C5)
// ESP32-C5: GPIO 16-22 do not exist and there is no Serial2. UART1 on two
// free pins (not strapping, not USB 13/14, not the UART0 boot log 11/12).
#define FLIPPER_SERIAL Serial1
#define PIN_FLIPPER_RX 4
#define PIN_FLIPPER_TX 5
#else
#define FLIPPER_SERIAL Serial2
#define PIN_FLIPPER_RX 16
#define PIN_FLIPPER_TX 17
#endif
#define USB_SERIAL Serial       // log output and USB test link

// 1.2.0: protocol version 1 (see flock_esp32_common.h)
// 1.3.0: SCAN_DONE status byte, CAP_WIFI_5GHZ, probe sent during a scan,
//        dual-band monitor hop, refused monitor channels NACKed
#define FIRMWARE_VERSION_MAJOR 1
#define FIRMWARE_VERSION_MINOR 3
#define FIRMWARE_VERSION_PATCH 0
#define FIRMWARE_NAME "FlockESP32"

// Pause between the end of one network scan and the start of the next.
// Probe/deauth monitoring runs in this gap.
#define WIFI_SCAN_INTERVAL_MS ((uint32_t)scan_params.dwell_time_ms + 2000)

#include "flock_esp32_common.h"
#include "flock_wifi_monitor.h"
#include "flock_ble_scan.h"

// ============================================================================
// Info Response
// ============================================================================

void send_info() {
    // CAP_WIFI_MONITOR: probe-request and deauth/disassoc monitoring between
    // scans (see wifi_service()). CAP_BLE_SCAN only when the Bluetooth
    // controller actually started. No Zigbee: the ESP32 has no 802.15.4 radio.
    uint32_t caps = CAP_WIFI_SCAN | CAP_WIFI_MONITOR;
#if SOC_WIFI_SUPPORT_5G
    caps |= CAP_WIFI_5GHZ;
#endif
    if (ble_available) caps |= CAP_BLE_SCAN;
    send_radio_info(RADIO_ESP32, FIRMWARE_NAME, FIRMWARE_VERSION_MAJOR,
        FIRMWARE_VERSION_MINOR, FIRMWARE_VERSION_PATCH, caps);
}

// ============================================================================
// Command Handler
// ============================================================================
// Every command gets exactly one reply: RESP_INFO for CMD_GET_INFO, otherwise
// ACK or NACK carrying the command ID (NACK adds a NackReason byte).
//
// Commands that make the board transmit, and the bounds this firmware
// enforces on them regardless of what the Flipper sends:
//
//   CMD_WIFI_SCAN_START  mode 1 (active) lets the WiFi driver send its normal
//                        probe requests during network scans, one scan per
//                        WIFI_SCAN_INTERVAL_MS at most. Modes 0 / 2 scan
//                        passively.
//   CMD_WIFI_PROBE       one probe request per command; SSID <= 32 bytes;
//                        <= 2 per second and <= 20 per minute; held for at
//                        most 700 ms while a scan is in progress, then
//                        NACK_BUSY (flock_wifi_monitor.h).
//   CMD_BLE_SCAN_START   scan requests only with payload [1], for at most 30 s
//                        after the last such command; an empty payload is
//                        always passive; each scan burst ends after 8 s
//                        (flock_ble_scan.h).
//
// Nothing else transmits. CMD_WIFI_DEAUTH, CMD_WIFI_SET_MODE, the Sub-GHz,
// nRF24 and Zigbee (0x50-0x53) commands are not implemented here and get
// NACK_UNSUPPORTED.

void handle_command(uint8_t cmd, const uint8_t* payload, size_t len) {
    DEBUG_SERIAL.printf("Received cmd: 0x%02X, len: %d\n", cmd, (int)len);

    switch (cmd) {
        case CMD_PING:
            send_ack(cmd);
            break;

        case CMD_GET_INFO:
            send_info();
            break;

        case CMD_RESET:
            send_ack(cmd);
            FLIPPER_SERIAL.flush();
            ESP.restart();
            break;

        case CMD_WIFI_SCAN_START:
            // The scan itself runs from loop() (wifi_service())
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
                DEBUG_SERIAL.printf("Monitor channel set to %d\n", scan_params.channel);
                send_ack(cmd);
            } else {
                send_nack(cmd, NACK_INVALID_PARAM);
            }
            break;

        case CMD_WIFI_PROBE:
            wifi_handle_probe_command(payload, len);
            break;

        case CMD_BLE_SCAN_START:
            ble_handle_scan_start(payload, len);
            break;

        case CMD_BLE_SCAN_STOP:
            ble_handle_scan_stop();
            break;

        default:
            DEBUG_SERIAL.printf("Unsupported command: 0x%02X\n", cmd);
            send_nack(cmd, NACK_UNSUPPORTED);
            break;
    }
}

// ============================================================================
// Arduino Setup and Loop
// ============================================================================

void setup() {
    // Debug serial (USB)
    USB_SERIAL.begin(115200);
    DEBUG_SERIAL.println();
    DEBUG_SERIAL.println("=== Flock WiFi Scanner ESP32 ===");
    DEBUG_SERIAL.printf("Firmware v%d.%d.%d, protocol version %d\n",
        FIRMWARE_VERSION_MAJOR, FIRMWARE_VERSION_MINOR, FIRMWARE_VERSION_PATCH,
        FLOCK_PROTOCOL_VERSION);

    // Flipper serial
    FLIPPER_SERIAL.setTxBufferSize(FLIPPER_TX_BUFFER);
    FLIPPER_SERIAL.begin(SERIAL_BAUD, SERIAL_8N1, PIN_FLIPPER_RX, PIN_FLIPPER_TX);
    DEBUG_SERIAL.printf("UART initialized (RX GPIO %d, TX GPIO %d)\n",
        PIN_FLIPPER_RX, PIN_FLIPPER_TX);

    wifi_setup();
    DEBUG_SERIAL.println("WiFi initialized");

    // BLE after WiFi, so the coexistence layer sees both
    DEBUG_SERIAL.printf("BLE: %s\n", ble_setup() ? "READY" : "NOT AVAILABLE");

    DEBUG_SERIAL.println("Ready for Flipper connection...");
}

void loop() {
    // Commands from the Flipper
    flipper_rx_service();

    // Network scans and probe/deauth monitoring (non-blocking)
    wifi_service();

    // BLE scan bursts and queued advertising reports
    ble_service();

    // Small delay to prevent tight loop
    delay(1);
}
