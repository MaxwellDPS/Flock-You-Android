/* START configuration parser. */
#include "sp_start.h"
#include "t.h"

static int parse(const char *s, sp_start_cfg_t *c, const char **bad)
{
    *bad = NULL;
    return sp_start_parse((const uint8_t *)s, strlen(s), c, bad);
}

static void start_defaults(void)
{
    sp_start_cfg_t c;
    const char *bad;
    CHECK_EQ(parse("", &c, &bad), SP_ST_OK);
    CHECK_EQ(c.wifi, 0);
    CHECK_EQ(c.n_channels, 0);
    CHECK_EQ(c.dwell_ms, 250);
    CHECK_EQ(c.snaplen, 256);
    CHECK_EQ(c.beacon_thin_ms, 1000);
    CHECK_EQ(c.data_thin_ms, 1000);
    CHECK_EQ(c.ble, 0);
    CHECK_EQ(c.ble_ext, 1);
    CHECK_EQ(c.ble_window_pct, 100); /* without WiFi */
    CHECK_EQ(c.ble_thin_ms, 500);
    CHECK_EQ(c.ieee154, 0);
    CHECK_EQ(c.n_subghz, 0);
    CHECK_EQ(c.nrf24, 0);

    CHECK_EQ(parse("wifi=1 ble=1", &c, &bad), SP_ST_OK);
    CHECK_EQ(c.ble_window_pct, 30); /* with WiFi */
    CHECK_EQ(parse("ble=1 ble_window_pct=55 wifi=1", &c, &bad), SP_ST_OK);
    CHECK_EQ(c.ble_window_pct, 55);
}

static void start_all_keys(void)
{
    sp_start_cfg_t c;
    const char *bad;
    CHECK_EQ(parse("wifi=1 channels=2412,2437,2462,2484,5180,5825 dwell_ms=100 snaplen=128 "
                   "beacon_thin_ms=0 data_thin_ms=2500 ble=1 ble_ext=0 ble_window_pct=40 "
                   "ble_thin_ms=250 ieee154=1 subghz=433920000,915000000 nrf24=1",
                   &c, &bad),
             SP_ST_OK);
    CHECK_EQ(c.wifi, 1);
    CHECK_EQ(c.n_channels, 6);
    CHECK_EQ(c.channels[0], 2412);
    CHECK_EQ(c.channels[3], 2484);
    CHECK_EQ(c.channels[5], 5825);
    CHECK_EQ(c.dwell_ms, 100);
    CHECK_EQ(c.snaplen, 128);
    CHECK_EQ(c.beacon_thin_ms, 0);
    CHECK_EQ(c.data_thin_ms, 2500);
    CHECK_EQ(c.ble, 1);
    CHECK_EQ(c.ble_ext, 0);
    CHECK_EQ(c.ble_window_pct, 40);
    CHECK_EQ(c.ble_thin_ms, 250);
    CHECK_EQ(c.ieee154, 1);
    CHECK_EQ(c.n_subghz, 2);
    CHECK_EQ(c.subghz[0], 433920000);
    CHECK_EQ(c.subghz[1], 915000000);
    CHECK_EQ(c.nrf24, 1);
}

static void start_bounds(void)
{
    sp_start_cfg_t c;
    const char *bad;
    CHECK_EQ(parse("dwell_ms=50", &c, &bad), SP_ST_OK);
    CHECK_EQ(parse("dwell_ms=5000", &c, &bad), SP_ST_OK);
    CHECK_EQ(parse("dwell_ms=49", &c, &bad), SP_ST_BAD_ARG);
    CHECK(bad && strcmp(bad, "dwell_ms") == 0);
    CHECK_EQ(parse("dwell_ms=5001", &c, &bad), SP_ST_BAD_ARG);
    CHECK_EQ(parse("snaplen=64", &c, &bad), SP_ST_OK);
    CHECK_EQ(parse("snaplen=512", &c, &bad), SP_ST_OK);
    CHECK_EQ(parse("snaplen=63", &c, &bad), SP_ST_BAD_ARG);
    CHECK_EQ(parse("snaplen=513", &c, &bad), SP_ST_BAD_ARG);
    CHECK(bad && strcmp(bad, "snaplen") == 0);
    CHECK_EQ(parse("ble_window_pct=0", &c, &bad), SP_ST_BAD_ARG);
    CHECK_EQ(parse("ble_window_pct=101", &c, &bad), SP_ST_BAD_ARG);
    CHECK_EQ(parse("ble_window_pct=1", &c, &bad), SP_ST_OK);
    CHECK_EQ(parse("ble_window_pct=100", &c, &bad), SP_ST_OK);
    CHECK_EQ(parse("wifi=2", &c, &bad), SP_ST_BAD_ARG);
    CHECK_EQ(parse("wifi=yes", &c, &bad), SP_ST_BAD_ARG);
    CHECK_EQ(parse("wifi=", &c, &bad), SP_ST_BAD_ARG);
    CHECK_EQ(parse("dwell_ms=", &c, &bad), SP_ST_BAD_ARG);
    CHECK_EQ(parse("dwell_ms=-100", &c, &bad), SP_ST_BAD_ARG);
    CHECK_EQ(parse("dwell_ms=1e3", &c, &bad), SP_ST_BAD_ARG);
    CHECK_EQ(parse("dwell_ms=99999999999999999999", &c, &bad), SP_ST_BAD_ARG);
    CHECK_EQ(parse("beacon_thin_ms=3600000", &c, &bad), SP_ST_OK);
    CHECK_EQ(parse("beacon_thin_ms=3600001", &c, &bad), SP_ST_BAD_ARG);
    /* channels must be WiFi centre frequencies */
    CHECK_EQ(parse("channels=2413", &c, &bad), SP_ST_BAD_ARG);
    CHECK(bad && strcmp(bad, "channels") == 0);
    CHECK_EQ(parse("channels=6", &c, &bad), SP_ST_BAD_ARG);
    CHECK_EQ(parse("channels=2412,", &c, &bad), SP_ST_BAD_ARG);
    CHECK_EQ(parse("channels=2412,,2437", &c, &bad), SP_ST_BAD_ARG);
    CHECK_EQ(parse("channels=", &c, &bad), SP_ST_OK);
    CHECK_EQ(c.n_channels, 0);
    CHECK_EQ(parse("subghz=", &c, &bad), SP_ST_OK);
    CHECK_EQ(c.n_subghz, 0);
    CHECK_EQ(parse("subghz=0", &c, &bad), SP_ST_BAD_ARG);
    CHECK_EQ(parse("subghz=4339200000000", &c, &bad), SP_ST_BAD_ARG);

    /* list length limits */
    char buf[1100] = "channels=";
    for (int i = 0; i < SP_MAX_CHANNELS; i++) {
        strcat(buf, i ? ",2412" : "2412");
    }
    CHECK_EQ(parse(buf, &c, &bad), SP_ST_OK);
    CHECK_EQ(c.n_channels, SP_MAX_CHANNELS);
    strcat(buf, ",2412");
    CHECK_EQ(parse(buf, &c, &bad), SP_ST_BAD_ARG);
}

static void start_tolerance(void)
{
    sp_start_cfg_t c;
    const char *bad;
    /* unknown keys, tokens without '=', extra spaces: ignored */
    CHECK_EQ(parse("  wifi=1   future_key=abc,def  junk  =x dwell_ms=300 ", &c, &bad), SP_ST_OK);
    CHECK_EQ(c.wifi, 1);
    CHECK_EQ(c.dwell_ms, 300);
    /* a key that only starts like a known one is unknown */
    CHECK_EQ(parse("wifi2=7 wif=9 dwell_ms_x=1", &c, &bad), SP_ST_OK);
    CHECK_EQ(c.wifi, 0);
    /* last one wins */
    CHECK_EQ(parse("dwell_ms=100 dwell_ms=200", &c, &bad), SP_ST_OK);
    CHECK_EQ(c.dwell_ms, 200);
    /* payload is not NUL-terminated: only `len` bytes are read */
    const char *s = "wifi=1 dwell_ms=4000";
    CHECK_EQ(sp_start_parse((const uint8_t *)s, 6, &c, &bad), SP_ST_OK);
    CHECK_EQ(c.wifi, 1);
    CHECK_EQ(c.dwell_ms, 250);
}

static void wifi_channel_maths(void)
{
    CHECK_EQ(sp_wifi_freq_to_chan(2412), 1);
    CHECK_EQ(sp_wifi_freq_to_chan(2437), 6);
    CHECK_EQ(sp_wifi_freq_to_chan(2472), 13);
    CHECK_EQ(sp_wifi_freq_to_chan(2484), 14);
    CHECK_EQ(sp_wifi_freq_to_chan(2477), 0);
    CHECK_EQ(sp_wifi_freq_to_chan(5180), 36);
    CHECK_EQ(sp_wifi_freq_to_chan(5825), 165);
    CHECK_EQ(sp_wifi_freq_to_chan(5885), 177);
    CHECK_EQ(sp_wifi_freq_to_chan(5182), 0);
    CHECK_EQ(sp_wifi_freq_to_chan(5955), 0); /* 6 GHz: no chip here does it */
    CHECK_EQ(sp_wifi_chan_to_freq(1, false), 2412);
    CHECK_EQ(sp_wifi_chan_to_freq(13, false), 2472);
    CHECK_EQ(sp_wifi_chan_to_freq(14, false), 2484);
    CHECK_EQ(sp_wifi_chan_to_freq(36, true), 5180);
    CHECK_EQ(sp_wifi_chan_to_freq(165, true), 5825);
    CHECK_EQ(sp_wifi_chan_to_freq(15, false), 0);
    for (uint8_t ch = 1; ch <= 14; ch++) {
        CHECK_EQ(sp_wifi_freq_to_chan(sp_wifi_chan_to_freq(ch, false)), ch);
    }
    for (uint8_t ch = 36; ch <= 177; ch++) {
        CHECK_EQ(sp_wifi_freq_to_chan(sp_wifi_chan_to_freq(ch, true)), ch);
    }
}

void run_start_tests(void)
{
    RUN(start_defaults);
    RUN(start_all_keys);
    RUN(start_bounds);
    RUN(start_tolerance);
    RUN(wifi_channel_maths);
}
