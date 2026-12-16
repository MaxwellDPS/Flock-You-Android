/**
 * Passive listeners - nRF24 promiscuous sniffer (FlockMsgTypeNrf24Config, 0x22)
 *
 * Starts and stops the promiscuous sniffer of the external multi-radio board
 * (ExtRadioCmdNrf24SniffStart with payload [1] / ExtRadioCmdNrf24SniffStop)
 * and forwards every device the board reports (ExtRadioRespNrf24Device) to
 * the phone as FlockMsgTypeNrf24Device (0x48).
 *
 * The board does the work (esp32_firmware/flock_nrf24_promisc.h, with the
 * sources of the method): it sweeps the 2.4 GHz channels, recovers Enhanced
 * ShockBurst frames from raw captures by checking their CRC, and reports an
 * address after two valid frames, then at most once per second while its
 * frame count grows. device_type and flags are passed on exactly as the board
 * reports them; it sets them only when a payload matched a published
 * signature, otherwise they are 0. The address is in on-air byte order.
 *
 * Replies:
 *   listening         the board acknowledged the start
 *   hardware missing  no external radio connected; its firmware lacks
 *                     EXT_RADIO_CAP_NRF24_SNIFF or EXT_RADIO_CAP_NRF24_PROMISC
 *                     (FlockMulti older than 2.4.0 claims "sniff" but only
 *                     listens on one fixed address); no nRF24 module on the
 *                     board; or the board did not answer
 *   busy              the board is busy, or another command is in flight
 *   stopped           answer to a stop; always succeeds
 *
 * Receive only. This file sends ExtRadioCmdNrf24SniffStart and
 * ExtRadioCmdNrf24SniffStop and nothing else: never ExtRadioCmdNrf24Tx,
 * ExtRadioCmdNrf24Config or ExtRadioCmdNrf24Mousejack. The board's sniffer
 * never transmits either (auto-acknowledge is off), and it refuses the
 * transmit command while sniffing - so the keystroke-injection probe
 * (handlers/probes/nrf24/inject.c) reports "busy" until this listener is
 * stopped.
 *
 * Not covered: if the board resets while listening, the sniffer is off until
 * the phone starts the listener again (the Flipper is not told about the
 * reset in a way this handler sees).
 */

#include "passive.h"
#include "../../helpers/external_radio.h"
#include <string.h>

#define TAG "FlockPassiveNrf24"

#define NRF24_SNIFF_ACK_TIMEOUT_MS 1000
#define NRF24_SNIFF_MODE_PROMISCUOUS 1

// One app, one external radio: the listener state is file-local.
// Written by the config handler (dispatcher thread), read by the radio worker.
static volatile bool nrf24_listening = false;

_Static_assert(
    sizeof(ExtNrf24Device) == sizeof(FlockNrf24Device),
    "the board's device record is forwarded field by field into FlockNrf24Device");

// External radio worker thread
static void passive_nrf24_radio_callback(
    uint8_t cmd,
    const uint8_t* data,
    size_t len,
    void* context) {
    FlockBridgeApp* app = context;
    if (!app || !nrf24_listening) return;
    if (cmd != ExtRadioRespNrf24Device) return;  // directed-sniff packets: not ours
    if (!data || len < sizeof(ExtNrf24Device)) return;

    ExtNrf24Device record;
    memcpy(&record, data, sizeof(record));
    if (record.address_len < 3 || record.address_len > 5) return;

    FlockNrf24Device device = {
        .address_len = record.address_len,
        .channel = record.channel,
        .packet_count = record.packet_count,
        .device_type = record.device_type,
        .flags = record.flags,
    };
    memcpy(device.address, record.address, sizeof(device.address));

    furi_mutex_acquire(app->mutex, FuriWaitForever);
    size_t frame_len =
        flock_protocol_serialize_nrf24_device(&device, app->tx_buffer, sizeof(app->tx_buffer));
    if (frame_len > 0) {
        flock_bridge_send_data(app, app->tx_buffer, frame_len);
    }
    furi_mutex_release(app->mutex);
}

static void passive_nrf24_stop(FlockBridgeApp* app) {
    bool was_listening = nrf24_listening;
    nrf24_listening = false;

    ExternalRadioManager* radio = app ? app->external_radio : NULL;
    if (!radio) return;

    // Tell the board even when this handler did not start the sniffer (the
    // app may have restarted while the board kept sniffing), but only when a
    // board that has a sniffer is there to hear it.
    if (external_radio_is_connected(radio) &&
        (external_radio_get_capabilities(radio) & EXT_RADIO_CAP_NRF24_SNIFF)) {
        ExtRadioAckResult r = external_radio_send_command_wait_ack(
            radio, ExtRadioCmdNrf24SniffStop, NULL, 0, NRF24_SNIFF_ACK_TIMEOUT_MS);
        if (r != ExtRadioAckOk && was_listening) {
            FURI_LOG_W(TAG, "nRF24 sniff stop not acknowledged (%d)", (int)r);
        }
    }
    external_radio_set_nrf24_callback(radio, NULL, NULL);
}

uint8_t flock_passive_nrf24_config(FlockBridgeApp* app, bool enable) {
    if (!enable) {
        passive_nrf24_stop(app);
        return FlockPassiveStopped;
    }

    ExternalRadioManager* radio = app ? app->external_radio : NULL;
    if (!radio || !external_radio_is_connected(radio)) {
        FURI_LOG_W(TAG, "nRF24 listener: no external radio");
        return FlockPassiveHardwareMissing;
    }

    uint32_t caps = external_radio_get_capabilities(radio);
    if (!(caps & EXT_RADIO_CAP_NRF24_SNIFF) || !(caps & EXT_RADIO_CAP_NRF24_PROMISC)) {
        FURI_LOG_W(TAG, "nRF24 listener: radio lacks promiscuous sniff (caps 0x%06lX)",
            (unsigned long)caps);
        return FlockPassiveHardwareMissing;
    }

    // Register before starting so the first report is not lost. Starting an
    // already running sniffer restarts it on the board (its device table is
    // cleared), which is harmless.
    external_radio_set_nrf24_callback(radio, passive_nrf24_radio_callback, app);

    const uint8_t mode = NRF24_SNIFF_MODE_PROMISCUOUS;
    ExtRadioAckResult r = external_radio_send_command_wait_ack(
        radio, ExtRadioCmdNrf24SniffStart, &mode, 1, NRF24_SNIFF_ACK_TIMEOUT_MS);

    if (r == ExtRadioAckOk) {
        nrf24_listening = true;
        return FlockPassiveListening;
    }

    // Not started (or not known to be): leave nothing half-on
    uint8_t status;
    if (r == ExtRadioAckNack) {
        ExtRadioNackReason reason = external_radio_get_last_nack_reason(radio);
        FURI_LOG_W(TAG, "nRF24 sniff start refused (reason %d)", (int)reason);
        status = (reason == ExtRadioNackBusy || reason == ExtRadioNackRateLimited) ?
            FlockPassiveBusy : FlockPassiveHardwareMissing;
    } else if (r == ExtRadioAckTimeout) {
        FURI_LOG_W(TAG, "nRF24 sniff start: no answer from the radio");
        status = FlockPassiveHardwareMissing;
    } else {
        // Another command is waiting for its reply, or the UART is not up
        status = FlockPassiveBusy;
    }

    if (!nrf24_listening) {
        if (r == ExtRadioAckTimeout) {
            // The board may have started without the ACK reaching us
            passive_nrf24_stop(app);
        } else {
            external_radio_set_nrf24_callback(radio, NULL, NULL);
        }
    }
    return status;
}
