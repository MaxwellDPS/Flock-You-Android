#pragma once

#include <furi.h>
#include <furi_hal.h>
#include <furi_hal_serial.h>

// ============================================================================
// External Radio Manager
// ============================================================================
// Manages communication with external radio modules connected via UART/GPIO:
// - ESP32 for WiFi scanning
// - CC1101 modules for extended Sub-GHz
// - nRF24 modules for extended BLE
//
// The Flipper Zero GPIO header provides:
// - Pin 13 (TX) / Pin 14 (RX) - USART1
// - Pin 15 (TX) / Pin 16 (RX) - USART2 (LPUART)
// - 3.3V and GND

// ============================================================================
// Radio Types
// ============================================================================

typedef enum {
    ExternalRadioNone = 0,
    ExternalRadioESP32,         // ESP32 for WiFi (most common)
    ExternalRadioESP8266,       // ESP8266 for WiFi (legacy)
    ExternalRadioCC1101,        // CC1101 for extended Sub-GHz
    ExternalRadioNRF24,         // nRF24L01+ for 2.4GHz
    ExternalRadioCC2500,        // CC2500 for 2.4GHz
    ExternalRadioSX1276,        // SX1276/78 for LoRa
    ExternalRadioMultiBoard = 10, // Multi-radio board (ESP32+CC1101+nRF24)
} ExternalRadioType;

typedef enum {
    ExternalRadioStateDisconnected,
    ExternalRadioStateConnecting,
    ExternalRadioStateConnected,
    ExternalRadioStateError,
} ExternalRadioState;

// ============================================================================
// UART Protocol for External Radios
// ============================================================================
// Simple binary protocol for communication:
// [START][LEN_H][LEN_L][CMD][PAYLOAD...][CRC8]
// START = 0xAA
// LEN = payload length (16-bit, big-endian)
// CMD = command byte
// CRC8 = XOR of all bytes except START
//
// ACK, NACK and nRF24 TX-done replies carry the ID of the command they answer
// as their first payload byte (ESP32 firmware FlockESP32 >= 1.1.0, FlockMulti
// >= 2.1.0). Older firmware sends them with an empty payload; such a reply is
// attributed to whichever command is currently being waited for.
// From protocol version 1 a NACK carries a second byte, ExtRadioNackReason.

#define EXT_RADIO_START_BYTE 0xAA
#define EXT_RADIO_MAX_PAYLOAD 512
#define EXT_RADIO_TIMEOUT_MS 1000
#define EXT_RADIO_HEARTBEAT_MS 5000

// Command types (Flipper -> External)
typedef enum {
    ExtRadioCmdPing = 0x01,
    ExtRadioCmdGetInfo = 0x02,
    ExtRadioCmdReset = 0x03,

    // WiFi commands (0x10-0x1F)
    ExtRadioCmdWifiScanStart = 0x10,
    ExtRadioCmdWifiScanStop = 0x11,
    ExtRadioCmdWifiSetChannel = 0x12,
    ExtRadioCmdWifiSetMode = 0x13,
    ExtRadioCmdWifiDeauth = 0x14,  // For testing only
    ExtRadioCmdWifiProbe = 0x15,

    // Sub-GHz commands for external CC1101 (0x20-0x2F)
    ExtRadioCmdSubGhzSetFreq = 0x20,
    ExtRadioCmdSubGhzSetMod = 0x21,
    ExtRadioCmdSubGhzRxStart = 0x22,
    ExtRadioCmdSubGhzRxStop = 0x23,
    ExtRadioCmdSubGhzTxStart = 0x24,
    ExtRadioCmdSubGhzTxStop = 0x25,
    ExtRadioCmdSubGhzGetRssi = 0x26,
    ExtRadioCmdSubGhzSetPreset = 0x27,

    // BLE commands for external nRF24/CC2500 (0x30-0x3F)
    ExtRadioCmdBleScanStart = 0x30,
    ExtRadioCmdBleScanStop = 0x31,
    ExtRadioCmdBleSetChannel = 0x32,

    // nRF24 specific commands (0x40-0x4F)
    // SniffStart payload: none or [0] = directed sniff on the configured
    // address / channel (ExtRadioRespNrf24Packet); [1] = promiscuous sweep,
    // receive only (needs EXT_RADIO_CAP_NRF24_PROMISC; ExtRadioRespNrf24Device)
    ExtRadioCmdNrf24SniffStart = 0x40,
    ExtRadioCmdNrf24SniffStop = 0x41,
    ExtRadioCmdNrf24SetChannel = 0x42,
    ExtRadioCmdNrf24SetAddress = 0x43,
    ExtRadioCmdNrf24Tx = 0x44,
    ExtRadioCmdNrf24Config = 0x45,
    ExtRadioCmdNrf24Mousejack = 0x46,

    // Zigbee commands (0x50-0x5F)
    ExtRadioCmdZigbeeScanStart = 0x50,
    ExtRadioCmdZigbeeScanStop = 0x51,
    ExtRadioCmdZigbeeBeacon = 0x52,
    ExtRadioCmdZigbeeSetChannel = 0x53,
} ExtRadioCommand;

// Response types (External -> Flipper)
typedef enum {
    ExtRadioRespAck = 0x01,
    ExtRadioRespNack = 0x02,
    ExtRadioRespInfo = 0x03,

    // WiFi responses (0x10-0x1F)
    ExtRadioRespWifiNetwork = 0x10,
    ExtRadioRespWifiScanDone = 0x11,
    ExtRadioRespWifiProbe = 0x12,
    ExtRadioRespWifiDeauth = 0x13,
    // 0x14 (raw WiFi frame) is not used: no board firmware sends it

    // Sub-GHz responses (0x20-0x2F)
    ExtRadioRespSubGhzSignal = 0x20,
    ExtRadioRespSubGhzRssi = 0x21,
    // 0x22 (raw sub-GHz capture) is not used: no board firmware sends it.
    // A capture arrives as ExtRadioRespSubGhzSignal and reaches the phone as
    // an "EXT RAW" scan result (scheduler_handle_ext_subghz_signal).

    // BLE responses (0x30-0x3F)
    ExtRadioRespBleDevice = 0x30,
    ExtRadioRespBleScanDone = 0x31,

    // nRF24 responses (0x40-0x4F)
    ExtRadioRespNrf24Packet = 0x40,
    ExtRadioRespNrf24SniffDone = 0x41,
    ExtRadioRespNrf24TxDone = 0x42,
    ExtRadioRespNrf24Device = 0x43,  // promiscuous sniffer: ExtNrf24Device
} ExtRadioResponse;

// ============================================================================
// Data Structures
// ============================================================================

// Radio info response
// Wire format: must match `RadioInfo` in the ESP32 firmware (24 bytes).
// `type` is one byte on the wire; do not declare it as the enum, whose size
// depends on compiler flags (-fshort-enums).
typedef struct __attribute__((packed)) {
    uint8_t type; // ExternalRadioType
    uint8_t version_major;
    uint8_t version_minor;
    uint8_t version_patch;
    char name[16];
    uint32_t capabilities;
} ExtRadioInfo;

// Firmware protocol (feature) version
// -----------------------------------
// Carried in bits 24..31 of the `capabilities` word of the GetInfo reply, so
// ExtRadioInfo keeps its 24-byte layout. The manager strips it from
// `capabilities` and exposes it via external_radio_get_protocol_version().
// Must match FLOCK_PROTOCOL_VERSION in esp32_firmware/flock_esp32_common.h.
//
//   0  firmware that predates the field (FlockESP32 <= 1.1.x, FlockMulti <=
//      2.1.x). It may claim EXT_RADIO_CAP_WIFI_MONITOR without reporting
//      deauth / probe frames, NACKs BLE scan commands, may send ACK / NACK
//      with an empty payload and applies no transmit bounds of its own.
//   1  FlockESP32 1.2.0 / FlockMulti 2.2.0: probe + deauth monitoring, BLE
//      scanning on the ESP32 controller, NACK reason byte, firmware-side
//      bounds on every transmit command.
#define EXT_RADIO_PROTOCOL_VERSION_SHIFT 24
#define EXT_RADIO_CAPABILITIES_MASK 0x00FFFFFFUL
// What this app was written against. An attached board reporting less is
// flagged by external_radio_firmware_outdated().
#define EXT_RADIO_PROTOCOL_VERSION_EXPECTED 1

// Second payload byte of a NACK (protocol version >= 1)
typedef enum {
    ExtRadioNackUnspecified = 0x00,  // also: firmware sent no reason
    ExtRadioNackUnsupported = 0x01,  // command not implemented by the firmware
    ExtRadioNackInvalidParam = 0x02, // malformed payload / outside the firmware's bounds
    ExtRadioNackBusy = 0x03,         // radio busy (e.g. WiFi scan in progress); retry later
    ExtRadioNackRateLimited = 0x04,  // firmware transmit rate cap reached; retry later
    ExtRadioNackNoHardware = 0x05,   // the radio the command needs is absent / did not start
    ExtRadioNackFailed = 0x06,       // the radio tried and the operation failed
} ExtRadioNackReason;

// Capability flags
#define EXT_RADIO_CAP_WIFI_SCAN      (1 << 0)
#define EXT_RADIO_CAP_WIFI_MONITOR   (1 << 1)
#define EXT_RADIO_CAP_WIFI_DEAUTH    (1 << 2)
#define EXT_RADIO_CAP_WIFI_INJECT    (1 << 3)
#define EXT_RADIO_CAP_SUBGHZ_RX      (1 << 4)
#define EXT_RADIO_CAP_SUBGHZ_TX      (1 << 5)
#define EXT_RADIO_CAP_BLE_SCAN       (1 << 6)
#define EXT_RADIO_CAP_BLE_ADV        (1 << 7)
#define EXT_RADIO_CAP_NRF24_SNIFF    (1 << 8)
#define EXT_RADIO_CAP_NRF24_INJECT   (1 << 9)
#define EXT_RADIO_CAP_NRF24_MOUSEJACK (1 << 10)
#define EXT_RADIO_CAP_ZIGBEE         (1 << 11)
// WiFi scan and monitor cover 5 GHz too (dual-band chip such as the ESP32-C5)
#define EXT_RADIO_CAP_WIFI_5GHZ      (1 << 12)
// ExtRadioCmdNrf24SniffStart [1] sweeps promiscuously and reports
// ExtRadioRespNrf24Device (FlockMulti >= 2.4.0). EXT_RADIO_CAP_NRF24_SNIFF
// alone is also set by older firmware, whose sniffer only listens on one
// configured address and reports nothing useful for device discovery.
#define EXT_RADIO_CAP_NRF24_PROMISC  (1 << 13)

// WiFi network from external radio
typedef struct __attribute__((packed)) {
    char ssid[33];
    uint8_t bssid[6];
    int8_t rssi;
    uint8_t channel;
    uint8_t security;
    uint8_t hidden;
    uint16_t frame_count;   // Beacon/probe count during scan
} ExtWifiNetwork;

// WiFi probe request
typedef struct __attribute__((packed)) {
    uint8_t sta_mac[6];
    char ssid[33];
    int8_t rssi;
    uint8_t channel;
    uint32_t timestamp;
} ExtWifiProbe;

// WiFi deauth detected
typedef struct __attribute__((packed)) {
    uint8_t bssid[6];
    uint8_t target_mac[6];
    uint8_t reason;
    int8_t rssi;
    uint32_t count;
} ExtWifiDeauth;

// Sub-GHz signal from external CC1101
typedef struct __attribute__((packed)) {
    uint32_t frequency;
    int8_t rssi;
    uint8_t modulation;
    uint16_t duration_ms;
    uint16_t data_len;
    // Raw data follows
} ExtSubGhzSignal;

// nRF24 packet from external module
typedef struct __attribute__((packed)) {
    uint8_t address[5];
    uint8_t channel;
    int8_t rssi;
    uint8_t payload_len;
    // Payload follows
} ExtNrf24Packet;

// Device found by the promiscuous nRF24 sniffer (ExtRadioRespNrf24Device).
// Wire format: must match `Nrf24DeviceRecord` in the ESP32 firmware
// (flock_nrf24_promisc.h), 11 bytes. Deliberately the layout of the
// Flipper -> phone FlockNrf24Device.
typedef struct __attribute__((packed)) {
    uint8_t address[5];     // on-air order (first byte received first)
    uint8_t address_len;    // 5
    uint8_t channel;        // 2400 + channel MHz, where it was last heard
    uint16_t packet_count;  // CRC-valid frames since the sniffer started (LE)
    uint8_t device_type;    // FLOCK_NRF24_DEVICE_*; 0 unless a payload matched a published signature
    uint8_t flags;          // FLOCK_NRF24_FLAG_*
} ExtNrf24Device;

// ============================================================================
// External Radio Manager
// ============================================================================

typedef struct ExternalRadioManager ExternalRadioManager;

// Callback types
typedef void (*ExtRadioConnectCallback)(ExternalRadioType type, void* context);
typedef void (*ExtRadioDisconnectCallback)(void* context);
typedef void (*ExtRadioDataCallback)(uint8_t cmd, const uint8_t* data, size_t len, void* context);

// Configuration
typedef struct {
    FuriHalSerialId serial_id;     // Which UART to use
    uint32_t baud_rate;            // Default: 115200

    ExtRadioConnectCallback on_connect;
    ExtRadioDisconnectCallback on_disconnect;
    ExtRadioDataCallback on_data;
    void* callback_context;
} ExternalRadioConfig;

// ============================================================================
// API
// ============================================================================

/**
 * Allocate external radio manager.
 */
ExternalRadioManager* external_radio_alloc(void);

/**
 * Free external radio manager.
 */
void external_radio_free(ExternalRadioManager* manager);

/**
 * Configure the manager.
 */
void external_radio_configure(
    ExternalRadioManager* manager,
    const ExternalRadioConfig* config);

/**
 * Start the manager (opens UART, begins detection).
 */
bool external_radio_start(ExternalRadioManager* manager);

/**
 * Stop the manager.
 */
void external_radio_stop(ExternalRadioManager* manager);

/**
 * Check if an external radio is connected.
 */
bool external_radio_is_connected(ExternalRadioManager* manager);

/**
 * Get the connected radio type.
 */
ExternalRadioType external_radio_get_type(ExternalRadioManager* manager);

/**
 * Get the radio state.
 */
ExternalRadioState external_radio_get_state(ExternalRadioManager* manager);

/**
 * Get radio info (call after connected).
 */
bool external_radio_get_info(ExternalRadioManager* manager, ExtRadioInfo* info);

/**
 * Get radio capabilities (EXT_RADIO_CAP_* only; the protocol version bits are
 * not included).
 */
uint32_t external_radio_get_capabilities(ExternalRadioManager* manager);

/**
 * Firmware protocol version of the connected radio (see
 * EXT_RADIO_PROTOCOL_VERSION_EXPECTED). 0 for firmware that predates the
 * field, and while no radio has answered GetInfo.
 */
uint8_t external_radio_get_protocol_version(ExternalRadioManager* manager);

/**
 * True when a radio is connected, has answered GetInfo, and its firmware
 * protocol version is lower than EXT_RADIO_PROTOCOL_VERSION_EXPECTED: features
 * this app relies on (deauth / probe monitoring, BLE scanning, firmware-side
 * transmit bounds) may be missing even where a capability bit is set. Logged
 * once per connection; callers should show it to the user.
 */
bool external_radio_firmware_outdated(ExternalRadioManager* manager);

/**
 * Reason byte of the most recent NACK that completed a
 * external_radio_send_command_wait_ack() / external_radio_send_command_sync()
 * call. Read it right after that call returned ExtRadioAckNack / false.
 * ExtRadioNackUnspecified when the firmware sent no reason.
 */
ExtRadioNackReason external_radio_get_last_nack_reason(ExternalRadioManager* manager);

/**
 * Send a command to the external radio.
 */
bool external_radio_send_command(
    ExternalRadioManager* manager,
    ExtRadioCommand cmd,
    const uint8_t* payload,
    size_t payload_len);

/**
 * Send a command and wait for response.
 *
 * @param response           Buffer for the response payload (may be NULL)
 * @param response_capacity  Size of `response` in bytes; longer replies are truncated
 * @param response_len       Receives the number of bytes copied (may be NULL)
 */
bool external_radio_send_command_sync(
    ExternalRadioManager* manager,
    ExtRadioCommand cmd,
    const uint8_t* payload,
    size_t payload_len,
    uint8_t* response,
    size_t response_capacity,
    size_t* response_len,
    uint32_t timeout_ms);

typedef enum {
    ExtRadioAckOk,          // ACK (or nRF24 TX done) received
    ExtRadioAckNack,        // Radio answered NACK
    ExtRadioAckTimeout,     // No answer within timeout
    ExtRadioAckSendFailed,  // Not running / busy / UART error
} ExtRadioAckResult;

/**
 * Send a command and wait for the radio's ACK / NACK (or nRF24 TX-done) reply.
 * Other frames received meanwhile are dispatched normally.
 * Must not be called from the external radio worker thread or its callbacks.
 */
ExtRadioAckResult external_radio_send_command_wait_ack(
    ExternalRadioManager* manager,
    ExtRadioCommand cmd,
    const uint8_t* payload,
    size_t payload_len,
    uint32_t timeout_ms);

/**
 * Register the data callback for asynchronous frames (overrides config.on_data).
 * The callback is invoked from the external radio worker thread, never from
 * the UART ISR, so it may take mutexes. Register before external_radio_start().
 */
void external_radio_set_data_callback(
    ExternalRadioManager* manager,
    ExtRadioDataCallback callback,
    void* context);

/**
 * Register the consumer of the nRF24 sniffer's frames (ExtRadioRespNrf24Packet,
 * ExtRadioRespNrf24SniffDone, ExtRadioRespNrf24Device). While one is
 * registered these frames go to it instead of the general data callback.
 * Invoked from the external radio worker thread (may take mutexes; must not
 * send commands that wait for a reply). Pass NULL to unregister. May be
 * called while the manager is running.
 */
void external_radio_set_nrf24_callback(
    ExternalRadioManager* manager,
    ExtRadioDataCallback callback,
    void* context);

/**
 * Get the radio type name.
 */
const char* external_radio_get_type_name(ExternalRadioType type);

/**
 * Calculate CRC8 for packet.
 */
uint8_t external_radio_calc_crc8(const uint8_t* data, size_t len);
