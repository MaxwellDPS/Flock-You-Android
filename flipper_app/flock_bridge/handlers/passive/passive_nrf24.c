/**
 * Passive listeners - nRF24 promiscuous sniffer (FlockMsgTypeNrf24Config, 0x22)
 *
 * FOUNDATION PLACEHOLDER: enabling answers "not implemented".
 *
 * To implement (nRF24 agent): on enable, check that the external radio is
 * connected and reports EXT_RADIO_CAP_NRF24_SNIFF (else
 * FlockPassiveHardwareMissing), send ExtRadioCmdNrf24SniffStart and wait for
 * its ACK; on disable send ExtRadioCmdNrf24SniffStop. Sniffed packets arrive
 * as ExtRadioRespNrf24Packet in scheduler_external_radio_callback()
 * (scanners/scheduler/sched_callbacks.c, currently logged and dropped):
 * aggregate them per address and send FlockNrf24Device records with
 * flock_protocol_serialize_nrf24_device() (take app->mutex around tx_buffer).
 * Fill device_type / flags only from what the ESP32 firmware reports.
 * Sniffing only: this handler must never send ExtRadioCmdNrf24Tx / Mousejack.
 */

#include "passive.h"

uint8_t flock_passive_nrf24_config(FlockBridgeApp* app, bool enable) {
    UNUSED(app);
    if (!enable) return FlockPassiveStopped;
    return FlockPassiveNotImplemented;
}
