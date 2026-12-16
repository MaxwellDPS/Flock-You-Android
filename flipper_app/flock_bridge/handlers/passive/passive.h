/**
 * Passive listeners - configuration handlers
 *
 * The phone starts and stops a passive listener with one of the config
 * messages 0x20-0x22, 0x26, 0x27. flock_passive_handle_config() parses the message, calls
 * the backend and ALWAYS answers with one FlockMsgTypePassiveStatus frame, so
 * the phone never has to guess what the Flipper did.
 *
 * Passive listeners only receive. They do not need the active-probe arm
 * (flock_bridge_probes_armed) and must never key a transmitter.
 *
 * Threading: called from the message dispatcher holding app->dispatch_mutex
 * but NOT app->mutex (like the probe handlers), because the backends take the
 * scheduler's radio control lock. Replies go through
 * flock_passive_send_status(), which takes app->mutex around the shared
 * tx_buffer. Results (activity windows, sniffed devices, loop measurements)
 * are sent from other threads and take app->mutex the same way.
 */

#pragma once

#include "../../flock_bridge_app.h"
#include "../../protocol/flock_protocol.h"

/** True for the passive config message types (0x20-0x22, 0x26, 0x27; not 0x23-0x25). */
bool flock_passive_is_config_message(uint8_t type);

/**
 * Handle one passive config frame and reply with PassiveStatus.
 * @param msg_type  message type of the frame (a passive config type)
 * @param buffer    the complete frame (header + payload)
 */
void flock_passive_handle_config(
    FlockBridgeApp* app,
    uint8_t msg_type,
    const uint8_t* buffer,
    size_t len);

/** Send a PassiveStatus frame. Takes app->mutex: do not hold it. */
void flock_passive_send_status(
    FlockBridgeApp* app,
    uint8_t config_msg_type,
    uint8_t probe_type,
    uint8_t status);

/**
 * Stop every passive listener and return the radios to normal scanning.
 * Sends nothing to the phone. Called
 *  - when the last link to the phone is lost: nobody is left to hear a
 *    listener, and the loop listener holds a thread, LPTIM2 and a sleep
 *    inhibit. The link callbacks only post FlockBridgeEventLinkLost; the
 *    call is made from the app's main (view dispatcher) thread, holding
 *    app->dispatch_mutex, see flock_bridge.c;
 *  - when the app exits, before the scanners are stopped and freed.
 * The caller must not hold app->mutex (backends take the radio control lock,
 * and the loop thread takes app->mutex to send), and no config handler may
 * run at the same time (hold app->dispatch_mutex, or have the RX threads
 * joined). Can take about a second: the nRF24 stop waits for the board's ACK.
 */
void flock_passive_stop_all(FlockBridgeApp* app);

// ============================================================================
// Backends - one file each. Every function returns the FlockPassiveStatusCode
// that flock_passive_handle_config() sends back; none of them replies itself.
// ============================================================================

/** passive_subghz.c - Sub-GHz listener profiles (0x20). */
uint8_t flock_passive_subghz_config(FlockBridgeApp* app, const FlockSubGhzConfigPayload* config);

/** passive_ir.c - Opticom strobe detector (0x21). */
uint8_t flock_passive_ir_config(FlockBridgeApp* app, bool enable);

/** passive_nrf24.c - nRF24 promiscuous sniffer on the external radio (0x22). */
uint8_t flock_passive_nrf24_config(FlockBridgeApp* app, bool enable);

/** passive_gpio.c - inductive-loop frequency measurement (0x26). window_ms is already 100-2000. */
uint8_t flock_passive_gpio_config(FlockBridgeApp* app, bool enable, uint16_t window_ms);

/**
 * passive_gpio.c - true while the loop listener runs, i.e. while it owns PC0.
 * The Wiegand probe (D0 = PC0) refuses to transmit while this is true. Call
 * from the message dispatcher (it serialises probes and listener configs).
 */
bool flock_passive_gpio_is_listening(void);

/** passive_nfc.c - ISO 15693 UID reporting (0x27). */
uint8_t flock_passive_nfc_config(FlockBridgeApp* app, bool enable);
