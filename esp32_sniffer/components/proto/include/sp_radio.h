/* Register arithmetic for the optional SPI modules, kept here so it can be
 * tested on the host. No ESP-IDF dependencies. */
#ifndef SP_RADIO_H
#define SP_RADIO_H

#include "sp_proto.h"

/* CC1101 frequency bands: 300-348, 387-464 and 779-928 MHz
 * (TI CC1101 datasheet SWRS061I, section 1 "Features"). */
bool sp_cc1101_freq_ok(uint32_t hz);

/* FREQ2:FREQ1:FREQ0 word for a 26 MHz crystal: f = fxosc / 2^16 * FREQ
 * (SWRS061I section 21). */
uint32_t sp_cc1101_freq_word(uint32_t hz);

/* RSSI status register to dBm: two's complement, half-dB steps, minus the
 * 74 dB offset (SWRS061I section 17.3). Clamped to int8. */
int8_t sp_cc1101_rssi_dbm(uint8_t raw);

#endif
