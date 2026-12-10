#include "sp_radio.h"

bool sp_cc1101_freq_ok(uint32_t hz)
{
    return (hz >= 300000000u && hz <= 348000000u) ||
           (hz >= 387000000u && hz <= 464000000u) ||
           (hz >= 779000000u && hz <= 928000000u);
}

uint32_t sp_cc1101_freq_word(uint32_t hz)
{
    return (uint32_t)((((uint64_t)hz << 16) + 13000000u) / 26000000u);
}

int8_t sp_cc1101_rssi_dbm(uint8_t raw)
{
    int v = raw >= 128 ? (int)raw - 256 : (int)raw;
    v = v / 2 - 74;
    if (v < -128) {
        v = -128;
    }
    return (int8_t)v;
}
