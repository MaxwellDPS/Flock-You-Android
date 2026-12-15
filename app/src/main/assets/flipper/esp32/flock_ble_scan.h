/**
 * Flock ESP32 firmware - BLE advertisement scanning on the ESP32's own radio
 *
 * Shared by flock_wifi_scanner.ino and flock_multiboard.ino (header-only: each
 * sketch is a single translation unit, so everything here is `static`).
 * Include after "flock_esp32_common.h"; call ble_setup() from setup() and
 * ble_service() from loop().
 *
 * Why raw HCI: the arduino-esp32 3.3.7 core ships the Bluedroid host for the
 * classic ESP32 (CONFIG_BT_BLUEDROID_ENABLED, no NimBLE). BLEDevice / BLEScan
 * pull that host in: together with WiFi the image is about 1.6 MB and does not
 * fit the default 4 MB partition scheme (1,310,720-byte app slot). A scanner
 * needs only four HCI commands, so this file talks to the Bluetooth controller
 * the core ships directly over its VHCI interface (esp_vhci_host_*) and links
 * no host stack. That also keeps the receive path free of heap allocation.
 *
 * ESP32-C5 (and the other chips with the newer controller): there is no VHCI
 * interface, and the core's libraries are built with the NimBLE host
 * (CONFIG_BT_NIMBLE_ENABLED), which owns the controller. On those chips this
 * file uses NimBLE's GAP discovery (ble_gap_disc) instead. Commands, limits
 * and wire records are the same on both; only the code between the
 * FLOCK_BLE_VHCI conditionals differs.
 *
 * ----------------------------------------------------------------------------
 * Commands
 * ----------------------------------------------------------------------------
 * CMD_BLE_SCAN_START (0x30)   payload: none, or [mode]
 *     (no payload)  start / restart a PASSIVE scan burst. Sent by the Flipper's
 *                   scheduler for routine scanning. Never transmits.
 *     [0]           as above, and ends an active window at once.
 *     [1]           start a burst and open an ACTIVE window: the controller
 *                   sends SCAN_REQ to scannable advertisers and reports their
 *                   scan responses. Only sent by the Flipper's probe handler
 *                   after its arming check.
 *     [other]       NACK_INVALID_PARAM
 *   Limits, enforced here whatever the Flipper sends:
 *     - a burst lasts BLE_SCAN_BURST_MS (8 s) and then stops by itself
 *       (RESP_BLE_SCAN_DONE); routine scanning continues only while the
 *       scheduler keeps sending START.
 *     - the active window closes BLE_ACTIVE_MAX_MS (30 s) after the last [1]
 *       command, on [0] and on CMD_BLE_SCAN_STOP. While it is open, bursts
 *       (also those started with an empty payload) scan actively; when it
 *       closes mid-burst the scan is restarted passive. A lost stop therefore
 *       cannot leave the board sending scan requests for more than 30 s.
 *     - active scans use a fresh non-resolvable private address per burst, not
 *       the chip's public address. If that address cannot be set the start is
 *       refused (NACK_FAILED) rather than scanning with the public address.
 *     - nothing else is ever transmitted: no advertising, no connections.
 *   Replies: ACK; NACK_NO_HARDWARE if the controller did not start;
 *   NACK_FAILED if the controller refused the scan.
 *
 * CMD_BLE_SCAN_STOP (0x31)    payload ignored. Stops scanning, closes the active
 *   window, discards queued records. Always ACK. No RESP_BLE_SCAN_DONE follows.
 *
 * ----------------------------------------------------------------------------
 * Responses
 * ----------------------------------------------------------------------------
 * RESP_BLE_DEVICE (0x30), one per advertising report (layout parsed by
 * ble_scanner_handle_external_device() in flock_bridge/scanners/ble):
 *     [0..5]   advertiser address, most significant byte first (the order it is
 *              printed in; HCI delivers it least significant byte first)
 *     [6]      address type: 0 = public, 1 = random (HCI identity types 2 / 3
 *              are reported as 0 / 1)
 *     [7]      RSSI in dBm, int8 (127 = controller had no reading)
 *     [8..9]   N = length of the data that follows, big-endian (0..31)
 *     [10..]   N bytes of AD structures exactly as received
 *   A scan response (active window only) is sent as its own record with the
 *   same address and the scan-response AD structures as its data; the Flipper's
 *   record has no field to mark it.
 *
 * RESP_BLE_SCAN_DONE (0x31), when a burst ends by itself or is replaced by the
 * next START:
 *     [0..1]   records sent to the Flipper during the burst, big-endian
 *     [2..3]   reports not sent (queue full / rate cap), big-endian, saturating
 *     [4]      bit 0: part of the burst scanned actively
 *   (The Flipper currently ignores this payload.)
 *
 * ----------------------------------------------------------------------------
 * Load
 * ----------------------------------------------------------------------------
 * The controller filters duplicates, so a device is normally reported once per
 * burst (its cache holds 20 devices; beyond that repeats can occur). Reports
 * are copied into a fixed-size queue (BLE_QUEUE_LEN) by the controller task and
 * sent from loop(), at most BLE_MAX_RECORDS_PER_SEC (20, <= 920 bytes/s of the
 * 11,520 bytes/s UART) and only when a record fits the TX buffer. Excess
 * reports are dropped and counted.
 *
 * WiFi coexistence: WiFi and Bluetooth share one 2.4 GHz radio. The core is
 * built with software coexistence (CONFIG_ESP_COEX_SW_COEXIST_ENABLE), which
 * time-slices the radio. The scan window is 40 ms of every 100 ms, leaving the
 * rest to WiFi; WiFi scans and the probe/deauth monitor still see fewer frames
 * while a BLE burst runs.
 */

#pragma once

#include <esp_bt.h>
#include <esp_random.h>
#include <freertos/FreeRTOS.h>
#include <freertos/queue.h>
#include <freertos/semphr.h>
#include "esp32-hal-bt.h"
// The core releases the Bluetooth controller's memory at boot unless a
// Bluetooth user is linked in; this header is how the core's own libraries
// say so (it sets _btLibraryInUse from a constructor).
#include "esp32-hal-bt-mem.h"

// Controller access: raw HCI over VHCI on the classic ESP32, the NimBLE host
// everywhere else (see the file comment).
#if defined(CONFIG_IDF_TARGET_ESP32)
#define FLOCK_BLE_VHCI 1
#elif defined(CONFIG_BT_NIMBLE_ENABLED)
#define FLOCK_BLE_VHCI 0
#include "nimble/nimble_port.h"
#include "nimble/nimble_port_freertos.h"
#include "host/ble_hs.h"
#else
#error "flock_ble_scan.h needs the classic ESP32 (VHCI) or a core built with NimBLE"
#endif

#define BLE_SCAN_BURST_MS         8000
#define BLE_ACTIVE_MAX_MS         30000
#define BLE_SCAN_INTERVAL_UNITS   0x00A0  // 100 ms in 0.625 ms units
#define BLE_SCAN_WINDOW_UNITS     0x0040  // 40 ms
#define BLE_QUEUE_LEN             32
#define BLE_MAX_RECORDS_PER_SEC   20
#define BLE_ADV_DATA_MAX          31      // legacy advertising PDU payload
#define BLE_HCI_CMD_TIMEOUT_MS    100
#define BLE_HCI_RESET_TIMEOUT_MS  1000
#define BLE_HCI_MAX_TIMEOUTS      3       // consecutive; then BLE is marked failed

// HCI (Bluetooth Core Specification, Vol 4, Part E, section 7)
#define HCI_H4_COMMAND            0x01
#define HCI_H4_EVENT              0x04
#define HCI_EVT_COMMAND_COMPLETE  0x0E
#define HCI_EVT_COMMAND_STATUS    0x0F
#define HCI_EVT_LE_META           0x3E
#define HCI_LE_SUBEVT_ADV_REPORT  0x02
#define HCI_OP_SET_EVENT_MASK     0x0C01
#define HCI_OP_RESET              0x0C03
#define HCI_OP_LE_SET_EVENT_MASK  0x2001
#define HCI_OP_LE_SET_RANDOM_ADDR 0x2005
#define HCI_OP_LE_SET_SCAN_PARAMS 0x200B
#define HCI_OP_LE_SET_SCAN_ENABLE 0x200C

// One advertising report, as queued by the controller task
struct BleAdvRecord {
    uint8_t addr[6];   // HCI order (least significant byte first)
    uint8_t addr_type;
    int8_t rssi;
    uint8_t len;
    uint8_t data[BLE_ADV_DATA_MAX];
};

#define BLE_DEVICE_HEADER_LEN 10

static bool ble_available = false;
static QueueHandle_t ble_queue = nullptr;
static volatile uint32_t ble_dropped = 0;
#if FLOCK_BLE_VHCI
static SemaphoreHandle_t ble_cmd_sem = nullptr;
static volatile uint16_t ble_wait_opcode = 0;
static volatile uint8_t ble_cmd_status = 0xFF;
static uint8_t ble_hci_timeouts = 0;
#endif

static bool ble_scan_on = false;          // controller is scanning
static bool ble_scan_is_active = false;   // ... and sending scan requests
static bool ble_done_pending = false;     // burst over, RESP_BLE_SCAN_DONE not sent yet
static bool ble_active_window = false;
static uint32_t ble_active_since_ms = 0;
static uint32_t ble_burst_start_ms = 0;
static uint16_t ble_burst_sent = 0;
static uint32_t ble_burst_dropped_base = 0;
static bool ble_burst_was_active = false;
static uint32_t ble_rate_window_ms = 0;
static uint8_t ble_rate_sent = 0;

#if FLOCK_BLE_VHCI

// ----------------------------------------------------------------------------
// Controller -> host. Runs in the Bluetooth controller task: no Serial output,
// no heap allocation, no blocking calls.
// ----------------------------------------------------------------------------

static void ble_hci_send_available_cb(void) {
}

static int ble_hci_recv_cb(uint8_t* data, uint16_t len) {
    // H4 event packet: [0x04][event code][parameter length][parameters...]
    if (len < 3 || data[0] != HCI_H4_EVENT) return 0;
    uint8_t evt = data[1];
    size_t plen = data[2];
    if (plen + 3 > len) return 0;
    const uint8_t* p = data + 3;

    if (evt == HCI_EVT_COMMAND_COMPLETE) {
        // [num packets][opcode lo][opcode hi][status]...
        if (plen >= 4) {
            uint16_t opcode = (uint16_t)p[1] | ((uint16_t)p[2] << 8);
            if (opcode != 0 && opcode == ble_wait_opcode) {
                ble_cmd_status = p[3];
                xSemaphoreGive(ble_cmd_sem);
            }
        }
    } else if (evt == HCI_EVT_COMMAND_STATUS) {
        // [status][num packets][opcode lo][opcode hi]
        if (plen >= 4) {
            uint16_t opcode = (uint16_t)p[2] | ((uint16_t)p[3] << 8);
            if (opcode != 0 && opcode == ble_wait_opcode) {
                ble_cmd_status = p[0];
                xSemaphoreGive(ble_cmd_sem);
            }
        }
    } else if (evt == HCI_EVT_LE_META && plen >= 2 && p[0] == HCI_LE_SUBEVT_ADV_REPORT) {
        // [subevent][num reports] then per report:
        // [event type][address type][address 6][data length][data...][rssi]
        uint8_t reports = p[1];
        size_t pos = 2;
        for (uint8_t i = 0; i < reports; i++) {
            if (pos + 9 > plen) break;
            uint8_t dlen = p[pos + 8];
            if (pos + 9 + (size_t)dlen + 1 > plen) break;

            BleAdvRecord rec;
            memcpy(rec.addr, p + pos + 2, 6);
            rec.addr_type = p[pos + 1];
            rec.len = dlen > BLE_ADV_DATA_MAX ? BLE_ADV_DATA_MAX : dlen;
            memcpy(rec.data, p + pos + 9, rec.len);
            rec.rssi = (int8_t)p[pos + 9 + dlen];
            if (xQueueSend(ble_queue, &rec, 0) != pdTRUE) {
                ble_dropped = ble_dropped + 1;
            }
            pos += 10 + (size_t)dlen;
        }
    }
    return 0;
}

static esp_vhci_host_callback_t ble_vhci_callbacks = {
    ble_hci_send_available_cb,
    ble_hci_recv_cb,
};

// ----------------------------------------------------------------------------
// Host -> controller. loop() / setup() context only.
// ----------------------------------------------------------------------------

// Send one HCI command and wait (bounded) for its Command Complete / Status.
// Returns true when the controller answered with status 0.
static bool ble_hci_cmd(uint16_t opcode, const uint8_t* params, uint8_t plen,
                        uint32_t timeout_ms) {
    uint8_t pkt[4 + 8];
    if (plen > sizeof(pkt) - 4) return false;
    pkt[0] = HCI_H4_COMMAND;
    pkt[1] = opcode & 0xFF;
    pkt[2] = opcode >> 8;
    pkt[3] = plen;
    if (plen) memcpy(pkt + 4, params, plen);

    bool can_send = true;
    uint32_t start = millis();
    while (!esp_vhci_host_check_send_available()) {
        if (millis() - start >= timeout_ms) {
            can_send = false;
            break;
        }
        delay(1);
    }
    bool answered = false;
    if (can_send) {
        xSemaphoreTake(ble_cmd_sem, 0);  // drop a stale completion
        ble_cmd_status = 0xFF;
        ble_wait_opcode = opcode;
        esp_vhci_host_send_packet(pkt, 4 + plen);
        answered = xSemaphoreTake(ble_cmd_sem, pdMS_TO_TICKS(timeout_ms)) == pdTRUE;
        ble_wait_opcode = 0;
    }

    if (answered) {
        ble_hci_timeouts = 0;
        return ble_cmd_status == 0;
    }
    // A controller that stops answering must not stall loop() on every
    // command: give up on BLE (CAP_BLE_SCAN is withdrawn from then on).
    if (++ble_hci_timeouts >= BLE_HCI_MAX_TIMEOUTS && ble_available) {
        ble_available = false;
        ble_scan_on = false;
        ble_scan_is_active = false;
        ble_active_window = false;
        DEBUG_SERIAL.println("BLE: controller stopped answering, BLE disabled");
    }
    return false;
}

static void ble_scan_disable() {
    if (!ble_scan_on) return;
    static const uint8_t off[2] = {0x00, 0x00};
    // The scan is treated as off even if the command fails: the only other
    // state the controller can be in is "already disabled".
    ble_hci_cmd(HCI_OP_LE_SET_SCAN_ENABLE, off, sizeof(off), BLE_HCI_CMD_TIMEOUT_MS);
    ble_scan_on = false;
    ble_scan_is_active = false;
}

// (Re)start scanning in the given mode. Scan parameters may only change while
// scanning is disabled.
static bool ble_scan_enable(bool active) {
    ble_scan_disable();
    if (!ble_available) return false;

    if (active) {
        // Non-resolvable private address: the two most significant bits are
        // 0, and the random part is neither all zeros nor all ones (Core
        // Specification Vol 6, Part B, 1.3.2.2). HCI order: LSB first.
        uint8_t addr[6];
        esp_fill_random(addr, sizeof(addr));
        addr[5] &= 0x3F;
        addr[0] = (addr[0] & 0xFC) | 0x02;  // a 0 bit and a 1 bit: never all 0 / all 1
        if (!ble_hci_cmd(HCI_OP_LE_SET_RANDOM_ADDR, addr, sizeof(addr), BLE_HCI_CMD_TIMEOUT_MS)) {
            return false;
        }
    }

    uint8_t params[7];
    params[0] = active ? 0x01 : 0x00;               // LE_Scan_Type
    params[1] = BLE_SCAN_INTERVAL_UNITS & 0xFF;     // LE_Scan_Interval
    params[2] = BLE_SCAN_INTERVAL_UNITS >> 8;
    params[3] = BLE_SCAN_WINDOW_UNITS & 0xFF;       // LE_Scan_Window
    params[4] = BLE_SCAN_WINDOW_UNITS >> 8;
    params[5] = active ? 0x01 : 0x00;               // Own_Address_Type: random / public (unused when passive)
    params[6] = 0x00;                               // Scanning_Filter_Policy: accept all
    if (!ble_hci_cmd(HCI_OP_LE_SET_SCAN_PARAMS, params, sizeof(params), BLE_HCI_CMD_TIMEOUT_MS)) {
        return false;
    }

    static const uint8_t on[2] = {0x01, 0x01};      // LE_Scan_Enable, Filter_Duplicates
    if (!ble_hci_cmd(HCI_OP_LE_SET_SCAN_ENABLE, on, sizeof(on), BLE_HCI_CMD_TIMEOUT_MS)) {
        return false;
    }
    ble_scan_on = true;
    ble_scan_is_active = active;
    if (active) ble_burst_was_active = true;
    return true;
}

#else  // !FLOCK_BLE_VHCI: NimBLE host

// ----------------------------------------------------------------------------
// NimBLE host -> this file. Runs in the NimBLE host task: no Serial output, no
// heap allocation, no blocking calls.
// ----------------------------------------------------------------------------

#define BLE_HOST_SYNC_TIMEOUT_MS 2000

// Withdraw CAP_BLE_SCAN when the host has not been in sync for this long.
#define BLE_HOST_LOST_MS 10000

static volatile bool ble_host_synced = false;
static volatile bool ble_host_reset_seen = false;  // set by the host task, read in loop()
static bool ble_nimble_started = false;           // nimble_port_init() succeeded
static bool ble_scan_lost = false;                // a host reset ended the running scan
static uint32_t ble_unsynced_since_ms = 0;

static void ble_nimble_on_sync(void) {
    ble_host_synced = true;
}

static void ble_nimble_on_reset(int reason) {
    (void)reason;
    ble_host_synced = false;
    ble_host_reset_seen = true;
}

static void ble_nimble_host_task(void* param) {
    (void)param;
    nimble_port_run();  // returns only after nimble_port_stop()
    nimble_port_freertos_deinit();
}

static void ble_nimble_queue_report(const ble_addr_t* addr, int8_t rssi,
                                    const uint8_t* data, uint8_t len) {
    BleAdvRecord rec;
    memcpy(rec.addr, addr->val, 6);  // least significant byte first, like HCI
    rec.addr_type = addr->type;
    rec.rssi = rssi;
    rec.len = len > BLE_ADV_DATA_MAX ? BLE_ADV_DATA_MAX : len;
    if (rec.len) memcpy(rec.data, data, rec.len);
    if (xQueueSend(ble_queue, &rec, 0) != pdTRUE) {
        ble_dropped = ble_dropped + 1;
    }
}

// One event per advertising report (and per scan response in the active
// window), legacy PDUs only. With extended advertising enabled in the core
// (not the case for core 3.3.7's C5 libraries) NimBLE reports every PDU as
// BLE_GAP_EVENT_EXT_DISC instead: its legacy PDUs are handled the same way,
// so a core update does not silently stop BLE reports.
static int ble_nimble_gap_event(struct ble_gap_event* event, void* arg) {
    (void)arg;
    if (event->type == BLE_GAP_EVENT_DISC) {
        const struct ble_gap_disc_desc* d = &event->disc;
        ble_nimble_queue_report(&d->addr, d->rssi, d->data, d->length_data);
    }
#if MYNEWT_VAL(BLE_EXT_ADV)
    else if (event->type == BLE_GAP_EVENT_EXT_DISC) {
        const struct ble_gap_ext_disc_desc* d = &event->ext_disc;
        if (d->props & BLE_HCI_ADV_LEGACY_MASK) {
            ble_nimble_queue_report(&d->addr, d->rssi, d->data, d->length_data);
        }
    }
#endif
    return 0;
}

// ----------------------------------------------------------------------------
// This file -> NimBLE host. loop() / setup() context only.
// ----------------------------------------------------------------------------

static void ble_scan_disable() {
    if (!ble_scan_on) return;
    // The scan is treated as off even if the call fails: the only other
    // state the host can be in is "not scanning".
    ble_gap_disc_cancel();
    ble_scan_on = false;
    ble_scan_is_active = false;
}

// (Re)start scanning in the given mode.
static bool ble_scan_enable(bool active) {
    ble_scan_disable();
    if (!ble_available || !ble_host_synced) return false;

    uint8_t own_addr_type = BLE_OWN_ADDR_PUBLIC;  // unused while passive
    if (active) {
        // Fresh non-resolvable private address for the scan requests
        ble_addr_t addr;
        if (ble_hs_id_gen_rnd(1, &addr) != 0 || ble_hs_id_set_rnd(addr.val) != 0) {
            return false;
        }
        own_addr_type = BLE_OWN_ADDR_RANDOM;
    }

    struct ble_gap_disc_params params;
    memset(&params, 0, sizeof(params));
    params.itvl = BLE_SCAN_INTERVAL_UNITS;
    params.window = BLE_SCAN_WINDOW_UNITS;
    params.filter_policy = 0;       // accept all
    params.limited = 0;
    params.passive = active ? 0 : 1;
    params.filter_duplicates = 1;
    // The burst length is enforced by ble_service(), as on the VHCI path
    if (ble_gap_disc(own_addr_type, BLE_HS_FOREVER, &params, ble_nimble_gap_event, nullptr) != 0) {
        return false;
    }
    ble_scan_on = true;
    ble_scan_is_active = active;
    if (active) ble_burst_was_active = true;
    return true;
}

// loop(): follow the host's sync state. A host/controller reset ends a
// running scan without telling anyone: restart it once the host is back.
// While the host is out of sync for BLE_HOST_LOST_MS, CAP_BLE_SCAN is
// withdrawn (and offered again when it returns).
static void ble_host_watch(uint32_t now) {
    if (!ble_nimble_started) return;
    if (ble_host_reset_seen) {
        ble_host_reset_seen = false;
        if (ble_scan_on) {
            ble_scan_on = false;
            ble_scan_lost = true;
        }
        DEBUG_SERIAL.println("BLE: host reset");
    }
    if (!ble_host_synced) {
        if (!ble_unsynced_since_ms) {
            ble_unsynced_since_ms = now | 1;
        } else if (ble_available && (now - ble_unsynced_since_ms) >= BLE_HOST_LOST_MS) {
            ble_available = false;
            DEBUG_SERIAL.println("BLE: host out of sync, BLE scanning withdrawn");
        }
        return;
    }
    ble_unsynced_since_ms = 0;
    if (!ble_available) {
        ble_available = true;
        DEBUG_SERIAL.println("BLE: host in sync, BLE scanning offered");
    }
    if (ble_scan_lost) {
        ble_scan_lost = false;
        if ((now - ble_burst_start_ms) < BLE_SCAN_BURST_MS && !ble_scan_enable(ble_active_window)) {
            ble_done_pending = true;
        }
    }
}

#endif  // FLOCK_BLE_VHCI

static void ble_send_scan_done() {
    uint32_t dropped = ble_dropped - ble_burst_dropped_base;
    if (dropped > 0xFFFF) dropped = 0xFFFF;
    uint8_t payload[5];
    payload[0] = ble_burst_sent >> 8;
    payload[1] = ble_burst_sent & 0xFF;
    payload[2] = dropped >> 8;
    payload[3] = dropped & 0xFF;
    payload[4] = ble_burst_was_active ? 0x01 : 0x00;
    send_packet(RESP_BLE_SCAN_DONE, payload, sizeof(payload));
    ble_done_pending = false;
}

// The active window is over when it has lasted BLE_ACTIVE_MAX_MS.
static void ble_active_window_check(uint32_t now) {
    if (ble_active_window && (now - ble_active_since_ms) >= BLE_ACTIVE_MAX_MS) {
        ble_active_window = false;
        DEBUG_SERIAL.println("BLE: active window expired, passive from here");
    }
}

// ----------------------------------------------------------------------------
// Command handlers (limits: see the block comment at the top of this file)
// ----------------------------------------------------------------------------

static void ble_handle_scan_start(const uint8_t* payload, size_t len) {
    if (!ble_available) {
        send_nack(CMD_BLE_SCAN_START, NACK_NO_HARDWARE);
        return;
    }
    if (len >= 1 && payload[0] > 1) {
        send_nack(CMD_BLE_SCAN_START, NACK_INVALID_PARAM);
        return;
    }

    uint32_t now = millis();
    if (len >= 1) {
        // Only an explicit mode byte opens (1) or closes (0) the active
        // window. An empty payload never opens it.
        ble_active_window = payload[0] == 1;
        ble_active_since_ms = now;
    }
    ble_active_window_check(now);

    // A burst still running (or finished but not yet reported) ends here
    bool previous = ble_scan_on || ble_done_pending;
    ble_scan_disable();
    if (previous) ble_send_scan_done();

    ble_burst_sent = 0;
    ble_burst_dropped_base = ble_dropped;
    ble_burst_was_active = false;
    ble_burst_start_ms = now;
    if (!ble_scan_enable(ble_active_window)) {
        ble_active_window = false;
#if !FLOCK_BLE_VHCI
        if (ble_available && !ble_host_synced) {
            // Host resyncing after a reset: retry later
            send_nack(CMD_BLE_SCAN_START, NACK_BUSY);
            return;
        }
#endif
        send_nack(CMD_BLE_SCAN_START, ble_available ? NACK_FAILED : NACK_NO_HARDWARE);
        return;
    }
    DEBUG_SERIAL.printf("BLE scan burst started (%s)\n", ble_scan_is_active ? "active" : "passive");
    send_ack(CMD_BLE_SCAN_START);
}

static void ble_handle_scan_stop() {
    ble_active_window = false;
    ble_scan_disable();
    ble_done_pending = false;
    if (ble_queue) xQueueReset(ble_queue);
    send_ack(CMD_BLE_SCAN_STOP);
}

// ----------------------------------------------------------------------------
// loop() service. Bounded: at worst a few HCI commands when a burst ends or
// the active window closes.
// ----------------------------------------------------------------------------

static void ble_service() {
    if (!ble_queue) return;
    uint32_t now = millis();
#if !FLOCK_BLE_VHCI
    ble_host_watch(now);
#endif

    ble_active_window_check(now);
    if (ble_scan_on) {
        if ((now - ble_burst_start_ms) >= BLE_SCAN_BURST_MS) {
            ble_scan_disable();
            ble_done_pending = true;
        } else if (ble_scan_is_active && !ble_active_window) {
            // Active window closed mid-burst: finish the burst passive
            if (!ble_scan_enable(false)) ble_done_pending = true;
        }
    }

    // Send queued reports: rate capped, and only when one fits the TX buffer
    if ((now - ble_rate_window_ms) >= 1000) {
        ble_rate_window_ms = now;
        ble_rate_sent = 0;
    }
    BleAdvRecord rec;
    while (ble_rate_sent < BLE_MAX_RECORDS_PER_SEC &&
           flipper_tx_has_room(BLE_DEVICE_HEADER_LEN + BLE_ADV_DATA_MAX) &&
           xQueueReceive(ble_queue, &rec, 0) == pdTRUE) {
        uint8_t out[BLE_DEVICE_HEADER_LEN + BLE_ADV_DATA_MAX];
        for (int i = 0; i < 6; i++) out[i] = rec.addr[5 - i];
        out[6] = rec.addr_type & 0x01;  // 2 / 3 (identity) -> public / random
        out[7] = (uint8_t)rec.rssi;
        out[8] = 0;
        out[9] = rec.len;
        memcpy(out + BLE_DEVICE_HEADER_LEN, rec.data, rec.len);
        send_packet(RESP_BLE_DEVICE, out, BLE_DEVICE_HEADER_LEN + rec.len);
        ble_rate_sent++;
        if (ble_burst_sent < 0xFFFF) ble_burst_sent++;
    }

    if (ble_done_pending && uxQueueMessagesWaiting(ble_queue) == 0 && flipper_tx_has_room(5)) {
        ble_send_scan_done();
    }

    static uint32_t last_drop_log_ms = 0;
    static uint32_t last_drop_logged = 0;
    if (ble_dropped != last_drop_logged && (now - last_drop_log_ms) >= 5000) {
        DEBUG_SERIAL.printf("BLE: %lu reports not sent (queue full)\n",
            (unsigned long)(ble_dropped - last_drop_logged));
        last_drop_log_ms = now;
        last_drop_logged = ble_dropped;
    }
}

// Call once from setup(). Returns true when the controller is up and scanning
// can be offered (CAP_BLE_SCAN). Leaves scanning off.
#if FLOCK_BLE_VHCI

static bool ble_setup() {
    ble_queue = xQueueCreate(BLE_QUEUE_LEN, sizeof(BleAdvRecord));
    ble_cmd_sem = xSemaphoreCreateBinary();
    if (!ble_queue || !ble_cmd_sem) return false;

    // BLE only: give Classic Bluetooth's controller memory back to the heap
    esp_bt_controller_mem_release(ESP_BT_MODE_CLASSIC_BT);
    if (!btStartMode(BT_MODE_BLE)) {
        DEBUG_SERIAL.println("BLE: controller failed to start");
        return false;
    }
    if (esp_vhci_host_register_callback(&ble_vhci_callbacks) != ESP_OK) {
        DEBUG_SERIAL.println("BLE: VHCI callback registration failed");
        return false;
    }

    ble_available = true;  // ble_hci_cmd() clears it if the controller is silent
    bool ok = ble_hci_cmd(HCI_OP_RESET, nullptr, 0, BLE_HCI_RESET_TIMEOUT_MS);
    // Event Mask: the defaults plus bit 61 (LE Meta event), which is off by
    // default. LE Event Mask: bit 1 only (LE Advertising Report).
    static const uint8_t event_mask[8] = {0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0x1F, 0x00, 0x20};
    static const uint8_t le_event_mask[8] = {0x02, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00};
    ok = ok && ble_hci_cmd(HCI_OP_SET_EVENT_MASK, event_mask, sizeof(event_mask), BLE_HCI_CMD_TIMEOUT_MS);
    ok = ok && ble_hci_cmd(HCI_OP_LE_SET_EVENT_MASK, le_event_mask, sizeof(le_event_mask), BLE_HCI_CMD_TIMEOUT_MS);
    if (!ok) {
        DEBUG_SERIAL.println("BLE: controller did not accept HCI setup");
        ble_available = false;
    }
    return ble_available;
}

#else  // !FLOCK_BLE_VHCI: NimBLE host

static bool ble_setup() {
    ble_queue = xQueueCreate(BLE_QUEUE_LEN, sizeof(BleAdvRecord));
    if (!ble_queue) return false;

    // Starts the controller and the host
    if (nimble_port_init() != ESP_OK) {
        DEBUG_SERIAL.println("BLE: NimBLE failed to start");
        return false;
    }
    ble_nimble_started = true;  // a late sync still offers BLE (ble_host_watch)
    ble_hs_cfg.sync_cb = ble_nimble_on_sync;
    ble_hs_cfg.reset_cb = ble_nimble_on_reset;
    nimble_port_freertos_init(ble_nimble_host_task);

    uint32_t start = millis();
    while (!ble_host_synced && (millis() - start) < BLE_HOST_SYNC_TIMEOUT_MS) {
        delay(10);
    }
    if (!ble_host_synced) {
        DEBUG_SERIAL.println("BLE: host did not sync with the controller");
        return false;
    }
    ble_available = true;
    return true;
}

#endif  // FLOCK_BLE_VHCI
