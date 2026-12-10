/* START configuration parser. No ESP-IDF dependencies. */
#ifndef SP_START_H
#define SP_START_H

#include "sp_proto.h"

/* The contract sets no maximum list length; these are the firmware's limits.
 * A longer list is answered with ACK "bad argument". */
#define SP_MAX_CHANNELS 64
#define SP_MAX_SUBGHZ 32

typedef struct {
    bool wifi;
    uint16_t channels[SP_MAX_CHANNELS]; /* centre frequencies, MHz */
    uint8_t n_channels;                 /* 0 = all the chip supports */
    uint16_t dwell_ms;
    uint16_t snaplen;
    uint32_t beacon_thin_ms;
    uint32_t data_thin_ms;
    bool ble;
    bool ble_ext;
    uint8_t ble_window_pct;
    uint32_t ble_thin_ms;
    bool ieee154;
    uint32_t subghz[SP_MAX_SUBGHZ]; /* Hz */
    uint8_t n_subghz;
    bool nrf24;
} sp_start_cfg_t;

/* Largest thinning interval accepted (the contract gives no upper bound). */
#define SP_MAX_THIN_MS 3600000u

/* Fills `cfg` with the contract defaults. */
void sp_start_defaults(sp_start_cfg_t *cfg);

/* Parses a START payload (not NUL-terminated). Returns SP_ST_OK or
 * SP_ST_BAD_ARG; on error `*bad_key` points to a static string naming the
 * offending key. Unknown keys and tokens without '=' are ignored. A key given
 * twice: the last one wins. */
int sp_start_parse(const uint8_t *payload, size_t len, sp_start_cfg_t *cfg, const char **bad_key);

/* WiFi channel number <-> centre frequency (MHz). 0 = not a WiFi channel.
 * 2.4 GHz: channels 1..14. 5 GHz: channels 32..177 (5000 + 5 * n). */
uint8_t sp_wifi_freq_to_chan(uint16_t mhz);
uint16_t sp_wifi_chan_to_freq(uint8_t chan, bool is_5g);

#endif
