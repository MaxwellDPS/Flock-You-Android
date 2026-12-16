"""
Sub-GHz listener profile table (scanners/subghz/subghz_profiles.c), compiled
for the host and checked against the hardware limits of the passive-probe
contract. No Flipper needed.
"""

import pytest

import sys
from pathlib import Path
sys.path.insert(0, str(Path(__file__).parent))

from subghz_host import run  # noqa: E402

# CC1101 bands the Flipper's radio is built for (MHz)
BANDS_HZ = [(300_000_000, 348_000_000), (387_000_000, 464_000_000), (779_000_000, 928_000_000)]
MAX_FREQUENCIES = 48

DECODE, ACTIVITY = 0, 1
# probe type -> (name, mode)
EXPECTED = {
    0: ("TPMS", DECODE),
    1: ("P25", ACTIVITY),
    3: ("Pager", DECODE),
    4: ("PowerGrid", DECODE),
    5: ("Crane", ACTIVITY),
    6: ("ESL", ACTIVITY),
    7: ("Thermal", DECODE),
    8: ("LoRaWAN", ACTIVITY),
    9: ("BlindSpotter", DECODE),
    10: ("MicCheck", ACTIVITY),
}


def in_band(hz):
    return any(lo <= hz <= hi for lo, hi in BANDS_HZ)


@pytest.fixture(scope="module")
def profiles():
    table = {}
    for fields in run(["D"]):
        assert fields[0] == "D"
        probe = int(fields[1])
        if fields[2] in ("none", "present"):
            table[probe] = fields[2]
            continue
        table[probe] = {
            "name": fields[2],
            "mode": int(fields[3]),
            "preset": int(fields[4]),
            "custom": fields[5] == "1",
            "dwell_ms": int(fields[6]),
            "threshold": int(fields[7]),
            "ready": fields[8] == "1",
            "filter": int(fields[9], 16),
            "forward_all_text": fields[10] == "1",
            "frequencies": [int(f) for f in fields[11].split(",")] if len(fields) > 11 else [],
        }
    return table


@pytest.fixture(scope="module")
def flags():
    (fields,) = run(["G"])
    assert fields[0] == "G"
    return {name: int(value, 16) for name, value in (f.split("=") for f in fields[1:])}


def preset_table(probe):
    """Custom register table of a profile: ({register: value}, PATABLE bytes), or None."""
    (fields,) = run([f"R {probe}"])
    assert fields[0] == "R"
    if fields[1] == "none":
        return None
    raw = bytes.fromhex(fields[1])
    body, terminator, patable = raw[:-10], raw[-10:-8], raw[-8:]
    assert terminator == b"\x00\x00"
    assert len(body) % 2 == 0
    registers = {}
    for i in range(0, len(body), 2):
        assert body[i] not in registers, f"register 0x{body[i]:02X} set twice"
        registers[body[i]] = body[i + 1]
    return registers, patable


class TestProfileTable:
    def test_every_probe_type_has_a_ready_profile(self, profiles):
        for probe, (name, mode) in EXPECTED.items():
            p = profiles[probe]
            assert p != "none", f"probe {probe} has no profile"
            assert p["name"] == name
            assert p["mode"] == mode
            assert p["ready"], f"{name} is still a placeholder"

    def test_lojack_is_never_available(self, profiles):
        # 173.075 MHz is outside every CC1101 band
        assert profiles[2] == "none"

    def test_unknown_and_stop_types_have_no_profile(self, profiles):
        assert profiles[11] == "none"
        assert profiles[255] == "none"

    def test_frequencies_are_inside_the_cc1101_bands(self, profiles):
        for probe in EXPECTED:
            p = profiles[probe]
            assert 1 <= len(p["frequencies"]) <= MAX_FREQUENCIES
            for hz in p["frequencies"]:
                assert in_band(hz), f"{p['name']}: {hz} Hz is outside the CC1101 bands"

    def test_no_frequency_is_listed_twice(self, profiles):
        for probe in EXPECTED:
            freqs = profiles[probe]["frequencies"]
            assert len(freqs) == len(set(freqs)), profiles[probe]["name"]

    def test_presets_are_stock_values(self, profiles):
        for probe in EXPECTED:
            assert 0 <= profiles[probe]["preset"] <= 3

    def test_pager_uses_a_custom_register_table(self, profiles):
        # Exercises the custom-preset path of the profile struct
        assert profiles[3]["custom"]

    def test_blind_spotter_starts_on_345_mhz(self, profiles):
        # The only frequency with a decoder of our own (Honeywell-5800)
        assert profiles[9]["frequencies"][0] == 345_000_000
        assert set(profiles[9]["frequencies"]) == {345_000_000, 319_500_000, 433_920_000, 315_000_000}


# CC1101 register addresses (datasheet SWRS061, table "Configuration Registers")
MDMCFG4, MDMCFG3, MDMCFG2, DEVIATN, PKTCTRL0, IOCFG0 = 0x10, 0x11, 0x12, 0x15, 0x08, 0x02
XTAL_HZ = 26_000_000


def data_rate_baud(reg):
    # Datasheet: R = (256 + DRATE_M) * 2^DRATE_E / 2^28 * f_xosc
    return (256 + reg[MDMCFG3]) * 2 ** (reg[MDMCFG4] & 0x0F) / 2 ** 28 * XTAL_HZ


def rx_bandwidth_hz(reg):
    # Datasheet: BW = f_xosc / (8 * (4 + CHANBW_M) * 2^CHANBW_E)
    chanbw_e, chanbw_m = reg[MDMCFG4] >> 6, (reg[MDMCFG4] >> 4) & 0x03
    return XTAL_HZ / (8 * (4 + chanbw_m) * 2 ** chanbw_e)


class TestCustomPresets:
    def test_tpms_pager_and_power_grid_load_their_own_registers(self, profiles):
        custom = {probe for probe in EXPECTED if profiles[probe]["custom"]}
        assert {0, 3, 4} <= custom
        # Activity profiles measure with the stock receiver bandwidths
        for probe, (_, mode) in EXPECTED.items():
            if mode == ACTIVITY:
                assert probe not in custom

    def test_every_custom_table_is_listen_only_and_asynchronous(self, profiles):
        for probe in EXPECTED:
            table = preset_table(probe)
            assert (table is not None) == profiles[probe]["custom"]
            if table is None:
                continue
            reg, patable = table
            # PATABLE all zero: the lowest output power setting. Nothing
            # transmits with these tables; this keeps it so by construction.
            assert patable == bytes(8), profiles[probe]["name"]
            # Asynchronous serial mode with the data on GDO0: what the
            # Flipper's pulse capture reads
            assert reg[PKTCTRL0] == 0x32
            assert reg[IOCFG0] == 0x0D

    def test_pager_table_is_the_fm95_preset(self):
        # 2-FSK, 9.5 kHz deviation, 270 kHz receiver: the table the POCSAG
        # decoder was host-tested for (protocols/flock_subghz_presets.h)
        reg, _ = preset_table(3)
        assert (reg[MDMCFG2] >> 4) & 0x07 == 0          # 2-FSK
        dev_e, dev_m = (reg[DEVIATN] >> 4) & 0x07, reg[DEVIATN] & 0x07
        deviation = XTAL_HZ / 2 ** 17 * (8 + dev_m) * 2 ** dev_e
        assert deviation == pytest.approx(9_521, abs=1)
        assert rx_bandwidth_hz(reg) == pytest.approx(270_833, abs=1)
        # Sampled at 8x the data rate: 26 us, fine for 417 us (2400 baud) bits
        assert data_rate_baud(reg) == pytest.approx(4_798, abs=1)

    def test_tpms_table_resolves_52_us_chips(self):
        # Arithmetic of flock_subghz_presets.h, redone from the registers
        reg, _ = preset_table(0)
        assert (reg[MDMCFG2] >> 4) & 0x07 == 0          # 2-FSK
        dev_e, dev_m = (reg[DEVIATN] >> 4) & 0x07, reg[DEVIATN] & 0x07
        deviation = XTAL_HZ / 2 ** 17 * (8 + dev_m) * 2 ** dev_e
        assert deviation == pytest.approx(38_086, abs=1)
        assert rx_bandwidth_hz(reg) == pytest.approx(270_833, abs=1)
        assert data_rate_baud(reg) == pytest.approx(19_191.7, abs=0.1)
        # Output sampled at 8x the data rate: several samples per 52 us chip
        assert 1e6 / (8 * data_rate_baud(reg)) < 52 / 4

    def test_power_grid_table_resolves_ert_chips(self):
        reg, _ = preset_table(4)
        assert (reg[MDMCFG2] >> 4) & 0x07 == 3          # ASK/OOK
        assert rx_bandwidth_hz(reg) == pytest.approx(650_000, abs=1)
        # ERT SCM chips are 30.5 us (32.768 kchip/s). The CC1101 samples its
        # asynchronous output at 8x the data rate: that must be several
        # samples per chip, which the stock 3.79 kBaud (33 us) is not.
        sample_us = 1e6 / (8 * data_rate_baud(reg))
        assert sample_us < 30.5 / 4


class TestDecoderFilters:
    def test_flags_do_not_collide_with_the_sdk_or_each_other(self, flags):
        own = [v for k, v in flags.items() if k != "decodable"]
        for value in own:
            assert bin(value).count("1") == 1
            # SDK flags end at bit 10; the enum is 16 bits wide on the Flipper
            # (short enums), so a flag above bit 15 would be lost
            assert (1 << 10) < value <= (1 << 15)
        assert len(set(own)) == len(own)

    def test_tpms_feeds_only_the_tpms_decoders(self, profiles, flags):
        # The SDK has no tyre sensor decoder; the 2-FSK table is noisy
        assert profiles[0]["filter"] == flags["tpms"]
        assert profiles[0]["frequencies"] == [315_000_000, 433_920_000]

    def test_pager_feeds_only_the_pocsag_decoder(self, profiles, flags):
        assert profiles[3]["filter"] == flags["pocsag"]

    def test_power_grid_feeds_only_the_ert_decoder(self, profiles, flags):
        # Mandatory: its register table makes the radio output about nine
        # times the pulses of a stock preset (flock_subghz_presets.h)
        assert profiles[4]["filter"] == flags["ert"]

    def test_thermal_feeds_the_weather_decoders(self, profiles, flags):
        assert profiles[7]["filter"] == flags["weather"]

    def test_blind_spotter_feeds_every_decoder_and_forwards_remote_text(self, profiles, flags):
        # 0 = the scanner's default filter (everything decodable): the SDK's
        # alarm / remote decoders and Honeywell-5800
        assert profiles[9]["filter"] == 0
        assert profiles[9]["forward_all_text"]

    def test_only_blind_spotter_forwards_remote_text(self, profiles):
        for probe in EXPECTED:
            assert profiles[probe]["forward_all_text"] == (probe == 9)

    def test_filters_never_include_sdk_flags(self, profiles, flags):
        # A filter with an SDK band / modulation flag would feed SDK decoders
        # too, which is exactly what the single-decoder profiles must avoid
        own = 0
        for name, value in flags.items():
            if name != "decodable":
                own |= value
        for probe in EXPECTED:
            assert profiles[probe]["filter"] & ~own == 0

    def test_activity_profiles_have_no_filter(self, profiles):
        for probe, (_, mode) in EXPECTED.items():
            if mode == ACTIVITY:
                assert profiles[probe]["filter"] == 0

    def test_activity_profiles_have_window_and_threshold(self, profiles):
        for probe, (name, mode) in EXPECTED.items():
            if mode != ACTIVITY:
                continue
            p = profiles[probe]
            # A window must hold enough 10 ms readings to mean something, and
            # its length must fit the u16 of the 0x47 record
            assert 200 <= p["dwell_ms"] <= 60000, name
            assert -110 <= p["threshold"] <= -60, name

    def test_sweeps_leave_no_gap(self, profiles):
        # P25 (851-869 MHz) and MicCheck (902-928 MHz) are swept with the
        # 650 kHz receiver: neighbouring slices must touch, and the slices must
        # reach both band edges.
        half_bw = 325_000
        for probe, lo, hi in ((1, 851_000_000, 869_000_000), (10, 902_000_000, 928_000_000)):
            freqs = sorted(profiles[probe]["frequencies"])
            assert freqs[0] - half_bw <= lo
            assert freqs[-1] + half_bw >= hi
            for a, b in zip(freqs, freqs[1:]):
                assert b - a <= 2 * half_bw, f"gap between {a} and {b}"

    def test_p25_stays_inside_the_800_mhz_base_band(self, profiles):
        for hz in profiles[1]["frequencies"]:
            assert 851_000_000 <= hz <= 869_000_000


class TestFrequencySupported:
    @pytest.mark.parametrize("hz,ok", [
        (300_000_000, True), (348_000_000, True), (299_999_999, False), (348_000_001, False),
        (387_000_000, True), (464_000_000, True), (386_999_999, False), (464_000_001, False),
        (779_000_000, True), (928_000_000, True), (778_999_999, False), (928_000_001, False),
        (173_075_000, False),   # LoJack
        (929_612_500, False),   # 929-932 MHz paging
        (770_000_000, False),   # 700 MHz P25
        (500_000_000, False),   # UHF wireless microphones
        (0, False),
    ])
    def test_band_edges(self, hz, ok):
        assert run([f"F {hz}"]) == [["F", "1" if ok else "0"]]
