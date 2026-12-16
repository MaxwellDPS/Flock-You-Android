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
            "frequencies": [int(f) for f in fields[9].split(",")] if len(fields) > 9 else [],
        }
    return table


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

    def test_activity_profiles_have_window_and_threshold(self, profiles):
        for probe, (name, mode) in EXPECTED.items():
            if mode != ACTIVITY:
                continue
            p = profiles[probe]
            # A window must hold enough 10 ms readings to mean something, and
            # its length must fit the u16 of the 0x43 record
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
